package com.songguomusic.app.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.Color
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.isQishuiWritable
import com.songguomusic.app.data.remote.qqDirectoryId
import com.songguomusic.app.ui.components.NeteaseAddToPlaylistDialog
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.launch

internal data class PlayerPlaylistDirectory<T>(
    val owner: String?,
    val rows: List<T> = emptyList(),
    val loading: Boolean = false,
    val errorMessage: String? = null,
    val accountRevision: Int = 0,
    val picker: Any = Any(),
)

/** Retain rows across retries in this picker, and clear them immediately when its account changes. */
internal fun <T> playerPlaylistDirectory(
    owners: Flow<String?>,
    refreshes: Flow<Unit>,
    signedOutMessage: String,
    load: suspend (owner: String, forceRefresh: Boolean) -> List<T>,
): Flow<PlayerPlaylistDirectory<T>> = channelFlow {
    val picker = Any()
    var accountRead: Job? = null
    owners.distinctUntilChanged().withIndex().collect { (revision, owner) ->
        accountRead?.cancel()
        val account = PlayerPlaylistDirectory<T>(owner, accountRevision = revision, picker = picker)
        if (owner == null) {
            send(account.copy(errorMessage = signedOutMessage))
        } else {
            accountRead = launch {
                var rows = emptyList<T>()
                refreshes.map { true }.onStart { emit(false) }.collectLatest { forceRefresh ->
                    send(account.copy(rows = rows, loading = true))
                    val loaded = try {
                        load(owner, forceRefresh)
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        if (owners.first() == owner) send(account.copy(rows = rows, errorMessage = "歌单读取失败，请刷新重试"))
                        return@collectLatest
                    }
                    currentCoroutineContext().ensureActive()
                    if (owners.first() == owner) {
                        rows = loaded
                        send(account.copy(rows = rows))
                    }
                }
            }
        }
    }
}.buffer(0)

internal fun <T, K> PlayerPlaylistDirectory<T>.currentRow(current: PlayerPlaylistDirectory<T>, id: K, keyOf: (T) -> K): T? {
    if (owner == null || owner != current.owner || picker !== current.picker || accountRevision != current.accountRevision || current.loading) return null
    return current.rows.firstOrNull { keyOf(it) == id }
}

internal fun PlatformPlaylist.writableForPlayerSong(song: Song): Boolean =
    writable && source == song.source && when (source) {
        MusicSource.QISHUI -> isQishuiWritable()
        MusicSource.QQ -> qqDirectoryId(this) != null
        MusicSource.KUGOU -> owned && (favorite || platformData["listid"]?.let { it.isNotBlank() && it.all(Char::isDigit) } == true)
        MusicSource.PLUGIN -> !song.pluginId.isNullOrBlank() && platformData["pluginId"] == song.pluginId
        else -> true
    }

@Composable
internal fun PlayerCloudPlaylistDialog(song: Song, glassColor: Color, viewModel: NowPlayingViewModel, onDismiss: () -> Unit) {
    key(viewModel, song.platformRowKey()) {
        if (song.source == MusicSource.NETEASE) {
            PlayerPlaylistPicker({ viewModel.writableNeteasePlaylists(it) }) { directory, refresh, current ->
                val owner = directory.owner
                NeteaseAddToPlaylistDialog(
                    playlists = directory.rows,
                    loading = directory.loading,
                    onAddTo = { id ->
                        val target = directory.currentRow(current(), id) { it.id }
                        if (owner != null && target != null) {
                            viewModel.addNeteaseToPlaylist(target, song, owner)
                        }
                        onDismiss()
                    },
                    onRefresh = refresh,
                    allowCreate = owner != null,
                    expectedOwner = owner,
                    onDismiss = onDismiss,
                    song = song,
                    glassColor = glassColor,
                    errorMessage = directory.errorMessage,
                )
            }
        } else {
            PlayerPlaylistPicker({ viewModel.writablePlayerPlaylists(song, it) }) { directory, refresh, current ->
                val owner = directory.owner
                PlatformAddToPlaylistDialog(
                    source = song.source,
                    playlists = directory.rows,
                    loading = directory.loading,
                    onAddTo = { playlist ->
                        val target = directory.currentRow(current(), playlist.id) { it.id }
                        if (owner != null && target != null) {
                            viewModel.addPlatformToPlaylist(target, song, owner)
                        }
                        onDismiss()
                    },
                    onRefresh = refresh,
                    allowCreate = owner != null,
                    expectedOwner = owner,
                    onDismiss = onDismiss,
                    song = song,
                    glassColor = glassColor,
                    errorMessage = directory.errorMessage,
                    emptyMessage = "没有可写入的歌单",
                )
            }
        }
    }
}

@Composable
internal fun <T> PlayerPlaylistPicker(
    directory: (Flow<Unit>) -> Flow<PlayerPlaylistDirectory<T>>,
    content: @Composable (PlayerPlaylistDirectory<T>, (() -> Unit)?, () -> PlayerPlaylistDirectory<T>) -> Unit,
) {
    val refreshes = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    val states = remember { directory(refreshes) }
    val pickerScope = rememberCoroutineScope()
    val current by states.collectAsState(initial = PlayerPlaylistDirectory<T>(null, loading = true))
    val displayed = current
    // The first shell claims the menu handoff. Switching accounts retires its rendered rows and editor together.
    key(displayed.accountRevision) {
        val refresh: (() -> Unit)? = displayed.owner?.let {
            { if (pickerScope.isActive && current.accountRevision == displayed.accountRevision) refreshes.tryEmit(Unit) }
        }
        content(displayed, refresh) { if (pickerScope.isActive) current else PlayerPlaylistDirectory(null) }
    }
}
