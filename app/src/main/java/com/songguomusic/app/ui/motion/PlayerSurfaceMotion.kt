package com.songguomusic.app.ui.motion

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class PlayerSurfaceGestureOrigin { MINI, FULL }

private const val PLAYER_RELEASE_PROJECTION_SECONDS = .16f

/** A short input-only sweep lets DOWN catch the last visible frame of a fast retiring cover. */
internal class PlayerSurfaceRegrabState {
    var pointerActive = false
    private data class Sample(val at: Long, val bounds: Rect)
    private val samples = ArrayDeque<Sample>()

    fun hitBounds(bounds: Rect?, nowMillis: Long): Rect? {
        if (bounds == null || bounds.isEmpty || !bounds.left.isFinite() || !bounds.top.isFinite() ||
            !bounds.right.isFinite() || !bounds.bottom.isFinite()) {
            samples.clear()
            return null
        }
        while (samples.isNotEmpty() && nowMillis - samples.first().at > 64L) samples.removeFirst()
        if (samples.lastOrNull()?.at == nowMillis) samples.removeLast()
        samples.addLast(Sample(nowMillis, bounds))
        while (samples.size > 12) samples.removeFirst()
        return samples.fold(bounds) { area, sample ->
            Rect(minOf(area.left, sample.bounds.left), minOf(area.top, sample.bounds.top),
                maxOf(area.right, sample.bounds.right), maxOf(area.bottom, sample.bounds.bottom))
        }
    }
}

/** A route owns its modal session even while a catalog destination covers that route. */
internal class PlayerSurfaceSession(source: Rect?, cover: PlayerCoverTransition? = null,
    val songLaunch: SongPlayerLaunch? = null) {
    // The Full presentation can move between navigation hosts while a child is open.
    // Keep More's logical state with the player session, not with a transient host.
    val moreMenuOpen = mutableStateOf(false)
    // A picker can remain open while Full changes hosts. Its menu handoff must
    // continue controlling that same menu's visibility after the move.
    val moreMenuHandoff = mutableStateOf<SurfaceHandoff?>(null)
    var backPreviewFraction by mutableFloatStateOf(0f)
    var immersiveButtonScale by mutableFloatStateOf(1f)
        private set
    private var immersiveButtonRebound: Job? = null

    fun reboundImmersiveButton(scope: CoroutineScope, motion: SongMotionScheme) {
        if (!present || disposed || inputRetiring || !motion.spatialMotionEnabled) return
        immersiveButtonRebound?.cancel()
        immersiveButtonRebound = scope.launch {
            // The incoming page hands its momentum to the original icon at the current size.
            // An inward kick compresses the icon before it springs back through its rest pose.
            AnimationState(immersiveButtonScale, -8f * motion.effectiveAnimationSpeed).animateTo(
                targetValue = 1f,
                animationSpec = motion.spatialSpring(.52f, 650f, .002f),
            ) { immersiveButtonScale = value }
            immersiveButtonScale = 1f
        }
    }

    var source by mutableStateOf(source)
        private set
    var cover by mutableStateOf(cover)
        private set

    /** Rebind only at the unchanged Full endpoint, never restart an interrupted gesture. */
    fun retarget(source: Rect?, cover: PlayerCoverTransition?): Boolean {
        if (!present || disposed || progress != 1f || stableProgress != 1f ||
            targetProgress != 1f || gestureOrigin != null) return false
        this.source = source
        this.cover = cover
        return true
    }
    private data class ImmersiveTransportViewport(
        val songKey: String,
        val artworkUri: String,
        val size: IntSize,
        val clearance: Float,
    )
    private var immersiveTransportViewport by mutableStateOf<ImmersiveTransportViewport?>(null)

    /** Calibrate against the unmoved play glyph, then retain it through the gesture. */
    fun measureImmersiveTransportViewport(songKey: String?, artworkUri: String?, size: IntSize, clearance: Float) {
        if (songKey == null || artworkUri == null || size.width <= 0 || size.height <= 0 ||
            !clearance.isFinite() || clearance <= 0f || clearance >= size.height) {
            immersiveTransportViewport = null
            return
        }
        if (!present || disposed || progress != 1f || stableProgress != 1f || targetProgress != 1f ||
            gestureOrigin != null) return
        immersiveTransportViewport = ImmersiveTransportViewport(songKey, artworkUri, size, clearance)
    }

    fun immersiveTransportPhase(
        songKey: String?, artworkUri: String?, size: IntSize, presentation: PlayerCoverPresentation?,
    ): Float {
        val p = progress
        if (p == 0f || p == 1f || presentation?.artworkOnlyScaled != true) return p
        val viewport = immersiveTransportViewport ?: return p
        if (viewport.songKey != songKey || viewport.artworkUri != artworkUri || viewport.size != size ||
            presentation.uri != artworkUri || presentation.transition.source.uri != artworkUri) return p
        return immersiveTransportFadeProgress(p, presentation.controlsTravelY(), viewport.clearance)
    }

    var progress by mutableFloatStateOf(0f)
        private set
    var velocity by mutableFloatStateOf(0f)
        private set
    var present by mutableStateOf(true)
        private set
    var targetProgress by mutableFloatStateOf(0f)
        private set
    var stableProgress by mutableFloatStateOf(0f)
        private set
    var gestureOrigin by mutableStateOf<PlayerSurfaceGestureOrigin?>(null)
        private set
    var gestureClaimed by mutableStateOf(false)
        private set
    /** A committed close may keep painting without retaining the source's input. */
    var inputRetiring by mutableStateOf(false)
        private set

    /** A new valid input invalidates a committed Back preview, but a mere DOWN does not. */
    var backResetRevision by mutableIntStateOf(0)
        private set
    val viewModelStore = androidx.lifecycle.ViewModelStore()
    private var generation = 0
    private var animation: Job? = null
    private class SettleRequest(val scope: CoroutineScope, val motion: SongMotionScheme,
        val onClosed: () -> Unit)
    private var settleRequest: SettleRequest? = null
    private var dragStart = 0f
    private var rawFullDragPx = 0f
    private var interruptedTarget = 0f
    private var interruptedVelocity = 0f
    private var disposed = false

    fun beginDrag(origin: PlayerSurfaceGestureOrigin = PlayerSurfaceGestureOrigin.FULL) {
        if (!present || disposed) return
        inputRetiring = false
        generation++
        animation?.cancel()
        animation = null
        settleRequest = null
        interruptedTarget = targetProgress
        interruptedVelocity = velocity
        dragStart = progress
        rawFullDragPx = 0f
        gestureOrigin = origin
        gestureClaimed = false
        // A DOWN only reserves the current pose. A tap or rejected drag must be able to
        // resume the interrupted request with its momentum, rather than restart at rest.
    }

    /** Called only after the input detector has claimed the vertical axis; distance is cumulative. */
    fun drag(distancePx: Float, travelPx: Float) {
        if (!present || disposed || gestureOrigin == null) return
        if (!gestureClaimed) {
            gestureClaimed = true
            backResetRevision++
            // Once the axis is claimed, direct manipulation owns the pose. Release will
            // supply the measured finger velocity, independently of the old animation.
            velocity = 0f
        }
        val safeTravel = travelPx.coerceAtLeast(1f)
        if (gestureOrigin == PlayerSurfaceGestureOrigin.FULL && dragStart >= .99f) {
            rawFullDragPx = distancePx
            val preview = playerPullPreviewProgress(distancePx, safeTravel)
            progress = (1f - preview).coerceIn(1f - com.songguomusic.app.ui.glass.UiLayerSpec.PlayerPullPreviewMax, 1f)
        } else {
            progress = (dragStart - distancePx / safeTravel).coerceIn(0f, 1f)
        }
    }

    fun releaseTarget(velocityPx: Float, travelPx: Float): Float {
        if (!present || disposed) return targetProgress
        val safeTravel = travelPx.coerceAtLeast(1f)
        velocity = -velocityPx / safeTravel
        if (gestureOrigin == PlayerSurfaceGestureOrigin.FULL && dragStart >= .99f) {
            val dismissThreshold = safeTravel * com.songguomusic.app.ui.glass.UiLayerSpec.PlayerPullDismissThresholdFraction
            val projectedDismiss = rawFullDragPx + velocityPx * PLAYER_RELEASE_PROJECTION_SECONDS
            return if (projectedDismiss >= dismissThreshold || velocityPx >= safeTravel * 1.15f) 0f else 1f
        }
        return if (progress + velocity * PLAYER_RELEASE_PROJECTION_SECONDS < .72f) 0f else 1f
    }

    /**
     * A rejected/pending touch resumes the interrupted request. A claimed cancel returns to its
     * origin. A later UP from a gesture superseded by a new request must not submit another settle.
     * Mini retains its compact opening threshold, but projects from the current visible pose
     * using release velocity. A short upward flick can open it and a downward reversal can
     * close it, including when the user re-grabs a partially expanded surface.
     */
    fun endDragTarget(
        velocityPx: Float,
        travelPx: Float,
        cancelled: Boolean,
        miniOpenThresholdPx: Float? = null,
    ): Float? {
        val origin = gestureOrigin ?: return null
        if (!present || disposed) return null
        val target = when {
            !gestureClaimed -> interruptedTarget
            cancelled -> if (origin == PlayerSurfaceGestureOrigin.MINI) 0f else 1f
            else -> {
                val fullTarget = releaseTarget(velocityPx, travelPx)
                if (origin == PlayerSurfaceGestureOrigin.MINI && miniOpenThresholdPx != null) {
                    val projectedTravel = (progress + velocity * PLAYER_RELEASE_PROJECTION_SECONDS) *
                        travelPx.coerceAtLeast(1f)
                    if (projectedTravel >= miniOpenThresholdPx.coerceAtLeast(0f)) 1f else 0f
                } else fullTarget
            }
        }
        if (!gestureClaimed) velocity = interruptedVelocity else if (cancelled) velocity = 0f
        gestureOrigin = null
        gestureClaimed = false
        return target
    }

    fun inheritBackVelocity(progressPerSecond: Float) {
        if (!present || disposed) return
        if (kotlin.math.abs(progressPerSecond) < .02f) return
        velocity = progressPerSecond.coerceIn(-8f, 8f)
    }

    /** Token guards completion against a newly pressed finger or a reverse request. */
    fun beginSettle(target: Float = targetProgress): Int {
        if (!present || disposed) return generation
        animation?.cancel()
        animation = null
        settleRequest = null
        targetProgress = target.coerceIn(0f, 1f)
        inputRetiring = targetProgress == 0f
        if (targetProgress == 1f) backResetRevision++
        gestureOrigin = null
        gestureClaimed = false
        return ++generation
    }

    fun frame(token: Int, value: Float, speed: Float) {
        if (token != generation || !present) return
        progress = value.coerceIn(0f, 1f)
        velocity = speed
    }

    fun finish(token: Int, target: Float, onClosed: () -> Unit) {
        if (token != generation || !present) return
        settleRequest = null
        animation = null
        progress = target
        targetProgress = target
        stableProgress = target
        inputRetiring = target == 0f
        velocity = 0f
        if (target == 0f) {
            present = false
            onClosed()
        }
    }

    fun settle(scope: CoroutineScope, target: Float, motion: SongMotionScheme, onClosed: () -> Unit = {}) {
        if (!present || disposed) return
        val token = beginSettle(target)
        val endpoint = targetProgress
        val restingAtEndpoint = progress == endpoint && (velocity == 0f ||
            (endpoint == 1f && velocity > 0f) || (endpoint == 0f && velocity < 0f))
        // The visible pose cannot move beyond either physical endpoint. Retire outward
        // momentum immediately instead of retaining its owner for an invisible full clock.
        // Inward momentum still starts from the endpoint and settles continuously.
        if (!motion.spatialMotionEnabled || restingAtEndpoint) {
            finish(token, endpoint, onClosed)
            return
        }
        settleRequest = SettleRequest(scope, motion, onClosed)
        animation = scope.launch {
            AnimationState(progress, velocity).animateTo(
                targetValue = endpoint,
                animationSpec = sourceSurfaceSpec(motion, endpoint > .5f),
            ) { frame(token, value, velocity) }
            finish(token, endpoint, onClosed)
        }
    }

    /** Retiming keeps the live pose/velocity and the original completion. A finger owns its
     * position independently of this clock; changing the setting must never settle that drag. */
    fun updateMotionPolicy(motion: SongMotionScheme) {
        if (!motion.spatialMotionEnabled) {
            immersiveButtonRebound?.cancel()
            immersiveButtonRebound = null
            immersiveButtonScale = 1f
        }
        val request = settleRequest ?: return
        if (!present || disposed || gestureOrigin != null || request.motion == motion) return
        if (animation?.isActive != true) {
            settleRequest = null
            return
        }
        settle(request.scope, targetProgress, motion, request.onClosed)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        immersiveButtonRebound?.cancel()
        immersiveButtonRebound = null
        moreMenuHandoff.value?.complete()
        moreMenuHandoff.value = null
        present = false
        inputRetiring = false
        gestureOrigin = null
        gestureClaimed = false
        generation++
        animation?.cancel()
        animation = null
        settleRequest = null
        viewModelStore.clear()
    }
}

/** Clip and translation change together; the full-size text is never stretched. */
internal fun playerSurfaceBounds(source: Rect?, width: Float, height: Float, progress: Float): Rect {
    val full = Rect(0f, 0f, width, height)
    val origin = source?.takeIf { it.width > 0f && it.height > 0f && it.overlaps(full) }
        ?: Rect(0f, height * .12f, width, height * 1.12f)
    val p = progress.coerceIn(0f, 1f)
    fun blend(a: Float, b: Float) = a + (b - a) * p
    return Rect(blend(origin.left, 0f), blend(origin.top, 0f),
        blend(origin.right, width), blend(origin.bottom, height))
}

/** Keep the old seek and transport in the remaining Full clip without reflowing lyrics. */
internal fun immersiveLyricsFooterTranslation(
    progress: Float,
    sourceHeightPx: Float,
    footerTopPx: Float,
    footerBottomPx: Float,
    headerBottomPx: Float,
    compactBottomInsetPx: Float,
    easingBandPx: Float,
): Float {
    if (!progress.isFinite() || progress <= 0f || progress >= 1f ||
        !sourceHeightPx.isFinite() || sourceHeightPx <= 0f ||
        !footerTopPx.isFinite() || !footerBottomPx.isFinite() || footerBottomPx <= footerTopPx ||
        !headerBottomPx.isFinite() || headerBottomPx < 0f || headerBottomPx >= footerTopPx ||
        !compactBottomInsetPx.isFinite() || compactBottomInsetPx < 0f ||
        !easingBandPx.isFinite() || easingBandPx <= 0f) return 0f

    val target = sourceHeightPx - compactBottomInsetPx - footerBottomPx
    if (target >= 0f) return 0f
    val requested = target * (1f - progress)
    val minimum = headerBottomPx - footerTopPx
    val band = minOf(easingBandPx, -minimum * .5f)
    if (requested >= minimum + band) return requested
    if (requested <= minimum - band) return minimum
    // Join the free slide and the title floor with matching slopes.
    val phase = (requested - minimum + band) / (2f * band)
    return minimum + band * phase * phase
}

/** An overlay gets its own store but preserves the route's Hilt factory and saved-state defaults. */
internal class PlayerSessionViewModelOwner(
    session: PlayerSurfaceSession,
    private val source: androidx.lifecycle.HasDefaultViewModelProviderFactory,
) : androidx.lifecycle.ViewModelStoreOwner, androidx.lifecycle.HasDefaultViewModelProviderFactory {
    override val viewModelStore = session.viewModelStore
    override val defaultViewModelProviderFactory = source.defaultViewModelProviderFactory
    override val defaultViewModelCreationExtras: androidx.lifecycle.viewmodel.CreationExtras
        get() = androidx.lifecycle.viewmodel.MutableCreationExtras(source.defaultViewModelCreationExtras).apply {
            this[androidx.lifecycle.VIEW_MODEL_STORE_OWNER_KEY] = this@PlayerSessionViewModelOwner
        }
}
