package com.songguomusic.app.ui.motion

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalGraphicsContext
import kotlin.math.min
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** One mount prepares its real display list before its opening clock starts. */
internal class SurfaceDrawStart {
    private var recorded = false
    private val completion = CompletableDeferred<Unit>()
    var hasDrawn by mutableStateOf(false)
        private set
    // Do not observe the readiness Snapshot in producer draw: completion must not start a loop.
    val needsPreparation: Boolean get() = !recorded
    fun markDrawn() {
        if (recorded) return
        recorded = true
        hasDrawn = true
        completion.complete(Unit)
    }
    suspend fun await() = completion.await()
}

internal data class SongRowGlyphTravel(val progress: Float, val direction: Offset, val returningBodyProgress: Float?)

/** A live display list, never a bitmap readback. Lazily allocated on first record and released with the opener. */
internal class SurfaceVisual(
    private val graphicsContext: GraphicsContext,
    val commentGlyph: Boolean = false,
) {
    private var backingLayer: GraphicsLayer? = null
    val layer: GraphicsLayer
        get() = backingLayer ?: graphicsContext.createGraphicsLayer().also { backingLayer = it }
    fun peekLayer(): GraphicsLayer? = backingLayer
    val hasRecordedPixels: Boolean
        get() = available && backingLayer?.let { !it.isReleased && it.size.width > 0 && it.size.height > 0 } == true
    internal fun releaseLayer() {
        val current = backingLayer ?: return
        backingLayer = null
        if (!current.isReleased) graphicsContext.releaseGraphicsLayer(current)
    }
    val concealedPaint: Paint by lazy { Paint().apply { alpha = 0f } }
    /** Optional glyph-only recording for a live glass shell which replaces the complete source. */
    var foreground: SurfaceVisual? = null
    var songRowGlyphTravel by mutableStateOf<(() -> SongRowGlyphTravel)?>(null)
    var commentGlassProgress by mutableStateOf<(() -> Float)?>(null)
    /** Signed spring progress from any child card returning to this embedded icon trigger. */
    var embeddedReturnProgress by mutableStateOf<(() -> Float)?>(null)
    /** Monotonic impulse counter triggered when a child page lands back into this embedded icon. */
    var embeddedReturnBounceVersion by mutableIntStateOf(0)
    // Fixed-foreground cards inherit the opener's real material appearance.
    var fixedGlassDark: Boolean? = null
    // A recorded moving panel may sit off-centre within its final-size layer.
    // Its next owner compensates this translation when replaying the live pose.
    var recordedVisualOffset: Offset = Offset.Zero
    // Optional real painted extent when a moving source occupies only part of
    // its final-size display list. Ordinary sources continue to use layer.size.
    var recordedVisualSize: Size? = null
    var available by mutableStateOf(true)
    var recordOnDemand: Boolean = false
    var captureArmed by mutableStateOf(false)
    var recordingOwner: SurfaceVisual? = null
    val consumers = mutableStateMapOf<Any, () -> Float>()
    fun shouldRecordNow(): Boolean =
        !recordOnDemand || captureArmed || consumers.isNotEmpty() || (recordingOwner?.shouldRecordNow() == true)
    private val visibleDrawRequests = VisibleSourceDrawRequests()
    fun awaitVisibleDraw(token: Any): CompletableDeferred<Unit> = visibleDrawRequests.begin(token)
    fun cancelVisibleDraw(token: Any, expected: CompletableDeferred<Unit>? = null) =
        visibleDrawRequests.cancel(token, expected)
    /** CPU draw acknowledgement, not a GPU/physical presentation claim. No idle work. */
    fun markVisibleDraw() {
        visibleDrawRequests.acknowledge()
    }
    fun travelling(): Boolean = consumers.values.any { it() in .0001f.. .9999f }
    fun replaced(): Boolean = surfaceSourceHasReplacement(consumers.values)
}

/** A preparing consumer reserves its lease without retiring a still-visible source. */
internal fun surfaceSourceConsumerProgress(progress: Float, ready: Boolean): Float =
    if (ready) progress else Float.NaN

/** A ready endpoint owns the source too; only an unprepared/invalid consumer abstains. */
internal fun surfaceSourceHasReplacement(consumers: Collection<() -> Float>): Boolean =
    consumers.any { it().isFinite() }

@Composable
internal fun rememberSurfaceVisual(commentGlyph: Boolean = false, recordOnDemand: Boolean = false): SurfaceVisual {
    val graphicsContext = LocalGraphicsContext.current
    val visual = remember(graphicsContext, commentGlyph, recordOnDemand) {
        SurfaceVisual(graphicsContext, commentGlyph).also { it.recordOnDemand = recordOnDemand }
    }
    DisposableEffect(visual) {
        visual.available = true
        onDispose {
            visual.available = false
            visual.captureArmed = false
            visual.markVisibleDraw()
            visual.consumers.clear()
            visual.releaseLayer()
        }
    }
    return visual
}

/** Arms an on-demand [SurfaceVisual] on Initial-pass DOWN so taps/drags capture fresh pixels with zero idle FBO cost. */
internal fun Modifier.armSurfaceVisualOnTouch(visual: SurfaceVisual, disarmDelayMs: Long = 450L): Modifier = composed {
    val armScope = rememberCoroutineScope()
    pointerInput(visual, disarmDelayMs) {
        var disarmJob: Job? = null
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            disarmJob?.cancel()
            visual.captureArmed = true
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                } while (event.changes.any { it.pressed })
            } finally {
                disarmJob?.cancel()
                disarmJob = armScope.launch {
                    delay(disarmDelayMs)
                    visual.captureArmed = false
                }
            }
        }
    }
}

internal fun Modifier.recordSurfaceVisual(visual: SurfaceVisual, foregroundOnly: Boolean = false): Modifier = drawWithContent {
    if (!visual.shouldRecordNow()) {
        drawContent()
        visual.markVisibleDraw()
        return@drawWithContent
    }
    val recorded = visual.layer
    recorded.record { this@drawWithContent.drawContent() }
    // There is one travelling identity, not a second icon left behind underneath it.
    // Keep the opener owned until disposal, including p=1: glass is translucent, so putting
    // the original back underneath a settled card would produce a second, suddenly visible icon.
    if (!visual.replaced()) {
        // A joined chrome shell draws its material once for both controls. Keep
        // the complete individual source recorded for card handoff, while only
        // its sharp foreground is visible over that common shell.
        drawLayer(if (foregroundOnly) visual.foreground?.peekLayer() ?: recorded else recorded)
        visual.markVisibleDraw()
    }
    else {
        // Retain the display-list dependency while the opener is concealed. Without it Compose
        // may discard the unreferenced layer when the handoff reaches full card content; the
        // reverse animation then has no source image to return to.
        drawContext.canvas.saveLayer(Rect(Offset.Zero, size), visual.concealedPaint)
        drawLayer(recorded)
        drawContext.canvas.restore()
    }
}

internal fun surfaceIdentityMix(progress: Float): Float {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    val t = ((p - .10f) / .24f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** A control's identity keeps its native screen size while its enclosing surface travels. */
internal fun sourceIdentityZoom(fitZoom: Float, sourceScreenScale: Float? = null): Float {
    if (!fitZoom.isFinite() || fitZoom <= 0f) return 0f
    if (sourceScreenScale == null) return fitZoom
    if (!sourceScreenScale.isFinite() || sourceScreenScale <= 0f) return 0f
    return min(fitZoom, 1f / sourceScreenScale)
}

/** Use one endpoint rule for the source lease and the actor's visible drawing. */
private fun surfaceIdentitySourceOwnsOrigin(progress: Float, enabled: Boolean): Boolean =
    enabled && progress.isFinite() && progress.coerceIn(0f, 1f) == 0f

/** Inside the moving outline: the opener becomes the content, and becomes the opener again. */
@Composable
internal fun Modifier.surfaceIdentity(progress: () -> Float, anchor: () -> SurfaceAnchor?,
    drawStart: SurfaceDrawStart? = null,
    sourceScreenScale: ((frameScale: Float) -> Float?)? = null,
    identityMix: (Float) -> Float = ::surfaceIdentityMix,
    frameAt: (SurfaceAnchor, Rect, Float) -> SurfaceFrame = { a, destination, p -> surfaceFrame(a, destination, p, 0f) },
    sourceMagnification: (SurfaceAnchor, Float) -> Float = { _, _ -> 1f },
    sourceContentOffset: (SurfaceAnchor, SurfaceFrame, Float, Float) -> Offset = { _, _, _, _ -> Offset.Zero },
    sourceOwnsStart: Boolean = false,
): Modifier {
    val currentProgress by rememberUpdatedState(progress)
    val currentAnchor by rememberUpdatedState(anchor)
    // An anchor may read continuous return progress to choose its entry/return role.
    // Only a different visual changes ownership; keep scalar motion in draw/layer reads.
    val visual = remember {
        derivedStateOf(referentialEqualityPolicy()) { currentAnchor()?.visual }
    }.value
    val token = remember { Any() }
    DisposableEffect(visual, sourceOwnsStart) {
        visual?.consumers?.set(token) {
            if (currentAnchor() == null) Float.NaN else {
                val value = currentProgress()
                if (surfaceIdentitySourceOwnsOrigin(value, sourceOwnsStart)) Float.NaN else value
            }
        }
        onDispose { visual?.consumers?.remove(token) }
    }
    val paint = remember { Paint() }
    val groupPaint = remember { Paint() }
    val preparationPaint = remember { Paint().apply { alpha = 0f } }
    return drawWithContent {
        val progress = currentProgress()
        if (surfaceIdentitySourceOwnsOrigin(progress, sourceOwnsStart)) {
            // Home's real Mini owns the exact endpoint, including the first entry
            // frame and the retained return frame. Do not replay a second glass layer.
            // A caller's existing preparation may still record invisibly before travel.
            if (drawStart?.needsPreparation == true) {
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), preparationPaint)
                drawContent()
                drawContext.canvas.restore()
            }
            return@drawWithContent
        }
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val source = anchor()?.visual?.takeIf { it.hasRecordedPixels }
        val mix = identityMix(p)
        if (source == null || mix >= 1f) {
            drawContent()
        } else {
            if (mix == 0f && drawStart?.needsPreparation == true) {
                // At p=0 the visible identity is only the opener. Prepare the actual glass/content
                // once under a zero-alpha group so cold CPU compilation is outside its clock.
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), preparationPaint)
                drawContent()
                drawContext.canvas.restore()
            }
            // Composite the two premultiplied images in an isolated group. Ordinary SrcOver
            // crossfades have a 25% opacity dip at the midpoint, showing the busy page through.
            drawContext.canvas.saveLayer(Rect(Offset.Zero, size), groupPaint)
            if (mix > 0f) {
                paint.alpha = mix
                paint.blendMode = BlendMode.SrcOver
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), paint)
                drawContent()
                drawContext.canvas.restore()
            }
            val footprint = checkNotNull(anchor())
            val frame = frameAt(footprint, Rect(Offset.Zero, size), p)
            val sourceSize = source.layer.size
            val recordedExtent = source.recordedVisualSize?.takeIf {
                it.width.isFinite() && it.height.isFinite() && it.width > 0f && it.height > 0f
            }
            val actualSize = recordedExtent ?: Size(sourceSize.width.toFloat(), sourceSize.height.toFloat())
            val fitZoom = min(frame.localClip.width / actualSize.width, frame.localClip.height / actualSize.height)
            // The moving container can grow by dozens of times from an icon/row. Enlarging its
            // source pixels with that container produced the gear/label bloom seen near entry
            // and return. Keep one native-size identity, then blend into the destination; a
            // predictive preview can supply its additional parent scale explicitly.
            val magnification = sourceMagnification(footprint, p).coerceIn(1f, 1.45f)
            val zoom = sourceIdentityZoom(fitZoom,
                (sourceScreenScale?.invoke(frame.scale) ?: frame.scale) / magnification)
            val contentOffset = sourceContentOffset(footprint, frame, zoom, p)
            paint.alpha = 1f - mix
            paint.blendMode = BlendMode.Plus
            drawContext.canvas.saveLayer(Rect(Offset.Zero, size), paint)
            val recordedOffset = if (recordedExtent != null) source.recordedVisualOffset else Offset.Zero
            translate(center.x - (sourceSize.width / 2f + recordedOffset.x) * zoom + contentOffset.x,
                center.y - (sourceSize.height / 2f + recordedOffset.y) * zoom + contentOffset.y) {
                scale(zoom, zoom, Offset.Zero) {
                    val visible = footprint.visibleBounds.takeIf { footprint.artworkOnly }
                    if (visible == null) drawLayer(source.layer)
                    else {
                        // A grid opener can be partly behind its toolbar. Returning its full
                        // retained display list must not reveal the previously clipped portion.
                        val x = sourceSize.width / footprint.bounds.width
                        val y = sourceSize.height / footprint.bounds.height
                        clipRect((visible.left - footprint.bounds.left) * x,
                            (visible.top - footprint.bounds.top) * y,
                            (visible.right - footprint.bounds.left) * x,
                            (visible.bottom - footprint.bounds.top) * y) { drawLayer(source.layer) }
                    }
                }
            }
            drawContext.canvas.restore()
            drawContext.canvas.restore()
        }
    }.graphicsLayer()
}
