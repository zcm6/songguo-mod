package com.songguomusic.app.ui.screens.catalog

import android.os.Build
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalSongDownloadRequest
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.favoriteCelebration
import com.songguomusic.app.ui.components.rememberFavoriteCelebration
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin
import com.songguomusic.app.ui.motion.LocalAlbumCoverEntry
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.screens.playlist.PlaylistBatchBar
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailHero
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailScene
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailTopBar
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassListCard
import com.songguomusic.app.ui.screens.playlist.PlaylistOverflowAction
import com.songguomusic.app.ui.screens.playlist.SongCollectionRefresh
import com.songguomusic.app.ui.screens.playlist.playlistVisibleSongs
import com.songguomusic.app.ui.screens.playlist.rememberPlaylistBatchSelection

/** Both direct album references and same-source song resolution use this one album surface. */
@Composable
fun CatalogAlbumScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: CatalogAlbumViewModel = hiltViewModel(),
    collectionViewModel: CatalogAlbumCollectionViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
    initialAlbum: CatalogAlbum? = null,
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val loadedSongs by viewModel.songs.collectAsStateWithLifecycle()
    val playbackBusy by viewModel.playbackBusy.collectAsStateWithLifecycle()
    val batchBusy by viewModel.batchBusy.collectAsStateWithLifecycle()
    val loadingAllForDownload by viewModel.loadingAllForDownload.collectAsStateWithLifecycle()
    val awaitingBind = profile.album == null && initialAlbum != null
    val album = profile.album ?: initialAlbum
    val songs = if (awaitingBind) loadedSongs.copy(loading = true) else loadedSongs
    val profileLoading = profile.loading || awaitingBind
    val profileError = profile.error.takeUnless { awaitingBind }
    val collectionState by collectionViewModel.state.collectAsStateWithLifecycle()
    val artworkEntry = LocalAlbumCoverEntry.current
    val wallArtwork = artworkEntry?.uri
        ?: album?.artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse)
        ?: songs.items.firstOrNull { !it.remoteArtworkUrl.isNullOrBlank() }?.albumArtUri
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var addTarget by remember(album?.stableKey) { mutableStateOf<Song?>(null) }
    var batchAddTarget by remember(album?.stableKey) { mutableStateOf<CatalogBatchCollectTarget?>(null) }
    var incompleteDownload by remember(album?.stableKey) { mutableStateOf<CatalogLoadAllResult.Incomplete?>(null) }
    val selection = rememberPlaylistBatchSelection(songs.items, resetKey = album?.stableKey)
    val visibleSongs = remember(songs.items) { playlistVisibleSongs(songs.items, "") }
    val descriptionMotion = rememberCatalogDescriptionMotion("catalog-album-info:${album?.stableKey.orEmpty()}")
    val navigation = LocalCatalogNavigation.current
    val canPlay = songs.items.isNotEmpty() && !playbackBusy && !batchBusy
    val playAll = rememberPlayerLaunchWithoutSongOrigin { viewModel.playLoaded(onStarted = onOpenCollectionPlayer) }
    val shuffle = rememberPlayerLaunchWithoutSongOrigin { viewModel.playLoaded(true, onOpenCollectionPlayer) }

    LaunchedEffect(album?.stableKey, profileLoading) {
        // Wait for the platform's canonical album identity and let the page transition settle
        // before querying cloud album collection status.
        if (!profileLoading) {
            kotlinx.coroutines.delay(300L)
            collectionViewModel.bind(album)
        }
    }

    PlaylistDetailScene(
        songs = songs.items,
        palette = palette,
        selectionActive = selection.active,
        modifier = Modifier.testTag("catalog_album_detail"),
        artworkFallbackUri = wallArtwork,
        artworkFallbackSeed = album?.stableKey.orEmpty(),
        featuredArtworkUri = wallArtwork,
        featuredArtworkSeed = album?.stableKey.orEmpty(),
        featuredArtworkOnTop = true,
        artworkEntry = artworkEntry,
        playlistCoverEntry = null,
        artworkDataReady = !profileLoading && (songs.initialized || songs.error != null),
        catalogArtworkArrival = true,
        travelingTitleOnCollapse = true,
        hasHeroContent = album != null,
        refresh = SongCollectionRefresh(songs.refreshing,
            album != null && !selection.active && !batchBusy && !loadingAllForDownload && !descriptionMotion.visible &&
                addTarget == null && batchAddTarget == null && incompleteDownload == null && (songs.refreshing || !songs.loading),
            viewModel::refreshSongs),
        overlay = {
            if (descriptionMotion.visible && album != null) {
                CatalogDescriptionDialog(
                    title = "专辑介绍", heading = album.name, description = profile.description,
                    loading = profileLoading, error = profileError, onRetry = viewModel::loadProfile,
                    emptyMessage = "暂未获取到专辑介绍", source = album.source,
                    glassColor = palette.accent, motion = descriptionMotion,
                    testTag = "catalog_album_description",
                )
            }
        },
    ) {
        val coverSave = com.songguomusic.app.ui.screens.playlist.rememberCoverSaveController(
            coverUri = wallArtwork,
            title = album?.name.orEmpty(),
            category = com.songguomusic.app.util.CoverSaveCategory.ALBUM,
            palette = palette,
        )
        val albumDownloadRequest = LocalSongDownloadRequest.current
        Column(Modifier.weight(1f).fillMaxWidth().statusBarsPadding()) {
            PlaylistDetailTopBar(
                searchActive = false,
                searchQuery = "",
                onSearchActiveChange = {},
                onSearchQueryChange = {},
                onBack = { if (selection.active) selection.finish() else onBack() },
                menuGlassColor = palette.accent,
                modifier = Modifier.testTag("catalog_album_topbar"),
                showSearch = false,
                glassControls = true,
                overflowActions = buildList {
                    add(PlaylistOverflowAction("随机播放", enabled = canPlay, onClick = shuffle))
                    if (album?.source == MusicSource.NETEASE && albumDownloadRequest != null) {
                        val albumSongsComplete = songs.isPaginationComplete
                        when {
                            loadingAllForDownload -> add(
                                PlaylistOverflowAction(
                                    label = "正在加载专辑全部曲目（${songs.items.size} 首）…",
                                    enabled = false,
                                    onClick = {},
                                ),
                            )
                            albumSongsComplete -> add(
                                PlaylistOverflowAction(
                                    label = "下载专辑",
                                    enabled = songs.items.isNotEmpty() && !playbackBusy && !batchBusy,
                                    onClick = { albumDownloadRequest(songs.items) },
                                ),
                            )
                            else -> add(
                                PlaylistOverflowAction(
                                    label = "下载专辑",
                                    enabled = !playbackBusy && !batchBusy && (songs.items.isNotEmpty() || songs.nextOffset != null || songs.retryOffset != null || songs.stalledReason != null),
                                    onClick = {
                                        viewModel.loadAllSongsForDownload { result ->
                                            when (result) {
                                                is CatalogLoadAllResult.Complete -> albumDownloadRequest(result.songs)
                                                is CatalogLoadAllResult.Incomplete -> incompleteDownload = result
                                            }
                                        }
                                    },
                                ),
                            )
                        }
                    }
                    add(coverSave.overflowAction)
                    add(PlaylistOverflowAction("重新加载", enabled = !profileLoading && !loadingAllForDownload && !batchBusy, onClick = viewModel::reload))
                },
            )
            if (album == null) {
                PlaylistGlassListCard(palette, Modifier.weight(1f)
                    .padding(horizontal = PageCardMetrics.HorizontalPadding)) {
                    CatalogStatus(profileError ?: "专辑信息已失效，请返回重试")
                }
            } else {
                PlaylistDetailHero(
                    artworkUri = album.artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse),
                    fallbackSeed = album.stableKey,
                    title = album.name,
                    source = album.source,
                    onLongPressCover = if (wallArtwork != null && !selection.active) coverSave.requestConfirm else null,
                    creatorLabel = album.artistName,
                    metadataLabel = album.releaseDate.orEmpty(),
                    canPlay = canPlay,
                    onPlayAll = playAll,
                    onShuffle = shuffle,
                    modifier = Modifier.testTag("catalog_album_hero"),
                    heroDetails = {
                        val metadata = album.releaseDate.orEmpty()
                        Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 6.dp),
                            contentAlignment = Alignment.Center) {
                            if (album.artists.isNotEmpty()) {
                                CatalogAlbumArtistLine(album.artists, navigation.openArtist,
                                    centered = true, compact = true, metadataLabel = metadata, metadataSource = album.source)
                            } else {
                                CatalogSourceMetadata(
                                    album.source,
                                    listOf(album.artistName, metadata).filter(String::isNotBlank).joinToString(" · "),
                                )
                            }
                        }
                    },
                )
                val count = if (songs.loading && songs.items.isEmpty()) {
                    album.songCount?.takeIf { it > 0 }?.let { "$it 首 · 正在加载" } ?: "正在加载曲目…"
                } else if (songs.nextOffset != null) {
                    album.songCount?.takeIf { it > songs.items.size }?.let { "${songs.items.size} / $it 首" }
                        ?: "已加载 ${songs.items.size} 首"
                } else "${songs.items.size} 首"
                val albumCollection = collectionState.takeIf { it.albumKey == album.stableKey }
                    ?: AlbumCollectionUiState(albumKey = album.stableKey, checking = true)
                val supportsCollect = album.source in setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU)
                PlaylistBatchBar(
                    selection = selection,
                    visibleSongs = visibleSongs,
                    countLabel = count,
                    canPlay = canPlay,
                    onPlayAll = playAll,
                    busy = playbackBusy || batchBusy || loadingAllForDownload,
                    canRemove = false,
                    onPlayNext = {
                        viewModel.playNextBatch(selection.selectedSongs(songs.items), selection::finish)
                    },
                    onCollect = if (supportsCollect) {
                        {
                            val picked = selection.selectedSongs(songs.items)
                            if (picked.isNotEmpty()) {
                                batchAddTarget = CatalogBatchCollectTarget(
                                    songs = picked,
                                    expectedOwner = viewModel.snapshotAccountOwner(album.source),
                                )
                                viewModel.loadWritablePlaylists(album.source)
                            }
                        }
                    } else null,
                    onDownload = if (album.source == MusicSource.NETEASE && albumDownloadRequest != null) {
                        {
                            val picked = selection.selectedSongs(songs.items)
                            if (picked.isNotEmpty()) {
                                albumDownloadRequest(picked)
                                selection.finish()
                            }
                        }
                    } else null,
                    playAllButtonTag = "catalog_album_play_all",
                    barTag = "catalog_album_actions",
                    inactiveTrailing = { interactive ->
                        Box(Modifier.padding(end = PageHeaderMetrics.ButtonSurfaceInset)) {
                            AlbumCollectionInfoCapsule(
                                album = album,
                                collection = albumCollection,
                                identityReady = !profileLoading,
                                onCollection = { collectionViewModel.act(album.stableKey) },
                                onDescription = descriptionMotion::open,
                                descriptionSourceKey = descriptionMotion.sourceKey,
                                enabled = interactive,
                            )
                        }
                    },
                )
                PlaylistGlassListCard(palette, Modifier.weight(1f)
                    .padding(horizontal = PageCardMetrics.HorizontalPadding)
                    .testTag("catalog_album_tracks")) {
                    CatalogSongSection(
                        state = songs, palette = palette, viewModel = viewModel,
                        onOpenPlayer = onOpenPlayer, onLoadMore = { viewModel.loadSongs() },
                        onAddToPlaylist = { song -> addTarget = song; viewModel.loadWritablePlaylists(song.source) },
                        emptyMessage = "暂未获取到这张专辑的曲目", showToolbar = false,
                        selection = selection,
                        selectionEnabled = !playbackBusy && !batchBusy && !loadingAllForDownload,
                        visibleSongsOverride = visibleSongs,
                    )
                }
            }
        }
        batchAddTarget?.let { target ->
            CatalogBatchPlaylistDialog(
                songs = target.songs,
                expectedOwner = target.expectedOwner,
                glassColor = palette.accent,
                viewModel = viewModel,
                onCompleted = selection::finish,
            ) { batchAddTarget = null }
        }
        addTarget?.let { target ->
            CatalogPlaylistDialog(target, palette.accent, viewModel) { addTarget = null }
        }
        incompleteDownload?.let { incomplete ->
            CatalogIncompleteDownloadDialog(
                incomplete = incomplete,
                glassColor = palette.accent,
                onRetry = {
                    incompleteDownload = null
                    viewModel.loadAllSongsForDownload { result ->
                        when (result) {
                            is CatalogLoadAllResult.Complete -> albumDownloadRequest?.invoke(result.songs)
                            is CatalogLoadAllResult.Incomplete -> incompleteDownload = result
                        }
                    }
                },
                onDownloadLoaded = { loaded ->
                    incompleteDownload = null
                    albumDownloadRequest?.invoke(loaded)
                },
                onDismiss = { incompleteDownload = null },
            )
        }
    }
}

@Composable
private fun AlbumCollectionInfoCapsule(
    album: CatalogAlbum, collection: AlbumCollectionUiState, identityReady: Boolean,
    onCollection: () -> Unit, onDescription: () -> Unit, descriptionSourceKey: String,
    enabled: Boolean = true,
) {
    val wall = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current
    val motion = LocalSongMotion.current
    val dark = !LocalGlassDarkInk.current
    val favoriteFeedback = rememberFavoriteCelebration("${album.stableKey}:${collection.owner.orEmpty()}", collection.collected)
    val descriptionSource = rememberCatalogDescriptionSource(descriptionSourceKey, dark)
    ProvideSongChromePlaybackMaterial(source = wall, dark = dark,
        reducedMotion = !motion.spatialMotionEnabled) {
        val material = rememberSongChromeNavigationMaterial()
        val capsule = remember { RoundedCornerShape(percent = 50) }
        val busy = collection.checking || collection.mutating || !identityReady
        val label = when {
            collection.mutating -> "正在同步专辑收藏"
            busy -> "正在读取专辑收藏状态"
            collection.collected == true -> "取消收藏这张专辑"
            collection.collected == false -> "收藏这张专辑"
            collection.owner == null -> "登录${album.source.displayName}后同步专辑收藏"
            else -> "重新读取专辑收藏状态"
        }
        // Keep shell, bounds, and foreground on the exact same ButtonSurfaceSize (44dp) height
        // so returning card identity renders at 1.00x vertically (zero 44/48 squash snap on handBack).
        Box(Modifier.width(PageHeaderMetrics.TouchSize * 2).height(PageHeaderMetrics.TouchSize)) {
            Box(Modifier.align(Alignment.Center).fillMaxWidth().height(PageHeaderMetrics.ButtonSurfaceSize)
                .then(descriptionSource.shellModifier())
                .then(descriptionSource.boundsModifier())) {
                Box(Modifier.matchParentSize().then(if (Build.VERSION.SDK_INT >= 31 && material != null)
                    Modifier.songChromePlaybackMaterial(capsule)
                    else Modifier.clearLiquidGlass(capsule, role = GlassRenderRole.CONTROL)).clip(capsule))
                Row(Modifier.matchParentSize().then(descriptionSource.foregroundModifier()),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).height(PageHeaderMetrics.ButtonSurfaceSize), contentAlignment = Alignment.Center) {
                        when {
                            busy -> CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
                            collection.collected == null -> Icon(Icons.Filled.Refresh, null, Modifier.size(PageHeaderMetrics.IconSize),
                                tint = MaterialTheme.colorScheme.onSurface)
                            else -> SoftLiquidIcon(if (collection.collected) SoftLiquidGlyph.FAVORITE_FILLED
                                else SoftLiquidGlyph.FAVORITE_OUTLINE,
                                tint = if (collection.collected) SoftLiquidActiveTint else MaterialTheme.colorScheme.onSurface,
                                contentDescription = null,
                                modifier = Modifier.size(PageHeaderMetrics.IconSize).favoriteCelebration(favoriteFeedback))
                        }
                    }
                    Box(Modifier.weight(1f).height(PageHeaderMetrics.ButtonSurfaceSize), contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Info, "专辑介绍", Modifier.size(PageHeaderMetrics.IconSize),
                            tint = MaterialTheme.colorScheme.onSurface)
                    }
                }
            }
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(onClick = { favoriteFeedback.toggle(collection.collected, onCollection) },
                    enabled = enabled && !busy, trackSource = false,
                    modifier = Modifier.size(PageHeaderMetrics.TouchSize).testTag("catalog_album_collection_button")
                        .semantics { contentDescription = label }) {}
                GlassIconButton(onClick = onDescription, enabled = enabled, trackSource = false,
                    modifier = Modifier.size(PageHeaderMetrics.TouchSize).then(descriptionSource.hitModifier())
                        .testTag("catalog_album_description_button")) {}
            }
        }
    }
}
