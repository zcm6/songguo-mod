package com.songguomusic.app.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Byte-for-byte pass-through. Visible consumers may opt into bounded PCM observation;
 * decoding, FFT and envelopes run on a worker, never on the audio callback.
 * No microphone access or changes to the sink's format, quality or output mode.
 */
@UnstableApi
class SpectrumProcessor : BaseAudioProcessor() {
    private val mutableLevels = MutableStateFlow(FloatArray(SPECTRUM_BAND_COUNT))
    val levels: StateFlow<FloatArray> = mutableLevels.asStateFlow()
    private val mutableFeatures = MutableStateFlow(AudioVisualFeatures())
    val features: StateFlow<AudioVisualFeatures> = mutableFeatures.asStateFlow()
    private val mutableEnergyFeatures = MutableStateFlow(AudioVisualFeatures())
    /** Background-only observers do not subscribe to the full spectrum/drum capability. */
    val energyFeatures: StateFlow<AudioVisualFeatures> = mutableEnergyFeatures.asStateFlow()
    private val stateLock = Any()
    private val generation = AtomicLong(0L)
    private var mediaIdentity = ""
    private var mediaSource = ""
    @Volatile private var analysisRequested = false
    private val emilyPcm = EmilyPcmBridge {
        synchronized(stateLock) { updateWorker() }
    }
    @Volatile private var outputStreamOffsetUs = Long.MIN_VALUE
    internal fun setOutputStreamOffsetUs(value: Long) {
        if (outputStreamOffsetUs == value) return
        outputStreamOffsetUs = value
        emilyPcm.outputStreamOffsetUs = value
        resetObservation()
    }
    internal fun setMediaIdentity(key: String, source: String = "") = synchronized(stateLock) {
        if (mediaIdentity != key || mediaSource != source) {
            mediaIdentity = key
            mediaSource = source
            resetObservation()
        }
    }
    @Volatile private var worker: AnalysisWorker? = null
    private val mutableObserverActive = MutableStateFlow(false)
    internal val observerActive: StateFlow<Boolean> = mutableObserverActive.asStateFlow()
    internal val hasActiveObserver: Boolean
        get() = worker != null || emilyPcm.hasConsumers
    private var streamBytePosition = 0L
    @Volatile private var clockEnabled = false
    @Volatile private var presentationPositionUs = Long.MIN_VALUE
    private var inputTimeUs = Long.MIN_VALUE
    private var inputTimeBytePosition = 0L
    internal fun usePresentationClock() { clockEnabled = true }
    internal fun beginSinkBuffer(timeUs: Long) {
        inputTimeUs = if (timeUs == C.TIME_UNSET) Long.MIN_VALUE else timeUs
        inputTimeBytePosition = streamBytePosition
    }
    internal fun presentationClockEpoch(): Long = generation.get()
    internal fun updatePresentationPosition(
        timeUs: Long,
        sampledAtMs: Double = SystemClock.elapsedRealtimeNanos() / 1_000_000.0,
        uncertaintyMs: Double = 0.0,
        observedEpoch: Long = generation.get(),
    ) {
        if (observedEpoch != generation.get()) return
        presentationPositionUs = timeUs
        emilyPcm.updatePresentationPosition(timeUs, sampledAtMs, uncertaintyMs, observedEpoch)
        worker?.wake()
    }
    internal fun clearPresentationClock() {
        presentationPositionUs = Long.MIN_VALUE
        emilyPcm.clearPresentationPosition()
        inputTimeUs = Long.MIN_VALUE
        resetObservation()
    }
    private val passThrough = PcmPassThroughBuffer { replaceOutputBuffer(it) }

    /** Use the page's visibility/lifecycle and playback state. Disabled by default. */
    fun setAnalysisEnabled(enabled: Boolean) {
        synchronized(stateLock) {
            analysisRequested = enabled
            if (!enabled) clearPublishedState()
            updateWorker()
        }
    }

    /** Independent PCM ownership: legacy UI analysis cannot stop a live Emily observer. */
    fun acquireEmilyPcm(): EmilyPcmBridge.Consumer = emilyPcm.acquire()

    private fun updateWorker() {
        val active = analysisRequested || emilyPcm.hasConsumers
        if (active) {
            if (worker == null) worker = AnalysisWorker().also { it.start() }
        } else {
            worker?.stop()
            worker = null
            clearPublishedState()
        }
        mutableObserverActive.value = active
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        inputAudioFormat

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val active = worker
        if (active != null && hasConsumers()) {
            val format = inputAudioFormat
            val encoding = when (format.encoding) {
                C.ENCODING_PCM_16BIT -> VisualPcmEncoding.PCM_16
                C.ENCODING_PCM_FLOAT -> VisualPcmEncoding.PCM_FLOAT
                else -> null
            }
            if (encoding != null && format.sampleRate > 0 && format.channelCount in 1..32) {
                val timeUs = pcmTimeAtByte(inputTimeUs, inputTimeBytePosition, streamBytePosition,
                    encoding.bytesPerSample * format.channelCount, format.sampleRate)
                active.offer(inputBuffer, streamBytePosition, generation.get(), format.sampleRate, format.channelCount, encoding, timeUs)
            }
        }
        streamBytePosition += size
        passThrough.copyInput(inputBuffer)
    }

    /**
     * Creates an independent per-deck [AudioProcessor] so two ExoPlayer decks during A/B crossfade
     * never share a mutable [BaseAudioProcessor] output buffer, while only the primary deck feeds
     * PCM samples to the live spectrum and Emily visual bridge.
     */
    internal fun createDeckProcessor(isActiveDeck: () -> Boolean): AudioProcessor =
        DeckTapProcessor(isActiveDeck)

    private inner class DeckTapProcessor(
        private val isActiveDeck: () -> Boolean,
    ) : BaseAudioProcessor() {
        private val localPassThrough = PcmPassThroughBuffer { replaceOutputBuffer(it) }

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
            inputAudioFormat

        override fun queueInput(inputBuffer: ByteBuffer) {
            val size = inputBuffer.remaining()
            if (size == 0) return
            if (isActiveDeck()) {
                val active = worker
                if (active != null && hasConsumers()) {
                    val format = inputAudioFormat
                    val encoding = when (format.encoding) {
                        C.ENCODING_PCM_16BIT -> VisualPcmEncoding.PCM_16
                        C.ENCODING_PCM_FLOAT -> VisualPcmEncoding.PCM_FLOAT
                        else -> null
                    }
                    if (encoding != null && format.sampleRate > 0 && format.channelCount in 1..32) {
                        val timeUs = pcmTimeAtByte(
                            inputTimeUs, inputTimeBytePosition, streamBytePosition,
                            encoding.bytesPerSample * format.channelCount, format.sampleRate,
                        )
                        active.offer(
                            inputBuffer, streamBytePosition, generation.get(),
                            format.sampleRate, format.channelCount, encoding, timeUs,
                        )
                    }
                }
                streamBytePosition += size
            }
            localPassThrough.copyInput(inputBuffer)
        }

        override fun onFlush() {
            if (isActiveDeck()) resetObservation()
        }

        override fun onReset() {
            localPassThrough.reset()
            if (isActiveDeck()) resetObservation()
        }
    }

    // Preserve BaseAudioProcessor's isActive/isEnded/queueEndOfStream semantics.
    override fun onFlush() = resetObservation()
    override fun onReset() {
        passThrough.reset()
        resetObservation()
    }

    private fun resetObservation() {
        streamBytePosition = 0L
        // The sink may have just supplied this buffer's PTS before Media3 flushes
        // its processors. Preserve that anchor; clearPresentationClock owns invalidation.
        inputTimeBytePosition = 0L
        val epoch = generation.incrementAndGet()
        emilyPcm.reset(epoch, mediaIdentity)
        synchronized(stateLock) { clearPublishedState() }
        worker?.wake()
    }

    private fun hasConsumers() =
        emilyPcm.hasConsumers || mutableEnergyFeatures.subscriptionCount.value > 0 ||
            mutableFeatures.subscriptionCount.value > 0 || mutableLevels.subscriptionCount.value > 0

    private fun requestedAnalysisMode() = nativeAudioAnalysisMode(analysisRequested,
        mutableEnergyFeatures.subscriptionCount.value, mutableFeatures.subscriptionCount.value,
        mutableLevels.subscriptionCount.value)

    private fun clearPublishedState() {
        clearFullPublishedState()
        if (mutableEnergyFeatures.value != AudioVisualFeatures()) mutableEnergyFeatures.value = AudioVisualFeatures()
    }

    private fun clearFullPublishedState() {
        if (mutableFeatures.value != AudioVisualFeatures()) mutableFeatures.value = AudioVisualFeatures()
        if (mutableLevels.value.any { it != 0f }) mutableLevels.value = FloatArray(SPECTRUM_BAND_COUNT)
    }

    private inner class AnalysisWorker : Runnable {
        private val queue = PcmQueue()
        private val packet = PcmPacket()
        private val liveKick = DrumHitMapping(useTimeId = true)
        private val liveSnare = DrumHitMapping(useTimeId = true)
        private val liveHat = DrumHitMapping(useTimeId = true)
        private val thread = Thread(this, "SONG-AudioVisual").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
        @Volatile private var running = true
        fun start() = thread.start()
        fun stop() { running = false; wake() }
        fun wake() = LockSupport.unpark(thread)

        fun offer(input: ByteBuffer, position: Long, epoch: Long, rate: Int, channels: Int, encoding: VisualPcmEncoding, timeUs: Long) {
            // tryLock never waits for visual work. Overflow/contention sacrifices visuals only.
            if (queue.offer(input, position, epoch, rate, channels, encoding, timeUs)) wake()
        }

        private fun publish(frame: AudioVisualFrame, epoch: Long) {
            synchronized(stateLock) {
                val requested = requestedAnalysisMode()
                if (running && worker === this && epoch == generation.get() && requested != NativeAudioAnalysisMode.NONE) {
                    val publishedAt = SystemClock.elapsedRealtime()
                    if (mutableEnergyFeatures.subscriptionCount.value > 0) {
                        mutableEnergyFeatures.value = AudioVisualFeatures(energy = frame.features.energy,
                            capturedAtMs = publishedAt, presentationTimeUs = frame.features.presentationTimeUs,
                            playbackPositionUs = presentationPositionUs, clockSynchronized = clockEnabled)
                    }
                    // An energy-only frame is never advertised as complete spectrum/drums.
                    if (frame.analysisMode != NativeAudioAnalysisMode.FULL || requested != NativeAudioAnalysisMode.FULL) return@synchronized
                    mutableLevels.value = frame.levels
                    val live = frame.features.copy(
                        capturedAtMs = publishedAt,
                        beatId = if (frame.features.beatId == 0L) 0L else
                            if (frame.features.beatTimeUs != Long.MIN_VALUE)
                                frame.features.beatTimeUs xor (epoch shl 48)
                            else (epoch shl 32) + frame.features.beatId,
                        playbackPositionUs = presentationPositionUs,
                        clockSynchronized = clockEnabled,
                        kick = liveKick.map(frame.features.kick, epoch),
                        snare = liveSnare.map(frame.features.snare, epoch),
                        hat = liveHat.map(frame.features.hat, epoch),
                    )
                    mutableFeatures.value = live
                }
            }
        }

        override fun run() {
            var analyzer: AudioVisualAnalyzer? = null
            var decoder: TimedStereoAnalysisPcmDecoder? = null
            var rhythm: RhythmTransientAnalyzer? = null
            var rhythmRevision = -1L
            val rhythmCadence = RhythmEventCadence()
            var epoch = -1L
            var rate = 0
            var channels = 0
            var encoding: VisualPcmEncoding? = null
            var expectedBytePosition = 0L
            val pending = VisualPresentationQueue()
            var lastSampleAt = 0L
            var analysisMode = NativeAudioAnalysisMode.NONE
            try {
                while (running) {
                    if (!hasConsumers() || epoch != generation.get()) {
                        analyzer?.reset()
                        decoder?.reset()
                        rhythm?.reset()
                        rhythmCadence.reset()
                        pending.clear()
                        epoch = generation.get()
                        lastSampleAt = 0L
                        synchronized(stateLock) { if (worker === this) clearPublishedState() }
                    }
                    val due = if (clockEnabled && presentationPositionUs != Long.MIN_VALUE)
                        pending.takeDue(presentationPositionUs) else null
                    if (due != null) publish(due, epoch)
                    if (!queue.poll(packet)) {
                        if (pending.isEmpty && lastSampleAt > 0L && SystemClock.elapsedRealtime() - lastSampleAt > 180L) {
                            analyzer?.reset()
                            decoder?.reset()
                            rhythm?.reset()
                            rhythmCadence.reset()
                            lastSampleAt = 0L
                            synchronized(stateLock) { if (worker === this) clearPublishedState() }
                        }
                        if (lastSampleAt == 0L && pending.isEmpty) LockSupport.park()
                        else LockSupport.parkNanos(10_000_000L)
                        continue
                    }
                    if (!running || !hasConsumers() || packet.generation != generation.get()) continue
                    val now = SystemClock.elapsedRealtime()
                    // Bound worker lag; future media frames below wait for the output clock.
                    if (now - packet.capturedAtMs > 180L) continue
                    emilyPcm.offer(packet.bytes, packet.size, packet.startBytePosition,
                        packet.generation, packet.presentationTimeUs, packet.sampleRate,
                        packet.channels, packet.encoding)
                    // PCM forwarding above is independent of native energy/full capability.
                    val requested = requestedAnalysisMode()
                    if (analysisMode != requested) {
                        analysisMode = requested
                        if (requested != NativeAudioAnalysisMode.FULL) synchronized(stateLock) {
                            if (worker === this) clearFullPublishedState()
                        }
                        if (requested != NativeAudioAnalysisMode.NONE) analyzer?.setAnalysisMode(requested)
                    }
                    if (requested == NativeAudioAnalysisMode.NONE) analyzer = null
                    val rhythmRequested = emilyPcm.hasConsumers
                    val nextRhythmRevision = emilyPcm.consumerRevision
                    if (rhythmRevision != nextRhythmRevision) {
                        rhythmRevision = nextRhythmRevision
                        rhythm?.reset()
                        rhythmCadence.reset()
                    }
                    if (!rhythmRequested) rhythm = null
                    if (requested == NativeAudioAnalysisMode.NONE && !rhythmRequested) continue
                    if (decoder == null || rate != packet.sampleRate || channels != packet.channels || encoding != packet.encoding) {
                        rate = packet.sampleRate
                        channels = packet.channels
                        encoding = packet.encoding
                        analyzer = null
                        rhythm = null
                        rhythmCadence.reset()
                        decoder = TimedStereoAnalysisPcmDecoder(packet.encoding, channels, rate)
                        expectedBytePosition = packet.startBytePosition
                    }
                    if (requested != NativeAudioAnalysisMode.NONE && analyzer == null) {
                        analyzer = AudioVisualAnalyzer(rate).also { it.setAnalysisMode(requested) }
                    }
                    if (rhythmRequested && rhythm == null && rate in 8_000..384_000) rhythm = RhythmTransientAnalyzer(rate)
                    if (packet.startBytePosition != expectedBytePosition) {
                        analyzer?.reset()
                        rhythm?.reset()
                        rhythmCadence.reset()
                    }
                    expectedBytePosition = packet.startBytePosition + packet.size
                    lastSampleAt = packet.capturedAtMs
                    val activeAnalyzer = analyzer
                    val activeRhythm = rhythm
                    val rhythmOffset = outputStreamOffsetUs
                    val rhythmOwner = rhythmRevision
                    decoder!!.decode(packet.bytes, packet.size, packet.startBytePosition, packet.presentationTimeUs,
                        includeChannels = activeRhythm != null) { sample, samples, sourceFrame, timeUs ->
                        activeRhythm?.addFrame(samples, sourceFrame, timeUs)?.let { frame ->
                            if (rhythmCadence.accepts(frame)) emilyPcm.offerRhythm(frame, packet.generation, rhythmOffset, rhythmOwner)
                        }
                        if (requested != NativeAudioAnalysisMode.NONE) activeAnalyzer?.addSample(sample, packet.capturedAtMs, timeUs)?.let { frame ->
                            if (clockEnabled) {
                                if (timeUs != Long.MIN_VALUE) pending.offer(frame)
                            } else publish(frame, packet.generation)
                        }
                    }
                }
            } catch (error: Exception) {
                // Observation is optional; an analyzer failure must not terminate music playback.
                Log.w("SONG-AudioVisual", "Optional audio visual analysis stopped", error)
            } finally {
                synchronized(stateLock) {
                    if (worker === this) { worker = null; clearPublishedState() }
                }
            }
        }
    }
}

/** Reuse the same event object between publications; remap only for a new event or timeline. */
private class DrumHitMapping(private val useTimeId: Boolean) {
    private var input = DrumHit.NONE
    private var generation = Long.MIN_VALUE
    private var offset = Long.MIN_VALUE
    private var mapped = DrumHit.NONE

    fun map(hit: DrumHit, epoch: Long, offsetUs: Long = 0L): DrumHit {
        if (hit.id == 0L || hit.timeUs == Long.MIN_VALUE) return DrumHit.NONE
        if (input === hit && generation == epoch && offset == offsetUs) return mapped
        input = hit
        generation = epoch
        offset = offsetUs
        val id = (if (useTimeId) hit.timeUs + 1 else hit.id) xor (epoch shl 48)
        mapped = hit.copy(id = if (id == 0L) Long.MIN_VALUE else id, timeUs = hit.timeUs + offsetUs)
        return mapped
    }
}

private const val PACKET_BYTES = 8192
private const val PACKET_COUNT = 8

private class PcmPacket {
    val bytes = ByteArray(PACKET_BYTES)
    var size = 0
    var startBytePosition = 0L
    var generation = 0L
    var sampleRate = 0
    var channels = 0
    var encoding = VisualPcmEncoding.PCM_16
    var capturedAtMs = 0L
    var presentationTimeUs = Long.MIN_VALUE
}

/** A fixed 64 KiB queue; visual work cannot backpressure playback. */
private class PcmQueue {
    private val lock = ReentrantLock()
    private val packets = Array(PACKET_COUNT) { PcmPacket() }
    private var read = 0
    private var count = 0

    fun offer(input: ByteBuffer, position: Long, generation: Long, rate: Int, channels: Int, encoding: VisualPcmEncoding, timeUs: Long): Boolean {
        if (!lock.tryLock()) return false
        try {
            val copy = input.duplicate()
            val skipped = (copy.remaining() - PACKET_BYTES * PACKET_COUNT).coerceAtLeast(0)
            copy.position(copy.position() + skipped)
            var bytePosition = position + skipped
            val now = SystemClock.elapsedRealtime()
            while (copy.hasRemaining()) {
                if (count == PACKET_COUNT) { read = (read + 1) % PACKET_COUNT; count-- }
                val packet = packets[(read + count) % PACKET_COUNT]
                packet.size = minOf(copy.remaining(), PACKET_BYTES)
                copy.get(packet.bytes, 0, packet.size)
                packet.startBytePosition = bytePosition
                packet.generation = generation
                packet.sampleRate = rate
                packet.channels = channels
                packet.encoding = encoding
                packet.capturedAtMs = now
                packet.presentationTimeUs = if (timeUs == Long.MIN_VALUE) timeUs else
                    pcmTimeAtByte(timeUs, position, bytePosition, encoding.bytesPerSample * channels, rate)
                bytePosition += packet.size
                count++
            }
            return true
        } finally { lock.unlock() }
    }

    fun poll(target: PcmPacket): Boolean {
        lock.lock()
        try {
            if (count == 0) return false
            val packet = packets[read]
            packet.bytes.copyInto(target.bytes, endIndex = packet.size)
            target.size = packet.size
            target.startBytePosition = packet.startBytePosition
            target.generation = packet.generation
            target.sampleRate = packet.sampleRate
            target.channels = packet.channels
            target.encoding = packet.encoding
            target.capturedAtMs = packet.capturedAtMs
            target.presentationTimeUs = packet.presentationTimeUs
            read = (read + 1) % PACKET_COUNT
            count--
            return true
        } finally { lock.unlock() }
    }
}
