package com.songguomusic.app.ui.screens.search

import com.songguomusic.app.ui.theme.songTextColor
import com.songguomusic.app.ui.screens.catalog.catalogEntrySource

import com.songguomusic.app.ui.components.LiquidGlassOverlay
import com.songguomusic.app.ui.components.LocalPlaybackPageBackgroundEnabled
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.officialTrackUrl
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.platformIdentityKeys
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.plugins.InstalledMusicPlugin
import com.songguomusic.app.data.plugins.MusicPluginStore
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.supportsArtistSearch
import com.songguomusic.app.data.model.supportsAlbumSearch
import com.songguomusic.app.data.model.supportsSongDownload
import com.songguomusic.app.data.prefs.MineLayoutRepository
import com.songguomusic.app.data.prefs.SearchHistoryRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.ui.screens.player.writableForPlayerSong
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.belongsToQishuiLibrary
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.MusicCatalogRepository
import com.songguomusic.app.data.remote.catalog.PublicPlaylistCatalog
import com.songguomusic.app.data.remote.catalog.QishuiCatalogSearch
import com.songguomusic.app.data.remote.catalog.QishuiSearchResultsWithheld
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
import com.songguomusic.app.ui.components.OfficialTrackMenuItems
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.searchCardOpeningSpring
import com.songguomusic.app.ui.motion.referenceCardSourceIconAlpha
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.screens.catalog.CatalogSongCommentsMenuItem
import com.songguomusic.app.ui.screens.catalog.CatalogSongMenuItems
import com.songguomusic.app.ui.screens.catalog.catalogSongLinks
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun searchSongFavoriteRows(
    songs: List<Song>,
    accountFor: (Song) -> SearchFavoriteAccount?,
    lookup: (Song, SearchFavoriteAccount) -> Boolean?,
): Map<String, SearchFavoriteRows> = songs.groupBy(Song::sourceIdentity).mapValues { (_, rows) ->
    val first = rows.first()
    val account = accountFor(first)?.takeIf { it.source == first.source }
    val known = buildMap {
        if (account != null) for (song in rows) {
            lookup(song, account)?.let { put(song.platformRowKey(), it) }
        }
    }
    SearchFavoriteRows(account, known)
}

internal suspend fun toggleNeteaseSearchFavorite(
    song: Song,
    owner: String,
    cached: (Long, String) -> Boolean?,
    refresh: suspend () -> Unit,
    stillCurrent: () -> Boolean,
    setLiked: suspend (Long, Boolean, String) -> Boolean,
): Boolean? {
    if (!stillCurrent()) return null
    val id = requireNotNull(song.neteaseServiceId()) { "网易云歌曲标识无效" }
    val liked = cached(id, owner) ?: run {
        refresh()
        if (!stillCurrent()) return null
        checkNotNull(cached(id, owner)) { "网易云未确认这首歌的红心状态" }
    }
    if (!stillCurrent()) return null
    check(setLiked(id, !liked, owner)) { "网易云未确认红心操作" }
    return !liked
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val playlistRepository: PlaylistRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val accountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val catalogRepository: MusicCatalogRepository,
    private val publicPlaylistCatalog: PublicPlaylistCatalog,
    private val qishuiCatalogSearch: QishuiCatalogSearch,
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
    internal val queryText: StateFlow<String> = query
    private var pendingCatalogReturn: SearchDetailReturn? = null
    private val mutableOnlineResults = MutableStateFlow<List<Song>>(emptyList())
    private val mutableArtistResults = MutableStateFlow<List<CatalogArtist>>(emptyList())
    private val mutableAlbumResults = MutableStateFlow<List<CatalogAlbum>>(emptyList())
    private val mutablePlaylistResults = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    private val mutableResultKind = MutableStateFlow(SearchResultKind.SONGS)
    private val retryGeneration = MutableStateFlow(0L)
    private val searchDelay = SearchRequestDebouncer<CatalogSearchKey>()
    private val mutableSearchError = MutableStateFlow<String?>(null)
    private val mutableSongCreditKey = MutableStateFlow<CatalogSearchKey?>(null)
    internal val songCreditKey: StateFlow<CatalogSearchKey?> = mutableSongCreditKey
    private val mutableLoadMoreError = MutableStateFlow<String?>(null)
    private val mutableOnlineLoading = MutableStateFlow(false)
    private val mutableOnlineLoadingMore = MutableStateFlow(false)
    private val nextOnlineOffset = MutableStateFlow<Int?>(null)
    private val localVisibleLimit = MutableStateFlow(SEARCH_PAGE_SIZE)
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
    private var playlistLoadJob: Job? = null
    private var playlistLoadRevision = 0L
    internal val playlistTarget = MutableStateFlow<SearchPlaylistAction?>(null)
    internal val writablePlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    internal val playlistsLoading = MutableStateFlow(false)
    internal val playlistAdding = MutableStateFlow(false)

    val onlineResults = remoteMusicRepository.withQqPlaybackBadges(mutableOnlineResults)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), emptyList())
    val artistResults: StateFlow<List<CatalogArtist>> = mutableArtistResults
    val albumResults: StateFlow<List<CatalogAlbum>> = mutableAlbumResults
    val playlistResults: StateFlow<List<PlatformPlaylist>> = mutablePlaylistResults
    val searchError: StateFlow<String?> = mutableSearchError
    val loadMoreError: StateFlow<String?> = mutableLoadMoreError
    val onlineLoading: StateFlow<Boolean> = mutableOnlineLoading
    val loadingMore: StateFlow<Boolean> = mutableOnlineLoadingMore
    val playingOnlineId: StateFlow<String?> = mutablePlayingOnlineId
    val notice: StateFlow<String?> = mutableNotice
    val history: StateFlow<List<String>> = searchHistoryRepository.history
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    private val rememberedSource: StateFlow<MusicSource> = searchHistoryRepository.selectedSource
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), MusicSource.NETEASE)
    private val neteaseUserId = accountRepository.session.map { it?.profile?.userId }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val qqSession = platformAccountRepository.session(MusicSource.QQ)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val kugouSession = platformAccountRepository.session(MusicSource.KUGOU)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val qishuiSession = platformAccountRepository.session(MusicSource.QISHUI)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val bodianSession = platformAccountRepository.session(MusicSource.BODIAN)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val builtInSources: StateFlow<List<MusicSource>> = combine(
        settingsRepository.onlyLoggedInSearchSources,
        neteaseUserId.map { it != null },
        combine(
            qqSession.map { it?.loggedIn == true },
            kugouSession.map { it?.loggedIn == true },
            qishuiSession.map { it?.loggedIn == true },
            bodianSession.map { it?.loggedIn == true },
        ) { qq, kugou, qishui, bodian ->
            buildSet {
                if (qq) add(MusicSource.QQ)
                if (kugou) add(MusicSource.KUGOU)
                if (qishui) add(MusicSource.QISHUI)
                if (bodian) add(MusicSource.BODIAN)
            }
        },
    ) { onlyLoggedIn, netease, platformLoggedIn ->
        val loggedInSources = buildSet {
            if (netease) add(MusicSource.NETEASE)
            addAll(platformLoggedIn)
        }
        resolveSearchSourceOptions(onlyLoggedIn, loggedInSources)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), searchSourceOptions.filter { it != MusicSource.PLUGIN })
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
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), SearchPluginOptions())
    private val searchAvailability = combine(builtInSources, pluginsForSearch) { sources, options ->
        SearchAvailability(visibleSearchSourceOptions(sources, options.searchable.isNotEmpty()), options)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), SearchAvailability())
    internal val sourceScope = combine(
        browsingSelection, rememberedSource, searchAvailability, activePluginSource,
    ) { selection, remembered, availability, plugin ->
        resolveSearchSourceScope(selection, remembered, availability.sources,
            availability.plugins.installed, availability.plugins.searchable, plugin)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), SearchSourceScope(MusicSource.NETEASE))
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
    val hasMoreResults: StateFlow<Boolean> = combine(selectedSource, localHasMore, nextOnlineOffset) { source, local, offset ->
        if (source == MusicSource.LOCAL) local else offset != null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)
    val localFavoriteIds = playlistRepository.favoriteIdsForUi
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())
    internal val searchFavorites = combine(
        onlineResultKey,
        neteaseUserId,
        combine(qqSession, kugouSession, qishuiSession, bodianSession) { _, _, _, _ -> Unit },
    ) { key, _, _ ->
        key?.takeIf { it.kind == SearchResultKind.SONGS }?.let { currentFavoriteAccount(it.source) }
    }.distinctUntilChanged().flatMapLatest { account ->
        flow {
            if (account != null) {
                if (account.source == MusicSource.QISHUI) emit(emptyMap())
                else emit(mapOf(account.source.name to SearchFavoriteRows(account)))
                if (account.source == MusicSource.NETEASE) accountRepository.restoreLikedSongs()
                else platformAccountRepository.restoreLiked(account.source)
            }
            emitAll(combine(onlineResults, platformAccountRepository.favoriteSnapshots, accountRepository.favoriteRevision,
                platformAccountRepository.pluginFavoriteRevision) { songs, _, _, _ ->
                val bound = account?.takeIf { it.stillMatches(currentFavoriteAccount(it.source)) }
                searchSongFavoriteRows(songs, accountFor = { song ->
                    if (song.source == MusicSource.PLUGIN) currentPluginFavoriteAccount(song) else bound
                }, lookup = ::confirmedSearchFavorite)
            })
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), emptyMap())

    private fun currentFavoriteAccount(source: MusicSource): SearchFavoriteAccount? = when (source) {
        MusicSource.NETEASE -> neteaseUserId.value?.takeIf { it > 0 }?.let { SearchFavoriteAccount(source, it.toString(), null) }
        MusicSource.QQ -> qqSession.value.searchFavoriteAccount()
        MusicSource.KUGOU -> kugouSession.value?.takeIf { it.loggedIn }?.userId?.takeIf(String::isNotBlank)
            ?.let { SearchFavoriteAccount(source, it, null) }
        MusicSource.QISHUI -> qishuiSession.value.searchFavoriteAccount()
        MusicSource.BODIAN -> bodianSession.value?.takeIf { it.loggedIn }?.userId?.takeIf(String::isNotBlank)
            ?.let { SearchFavoriteAccount(source, it, null) }
        else -> null
    }

    private fun currentPluginFavoriteAccount(song: Song): SearchFavoriteAccount? {
        val pluginId = song.pluginId ?: return null
        if (pluginResultScopes[pluginId] != musicPlugins.accountScope(pluginId)) return null
        return platformAccountRepository.pluginSongAccountOwner(song)?.let { SearchFavoriteAccount(MusicSource.PLUGIN, it, null) }
    }

    private fun confirmedSearchFavorite(song: Song, account: SearchFavoriteAccount): Boolean? = when (song.source) {
        MusicSource.NETEASE -> account.owner?.let { owner -> song.neteaseServiceId()?.let { accountRepository.cachedLiked(it, owner) } }
        MusicSource.PLUGIN -> platformAccountRepository.cachedLiked(song).takeIf { account.owner == platformAccountRepository.pluginSongAccountOwner(song) }
        else -> platformAccountRepository.favoriteSnapshots.value[song.source]?.lookup(song, account.owner)
    }

    private fun currentFavoriteAccount(song: Song): SearchFavoriteAccount? =
        if (song.source == MusicSource.PLUGIN) currentPluginFavoriteAccount(song) else currentFavoriteAccount(song.source)

    private fun cachedSearchFavorite(song: Song, account: SearchFavoriteAccount): Boolean? {
        val current = currentFavoriteAccount(song)?.takeIf(account::stillMatches) ?: return null
        return confirmedSearchFavorite(song, current)
    }

    internal suspend fun prepareQishuiSearchFavorites(song: Song, account: SearchFavoriteAccount) {
        if (song.source != MusicSource.QISHUI || account.source != song.source ||
            !account.stillMatches(currentFavoriteAccount(song.source)) || !isCurrentResult(song) ||
            cachedSearchFavorite(song, account) != null) return
        try {
            platformAccountRepository.refreshLiked(song)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Unknown is actionable: the user's tap can retry the read and report its outcome.
        }
    }

    init {
        viewModelScope.launch {
            musicPlugins.accountChanges.collectLatest { id ->
                if (id in pluginResultScopes || (playlistTarget.value as? PluginSearchAction)?.pluginId == id) {
                    mutableOnlineResults.value = emptyList()
                    dismissPlaylistPicker()
                    retryGeneration.value++
                }
            }
        }
        viewModelScope.launch {
            playlistTarget.map { it as? QqSearchPlaylistAction }.distinctUntilChanged().collectLatest { action ->
                if (action == null) return@collectLatest
                qqSession.collect { session ->
                    if (!action.account.stillMatches(session.searchFavoriteAccount())) dismissPlaylistPicker()
                }
            }
        }
        viewModelScope.launch {
            playlistTarget.map { it as? QishuiSearchPlaylistAction }.distinctUntilChanged().collectLatest { action ->
                if (action == null) return@collectLatest
                qishuiSession.collect { session ->
                    if (!action.account.stillMatches(session.searchFavoriteAccount())) dismissPlaylistPicker()
                }
            }
        }
        viewModelScope.launch {
            // Home precomposes search; opening the app is not a request to scan MediaStore.
            combine(query, selectedSource) { text, source -> source == MusicSource.LOCAL && text.isNotBlank() }
                .distinctUntilChanged().collectLatest { needsLocalSongs ->
                    if (needsLocalSongs) {
                        musicRepository.observeSongs().collect { result ->
                            allSongs.value = result.getOrDefault(emptyList())
                            if (result.isFailure) mutableNotice.value = "本地音乐加载失败，请检查读取权限后重试"
                        }
                    } else allSongs.value = emptyList()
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
                if (!enabled || scope.unavailableMessage != null || pendingCatalogReturn?.let {
                        it.key != requestedKey || it.browsingSelection != scope.browsingSelection
                    } == true) pendingCatalogReturn = null
                // Cancel obsolete requests immediately, not after the next debounce window.
                searchGeneration++
                dismissPlaylistPicker()
                loadMoreJob?.cancel()
                loadMoreJob = null
                localVisibleLimit.value = SEARCH_PAGE_SIZE
                mutableOnlineLoadingMore.value = false
                mutableSearchError.value = null
                mutableLoadMoreError.value = null
                val retain = scope.unavailableMessage == null && retainSearchContent(mutableOnlineResultKey.value, requestedKey, enabled)
                if (!retain) {
                    nextOnlineOffset.value = null
                    clearOnlineResults()
                }
                if (!enabled || text.isBlank() || source == MusicSource.LOCAL || scope.unavailableMessage != null) {
                    mutableOnlineResultKey.value = null
                    mutableOnlineLoading.value = false
                    return@collectLatest
                }
                mutableOnlineResultKey.value = requestedKey
                mutableOnlineLoading.value = true
                val generation = searchGeneration
                val selection = scope.browsingSelection
                val selectionChanged = selection != lastRequestedSelection
                lastRequestedSelection = selection
                try {
                    // A source switch reuses the entered keyword immediately.
                    if (!selectionChanged) searchDelay.await(requestedKey)
                    if (!isCurrentSearch(generation, requestedKey)) return@collectLatest
                    if (kind == SearchResultKind.ARTISTS && source.supportsArtistSearch) {
                        val page = catalogRepository.searchArtists(source, text, 0, SEARCH_PAGE_SIZE, qishuiCatalogSearch)
                        if (isCurrentSearch(generation, requestedKey)) {
                            mutableArtistResults.value = page.items.distinctBy(CatalogArtist::stableKey)
                            mutableSongCreditKey.value = null
                            nextOnlineOffset.value = page.nextOffset?.takeIf { it > 0 }
                        }
                    } else if (kind == SearchResultKind.ALBUMS) {
                        val page = catalogRepository.searchAlbums(source, text, 0, SEARCH_PAGE_SIZE, qishuiCatalogSearch)
                        if (isCurrentSearch(generation, requestedKey)) {
                            mutableAlbumResults.value = page.items.distinctBy(CatalogAlbum::stableKey)
                            mutableSongCreditKey.value = null
                            nextOnlineOffset.value = page.nextOffset?.takeIf { it > 0 }
                        }
                    } else if (kind == SearchResultKind.PLAYLISTS) {
                        loadPlaylistPage(requestedKey, generation, offset = 0)
                    } else {
                        val requestedScopes = capturePluginSearchScopes(source, scope.plugin)
                        val page = searchSongPage(text, 0, scope, requestedScopes)
                        if (isCurrentSearch(generation, requestedKey)) {
                            rememberPluginSearchScopes(page.items, requestedScopes, replace = true, selectionScope = scope.pluginScope)
                            val first = appendSongSearchPage(emptyList(), page, 0)
                            mutableOnlineResults.value = first.items
                            nextOnlineOffset.value = first.nextOffset
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (isCurrentSearch(generation, requestedKey)) {
                        if (!retain) clearOnlineResults()
                        showPreviouslyReadCredits(requestedKey, error)
                        mutableSearchError.value = (error as? CatalogLoadException)?.message
                            ?: "搜索暂时不可用，请检查网络后重试"
                    }
                } finally {
                    mutableOnlineLoading.finishSearchLoading(generation, searchGeneration)
                }
            }
        }
    }

    private fun showPreviouslyReadCredits(key: CatalogSearchKey, error: Exception) {
        if (key.source != MusicSource.QISHUI || (key.kind != SearchResultKind.ARTISTS && key.kind != SearchResultKind.ALBUMS)) return
        val previouslyCredited = mutableSongCreditKey.value == key
        if (error !is QishuiSearchResultsWithheld) {
            if (previouslyCredited) clearOnlineResults()
            return
        }
        if (!previouslyCredited && (mutableArtistResults.value.isNotEmpty() || mutableAlbumResults.value.isNotEmpty())) return
        val credits = catalogRepository.matchingQishuiSongCredits(key.query)
        val found = if (key.kind == SearchResultKind.ARTISTS) {
            mutableArtistResults.value = credits.artists
            credits.artists.isNotEmpty()
        } else {
            mutableAlbumResults.value = credits.albums
            credits.albums.isNotEmpty()
        }
        mutableSongCreditKey.value = key.takeIf { found }
        nextOnlineOffset.value = null
    }

    private fun clearOnlineResults() {
        mutableSongCreditKey.value = null
        mutableOnlineResults.value = emptyList()
        mutableArtistResults.value = emptyList()
        mutableAlbumResults.value = emptyList()
        mutablePlaylistResults.value = emptyList()
    }

    private suspend fun loadPlaylistPage(key: CatalogSearchKey, generation: Long, offset: Int) {
        val page = loadPlaylistSearchPage(key, mutablePlaylistResults.value, offset,
            isCurrent = { isCurrentSearch(generation, key) }, load = publicPlaylistCatalog::search) ?: return
        mutablePlaylistResults.value = page.items
        nextOnlineOffset.value = page.nextOffset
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
            mutableOnlineResults.value.any { it.platformRowKey() == song.platformRowKey() }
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

    private suspend fun searchSongPage(text: String, offset: Int, scope: SearchSourceScope,
        requestedScopes: Map<String, String>): CatalogPage<Song> {
        val plugin = scope.plugin
        if (plugin == null) {
            check(scope.pluginId == null) { "所选音源尚不可用" }
            val page = remoteMusicRepository.searchSongPage(scope.source, text, SEARCH_PAGE_SIZE, offset)
            if (scope.source != MusicSource.PLUGIN) return page
            return pluginSearchPage(retainCurrentPluginSearchSongs(page.items, requestedScopes), offset)
        }
        check(pluginAppRepository.source(plugin.id).scope == plugin.scope) { "音源账号已变化，请重新搜索" }
        val response = musicPlugins.call(plugin.id, "search", buildJsonObject {
            put("query", text)
            put("kind", "tracks")
            put("offset", offset)
        }, expectedAccountScope = plugin.scope)
        check(pluginAppRepository.source(plugin.id).scope == plugin.scope) { "音源账号已变化，请重新搜索" }
        val songs = musicPlugins.songs(plugin.id, response).filter(scope::includes).take(SEARCH_PAGE_SIZE)
        return pluginSearchPage(retainCurrentPluginSearchSongs(songs, requestedScopes), offset)
    }

    internal fun beginNewSearch() {
        pendingCatalogReturn = null
        setQuery("")
        mutableResultKind.value = SearchResultKind.SONGS
    }

    internal fun isCurrentCatalogResult(key: CatalogSearchKey, itemKey: String): Boolean =
        isCurrentSearch(searchGeneration, key) && mutableOnlineResultKey.value == key && when (key.kind) {
            SearchResultKind.ARTISTS -> mutableArtistResults.value.any { it.stableKey == itemKey }
            SearchResultKind.ALBUMS -> mutableAlbumResults.value.any { it.stableKey == itemKey }
            SearchResultKind.PLAYLISTS -> mutablePlaylistResults.value.any { it.searchResultKey == itemKey && key.acceptsPlaylist(it) }
            SearchResultKind.SONGS -> mutableOnlineResults.value.any { it.platformRowKey() == itemKey }
        }

    internal fun prepareSongPageReturn(song: Song, origin: SearchDetailReturn): (() -> Unit)? {
        val generation = searchGeneration
        val songKey = song.platformRowKey()
        return origin.afterSongPageOpens(isCurrent = {
            generation == searchGeneration && origin.browsingSelection == browsingSelection.value &&
                isCurrentCatalogResult(origin.key, songKey)
        }) { accepted ->
            rememberQuery(accepted.key.query)
            rememberCatalogReturn(accepted)
        }
    }

    internal fun rememberCatalogReturn(origin: SearchDetailReturn) {
        if (isCurrentSearch(searchGeneration, origin.key) && browsingSelection.value == origin.browsingSelection) {
            pendingCatalogReturn = origin
        }
    }

    internal fun takeCatalogReturn(owner: String): SearchDetailReturn? {
        val origin = pendingCatalogReturn?.takeIf { it.owner == owner } ?: return null
        pendingCatalogReturn = null
        return origin.takeIf { it.matches(owner, currentSearchKey(), browsingSelection.value) &&
            isCurrentSearch(searchGeneration, it.key) && mutableOnlineResultKey.value == it.key }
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
            mutableOnlineResultKey.value != requestedKey ||
            mutableOnlineLoadingMore.value || mutableOnlineLoading.value
        ) return
        val requestedOffset = nextOnlineOffset.value ?: return
        mutableOnlineLoadingMore.value = true
        mutableLoadMoreError.value = null
        loadMoreJob = viewModelScope.launch {
            try {
                if (kind == SearchResultKind.ARTISTS && source.supportsArtistSearch) {
                    val page = catalogRepository.searchArtists(source, text, requestedOffset, SEARCH_PAGE_SIZE, qishuiCatalogSearch)
                    if (isCurrentSearch(generation, requestedKey)) {
                        val appended = appendArtistSearchPage(mutableArtistResults.value, page, requestedOffset)
                        mutableArtistResults.value = appended.items
                        nextOnlineOffset.value = appended.nextOffset
                    }
                } else if (kind == SearchResultKind.ALBUMS) {
                    val page = catalogRepository.searchAlbums(source, text, requestedOffset, SEARCH_PAGE_SIZE, qishuiCatalogSearch)
                    if (isCurrentSearch(generation, requestedKey)) {
                        val appended = appendAlbumSearchPage(mutableAlbumResults.value, page, requestedOffset)
                        mutableAlbumResults.value = appended.items
                        nextOnlineOffset.value = appended.nextOffset
                    }
                } else if (kind == SearchResultKind.PLAYLISTS) {
                    loadPlaylistPage(requestedKey, generation, requestedOffset)
                } else {
                    val requestedScopes = capturePluginSearchScopes(source, scope.plugin)
                    val previous = CatalogPage(mutableOnlineResults.value, requestedOffset)
                    val appended = previous.loadNextSongSearchPage { offset ->
                        val incoming = searchSongPage(text, offset, scope, requestedScopes)
                        if (isCurrentSearch(generation, requestedKey)) {
                            rememberPluginSearchScopes(incoming.items, requestedScopes, replace = false)
                        }
                        incoming
                    }
                    if (isCurrentSearch(generation, requestedKey)) {
                        mutableOnlineResults.value = appended.items
                        nextOnlineOffset.value = appended.nextOffset
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrentSearch(generation, requestedKey)) mutableLoadMoreError.value = (error as? CatalogLoadException)?.message
                    ?: "更多搜索结果加载失败，请稍后重试"
            } finally {
                mutableOnlineLoadingMore.finishSearchLoading(generation, searchGeneration)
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
        if (song.source == MusicSource.QQ) {
            if (mutablePlayingOnlineId.value != null || !isCurrentResult(song)) return
            if (playerController.playQqQueueSelection(list, index, "${song.sourceDisplayName}搜索")) onStarted()
            else AppNoticeCenter.post("歌曲标识无法确认，请重新搜索", failure = true)
            return
        }
        resolveSearchPlayback(song) { playable, message ->
            val accepted = playerController.playOnlineQueue(list, index, playable, source = "${song.sourceDisplayName}搜索")
            if (accepted) {
                message?.let { AppNoticeCenter.post(it) }
                onStarted()
            } else AppNoticeCenter.post("歌曲标识无法确认，请重新搜索", failure = true)
        }
    }

    fun playNext(song: Song) {
        if (song.source == MusicSource.LOCAL) {
            if (mutablePlayingOnlineId.value != null || !isCurrentResult(song)) return
            playerController.playNext(song)
            AppNoticeCenter.post("《${song.title}》已设为下一首")
        } else resolveSearchPlayback(song) { playable, _ ->
            playerController.playNext(playable)
            AppNoticeCenter.post("《${song.title}》已设为下一首")
        }
    }

    private fun resolveSearchPlayback(song: Song, onReady: (Song, String?) -> Unit) {
        if (mutablePlayingOnlineId.value != null || !song.canPlayFromSearch() || !isCurrentResult(song)) return
        val generation = searchGeneration
        val key = currentSearchKey()
        val pluginAction = if (song.source == MusicSource.PLUGIN) capturePluginSearchAction(song) ?: return else null
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        fun current() = isCurrentSearch(generation, key) && isCurrentResult(song) &&
            playerController.isHistoryPlaybackGuardCurrent(playerGuard) &&
            (pluginAction == null || pluginSearchActionCurrent(pluginAction))
        mutablePlayingOnlineId.value = song.platformRowKey()
        viewModelScope.launch {
            try {
                if (!current()) return@launch
                Log.i("SongguoMusicPlayback", "resolve start source=${song.source}")
                val resolution = try {
                    remoteMusicRepository.resolvePlayback(song)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (current()) AppNoticeCenter.post("歌曲播放资料暂时无法读取，请重试", failure = true)
                    return@launch
                }
                if (!current()) return@launch
                val playable = resolution.song
                Log.i("SongguoMusicPlayback", "resolve finish source=${song.source} playable=${playable != null} external=${resolution.externalStarted}")
                when {
                    resolution.externalStarted && song.source == MusicSource.QISHUI ->
                        AppNoticeCenter.post("汽水音乐未返回可供松果播放的音频", failure = true)
                    resolution.externalStarted -> resolution.message?.let { AppNoticeCenter.post(it) }
                    playable == null -> AppNoticeCenter.post(resolution.message ?: "这首歌暂时无法播放", failure = true)
                    !song.matchesPlatformTrack(playable) -> AppNoticeCenter.post("歌曲标识无法确认，请重新搜索", failure = true)
                    else -> onReady(playable, resolution.message)
                }
            } finally {
                mutablePlayingOnlineId.value = null
            }
        }
    }

    internal fun toggleFavorite(song: Song, displayedAccount: SearchFavoriteAccount?, displayedLiked: Boolean?) {
        if (mutablePlayingOnlineId.value != null || !isCurrentResult(song)) return
        val pluginAction = if (song.source == MusicSource.PLUGIN) capturePluginSearchAction(song) ?: return else null
        val generation = searchGeneration
        val key = currentSearchKey()
        fun currentAccountResult() = displayedAccount != null && isCurrentSearch(generation, key) &&
            if (pluginAction != null) pluginAction.belongsTo(displayedAccount) && pluginSearchActionCurrent(pluginAction)
            else displayedAccount.stillMatches(currentFavoriteAccount(song.source)) && isCurrentResult(song)
        mutablePlayingOnlineId.value = song.platformRowKey()
        viewModelScope.launch {
            try {
                if (pluginAction != null && !pluginSearchActionCurrent(pluginAction)) return@launch
                val message = when (song.source) {
                    MusicSource.LOCAL -> {
                        val wasLiked = song.id in localFavoriteIds.value
                        playlistRepository.toggleFavorite(song.id)
                        if (wasLiked) "已取消红心" else "已添加红心"
                    }
                    MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN, MusicSource.PLUGIN -> {
                        val account = checkNotNull(displayedAccount) {
                            if (pluginAction != null) "音源或账号已变化，请重新搜索后操作"
                            else if (currentFavoriteAccount(song.source) == null) "请先登录${song.source.displayName}再操作红心"
                            else "正在读取账号收藏状态，请稍后重试"
                        }
                        check(currentAccountResult()) { "音源或账号已变化，请重新搜索后操作" }
                        val nowLiked = if (song.source == MusicSource.NETEASE) {
                            toggleNeteaseSearchFavorite(song, requireNotNull(account.owner), accountRepository::cachedLiked,
                                refresh = { accountRepository.refreshLikedSongs() }, stillCurrent = ::currentAccountResult,
                                setLiked = { id, liked, owner -> accountRepository.setSongLikedConfirmed(id, liked, song, expectedOwner = owner) })
                        } else if (song.source == MusicSource.QISHUI) {
                            // Let the account-scoped write lane do the single required membership check.
                            platformAccountRepository.toggleFavoriteFromUi(song, expectedOwner = account.owner,
                                expectedCredentialGeneration = account.generation, displayedLiked = displayedLiked)
                        } else toggleConfirmedSearchFavorite(
                            cached = { cachedSearchFavorite(song, account) },
                            refresh = { platformAccountRepository.refreshLiked(song) },
                            stillCurrent = ::currentAccountResult,
                            toggle = {
                                val current = currentFavoriteAccount(song)?.takeIf(account::stillMatches)
                                    ?: throw CancellationException("音乐账号已切换")
                                platformAccountRepository.toggleFavoriteFromUi(song, expectedOwner = current.owner,
                                    expectedCredentialGeneration = current.generation)
                            },
                        )
                        if (nowLiked == null || !currentAccountResult()) return@launch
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
                AppNoticeCenter.postFailure("${song.source.displayName}红心操作未完成", error)
            } finally {
                mutablePlayingOnlineId.value = null
            }
        }
    }

    internal fun openPlaylistPicker(song: Song, displayedAccount: SearchFavoriteAccount?) {
        if (playlistAdding.value || !isCurrentResult(song)) return
        val action = when (song.source) {
            MusicSource.QQ -> {
                val active = currentFavoriteAccount(MusicSource.QQ)
                if (active == null) {
                    AppNoticeCenter.post("请先登录 QQ 音乐再收藏到歌单", failure = true)
                    return
                }
                if (displayedAccount == null || displayedAccount.owner == null || displayedAccount.generation == null ||
                    !displayedAccount.stillMatches(active)) return
                QqSearchPlaylistAction(song, displayedAccount, searchGeneration)
            }
            MusicSource.QISHUI -> {
                val active = currentFavoriteAccount(MusicSource.QISHUI)
                if (active == null) {
                    AppNoticeCenter.post("请先登录汽水音乐再收藏到歌单", failure = true)
                    return
                }
                if (displayedAccount == null || displayedAccount.generation == null ||
                    !displayedAccount.stillMatches(active)) return
                QishuiSearchPlaylistAction(song, displayedAccount, searchGeneration)
            }
            MusicSource.BODIAN -> {
                val active = currentFavoriteAccount(MusicSource.BODIAN)
                if (active == null) {
                    AppNoticeCenter.post("请先登录波点音乐再收藏到歌单", failure = true)
                    return
                }
                if (displayedAccount == null || displayedAccount.owner == null ||
                    !displayedAccount.stillMatches(active)) return
                BodianSearchPlaylistAction(song, displayedAccount, searchGeneration)
            }
            MusicSource.PLUGIN -> {
                val plugin = capturePluginSearchAction(song) ?: return
                if (!plugin.belongsTo(displayedAccount)) {
                    mutableNotice.value = "音源或账号已变化，请重新搜索后操作"
                    return
                }
                plugin
            }
            else -> return
        }
        playlistTarget.value = action
        writablePlaylists.value = emptyList()
        refreshPlaylistPicker()
    }

    private fun playlistActionCurrent(action: SearchPlaylistAction): Boolean = when (action) {
        is QqSearchPlaylistAction -> action.generation == searchGeneration && isCurrentResult(action.song) &&
            action.account.stillMatches(currentFavoriteAccount(MusicSource.QQ))
        is QishuiSearchPlaylistAction -> action.generation == searchGeneration && isCurrentResult(action.song) &&
            action.account.stillMatches(currentFavoriteAccount(MusicSource.QISHUI))
        is BodianSearchPlaylistAction -> action.generation == searchGeneration && isCurrentResult(action.song) &&
            action.account.stillMatches(currentFavoriteAccount(MusicSource.BODIAN))
        is PluginSearchAction -> pluginSearchActionCurrent(action)
    }

    internal fun dismissPlaylistPicker() {
        playlistLoadRevision++
        playlistLoadJob?.cancel()
        playlistTarget.value = null
        writablePlaylists.value = emptyList()
        playlistsLoading.value = false
    }

    internal fun refreshPlaylistPicker() {
        val action = playlistTarget.value ?: return
        if (playlistAdding.value) return
        if (!playlistActionCurrent(action)) {
            dismissPlaylistPicker()
            return
        }
        val request = ++playlistLoadRevision
        playlistLoadJob?.cancel()
        playlistsLoading.value = true
        playlistLoadJob = viewModelScope.launch {
            fun current() = request == playlistLoadRevision && playlistTarget.value === action && playlistActionCurrent(action)
            try {
                val playlists = platformAccountRepository.loadPlaylists(action.song.source, forceRefresh = true,
                    pluginId = (action as? PluginSearchAction)?.pluginId)
                if (current()) {
                    writablePlaylists.value = playlists.filter { playlist ->
                        playlist.writableForPlayerSong(action.song) && when (action) {
                            is QqSearchPlaylistAction -> playlist.owned && playlist.platformData["qq_owner"] == action.owner
                            is QishuiSearchPlaylistAction -> playlist.owned &&
                                (action.owner.isBlank() || playlist.belongsToQishuiLibrary(action.owner, action.account.generation))
                            is BodianSearchPlaylistAction -> playlist.owned
                            is PluginSearchAction -> playlist.platformData["pluginScope"] == action.scope
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (current()) {
                    mutableNotice.value = error.message ?: "歌单加载失败，请刷新后重试"
                    if (action is QqSearchPlaylistAction) AppNoticeCenter.post("QQ 歌单读取失败，请刷新重试", failure = true)
                    if (action is QishuiSearchPlaylistAction) AppNoticeCenter.post("汽水歌单读取失败，请刷新重试", failure = true)
                    if (action is BodianSearchPlaylistAction) AppNoticeCenter.post("波点歌单读取失败，请刷新重试", failure = true)
                }
            } finally {
                if (request == playlistLoadRevision && playlistTarget.value === action) playlistsLoading.value = false
            }
        }
    }

    internal fun addSearchSongToPlaylist(playlist: PlatformPlaylist, action: SearchPlaylistAction) {
        if (playlistTarget.value !== action || playlistAdding.value || !playlistActionCurrent(action)) {
            if (playlistTarget.value === action) dismissPlaylistPicker()
            return
        }
        if ((action is QqSearchPlaylistAction || action is QishuiSearchPlaylistAction || action is BodianSearchPlaylistAction) &&
            (playlistsLoading.value || playlist !in writablePlaylists.value)) {
            dismissPlaylistPicker()
            return
        }
        if (action is PluginSearchAction && (!playlist.writableForPlayerSong(action.song) ||
            playlist.platformData["pluginScope"] != action.scope)) {
            dismissPlaylistPicker()
            return
        }
        dismissPlaylistPicker()
        playlistAdding.value = true
        viewModelScope.launch {
            try {
                if (!playlistActionCurrent(action)) return@launch
                platformAccountRepository.addToPlaylist(
                    playlist = playlist,
                    song = action.song,
                    expectedOwner = action.owner.takeIf(String::isNotBlank),
                    expectedCredentialGeneration = when (action) {
                        is QqSearchPlaylistAction -> action.account.generation
                        is QishuiSearchPlaylistAction -> action.account.generation
                        is BodianSearchPlaylistAction -> null
                        is PluginSearchAction -> null
                    },
                )
                mutableNotice.value = "已收藏到《${playlist.name}》"
                AppNoticeCenter.post("已加入《${playlist.name}》")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableNotice.value = error.message ?: "收藏到歌单失败"
                AppNoticeCenter.postFailure("未能加入《${playlist.name}》", error)
            } finally {
                playlistAdding.value = false
            }
        }
    }

    fun clearNotice() {
        mutableNotice.value = null
    }
}

enum class SearchResultKind { SONGS, ARTISTS, ALBUMS, PLAYLISTS }

internal fun searchResultKinds(source: MusicSource): List<SearchResultKind> = buildList {
    add(SearchResultKind.SONGS)
    if (source.supportsArtistSearch) add(SearchResultKind.ARTISTS)
    if (source.supportsAlbumSearch) add(SearchResultKind.ALBUMS)
    if (source == MusicSource.QQ || source == MusicSource.QISHUI || source == MusicSource.BODIAN) add(SearchResultKind.PLAYLISTS)
}

internal fun resolveSearchResultKind(source: MusicSource, requested: SearchResultKind): SearchResultKind =
    requested.takeIf { it in searchResultKinds(source) } ?: SearchResultKind.SONGS

private fun pluginSearchPage(songs: List<Song>, offset: Int): CatalogPage<Song> =
    CatalogPage(songs, (offset + SEARCH_PAGE_SIZE).takeIf { it > offset && songs.size >= SEARCH_PAGE_SIZE })

internal suspend fun CatalogPage<Song>.loadNextSongSearchPage(load: suspend (Int) -> CatalogPage<Song>): CatalogPage<Song> {
    val offset = nextOffset ?: return this
    return appendSongSearchPage(items, load(offset), offset)
}

private fun CatalogPage<*>.requireAdvancingCursor(requestedOffset: Int) {
    if (nextOffset != null && nextOffset <= requestedOffset) {
        throw CatalogLoadException("搜索返回的分页位置无效，请重试")
    }
}

internal val PlatformPlaylist.searchResultKey: String get() = "playlist:${source.name}:$id"

internal suspend fun loadPlaylistSearchPage(
    key: CatalogSearchKey,
    existing: List<PlatformPlaylist>,
    offset: Int,
    isCurrent: () -> Boolean,
    load: suspend (MusicSource, String, Int, Int) -> CatalogPage<PlatformPlaylist>,
): CatalogPage<PlatformPlaylist>? {
    if (!isCurrent()) return null
    val page = load(key.source, key.query, offset, SEARCH_PAGE_SIZE)
    if (!isCurrent()) return null
    page.requireAdvancingCursor(offset)
    if (page.items.any { !key.acceptsPlaylist(it) }) {
        throw CatalogLoadException("公开歌单来源或标识不匹配，请重试")
    }
    val rows = if (offset == 0) page.items else existing.filter(key::acceptsPlaylist) + page.items
    return page.copy(items = rows.distinctBy(PlatformPlaylist::searchResultKey))
}

internal fun appendSongSearchPage(existing: List<Song>, page: CatalogPage<Song>, requestedOffset: Int): CatalogPage<Song> {
    page.requireAdvancingCursor(requestedOffset)
    val rows = existing + page.items
    val merged = if (rows.firstOrNull()?.source == MusicSource.QQ) {
        // Resolve partial rows against unambiguous full identities. One shared identifier cannot
        // collapse two different explicit (ID, MID) pairs, even when the provider repeats a MID.
        val fullByAlias = mutableMapOf<String, Song?>()
        for (song in rows) {
            val (id, mid) = song.qqSongIdentifiers()
            if (id == null || mid == null) continue
            for (alias in song.platformIdentityKeys()) {
                if (alias !in fullByAlias) fullByAlias[alias] = song
                else if (fullByAlias[alias]?.matchesPlatformTrack(song) == false) fullByAlias[alias] = null
            }
        }
        rows.map { song ->
            song.platformIdentityKeys().firstNotNullOfOrNull { alias ->
                fullByAlias[alias]?.takeIf(song::matchesPlatformTrack)
            } ?: song
        }.distinctBy(Song::platformRowKey)
    } else rows.distinctBy(Song::stableKey)
    return page.copy(items = merged)
}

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

internal sealed interface SearchPlaylistAction {
    val song: Song
    val owner: String
}

internal data class QqSearchPlaylistAction(
    override val song: Song,
    val account: SearchFavoriteAccount,
    val generation: Long,
) : SearchPlaylistAction {
    override val owner: String = requireNotNull(account.owner)
}

internal data class QishuiSearchPlaylistAction(
    override val song: Song,
    val account: SearchFavoriteAccount,
    val generation: Long,
) : SearchPlaylistAction {
    override val owner: String = account.owner.orEmpty()
}

internal data class BodianSearchPlaylistAction(
    override val song: Song,
    val account: SearchFavoriteAccount,
    val generation: Long,
) : SearchPlaylistAction {
    override val owner: String = requireNotNull(account.owner)
}

internal data class PluginSearchAction(
    override val song: Song,
    val pluginId: String,
    val scope: String,
    override val owner: String,
    val generation: Long,
) : SearchPlaylistAction {
    fun belongsTo(displayed: SearchFavoriteAccount?): Boolean =
        displayed?.source == MusicSource.PLUGIN && displayed.owner == owner
}

internal fun Song.hasSearchRowMenu(canAddToPlaylist: Boolean): Boolean = canAddToPlaylist || when (source) {
    MusicSource.QISHUI, MusicSource.BODIAN -> catalogSongLinks().any || supportsSongComments()
    MusicSource.KUGOU -> true
    else -> officialTrackUrl() != null
}

internal fun Song.canPlayFromSearch(): Boolean = when (source) {
    MusicSource.QQ -> true
    MusicSource.QISHUI -> remoteId?.let(::isQishuiCatalogId) == true
    else -> platformData["unplayable_reason"] == null
}

private const val SEARCH_PAGE_SIZE = 20
private const val STANDALONE_SEARCH_OWNER = "standalone-search"

@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenPublicPlaylist: (PlatformPlaylist) -> Unit,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val localResults by viewModel.localResults.collectAsStateWithLifecycle()
    val onlineResults by viewModel.onlineResults.collectAsStateWithLifecycle()
    val artistResults by viewModel.artistResults.collectAsStateWithLifecycle()
    val albumResults by viewModel.albumResults.collectAsStateWithLifecycle()
    val playlistResults by viewModel.playlistResults.collectAsStateWithLifecycle()
    val resultKind by viewModel.resultKind.collectAsStateWithLifecycle()
    val searchError by viewModel.searchError.collectAsStateWithLifecycle()
    val songCreditKey by viewModel.songCreditKey.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    val onlineLoading by viewModel.onlineLoading.collectAsStateWithLifecycle()
    val loadingMore by viewModel.loadingMore.collectAsStateWithLifecycle()
    val hasMoreResults by viewModel.hasMoreResults.collectAsStateWithLifecycle()
    val onlineEnabled by viewModel.onlineEnabled.collectAsStateWithLifecycle()
    val playingOnlineId by viewModel.playingOnlineId.collectAsStateWithLifecycle()
    val localFavoriteIds by viewModel.localFavoriteIds.collectAsStateWithLifecycle()
    val searchFavorites by viewModel.searchFavorites.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val sourceScope by viewModel.sourceScope.collectAsStateWithLifecycle()
    val onlineResultKey by viewModel.onlineResultKey.collectAsStateWithLifecycle()
    val availableSources by viewModel.availableSources.collectAsStateWithLifecycle()
    val queryText by viewModel.queryText.collectAsStateWithLifecycle()
    var sourceMenuExpanded by remember(sourceScope.browsingSelection) { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val catalogNavigation = com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation()

    val restoredSearch = remember(viewModel) { viewModel.takeCatalogReturn(STANDALONE_SEARCH_OWNER) }
    var needsInitialFocus by rememberSaveable { mutableStateOf(restoredSearch == null) }
    fun openCatalogResult(itemKey: String, position: SearchListPosition,
        key: CatalogSearchKey = sourceScope.key(queryText, resultKind), open: () -> Unit) {
        if (!viewModel.isCurrentCatalogResult(key, itemKey)) return
        val origin = SearchDetailReturn(STANDALONE_SEARCH_OWNER, key, sourceScope.browsingSelection, position)
        viewModel.rememberQuery(queryText)
        keyboard?.hide()
        open()
        if (catalogNavigation.isCurrentDetail(itemKey)) viewModel.rememberCatalogReturn(origin)
    }
    LaunchedEffect(Unit) {
        if (needsInitialFocus) {
            delay(120)
            focusRequester.requestFocus()
            keyboard?.show()
            needsInitialFocus = false
        }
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
                    onValueChange = viewModel::setQuery,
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
                playlistResults = playlistResults,
                searchError = searchError,
                songCreditKey = songCreditKey,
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
                searchFavorites = searchFavorites,
                sourceScope = sourceScope,
                onlineResultKey = onlineResultKey,
                history = history,
                modifier = Modifier.fillMaxSize(),
                onClearHistory = viewModel::clearHistory,
                onUseHistory = { query ->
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
                prepareQishuiFavorites = viewModel::prepareQishuiSearchFavorites,
                onPlayNext = viewModel::playNext,
                onAddToPlaylist = { song, account ->
                    keyboard?.hide()
                    viewModel.openPlaylistPicker(song, account)
                },
                playlistPicker = { SearchPlaylistPicker(viewModel) },
                onLoadMore = viewModel::loadMore,
                onRetry = viewModel::retrySearch,
                onSelectKind = viewModel::setResultKind,
                onOpenArtist = { artist, position ->
                    openCatalogResult(artist.stableKey, position) { catalogNavigation.openArtist(artist) }
                },
                onOpenAlbum = { album, position ->
                    openCatalogResult(album.stableKey, position) { catalogNavigation.openAlbum(album) }
                },
                onOpenPlaylist = { playlist, position, key ->
                    openCatalogResult(playlist.searchResultKey, position, key) { onOpenPublicPlaylist(playlist) }
                },
                songReturnOwner = STANDALONE_SEARCH_OWNER,
                prepareSongPageReturn = viewModel::prepareSongPageReturn,
                restoredSearch = restoredSearch,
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
    onOpenPublicPlaylist: (PlatformPlaylist) -> Unit,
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
    restoredSearch: SearchDetailReturn? = null,
) {
    val localResults by viewModel.localResults.collectAsStateWithLifecycle()
    val onlineResults by viewModel.onlineResults.collectAsStateWithLifecycle()
    val artistResults by viewModel.artistResults.collectAsStateWithLifecycle()
    val albumResults by viewModel.albumResults.collectAsStateWithLifecycle()
    val playlistResults by viewModel.playlistResults.collectAsStateWithLifecycle()
    val resultKind by viewModel.resultKind.collectAsStateWithLifecycle()
    val searchError by viewModel.searchError.collectAsStateWithLifecycle()
    val songCreditKey by viewModel.songCreditKey.collectAsStateWithLifecycle()
    val loadMoreError by viewModel.loadMoreError.collectAsStateWithLifecycle()
    val onlineLoading by viewModel.onlineLoading.collectAsStateWithLifecycle()
    val loadingMore by viewModel.loadingMore.collectAsStateWithLifecycle()
    val hasMoreResults by viewModel.hasMoreResults.collectAsStateWithLifecycle()
    val onlineEnabled by viewModel.onlineEnabled.collectAsStateWithLifecycle()
    val playingOnlineId by viewModel.playingOnlineId.collectAsStateWithLifecycle()
    val localFavoriteIds by viewModel.localFavoriteIds.collectAsStateWithLifecycle()
    val searchFavorites by viewModel.searchFavorites.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val sourceScope by viewModel.sourceScope.collectAsStateWithLifecycle()
    val onlineResultKey by viewModel.onlineResultKey.collectAsStateWithLifecycle()
    val availableSources by viewModel.availableSources.collectAsStateWithLifecycle()
    val queryText by viewModel.queryText.collectAsStateWithLifecycle()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val catalogNavigation = com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation()
    val hostView = androidx.compose.ui.platform.LocalView.current
    val motion = LocalSongMotion.current
    val panelMotion = rememberGlassPanelMotion(sourceKey = sourceKey,
        openingSpec = if (sourceKey != null) ::searchCardOpeningSpring else null)
    val shellDensity = LocalDensity.current
    // On Android 12+ both endpoints sample the same live playback glass. Keep one moving
    // rim and transfer only the ink. Older devices still need their distinct source material.
    val sharedGlass = android.os.Build.VERSION.SDK_INT >= 31
    val searchExpansion = if (sourceKey != null) remember(panelMotion, shellDensity.density, sharedGlass) {
        ButtonGlassExpansion(
            progress = { panelMotion.visualProgress }, anchor = { panelMotion.anchor },
            markDrawn = { panelMotion.drawStart.markDrawn() },
            radius = with(shellDensity) { SearchCardCornerRadius.toPx() }, density = shellDensity.density,
            profile = ButtonGlassExpansionProfile.PLAYBACK_BAR, expandedElevationDp = 12f,
            velocity = { panelMotion.visualVelocity }, returnHandoff = panelMotion.sourceReturnHandoff,
            preserveSourceCorners = true, blendCompleteSource = !sharedGlass,
            elasticSearchOutline = true, alignCarrierToOutline = true,
        )
    } else null
    SideEffect {
        if (searchExpansion != null) {
            panelMotion.referenceCardMotion = true
            panelMotion.elasticButtonMotion = true
        }
    }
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

    fun openCatalogResult(itemKey: String, position: SearchListPosition,
        key: CatalogSearchKey = sourceScope.key(queryText, resultKind), open: () -> Unit) {
        if (!viewModel.isCurrentCatalogResult(key, itemKey)) return
        val origin = sourceKey?.let { SearchDetailReturn(it, key, sourceScope.browsingSelection, position) }
        viewModel.rememberQuery(queryText)
        close {
            if (viewModel.isCurrentCatalogResult(key, itemKey)) {
                open()
                if (origin != null && catalogNavigation.isCurrentDetail(itemKey)) viewModel.rememberCatalogReturn(origin)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (restoredSearch == null) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    LaunchedEffect(reopenRequest) {
        // The same input remains placed through the return, including its scroll position.
        if (reopenRequest > 0 && !currentReturningToBrowse && !panelMotion.closing) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }

    fun handleBack() {
        if (closing) return
        val imeVisible = androidx.core.view.ViewCompat.getRootWindowInsets(hostView)
            ?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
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
                    .windowInsetsPadding(
                        WindowInsets.ime.union(
                            WindowInsets.navigationBars.add(WindowInsets(bottom = 144.dp)),
                        ),
                    )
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
                // An unplaced text field drops its nested display lists, so a single recording
                // can go blank before the source label arrives. Keep the small field live and
                // hand its hit region back immediately, independently of the frozen results.
                val fieldInkLayer = if (sharedGlass && searchExpansion != null) Modifier.graphicsLayer {
                    val progress = searchExpansion.visualProgress()
                    val visual = panelMotion.anchor?.visual
                    alpha = if (visual?.hasRecordedPixels == true && visual.foreground?.hasRecordedPixels == true)
                        1f - referenceCardSourceIconAlpha(progress) else 1f
                } else Modifier
                Box(Modifier.fillMaxWidth().then(fieldInkLayer).then(if (searchExpansion != null)
                    Modifier.paintOnlyRetiringScene { panelMotion.closing && panelMotion.canReopen } else Modifier)) {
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
                        onValueChange = viewModel::setQuery,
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
                            playlistResults = playlistResults,
                            searchError = searchError,
                            songCreditKey = songCreditKey,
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
                            searchFavorites = searchFavorites,
                            sourceScope = sourceScope,
                            onlineResultKey = onlineResultKey,
                            history = history,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 132.dp, max = SearchResultsMaxHeight),
                            onClearHistory = viewModel::clearHistory,
                            onUseHistory = { query ->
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
                            prepareQishuiFavorites = viewModel::prepareQishuiSearchFavorites,
                            onPlayNext = viewModel::playNext,
                            onAddToPlaylist = { song, account ->
                                keyboard?.hide()
                                viewModel.openPlaylistPicker(song, account)
                            },
                            playlistPicker = {
                                SearchPlaylistPicker(viewModel, inputAllowed = { !panelMotion.closing && !currentReturningToBrowse })
                            },
                            onLoadMore = viewModel::loadMore,
                            onRetry = viewModel::retrySearch,
                            onSelectKind = viewModel::setResultKind,
                            onOpenArtist = { artist, position ->
                                openCatalogResult(artist.stableKey, position) { catalogNavigation.openArtist(artist) }
                            },
                            onOpenAlbum = { album, position ->
                                openCatalogResult(album.stableKey, position) { catalogNavigation.openAlbum(album) }
                            },
                            onOpenPlaylist = { playlist, position, key ->
                                openCatalogResult(playlist.searchResultKey, position, key) { onOpenPublicPlaylist(playlist) }
                            },
                            songReturnOwner = sourceKey,
                            prepareSongPageReturn = viewModel::prepareSongPageReturn,
                            restoredSearch = restoredSearch,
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
    var capturedForRetire by mutableStateOf(false)
}

@Composable
private fun SearchRetiringBody(
    enabled: Boolean,
    retiring: () -> Boolean,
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
    Layout(modifier = modifier.drawWithContent {
        val isRetiring = currentRetiring()
        if (!isRetiring) {
            if (recording.capturedForRetire) recording.capturedForRetire = false
            drawContent()
        } else if (!recording.capturedForRetire) {
            drawContent()
            val recorded = recording.recordedSize
            if (!layer.isReleased && recorded.width > 0 && recorded.height > 0) {
                drawLayer(layer)
            }
        } else {
            val recorded = recording.recordedSize
            if (!layer.isReleased && recorded.width > 0 && recorded.height > 0) {
                drawLayer(layer)
            }
        }
    }, content = {
        Box(Modifier.drawWithContent {
            if (currentRetiring()) {
                layer.record { this@drawWithContent.drawContent() }
                if (recording.recordedSize != layer.size) recording.recordedSize = layer.size
                if (!recording.capturedForRetire) recording.capturedForRetire = true
            } else {
                drawContent()
            }
        }) { content() }
    }) { measurables, constraints ->
        val body = measurables.single().measure(constraints)
        val isRetiring = currentRetiring()
        val live = !isRetiring
        val held = recording.recordedSize.takeIf { it.width > 0 && it.height > 0 }
            ?: recording.measuredSize
        val extent = if (live || held.width <= 0 || held.height <= 0) IntSize(body.width, body.height) else held
        if (live) recording.measuredSize = extent
        layout(constraints.constrainWidth(extent.width), constraints.constrainHeight(extent.height)) {
            val placeInput = live || !recording.capturedForRetire
            if (placeInput) body.place(0, 0)
        }
    }
}

@Composable
private fun SearchResultsContent(
    queryText: String,
    resultKind: SearchResultKind,
    artistResults: List<CatalogArtist>,
    albumResults: List<CatalogAlbum>,
    playlistResults: List<PlatformPlaylist>,
    searchError: String?,
    songCreditKey: CatalogSearchKey?,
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
    searchFavorites: Map<String, SearchFavoriteRows>,
    sourceScope: SearchSourceScope,
    onlineResultKey: CatalogSearchKey?,
    history: List<String>,
    modifier: Modifier,
    onClearHistory: () -> Unit,
    onUseHistory: (String) -> Unit,
    onPlayLocal: (Int) -> Unit,
    onPlayOnline: (List<Song>, Int) -> Unit,
    onToggleFavorite: (Song, SearchFavoriteAccount?, Boolean?) -> Unit,
    prepareQishuiFavorites: suspend (Song, SearchFavoriteAccount) -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToPlaylist: (Song, SearchFavoriteAccount?) -> Unit,
    playlistPicker: @Composable () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onSelectKind: (SearchResultKind) -> Unit,
    onOpenArtist: (CatalogArtist, SearchListPosition) -> Unit,
    onOpenAlbum: (CatalogAlbum, SearchListPosition) -> Unit,
    onOpenPlaylist: (PlatformPlaylist, SearchListPosition, CatalogSearchKey) -> Unit,
    songReturnOwner: String?,
    prepareSongPageReturn: (Song, SearchDetailReturn) -> (() -> Unit)?,
    restoredSearch: SearchDetailReturn? = null,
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
    val playlists = remember(playlistResults, currentOnlineState, currentKey) {
        if (currentOnlineState) playlistResults.filter(currentKey::acceptsPlaylist) else emptyList()
    }
    val sourceResults = remember(onlineResults, currentOnlineState, sourceScope) {
        if (currentOnlineState) onlineResults.filter(sourceScope::includes) else emptyList()
    }
    val firstQishui = sourceResults.firstOrNull()?.takeIf { it.source == MusicSource.QISHUI && inputAllowed() }
    val favoriteAccount = firstQishui?.let { searchFavorites[it.sourceIdentity]?.account }
    LaunchedEffect(currentKey, firstQishui?.stableKey, favoriteAccount) {
        if (firstQishui != null && favoriteAccount?.source == MusicSource.QISHUI) {
            prepareQishuiFavorites(firstQishui, favoriteAccount)
        }
    }
    val requestLoading = canSearchOnline && (!currentOnlineState || onlineLoading)
    val currentSearchError = searchError.takeIf { currentOnlineState }
    val currentLoadMoreError = loadMoreError.takeIf { currentOnlineState }
    var showLoading by remember(currentKey) { mutableStateOf(false) }
    LaunchedEffect(requestLoading, currentKey) {
        showLoading = false
        if (requestLoading) { kotlinx.coroutines.delay(160); showLoading = true }
    }
    val resultCount = when (currentKind) {
        SearchResultKind.SONGS -> if (selectedSource == MusicSource.LOCAL) localResults.size else sourceResults.size
        SearchResultKind.ARTISTS -> artists.size
        SearchResultKind.ALBUMS -> albums.size
        SearchResultKind.PLAYLISTS -> playlists.size
    }
    val resultsEmpty = resultCount == 0
    val moreAvailable = hasMoreResults && (selectedSource == MusicSource.LOCAL || currentOnlineState)
    val arrival = Modifier.contentArrival(currentKey, hasContent = !resultsEmpty, loading = requestLoading)
    Column(modifier) {
        val kinds = searchResultKinds(selectedSource)
        if (kinds.size > 1) {
            SearchResultKindSelector(currentKind, onSelectKind, selectedSource, inputAllowed, kinds)
        }
        val contentModifier = Modifier.fillMaxWidth().weight(1f, fill = false)
        key(currentKey) {
            val initialPosition = restoredSearch?.takeIf { it.key == currentKey }?.position
            val listState = rememberLazyListState(initialPosition?.index ?: 0, initialPosition?.offset ?: 0)
            LaunchedEffect(restoredSearch) {
                if (initialPosition != null && (listState.firstVisibleItemIndex != initialPosition.index ||
                        listState.firstVisibleItemScrollOffset != initialPosition.offset)) {
                    listState.requestScrollToItem(initialPosition.index, initialPosition.offset)
                }
            }
            var autoLoadedCount by remember { androidx.compose.runtime.mutableIntStateOf(-1) }
            fun position() = SearchListPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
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
                resultsEmpty && !requestLoading && !moreAvailable -> {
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
                                selectedSource == MusicSource.QISHUI && currentKind == SearchResultKind.PLAYLISTS ->
                                    "汽水音乐中没有找到相关歌单，也可输入「歌单ID:编号」"
                                currentKind == SearchResultKind.PLAYLISTS -> "${selectedSource.displayName}中没有找到相关歌单"
                                else -> "${sourceScope.pluginName ?: selectedSource.displayName}中没有找到相关歌曲"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (currentSearchError != null && onlineEnabled) {
                            TextButton(onClick = onRetry, modifier = Modifier.padding(top = 8.dp)) { Text("重新搜索") }
                        }
                    }
                }
                else -> LazyColumn(contentModifier.then(arrival), state = listState, contentPadding = PaddingValues(top = 8.dp)) {
                    if (currentOnlineState && songCreditKey == currentKey) {
                        item(key = "qishui_recording_credits") {
                            Text("来自歌曲署名", modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (currentKind == SearchResultKind.SONGS && selectedSource == MusicSource.LOCAL && localResults.isNotEmpty()) {
                        itemsIndexed(localResults, key = { _, song -> song.stableKey }, contentType = { _, _ -> "search_local_song" }) { index, song ->
                            SearchSongRow(
                                song = song,
                                isFavorite = song.id in localFavoriteIds,
                                busy = playingOnlineId == song.platformRowKey(),
                                showDivider = index < localResults.lastIndex,
                                canStartPlayback = inputAllowed,
                                inputAllowed = inputAllowed,
                                onPlay = { if (inputAllowed()) onPlayLocal(index) },
                                onToggleFavorite = { onToggleFavorite(song, null, null) },
                                onPlayNext = { if (inputAllowed()) onPlayNext(song) },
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
                                    onClick = { if (inputAllowed()) onOpenArtist(artist, position()) },
                                )
                            }
                        } else if (currentKind == SearchResultKind.ALBUMS) {
                            itemsIndexed(albums, key = { _, album -> album.stableKey }, contentType = { _, _ -> "search_album" }) { index, album ->
                                SearchAlbumRow(album, showDivider = index < albums.lastIndex,
                                    onClick = { if (inputAllowed()) onOpenAlbum(album, position()) })
                            }
                        } else if (currentKind == SearchResultKind.PLAYLISTS) {
                            itemsIndexed(playlists, key = { _, playlist -> playlist.searchResultKey }, contentType = { _, _ -> "search_playlist" }) { index, playlist ->
                                SearchPlaylistRow(playlist, showDivider = index < playlists.lastIndex,
                                    onClick = { if (inputAllowed()) onOpenPlaylist(playlist, position(), currentKey) })
                            }
                        } else if (sourceResults.isNotEmpty()) {
                            itemsIndexed(sourceResults, key = { _, song -> song.platformRowKey() }, contentType = { _, _ -> "search_online_song" }) { index, song ->
                                val favorites = searchFavorites[song.sourceIdentity]
                                SearchSongRow(
                                    song = song,
                                    isFavorite = favorites?.known?.get(song.platformRowKey()),
                                    busy = playingOnlineId == song.platformRowKey(),
                                    canStartPlayback = { inputAllowed() && canStartOnlinePlayback() },
                                    showDivider = index < sourceResults.lastIndex,
                                    onPlay = { onPlayOnline(sourceResults, index) },
                                    onToggleFavorite = { onToggleFavorite(song, favorites?.account, favorites?.known?.get(song.platformRowKey())) },
                                    inputAllowed = inputAllowed,
                                    preparePageReturn = songReturnOwner?.let { owner ->
                                        {
                                            if (inputAllowed()) prepareSongPageReturn(song,
                                                SearchDetailReturn(owner, currentKey, sourceScope.browsingSelection, position()))
                                            else null
                                        }
                                    },
                                    onPlayNext = { if (inputAllowed()) onPlayNext(song) },
                                    onAddToPlaylist = if (song.source == MusicSource.PLUGIN || song.source == MusicSource.QQ || song.source == MusicSource.QISHUI || song.source == MusicSource.BODIAN) ({
                                        if (inputAllowed()) onAddToPlaylist(song, favorites?.account)
                                    }) else null,
                                )
                            }
                        }
                    }
                    if (currentSearchError != null) {
                        item(key = "search_refresh_error") {
                            Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(currentSearchError, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                                TextButton(onClick = onRetry) { Text("重新搜索") }
                            }
                        }
                    }
                    if (moreAvailable && !requestLoading) {
                        item(key = "load_more_${selectedSource.name}_${currentKind.name}_$resultCount") {
                            // Automatically fill a visible list once per displayed length. A fully filtered
                            // intermediate page still offers its next cursor without an unbounded fetch loop.
                            LaunchedEffect(currentKey, resultCount) {
                                if (resultCount > 0 && resultCount != autoLoadedCount && inputAllowed() &&
                                    currentLoadMoreError == null && currentSearchError == null) {
                                    autoLoadedCount = resultCount
                                    onLoadMore()
                                }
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
private fun SearchPlaylistPicker(viewModel: SearchViewModel, inputAllowed: () -> Boolean = { true }) {
    val target by viewModel.playlistTarget.collectAsStateWithLifecycle()
    val playlists by viewModel.writablePlaylists.collectAsStateWithLifecycle()
    val loading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val adding by viewModel.playlistAdding.collectAsStateWithLifecycle()
    val allowed = inputAllowed()
    LaunchedEffect(allowed) {
        if (!allowed) viewModel.dismissPlaylistPicker()
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.dismissPlaylistPicker() }
    }
    target?.takeIf { allowed }?.let { action ->
        PlatformAddToPlaylistDialog(
            source = action.song.source,
            playlists = playlists,
            loading = loading || adding,
            song = action.song,
            expectedOwner = action.owner,
            allowCreate = action is PluginSearchAction,
            onAddTo = { viewModel.addSearchSongToPlaylist(it, action) },
            onRefresh = viewModel::refreshPlaylistPicker,
            onDismiss = viewModel::dismissPlaylistPicker,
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
                    modifier = Modifier.fillMaxWidth().songMetadataMarquee(iterations = Int.MAX_VALUE),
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
    val subtitle = buildList {
        album.artistName.takeIf(String::isNotBlank)?.let(::add)
        album.releaseDate?.takeIf(String::isNotBlank)?.let(::add)
        album.songCount?.takeIf { it > 0 }?.let { add("${it} 首") }
    }.joinToString(" · ").ifBlank { "专辑" }
    SearchCollectionRow(album.stableKey, album.artworkUrl, album.name, subtitle, album.source,
        sourceTag = "search_album_source_mark", showDivider = showDivider, onClick = onClick)
}

@Composable
private fun SearchPlaylistRow(playlist: PlatformPlaylist, showDivider: Boolean, onClick: () -> Unit) {
    val subtitle = buildList {
        playlist.creatorName.takeIf(String::isNotBlank)?.let(::add)
        if (playlist.trackCount > 0) add("${playlist.trackCount} 首")
    }.joinToString(" · ").ifBlank { "歌单" }
    SearchCollectionRow(playlist.searchResultKey, playlist.artworkUrl, playlist.name, subtitle, playlist.source,
        sourceTag = "search_playlist_source_mark", showDivider = showDivider, onClick = onClick)
}

@Composable
private fun SearchCollectionRow(
    itemKey: String, artworkUrl: String?, title: String, subtitle: String, source: MusicSource,
    sourceTag: String, showDivider: Boolean, onClick: () -> Unit,
) {
    val artworkUri = remember(artworkUrl) { artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().catalogEntrySource(itemKey).clickable(onClick = onClick)
            .padding(horizontal = SearchResultRowMetrics.ContentStart, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            ArtworkImage(uri = artworkUri, modifier = Modifier.size(SearchResultRowMetrics.ArtworkSize), cornerRadius = 10.dp,
                fallbackSeed = itemKey)
            Column(Modifier.weight(1f).padding(start = SearchResultRowMetrics.ArtworkGap, end = 8.dp)) {
                Text(
                    title,
                    modifier = Modifier.fillMaxWidth().songMetadataMarquee(iterations = Int.MAX_VALUE),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
            }
            CatalogCollectionSourceMark(source, Modifier.testTag(sourceTag))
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
    MusicSource.BODIAN,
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
    MusicSource.BODIAN -> "搜索波点音乐..."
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
private fun SearchSongRow(
    song: Song,
    isFavorite: Boolean?,
    busy: Boolean,
    showDivider: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    canStartPlayback: () -> Boolean = { true },
    inputAllowed: () -> Boolean = { true },
    preparePageReturn: (() -> (() -> Unit)?)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
) {
    val favoriteFeedback = rememberFavoriteCelebration(song.platformRowKey(), isFavorite)
    val canAddToPlaylist = onAddToPlaylist != null
    val downloadRequest = LocalSongDownloadRequest.current
    val canDownload = song.source.supportsSongDownload() && downloadRequest != null
    val hasMenu = remember(song, canAddToPlaylist, canDownload) { song.hasSearchRowMenu(canAddToPlaylist) || canDownload }
    var menuExpanded by remember(song.platformRowKey(), hasMenu) { mutableStateOf(false) }
    val canOpenMenu = if (song.source == MusicSource.QISHUI || song.source == MusicSource.QQ || song.source == MusicSource.BODIAN) inputAllowed else canStartPlayback
    if (!canOpenMenu() && menuExpanded) SideEffect { menuExpanded = false }
    val canPlayHere = song.canPlayFromSearch()
    val playerOriginToken = remember(song.stableKey, song.albumArtUri) { Any() }
    val launchPlayer = com.songguomusic.app.ui.motion.rememberSongPlayerLaunch(song, onPlay, playerOriginToken)
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (canPlayHere) Modifier.clickable(enabled = !busy && canStartPlayback()) {
                    if (canStartPlayback()) launchPlayer()
                } else Modifier)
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
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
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
            IconButton(onClick = { if (inputAllowed()) favoriteFeedback.toggle(isFavorite, onToggleFavorite) },
                enabled = !busy, modifier = Modifier.size(36.dp)) {
                val idleTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .78f)
                SoftLiquidIcon(
                    glyph = if (isFavorite == true) SoftLiquidGlyph.FAVORITE_FILLED else SoftLiquidGlyph.FAVORITE_OUTLINE,
                    contentDescription = when (isFavorite) {
                        true -> "取消红心"
                        false -> "添加红心"
                        null -> "红心状态待确认，点击查询并切换"
                    },
                    modifier = Modifier.size(21.dp).favoriteCelebration(favoriteFeedback).drawWithContent {
                        drawContent()
                        if (isFavorite == null) for (dot in -1..1) drawCircle(idleTint,
                            radius = size.minDimension * .038f,
                            center = Offset(size.width * (.5f + dot * .12f), size.height * .48f))
                    },
                    tint = if (isFavorite == true) SoftLiquidActiveTint else idleTint,
                )
            }
            if (canPlayHere) IconButton(onClick = onPlayNext, enabled = !busy && canStartPlayback(),
                modifier = Modifier.size(SearchResultRowMetrics.NextActionSize)) {
                Icon(
                    painter = painterResource(R.drawable.ic_play_next_add),
                    contentDescription = "下一首播放",
                    modifier = Modifier.size(SearchResultRowMetrics.NextIconSize),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (hasMenu) {
                Box {
                    val menuKey = "search-song-actions:${LocalSurfaceOwner.current}:${song.platformRowKey()}"
                    val source = rememberSurfaceVisual(recordOnDemand = true)
                    val glyph = rememberSurfaceVisual(recordOnDemand = true)
                    SideEffect {
                        source.foreground = glyph
                        glyph.recordingOwner = source
                        if (menuExpanded) source.captureArmed = true
                    }
                    IconButton(onClick = { if (canOpenMenu()) menuExpanded = true }, enabled = !busy && canOpenMenu(),
                        trackSource = false, modifier = Modifier.size(36.dp)
                            .armSurfaceVisualOnTouch(source)
                            .surfaceControlSource(source, listOf(menuKey), cornerRadius = 18.dp, embeddedIcon = true)) {
                        Box(Modifier.fillMaxSize().recordSurfaceVisual(glyph), contentAlignment = Alignment.Center) {
                            SongRowMoreGlyph(source, contentDescription = "${song.title}更多操作")
                        }
                    }
                    LiquidGlassDropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false },
                        ownerInline = true, returnTargetKey = menuKey, anchorOpensDown = true,
                        sourceShadowElevationDp = 0f, songRowFluidMorph = true, referenceChildCards = true) {
                        if (song.source == MusicSource.QQ || song.source == MusicSource.QISHUI || song.source == MusicSource.BODIAN) {
                            CatalogSongMenuItems(song, onDismiss = { menuExpanded = false }, preparePageReturn = preparePageReturn)
                        } else if (song.source == MusicSource.KUGOU) {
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
                        if (song.source != MusicSource.QISHUI && song.source != MusicSource.BODIAN) {
                            OfficialTrackMenuItems(song = song, onDismiss = { menuExpanded = false })
                        }
                    }
                }
            }
        }
        if (showDivider) SearchResultDivider()
    }
}

