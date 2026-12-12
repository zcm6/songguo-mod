package com.songguomusic.app.ui.screens.player

import android.os.Build
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlin.math.abs
import androidx.compose.foundation.shape.RoundedCornerShape
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.geometry.Offset
import com.songguomusic.app.ui.motion.ImmersivePlaybackBarLink
import com.songguomusic.app.ui.motion.SurfaceFrameShape
import com.songguomusic.app.ui.motion.surfaceFrame
import com.songguomusic.app.ui.motion.surfaceIdentity
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.visibleSurfaceAnchor
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.semantics
import com.songguomusic.app.ui.motion.PlayerCoverBoundsKey
import com.songguomusic.app.ui.motion.PlayerCoverSharpHiddenKey
import com.songguomusic.app.ui.motion.PlayerCoverUriKey
import com.songguomusic.app.ui.motion.PlayerCoverCornerRadiiKey
import com.songguomusic.app.ui.motion.rememberSystemScreenCorners
import com.songguomusic.app.ui.motion.playerCompactArtworkCorners
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.hilt.navigation.compose.hiltViewModel
import com.songguomusic.app.data.remote.supportsSongComments
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.*
import com.songguomusic.app.ui.components.*

/** The immersive page's lower card uses the same controller, rights and dialogs as the full player. */
@Composable
internal fun ImmersivePlaybackCard(
    playerGlassColor: Color,
    onOpenQueue: () -> Unit,
    onOpenPlayer: () -> Unit,
    onHeightChanged: (Dp) -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    onArtworkGeometry: ((Uri?, Rect, Size, Boolean) -> Unit)? = null,
    sharpArtworkHidden: Boolean = false,
    onExpandDragStart: (() -> Unit)? = null,
    onExpandDrag: ((Float) -> Unit)? = null,
    onExpandDragEnd: ((Float, Boolean, Float) -> Unit)? = null,
    viewModel: NowPlayingViewModel = hiltViewModel(),
    playbackBarLink: ImmersivePlaybackBarLink? = null,
    queueSourceKey: String? = null,
) {
    val motion = LocalSongMotion.current
    val materialSource = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current
    val materialDark = !LocalGlassDarkInk.current
    val referencePlaybackGlass = Build.VERSION.SDK_INT >= 31 && materialSource != null
    val queueTrack = LocalQueueTrackMorph.current
    val queueMetadataMayAnimate by remember(queueTrack) {
        derivedStateOf { queueTrack?.sourceMetadataMayAnimate() != false }
    }
    val queueBarVisual = rememberSurfaceVisual(recordOnDemand = true)
    val queueBarForeground = rememberSurfaceVisual(recordOnDemand = true)
    val queueTrackContent = rememberSurfaceVisual(recordOnDemand = true)
    val nativeQueueBar = rememberGraphicsLayer()
    val nativeQueueForeground = rememberGraphicsLayer()
    val surfaceSource = LocalSurfaceSource.current
    val queueSourceToken = remember { Any() }
    val queueBarCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    var queueTrackCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val song by viewModel.currentSong.collectAsStateWithLifecycle()
    val playbackControlShowsPause = viewModel.playbackControlShowsPause.collectAsStateWithLifecycle()
    val displayedSong = song
    val favorite = rememberPlayerSongFavorite(displayedSong, viewModel)
    val playMode by viewModel.playMode.collectAsStateWithLifecycle()
    val sleepTimerState by viewModel.sleepTimerState.collectAsStateWithLifecycle()
    val qualitySwitching by viewModel.qualitySwitching.collectAsStateWithLifecycle()
    val neteaseSvipActive by viewModel.neteaseSvipActive.collectAsStateWithLifecycle()
    val commentsUiState by viewModel.commentsUiState.collectAsStateWithLifecycle()
    val neteaseLoggedIn by viewModel.neteaseLoggedIn.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    var menuOpen by remember { mutableStateOf(false) }
    var qualityMenuOpen by remember { mutableStateOf(false) }
    var showTimerSheet by rememberSaveable { mutableStateOf(false) }
    var showEmilySettingsSheet by rememberSaveable { mutableStateOf(false) }
    var showCommentsSheet by rememberSaveable { mutableStateOf(false) }
    var addTarget by remember(song?.platformRowKey(), active) { mutableStateOf<Song?>(null) }
    val currentArtworkGeometry by rememberUpdatedState(onArtworkGeometry)
    val currentExpandStart by rememberUpdatedState(onExpandDragStart)
    val currentExpandDrag by rememberUpdatedState(onExpandDrag)
    val currentExpandEnd by rememberUpdatedState(onExpandDragEnd)
    val cardHaptics by rememberUpdatedState(LocalHapticFeedback.current)
    val preparedCover = preparedPlayerCoverPixels(song?.albumArtUri)
    val currentArtworkUri by rememberUpdatedState(song?.albumArtUri)
    val currentArtworkPrepared by rememberUpdatedState(preparedCover?.fullyOpaque == true)
    var artworkCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var artworkBounds by remember { mutableStateOf<Rect?>(null) }
    var artworkRootSize by remember { mutableStateOf(Size.Zero) }
    SideEffect {
        artworkBounds?.let { bounds ->
            currentArtworkGeometry?.invoke(song?.albumArtUri, bounds, artworkRootSize, preparedCover?.fullyOpaque == true)
        }
    }
    val density = LocalDensity.current
    val systemCorners = rememberSystemScreenCorners()
    val configuration = LocalConfiguration.current
    val rootView = LocalView.current.rootView
    val nativeRootSize = artworkRootSize.takeIf { it.width > 0f && it.height > 0f }
        ?: Size(rootView.width.takeIf { it > 0 }?.toFloat() ?: with(density) { configuration.screenWidthDp.dp.toPx() },
            rootView.height.takeIf { it > 0 }?.toFloat() ?: with(density) { configuration.screenHeightDp.dp.toPx() })
    val compactSize = with(density) { Size(40.dp.toPx(), 40.dp.toPx()) }
    val compactCorners = playerCompactArtworkCorners(systemCorners, nativeRootSize, compactSize, density)
    val compactRadii = listOf(compactCorners.topStart, compactCorners.topEnd,
        compactCorners.bottomEnd, compactCorners.bottomStart).map { it.toPx(compactSize, density) }

    var menuBottomLimitPx by remember { mutableStateOf<Int?>(null) }
    val qualitySource = song?.source?.takeIf { it.supportsPlaybackQuality() }
    val displayedQuality = actualPlaybackQualityForUi(song)

    LaunchedEffect(song?.stableKey, active) {
        if (!active) return@LaunchedEffect
        qualityMenuOpen = false
        viewModel.refreshPlaybackAvailability()
        if (showCommentsSheet) {
            val current = song
            if (current?.supportsSongComments() == true) {
                if (current.source == MusicSource.NETEASE) viewModel.ensureComments(current)
            } else {
                showCommentsSheet = false
            }
        }
    }

    val openPlayer by rememberUpdatedState {
        menuOpen = false
        qualityMenuOpen = false
        onOpenPlayer()
    }
    val openSwipeThreshold = with(density) { 48.dp.toPx() }
    val cardInteraction = remember { MutableInteractionSource() }
    val nativeShape = remember { RoundedCornerShape(20.dp) }
    var cardScreenBounds by remember { mutableStateOf<Rect?>(null) }
    var rowHeightPx by remember { mutableFloatStateOf(with(density) { 60.dp.toPx() }) }
    val shape: Shape = remember(playbackBarLink, nativeShape) {
        object : Shape {
            override fun createOutline(size: Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                density: androidx.compose.ui.unit.Density): androidx.compose.ui.graphics.Outline {
                val link = playbackBarLink
                if (link == null || link.progress() >= 0.999f) {
                    return nativeShape.createOutline(size, layoutDirection, density)
                }
                val frame = cardScreenBounds?.let { link.frame(it, with(density) { 20.dp.toPx() }) }
                return (frame?.let(::SurfaceFrameShape) ?: nativeShape).createOutline(size, layoutDirection, density)
            }
        }
    }
    val sharedPlaybackGlass = LocalLiquidGlassMaterialMode.current != null
    val readQueueAnchor by rememberUpdatedState<() -> SurfaceAnchor?>({
        val coordinates = queueBarCoordinates[0]?.takeIf { it.isAttached }
        val localRadius = with(density) { 20.dp.toPx() }
        val frame = cardScreenBounds?.let { playbackBarLink?.frame(it, localRadius) }
        if (coordinates == null || !queueBarVisual.available) null
        else if (frame != null) SurfaceAnchor(frame.bounds,
            frame.localRadius * frame.scale, visual = queueBarVisual)
        else coordinates.visibleSurfaceAnchor(localRadius)?.let { anchor ->
            // An inline scene can still be scaled by its page's return gesture.
            // Keep the corner in the same physical screen space as its bounds.
            val scale = minOf(anchor.bounds.width / coordinates.size.width,
                anchor.bounds.height / coordinates.size.height)
            anchor.copy(radius = (localRadius * scale).coerceIn(0f, anchor.bounds.size.minDimension / 2f),
                visual = queueBarVisual)
        }
    })
    SideEffect {
        queueBarVisual.foreground = queueBarForeground
        queueBarForeground.recordingOwner = queueBarVisual
        queueTrackContent.recordingOwner = queueBarVisual
        queueBarVisual.fixedGlassDark = materialDark
        queueTrackCoordinates?.takeIf { it.isAttached }?.let { coordinates ->
            queueTrack?.reportSource(song?.stableKey, coordinates, queueBarVisual, queueTrackContent)
        }
    }
    DisposableEffect(surfaceSource, queueSourceKey) {
        if (queueSourceKey != null)
            surfaceSource.registerAnchorTarget(queueSourceToken, queueSourceKey) { readQueueAnchor() }
        onDispose { surfaceSource.unregisterReturnTarget(queueSourceToken) }
    }
    DisposableEffect(queueTrack, queueBarVisual) {
        onDispose { queueTrack?.clearSource(queueBarVisual) }
    }
    ProvideSongChromePlaybackMaterial(source = materialSource, dark = materialDark,
        reducedMotion = !motion.animationsEnabled) {
    Box(modifier.fillMaxWidth()
        .onSizeChanged { with(density) { onHeightChanged(it.height.toDp()) } }
        .onGloballyPositioned { coordinates ->
            menuBottomLimitPx = (coordinates.boundsInWindow().top - with(density) { 10.dp.toPx() }).toInt()
            val bounds = Rect(coordinates.localToScreen(Offset.Zero), Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
            cardScreenBounds = bounds
            playbackBarLink?.bindDestination(bounds, rowHeightPx, density.density)
        }
        .then(if (playbackBarLink == null) Modifier else Modifier.graphicsLayer {
            if (playbackBarLink.progress() >= 0.999f) {
                scaleX = 1f; scaleY = 1f
                translationX = 0f; translationY = 0f
                clip = false
                return@graphicsLayer
            }
            val destination = cardScreenBounds ?: return@graphicsLayer
            val frame = playbackBarLink.frame(destination, 20.dp.toPx()) ?: return@graphicsLayer
            scaleX = frame.scale; scaleY = frame.scale
            translationX = frame.bounds.center.x - destination.center.x
            translationY = frame.bounds.center.y - destination.center.y
            this.shape = SurfaceFrameShape(frame)
            clip = true
        }.surfaceIdentity(
            progress = playbackBarLink::progress,
            anchor = {
                val destination = cardScreenBounds
                playbackBarLink.source?.let {
                    if (destination == null) it else it.copy(bounds = it.bounds.translate(-destination.topLeft))
                }
            },
            frameAt = { anchor, destination, p -> surfaceFrame(anchor, destination, p, with(density) { 20.dp.toPx() }) },
            sourceMagnification = { _, p -> playbackBarLink.source?.let { playbackBarLink.sourceMagnification(it, p) } ?: 1f },
            sourceContentOffset = { _, frame, zoom, p ->
                val destination = cardScreenBounds
                val source = playbackBarLink.source
                if (source == null || destination == null) Offset.Zero else playbackBarLink.sourceOffset(source,
                    frame.copy(bounds = frame.bounds.translate(destination.topLeft)), zoom, p, destination)
            },
            sourceOwnsStart = playbackBarLink.handoffToSourceAtOrigin,
        ))
        // Record inside the Home-to-stage projection: a queue source is the
        // actual native immersive card, with its screen pose supplied above.
        .armSurfaceVisualOnTouch(queueBarVisual)
        .onGloballyPositioned { queueBarCoordinates[0] = it }
        .drawWithContent {
            val linkSettled = playbackBarLink == null || playbackBarLink.progress() >= 0.999f
            if (linkSettled && !queueBarVisual.shouldRecordNow()) {
                drawContent()
                queueBarVisual.markVisibleDraw()
                return@drawWithContent
            }
            val nativeBounds = Rect(Offset.Zero, size)
            val frame = if (linkSettled) null else cardScreenBounds?.let { playbackBarLink?.frame(it, with(density) { 20.dp.toPx() }) }
            val nativeClip = frame?.localClip ?: nativeBounds
            val worldSize = readQueueAnchor()?.bounds?.size ?: size
            val pixels = IntSize(worldSize.width.roundToInt().coerceAtLeast(1),
                worldSize.height.roundToInt().coerceAtLeast(1))
            val direct = abs(nativeClip.left) < .01f && abs(nativeClip.top) < .01f &&
                abs(nativeClip.right - size.width) < .01f && abs(nativeClip.bottom - size.height) < .01f &&
                abs(worldSize.width - size.width) < .01f && abs(worldSize.height - size.height) < .01f
            val actual = if (direct) {
                // The settled card needs no intermediate whole-card recording.
                queueBarVisual.layer.record { this@drawWithContent.drawContent() }
                queueBarVisual.layer
            } else {
                nativeQueueBar.record { this@drawWithContent.drawContent() }
                recordImmersiveQueueViewport(queueBarVisual.layer, nativeQueueBar, nativeClip, pixels)
                nativeQueueBar
            }
            // The inner producer is visited above before its viewport is projected.
            // Keep the glyph viewport identical to the full source: the card
            // consumer must not fit a 136dp native row into a 72dp painted clip.
            recordImmersiveQueueViewport(queueBarForeground.layer, nativeQueueForeground, nativeClip, pixels)
            val sourceReplaced = queueBarVisual.replaced()
            if (!sourceReplaced) {
                drawLayer(actual)
                queueBarVisual.markVisibleDraw()
            }
            // Retain the source and foreground display-list dependencies even
            // after their travelling identity has faded. Only the original
            // native card paints here; projected recordings are consumer data.
            drawContext.canvas.saveLayer(nativeBounds, queueBarVisual.concealedPaint)
            if (sourceReplaced) drawLayer(actual)
            if (!direct) drawLayer(queueBarVisual.layer)
            drawLayer(queueBarForeground.layer)
            drawContext.canvas.restore()
        }
        .then(if (sharedPlaybackGlass && !referencePlaybackGlass)
            Modifier.unifiedPlaybackGlassShadow(shape) else Modifier)
        .onboardingAnchor("immersive_controls", enabled = active)
        .clip(shape)
        .pointerInput(openSwipeThreshold) {
            var horizontal = 0f
            var vertical = 0f
            var axis = 0
            var expanding = false
            var upwardDetentFired = false
            val velocity = VelocityTracker()
            // Children get the first chance to handle movement (notably the seek slider).
            // Once dragging begins, the card click is cancelled, so opening happens only once.
            detectDragGestures(
                onDragStart = {
                    horizontal = 0f; vertical = 0f; axis = 0; expanding = false; upwardDetentFired = false
                    velocity.resetTracking()
                },
                onDrag = { change, amount ->
                    change.consume()
                    horizontal += amount.x
                    vertical += amount.y
                    velocity.addPosition(change.uptimeMillis, change.position)
                    if (axis == 0) {
                        if (abs(horizontal) > abs(vertical) * 1.2f) axis = 1
                        else if (vertical < 0f && abs(vertical) > abs(horizontal) * 1.2f) {
                            axis = 2
                            if (currentExpandStart != null) {
                                artworkCoordinates?.takeIf { it.isAttached }?.let { coordinates ->
                                    val bounds = coordinates.boundsInRoot()
                                    val root = coordinates.findRootCoordinates().size
                                    artworkBounds = bounds
                                    artworkRootSize = Size(root.width.toFloat(), root.height.toFloat())
                                    currentArtworkGeometry?.invoke(currentArtworkUri, bounds,
                                        artworkRootSize, currentArtworkPrepared)
                                }
                                menuOpen = false
                                qualityMenuOpen = false
                                expanding = true
                                currentExpandStart?.invoke()
                            }
                        }
                    }
                    if (axis == 2) {
                        if (!upwardDetentFired && vertical <= -openSwipeThreshold) {
                            upwardDetentFired = true
                            cardHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        } else if (upwardDetentFired && vertical > -openSwipeThreshold * 0.72f) {
                            upwardDetentFired = false
                        }
                    }
                    if (expanding) currentExpandDrag?.invoke(vertical)
                },
                onDragEnd = {
                    if (expanding) currentExpandEnd?.invoke(velocity.calculateVelocity().y, false, openSwipeThreshold)
                    else if (vertical <= -openSwipeThreshold && -vertical >= abs(horizontal) * 1.2f) openPlayer()
                    horizontal = 0f; vertical = 0f
                },
                onDragCancel = {
                    if (expanding) currentExpandEnd?.invoke(0f, true, openSwipeThreshold)
                    horizontal = 0f; vertical = 0f
                },
            )
        }
        .clickable(interactionSource = cardInteraction, indication = rememberGlassIconIndication(GlassPressKind.Card),
            onClickLabel = "打开播放页", onClick = { openPlayer() })) {
    if (referencePlaybackGlass) {
        Box(Modifier.matchParentSize().songChromePlaybackMaterial(shape))
    } else if (sharedPlaybackGlass) {
        PlaybackGlassBackground(shape, Modifier.matchParentSize(), playerGlassColor, unifiedSurface = true)
    } else {
        Box(Modifier.matchParentSize().background(playerGlassColor.copy(alpha = .08f)))
        Box(Modifier.matchParentSize().artworkDiffusion(opacity = .32f))
        Box(Modifier.matchParentSize().immersiveGlassLight(LocalPlaybackLight.current, shape))
    }
    Column(Modifier.fillMaxWidth().drawWithContent {
        if (!queueBarForeground.shouldRecordNow()) {
            drawContent()
            return@drawWithContent
        }
        nativeQueueForeground.record { this@drawWithContent.drawContent() }
        drawLayer(nativeQueueForeground)
    }
        .padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .onSizeChanged {
                rowHeightPx = it.height.toFloat()
                cardScreenBounds?.let { bounds -> playbackBarLink?.bindDestination(bounds, rowHeightPx, density.density) }
            }.graphicsLayer {
                val destination = cardScreenBounds ?: return@graphicsLayer
                val pose = playbackBarLink?.rowPose(destination, rowHeightPx, density.density) ?: return@graphicsLayer
                transformOrigin = TransformOrigin(0f, 0f)
                scaleX = pose.scale; scaleY = pose.scale
                translationX = pose.translation.x; translationY = pose.translation.y
            }.onGloballyPositioned { coordinates ->
                queueTrackCoordinates = coordinates
                queueTrack?.reportSource(song?.stableKey, coordinates, queueBarVisual, queueTrackContent)
            }.queueTrackSource(queueTrack, song?.stableKey, queueTrackContent,
                preserveUnsharedContent = true), verticalAlignment = Alignment.CenterVertically) {
            ArtworkImage(song?.albumArtUri, Modifier.size(40.dp)
                .clip(compactCorners)
                .onGloballyPositioned { coordinates ->
                    artworkCoordinates = coordinates
                    queueTrack?.reportSourcePart(QueueTrackPart.ARTWORK, coordinates, queueBarVisual)
                    val bounds = coordinates.boundsInRoot()
                    artworkBounds = bounds
                    val root = coordinates.findRootCoordinates().size
                    artworkRootSize = Size(root.width.toFloat(), root.height.toFloat())
                    currentArtworkGeometry?.invoke(song?.albumArtUri, bounds,
                        artworkRootSize, preparedCover?.fullyOpaque == true)
                }
                .graphicsLayer { alpha = if (sharpArtworkHidden) 0f else 1f }
                .testTag("immersive_player_artwork")
                .semantics {
                    this[PlayerCoverSharpHiddenKey] = sharpArtworkHidden
                    this[PlayerCoverCornerRadiiKey] = compactRadii
                    artworkBounds?.let { this[PlayerCoverBoundsKey] = it }
                    song?.albumArtUri?.let { this[PlayerCoverUriKey] = it.toString() }
                },
                cornerRadius = 0.dp, fallbackSeed = song?.stableKey.orEmpty(), usePreparedPlayerArtwork = true)
            Spacer(Modifier.width(10.dp))
            SongInformationRow(
                song = song, currentLyric = "", qualitySource = qualitySource,
                selectedQuality = displayedQuality, displayedQuality = displayedQuality,
                qualityCap = song?.playbackQualityCap,
                unavailableQualities = song?.unavailablePlaybackQualities.orEmpty(),
                qualityAvailabilityKnown = song?.hasPlaybackQualityAvailability == true,
                neteaseSvipActive = neteaseSvipActive, qualitySwitching = qualitySwitching,
                qualityMenuOpen = qualityMenuOpen, qualityGlassColor = playerGlassColor,
                onQualityMenuChange = { if (it) menuOpen = false; qualityMenuOpen = it },
                onChangePlaybackQuality = viewModel::changePlaybackQuality,
                onOpenComments = {}, onOpenQueue = onOpenQueue, showInlineActions = false, compact = true,
                modifier = Modifier.weight(1f).testTag("immersive_player_metadata"),
                metadataMotionAllowed = active && queueMetadataMayAnimate,
                titleModifier = Modifier.onGloballyPositioned {
                    queueTrack?.reportSourcePart(QueueTrackPart.TITLE, it, queueBarVisual)
                },
                artistModifier = Modifier.onGloballyPositioned {
                    queueTrack?.reportSourcePart(QueueTrackPart.ARTIST, it, queueBarVisual)
                },
                titleActions = {
                    Row(Modifier.testTag("immersive_player_actions"), verticalAlignment = Alignment.CenterVertically) {
                        CompositionLocalProvider(LocalUnifiedPlaybackSurface provides true) {
                        PlayerMoreAction(
                            menuGlassColor = playerGlassColor, menuOpen = menuOpen, showLyrics = false, song = song,
                            onMenuChange = { if (it) qualityMenuOpen = false; menuOpen = it },
                            onAddToPlaylist = { addTarget = displayedSong },
                            onToggleLyrics = onOpenPlayer,
                            onRemoveCurrent = viewModel::removeCurrentSong,
                            openPlayerAction = true, compact = true,
                            menuBottomLimitPx = menuBottomLimitPx,
                            anchoredButtonMorph = true,
                            onOpenEmilySettings = { qualityMenuOpen = false; showEmilySettingsSheet = true },
                            onOpenSleepTimer = { qualityMenuOpen = false; showTimerSheet = true },
                            timerActive = sleepTimerState.isActive,
                            onOpenComments = {
                                qualityMenuOpen = false
                                val current = song
                                if (current?.supportsSongComments() == true) {
                                    if (current.source == MusicSource.NETEASE) viewModel.ensureComments(current)
                                    showCommentsSheet = true
                                } else {
                                    surfaceSource.claimHandoff()?.complete()
                                }
                            },
                        )
                        }
                        IconButton(onClick = { menuOpen = false; qualityMenuOpen = false; onOpenQueue() },
                            modifier = Modifier.size(36.dp)) {
                            QueueListIcon(contentDescription = "播放列表", tint = SoftLiquidPearlWhite.copy(alpha = .88f),
                                modifier = Modifier.size(22.dp))
                        }
                    }
                },
            )
        }
        ImmersivePlaybackSeekSection(viewModel)
        CorePlaybackControls(song != null, playbackControlShowsPause.value, favorite, playMode,
            viewModel::cyclePlayMode, viewModel::previous, viewModel::togglePlay,
            viewModel::next, { displayedSong?.let { viewModel.togglePlayerFavorite(it, favorite) } },
            modifier = Modifier.testTag("immersive_player_transport"), compact = true,
            favoriteSongKey = song?.platformRowKey())
    }

    }
    } // The same fixed-foreground playback material as Home.

    if (showEmilySettingsSheet) {
        val emilySettings by viewModel.emilyVisualSettings.collectAsStateWithLifecycle()
        val showTranslation by viewModel.showLyricsTranslation.collectAsStateWithLifecycle()
        val lyricOffset by viewModel.lyricsOffsetMs.collectAsStateWithLifecycle()
        EmilySettingsSheet(settings = emilySettings, showTranslation = showTranslation,
            lyricsOffsetMs = lyricOffset, glassColor = playerGlassColor,
            onSettingsChange = viewModel::setEmilyVisualSettings,
            onShowTranslationChange = viewModel::setShowLyricsTranslation,
            onLyricsOffsetChange = viewModel::setLyricsOffsetMs,
            onDismiss = { showEmilySettingsSheet = false })
    }

    // Existing timer, comment and playlist dialogs are wired below.
    if (showTimerSheet) {
        SleepTimerSheet(
            timerState = sleepTimerState,
            glassColor = playerGlassColor,
            activeTint = SoftLiquidActiveTint,
            onSetTimer = { minutes, finishCurrentTrack ->
                viewModel.setSleepTimer(minutes, finishCurrentTrack)
            },
            onCancelTimer = {
                viewModel.setSleepTimer(null)
            },
            onFinishCurrentTrackChange = viewModel::setSleepTimerFinishCurrentTrack,
            onDismiss = { showTimerSheet = false },
        )
    }

    val commentsSong = song
    if (showCommentsSheet && commentsSong?.source == MusicSource.QQ) {
        QqSongCommentsSheet(
            song = commentsSong,
            glassColor = playerGlassColor,
            isFavorite = favorite?.liked,
            onDismiss = { showCommentsSheet = false },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
            viewModel = hiltViewModel(key = "immersive-qq-comments"),
        )
    } else if (showCommentsSheet && commentsSong?.source == MusicSource.KUGOU) {
        KugouSongCommentsSheet(
            song = commentsSong,
            glassColor = playerGlassColor,
            isFavorite = favorite?.liked,
            onDismiss = { showCommentsSheet = false },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
            viewModel = hiltViewModel(key = "immersive-kugou-comments"),
        )
    } else if (showCommentsSheet && commentsSong?.source == MusicSource.QISHUI) {
        QishuiSongCommentsSheet(
            song = commentsSong,
            glassColor = playerGlassColor,
            isFavorite = favorite?.liked,
            onDismiss = { showCommentsSheet = false },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
            viewModel = hiltViewModel(key = "immersive-qishui-comments"),
        )
    } else if (showCommentsSheet && commentsSong?.source == MusicSource.BODIAN) {
        BodianSongCommentsSheet(
            song = commentsSong,
            glassColor = playerGlassColor,
            isFavorite = favorite?.liked,
            onDismiss = { showCommentsSheet = false },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
            viewModel = hiltViewModel(key = "immersive-bodian-comments"),
        )
    } else if (showCommentsSheet && commentsSong?.source == MusicSource.NETEASE) {
        val stateMatchesSong = commentsUiState.songKey == commentsSong.stableKey
        NeteaseCommentsSheet(
            song = commentsSong,
            lazyVoicePlayer = true,
            comments = if (stateMatchesSong) commentsUiState.comments else emptyList(),
            totalCount = if (stateMatchesSong) commentsUiState.totalCount else 0L,
            sort = commentsUiState.sort,
            initialLoading = !stateMatchesSong || commentsUiState.initialLoading,
            loadingMore = stateMatchesSong && commentsUiState.loadingMore,
            hasMore = stateMatchesSong && commentsUiState.hasMore,
            posting = stateMatchesSong && commentsUiState.posting,
            errorMessage = commentsUiState.errorMessage.takeIf { stateMatchesSong },
            paginationErrorMessage = commentsUiState.paginationErrorMessage.takeIf { stateMatchesSong },
            replyThreads = if (stateMatchesSong) commentsUiState.replyThreads else emptyMap(),
            isLoggedIn = neteaseLoggedIn,
            isFavorite = favorite?.liked,
            glassColor = playerGlassColor,
            onDismiss = { showCommentsSheet = false },
            onSortSelected = { viewModel.selectCommentSort(commentsSong, it) },
            onLoadMore = { viewModel.loadMoreComments(commentsSong) },
            onSendComment = { content, replyToCommentId, replyThreadRootCommentId ->
                viewModel.sendComment(
                    song = commentsSong,
                    content = content,
                    replyToCommentId = replyToCommentId,
                    replyThreadRootCommentId = replyThreadRootCommentId,
                )
            },
            onToggleLike = { comment ->
                if (neteaseLoggedIn) viewModel.toggleCommentLike(commentsSong, comment.id)
            },
            onLoadReplies = { commentId ->
                viewModel.loadCommentReplies(commentsSong, commentId)
            },
            onLoadMoreReplies = { commentId ->
                viewModel.loadMoreCommentReplies(commentsSong, commentId)
            },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
        )
    }

    addTarget?.let { target ->
        if (target.isLocal) {
            AddToPlaylistDialog(
                playlists = playlists,
                onAddTo = { id -> viewModel.addToPlaylist(id, target.id); addTarget = null },
                onCreateAndAdd = { name -> viewModel.createAndAdd(name, target.id); addTarget = null },
                onDismiss = { addTarget = null },
                song = target,
                glassColor = playerGlassColor,
            )
        } else {
            PlayerCloudPlaylistDialog(
                song = target,
                glassColor = playerGlassColor,
                viewModel = viewModel,
                onDismiss = { addTarget = null },
            )
        }
    }

}

/** Isolate high-frequency playback position ticks so the 600-line playback card never recomposes every frame. */
@Composable
private fun ImmersivePlaybackSeekSection(viewModel: NowPlayingViewModel) {
    val positionMs by viewModel.positionMs.collectAsStateWithLifecycle()
    val durationMs by viewModel.durationMs.collectAsStateWithLifecycle()
    SeekArea(positionMs, durationMs, viewModel::seekTo, compact = true)
}

/** A display-list viewport in the same physical footprint advertised by its anchor. */
private fun DrawScope.recordImmersiveQueueViewport(
    target: GraphicsLayer,
    source: GraphicsLayer,
    nativeClip: Rect,
    pixels: IntSize,
) {
    target.record(size = pixels) {
        if (nativeClip.width <= 0f || nativeClip.height <= 0f ||
            source.isReleased || source.size.width <= 0 || source.size.height <= 0) return@record
        // Normalize to the integer recording viewport. Its consumer's existing
        // anchor/viewport fit restores the exact physical world scale, without
        // squeezing the un-cropped native card on either axis.
        clipRect {
            scale(pixels.width / nativeClip.width, pixels.height / nativeClip.height, Offset.Zero) {
                translate(-nativeClip.left, -nativeClip.top) { drawLayer(source) }
            }
        }
    }
}
