package com.songguomusic.app.ui.components

import androidx.lifecycle.compose.currentStateAsState

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemColors
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.qqHasPlaybackPayFlag
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.SurfaceVisual
import com.songguomusic.app.ui.motion.referenceCardContentAlpha
import com.songguomusic.app.ui.motion.referenceCardShadowElevationDp
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.trackSurfaceSource
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Page actions use the daily refresh silhouette inside the native touch target. */
@Composable
internal fun PageGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    elasticTap: Boolean = false,
    surfaceSize: Dp = PageHeaderMetrics.ButtonSurfaceSize,
    content: @Composable () -> Unit,
) {
    val material = rememberSongChromeNavigationMaterial()
    GlassIconButton(onClick = onClick, modifier = modifier.size(PageHeaderMetrics.TouchSize),
        enabled = enabled, elasticTap = elasticTap) {
        Box(Modifier.size(surfaceSize), contentAlignment = Alignment.Center) {
            Box(Modifier.matchParentSize().then(
                if (Build.VERSION.SDK_INT >= 31 && material != null) {
                    Modifier.songChromePlaybackMaterial(CircleShape)
                } else {
                    Modifier.clearLiquidGlass(CircleShape, role = GlassRenderRole.CONTROL)
                }
            ).clip(CircleShape))
            content()
        }
    }
}

private val PlaybackStateGlyphs = listOf(SoftLiquidGlyph.PLAY, SoftLiquidGlyph.PAUSE)
private val PlayModeStateGlyphs = listOf(SoftLiquidGlyph.SHUFFLE, SoftLiquidGlyph.REPEAT_ONE,
    SoftLiquidGlyph.SEQUENTIAL, SoftLiquidGlyph.LOOP_ALL)

/** Each control retains only its own two/four original images, never an unbounded exit list. */
internal fun softLiquidStateGlyphs(glyph: SoftLiquidGlyph): List<SoftLiquidGlyph>? = when (glyph) {
    in PlaybackStateGlyphs -> PlaybackStateGlyphs
    in PlayModeStateGlyphs -> PlayModeStateGlyphs
    else -> null
}

/** One optical animation owns every visible weight, so interrupted blends retain their sum. */
internal data class SoftLiquidGlyphWeights(val first: Float, val second: Float,
    val third: Float = 0f, val fourth: Float = 0f) {
    operator fun get(index: Int): Float = when (index) {
        0 -> first
        1 -> second
        2 -> third
        3 -> fourth
        else -> error("A Soft Liquid control has at most four state glyphs")
    }

    companion object {
        val VectorConverter = TwoWayConverter<SoftLiquidGlyphWeights, AnimationVector4D>(
            convertToVector = { AnimationVector4D(it.first, it.second, it.third, it.fourth) },
            convertFromVector = { SoftLiquidGlyphWeights(it.v1, it.v2, it.v3, it.v4) },
        )
    }
}

internal fun softLiquidGlyphTargetWeights(index: Int): SoftLiquidGlyphWeights {
    require(index in 0..3)
    return SoftLiquidGlyphWeights(if (index == 0) 1f else 0f, if (index == 1) 1f else 0f,
        if (index == 2) 1f else 0f, if (index == 3) 1f else 0f)
}

/** Only overflowing text moves; row actions and badges stay outside the clipped text viewport. */
@Composable
internal fun Modifier.songMetadataMarquee(
    enabled: Boolean = true,
    iterations: Int = Int.MAX_VALUE,
    preserveLayoutDuringDecorativePause: Boolean = false,
): Modifier {
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val lifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val decorativeAllowed = com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed.current
    val motion = LocalSongMotion.current
    val glassReveal = LocalGlassReveal.current
    val glassPanel = LocalGlassPanelMotion.current
    val revealReady by remember(glassReveal, glassPanel) {
        derivedStateOf { (glassReveal?.invoke() ?: glassPanel?.visualProgress ?: 1f) >= .995f }
    }
    val active = enabled && windowFocused && lifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
        motion.spatialMotionEnabled && decorativeAllowed && revealReady && iterations > 0
    val activityTracker = LocalRootBodyActivityTracker.current
    if (preserveLayoutDuringDecorativePause && enabled && motion.spatialMotionEnabled && revealReady) {
        return then(
            SongPacedMarqueeElement(
                running = active,
                iterations = if (active) iterations else 0,
                initialDelayMillis = 1400L,
                repeatDelayMillis = 1400L,
                spacingDp = 28f,
                velocityDpPerSec = 26f / motion.manualDurationScale.coerceAtLeast(0.01f),
                activityTracker = activityTracker,
            ),
        )
    }
    return if (active) {
        then(
            SongPacedMarqueeElement(
                running = true,
                iterations = iterations,
                initialDelayMillis = 1400L,
                repeatDelayMillis = 1400L,
                spacingDp = 28f,
                velocityDpPerSec = 26f / motion.manualDurationScale.coerceAtLeast(0.01f),
                activityTracker = activityTracker,
            ),
        )
    } else {
        this
    }
}

internal enum class SongMarqueeTickOutcome {
    CONTINUE,
    REPEAT_DELAY,
    STOP,
}

internal const val MARQUEE_OFFSCREEN_MAX_WIDTH_PX = 4096
internal const val MARQUEE_OFFSCREEN_MAX_HEIGHT_PX = 512

/** Bounded GPU offscreen texture eligibility for jitter-free sub-pixel bilinear marquee translation. */
internal fun marqueeUsesOffscreenSubpixelLayer(contentWidthPx: Int, heightPx: Int): Boolean =
    contentWidthPx in 1..MARQUEE_OFFSCREEN_MAX_WIDTH_PX && heightPx in 1..MARQUEE_OFFSCREEN_MAX_HEIGHT_PX

/**
 * State-backed progression engine for [SongPacedMarqueeNode].
 *
 * [offsetPxState] MUST be a Compose [MutableFloatState] read only inside [ContentDrawScope.draw]
 * (never in composition or layout placement): in a combined LayoutModifierNode + DrawModifierNode
 * whose child is placed via `placeWithLayer`, `draw()` runs inside the inner `wrapped` layer,
 * whereas `DrawModifierNode.invalidateDraw()` invalidates the outer layout coordinator instead of
 * dirtying that inner layer. Observing [offsetPxState] inside `draw()` lets Compose's
 * SnapshotStateObserver invalidate solely the overflowing text layer on every VSync frame.
 */
internal class SongMarqueeMotionState {
    val offsetPxState = mutableFloatStateOf(0f)
    private var offsetPxAccum: Double = 0.0
    var contentWidth: Int = 0
    var containerWidth: Int = 0
    var densityPx: Float = 1f
    var completedIterations: Int = 0
    var lastTickNanos: Long = 0L
    var waitingDelay: Boolean = false

    val overflows: Boolean
        get() = contentWidth > containerWidth

    fun reset() {
        waitingDelay = false
        lastTickNanos = 0L
        offsetPxAccum = 0.0
        offsetPxState.floatValue = 0f
        completedIterations = 0
    }

    fun advance(
        nowNanos: Long,
        running: Boolean,
        isAttached: Boolean,
        iterations: Int,
        spacingDp: Float,
        velocityDpPerSec: Float,
    ): SongMarqueeTickOutcome {
        val pacePx = contentWidth.toDouble() + spacingDp.toDouble() * densityPx.toDouble()
        if (!running || !isAttached || !overflows || pacePx <= 1.0 || waitingDelay ||
            (iterations != Int.MAX_VALUE && completedIterations >= iterations)
        ) {
            return SongMarqueeTickOutcome.STOP
        }
        if (lastTickNanos != 0L) {
            val dtSec = ((nowNanos - lastTickNanos) / 1_000_000_000.0).coerceIn(0.0, 0.1)
            val nextOffset = offsetPxAccum + velocityDpPerSec.toDouble() * densityPx.toDouble() * dtSec
            if (nextOffset >= pacePx) {
                offsetPxAccum = 0.0
                offsetPxState.floatValue = 0f
                completedIterations++
                lastTickNanos = 0L
                return if (iterations == Int.MAX_VALUE || completedIterations < iterations) {
                    SongMarqueeTickOutcome.REPEAT_DELAY
                } else {
                    SongMarqueeTickOutcome.STOP
                }
            }
            offsetPxAccum = nextOffset
            offsetPxState.floatValue = nextOffset.toFloat()
        }
        lastTickNanos = nowNanos
        return SongMarqueeTickOutcome.CONTINUE
    }
}

/**
 * Drop-in replacement for Compose Foundation's basicMarquee.
 * Preserves exact speed (26dp/s), spacing (28dp), delays (1400ms), RTL direction, and layout
 * measurement with zero wakeups when non-overflowing or paused between sweeps.
 * Drives directly on native display VSync (60/90/120Hz in FOLLOW_DISPLAY/LOCKED_HIGH,
 * locked 60Hz under POWER_SAVING_60) with a bounded offscreen GPU layer for sub-pixel smoothness.
 */
private data class SongPacedMarqueeElement(
    val running: Boolean,
    val iterations: Int,
    val initialDelayMillis: Long,
    val repeatDelayMillis: Long,
    val spacingDp: Float,
    val velocityDpPerSec: Float,
    val activityTracker: RootBodyActivityTracker?,
) : ModifierNodeElement<SongPacedMarqueeNode>() {
    override fun create() = SongPacedMarqueeNode(
        running = running,
        iterations = iterations,
        initialDelayMillis = initialDelayMillis,
        repeatDelayMillis = repeatDelayMillis,
        spacingDp = spacingDp,
        velocityDpPerSec = velocityDpPerSec,
        activityTracker = activityTracker,
    )

    override fun update(node: SongPacedMarqueeNode) {
        node.update(running, iterations, initialDelayMillis, repeatDelayMillis, spacingDp, velocityDpPerSec, activityTracker)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SongPacedMarqueeElement) return false
        return running == other.running &&
            iterations == other.iterations &&
            initialDelayMillis == other.initialDelayMillis &&
            repeatDelayMillis == other.repeatDelayMillis &&
            spacingDp == other.spacingDp &&
            velocityDpPerSec == other.velocityDpPerSec &&
            activityTracker === other.activityTracker
    }

    override fun hashCode(): Int {
        var result = running.hashCode()
        result = 31 * result + iterations
        result = 31 * result + initialDelayMillis.hashCode()
        result = 31 * result + repeatDelayMillis.hashCode()
        result = 31 * result + spacingDp.hashCode()
        result = 31 * result + velocityDpPerSec.hashCode()
        result = 31 * result + (activityTracker?.hashCode() ?: 0)
        return result
    }

    override fun InspectorInfo.inspectableProperties() { name = "songPacedMarquee" }
}

private class SongPacedMarqueeNode(
    private var running: Boolean,
    private var iterations: Int,
    private var initialDelayMillis: Long,
    private var repeatDelayMillis: Long,
    private var spacingDp: Float,
    private var velocityDpPerSec: Float,
    private var activityTracker: RootBodyActivityTracker?,
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {
    private val motionState = SongMarqueeMotionState()
    private var reportedActive = false
    private var delayJob: Job? = null
    private var frameJob: Job? = null
    private var marqueeLayer: GraphicsLayer? = null

    private fun setActiveMotion(active: Boolean) {
        if (reportedActive == active) return
        reportedActive = active
        if (active) activityTracker?.beginMarquee() else activityTracker?.endMarquee()
    }

    private fun ensureMarqueeLayer(): GraphicsLayer? {
        if (!isAttached) return null
        val existing = marqueeLayer
        if (existing != null && !existing.isReleased) return existing
        val created = requireGraphicsContext().createGraphicsLayer()
        marqueeLayer = created
        return created
    }

    private fun releaseMarqueeLayer() {
        val existing = marqueeLayer ?: return
        marqueeLayer = null
        if (isAttached && !existing.isReleased) {
            requireGraphicsContext().releaseGraphicsLayer(existing)
        }
    }

    private fun advanceMarquee(nowNanos: Long): Boolean {
        return when (
            motionState.advance(
                nowNanos = nowNanos,
                running = running,
                isAttached = isAttached,
                iterations = iterations,
                spacingDp = spacingDp,
                velocityDpPerSec = velocityDpPerSec,
            )
        ) {
            SongMarqueeTickOutcome.CONTINUE -> true
            SongMarqueeTickOutcome.REPEAT_DELAY -> {
                scheduleDelay(repeatDelayMillis)
                false
            }
            SongMarqueeTickOutcome.STOP -> false
        }
    }

    override fun onAttach() {
        reconcileAnimation(reset = true)
    }

    override fun onDetach() {
        stopAnimation()
        releaseMarqueeLayer()
    }

    fun update(
        running: Boolean,
        iterations: Int,
        initialDelayMillis: Long,
        repeatDelayMillis: Long,
        spacingDp: Float,
        velocityDpPerSec: Float,
        activityTracker: RootBodyActivityTracker?,
    ) {
        if (this.activityTracker !== activityTracker) {
            if (reportedActive) {
                this.activityTracker?.endMarquee()
                activityTracker?.beginMarquee()
            }
            this.activityTracker = activityTracker
        }
        val restart = this.running != running || this.iterations != iterations
        this.running = running
        this.iterations = iterations
        this.initialDelayMillis = initialDelayMillis
        this.repeatDelayMillis = repeatDelayMillis
        this.spacingDp = spacingDp
        this.velocityDpPerSec = velocityDpPerSec
        if (restart) {
            reconcileAnimation(reset = true)
        }
    }

    private fun stopAnimation() {
        delayJob?.cancel()
        delayJob = null
        frameJob?.cancel()
        frameJob = null
        setActiveMotion(false)
        motionState.reset()
    }

    private fun startScrolling() {
        if (frameJob?.isActive == true) return
        motionState.lastTickNanos = 0L
        setActiveMotion(true)
        frameJob = coroutineScope.launch {
            try {
                while (isAttached && running && !motionState.waitingDelay && motionState.overflows &&
                    (iterations == Int.MAX_VALUE || motionState.completedIterations < iterations)
                ) {
                    val keepGoing = androidx.compose.runtime.withFrameNanos { now -> advanceMarquee(now) }
                    if (!keepGoing) break
                }
            } finally {
                setActiveMotion(false)
            }
        }
    }

    private fun scheduleDelay(delayMs: Long) {
        delayJob?.cancel()
        frameJob?.cancel()
        frameJob = null
        if (!isAttached || !running || !motionState.overflows || iterations <= 0) {
            motionState.waitingDelay = false
            return
        }
        motionState.waitingDelay = true
        delayJob = coroutineScope.launch {
            if (delayMs > 0L) delay(delayMs)
            motionState.waitingDelay = false
            if (isAttached && running && motionState.overflows &&
                (iterations == Int.MAX_VALUE || motionState.completedIterations < iterations)
            ) {
                startScrolling()
            }
        }
    }

    private fun reconcileAnimation(reset: Boolean) {
        if (!isAttached || !running || iterations <= 0 || !motionState.overflows) {
            stopAnimation()
            return
        }
        if (reset) {
            stopAnimation()
            scheduleDelay(initialDelayMillis)
        } else if (!motionState.waitingDelay && frameJob?.isActive != true &&
            (iterations == Int.MAX_VALUE || motionState.completedIterations < iterations)
        ) {
            scheduleDelay(initialDelayMillis)
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        motionState.densityPx = density
        val childConstraints = constraints.copy(maxWidth = Constraints.Infinity)
        val placeable = measurable.measure(childConstraints)
        val nextContainer = constraints.constrainWidth(placeable.width)
        val nextContent = placeable.width
        val nextOverflows = nextContent > nextContainer
        if (!nextOverflows) releaseMarqueeLayer()
        if (nextContent != motionState.contentWidth || nextContainer != motionState.containerWidth) {
            val contentChanged = nextContent != motionState.contentWidth
            val overflowChanged = motionState.overflows != nextOverflows
            motionState.contentWidth = nextContent
            motionState.containerWidth = nextContainer
            if (isAttached) reconcileAnimation(reset = overflowChanged || contentChanged)
        }
        return layout(nextContainer, placeable.height) {
            // Do not read offsetPxState here: only draw() subscribes to offset updates so
            // ticking invalidates solely this marquee's inner RenderNode layer.
            if (nextOverflows) {
                placeable.placeWithLayer(0, 0)
            } else {
                placeable.place(0, 0)
            }
        }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int = 0

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int =
        measurable.maxIntrinsicWidth(height)

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int =
        measurable.minIntrinsicHeight(Constraints.Infinity)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int =
        measurable.maxIntrinsicHeight(Constraints.Infinity)

    override fun ContentDrawScope.draw() {
        val contentWidth = motionState.contentWidth
        val containerWidth = motionState.containerWidth
        if (contentWidth <= containerWidth) {
            drawContent()
            return
        }
        // Inside a combined LayoutModifierNode + DrawModifierNode, ContentDrawScope.size matches
        // the unconstrained child (contentWidth), not the laid-out viewport (containerWidth), and
        // draw() executes on the inner wrapped layer placed via placeWithLayer.
        val clipWidth = containerWidth.toFloat().coerceAtLeast(0f)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val spacingPx = spacingDp * density
        val pacePx = contentWidth + spacingPx
        val offset = motionState.offsetPxState.floatValue.coerceIn(0f, pacePx)
        val dir = if (rtl) 1f else -1f
        val firstTranslation = if (rtl) (containerWidth - contentWidth) + offset else -offset
        if (offset <= 0.01f) {
            marqueeLayer?.let { if (!it.isReleased) it.compositingStrategy = CompositingStrategy.Auto }
            clipRect(0f, 0f, clipWidth, size.height) {
                translate(left = firstTranslation) {
                    this@draw.drawContent()
                }
            }
            return
        }
        val layerHeight = ceil(size.height).toInt().coerceAtLeast(1)
        val layer = ensureMarqueeLayer()
        if (layer != null && contentWidth > 0) {
            // Rasterize text crisp at integer (0, 0) into a bounded GPU texture so fractional
            // horizontal translation uses hardware bilinear filtering instead of Skia glyph snapping.
            layer.compositingStrategy = if (marqueeUsesOffscreenSubpixelLayer(contentWidth, layerHeight)) {
                CompositingStrategy.Offscreen
            } else {
                CompositingStrategy.Auto
            }
            layer.record(size = IntSize(contentWidth, layerHeight)) {
                this@draw.drawContent()
            }
        }
        clipRect(0f, 0f, clipWidth, size.height) {
            translate(left = firstTranslation) {
                if (layer != null) drawLayer(layer) else this@draw.drawContent()
            }
            val secondTranslation = firstTranslation - dir * pacePx
            if (secondTranslation < clipWidth && secondTranslation + contentWidth > 0f) {
                translate(left = secondTranslation) {
                    if (layer != null) drawLayer(layer) else this@draw.drawContent()
                }
            }
        }
    }
}

private val NETEASE_VIP_FEES = setOf("1", "4")

internal fun Song.requiresVipBadge(): Boolean = when (source) {
    MusicSource.NETEASE -> platformData["fee"] in NETEASE_VIP_FEES
    MusicSource.QQ -> qqHasPlaybackPayFlag()
    MusicSource.KUGOU -> platformData["requires_vip"] == "1" ||
        (platformData["media_privilege"]?.toLongOrNull() ?: 0L) >= 9L ||
        (platformData["privilege"]?.toLongOrNull() ?: 0L) >= 9L
    else -> false
}

/** A single VIP treatment shared by playlist rows and both player surfaces. */
@Composable
fun SongVipBadge(
    song: Song?,
    modifier: Modifier = Modifier,
    containerColor: Color = Color(0xFF99505F),
    contentColor: Color = Color(0xFFFFF7F2),
) {
    if (song?.requiresVipBadge() != true) return

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(4.dp),
        color = containerColor,
    ) {
        Text(
            text = "VIP",
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
            color = contentColor,
            fontSize = 9.sp,
            lineHeight = 10.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

internal const val LiftedRowScaleDelta = 0.008f
internal val LiftedRowCornerRadius = 14.dp

/** One outline for the glass surface and its moving mask, including pickup/release scaling. */
internal fun liftedRowBounds(
    width: Float,
    height: Float,
    top: Float = 0f,
    horizontalOutset: Float = 0f,
    scale: Float = 1f,
    cornerRadius: Float,
): RoundRect {
    val extraX = width * (scale - 1f) / 2f + horizontalOutset * scale
    val extraY = height * (scale - 1f) / 2f
    return RoundRect(
        left = -extraX,
        top = top - extraY,
        right = width + extraX,
        bottom = top + height + extraY,
        cornerRadius = CornerRadius(cornerRadius * scale),
    )
}

internal fun reorderViewportHorizontalOverflow(width: Float, outset: Float, edgePadding: Float): Float =
    if (outset > 0f) (width / 2f + outset) * (1f + LiftedRowScaleDelta) - width / 2f + edgePadding
    else 0f

/** Keep vertical containment, but let a lifted surface breathe inside the host's side gutters. */
internal fun Modifier.clipReorderViewport(
    horizontalOutset: Dp,
    bottomInset: Dp = 0.dp,
): Modifier = drawWithContent {
    val overflow = reorderViewportHorizontalOverflow(size.width, horizontalOutset.toPx(), 1.dp.toPx())
    clipRect(
        left = -overflow,
        right = size.width + overflow,
        bottom = (size.height - bottomInset.toPx()).coerceAtLeast(0f),
    ) { this@drawWithContent.drawContent() }
}

/** One Back destination, including its non-predictive commit path. */
internal data class GlassDialogBackTarget(
    val onStarted: () -> Unit,
    val onProgressed: (Float) -> Unit,
    val onCancelled: () -> Unit,
    val onCommitted: () -> Unit,
    val onCommitWithoutPreview: () -> Unit = onCommitted,
)

/** Resolve each new Back once; a later layer cannot inherit an unfinished gesture. */
internal class GlassDialogBackLease {
    private class Active(val target: GlassDialogBackTarget?)
    private var active: Active? = null
    private var revision = 0L

    fun start(resolve: () -> GlassDialogBackTarget?) {
        val request = ++revision
        val previous = active
        active = null
        previous?.target?.onCancelled?.invoke()
        if (revision != request) return
        val target = resolve()
        if (revision != request) return
        // An empty target still freezes a rejected predictive gesture.
        active = Active(target)
        target?.onStarted?.invoke()
    }

    fun progress(fraction: Float) {
        active?.target?.onProgressed?.invoke(fraction)
    }

    fun cancel() {
        val target = active?.target
        revision++
        active = null
        target?.onCancelled?.invoke()
    }

    fun commit(resolve: () -> GlassDialogBackTarget?) {
        val captured = active
        val request = ++revision
        active = null
        if (captured != null) captured.target?.onCommitted?.invoke()
        else {
            val target = resolve()
            if (revision == request) target?.onCommitWithoutPreview?.invoke()
        }
    }

    fun dispose() = cancel()
}

/** Source-specific geometry and optics share the same seekable surface owner. */
internal enum class ButtonGlassExpansionProfile(
    val peakPressureDp: Float,
    val foregroundLens: Boolean,
    val shellScatter: Boolean,
    val colouredRim: Boolean,
    private val waitForDestination: Boolean,
) {
    DEFAULT(0f, true, false, false, false),
    // Measured popovers share the reference menu renderer and wait for their real endpoint.
    POPOVER(0f, true, false, false, true),
    // Settings retains the low-cost native text path and its measured safe placement.
    SETTINGS(0f, false, false, false, true),
    // The whole Mini uses the button card's menu geometry and shared optical field.
    // Its real source corner and zero-shadow endpoint are retained separately.
    PLAYBACK_BAR(0f, true, false, false, true);

    val panelGeometry: Boolean get() = this == SETTINGS

    /** The anchored surface replaces the source at full opacity, including its endpoint. */
    fun shellAlpha(value: Float, hasAnchor: Boolean): Float =
        if (hasAnchor) 1f else bounded(value)

    /** Content arrives during the reference's opening shoulder for either profile. */
    fun contentAlpha(value: Float): Float = if (panelGeometry)
        referenceCardSmoothPhase(value, .40f, .88f) else referenceCardContentAlpha(value)

    /** The Mini has no outside shadow; the replacement must begin at the same endpoint. */
    fun shadowElevationDp(value: Float, expandedElevationDp: Float): Float =
        if (this == PLAYBACK_BAR) referenceCardSmoothPhase(value) *
            (expandedElevationDp.takeIf { it.isFinite() } ?: 0f).coerceAtLeast(0f)
        else referenceCardShadowElevationDp(value, expandedElevationDp)

    /** A broad Mini is already rounded, but is not necessarily a full-height capsule. */
    fun panelCornerRadius(sourceRadius: Float?, sourceMinimum: Float, liveMinimum: Float,
        expandedRadius: Float, value: Float): Float {
        val halfSource = sourceMinimum / 2f
        val start = if (this == PLAYBACK_BAR) sourceRadius?.takeIf { it.isFinite() } ?: halfSource else halfSource
        val p = bounded(value)
        return (start * (1f - p) + expandedRadius * p).coerceIn(0f, liveMinimum.coerceAtLeast(0f) / 2f)
    }

    fun canStart(destinationReady: Boolean): Boolean = !waitForDestination || destinationReady

    private fun bounded(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
}

/** 播放页与 MiniPlayer 共用的柔和液态歌曲队列图标。 */
@Composable
fun QueueListIcon(
    tint: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    SoftLiquidIcon(
        glyph = SoftLiquidGlyph.QUEUE,
        tint = tint,
        contentDescription = contentDescription,
        modifier = modifier,
    )
}

/** 播放页共用的柔和液态评论气泡图标。 */
@Composable
fun CommentListIcon(
    tint: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    SoftLiquidIcon(
        glyph = SoftLiquidGlyph.COMMENT,
        tint = tint,
        contentDescription = contentDescription,
        modifier = modifier,
    )
}

internal fun softLiquidGlyphForPlayMode(mode: PlayMode): SoftLiquidGlyph = when (mode) {
    PlayMode.LIST_LOOP -> SoftLiquidGlyph.LOOP_ALL
    PlayMode.SHUFFLE -> SoftLiquidGlyph.SHUFFLE
    PlayMode.REPEAT_ONE -> SoftLiquidGlyph.REPEAT_ONE
}

/** 当前控制器的三态：列表循环、随机播放、单曲循环。 */
@Composable
fun PlaybackModeIcon(
    mode: PlayMode,
    tint: Color,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    SoftLiquidIcon(
        glyph = softLiquidGlyphForPlayMode(mode),
        tint = tint,
        contentDescription = contentDescription,
        modifier = modifier,
    )
}

/** 二维码完全在本机生成，登录 key 不会发送给第三方图片服务。 */
@Composable
fun NeteaseQrCode(
    content: String,
    modifier: Modifier = Modifier,
    contentDescription: String = "网易云登录二维码",
) {
    val bitmap = key(content) {
        val image by produceState<ImageBitmap?>(null) {
            value = withContext(Dispatchers.Default) { createQrBitmap(content).asImageBitmap() }
        }
        image
    }
    val frame = modifier.size(224.dp).background(Color.White).padding(10.dp)
    if (bitmap == null) {
        Box(frame, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 2.6.dp)
        }
    } else {
        Image(bitmap, contentDescription, frame)
    }
}

private fun createQrBitmap(content: String): Bitmap {
    val size = 768
    val matrix = QRCodeWriter().encode(
        content,
        BarcodeFormat.QR_CODE,
        size,
        size,
        mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 1,
        ),
    )
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        for (x in 0 until size) {
            pixels[y * size + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

private object RetiringSceneEmptyOutline : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect.Zero)
}

private data class RetiringSceneInputOutline(val bounds: Rect) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val visible = bounds.intersect(Rect(0f, 0f, size.width, size.height))
        return Outline.Rectangle(if (visible.isEmpty) Rect.Zero else visible)
    }
}

/**
 * Keep a retiring scene attached and painting, while its real pointer subtree
 * leaves hit testing immediately. Place this before every scene input/motion
 * modifier: the outer replay intentionally owns no pointer handler of its own.
 *
 * This is a live display-list recording, not a screenshot or a detached/reused
 * composition. Traversing the producer first keeps its child layers, real
 * material and textures current before replaying outside the empty hit clip.
 */
@Composable
internal fun Modifier.paintOnlyRetiringScene(paintOnly: Boolean): Modifier =
    paintOnlyRetiringScene { paintOnly }

/** A logical close is observable here before the next owner recomposition. */
@Composable
internal fun Modifier.paintOnlyRetiringScene(paintOnly: () -> Boolean): Modifier {
    return paintOnlyRetiringScene(paintOnly, retainedInputBounds = null)
}

/** Keep only an explicitly retained live gesture region hittable during retirement. */
@Composable
internal fun Modifier.paintOnlyRetiringScene(
    paintOnly: () -> Boolean,
    retainedInputBounds: (() -> Rect?)?,
): Modifier {
    val retiring by rememberUpdatedState(paintOnly)
    val retainedBounds by rememberUpdatedState(retainedInputBounds)
    val recording = rememberGraphicsLayer()
    return drawWithContent {
        // Always visit the attached producer, including when its native outline
        // clips its normal output. Do not replace this with a cached-only branch.
        drawContent()
        if (retiring()) drawLayer(recording)
    }.graphicsLayer {
        clip = retiring()
        shape = if (retiring()) retainedBounds?.invoke()?.let(::RetiringSceneInputOutline)
            ?: RetiringSceneEmptyOutline else RectangleShape
    }.drawWithContent {
        recording.record { this@drawWithContent.drawContent() }
        // During retirement the outer owner paints exactly once. The inner
        // empty node contains no visible replay, regardless of native clipping.
        if (!retiring()) drawLayer(recording)
    }.then(if (retiring()) Modifier.clearAndSetSemantics { } else Modifier)
}

/** Input authority for a retained presentation; route and business guards belong to its owner. */
internal class GlassPanelInputHandoff {
    private class Binding(val owner: Any, val reopen: () -> Boolean, val finishRetiring: (() -> Unit)?,
        val transferTo: ((String) -> Boolean)?)
    private var binding: Binding? = null

    var returningToBrowse by mutableStateOf(false)
        private set

    fun owns(owner: Any): Boolean = binding?.owner === owner

    fun bind(owner: Any, reopen: () -> Boolean) {
        bind(owner, reopen, finishRetiring = null)
    }

    fun bind(owner: Any, reopen: () -> Boolean, finishRetiring: (() -> Unit)? = null,
        transferTo: ((String) -> Boolean)? = null) {
        if (!owns(owner)) returningToBrowse = false
        binding = Binding(owner, reopen, finishRetiring, transferTo)
    }

    fun unbind(owner: Any) {
        if (!owns(owner)) return
        binding = null
        returningToBrowse = false
    }

    fun returnToBrowse(owner: Any): Boolean {
        if (!owns(owner)) return false
        returningToBrowse = true
        return true
    }

    fun reopen(): Boolean {
        val current = binding ?: return false
        // Cancel the owner's real exit before Root takes input back. A synchronous
        // callback may replace even the same owner with a newer binding authority.
        val accepted = current.reopen()
        if (accepted && binding === current) returningToBrowse = false
        return accepted
    }

    /** A retained owner resumes after its child returns, independent of stale modal guards. */
    fun reclaimAfterTransfer(owner: Any, resume: () -> Boolean): Boolean {
        val current = binding?.takeIf { it.owner === owner } ?: return false
        val accepted = resume()
        if (accepted && binding === current) returningToBrowse = false
        return accepted
    }

    /** Route a sibling selection through the real retiring owner. This does not
     * finish the exit or restore the old modal's authority; the receiving surface
     * acknowledges coverage, or lets the held exit continue on cancellation.
     */
    fun transferTo(key: String): Boolean {
        val current = binding ?: return false
        if (!returningToBrowse) return false
        val transfer = current.transferTo ?: return false
        // A synchronous callback may install a different binding. Do not rewrite
        // that replacement's returning state after this request has been accepted.
        return transfer(key)
    }

    fun finishRetiring(): Boolean {
        val current = binding ?: return false
        if (!returningToBrowse) return false
        val finish = current.finishRetiring ?: return false
        // Revoke before callback/disposal so repeated or reentrant retirement is once.
        // Keep returning=true: retiring the paint must not restore old modal input.
        binding = null
        finish()
        return true
    }

    fun prepareOpen() {
        binding = null
        returningToBrowse = false
    }
}

private object AccountTransferClip : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect.Zero)
}

/** Root's account surface is already outside its backdrop capture, like Settings. */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun AccountCardHost(
    onDismiss: () -> Unit,
    returningInput: Boolean,
    concealTransferredSource: () -> Boolean,
    content: @Composable (inline: Boolean) -> Unit,
) {
    val candidate = if (android.os.Build.VERSION.SDK_INT >= 33) rememberGlassDialogSiblingOverlayHost() else null
    // Choose a carrier once per opening; losing a host must not spawn another window.
    val host = remember { candidate?.takeIf { it.canAttach() } }
    if (host != null) {
        val focus = remember { FocusRequester() }
        val focusManager = LocalFocusManager.current
        LaunchedEffect(host, returningInput) { if (!returningInput) focus.requestFocus() }
        DisposableEffect(host, returningInput) {
            onDispose {
                if (!returningInput && host.decorView.hasWindowFocus()) {
                    focusManager.clearFocus(force = true)
                    host.ownerView.requestFocus()
                }
            }
        }
        CompositionLocalProvider(LocalModalSheetBackWindow provides host.window) {
            Box(Modifier.fillMaxSize().zIndex(101f).testTag("home_accounts_same_window_overlay")
                .graphicsLayer {
                    // Recordings inside remain live for the new card. This outer
                    // empty clip removes the retired source's pixels and hit tree.
                    clip = concealTransferredSource()
                    shape = AccountTransferClip
                }
                .then(if (returningInput) Modifier else Modifier
                    .focusProperties { exit = { FocusRequester.Cancel } }
                    .focusGroup().focusRequester(focus).focusable())) {
                content(true)
            }
        }
    } else {
        // Keep the existing full-display native fallback measurement policy.
        Dialog(onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = true, decorFitsSystemWindows = false,
                dismissOnBackPress = false, dismissOnClickOutside = false)) {
            FollowDisplayRefreshRate()
            CompositionLocalProvider(LocalModalSheetBackWindow provides null) { content(false) }
        }
    }
}

private const val SongRowDotLead = .12f

internal fun songRowMenuBodyProgress(progress: Float): Float =
    ((progress - SongRowDotLead) / (1f - SongRowDotLead)).coerceIn(0f, 1f)

internal fun playerMoreReturnDurationMillis(reveal: Float): Int =
    (ButtonCardCloseMillis * reveal.coerceIn(0f, 1f)).roundToInt().coerceAtLeast(64)

internal fun playerMoreReturnBodyProgress(reveal: Float): Float {
    val timeSeconds = (1f - songRowMenuBodyProgress(reveal)) * ButtonCardCloseMillis / 1000f
    return 1f - accountCardReturnTravel(timeSeconds).coerceIn(0f, 1f)
}

internal fun songRowGlyphProgress(clock: Float, bodyProgress: Float): Float {
    val p = clock.coerceIn(0f, 1f)
    val lead = p.coerceAtMost(SongRowDotLead)
    // Return ink as the actual glass shrinks, rather than leaving it blank
    // until the clock is near its endpoint. Both paths can reverse at any p.
    return minOf(p, lead + .16f * (p - lead) + bodyProgress.coerceIn(0f, 1f))
}

internal data class SongRowDots(val separation: Float, val radiusScale: Float, val alpha: Float)

internal fun songRowDots(progress: Float, returningBodyProgress: Float? = null): SongRowDots {
    // Spread while the last of the glass is still contracting.
    val merge = if (returningBodyProgress == null) referenceCardSmoothPhase(progress, 0f, .19f)
        else referenceCardSmoothPhase(returningBodyProgress, .012f, .10f)
    return SongRowDots(1f - merge, 1f + .42f * merge,
        1f - referenceCardSmoothPhase(progress, .14f, .31f))
}

/** Signed-spring elastic scale for any embedded icon catching a collapsing card/sheet. */
internal fun embeddedIconCatchScale(bodyProgress: Float): Float {
    val body = if (bodyProgress.isFinite()) bodyProgress else 0f
    val clamped = body.coerceIn(0f, 1f)
    val gathering = referenceCardSmoothPhase(clamped, 0f, .14f) * (1f - referenceCardSmoothPhase(clamped, .06f, .24f))
    val compression = ((-body) / .019f).coerceIn(0f, 1f)
    return (1f + .12f * gathering - .14f * compression).coerceIn(.84f, 1.14f)
}

/** The real button draws the three dots until they are absorbed by its menu, with Q-bounce catch on child returns. */
@Composable
internal fun SongRowMoreGlyph(
    visual: SurfaceVisual,
    contentDescription: String,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    horizontal: Boolean = false,
) {
    val glyph = if (horizontal) Icons.Rounded.MoreHoriz else Icons.Filled.MoreVert
    val bounceVersion = visual.embeddedReturnBounceVersion
    val pageCatchScale = if (bounceVersion > 0) {
        remember { androidx.compose.animation.core.Animatable(1f) }.also { anim ->
            LaunchedEffect(bounceVersion) {
                anim.snapTo(1.06f)
                anim.animateTo(0.86f, androidx.compose.animation.core.tween(68))
                anim.animateTo(
                    1f,
                    androidx.compose.animation.core.spring(
                        dampingRatio = 0.46f,
                        stiffness = 620f,
                    ),
                )
            }
        }
    } else null
    Icon(glyph, contentDescription, modifier.graphicsLayer {
        val body = visual.embeddedReturnProgress?.invoke()
        val catchScale = pageCatchScale?.value ?: 1f
        if (body != null && visual.songRowGlyphTravel == null) {
            val clamped = if (body.isFinite()) body.coerceIn(0f, 1f) else 0f
            val scale = embeddedIconCatchScale(body) * catchScale
            scaleX = scale
            scaleY = scale
            alpha = 1f - referenceCardSmoothPhase(clamped, .025f, .14f)
        } else if (catchScale != 1f) {
            scaleX = catchScale
            scaleY = catchScale
        }
    }.drawWithCache {
        val dots = Path()
        onDrawWithContent {
            val travel = visual.songRowGlyphTravel?.invoke()
            if (travel == null || travel.progress <= 0f) {
                drawContent()
            } else {
                val pose = songRowDots(travel.progress, travel.returningBodyProgress)
                if (pose.alpha > 0f) {
                    val extent = size.minDimension
                    val handoff = travel.direction * (extent * .22f * (1f - pose.separation))
                    val radius = extent / 12f * pose.radiusScale
                    dots.reset()
                    for (dot in -1..1) {
                        val gap = dot * extent * .25f * pose.separation
                        val position = center + handoff + if (horizontal) Offset(gap, 0f) else Offset(0f, gap)
                        val half = Offset(radius, radius)
                        dots.addOval(Rect(position - half, position + half))
                    }
                    drawPath(dots, tint.copy(alpha = tint.alpha * pose.alpha))
                }
            }
        }
    }, tint = tint)
}

/** Shared liquid-glass confirmation surface for destructive and ordinary decisions. */
@Composable
internal fun LiquidGlassConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "取消",
    confirmEnabled: Boolean = true,
    destructive: Boolean = false,
    glassColor: Color = LocalLiquidGlassColor.current,
    compact: Boolean = true,
    confirmButtonModifier: Modifier = Modifier,
    dismissButtonModifier: Modifier = Modifier,
    onPanelReady: ((GlassPanelMotion) -> (() -> Unit))? = null,
) {
    val actionColor = if (destructive) DestructiveActionColor else SoftLiquidActiveTint
    LiquidGlassDialogFrame(
        title = title,
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = !compact,
        headerTitleMaxLines = 3,
        motionKind = if (compact) SourceSurfaceKind.MENU else SourceSurfaceKind.PANEL,
        onPanelReady = onPanelReady,
    ) {
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UpdateActionButton(
                label = dismissLabel, onClick = glassDismissAction(onDismiss), modifier = dismissButtonModifier.weight(1f).fillMaxHeight(),
                containerColor = Color.Transparent,
                borderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .20f),
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            UpdateActionButton(
                label = confirmLabel, onClick = glassCommittedAction(onConfirm), enabled = confirmEnabled, modifier = confirmButtonModifier.weight(1f).fillMaxHeight(),
                containerColor = actionColor.copy(alpha = .20f), borderColor = actionColor.copy(alpha = .52f),
                contentColor = if (destructive && !LocalGlassDarkInk.current) Color(0xFFFFBDB7)
                    else if (destructive) DestructiveActionColor else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

private val DestructiveActionColor = Color(0xFFC94135)

internal val LocalGlassMenuExit = staticCompositionLocalOf<((() -> Unit) -> Unit)?> { null }
internal val LocalGlassMenuImmediate = staticCompositionLocalOf<((() -> Unit) -> Unit)?> { null }
internal val LocalGlassMenuChild = staticCompositionLocalOf<((String?, () -> Unit) -> Unit)?> { null }
internal val LocalGlassMenuPage = staticCompositionLocalOf<((() -> Unit) -> Unit)?> { null }
/** Retain this actual menu window until the catalog surface has expanded over it. */
internal val LocalGlassMenuCatalog = staticCompositionLocalOf<((() -> Unit) -> Unit)?> { null }
/** The owner keeps this exact menu mounted while a child travels out and back. */
internal val LocalGlassMenuRetainsChildren = staticCompositionLocalOf { false }
/** The still-visible control that opened this menu, captured before a row changes the touch source. */
internal val LocalGlassMenuReturnTarget = staticCompositionLocalOf<(() -> SurfaceAnchor?)?> { null }

/** Navigation keeps its owner handoff; explicitly lightweight work can respond during exit. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GlassDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: MenuItemColors = MenuDefaults.itemColors(),
    contentPadding: PaddingValues = MenuDefaults.DropdownMenuItemContentPadding,
    interactionSource: MutableInteractionSource? = null,
    opensChildSurface: Boolean = false,
    opensPage: Boolean = false,
    opensCatalogSurface: Boolean = false,
    executeImmediately: Boolean = false,
    childSurfaceKey: String? = null,
) {
    val exit: ((() -> Unit) -> Unit)? = when {
        opensCatalogSurface -> LocalGlassMenuCatalog.current
        opensPage -> LocalGlassMenuPage.current
        opensChildSurface -> LocalGlassMenuChild.current?.let { child ->
            { action -> child(childSurfaceKey, action) }
        }
        executeImmediately -> LocalGlassMenuImmediate.current ?: LocalGlassMenuExit.current
        else -> LocalGlassMenuExit.current
    }
    val surfaceSource = LocalSurfaceSource.current
    val rowSourceKey = remember(opensCatalogSurface, opensChildSurface) {
        when {
            opensCatalogSurface -> "catalog-menu-row:${java.util.UUID.randomUUID()}"
            opensChildSurface -> "child-menu-row:${java.util.UUID.randomUUID()}"
            else -> null
        }
    }
    val current by rememberUpdatedState(onClick)
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val indication = rememberGlassIconIndication(GlassPressKind.Row, recordSourceAnchor = false)
    // Keep the existing source observer and M3 hover layer; the row owns press/focus drawing.
    CompositionLocalProvider(LocalRippleConfiguration provides RippleConfiguration(
        color = Color.White,
        rippleAlpha = RippleAlpha(draggedAlpha = .04f, focusedAlpha = 0f, hoveredAlpha = .04f, pressedAlpha = 0f),
    )) {
        DropdownMenuItem(text, { val selectedAction = current
            if (rowSourceKey != null) {
                // Native and semantic clicks use this row's live painted layer, never the last DOWN.
                val key = checkNotNull(rowSourceKey)
                surfaceSource.returnAnchor(key)?.let { anchor ->
                    surfaceSource.recordAnchor(anchor) { surfaceSource.returnAnchor(key) }
                }
            }
            if (exit == null) selectedAction() else exit(selectedAction) },
            modifier.then(if (rowSourceKey != null) Modifier.surfaceReturnTarget(rowSourceKey, cornerRadius = 12.dp)
                else Modifier.trackSurfaceSource(captureBounds = true, cornerRadius = 12.dp)).indication(source, indication),
            leadingIcon, trailingIcon, enabled, colors, contentPadding, source)
    }
}

internal const val RootCardBackGraceMillis = 200L

/** A single closing deadline; recomposition and repeated Back never renew it. */
internal data class RootCardBackGuardState(
    val active: Boolean = false,
    val graceUntilUptimeMillis: Long? = null,
) {
    fun updated(active: Boolean, scopeRootEligible: Boolean, nowMillis: Long): RootCardBackGuardState {
        if (!scopeRootEligible) return RootCardBackGuardState()
        if (active) return RootCardBackGuardState(active = true)
        if (this.active) {
            val deadline = if (nowMillis > Long.MAX_VALUE - RootCardBackGraceMillis) Long.MAX_VALUE
                else nowMillis + RootCardBackGraceMillis
            return RootCardBackGuardState(graceUntilUptimeMillis = deadline)
        }
        return if (graceUntilUptimeMillis != null && nowMillis >= graceUntilUptimeMillis) {
            RootCardBackGuardState()
        } else this
    }

    fun protects(nowMillis: Long): Boolean = active ||
        (graceUntilUptimeMillis?.let { nowMillis < it } == true)

    // A live/closing leaf owns its native Back callback. Root handles only the
    // small terminal gap after all cards have actually left composition.
    fun consumesRootGap(nowMillis: Long): Boolean = !active && protects(nowMillis)

    /** An obsolete expiry cannot clear a newly opened card or its newer closing deadline. */
    fun expire(expectedDeadlineMillis: Long, nowMillis: Long): RootCardBackGuardState =
        if (!active && graceUntilUptimeMillis == expectedDeadlineMillis) {
            updated(active = false, scopeRootEligible = true, nowMillis = nowMillis)
        } else this
}

/**
 * Call once in a fixed Root slot. Live and closing cards own their native Back
 * callbacks. Only after all cards disappear does this fallback consume Back
 * for one bounded terminal gap; it never changes a card's visibility.
 * It creates no window, view, pointer handler, or animation.
 */
@Composable
internal fun RootCardBackGuard(active: Boolean, scopeRootEligible: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var state by remember { mutableStateOf(RootCardBackGuardState()) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> {
                    resumed = false
                    state = RootCardBackGuardState()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Derive the closing boundary synchronously, without a one-frame unowned gap.
    val eligible = scopeRootEligible && resumed
    val now = SystemClock.uptimeMillis()
    val next = state.updated(active, eligible, now)
    val isProtected = next.consumesRootGap(now)
    SideEffect { if (state != next) state = next }

    // Never compete with a live card's native callback, including after Activity resume.
    key(isProtected) {
        BackHandler(enabled = isProtected) { /* Last card already closed; consume only. */ }
    }

    val deadline = next.graceUntilUptimeMillis
    LaunchedEffect(deadline, eligible) {
        if (deadline != null && eligible) {
            delay((deadline - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            state = state.expire(deadline, SystemClock.uptimeMillis())
        }
    }
}
