package com.songguomusic.app.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

/**
 * Target real-time DJ transition DSP parameters applied to a single Media3 playback deck.
 *
 * When all fields equal [NEUTRAL], [SmartMixAudioProcessor] runs in zero-math passthrough mode.
 */
internal data class SmartMixDspState(
    val loudnessGain: Float = 1f,
    val lowGain: Float = 1f,
    val midGain: Float = 1f,
    val highGain: Float = 1f,
    val highPassHz: Float = NEUTRAL_HPF_HZ,
    val lowPassHz: Float = NEUTRAL_LPF_HZ,
) {
    val isNeutral: Boolean
        get() = abs(loudnessGain - 1f) < 0.002f &&
            abs(lowGain - 1f) < 0.002f &&
            abs(midGain - 1f) < 0.002f &&
            abs(highGain - 1f) < 0.002f &&
            highPassHz <= NEUTRAL_HPF_HZ + 2f &&
            lowPassHz >= NEUTRAL_LPF_HZ - 200f

    companion object {
        const val NEUTRAL_HPF_HZ = 20f
        const val NEUTRAL_LPF_HZ = 20_000f
        val NEUTRAL = SmartMixDspState()
    }
}

/**
 * Lightweight rolling PCM acoustic tracker capturing mono loudness, onset strength, and 12-bin
 * chroma directly from the live playing audio stream (works even for DRM-protected online tracks
 * where offline file decryption is not available).
 *
 * Callers only enable tracking when [com.songguomusic.app.data.prefs.AudioTransitionMode.AUTO_MIX]
 * is selected so normal playback incurs zero extra CPU.
 */
internal class LiveTailAcousticTracker {
    companion object {
        private const val TARGET_RATE = 11_025
        private const val WINDOW_SECONDS = 28
        private const val MAX_SAMPLES = TARGET_RATE * WINDOW_SECONDS
    }

    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val ring = FloatArray(MAX_SAMPLES)
    private var writeIndex = 0
    private var count = 0
    private var trackKey = ""
    private var sampleRate = 0
    private var decimAccum = 0.0
    private var decimCount = 0
    private var decimPhase = 0.0

    @Volatile
    var enabled: Boolean = false

    fun reset(newTrackKey: String = "") {
        lock.lock()
        try {
            trackKey = newTrackKey
            writeIndex = 0
            count = 0
            decimAccum = 0.0
            decimCount = 0
            decimPhase = 0.0
        } finally {
            lock.unlock()
        }
    }

    fun offerMonoSamples(
        mediaKey: String,
        sourceSampleRate: Int,
        samples: FloatArray,
        sampleCount: Int,
    ) {
        if (!enabled || sourceSampleRate <= 0 || sampleCount <= 0) return
        // Non-blocking on the real-time audio thread: if a background analysis snapshot is copying
        // the ring buffer, skip this tiny chunk instead of blocking AudioTrack rendering.
        if (!lock.tryLock()) return
        try {
            if (mediaKey.isNotEmpty() && mediaKey != trackKey) {
                trackKey = mediaKey
                writeIndex = 0
                count = 0
                decimAccum = 0.0
                decimCount = 0
                decimPhase = 0.0
            }
            sampleRate = sourceSampleRate
            val step = (sourceSampleRate.toDouble() / TARGET_RATE.toDouble()).coerceAtLeast(1.0)
            for (i in 0 until sampleCount) {
                val sample = samples[i]
                decimAccum += if (sample.isFinite()) sample.toDouble() else 0.0
                decimCount++
                decimPhase += 1.0
                if (decimPhase >= step) {
                    decimPhase -= step
                    val value = if (decimCount > 0) (decimAccum / decimCount).toFloat() else 0f
                    decimAccum = 0.0
                    decimCount = 0
                    ring[writeIndex] = if (value.isFinite()) value else 0f
                    writeIndex = (writeIndex + 1) % MAX_SAMPLES
                    if (count < MAX_SAMPLES) count++
                }
            }
        } finally {
            lock.unlock()
        }
    }

    /**
     * Extracts a [TrackEdgeProfile] representing the most recently played tail window (up to 28 s)
     * anchored at [currentPositionMs] on the track's timeline. Always call off the main thread.
     */
    fun snapshotTailProfile(
        expectedTrackKey: String,
        currentPositionMs: Long,
        durationMs: Long,
    ): TrackEdgeProfile? {
        val mono: FloatArray
        lock.lock()
        try {
            if (count < TARGET_RATE * 4) return null // Need at least 4s of audio for stable BPM/key.
            if (expectedTrackKey.isNotEmpty() && trackKey.isNotEmpty() && expectedTrackKey != trackKey) {
                return null
            }
            mono = FloatArray(count)
            val start = if (count < MAX_SAMPLES) 0 else writeIndex
            val firstPart = min(count, MAX_SAMPLES - start)
            System.arraycopy(ring, start, mono, 0, firstPart)
            if (firstPart < count) {
                System.arraycopy(ring, 0, mono, firstPart, count - firstPart)
            }
        } finally {
            lock.unlock()
        }
        val windowDurationMs = (mono.size.toLong() * 1_000L) / TARGET_RATE
        val windowStartMs = (currentPositionMs - windowDurationMs).coerceAtLeast(0L)
        return analyzeAudioWindowPcm(
            mono = mono,
            sampleRate = TARGET_RATE,
            windowStartMs = windowStartMs,
            trackDurationMs = durationMs.coerceAtLeast(currentPositionMs),
            isHeadWindow = false,
            liveObservedOnly = true,
        )
    }
}

/**
 * Per-deck zero-allocation Media3 [AudioProcessor] powering 松果 SONG's Smart AutoMix DSP:
 * - Complementary 3-band DJ isolator (`low < 180 Hz`, `mid 180..3200 Hz`, `high > 3200 Hz`) with
 *   exact mathematical unity reconstruction (`low + mid + high == x`) for clean Bass Swap.
 * - Optional Cytomic TPT 2-pole sweepable High-Pass / Low-Pass DJ filter (click-free modulation).
 * - Smooth loudness trim gain + gentle soft-clipper above `0.94` full-scale.
 * - Zipper-free exponential parameter smoothing and zero-math passthrough when neutral.
 * - Optional lightweight tap into [LiveTailAcousticTracker] when `AUTO_MIX` is enabled.
 */
@UnstableApi
internal class SmartMixAudioProcessor(
    private val isActiveDeck: () -> Boolean,
    private val liveTailTracker: LiveTailAcousticTracker? = null,
    private val currentMediaKey: () -> String = { "" },
) : BaseAudioProcessor() {

    companion object {
        private const val LOW_CROSSOVER_HZ = 180f
        private const val HIGH_CROSSOVER_HZ = 3_200f
        private const val MAX_CHANNELS = 8
        private const val MIN_SAMPLE_RATE = 4_000
        private const val MAX_SAMPLE_RATE = 384_000
        private const val DENORMAL_FLOOR = 1e-18f
        private const val SOFT_CLIP_THRESHOLD = 0.94f

        private fun sanitizeFilterState(v: Float): Float =
            if (!v.isFinite() || abs(v) < DENORMAL_FLOOR) 0f else v.coerceIn(-16f, 16f)

        private fun sanitizeParam(v: Float, fallback: Float, minVal: Float, maxVal: Float): Float =
            if (v.isFinite()) v.coerceIn(minVal, maxVal) else fallback
    }

    @Volatile
    private var targetState: SmartMixDspState = SmartMixDspState.NEUTRAL

    // Smoothed live parameters (only accessed on the audio rendering thread).
    private var curLoudness = 1f
    private var curLow = 1f
    private var curMid = 1f
    private var curHigh = 1f
    private var curHpfHz = SmartMixDspState.NEUTRAL_HPF_HZ
    private var curLpfHz = SmartMixDspState.NEUTRAL_LPF_HZ

    // 1-pole complementary 3-band crossover filter states per channel.
    private val lpLowState = FloatArray(MAX_CHANNELS)
    private val lpHighState = FloatArray(MAX_CHANNELS)

    // Cytomic TPT SVF states for optional HPF & LPF DJ filter sweeps.
    private val hpfIc1 = FloatArray(MAX_CHANNELS)
    private val hpfIc2 = FloatArray(MAX_CHANNELS)
    private val lpfIc1 = FloatArray(MAX_CHANNELS)
    private val lpfIc2 = FloatArray(MAX_CHANNELS)

    // Reusable mono scratch buffer for live tail tracking (zero per-frame heap allocation).
    private var monoScratch = FloatArray(2048)

    // Cached crossover coefficients for current sample rate.
    private var lowAlpha = 0.025f
    private var highAlpha = 0.36f
    private var paramSmoothPerBlock = 0.25f

    fun setDspState(state: SmartMixDspState) {
        targetState = state
    }

    fun resetToNeutral() {
        targetState = SmartMixDspState.NEUTRAL
    }

    internal fun currentTargetState(): SmartMixDspState = targetState

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val supportedEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!supportedEncoding || inputAudioFormat.sampleRate !in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE ||
            inputAudioFormat.channelCount !in 1..MAX_CHANNELS
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        val sr = inputAudioFormat.sampleRate.toDouble()
        lowAlpha = (1.0 - exp(-2.0 * PI * LOW_CROSSOVER_HZ / sr)).toFloat().coerceIn(0.001f, 0.99f)
        highAlpha = (1.0 - exp(-2.0 * PI * HIGH_CROSSOVER_HZ / sr)).toFloat().coerceIn(0.01f, 0.99f)
        paramSmoothPerBlock = (1.0 - exp(-64.0 / (sr * 0.012))).toFloat().coerceIn(0.05f, 0.6f)
        clearFilterMemory()
        return inputAudioFormat
    }

    override fun onFlush() {
        clearFilterMemory()
        val snap = targetState
        curLoudness = snap.loudnessGain
        curLow = snap.lowGain
        curMid = snap.midGain
        curHigh = snap.highGain
        curHpfHz = snap.highPassHz
        curLpfHz = snap.lowPassHz
    }

    override fun onReset() {
        clearFilterMemory()
        targetState = SmartMixDspState.NEUTRAL
        curLoudness = 1f
        curLow = 1f
        curMid = 1f
        curHigh = 1f
        curHpfHz = SmartMixDspState.NEUTRAL_HPF_HZ
        curLpfHz = SmartMixDspState.NEUTRAL_LPF_HZ
    }

    private fun clearFilterMemory() {
        lpLowState.fill(0f)
        lpHighState.fill(0f)
        hpfIc1.fill(0f)
        hpfIc2.fill(0f)
        lpfIc1.fill(0f)
        lpfIc2.fill(0f)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val format = inputAudioFormat
        val channels = format.channelCount
        val bytesPerSample = if (format.encoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frameBytes = channels * bytesPerSample
        val frameCount = remaining / frameBytes
        if (frameCount <= 0) {
            // Never return without consuming inputBuffer: DefaultAudioSink.processBuffers loops
            // until inputBuffer is drained or output is produced; returning unconsumed causes a hang.
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val target = targetState
        val targetLoudness = sanitizeParam(target.loudnessGain, 1f, 0.25f, 2.5f)
        val targetLow = sanitizeParam(target.lowGain, 1f, 0f, 2f)
        val targetMid = sanitizeParam(target.midGain, 1f, 0f, 2f)
        val targetHigh = sanitizeParam(target.highGain, 1f, 0f, 2f)
        val targetHpf = sanitizeParam(target.highPassHz, SmartMixDspState.NEUTRAL_HPF_HZ, 20f, 12_000f)
        val targetLpf = sanitizeParam(target.lowPassHz, SmartMixDspState.NEUTRAL_LPF_HZ, 180f, SmartMixDspState.NEUTRAL_LPF_HZ)
        val trackLive = liveTailTracker?.enabled == true && isActiveDeck()

        // Fast zero-math passthrough when both target and smoothed state are neutral.
        val settledNeutral = target.isNeutral &&
            abs(curLoudness - 1f) < 0.002f &&
            abs(curLow - 1f) < 0.002f &&
            abs(curMid - 1f) < 0.002f &&
            abs(curHigh - 1f) < 0.002f &&
            curHpfHz <= SmartMixDspState.NEUTRAL_HPF_HZ + 2f &&
            curLpfHz >= SmartMixDspState.NEUTRAL_LPF_HZ - 200f

        if (settledNeutral) {
            if (trackLive) {
                feedLiveTracker(inputBuffer, format, frameCount)
            }
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val processBytes = frameCount * frameBytes
        val out = replaceOutputBuffer(processBytes).order(ByteOrder.LITTLE_ENDIAN)
        val input = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        val isFloat = format.encoding == C.ENCODING_PCM_FLOAT
        val sr = format.sampleRate.toFloat()
        val invChannels = 1f / channels.toFloat()

        if (trackLive && monoScratch.size < frameCount) {
            monoScratch = FloatArray(frameCount)
        }

        // Update block-smoothed filter coefficients every 64 frames to keep CPU tiny & sweeps zipper-free.
        var hpfA1 = 0f
        var hpfA2 = 0f
        var hpfA3 = 0f
        var hpfActive = false
        var lpfA1 = 0f
        var lpfA2 = 0f
        var lpfA3 = 0f
        var lpfActive = false
        val kButterworth = 1.4142135f // 1 / Q for Q = 0.7071 (flat Butterworth passband)

        var frame = 0
        while (frame < frameCount) {
            val blockEnd = min(frame + 64, frameCount)
            val s = paramSmoothPerBlock
            curLoudness = sanitizeParam(curLoudness + (targetLoudness - curLoudness) * s, 1f, 0.25f, 2.5f)
            curLow = sanitizeParam(curLow + (targetLow - curLow) * s, 1f, 0f, 2f)
            curMid = sanitizeParam(curMid + (targetMid - curMid) * s, 1f, 0f, 2f)
            curHigh = sanitizeParam(curHigh + (targetHigh - curHigh) * s, 1f, 0f, 2f)
            curHpfHz = sanitizeParam(curHpfHz + (targetHpf - curHpfHz) * s, SmartMixDspState.NEUTRAL_HPF_HZ, 20f, 12_000f)
            curLpfHz = sanitizeParam(curLpfHz + (targetLpf - curLpfHz) * s, SmartMixDspState.NEUTRAL_LPF_HZ, 180f, SmartMixDspState.NEUTRAL_LPF_HZ)

            hpfActive = curHpfHz > SmartMixDspState.NEUTRAL_HPF_HZ + 3f
            if (hpfActive) {
                val fc = curHpfHz.coerceIn(20f, (sr * 0.42f).coerceAtLeast(25f))
                val g = tan(PI * fc.toDouble() / sr.toDouble()).toFloat()
                if (g.isFinite()) {
                    hpfA1 = 1f / (1f + g * (g + kButterworth))
                    hpfA2 = g * hpfA1
                    hpfA3 = g * hpfA2
                } else {
                    hpfActive = false
                }
            }
            lpfActive = curLpfHz < SmartMixDspState.NEUTRAL_LPF_HZ - 250f
            if (lpfActive) {
                val fc = curLpfHz.coerceIn(180f, (sr * 0.45f).coerceAtLeast(200f))
                val g = tan(PI * fc.toDouble() / sr.toDouble()).toFloat()
                if (g.isFinite()) {
                    lpfA1 = 1f / (1f + g * (g + kButterworth))
                    lpfA2 = g * lpfA1
                    lpfA3 = g * lpfA2
                } else {
                    lpfActive = false
                }
            }

            val needEq = abs(curLow - 1f) > 0.002f || abs(curMid - 1f) > 0.002f || abs(curHigh - 1f) > 0.002f
            val gain = curLoudness
            val gLow = curLow
            val gMid = curMid
            val gHigh = curHigh
            val aLow = lowAlpha
            val aHigh = highAlpha

            for (f in frame until blockEnd) {
                var monoSum = 0f
                for (ch in 0 until channels) {
                    val rawCandidate = if (isFloat) {
                        input.float
                    } else {
                        input.short.toFloat() * (1f / 32768f)
                    }
                    val raw = if (rawCandidate.isFinite()) rawCandidate.coerceIn(-4f, 4f) else 0f
                    if (trackLive) monoSum += raw

                    // 1. Complementary 3-band split: low + mid + high == raw identically.
                    val low = sanitizeFilterState(lpLowState[ch] + aLow * (raw - lpLowState[ch]))
                    lpLowState[ch] = low
                    val rest = raw - low
                    val lowOfRest = sanitizeFilterState(lpHighState[ch] + aHigh * (rest - lpHighState[ch]))
                    lpHighState[ch] = lowOfRest
                    val high = rest - lowOfRest
                    val mid = lowOfRest

                    var sample = if (needEq) {
                        low * gLow + mid * gMid + high * gHigh
                    } else {
                        raw
                    }

                    // 2. Optional Cytomic TPT 2-pole HPF sweep (smoothly clears mud on exit).
                    if (hpfActive) {
                        val v3 = sample - hpfIc2[ch]
                        val v1 = hpfA1 * hpfIc1[ch] + hpfA2 * v3
                        val v2 = hpfIc2[ch] + hpfA2 * hpfIc1[ch] + hpfA3 * v3
                        hpfIc1[ch] = sanitizeFilterState(2f * v1 - hpfIc1[ch])
                        hpfIc2[ch] = sanitizeFilterState(2f * v2 - hpfIc2[ch])
                        sample = sample - kButterworth * v1 - v2
                    } else {
                        hpfIc1[ch] = sanitizeFilterState(hpfIc1[ch] * 0.9f)
                        hpfIc2[ch] = sanitizeFilterState(hpfIc2[ch] * 0.9f)
                    }

                    // 3. Optional Cytomic TPT 2-pole LPF bloom (silky DJ intro reveal).
                    if (lpfActive) {
                        val v3 = sample - lpfIc2[ch]
                        val v1 = lpfA1 * lpfIc1[ch] + lpfA2 * v3
                        val v2 = lpfIc2[ch] + lpfA2 * lpfIc1[ch] + lpfA3 * v3
                        lpfIc1[ch] = sanitizeFilterState(2f * v1 - lpfIc1[ch])
                        lpfIc2[ch] = sanitizeFilterState(2f * v2 - lpfIc2[ch])
                        sample = v2
                    } else {
                        lpfIc1[ch] = sanitizeFilterState(lpfIc1[ch] * 0.9f)
                        lpfIc2[ch] = sanitizeFilterState(lpfIc2[ch] * 0.9f)
                    }

                    // 4. Loudness trim + transparent soft-clip protection.
                    sample *= gain
                    if (!sample.isFinite()) sample = 0f
                    val absS = abs(sample)
                    if (absS > SOFT_CLIP_THRESHOLD) {
                        val excess = absS - SOFT_CLIP_THRESHOLD
                        val clipped = SOFT_CLIP_THRESHOLD + (1f - SOFT_CLIP_THRESHOLD) * tanh((excess / (1f - SOFT_CLIP_THRESHOLD)).toDouble()).toFloat()
                        sample = if (sample >= 0f) clipped else -clipped
                    }
                    val safeSample = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f

                    if (isFloat) {
                        out.putFloat(safeSample)
                    } else {
                        val pcm16 = (safeSample * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                        out.putShort(pcm16)
                    }
                }
                if (trackLive) {
                    monoScratch[f] = monoSum * invChannels
                }
            }
            frame = blockEnd
        }

        if (trackLive) {
            liveTailTracker?.offerMonoSamples(currentMediaKey(), format.sampleRate, monoScratch, frameCount)
        }
        inputBuffer.position(inputBuffer.position() + processBytes)
        out.flip()
    }

    private fun feedLiveTracker(
        inputBuffer: ByteBuffer,
        format: AudioProcessor.AudioFormat,
        frameCount: Int,
    ) {
        val tracker = liveTailTracker ?: return
        if (monoScratch.size < frameCount) monoScratch = FloatArray(frameCount)
        val dup = inputBuffer.slice().order(ByteOrder.LITTLE_ENDIAN)
        val channels = format.channelCount
        val invChannels = 1f / channels.toFloat()
        if (format.encoding == C.ENCODING_PCM_FLOAT) {
            for (f in 0 until frameCount) {
                var sum = 0f
                for (ch in 0 until channels) sum += dup.float
                monoScratch[f] = sum * invChannels
            }
        } else {
            for (f in 0 until frameCount) {
                var sum = 0f
                for (ch in 0 until channels) sum += dup.short.toFloat() * (1f / 32768f)
                monoScratch[f] = sum * invChannels
            }
        }
        tracker.offerMonoSamples(currentMediaKey(), format.sampleRate, monoScratch, frameCount)
    }
}

/** Smoothly maps decibel delta to bounded linear loudness trim gain. */
internal fun dbToLoudnessGain(dbDelta: Float): Float {
    val clampedDb = dbDelta.coerceIn(-4.5f, 4.0f)
    return exp(clampedDb * (ln(10.0) / 20.0)).toFloat().coerceIn(0.58f, 1.58f)
}
