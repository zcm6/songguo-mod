package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.ui.motion.progressivePageItem
import com.songguomusic.app.ui.motion.SettingsCardSourceKey
import com.songguomusic.app.ui.motion.surfaceReturnTarget

import com.songguomusic.app.ui.components.ReorderableLazyColumn
import com.songguomusic.app.ui.motion.releaseCoveredRootScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.GlassPanelMotion
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.LibraryCategory
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.prefs.browsingBuiltinSource
import com.songguomusic.app.data.prefs.browsingPluginId
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QishuiLibraryKind
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.TintedGlassContent
import com.songguomusic.app.ui.components.CaptureCoverBackdrop
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.TopLevelSearchChrome
import com.songguomusic.app.ui.components.playbackPageBackground
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.library.rememberLocalAudioPermissionRequest
import com.songguomusic.app.ui.screens.search.SearchViewModel
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MineScreen(
    onOpenLibrary: () -> Unit,
    onOpenLocalAlbum: (CatalogAlbum) -> Unit,
    onOpenLocalArtist: (CatalogArtist) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onOpenNeteasePlaylist: (Long) -> Unit,
    onOpenPlatformPlaylist: (PlatformPlaylist) -> Unit,
    onOpenSettings: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    contentBottomPadding: Dp = 176.dp,
    browseBottomPadding: (() -> Dp)? = null,
    isPageActive: Boolean = true,
    viewModel: MineViewModel = hiltViewModel(),
    collections: LibraryCollectionsViewModel = hiltViewModel(),
    onOpenHome: () -> Unit = {},
    onOpenPlayer: () -> Unit = {},
    searchViewModel: SearchViewModel = hiltViewModel(),
    onSearchVisibilityChanged: (Boolean) -> Unit = {},
    onScrollAtTopChanged: (Boolean) -> Unit = {},
    onOpenSourceLogin: (String) -> Unit = {},
    skipRetainedPageDraw: (() -> Boolean)? = null,
) {
    val nativeCategory by collections.category.collectAsStateWithLifecycle()
    val restoredBrowsingSource by viewModel.browsingSourceSelection.collectAsStateWithLifecycle()
    val browsingSelection = restoredBrowsingSource?.selection
    val browsingSourceReady = restoredBrowsingSource != null
    val selectedBuiltin = browsingBuiltinSource(browsingSelection)
    val selectedPluginId = browsingPluginId(browsingSelection)
    val pluginCandidate by viewModel.activePluginSource.collectAsStateWithLifecycle()
    val activePlugin = pluginCandidate?.takeIf { it.id == selectedPluginId }
    val pluginCategory by viewModel.pluginCategory.collectAsStateWithLifecycle()
    val pluginLibraryState by viewModel.pluginLibraryState.collectAsStateWithLifecycle()
    val category = if (selectedPluginId != null) pluginCategory else nativeCategory
    // A retained list must lay out the new recent order while the detail covers it,
    // so the closing animation can measure the updated row.
    val visits by collections.visits.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.CREATED)
    val collectionState by collections.state.collectAsStateWithLifecycle()
    val collectionRevision by collections.collectionRevision.collectAsStateWithLifecycle()
    val catalogNavigation = com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation()
    val localPlaylists by viewModel.playlists.collectAsStateWithLifecycle()
    val includesLocal = selectedBuiltin == MusicSource.LOCAL || browsingSelection == null
    val localMusic by viewModel.localMusic.collectAsStateWithLifecycle()
    val localDirectory = localMusic.directory.takeIf { includesLocal }
    val localPlaylistSongCounts = if (localDirectory != null) {
        val counts by viewModel.localPlaylistSongCounts.collectAsStateWithLifecycle()
        counts?.takeIf { it.directory === localDirectory }?.counts
    } else null
    val localSongCount = localDirectory?.songIds?.size
    val requestAudioPermission = rememberLocalAudioPermissionRequest { granted ->
        viewModel.refreshLocalLibrary(force = granted)
    }
    val neteaseSession by viewModel.neteaseSession.collectAsStateWithLifecycle()
    val neteasePlaylists by viewModel.neteasePlaylists.collectAsStateWithLifecycle()
    val cloudLoading by viewModel.cloudLoading.collectAsStateWithLifecycle()
    val playlistOrder by viewModel.playlistOrder.collectAsStateWithLifecycle()
    val platformPlaylists by viewModel.platformPlaylists.collectAsStateWithLifecycle()
    val platformPlaylistLoading by viewModel.platformPlaylistLoading.collectAsStateWithLifecycle()
    val catalogRefreshStates by viewModel.catalogRefreshStates.collectAsStateWithLifecycle()
    val qqSession by viewModel.qqSession.collectAsStateWithLifecycle()
    val kugouSession by viewModel.kugouSession.collectAsStateWithLifecycle()
    val qishuiSession by viewModel.qishuiSession.collectAsStateWithLifecycle()
    val bodianSession by viewModel.bodianSession.collectAsStateWithLifecycle()
    val qishuiCollectionState by viewModel.qishuiLibraryCollection.collectAsStateWithLifecycle()
    val qishuiCollection = qishuiCollectionState?.forSession(qishuiSession)
    var activeGlassColor by remember { mutableStateOf(playbackGlassColor) }
    var animatePaletteChanges by remember { mutableStateOf(false) }
    LaunchedEffect(isPageActive, playbackGlassColor) {
        if (isPageActive) {
            activeGlassColor = playbackGlassColor
            animatePaletteChanges = true
        } else {
            animatePaletteChanges = false
        }
    }
    val listeningPalette = animateListeningCardPalette(
        remember(activeGlassColor) { deriveAmbientCollectionPalette(activeGlassColor) },
        animate = isPageActive && animatePaletteChanges,
    )

    var createTargetSource by remember { mutableStateOf<MusicSource?>(null) }
    var renameTarget by remember { mutableStateOf<PlaylistEntity?>(null) }
    var deleteTarget by remember { mutableStateOf<PlaylistEntity?>(null) }
    var createPanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    var renamePanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    var deletePanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    LaunchedEffect(browsingSelection, activePlugin?.scope, activePlugin?.contentHash) {
        createTargetSource = null
        renameTarget = null
        deleteTarget = null
    }
    val listState = rememberLazyListState()
    val atTopChanged = androidx.compose.runtime.rememberUpdatedState(onScrollAtTopChanged)
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }
            .collect { atTopChanged.value(it) }
    }
    val topbarNavigationCollapsed by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    LaunchedEffect(isPageActive) {
        if (!isPageActive) {
            // These windows previously disappeared with the covered destination. Retaining
            // its body keeps scroll/artwork state, not an invisible login or destructive panel.
            createTargetSource = null
            renameTarget = null
            deleteTarget = null
        }
        releaseCoveredRootScroll(listState, isPageActive)
    }

    val platformSessions = remember(qqSession, kugouSession, qishuiSession, bodianSession) {
        mapOf(
            MusicSource.QQ to qqSession,
            MusicSource.KUGOU to kugouSession,
            MusicSource.QISHUI to qishuiSession,
            MusicSource.BODIAN to bodianSession,
        )
    }
    val accountLoadingSources = remember(cloudLoading, platformPlaylistLoading, catalogRefreshStates, qishuiCollection?.refresh) {
        buildSet {
            addAll(platformPlaylistLoading)
            addAll(catalogRefreshStates.filterValues { it.isRefreshing }.keys)
            if (cloudLoading) add(MusicSource.NETEASE)
            if (qishuiCollection?.refresh?.isRefreshing == true) add(MusicSource.QISHUI)
        }
    }
    val baselinePlaylists = remember(
        localSongCount,
        localPlaylists,
        localPlaylistSongCounts,
        neteaseSession,
        neteasePlaylists,
        platformSessions,
        platformPlaylists,
        qishuiCollection?.rows,
    ) {
        buildUnifiedPlaylistModels(
            localSongCount = localSongCount,
            localPlaylists = localPlaylists,
            localPlaylistSongCounts = localPlaylistSongCounts,
            neteaseSession = neteaseSession,
            neteasePlaylists = neteasePlaylists,
            platformSessions = platformSessions,
            platformPlaylists = platformPlaylists,
            qishuiCollection = qishuiCollection,
        )
    }
    val pluginStateCurrent = activePlugin?.let { source ->
        pluginLibraryState.sourceId == source.id && pluginLibraryState.scope == source.scope &&
            pluginLibraryState.contentHash == source.contentHash &&
            pluginLibraryState.category == category
    } == true
    val pluginPlaylists = remember(activePlugin, pluginLibraryState, category, pluginStateCurrent) {
        if (pluginStateCurrent) {
            pluginLibraryItems(pluginLibraryState.entries, category)
        } else emptyList()
    }
    val unifiedPlaylists = remember(baselinePlaylists, pluginPlaylists, selectedPluginId, playlistOrder) {
        applyPlaylistOrder(if (selectedPluginId != null) pluginPlaylists else baselinePlaylists, playlistOrder)
    }
    val availableSources = remember(neteaseSession, qqSession, kugouSession, qishuiSession, bodianSession) {
        availablePlaylistSources(
            neteaseLoggedIn = neteaseSession != null,
            loggedPlatformSources = buildSet {
                if (kugouSession?.loggedIn == true) add(MusicSource.KUGOU)
                if (qqSession?.loggedIn == true) add(MusicSource.QQ)
                if (qishuiSession?.loggedIn == true) add(MusicSource.QISHUI)
                if (bodianSession?.loggedIn == true) add(MusicSource.BODIAN)
            },
        )
    }
    val effectivePlaylistSource = selectedBuiltin ?: MusicSource.PLUGIN.takeIf { selectedPluginId != null }
    val builtinLoginRequired = selectedBuiltin != null && selectedBuiltin !in availableSources
    val accountIds = remember(neteaseSession, platformSessions) {
        buildMap {
            put(MusicSource.LOCAL, "local")
            neteaseSession?.let { put(MusicSource.NETEASE, it.profile.userId.toString()) }
            platformSessions.forEach { (source, session) ->
                if (session?.loggedIn == true && session.userId.isNotBlank() &&
                    (source != MusicSource.QISHUI || session.hasQishuiLibraryIdentity())) put(source, session.userId)
            }
        }
    }
    val onlineAccounts = remember(accountIds, effectivePlaylistSource) {
        onlineCollectionAccounts(accountIds, effectivePlaylistSource)
    }
    val collectionKey = libraryCollectionKey(category, onlineAccounts)
    val visiblePlaylists = remember(browsingSourceReady, selectedPluginId, unifiedPlaylists, category, effectivePlaylistSource,
        visits, accountIds, collectionState, localDirectory) {
        if (!browsingSourceReady) {
            emptyList()
        } else if (selectedPluginId != null) {
            unifiedPlaylists
        } else {
            val entries = when (category) {
                LibraryCategory.RECENT -> recentLibraryItems(visits, unifiedPlaylists, accountIds, localDirectory)
                LibraryCategory.CREATED -> unifiedPlaylists.filter { it.isMineEntry() }
                LibraryCategory.COLLECTED -> unifiedPlaylists.filter { it.isCollectedPlaylist() }
                LibraryCategory.ALBUMS, LibraryCategory.ARTISTS -> {
                    val online = collectionState.entries.takeIf { collectionState.requestKey == collectionKey }.orEmpty()
                    val local = if (category == LibraryCategory.ALBUMS) localDirectory?.albums else localDirectory?.artists
                    online + local.orEmpty()
                }
            }
            entries.filter { effectivePlaylistSource == null || it.source == effectivePlaylistSource }
        }
    }
    val activeLibraryRows by rememberUpdatedState(if (isPageActive) visiblePlaylists else emptyList())
    val visiblePlaylistKeys = remember(visiblePlaylists) { visiblePlaylists.map(UnifiedPlaylistUiModel::stableKey) }
    LaunchedEffect(browsingSourceReady, selectedPluginId, category, onlineAccounts, isPageActive, collectionRevision) {
        if (isPageActive && browsingSourceReady && selectedPluginId == null) collections.load(category, onlineAccounts)
    }
    val playlistRefreshTargets = remember(effectivePlaylistSource, availableSources) {
        accountPlaylistRefreshTargets(effectivePlaylistSource, availableSources)
    }
    val playlistCatalogRefreshing = remember(playlistRefreshTargets, accountLoadingSources) {
        playlistRefreshTargets.any(accountLoadingSources::contains)
    }
    val requestedCollectionLoading = selectedPluginId == null && collectionState.requestKey == collectionKey &&
        collectionState.loading
    val localLoading = includesLocal && localMusic.status == LocalMusicReadStatus.LOADING
    val libraryContentLoading = !browsingSourceReady || localLoading || playlistCatalogRefreshing || requestedCollectionLoading ||
        (activePlugin != null && (!pluginStateCurrent || pluginLibraryState.loading))
    val scopedSourceName = selectedBuiltin?.displayName ?: activePlugin?.name
        ?: "插件音源".takeIf { selectedPluginId != null }
    val pluginLoginRequired = activePlugin != null && activePlugin.accountId == null && "signIn" in activePlugin.capabilities
    val refreshWorkRunning by rememberUpdatedState(localLoading || if (activePlugin != null) pluginStateCurrent && pluginLibraryState.loading
        else playlistCatalogRefreshing || requestedCollectionLoading)
    var refreshing by remember(browsingSelection, category, isPageActive) { mutableStateOf(false) }
    LaunchedEffect(refreshing, browsingSelection, category, isPageActive) {
        if (refreshing) {
            // Give the launched refreshes a frame to publish their scoped loading states.
            withFrameNanos { }
            withFrameNanos { }
            snapshotFlow { refreshWorkRunning }.first { !it }
            refreshing = false
        }
    }
    val refreshEnabled = isPageActive && browsingSourceReady && !builtinLoginRequired && !pluginLoginRequired &&
        (activePlugin != null || includesLocal || playlistRefreshTargets.isNotEmpty())
    val pullRefreshState = rememberLibraryPullRefreshState()
    val spatialMotion = LocalSongMotion.current.spatialMotionEnabled
    fun refreshLibrary() {
        if (!refreshEnabled || refreshing || refreshWorkRunning) return
        refreshing = true
        if (activePlugin != null) {
            viewModel.loadPluginLibrary(force = true)
            return
        }
        if (includesLocal) viewModel.refreshLocalLibrary(force = true)
        collections.load(category, onlineAccounts, force = true)
        playlistRefreshTargets.forEach { source ->
            if (source == MusicSource.NETEASE) viewModel.forceRefreshCloudPlaylists()
            else viewModel.forceRefreshPlatformPlaylists(source)
        }
    }
    val scopedLoginKey = browsingSelection.takeIf { builtinLoginRequired || pluginLoginRequired }
    val pluginCreationSupported = activePlugin?.let { source ->
        "createPlaylist" in source.capabilities && ("account" !in source.capabilities || source.accountId != null)
    } == true
    val includesQishui = selectedBuiltin == MusicSource.QISHUI || browsingSelection == null && qishuiSession?.loggedIn == true
    val qishuiAccountId = accountIds[MusicSource.QISHUI]
    val hasQishuiVisits = remember(visits, qishuiAccountId) {
        qishuiAccountId != null && visits.any {
            it.source == MusicSource.QISHUI && it.accountId == qishuiAccountId
        }
    }
    val qishuiFeedback = if (browsingSourceReady && includesQishui &&
        category !in listOf(LibraryCategory.ALBUMS, LibraryCategory.ARTISTS)
    ) qishuiLibraryFeedback(
        category, qishuiSession, catalogRefreshStates[MusicSource.QISHUI], qishuiCollection?.refreshFor(category), hasQishuiVisits,
    ) else null
    val retryQishui = { viewModel.forceRefreshPlatformPlaylists(MusicSource.QISHUI) }
    val qishuiRetryEnabled = isPageActive && MusicSource.QISHUI !in accountLoadingSources
    val libraryMessages = if (selectedPluginId != null) {
        listOfNotNull(pluginLibraryState.error.takeIf { pluginStateCurrent && visiblePlaylists.isNotEmpty() })
    } else if (category == LibraryCategory.CREATED || category == LibraryCategory.COLLECTED) {
        listOfNotNull(catalogRefreshStates[MusicSource.QQ]?.errorMessage?.takeIf {
            browsingSourceReady && qqSession?.loggedIn == true && (selectedBuiltin == MusicSource.QQ || browsingSelection == null)
        })
    } else {
        collectionState.messages.takeIf {
            collectionState.requestKey == collectionKey && category in listOf(LibraryCategory.ALBUMS, LibraryCategory.ARTISTS)
        }.orEmpty()
    }
    val emptyCombinedCatalog = browsingSourceReady && browsingSelection == null && visiblePlaylists.isEmpty() &&
        !requestedCollectionLoading && category in listOf(LibraryCategory.ALBUMS, LibraryCategory.ARTISTS)
    val localReadMessage = if (selectedBuiltin == MusicSource.LOCAL || emptyCombinedCatalog) when (localMusic.status) {
        LocalMusicReadStatus.PERMISSION_REQUIRED -> "允许读取设备音乐后，即可查看本地歌曲、专辑和歌手"
        LocalMusicReadStatus.UNAVAILABLE -> "暂时无法读取设备音乐"
        else -> null
    } else null
    val needsLocalPermission = localMusic.status == LocalMusicReadStatus.PERMISSION_REQUIRED
    val localActionLabel = if (needsLocalPermission) "授权读取音乐" else "重新读取"
    val localAction: () -> Unit = if (needsLocalPermission) requestAudioPermission else {
        { viewModel.refreshLocalLibrary(force = true) }
    }
    val localNoticeAboveRows = localReadMessage != null && visiblePlaylists.isNotEmpty()
    val qishuiIssueAboveRows = qishuiFeedback?.issue?.takeIf { visiblePlaylists.isNotEmpty() || localReadMessage != null }
    val qishuiEmpty = qishuiFeedback?.takeIf { selectedBuiltin == MusicSource.QISHUI || it.issue != null && localReadMessage == null }
    val retryEmptyQishui = localReadMessage == null && qishuiEmpty?.issue != null
    val hasLibraryMessages = libraryMessages.isNotEmpty() || localNoticeAboveRows || qishuiIssueAboveRows != null

    LifecycleResumeEffect(isPageActive) {
        viewModel.setPageActive(isPageActive)
        onPauseOrDispose { viewModel.setPageActive(false) }
    }
    if (isPageActive && browsingSourceReady && includesLocal) {
        LifecycleResumeEffect(viewModel) {
            viewModel.refreshLocalLibrary()
            onPauseOrDispose { }
        }
    }
    val rootBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
    DisposableEffect(rootBodyActivity, listState) {
        val unregister = rootBodyActivity?.registerBusySource { listState.isScrollInProgress }
        onDispose { unregister?.invoke() }
    }
    val searchLayer = rememberGraphicsLayer()
    val searchBackdrop = remember(searchLayer) { CoverBackdrop(searchLayer) }
    TintedGlassContent {
    CompositionLocalProvider(LocalCoverBackdrop provides searchBackdrop) {
    val bodyModifier = Modifier.fillMaxSize()
    val pageModifier = if (skipRetainedPageDraw == null) bodyModifier else bodyModifier.drawWithContent {
        if (!skipRetainedPageDraw()) drawContent()
    }
    Box(pageModifier) {
    CaptureCoverBackdrop { capture ->
    Box(Modifier.fillMaxSize().then(capture).playbackPageBackground(cacheMapping = true)) {
        LibraryEdgeBounceViewport(
            state = listState, modifier = Modifier.fillMaxSize(), enabled = isPageActive,
        ) { nativeOverscrollEnabled ->
        // Consume the list's unhandled top-edge pulls before the surrounding edge bounce.
        Box(Modifier.fillMaxSize().testTag("library_pull_to_refresh")
            .pullToRefresh(refreshing, pullRefreshState, enabled = refreshEnabled && (refreshing || !refreshWorkRunning),
                onRefresh = ::refreshLibrary)
            .semantics {
                if (refreshEnabled && !refreshing && !refreshWorkRunning) {
                    customActions = listOf(CustomAccessibilityAction("刷新音乐库") { refreshLibrary(); true })
                }
            }) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            if (spatialMotion) translationY = libraryPullListOffset(pullRefreshState.distanceFraction).dp.toPx()
        }) {
        UnifiedPlaylistGlassGroup(state = listState, playlistKeys = visiblePlaylistKeys,
            palette = listeningPalette)
        val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val listContentPadding = remember(statusBarTop, navBarBottom, contentBottomPadding, browseBottomPadding) {
            val base = PaddingValues(
                start = PageCardMetrics.HorizontalPadding,
                top = statusBarTop + 68.dp,
                end = PageCardMetrics.HorizontalPadding,
                bottom = contentBottomPadding,
            )
            browseBottomPadding?.let { bottom ->
                object : PaddingValues by base {
                    override fun calculateBottomPadding(): Dp = navBarBottom + bottom()
                }
            } ?: base
        }
        ReorderableLazyColumn(
            items = visiblePlaylists,
            keys = visiblePlaylistKeys,
            rowHeight = com.songguomusic.app.ui.components.musicListRowStride(),
            reorderEnabled = isPageActive && (category == LibraryCategory.CREATED || category == LibraryCategory.COLLECTED),
            // This retained list is drawn both in place and through the return projection.
            // Keep stationary rows at their measured slots across both drawing paths.
            animatePlacement = false,
            animateReorderPlacement = false,
            userScrollEnabled = isPageActive,
            bottomDragInset = contentBottomPadding,
            nativeOverscrollEnabled = nativeOverscrollEnabled,
            occludeContentBehindLiftedRow = true,
            onMove = { from, to ->
                viewModel.movePlaylist(
                    currentKeys = unifiedPlaylists.map(UnifiedPlaylistUiModel::stableKey),
                    visibleKeys = visiblePlaylistKeys,
                    fromIndex = from,
                    toIndex = to,
                )
            },
            modifier = Modifier.fillMaxSize().testTag("library_scroll"),
            state = listState,
            // Share page-card gutters with Home, Settings and collection detail screens.
            contentPadding = listContentPadding,
            header = {
                item(key = "playlist-header") {
                    Box(Modifier.progressivePageItem().testTag(
                        if (visiblePlaylists.isNotEmpty() || !libraryContentLoading) "library_content_ready"
                        else "library_content_loading",
                    )) {
                        UnifiedPlaylistHeader(
                            selectedCategory = category,
                            onSelectCategory = { selected ->
                                if (selectedPluginId == null) collections.select(selected)
                                else if (activePlugin != null) viewModel.selectPluginCategory(selected)
                            },
                            selectedSource = effectivePlaylistSource,
                            isPageActive = isPageActive,
                            scopedSourceName = scopedSourceName,
                            pluginCreationSupported = pluginCreationSupported,
                            creationAvailable = browsingSourceReady && !builtinLoginRequired,
                            onCreatePlaylist = { source ->
                                createPanel?.takeIf { it.closing && it.canReopen }?.reopen()
                                createTargetSource = source
                            },
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                }
                if (hasLibraryMessages) {
                    item(key = PlaylistGroupHeaderKey) {
                        Column(Modifier.progressivePageItem(sharedAnchor = .78f).fillMaxWidth().padding(vertical = 8.dp)) {
                            if (localNoticeAboveRows) {
                                UnifiedPlaylistEmptyState(palette = listeningPalette, groupedSurface = true,
                                    message = localReadMessage.orEmpty(), onAction = localAction, actionLabel = localActionLabel,
                                    actionTag = "library_local_read_action", actionEnabled = isPageActive)
                            }
                            if (qishuiIssueAboveRows != null) {
                                UnifiedPlaylistEmptyState(palette = listeningPalette, groupedSurface = true,
                                    message = qishuiIssueAboveRows, onAction = retryQishui, actionLabel = "重试汽水同步",
                                    actionTag = "library_qishui_retry", actionEnabled = qishuiRetryEnabled)
                            }
                            libraryMessages.forEach { message ->
                                Text(message, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                            }
                        }
                    }
                }
                if (visiblePlaylists.isEmpty()) {
                    item(key = PlaylistGroupEmptyKey) {
                        UnifiedPlaylistEmptyState(
                            modifier = Modifier.progressivePageItem(sharedAnchor = .78f),
                            palette = listeningPalette,
                            connectedHeader = hasLibraryMessages,
                            groupedSurface = true,
                            onAction = when {
                                localReadMessage != null -> localAction
                                scopedLoginKey != null -> { { onOpenSourceLogin(scopedLoginKey) } }
                                retryEmptyQishui -> retryQishui
                                else -> null
                            },
                            actionLabel = when {
                                localReadMessage != null -> localActionLabel
                                retryEmptyQishui -> "重试汽水同步"
                                else -> "登录"
                            },
                            actionTag = when {
                                localReadMessage != null -> "library_local_read_action"
                                retryEmptyQishui -> "library_qishui_retry"
                                else -> "library_source_login"
                            },
                            actionEnabled = if (retryEmptyQishui) qishuiRetryEnabled else isPageActive,
                            message = when {
                                !browsingSourceReady -> "正在读取音源…"
                                localReadMessage != null -> localReadMessage
                                selectedBuiltin == MusicSource.LOCAL && localLoading -> "正在读取设备音乐…"
                                selectedBuiltin == MusicSource.LOCAL && category == LibraryCategory.ALBUMS -> "设备曲库中暂无专辑"
                                selectedBuiltin == MusicSource.LOCAL && category == LibraryCategory.ARTISTS -> "设备曲库中暂无歌手"
                                builtinLoginRequired || pluginLoginRequired -> "登录${scopedSourceName.orEmpty()}后查看歌单和收藏"
                                selectedPluginId != null && activePlugin == null -> "此音源暂不可用"
                                activePlugin != null && (!pluginStateCurrent || pluginLibraryState.loading) -> "正在同步…"
                                activePlugin != null && pluginLibraryState.error != null -> pluginLibraryState.error.orEmpty()
                                activePlugin != null && category == LibraryCategory.RECENT -> "暂无最近播放"
                                activePlugin != null && category == LibraryCategory.CREATED -> "暂无创建的歌单或喜欢的音乐"
                                qishuiEmpty != null -> qishuiEmpty.emptyMessage
                                requestedCollectionLoading || playlistCatalogRefreshing -> "正在同步…"
                                category == LibraryCategory.RECENT -> "最近打开的歌单、专辑和歌手会显示在这里"
                                category == LibraryCategory.CREATED -> "还没有创建的歌单，点新建按钮"
                                category == LibraryCategory.COLLECTED -> "还没有收藏的歌单"
                                category == LibraryCategory.ALBUMS -> "暂无收藏专辑"
                                else -> "暂无关注歌手"
                            },
                        )
                    }
                }
            },
        ) { playlist, index, lifted ->
            UnifiedPlaylistRow(
                modifier = Modifier.progressivePageItem(sharedAnchor = .78f),
                item = playlist,
                index = index,
                itemCount = visiblePlaylists.size,
                palette = listeningPalette,
                onOpen = { item ->
                    val destination = item.destination
                    fun open() {
                        when (destination) {
                            PlaylistDestination.LocalLibrary -> onOpenLibrary()
                            is PlaylistDestination.LocalPlaylist -> if (needsLocalPermission) requestAudioPermission() else onOpenPlaylist(destination.id)
                            is PlaylistDestination.NeteasePlaylist -> onOpenNeteasePlaylist(destination.id)
                            is PlaylistDestination.Platform -> onOpenPlatformPlaylist(destination.playlist)
                            is PlaylistDestination.Album -> if (destination.album.source == MusicSource.LOCAL) onOpenLocalAlbum(destination.album)
                                else catalogNavigation.openAlbum(destination.album)
                            is PlaylistDestination.Artist -> if (destination.artist.source == MusicSource.LOCAL) onOpenLocalArtist(destination.artist)
                                else catalogNavigation.openArtist(destination.artist)
                            null -> Unit
                        }
                    }
                    val row = item.qishuiPlaylist
                    if (row == null) open() else collections.openQishuiLibraryEntry(row) {
                        val catalogKey = when (destination) {
                            is PlaylistDestination.Album -> destination.album.stableKey
                            is PlaylistDestination.Artist -> destination.artist.stableKey
                            else -> null
                        }
                        if (item !in activeLibraryRows || catalogKey != null && catalogNavigation.isCurrentDetail(catalogKey)) {
                            return@openQishuiLibraryEntry false
                        }
                        open()
                        catalogKey != null && catalogNavigation.isCurrentDetail(catalogKey)
                    }
                },
                onRename = { it.localEntity?.let { entity ->
                    renamePanel?.takeIf { panel -> panel.closing && panel.canReopen }?.reopen()
                    renameTarget = entity
                } },
                onDelete = { it.localEntity?.let { entity ->
                    deletePanel?.takeIf { panel -> panel.closing && panel.canReopen }?.reopen()
                    deleteTarget = entity
                } },
                lifted = lifted,
                connectedHeader = hasLibraryMessages,
                groupedSurface = true,
                isPageActive = isPageActive,
            )
        }
        }
        val showPullMark by remember(pullRefreshState) {
            derivedStateOf { pullRefreshState.distanceFraction > 0f }
        }
        if (refreshEnabled && (refreshing || showPullMark)) {
            LibraryPullRefreshMark(
                state = pullRefreshState,
                refreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter)
                    .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
                        50.dp),
            )
        }
        }
        }
    }
    }
    TopLevelSearchChrome(
        searchViewModel = searchViewModel,
        navigationCollapsed = topbarNavigationCollapsed,
        playbackGlassColor = playbackGlassColor,
        isPageActive = isPageActive,
        leftGlyph = SoftLiquidGlyph.HOME,
        leftLabel = "首页",
        onLeftClick = onOpenHome,
        rightGlyph = SoftLiquidGlyph.SETTINGS,
        rightLabel = "设置",
        onRightClick = onOpenSettings,
        // Keep this target registered while Root is covered by the settings page.
        rightModifier = Modifier.surfaceReturnTarget(
            SettingsCardSourceKey, cornerRadius = 20.dp,
        ),
        onOpenPlayer = onOpenPlayer,
        onSearchVisibilityChanged = onSearchVisibilityChanged,
        testTagPrefix = "library",
    )
    }
    }
    }

    if (isPageActive) {
    androidx.compose.runtime.CompositionLocalProvider(
        com.songguomusic.app.ui.motion.LocalPagerTapRecovery provides null,
    ) {
    createTargetSource?.let { source ->
        val sourceName = if (source == MusicSource.PLUGIN) activePlugin?.name.orEmpty() else source.displayName
        val title = if (source == MusicSource.LOCAL) "新建本地歌单"
            else "新建${sourceName}歌单"
        LibraryCreatePlaylistDialog(
            title = title,
            sourceName = sourceName,
            glassColor = playbackGlassColor,
            onDismiss = { createTargetSource = null },
            onPanelReady = { panel ->
                createPanel = panel;
                { if (createPanel === panel) createPanel = null }
            },
        ) { name ->
            viewModel.createPlaylist(source, name)
            createTargetSource = null
        }
    }
    renameTarget?.let { target ->
        PlaylistNameDialog(
            title = "重命名歌单",
            action = "保存",
            initial = target.name,
            glassColor = playbackGlassColor,
            onDismiss = { renameTarget = null },
            onPanelReady = { panel ->
                renamePanel = panel;
                { if (renamePanel === panel) renamePanel = null }
            },
        ) { name ->
            viewModel.renamePlaylist(target.id, name)
            renameTarget = null
        }
    }
    deleteTarget?.let { target ->
        LiquidGlassConfirmDialog(
            title = "删除歌单",
            message = "确定删除“${target.name}”吗？歌单中的本地歌曲文件不会被删除。",
            confirmLabel = "删除", destructive = true,
            onConfirm = { viewModel.deletePlaylist(target.id); deleteTarget = null },
            onDismiss = { deleteTarget = null }, onPanelReady = { panel ->
                deletePanel = panel;
                { if (deletePanel === panel) deletePanel = null }
            },
        )
    }
    }
    }
}
