package com.songguomusic.app.ui.screens.mine

import android.os.Build
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.home.HomeEdgeBounceState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

private class LibraryEdgeReturnJob { var job: Job? = null }

/** Stretch the collection's background and complete list together, below fixed page chrome.
 * The caller disables only its LazyColumn's native overscroll when [content] receives false;
 * descendant horizontal scrollers keep their original overscroll configuration. */
@Composable
internal fun LibraryEdgeBounceViewport(
    state: LazyListState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable BoxScope.(nativeOverscrollEnabled: Boolean) -> Unit,
) {
    if (Build.VERSION.SDK_INT < 31) {
        Box(modifier, propagateMinConstraints = true) { content(true) }
        return
    }

    val density = LocalDensity.current
    val bounce = remember(state, density.density) {
        HomeEdgeBounceState(with(density) { 36.dp.toPx() })
    }
    val scope = rememberCoroutineScope()
    val jobs = remember(bounce) { LibraryEdgeReturnJob() }
    val currentEnabled = rememberUpdatedState(enabled)
    val motion = rememberUpdatedState(LocalSongMotion.current)
    var heightPx by remember { mutableFloatStateOf(0f) }
    val canScroll = state.canScrollBackward || state.canScrollForward

    fun motionAllowed(): Boolean = currentEnabled.value &&
        motion.value.spatialMotionEnabled && motion.value.manualDurationScale > 0f

    fun cancelJob() { jobs.job?.cancel(); jobs.job = null }

    fun returnToRest(velocity: Float = 0f) {
        cancelJob()
        if (!motionAllowed()) {
            bounce.reset()
            return
        }
        val token = bounce.beginReturn(velocity, motion.value.spatialMotionEnabled)
        if (!bounce.isReturning) return
        jobs.job = scope.launch {
            // Keep519's first-frame integration; never wait an extra idle frame at impact.
            var previous = System.nanoTime()
            while (bounce.isReturning) {
                val next = withFrameNanos { it }
                val scale = motion.value.manualDurationScale
                if (!currentEnabled.value || !motion.value.spatialMotionEnabled || scale <= 0f) {
                    bounce.reset()
                    break
                }
                val seconds = (next - previous).coerceAtLeast(0L) / 1_000_000_000.0 / scale
                previous = next
                if (!bounce.step(seconds, token)) break
            }
            // No finally reset: an old cancelled return must not erase a newer gesture.
        }
    }

    val connection = remember(bounce, state, scope) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!motionAllowed()) return Offset.Zero
                val consumed = bounce.consumeReverse(available.y)
                if (consumed != 0f) cancelJob()
                return Offset(0f, consumed)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!motionAllowed() || heightPx <= 0f ||
                    !state.canScrollBackward && !state.canScrollForward) return Offset.Zero
                val atTop = !state.canScrollBackward
                val atBottom = !state.canScrollForward
                val edge = available.y > .5f && atTop || available.y < -.5f && atBottom
                if (!edge) return Offset.Zero
                cancelJob()
                val used = bounce.onPostScroll(available.y, source == NestedScrollSource.UserInput, atTop, atBottom)
                if (source == NestedScrollSource.UserInput && !bounce.pointerHeld) returnToRest()
                return Offset(0f, used)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                bounce.pointerReleased()
                if (!motionAllowed()) return Velocity.Zero
                if (bounce.displacementPx != 0f && available.y * bounce.displacementPx >= 0f) {
                    returnToRest(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!motionAllowed()) return Velocity.Zero
                if (bounce.displacementPx != 0f && (!bounce.isReturning || abs(available.y) > 1f)) {
                    returnToRest(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }

    LaunchedEffect(bounce, enabled, canScroll, motion.value.spatialMotionEnabled, motion.value.manualDurationScale) {
        if (!motionAllowed() || !canScroll) {
            cancelJob()
            bounce.reset()
        }
    }
    val rootBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
    val bounceActive by remember(bounce) {
        androidx.compose.runtime.derivedStateOf { bounce.displacementPx != 0f || bounce.isReturning }
    }
    DisposableEffect(rootBodyActivity, bounce) {
        val unregister = rootBodyActivity?.registerBusySource { bounceActive }
        onDispose { unregister?.invoke() }
    }
    DisposableEffect(bounce) {
        onDispose {
            jobs.job?.cancel()
            jobs.job = null
            bounce.reset()
        }
    }

    // This clip stays in viewport coordinates. Only the inner body layer stretches.
    Box(
        modifier.onSizeChanged { heightPx = it.height.toFloat() }
            .clipToBounds()
            .nestedScroll(connection)
            .pointerInput(bounce) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (!motionAllowed()) return@awaitEachGesture
                    cancelJob()
                    val pointerToken = bounce.pointerDown()
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                    // Observe without consuming. The list's fling releases synchronously;
                    // taps/cancelled no-fling drags still settle on the next frame.
                    scope.launch {
                        withFrameNanos { }
                        if (bounce.pointerHeld && bounce.pointerGeneration == pointerToken) returnToRest()
                    }
                }
            },
        propagateMinConstraints = true,
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val displacement = if (motionAllowed()) bounce.displacementPx else 0f
                scaleY = if (heightPx > 0f) 1f + abs(displacement) / heightPx else 1f
                transformOrigin = TransformOrigin(.5f, if (displacement >= 0f) 0f else 1f)
            },
            propagateMinConstraints = true,
        ) {
            content(false)
        }
    }
}
