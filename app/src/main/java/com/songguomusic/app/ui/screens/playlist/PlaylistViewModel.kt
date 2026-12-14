package com.songguomusic.app.ui.screens.playlist

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.download.SongDownloadRepository
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.collectionPlaybackStartIndex
import com.songguomusic.app.ui.components.AppNoticeCenter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject

internal fun mergeLocalPlaylistSongsById(
    mediaStoreSongs: List<Song>,
    completedDownloadedSongs: List<Song>,
): Map<Long, Song> = buildMap(mediaStoreSongs.size + completedDownloadedSongs.size) {
    // Completed downloaded tracks (including deterministic negative SAF IDs) come first;
    // confirmed positive MediaStore IDs always take priority and never collide with SAF IDs.
    completedDownloadedSongs.forEach { song -> put(song.id, song) }
    mediaStoreSongs.forEach { song -> put(song.id, song) }
}

internal fun observeLocalPlaylistSongs(
    catalog: Flow<List<Song>?>,
    membership: Flow<List<Long>>,
    completedDownloadedSongs: Flow<List<Song>> = kotlinx.coroutines.flow.flowOf(emptyList()),
): Flow<List<Song>> = combine(
    catalog.filterNotNull(),
    completedDownloadedSongs,
) { mediaStoreSongs, downloadedSongs ->
    mergeLocalPlaylistSongsById(mediaStoreSongs, downloadedSongs)
}.combine(membership) { byId, ids ->
    ids.mapNotNull(byId::get)
}

@HiltViewModel
class PlaylistViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    savedStateHandle: SavedStateHandle,
    private val musicRepository: MusicRepository,
    private val playlistRepository: PlaylistRepository,
    private val downloadRepository: SongDownloadRepository,
    private val playerController: PlayerController,
) : ViewModel() {

    val playlistId: Long = savedStateHandle.get<Long>("playlistId") ?: FAVORITES_PLAYLIST_ID
    internal val playback = PlaylistPlaybackBinding(playerController, "LOCAL:$playlistId")

    private val allSongs = MutableStateFlow<List<Song>?>(null)
    private var loadJob: Job? = null
    val loading = MutableStateFlow(false)
    val refreshing = MutableStateFlow(false)
    val deletingPlaylist = MutableStateFlow(false)
    val notice = MutableStateFlow<String?>(null)

    val playlist: StateFlow<PlaylistEntity?> = playlistRepository.observePlaylist(playlistId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    val favoriteIds: StateFlow<Set<Long>> = playlistRepository.favoriteIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())

    val playlists: StateFlow<List<PlaylistEntity>> = playlistRepository.playlists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    /** 曲库、已完成下载曲目（含 SAF 负哈希 ID）与 Room 成员均返回后才确定封面归属与曲序。成员变动复用已有媒体索引。 */
    val songs: StateFlow<List<Song>?> = observeLocalPlaylistSongs(
        catalog = allSongs,
        membership = playlistRepository.observeSongIds(playlistId),
        completedDownloadedSongs = downloadRepository.completedPlayableSongs,
    ).flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    init {
        viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordPlaylist(com.songguomusic.app.data.model.MusicSource.LOCAL, playlistId.toString()) }
        loadSongs()
    }

    internal fun refresh() {
        if (batchBusy.value || deletingPlaylist.value) return
        viewModelScope.launch { downloadRepository.refreshCompletedFileAvailability() }
        loadSongs(forceRefresh = true)
    }

    private fun loadSongs(forceRefresh: Boolean = false) {
        if (loadJob?.isActive == true && loading.value) return
        loadJob?.cancel()
        loading.value = true
        refreshing.value = forceRefresh
        loadJob = viewModelScope.launch {
            musicRepository.observeSongs(forceRefresh = forceRefresh).collect { result ->
                result.onSuccess { allSongs.value = it }.onFailure {
                    if (allSongs.value == null || !musicRepository.canReadSongs) allSongs.value = emptyList()
                    if (refreshing.value) AppNoticeCenter.post("本地歌单暂未刷新，请检查音乐权限后重试", failure = true)
                }
                loading.value = false
                refreshing.value = false
            }
        }
    }

    fun playAll(shuffle: Boolean? = null) {
        val list = songs.value.orEmpty()
        val index = collectionPlaybackStartIndex(list.size, playerController.playMode.value, shuffle) ?: return
        playerController.playQueue(list, index, shuffle = shuffle, source = sourceLabel(), playlistKey = playback.key)
    }

    fun playAt(list: List<Song>, index: Int) {
        if (index in list.indices) playerController.playQueue(list, index, source = sourceLabel(), playlistKey = playback.key)
    }

    private fun sourceLabel(): String =
        if (playlistId == FAVORITES_PLAYLIST_ID) "我喜欢的音乐" else playlist.value?.name ?: "歌单"

    fun removeSong(songId: Long) {
        viewModelScope.launch { playlistRepository.removeSongFromPlaylist(playlistId, songId) }
    }

    fun toggleFavorite(songId: Long) {
        viewModelScope.launch {
            runCatching { playlistRepository.toggleFavorite(songId) }
                .onSuccess { AppNoticeCenter.post("本地红心已更新") }
                .onFailure { AppNoticeCenter.postFailure("本地红心操作未完成", it) }
        }
    }

    fun addToPlaylist(targetPlaylistId: Long, songId: Long) {
        viewModelScope.launch {
            runCatching { playlistRepository.addSongToPlaylist(targetPlaylistId, songId) }
                .onSuccess { AppNoticeCenter.post("已加入本地歌单") }
                .onFailure { AppNoticeCenter.postFailure("未能加入本地歌单", it) }
        }
    }

    fun createAndAdd(name: String, songId: Long) {
        viewModelScope.launch {
            runCatching {
                val id = playlistRepository.createPlaylist(name)
                playlistRepository.addSongToPlaylist(id, songId)
            }.onSuccess { AppNoticeCenter.post("已加入《$name》") }
                .onFailure { AppNoticeCenter.postFailure("未能加入《$name》", it) }
        }
    }

    val batchBusy = MutableStateFlow(false)

    fun playNextBatch(selected: List<Song>) {
        if (batchBusy.value) return
        playerController.playNextBatch(selected)
        notice.value = "已将 ${selected.distinctBy(Song::stableKey).size} 首歌曲设为下一首"
    }

    fun addBatchToPlaylist(targetPlaylistId: Long, selected: List<Song>) = runBatch(selected, "收藏") {
        playlistRepository.addSongToPlaylist(targetPlaylistId, it.id)
    }

    fun createAndAddBatch(name: String, selected: List<Song>) {
        if (batchBusy.value || name.isBlank() || selected.isEmpty()) return
        batchBusy.value = true
        val targets = selected.distinctBy(Song::id)
        viewModelScope.launch {
            try {
                val id = playlistRepository.createPlaylist(name.trim())
                var completed = 0
                for (song in targets) { playlistRepository.addSongToPlaylist(id, song.id); completed++ }
                notice.value = "已新建歌单并收藏 $completed 首歌曲"
            } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { notice.value = "创建或收藏未全部完成，请查看目标歌单后重试" }
            finally { batchBusy.value = false }
        }
    }

    fun removeBatch(selected: List<Song>) = runBatch(selected, if (playlistId == FAVORITES_PLAYLIST_ID) "取消收藏" else "移除") {
        playlistRepository.removeSongFromPlaylist(playlistId, it.id)
    }

    private fun runBatch(selected: List<Song>, action: String, operation: suspend (Song) -> Unit) {
        if (batchBusy.value || selected.isEmpty()) return
        val targets = selected.distinctBy(Song::id)
        batchBusy.value = true
        viewModelScope.launch {
            var completed = 0
            try {
                for (song in targets) {
                    try { operation(song); completed++ }
                    catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (_: Exception) { /* Continue only independent rows; report partial completion. */ }
                }
                notice.value = if (completed == targets.size) "已$action $completed 首歌曲"
                    else "已$action $completed 首，${targets.size - completed} 首未完成"
            } finally { batchBusy.value = false }
        }
    }

    fun deletePlaylist(onDeleted: () -> Unit) {
        if (deletingPlaylist.value) return
        if (playlistId == FAVORITES_PLAYLIST_ID || playlist.value == null) {
            notice.value = "该歌单不可删除"
            return
        }
        deletingPlaylist.value = true
        viewModelScope.launch {
            val result = runCatching { playlistRepository.deletePlaylist(playlistId) }
            deletingPlaylist.value = false
            result
                .onSuccess { onDeleted() }
                .onFailure { error -> notice.value = error.message ?: "删除歌单失败" }
        }
    }

    fun clearNotice() {
        notice.value = null
    }
}
