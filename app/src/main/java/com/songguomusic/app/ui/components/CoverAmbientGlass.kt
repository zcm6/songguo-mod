package com.songguomusic.app.ui.components

import com.songguomusic.app.diagnostics.RenderPipelineDiagnostics

import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt
import com.kyant.backdrop.Backdrop
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.glass.GlassRenderRole

/** Cover-themed browsing destinations opt in; the immersive renderer keeps its own material. */
internal val LocalCoverAmbient = compositionLocalOf<Color?> { null }
internal val LocalArtworkDiffusion = compositionLocalOf<android.graphics.Bitmap?> { null }
internal val LocalCoverBackdrop = compositionLocalOf<CoverBackdrop?> { null }
/** Only independent Popup windows may sample this handle; inline descendants must not. */
internal val LocalPopupCoverBackdrop = compositionLocalOf<CoverBackdrop?> { null }
internal class CoverBackdrop(val layer: GraphicsLayer, val allowHalfFilterSampling: Boolean = false) : Backdrop {
    // Non-State observation metadata; never participates in draw/cache/lease decisions.
    var diagnosticRole = RenderPipelineDiagnostics.ProducerRole.OTHER
    val diagnosticInstanceId = RenderPipelineDiagnostics.newProducerInstanceId()
    // Replay the existing producer in source-local coordinates. The central material
    // already applies its live affine mapping, including independent Popup windows.
    // This bridge is called with null coordinates/layerBlock; it does not apply
    // consumer transforms or replace captureGlassBackdrop with layerBackdrop capture.
    override val isCoordinatesDependent: Boolean = false

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        drawLayer(layer)
    }

    var backgroundOnly: Boolean = false
    // A retained consumer can resolve a rebuilt producer of the same owner and role.
    var liveBodyLookup: (() -> CoverBackdrop?)? = null
    var ownerView by mutableStateOf<android.view.View?>(null)
    var contentSignal by mutableLongStateOf(0L)
        private set
    private var recordSerial = 0L
    var recaptureSignal by mutableLongStateOf(0L)
        private set
    private var recaptureSerial = 0L
    fun requestRecapture() {
        recaptureSignal = ++recaptureSerial
    }
    fun didRecord() {
        // Never read the observed signal in its producer draw; that would self-invalidate.
        recordSerial++
        contentSignal = recordSerial
    }
    var origin by mutableStateOf(Offset.Zero)
    // Read the live transform during replay; an origin alone cannot map a scaled Popup.
    var coordinates by mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null)
    private var publishedGeometry: MenuBackdropBasis? = null
    var geometrySignal by mutableStateOf<MenuBackdropBasis?>(null)
        private set

    fun updateGeometry(basis: MenuBackdropBasis?) {
        // Compare against a non-snapshot shadow so producer draw never subscribes to geometrySignal.
        if (publishedGeometry != basis) {
            publishedGeometry = basis
            geometrySignal = basis
        }
    }
}

/** Isolate the producer display list; notify independent windows when its pixels change. */
internal fun Modifier.captureGlassBackdrop(
    backdrop: CoverBackdrop,
    replayDirectly: Boolean = true,
    skipCapture: (() -> Boolean)? = null,
): Modifier = composed {
    val view = LocalView.current
    SideEffect { backdrop.ownerView = view }
    val geometryObservation = remember(backdrop) {
        GlassGeometryObservation { coordinates, basis ->
            backdrop.coordinates = coordinates
            backdrop.origin = basis?.origin ?: Offset.Zero
            backdrop.updateGeometry(basis)
        }
    }
    Modifier.graphicsLayer()
    .observeGlassGeometry(geometryObservation).drawWithContent {
        if (skipCapture?.invoke() == true) {
            if (replayDirectly) drawContent()
            return@drawWithContent
        }
        // Compose 1.12's DrawScope.record restores the originating draw node and canvas
        // during a lost-display-list replay, even when a glass consumer triggers it.
        // Suppressing that legal replay would publish an empty background for a frame.
        val recovery = backdrop.recaptureSignal
        val recordRole = when (backdrop.diagnosticRole) {
            RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_INNER -> RenderPipelineDiagnostics.Role.PRODUCER_INNER_RECORD
            RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_OUTER -> RenderPipelineDiagnostics.Role.PRODUCER_OUTER_RECORD
            else -> RenderPipelineDiagnostics.Role.PRODUCER_OTHER_RECORD
        }
        RenderPipelineDiagnostics.section(recordRole, backdrop.diagnosticInstanceId, size.width.toInt(), size.height.toInt()) {
            backdrop.layer.record { this@drawWithContent.drawContent() }
        }
        val liveBasis = geometryObservation.coordinates?.liveMenuBasis(backdrop.geometrySignal)
        backdrop.updateGeometry(liveBasis)
        backdrop.didRecord()
        if (replayDirectly) {
            val replayRole = when (backdrop.diagnosticRole) {
                RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_INNER -> RenderPipelineDiagnostics.Role.PRODUCER_INNER_REPLAY
                RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_OUTER -> RenderPipelineDiagnostics.Role.PRODUCER_OUTER_REPLAY
                else -> RenderPipelineDiagnostics.Role.PRODUCER_OTHER_REPLAY
            }
            RenderPipelineDiagnostics.section(replayRole, backdrop.diagnosticInstanceId, size.width.toInt(), size.height.toInt()) {
                drawLayer(backdrop.layer)
            }
        }
    }
}
internal val ClearGlassInk = Color(0xFFF5F7F8)
internal val ClearGlassSecondaryInk = Color(0xFFF0F4F7)

/** Keep the shared immersive/player tint; do not normalize it toward a pastel white. */
internal fun coverAmbientHue(source: Color): Color {
    if (source == Color.Unspecified || !source.red.isFinite() || !source.green.isFinite() ||
        !source.blue.isFinite() || source.alpha < .01f) return Color(0xFF1D4348)
    val peak = maxOf(source.red, source.green, source.blue)
    if (peak < .015f) return Color(0xFF1D4348)
    return if (source.luminance() <= .10f && peak <= .72f) source
    else com.songguomusic.app.visual.immersive.artworkBackgroundColor(source)
}

internal fun coverAmbientBase(hue: Color): Color =
    Color(hue.red * .92f, hue.green * .92f, hue.blue * .92f)

internal fun coverAmbientCenter(hue: Color): Color =
    hue

/** Keep explicit chromatic tint amounts; neutral pigment is not a glass-body fallback.
 * Colour alpha remains the caller's responsibility, and no stored configuration is changed. */
internal fun glassChromaticTintAmount(tint: Color, amount: Float): Float {
    if (tint == Color.Unspecified || !amount.isFinite() || amount <= 0f ||
        !tint.red.isFinite() || !tint.green.isFinite() || !tint.blue.isFinite() ||
        !tint.alpha.isFinite() || tint.alpha <= 0f) return 0f
    val peak = maxOf(tint.red, tint.green, tint.blue)
    if (peak <= 0f) return 0f
    val saturation = (peak - minOf(tint.red, tint.green, tint.blue)) / peak
    return if (saturation < .10f) 0f else amount.coerceIn(0f, 1f)
}

@Composable
internal fun ProvideCoverAmbient(color: Color, enabled: Boolean, artworkUri: android.net.Uri? = null, content: @Composable () -> Unit) {
    val hue by animateColorAsState(coverAmbientHue(color), LocalSongMotion.current.color(), label = "coverAmbientHue")
    val playbackAccent = rememberPlaybackArtworkAccent(artworkUri)
    val diffuse = rememberArtworkDiffusion(artworkUri)
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { CoverBackdrop(layer) }
    CompositionLocalProvider(LocalCoverAmbient provides if (enabled) hue else null,
        LocalCoverBackdrop provides if (enabled) backdrop else null,
        LocalPopupCoverBackdrop provides null,
        LocalArtworkDiffusion provides if (enabled) diffuse else null,
        LocalPlaybackLight provides playbackAccent, content = content)
}

/**
 * A capture's descendants must not read that capture, including retained display lists.
 * Hiding the handle during composition keeps the RenderNode graph acyclic; checking only
 * while record() is running misses children whose display lists were already cached.
 * Sibling overlays keep the live backdrop, while inline glass uses the artwork fallback.
 */
@Composable
internal fun CaptureCoverBackdrop(
    popupSource: Boolean = true,
    bodyKey: Pair<String, String>? = null,
    skipCapture: (() -> Boolean)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val backdrop = LocalCoverBackdrop.current
    val registry = LocalSurfaceSource.current.inlineMenus
    DisposableEffect(registry, bodyKey, backdrop) {
        if (bodyKey != null && backdrop != null) {
            backdrop.liveBodyLookup = { registry.bodyBackdrop(bodyKey) }
            registry.registerBodyBackdrop(bodyKey, backdrop)
        }
        onDispose {
            if (bodyKey != null && backdrop != null) registry.removeBodyBackdrop(bodyKey, backdrop)
            // Keep the lookup on the old handle so a retained card can find its replacement.
        }
    }
    val capture = if (backdrop == null || android.os.Build.VERSION.SDK_INT < 31) Modifier
        else Modifier.captureGlassBackdrop(backdrop, skipCapture = skipCapture)
    CompositionLocalProvider(LocalCoverBackdrop provides null,
        LocalPopupCoverBackdrop provides if (popupSource) backdrop else null) { content(capture) }
}

/** Capture a player body without its sibling page-menu handoff overlay. */
@Composable
internal fun CapturePlayerPopupBackdrop(owner: String, content: @Composable (Modifier) -> Unit) {
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { CoverBackdrop(layer) }
    CompositionLocalProvider(LocalCoverBackdrop provides backdrop) {
        CaptureCoverBackdrop(bodyKey = owner to "player", content = content)
    }
}

/** GPU-only blur of the actual content behind floating controls; text/icons above stay crisp. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun CoverBackdropPanel(modifier: Modifier = Modifier, fallbackColor: Color = Color(0xFF1D4348), transmissionWash: Float = .32f,
    revealProgress: (() -> Float)? = LocalGlassReveal.current) {
    // Compatibility colour/wash arguments no longer paint a body over the actual source.
    if (LocalLiquidGlassMaterialMode.current != null) return
    val backdrop = LocalCoverBackdrop.current
    if (backdrop == null) { Box(modifier); return }
    val panel = LocalGlassPanelMotion.current
    val reveal = revealProgress ?: { panel?.visualProgress ?: 1f }
    val lens = remember {
        if (android.os.Build.VERSION.SDK_INT >= 33)
            runCatching { android.graphics.RuntimeShader(GlassOptics.EdgeShader) }.getOrNull() else null
    }
    val geometryObservation = remember { GlassGeometryObservation() }
    val mappingCache = remember { MenuBackdropMappingCache() }
    val effectCache = remember { CoverBackdropPanelEffectCache() }
    Box(modifier.observeGlassGeometry(geometryObservation)
        .graphicsLayer {
            val p = GlassOptics.opticalProgress(reveal())
            renderEffect = effectCache.effect(size, density, p, lens)
        }
        .drawWithContent {
            // API26-30 keep the real unfiltered source; missing/released sources stay transparent.
            val recorded = backdrop.contentSignal
            val placed = backdrop.geometrySignal
            val consumerBasis = geometryObservation.basis
            val mapping = mappingCache.read(backdrop.coordinates, geometryObservation.coordinates, 0f)
            if (recorded > 0L && placed != null && consumerBasis != null && mapping != null &&
                !backdrop.layer.isReleased) {
                val p = GlassOptics.opticalProgress(reveal())
                scale(1f + .012f * p, 1f + .012f * p, center) {
                    withTransform({ transform(mapping.cachedMatrix()) }) { drawLayer(backdrop.layer) }
                }
            }
        })
}

internal fun Modifier.coverAmbientBackground(): Modifier = composed {
    if (LocalPlaybackPageBackgroundEnabled.current) Modifier
    else Modifier.coverAmbientPageBackground(LocalCoverAmbient.current)
}

/**
 * Pre-rasterized cache of the smooth cover ambient gradients + 72px artwork diffusion film.
 * Replacing 5 full-screen radial/linear/ColorMatrix shaders per frame with one dithered
 * 256px-wide ImageBitmap cuts background fill cost by >95% while staying visually identical.
 */
private object AmbientPageBackgroundCache {
    private data class Key(
        val hueArgb: Int,
        val diffuseIdentity: Int,
        val diffuseGenId: Int,
        val width: Int,
        val height: Int,
    )

    private val entries = LinkedHashMap<Key, ImageBitmap>(6, 0.75f, true)

    @Synchronized
    fun getOrCreate(hue: Color, diffuse: android.graphics.Bitmap?, aspectWidth: Float, aspectHeight: Float): ImageBitmap? {
        if (!aspectWidth.isFinite() || !aspectHeight.isFinite() || aspectWidth <= 0f || aspectHeight <= 0f) return null
        val targetW = 256
        val targetH = ((targetW.toFloat() * aspectHeight / aspectWidth).roundToInt()).coerceIn(192, 640)
        val liveDiffuse = diffuse?.takeUnless { it.isRecycled }
        val key = Key(
            hueArgb = hue.toArgb(),
            diffuseIdentity = if (liveDiffuse != null) System.identityHashCode(liveDiffuse) else 0,
            diffuseGenId = liveDiffuse?.generationId ?: 0,
            width = targetW,
            height = targetH,
        )
        entries[key]?.let { return it }
        val bitmap = android.graphics.Bitmap.createBitmap(targetW, targetH, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val w = targetW.toFloat()
        val h = targetH.toFloat()
        val base = coverAmbientBase(hue).toArgb()
        val depth = coverAmbientCenter(hue).toArgb()
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.DITHER_FLAG)
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w * .7f, h,
            intArrayOf(base, depth, base),
            null,
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        fun drawRadial(cx: Float, cy: Float, radius: Float, alpha: Float) {
            if (radius <= 0f) return
            paint.shader = android.graphics.RadialGradient(
                cx, cy, radius,
                intArrayOf(hue.copy(alpha = alpha).toArgb(), 0x00000000),
                null,
                android.graphics.Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w, h, paint)
        }
        drawRadial(w * .04f, h * .08f, w * 1.12f, .10f)
        drawRadial(w * 1.07f, h * .46f, w * 1.0f, .23f)
        drawRadial(w * .05f, h * .86f, w * .92f, .12f)

        if (liveDiffuse != null) {
            val diffPaint = android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG or
                    android.graphics.Paint.FILTER_BITMAP_FLAG or
                    android.graphics.Paint.DITHER_FLAG,
            ).apply {
                shader = android.graphics.BitmapShader(
                    liveDiffuse,
                    android.graphics.Shader.TileMode.MIRROR,
                    android.graphics.Shader.TileMode.MIRROR,
                ).apply {
                    setLocalMatrix(android.graphics.Matrix().apply {
                        setScale(w * .94f / liveDiffuse.width, w * .94f / liveDiffuse.height)
                        postTranslate(w * .03f, h * .08f)
                    })
                }
                colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(
                    .546f, 0f, 0f, 0f, hue.red * 255f * .36f,
                    0f, .546f, 0f, 0f, hue.green * 255f * .36f,
                    0f, 0f, .546f, 0f, hue.blue * 255f * .36f,
                    0f, 0f, 0f, 1f, 0f,
                ))
                alpha = (255f * .90f).roundToInt().coerceIn(0, 255)
            }
            canvas.drawRect(0f, 0f, w, h, diffPaint)
        }
        val image = bitmap.asImageBitmap()
        entries[key] = image
        if (entries.size > 4) {
            val it = entries.entries.iterator()
            it.next()
            it.remove()
        }
        return image
    }
}

/** The archive's cover wash and diffusion, also used by the isolated shared page producer. */
internal fun Modifier.coverAmbientPageBackground(hue: Color?): Modifier {
    if (hue == null) return this
    return composed {
        val diffuse = LocalArtworkDiffusion.current
        drawWithCache {
            val baked = AmbientPageBackgroundCache.getOrCreate(hue, diffuse, size.width, size.height)
            val dstSize = IntSize(ceil(size.width).toInt().coerceAtLeast(1), ceil(size.height).toInt().coerceAtLeast(1))
            if (baked != null) {
                onDrawBehind {
                    drawImage(
                        image = baked,
                        dstSize = dstSize,
                        filterQuality = FilterQuality.Medium,
                    )
                }
            } else {
                val base = coverAmbientBase(hue)
                val depth = coverAmbientCenter(hue)
                val wash = Brush.linearGradient(listOf(base, depth, base),
                    start = Offset.Zero, end = Offset(size.width * .7f, size.height))
                onDrawBehind { drawRect(wash) }
            }
        }
    }
}

/**
 * Clear neutral film with opposing specular rims and an inset lens highlight. The cover hue lives
 * behind it, never in an opaque card fill. No per-card blur/readback or continuously running timer.
 * Joined playlist rows suppress horizontal rims so the collection reads as a single glass sheet.
 */
internal fun Modifier.clearLiquidGlass(shape: Shape, segment: GlassCardSegment = GlassCardSegment.WHOLE,
    role: GlassRenderRole = GlassRenderRole.LEGACY): Modifier = composed {
    if (LocalLiquidGlassMaterialMode.current != null) return@composed Modifier.liquidGlassMaterial(shape, segment, role)
    val surfaceShape = shape
    val explicitReveal = LocalGlassReveal.current
    val panel = LocalGlassPanelMotion.current
    val reveal = explicitReveal ?: { panel?.visualProgress ?: 1f }
    Modifier
        .drawWithCache {
            val outline = surfaceShape.createOutline(size, layoutDirection, this)
            val shadows = listOf(16f to .008f, 10f to .012f, 5f to .018f).map { (width, alpha) ->
                Stroke(width.dp.toPx()) to Color(0xFF334454).copy(alpha = alpha)
            }
            onDrawBehind {
                // Outline-only shadows avoid the opaque interior assumption of Android elevation,
                // which can leave rectangular patches inside a genuinely transparent surface.
                if (segment == GlassCardSegment.WHOLE) translate(0f, 2.dp.toPx()) {
                    shadows.forEach { (stroke, color) -> drawOutline(outline, color.copy(alpha = color.alpha * GlassOptics.opticalProgress(reveal())), style = stroke) }
                }
            }
        }
        .clip(surfaceShape)
        .drawWithCache {
            val rim = Brush.linearGradient(listOf(Color.White.copy(alpha = GlassOptics.Rim),
                Color.White.copy(alpha = .14f), Color(0xFF53616D).copy(alpha = .14f), Color.White.copy(alpha = GlassOptics.LowerRim)),
                Offset.Zero, Offset(size.width, if (segment == GlassCardSegment.WHOLE) size.height else 0f))
            val outline = surfaceShape.createOutline(size, layoutDirection, this)
            val inset = 1.5.dp.toPx()
            val inner = surfaceShape.createOutline(Size((size.width - inset * 2).coerceAtLeast(0f),
                (size.height - inset * 2).coerceAtLeast(0f)), layoutDirection, this)
            onDrawWithContent {
                val optical = .65f + .35f * GlassOptics.opticalProgress(reveal())
                drawContent()
                clipRect(top = if (segment.topRim) 0f else inset * 2,
                    bottom = if (segment.bottomRim) size.height else size.height - inset * 2) {
                    drawOutline(outline, rim, alpha = optical, style = Stroke(1.dp.toPx()))
                    translate(inset, inset) {
                        drawOutline(inner, Color.White.copy(alpha = .045f * optical), style = Stroke(.5.dp.toPx()))
                    }
                }
                if (!segment.topRim || !segment.bottomRim) {
                    // Continuous side reflections without horizontal seams between list rows.
                    for ((top, bottom) in listOf(0f to inset * 2, size.height - inset * 2 to size.height)) {
                        if ((top == 0f && !segment.topRim) || (top > 0f && !segment.bottomRim)) {
                            drawLine(rim, Offset(0f, top), Offset(0f, bottom), 1.2.dp.toPx())
                            drawLine(rim, Offset(size.width, top), Offset(size.width, bottom), 1.2.dp.toPx())
                        }
                    }
                }
            }
        }
}

private class CoverBackdropPanelEffectCache {
    private var lastSize = Size.Unspecified
    private var lastDensity = Float.NaN
    private var lastProgress = Float.NaN
    private var lastLens: Any? = null
    private var cached: RenderEffect? = null

    fun effect(size: Size, density: Float, progress: Float, lens: Any?): RenderEffect? {
        if (android.os.Build.VERSION.SDK_INT < 31) return null
        if (lastSize == size && lastDensity == density && lastProgress == progress && lastLens === lens) {
            return cached
        }
        lastSize = size
        lastDensity = density
        lastProgress = progress
        lastLens = lens
        val blurPx = (8f + 14f * progress) * density
        val blur = android.graphics.RenderEffect.createBlurEffect(
            blurPx, blurPx, android.graphics.Shader.TileMode.CLAMP,
        )
        cached = if (android.os.Build.VERSION.SDK_INT >= 33 && lens is android.graphics.RuntimeShader) {
            lens.setFloatUniform("resolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
            lens.setFloatUniform("radius", minOf(24f * density, size.height / 2f))
            lens.setFloatUniform("strength", 2f * density * progress)
            android.graphics.RenderEffect.createChainEffect(
                android.graphics.RenderEffect.createRuntimeShaderEffect(lens, "image"), blur,
            ).asComposeRenderEffect()
        } else {
            blur.asComposeRenderEffect()
        }
        return cached
    }
}
