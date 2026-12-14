package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.progressivePageItem
import com.songguomusic.app.ui.motion.ListeningCardSourceKey
import com.songguomusic.app.ui.motion.dailyCardSourceKey
import com.songguomusic.app.ui.motion.playlistCardSourceKey
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.releaseCoveredRootScroll

import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.components.PageHeaderMetrics
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import com.songguomusic.app.ui.motion.rootPagerAwareClickable as clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import androidx.compose.material3.Icon
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.songguomusic.app.data.prefs.RecommendationProvider
import com.songguomusic.app.data.prefs.HomeModule
import com.songguomusic.app.data.prefs.RecentSession
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.plugins.PluginHomeCard
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.R
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.CardColumnDropPreview
import com.songguomusic.app.ui.components.ReorderableCardColumn
import com.songguomusic.app.ui.screens.search.SearchViewModel
import com.songguomusic.app.ui.screens.mine.MineViewModel
import com.songguomusic.app.util.ArtworkRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToInt
import coil3.request.crossfade

@Composable
fun HomeScreen(
    onOpenPlayer: () -> Unit,
    onOpenDaily: (MusicSource, NeteaseRecommendationCollection) -> Unit,
    onOpenListeningHistory: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    backgroundArtworkUri: android.net.Uri? = null,
    contentBottomPadding: Dp = 176.dp,
    viewModel: HomeViewModel = hiltViewModel(),
    searchViewModel: SearchViewModel = hiltViewModel(),
    onContentReady: (Boolean) -> Unit = {},
    onSearchVisibilityChanged: (Boolean) -> Unit = {},
    isPageActive: Boolean = true,
    isBackdropExposed: Boolean = isPageActive,
    onOpenImmersive: () -> Unit = {},
    onOpenMusicLibrary: () -> Unit = {},
    accountViewModel: MineViewModel = hiltViewModel(),
    onAccountVisibilityChanged: (Boolean) -> Unit = {},
    onScrollAtTopChanged: (Boolean) -> Unit = {},
    onOpenPluginPlaylist: (PlatformPlaylist) -> Unit = {},
    onTrayVisibilityChanged: (Boolean) -> Unit = {},
    browseBottomPadding: (() -> Dp)? = null,
) {
    val pluginSurfaceOwner = remember(viewModel) { Any() }
    LifecycleResumeEffect(viewModel, isPageActive, isBackdropExposed) {
        // A visible sampled underlay is still a real display consumer even after
        // input ownership moves to an overlay. Each Root projection owns its lease.
        viewModel.setPluginHomeSurfaceActive(pluginSurfaceOwner, isPageActive || isBackdropExposed)
        onPauseOrDispose {
            viewModel.setPluginHomeSurfaceActive(pluginSurfaceOwner, false)
        }
    }
    val readiness by viewModel.contentReadiness.collectAsStateWithLifecycle()
    val browsingSource by viewModel.browsingSource.collectAsStateWithLifecycle()
    val neteaseHomeActive = isPageActive && browsingSource?.let { it.key == null || it.key == "builtin:NETEASE" } == true
    LifecycleResumeEffect(viewModel, neteaseHomeActive) {
        if (neteaseHomeActive) viewModel.recheckNeteaseRecommendations()
        onPauseOrDispose { }
    }
    val allRecentPlayback by viewModel.recentPlayback.collectAsStateWithLifecycle()
    val recentPlayback = remember(allRecentPlayback, browsingSource) {
        val source = browsingSource
        when {
            source == null -> emptyList()
            source.key == null -> allRecentPlayback
            else -> allRecentPlayback.filter { it.sourceKey == source.key }
        }
    }
    val neteaseLoggedIn by viewModel.neteaseLoggedIn.collectAsStateWithLifecycle()
    val neteaseDailyCount by viewModel.neteaseDailyCount.collectAsStateWithLifecycle()
    val neteaseDailySongs by viewModel.neteaseDailySongs.collectAsStateWithLifecycle()
    val neteaseRadarCount by viewModel.neteaseRadarCount.collectAsStateWithLifecycle()
    val neteaseRadarSongs by viewModel.neteaseRadarSongs.collectAsStateWithLifecycle()
    val neteaseRadarMosaic by viewModel.neteaseRadarMosaicSnapshot.collectAsStateWithLifecycle()
    val qqLoggedIn by viewModel.qqLoggedIn.collectAsStateWithLifecycle()
    val qqDailyCount by viewModel.qqDailyCount.collectAsStateWithLifecycle()
    val qqDailySongs by viewModel.qqDailySongs.collectAsStateWithLifecycle()
    val kugouLoggedIn by viewModel.kugouLoggedIn.collectAsStateWithLifecycle()
    val kugouDailyCount by viewModel.kugouDailyCount.collectAsStateWithLifecycle()
    val kugouDailySongs by viewModel.kugouDailySongs.collectAsStateWithLifecycle()
    val qishuiLoggedIn by viewModel.qishuiLoggedIn.collectAsStateWithLifecycle()
    val qishuiDailyCount by viewModel.qishuiDailyCount.collectAsStateWithLifecycle()
    val qishuiDailySongs by viewModel.qishuiDailySongs.collectAsStateWithLifecycle()
    val bodianLoggedIn by viewModel.bodianLoggedIn.collectAsStateWithLifecycle()
    val bodianDailyCount by viewModel.bodianDailyCount.collectAsStateWithLifecycle()
    val bodianDailySongs by viewModel.bodianDailySongs.collectAsStateWithLifecycle()
    val homeModuleOrder by viewModel.homeModuleOrder.collectAsStateWithLifecycle()
    val selectedSourceKey = browsingSource?.key
    val pluginSelection by viewModel.pluginSelection.collectAsStateWithLifecycle()
    val pluginHomeState by viewModel.pluginHomeState.collectAsStateWithLifecycle()
    val pluginRecommendationPlaying by viewModel.pluginRecommendationPlaying.collectAsStateWithLifecycle()
    val pluginSelected = selectedSourceKey?.startsWith("plugin:") == true
    val resolvedPluginSelection = pluginSelection?.takeIf { it.key == selectedSourceKey }
    val selectedPlugin = resolvedPluginSelection?.source
    val selectedBuiltin = selectedSourceKey?.takeIf { it.startsWith("builtin:") }?.removePrefix("builtin:")
    val mosaicSnapshots by viewModel.recommendationMosaicSnapshots.collectAsStateWithLifecycle()
    val pluginReady = !pluginSelected || resolvedPluginSelection != null &&
        (selectedPlugin == null || pluginHomeState.matches(selectedPlugin) &&
            (!pluginHomeState.loading || pluginHomeState.cards.isNotEmpty() || pluginHomeState.error != null))
    val dataReady = readiness.canPresentHomeSource(browsingSource, pluginReady)
    val allRecommendationCards = remember(
        neteaseLoggedIn, neteaseDailyCount, neteaseDailySongs, neteaseRadarCount, neteaseRadarSongs, neteaseRadarMosaic,
        qqLoggedIn, qqDailyCount, kugouLoggedIn, kugouDailyCount, kugouDailySongs,
        qishuiLoggedIn, qishuiDailyCount, qishuiDailySongs,
        bodianLoggedIn, bodianDailyCount, bodianDailySongs, mosaicSnapshots,
    ) {
        mapOf(
            RecommendationProvider.NETEASE to RecommendationVisual(RecommendationProvider.NETEASE,
                Color(0xFFE60026), Color(0xFFB3001B), "网易云音乐",
                if (neteaseLoggedIn) dailyStatus(neteaseDailyCount) else "登录后显示",
                if (neteaseLoggedIn) mosaicSnapshots[MusicSource.NETEASE]?.songs ?: neteaseDailySongs else emptyList(),
                mosaicSnapshots[MusicSource.NETEASE]?.identity.takeIf { neteaseLoggedIn }),
            RecommendationProvider.NETEASE_RADAR to RecommendationVisual(RecommendationProvider.NETEASE_RADAR,
                Color(0xFFE60026), Color(0xFFB3001B), "网易云音乐",
                if (neteaseLoggedIn) dailyStatus(neteaseRadarCount) else "登录后显示",
                if (neteaseLoggedIn) neteaseRadarMosaic?.songs ?: neteaseRadarSongs else emptyList(),
                neteaseRadarMosaic?.identity.takeIf { neteaseLoggedIn }, title = "私人雷达"),
            RecommendationProvider.QQ to RecommendationVisual(RecommendationProvider.QQ,
                Color(0xFF31C27C), Color(0xFF1E8A55), "QQ音乐",
                if (qqLoggedIn) dailyStatus(mosaicSnapshots[MusicSource.QQ]?.songs?.size ?: qqDailyCount?.takeIf { it < 0 }) else "登录后显示",
                if (qqLoggedIn) mosaicSnapshots[MusicSource.QQ]?.songs.orEmpty() else emptyList(),
                mosaicSnapshots[MusicSource.QQ]?.identity.takeIf { qqLoggedIn }),
            RecommendationProvider.KUGOU to RecommendationVisual(RecommendationProvider.KUGOU,
                Color(0xFF2CA6F8), Color(0xFF1671B8), "酷狗音乐",
                if (kugouLoggedIn) dailyStatus(kugouDailyCount) else "登录后显示",
                if (kugouLoggedIn) mosaicSnapshots[MusicSource.KUGOU]?.songs ?: kugouDailySongs else emptyList(),
                mosaicSnapshots[MusicSource.KUGOU]?.identity.takeIf { kugouLoggedIn }),
            RecommendationProvider.QISHUI to RecommendationVisual(RecommendationProvider.QISHUI,
                Color(0xFF00D68F), Color(0xFF009B6B), "汽水音乐",
                if (qishuiLoggedIn) dailyStatus(qishuiDailyCount) else "登录后显示",
                if (qishuiLoggedIn) mosaicSnapshots[MusicSource.QISHUI]?.songs ?: qishuiDailySongs else emptyList(),
                mosaicSnapshots[MusicSource.QISHUI]?.identity.takeIf { qishuiLoggedIn }),
            RecommendationProvider.BODIAN to RecommendationVisual(RecommendationProvider.BODIAN,
                Color(0xFF34E6C5), Color(0xFF1A7FD4), "波点音乐",
                if (bodianLoggedIn) dailyStatus(bodianDailyCount) else "登录后显示",
                if (bodianLoggedIn) mosaicSnapshots[MusicSource.BODIAN]?.songs ?: bodianDailySongs else emptyList(),
                mosaicSnapshots[MusicSource.BODIAN]?.identity.takeIf { bodianLoggedIn }),
        )
    }
    val recommendations = remember(
        allRecommendationCards, selectedBuiltin, pluginSelected, neteaseLoggedIn, qqLoggedIn, kugouLoggedIn, qishuiLoggedIn, bodianLoggedIn,
    ) {
        if (pluginSelected) emptyMap() else allRecommendationCards.filterValues { card ->
            val loggedIn = when (card.musicSource) {
                MusicSource.NETEASE -> neteaseLoggedIn
                MusicSource.QQ -> qqLoggedIn
                MusicSource.KUGOU -> kugouLoggedIn
                MusicSource.QISHUI -> qishuiLoggedIn
                MusicSource.BODIAN -> bodianLoggedIn
                else -> false
            }
            loggedIn && (selectedBuiltin == null || selectedBuiltin == card.musicSource.name)
        }
    }
    val requestedContent = HomeSourcePresentation(browsingSource, recommendations, recentPlayback,
        selectedPlugin, pluginHomeState, resolvedPluginSelection != null)
    var lastReadyContent by remember(viewModel) { mutableStateOf<HomeSourcePresentation?>(null) }
    val retainedContent = lastReadyContent?.takeIf { it.source != browsingSource && !dataReady }
    val displayedContent = retainedContent ?: requestedContent
    SideEffect {
        // The last complete source remains drawable while independent reads for a new key arrive.
        if (dataReady) lastReadyContent = requestedContent
    }
    val settledArtwork = remember { mutableStateMapOf<android.net.Uri, Boolean>() }
    val initialArtwork = remember(
        neteaseLoggedIn, neteaseDailySongs, neteaseRadarSongs, qqLoggedIn, qqDailySongs,
        kugouLoggedIn, kugouDailySongs, qishuiLoggedIn, qishuiDailySongs,
        bodianLoggedIn, bodianDailySongs,
        recentPlayback, pluginSelected, selectedBuiltin, homeModuleOrder,
    ) {
        val visibleModules = homeModuleOrder.orEmpty()
        buildSet {
            if (!pluginSelected) {
                if (HomeModule.NETEASE_DAILY in visibleModules && neteaseLoggedIn &&
                    (selectedBuiltin == null || selectedBuiltin == MusicSource.NETEASE.name))
                    neteaseDailySongs.mapNotNullTo(this) { it.albumArtUri }
                if (HomeModule.NETEASE_RADAR in visibleModules && neteaseLoggedIn &&
                    (selectedBuiltin == null || selectedBuiltin == MusicSource.NETEASE.name))
                    neteaseRadarSongs.mapNotNullTo(this) { it.albumArtUri }
                if (HomeModule.QQ_DAILY in visibleModules && qqLoggedIn &&
                    (selectedBuiltin == null || selectedBuiltin == MusicSource.QQ.name))
                    qqDailySongs.mapNotNullTo(this) { it.albumArtUri }
                if (HomeModule.KUGOU_DAILY in visibleModules && kugouLoggedIn &&
                    (selectedBuiltin == null || selectedBuiltin == MusicSource.KUGOU.name))
                    kugouDailySongs.mapNotNullTo(this) { it.albumArtUri }
                if (HomeModule.QISHUI_DAILY in visibleModules && qishuiLoggedIn &&
                    (selectedBuiltin == null || selectedBuiltin == MusicSource.QISHUI.name))
                    qishuiDailySongs.mapNotNullTo(this) { it.albumArtUri }
                if (HomeModule.BODIAN_DAILY in visibleModules && bodianLoggedIn &&
                    (selectedBuiltin == null || selectedBuiltin == MusicSource.BODIAN.name))
                    bodianDailySongs.mapNotNullTo(this) { it.albumArtUri }
            }
            // The tray has no Home artwork callback. Wait for the lead and first preview only when shown.
            if (HomeModule.RECENT_PLAYBACK in visibleModules) {
                recentPlayback.take(2).mapNotNullTo(this, HomeRecentPlayback::artworkUri)
            }
        }
    }
    val contentReady = dataReady && homeModuleOrder != null && initialArtwork.all { settledArtwork[it] == true }
    LaunchedEffect(contentReady) { onContentReady(contentReady) }
    val onArtworkSettled: (android.net.Uri?) -> Unit = { uri ->
        if (uri != null && uri in initialArtwork) {
            // Reversing a switch can reuse an already mounted painter without another callback.
            if (settledArtwork.size >= 128) settledArtwork.keys.retainAll(initialArtwork)
            settledArtwork[uri] = true
        }
    }
    var today by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(isPageActive) {
        val current = LocalDate.now()
        if (today != current) today = current
    }
    val homeLifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(homeLifecycleOwner) {
        homeLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val zone = java.time.ZoneId.systemDefault()
                val current = LocalDate.now(zone)
                if (today != current) today = current
                val nowMs = System.currentTimeMillis()
                val nextMidnightMs = current.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                delay((nextMidnightMs - nowMs).coerceAtLeast(1_000L))
                today = LocalDate.now(zone)
            }
        }
    }
    val homeScrollState = rememberScrollState()
    val atTopChanged by rememberUpdatedState(onScrollAtTopChanged)
    LaunchedEffect(homeScrollState) {
        snapshotFlow { homeScrollState.value == 0 }.collect { atTopChanged(it) }
    }
    LaunchedEffect(homeScrollState, isPageActive) {
        releaseCoveredRootScroll(homeScrollState, isPageActive)
    }
    val topbarNavigationCollapsed by remember(homeScrollState) {
        derivedStateOf { homeScrollState.value > 0 }
    }
    val animatedPlaybackColorState = animateColorAsState(
        targetValue = playbackGlassColor,
        animationSpec = if (isPageActive || isBackdropExposed) LocalSongMotion.current.color() else snap<Color>(),
        label = "homePlaybackGlassColor",
    )
    val listeningCardPalette = remember(playbackGlassColor) {
        deriveAmbientCollectionPalette(playbackGlassColor)
    }

    // Only the underlying Home is recorded for search: chrome and overlays stay siblings.
    val searchLayer = rememberGraphicsLayer()
    val searchBackdrop = remember(searchLayer) { CoverBackdrop(searchLayer) }
    var searchVisible by remember { mutableStateOf(false) }
    var listeningDateText by rememberSaveable { mutableStateOf<String?>(null) }
    val listeningDate = remember(today) {
        derivedStateOf {
            val selected = listeningDateText?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: today
            selected.coerceIn(earliestBrowsableJournalMonth(today).atDay(1), today)
        }
    }
    var wallRevealDate by remember { mutableStateOf<LocalDate?>(null) }
    val curveMonth = remember { mutableStateOf<YearMonth?>(null) }
    val listeningWallViewModel: HomeListeningWallViewModel = hiltViewModel()
    val readsCurve = homeModuleOrder?.contains(HomeModule.LISTENING_CURVE) == true
    val listeningDays by rememberHomeListeningDays(
        listeningWallViewModel, today, listeningDate, curveMonth, readCurve = readsCurve,
        active = isPageActive && !searchVisible && (readsCurve || homeModuleOrder?.contains(HomeModule.WEEKLY_LISTENING) == true),
    )
    val dailyHeartHistory by viewModel.dailyHeartHistory.collectAsStateWithLifecycle()
    var editingCards by remember { mutableStateOf(false) }
    var trayOpen by remember { mutableStateOf(false) }
    var returningCard by remember(displayedContent.source) { mutableStateOf<HomeModuleReturn?>(null) }
    var trayDrag by remember(displayedContent.source) { mutableStateOf<HomeTrayDragPreview?>(null) }
    var committingDrop by remember(displayedContent.source) { mutableStateOf<CardColumnDropPreview<String>?>(null) }
    val trayVisibilityChanged by rememberUpdatedState(onTrayVisibilityChanged)
    DisposableEffect(trayOpen, isPageActive) {
        val exposed = trayOpen && isPageActive
        if (exposed) trayVisibilityChanged(true)
        onDispose { if (exposed) trayVisibilityChanged(false) }
    }
    var trayTargeted by remember { mutableStateOf(false) }
    var trayCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val editMotion = LocalSongMotion.current
    val editProgressState = animateFloatAsState(if (editingCards && isPageActive) 1f else 0f,
        editMotion.spatialSpring(dampingRatio = .63f, stiffness = 350f, visibilityThreshold = .001f),
        label = "homeSearchToEditControls")
    val searchChromeInteractive by remember(editingCards, isPageActive, isBackdropExposed) {
        derivedStateOf { !editingCards && (isPageActive || isBackdropExposed) && editProgressState.value <= .18f }
    }
    val traySurfaceInset = with(LocalDensity.current) { PageHeaderMetrics.ButtonSurfaceInset.toPx() }
    val homeCardSidePadding = with(LocalDensity.current) { PageCardMetrics.HorizontalPadding.toPx() }
    val trayOverlapWidthLimit = with(LocalDensity.current) { 32.dp.toPx() }
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val browseContentPadding = remember(browseBottomPadding) {
        browseBottomPadding?.let { bottom ->
            object : PaddingValues by PaddingValues(top = 68.dp) {
                override fun calculateBottomPadding(): Dp = bottom()
            }
        }
    }
    val visibleTopInset = WindowInsets.statusBars.getTop(density) + with(density) { 68.dp.toPx() }
    val visibleBottomInset = with(density) { contentBottomPadding.toPx() }
    val homeInWindowRef = remember { arrayOf(Rect.Zero) }
    val availableModules = displayedContent.availableModules()
    val hiddenModules = homeModuleOrder?.let { order ->
        displayedContent.source.configurableHomeModules().filterNot(order::contains)
    }.orEmpty()
    val visibleModules = homeModuleOrder.orEmpty().filter { it in availableModules }
    val moduleHeights = remember(displayedContent.source) { mutableStateMapOf<HomeModule, Int>() }
    var unscrolledModuleTop by remember(displayedContent.source) { mutableFloatStateOf(Float.NaN) }
    val moduleSpacing = with(density) { recommendationCardSpacing.roundToPx() }
    val liveTrayDrop by remember(displayedContent.source, visibleModules, availableModules, moduleSpacing, isPageActive) {
        derivedStateOf(structuralEqualityPolicy()) {
            val drag = trayDrag?.takeIf { it.canDrop && it.module in availableModules }
            if (!trayOpen || !editingCards || !isPageActive || drag == null) return@derivedStateOf null
            val heights = visibleModules.map { moduleHeights[it] ?: 0 }
            val index = homeTrayInsertionIndex(drag.pointerInWindow.y,
                unscrolledModuleTop - homeScrollState.value, heights, moduleSpacing) ?: return@derivedStateOf null
            val height = drag.cardBounds.height.roundToInt().takeIf { it > 0 } ?: return@derivedStateOf null
            CardColumnDropPreview(drag.module.id, index, height)
        }
    }
    fun finishEditing() {
        editingCards = false
        trayOpen = false
        trayTargeted = false
        returningCard = null
        trayDrag = null
        committingDrop = null
    }
    fun isOverTray(card: Rect): Boolean {
        val target = trayCoordinates?.takeIf { it.isAttached }?.boundsInWindow() ?: return false
        val cardBody = Rect(card.left + homeCardSidePadding, card.top, card.right - homeCardSidePadding, card.bottom)
        return homeCardOverlapsTray(cardBody, target.inflate(-traySurfaceInset), trayOverlapWidthLimit)
    }
    fun updateTrayTarget(card: Rect?) {
        val inside = card != null && isOverTray(card)
        if (inside && !trayTargeted) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        trayTargeted = inside
    }
    fun openModuleTray() {
        if (isPageActive && homeModuleOrder != null) {
            editingCards = true
            trayOpen = true
        }
    }
    fun restoreModule(module: HomeModule, origin: Rect?, dropY: Float?): Boolean {
        if (!isPageActive || !editingCards || !trayOpen || module !in hiddenModules ||
            displayedContent.source != viewModel.browsingSource.value ||
            returningCard != null || committingDrop != null) return false
        val preview = liveTrayDrop?.takeIf { dropY != null && it.key == module.id }
        val index = preview?.index ?: dropY?.let {
            homeTrayInsertionIndex(it, unscrolledModuleTop - homeScrollState.value,
                visibleModules.map { candidate -> moduleHeights[candidate] ?: 0 }, moduleSpacing)
        }
        val before = index?.let(visibleModules::getOrNull)
        committingDrop = preview
        if (editMotion.spatialMotionEnabled && origin != null && module in availableModules) {
            returningCard = HomeModuleReturn(module, origin, fromDrag = dropY != null)
        }
        val placementMessage = if (module in availableModules) null else when (module) {
            HomeModule.PLUGIN_RECOMMENDATIONS -> "已加入主页，切换到有推荐内容的插件音源后显示"
            HomeModule.RECENT_PLAYBACK -> "已加入主页，有当前音源的播放记录后显示"
            else -> module.recommendationProvider?.let { provider ->
                "已加入主页，使用已登录的${allRecommendationCards.getValue(provider).name}时显示"
            }
        }
        viewModel.addHomeModule(module, before, placementMessage)
        return true
    }
    LaunchedEffect(returningCard) {
        val card = returningCard ?: return@LaunchedEffect
        // Saved order arrives asynchronously. Hold the released card until its real slot is placed.
        val destination = withTimeoutOrNull(1_200L) { snapshotFlow { card.destination }.filterNotNull().first() }
        if (destination != null) coroutineScope {
            val revealDelta = if (card.fromDrag) 0f else homeModuleRevealDelta(destination,
                homeInWindowRef[0].top + visibleTopInset, homeInWindowRef[0].bottom - visibleBottomInset)
            if (revealDelta != 0f) launch {
                val scrollTarget = (homeScrollState.value + revealDelta.roundToInt()).coerceIn(0, homeScrollState.maxValue)
                homeScrollState.animateScrollTo(scrollTarget, editMotion.spatialSpring(dampingRatio = .90f, stiffness = 390f))
            }
            card.progress.animateTo(1f, editMotion.spatialSpring(
                dampingRatio = .67f, stiffness = 395f, visibilityThreshold = .001f,
            ))
        }
        if (returningCard === card) returningCard = null
    }
    LaunchedEffect(committingDrop) {
        val preview = committingDrop ?: return@LaunchedEffect
        // Keep the gap until the saved item replaces it, including with spatial motion disabled.
        withTimeoutOrNull(2_400L) {
            snapshotFlow { homeModuleOrder.orEmpty().any { it.id == preview.key } && returningCard == null }
                .first { it }
        }
        if (committingDrop === preview) committingDrop = null
    }
    BackHandler(enabled = isPageActive && editingCards) {
        if (trayOpen) trayOpen = false else finishEditing()
    }
    LaunchedEffect(isPageActive, searchVisible) {
        if (!isPageActive || searchVisible) finishEditing()
    }
    val homeLifecycle = LocalLifecycleOwner.current.lifecycle
    val homeLifecycleState by homeLifecycle.currentStateAsState()
    val acceptsHomePlayback = isPageActive && !editingCards && !searchVisible && homeLifecycleState == Lifecycle.State.RESUMED
    var playbackRequest by remember(acceptsHomePlayback, browsingSource) { mutableStateOf<HomePlaybackRequest?>(null) }
    val openRecentPlayer by rememberUpdatedState(onOpenPlayer)
    LaunchedEffect(playbackRequest, acceptsHomePlayback, browsingSource) {
        val request = playbackRequest ?: return@LaunchedEffect
        if (!acceptsHomePlayback) return@LaunchedEffect
        fun isCurrent() = playbackRequest === request && homeLifecycle.currentState == Lifecycle.State.RESUMED &&
            !editingCards && !searchVisible
        try {
            when (request) {
                is HomePlaybackRequest.Recent -> {
                    if (!viewModel.playSession(request.session, ::isCurrent) || !isCurrent()) return@LaunchedEffect
                    openRecentPlayer()
                }
                is HomePlaybackRequest.PluginRecommendation -> viewModel.playPluginRecommendation(request.card, ::isCurrent)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (isCurrent()) {
                val reason = if (request is HomePlaybackRequest.Recent) "最近播放暂时无法恢复" else "此推荐暂时无法播放"
                AppNoticeCenter.post(error.message ?: reason, failure = true)
            }
        } finally {
            if (playbackRequest === request) playbackRequest = null
        }
    }
    val radarArtworkPreparation = rememberHomeRadarArtworkPreparation(
        snapshot = neteaseRadarMosaic,
        accountSession = accountViewModel.neteaseSession,
        scrollState = homeScrollState,
        enabled = isPageActive && contentReady && !searchVisible && !pluginSelected && neteaseLoggedIn &&
            (selectedBuiltin == null || selectedBuiltin == MusicSource.NETEASE.name) &&
            homeModuleOrder?.contains(HomeModule.NETEASE_RADAR) == true &&
            com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed.current,
    )
    val renderModule: @Composable (HomeModule, HomeSourcePresentation, Boolean, Boolean) -> Unit =
        { module, content, onHome, lifted ->
            val retiring = content.source != browsingSource || content.source != displayedContent.source
            fun canOpen(): Boolean = onHome && !retiring && !editingCards && content.source != null &&
                content.source == viewModel.browsingSource.value
            val provider = module.recommendationProvider
            when {
                provider != null -> {
                    val liveRadar = onHome && provider == RecommendationProvider.NETEASE_RADAR && !retiring
                    if (liveRadar) SideEffect { radarArtworkPreparation.updateCardLifted(lifted) }
                    val visual = content.recommendations.getValue(provider)
                    RecommendationStrip(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding)
                            .progressivePageItem().testTag("home_motion_recommendation_${provider.name}")
                            .then(if (liveRadar) Modifier.onGloballyPositioned(radarArtworkPreparation::placeCard) else Modifier),
                        visual = visual,
                        clickEnabled = onHome && !lifted && !retiring && !editingCards,
                        onArtworkSettled = if (onHome) onArtworkSettled else { _ -> },
                        onClick = {
                            if (canOpen()) {
                                if (visual.musicSource == MusicSource.QQ && !viewModel.canOpenQqDaily(visual.mosaicIdentity, visual.songs)) {
                                    AppNoticeCenter.post("每日推荐已更新，请重新点开卡片")
                                } else onOpenDaily(visual.musicSource, visual.collection)
                            }
                        },
                    )
                }
                module == HomeModule.PLUGIN_RECOMMENDATIONS -> {
                    val plugin = content.plugin
                    Column(Modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding),
                        verticalArrangement = Arrangement.spacedBy(recommendationCardSpacing)) {
                        if (plugin != null) {
                            PluginHomeRecommendations(
                                source = plugin,
                                state = content.pluginState,
                                playingId = pluginRecommendationPlaying.takeIf { onHome && !retiring },
                                accentState = animatedPlaybackColorState,
                                clickEnabled = onHome && !editingCards && !retiring,
                                onPlay = { card ->
                                    if (canOpen() && acceptsHomePlayback) playbackRequest = HomePlaybackRequest.PluginRecommendation(card)
                                },
                                onOpenPlaylist = { playlist ->
                                    if (canOpen() && viewModel.activePluginSource.value == plugin) onOpenPluginPlaylist(playlist)
                                },
                            )
                        } else {
                            HomeRecommendationMessage("插件推荐 · 切回插件音源后显示")
                        }
                    }
                }
                module == HomeModule.WEEKLY_LISTENING -> {
                    val date = listeningDate.value
                    HomeListeningWall(
                        modifier = Modifier.progressivePageItem().cacheHomeCardRaster().testTag("home_motion_weekly"),
                        today = today,
                        date = date,
                        songsOnDate = listeningDays.songCount(date),
                        heartsOnDate = dailyHeartHistory?.countOn(date),
                        palette = listeningCardPalette,
                        onDateSelected = {
                            wallRevealDate = null
                            listeningDateText = it.toString()
                        },
                        onOpenDate = { if (canOpen()) onOpenListeningHistory() },
                        viewModel = listeningWallViewModel,
                        coverReader = listeningWallViewModel,
                        sourceKey = ListeningCardSourceKey.takeIf { onHome && !retiring },
                        active = onHome && isPageActive && !retiring && !lifted && !editingCards,
                        revealDate = wallRevealDate,
                        optimizeHomeCalendarMotion = true,
                    )
                }
                module == HomeModule.LISTENING_CURVE -> {
                    HomeListeningCurveModuleCard(
                        targetPalette = listeningCardPalette,
                        animatePalette = isPageActive || isBackdropExposed,
                        days = listeningDays.days,
                        coveredMonths = listeningDays.coveredMonths,
                        selectedDate = listeningDate.value,
                        today = today,
                        active = onHome && isPageActive && !retiring && !lifted && !editingCards,
                        onDateSelected = {
                            wallRevealDate = it
                            listeningDateText = it.toString()
                        },
                        onBrowseMonth = { curveMonth.value = it },
                    )
                }
                module == HomeModule.IMMERSIVE -> Box(Modifier.progressivePageItem()) {
                    AnimatedImmersiveEntryCard(
                        colorState = animatedPlaybackColorState,
                        enabled = onHome && isPageActive && !retiring && !editingCards,
                        canProjectOverlay = { !homeScrollState.isScrollInProgress && !editingCards && !retiring && onHome && isPageActive && !lifted },
                        registerReturnTarget = onHome,
                    ) {
                        if (canOpen()) onOpenImmersive()
                    }
                }
                module == HomeModule.RECENT_PLAYBACK -> {
                    val recents = content.recents.ifEmpty { if (onHome) emptyList() else allRecentPlayback }
                    if (recents.isEmpty() && !onHome) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding)) {
                            HomeRecommendationMessage("最近播放")
                        }
                    } else {
                        HomeRecentPlaybackCard(entries = recents.take(4), modifier = Modifier.progressivePageItem(),
                            marqueeAllowed = onHome && isPageActive && !retiring && !lifted && !editingCards,
                            onArtworkSettled = if (onHome) onArtworkSettled else { _ -> }) { session ->
                            if (canOpen() && acceptsHomePlayback) playbackRequest = HomePlaybackRequest.Recent(session)
                        }
                    }
                }
            }
        }
    val homeSelectedRim = com.songguomusic.app.ui.components.chrome.LocalRootArchiveSelectedRim.current
    if (homeSelectedRim != null) {
        val settledHomeWall by rememberUpdatedState(isPageActive && !searchVisible && !editingCards)
        DisposableEffect(homeSelectedRim, homeScrollState) {
            val ready = { settledHomeWall && !homeScrollState.isScrollInProgress }
            homeSelectedRim.wallPageReady = ready
            onDispose { if (homeSelectedRim.wallPageReady === ready) homeSelectedRim.wallPageReady = null }
        }
    }
    val rootBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
    DisposableEffect(rootBodyActivity, homeScrollState) {
        val unregister = rootBodyActivity?.registerBusySource { homeScrollState.isScrollInProgress }
        onDispose { unregister?.invoke() }
    }
    BoundedHomeSearchBackdropRasterization(
        source = searchBackdrop,
        enabled = isBackdropExposed && LocalWindowInfo.current.isWindowFocused &&
            homeLifecycleState == Lifecycle.State.RESUMED && isPageActive,
        isScrolling = { homeScrollState.isScrollInProgress },
        rootBodyRasterized = { rootBodyActivity?.rootBodyRasterized == true },
    )
    HomeFlowBackgroundSurface(
        artworkUri = backgroundArtworkUri,
        fallbackColor = playbackGlassColor,
        active = isPageActive && com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed.current,
    ) {
    CompositionLocalProvider(LocalCoverBackdrop provides searchBackdrop) {
    Box(Modifier.fillMaxSize().onGloballyPositioned { coordinates ->
        radarArtworkPreparation.placeViewport(coordinates)
        homeInWindowRef[0] = coordinates.boundsInWindow()
    }) {
        CaptureCoverBackdrop { capture ->
        HomeEdgeBounceColumn(
            state = homeScrollState,
            enabled = isPageActive,
            modifier = Modifier
                .fillMaxSize()
                .testTag("home_scroll")
                .then(capture)
                .homeFlowBackground(),
            contentModifier = Modifier.statusBarsPadding().then(
                if (browseContentPadding != null && !editingCards) {
                    Modifier.navigationBarsPadding().padding(browseContentPadding)
                } else Modifier.padding(top = 68.dp, bottom = contentBottomPadding),
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val motion = LocalSongMotion.current
            AnimatedContent(
                targetState = displayedContent,
                contentKey = { it.source },
                contentAlignment = Alignment.TopStart,
                label = "homeSourceContent",
                modifier = Modifier.fillMaxWidth().testTag(if (retainedContent != null) "home_source_waiting"
                    else "home_source_content_${displayedContent.source?.key?.replace(':', '_') ?: "default"}"),
                transitionSpec = {
                    if (motion.animationsEnabled && initialState.source != null && targetState.source != null) {
                        (fadeIn(motion.optical(205)) togetherWith fadeOut(motion.optical(160)))
                            .using(SizeTransform(clip = true) { _, _ -> motion.optical(205) })
                    } else (EnterTransition.None togetherWith ExitTransition.None).using(null)
                },
            ) { content ->
                val retiring = content.source != browsingSource || content.source != displayedContent.source
                val modules = content.availableModules()
                val visible = homeModuleOrder.orEmpty().filter { it in modules }
                // Visible cards can be edited as soon as their layout is loaded, even if cover art is still loading.
                val canEdit = isPageActive && !retiring && homeModuleOrder != null && !searchVisible
                val editThisSource = editingCards && canEdit
                var dragPointerY by remember { mutableFloatStateOf(Float.NaN) }
                ScrollWhileMovingHomeCard(homeScrollState, {
                    if (!editThisSource) Float.NaN else
                        trayDrag?.takeIf { trayOpen && it.canDrop && it.module in modules }?.pointerInWindow?.y ?: dragPointerY
                }, { homeInWindowRef[0] }, contentBottomPadding)
                val dropPreview = if (editThisSource) committingDrop ?: liveTrayDrop else null
                val recommendationMessage = content.source.homeRecommendationMessage(
                    hasRecommendations = content.recommendations.isNotEmpty(),
                    pluginUnavailable = content.plugin == null && content.pluginResolved,
                )
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .testTag(if (!retiring && contentReady) "home_content_ready" else "home_content_loading")
                        .then(if (retiring) Modifier.paintOnlyRetiringScene(true) else Modifier),
                    verticalArrangement = Arrangement.spacedBy(recommendationCardSpacing),
                ) {
                    if (recommendationMessage != null) {
                        Box(Modifier.padding(horizontal = PageCardMetrics.HorizontalPadding)) {
                            HomeRecommendationMessage(recommendationMessage)
                        }
                    }
                    ReorderableCardColumn(
                        items = visible,
                        itemKey = HomeModule::id,
                        modifier = if (editThisSource) Modifier.onGloballyPositioned {
                            unscrolledModuleTop = it.localToWindow(Offset.Zero).y + homeScrollState.value
                        } else Modifier,
                        spacing = recommendationCardSpacing,
                        shape = RoundedCornerShape(22.dp),
                        externalDropPreview = dropPreview,
                        externalDropPreviewContent = { previewKey ->
                            HomeModule.entries.firstOrNull { it.id == previewKey }?.let { HomeTrayDropSlot(it) }
                        },
                        reorderEnabled = canEdit && !trayOpen,
                        editWiggle = editThisSource && !trayOpen,
                        canCatchOnDown = editThisSource && !trayOpen,
                        dragWholeCard = true,
                        liftShadow = false,
                        autoScrollCompensation = { homeScrollState.value.toFloat() },
                        onDragPositionInWindow = { dragPointerY = it },
                        onCardDragStarted = { editingCards = true },
                        onCardDragBounds = ::updateTrayTarget,
                        onCardDrop = { module, card ->
                            val stored = editThisSource && !trayOpen && isOverTray(card)
                            if (stored) viewModel.hideHomeModule(module)
                            stored
                        },
                        onMove = { from, to ->
                            val module = visible.getOrNull(from)
                            val target = visible.getOrNull(to)
                            if (editThisSource && module != null && target != null) viewModel.moveHomeModule(module, target)
                        },
                    ) { module, index, _, lifted ->
                        val receiving = returningCard?.takeIf { it.module == module && editThisSource }
                        HomeModuleFrame(
                            module = module,
                            editing = editThisSource,
                            onRemove = { viewModel.hideHomeModule(module) },
                            moveUp = visible.getOrNull(index - 1)?.let { target -> { viewModel.moveHomeModule(module, target) } },
                            moveDown = visible.getOrNull(index + 1)?.let { target -> { viewModel.moveHomeModule(module, target) } },
                            onContentPositioned = if (editThisSource) ({ coordinates ->
                                moduleHeights[module] = coordinates.size.height
                                coordinates.homeModuleBoundsInWindow()?.let { receiving?.destination = it }
                            }) else null,
                            modifier = if (receiving != null) Modifier.graphicsLayer { alpha = 0f }
                                .clearAndSetSemantics { } else Modifier,
                        ) {
                            renderModule(module, content, true, lifted)
                        }
                    }
                    if (visible.isEmpty() && dropPreview == null && canEdit && hiddenModules.isNotEmpty()) {
                        HomeEditEmpty(::openModuleTray)
                    }
                }
            }

        }

        }
        val hideSearchSemantics by remember(editingCards) { derivedStateOf { editingCards || editProgressState.value > .18f } }
        val showEditToolbar by remember(isPageActive, editingCards) { derivedStateOf { isPageActive && (editingCards || editProgressState.value > 0f) } }
        HomeSearchChromeHost(
            searchViewModel = searchViewModel,
            navigationCollapsed = topbarNavigationCollapsed,
            playbackGlassColorState = animatedPlaybackColorState,
            isPageActive = searchChromeInteractive,
            onOpenMusicLibrary = onOpenMusicLibrary,
            onOpenPlayer = onOpenPlayer,
            onSearchVisibilityChanged = { visible ->
                searchVisible = visible
                onSearchVisibilityChanged(visible)
            },
            chromeModifier = Modifier.graphicsLayer {
                val progress = editProgressState.value
                alpha = 1f - referenceCardSmoothPhase(progress, 0f, .28f)
                val rebound = (-progress).coerceIn(0f, .12f)
                scaleX = 1f + rebound * .24f
                scaleY = 1f + rebound * .5f
                transformOrigin = TransformOrigin(.5f, .78f)
            }.then(if (hideSearchSemantics) Modifier.clearAndSetSemantics { } else Modifier),
        )
        if (showEditToolbar) {
            HomeEditToolbar(
                progress = editProgressState.value,
                trayTargeted = trayTargeted,
                onTrayPositioned = { trayCoordinates = it },
                onAdd = ::openModuleTray,
                onDone = ::finishEditing,
                interactive = editingCards && !trayOpen,
            )
        }
        if (trayOpen && isPageActive) key(displayedContent.source) {
            val storedContent = displayedContent.copy(recommendations = allRecommendationCards)
            HomeModuleTrayHost(
                choices = hiddenModules,
                glassColorState = animatedPlaybackColorState,
                returningCard = returningCard,
                onRestore = ::restoreModule,
                onDismiss = {
                    trayOpen = false
                    trayDrag = null
                },
                onDragPreview = { trayDrag = it },
            ) { module ->
                renderModule(module, storedContent, false, false)
            }
        }

    }
    }
    }
}

internal fun homeCardOverlapsTray(card: Rect, tray: Rect, widthLimit: Float): Boolean {
    if (card.isEmpty || tray.isEmpty) return false
    // A sliver grazing the rim should not arm a storage drop during a normal reorder.
    val overlap = card.intersect(tray)
    return overlap.width >= minOf(tray.width * .36f, widthLimit) && overlap.height >= tray.height * .30f
}

private fun dailyStatus(count: Int?): String = when {
    count == null -> "正在同步"
    count < 0 -> "暂时不可用"
    else -> "$count 首"
}

private val recommendationCardHeight = 92.dp
private val recommendationCardSpacing = 12.dp

private sealed interface HomePlaybackRequest {
    data class Recent(val session: RecentSession) : HomePlaybackRequest
    data class PluginRecommendation(val card: PluginHomeCard) : HomePlaybackRequest
}

private data class HomeSourcePresentation(
    val source: HomeBrowsingSource?,
    val recommendations: Map<RecommendationProvider, RecommendationVisual>,
    val recents: List<HomeRecentPlayback>,
    val plugin: PluginAppSource?,
    val pluginState: PluginHomeState,
    val pluginResolved: Boolean,
)

private val homeModulesWithoutRecommendations = HomeModule.entries.filter {
    it.recommendationProvider == null && it != HomeModule.PLUGIN_RECOMMENDATIONS
}

private val HomeBrowsingSource?.supportsHomeRecommendations: Boolean
    get() = this != null && key != "builtin:LOCAL"

internal fun HomeBrowsingSource?.configurableHomeModules(): List<HomeModule> =
    if (supportsHomeRecommendations) HomeModule.entries else homeModulesWithoutRecommendations

internal fun HomeBrowsingSource?.homeRecommendationMessage(
    hasRecommendations: Boolean,
    pluginUnavailable: Boolean,
): String? = when {
    !supportsHomeRecommendations -> null
    this?.key?.startsWith("plugin:") == true -> "此音源暂不可用，可在音源列表查看状态".takeIf { pluginUnavailable }
    hasRecommendations -> null
    else -> "登录音乐账号后，这里会显示对应音源的每日推荐"
}

private fun HomeSourcePresentation.availableModules(): List<HomeModule> = source.configurableHomeModules().filter { module ->
    module.recommendationProvider?.let(recommendations::containsKey) ?: when (module) {
        HomeModule.PLUGIN_RECOMMENDATIONS -> plugin != null
        HomeModule.WEEKLY_LISTENING, HomeModule.LISTENING_CURVE -> true
        HomeModule.RECENT_PLAYBACK -> recents.isNotEmpty()
        HomeModule.IMMERSIVE -> true
        else -> false
    }
}

private fun PluginHomeState.matches(source: PluginAppSource): Boolean =
    pluginId == source.id && scope == source.scope && contentHash == source.contentHash

@Composable
private fun HomeRecommendationMessage(message: String) {
    Text(message, style = MaterialTheme.typography.bodyMedium, color = ClearGlassSecondaryInk,
        modifier = Modifier.fillMaxWidth().progressivePageItem()
            .clearLiquidGlass(RoundedCornerShape(16.dp), role = GlassRenderRole.CONTENT)
            .padding(18.dp))
}

@Composable
private fun HomeListeningCurveModuleCard(
    targetPalette: ListeningCardPalette,
    animatePalette: Boolean,
    days: List<com.songguomusic.app.data.musicarchive.MusicArchiveCalendarDay>,
    coveredMonths: Set<YearMonth>,
    selectedDate: LocalDate,
    today: LocalDate,
    active: Boolean,
    onDateSelected: (LocalDate) -> Unit,
    onBrowseMonth: (YearMonth) -> Unit,
) {
    val palette = animateListeningCardPalette(targetPalette, animate = animatePalette)
    Box(
        Modifier.progressivePageItem().fillMaxWidth()
            .padding(horizontal = PageCardMetrics.HorizontalPadding)
            .tintedGlassCard(
                tintedGlassSurfaceColors(palette.backgroundColors),
                palette.accent,
                RoundedCornerShape(28.dp),
                role = GlassRenderRole.CONTENT,
            ),
    ) {
        TintedGlassContent {
            HomeListeningCurve(
                days = days,
                coveredMonths = coveredMonths,
                selectedDate = selectedDate,
                today = today,
                active = active,
                onDateSelected = onDateSelected,
                onBrowseMonth = onBrowseMonth,
            )
        }
    }
}

@Composable
private fun AnimatedImmersiveEntryCard(
    colorState: State<Color>,
    enabled: Boolean,
    canProjectOverlay: () -> Boolean = { true },
    registerReturnTarget: Boolean = true,
    onClick: () -> Unit,
) {
    ImmersiveEntryCard(
        colorState.value,
        enabled,
        onClick,
        canProjectOverlay = canProjectOverlay,
        registerReturnTarget = registerReturnTarget,
    )
}

@Composable
private fun HomeSearchChromeHost(
    searchViewModel: SearchViewModel,
    navigationCollapsed: Boolean,
    playbackGlassColorState: State<Color>,
    isPageActive: Boolean,
    onOpenMusicLibrary: () -> Unit,
    onOpenPlayer: () -> Unit,
    onSearchVisibilityChanged: (Boolean) -> Unit,
    chromeModifier: Modifier,
) {
    TopLevelSearchChrome(
        searchViewModel = searchViewModel,
        navigationCollapsed = navigationCollapsed,
        playbackGlassColor = playbackGlassColorState.value,
        isPageActive = isPageActive,
        leftGlyph = SoftLiquidGlyph.USER,
        leftLabel = "切换音源并登录",
        onLeftClick = {},
        rightGlyph = SoftLiquidGlyph.LIBRARY,
        rightLabel = "音乐库",
        onRightClick = onOpenMusicLibrary,
        onOpenPlayer = onOpenPlayer,
        onSearchVisibilityChanged = onSearchVisibilityChanged,
        testTagPrefix = "home",
        retainSearchForeground = true,
        chromeModifier = chromeModifier,
    )
}

@Composable
private fun BoxScope.HomeModuleTrayHost(
    choices: List<HomeModule>,
    glassColorState: State<Color>,
    returningCard: HomeModuleReturn?,
    onRestore: (HomeModule, Rect?, Float?) -> Boolean,
    onDismiss: () -> Unit,
    onDragPreview: (HomeTrayDragPreview?) -> Unit,
    preview: @Composable (HomeModule) -> Unit,
) {
    CompositionLocalProvider(LocalRootImmersiveEntryOverlay provides null) {
        HomeModuleTray(
            choices = choices,
            glassColor = glassColorState.value,
            returningCard = returningCard,
            onRestore = onRestore,
            onDismiss = onDismiss,
            onDragPreview = onDragPreview,
            cardContent = preview,
        )
    }
}

@Composable
private fun PluginHomeRecommendations(
    source: PluginAppSource,
    state: PluginHomeState,
    playingId: String?,
    accentState: State<Color>,
    onPlay: (PluginHomeCard) -> Unit,
    onOpenPlaylist: (PlatformPlaylist) -> Unit,
    clickEnabled: Boolean = true,
) {
    val accent = accentState.value
    val currentState = state.takeIf { it.matches(source) }
    val cards = currentState?.cards.orEmpty()
    val message = when {
        currentState?.error != null -> currentState.error
        currentState == null || currentState.loading -> if (cards.isEmpty()) "正在载入${source.name}的推荐" else null
        cards.isEmpty() && source.capabilities.none { it in setOf("home", "liked", "recent", "playlists") } ->
            "此音源未提供首页推荐、收藏或歌单能力"
        cards.isEmpty() -> "此音源暂无推荐内容"
        else -> null
    }
    if (message != null) HomeRecommendationMessage(message)
    cards.forEach { card ->
        val playlist = card.playlist
        val count = playlist.trackCount.takeIf { it > 0 } ?: card.songs.size.takeIf { it > 0 }
        key(source.id, source.scope, playlist.id) {
            RecommendationStrip(
                visual = RecommendationVisual(
                    provider = null,
                    start = accent,
                    end = accent,
                    name = source.name,
                    status = listOfNotNull(source.name, count?.let { "$it 首" }).joinToString(" · "),
                    songs = card.songs,
                    title = playlist.name,
                    source = MusicSource.PLUGIN,
                    artworkUrl = playlist.artworkUrl.takeIf(String::isNotBlank)
                        ?: card.songs.firstNotNullOfOrNull { it.albumArtUri?.toString() },
                    returnKey = playlistCardSourceKey(MusicSource.PLUGIN.name, playlist.id),
                ),
                clickEnabled = clickEnabled,
                playPending = playingId == playlist.id,
                onPlay = { onPlay(card) },
                onClick = { onOpenPlaylist(playlist) },
                modifier = Modifier.progressivePageItem().testTag("home_plugin_recommendation_${playlist.id}"),
            )
        }
    }
}

private data class RecommendationVisual(
    val provider: RecommendationProvider?,
    val start: Color,
    val end: Color,
    val name: String,
    val status: String,
    val songs: List<Song> = emptyList(),
    val mosaicIdentity: RecommendationMosaicIdentity? = null,
    val title: String = DAILY_RECOMMENDATION_TITLE,
    val source: MusicSource? = null,
    val artworkUrl: String? = null,
    val returnKey: String? = null,
) {
    val musicSource: MusicSource get() = source ?: when (provider) {
        RecommendationProvider.NETEASE, RecommendationProvider.NETEASE_RADAR -> MusicSource.NETEASE
        RecommendationProvider.QQ -> MusicSource.QQ
        RecommendationProvider.KUGOU -> MusicSource.KUGOU
        RecommendationProvider.QISHUI -> MusicSource.QISHUI
        RecommendationProvider.BODIAN -> MusicSource.BODIAN
        null -> MusicSource.PLUGIN
    }
    val collection: NeteaseRecommendationCollection get() = if (provider == RecommendationProvider.NETEASE_RADAR)
        NeteaseRecommendationCollection.RADAR else NeteaseRecommendationCollection.DAILY
}

@Composable
private fun RecommendationStrip(
    visual: RecommendationVisual,
    clickEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onArtworkSettled: (android.net.Uri?) -> Unit = {},
    playPending: Boolean = false,
    onPlay: (() -> Unit)? = null,
) {
    val cardShape = remember { RoundedCornerShape(16.dp) }
    val card: @Composable (Modifier, CoverBackdrop?) -> Unit = { captureCard, cardBackdrop ->
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(recommendationCardHeight)
                .surfaceReturnTarget(visual.returnKey ?: dailyCardSourceKey(visual.musicSource.name, visual.collection.name),
                    enabled = clickEnabled, cornerRadius = 16.dp)
                .cacheHomeCardRaster()
                .clip(cardShape)
                .clickable(enabled = clickEnabled) { onClick() },
        ) {
            Box(
                Modifier.matchParentSize()
                    .then(captureCard)
                    .clearLiquidGlass(cardShape, role = if (clickEnabled) GlassRenderRole.CONTENT else GlassRenderRole.LIFTED),
            ) {
                if (visual.songs.isNotEmpty()) {
                    Box(Modifier.matchParentSize().graphicsLayer { alpha = .20f }) {
                        CompositionLocalProvider(LocalRecommendationMosaicIdentity provides visual.mosaicIdentity) {
                            RecommendationCoverMosaic(visual.songs, onArtworkSettled)
                        }
                    }
                } else if (visual.artworkUrl != null) {
                    val context = LocalContext.current
                    val bgSidePx = with(LocalDensity.current) { (recommendationCardHeight * 2).roundToPx() }.coerceIn(256, 600)
                    val bgRequest = remember(context, visual.artworkUrl, bgSidePx) {
                        ImageRequest.Builder(context)
                            .data(ArtworkRequest(android.net.Uri.parse(visual.artworkUrl)))
                            .size(bgSidePx)
                            .build()
                    }
                    AsyncImage(
                        model = bgRequest,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize().graphicsLayer { alpha = .20f },
                    )
                }
            }
            Row(
                modifier = Modifier.matchParentSize().padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(
                            when (visual.provider) {
                                RecommendationProvider.KUGOU -> Color(0xFF2F93F4)
                                RecommendationProvider.QISHUI -> Color(0xFF121618)
                                RecommendationProvider.BODIAN -> Color(0xFF132433)
                                else -> Color.White.copy(alpha = 0.96f)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (visual.artworkUrl != null) {
                        val context = LocalContext.current
                        val iconPx = with(LocalDensity.current) { 54.dp.roundToPx() }
                        val iconRequest = remember(context, visual.artworkUrl, iconPx) {
                            ImageRequest.Builder(context)
                                .data(ArtworkRequest(android.net.Uri.parse(visual.artworkUrl)))
                                .size(iconPx)
                                .build()
                        }
                        AsyncImage(
                            model = iconRequest,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else if (visual.musicSource == MusicSource.NETEASE || visual.musicSource == MusicSource.QQ) {
                        val mark = if (visual.musicSource == MusicSource.QQ) R.drawable.qq_music_mark
                            else R.drawable.netease_cloud_music_logo
                        Icon(
                            painter = painterResource(mark),
                            contentDescription = "${visual.name}图标",
                            tint = Color.Unspecified,
                            modifier = Modifier.size(36.dp),
                        )
                    } else if (visual.provider == RecommendationProvider.KUGOU) {
                        val context = LocalContext.current
                        val iconPx = with(LocalDensity.current) { 54.dp.roundToPx() }
                        val iconRequest = remember(context, iconPx) {
                            ImageRequest.Builder(context).data(R.drawable.kugou_music_logo).size(iconPx).build()
                        }
                        coil3.compose.AsyncImage(
                            model = iconRequest,
                            contentDescription = "酷狗音乐图标",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(54.dp)
                                .graphicsLayer {
                                    scaleX = 1.08f
                                    scaleY = 1.08f
                                },
                        )
                    } else if (visual.provider == RecommendationProvider.QISHUI) {
                        val context = LocalContext.current
                        val iconPx = with(LocalDensity.current) { 54.dp.roundToPx() }
                        val iconRequest = remember(context, iconPx) {
                            ImageRequest.Builder(context).data(R.drawable.qishui_music_app_icon).size(iconPx).build()
                        }
                        coil3.compose.AsyncImage(
                            model = iconRequest,
                            contentDescription = "汽水音乐图标",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(54.dp),
                        )
                    } else if (visual.provider == RecommendationProvider.BODIAN) {
                        Icon(
                            painter = painterResource(R.drawable.bodian_music_app_icon),
                            contentDescription = "波点音乐图标",
                            tint = Color.Unspecified,
                            modifier = Modifier.size(54.dp),
                        )
                    } else {
                        Text(visual.name.take(1), fontWeight = FontWeight.Bold, color = visual.start)
                    }
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        visual.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = ClearGlassInk,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (visual.musicSource == MusicSource.NETEASE) "网易云音乐 · ${visual.status}" else visual.status,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ClearGlassSecondaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (onPlay != null) {
                    val glassConfiguration = com.songguomusic.app.ui.glass.LocalGlassConfiguration.current
                    val glassComponent = com.songguomusic.app.ui.glass.LocalGlassComponent.current
                    val baseParameters = if (LocalPlaybackGlassOptics.current) playbackGlassParameters()
                        else glassConfiguration?.effective(glassComponent)
                    val buttonParameters = remember(baseParameters) {
                        // Keep the cover legible even when larger surfaces use the regular material.
                        baseParameters?.copy(material = com.songguomusic.app.ui.glass.GlassMaterial.CLEAR,
                            refractionDp = baseParameters.refractionDp.coerceAtMost(8f), cornerRadiusDp = 24f)
                    }
                    Spacer(Modifier.width(8.dp))
                    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides cardBackdrop) {
                        Box(
                            modifier = Modifier.size(PageHeaderMetrics.TouchSize)
                                .clickable(
                                    interactionSource = null,
                                    indication = rememberGlassIconIndication(GlassPressKind.Action),
                                    enabled = clickEnabled,
                                    role = Role.Button,
                                    onClick = onPlay,
                                )
                                .semantics { contentDescription = "播放${visual.name}${visual.title}" }
                                .testTag("home_recommendation_play_${visual.provider?.name ?: visual.returnKey}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(Modifier.size(PageHeaderMetrics.ButtonSurfaceSize).then(if (glassConfiguration != null) {
                                Modifier.demoLiquidGlass(CircleShape, parameters = buttonParameters,
                                    nested = true, role = GlassRenderRole.CONTROL)
                            } else {
                                Modifier.clearLiquidGlass(CircleShape, role = GlassRenderRole.CONTROL)
                            }))
                            if (playPending) {
                                CircularProgressIndicator(Modifier.size(22.dp), color = ClearGlassInk, strokeWidth = 2.dp)
                            } else {
                                SoftLiquidIcon(SoftLiquidGlyph.PLAY, contentDescription = null,
                                    modifier = Modifier.size(PageHeaderMetrics.IconSize))
                            }
                        }
                    }
                }
            }
        }
    }
    if (onPlay == null) {
        card(Modifier, null)
    } else {
        // Capture the plugin recommendation under its separate quick-play lens.
        ProvideNestedGlassBackdrop { capture, backdrop -> card(capture, backdrop) }
    }
}

@Composable
private fun RecommendationCoverMosaic(songs: List<Song>, onArtworkSettled: (android.net.Uri?) -> Unit) {
    val context = LocalContext.current.applicationContext
    val density = LocalDensity.current.density
    val identity = LocalRecommendationMosaicIdentity.current
    val settledCallback by rememberUpdatedState(onArtworkSettled)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = with(LocalDensity.current) { maxWidth.toPx().roundToInt() }
        val height = with(LocalDensity.current) { maxHeight.toPx().roundToInt() }
        val members = remember(songs) { songs.map { it.stableKey to (it.albumArtUri?.toString().orEmpty()) } }
        val cacheKey = remember(identity, members, width, height, density) {
            recommendationMosaicKey(identity, members, width, height, density)
        }
        val initialMemoryBitmap = remember(cacheKey, width, height) {
            RecommendationMosaicCache.peekMemoryBitmap(cacheKey, width, height)?.asImageBitmap()
        }
        var cachedBitmap by remember(cacheKey) { mutableStateOf<ImageBitmap?>(initialMemoryBitmap) }
        var lastDisplayedBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
        var checked by remember(cacheKey) { mutableStateOf(cacheKey == null || initialMemoryBitmap != null) }
        val settledSlots = remember(cacheKey, songs) { mutableSetOf<Int>() }
        var allTilesSettled by remember(cacheKey, songs) { mutableStateOf(false) }
        LaunchedEffect(cacheKey, width, height) {
            if (cacheKey == null) {
                cachedBitmap = null
                checked = true
                return@LaunchedEffect
            }
            if (cachedBitmap == null) {
                val decoded = try {
                    RecommendationMosaicCache.restoreBitmap(context, cacheKey, width, height)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                cachedBitmap = decoded?.asImageBitmap()
            }
            checked = true
        }
        val activeBitmap = cachedBitmap
        SideEffect {
            if (activeBitmap != null) lastDisplayedBitmap = activeBitmap
        }
        LaunchedEffect(activeBitmap, songs) {
            if (activeBitmap != null) {
                songs.forEach { song -> song.albumArtUri?.let(settledCallback) }
            }
        }
        if (cacheKey != null && checked && allTilesSettled && cachedBitmap == null) {
            LaunchedEffect(cacheKey) {
                try {
                    // Keep the already-visible tiles for this composition. The durable image
                    // is used on recreation, avoiding another asynchronous decode/blank swap.
                    RecommendationMosaicCache.create(context, cacheKey, songs, width, height)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Optional derived caching must never hide the working real-cover fallback.
                }
            }
        }
        val bitmapToShow = activeBitmap ?: lastDisplayedBitmap.takeIf { !checked }
        if (bitmapToShow != null) {
            Image(
                bitmap = bitmapToShow,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (checked) {
            RecommendationCoverTiles(songs) { tileIndex, uri ->
                settledCallback(uri)
                if (cacheKey != null && settledSlots.add(tileIndex) && settledSlots.size >= songs.size) {
                    allTilesSettled = true
                }
            }
        }
    }
}

@Composable
private fun RecommendationCoverTiles(songs: List<Song>, onTileSettled: (Int, android.net.Uri?) -> Unit) {
    val rowCount = 3
    val columnCount = recommendationMosaicColumnCount(songs.size, rowCount)
    val rows = remember(songs, columnCount) {
        if (columnCount == 0) emptyList() else songs.chunked(columnCount)
    }
    val totalTiles = remember(rows) { rows.sumOf { it.size } }
    val readyThreshold = remember(totalTiles) { ((totalTiles * 3 + 4) / 5).coerceAtLeast(1) }
    val settledIndices = remember(songs) { mutableSetOf<Int>() }
    var groupReady by remember(songs) { mutableStateOf(totalTiles == 0) }
    LaunchedEffect(songs, totalTiles) {
        if (!groupReady && totalTiles > 0) {
            delay(140L)
            groupReady = true
        }
    }
    val groupAlpha = animateFloatAsState(
        targetValue = if (groupReady) 1f else 0f,
        animationSpec = LocalSongMotion.current.fade(),
        label = "recommendationCoverTilesFade",
    )
    Column(Modifier.fillMaxSize().graphicsLayer { alpha = groupAlpha.value }) {
        repeat(rowCount) { row ->
            Row(Modifier.fillMaxWidth().weight(1f)) {
                val rowSongs = rows.getOrNull(row).orEmpty()
                rowSongs.forEachIndexed { col, song ->
                    val tileIndex = row * columnCount + col
                    ArtworkImage(
                        uri = song.albumArtUri,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        cornerRadius = 0.dp,
                        fallbackSeed = song.albumId,
                        onLoadSettled = {
                            onTileSettled(tileIndex, song.albumArtUri)
                            if (!groupReady && settledIndices.add(tileIndex) && settledIndices.size >= readyThreshold) {
                                groupReady = true
                            }
                        },
                    )
                }
                repeat(columnCount - rowSongs.size) { Spacer(Modifier.weight(1f).fillMaxHeight()) }
            }
        }
    }
}

internal fun recommendationMosaicColumnCount(songCount: Int, rowCount: Int = 3): Int {
    if (songCount <= 0 || rowCount <= 0) return 0
    return (songCount + rowCount - 1) / rowCount
}

/** Cache only Home's bounded cards, never the whole animated body or overscanning artwork.
 * Auto retains draw commands, so floating glass would replay each card's path clips and
 * alpha layers. A full-resolution card texture can be reused until its live descendants
 * change; scrolling, colour changes, touch feedback and real content still invalidate it.
 * Keep the existing material and compositing path on pre-31 fallback devices.
 */
internal fun Modifier.cacheHomeCardRaster(): Modifier =
    if (android.os.Build.VERSION.SDK_INT < 31) this else graphicsLayer {
        compositingStrategy = CompositingStrategy.Offscreen
    }

