package com.songguomusic.app.ui.screens.player

import com.songguomusic.app.ui.components.ProvideGlassArtworkBackdrop
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.components.demoLiquidGlass
import com.songguomusic.app.ui.QueueSongFavorite
import com.songguomusic.app.ui.components.SoftLiquidFavoriteButton
import com.songguomusic.app.ui.components.demoGlassForegroundColor
import com.songguomusic.app.ui.glass.*
import com.songguomusic.app.ui.components.LocalLiquidGlassMaterialMode
import com.songguomusic.app.ui.components.LocalPlaybackLight
import com.songguomusic.app.ui.components.PlaybackProgressBrushCache
import com.songguomusic.app.ui.components.drawPlaybackProgress
import com.songguomusic.app.ui.components.PlaybackMetadataLabel
import com.songguomusic.app.ui.components.PlaybackMusicSourceMark
import com.songguomusic.app.ui.components.CustomPageBackgroundImage
import com.songguomusic.app.ui.components.LocalCustomPageBackground
import com.songguomusic.app.ui.components.pageSceneBackground
import com.songguomusic.app.ui.motion.PlaybackMetadataValue
import com.songguomusic.app.ui.motion.rememberPlaybackMetadata

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import com.songguomusic.app.ui.motion.NowPlayingArtworkIdentity
import com.songguomusic.app.ui.motion.NowPlayingArtworkIdentityKey
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.playbackQualityCap
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.supportsPlaybackQuality
import com.songguomusic.app.data.model.supportsSongDownload
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.lyrics.LyricsStage
import com.songguomusic.app.lyrics.LyricsStageHeaderHeight
import com.songguomusic.app.lyrics.LyricsStageTopPadding
import com.songguomusic.app.lyrics.SmoothLyricClock
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.ui.PlayerViewModel
import com.songguomusic.app.ui.components.AddToPlaylistDialog
import com.songguomusic.app.ui.components.CommentListIcon
import com.songguomusic.app.ui.components.ImmersiveArtworkBackground
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalSongDownloadRequest
import com.songguomusic.app.ui.components.PlayerMenuMaterialMode
import com.songguomusic.app.ui.components.NeteaseCommentsSheet
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.ui.components.PlaybackModeIcon
import com.songguomusic.app.ui.components.PlaybackQualityChip
import com.songguomusic.app.ui.components.PlaybackQualityMenu
import com.songguomusic.app.ui.components.QueueListIcon
import com.songguomusic.app.ui.components.NowPlayingQueueStage
import com.songguomusic.app.ui.components.QueuePlayerDragHorizontalOutset
import com.songguomusic.app.ui.components.clipReorderViewport
import com.songguomusic.app.ui.components.SleepTimerSheet
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.SongRowMoreGlyph
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.deriveBarColor
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.motionFrameRate
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.motion.LocalPlayerCoverPresentation
import com.songguomusic.app.ui.motion.immersiveFullControlsAlpha
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.screens.catalog.catalogArtistLink
import com.songguomusic.app.ui.components.OfficialTrackMenuItems
import com.songguomusic.app.ui.screens.catalog.CatalogSongMenuItems
import com.songguomusic.app.ui.theme.DeepBackground
import com.songguomusic.app.ui.theme.NeonCyan
import com.songguomusic.app.util.formatTime
import kotlin.math.abs

private enum class PlayerUpperStage {
    ARTWORK,
    LYRICS,
    QUEUE_FROM_ARTWORK,
    QUEUE_FROM_LYRICS,
}

private const val LyricsArtworkBlendMillis = 180

private val PlayerUpperStage.isQueue: Boolean
    get() = this == PlayerUpperStage.QUEUE_FROM_ARTWORK ||
        this == PlayerUpperStage.QUEUE_FROM_LYRICS

private val PlayerUpperStage.lyricsModeSelected: Boolean
    get() = this == PlayerUpperStage.LYRICS || this == PlayerUpperStage.QUEUE_FROM_LYRICS

private val PlayerUpperStage.usesHomeBackground: Boolean
    get() = this != PlayerUpperStage.ARTWORK

internal const val PLAYER_EDGE_ACTION_SLOT_DP = 48f
internal const val PLAYER_TRANSPORT_ACTION_SLOT_DP = 58f
internal const val PLAYER_CONTROL_GLYPH_DP = 27f
internal const val PLAYER_EDGE_GLYPH_INSET_DP =
    (PLAYER_EDGE_ACTION_SLOT_DP - PLAYER_CONTROL_GLYPH_DP) / 2f

internal fun actualPlaybackQualityForUi(song: Song?): PlaybackQuality? =
    song?.resolvedPlaybackQuality

internal fun playerQueueTitle(queueSource: String, song: Song, playlistKey: String? = null): String? {
    val label = queueSource.trim().takeIf(String::isNotEmpty) ?: return null
    val sourceName = if (song.source == MusicSource.PLUGIN) {
        song.platformData["pluginName"]?.takeIf(String::isNotBlank) ?: song.pluginId
    } else song.source.displayName
    if (sourceName.isNullOrBlank()) return label
    if (playlistKey != null) return when {
        playlistKey.startsWith("PLUGIN:") -> label.removePrefix("$sourceName · ")
        // The plugin management queue stores only the provider for its preview playback.
        song.source == MusicSource.PLUGIN && playlistKey.startsWith("plugin:") && label == sourceName -> null
        // Native playlist queues already store the actual title.
        else -> label
    }
    return when (val suffix = label.removePrefix(sourceName)) {
        "" -> null
        "每日推荐", "私人雷达", "搜索" -> suffix
        else -> label.removePrefix("$sourceName · ")
    }
}

private val PlayerEdgeActionSlotSize = PLAYER_EDGE_ACTION_SLOT_DP.dp
private val PlayerTransportActionSlotSize = PLAYER_TRANSPORT_ACTION_SLOT_DP.dp
private val PlayerControlGlyphSize = PLAYER_CONTROL_GLYPH_DP.dp
private val PlayerEdgeGlyphInset = PLAYER_EDGE_GLYPH_INSET_DP.dp

private fun Modifier.alignToPlayerStartEdge(): Modifier = offset(x = -PlayerEdgeGlyphInset)

private fun Modifier.alignToPlayerEndEdge(): Modifier = offset(x = PlayerEdgeGlyphInset)

internal const val ARTWORK_DISMISS_DIRECTION_DOMINANCE = 1.2f

internal enum class ArtworkDismissDirection {
    PENDING,
    VERTICAL_DOWN,
    VERTICAL_UP,
    REJECTED,
}

/** Stable Full accepts a downward drag; a moving surface can be caught in either vertical direction. */
internal fun classifyArtworkDismissDirection(
    totalX: Float,
    totalY: Float,
    touchSlop: Float,
    allowUpward: Boolean = false,
): ArtworkDismissDirection {
    val horizontal = abs(totalX)
    val vertical = abs(totalY)
    if (maxOf(horizontal, vertical) < touchSlop) return ArtworkDismissDirection.PENDING

    return when {
        horizontal >= vertical * ARTWORK_DISMISS_DIRECTION_DOMINANCE ->
            ArtworkDismissDirection.REJECTED
        totalY < 0f && vertical >= horizontal * ARTWORK_DISMISS_DIRECTION_DOMINANCE ->
            if (allowUpward) ArtworkDismissDirection.VERTICAL_UP else ArtworkDismissDirection.REJECTED
        totalY > 0f && vertical >= horizontal * ARTWORK_DISMISS_DIRECTION_DOMINANCE ->
            ArtworkDismissDirection.VERTICAL_DOWN
        else -> ArtworkDismissDirection.PENDING
    }
}

/** Any real drag must cancel the artwork tap, even when it is horizontal or upward. */
internal fun shouldConsumeArtworkDrag(
    totalX: Float,
    totalY: Float,
    touchSlop: Float,
): Boolean = maxOf(abs(totalX), abs(totalY)) >= touchSlop

private class LyricsFooterGeometry {
    var lyricStageTopPx by mutableFloatStateOf(Float.NaN)
    var footerTopPx by mutableFloatStateOf(Float.NaN)
    var footerBottomPx by mutableFloatStateOf(Float.NaN)
}

/**
 * 静态沉浸式正在播放页。
 *
 * 封面只作为上半屏的沉浸背景，不运行粒子、频谱、漂移、呼吸或封面轮播动画；
 * 底部控制从上到下依次为歌曲信息、进度、核心播放控制和工具栏。
 */
@Composable
fun NowPlayingScreen(
    onBack: () -> Unit,
    onOpenImmersive: () -> Unit,
    initialLyricsSelected: Boolean = false,
    onLyricsSelectedChange: (Boolean) -> Unit = {},
    onDismissDragStart: () -> Unit = {},
    onDismissDrag: (Float) -> Unit = {},
    onDismissDragEnd: (Float, Boolean) -> Unit = { _, cancelled -> if (!cancelled) onBack() },
    canReverseDismissGesture: () -> Boolean = { false },
    moreMenuOpenState: MutableState<Boolean>? = null,
    viewModel: NowPlayingViewModel = hiltViewModel(),
    playerViewModel: PlayerViewModel = hiltViewModel(),
    immersiveButtonScale: () -> Float = { 1f },
    immersiveControlsProgress: (() -> Float)? = null,
    observeImmersiveTransportViewport: ((songKey: String?, artworkUri: String?,
        viewport: IntSize, clearancePx: Float) -> Unit)? = null,
    calibrateImmersiveTransportViewport: Boolean = false,
    immersiveLyricsFooterOffset: ((footerTopPx: Float, footerBottomPx: Float, headerBottomPx: Float) -> Offset)? = null,
) {
    val song by viewModel.currentSong.collectAsStateWithLifecycle()
    LaunchedEffect(song?.stableKey) {
        viewModel.refreshPlaybackAvailability()
    }
    val isPlaying by viewModel.isPlaying.collectAsStateWithLifecycle()
    val playbackControlShowsPause = viewModel.playbackControlShowsPause.collectAsStateWithLifecycle()
    val positionState = viewModel.positionMs.collectAsStateWithLifecycle()
    val durationMs by viewModel.durationMs.collectAsStateWithLifecycle()
    val playMode by viewModel.playMode.collectAsStateWithLifecycle()
    val sleepTimerState by viewModel.sleepTimerState.collectAsStateWithLifecycle()
    val displayedSong = song
    val favorite = rememberPlayerSongFavorite(displayedSong, viewModel)
    val queueSource by viewModel.queueSource.collectAsStateWithLifecycle()
    val queuePlaylistKey by viewModel.queuePlaylistKey.collectAsStateWithLifecycle()
    val lyricsState by viewModel.lyricsState.collectAsStateWithLifecycle()
    val lyricsSongKey = song?.stableKey
    val lyricsMatchSong = lyricsState.songKey == lyricsSongKey
    val lyrics = lyricsState.document.takeIf { lyricsMatchSong }
    val lyricsLoading = lyricsSongKey != null && (!lyricsMatchSong || lyricsState.loading)
    val showLyricsTranslation by viewModel.showLyricsTranslation.collectAsStateWithLifecycle()
    val lyricOffsetMs by viewModel.lyricsOffsetMs.collectAsStateWithLifecycle()
    val lyricFontSizeSp by viewModel.lyricsFontSizeSp.collectAsStateWithLifecycle()
    val palette by viewModel.paletteColors.collectAsStateWithLifecycle()
    val playbackError by viewModel.playbackError.collectAsStateWithLifecycle()
    val qualitySwitching by viewModel.qualitySwitching.collectAsStateWithLifecycle()
    val neteaseSvipActive by viewModel.neteaseSvipActive.collectAsStateWithLifecycle()

    var upperStage by rememberSaveable { mutableStateOf(if (initialLyricsSelected) PlayerUpperStage.LYRICS else PlayerUpperStage.ARTWORK) }
    val showLyrics = upperStage == PlayerUpperStage.LYRICS
    val lyricsModeSelected = upperStage.lyricsModeSelected
    LaunchedEffect(lyricsModeSelected) { onLyricsSelectedChange(lyricsModeSelected) }
    val motion = LocalSongMotion.current
    val upperStageTransition = updateTransition(
        targetState = upperStage,
        label = "nowPlayingUpperStageTransition",
    )
    val homeBackgroundProgress = upperStageTransition.animateFloat(
        transitionSpec = { motion.optical(LyricsArtworkBlendMillis) },
        label = "playerHomeBackgroundProgress",
    ) { stage -> if (stage.usesHomeBackground) 1f else 0f }
    val queueTransitionOffsetPx = with(LocalDensity.current) { 12.dp.roundToPx() }
    val currentDragStart by rememberUpdatedState(onDismissDragStart)
    val currentDrag by rememberUpdatedState(onDismissDrag)
    val currentDragEnd by rememberUpdatedState(onDismissDragEnd)
    val currentCanReverseDismissGesture by rememberUpdatedState(canReverseDismissGesture)
    val dismissHaptics by rememberUpdatedState(LocalHapticFeedback.current)

    // Only the internal queue consumes Back. Lyrics and artwork both dismiss the player host;
    // the host retains the chosen viewing mode for the next opening.
    BackHandler(enabled = upperStage.isQueue) {
        upperStage = when (upperStage) {
            PlayerUpperStage.QUEUE_FROM_ARTWORK -> PlayerUpperStage.ARTWORK
            PlayerUpperStage.QUEUE_FROM_LYRICS -> PlayerUpperStage.LYRICS
            PlayerUpperStage.LYRICS -> { onBack(); return@BackHandler }
            PlayerUpperStage.ARTWORK -> {
                onBack()
                return@BackHandler
            }
        }
    }

    val barPalette by playerViewModel.paletteColors.collectAsStateWithLifecycle()
    val playerGlassColor = remember(barPalette) { deriveBarColor(barPalette) }
    val accent = palette.firstOrNull() ?: NeonCyan
    val qualitySource = song?.source?.takeIf { it.supportsPlaybackQuality() }
    // A platform preference is only the next request target. The chip and popup selection must
    // represent the stream that this song actually resolved to, never the provider-wide default.
    val displayedQuality = actualPlaybackQualityForUi(song)

    val localMenuOpenState = remember { mutableStateOf(false) }
    var menuOpen by (moreMenuOpenState ?: localMenuOpenState)
    var qualityMenuOpen by remember { mutableStateOf(false) }
    var showTimerSheet by rememberSaveable { mutableStateOf(false) }
    var showCommentsSheet by rememberSaveable { mutableStateOf(false) }
    var addTarget by remember(song?.platformRowKey()) { mutableStateOf<Song?>(null) }
    // NavHost can dispose the retained destination while its catalog child is open.
    // Keep the measured artwork anchor in the existing owner's saveable state so
    // returning to Full does not draw one frame with the fallback artwork layout.
    var playerRootHeightPx by rememberSaveable { mutableIntStateOf(0) }
    val playerCoordinates = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    val gestureCoordinates = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    var songInformationTopPx by rememberSaveable { mutableFloatStateOf(Float.NaN) }
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val geometryConfiguration = "${configuration.screenWidthDp}:${configuration.screenHeightDp}:${density.density}:${density.fontScale}"
    val lyricsFooter = remember(immersiveLyricsFooterOffset != null, geometryConfiguration) {
        if (immersiveLyricsFooterOffset != null) LyricsFooterGeometry() else null
    }
    val lyricHeaderExtentPx = with(density) {
        (LyricsStageTopPadding.roundToPx() + LyricsStageHeaderHeight.roundToPx()).toFloat()
    }
    val isSettledArtwork = upperStageTransition.currentState == PlayerUpperStage.ARTWORK &&
        upperStageTransition.targetState == PlayerUpperStage.ARTWORK
    // Reattach the observer when arriving at the stable Full endpoint. Animation by itself
    // updates draw-layer properties and is not guaranteed to trigger layout callbacks.
    val coverTransportObserver = observeImmersiveTransportViewport?.takeIf {
        calibrateImmersiveTransportViewport && isSettledArtwork
    }
    if (observeImmersiveTransportViewport != null && !isSettledArtwork) {
        SideEffect { observeImmersiveTransportViewport(null, null, IntSize.Zero, 0f) }
    }
    val transportGlyphObserver = coverTransportObserver?.let { observer ->
        val (renderedSongKey, renderedArtworkUri) = remember(song) { song?.stableKey to song?.albumArtUri?.toString() }
        val bottomInset = with(density) { 4.dp.toPx() }
        remember(observer, renderedSongKey, renderedArtworkUri, bottomInset) {
            { glyph: LayoutCoordinates ->
                val root = playerCoordinates[0]
                if (root != null && root.isAttached && glyph.isAttached) {
                    val bottom = root.localPositionOf(glyph, Offset(0f, glyph.size.height.toFloat())).y
                    observer(renderedSongKey, renderedArtworkUri, root.size, root.size.height - bottom - bottomInset)
                }
            }
        }
    }
    fun nativeTopInPlayer(coordinates: LayoutCoordinates): Float {
        val root = playerCoordinates[0]
        return if (root != null && root.isAttached && coordinates.isAttached) {
            root.localPositionOf(coordinates, Offset.Zero).y
        } else Float.NaN
    }
    fun lyricsFooterOffset(): Offset {
        val geometry = lyricsFooter ?: return Offset.Zero
        if (!showLyrics || upperStageTransition.currentState != PlayerUpperStage.LYRICS) return Offset.Zero
        return immersiveLyricsFooterOffset?.invoke(
            geometry.footerTopPx,
            geometry.footerBottomPx,
            geometry.lyricStageTopPx + lyricHeaderExtentPx,
        ) ?: Offset.Zero
    }
    var measuredGeometryConfiguration by rememberSaveable { mutableStateOf(geometryConfiguration) }
    if (measuredGeometryConfiguration != geometryConfiguration) {
        playerRootHeightPx = 0
        songInformationTopPx = Float.NaN
        measuredGeometryConfiguration = geometryConfiguration
    }
    LaunchedEffect(song?.stableKey) {
        qualityMenuOpen = false
        if (showCommentsSheet) {
            val current = song
            if (current?.supportsSongComments() == true) {
                if (current.source == MusicSource.NETEASE) viewModel.ensureComments(current)
            } else {
                showCommentsSheet = false
            }
        }
    }
    val artworkGeometryReady = playerRootHeightPx > 0 && songInformationTopPx.isFinite() && songInformationTopPx > 0f
    val artworkAreaEndFraction = if (artworkGeometryReady) {
        (songInformationTopPx / playerRootHeightPx).coerceIn(0f, 1f)
    } else {
        0.68f
    }
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val lyricsLifecycle = LocalLifecycleOwner.current.lifecycle
    val lyricsLifecycleState by lyricsLifecycle.currentStateAsState()
    val hasWordTimedLyrics = remember(lyrics) {
        lyrics?.lines?.any { it.words.isNotEmpty() } == true
    }
    val readLyricFrames = showLyrics && isPlaying && windowFocused &&
        lyricsLifecycleState.isAtLeast(Lifecycle.State.RESUMED) &&
        !showCommentsSheet && !showTimerSheet && addTarget == null &&
        hasWordTimedLyrics
    DisposableEffect(viewModel, readLyricFrames) {
        if (readLyricFrames) {
            viewModel.acquireWordTimedLyricsClock()
            onDispose { viewModel.releaseWordTimedLyricsClock() }
        } else {
            onDispose {}
        }
    }
    // Read current StateFlow value without subscribing NowPlayingScreen's root composition to positionMs ticks.
    val lyricClock = remember(lyricsSongKey, readLyricFrames) { SmoothLyricClock() }
    val lyricFramePositionExact = remember(lyricsSongKey, readLyricFrames) {
        mutableDoubleStateOf(viewModel.positionMs.value.toDouble())
    }
    LaunchedEffect(viewModel, lyricsLifecycle, lyricsSongKey, readLyricFrames) {
        if (readLyricFrames && lyricsSongKey != null) {
            lyricsLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                lyricClock.reset()
                while (true) {
                    withFrameNanos { frameNanos ->
                        viewModel.currentLyricPlaybackClockSample(lyricsSongKey)?.let { sample ->
                            lyricFramePositionExact.doubleValue = lyricClock.sample(
                                frameNanos = frameNanos,
                                rawPositionMs = sample.positionMs,
                                isPlaying = sample.isActuallyPlaying,
                                playbackSpeed = sample.playbackSpeed,
                            )
                        }
                    }
                }
            }
        }
    }
    val lyricPositionExactMs = remember(readLyricFrames, lyricFramePositionExact, lyricOffsetMs, positionState) {
        {
            val position = if (readLyricFrames) lyricFramePositionExact.doubleValue else positionState.value.toDouble()
            (position + lyricOffsetMs.toDouble()).coerceAtLeast(0.0)
        }
    }
    val lyricPositionMs = remember(lyricPositionExactMs) {
        { lyricPositionExactMs().toLong() }
    }
    val currentLyricIndexState = remember(lyrics, lyricPositionMs) {
        derivedStateOf(structuralEqualityPolicy()) {
            lyrics?.indexAt(lyricPositionMs()) ?: -1
        }
    }
    val lyricsLoadingLabel = stringResource(R.string.lyrics_loading)
    val noLyricsLabel = stringResource(R.string.no_lyrics)

    val coverPresentation = LocalPlayerCoverPresentation.current
    val playerPopupBackdrop = LocalPopupCoverBackdrop.current
    ProvideGlassArtworkBackdrop { artworkCapture ->
    val commentSurfaceSource = LocalSurfaceSource.current
    val commentOwner = LocalSurfaceOwner.current
    val commentsButtonSourceKey = remember(commentOwner) {
        "player-comments:$commentOwner:${java.util.UUID.randomUUID()}"
    }
    val commentsBodyBackdrop = LocalGlassBackgroundBackdrop.current
    val openComments: () -> Unit = {
        qualityMenuOpen = false
        val current = song
        if (current?.supportsSongComments() == true) {
            if (current.source == MusicSource.NETEASE) viewModel.ensureComments(current)
            showCommentsSheet = true
        }
    }
    val openCommentsFromButton: () -> Unit = {
        val current = song
        if (current?.supportsSongComments() == true) {
            commentSurfaceSource.returnAnchor(commentsButtonSourceKey)?.let { live ->
                commentSurfaceSource.recordAnchor(live) {
                    commentSurfaceSource.returnAnchor(commentsButtonSourceKey)
                }
                val childKey = "menu-child:$commentOwner:comments:${current.stableKey}"
                val incoming = commentSurfaceSource.beginHandoff(
                    returnAnchor = { commentSurfaceSource.returnAnchor(commentsButtonSourceKey) },
                    referenceChildCard = true,
                    referenceChildKey = childKey,
                    referenceChildBackdrop = commentsBodyBackdrop,
                    entryAnchorOverride = live,
                ) {}
                commentSurfaceSource.reopenReferenceChild(childKey, incoming)
            }
        }
        openComments()
    }
    val openCommentsFromMenu: () -> Unit = {
        // The menu row has already supplied its precise source and parent token.
        if (song?.supportsSongComments() != true) commentSurfaceSource.claimHandoff()?.complete()
        openComments()
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                // Prepared artwork already supplies the single fading opaque backdrop.
                // A second fading DeepBackground would compound that fade before the handoff.
                if (coverPresentation?.artworkOnlyScaled != true &&
                    (coverPresentation?.wholePageScaled == true || coverPresentation?.active?.value != true))
                    drawRect(DeepBackground)
            }
            .semantics {
                this[NowPlayingArtworkIdentityKey] = NowPlayingArtworkIdentity(
                    song?.stableKey, song?.albumArtUri?.toString(),
                    palette.firstOrNull()?.toArgb(), barPalette.firstOrNull()?.toArgb(),
                )
            }
            // Mirror extensions deliberately extend beyond the artwork viewport. They must
            // never paint outside the moving page and cover the revealed destination below.
            .graphicsLayer { clip = true }
            .onSizeChanged { playerRootHeightPx = it.height }
            .onGloballyPositioned { playerCoordinates[0] = it },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .drawWithContent {
                    // Flatten static multi-layer artwork + mirrors + scrims into one GPU texture while settled.
                    val artworkSettledOffscreen = upperStage == PlayerUpperStage.ARTWORK &&
                        !upperStageTransition.isRunning &&
                        coverPresentation?.active?.value != true &&
                        homeBackgroundProgress.value <= 0.001f
                    val layer = commentsBodyBackdrop?.layer
                    if (layer != null && !layer.isReleased) {
                        val w = size.width
                        val h = size.height
                        val bounded = w.isFinite() && h.isFinite() && w > 0f && h > 0f &&
                            w <= 4096f && h <= 4096f &&
                            kotlin.math.ceil(w.toDouble()).toLong() * kotlin.math.ceil(h.toDouble()).toLong() * 4L <= 20L * 1024L * 1024L
                        val target = if (artworkSettledOffscreen && bounded) {
                            androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
                        } else {
                            androidx.compose.ui.graphics.layer.CompositingStrategy.Auto
                        }
                        if (layer.compositingStrategy != target) layer.compositingStrategy = target
                    }
                    drawContent()
                }
                .then(artworkCapture),
        ) {
            if (upperStageTransition.currentState.usesHomeBackground || upperStage.usesHomeBackground) {
                val customBackground = LocalCustomPageBackground.current
                Box(Modifier.matchParentSize().pageSceneBackground(customBackground)
                    .testTag("player_lyrics_home_background")) {
                    customBackground?.let { CustomPageBackgroundImage(it) }
                }
            }
            // Fade the complete artwork scene over the shared page background, keeping both
            // mirror seams in the same layer as the sharp cover throughout the handoff.
            ImmersiveArtworkBackground(
                uri = song?.albumArtUri,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    alpha = 1f - homeBackgroundProgress.value.coerceIn(0f, 1f)
                },
                fallbackSeed = song?.albumId ?: 0,
                artworkAreaEndFraction = artworkAreaEndFraction,
                transitionGeometryReady = upperStage != PlayerUpperStage.ARTWORK || artworkGeometryReady,
                backgroundOnly = upperStage != PlayerUpperStage.ARTWORK,
                // Lyrics and both in-player queue entries use the same scene fade.
                backgroundOnlyProgress = 0f,
            )
        }
        if (upperStage == PlayerUpperStage.ARTWORK) {
            // Zero-input anchor matching the sharp square album artwork area for onboarding spotlight.
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 18.dp, start = 24.dp, end = 24.dp)
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .onboardingAnchor("player_cover"),
            )
            // Preserve the original artwork tap target exactly; only the layer behind it changed.
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.72f)
                    .graphicsLayer {
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                        scaleX = 1f
                        scaleY = 1f
                        translationX = 0f
                        translationY = 0f
                        val bounds = coverPresentation?.artworkGestureBounds()
                        if (bounds != null && size.width > 0f && size.height > 0f) {
                            translationX = bounds.left
                            translationY = bounds.top
                            scaleX = bounds.width / size.width
                            scaleY = bounds.height / size.height
                        }
                    }
                    .onGloballyPositioned { gestureCoordinates[0] = it }
                    .then(Modifier.testTag("player_artwork_gesture"))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(
                                requireUnconsumed = false,
                                pass = PointerEventPass.Initial,
                            )
                            val trackedPointer = down.id
                            var completionSent = false
                            try {
                                // Freeze eligibility before grabbing the running session. A stable
                                // Full still reserves upward swipes; a moving Full can be caught
                                // in either vertical direction without restarting its gesture node.
                                val allowUpward = currentCanReverseDismissGesture()
                                currentDragStart()
                                fun rootPosition(position: androidx.compose.ui.geometry.Offset) =
                                    gestureCoordinates[0]?.localToRoot(position) ?: position
                                var previousRoot = rootPosition(down.position)
                                val velocityTracker = VelocityTracker().apply {
                                    addPosition(down.uptimeMillis, previousRoot)
                                }
                                var totalX = 0f
                                var totalY = 0f
                                var direction = ArtworkDismissDirection.PENDING
                                var cancelled = false
                                var pointerReleased = false
                                var dismissDetentFired = false
                                val dismissThresholdPx = ((playerRootHeightPx.takeIf { it > 0 } ?: 1800) * 0.72f *
                                    com.songguomusic.app.ui.glass.UiLayerSpec.PlayerPullDismissThresholdFraction)
                                    .coerceAtLeast(1f)

                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.count { it.pressed } > 1) {
                                        cancelled = true
                                    }
                                    val change = event.changes.firstOrNull { it.id == trackedPointer }
                                    if (change == null) {
                                        cancelled = true
                                        break
                                    }
                                    // Compose turns native ACTION_CANCEL into a consumed synthetic
                                    // release. Observe it before this detector consumes its own drag.
                                    if (!change.pressed && change.isConsumed) cancelled = true

                                    val root = rootPosition(change.position)
                                    val delta = root - previousRoot
                                    previousRoot = root
                                    totalX += delta.x
                                    totalY += delta.y
                                    velocityTracker.addPosition(change.uptimeMillis, root)

                                    if (!cancelled && direction == ArtworkDismissDirection.PENDING) {
                                        direction = classifyArtworkDismissDirection(
                                            totalX = totalX,
                                            totalY = totalY,
                                            touchSlop = viewConfiguration.touchSlop,
                                            allowUpward = allowUpward,
                                        )
                                    }

                                    // The transparent artwork layer is also the tap target for lyrics.
                                    // Consume every established drag so a rejected horizontal/upward
                                    // swipe cannot turn into a false click when the finger is released.
                                    if (!cancelled && shouldConsumeArtworkDrag(
                                            totalX = totalX,
                                            totalY = totalY,
                                            touchSlop = viewConfiguration.touchSlop,
                                        )
                                    ) {
                                        change.consume()
                                    }

                                    if (!cancelled && (direction == ArtworkDismissDirection.VERTICAL_DOWN ||
                                            direction == ArtworkDismissDirection.VERTICAL_UP)) {
                                        currentDrag(totalY)
                                        if (direction == ArtworkDismissDirection.VERTICAL_DOWN) {
                                            if (!dismissDetentFired && totalY >= dismissThresholdPx) {
                                                dismissDetentFired = true
                                                dismissHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            } else if (dismissDetentFired && totalY < dismissThresholdPx * 0.72f) {
                                                dismissDetentFired = false
                                            }
                                        }
                                    }
                                    pointerReleased = !change.pressed
                                } while (!pointerReleased && !cancelled)

                                if (!cancelled &&
                                    pointerReleased &&
                                    (direction == ArtworkDismissDirection.VERTICAL_DOWN ||
                                        direction == ArtworkDismissDirection.VERTICAL_UP)
                                ) {
                                    val velocity = velocityTracker.calculateVelocity()
                                    completionSent = true
                                    currentDragEnd(velocity.y, false)
                                } else {
                                    completionSent = true
                                    currentDragEnd(0f, true)
                                }
                            } finally {
                                // Density, mode or node disposal can cancel awaitPointerEvent
                                // directly. Release its session once even without a final event.
                                if (!completionSent) currentDragEnd(0f, true)
                            }
                        }
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { upperStage = PlayerUpperStage.LYRICS },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .testTag("player_controls")
                .graphicsLayer {
                    alpha = immersiveControlsProgress?.let { immersiveFullControlsAlpha(it()) }
                        ?: coverPresentation?.bodyAlpha() ?: 1f
                    translationY = coverPresentation?.controlsOffset()?.y ?: 0f
                },
        ) {
            upperStageTransition.AnimatedContent(
                transitionSpec = {
                    when {
                        !initialState.isQueue && targetState.isQueue -> {
                            val enter = fadeIn(
                                animationSpec = motion.fade(),
                            ) + if (motion.spatialMotionEnabled) {
                                slideInVertically(
                                    animationSpec = motion.surface(),
                                    initialOffsetY = { queueTransitionOffsetPx },
                                )
                            } else {
                                EnterTransition.None
                            }
                            val exit = fadeOut(
                                animationSpec = motion.fade(),
                            )
                            (enter togetherWith exit).using(null)
                        }

                        initialState.isQueue && !targetState.isQueue -> {
                            val enter = fadeIn(
                                animationSpec = motion.fade(),
                            )
                            val exit = fadeOut(
                                animationSpec = motion.fade(),
                            ) + if (motion.spatialMotionEnabled) {
                                slideOutVertically(
                                    animationSpec = motion.surface(),
                                    targetOffsetY = { queueTransitionOffsetPx },
                                )
                            } else {
                                ExitTransition.None
                            }
                            (enter togetherWith exit).using(null)
                        }

                        !initialState.isQueue && !targetState.isQueue && initialState != targetState -> (
                            fadeIn(motion.optical(LyricsArtworkBlendMillis)) togetherWith
                                fadeOut(motion.optical(LyricsArtworkBlendMillis))
                            ).using(null)

                        else -> (EnterTransition.None togetherWith ExitTransition.None).using(null)
                    }
                },
                contentAlignment = Alignment.TopCenter,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(
                        if (upperStageTransition.currentState.isQueue || upperStageTransition.targetState.isQueue) {
                            Modifier.clipReorderViewport(QueuePlayerDragHorizontalOutset)
                        } else Modifier.clipToBounds(),
                    ),
            ) { targetStage ->
                when {
                    targetStage.isQueue -> {
                        val queue by viewModel.queue.collectAsStateWithLifecycle()
                        val favoriteFrame = viewModel.favoriteFrame.collectAsStateWithLifecycle().value
                        val currentIndex by viewModel.currentQueuePosition.collectAsStateWithLifecycle()
                        NowPlayingQueueStage(
                            queue = queue,
                            currentIndex = currentIndex,
                            isPlaying = isPlaying,
                            playbackControlShowsPause = playbackControlShowsPause.value,
                            barColor = playerGlassColor,
                            favoriteKeys = favoriteFrame.known,
                            onPauseToggle = viewModel::togglePlayAt,
                            onToggleFavorite = { track -> favoriteFrame[track]?.let { viewModel.toggleQueueFavorite(track, it) } },
                            onRemove = { viewModel.removeAt(it) },
                            onMove = viewModel::moveAt,
                            onDismiss = {
                                upperStage = when (targetStage) {
                                    PlayerUpperStage.QUEUE_FROM_LYRICS -> PlayerUpperStage.LYRICS
                                    else -> PlayerUpperStage.ARTWORK
                                }
                            },
                            modifier = Modifier.fillMaxSize().testTag("player_queue_stage"),
                        )
                    }

                    targetStage == PlayerUpperStage.LYRICS -> {
                        val lyricsCrop = if (lyricsFooter == null) Modifier else Modifier
                            .onGloballyPositioned { lyricsFooter.lyricStageTopPx = nativeTopInPlayer(it) }
                            .drawWithContent {
                                val offset = lyricsFooterOffset().y
                                if (offset == 0f) {
                                    drawContent()
                                } else {
                                    // Keep title and artwork above the protected floor.
                                    val limit = lyricsFooter.footerTopPx + offset - lyricsFooter.lyricStageTopPx
                                    clipRect(bottom = limit.coerceIn(0f, size.height)) {
                                        this@drawWithContent.drawContent()
                                    }
                                }
                            }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .motionFrameRate { readLyricFrames || upperStageTransition.isRunning }
                                .then(lyricsCrop),
                        ) {
                            LyricsStage(
                                song = song,
                                document = lyrics,
                                currentIndex = currentLyricIndexState.value,
                                modifier = Modifier.fillMaxSize(),
                                loading = lyricsLoading,
                                settingsEnabled = showLyrics,
                                offsetMs = lyricOffsetMs,
                                fontSizeSp = lyricFontSizeSp,
                                showTranslation = showLyricsTranslation,
                                glassColor = playerGlassColor,
                                onSeek = viewModel::seekTo,
                                onOffsetChange = viewModel::setLyricsOffsetMs,
                                onFontSizeChange = viewModel::setLyricsFontSizeSp,
                                onShowTranslationChange = viewModel::setShowLyricsTranslation,
                                onOpenQueue = {
                                    upperStage = PlayerUpperStage.QUEUE_FROM_LYRICS
                                },
                                onRequestArtwork = {
                                    upperStage = PlayerUpperStage.ARTWORK
                                },
                                isPlaying = isPlaying,
                                lyricPositionMs = lyricPositionMs,
                                lyricPositionExactMs = lyricPositionExactMs,
                            )
                        }
                    }

                    else -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Spacer(Modifier.weight(1f))
                            val compactLyricText = when {
                                song == null -> ""
                                lyricsLoading -> lyricsLoadingLabel
                                else -> lyrics?.lines?.getOrNull(currentLyricIndexState.value)?.text?.takeIf(String::isNotBlank)
                                    ?: if (lyrics == null) noLyricsLabel else "…"
                            }
                            SongInformationRow(
                                song = song,
                                currentLyric = compactLyricText,
                                qualitySource = qualitySource,
                                selectedQuality = displayedQuality,
                                displayedQuality = displayedQuality,
                                qualityCap = song?.playbackQualityCap,
                                unavailableQualities = song?.unavailablePlaybackQualities.orEmpty(),
                                qualityAvailabilityKnown = song?.hasPlaybackQualityAvailability == true,
                                neteaseSvipActive = neteaseSvipActive,
                                qualitySwitching = qualitySwitching,
                                qualityMenuOpen = qualityMenuOpen,
                                qualityGlassColor = playerGlassColor,
                                onQualityMenuChange = {
                                    if (it) menuOpen = false
                                    qualityMenuOpen = it
                                },
                                onChangePlaybackQuality = viewModel::changePlaybackQuality,
                                onOpenComments = openCommentsFromButton,
                                commentsSourceKey = commentsButtonSourceKey,
                                onOpenQueue = {
                                    qualityMenuOpen = false
                                    upperStage = PlayerUpperStage.QUEUE_FROM_ARTWORK
                                },
                                modifier = Modifier.testTag("player_song_information").onGloballyPositioned { coordinates ->
                                    val root = playerCoordinates[0]
                                    if (root != null && root.isAttached && coordinates.isAttached) {
                                        // Navigation translates the entire page. Screen coordinates
                                        // would feed that translation back into the artwork layout,
                                        // moving the sharp cover away and exposing its blurred base.
                                        // Exclude the exact controls-only drawing translation from
                                        // layout measurement to keep the artwork anchor stationary.
                                        songInformationTopPx = root.localPositionOf(coordinates,
                                            androidx.compose.ui.geometry.Offset.Zero).y -
                                            (coverPresentation?.controlsOffset()?.y ?: 0f)
                                    }
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            CompositionLocalProvider(LocalGlassComponent provides GlassComponent.PLAYER_CONTROLS) {
            Column(Modifier.fillMaxWidth()) {
            val seekAndTransport: @Composable () -> Unit = {
                LiveNowPlayingSeekArea(
                    position = positionState,
                    durationMs = durationMs,
                    onSeek = viewModel::seekTo,
                )
                Spacer(Modifier.height(12.dp))
                CorePlaybackControls(
                    songAvailable = song != null,
                    isPlaying = playbackControlShowsPause.value,
                    favorite = favorite,
                    playMode = playMode,
                    onCyclePlayMode = viewModel::cyclePlayMode,
                    onPrevious = viewModel::previous,
                    onTogglePlay = viewModel::togglePlay,
                    onNext = viewModel::next,
                    onToggleFavorite = { displayedSong?.let { viewModel.togglePlayerFavorite(it, favorite) } },
                    observePrimaryGlyph = transportGlyphObserver,
                    favoriteSongKey = song?.platformRowKey(),
                )
            }
            if (lyricsFooter == null) {
                seekAndTransport()
            } else {
                Box(Modifier.fillMaxWidth().onGloballyPositioned {
                    // Measure this fixed wrapper so the geometry stays in the original local space.
                    val top = nativeTopInPlayer(it)
                    lyricsFooter.footerTopPx = top
                    lyricsFooter.footerBottomPx = top + it.size.height
                }) {
                    Column(Modifier.fillMaxWidth().graphicsLayer {
                        val offset = lyricsFooterOffset()
                        translationX = offset.x
                        translationY = offset.y
                    }) {
                        seekAndTransport()
                    }
                }
            }
            Spacer(Modifier.height(6.dp))

            playbackError?.let { error ->
                Text(
                    text = "播放出错：$error",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFFF7B7B),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                )
            }

            // The More host draws outside this capture. It can transmit the full player,
            // and its child cards can reuse that same scene as their parent fades.
            CompositionLocalProvider(LocalPopupCoverBackdrop provides (playerPopupBackdrop ?: commentsBodyBackdrop)) {
            BottomPlayerToolbar(
                queueTitle = song?.let { playerQueueTitle(queueSource, it, queuePlaylistKey) },
                timerActive = sleepTimerState.isActive,
                menuGlassColor = playerGlassColor,
                menuOpen = menuOpen,
                showLyrics = lyricsModeSelected,
                song = song,
                onOpenTimer = { showTimerSheet = true },
                onOpenImmersive = onOpenImmersive,
                immersiveButtonScale = immersiveButtonScale,
                onMenuChange = {
                    if (it) qualityMenuOpen = false
                    menuOpen = it
                },
                onAddToPlaylist = { addTarget = displayedSong },
                onToggleLyrics = {
                    upperStage = if (lyricsModeSelected) {
                        PlayerUpperStage.ARTWORK
                    } else {
                        PlayerUpperStage.LYRICS
                    }
                },
                onRemoveCurrent = viewModel::removeCurrentSong,
                onOpenComments = openCommentsFromMenu,
            )
            }
            }
            }
            Spacer(Modifier.height(40.dp))
        }
    }

    }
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
        )
    } else if (showCommentsSheet && commentsSong?.source == MusicSource.KUGOU) {
        KugouSongCommentsSheet(
            song = commentsSong,
            glassColor = playerGlassColor,
            isFavorite = favorite?.liked,
            onDismiss = { showCommentsSheet = false },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
            rasterizeRepliesBackdrop = true,
        )
    } else if (showCommentsSheet && commentsSong?.source == MusicSource.QISHUI) {
        QishuiSongCommentsSheet(
            song = commentsSong,
            glassColor = playerGlassColor,
            isFavorite = favorite?.liked,
            onDismiss = { showCommentsSheet = false },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
        )
    } else if (showCommentsSheet && commentsSong?.source == MusicSource.BODIAN) {
        BodianSongCommentsSheet(
            song = commentsSong,
            glassColor = playerGlassColor,
            isFavorite = favorite?.liked,
            onDismiss = { showCommentsSheet = false },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
        )
    } else if (showCommentsSheet && commentsSong?.source == MusicSource.NETEASE) {
        val commentsUiState = viewModel.commentsUiState.collectAsStateWithLifecycle()
        val neteaseLoggedIn = viewModel.neteaseLoggedIn.collectAsStateWithLifecycle()
        NowPlayingNeteaseCommentStateReader(
            commentsSong = commentsSong,
            viewModel = viewModel,
            commentState = commentsUiState,
            loginState = neteaseLoggedIn,
            isFavorite = favorite?.liked,
            glassColor = playerGlassColor,
            onDismiss = { showCommentsSheet = false },
            onToggleFavorite = { viewModel.togglePlayerFavorite(commentsSong, favorite) },
        )
    }

    addTarget?.let { target ->
        if (target.isLocal) {
            val playlists by viewModel.playlists.collectAsStateWithLifecycle()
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

@Composable
private fun NowPlayingNeteaseCommentStateReader(
    commentsSong: Song,
    viewModel: NowPlayingViewModel,
    commentState: State<NeteaseCommentsUiState>,
    loginState: State<Boolean>,
    isFavorite: Boolean?,
    glassColor: Color,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val commentsUiState by commentState
    val neteaseLoggedIn by loginState
    val stateMatchesSong = commentsUiState.songKey == commentsSong.stableKey
    NeteaseCommentsSheet(
        song = commentsSong,
        rasterizeRepliesBackdrop = true,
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
        isFavorite = isFavorite,
        glassColor = glassColor,
        onDismiss = onDismiss,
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
        onToggleFavorite = onToggleFavorite,
    )
}

@Composable
internal fun SongInformationRow(
    song: Song?,
    currentLyric: String,
    qualitySource: MusicSource?,
    selectedQuality: PlaybackQuality?,
    displayedQuality: PlaybackQuality?,
    qualityCap: PlaybackQuality?,
    unavailableQualities: Set<PlaybackQuality>,
    qualityAvailabilityKnown: Boolean,
    neteaseSvipActive: Boolean?,
    qualitySwitching: Boolean,
    qualityMenuOpen: Boolean,
    qualityGlassColor: Color,
    onQualityMenuChange: (Boolean) -> Unit,
    onChangePlaybackQuality: (MusicSource, PlaybackQuality) -> Unit,
    onOpenComments: () -> Unit,
    onOpenQueue: () -> Unit,
    modifier: Modifier = Modifier,
    showInlineActions: Boolean = true,
    compact: Boolean = false,
    titleActions: (@Composable () -> Unit)? = null,
    titleModifier: Modifier = Modifier,
    artistModifier: Modifier = Modifier,
    metadataMotionAllowed: Boolean = true,
    commentsSourceKey: String? = null,
) {
    val showVipBadge = song?.requiresVipBadge() == true
    val qualityMenuKey = LocalSurfaceOwner.current?.let { "playback-quality:$it:$compact" }
    val metadata = rememberPlaybackMetadata(PlaybackMetadataValue(
        song?.stableKey, song?.title ?: "未在播放", song?.displayArtist ?: "",
    ), metadataMotionAllowed)
    Box(
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (showInlineActions) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = currentLyric,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.56f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                )
                IconButton(onClick = onOpenQueue, modifier = Modifier.size(48.dp)) {
                    QueueListIcon(
                        contentDescription = stringResource(R.string.queue_title),
                        tint = SoftLiquidPearlWhite.copy(alpha = 0.88f),
                        modifier = Modifier
                            .size(PlayerControlGlyphSize)
                            .alignToPlayerEndEdge()
                            .onboardingAnchor("player_queue_btn"),
                    )
                }
            }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = if (titleActions == null) 8.dp else 0.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    PlaybackMetadataLabel(metadata, song?.title ?: "未在播放", { it.title },
                        Modifier.weight(1f)) { text, textModifier ->
                    Text(
                        text = text,
                        style = MaterialTheme.typography.headlineSmall,
                        fontSize = if (compact) 16.sp else 23.sp,
                        lineHeight = if (compact) 20.sp else MaterialTheme.typography.headlineSmall.lineHeight,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = textModifier.fillMaxWidth().then(titleModifier)
                            .songMetadataMarquee(enabled = metadataMotionAllowed),
                    )
                    }
                    titleActions?.invoke()
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlaybackMetadataLabel(metadata, song?.displayArtist ?: "", { it.artist },
                            Modifier.weight(1f, fill = false).catalogArtistLink(song)) { text, textModifier ->
                        Text(
                            text = text,
                            style = MaterialTheme.typography.titleMedium,
                            fontSize = if (compact) 12.sp else 16.sp,
                            lineHeight = if (compact) 16.sp else MaterialTheme.typography.titleMedium.lineHeight,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = textModifier.then(artistModifier)
                                .songMetadataMarquee(enabled = metadataMotionAllowed),
                        )
                        }
                        if (song != null) {
                            Spacer(Modifier.width(4.dp))
                            PlaybackMusicSourceMark(
                                song = song,
                                modifier = Modifier.size(if (compact) 12.dp else 14.dp)
                                    .testTag(if (compact) "immersive_player_source_mark" else "player_source_mark"),
                            )
                        }
                        if (
                            qualitySource != null &&
                            selectedQuality != null &&
                            displayedQuality != null
                        ) {
                            Spacer(Modifier.width(if (showVipBadge) 5.dp else 2.dp))
                            Box {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (showVipBadge) {
                                        SongVipBadge(song = song)
                                        Spacer(Modifier.width(2.dp))
                                    }
                                    PlaybackQualityChip(
                                        source = qualitySource,
                                        quality = displayedQuality,
                                        switching = qualitySwitching,
                                        onClick = { onQualityMenuChange(true) },
                                        modifier = Modifier.testTag(if (compact) "immersive_playback_quality_chip" else "playback_quality_chip"),
                                        returnTargetKey = qualityMenuKey,
                                        lightweightSurface = compact,
                                    )
                                }
                                PlaybackQualityMenu(
                                    expanded = qualityMenuOpen,
                                    source = qualitySource,
                                    selectedQuality = selectedQuality,
                                    qualityCap = qualityCap,
                                    unavailableQualities = unavailableQualities,
                                    qualityAvailabilityKnown = qualityAvailabilityKnown,
                                    availableQualities = song?.availablePlaybackQualities.orEmpty() +
                                        listOfNotNull(song?.resolvedPlaybackQuality),
                                    neteaseSvipActive = neteaseSvipActive,
                                    switching = qualitySwitching,
                                    glassColor = qualityGlassColor,
                                    harmonizeWithArtwork = compact,
                                    returnTargetKey = qualityMenuKey,
                                    onDismissRequest = { onQualityMenuChange(false) },
                                    onQualitySelected = { quality ->
                                        onQualityMenuChange(false)
                                        onChangePlaybackQuality(qualitySource, quality)
                                    },
                                )
                            }
                        } else if (showVipBadge) {
                            Spacer(Modifier.width(5.dp))
                            SongVipBadge(song = song)
                        }
                    }
                }
                if (showInlineActions && song?.supportsSongComments() == true) {
                    val commentVisual = rememberSurfaceVisual(commentGlyph = true, recordOnDemand = true)
                    IconButton(onClick = onOpenComments, modifier = Modifier.size(48.dp).armSurfaceVisualOnTouch(commentVisual), trackSource = false) {
                        Box(Modifier.size(PlayerControlGlyphSize).alignToPlayerEndEdge()) {
                            val glyphModifier = Modifier.surfaceControlSource(
                                commentVisual,
                                listOf(commentsSourceKey ?: "comments:${song.stableKey}"),
                                PlayerControlGlyphSize / 2,
                                embeddedIcon = true,
                            ).graphicsLayer {
                                val body = commentVisual.commentGlassProgress?.invoke() ?: 0f
                                alpha = 1f - referenceCardSmoothPhase(body, .025f, .14f)
                                val scale = playerCommentGlyphScale(body)
                                scaleX = scale
                                scaleY = scale
                            }
                            CommentListIcon(
                                contentDescription = "评论区",
                                tint = SoftLiquidPearlWhite.copy(alpha = 0.82f),
                                modifier = Modifier.fillMaxSize().then(glyphModifier),
                            )
                        }
                    }
                } else if (showInlineActions) {
                    Spacer(Modifier.size(48.dp))
                }
            }
        }

    }
}

/** The bubble catches the last of the glass, then follows the closing spring past rest. */
internal fun playerCommentGlyphScale(bodyProgress: Float): Float {
    val gathering = referenceCardSmoothPhase(bodyProgress, 0f, .045f) *
        (1f - referenceCardSmoothPhase(bodyProgress, .045f, .14f))
    val compression = referenceCardSmoothPhase(-bodyProgress, 0f, .019f)
    return 1f + .12f * gathering - .14f * compression
}

@Composable
internal fun CorePlaybackControls(
    songAvailable: Boolean,
    isPlaying: Boolean,
    favorite: QueueSongFavorite?,
    playMode: PlayMode,
    onCyclePlayMode: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    observePrimaryGlyph: ((LayoutCoordinates) -> Unit)? = null,
    favoriteSongKey: String? = null,
) {
    val controlInk = demoGlassForegroundColor(SoftLiquidPearlWhite)
    Row(
        modifier = modifier.fillMaxWidth().then(if (compact) Modifier.height(40.dp) else Modifier),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerEdgeActionSlot(if (compact) 40.dp else PlayerEdgeActionSlotSize) {
            IconButton(onClick = onCyclePlayMode, elasticTap = true, modifier = Modifier.fillMaxSize()) {
                PlaybackModeIcon(
                    mode = playMode,
                    contentDescription = stringResource(R.string.play_mode),
                    tint = if (playMode == PlayMode.LIST_LOOP) {
                        controlInk.copy(alpha = 0.72f)
                    } else {
                        SoftLiquidActiveTint
                    },
                    modifier = Modifier
                        .size(if (compact) 22.dp else PlayerControlGlyphSize)
                        .then(if (compact) Modifier.offset(x = (-9).dp) else Modifier.alignToPlayerStartEdge()),
                )
            }
        }
        IconButton(
            onClick = onPrevious,
            elasticTap = true,
            enabled = songAvailable,
            modifier = Modifier.size(if (compact) 40.dp else PlayerTransportActionSlotSize),
        ) {
            SoftLiquidIcon(
                glyph = SoftLiquidGlyph.PREVIOUS,
                contentDescription = "上一首",
                tint = controlInk.copy(alpha = if (songAvailable) 1f else 0.25f),
                modifier = Modifier.size(if (compact) 22.dp else PlayerControlGlyphSize),
            )
        }
        IconButton(
            onClick = onTogglePlay,
            elasticTap = true,
            enabled = songAvailable,
            modifier = Modifier.size(if (compact) 40.dp else PlayerTransportActionSlotSize),
        ) {
            SoftLiquidIcon(
                glyph = if (isPlaying) SoftLiquidGlyph.PAUSE else SoftLiquidGlyph.PLAY,
                contentDescription = if (isPlaying) "暂停" else "播放",
                tint = controlInk.copy(alpha = if (songAvailable) 1f else 0.25f),
                modifier = Modifier.size(if (compact) 22.dp else PlayerControlGlyphSize)
                    .then(if (observePrimaryGlyph == null) Modifier else Modifier.onGloballyPositioned(observePrimaryGlyph)),
            )
        }
        IconButton(
            onClick = onNext,
            elasticTap = true,
            enabled = songAvailable,
            modifier = Modifier.size(if (compact) 40.dp else PlayerTransportActionSlotSize),
        ) {
            SoftLiquidIcon(
                glyph = SoftLiquidGlyph.NEXT,
                contentDescription = "下一首",
                tint = controlInk.copy(alpha = if (songAvailable) 1f else 0.25f),
                modifier = Modifier.size(if (compact) 22.dp else PlayerControlGlyphSize),
            )
        }
        PlayerEdgeActionSlot(if (compact) 40.dp else PlayerEdgeActionSlotSize) {
            key(favorite?.owner, favorite?.credentialGeneration) {
                SoftLiquidFavoriteButton(
                    songKey = favoriteSongKey,
                    isFavorite = favorite?.liked,
                    enabled = songAvailable && favorite != null,
                    idleTint = controlInk.copy(alpha = if (songAvailable) .74f else .25f),
                    onToggleFavorite = onToggleFavorite,
                    modifier = Modifier.fillMaxSize(),
                    iconModifier = Modifier
                        .size(if (compact) 22.dp else PlayerControlGlyphSize)
                        .then(if (compact) Modifier.offset(x = 2.dp) else Modifier.alignToPlayerEndEdge()),
                )
            }
        }
    }
}

@Composable
private fun PlayerEdgeActionSlot(
    size: Dp = PlayerEdgeActionSlotSize,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun BottomPlayerToolbar(
    queueTitle: String?,
    timerActive: Boolean,
    menuGlassColor: Color,
    menuOpen: Boolean,
    showLyrics: Boolean,
    song: Song?,
    onOpenTimer: () -> Unit,
    onOpenImmersive: () -> Unit,
    immersiveButtonScale: () -> Float,
    onMenuChange: (Boolean) -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleLyrics: () -> Unit,
    onRemoveCurrent: () -> Unit,
    onOpenComments: (() -> Unit)? = null,
) {
    val materialMode = LocalLiquidGlassMaterialMode.current
    val toolbarInk = demoGlassForegroundColor(SoftLiquidPearlWhite)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .testTag("player_bottom_toolbar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerEdgeActionSlot {
            IconButton(
                onClick = onOpenImmersive,
                modifier = Modifier.fillMaxSize().onboardingAnchor("player_immersive").surfaceReturnTarget("immersive:player"),
            ) {
                SoftLiquidIcon(
                    glyph = SoftLiquidGlyph.IMMERSIVE,
                    contentDescription = "进入沉浸",
                    tint = toolbarInk.copy(alpha = 0.88f),
                    modifier = Modifier
                        .size(PlayerControlGlyphSize)
                        .alignToPlayerStartEdge()
                        .graphicsLayer {
                            val scale = immersiveButtonScale()
                            scaleX = scale
                            scaleY = scale
                        },
                )
            }
        }

        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (song != null) {
                Text(
                    text = stringResource(R.string.playing_from),
                    style = MaterialTheme.typography.labelSmall,
                    color = toolbarInk.copy(alpha = 0.50f),
                )
                PlaybackMusicSourceMark(song, Modifier.size(15.dp).testTag("player_toolbar_source_icon"))
                if (queueTitle != null) {
                    Text(
                        text = queueTitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = toolbarInk.copy(alpha = 0.76f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).songMetadataMarquee().testTag("player_toolbar_queue_title"),
                    )
                }
            }
        }

        PlayerMoreAction(menuGlassColor, menuOpen, showLyrics, song,
            onMenuChange, onAddToPlaylist, onToggleLyrics, onRemoveCurrent,
            onOpenSleepTimer = onOpenTimer, timerActive = timerActive,
            onOpenComments = onOpenComments,
            retainMoreOnReturn = true,
            playerMenuMaterial = materialMode ?: PlayerMenuMaterialMode.OFF)
    }
}

@Composable
internal fun PlayerMoreAction(
    menuGlassColor: Color, menuOpen: Boolean, showLyrics: Boolean, song: Song?,
    onMenuChange: (Boolean) -> Unit, onAddToPlaylist: () -> Unit,
    onToggleLyrics: () -> Unit, onRemoveCurrent: () -> Unit,
    startAligned: Boolean = false,
    openPlayerAction: Boolean = false,
    compact: Boolean = false,
    menuBottomLimitPx: Int? = null,
    onOpenSleepTimer: (() -> Unit)? = null,
    timerActive: Boolean = false,
    onOpenComments: (() -> Unit)? = null,
    playerMenuMaterial: PlayerMenuMaterialMode? = null,
    anchoredButtonMorph: Boolean = false,
    retainMoreOnReturn: Boolean = false,
    onOpenEmilySettings: (() -> Unit)? = null,
) {
        val actionInk = demoGlassForegroundColor(Color.White)
        val owner = LocalSurfaceOwner.current
        val moreReturnKey = remember(owner, compact, startAligned, openPlayerAction) {
            owner?.let { "player-more:$it:$compact:$startAligned:$openPlayerAction" }
        }
        val moreVisual = if (moreReturnKey != null) rememberSurfaceVisual(recordOnDemand = true) else null
        SideEffect {
            moreVisual?.foreground = moreVisual
            if (menuOpen) moreVisual?.captureArmed = true
        }
        val glyphSize = if (compact) 22.dp else PlayerControlGlyphSize
        val slotSize = if (compact) 36.dp else PlayerEdgeActionSlotSize
        val timerKey = "sleep-timer"
        val commentsKey = "comments:${song?.stableKey.orEmpty()}"
        val playlistKey = "collect:${song?.stableKey.orEmpty()}"
        val emilyKey = com.songguomusic.app.ui.components.EmilySettingsReturnKey
        val childReturnKeys = remember(commentsKey, playlistKey) {
            setOf(timerKey, commentsKey, playlistKey, emilyKey)
        }
        PlayerEdgeActionSlot(slotSize) {
            IconButton(
                onClick = { onMenuChange(true) },
                trackSource = moreVisual == null,
                modifier = Modifier.fillMaxSize()
                    .then(if (moreVisual != null) Modifier.armSurfaceVisualOnTouch(moreVisual) else Modifier)
                    .then(if (compact && moreVisual != null && moreReturnKey != null)
                        Modifier.surfaceControlSource(moreVisual, listOf(moreReturnKey), 24.dp, embeddedIcon = true) else Modifier),
            ) {
                val modifier = Modifier.size(glyphSize)
                    .then(if (compact) Modifier else if (startAligned) Modifier.alignToPlayerStartEdge() else Modifier.alignToPlayerEndEdge())
                val tint = actionInk.copy(alpha = 0.76f)
                if (moreVisual != null && moreReturnKey != null) {
                    Box(modifier) {
                        val glyphSource = if (compact) Modifier else Modifier.surfaceControlSource(
                            moreVisual, listOf(moreReturnKey), glyphSize / 2, embeddedIcon = true)
                        SongRowMoreGlyph(moreVisual, "更多", Modifier.fillMaxSize().then(glyphSource),
                            tint = tint, horizontal = true)
                    }
                } else Icon(Icons.Rounded.MoreHoriz, contentDescription = "更多", tint = tint, modifier = modifier)
            }
            LiquidGlassDropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { onMenuChange(false) },
                glassColor = menuGlassColor,
                bottomLimitPx = if (anchoredButtonMorph) null else menuBottomLimitPx,
                playerMenuMaterial = playerMenuMaterial,
                playbackBarMaterial = true,
                returnTargetKey = moreReturnKey,
                anchorToReturnTarget = anchoredButtonMorph,
                ownerInline = true,
                songRowFluidMorph = true,
                stableEmbeddedGlyphReturn = true,
                embeddedGlyphMorphScale = if (compact) glyphSize / slotSize else 1f,
                referenceChildCards = true,
                retainMenuOnChildReturn = retainMoreOnReturn,
                retainChildReturnKeys = childReturnKeys,
            ) {
                val retainMenu = com.songguomusic.app.ui.components.LocalGlassMenuRetainsChildren.current
                val retainedChildren = com.songguomusic.app.ui.components.LocalGlassMenuRetainedChildKeys.current
                fun openChild(key: String, action: () -> Unit) {
                    if (!retainMenu && key !in retainedChildren) onMenuChange(false)
                    action()
                }
                onOpenEmilySettings?.let { openSettings ->
                    DropdownMenuItem(text = { Text("封面与歌词调参") },
                        opensChildSurface = true,
                        childSurfaceKey = emilyKey,
                        leadingIcon = { Icon(Icons.Filled.Tune, contentDescription = null) },
                        onClick = { openChild(emilyKey, openSettings) })
                }
                onOpenSleepTimer?.let { openTimer ->
                    DropdownMenuItem(text = { Text(if (timerActive) "定时关闭 · 已开启" else "定时关闭") },
                        opensChildSurface = true,
                        childSurfaceKey = timerKey,
                        leadingIcon = { Icon(Icons.Filled.Timer, contentDescription = null) },
                        onClick = { openChild(timerKey, openTimer) })
                }
                onOpenComments?.takeIf { song?.supportsSongComments() == true }?.let { openComments ->
                    DropdownMenuItem(text = { Text("评论区") },
                        opensChildSurface = true,
                        childSurfaceKey = commentsKey,
                        leadingIcon = { Icon(Icons.Filled.ChatBubbleOutline, contentDescription = null) },
                        onClick = { openChild(commentsKey, openComments) })
                }
                if (song != null) {
                    CatalogSongMenuItems(song = song, onDismiss = { onMenuChange(false) },
                        includeComments = onOpenComments == null && song.supportsSongComments())
                    val downloadRequest = LocalSongDownloadRequest.current
                    if (song.source.supportsSongDownload() && downloadRequest != null) {
                        DropdownMenuItem(
                            text = { Text("下载歌曲") },
                            leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                            modifier = Modifier.testTag("player_more_download"),
                            onClick = {
                                onMenuChange(false)
                                downloadRequest(listOf(song))
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.add_to_playlist)) },
                        opensChildSurface = true,
                        childSurfaceKey = playlistKey,
                        leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null) },
                        onClick = { openChild(playlistKey, onAddToPlaylist) },
                    )
                    OfficialTrackMenuItems(song, onDismiss = { onMenuChange(false) })
                }
                if (openPlayerAction) {
                    DropdownMenuItem(
                        text = { Text("打开完整播放器") },
                        leadingIcon = { Icon(Icons.Filled.Lyrics, contentDescription = null) },
                        onClick = {
                            onMenuChange(false)
                            onToggleLyrics()
                        },
                    )
                }
                if (song != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.remove_from_playlist)) },
                        leadingIcon = { Icon(Icons.Filled.Close, contentDescription = null) },
                        onClick = {
                            onMenuChange(false)
                            onRemoveCurrent()
                        },
                    )
                }
            }
        }
}

@Composable
private fun LiveNowPlayingSeekArea(position: State<Long>, durationMs: Long, onSeek: (Long) -> Unit) {
    SeekArea(positionProvider = { position.value }, durationMs = durationMs, onSeek = onSeek)
}

@Composable
internal fun SeekArea(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    compact: Boolean = false,
) {
    val latestPosition by rememberUpdatedState(positionMs)
    SeekArea(positionProvider = { latestPosition }, durationMs = durationMs, onSeek = onSeek, compact = compact)
}

@Composable
private fun SeekArea(
    positionProvider: () -> Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    compact: Boolean = false,
) {
    val timeInk = demoGlassForegroundColor(Color.White)
    var isDragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val durationKnown = durationMs > 0L
    val maxValue = durationMs.coerceAtLeast(1L).toFloat()
    val latestPositionProvider by rememberUpdatedState(positionProvider)
    val shownProvider = remember(durationKnown, maxValue) {
        {
            if (isDragging && durationKnown) dragValue.coerceIn(0f, maxValue)
            else if (durationKnown) latestPositionProvider().toFloat().coerceIn(0f, maxValue)
            else latestPositionProvider().coerceAtLeast(0L).toFloat()
        }
    }
    val progressValueProvider = remember(durationKnown, shownProvider) {
        { if (durationKnown) shownProvider() else 0f }
    }
    val timeColor = timeInk.copy(alpha = if (isDragging) 0.84f else 0.64f)
    val timeStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")

    if (compact) {
        Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
            SeekElapsedLabel(shownProvider, timeColor, fontSize = 10.sp)
            AppleMusicProgressBar(progressValueProvider, maxValue, isDragging,
                onDragStart = { if (durationKnown) isDragging = true }, onValueChange = { if (durationKnown) dragValue = it },
                onCommit = { if (durationKnown) onSeek(dragValue.toLong()); isDragging = false },
                onCancel = { isDragging = false },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            SeekRemainingLabel(shownProvider, durationMs, durationKnown, timeColor, fontSize = 10.sp)
        }
        return
    }

    Column {
        AppleMusicProgressBar(
            valueProvider = progressValueProvider,
            max = maxValue,
            isDragging = isDragging,
            onDragStart = { if (durationKnown) isDragging = true },
            onValueChange = { if (durationKnown) dragValue = it },
            onCommit = {
                if (durationKnown) onSeek(dragValue.toLong())
                isDragging = false
            },
            onCancel = { isDragging = false },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth()) {
            SeekElapsedLabel(shownProvider, timeColor, style = timeStyle)
            Spacer(Modifier.weight(1f))
            SeekRemainingLabel(shownProvider, durationMs, durationKnown, timeColor, style = timeStyle)
        }
    }
}

@Composable
private fun SeekElapsedLabel(
    shownProvider: () -> Float,
    color: Color,
    style: androidx.compose.ui.text.TextStyle = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
    fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
) {
    val shownSec by remember(shownProvider) { derivedStateOf { (shownProvider().toLong().coerceAtLeast(0L)) / 1000L } }
    Text(
        text = formatTime(shownSec * 1000L),
        style = style,
        color = color,
        fontSize = fontSize,
        maxLines = 1,
    )
}

@Composable
private fun SeekRemainingLabel(
    shownProvider: () -> Float,
    durationMs: Long,
    durationKnown: Boolean,
    color: Color,
    style: androidx.compose.ui.text.TextStyle = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
    fontSize: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
) {
    val remSec by remember(shownProvider, durationMs, durationKnown) {
        derivedStateOf {
            if (!durationKnown) 0L else ((durationMs - shownProvider().toLong()).coerceAtLeast(0L)) / 1000L
        }
    }
    Text(
        text = "-${formatTime(remSec * 1000L)}",
        style = style,
        color = color,
        fontSize = fontSize,
        maxLines = 1,
    )
}

/** Contact lifts the handle; the existing drag detector owns progress and commits. */
@Composable
private fun AppleMusicProgressBar(
    valueProvider: () -> Float,
    max: Float,
    isDragging: Boolean,
    onDragStart: () -> Unit,
    onValueChange: (Float) -> Unit,
    onCommit: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progressHue = LocalPlaybackLight.current
    val progressInk = demoGlassForegroundColor(Color.White)
    val materialMode = LocalLiquidGlassMaterialMode.current
    val haptic = LocalHapticFeedback.current
    val safeMax = max.coerceAtLeast(1f)
    val latestValueProvider by rememberUpdatedState(valueProvider)
    val motion = LocalSongMotion.current
    var isTouched by remember { mutableStateOf(false) }
    val lifted = isTouched || isDragging
    val sliderParameters = LocalGlassConfiguration.current?.effective(GlassComponent.SLIDER)
    val stableLensParameters = remember(sliderParameters) {
        sliderParameters?.copy(
            // Clear optical lens: crisp refraction & rim specular rather than heavy frost.
            blurDp = sliderParameters.blurDp.coerceAtMost(2.5f),
            extraBlurMix = 0f,
            refractionDp = (sliderParameters.refractionDp * 1.15f).coerceAtLeast(36f),
            highlightIntensity = (sliderParameters.highlightIntensity * 1.15f).coerceAtMost(1.4f),
            cornerRadiusDp = 12f,
        )
    }
    var slotWidth by remember { mutableIntStateOf(0) }
    var slideSpeed by remember { mutableFloatStateOf(0f) }
    var boundaryPush by remember { mutableFloatStateOf(0f) }
    val sliderDensity = LocalDensity.current
    val grab = remember { SeekHandleGrabContact() }
    val handle = animateFloatAsState(
        targetValue = if (lifted) 1f else 0f,
        animationSpec = if (!motion.animationsEnabled) motion.direct() else spring(
            dampingRatio = if (lifted) 0.62f else 0.72f,
            stiffness = if (lifted) 440f else 360f,
            visibilityThreshold = 0.001f,
        ),
        label = "seekHandleLift",
    )
    val smoothSpeed = animateFloatAsState(
        targetValue = if (isDragging) slideSpeed else 0f,
        animationSpec = if (!motion.animationsEnabled) motion.direct() else spring(
            dampingRatio = 0.78f,
            stiffness = 340f,
        ),
        label = "seekHandleVelocity",
    )
    val smoothBoundary = animateFloatAsState(
        targetValue = if (isDragging) boundaryPush else 0f,
        animationSpec = if (!motion.animationsEnabled) motion.direct() else spring(
            dampingRatio = 0.65f,
            stiffness = 420f,
        ),
        label = "seekHandleBoundary",
    )
    val baseLensWidthDp = 40.dp
    val baseLensHeightDp = 24.dp
    val baseLensWidthPx = with(sliderDensity) { baseLensWidthDp.toPx() }
    val startDrag by rememberUpdatedState(onDragStart)
    val changeValue by rememberUpdatedState(onValueChange)
    val commit by rememberUpdatedState(onCommit)
    val cancel by rememberUpdatedState(onCancel)

    Box(
        modifier = modifier
            .height(28.dp)
            .onSizeChanged { slotWidth = it.width }
            .semantics {
                contentDescription = "播放进度"
                progressBarRangeInfo = androidx.compose.ui.semantics.ProgressBarRangeInfo(latestValueProvider().coerceIn(0f, safeMax), 0f..safeMax)
                setProgress { next -> startDrag(); changeValue(next.coerceIn(0f, safeMax)); commit(); true }
            }
            .pointerInput(safeMax) {
                // Feedback begins immediately at contact without blocking parent vertical swipe-to-dismiss.
                try {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                        isTouched = true
                        grab.begin(down.id.value, down.position, size.width, size.height)
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                            val primary = event.changes.firstOrNull { it.id == down.id }
                            val ended = primary == null || !primary.pressed ||
                                event.changes.count { it.pressed } > 1
                            val claimedMovement = primary != null && primary.isConsumed &&
                                primary.position != primary.previousPosition
                            if (ended || claimedMovement) break
                        } while (true)
                        isTouched = false
                        grab.clearContact()
                    }
                } finally { isTouched = false; grab.clearContact() }
            }
            .pointerInput(safeMax) {
                detectTapGestures(
                    onTap = { offset ->
                        if (size.width <= 0) return@detectTapGestures
                        val target = (offset.x / size.width * safeMax).coerceIn(0f, safeMax)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        startDrag()
                        changeValue(target)
                        commit()
                    },
                )
            }
            .pointerInput(safeMax) {
                var grabbedPointer = Long.MIN_VALUE
                var pointerToLogicalX = 0f
                var lastLogicalX = 0f
                var previousDragTime = 0L
                var wasAtEdge = false
                var dragActive = false
                fun valueAt(x: Float): Float {
                    val rawX = x - pointerToLogicalX
                    val clamped = rawX.coerceIn(0f, size.width.toFloat())
                    val over = rawX - clamped
                    val edgeRatio = (abs(over) / (48f * sliderDensity.density)).coerceIn(0f, 1f)
                    boundaryPush = if (over != 0f) edgeRatio * kotlin.math.sign(over) else 0f
                    val atEdge = rawX <= 0f || rawX >= size.width.toFloat()
                    if (atEdge && !wasAtEdge) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    wasAtEdge = atEdge
                    val next = (clamped / size.width * safeMax).coerceIn(0f, safeMax)
                    lastLogicalX = next / safeMax * size.width
                    return next
                }
                try {
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragActive = true
                            slideSpeed = 0f
                            boundaryPush = 0f
                            wasAtEdge = false
                            previousDragTime = 0L
                            grabbedPointer = grab.pointerId
                            pointerToLogicalX = if (grab.hasContact) grab.pointerToLogicalX else 0f
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            startDrag()
                            changeValue(valueAt(offset.x))
                        },
                        onDragEnd = {
                            dragActive = false
                            slideSpeed = 0f; boundaryPush = 0f; wasAtEdge = false
                            grabbedPointer = Long.MIN_VALUE; pointerToLogicalX = 0f; lastLogicalX = 0f
                            commit()
                        },
                        onDragCancel = {
                            dragActive = false
                            slideSpeed = 0f; boundaryPush = 0f; wasAtEdge = false
                            grabbedPointer = Long.MIN_VALUE; pointerToLogicalX = 0f; lastLogicalX = 0f
                            cancel()
                        },
                    ) { change, _ ->
                        if (previousDragTime > 0L) {
                            val elapsed = (change.uptimeMillis - previousDragTime).coerceAtLeast(1L)
                            val measured = (change.position.x - change.previousPosition.x) / sliderDensity.density * 1000f / elapsed
                            slideSpeed += (measured - slideSpeed) * .36f
                        }
                        previousDragTime = change.uptimeMillis
                        change.consume()
                        if (grabbedPointer == Long.MIN_VALUE) {
                            grabbedPointer = change.id.value
                        } else if (change.id.value != grabbedPointer) {
                            pointerToLogicalX = change.previousPosition.x - lastLogicalX
                            grabbedPointer = change.id.value
                        }
                        changeValue(valueAt(change.position.x))
                    }
                } finally {
                    if (dragActive) {
                        dragActive = false
                        slideSpeed = 0f; boundaryPush = 0f; wasAtEdge = false
                        cancel()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val progressBrushCache = remember { PlaybackProgressBrushCache() }
        val fallbackLensCache = remember { SeekHandleLensBrushCache() }
        Canvas(Modifier.fillMaxWidth().height(28.dp)) {
            val fraction = (latestValueProvider() / safeMax).coerceIn(0f, 1f)
            val lift = handle.value.coerceIn(0f, 1.15f)
            val trackHeight = (5f + 3.5f * lift.coerceIn(0f, 1f)).dp.toPx()
            drawPlaybackProgress(fraction, progressHue, trackHeight, foregroundInk = progressInk, cache = progressBrushCache)
            if (stableLensParameters == null) drawSeekHandleLens(fraction, lift.coerceIn(0f, 1f), materialMode, grab, fallbackLensCache)
            else {
                grab.width = size.width; grab.height = size.height
                grab.logicalX = size.width * fraction
                grab.geometryReady = size.width > 0f && size.height > 0f
                grab.halfWidth = (baseLensWidthPx / 2f).coerceAtMost(size.width / 2f)
                grab.paintedCenterX = grab.logicalX.coerceIn(grab.halfWidth, (size.width - grab.halfWidth).coerceAtLeast(grab.halfWidth))
            }
        }
        val showDroplet by remember { derivedStateOf { handle.value > 0.002f } }
        if (stableLensParameters != null && slotWidth > 0 && showDroplet) {
            if (true) {
                CompositionLocalProvider(LocalGlassComponent provides GlassComponent.SLIDER) {
                    val dropletOverlayModifier = remember(progressHue, progressInk) {
                        Modifier.drawWithCache {
                            val radius = size.height * 0.5f
                            val strokePx = 0.9.dp.toPx()
                            val trackColors = listOf(
                                progressHue.copy(alpha = 0.42f),
                                progressInk.copy(alpha = 0.72f),
                            )
                            val specularBrush = Brush.verticalGradient(
                                0.0f to Color.White.copy(alpha = 0.48f),
                                0.26f to Color.White.copy(alpha = 0.14f),
                                0.55f to Color.Transparent,
                                0.84f to progressHue.copy(alpha = 0.10f),
                                1.0f to Color.White.copy(alpha = 0.24f),
                            )
                            val rimStrokeBrush = Brush.verticalGradient(
                                0.0f to Color.White.copy(alpha = 0.78f),
                                0.45f to Color.White.copy(alpha = 0.16f),
                                1.0f to Color.White.copy(alpha = 0.52f),
                            )
                            var cachedSplitBucket = -1
                            var cachedTrackBrush: Brush? = null
                            onDrawWithContent {
                                drawContent()
                                val clampedLift = handle.value.coerceIn(0f, 1f)
                                if (clampedLift <= 0.01f) return@onDrawWithContent
                                // Magnified refracted track inside the liquid droplet lens.
                                val lensTrackH = 10.5.dp.toPx() * (0.82f + 0.18f * clampedLift)
                                val trackTop = (size.height - lensTrackH) * 0.5f
                                val innerSplitX = (grab.logicalX - (grab.paintedCenterX - size.width * 0.5f))
                                    .coerceIn(0f, size.width)
                                clipRect(0f, 0f, size.width, size.height) {
                                    if (innerSplitX > 0.5f) {
                                        val splitBucket = kotlin.math.round(innerSplitX).toInt()
                                        val trackBrush = cachedTrackBrush?.takeIf { cachedSplitBucket == splitBucket }
                                            ?: Brush.horizontalGradient(trackColors, startX = 0f, endX = innerSplitX).also {
                                                cachedSplitBucket = splitBucket
                                                cachedTrackBrush = it
                                            }
                                        drawRoundRect(
                                            brush = trackBrush,
                                            topLeft = Offset(-radius * 0.4f, trackTop),
                                            size = Size(innerSplitX + radius * 0.4f, lensTrackH),
                                            cornerRadius = CornerRadius(lensTrackH * 0.5f, lensTrackH * 0.5f),
                                            alpha = clampedLift,
                                        )
                                    }
                                    if (innerSplitX < size.width - 0.5f) {
                                        drawRoundRect(
                                            color = progressInk.copy(alpha = 0.16f * clampedLift),
                                            topLeft = Offset(innerSplitX, trackTop),
                                            size = Size(size.width - innerSplitX + radius * 0.4f, lensTrackH),
                                            cornerRadius = CornerRadius(lensTrackH * 0.5f, lensTrackH * 0.5f),
                                        )
                                    }
                                }
                                // Top specular crescent + bottom caustic tint for clear droplet optics.
                                drawRoundRect(
                                    brush = specularBrush,
                                    cornerRadius = CornerRadius(radius, radius),
                                    alpha = clampedLift,
                                )
                                drawRoundRect(
                                    brush = rimStrokeBrush,
                                    topLeft = Offset(strokePx * 0.5f, strokePx * 0.5f),
                                    size = Size(size.width - strokePx, size.height - strokePx),
                                    cornerRadius = CornerRadius(radius - strokePx * 0.5f, radius - strokePx * 0.5f),
                                    style = Stroke(strokePx),
                                    alpha = clampedLift,
                                )
                            }
                        }
                    }
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .width(baseLensWidthDp)
                            .height(baseLensHeightDp)
                            .graphicsLayer {
                                val lift = handle.value.coerceAtLeast(0f)
                                val clampedLift = lift.coerceIn(0f, 1f)
                                val velStretch = if (motion.spatialMotionEnabled) {
                                    (abs(smoothSpeed.value) * 0.00028f).coerceAtMost(0.24f) * clampedLift
                                } else 0f
                                val edgeSquish = if (motion.spatialMotionEnabled) {
                                    abs(smoothBoundary.value) * 0.13f * clampedLift
                                } else 0f
                                val sx = (0.38f + 0.62f * lift) * (1f + velStretch - edgeSquish)
                                val sy = (0.34f + 0.66f * lift) / kotlin.math.sqrt(1f + velStretch) * (1f + edgeSquish * 0.65f)
                                val effectiveHalf = (baseLensWidthPx * sx * 0.5f).coerceAtMost(slotWidth * 0.5f)
                                val fraction = (latestValueProvider() / safeMax).coerceIn(0f, 1f)
                                val centerX = (slotWidth * fraction).coerceIn(
                                    effectiveHalf,
                                    (slotWidth - effectiveHalf).coerceAtLeast(effectiveHalf),
                                )
                                translationX = centerX - baseLensWidthPx * 0.5f + smoothBoundary.value * 2.5.dp.toPx() * clampedLift
                                scaleX = sx
                                scaleY = sy
                                alpha = (clampedLift * 1.25f).coerceIn(0f, 1f)
                            }
                            .drawWithContent {
                                if (handle.value > 0.001f) drawContent()
                            }
                            .demoLiquidGlass(CircleShape, stableLensParameters)
                            .then(dropletOverlayModifier),
                    )
                }
            }
        }
    }
}

/** Main-thread primitive receipt of the last Canvas geometry; no observable frame state. */
private class SeekHandleGrabContact {
    var width = 0f
    var height = 0f
    var logicalX = 0f
    var paintedCenterX = 0f
    var halfWidth = 0f
    var geometryReady = false
    var pointerId = Long.MIN_VALUE
    var pointerToLogicalX = 0f
    var hasContact = false
    fun begin(id: Long, point: Offset, currentWidth: Int, currentHeight: Int) {
        clearContact()
        if (!geometryReady || width != currentWidth.toFloat() || height != currentHeight.toFloat() ||
            !point.x.isFinite() || !point.y.isFinite() || point.y !in 0f..height ||
            abs(point.x - paintedCenterX) > halfWidth) return
        pointerId = id
        // Hit classification uses painted geometry; mapping preserves logicalValueAtDown
        // plus pointer delta, including the lens's endpoint paint clamp.
        pointerToLogicalX = point.x - logicalX
        hasContact = true
    }
    fun clearContact() { pointerId = Long.MIN_VALUE; pointerToLogicalX = 0f; hasContact = false }
}

private class SeekHandleLensBrushCache {
    private var heightBucket = -1
    private var reflectionBucket = -1
    lateinit var film: Brush
    lateinit var reflection: Brush
    lateinit var rim: Brush

    fun ensure(lensHeight: Float, reflectionFraction: Float) {
        val hBucket = kotlin.math.round(lensHeight * 2f).toInt()
        val rBucket = kotlin.math.round(reflectionFraction * 1000f).toInt()
        if (heightBucket == hBucket && reflectionBucket == rBucket) return
        heightBucket = hBucket
        reflectionBucket = rBucket
        film = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = .07f),
                Color.White.copy(alpha = .018f),
                Color.Black.copy(alpha = .018f),
            ),
            startY = 0f,
            endY = lensHeight,
        )
        reflection = Brush.verticalGradient(
            0f to Color.White.copy(alpha = .14f),
            reflectionFraction * .22f to Color.White.copy(alpha = .035f),
            reflectionFraction to Color.Transparent,
            (1f - reflectionFraction) to Color.Transparent,
            (1f - reflectionFraction * .22f) to Color.White.copy(alpha = .024f),
            1f to Color.White.copy(alpha = .105f),
            startY = 0f,
            endY = lensHeight,
        )
        rim = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = .52f),
                Color.White.copy(alpha = .08f),
                Color.Black.copy(alpha = .12f),
                Color.White.copy(alpha = .42f),
            ),
            startY = 0f,
            endY = lensHeight,
        )
    }
}

/** Local transparent thumb; the original track stays visible without another backdrop pass. */
private fun DrawScope.drawSeekHandleLens(
    fraction: Float,
    lift: Float,
    materialMode: PlayerMenuMaterialMode?,
    grab: SeekHandleGrabContact,
    brushCache: SeekHandleLensBrushCache,
) {
    grab.width = size.width
    grab.height = size.height
    grab.logicalX = size.width * fraction
    grab.geometryReady = size.width > 0f && size.height > 0f
    if (lift <= .001f) {
        // At neutral there is no painted thumb. Protect a DOWN near the fill endpoint
        // using the full lens's 15dp half-width; this does not draw an invisible entity.
        grab.paintedCenterX = grab.logicalX
        grab.halfWidth = 15.dp.toPx().coerceAtMost(size.width / 2f)
        return
    }

    // Keep the existing OFF (and unread/null mode) circle exactly, including its endpoint.
    if (materialMode == null || materialMode == PlayerMenuMaterialMode.OFF) {
        grab.paintedCenterX = grab.logicalX
        grab.halfWidth = 5.5.dp.toPx() * lift
        drawCircle(
            color = Color.White.copy(alpha = lift),
            radius = 5.5.dp.toPx() * lift,
            center = Offset(size.width * fraction, size.height / 2f),
        )
        return
    }

    if (size.width <= 0f || size.height <= 0f) return
    val lensWidth = (30.dp.toPx() * lift).coerceAtMost(size.width)
    val lensHeight = (18.dp.toPx() * lift).coerceAtMost(size.height)
    val halfWidth = lensWidth / 2f
    val halfHeight = lensHeight / 2f
    // Only painted geometry is clamped. The caller's fraction, pointer and seek value stay direct.
    val centerX = (size.width * fraction).coerceIn(halfWidth, size.width - halfWidth)
    grab.paintedCenterX = centerX
    grab.halfWidth = halfWidth
    val topLeft = Offset(centerX - halfWidth, size.height / 2f - halfHeight)
    val lensSize = Size(lensWidth, lensHeight)
    val reflectionDepth = minOf(4.5.dp.toPx(), lensHeight * .22f)
    val reflectionFraction = (reflectionDepth / lensHeight).coerceIn(.001f, .25f)
    brushCache.ensure(lensHeight, reflectionFraction)
    val rimWidth = (.8.dp.toPx() * lift).coerceAtMost(minOf(lensWidth, lensHeight) * .25f)
    val inset = rimWidth / 2f
    val innerRadius = (halfHeight - inset).coerceAtLeast(0f)

    translate(topLeft.x, topLeft.y) {
        // Both BASIC and LIGHT_REFRACTION share this local transparent film. The original track
        // remains below it and is never redrawn, sampled, displaced or replaced by an opaque fill.
        drawRoundRect(
            brush = brushCache.film,
            topLeft = Offset.Zero,
            size = lensSize,
            cornerRadius = CornerRadius(halfHeight, halfHeight),
            alpha = lift,
        )

        // Keep the paired reflections close to this small thumb's top/bottom shoulders.
        // This is local decoration: the existing track and grab geometry stay direct.
        drawRoundRect(
            brush = brushCache.reflection,
            topLeft = Offset.Zero,
            size = lensSize,
            cornerRadius = CornerRadius(halfHeight, halfHeight),
            alpha = lift,
        )

        // One thin rim, kept inside the lens so the 24dp vertical slot and narrow widths are safe.
        drawRoundRect(
            brush = brushCache.rim,
            topLeft = Offset(inset, inset),
            size = Size(lensWidth - rimWidth, lensHeight - rimWidth),
            cornerRadius = CornerRadius(innerRadius, innerRadius),
            style = Stroke(rimWidth),
            alpha = lift,
        )
    }
}
