package com.songguomusic.app.ui.components

import android.net.Uri
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.registerOnLayoutRectChanged
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Scale
import com.songguomusic.app.ui.components.chrome.ChromeBackdropHandoff
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.*
import com.songguomusic.app.ui.glass.DemoContinuousShape
import com.songguomusic.app.ui.glass.GlassAppearance
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.GlassMaterial
import com.songguomusic.app.ui.glass.GlassParameters
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.glass.glassLightProfile
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.referenceCardOpticalThickness
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.util.ArtworkRequest
import kotlin.math.ceil
import kotlin.math.min

/** Cache commands referencing a live child RenderNode, never its pixels. */
internal class DemoGlassCommands {
    private var source: GraphicsLayer? = null
    private var sourceSize = IntSize.Zero
    private var buffer = IntSize.Zero
    private var inset = 0
    private var affine: MenuBackdropAffine? = null
    private var marginColor = Color.Unspecified
    private var rasterScale = 1f
    var recordingCount = 0
        private set

    fun needsRecording(layer: GraphicsLayer, size: IntSize, padding: Int, mapping: MenuBackdropAffine,
        outsideColor: Color = Color.Unspecified, opticalRasterScale: Float = 1f): Boolean =
        source !== layer || sourceSize != layer.size || buffer != size || inset != padding ||
            !mapping.visuallyMatches(affine) || marginColor != outsideColor || rasterScale != opticalRasterScale

    fun recorded(layer: GraphicsLayer, size: IntSize, padding: Int, mapping: MenuBackdropAffine,
        outsideColor: Color = Color.Unspecified, opticalRasterScale: Float = 1f) {
        source = layer
        sourceSize = layer.size
        buffer = size
        inset = padding
        affine = mapping
        marginColor = outsideColor
        rasterScale = opticalRasterScale
        recordingCount++
    }

    /** The caller clears the display list too, releasing its previous child dependency. */
    fun forget(): Boolean {
        val recorded = source != null
        source = null
        affine = null
        return recorded
    }
}

/** A surface's geometry and material use the same live clock, including predictive Back. */
internal val LocalGlassReveal = staticCompositionLocalOf<(() -> Float)?> { null }

/** The moving outline owns visibility. Do not independently fade text inside the same surface. */
internal fun Modifier.glassForegroundReveal(): Modifier = this.then(GlassForegroundRevealElement)

private data object GlassForegroundRevealElement : ModifierNodeElement<GlassForegroundRevealNode>() {
    override fun create(): GlassForegroundRevealNode = GlassForegroundRevealNode()
    override fun update(node: GlassForegroundRevealNode) = Unit
    override fun InspectorInfo.inspectableProperties() { name = "glassForegroundReveal" }
}

private class GlassForegroundRevealNode : Modifier.Node(), CompositionLocalConsumerModifierNode, LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        val reveal = currentValueOf(LocalGlassReveal)
        return layout(placeable.width, placeable.height) {
            if (reveal == null) {
                placeable.place(0, 0)
            } else {
                placeable.placeWithLayer(0, 0) {
                    alpha = GlassOptics.contentAlpha(reveal())
                }
            }
        }
    }
}

internal object GlassOptics {
    const val Density = .20f
    const val Film = .065f
    const val Rim = .46f
    const val LowerRim = .32f
    fun reveal(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    /** Optical changes seek the existing surface pose; no separate fade can lag behind a reversal. */
    fun opticalProgress(value: Float): Float {
        val p = reveal(value)
        return p * p * (3f - 2f * p)
    }
    /** Keep the travelling lens readable while its material settles into the original endpoint. */
    fun materialPresence(value: Float): Float = .82f + .18f * opticalProgress(value)
    fun contentAlpha(value: Float): Float = if (value > 0f) 1f else 0f
    // Displace only the outer lens. The center and foreground text remain undistorted.
    const val EdgeShader = """
        uniform shader image;
        uniform float2 resolution;
        uniform float radius;
        uniform float strength;
        half4 main(float2 xy) {
            float2 p = xy - resolution * 0.5;
            float2 q = abs(p) - resolution * 0.5 + radius;
            float d = min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;
            float edge = 1.0 - smoothstep(0.0, max(radius * 0.65, 1.0), -d);
            float2 n = normalize(p + float2(0.001));
            float2 uv = clamp(xy - n * edge * edge * strength, float2(0.0), resolution);
            return image.eval(uv);
        }
    """
}

/** Explicit background opt-in, independent of stored material values and render roles. */
internal enum class GlassReadabilityInk { NONE, LIGHT, DARK }

@Composable
internal fun glassReadabilityParameters(): GlassParameters? =
    (if (LocalPlaybackGlassOptics.current) playbackGlassParameters() else null)
        ?: LocalGlassConfiguration.current?.effective(LocalGlassComponent.current)

internal fun glassAutoReadabilityInk(parameters: GlassParameters?, foreground: Color): GlassReadabilityInk {
    if (parameters == null || parameters.appearance != GlassAppearance.AUTO || !parameters.opacity.isFinite() ||
        parameters.opacity <= 0f || !foreground.alpha.isFinite() || foreground.alpha <= 0f) {
        return GlassReadabilityInk.NONE
    }
    val luminance = foreground.luminance()
    if (!luminance.isFinite()) return GlassReadabilityInk.NONE
    return if (luminance >= .45f) GlassReadabilityInk.LIGHT else GlassReadabilityInk.DARK
}

/** Glyph-local support for text over artwork; the containing layer owns its existing alpha. */
@Composable
internal fun TextStyle.withAutoGlassReadability(
    foreground: Color,
    parameters: GlassParameters? = glassReadabilityParameters(),
): TextStyle {
    val material = parameters ?: return this
    val ink = glassAutoReadabilityInk(material, foreground)
    if (ink == GlassReadabilityInk.NONE || shadow != null) return this
    val support = artworkGlyphReadabilityAlpha(material.opacity, foreground.alpha, foreground.luminance())
    val density = LocalDensity.current
    return copy(shadow = Shadow(
        color = (if (ink == GlassReadabilityInk.LIGHT) Color.Black else Color.White).copy(alpha = support),
        offset = Offset(0f, with(density) { .5.dp.toPx() }),
        blurRadius = with(density) { 2.dp.toPx() },
    ))
}

/** Glass has no opaque interior to hide a platform elevation shadow. Draw outside its rim only. */
internal fun Modifier.glassOutlineShadow(shape: Shape, strength: () -> Float = { 1f }): Modifier =
    glassOutlineShadow(shape, strength, GlassRenderRole.LEGACY)

/** Keep the trailing-lambda legacy overload source-compatible with existing lifted carriers. */
internal fun Modifier.glassOutlineShadow(shape: Shape, strength: () -> Float = { 1f },
    role: GlassRenderRole): Modifier =
    drawWithCache {
        val shadowGain = glassLightProfile(role).shadowGain
        val outline = shape.createOutline(size, layoutDirection, this)
        val interior = Path().apply {
            when (outline) {
                is Outline.Rectangle -> addRect(outline.rect)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Generic -> addPath(outline.path)
            }
        }
        val layers = listOf(14f to .018f, 9f to .025f, 4f to .035f).map { (width, alpha) ->
            Stroke(width.dp.toPx()) to alpha
        }
        onDrawBehind {
            val opacity = strength().coerceIn(0f, 1f) * shadowGain
            if (opacity > 0f) clipPath(interior, ClipOp.Difference) {
                translate(0f, 2.dp.toPx()) {
                    layers.forEach { (stroke, alpha) ->
                        drawOutline(outline, Color.Black.copy(alpha = alpha * opacity), style = stroke)
                    }
                }
            }
        }
    }

/**
 * Rendering projection for ordinary glass shells. Saved settings stay untouched.
 * Reference shared-shell resting optics: 18dp refraction, 2.2dp single diffusion,
 * 11dp shoulder. Small clear lenses and specialized optical programs own theirs.
 */
internal object SharedGlassSurfacePolicy {
    const val RefractionLimitDp = 18f
    const val DiffusionDp = 2.2f
    const val EdgeDepthLimitDp = 11f
    private const val LegacyBlurDp = 7.33f

    fun applies(component: GlassComponent, nested: Boolean,
        opticalProfile: DemoGlassOpticalProfile, apiLevel: Int): Boolean =
        apiLevel >= 31 && !nested && opticalProfile == DemoGlassOpticalProfile.DEFAULT &&
            component != GlassComponent.SLIDER && component != GlassComponent.SWITCH

    fun project(
        input: GlassParameters,
        component: GlassComponent,
        role: GlassRenderRole,
        nested: Boolean,
        opticalProfile: DemoGlassOpticalProfile,
        apiLevel: Int,
    ): GlassParameters {
        if (!applies(component, nested, opticalProfile, apiLevel)) return input
        // CLEAR's old blur values were inactive. The incumbent 7.33dp Regular
        // baseline is also replaced; an explicitly different active primary blur
        // remains effective, with a 2.2dp floor. No second diffusion branch.
        val diffusion = if (input.material == GlassMaterial.CLEAR || input.blurDp == LegacyBlurDp)
            DiffusionDp else input.blurDp.coerceAtLeast(DiffusionDp)
        return when (role) {
            GlassRenderRole.CONTENT, GlassRenderRole.CONTROL,
            GlassRenderRole.LEGACY, GlassRenderRole.LIFTED -> input.copy(
                material = GlassMaterial.REGULAR,
                refractionDp = input.refractionDp.coerceAtMost(RefractionLimitDp),
                blurDp = diffusion,
                extraBlurMix = 0f,
                edgeDepthDp = input.edgeDepthDp.coerceAtMost(EdgeDepthLimitDp),
                darkOutline = 0f,
            )
        }
    }
}

/** Local layout only: the Root dock owns position/width and the actual scroll spring. */
internal const val MiniPlayerMaxArtworkSizeDp = 40f

internal data class MiniPlayerChromeGeometry(
    val heightDp: Float,
    val rowHeightDp: Float,
    val artworkSizeDp: Float,
    val artworkGapDp: Float,
    val secondaryControlPresence: Float,
    val cardCornerDp: Float? = null,
    val artworkCornerDp: Float? = null,
    val titleSizeSp: Float? = null,
    val artistSizeSp: Float? = null,
    val contentStartDp: Float = 10f,
    val contentEndDp: Float = 6f,
) {
    val hasSecondaryControls: Boolean get() = secondaryControlPresence > 0f
    val secondaryControlSlotDp: Float get() = 48f * secondaryControlPresence
    val secondaryControlGapDp: Float get() = 0f
}

internal fun miniPlayerChromeGeometry(
    referenceChrome: Boolean,
    compactProgress: Float,
): MiniPlayerChromeGeometry {
    if (!referenceChrome) return MiniPlayerChromeGeometry(72f, 70f, 48f, 10f, 1f)
    // Read the live spring value, including reversal, rather than its eventual target.
    // Invalid progress leaves a usable expanded Mini instead of producing invalid bounds.
    val p = if (compactProgress.isFinite()) compactProgress.coerceIn(0f, 1f) else 0f
    val phase = ((p - .02f) / .26f).coerceIn(0f, 1f)
    val secondaryPresence = if (p >= .28f) 0f else 1f - phase * phase * (3f - 2f * phase)
    return MiniPlayerChromeGeometry(
        heightDp = 58f,
        rowHeightDp = 58f,
        artworkSizeDp = MiniPlayerMaxArtworkSizeDp - 8f * p,
        artworkGapDp = 14f - 6f * p,
        secondaryControlPresence = secondaryPresence,
        cardCornerDp = 27f,
        artworkCornerDp = 9f,
        titleSizeSp = 15.6f,
        artistSizeSp = 10.8f,
        // The full-width Mini shares the collapsed navigation's leading glyph
        // edge and the account's trailing edge. Keep the compact Mini's room.
        contentStartDp = PlaybackChromeContentAlignment.leadingDp * (1f - p) + 10f * p,
        contentEndDp = PlaybackChromeContentAlignment.miniEndPaddingDp * (1f - p) + 2f * p,
    )
}

/** Caches an entire preparation outcome, including failure, until the optical request changes. */
internal class MiniPlayerOpticalGraphCache<T : Any> {
    private var hasKey = false
    private var key: Any? = null
    private var value: T? = null

    fun get(request: Any, prepare: () -> T?): T? {
        if (hasKey && key == request) return value
        hasKey = true
        key = request
        value = runCatching(prepare).getOrNull()
        return value
    }
}

/** Both branches read the same mapped background; foreground never enters either filter. */
internal class MiniPlayerOpticalEffect {
    private data class Result(val effect: RenderEffect?, val optical: Boolean)
    private val body = DemoGlassEffectCache()
    private val rim = DemoGlassEffectCache()
    private val graph = MiniPlayerOpticalGraphCache<Result>()
    var hasOpticalLens = false
        private set

    fun effect(size: Size, inset: Int, density: Float, shape: DemoContinuousShape,
        parameters: GlassParameters, dark: Boolean, nested: Boolean): RenderEffect? {
        val key = listOf(size, inset, density, shape.radiusDp, shape.smoothing, parameters, dark, nested)
        val result = graph.get(key) {
            val softened = body.effect(size, inset, density, shape, parameters, dark, nested,
                opticalProfile = DemoGlassOpticalProfile.MINIPLAYER_OPTICAL,
                opticalPass = MiniPlayerOpticalPass.SOFT_BODY)
            // RAW_RIM skips the blur graph through its pass policy, without changing material.
            val clear = rim.effect(size, inset, density, shape, parameters, dark, nested,
                opticalProfile = DemoGlassOpticalProfile.MINIPLAYER_OPTICAL,
                opticalPass = MiniPlayerOpticalPass.RAW_RIM)
            val ready = softened != null && clear != null && body.hasOpticalLens &&
                body.hasRegularPreblur && rim.hasOpticalLens
            val combined = if (ready) runCatching {
                android.graphics.RenderEffect.createBlendModeEffect(
                    checkNotNull(softened).asAndroidRenderEffect(), checkNotNull(clear).asAndroidRenderEffect(),
                    android.graphics.BlendMode.PLUS).asComposeRenderEffect()
            }.getOrNull() else null
            // A single weighted branch would leave a hole. Keep the full-size regular
            // fallback if either shader or the composition failed; never show half a lens.
            Result(combined ?: body.regularFallbackEffect(), optical = combined != null)
        }
        hasOpticalLens = result?.optical == true
        return result?.effect
    }
}

internal val MiniPlayerGlassInk = Color.White
internal val MiniPlayerGlassSecondaryInk = Color.White.copy(alpha = .76f)

/** Shared optical recipe; each host retains its existing outline and foreground. */
internal fun miniPlayerUnifiedGlassParameters(
    cornerRadiusDp: Float,
    cornerSmoothing: Float,
): GlassParameters = GlassParameters(
    material = GlassMaterial.REGULAR,
    appearance = GlassAppearance.DARK,
    refractionDp = MiniPlayerUnifiedMaterial.RefractionDp,
    opacity = 1f,
    tintArgb = 0xFFFFFFFFL,
    tintAmount = 0f,
    blurDp = MiniPlayerUnifiedMaterial.BlurDp,
    extraBlurDp = 0f,
    extraBlurMix = 0f,
    edgeDepthDp = MiniPlayerUnifiedMaterial.EdgeDepthDp,
    highlightIntensity = MiniPlayerUnifiedMaterial.HighlightIntensity,
    highlightWidthDp = MiniPlayerUnifiedMaterial.HighlightWidthDp,
    softGlowDp = MiniPlayerUnifiedMaterial.HaloDp,
    darkOutline = MiniPlayerUnifiedMaterial.DarkOutline,
    cornerRadiusDp = cornerRadiusDp,
    cornerSmoothing = cornerSmoothing,
)

/**
 * One continuous, lightly softened surface without a separate clear ring.
 * Foreground layout/colour stays independent of these SONG optical fit values.
 */
@Composable
internal fun MiniPlayerGlassBackground(
    shape: Shape,
    cornerRadiusDp: Float,
    cornerSmoothing: Float,
    modifier: Modifier = Modifier,
    opticalProfile: DemoGlassOpticalProfile = DemoGlassOpticalProfile.MINIPLAYER_UNIFIED,
    readingSurface: Boolean = false,
) {
    val parameters = remember(cornerRadiusDp, cornerSmoothing) {
        miniPlayerUnifiedGlassParameters(cornerRadiusDp, cornerSmoothing)
    }
    Box(modifier) {
        // Keep the caller's actual backdrop and ambient; no invented neutral missing-source base.
        Box(Modifier.matchParentSize().clip(shape).demoLiquidGlass(shape, parameters,
            role = GlassRenderRole.LEGACY,
            opticalProfile = opticalProfile,
            readingSurface = readingSurface))
    }
}

/**
 * Retain the coordinate handle, but publish the live floating-point transform.
 * A child's own layout can stay unchanged while a scrolling/transforming ancestor
 * moves it. Integer callback bounds are therefore never a geometry cache key.
 */
@Stable
internal class GlassGeometryObservation(
    private val onChanged: (LayoutCoordinates?, MenuBackdropBasis?) -> Unit = { _, _ -> },
) {
    var coordinates: LayoutCoordinates? = null
        private set
    var basis by mutableStateOf<MenuBackdropBasis?>(null)
        private set
    private var publishedCoordinates: LayoutCoordinates? = null

    fun onPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        refresh()
    }

    /** Returns whether an actual attachment or floating-point basis changed. */
    fun refresh(): Boolean {
        val attached = coordinates?.takeIf { it.isAttached }
        val next = attached?.liveMenuBasis(basis)
        if (publishedCoordinates === attached && basis == next) return false
        publishedCoordinates = attached
        basis = next
        onChanged(attached, next)
        return true
    }

    fun detach() {
        coordinates = null
        refresh()
    }
}

/** No draw listener, timer, rounded-bounds filter or self-incrementing epoch. */
internal fun Modifier.observeGlassGeometry(state: GlassGeometryObservation): Modifier =
    this.then(ObserveGlassGeometryElement(state))

private data class ObserveGlassGeometryElement(
    val state: GlassGeometryObservation,
) : ModifierNodeElement<ObserveGlassGeometryNode>() {
    override fun create(): ObserveGlassGeometryNode = ObserveGlassGeometryNode(state)
    override fun update(node: ObserveGlassGeometryNode) {
        if (node.state !== state) {
            val attached = node.state.coordinates?.takeIf { it.isAttached }
            node.state.detach()
            node.state = state
            if (attached != null) state.onPositioned(attached)
        }
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "observeGlassGeometry"
        properties["state"] = state
    }
}

private class ObserveGlassGeometryNode(
    var state: GlassGeometryObservation,
) : Modifier.Node(), GlobalPositionAwareModifierNode {
    private var rectHandle: DelegatableNode.RegistrationHandle? = null

    override fun onAttach() {
        rectHandle = registerOnLayoutRectChanged(throttleMillis = 0, debounceMillis = 0) {
            state.refresh()
        }
    }

    override fun onDetach() {
        rectHandle?.unregister()
        rectHandle = null
        state.detach()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        state.onPositioned(coordinates)
    }
}

/** Shared optical surface for floating UI; never captures itself into the page backdrop. */
@Composable
internal fun LiquidGlassOverlay(
    shape: Shape,
    modifier: Modifier = Modifier,
    glassColor: Color = LocalLiquidGlassColor.current,
    revealProgress: (() -> Float)? = LocalGlassReveal.current,
    playerMenuMaterial: PlayerMenuMaterialMode? = null,
    playbackBarMaterial: Boolean = true,
    drawGlassSurface: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val hue = LocalCoverAmbient.current ?: coverAmbientHue(glassColor)
    val globalMaterial = LocalLiquidGlassMaterialMode.current
    val material = playerMenuMaterial ?: globalMaterial
    val playbackSurface = playbackBarMaterial && LocalGlassConfiguration.current != null
    val unifiedSurface = playbackSurface && LocalUnifiedPlaybackSurface.current
    val appearance = if (playbackSurface) LocalGlassConfiguration.current
        ?.effective(GlassComponent.MINI_PLAYER)?.appearance else null
    val darkInk = when (appearance) {
        GlassAppearance.LIGHT -> true
        GlassAppearance.DARK -> false
        else -> LocalGlassDarkInk.current
    }
    CompositionLocalProvider(LocalCoverAmbient provides hue, LocalGlassReveal provides revealProgress,
        LocalLiquidGlassMaterialMode provides material, LocalGlassDarkInk provides darkInk,
        LocalPlaybackGlassOptics provides (playbackSurface || LocalPlaybackGlassOptics.current)) {
        TintedGlassContent {
            // The live Mini carrier supplies its own optical rim; another outline
            // would create a second halo around floating menus.
            Box(modifier
                .then(if (drawGlassSurface && unifiedSurface) Modifier.unifiedPlaybackGlassShadow(shape) else Modifier)
                .then(if (drawGlassSurface) Modifier.clip(shape) else Modifier)) {
                if (!drawGlassSurface) {
                    // A complete interactive Tab surface supplies its own carrier and selection.
                } else if (playbackSurface) {
                    PlaybackGlassBackground(shape, Modifier.matchParentSize(), glassColor, role = GlassRenderRole.CONTROL,
                        readabilityForeground = MaterialTheme.colorScheme.onSurface)
                } else if (globalMaterial == null && playerMenuMaterial != null) {
                    // Retain the Q31 standalone menu carrier contract; production uses the global path.
                    PlayerMenuGlassCarrier(Modifier.matchParentSize(), mode = playerMenuMaterial, tint = hue)
                } else if (material == null) {
                    CoverBackdropPanel(Modifier.matchParentSize(), fallbackColor = glassColor, transmissionWash = .20f)
                    Box(Modifier.matchParentSize().clearLiquidGlass(shape, role = GlassRenderRole.CONTROL))
                } else {
                    // The shared carrier owns transmission and rim; do not stack the old backdrop.
                    Box(Modifier.matchParentSize().clearLiquidGlass(shape, role = GlassRenderRole.CONTROL))
                }
                content()
            }
        }
    }
}

/** A brief lens reflection follows touch without consuming row taps, scrolls or reorder gestures. */
internal fun Modifier.liquidTouchLight(shape: Shape): Modifier = composed {
    val motion = LocalSongMotion.current
    val parameters = LocalGlassConfiguration.current?.effective(LocalGlassComponent.current)
    val resolvedShape = if (parameters != null) rememberDemoGlassShape(parameters.cornerRadiusDp, parameters.cornerSmoothing) else shape
    var point by remember { mutableStateOf(Offset.Zero) }
    var pressed by remember { mutableStateOf(false) }
    var cancelled by remember { mutableStateOf(false) }
    // The reflection uses the same response as glass compression, rather than a late opacity fade.
    val contact = animateFloatAsState(if (pressed) 1f else 0f,
        parameters?.let { p ->
            val response = if (cancelled) p.copy(releaseBounce = 0f) else p
            demoGlassSpringSpec(response, motion.animationsEnabled, release = !pressed,
                animationSpeed = motion.normalizedAnimationSpeed)
        }
            ?: motion.control(pressed || cancelled, .001f), label = "glassTouchLight")
    Modifier.clip(resolvedShape)
        .pointerInput(motion.spatialMotionEnabled) {
            if (!motion.spatialMotionEnabled) return@pointerInput
            try {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
                    point = down.position
                    // A child button/text field owns consumed presses and its own indication.
                    pressed = !down.isConsumed
                    cancelled = down.isConsumed
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        event.changes.firstOrNull { it.id == down.id }?.let {
                            point = it.position
                            if ((point - down.position).getDistance() > viewConfiguration.touchSlop ||
                                event.changes.count { change -> change.pressed } > 1) cancelled = true
                        }
                        if (cancelled) pressed = false
                    } while (event.changes.any { it.pressed })
                    pressed = false
                }
            } finally { cancelled = true; pressed = false }
        }
        .drawWithCache {
            val smallControl = size.height <= 64.dp.toPx() && size.width <= 180.dp.toPx()
            val reflectionGain = when {
                smallControl -> .09f
                size.height <= 88.dp.toPx() -> .055f
                else -> .035f
            }
            val radius = (size.minDimension * .95f).coerceIn(36.dp.toPx(), 144.dp.toPx())
            val glow = Brush.radialGradient(listOf(Color.White, Color.Transparent), Offset.Zero, radius)
            onDrawWithContent {
                drawContent()
                val light = (reflectionGain * contact.value.coerceIn(0f, 1f) * (parameters?.glowIntensity ?: 1f)).coerceIn(0f, 1f)
                if (light > .001f) {
                    val cx = point.x.coerceIn(0f, size.width)
                    val cy = point.y.coerceIn(0f, size.height)
                    translate(cx, cy) { drawCircle(glow, radius, Offset.Zero, alpha = light) }
                }
            }
        }
}

/** A short travelling reflection on the actual liquid outline; works on Android 26 too. */
internal class SettingsLiquidRimLight {
    private val boundary = Path()
    private val segment = Path()
    private val measure = PathMeasure()
    private val colours = Array(12) { spectrum(it / 11f) }

    fun draw(scope: DrawScope, outline: Outline, phase: Float, energy: Float) {
        val intensity = energy.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: return
        if (intensity <= .001f || !phase.isFinite()) return
        boundary.reset()
        when (outline) {
            is Outline.Rectangle -> boundary.addRect(outline.rect)
            is Outline.Rounded -> boundary.addRoundRect(outline.roundRect)
            is Outline.Generic -> boundary.addPath(outline.path)
        }
        measure.setPath(boundary, forceClosed = true)
        val length = measure.length
        if (length <= 0f || !length.isFinite()) return
        with(scope) {
            // Position follows the changing contour, keeping the travelling colour attached
            // to the same surface throughout opening, reversal and return.
            val head = ((.04f + .89f * phase.coerceIn(0f, 1f)) % 1f) * length
            val tail = min(length * .30f, 240.dp.toPx())
            val part = tail / 12f
            val glow = Stroke(7.dp.toPx(), cap = StrokeCap.Round)
            val band = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
            val core = Stroke(1.35.dp.toPx(), cap = StrokeCap.Round)
            val filament = Stroke(.4.dp.toPx(), cap = StrokeCap.Round)
            clipPath(boundary) {
                for (i in 11 downTo 0) {
                    val end = head - i * part
                    val start = end - part * 1.08f
                    segment.reset()
                    appendWrapped(start, end, length)
                    val travel = i / 11f
                    val strength = (1f - travel * .78f) * intensity
                    val colour = colours[i]
                    // Colour carries the reflection. A very fine white filament supplies
                    // the specular centre without washing the blue/violet/pink into white.
                    drawPath(segment, colour.copy(alpha = .30f * strength), style = glow)
                    drawPath(segment, colour.copy(alpha = .60f * strength), style = band)
                    drawPath(segment, colour.copy(alpha = .98f * strength), style = core)
                    drawPath(segment, Color.White.copy(alpha = .30f * strength), style = filament)
                }
            }
        }
    }

    private fun spectrum(value: Float): Color = when {
        value < .32f -> lerp(Color(0xFF00CFF5), Color(0xFF377FFF), value / .32f)
        value < .68f -> lerp(Color(0xFF377FFF), Color(0xFF9862FF), (value - .32f) / .36f)
        else -> lerp(Color(0xFF9862FF), Color(0xFFFF65B7), (value - .68f) / .32f)
    }

    private fun appendWrapped(start: Float, end: Float, length: Float) {
        val a = ((start % length) + length) % length
        val b = ((end % length) + length) % length
        if (a <= b) measure.getSegment(a, b, segment, startWithMoveTo = true)
        else {
            measure.getSegment(a, length, segment, startWithMoveTo = true)
            measure.getSegment(0f, b, segment, startWithMoveTo = true)
        }
    }
}

/** Fully match the toolbar's sample before its display list takes over. */
internal fun capsuleExpandedBackdropWeight(progress: Float): Float =
    referenceCardSmoothPhase(progress, .04f, .28f)

/** The child and its expanded source use the same blur at the handoff. */
internal fun buttonCardDiffusionProgress(progress: Float, sourceOpticalProgress: Float?): Float {
    val source = sourceOpticalProgress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    return source + (1f - source) * progress
}

/** One live body-only source and the same fixed-foreground material as its source button. */
@Composable
internal fun ReferenceButtonCardBackground(
    shape: Shape,
    modifier: Modifier = Modifier,
    expansion: ButtonGlassExpansion? = null,
    restingBackdrop: CoverBackdrop? = null,
    standaloneMenuProgress: (() -> Float)? = null,
) {
    if (Build.VERSION.SDK_INT < 31) {
        PlaybackGlassBackground(shape, modifier)
        return
    }
    val backdropHandoff = remember(restingBackdrop, expansion) {
        if (restingBackdrop != null && expansion != null) ChromeBackdropHandoff(restingBackdrop) {
            capsuleExpandedBackdropWeight(expansion.visualProgress())
        } else null
    }
    val standaloneProgress = standaloneMenuProgress.takeIf { expansion == null }
    val materialProgress = expansion?.takeIf { it.usesMenuOptics() }?.let { it::materialProgress }
        ?: standaloneProgress
    ProvideSongChromePlaybackMaterial(
        source = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current,
        // Label ink providers inside a card must not switch the source material's polarity.
        dark = expansion?.sourceAppearanceDark() ?: LocalSongChromeDark.current,
        reducedMotion = !LocalSongMotion.current.spatialMotionEnabled,
        backdropHandoff = backdropHandoff,
    ) {
        Box(modifier.songChromePlaybackMaterial(shape,
            thickness = { expansion?.opticalThickness() ?: standaloneProgress?.invoke()?.let(::referenceCardOpticalThickness) ?: 1f },
            morphProgress = materialProgress,
            opticalSize = expansion?.let { { it.opticalSize() } },
            accountFusion = expansion?.takeIf { it.accountFusionEnabled }?.let { it::accountFusionInCarrier },
            opticalOffset = expansion?.takeIf { it.alignCarrierToOutline }?.let { it::carrierOpticalOffset },
            rimSoftening = expansion?.rimSoftening,
            refractionScaleAtPose = expansion?.refractionScaleAtPose,
            detailDiffusionProgress = { expansion?.detailDiffusionProgress() ?: standaloneProgress?.invoke() ?: 1f }))
    }
}

/**
 * Back-to-front DAG: body -> completed carrier -> nested selection. Apply [content]'s capture
 * modifier outside the carrier's glass modifier, after its physical size/position. Selection,
 * text, icons and touch glow are separate siblings outside this capture. The body must itself
 * exclude this carrier and selection. Only display lists are replayed, never CPU image copies.
 */
@Composable
internal fun ProvideNestedGlassBackdrop(
    body: CoverBackdrop? = LocalGlassBackgroundBackdrop.current,
    content: @Composable (capture: Modifier, source: CoverBackdrop) -> Unit,
) {
    val compositeLayer = rememberGraphicsLayer()
    val carrierLayer = rememberGraphicsLayer()
    val source = remember(compositeLayer) { CoverBackdrop(compositeLayer) }
    val safeBody = body?.takeUnless { it === source }
    DisposableEffect(source) {
        onDispose {
            source.coordinates = null
            source.updateGeometry(null)
        }
    }
    SideEffect {
        source.liveBodyLookup = {
            if (!source.layer.isReleased && source.coordinates?.isAttached == true) source
            else safeBody?.let { it.liveBodyLookup?.invoke() ?: it }
        }
    }
    val reveal = LocalGlassReveal.current
    val transformObserver = LocalGlassTransformObserver.current
    val carrierGeometry = remember { GlassGeometryObservation() }
    val mappingCache = remember { MenuBackdropMappingCache() }
    val basisCache = remember { arrayOfNulls<MenuBackdropBasis>(2) }
    val capture = Modifier.graphicsLayer().observeGlassGeometry(carrierGeometry)
        .drawWithContent {
            // The carrier renderer owns an inner layer. Its invalidation cannot update this
            // outer composite's affine mapping, so observe parent motion here as well.
            reveal?.invoke()
            transformObserver?.invoke()
            val carrierSignal = carrierGeometry.basis
            val recovery = source.recaptureSignal
            // Record the completed carrier only. Its optical source is still the original body.
            // DrawScope.record keeps the producer draw node for retained replays.
            carrierLayer.record(size = IntSize(ceil(size.width).toInt(), ceil(size.height).toInt())) {
                this@drawWithContent.drawContent()
            }
            val bodySignal = safeBody?.contentSignal
            val bodyGeometry = safeBody?.geometrySignal
            val bodyCoordinates = safeBody?.coordinates
            val bodyBasis = bodyCoordinates?.liveMenuBasis(basisCache[0]).also { basisCache[0] = it }
            val carrierBasis = carrierGeometry.coordinates?.liveMenuBasis(basisCache[1]).also { basisCache[1] = it }
            val carrierToBody = if (bodySignal != null && bodySignal > 0L && bodyGeometry != null && carrierSignal != null &&
                bodyBasis != null && carrierBasis != null) mappingCache.resolve(carrierBasis, bodyBasis, 0f) else null
            if (safeBody != null && carrierToBody != null && !safeBody.layer.isReleased &&
                safeBody.layer.size.width > 0 && safeBody.layer.size.height > 0) {
                source.ownerView = safeBody.ownerView
                source.coordinates = bodyCoordinates
                source.origin = safeBody.origin
                source.updateGeometry(bodyBasis)
                // Keep the full body viewport so refraction/blur margins outside the carrier
                // still sample the actual page, matching the reference's earlier-node capture.
                compositeLayer.record(size = safeBody.layer.size) {
                    drawLayer(safeBody.layer)
                    withTransform({ transform(carrierToBody.cachedMatrix()) }) { drawLayer(carrierLayer) }
                }
                source.didRecord()
            } else {
                // Never reuse a stale nested capture after the upstream source disappears.
                source.coordinates = null
                source.updateGeometry(null)
            }
            drawLayer(carrierLayer)
        }
    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides safeBody) { content(capture, source) }
}

/** A coloured transmission edge, rather than an elevation shadow or a uniform white border. */
internal fun playbackLightColor(hue: Color): Color = hue

/** A diffuse lens with one soft rim, avoiding stacked outlines on the immersive card. */
internal fun Modifier.immersiveGlassLight(hue: Color, shape: Shape): Modifier = composed {
    if (LocalLiquidGlassMaterialMode.current != null) return@composed Modifier.liquidGlassMaterial(shape)
    Modifier.clip(shape).drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val rim = Brush.verticalGradient(listOf(Color.White.copy(alpha = GlassOptics.Rim), Color.White.copy(alpha = .10f), hue.copy(alpha = GlassOptics.LowerRim)))
    onDrawWithContent {
        drawContent()
        drawOutline(outline, rim, style = Stroke(1.dp.toPx()))
    }
}
}

internal fun Modifier.playbackOpticalLight(hue: Color, shape: Shape): Modifier = clip(shape).drawWithCache {
    val light = playbackLightColor(hue)
    val outline = shape.createOutline(size, layoutDirection, this)
    val edge = Brush.verticalGradient(
        0f to light.copy(alpha = PlaybackGlassOptics.EdgeTopAlpha), .5f to Color.Transparent,
        .80f to Color.Transparent, 1f to light.copy(alpha = PlaybackGlassOptics.EdgeBottomAlpha))
    onDrawWithContent {
        drawContent()
        drawOutline(outline, edge, style = Stroke(PlaybackGlassOptics.EdgeWidthDp.dp.toPx()))
    }
}

/** Main-thread draw cache avoiding per-frame radial/linear gradient shader allocations. */
internal class PlaybackProgressBrushCache {
    private var bloomLight = Color.Unspecified
    private var bloomRadius = Float.NaN
    private var bloomBrush: Brush? = null
    private var lineCore = Color.Unspecified
    private var lineInk = Color.Unspecified
    private var lineColors: List<Color>? = null
    private var lineEndBucket = -1
    private var lineBrush: Brush? = null

    fun bloom(light: Color, radius: Float): Brush {
        val cached = bloomBrush
        if (cached != null && bloomLight == light && bloomRadius == radius) return cached
        bloomLight = light
        bloomRadius = radius
        return Brush.radialGradient(
            listOf(light.copy(alpha = .48f), light.copy(alpha = .10f), Color.Transparent),
            center = Offset.Zero,
            radius = radius,
        ).also { bloomBrush = it }
    }

    fun line(core: Color, ink: Color, endX: Float): Brush {
        val safeEnd = endX.coerceAtLeast(1f)
        val bucket = kotlin.math.round(safeEnd).toInt()
        val colorsChanged = lineColors == null || lineCore != core || lineInk != ink
        if (!colorsChanged && lineBrush != null && lineEndBucket == bucket) return lineBrush!!
        val colors = if (colorsChanged) {
            lineCore = core
            lineInk = ink
            listOf(core, lerp(core, ink, .84f)).also { lineColors = it }
        } else lineColors!!
        lineEndBucket = bucket
        return Brush.horizontalGradient(colors, startX = 0f, endX = safeEnd).also { lineBrush = it }
    }
}

/** Progress keeps a bright core; the elliptical bloom follows its real endpoint without a timer. */
internal fun DrawScope.drawPlaybackProgress(fraction: Float, hue: Color, thickness: Float, y: Float = size.height / 2f,
    foregroundInk: Color = Color.White, cache: PlaybackProgressBrushCache? = null) {
    val progress = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val end = size.width * progress
    val light = playbackLightColor(hue)
    drawLine(foregroundInk.copy(alpha = .20f), Offset(0f, y), Offset(size.width, y), thickness,
        cap = androidx.compose.ui.graphics.StrokeCap.Round)
    if (progress <= 0f) return
    val point = Offset(end, y)
    val radius = 22.dp.toPx()
    if (cache != null) {
        val bloom = cache.bloom(light, radius)
        translate(end, y) {
            scale(1f, .34f, Offset.Zero) {
                drawCircle(bloom, radius, Offset.Zero)
            }
        }
        val core = if (foregroundInk == Color.White) light else lerp(light, foregroundInk, .55f)
        drawLine(cache.line(core, foregroundInk, end), Offset(0f, y), point, thickness,
            cap = androidx.compose.ui.graphics.StrokeCap.Round)
    } else {
        scale(1f, .34f, point) {
            drawCircle(Brush.radialGradient(listOf(light.copy(alpha = .48f), light.copy(alpha = .10f), Color.Transparent),
                center = point, radius = radius), radius, point)
        }
        val core = if (foregroundInk == Color.White) light else lerp(light, foregroundInk, .55f)
        drawLine(Brush.horizontalGradient(listOf(core, lerp(core, foregroundInk, .84f)), startX = 0f, endX = end.coerceAtLeast(1f)),
            Offset(0f, y), point, thickness, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    }
}

/** Inner playback controls inherit the same optics while retaining their own geometry. */
internal val LocalPlaybackGlassOptics = staticCompositionLocalOf { false }

/** Opt-in for the requested playback menu only; unrelated floating UI keeps its material. */
internal val LocalUnifiedPlaybackSurface = staticCompositionLocalOf { false }

/** Same outside-only lift as the Mini, including the existing reveal progress. */
internal fun Modifier.unifiedPlaybackGlassShadow(shape: Shape): Modifier = composed {
    val reveal = LocalGlassReveal.current
    val panelMotion = LocalGlassPanelMotion.current
    glassOutlineShadow(shape, strength = {
        .12f * GlassOptics.materialPresence(reveal?.invoke() ?: panelMotion?.visualProgress ?: 1f)
    }, role = GlassRenderRole.CONTROL)
}

@Composable
internal fun playbackGlassParameters(): com.songguomusic.app.ui.glass.GlassParameters? {
    val configuration = LocalGlassConfiguration.current ?: return null
    val existingShape = configuration.effective(LocalGlassComponent.current)
    return configuration.effective(GlassComponent.MINI_PLAYER).copy(
        cornerRadiusDp = existingShape.cornerRadiusDp,
        cornerSmoothing = existingShape.cornerSmoothing,
    )
}

/** Legacy control ink remains independent of the explicitly unified background surfaces. */
@Composable
internal fun playbackGlassForegroundColor(original: Color): Color = demoGlassForegroundColor(
    original, LocalGlassConfiguration.current?.effective(GlassComponent.MINI_PLAYER),
)

/** Legacy GLES fallback accents; the unified shelf uses MiniPlayerUnifiedMaterial instead. */
internal object PlaybackGlassOptics {
    const val EdgeTopAlpha = .12f
    const val EdgeBottomAlpha = .80f
    const val EdgeWidthDp = 1.2f
}

/** Requested carriers opt into the Mini's fixed material; other callers retain live tuning. */
@Composable
internal fun PlaybackGlassBackground(
    shape: Shape,
    modifier: Modifier = Modifier,
    glassColor: Color = LocalLiquidGlassColor.current,
    role: GlassRenderRole = GlassRenderRole.LEGACY,
    readabilityForeground: Color? = null,
    unifiedSurface: Boolean = false,
    readingSurface: Boolean = false,
    readingSurfaceBlurDp: Float = 7f,
    preserveBackdropColor: Boolean = false,
) {
    val material = playbackGlassParameters()
    if (unifiedSurface || LocalUnifiedPlaybackSurface.current) {
        MiniPlayerGlassBackground(shape,
            cornerRadiusDp = material?.cornerRadiusDp ?: 26f,
            cornerSmoothing = material?.cornerSmoothing ?: .8125f,
            modifier = modifier, readingSurface = readingSurface)
        return
    }
    if (material != null) {
        // demoLiquidGlass already clips this exact continuous outline. Other Shape
        // implementations still need their original clip before the optical outline.
        val carrier = if (shape is DemoContinuousShape) modifier else modifier.clip(shape)
        val ink = readabilityForeground?.let { glassAutoReadabilityInk(material, it) } ?: GlassReadabilityInk.NONE
        Box(carrier.demoLiquidGlass(shape, parameters = material, role = role, readabilityInk = ink,
            readingSurface = readingSurface, readingSurfaceBlurDp = readingSurfaceBlurDp,
            preserveBackdropColor = preserveBackdropColor))
        return
    }
    Box(modifier.clip(shape)) {
        CoverBackdropPanel(Modifier.matchParentSize(), fallbackColor = glassColor)
        Box(Modifier.matchParentSize().clearLiquidGlass(shape, role = role))
        Box(Modifier.matchParentSize().playbackOpticalLight(LocalPlaybackLight.current, shape))
    }
}

internal val LocalPlaybackPageBackgroundEnabled = staticCompositionLocalOf { false }

@Composable
internal fun Modifier.pageSceneBackground(customBackground: PreparedCustomPageBackground?): Modifier =
    if (customBackground != null) background(Color.Black)
    else background(MaterialTheme.colorScheme.background).coverAmbientPageBackground(LocalCoverAmbient.current)

/**
 * Inline cards read the isolated background sibling. Body/popup captures additionally replay that
 * exact sibling underneath page content, so floating consumers receive the complete real scene.
 * No content or consumer is ever recorded back into the background source.
 */
internal fun Modifier.playbackPageBackground(
    legacyColors: List<Color>? = null,
    cacheMapping: Boolean = true,
): Modifier = composed {
    if (!LocalPlaybackPageBackgroundEnabled.current) {
        return@composed if (legacyColors == null) Modifier.coverAmbientBackground()
        else Modifier.background(Brush.verticalGradient(legacyColors)).coverAmbientBackground()
    }
    val source = LocalGlassBackgroundBackdrop.current ?: return@composed Modifier
    val transformObserver = LocalGlassTransformObserver.current
    val geometryObservation = remember { GlassGeometryObservation() }
    val mappingCache = if (cacheMapping) remember { MenuBackdropMappingCache() } else null
    Modifier.observeGlassGeometry(geometryObservation).drawWithContent {
        transformObserver?.invoke()
        // Observe the producer's live record and transform without ever modifying its layer.
        val signal = source.contentSignal
        val geometry = source.geometrySignal
        val consumerSignal = geometryObservation.basis
        val sourceCoordinates = source.coordinates
        val consumerCoordinates = geometryObservation.coordinates
        val mapping = if (mappingCache != null) {
            // Sample live screen coordinates on every draw; only reuse unchanged arithmetic.
            val live = mappingCache.read(sourceCoordinates, consumerCoordinates, 0f)
            if (signal > 0L && geometry != null && consumerSignal != null) live else null
        } else {
            val producer = sourceCoordinates?.liveMenuBasis()
            val consumer = consumerCoordinates?.liveMenuBasis()
            if (signal > 0L && geometry != null && consumerSignal != null && producer != null && consumer != null)
                menuBackdropAffine(producer, consumer, 0f) else null
        }
        if (mapping != null && !source.layer.isReleased) {
            // An offscreen Pager page must not replay the full shared source into its neighbor.
            clipRect {
                withTransform({ transform(if (mappingCache != null) mapping.cachedMatrix() else mapping.matrix()) }) {
                    drawLayer(source.layer)
                }
            }
        }
        drawContent()
    }
}

/** Only successful local pixels are shared; each allowed page records its own background sibling. */
internal data class PreparedCustomPageBackground(val uri: Uri, val painter: Painter)
internal val LocalCustomPageBackground = staticCompositionLocalOf<PreparedCustomPageBackground?> { null }

/** Main content viewport, rather than the fullscreen picker/dialog window. */
internal val LocalCustomPageBackgroundFrameAspectRatio = staticCompositionLocalOf<Float?> { null }

/** Replay the page's selected background, keeping the original solid/ambient fallback. */
internal fun Modifier.sharedPageBackground(legacyColor: Color): Modifier = composed {
    if (LocalPlaybackPageBackgroundEnabled.current) this.playbackPageBackground()
    else this.background(legacyColor).coverAmbientBackground()
}
internal val LocalCustomPageBackgroundViewportReporter = staticCompositionLocalOf<(IntSize) -> Unit> { {} }

@Composable
internal fun rememberPreparedCustomPageBackground(uri: Uri?, viewport: IntSize): PreparedCustomPageBackground? {
    val latestUri by rememberUpdatedState(uri)
    var prepared by remember { mutableStateOf<PreparedCustomPageBackground?>(null) }
    LaunchedEffect(uri) { if (uri == null) prepared = null }
    if (uri != null) {
        val context = LocalContext.current
        val configuration = LocalConfiguration.current
        val density = LocalDensity.current
        val width = viewport.width.takeIf { it > 0 }
            ?: with(density) { configuration.screenWidthDp.dp.roundToPx() }.coerceAtLeast(1)
        val height = viewport.height.takeIf { it > 0 }
            ?: with(density) { configuration.screenHeightDp.dp.roundToPx() }.coerceAtLeast(1)
        val request = remember(context, uri, width, height) {
            ImageRequest.Builder(context).data(ArtworkRequest(uri)).size(width, height)
                .scale(Scale.FILL).crossfade(false).build()
        }
        key(request) {
            val pending = rememberAsyncImagePainter(request, contentScale = ContentScale.Crop)
            val state = pending.state.collectAsState().value
            LaunchedEffect(request, state) {
                if (state is AsyncImagePainter.State.Success && latestUri == uri) {
                    prepared = PreparedCustomPageBackground(uri, state.painter)
                }
            }
        }
    }
    // Loading/error preserves the previous completed local image. Restore immediately returns
    // null, allowing each destination's untouched default background path to resume.
    return prepared.takeIf { uri != null }
}

/** Draw-only content for an isolated page carrier; it never samples a backdrop or starts a request. */
@Composable
internal fun CustomPageBackgroundImage(background: PreparedCustomPageBackground) {
    Image(painter = background.painter, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize())
}
