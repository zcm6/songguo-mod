package com.songguomusic.app.ui.screens.catalog

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.CatalogMetadataChange
import com.songguomusic.app.data.remote.catalog.CatalogMetadataKind
import com.songguomusic.app.data.remote.catalog.catalogRequestIdentity
import com.songguomusic.app.data.remote.catalog.MusicCatalogRepository
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.player.collectionPlaybackStartIndex
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random

private const val MAX_CATALOG_DOWNLOAD_PAGES = 100

sealed interface CatalogLoadAllResult {
    data class Complete(val songs: List<Song>) : CatalogLoadAllResult
    data class Incomplete(val loadedSongs: List<Song>, val reason: String) : CatalogLoadAllResult
}

internal fun catalogLoadAllStallReason(
    offset: Int,
    previousCount: Int,
    page: CatalogPage<Song>?,
    merged: CatalogSectionState<Song>,
): String? {
    val total = merged.total
    if (page != null) {
        val pageNext = page.nextOffset
        val serverClaimsMore = pageNext != null && (total == null || pageNext < total)
        if (serverClaimsMore && pageNext <= offset) {
            return "分页游标停滞，未能确认已加载全部歌曲"
        }
        if (serverClaimsMore && (merged.nextOffset == null || (offset > 0 && merged.items.size <= previousCount))) {
            return "分页未返回新增歌曲，未能确认已加载全部歌曲"
        }
    }
    val mergedNext = merged.nextOffset
    if (mergedNext != null && mergedNext <= offset) {
        return "分页游标停滞，未能确认已加载全部歌曲"
    }
    if (mergedNext != null && offset > 0 && merged.items.size <= previousCount) {
        return "分页未返回新增歌曲，未能确认已加载全部歌曲"
    }
    return null
}

/** A failed next page leaves already visible rows and its retry cursor intact. */
data class CatalogSectionState<T>(
    val items: List<T> = emptyList(),
    val loading: Boolean = false,
    val initialized: Boolean = false,
    val nextOffset: Int? = null,
    val total: Int? = null,
    val error: String? = null,
    val retryOffset: Int? = null,
    val refreshing: Boolean = false,
)

internal fun <T> mergeCatalogSectionPage(
    previous: CatalogSectionState<T>,
    page: CatalogPage<T>,
    requestedOffset: Int,
    key: (T) -> String,
): CatalogSectionState<T> {
    val incoming = page.items.distinctBy(key)
    val existing = if (requestedOffset == 0) emptyList() else previous.items
    val seen = existing.mapTo(hashSetOf(), key)
    val additions = incoming.filter { seen.add(key(it)) }
    // Empty or repeated pages cannot produce an endless "load more" loop, even with a bad cursor.
    val next = page.nextOffset?.takeIf { it > requestedOffset && additions.isNotEmpty() }
    return CatalogSectionState(
        items = existing + additions,
        initialized = true,
        nextOffset = next,
        total = page.total?.takeIf { it >= 0 } ?: previous.total,
    )
}

internal fun <T> catalogSectionFailure(
    previous: CatalogSectionState<T>, message: String, requestedOffset: Int = previous.nextOffset ?: 0,
): CatalogSectionState<T> = previous.copy(loading = false, error = message, retryOffset = requestedOffset)

/** Page replacements rebuild the loaded range while preserving an unrelated in-flight/retry cursor. */
internal class CatalogLoadedPages<T>(private val keyOf: (T) -> String) {
    private data class Loaded<T>(val request: CatalogMetadataChange, val page: CatalogPage<T>)
    private val pages = sortedMapOf<Int, Loaded<T>>()
    val isEmpty: Boolean get() = pages.isEmpty()

    fun clear() { pages.clear() }

    fun accepts(request: CatalogMetadataChange): Boolean =
        pages[request.offset]?.request == request.catalogRequestIdentity()

    fun acceptsCompletion(request: CatalogMetadataChange, previous: CatalogSectionState<T>): Boolean =
        request.offset == 0 || accepts(request) ||
            request.offset == previous.nextOffset || request.offset == previous.retryOffset

    fun record(request: CatalogMetadataChange, page: CatalogPage<T>, previous: CatalogSectionState<T>): CatalogSectionState<T> {
        if (pages.isNotEmpty() && !acceptsCompletion(request, previous)) {
            return previous.copy(loading = false)
        }
        pages[request.offset] = Loaded(request.catalogRequestIdentity(), page)
        val total = page.total?.takeIf { it >= 0 } ?: previous.total
        val rebuilt = rebuildAndPrune(total)
        val retry = previous.retryOffset?.takeIf {
            it != request.offset && (it in pages || it == rebuilt.nextOffset)
        }
        return rebuilt.copy(total = total, retryOffset = retry, error = previous.error?.takeIf { retry != null })
    }

    fun replace(request: CatalogMetadataChange, page: CatalogPage<T>, previous: CatalogSectionState<T>): CatalogSectionState<T> {
        if (!accepts(request)) return previous
        pages[request.offset] = Loaded(request.catalogRequestIdentity(), page)
        val total = page.total?.takeIf { it >= 0 } ?: previous.total
        val rebuilt = rebuildAndPrune(total)
        val retry = previous.retryOffset?.takeIf {
            it != request.offset && (it in pages || it == rebuilt.nextOffset)
        }
        return previous.copy(items = rebuilt.items, total = total, nextOffset = rebuilt.nextOffset,
            retryOffset = retry, error = previous.error?.takeIf { retry != null })
    }

    private fun rebuildAndPrune(total: Int?): CatalogSectionState<T> {
        val reachable = mutableSetOf<Int>()
        var offset = pages.firstKey()
        var merged = CatalogSectionState<T>()
        while (true) {
            val loaded = pages[offset] ?: break
            reachable += offset
            merged = mergeCatalogSectionPage(merged, loaded.page, offset, keyOf)
            val next = merged.nextOffset?.takeIf { total == null || it < total }
            merged = merged.copy(nextOffset = next)
            if (next == null || next !in pages) break
            offset = next
        }
        pages.keys.retainAll(reachable)
        return merged
    }
}

internal fun catalogRefreshSummary(states: Collection<MetadataRefreshState>): MetadataRefreshState =
    states.firstOrNull { it.isRefreshing } ?: states.firstOrNull { it.errorMessage != null } ?:
        states.filter { it.isCached }.minByOrNull { it.updatedAtMs ?: Long.MAX_VALUE } ?: MetadataRefreshState()

internal data class CatalogPlaybackSelection(val songs: List<Song>, val startIndex: Int)

internal fun catalogPlaybackSelection(
    loaded: List<Song>,
    selected: Song? = null,
    shuffle: Boolean = false,
    random: Random = Random.Default,
): CatalogPlaybackSelection? {
    val items = loaded.distinctBy(Song::stableKey)
    if (items.isEmpty()) return null
    val selectedIndex = selected?.let { target -> items.indexOfFirst { it.stableKey == target.stableKey } }
    if (selectedIndex != null && selectedIndex < 0) return null
    return CatalogPlaybackSelection(items, selectedIndex ?: if (shuffle) random.nextInt(items.size) else 0)
}

internal fun catalogSongsTitle(source: MusicSource, isArtist: Boolean): String =
    if (!isArtist) "专辑曲目" else "歌曲"

internal fun catalogLoadedSongsLabel(loaded: Int, hasMore: Boolean): String =
    "已加载 $loaded 首${if (hasMore) " · 下滑继续加载" else ""}"

/** Shared actions use the existing same-source account and rights-aware playback repositories. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
abstract class CatalogViewModel(
    private val neteaseAccount: NeteaseAccountRepository,
    private val platformAccount: PlatformAccountRepository,
    private val remoteMusic: RemoteMusicRepository,
    private val player: PlayerController,
) : ViewModel() {
    private val _busyKeys = MutableStateFlow<Set<String>>(emptySet())
    val busyKeys: StateFlow<Set<String>> = _busyKeys.asStateFlow()
    private val _playbackBusy = MutableStateFlow(false)
    val playbackBusy: StateFlow<Boolean> = _playbackBusy.asStateFlow()
    private val _batchBusy = MutableStateFlow(false)
    val batchBusy: StateFlow<Boolean> = _batchBusy.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    val neteaseLikedIds = neteaseAccount.likedSongIds
    val platformLikedKeys = platformAccount.likedKeys
    private val _neteasePlaylists = MutableStateFlow<List<RemotePlaylist>>(emptyList())
    val neteasePlaylists: StateFlow<List<RemotePlaylist>> = _neteasePlaylists.asStateFlow()
    private val _platformPlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    val platformPlaylists: StateFlow<List<PlatformPlaylist>> = _platformPlaylists.asStateFlow()
    private val _playlistsLoading = MutableStateFlow(false)
    val playlistsLoading: StateFlow<Boolean> = _playlistsLoading.asStateFlow()
    private val _playlistsError = MutableStateFlow<String?>(null)
    val playlistsError: StateFlow<String?> = _playlistsError.asStateFlow()

    internal abstract fun loadedSongs(): List<Song>
    internal abstract fun queueLabel(): String

    fun clearNotice() { _notice.value = null }

    fun play(song: Song, onStarted: () -> Unit) {
        val selection = catalogPlaybackSelection(loadedSongs(), selected = song) ?: run {
            _notice.value = "曲目已更新，请重新选择"
            return
        }
        playSelection(selection, mode = null, onStarted)
    }

    fun playLoaded(shuffle: Boolean? = null, onStarted: () -> Unit) {
        val songs = loadedSongs().distinctBy(Song::stableKey)
        val index = collectionPlaybackStartIndex(songs.size, player.playMode.value, shuffle) ?: return
        val modeOverride = shuffle?.let { if (it) PlayMode.SHUFFLE else PlayMode.LIST_LOOP }
        playSelection(CatalogPlaybackSelection(songs, index), modeOverride, onStarted)
    }

    private fun playSelection(selection: CatalogPlaybackSelection, mode: PlayMode?, onStarted: () -> Unit) {
        val song = selection.songs.getOrNull(selection.startIndex) ?: return
        if (_playbackBusy.value || !beginAction(song)) return
        _playbackBusy.value = true
        viewModelScope.launch {
            try {
                val resolution = remoteMusic.resolvePlayback(song)
                val playable = resolution.song
                if (playable == null) {
                    _notice.value = resolution.message ?: "这首歌暂时无法播放"
                    return@launch
                }
                // Only an explicit mode override changes the preference; ordinary play-all inherits it.
                if (mode != null) repeat(3) {
                    if (player.playMode.value != mode) player.cyclePlayMode()
                }
                player.playOnlineQueue(selection.songs, selection.startIndex, playable, queueLabel())
                resolution.message?.let { _notice.value = it }
                onStarted()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _notice.value = "播放暂时失败，请稍后重试"
            } finally {
                _playbackBusy.value = false
                endAction(song)
            }
        }
    }

    fun playNext(song: Song) {
        if (!beginAction(song)) return
        viewModelScope.launch {
            try {
                val resolution = remoteMusic.resolvePlayback(song)
                resolution.song?.let {
                    player.playNext(it)
                    _notice.value = "《${song.title}》已设为下一首"
                } ?: run { _notice.value = resolution.message ?: "这首歌暂时无法播放" }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _notice.value = "暂时无法设置下一首，请稍后重试"
            } finally { endAction(song) }
        }
    }

    fun toggleFavorite(song: Song) {
        if (!beginAction(song)) return
        viewModelScope.launch {
            try {
                val liked = when (song.source) {
                    MusicSource.NETEASE -> {
                        val target = song.id !in neteaseLikedIds.value
                        check(neteaseAccount.setSongLikedConfirmed(song.id, target, song))
                        target
                    }
                    MusicSource.QQ, MusicSource.KUGOU -> platformAccount.toggleLiked(song, song.stableKey in platformLikedKeys.value)
                    else -> throw CatalogLoadException("这项操作不支持当前音源")
                }
                _notice.value = if (liked) "已添加到${song.source.displayName}我喜欢" else "已从${song.source.displayName}我喜欢移除"
                _notice.value?.let { AppNoticeCenter.post(it) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _notice.value = error.message ?: "红心操作失败，请确认对应平台账号已登录"
                AppNoticeCenter.post("红心操作未完成", failure = true)
            } finally { endAction(song) }
        }
    }

    fun loadWritablePlaylists(source: MusicSource, forceRefresh: Boolean = false) {
        if (_playlistsLoading.value) return
        _playlistsLoading.value = true
        _playlistsError.value = null
        _neteasePlaylists.value = emptyList()
        _platformPlaylists.value = emptyList()
        viewModelScope.launch {
            try {
                when (source) {
                    MusicSource.NETEASE -> {
                        if (neteaseAccount.session.first() == null) {
                            throw CatalogLoadException("请先在音乐库登录网易云音乐，再收藏到歌单")
                        }
                        _neteasePlaylists.value = neteaseAccount.loadPlaylists(forceRefresh = forceRefresh).filter(RemotePlaylist::owned)
                    }
                    MusicSource.QQ, MusicSource.KUGOU -> _platformPlaylists.value = platformAccount.loadPlaylists(source, forceRefresh = forceRefresh)
                        .filter { it.source == source && it.writable }
                    else -> throw CatalogLoadException("这项操作不支持当前音源")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _playlistsError.value = error.message ?: "歌单加载失败，请确认对应平台账号已登录"
            } finally { _playlistsLoading.value = false }
        }
    }

    fun addToPlaylist(target: RemotePlaylist, song: Song) {
        if (song.source != MusicSource.NETEASE || !target.owned || !beginAction(song)) return
        viewModelScope.launch {
            try {
                check(if (target.favorite) neteaseAccount.setSongLikedConfirmed(song.id, true, song)
                else neteaseAccount.addSongToPlaylistConfirmed(target.id, song.id, song))
                _notice.value = "已收藏到《${target.name}》"
                AppNoticeCenter.post("已加入《${target.name}》")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _notice.value = error.message ?: "收藏到歌单失败"
                AppNoticeCenter.post("未能加入《${target.name}》", failure = true)
            } finally { endAction(song) }
        }
    }

    fun addToPlaylist(target: PlatformPlaylist, song: Song) {
        if (target.source != song.source || !target.writable || !beginAction(song)) return
        viewModelScope.launch {
            try {
                platformAccount.addToPlaylist(target, song)
                _notice.value = "已收藏到《${target.name}》"
                AppNoticeCenter.post("已加入《${target.name}》")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _notice.value = error.message ?: "收藏到歌单失败"
                AppNoticeCenter.post("未能加入《${target.name}》", failure = true)
            } finally { endAction(song) }
        }
    }

    fun playNextBatch(selected: List<Song>, onCompleted: () -> Unit) {
        val tracks = selected.distinctBy(Song::stableKey)
        if (tracks.isEmpty() || _batchBusy.value || _playbackBusy.value) return
        _batchBusy.value = true
        viewModelScope.launch {
            val ready = mutableListOf<Song>()
            try {
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    try {
                        remoteMusic.resolvePlayback(song).song?.let(ready::add)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Other selected songs can still resolve.
                    }
                }
                currentCoroutineContext().ensureActive()
                if (ready.isEmpty()) {
                    _notice.value = "所选歌曲暂时无法播放，未加入下一首"
                    AppNoticeCenter.post("所选歌曲暂时无法播放", failure = true)
                    return@launch
                }
                player.playNextBatch(ready.toList())
                val message = if (ready.size == tracks.size) {
                    "已将 ${ready.size} 首歌曲按原顺序设为下一首"
                } else {
                    "已按原顺序加入下一首 ${ready.size}/${tracks.size} 首，其余歌曲暂时无法播放"
                }
                _notice.value = message
                AppNoticeCenter.post(message)
                if (ready.size == tracks.size) onCompleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _notice.value = "批量加入下一首未完成，请查看当前队列"
                AppNoticeCenter.post("批量加入下一首未完成", failure = true)
            } finally {
                _batchBusy.value = false
            }
        }
    }

    fun addBatchToPlaylist(target: RemotePlaylist, selected: List<Song>, onCompleted: () -> Unit) {
        val tracks = selected.filter { it.source == MusicSource.NETEASE }.distinctBy(Song::stableKey)
        if (!target.owned || tracks.isEmpty() || _batchBusy.value) return
        _batchBusy.value = true
        viewModelScope.launch {
            var completed = 0
            var failed = 0
            try {
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    try {
                        check(if (target.favorite) neteaseAccount.setSongLikedConfirmed(song.id, true, song)
                        else neteaseAccount.addSongToPlaylistConfirmed(target.id, song.id, song))
                        completed++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed++
                    }
                }
                val message = when {
                    failed == 0 -> "已将 $completed 首歌曲收藏到《${target.name}》"
                    completed == 0 -> "未能加入到《${target.name}》"
                    else -> "已收藏 $completed/${tracks.size} 首到《${target.name}》"
                }
                _notice.value = message
                AppNoticeCenter.post(message, failure = completed == 0)
                if (completed == tracks.size) onCompleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _notice.value = "批量收藏未完成"
                AppNoticeCenter.post("批量收藏未完成", failure = true)
            } finally {
                _batchBusy.value = false
            }
        }
    }

    fun addBatchToPlaylist(target: PlatformPlaylist, selected: List<Song>, onCompleted: () -> Unit) {
        val tracks = selected.filter { it.source == target.source }.distinctBy(Song::stableKey)
        if (!target.writable || tracks.isEmpty() || _batchBusy.value) return
        _batchBusy.value = true
        viewModelScope.launch {
            var completed = 0
            var failed = 0
            try {
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    try {
                        platformAccount.addToPlaylist(target, song)
                        completed++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed++
                    }
                }
                val message = when {
                    failed == 0 -> "已将 $completed 首歌曲收藏到《${target.name}》"
                    completed == 0 -> "未能加入到《${target.name}》"
                    else -> "已收藏 $completed/${tracks.size} 首到《${target.name}》"
                }
                _notice.value = message
                AppNoticeCenter.post(message, failure = completed == 0)
                if (completed == tracks.size) onCompleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _notice.value = "批量收藏未完成"
                AppNoticeCenter.post("批量收藏未完成", failure = true)
            } finally {
                _batchBusy.value = false
            }
        }
    }

    private fun beginAction(song: Song): Boolean {
        if (song.stableKey in _busyKeys.value) return false
        _busyKeys.update { it + song.stableKey }
        return true
    }

    private fun endAction(song: Song) { _busyKeys.update { it - song.stableKey } }
}

data class CatalogArtistUiState(
    val artist: CatalogArtist? = null,
    val description: String = "",
    val loading: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CatalogArtistViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    private val savedStateHandle: SavedStateHandle,
    private val catalog: MusicCatalogRepository,
    neteaseAccount: NeteaseAccountRepository,
    platformAccount: PlatformAccountRepository,
    remoteMusic: RemoteMusicRepository,
    player: PlayerController,
) : CatalogViewModel(neteaseAccount, platformAccount, remoteMusic, player) {
    private val initial = CatalogRoutes.decodeArtist(savedStateHandle.get<String>("ref"))
    private val _profile = MutableStateFlow(CatalogArtistUiState(artist = initial, error = if (initial == null) "歌手信息已失效，请返回重试" else null))
    val profile: StateFlow<CatalogArtistUiState> = _profile.asStateFlow()
    private val _songs = MutableStateFlow(CatalogSectionState<Song>())
    val songs: StateFlow<CatalogSectionState<Song>> = _songs.asStateFlow()
    private val _albums = MutableStateFlow(CatalogSectionState<CatalogAlbum>())
    val albums: StateFlow<CatalogSectionState<CatalogAlbum>> = _albums.asStateFlow()
    val albumSort = savedStateHandle.getStateFlow("catalogAlbumSort", CatalogAlbumSort.DEFAULT)
    val albumGrid = savedStateHandle.getStateFlow("catalogAlbumGrid", true)
    private var activeArtist = initial
    private var routeRevision = 0L
    private var profileJob: Job? = null
    private var songsJob: Job? = null
    private var albumsJob: Job? = null
    private var loadAllForDownloadJob: Job? = null
    private val _loadingAllForDownload = MutableStateFlow(false)
    val loadingAllForDownload: StateFlow<Boolean> = _loadingAllForDownload.asStateFlow()
    private val songPages = CatalogLoadedPages<Song>(Song::stableKey)
    private val albumPages = CatalogLoadedPages<CatalogAlbum>(CatalogAlbum::stableKey)
    private val appliedVersions = mutableMapOf<CatalogMetadataChange, Long>()
    private val activeReads = mutableSetOf<CatalogMetadataChange>()
    private val metadataStates = mutableMapOf<CatalogMetadataChange, MetadataRefreshState>()
    private val _refreshState = MutableStateFlow(MetadataRefreshState())
    val refreshState: StateFlow<MetadataRefreshState> = _refreshState.asStateFlow()

    fun setAlbumSort(sort: CatalogAlbumSort) {
        savedStateHandle["catalogAlbumSort"] = sort
        if (sort != CatalogAlbumSort.DEFAULT) loadAlbums()
    }

    fun toggleAlbumLayout() { savedStateHandle["catalogAlbumGrid"] = !albumGrid.value }

    init {
        viewModelScope.launch { catalog.metadataChanges.collect(::onMetadataChanged) }
        initial?.let { artist -> viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordArtist(artist) } }
        reloadPages(force = false)
    }

    internal fun bind(artist: CatalogArtist) {
        if (activeArtist?.stableKey == artist.stableKey) return
        routeRevision++
        profileJob?.cancel()
        songsJob?.cancel()
        albumsJob?.cancel()
        loadAllForDownloadJob?.cancel()
        _loadingAllForDownload.value = false
        activeArtist = artist
        songPages.clear()
        albumPages.clear()
        activeReads.clear()
        metadataStates.clear()
        appliedVersions.clear()
        _refreshState.value = MetadataRefreshState()
        _profile.value = CatalogArtistUiState(artist = artist)
        _songs.value = CatalogSectionState()
        _albums.value = CatalogSectionState()
        viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordArtist(artist) }
        reloadPages(force = false)
    }

    internal override fun loadedSongs(): List<Song> = _songs.value.items
    internal override fun queueLabel(): String = "${_profile.value.artist?.name.orEmpty()} · ${catalogSongsTitle(_profile.value.artist?.source ?: MusicSource.NETEASE, true)}"

    fun reload() = reloadPages(force = true)

    private fun reloadPages(force: Boolean) {
        loadAllForDownloadJob?.cancel()
        _loadingAllForDownload.value = false
        loadProfile(force)
        loadSongs(reset = true, force = force)
        if (force) {
            loadAlbums(reset = true, force = true)
        } else {
            val revision = routeRevision
            albumsJob?.cancel()
            albumsJob = viewModelScope.launch {
                kotlinx.coroutines.delay(380L)
                if (revision == routeRevision) loadAlbums(reset = true, force = false)
            }
        }
    }

    fun loadProfile() = loadProfile(force = true)

    private fun loadProfile(force: Boolean) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        val request = request(artist, CatalogMetadataKind.ARTIST)
        val appliedBefore = appliedVersion(request)
        if (_profile.value.loading) return
        _profile.update { it.copy(loading = true, error = null) }
        activeReads.add(request)
        profileJob = viewModelScope.launch {
            try {
                val detail = catalog.getArtist(artist, force)
                if (!owns(artist, revision)) return@launch
                if (appliedVersion(request) == appliedBefore) _profile.value = CatalogArtistUiState(detail.artist, detail.description)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (owns(artist, revision) && appliedVersion(request) == appliedBefore) {
                    _profile.update { it.copy(error = catalogMessage(error, "歌手资料加载失败，请重试")) }
                }
            } finally {
                if (owns(artist, revision)) {
                    activeReads.remove(request)
                    updateRefresh(request, catalog.metadataRefreshState(request))
                    _profile.update { it.copy(loading = false) }
                }
            }
        }
    }

    internal fun refreshSongs() = loadSongs(reset = true, force = true, userRefresh = true)

    fun loadSongs(reset: Boolean = false, force: Boolean = false, userRefresh: Boolean = false) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        val before = _songs.value
        if (before.loading || _loadingAllForDownload.value) return
        val offset = if (reset || !before.initialized) 0 else before.retryOffset ?: before.nextOffset ?: return
        val request = request(artist, CatalogMetadataKind.ARTIST_SONGS, offset, 30)
        val appliedBefore = appliedVersion(request)
        _songs.value = before.copy(loading = true, error = null, refreshing = userRefresh)
        activeReads.add(request)
        songsJob = viewModelScope.launch {
            try {
                val page = catalog.getArtistSongs(artist, offset, 30, force || before.retryOffset == offset)
                if (!owns(artist, revision)) return@launch
                if (appliedVersion(request) == appliedBefore) _songs.value = songPages.record(request, page, _songs.value)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (owns(artist, revision) && appliedVersion(request) == appliedBefore && songPages.acceptsCompletion(request, _songs.value)) {
                    val message = catalogMessage(error, "歌曲加载失败，请重试")
                    _songs.value = catalogSectionFailure(_songs.value, message, offset)
                    if (userRefresh) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (owns(artist, revision)) {
                    activeReads.remove(request)
                    updateRefresh(request, if (songPages.acceptsCompletion(request, _songs.value))
                        catalog.metadataRefreshState(request) else MetadataRefreshState())
                    _songs.update { it.copy(loading = false, refreshing = false) }
                }
            }
        }
    }

    fun loadAllSongsForDownload(onResult: (CatalogLoadAllResult) -> Unit) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        if (_loadingAllForDownload.value) return
        val initial = _songs.value
        if (initial.initialized && initial.nextOffset == null && initial.retryOffset == null && initial.error == null && !initial.loading) {
            val ready = initial.items.distinctBy(Song::stableKey)
            if (ready.isNotEmpty()) onResult(CatalogLoadAllResult.Complete(ready))
            return
        }
        _loadingAllForDownload.value = true
        loadAllForDownloadJob = viewModelScope.launch {
            var incompleteReason: String? = null
            var currentOffset = 0
            try {
                songsJob?.join()
                if (!owns(artist, revision)) return@launch
                val afterJoin = _songs.value
                if (afterJoin.nextOffset != null || !afterJoin.initialized || afterJoin.retryOffset != null) {
                    AppNoticeCenter.post("正在加载歌手全部歌曲…")
                }
                var pagesLoaded = 0
                while (pagesLoaded < MAX_CATALOG_DOWNLOAD_PAGES) {
                    currentCoroutineContext().ensureActive()
                    if (!owns(artist, revision)) return@launch
                    val before = _songs.value
                    val offset = if (!before.initialized) 0 else before.retryOffset ?: before.nextOffset ?: break
                    currentOffset = offset
                    val previousCount = if (offset == 0) 0 else before.items.size
                    val request = request(artist, CatalogMetadataKind.ARTIST_SONGS, offset, 30)
                    val appliedBefore = appliedVersion(request)
                    _songs.value = before.copy(loading = true, error = null)
                    activeReads.add(request)
                    val page = try {
                        catalog.getArtistSongs(artist, offset, 30, before.retryOffset == offset)
                    } finally {
                        if (owns(artist, revision)) {
                            activeReads.remove(request)
                            updateRefresh(
                                request,
                                if (songPages.acceptsCompletion(request, _songs.value)) {
                                    catalog.metadataRefreshState(request)
                                } else MetadataRefreshState(),
                            )
                        }
                    }
                    if (!owns(artist, revision)) return@launch
                    val appliedLocally = appliedVersion(request) == appliedBefore
                    val merged = if (appliedLocally) {
                        songPages.record(request, page, _songs.value)
                    } else {
                        _songs.value
                    }
                    val stallReason = catalogLoadAllStallReason(
                        offset = offset,
                        previousCount = previousCount,
                        page = if (appliedLocally) page else null,
                        merged = merged,
                    )
                    if (stallReason != null) {
                        incompleteReason = stallReason
                        _songs.value = catalogSectionFailure(merged, stallReason, offset)
                        break
                    }
                    val next = merged.nextOffset
                    _songs.value = merged.copy(loading = next != null)
                    pagesLoaded++
                    if (next == null) break
                }
                if (owns(artist, revision) && incompleteReason == null) {
                    val finalState = _songs.value
                    if (!finalState.initialized || finalState.nextOffset != null || finalState.retryOffset != null || finalState.error != null) {
                        incompleteReason = finalState.error
                            ?: "歌曲数量超过单次自动加载上限（$MAX_CATALOG_DOWNLOAD_PAGES 页），仍有未加载曲目"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (owns(artist, revision)) {
                    val message = catalogMessage(error, "歌曲加载失败，请重试")
                    incompleteReason = message
                    _songs.value = catalogSectionFailure(_songs.value, message, currentOffset)
                }
            } finally {
                if (owns(artist, revision)) {
                    _songs.update { it.copy(loading = false, refreshing = false) }
                    _loadingAllForDownload.value = false
                }
            }
            if (!owns(artist, revision)) return@launch
            val allSongs = _songs.value.items.distinctBy(Song::stableKey)
            val reason = incompleteReason
            if (reason != null) {
                onResult(CatalogLoadAllResult.Incomplete(allSongs, reason))
            } else if (allSongs.isNotEmpty()) {
                onResult(CatalogLoadAllResult.Complete(allSongs))
            } else {
                AppNoticeCenter.post("暂未获取到可下载的歌曲", failure = true)
            }
        }
    }

    fun loadAlbums(reset: Boolean = false, force: Boolean = false) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        val before = _albums.value
        if (before.loading) return
        var offset = if (reset || !before.initialized) 0 else before.retryOffset ?: before.nextOffset ?: return
        var appliedBefore = 0L
        _albums.value = before.copy(loading = true, error = null)
        albumsJob = viewModelScope.launch {
            try {
                do {
                    val request = request(artist, CatalogMetadataKind.ARTIST_ALBUMS, offset, 24)
                    appliedBefore = appliedVersion(request)
                    activeReads.add(request)
                    val page = try {
                        catalog.getArtistAlbums(artist, offset, 24, force || before.retryOffset == offset)
                    } finally {
                        if (owns(artist, revision)) {
                            activeReads.remove(request)
                            updateRefresh(request, if (albumPages.acceptsCompletion(request, _albums.value))
                                catalog.metadataRefreshState(request) else MetadataRefreshState())
                        }
                    }
                    if (!owns(artist, revision)) return@launch
                    val merged = if (appliedVersion(request) == appliedBefore) albumPages.record(request, page, _albums.value) else _albums.value
                    // Non-default sorting covers the complete album index, not just the
                    // first page. Keep partial results visible and failures retryable.
                    val next = merged.nextOffset.takeIf { albumSort.value != CatalogAlbumSort.DEFAULT }
                    _albums.value = merged.copy(loading = next != null)
                    if (next == null) break
                    offset = next
                } while (true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val failedRequest = request(artist, CatalogMetadataKind.ARTIST_ALBUMS, offset, 24)
                if (owns(artist, revision) && appliedVersion(failedRequest) == appliedBefore && albumPages.acceptsCompletion(failedRequest, _albums.value)) {
                    _albums.value = catalogSectionFailure(_albums.value, catalogMessage(error, "专辑加载失败，请重试"), offset)
                }
            } finally {
                if (owns(artist, revision)) _albums.update { it.copy(loading = false) }
            }
        }
    }

    private fun request(artist: CatalogArtist, kind: CatalogMetadataKind, offset: Int = 0, limit: Int = 0) =
        CatalogMetadataChange(artist.source, kind, artist.id, artist.secondaryId, offset, limit)

    private fun owns(artist: CatalogArtist, revision: Long): Boolean =
        routeRevision == revision && activeArtist?.stableKey == artist.stableKey

    private fun updateRefresh(request: CatalogMetadataChange, state: MetadataRefreshState) {
        metadataStates[request.catalogRequestIdentity()] = state
        _refreshState.value = catalogRefreshSummary(metadataStates.values)
    }

    private fun appliedVersion(request: CatalogMetadataChange): Long = appliedVersions[request.catalogRequestIdentity()] ?: 0L

    private fun markApplied(request: CatalogMetadataChange) {
        appliedVersions[request.catalogRequestIdentity()] = appliedVersion(request) + 1L
    }

    private suspend fun onMetadataChanged(event: CatalogMetadataChange) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        val request = event.catalogRequestIdentity()
        if (request.source != artist.source || request.referenceId != artist.id || request.secondaryId != artist.secondaryId) return
        val loaded = when (request.kind) {
            CatalogMetadataKind.ARTIST -> true
            CatalogMetadataKind.ARTIST_SONGS -> songPages.accepts(request)
            CatalogMetadataKind.ARTIST_ALBUMS -> albumPages.accepts(request)
            else -> false
        }
        if (!loaded && request !in activeReads) return
        updateRefresh(request, catalog.metadataRefreshState(request))
        if (!event.contentUpdated) return
        try {
            when (request.kind) {
                CatalogMetadataKind.ARTIST -> {
                    val detail = catalog.getArtist(artist)
                    if (owns(artist, revision)) {
                        _profile.update { it.copy(artist = detail.artist, description = detail.description, error = null) }
                        markApplied(request)
                    }
                }
                CatalogMetadataKind.ARTIST_SONGS -> {
                    val page = catalog.getArtistSongs(artist, request.offset, request.limit)
                    if (owns(artist, revision)) {
                        val current = _songs.value
                        _songs.value = if (songPages.accepts(request)) songPages.replace(request, page, current)
                            else songPages.record(request, page, current).copy(loading = current.loading, refreshing = current.refreshing)
                        markApplied(request)
                    }
                }
                CatalogMetadataKind.ARTIST_ALBUMS -> {
                    val page = catalog.getArtistAlbums(artist, request.offset, request.limit)
                    if (owns(artist, revision)) {
                        val current = _albums.value
                        _albums.value = if (albumPages.accepts(request)) albumPages.replace(request, page, current)
                            else albumPages.record(request, page, current).copy(loading = current.loading)
                        markApplied(request)
                    }
                }
                else -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (owns(artist, revision)) updateRefresh(request,
                event.state.copy(errorMessage = catalogMessage(error, "资料暂时无法更新，请稍后重试")))
        }
    }
}

data class CatalogAlbumUiState(
    val album: CatalogAlbum? = null,
    val description: String = "",
    val loading: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CatalogAlbumViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    savedStateHandle: SavedStateHandle,
    private val catalog: MusicCatalogRepository,
    neteaseAccount: NeteaseAccountRepository,
    platformAccount: PlatformAccountRepository,
    remoteMusic: RemoteMusicRepository,
    player: PlayerController,
) : CatalogViewModel(neteaseAccount, platformAccount, remoteMusic, player) {
    private val initial = CatalogRoutes.decodeAlbum(savedStateHandle.get<String>("ref"))
    private val _profile = MutableStateFlow(CatalogAlbumUiState(album = initial, error = if (initial == null) "专辑信息已失效，请返回重试" else null))
    val profile: StateFlow<CatalogAlbumUiState> = _profile.asStateFlow()
    private val _songs = MutableStateFlow(CatalogSectionState<Song>())
    val songs: StateFlow<CatalogSectionState<Song>> = _songs.asStateFlow()
    private var activeAlbum = initial
    private var routeRevision = 0L
    private var profileJob: Job? = null
    private var songsJob: Job? = null
    private var loadAllForDownloadJob: Job? = null
    private val _loadingAllForDownload = MutableStateFlow(false)
    val loadingAllForDownload: StateFlow<Boolean> = _loadingAllForDownload.asStateFlow()
    private val songPages = CatalogLoadedPages<Song>(Song::stableKey)
    private val appliedVersions = mutableMapOf<CatalogMetadataChange, Long>()
    private var bundlePopulatesSongs = false
    private val activeReads = mutableSetOf<CatalogMetadataChange>()
    private val metadataStates = mutableMapOf<CatalogMetadataChange, MetadataRefreshState>()
    private val _refreshState = MutableStateFlow(MetadataRefreshState())
    val refreshState: StateFlow<MetadataRefreshState> = _refreshState.asStateFlow()

    init {
        viewModelScope.launch { catalog.metadataChanges.collect(::onMetadataChanged) }
        initial?.let { album -> viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordAlbum(album) } }
        loadAlbumBundle(includeSongs = true, force = false)
    }

    internal fun bind(album: CatalogAlbum) {
        if (activeAlbum?.stableKey == album.stableKey) return
        routeRevision++
        profileJob?.cancel()
        songsJob?.cancel()
        loadAllForDownloadJob?.cancel()
        _loadingAllForDownload.value = false
        activeAlbum = album
        songPages.clear()
        appliedVersions.clear()
        bundlePopulatesSongs = false
        activeReads.clear()
        metadataStates.clear()
        _refreshState.value = MetadataRefreshState()
        _profile.value = CatalogAlbumUiState(album = album)
        _songs.value = CatalogSectionState()
        viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordAlbum(album) }
        loadAlbumBundle(includeSongs = true, force = false)
    }

    internal override fun loadedSongs(): List<Song> = _songs.value.items
    internal override fun queueLabel(): String = "${_profile.value.album?.name.orEmpty()} · 专辑"

    fun reload() {
        loadAllForDownloadJob?.cancel()
        _loadingAllForDownload.value = false
        loadAlbumBundle(includeSongs = true, force = true)
    }

    fun loadProfile() = loadAlbumBundle(includeSongs = !_songs.value.initialized, force = true)

    private fun loadAlbumBundle(includeSongs: Boolean, force: Boolean) {
        val album = activeAlbum ?: return
        val revision = routeRevision
        val request = request(album, CatalogMetadataKind.ALBUM)
        val appliedBefore = appliedVersion(request)
        if (_profile.value.loading) return
        val beforeSongs = _songs.value
        val populateSongs = includeSongs && !beforeSongs.loading && (songPages.isEmpty || songPages.accepts(request))
        bundlePopulatesSongs = populateSongs
        _profile.update { it.copy(loading = true, error = null) }
        if (populateSongs) _songs.value = beforeSongs.copy(loading = true, error = null)
        if (includeSongs && !populateSongs && !beforeSongs.loading) loadSongs(reset = true, force = force)
        activeReads.add(request)
        profileJob = viewModelScope.launch {
            try {
                val detail = catalog.getAlbum(album, force)
                if (!owns(album, revision)) return@launch
                if (appliedVersion(request) == appliedBefore) {
                    _profile.value = CatalogAlbumUiState(detail.album, detail.description)
                    // Album responses already carry their first track page. Reuse it on initial load.
                    if (populateSongs) _songs.value = songPages.record(request, detail.songs, _songs.value)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!owns(album, revision)) return@launch
                if (appliedVersion(request) != appliedBefore) return@launch
                _profile.update { it.copy(error = catalogMessage(error, "专辑资料加载失败，请重试")) }
                if (populateSongs) {
                    // Metadata failure must not block an independently available song section.
                    _songs.update { it.copy(loading = false) }
                    loadSongs(reset = true, force = force)
                }
            } finally {
                if (owns(album, revision)) {
                    activeReads.remove(request)
                    bundlePopulatesSongs = false
                    updateRefresh(request, catalog.metadataRefreshState(request))
                    _profile.update { it.copy(loading = false) }
                    if (populateSongs && songsJob?.isActive != true) _songs.update { it.copy(loading = false) }
                }
            }
        }
    }

    internal fun refreshSongs() = loadSongs(reset = true, force = true, userRefresh = true)

    fun loadSongs(reset: Boolean = false, force: Boolean = false, userRefresh: Boolean = false) {
        val album = activeAlbum ?: return
        val revision = routeRevision
        val before = _songs.value
        if (before.loading || _loadingAllForDownload.value) return
        val offset = if (reset || !before.initialized) 0 else before.retryOffset ?: before.nextOffset ?: return
        val request = request(album, CatalogMetadataKind.ALBUM_SONGS, offset, 30)
        val appliedBefore = appliedVersion(request)
        _songs.value = before.copy(loading = true, error = null, refreshing = userRefresh)
        activeReads.add(request)
        songsJob = viewModelScope.launch {
            try {
                val page = catalog.getAlbumSongs(album, offset, 30, force || before.retryOffset == offset)
                if (!owns(album, revision)) return@launch
                if (appliedVersion(request) == appliedBefore) _songs.value = songPages.record(request, page, _songs.value)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (owns(album, revision) && appliedVersion(request) == appliedBefore && songPages.acceptsCompletion(request, _songs.value)) {
                    val message = catalogMessage(error, "专辑曲目加载失败，请重试")
                    _songs.value = catalogSectionFailure(_songs.value, message, offset)
                    if (userRefresh) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (owns(album, revision)) {
                    activeReads.remove(request)
                    updateRefresh(request, if (songPages.acceptsCompletion(request, _songs.value))
                        catalog.metadataRefreshState(request) else MetadataRefreshState())
                    _songs.update { it.copy(loading = false, refreshing = false) }
                }
            }
        }
    }

    fun loadAllSongsForDownload(onResult: (CatalogLoadAllResult) -> Unit) {
        val album = activeAlbum ?: return
        val revision = routeRevision
        if (_loadingAllForDownload.value) return
        val initial = _songs.value
        if (initial.initialized && initial.nextOffset == null && initial.retryOffset == null && initial.error == null && !initial.loading) {
            val ready = initial.items.distinctBy(Song::stableKey)
            if (ready.isNotEmpty()) onResult(CatalogLoadAllResult.Complete(ready))
            return
        }
        _loadingAllForDownload.value = true
        loadAllForDownloadJob = viewModelScope.launch {
            var incompleteReason: String? = null
            var currentOffset = 0
            try {
                if (bundlePopulatesSongs) profileJob?.join()
                songsJob?.join()
                if (!owns(album, revision)) return@launch
                val afterJoin = _songs.value
                if (afterJoin.nextOffset != null || !afterJoin.initialized || afterJoin.retryOffset != null) {
                    AppNoticeCenter.post("正在加载专辑全部曲目…")
                }
                var pagesLoaded = 0
                while (pagesLoaded < MAX_CATALOG_DOWNLOAD_PAGES) {
                    currentCoroutineContext().ensureActive()
                    if (!owns(album, revision)) return@launch
                    val before = _songs.value
                    val offset = if (!before.initialized) 0 else before.retryOffset ?: before.nextOffset ?: break
                    currentOffset = offset
                    val previousCount = if (offset == 0) 0 else before.items.size
                    val request = request(album, CatalogMetadataKind.ALBUM_SONGS, offset, 30)
                    val appliedBefore = appliedVersion(request)
                    _songs.value = before.copy(loading = true, error = null)
                    activeReads.add(request)
                    val page = try {
                        catalog.getAlbumSongs(album, offset, 30, before.retryOffset == offset)
                    } finally {
                        if (owns(album, revision)) {
                            activeReads.remove(request)
                            updateRefresh(
                                request,
                                if (songPages.acceptsCompletion(request, _songs.value)) {
                                    catalog.metadataRefreshState(request)
                                } else MetadataRefreshState(),
                            )
                        }
                    }
                    if (!owns(album, revision)) return@launch
                    val appliedLocally = appliedVersion(request) == appliedBefore
                    val merged = if (appliedLocally) {
                        songPages.record(request, page, _songs.value)
                    } else {
                        _songs.value
                    }
                    val stallReason = catalogLoadAllStallReason(
                        offset = offset,
                        previousCount = previousCount,
                        page = if (appliedLocally) page else null,
                        merged = merged,
                    )
                    if (stallReason != null) {
                        incompleteReason = stallReason
                        _songs.value = catalogSectionFailure(merged, stallReason, offset)
                        break
                    }
                    val next = merged.nextOffset
                    _songs.value = merged.copy(loading = next != null)
                    pagesLoaded++
                    if (next == null) break
                }
                if (owns(album, revision) && incompleteReason == null) {
                    val finalState = _songs.value
                    if (!finalState.initialized || finalState.nextOffset != null || finalState.retryOffset != null || finalState.error != null) {
                        incompleteReason = finalState.error
                            ?: "曲目数量超过单次自动加载上限（$MAX_CATALOG_DOWNLOAD_PAGES 页），仍有未加载曲目"
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (owns(album, revision)) {
                    val message = catalogMessage(error, "专辑曲目加载失败，请重试")
                    incompleteReason = message
                    _songs.value = catalogSectionFailure(_songs.value, message, currentOffset)
                }
            } finally {
                if (owns(album, revision)) {
                    _songs.update { it.copy(loading = false, refreshing = false) }
                    _loadingAllForDownload.value = false
                }
            }
            if (!owns(album, revision)) return@launch
            val allSongs = _songs.value.items.distinctBy(Song::stableKey)
            val reason = incompleteReason
            if (reason != null) {
                onResult(CatalogLoadAllResult.Incomplete(allSongs, reason))
            } else if (allSongs.isNotEmpty()) {
                onResult(CatalogLoadAllResult.Complete(allSongs))
            } else {
                AppNoticeCenter.post("暂未获取到可下载的专辑曲目", failure = true)
            }
        }
    }

    private fun request(album: CatalogAlbum, kind: CatalogMetadataKind, offset: Int = 0, limit: Int = 0) =
        CatalogMetadataChange(album.source, kind, album.id, album.secondaryId, offset, limit)

    private fun owns(album: CatalogAlbum, revision: Long): Boolean =
        routeRevision == revision && activeAlbum?.stableKey == album.stableKey

    private fun updateRefresh(request: CatalogMetadataChange, state: MetadataRefreshState) {
        metadataStates[request.catalogRequestIdentity()] = state
        _refreshState.value = catalogRefreshSummary(metadataStates.values)
    }

    private fun appliedVersion(request: CatalogMetadataChange): Long = appliedVersions[request.catalogRequestIdentity()] ?: 0L

    private fun markApplied(request: CatalogMetadataChange) {
        appliedVersions[request.catalogRequestIdentity()] = appliedVersion(request) + 1L
    }

    private suspend fun onMetadataChanged(event: CatalogMetadataChange) {
        val album = activeAlbum ?: return
        val revision = routeRevision
        val request = event.catalogRequestIdentity()
        if (request.source != album.source || request.referenceId != album.id || request.secondaryId != album.secondaryId) return
        if (request.kind != CatalogMetadataKind.ALBUM && request.kind != CatalogMetadataKind.ALBUM_SONGS) return
        if (request.kind == CatalogMetadataKind.ALBUM_SONGS && !songPages.accepts(request) && request !in activeReads) return
        updateRefresh(request, catalog.metadataRefreshState(request))
        if (!event.contentUpdated) return
        try {
            when (request.kind) {
                CatalogMetadataKind.ALBUM -> {
                    val detail = catalog.getAlbum(album)
                    if (!owns(album, revision)) return
                    _profile.update { it.copy(album = detail.album, description = detail.description, error = null) }
                    val current = _songs.value
                    _songs.value = when {
                        songPages.accepts(request) -> songPages.replace(request, detail.songs, current)
                        bundlePopulatesSongs && request in activeReads -> songPages.record(request, detail.songs, current).copy(loading = current.loading)
                        else -> current
                    }
                    markApplied(request)
                }
                CatalogMetadataKind.ALBUM_SONGS -> {
                    val page = catalog.getAlbumSongs(album, request.offset, request.limit)
                    if (owns(album, revision)) {
                        val current = _songs.value
                        _songs.value = if (songPages.accepts(request)) songPages.replace(request, page, current)
                            else songPages.record(request, page, current).copy(loading = current.loading, refreshing = current.refreshing)
                        markApplied(request)
                    }
                }
                else -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (owns(album, revision)) updateRefresh(request,
                event.state.copy(errorMessage = catalogMessage(error, "资料暂时无法更新，请稍后重试")))
        }
    }
}

private fun catalogMessage(error: Throwable, fallback: String): String =
    (error as? CatalogLoadException)?.message ?: fallback
