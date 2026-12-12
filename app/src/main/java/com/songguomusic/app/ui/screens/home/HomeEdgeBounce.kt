package com.songguomusic.app.ui.screens.home

import android.os.Build
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sign

/** Home's edge displacement is transient; the actual ScrollState is never changed by the spring. */
internal class HomeEdgeBounceState(val limitPx: Float) {
    init { require(limitPx.isFinite() && limitPx > 0f) }

    var displacementPx by mutableFloatStateOf(0f)
        private set
    var velocityPxPerSecond = 0f
        private set
    var isReturning = false
        private set
    var pointerHeld = false
        private set
    var pointerGeneration = 0L
        private set
    private var animationGeneration = 0L
    private var rawPull = 0.0

    private fun invalidateReturn() {
        animationGeneration++
        isReturning = false
        velocityPxPerSecond = 0f
    }

    fun pointerDown(): Long {
        invalidateReturn()
        pointerHeld = true
        pointerGeneration++
        syncRawPull()
        return pointerGeneration
    }

    fun pointerReleased() { pointerHeld = false }

    private fun syncRawPull() {
        val distance = abs(displacementPx.toDouble()).coerceAtMost(limitPx * .999999)
        rawPull = sign(displacementPx.toDouble()) * distance * limitPx / (limitPx - distance)
    }

    private fun updatePull() {
        displacementPx = (limitPx * rawPull / (limitPx + abs(rawPull))).toFloat()
    }

    /** Return only the opposite delta needed to release the edge; the rest reaches real content. */
    fun consumeReverse(deltaY: Float): Float {
        if (!deltaY.isFinite() || displacementPx == 0f || deltaY * displacementPx >= 0f) return 0f
        invalidateReturn()
        val consumed = sign(deltaY) * min(abs(deltaY.toDouble()), abs(rawPull)).toFloat()
        rawPull += consumed
        if (abs(rawPull) < .00001) rawPull = 0.0
        updatePull()
        return consumed
    }

    /** A fling's unused delta is shown immediately but remains unconsumed so decay stops now. */
    fun onPostScroll(deltaY: Float, userInput: Boolean, atTop: Boolean, atBottom: Boolean): Float {
        if (!deltaY.isFinite() || abs(deltaY) <= .5f ||
            !(deltaY > 0f && atTop || deltaY < 0f && atBottom)) return 0f
        invalidateReturn()
        if (userInput) {
            rawPull = (rawPull + deltaY).coerceIn(-limitPx * 10000.0, limitPx * 10000.0)
            updatePull()
            return deltaY
        }
        val availableRoom = if (deltaY * displacementPx >= 0f)
            (limitPx - abs(displacementPx)).coerceAtLeast(0f) * .5f else limitPx
        val kick = sign(deltaY) * min(min(abs(deltaY) * .18f, limitPx * .20f), availableRoom)
        displacementPx = (displacementPx + kick).coerceIn(-limitPx, limitPx)
        syncRawPull()
        return 0f
    }

    /** Continue from the visible impact/pull instead of restarting its distance at zero. */
    fun beginReturn(remainingVelocity: Float, motionEnabled: Boolean): Long {
        animationGeneration++
        pointerHeld = false
        if (!motionEnabled || displacementPx == 0f) {
            reset()
            return animationGeneration
        }
        val velocity = remainingVelocity.takeIf(Float::isFinite) ?: 0f
        var scaled = (velocity * .12f).coerceIn(-limitPx * 18f, limitPx * 18f)
        if (scaled * displacementPx > 0f) {
            // x(t) <= x0 + outwardVelocity / omega. This conservative remaining-space
            // bound keeps the trajectory away from the cap instead of pausing on a hard clamp.
            val outwardLimit = 18f * (limitPx - abs(displacementPx)).coerceAtLeast(0f) * .8f
            scaled = sign(scaled) * min(abs(scaled), outwardLimit)
        }
        velocityPxPerSecond = scaled
        isReturning = true
        return animationGeneration
    }

    /** Exact critically damped integration, with no sign-crossing second bounce. */
    fun step(seconds: Double, token: Long): Boolean {
        if (token != animationGeneration || !isReturning || pointerHeld) return false
        if (!seconds.isFinite() || seconds <= 0.0) return isReturning
        val x0 = displacementPx.toDouble()
        val v0 = velocityPxPerSecond.toDouble()
        val omega = 18.0
        val b = v0 + omega * x0
        val decay = exp(-omega * seconds)
        val x = (x0 + b * seconds) * decay
        val v = (v0 - omega * b * seconds) * decay
        if (x * x0 < 0.0 || abs(x) < .15 && abs(v) < 3.0 || seconds >= 60.0) {
            reset()
            return false
        }
        displacementPx = x.toFloat().coerceIn(-limitPx, limitPx)
        velocityPxPerSecond = if (abs(x) > limitPx && v * x > 0.0) 0f else v.toFloat()
        syncRawPull()
        return true
    }

    fun reset() {
        invalidateReturn()
        displacementPx = 0f
        rawPull = 0.0
        pointerHeld = false
    }
}

private class HomeEdgeReturnJob { var job: Job? = null }

/** Fixed Home chrome is a sibling. Only the scrolling body receives the soft stretch. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeEdgeBounceColumn(
    state: ScrollState,
    modifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (Build.VERSION.SDK_INT < 31) {
        Column(modifier.verticalScroll(state, enabled = enabled).then(contentModifier), verticalArrangement = verticalArrangement,
            content = content)
        return
    }
    val originalOverscroll = LocalOverscrollFactory.current
    val density = LocalDensity.current
    val bounce = remember(density.density) { HomeEdgeBounceState(with(density) { 36.dp.toPx() }) }
    val scope = rememberCoroutineScope()
    val jobs = remember { HomeEdgeReturnJob() }
    val motion = rememberUpdatedState(LocalSongMotion.current)
    val currentEnabled = rememberUpdatedState(enabled)
    var heightPx by remember { mutableFloatStateOf(0f) }

    fun cancelJob() { jobs.job?.cancel(); jobs.job = null }
    fun returnToRest(velocity: Float = 0f) {
        cancelJob()
        if (!currentEnabled.value) { bounce.reset(); return }
        val token = bounce.beginReturn(velocity, motion.value.spatialMotionEnabled)
        if (!bounce.isReturning) return
        jobs.job = scope.launch {
            // Start integrating at the first callback, without inserting an idle frame
            // between the visible edge impact and its spring return.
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
            // No finally reset: a cancelled older return must never erase a newly caught gesture.
        }
    }

    val connection = remember(bounce, state, scope) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!currentEnabled.value || !motion.value.spatialMotionEnabled) return Offset.Zero
                val consumed = bounce.consumeReverse(available.y)
                if (consumed != 0f) cancelJob()
                return Offset(0f, consumed)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!currentEnabled.value || !motion.value.spatialMotionEnabled || heightPx <= 0f || state.maxValue <= 0) return Offset.Zero
                val atTop = state.value == 0
                val atBottom = state.value == state.maxValue
                val edge = available.y > .5f && atTop || available.y < -.5f && atBottom
                if (!edge) return Offset.Zero
                cancelJob()
                val used = bounce.onPostScroll(available.y, source == NestedScrollSource.UserInput, atTop, atBottom)
                if (source == NestedScrollSource.UserInput && !bounce.pointerHeld) returnToRest()
                return Offset(0f, used)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                bounce.pointerReleased()
                if (!currentEnabled.value) return Velocity.Zero
                if (bounce.displacementPx != 0f && available.y * bounce.displacementPx >= 0f) {
                    returnToRest(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!currentEnabled.value) return Velocity.Zero
                if (bounce.displacementPx != 0f && (!bounce.isReturning || abs(available.y) > 1f)) {
                    returnToRest(available.y)
                    return Velocity(0f, available.y)
                }
                return Velocity.Zero
            }
        }
    }
    LaunchedEffect(bounce, enabled, motion.value.spatialMotionEnabled) {
        if (!enabled || !motion.value.spatialMotionEnabled) { cancelJob(); bounce.reset() }
    }
    val rootBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
    val homeRim = com.songguomusic.app.ui.components.chrome.LocalRootArchiveSelectedRim.current
    val immersiveOverlay = LocalRootImmersiveEntryOverlay.current
    val bounceActive by remember(bounce) {
        androidx.compose.runtime.derivedStateOf { bounce.displacementPx != 0f || bounce.isReturning }
    }
    DisposableEffect(rootBodyActivity, bounce) {
        val unregister = rootBodyActivity?.registerBusySource { bounceActive }
        onDispose { unregister?.invoke() }
    }
    DisposableEffect(bounceActive, homeRim, immersiveOverlay) {
        homeRim?.setBounceActive(bounceActive)
        immersiveOverlay?.setBounceActive(bounceActive)
        onDispose {
            homeRim?.setBounceActive(false)
            immersiveOverlay?.setBounceActive(false)
        }
    }
    DisposableEffect(bounce) {
        onDispose { jobs.job?.cancel(); jobs.job = null; bounce.reset() }
    }
    CompositionLocalProvider(LocalOverscrollFactory provides null) {
        Column(
            modifier.onSizeChanged { heightPx = it.height.toFloat() }
                .clipToBounds()
                .nestedScroll(connection)
                .pointerInput(bounce, enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        cancelJob()
                        val pointerToken = bounce.pointerDown()
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                        // A scrollable fling claims release synchronously. Taps and cancelled/no-fling
                        // drags still get a return on the next frame without consuming pointer input.
                        scope.launch {
                            withFrameNanos { }
                            if (bounce.pointerHeld && bounce.pointerGeneration == pointerToken) returnToRest()
                        }
                    }
                }
                .graphicsLayer {
                    val displacement = if (enabled) bounce.displacementPx else 0f
                    scaleY = if (heightPx > 0f) 1f + abs(displacement) / heightPx else 1f
                    transformOrigin = TransformOrigin(.5f, if (displacement >= 0f) 0f else 1f)
                }
                .verticalScroll(state, enabled = enabled).then(contentModifier),
            verticalArrangement = verticalArrangement,
        ) {
            // Disable only this vertical ScrollNode's native stretch; child week/recent Pagers
            // keep their existing platform overscroll and horizontal nested-scroll behaviour.
            CompositionLocalProvider(LocalOverscrollFactory provides originalOverscroll) { content() }
        }
    }
}
