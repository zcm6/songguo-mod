package com.songguomusic.app.ui.components

import com.songguomusic.app.ui.components.chrome.ArchiveRimConsumer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import com.songguomusic.app.ui.components.songMetadataMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.songguomusic.app.ui.motion.PlayerCoverBoundsKey
import com.songguomusic.app.ui.motion.PlayerCoverSharpHiddenKey
import com.songguomusic.app.ui.motion.PlayerCoverUriKey
import com.songguomusic.app.ui.motion.PlayerCoverCornerRadiiKey
import com.songguomusic.app.ui.motion.rememberSystemScreenCorners
import com.songguomusic.app.ui.motion.playerCompactArtworkCorners
import com.songguomusic.app.ui.motion.visibleSurfaceAnchor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.ui.theme.songTextColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.MiniPlayerSwipeMotion
import com.songguomusic.app.ui.motion.MiniPlayerSwipeHandoff
import com.songguomusic.app.ui.motion.PlaybackMetadataValue
import com.songguomusic.app.ui.motion.rememberPlaybackMetadata
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import com.songguomusic.app.ui.glass.*

internal enum class MiniPlayerGestureAction {
    NONE,
    PREVIOUS,
    NEXT,
    OPEN_PLAYER,
}

private data class MiniPlayerTrack(val song: Song?, val transitionId: Int = 0, val direction: Int = 0)

/** A stationary hold must not release with the last MOVE's old fling velocity. */
internal fun miniPlayerReleaseVelocity(
    velocityPxPerSecond: Float,
    lastSampleTimeMillis: Long,
    releaseTimeMillis: Long,
): Float = if (velocityPxPerSecond.isFinite() &&
    releaseTimeMillis - lastSampleTimeMillis in 0L..100L) velocityPxPerSecond else 0f

/**
 * Resolves one completed MiniPlayer drag while keeping diagonal movement neutral.
 * Horizontal swipes retain track switching; a clearly dominant upward swipe opens the player.
 */
internal fun resolveMiniPlayerGesture(
    horizontalDistancePx: Float,
    verticalDistancePx: Float,
    horizontalThresholdPx: Float,
    upwardThresholdPx: Float,
    axisDominanceRatio: Float = 1.2f,
): MiniPlayerGestureAction {
    val horizontalMagnitude = abs(horizontalDistancePx)
    val verticalMagnitude = abs(verticalDistancePx)
    return when {
        verticalDistancePx <= -upwardThresholdPx &&
            verticalMagnitude >= horizontalMagnitude * axisDominanceRatio ->
            MiniPlayerGestureAction.OPEN_PLAYER

        horizontalMagnitude >= horizontalThresholdPx &&
            horizontalMagnitude >= verticalMagnitude * axisDominanceRatio ->
            if (horizontalDistancePx > 0f) {
                MiniPlayerGestureAction.PREVIOUS
            } else {
                MiniPlayerGestureAction.NEXT
            }

        else -> MiniPlayerGestureAction.NONE
    }
}

/**
 * 从封面主色系派生播放条底色：
 * 保留色相、压暗明度，得到与专辑封面和谐的深色调。
 */
fun deriveBarColor(colors: List<Color>): Color {
    val base = colors.firstOrNull() ?: return Color(0xFF33573E)
    // Shared perceptual background mapping across playback and browsing.
    return com.songguomusic.app.visual.immersive.artworkBackgroundColor(base)
}

/**
 * 底部迷你播放条：
 *  - 点击展开到正在播放页
 *  - 上滑展开到正在播放页
 *  - 左右滑动切换上一首 / 下一首
 *  - 右侧红心按钮收藏/取消收藏
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MiniPlayer(
    song: Song?,
    isPlaying: Boolean,
    isFavorite: Boolean?,
    barColor: Color,
    progressProvider: () -> Float,
    onClick: () -> Unit,
    onTogglePlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenQueue: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    onArtworkSettled: (() -> Unit)? = null,
    onExpandDragStart: (() -> Unit)? = null,
    onExpandDrag: ((Float) -> Unit)? = null,
    onExpandDragEnd: ((Float, Boolean, Float) -> Unit)? = null,
    onArtworkGeometry: ((Uri?, Rect, Size, Boolean) -> Unit)? = null,
    sharpArtworkHidden: Boolean = false,
    metadataMotionAllowed: () -> Boolean = { true },
    referenceChrome: Boolean = false,
    compactProgress: () -> Float = { 0f },
    onQueueBarGeometry: ((Rect, Float) -> Unit)? = null,
    onQueueBarAnchor: ((SurfaceAnchor) -> Unit)? = null,
    onPlaybackBarAnchor: ((SurfaceAnchor) -> Unit)? = null,
    onPlaybackArtworkBounds: ((Rect) -> Unit)? = null,
) {
    val queueTrack = LocalQueueTrackMorph.current
    val queueMetadataMayAnimate by remember(queueTrack) { derivedStateOf { queueTrack?.sourceMetadataMayAnimate() != false } }
    val currentCompactProgress by rememberUpdatedState(compactProgress)
    // Height, radii and type stay constant. Observe continuous compact geometry
    // only in the local measurement/layer phases, not this whole player composition.
    val chromeGeometry = remember(referenceChrome) { miniPlayerChromeGeometry(referenceChrome, 0f) }
    val liveChromeGeometry = remember(referenceChrome) {
        derivedStateOf(structuralEqualityPolicy()) {
            miniPlayerChromeGeometry(referenceChrome, currentCompactProgress())
        }
    }
    val hasSecondaryControls by remember(liveChromeGeometry) {
        derivedStateOf(structuralEqualityPolicy()) { liveChromeGeometry.value.hasSecondaryControls }
    }
    val motion = LocalSongMotion.current
    val metadataAnimationAllowed = metadataMotionAllowed() && queueMetadataMayAnimate
    val swipeHandoff = remember { MiniPlayerSwipeHandoff() }
    var track by remember { mutableStateOf(MiniPlayerTrack(song)) }
    val trackTransition = updateTransition(track, label = "Mini player track")
    // The queue can still open while the bar contains two tracks. A shared-song
    // capture is available again once the bar paints a single current track.
    val queueSourceKey = song?.stableKey.takeIf {
        it == track.song?.stableKey && trackTransition.currentState.transitionId == track.transitionId
    }
    val currentSongKey by rememberUpdatedState(song?.stableKey)
    SideEffect {
        if (track.song != song) {
            val direction = swipeHandoff.arrival(track.song?.stableKey, song?.stableKey, SystemClock.uptimeMillis())
            track = if (direction != 0 && motion.spatialMotionEnabled && metadataAnimationAllowed && !trackTransition.isRunning) {
                MiniPlayerTrack(song, track.transitionId + 1, direction)
            } else track.copy(song = song)
        }
    }
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnPrevious by rememberUpdatedState(onPrevious)
    val currentOnNext by rememberUpdatedState(onNext)
    val currentExpandStart by rememberUpdatedState(onExpandDragStart)
    val currentExpandDrag by rememberUpdatedState(onExpandDrag)
    val currentExpandEnd by rememberUpdatedState(onExpandDragEnd)
    val currentArtworkGeometry by rememberUpdatedState(onArtworkGeometry)
    val currentQueueBarGeometry by rememberUpdatedState(onQueueBarGeometry)
    val currentQueueBarAnchor by rememberUpdatedState(onQueueBarAnchor)
    val currentPlaybackBarAnchor by rememberUpdatedState(onPlaybackBarAnchor)
    val currentPlaybackArtworkBounds by rememberUpdatedState(onPlaybackArtworkBounds)
    val queueBarVisual = rememberSurfaceVisual(recordOnDemand = true)
    val queueBarForeground = rememberSurfaceVisual(recordOnDemand = true)
    val queueTrackContent = rememberSurfaceVisual(recordOnDemand = true)
    val progressBrushCache = remember { PlaybackProgressBrushCache() }
    val queueBarDark = LocalSongChromeDark.current
    var playbackBarCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var queueTrackCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val queueTrackPartCoordinates = remember { mutableMapOf<QueueTrackPart, LayoutCoordinates>() }
    SideEffect {
        queueBarVisual.foreground = queueBarForeground
        queueBarForeground.recordingOwner = queueBarVisual
        queueTrackContent.recordingOwner = queueBarVisual
        queueBarVisual.fixedGlassDark = queueBarDark
        queueTrackCoordinates?.takeIf { it.isAttached }?.let { coordinates ->
            queueTrack?.reportSource(queueSourceKey, coordinates, queueBarVisual, queueTrackContent)
        }
        // The retained bar may acquire a queue owner without another layout pass.
        // Republish its actual cover and text bounds for the shared-song handoff.
        queueTrackPartCoordinates.forEach { (part, coordinates) ->
            if (coordinates.isAttached) queueTrack?.reportSourcePart(part, coordinates, queueBarVisual)
        }
    }
    DisposableEffect(queueTrack, queueBarVisual) {
        onDispose { queueTrack?.clearSource(queueBarVisual) }
    }
    val preparedCover = preparedPlayerCoverPixels(song?.albumArtUri)
    val currentArtworkUri by rememberUpdatedState(song?.albumArtUri)
    val currentArtworkPrepared by rememberUpdatedState(preparedCover?.fullyOpaque == true)
    var artworkCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var artworkBounds by remember { mutableStateOf<Rect?>(null) }
    var artworkRootSize by remember { mutableStateOf(Size.Zero) }
    val density = LocalDensity.current
    val trackEnterDistance = with(density) { 48.dp.roundToPx() }
    val trackExitDistance = with(density) { 44.dp.roundToPx() }
    val coverElasticLimit = with(density) { 16.dp.toPx() }
    val glassParameters = LocalGlassConfiguration.current?.effective(GlassComponent.MINI_PLAYER)
    val systemCorners = rememberSystemScreenCorners()
    val configuration = LocalConfiguration.current
    val rootView = LocalView.current.rootView
    val nativeRootSize = artworkRootSize.takeIf { it.width > 0f && it.height > 0f }
        ?: Size(rootView.width.takeIf { it > 0 }?.toFloat() ?: with(density) { configuration.screenWidthDp.dp.toPx() },
            rootView.height.takeIf { it > 0 }?.toFloat() ?: with(density) { configuration.screenHeightDp.dp.toPx() })
    val compactSize = remember(density, chromeGeometry.artworkSizeDp) {
        with(density) { Size(chromeGeometry.artworkSizeDp.dp.toPx(), chromeGeometry.artworkSizeDp.dp.toPx()) }
    }
    val compactCorners = remember(chromeGeometry.artworkCornerDp, systemCorners, nativeRootSize, compactSize, density) {
        chromeGeometry.artworkCornerDp?.let { RoundedCornerShape(it.dp) }
            ?: playerCompactArtworkCorners(systemCorners, nativeRootSize, compactSize, density)
    }
    val compactRadii = remember(compactCorners, compactSize, density) {
        listOf(
            compactCorners.topStart.toPx(compactSize, density),
            compactCorners.topEnd.toPx(compactSize, density),
            compactCorners.bottomEnd.toPx(compactSize, density),
            compactCorners.bottomStart.toPx(compactSize, density),
        )
    }
    SideEffect {
        artworkBounds?.let { bounds ->
            currentArtworkGeometry?.invoke(song?.albumArtUri, bounds, artworkRootSize, preparedCover?.fullyOpaque == true)
        }
        // A retained Mini can change navigation owner without a new layout.
        // Publish its real attached geometry to the new transition callbacks too.
        playbackBarCoordinates?.takeIf { it.isAttached }?.let { coordinates ->
            val radius = with(density) { (chromeGeometry.cardCornerDp ?: glassParameters?.cornerRadiusDp ?: 26f).dp.toPx() }
            coordinates.visibleSurfaceAnchor(radius)?.let {
                val anchor = it.copy(visual = queueBarVisual)
                currentQueueBarAnchor?.invoke(anchor)
                currentPlaybackBarAnchor?.invoke(anchor)
            }
        }
        artworkCoordinates?.takeIf { it.isAttached }?.let { coordinates ->
            currentPlaybackArtworkBounds?.invoke(Rect(coordinates.localToScreen(Offset.Zero),
                Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())))
        }
    }
    val swipeScope = rememberCoroutineScope()
    val swipeMotion = remember(swipeScope) { MiniPlayerSwipeMotion(swipeScope, motion) }
    fun trackDragOffset(): Float {
        val movement = swipeMotion.value * .19f
        return movement / (1f + abs(movement) / coverElasticLimit)
    }
    SideEffect { swipeMotion.updateMotion(motion) }
    DisposableEffect(swipeMotion) { onDispose { swipeMotion.cancel() } }
    val swipeThresholdPx = with(LocalDensity.current) { 64.dp.toPx() }
    val upwardSwipeThresholdPx = with(LocalDensity.current) { 48.dp.toPx() }
    val playbackAccent = LocalPlaybackLight.current
    val shape = if (chromeGeometry.cardCornerDp != null) RoundedCornerShape(chromeGeometry.cardCornerDp.dp)
        else if (glassParameters != null) rememberDemoGlassShape(glassParameters.cornerRadiusDp, glassParameters.cornerSmoothing)
        else RoundedCornerShape(26.dp)
    val ink = MiniPlayerGlassInk
    val secondaryInk = MiniPlayerGlassSecondaryInk
    val iconInk = MiniPlayerGlassInk
    val progressInk = MiniPlayerGlassInk
    val glassReveal = LocalGlassReveal.current
    val glassPanelMotion = LocalGlassPanelMotion.current
    val miniHaptics by rememberUpdatedState(LocalHapticFeedback.current)

    CompositionLocalProvider(LocalGlassComponent provides GlassComponent.MINI_PLAYER) {
    val miniIndication = rememberGlassIconIndication(GlassPressKind.Row)
    CompositionLocalProvider(LocalIndication provides miniIndication) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(chromeGeometry.heightDp.dp)
            .onGloballyPositioned { coordinates ->
                playbackBarCoordinates = coordinates
                val radius = with(density) { (chromeGeometry.cardCornerDp ?: glassParameters?.cornerRadiusDp ?: 26f).dp.toPx() }
                coordinates.visibleSurfaceAnchor(radius)?.let {
                    currentQueueBarGeometry?.invoke(it.bounds, it.radius)
                    currentQueueBarAnchor?.invoke(it.copy(visual = queueBarVisual))
                    currentPlaybackBarAnchor?.invoke(it.copy(visual = queueBarVisual))
                }
            }
            .recordSurfaceVisual(queueBarVisual)
            // A light outside shadow separates the floating lens without adding a solid base.
            .then(if (referenceChrome) Modifier else Modifier.glassOutlineShadow(shape, strength = {
                .12f * GlassOptics.materialPresence(glassReveal?.invoke() ?: glassPanelMotion?.visualProgress ?: 1f)
            }, role = GlassRenderRole.CONTROL))
            .clip(shape),
        shape = shape,
        color = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Box {
            if (referenceChrome && Build.VERSION.SDK_INT >= 31) {
                // A drawing-only sibling: material never changes glyph or pointer ownership.
                Box(Modifier.matchParentSize().songChromePlaybackMaterial(shape, archiveConsumer = ArchiveRimConsumer.Mini))
            } else MiniPlayerGlassBackground(shape,
                cornerRadiusDp = if (referenceChrome) 27f else glassParameters?.cornerRadiusDp ?: 26f,
                cornerSmoothing = glassParameters?.cornerSmoothing ?: .8125f,
                modifier = Modifier.matchParentSize())
            Box(Modifier.fillMaxSize().recordSurfaceVisual(queueBarForeground)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(chromeGeometry.rowHeightDp.dp)
                    .pointerInput(swipeMotion, queueBarVisual) {
                        var disarmJob: Job? = null
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            // Arm on-demand layer capture on DOWN so any tap/drag opening NowPlaying
                            // or Queue has fresh pixels before release, while idle playback skips
                            // recording 3 offscreen display lists on every 250ms/120Hz tick.
                            disarmJob?.cancel()
                            queueBarVisual.captureArmed = true
                            // This observer never consumes DOWN: child buttons and clicks keep
                            // their original recognizers while a moving preview can be caught.
                            swipeMotion.pointerDown()
                            try {
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                } while (event.changes.any { it.pressed })
                            } finally {
                                swipeMotion.pointerUpOrCancel()
                                disarmJob?.cancel()
                                disarmJob = swipeScope.launch {
                                    delay(450L)
                                    queueBarVisual.captureArmed = false
                                }
                            }
                        }
                    }
                    .pointerInput(Unit) {
                        var rawHorizontalDistancePx = 0f
                        var rawVerticalDistancePx = 0f
                        var horizontalOriginPx = 0f
                        var axis = 0
                        var expanding = false
                        var horizontalDetentDir = 0
                        var upwardDetentFired = false
                        val velocity = VelocityTracker()
                        var lastVelocitySampleTime = 0L
                        detectDragGestures(
                            onDragStart = {
                                horizontalOriginPx = swipeMotion.beginDrag()
                                rawHorizontalDistancePx = 0f
                                rawVerticalDistancePx = 0f
                                axis = 0
                                expanding = false
                                horizontalDetentDir = 0
                                upwardDetentFired = false
                                velocity.resetTracking()
                                lastVelocitySampleTime = 0L
                            },
                            onDragCancel = {
                                if (expanding) currentExpandEnd?.invoke(0f, true, upwardSwipeThresholdPx)
                                swipeMotion.finishDrag(0f)
                            },
                            onDragEnd = {
                                var direction = 0
                                if (expanding) {
                                    val releaseVelocity = miniPlayerReleaseVelocity(
                                        velocity.calculateVelocity().y, lastVelocitySampleTime,
                                        SystemClock.uptimeMillis(),
                                    )
                                    currentExpandEnd?.invoke(releaseVelocity, false, upwardSwipeThresholdPx)
                                } else when (
                                    resolveMiniPlayerGesture(
                                        horizontalDistancePx = rawHorizontalDistancePx,
                                        verticalDistancePx = if (axis == 1) 0f else rawVerticalDistancePx,
                                        horizontalThresholdPx = swipeThresholdPx,
                                        upwardThresholdPx = upwardSwipeThresholdPx,
                                    )
                                ) {
                                    MiniPlayerGestureAction.PREVIOUS -> direction = 1
                                    MiniPlayerGestureAction.NEXT -> direction = -1
                                    MiniPlayerGestureAction.OPEN_PLAYER -> currentOnClick()
                                    MiniPlayerGestureAction.NONE -> Unit
                                }
                                val boundedX = rawHorizontalDistancePx.coerceIn(-swipeThresholdPx * 2f, swipeThresholdPx * 2f)
                                val boundedY = rawVerticalDistancePx.coerceIn(-upwardSwipeThresholdPx * 2f, upwardSwipeThresholdPx * 2f)
                                val releaseX = if (!expanding && abs(boundedX) >= abs(boundedY)) {
                                    miniPlayerReleaseVelocity(velocity.calculateVelocity().x, lastVelocitySampleTime,
                                        SystemClock.uptimeMillis())
                                        .coerceIn(-swipeThresholdPx * 16f, swipeThresholdPx * 16f)
                                } else 0f
                                // A finger pushing further past the visible clamp has zero
                                // displayed velocity there; do not turn it into a false fling.
                                val atEdgeOutward = (swipeMotion.value >= swipeThresholdPx * 2f && releaseX > 0f) ||
                                    (swipeMotion.value <= -swipeThresholdPx * 2f && releaseX < 0f)
                                swipeMotion.finishDrag(if (atEdgeOutward) 0f else releaseX, direction, swipeThresholdPx)
                                if (direction != 0) {
                                    swipeHandoff.commit(currentSongKey, direction, SystemClock.uptimeMillis())
                                    if (direction > 0) currentOnPrevious() else currentOnNext()
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                rawHorizontalDistancePx += dragAmount.x
                                rawVerticalDistancePx += dragAmount.y
                                velocity.addPosition(change.uptimeMillis, change.position)
                                lastVelocitySampleTime = change.uptimeMillis
                                if (axis == 0) {
                                    if (abs(rawHorizontalDistancePx) > abs(rawVerticalDistancePx) * 1.2f) axis = 1
                                    else if (rawVerticalDistancePx < 0f && abs(rawVerticalDistancePx) > abs(rawHorizontalDistancePx) * 1.2f) {
                                        axis = 2
                                        if (currentExpandStart != null) {
                                            // Freeze the visible anchor once, including any horizontal
                                            // preview transform before this drag chooses its vertical axis.
                                            artworkCoordinates?.takeIf { it.isAttached }?.let { coordinates ->
                                                val bounds = coordinates.boundsInRoot()
                                                val root = coordinates.findRootCoordinates().size
                                                artworkBounds = bounds
                                                artworkRootSize = Size(root.width.toFloat(), root.height.toFloat())
                                                currentArtworkGeometry?.invoke(currentArtworkUri, bounds,
                                                    artworkRootSize, currentArtworkPrepared)
                                            }
                                            expanding = true
                                            currentExpandStart?.invoke()
                                        }
                                    }
                                }
                                if (expanding) currentExpandDrag?.invoke(rawVerticalDistancePx)
                                if (axis == 1) {
                                    val nextDir = when {
                                        rawHorizontalDistancePx >= swipeThresholdPx -> 1
                                        rawHorizontalDistancePx <= -swipeThresholdPx -> -1
                                        abs(rawHorizontalDistancePx) < swipeThresholdPx * 0.72f -> 0
                                        else -> horizontalDetentDir
                                    }
                                    if (nextDir != 0 && nextDir != horizontalDetentDir) {
                                        miniHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    horizontalDetentDir = nextDir
                                } else if (axis == 2) {
                                    if (!upwardDetentFired && rawVerticalDistancePx <= -upwardSwipeThresholdPx) {
                                        upwardDetentFired = true
                                        miniHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    } else if (upwardDetentFired && rawVerticalDistancePx > -upwardSwipeThresholdPx * 0.72f) {
                                        upwardDetentFired = false
                                    }
                                }
                                // Keep visual feedback bounded, but always resolve the gesture
                                // from the unbounded raw totals above so long diagonal swipes do
                                // not change axis merely because one preview reached its clamp.
                                val boundedX = rawHorizontalDistancePx.coerceIn(-swipeThresholdPx * 2f, swipeThresholdPx * 2f)
                                val boundedY = rawVerticalDistancePx.coerceIn(-upwardSwipeThresholdPx * 2f, upwardSwipeThresholdPx * 2f)
                                val preview = if (abs(boundedX) >= abs(boundedY))
                                    (horizontalOriginPx + boundedX).coerceIn(-swipeThresholdPx * 2f, swipeThresholdPx * 2f)
                                else 0f
                                swipeMotion.dragTo(preview)
                            },
                        )
                    }
                    .clickable(onClick = onClick)
                    .miniPlayerLiveHorizontalPadding(
                        startDp = { liveChromeGeometry.value.contentStartDp },
                        endDp = { liveChromeGeometry.value.contentEndDp }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(Modifier.weight(1f)
                    .onGloballyPositioned { coordinates ->
                        queueTrackCoordinates = coordinates
                        queueTrack?.reportSource(queueSourceKey, coordinates, queueBarVisual, queueTrackContent)
                    }.queueTrackSource(queueTrack, queueSourceKey, queueTrackContent),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                ArtworkImage(
                    uri = song?.albumArtUri,
                    modifier = Modifier
                        .miniPlayerLiveSize { liveChromeGeometry.value.artworkSizeDp }
                        .graphicsLayer {
                            // Keep the cover and its rounded clipping together while it follows the finger.
                            translationX = trackDragOffset()
                            alpha = if (sharpArtworkHidden) 0f else 1f
                        }
                        .clip(compactCorners)
                        .onGloballyPositioned { coordinates ->
                            artworkCoordinates = coordinates
                            queueTrackPartCoordinates[QueueTrackPart.ARTWORK] = coordinates
                            queueTrack?.reportSourcePart(QueueTrackPart.ARTWORK, coordinates, queueBarVisual)
                            val bounds = coordinates.boundsInRoot()
                            artworkBounds = bounds
                            val root = coordinates.findRootCoordinates().size
                            artworkRootSize = Size(root.width.toFloat(), root.height.toFloat())
                            currentArtworkGeometry?.invoke(song?.albumArtUri, bounds,
                                artworkRootSize, preparedCover?.fullyOpaque == true)
                            currentPlaybackArtworkBounds?.invoke(Rect(coordinates.localToScreen(Offset.Zero),
                                Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())))
                        }
                        .testTag("mini_player_artwork")
                        .semantics {
                            this[PlayerCoverSharpHiddenKey] = sharpArtworkHidden
                            this[PlayerCoverCornerRadiiKey] = compactRadii
                            artworkBounds?.let { this[PlayerCoverBoundsKey] = it }
                            song?.albumArtUri?.let { this[PlayerCoverUriKey] = it.toString() }
                        }
                        .border(0.75.dp, Color.White.copy(alpha = 0.26f), compactCorners),
                    cornerRadius = 0.dp,
                    fallbackSeed = song?.albumId ?: 0,
                    onLoadSettled = onArtworkSettled,
                    usePreparedPlayerArtwork = true,
                    usePreparedMiniPlayerThumbnail = true,
                )
                Spacer(Modifier.miniPlayerLiveWidth { liveChromeGeometry.value.artworkGapDp })
                trackTransition.AnimatedContent(
                    modifier = Modifier.weight(1f)
                        .drawWithContent {
                            // Follow the cover on the left. Keep a fixed edge next to the controls.
                            clipRect(left = minOf(0f, trackDragOffset())) { this@drawWithContent.drawContent() }
                        }
                        .graphicsLayer { translationX = trackDragOffset() }
                        .clipToBounds(),
                    contentKey = { it.transitionId },
                    contentAlignment = Alignment.CenterStart,
                    transitionSpec = {
                        val direction = targetState.direction
                        if (initialState.transitionId == targetState.transitionId || !motion.spatialMotionEnabled) {
                            (EnterTransition.None togetherWith ExitTransition.None).using(null)
                        } else {
                            val enter = slideInHorizontally(motion.spatialSpring(.70f, 380f, IntOffset(1, 1))) {
                                -direction * trackEnterDistance
                            } + fadeIn(motion.optical(125))
                            val exit = slideOutHorizontally(motion.response(190)) {
                                direction * trackExitDistance
                            } + fadeOut(motion.optical(155))
                            (enter togetherWith exit).using(null)
                        }
                    },
                ) { presented ->
                val presentedSong = presented.song
                val liveTrack = presented.transitionId == track.transitionId &&
                    presentedSong?.stableKey == song?.stableKey && presentedSong?.albumArtUri == song?.albumArtUri
                val title = presentedSong?.title ?: "未在播放"
                val artist = presentedSong?.displayArtist ?: "选择一首歌开始沉浸之旅"
                val artistStyle = (chromeGeometry.artistSizeSp?.let {
                    MaterialTheme.typography.bodySmall.copy(fontSize = it.sp)
                } ?: MaterialTheme.typography.bodySmall).withAutoGlassReadability(songTextColor(secondaryInk))
                val metadata = rememberPlaybackMetadata(PlaybackMetadataValue(presentedSong?.stableKey, title, artist),
                    metadataAnimationAllowed && liveTrack)
                val labelOpacity = transition.animateFloat(transitionSpec = {
                    if (targetState == EnterExitState.PostExit) motion.optical(66)
                    else motion.optical(85, delayMillis = 60)
                }, label = "Mini player title handoff") { stage ->
                    if (stage == EnterExitState.Visible) 1f else 0f
                }
                Column(Modifier.fillMaxWidth()
                    .graphicsLayer {
                        alpha = if (!motion.spatialMotionEnabled && !liveTrack) 0f else labelOpacity.value
                    }
                    .then(if (liveTrack) Modifier else Modifier.clearAndSetSemantics {})) {
                    PlaybackMetadataLabel(metadata, title, { it.title },
                        Modifier.fillMaxWidth()) { text, textModifier ->
                    Text(
                        text = text,
                        style = (chromeGeometry.titleSizeSp?.let { MaterialTheme.typography.titleSmall.copy(fontSize = it.sp) }
                            ?: MaterialTheme.typography.titleSmall).withAutoGlassReadability(songTextColor(ink)),
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                        maxLines = 1,
                        modifier = textModifier.fillMaxWidth()
                            .onGloballyPositioned {
                                if (!liveTrack) return@onGloballyPositioned
                                queueTrackPartCoordinates[QueueTrackPart.TITLE] = it
                                queueTrack?.reportSourcePart(QueueTrackPart.TITLE, it, queueBarVisual)
                            }
                            .songMetadataMarquee(enabled = metadataAnimationAllowed && liveTrack, iterations = Int.MAX_VALUE),
                    )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .onGloballyPositioned {
                                if (!liveTrack) return@onGloballyPositioned
                                queueTrackPartCoordinates[QueueTrackPart.ARTIST] = it
                                queueTrack?.reportSourcePart(QueueTrackPart.ARTIST, it, queueBarVisual)
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlaybackMetadataLabel(metadata, artist,
                            { it.artist }, Modifier.weight(1f, fill = false)) { text, textModifier ->
                        Text(
                            text = text,
                            style = artistStyle,
                            color = secondaryInk,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip,
                            modifier = textModifier
                                // Keep the platform and VIP marks beside short names. Long names
                                // may use the remaining width and marquee
                                // without pushing the player controls.
                                .songMetadataMarquee(enabled = metadataAnimationAllowed && liveTrack, iterations = Int.MAX_VALUE),
                        )
                        }
                        if (presentedSong != null) {
                            Spacer(Modifier.width(4.dp))
                            PlaybackMusicSourceMark(
                                song = presentedSong,
                                modifier = Modifier.size(12.dp).testTag("mini_player_source_mark"),
                            )
                        }
                        if (presentedSong?.requiresVipBadge() == true) {
                            Spacer(Modifier.width(5.dp))
                            SongVipBadge(
                                song = presentedSong,
                            )
                        }
                    }
                }
                }
                }
                val favoriteButton: @Composable () -> Unit = {
                    SoftLiquidFavoriteButton(
                        songKey = song?.stableKey,
                        isFavorite = isFavorite,
                        enabled = song != null,
                        idleTint = iconInk.copy(alpha = if (song != null) .8f else .28f),
                        onToggleFavorite = onToggleFavorite,
                        modifier = Modifier.size(48.dp),
                        iconModifier = Modifier.size(23.dp),
                        canToggle = { liveChromeGeometry.value.hasSecondaryControls },
                    )
                }
                if (hasSecondaryControls) {
                    if (referenceChrome) Box(
                        Modifier.miniPlayerLiveWidth { liveChromeGeometry.value.secondaryControlSlotDp }.height(48.dp)
                            .clipToBounds().graphicsLayer { alpha = liveChromeGeometry.value.secondaryControlPresence },
                        contentAlignment = Alignment.Center,
                    ) { favoriteButton() } else favoriteButton()
                    Spacer(Modifier.miniPlayerLiveWidth { liveChromeGeometry.value.secondaryControlGapDp })
                }
                IconButton(
                    onClick = onTogglePlay,
                    elasticTap = true,
                    enabled = song != null,
                    modifier = Modifier.size(48.dp),
                ) {
                    SoftLiquidIcon(
                        glyph = if (isPlaying) SoftLiquidGlyph.PAUSE else SoftLiquidGlyph.PLAY,
                        contentDescription = if (isPlaying) "暂停" else "播放",
                        tint = iconInk,
                        modifier = Modifier.size(23.dp),
                    )
                }
                val queueButton: @Composable () -> Unit = {
                IconButton(onClick = {
                    if (liveChromeGeometry.value.hasSecondaryControls)
                        onOpenQueue()
                }, enabled = song != null, modifier = Modifier.size(48.dp)) {
                    QueueListIcon(
                        contentDescription = "播放列表",
                        tint = iconInk.copy(alpha = 0.92f),
                        modifier = Modifier.size(23.dp),
                    )
                }
                }
                if (hasSecondaryControls) {
                    Spacer(Modifier.miniPlayerLiveWidth { liveChromeGeometry.value.secondaryControlGapDp })
                    if (referenceChrome) Box(
                        Modifier.miniPlayerLiveWidth { liveChromeGeometry.value.secondaryControlSlotDp }.height(48.dp)
                            .clipToBounds().graphicsLayer { alpha = liveChromeGeometry.value.secondaryControlPresence },
                        contentAlignment = Alignment.Center,
                    ) { queueButton() } else queueButton()
                }
            }
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 20.dp)
                    .fillMaxWidth()
                    .height(12.dp),
            ) {
                // Read playback position in the draw phase; the endpoint light needs no idle loop.
                Canvas(Modifier.fillMaxSize()) {
                    drawPlaybackProgress(progressProvider(), playbackAccent, 1.5.dp.toPx(), size.height - .75.dp.toPx(), progressInk, progressBrushCache)
                }
            }
            }
        }
    }
    }
    }
}

private fun Modifier.miniPlayerLiveWidth(widthDp: () -> Float): Modifier = layout { measurable, constraints ->
    val width = constraints.constrainWidth(widthDp().dp.roundToPx().coerceAtLeast(0))
    val child = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(width, child.height) { child.placeRelative(0, 0) }
}

private fun Modifier.miniPlayerLiveSize(sizeDp: () -> Float): Modifier = layout { measurable, constraints ->
    val requested = sizeDp().dp.roundToPx().coerceAtLeast(0)
    val width = constraints.constrainWidth(requested)
    val height = constraints.constrainHeight(requested)
    val child = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { child.placeRelative(0, 0) }
}

private fun Modifier.miniPlayerLiveHorizontalPadding(startDp: () -> Float, endDp: () -> Float): Modifier =
    layout { measurable, constraints ->
        val start = startDp().dp.roundToPx().coerceAtLeast(0)
        val end = endDp().dp.roundToPx().coerceAtLeast(0)
        val child = measurable.measure(constraints.offset(horizontal = -start - end))
        layout(constraints.constrainWidth(child.width + start + end), child.height) { child.placeRelative(start, 0) }
    }

