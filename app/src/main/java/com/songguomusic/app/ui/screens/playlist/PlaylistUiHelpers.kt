package com.songguomusic.app.ui.screens.playlist

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.ui.components.AccountCardFusion
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.glass.DemoContinuousShape
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.screens.mine.LibraryPullRefreshMark
import com.songguomusic.app.ui.screens.mine.libraryPullListOffset
import com.songguomusic.app.ui.screens.mine.rememberLibraryPullRefreshState
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Never present raw transport diagnostics, certificates, signed URLs or response bodies. */
internal fun playlistLoadErrorMessage(error: Throwable, platform: String): String {
    val causes = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
    return when {
        causes.any { it is SSLException } -> "${platform}连接安全校验失败，请稍后重试"
        causes.any { it is SocketTimeoutException } -> "${platform}歌单加载超时，请重试"
        causes.any { it is UnknownHostException } -> "暂时无法连接${platform}，请检查网络后重试"
        else -> "${platform}歌单加载失败，请重试；若持续失败，请检查账号登录状态"
    }
}

@Composable
internal fun PlaylistSelectableSongRow(
    selection: PlaylistBatchSelection,
    index: Int,
    song: Song,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val active = selection.active
    val selectionTarget = if (active) {
        val selected = selection.contains(index, song)
        val ink = MaterialTheme.colorScheme.onSurface
        val highlight = animateFloatAsState(
            targetValue = if (selected) 1f else 0f,
            animationSpec = LocalSongMotion.current.optical(140),
            label = "playlistRowSelection",
        )
        Modifier.selectable(
            selected = selected,
            enabled = enabled,
            interactionSource = null,
            indication = null,
            onClick = { if (selection.active) selection.toggle(index, song) },
        )
            .semantics { contentDescription = "${song.title}，${song.displayArtist}" }
            .testTag("playlist_batch_row_$index")
            .drawBehind {
                val amount = highlight.value
                if (amount <= 0f) return@drawBehind
                val insetX = 6.dp.toPx()
                val insetY = 3.dp.toPx()
                val rowSize = Size(size.width - insetX * 2, size.height - insetY * 2)
                if (rowSize.width <= 0f || rowSize.height <= 0f) return@drawBehind
                val corner = CornerRadius(13.dp.toPx())
                val topLeft = Offset(insetX, insetY)
                drawRoundRect(ink.copy(alpha = .19f * amount), topLeft, rowSize, corner)
                drawRoundRect(ink.copy(alpha = .40f * amount), topLeft, rowSize, corner, style = Stroke(1.dp.toPx()))
            }
    } else Modifier

    Box(Modifier.fillMaxWidth().then(selectionTarget)) {
        Box(if (active) Modifier.clearAndSetSemantics { } else Modifier) { content() }
    }
}

private const val GlyphViewport = 24f
private const val DotRadius = 2f
private const val DotSpacing = 6f
private const val CloseHalfLength = 8.9f
private const val CloseHalfWidth = 1f

/** The two outer dots stretch into the cross while the middle dot joins its center. */
@Composable
internal fun PlaylistTopBarTrailingGlyph(
    progress: () -> Float,
    showSearch: Boolean,
    showMore: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!showMore && !showSearch) return
    val ink = LocalContentColor.current
    Canvas(modifier) {
        val sample = if (showSearch) progress() else 0f
        val shown = if (sample.isFinite()) sample.coerceIn(0f, 1f) else 0f
        val unit = size.minDimension / GlyphViewport
        if (!showMore) {
            val reveal = referenceCardSmoothPhase(shown, .22f, .65f)
            val scale = unit * (.88f + .12f * reveal)
            val color = ink.copy(alpha = ink.alpha * reveal)
            drawGlyphStroke(center, 45f, CloseHalfLength, CloseHalfWidth, 0f, scale, color)
            drawGlyphStroke(center, -45f, CloseHalfLength, CloseHalfWidth, 0f, scale, color)
            return@Canvas
        }

        val gather = referenceCardSmoothPhase(shown, .04f, .76f)
        val unfold = referenceCardSmoothPhase(shown, .12f, 1f)
        // Borrow the shell's overtravel. Interrupting or reversing it moves the same shapes.
        val spring = if (sample.isFinite()) ((sample - shown) * 8f).coerceIn(-.16f, .16f) else 0f
        val separation = DotSpacing * (1f - gather) * (1f + spring) * unit
        val halfLength = DotRadius + (CloseHalfLength - DotRadius) * unfold +
            CloseHalfLength * spring.coerceAtLeast(0f)
        val halfWidth = DotRadius + (CloseHalfWidth - DotRadius) * unfold
        val cap = halfWidth * (1f - unfold)
        val angle = 45f * unfold
        val middleRadius = DotRadius * (1f - referenceCardSmoothPhase(shown, .18f, .78f)) * unit
        drawCircle(ink, radius = middleRadius, center = center)
        drawGlyphStroke(center - Offset(0f, separation), angle, halfLength, halfWidth, cap, unit, ink)
        drawGlyphStroke(center + Offset(0f, separation), -angle, halfLength, halfWidth, cap, unit, ink)
    }
}

private fun DrawScope.drawGlyphStroke(
    pivot: Offset,
    degrees: Float,
    halfLength: Float,
    halfWidth: Float,
    cap: Float,
    unit: Float,
    ink: Color,
) {
    val half = Offset(halfLength * unit, halfWidth * unit)
    rotate(degrees, pivot) {
        drawRoundRect(
            color = ink,
            topLeft = pivot - half,
            size = Size(half.x * 2f, half.y * 2f),
            cornerRadius = CornerRadius(cap * unit),
        )
    }
}

internal data class SongCollectionRefresh(
    val refreshing: Boolean,
    val enabled: Boolean,
    val onRefresh: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongCollectionPagePullRefresh(
    refresh: SongCollectionRefresh,
    modifier: Modifier = Modifier,
    needsVerticalGestureSource: Boolean = false,
    content: @Composable () -> Unit,
) {
    val state = rememberLibraryPullRefreshState()
    val spatialMotion = LocalSongMotion.current.spatialMotionEnabled
    val emptyScroll = rememberScrollableState { 0f }
    val pullVisible by remember(state) { derivedStateOf { state.distanceFraction > 0f } }
    Box(modifier.fillMaxSize().testTag("song_collection_pull_to_refresh")
        // Below this boundary, track scrolling and header expansion consume their deltas first.
        .pullToRefresh(refresh.refreshing, state, enabled = refresh.enabled, onRefresh = refresh.onRefresh)
        .semantics {
            if (refresh.enabled && !refresh.refreshing) {
                customActions = listOf(CustomAccessibilityAction("刷新页面") { refresh.onRefresh(); true })
            }
        }) {
        Box(Modifier.fillMaxSize()
            .then(if (needsVerticalGestureSource) {
                Modifier.scrollable(emptyScroll, Orientation.Vertical, enabled = refresh.enabled)
            } else Modifier)
            .graphicsLayer {
                if (spatialMotion) translationY = libraryPullListOffset(state.distanceFraction).dp.toPx()
            }) {
            content()
        }
        if (refresh.refreshing || pullVisible) {
            LibraryPullRefreshMark(state, refresh.refreshing, Modifier.align(Alignment.TopCenter)
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 4.dp))
        }
    }
}

/** Keep the visible song anchored when refresh inserts or moves tracks above it. */
internal fun songCollectionRowKeys(songs: List<Song>): List<String> {
    val occurrences = mutableMapOf<String, Int>()
    return songs.map { song ->
        val stable = song.platformRowKey()
        val identity = "${stable.length}:$stable${song.platformData["fileid"].orEmpty()}"
        val count = occurrences.getOrDefault(identity, 0)
        occurrences[identity] = count + 1
        "$count:$identity"
    }
}

internal fun playlistBatchGlassShape(
    progress: Float,
    width: Float,
    height: Float,
    touchSize: Float,
    inset: Float,
    actionWidth: Float,
    density: Float,
    locatorProgress: Float = 0f,
): AccountCardFusion {
    val radius = (touchSize / 2f - inset).coerceAtLeast(1f)
    val right = width - inset
    val origin = right - radius
    val centerY = height / 2f
    val openingBounce = ((progress - 1f) * 30f).coerceIn(0f, 1f)
    val closingBounce = (-progress * 36f).coerceIn(0f, 1f)
    val restingWidth = radius * 2f + touchSize * locatorProgress.coerceIn(0f, 1.08f)
    val capsuleWidth = mix(restingWidth, actionWidth - inset * 2f,
        referenceCardSmoothPhase(progress, 0f, .60f))
    val leadingEdge = right - capsuleWidth - openingBounce * 4f * density + closingBounce * 2f * density
    val discRadius = radius * referenceCardSmoothPhase(progress, .06f, .44f) + openingBounce * .7f * density
    val discCenter = mix(origin, touchSize / 2f,
        referenceCardSmoothPhase(progress, .10f, .98f)) - openingBounce * .85f * density
    val neck = mix(-radius * .40f, radius * .25f, referenceCardSmoothPhase(progress, .28f, .60f))
    // The moving disc stretches the left edge of the capsule until the neck narrows.
    // Both lobes follow this same profile when the spring runs in the opposite direction.
    val joinedEdge = minOf(leadingEdge, discCenter + discRadius + neck)
    val bodyRadius = radius + (openingBounce * 1.25f - closingBounce * .95f) * density
    val body = Rect(
        mix(joinedEdge, leadingEdge, referenceCardSmoothPhase(progress, .60f, .82f)),
        centerY - bodyRadius, right, centerY + bodyRadius,
    )
    val blend = 21f * density * referenceCardSmoothPhase(progress, .15f, .34f) *
        (1f - referenceCardSmoothPhase(progress, .62f, .90f))
    return AccountCardFusion(body, bodyRadius, Offset(discCenter, centerY), discRadius, blend,
        horizontalSplit = true)
}

private fun mix(from: Float, to: Float, amount: Float) = from + (to - from) * amount

internal fun playlistBatchCountAlpha(progress: Float, contour: AccountCardFusion, start: Float, gap: Float): Float {
    val clearance = start - (contour.sourceCenter.x + contour.sourceRadius)
    return referenceCardSmoothPhase(progress, .58f, .94f) *
        referenceCardSmoothPhase(clearance / gap.coerceAtLeast(1f))
}

private class BatchGlassSample(fusion: AccountCardFusion) {
    val left = floor(fusion.bounds.left).toInt()
    val top = floor(fusion.bounds.top).toInt()
    val width = (ceil(fusion.bounds.right).toInt() - left).coerceAtLeast(1)
    val height = (ceil(fusion.bounds.bottom).toInt() - top).coerceAtLeast(1)
    val contour = fusion.translate(Offset(-left.toFloat(), -top.toFloat()))
}

private data class BatchGlassContourShape(val contour: AccountCardFusion) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        contour.outline()
}

@Composable
internal fun PlaylistBatchGlass(shape: State<AccountCardFusion>, modifier: Modifier = Modifier) {
    val sample = remember(shape) { derivedStateOf { BatchGlassSample(shape.value) } }
    val material = rememberSongChromeNavigationMaterial()
    // Keep the capture bounded to the live contour. The settled entry only needs its round chip.
    Box(modifier.layout { measurable, constraints ->
        val bounds = sample.value
        val child = measurable.measure(Constraints.fixed(bounds.width, bounds.height))
        layout(constraints.maxWidth, constraints.maxHeight) { child.place(bounds.left, bounds.top) }
    }.then(if (Build.VERSION.SDK_INT >= 31 && material != null) {
        Modifier.songChromePlaybackMaterial(CircleShape, accountFusion = { sample.value.contour })
    } else {
        Modifier.clearLiquidGlass(BatchGlassContourShape(sample.value.contour), role = GlassRenderRole.CONTROL)
    }))
}

internal data class GlassContentBounds(val top: Float, val bottom: Float)

/** Offscreen ends stay outside the clip; visible ends move one-for-one with the actual rows. */
internal fun glassContentBounds(height: Float, firstTop: Float?, lastBottom: Float?, fixedHeader: Boolean,
    radius: Float): GlassContentBounds = GlassContentBounds(
    top = if (fixedHeader) 0f else (firstTop ?: -radius * 2).coerceAtMost(0f),
    bottom = (lastBottom ?: height + radius * 2).coerceIn(0f, height + radius * 2),
)

internal class GlassListGeometry {
    var cardTop by mutableFloatStateOf(0f)
    var source by mutableStateOf<GlassViewport?>(null)
    fun bounds(height: Float, radius: Float): GlassContentBounds {
        val viewport = source ?: return GlassContentBounds(0f, height + radius * 2)
        val offset = viewport.top() - cardTop
        val edges = viewport.edges()
        return glassContentBounds(height, edges.first?.plus(offset), edges.second?.plus(offset),
            fixedHeader = offset > 1f, radius = radius)
    }

    fun lensHeight(viewportHeight: Int, cornerRadiusPx: Float): Int {
        if (source == null) return viewportHeight
        // Continuous corners and their optical rim reach farther than a circular radius.
        return bounds(viewportHeight.toFloat(), cornerRadiusPx * 1.5f).bottom.roundToInt()
    }
}

internal class GlassViewport(val top: () -> Float, val edges: () -> Pair<Float?, Float?>)
internal val LocalGlassListGeometry = compositionLocalOf<GlassListGeometry?> { null }
internal val LocalGlassListActive = compositionLocalOf { true }

internal data class ScrollingGlassShape(private val bounds: GlassContentBounds, private val radius: Float, private val viewportHeight: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        return Outline.Rounded(RoundRect(0f, bounds.top, size.width,
            (bounds.bottom - (viewportHeight - size.height)).coerceAtLeast(bounds.top),
            CornerRadius(radius), CornerRadius(radius), CornerRadius(radius), CornerRadius(radius)))
    }
}

/** Keep the original upper rim while the list itself supplies the lower edge. */
internal data class GlassListTopClip(private val shape: DemoContinuousShape) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val cornerClearance = with(density) { shape.radiusDp.dp.toPx() * 2f }
        return shape.createOutline(Size(size.width, size.height + cornerClearance), layoutDirection, density)
    }
}

/** Track actual visible row edges, without a boolean threshold or an animated corner switch. */
internal fun Modifier.glassListViewport(state: LazyListState): Modifier =
    this.then(GlassListViewportElement(state))

internal fun Modifier.glassListViewport(state: LazyGridState): Modifier =
    this.then(GlassListViewportElement(state))

private data class GlassListViewportElement(
    val state: Any,
) : ModifierNodeElement<GlassListViewportNode>() {
    override fun create(): GlassListViewportNode = GlassListViewportNode(state)
    override fun update(node: GlassListViewportNode) {
        node.updateState(state)
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "glassListViewport"
        properties["state"] = state
    }
}

private class GlassListViewportNode(
    private var state: Any,
) : Modifier.Node(), CompositionLocalConsumerModifierNode, GlobalPositionAwareModifierNode {
    private var top = 0f
    private var registeredGeometry: GlassListGeometry? = null
    private var viewport = buildViewport(state)

    private fun buildViewport(target: Any): GlassViewport = when (target) {
        is LazyListState -> GlassViewport({ top }) {
            val layout = target.layoutInfo
            val items = layout.visibleItemsInfo
            val first = items.firstOrNull { it.index == 0 }?.offset?.toFloat()
            val last = items.lastOrNull { it.index == layout.totalItemsCount - 1 }?.let { (it.offset + it.size).toFloat() }
            first to last
        }
        is LazyGridState -> GlassViewport({ top }) {
            val layout = target.layoutInfo
            val first = layout.visibleItemsInfo.firstOrNull { it.index == 0 }?.offset?.y?.toFloat()
            val last = layout.visibleItemsInfo.lastOrNull { it.index == layout.totalItemsCount - 1 }
                ?.let { (it.offset.y + it.size.height).toFloat() }
            first to last
        }
        else -> GlassViewport({ top }) { null to null }
    }

    fun updateState(newState: Any) {
        if (state !== newState) {
            unregister()
            state = newState
            viewport = buildViewport(newState)
        }
        if (isAttached) syncRegistration()
    }

    private fun syncRegistration() {
        val geometry = currentValueOf(LocalGlassListGeometry)
        val active = currentValueOf(LocalGlassListActive)
        if (active && geometry != null) {
            if (registeredGeometry != null && registeredGeometry !== geometry && registeredGeometry?.source === viewport) {
                registeredGeometry?.source = null
            }
            geometry.source = viewport
            registeredGeometry = geometry
        } else {
            unregister()
        }
    }

    private fun unregister() {
        if (registeredGeometry?.source === viewport) {
            registeredGeometry?.source = null
        }
        registeredGeometry = null
    }

    override fun onAttach() {
        syncRegistration()
    }

    override fun onDetach() {
        unregister()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        top = coordinates.positionInRoot().y
        syncRegistration()
    }
}
