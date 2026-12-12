package com.songguomusic.app.ui.components

import android.os.Build
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import com.kyant.backdrop.Backdrop
import com.songguomusic.app.ui.glass.*
import kotlin.math.ceil

@Composable
internal fun demoGlassForegroundColor(original: Color, parameters: GlassParameters? =
    LocalGlassConfiguration.current?.effective(LocalGlassComponent.current)): Color =
    if (parameters?.appearance == GlassAppearance.LIGHT) Color(0xFF16191C).copy(alpha = original.alpha) else original

/** Weak pair registry; uncommitted remembers and dormant slots cannot retain Window Views. */
private object DemoExternalDrawSignalPool {
    private val producers = java.util.WeakHashMap<android.view.View,
        java.util.WeakHashMap<android.view.View, java.lang.ref.WeakReference<DemoExternalDrawSignalSlot>>>()

    fun slot(producer: android.view.View, consumer: android.view.View): DemoExternalDrawSignalSlot =
        synchronized(producers) {
            val consumers = producers.getOrPut(producer) { java.util.WeakHashMap() }
            consumers[consumer]?.get() ?: DemoExternalDrawSignalSlot(producer, consumer).also {
                consumers[consumer] = java.lang.ref.WeakReference(it)
            }
        }
}

private class DemoExternalDrawSignalSlot(producer: android.view.View, consumer: android.view.View) {
    private val producerRef = java.lang.ref.WeakReference(producer)
    private val consumerRef = java.lang.ref.WeakReference(consumer)
    val signal = mutableLongStateOf(0L)
    private var references = 0
    private var serial = 0L
    private var observerRef: java.lang.ref.WeakReference<android.view.ViewTreeObserver>? = null
    // These listeners capture only this Slot. The Slot never owns either View strongly.
    private val draw = android.view.ViewTreeObserver.OnDrawListener {
        if (references > 0 && observerRef != null) signal.longValue = ++serial
    }
    private val attach = object : android.view.View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: android.view.View) {
            if (references > 0) bind()
        }
        override fun onViewDetachedFromWindow(v: android.view.View) = unbind()
    }

    private fun mainThread() {
        check(android.os.Looper.myLooper() === android.os.Looper.getMainLooper())
    }

    fun retain() {
        mainThread()
        references++
        if (references != 1) return
        val producer = producerRef.get()
        val consumer = consumerRef.get()
        producer?.addOnAttachStateChangeListener(attach)
        if (consumer !== producer) consumer?.addOnAttachStateChangeListener(attach)
        bind()
    }

    fun release() {
        mainThread()
        check(references > 0)
        references--
        if (references != 0) return
        val producer = producerRef.get()
        val consumer = consumerRef.get()
        producer?.removeOnAttachStateChangeListener(attach)
        if (consumer !== producer) consumer?.removeOnAttachStateChangeListener(attach)
        unbind()
        // Leave only the weak registry value. A deactivated composition may still remember
        // this Slot and later retain it; deleting the pair could create two concurrent slots.
    }

    private fun unbind() {
        mainThread()
        val old = observerRef?.get()
        old?.takeIf { it.isAlive }?.removeOnDrawListener(draw)
        val current = producerRef.get()?.viewTreeObserver
        if (current !== old && current?.isAlive == true) current.removeOnDrawListener(draw)
        observerRef = null
    }

    private fun bind() {
        mainThread()
        unbind()
        val producer = producerRef.get()
        val consumer = consumerRef.get()
        if (references > 0 && producer?.isAttachedToWindow == true && consumer?.isAttachedToWindow == true &&
            producer.rootView !== consumer.rootView) {
            producer.viewTreeObserver.takeIf { it.isAlive }?.let {
                observerRef = java.lang.ref.WeakReference(it)
                it.addOnDrawListener(draw)
            }
        }
    }
}

@Composable
internal fun rememberDemoExternalDrawSignal(source: CoverBackdrop?): State<Long> {
    val consumer = LocalView.current
    val producer = source?.ownerView
    val slot = remember(consumer, producer) {
        producer?.takeIf { it !== consumer }?.let { DemoExternalDrawSignalPool.slot(it, consumer) }
    }
    val noExternalSignal = remember { mutableLongStateOf(0L) }
    DisposableEffect(slot) {
        slot?.retain()
        onDispose { slot?.release() }
    }
    return slot?.signal ?: noExternalSignal
}

/** Internal experiment: only explicit page bodies opt in; all other callers stay full raster. */
internal val LocalDemoGlassRasterScale = staticCompositionLocalOf { 1f }

/** Only an explicitly empty, non-interactive background carrier may rely on AGSL coverage.
 * Default callers retain their original native outline clip, including all foreground. */
internal val LocalDemoGlassBackgroundCoverage = staticCompositionLocalOf { false }

internal val LocalDemoGlassBatchSharedRoleProgram = staticCompositionLocalOf { false }

/** The immutable blur graph does not depend on lens size, shape or motion. */
private data class DemoGlassRegularBlurKey(
    val density: Float,
    val dark: Boolean,
    val blurDp: Float,
    val extraBlurDp: Float,
    val extraBlurMix: Float,
)

private data class DemoGlassGeometryUniformKey(
    val size: Size, val density: Float, val radiusDp: Float, val smoothing: Float,
)

private data class DemoGlassSamplingUniformKey(val size: Size, val insetPx: Int)

private data class DemoGlassProgressiveKey(val size: Size, val insetPx: Int, val density: Float)

/** Only these parameter fields enter this shader; motion and foreground effects stay separate. */
private data class DemoGlassOpticalUniformKey(
    val material: GlassMaterial, val dark: Boolean, val nested: Boolean,
    val refractionDp: Float, val opacity: Float, val tintArgb: Long, val tintAmount: Float,
    val edgeDepthDp: Float, val highlightIntensity: Float, val highlightWidthDp: Float,
    val softGlowDp: Float, val darkOutline: Float, val lightProfile: GlassLightProfile,
    val readabilityInk: GlassReadabilityInk,
    val opticalProfile: DemoGlassOpticalProfile,
    val opticalPass: MiniPlayerOpticalPass,
    val neutralBodyProtection: Boolean,
)

/**
 * Main-thread-confined shared RuntimeShader and immutable blur RenderEffect pool.
 * Eliminates Frame-0 23KB AGSL shader compilation when repeatedly opening/closing menus,
 * dialogs, sheets, or rapidly switching pages. RenderEffect.createRuntimeShaderEffect
 * snapshots uniforms synchronously on the Main thread.
 */
private object SharedDemoGlassProgramPool {
    private val shaders = HashMap<String, Any>(12)
    private val lastUniformOwner = java.util.IdentityHashMap<Any, Any>(12)
    private val regularBlurs = object : LinkedHashMap<DemoGlassRegularBlurKey, android.graphics.RenderEffect>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DemoGlassRegularBlurKey, android.graphics.RenderEffect>?): Boolean =
            size > 24
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun shader(source: String, onCompiled: () -> Unit): android.graphics.RuntimeShader {
        (shaders[source] as? android.graphics.RuntimeShader)?.let { return it }
        onCompiled()
        return android.graphics.RuntimeShader(source).also { shaders[source] = it }
    }

    fun isLastUniformOwner(shader: Any, owner: Any): Boolean = lastUniformOwner[shader] === owner

    fun markUniformOwner(shader: Any, owner: Any) {
        lastUniformOwner[shader] = owner
    }

    fun getRegularBlur(key: DemoGlassRegularBlurKey): android.graphics.RenderEffect? = regularBlurs[key]

    fun putRegularBlur(key: DemoGlassRegularBlurKey, effect: android.graphics.RenderEffect) {
        regularBlurs[key] = effect
    }
}

/** Per-lens role programs; filters snapshot updated uniforms on every key change. */
internal class DemoGlassEffectCache(private val preferBatchRoleProgram: Boolean = false) {
    // Keep one mutable RuntimeShader per real lens. Only code and uniform layout match.
    private var batchRoleProgramUnavailable = false
    private var batchRoleProgramActive = false
    // Bounded diagnostic for the device-compatible verification variant only.
    private val backendStates = if (com.songguomusic.app.BuildConfig.BUILD_TYPE == "benchmark")
        mutableSetOf<Triple<DemoGlassOpticalProfile, GlassRenderRole, Boolean>>() else null
    private fun reportBackend(profile: DemoGlassOpticalProfile, role: GlassRenderRole, ready: Boolean) {
        val states = backendStates ?: return
        if (states.add(Triple(profile, role, ready)))
            android.util.Log.i("SongGlassBackend", "profile=$profile role=$role nativeReady=$ready")
    }
    private var compiled: Any? = null
    private var compiledRole = GlassRenderRole.LEGACY
    private var compiledReadabilityInk = GlassReadabilityInk.NONE
    private var compiledOpticalProfile = DemoGlassOpticalProfile.DEFAULT
    private var compiledOpticalPass = MiniPlayerOpticalPass.COMPOSITE
    private var attempted = false
    var shaderCompilationCount = 0
        private set
    private val programs = DemoGlassRolePrograms<Any> { source ->
        SharedDemoGlassProgramPool.shader(source) { shaderCompilationCount++ }
    }
    var hasOpticalLens = false
        private set
    var hasProgressivePreblur = false
        private set
    var hasRegularPreblur = false
        private set
    private var lastPreparedRegularBlur: android.graphics.RenderEffect? = null
    private var opticalComposite: MiniPlayerOpticalEffect? = null
    private var wasOpticalComposite = false
    private var progressiveCache: DemoProgressiveEffectCache? = null
    private var preparedProgressiveKey: DemoGlassProgressiveKey? = null
    private var hasRawKey = false
    private var rawSize = Size.Zero
    private var rawInsetPx = 0
    private var rawDensity = 0f
    private var rawRadiusDp = 0f
    private var rawSmoothing = 0f
    private var rawParameters: GlassParameters? = null
    private var rawDark = false
    private var rawNested = false
    private var rawLightProfile: GlassLightProfile? = null
    private var rawInk: GlassReadabilityInk? = null
    private var rawOpticalProfile: DemoGlassOpticalProfile? = null
    private var rawPass: MiniPlayerOpticalPass? = null
    private var rawNeutralBodyProtection = false
    private var rawProgressiveEnabled = false
    private var cached: RenderEffect? = null
    private var regularBlurKey: DemoGlassRegularBlurKey? = null
    private var cachedRegularBlur: android.graphics.RenderEffect? = null
    var regularBlurPreparationCount = 0
        private set
    private var geometryUniformKey: DemoGlassGeometryUniformKey? = null
    private var samplingUniformKey: DemoGlassSamplingUniformKey? = null
    private var opticalUniformKey: DemoGlassOpticalUniformKey? = null
    private var uniformProgram: Any? = null
    private var groupBoundsReady = false
    var groupBoundsUniformUploadCount = 0
        private set
    var geometryUniformUploadCount = 0
        private set
    var samplingUniformUploadCount = 0
        private set
    var opticalUniformUploadCount = 0
        private set
    var effectPreparationCount = 0
        private set

    internal fun regularFallbackEffect(): RenderEffect? = runCatching {
        lastPreparedRegularBlur?.asComposeRenderEffect()
    }.getOrNull()

    fun effect(size: Size, insetPx: Int, density: Float, shape: DemoContinuousShape,
        parameters: GlassParameters, dark: Boolean, nested: Boolean = false,
        role: GlassRenderRole = GlassRenderRole.LEGACY,
        readabilityInk: GlassReadabilityInk = GlassReadabilityInk.NONE,
        opticalProfile: DemoGlassOpticalProfile = DemoGlassOpticalProfile.DEFAULT,
        opticalPass: MiniPlayerOpticalPass = MiniPlayerOpticalPass.COMPOSITE,
        neutralBodyProtection: Boolean = false): RenderEffect? {
        if (Build.VERSION.SDK_INT < 31) {
            reportBackend(opticalProfile, role, false)
            return null
        }
        val optical = opticalProfile == DemoGlassOpticalProfile.MINIPLAYER_OPTICAL
        val unified = opticalProfile.usesUnifiedSurface
        if (optical && opticalPass == MiniPlayerOpticalPass.COMPOSITE) {
            wasOpticalComposite = true
            val owner = opticalComposite ?: MiniPlayerOpticalEffect().also { opticalComposite = it }
            val effect = owner.effect(size, insetPx, density, shape, parameters, dark, nested)
            hasOpticalLens = owner.hasOpticalLens
            hasProgressivePreblur = false
            hasRegularPreblur = effect != null
            reportBackend(opticalProfile, role, hasOpticalLens)
            return effect
        }
        if (wasOpticalComposite) {
            // The composite has its own result/flags. Re-enter the ordinary request
            // path before reusing this owner's earlier single-pass graph.
            wasOpticalComposite = false
            hasRawKey = false
            hasOpticalLens = false
            hasProgressivePreblur = false
        }
        val pass = if (optical) opticalPass else MiniPlayerOpticalPass.COMPOSITE
        val nativeReference = opticalProfile == DemoGlassOpticalProfile.MINIPLAYER_PROGRESSIVE || optical || unified
        val programRole = if (nativeReference || role == GlassRenderRole.LIFTED) GlassRenderRole.LEGACY else role
        val lightProfile = glassLightProfile(programRole)
        val ink = opticalProfile.effectiveReadabilityInk(parameters.appearance, parameters.opacity, readabilityInk)
        val progressiveEnabled = opticalProfile.usesProgressiveSampling && Build.VERSION.SDK_INT >= 33
        // Zero-allocation fast path retaining exact raw request equality and same-failure-key fallback behaviour.
        if (hasRawKey && rawSize == size && rawInsetPx == insetPx && rawDensity == density &&
            rawRadiusDp == shape.radiusDp && rawSmoothing == shape.smoothing && rawParameters == parameters &&
            rawDark == dark && rawNested == nested && rawLightProfile == lightProfile && rawInk == ink &&
            rawOpticalProfile == opticalProfile && rawPass == pass &&
            rawNeutralBodyProtection == neutralBodyProtection && rawProgressiveEnabled == progressiveEnabled
        ) return cached
        fun storeRawKey() {
            hasRawKey = true
            rawSize = size
            rawInsetPx = insetPx
            rawDensity = density
            rawRadiusDp = shape.radiusDp
            rawSmoothing = shape.smoothing
            rawParameters = parameters
            rawDark = dark
            rawNested = nested
            rawLightProfile = lightProfile
            rawInk = ink
            rawOpticalProfile = opticalProfile
            rawPass = pass
            rawNeutralBodyProtection = neutralBodyProtection
            rawProgressiveEnabled = progressiveEnabled
        }
        val progressiveKey = if (progressiveEnabled) DemoGlassProgressiveKey(size, insetPx, density) else null
        val geometryKey = DemoGlassGeometryUniformKey(size, density, shape.radiusDp, shape.smoothing)
        val samplingKey = DemoGlassSamplingUniformKey(size, insetPx)
        val opticalKey = DemoGlassOpticalUniformKey(parameters.material, dark, nested,
            parameters.refractionDp, parameters.opacity, parameters.tintArgb, parameters.tintAmount,
            parameters.edgeDepthDp, parameters.highlightIntensity, parameters.highlightWidthDp,
            parameters.softGlowDp, parameters.darkOutline, lightProfile, ink, opticalProfile, pass, neutralBodyProtection)
        val blurKey = if (parameters.material == GlassMaterial.REGULAR && pass.blursBackground)
            DemoGlassRegularBlurKey(density, dark, parameters.blurDp,
                parameters.extraBlurDp, parameters.extraBlurMix) else null
        // A successful lens can ignore changes that do not affect its shader or blur graph.
        // A failed blur preparation has no matching key, so a new raw request still retries.
        if (hasOpticalLens && uniformProgram === compiled && geometryUniformKey == geometryKey && samplingUniformKey == samplingKey &&
            opticalUniformKey == opticalKey && preparedProgressiveKey == progressiveKey &&
            (blurKey == null || regularBlurKey == blurKey)) {
            storeRawKey()
            return cached
        }
        storeRawKey()
        hasOpticalLens = false
        hasProgressivePreblur = false
        val blur = if (pass.blursBackground) regularBlur(parameters, density, dark) else null
        lastPreparedRegularBlur = blur
        hasRegularPreblur = blur != null
        if (Build.VERSION.SDK_INT < 33) return blur?.asComposeRenderEffect().also {
            cached = it
            reportBackend(opticalProfile, role, false)
        }
        if (compiledRole != programRole || compiledReadabilityInk != ink || compiledOpticalProfile != opticalProfile ||
            compiledOpticalPass != pass) {
            compiledRole = programRole
            compiledReadabilityInk = ink
            compiledOpticalProfile = opticalProfile
            compiledOpticalPass = pass
            attempted = false
            compiled = null
        }
        if (!attempted) {
            attempted = true
            val batchRoleProgram = if (preferBatchRoleProgram && !batchRoleProgramUnavailable &&
                opticalProfile == DemoGlassOpticalProfile.DEFAULT &&
                (programRole == GlassRenderRole.LEGACY || programRole == GlassRenderRole.CONTROL)) {
                runCatching {
                    SharedDemoGlassProgramPool.shader(DemoGlassShader.batchActionRoleSource) {
                        shaderCompilationCount++
                    }
                }.getOrElse {
                    batchRoleProgramUnavailable = true
                    null
                }
            } else null
            batchRoleProgramActive = batchRoleProgram != null
            compiled = batchRoleProgram ?: programs.get(programRole, ink, opticalProfile, pass)
        }
        cached = runCatching {
            val shader = compiled as? android.graphics.RuntimeShader ?: return@runCatching blur?.asComposeRenderEffect()
            if (uniformProgram !== shader || !SharedDemoGlassProgramPool.isLastUniformOwner(shader, this)) {
                geometryUniformKey = null
                samplingUniformKey = null
                opticalUniformKey = null
                uniformProgram = shader
                groupBoundsReady = false
                SharedDemoGlassProgramPool.markUniformOwner(shader, this)
            }
            if (geometryUniformKey != geometryKey) {
                val widthDp = size.width / density
                val heightDp = size.height / density
                val geometry = shape.geometry(widthDp, heightDp)
                shader.setFloatUniform("segments", geometry.segments)
                shader.setIntUniform("segmentCount", geometry.count)
                val straightEdges = com.songguomusic.app.ui.glass.DemoGlassStraightEdgeProof.flags(geometry)
                shader.setFloatUniform("straightEdges",
                    if (straightEdges and 1 != 0) 1f else 0f,
                    if (straightEdges and 2 != 0) 1f else 0f)
                val lastSegment = (geometry.count - 1) * 4
                shader.setFloatUniform("lastStraightSegment",
                    geometry.segments[lastSegment], geometry.segments[lastSegment + 1],
                    geometry.segments[lastSegment + 2], geometry.segments[lastSegment + 3])
                val groupBounds = com.songguomusic.app.ui.glass.DemoGlassSegmentBounds.create(geometry)
                shader.setFloatUniform("useGroupBounds", if (groupBounds != null) 1f else 0f)
                if (groupBounds != null) shader.setFloatUniform("segmentGroupBounds", groupBounds)
                groupBoundsReady = groupBounds != null
                groupBoundsUniformUploadCount++
                shader.setFloatUniform("useSegments", 1f)
                val radius = if (shape.radiusDp < 0f) minOf(widthDp, heightDp) / 2f
                    else minOf(shape.radiusDp, minOf(widthDp, heightDp) / 2f)
                shader.setFloatUniform("cornerReach", minOf((1f + shape.smoothing) * radius, maxOf(widthDp, heightDp) / 2f))
                shader.setFloatUniform("size", widthDp, heightDp)
                shader.setFloatUniform("density", density)
                geometryUniformKey = geometryKey
                geometryUniformUploadCount++
            }
            if (samplingUniformKey != samplingKey) {
                shader.setFloatUniform("origin", insetPx.toFloat(), insetPx.toFloat())
                shader.setFloatUniform("bufferSize", size.width + 2 * insetPx, size.height + 2 * insetPx)
                samplingUniformKey = samplingKey
                samplingUniformUploadCount++
            }
            if (opticalUniformKey != opticalKey) {
                if (optical || unified) {
                    shader.setFloatUniform("opacity", parameters.opacity)
                    shader.setFloatUniform("edgeDepth", parameters.edgeDepthDp.coerceAtLeast(.001f))
                    if (pass == MiniPlayerOpticalPass.RAW_RIM || unified) {
                        shader.setFloatUniform("refraction", parameters.refractionDp)
                        shader.setFloatUniform("dark", if (dark) 1f else 0f)
                        shader.setFloatUniform("highlightIntensity", parameters.highlightIntensity)
                        shader.setFloatUniform("highlightWidth", parameters.highlightWidthDp)
                        shader.setFloatUniform("softGlow", parameters.softGlowDp.coerceAtLeast(.001f))
                        shader.setFloatUniform("darkOutline", parameters.darkOutline)
                    }
                } else {
                    if (batchRoleProgramActive) {
                        if (programRole == GlassRenderRole.CONTROL) {
                            shader.setFloatUniform("batchHighlightGains", .96f, .7872f, .82f, .328f)
                            shader.setFloatUniform("batchOutlineGains", .432f, .54f)
                        } else {
                            shader.setFloatUniform("batchHighlightGains", 1f, .82f, 1f, .40f)
                            shader.setFloatUniform("batchOutlineGains", .48f, .60f)
                        }
                    }
                    shader.setFloatUniform("bodySoftening", if (neutralBodyProtection) 1f else 0f)
                    shader.setFloatUniform("refraction", parameters.refractionDp)
                    shader.setFloatUniform("regular", if (parameters.material == GlassMaterial.REGULAR) 1f else 0f)
                    shader.setFloatUniform("dark", if (dark) 1f else 0f)
                    shader.setFloatUniform("opacity", parameters.opacity)
                    val tint = Color(parameters.tintArgb)
                    shader.setFloatUniform("tintEnabled", glassChromaticTintAmount(tint, parameters.tintAmount) * tint.alpha)
                    shader.setFloatUniform("tint", tint.red, tint.green, tint.blue)
                    shader.setFloatUniform("edgeDepth", parameters.edgeDepthDp.coerceAtLeast(.001f))
                    shader.setFloatUniform("highlightIntensity", parameters.highlightIntensity)
                    shader.setFloatUniform("highlightWidth", parameters.highlightWidthDp)
                    shader.setFloatUniform("softGlow", parameters.softGlowDp.coerceAtLeast(.001f))
                    shader.setFloatUniform("darkOutline", parameters.darkOutline)
                }
                opticalUniformKey = opticalKey
                opticalUniformUploadCount++
            }
            val lens = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "background")
            // Filter the same mapped background before the regular graph and lens.
            // Its masks only remap phase; they never rescale or replace source pixels.
            val progressive = if (progressiveKey != null) {
                val owner = progressiveCache ?: DemoProgressiveEffectCache(
                    DemoProgressiveDomain.MINIPLAYER_REFERENCE).also { progressiveCache = it }
                owner.nativeEffect(size, insetPx, density, parameters, topEnabled = false, bottomEnabled = true)
            } else null
            val prefilter = if (progressive == null) blur else if (blur == null) progressive
                else android.graphics.RenderEffect.createChainEffect(blur, progressive)
            val effect = (if (prefilter == null) lens else android.graphics.RenderEffect.createChainEffect(lens, prefilter))
                .asComposeRenderEffect()
            effectPreparationCount++
            hasOpticalLens = true
            hasProgressivePreblur = progressive != null
            preparedProgressiveKey = progressiveKey
            effect
        }.getOrElse {
            // A setter or filter failure may leave only part of the program updated.
            // The next changed request must upload all groups before using that program.
            geometryUniformKey = null
            samplingUniformKey = null
            opticalUniformKey = null
            hasOpticalLens = false
            hasProgressivePreblur = false
            preparedProgressiveKey = null
            groupBoundsReady = false
            if (batchRoleProgramActive) {
                batchRoleProgramActive = false
                batchRoleProgramUnavailable = true
                hasRawKey = false
                attempted = false
                compiled = null
                return effect(size, insetPx, density, shape, parameters, dark, nested, role,
                    readabilityInk, opticalProfile, opticalPass, neutralBodyProtection)
            }
            blur?.asComposeRenderEffect()
        }
        reportBackend(opticalProfile, role, hasOpticalLens)
        return cached
    }

    private fun regularBlur(parameters: GlassParameters, density: Float,
        dark: Boolean): android.graphics.RenderEffect? {
        if (parameters.material != GlassMaterial.REGULAR) return null
        val next = DemoGlassRegularBlurKey(density, dark, parameters.blurDp,
            parameters.extraBlurDp, parameters.extraBlurMix)
        if (regularBlurKey == next) return cachedRegularBlur
        SharedDemoGlassProgramPool.getRegularBlur(next)?.let { shared ->
            regularBlurKey = next
            cachedRegularBlur = shared
            return shared
        }
        regularBlurPreparationCount++
        val prepared = runCatching { demoRegularBlur(parameters, density, dark) }
        // A valid null graph (zero blur) is cached. A vendor/allocation failure is not:
        // the next full lens-key change still retries as it did before this cache.
        if (prepared.isSuccess) {
            regularBlurKey = next
            val built = prepared.getOrNull()
            cachedRegularBlur = built
            if (built != null) SharedDemoGlassProgramPool.putRegularBlur(next, built)
        }
        return prepared.getOrNull()
    }
}

@Suppress("UNUSED_PARAMETER")
private fun demoRegularBlur(parameters: GlassParameters, density: Float, dark: Boolean): android.graphics.RenderEffect? {
    if (Build.VERSION.SDK_INT < 31 || parameters.material != GlassMaterial.REGULAR) return null
    fun blur(sigma: Float): android.graphics.RenderEffect? = if (sigma <= 0f) null else
        android.graphics.RenderEffect.createBlurEffect(sigma * density, sigma * density, android.graphics.Shader.TileMode.CLAMP)
    val frost = blur(parameters.blurDp)
    if (parameters.extraBlurMix <= 0f || parameters.extraBlurDp <= 0f) return frost
    val fill = blur(parameters.extraBlurDp) ?: return frost
    val baseline = frost ?: android.graphics.RenderEffect.createOffsetEffect(0f, 0f)
    // Mix premultiplied RGBA with weights summing to one. DARKEN/LIGHTEN
    // changed a constant backdrop's brightness instead of only softening detail.
    val (baseWeight, fillWeight) = demoGlassBlurWeights(parameters.extraBlurMix)
    fun weighted(effect: android.graphics.RenderEffect, amount: Float): android.graphics.RenderEffect {
        val matrix = android.graphics.ColorMatrix().apply { setScale(1f, 1f, 1f, amount) }
        return android.graphics.RenderEffect.createColorFilterEffect(
            android.graphics.ColorMatrixColorFilter(matrix), effect)
    }
    return android.graphics.RenderEffect.createBlendModeEffect(weighted(baseline, baseWeight),
        weighted(fill, fillWeight), android.graphics.BlendMode.PLUS)
}

/** Foreground is drawn after the local GPU backdrop. The source is a sibling, never this lens. */
internal fun Modifier.demoLiquidGlass(shape: Shape, parameters: GlassParameters? = null,
    nested: Boolean = false, commands: DemoGlassCommands? = null,
    role: GlassRenderRole = GlassRenderRole.LEGACY,
    readabilityInk: GlassReadabilityInk = GlassReadabilityInk.NONE,
    opticalProfile: DemoGlassOpticalProfile = DemoGlassOpticalProfile.DEFAULT,
    readingSurface: Boolean = false,
    readingSurfaceBlurDp: Float = 7f,
    preserveBackdropColor: Boolean = false): Modifier = composed {
    val requested = parameters ?: (if (LocalPlaybackGlassOptics.current) playbackGlassParameters() else null)
        ?: LocalGlassConfiguration.current?.effective(LocalGlassComponent.current) ?: GlassParameters()
    val component = LocalGlassComponent.current
    val neutralBodyProtection = !preserveBackdropColor && Build.VERSION.SDK_INT >= 33 &&
        SharedGlassSurfacePolicy.applies(component, nested, opticalProfile, Build.VERSION.SDK_INT)
    val p = remember(requested, component, role, nested, opticalProfile, readingSurface, readingSurfaceBlurDp) {
        val projected = SharedGlassSurfacePolicy.project(requested, component, role, nested, opticalProfile, Build.VERSION.SDK_INT)
        if (readingSurface && projected.material == GlassMaterial.REGULAR && projected.blurDp < readingSurfaceBlurDp) {
            projected.copy(blurDp = readingSurfaceBlurDp)
        } else projected
    }
    val source = LocalGlassBackgroundBackdrop.current
    val reveal = LocalGlassReveal.current
    val requestedRasterScale = LocalDemoGlassRasterScale.current
    val backgroundCoverageOnly = LocalDemoGlassBackgroundCoverage.current
    val currentDensity = androidx.compose.ui.platform.LocalDensity.current.density
    // On high-DPI screens (>= 2.75x, e.g. 1440p), half-res optical rasterization cuts blur+AGSL
    // fragment count 2.25x vs 0.75x (4x vs 1.0x) while keeping foreground glyphs at 100% native res.
    val reducedRasterScale = when {
        requestedRasterScale == .5f && (backgroundCoverageOnly || currentDensity >= 2.75f) -> .5f
        requestedRasterScale == .5f -> .75f
        requestedRasterScale == .75f -> .75f
        else -> 1f
    }
    // Normal pager/navigation bodies have no modal reveal. Do not extend a page opt-in
    // through Dialog composition locals or the existing same-Window child overlay host.
    val pageRasterAllowed = reveal == null && LocalGlassPanelMotion.current == null &&
        LocalModalSheetBackWindow.current == null
    // Keep the original modifier clip for default/legacy/non-page/no-source callers.
    // Only this explicit empty-carrier experiment can defer its outline to the draw.
    val backgroundCoverageCandidate = backgroundCoverageOnly &&
        Build.VERSION.SDK_INT >= 33 && reducedRasterScale != 1f && pageRasterAllowed && source != null
    val transformObserver = LocalGlassTransformObserver.current
    val externalDrawSignal = rememberDemoExternalDrawSignal(source)
    val isDark = when (p.appearance) {
        GlassAppearance.DARK -> true
        GlassAppearance.LIGHT -> false
        GlassAppearance.AUTO -> !LocalGlassDarkInk.current
    }
    val lensShape = if (shape is DemoContinuousShape) shape else
        remember(p.cornerRadiusDp, p.cornerSmoothing) { DemoContinuousShape(p.cornerRadiusDp, p.cornerSmoothing) }
    val layer = rememberGraphicsLayer()
    // Two-layer post-effect cache: HWUI caches layer's post-RenderEffect output inside outputLayer's
    // persistent Offscreen SkSurface (renderEffect = null), avoiding per-frame blur + AGSL re-execution.
    val outputLayer = rememberGraphicsLayer()
    val lastOutputEffect = remember { arrayOfNulls<RenderEffect>(1) }
    val lastOutputContentSignal = remember { longArrayOf(Long.MIN_VALUE) }
    val defaultRecording = remember { DemoGlassCommands() }
    val recording = commands ?: defaultRecording
    val sourceFootprint = remember { Path() }
    val retainedFootprintBits = remember { IntArray(8) }
    val retainedFootprintReady = remember { booleanArrayOf(false) }
    val preferBatchRoleProgram = LocalDemoGlassBatchSharedRoleProgram.current && requestedRasterScale == 1f
    val cache = remember(preferBatchRoleProgram) { DemoGlassEffectCache(preferBatchRoleProgram) }
    val consumerView = LocalView.current
    val lastRecordedExternalSignal = remember { longArrayOf(Long.MIN_VALUE) }
    val mappingCache = remember { MenuBackdropMappingCache() }
    val geometryObservation = remember { GlassGeometryObservation() }
    Modifier.observeGlassGeometry(geometryObservation)
        .then(if (backgroundCoverageCandidate) Modifier else Modifier.clip(lensShape)).drawWithCache {
        // Sequential progressive + regular filters need support for both kernels.
        // Only this API33+ empty Mini background profile receives the extra margin.
        val progressiveMarginDp = if (Build.VERSION.SDK_INT >= 33 &&
            opticalProfile.usesProgressiveSampling)
            3f * MiniPlayerProgressiveMaterial.MaxBlurDp else 0f
        val originalInsetPx = (demoGlassSamplingInsetDp(p) + progressiveMarginDp) * density
        val originalInset = ceil(originalInsetPx).toInt()
        val originalBuffer = IntSize(ceil(size.width).toInt() + 2 * originalInset,
            ceil(size.height).toInt() + 2 * originalInset)
        val reducedSize = Size(size.width * reducedRasterScale, size.height * reducedRasterScale)
        val reducedInset = ceil(originalInset * reducedRasterScale).toInt()
        val reducedBuffer = IntSize(ceil(reducedSize.width).toInt() + 2 * reducedInset,
            ceil(reducedSize.height).toInt() + 2 * reducedInset)
        // Preserve the prior .75 qualification domain: .5 only changes an already
        // eligible carrier's optical raster, not which larger geometries are admitted.
        val referenceInset = ceil(originalInset * .75f).toInt()
        val referenceBuffer = IntSize(ceil(size.width * .75f).toInt() + 2 * referenceInset,
            ceil(size.height * .75f).toInt() + 2 * referenceInset)
        val reducedAllowed = Build.VERSION.SDK_INT >= 33 && reducedRasterScale != 1f &&
            pageRasterAllowed && source != null &&
            density.isFinite() && density > 0f && size.width.isFinite() && size.height.isFinite() &&
            size.width > 0f && size.height > 0f && size.width <= 4096f && size.height <= 4096f &&
            originalInsetPx.isFinite() && originalInset in 0..4096 &&
            reducedSize.width.isFinite() && reducedSize.height.isFinite() &&
            reducedSize.width > 0f && reducedSize.height > 0f &&
            (density * .75f).isFinite() && density * .75f > 0f &&
            (density * reducedRasterScale).isFinite() && density * reducedRasterScale > 0f &&
            originalBuffer.width > 0 && originalBuffer.height > 0 &&
            referenceBuffer.width in 1..4096 && referenceBuffer.height in 1..4096 &&
            referenceBuffer.width.toLong() * referenceBuffer.height.toLong() * 4L <= 20L * 1024L * 1024L &&
            reducedBuffer.width in 1..4096 && reducedBuffer.height in 1..4096 &&
            reducedBuffer.width.toLong() * reducedBuffer.height.toLong() * 4L <= 20L * 1024L * 1024L
        fun liveReducedAllowed(): Boolean {
            val producer = source?.ownerView
            return reducedAllowed && p.opacity > 0f && source?.layer?.isReleased == false &&
                producer?.isAttachedToWindow == true && consumerView.isAttachedToWindow &&
                producer.rootView === consumerView.rootView
        }
        var rasterScale = 1f
        var inset = originalInset
        var buffer = originalBuffer
        var preparedPreferredScale = Float.NaN
        fun prepareRaster(preferredScale: Float) {
            preparedPreferredScale = preferredScale
            var effect = if (source != null) cache.effect(
                if (preferredScale != 1f) reducedSize else size,
                if (preferredScale != 1f) reducedInset else originalInset,
                density * preferredScale, lensShape, p, isDark, nested, role, readabilityInk, opticalProfile,
                neutralBodyProtection = neutralBodyProtection) else null
            rasterScale = if (preferredScale != 1f && effect != null && cache.hasOpticalLens) preferredScale else 1f
            if (preferredScale != rasterScale) {
                effect = if (source != null) cache.effect(size, originalInset, density,
                    lensShape, p, isDark, nested, role, readabilityInk, opticalProfile,
                    neutralBodyProtection = neutralBodyProtection) else null
            }
            inset = if (rasterScale != 1f) reducedInset else originalInset
            buffer = if (rasterScale != 1f) reducedBuffer else originalBuffer
            layer.renderEffect = effect
            layer.alpha = 1f
            layer.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Auto
            val usePostCache = rasterScale != 1f || effect != null
            outputLayer.renderEffect = null
            outputLayer.compositingStrategy = if (usePostCache)
                androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
                else androidx.compose.ui.graphics.layer.CompositingStrategy.Auto
            outputLayer.alpha = if (cache.hasOpticalLens) 1f else p.opacity
        }
        prepareRaster(if (liveReducedAllowed()) reducedRasterScale else 1f)
        // Missing/outside source pixels remain transparent; never invent a grey carrier.
        val stable = Color.Transparent
        val outline = lensShape.createOutline(size, layoutDirection, this)
        val backgroundFallbackPath = if (backgroundCoverageCandidate) when (outline) {
            is Outline.Generic -> outline.path
            is Outline.Rounded -> Path().apply { addRoundRect(outline.roundRect) }
            is Outline.Rectangle -> Path().apply { addRect(outline.rect) }
        } else null
        onDrawWithContent {
            // Parent RenderNode transforms can change without invalidating this child's draw.
            // Observe the same surface progress before reading its live affine basis.
            val opticalProgress = reveal?.invoke() ?: 1f
            transformObserver?.invoke()
            // These states invalidate the consumer when real scrolling/artwork/background pixels change.
            val sourceSignal = source?.contentSignal
            val externalSignal = externalDrawSignal.value
            val sourceGeometry = source?.geometrySignal
            val consumerSignal = geometryObservation.basis
            val liveMapping = mappingCache.read(source?.coordinates, geometryObservation.coordinates, originalInset.toFloat())
            val mapping = if (sourceSignal != null && externalSignal >= 0 && sourceGeometry != null &&
                consumerSignal != null) liveMapping else null
            val preferredScale = if (mapping != null && liveReducedAllowed()) reducedRasterScale else 1f
            // A failed reduced request stays on full raster until a real request/cache
            // invalidation changes; never retry a failed full/reduced pair every frame.
            if (preparedPreferredScale != preferredScale) prepareRaster(preferredScale)
            // Only the empty background follows the original surface owner. Foreground alpha,
            // gestures, shader parameters and the resting material remain unchanged.
            val usePostCache = rasterScale != 1f || layer.renderEffect != null
            val targetAlpha = (if (cache.hasOpticalLens) 1f else p.opacity) *
                GlassOptics.materialPresence(opticalProgress)
            if (usePostCache) {
                layer.alpha = 1f
                outputLayer.alpha = targetAlpha
            } else {
                layer.alpha = targetAlpha
            }
            // Successful normal-page optics already include their signed-field coverage.
            // Failed/invalid/cross-Window draws keep the same full-size native Path AA clip.
            // The opt-in carrier has no children; this is not a foreground clipping API.
            val shaderOwnsBackgroundOutline = backgroundCoverageCandidate && mapping != null &&
                liveReducedAllowed() && rasterScale != 1f && cache.hasOpticalLens &&
                layer.renderEffect != null
            val clipBackgroundFallback = backgroundCoverageCandidate && !shaderOwnsBackgroundOutline
            val fallbackCanvas = drawContext.canvas
            if (clipBackgroundFallback) fallbackCanvas.save()
            try {
                if (clipBackgroundFallback) fallbackCanvas.clipPath(checkNotNull(backgroundFallbackPath), ClipOp.Intersect)
                if (p.opacity > 0f && mapping != null && source != null && !source.layer.isReleased) {
                    val sourceLayer = source.layer
                    val sourceBackdrop: Backdrop = source
                    // A cached parent may survive when only its child's display list is discarded.
                    // The public draw path rebuilds that child; an empty clip adds no visible sample.
                    clipRect(0f, 0f, 0f, 0f) {
                        with(sourceBackdrop) {
                            drawBackdrop(density = this@clipRect, coordinates = null, layerBlock = null)
                        }
                    }
                    val producerView = source.ownerView
                    val crossWindow = producerView?.isAttachedToWindow == true && consumerView.isAttachedToWindow &&
                        producerView.rootView !== consumerView.rootView
                    if (!crossWindow) lastRecordedExternalSignal[0] = Long.MIN_VALUE
                    val changedExternalDraw = crossWindow && lastRecordedExternalSignal[0] != externalSignal
                    val liveContentSignal = sourceSignal ?: Long.MIN_VALUE
                    val contentChanged = usePostCache && lastOutputContentSignal[0] != liveContentSignal
                    val needsRecord = layer.size != buffer || recording.needsRecording(sourceLayer, buffer, inset, mapping, stable, rasterScale) || changedExternalDraw || contentChanged
                    if (needsRecord) {
                        // GraphicsLayer retains and replays this block if Android discards its display
                        // list. Capture only the live child and this mapping, never the current draw scope.
                        val recordedRasterScale = rasterScale
                        val marginDelta = inset - originalInset * recordedRasterScale
                        // Cover the actual ceil-sized raster, including both fractional margin
                        // strips, while the original geometric Difference clip preserves alpha holes.
                        val washTopLeft = if (recordedRasterScale == 1f) Offset.Zero
                            else Offset(-marginDelta / recordedRasterScale, -marginDelta / recordedRasterScale)
                        val washSize = Size(buffer.width / recordedRasterScale, buffer.height / recordedRasterScale)
                        layer.record(size = buffer) {
                            val reduced = recordedRasterScale != 1f
                            if (reduced) drawContext.canvas.save()
                            try {
                                if (reduced) {
                                    drawContext.canvas.translate(marginDelta, marginDelta)
                                    drawContext.canvas.scale(recordedRasterScale, recordedRasterScale)
                                }
                            // A travelling lens can request pixels beyond the recorded page. DECAL
                            // leaves those pixels transparent; the material's straight-colour transfer
                            // would otherwise turn them into an opaque black lip. Real page pixels
                            // remain untouched, including any intentional alpha inside the page.
                            // Only the geometric area outside its mapped viewport receives the wash.
                            // Skip inverse footprint clipPath when the outside wash is transparent.
                            if (stable.alpha > 0f) {
                            val topLeft = mapping.map(Offset.Zero)
                            val topRight = mapping.map(Offset(sourceLayer.size.width.toFloat(), 0f))
                            val bottomRight = mapping.map(Offset(sourceLayer.size.width.toFloat(), sourceLayer.size.height.toFloat()))
                            val bottomLeft = mapping.map(Offset(0f, sourceLayer.size.height.toFloat()))
                            val finiteFootprint = topLeft.x.isFinite() && topLeft.y.isFinite() &&
                                topRight.x.isFinite() && topRight.y.isFinite() &&
                                bottomRight.x.isFinite() && bottomRight.y.isFinite() &&
                                bottomLeft.x.isFinite() && bottomLeft.y.isFinite()
                            val sameFootprint = finiteFootprint && retainedFootprintReady[0] &&
                                retainedFootprintBits[0] == topLeft.x.toRawBits() &&
                                retainedFootprintBits[1] == topLeft.y.toRawBits() &&
                                retainedFootprintBits[2] == topRight.x.toRawBits() &&
                                retainedFootprintBits[3] == topRight.y.toRawBits() &&
                                retainedFootprintBits[4] == bottomRight.x.toRawBits() &&
                                retainedFootprintBits[5] == bottomRight.y.toRawBits() &&
                                retainedFootprintBits[6] == bottomLeft.x.toRawBits() &&
                                retainedFootprintBits[7] == bottomLeft.y.toRawBits()
                            if (!sameFootprint) {
                                sourceFootprint.reset()
                                sourceFootprint.moveTo(topLeft.x, topLeft.y)
                                sourceFootprint.lineTo(topRight.x, topRight.y)
                                sourceFootprint.lineTo(bottomRight.x, bottomRight.y)
                                sourceFootprint.lineTo(bottomLeft.x, bottomLeft.y)
                                sourceFootprint.close()
                                retainedFootprintReady[0] = finiteFootprint
                                if (finiteFootprint) {
                                    retainedFootprintBits[0] = topLeft.x.toRawBits()
                                    retainedFootprintBits[1] = topLeft.y.toRawBits()
                                    retainedFootprintBits[2] = topRight.x.toRawBits()
                                    retainedFootprintBits[3] = topRight.y.toRawBits()
                                    retainedFootprintBits[4] = bottomRight.x.toRawBits()
                                    retainedFootprintBits[5] = bottomRight.y.toRawBits()
                                    retainedFootprintBits[6] = bottomLeft.x.toRawBits()
                                    retainedFootprintBits[7] = bottomLeft.y.toRawBits()
                                }
                            }
                            val rectangleWidth = topRight.x - topLeft.x
                            val rectangleHeight = bottomLeft.y - topLeft.y
                            val integerAxisAlignedRectangle =
                                topLeft.x.isFinite() && topLeft.y.isFinite() &&
                                topRight.x.isFinite() && topRight.y.isFinite() &&
                                bottomRight.x.isFinite() && bottomRight.y.isFinite() &&
                                bottomLeft.x.isFinite() && bottomLeft.y.isFinite() &&
                                rectangleWidth.isFinite() && rectangleHeight.isFinite() &&
                                rectangleWidth > 0f && rectangleHeight > 0f &&
                                topLeft.x == bottomLeft.x && topRight.x == bottomRight.x &&
                                topLeft.y == topRight.y && bottomLeft.y == bottomRight.y &&
                                topLeft.x % 1f == 0f && topLeft.y % 1f == 0f &&
                                topRight.x % 1f == 0f && bottomLeft.y % 1f == 0f
                            if (integerAxisAlignedRectangle) {
                                clipRect(topLeft.x, topLeft.y, topRight.x, bottomLeft.y,
                                    clipOp = ClipOp.Difference) {
                                    drawRect(stable, topLeft = washTopLeft, size = washSize)
                                }
                            } else {
                                clipPath(sourceFootprint, clipOp = ClipOp.Difference) {
                                    drawRect(stable, topLeft = washTopLeft, size = washSize)
                                }
                            }
                            }
                            withTransform({ transform(mapping.cachedMatrix()) }) {
                                with(sourceBackdrop) {
                                    drawBackdrop(density = this@withTransform, coordinates = null, layerBlock = null)
                                }
                            }
                            } finally {
                                if (reduced) drawContext.canvas.restore()
                            }
                        }
                        recording.recorded(sourceLayer, buffer, inset, mapping, stable, recordedRasterScale)
                        lastRecordedExternalSignal[0] = if (crossWindow) externalSignal else Long.MIN_VALUE
                    }
                    if (usePostCache && (needsRecord || outputLayer.size != buffer || lastOutputEffect[0] !== layer.renderEffect)) {
                        outputLayer.record(size = buffer) { drawLayer(layer) }
                        lastOutputEffect[0] = layer.renderEffect
                        lastOutputContentSignal[0] = liveContentSignal
                    }
                    val drawTarget = if (usePostCache) outputLayer else layer
                    if (rasterScale == 1f) {
                        withTransform({ translate(-inset.toFloat(), -inset.toFloat()) }) { drawLayer(drawTarget) }
                    } else {
                        withTransform({
                            translate(-inset / rasterScale, -inset / rasterScale)
                            scale(1f / rasterScale, 1f / rasterScale, pivot = Offset.Zero)
                        }) { drawLayer(drawTarget) }
                    }
                    if (!cache.hasOpticalLens) {
                        // API 31–32 keep GPU blur; API 26–30 use the live unfiltered source.
                        drawOutline(outline, Color.White.copy(alpha = (.3f * p.highlightIntensity * p.opacity).coerceIn(0f, 1f)),
                            style = Stroke((p.highlightWidthDp * density).coerceAtLeast(.1f)))
                    }
                } else if (p.opacity > 0f) {
                    lastRecordedExternalSignal[0] = Long.MIN_VALUE
                    lastOutputEffect[0] = null
                    lastOutputContentSignal[0] = Long.MIN_VALUE
                    if (recording.forget()) {
                        layer.record(size = buffer) { }
                        outputLayer.record(size = IntSize(1, 1)) { }
                    }
                    // No captured source: no body or manufactured rim is painted.
                } else {
                    lastRecordedExternalSignal[0] = Long.MIN_VALUE
                    lastOutputEffect[0] = null
                    lastOutputContentSignal[0] = Long.MIN_VALUE
                    if (recording.forget()) {
                        layer.record(size = buffer) { }
                        outputLayer.record(size = IntSize(1, 1)) { }
                    }
                }
                drawContent()
            } finally {
                if (clipBackgroundFallback) fallbackCanvas.restore()
            }
        }
    }
}

