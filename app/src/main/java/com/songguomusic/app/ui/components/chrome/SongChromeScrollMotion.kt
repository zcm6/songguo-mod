/* Fresh scoped adaptation of MusicScrollMotion, Glass Island1.4.0 Apache-2.0. See NOTICE.txt. */
package com.songguomusic.app.ui.components.chrome

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign

/**
 * One intent, two spatial responses. In the supplied Apple Music recording,
 * horizontal compaction leads vertical travel; revealing reverses that order.
 * These are approximate fits to that 30fps sample, not Apple's private values.
 * Geometry reads these springs directly, without a second smoothstep curve.
 */
@Stable
internal class SongChromeScrollMotion(
    private val scope: CoroutineScope,
    private val density: Float,
    private val atTop: () -> Boolean,
    private val nowNanos: () -> Long = System::nanoTime,
    private val onSceneMotion: () -> Unit = {},
) {
    private val horizontal = Animatable(0f)
    private val vertical = Animatable(0f)
    private var horizontalJob: Job? = null
    private var verticalJob: Job? = null
    private var compactGoal = false
    private var policy = SongMotionScheme()
    val horizontalProgress: Float get() = value()
    val verticalProgress: Float get() = verticalValue()
    val compactTarget: Boolean get() = compactGoal
    private var reducedMotion = false
    private var direction = 0f
    private var distance = 0f
    private var topPullDownDistance = 0f
    private var filteredSpeed = 0f
    private var lastSampleNanos = 0L
    private var held = false
    private var heldHorizontalSpeed = 0f
    private var heldVerticalSpeed = 0f

    // Small spring overshoot is part of the motion; only guard pathological
    // coordinates. Opacity, roles and optical strength use their own bounds.
    fun value(): Float = horizontal.value.coerceIn(-.05f, 1.05f)
    fun verticalValue(): Float = vertical.value.coerceIn(-.05f, 1.05f)

    /** Search captures a rendered source, including a mid-flight dock. */
    fun hold() {
        if (held) return
        heldHorizontalSpeed = horizontal.velocity
        heldVerticalSpeed = vertical.velocity
        held = true
        horizontalJob?.cancel()
        verticalJob?.cancel()
    }

    fun releaseHold(resumeMotion: Boolean = true) {
        if (!held) return
        held = false
        val destination = if (compactGoal) 1f else 0f
        if (resumeMotion || horizontal.value != destination || vertical.value != destination) {
            moveTo(
                compact = compactGoal,
                force = true,
                horizontalInitial = if (resumeMotion) heldHorizontalSpeed else 0f,
                verticalInitial = if (resumeMotion) heldVerticalSpeed else 0f,
            )
        }
        heldHorizontalSpeed = 0f
        heldVerticalSpeed = 0f
    }

    val nestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (consumed.x != 0f || consumed.y != 0f) {
                topPullDownDistance = 0f
                onSceneMotion()
                consumeScroll(-consumed.y / density, nowNanos())
            } else if (!held && compactGoal && source == NestedScrollSource.UserInput &&
                available.y > 0f && atTop()) {
                // On medium-height pages (e.g. Archive) that fit once the dock compacts,
                // pulling down at the top still reveals the expanded dock cleanly.
                topPullDownDistance += available.y / density
                if (topPullDownDistance >= 8f) {
                    topPullDownDistance = 0f
                    reveal()
                }
            } else if (available.y < 0f) {
                topPullDownDistance = 0f
            }
            return Offset.Zero
        }
    }

    /** Ignore a spurious atTop transition caused solely by bottom padding shrinking while compacting. */
    fun onReachedTop() {
        val compactingFromDownScroll = compactGoal && direction > 0f &&
            (horizontalJob?.isActive == true || verticalJob?.isActive == true)
        if (!compactingFromDownScroll) reveal()
    }

    private fun consumeScroll(deltaDp: Float, nowNanos: Long) {
        if (held) return
        if (atTop() && deltaDp < 0f) {
            reveal()
            return
        }
        if (abs(deltaDp) < .01f) return
        val elapsed = if (lastSampleNanos == 0L) 1f / 60f
            else ((nowNanos - lastSampleNanos) / 1_000_000_000f).coerceAtLeast(.001f)
        lastSampleNanos = nowNanos
        val nextDirection = sign(deltaDp)
        if (direction != nextDirection || elapsed > .14f) {
            direction = nextDirection
            distance = 0f
            filteredSpeed = 0f
        }
        distance += abs(deltaDp)
        // Time-based low-pass filtering is independent of event frequency.
        val dt = elapsed.coerceAtMost(.064f)
        val weight = 1f - exp(-dt / .045f)
        filteredSpeed += (abs(deltaDp) / dt - filteredSpeed) * weight

        // This demo's conservative intent gate, not a measured Apple threshold:
        // ignore small direction noise and allow deliberate slow exploration.
        // Real consumed distance survives LazyColumn item-boundary crossings.
        val hide = direction > 0f &&
            ((distance >= 24f && filteredSpeed >= 140f) || distance >= 96f)
        val show = direction < 0f && distance >= 8f
        if (hide) moveTo(compact = true)
        else if (show) moveTo(compact = false)
    }

    fun reveal() {
        direction = 0f
        distance = 0f
        topPullDownDistance = 0f
        filteredSpeed = 0f
        lastSampleNanos = 0L
        moveTo(compact = false)
    }

    internal fun updateMotionPolicy(next: SongMotionScheme) {
        if (policy == next) return
        policy = next
        moveTo(compactGoal, force = true)
    }

    fun setReducedMotion(reduced: Boolean) {
        if (reducedMotion == reduced) return
        reducedMotion = reduced
        if (reduced) moveTo(compactGoal, force = true)
    }

    private fun moveTo(compact: Boolean, force: Boolean = false, horizontalInitial: Float? = null, verticalInitial: Float? = null) {
        val destination = if (compact) 1f else 0f
        if (compactGoal == compact && !force && (held ||
                ((horizontalJob?.isActive == true || horizontal.value == destination) &&
                    (verticalJob?.isActive == true || vertical.value == destination)))) return
        compactGoal = compact
        if (held) return
        // Capture before cancelling: cancellation clears Animatable's velocity.
        val horizontalSpeed = horizontalInitial ?: horizontal.velocity
        val verticalSpeed = verticalInitial ?: vertical.velocity
        horizontalJob?.cancel()
        verticalJob?.cancel()
        horizontalJob = scope.launch {
            if (reducedMotion || !policy.animationsEnabled) horizontal.snapTo(destination)
            else horizontal.animateTo(destination,
                spring(dampingRatio = .96f,
                    stiffness = policy.springStiffness(if (compact) 1080f else 480f), visibilityThreshold = .0015f),
                initialVelocity = horizontalSpeed)
        }
        verticalJob = scope.launch {
            if (reducedMotion || !policy.animationsEnabled) vertical.snapTo(destination)
            else vertical.animateTo(destination,
                spring(dampingRatio = .96f,
                    stiffness = policy.springStiffness(if (compact) 240f else 960f), visibilityThreshold = .0015f),
                initialVelocity = verticalSpeed)
        }
    }

    fun cancel() {
        horizontalJob?.cancel()
        verticalJob?.cancel()
    }
}

@Composable
internal fun rememberSongChromeScrollMotion(
    resetKey: Any?,
    atTop: () -> Boolean,
    reducedMotion: Boolean,
    onSceneMotion: () -> Unit = {},
): SongChromeScrollMotion {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val currentAtTop by rememberUpdatedState(atTop)
    val sceneMotion by rememberUpdatedState(onSceneMotion)
    val motion = remember(scope, density) {
        SongChromeScrollMotion(scope, density, { currentAtTop() }, onSceneMotion = { sceneMotion() })
    }
    val policy = LocalSongMotion.current
    LaunchedEffect(motion, policy) { motion.updateMotionPolicy(policy) }
    LaunchedEffect(motion, reducedMotion) { motion.setReducedMotion(reducedMotion) }
    LaunchedEffect(motion, resetKey) { motion.reveal() }
    LaunchedEffect(motion) {
        snapshotFlow { currentAtTop() }.collect { if (it) motion.onReachedTop() }
    }
    DisposableEffect(motion) { onDispose { motion.cancel() } }
    return motion
}
