package com.songguomusic.app.ui.screens.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.AccountPlaylistSongRow
import com.songguomusic.app.ui.components.AddToPlaylistDialog
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin
import com.songguomusic.app.ui.screens.catalog.CatalogSourceMetadata
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.screens.playlist.PlaylistActionBar
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailHero
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailScaffold
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailTopBar
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassLazyColumn
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassListCard
import com.songguomusic.app.ui.screens.playlist.PlaylistListEmptyState
import com.songguomusic.app.ui.screens.playlist.PlaylistOverflowAction
import com.songguomusic.app.ui.screens.playlist.PlaylistPlayAllControl
import com.songguomusic.app.ui.screens.playlist.PlaylistSongDivider
import com.songguomusic.app.ui.screens.playlist.SongCollectionRefresh
import com.songguomusic.app.ui.screens.playlist.playlistVisibleSongs
import com.songguomusic.app.ui.screens.playlist.rememberPlaylistSearchListState
import com.songguomusic.app.ui.theme.SongText as Text

@Composable
fun LibraryScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: LibraryViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val favoriteIds = viewModel.favoriteIds.collectAsStateWithLifecycle()
    val requestPermission = rememberLocalAudioPermissionRequest(viewModel::onPermissionResult)
    LifecycleResumeEffect(viewModel) {
        viewModel.onResume()
        onPauseOrDispose { }
    }

    val content = state.content
    val songs = content?.songs.orEmpty()
    val isLibraryRoot = viewModel.catalogKey == null
    val title = content?.album?.name ?: content?.artist?.name ?: when {
        isLibraryRoot -> MusicSource.LOCAL.displayName
        viewModel.isAlbumDetail -> stringResource(R.string.tab_albums)
        else -> stringResource(R.string.tab_artists)
    }
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var searchActive by rememberSaveable(viewModel.catalogKey, state.permissionGranted) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(viewModel.catalogKey, state.permissionGranted) { mutableStateOf("") }
    val listState = rememberPlaylistSearchListState(searchQuery)
    var scanSettingsOpen by rememberSaveable(viewModel.catalogKey) { mutableStateOf(false) }
    var addTarget by remember(viewModel.catalogKey, state.permissionGranted) { mutableStateOf<Song?>(null) }
    val playAll = rememberPlayerLaunchWithoutSongOrigin {
        if (songs.isNotEmpty()) {
            viewModel.playAll(songs, title)
            onOpenCollectionPlayer()
        }
    }

    PlaylistDetailScaffold(
        songs = songs,
        palette = palette,
        backdropOwner = viewModel.catalogKey ?: "LOCAL:library",
        localArtworkOnly = true,
        artworkDataReady = content != null || !state.permissionGranted || state.readFailed,
        searching = searchQuery.isNotBlank(),
        refresh = SongCollectionRefresh(
            refreshing = state.loading && songs.isNotEmpty(),
            enabled = state.permissionGranted && !scanSettingsOpen && addTarget == null && (!state.loading || songs.isNotEmpty()),
            onRefresh = viewModel::refresh,
        ),
    ) {
        PlaylistDetailTopBar(
            searchActive = searchActive,
            searchQuery = searchQuery,
            onSearchActiveChange = { searchActive = it },
            onSearchQueryChange = { searchQuery = it },
            searchLabel = "搜索列表内歌曲",
            showSearch = state.permissionGranted && (songs.isNotEmpty() || searchActive),
            glassControls = true,
            onBack = onBack,
            menuGlassColor = palette.accent,
            overflowActions = buildList {
                if (state.permissionGranted) {
                    add(PlaylistOverflowAction("重新扫描", enabled = !state.loading, onClick = viewModel::refresh))
                }
                if (isLibraryRoot) add(PlaylistOverflowAction("扫描设置") { scanSettingsOpen = true })
            },
        )
        PlaylistDetailHero(title = title) {
            CatalogSourceMetadata(
                source = MusicSource.LOCAL,
                text = content?.album?.artistName ?: content?.artist?.albumCount?.let { "$it 张专辑" }.orEmpty(),
                modifier = Modifier.padding(horizontal = PageCardMetrics.HorizontalPadding).padding(top = 4.dp, bottom = 6.dp),
            )
        }
        if (songs.isNotEmpty()) {
            PlaylistActionBar {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    PlaylistPlayAllControl(stringResource(R.string.playlist_count, songs.size), true, playAll)
                }
            }
            if (state.readFailed) {
                Text(
                    "重新扫描失败，仍显示上次读取的歌曲",
                    modifier = Modifier.padding(horizontal = PageCardMetrics.HorizontalPadding, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        when {
            !state.permissionGranted -> PermissionGate(requestPermission)
            songs.isEmpty() && state.readFailed -> Column(
                Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("暂时无法读取本地音乐")
                TextButton(onClick = viewModel::refresh) { Text("重新扫描") }
            }
            songs.isEmpty() && (state.loading || content == null) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            else -> PlaylistGlassListCard(
                palette = palette,
                modifier = Modifier.weight(1f).padding(horizontal = PageCardMetrics.HorizontalPadding),
                followSongListEnd = true,
            ) {
                if (songs.isEmpty()) {
                    PlaylistListEmptyState(when {
                        isLibraryRoot -> stringResource(R.string.no_music_found)
                        viewModel.isAlbumDetail -> "设备中已找不到这张专辑的歌曲"
                        else -> "设备中已找不到这位歌手的歌曲"
                    })
                } else {
                    LocalSongList(
                        songs = songs, query = searchQuery, listState = listState, favoriteIds = favoriteIds, palette = palette,
                        onPlay = { index ->
                            viewModel.play(songs, index, title)
                            onOpenPlayer()
                        },
                        onPlayNext = viewModel::playNext,
                        onToggleFavorite = viewModel::toggleFavorite,
                        onAddToPlaylist = { addTarget = it },
                    )
                }
            }
        }
    }

    if (isLibraryRoot && scanSettingsOpen) {
        LocalScanSettingsDialog(viewModel = viewModel, onDismiss = { scanSettingsOpen = false })
    }

    addTarget?.let { song ->
        val playlists by viewModel.playlists.collectAsStateWithLifecycle()
        AddToPlaylistDialog(
            playlists = playlists,
            onAddTo = { id ->
                viewModel.addToPlaylist(id, song.id)
                addTarget = null
            },
            onCreateAndAdd = { name ->
                viewModel.createAndAdd(name, song.id)
                addTarget = null
            },
            onDismiss = { addTarget = null },
            song = song,
            glassColor = playbackGlassColor,
        )
    }
}

@Composable
private fun LocalSongList(
    songs: List<Song>,
    query: String,
    listState: LazyListState,
    favoriteIds: State<Set<Long>>,
    palette: ListeningCardPalette,
    onPlay: (Int) -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleFavorite: (Long) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
) {
    val visibleSongs = remember(songs, query) { playlistVisibleSongs(songs, query) }
    if (visibleSongs.isEmpty()) {
        PlaylistListEmptyState("没有找到匹配的歌曲")
        return
    }
    PlaylistGlassLazyColumn(
        modifier = Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 132.dp),
    ) {
        itemsIndexed(visibleSongs, key = { _, item -> item.second.id }, contentType = { _, _ -> "local_song" }) {
            visibleIndex, (originalIndex, song) ->
            val isFavorite by remember(favoriteIds, song.id) { derivedStateOf { song.id in favoriteIds.value } }
            AccountPlaylistSongRow(
                song = song, isFavorite = isFavorite, busy = false, canRemoveFromCurrent = false,
                onPlay = { onPlay(originalIndex) }, onPlayNext = { onPlayNext(song) },
                onToggleFavorite = { onToggleFavorite(song.id) }, onAddToPlaylist = { onAddToPlaylist(song) },
                onRemoveFromCurrent = {},
            )
            if (visibleIndex < visibleSongs.lastIndex) PlaylistSongDivider(palette, contentStartPadding = 80.dp)
        }
    }
}

@Composable
private fun PermissionGate(onRequest: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.LibraryMusic, contentDescription = null,
            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.permission_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.permission_desc), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = onRequest) { Text(stringResource(R.string.permission_grant)) }
    }
}
