package com.songguomusic.app.ui.motion

import androidx.compose.ui.geometry.Offset

internal const val CenteredBackEndScale = .84f

internal data class PageReturnFrame(val departure: Float, val previewScale: Float)

/** The small preview pull follows the opener instead of the system's swipe edge. */
internal fun sourceBackPreviewOffset(center: Offset, target: Offset?, scale: Float): Offset =
    if (target == null) Offset.Zero else (target - center) * (2f * (1f - scale))

/** One source-to-page position survives an entry interrupted by a committed return.
 *
 * Navigation owns separate entry and exit clocks. Switching directly from entry to `1 - exit`
 * assumes the page reached full size, which can expand a half-open card before it closes. The
 * committed return starts at the presented entry position and its response velocity, then uses
 * only the remaining Navigation clock. No extra frame loop or transition lifetime is introduced.
 */
internal class PageSurfaceProgress {
    private var sampled = false
    private var lastEntry = 0f
    private var returnStart: Float? = null
    private var returnClock = 0f
    private var returnDurationNanos = 0L
    private var returnVelocity = 0f
    private var returnResponse: FloatResponseSpringSpec? = null

    val returningFromPartialEntry: Boolean
        get() = returnStart?.let { it < .9999f } == true

    fun frame(entry: Float, closingClock: Float, committedReturn: Boolean,
        motion: SongMotionScheme = SongMotionScheme()): Float {
        val arriving = if (entry.isFinite()) entry.coerceIn(0f, 1f) else 0f
        val clock = if (closingClock.isFinite()) closingClock.coerceIn(0f, 1f) else 0f
        if (!committedReturn) {
            returnStart = null
            returnResponse = null
        } else if (!motion.spatialMotionEnabled) {
            // Keep an Off endpoint latched if motion is re-enabled before NavHost disposes it.
            returnStart = 0f
            returnResponse = null
        } else if (returnStart == null) {
            val start = if (sampled) lastEntry else arriving
            returnStart = start
            returnClock = clock
            val remainingExactMillis = motion.durationMillis(SongMotionDurations.SURFACE_CLOSE) * (1f - clock)
            val remainingMillis = remainingExactMillis.toInt().coerceAtLeast(1)
            returnDurationNanos = remainingMillis.toLong() * 1_000_000L
            // Correct the sub-millisecond quantization of the finite spec's duration. Its
            // synthetic clock must still have the same physical first derivative as entry.
            returnVelocity = entryVelocity(start, motion) * remainingExactMillis / remainingMillis
            returnResponse = FloatResponseSpringSpec(remainingMillis, responsePeriodSeconds(remainingMillis))
        }
        lastEntry = arriving
        sampled = true
        val start = returnStart ?: return arriving
        if (start == 0f || clock >= 1f) return 0f
        val travel = ((clock - returnClock) / (1f - returnClock).coerceAtLeast(.001f)).coerceIn(0f, 1f)
        val elapsed = (travel.toDouble() * returnDurationNanos).toLong()
        return returnResponse?.getValueFromNanos(elapsed, start, 0f, returnVelocity)
            ?.coerceIn(0f, 1f) ?: 0f
    }

    /** Entry is a monotonic, zero-initial-velocity response. Resolve its velocity once at commit;
     * doing this from the known clock avoids cadence-dependent derivatives from draw sampling.
     * Both responses use Compose time, so the platform duration scale must not be applied again.
     */
    private fun entryVelocity(progress: Float, motion: SongMotionScheme): Float {
        if (progress <= 0f || progress >= 1f) return 0f
        val duration = motion.durationMillis(SongMotionDurations.SURFACE_OPEN)
        val response = FloatResponseSpringSpec(duration,
            responsePeriodSeconds(SongMotionDurations.SURFACE_OPEN) / motion.effectiveAnimationSpeed)
        var low = 0L
        var high = duration.toLong() * 1_000_000L
        repeat(24) {
            val middle = low + (high - low) / 2
            if (response.getValueFromNanos(middle, 0f, 1f, 0f) < progress) low = middle else high = middle
        }
        return response.getVelocityFromNanos(low + (high - low) / 2, 0f, 1f, 0f)
    }
}

/** A tap starts travelling immediately. Only an actual Back gesture reserves a rounded preview.
 * Commit continues from its last drawn clock; cancellation retraces that preview to full size. */
internal class PageReturnMotion {
    private var previewClock = 0f
    private var backActive = false

    fun seedPreviewClock(clock: Float) {
        if (!clock.isFinite()) return
        val clamped = clock.coerceIn(0f, 1f)
        if (clamped > previewClock) previewClock = clamped
        if (clamped > 0f) backActive = true
    }

    fun frame(
        clock: Float,
        dragging: Boolean,
        exiting: Boolean,
        returning: Boolean = true,
        localPreview: Float = 0f,
    ): PageReturnFrame {
        val p = clock.coerceIn(0f, 1f)
        val local = if (localPreview.isFinite()) localPreview.coerceIn(0f, 1f) else 0f
        if (!exiting && local > 0f) {
            backActive = true
            previewClock = local
            return PageReturnFrame(0f, roundedBackScale(limitedBackPreviewProgress(local)))
        }
        if (p == 0f && !exiting && local == 0f) previewClock = 0f
        if (returning) backActive = true
        if (!backActive) return PageReturnFrame(0f, 1f)
        if (!exiting && p == 0f && local == 0f) backActive = false
        if (dragging && exiting) {
            val held = maxOf(p, local)
            previewClock = held
            return PageReturnFrame(0f, roundedBackScale(limitedBackPreviewProgress(held)))
        }
        if (!exiting) return PageReturnFrame(0f, roundedBackScale(limitedBackPreviewProgress(maxOf(p, local))))
        if (p == 1f) return PageReturnFrame(1f, 1f)
        val travel = if (p >= previewClock) {
            ((p - previewClock) / (1f - previewClock).coerceAtLeast(.001f)).coerceIn(0f, 1f)
        } else {
            // Committed after a deferred mid-entry local preview where NavHost's pop clock starts at 0.
            p
        }
        val departure = SongMotionEasings.SurfaceClose.transform(travel)
        // Keep the Navigation clock unchanged while carrying its bounded visual pose to release.
        val preview = roundedBackScale(limitedBackPreviewProgress(previewClock))
        return PageReturnFrame(departure, preview + (1f - preview) * departure)
    }
}
