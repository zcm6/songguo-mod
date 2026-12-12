package com.songguomusic.app.ui.screens.home

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.favoriteCelebration
import com.songguomusic.app.ui.components.rememberFavoriteCelebration
import com.songguomusic.app.ui.components.SongVipBadge
import com.songguomusic.app.ui.components.GlassDropdownMenuItem
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.requiresVipBadge
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.delay

internal val DailyShelfListHintHeight = 48.dp

/** A compact native type hierarchy leaves the record sleeve as the dominant object. */
@Composable
internal fun DailyShelfMetadata(song: Song, modifier: Modifier = Modifier) {
    val titleLineHeight = 30.sp
    val artistLineHeight = 18.sp
    val density = LocalDensity.current
    val titleSlotHeight = with(density) { titleLineHeight.toDp() }
    val artistSlotHeight = with(density) { artistLineHeight.toDp() }.coerceAtLeast(15.dp)
    // Browsing replaces the text without resizing the adjacent WebGL viewport.
    Column(modifier.fillMaxWidth().padding(horizontal = RecommendationHorizontalPadding, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = song.title,
            modifier = Modifier.fillMaxWidth().height(titleSlotHeight).wrapContentHeight(unbounded = true)
                .songMetadataMarquee().testTag("daily_shelf_selected"),
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = FontFamily.SansSerif,
                fontSize = 24.sp,
                lineHeight = titleLineHeight,
                letterSpacing = (-.25).sp,
                fontWeight = FontWeight.Medium,
            ),
            textAlign = TextAlign.Center,
            maxLines = 1,
            minLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
        Spacer(Modifier.height(9.dp))
        Row(Modifier.fillMaxWidth().height(artistSlotHeight), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            Text(
                text = song.displayArtist,
                modifier = Modifier.weight(1f, fill = false).wrapContentHeight(unbounded = true).songMetadataMarquee(),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 13.sp,
                    lineHeight = artistLineHeight,
                    letterSpacing = .15.sp,
                    fontWeight = FontWeight.Normal,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
            )
            if (song.requiresVipBadge()) {
                Spacer(Modifier.width(7.dp))
                SongVipBadge(song)
            }
            if (song.platformData["unplayable_reason"] != null) {
                Spacer(Modifier.width(7.dp))
                Icon(Icons.Filled.Lock, "当前账号无播放权益", Modifier.size(15.dp))
            }
        }
    }
}

@Composable
internal fun DailyShelfControls(
    song: Song,
    isFavorite: Boolean?,
    busy: Boolean,
    playBusy: Boolean,
    favoriteBusy: Boolean,
    canStartPlayback: () -> Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToPlaylist: () -> Unit,
    moreExpanded: Boolean,
    onMoreExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(song.stableKey) { onMoreExpandedChange(false) }
    val favoriteFeedback = rememberFavoriteCelebration(song.stableKey.takeIf { isFavorite != null }, isFavorite)
    Row(modifier.fillMaxWidth().padding(horizontal = RecommendationHorizontalPadding, vertical = 8.dp).height(60.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        DailyShelfGlassAction("daily_shelf_favorite", { favoriteFeedback.toggle(isFavorite, onToggleFavorite) },
            enabled = !busy && !favoriteBusy, pending = favoriteBusy, elasticTap = true,
            modifier = Modifier.semantics { if (favoriteBusy) stateDescription = "正在同步红心" }) {
            SoftLiquidIcon(
                glyph = if (isFavorite == true) SoftLiquidGlyph.FAVORITE_FILLED else SoftLiquidGlyph.FAVORITE_OUTLINE,
                contentDescription = when (isFavorite) {
                    true -> "取消红心"
                    false -> "添加红心"
                    null -> "读取红心状态并切换"
                },
                modifier = Modifier.size(PageHeaderMetrics.IconSize).favoriteCelebration(favoriteFeedback),
                tint = if (isFavorite == true) SoftLiquidActiveTint else SoftLiquidPearlWhite,
            )
        }
        DailyShelfPlayButton(
            connecting = playBusy,
            enabled = !busy && !playBusy && canStartPlayback(),
            onClick = { if (canStartPlayback()) onPlay() },
            modifier = Modifier.weight(1f),
        )
        Box {
            val moreKey = remember { "daily-shelf-more:${java.util.UUID.randomUUID()}" }
            val moreVisual = rememberSurfaceVisual()
            val moreGlyph = rememberSurfaceVisual()
            SideEffect { moreVisual.foreground = moreGlyph }
            DailyShelfGlassAction("daily_shelf_more", { onMoreExpandedChange(!moreExpanded) },
                glassModifier = Modifier.surfaceControlSource(moreVisual, listOf(moreKey), PageHeaderMetrics.ButtonSurfaceSize / 2)) {
                DailyShelfMoreIcon(Modifier.size(PageHeaderMetrics.IconSize).recordSurfaceVisual(moreGlyph))
            }
            LiquidGlassDropdownMenu(
                expanded = moreExpanded,
                onDismissRequest = { onMoreExpandedChange(false) },
                ownerInline = true,
                returnTargetKey = moreKey,
                paneTitle = "歌曲操作",
            ) {
                GlassDropdownMenuItem(
                    text = { Text("下一首播放") },
                    leadingIcon = {
                        SoftLiquidIcon(SoftLiquidGlyph.NEXT, modifier = Modifier.size(22.dp))
                    },
                    enabled = !busy && !playBusy && song.platformData["unplayable_reason"] == null,
                    executeImmediately = true,
                    onClick = {
                        onMoreExpandedChange(false)
                        onPlayNext()
                    },
                )
                GlassDropdownMenuItem(
                    text = { Text("添加到歌单") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null, Modifier.size(22.dp)) },
                    enabled = !busy && !playBusy,
                    opensChildSurface = true,
                    onClick = {
                        onMoreExpandedChange(false)
                        onAddToPlaylist()
                    },
                )
            }
        }
    }
}

@Composable
private fun DailyShelfMoreIcon(modifier: Modifier) {
    Box(modifier.semantics { contentDescription = "更多操作" }.drawWithCache {
        val radius = size.width * .095f
        val dots = List(3) { index ->
            val center = Offset(size.width * .5f, size.height * (.25f + .25f * index))
            center to Brush.radialGradient(
                listOf(Color.White, SoftLiquidPearlWhite, Color(0xFFA69A9F)),
                center = center - Offset(radius * .35f, radius * .45f),
                radius = radius * 1.7f,
            )
        }
        onDrawBehind {
            for ((center, brush) in dots) {
                drawCircle(brush = brush, radius = radius, center = center)
            }
        }
    })
}

@Composable
internal fun DailyShelfListHint(onShowList: () -> Unit, swipeProgress: () -> Float, modifier: Modifier = Modifier) {
    val motion = LocalSongMotion.current
    val cue = remember { Animatable(0f) }
    val introAlpha = remember { Animatable(1f) }
    val latestMotion by rememberUpdatedState(motion)
    val layoutDirection = LocalLayoutDirection.current
    val iconSize = 22.dp
    val interactions = remember { MutableInteractionSource() }
    val ready by remember(swipeProgress) { derivedStateOf { swipeProgress() >= 1f } }
    LaunchedEffect(Unit) {
        delay(1600L)
        introAlpha.animateTo(0f, latestMotion.optical(220))
    }
    LaunchedEffect(motion) {
        if (motion.spatialMotionEnabled) {
            cue.animateTo(1f, motion.response(650))
            cue.animateTo(0f, motion.response(1000))
        } else cue.snapTo(0f)
    }
    Box(modifier.fillMaxWidth().padding(horizontal = RecommendationHorizontalPadding).height(DailyShelfListHintHeight)
        .testTag("daily_shelf_list_hint").clip(RoundedCornerShape(24.dp))
        .semantics {
            contentDescription = "查看歌曲列表"
            stateDescription = if (ready) "松开查看歌曲列表" else "上滑或点击查看歌曲列表"
        }
        .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onShowList),
        contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().drawWithCache {
            val center = Offset(size.width * .5f, size.height * .55f)
            val radius = 24.dp.toPx()
            val glowBrush = Brush.radialGradient(
                listOf(SoftLiquidPearlWhite.copy(alpha = .24f), Color.Transparent),
                center = center,
                radius = radius,
            )
            val maxHalfLine = 36.dp.toPx()
            val lineY = size.height - 24.dp.toPx()
            val lineBrush = Brush.horizontalGradient(
                listOf(Color.Transparent, SoftLiquidPearlWhite.copy(alpha = .50f), Color.Transparent),
                startX = center.x - maxHalfLine,
                endX = center.x + maxHalfLine,
            )
            val strokePx = 1.dp.toPx()
            onDrawBehind {
                val strength = maxOf(cue.value, swipeProgress().coerceIn(0f, 1f))
                if (strength <= .001f) return@onDrawBehind
                drawCircle(glowBrush, radius = radius, center = center, alpha = strength)
                val halfLine = (28f + 8f * strength).dp.toPx()
                drawLine(
                    brush = lineBrush,
                    start = Offset(center.x - halfLine, lineY),
                    end = Offset(center.x + halfLine, lineY),
                    strokeWidth = strokePx,
                    cap = StrokeCap.Round,
                    alpha = strength,
                )
            }
        })
        Row(Modifier.align(Alignment.BottomCenter).graphicsLayer {
            val strength = maxOf(cue.value, swipeProgress().coerceIn(0f, 1f))
            translationY = -6.dp.toPx() -
                (if (motion.spatialMotionEnabled) 3.dp.toPx() * strength else 0f)
            val direction = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
            translationX = (size.width - iconSize.toPx()) * .5f * (1f - introAlpha.value) * direction
            alpha = .76f + .24f * strength
        }, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.KeyboardArrowUp, null, Modifier.size(iconSize), tint = SoftLiquidPearlWhite)
            Text("上滑查看歌曲列表",
                modifier = Modifier.graphicsLayer { alpha = introAlpha.value }.clearAndSetSemantics { },
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
                color = SoftLiquidPearlWhite, maxLines = 1)
        }
    }
}

/** The daily controls sample the same optical material as the Home settings capsule. */
@Composable
internal fun DailyShelfGlassAction(
    tag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    glassModifier: Modifier = Modifier,
    pending: Boolean = false,
    elasticTap: Boolean = false,
    content: @Composable () -> Unit,
) {
    RecommendationGlassAction(
        materialAvailable = rememberSongChromeNavigationMaterial() != null,
        enabled = enabled,
        onClick = onClick,
        tag = tag,
        modifier = modifier.size(PageHeaderMetrics.TouchSize),
        elasticTap = elasticTap,
        glassModifier = Modifier.shadow(6.dp, CircleShape, clip = false,
            ambientColor = Color.Black.copy(alpha = .22f), spotColor = Color.Black.copy(alpha = .22f))
            .then(glassModifier),
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (enabled || pending) 1f else .42f },
            contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
private fun DailyShelfPlayButton(connecting: Boolean, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(50)
    RecommendationGlassAction(
        materialAvailable = rememberSongChromeNavigationMaterial() != null,
        enabled = enabled,
        onClick = onClick,
        tag = "daily_shelf_play",
        elasticTap = true,
        modifier = modifier.height(PageHeaderMetrics.TouchSize),
        glassModifier = Modifier.shadow(6.dp, shape, clip = false,
            ambientColor = Color.Black.copy(alpha = .22f), spotColor = Color.Black.copy(alpha = .22f)),
    ) {
        Row(Modifier.fillMaxSize().graphicsLayer { alpha = if (enabled || connecting) 1f else .55f },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            SoftLiquidIcon(glyph = SoftLiquidGlyph.PLAY, tint = SoftLiquidPearlWhite,
                modifier = Modifier.size(PageHeaderMetrics.IconSize))
            Spacer(Modifier.width(PageHeaderMetrics.ButtonContentGap))
            Text(if (connecting) "正在连接" else "播放这首", color = SoftLiquidPearlWhite,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
                    fontSize = PageHeaderMetrics.ButtonLabelSize,
                    lineHeight = PageHeaderMetrics.ButtonLabelLineHeight, letterSpacing = .25.sp,
                ), maxLines = 1)
        }
    }
}
