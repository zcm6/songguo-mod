package com.songguomusic.app.ui.screens.playlist

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import com.songguomusic.app.ui.components.AddToPlaylistDialog
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.SongRow
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.screens.catalog.CatalogSourceMetadata
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette

@Composable
fun PlaylistScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: PlaylistViewModel = hiltViewModel(),
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val resolvedSongs by viewModel.songs.collectAsStateWithLifecycle()
    val songs = resolvedSongs.orEmpty()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val favoriteIdsState = viewModel.favoriteIds.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val deletingPlaylist by viewModel.deletingPlaylist.collectAsStateWithLifecycle()

    val isFavorites = viewModel.playlistId == FAVORITES_PLAYLIST_ID
    val title = if (isFavorites) stringResource(R.string.my_favorites) else playlist?.name ?: "歌单"
    val canDeletePlaylist = canDeleteLocalPlaylist(viewModel.playlistId, playlist != null)
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )

    val batchBusy by viewModel.batchBusy.collectAsStateWithLifecycle()
    val selection = rememberPlaylistBatchSelection(songs, viewModel.playlistId)
    val refreshEnabled = refreshing || (resolvedSongs != null && !loading && !selection.active && !batchBusy && !deletingPlaylist)
    var batchAddTarget by remember { mutableStateOf<List<Song>?>(null) }
    var batchUnfavoriteTarget by remember { mutableStateOf<List<Song>?>(null) }
    var addTarget by remember { mutableStateOf<Song?>(null) }
    var showDeletePlaylistConfirm by rememberSaveable { mutableStateOf(false) }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val visibleSongs = remember(songs, searchQuery) { playlistVisibleSongs(songs, searchQuery) }
    val listState = rememberPlaylistSearchListState(searchQuery, searchActive)
    val controls = rememberPlaylistPlaybackControls(viewModel.playback, songs, listState, searchActive) { viewModel.playAll() }
    var heroCoverUri by remember(viewModel.playlistId) { mutableStateOf<Uri?>(null) }

    PlaylistDetailScaffold(
        songs = songs,
        palette = palette,
        selectionActive = selection.active,
        backdropOwner = "LOCAL:${viewModel.playlistId}",
        localArtworkOnly = true,
        onLocalArtworkChange = { heroCoverUri = it },
        artworkDataReady = resolvedSongs != null,
        liftForSearch = searchActive && !selection.active,
        refresh = SongCollectionRefresh(refreshing, refreshEnabled, viewModel::refresh),
    ) {
        val coverSave = rememberCoverSaveController(
            coverUri = heroCoverUri,
            title = title,
            category = com.songguomusic.app.util.CoverSaveCategory.PLAYLIST,
            palette = palette,
        )
        PlaylistDetailTopBar(
            searchActive = searchActive,
            searchQuery = searchQuery,
            onSearchActiveChange = { searchActive = it },
            onSearchQueryChange = { searchQuery = it },
            onBack = { if (selection.active) selection.finish() else onBack() },
            menuGlassColor = palette.accent,
            overflowActions = buildList {
                add(
                    PlaylistOverflowAction(
                        label = stringResource(R.string.play_all),
                        executeImmediately = true,
                        enabled = songs.isNotEmpty(),
                        onClick = { viewModel.playAll() },
                    ),
                )
                add(
                    PlaylistOverflowAction(
                        label = stringResource(R.string.shuffle_all),
                        executeImmediately = true,
                        enabled = songs.isNotEmpty(),
                        onClick = { viewModel.playAll(shuffle = true) },
                    ),
                )
                add(coverSave.overflowAction)
                if (canDeletePlaylist) {
                    add(
                        PlaylistOverflowAction(
                            label = stringResource(R.string.delete),
                            enabled = !deletingPlaylist,
                            destructive = true,
                            onClick = { showDeletePlaylistConfirm = true },
                        ),
                    )
                }
            },
        )

        PlaylistDetailHero(
            title = title,
            onLongPressCover = if (heroCoverUri != null && !selection.active) coverSave.requestConfirm else null,
        ) {
            CatalogSourceMetadata(
                source = MusicSource.LOCAL,
                text = if (isFavorites) "我的收藏" else "",
                modifier = Modifier.padding(horizontal = PageCardMetrics.HorizontalPadding).padding(top = 4.dp, bottom = 6.dp),
            )
        }

        PlaylistBatchBar(selection, visibleSongs, "${songs.size} 首", songs.isNotEmpty(),
            { viewModel.playAll() }, busy = batchBusy, canRemove = true,
            onPlayNext = { viewModel.playNextBatch(selection.selectedSongs(songs)); selection.finish() },
            onCollect = { batchAddTarget = selection.selectedSongs(songs) },
            onRemove = {
                val targets = selection.selectedSongs(songs)
                if (isFavorites) batchUnfavoriteTarget = targets
                else {
                    viewModel.removeBatch(targets)
                    selection.finish()
                }
            },
            removeFromFavorites = isFavorites,
            playback = controls,
        )

        PlaylistGlassListCard(
            palette = palette,
            followSongListEnd = true,
            modifier = Modifier
                .weight(1f)
                .padding(start = PageCardMetrics.HorizontalPadding, end = PageCardMetrics.HorizontalPadding),
        ) {
            when {
                resolvedSongs == null || (loading && !refreshing && songs.isEmpty()) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                songs.isEmpty() -> PlaylistListEmptyState(stringResource(R.string.empty_playlist))
                visibleSongs.isEmpty() -> PlaylistListEmptyState("没有找到匹配的歌曲")
                else -> PlaylistGlassLazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = 132.dp),
                ) {
                    itemsIndexed(
                        items = visibleSongs,
                        key = { _, (_, song) -> song.id },
                        contentType = { _, _ -> "local_playlist_song" },
                    ) { visibleIndex, indexedSong ->
                        val (originalIndex, song) = indexedSong
                        Box(Modifier.fillMaxWidth().then(controls.highlight(originalIndex)).onboardingAnchor("playlist_first_song", enabled = visibleIndex == 0)) {
                        PlaylistSelectableSongRow(selection, originalIndex, song, enabled = !batchBusy) {
                        val isSongFavorite by remember(song.id, favoriteIdsState) {
                            derivedStateOf { song.id in favoriteIdsState.value }
                        }
                        SongRow(
                            song = song,
                            index = originalIndex + 1,
                            isFavorite = isSongFavorite,
                            showFavorite = isFavorites,
                            selectionMode = selection.active,
                            onLongPress = {
                                if (!batchBusy) selection.startWith(originalIndex, song)
                            },
                            onPlay = {
                                viewModel.playAt(songs, originalIndex)
                                onOpenPlayer()
                            },
                            onToggleFavorite = { viewModel.toggleFavorite(song.id) },
                            onAddToPlaylist = { addTarget = song },
                            trailing = if (isFavorites) null else {
                                {
                                    IconButton(onClick = { viewModel.removeSong(song.id) }) {
                                        Icon(
                                            Icons.Filled.Delete,
                                            contentDescription = stringResource(R.string.remove_from_playlist),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                        )
                        }
                        }
                        if (visibleIndex < visibleSongs.lastIndex) {
                            PlaylistSongDivider(
                                palette = palette,
                                contentStartPadding = 52.dp,
                            )
                        }
                    }
                }
            }
        }
    }

    addTarget?.let { song ->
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

    batchAddTarget?.let { targets ->
        AddToPlaylistDialog(playlists = playlists.filter { it.id != viewModel.playlistId },
            onAddTo = { viewModel.addBatchToPlaylist(it, targets); batchAddTarget = null; selection.finish() },
            onCreateAndAdd = { viewModel.createAndAddBatch(it, targets); batchAddTarget = null; selection.finish() },
            onDismiss = { batchAddTarget = null }, song = null, glassColor = playbackGlassColor)
    }
    batchUnfavoriteTarget?.let { targets ->
        LiquidGlassConfirmDialog(title = "取消所选收藏",
            message = "取消这 ${targets.size} 首歌曲的收藏？",
            confirmLabel = "取消收藏", destructive = true, glassColor = palette.accent,
            onConfirm = { viewModel.removeBatch(targets); batchUnfavoriteTarget = null; selection.finish() },
            onDismiss = { batchUnfavoriteTarget = null })
    }

    if (showDeletePlaylistConfirm && canDeletePlaylist) {
        val targetName = playlist?.name ?: title
        LiquidGlassConfirmDialog(
            title = "删除歌单",
            message = "确定删除歌单“$targetName”吗？",
            confirmLabel = stringResource(R.string.delete),
            confirmEnabled = !deletingPlaylist,
            destructive = true,
            glassColor = palette.accent,
            onConfirm = {
                showDeletePlaylistConfirm = false
                viewModel.deletePlaylist(onBack)
            },
            onDismiss = { showDeletePlaylistConfirm = false },
        )
    }
}
