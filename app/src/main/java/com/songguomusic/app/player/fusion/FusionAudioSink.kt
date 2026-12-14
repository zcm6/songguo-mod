package com.songguomusic.app.player.fusion

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.*

/** Bridge-relative interval [firstMs, lastMs) and time with energy from both sources. */
internal data class FusionLayers(val firstMs: Int, val lastMs: Int, val dualMs: Int)

internal class FusionOffer(
    val time: FusionTimeline,
    val samples: FloatArray,
    val layers: FusionLayers? = null,
)

/** One port per deck. No reference to a player, Activity, Uri or account. */
internal class FusionPort {
    val offered = AtomicReference<FusionOffer?>()
    @Volatile var mixing = false
    @Volatile var playable = false
    @Volatile var state = "idle"
    @Volatile var renderedMs = 0L
    @Volatile var joins = 0
    @Volatile var enteredMs = 0L
    @Volatile var reuse = "none"
    @Volatile var prepareMs = 0L
    @Volatile var strategy = "none"
    @Volatile var retries = 0
    @Volatile var windowMs = 0L
    @Volatile var grid = "none"
    @Volatile var startMs = 0L
    @Volatile var lengthMs = 0L
    @Volatile var dualMs = -1
    @Volatile var layerMs = -1
    fun disarm() { offered.set(null) }
}

/**
 * Sits before the spectrum/immersive tap. Only the two overlapped parts are
 * replaced. Native decoders, stream identities, session and AudioTrack remain
 * in place. Media3 can retry a codec buffer; retain our buffer until accepted.
 */
@UnstableApi
internal class FusionAudioSink(sink: AudioSink, private val port: FusionPort) : ForwardingAudioSink(sink) {
    private var streamUs = 0L
    private var debtUs = 0L
    private var originUs = 0L
    private var route: FusionOffer? = null
    private var sampleRate = 0
    private var encoding = 0
    private var channels = 0
    private var bytes = 0
    private var scratch = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    private var pending = false
    private var pendingUs = 0L
    // Count accepted/generated output in the sink's frame domain. Repeated
    // microsecond rounding shifts the interpolator's phase across codec packets.
    private var bridgeFrames = 0
    private var completed = false
    private var bypassPending = false
    private lateinit var entry: FusionTimeline.Entry

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val f = audioSinkConfig.format
        val rateChanged = sampleRate != 0 && sampleRate != f.sampleRate
        sampleRate = f.sampleRate
        encoding = f.pcmEncoding
        channels = f.channelCount
        bytes = bytesPerFrame(f)
        port.playable = bytes > 0
        if (!port.playable || rateChanged) {
            // A decoder may report a different format from the analysis extractor.
            // Never leave a half-finished clock map applied to raw passthrough.
            port.disarm()
            if (route != null || debtUs != 0L) {
                clearClock()
                super.handleDiscontinuity()
            }
        }
        super.configure(audioSinkConfig)
    }

    private fun bytesPerFrame(f: Format): Int {
        if (f.sampleMimeType != MimeTypes.AUDIO_RAW || channels !in 1..2 ||
            sampleRate !in 32000..192000 || f.encoderDelay > 0 || f.encoderPadding > 0) return 0
        return channels * when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
    }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        streamUs = outputStreamOffsetUs
        super.setOutputStreamOffsetUs(outputStreamOffsetUs - debtUs)
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val clock = super.getCurrentPositionUs(sourceEnded)
        if (clock == AudioSink.CURRENT_POSITION_NOT_SET) return clock
        val src = clock + debtUs
        val time = route?.time ?: return src
        val played = src-originUs
        val pos = entry.position(played) + originUs
        if (completed && played >= time.startUs + time.lengthUs + entry.shiftUs) {
            debtUs += entry.saving
            route = null
            port.renderedMs = time.lengthUs/1000
            port.joins++
            port.state = "joined"
            port.mixing = false
            super.setOutputStreamOffsetUs(streamUs-debtUs)
        }
        return pos
    }

    private fun passthrough(buffer: ByteBuffer, pts: Long, units: Int): Boolean {
        val done = super.handleBuffer(buffer, if (pts == C.TIME_UNSET) pts else pts - debtUs, units)
        bypassPending = !done
        return done
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (pending) return drain(buffer, encodedAccessUnitCount)
        // Never replace a partially consumed decoder buffer on an AudioSink retry.
        if (bypassPending || bytes == 0 || presentationTimeUs == C.TIME_UNSET || buffer.remaining() == 0) {
            return passthrough(buffer,presentationTimeUs,encodedAccessUnitCount)
        }
        val frames = buffer.remaining()/bytes
        val sizeUs = us(frames)
        if (route == null) {
            val offer = port.offered.get()
            if (offer != null && presentationTimeUs-streamUs + sizeUs > offer.time.startUs &&
                port.offered.compareAndSet(offer,null)) {
                if (offer.time.canEnter(presentationTimeUs - streamUs)) {
                    originUs = streamUs
                    entry = offer.time.Entry(presentationTimeUs - streamUs)
                    bridgeFrames = 0
                    route = offer
                    completed = false
                    port.enteredMs = (entry.bridgeStart - offer.time.startUs) / 1000
                    port.renderedMs = port.enteredMs
                    port.mixing = true
                    port.state = "rendering"
                } else port.state = "late"
            }
        }
        val offer = route ?: return passthrough(buffer,presentationTimeUs,encodedAccessUnitCount)
        val t = offer.time
        val fromUs = presentationTimeUs - originUs
        val toUs = fromUs + sizeUs
        val stopUs = t.durationUs + t.resumeUs
        if (completed || fromUs >= stopUs) {
            completed = true
            return super.handleBuffer(buffer,presentationTimeUs-debtUs-entry.saving,encodedAccessUnitCount)
        }
        val head = frame(t.startUs-fromUs).coerceIn(0,frames)
        val tail = frame(toUs-stopUs).coerceIn(0,frames-head)
        val end = entry.writeAt(min(stopUs,toUs))
        val count = (frame(end-entry.bridgeStart) - bridgeFrames).coerceAtLeast(0)
        val need = (head+count+tail)*bytes
        if (need == 0) {
            buffer.position(buffer.limit())
            return true
        }
        if (scratch.capacity() < need) {
            scratch = ByteBuffer.allocateDirect(max(need,65536)).order(ByteOrder.nativeOrder())
        }
        scratch.clear()
        if (head>0) copy(buffer,buffer.position(),head*bytes)
        val samples = offer.samples
        val step = 48000.0/sampleRate
        val firstSample = (entry.bridgeStart - t.startUs) * .048
        val rampFrames = if (bridgeFrames == 0 && entry.sourceStart > t.startUs)
            min(frame(24_000L), min(frames-head, count)) else 0
        val dryInput = if (rampFrames > 0) buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN) else buffer
        for (i in 0 until count) {
            val at = firstSample + (bridgeFrames + i) * step
            val f = at.toInt().coerceIn(0,samples.size/2-2)
            val w = (at-f).toFloat().coerceIn(0f,1f)
            val l = samples[2*f] + w*(samples[2*f+2]-samples[2*f])
            val r = samples[2*f+1] + w*(samples[2*f+3]-samples[2*f+1])
            // At a late join the decoder and WSOLA phases can differ. Keep
            // the current waveform at the cut and blend within this buffer.
            if (i < rampFrames && rampFrames > 1) {
                val blend = (.5 - .5 * cos(PI * i / (rampFrames - 1))).toFloat()
                val pos = buffer.position() + (head + i) * bytes
                val dry = sample(dryInput, pos)
                if (channels == 1) put(dry + blend*((l+r)*.5f-dry))
                else {
                    val right = sample(dryInput, pos + bytes / 2)
                    put(dry + blend*(l-dry))
                    put(right + blend*(r-right))
                }
            } else if (channels==1) put((l+r)*.5f) else { put(l);put(r) }
        }
        if (tail>0) copy(buffer,buffer.limit()-tail*bytes,tail*bytes)
        scratch.flip()
        pendingUs = originUs + entry.sourceStart + us(bridgeFrames-head) - debtUs
        pending = true
        bridgeFrames += count
        port.renderedMs = (entry.bridgeStart - t.startUs + us(bridgeFrames))/1000
        if (tail > 0 || toUs >= stopUs) completed = true
        return drain(buffer,encodedAccessUnitCount)
    }

    private fun copy(original: ByteBuffer,start: Int,size: Int) {
        val slice = original.duplicate()
        slice.position(start)
        slice.limit(start+size)
        scratch.put(slice)
    }
    private fun frame(us: Long) = (us*sampleRate/1e6).roundToInt()
    private fun us(frames: Int) = (frames*1e6/sampleRate).roundToLong()
    private fun sample(input: ByteBuffer, pos: Int): Float = when (encoding) {
        C.ENCODING_PCM_16BIT -> input.getShort(pos) / 32768f
        C.ENCODING_PCM_24BIT -> ((input.get(pos).toInt() and 255) or
            ((input.get(pos+1).toInt() and 255) shl 8) or (input.get(pos+2).toInt() shl 16)) / 8388608f
        C.ENCODING_PCM_32BIT -> input.getInt(pos) / 2147483648f
        C.ENCODING_PCM_FLOAT -> input.getFloat(pos)
        else -> 0f
    }

    private fun put(v: Float) {
        when (encoding) {
            C.ENCODING_PCM_16BIT -> scratch.putShort((v*32767).roundToInt().toShort())
            C.ENCODING_PCM_FLOAT -> scratch.putFloat(v)
            C.ENCODING_PCM_24BIT -> {
                val bits = (v*8388607).roundToInt()
                scratch.put(bits.toByte()).put((bits shr 8).toByte()).put((bits shr 16).toByte())
            }
            C.ENCODING_PCM_32BIT -> scratch.putInt((v*2147483647.0).roundToInt())
        }
    }

    private fun drain(buffer: ByteBuffer, count: Int): Boolean {
        if (!super.handleBuffer(scratch,pendingUs,count)) return false
        pending = false
        buffer.position(buffer.limit())
        return true
    }

    private fun clearClock() {
        if (route != null || port.state == "joined") {
            port.state = "flushed"
            port.renderedMs = 0L
        }
        pending = false
        bypassPending = false
        completed = false
        route = null
        port.mixing = false
        debtUs = 0L
        super.setOutputStreamOffsetUs(streamUs)
    }
    override fun flush() {
        clearClock()
        super.flush()
    }
    override fun reset() {
        clearClock()
        port.disarm()
        port.playable = false
        super.reset()
    }
}
