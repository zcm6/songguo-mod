package com.songguomusic.app.ui.screens.home

import android.view.MotionEvent
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

@Stable
private class RecommendationSwipeState(private val thresholdPx: Float, expanded: Boolean) {
    var pullPx by mutableFloatStateOf(if (expanded) thresholdPx else 0f)
    var settling: Job? = null
    val progress: Float get() = (pullPx / thresholdPx).coerceIn(0f, 1f)

    fun begin() {
        settling?.cancel()
        settling = null
    }

    fun pullTo(value: Float) {
        pullPx = value.coerceIn(0f, thresholdPx * 1.4f)
    }
}

/** The shelf claims upward drags; downward drags stay with collection refresh. */
@Composable
internal fun DailyRecommendationSwipeViewport(
    showingList: Boolean,
    showReturn: Boolean,
    enabled: Boolean,
    onSwitch: () -> Unit,
    content: @Composable (() -> Float) -> Unit,
) {
    val threshold = with(LocalDensity.current) { 72.dp.toPx() }
    val state = remember(threshold) { RecommendationSwipeState(threshold, showReturn) }
    val scope = rememberCoroutineScope()
    val motion by rememberUpdatedState(LocalSongMotion.current)
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentSwitch by rememberUpdatedState(onSwitch)
    val progress = remember(state) { { state.progress } }

    fun settle(expanded: Boolean) {
        state.settling?.cancel()
        state.settling = null
        val target = if (expanded) threshold else 0f
        if (state.pullPx == target) return
        state.settling = scope.launch {
            animate(state.pullPx, target, animationSpec = motion.response(if (showingList || expanded) 280 else 200)) { value, _ ->
                state.pullPx = value.coerceAtLeast(0f)
            }
            state.settling = null
        }
    }

    // One continuous pose drives the hint and the toolbar through drag, release and Back.
    LaunchedEffect(state, enabled, showingList, showReturn) {
        settle(showReturn)
    }
    Box(Modifier.fillMaxSize().semantics {
        if (enabled) customActions = listOf(CustomAccessibilityAction(
            if (showingList) "返回唱片" else "查看歌曲列表",
        ) { currentSwitch(); true })
    }.pointerInput(showingList, enabled, state) {
        if (!enabled || showingList) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            state.begin()
            val initialPull = state.pullPx
            var opensList = false
            var directionChosen = false
            var readyToSwitch = false
            var thresholdDetentFired = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (event.changes.count { it.pressed } > 1) break
                    val dx = abs(change.position.x - down.position.x)
                    val upward = down.position.y - change.position.y
                    if (!directionChosen && maxOf(dx, abs(upward)) >= viewConfiguration.touchSlop) {
                        directionChosen = true
                        opensList = upward > dx
                    }
                    if (opensList) {
                        state.pullTo(initialPull + upward - viewConfiguration.touchSlop)
                        if (!thresholdDetentFired && state.progress >= 1f) {
                            thresholdDetentFired = true
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        } else if (thresholdDetentFired && state.progress < 0.72f) {
                            thresholdDetentFired = false
                        }
                        change.consume()
                    }
                    if (!change.pressed) {
                        // Compose cancellation also emits released changes, without a native UP.
                        readyToSwitch = event.motionEvent?.actionMasked == MotionEvent.ACTION_UP &&
                            state.progress >= 1f && opensList
                        break
                    }
                }
            } finally {
                if (readyToSwitch && currentEnabled) {
                    haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                    currentSwitch()
                } else settle(false)
            }
        }
    }) { content(progress) }
}
