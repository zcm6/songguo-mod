package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.ui.motion.contentArrival
import com.songguomusic.app.ui.motion.LocalSongPlayerOrigins

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.player.collectionPlaybackStartIndex
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.LocalSongDownloadRequest
import com.songguomusic.app.ui.components.NeteaseAddToPlaylistDialog
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The selected songs and their account are frozen before opening a picker or confirmation. */
internal data class NeteasePlaylistBatch(
    val songs: List<Song>,
    val accountId: String,
)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltViewModel
class NeteasePlaylistViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    savedStateHandle: SavedStateHandle,
    private val accountRepository: NeteaseAccountRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val playerController: PlayerController,
) : ViewModel() {
    private val playlistId: Long = checkNotNull(savedStateHandle["playlistId"])
    private val initialCached = accountRepository.peekCachedPlaylistSongs(playlistId)
    val playlist = MutableStateFlow<RemotePlaylist?>(initialCached?.first ?: accountRepository.cachedPlaylist(playlistId))
    val songs = MutableStateFlow<List<Song>>(initialCached?.second.orEmpty())
    private var loadRequest = 0L
    val loading = MutableStateFlow(initialCached == null)
    val refreshing = MutableStateFlow(false)
    val resolvingId = MutableStateFlow<Long?>(null)
    val notice = MutableStateFlow<String?>(null)
    val likedSongIds = accountRepository.likedSongIds
    val writablePlaylists = MutableStateFlow<List<RemotePlaylist>>(emptyList())
    val playlistsLoading = MutableStateFlow(false)
    val deletingPlaylist = MutableStateFlow(false)
    val batchBusy = MutableStateFlow(false)
    val accountId = MutableStateFlow<String?>(null)
    val accountAvatarUrl = accountRepository.session
        .map { it?.profile?.avatarUrl.orEmpty() }
        .distinctUntilChanged()

    init {
        viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordPlaylist(MusicSource.NETEASE, playlistId.toString()) }
        playlist.value = accountRepository.cachedPlaylist(playlistId)
        viewModelScope.launch {
            var previousAccount: String? = null
            var observedAccount = false
            accountRepository.observePlaylistSongs(playlistId).collectLatest { snapshot ->
                accountId.value = snapshot.accountId
                if (observedAccount && snapshot.accountId != previousAccount) {
                    ++loadRequest
                    loading.value = false
                    refreshing.value = false
                    songs.value = emptyList()
                    playlist.value = null
                    writablePlaylists.value = emptyList()
                    if (snapshot.accountId != null) load()
                }
                previousAccount = snapshot.accountId
                observedAccount = true
                snapshot.value?.let { cached ->
                    playlist.value = cached.first
                    songs.value = cached.second
                }
            }
        }
        load()
    }

    internal fun refresh() {
        if (loading.value || batchBusy.value || deletingPlaylist.value || resolvingId.value != null) return
        load(forceRefresh = true, userRefresh = true)
    }

    fun load(forceRefresh: Boolean = false, userRefresh: Boolean = false) {
        val request = ++loadRequest
        if (songs.value.isEmpty() || forceRefresh) loading.value = true
        refreshing.value = userRefresh
        viewModelScope.launch {
            val requestedAccount = accountRepository.session.first()?.profile?.userId
            try {
                accountRepository.loadPlaylistSongs(playlistId, forceRefresh)
                // observePlaylistSongs owns presentation, including a newer background result.
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request == loadRequest && accountRepository.session.first()?.profile?.userId == requestedAccount) {
                    notice.value = "网易云歌单更新暂未完成，请稍后重试"
                    if (userRefresh) AppNoticeCenter.post(notice.value.orEmpty(), failure = true)
                }
            } finally {
                if (request == loadRequest) {
                    loading.value = false
                    refreshing.value = false
                }
            }
        }
    }

    internal suspend fun warmPlaybackTransport() = accountRepository.warmPlaybackTransport()

    fun playAll(shuffle: Boolean? = null, onStarted: () -> Unit) {
        val list = songs.value
        val index = collectionPlaybackStartIndex(list.size, playerController.playMode.value, shuffle) ?: return
        play(list[index], shuffle, onStarted)
    }

    fun play(song: Song, shuffle: Boolean? = null, onStarted: () -> Unit) {
        if (resolvingId.value != null || batchBusy.value) return
        viewModelScope.launch {
            resolvingId.value = song.id
            val snapshot = songs.value
            val index = snapshot.indexOfFirst { it.stableKey == song.stableKey }
            if (index < 0) {
                notice.value = "歌单内容已更新，请重新选择歌曲"
                resolvingId.value = null
                return@launch
            }
            playerController.warmTrackForPlayback(song)
            val resolution = remoteMusicRepository.resolvePlayback(song)
            val playable = resolution.song
            if (playable == null) {
                notice.value = resolution.message ?: "这首歌暂时无法播放"
                resolvingId.value = null
                return@launch
            }
            val sourceLabel = playlist.value?.name ?: "网易云歌单"
            playerController.playOnlineQueue(
                songs = snapshot,
                startIndex = index,
                playableCurrent = playable,
                source = sourceLabel,
                playlistKey = "NETEASE:$playlistId",
                playlistArtworkUrl = playlist.value?.coverUrl,
                shuffle = shuffle,
            )
            resolution.message?.let { notice.value = it }
            resolvingId.value = null
            onStarted()
        }
    }

    fun playNext(song: Song) {
        if (batchBusy.value) return
        viewModelScope.launch {
            resolvingId.value = song.id
            playerController.warmTrackForPlayback(song)
            val resolution = remoteMusicRepository.resolvePlayback(song)
            resolution.song?.let {
                playerController.playNext(it)
                notice.value = "《${song.title}》已设为下一首"
            } ?: run { notice.value = resolution.message ?: "当前歌曲暂时无法播放" }
            resolvingId.value = null
        }
    }

    fun toggleFavorite(song: Song) {
        if (batchBusy.value) return
        val currentlyLiked = playlist.value?.favorite == true || song.id in likedSongIds.value
        val previousSongs = songs.value
        val previousPlaylist = playlist.value
        if (currentlyLiked && previousPlaylist?.favorite == true) {
            songs.value = previousSongs.filterNot { it.stableKey == song.stableKey }
            playlist.value = previousPlaylist.copy(trackCount = songs.value.size)
        }
        viewModelScope.launch {
            resolvingId.value = song.id
            runCatching { check(accountRepository.setSongLikedConfirmed(song.id, !currentlyLiked, song)) }
                .onSuccess {
                    notice.value = if (currentlyLiked) "已从网易云我喜欢移除" else "已添加到网易云我喜欢"
                    notice.value?.let { AppNoticeCenter.post(it) }
                }
                .onFailure {
                    songs.value = previousSongs
                    playlist.value = previousPlaylist
                    notice.value = it.message ?: "网易云红心操作失败"
                    if (it !is CancellationException) AppNoticeCenter.post("网易云红心操作未完成", failure = true)
                }
            resolvingId.value = null
        }
    }

    fun clearNotice() { notice.value = null }

    fun removePlaylistFromLibrary(onRemoved: () -> Unit) {
        if (deletingPlaylist.value || batchBusy.value) return
        val target = playlist.value ?: run {
            notice.value = "该网易云歌单不可管理"
            return
        }
        val action = neteasePlaylistActionKind(target.owned, target.favorite) ?: run {
            notice.value = "“我喜欢的音乐”是系统歌单，不能移除"
            return
        }
        deletingPlaylist.value = true
        viewModelScope.launch {
            val result = runCatching { accountRepository.removePlaylistFromLibrary(target.id) }
            deletingPlaylist.value = false
            result
                .onSuccess { onRemoved() }
                .onFailure { error ->
                    val actionLabel = if (action == NeteasePlaylistActionKind.DELETE) "删除" else "取消收藏"
                    notice.value = error.message ?: "${actionLabel}网易云歌单失败"
                }
        }
    }

    fun remove(song: Song, owner: String?) {
        if (owner == null || accountId.value != owner || batchBusy.value ||
            resolvingId.value != null || deletingPlaylist.value) return
        val target = playlist.value?.takeIf { it.owned && !it.favorite } ?: return
        val previousSongs = songs.value
        if (previousSongs.none { it.stableKey == song.stableKey }) return
        val remaining = previousSongs.filterNot { it.stableKey == song.stableKey }
        val optimisticPlaylist = target.copy(trackCount = remaining.size)
        resolvingId.value = song.id
        songs.value = remaining
        playlist.value = optimisticPlaylist
        viewModelScope.launch {
            try {
                accountRepository.removeSongFromPlaylist(target.id, song.id, expectedOwner = owner)
                if (accountId.value == owner) notice.value = "已从网易云歌单移除"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (accountId.value == owner) {
                    if (songs.value == remaining && playlist.value == optimisticPlaylist) {
                        songs.value = previousSongs
                        playlist.value = target
                    }
                    notice.value = error.message ?: "移除歌曲失败"
                }
            } finally {
                resolvingId.value = null
            }
        }
    }

    fun loadWritablePlaylists() {
        viewModelScope.launch {
            val requestedAccount = accountRepository.session.first()?.profile?.userId
            playlistsLoading.value = true
            try {
                val targets = accountRepository.loadPlaylists().filter(RemotePlaylist::owned)
                if (accountRepository.session.first()?.profile?.userId == requestedAccount) {
                    writablePlaylists.value = targets
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (accountRepository.session.first()?.profile?.userId == requestedAccount) {
                    notice.value = error.message ?: "网易云歌单加载失败"
                }
            } finally {
                playlistsLoading.value = false
            }
        }
    }

    fun addToPlaylist(target: RemotePlaylist, song: Song) {
        if (batchBusy.value) return
        viewModelScope.launch {
            resolvingId.value = song.id
            runCatching {
                check(if (target.favorite) accountRepository.setSongLikedConfirmed(song.id, true, song)
                else accountRepository.addSongToPlaylistConfirmed(target.id, song.id, song))
            }
                .onSuccess {
                    notice.value = "已收藏到《${target.name}》"
                    AppNoticeCenter.post("已加入《${target.name}》")
                }
                .onFailure {
                    notice.value = it.message ?: "收藏到歌单失败"
                    if (it !is CancellationException) AppNoticeCenter.post("未能加入《${target.name}》", failure = true)
                }
            resolvingId.value = null
        }
    }

    internal fun captureBatch(selected: List<Song>): NeteasePlaylistBatch? {
        if (batchBusy.value || resolvingId.value != null || deletingPlaylist.value) return null
        val owner = accountId.value ?: run {
            notice.value = "请先登录网易云音乐"
            return null
        }
        val currentKeys = songs.value.mapTo(HashSet()) { it.stableKey }
        val targets = selected.filter { it.source == MusicSource.NETEASE && it.stableKey in currentKeys }
            .distinctBy(Song::stableKey)
        if (targets.isEmpty()) return null
        return NeteasePlaylistBatch(targets.toList(), owner)
    }

    internal fun playNextBatch(target: NeteasePlaylistBatch, onCompleted: () -> Unit) {
        if (batchBusy.value || resolvingId.value != null || deletingPlaylist.value || target.songs.isEmpty()) return
        batchBusy.value = true
        viewModelScope.launch {
            val readySongs = mutableListOf<Song>()
            try {
                // Resolve in displayed order and commit once; cancellation never leaves a partial queue edit.
                for (song in target.songs) {
                    checkBatchOwner(target.accountId)
                    try {
                        val resolution = remoteMusicRepository.resolvePlayback(song)
                        checkBatchOwner(target.accountId)
                        resolution.song?.let(readySongs::add)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: BatchAccountChanged) {
                        throw error
                    } catch (_: Exception) {
                        // A failed resolution cannot prevent other selected songs from resolving.
                    }
                }
                checkBatchOwner(target.accountId)
                currentCoroutineContext().ensureActive()
                if (readySongs.isEmpty()) {
                    notice.value = "所选歌曲暂时无法播放，未加入下一首"
                    return@launch
                }
                playerController.playNextBatch(readySongs.toList())
                notice.value = if (readySongs.size == target.songs.size) {
                    "已将 ${readySongs.size} 首歌曲按原顺序设为下一首"
                } else {
                    "已按原顺序加入下一首 ${readySongs.size}/${target.songs.size} 首，其余歌曲暂时无法播放"
                }
                if (readySongs.size == target.songs.size) onCompleted()
            } catch (error: CancellationException) {
                throw error
            } catch (_: BatchAccountChanged) {
                notice.value = "账号已变化，批量操作已取消，未修改队列"
            } catch (_: Exception) {
                notice.value = "批量加入下一首未完成，请查看当前队列"
            } finally {
                batchBusy.value = false
            }
        }
    }

    internal fun addBatchToPlaylist(target: RemotePlaylist, batch: NeteasePlaylistBatch, onCompleted: () -> Unit) {
        if (!target.owned || target.id == playlistId || writablePlaylists.value.none { it.id == target.id && it.owned }) {
            notice.value = "请选择可编辑的其他网易云歌单"
            return
        }
        runBatch(batch, "收藏到《${target.name}》", onCompleted = onCompleted) { song ->
            if (target.favorite) accountRepository.setSongLiked(song.id, true, song, expectedOwner = batch.accountId)
            else accountRepository.addSongToPlaylist(target.id, song.id, song, expectedOwner = batch.accountId)
        }
    }

    internal fun removeBatch(batch: NeteasePlaylistBatch, onCompleted: () -> Unit) {
        val current = playlist.value
        if (current?.owned != true) {
            notice.value = "这个歌单不支持批量移除"
            return
        }
        val action = if (current.favorite) "取消收藏" else "从歌单移除"
        runBatch(batch, action, refreshCurrent = true, onCompleted = onCompleted) { song ->
            check(playlist.value?.let { it.id == current.id && it.owned && it.favorite == current.favorite } == true) {
                "歌单内容已变化，请重新选择"
            }
            if (current.favorite) accountRepository.setSongLiked(song.id, false, song, expectedOwner = batch.accountId)
            else accountRepository.removeSongFromPlaylist(current.id, song.id, expectedOwner = batch.accountId)
        }
    }

    private class BatchAccountChanged : IllegalStateException()

    private suspend fun checkBatchOwner(expectedAccount: String) {
        currentCoroutineContext().ensureActive()
        if (accountRepository.session.first()?.profile?.userId?.toString() != expectedAccount) {
            throw BatchAccountChanged()
        }
    }

    private fun runBatch(
        target: NeteasePlaylistBatch,
        action: String,
        refreshCurrent: Boolean = false,
        onCompleted: () -> Unit,
        operation: suspend (Song) -> Unit,
    ) {
        if (batchBusy.value || resolvingId.value != null || deletingPlaylist.value || target.songs.isEmpty()) return
        batchBusy.value = true
        viewModelScope.launch {
            var completed = 0
            var failed = 0
            var attempted = 0
            var accountChanged = false
            var refreshFailed = false
            try {
                for (song in target.songs) {
                    try {
                        checkBatchOwner(target.accountId)
                        attempted++
                        operation(song)
                        checkBatchOwner(target.accountId)
                        completed++
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: BatchAccountChanged) {
                        accountChanged = true
                        break
                    } catch (_: Exception) {
                        failed++
                    }
                }
                if (!accountChanged) {
                    try {
                        checkBatchOwner(target.accountId)
                    } catch (_: BatchAccountChanged) {
                        accountChanged = true
                    }
                }
                if (refreshCurrent && attempted > 0 && !accountChanged) {
                    try {
                        checkBatchOwner(target.accountId)
                        val (meta, tracks) = accountRepository.loadPlaylistSongs(playlistId, forceRefresh = true)
                        checkBatchOwner(target.accountId)
                        playlist.value = meta
                        songs.value = tracks
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: BatchAccountChanged) {
                        accountChanged = true
                    } catch (_: Exception) {
                        refreshFailed = true
                    }
                }
                notice.value = when {
                    accountChanged -> "账号已变化，批量操作已停止；此前确认完成 $completed 首"
                    failed == 0 -> "已将 $completed 首歌曲${action}"
                    completed == 0 -> "$failed 首歌曲的操作未能确认完成，请刷新后检查"
                    else -> "已确认${action} $completed 首，另有 $failed 首未能确认，请刷新后检查"
                } + if (refreshFailed) "；列表刷新失败，请稍后刷新" else ""
                if (completed == target.songs.size && !accountChanged) onCompleted()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                notice.value = "批量操作未完成，此前确认完成 $completed/${target.songs.size} 首"
            } finally {
                batchBusy.value = false
            }
        }
    }
}

@Composable
fun NeteasePlaylistScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: NeteasePlaylistViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val songArrival = Modifier.contentArrival(viewModel, hasContent = songs.isNotEmpty(), loading = loading && !refreshing)
    val resolvingIdState = viewModel.resolvingId.collectAsStateWithLifecycle()
    val likedSongIdsState = viewModel.likedSongIds.collectAsStateWithLifecycle()
    val anyResolving by remember(resolvingIdState) { derivedStateOf { resolvingIdState.value != null } }
    val writablePlaylists by viewModel.writablePlaylists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val deletingPlaylist by viewModel.deletingPlaylist.collectAsStateWithLifecycle()
    val batchBusyState = viewModel.batchBusy.collectAsStateWithLifecycle()
    val batchBusy by batchBusyState
    val accountId by viewModel.accountId.collectAsStateWithLifecycle()
    val accountAvatarUrl by viewModel.accountAvatarUrl.collectAsStateWithLifecycle(initialValue = "")
    val accountAvatarUri = remember(accountAvatarUrl) {
        accountAvatarUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
    }
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var addTarget by remember { mutableStateOf<Song?>(null) }
    var batchAddTarget by remember { mutableStateOf<NeteasePlaylistBatch?>(null) }
    var batchUnfavoriteTarget by remember { mutableStateOf<NeteasePlaylistBatch?>(null) }
    var showPlaylistActionConfirm by rememberSaveable { mutableStateOf(false) }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val visibleSongs = remember(songs, searchQuery) { playlistVisibleSongs(songs, searchQuery) }
    val rowKeys = remember(songs) { songCollectionRowKeys(songs) }
    val playlistAction = playlist?.let { neteasePlaylistActionKind(it.owned, it.favorite) }
    val selection = rememberPlaylistBatchSelection(songs, resetKey = "${playlist?.id}:$accountId")
    val refreshEnabled = refreshing || (!loading && !selection.active && !batchBusy && !deletingPlaylist && !anyResolving)
    val playAll = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        viewModel.playAll(onStarted = onOpenCollectionPlayer)
    }
    val shuffle = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        viewModel.playAll(shuffle = true, onStarted = onOpenCollectionPlayer)
    }
    val playerOrigins = LocalSongPlayerOrigins.current
    val downloadRequest = LocalSongDownloadRequest.current

    val hasSongs = songs.isNotEmpty()
    LaunchedEffect(viewModel, accountId, hasSongs) {
        if (!accountId.isNullOrBlank() && hasSongs) viewModel.warmPlaybackTransport()
    }

    LaunchedEffect(accountId) {
        batchAddTarget = null
        batchUnfavoriteTarget = null
    }

    val hero = playlist?.let { current ->
        RemotePlaylistHeroSpec(
            artworkUri = current.coverUrl.takeIf(String::isNotBlank)?.let(Uri::parse),
            fallbackSeed = "netease:${current.id}",
            title = current.name,
            source = MusicSource.NETEASE,
            accountAvatarUri = accountAvatarUri,
            creatorLabel = current.creatorName,
            countLabel = "${current.trackCount.takeIf { it > 0 } ?: songs.size} 首",
            favorite = current.favorite,
            canBatchRemove = current.owned,
            canRemoveFromCurrent = current.owned && !current.favorite,
        )
    }

    RemotePlaylistDetailScaffold(
        hero = hero,
        songs = songs,
        visibleSongs = visibleSongs,
        rowKeys = rowKeys,
        palette = palette,
        selection = selection,
        loading = loading,
        refreshing = refreshing,
        refreshEnabled = refreshEnabled,
        onRefresh = viewModel::refresh,
        backdropOwner = accountId,
        songArrival = songArrival,
        searchActive = searchActive,
        searchQuery = searchQuery,
        onSearchActiveChange = { searchActive = it },
        onSearchQueryChange = { searchQuery = it },
        onBack = onBack,
        overflowActions = buildList {
            add(
                PlaylistOverflowAction(
                    label = "随机播放",
                    enabled = songs.isNotEmpty() && !anyResolving && !batchBusy,
                    playback = PlaylistOverflowPlayback(
                        start = { onStarted ->
                            playerOrigins?.cancelPending()
                            viewModel.playAll(shuffle = true, onStarted = onStarted)
                        },
                        openPlayer = onOpenCollectionPlayer,
                    ),
                ),
            )
            if (downloadRequest != null) {
                add(
                    PlaylistOverflowAction(
                        label = "下载歌单",
                        enabled = songs.isNotEmpty() && !anyResolving && !batchBusy,
                        onClick = { downloadRequest(songs) },
                    ),
                )
            }
            add(
                PlaylistOverflowAction(
                    label = "刷新歌单",
                    enabled = !loading && !deletingPlaylist && !batchBusy,
                    onClick = { viewModel.load(forceRefresh = true) },
                ),
            )
            playlistAction?.let { action ->
                add(
                    PlaylistOverflowAction(
                        label = if (action == NeteasePlaylistActionKind.DELETE) "删除歌单" else "取消收藏",
                        enabled = !loading && !deletingPlaylist && !batchBusy,
                        destructive = true,
                        onClick = { showPlaylistActionConfirm = true },
                    ),
                )
            }
        },
        unavailableMessage = "歌单不可用，请确认网易云登录状态",
        canPlay = songs.isNotEmpty() && !anyResolving && !batchBusy,
        batchBarBusy = batchBusy || anyResolving,
        rowSelectionEnabled = !batchBusy,
        onPlayAll = playAll,
        onShuffle = shuffle,
        onBatchPlayNext = {
            viewModel.captureBatch(selection.selectedSongs(songs))?.let { viewModel.playNextBatch(it, selection::finish) }
        },
        onBatchCollect = {
            viewModel.captureBatch(selection.selectedSongs(songs))?.let {
                batchAddTarget = it
                viewModel.loadWritablePlaylists()
            }
        },
        onBatchRemove = {
            val currentPlaylist = playlist ?: return@RemotePlaylistDetailScaffold
            viewModel.captureBatch(selection.selectedSongs(songs))?.let {
                if (currentPlaylist.favorite) batchUnfavoriteTarget = it
                else viewModel.removeBatch(it, selection::finish)
            }
        },
        onBatchDownload = downloadRequest?.let { request ->
            {
                val picked = selection.selectedSongs(songs)
                if (picked.isNotEmpty()) {
                    request(picked)
                    selection.finish()
                }
            }
        },
        onDownloadAll = downloadRequest?.let { request -> { request(songs) } },
        isSongFavorite = remember(playlist?.favorite, likedSongIdsState) {
            val favoritePlaylist = playlist?.favorite == true
            { song: Song -> favoritePlaylist || song.id in likedSongIdsState.value }
        },
        isSongBusy = remember(resolvingIdState, batchBusyState) {
            { _: Int, song: Song -> resolvingIdState.value == song.id || batchBusyState.value }
        },
        canStartPlayback = { viewModel.resolvingId.value == null && !viewModel.batchBusy.value },
        onPlaySong = { _, song -> viewModel.play(song, onStarted = onOpenPlayer) },
        onPlayNextSong = viewModel::playNext,
        onToggleFavoriteSong = viewModel::toggleFavorite,
        onAddSongToPlaylist = { song ->
            addTarget = song
            viewModel.loadWritablePlaylists()
        },
        onRemoveSongFromCurrent = { song -> viewModel.remove(song, accountId) },
        onDownloadSong = downloadRequest?.let { request -> { song -> request(listOf(song)) } },
    )

    batchUnfavoriteTarget?.let { target ->
        LiquidGlassConfirmDialog(
            title = "批量取消收藏",
            message = "确定取消收藏选中的 ${target.songs.size} 首歌曲吗？歌曲将从“${playlist?.name.orEmpty()}”移除。",
            confirmLabel = "取消收藏",
            destructive = true,
            confirmEnabled = !batchBusy,
            glassColor = palette.accent,
            onConfirm = {
                batchUnfavoriteTarget = null
                viewModel.removeBatch(target, selection::finish)
            },
            onDismiss = { batchUnfavoriteTarget = null },
        )
    }

    batchAddTarget?.let { target ->
        NeteaseAddToPlaylistDialog(
            playlists = writablePlaylists.filter { it.id != playlist?.id },
            loading = playlistsLoading,
            onRefresh = viewModel::loadWritablePlaylists,
            onAddTo = { id ->
                writablePlaylists.firstOrNull { it.id == id }?.let {
                    viewModel.addBatchToPlaylist(it, target, selection::finish)
                }
                batchAddTarget = null
            },
            onDismiss = { batchAddTarget = null },
            song = null,
            glassColor = playbackGlassColor,
        )
    }

    addTarget?.let { target ->
        NeteaseAddToPlaylistDialog(
            playlists = writablePlaylists.filter { it.id != playlist?.id },
            loading = playlistsLoading,
            onRefresh = viewModel::loadWritablePlaylists,
            onAddTo = { id ->
                writablePlaylists.firstOrNull { it.id == id }?.let { viewModel.addToPlaylist(it, target) }
                addTarget = null
            },
            onDismiss = { addTarget = null },
            song = target,
            glassColor = playbackGlassColor,
        )
    }

    if (showPlaylistActionConfirm && playlistAction != null) {
        val targetName = playlist?.name.orEmpty()
        val deletingOwnedPlaylist = playlistAction == NeteasePlaylistActionKind.DELETE
        val actionLabel = if (deletingOwnedPlaylist) "删除" else "取消收藏"
        LiquidGlassConfirmDialog(
            title = if (deletingOwnedPlaylist) "删除歌单" else "取消收藏歌单",
            message = if (deletingOwnedPlaylist) {
                "确定删除网易云歌单“$targetName”吗？"
            } else {
                "确定取消收藏网易云歌单“$targetName”吗？"
            },
            confirmLabel = actionLabel,
            confirmEnabled = !deletingPlaylist,
            destructive = true,
            glassColor = palette.accent,
            onConfirm = {
                showPlaylistActionConfirm = false
                viewModel.removePlaylistFromLibrary(onBack)
            },
            onDismiss = { showPlaylistActionConfirm = false },
        )
    }
}
