package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.ui.theme.songTextColor
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.components.LocalLiquidGlassMaterialMode
import androidx.compose.ui.platform.testTag
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Person
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import com.songguomusic.app.util.ArtworkRequest
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton
import com.songguomusic.app.ui.components.AccountPlaylistSongRow
import com.songguomusic.app.ui.components.onboardingAnchor
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.util.CoverSaveCategory
import com.songguomusic.app.util.saveCoverImageToAppFolder
import kotlinx.coroutines.launch
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.components.LocalDemoGlassBackgroundCoverage
import com.songguomusic.app.ui.components.LocalDemoGlassRasterScale
import com.songguomusic.app.ui.components.clearLiquidGlass
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.songguomusic.app.data.remote.catalog.qqPlaybackPayFlag
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.CatalogCollectionSourceMark
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalLiquidGlassColor
import com.songguomusic.app.ui.components.TintedGlassContent
import com.songguomusic.app.ui.components.PlaybackGlassBackground
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.ui.components.withAutoGlassReadability
import com.songguomusic.app.ui.components.playbackGlassParameters
import com.songguomusic.app.ui.glass.DemoContinuousShape
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.components.tintedGlassCard
import com.songguomusic.app.ui.components.tintedGlassSurfaceColors
import com.songguomusic.app.ui.screens.home.ListeningCardPalette

internal class PlaylistOverflowAction private constructor(
    val label: String,
    val enabled: Boolean,
    val destructive: Boolean,
    val executeImmediately: Boolean,
    val playback: PlaylistOverflowPlayback?,
    val onClick: () -> Unit,
) {
    constructor(
        label: String,
        enabled: Boolean = true,
        destructive: Boolean = false,
        executeImmediately: Boolean = false,
        onClick: () -> Unit,
    ) : this(label, enabled, destructive, executeImmediately, null, onClick)

    constructor(label: String, enabled: Boolean, playback: PlaylistOverflowPlayback) :
        this(label, enabled, false, true, playback, { playback.start(playback.openPlayer) })
}

internal class PlaylistOverflowPlayback(
    val start: (onStarted: () -> Unit) -> Unit,
    val openPlayer: () -> Unit,
)

/** Audio and menu retirement may finish in either order, under the same playlist owner. */
internal class PlaylistMenuPlaybackGate {
    private class Request(val openPlayer: () -> Unit) {
        var playbackStarted = false
        var menuSettled = false
    }

    private var request: Request? = null

    fun begin(openPlayer: () -> Unit): () -> Unit {
        val accepted = Request(openPlayer)
        request = accepted
        return {
            if (request === accepted) {
                accepted.playbackStarted = true
                openIfReady(accepted)
            }
        }
    }

    fun menuSettled() {
        val accepted = request ?: return
        accepted.menuSettled = true
        openIfReady(accepted)
    }

    fun cancel() { request = null }

    private fun openIfReady(accepted: Request) {
        if (accepted.playbackStarted && accepted.menuSettled) {
            request = null
            accepted.openPlayer()
        }
    }
}

internal fun canDeleteLocalPlaylist(playlistId: Long, playlistExists: Boolean): Boolean =
    playlistExists && playlistId != FAVORITES_PLAYLIST_ID

internal enum class NeteasePlaylistActionKind {
    DELETE,
    UNSUBSCRIBE,
}

internal fun neteasePlaylistActionKind(
    owned: Boolean,
    favorite: Boolean,
): NeteasePlaylistActionKind? = when {
    favorite -> null
    owned -> NeteasePlaylistActionKind.DELETE
    else -> NeteasePlaylistActionKind.UNSUBSCRIBE
}

internal fun canDeletePlatformPlaylist(
    source: MusicSource,
    playlistId: String,
    platformData: Map<String, String>,
    owned: Boolean,
    writable: Boolean,
    favorite: Boolean,
): Boolean {
    if (source == MusicSource.PLUGIN) return owned && !favorite && platformData["pluginCanDelete"] == "true"
    if (!owned || !writable || favorite) return false
    val deleteId = when (source) {
        MusicSource.QQ -> platformData["dirid"]
            ?: playlistId.removePrefix(QQ_DIRECTORY_PREFIX).takeIf { playlistId.startsWith(QQ_DIRECTORY_PREFIX) }
        MusicSource.KUGOU -> platformData["listid"]
            ?: playlistId.removePrefix(KUGOU_CLOUD_LIST_PREFIX)
                .takeIf { playlistId.startsWith(KUGOU_CLOUD_LIST_PREFIX) }
        MusicSource.QISHUI -> platformData["qishuiNativePlaylistId"]
            ?.takeIf { platformData["qishuiPlaylistType"] in setOf("2", "3", "11") }
        MusicSource.BODIAN -> com.songguomusic.app.data.remote.parseBodianPlaylistId(playlistId)?.rawId
        else -> null
    }
    return deleteId.isPositiveNumericId()
}

internal fun canEditPlatformPlaylist(
    source: MusicSource,
    owned: Boolean,
    writable: Boolean,
    favorite: Boolean,
): Boolean = (source == MusicSource.BODIAN || source == MusicSource.QISHUI) && owned && writable && !favorite

private fun String?.isPositiveNumericId(): Boolean {
    val normalized = this?.trim().orEmpty()
    return normalized.isNotEmpty() &&
        normalized.all(Char::isDigit) &&
        normalized.toLongOrNull()?.let { it > 0L } == true
}

private const val QQ_DIRECTORY_PREFIX = "profile:dir:"
private const val KUGOU_CLOUD_LIST_PREFIX = "cloudlist:"

@Composable
internal fun PlaylistDetailTopBar(
    searchActive: Boolean,
    searchQuery: String,
    onSearchActiveChange: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    overflowActions: List<PlaylistOverflowAction>,
    menuGlassColor: Color = LocalLiquidGlassColor.current,
    modifier: Modifier = Modifier,
    showSearch: Boolean = true,
    glassControls: Boolean = showSearch,
    searchLabel: String = "搜索歌单内歌曲",
) {
    if (glassControls) {
        PlaylistTopBarMorph(searchActive, searchQuery, onSearchActiveChange, onSearchQueryChange,
            onBack, overflowActions, menuGlassColor, modifier, showSearch, searchLabel)
        return
    }
    var overflowExpanded by remember { mutableStateOf(false) }
    val effectiveSearchActive = showSearch && searchActive
    val focusRequester = remember { FocusRequester() }
    val pickerOwner = com.songguomusic.app.ui.screens.catalog.LocalArtistPickerPlaybackOwner.current
    val pickerOwnsSource = pickerOwner != null && pickerOwner == com.songguomusic.app.ui.motion.LocalSurfaceOwner.current
    val keyboardController = LocalSoftwareKeyboardController.current

    BackHandler(enabled = effectiveSearchActive) {
        onSearchQueryChange("")
        onSearchActiveChange(false)
        keyboardController?.hide()
    }

    LaunchedEffect(searchActive, showSearch) {
        // Restoring a covered source must not reclaim focus from its artist picker.
        // Keep the key tied to search activation, so closing the picker does not reopen IME.
        if (effectiveSearchActive && !pickerOwnsSource) focusRequester.requestFocus()
    }

    val header = LocalPlaylistHeaderCollapse.current
    val showCollapsedTitle by remember(header, effectiveSearchActive) {
        derivedStateOf { !effectiveSearchActive && header != null && header.titleProgress >= 1f }
    }
    Box(modifier.fillMaxWidth().height(52.dp)) {
        // Never show a second copy while the expanded title is still on screen.
        if (showCollapsedTitle && header != null) {
            Box(Modifier.fillMaxSize().padding(horizontal = PageCardMetrics.HorizontalPadding +
                (if (showSearch) PageHeaderMetrics.TouchSize * 2 else PageHeaderMetrics.TouchSize)), contentAlignment = Alignment.Center) {
                Text(header.title, Modifier.fillMaxWidth().songMetadataMarquee()
                    .graphicsLayer { alpha = header.titleProgress }.testTag("playlist_collapsed_title"),
                    style = playlistCompactTitleStyle().withAutoGlassReadability(
                        androidx.compose.material3.LocalContentColor.current),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    maxLines = 1, overflow = TextOverflow.Clip)
            }
        }
    Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = PageCardMetrics.HorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                if (effectiveSearchActive) {
                    onSearchQueryChange("")
                    onSearchActiveChange(false)
                    keyboardController?.hide()
                } else {
                    onBack()
                }
            },
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", Modifier.size(PageHeaderMetrics.IconSize))
        }

        if (effectiveSearchActive) {
            val fieldShape = RoundedCornerShape(20.dp)
            BasicTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = songTextColor(MaterialTheme.colorScheme.onSurface),
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboardController?.hide() }),
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .focusRequester(focusRequester)
                    .clip(fieldShape)
                    .then(if (LocalLiquidGlassMaterialMode.current != null) Modifier.clearLiquidGlass(
                        fieldShape,
                        role = com.songguomusic.app.ui.glass.UiLayerSpec.FloatingControlRole,
                    )
                        else Modifier.background(Color.White.copy(alpha = 0.10f))
                            .border(1.dp, Color.White.copy(alpha = 0.46f), fieldShape))
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (searchQuery.isBlank()) {
                            Text(
                                searchLabel,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            )
                        }
                        innerTextField()
                    }
                },
            )
            IconButton(
                onClick = {
                    onSearchQueryChange("")
                    onSearchActiveChange(false)
                    keyboardController?.hide()
                },
            ) {
                Icon(Icons.Filled.Close, "关闭搜索", Modifier.size(PageHeaderMetrics.IconSize))
            }
        } else {
            Spacer(Modifier.weight(1f))
            if (showSearch) {
                IconButton(onClick = { onSearchActiveChange(true) }) {
                    Icon(Icons.Filled.Search, searchLabel, Modifier.size(PageHeaderMetrics.IconSize))
                }
            }
            if (overflowActions.isNotEmpty()) {
                Box {
                    val moreKey = remember { "playlist-toolbar-more:${java.util.UUID.randomUUID()}" }
                    val moreVisual = rememberSurfaceVisual()
                    SideEffect { moreVisual.foreground = moreVisual }
                    IconButton(onClick = { overflowExpanded = true }, trackSource = false,
                        modifier = Modifier.surfaceControlSource(moreVisual, listOf(moreKey), 24.dp, embeddedIcon = true)) {
                        Icon(Icons.Filled.MoreVert, "更多", Modifier.size(PageHeaderMetrics.IconSize))
                    }
                    LiquidGlassDropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                        glassColor = menuGlassColor,
                        returnTargetKey = moreKey,
                        ownerInline = true,
                    ) {
                        overflowActions.forEach { action ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = action.label,
                                        color = when {
                                            !action.destructive -> Color.Unspecified
                                            action.enabled -> Color(0xFFC94135)
                                            else -> Color(0xFFC94135).copy(alpha = 0.38f)
                                        },
                                    )
                                },
                                enabled = action.enabled,
                                onClick = {
                                    overflowExpanded = false
                                    action.onClick()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
}

internal class CoverSaveController(
    val requestConfirm: () -> Unit,
    val saveDirectly: () -> Unit,
    val overflowAction: PlaylistOverflowAction,
)

@Composable
internal fun rememberCoverSaveController(
    coverUri: Uri?,
    title: String,
    category: CoverSaveCategory,
    palette: ListeningCardPalette,
): CoverSaveController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmVisible by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val latestUri by androidx.compose.runtime.rememberUpdatedState(coverUri)
    val latestTitle by androidx.compose.runtime.rememberUpdatedState(title)

    fun saveNow() {
        val targetUri = latestUri ?: return
        if (saving) return
        saving = true
        scope.launch {
            try {
                val result = saveCoverImageToAppFolder(context, targetUri, latestTitle, category)
                result.onSuccess { saved ->
                    AppNoticeCenter.post("封面已保存至 ${saved.displayFolder}")
                }.onFailure {
                    AppNoticeCenter.post("封面保存失败，请稍后重试", failure = true)
                }
            } finally {
                saving = false
            }
        }
    }

    if (confirmVisible && coverUri != null) {
        LiquidGlassConfirmDialog(
            title = "保存封面",
            message = "将当前${category.displayLabel}封面原图保存到 松果SONG/${category.folderName}？",
            confirmLabel = "保存",
            dismissLabel = "取消",
            confirmEnabled = !saving,
            glassColor = palette.accent,
            onConfirm = {
                confirmVisible = false
                saveNow()
            },
            onDismiss = { confirmVisible = false },
        )
    }

    return CoverSaveController(
        requestConfirm = { if (latestUri != null && !saving) confirmVisible = true },
        saveDirectly = ::saveNow,
        overflowAction = PlaylistOverflowAction(
            label = "保存封面",
            enabled = coverUri != null && !saving,
            onClick = ::saveNow,
        ),
    )
}

@Composable
internal fun PlaylistDetailHero(
    artworkUri: Uri?, fallbackSeed: Any, title: String, source: MusicSource,
    creatorLabel: String, metadataLabel: String,
    canPlay: Boolean, onPlayAll: () -> Unit, onShuffle: () -> Unit,
    modifier: Modifier = Modifier, songs: List<Song> = emptyList(), accountAvatarUri: Uri? = null,
    sourceSelection: String = musicSourceMarkSelection(source), sourceLabel: String = source.displayName,
    onLongPressCover: (() -> Unit)? = null,
    heroDetails: (@Composable () -> Unit)? = null,
) {
    PlaylistDetailHero(title, modifier, onLongPressCover) {
        if (heroDetails != null) {
            heroDetails()
        } else {
            val creator = creatorLabel.takeIf { it.isNotBlank() && it != sourceLabel && it != source.displayName }
            Row(
                Modifier.padding(horizontal = PageCardMetrics.HorizontalPadding).padding(top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                CatalogCollectionSourceMark(
                    source = source,
                    modifier = Modifier.testTag("playlist_hero_source_mark"),
                    selection = sourceSelection,
                    label = sourceLabel,
                )
                if (accountAvatarUri != null) {
                    ArtworkImage(uri = accountAvatarUri, fallbackSeed = "account:${source.name}",
                        cornerRadius = 9.dp, modifier = Modifier.size(18.dp).clip(CircleShape))
                } else if (creator != null) {
                    Icon(Icons.Filled.Person, contentDescription = "账号头像", Modifier.size(18.dp))
                }
                if (creator != null) {
                    Text(creator, modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodySmall.withAutoGlassReadability(MaterialTheme.colorScheme.onSurfaceVariant),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun PlaylistDetailHero(
    title: String,
    modifier: Modifier = Modifier,
    onLongPressCover: (() -> Unit)? = null,
    details: @Composable () -> Unit,
) {
    val header = LocalPlaylistHeaderCollapse.current
    val density = LocalDensity.current
    val haptics by androidx.compose.runtime.rememberUpdatedState(LocalHapticFeedback.current)
    val latestLongPress by androidx.compose.runtime.rememberUpdatedState(onLongPressCover)
    SideEffect { if (header != null) header.title = title }
    val travelingTitle = LocalPlaylistTravelingTitle.current
    val titleDrawnInToolbar = travelingTitle && header?.title == title
    val heroHeightPx = header?.measuredHeroPx?.takeIf { it > 0f } ?: with(density) { 64.dp.toPx() }
    val longPressMinSpacePx = with(density) { 48.dp.toPx() }
    val coverLongPressActive by remember(header, onLongPressCover, longPressMinSpacePx) {
        derivedStateOf {
            onLongPressCover != null && header != null &&
                (header.wallRangePx - header.offsetPx) > longPressMinSpacePx
        }
    }
    Column(modifier.fillMaxWidth().testTag("playlist_hero_content"),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().playlistWallHeaderCollapseSpace(header)
                .then(
                    if (coverLongPressActive) {
                        Modifier.pointerInput(Unit) {
                            detectTapGestures(
                                onLongPress = {
                                    latestLongPress?.let { action ->
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        action()
                                    }
                                },
                            )
                        }
                    } else Modifier,
                ),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 52.dp, vertical = 6.dp)
                    .onboardingAnchor("playlist_cover", enabled = coverLongPressActive),
            )
        }
        Box(
            Modifier.fillMaxWidth().layout { measurable, constraints ->
                val progress = header?.titleProgress ?: 0f
                val targetHeight = (heroHeightPx * (1f - progress)).coerceAtLeast(0f).toInt()
                    .coerceIn(constraints.minHeight, constraints.maxHeight)
                val placeable = measurable.measure(constraints.copy(minHeight = targetHeight, maxHeight = targetHeight))
                layout(placeable.width, targetHeight) { placeable.place(0, 0) }
            }.clipToBounds(),
        ) {
        Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
            .onSizeChanged { header?.measureHero(it.height.toFloat()) }
            .graphicsLayer {
                val p = header?.titleProgress ?: 0f
                alpha = (1f - p) * (1f - (header?.lift ?: 0f) * 1.9f).coerceIn(0f, 1f)
                translationY = -12.dp.toPx() * p
            },
            horizontalAlignment = Alignment.CenterHorizontally) {
        // Keep the expanded metrics as the scroll-budget input while the toolbar draws the moving title.
        Text(title, Modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding)
            .then(if (titleDrawnInToolbar) Modifier.clearAndSetSemantics { }.drawWithContent { }
                else Modifier.semantics { heading() }),
            style = playlistHeroTitleStyle(),
            maxLines = if (travelingTitle) 1 else 2, softWrap = !travelingTitle, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        details()
        }
        }
    }
}

@Composable
internal fun playlistHeroTitleStyle() = MaterialTheme.typography.headlineMedium.copy(
    fontSize = PageHeaderMetrics.PageTitleSize,
    lineHeight = PageHeaderMetrics.PageTitleLineHeight,
    fontWeight = PageHeaderMetrics.TitleWeight,
    lineBreak = androidx.compose.ui.text.style.LineBreak.Heading,
).withAutoGlassReadability(androidx.compose.material3.LocalContentColor.current)

@Composable
internal fun playlistCompactTitleStyle() = MaterialTheme.typography.titleSmall.copy(
    fontSize = PageHeaderMetrics.CompactTitleSize,
    lineHeight = PageHeaderMetrics.CompactTitleLineHeight,
    fontWeight = PageHeaderMetrics.TitleWeight,
)

@Composable
internal fun PlaylistGlassListCard(
    palette: ListeningCardPalette,
    modifier: Modifier = Modifier,
    shapeTransform: (Shape) -> Shape = { it },
    backgroundOnly: Boolean = false,
    followSongListEnd: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val header = LocalPlaylistHeaderCollapse.current
    val geometry = remember { GlassListGeometry() }
    var height by remember { mutableFloatStateOf(0f) }
    val radius = with(LocalDensity.current) { 24.dp.toPx() }
    val shape by remember(geometry, radius) { derivedStateOf {
        ScrollingGlassShape(geometry.bounds(height, radius), radius, height)
    } }
    val playbackSurface = LocalGlassConfiguration.current != null
    val playlistViewport = LocalPlaylistHeaderCollapse.current != null && playbackSurface && !backgroundOnly
    val material = playbackGlassParameters()
    val viewportShape = remember(material?.cornerRadiusDp, material?.cornerSmoothing) {
        material?.let { DemoContinuousShape(it.cornerRadiusDp, it.cornerSmoothing) }
    }
    val viewportClip = remember(viewportShape, followSongListEnd) {
        if (followSongListEnd && viewportShape != null) GlassListTopClip(viewportShape) else viewportShape
    }
    val surface = Modifier.tintedGlassCard(
        colors = playlistDetailGlassColors(palette),
        accent = palette.accent,
        shape = shapeTransform(shape),
        role = GlassRenderRole.CONTENT,
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .testTag("playlist_glass_list_card")
            .graphicsLayer {
                // Retain a small elastic overshoot even when the layout has reached its top bound.
                val phase = header?.lift ?: 0f
                translationY = ((phase.coerceIn(0f, 1f) - phase) * 108.dp.toPx()).coerceIn(-5.dp.toPx(), 5.dp.toPx())
            }
            .onGloballyPositioned { geometry.cardTop = it.positionInRoot().y }
            .onSizeChanged { height = it.height.toFloat() }
            .clipToBounds()
            .then(if (playlistViewport && viewportClip != null)
                Modifier.clip(viewportClip) else Modifier)
            .then(if (playbackSurface && !backgroundOnly) Modifier.clip(shapeTransform(shape)) else Modifier)
            .then(if (backgroundOnly || playbackSurface) Modifier else surface),
    ) {
        // A morphing header does not need to re-clip every song and artwork each frame.
        // This opt-in is only for content that already stays inside its rectangular viewport.
        // Match Library's UnifiedPlaylistGlassGroup: empty full-width glass carriers use 0.5x
        // optical raster (4x less GPU fill-rate) while foreground text/covers stay full-res.
        if (followSongListEnd && viewportShape != null) {
            // The optics use the measured surface height. Crop the extended lens at the
            // viewport so its bottom rim only comes into view with the last item.
            val lens = Modifier.matchParentSize().layout { measurable, constraints ->
                val viewportHeight = constraints.maxHeight
                val lensHeight = geometry.lensHeight(viewportHeight, maxOf(viewportShape.radiusDp, 16f).dp.toPx())
                val layer = measurable.measure(constraints.copy(minHeight = lensHeight, maxHeight = lensHeight))
                layout(constraints.maxWidth, viewportHeight) { layer.place(0, 0) }
            }
            CompositionLocalProvider(
                LocalDemoGlassBackgroundCoverage provides true,
                LocalDemoGlassRasterScale provides .5f,
            ) {
                PlaybackGlassBackground(viewportShape, lens, palette.accent, role = GlassRenderRole.CONTENT)
            }
        } else if (playbackSurface) {
            CompositionLocalProvider(
                LocalDemoGlassBackgroundCoverage provides true,
                LocalDemoGlassRasterScale provides .5f,
            ) {
                PlaybackGlassBackground(shapeTransform(shape), Modifier.matchParentSize(), palette.accent, role = GlassRenderRole.CONTENT)
            }
        } else if (backgroundOnly) Box(Modifier.matchParentSize().then(surface))
        CompositionLocalProvider(LocalPlaybackGlassOptics provides (playbackSurface || LocalPlaybackGlassOptics.current)) {
        TintedGlassContent {
            CompositionLocalProvider(LocalLiquidGlassColor provides palette.accent, LocalGlassListGeometry provides geometry) {
                if (playlistViewport) {
                    // Keep artwork below the visible optical rim, including its antialiased top edge.
                    Box(Modifier.fillMaxSize().drawWithContent {
                        clipRect(top = 2.dp.toPx()) { this@drawWithContent.drawContent() }
                    }) { content() }
                } else content()
            }
        }
        }
    }
}

@Composable
internal fun PlaylistListEmptyState(
    message: String,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(32.dp),
        )
    }
}

@Composable
internal fun PlaylistSongDivider(
    palette: ListeningCardPalette,
    contentStartPadding: Dp,
    modifier: Modifier = Modifier,
) {
    HorizontalDivider(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = contentStartPadding, end = 16.dp),
        thickness = com.songguomusic.app.ui.components.MusicListRowMetrics.DividerThickness,
        color = palette.accentMuted.copy(alpha = 0.24f),
    )
}

internal fun playlistDetailGlassColors(palette: ListeningCardPalette): List<Color> =
    tintedGlassSurfaceColors(palette.backgroundColors)

internal fun playlistVisibleSongs(songs: List<Song>, query: String): List<Pair<Int, Song>> {
    if (query.isBlank()) {
        // LazyColumn reads a few rows at a time. Assign original indices on demand.
        return object : AbstractList<Pair<Int, Song>>() {
            override val size: Int get() = songs.size
            override fun get(index: Int): Pair<Int, Song> = index to songs[index]
        }
    }
    return songs.mapIndexedNotNull { index, song ->
        if (song.matchesPlaylistQuery(query)) index to song else null
    }
}

internal fun Song.matchesPlaylistQuery(query: String): Boolean {
    val normalized = query.trim()
    return normalized.isBlank() ||
        title.contains(normalized, ignoreCase = true) ||
        displayArtist.contains(normalized, ignoreCase = true) ||
        album.contains(normalized, ignoreCase = true)
}

@Composable
internal fun rememberPlaylistSearchListState(query: String, active: Boolean = false): LazyListState {
    val browse = rememberLazyListState()
    if (query.isNotBlank()) return key(query) { rememberLazyListState() }
    if (!active) return browse
    // A separate cursor keeps the browse position intact even if the unfiltered results are scrolled.
    return rememberLazyListState(browse.firstVisibleItemIndex, browse.firstVisibleItemScrollOffset)
}

@Composable
internal fun PlaylistGlassLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(modifier = modifier.glassListViewport(state), state = state, contentPadding = contentPadding, content = content)
}

internal data class RemotePlaylistHeroSpec(
    val artworkUri: Uri?,
    val fallbackSeed: String,
    val title: String,
    val source: MusicSource,
    val accountAvatarUri: Uri?,
    val creatorLabel: String,
    val sourceSelection: String = musicSourceMarkSelection(source),
    val sourceLabel: String = source.displayName,
    val countLabel: String,
    val favorite: Boolean,
    val canBatchRemove: Boolean,
    val canRemoveFromCurrent: Boolean,
)

@Composable
internal fun PlaylistDetailScaffold(
    songs: List<Song>,
    palette: ListeningCardPalette,
    artworkDataReady: Boolean,
    refresh: SongCollectionRefresh,
    selectionActive: Boolean = false,
    backdropOwner: String? = null,
    localArtworkOnly: Boolean = false,
    onLocalArtworkChange: (Uri?) -> Unit = {},
    searching: Boolean = false,
    liftForSearch: Boolean? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
    ) { padding ->
        PlaylistDetailScene(
            songs = songs,
            palette = palette,
            playlistArrival = true,
            selectionActive = selectionActive,
            artworkDataReady = artworkDataReady,
            refresh = refresh,
            backdropOwner = backdropOwner,
            localArtworkOnly = localArtworkOnly,
            onLocalArtworkChange = onLocalArtworkChange,
            searching = searching,
            liftForSearch = liftForSearch,
        ) {
            Column(Modifier.fillMaxSize().padding(padding)
                .then(if (liftForSearch != null) Modifier.imePadding() else Modifier), content = content)
        }
    }
}

@Composable
internal fun RemotePlaylistDetailScaffold(
    playback: PlaylistPlaybackBinding,
    hero: RemotePlaylistHeroSpec?,
    songs: List<Song>,
    visibleSongs: List<Pair<Int, Song>>,
    rowKeys: List<String>,
    palette: ListeningCardPalette,
    selection: PlaylistBatchSelection,
    loading: Boolean,
    refreshing: Boolean,
    refreshEnabled: Boolean,
    onRefresh: () -> Unit,
    backdropOwner: String?,
    songArrival: Modifier,
    searchActive: Boolean,
    searchQuery: String,
    onSearchActiveChange: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    overflowActions: List<PlaylistOverflowAction>,
    unavailableMessage: String,
    canPlay: Boolean,
    batchBarBusy: Boolean,
    rowSelectionEnabled: Boolean,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onBatchPlayNext: () -> Unit,
    onBatchCollect: () -> Unit,
    onBatchRemove: () -> Unit,
    onBatchDownload: (() -> Unit)? = null,
    loadError: String? = null,
    onRetryLoad: (() -> Unit)? = null,
    isSongFavorite: (Song) -> Boolean?,
    isSongBusy: (Int, Song) -> Boolean,
    canStartPlayback: () -> Boolean,
    onPlaySong: (Int, Song) -> Unit,
    onPlayNextSong: (Song) -> Unit,
    onToggleFavoriteSong: (Song) -> Unit,
    onAddSongToPlaylist: (Song) -> Unit,
    onRemoveSongFromCurrent: (Song) -> Unit,
    onDownloadSong: ((Song) -> Unit)? = null,
    onReadMissingQqPrice: (suspend (Song) -> Unit)? = null,
) {
    val listState = rememberPlaylistSearchListState(searchQuery, searchActive)
    val controls = rememberPlaylistPlaybackControls(playback, songs, listState, searchActive, onPlayAll)
    val prewarmContext = LocalContext.current.applicationContext
    val prewarmKeys = remember(songs) { songs.take(16).map { it.albumArtUri } }
    LaunchedEffect(prewarmKeys) {
        if (prewarmKeys.isEmpty()) return@LaunchedEffect
        val loader = prewarmContext.imageLoader
        prewarmKeys.distinct().forEach { uri ->
            loader.enqueue(
                ImageRequest.Builder(prewarmContext)
                    .data(ArtworkRequest(uri))
                    .size(160)
                    .scale(Scale.FILL)
                    .precision(Precision.INEXACT)
                    .crossfade(false)
                    .build(),
            )
        }
    }
    PlaylistDetailScaffold(
        songs = songs,
        palette = palette,
        selectionActive = selection.active,
        liftForSearch = searchActive && !selection.active,
        artworkDataReady = !loading || refreshing,
        refresh = SongCollectionRefresh(refreshing, refreshEnabled, onRefresh),
        backdropOwner = backdropOwner,
    ) {
        val heroCoverUri = hero?.artworkUri ?: songs.firstOrNull()?.albumArtUri
        val coverSave = rememberCoverSaveController(
            coverUri = heroCoverUri,
            title = hero?.title.orEmpty(),
            category = CoverSaveCategory.PLAYLIST,
            palette = palette,
        )
        val mergedOverflowActions = buildList {
            if (controls.ownsQueue) add(PlaylistOverflowAction(
                label = "播放全部", enabled = canPlay, executeImmediately = true, onClick = onPlayAll,
            ))
            val firstDestructive = overflowActions.indexOfFirst { it.destructive }
            if (firstDestructive < 0) {
                addAll(overflowActions)
                add(coverSave.overflowAction)
            } else {
                addAll(overflowActions.subList(0, firstDestructive))
                add(coverSave.overflowAction)
                addAll(overflowActions.subList(firstDestructive, overflowActions.size))
            }
        }
        PlaylistDetailTopBar(
            searchActive = searchActive,
            searchQuery = searchQuery,
            onSearchActiveChange = onSearchActiveChange,
            onSearchQueryChange = onSearchQueryChange,
            onBack = { if (selection.active) selection.finish() else onBack() },
            menuGlassColor = palette.accent,
            overflowActions = mergedOverflowActions,
        )
        when {
            loading && !refreshing && hero == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            hero == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.Cloud, contentDescription = null)
                    Spacer(Modifier.height(8.dp))
                    Text(unavailableMessage)
                    if (loadError != null && refreshEnabled && !refreshing && onRetryLoad != null) {
                        TextButton(onClick = onRetryLoad) { Text("重新加载") }
                    }
                }
            }
            else -> {
                PlaylistDetailHero(
                    artworkUri = hero.artworkUri,
                    fallbackSeed = hero.fallbackSeed,
                    title = hero.title,
                    source = hero.source,
                    accountAvatarUri = hero.accountAvatarUri,
                    creatorLabel = hero.creatorLabel,
                    sourceSelection = hero.sourceSelection,
                    sourceLabel = hero.sourceLabel,
                    metadataLabel = hero.countLabel,
                    canPlay = canPlay,
                    onPlayAll = onPlayAll,
                    onShuffle = onShuffle,
                    songs = songs,
                    onLongPressCover = if (heroCoverUri != null && !selection.active) coverSave.requestConfirm else null,
                )
                PlaylistBatchBar(
                    selection = selection,
                    visibleSongs = visibleSongs,
                    countLabel = hero.countLabel,
                    canPlay = canPlay,
                    onPlayAll = onPlayAll,
                    busy = batchBarBusy,
                    canRemove = hero.canBatchRemove,
                    onPlayNext = onBatchPlayNext,
                    onCollect = onBatchCollect,
                    onRemove = onBatchRemove,
                    onDownload = onBatchDownload,
                    removeFromFavorites = hero.favorite,
                    playback = controls,
                    canCollect = true,
                )
                PlaylistGlassListCard(
                    palette = palette,
                    followSongListEnd = true,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = PageCardMetrics.HorizontalPadding, end = PageCardMetrics.HorizontalPadding),
                ) {
                    when {
                        loading && !refreshing && songs.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        songs.isEmpty() && loadError != null && onRetryLoad != null -> Column(
                            Modifier.fillMaxWidth().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(loadError, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = onRetryLoad) { Text("重新加载") }
                        }
                        songs.isEmpty() -> PlaylistListEmptyState("这个歌单还没有歌曲")
                        visibleSongs.isEmpty() && searchQuery.isNotBlank() -> PlaylistListEmptyState("没有找到匹配的歌曲")
                        else -> PlaylistGlassLazyColumn(
                            modifier = Modifier.fillMaxSize().then(songArrival),
                            state = listState,
                            contentPadding = PaddingValues(bottom = 132.dp),
                        ) {
                            itemsIndexed(
                                items = visibleSongs,
                                key = { _, (index, _) -> rowKeys[index] },
                                contentType = { _, _ -> "playlist_song" },
                            ) { visibleIndex, (originalIndex, song) ->
                                if (onReadMissingQqPrice != null && song.qqPlaybackPayFlag() == null) {
                                    LaunchedEffect(onReadMissingQqPrice, rowKeys[originalIndex], song.platformData["songtype"]) {
                                        kotlinx.coroutines.delay(250L)
                                        onReadMissingQqPrice(song)
                                    }
                                }
                                Box(Modifier.fillMaxWidth().then(controls.highlight(originalIndex)).onboardingAnchor("playlist_first_song", enabled = visibleIndex == 0)) {
                                PlaylistSelectableSongRow(selection, originalIndex, song, enabled = rowSelectionEnabled) {
                                    val rowFavorite by remember(song, isSongFavorite) {
                                        derivedStateOf { isSongFavorite(song) }
                                    }
                                    val rowBusy by remember(originalIndex, song, isSongBusy) {
                                        derivedStateOf { isSongBusy(originalIndex, song) }
                                    }
                                    AccountPlaylistSongRow(
                                        song = song,
                                        isFavorite = rowFavorite == true,
                                        favoriteStatusKnown = rowFavorite != null,
                                        busy = rowBusy,
                                        selectionMode = selection.active,
                                        onLongPress = {
                                            if (rowSelectionEnabled && !batchBarBusy) {
                                                selection.startWith(originalIndex, song)
                                            }
                                        },
                                        canStartPlayback = canStartPlayback,
                                        canRemoveFromCurrent = hero.canRemoveFromCurrent,
                                        onPlay = { onPlaySong(originalIndex, song) },
                                        onPlayNext = { onPlayNextSong(song) },
                                        onToggleFavorite = { onToggleFavoriteSong(song) },
                                        onAddToPlaylist = { onAddSongToPlaylist(song) },
                                        onRemoveFromCurrent = { onRemoveSongFromCurrent(song) },
                                        onDownload = onDownloadSong?.let { fn -> { fn(song) } },
                                    )
                                }
                                }
                                if (visibleIndex < visibleSongs.lastIndex) {
                                    PlaylistSongDivider(palette = palette, contentStartPadding = 80.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
