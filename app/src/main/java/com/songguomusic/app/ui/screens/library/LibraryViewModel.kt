package com.songguomusic.app.ui.screens.library

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.local.LocalScanSettings
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.LibraryHistoryRepository
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.collectionPlaybackStartIndex
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val LOCAL_CATALOG_KEY = "localCatalogKey"

internal data class LocalLibraryState(
    val permissionGranted: Boolean,
    val content: LocalLibraryContent? = null,
    val loading: Boolean = false,
    val readFailed: Boolean = false,
)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val playlistRepository: PlaylistRepository,
    private val libraryHistory: LibraryHistoryRepository,
    private val playerController: PlayerController,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    internal val catalogKey = savedStateHandle.get<String>(LOCAL_CATALOG_KEY)
    internal val isAlbumDetail = isLocalAlbumKey(catalogKey)
    private val _state = MutableStateFlow(LocalLibraryState(musicRepository.canReadSongs))
    internal val state: StateFlow<LocalLibraryState> = _state
    private var scanJob: Job? = null
    private var hasResumed = false
    val favoriteIds: StateFlow<Set<Long>> = playlistRepository.favoriteIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptySet())
    val playlists: StateFlow<List<PlaylistEntity>> = playlistRepository.playlists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    init {
        if (catalogKey == null) viewModelScope.launch { recordVisit(null) }
        checkAccess()
    }

    internal suspend fun readScanSettings() = musicRepository.readScanSettings()
    internal suspend fun loadScanFolders() = musicRepository.loadScanFolders()
    internal suspend fun saveScanSettings(settings: LocalScanSettings) = musicRepository.saveScanSettings(settings)

    fun refresh() = checkAccess(forceRefresh = true)

    fun onPermissionResult(granted: Boolean) = checkAccess(forceRefresh = granted)

    fun onResume() {
        // The entry starts its first scan during navigation, before it reaches RESUMED.
        if (hasResumed || _state.value.readFailed || _state.value.permissionGranted != musicRepository.canReadSongs) {
            checkAccess()
        }
        hasResumed = true
    }

    private fun checkAccess(forceRefresh: Boolean = false) {
        if (!musicRepository.canReadSongs) {
            scanJob?.cancel()
            scanJob = null
            _state.value = LocalLibraryState(permissionGranted = false)
            return
        }
        val regainedAccess = !_state.value.permissionGranted
        if (scanJob?.isActive == true && _state.value.loading && !forceRefresh) return
        scanJob?.cancel()
        _state.update { it.copy(permissionGranted = true, loading = true, readFailed = false) }
        scanJob = viewModelScope.launch {
            musicRepository.observeSongs(forceRefresh = forceRefresh || regainedAccess).collectLatest { result ->
                try {
                    val songs = result.getOrThrow()
                    val content = withContext(Dispatchers.Default) { localLibraryContent(songs, catalogKey) }
                    if (musicRepository.canReadSongs) {
                        _state.update { it.copy(permissionGranted = true, content = content, loading = false, readFailed = false) }
                        if (catalogKey != null) recordVisit(content)
                    } else {
                        _state.value = LocalLibraryState(permissionGranted = false)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (musicRepository.canReadSongs) _state.update { it.copy(loading = false, readFailed = true) }
                    else _state.value = LocalLibraryState(permissionGranted = false)
                }
            }
        }
    }

    private suspend fun recordVisit(content: LocalLibraryContent?) {
        if (savedStateHandle.get<Boolean>("localVisitRecorded") == true) return
        try {
            when {
                catalogKey == null -> libraryHistory.recordPlaylist(MusicSource.LOCAL, "library")
                content?.album != null -> libraryHistory.recordAlbum(content.album)
                content?.artist != null -> libraryHistory.recordArtist(content.artist)
                else -> return
            }
            savedStateHandle["localVisitRecorded"] = true
        } catch (_: IOException) {
            // A temporarily unavailable history store must not hide a readable MediaStore page.
        }
    }

    fun play(songs: List<Song>, startIndex: Int, source: String = "音乐库") {
        playerController.playQueue(songs, startIndex, source = source)
    }

    fun playAll(songs: List<Song>, source: String) {
        val startIndex = collectionPlaybackStartIndex(songs.size, playerController.playMode.value) ?: return
        play(songs, startIndex, source)
    }

    fun playNext(song: Song) = playerController.playNext(song)

    fun toggleFavorite(songId: Long) {
        viewModelScope.launch { playlistRepository.toggleFavorite(songId) }
    }

    fun addToPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch { playlistRepository.addSongToPlaylist(playlistId, songId) }
    }

    fun createAndAdd(name: String, songId: Long) {
        viewModelScope.launch {
            val id = playlistRepository.createPlaylist(name)
            playlistRepository.addSongToPlaylist(id, songId)
        }
    }
}
