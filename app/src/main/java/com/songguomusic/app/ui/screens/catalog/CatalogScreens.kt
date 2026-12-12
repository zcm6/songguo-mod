package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.ui.motion.contentArrival

import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed

import androidx.compose.foundation.layout.only
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material3.CircularProgressIndicator
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.ui.components.AccountPlaylistSongRow
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.MusicListRowMetrics
import com.songguomusic.app.ui.components.musicListRowHeight
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.NeteaseAddToPlaylistDialog
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.components.CatalogCollectionSourceMark
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.update.UpdateActionButton
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationLens
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.glass.GlassTabItem
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.screens.playlist.PlaylistBatchSelection
import com.songguomusic.app.ui.screens.player.PlayerPlaylistPicker
import com.songguomusic.app.ui.screens.player.currentRow
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassLazyColumn
import com.songguomusic.app.ui.screens.playlist.LocalGlassListActive
import com.songguomusic.app.ui.screens.playlist.glassListViewport
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassListCard
import com.songguomusic.app.ui.screens.playlist.PlaylistSelectableSongRow
import com.songguomusic.app.ui.screens.playlist.PlaylistSongDivider
import com.songguomusic.app.ui.screens.playlist.playlistVisibleSongs
import kotlinx.coroutines.launch

@Composable
internal fun CatalogAlbumArtistLine(
    artists: List<CatalogArtist>, onOpenArtist: (CatalogArtist) -> Unit, centered: Boolean = false,
    compact: Boolean = false, metadataLabel: String? = null, metadataSource: MusicSource? = null,
) {
    val distinctArtists = remember(artists) { artists.distinctBy(CatalogArtist::stableKey) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val lineWidth = maxWidth
        LazyRow(modifier = if (centered) Modifier.fillMaxWidth() else Modifier,
            horizontalArrangement = if (centered) Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)
                else Arrangement.spacedBy(10.dp)) {
            items(distinctArtists, key = CatalogArtist::stableKey) { artist ->
                Row(
                    Modifier.widthIn(max = lineWidth).heightIn(min = if (compact) 18.dp else 28.dp)
                        .catalogEntrySource(artist.stableKey)
                        .clickable(role = Role.Button, onClickLabel = "查看歌手${artist.name}") { onOpenArtist(artist) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(artist.name, Modifier.weight(1f, fill = false).songMetadataMarquee(),
                        style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Filled.ChevronRight, contentDescription = null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (metadataSource != null) {
                item("album-source-metadata") {
                    CatalogSourceMetadata(metadataSource, metadataLabel.orEmpty(), Modifier.widthIn(max = lineWidth))
                }
            }
        }
    }
}

@Composable
internal fun CatalogSourceMetadata(source: MusicSource, text: String, modifier: Modifier = Modifier) {
    Row(modifier.heightIn(min = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        if (text.isNotBlank()) {
            Text(
                text = text,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(4.dp))
        }
        CatalogCollectionSourceMark(source, Modifier.testTag("catalog_identity_source_mark"))
    }
}

@Composable
internal fun CatalogSectionCard(
    labels: List<String>,
    contentKey: String,
    palette: ListeningCardPalette,
    pager: PagerState,
    modifier: Modifier = Modifier,
    content: @Composable (page: Int, active: Boolean) -> Unit,
) {
    key(contentKey) {
        val motion = LocalSongMotion.current
        val scope = rememberCoroutineScope()
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val inheritedDecorativeMotion = LocalDecorativeMotionAllowed.current
        LaunchedEffect(pager.isScrollInProgress) {
            if (pager.isScrollInProgress) {
                focus.clearFocus()
                keyboard?.hide()
            }
        }
        Column(
            modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding).padding(top = 8.dp),
        ) {
            CatalogSectionTabs(labels, pager) { page ->
                scope.launch { pager.animateScrollToPage(page, animationSpec = motion.page()) }
            }
            Spacer(Modifier.height(6.dp))
            PlaylistGlassListCard(palette, Modifier.weight(1f), followSongListEnd = true) {
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize().padding(top = 4.dp),
                    // Compose only the active section on Frame 0 so opening an artist page never
                    // lays out the off-screen Albums grid synchronously during the transition.
                    beyondViewportPageCount = 0,
                ) { page ->
                    Box(Modifier.fillMaxSize()) {
                        // Retain both sections and their scroll positions, but let only the
                        // settled visible page animate its overflowing text. During travel
                        // the Pager supplies all motion; hidden marquees need no redraws.
                        val decorativeMotion by remember(pager, page, inheritedDecorativeMotion) {
                            derivedStateOf {
                                inheritedDecorativeMotion && pager.currentPage == page && !pager.isScrollInProgress
                            }
                        }
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalGlassListActive provides (pager.currentPage == page),
                            LocalDecorativeMotionAllowed provides decorativeMotion,
                        ) {
                            content(page, pager.currentPage == page && !pager.isScrollInProgress)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogSectionTabs(labels: List<String>, pager: PagerState, onSelect: (Int) -> Unit) {
    val items = remember(labels) {
        labels.mapIndexed { index, label ->
            GlassTabItem(label, if (index == 0) SoftLiquidGlyph.LIBRARY else SoftLiquidGlyph.ALBUM)
        }
    }
    val dragged = pager.interactionSource.collectIsDraggedAsState()
    val motion = LocalSongMotion.current
    ProvideSongChromePlaybackMaterial(
        source = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current,
        dark = !LocalGlassDarkInk.current,
        reducedMotion = !motion.spatialMotionEnabled,
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().height(PageHeaderMetrics.TouchSize).testTag("catalog_artist_tabs"),
        ) {
            SongChromeNavigationLens(
                selectedIndex = pager.currentPage,
                items = items,
                onSelect = onSelect,
                onReveal = {},
                collapse = { 0f },
                verticalCollapse = { 0f },
                expandedWidthPx = constraints.maxWidth,
                enabled = true,
                selectionIsSettled = !pager.isScrollInProgress,
                pagePosition = { pager.currentPage + pager.currentPageOffsetFraction },
                pageDragged = { dragged.value },
                modifier = Modifier.fillMaxSize(),
                navigationLabel = "歌手目录",
                itemTestTag = { "catalog_artist_tab_$it" },
                itemContent = { index, ink ->
                    val item = items[index]
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SoftLiquidIcon(item.glyph, tint = ink, modifier = Modifier.size(20.dp))
                        Text(item.label, color = ink, style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                },
                followPageSelection = true,
            )
        }
    }
}

@Composable
internal fun CatalogSongSection(
    source: MusicSource,
    state: CatalogSectionState<Song>,
    palette: ListeningCardPalette,
    viewModel: CatalogViewModel,
    onOpenPlayer: () -> Unit,
    onLoadMore: () -> Unit,
    onAddToPlaylist: (Song) -> Unit,
    emptyMessage: String,
    selectionNote: String? = null,
    searchActive: Boolean = false,
    searchQuery: String = "",
    onSearchActiveChange: ((Boolean) -> Unit)? = null,
    onSearchQueryChange: (String) -> Unit = {},
    isPageActive: Boolean = true,
    showToolbar: Boolean = true,
    showPagingHint: Boolean = true,
    selection: PlaylistBatchSelection? = null,
    selectionEnabled: Boolean = true,
    visibleSongsOverride: List<Pair<Int, Song>>? = null,
) {
    val busy by viewModel.busyKeys.collectAsStateWithLifecycle()
    val batchBusy by viewModel.batchBusy.collectAsStateWithLifecycle()
    val favorites = key(viewModel, source) {
        val states = remember { viewModel.songFavorites(source) }
        states.collectAsStateWithLifecycle(initialValue = CatalogSongFavorites(source)).value
    }
    val scroll = rememberLazyListState()
    val query = searchQuery.takeIf { searchActive }.orEmpty()
    val searching = query.isNotBlank()
    val visible = visibleSongsOverride ?: remember(state.items, query) { playlistVisibleSongs(state.items, query) }
    val arrival = Modifier.contentArrival(viewModel, hasContent = state.items.isNotEmpty(), loading = state.loading && !state.refreshing)
    val autoLoad by remember(scroll, state.loading, state.error, state.nextOffset, searching, isPageActive) {
        derivedStateOf {
            isPageActive && !searching && shouldAutoLoadCatalogPage(scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1,
                scroll.layoutInfo.totalItemsCount, state.loading, state.error, state.nextOffset != null)
        }
    }
    LaunchedEffect(autoLoad) { if (autoLoad) onLoadMore() }
    CatalogSearchPagingEffect(query.takeIf { isPageActive }.orEmpty(), state.loading, state.error, state.nextOffset, onLoadMore)
    LaunchedEffect(query) { scroll.scrollToItem(0) }
    Column(Modifier.fillMaxSize()) {
        if (showToolbar) CatalogCardToolbar(catalogLoadedSongsLabel(state.items.size, showPagingHint && state.nextOffset != null), selectionNote,
            searchActive && isPageActive, searchQuery, "搜索歌手歌曲", onSearchActiveChange, onSearchQueryChange)
        val pagingError = state.error ?: state.stalledReason
        if (searching) CatalogSearchProgress(visible.size, "首歌曲", state.loading || state.nextOffset != null, pagingError, onLoadMore)
        Box(Modifier.weight(1f)) {
            when {
                searching && visible.isEmpty() -> CatalogSearchEmpty("歌曲", state.loading || state.nextOffset != null, pagingError)
                state.loading && !state.refreshing && state.items.isEmpty() -> CatalogLoading("正在加载歌曲…")
                state.items.isEmpty() -> CatalogStatus(pagingError ?: emptyMessage,
                    onRetry = onLoadMore.takeIf { pagingError != null })
                else -> PlaylistGlassLazyColumn(Modifier.fillMaxSize().then(arrival), state = scroll, contentPadding = PaddingValues(bottom = 132.dp)) {
                    itemsIndexed(visible, key = { _, (_, song) -> song.platformRowKey() }, contentType = { _, _ -> "catalog_song" }) { visibleIndex, (originalIndex, song) ->
                        val liked = favorites.lookup(song)
                        val row: @Composable () -> Unit = {
                            AccountPlaylistSongRow(
                                song = song,
                                isFavorite = liked == true,
                                favoriteStatusKnown = liked != null,
                                busy = song.platformRowKey() in busy || batchBusy,
                                selectionMode = selection?.active == true,
                                onLongPress = if (selection != null && selectionEnabled) {
                                    { selection.startWith(originalIndex, song) }
                                } else null,
                                canStartPlayback = { !viewModel.playbackBusy.value && !viewModel.batchBusy.value },
                                canRemoveFromCurrent = false,
                                onPlay = { viewModel.play(song, onOpenPlayer) },
                                onPlayNext = { viewModel.playNext(song) },
                                onToggleFavorite = { viewModel.toggleFavorite(song, favorites) },
                                onAddToPlaylist = { onAddToPlaylist(song) },
                                onRemoveFromCurrent = {},
                            )
                        }
                        if (selection != null) {
                            PlaylistSelectableSongRow(selection, originalIndex, song, enabled = selectionEnabled, content = row)
                        } else {
                            row()
                        }
                        if (visibleIndex < visible.lastIndex) PlaylistSongDivider(palette, 80.dp)
                    }
                    item("catalog-song-footer") {
                        CatalogSectionFooter(state.loading, pagingError, state.nextOffset != null, onLoadMore)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CatalogAlbumSection(
    state: CatalogSectionState<CatalogAlbum>,
    palette: ListeningCardPalette,
    sort: CatalogAlbumSort,
    grid: Boolean,
    onSort: (CatalogAlbumSort) -> Unit,
    onToggleLayout: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenAlbum: (CatalogAlbum) -> Unit,
    searchActive: Boolean,
    searchQuery: String,
    isPageActive: Boolean = true,
) {
    val scroll = rememberLazyGridState()
    val motion = LocalSongMotion.current
    val animateLayout = motion.spatialMotionEnabled && isPageActive
    val motionDamping = .82f
    val motionStiffness = 440f
    val placement = if (animateLayout) motion.spatialSpring<IntOffset>(
        dampingRatio = motionDamping, stiffness = motionStiffness,
    ) else null
    val layoutProgress = animateFloatAsState(
        targetValue = if (grid) 1f else 0f,
        animationSpec = if (animateLayout) motion.spatialSpring(
            dampingRatio = motionDamping, stiffness = motionStiffness, visibilityThreshold = .0025f,
        ) else motion.direct(),
        label = "Artist album layout",
    )
    val query = searchQuery.takeIf { searchActive }.orEmpty()
    val searching = query.isNotBlank()
    val sorted = remember(state.items, sort) { sortedCatalogAlbums(state.items, sort) }
    val ordered = remember(sorted, query) { filterCatalogAlbums(sorted, query) }
    var scrollResetState by rememberSaveable(stateSaver = CatalogAlbumScrollResetState.Saver) {
        mutableStateOf(CatalogAlbumScrollResetState(query, sort))
    }
    val autoLoad by remember(scroll, state.loading, state.error, state.nextOffset, searching, isPageActive) {
        derivedStateOf {
            isPageActive && !searching && shouldAutoLoadCatalogPage(scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1,
                scroll.layoutInfo.totalItemsCount, state.loading, state.error, state.nextOffset != null)
        }
    }
    LaunchedEffect(autoLoad) { if (autoLoad) onLoadMore() }
    CatalogSearchPagingEffect(query.takeIf { isPageActive }.orEmpty(), state.loading, state.error, state.nextOffset, onLoadMore)
    LaunchedEffect(query, sort, state.loading, state.nextOffset) {
        val reset = catalogAlbumScrollReset(scrollResetState, query, sort,
            loading = state.loading, hasMore = state.nextOffset != null)
        scrollResetState = reset.state
        if (reset.scrollToStart) scroll.scrollToItem(0)
    }
    Column(Modifier.fillMaxSize()) {
        CatalogAlbumToolbar(state.items.size, palette, sort, grid, onSort, onToggleLayout)
        if (searching) CatalogSearchProgress(ordered.size, "张专辑", state.loading || state.nextOffset != null, state.error, onLoadMore)
        if (!searching && sort != CatalogAlbumSort.DEFAULT && state.nextOffset != null) {
            Text(if (state.error != null) "专辑尚未全部载入，重试后完成排序" else "正在补齐专辑以完成排序 · ${state.items.size} 张",
                Modifier.padding(horizontal = 22.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val arrival = Modifier.contentArrival(Unit, hasContent = state.items.isNotEmpty(), loading = state.loading)
        Box(Modifier.weight(1f)) {
    when {
        searching && ordered.isEmpty() -> CatalogSearchEmpty("专辑", state.loading || state.nextOffset != null, state.error)
        state.loading && state.items.isEmpty() -> CatalogLoading("正在加载专辑…")
        state.items.isEmpty() -> CatalogStatus(state.error ?: "暂未获取到这位歌手的专辑",
            onRetry = onLoadMore.takeIf { state.error != null })
        else -> LazyVerticalGrid(
            columns = if (grid) GridCells.Adaptive(132.dp) else GridCells.Fixed(1),
            state = scroll,
            modifier = Modifier.fillMaxSize().glassListViewport(scroll).then(arrival),
            contentPadding = PaddingValues(start = if (grid) 16.dp else 0.dp,
                end = if (grid) 16.dp else 0.dp, top = if (grid) 4.dp else 0.dp, bottom = 132.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(if (grid) 18.dp else 0.dp),
        ) {
            items(ordered, key = CatalogAlbum::stableKey) { album ->
                val artworkUrl by rememberUpdatedState(album.artworkUrl)
                val artwork = remember(album.stableKey) {
                    movableContentOf<Modifier, Dp> { modifier, cornerRadius ->
                        val uri = remember(artworkUrl) { artworkUrl?.takeIf(String::isNotBlank)?.let(Uri::parse) }
                        ArtworkImage(uri, modifier, cornerRadius = cornerRadius, fallbackSeed = album.stableKey)
                    }
                }
                Box(
                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = placement)
                        .graphicsLayer {
                            // A shared spring eases the change in item shape while the lazy layout moves its keys.
                            val progress = layoutProgress.value.coerceIn(0f, 1f)
                            val squeeze = 4f * progress * (1f - progress)
                            scaleX = 1f - .045f * squeeze
                            scaleY = 1f - .075f * squeeze
                        },
                ) {
                    if (grid) CatalogAlbumTile(album, artwork) { onOpenAlbum(album) }
                    else Column {
                        CatalogAlbumRow(album, artwork) { onOpenAlbum(album) }
                        if (album.stableKey != ordered.lastOrNull()?.stableKey) PlaylistSongDivider(palette, 80.dp)
                    }
                }
            }
            item("catalog-album-footer", span = { GridItemSpan(maxLineSpan) }) {
                CatalogSectionFooter(state.loading, state.error, state.nextOffset != null, onLoadMore)
            }
        }
    }
        }
    }
}

@Composable
private fun CatalogAlbumToolbar(
    albumCount: Int,
    palette: ListeningCardPalette,
    sort: CatalogAlbumSort,
    grid: Boolean,
    onSort: (CatalogAlbumSort) -> Unit,
    onToggleLayout: () -> Unit,
) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().heightIn(min = PageHeaderMetrics.TouchSize).padding(start = 18.dp, end = 10.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$albumCount 张专辑", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
            color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box {
            var sortMenu by remember { mutableStateOf(false) }
            val menuKey = remember { "catalog-album-sort:${java.util.UUID.randomUUID()}" }
            val visual = rememberSurfaceVisual()
            SideEffect { visual.foreground = visual }
            IconButton(onClick = { sortMenu = true }, trackSource = false,
                modifier = Modifier.size(PageHeaderMetrics.TouchSize).surfaceControlSource(visual, listOf(menuKey),
                    cornerRadius = PageHeaderMetrics.TouchSize / 2, embeddedIcon = true)) {
                Icon(Icons.AutoMirrored.Filled.Sort, "排列方式，当前${sort.label}",
                    Modifier.size(PageHeaderMetrics.IconSize).graphicsLayer {
                        val travel = visual.songRowGlyphTravel?.invoke()
                        val progress = travel?.progress ?: 0f
                        val returningBody = travel?.returningBodyProgress
                        val pull = if (returningBody == null) referenceCardSmoothPhase(progress, 0f, .22f)
                        else referenceCardSmoothPhase(returningBody, .035f, .24f)
                        alpha = 1f - if (returningBody == null) referenceCardSmoothPhase(progress, .13f, .32f)
                        else referenceCardSmoothPhase(returningBody, .07f, .38f)
                        scaleX = 1f - .22f * pull
                        scaleY = scaleX
                        translationX = (travel?.direction?.x ?: 0f) * size.width * .22f * pull
                        translationY = (travel?.direction?.y ?: 0f) * size.height * .22f * pull
                    }, tint = tint)
            }
            LiquidGlassDropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false },
                glassColor = palette.accent, ownerInline = true, returnTargetKey = menuKey,
                songRowFluidMorph = true, alignToAnchorEnd = true, anchorToReturnTarget = true,
                anchorOpensDown = true, sourceShadowElevationDp = 0f, paneTitle = "排列方式") {
                CatalogAlbumSort.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(option.label) },
                        trailingIcon = { if (option == sort) Icon(Icons.Filled.Check, "已选中", tint = palette.accent) },
                        modifier = Modifier.semantics { selected = option == sort },
                        onClick = { sortMenu = false; onSort(option) })
                }
            }
        }
        IconButton(onClick = onToggleLayout, trackSource = false, elasticTap = true,
            modifier = Modifier.size(PageHeaderMetrics.TouchSize)) {
            Icon(if (grid) Icons.Outlined.ViewAgenda else Icons.Outlined.GridView,
                if (grid) "切换为列表视图" else "切换为网格视图", Modifier.size(PageHeaderMetrics.IconSize), tint = tint)
        }
    }
}

@Composable
private fun CatalogAlbumTile(album: CatalogAlbum, artwork: @Composable (Modifier, Dp) -> Unit, onClick: () -> Unit) {
    val recordArtworkSource = rememberCatalogEntryClickSource(album.stableKey)
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = {
        recordArtworkSource()
        onClick()
    })
        .semantics { contentDescription = "${album.name}，${album.artistName}，查看专辑" }) {
        artwork(Modifier.fillMaxWidth().aspectRatio(1f)
            .catalogEntrySource(album.stableKey, cornerRadius = 16.dp, artworkOnly = true), 16.dp)
        Text(album.name, Modifier.fillMaxWidth().padding(top = 8.dp, start = 2.dp, end = 2.dp),
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(buildList {
            album.releaseDate?.takeIf(String::isNotBlank)?.take(4)?.let(::add)
            album.songCount?.takeIf { it > 0 }?.let { add("$it 首") }
        }.joinToString(" · ").ifBlank { album.artistName },
            Modifier.padding(top = 3.dp, start = 2.dp, end = 2.dp, bottom = 10.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CatalogAlbumRow(album: CatalogAlbum, artwork: @Composable (Modifier, Dp) -> Unit, onClick: () -> Unit) {
    // Match AccountPlaylistSongRow: cover, insets, typography and divider text baseline.
    Row(Modifier.fillMaxWidth().height(musicListRowHeight()).catalogEntrySource(album.stableKey).clickable(role = Role.Button, onClick = onClick)
        .padding(start = 16.dp, end = 4.dp,
            top = MusicListRowMetrics.VerticalPadding, bottom = MusicListRowMetrics.VerticalPadding),
        verticalAlignment = Alignment.CenterVertically) {
        artwork(Modifier.size(MusicListRowMetrics.ArtworkSize), 11.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(album.name, Modifier.fillMaxWidth().songMetadataMarquee(),
                style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(buildList {
                album.releaseDate?.takeIf(String::isNotBlank)?.let(::add)
                album.songCount?.takeIf { it > 0 }?.let { add("$it 首") }
            }.joinToString(" · ").ifBlank { album.artistName }, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        CatalogCollectionSourceMark(album.source, Modifier.testTag("catalog_album_row_source_mark"))
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.ChevronRight, "查看${album.name}", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun CatalogDescriptionSection(
    title: String,
    description: String,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    emptyMessage: String,
    source: MusicSource,
) {
    when {
        description.isBlank() -> {
            // This is a compact information card, without the full-page player's bottom reserve.
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (loading) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                Text(if (loading) "正在读取资料…" else error ?: emptyMessage,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!loading && error != null) TextButton(onClick = onRetry) { Text("重试") }
            }
        }
        else -> {
            // Measure paragraphs separately: a full biography must not be one oversized lazy item.
            val paragraphs = remember(description) {
                description.replace("\r\n", "\n").replace('\r', '\n')
                    .split('\n').map(String::trim).filter(String::isNotBlank)
            }
            PlaylistGlassLazyColumn(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 20.dp),
            ) {
                item("description-heading") {
                    Column(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 18.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface)
                        Text("资料来自${source.displayName}", Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                itemsIndexed(paragraphs, key = { index, _ -> "description-$index" }) { index, paragraph ->
                    Text(paragraph,
                        modifier = Modifier.fillMaxWidth().padding(bottom = if (index == paragraphs.lastIndex) 0.dp else 12.dp),
                        style = MaterialTheme.typography.bodyMedium, lineHeight = 24.sp,
                        color = MaterialTheme.colorScheme.onSurface)
                }
                if (error != null) item("description-error") { CatalogSectionFooter(false, error, false, onRetry) }
            }
        }
    }
}

@Composable
private fun CatalogSectionFooter(loading: Boolean, error: String?, hasMore: Boolean, onLoadMore: () -> Unit) {
    if (!loading && error == null && !hasMore) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(23.dp), strokeWidth = 2.dp)
            error != null -> {
                Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = onLoadMore) { Text("重试") }
            }
            hasMore -> Text("下滑继续加载", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CatalogLoading(label: String) {
    Column(Modifier.fillMaxSize().padding(bottom = 100.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
        Spacer(Modifier.height(13.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun CatalogStatus(message: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Column(modifier.fillMaxSize().padding(start = 28.dp, end = 28.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        onRetry?.let { TextButton(onClick = it, modifier = Modifier.padding(top = 10.dp)) { Text("重试") } }
    }
}

@Composable
internal fun CatalogPlaylistDialog(song: Song, glassColor: Color, viewModel: CatalogViewModel, onDismiss: () -> Unit) {
    key(viewModel, song.platformRowKey()) {
        if (song.source == MusicSource.NETEASE) {
            PlayerPlaylistPicker(viewModel::writableNeteasePlaylists) { displayed, refresh, current ->
                val owner = displayed.owner
                NeteaseAddToPlaylistDialog(
                    playlists = displayed.rows,
                    loading = displayed.loading,
                    onRefresh = refresh,
                    onAddTo = { id ->
                        val target = displayed.currentRow(current(), id) { it.id }
                        if (owner != null && target != null) {
                            viewModel.addToPlaylist(target, song, owner)
                        }
                        onDismiss()
                    },
                    onDismiss = onDismiss,
                    song = song,
                    glassColor = glassColor,
                    errorMessage = displayed.errorMessage,
                    allowCreate = owner != null,
                    expectedOwner = owner,
                )
            }
        } else {
            PlayerPlaylistPicker({ viewModel.writablePlatformPlaylists(song, it) }) { displayed, refresh, current ->
                val owner = displayed.owner
                PlatformAddToPlaylistDialog(
                    source = song.source,
                    playlists = displayed.rows,
                    loading = displayed.loading,
                    onAddTo = { selected ->
                        val target = displayed.currentRow(current(), selected.id) { it.id }
                        if (owner != null && target != null) {
                            viewModel.addToPlaylist(target, song, owner)
                        }
                        onDismiss()
                    },
                    onRefresh = refresh,
                    onDismiss = onDismiss,
                    song = song,
                    glassColor = glassColor,
                    errorMessage = displayed.errorMessage,
                    emptyMessage = "没有可写入的歌单",
                    allowCreate = owner != null,
                    expectedOwner = owner,
                )
            }
        }
    }
}

@Composable
internal fun CatalogBatchPlaylistDialog(
    songs: List<Song>,
    glassColor: Color,
    viewModel: CatalogViewModel,
    onCompleted: () -> Unit,
    onDismiss: () -> Unit,
) {
    val first = songs.firstOrNull() ?: return
    val source = first.source
    key(viewModel, source, first.platformRowKey(), songs.size) {
        if (source == MusicSource.NETEASE) {
            PlayerPlaylistPicker(viewModel::writableNeteasePlaylists) { displayed, refresh, current ->
                val owner = displayed.owner
                NeteaseAddToPlaylistDialog(
                    playlists = displayed.rows,
                    loading = displayed.loading,
                    onRefresh = refresh,
                    onAddTo = { id ->
                        val target = displayed.currentRow(current(), id) { it.id }
                        onDismiss()
                        if (owner != null && target != null) {
                            viewModel.addBatchToPlaylist(target, songs, onCompleted, expectedOwner = owner)
                        }
                    },
                    onDismiss = onDismiss,
                    song = null,
                    glassColor = glassColor,
                    errorMessage = displayed.errorMessage,
                    allowCreate = owner != null,
                    expectedOwner = owner,
                )
            }
        } else {
            PlayerPlaylistPicker({ viewModel.writablePlatformPlaylists(first, it) }) { displayed, refresh, current ->
                val owner = displayed.owner
                PlatformAddToPlaylistDialog(
                    source = source,
                    playlists = displayed.rows,
                    loading = displayed.loading,
                    onAddTo = { selected ->
                        val target = displayed.currentRow(current(), selected.id) { it.id }
                        onDismiss()
                        if (owner != null && target != null) {
                            viewModel.addBatchToPlaylist(target, songs, onCompleted, expectedOwner = owner)
                        }
                    },
                    onRefresh = refresh,
                    onDismiss = onDismiss,
                    song = null,
                    glassColor = glassColor,
                    errorMessage = displayed.errorMessage,
                    emptyMessage = "没有可写入的歌单",
                    allowCreate = owner != null,
                    expectedOwner = owner,
                )
            }
        }
    }
}

@Composable
internal fun CatalogIncompleteDownloadDialog(
    incomplete: CatalogLoadAllResult.Incomplete,
    glassColor: Color,
    onRetry: () -> Unit,
    onDownloadLoaded: (List<Song>) -> Unit,
    onDismiss: () -> Unit,
) {
    val loadedCount = incomplete.loadedSongs.size
    if (loadedCount == 0) {
        LiquidGlassConfirmDialog(
            title = "歌曲列表尚未全部加载",
            message = "${incomplete.reason}\n\n当前尚未加载到可下载歌曲，请检查网络后重试。",
            confirmLabel = "重试加载",
            dismissLabel = "取消",
            glassColor = glassColor,
            compact = false,
            confirmButtonModifier = Modifier.testTag("catalog_incomplete_download_retry"),
            dismissButtonModifier = Modifier.testTag("catalog_incomplete_download_cancel"),
            onConfirm = onRetry,
            onDismiss = onDismiss,
        )
        return
    }
    LiquidGlassDialogFrame(
        title = "歌曲列表尚未全部加载",
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = true,
        headerTitleMaxLines = 2,
        motionKind = SourceSurfaceKind.PANEL,
    ) {
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = "${incomplete.reason}\n\n当前已加载 $loadedCount 首歌曲。你可以重试继续加载剩余曲目，或仅下载已加载部分。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UpdateActionButton(
                label = "重试加载",
                onClick = glassCommittedAction(onRetry),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("catalog_incomplete_download_retry"),
                containerColor = Color.Transparent,
                borderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.20f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
            UpdateActionButton(
                label = "下载已加载 ($loadedCount 首)",
                onClick = glassCommittedAction { onDownloadLoaded(incomplete.loadedSongs) },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("catalog_incomplete_download_confirm"),
                containerColor = SoftLiquidActiveTint.copy(alpha = 0.20f),
                borderColor = SoftLiquidActiveTint.copy(alpha = 0.52f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
