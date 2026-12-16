package com.songguomusic.app.ui.screens.catalog

import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.supportsSongDownload
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalSongDownloadRequest
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.components.favoriteCelebration
import com.songguomusic.app.ui.components.rememberFavoriteCelebration
import com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin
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

/** Direct artist references and song-resolved artists share the same collage and controls. */
@Composable
fun CatalogArtistScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: CatalogArtistViewModel = hiltViewModel(),
    collectionViewModel: CatalogArtistCollectionViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
    initialArtist: CatalogArtist? = null,
) {
    val profile by viewModel.profile.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val playbackBusy by viewModel.playbackBusy.collectAsStateWithLifecycle()
    val batchBusy by viewModel.batchBusy.collectAsStateWithLifecycle()
    val loadingAllForDownload by viewModel.loadingAllForDownload.collectAsStateWithLifecycle()
    val artist = profile.artist ?: initialArtist
    val profileLoading = profile.loading || (profile.artist == null && initialArtist != null)
    val collectionState by collectionViewModel.state.collectAsStateWithLifecycle()
    val artistArtworkUri = remember(artist?.artworkUrl) {
        artist?.artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse)
    }
    val sectionPager = key(artist?.stableKey) { rememberPagerState { 2 } }
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var searchActive by rememberSaveable(artist?.stableKey) { mutableStateOf(false) }
    var searchQuery by rememberSaveable(artist?.stableKey) { mutableStateOf("") }
    var addTarget by remember(artist?.stableKey) { mutableStateOf<Song?>(null) }
    var batchAddTarget by remember(artist?.stableKey) { mutableStateOf<List<Song>?>(null) }
    var incompleteDownload by remember(artist?.stableKey) { mutableStateOf<CatalogLoadAllResult.Incomplete?>(null) }
    val selection = rememberPlaylistBatchSelection(songs.items, resetKey = artist?.stableKey)
    val visibleSongs = remember(songs.items, searchActive, searchQuery) {
        playlistVisibleSongs(songs.items, searchQuery.takeIf { searchActive }.orEmpty())
    }
    LaunchedEffect(sectionPager.currentPage) {
        if (sectionPager.currentPage != 0 && selection.active) {
            selection.finish()
        }
    }
    val descriptionMotion = rememberCatalogDescriptionMotion("catalog-artist-info:${artist?.stableKey.orEmpty()}")
    val navigation = LocalCatalogNavigation.current
    val artistDownloadRequest = LocalSongDownloadRequest.current
    val canPlay = songs.items.isNotEmpty() && !playbackBusy && !batchBusy
    val playAll = rememberPlayerLaunchWithoutSongOrigin { viewModel.playLoaded(onStarted = onOpenCollectionPlayer) }
    val shuffle = rememberPlayerLaunchWithoutSongOrigin { viewModel.playLoaded(true, onOpenCollectionPlayer) }

    LaunchedEffect(artist?.stableKey, profileLoading) {
        if (artist == null) {
            collectionViewModel.bind(null)
        } else if (!profileLoading) {
            kotlinx.coroutines.delay(300L)
            collectionViewModel.bind(artist)
        }
    }


    PlaylistDetailScene(
        songs = songs.items,
        palette = palette,
        selectionActive = selection.active,
        modifier = Modifier.testTag("catalog_artist_detail"),
        featuredArtworkUri = artistArtworkUri,
        featuredArtworkSeed = artist?.stableKey.orEmpty(),
        featuredArtworkOnTop = true,
        artworkDataReady = profile.artist != null && !profile.loading && (songs.initialized || songs.error != null),
        catalogArtworkArrival = true,
        travelingTitleOnCollapse = true,
        hasHeroContent = artist != null,
        refresh = SongCollectionRefresh(songs.refreshing,
            artist != null && !selection.active && !batchBusy && !loadingAllForDownload && !descriptionMotion.visible &&
                addTarget == null && batchAddTarget == null && incompleteDownload == null &&
                sectionPager.settledPage == 0 && !sectionPager.isScrollInProgress && (songs.refreshing || !songs.loading),
            viewModel::refreshSongs),
        overlay = {
            if (descriptionMotion.visible && artist != null) {
                CatalogArtistDescriptionOverlay {
                    CatalogDescriptionDialog(
                        title = "歌手简介", heading = "关于 ${artist.name}", description = profile.description,
                        loading = profile.loading || profile.artist == null,
                        error = profile.error.takeIf { profile.artist != null }, onRetry = viewModel::loadProfile,
                        emptyMessage = "暂未获取到歌手简介", source = artist.source,
                        glassColor = palette.accent, motion = descriptionMotion,
                        testTag = "catalog_artist_description", openingBounce = true,
                    )
                }
            }
        },
    ) {
        Column(Modifier.weight(1f).fillMaxWidth().statusBarsPadding()) {
            PlaylistDetailTopBar(
                searchActive = searchActive, searchQuery = searchQuery,
                onSearchActiveChange = { searchActive = it },
                onSearchQueryChange = { searchQuery = it.take(200) },
                onBack = { if (selection.active) selection.finish() else onBack() },
                menuGlassColor = palette.accent, modifier = Modifier.testTag("catalog_artist_topbar"),
                searchLabel = "搜索歌曲或专辑",
                showSearch = artist != null,
                glassControls = true,
                overflowActions = buildList {
                    add(PlaylistOverflowAction("随机播放", enabled = canPlay, onClick = shuffle))
                    if (artist?.source?.supportsSongDownload() == true && artistDownloadRequest != null) {
                        val artistSongsComplete = songs.isPaginationComplete
                        when {
                            loadingAllForDownload -> add(
                                PlaylistOverflowAction(
                                    label = "正在加载全部歌曲（${songs.items.size} 首）…",
                                    enabled = false,
                                    onClick = {},
                                ),
                            )
                            !artistSongsComplete -> {
                                if (songs.items.isNotEmpty()) {
                                    add(
                                        PlaylistOverflowAction(
                                            label = "下载已加载歌曲（${songs.items.size} 首）",
                                            enabled = !playbackBusy && !batchBusy,
                                            onClick = { artistDownloadRequest(songs.items) },
                                        ),
                                    )
                                }
                                add(
                                    PlaylistOverflowAction(
                                        label = "加载并下载全部歌曲",
                                        enabled = !playbackBusy && !batchBusy,
                                        onClick = {
                                            viewModel.loadAllSongsForDownload { result ->
                                                when (result) {
                                                    is CatalogLoadAllResult.Complete -> artistDownloadRequest(result.songs)
                                                    is CatalogLoadAllResult.Incomplete -> incompleteDownload = result
                                                }
                                            }
                                        },
                                    ),
                                )
                            }
                            else -> add(
                                PlaylistOverflowAction(
                                    label = "下载全部歌曲（${songs.items.size} 首）",
                                    enabled = songs.items.isNotEmpty() && !playbackBusy && !batchBusy,
                                    onClick = { artistDownloadRequest(songs.items) },
                                ),
                            )
                        }
                    }
                    add(PlaylistOverflowAction("重新加载", enabled = !profile.loading && !loadingAllForDownload && !batchBusy, onClick = viewModel::reload))
                },
            )
            if (artist == null) {
                PlaylistGlassListCard(palette, Modifier.weight(1f)
                    .padding(horizontal = PageCardMetrics.HorizontalPadding)) {
                    CatalogStatus(profile.error ?: "歌手信息已失效，请返回重试")
                }
            } else {
                PlaylistDetailHero(
                    artworkUri = artistArtworkUri,
                    fallbackSeed = artist.stableKey, title = artist.name, source = artist.source,
                    creatorLabel = "", metadataLabel = "", canPlay = canPlay,
                    onPlayAll = playAll, onShuffle = shuffle,
                    modifier = Modifier.testTag("catalog_artist_hero"),
                    heroDetails = {
                        val metadata = buildList {
                            artist.aliases.firstOrNull()?.takeIf(String::isNotBlank)?.let(::add)
                            artist.albumCount?.takeIf { it > 0 }?.let { add("$it 张专辑") }
                        }.joinToString(" · ")
                        Box(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 6.dp),
                            contentAlignment = Alignment.Center) {
                            CatalogSourceMetadata(artist.source, metadata)
                        }
                    },
                )
                val count = when {
                    songs.loading && songs.items.isEmpty() -> artist.songCount?.takeIf { it > 0 }
                        ?.let { "$it 首 · 正在加载" } ?: "正在加载歌曲…"
                    songs.nextOffset != null -> (songs.total ?: artist.songCount)?.takeIf { it > songs.items.size }
                        ?.let { "${songs.items.size} / $it 首" } ?: "已加载 ${songs.items.size} 首"
                    else -> "${songs.items.size} 首"
                }
                val artistCollection = collectionState.takeIf { it.artistKey == artist.stableKey }
                    ?: ArtistCollectionUiState(artistKey = artist.stableKey, checking = true)
                val supportsCollect = artist.source in setOf(
                    MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN,
                )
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
                            if (picked.isNotEmpty()) batchAddTarget = picked
                        }
                    } else null,
                    onDownload = if (artist.source.supportsSongDownload() && artistDownloadRequest != null) {
                        {
                            val picked = selection.selectedSongs(songs.items)
                            if (picked.isNotEmpty()) {
                                artistDownloadRequest(picked)
                                selection.finish()
                            }
                        }
                    } else null,
                    playAllButtonTag = "catalog_artist_play_all",
                    barTag = "catalog_artist_actions",
                    inactiveTrailing = { interactive ->
                        Box(Modifier.padding(end = PageHeaderMetrics.ButtonSurfaceInset)) {
                            ArtistCollectionInfoCapsule(
                                artist = artist,
                                collection = artistCollection,
                                identityReady = !profileLoading,
                                onCollection = { collectionViewModel.act(artist.stableKey) },
                                onDescription = descriptionMotion::open,
                                descriptionSourceKey = descriptionMotion.sourceKey,
                                enabled = interactive,
                            )
                        }
                    },
                )
                CatalogSectionCard(
                    labels = listOf(catalogSongsTitle(artist.source, true), "专辑"),
                    contentKey = artist.stableKey, palette = palette, pager = sectionPager,
                    modifier = Modifier.weight(1f).testTag("catalog_artist_sections"),
                ) { section, active ->
                    when (section) {
                        0 -> CatalogSongSection(
                            source = artist.source, state = songs, palette = palette, viewModel = viewModel,
                            onOpenPlayer = onOpenPlayer, onLoadMore = { viewModel.loadSongs() },
                            onAddToPlaylist = { song -> addTarget = song },
                            emptyMessage = "暂未获取到这位歌手的歌曲",
                            showPagingHint = false,
                            searchActive = searchActive, searchQuery = searchQuery,
                            isPageActive = active,
                            showToolbar = false,
                            selection = selection,
                            selectionEnabled = !playbackBusy && !batchBusy && !loadingAllForDownload,
                            visibleSongsOverride = visibleSongs,
                        )
                        1 -> {
                            val albums by viewModel.albums.collectAsStateWithLifecycle()
                            val albumSort by viewModel.albumSort.collectAsStateWithLifecycle()
                            val albumGrid by viewModel.albumGrid.collectAsStateWithLifecycle()
                            CatalogAlbumSection(albums, palette, albumSort, albumGrid,
                                viewModel::setAlbumSort, viewModel::toggleAlbumLayout,
                                { viewModel.loadAlbums() }, navigation.openAlbum,
                                searchActive, searchQuery,
                                isPageActive = active)
                        }
                    }
                }
            }
        }
        batchAddTarget?.let { target ->
            CatalogBatchPlaylistDialog(
                songs = target,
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
                            is CatalogLoadAllResult.Complete -> artistDownloadRequest?.invoke(result.songs)
                            is CatalogLoadAllResult.Incomplete -> incompleteDownload = result
                        }
                    }
                },
                onDownloadLoaded = { loaded ->
                    incompleteDownload = null
                    artistDownloadRequest?.invoke(loaded)
                },
                onDismiss = { incompleteDownload = null },
            )
        }
    }
}

@Composable
private fun ArtistCollectionInfoCapsule(
    artist: CatalogArtist,
    collection: ArtistCollectionUiState,
    identityReady: Boolean,
    onCollection: () -> Unit,
    onDescription: () -> Unit,
    descriptionSourceKey: String,
    enabled: Boolean = true,
) {
    val wall = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current
    val motion = LocalSongMotion.current
    val dark = !LocalGlassDarkInk.current
    val favoriteFeedback = rememberFavoriteCelebration("${artist.stableKey}:${collection.owner.orEmpty()}", collection.collected)
    val descriptionSource = rememberCatalogDescriptionSource(descriptionSourceKey, dark)
    ProvideSongChromePlaybackMaterial(
        source = wall,
        dark = dark,
        reducedMotion = !motion.spatialMotionEnabled,
    ) {
        val material = rememberSongChromeNavigationMaterial()
        val capsule = remember { RoundedCornerShape(percent = 50) }
        val busy = collection.checking || collection.mutating || !identityReady
        val label = when {
            collection.mutating -> "正在同步歌手收藏"
            busy -> "正在读取歌手收藏状态"
            collection.collected == true -> "取消收藏这位歌手"
            collection.collected == false -> "收藏这位歌手"
            collection.owner == null -> "登录${artist.source.displayName}后同步歌手收藏"
            else -> "重新读取歌手收藏状态"
        }
        Box(Modifier.width(PageHeaderMetrics.TouchSize * 2).height(PageHeaderMetrics.TouchSize)) {
            Box(
                Modifier.align(Alignment.Center).fillMaxWidth().height(PageHeaderMetrics.ButtonSurfaceSize)
                    .then(descriptionSource.shellModifier())
                    .then(descriptionSource.boundsModifier()),
            ) {
                Box(
                    Modifier.matchParentSize().then(
                        if (Build.VERSION.SDK_INT >= 31 && material != null)
                            Modifier.songChromePlaybackMaterial(capsule)
                        else Modifier.clearLiquidGlass(capsule, role = GlassRenderRole.CONTROL),
                    ).clip(capsule),
                )
                Row(
                    Modifier.matchParentSize().then(descriptionSource.foregroundModifier()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).height(PageHeaderMetrics.ButtonSurfaceSize), contentAlignment = Alignment.Center) {
                        when {
                            busy -> CircularProgressIndicator(Modifier.size(19.dp), strokeWidth = 2.dp)
                            collection.collected == null -> Icon(
                                Icons.Filled.Refresh,
                                null,
                                Modifier.size(PageHeaderMetrics.IconSize),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                            else -> SoftLiquidIcon(
                                if (collection.collected) SoftLiquidGlyph.FAVORITE_FILLED else SoftLiquidGlyph.FAVORITE_OUTLINE,
                                tint = if (collection.collected) SoftLiquidActiveTint else MaterialTheme.colorScheme.onSurface,
                                contentDescription = null,
                                modifier = Modifier.size(PageHeaderMetrics.IconSize).favoriteCelebration(favoriteFeedback),
                            )
                        }
                    }
                    Box(Modifier.weight(1f).height(PageHeaderMetrics.ButtonSurfaceSize), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Outlined.Info,
                            "歌手简介",
                            Modifier.size(PageHeaderMetrics.IconSize),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(
                    onClick = { favoriteFeedback.toggle(collection.collected, onCollection) },
                    enabled = enabled && !busy,
                    trackSource = false,
                    modifier = Modifier.size(PageHeaderMetrics.TouchSize)
                        .testTag("catalog_artist_collection_button")
                        .semantics { contentDescription = label },
                ) {}
                GlassIconButton(
                    onClick = onDescription,
                    enabled = enabled,
                    trackSource = false,
                    modifier = Modifier.size(PageHeaderMetrics.TouchSize)
                        .then(descriptionSource.hitModifier())
                        .testTag("catalog_artist_description_button"),
                ) {}
            }
        }
    }
}
