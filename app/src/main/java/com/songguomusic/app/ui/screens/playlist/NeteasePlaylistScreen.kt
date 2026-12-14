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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.neteaseServiceId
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A picker from a previous visit to the same account must not acquire the new page's authority. */
internal class NeteasePlaylistOwner(val id: String) {
    fun isCurrent(page: NeteasePlaylistOwner?, signedInId: Long?): Boolean =
        page === this && signedInId?.toString() == id

    fun favorite(song: Song, lookup: (Long, String) -> Boolean?): Boolean? =
        song.neteaseServiceId()?.let { lookup(it, id) }
}

internal class NeteasePlaylistSelection(
    val songs: List<Song>,
    val owner: NeteasePlaylistOwner,
    val batch: Boolean,
) {
    fun isDisplayed(page: NeteasePlaylistOwner?, currentSongs: List<Song>): Boolean {
        if (owner !== page || songs.isEmpty()) return false
        if (songs.size == 1) {
            val id = songs.first().neteaseServiceId() ?: return false
            return currentSongs.any { it.neteaseServiceId() == id }
        }
        val available = currentSongs.mapNotNullTo(HashSet(), Song::neteaseServiceId)
        return songs.all { it.neteaseServiceId()?.let(available::contains) == true }
    }
}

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
    internal val playback = PlaylistPlaybackBinding(playerController, "NETEASE:$playlistId")
    private val initialCached = accountRepository.peekCachedPlaylistSongs(playlistId)
    val playlist = MutableStateFlow<RemotePlaylist?>(initialCached?.first ?: accountRepository.cachedPlaylist(playlistId))
    val songs = MutableStateFlow<List<Song>>(initialCached?.second.orEmpty())
    private var loadRequest = 0L
    private var writableRequest = 0L
    private var pendingPlayback: Job? = null
    val loading = MutableStateFlow(initialCached == null)
    val refreshing = MutableStateFlow(false)
    val resolvingId = MutableStateFlow<Long?>(null)
    val notice = MutableStateFlow<String?>(null)
    internal val favoriteRevision = accountRepository.favoriteRevision
    val writablePlaylists = MutableStateFlow<List<RemotePlaylist>>(emptyList())
    val playlistsLoading = MutableStateFlow(false)
    val playlistsError = MutableStateFlow<String?>(null)
    val deletingPlaylist = MutableStateFlow(false)
    val batchBusy = MutableStateFlow(false)
    internal val pageOwner = MutableStateFlow<NeteasePlaylistOwner?>(null)
    val accountAvatarUrl = accountRepository.session
        .map { it?.profile?.avatarUrl.orEmpty() }
        .distinctUntilChanged()

    init {
        viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordPlaylist(MusicSource.NETEASE, playlistId.toString()) }
        playlist.value = accountRepository.cachedPlaylist(playlistId)
        viewModelScope.launch {
            var observedAccount = false
            accountRepository.observePlaylistSongs(playlistId).collectLatest { snapshot ->
                if (!observedAccount || snapshot.accountId != pageOwner.value?.id) {
                    val switched = observedAccount
                    observedAccount = true
                    pageOwner.value = snapshot.accountId?.let(::NeteasePlaylistOwner)
                    if (snapshot.value == null) {
                        songs.value = emptyList()
                        playlist.value = null
                    }
                    if (switched) {
                        cancelPendingPlayback()
                        ++loadRequest
                        ++writableRequest
                        loading.value = false
                        refreshing.value = false
                        writablePlaylists.value = emptyList()
                        playlistsLoading.value = false
                        playlistsError.value = null
                        notice.value = null
                        if (snapshot.accountId != null) load()
                    }
                }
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
        play(index, list[index], shuffle, onStarted)
    }

    internal fun cancelPendingPlayback() { pendingPlayback?.cancel() }

    fun play(index: Int, song: Song, shuffle: Boolean? = null, onStarted: () -> Unit) {
        if (resolvingId.value != null || batchBusy.value) return
        val snapshot = songs.value
        if (snapshot.getOrNull(index)?.stableKey != song.stableKey) {
            notice.value = "歌单内容已更新，请重新选择歌曲"
            return
        }
        val owner = pageOwner.value
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        fun isCurrent() = pageOwner.value === owner && songs.value == snapshot &&
            playerController.isHistoryPlaybackGuardCurrent(playerGuard)
        pendingPlayback = viewModelScope.launch {
            resolvingId.value = song.id
            try {
                val session = accountRepository.session.first()
                if (session?.profile?.userId?.toString() != owner?.id || !isCurrent()) return@launch
                playerController.warmTrackForPlayback(song)
                val resolution = remoteMusicRepository.resolvePlayback(song)
                val currentSession = accountRepository.session.first()
                currentCoroutineContext().ensureActive()
                if (currentSession?.profile?.userId?.toString() != owner?.id || currentSession?.cookie != session?.cookie ||
                    !isCurrent() || resolution.externalStarted) return@launch
                val playable = resolution.song
                if (playable == null) {
                    notice.value = resolution.message ?: "这首歌暂时无法播放"
                    return@launch
                }
                val currentPlaylist = playlist.value
                val started = playerController.playOnlineQueue(
                    songs = snapshot, startIndex = index, playableCurrent = playable,
                    source = currentPlaylist?.name ?: "网易云歌单", playlistKey = playback.key,
                    playlistArtworkUrl = currentPlaylist?.coverUrl, shuffle = shuffle,
                )
                if (started) {
                    resolution.message?.let { notice.value = it }
                    onStarted()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (isCurrent()) notice.value = error.message ?: "这首歌暂时无法播放"
            } finally {
                if (resolvingId.value == song.id) resolvingId.value = null
            }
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

    internal fun favorite(song: Song, owner: NeteasePlaylistOwner?): Boolean? =
        owner?.takeIf { it === pageOwner.value }?.favorite(song, accountRepository::cachedLiked)

    internal suspend fun refreshFavoriteState(owner: NeteasePlaylistOwner) {
        if (!isCurrent(owner)) return
        try {
            accountRepository.refreshLikedSongs()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The last confirmed values for the displayed account remain available offline.
        }
    }

    internal fun toggleFavorite(song: Song, displayedOwner: NeteasePlaylistOwner?) {
        writeSong(song, displayedOwner, "网易云红心操作未完成") { id, owner ->
            accountRepository.restoreLikedSongs()
            val liked = accountRepository.cachedLiked(id, owner.id) ?: run {
                checkOwner(owner)
                accountRepository.refreshLikedSongs(forceRefresh = true)
                accountRepository.cachedLiked(id, owner.id)
            } ?: error("未能确认这首歌的红心状态，请重试")
            checkOwner(owner)
            check(songs.value.any { it.neteaseServiceId() == id }) { "歌单内容已更新，请重新选择歌曲" }
            check(accountRepository.setSongLikedConfirmed(id, !liked, song, expectedOwner = owner.id)) {
                "网易云未确认红心操作"
            }
            if (liked) "已从网易云我喜欢移除" else "已添加到网易云我喜欢"
        }
    }

    private fun writeSong(
        song: Song,
        owner: NeteasePlaylistOwner?,
        failureMessage: String,
        write: suspend (Long, NeteasePlaylistOwner) -> String,
    ) {
        if (owner == null || pageOwner.value !== owner || batchBusy.value || resolvingId.value != null || deletingPlaylist.value) return
        val id = song.neteaseServiceId() ?: return
        if (songs.value.none { it.neteaseServiceId() == id }) return
        resolvingId.value = song.id
        viewModelScope.launch {
            try {
                if (!isCurrent(owner) || songs.value.none { it.neteaseServiceId() == id }) return@launch
                val message = write(id, owner)
                if (isCurrent(owner)) {
                    notice.value = message
                    AppNoticeCenter.post(message)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(owner)) {
                    val message = error.message ?: failureMessage
                    notice.value = message
                    AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (resolvingId.value == song.id) resolvingId.value = null
            }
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

    internal fun remove(song: Song, owner: NeteasePlaylistOwner?) {
        if (owner == null || pageOwner.value !== owner || batchBusy.value ||
            resolvingId.value != null || deletingPlaylist.value) return
        val target = playlist.value?.takeIf { it.owned && !it.favorite } ?: return
        val id = song.neteaseServiceId() ?: return
        val previousSongs = songs.value
        val remaining = previousSongs.filterNot { it.neteaseServiceId() == id }
        if (remaining.size == previousSongs.size) return
        val optimisticPlaylist = target.copy(trackCount = remaining.size)
        resolvingId.value = song.id
        songs.value = remaining
        playlist.value = optimisticPlaylist
        viewModelScope.launch {
            try {
                if (!isCurrent(owner)) return@launch
                accountRepository.removeSongFromPlaylist(target.id, id, expectedOwner = owner.id)
                if (isCurrent(owner)) notice.value = "已从网易云歌单移除"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(owner)) {
                    if (songs.value === remaining && playlist.value === optimisticPlaylist) {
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

    internal fun loadWritablePlaylists(owner: NeteasePlaylistOwner, forceRefresh: Boolean = false) {
        if (pageOwner.value !== owner) return
        val request = ++writableRequest
        playlistsLoading.value = true
        playlistsError.value = null
        viewModelScope.launch {
            try {
                if (!isCurrent(owner) || request != writableRequest) return@launch
                val targets = accountRepository.loadPlaylists(forceRefresh = forceRefresh, allowStaleOnFailure = false)
                    .filter { it.owned && it.id != playlistId }
                if (isCurrent(owner) && request == writableRequest) writablePlaylists.value = targets
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(owner) && request == writableRequest) playlistsError.value = error.message ?: "网易云歌单加载失败"
            } finally {
                if (request == writableRequest) playlistsLoading.value = false
            }
        }
    }

    internal fun closeWritablePlaylists(owner: NeteasePlaylistOwner) {
        if (pageOwner.value !== owner) return
        ++writableRequest
        playlistsLoading.value = false
        playlistsError.value = null
    }

    private suspend fun collectSong(target: RemotePlaylist, song: Song, id: Long, owner: NeteasePlaylistOwner) {
        check(target.owned && target.id != playlistId && target in writablePlaylists.value) { "请选择可编辑的其他网易云歌单" }
        val confirmed = if (target.favorite) accountRepository.setSongLikedConfirmed(id, true, song, expectedOwner = owner.id)
        else accountRepository.addSongToPlaylistConfirmed(target.id, id, song, expectedOwner = owner.id)
        check(confirmed) { "网易云未确认收藏到歌单" }
    }

    internal fun addToPlaylist(target: RemotePlaylist, song: Song, owner: NeteasePlaylistOwner) {
        writeSong(song, owner, "未能加入《${target.name}》") { id, current ->
            collectSong(target, song, id, current)
            "已收藏到《${target.name}》"
        }
    }

    internal fun captureSelection(selected: List<Song>, owner: NeteasePlaylistOwner?, batch: Boolean = true): NeteasePlaylistSelection? {
        if (owner == null || batchBusy.value || resolvingId.value != null || deletingPlaylist.value) return null
        val selection = NeteasePlaylistSelection(selected.distinctBy(Song::neteaseServiceId), owner, batch)
        return selection.takeIf { it.isDisplayed(pageOwner.value, songs.value) }
    }

    internal fun playNextBatch(target: NeteasePlaylistSelection, onCompleted: () -> Unit) {
        if (batchBusy.value || resolvingId.value != null || deletingPlaylist.value || target.songs.isEmpty()) return
        batchBusy.value = true
        viewModelScope.launch {
            val readySongs = mutableListOf<Song>()
            try {
                // Resolve in displayed order and commit once; cancellation never leaves a partial queue edit.
                for (song in target.songs) {
                    checkOwner(target.owner)
                    try {
                        val resolution = remoteMusicRepository.resolvePlayback(song)
                        checkOwner(target.owner)
                        resolution.song?.let(readySongs::add)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: BatchAccountChanged) {
                        throw error
                    } catch (_: Exception) {
                        // A failed resolution cannot prevent other selected songs from resolving.
                    }
                }
                checkOwner(target.owner)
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

    internal fun addBatchToPlaylist(target: RemotePlaylist, batch: NeteasePlaylistSelection, onCompleted: () -> Unit) {
        runBatch(batch, "收藏到《${target.name}》", onCompleted = onCompleted) { song, id ->
            collectSong(target, song, id, batch.owner)
        }
    }

    internal fun removeBatch(batch: NeteasePlaylistSelection, onCompleted: () -> Unit) {
        if (pageOwner.value !== batch.owner) return
        val current = playlist.value
        if (current?.owned != true) {
            notice.value = "这个歌单不支持批量移除"
            return
        }
        val action = if (current.favorite) "取消收藏" else "从歌单移除"
        runBatch(batch, action, refreshCurrent = true, onCompleted = onCompleted) { song, id ->
            check(playlist.value?.let { it.id == current.id && it.owned && it.favorite == current.favorite } == true) {
                "歌单内容已变化，请重新选择"
            }
            if (current.favorite) {
                check(accountRepository.setSongLikedConfirmed(id, false, song, expectedOwner = batch.owner.id)) { "网易云未确认取消收藏" }
            } else accountRepository.removeSongFromPlaylist(current.id, id, expectedOwner = batch.owner.id)
        }
    }

    private class BatchAccountChanged : IllegalStateException()

    private suspend fun isCurrent(owner: NeteasePlaylistOwner): Boolean {
        val signedInId = accountRepository.session.first()?.profile?.userId
        return owner.isCurrent(pageOwner.value, signedInId)
    }

    private suspend fun checkOwner(owner: NeteasePlaylistOwner) {
        currentCoroutineContext().ensureActive()
        if (!isCurrent(owner)) throw BatchAccountChanged()
    }

    private fun runBatch(
        target: NeteasePlaylistSelection,
        action: String,
        refreshCurrent: Boolean = false,
        onCompleted: () -> Unit,
        operation: suspend (Song, Long) -> Unit,
    ) {
        if (batchBusy.value || resolvingId.value != null || deletingPlaylist.value || !target.isDisplayed(pageOwner.value, songs.value)) return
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
                        checkOwner(target.owner)
                        attempted++
                        operation(song, checkNotNull(song.neteaseServiceId()) { "缺少有效的网易云歌曲 ID" })
                        checkOwner(target.owner)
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
                        checkOwner(target.owner)
                    } catch (_: BatchAccountChanged) {
                        accountChanged = true
                    }
                }
                if (refreshCurrent && attempted > 0 && !accountChanged) {
                    try {
                        checkOwner(target.owner)
                        val (meta, tracks) = accountRepository.loadPlaylistSongs(playlistId, forceRefresh = true)
                        checkOwner(target.owner)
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
                if (accountChanged || !isCurrent(target.owner)) return@launch
                notice.value = when {
                    failed == 0 -> "已将 $completed 首歌曲${action}"
                    completed == 0 -> "$failed 首歌曲的操作未能确认完成，请刷新后检查"
                    else -> "已确认${action} $completed 首，另有 $failed 首未能确认，请刷新后检查"
                } + if (refreshFailed) "；列表刷新失败，请稍后刷新" else ""
                if (completed == target.songs.size) onCompleted()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (isCurrent(target.owner)) notice.value = "批量操作未完成，此前确认完成 $completed/${target.songs.size} 首"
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
    LifecycleResumeEffect(viewModel) {
        onPauseOrDispose { viewModel.cancelPendingPlayback() }
    }
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val songArrival = Modifier.contentArrival(viewModel, hasContent = songs.isNotEmpty(), loading = loading && !refreshing)
    val resolvingIdState = viewModel.resolvingId.collectAsStateWithLifecycle()
    val favoriteRevisionState = viewModel.favoriteRevision.collectAsStateWithLifecycle()
    val anyResolving by remember(resolvingIdState) { derivedStateOf { resolvingIdState.value != null } }
    val writablePlaylists by viewModel.writablePlaylists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val playlistsError by viewModel.playlistsError.collectAsStateWithLifecycle()
    val deletingPlaylist by viewModel.deletingPlaylist.collectAsStateWithLifecycle()
    val batchBusyState = viewModel.batchBusy.collectAsStateWithLifecycle()
    val batchBusy by batchBusyState
    val owner = viewModel.pageOwner.collectAsStateWithLifecycle().value
    val accountId = owner?.id
    val accountAvatarUrl by viewModel.accountAvatarUrl.collectAsStateWithLifecycle(initialValue = "")
    val accountAvatarUri = remember(accountAvatarUrl) {
        accountAvatarUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
    }
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var addTarget by remember(owner) { mutableStateOf<NeteasePlaylistSelection?>(null) }
    var batchUnfavoriteTarget by remember(owner) { mutableStateOf<NeteasePlaylistSelection?>(null) }
    fun openPicker(selected: List<Song>, batch: Boolean) {
        val picked = viewModel.captureSelection(selected, owner, batch) ?: return
        addTarget = picked
        viewModel.loadWritablePlaylists(picked.owner)
    }
    var showPlaylistActionConfirm by rememberSaveable { mutableStateOf(false) }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val visibleSongs = remember(songs, searchQuery) { playlistVisibleSongs(songs, searchQuery) }
    val rowKeys = remember(songs) { songCollectionRowKeys(songs) }
    val playlistAction = playlist?.let { neteasePlaylistActionKind(it.owned, it.favorite) }
    val selection = rememberPlaylistBatchSelection(songs, resetKey = owner)
    val refreshEnabled = refreshing || (!loading && !selection.active && !batchBusy && !deletingPlaylist && !anyResolving)
    val playAll = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        viewModel.playAll(onStarted = {})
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

    LaunchedEffect(viewModel, owner) {
        if (owner != null) viewModel.refreshFavoriteState(owner)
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
        playback = viewModel.playback,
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
            viewModel.captureSelection(selection.selectedSongs(songs), owner)?.let { viewModel.playNextBatch(it, selection::finish) }
        },
        onBatchCollect = { openPicker(selection.selectedSongs(songs), batch = true) },
        onBatchRemove = {
            val currentPlaylist = playlist ?: return@RemotePlaylistDetailScaffold
            viewModel.captureSelection(selection.selectedSongs(songs), owner)?.let {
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
        isSongFavorite = remember(viewModel, owner, favoriteRevisionState) {
            { song: Song ->
                favoriteRevisionState.value
                viewModel.favorite(song, owner)
            }
        },
        isSongBusy = remember(resolvingIdState, batchBusyState) {
            { _: Int, song: Song -> resolvingIdState.value == song.id || batchBusyState.value }
        },
        canStartPlayback = { viewModel.resolvingId.value == null && !viewModel.batchBusy.value },
        onPlaySong = { index, song -> viewModel.play(index, song, onStarted = onOpenPlayer) },
        onPlayNextSong = viewModel::playNext,
        onToggleFavoriteSong = { song -> viewModel.toggleFavorite(song, owner) },
        onAddSongToPlaylist = { song -> openPicker(listOf(song), batch = false) },
        onRemoveSongFromCurrent = { song -> viewModel.remove(song, owner) },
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
                if (batchUnfavoriteTarget === target) {
                    batchUnfavoriteTarget = null
                    viewModel.removeBatch(target, selection::finish)
                }
            },
            onDismiss = { batchUnfavoriteTarget = null },
        )
    }

    addTarget?.let { picked ->
        val singleSong = picked.songs.first().takeUnless { picked.batch }
        fun closePicker() {
            if (addTarget === picked) {
                addTarget = null
                viewModel.closeWritablePlaylists(picked.owner)
            }
        }
        NeteaseAddToPlaylistDialog(
            playlists = writablePlaylists,
            loading = playlistsLoading,
            errorMessage = playlistsError,
            onRefresh = { if (addTarget === picked) viewModel.loadWritablePlaylists(picked.owner, forceRefresh = true) },
            onAddTo = { id ->
                if (addTarget === picked) {
                    val target = writablePlaylists.firstOrNull { it.id == id }
                    closePicker()
                    if (target != null) {
                        if (singleSong != null) viewModel.addToPlaylist(target, singleSong, picked.owner)
                        else viewModel.addBatchToPlaylist(target, picked, selection::finish)
                    }
                }
            },
            onDismiss = ::closePicker,
            song = singleSong,
            expectedOwner = picked.owner.id,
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
