package com.songguomusic.app.ui.components

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import kotlin.math.ceil

/** Null retains the existing material contract in standalone previews and legacy fixtures. */
internal val LocalLiquidGlassMaterialMode = compositionLocalOf<PlayerMenuMaterialMode?> { null }
/** This source contains background drawings only, never the glass's own children. */
internal val LocalGlassBackgroundBackdrop = compositionLocalOf<CoverBackdrop?> { null }
internal val LocalGlassDarkInk = compositionLocalOf { false }

@Composable
internal fun ProvideLiquidGlassMaterial(content: @Composable () -> Unit) {
    val viewModel: PlayerMenuMaterialViewModel = hiltViewModel()
    val mode by viewModel.mode.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalLiquidGlassMaterialMode provides (mode ?: PlayerMenuMaterialMode.OFF), content = content)
}

/** Independent windows may sample the body behind them; inline captured children may not. */
@Composable
internal fun ProvideFloatingGlassBackdrop(content: @Composable () -> Unit) {
    val source = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current
    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides source,
        LocalCoverBackdrop provides source, content = content)
}

@Composable
private fun rememberGlassCapture(
    backgroundOnly: Boolean,
    allowHalfFilterSampling: Boolean = false,
    replayDirectly: Boolean = true,
): Pair<CoverBackdrop, Modifier> {
    val layer = rememberGraphicsLayer()
    val source = remember(layer, allowHalfFilterSampling) {
        CoverBackdrop(layer, allowHalfFilterSampling).also { it.backgroundOnly = backgroundOnly }
    }
    val capture = Modifier.captureGlassBackdrop(source, replayDirectly = replayDirectly)
    return source to capture
}

/** Record an empty background sibling, not the content tree that will sample it. */
@Composable
internal fun GlassBackgroundSurface(modifier: Modifier = Modifier,
    background: Modifier = Modifier.coverAmbientBackground(), allowHalfFilterSampling: Boolean = false,
    replayDirectly: Boolean = true,
    backgroundContent: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit) {
    val (source, capture) = rememberGlassCapture(
        backgroundOnly = true,
        allowHalfFilterSampling = allowHalfFilterSampling,
        replayDirectly = replayDirectly,
    )
    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides source) {
        Box(modifier) {
            Box(Modifier.matchParentSize().then(capture).then(background)) {
                backgroundContent?.invoke(this)
            }
            content()
        }
    }
}

/** The Full player's original artwork/mirrors remain the only drawing in this source. */
@Composable
internal fun ProvideGlassArtworkBackdrop(content: @Composable (Modifier) -> Unit) {
    val (source, capture) = rememberGlassCapture(backgroundOnly = false)
    val registry = LocalSurfaceSource.current.inlineMenus
    val owner = LocalSurfaceOwner.current
    val bodyKey = remember(owner) { owner?.let { it to "player-artwork" } }
    DisposableEffect(registry, bodyKey, source) {
        if (bodyKey != null) {
            // A retained card can return after this exact player's producer is rebuilt.
            // Keep this role separate from the page and complete-player body captures.
            source.liveBodyLookup = { registry.bodyBackdrop(bodyKey) }
            registry.registerBodyBackdrop(bodyKey, source)
        }
        onDispose {
            if (bodyKey != null) registry.removeBodyBackdrop(bodyKey, source)
            // The old handle keeps its lookup so it can find the same owner's replacement.
        }
    }
    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides source) { content(capture) }
}

internal object LiquidGlassMaterialOptics {
    // Optical-profile reference: Glass-HQ/liquid-glass, pinned 8795d30.
    // Attribution and MIT notice are retained in assets/licenses/Glass-HQ-liquid-glass-MIT.txt.
    // No full-screen per-row blur: inline sources already contain the existing soft diffusion.
    const val InlineInsetDp = 4f
    const val FloatingBlurDp = 6f
    const val RefractionDp = 8f
    const val EdgeDp = 16f
    const val Transmission = .96f
    const val TransmissionPeakLinear = .15f
    const val Shader = """
        uniform shader image;
        uniform float2 panelSize;
        uniform float2 bufferSize;
        uniform float inset;
        uniform float4 radii;
        uniform float2 openEdges;
        uniform float strength;
        uniform float edgeWidth;
        uniform float darkInk;
        half4 main(float2 xy) {
            float2 p = xy - float2(inset) - panelSize * 0.5;
            float r = p.y < 0.0 ? (p.x < 0.0 ? radii.x : radii.y) : (p.x < 0.0 ? radii.w : radii.z);
            float2 q = abs(p) - (panelSize * 0.5 - float2(r));
            float2 outside = max(q, float2(0.0));
            float d = length(outside) + min(max(q.x,q.y),0.0) - r;
            float2 n = length(outside) > 0.001 ? normalize(outside)*sign(p) :
                (q.x > q.y ? float2(sign(p.x),0.0) : float2(0.0,sign(p.y)));
            // A spherical shoulder is steep at the rim, then continuous into the clear center.
            // Scale it down for small controls; keep all foreground outside the filter.
            float width = min(edgeWidth, min(panelSize.x,panelSize.y)*0.22);
            float depth = clamp(max(-d,0.0)/max(width,1.0),0.0,1.0);
            float band = 1.0 - sqrt(max((2.0-depth)*depth,0.0));
            if ((n.y < -0.1 && openEdges.x > 0.5) || (n.y > 0.1 && openEdges.y > 0.5)) band = 0.0;
            // Sample toward the lens interior. Outward reads can leave the filter's
            // actual clipped input and turn a uniform backdrop into a dark shoulder.
            float displacement = min(strength,min(panelSize.x,panelSize.y)*0.22) * band;
            float2 at = xy - n * displacement;
            half4 sample = image.eval(clamp(at,float2(0.5),bufferSize-float2(0.5)));
            float3 rgb = float3(sample.rgb)/max(float(sample.a),0.001);
            float3 linear = max(toLinearSrgb(rgb),float3(0.0));
            // Transmit the actual source colour; only the narrow rim adds reflected light.
            float3 transmitted = linear;
            // Paired top/bottom reflections: a narrow bright rim and soft inner falloff.
            // Do not add a broad side shadow to the transmitted image.
            float directional = pow(clamp((abs(n.y)-0.4713)/0.5287,0.0,1.0),1.25);
            float diffuseDir = pow(clamp((abs(n.y)-0.7635)/0.2365,0.0,1.0),1.25);
            float interior = max(-d,0.0);
            float specular = directional*(1.0-smoothstep(0.0,max(edgeWidth*0.05625,1.0),interior));
            float softFalloff = 1.0-clamp(interior/max(edgeWidth*0.28125,1.0),0.0,1.0);
            float diffuse = diffuseDir*0.18*softFalloff*softFalloff;
            float reflected = strength > 0.0 && band > 0.0 ? (specular+diffuse)*(darkInk > 0.5 ? 0.025 : 0.022) : 0.0;
            transmitted += float3(reflected);
            return half4(fromLinearSrgb(transmitted)*float(sample.a),sample.a);
        }
    """
}

private val EnhancedGlassLightColors = listOf(
    Color.White.copy(alpha = .52f),
    Color.White.copy(alpha = .08f),
    Color.Black.copy(alpha = .12f),
    Color.White.copy(alpha = .42f),
)
private val BasicGlassLightColors = listOf(
    Color.White.copy(alpha = .32f),
    Color.White.copy(alpha = .06f),
    Color.Black.copy(alpha = .25f),
    Color.White.copy(alpha = .18f),
)

private data class GlassMaterialEffect(val effect: RenderEffect?, val lens: Boolean = false)
private class GlassMaterialCache {
    private var hasKey = false
    private var width = 0
    private var height = 0
    private var inset = 0
    private var density = 0f
    private var mode: PlayerMenuMaterialMode? = null
    private var segment: GlassCardSegment? = null
    private var darkInk = false
    private var backgroundOnly = false
    private var usable = false
    private var outlineKind = 0
    private var left = 0f
    private var top = 0f
    private var right = 0f
    private var bottom = 0f
    private var tlX = 0f
    private var tlY = 0f
    private var trX = 0f
    private var trY = 0f
    private var brX = 0f
    private var brY = 0f
    private var blX = 0f
    private var blY = 0f
    var value = GlassMaterialEffect(null)
    private var shaderAttempted = false
    private var compiledShader: Any? = null

    fun matchesAndUpdate(
        dims: IntSize,
        inset: Int,
        density: Float,
        mode: PlayerMenuMaterialMode,
        segment: GlassCardSegment,
        darkInk: Boolean,
        backgroundOnly: Boolean,
        usable: Boolean,
        outline: Outline,
    ): Boolean {
        val kind: Int
        val l: Float; val t: Float; val r: Float; val b: Float
        val cTlX: Float; val cTlY: Float; val cTrX: Float; val cTrY: Float
        val cBrX: Float; val cBrY: Float; val cBlX: Float; val cBlY: Float
        when (outline) {
            is Outline.Rectangle -> {
                kind = 1
                l = outline.rect.left; t = outline.rect.top; r = outline.rect.right; b = outline.rect.bottom
                cTlX = 0f; cTlY = 0f; cTrX = 0f; cTrY = 0f; cBrX = 0f; cBrY = 0f; cBlX = 0f; cBlY = 0f
            }
            is Outline.Rounded -> {
                kind = 2
                val rr = outline.roundRect
                l = rr.left; t = rr.top; r = rr.right; b = rr.bottom
                cTlX = rr.topLeftCornerRadius.x; cTlY = rr.topLeftCornerRadius.y
                cTrX = rr.topRightCornerRadius.x; cTrY = rr.topRightCornerRadius.y
                cBrX = rr.bottomRightCornerRadius.x; cBrY = rr.bottomRightCornerRadius.y
                cBlX = rr.bottomLeftCornerRadius.x; cBlY = rr.bottomLeftCornerRadius.y
            }
            is Outline.Generic -> {
                kind = 3
                l = 0f; t = 0f; r = 0f; b = 0f
                cTlX = 0f; cTlY = 0f; cTrX = 0f; cTrY = 0f; cBrX = 0f; cBrY = 0f; cBlX = 0f; cBlY = 0f
            }
        }
        val hit = hasKey &&
            this.width == dims.width && this.height == dims.height && this.inset == inset &&
            this.density == density && this.mode == mode && this.segment == segment &&
            this.darkInk == darkInk && this.backgroundOnly == backgroundOnly && this.usable == usable &&
            this.outlineKind == kind && this.left == l && this.top == t && this.right == r && this.bottom == b &&
            this.tlX == cTlX && this.tlY == cTlY && this.trX == cTrX && this.trY == cTrY &&
            this.brX == cBrX && this.brY == cBrY && this.blX == cBlX && this.blY == cBlY
        if (!hit) {
            hasKey = true
            this.width = dims.width; this.height = dims.height; this.inset = inset
            this.density = density; this.mode = mode; this.segment = segment
            this.darkInk = darkInk; this.backgroundOnly = backgroundOnly; this.usable = usable
            this.outlineKind = kind; this.left = l; this.top = t; this.right = r; this.bottom = b
            this.tlX = cTlX; this.tlY = cTlY; this.trX = cTrX; this.trY = cTrY
            this.brX = cBrX; this.brY = cBrY; this.blX = cBlX; this.blY = cBlY
        }
        return hit
    }

    fun lightShader(): Any? {
        if (!shaderAttempted && Build.VERSION.SDK_INT >= 33) {
            shaderAttempted = true
            compiledShader = SharedLiquidGlassMaterialShader.get()
        }
        return compiledShader
    }
}

private object SharedLiquidGlassMaterialShader {
    private var shader: Any? = null
    private var attempted = false

    fun get(): Any? {
        if (!attempted && Build.VERSION.SDK_INT >= 33) {
            attempted = true
            shader = runCatching { android.graphics.RuntimeShader(LiquidGlassMaterialOptics.Shader) as Any }.getOrNull()
        }
        return shader
    }
}

private fun glassMaterialEffect(size: IntSize, inset: Int, density: Float, mode: PlayerMenuMaterialMode,
    outline: Outline, segment: GlassCardSegment, darkInk: Boolean, softSource: Boolean,
    preparedShader: Any?): GlassMaterialEffect {
    if (Build.VERSION.SDK_INT < 31 || mode == PlayerMenuMaterialMode.OFF) return GlassMaterialEffect(null)
    val blur = if (!softSource) runCatching { android.graphics.RenderEffect.createBlurEffect(
        LiquidGlassMaterialOptics.FloatingBlurDp*density, LiquidGlassMaterialOptics.FloatingBlurDp*density,
        android.graphics.Shader.TileMode.CLAMP) }.getOrNull() else null
    if (Build.VERSION.SDK_INT < 33 || mode != PlayerMenuMaterialMode.LIGHT_REFRACTION) return GlassMaterialEffect(blur?.asComposeRenderEffect())
    return runCatching {
        val shader = preparedShader as? android.graphics.RuntimeShader ?: return@runCatching GlassMaterialEffect(blur?.asComposeRenderEffect())
        shader.setFloatUniform("panelSize",size.width.toFloat(),size.height.toFloat())
        shader.setFloatUniform("bufferSize",(size.width+2*inset).toFloat(),(size.height+2*inset).toFloat())
        shader.setFloatUniform("inset",inset.toFloat())
        val round = (outline as? Outline.Rounded)?.roundRect
        val rectangle = (outline as? Outline.Rectangle)?.rect
        val rectangular = rectangle != null && kotlin.math.abs(rectangle.left)<.01f &&
            kotlin.math.abs(rectangle.top)<.01f && kotlin.math.abs(rectangle.right-size.width)<1.01f &&
            kotlin.math.abs(rectangle.bottom-size.height)<1.01f
        // Generic unions/ellipses keep their exact clip/rim and use transmission without a false rectangular lens.
        val circular = round != null && kotlin.math.abs(round.left)<.01f && kotlin.math.abs(round.top)<.01f &&
            kotlin.math.abs(round.right-size.width)<1.01f && kotlin.math.abs(round.bottom-size.height)<1.01f &&
            kotlin.math.abs(round.topLeftCornerRadius.x-round.topLeftCornerRadius.y)<.01f && round.topLeftCornerRadius.x>=0f &&
            kotlin.math.abs(round.topRightCornerRadius.x-round.topRightCornerRadius.y)<.01f && round.topRightCornerRadius.x>=0f &&
            kotlin.math.abs(round.bottomRightCornerRadius.x-round.bottomRightCornerRadius.y)<.01f && round.bottomRightCornerRadius.x>=0f &&
            kotlin.math.abs(round.bottomLeftCornerRadius.x-round.bottomLeftCornerRadius.y)<.01f && round.bottomLeftCornerRadius.x>=0f &&
            round.topLeftCornerRadius.x+round.topRightCornerRadius.x<=size.width+1f &&
            round.bottomLeftCornerRadius.x+round.bottomRightCornerRadius.x<=size.width+1f &&
            round.topLeftCornerRadius.y+round.bottomLeftCornerRadius.y<=size.height+1f &&
            round.topRightCornerRadius.y+round.bottomRightCornerRadius.y<=size.height+1f
        shader.setFloatUniform("radii",round?.topLeftCornerRadius?.x ?: 0f,round?.topRightCornerRadius?.x ?: 0f,
            round?.bottomRightCornerRadius?.x ?: 0f,round?.bottomLeftCornerRadius?.x ?: 0f)
        shader.setFloatUniform("openEdges",if(segment.topRim) 0f else 1f,if(segment.bottomRim) 0f else 1f)
        shader.setFloatUniform("strength",if(circular || rectangular) LiquidGlassMaterialOptics.RefractionDp*density else 0f)
        shader.setFloatUniform("edgeWidth",LiquidGlassMaterialOptics.EdgeDp*density)
        shader.setFloatUniform("darkInk",if(darkInk) 1f else 0f)
        val lens = android.graphics.RenderEffect.createRuntimeShaderEffect(shader,"image")
        GlassMaterialEffect((if(blur != null) android.graphics.RenderEffect.createChainEffect(lens,blur) else lens).asComposeRenderEffect(),true)
    }.getOrElse { GlassMaterialEffect(blur?.asComposeRenderEffect()) }
}

/** A local GPU background node; children never enter the effect or its source capture. */
internal fun Modifier.liquidGlassMaterial(shape: Shape, segment: GlassCardSegment = GlassCardSegment.WHOLE,
    role: com.songguomusic.app.ui.glass.GlassRenderRole = com.songguomusic.app.ui.glass.GlassRenderRole.LEGACY): Modifier = composed {
    if (com.songguomusic.app.ui.glass.LocalGlassConfiguration.current != null)
        return@composed Modifier.demoLiquidGlass(shape, role = role)
    val mode = LocalLiquidGlassMaterialMode.current ?: PlayerMenuMaterialMode.OFF
    val source = LocalGlassBackgroundBackdrop.current
    val view = LocalView.current
    val producerView = source?.ownerView
    val externalDrawSignal = remember(source, producerView, view, mode) { mutableLongStateOf(0L) }
    DisposableEffect(source, producerView, view, mode, externalDrawSignal) {
        // Child RenderNodes can update without rerunning their ancestor's capture draw.
        // Listen only across windows: notifying our own window's draw would create a loop.
        var observed: android.view.ViewTreeObserver? = null
        var serial = 0L
        val listener = android.view.ViewTreeObserver.OnDrawListener {
            serial++
            externalDrawSignal.longValue = serial
        }
        fun unbind() {
            val old = observed
            if (old?.isAlive == true) old.removeOnDrawListener(listener)
            // A View's old observer can merge its listeners into the attached observer.
            val current = producerView?.viewTreeObserver
            if (current !== old && current?.isAlive == true) current.removeOnDrawListener(listener)
            observed = null
        }
        fun bind() {
            unbind()
            if (producerView != null && producerView.isAttachedToWindow && view.isAttachedToWindow &&
                producerView.rootView !== view.rootView) {
                producerView.viewTreeObserver.takeIf { it.isAlive }?.let {
                    it.addOnDrawListener(listener)
                    observed = it
                }
            }
        }
        val attachments = object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) = bind()
            override fun onViewDetachedFromWindow(v: android.view.View) = unbind()
        }
        if (producerView != null && producerView !== view) {
            producerView.addOnAttachStateChangeListener(attachments)
            view.addOnAttachStateChangeListener(attachments)
            bind()
        }
        onDispose {
            producerView?.removeOnAttachStateChangeListener(attachments)
            view.removeOnAttachStateChangeListener(attachments)
            unbind()
        }
    }
    val darkInk = LocalGlassDarkInk.current
    val tint = LocalCoverAmbient.current ?: Color.Transparent
    val reveal = LocalGlassReveal.current
    val layer = rememberGraphicsLayer()
    val outputLayer = rememberGraphicsLayer()
    val lastOutputEffect = remember { arrayOfNulls<RenderEffect>(1) }
    val lastOutputContentSignal = remember { longArrayOf(Long.MIN_VALUE) }
    // Compile lazily once in LIGHT, never during OFF/BASIC or on each Shape invalidation.
    val effectCache = remember { GlassMaterialCache() }
    val recording = remember { DemoGlassCommands() }
    val mappingCache = remember { MenuBackdropMappingCache() }
    val lastRecordedExternalSignal = remember { longArrayOf(Long.MIN_VALUE) }
    val geometryObservation = remember { GlassGeometryObservation() }
    Modifier.observeGlassGeometry(geometryObservation).clip(shape).drawWithCache {
        val outline = shape.createOutline(size,layoutDirection,this)
        val dims = IntSize(ceil(size.width).toInt(),ceil(size.height).toInt())
        val inset = ceil((if(source?.backgroundOnly == true) LiquidGlassMaterialOptics.InlineInsetDp else
            LiquidGlassMaterialOptics.FloatingBlurDp*3f+LiquidGlassMaterialOptics.InlineInsetDp)*density).toInt()
        val buffer = IntSize(dims.width+2*inset,dims.height+2*inset)
        val usable = mode != PlayerMenuMaterialMode.OFF && Build.VERSION.SDK_INT>=31 && source != null
        val backgroundOnly = source?.backgroundOnly == true
        if (!effectCache.matchesAndUpdate(dims, inset, density, mode, segment, darkInk, backgroundOnly, usable, outline)) {
            effectCache.value = if (usable) glassMaterialEffect(dims, inset, density, mode, outline, segment, darkInk,
                backgroundOnly, if (mode == PlayerMenuMaterialMode.LIGHT_REFRACTION) effectCache.lightShader() else null) else GlassMaterialEffect(null)
        }
        val effect = effectCache.value
        layer.renderEffect = effect.effect
        layer.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Auto
        outputLayer.renderEffect = null
        outputLayer.compositingStrategy = if (effect.effect != null)
            androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
        else androidx.compose.ui.graphics.layer.CompositingStrategy.Auto
        val enhanced = mode != PlayerMenuMaterialMode.OFF
        val light = Brush.linearGradient(
            if (enhanced) EnhancedGlassLightColors else BasicGlassLightColors,
            Offset.Zero,
            Offset(size.width, if (segment == GlassCardSegment.WHOLE) size.height else 0f),
        )
        val stroke = .8.dp.toPx()
        val innerInset = 1.4.dp.toPx()
        val inner = shape.createOutline(androidx.compose.ui.geometry.Size(
            (size.width-innerInset*2).coerceAtLeast(0f),
            (size.height-innerInset*2).coerceAtLeast(0f)),layoutDirection,this)
        onDrawWithContent {
            val p = reveal?.invoke() ?: 1f
            val geometry = geometryObservation.basis
            val signal = source?.geometrySignal
            // Referencing a GraphicsLayer alone does not invalidate a different window's display list.
            val contentSignal = source?.contentSignal
            // Observe real source-window draws; this does not schedule a source draw itself.
            val externalSignal = externalDrawSignal.longValue
            val mapping = if(source != null && p.isFinite() && signal != null && contentSignal != null &&
                contentSignal > 0L && externalSignal >= 0L && geometry != null)
                mappingCache.read(source.coordinates, geometryObservation.coordinates,
                    if (effect.effect == null) 0f else inset.toFloat()) else null
            var replayedSource = false
            if(mapping != null && source != null && !source.layer.isReleased) {
                if(effect.effect==null) {
                    if (recording.forget()) layer.record(size = IntSize(1, 1)) { }
                    lastRecordedExternalSignal[0] = Long.MIN_VALUE
                    withTransform({transform(mapping.cachedMatrix())}) {drawLayer(source.layer)}
                    replayedSource = true
                } else {
                    // Retain commands that reference the live producer. Native child
                    // invalidation updates the sampled pixels without rebuilding this
                    // consumer's unchanged filter buffer on each foreground redraw.
                    val sourceLayer = source.layer
                    clipRect(0f, 0f, 0f, 0f) { drawLayer(sourceLayer) }
                    val crossWindow = producerView?.isAttachedToWindow == true && view.isAttachedToWindow &&
                        producerView.rootView !== view.rootView
                    if (!crossWindow) lastRecordedExternalSignal[0] = Long.MIN_VALUE
                    val externalChanged = crossWindow && lastRecordedExternalSignal[0] != externalSignal
                    val liveContentSignal = contentSignal ?: Long.MIN_VALUE
                    val contentChanged = lastOutputContentSignal[0] != liveContentSignal
                    val needsRecord = layer.size != buffer || recording.needsRecording(sourceLayer, buffer, inset, mapping) || externalChanged || contentChanged
                    if (needsRecord) {
                        val retainedMapping = mapping
                        layer.record(size=buffer) {
                            withTransform({transform(retainedMapping.cachedMatrix())}) {drawLayer(sourceLayer)}
                        }
                        recording.recorded(sourceLayer, buffer, inset, mapping)
                        lastRecordedExternalSignal[0] = if (crossWindow) externalSignal else Long.MIN_VALUE
                    }
                    if (needsRecord || outputLayer.size != buffer || lastOutputEffect[0] !== effect.effect) {
                        outputLayer.record(size = buffer) { drawLayer(layer) }
                        lastOutputEffect[0] = effect.effect
                        lastOutputContentSignal[0] = liveContentSignal
                    }
                    withTransform({translate(-inset.toFloat(),-inset.toFloat())}) {drawLayer(outputLayer)}
                    replayedSource = true
                }
            }
            if (!replayedSource) {
                lastRecordedExternalSignal[0] = Long.MIN_VALUE
                lastOutputEffect[0] = null
                lastOutputContentSignal[0] = Long.MIN_VALUE
                if (recording.forget()) {
                    layer.record(size = IntSize(1, 1)) { }
                    outputLayer.record(size = IntSize(1, 1)) { }
                }
            }
            val optical = .70f+.30f*GlassOptics.opticalProgress(p)
            val tintAmount = glassChromaticTintAmount(tint, .022f)
            if(replayedSource && tintAmount > 0f) drawRect(tint.copy(alpha = tint.alpha * tintAmount))
            drawContent()
            clipRect(top=if(segment.topRim) 0f else stroke*2,
                bottom=if(segment.bottomRim) size.height else (size.height-stroke*2).coerceAtLeast(stroke*2)) {
                drawOutline(outline,light,alpha=optical,style=Stroke(stroke))
                if(enhanced) translate(innerInset,innerInset) {
                    drawOutline(inner,Color.White.copy(alpha=.065f*optical),style=Stroke(.45.dp.toPx()))
                }
            }
            if(!segment.topRim || !segment.bottomRim) {
                if(!segment.topRim) {
                    drawLine(light,Offset(0f,0f),Offset(0f,stroke*2),stroke)
                    drawLine(light,Offset(size.width,0f),Offset(size.width,stroke*2),stroke)
                }
                if(!segment.bottomRim) {
                    drawLine(light,Offset(0f,size.height-stroke*2),Offset(0f,size.height),stroke)
                    drawLine(light,Offset(size.width,size.height-stroke*2),Offset(size.width,size.height),stroke)
                }
            }
        }
    }
}
