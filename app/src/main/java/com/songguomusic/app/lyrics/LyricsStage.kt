package com.songguomusic.app.lyrics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.R
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.LYRICS_OFFSET_LIMIT_MS
import com.songguomusic.app.data.prefs.MAX_LYRICS_FONT_SIZE_SP
import com.songguomusic.app.data.prefs.MIN_LYRICS_FONT_SIZE_SP
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.PlaybackMusicSourceMark
import com.songguomusic.app.ui.components.QueueListIcon
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.catalog.catalogArtistLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlin.math.abs

private val LyricsActionSlotSize = 42.dp
private val LyricsActionGlyphSize = 25.dp
internal val LyricsStageTopPadding = 12.dp
internal val LyricsStageHeaderHeight = 58.dp

/**
 * The list follows discrete line changes. Only the active line reads the finer playback clock.
 */
@Composable
fun LyricsStage(
    song: Song?,
    document: LyricDocument?,
    currentIndex: Int,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    settingsEnabled: Boolean = true,
    offsetMs: Long = 0L,
    fontSizeSp: Float = 26f,
    showTranslation: Boolean = true,
    glassColor: Color = Color(0xFF2B3540),
    onSeek: (Long) -> Unit = {},
    onOffsetChange: (Long) -> Unit = {},
    onFontSizeChange: (Float) -> Unit = {},
    onShowTranslationChange: (Boolean) -> Unit = {},
    onOpenQueue: () -> Unit = {},
    onRequestArtwork: () -> Unit = {},
    isPlaying: Boolean = false,
    lyricPositionMs: () -> Long = { 0L },
    lyricPositionExactMs: (() -> Double)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("lyrics_stage")
            .padding(top = LyricsStageTopPadding),
    ) {
        LyricsSongHeader(
            song = song,
            showTranslation = showTranslation,
            offsetMs = offsetMs,
            fontSizeSp = fontSizeSp,
            glassColor = glassColor,
            settingsEnabled = settingsEnabled,
            onShowTranslationChange = onShowTranslationChange,
            onOffsetChange = onOffsetChange,
            onFontSizeChange = onFontSizeChange,
            onOpenQueue = onOpenQueue,
            onRequestArtwork = onRequestArtwork,
        )

        Spacer(Modifier.height(8.dp))

        if (document == null || document.lines.isEmpty()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .testTag("lyrics_empty_artwork_return")
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "返回封面",
                        onClick = onRequestArtwork,
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                Column {
                    Text(
                        text = stringResource(if (loading) R.string.lyrics_loading else R.string.no_lyrics),
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 25.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!loading) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.no_lyrics_hint),
                            color = Color.White.copy(alpha = 0.4f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            return@Column
        }

        LyricsFlow(
            document = document,
            currentIndex = currentIndex,
            offsetMs = offsetMs,
            fontSizeSp = fontSizeSp,
            showTranslation = showTranslation,
            isPlaying = isPlaying,
            lyricPositionMs = lyricPositionMs,
            lyricPositionExactMs = lyricPositionExactMs,
            onSeek = onSeek,
            onRequestArtwork = onRequestArtwork,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds(),
        )
    }
}

@Composable
private fun LyricsSongHeader(
    song: Song?,
    showTranslation: Boolean,
    offsetMs: Long,
    fontSizeSp: Float,
    glassColor: Color,
    settingsEnabled: Boolean,
    onShowTranslationChange: (Boolean) -> Unit,
    onOffsetChange: (Long) -> Unit,
    onFontSizeChange: (Float) -> Unit,
    onOpenQueue: () -> Unit,
    onRequestArtwork: () -> Unit,
) {
    // Keep the action slots intact; align their glyphs with the host's end gutter.
    val actionGlyphEndOffset = (LyricsActionSlotSize - LyricsActionGlyphSize) / 2
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(LyricsStageHeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkImage(
            uri = song?.albumArtUri,
            contentScale = ContentScale.Crop,
            cornerRadius = 10.dp,
            fallbackSeed = song?.albumId ?: 0,
            usePreparedPlayerArtwork = true,
            usePreparedMiniPlayerThumbnail = true,
            modifier = Modifier
                .size(50.dp)
                .testTag("lyrics_header_artwork")
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "返回封面",
                    onClick = onRequestArtwork,
                ),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = song?.title ?: "未在播放",
                color = Color.White.copy(alpha = 0.88f),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().songMetadataMarquee(),
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song?.displayArtist.orEmpty(),
                    color = Color.White.copy(alpha = 0.64f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).catalogArtistLink(song).songMetadataMarquee(),
                )
                if (song != null) {
                    Spacer(Modifier.width(4.dp))
                    PlaybackMusicSourceMark(
                        song = song,
                        modifier = Modifier.size(12.dp).testTag("lyrics_player_source_mark"),
                    )
                }
                if (song?.requiresVipBadge() == true) {
                    Spacer(Modifier.width(5.dp))
                    SongVipBadge(song = song)
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        LyricsSettingsAction(
            enabled = settingsEnabled,
            showTranslation = showTranslation,
            offsetMs = offsetMs,
            fontSizeSp = fontSizeSp,
            glassColor = glassColor,
            onShowTranslationChange = onShowTranslationChange,
            onOffsetChange = onOffsetChange,
            onFontSizeChange = onFontSizeChange,
            slotSize = LyricsActionSlotSize,
        )
        IconButton(onClick = onOpenQueue, modifier = Modifier.size(LyricsActionSlotSize)) {
            QueueListIcon(
                contentDescription = stringResource(R.string.queue_title),
                tint = SoftLiquidPearlWhite.copy(alpha = 0.78f),
                modifier = Modifier.size(LyricsActionGlyphSize).offset(x = actionGlyphEndOffset),
            )
        }
    }
}

internal val LYRICS_FONT_SIZE_STEPS = listOf(18f, 22f, 26f, 30f)
internal const val CURRENT_LYRIC_SIZE_RATIO = 1.14f

internal fun previousLyricsOffset(current: Long): Long =
    (current - 500L).coerceAtLeast(-LYRICS_OFFSET_LIMIT_MS)

internal fun nextLyricsOffset(current: Long): Long =
    (current + 500L).coerceAtMost(LYRICS_OFFSET_LIMIT_MS)

internal fun previousLyricsFontSize(current: Float): Float =
    LYRICS_FONT_SIZE_STEPS.lastOrNull { it < current - 0.01f }
        ?: MIN_LYRICS_FONT_SIZE_SP

internal fun nextLyricsFontSize(current: Float): Float =
    LYRICS_FONT_SIZE_STEPS.firstOrNull { it > current + 0.01f }
        ?: MAX_LYRICS_FONT_SIZE_SP

@Composable
private fun LyricsFlow(
    document: LyricDocument,
    currentIndex: Int,
    offsetMs: Long,
    fontSizeSp: Float,
    showTranslation: Boolean,
    isPlaying: Boolean,
    lyricPositionMs: () -> Long,
    lyricPositionExactMs: (() -> Double)?,
    onSeek: (Long) -> Unit,
    onRequestArtwork: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalSongMotion.current
    val listState = rememberLazyListState()
    val followMotion = remember(document) { LyricsFollowMotion() }
    var manualBrowse by remember(document) { mutableStateOf(false) }
    val userScrollConnection = remember(document) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    followMotion.reset()
                    manualBrowse = true
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(currentIndex, manualBrowse, document, motion, fontSizeSp, showTranslation) {
        if (!manualBrowse) {
            val viewport = snapshotFlow { listState.layoutInfo }
                .filter { it.viewportSize.height > 0 }
                .first()
            val anchor = lyricViewportAnchor(viewport.viewportStartOffset, viewport.viewportEndOffset)
            followMotion.follow(listState, currentIndex.coerceIn(document.lines.indices), -anchor, motion, isPlaying)
        }
    }
    LaunchedEffect(manualBrowse, isPlaying, document) {
        if (!manualBrowse || !isPlaying) return@LaunchedEffect
        snapshotFlow { lyricBrowseReturnDelayMs(manualBrowse, isPlaying, listState.isScrollInProgress) }
            .collectLatest { waitMs ->
                if (waitMs != null) {
                    delay(waitMs)
                    if (!listState.isScrollInProgress) manualBrowse = false
                }
            }
    }
    fun returnToLive() {
        followMotion.reset()
        manualBrowse = false
    }

    val browseFocus by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val anchor = lyricViewportAnchor(info.viewportStartOffset, info.viewportEndOffset)
            info.visibleItemsInfo.minByOrNull { item -> abs(item.offset - anchor) }?.index
        }
    }
    val reservedFontSize = fontSizeSp * CURRENT_LYRIC_SIZE_RATIO
    val followIsLive = isPlaying && !manualBrowse && motion.spatialMotionEnabled
    val typeMotion = remember(motion, followIsLive) {
        if (followIsLive) lyricFocusSpring(motion) else lyricFollowSpec(motion)
    }
    val lineStyle = LocalTextStyle.current.copy(
        color = Color.White, fontSize = reservedFontSize.sp, fontWeight = FontWeight.Bold,
        lineHeight = (reservedFontSize * 1.24f).sp, textAlign = TextAlign.Start,
    )
    BoxWithConstraints(
        modifier
            .testTag("lyrics_scroll")
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = "返回封面",
                onClick = onRequestArtwork,
            ),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val edge = 18.dp.toPx().coerceAtMost(size.height * .25f)
                    val topRect = androidx.compose.ui.geometry.Rect(0f, 0f, size.width, edge)
                    val bottomTop = (size.height - edge).coerceAtLeast(edge)
                    val bottomRect = androidx.compose.ui.geometry.Rect(0f, bottomTop, size.width, size.height)
                    val topMask = Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to Color.Black,
                        startY = 0f,
                        endY = edge,
                    )
                    val bottomMask = Brush.verticalGradient(
                        0f to Color.Black,
                        1f to Color.Transparent,
                        startY = bottomTop,
                        endY = size.height,
                    )
                    val edgePaint = androidx.compose.ui.graphics.Paint()
                    onDrawWithContent {
                        if (edge <= 0.5f || bottomTop <= edge) {
                            drawContent()
                            return@onDrawWithContent
                        }
                        // Draw >92% central lyrics directly with zero full-viewport offscreen FBO.
                        clipRect(
                            left = 0f, top = edge, right = size.width, bottom = bottomTop,
                        ) {
                            this@onDrawWithContent.drawContent()
                        }
                        val canvas = drawContext.canvas
                        canvas.saveLayer(topRect, edgePaint)
                        try {
                            clipRect(
                                left = 0f, top = 0f, right = size.width, bottom = edge,
                            ) {
                                this@onDrawWithContent.drawContent()
                                drawRect(
                                    brush = topMask,
                                    topLeft = androidx.compose.ui.geometry.Offset.Zero,
                                    size = topRect.size,
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        } finally {
                            canvas.restore()
                        }
                        canvas.saveLayer(bottomRect, edgePaint)
                        try {
                            clipRect(
                                left = 0f, top = bottomTop, right = size.width, bottom = size.height,
                            ) {
                                this@onDrawWithContent.drawContent()
                                drawRect(
                                    brush = bottomMask,
                                    topLeft = bottomRect.topLeft,
                                    size = bottomRect.size,
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        } finally {
                            canvas.restore()
                        }
                    }
                }
                .nestedScroll(userScrollConnection),
            contentPadding = PaddingValues(
                top = maxHeight * LYRICS_ANCHOR_FRACTION,
                bottom = maxHeight * (1f - LYRICS_ANCHOR_FRACTION),
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(
                items = document.lines,
                key = { index, line -> "${line.timeMs}:$index" },
                contentType = { _, _ -> "lyric_line" },
            ) { index, line ->
                val visualIndex = if (manualBrowse) browseFocus ?: currentIndex else currentIndex
                val relativeIndex = if (visualIndex >= 0) index - visualIndex else Int.MAX_VALUE
                val playingLine = index == currentIndex
                val tapAction = resolveLyricLineTap(manualBrowse, index, visualIndex)
                val seekPosition = if (tapAction == LyricLineTapAction.SEEK_TO_HIGHLIGHTED && line.text.isNotBlank()) {
                    lyricSeekPosition(line.timeMs, offsetMs)
                } else {
                    null
                }
                // Reserve the emphasized text's bounds in both states. Only drawing changes,
                // so line wrapping, browsing anchors and the playback controls cannot jump.
                // Clamp distance outside -2..2 so off-focus rows never restart transitions on every tick.
                val focusDistance = if (relativeIndex == Int.MAX_VALUE) 3 else relativeIndex.coerceIn(-3, 3)
                val focus = LyricRowFocus(focusDistance, manualBrowse, followIsLive)
                val emphasis = updateTransition(focus, label = "lyricEmphasis")
                val lyricScale = emphasis.animateFloat(
                    transitionSpec = { typeMotion }, label = "currentLyricSize",
                ) { if (it.distance == 0) 1f else 1f / CURRENT_LYRIC_SIZE_RATIO }
                val lyricAlpha = emphasis.animateFloat(
                    transitionSpec = { motion.optical(180) }, label = "currentLyricLight",
                ) { lyricLineAlpha(it.distance) }
                val lyricLift = emphasis.animateFloat(
                    transitionSpec = { typeMotion }, label = "currentLyricLift",
                ) {
                    when {
                        it.distance != 0 || it.browsing || !motion.spatialMotionEnabled -> 0f
                        it.live -> -4f
                        else -> -2.5f
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { translationY = followMotion.rowOffsetPx(index) }
                        .testTag(if (seekPosition == null) "lyrics_line_$index" else "lyrics_browse_seek_row_$index")
                        .semantics { selected = playingLine }
                        .clip(LyricLineClipShape)
                        .clickable(onClickLabel = if (seekPosition == null) "返回封面" else "跳到这句歌词") {
                            if (seekPosition == null) {
                                onRequestArtwork()
                            } else {
                                onSeek(seekPosition)
                                returnToLive()
                            }
                        }
                        // The player already provides the same 24 dp gutters as its controls.
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.Start,
                ) {
                    WordTimedLyricText(
                        line = line,
                        active = playingLine,
                        lyricPositionMs = lyricPositionMs,
                        lyricPositionExactMs = lyricPositionExactMs,
                        style = lineStyle,
                        modifier = Modifier.fillMaxWidth().graphicsLayer {
                            scaleX = lyricScale.value.coerceAtMost(1f)
                            scaleY = lyricScale.value.coerceAtMost(1.04f)
                            alpha = lyricAlpha.value
                            translationY = lyricLift.value.dp.toPx()
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        },
                    )
                    if (showTranslation) {
                        line.translation?.takeIf(String::isNotBlank)?.let { translation ->
                            Text(
                                text = translation,
                                color = Color.White,
                                fontSize = (fontSizeSp * 0.62f).coerceAtLeast(14f).sp,
                                fontWeight = FontWeight.Normal,
                                lineHeight = (fontSizeSp * 0.82f).sp,
                                textAlign = TextAlign.Start,
                                softWrap = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 5.dp)
                                    .graphicsLayer {
                                        alpha = (lyricAlpha.value * .72f).coerceIn(.2f, .7f)
                                        translationY = lyricLift.value.dp.toPx()
                                        compositingStrategy = CompositingStrategy.ModulateAlpha
                                    },
                            )
                        }
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = manualBrowse,
            modifier = Modifier.align(Alignment.TopEnd),
            enter = fadeIn(motion.optical(140)),
            exit = fadeOut(motion.optical(110)),
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .testTag("lyrics_return_to_current")
                    .clickable(
                        enabled = manualBrowse,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClick = ::returnToLive,
                    ),
                contentAlignment = Alignment.TopEnd,
            ) {
                // Match the header's visual column without moving the 48 dp touch target.
                Box(
                    modifier = Modifier.size(width = LyricsActionGlyphSize, height = LyricsActionSlotSize),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = "回到当前歌词",
                        tint = SoftLiquidPearlWhite,
                        modifier = Modifier.size(23.dp),
                    )
                }
            }
        }
    }
}

private data class LyricRowFocus(val distance: Int, val browsing: Boolean, val live: Boolean)

private val LyricLineClipShape = RoundedCornerShape(10.dp)

internal enum class LyricLineTapAction {
    RETURN_TO_ARTWORK,
    SEEK_TO_HIGHLIGHTED,
}

internal fun resolveLyricLineTap(
    manualBrowse: Boolean,
    tappedIndex: Int,
    highlightedIndex: Int,
): LyricLineTapAction =
    if (manualBrowse && tappedIndex == highlightedIndex) LyricLineTapAction.SEEK_TO_HIGHLIGHTED
    else LyricLineTapAction.RETURN_TO_ARTWORK

internal fun lyricSeekPosition(timeMs: Long, offsetMs: Long): Long? =
    timeMs.takeIf { it >= 0L }?.let { (it - offsetMs).coerceAtLeast(0L) }

internal fun lyricBrowseReturnDelayMs(manualBrowse: Boolean, isPlaying: Boolean, isScrolling: Boolean): Long? =
    if (manualBrowse && isPlaying && !isScrolling) 4_000L else null
