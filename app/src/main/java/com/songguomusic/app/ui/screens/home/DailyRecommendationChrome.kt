package com.songguomusic.app.ui.screens.home

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontFamily
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.chrome.ChromeBackdropHandoff
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text

internal const val DAILY_RECOMMENDATION_TITLE = "每日推荐"

private val RecommendationActionShape = RoundedCornerShape(percent = 50)
internal val RecommendationHeaderHeight = 80.dp
internal val RecommendationHorizontalPadding = PageCardMetrics.HorizontalPadding

/** A change of input owner must not change the sampling weights, even on a reversal.
 * The two pages have different fade durations. Normalize their visible contribution
 * so the gap between the ramps never adds a black layer inside the glass. */
internal fun dailyHeaderListWeight(shelfAlpha: Float, listAlpha: Float): Float {
    val shelf = shelfAlpha.coerceIn(0f, 1f)
    val list = listAlpha.coerceIn(0f, 1f)
    return if (shelf + list > 0f) list / (shelf + list) else .5f
}

/** Match the body-only playback material without recording any new page or foreground. */
@Composable
private fun RecommendationChromeMaterial(handoff: ChromeBackdropHandoff?, content: @Composable () -> Unit) {
    ProvideSongChromePlaybackMaterial(
        source = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current,
        dark = !LocalGlassDarkInk.current,
        reducedMotion = !LocalSongMotion.current.spatialMotionEnabled,
        backdropHandoff = handoff,
        content = content,
    )
}

/** Recommendation pages share one leading title and a trailing refresh action. */
@Composable
internal fun DailyRecommendationHeader(
    source: MusicSource,
    refreshEnabled: Boolean,
    onRefresh: () -> Unit,
    collection: NeteaseRecommendationCollection = NeteaseRecommendationCollection.DAILY,
    modifier: Modifier = Modifier,
    onReturnToShelf: (() -> Unit)? = null,
    shelfExpansion: (() -> Float)? = null,
    backdropHandoff: ChromeBackdropHandoff? = null,
) {
    RecommendationChromeMaterial(backdropHandoff) {
        val material = rememberSongChromeNavigationMaterial()
        val title = when (source) {
            MusicSource.NETEASE -> collection.title
            MusicSource.QQ -> DAILY_RECOMMENDATION_TITLE
            MusicSource.KUGOU -> "酷狗音乐推荐"
            else -> "${source.displayName}推荐"
        }
        val glassInk = if (LocalGlassDarkInk.current) Color(0xFF24272D) else Color.White
        RecommendationHeaderRow(title, modifier) {
            if (shelfExpansion != null) {
                RecommendationShelfCapsule(material != null, glassInk, shelfExpansion,
                    onReturnToShelf, refreshEnabled, onRefresh)
            } else RecommendationGlassAction(materialAvailable = material != null,
                enabled = refreshEnabled, onClick = onRefresh, tag = "recommendation_refresh",
                surfaceInset = PageHeaderMetrics.ButtonSurfaceInset, elasticTap = true) {
                Icon(Icons.Filled.Refresh, "刷新", Modifier.size(PageHeaderMetrics.IconSize),
                    tint = glassInk.copy(alpha = if (refreshEnabled) 1f else .38f))
            }
        }
    }
}

/** Stable title and refresh anchors. Only the glass's leading edge and the album glyph travel. */
@Composable
private fun RecommendationShelfCapsule(
    materialAvailable: Boolean,
    ink: Color,
    expansion: () -> Float,
    onReturnToShelf: (() -> Unit)?,
    refreshEnabled: Boolean,
    onRefresh: () -> Unit,
) {
    val touch = PageHeaderMetrics.TouchSize
    val fraction = expansion().coerceIn(0f, 1f)
    Box(Modifier.width(touch * 2).height(touch), contentAlignment = Alignment.CenterEnd) {
        Box(Modifier.width(touch * (1f + fraction)).height(touch)
            .padding(PageHeaderMetrics.ButtonSurfaceInset)
            .shadow(6.dp, RecommendationActionShape, clip = false,
                ambientColor = Color.Black.copy(alpha = .22f), spotColor = Color.Black.copy(alpha = .22f))
            .then(if (Build.VERSION.SDK_INT >= 31 && materialAvailable)
                Modifier.songChromePlaybackMaterial(RecommendationActionShape)
                else Modifier.clearLiquidGlass(RecommendationActionShape, role = GlassRenderRole.CONTROL))
            .clip(RecommendationActionShape))
        if (fraction > 0f) {
            val reveal = ((fraction - .2f) / .8f).coerceIn(0f, 1f)
            val album = Modifier.align(Alignment.CenterStart).size(touch).graphicsLayer {
                translationX = size.width * (1f - fraction)
                alpha = reveal
                scaleX = reveal
                scaleY = reveal
            }
            if (onReturnToShelf != null) {
                GlassIconButton(onClick = onReturnToShelf, elasticTap = true,
                    modifier = album.testTag("recommendation_return_to_shelf")) {
                    Icon(Icons.Filled.Album, "返回唱片", Modifier.size(PageHeaderMetrics.IconSize), tint = ink)
                }
            } else Box(album, contentAlignment = Alignment.Center) {
                // Gesture preview and closing frames are decorative, never hidden touch targets.
                Icon(Icons.Filled.Album, null, Modifier.size(PageHeaderMetrics.IconSize), tint = ink)
            }
        }
        GlassIconButton(onClick = onRefresh, enabled = refreshEnabled, elasticTap = true,
            modifier = Modifier.size(touch).testTag("recommendation_refresh")) {
            Icon(Icons.Filled.Refresh, "刷新", Modifier.size(PageHeaderMetrics.IconSize),
                tint = ink.copy(alpha = if (refreshEnabled) 1f else .38f))
        }
    }
}

@Composable
private fun RecommendationHeaderRow(
    title: String,
    modifier: Modifier,
    refreshAction: @Composable () -> Unit,
) {
    // The button's 2dp inset places its visible edge 16dp from the page edge.
    Row(modifier.fillMaxWidth().height(RecommendationHeaderHeight)
        .padding(start = RecommendationHorizontalPadding, top = 16.dp,
            end = RecommendationHorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset, bottom = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge.copy(
            fontFamily = FontFamily.SansSerif,
            fontSize = PageHeaderMetrics.PageTitleSize, lineHeight = PageHeaderMetrics.PageTitleLineHeight,
            fontWeight = PageHeaderMetrics.TitleWeight, letterSpacing = 0.sp,
        ), textAlign = TextAlign.Start, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        refreshAction()
    }
}

@Composable
internal fun RecommendationGlassAction(
    materialAvailable: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier.size(PageHeaderMetrics.TouchSize),
    surfaceInset: Dp = PageHeaderMetrics.ButtonSurfaceInset,
    elasticTap: Boolean = false,
    glassModifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    GlassIconButton(onClick = onClick, enabled = enabled, modifier = modifier.testTag(tag), elasticTap = elasticTap) {
        // Material and glyph receive the existing button's one press response together.
        Box(Modifier.fillMaxSize().padding(surfaceInset)) {
            Box(Modifier.fillMaxSize().then(glassModifier), contentAlignment = Alignment.Center) {
                Box(Modifier.matchParentSize().then(if (Build.VERSION.SDK_INT >= 31 && materialAvailable)
                    Modifier.songChromePlaybackMaterial(RecommendationActionShape)
                    else Modifier.clearLiquidGlass(RecommendationActionShape, role = GlassRenderRole.CONTROL))
                    .clip(RecommendationActionShape))
                content()
            }
        }
    }
}
