package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.ui.theme.SongText as Text

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.Routes
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalDemoGlassBatchSharedRoleProgram
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.screens.home.NeteaseRecommendationCollection

internal fun playlistSelectionKey(index: Int, song: Song): String = "$index:${song.stableKey}"

@Stable
internal class PlaylistBatchSelection {
    var active by mutableStateOf(false)
        private set
    private var selected by mutableStateOf(emptySet<String>())
    val selectedCount: Int get() = selected.size
    fun start() { active = true }
    fun finish() { active = false; selected = emptySet() }
    fun contains(index: Int, song: Song) = playlistSelectionKey(index, song) in selected
    fun toggle(index: Int, song: Song) {
        val key = playlistSelectionKey(index, song)
        selected = if (key in selected) selected - key else selected + key
    }
    fun allSelected(visible: List<Pair<Int, Song>>): Boolean = visible.isNotEmpty() && visible.all { contains(it.first, it.second) }
    fun toggleAll(visible: List<Pair<Int, Song>>) {
        val keys = visible.map { playlistSelectionKey(it.first, it.second) }.toSet()
        selected = if (allSelected(visible)) selected - keys else selected + keys
    }
    fun retain(songs: List<Song>) {
        if (selected.isEmpty()) return
        selected = selected.intersect(songs.mapIndexed(::playlistSelectionKey).toSet())
    }
    fun selectedEntries(songs: List<Song>): List<Pair<Int, Song>> = songs.mapIndexedNotNull { index, song ->
        if (contains(index, song)) index to song else null
    }
    fun selectedSongs(songs: List<Song>): List<Song> = selectedEntries(songs).map { it.second }
}

@Composable
internal fun rememberPlaylistBatchSelection(songs: List<Song>, resetKey: Any?): PlaylistBatchSelection {
    val state = remember(resetKey) { PlaylistBatchSelection() }
    LaunchedEffect(songs, state) { state.retain(songs) }
    BackHandler(enabled = state.active) { state.finish() }
    return state
}

@Composable
internal fun PlaylistBatchBar(
    selection: PlaylistBatchSelection, visibleSongs: List<Pair<Int, Song>>, countLabel: String,
    canPlay: Boolean, onPlayAll: () -> Unit, busy: Boolean = false,
    canRemove: Boolean,
    onPlayNext: () -> Unit, onCollect: () -> Unit, onRemove: () -> Unit = {},
    onDownload: (() -> Unit)? = null,
    onDownloadAll: (() -> Unit)? = null,
    removeFromFavorites: Boolean = false,
) {
    val entry = LocalViewModelStoreOwner.current as? NavBackStackEntry
    val shareActionRoleProgram = when (entry?.destination?.route) {
        Routes.NETEASE_PLAYLIST_PATTERN -> true
        Routes.DAILY_COLLECTION_PATTERN -> {
            val arguments = entry?.arguments
            arguments?.getString("source") == MusicSource.NETEASE.name &&
                arguments?.getString("collection") == NeteaseRecommendationCollection.RADAR.name
        }
        else -> false
    }
    val motion = LocalSongMotion.current
    val active = selection.active
    val progress = animateFloatAsState(if (active) 1f else 0f, motion.capsuleSurface(active), label = "batchToolbar")
    val nearOpen by remember { derivedStateOf { progress.value >= .93f } }
    val nearClosed by remember { derivedStateOf { progress.value <= .1f } }
    val showBatchControls by remember { derivedStateOf { progress.value > .12f } }
    val actionInset = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset
    val touchSize = PageHeaderMetrics.TouchSize
    val actionCount = 2 + (if (onDownload != null) 1 else 0) + (if (canRemove) 1 else 0)
    val density = LocalDensity.current
    val source = LocalGlassBackgroundBackdrop.current
    val dark = !LocalGlassDarkInk.current
    var lastSelectedCount by remember(selection) { mutableIntStateOf(selection.selectedCount) }
    SideEffect { if (active) lastSelectedCount = selection.selectedCount }
    val displayedCount = if (active) selection.selectedCount else lastSelectedCount
    val allSelected = active && selection.allSelected(visibleSongs)
    CompositionLocalProvider(
        LocalDemoGlassBatchSharedRoleProgram provides shareActionRoleProgram,
        LocalLayoutDirection provides LayoutDirection.Ltr,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = actionInset, vertical = 10.dp)
            .height(52.dp).testTag("playlist_action_bar")) {
            val capsuleWidth = (touchSize * actionCount)
                .coerceAtMost((maxWidth - touchSize).coerceAtLeast(touchSize))
            val slotWidth = capsuleWidth / actionCount
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val touchPx = with(density) { touchSize.toPx() }
            val insetPx = with(density) { PageHeaderMetrics.ButtonSurfaceInset.toPx() }
            val capsulePx = with(density) { capsuleWidth.toPx() }
            val frame = remember(widthPx, heightPx, touchPx, insetPx, capsulePx, density) {
                derivedStateOf {
                    playlistBatchGlassShape(progress.value, widthPx, heightPx, touchPx, insetPx, capsulePx, density.density)
                }
            }
            Row(Modifier.matchParentSize().padding(end = touchSize)
                .graphicsLayer { alpha = 1f - referenceCardSmoothPhase(progress.value, 0f, .35f) }
                .then(if (active || !nearClosed) Modifier.clearAndSetSemantics { } else Modifier),
                verticalAlignment = Alignment.CenterVertically) {
                PlaylistPlayAllControl(countLabel, canPlay && !active && nearClosed, onPlayAll)
                if (onDownloadAll != null) {
                    Box(
                        Modifier.size(touchSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.matchParentSize().padding(PageHeaderMetrics.ButtonSurfaceInset)
                                .clearLiquidGlass(CircleShape, role = com.songguomusic.app.ui.glass.UiLayerSpec.FloatingControlRole),
                        )
                        PlaylistBatchIcon(
                            icon = Icons.Rounded.Download,
                            label = "下载歌单",
                            tag = "playlist_download_all",
                            enabled = nearClosed && visibleSongs.isNotEmpty() && !busy,
                            onClick = onDownloadAll,
                        )
                    }
                }
            }
            ProvideSongChromePlaybackMaterial(source = source, dark = dark, reducedMotion = !motion.spatialMotionEnabled) {
                PlaylistBatchGlass(frame, Modifier.matchParentSize())
            }

            Box(Modifier.align(Alignment.CenterEnd).size(touchSize)
                .onboardingAnchor("playlist_batch_btn", enabled = !active && visibleSongs.isNotEmpty())
                .graphicsLayer { alpha = 1f - referenceCardSmoothPhase(progress.value, .03f, .34f) },
                contentAlignment = Alignment.Center) {
                if (!active) PlaylistBatchIcon(Icons.Filled.Checklist, "批量操作", "playlist_batch_enter",
                    enabled = nearClosed && visibleSongs.isNotEmpty() && !busy, onClick = selection::start)
                else Icon(Icons.Filled.Checklist, null, Modifier.size(PageHeaderMetrics.IconSize))
            }
            if (active || showBatchControls) {
                val acceptsInput = active && nearOpen
                Box(Modifier.align(Alignment.CenterStart).size(touchSize).graphicsLayer {
                    translationX = frame.value.sourceCenter.x - touchPx / 2f
                    val radius = touchPx / 2f - insetPx
                    scaleX = (frame.value.sourceRadius / radius).coerceIn(.72f, 1.06f)
                    scaleY = scaleX
                    alpha = referenceCardSmoothPhase(progress.value, .26f, .63f)
                }.then(if (acceptsInput) Modifier else Modifier.clearAndSetSemantics { }),
                    contentAlignment = Alignment.Center) {
                    val label = if (allSelected) "取消全选" else "全选"
                    GlassIconButton(onClick = { selection.toggleAll(visibleSongs) },
                        modifier = Modifier.fillMaxSize().testTag("playlist_batch_select_all"),
                        enabled = acceptsInput && !busy && visibleSongs.isNotEmpty(), trackSource = false,
                        elasticTap = true) {
                        PlaylistSelectAllGlyph(allSelected, label)
                    }
                }
                Box(Modifier.matchParentSize().padding(start = touchSize + 6.dp, end = capsuleWidth + 8.dp)
                    .graphicsLayer {
                        val gap = 6.dp.toPx()
                        alpha = playlistBatchCountAlpha(progress.value, frame.value, touchPx + gap, gap + insetPx)
                        translationX = 7.dp.toPx() * (1f - alpha)
                    }.then(if (acceptsInput) Modifier else Modifier.clearAndSetSemantics { }),
                    contentAlignment = Alignment.CenterStart) {
                    Text("已选 $displayedCount 首",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Row(Modifier.align(Alignment.CenterEnd).width(capsuleWidth).height(touchSize)
                    .graphicsLayer { alpha = referenceCardSmoothPhase(progress.value, .26f, .84f) }
                    .drawWithContent {
                        val left = (frame.value.body.left - (widthPx - capsulePx)).coerceIn(0f, size.width)
                        clipRect(left = left) { this@drawWithContent.drawContent() }
                    }.then(if (active) Modifier.testTag("playlist_batch_actions") else Modifier)
                    .then(if (acceptsInput) Modifier else Modifier.clearAndSetSemantics { }),
                    verticalAlignment = Alignment.CenterVertically) {
                    val enableActions = acceptsInput && !busy && selection.selectedCount > 0
                    val iconSize = Modifier.width(slotWidth).height(touchSize)
                    PlaylistBatchIcon(Icons.Filled.QueueMusic, "下一首播放", "playlist_batch_next",
                        enableActions, onPlayNext, iconSize)
                    PlaylistBatchIcon(Icons.Filled.PlaylistAdd, "收藏到歌单", "playlist_batch_collect",
                        enableActions, onCollect, iconSize, trackSource = true)
                    if (onDownload != null) PlaylistBatchIcon(Icons.Rounded.Download, "下载所选",
                        "playlist_batch_download", enableActions, onDownload, iconSize)
                    if (canRemove) PlaylistBatchIcon(Icons.Filled.DeleteOutline,
                        if (removeFromFavorites) "取消收藏" else "删除", "playlist_batch_remove",
                        enableActions, onRemove, iconSize, trackSource = removeFromFavorites)
                }
            }
        }
    }
}

@Composable
private fun PlaylistSelectAllGlyph(allSelected: Boolean, label: String) {
    val color = LocalContentColor.current
    val rear = remember {
        Path().apply {
            moveTo(8.5f, 3.5f)
            lineTo(17.6f, 3.5f)
            quadraticTo(20.5f, 3.5f, 20.5f, 6.4f)
            lineTo(20.5f, 16.3f)
        }
    }
    Canvas(Modifier.size(PageHeaderMetrics.IconSize).semantics { contentDescription = label }) {
        val unit = size.minDimension / 24f
        val stroke = Stroke(1.65f * unit, cap = StrokeCap.Round)
        withTransform({ scale(unit, unit, pivot = Offset.Zero) }) {
            drawPath(rear, color.copy(alpha = color.alpha * .72f), style = Stroke(1.65f, cap = StrokeCap.Round))
        }
        drawRoundRect(color, Offset(3.5f * unit, 6.5f * unit), Size(13.7f * unit, 14f * unit),
            CornerRadius(2.5f * unit), style = stroke)
        repeat(2) { index ->
            val line = 10.9f + 5.1f * index
            drawCircle(color, 1.25f * unit, Offset(7.4f * unit, line * unit),
                style = if (allSelected) Fill else Stroke(1.20f * unit))
            drawLine(color, Offset(10.4f * unit, line * unit), Offset(14.0f * unit, line * unit),
                strokeWidth = 1.45f * unit, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun PlaylistBatchIcon(
    icon: ImageVector, label: String, tag: String, enabled: Boolean, onClick: () -> Unit,
    modifier: Modifier = Modifier.size(PageHeaderMetrics.TouchSize),
    trackSource: Boolean = false,
) {
    GlassIconButton(onClick, modifier.testTag(tag),
        enabled = enabled, trackSource = trackSource, elasticTap = true) {
        Icon(icon, label, Modifier.size(PageHeaderMetrics.IconSize))
    }
}

@Composable
internal fun RowScope.PlaylistPlayAllControl(
    countLabel: String,
    canPlay: Boolean,
    onPlayAll: () -> Unit,
    buttonTag: String = "playlist_play_all",
) {
    val playInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        Modifier.size(PageHeaderMetrics.TouchSize)
            .clickable(
                interactionSource = playInteraction,
                indication = rememberGlassIconIndication(GlassPressKind.Action),
                enabled = canPlay,
                role = Role.Button,
                onClick = onPlayAll,
            )
            .testTag(buttonTag),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.matchParentSize().padding(PageHeaderMetrics.ButtonSurfaceInset)
            .clearLiquidGlass(CircleShape, role = com.songguomusic.app.ui.glass.UiLayerSpec.FloatingControlRole))
        SoftLiquidIcon(SoftLiquidGlyph.PLAY, contentDescription = "播放全部",
            modifier = Modifier.size(PageHeaderMetrics.IconSize),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (canPlay) 1f else .4f))
    }
    Column(
        Modifier.weight(1f).heightIn(min = PageHeaderMetrics.TouchSize)
            .padding(start = PageHeaderMetrics.ButtonContentGap - PageHeaderMetrics.ButtonSurfaceInset)
            .clickable(
                interactionSource = playInteraction,
                indication = null,
                enabled = canPlay,
                onClick = onPlayAll,
            ),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("播放全部", style = MaterialTheme.typography.titleMedium.copy(
            fontSize = PageHeaderMetrics.ButtonLabelSize,
            lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
            fontWeight = PageHeaderMetrics.TitleWeight,
        ))
        Text(countLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

