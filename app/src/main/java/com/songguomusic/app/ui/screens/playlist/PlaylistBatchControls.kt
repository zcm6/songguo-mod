package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.ui.theme.SongText as Text

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import com.songguomusic.app.ui.components.rememberQueuePlaybackPhase
import com.songguomusic.app.ui.components.queueEqualizerLevel
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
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
import com.songguomusic.app.data.model.platformRowKey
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
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.screens.home.NeteaseRecommendationCollection

internal fun playlistSelectionKey(index: Int, song: Song): String = "$index:${song.platformRowKey()}"

@Stable
internal class PlaylistBatchSelection {
    var active by mutableStateOf(false)
        private set
    private var selected by mutableStateOf(emptySet<String>())
    val selectedCount: Int get() = selected.size
    fun start() { active = true }
    fun startWith(index: Int, song: Song) {
        active = true
        selected = setOf(playlistSelectionKey(index, song))
    }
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
internal fun PlaylistActionBar(
    barTag: String = "playlist_action_bar",
    content: @Composable BoxWithConstraintsScope.() -> Unit,
) {
    val inset = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset
    val header = LocalPlaylistHeaderCollapse.current
    val lifting = LocalPlaylistSearchLift.current
    val liftLayout = if (header?.searchLift == null) Modifier else Modifier
        .then(if (lifting) Modifier.clearAndSetSemantics { } else Modifier)
        .clipToBounds()
        .layout { measurable, constraints ->
            val bar = measurable.measure(constraints)
            val p = header.lift.coerceIn(0f, 1f)
            val height = (bar.height * (1f - p)).roundToInt()
            layout(bar.width, height) {
                if (height > 0) bar.placeWithLayer(0, height - bar.height) {
                    alpha = 1f - referenceCardSmoothPhase(p, 0f, .62f)
                    scaleX = 1f - .06f * p
                    scaleY = scaleX
                }
            }
        }
    BoxWithConstraints(
        Modifier.fillMaxWidth().then(liftLayout).padding(horizontal = inset, vertical = 10.dp)
            .height(52.dp).testTag(barTag),
        content = content,
    )
}

@Composable
internal fun PlaylistBatchBar(
    selection: PlaylistBatchSelection, visibleSongs: List<Pair<Int, Song>>, countLabel: String,
    canPlay: Boolean, onPlayAll: () -> Unit, busy: Boolean = false,
    canRemove: Boolean,
    onPlayNext: () -> Unit, onCollect: (() -> Unit)? = null, onRemove: () -> Unit = {},
    onDownload: (() -> Unit)? = null,
    removeFromFavorites: Boolean = false,
    playAllButtonTag: String = "playlist_play_all",
    barTag: String = "playlist_action_bar",
    inactiveTrailing: (@Composable RowScope.(interactive: Boolean) -> Unit)? = null,
    canCollect: Boolean = true,
    playback: PlaylistPlaybackControls? = null,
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
    val locate = playback?.locate
    val hasLocator = locate != null
    val lifting = LocalPlaylistSearchLift.current
    val locator = animateFloatAsState(if (hasLocator) 1f else 0f, motion.capsuleSurface(hasLocator), label = "playlistLocator")
    val showLocator by remember { derivedStateOf { locator.value > .02f } }
    val locatorReady by remember { derivedStateOf { locator.value >= .88f } }
    val nearOpen by remember { derivedStateOf { progress.value >= .93f } }
    val nearClosed by remember { derivedStateOf { progress.value <= .1f } }
    val showBatchGlass by remember { derivedStateOf { active || progress.value > .01f } }
    val showGlass by remember { derivedStateOf { showBatchGlass || showLocator } }
    val showBatchControls by remember { derivedStateOf { progress.value > .12f } }
    val touchSize = PageHeaderMetrics.TouchSize
    val showCollect = canCollect && onCollect != null
    val actionCount = (1 + (if (showCollect) 1 else 0) + (if (onDownload != null) 1 else 0) + (if (canRemove) 1 else 0))
        .coerceAtLeast(1)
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
        PlaylistActionBar(barTag = barTag) {
            val capsuleWidth = (touchSize * actionCount)
                .coerceAtMost((maxWidth - touchSize).coerceAtLeast(touchSize))
            val slotWidth = capsuleWidth / actionCount
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val touchPx = with(density) { touchSize.toPx() }
            val insetPx = with(density) { PageHeaderMetrics.ButtonSurfaceInset.toPx() }
            val capsulePx = with(density) { capsuleWidth.toPx() }
            // Keep T002 UX (no redundant checklist entry button): when !active && hasLocator,
            // pass locatorProgress = 0f so the single flush-right glass circle aligns cleanly with
            // playlist_locate_current at Alignment.CenterEnd and morphs seamlessly into the batch capsule.
            val frame = remember(widthPx, heightPx, touchPx, insetPx, capsulePx, density) {
                derivedStateOf {
                    playlistBatchGlassShape(progress.value, widthPx, heightPx, touchPx, insetPx, capsulePx, density.density, 0f)
                }
            }
            val inactiveInteractive = !active && nearClosed && !lifting
            Row(
                Modifier.matchParentSize()
                    .padding(end = if (hasLocator) touchSize else 0.dp)
                    .graphicsLayer { alpha = 1f - referenceCardSmoothPhase(progress.value, 0f, .35f) }
                    .then(if (!inactiveInteractive) Modifier.clearAndSetSemantics { } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlaylistPlayAllControl(
                    countLabel = countLabel,
                    canPlay = canPlay && inactiveInteractive,
                    onPlayAll = playback?.onPlay ?: onPlayAll,
                    buttonTag = playAllButtonTag,
                    playing = playback?.playing == true,
                    resumable = playback?.ownsQueue == true,
                )
                inactiveTrailing?.invoke(this, inactiveInteractive)
            }
            if (showGlass) {
                ProvideSongChromePlaybackMaterial(source = source, dark = dark, reducedMotion = !motion.spatialMotionEnabled) {
                    PlaylistBatchGlass(
                        shape = frame,
                        modifier = Modifier
                            .matchParentSize()
                            .graphicsLayer {
                                val batchAlpha = referenceCardSmoothPhase(progress.value, 0f, .22f)
                                val locatorAlpha = referenceCardSmoothPhase(locator.value, .08f, .88f)
                                alpha = maxOf(batchAlpha, locatorAlpha)
                            },
                    )
                }
            }
            if (showLocator && (!active || progress.value < .36f)) {
                val ready = !active && !lifting && locatorReady && nearClosed && hasLocator && !busy
                Box(
                    Modifier.align(Alignment.CenterEnd).size(touchSize)
                        .graphicsLayer {
                            val phase = locator.value
                            alpha = referenceCardSmoothPhase(phase, .24f, .94f) *
                                (1f - referenceCardSmoothPhase(progress.value, .03f, .34f))
                            scaleX = .72f + .28f * phase
                            scaleY = scaleX
                        }
                        .then(if (ready) Modifier else Modifier.clearAndSetSemantics { }),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!active) {
                        PlaylistBatchIcon(
                            icon = Icons.Filled.MyLocation,
                            label = "定位到当前歌曲",
                            tag = "playlist_locate_current",
                            enabled = ready,
                            onClick = { locate?.invoke() },
                        )
                    } else {
                        Icon(Icons.Filled.MyLocation, null, Modifier.size(PageHeaderMetrics.IconSize))
                    }
                }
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
                    if (showCollect) PlaylistBatchIcon(Icons.Filled.PlaylistAdd, "收藏到歌单", "playlist_batch_collect",
                        enableActions, onCollect!!, iconSize, trackSource = true)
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
    playing: Boolean = false,
    resumable: Boolean = false,
) {
    val label = if (playing) "正在播放" else if (resumable) "继续播放" else "播放全部"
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
        val ink = MaterialTheme.colorScheme.onSurface.copy(alpha = if (canPlay) 1f else .4f)
        val motion = LocalSongMotion.current
        val activity = animateFloatAsState(if (playing) 1f else 0f, motion.capsuleSurface(playing), label = "playlistPlaying")
        val phase = rememberQueuePlaybackPhase(playing && canPlay, null)
        SoftLiquidIcon(SoftLiquidGlyph.PLAY, contentDescription = if (playing) null else label,
            modifier = Modifier.size(PageHeaderMetrics.IconSize).graphicsLayer {
                alpha = (1f - activity.value * 1.6f).coerceIn(0f, 1f)
                scaleX = 1f - .32f * activity.value
                scaleY = scaleX
            }, tint = ink)
        Canvas(Modifier.size(PageHeaderMetrics.IconSize).graphicsLayer {
            alpha = referenceCardSmoothPhase(activity.value, .25f, .9f)
            scaleY = activity.value.coerceAtLeast(0f)
        }.then(if (playing) Modifier.semantics { contentDescription = "正在播放，点击暂停" } else Modifier)) {
            val unit = size.minDimension / 24f
            repeat(4) { i ->
                val half = (1.5f + 7.5f * queueEqualizerLevel(i, phase.value)) * unit
                val x = (4.5f + i * 5f) * unit
                drawLine(ink, Offset(x, center.y - half), Offset(x, center.y + half),
                    strokeWidth = 3f * unit, cap = StrokeCap.Round)
            }
        }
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
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium.copy(
            fontSize = PageHeaderMetrics.ButtonLabelSize,
            lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
            fontWeight = PageHeaderMetrics.TitleWeight,
        ))
        Text(countLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

