package com.songguomusic.app.lyrics

import kotlin.math.abs

/**
 * Frame-paced monotonic clock for word-by-word lyric ink rendering.
 *
 * Media3 dynamic scheduling and DSP audio offload can refresh [ExoPlayer.currentPosition] in
 * discrete 50-500 ms bursts or with minor AudioTrack timestamp jitter. This clock extrapolates
 * smoothly at every display vsync (`withFrameNanos`) using the exact monotonic frame delta and
 * gently phase-locks back to fresh audio clock samples without backward steps or visible jumps.
 */
internal class SmoothLyricClock(
    private val snapThresholdMs: Double = DEFAULT_SNAP_THRESHOLD_MS,
    private val backwardSnapThresholdMs: Double = DEFAULT_BACKWARD_SNAP_THRESHOLD_MS,
    private val maxStaleExtrapolationMs: Double = DEFAULT_MAX_STALE_EXTRAPOLATION_MS,
) {
    private var anchored = false
    private var displayMs = 0.0
    private var lastFrameNanos = 0L
    private var lastRawMs = 0L
    private var lastRawChangeNanos = 0L
    private var pendingDriftMs = 0.0

    fun reset() {
        anchored = false
        displayMs = 0.0
        lastFrameNanos = 0L
        lastRawMs = 0L
        lastRawChangeNanos = 0L
        pendingDriftMs = 0.0
    }

    fun sample(
        frameNanos: Long,
        rawPositionMs: Long,
        isPlaying: Boolean,
        playbackSpeed: Float = 1f,
    ): Double {
        val clampedRaw = rawPositionMs.coerceAtLeast(0L)
        val rawDouble = clampedRaw.toDouble()
        if (!isPlaying || !anchored) {
            anchored = true
            displayMs = rawDouble
            lastFrameNanos = frameNanos
            lastRawMs = clampedRaw
            lastRawChangeNanos = frameNanos
            pendingDriftMs = 0.0
            return displayMs
        }

        val dtMs = ((frameNanos - lastFrameNanos) / 1_000_000.0).coerceIn(0.0, MAX_FRAME_DELTA_MS)
        lastFrameNanos = frameNanos
        val speed = playbackSpeed.takeIf { it.isFinite() && it > 0.05f }?.toDouble() ?: 1.0
        val baseStep = dtMs * speed

        val rawChanged = clampedRaw != lastRawMs
        if (rawChanged) {
            lastRawMs = clampedRaw
            lastRawChangeNanos = frameNanos
            val predictedMs = displayMs + baseStep
            val errorMs = rawDouble - predictedMs
            if (abs(errorMs) >= snapThresholdMs || rawDouble < displayMs - backwardSnapThresholdMs) {
                displayMs = rawDouble
                pendingDriftMs = 0.0
                return displayMs
            }
            pendingDriftMs = errorMs
        }

        val staleMs = ((frameNanos - lastRawChangeNanos) / 1_000_000.0).coerceAtLeast(0.0)
        if (staleMs > maxStaleExtrapolationMs) {
            // Audio position has genuinely stopped advancing (e.g., buffer underrun); hold steady.
            return displayMs
        }

        val correction = if (baseStep > 0.0) {
            pendingDriftMs.coerceIn(-MAX_SLOWDOWN_RATIO * baseStep, MAX_SPEEDUP_RATIO * baseStep)
        } else 0.0
        pendingDriftMs -= correction
        displayMs = (displayMs + baseStep + correction).coerceAtLeast(0.0)
        return displayMs
    }

    companion object {
        internal const val DEFAULT_SNAP_THRESHOLD_MS = 220.0
        internal const val DEFAULT_BACKWARD_SNAP_THRESHOLD_MS = 180.0
        internal const val DEFAULT_MAX_STALE_EXTRAPOLATION_MS = 1_200.0
        private const val MAX_FRAME_DELTA_MS = 100.0
        private const val MAX_SLOWDOWN_RATIO = 0.18
        private const val MAX_SPEEDUP_RATIO = 0.22
    }
}
