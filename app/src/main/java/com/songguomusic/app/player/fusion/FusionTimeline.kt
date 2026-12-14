package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * The decoder still consumes the complete two original periods. Their common
 * overlap is emitted once. The UI clock follows the audible song, not the number
 * of bytes the decoder has read ahead. Times in this class are microseconds.
 */
internal class FusionTimeline(
    val startUs: Long,
    val durationUs: Long,
    val resumeUs: Long,
    val lengthUs: Long,
    val bpmA: Double,
    val bpmB: Double,
    val splitBeat: Int = 24,
    // A free-time transition has no tempo ramp. Preserve its measured split in samples' time
    // instead of rounding to a beat or pretending we know the tempo.
    val nativeSplitUs: Long = 0L,
) {
    private val slope = (bpmB - bpmA) / lengthUs
    val native: Boolean get() = nativeSplitUs > 0L
    val splitUs = if (native) nativeSplitUs else if (bpmA in 60.0..170.0 && bpmB in 60.0..170.0 && lengthUs > 0 &&
        splitBeat in 1..88 && bpmA*bpmA + 120e6*slope*splitBeat > 0.0)
        (120e6 * splitBeat / (bpmA + sqrt(bpmA*bpmA + 120e6*slope*splitBeat))).roundToLong()
    else 0L
    val savedUs = durationUs + resumeUs - startUs - lengthUs
    val valid = startUs > 0 && splitUs in 1 until lengthUs &&
        (if (native) splitBeat == 0 && bpmA == 0.0 && bpmB == 0.0 &&
            splitUs < durationUs - startUs && lengthUs - splitUs < resumeUs
         else nativeSplitUs == 0L) &&
        mediaUs(startUs + splitUs) >= durationUs && savedUs > 0 &&
        // Media3 may wait for the last 10 s before reading the next period.
        // Keep enough room for the AudioTrack's queued buffers.
        durationUs - mediaUs(startUs + splitUs - 1) in 0..9_150_000L

    // A seek supplies the unwarped source position. Invert the outgoing tempo
    // ramp to enter the very same bridge used during uninterrupted playback.
    fun bridgePositionUs(sourceUs: Long): Long {
        if (native) return maxOf(startUs, sourceUs)
        val x = (sourceUs - startUs).coerceAtLeast(0L)
        return startUs + (2.0 * x / (1.0 + sqrt(1.0 + 2.0 * slope * x / bpmA))).roundToLong()
    }

    fun canEnter(sourceUs: Long): Boolean =
        valid && sourceUs <= mediaUs(startUs + splitUs - 1) - 600_000L

    /** Playback after a seek starts with ordinary decoder time. Never warp
     * the audio already buffered, or replay the ramp that was skipped. */
    inner class Entry(sourceUs: Long) {
        val sourceStart = max(startUs, sourceUs)
        val bridgeStart = bridgePositionUs(sourceStart)
        val shiftUs = sourceStart - bridgeStart
        val saving = savedUs - shiftUs
        fun writeAt(inputUs: Long): Long = when {
            inputUs >= durationUs -> writtenUs(inputUs)
            inputUs <= sourceStart -> bridgeStart
            else -> bridgeStart + (inputUs - sourceStart) * (startUs + splitUs - bridgeStart) /
                (durationUs - sourceStart)
        }
        fun position(outputUs: Long): Long =
            if (outputUs < sourceStart) outputUs else mediaUs(outputUs - shiftUs)
    }

    // Distribute input consumption across the actual output so that neither
    // the decoder nor the audio thread has to skip a burst of seconds at once.
    fun writtenUs(sourceUs: Long): Long = when {
        sourceUs <= startUs -> sourceUs
        sourceUs < durationUs -> startUs + (sourceUs-startUs)*splitUs/(durationUs-startUs)
        sourceUs < durationUs+resumeUs -> startUs + splitUs +
            (sourceUs-durationUs)*(lengthUs-splitUs)/resumeUs
        else -> sourceUs - savedUs
    }

    fun mediaUs(playedUs: Long): Long {
        val t = playedUs - startUs
        return when {
            t <= 0 -> playedUs
            native && t < splitUs -> playedUs
            native -> playedUs + savedUs
            t < splitUs -> startUs + (t * (1 + slope * t / (2*bpmA))).roundToLong()
            t < lengthUs -> {
                val left = lengthUs - t
                durationUs + resumeUs - (left * (1 - slope * left / (2*bpmB))).roundToLong()
            }
            else -> playedUs + savedUs
        }
    }
}
