/*
 * Native-space continuation of the Glass Island Android demo 1.4.0 geometry.
 * See app/src/main/assets/licenses/Glass-Island-1.4-SONG-chrome-Apache-2.0.txt.
 */

package com.songguomusic.app.ui.components

import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.GlassAppearance
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.PlaybackMetadataState
import com.songguomusic.app.ui.motion.PlaybackMetadataValue
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.SurfaceHandoff
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.LinkedHashMap
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive

/** The same bounded fraction used by the original layout-based MiniPlayer progress fill. */
internal fun miniPlayerProgressFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

/** Small derivation-only key: source changes and freshly decoded pixels must never share strips. */
internal data class ArtworkDerivedCacheKey(
    val sourceKey: String,
    val bitmapGenerationId: Int,
    val width: Int,
    val height: Int,
)

/**
 * Read an ancestor's existing Snapshot motion state from a glass consumer's draw. Parent-only
 * RenderNode transforms do not otherwise invalidate a child's cached backdrop mapping. Providers
 * chain the inherited callback; this observation never starts a clock or changes material values.
 */
internal val LocalGlassTransformObserver = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Settings details share the parent card's surface instead of adding nested glass cards. */
internal val LocalSettingsDetailStyle = compositionLocalOf { false }

internal fun Modifier.settingsDetailSurface(shape: Shape, touchLight: Boolean = true): Modifier = composed {
    if (LocalSettingsDetailStyle.current) Modifier else {
        Modifier.clearLiquidGlass(shape).then(if (touchLight) Modifier.liquidTouchLight(shape) else Modifier)
    }
}

/** A sibling's actual source footprint and accepted continuous surface transfer.
 * Route/lifecycle guards remain with the Root owner, not this visual contract.
 */
internal data class GlassPanelExitTransferTarget(
    val key: String,
    val sourceAnchor: () -> SurfaceAnchor?,
    val onTransfer: (SurfaceHandoff) -> Boolean,
    val onFinished: (SurfaceHandoff, Boolean) -> Unit,
    val contentDescription: String,
    val testTag: String,
)

/** Content edges measured from the common 12dp glass gutter, not the expanded tab cells.
 * The leading reference is the collapsed 54dp navigation button's HOME glyph.
 * Optical insets include the existing assets' transparent margins; the account's
 * 24-unit USER path ends at x=19.6. No drawable or touch target is resized.
 */
internal object PlaybackChromeContentAlignment {
    val leadingDp = (54f - 25f) / 2f + 25f * 10f / 113f
    val trailingDp = (60f - 25f) / 2f + 25f * (24f - 19.6f) / 24f

    // QUEUE bitmap: 112px wide, painted right edge x=105; slot48 / glyph23.
    val miniEndPaddingDp = trailingDp - (48f - 23f) / 2f - 23f * 7f / 112f
    // Material Delete: viewport24, path right x=19; slot40 / glyph20.
    val queueEndPaddingDp = trailingDp - (40f - 20f) / 2f - 20f * 5f / 24f
    // Material KeyboardArrowDown: viewport24, path right x=18; glyph30.
    val queueHeaderEndPaddingDp = trailingDp - 30f * 6f / 24f
}

/** Rendering can retire after ordinary dismissal without retaining the page's input lease. */
internal fun glassMenuOwnsBackgroundInput(expanded: Boolean, closing: Boolean,
    selectionPending: Boolean, hasChild: Boolean): Boolean =
    expanded && (!closing || selectionPending || hasChild)

/** An expanded caller alone does not prove that an open menu was transferred here. */
internal fun glassMenuRestoresOpenOnRemount(expanded: Boolean, handoff: SurfaceHandoff?): Boolean =
    expanded && handoff?.let { it.retainForReturn && !it.completed } == true

/** The source draw for an older return must leave a reversed or newer menu alone. */
internal fun glassMenuCanFinishReturn(closingToken: Int, activeToken: Int, requestedVisible: Boolean,
    backInProgress: Boolean): Boolean = closingToken == activeToken && !requestedVisible && !backInProgress

/** Only a real compact button in an owned full-window scene can morph into a popover. */
internal fun glassMenuUsesReferenceMorph(requested: Boolean, inline: Boolean, paintsGlass: Boolean,
    anchor: SurfaceAnchor?, compactLimitPx: Float): Boolean = requested && inline && paintsGlass &&
    anchor != null && !anchor.artworkOnly && anchor.bounds.width > 0f && anchor.bounds.height > 0f &&
    maxOf(anchor.bounds.width, anchor.bounds.height) <= compactLimitPx

/** Bounded immutable filter graphs shared across routes, without retaining sampled pixels or owners. */
internal object BackdropBlurEffects {
    private val effects = LinkedHashMap<Float, RenderEffect>(16, .75f, true)

    @Synchronized
    fun effect(radiusPx: Float): RenderEffect? {
        if (!radiusPx.isFinite() || radiusPx <= 0f) return null
        effects[radiusPx]?.let { return it }
        val effect = BlurEffect(null, radiusPx, radiusPx, TileMode.Clamp)
        effects[radiusPx] = effect
        if (effects.size > 16) {
            val oldest = effects.entries.iterator()
            oldest.next()
            oldest.remove()
        }
        return effect
    }
}

/** Insets are relative to the host; the full player already owns its 24 dp screen gutters. */
internal data class QueueHorizontalLayout(
    val contentPadding: Dp,
    val dividerStart: Dp,
    val actionGlyphOffset: Dp,
    val contentEndPadding: Dp = contentPadding,
)

internal fun queueHorizontalLayout(style: QueueDragStyle): QueueHorizontalLayout {
    val inPlayer = style == QueueDragStyle.NOW_PLAYING
    val fromBar = style == QueueDragStyle.PLAYBACK_BAR
    val padding = if (inPlayer) 0.dp else if (fromBar) PlaybackChromeContentAlignment.leadingDp.dp else 20.dp
    return QueueHorizontalLayout(
        contentPadding = padding,
        // The divider follows the text column after the 44 dp artwork and 12 dp gap.
        dividerStart = padding + 44.dp + 12.dp,
        // Preserve 40 dp action slots while moving their 20 dp glyphs to the player's end edge.
        actionGlyphOffset = if (inPlayer) 10.dp else 0.dp,
        contentEndPadding = if (fromBar) PlaybackChromeContentAlignment.queueEndPaddingDp.dp else padding,
    )
}

/** One confirmed real frame, reusable while another request prepares its pixels. */
internal class PlayerArtworkHold<T> {
    private data class Frame<T>(val identity: String, val pixels: T)
    private var frame by mutableStateOf<Frame<T>?>(null)

    fun success(completedIdentity: String, requestedIdentity: String?, pixels: T,
        keepCurrent: Boolean = false): Boolean {
        if (completedIdentity != requestedIdentity) return false
        if (!keepCurrent || frame?.identity != completedIdentity) frame = Frame(completedIdentity, pixels)
        return true
    }

    fun current(requestedIdentity: String?): T? = frame?.takeIf { it.identity == requestedIdentity }?.pixels

    fun pending(requestedIdentity: String?, loading: Boolean): T? =
        frame?.pixels?.takeIf { requestedIdentity != null && loading }

    fun failed(requestedIdentity: String?) {
        // A failed larger preparation must not erase this target's already displayed thumbnail.
        if (frame?.identity != requestedIdentity) frame = null
    }

    fun clear() { frame = null }
}

/** Outer gutters for page cards and card groups; not padding inside cards or between tiles. */
internal object PageCardMetrics {
    val HorizontalPadding = 16.dp
    val PlaylistTopCornerRadius = 30.dp
    // Match the song-row artwork on the left and mirror the same inset on the right.
    val PlaylistHeroHorizontalPadding = HorizontalPadding + MusicListRowMetrics.ArtworkStartPadding
    val RecommendationCornerRadius = 20.dp
    val RecommendationArtworkPadding = 9.dp
    val RecommendationTextInset = RecommendationCornerRadius - RecommendationArtworkPadding
}

internal object PageHeaderMetrics {
    val IconSize = 24.dp
    val TouchSize = 48.dp
    val ButtonSurfaceSize = 44.dp
    val ButtonSurfaceInset = (TouchSize - ButtonSurfaceSize) / 2
    val ButtonLabelSize = 16.sp
    val ButtonLabelLineHeight = 22.sp
    val ButtonContentGap = 8.dp
    val CompactTitleSize = 17.sp
    val CompactTitleLineHeight = 22.sp
    val PageTitleSize = 24.sp
    val PageTitleLineHeight = 30.sp
    val TitleWeight = FontWeight.SemiBold
}

/** The card fits real songs; scrolling may reveal real tail rows, never filler. */
internal data class QueueCardLayout(
    val listHeightDp: Float,
    val visibleRows: Int,
    val initialScrollIndex: Int,
)

internal fun queueCardLayout(
    queueSize: Int,
    currentIndex: Int,
    maxListHeightDp: Float,
    rowHeightDp: Float = 68f,
    maxVisibleRows: Int = 5,
): QueueCardLayout {
    require(rowHeightDp.isFinite() && rowHeightDp > 0f)
    val count = queueSize.coerceAtLeast(0)
    val preferredRows = count.coerceIn(1, maxVisibleRows.coerceAtLeast(1))
    val preferredHeight = preferredRows * rowHeightDp
    val availableHeight = maxListHeightDp.takeIf { it.isFinite() }
        ?.coerceAtLeast(rowHeightDp) ?: preferredHeight
    val height = minOf(preferredHeight, availableHeight)
    val fullRows = floor(height / rowHeightDp).toInt().coerceAtLeast(1)
    val lastStart = (count - fullRows).coerceAtLeast(0)
    val current = if (count == 0) 0 else currentIndex.coerceIn(0, count - 1)
    val start = (current - 1).coerceIn(0, lastStart)
    return QueueCardLayout(height, fullRows, start)
}

/** Consumer-owned arithmetic cache. Live screen sampling and invalidation stay on every draw. */
internal class MenuBackdropMappingCache {
    private var sampledSource: MenuBackdropBasis? = null
    private var sampledPanel: MenuBackdropBasis? = null
    private var sourceKey: MenuBackdropBasis? = null
    private var panelKey: MenuBackdropBasis? = null
    private var insetBits = 0
    private var mapping: MenuBackdropAffine? = null

    fun read(source: LayoutCoordinates?, panel: LayoutCoordinates?, inset: Float): MenuBackdropAffine? {
        // Layout callbacks alone miss parent RenderNode transforms and independent window motion.
        // Reuse basis objects only AFTER fresh four-point sampling and perspective validation.
        sampledSource = source?.liveMenuBasis(sampledSource)
        sampledPanel = panel?.liveMenuBasis(sampledPanel)
        return resolve(sampledSource, sampledPanel, inset)
    }

    internal fun resolve(source: MenuBackdropBasis?, panel: MenuBackdropBasis?, inset: Float): MenuBackdropAffine? {
        if (source != null && panel != null && mapping != null && sourceKey == source &&
            panelKey == panel && insetBits == inset.toRawBits()) return mapping
        val next = if (source != null && panel != null) menuBackdropAffine(source, panel, inset) else null
        sourceKey = if (next != null) source else null
        panelKey = if (next != null) panel else null
        insetBits = inset.toRawBits()
        mapping = next
        return next
    }
}

/** Let the first Activity frame use the current song's real lyrics background. Reads/decode are
 * effect-driven, so waiting for them does not depend on drawing. This listener releases once;
 * later track changes never suspend the window, and missing artwork has a bounded fallback. */
@Composable
internal fun HoldInitialBackgroundDrawUntil(ready: Boolean) {
    val view = LocalView.current
    val currentReady by rememberUpdatedState(ready)
    DisposableEffect(view) {
        val deadline = SystemClock.uptimeMillis() + 600L
        var released = false
        val listener = ViewTreeObserver.OnPreDrawListener {
            if (!released && (currentReady || SystemClock.uptimeMillis() >= deadline)) released = true
            released
        }
        view.viewTreeObserver.addOnPreDrawListener(listener)
        onDispose {
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnPreDrawListener(listener)
        }
    }
    SideEffect { view.invalidate() }
}

/** One frame clock for the whole column, sampled only by each card's existing graphics layer. */
@Composable
internal fun rememberCardEditClock(enabled: Boolean): LongState? {
    val active = enabled && LocalSongMotion.current.spatialMotionEnabled &&
        LocalDecorativeMotionAllowed.current && LocalWindowInfo.current.isWindowFocused
    if (!active) return null
    val elapsed = remember { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(elapsed, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val start = withFrameNanos { it }
            while (isActive) withFrameNanos { elapsed.longValue = it - start }
        }
    }
    return elapsed
}

internal fun cardEditAngle(elapsedNanos: Long, keyHash: Int, durationScale: Float): Float {
    if (elapsedNanos <= 0L || durationScale <= 0f || !durationScale.isFinite()) return 0f
    val elapsed = elapsedNanos.toDouble() / durationScale
    val phase = ((keyHash.toLong() and 0xffffffffL) % 1_009L) / 1_009.0
    val wave = sin(2.0 * PI * ((elapsed / 720_000_000.0) % 1.0 + phase))
    val entrance = (elapsed / 170_000_000.0).coerceAtMost(1.0)
    return (0.62 * wave * entrance).toFloat()
}

enum class PlayerMenuMaterialMode {
    OFF,
    BASIC,
    LIGHT_REFRACTION;

    companion object {
        val DEFAULT = LIGHT_REFRACTION

        fun fromStored(stored: String?): PlayerMenuMaterialMode = when (stored) {
            null -> DEFAULT
            else -> entries.firstOrNull { it.name == stored } ?: BASIC
        }
    }
}

/** Null keeps an unread saved OFF preference from briefly enabling the default material. */
@HiltViewModel
class PlayerMenuMaterialViewModel @Inject constructor(
    settingsRepository: SettingsRepository,
) : ViewModel() {
    val mode: StateFlow<PlayerMenuMaterialMode?> = settingsRepository.playerMenuMaterialMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

/**
 * One physical presentation shared by paint, optics and input. A new content
 * endpoint can be measured without changing this screen-space presentation.
 * The owner supplies the clock; the glass renderer only reads these values.
 */
internal data class ButtonGlassPose(
    val bounds: Rect,
    val cornerRadiusPx: Float,
    val elevationPx: Float,
    val opticalProgress: Float,
    val opticalVelocity: Float = 0f,
    val shellAlpha: Float = 1f,
    val contentAlpha: Float = 1f,
    val accountFusion: AccountCardFusion? = null,
    val accountGlyphAlpha: Float? = null,
    val accountContentBlur: Float? = null,
    val accountContentScale: Float? = null,
) {
    val shellBounds: Rect get() = accountFusion?.bounds ?: bounds

    internal fun valid(): Boolean = bounds.left.isFinite() && bounds.top.isFinite() &&
        bounds.right.isFinite() && bounds.bottom.isFinite() &&
        bounds.width > 0f && bounds.height > 0f && cornerRadiusPx.isFinite() &&
        elevationPx.isFinite() && opticalProgress.isFinite() && opticalVelocity.isFinite() &&
        shellAlpha.isFinite() && contentAlpha.isFinite() &&
        accountGlyphAlpha?.isFinite() != false && accountContentBlur?.isFinite() != false &&
        accountContentScale?.isFinite() != false
}

/** A child of an existing glass carrier keeps its own old background bounds, without a lens. */
internal fun Modifier.nestedGlassFill(shape: Shape, strength: Float = .055f): Modifier =
    this.clip(shape).then(NestedGlassFillElement(shape, strength))

private data class NestedGlassFillElement(
    val shape: Shape,
    val strength: Float,
) : ModifierNodeElement<NestedGlassFillNode>() {
    override fun create(): NestedGlassFillNode = NestedGlassFillNode(shape, strength)
    override fun update(node: NestedGlassFillNode) {
        if (node.shape != shape) {
            node.shape = shape
            node.invalidateOutline()
        }
        node.strength = strength
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "nestedGlassFill"
        properties["shape"] = shape
        properties["strength"] = strength
    }
}

private class NestedGlassFillNode(
    var shape: Shape,
    var strength: Float,
) : Modifier.Node(), CompositionLocalConsumerModifierNode, DrawModifierNode {
    private var cachedOutline: Outline? = null
    private var cachedSize: Size = Size.Unspecified
    private var cachedLayoutDirection: LayoutDirection? = null

    fun invalidateOutline() {
        cachedOutline = null
    }

    override fun ContentDrawScope.draw() {
        val configuration = currentValueOf(LocalGlassConfiguration)
        val parameters = if (currentValueOf(LocalPlaybackGlassOptics)) {
            configuration?.let { cfg ->
                val existingShape = cfg.effective(currentValueOf(LocalGlassComponent))
                cfg.effective(GlassComponent.MINI_PLAYER).copy(
                    cornerRadiusDp = existingShape.cornerRadiusDp,
                    cornerSmoothing = existingShape.cornerSmoothing,
                )
            }
        } else {
            configuration?.effective(currentValueOf(LocalGlassComponent))
        }
        val darkInk = when (parameters?.appearance) {
            GlassAppearance.LIGHT -> true
            GlassAppearance.DARK -> false
            else -> currentValueOf(LocalGlassDarkInk)
        }
        val fill = if (darkInk) Color.Black else Color.White
        val opacity = parameters?.opacity ?: 1f
        val alpha = strength.coerceIn(0f, 1f) * (opacity.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f)
        val reveal = currentValueOf(LocalGlassReveal)
        val visible = (reveal?.invoke() ?: currentValueOf(LocalGlassPanelMotion)?.visualProgress ?: 1f)
            .takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
        if (alpha > 0f && visible > 0f) {
            val outline = cachedOutline?.takeIf { cachedSize == size && cachedLayoutDirection == layoutDirection }
                ?: shape.createOutline(size, layoutDirection, this).also {
                    cachedOutline = it
                    cachedSize = size
                    cachedLayoutDirection = layoutDirection
                }
            drawOutline(outline, fill.copy(alpha = alpha * visible))
        }
        drawContent()
    }
}

/** Transient background refresh banners are suppressed to keep collection screens calm. */
/** Shared geometry for playlist, song and horizontal album rows (not album grid tiles). */
internal object MusicListRowMetrics {
    val ArtworkStartPadding = 16.dp
    val ArtworkSize = 52.dp
    val VerticalPadding = 8.dp
    val DividerThickness = 0.6.dp
}

internal fun musicListRowHeightDp(titleLineHeight: Float, subtitleLineHeight: Float): Float =
    maxOf(68f, titleLineHeight + subtitleLineHeight + 16f)

@Composable
internal fun musicListRowHeight(): Dp {
    val typography = MaterialTheme.typography
    return with(LocalDensity.current) {
        musicListRowHeightDp(
            typography.bodyLarge.lineHeight.toDp().value,
            typography.bodySmall.lineHeight.toDp().value,
        ).dp
    }
}

/** A library row includes its divider; separate song rows measure body and divider independently. */
@Composable
internal fun musicListRowStride(): Dp {
    val height = musicListRowHeight()
    return with(LocalDensity.current) {
        (height.roundToPx() + MusicListRowMetrics.DividerThickness.roundToPx()).toDp()
    }
}

/** Small text-only layers; outgoing strings neither own actions nor appear in accessibility. */
@Composable
internal fun PlaybackMetadataLabel(
    state: PlaybackMetadataState,
    actualText: String,
    field: (PlaybackMetadataValue) -> String,
    modifier: Modifier = Modifier,
    content: @Composable (String, Modifier) -> Unit,
) {
    Box(modifier.clipToBounds().semantics { text = AnnotatedString(actualText) }) {
        val outgoing = state.outgoing
        val layers = if (outgoing == null) listOf(state.current) else listOf(outgoing, state.current)
        for (value in layers) key(value.songKey) {
            val leaving = value === outgoing
            // Only the current label measures the viewport. A long old artist cannot push
            // the actual song's badge/actions or resize the native text during its short exit.
            val size = if (leaving) Modifier.matchParentSize() else Modifier
            content(field(value), size.graphicsLayer {
                alpha = if (outgoing == null) 1f else if (leaving) 1f - state.progress.value else state.progress.value
            }.clearAndSetSemantics {})
        }
    }
}
