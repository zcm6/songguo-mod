package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.ui.glass.GlassRenderRole
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.LocalDemoGlassBackgroundCoverage
import com.songguomusic.app.ui.components.LocalDemoGlassRasterScale
import com.songguomusic.app.ui.components.tintedGlassCard
import com.songguomusic.app.ui.components.tintedGlassSurfaceColors
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import kotlin.math.roundToInt

internal const val PlaylistGroupHeaderKey = "playlist-group-message"
internal const val PlaylistGroupEmptyKey = "playlist-empty"

private data class PlaylistGroupBounds(val top: Float, val bottom: Float)

/** One background lens for the virtualized collection; rows retain their own input and semantics.
 * Only the visible portion plus its optical edge margin is allocated, even for a very long list.
 * The inherited page-background source is sampled directly, never this list's text or artwork. */
@Composable
internal fun UnifiedPlaylistGlassGroup(
    state: LazyListState,
    playlistKeys: List<String>,
    palette: ListeningCardPalette,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val parameters = LocalGlassConfiguration.current?.effective(LocalGlassComponent.current)
    val edgeMargin = with(density) {
        (2f * (parameters?.cornerRadiusDp ?: 24f) + (parameters?.edgeDepthDp ?: 20f) + 2f).dp.toPx()
    }
    val groupKeys = remember(playlistKeys) { playlistKeys.toSet() + PlaylistGroupHeaderKey + PlaylistGroupEmptyKey }
    val boundsState = remember(state, groupKeys, edgeMargin) { derivedStateOf {
        val layout = state.layoutInfo
        val visible = layout.visibleItemsInfo.filter { it.key in groupKeys }
        if (visible.isEmpty() || layout.viewportSize.height <= 0) null else {
            val origin = layout.viewportStartOffset
            // The first list slot is the standalone category navigation. Rows and status
            // messages share the next slot's top, including when the first row is reordered.
            val top = visible.firstOrNull { it.index == 1 }?.let { (it.offset - origin).toFloat() }
                ?: -edgeMargin
            // Reorder previews move stable keys between slots; the physical final slot defines
            // the group's bottom, rather than whichever playlist happened to be last before drag.
            val bottom = visible.firstOrNull { it.index == layout.totalItemsCount - 1 }?.let { (it.offset + it.size - origin).toFloat() }
                ?: layout.viewportSize.height + edgeMargin
            PlaylistGroupBounds(top.coerceAtLeast(-edgeMargin), bottom.coerceAtMost(layout.viewportSize.height + edgeMargin))
                .takeIf { it.bottom > it.top }
        }
    } }
    val hasBounds by remember(boundsState) { derivedStateOf { boundsState.value != null } }
    Box(modifier.fillMaxSize().graphicsLayer {
        // Reuse the existing viewport clip layer; only its raster strategy changes.
        clip = true
        val width = size.width
        val height = size.height
        val bounded = width.isFinite() && height.isFinite() &&
            width > 0f && height > 0f && width <= 4096f && height <= 4096f &&
            kotlin.math.ceil(width.toDouble()).toLong() *
                kotlin.math.ceil(height.toDouble()).toLong() * 4L <= 20L * 1024L * 1024L
        // This keeps the current clip/children live; fractional texture AA is not strict-qualified.
        compositingStrategy = if (android.os.Build.VERSION.SDK_INT >= 33 && bounded)
            CompositingStrategy.Offscreen else CompositingStrategy.Auto
    }) {
        if (hasBounds) {
            PlaylistGroupBackgroundCarrier(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PageCardMetrics.HorizontalPadding)
                    .layout { measurable, constraints ->
                        val rect = boundsState.value
                        val h = rect?.let { (it.bottom - it.top).roundToInt().coerceAtLeast(0) } ?: 0
                        val y = rect?.top?.roundToInt() ?: 0
                        val placeable = measurable.measure(
                            constraints.copy(minHeight = h, maxHeight = h),
                        )
                        layout(placeable.width, h.coerceIn(constraints.minHeight, constraints.maxHeight)) {
                            placeable.place(0, y)
                        }
                    }
                    .testTag("library_playlist_glass_group"),
                palette,
            )
        }
    }
}

/** No children, input or foreground are accepted: only this empty background opts in.
 * Collection rows remain sibling content in their original full-size viewport. */
@Composable
private fun PlaylistGroupBackgroundCarrier(modifier: Modifier, palette: ListeningCardPalette) {
    val inheritedRasterScale = LocalDemoGlassRasterScale.current
    // Only an existing normal-page .75 request opts this empty background into .5.
    // Default/non-page and unrelated inherited values retain their original request.
    CompositionLocalProvider(LocalDemoGlassBackgroundCoverage provides true,
        LocalDemoGlassRasterScale provides if (inheritedRasterScale == .75f) .5f else inheritedRasterScale) {
        Box(modifier.tintedGlassCard(tintedGlassSurfaceColors(palette.backgroundColors),
            palette.accent, RoundedCornerShape(24.dp), role = GlassRenderRole.CONTENT))
    }
}
