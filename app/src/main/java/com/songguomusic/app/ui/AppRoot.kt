package com.songguomusic.app.ui

import com.songguomusic.app.ui.components.chrome.RootArchiveSelectedRim
import com.songguomusic.app.ui.components.chrome.RootArchiveRimOverlay
import com.songguomusic.app.ui.components.chrome.observeRootArchiveRimTouch
import com.songguomusic.app.ui.screens.home.LocalRootImmersiveEntryOverlay
import com.songguomusic.app.ui.screens.home.RootImmersiveEntryDecorationOverlay
import com.songguomusic.app.ui.screens.home.RootImmersiveEntryOverlay
import com.songguomusic.app.ui.screens.home.observeRootImmersiveEntryTouch
import com.songguomusic.app.diagnostics.RenderPipelineDiagnostics
import com.songguomusic.app.followDisplayRefreshRate

import com.songguomusic.app.ui.motion.observePagerTapRecovery

import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.components.chrome.*
import com.songguomusic.app.ui.screens.mine.HomeAccountsPopup
import com.songguomusic.app.ui.screens.mine.HomeAccountsSourceKey
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.songguomusic.app.ui.motion.rememberQueueReturnTransition
import com.songguomusic.app.ui.motion.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.zIndex
import com.songguomusic.app.ui.motion.PlayerSurfaceSession
import com.songguomusic.app.ui.motion.PlayerSurfaceRegrabState
import com.songguomusic.app.ui.motion.SongMotionDurations
import com.songguomusic.app.ui.motion.immersiveCompactControlsAlpha
import com.songguomusic.app.ui.motion.immersiveLyricsFooterTranslation
import com.songguomusic.app.ui.motion.playerSurfaceBounds
import com.songguomusic.app.ui.motion.playerControlsReveal
import com.songguomusic.app.ui.motion.roundedBackScale
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import android.net.Uri
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.songguomusic.app.ui.components.MiniPlayer
import com.songguomusic.app.ui.components.miniPlayerChromeGeometry
import com.songguomusic.app.ui.screens.player.ImmersivePlaybackCard
import com.songguomusic.app.ui.components.miniPlayerProgressFraction
import com.songguomusic.app.ui.components.AnchoredQueueCard
import com.songguomusic.app.ui.components.prepareSoftLiquidPlaybackArtwork
import com.songguomusic.app.ui.components.deriveBarColor
import com.songguomusic.app.ui.screens.home.HomeScreen
import com.songguomusic.app.ui.screens.home.HomeListeningWallViewModel
import com.songguomusic.app.ui.screens.immersive.ImmersiveScreen
import com.songguomusic.app.ui.screens.home.DailyRecommendationScreen
import com.songguomusic.app.ui.screens.home.MusicTimeArchiveScreen
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QISHUI_DIRECTORY_GENERATION
import com.songguomusic.app.data.remote.QISHUI_DIRECTORY_OWNER
import com.songguomusic.app.data.prefs.browsingBuiltinSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.ui.screens.library.LOCAL_CATALOG_KEY
import com.songguomusic.app.ui.screens.library.LibraryScreen
import com.songguomusic.app.ui.screens.mine.MineScreen
import com.songguomusic.app.ui.screens.player.NowPlayingScreen
import com.songguomusic.app.ui.screens.playlist.PlaylistScreen
import com.songguomusic.app.ui.screens.playlist.NeteasePlaylistScreen
import com.songguomusic.app.ui.screens.playlist.PlatformPlaylistScreen
import com.songguomusic.app.ui.screens.search.SearchScreen
import com.songguomusic.app.ui.screens.search.searchResultKey
import com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation
import com.songguomusic.app.data.remote.catalog.isPublicPlaylistResult
import com.songguomusic.app.ui.screens.catalog.LocalArtistPickerPlaybackOwner
import com.songguomusic.app.ui.screens.catalog.CatalogNavigationHost
import com.songguomusic.app.ui.screens.catalog.CatalogEntryViewModel
import com.songguomusic.app.ui.screens.catalog.CatalogResolvingPage
import com.songguomusic.app.ui.screens.catalog.CatalogRoutes
import com.songguomusic.app.ui.screens.catalog.CatalogArtistScreen
import com.songguomusic.app.ui.screens.catalog.CatalogAlbumScreen
import com.songguomusic.app.ui.screens.settings.AppStatementViewModel
import com.songguomusic.app.ui.screens.settings.DedicatedDebugAction
import com.songguomusic.app.ui.screens.settings.FirstLaunchStatementDialog
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import com.songguomusic.app.ui.screens.settings.SettingsScreen
import com.songguomusic.app.ui.screens.download.DownloadManagerScreen
import com.songguomusic.app.update.AppUpdateHost
import com.songguomusic.app.update.UpdateViewModel
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.ProgressivePagerMotion
import com.songguomusic.app.ui.motion.ProgressivePagerPage
import com.songguomusic.app.ui.motion.captureHomeWallPagerDrag
import com.songguomusic.app.ui.motion.NavigationMotionKind
import com.songguomusic.app.ui.motion.NavigationTransitionSlot
import com.songguomusic.app.ui.motion.navigationMotionKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlin.math.abs
import java.time.LocalDate

object Routes {
    const val ROOT = "root"
    const val LIBRARY = "library"
    const val LOCAL_LIBRARY_DETAIL = "library/detail/{$LOCAL_CATALOG_KEY}"
    const val SETTINGS = "settings"
    const val SEARCH = "search"
    const val PLAYER = "player"
    const val IMMERSIVE = "immersive"
    const val DAILY_PATTERN = "daily/{source}"
    const val DAILY_COLLECTION_PATTERN = "daily/{source}/{collection}"
    const val LISTENING_HISTORY = "listening_history"
    const val DOWNLOADS = "downloads"
    const val PLAYLIST_PATTERN = "playlist/{playlistId}"
    const val NETEASE_PLAYLIST_PATTERN = "netease_playlist/{playlistId}"
    const val PLATFORM_PLAYLIST_PATTERN = "platform_playlist/{source}/{playlistId}?qishuiOwner={qishuiOwner}&qishuiGeneration={qishuiGeneration}&qqOwner={qqOwner}"
    const val SEARCH_PLAYLIST_PATTERN = "catalog_playlist/{source}/{playlistId}?qishuiOwner={qishuiOwner}&qishuiGeneration={qishuiGeneration}" +
        "&qqTitle={qqTitle}&qqCreator={qqCreator}&qqCover={qqCover}&qqCount={qqCount}"

    fun localLibraryDetail(stableKey: String) = "library/detail/${Uri.encode(stableKey)}"
    fun playlist(id: Long) = "playlist/$id"
    fun neteasePlaylist(id: Long) = "netease_playlist/$id"
    fun platformPlaylist(source: String, id: String) = "platform_playlist/$source/${Uri.encode(id)}"
    fun platformPlaylist(playlist: PlatformPlaylist, fromSearch: Boolean = false): String {
        val route = if (fromSearch) "catalog_playlist/${playlist.source.name}/${Uri.encode(playlist.id)}"
            else platformPlaylist(playlist.source.name, playlist.id)
        // Keep the existing summary argument names so restored QQ search entries still open.
        if (fromSearch) {
            return "$route?qqTitle=${Uri.encode(playlist.name)}&qqCreator=${Uri.encode(playlist.creatorName)}" +
                "&qqCover=${Uri.encode(playlist.artworkUrl)}&qqCount=${playlist.trackCount}"
        }
        if (playlist.source == MusicSource.QQ) {
            return playlist.platformData["qq_owner"]?.let { "$route?qqOwner=${Uri.encode(it)}" } ?: route
        }
        if (playlist.source != MusicSource.QISHUI) return route
        val owner = playlist.platformData[QISHUI_DIRECTORY_OWNER] ?: return route
        val generation = playlist.platformData[QISHUI_DIRECTORY_GENERATION] ?: return route
        return "$route?qishuiOwner=${Uri.encode(owner)}&qishuiGeneration=${Uri.encode(generation)}"
    }
    fun daily(source: MusicSource) = "daily/${source.name}"
    fun recommendation(source: MusicSource, collection: String) = "daily/${source.name}/$collection"
}

private val DailyRecommendationPageRoutes = setOf(Routes.DAILY_PATTERN, Routes.DAILY_COLLECTION_PATTERN)

private val SourceCardPageRoutes = setOf(
    Routes.LIBRARY, Routes.LOCAL_LIBRARY_DETAIL, Routes.SETTINGS, Routes.DAILY_PATTERN, Routes.DAILY_COLLECTION_PATTERN, Routes.LISTENING_HISTORY,
    Routes.DOWNLOADS, Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
)
private val SourceExpandedPageRoutes = SourceCardPageRoutes + setOf(
    CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN, Routes.IMMERSIVE,
)
private val SharedCoverBackgroundRoutes = setOf(
    Routes.LIBRARY, Routes.LOCAL_LIBRARY_DETAIL, Routes.SETTINGS, Routes.SEARCH, Routes.LISTENING_HISTORY, Routes.DOWNLOADS,
    Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
    CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN,
)
private val CustomBackgroundPageRoutes = setOf(
    Routes.ROOT, Routes.SETTINGS, Routes.DAILY_PATTERN, Routes.DAILY_COLLECTION_PATTERN,
    Routes.LISTENING_HISTORY, Routes.DOWNLOADS,
    CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN,
    Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
)

internal fun usesCoverAmbientRoute(route: String?): Boolean = route in setOf(
    Routes.ROOT, Routes.LIBRARY, Routes.LOCAL_LIBRARY_DETAIL, Routes.SETTINGS, Routes.SEARCH, Routes.PLAYER, Routes.IMMERSIVE, Routes.DAILY_PATTERN, Routes.DAILY_COLLECTION_PATTERN, Routes.LISTENING_HISTORY, Routes.DOWNLOADS,
    Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
    CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN, CatalogRoutes.SONG_PATTERN,
)

private val PlaybackDockHorizontalPadding = 20.dp

/** The Mini has one stable dock; the queue remains anchored above it. */
internal const val MINI_PLAYER_QUEUE_ANCHOR_GAP_DP = 80

internal fun miniPlayerBottomPaddingTargetDp(): Int = 14

/** Keeps global player chrome hidden until the exiting full-screen player is no longer visible. */
internal fun shouldShowMiniPlayer(
    currentRoute: String?,
    visibleRoutes: List<String?>,
    playerRoute: String,
): Boolean = currentRoute != null &&
    currentRoute != playerRoute &&
    visibleRoutes.none { it == playerRoute }

/** A popped page stays visible until its exit finishes. Keep the same Full in its
 * destination underlay until then, rather than lifting it above that departing page.
 * Stack indices also cover the first pop frame before currentBackStack catches up. */
internal fun shouldKeepCurrentPlayerInNavigation(
    currentOwner: String,
    visibleOwners: List<String>,
    backStackOwners: List<String>,
): Boolean {
    val currentIndex = backStackOwners.indexOf(currentOwner)
    return visibleOwners.any { owner ->
        if (owner == currentOwner) false
        else backStackOwners.indexOf(owner).let { it < 0 || it > currentIndex }
    }
}

private enum class PlayerSurfaceHost { NAVIGATION, FLOATING, PARKED }

/** A retained full player is the backdrop for its immersive launch, never the Home bar. */
internal fun shouldRenderHomeBarDuringImmersive(immersiveVisible: Boolean, fromPlayer: Boolean, uncovered: Boolean): Boolean =
    !immersiveVisible || (!fromPlayer && uncovered)

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun AppRoot(
    measureHomeStartup: Boolean = true,
    motionSettingsReady: Boolean = true,
    debugRoute: String? = null,
    debugRouteToken: Int = 0,
    debugSkipOnboarding: Boolean = false,
) {
    // The saved material configuration remains the rendering source after removal of its editor UI.
    val glassViewModel: com.songguomusic.app.ui.glass.GlassTuningViewModel = hiltViewModel()
    val glassState by glassViewModel.state.collectAsStateWithLifecycle()
    val surfaceSource = remember { SurfaceSource() }
    var settingsPopupVisible by rememberSaveable { mutableStateOf(false) }
    CompositionLocalProvider(
        com.songguomusic.app.ui.glass.LocalGlassConfiguration provides glassState.configuration,
        LocalSurfaceSource provides surfaceSource,
    ) {
        com.songguomusic.app.ui.components.GlassMaterialTheme {
            com.songguomusic.app.ui.motion.ProvideSharedDecorativeClock {
                Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    com.songguomusic.app.ui.screens.home.RetainedDailyCdSceneHost {
                        com.songguomusic.app.visual.emily.RetainedEmilySceneHost {
                            AppRootContent(
                                measureHomeStartup = measureHomeStartup,
                                motionSettingsReady = motionSettingsReady,
                                surfaceSource = surfaceSource,
                                settingsPopupVisible = settingsPopupVisible,
                                onSettingsVisibilityChanged = { settingsPopupVisible = it },
                                debugRoute = debugRoute,
                                debugRouteToken = debugRouteToken,
                                debugSkipOnboarding = debugSkipOnboarding,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Unit return is deliberate: this reader needs its own restartable composition scope. */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun UpdateCommentsBodyRasterPolicy(
    backdrop: com.songguomusic.app.ui.components.CoverBackdrop?,
    output: androidx.compose.runtime.MutableState<Boolean>,
    commentsRequest: androidx.compose.runtime.State<Boolean>,
    commentsEnvironmentEligible: Boolean,
    idleRootBodyEligible: Boolean = false,
    rootBodyActivity: com.songguomusic.app.ui.components.RootBodyActivityTracker? = null,
) {
    val enabled = (commentsEnvironmentEligible && commentsRequest.value) || idleRootBodyEligible
    // Publish after a successful apply; the caller never reads this State during composition.
    SideEffect {
        output.value = enabled
        rootBodyActivity?.rootBodyRasterized = enabled
    }
    // Release immediately on close/focus/lifecycle/route changes, without waiting for source draw.
    DisposableEffect(backdrop, enabled) {
        if (!enabled) backdrop?.layer?.let {
            if (it.compositingStrategy != LayerCompositingStrategy.Auto)
                it.compositingStrategy = LayerCompositingStrategy.Auto
        }
        onDispose {
            backdrop?.layer?.let {
                if (it.compositingStrategy != LayerCompositingStrategy.Auto)
                    it.compositingStrategy = LayerCompositingStrategy.Auto
            }
        }
    }
}

/** Unit return keeps the system-bar page subscription in this small restartable scope. */
@Composable
private fun UpdateTopLevelPagerSystemBars(
    currentRoute: String?,
    topLevelPagerState: androidx.compose.foundation.pager.PagerState,
    chromeView: android.view.View,
) {
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    LaunchedEffect(currentRoute, topLevelPagerState.settledPage, configuration) {
        androidx.compose.runtime.withFrameNanos { }
        val darkBackground = usesCoverAmbientRoute(currentRoute)
        androidx.core.view.ViewCompat.getWindowInsetsController(chromeView)?.let {
            it.isAppearanceLightStatusBars = !darkBackground
            it.isAppearanceLightNavigationBars = !darkBackground
        }
    }
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun AppRootContent(measureHomeStartup: Boolean, motionSettingsReady: Boolean, surfaceSource: SurfaceSource,
    settingsPopupVisible: Boolean,
    onSettingsVisibilityChanged: (Boolean) -> Unit,
    debugRoute: String? = null,
    debugRouteToken: Int = 0,
    debugSkipOnboarding: Boolean = false) {
    val motion = LocalSongMotion.current
    val downloadFlowViewModel: SongDownloadFlowViewModel = hiltViewModel()
    var debugSettingsCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    var debugSettingsCategoryToken by remember { mutableStateOf(0) }
    var debugOpenDedicatedLoginToken by remember { mutableStateOf(0) }
    var debugDedicatedAction by remember { mutableStateOf<DedicatedDebugAction?>(null) }
    var debugDedicatedActionToken by remember { mutableStateOf(0) }
    val navController = rememberNavController()
    val queueBackDispatcherOwner = checkNotNull(androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current)
    val queueNavigationEventDispatcherOwner = checkNotNull(
        androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner.current,
    )
    val appScope = rememberCoroutineScope()
    val archiveRetention = remember(appScope) { RootArchiveRetention(appScope) }
    val topLevelPagerState = rememberPagerState(initialPage = 0) { SongChromeDestination.entries.size }
    val topLevelPagerDragged = topLevelPagerState.interactionSource.collectIsDraggedAsState()
    val archiveWasComposed = remember(topLevelPagerState) { mutableStateOf(false) }
    val rootScrollAtTop = remember { mutableStateMapOf(0 to true, 1 to true, 2 to true, 3 to true) }
    val chromeSceneSerial = remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    val chromeSceneRevision = remember(topLevelPagerState) {
        derivedStateOf {
            (chromeSceneSerial.longValue shl 32) xor
                (topLevelPagerState.currentPage.toLong() shl 60) xor
                (topLevelPagerState.currentPageOffsetFraction.toRawBits().toLong() and 0xffffffffL)
        }
    }
    val chromeScrollMotion = rememberSongChromeScrollMotion(
        resetKey = topLevelPagerState.settledPage,
        atTop = { rootScrollAtTop[topLevelPagerState.settledPage] != false },
        reducedMotion = !motion.animationsEnabled,
        onSceneMotion = { chromeSceneSerial.longValue++ },
    )
    val pagerTapRecovery = remember { com.songguomusic.app.ui.motion.PagerTapRecoveryController() }
    val pagerPageRequests = remember { com.songguomusic.app.ui.motion.RootPagerPageRequestCoordinator() }
    DisposableEffect(pagerPageRequests) { onDispose { pagerPageRequests.interrupt() } }
    val rootCardHost = rememberGlassDialogSiblingOverlayHost()?.takeIf {
        android.os.Build.VERSION.SDK_INT >= 33 && it.canAttach()
    }
    val rootCardState = rememberRootAccountSettingsState()
    val homeBackdropExposed by remember(topLevelPagerState) {
        derivedStateOf(structuralEqualityPolicy()) {
            isPagerPageExposed(
                page = 0,
                currentPage = topLevelPagerState.currentPage,
                targetPage = topLevelPagerState.targetPage,
                currentPageOffsetFraction = topLevelPagerState.currentPageOffsetFraction,
            )
        }
    }
    val libraryPagerExposed by remember(topLevelPagerState) {
        derivedStateOf(structuralEqualityPolicy()) {
            isPagerPageExposed(
                page = 1,
                currentPage = topLevelPagerState.currentPage,
                targetPage = topLevelPagerState.targetPage,
                currentPageOffsetFraction = topLevelPagerState.currentPageOffsetFraction,
            )
        }
    }
    val archivePagerExposed by remember(topLevelPagerState) {
        derivedStateOf(structuralEqualityPolicy()) {
            isPagerPageExposed(2, topLevelPagerState.currentPage, topLevelPagerState.targetPage,
                topLevelPagerState.currentPageOffsetFraction)
        }
    }
    val immersiveViewModel: com.songguomusic.app.ui.screens.immersive.ImmersiveViewModel = hiltViewModel()
    val immersivePlaybackViewModel: com.songguomusic.app.ui.screens.player.NowPlayingViewModel = hiltViewModel()
    val immersiveSaveableState = rememberSaveableStateHolder()
    var immersiveOrigin by remember { mutableStateOf<Offset?>(null) }
    var immersiveOriginAnchor by remember { mutableStateOf<SurfaceAnchor?>(null) }
    var immersivePlayerOpener by remember { mutableStateOf<Pair<String, PlayerSurfaceSession>?>(null) }
    val immersivePlaybackBarLink = remember { ImmersivePlaybackBarLink() }
    // Only an inline stage bar needs a dedicated stage-only producer. The
    // external Home-linked bar already samples Root's chrome-free scene.
    val immersiveStageBackdrops = remember { mutableStateMapOf<String, CoverBackdrop>() }
    val homePlaybackBarAnchorRef = remember { arrayOfNulls<SurfaceAnchor>(1) }
    val homePlaybackArtworkRef = remember { arrayOfNulls<Rect>(1) }
    // A covered entry is recomposed when it returns. Its opener belongs to that
    // actual entry, never to the last catalog click made in a child destination.
    val catalogOriginAnchors = remember { mutableStateMapOf<String, SurfaceAnchor?>() }
    val catalogOriginPages = remember { mutableStateMapOf<String, Int>() }
    // Full and picker sources retain their existing page-local Mini handoff.
    val catalogLocalMiniOwners = remember { mutableStateMapOf<String, Boolean>() }
    val catalogSongReturnTargets = remember { mutableStateMapOf<String, () -> SurfaceAnchor?>() }
    val catalogReturnPlaylistOwners = remember { mutableStateMapOf<String, String>() }
    val catalogMenuHandoffs = remember { mutableStateMapOf<String, com.songguomusic.app.ui.motion.SurfaceHandoff>() }
    val catalogPickerPageHandoffs = remember { mutableStateMapOf<String, GlassDialogPageHandoff>() }
    var immersiveCatalogBar by remember { mutableStateOf<ImmersiveCatalogBarHandoff?>(null) }
    val immersiveBarSlots = remember { mutableMapOf<String, @Composable (@Composable () -> Unit) -> Unit>() }
    LaunchedEffect(immersiveCatalogBar) {
        val transfer = immersiveCatalogBar ?: return@LaunchedEffect
        val prepared = kotlinx.coroutines.withTimeoutOrNull(600) {
            snapshotFlow { transfer.ready }.first { it }
        } == true
        // Missing live geometry must not keep a real catalog page waiting forever.
        if (!prepared && immersiveCatalogBar === transfer) immersiveCatalogBar = null
    }
    var immersiveReturnKey by rememberSaveable { mutableStateOf("immersive:home") }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val visibleEntries by navController.visibleEntries.collectAsStateWithLifecycle()
    val allEntries by navController.currentBackStack.collectAsStateWithLifecycle()
    LaunchedEffect(allEntries, visibleEntries) {
        val retainedOwners = (allEntries + visibleEntries).map { it.id }.toSet()
        immersiveCatalogBar?.let { transfer ->
            if (transfer.sourceOwner !in retainedOwners || transfer.destinationOwner?.let { it !in retainedOwners } == true)
                immersiveCatalogBar = null
        }
        immersiveBarSlots.keys.filter { it !in retainedOwners }.toList().forEach(immersiveBarSlots::remove)
        immersiveStageBackdrops.keys.filter { it !in retainedOwners }.forEach(immersiveStageBackdrops::remove)
        catalogPickerPageHandoffs.keys.filter { it !in retainedOwners }.forEach(catalogPickerPageHandoffs::remove)
        catalogOriginAnchors.keys.filter { it !in retainedOwners }.forEach(catalogOriginAnchors::remove)
        catalogOriginPages.keys.filter { it !in retainedOwners }.forEach(catalogOriginPages::remove)
        catalogLocalMiniOwners.keys.filter { it !in retainedOwners }.forEach(catalogLocalMiniOwners::remove)
        catalogSongReturnTargets.keys.filter { it !in retainedOwners }.forEach(catalogSongReturnTargets::remove)
        catalogReturnPlaylistOwners.keys.filter { it !in retainedOwners }.forEach(catalogReturnPlaylistOwners::remove)
        catalogMenuHandoffs.keys.filter { it !in retainedOwners }.forEach { owner ->
            val handoff = catalogMenuHandoffs.remove(owner)
            if (handoff?.retainForReturn == true && !handoff.completed &&
                navController.currentBackStackEntry?.id == handoff.retainedOwner) handoff.finishReturn()
            else handoff?.complete()
        }
    }
    val pageBackGesture = remember { PageBackGesture() }
    val rootEntry = allEntries.firstOrNull { it.destination.route == Routes.ROOT }
    val rootLifecycleState = rootEntry?.lifecycle?.currentStateAsState()?.value
    val rootProjectionVisible = remember { mutableStateMapOf<String, Boolean>() }
    // A canceled predictive preview can leave a CREATED Root in visibleEntries after its
    // actual projection disappears. Record only for a live visible projection, a STARTED
    // prepared entry, or an active local mid-entry predictive-back preview.
    val rootInNavigation = rootEntry == null || rootProjectionVisible[rootEntry.id] == true ||
        rootLifecycleState?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) == true ||
        pageBackGesture.localPreviewActive
    val rootBodyState = rememberSaveableStateHolder()
    val rootBodyOwners = remember { mutableSetOf<String>() }
    val rootSceneLayer = rememberGraphicsLayer()
    val rootSceneFrames = remember(rootSceneLayer) { RecordedSceneFrames() }
    val currentRoute = backStackEntry?.destination?.route
    // A stable Root must be painted by its real layout, not only by a sibling's
    // replay of a GPU display list. HWUI can discard that list while the producer
    // stays clean; replay's lazy rebuild then has no live ContentDrawScope.
    // Keep the original projection only while NavHost owns an actual transition.
    // A committed pop may keep Immersive painted after it has left the stack.
    // Input may return then; drawing/projection still keeps its original rules.
    val committedImmersiveReturnToRoot = rootEntry != null && backStackEntry?.id == rootEntry.id &&
        currentRoute == Routes.ROOT &&
        rootLifecycleState?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) == true &&
        visibleEntries.any { it.destination.route == Routes.IMMERSIVE && allEntries.none { live -> live.id == it.id } } &&
        visibleEntries.filter { it.id != rootEntry.id }.all { retiring ->
            retiring.destination.route == Routes.IMMERSIVE && allEntries.none { it.id == retiring.id }
        }
    val committedDailyReturnToRoot = rootEntry != null && backStackEntry?.id == rootEntry.id &&
        currentRoute == Routes.ROOT &&
        rootLifecycleState?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) == true &&
        visibleEntries.any { it.destination.route in DailyRecommendationPageRoutes &&
            allEntries.none { live -> live.id == it.id } } &&
        visibleEntries.filter { it.id != rootEntry.id }.all { retiring ->
            retiring.destination.route in DailyRecommendationPageRoutes &&
                allEntries.none { it.id == retiring.id }
        }
    val committedOrdinaryReturnToRoot = rootEntry != null && backStackEntry?.id == rootEntry.id &&
        currentRoute == Routes.ROOT &&
        rootLifecycleState?.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) == true &&
        visibleEntries.any { it.id != rootEntry.id && allEntries.none { live -> live.id == it.id } } &&
        visibleEntries.filter { it.id != rootEntry.id }.all { retiring ->
            retiring.destination.route != Routes.PLAYER && retiring.destination.route != Routes.IMMERSIVE &&
                allEntries.none { it.id == retiring.id }
        }
    val committedPageReturnToRoot = committedImmersiveReturnToRoot || committedDailyReturnToRoot ||
        committedOrdinaryReturnToRoot
    val rootInputReady = rootEntry != null && backStackEntry?.id == rootEntry.id &&
        currentRoute == Routes.ROOT && (rootLifecycleState == androidx.lifecycle.Lifecycle.State.RESUMED ||
            committedPageReturnToRoot)
    val rootDirectDraw = rootEntry != null && currentRoute == Routes.ROOT &&
        rootLifecycleState == androidx.lifecycle.Lifecycle.State.RESUMED &&
        visibleEntries.none { it.id != rootEntry.id }
    val playerSessions = rememberSaveable(saver = listSaver(
        save = { sessions: androidx.compose.runtime.snapshots.SnapshotStateMap<String, PlayerSurfaceSession> -> sessions.keys.toList() },
        restore = { keys -> mutableStateMapOf<String, PlayerSurfaceSession>().apply {
            keys.forEach { key -> put(key, PlayerSurfaceSession(null).apply {
                finish(beginSettle(), 1f) { }
            }) }
        } },
    )) { mutableStateMapOf<String, PlayerSurfaceSession>() }
    val playerSaveableState = rememberSaveableStateHolder()
    // A Full changes drawing parents when its owner becomes the retained source of a
    // catalog page. Keep its remembered artwork/measurements through that same-frame move.
    // Pass the current renderer as input so route, song and close callbacks never freeze.
    val playerSurfaceSlots = remember {
        mutableMapOf<String, @Composable (@Composable () -> Unit) -> Unit>()
    }
    // Count actual composed navigation projections; the visible-entry flow can
    // lag them when a source is prepared for predictive or committed Back.
    val navigationPlayerHosts = remember { mutableStateMapOf<String, Int>() }
    val songPlayerOrigins = remember { SongPlayerOrigins() }
    var pendingSongPlayerOpen by remember { mutableStateOf<SongPlayerLaunch?>(null) }
    val miniCoverSources = remember { mutableStateMapOf<String, PlayerCoverSource>() }
    val immersiveCoverSources = remember { mutableStateMapOf<String, PlayerCoverSource>() }
    val playerHostOrigins = remember { mutableStateMapOf<String, Offset>() }
    var playerLyricsSelected by rememberSaveable { mutableStateOf(false) }
    fun closePlayerSession(owner: String) {
        playerSessions.remove(owner)?.dispose()
        playerSurfaceSlots.remove(owner)
        miniCoverSources.remove(owner)
        immersiveCoverSources.remove(owner)
        playerHostOrigins.remove(owner)
        playerSaveableState.removeState(owner)
    }
    LaunchedEffect(motion) {
        // A rate change retimes autonomous Full motion, preserving its original completion.
        // Copy first: an Off close can remove its owner from this map synchronously.
        playerSessions.values.toList().forEach { it.updateMotionPolicy(motion) }
    }
    val playerOwner = backStackEntry?.id ?: "root"
    LaunchedEffect(playerOwner) {
        pendingSongPlayerOpen = null
        songPlayerOrigins.cancelPending()
    }
    val playerSession = playerSessions[playerOwner]?.takeIf { it.present }
    // Full has its own foreground host. Other current-page compact cards use
    // the root host so they draw in front of the live playback and tab bars.
    val nextForegroundMenuOwner = backStackEntry?.id?.takeIf { playerSession == null }
    SideEffect { surfaceSource.inlineMenus.foregroundOwner = nextForegroundMenuOwner }
    // The host and the registry filter must switch in the same composition.
    val foregroundMenuOwner = surfaceSource.inlineMenus.foregroundOwner
    // Navigation's current-owner and visible-entry flows may update on different
    // frames. A retained More-menu destination is authoritative until its real
    // departing page finishes; never lift Full above that still-travelling page.
    val retainedCatalogPlayerUnderlay = catalogMenuHandoffs.values.any { handoff ->
        handoff.retainForReturn && !handoff.completed && handoff.retainedOwner == playerOwner
    } || catalogPickerPageHandoffs.values.any { handoff ->
        handoff.sourceOwner == playerOwner && playerSession != null
    }
    val currentPlayerInsideNavigation = retainedCatalogPlayerUnderlay || shouldKeepCurrentPlayerInNavigation(
        currentOwner = playerOwner,
        visibleOwners = visibleEntries.map { it.id },
        backStackOwners = allEntries.map { it.id },
    )
    val currentPlayerOwner by rememberUpdatedState(playerOwner)
    val currentPlayerInNavigation by rememberUpdatedState(currentPlayerInsideNavigation)
    // All three render sites read the same current decision. The movable player
    // can move directly in the same composition, without a release/claim gap.
    fun playerSurfaceHost(owner: String): PlayerSurfaceHost = when {
        owner == currentPlayerOwner && currentPlayerInNavigation -> PlayerSurfaceHost.NAVIGATION
        owner == currentPlayerOwner -> PlayerSurfaceHost.FLOATING
        (navigationPlayerHosts[owner] ?: 0) > 0 -> PlayerSurfaceHost.NAVIGATION
        else -> PlayerSurfaceHost.PARKED
    }
    var miniSourceCardBounds by remember { mutableStateOf<Rect?>(null) }
    var immersiveSourceCardBounds by remember { mutableStateOf<Rect?>(null) }
    var playerHostSize by remember { mutableStateOf(IntSize.Zero) }
    DisposableEffect(Unit) {
        onDispose { playerSessions.values.forEach { it.dispose() } }
    }
    LaunchedEffect(allEntries, visibleEntries) {
        if (allEntries.isNotEmpty()) {
            val liveOwners = allEntries.map { it.id }.toSet()
            // An already-closing Full can outlive a pop long enough to finish
            // its actual exit on the still-visible retiring destination.
            val playerOwners = liveOwners + visibleEntries.map { it.id }.filter { owner ->
                playerSessions[owner]?.inputRetiring == true
            }
            rootProjectionVisible.keys.toList().filter { it !in liveOwners }.forEach { rootProjectionVisible.remove(it) }
            rootBodyOwners.toList().filter { it !in liveOwners }.forEach { owner ->
                rootBodyOwners.remove(owner)
                rootBodyState.removeState(owner)
            }
            miniCoverSources.keys.toList().filter { it !in playerOwners }.forEach { miniCoverSources.remove(it) }
            immersiveCoverSources.keys.toList().filter { it !in playerOwners }.forEach { immersiveCoverSources.remove(it) }
            playerSessions.keys.toList().filter { it !in playerOwners }.forEach { owner ->
                closePlayerSession(owner)
            }
        }
    }

    val playerViewModel: PlayerViewModel = hiltViewModel()
    val updateViewModel: UpdateViewModel = hiltViewModel()
    val statementViewModel: AppStatementViewModel = hiltViewModel()
    val onboardingGuideViewModel: OnboardingGuideViewModel = hiltViewModel()
    val uiBackgroundViewModel: UiBackgroundViewModel = hiltViewModel()
    val customBackgroundUri by uiBackgroundViewModel.image.collectAsStateWithLifecycle()
    var customPageViewport by remember { mutableStateOf(IntSize.Zero) }
    val customPageBackground = rememberPreparedCustomPageBackground(customBackgroundUri, customPageViewport)
    val song by playerViewModel.song.collectAsStateWithLifecycle()
    val (transportSongKey, transportArtworkUri) = remember(song) { song?.stableKey to song?.albumArtUri?.toString() }
    val sessionMetadataReady by playerViewModel.sessionMetadataReady.collectAsStateWithLifecycle()
    var homeContentReady by remember { mutableStateOf(false) }
    val topLevelSearchViewModel: com.songguomusic.app.ui.screens.search.SearchViewModel = hiltViewModel()
    var homeSearchActive by remember { mutableStateOf(false) }
    var homeModuleTrayVisible by remember { mutableStateOf(false) }
    var homeAccountsActive by remember { mutableStateOf(false) }
    var rootAccountsVisible by remember { mutableStateOf(false) }
    var legacyAccountPanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    var sourceLoginRequest by remember { mutableStateOf<String?>(null) }
    var rootCardOpenedOwner by remember { mutableStateOf<String?>(null) }
    val rootAccountViewModel: com.songguomusic.app.ui.screens.mine.MineViewModel? = rootEntry?.let { hiltViewModel(viewModelStoreOwner = it) }
    val appLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val appLifecycleState = appLifecycle.currentStateAsState().value
    val topEntryLifecycleState = backStackEntry?.lifecycle?.currentStateAsState()?.value
    val topEntrySettling = motion.animationsEnabled &&
        appLifecycleState == androidx.lifecycle.Lifecycle.State.RESUMED &&
        currentRoute != null &&
        currentRoute != Routes.ROOT &&
        currentRoute != Routes.PLAYER &&
        topEntryLifecycleState != androidx.lifecycle.Lifecycle.State.RESUMED
    DisposableEffect(pageBackGesture, topEntrySettling) {
        if (topEntrySettling) {
            pageBackGesture.entryInFlightCount++
            onDispose { pageBackGesture.entryInFlightCount = (pageBackGesture.entryInFlightCount - 1).coerceAtLeast(0) }
        } else {
            onDispose { }
        }
    }
    LaunchedEffect(appLifecycle, rootAccountViewModel) {
        rootAccountViewModel?.let { accountModel ->
            appLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                accountModel.maintainKugouConceptBenefitInForeground()
            }
        }
    }
    val browsingSourceSelection = rootAccountViewModel?.browsingSourceSelection?.collectAsStateWithLifecycle()
        ?.value?.selection
    val browsingBuiltin = browsingBuiltinSource(browsingSourceSelection)
    val browsingPlugin = rootAccountViewModel?.activePluginSource?.collectAsStateWithLifecycle()?.value
        ?.takeIf { browsingSourceSelection == "plugin:${it.id}" }
    val browsingSourceName = browsingBuiltin?.displayName ?: browsingPlugin?.name
    val browsingAvatarUrl = when (browsingBuiltin) {
        MusicSource.NETEASE -> rootAccountViewModel?.neteaseSession?.collectAsStateWithLifecycle()?.value?.profile?.avatarUrl
        MusicSource.QQ -> rootAccountViewModel?.qqSession?.collectAsStateWithLifecycle()?.value
            ?.takeIf { it.loggedIn }?.avatarUrl
        MusicSource.KUGOU -> rootAccountViewModel?.kugouSession?.collectAsStateWithLifecycle()?.value
            ?.takeIf { it.loggedIn }?.avatarUrl
        MusicSource.QISHUI -> rootAccountViewModel?.qishuiSession?.collectAsStateWithLifecycle()?.value
            ?.takeIf { it.loggedIn }?.avatarUrl
        MusicSource.BODIAN -> rootAccountViewModel?.bodianSession?.collectAsStateWithLifecycle()?.value
            ?.takeIf { it.loggedIn }?.avatarUrl
        else -> browsingPlugin?.avatarUrl
    }
    LaunchedEffect(rootAccountsVisible, rootCardState.present,
        rootCardState.target, rootCardState.closing) {
        homeAccountsActive = if (rootCardHost != null && rootCardState.present)
            rootCardState.target == RootCardTarget.ACCOUNT && !rootCardState.closing
        else rootAccountsVisible
    }
    val accountOwnsInput = if (rootCardHost != null)
        rootCardState.present && rootCardState.target == RootCardTarget.ACCOUNT && !rootCardState.closing
    else homeAccountsActive
    var librarySearchActive by remember { mutableStateOf(false) }
    var immersiveInteractionActive by remember { mutableStateOf(false) }
    var settledMiniArtwork by remember { mutableStateOf<Uri?>(null) }
    val startupReady = homeContentReady && sessionMetadataReady &&
        (song?.albumArtUri == null || song?.albumArtUri == settledMiniArtwork)
    // Eligibility is fixed for this Activity: restored player/detail pages have a different
    // content contract. Do not register a Home reporter there or fake readiness on navigation.
    val isPlayingState = playerViewModel.isPlaying.collectAsStateWithLifecycle()
    val miniPlayPauseShowsPause = playerViewModel.miniPlayPauseShowsPause.collectAsStateWithLifecycle()
    // Keep rapidly changing progress as State until the MiniPlayer's draw phase. Reading it
    // here invalidates the navigation/home host for a change to a 1.5 dp progress indicator.
    val positionMs = playerViewModel.positionMs.collectAsStateWithLifecycle()
    val durationMs = playerViewModel.durationMs.collectAsStateWithLifecycle()
    val paletteColors by playerViewModel.paletteColors.collectAsStateWithLifecycle()
    val queueState = playerViewModel.queue.collectAsStateWithLifecycle()
    val currentQueuePositionState = playerViewModel.currentQueuePosition.collectAsStateWithLifecycle()
    PrefetchPlaybackNeighbors(
        neighborsFlow = playerViewModel.playbackPrefetchNeighbors,
        countFlow = playerViewModel.neighborPrefetchCount,
        qualitySwitchingFlow = playerViewModel.qualitySwitching,
        sessionMetadataReady = sessionMetadataReady,
        prefetchAudio = playerViewModel::prefetchNeighborAudio,
        prefetchLyrics = playerViewModel::prefetchNeighborLyrics,
    )
    val favoriteFrameState = playerViewModel.favoriteFrame.collectAsStateWithLifecycle()
    val miniBarColor = remember(paletteColors) { deriveBarColor(paletteColors) }

    val isTopLevelRoute = currentRoute == Routes.ROOT
    val ordinaryBoundary = rootEntry?.let { root ->
        allEntries.dropWhile { it.id != root.id }.drop(1).firstOrNull {
            it.destination.route != null && it.destination.route !in setOf(Routes.PLAYER, Routes.IMMERSIVE, Routes.SETTINGS)
        }
    }
    var retainedChromeBoundary by remember { mutableStateOf<String?>(null) }
    val chromeBoundaryOwner = ordinaryBoundary?.id ?: retainedChromeBoundary?.takeIf { old ->
        visibleEntries.any { it.id == old }
    }
    val currentChromeBoundary by rememberUpdatedState(chromeBoundaryOwner)
    val routeChromeMotion = rememberSongChromeRouteMotion(initialRoot = isTopLevelRoute)
    // The retiring modifier reads its gate during composition too. Observe only
    // the gate crossing here; geometry continues reading the full live progress.
    val routeChromeInputHidden by remember(routeChromeMotion) {
        derivedStateOf(structuralEqualityPolicy()) { routeChromeMotion.value() <= .04f }
    }
    SideEffect {
        retainedChromeBoundary = chromeBoundaryOwner
        if (currentRoute != null) routeChromeMotion.updateTarget(chromeBoundaryOwner, ordinaryBoundary == null &&
            (isTopLevelRoute || currentRoute in setOf(Routes.PLAYER, Routes.IMMERSIVE)))
    }
    val liveMiniCover = remember { arrayOfNulls<PlayerCoverSource>(1) }
    val publishedMiniOwner = remember { arrayOfNulls<String>(1) }
    // A retained/previewed previous destination may own a full player, but it must not hide
    // the current catalog's chrome after a cancelled predictive back.
    val playerTransitionVisible = playerSession != null || currentRoute == Routes.PLAYER ||
        visibleEntries.any { it.destination.route == Routes.PLAYER }
    val homeChromeSettled by remember(topLevelPagerState) {
        derivedStateOf {
            topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal &&
                !topLevelPagerState.isScrollInProgress && topLevelPagerState.currentPageOffsetFraction == 0f
        }
    }
    val reuseRootChromeMapping: () -> Boolean = {
        rootDirectDraw && homeChromeSettled && !playerTransitionVisible
    }
    // Keep the Full drawing through its close, but return new input as soon as
    // the close is committed. A preview or a held drag still owns input.
    val playerOwnsInput = playerSession?.let { !it.inputRetiring } ?:
        (currentRoute == Routes.PLAYER || visibleEntries.any { it.destination.route == Routes.PLAYER })
    fun dockAccountHaloOpacity(): Float = when {
        !isTopLevelRoute || playerOwnsInput || rootEntry == null ||
            homeSearchActive || librarySearchActive || homeModuleTrayVisible -> 0f
        rootCardHost != null -> 1f
        else -> 1f - referenceCardSmoothPhase(legacyAccountPanel?.visualProgress ?: 0f, .015f, .30f)
    }
    val accountHaloPhase = rememberAccountHaloPhase {
        dockAccountHaloOpacity() > .001f && (!rootCardState.present ||
            rootCardState.pose?.let(::accountHaloCarrierOpacity)?.let { it > .001f } != false)
    }
    // Legacy route-only transitions have no session progress to follow. Their
    // fallback must stay at zero during a real session, including its last frame.
    val legacyPlayerPresence by animateFloatAsState(
        targetValue = if (playerTransitionVisible && playerSession == null) 1f else 0f,
        animationSpec = motion.surface(), label = "legacyPlayerChromePresence")
    val showMiniPlayer = shouldShowMiniPlayer(
        currentRoute = currentRoute,
        visibleRoutes = visibleEntries.map { it.destination.route },
        playerRoute = Routes.PLAYER,
    )
    val catalogOwnsPlaybackBar = currentRoute in listOf(
        CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN)
    val immersivePlayerVisible = currentRoute == Routes.IMMERSIVE
    val immersiveRouteVisible = immersivePlayerVisible || visibleEntries.any { it.destination.route == Routes.IMMERSIVE }
    // Live source geometry changes during chrome travel. Root only observes whether
    // that source exists; its per-frame bounds belong to the local projection reads.
    val homeBarSourceAvailable by remember(immersivePlaybackBarLink) {
        derivedStateOf(structuralEqualityPolicy()) { immersivePlaybackBarLink.source?.visual?.available == true }
    }
    val linkedHomeImmersiveBar = immersiveRouteVisible && immersiveReturnKey == "immersive:home" &&
        homeBarSourceAvailable
    // The NavHost can drop its destination composition on lock while the root chrome
    // remains attached. Keep the settled entry across STOP, never across a different id.
    val topImmersiveId = backStackEntry?.id?.takeIf { immersivePlayerVisible }
    var presentedImmersiveId by rememberSaveable { mutableStateOf<String?>(null) }
    val topResumed = topEntryLifecycleState == androidx.lifecycle.Lifecycle.State.RESUMED
    if (topImmersiveId != null && topResumed) SideEffect { presentedImmersiveId = topImmersiveId }
    val immersiveOwnsBottom = immersiveOwnsBottomBar(
        topImmersiveId, presentedImmersiveId, topResumed,
        returning = pageBackGesture.dragging || pageBackGesture.localPreviewActive,
        catalogHandoff = immersiveCatalogBar != null,
    )
    val settledBarOwner by rememberUpdatedState(topImmersiveId.takeIf { immersiveOwnsBottom })
    val immersiveScenePresence = remember { mutableStateOf(0f) }
    val immersiveSceneOwner = topImmersiveId ?: (allEntries.lastOrNull { it.destination.route == Routes.IMMERSIVE }
        ?: visibleEntries.lastOrNull { it.destination.route == Routes.IMMERSIVE })?.id
    val currentImmersiveSceneOwner by rememberUpdatedState(immersiveSceneOwner)
    LaunchedEffect(immersiveSceneOwner) { if (immersiveSceneOwner == null) immersiveScenePresence.value = 0f }
    val homeMiniInputAvailable = !immersiveRouteVisible || committedImmersiveReturnToRoot ||
        immersiveCatalogBar?.let { it.destinationOwner != null && playerOwner != it.sourceOwner } == true
    val immersiveCardProgress = if (immersivePlayerVisible) 1f else 0f
    val homeBarUncovered by remember { androidx.compose.runtime.derivedStateOf { immersiveScenePresence.value < 1f } }
    // Apply after the immersive child's restoration, so page switches cannot leave dark icons
    // on the new dark Home/Library background. Secondary routes keep their existing light chrome.
    val chromeView = androidx.compose.ui.platform.LocalView.current
    UpdateTopLevelPagerSystemBars(currentRoute, topLevelPagerState, chromeView)
    val currentImmersiveCardProgress by rememberUpdatedState(immersiveCardProgress)
    var immersivePlayerHeight by remember { mutableStateOf(136.dp) }
    val immersivePlayerLift = 16.dp
    val immersivePlayerExtra = (immersivePlayerHeight - 72.dp).coerceAtLeast(0.dp) + immersivePlayerLift
    val miniPlayerBottomPadding = miniPlayerBottomPaddingTargetDp().dp
    val topLevelContentBottomPadding = 176.dp
    val homeMiniHeight = remember { miniPlayerChromeGeometry(referenceChrome = true, compactProgress = 0f).heightDp.dp }
    val homeBrowseBottomPadding = remember(chromeScrollMotion, homeMiniHeight) {
        { songChromeMiniBottomPadding(chromeScrollMotion.verticalProgress) + homeMiniHeight + 12.dp }
    }
    LaunchedEffect(isTopLevelRoute, playerOwnsInput) {
        if (!rootCardState.present && (!isTopLevelRoute || playerOwnsInput)) rootAccountsVisible = false
    }

    var showQueue by remember { mutableStateOf(false) }
    var queueSurfacePresent by remember { mutableStateOf(false) }
    var queueInputOwner by remember { mutableStateOf<String?>(null) }
    val queueOwnsInput = showQueue && queueInputOwner == playerOwner
    // Capture the state readers, not a Boolean copied by the last composition.
    // A close and the next DOWN can both happen before another Root frame.
    val queueOwnsInputNow by rememberUpdatedState<() -> Boolean> {
        showQueue && queueInputOwner == navController.currentBackStackEntry?.id
    }
    RootCardBackGuard(
        active = rootCardState.present || rootAccountsVisible,
        scopeRootEligible = (rootDirectDraw || committedPageReturnToRoot) && !playerOwnsInput,
    )
    var queueSurfaceBounds by remember { mutableStateOf<Rect?>(null) }
    // A persistent Mini can move between routes without being laid out again.
    // Keep the actual bar together with its navigation owner so a retiring
    // destination can never supply the next page's queue transition.
    val miniQueueBarSourceRef = remember { arrayOfNulls<Pair<String, SurfaceAnchor>>(1) }
    var queueBarMorphActive by remember { mutableStateOf(false) }
    var queuePreserveSourceCorners by remember { mutableStateOf(false) }
    var queueSourceReturnPending by remember { mutableStateOf(false) }
    val rootArchiveRim = if (android.os.Build.VERSION.SDK_INT >= 33 && motion.spatialMotionEnabled)
        remember { RootArchiveSelectedRim() } else null
    val rootHomeRim = if (android.os.Build.VERSION.SDK_INT >= 33 && motion.spatialMotionEnabled)
        remember { RootArchiveSelectedRim() } else null
    val rootImmersiveEntryOverlay = if (android.os.Build.VERSION.SDK_INT >= 33 && motion.spatialMotionEnabled)
        remember { RootImmersiveEntryOverlay() } else null
    val rootWindowInfo = LocalWindowInfo.current
    val rootSettingsOverviewIdle = remember { mutableStateOf<androidx.compose.runtime.State<Boolean>?>(null) }
    var queueDrawStart by remember { mutableStateOf<SurfaceDrawStart?>(null) }
    var queueButtonAnchor by remember { mutableStateOf<SurfaceAnchor?>(null) }
    var queueButtonReturnTarget by remember { mutableStateOf<(() -> SurfaceAnchor?)?>(null) }
    // The Mini's layer reads the same seekable queue clock without recomposing Root each frame.
    val queueProgressReader = remember { mutableStateOf<() -> Float>({ 0f }) }
    val queueTrackMorph = remember { QueueTrackMorph { queueProgressReader.value() } }
    SideEffect { queueTrackMorph.songKey = song?.stableKey }

    val rootPageRequestAllowed = rememberUpdatedState<() -> Boolean> {
        rootPagerUserInputEnabled(
            rootInputReady && !playerOwnsInput,
            homeSearchActive, accountOwnsInput, librarySearchActive, immersiveInteractionActive && immersivePlayerVisible,
        )
    }
    val currentPageRequestMotion by rememberUpdatedState(motion)
    DisposableEffect(pagerPageRequests, rootEntry?.id) {
        onDispose {
            archiveRetention.release()
            pagerPageRequests.interrupt()
        }
    }
    val rootPagerCovered = !rootPageRequestAllowed.value() || homeModuleTrayVisible || queueOwnsInput
    LaunchedEffect(rootPagerCovered, rootEntry?.id) {
        if (rootPagerCovered) {
            val pendingDockTarget = pagerPageRequests.dockTarget
            archiveRetention.release()
            pagerPageRequests.interrupt()
            com.songguomusic.app.ui.motion.settleCoveredRootPager(
                pager = topLevelPagerState,
                pendingTargetPage = pendingDockTarget,
                motion = currentPageRequestMotion,
            )
        } else if (!topLevelPagerState.isScrollInProgress &&
            kotlin.math.abs(topLevelPagerState.currentPageOffsetFraction) > 0.001f
        ) {
            // Guard against rapid open+close interrupting settle halfway: finish snapping cleanly.
            com.songguomusic.app.ui.motion.settleCoveredRootPager(
                pager = topLevelPagerState,
                pendingTargetPage = null,
                motion = currentPageRequestMotion,
            )
        }
    }

    fun openPlayer() {
        // onStarted follows the controller update synchronously; Compose may still hold A.
        val actualSong = playerViewModel.song.value
        val pending = songPlayerOrigins.pending
        if (pending != null && pending.owner == playerOwner) {
            if (pending.songKey != actualSong?.stableKey) return
            pendingSongPlayerOpen = songPlayerOrigins.takeLaunch(playerOwner, actualSong.stableKey)
            return
        }
        val fromImmersive = immersiveCardProgress >= .5f
        val sourceBounds = if (fromImmersive) immersiveSourceCardBounds else miniSourceCardBounds
        val session = playerSessions.getOrPut(playerOwner) {
            val source = if (fromImmersive) immersiveCoverSources[playerOwner] else miniCoverSources[playerOwner]
            val cover = usablePlayerCoverSource(source, playerOwner, actualSong?.albumArtUri?.toString())
            PlayerSurfaceSession(sourceBounds, cover?.let(::PlayerCoverTransition))
        }
        session.settle(appScope, 1f, motion)
    }

    fun preparePlayerReturn(owner: String, session: PlayerSurfaceSession) {
        if (owner != playerOwner || session.progress != 1f || session.stableProgress != 1f ||
            session.gestureOrigin != null) return
        val actual = playerViewModel.song.value ?: return
        val uri = actual.albumArtUri?.toString()
        val row = session.songLaunch?.let { songPlayerOrigins.returnOrigin(it, actual.stableKey, uri) }
        val fromImmersive = currentRoute == Routes.IMMERSIVE
        val mini = if (fromImmersive) immersiveCoverSources[owner] else miniCoverSources[owner]
        val source = row?.source ?: usablePlayerCoverSource(mini, owner, uri)
        val samePaintedSong = song?.stableKey == actual.stableKey && song?.albumArtUri == actual.albumArtUri
        val next = source?.takeIf { samePaintedSong && session.cover?.nativeTarget != null }?.let(::PlayerCoverTransition)
        // Seed the current Full layout at p=1; switching targets cannot change Full pixels.
        session.cover?.nativeTarget?.let { next?.reportTarget(uri, true, it, 1f) }
        session.retarget(if (row != null) row.source.boundsInRoot else
            if (fromImmersive) immersiveSourceCardBounds else miniSourceCardBounds, next)
    }

    fun isCurrentOwner(expectedOwner: String?): Boolean {
        val current = navController.currentBackStackEntry ?: return false
        return expectedOwner != null && current.id == expectedOwner &&
            current.lifecycle.currentState != androidx.lifecycle.Lifecycle.State.DESTROYED
    }

    fun finishRetiringRootCard() {
        if (rootCardHost != null && rootCardState.closing) rootCardState.finishImmediately()
    }

    fun openRootAccounts() {
        val owner = rootEntry?.id ?: return
        if (!isCurrentOwner(owner) || !(rootDirectDraw || committedPageReturnToRoot) ||
            homeSearchActive || librarySearchActive || queueOwnsInputNow() || playerOwnsInput) return
        if (rootCardHost == null) {
            chromeScrollMotion.reveal()
            surfaceSource.returnAnchor(HomeAccountsSourceKey)?.let { anchor ->
                surfaceSource.recordAnchor(anchor) { surfaceSource.returnAnchor(HomeAccountsSourceKey) }
            }
            rootAccountsVisible = true
            return
        }
        val anchor = surfaceSource.returnAnchor(HomeAccountsSourceKey) ?: return
        if (rootCardState.present && rootCardOpenedOwner != owner) rootCardState.finishImmediately()
        chromeScrollMotion.hold()
        rootCardOpenedOwner = owner
        rootCardState.select(RootCardTarget.ACCOUNT, anchor)
        rootAccountsVisible = true
        homeAccountsActive = true
    }

    LaunchedEffect(isTopLevelRoute, rootEntry?.id, rootCardOpenedOwner, playerOwnsInput) {
        if (rootCardState.present && (!isTopLevelRoute || playerOwnsInput ||
            rootCardOpenedOwner != rootEntry?.id)) rootCardState.finishImmediately()
    }

    fun navigateTo(route: String, expectedOwner: String? = playerOwner, prepareCollectionArtwork: Boolean = false) {
        if (!isCurrentOwner(expectedOwner) || navController.currentBackStackEntry?.id != playerOwner) return
        finishRetiringRootCard()
        if (route == Routes.PLAYER) {
            // The queue keeps retiring visually behind Full; input need not wait
            // for its final source draw acknowledgement before opening the player.
            showQueue = false
            if (prepareCollectionArtwork) playerViewModel.song.value?.let { current ->
                songPlayerOrigins.launchCollection(playerOwner, current.stableKey, current.albumArtUri?.toString())
            }
            openPlayer()
        } else {
            val localMiniSource = playerSessions[playerOwner]?.present == true ||
                catalogLocalMiniOwners[playerOwner] == true || catalogPickerPageHandoffs[playerOwner] != null
            navController.navigate(route)
            navController.currentBackStackEntry?.takeIf { it.id != expectedOwner &&
                it.destination.route in setOf(CatalogRoutes.SONG_PATTERN, CatalogRoutes.ARTIST_PATTERN, CatalogRoutes.ALBUM_PATTERN)
            }?.let { destination ->
                if (localMiniSource) catalogLocalMiniOwners[destination.id] = true
            }
        }
    }

    fun navigateBack(expectedOwner: String): Boolean {
        val current = navController.currentBackStackEntry ?: return false
        // Outgoing pages keep drawing during their return animation. Their callbacks must
        // stay bound to that entry even when the common host recomposes for the next page.
        if (current.id != expectedOwner || current.destination.route == Routes.ROOT ||
            current.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.DESTROYED) return false
        return navController.popBackStack()
    }

    fun NavBackStackEntry.catalogRouteArgument(): String? =
        arguments?.getString(if (destination.route == CatalogRoutes.SONG_PATTERN) "request" else "ref")

    fun NavBackStackEntry.catalogIdentity(): String? {
        val route = destination.route
        if (route == Routes.SEARCH_PLAYLIST_PATTERN) {
            val source = arguments?.getString("source") ?: return null
            val id = arguments?.getString("playlistId") ?: return null
            return "playlist:$source:$id"
        }
        return CatalogRoutes.destinationKey(route, catalogRouteArgument())
            ?: if (route == CatalogRoutes.SONG_PATTERN &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.CREATED)) {
                savedStateHandle.get<String>("resolvedCatalogIdentity")
            } else null
    }

    fun existingCatalogEntry(
        identity: String,
        beforeOwner: String? = null,
        stack: List<NavBackStackEntry> = navController.currentBackStack.value,
    ): NavBackStackEntry? = stack.asSequence()
        .takeWhile { it.id != beforeOwner }
        .lastOrNull { it.catalogIdentity() == identity }

    fun resumeCatalogEntry(entry: NavBackStackEntry) {
        if (navController.currentBackStackEntry?.id == entry.id) return
        // Several distinct catalog identities can share a route pattern.
        // Pop to the matching arguments so the original detail keeps its state.
        CatalogRoutes.entryRoute(entry.destination.route, entry.catalogRouteArgument(),
            entry.arguments?.getFloat("x", .5f) ?: .5f,
            entry.arguments?.getFloat("y", 1f) ?: 1f,
        )?.let { navController.popBackStack(it, inclusive = false) }
    }

    fun showTopLevelPage(page: Int, fromDock: Boolean = false) {
        if (homeSearchActive || librarySearchActive || queueOwnsInputNow()) return
        chromeScrollMotion.reveal()
        finishRetiringRootCard()
        if (playerSessions[playerOwner]?.inputRetiring != true) closePlayerSession(playerOwner)
        if (currentRoute != Routes.ROOT) {
            archiveRetention.release()
            pagerPageRequests.interrupt()
            topLevelPagerState.requestScrollToPage(page)
            if (!navController.popBackStack(Routes.ROOT, inclusive = false)) {
                navController.navigate(Routes.ROOT) { launchSingleTop = true }
            }
            return
        }
        val requestOwner = rootEntry?.id
        pagerPageRequests.request(
            scope = appScope,
            page = page,
            owner = requestOwner,
            isCurrentOwner = ::isCurrentOwner,
            isCurrent = { rootPageRequestAllowed.value() && !queueOwnsInputNow() },
            fromDock = fromDock,
        ) { target ->
            val request = archiveRetention.accept(requestOwner, topLevelPagerState, target, fromDock)
            var settled = false
            try {
                moveRootPagerToTab(topLevelPagerState, target, currentPageRequestMotion)
                settled = topLevelPagerState.exactlySettledPage() == target
            } finally {
                if (request != null) archiveRetention.finish(request, settled)
            }
        }
    }

    // Consume a saved modal selection from versions before the Settings tab.
    LaunchedEffect(settingsPopupVisible, rootInputReady, currentRoute) {
        if (settingsPopupVisible && rootInputReady && currentRoute == Routes.ROOT) {
            topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
            onSettingsVisibilityChanged(false)
        }
    }

    val cardPageOpeners = remember { mutableStateMapOf<String, CardPageOpener>() }
    LaunchedEffect(allEntries, visibleEntries) {
        // Keep the outgoing entry until its final travelling frame has left NavHost.
        val retained = (allEntries + visibleEntries).map { it.id }.toSet() +
            listOfNotNull(navController.currentBackStackEntry?.id)
        cardPageOpeners.keys.toList().filter { it !in retained }.forEach { cardPageOpeners.remove(it) }
    }
    fun pagerShiftForOrigin(originPage: Int?): Float {
        if (originPage == null || currentRoute != Routes.ROOT) return 0f
        val livePosition = topLevelPagerState.currentPage + topLevelPagerState.currentPageOffsetFraction
        return originPage - livePosition
    }

    fun openCardPage(route: String, sourceKey: String, expectedOwner: String?) {
        val current = navController.currentBackStackEntry
        if (current?.destination?.route != Routes.ROOT || current.id != playerOwner || !isCurrentOwner(expectedOwner)) return
        finishRetiringRootCard()
        val originPage = topLevelPagerState.currentPage
        val anchor = surfaceSource.returnAnchor(sourceKey)
        val artworkAnchor = surfaceSource.returnAnchor(playlistArtworkSourceKey(sourceKey))
        navController.navigate(route)
        navController.currentBackStackEntry?.let { entry ->
            if (entry.id != expectedOwner) {
                cardPageOpeners[entry.id] = CardPageOpener(sourceKey, anchor, artworkAnchor, originPage = originPage)
            }
        }
    }
    fun openLocalLibraryDetail(stableKey: String, owner: String?) {
        openCardPage(Routes.localLibraryDetail(stableKey), "catalog:$stableKey", owner)
    }
    fun openImmersive(fromPlayer: Boolean, expectedOwner: String?) {
        if (!isCurrentOwner(expectedOwner) || expectedOwner != playerOwner) return
        if (currentRoute == Routes.IMMERSIVE) {
            // A player opened over immersive returns to that same scene; never stack a loop.
            playerSession?.settle(appScope, 0f, motion) { closePlayerSession(playerOwner) }
            return
        }
        // Preserve the existing single logical scene/SaveableStateHolder key.
        // Returning Root controls may act immediately, but must not mount a
        // second copy of this same 3D scene before its first owner is disposed.
        if (visibleEntries.any { it.destination.route == Routes.IMMERSIVE &&
                allEntries.none { live -> live.id == it.id } }) return
        immersiveReturnKey = if (fromPlayer) "immersive:player" else "immersive:home"
        immersivePlaybackBarLink.begin(if (fromPlayer) null else homePlaybackBarAnchorRef[0],
            if (fromPlayer) null else homePlaybackArtworkRef[0])
        immersiveOrigin = surfaceSource.recent() ?: surfaceSource.returnTarget(immersiveReturnKey)
        immersiveOriginAnchor = surfaceSource.returnAnchor(immersiveReturnKey) ?: surfaceSource.recentAnchor()
        val opener = if (fromPlayer) playerSession else null
        navigateTo(Routes.IMMERSIVE)
        navController.currentBackStackEntry?.takeIf { it.destination.route == Routes.IMMERSIVE }?.let { entry ->
            immersivePlayerOpener = opener?.let { entry.id to it }
        }
    }
    var queueSourcePoint by remember { mutableStateOf<Offset?>(null) }
    var queueSourceAnchor by remember { mutableStateOf<SurfaceAnchor?>(null) }
    var queueAnchorTarget by remember { mutableStateOf<(() -> SurfaceAnchor?)?>(null) }
    var immersiveStageGestureBounds by remember { mutableStateOf<Rect?>(null) }
    var rootGestureOrigin by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(currentRoute) {
        showQueue = false
    }
    LaunchedEffect(playerSession) { if (playerSession != null) showQueue = false }
    LaunchedEffect(showMiniPlayer) {
        if (!showMiniPlayer) {
            showQueue = false
        }
    }
    LaunchedEffect(playerOwner, homeMiniInputAvailable, showMiniPlayer, immersivePlayerVisible) {
        if (!homeMiniInputAvailable || !showMiniPlayer || immersivePlayerVisible ||
            miniQueueBarSourceRef[0]?.first != playerOwner) miniQueueBarSourceRef[0] = null
    }

    // Both real bars enter the exact same queue clock, optical renderer and
    // shared-song preparation. A retiring queue retains its existing source.
    fun openQueueFromBar(owner: String, barProvider: (() -> SurfaceAnchor?)?,
        preserveSourceCorners: Boolean = false) {
        if (!isCurrentOwner(owner)) return
        finishRetiringRootCard()
        val ownerChanged = queueInputOwner != owner
        queueInputOwner = owner
        if (!showQueue && (!queueSurfacePresent || ownerChanged)) {
            queueSourcePoint = surfaceSource.recent()
            queueButtonAnchor = surfaceSource.recentAnchor()
            queueButtonReturnTarget = surfaceSource.recentAnchorReturnTarget()
            val bar = barProvider?.invoke()
            queueBarMorphActive = bar != null
            // Pin the corner policy to this source session, including reversals.
            queuePreserveSourceCorners = bar != null && preserveSourceCorners
            queueDrawStart = if (bar != null && motion.spatialMotionEnabled && !queueSurfacePresent)
                SurfaceDrawStart() else null
            // Every fresh source has its own qualification. commit(false)
            // cannot revoke an already-decided previous owner's shared track.
            queueTrackMorph.prepareSharedTransition()
            if (bar == null || !motion.spatialMotionEnabled || queueDrawStart == null)
                queueTrackMorph.commitSharedTransition(false)
            queueSourceAnchor = bar ?: queueButtonAnchor
            queueAnchorTarget = if (bar != null) barProvider else queueButtonReturnTarget
        }
        if (!showQueue && queueBarMorphActive) {
            queueSourceReturnPending = true
            queueTrackMorph.expansion?.reclaimSource()
        }
        showQueue = !showQueue
    }

    val immersivePlaybackContent: @Composable BoxScope.(String, Boolean) -> Unit = { immersiveOwner, linkedBar ->
                        val slot = immersiveBarSlots.getOrPut(immersiveOwner) {
                            movableContentOf<@Composable () -> Unit> { content -> content() }
                        }
                        slot {
                            val catalogTransfer = immersiveCatalogBar?.takeIf { it.sourceOwner == immersiveOwner }
                            val session = playerSessions[immersiveOwner]
                            val holdingMiniGesture = session?.gestureOrigin == PlayerSurfaceGestureOrigin.MINI
                            val coverPresentation = playerCoverPresentation(session, song?.albumArtUri,
                                playerHostSize, playerHostOrigins[immersiveOwner] ?: Offset.Zero)
                            val awaitingCoverDecision = coverPresentation?.awaitingSurfaceDecision == true
                            val sourceInteractive = immersivePlayerVisible && (session == null || holdingMiniGesture)
                            val queueSourceKey = "immersive-queue:$immersiveOwner"
                            val ownsQueueSource = if (queueSurfacePresent) queueInputOwner == immersiveOwner
                                else immersiveOwner == playerOwner && immersivePlayerVisible
                            CompositionLocalProvider(LocalQueueTrackMorph provides queueTrackMorph.takeIf { ownsQueueSource }) {
                            ImmersivePlaybackCard(
                                queueSourceKey = queueSourceKey,
                                viewModel = immersivePlaybackViewModel,
                                playbackBarLink = if (catalogTransfer?.ready == true) catalogTransfer.link
                                    else if (linkedBar) immersivePlaybackBarLink else null,
                                active = immersivePlayerVisible && session == null,
                                sharpArtworkHidden = coverPresentation?.hidesSharp(song?.albumArtUri?.toString()) == true,
                                onArtworkGeometry = { uri, bounds, rootSize, prepared ->
                                    if (immersiveOwner == playerOwner)
                                        immersiveCoverSources[immersiveOwner] = PlayerCoverSource(immersiveOwner,
                                            uri?.toString(), bounds, rootSize, prepared)
                                },
                                onExpandDragStart = if (!queueOwnsInput) ({
                                    pendingSongPlayerOpen = null
                                    songPlayerOrigins.cancelPending()
                                    val dragging = playerSessions.getOrPut(immersiveOwner) {
                                        val cover = usablePlayerCoverSource(immersiveCoverSources[immersiveOwner], immersiveOwner,
                                            song?.albumArtUri?.toString())
                                        PlayerSurfaceSession(immersiveSourceCardBounds, cover?.let(::PlayerCoverTransition))
                                    }
                                    dragging.beginDrag(PlayerSurfaceGestureOrigin.MINI)
                                }) else null,
                                onExpandDrag = { distance ->
                                    playerSessions[immersiveOwner]?.takeIf { it.gestureOrigin == PlayerSurfaceGestureOrigin.MINI }
                                        ?.drag(distance, chromeView.height * .72f)
                                },
                                onExpandDragEnd = { velocity, cancelled, threshold ->
                                    playerSessions[immersiveOwner]?.takeIf { it.gestureOrigin == PlayerSurfaceGestureOrigin.MINI }?.let { dragging ->
                                        dragging.endDragTarget(velocity, chromeView.height * .72f, cancelled, threshold)?.let { target ->
                                            dragging.settle(appScope, target, motion) { closePlayerSession(immersiveOwner) }
                                        }
                                    }
                                },
                                playerGlassColor = miniBarColor,
                                onOpenQueue = { openQueueFromBar(immersiveOwner, {
                                    surfaceSource.returnAnchor(queueSourceKey)
                                }, preserveSourceCorners = true) },
                                onOpenPlayer = { if (isCurrentOwner(immersiveOwner)) {
                                    pendingSongPlayerOpen = null; songPlayerOrigins.cancelPending(); navigateTo(Routes.PLAYER, immersiveOwner)
                                } },
                                onHeightChanged = { immersivePlayerHeight = it },
                                modifier = Modifier.paintOnlyRetiringScene {
                                    allEntries.none { it.id == immersiveOwner } || catalogTransfer != null && !sourceInteractive
                                }
                                    .testTag("mini_player").align(Alignment.BottomCenter)
                                    .navigationBarsPadding().padding(
                                        start = PlaybackDockHorizontalPadding, end = PlaybackDockHorizontalPadding,
                                        top = 8.dp, bottom = 14.dp + immersivePlayerLift)
                                    .onGloballyPositioned { if (immersiveOwner == playerOwner) immersiveSourceCardBounds = it.boundsInRoot() }
                                    .graphicsLayer { alpha = if (awaitingCoverDecision) 1f else
                                        immersiveCompactControlsAlpha(if (session != null && !playerLyricsSelected &&
                                            motion.spatialMotionEnabled) {
                                            session.immersiveTransportPhase(transportSongKey, transportArtworkUri,
                                                playerHostSize, coverPresentation)
                                        } else session?.progress ?: 0f) }
                                    .sourceInputEnabled(sourceInteractive)
                                    .then(if (!sourceInteractive) Modifier.clearAndSetSemantics { } else Modifier),
                            )
                            }
                        }
                    }

    val miniPlayerContent: @Composable (String, Modifier, Boolean, () -> Boolean, Boolean) -> Unit = {
        miniOwner, modifier, sourceIndependent, hostVisible, inheritChromeMaterial ->
        val miniSession = playerSessions[miniOwner]?.takeIf { it.present }
        val currentHostVisible by rememberUpdatedState(hostVisible)
        // Alpha keeps following every scene frame in its layer; text only observes visibility.
        val metadataMotionAllowed = remember(miniSession, sourceIndependent) {
            derivedStateOf(structuralEqualityPolicy()) {
                shouldAnimateMiniPlayerMetadata(
                    sourceIndependent = sourceIndependent,
                    hostVisible = currentHostVisible(),
                    hasPresentSession = miniSession != null,
                    fullProgress = miniSession?.progress ?: 0f,
                    awaitingCover = miniSession?.cover?.surfaceDecisionMade == false,
                    holdingMiniGesture = miniSession?.gestureOrigin == PlayerSurfaceGestureOrigin.MINI,
                )
            }
        }
        val coverPresentation = playerCoverPresentation(miniSession, song?.albumArtUri,
            playerHostSize, playerHostOrigins[miniOwner] ?: Offset.Zero)
        val canUseMiniQueueBar = homeMiniInputAvailable && !immersivePlayerVisible &&
            miniOwner == playerOwner && !sourceIndependent
        val renderMiniBody: @Composable () -> Unit = {
        CompositionLocalProvider(LocalQueueTrackMorph provides queueTrackMorph.takeIf {
            canUseMiniQueueBar && (!queueSurfacePresent || queueInputOwner == miniOwner)
        }) {
        val miniSong = song
        val miniFavorite = miniSong?.let { favoriteFrameState.value[it] }
        MiniPlayer(
            song = miniSong,
            isPlaying = miniPlayPauseShowsPause.value,
            isFavorite = miniFavorite?.liked,
            barColor = miniBarColor,
            progressProvider = { miniPlayerProgressFraction(positionMs.value, durationMs.value) },
            onClick = { if (isCurrentOwner(miniOwner)) {
                pendingSongPlayerOpen = null; songPlayerOrigins.cancelPending(); navigateTo(Routes.PLAYER, miniOwner)
            } },
            onTogglePlay = playerViewModel::toggleMiniPlayback,
            onToggleFavorite = {
                if (miniSong != null && miniFavorite != null) playerViewModel.toggleFavorite(miniSong, miniFavorite, requireCurrent = true)
            },
            onOpenQueue = {
                openQueueFromBar(miniOwner, if (canUseMiniQueueBar) ({
                    miniQueueBarSourceRef[0]?.takeIf { (owner, anchor) ->
                        owner == miniOwner && isCurrentOwner(owner) && anchor.visual?.available == true
                    }?.second
                }) else null)
            },
            onPrevious = playerViewModel::previous,
            onNext = playerViewModel::next,
            onArtworkSettled = { settledMiniArtwork = song?.albumArtUri },
            sharpArtworkHidden = coverPresentation?.hidesSharp(song?.albumArtUri?.toString()) == true,
            onArtworkGeometry = { uri, bounds, rootSize, prepared ->
                if (miniOwner == playerOwner) {
                    val measured = PlayerCoverSource(miniOwner, uri?.toString(), bounds, rootSize, prepared, artworkCornerDp = 9f)
                    miniCoverSources[miniOwner] = measured
                    if (!sourceIndependent && catalogLocalMiniOwners[miniOwner] != true &&
                        catalogPickerPageHandoffs[miniOwner] == null) liveMiniCover[0] = measured
                }
            },
            onExpandDragStart = if (!queueOwnsInput) ({
                finishRetiringRootCard()
                pendingSongPlayerOpen = null
                songPlayerOrigins.cancelPending()
                val session = playerSessions.getOrPut(miniOwner) {
                    val cover = usablePlayerCoverSource(miniCoverSources[miniOwner], miniOwner, song?.albumArtUri?.toString())
                    PlayerSurfaceSession(miniSourceCardBounds, cover?.let(::PlayerCoverTransition))
                }
                session.beginDrag(PlayerSurfaceGestureOrigin.MINI)
            }) else null,
            onExpandDrag = { distance ->
                playerSessions[miniOwner]?.takeIf { it.gestureOrigin == PlayerSurfaceGestureOrigin.MINI }
                    ?.drag(distance, chromeView.height.coerceAtLeast(1) * .72f)
            },
            onExpandDragEnd = { velocity, cancelled, threshold ->
                playerSessions[miniOwner]?.takeIf { it.gestureOrigin == PlayerSurfaceGestureOrigin.MINI }?.let { session ->
                    session.endDragTarget(velocity, chromeView.height.coerceAtLeast(1) * .72f, cancelled, threshold)?.let { target ->
                        session.settle(appScope, target, motion) { closePlayerSession(miniOwner) }
                    }
                }
            },
            metadataMotionAllowed = { metadataMotionAllowed.value },
            referenceChrome = true,
            compactProgress = { if (sourceIndependent) {
                if (isTopLevelRoute || linkedHomeImmersiveBar) chromeScrollMotion.horizontalProgress else 0f
            } else if (immersiveCatalogBar != null) 0f
            else if (catalogLocalMiniOwners[miniOwner] == true || catalogPickerPageHandoffs[miniOwner] != null) 0f
            else {
                val scrollCompact = chromeScrollMotion.horizontalProgress
                if (scrollCompact <= 0f) 0f else scrollCompact * routeChromeMotion.value()
            } },
            onPlaybackBarAnchor = { anchor ->
                if (!sourceIndependent && immersiveCatalogBar == null &&
                    (isTopLevelRoute || immersivePlayerVisible && linkedHomeImmersiveBar)) {
                    homePlaybackBarAnchorRef[0] = anchor
                    if (linkedHomeImmersiveBar) immersivePlaybackBarLink.updateHomeSource(anchor)
                }
                if (!sourceIndependent) immersiveCatalogBar?.takeIf {
                    it.destinationOwner != null && miniOwner != it.sourceOwner
                }?.bindMini(anchor)
            },
            onPlaybackArtworkBounds = { bounds ->
                if (!sourceIndependent && immersiveCatalogBar == null &&
                    (isTopLevelRoute || immersivePlayerVisible && linkedHomeImmersiveBar)) {
                    homePlaybackArtworkRef[0] = bounds
                    if (linkedHomeImmersiveBar) immersivePlaybackBarLink.updateHomeArtwork(bounds)
                }
                if (!sourceIndependent) immersiveCatalogBar?.takeIf {
                    it.destinationOwner != null && miniOwner != it.sourceOwner
                }?.bindArtwork(bounds)
            },
            onQueueBarAnchor = if (canUseMiniQueueBar) {
                { anchor -> if (isCurrentOwner(miniOwner)) miniQueueBarSourceRef[0] = miniOwner to anchor }
            } else null,
            modifier = modifier,
        )
        }
        }
        if (inheritChromeMaterial) {
            renderMiniBody()
        } else {
            ProvideSongChromePlaybackMaterial(source = LocalGlassBackgroundBackdrop.current,
                dark = !LocalGlassDarkInk.current, reducedMotion = !motion.animationsEnabled,
                reuseReadyMapping = reuseRootChromeMapping() && !sourceIndependent) {
                renderMiniBody()
            }
        }
    }

    val currentViewportReporter = rememberUpdatedState<(IntSize) -> Unit> { size ->
        if (customPageViewport != size) customPageViewport = size
    }
    val stableViewportReporter = remember { { size: IntSize -> currentViewportReporter.value(size) } }
    val currentArtworkHidden = rememberUpdatedState<(String, String, String?, Any?) -> Boolean> { owner, key, uri, token ->
        val session = playerSessions[owner]
        session != null && session.songLaunch != null && key == playerViewModel.song.value?.stableKey &&
            uri == session.cover?.source?.uri && session.cover?.source?.originToken === token &&
            session.progress > 0f && session.progress < 1f &&
            session.cover?.surfaceSourceInRoot != null
    }
    val stableArtworkHidden = remember {
        { owner: String, key: String, uri: String?, token: Any? ->
            currentArtworkHidden.value(owner, key, uri, token)
        }
    }
    // Keep the ambient stable for outgoing destinations and retained pager pages.
    CompositionLocalProvider(
        LocalSurfaceSource provides surfaceSource,
        com.songguomusic.app.ui.components.chrome.LocalChromeSceneRevision provides chromeSceneRevision,
        LocalCustomPageBackground provides customPageBackground,
        LocalCustomPageBackgroundFrameAspectRatio provides customPageViewport.takeIf {
            it.width > 0 && it.height > 0
        }?.let { it.width.toFloat() / it.height },
        LocalCustomPageBackgroundViewportReporter provides stableViewportReporter,
        LocalSongPlayerOrigins provides songPlayerOrigins,
        LocalSongPlayerArtworkHidden provides stableArtworkHidden,
    ) {
    ProvidePreparedPlayerArtwork(song?.albumArtUri) {
    val backgroundReady = preparedPlayerBackgroundReady(song?.albumArtUri)
    val startupVisualReady = startupReady && backgroundReady && motionSettingsReady
    PrepareImmersiveEnvironment(
        eligible = startupVisualReady && song != null && isTopLevelRoute &&
            !rootCardState.present && !homeSearchActive && !accountOwnsInput &&
            !queueOwnsInput && !playerTransitionVisible && !immersiveRouteVisible && pendingSongPlayerOpen == null,
        pager = topLevelPagerState,
        viewModel = immersiveViewModel,
    )
    // The durable startup song arrives before the full queue/favourites are restored. Its exact
    // URI preview can paint Home immediately; a genuinely empty session still waits for restore.
    HoldInitialBackgroundDrawUntil((song != null || sessionMetadataReady) && backgroundReady && motionSettingsReady)
    if (measureHomeStartup) ReportDrawnWhen { startupVisualReady }
    val openPixels = preparedPlayerCoverPixels(song?.albumArtUri)
    val preparationSettled = preparedPlayerArtworkLoadSettled(song?.albumArtUri)
    val preparedNow = rememberUpdatedState(openPixels)
    val settledNow = rememberUpdatedState(preparationSettled)
    val collectionSettledNow = rememberUpdatedState(
        preparedPlayerArtworkLoadSettled(song?.albumArtUri, requireComplete = true),
    )
    val songNow = rememberUpdatedState(song)
    LaunchedEffect(pendingSongPlayerOpen, playerOwner) {
        val launch = pendingSongPlayerOpen ?: return@LaunchedEffect
        if (launch.owner != playerOwner) return@LaunchedEffect
        fun matchesSong(candidate: Song?): Boolean = if (launch.collectionEntry) {
            launch.matchesArtwork(candidate?.stableKey, candidate?.albumArtUri?.toString())
        } else {
            candidate?.stableKey == launch.songKey
        }
        kotlinx.coroutines.withTimeoutOrNull(900L) {
            snapshotFlow {
                val settled = if (launch.collectionEntry) collectionSettledNow.value else settledNow.value
                matchesSong(songNow.value) && settled
            }.first { it }
        }
        if (pendingSongPlayerOpen !== launch || playerOwner != launch.owner) return@LaunchedEffect
        val actual = playerViewModel.song.value
        if (!songPlayerOrigins.isCurrent(launch) || !matchesSong(actual)) {
            if (pendingSongPlayerOpen === launch) pendingSongPlayerOpen = null
            return@LaunchedEffect
        }
        val uri = actual?.albumArtUri?.toString()
        val pixels = preparedNow.value
        val pixelsReady = matchesSong(songNow.value) && pixels?.fullyOpaque == true &&
            (!launch.collectionEntry || (pixels.topExtension != null && pixels.bottomExtension != null))
        val liveRow = songPlayerOrigins.launchOrigin(launch, actual?.stableKey, uri)
        val mini = miniCoverSources[playerOwner]
        val source = if (pixelsReady) liveRow?.source ?: usablePlayerCoverSource(mini, playerOwner, uri) else null
        val session = playerSessions.getOrPut(playerOwner) {
            val rowLaunch = launch.takeUnless { it.collectionEntry }
            val sourceBounds = if (rowLaunch != null) source?.boundsInRoot ?: miniSourceCardBounds else miniSourceCardBounds
            PlayerSurfaceSession(sourceBounds, source?.let(::PlayerCoverTransition), rowLaunch)
        }
        pendingSongPlayerOpen = null
        session.settle(appScope, 1f, motion)
    }
    var touchRefreshBoost by remember { mutableStateOf(false) }
    val touchRefreshBoostJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val rootBodyActivity = remember { com.songguomusic.app.ui.components.RootBodyActivityTracker() }
    DisposableEffect(rootBodyActivity) {
        onDispose {
            touchRefreshBoostJob[0]?.cancel(); touchRefreshBoostJob[0] = null
            rootBodyActivity.clear()
        }
    }
    ProvideCoverAmbient(miniBarColor, enabled = true, artworkUri = song?.albumArtUri) {
    ProvideLiquidGlassMaterial {
    Scaffold(
        modifier = Modifier
            .followDisplayRefreshRate()
            .pointerInput(appScope, rootBodyActivity) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touchRefreshBoostJob[0]?.cancel()
                    touchRefreshBoostJob[0] = null
                    touchRefreshBoost = true
                    rootBodyActivity.beginTouch()
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        rootBodyActivity.endTouch()
                        touchRefreshBoostJob[0]?.cancel()
                        touchRefreshBoostJob[0] = appScope.launch {
                            kotlinx.coroutines.delay(600L)
                            touchRefreshBoost = false
                        }
                    }
                }
            }
            .motionFrameRate {
                touchRefreshBoost ||
                    rootCardState.motionActive ||
                    topLevelPagerState.isScrollInProgress ||
                    topLevelPagerDragged.value ||
                    (playerSession != null && (playerSession.progress in 0.001f..0.999f || playerSession.gestureOrigin != null || playerSession.backPreviewFraction > 0.0001f)) ||
                    (immersiveRouteVisible && !playerOwnsInput && (isPlayingState.value || immersiveScenePresence.value in 0.001f..0.999f ||
                        (linkedHomeImmersiveBar && immersivePlaybackBarLink.progress() in 0.001f..0.999f))) ||
                    (chromeScrollMotion.horizontalProgress in 0.001f..0.999f) ||
                    (chromeScrollMotion.verticalProgress in 0.001f..0.999f) ||
                    (queueSurfacePresent && (showQueue != queueSurfacePresent || queueSourceReturnPending))
            },
        containerColor = coverAmbientBase(coverAmbientHue(miniBarColor)),
        contentWindowInsets = WindowInsets(0.dp),
        bottomBar = {},
    ) { padding ->
        GlassBackgroundSurface(
            allowHalfFilterSampling = true,
            replayDirectly = false,
            modifier = Modifier
                .fillMaxSize()
                .trackSurfaceSource()
                .semantics { testTagsAsResourceId = true }
                .testTag(when {
                    !measureHomeStartup -> "startup_not_sampled"
                    startupVisualReady -> "startup_ready"
                    else -> "startup_loading"
                })
                .padding(padding)
                .onGloballyPositioned { rootGestureOrigin = it.positionInRoot() }
                .then(if (rootArchiveRim != null && isTopLevelRoute)
                    Modifier.observeRootArchiveRimTouch(rootArchiveRim) {
                        topLevelPagerState.currentPage == SongChromeDestination.Archive.ordinal
                    } else Modifier)
                .then(if (rootHomeRim != null && isTopLevelRoute)
                    Modifier.observeRootArchiveRimTouch(rootHomeRim) {
                        topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal
                    } else Modifier)
                .then(if (rootImmersiveEntryOverlay != null && isTopLevelRoute)
                    Modifier.observeRootImmersiveEntryTouch(rootImmersiveEntryOverlay) {
                        topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal
                    } else Modifier)
                .pointerInput(currentRoute, isTopLevelRoute, playerOwnsInput) {
                    awaitEachGesture {
                        val firstDown = awaitFirstDown(
                            requireUnconsumed = false,
                            pass = PointerEventPass.Initial,
                        )
                        // A new gesture anywhere in this window supersedes delayed
                        // Root tap work, including one starting on the Mini/Queue sibling.
                        pagerTapRecovery.cancelGesture()
                        // Only an open queue owns outside gestures. Once committed
                        // closed, its remaining drawing does not consume the next DOWN.
                        val downInRoot = firstDown.position + rootGestureOrigin
                        val playbackBounds = if (currentImmersiveCardProgress >= .5f)
                            immersiveSourceCardBounds else miniSourceCardBounds
                        if (queueOwnsInputNow() &&
                            queueSurfaceBounds?.contains(downInRoot) != true &&
                            playbackBounds?.contains(downInRoot) != true) {
                            firstDown.consume()
                            showQueue = false
                            do {
                                val outsideEvent = awaitPointerEvent(PointerEventPass.Initial)
                                outsideEvent.changes.forEach { it.consume() }
                            } while (outsideEvent.changes.any { it.pressed })
                            return@awaitEachGesture
                        }
                        if ((!isTopLevelRoute && !immersivePlayerVisible) || playerOwnsInput || firstDown.isConsumed)
                            return@awaitEachGesture
                        // The first finger chooses one owner for this entire gesture. Pinches
                        // on the stage scale it; peripheral multitouch cancels underlying clicks.
                        val stageBoundsAtStart = immersiveStageGestureBounds
                        val stageOwnsPinch = immersivePlayerVisible && !showQueue &&
                            stageBoundsAtStart?.contains(firstDown.position + rootGestureOrigin) == true
                        var stageGestureCancelled = false
                        var maximumPointerCount = 1

                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pressed = event.changes.filter { it.pressed }
                            maximumPointerCount = maxOf(maximumPointerCount, pressed.size)

                            if (stageOwnsPinch && maximumPointerCount >= 2) {
                                // Compose hit-tests each new finger separately. A second finger
                                // starting on a card/player would never reach the stage handler.
                                // Cancel at the common ancestor instead of letting it click there.
                                if (pressed.any { !it.previousPressed &&
                                        stageBoundsAtStart?.contains(it.position + rootGestureOrigin) != true }) {
                                    stageGestureCancelled = true
                                }
                                if (stageGestureCancelled) event.changes.forEach { it.consume() }
                            }

                            if (maximumPointerCount >= 2 && !stageOwnsPinch) {
                                // 第二根手指出现后立即拦截整段手势，避免缩放同时点中下层卡片。
                                event.changes.forEach { it.consume() }

                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
            ) {
            // Floating controls are siblings of the recorded NavHost, never its children.
            // Inline destination cards keep their separate background-only source.
            val rootBodyBackdrop = LocalCoverBackdrop.current
            val commentsBodyOwnerView = LocalView.current
            val commentsBodyOwnerLocation = remember { IntArray(2) }
            val commentsBodyEntry = backStackEntry
            val currentEntryLifecycle = commentsBodyEntry?.lifecycle?.currentStateAsState()?.value
            val rasterizeCommentsBodyState = remember { mutableStateOf(false) }
            val selectedCommentsRequest = remember { mutableStateOf(false) }
            // The selected-song Dialog is a sibling outside B. Its expected focus
            // transfer must not reject this single settled album-entry request.
            val commentsBodyEnvironmentEligible = android.os.Build.VERSION.SDK_INT >= 33 &&
                currentRoute == CatalogRoutes.ALBUM_PATTERN &&
                currentEntryLifecycle == androidx.lifecycle.Lifecycle.State.RESUMED &&
                commentsBodyEntry != null && visibleEntries.isNotEmpty() &&
                visibleEntries.all { it.id == commentsBodyEntry.id } && !playerTransitionVisible
            CompositionLocalProvider(
                LocalGlassBackgroundBackdrop provides rootBodyBackdrop,
                LocalCoverBackdrop provides rootBodyBackdrop,
                LocalPopupCoverBackdrop provides rootBodyBackdrop,
            ) {
                IsolatedAppRootScope {
                    val statementAcknowledged by statementViewModel.acknowledged.collectAsStateWithLifecycle()
                    val statementDialogVisible = statementAcknowledged == false
                    val seenOnboardingScenes by onboardingGuideViewModel.seenScenes.collectAsStateWithLifecycle()
                    val onboardingAnchors = LocalOnboardingAnchors.current
                    val accountSheetExpanded = onboardingAnchors.accountSheetExpanded.value
                    val playerActiveForOnboarding = playerOwnsInput && currentRoute != Routes.IMMERSIVE
                    val accountActiveForOnboarding = accountOwnsInput && currentRoute == Routes.ROOT && !playerTransitionVisible
                    val activeOnboardingScene = when {
                        currentRoute == Routes.IMMERSIVE -> OnboardingScene.IMMERSIVE
                        playerActiveForOnboarding -> OnboardingScene.PLAYER
                        accountActiveForOnboarding -> if (accountSheetExpanded) OnboardingScene.ACCOUNT_EXPANDED else OnboardingScene.ACCOUNT
                        currentRoute == Routes.DAILY_PATTERN || currentRoute == Routes.DAILY_COLLECTION_PATTERN ->
                            OnboardingScene.DAILY_CD
                        currentRoute == Routes.PLAYLIST_PATTERN ||
                            currentRoute == Routes.NETEASE_PLAYLIST_PATTERN ||
                            currentRoute == Routes.PLATFORM_PLAYLIST_PATTERN || currentRoute == Routes.SEARCH_PLAYLIST_PATTERN -> OnboardingScene.PLAYLIST
                        currentRoute == Routes.ROOT -> when (topLevelPagerState.currentPage) {
                            SongChromeDestination.Home.ordinal -> OnboardingScene.HOME
                            SongChromeDestination.Library.ordinal -> OnboardingScene.LIBRARY
                            SongChromeDestination.Archive.ordinal -> OnboardingScene.ARCHIVE
                            else -> null
                        }
                        else -> null
                    }
                    val onboardingAllowed = startupReady &&
                        statementAcknowledged == true &&
                        (!accountOwnsInput || accountActiveForOnboarding) &&
                        !homeSearchActive &&
                        !homeModuleTrayVisible &&
                        !queueOwnsInput &&
                        (!playerTransitionVisible || playerActiveForOnboarding || currentRoute == Routes.IMMERSIVE)
                    AppUpdateHost(
                        viewModel = updateViewModel,
                        allowAutomaticCheck = startupReady && !statementDialogVisible && currentRoute == Routes.ROOT &&
                            topLevelPagerState.currentPage != SongChromeDestination.Settings.ordinal,
                        canShowDialog = !statementDialogVisible && currentRoute == Routes.ROOT && !accountOwnsInput,
                        glassColor = miniBarColor,
                    )
                    if (com.songguomusic.app.BuildConfig.DEBUG) {
                        LaunchedEffect(debugSkipOnboarding) {
                            if (debugSkipOnboarding) {
                                statementViewModel.acknowledge()
                                onboardingGuideViewModel.skipAll()
                            }
                        }
                        LaunchedEffect(debugRouteToken, debugRoute) {
                            if (debugRouteToken <= 0 || debugRoute.isNullOrBlank()) return@LaunchedEffect
                            statementViewModel.acknowledge()
                            onboardingGuideViewModel.skipAll()
                            when (debugRoute.lowercase()) {
                                "downloads" -> navController.navigate(Routes.DOWNLOADS) { launchSingleTop = true }
                                "playlist_favorites" -> navController.navigate(
                                    Routes.playlist(com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID),
                                ) { launchSingleTop = true }
                                "settings" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                }
                                "settings_playback" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.PLAYBACK
                                    debugSettingsCategoryToken++
                                }
                                "settings_dedicated" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.DEDICATED_SOURCE_DOWNLOAD
                                    debugSettingsCategoryToken++
                                }
                                "settings_updates" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.UPDATES
                                    debugSettingsCategoryToken++
                                }
                                "settings_dedicated_login" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.DEDICATED_SOURCE_DOWNLOAD
                                    debugSettingsCategoryToken++
                                    kotlinx.coroutines.delay(350L)
                                    debugOpenDedicatedLoginToken++
                                }
                                "settings_dedicated_qishui_login" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.DEDICATED_SOURCE_DOWNLOAD
                                    debugSettingsCategoryToken++
                                    kotlinx.coroutines.delay(350L)
                                    debugDedicatedAction = DedicatedDebugAction.LOGIN_QISHUI
                                    debugDedicatedActionToken++
                                }
                                "settings_dedicated_qq_login" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.DEDICATED_SOURCE_DOWNLOAD
                                    debugSettingsCategoryToken++
                                    kotlinx.coroutines.delay(350L)
                                    debugDedicatedAction = DedicatedDebugAction.LOGIN_QQ
                                    debugDedicatedActionToken++
                                }
                                "settings_dedicated_manage_demo" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.DEDICATED_SOURCE_DOWNLOAD
                                    debugSettingsCategoryToken++
                                    kotlinx.coroutines.delay(350L)
                                    debugDedicatedAction = DedicatedDebugAction.MANAGE_DEMO_QISHUI
                                    debugDedicatedActionToken++
                                }
                                "settings_dedicated_netease_manage_demo" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.DEDICATED_SOURCE_DOWNLOAD
                                    debugSettingsCategoryToken++
                                    kotlinx.coroutines.delay(350L)
                                    debugDedicatedAction = DedicatedDebugAction.MANAGE_DEMO_NETEASE
                                    debugDedicatedActionToken++
                                }
                                "settings_dedicated_qq_manage_demo" -> {
                                    navController.popBackStack(Routes.ROOT, inclusive = false)
                                    topLevelPagerState.requestScrollToPage(SongChromeDestination.Settings.ordinal)
                                    debugSettingsCategory = SettingsCategory.DEDICATED_SOURCE_DOWNLOAD
                                    debugSettingsCategoryToken++
                                    kotlinx.coroutines.delay(350L)
                                    debugDedicatedAction = DedicatedDebugAction.MANAGE_DEMO_QQ
                                    debugDedicatedActionToken++
                                }
                                "download_sheet_demo" -> {
                                    downloadFlowViewModel.requestDownload(
                                        listOf(
                                            Song(
                                                id = 186016L,
                                                title = "晴天",
                                                artist = "周杰伦",
                                                album = "叶惠美",
                                                albumId = 18905L,
                                                durationMs = 269000L,
                                                path = null,
                                                dateAddedSec = 0L,
                                                track = 3,
                                                source = MusicSource.NETEASE,
                                                remoteId = "186016",
                                            ),
                                        ),
                                    )
                                }
                                "download_sheet_qq_demo" -> {
                                    downloadFlowViewModel.requestDownload(
                                        listOf(
                                            Song(
                                                id = 200101L,
                                                title = "稻香",
                                                artist = "周杰伦",
                                                album = "魔杰座",
                                                albumId = 20010L,
                                                durationMs = 223000L,
                                                path = null,
                                                dateAddedSec = 0L,
                                                track = 11,
                                                source = MusicSource.QQ,
                                                remoteId = "003aAYrm3GE0Ac",
                                            ),
                                        ),
                                    )
                                }
                                "download_sheet_qishui_demo" -> {
                                    downloadFlowViewModel.requestDownload(
                                        listOf(
                                            Song(
                                                id = 300101L,
                                                title = "青花瓷",
                                                artist = "周杰伦",
                                                album = "我很忙",
                                                albumId = 30010L,
                                                durationMs = 239000L,
                                                path = null,
                                                dateAddedSec = 0L,
                                                track = 3,
                                                source = MusicSource.QISHUI,
                                                remoteId = "7088823456789012345",
                                            ),
                                        ),
                                    )
                                }
                                "download_sheet_mixed_demo" -> {
                                    downloadFlowViewModel.requestDownload(
                                        listOf(
                                            Song(
                                                id = 186016L,
                                                title = "晴天",
                                                artist = "周杰伦",
                                                album = "叶惠美",
                                                albumId = 18905L,
                                                durationMs = 269000L,
                                                path = null,
                                                dateAddedSec = 0L,
                                                track = 3,
                                                source = MusicSource.NETEASE,
                                                remoteId = "186016",
                                            ),
                                            Song(
                                                id = 200101L,
                                                title = "稻香",
                                                artist = "周杰伦",
                                                album = "魔杰座",
                                                albumId = 20010L,
                                                durationMs = 223000L,
                                                path = null,
                                                dateAddedSec = 0L,
                                                track = 11,
                                                source = MusicSource.QQ,
                                                remoteId = "003aAYrm3GE0Ac",
                                            ),
                                            Song(
                                                id = 300101L,
                                                title = "青花瓷",
                                                artist = "周杰伦",
                                                album = "我很忙",
                                                albumId = 30010L,
                                                durationMs = 239000L,
                                                path = null,
                                                dateAddedSec = 0L,
                                                track = 3,
                                                source = MusicSource.QISHUI,
                                                remoteId = "7088823456789012345",
                                            ),
                                            Song(
                                                id = 400101L,
                                                title = "夜曲",
                                                artist = "周杰伦",
                                                album = "十一月的萧邦",
                                                albumId = 40010L,
                                                durationMs = 226000L,
                                                path = null,
                                                dateAddedSec = 0L,
                                                track = 1,
                                                source = MusicSource.KUGOU,
                                                remoteId = "kugou-demo-001",
                                            ),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                    if (statementDialogVisible && !(com.songguomusic.app.BuildConfig.DEBUG && debugSkipOnboarding)) {
                        FirstLaunchStatementDialog(
                            glassColor = miniBarColor,
                            onAcknowledge = statementViewModel::acknowledge,
                        )
                    }
                    OnboardingGuideOverlay(
                        scene = activeOnboardingScene,
                        seenScenes = seenOnboardingScenes,
                        enabled = onboardingAllowed,
                        glassColor = miniBarColor,
                        onAcknowledge = onboardingGuideViewModel::markSeen,
                        onSkipAll = onboardingGuideViewModel::skipAll,
                    )
                }
            }
            CompositionLocalProvider(LocalSongDownloadRequest provides downloadFlowViewModel::requestDownload) {
            Box(Modifier.fillMaxSize()) {
            CatalogNavigationHost(
                commentsVisibilityRequest = selectedCommentsRequest,
                onOpenArtist = openArtist@{
                    existingCatalogEntry(it.stableKey)?.let { entry ->
                        resumeCatalogEntry(entry)
                        return@openArtist
                    }
                    val anchor = surfaceSource.recentAnchor()
                    val fromEntry = navController.currentBackStackEntry
                    val from = fromEntry?.id
                    val fromRootPage = topLevelPagerState.currentPage.takeIf { fromEntry?.destination?.route == Routes.ROOT }
                    navigateTo(CatalogRoutes.artist(it))
                    navController.currentBackStackEntry?.id?.takeIf { id -> id != from }?.let { id ->
                        catalogOriginAnchors[id] = anchor
                        if (fromRootPage != null) catalogOriginPages[id] = fromRootPage
                    }
                },
                onOpenAlbum = openAlbum@{
                    existingCatalogEntry(it.stableKey)?.let { entry ->
                        resumeCatalogEntry(entry)
                        return@openAlbum
                    }
                    val anchor = surfaceSource.recentAnchor()
                    val fromEntry = navController.currentBackStackEntry
                    val from = fromEntry?.id
                    val fromRootPage = topLevelPagerState.currentPage.takeIf { fromEntry?.destination?.route == Routes.ROOT }
                    navigateTo(CatalogRoutes.album(it))
                    navController.currentBackStackEntry?.id?.takeIf { id -> id != from }?.let { id ->
                        catalogOriginAnchors[id] = anchor
                        if (fromRootPage != null) catalogOriginPages[id] = fromRootPage
                    }
                },
                onOpenPublicPlaylist = openPlaylist@{ selected ->
                    val from = navController.currentBackStackEntry ?: return@openPlaylist
                    if (from.destination.route !in setOf(Routes.ROOT, Routes.SEARCH) || !isCurrentOwner(from.id)) return@openPlaylist
                    if (!selected.isPublicPlaylistResult()) return@openPlaylist
                    val key = "catalog:${selected.searchResultKey}"
                    val anchor = surfaceSource.returnAnchor(key)
                    val fromRootPage = topLevelPagerState.currentPage.takeIf { from.destination.route == Routes.ROOT }
                    navigateTo(Routes.platformPlaylist(selected, fromSearch = true), from.id)
                    navController.currentBackStackEntry?.takeIf { it.id != from.id }?.let {
                        cardPageOpeners[it.id] = CardPageOpener(key, anchor, originPage = fromRootPage)
                    }
                },
                onPrepareSongOpen = { target, album, pickerHandoff, returnSource ->
                    // Preserve the accepted opener while an asynchronous identity request runs.
                    val requestOwner = navController.currentBackStackEntry?.id
                    val anchor = pickerHandoff?.entryAnchor
                        ?: returnSource?.menuHandoff?.takeIf { it.retainForReturn }?.entryAnchor
                        ?: surfaceSource.recentAnchor()
                    // Remember this accepted caller before the resolver or a later child touch
                    // can replace it. A closed menu returns to its still-visible launcher.
                    val returnTarget = returnSource?.anchor ?: surfaceSource.recentAnchorReturnTarget()
                    val point = anchor?.center ?: surfaceSource.recent()
                    val x = (point?.x ?: chromeView.width / 2f) / chromeView.width.coerceAtLeast(1)
                    val y = (point?.y ?: chromeView.height.toFloat()) / chromeView.height.coerceAtLeast(1)
                    val open: (com.songguomusic.app.data.model.CatalogArtist?) -> Unit = open@{ selectedArtist ->
                        val sourceEntry = navController.currentBackStackEntry
                        val from = sourceEntry?.id
                        if (from == null || from != requestOwner || !isCurrentOwner(requestOwner)) {
                            returnSource?.menuHandoff?.complete()
                            return@open
                        }
                        val identity = CatalogRoutes.songDestinationKey(target, album, selectedArtist)
                        identity?.let { existingCatalogEntry(it) }?.let { existing ->
                            returnSource?.menuHandoff?.complete()
                            resumeCatalogEntry(existing)
                            return@open
                        }
                        val barTransfer = sourceEntry?.takeIf { it.destination.route == Routes.IMMERSIVE &&
                            surfaceSource.returnAnchor("immersive-queue:${it.id}") != null
                        }?.let { ImmersiveCatalogBarHandoff(it.id, linkedHomeImmersiveBar) }
                        if (barTransfer != null) immersiveCatalogBar = barTransfer
                        navigateTo(CatalogRoutes.song(target, album, x, y, selectedArtist), requestOwner)
                        val destinationId = navController.currentBackStackEntry?.id?.takeIf { id -> id != from }
                        if (destinationId != null) barTransfer?.destinationOwner = destinationId
                        else if (immersiveCatalogBar === barTransfer) immersiveCatalogBar = null
                        destinationId?.let { id ->
                            returnSource?.onPageOpened?.invoke()
                            catalogOriginAnchors[id] = anchor
                            if (sourceEntry?.destination?.route == Routes.ROOT) {
                                catalogOriginPages[id] = topLevelPagerState.currentPage
                            }
                            catalogSongReturnTargets[id] = returnTarget
                            returnSource?.menuHandoff?.let { catalogMenuHandoffs[id] = it }
                            if (returnSource?.menuHandoff?.retainForReturn == false && sourceEntry != null &&
                                sourceEntry.destination.route in setOf(
                                    Routes.PLAYLIST_PATTERN, Routes.NETEASE_PLAYLIST_PATTERN, Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN,
                                )
                            ) catalogReturnPlaylistOwners[id] = sourceEntry.id
                        }
                        if (destinationId == null) returnSource?.menuHandoff?.complete()
                        if (pickerHandoff != null && selectedArtist != null) {
                            navController.currentBackStackEntry?.id?.let { destination ->
                                pickerHandoff.bindDestination(destination)
                                if (pickerHandoff.destinationOwner == destination && destination != pickerHandoff.sourceOwner) {
                                    catalogPickerPageHandoffs[destination] = pickerHandoff
                                }
                            }
                        }
                    }
                    open
                },
                routeKey = backStackEntry?.id,
                entryKeyProvider = { navController.currentBackStackEntry?.id },
                currentDetailMatches = { navController.currentBackStackEntry?.catalogIdentity() == it },
                liveEntryKeys = allEntries.map { it.id }.toSet(),
                visibleEntryKeys = visibleEntries.map { it.id }.toSet(),
                glassColor = miniBarColor,
                hasSourcePlaybackBar = { owner ->
                    immersiveCatalogBar == null && owner == playerOwner && showMiniPlayer && !immersiveRouteVisible &&
                        song != null && playerSessions[owner]?.present != true
                },
                sourcePlaybackBar = { owner, modifier ->
                    // Freeze the source docking position for the retained modal lifetime.
                    // The scene already consumes the navigation inset.
                    val bottomPadding = remember(owner) { miniPlayerBottomPadding }
                    miniPlayerContent(owner, modifier.testTag("artist_picker_mini_player")
                        .padding(start = PlaybackDockHorizontalPadding, end = PlaybackDockHorizontalPadding,
                            top = 8.dp, bottom = bottomPadding)
                        .sourceInputEnabled(false).clearAndSetSemantics { },
                        true, { true }, false) // The picker's source is independent of a later Full.
                },
            ) {
            ReducedBackPreview(gesture = pageBackGesture) {
            val nativeBackGesture = LocalPageBackGesture.current
            Box(Modifier.fillMaxSize()) {
            // This ancestor also contains retained page-menu snapshots. Popup menus must sample
            // their narrower destination/player body instead, or the snapshot can form a cycle.
            val renderPlayerSurface: @Composable (String) -> Unit = { owner ->
            playerSessions[owner]?.let { session ->
                val surfaceSlot = playerSurfaceSlots.getOrPut(owner) {
                    movableContentOf<@Composable () -> Unit> { currentContent -> currentContent() }
                }
                surfaceSlot {
                val coverPresentation = playerCoverPresentation(session, song?.albumArtUri,
                    playerHostSize, playerHostOrigins[owner] ?: Offset.Zero)
                val regrab = remember(session) { PlayerSurfaceRegrabState() }
                val regrabCoordinates = remember(session) {
                    arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1)
                }
                val regrabMotion by rememberUpdatedState(motion)
                val screenCorners = rememberSystemScreenCorners()
                val backPreview = rememberRoundedBackState(enabled = owner == playerOwner && !session.inputRetiring, resetRevision = session.backResetRevision) { releaseVelocity ->
                    preparePlayerReturn(owner, session)
                    session.inheritBackVelocity(releaseVelocity)
                    session.settle(appScope, 0f, motion) {
                        closePlayerSession(owner)
                        if (navController.currentBackStackEntry?.destination?.route == Routes.PLAYER) navigateBack(owner)
                    }
                }
                SideEffect { session.backPreviewFraction = backPreview.fraction }
                Box(Modifier.paintOnlyRetiringScene(
                    paintOnly = { session.inputRetiring },
                    retainedInputBounds = {
                        regrab.hitBounds(coverPresentation?.takeIf {
                            owner == playerOwner && it.transition.artworkEnabled
                        }?.artworkGestureBounds(roundedBackScale(backPreview.fraction)),
                            android.os.SystemClock.uptimeMillis())
                    },
                ).fillMaxSize().zIndex(10f).pointerInput(session) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        if (!session.inputRetiring) return@awaitEachGesture
                        // Catch DOWN in the recent visible sweep before a faster child layer
                        // moves beyond it. This observer owns only a retiring-cover regrab.
                        regrab.pointerActive = true
                        session.beginDrag(PlayerSurfaceGestureOrigin.FULL)
                        down.consume()
                        fun physical(position: Offset) = regrabCoordinates[0]?.takeIf { it.isAttached }
                            ?.localToRoot(position) ?: position
                        var previous = physical(down.position)
                        val velocity = VelocityTracker().apply { addPosition(down.uptimeMillis, previous) }
                        var total = Offset.Zero
                        var vertical = false
                        var rejected = false
                        var cancelled = false
                        var released = false
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.count { it.pressed } > 1) cancelled = true
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) { cancelled = true; break }
                                if (!change.pressed && change.isConsumed) cancelled = true
                                val position = physical(change.position)
                                total += position - previous
                                previous = position
                                velocity.addPosition(change.uptimeMillis, position)
                                val established = kotlin.math.abs(total.x) > viewConfiguration.touchSlop ||
                                    kotlin.math.abs(total.y) > viewConfiguration.touchSlop
                                if (!vertical && !rejected && established) {
                                    vertical = kotlin.math.abs(total.y) > kotlin.math.abs(total.x)
                                    rejected = !vertical
                                }
                                if (established) change.consume()
                                if (vertical && !cancelled) session.drag(total.y, playerHostSize.height * .72f)
                                released = !change.pressed
                            } while (!released && !cancelled)
                        } finally {
                            val speed = if (released && vertical && !cancelled) velocity.calculateVelocity().y else 0f
                            session.endDragTarget(speed, playerHostSize.height * .72f,
                                cancelled = cancelled || !released || !vertical)?.let { target ->
                                session.settle(appScope, target, regrabMotion) {
                                    closePlayerSession(owner)
                                    if (navController.currentBackStackEntry?.destination?.route == Routes.PLAYER)
                                        navigateBack(owner)
                                }
                            }
                            regrab.pointerActive = false
                        }
                    }
                }.onSizeChanged { playerHostSize = it }
                    .onGloballyPositioned {
                        regrabCoordinates[0] = it
                        playerHostOrigins[owner] = it.positionInRoot()
                    }
                    .testTag("full_player_surface")) {
                    // Block the retained source from both touch and accessibility. This layer
                    // is removed with the session, including the zero-animation close path.
                    Box(Modifier.fillMaxSize().pointerInput(session) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent().changes.forEach { it.consume() }
                        }
                    })
                    CompositionLocalProvider(
                        LocalPlayerCoverPresentation provides coverPresentation,
                        LocalRetainedPlayerMenuHandoff provides session.moreMenuHandoff,
                    ) {
                    Box(Modifier.fillMaxSize()
                        .sourceInputEnabled(session.gestureOrigin != PlayerSurfaceGestureOrigin.MINI)
                        .roundedBackSurface(backPreview)) {
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        val p = session.progress
                        val scaled = coverPresentation?.takeIf { it.wholePageScaled }?.pagePose()
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = scaled?.scale ?: 1f
                        scaleY = scaled?.scale ?: 1f
                        if (scaled != null) {
                            translationX = scaled.translation.x
                            translationY = scaled.translation.y
                            // Preserve Full's native outline as part of the scaled page. A
                            // fixed physical Mini radius would curve into the small sharp image.
                            shape = screenCorners
                        } else if (coverPresentation?.artworkOnlyScaled == true) {
                            translationX = 0f
                            translationY = 0f
                            shape = screenCorners
                        } else {
                            val bounds = playerSurfaceBounds(session.source, size.width, size.height, p)
                            translationX = bounds.left
                            translationY = bounds.top
                            shape = PlayerSurfaceClip(bounds.width, bounds.height, screenCorners)
                        }
                        clip = true
                        alpha = if (coverPresentation?.awaitingSurfaceDecision == true) 0f
                            else if (coverPresentation?.active?.value == true) 1f
                            else if (session.songLaunch != null) (p / .18f).coerceIn(0f, 1f)
                            else playerControlsReveal(p)
                    }.testTag("player_surface_content").semantics {
                        this[PlayerCoverProgressKey] = session.progress
                        this[PlayerCoverOriginKey] = when {
                            session.cover == null -> "FALLBACK"
                            session.cover?.source?.originToken != null -> "SONG"
                            else -> "MINI"
                        }
                        session.cover?.let { cover ->
                            this[PlayerCoverSourceBoundsKey] = cover.source.boundsInRoot
                            cover.nativeTarget?.let { this[PlayerCoverTargetBoundsKey] = it.bounds }
                            this[PlayerCoverDecisionKey] = "prepared=${cover.source.prepared};decision=${cover.surfaceDecisionMade};accepted=${cover.surfaceSourceInRoot != null};sourceRoot=${cover.source.rootSize};targetRoot=${cover.nativeTarget?.hostSize};joined=${cover.nativeTarget?.hasJoinedMirrors()};uriMatch=${cover.source.uri == song?.albumArtUri?.toString()}"
                        }
                        song?.albumArtUri?.let { this[PlayerCoverUriKey] = it.toString() }
                    }) {
                        if (coverPresentation?.active?.value == true &&
                            (coverPresentation.wholePageScaled || coverPresentation.artworkOnlyScaled)) {
                            // Reports transformed paint geometry without painting a duplicate image.
                            Box(Modifier.fillMaxSize().testTag("player_cover_transition").semantics {
                                if (coverPresentation.renderTarget() != null) {
                                    coverPresentation.pagePose()?.let { this[PlayerCoverBoundsKey] = it.coverBounds }
                                }
                                this[PlayerCoverSourceBoundsKey] = coverPresentation.transition.source.boundsInRoot
                                    .translate(-coverPresentation.hostOrigin)
                                coverPresentation.renderTarget()?.let { this[PlayerCoverTargetBoundsKey] = it.bounds }
                                this[PlayerCoverProgressKey] = coverPresentation.progress()
                                this[PlayerCoverOriginKey] = if (coverPresentation.transition.source.originToken != null) "SONG" else "MINI"
                                coverPresentation.uri?.let { this[PlayerCoverUriKey] = it }
                            })
                        }
                        CapturePlayerPopupBackdrop(owner) { playerCapture ->
                        Box(Modifier.fillMaxSize().testTag("full_player_popup_backdrop_source").then(playerCapture)) {
                        playerSaveableState.SaveableStateProvider(owner) {
                            val sourceOwner = checkNotNull(LocalViewModelStoreOwner.current) as androidx.lifecycle.HasDefaultViewModelProviderFactory
                            val sessionOwner = remember(session, sourceOwner) {
                                com.songguomusic.app.ui.motion.PlayerSessionViewModelOwner(session, sourceOwner)
                            }
                            val immersiveSource = sourceOwner is NavBackStackEntry &&
                                sourceOwner.id == owner && sourceOwner.destination.route == Routes.IMMERSIVE
                            val immersiveLyricsFooter = immersiveSource && session.songLaunch == null &&
                                motion.spatialMotionEnabled
                            val footerDensity = androidx.compose.ui.platform.LocalDensity.current
                            // Match the vertical padding of ImmersivePlaybackCard's controls.
                            val compactFooterInset = with(footerDensity) { 6.dp.roundToPx().toFloat() }
                            val footerEasingBand = with(footerDensity) { 8.dp.toPx() }
                            val observeTransport = if (immersiveSource && session.songLaunch == null &&
                                motion.spatialMotionEnabled) {
                                remember(session) { session::measureImmersiveTransportViewport }
                            } else null
                            val calibrateTransport = observeTransport != null && remember(session) {
                                derivedStateOf {
                                    session.progress == 1f && session.stableProgress == 1f &&
                                        session.targetProgress == 1f && session.gestureOrigin == null
                                }
                            }.value
                            NowPlayingScreen(
                                viewModel = hiltViewModel(sessionOwner),
                                playerViewModel = playerViewModel,
                                moreMenuOpenState = session.moreMenuOpen,
                                initialLyricsSelected = playerLyricsSelected,
                                onLyricsSelectedChange = { playerLyricsSelected = it },
                                canReverseDismissGesture = {
                                    session.present && session.progress > 0f &&
                                        (session.progress < 1f || session.targetProgress < 1f)
                                },
                                onBack = { if (isCurrentOwner(owner)) { preparePlayerReturn(owner, session); session.settle(appScope, 0f, motion) {
                                    closePlayerSession(owner)
                                    if (navController.currentBackStackEntry?.destination?.route == Routes.PLAYER) navigateBack(owner)
                                } } },
                                onOpenImmersive = { openImmersive(fromPlayer = true, expectedOwner = owner) },
                                immersiveButtonScale = { session.immersiveButtonScale },
                                calibrateImmersiveTransportViewport = calibrateTransport,
                                observeImmersiveTransportViewport = observeTransport,
                                immersiveControlsProgress = if (immersiveSource && coverPresentation?.artworkOnlyScaled == true)
                                    ({ if (!playerLyricsSelected && motion.spatialMotionEnabled)
                                        session.immersiveTransportPhase(transportSongKey, transportArtworkUri,
                                            playerHostSize, coverPresentation)
                                    else session.progress }) else null,
                                immersiveLyricsFooterOffset = if (immersiveLyricsFooter) {
                                    { top, bottom, headerBottom ->
                                        val source = session.source
                                        if (!session.inputRetiring || coverPresentation?.artworkOnlyScaled == true ||
                                            coverPresentation?.wholePageScaled == true ||
                                            coverPresentation?.awaitingSurfaceDecision == true ||
                                            coverPresentation?.active?.value == true ||
                                            source == null || source.left < 0f || source.top < 0f ||
                                            source.right > playerHostSize.width || source.bottom > playerHostSize.height ||
                                            !(source.width > 0f && source.height > 0f)
                                        ) Offset.Zero else {
                                            val progress = session.progress
                                            val y = immersiveLyricsFooterTranslation(
                                                progress, source.height, top, bottom, headerBottom,
                                                compactFooterInset, footerEasingBand,
                                            )
                                            // The parent clip narrows about its centre. Match that centre
                                            // so the native controls do not drift or lose their right edge.
                                            if (y == 0f) Offset.Zero else Offset(
                                                (source.width - playerHostSize.width) * .5f * (1f - progress),
                                                y,
                                            )
                                        }
                                    }
                                } else null,
                                onDismissDragStart = {
                                    if (!regrab.pointerActive && session.gestureOrigin != PlayerSurfaceGestureOrigin.MINI) {
                                        preparePlayerReturn(owner, session)
                                        session.beginDrag(PlayerSurfaceGestureOrigin.FULL)
                                    }
                                },
                                onDismissDrag = { distance ->
                                    if (!regrab.pointerActive && session.gestureOrigin == PlayerSurfaceGestureOrigin.FULL)
                                        session.drag(distance, playerHostSize.height * .72f)
                                },
                                onDismissDragEnd = { velocity, cancelled ->
                                    session.takeIf { !regrab.pointerActive && it.gestureOrigin == PlayerSurfaceGestureOrigin.FULL }
                                        ?.endDragTarget(velocity, playerHostSize.height * .72f, cancelled)?.let { target ->
                                        session.settle(appScope, target, motion) {
                                            closePlayerSession(owner)
                                            if (navController.currentBackStackEntry?.destination?.route == Routes.PLAYER) navigateBack(owner)
                                        }
                                    }
                                },
                            )
                        }
                        }
                        }
                    }
                    }
                    }
                }
                // Keep the same Canvas and screen origin through Full's movable host.
                // This carrier stays above Full and outside its sampled body, while
                // the owning navigation entry remains below the child artist page.
                PageMenuUnderlay(owner)
                }
            }
            }
            // Retaining the page keeps its state, not ownership of an unfinished gesture.
            val rootInputActive = rootInputReady && !playerOwnsInput
            val rootPagerInputAllowed = rootPagerUserInputEnabled(
                rootInputActive, homeSearchActive || homeModuleTrayVisible, accountOwnsInput, librarySearchActive,
                immersiveInteractionActive && immersivePlayerVisible,
            )
            // Search cancellation publishes its input release synchronously.
            // Read those state holders at the next DOWN, before Root recomposes.
            val rootTapAllowedNow = rememberUpdatedState<() -> Boolean> {
                rootPagerUserInputEnabled(rootInputActive, homeSearchActive || homeModuleTrayVisible, accountOwnsInput,
                    librarySearchActive, immersiveInteractionActive && immersivePlayerVisible)
            }
            // Covered pager scroll settlement is owned by the single rootPagerCovered LaunchedEffect above
            // so opening the Account card mid-transition finishes landing cleanly instead of freezing halfway.
            val libraryPage = SongChromeDestination.Library.ordinal
            val archivePage = SongChromeDestination.Archive.ordinal
            val settledLibrary by remember(topLevelPagerState) {
                derivedStateOf { topLevelPagerState.settledPage == libraryPage }
            }
            val adjacentArchivePath by remember(topLevelPagerState) {
                derivedStateOf {
                    settledLibrary && topLevelPagerState.currentPage in libraryPage..archivePage &&
                        topLevelPagerState.targetPage in libraryPage..archivePage
                }
            }
            val observationLeaseUsed = remember(rootEntry?.id, settledLibrary) { mutableStateOf(false) }
            if (adjacentArchivePath && rootDirectDraw && rootPagerInputAllowed && !rootCardState.present &&
                !playerTransitionVisible && !queueSurfacePresent && !queueOwnsInput && !rootAccountsVisible) {
                val coverReader = rootEntry?.let { hiltViewModel<HomeListeningWallViewModel>(viewModelStoreOwner = it) }
                LaunchedEffect(coverReader, appLifecycle, observationLeaseUsed) {
                    if (coverReader == null) return@LaunchedEffect
                    appLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
                        // Search, an overlay, or a pause may cancel this lease. Only a new Library visit can rearm it.
                        if (!observationLeaseUsed.value) {
                            observationLeaseUsed.value = true
                            coverReader.retainCompletedMonthObservation(LocalDate.now())
                        }
                    }
                }
            }
            val renderRootBody: @Composable () -> Unit = {
                        val bodyOwner = (LocalViewModelStoreOwner.current as? NavBackStackEntry)?.id
                        // Both pager surfaces share the root entry's real account controller.
                        val accountViewModel = requireNotNull(rootAccountViewModel)
                        ProgressivePagerMotion(topLevelPagerState) {
                        val childOverscrollFactory = LocalOverscrollFactory.current
                        val wallHandoff = com.songguomusic.app.ui.motion.rememberHomeWallPagerHandoff(topLevelPagerState, motion) {
                            rootTapAllowedNow.value() && !queueOwnsInputNow()
                        }
                        // Native horizontal stretch can outlive its scroll mutation and claim
                        // later taps as immediate drags. Pager travel still uses native physics;
                        // only its edge stretch is disabled. Child lists keep their own effects.
                        CompositionLocalProvider(LocalOverscrollFactory provides null,
                            com.songguomusic.app.ui.motion.LocalHomeWallPagerHandoff provides wallHandoff,
                            LocalDecorativeMotionAllowed provides
                            (isTopLevelRoute && !playerOwnsInput && !accountOwnsInput &&
                                !homeSearchActive && !librarySearchActive && !homeModuleTrayVisible &&
                                LocalDecorativeMotionAllowed.current)) {
                        val pageFling = com.songguomusic.app.ui.motion.rememberSongPagerFlingBehavior(topLevelPagerState, motion)
                        HorizontalPager(
                            state = topLevelPagerState,
                            flingBehavior = pageFling,
                            pageNestedScrollConnection = com.songguomusic.app.ui.motion.rememberSongPagerNestedScrollConnection(
                                topLevelPagerState, pageFling, wallHandoff),
                            userScrollEnabled = rootPagerInputAllowed,
                            modifier = Modifier.fillMaxSize().captureHomeWallPagerDrag(wallHandoff)
                                .nestedScroll(chromeScrollMotion.nestedScrollConnection),
                            beyondViewportPageCount = RootPagerBeyondViewportPageCount,
                        ) { page ->
                            Box(Modifier.fillMaxSize().drawWithContent {
                                val visibleOrMoving = page == topLevelPagerState.currentPage ||
                                    topLevelPagerState.isScrollInProgress ||
                                    topLevelPagerDragged.value ||
                                    pagerTapRecovery.hasSynchronousHorizontalTouch ||
                                    topLevelPagerState.currentPage != topLevelPagerState.settledPage ||
                                    topLevelPagerState.currentPage != topLevelPagerState.targetPage ||
                                    topLevelPagerState.currentPageOffsetFraction != 0f
                                if (visibleOrMoving) drawContent()
                            }) {
                            ProgressivePagerPage(
                                pager = topLevelPagerState,
                                page = page,
                                allowDeferredMount = rootDirectDraw && rootPagerInputAllowed && motion.spatialMotionEnabled,
                                hasHorizontalTouch = { pagerTapRecovery.hasSynchronousHorizontalTouch },
                            ) {
                            CompositionLocalProvider(LocalOverscrollFactory provides childOverscrollFactory,
                                com.songguomusic.app.ui.motion.LocalPagerTapRecovery provides
                                    com.songguomusic.app.ui.motion.rememberPagerTapRecoveryContext(
                                        controller = pagerTapRecovery,
                                        page = page,
                                        owner = bodyOwner,
                                        allowed = { rootTapAllowedNow.value() && !queueOwnsInputNow() && isCurrentOwner(bodyOwner) },
                                        dispatch = { gestureId, targetPage, action ->
                                            val expectedGesture = gestureId ?: pagerTapRecovery.currentGestureId
                                            fun stillOwned(): Boolean = rootTapAllowedNow.value() && !queueOwnsInputNow() &&
                                                isCurrentOwner(bodyOwner) &&
                                                (expectedGesture == null || pagerTapRecovery.isCurrentGesture(expectedGesture))
                                            if (stillOwned()) {
                                                if (!topLevelPagerState.isScrollInProgress &&
                                                    topLevelPagerState.currentPage == targetPage &&
                                                    topLevelPagerState.currentPageOffsetFraction == 0f) {
                                                    action()
                                                } else appScope.launch {
                                                    if (!stillOwned()) return@launch
                                                    // A deliberate short tap takes over the actual hit page.
                                                    // Finish its small remaining travel before opening an
                                                    // inline overlay that would otherwise stop at a partial page.
                                                    if (com.songguomusic.app.ui.motion.alignRootPagerForTap(
                                                        pager = topLevelPagerState,
                                                        targetPage = targetPage,
                                                        durationMillis = motion.durationMillis(90).coerceAtMost(90),
                                                        isCurrent = { stillOwned() },
                                                    )) {
                                                        withFrameNanos { }
                                                        if (stillOwned()) action()
                                                    }
                                                }
                                            }
                                        },
                                    ),
                                LocalDemoGlassRasterScale provides .5f,
                                // Retained Root chrome keeps its appearance while covered or travelling.
                                // Input and accessibility ownership remain gated independently.
                                com.songguomusic.app.ui.components.LocalKeepCoveredChromeAppearance provides true,
                                LocalDecorativeMotionAllowed provides
                                (LocalDecorativeMotionAllowed.current && page == topLevelPagerState.currentPage)) {
                            when (page) {
                                0 -> CompositionLocalProvider(
                                    com.songguomusic.app.ui.components.chrome.LocalRootArchiveSelectedRim provides rootHomeRim,
                                ) { HomeScreen(
                                    onOpenPlayer = { navigateTo(Routes.PLAYER, bodyOwner) },
                                    onOpenDaily = { source, collection ->
                                        val route = if (source == MusicSource.NETEASE) Routes.recommendation(source, collection.name)
                                            else Routes.daily(source)
                                        openCardPage(route, dailyCardSourceKey(source.name, collection.name), bodyOwner)
                                    },
                                    onOpenListeningHistory = { openCardPage(Routes.LISTENING_HISTORY, ListeningCardSourceKey, bodyOwner) },
                                    onOpenImmersive = { openImmersive(fromPlayer = false, expectedOwner = bodyOwner) },
                                    onContentReady = { homeContentReady = it },
                                    onSearchVisibilityChanged = { if (it) finishRetiringRootCard(); homeSearchActive = it },
                                    onTrayVisibilityChanged = { homeModuleTrayVisible = it },
                                    onOpenMusicLibrary = { showTopLevelPage(1) },
                                    searchViewModel = topLevelSearchViewModel,
                                    accountViewModel = accountViewModel,
                                    onScrollAtTopChanged = { rootScrollAtTop[0] = it },
                                    isPageActive = isTopLevelRoute && !accountOwnsInput && topLevelPagerState.currentPage == 0 && !playerOwnsInput,
                                    isBackdropExposed = isTopLevelRoute && homeBackdropExposed && !playerTransitionVisible,
                                    playbackGlassColor = miniBarColor,
                                    backgroundArtworkUri = song?.albumArtUri,
                                    contentBottomPadding = topLevelContentBottomPadding,
                                    browseBottomPadding = homeBrowseBottomPadding,
                                    onOpenPluginPlaylist = { playlist ->
                                        openCardPage(Routes.platformPlaylist(playlist),
                                            playlistCardSourceKey(playlist.source.name, playlist.id), bodyOwner)
                                    },
                                ) }
                                1 -> {
                                    RetainRootLibraryForSettingsReturn(
                                        pager = topLevelPagerState,
                                        owner = bodyOwner,
                                        enabled = rootDirectDraw && rootPagerInputAllowed && motion.spatialMotionEnabled,
                                        dockSettingsRequest = { pagerPageRequests.dockTarget == SongChromeDestination.Settings.ordinal },
                                    )
                                    MineScreen(
                                        viewModel = accountViewModel,
                                        onScrollAtTopChanged = { rootScrollAtTop[1] = it },
                                        onOpenHome = { showTopLevelPage(0) },
                                        onOpenSourceLogin = { selection ->
                                            if (isCurrentOwner(bodyOwner)) {
                                                sourceLoginRequest = selection
                                                openRootAccounts()
                                            }
                                        },
                                        onOpenPlayer = { navigateTo(Routes.PLAYER, bodyOwner) },
                                        searchViewModel = topLevelSearchViewModel,
                                        onSearchVisibilityChanged = { if (it) finishRetiringRootCard(); librarySearchActive = it },
                                        isPageActive = isTopLevelRoute && !accountOwnsInput && libraryPagerExposed && !playerOwnsInput,
                                        skipRetainedPageDraw = if (
                                            rootDirectDraw && rootPagerInputAllowed &&
                                            !rootCardState.present && !playerTransitionVisible
                                        ) {
                                            {
                                                // Keep the retained page ready for the first frame of horizontal travel.
                                                val homePage = SongChromeDestination.Home.ordinal
                                                !topLevelPagerState.isScrollInProgress &&
                                                    topLevelPagerState.currentPage == homePage &&
                                                    topLevelPagerState.settledPage == homePage &&
                                                    topLevelPagerState.targetPage == homePage &&
                                                    topLevelPagerState.currentPageOffsetFraction == 0f
                                            }
                                        } else null,
                                        onOpenLibrary = { openCardPage(Routes.LIBRARY, LibraryCardSourceKey, bodyOwner) },
                                        onOpenLocalAlbum = { openLocalLibraryDetail(it.stableKey, bodyOwner) },
                                        onOpenLocalArtist = { openLocalLibraryDetail(it.stableKey, bodyOwner) },
                                        onOpenPlaylist = { id -> openCardPage(Routes.playlist(id), playlistCardSourceKey("LOCAL", id.toString()), bodyOwner) },
                                        onOpenNeteasePlaylist = { id -> openCardPage(Routes.neteasePlaylist(id), playlistCardSourceKey("NETEASE", id.toString()), bodyOwner) },
                                        onOpenPlatformPlaylist = { playlist ->
                                            openCardPage(Routes.platformPlaylist(playlist),
                                                playlistCardSourceKey(playlist.source.name, playlist.id), bodyOwner)
                                        },
                                        onOpenSettings = {
                                            if (isCurrentOwner(bodyOwner)) {
                                                showTopLevelPage(SongChromeDestination.Settings.ordinal)
                                            }
                                        },
                                        playbackGlassColor = miniBarColor,
                                        contentBottomPadding = topLevelContentBottomPadding,
                                        browseBottomPadding = homeBrowseBottomPadding,
                                    )
                                }
                                2 -> {
                                    val libraryPage = SongChromeDestination.Library.ordinal
                                    val homePage = SongChromeDestination.Home.ordinal
                                    fun canStayDeferred(firstHomeDrag: Boolean) = shouldDeferHiddenRootArchive(
                                        firstHomeDrag = firstHomeDrag,
                                        rootInputAvailable = isTopLevelRoute && rootPagerInputAllowed,
                                        archiveWasComposed = archiveWasComposed.value,
                                        archiveExposed = archivePagerExposed,
                                        currentIsHome = topLevelPagerState.currentPage == homePage,
                                        settledIsHome = topLevelPagerState.settledPage == homePage,
                                        targetIsHomeOrLibrary = topLevelPagerState.targetPage == homePage ||
                                            topLevelPagerState.targetPage == libraryPage,
                                    )
                                    // Hold through the reverse/UP of this specific first gesture.
                                    val insertedByHomeDrag = remember(topLevelPagerState) {
                                        canStayDeferred(pagerTapRecovery.hasSynchronousHorizontalTouch)
                                    }
                                    val deferArchiveBody = canStayDeferred(insertedByHomeDrag)
                                    // This slot can enter the Pager as an extra page while Home moves
                                    // to Library. Its body is not needed for that trip's live pixels.
                                    var archiveBodyPrepared by remember(topLevelPagerState, deferArchiveBody) {
                                        mutableStateOf(
                                            topLevelPagerState.settledPage != SongChromeDestination.Home.ordinal ||
                                                topLevelPagerState.targetPage != libraryPage ||
                                                topLevelPagerDragged.value,
                                        )
                                    }
                                    val needsArchiveBody = if (deferArchiveBody) false else if (archiveBodyPrepared) true else {
                                        val needed by remember(topLevelPagerState) {
                                            derivedStateOf {
                                                archivePagerExposed || topLevelPagerState.isScrollInProgress &&
                                                    (topLevelPagerDragged.value ||
                                                        topLevelPagerState.targetPage > libraryPage)
                                            }
                                        }
                                        needed
                                    }
                                    if (needsArchiveBody) {
                                        if (!archiveBodyPrepared) SideEffect { archiveBodyPrepared = true }
                                        val archiveSlot = rememberRootArchiveRetentionSlot(
                                            archiveRetention, topLevelPagerState, bodyOwner,
                                            rootDirectDraw && rootPagerInputAllowed && motion.spatialMotionEnabled,
                                        ) { rootTapAllowedNow.value() && !queueOwnsInputNow() && isCurrentOwner(bodyOwner) }
                                        if (archiveSlot.showArchiveBody.value) {
                                            if (!archiveWasComposed.value) {
                                                SideEffect { archiveWasComposed.value = true }
                                            }
                                            key(archiveSlot.bodyEpoch.intValue) {
                                                CompositionLocalProvider(LocalRootArchiveRetentionSlot provides archiveSlot) {
                                                    RootArchivePage(
                                                        playbackGlassColor = miniBarColor,
                                                        selectedRim = rootArchiveRim,
                                                        isPageActive = isTopLevelRoute && !accountOwnsInput && archivePagerExposed && !playerOwnsInput,
                                                        ownsBack = isTopLevelRoute && !accountOwnsInput && topLevelPagerState.currentPage == 2 && !playerOwnsInput,
                                                        onBack = { showTopLevelPage(0) },
                                                        onOpenPlayer = { navigateTo(Routes.PLAYER, bodyOwner) },
                                                        onScrollAtTopChanged = { rootScrollAtTop[2] = it },
                                                        contentBottomPadding = topLevelContentBottomPadding,
                                                        browseBottomPadding = homeBrowseBottomPadding,
                                                    )
                                                }
                                            }
                                        } else {
                                            Box(Modifier.fillMaxSize())
                                        }
                                    } else {
                                        Box(Modifier.fillMaxSize())
                                    }
                                }
                                3 -> SettingsScreen(
                                    updateViewModel = updateViewModel,
                                    playbackGlassColor = miniBarColor,
                                    topLevelPage = true,
                                    pageActive = isTopLevelRoute && !accountOwnsInput && !playerOwnsInput &&
                                        topLevelPagerState.currentPage == SongChromeDestination.Settings.ordinal,
                                    pageRetained = (isTopLevelRoute || currentRoute == Routes.DOWNLOADS || currentRoute == Routes.PLAYER) &&
                                        topLevelPagerState.settledPage == SongChromeDestination.Settings.ordinal,
                                    contentBottomPadding = remember(homeMiniHeight) {
                                        songChromeMiniBottomPadding(0f) + homeMiniHeight + 10.dp
                                    },
                                    collapsedBottomPadding = remember(homeMiniHeight) {
                                        songChromeMiniBottomPadding(1f) + homeMiniHeight + 10.dp
                                    },
                                    browseBottomPadding = homeBrowseBottomPadding,
                                    onScrollAtTopChanged = { rootScrollAtTop[3] = it },
                                    topLevelOverviewIdle = rootSettingsOverviewIdle,
                                    onOpenDownloads = {
                                        if (isCurrentOwner(bodyOwner)) {
                                            finishRetiringRootCard()
                                            navController.navigate(Routes.DOWNLOADS) { launchSingleTop = true }
                                        }
                                    },
                                    debugOpenCategory = if (com.songguomusic.app.BuildConfig.DEBUG) debugSettingsCategory else null,
                                    debugOpenCategoryToken = if (com.songguomusic.app.BuildConfig.DEBUG) debugSettingsCategoryToken else 0,
                                    debugOpenDedicatedLoginToken = if (com.songguomusic.app.BuildConfig.DEBUG) debugOpenDedicatedLoginToken else 0,
                                    debugDedicatedAction = if (com.songguomusic.app.BuildConfig.DEBUG) debugDedicatedAction else null,
                                    debugDedicatedActionToken = if (com.songguomusic.app.BuildConfig.DEBUG) debugDedicatedActionToken else 0,
                                    onDismiss = { showTopLevelPage(SongChromeDestination.Home.ordinal) },
                                )

                            }
                        }
                        }
                        }
                        }
                        }
                        }
            }
            val cardUnderlayLayer = rememberGraphicsLayer()
            val cardUnderlay = remember(cardUnderlayLayer) {
                CoverBackdrop(cardUnderlayLayer, allowHalfFilterSampling = true)
            }
            val foregroundMenuVisible = foregroundMenuOwner?.let {
                surfaceSource.inlineMenus.forHost(it, foreground = true).isNotEmpty()
            } == true
            val rootButtonCardBackdrop = cardUnderlay.takeIf { android.os.Build.VERSION.SDK_INT >= 31 }
            DisposableEffect(surfaceSource, rootButtonCardBackdrop) {
                surfaceSource.inlineMenus.rootButtonCardBackdrop = rootButtonCardBackdrop
                onDispose {
                    if (surfaceSource.inlineMenus.rootButtonCardBackdrop === rootButtonCardBackdrop) {
                        surfaceSource.inlineMenus.rootButtonCardBackdrop = null
                    }
                }
            }
            var actionNoticePresent by remember { mutableStateOf(false) }
            val buttonCardBackdrop = rootButtonCardBackdrop.takeIf {
                rootCardState.present || rootAccountsVisible || showQueue || queueSourceReturnPending ||
                    queueSurfacePresent || foregroundMenuVisible || actionNoticePresent ||
                    surfaceSource.inlineMenus.hasStandaloneBackdropConsumers
            }
            if (rootImmersiveEntryOverlay != null) {
                val overlayDensity = androidx.compose.ui.platform.LocalDensity.current
                val statusBarTopPx = WindowInsets.statusBars.getTop(overlayDensity).toFloat()
                val topSafeBottomPx = statusBarTopPx + with(overlayDensity) { 108.dp.toPx() }
                val bottomApronPx = with(overlayDensity) { 40.dp.toPx() }
                SideEffect { rootImmersiveEntryOverlay.bottomApronPx = bottomApronPx }
                val canProjectImmersiveEntry by rememberUpdatedState<() -> Boolean> {
                    val homePage = SongChromeDestination.Home.ordinal
                    rootDirectDraw && rootInputActive && rootWindowInfo.isWindowFocused &&
                        motion.spatialMotionEnabled && !playerTransitionVisible &&
                        buttonCardBackdrop == null && !foregroundMenuVisible && !accountOwnsInput &&
                        !settingsPopupVisible && !homeModuleTrayVisible && !actionNoticePresent &&
                        !homeSearchActive && !librarySearchActive && !immersiveRouteVisible &&
                        routeChromeMotion.value() == 1f && !topLevelPagerState.isScrollInProgress &&
                        !topLevelPagerDragged.value &&
                        topLevelPagerState.currentPage == homePage && topLevelPagerState.targetPage == homePage &&
                        topLevelPagerState.settledPage == homePage && topLevelPagerState.currentPageOffsetFraction == 0f
                }
                val topSafeBottomReader by rememberUpdatedState<() -> Float> { topSafeBottomPx }
                val bottomChromeTopReader by rememberUpdatedState<() -> Float> {
                    miniSourceCardBounds?.top ?: Float.NaN
                }
                val requireBottomChromeReader by rememberUpdatedState<() -> Boolean> { showMiniPlayer }
                DisposableEffect(rootImmersiveEntryOverlay, rootHomeRim) {
                    val ready = { canProjectImmersiveEntry() }
                    val topSafe = { topSafeBottomReader() }
                    val chromeTop = { bottomChromeTopReader() }
                    val requireChrome = { requireBottomChromeReader() }
                    val outsideSamples = rootHomeRim?.let { rim -> { target: Rect -> rim.isOutsideGlassSamples(target) } }
                    rootImmersiveEntryOverlay.pageReady = ready
                    rootImmersiveEntryOverlay.topSafeBottomProvider = topSafe
                    rootImmersiveEntryOverlay.bottomChromeTopProvider = chromeTop
                    rootImmersiveEntryOverlay.requireBottomChromeTop = requireChrome
                    rootImmersiveEntryOverlay.outsideGlassSamplesProvider = outsideSamples
                    onDispose {
                        if (rootImmersiveEntryOverlay.pageReady === ready) rootImmersiveEntryOverlay.pageReady = null
                        if (rootImmersiveEntryOverlay.topSafeBottomProvider === topSafe) {
                            rootImmersiveEntryOverlay.topSafeBottomProvider = null
                        }
                        if (rootImmersiveEntryOverlay.bottomChromeTopProvider === chromeTop) {
                            rootImmersiveEntryOverlay.bottomChromeTopProvider = null
                        }
                        if (rootImmersiveEntryOverlay.requireBottomChromeTop === requireChrome) {
                            rootImmersiveEntryOverlay.requireBottomChromeTop = null
                        }
                        if (rootImmersiveEntryOverlay.outsideGlassSamplesProvider === outsideSamples) {
                            rootImmersiveEntryOverlay.outsideGlassSamplesProvider = null
                        }
                    }
                }
            }
            if (rootHomeRim != null) {
                val canMoveHomeRim by rememberUpdatedState<() -> Boolean> {
                    val homePage = SongChromeDestination.Home.ordinal
                    rootDirectDraw && rootInputActive && rootWindowInfo.isWindowFocused &&
                        motion.spatialMotionEnabled && dockAccountHaloOpacity() > .001f &&
                        !playerTransitionVisible &&
                        buttonCardBackdrop == null && !foregroundMenuVisible && !accountOwnsInput && !settingsPopupVisible &&
                        !homeModuleTrayVisible && !actionNoticePresent && !homeSearchActive && !librarySearchActive &&
                        routeChromeMotion.value() == 1f && !topLevelPagerState.isScrollInProgress && !topLevelPagerDragged.value &&
                        topLevelPagerState.currentPage == homePage && topLevelPagerState.targetPage == homePage &&
                        topLevelPagerState.settledPage == homePage && topLevelPagerState.currentPageOffsetFraction == 0f
                }
                DisposableEffect(rootHomeRim) {
                    val ready = { canMoveHomeRim() }
                    rootHomeRim.peerGeometryReady = ready
                    onDispose { if (rootHomeRim.peerGeometryReady === ready) rootHomeRim.peerGeometryReady = null }
                }
            }
            if (rootArchiveRim != null) {
                val canMoveRim by rememberUpdatedState<() -> Boolean> {
                    val archivePage = SongChromeDestination.Archive.ordinal
                    rootDirectDraw && rootInputActive && rootWindowInfo.isWindowFocused &&
                        motion.spatialMotionEnabled && dockAccountHaloOpacity() > .001f &&
                        !playerTransitionVisible &&
                        buttonCardBackdrop == null && !foregroundMenuVisible && !accountOwnsInput && !settingsPopupVisible &&
                        !homeModuleTrayVisible && !actionNoticePresent && !homeSearchActive && !librarySearchActive &&
                        routeChromeMotion.value() == 1f && !topLevelPagerState.isScrollInProgress && !topLevelPagerDragged.value &&
                        topLevelPagerState.currentPage == archivePage && topLevelPagerState.targetPage == archivePage &&
                        topLevelPagerState.settledPage == archivePage && topLevelPagerState.currentPageOffsetFraction == 0f
                }
                DisposableEffect(rootArchiveRim) {
                    val ready = { canMoveRim() }
                    rootArchiveRim.peerGeometryReady = ready
                    onDispose { if (rootArchiveRim.peerGeometryReady === ready) rootArchiveRim.peerGeometryReady = null }
                }
            }
            val barTransfer = immersiveCatalogBar
            val externalBarEntry = if (linkedHomeImmersiveBar || barTransfer != null) {
                (visibleEntries + allEntries).lastOrNull {
                    it.destination.route == Routes.IMMERSIVE && (barTransfer == null || barTransfer.sourceOwner == it.id)
                }
            } else null
            // Record this screen before drawing its foreground cards. The live bars
            // are part of the sample and still read the original page body.
            CompositionLocalProvider(
                LocalRootButtonCardBackdrop provides rootButtonCardBackdrop,
                LocalRootImmersiveEntryOverlay provides rootImmersiveEntryOverlay,
            ) {
            Box(Modifier.fillMaxSize().then(
                buttonCardBackdrop?.let { Modifier.captureGlassBackdrop(it) } ?: Modifier,
            )) {
            val skipRootBodyCapture: () -> Boolean = {
                !linkedHomeImmersiveBar && immersiveRouteVisible &&
                    immersiveScenePresence.value >= 0.999f && !playerTransitionVisible &&
                    buttonCardBackdrop == null && !showQueue && !queueSurfacePresent
            }
            CaptureCoverBackdrop(popupSource = false, skipCapture = skipRootBodyCapture) { capture ->
            val currentPlayerVisible = rememberUpdatedState<(String) -> Boolean> { owner -> playerSessions[owner]?.present == true }
            val stablePlayerVisible = remember { { owner: String -> currentPlayerVisible.value(owner) } }
            val currentPlayerInputActive = rememberUpdatedState<(String) -> Boolean> { owner ->
                playerSessions[owner]?.let { it.present && !it.inputRetiring } == true
            }
            val stablePlayerInputActive = remember { { owner: String -> currentPlayerInputActive.value(owner) } }
            val currentPlayerNavHost = rememberUpdatedState<(String) -> Boolean> { owner ->
                playerSurfaceHost(owner) == PlayerSurfaceHost.NAVIGATION
            }
            val stablePlayerNavHost = remember { { owner: String -> currentPlayerNavHost.value(owner) } }
            val currentCatalogPlaybackBar = rememberUpdatedState<@Composable (String, Modifier) -> Unit> { owner, modifier ->
                if ((catalogLocalMiniOwners[owner] == true || catalogPickerPageHandoffs[owner] != null) &&
                    immersiveCatalogBar == null &&
                    owner != LocalArtistPickerPlaybackOwner.current) {
                    val session = playerSessions[owner]?.takeIf { it.present }
                    val holdingMiniGesture = session?.gestureOrigin == PlayerSurfaceGestureOrigin.MINI
                    val awaitingCover = session?.cover?.surfaceDecisionMade == false
                    val interactive = owner == playerOwner && (session == null || session.inputRetiring || holdingMiniGesture)
                    miniPlayerContent(owner,
                        modifier.testTag("mini_player").navigationBarsPadding()
                            .padding(start = PlaybackDockHorizontalPadding, end = PlaybackDockHorizontalPadding,
                                top = 8.dp, bottom = miniPlayerBottomPaddingTargetDp().dp)
                            .onGloballyPositioned { if (owner == playerOwner) miniSourceCardBounds = it.boundsInRoot() }
                            .graphicsLayer { alpha = if (awaitingCover) 1f else
                                1f - playerControlsReveal(session?.progress ?: 0f) }
                            .sourceInputEnabled(interactive)
                            .then(if (interactive) Modifier else Modifier.clearAndSetSemantics { }),
                        false, { true }, false)
                }
            }
            val stableCatalogPlaybackBar = remember<@Composable (String, Modifier) -> Unit> {
                { owner, modifier -> currentCatalogPlaybackBar.value(owner, modifier) }
            }
            val currentPlayerSurface = rememberUpdatedState<@Composable (String) -> Unit> { owner ->
                if (playerSessions[owner]?.present == true) {
                    // Observe the real composed host, not only Navigation's separately
                    // collected visible-entry flow, before parking this same owner.
                    DisposableEffect(owner) {
                        navigationPlayerHosts[owner] = (navigationPlayerHosts[owner] ?: 0) + 1
                        onDispose {
                            val remaining = (navigationPlayerHosts[owner] ?: 1) - 1
                            if (remaining <= 0) navigationPlayerHosts.remove(owner)
                            else navigationPlayerHosts[owner] = remaining
                        }
                    }
                    if (playerSurfaceHost(owner) == PlayerSurfaceHost.NAVIGATION) renderPlayerSurface(owner)
                }
            }
            val stablePlayerSurface = remember<@Composable (String) -> Unit> {
                { owner -> currentPlayerSurface.value(owner) }
            }
            CompositionLocalProvider(
                LocalPlayerSurfaceVisible provides stablePlayerVisible,
                LocalPlayerSurfaceInputActive provides stablePlayerInputActive,
                LocalPlayerSurfaceNavigationHost provides stablePlayerNavHost,
                LocalOwnerInlineMenuExclusion provides playerOwner.takeIf {
                    playerSession != null && !currentPlayerInsideNavigation
                },
                // Ordinary dock routes share the floating Mini. Full/picker sources
                // keep their original real page-local carrier and return underlay.
                LocalCatalogPlaybackBar provides stableCatalogPlaybackBar,
                LocalPlayerSurface provides stablePlayerSurface,
            ) {
            // Record the real Root and moving NavHost together. The stable Root is
            // now drawn outside its projection; capturing just NavHost would give
            // the Mini/Tab/independent windows an empty Root backdrop.
            val commentsBodyBasisCache = remember { arrayOfNulls<com.songguomusic.app.ui.components.MenuBackdropBasis>(1) }
            val rootOccludedByFullPlayer: () -> Boolean = {
                val session = playerSession
                session != null && session.present && !session.inputRetiring &&
                    session.progress >= 0.999f && session.targetProgress >= 0.999f &&
                    session.gestureOrigin == null &&
                    session.backPreviewFraction <= 0.0001f &&
                    !nativeBackGesture.dragging &&
                    session.cover?.surfaceDecisionMade != false &&
                    playerOwner?.let { playerSurfaceHost(it) == PlayerSurfaceHost.FLOATING } == true &&
                    buttonCardBackdrop == null
            }
            val windowFocusedForRaster = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
            val idleRootBodyEligible by remember(
                currentRoute, currentEntryLifecycle, commentsBodyEntry, visibleEntries,
                topLevelPagerState, playerTransitionVisible, immersiveRouteVisible,
                homeSearchActive, librarySearchActive, accountOwnsInput, showQueue,
                homeModuleTrayVisible, buttonCardBackdrop, windowFocusedForRaster, rootBodyActivity,
            ) {
                derivedStateOf {
                    android.os.Build.VERSION.SDK_INT >= 33 &&
                        currentRoute == Routes.ROOT &&
                        windowFocusedForRaster &&
                        currentEntryLifecycle == androidx.lifecycle.Lifecycle.State.RESUMED &&
                        commentsBodyEntry != null && visibleEntries.isNotEmpty() &&
                        visibleEntries.all { it.id == commentsBodyEntry.id } &&
                        !playerTransitionVisible &&
                        !immersiveRouteVisible &&
                        !homeSearchActive && !librarySearchActive &&
                        !accountOwnsInput && !showQueue && !homeModuleTrayVisible &&
                        buttonCardBackdrop == null &&
                        !nativeBackGesture.dragging &&
                        !topLevelPagerState.isScrollInProgress &&
                        topLevelPagerState.currentPageOffsetFraction == 0f &&
                        !rootBodyActivity.isBusy
                }
            }
            UpdateCommentsBodyRasterPolicy(rootBodyBackdrop, rasterizeCommentsBodyState,
                selectedCommentsRequest, commentsBodyEnvironmentEligible, idleRootBodyEligible, rootBodyActivity)
            Box(Modifier.fillMaxSize().testTag("root_body_backdrop_source")
                .drawWithContent {
                    // When floating Full Player is 100% opaque and settled, skip recording/drawing
                    // the completely occluded Root/NavHost tree; the first drag-down pixel resumes immediately.
                    if (rootOccludedByFullPlayer()) return@drawWithContent
                    // Reuse B for the approved tuning or selected-album comment request.
                    // Their travelling parent and child remain outside this producer.
                    // Do not observe this producer's content/recapture/geometry signals here.
                    val rasterizeCommentsBody = rasterizeCommentsBodyState.value
                    val layer = rootBodyBackdrop?.layer
                    val width = size.width
                    val height = size.height
                    val bounded = width.isFinite() && height.isFinite() &&
                        width > 0f && height > 0f && width <= 4096f && height <= 4096f &&
                        kotlin.math.ceil(width.toDouble()).toLong() *
                        kotlin.math.ceil(height.toDouble()).toLong() * 4L <= 20L * 1024L * 1024L
                    val coordinates = if (rasterizeCommentsBody) rootBodyBackdrop?.coordinates else null
                    val ownerView = if (rasterizeCommentsBody) rootBodyBackdrop?.ownerView else null
                    val attached = coordinates?.isAttached == true && ownerView === commentsBodyOwnerView &&
                        ownerView?.isAttachedToWindow == true
                    val basis = if (attached) coordinates?.liveMenuBasis(commentsBodyBasisCache[0]).also { commentsBodyBasisCache[0] = it } else null
                    val unitIntegerBasis = basis != null &&
                        basis.x == Offset(1f, 0f) && basis.y == Offset(0f, 1f) &&
                        basis.origin.x % 1f == 0f && basis.origin.y % 1f == 0f
                    val sourceSize = if (attached) coordinates?.size else null
                    val sameRecordedSize = sourceSize != null && layer?.size == sourceSize &&
                        sourceSize.width.toFloat() == width && sourceSize.height.toFloat() == height
                    if (attached) ownerView?.getLocationOnScreen(commentsBodyOwnerLocation)
                    val fullViewport = attached && basis != null &&
                        basis.origin == Offset(commentsBodyOwnerLocation[0].toFloat(), commentsBodyOwnerLocation[1].toFloat()) &&
                        ownerView?.width?.toFloat() == width && ownerView?.height?.toFloat() == height
                    val strategy = if (rasterizeCommentsBody && bounded && unitIntegerBasis &&
                        sameRecordedSize && fullViewport) LayerCompositingStrategy.Offscreen
                        else LayerCompositingStrategy.Auto
                    if (layer != null && layer.compositingStrategy != strategy)
                        layer.compositingStrategy = strategy
                    drawContent()
                }.then(capture)) {
            if (rootEntry != null) {
                CompositionLocalProvider(
                    com.songguomusic.app.ui.components.LocalRootBodyActivityTracker provides rootBodyActivity,
                ) {
                val rootInteractive = rootInputActive
                // This real layout and its remembered body never move into a NavHost slot.
                // Stable Root draws here; moving Root is recorded for NavRoot to project. The
                // producer owns independent background/popup captures, so its glass cannot
                // read back the projection's capture or include retained Full/menu chrome.
                Box(Modifier.fillMaxSize()
                    .testTag(if (rootInNavigation) "retained_root_host" else "retained_root_parking")
                    .drawWithContent {
                        if (rootDirectDraw) drawContent()
                        else if (rootInNavigation) {
                            rootSceneLayer.record {
                                this@drawWithContent.drawContent()
                            }
                            rootSceneFrames.didRecord()
                        }
                    }
                    .sourceInputEnabled(rootInteractive)
                    .observePagerTapRecovery(
                        controller = pagerTapRecovery,
                        pagerBusy = { topLevelPagerState.isScrollInProgress },
                        allowed = { rootTapAllowedNow.value() && !queueOwnsInputNow() },
                        onUserInput = { busyAtDown ->
                            // A real uncovered Root gesture now owns this input stream.
                            // Retire the old Settings paint before Pager or its leaf acts.
                            finishRetiringRootCard()
                            archiveRetention.release()
                            pagerPageRequests.onUserInput(busyAtDown)
                        },
                    )
                    .then(if (rootInteractive) Modifier else Modifier.clearAndSetSemantics { invisibleToUser() })) {
                    androidx.compose.runtime.key(rootEntry.id) {
                        rootBodyOwners.add(rootEntry.id)
                        RetainedRootBody(rootEntry, rootBodyState) {
                            val homeRasterSettled = remember(topLevelPagerState) {
                                derivedStateOf(structuralEqualityPolicy()) {
                                    topLevelPagerState.currentPage == 0 && topLevelPagerState.targetPage == 0 &&
                                        !topLevelPagerState.isScrollInProgress && topLevelPagerState.currentPageOffsetFraction == 0f
                                }
                            }
                            NavigationDestinationSurface(
                                retainedChrome = false,
                                rasterizeBody = rootDirectDraw && rootInteractive && accountOwnsInput && homeRasterSettled.value,
                            ) {
                                renderRootBody()
                            }
                        }
                    }
                }
                }
            }
            val existingPopEnter: androidx.compose.animation.AnimatedContentTransitionScope<androidx.navigation.NavBackStackEntry>.() -> EnterTransition = {
                if (initialState.destination.route in SourceExpandedPageRoutes) EnterTransition.None else when (
                    navigationMotionKind(
                        slot = NavigationTransitionSlot.POP_ENTER,
                        initialRoute = initialState.destination.route,
                        targetRoute = targetState.destination.route,
                        playerRoute = Routes.PLAYER,
                        spatialMotionEnabled = motion.spatialMotionEnabled,
                    )
                ) {
                    NavigationMotionKind.UNDERLAY_REVEAL ->
                        slideInHorizontally(animationSpec = if (nativeBackGesture.dragging && motion.animationsEnabled)
                            tween(motion.durationMillis(SongMotionDurations.SURFACE_CLOSE), easing = LinearEasing)
                            else sourceSurfaceSpec(motion, false)) { -it / 5 }
                    NavigationMotionKind.UNDERLAY_RETREAT,
                    NavigationMotionKind.NO_TRANSITION,
                    NavigationMotionKind.PLAYER_VERTICAL_ENTER,
                    NavigationMotionKind.PLAYER_VERTICAL_EXIT,
                    NavigationMotionKind.STANDARD_FORWARD,
                    NavigationMotionKind.STANDARD_BACK,
                    -> EnterTransition.None
                }
            }
            val existingPopExit: androidx.compose.animation.AnimatedContentTransitionScope<androidx.navigation.NavBackStackEntry>.() -> ExitTransition = {
                when (
                    navigationMotionKind(
                        slot = NavigationTransitionSlot.POP_EXIT,
                        initialRoute = initialState.destination.route,
                        targetRoute = targetState.destination.route,
                        playerRoute = Routes.PLAYER,
                        spatialMotionEnabled = motion.spatialMotionEnabled,
                    )
                ) {
                    NavigationMotionKind.PLAYER_VERTICAL_EXIT ->
                        // Player back is not predictive; after confirmation the whole stage
                        // closes straight down. Use the shorter exit token so dismissal feels
                        // decisive instead of mirroring the deliberately slower entrance.
                        slideOutVertically(animationSpec = sourceSurfaceSpec(motion, false)) { it }
                    NavigationMotionKind.STANDARD_BACK ->
                        // No fade and no scale: predictive progress moves the opaque current
                        // page continuously from one edge to the other and reverses on cancel.
                        slideOutHorizontally(animationSpec = if (nativeBackGesture.dragging && motion.animationsEnabled)
                            tween(motion.durationMillis(SongMotionDurations.SURFACE_CLOSE), easing = LinearEasing)
                            else sourceSurfaceSpec(motion, false)) { it }
                    NavigationMotionKind.NO_TRANSITION,
                    NavigationMotionKind.PLAYER_VERTICAL_ENTER,
                    NavigationMotionKind.STANDARD_FORWARD,
                    NavigationMotionKind.UNDERLAY_REVEAL,
                    NavigationMotionKind.UNDERLAY_RETREAT,
                    -> ExitTransition.None
                }
            }
            NavHost(
                navController = navController,
                startDestination = Routes.ROOT,
                modifier = Modifier
                    .fillMaxSize()
                    // Keep gaps between opaque moving destinations in the shared cover palette.
                    .then(if (rootDirectDraw) Modifier else Modifier.coverAmbientBackground())
                    .drawBehind {
                        val previousIsRoot = rootEntry != null &&
                            allEntries.getOrNull(allEntries.lastIndex - 1)?.id == rootEntry.id
                        if (nativeBackGesture.localPreviewActive && previousIsRoot && !rootDirectDraw) {
                            rootSceneFrames.contentSignal
                            drawLayer(rootSceneLayer)
                        }
                    },
                enterTransition = {
                    when (
                        navigationMotionKind(
                            slot = NavigationTransitionSlot.ENTER,
                            initialRoute = initialState.destination.route,
                            targetRoute = targetState.destination.route,
                            playerRoute = Routes.PLAYER,
                            spatialMotionEnabled = motion.spatialMotionEnabled,
                        )
                    ) {
                        NavigationMotionKind.PLAYER_VERTICAL_ENTER ->
                            // The player is a modal stage: it only rises from the bottom.
                            slideInVertically(animationSpec = sourceSurfaceSpec(motion, true)) { it }
                        NavigationMotionKind.STANDARD_FORWARD ->
                            // Ordinary destinations enter as one opaque sheet from the end edge.
                            slideInHorizontally(animationSpec = sourceSurfaceSpec(motion, true)) { it }
                        NavigationMotionKind.NO_TRANSITION,
                        NavigationMotionKind.PLAYER_VERTICAL_EXIT,
                        NavigationMotionKind.STANDARD_BACK,
                        NavigationMotionKind.UNDERLAY_REVEAL,
                        NavigationMotionKind.UNDERLAY_RETREAT,
                        -> EnterTransition.None
                    }
                },
                exitTransition = {
                    if (targetState.destination.route in SourceExpandedPageRoutes) ExitTransition.None else when (
                        navigationMotionKind(
                            slot = NavigationTransitionSlot.EXIT,
                            initialRoute = initialState.destination.route,
                            targetRoute = targetState.destination.route,
                            playerRoute = Routes.PLAYER,
                            spatialMotionEnabled = motion.spatialMotionEnabled,
                        )
                    ) {
                        NavigationMotionKind.UNDERLAY_RETREAT ->
                            slideOutHorizontally(animationSpec = sourceSurfaceSpec(motion, true)) { -it / 5 }
                        NavigationMotionKind.NO_TRANSITION,
                        NavigationMotionKind.PLAYER_VERTICAL_ENTER,
                        NavigationMotionKind.PLAYER_VERTICAL_EXIT,
                        NavigationMotionKind.STANDARD_FORWARD,
                        NavigationMotionKind.STANDARD_BACK,
                        NavigationMotionKind.UNDERLAY_REVEAL,
                        -> ExitTransition.None
                    }
                },
                popEnterTransition = existingPopEnter,
                popExitTransition = existingPopExit,
                predictivePopEnterTransition = { _ -> EnterTransition.None },
                predictivePopExitTransition = { _ ->
                    when {
                        !motion.spatialMotionEnabled || initialState.destination.route == Routes.PLAYER -> ExitTransition.None
                        initialState.destination.route in SourceExpandedPageRoutes -> roundedPagePopExit(motion)
                        else -> centeredPredictivePopExit(motion)
                    }
                },
            ) {
                composable(Routes.ROOT) { entry ->
                    val projectionVisible = transition.currentState == androidx.compose.animation.EnterExitState.Visible ||
                        transition.targetState == androidx.compose.animation.EnterExitState.Visible
                    SideEffect {
                        if (projectionVisible) rootProjectionVisible[entry.id] = true
                        else rootProjectionVisible.remove(entry.id)
                    }
                    DisposableEffect(entry.id) {
                        onDispose { rootProjectionVisible.remove(entry.id) }
                    }
                    NavigationDestinationSurface(drawBackground = !rootDirectDraw) {
                        // NavHost retains its original underlay/predictive transform. This
                        // empty projection has no input nodes; steady Root pixels and touches
                        // come from the real common layout. Only moving Root replays its layer.
                        Box(Modifier.fillMaxSize().testTag("retained_root_projection")
                            .drawWithContent {
                                // A new recording must invalidate this consumer's cached draw,
                                // including after its NavHost projection has been recreated.
                                if (!rootDirectDraw) {
                                    rootSceneFrames.contentSignal
                                    drawLayer(rootSceneLayer)
                                }
                            })
                    }
                }
                composable(Routes.IMMERSIVE,
                    enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                ) { entry ->
                    val linkedBar = linkedHomeImmersiveBar
                    val sceneId = entry.id
                    val progressLease = remember(sceneId, transition) { Any() }
                    val committedExit = allEntries.none { it.id == entry.id }
                    val stageBackdrop = if (!linkedBar) {
                        val stageLayer = rememberGraphicsLayer()
                        remember(stageLayer) { CoverBackdrop(stageLayer, allowHalfFilterSampling = true).apply {
                            backgroundOnly = true
                            diagnosticRole = RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_OUTER
                        } }
                    } else null
                    DisposableEffect(entry.id, stageBackdrop) {
                        if (stageBackdrop != null) immersiveStageBackdrops[entry.id] = stageBackdrop
                        onDispose {
                            if (immersiveStageBackdrops[entry.id] === stageBackdrop)
                                immersiveStageBackdrops.remove(entry.id)
                        }
                    }
                    Box(Modifier.paintOnlyRetiringScene(committedExit).fillMaxSize()) {
                    val externalBar = linkedBar || immersiveCatalogBar?.sourceOwner == entry.id
                    NavigationDestinationSurface(inlineChromeOutside = externalBar,
                        modifier = immersivePageMotion(immersiveOrigin, immersiveOriginAnchor,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = if (immersiveReturnKey == "immersive:home") ({
                            pagerShiftForOrigin(SongChromeDestination.Home.ordinal)
                        }) else null,
                        onPresenceChanged = { presence ->
                            if (currentImmersiveSceneOwner == entry.id) {
                                immersiveScenePresence.value = if (settledBarOwner == sceneId) 1f else presence
                            }
                            val opener = immersivePlayerOpener
                            if (opener != null && opener.first == entry.id && presence <= .06f &&
                                navController.currentBackStack.value.none { it.id == entry.id }) {
                                immersivePlayerOpener = null
                                val visiblePlayer = navController.currentBackStackEntry?.id?.let(playerSessions::get)
                                if (visiblePlayer === opener.second) opener.second.reboundImmersiveButton(appScope, motion)
                            }
                        },
                        onProgressProviderChanged = { provider ->
                            // Bind before Home's source pixels become available. They may be recreated
                            // later without changing the transition or triggering another callback.
                            if (provider == null || currentImmersiveSceneOwner == entry.id) {
                                val liveClock = provider?.let { clock ->
                                    { if (settledBarOwner == sceneId) 1f else clock() }
                                }
                                immersivePlaybackBarLink.bindProgressProvider(progressLease, liveClock) {
                                    if (settledBarOwner == sceneId) 1f else immersiveScenePresence.value
                                }
                            }
                        }) {
                        surfaceSource.returnAnchor(immersiveReturnKey)
                    }) {
                        Box(Modifier.fillMaxSize()) {
                            // This producer includes the actual stage and its content,
                            // never its sibling bar or queue. Do not provide the handle
                            // back to the producer's own descendants.
                            Box(Modifier.fillMaxSize().then(stageBackdrop?.let { Modifier.captureGlassBackdrop(it) } ?: Modifier)) {
                            immersiveSaveableState.SaveableStateProvider("immersive-scene") {
                                ImmersiveScreen(
                                    viewModel = immersiveViewModel,
                                    isPageActive = immersivePlayerVisible && !playerTransitionVisible,
                                    onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                                    onInteractionChange = { immersiveInteractionActive = it },
                                    onStageGestureBoundsChange = { immersiveStageGestureBounds = it },
                                    artworkTint = paletteColors.firstOrNull()?.toArgb(),
                                    playerGlassColor = miniBarColor,
                                    globalQueueOpen = showQueue,
                                    contentBottomPadding = 118.dp + immersivePlayerExtra,
                                )
                            }
                            }
                            if (!externalBar) CompositionLocalProvider(
                                LocalGlassBackgroundBackdrop provides stageBackdrop,
                                LocalCoverBackdrop provides stageBackdrop,
                                LocalPopupCoverBackdrop provides stageBackdrop,
                            ) { immersivePlaybackContent(entry.id, false) }
                        }
                    }
                    }
                }
                for (libraryRoute in listOf(Routes.LIBRARY, Routes.LOCAL_LIBRARY_DETAIL)) {
                    composable(
                        route = libraryRoute,
                        arguments = if (libraryRoute == Routes.LIBRARY) emptyList()
                            else listOf(navArgument(LOCAL_CATALOG_KEY) { type = NavType.StringType }),
                        enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                        popExitTransition = { roundedPagePopExit(motion) },
                    ) { entry ->
                        val sourceKey = rememberSaveable {
                            cardPageOpeners[entry.id]?.sourceKey ?: entry.arguments?.getString(LOCAL_CATALOG_KEY)
                                ?.let { "catalog:$it" } ?: LibraryCardSourceKey
                        }
                        val opener = cardPageOpeners[entry.id] ?: CardPageOpener(sourceKey, null)
                        val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
                        NavigationDestinationSurface(ambientContent = true, drawBackground = artworkEntry == null, modifier = Modifier.paintOnlyRetiringScene {
                            allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                        }.then(cardPageMotion(opener,
                            artworkEntry = artworkEntry,
                            returning = allEntries.none { it.id == entry.id } || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                                LocalPageBackGesture.current.dragging,
                            returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                            onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id)) { surfaceSource.returnAnchor(opener.sourceKey) })) {
                            CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                                LibraryScreen(
                                    onBack = { navigateBack(entry.id) },
                                    onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                                    onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, prepareCollectionArtwork = true) },
                                    playbackGlassColor = miniBarColor,
                                )
                            }
                        }
                    }
                }
                composable(Routes.SETTINGS) { entry ->
                    // Older saved routes join the same top-level settings destination.
                    LaunchedEffect(entry.id) { showTopLevelPage(SongChromeDestination.Settings.ordinal) }
                }
                composable(Routes.SEARCH) { entry ->
                    val searchBackGesture = LocalPageBackGesture.current
                    val searchScreenCorners = rememberSystemScreenCorners()
                    val searchEntryInFlight = motion.animationsEnabled &&
                        transition.currentState == androidx.compose.animation.EnterExitState.PreEnter &&
                        transition.targetState == androidx.compose.animation.EnterExitState.Visible
                    DisposableEffect(searchBackGesture, searchEntryInFlight) {
                        if (searchEntryInFlight) {
                            searchBackGesture.entryInFlightCount++
                            onDispose { searchBackGesture.entryInFlightCount = (searchBackGesture.entryInFlightCount - 1).coerceAtLeast(0) }
                        } else {
                            onDispose { }
                        }
                    }
                    NavigationDestinationSurface(ambientContent = true, modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }.graphicsLayer {
                        if (searchBackGesture.localPreviewActive) {
                            val previewScale = roundedBackScale(limitedBackPreviewProgress(searchBackGesture.localPreviewProgress))
                            scaleX = previewScale
                            scaleY = previewScale
                            shape = searchScreenCorners
                            clip = true
                        }
                    }) {
                        SearchScreen(
                            onBack = { navigateBack(entry.id) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                            onOpenPublicPlaylist = rememberSourceCatalogNavigation().openPublicPlaylist,
                        )
                    }
                }
                // Keep the old destination pattern/identity for saved back stacks and old links.
                for (dailyPattern in DailyRecommendationPageRoutes) {
                composable(
                    route = dailyPattern,
                    arguments = listOf(
                        navArgument("source") { type = NavType.StringType },
                        navArgument("collection") { type = NavType.StringType; defaultValue = "DAILY" },
                    ),
                    enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    val opener = cardPageOpeners[entry.id] ?: CardPageOpener(dailyCardSourceKey(
                        entry.arguments?.getString("source").orEmpty(), entry.arguments?.getString("collection") ?: "DAILY"), null)
                    val committedReturn = allEntries.none { it.id == entry.id }
                    val dailyBackGesture = LocalPageBackGesture.current
                    NavigationDestinationSurface(ambientContent = true,
                        modifier = Modifier.paintOnlyRetiringScene { committedReturn && !dailyBackGesture.dragging }
                            .then(cardPageMotion(opener,
                                returning = committedReturn || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                                    dailyBackGesture.dragging,
                                liquidCardGeometry = true,
                                returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                                onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id)) { surfaceSource.returnAnchor(opener.sourceKey) })) {
                        DailyRecommendationScreen(
                            onOpenMine = { if (isCurrentOwner(entry.id)) showTopLevelPage(1) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                            playbackGlassColor = miniBarColor,
                        )
                    }
                }
                }
                composable(Routes.LISTENING_HISTORY,
                    enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    val opener = cardPageOpeners[entry.id] ?: CardPageOpener(ListeningCardSourceKey, null)
                    NavigationDestinationSurface(ambientContent = true, modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }.then(cardPageMotion(opener,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        liquidCardGeometry = true,
                        returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id)) {
                        // Home can attach its destination coordinates after the first Back frame.
                        // Its fixed card still occupies the measured opener footprint in the meantime.
                        surfaceSource.returnAnchor(opener.sourceKey) ?: opener.entryAnchor
                    })) {
                        MusicTimeArchiveScreen(
                            onBack = { navigateBack(entry.id) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                            playbackGlassColor = miniBarColor,
                        )
                    }
                }
                composable(Routes.DOWNLOADS,
                    enterTransition = { slideInHorizontally(sourceSurfaceSpec(motion, true)) { it / 4 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    NavigationDestinationSurface(ambientContent = true, modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }) {
                        DownloadManagerScreen(
                            onBack = { navigateBack(entry.id) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                            playbackGlassColor = miniBarColor,
                        )
                    }
                }
                composable(
                    route = Routes.PLAYLIST_PATTERN,
                    arguments = listOf(navArgument("playlistId") { type = NavType.LongType }),
                    enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    val opener = cardPageOpeners[entry.id] ?: CardPageOpener(playlistCardSourceKey("LOCAL", entry.arguments?.getLong("playlistId").toString()), null)
                    val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
                    NavigationDestinationSurface(ambientContent = true, drawBackground = artworkEntry == null, modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }.then(cardPageMotion(opener,
                        artworkEntry = artworkEntry,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id)) { surfaceSource.returnAnchor(opener.sourceKey) })) {
                        CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                            PlaylistScreen(
                                onBack = { navigateBack(entry.id) },
                                onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                                playbackGlassColor = miniBarColor,
                                viewModel = hiltViewModel(),
                            )
                        }
                    }
                }
                composable(
                    route = Routes.NETEASE_PLAYLIST_PATTERN,
                    arguments = listOf(navArgument("playlistId") { type = NavType.LongType }),
                    enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    val opener = cardPageOpeners[entry.id] ?: CardPageOpener(playlistCardSourceKey("NETEASE", entry.arguments?.getLong("playlistId").toString()), null)
                    val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
                    NavigationDestinationSurface(ambientContent = true, drawBackground = artworkEntry == null, modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }.then(cardPageMotion(opener,
                        artworkEntry = artworkEntry,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id)) { surfaceSource.returnAnchor(opener.sourceKey) })) {
                        CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                            NeteasePlaylistScreen(
                                onBack = { navigateBack(entry.id) },
                                onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                                onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, prepareCollectionArtwork = true) },
                                playbackGlassColor = miniBarColor,
                                viewModel = hiltViewModel(),
                            )
                        }
                    }
                }
                for (playlistPattern in listOf(Routes.PLATFORM_PLAYLIST_PATTERN, Routes.SEARCH_PLAYLIST_PATTERN)) {
                composable(
                    route = playlistPattern,
                    arguments = listOf(
                        navArgument("fromPlaylistSearch") { type = NavType.BoolType; defaultValue = playlistPattern == Routes.SEARCH_PLAYLIST_PATTERN },
                        navArgument("source") { type = NavType.StringType },
                        navArgument("playlistId") { type = NavType.StringType },
                        navArgument("qqOwner") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("qqTitle") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("qqCreator") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("qqCover") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("qqCount") { type = NavType.IntType; defaultValue = -1 },
                        navArgument("qishuiOwner") { type = NavType.StringType; nullable = true; defaultValue = null },
                        navArgument("qishuiGeneration") { type = NavType.StringType; nullable = true; defaultValue = null },
                    ),
                    enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    val source = entry.arguments?.getString("source").orEmpty()
                    val id = entry.arguments?.getString("playlistId").orEmpty()
                    val sourceKey = if (playlistPattern == Routes.SEARCH_PLAYLIST_PATTERN) "catalog:playlist:$source:$id"
                        else playlistCardSourceKey(source, id)
                    val opener = cardPageOpeners[entry.id] ?: CardPageOpener(sourceKey, null)
                    val artworkEntry = rememberPlaylistCoverEntry(opener.artworkAnchor)
                    NavigationDestinationSurface(ambientContent = true, drawBackground = artworkEntry == null, modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }.then(cardPageMotion(opener,
                        artworkEntry = artworkEntry,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(opener.originPage) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id)) { surfaceSource.returnAnchor(opener.sourceKey) })) {
                        CompositionLocalProvider(LocalPlaylistCoverEntry provides artworkEntry) {
                            PlatformPlaylistScreen(
                                onBack = { navigateBack(entry.id) },
                                onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                                onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, prepareCollectionArtwork = true) },
                                playbackGlassColor = miniBarColor,
                                viewModel = hiltViewModel(),
                            )
                        }
                    }
                }
                }
                composable(
                    route = CatalogRoutes.SONG_PATTERN,
                    arguments = listOf(navArgument("request") { type = NavType.StringType },
                        navArgument("x") { type = NavType.FloatType; defaultValue = .5f },
                        navArgument("y") { type = NavType.FloatType; defaultValue = 1f }),
                    enterTransition = {
                        slideInVertically(sourceSurfaceSpec(motion, true)) { 0 }
                    },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    val catalogAnchor = remember(entry) { catalogOriginAnchors[entry.id] }
                    val catalogModel: CatalogEntryViewModel = hiltViewModel()
                    val catalogState by catalogModel.state.collectAsStateWithLifecycle()
                    val identity = catalogState.destination?.stableKey
                    val duplicateEntry = identity?.let { existingCatalogEntry(it, entry.id, allEntries) }
                    LaunchedEffect(entry.id, identity, duplicateEntry?.id) {
                        if (identity == null || navController.currentBackStackEntry?.id != entry.id) return@LaunchedEffect
                        val existing = existingCatalogEntry(identity, entry.id)
                        if (existing != null) resumeCatalogEntry(existing)
                        else entry.savedStateHandle["resolvedCatalogIdentity"] = identity
                    }
                    val pickerHandoff = remember(entry) { catalogPickerPageHandoffs[entry.id] }
                    val pickerReturnAnchor = remember(entry, pickerHandoff) { pickerHandoff?.retainedReturnAnchor() }
                    val returnTarget = remember(entry) { catalogSongReturnTargets[entry.id] }
                    val playlistReturnOwner = remember(entry) { catalogReturnPlaylistOwners[entry.id] }
                    val catalogRetiring = allEntries.none { it.id == entry.id }
                    val catalogCurrent = backStackEntry?.id == entry.id
                    val catalogOutlivedPlaylist = catalogRetiring && !catalogCurrent && playlistReturnOwner != null &&
                        backStackEntry?.id != playlistReturnOwner
                    val menuHandoff = remember(entry) { catalogMenuHandoffs[entry.id] }
                    val barTransfer = immersiveCatalogBar?.takeIf { it.destinationOwner == entry.id }
                    val reportChromeProgress = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id,
                        currentChromeBoundary == entry.id)
                    val pending = remember(entry) { menuHandoff ?: surfaceSource.claimHandoff() }
                    val pageTransition = transition
                    LaunchedEffect(pending) {
                        if (pending != null && !pending.retainForReturn) {
                            snapshotFlow { pageTransition.currentState == pageTransition.targetState }
                                .first { it }
                            withFrameNanos { }
                            pending.complete()
                        }
                    }
                    SideEffect {
                        if (pending?.retainForReturn == true && allEntries.none { it.id == entry.id } &&
                            !nativeBackGesture.dragging) pending.beginReturn()
                    }
                    DisposableEffect(pending) {
                        onDispose {
                            val stillInStack = navController.currentBackStack.value.any { it.id == entry.id }
                            if (pending?.retainForReturn == true && stillInStack) Unit
                            else if (pending?.returningToParent == true) pending.finishReturn()
                            else pending?.complete()
                        }
                    }
                    NavigationDestinationSurface(ambientContent = true, playbackBar = true, modifier = Modifier.drawWithContent {
                        // Once the playlist itself has been left, its old catalog
                        // page must no longer be a foreground over the library.
                        if (!catalogOutlivedPlaylist) drawContent()
                    }.paintOnlyRetiringScene {
                        catalogRetiring
                    }.then(immersivePageMotion(
                        catalogAnchor?.center, catalogAnchor,
                        nativeReturnIdentity = true,
                        nativeEntryIdentity = menuHandoff != null,
                        preserveEntryPoseOnReturn = menuHandoff?.retainForReturn == true ||
                            barTransfer != null ||
                            pickerHandoff?.sourceOwner?.let { playerSessions[it]?.present } == true,
                        liquidCardGeometry = menuHandoff?.retainForReturn == true,
                        entryReady = barTransfer?.ready != false,
                        returnSourceDrawn = playlistReturnOwner?.let { owner -> { surfaceSource.playlistHasDrawn(owner) } },
                        backPreviewAllowed = catalogCurrent && !catalogRetiring,
                        returnPagerShift = { pagerShiftForOrigin(catalogOriginPages[entry.id]) },
                        onProgressProviderChanged = { provider ->
                            reportChromeProgress(provider)
                            barTransfer?.bindProgress(entry.id, provider)
                        },
                        onPresenceChanged = { pending?.progress = it },
                        returning = catalogRetiring || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                            catalogCurrent && LocalPageBackGesture.current.dragging) {
                        if (pickerReturnAnchor != null) pickerReturnAnchor()
                        else returnTarget?.invoke()
                    })) {
                        CompositionLocalProvider(LocalGlassDialogPageHandoff provides pickerHandoff) {
                            if (duplicateEntry != null) {
                                CatalogResolvingPage(catalogState, { navigateBack(entry.id) }, catalogModel::retry)
                            } else {
                                com.songguomusic.app.ui.screens.catalog.CatalogSongScreen(
                                    state = catalogState,
                                    onBack = { navigateBack(entry.id) },
                                    onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                                    onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, prepareCollectionArtwork = true) },
                                    playbackGlassColor = miniBarColor,
                                    viewModel = catalogModel,
                                )
                            }
                        }
                    }
                }
                composable(
                    route = CatalogRoutes.ARTIST_PATTERN,
                    arguments = listOf(navArgument("ref") { type = NavType.StringType }),
                    enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    val catalogAnchor = remember(entry) { catalogOriginAnchors[entry.id] }
                    val initialArtist = remember(entry) { CatalogRoutes.decodeArtist(entry.arguments?.getString("ref")) }
                    val returnKey = initialArtist?.stableKey
                    NavigationDestinationSurface(ambientContent = true, playbackBar = true, modifier = Modifier.paintOnlyRetiringScene {
                        allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                    }.then(immersivePageMotion(
                        catalogAnchor?.center, catalogAnchor,
                        nativeReturnIdentity = true,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(catalogOriginPages[entry.id]) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id)) { returnKey?.let { surfaceSource.returnAnchor("catalog:$it") } })) {
                        CatalogArtistScreen(
                            onBack = { navigateBack(entry.id) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                            onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, prepareCollectionArtwork = true) },
                            playbackGlassColor = miniBarColor,
                            initialArtist = initialArtist,
                        )
                    }
                }
                composable(
                    route = CatalogRoutes.ALBUM_PATTERN,
                    arguments = listOf(navArgument("ref") { type = NavType.StringType }),
                    enterTransition = { slideInVertically(sourceSurfaceSpec(motion, true)) { 0 } },
                    popExitTransition = { roundedPagePopExit(motion) },
                ) { entry ->
                    val catalogAnchor = remember(entry) { catalogOriginAnchors[entry.id] }
                    val initialAlbum = remember(entry) { CatalogRoutes.decodeAlbum(entry.arguments?.getString("ref")) }
                    val returnKey = initialAlbum?.stableKey
                    val albumArtwork = remember(initialAlbum) { initialAlbum?.artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse) }
                    val artworkEntry = rememberAlbumCoverEntry(catalogAnchor, albumArtwork)
                    NavigationDestinationSurface(ambientContent = true, playbackBar = true,
                        drawBackground = artworkEntry == null, modifier = Modifier.paintOnlyRetiringScene {
                            allEntries.none { it.id == entry.id } && !nativeBackGesture.dragging
                        }.then(immersivePageMotion(
                        catalogAnchor?.center, catalogAnchor,
                        nativeReturnIdentity = true,
                        artworkEntry = artworkEntry,
                        returning = allEntries.none { it.id == entry.id } || transition.targetState == androidx.compose.animation.EnterExitState.PostExit &&
                            LocalPageBackGesture.current.dragging,
                        returnPagerShift = { pagerShiftForOrigin(catalogOriginPages[entry.id]) },
                        onProgressProviderChanged = rememberChromeRouteProgressReporter(routeChromeMotion, entry.id, currentChromeBoundary == entry.id)) { returnKey?.let { surfaceSource.returnAnchor("catalog:$it") } })) {
                        CompositionLocalProvider(LocalAlbumCoverEntry provides artworkEntry) { CatalogAlbumScreen(
                            onBack = { navigateBack(entry.id) },
                            onOpenPlayer = { navigateTo(Routes.PLAYER, entry.id) },
                            onOpenCollectionPlayer = { navigateTo(Routes.PLAYER, entry.id, prepareCollectionArtwork = true) },
                            playbackGlassColor = miniBarColor,
                            initialAlbum = initialAlbum,
                        ) }
                    }
                }
                // Compatibility for a restored back stack from the earlier route-based player.
                // New opens never navigate here; both paths render exactly the same session.
                composable(Routes.PLAYER,
                    enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None }, popExitTransition = { ExitTransition.None },
                ) { entry ->
                    LaunchedEffect(entry.id) {
                        playerSessions.getOrPut(entry.id) { PlayerSurfaceSession(null).apply {
                            finish(beginSettle(), 1f) { }
                        } }
                    }
                    NavigationDestinationSurface { }
                }
            }
            } // Shared real Root/NavHost capture, excluding floating chrome.
            }

            } // Player presentation provider.
            // The source is needed only during the short content handoff. Remove its pointer
            // nodes once transparent, so a retained zero-alpha card cannot steal player controls.
            if (rootArchiveRim != null && isTopLevelRoute && archivePagerExposed)
                RootArchiveRimOverlay(rootArchiveRim, Modifier.matchParentSize())
            if (rootHomeRim != null && isTopLevelRoute && topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal)
                RootArchiveRimOverlay(rootHomeRim, Modifier.matchParentSize())
            if (rootImmersiveEntryOverlay != null && isTopLevelRoute && topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal)
                RootImmersiveEntryDecorationOverlay(rootImmersiveEntryOverlay, Modifier.matchParentSize())
            val holdingMiniGesture = playerSession?.gestureOrigin == PlayerSurfaceGestureOrigin.MINI
            val awaitingMiniCover = playerSession?.cover?.surfaceDecisionMade == false
            val localCatalogMini = catalogOwnsPlaybackBar &&
                immersiveCatalogBar == null &&
                (catalogLocalMiniOwners[playerOwner] == true || catalogPickerPageHandoffs[playerOwner] != null)
            // Let the dock recede as the Home tray rises from the bottom of the same window.
            val homeTrayChrome = animateFloatAsState(if (homeModuleTrayVisible) 0f else 1f,
                motion.micro(durationMillis = if (homeModuleTrayVisible) 125 else 150), label = "homeTrayBottomChrome")
            val paintHomeTrayChrome by remember(homeTrayChrome) { derivedStateOf { homeTrayChrome.value > .001f } }
            val renderGlobalMini = paintHomeTrayChrome && !localCatalogMini &&
                (showMiniPlayer || immersiveCatalogBar != null) && LocalArtistPickerPlaybackOwner.current != playerOwner
            if (rootEntry != null || renderGlobalMini) {
                IsolatedAppRootScope {
                val inheritedChromeTransform = com.songguomusic.app.ui.components.LocalGlassTransformObserver.current
                val latestChromeTransformRead by rememberUpdatedState<() -> Unit> {
                    inheritedChromeTransform?.invoke()
                    playerSession?.progress
                    rootEntry?.let { playerSessions[it.id]?.takeIf { session -> session.present }?.progress }
                    legacyPlayerPresence
                    immersiveScenePresence.value
                    if (linkedHomeImmersiveBar) immersivePlaybackBarLink.progress()
                    routeChromeMotion.value()
                    homeTrayChrome.value
                    chromeScrollMotion.horizontalProgress
                    chromeScrollMotion.verticalProgress
                    topLevelPagerState.currentPage
                    topLevelPagerState.currentPageOffsetFraction
                }
                val rootChromeTransformObserver = remember { { latestChromeTransformRead() } }
                CompositionLocalProvider(
                    LocalGlassBackgroundBackdrop provides rootBodyBackdrop,
                    com.songguomusic.app.ui.components.LocalGlassTransformObserver provides rootChromeTransformObserver,
                ) {
                ProvideSongChromePlaybackMaterial(source = rootBodyBackdrop, dark = !LocalGlassDarkInk.current,
                    reducedMotion = !motion.animationsEnabled,
                    archiveRimSampling = when {
                        !isTopLevelRoute -> null
                        topLevelPagerState.currentPage == SongChromeDestination.Home.ordinal -> rootHomeRim
                        archivePagerExposed -> rootArchiveRim
                        else -> null
                    },
                    reuseReadyMapping = reuseRootChromeMapping()) {
                if (renderGlobalMini && (immersiveCatalogBar != null || shouldRenderHomeBarDuringImmersive(immersiveRouteVisible, immersiveReturnKey == "immersive:player", homeBarUncovered || linkedHomeImmersiveBar))) {
                // A persistent Mini can switch owner without another layout pass.
                // Publish once on owner transfer; independent/page-local sources keep their reports.
                SideEffect {
                    if (publishedMiniOwner[0] != playerOwner || miniCoverSources[playerOwner] == null) {
                        publishedMiniOwner[0] = playerOwner
                        liveMiniCover[0]?.takeIf { it.uri == song?.albumArtUri?.toString() }?.let { measured ->
                            miniCoverSources[playerOwner] = measured.copy(owner = playerOwner)
                        }
                    }
                }
                miniPlayerContent(
                    playerOwner,
                    Modifier
                        .testTag(if (immersiveRouteVisible) "home_mini_player_transition" else "mini_player")
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .songChromeMiniPlacement(chromeScrollMotion, isTopLevelRoute || linkedHomeImmersiveBar,
                            PlaybackDockHorizontalPadding, miniPlayerBottomPadding,
                            rootDockProgress = { if (immersiveCatalogBar != null) 0f else routeChromeMotion.value() })
                        .then(if (isTopLevelRoute) Modifier.songChromeInteractionHold(chromeScrollMotion) else Modifier)
                        .onGloballyPositioned { miniSourceCardBounds = it.boundsInRoot() }
                        .graphicsLayer {
                            // Share the scene's actual travel, including gesture cancellation;
                            // never remove/reinsert the Home bar at the route boundary.
                            val t = (immersiveScenePresence.value / MiniPlayerImmersiveFadeEnd).coerceIn(0f, 1f)
                            val covered = if (linkedHomeImmersiveBar || immersiveCatalogBar != null) 0f else t * t * (3f - 2f * t)
                            // The shared shell owns source pixels through its return handoff.
                            val trayChrome = homeTrayChrome.value.coerceIn(0f, 1f)
                            alpha = if (immersiveOwnsBottom) 0f else trayChrome * (1f - covered) * (if (awaitingMiniCover) 1f else
                                1f - playerControlsReveal(playerSession?.progress ?: 0f))
                            translationY = (covered + 1f - trayChrome) * 12.dp.toPx()
                        }
                        .drawWithContent {
                            val t = (immersiveScenePresence.value / MiniPlayerImmersiveFadeEnd).coerceIn(0f, 1f)
                            val covered = if (linkedHomeImmersiveBar || immersiveCatalogBar != null) 0f else t * t * (3f - 2f * t)
                            // When Home's Mini has finished morphing into ImmersivePlaybackCard (p == 1),
                            // skip recording/blurring the concealed Home Mini until return begins (p < 1).
                            val linkedSettled = linkedHomeImmersiveBar && immersiveCatalogBar == null &&
                                immersivePlaybackBarLink.progress() >= 0.999f &&
                                immersiveScenePresence.value >= 0.999f && !playerTransitionVisible
                            val trayChrome = homeTrayChrome.value.coerceIn(0f, 1f)
                            val visibleAlpha = if (immersiveOwnsBottom || linkedSettled) 0f else trayChrome * (1f - covered) * (if (awaitingMiniCover) 1f else
                                1f - playerControlsReveal(playerSession?.progress ?: 0f))
                            if (visibleAlpha > 0.001f) drawContent()
                        }
                        .sourceInputEnabled(!homeModuleTrayVisible && !homeSearchActive && !librarySearchActive && (!playerOwnsInput || holdingMiniGesture) && homeMiniInputAvailable)
                        .then(if (homeModuleTrayVisible || homeSearchActive || librarySearchActive || playerOwnsInput || !homeMiniInputAvailable) Modifier.clearAndSetSemantics { } else Modifier),
                    false, { !playerOwnsInput && immersiveScenePresence.value < MiniPlayerImmersiveFadeEnd }, true,
                )
                }
                if (rootEntry != null && paintHomeTrayChrome) {
                    val chromeOwner = "root-chrome:${rootEntry?.id}"
                    androidx.compose.runtime.key(chromeOwner) {
                    CompositionLocalProvider(LocalSurfaceOwner provides chromeOwner,
                        LocalCoverBackdrop provides rootBodyBackdrop, LocalPopupCoverBackdrop provides rootBodyBackdrop) {
                    IsolatedAppRootScope {
                    SongChromeBottomNavigation(
                        selected = SongChromeDestination.entries[topLevelPagerState.currentPage.coerceIn(SongChromeDestination.entries.indices)],
                        selectionIsSettled = !topLevelPagerState.isScrollInProgress,
                        pagePosition = { topLevelPagerState.currentPage + topLevelPagerState.currentPageOffsetFraction },
                        pageDragged = { topLevelPagerDragged.value },
                        followPageSelection = true,
                        onSelect = { showTopLevelPage(it.ordinal, fromDock = true) },
                        collapse = {
                            val scrollCompact = chromeScrollMotion.horizontalProgress
                            if (scrollCompact == 1f) 1f else 1f - (1f - scrollCompact) * routeChromeMotion.value()
                        },
                        verticalCollapse = {
                            val scrollCompact = chromeScrollMotion.verticalProgress
                            if (scrollCompact == 1f) 1f else 1f - (1f - scrollCompact) * routeChromeMotion.value()
                        },
                        onReveal = { if (!homeSearchActive && !librarySearchActive && !queueOwnsInputNow()) chromeScrollMotion.reveal() },
                        onInteractionStart = { if (!homeSearchActive && !librarySearchActive && !queueOwnsInputNow()) chromeScrollMotion.hold() },
                        onInteractionEnd = { if (!rootCardState.present) chromeScrollMotion.releaseHold() },
                        onAccountCenter = { openRootAccounts() },
                        activeSourceSelection = browsingSourceSelection,
                        activeSourceLabel = browsingSourceName,
                        activeSourceAvatarUrl = browsingAvatarUrl,
                        accountSourceKeys = listOf(HomeAccountsSourceKey),
                        accountHaloPhase = accountHaloPhase,
                        accountHaloOpacity = ::dockAccountHaloOpacity,
                        accountHaloOnCarrier = rootCardHost != null,
                        boundedAccountHalo = {
                            val settings = SongChromeDestination.Settings.ordinal
                            val current = topLevelPagerState.currentPage
                            val dockEndpoint = if (chromeScrollMotion.compactTarget) 1f else 0f
                            rootDirectDraw && rootInputReady && rootWindowInfo.isWindowFocused &&
                                current == topLevelPagerState.settledPage &&
                                current == topLevelPagerState.targetPage &&
                                topLevelPagerState.currentPageOffsetFraction == 0f &&
                                !topLevelPagerState.isScrollInProgress && !topLevelPagerDragged.value &&
                                (current != settings || rootSettingsOverviewIdle.value?.value == true) &&
                                song != null &&
                                !settingsPopupVisible && !playerTransitionVisible && !accountOwnsInput && !rootCardState.present &&
                                !homeSearchActive && !librarySearchActive && !homeModuleTrayVisible &&
                                buttonCardBackdrop == null && dockAccountHaloOpacity() == 1f &&
                                motion.spatialMotionEnabled && motion.animationsEnabled &&
                                homeTrayChrome.value == 1f && routeChromeMotion.value() == 1f &&
                                chromeScrollMotion.horizontalProgress == dockEndpoint &&
                                chromeScrollMotion.verticalProgress == dockEndpoint
                        },
                        // Keep search-retiring targets attached; callbacks recheck the live lease.
                        enabled = !homeModuleTrayVisible && !homeSearchActive && !librarySearchActive && isTopLevelRoute && !playerOwnsInput && !(if (rootCardHost != null) accountOwnsInput else rootAccountsVisible),
                        modifier = Modifier.then(if (homeModuleTrayVisible || queueOwnsInput || homeSearchActive || librarySearchActive) Modifier.clearAndSetSemantics { } else Modifier)
                            .align(Alignment.BottomCenter).navigationBarsPadding()
                            .paintOnlyRetiringScene { homeModuleTrayVisible || homeSearchActive || librarySearchActive || !rootInputReady || playerOwnsInput || routeChromeInputHidden }
                            .padding(horizontal = PlaybackDockHorizontalPadding, vertical = 10.dp)
                            .graphicsLayer {
                                // Follow the actual interruptible Full→Mini pose, so the
                                // glass rises from below instead of being inserted at the end.
                                val frame = songChromePlayerReturnFrame(
                                    maxOf(playerSession?.progress ?: legacyPlayerPresence,
                                        rootEntry?.let { playerSessions[it.id]?.takeIf { session -> session.present }?.progress } ?: 0f,
                                        if (immersiveRouteVisible && immersiveReturnKey == "immersive:home")
                                            if (linkedHomeImmersiveBar) immersivePlaybackBarLink.progress()
                                            else immersiveScenePresence.value
                                        else 0f),
                                    motion.spatialMotionEnabled)
                                val rootPresence = routeChromeMotion.value().coerceIn(0f, 1f)
                                val merge = 1f - rootPresence
                                val dockLift = (SongChromeExpandedDockHeight + SongChromeExpandedMiniGap).toPx() *
                                    (1f - chromeScrollMotion.verticalProgress.coerceIn(0f, 1f))
                                val dedicatedImmersive = immersiveRouteVisible && immersiveReturnKey == "immersive:player"
                                val trayChrome = homeTrayChrome.value.coerceIn(0f, 1f)
                                alpha = if (immersiveOwnsBottom || dedicatedImmersive) 0f else
                                    trayChrome * frame.alpha * chromeSmoothPhase(rootPresence, .04f, .82f)
                                translationY = frame.offsetFraction * 88.dp.toPx() - dockLift * rootPresence * merge +
                                    (1f - trayChrome) * 12.dp.toPx()
                                transformOrigin = TransformOrigin(.5f, 1f)
                                scaleX = frame.scaleX * (.94f + .06f * rootPresence)
                                scaleY = frame.scaleY * (.90f + .10f * rootPresence)
                            }
                            .drawWithContent {
                                val frame = songChromePlayerReturnFrame(
                                    maxOf(playerSession?.progress ?: legacyPlayerPresence,
                                        rootEntry?.let { playerSessions[it.id]?.takeIf { session -> session.present }?.progress } ?: 0f,
                                        if (immersiveRouteVisible && immersiveReturnKey == "immersive:home")
                                            if (linkedHomeImmersiveBar) immersivePlaybackBarLink.progress()
                                            else immersiveScenePresence.value
                                        else 0f),
                                    motion.spatialMotionEnabled)
                                val rootPresence = routeChromeMotion.value().coerceIn(0f, 1f)
                                val dedicatedImmersive = immersiveRouteVisible && immersiveReturnKey == "immersive:player"
                                val trayChrome = homeTrayChrome.value.coerceIn(0f, 1f)
                                val visibleAlpha = if (immersiveOwnsBottom || dedicatedImmersive) 0f else
                                    trayChrome * frame.alpha * chromeSmoothPhase(rootPresence, .04f, .82f)
                                if (visibleAlpha > 0.001f) drawContent()
                            }.then(if (playerOwnsInput || !isTopLevelRoute) Modifier.clearAndSetSemantics { } else Modifier),
                    )
                    }
                    }
                    }
                }
                }
                }
                }
            }
            // The linked bar may replay Home Mini's live glass, which reads the
            // NavHost recording. It must be a sibling of that recording, never a
            // child: otherwise its source would sample itself through the NavHost.
            externalBarEntry?.let { entry ->
                    val homeLinked = barTransfer?.sourceLinkedToHome ?: linkedHomeImmersiveBar
                    val sourceBackdrop = if (homeLinked) rootBodyBackdrop
                        else immersiveStageBackdrops[entry.id] ?: rootBodyBackdrop
                    CompositionLocalProvider(LocalViewModelStoreOwner provides entry,
                        androidx.lifecycle.compose.LocalLifecycleOwner provides entry,
                        androidx.compose.ui.platform.LocalSavedStateRegistryOwner provides entry,
                        LocalSurfaceOwner provides entry.id,
                        LocalOwnerInlineMenuExclusion provides playerOwner.takeIf {
                            playerSession != null && !currentPlayerInsideNavigation
                        },
                        LocalCoverBackdrop provides sourceBackdrop,
                        LocalPopupCoverBackdrop provides sourceBackdrop,
                        LocalGlassBackgroundBackdrop provides sourceBackdrop) {
                        if (playerSessions[entry.id]?.present != true) PageMenuUnderlay(entry.id)
                        immersivePlaybackContent(entry.id, homeLinked)
                    }
            }
            } // Actual page and chrome under the floating button cards.
            }
            rootEntry?.let { OwnerInlineMenuHost("root-chrome:${it.id}") }
            if (externalBarEntry != null) {
                CompositionLocalProvider(LocalOwnerInlineMenuExclusion provides playerOwner.takeIf {
                    playerSession != null && !currentPlayerInsideNavigation
                }) {
                    OwnerInlineMenuHost(externalBarEntry.id)
                }
            }
            // Floating queue, Full and Root cards share this actual drawing parent.
            // Keep the queue's original native Back owner; the surrounding navigation
            // preview must not attenuate its already-reduced Back progress twice.
            CompositionLocalProvider(
                androidx.activity.compose.LocalOnBackPressedDispatcherOwner provides queueBackDispatcherOwner,
                androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner provides queueNavigationEventDispatcherOwner,
            ) {
            // Keep the settled queue layout while its Home shell grows from the whole Mini.
            LaunchedEffect(queueDrawStart, showQueue, song?.stableKey) {
                val draw = queueDrawStart
                if (showQueue && draw != null && !queueTrackMorph.sharedTransitionDecided()) {
                    val hasCurrentRow = queueBarMorphActive && song != null &&
                        queueState.value.getOrNull(currentQueuePositionState.value)?.platformRowKey() == song?.platformRowKey()
                    val ready = kotlinx.coroutines.withTimeoutOrNull(250L) {
                        draw.await()
                        if (hasCurrentRow) snapshotFlow { queueTrackMorph.readyForSharedTransition() }.first { it }
                        hasCurrentRow
                    } == true
                    if (showQueue && queueDrawStart === draw) {
                        if (!draw.hasDrawn) draw.markDrawn()
                        queueTrackMorph.commitSharedTransition(ready && queueTrackMorph.readyForSharedTransition())
                    }
                }
            }
            val queueTransition = rememberQueueReturnTransition(
                targetState = queueBarAnimationTarget(showQueue, showMiniPlayer, queueDrawStart?.hasDrawn?.let {
                    it && queueTrackMorph.sharedTransitionDecided()
                }),
                backEnabled = queueOwnsInput && showMiniPlayer,
                backTarget = false,
                onBackCommitted = { showQueue = false },
                label = "anchoredQueueReturn",
                referenceCard = queueBarMorphActive,
            )
            val queueRevealState = queueTransition.animateFloat(
                transitionSpec = { com.songguomusic.app.ui.motion.sourceSurfaceSeekSpec(motion) }, label = "anchoredQueueReveal",
            ) { if (it) 1f else 0f }
            val queueReveal by queueRevealState
            val readQueueProgress = remember(queueRevealState) { { queueRevealState.value } }
            val queueDensity = androidx.compose.ui.platform.LocalDensity.current
            val queueReferenceExpansion = if (queueBarMorphActive && motion.spatialMotionEnabled) {
                remember(queueDensity.density, queuePreserveSourceCorners) {
                    ButtonGlassExpansion(
                        progress = { queueProgressReader.value() },
                        anchor = { if (showQueue) queueSourceAnchor else queueAnchorTarget?.invoke() ?: queueSourceAnchor },
                        markDrawn = { queueDrawStart?.markDrawn() },
                        radius = with(queueDensity) { 26.dp.toPx() },
                        density = queueDensity.density,
                        profile = ButtonGlassExpansionProfile.PLAYBACK_BAR,
                        expandedElevationDp = 12f,
                        preserveSourceCorners = queuePreserveSourceCorners,
                    )
                }
            } else null
            val queueMounted = showQueue || queueSourceReturnPending || queueTransition.currentState ||
                queueTransition.targetState || queueTransition.isRunning
            LaunchedEffect(showQueue, queueTransition.currentState, queueTransition.targetState,
                queueTransition.isRunning, queueReferenceExpansion) {
                if (showQueue) {
                    queueReferenceExpansion?.reclaimSource()
                } else if (!queueTransition.currentState && !queueTransition.targetState && !queueTransition.isRunning) {
                    queueReferenceExpansion?.finishSourceReturn()
                    queueSourceReturnPending = false
                }
            }
            SideEffect {
                queueSurfacePresent = queueMounted
                queueProgressReader.value = readQueueProgress
                queueTrackMorph.expansion = queueReferenceExpansion.takeIf { queueMounted }
            }
            if (queueMounted) {
            val queueBarBottomPadding = if (queueReferenceExpansion != null) {
                val location = IntArray(2)
                chromeView.getLocationOnScreen(location)
                val sourceBottom = (queueAnchorTarget?.invoke() ?: queueSourceAnchor)?.bounds?.bottom
                    ?: (chromeView.height + location[1]).toFloat()
                with(queueDensity) {
                    (chromeView.height + location[1] - sourceBottom).coerceAtLeast(0f).toDp()
                }
            } else null
            Box(
                modifier = Modifier
                    .paintOnlyRetiringScene(paintOnly = { !queueOwnsInputNow() })
                    .testTag("mini_player_queue")
                    .align(Alignment.BottomCenter)
                    .then(if (queueReferenceExpansion == null) Modifier.navigationBarsPadding() else Modifier)
                    .padding(
                        start = PlaybackDockHorizontalPadding,
                        end = PlaybackDockHorizontalPadding,
                        bottom = queueBarBottomPadding ?: ((if (catalogOwnsPlaybackBar) miniPlayerBottomPaddingTargetDp().dp
                            else miniPlayerBottomPadding) + MINI_PLAYER_QUEUE_ANCHOR_GAP_DP.dp +
                            if (immersivePlayerVisible) immersivePlayerExtra else 0.dp),
                )
                    .onGloballyPositioned {
                        queueSurfaceBounds = it.boundsInRoot()
                        val destination = Rect(it.localToScreen(Offset.Zero), Size(it.size.width.toFloat(), it.size.height.toFloat()))
                        queueReferenceExpansion?.updateDestination(destination)
                        queueTrackMorph.destination = destination
                    }
                    .then(queueReferenceExpansion?.motionModifier(trackSource = false) ?: Modifier.sourceSurfaceMotion({ queueReveal }, source = queueSourcePoint,
                        anchor = if (showQueue) queueSourceAnchor else queueAnchorTarget?.invoke(), cornerRadius = 26.dp,
                        exitToBottom = !showQueue && queueSourceAnchor != null && queueAnchorTarget?.invoke() == null,
                        fallbackOrigin = TransformOrigin(.94f, 1.08f),
                        sourceRole = if (queueBarMorphActive) SurfaceSourceRole.COEXIST else SurfaceSourceRole.AUTO,
                        preserveCoexistingSource = queueBarMorphActive,
                        coexistingSurfaceAlpha = if (queueBarMorphActive) ::queueBarSurfaceAlpha else null,
                        drawStart = queueDrawStart))
                    .sourceInputEnabled(queueOwnsInput && queueDrawStart?.hasDrawn != false &&
                        queueTrackMorph.sharedTransitionDecided()),
            ) {
                val queueBackdrop = buttonCardBackdrop ?: immersiveStageBackdrops[queueInputOwner] ?: rootBodyBackdrop
                CompositionLocalProvider(
                    com.songguomusic.app.ui.components.LocalGlassReveal provides { queueReveal },
                    LocalGlassBackgroundBackdrop provides queueBackdrop,
                    LocalCoverBackdrop provides queueBackdrop,
                    LocalPopupCoverBackdrop provides queueBackdrop,
                    LocalQueueTrackMorph provides queueTrackMorph.takeIf { queueReferenceExpansion != null },
                ) {
                val currentFavoriteFrame = favoriteFrameState.value
                AnchoredQueueCard(
                    queue = queueState.value,
                    currentIndex = currentQueuePositionState.value,
                    isPlaying = isPlayingState.value,
                    playbackControlShowsPause = miniPlayPauseShowsPause.value,
                    barColor = miniBarColor,
                    favoriteKeys = currentFavoriteFrame.known,
                    onPauseToggle = playerViewModel::togglePlayAt,
                    onToggleFavorite = { track -> currentFavoriteFrame[track]?.let { playerViewModel.toggleFavorite(track, it) } },
                    onRemove = { playerViewModel.removeAt(it) },
                    onMove = playerViewModel::moveAt,
                    onDismiss = { showQueue = false },
                    referenceExpansion = queueReferenceExpansion,
                )
                }
            }

            // While the retiring sheet crosses its opener, the original list button can
            // re-grab the same seekable transition instead of waiting behind its clip.
            if (queueBarMorphActive && (!showQueue || queueDrawStart?.hasDrawn == false ||
                    !queueTrackMorph.sharedTransitionDecided()) &&
                motion.spatialMotionEnabled) {
                SourceSurfaceReopenTarget(
                    enabled = queueInputOwner == navController.currentBackStackEntry?.id &&
                        !playerOwnsInput && !accountOwnsInput &&
                        !homeSearchActive && !librarySearchActive,
                    sourceAnchor = { queueButtonReturnTarget?.invoke() ?: queueButtonAnchor },
                    movingCardBounds = { Rect.Zero },
                    onReopen = {
                        queueReferenceExpansion?.reclaimSource()
                        queueSourceReturnPending = true
                        showQueue = !showQueue
                    },
                    contentDescription = "重新展开播放列表",
                    testTag = "home_queue_reopen_target",
                    sharedReopenOwner = true,
                )
            }

            }

            }

            rootAccountViewModel?.let { accountModel ->
                val accountBackdrop = buttonCardBackdrop ?: rootBodyBackdrop
                CompositionLocalProvider(LocalCoverBackdrop provides accountBackdrop,
                    LocalPopupCoverBackdrop provides accountBackdrop, LocalGlassBackgroundBackdrop provides accountBackdrop) {
                    if (rootCardHost != null) {
                        RootAccountSettingsCardHost(
                            state = rootCardState,
                            host = rootCardHost,
                            glassColor = miniBarColor,
                            sourceAnchor = { surfaceSource.returnAnchor(HomeAccountsSourceKey) },
                            eligible = (rootDirectDraw || committedPageReturnToRoot) && !homeSearchActive && !librarySearchActive &&
                                !playerOwnsInput,
                            onSelect = { openRootAccounts() },
                            onClosed = {
                                chromeScrollMotion.releaseHold(resumeMotion = false)
                                rootCardOpenedOwner = null
                                rootAccountsVisible = false
                                sourceLoginRequest = null
                                homeAccountsActive = false
                            },
                            accountContent = {
                                HomeAccountsPopup(visible = true, viewModel = accountModel,
                                    playbackGlassColor = miniBarColor,
                                    horizontalPadding = PlaybackDockHorizontalPadding,
                                    loginRequestKey = sourceLoginRequest,
                                    onLoginRequestConsumed = { sourceLoginRequest = null },
                                    onDismiss = { rootCardState.close() },
                                    onSettingsDuringClose = { false },
                                    onSettingsTransferFinished = { _, _ -> })
                            },
                            settingsContent = {},
                            sourceTargets = listOf(RootCardTarget.ACCOUNT),
                            accountDescription = browsingSourceName?.let { "音源，当前 $it" } ?: "切换音源并登录",
                            accountHaloPhase = accountHaloPhase,
                        )
                    } else HomeAccountsPopup(visible = rootAccountsVisible && isTopLevelRoute, viewModel = accountModel,
                        playbackGlassColor = miniBarColor,
                        horizontalPadding = PlaybackDockHorizontalPadding,
                        onDismiss = { rootAccountsVisible = false; homeAccountsActive = false; sourceLoginRequest = null },
                        loginRequestKey = sourceLoginRequest,
                        onLoginRequestConsumed = { sourceLoginRequest = null },
                        onSettingsDuringClose = { false },
                        onSettingsTransferFinished = { _, _ -> },
                        onLegacyPanelChanged = { legacyAccountPanel = it })
                }
            }

            // Keep the actual Full and its inline More menu alive while their
            // catalog destination covers the original owner. The parked copy
            // neither paints nor receives input, and the movable slot returns
            // to the navigation underlay when that owner becomes visible.
            val retainedMenuOwners = catalogMenuHandoffs.values.mapNotNull { handoff ->
                handoff.retainedOwner?.takeIf { handoff.retainForReturn && !handoff.completed }
            }
            val retainedPickerOwners = catalogPickerPageHandoffs.values.map { it.sourceOwner }
            (retainedMenuOwners + retainedPickerOwners).distinct().filter { owner ->
                playerSessions[owner]?.present == true && playerSurfaceHost(owner) == PlayerSurfaceHost.PARKED
            }.forEach { owner ->
                allEntries.firstOrNull { it.id == owner }?.let { parkedEntry ->
                    androidx.compose.runtime.key("catalog-player-parking", owner) {
                        CompositionLocalProvider(
                            LocalViewModelStoreOwner provides parkedEntry,
                            androidx.lifecycle.compose.LocalLifecycleOwner provides parkedEntry,
                            androidx.compose.ui.platform.LocalSavedStateRegistryOwner provides parkedEntry,
                            LocalSurfaceOwner provides owner,
                            LocalOwnerInlineMenuExclusion provides null,
                            LocalCoverBackdrop provides null,
                            LocalPopupCoverBackdrop provides null,
                        ) {
                            Box(Modifier.paintOnlyRetiringScene(true).fillMaxSize().graphicsLayer { alpha = 0f }) {
                                renderPlayerSurface(owner)
                                OwnerInlineMenuHost(owner)
                            }
                        }
                    }
                }
            }

            // The current Full is a sibling after the actual Mini, so its moving artwork
            // stays above the Mini glass while the source chrome can complete its fade.
            backStackEntry?.takeIf {
                it.id == playerOwner && playerSession != null &&
                    playerSurfaceHost(it.id) == PlayerSurfaceHost.FLOATING
            }?.let { entry ->
                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides entry,
                    androidx.lifecycle.compose.LocalLifecycleOwner provides entry,
                    androidx.compose.ui.platform.LocalSavedStateRegistryOwner provides entry,
                    LocalSurfaceOwner provides entry.id,
                    LocalCoverBackdrop provides null,
                    LocalPopupCoverBackdrop provides null,
                    LocalDemoGlassRasterScale provides .5f,
                ) {
                    renderPlayerSurface(entry.id)
                    // Current Full is above NavHost. Its sole live menu host must be above it
                    // too; on catalog push the same slot moves into the retained source page.
                    OwnerInlineMenuHost(entry.id)
                }
            }
            OwnerInlineMenuHost(foregroundMenuOwner, foreground = true, foregroundBackdrop = buttonCardBackdrop)
            val noticeBackdrop = if (playerOwnsInput) {
                playerOwner?.let { surfaceSource.inlineMenus.bodyBackdrop(it to "player") }
            } else if (currentRoute == Routes.IMMERSIVE) {
                playerOwner?.let(immersiveStageBackdrops::get)
            } else null
            val overlayBackdrop = noticeBackdrop ?: buttonCardBackdrop ?: rootBodyBackdrop
            CompositionLocalProvider(
                LocalGlassBackgroundBackdrop provides overlayBackdrop,
                LocalCoverBackdrop provides overlayBackdrop,
                LocalPopupCoverBackdrop provides overlayBackdrop,
            ) {
                SongDownloadFlowModals(
                    glassColor = miniBarColor,
                    viewModel = downloadFlowViewModel,
                )
                TopActionNoticeHost(
                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 8.dp).zIndex(16f),
                    onPresentationChanged = { actionNoticePresent = it },
                )
            }
            } // Retained source route and its playback card.
            } // One shared ReducedBackPreview bridge for NavHost and its current player.

            } // Catalog navigation also owns the global playback overlay.

            }
            } // LocalSongDownloadRequest provider.
        }
    }
}

}

}

}

} // Global glass material mode.

private val LocalPlayerSurface = staticCompositionLocalOf<@Composable (String) -> Unit> { { } }

@Composable
private fun playerCoverPresentation(
    session: PlayerSurfaceSession?, uri: Uri?, hostSize: IntSize, hostOrigin: Offset,
): PlayerCoverPresentation? {
    val cover = session?.cover ?: return null
    val pixels = preparedPlayerCoverPixels(uri)
    val uriKey = uri?.toString()
    val active = remember(session, cover) { derivedStateOf {
        val p = session.progress
        p > 0f && p < 1f && cover.surfaceSourceInRoot != null && cover.surfaceTarget != null
    } }
    // Source, measured anchor and ownership switch together with composition; progress
    // remains live. Artwork and native-size controls share progress, not a scale transform.
    val activeNow = active.value
    val sourceNow = cover.surfaceSourceInRoot
    val targetNow = cover.nativeTarget
    val anchorNow = cover.surfaceTarget
    val wholePage = sourceNow != null && cover.surfaceTarget != null
    val awaitingDecision = !cover.surfaceDecisionMade
    val composedActive = remember(activeNow) { mutableStateOf(activeNow) }
    return remember(cover, pixels, uriKey, composedActive, sourceNow, targetNow, anchorNow, wholePage, awaitingDecision, hostOrigin, hostSize) {
        PlayerCoverPresentation(cover, uriKey, pixels, composedActive, { session.progress }, hostOrigin,
            renderInsideArtwork = false,
            parentOffset = { playerSurfaceBounds(sourceNow?.translate(-hostOrigin) ?: session.source,
                hostSize.width.toFloat(), hostSize.height.toFloat(), session.progress).topLeft },
            renderTarget = { targetNow }, renderSurfaceSource = { sourceNow },
            renderPageAnchor = { anchorNow },
            awaitingSurfaceDecision = awaitingDecision, artworkOnlyScaled = wholePage)
    }
}
private val LocalPlayerSurfaceVisible = staticCompositionLocalOf<(String) -> Boolean> { { false } }
private val LocalPlayerSurfaceInputActive = staticCompositionLocalOf<(String) -> Boolean> { { false } }
private val LocalPlayerSurfaceNavigationHost = staticCompositionLocalOf<(String) -> Boolean> { { true } }
@Composable
private fun rememberChromeRouteProgressReporter(
    motion: SongChromeRouteMotion,
    owner: String,
    eligible: Boolean,
): ((() -> Float)?) -> Unit {
    val token = remember(owner) { Any() }
    val currentEligible by rememberUpdatedState(eligible)
    var retainedProvider by remember(owner) { mutableStateOf<(() -> Float)?>(null) }
    val provider = retainedProvider
    SideEffect {
        if (eligible && provider != null) motion.bindSource(owner, token, provider)
        else motion.unbindSource(owner, token)
    }
    return remember(motion, owner, token) {
        { provider ->
            retainedProvider = provider
            if (provider == null) motion.unbindSource(owner, token)
            else if (currentEligible) motion.bindSource(owner, token, provider)
        }
    }
}

private val LocalCatalogPlaybackBar = staticCompositionLocalOf<@Composable (String, Modifier) -> Unit> { { _, _ -> } }

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun NavigationDestinationSurface(
    ambientContent: Boolean = false,
    playbackBar: Boolean = false,
    retainedChrome: Boolean = true,
    drawBackground: Boolean = true,
    rasterizeBody: Boolean = false,
    inlineChromeOutside: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val entry = LocalViewModelStoreOwner.current as? NavBackStackEntry
    val owner = entry?.id
    val playerVisible = owner != null && LocalPlayerSurfaceVisible.current(owner)
    val playerInputActive = owner != null && LocalPlayerSurfaceInputActive.current(owner)
    val rasterizeStableRootBody = rasterizeBody && android.os.Build.VERSION.SDK_INT >= 33 &&
        !retainedChrome && entry?.destination?.route == Routes.ROOT && !playerVisible &&
        !LocalWindowInfo.current.isWindowFocused
    // Root's projection replays its retained producer, which already includes this background.
    val sharedCoverBackground = entry?.destination?.route in SharedCoverBackgroundRoutes ||
        (entry?.destination?.route == Routes.ROOT && !retainedChrome)
    val customBackground = LocalCustomPageBackground.current.takeIf {
        entry?.destination?.route in CustomBackgroundPageRoutes
    }
    var pageViewport by remember { mutableStateOf(IntSize.Zero) }
    val reportViewport = LocalCustomPageBackgroundViewportReporter.current
    val backgroundFrameAspect = pageViewport.takeIf { it.width > 0 && it.height > 0 }
        ?.let { it.width.toFloat() / it.height } ?: LocalCustomPageBackgroundFrameAspectRatio.current
    val sampledBackground = sharedCoverBackground || customBackground != null
    val artworkBackground: (@Composable BoxScope.() -> Unit)? =
        if (drawBackground && customBackground != null) ({ CustomPageBackgroundImage(customBackground) }) else null
    CompositionLocalProvider(LocalSurfaceOwner provides owner,
        LocalDemoGlassRasterScale provides .5f,
        LocalPlaybackPageBackgroundEnabled provides sampledBackground,
        LocalCustomPageBackgroundFrameAspectRatio provides backgroundFrameAspect) {
    GlassBackgroundSurface(
        allowHalfFilterSampling = true,
        replayDirectly = !sampledBackground || !drawBackground,
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned {
                if (pageViewport != it.size) pageViewport = it.size
                if (drawBackground && entry?.destination?.route in CustomBackgroundPageRoutes &&
                    it.size.width > 0 && it.size.height > 0) reportViewport(it.size)
            }
            .testTag(if (retainedChrome) "navigation_surface_${entry?.destination?.route}"
                else "retained_root_producer_surface"),
        background = if (drawBackground) Modifier.pageSceneBackground(customBackground) else Modifier,
        backgroundContent = artworkBackground,
    ) {
        val pageContent: @Composable (Modifier) -> Unit = { capture ->
            Box(Modifier.fillMaxSize().then(capture)
                .then(if (drawBackground) Modifier.playbackPageBackground(cacheMapping = true) else Modifier)
                .then(if (playerInputActive) Modifier.clearAndSetSemantics { } else Modifier)) {
                if (ambientContent && LocalCoverAmbient.current != null) TintedGlassContent(content) else content()
            }
        }
        // Every destination supplies its body to independent Popup windows. Keep playback bars,
        // the retained full player and PageMenuUnderlay outside this recording: a retained menu
        // snapshot reads this body and must never be captured back into the same layer.
        val layer = rememberGraphicsLayer()
        val backdrop = remember(layer) { CoverBackdrop(layer) }
        CompositionLocalProvider(LocalCoverBackdrop provides backdrop) {
            CaptureCoverBackdrop(bodyKey = owner?.let { it to "page" }) { capture ->
                val stableRootBasisCache = remember { arrayOfNulls<com.songguomusic.app.ui.components.MenuBackdropBasis>(1) }
                val bodyCapture = if (!retainedChrome && entry?.destination?.route == Routes.ROOT) {
                    // Experimental original-resolution reuse for the stable Home account scene only.
                    // Geometry/attachment uncertainty returns to Auto; source cropping remains an
                    // experiment and is not claimed equivalent to the old unbounded display list.
                    Modifier.drawWithContent {
                        val width = size.width
                        val height = size.height
                        val bounded = width.isFinite() && height.isFinite() &&
                            width > 0f && height > 0f && width <= 4096f && height <= 4096f &&
                            kotlin.math.ceil(width.toDouble()).toLong() *
                            kotlin.math.ceil(height.toDouble()).toLong() * 4L <= 20L * 1024L * 1024L
                        // Read placement only, never this producer's content/recapture/geometry
                        // signals: didRecord() must not invalidate its own recording draw.
                        val sourceCoordinates = if (rasterizeStableRootBody) backdrop.coordinates else null
                        val sourceAttached = sourceCoordinates?.isAttached == true &&
                            backdrop.ownerView?.isAttachedToWindow == true
                        val basis = if (sourceAttached) sourceCoordinates?.liveMenuBasis(stableRootBasisCache[0]).also { stableRootBasisCache[0] = it } else null
                        val unitIntegerBasis = basis != null &&
                            basis.x == Offset(1f, 0f) && basis.y == Offset(0f, 1f) &&
                            basis.origin.x % 1f == 0f && basis.origin.y % 1f == 0f
                        val sameSize = sourceAttached && sourceCoordinates?.size?.let {
                            it.width.toFloat() == width && it.height.toFloat() == height && layer.size == it
                        } == true
                        // RGBA8 is a bounded estimate, not a guarantee about driver allocation.
                        layer.compositingStrategy = if (rasterizeStableRootBody && bounded && sameSize && unitIntegerBasis)
                            LayerCompositingStrategy.Offscreen else LayerCompositingStrategy.Auto
                        drawContent()
                    }.then(capture)
                } else capture
                pageContent(bodyCapture)
            }
            if (playbackBar) owner?.let {
                CompositionLocalProvider(LocalGlassBackgroundBackdrop provides backdrop) {
                LocalCatalogPlaybackBar.current(it, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        if (retainedChrome) {
            owner?.let { LocalPlayerSurface.current(it) }
            // Full's movable slot already owns this carrier in either drawing host.
            // Pages without Full keep their ordinary owner-local menu underlay.
            if (!playerVisible && !inlineChromeOutside) PageMenuUnderlay(owner)
            // Catalog-capable menus are interactive owner-local chrome from first open. They
            // stay outside the sampled body and naturally underneath a newly pushed page.
            if (!inlineChromeOutside && (!playerVisible || owner != null && LocalPlayerSurfaceNavigationHost.current(owner)))
                OwnerInlineMenuHost(owner)
        }
    }
    }
}

@Composable
private fun PrepareImmersiveEnvironment(
    eligible: Boolean,
    pager: androidx.compose.foundation.pager.PagerState,
    viewModel: com.songguomusic.app.ui.screens.immersive.ImmersiveViewModel,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val homeSettled by remember(pager) {
        derivedStateOf {
            pager.currentPage == 0 && !pager.isScrollInProgress && pager.currentPageOffsetFraction == 0f
        }
    }
    var attempted by remember(context) { mutableStateOf(false) }
    LaunchedEffect(eligible, homeSettled, lifecycleState, context, resources) {
        if (!eligible || !homeSettled || attempted || lifecycleState != androidx.lifecycle.Lifecycle.State.RESUMED)
            return@LaunchedEffect
        // Keep Home's initial draw/navigation free of WebView startup work. Any
        // route, pager, overlay or lifecycle change cancels this pending warmup.
        kotlinx.coroutines.delay(1_200L)
        attempted = true
        launch(Dispatchers.Default) { prepareSoftLiquidPlaybackArtwork(resources) }
        com.songguomusic.app.visual.emily.EmilySceneRetainer.prewarm(context, viewModel.emilyHttpClient)
    }
}

/** Keep physical screen corners on the moving bounds, without scaling the player layout. */
private data class PlayerSurfaceClip(val width: Float, val height: Float, val corners: Shape) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        corners.createOutline(Size(width.coerceAtLeast(0f), height.coerceAtLeast(0f)), layoutDirection, density)
}

private fun Modifier.sourceInputEnabled(enabled: Boolean): Modifier = pointerInput(enabled) {
    if (!enabled) awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

internal fun shouldDeferHiddenRootArchive(
    firstHomeDrag: Boolean,
    rootInputAvailable: Boolean,
    archiveWasComposed: Boolean,
    archiveExposed: Boolean,
    currentIsHome: Boolean,
    settledIsHome: Boolean,
    targetIsHomeOrLibrary: Boolean,
): Boolean = firstHomeDrag && rootInputAvailable && !archiveWasComposed && !archiveExposed &&
    currentIsHome && settledIsHome && targetIsHomeOrLibrary

/** Non-inline restartable boundary that isolates frequent pager/chrome state reads from AppRoot(). */
@Composable
private fun IsolatedAppRootScope(content: @Composable () -> Unit) {
    content()
}
