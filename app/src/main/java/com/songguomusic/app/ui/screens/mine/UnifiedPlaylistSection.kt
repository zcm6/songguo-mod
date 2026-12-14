package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.screens.catalog.catalogEntrySource
import com.songguomusic.app.ui.motion.LibraryCardSourceKey
import com.songguomusic.app.ui.motion.LocalPagerTapRecovery
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.playlistCardSourceKey
import com.songguomusic.app.ui.motion.playlistArtworkSourceKey
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget

import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import com.songguomusic.app.ui.components.songMetadataMarquee
import androidx.compose.foundation.border
import com.songguomusic.app.ui.motion.rootPagerAwareClickable as clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LibraryMusic
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.LibraryCategory
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.MusicListRowMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.musicListRowStride
import com.songguomusic.app.ui.components.PlatformLogo
import com.songguomusic.app.ui.components.CatalogCollectionSourceMark
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.ui.components.SoftLiquidActiveOnLight
import com.songguomusic.app.ui.components.platformVisualStyle
import com.songguomusic.app.ui.components.playlistGradient
import com.songguomusic.app.ui.components.glassCardSegment
import com.songguomusic.app.ui.components.tintedGlassCard
import com.songguomusic.app.ui.components.tintedGlassSurfaceColors
import com.songguomusic.app.ui.screens.home.ListeningCardPalette

@Composable
internal fun UnifiedPlaylistEmptyState(
    palette: ListeningCardPalette,
    modifier: Modifier = Modifier,
    message: String = "这里还没有歌单",
    connectedHeader: Boolean = false,
    groupedSurface: Boolean = false,
    onAction: (() -> Unit)? = null,
    actionLabel: String = "登录",
    actionTag: String = "library_source_login",
    actionEnabled: Boolean = true,
) {
    val shape = RoundedCornerShape(topStart = if (connectedHeader) 0.dp else 24.dp,
        topEnd = if (connectedHeader) 0.dp else 24.dp, bottomStart = 24.dp, bottomEnd = 24.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (groupedSurface) Modifier else Modifier.tintedGlassCard(tintedGlassSurfaceColors(palette.backgroundColors), palette.accent, shape,
                segment = if (connectedHeader) com.songguomusic.app.ui.components.GlassCardSegment.BOTTOM else com.songguomusic.app.ui.components.GlassCardSegment.WHOLE,
                role = GlassRenderRole.CONTENT))
            .padding(horizontal = 16.dp, vertical = 28.dp),
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onAction != null) {
            TextButton(onClick = onAction, enabled = actionEnabled, modifier = Modifier.testTag(actionTag)) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
internal fun UnifiedPlaylistHeader(
    selectedCategory: LibraryCategory,
    onSelectCategory: (LibraryCategory) -> Unit,
    selectedSource: MusicSource?,
    onCreatePlaylist: (MusicSource) -> Unit,
    modifier: Modifier = Modifier,
    isPageActive: Boolean = true,
    scopedSourceName: String? = null,
    pluginCreationSupported: Boolean = false,
    creationAvailable: Boolean = true,
) {
    val creationSource = playlistCreationTarget(selectedSource)
    val creationSupported = if (creationSource == MusicSource.PLUGIN) pluginCreationSupported
        else supportsPlaylistCreation(creationSource)
    val creationSourceName = scopedSourceName ?: creationSource.displayName
    val wall = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current
    val motion = LocalSongMotion.current
    ProvideSongChromePlaybackMaterial(source = wall, dark = !LocalGlassDarkInk.current,
        reducedMotion = !motion.spatialMotionEnabled) {
        BoxWithConstraints(modifier.fillMaxWidth()) {
            val gap = 6.dp
            // On narrow displays, share width evenly after the lens's own 8dp inset.
            val slots = LibraryCategory.entries.size + 1
            val actionWidth = ((maxWidth - gap - 8.dp) / slots).coerceIn(0.dp, PageHeaderMetrics.TouchSize)
            Row(
                Modifier.fillMaxWidth().onboardingAnchor("library_tabs", enabled = isPageActive).testTag("library_header_controls"),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LibraryCategoryTabs(
                    selectedCategory = selectedCategory,
                    onSelect = onSelectCategory,
                    enabled = isPageActive,
                    modifier = Modifier.weight(1f),
                )
                val creationCapabilityEnabled = creationAvailable && creationSupported
                LibraryCreatePlaylistAction(
                    onCreate = { onCreatePlaylist(creationSource) },
                    createEnabled = isPageActive && creationCapabilityEnabled,
                    visuallyEnabled = creationCapabilityEnabled,
                    createDescription = when {
                        !creationAvailable -> "登录${creationSourceName}后可新建歌单"
                        !creationSupported -> "${creationSourceName}暂不支持新建歌单"
                        creationSource == MusicSource.LOCAL -> "新建本地歌单"
                        else -> "新建${creationSourceName}歌单"
                    },
                    actionWidth = actionWidth,
                )
            }
        }
    }
}

private val PlaylistRowMiddleSemantics = playlistRowShapeSemantics(0.dp, 0.dp)
private val PlaylistRowFirstSemantics = playlistRowShapeSemantics(24.dp, 0.dp)
private val PlaylistRowLastSemantics = playlistRowShapeSemantics(0.dp, 24.dp)
private val PlaylistRowSingleSemantics = playlistRowShapeSemantics(24.dp, 24.dp)

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun playlistRowShapeSemantics(top: Dp, bottom: Dp): Modifier {
    val outline = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
    return Modifier.semantics { shape = outline }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UnifiedPlaylistRow(
    item: UnifiedPlaylistUiModel,
    index: Int,
    itemCount: Int,
    palette: ListeningCardPalette,
    onOpen: (UnifiedPlaylistUiModel) -> Unit,
    onRename: (UnifiedPlaylistUiModel) -> Unit,
    onDelete: (UnifiedPlaylistUiModel) -> Unit,
    modifier: Modifier = Modifier,
    lifted: Boolean = false,
    connectedHeader: Boolean = false,
    groupedSurface: Boolean = false,
    isPageActive: Boolean = true,
) {
    var menuExpanded by remember(item.stableKey) { mutableStateOf(false) }
    if (!isPageActive && menuExpanded) SideEffect { menuExpanded = false }
    val dragging = lifted
    val enabled = item.destination != null
    val pageSourceKey = when (val target = item.destination) {
        is PlaylistDestination.LocalPlaylist -> playlistCardSourceKey(MusicSource.LOCAL.name, target.id.toString())
        is PlaylistDestination.NeteasePlaylist -> playlistCardSourceKey(MusicSource.NETEASE.name, target.id.toString())
        is PlaylistDestination.Platform -> playlistCardSourceKey(target.playlist.source.name, target.playlist.id)
        PlaylistDestination.LocalLibrary -> LibraryCardSourceKey
        else -> null
    }
    val catalogKey = when (val target = item.destination) {
        is PlaylistDestination.Artist -> target.artist.stableKey
        is PlaylistDestination.Album -> target.album.stableKey
        else -> null
    }
    val artworkPageKey = pageSourceKey ?: catalogKey?.takeIf { item.source == MusicSource.LOCAL }?.let { "catalog:$it" }
    val roundTop = index == 0 && !connectedHeader
    val roundBottom = index == itemCount - 1
    val rowSurface = if (groupedSurface && !dragging) {
        // The group draws the glass. Retain the zero-alpha border's accessibility outline.
        when {
            roundTop && roundBottom -> PlaylistRowSingleSemantics
            roundTop -> PlaylistRowFirstSemantics
            roundBottom -> PlaylistRowLastSemantics
            else -> PlaylistRowMiddleSemantics
        }
    } else {
        val lift = if (dragging) com.songguomusic.app.ui.components.LocalRowLiftProgress.current().coerceIn(0f, 1f) else 0f
        val top = (if (roundTop) 24f else 0f) * (1f - lift) + 18f * lift
        val bottom = (if (roundBottom) 24f else 0f) * (1f - lift) + 18f * lift
        val shape = RoundedCornerShape(topStart = top.dp, topEnd = top.dp, bottomStart = bottom.dp, bottomEnd = bottom.dp)
        Modifier.tintedGlassCard(
            colors = tintedGlassSurfaceColors(palette.backgroundColors),
            accent = palette.accent,
            shape = shape,
            segment = glassCardSegment(index + if (connectedHeader) 1 else 0, itemCount + if (connectedHeader) 1 else 0, dragging),
            role = if (dragging) GlassRenderRole.LIFTED else GlassRenderRole.CONTENT,
        ).border(1.dp, palette.accent.copy(alpha = 0.40f * lift), shape)
    }
    val rowVisual = rememberSurfaceVisual(recordOnDemand = true)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(musicListRowStride())
            .onboardingAnchor("library_first_playlist", enabled = isPageActive && index == 0)
            .then(if (pageSourceKey != null && enabled && !dragging) Modifier
                .armSurfaceVisualOnTouch(rowVisual)
                .surfaceReturnTarget(pageSourceKey, cornerRadius = 0.dp, visualOverride = rowVisual)
                .testTag("card_page_source_$pageSourceKey") else Modifier)
            .then(rowSurface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = MusicListRowMetrics.DividerThickness)
                .then(if (catalogKey != null) Modifier.catalogEntrySource(catalogKey) else Modifier)
                .testTag("library_row_${when (item.destination) {
                    is PlaylistDestination.Artist -> "artist"
                    is PlaylistDestination.Album -> "album"
                    PlaylistDestination.LocalLibrary -> "library"
                    else -> "playlist"
                }}_$index")
                .clickable(enabled = enabled) { onOpen(item) }
                .padding(horizontal = 10.dp, vertical = MusicListRowMetrics.VerticalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlaylistArtwork(item, artworkPageKey?.let(::playlistArtworkSourceKey), sourceEnabled = isPageActive && !dragging,
                recordingOwner = if (pageSourceKey != null && enabled && !dragging) rowVisual else null)
            androidx.compose.foundation.layout.Column(
                modifier = Modifier.weight(1f).padding(start = 12.dp, end = 12.dp),
            ) {
                Text(
                    item.name,
                    modifier = Modifier.fillMaxWidth().clipToBounds().songMetadataMarquee(iterations = 3, preserveLayoutDuringDecorativePause = true),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                val detail = item.rowDescription()
                if (detail.isNotBlank()) {
                    Text(
                        detail,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val plugin = (item.destination as? PlaylistDestination.Platform)?.playlist
                ?.takeIf { item.source == MusicSource.PLUGIN }
            CatalogCollectionSourceMark(
                source = item.source,
                modifier = Modifier.testTag("library_row_source_mark"),
                selection = musicSourceMarkSelection(item.source, plugin?.platformData?.get("pluginId")),
                label = plugin?.platformData?.get("pluginName")?.takeIf(String::isNotBlank) ?: item.source.displayName,
            )
            Spacer(Modifier.width(5.dp))
            if (item.localEntity != null) {
                Box {
                    val menuKey = "library-playlist-actions:${LocalSurfaceOwner.current}:${item.stableKey}"
                    val source = rememberSurfaceVisual(recordOnDemand = true)
                    val glyph = rememberSurfaceVisual(recordOnDemand = true)
                    SideEffect {
                        source.foreground = glyph
                        glyph.recordingOwner = source
                    }
                    IconButton(onClick = { menuExpanded = true }, trackSource = false,
                        modifier = Modifier.size(36.dp).armSurfaceVisualOnTouch(source)
                            .surfaceControlSource(source, listOf(menuKey), cornerRadius = 18.dp, embeddedIcon = true)) {
                        Box(Modifier.fillMaxSize().recordSurfaceVisual(glyph), contentAlignment = Alignment.Center) {
                            com.songguomusic.app.ui.components.SongRowMoreGlyph(source, contentDescription = "${item.name}歌单菜单")
                        }
                    }
                    if (isPageActive) CompositionLocalProvider(LocalPagerTapRecovery provides null) {
                        LiquidGlassDropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false },
                            ownerInline = true, returnTargetKey = menuKey, anchorOpensDown = true,
                            sourceShadowElevationDp = 0f, songRowFluidMorph = true, referenceChildCards = true) {
                            DropdownMenuItem(
                                text = { Text("重命名") },
                                leadingIcon = { Icon(Icons.Filled.Edit, null) },
                                onClick = { menuExpanded = false; onRename(item) },
                            )
                            DropdownMenuItem(
                                text = { Text("删除") },
                                leadingIcon = { Icon(Icons.Filled.Delete, null) },
                                onClick = { menuExpanded = false; onDelete(item) },
                            )
                        }
                    }
                }
            } else if (enabled) {
                Icon(
                    Icons.Filled.ChevronRight,
                    contentDescription = "打开${item.name}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Spacer(Modifier.width(24.dp))
            }
        }
        if (index < itemCount - 1 && !dragging) {
            HorizontalDivider(
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(start = 74.dp, end = 16.dp),
                thickness = MusicListRowMetrics.DividerThickness,
                color = palette.accentMuted.copy(alpha = 0.24f),
            )
        }
    }
}

@Composable
private fun PlaylistArtwork(
    item: UnifiedPlaylistUiModel,
    artworkKey: String?,
    sourceEnabled: Boolean,
    recordingOwner: com.songguomusic.app.ui.motion.SurfaceVisual? = null,
) {
    if (item.artworkUrl.isNotBlank()) {
        val uri = remember(item.artworkUrl) { Uri.parse(item.artworkUrl) }
        var realArtworkReady by remember(item.stableKey, uri) { mutableStateOf(false) }
        val corner = if (item.destination is PlaylistDestination.Artist) 50.dp else 12.dp
        // Clip the library thumbnail outside its recording, so flight can use its real square pixels.
        val source = if (artworkKey == null) Modifier else Modifier.clip(RoundedCornerShape(corner))
            .surfaceReturnTarget(artworkKey, enabled = sourceEnabled && realArtworkReady,
                cornerRadius = corner, artworkOnly = true, artworkUri = uri,
                recordingOwner = recordingOwner)
        ArtworkImage(
            uri = uri,
            modifier = Modifier.size(MusicListRowMetrics.ArtworkSize).then(source),
            cornerRadius = if (artworkKey == null) corner else 0.dp,
            fallbackSeed = item.stableKey,
            onLoadSuccess = if (artworkKey == null) null else ({ realArtworkReady = true }),
        )
        return
    }
    PlaylistPlaceholderArtwork(item.stableKey, Modifier.size(MusicListRowMetrics.ArtworkSize),
        localLibrary = item.destination == PlaylistDestination.LocalLibrary)
}

@Composable
internal fun PlaylistPlaceholderArtwork(
    stableKey: String,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 12.dp,
    localLibrary: Boolean = false,
) {
    val localFavorites = stableKey == "LOCAL:$FAVORITES_PLAYLIST_ID"
    val background = when {
        localLibrary -> platformVisualStyle(MusicSource.LOCAL).backgroundBrush
        localFavorites -> androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(Color(0xFFE9D9D7), Color(0xFFF1E8E1)))
        else -> playlistGradient(stableKey.hashCode().toLong())
    }
    Box(modifier.background(background, RoundedCornerShape(cornerRadius)),
        contentAlignment = Alignment.Center) {
        when {
            localLibrary -> PlatformLogo(MusicSource.LOCAL, Modifier.size(29.dp), null)
            localFavorites -> Icon(Icons.Filled.Favorite, null, tint = SoftLiquidActiveOnLight, modifier = Modifier.size(26.dp))
            else -> Icon(Icons.Filled.LibraryMusic, null, tint = Color.White, modifier = Modifier.size(25.dp))
        }
    }
}

