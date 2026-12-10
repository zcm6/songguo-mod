package com.songguomusic.app.ui.screens.search

import com.songguomusic.app.ui.theme.songTextColor
import com.songguomusic.app.ui.screens.catalog.catalogEntrySource

import com.songguomusic.app.ui.components.LiquidGlassOverlay
import com.songguomusic.app.ui.components.LocalPlaybackPageBackgroundEnabled
import androidx.activity.compose.BackHandler
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.ui.focus.onFocusChanged
import com.songguomusic.app.ui.components.rememberGlassPanelMotion
import com.songguomusic.app.ui.components.ButtonGlassExpansion
import com.songguomusic.app.ui.components.ButtonGlassExpansionProfile
import com.songguomusic.app.ui.components.ReferenceButtonCardBackground
import com.songguomusic.app.ui.components.paintOnlyRetiringScene
import com.songguomusic.app.ui.motion.sourceSurfaceMotion
import com.songguomusic.app.ui.motion.contentArrival
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.songguomusic.app.ui.components.songMetadataMarquee
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField
import androidx.compose.material3.Scaffold
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.R
import com.songguomusic.app.ui.components.ClearGlassInk
import com.songguomusic.app.ui.components.ClearGlassSecondaryInk
import com.songguomusic.app.ui.components.playbackGlassForegroundColor
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.CatalogCollectionSourceMark
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.liquidTouchLight
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.favoriteCelebration
import com.songguomusic.app.ui.components.rememberFavoriteCelebration
import com.songguomusic.app.ui.components.SongRowMoreGlyph
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.InstalledMusicPlugin
import com.songguomusic.app.data.plugins.MusicPluginStore
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.supportsArtistCatalog
import com.songguomusic.app.data.model.supportsAlbumCatalog
import com.songguomusic.app.data.prefs.MineLayoutRepository
import com.songguomusic.app.data.prefs.SearchHistoryRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.MusicCatalogRepository
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalSongDownloadRequest
import com.songguomusic.app.ui.components.LocalGlassMenuImmediate
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import com.songguomusic.app.ui.components.MusicSourceMark
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.searchCardOpeningSpring
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.screens.catalog.CatalogSongCommentsMenuItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val playlistRepository: PlaylistRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val accountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val catalogRepository: MusicCatalogRepository,
    settingsRepository: SettingsRepository,
    mineLayoutRepository: MineLayoutRepository,
    private val searchHistoryRepository: SearchHistoryRepository,
    private val playerController: PlayerController,
    private val pluginStore: MusicPluginStore,
    private val musicPlugins: MusicPluginRepository,
    private val pluginAppRepository: PluginAppRepository,
) : ViewModel() {

    private val allSongs = MutableStateFlow<List<Song>>(emptyList())
    private val query = MutableStateFlow("")
    private var searchOpenedForSource: String? = null
    private val mutableOnlineResults = MutableStateFlow<List<Song>>(emptyList())
    private val mutableArtistResults = MutableStateFlow<List<CatalogArtist>>(emptyList())
    private val mutableAlbumResults = MutableStateFlow<List<CatalogAlbum>>(emptyList())
    private val mutableResultKind = MutableStateFlow(SearchResultKind.SONGS)
    private val retryGeneration = MutableStateFlow(0L)
    private val searchDelay = SearchRequestDebouncer<CatalogSearchKey>()
    private val mutableSearchError = MutableStateFlow<String?>(null)
    private val mutableLoadMoreError = MutableStateFlow<String?>(null)
    private val mutableOnlineLoading = MutableStateFlow(false)
    private val mutableOnlineLoadingMore = MutableStateFlow(false)
    private val mutableOnlineHasMore = MutableStateFlow(false)
    private val localVisibleLimit = MutableStateFlow(SEARCH_PAGE_SIZE)
    private var nextOnlineOffset = SEARCH_PAGE_SIZE
    private var searchGeneration = 0L
    private var loadMoreJob: Job? = null
    private val mutablePlayingOnlineId = MutableStateFlow<String?>(null)
    private val mutableNotice = MutableStateFlow<String?>(null)
    private val browsingSelection = mineLayoutRepository.sourceSwitcherSelection
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val activePluginSource = pluginAppRepository.activeSource
    private val mutableOnlineResultKey = MutableStateFlow<CatalogSearchKey?>(null)
    internal val onlineResultKey: StateFlow<CatalogSearchKey?> = mutableOnlineResultKey
    private val pluginResultScopes = mutableMapOf<String, String>()
    private var pluginResultsSelection: String? = null
    private var pluginPlaylistLoadJob: Job? = null
    private var pluginPlaylistLoadRevision = 0L
    internal val pluginPlaylistTarget = MutableStateFlow<PluginSearchAction?>(null)
    internal val pluginWritablePlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    internal val pluginPlaylistsLoading = MutableStateFlow(false)
    internal val pluginPlaylistAdding = MutableStateFlow(false)

    val onlineResults: StateFlow<List<Song>> = mutableOnlineResults
    val artistResults: StateFlow<List<CatalogArtist>> = mutableArtistResults
    val albumResults: StateFlow<List<CatalogAlbum>> = mutableAlbumResults
    val searchError: StateFlow<String?> = mutableSearchError
    val loadMoreError: StateFlow<String?> = mutableLoadMoreError
    val onlineLoading: StateFlow<Boolean> = mutableOnlineLoading
    val loadingMore: StateFlow<Boolean> = mutableOnlineLoadingMore
    val playingOnlineId: StateFlow<String?> = mutablePlayingOnlineId
    val notice: StateFlow<String?> = mutableNotice
    val history: StateFlow<List<String>> = searchHistoryRepository.history
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val rememberedSource: StateFlow<MusicSource> = searchHistoryRepository.selectedSource
        .stateIn(viewModelScope, SharingStarted.Eagerly, MusicSource.NETEASE)
    private val builtInSources: StateFlow<List<MusicSource>> = combine(
        settingsRepository.onlyLoggedInSearchSources,
        accountRepository.session.map { it != null },
        platformAccountRepository.session(MusicSource.QQ).map { it?.loggedIn == true },
        platformAccountRepository.session(MusicSource.KUGOU).map { it?.loggedIn == true },
        platformAccountRepository.session(MusicSource.QISHUI).map { it?.loggedIn == true },
    ) { onlyLoggedIn, netease, qq, kugou, qishui ->
        val loggedInSources = buildSet {
            if (netease) add(MusicSource.NETEASE)
            if (qq) add(MusicSource.QQ)
            if (kugou) add(MusicSource.KUGOU)
            if (qishui) add(MusicSource.QISHUI)
        }
        resolveSearchSourceOptions(onlyLoggedIn, loggedInSources)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, searchSourceOptions.filter { it != MusicSource.PLUGIN })
    private val pluginsForSearch = combine(
        pluginStore.plugins, settingsRepository.onlyLoggedInSearchSources,
        musicPlugins.accountChanges.onStart { emit("") },
    ) { installed, onlyLoggedIn, _ ->
        val searchable = installed.filter { plugin ->
            val capabilities = plugin.capabilities
            plugin.enabled && "search" in capabilities &&
                (!onlyLoggedIn || ("signIn" !in capabilities && "account" !in capabilities) ||
                    musicPlugins.isSignedIn(plugin.manifest.id))
        }.mapTo(mutableSetOf()) { it.manifest.id }
        SearchPluginOptions(installed, searchable)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchPluginOptions())
    private val searchAvailability = combine(builtInSources, pluginsForSearch) { sources, options ->
        SearchAvailability(visibleSearchSourceOptions(sources, options.searchable.isNotEmpty()), options)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchAvailability())
    internal val sourceScope = combine(
        browsingSelection, rememberedSource, searchAvailability, activePluginSource,
    ) { selection, remembered, availability, plugin ->
        resolveSearchSourceScope(selection, remembered, availability.sources,
            availability.plugins.installed, availability.plugins.searchable, plugin)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SearchSourceScope(MusicSource.NETEASE))
    val availableSources: StateFlow<List<MusicSource>> = searchAvailability.map { it.sources }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), SearchAvailability().sources)
    private val selectedSource = sourceScope.map { it.source }.distinctUntilChanged()
    val onlineEnabled: StateFlow<Boolean> = settingsRepository.onlineSourceEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)
    val resultKind: StateFlow<SearchResultKind> = combine(selectedSource, mutableResultKind) { source, kind ->
        resolveSearchResultKind(source, kind)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), SearchResultKind.SONGS)
    private val allLocalResults: StateFlow<List<Song>> = combine(allSongs, query, selectedSource) { all, text, source ->
        if (source != MusicSource.LOCAL || text.isBlank()) emptyList() else {
            val keyword = text.trim()
            all.filter {
                it.title.contains(keyword, ignoreCase = true) ||
                    it.artist.contains(keyword, ignoreCase = true) ||
                    it.album.contains(keyword, ignoreCase = true)
            }
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    val localResults: StateFlow<List<Song>> = combine(allLocalResults, localVisibleLimit) { all, limit ->
        all.take(limit)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    private val localHasMore = combine(allLocalResults, localVisibleLimit) { all, limit -> all.size > limit }
    val hasMoreResults: StateFlow<Boolean> = combine(selectedSource, localHasMore, mutableOnlineHasMore) { source, local, online ->
        if (source == MusicSource.LOCAL) local else online
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)
    val localFavoriteIds = playlistRepository.favoriteIdsForUi
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())
    val neteaseLikedSongIds = accountRepository.likedSongIds
    val platformLikedKeys = platformAccountRepository.likedKeys

    init {
        viewModelScope.launch {
            musicPlugins.accountChanges.collectLatest { id ->
                if (id in pluginResultScopes || pluginPlaylistTarget.value?.pluginId == id) {
                    mutableOnlineResults.value = emptyList()
                    dismissPluginPlaylistPicker()
                    retryGeneration.value++
                }
            }
        }
        viewModelScope.launch {
            // Home precomposes search; opening the app is not a request to scan MediaStore.
            var localLoaded = false
            combine(query, selectedSource) { text, source -> source == MusicSource.LOCAL && text.isNotBlank() }
                .distinctUntilChanged().collectLatest { needsLocalSongs ->
                    if (needsLocalSongs && !localLoaded) {
                        try {
                            allSongs.value = musicRepository.loadSongs()
                            localLoaded = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            mutableNotice.value = "本地音乐加载失败，请检查读取权限后重试"
                        }
                    }
                }
        }
        viewModelScope.launch {
            combine(browsingSelection, rememberedSource, availableSources) { selection, remembered, available ->
                if (selection == null) fallbackSearchSource(remembered, available).takeIf { it != remembered }
                else null
            }.distinctUntilChanged().collectLatest { effective ->
                if (effective != null && browsingSelection.value == null) {
                    searchHistoryRepository.setSelectedSource(effective)
                }
            }
        }
        viewModelScope.launch {
            var lastRequestedSelection: String? = null
            combine(query, onlineEnabled, sourceScope, mutableResultKind, retryGeneration) { text, enabled, scope, kind, retry ->
                CatalogSearchRequest(scope.key(text, kind), enabled, scope, retry)
            }.distinctUntilChanged().collectLatest { request ->
                val (requestedKey, enabled, scope) = request
                val (text, source, kind) = requestedKey
                // Cancel obsolete requests immediately, not after the next debounce window.
                searchGeneration++
                dismissPluginPlaylistPicker()
                loadMoreJob?.cancel()
                loadMoreJob = null
                localVisibleLimit.value = SEARCH_PAGE_SIZE
                mutableOnlineHasMore.value = false
                mutableOnlineLoadingMore.value = false
                mutableSearchError.value = null
                mutableLoadMoreError.value = null
                nextOnlineOffset = SEARCH_PAGE_SIZE
                val retain = retainSearchContent(mutableOnlineResultKey.value, requestedKey, enabled)
                if (!enabled || text.isBlank() || source == MusicSource.LOCAL || scope.unavailableMessage != null) {
                    mutableOnlineResultKey.value = null
                    mutableOnlineResults.value = emptyList()
                    mutableArtistResults.value = emptyList()
                    mutableAlbumResults.value = emptyList()
                    mutableOnlineLoading.value = false
                    return@collectLatest
                }
                if (!retain) {
                    mutableOnlineResults.value = emptyList()
                    mutableArtistResults.value = emptyList()
                    mutableAlbumResults.value = emptyList()
                }
                mutableOnlineResultKey.value = requestedKey
                mutableOnlineLoading.value = true
                val generation = searchGeneration
                val selectionChanged = scope.browsingSelection != lastRequestedSelection
                lastRequestedSelection = scope.browsingSelection
                try {
                    // A source switch reuses the entered keyword immediately.
                    if (!selectionChanged) searchDelay.await(requestedKey)
                    if (!isCurrentSearch(generation, requestedKey)) return@collectLatest
                    if (kind == SearchResultKind.ARTISTS && source.supportsArtistCatalog) {
                        val page = catalogRepository.searchArtists(source, text, 0, SEARCH_PAGE_SIZE)
                        if (isCurrentSearch(generation, requestedKey)) {
                            mutableArtistResults.value = page.items.distinctBy(CatalogArtist::stableKey)
                            nextOnlineOffset = page.nextOffset ?: 0
                            mutableOnlineHasMore.value = page.nextOffset?.let { it > 0 } == true
                        }
                    } else if (kind == SearchResultKind.ALBUMS) {
                        val page = catalogRepository.searchAlbums(source, text, 0, SEARCH_PAGE_SIZE)
                        if (isCurrentSearch(generation, requestedKey)) {
                            mutableAlbumResults.value = page.items.distinctBy(CatalogAlbum::stableKey)
                            nextOnlineOffset = page.nextOffset ?: 0
                            mutableOnlineHasMore.value = page.nextOffset?.let { it > 0 } == true
                        }
                    } else {
                        val requestedScopes = capturePluginSearchScopes(source, scope.plugin)
                        val songs = retainCurrentPluginSearchSongs(searchSongs(text, 0, scope), requestedScopes)
                        if (isCurrentSearch(generation, requestedKey)) {
                            rememberPluginSearchScopes(songs, requestedScopes, replace = true, selectionScope = scope.pluginScope)
                            mutableOnlineResults.value = songs.distinctBy(Song::stableKey)
                            mutableOnlineHasMore.value = songs.size >= SEARCH_PAGE_SIZE
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (isCurrentSearch(generation, requestedKey)) {
                        if (!retain) {
                            mutableOnlineResults.value = emptyList()
                            mutableArtistResults.value = emptyList()
                            mutableAlbumResults.value = emptyList()
                        }
                        mutableSearchError.value = (error as? CatalogLoadException)?.message
                            ?: "搜索暂时不可用，请检查网络后重试"
                    }
                } finally {
                    if (isCurrentSearch(generation, requestedKey)) mutableOnlineLoading.value = false
                }
            }
        }
    }

    private fun isCurrentSearch(generation: Long, key: CatalogSearchKey): Boolean {
        val scope = sourceScope.value
        return generation == searchGeneration && onlineEnabled.value &&
            browsingSelection.value == scope.browsingSelection && scope.unavailableMessage == null &&
            scope.key(query.value, mutableResultKind.value) == key
    }

    private fun currentSearchKey(): CatalogSearchKey = sourceScope.value.key(query.value, mutableResultKind.value)

    private fun isCurrentResult(song: Song): Boolean {
        val scope = sourceScope.value
        if (browsingSelection.value != scope.browsingSelection ||
            scope.unavailableMessage != null || !scope.includes(song)
        ) return false
        return if (song.source == MusicSource.LOCAL) {
            localResults.value.any { it.stableKey == song.stableKey }
        } else onlineEnabled.value && mutableOnlineResultKey.value == currentSearchKey() &&
            mutableOnlineResults.value.any { it.stableKey == song.stableKey }
    }

    private fun capturePluginSearchScopes(source: MusicSource, selectedPlugin: PluginAppSource?): Map<String, String> =
        when {
            source != MusicSource.PLUGIN -> emptyMap()
            selectedPlugin != null -> mapOf(selectedPlugin.id to selectedPlugin.scope)
            else -> pluginStore.plugins.value.filter { it.enabled }.associate { plugin ->
                plugin.manifest.id to musicPlugins.accountScope(plugin.manifest.id)
            }
        }

    private fun retainCurrentPluginSearchSongs(songs: List<Song>, requestedScopes: Map<String, String>): List<Song> =
        songs.filter { song ->
            song.source != MusicSource.PLUGIN || song.pluginId?.let { id ->
                requestedScopes[id]?.let { scope -> musicPlugins.accountScope(id) == scope }
            } == true
        }

    private fun rememberPluginSearchScopes(songs: List<Song>, requestedScopes: Map<String, String>, replace: Boolean,
        selectionScope: String? = null) {
        if (replace) {
            pluginResultScopes.clear()
            pluginResultsSelection = selectionScope
        }
        songs.mapNotNull(Song::pluginId).distinct().forEach { pluginId ->
            requestedScopes[pluginId]?.let { pluginResultScopes[pluginId] = it }
        }
    }

    private fun capturePluginSearchAction(song: Song): PluginSearchAction? {
        val pluginId = song.pluginId ?: return null
        val scope = pluginResultScopes[pluginId]
        val owner = platformAccountRepository.pluginSongAccountOwner(song)
        val action = if (scope != null && owner != null) PluginSearchAction(song, pluginId, scope, owner, searchGeneration) else null
        if (action == null || !pluginSearchActionCurrent(action)) {
            mutableNotice.value = "音源或账号已变化，请重新搜索后操作"
            return null
        }
        return action
    }

    private fun pluginSearchActionCurrent(action: PluginSearchAction): Boolean {
        val scope = sourceScope.value
        val selectedPlugin = scope.plugin
        return action.generation == searchGeneration && isCurrentResult(action.song) &&
            scope.pluginScope == pluginResultsSelection &&
            mutableOnlineResults.value.any { it.stableKey == action.song.stableKey } &&
            musicPlugins.accountScope(action.pluginId) == action.scope &&
            platformAccountRepository.pluginSongAccountOwner(action.song) == action.owner &&
            (selectedPlugin == null || (selectedPlugin.id == action.pluginId && selectedPlugin.scope == action.scope))
    }

    private suspend fun searchSongs(text: String, offset: Int, scope: SearchSourceScope): List<Song> {
        val plugin = scope.plugin
        if (plugin == null) {
            check(scope.pluginId == null) { "所选音源尚不可用" }
            return remoteMusicRepository.searchSongs(text, SEARCH_PAGE_SIZE, offset, setOf(scope.source))
                .filter(scope::includes)
        }
        check(pluginAppRepository.source(plugin.id).scope == plugin.scope) { "音源账号已变化，请重新搜索" }
        val response = musicPlugins.call(plugin.id, "search", buildJsonObject {
            put("query", text)
            put("kind", "tracks")
            put("offset", offset)
        }, expectedAccountScope = plugin.scope)
        check(pluginAppRepository.source(plugin.id).scope == plugin.scope) { "音源账号已变化，请重新搜索" }
        return musicPlugins.songs(plugin.id, response).filter(scope::includes).take(SEARCH_PAGE_SIZE)
    }

    internal fun beginSearch(): String {
        val source = browsingSelection.value
        // The dock is available after closing search. Resume the text when it reopened on another source.
        val keyword = if (source != null && source != searchOpenedForSource) query.value else ""
        searchOpenedForSource = source
        setQuery(keyword)
        return keyword
    }

    fun setQuery(text: String) {
        if (query.value != text) searchDelay.clearSubmit()
        query.value = text
    }

    fun submitQuery(text: String) {
        val sameQuery = query.value.trim() == text.trim()
        setQuery(text)
        val key = currentSearchKey()
        if (key.query.isNotBlank()) {
            if (sameQuery && !mutableOnlineLoading.value && onlineEnabled.value && key.source != MusicSource.LOCAL) {
                retrySearch()
            } else {
                searchDelay.submit(key)
            }
        }
    }

    fun setResultKind(kind: SearchResultKind) {
        mutableResultKind.value = resolveSearchResultKind(sourceScope.value.source, kind)
    }

    fun retrySearch() {
        if (query.value.isNotBlank()) {
            searchDelay.restart(currentSearchKey())
            retryGeneration.value++
        }
    }

    fun loadMore() {
        val scope = sourceScope.value
        val requestedKey = currentSearchKey()
        val (text, source, kind) = requestedKey
        if (source == MusicSource.LOCAL) {
            localVisibleLimit.value += SEARCH_PAGE_SIZE
            return
        }
        val generation = searchGeneration
        if (text.isBlank() || !isCurrentSearch(generation, requestedKey) ||
            mutableOnlineResultKey.value != requestedKey || !mutableOnlineHasMore.value ||
            mutableOnlineLoadingMore.value || mutableOnlineLoading.value
        ) return
        val requestedOffset = nextOnlineOffset
        mutableOnlineLoadingMore.value = true
        mutableLoadMoreError.value = null
        loadMoreJob = viewModelScope.launch {
            try {
                if (kind == SearchResultKind.ARTISTS && source.supportsArtistCatalog) {
                    val page = catalogRepository.searchArtists(source, text, requestedOffset, SEARCH_PAGE_SIZE)
                    if (isCurrentSearch(generation, requestedKey)) {
                        val appended = appendArtistSearchPage(mutableArtistResults.value, page, requestedOffset)
                        mutableArtistResults.value = appended.items
                        nextOnlineOffset = appended.nextOffset ?: 0
                        mutableOnlineHasMore.value = appended.hasMore
                    }
                } else if (kind == SearchResultKind.ALBUMS) {
                    val page = catalogRepository.searchAlbums(source, text, requestedOffset, SEARCH_PAGE_SIZE)
                    if (isCurrentSearch(generation, requestedKey)) {
                        val appended = appendAlbumSearchPage(mutableAlbumResults.value, page, requestedOffset)
                        mutableAlbumResults.value = appended.items
                        nextOnlineOffset = appended.nextOffset ?: 0
                        mutableOnlineHasMore.value = appended.hasMore
                    }
                } else {
                    val requestedScopes = capturePluginSearchScopes(source, scope.plugin)
                    val next = retainCurrentPluginSearchSongs(searchSongs(text, requestedOffset, scope), requestedScopes)
                    if (isCurrentSearch(generation, requestedKey)) {
                        rememberPluginSearchScopes(next, requestedScopes, replace = false)
                        mutableOnlineResults.value = (mutableOnlineResults.value + next).distinctBy(Song::stableKey)
                        nextOnlineOffset = requestedOffset + SEARCH_PAGE_SIZE
                        mutableOnlineHasMore.value = next.size >= SEARCH_PAGE_SIZE
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrentSearch(generation, requestedKey)) mutableLoadMoreError.value = (error as? CatalogLoadException)?.message
                    ?: "更多搜索结果加载失败，请稍后重试"
            } finally {
                if (isCurrentSearch(generation, requestedKey)) mutableOnlineLoadingMore.value = false
            }
        }
    }

    fun setSelectedSource(source: MusicSource) {
        if (browsingSelection.value != null || source !in availableSources.value) return
        mutableResultKind.value = resolveSearchResultKind(source, mutableResultKind.value)
        viewModelScope.launch { searchHistoryRepository.setSelectedSource(source) }
    }

    fun rememberQuery(text: String) {
        viewModelScope.launch { searchHistoryRepository.rememberQuery(text) }
    }

    fun clearHistory() {
        viewModelScope.launch { searchHistoryRepository.clearHistory() }
    }

    fun playLocal(list: List<Song>, index: Int): Boolean {
        if (list.getOrNull(index)?.let(::isCurrentResult) != true) return false
        playerController.playQueue(list, index, source = "本地搜索")
        return true
    }

    fun playOnline(list: List<Song>, index: Int, onStarted: () -> Unit) {
        val song = list.getOrNull(index) ?: return
        if (mutablePlayingOnlineId.value != null || !isCurrentResult(song)) return
        val requestedScope = sourceScope.value
        val pluginAction = if (song.source == MusicSource.PLUGIN) capturePluginSearchAction(song) ?: return else null
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        viewModelScope.launch {
            mutablePlayingOnlineId.value = song.stableKey
            Log.i("SongguoMusicPlayback", "resolve start source=${song.source} id=${song.remoteId ?: song.id}")
            try {
                if (pluginAction != null && !pluginSearchActionCurrent(pluginAction)) return@launch
                val resolution = remoteMusicRepository.resolvePlayback(song)
                if (requestedScope != sourceScope.value || !isCurrentResult(song)) return@launch
                if (pluginAction != null && (!pluginSearchActionCurrent(pluginAction) ||
                        !playerController.isHistoryPlaybackGuardCurrent(playerGuard))) return@launch
                Log.i(
                    "SongguoMusicPlayback",
                    "resolve finish source=${song.source} playable=${resolution.song != null} external=${resolution.externalStarted} message=${resolution.message}",
                )
                if (resolution.externalStarted) {
                    resolution.message?.let { mutableNotice.value = it }
                    return@launch
                }
                val playable = resolution.song
                if (playable == null) {
                    mutableNotice.value = resolution.message ?: "这首歌暂时无法播放"
                    return@launch
                }
                if (pluginAction != null && playable.stableKey != song.stableKey) return@launch
                playerController.playOnlineQueue(
                    songs = list,
                    startIndex = index,
                    playableCurrent = playable,
                    source = "${song.sourceDisplayName}搜索",
                )
                resolution.message?.let { mutableNotice.value = it }
                onStarted()
            } finally {
                mutablePlayingOnlineId.value = null
            }
        }
    }

    fun playNext(song: Song) {
        if (mutablePlayingOnlineId.value != null || song.platformData["unplayable_reason"] != null ||
            !isCurrentResult(song)
        ) return
        val requestedScope = sourceScope.value
        if (song.source == MusicSource.LOCAL) {
            playerController.playNext(song)
            mutableNotice.value = "《${song.title}》已设为下一首"
            return
        }
        val pluginAction = if (song.source == MusicSource.PLUGIN) capturePluginSearchAction(song) ?: return else null
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        viewModelScope.launch {
            mutablePlayingOnlineId.value = song.stableKey
            try {
                if (pluginAction != null && !pluginSearchActionCurrent(pluginAction)) return@launch
                val resolution = remoteMusicRepository.resolvePlayback(song)
                if (requestedScope != sourceScope.value || !isCurrentResult(song)) return@launch
                if (pluginAction != null && (!pluginSearchActionCurrent(pluginAction) ||
                        !playerController.isHistoryPlaybackGuardCurrent(playerGuard))) return@launch
                resolution.song?.let {
                    if (pluginAction != null && it.stableKey != song.stableKey) return@launch
                    playerController.playNext(it)
                    mutableNotice.value = "《${song.title}》已设为下一首"
                } ?: run { mutableNotice.value = resolution.message ?: "当前歌曲暂时无法播放" }
            } finally {
                mutablePlayingOnlineId.value = null
            }
        }
    }

    fun toggleFavorite(song: Song) {
        if (mutablePlayingOnlineId.value != null || !isCurrentResult(song)) return
        val pluginAction = if (song.source == MusicSource.PLUGIN) capturePluginSearchAction(song) ?: return else null
        viewModelScope.launch {
            mutablePlayingOnlineId.value = song.stableKey
            try {
                if (pluginAction != null && !pluginSearchActionCurrent(pluginAction)) return@launch
                val message = when (song.source) {
                    MusicSource.LOCAL -> {
                        val wasLiked = song.id in localFavoriteIds.value
                        playlistRepository.toggleFavorite(song.id)
                        if (wasLiked) "已取消红心" else "已添加红心"
                    }
                    MusicSource.NETEASE -> {
                        val liked = song.id in neteaseLikedSongIds.value
                        check(accountRepository.setSongLikedConfirmed(song.id, !liked, song))
                        if (liked) "已取消红心" else "已添加红心"
                    }
                    MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.PLUGIN -> {
                        val key = song.stableKey
                        val wasLiked = key in platformLikedKeys.value
                        val nowLiked = platformAccountRepository.toggleLiked(song, wasLiked, expectedOwner = pluginAction?.owner)
                        if (nowLiked) "已添加红心" else "已取消红心"
                    }
                    else -> null
                }
                if (message != null) {
                    mutableNotice.value = "《${song.title}》$message"
                    AppNoticeCenter.post(message)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableNotice.value = error.message ?: "红心操作失败"
                AppNoticeCenter.post("红心操作未完成", failure = true)
            } finally {
                mutablePlayingOnlineId.value = null
            }
        }
    }

    internal fun openPluginPlaylistPicker(song: Song) {
        if (pluginPlaylistAdding.value || song.source != MusicSource.PLUGIN) return
        val action = capturePluginSearchAction(song) ?: return
        pluginPlaylistTarget.value = action
        pluginWritablePlaylists.value = emptyList()
        refreshPluginPlaylistPicker()
    }

    internal fun dismissPluginPlaylistPicker() {
        pluginPlaylistLoadRevision++
        pluginPlaylistLoadJob?.cancel()
        pluginPlaylistTarget.value = null
        pluginWritablePlaylists.value = emptyList()
        pluginPlaylistsLoading.value = false
    }

    internal fun refreshPluginPlaylistPicker() {
        val action = pluginPlaylistTarget.value ?: return
        if (!pluginSearchActionCurrent(action)) {
            dismissPluginPlaylistPicker()
            return
        }
        val request = ++pluginPlaylistLoadRevision
        pluginPlaylistLoadJob?.cancel()
        pluginPlaylistsLoading.value = true
        pluginPlaylistLoadJob = viewModelScope.launch {
            try {
                val playlists = platformAccountRepository.loadPlaylists(MusicSource.PLUGIN, forceRefresh = true, pluginId = action.pluginId)
                if (request == pluginPlaylistLoadRevision && pluginPlaylistTarget.value == action && pluginSearchActionCurrent(action)) {
                    pluginWritablePlaylists.value = playlists.filter {
                        it.writable && it.platformData["pluginId"] == action.pluginId && it.platformData["pluginScope"] == action.scope
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (request == pluginPlaylistLoadRevision && pluginPlaylistTarget.value == action && pluginSearchActionCurrent(action)) {
                    mutableNotice.value = error.message ?: "歌单加载失败，请刷新后重试"
                }
            } finally {
                if (request == pluginPlaylistLoadRevision && pluginPlaylistTarget.value == action) pluginPlaylistsLoading.value = false
            }
        }
    }

    internal fun addPluginSearchSongToPlaylist(playlist: PlatformPlaylist) {
        val action = pluginPlaylistTarget.value ?: return
        if (pluginPlaylistAdding.value || !pluginSearchActionCurrent(action)) return
        if (!playlist.writable || playlist.source != MusicSource.PLUGIN ||
            playlist.platformData["pluginId"] != action.pluginId || playlist.platformData["pluginScope"] != action.scope) return
        pluginPlaylistAdding.value = true
        viewModelScope.launch {
            try {
                if (!pluginSearchActionCurrent(action)) return@launch
                platformAccountRepository.addToPlaylist(playlist, action.song, expectedOwner = action.owner)
                mutableNotice.value = "已收藏到《${playlist.name}》"
                AppNoticeCenter.post("已加入《${playlist.name}》")
                if (pluginPlaylistTarget.value == action) dismissPluginPlaylistPicker()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableNotice.value = error.message ?: "收藏到歌单失败"
                AppNoticeCenter.post("未能加入《${playlist.name}》", failure = true)
            } finally {
                pluginPlaylistAdding.value = false
            }
        }
    }

    fun clearNotice() {
        mutableNotice.value = null
    }
}

enum class SearchResultKind { SONGS, ARTISTS, ALBUMS }

internal fun searchResultKinds(source: MusicSource): List<SearchResultKind> = buildList {
    add(SearchResultKind.SONGS)
    if (source.supportsArtistCatalog) add(SearchResultKind.ARTISTS)
    if (source.supportsAlbumCatalog) add(SearchResultKind.ALBUMS)
}

internal fun resolveSearchResultKind(source: MusicSource, requested: SearchResultKind): SearchResultKind =
    requested.takeIf { it in searchResultKinds(source) } ?: SearchResultKind.SONGS

/** A provider may advance its cursor while repeating the previous page; stop without new rows. */
internal fun appendArtistSearchPage(
    existing: List<CatalogArtist>,
    page: CatalogPage<CatalogArtist>,
    requestedOffset: Int,
): CatalogPage<CatalogArtist> {
    val previous = existing.distinctBy(CatalogArtist::stableKey)
    val merged = (previous + page.items).distinctBy(CatalogArtist::stableKey)
    return page.copy(
        items = merged,
        nextOffset = page.nextOffset?.takeIf { it > requestedOffset && merged.size > previous.size },
    )
}

/** Stop paging if the provider repeats a page or does not advance its source cursor. */
internal fun appendAlbumSearchPage(
    existing: List<CatalogAlbum>,
    page: CatalogPage<CatalogAlbum>,
    requestedOffset: Int,
): CatalogPage<CatalogAlbum> {
    val previous = existing.distinctBy(CatalogAlbum::stableKey)
    val merged = (previous + page.items).distinctBy(CatalogAlbum::stableKey)
    return page.copy(items = merged,
        nextOffset = page.nextOffset?.takeIf { it > requestedOffset && merged.size > previous.size })
}

private data class SearchPluginOptions(
    val installed: List<InstalledMusicPlugin> = emptyList(),
    val searchable: Set<String> = emptySet(),
)

private data class SearchAvailability(
    val sources: List<MusicSource> = searchSourceOptions.filter { it != MusicSource.PLUGIN },
    val plugins: SearchPluginOptions = SearchPluginOptions(),
)

private data class CatalogSearchRequest(
    val key: CatalogSearchKey,
    val enabled: Boolean,
    val scope: SearchSourceScope,
    val retry: Long,
)

internal data class PluginSearchAction(
    val song: Song,
    val pluginId: String,
    val scope: String,
    val owner: String,
    val generation: Long,
)

private fun SearchSourceScope.key(query: String, kind: SearchResultKind): CatalogSearchKey =
    CatalogSearchKey(query.trim(), source, resolveSearchResultKind(source, kind), pluginScope)

private const val SEARCH_PAGE_SIZE = 20

@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val localResults by viewModel.localResults.collectAsStateWithLifecycle()
    val onlineResults by viewModel.onlineResults.collectAsStateWithLifecycle()
    val artistResults by viewModel.artistResults.collectAsStateWithLifecycle()
    val albumResults by viewModel.albumResults.collectAsStateWithLifecycle()
    val resultKind by viewModel.resultKind.collectAsStateWithLifecycle()
    val searchError by viewModel.searchError.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    val onlineLoading by viewModel.onlineLoading.collectAsStateWithLifecycle()
    val loadingMore by viewModel.loadingMore.collectAsStateWithLifecycle()
    val hasMoreResults by viewModel.hasMoreResults.collectAsStateWithLifecycle()
    val onlineEnabled by viewModel.onlineEnabled.collectAsStateWithLifecycle()
    val playingOnlineId by viewModel.playingOnlineId.collectAsStateWithLifecycle()
    val localFavoriteIds by viewModel.localFavoriteIds.collectAsStateWithLifecycle()
    val neteaseLikedSongIds by viewModel.neteaseLikedSongIds.collectAsStateWithLifecycle()
    val platformLikedKeys by viewModel.platformLikedKeys.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val sourceScope by viewModel.sourceScope.collectAsStateWithLifecycle()
    val onlineResultKey by viewModel.onlineResultKey.collectAsStateWithLifecycle()
    val availableSources by viewModel.availableSources.collectAsStateWithLifecycle()
    var queryText by remember { mutableStateOf("") }
    var sourceMenuExpanded by remember(sourceScope.browsingSelection) { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val catalogNavigation = com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation()

    LaunchedEffect(Unit) {
        queryText = viewModel.beginSearch()
        delay(120)
        focusRequester.requestFocus()
        keyboard?.show()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = if (LocalPlaybackPageBackgroundEnabled.current) Color.Transparent
            else MaterialTheme.colorScheme.background,
    ) { contentPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .statusBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                OutlinedTextField(
                    value = queryText,
                    onValueChange = {
                        queryText = it
                        viewModel.setQuery(it)
                    },
                    singleLine = true,
                    placeholder = { Text(searchPlaceholder(sourceScope.source, sourceScope.pluginName)) },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        SearchSourceSelector(
                            selectedSource = sourceScope.source,
                            onSelect = viewModel::setSelectedSource,
                            expanded = sourceMenuExpanded,
                            onExpandedChange = { sourceMenuExpanded = it },
                            availableSources = availableSources,
                            pluginSourceName = sourceScope.pluginName,
                            pluginSourceId = sourceScope.pluginId,
                            browsingSourceLocked = sourceScope.browsingSelection != null,
                        )
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        viewModel.rememberQuery(queryText)
                        viewModel.submitQuery(queryText)
                    }),
                    modifier = Modifier.weight(1f).padding(end = 12.dp).focusRequester(focusRequester),
                )
            }

            SearchResultsContent(
                queryText = queryText,
                resultKind = resultKind,
                artistResults = artistResults,
                albumResults = albumResults,
                searchError = searchError,
                loadMoreError = loadMoreError,
                localResults = localResults,
                onlineResults = onlineResults,
                onlineLoading = onlineLoading,
                loadingMore = loadingMore,
                hasMoreResults = hasMoreResults,
                onlineEnabled = onlineEnabled,
                playingOnlineId = playingOnlineId,
                canStartOnlinePlayback = { viewModel.playingOnlineId.value == null },
                localFavoriteIds = localFavoriteIds,
                neteaseLikedSongIds = neteaseLikedSongIds,
                platformLikedKeys = platformLikedKeys,
                sourceScope = sourceScope,
                onlineResultKey = onlineResultKey,
                history = history,
                modifier = Modifier.fillMaxSize(),
                onClearHistory = viewModel::clearHistory,
                onUseHistory = { query ->
                    queryText = query
                    viewModel.submitQuery(query)
                    viewModel.rememberQuery(query)
                },
                onPlayLocal = { index ->
                    viewModel.rememberQuery(queryText)
                    if (viewModel.playLocal(localResults, index)) onOpenPlayer()
                },
                onPlayOnline = { list, index ->
                    viewModel.rememberQuery(queryText)
                    viewModel.playOnline(list, index, onOpenPlayer)
                },
                onToggleFavorite = viewModel::toggleFavorite,
                onPlayNext = viewModel::playNext,
                onAddToPlaylist = { song ->
                    keyboard?.hide()
                    viewModel.openPluginPlaylistPicker(song)
                },
                playlistPicker = { PluginSearchPlaylistPicker(viewModel) },
                onLoadMore = viewModel::loadMore,
                onRetry = viewModel::retrySearch,
                onSelectKind = viewModel::setResultKind,
                onOpenArtist = { artist ->
                    viewModel.rememberQuery(queryText)
                    keyboard?.hide()
                    catalogNavigation.openArtist(artist)
                },
                onOpenAlbum = { album ->
                    viewModel.rememberQuery(queryText)
                    keyboard?.hide()
                    catalogNavigation.openAlbum(album)
                },
            )
        }
    }
}

internal val SearchResultRowHeight = 70.dp
internal val SearchResultsMaxHeight = 480.dp + SearchResultRowHeight

/** Synchronous ownership handoff; a retiring instance cannot unbind its replacement. */
internal class SearchOverlayReopenController {
    private var owner: Any? = null
    private var action: (() -> Boolean)? = null

    fun bind(owner: Any, action: () -> Boolean) {
        this.owner = owner
        this.action = action
    }

    fun unbind(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
            action = null
        }
    }

    fun reopen(): Boolean = action?.invoke() == true
    fun isReturning(): Boolean = (owner as? com.songguomusic.app.ui.components.GlassPanelMotion)
        ?.let { it.closing && it.canReopen } == true
}

private val SearchCardCornerRadius = 27.dp

/** 首页搜索：搜索框保持原位，结果玻璃层只在其下方展开。 */
@Composable
internal fun SearchGlassOverlay(
    glassColor: Color,
    onDismiss: () -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
    searchFieldSideInset: Dp = 0.dp,
    searchFieldHeight: Dp = 46.dp,
    compactSourceSelector: Boolean = false,
    searchFieldShape: Shape? = null,
    searchFieldExpanded: Boolean = true,
    returningToBrowse: Boolean = false,
    onReturnToBrowsing: (() -> Unit)? = null,
    reopenRequest: Int = 0,
    reopenController: SearchOverlayReopenController? = null,
    searchFieldStartInset: Dp = searchFieldSideInset,
    searchFieldEndInset: Dp = searchFieldSideInset,
    sourceKey: String? = null,
) {
    val localResults by viewModel.localResults.collectAsStateWithLifecycle()
    val onlineResults by viewModel.onlineResults.collectAsStateWithLifecycle()
    val artistResults by viewModel.artistResults.collectAsStateWithLifecycle()
    val albumResults by viewModel.albumResults.collectAsStateWithLifecycle()
    val resultKind by viewModel.resultKind.collectAsStateWithLifecycle()
    val searchError by viewModel.searchError.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    val onlineLoading by viewModel.onlineLoading.collectAsStateWithLifecycle()
    val loadingMore by viewModel.loadingMore.collectAsStateWithLifecycle()
    val hasMoreResults by viewModel.hasMoreResults.collectAsStateWithLifecycle()
    val onlineEnabled by viewModel.onlineEnabled.collectAsStateWithLifecycle()
    val playingOnlineId by viewModel.playingOnlineId.collectAsStateWithLifecycle()
    val localFavoriteIds by viewModel.localFavoriteIds.collectAsStateWithLifecycle()
    val neteaseLikedSongIds by viewModel.neteaseLikedSongIds.collectAsStateWithLifecycle()
    val platformLikedKeys by viewModel.platformLikedKeys.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val sourceScope by viewModel.sourceScope.collectAsStateWithLifecycle()
    val onlineResultKey by viewModel.onlineResultKey.collectAsStateWithLifecycle()
    val availableSources by viewModel.availableSources.collectAsStateWithLifecycle()
    var queryText by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val catalogNavigation = com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation()
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val motion = LocalSongMotion.current
    val panelMotion = rememberGlassPanelMotion(sourceKey = sourceKey,
        openingSpec = if (sourceKey != null) ::searchCardOpeningSpring else null)
    val shellDensity = LocalDensity.current
    val searchExpansion = if (sourceKey != null) remember(panelMotion, shellDensity.density) {
        ButtonGlassExpansion(
            progress = { panelMotion.visualProgress }, anchor = { panelMotion.anchor },
            markDrawn = { panelMotion.drawStart.markDrawn() },
            radius = with(shellDensity) { SearchCardCornerRadius.toPx() }, density = shellDensity.density,
            profile = ButtonGlassExpansionProfile.PLAYBACK_BAR, expandedElevationDp = 12f,
            velocity = { panelMotion.visualVelocity }, returnHandoff = panelMotion.sourceReturnHandoff,
            preserveSourceCorners = true, blendCompleteSource = true,
            elasticSearchOutline = true, alignCarrierToOutline = true,
        )
    } else null
    SideEffect { if (searchExpansion != null) panelMotion.referenceCardMotion = true }
    var inputBodyPlaced by remember { mutableStateOf(false) }
    val closing = panelMotion.closing
    val ordinaryRetiring = searchExpansion != null && panelMotion.closing && panelMotion.canReopen
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnReturnToBrowsing by rememberUpdatedState(onReturnToBrowsing)
    val currentReturningToBrowse by rememberUpdatedState(returningToBrowse)
    DisposableEffect(panelMotion, reopenController) {
        reopenController?.bind(panelMotion) {
            panelMotion.reopen().also { accepted ->
                if (accepted) searchExpansion?.reclaimSource()
            }
        }
        onDispose { reopenController?.unbind(panelMotion) }
    }
    var sourceMenuExpanded by remember(sourceScope.browsingSelection) { mutableStateOf(false) }
    val fieldInk = if (compactSourceSelector) playbackGlassForegroundColor(ClearGlassInk) else ClearGlassInk
    val fieldSecondaryInk = if (compactSourceSelector) playbackGlassForegroundColor(ClearGlassSecondaryInk) else ClearGlassSecondaryInk
    val sourceSelectorInputAllowed by remember(panelMotion, compactSourceSelector) {
        derivedStateOf {
            !panelMotion.closing && (!compactSourceSelector || panelMotion.visualProgress >= .12f)
        }
    }
    LaunchedEffect(sourceSelectorInputAllowed) {
        if (!sourceSelectorInputAllowed) sourceMenuExpanded = false
    }

    DisposableEffect(Unit) {
        onDispose {
            // A cancellation already cleared search focus when it returned input. Do not
            // clear a new browsing owner's focus when the retiring card finally leaves.
            if (!currentReturningToBrowse) {
                keyboard?.hide()
                focusManager.clearFocus(force = true)
            }
        }
    }

    fun close(afterClose: (() -> Unit)? = null) {
        if (panelMotion.closing) return
        sourceMenuExpanded = false
        // Only a cancellation may reverse. A result already chosen must retain its handoff.
        panelMotion.dismiss(allowReopen = afterClose == null) { currentOnDismiss(); afterClose?.invoke() }
        if (afterClose == null) currentOnReturnToBrowsing?.invoke()
        keyboard?.hide()
        focusManager.clearFocus(force = true)
    }

    // Focus is requested once the field is attached. The system owns IME timing; panel progress
    // neither guesses its duration nor waits for a fixed delay before granting input.
    LaunchedEffect(Unit) {
        queryText = viewModel.beginSearch()
        focusRequester.requestFocus()
        keyboard?.show()
    }
    LaunchedEffect(reopenRequest, inputBodyPlaced) {
        // Parent restores this same field before this effect runs. Keep its query and
        // the panel's current progress/velocity; reopen cancels the old completion.
        if (reopenRequest > 0 && !currentReturningToBrowse && !panelMotion.closing &&
            (searchExpansion == null || inputBodyPlaced)) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }

    fun handleBack() {
        if (closing) return
        when (
            searchBackAction(
                searchVisible = true,
                sourcePickerVisible = sourceMenuExpanded,
                imeVisible = imeVisible,
            )
        ) {
            SearchBackAction.HIDE_IME -> {
                keyboard?.hide()
                focusManager.clearFocus(force = true)
            }
            SearchBackAction.CLOSE_SEARCH -> close()
            SearchBackAction.COLLAPSE_SOURCE_PICKER -> sourceMenuExpanded = false
            SearchBackAction.PROPAGATE,
            -> Unit
        }
    }

    // Keep this anchored surface in the Activity's composition/window. A focusable Popup
    // owns a second back dispatcher on some OEMs: edge-back can bypass its key handler and
    // expose the anchor between two window frames. One window has one IME/back owner.
    BackHandler(enabled = !returningToBrowse && !ordinaryRetiring, onBack = ::handleBack)
    Box(Modifier.then(if (searchExpansion == null)
        Modifier.paintOnlyRetiringScene { panelMotion.closing && panelMotion.canReopen } else Modifier)
        .fillMaxSize().testTag("search_overlay")) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // A full-window clickable treats an unconsumed sideways drag as a click.
                // Only genuine stationary, non-edge taps dismiss the scrim. System back
                // owns edge gestures; child fields/results retain their own pointer handling.
                .then(if (ordinaryRetiring || returningToBrowse) Modifier else Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        var maxDistance = 0f
                        var consumedByChild = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            maxDistance = maxOf(maxDistance, (change.position - down.position).getDistance())
                            consumedByChild = consumedByChild || change.isConsumed || event.changes.size > 1
                            if (!change.pressed) {
                                if (!consumedByChild && isSearchDismissTap(
                                        startX = down.position.x,
                                        width = size.width.toFloat(),
                                        edgeInset = 24.dp.toPx(),
                                        maxDistance = maxDistance,
                                        touchSlop = viewConfiguration.touchSlop,
                                    )
                                ) close()
                                break
                            }
                        }
                    }
                }),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .statusBarsPadding()
                    // 与主页锚点完全同坐标，打开和收起不重新定位搜索框。
                    .padding(horizontal = PageCardMetrics.HorizontalPadding)
                    .padding(top = 8.dp),
            ) {
                val searchShape = searchFieldShape ?: RoundedCornerShape(23.dp)
                Box(Modifier.fillMaxWidth()
                    .onGloballyPositioned { coordinates ->
                        searchExpansion?.updateDestination(Rect(coordinates.localToScreen(Offset.Zero),
                            Size(coordinates.size.width.toFloat(), coordinates.size.height.toFloat())))
                    }.then(searchExpansion?.motionModifier(trackSource = false) ?: Modifier)) {
                if (searchExpansion != null) ReferenceButtonCardBackground(searchExpansion.carrierShape(),
                    Modifier.matchParentSize().then(searchExpansion.carrierModifier()), searchExpansion)
                // The field keeps native text at its measured origin as the glass moves.
                Column(Modifier.fillMaxWidth().then(
                    searchExpansion?.contentModifier(revealContent = false, preserveContentOrigin = true,
                        refractContent = false) ?: Modifier)) {
                SearchRetiringBody(
                    enabled = searchExpansion != null,
                    retiring = { panelMotion.closing && panelMotion.canReopen },
                    onPlacementChanged = { placed -> if (inputBodyPlaced != placed) inputBodyPlaced = placed },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                if (returningToBrowse && searchExpansion == null) {
                    // Keep the retiring results card in exactly its former layout slot.
                    // The persistent Root lens now owns this field's browsing content/input.
                    Spacer(Modifier.fillMaxWidth().height(searchFieldHeight))
                } else {
                Row(
                    modifier = Modifier
                        .padding(start = searchFieldStartInset, end = searchFieldEndInset)
                        .fillMaxWidth()
                        .height(searchFieldHeight)
                        // Home keeps the actual glass lens mounted. This layer only provides
                        // input; no second tint, rim, or persistent focus wash may cover it.
                        .liquidTouchLight(searchShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = panelMotion.canReopen,
                        ) {
                            if (panelMotion.reopen()) {
                                focusRequester.requestFocus()
                                keyboard?.show()
                            }
                        }
                        .padding(start = 14.dp, end = if (compactSourceSelector) 0.dp else 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null,
                        tint = fieldSecondaryInk,
                        modifier = Modifier.size(PageHeaderMetrics.IconSize),
                    )
                    Spacer(Modifier.width(PageHeaderMetrics.ButtonContentGap))
                    BasicTextField(
                        value = queryText,
                        onValueChange = {
                            queryText = it
                            viewModel.setQuery(it)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("search_input")
                            .pointerInput(panelMotion) {
                                awaitEachGesture {
                                    // Observe explicit contact before BasicTextField consumes it.
                                    // Automatic focus must not reverse an accepted dismissal.
                                    awaitFirstDown(
                                        requireUnconsumed = false,
                                        pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial,
                                    )
                                    if (panelMotion.closing && panelMotion.canReopen && panelMotion.reopen()) {
                                        focusRequester.requestFocus()
                                        keyboard?.show()
                                    }
                                }
                            }
                            .focusRequester(focusRequester)
                            .onFocusChanged { focus ->
                                if (focus.isFocused && !panelMotion.closing) panelMotion.reopen()
                            },
                        enabled = panelMotion.canReopen,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = PageHeaderMetrics.ButtonLabelSize,
                            lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                            color = songTextColor(fieldInk),
                        ),
                        cursorBrush = SolidColor((if (compactSourceSelector) fieldInk else Color.White).copy(alpha = 0.92f)),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            viewModel.rememberQuery(queryText)
                            viewModel.submitQuery(queryText)
                        }),
                        decorationBox = { innerTextField ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (queryText.isBlank()) {
                                    Text(
                                        text = searchPlaceholder(sourceScope.source, sourceScope.pluginName),
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontSize = PageHeaderMetrics.ButtonLabelSize,
                                            lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                                        ),
                                        // 与主页关闭态完全同亮度，切换成输入控件时不闪。
                                        color = fieldSecondaryInk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )
                        SearchSourceSelector(
                            selectedSource = sourceScope.source,
                            onSelect = viewModel::setSelectedSource,
                            expanded = sourceMenuExpanded && sourceSelectorInputAllowed,
                            onExpandedChange = { if (!it || sourceSelectorInputAllowed) sourceMenuExpanded = it },
                            availableSources = availableSources,
                            pluginSourceName = sourceScope.pluginName,
                            pluginSourceId = sourceScope.pluginId,
                            browsingSourceLocked = sourceScope.browsingSelection != null,
                            compact = compactSourceSelector,
                            enabled = sourceSelectorInputAllowed,
                            ownerInline = sourceKey != null,
                            iconModifier = if (compactSourceSelector) Modifier.drawWithContent {
                                val pose = searchSourceIconPose(panelMotion.visualProgress)
                                val offsetY = pose.offsetYDp.dp.toPx()
                                withTransform({
                                    translate(0f, offsetY)
                                    scale(pose.scaleX, pose.scaleY, center)
                                }) { this@drawWithContent.drawContent() }
                            } else Modifier,
                            modifier = if (compactSourceSelector) Modifier.size(48.dp).graphicsLayer {
                                // This slot is present from the first frame. Its sharp icon
                                // follows the same panel clock instead of mounting at p=1.
                                val t = ((panelMotion.visualProgress - .04f) / .56f).coerceIn(0f, 1f)
                                alpha = t * t * (3f - 2f * t)
                            } else Modifier,
                        )
                }
                }
                }

                SearchRetiringBody(
                    enabled = searchExpansion != null,
                    retiring = { panelMotion.closing && panelMotion.canReopen },
                    // Keep fading the recorded results after their input nodes are unplaced.
                    modifier = if (searchExpansion != null) Modifier.fillMaxWidth().graphicsLayer {
                        alpha = searchExpansion.contentRevealAlpha()
                    } else Modifier,
                ) {
                Box((if (searchExpansion != null) Modifier else Modifier.sourceSurfaceMotion({ panelMotion.progress.value },
                    fallbackOrigin = androidx.compose.ui.graphics.TransformOrigin(.5f, 0f),
                    drawStart = panelMotion.drawStart)).pointerInput(closing) {
                    if (closing) awaitPointerEventScope {
                        while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            .changes.forEach { it.consume() }
                    }
                }) {
                    // The input is a pill, while the tall results panel has fixed corners.
                    val resultsShape = RoundedCornerShape(if (searchExpansion != null) SearchCardCornerRadius else 18.dp)
                    val resultsModifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .heightIn(min = 132.dp, max = SearchResultsMaxHeight)
                            .clip(resultsShape)
                            .clickable(interactionSource = null, indication = null, onClick = {})
                    val resultsSurface: @Composable (@Composable () -> Unit) -> Unit = { body ->
                        LiquidGlassOverlay(shape = resultsShape, glassColor = glassColor,
                            revealProgress = { panelMotion.visualProgress }, modifier = resultsModifier,
                            drawGlassSurface = searchExpansion == null) { body() }
                    }
                    resultsSurface {
                        // The shared overlay samples Home and gives only the results and
                        // their nested controls the Mini's optics and matching foreground.
                        SearchResultsContent(
                            queryText = queryText,
                            resultKind = resultKind,
                            artistResults = artistResults,
                            albumResults = albumResults,
                            searchError = searchError,
                            loadMoreError = loadMoreError,
                            localResults = localResults,
                            onlineResults = onlineResults,
                            onlineLoading = onlineLoading,
                            loadingMore = loadingMore,
                            hasMoreResults = hasMoreResults,
                            onlineEnabled = onlineEnabled,
                            playingOnlineId = playingOnlineId,
                            canStartOnlinePlayback = { viewModel.playingOnlineId.value == null },
                            localFavoriteIds = localFavoriteIds,
                            neteaseLikedSongIds = neteaseLikedSongIds,
                            platformLikedKeys = platformLikedKeys,
                            sourceScope = sourceScope,
                            onlineResultKey = onlineResultKey,
                            history = history,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 132.dp, max = SearchResultsMaxHeight),
                            onClearHistory = viewModel::clearHistory,
                            onUseHistory = { query ->
                                queryText = query
                                viewModel.submitQuery(query)
                                viewModel.rememberQuery(query)
                                focusRequester.requestFocus()
                            },
                            onPlayLocal = { index ->
                                viewModel.rememberQuery(queryText)
                                if (viewModel.playLocal(localResults, index)) close(onOpenPlayer)
                            },
                            onPlayOnline = { list, index ->
                                viewModel.rememberQuery(queryText)
                                viewModel.playOnline(list, index) {
                                    close(onOpenPlayer)
                                }
                            },
                            onToggleFavorite = viewModel::toggleFavorite,
                            onPlayNext = viewModel::playNext,
                            onAddToPlaylist = { song ->
                                keyboard?.hide()
                                viewModel.openPluginPlaylistPicker(song)
                            },
                            playlistPicker = {
                                PluginSearchPlaylistPicker(viewModel, inputAllowed = { !panelMotion.closing && !currentReturningToBrowse })
                            },
                            onLoadMore = viewModel::loadMore,
                            onRetry = viewModel::retrySearch,
                            onSelectKind = viewModel::setResultKind,
                            onOpenArtist = { artist ->
                                viewModel.rememberQuery(queryText)
                                close { catalogNavigation.openArtist(artist) }
                            },
                            onOpenAlbum = { album ->
                                viewModel.rememberQuery(queryText)
                                close { catalogNavigation.openAlbum(album) }
                            },
                            inputAllowed = { !panelMotion.closing && !currentReturningToBrowse },
                        )
                    }
                }
            }

                }
                }
                }

        }
    }

}

/** Sharp content is retained independently from the real, still-live glass carrier. */
private class SearchBodyRecording(val layer: GraphicsLayer) {
    var recordedSize by mutableStateOf(IntSize.Zero)
    var measuredSize = IntSize.Zero
}

@Composable
private fun SearchRetiringBody(
    enabled: Boolean,
    retiring: () -> Boolean,
    onPlacementChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }
    val layer = rememberGraphicsLayer()
    val recording = remember(layer) { SearchBodyRecording(layer) }
    val currentRetiring by rememberUpdatedState(retiring)
    val currentPlacementChanged by rememberUpdatedState(onPlacementChanged)
    Layout(modifier = modifier.drawWithContent {
        // A placed producer records first. During ordinary retirement it is
        // measured but never placed, so no old field, row or scroll node can hit.
        drawContent()
        val recorded = recording.recordedSize
        if (!layer.isReleased && recorded.width > 0 && recorded.height > 0) {
            // Keep this reference even when the outer content plane is transparent.
            drawLayer(layer)
        }
    }, content = {
        Box(Modifier.drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            if (recording.recordedSize != layer.size) recording.recordedSize = layer.size
            // The pointer-free parent is the sole painter of this sharp record.
        }) { content() }
    }) { measurables, constraints ->
        val body = measurables.single().measure(constraints)
        val live = !currentRetiring()
        val held = recording.recordedSize.takeIf { it.width > 0 && it.height > 0 }
            ?: recording.measuredSize
        val extent = if (live || held.width <= 0 || held.height <= 0) IntSize(body.width, body.height) else held
        if (live) recording.measuredSize = extent
        layout(constraints.constrainWidth(extent.width), constraints.constrainHeight(extent.height)) {
            val placeInput = !currentRetiring()
            if (placeInput) body.place(0, 0)
            currentPlacementChanged(placeInput)
        }
    }
}

@Composable
private fun SearchResultsContent(
    queryText: String,
    resultKind: SearchResultKind,
    artistResults: List<CatalogArtist>,
    albumResults: List<CatalogAlbum>,
    searchError: String?,
    loadMoreError: String?,
    localResults: List<Song>,
    onlineResults: List<Song>,
    onlineLoading: Boolean,
    loadingMore: Boolean,
    hasMoreResults: Boolean,
    onlineEnabled: Boolean,
    playingOnlineId: String?,
    canStartOnlinePlayback: () -> Boolean,
    localFavoriteIds: Set<Long>,
    neteaseLikedSongIds: Set<Long>,
    platformLikedKeys: Set<String>,
    sourceScope: SearchSourceScope,
    onlineResultKey: CatalogSearchKey?,
    history: List<String>,
    modifier: Modifier,
    onClearHistory: () -> Unit,
    onUseHistory: (String) -> Unit,
    onPlayLocal: (Int) -> Unit,
    onPlayOnline: (List<Song>, Int) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
    playlistPicker: @Composable () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onSelectKind: (SearchResultKind) -> Unit,
    onOpenArtist: (CatalogArtist) -> Unit,
    onOpenAlbum: (CatalogAlbum) -> Unit,
    inputAllowed: () -> Boolean = { true },
) {
    playlistPicker()
    val currentKey = sourceScope.key(queryText, resultKind)
    val selectedSource = currentKey.source
    val currentKind = currentKey.kind
    val canSearchOnline = selectedSource != MusicSource.LOCAL && onlineEnabled &&
        sourceScope.unavailableMessage == null && currentKey.query.isNotBlank()
    val currentOnlineState = canSearchOnline && onlineResultKey == currentKey
    val artists = remember(artistResults, currentOnlineState, selectedSource) {
        if (currentOnlineState) artistResults.filter { it.source == selectedSource } else emptyList()
    }
    val albums = remember(albumResults, currentOnlineState, selectedSource) {
        if (currentOnlineState) albumResults.filter { it.source == selectedSource } else emptyList()
    }
    val sourceResults = remember(onlineResults, currentOnlineState, sourceScope) {
        if (currentOnlineState) onlineResults.filter(sourceScope::includes) else emptyList()
    }
    val requestLoading = canSearchOnline && (!currentOnlineState || onlineLoading)
    val currentSearchError = searchError.takeIf { currentOnlineState }
    val currentLoadMoreError = loadMoreError.takeIf { currentOnlineState }
    var showLoading by remember(currentKey) { mutableStateOf(false) }
    LaunchedEffect(requestLoading, currentKey) {
        showLoading = false
        if (requestLoading) { kotlinx.coroutines.delay(160); showLoading = true }
    }
    val resultsEmpty = when {
        currentKind == SearchResultKind.ARTISTS -> artists.isEmpty()
        currentKind == SearchResultKind.ALBUMS -> albums.isEmpty()
        selectedSource == MusicSource.LOCAL -> localResults.isEmpty()
        else -> sourceResults.isEmpty()
    }
    val arrival = Modifier.contentArrival(currentKey, hasContent = !resultsEmpty, loading = requestLoading)
    Column(modifier) {
        val kinds = searchResultKinds(selectedSource)
        if (kinds.size > 1) {
            SearchResultKindSelector(currentKind, onSelectKind, inputAllowed, kinds)
        }
        val contentModifier = Modifier.fillMaxWidth().weight(1f, fill = false)
        key(currentKey) {
            when {
                sourceScope.unavailableMessage != null -> {
                    Text(
                        text = sourceScope.unavailableMessage,
                        modifier = contentModifier.padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                queryText.isBlank() -> {
                    SearchHistoryPanel(
                        history = history,
                        onClear = onClearHistory,
                        onQueryClick = onUseHistory,
                        modifier = contentModifier,
                    )
                }
                resultsEmpty && !requestLoading -> {
                    Column(
                        modifier = contentModifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = when {
                                selectedSource == MusicSource.LOCAL -> "本地音乐中没有找到相关歌曲"
                                !onlineEnabled -> "在线音源已关闭，请在设置中开启后再搜索"
                                currentSearchError != null -> currentSearchError
                                currentKind == SearchResultKind.ARTISTS -> "没有找到相关歌手，试试其他名字"
                                currentKind == SearchResultKind.ALBUMS -> "没有找到相关专辑，试试专辑或歌手名称"
                                else -> "${sourceScope.pluginName ?: selectedSource.displayName}中没有找到相关歌曲"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (currentSearchError != null && onlineEnabled) {
                            TextButton(onClick = onRetry, modifier = Modifier.padding(top = 8.dp)) { Text("重新搜索") }
                        }
                        if (selectedSource == MusicSource.QISHUI) QishuiSearchLink()
                    }
                }
                else -> LazyColumn(contentModifier.then(arrival), contentPadding = PaddingValues(top = 8.dp)) {
                    if (currentKind == SearchResultKind.SONGS && selectedSource == MusicSource.LOCAL && localResults.isNotEmpty()) {
                        itemsIndexed(localResults, key = { _, song -> song.stableKey }, contentType = { _, _ -> "search_local_song" }) { index, song ->
                            SearchSongRow(
                                song = song,
                                isFavorite = song.id in localFavoriteIds,
                                busy = playingOnlineId == song.stableKey,
                                showDivider = index < localResults.lastIndex,
                                onPlay = { onPlayLocal(index) },
                                onToggleFavorite = { onToggleFavorite(song) },
                                onPlayNext = { onPlayNext(song) },
                            )
                        }
                    }
                    if (selectedSource != MusicSource.LOCAL && onlineEnabled) {
                        if (requestLoading && resultsEmpty) {
                            item {
                                Row(
                                    Modifier.fillMaxWidth().padding(24.dp),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    androidx.compose.animation.AnimatedVisibility(showLoading,
                                        enter = androidx.compose.animation.fadeIn(com.songguomusic.app.ui.motion.LocalSongMotion.current.fade()),
                                        exit = androidx.compose.animation.fadeOut(com.songguomusic.app.ui.motion.LocalSongMotion.current.fade())) {
                                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                                    }
                                }
                            }
                        }
                        if (currentKind == SearchResultKind.ARTISTS) {
                            itemsIndexed(artists, key = { _, artist -> artist.stableKey }, contentType = { _, _ -> "search_artist" }) { index, artist ->
                                SearchArtistRow(
                                    artist = artist,
                                    showDivider = index < artists.lastIndex,
                                    onClick = { onOpenArtist(artist) },
                                )
                            }
                        } else if (currentKind == SearchResultKind.ALBUMS) {
                            itemsIndexed(albums, key = { _, album -> album.stableKey }, contentType = { _, _ -> "search_album" }) { index, album ->
                                SearchAlbumRow(album, showDivider = index < albums.lastIndex,
                                    onClick = { if (inputAllowed()) onOpenAlbum(album) })
                            }
                        } else if (sourceResults.isNotEmpty()) {
                            itemsIndexed(sourceResults, key = { _, song -> song.stableKey }, contentType = { _, _ -> "search_online_song" }) { index, song ->
                                SearchSongRow(
                                    song = song,
                                    isFavorite = when (song.source) {
                                        MusicSource.NETEASE -> song.id in neteaseLikedSongIds
                                        else -> song.stableKey in platformLikedKeys
                                    },
                                    busy = playingOnlineId == song.stableKey,
                                    canStartPlayback = { inputAllowed() && canStartOnlinePlayback() },
                                    showDivider = index < sourceResults.lastIndex,
                                    onPlay = { onPlayOnline(sourceResults, index) },
                                    onToggleFavorite = { onToggleFavorite(song) },
                                    canToggleFavorite = inputAllowed,
                                    onPlayNext = { if (inputAllowed()) onPlayNext(song) },
                                    onAddToPlaylist = if (song.source == MusicSource.PLUGIN) ({
                                        if (inputAllowed()) onAddToPlaylist(song)
                                    }) else null,
                                )
                            }
                        }
                        if (selectedSource == MusicSource.QISHUI) {
                            item(key = "qishui_external") { QishuiSearchLink() }
                        }
                    }
                    if (!resultsEmpty && currentSearchError != null) {
                        item(key = "search_refresh_error") {
                            Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(currentSearchError, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                                TextButton(onClick = onRetry) { Text("重新搜索") }
                            }
                        }
                    }
                    if (hasMoreResults && !requestLoading && (selectedSource == MusicSource.LOCAL || currentOnlineState)) {
                        item(key = "load_more_${selectedSource.name}_${currentKind.name}_${localResults.size}_${sourceResults.size}_${artists.size}_${albums.size}") {
                            LaunchedEffect(currentKey, localResults.size, sourceResults.size, artists.size, albums.size, currentLoadMoreError) {
                                if (currentLoadMoreError == null) onLoadMore()
                            }
                            Column(
                                Modifier.fillMaxWidth().padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                when {
                                    currentOnlineState && loadingMore -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                                    currentLoadMoreError != null -> {
                                        Text(currentLoadMoreError, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                                        TextButton(onClick = onLoadMore) { Text("重试加载") }
                                    }
                                    else -> TextButton(onClick = onLoadMore) { Text("加载更多") }
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun PluginSearchPlaylistPicker(viewModel: SearchViewModel, inputAllowed: () -> Boolean = { true }) {
    val target by viewModel.pluginPlaylistTarget.collectAsStateWithLifecycle()
    val playlists by viewModel.pluginWritablePlaylists.collectAsStateWithLifecycle()
    val loading by viewModel.pluginPlaylistsLoading.collectAsStateWithLifecycle()
    val adding by viewModel.pluginPlaylistAdding.collectAsStateWithLifecycle()
    val allowed = inputAllowed()
    LaunchedEffect(allowed) {
        if (!allowed) viewModel.dismissPluginPlaylistPicker()
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.dismissPluginPlaylistPicker() }
    }
    target?.takeIf { allowed }?.let { action ->
        PlatformAddToPlaylistDialog(
            source = MusicSource.PLUGIN,
            playlists = playlists,
            loading = loading || adding,
            song = action.song,
            onAddTo = viewModel::addPluginSearchSongToPlaylist,
            onRefresh = viewModel::refreshPluginPlaylistPicker,
            onDismiss = viewModel::dismissPluginPlaylistPicker,
        )
    }
}

@Composable
private fun SearchArtistRow(artist: CatalogArtist, showDivider: Boolean, onClick: () -> Unit) {
    val artworkUri = remember(artist.artworkUrl) { artist.artworkUrl?.let(Uri::parse) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().catalogEntrySource(artist.stableKey).clickable(onClick = onClick)
                .padding(horizontal = SearchResultRowMetrics.ContentStart, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkImage(
                uri = artworkUri,
                modifier = Modifier.size(SearchResultRowMetrics.ArtworkSize),
                cornerRadius = SearchResultRowMetrics.ArtworkSize / 2,
                fallbackSeed = artist.stableKey,
            )
            Column(Modifier.weight(1f).padding(start = SearchResultRowMetrics.ArtworkGap, end = 8.dp)) {
                Text(
                    artist.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildList {
                        artist.songCount?.let { add("${it} 首歌曲") }
                        artist.albumCount?.let { add("${it} 张专辑") }
                    }.joinToString(" · ").ifBlank { "歌手" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            CatalogCollectionSourceMark(artist.source, Modifier.testTag("search_artist_source_mark"))
        }
        if (showDivider) SearchResultDivider()
    }
}

@Composable
private fun SearchAlbumRow(album: CatalogAlbum, showDivider: Boolean, onClick: () -> Unit) {
    val artworkUri = remember(album.artworkUrl) { album.artworkUrl?.let(Uri::parse) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().catalogEntrySource(album.stableKey).clickable(onClick = onClick)
            .padding(horizontal = SearchResultRowMetrics.ContentStart, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            ArtworkImage(uri = artworkUri, modifier = Modifier.size(SearchResultRowMetrics.ArtworkSize), cornerRadius = 10.dp,
                fallbackSeed = album.stableKey)
            Column(Modifier.weight(1f).padding(start = SearchResultRowMetrics.ArtworkGap, end = 8.dp)) {
                Text(album.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(buildList {
                    album.artistName.takeIf(String::isNotBlank)?.let(::add)
                    album.releaseDate?.takeIf(String::isNotBlank)?.let(::add)
                    album.songCount?.takeIf { it > 0 }?.let { add("${it} 首") }
                }.joinToString(" · ").ifBlank { "专辑" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
            }
            CatalogCollectionSourceMark(album.source, Modifier.testTag("search_album_source_mark"))
        }
        if (showDivider) SearchResultDivider()
    }
}

@Composable
private fun SearchResultDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = SearchResultRowMetrics.TextStart, end = SearchResultRowMetrics.ContentStart),
        color = MaterialTheme.colorScheme.outline.copy(alpha = .16f),
        thickness = com.songguomusic.app.ui.components.MusicListRowMetrics.DividerThickness,
    )
}

internal val searchSourceOptions = listOf(
    MusicSource.NETEASE,
    MusicSource.KUGOU,
    MusicSource.QQ,
    MusicSource.QISHUI,
    MusicSource.PLUGIN,
    MusicSource.LOCAL,
)

internal fun resolveSearchSourceOptions(
    onlyLoggedIn: Boolean,
    loggedInSources: Set<MusicSource>,
): List<MusicSource> = if (onlyLoggedIn) {
    searchSourceOptions.filter { it == MusicSource.LOCAL || it in loggedInSources }
} else {
    searchSourceOptions
}

internal fun visibleSearchSourceOptions(
    sourceOptions: List<MusicSource>,
    hasSearchablePlugin: Boolean,
): List<MusicSource> {
    val builtIn = sourceOptions.filter { it != MusicSource.PLUGIN }
    return if (hasSearchablePlugin) builtIn.toMutableList().apply {
        add(indexOf(MusicSource.LOCAL).coerceAtLeast(0), MusicSource.PLUGIN)
    } else builtIn
}

internal fun fallbackSearchSource(
    selectedSource: MusicSource,
    availableSources: List<MusicSource>,
): MusicSource = selectedSource.takeIf { it in availableSources }
    ?: availableSources.firstOrNull()
    ?: MusicSource.LOCAL

fun searchPlaceholder(source: MusicSource, pluginSourceName: String? = null): String = when (source) {
    MusicSource.NETEASE -> "搜索网易云音乐..."
    MusicSource.KUGOU -> "搜索酷狗音乐..."
    MusicSource.QQ -> "搜索 QQ 音乐..."
    MusicSource.QISHUI -> "搜索汽水音乐..."
    MusicSource.LOCAL -> "搜索本地歌曲 / 歌手 / 专辑..."
    MusicSource.SPOTIFY -> "搜索 Spotify..."
    MusicSource.PLUGIN -> pluginSourceName?.let { "搜索${it}..." } ?: "搜索已启用的插件音源..."
}

@Composable
fun SearchSourceSelector(
    selectedSource: MusicSource,
    onSelect: (MusicSource) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    availableSources: List<MusicSource> = searchSourceOptions,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    enabled: Boolean = true,
    ownerInline: Boolean = false,
    pluginSourceName: String? = null,
    browsingSourceLocked: Boolean = false,
    pluginSourceId: String? = null,
    iconModifier: Modifier = Modifier,
) {
    if (browsingSourceLocked) {
        val size = if (compact) PageHeaderMetrics.TouchSize else 36.dp
        val iconSize = if (compact) PageHeaderMetrics.IconSize else 27.dp
        Box(modifier.size(size).testTag("search_active_source"), contentAlignment = Alignment.Center) {
            SearchSourceIcon(selectedSource, Modifier.size(iconSize).then(iconModifier),
                pluginSourceName = pluginSourceName, pluginSourceId = pluginSourceId)
        }
        return
    }
    if (compact) {
        Box(modifier) {
            IconButton(
                onClick = { onExpandedChange(!expanded) },
                enabled = enabled,
                elasticTap = true,
                modifier = Modifier.size(PageHeaderMetrics.TouchSize).testTag("topbar_search_source"),
            ) {
                SearchSourceIcon(selectedSource, Modifier.size(PageHeaderMetrics.IconSize).then(iconModifier), animateChanges = true,
                    pluginSourceName = pluginSourceName, pluginSourceId = pluginSourceId)
            }
            // A retiring search must not leave a separate focusable Popup or
            // owner menu alive after its complete input body has been withdrawn.
            if (!ownerInline || enabled) LiquidGlassDropdownMenu(
                expanded = expanded,
                onDismissRequest = { onExpandedChange(false) },
                modifier = Modifier.width((48 * availableSources.size).dp).height(48.dp),
                alignToAnchorEnd = true,
                expandToLeft = true,
                // The opener is a bare logo inside the search glass, with no outside shadow.
                sourceShadowElevationDp = 0f,
                paneTitle = "选择搜索音源",
                ownerInline = ownerInline,
            ) {
                val requestImmediate = LocalGlassMenuImmediate.current
                // Freeze order for the complete menu lifetime, including its returning frames.
                val orderedSources = remember {
                    availableSources.filterNot { it == selectedSource } +
                        availableSources.filter { it == selectedSource }
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(Modifier.horizontalScroll(rememberScrollState(), reverseScrolling = true),
                        verticalAlignment = Alignment.CenterVertically) {
                        orderedSources.forEach { source ->
                            key(source) {
                                IconButton(
                                    enabled = enabled && source in availableSources,
                                    elasticTap = true,
                                    modifier = Modifier.size(48.dp)
                                        .testTag("topbar_search_source_option_${source.name}")
                                        .semantics { selected = source == selectedSource },
                                    onClick = {
                                        // Submit the real source now; the owner still finishes its visual close.
                                        if (requestImmediate == null) {
                                            onSelect(source)
                                            onExpandedChange(false)
                                        } else requestImmediate { onSelect(source) }
                                    },
                                ) {
                                    SearchSourceIcon(source, Modifier.size(PageHeaderMetrics.IconSize),
                                        pluginSourceName = pluginSourceName, pluginSourceId = pluginSourceId)
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }
    val motion = LocalSongMotion.current
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        AnimatedVisibility(
            visible = expanded,
            enter = if (motion.spatialMotionEnabled) {
                fadeIn(animationSpec = motion.fade()) +
                    expandHorizontally(
                        animationSpec = motion.surface(),
                        expandFrom = Alignment.End,
                        clip = true,
                    )
            } else {
                fadeIn(animationSpec = motion.fade())
            },
            exit = if (motion.spatialMotionEnabled) {
                fadeOut(animationSpec = motion.fade()) +
                    shrinkHorizontally(
                        animationSpec = motion.surface(),
                        shrinkTowards = Alignment.End,
                        clip = true,
                    )
            } else {
                fadeOut(animationSpec = motion.fade())
            },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                availableSources.filterNot { it == selectedSource }.forEach { source ->
                    IconButton(
                        onClick = {
                            onSelect(source)
                            onExpandedChange(false)
                        },
                        modifier = Modifier.size(33.dp),
                        elasticTap = true,
                    ) {
                        SearchSourceIcon(source, Modifier.size(25.dp),
                            pluginSourceName = pluginSourceName, pluginSourceId = pluginSourceId)
                    }
                }
            }
        }
        IconButton(
            onClick = { onExpandedChange(!expanded) },
            modifier = Modifier.size(36.dp),
            elasticTap = true,
        ) {
            SearchSourceIcon(selectedSource, Modifier.size(27.dp),
                pluginSourceName = pluginSourceName, pluginSourceId = pluginSourceId)
        }
    }
}

@Composable
fun SearchSourceIcon(
    source: MusicSource,
    modifier: Modifier = Modifier,
    animateChanges: Boolean = false,
    pluginSourceName: String? = null,
    pluginSourceId: String? = null,
) {
    val sourceName = if (source == MusicSource.PLUGIN) pluginSourceName ?: source.displayName else source.displayName
    val selection = musicSourceMarkSelection(source, pluginSourceId)
    val markModifier = modifier.testTag("search_source_mark")
    val fallbackTint = MaterialTheme.colorScheme.onSurfaceVariant
    if (!animateChanges) {
        MusicSourceMark(selection, markModifier, contentDescription = sourceName,
            tint = fallbackTint, transparentBackground = true)
        return
    }
    val motion = LocalSongMotion.current
    Crossfade(targetState = selection, animationSpec = motion.fade(), label = "searchSourceLogo",
        modifier = markModifier.clearAndSetSemantics {
            contentDescription = sourceName
            role = Role.Image
        }) { displayedSelection ->
        MusicSourceMark(displayedSelection, Modifier.fillMaxSize(),
            tint = fallbackTint, transparentBackground = true)
    }
}

@Composable
private fun QishuiSearchLink() {
    val context = LocalContext.current
    TextButton(
        onClick = {
            val launch = context.packageManager.getLaunchIntentForPackage("com.luna.music")
                ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://www.qishui.com/"))
            runCatching { context.startActivity(launch) }
        },
        modifier = Modifier.padding(top = 8.dp),
    ) {
        Text("汽水音乐：在官方 App 中继续搜索")
    }
}

@Composable
private fun SearchSongRow(
    song: Song,
    isFavorite: Boolean,
    busy: Boolean,
    showDivider: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    canStartPlayback: () -> Boolean = { true },
    canToggleFavorite: () -> Boolean = { true },
    onAddToPlaylist: (() -> Unit)? = null,
) {
    val favoriteFeedback = rememberFavoriteCelebration(song.stableKey, isFavorite)
    var menuExpanded by remember(song.stableKey) { mutableStateOf(false) }
    if (!canStartPlayback() && menuExpanded) SideEffect { menuExpanded = false }
    val unplayableReason = song.platformData["unplayable_reason"]
    val canPlayHere = song.source != MusicSource.QISHUI && unplayableReason == null
    val playerOriginToken = remember(song.stableKey, song.albumArtUri) { Any() }
    val launchPlayer = com.songguomusic.app.ui.motion.rememberSongPlayerLaunch(song, onPlay, playerOriginToken)
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !busy && canPlayHere && canStartPlayback(), onClick = {
                    if (canStartPlayback()) launchPlayer()
                })
                .padding(start = SearchResultRowMetrics.ContentStart, end = SearchResultRowMetrics.ContentEnd,
                    top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ArtworkImage(
                uri = song.albumArtUri,
                modifier = Modifier.size(SearchResultRowMetrics.ArtworkSize),
                cornerRadius = 10.dp,
                fallbackSeed = song.stableKey,
                originSong = song,
                originInstance = playerOriginToken,
            )
            Spacer(Modifier.width(SearchResultRowMetrics.ArtworkGap))
            Column(Modifier.weight(1f)) {
                Text(
                    song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.fillMaxWidth().songMetadataMarquee(iterations = Int.MAX_VALUE),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (song.source == MusicSource.PLUGIN)
                            "${song.displayArtist} · ${song.sourceDisplayName}" else song.displayArtist,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false).songMetadataMarquee(iterations = Int.MAX_VALUE),
                    )
                    if (song.requiresVipBadge()) {
                        Spacer(Modifier.width(5.dp))
                        SongVipBadge(song)
                    }
                }
            }
            IconButton(onClick = { if (canToggleFavorite()) favoriteFeedback.toggle(isFavorite, onToggleFavorite) },
                enabled = !busy, modifier = Modifier.size(36.dp)) {
                SoftLiquidIcon(
                    glyph = if (isFavorite) SoftLiquidGlyph.FAVORITE_FILLED else SoftLiquidGlyph.FAVORITE_OUTLINE,
                    contentDescription = if (isFavorite) "取消红心" else "添加红心",
                    modifier = Modifier.size(21.dp).favoriteCelebration(favoriteFeedback),
                    tint = if (isFavorite) SoftLiquidActiveTint else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                )
            }
            IconButton(onClick = onPlayNext, enabled = !busy && canPlayHere,
                modifier = Modifier.size(SearchResultRowMetrics.NextActionSize)) {
                Icon(
                    painter = painterResource(R.drawable.ic_play_next_add),
                    contentDescription = "下一首播放",
                    modifier = Modifier.size(SearchResultRowMetrics.NextIconSize),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val downloadRequest = LocalSongDownloadRequest.current
            val canDownload = song.source == MusicSource.NETEASE && downloadRequest != null
            if (onAddToPlaylist != null || song.source == MusicSource.KUGOU || canDownload) {
                Box {
                    val menuKey = "search-song-actions:${LocalSurfaceOwner.current}:${song.stableKey}"
                    val source = rememberSurfaceVisual()
                    val glyph = rememberSurfaceVisual()
                    SideEffect { source.foreground = glyph }
                    IconButton(onClick = { menuExpanded = true }, enabled = !busy && canStartPlayback(),
                        trackSource = false, modifier = Modifier.size(36.dp)
                            .surfaceControlSource(source, listOf(menuKey), cornerRadius = 18.dp, embeddedIcon = true)) {
                        Box(Modifier.fillMaxSize().recordSurfaceVisual(glyph), contentAlignment = Alignment.Center) {
                            SongRowMoreGlyph(source, contentDescription = "${song.title}更多操作")
                        }
                    }
                    LiquidGlassDropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false },
                        ownerInline = true, returnTargetKey = menuKey, anchorOpensDown = true,
                        sourceShadowElevationDp = 0f, songRowFluidMorph = true, referenceChildCards = true) {
                        if (song.source == MusicSource.KUGOU) {
                            CatalogSongCommentsMenuItem(song, onDismiss = { menuExpanded = false })
                        }
                        if (canDownload) {
                            DropdownMenuItem(
                                text = { Text("下载歌曲") },
                                leadingIcon = { Icon(Icons.Rounded.Download, null) },
                                modifier = Modifier.testTag("search_song_download"),
                                onClick = {
                                    menuExpanded = false
                                    downloadRequest(listOf(song))
                                },
                            )
                        }
                        if (onAddToPlaylist != null) {
                            DropdownMenuItem(
                                text = { Text("收藏到歌单") },
                                leadingIcon = { Icon(Icons.Filled.PlaylistAdd, null) },
                                opensChildSurface = true,
                                onClick = { menuExpanded = false; onAddToPlaylist() },
                            )
                        }
                    }
                }
            }
        }
        if (showDivider) SearchResultDivider()
    }
}

