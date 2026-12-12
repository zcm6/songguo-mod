package com.songguomusic.app.ui.components

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.R
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import com.songguomusic.app.ui.theme.SongText as Text

/** Local playlist writes remain in the caller; shares the cloud picker and creation material. */
@Composable
fun AddToPlaylistDialog(
    playlists: List<PlaylistEntity>,
    onAddTo: (Long) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onDismiss: () -> Unit,
    song: Song? = null,
    glassColor: Color = LocalLiquidGlassColor.current,
) {
    var showCreate by rememberSaveable(song?.stableKey) { mutableStateOf(false) }
    var newName by rememberSaveable(song?.stableKey) { mutableStateOf("") }
        val items = buildList {
            add(PlaylistPickerItem("local:favorites", stringResource(R.string.my_favorites), "固定歌单",
                leadingKind = PlaylistPickerLeadingKind.FAVORITE))
            playlists.filter { it.id != FAVORITES_PLAYLIST_ID }.forEach {
                add(PlaylistPickerItem("local:${it.id}", it.name, "本地歌单", fallbackSeed = it.id))
            }
        }
        LiquidGlassPlaylistPickerDialog(
            title = stringResource(R.string.add_to_playlist), song = song, glassColor = glassColor, items = items,
            onCreate = { showCreate = true },
            editorTitle = "新建本地歌单", onEditorBack = { showCreate = false },
            editor = if (showCreate) ({
                PlaylistCreationForm(newName, { newName = it }, { showCreate = false },
                    onSubmit = glassCommittedAction {
                        if (newName.isNotBlank()) { onCreateAndAdd(newName.trim()); newName = "" }
                    }, backDismisses = false)
            }) else null,
            onItemClick = { item ->
                if (item.key == "local:favorites") onAddTo(FAVORITES_PLAYLIST_ID)
                else item.key.substringAfter("local:").toLongOrNull()?.let(onAddTo)
            },
            onDismiss = onDismiss,
        )
}

/** Kept for existing callers and stable local artwork fallbacks. */
fun playlistGradient(seed: Long): androidx.compose.ui.graphics.Brush {
    val h = ((seed * 31) and 0x7FFFFFFF) % 360
    val c1 = Color.hsv(h.toFloat(), 0.55f, 0.55f)
    val c2 = Color.hsv(((h + 50) % 360).toFloat(), 0.6f, 0.30f)
    return androidx.compose.ui.graphics.Brush.linearGradient(listOf(c1, c2))
}

@Composable
fun NeteaseAddToPlaylistDialog(
    playlists: List<RemotePlaylist>,
    loading: Boolean = false,
    onAddTo: (Long) -> Unit,
    onDismiss: () -> Unit,
    song: Song? = null,
    glassColor: Color = LocalLiquidGlassColor.current,
    onRefresh: (() -> Unit)? = null,
    errorMessage: String? = null,
    allowCreate: Boolean = true,
    expectedOwner: String? = null,
) {
    val songKey = song?.platformRowKey()
    val actionsActive = remember(songKey, expectedOwner) { mutableStateOf(true) }
    var creating by key(songKey, expectedOwner) { rememberSaveable { mutableStateOf(false) } }
    var draftName by key(songKey, expectedOwner) { rememberSaveable { mutableStateOf("") } }
    var editorBusy by remember(songKey, expectedOwner) { mutableStateOf(false) }
    val candidates = playlists.filter(RemotePlaylist::owned)
    val currentCandidates by rememberUpdatedState(candidates)
    val items = candidates.map { playlist ->
        PlaylistPickerItem(
            key = "netease:${playlist.id}",
            title = playlist.name,
            subtitle = "${playlist.trackCount} 首",
            artworkUri = playlist.coverUrl.takeIf(String::isNotBlank)?.let(Uri::parse),
            fallbackSeed = "netease:${playlist.id}",
        )
    }

    LiquidGlassPlaylistPickerDialog(
        title = "收藏到歌单",
        sourceMark = {
            CatalogCollectionSourceMark(MusicSource.NETEASE, Modifier.testTag("collect_playlist_source_mark"))
            PlaylistRefreshError(errorMessage, items.isNotEmpty(), loading)
        },
        song = song,
        glassColor = glassColor,
        items = items,
        loading = loading,
        emptyMessage = errorMessage ?: "没有可编辑的云端歌单",
        onItemClick = { item ->
            if (actionsActive.value) {
                val id = item.key.substringAfter("netease:").toLongOrNull()
                val match = currentCandidates.firstOrNull { it.id == id }
                if (match != null) onAddTo(match.id) else onDismiss()
            }
        },
        onDismiss = onDismiss,
        editorTitle = "新建歌单", editorBusy = editorBusy,
        onEditorBack = { if (!editorBusy) { creating = false; onRefresh?.invoke() } },
        editor = if (creating && allowCreate && song != null && !expectedOwner.isNullOrBlank()) ({
            CloudPlaylistCreationEditor(song, draftName, { draftName = it }, onBack = { creating = false; onRefresh?.invoke() },
                onComplete = {
                    if (actionsActive.value) {
                        onRefresh?.invoke()
                        onDismiss()
                    }
                },
                onBusyChange = { editorBusy = it }, expectedOwner = expectedOwner)
        }) else null,
        onCreate = if (allowCreate && !expectedOwner.isNullOrBlank() && song?.source == MusicSource.NETEASE) ({ creating = true }) else null,
        onRefresh = onRefresh,
    )
    RetirePlaylistActionsOnDispose(actionsActive)
}

@Composable
private fun RetirePlaylistActionsOnDispose(active: MutableState<Boolean>) {
    // The glass frame delivers pending actions on disposal. This trailing effect retires its owner first.
    DisposableEffect(active) { onDispose { active.value = false } }
}

@Composable
private fun PlaylistRefreshError(message: String?, hasRows: Boolean, loading: Boolean) {
    if (message == null || !hasRows || loading) return
    Text("刷新失败", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error,
        maxLines = 1, modifier = Modifier.padding(start = 4.dp).semantics {
            contentDescription = message
            liveRegion = LiveRegionMode.Polite
        })
}

@Composable
fun PlatformAddToPlaylistDialog(
    source: MusicSource,
    playlists: List<PlatformPlaylist>,
    loading: Boolean,
    onAddTo: (PlatformPlaylist) -> Unit,
    onRefresh: (() -> Unit)?,
    onDismiss: () -> Unit,
    song: Song? = null,
    glassColor: Color = LocalLiquidGlassColor.current,
    creationViewModel: CloudPlaylistCreationViewModel = hiltViewModel(),
    errorMessage: String? = null,
    emptyMessage: String = "没有可写入的歌单，请确认账号已登录并刷新",
    allowCreate: Boolean = true,
    expectedOwner: String? = null,
) {
    val pluginAccess by creationViewModel.pluginAccess.collectAsStateWithLifecycle()
    val songKey = song?.platformRowKey()
    val actionsActive = remember(songKey, expectedOwner) { mutableStateOf(true) }
    var creating by key(songKey, expectedOwner) { rememberSaveable { mutableStateOf(false) } }
    var draftName by key(songKey, expectedOwner) { rememberSaveable { mutableStateOf("") } }
    var editorBusy by remember(songKey, expectedOwner) { mutableStateOf(false) }
    val candidates = playlists.filter { playlist ->
        playlist.writable && playlist.source == source && (source != MusicSource.PLUGIN ||
            playlist.platformData["pluginId"]?.let { pluginId ->
                pluginAccess[pluginId]?.scope == playlist.platformData["pluginScope"] &&
                    (song == null || song.pluginId == pluginId)
            } == true)
    }
    val currentCandidates by rememberUpdatedState(candidates)
    val items = candidates.map { playlist ->
        val artworkUri = playlist.artworkUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
        PlaylistPickerItem(
            key = "${playlist.source.name}:${playlist.id}",
            title = playlist.name,
            subtitle = if (playlist.trackCount >= 0) "${playlist.trackCount} 首" else "",
            artworkUri = artworkUri,
            fallbackSeed = "${playlist.source.name}:${playlist.id}",
            source = playlist.source,
            leadingKind = if (artworkUri == null) {
                PlaylistPickerLeadingKind.PLATFORM
            } else {
                PlaylistPickerLeadingKind.ARTWORK
            },
        )
    }

    val pluginId = song?.pluginId ?: candidates.firstOrNull()?.platformData?.get("pluginId")
    val pluginLabel = song?.platformData?.get("pluginName")
        ?: candidates.firstOrNull()?.platformData?.get("pluginName")
    val sourceSelection = musicSourceMarkSelection(source, pluginId)
    val sourceLabel = pluginLabel?.takeIf { source == MusicSource.PLUGIN && it.isNotBlank() } ?: source.displayName
    LiquidGlassPlaylistPickerDialog(
        title = "收藏到歌单",
        sourceMark = {
            CatalogCollectionSourceMark(source, Modifier.testTag("collect_playlist_source_mark"), sourceSelection, sourceLabel)
            PlaylistRefreshError(errorMessage, items.isNotEmpty(), loading)
        },
        song = song,
        glassColor = glassColor,
        items = items,
        loading = loading,
        emptyMessage = errorMessage ?: emptyMessage,
        onRefresh = onRefresh,
        onItemClick = { selected ->
            if (actionsActive.value) {
                val match = currentCandidates.firstOrNull { "${it.source.name}:${it.id}" == selected.key }
                if (match != null) onAddTo(match) else onDismiss()
            }
        },
        onDismiss = onDismiss,
        editorTitle = "新建歌单", editorBusy = editorBusy,
        onEditorBack = { if (!editorBusy) { creating = false; onRefresh?.invoke() } },
        editor = if (creating && allowCreate && song != null && !expectedOwner.isNullOrBlank()) ({
            CloudPlaylistCreationEditor(song, draftName, { draftName = it }, onBack = { creating = false; onRefresh?.invoke() },
                onComplete = {
                    if (actionsActive.value) {
                        onRefresh?.invoke()
                        onDismiss()
                    }
                },
                onBusyChange = { editorBusy = it }, expectedOwner = expectedOwner)
        }) else null,
        onCreate = if (allowCreate && !expectedOwner.isNullOrBlank() && song != null && song.source == source && canCreateCloudPlaylist(source) &&
            (source != MusicSource.PLUGIN || song.pluginId?.let { pluginAccess[it]?.canCreate } == true)) ({ creating = true }) else null,
    )
    RetirePlaylistActionsOnDispose(actionsActive)
}
