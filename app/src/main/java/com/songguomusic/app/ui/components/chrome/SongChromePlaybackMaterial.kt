package com.songguomusic.app.ui.components.chrome

import android.os.Build
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.BackdropEffectScope
import com.songguomusic.app.ui.components.AccountCardFusion
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.GlassGeometryObservation
import com.songguomusic.app.ui.components.observeGlassGeometry
import com.songguomusic.app.ui.components.LocalGlassTransformObserver
import com.songguomusic.app.ui.components.MenuBackdropAffine
import com.songguomusic.app.ui.components.MenuBackdropBasis
import com.songguomusic.app.ui.components.MenuBackdropMappingCache
import com.songguomusic.app.ui.components.rememberDemoExternalDrawSignal

internal enum class SongChromeQuality { Balanced, High, Efficient }

internal fun chromeSmoothPhase(progress: Float, start: Float = 0f, end: Float = 1f): Float {
    val p = ((progress - start) / (end - start)).coerceIn(0f, 1f)
    return p * p * (3f - 2f * p)
}

internal interface ChromeReadySource {
    fun isReady(coordinates: LayoutCoordinates?): Boolean

    fun drawWhenReady(coordinates: LayoutCoordinates?, draw: () -> Unit) {
        if (isReady(coordinates)) draw()
    }
}

private class ChromeMappedSource(
    private val source: CoverBackdrop,
    private val external: State<Long>,
    private val observeTransform: (() -> Unit)?,
    private val clock: ChromeSceneClock?,
    private val sceneRevision: State<Long>?,
    private val archiveRimSampling: RootArchiveSelectedRim? = null,
    reuseReadyMapping: Boolean = false,
) : Backdrop, ChromeReadySource, ChromeBackdropRecordingCache {
    /** Lives only inside one synchronous eligibility check and drawContent call. */
    private class DrawMapping {
        var affine: MenuBackdropAffine? = null
        var producer: LayoutCoordinates? = null
        var consumer: LayoutCoordinates? = null
        var geometry: MenuBackdropBasis? = null
        var record = 0L
        var externalDraw = 0L
        var revision: Long? = null
        var buffer = IntSize.Zero
        var producerSize = IntSize.Zero
        var consumerSize = IntSize.Zero
    }

    private val drawMapping = if (reuseReadyMapping) DrawMapping() else null
    private val mapping = MenuBackdropMappingCache()
    private val consumerSources = mutableMapOf<ArchiveRimConsumer, Backdrop>()

    fun forArchiveRimConsumer(role: ArchiveRimConsumer): Backdrop =
        if (archiveRimSampling == null) this else consumerSources.getOrPut(role) {
            object : Backdrop, ChromeReadySource, ChromeBackdropRecordingCache {
                override val isCoordinatesDependent: Boolean = true
                override fun isReady(coordinates: LayoutCoordinates?): Boolean = this@ChromeMappedSource.isReady(coordinates)

                override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?,
                    layerBlock: (GraphicsLayerScope.() -> Unit)?) {
                    with(this@ChromeMappedSource) { drawMapped(density, coordinates, role) }
                }

                override fun DrawScope.canReuseRecordedBackdrop(
                    state: ChromeBackdropRecordingState,
                    coordinates: LayoutCoordinates?,
                    bufferSize: IntSize,
                    opticalScale: Float,
                    contentSize: Size,
                    apronPadding: Float,
                ): Boolean = with(this@ChromeMappedSource) {
                    canReuseMapped(state, coordinates, bufferSize, opticalScale, contentSize, apronPadding, role)
                }
            }
        }

    private var seenRecord = Long.MIN_VALUE
    private var seenMotion = Long.MIN_VALUE
    override val isCoordinatesDependent = true
    override fun isReady(coordinates: LayoutCoordinates?): Boolean = readyMapping(coordinates) != null

    override fun drawWhenReady(coordinates: LayoutCoordinates?, draw: () -> Unit) {
        val prepared = drawMapping
        if (prepared == null || prepared.affine != null) {
            if (isReady(coordinates)) draw()
            return
        }
        try {
            if (readyMapping(coordinates, prepare = true) != null) draw()
        } finally {
            prepared.affine = null
            prepared.producer = null
            prepared.consumer = null
            prepared.geometry = null
        }
    }

    private fun readyMapping(
        coordinates: LayoutCoordinates?,
        prepare: Boolean = false,
        sample: Boolean = false,
    ): MenuBackdropAffine? {
        observeTransform?.invoke()
        val externalDraw = external.value
        val revision = sceneRevision?.value
        val record = source.contentSignal
        val geometry = source.geometrySignal
        if (record <= 0 || geometry == null || source.layer.isReleased) return null
        val buffer = source.layer.size
        if (buffer.width <= 0 || buffer.height <= 0) return null

        val producer = source.coordinates
        val prepared = drawMapping
        val preparedAffine = if (sample) prepared?.affine else null
        if (preparedAffine != null && producer != null && producer.isAttached &&
            coordinates != null && coordinates.isAttached && prepared != null &&
            prepared.producer === producer && prepared.consumer === coordinates &&
            prepared.record == record && prepared.externalDraw == externalDraw && prepared.revision == revision &&
            prepared.geometry == geometry && prepared.buffer == buffer &&
            prepared.producerSize == producer.size && prepared.consumerSize == coordinates.size) {
            return preparedAffine
        }

        val affine = mapping.read(producer, coordinates, 0f)
        if (prepare && affine != null && prepared != null && producer != null && coordinates != null) {
            prepared.producer = producer
            prepared.consumer = coordinates
            prepared.record = record
            prepared.externalDraw = externalDraw
            prepared.revision = revision
            prepared.geometry = geometry
            prepared.buffer = buffer
            prepared.producerSize = producer.size
            prepared.consumerSize = coordinates.size
            prepared.affine = affine
        }
        return affine
    }
    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?) = drawMapped(density, coordinates, null)

    override fun DrawScope.canReuseRecordedBackdrop(
        state: ChromeBackdropRecordingState,
        coordinates: LayoutCoordinates?,
        bufferSize: IntSize,
        opticalScale: Float,
        contentSize: Size,
        apronPadding: Float,
    ): Boolean = canReuseMapped(state, coordinates, bufferSize, opticalScale, contentSize, apronPadding, null)

    private fun DrawScope.canReuseMapped(
        state: ChromeBackdropRecordingState,
        coordinates: LayoutCoordinates?,
        bufferSize: IntSize,
        opticalScale: Float,
        contentSize: Size,
        apronPadding: Float,
        role: ArchiveRimConsumer?,
    ): Boolean {
        val affine = readyMapping(coordinates, sample = true)
        if (affine == null) {
            archiveRimSampling?.noteGlassSample(role, coordinates, Rect.Zero)
            state.reset()
            return false
        }
        val record = source.contentSignal
        val motion = sceneRevision?.value ?: 0L
        if (seenRecord != record || seenMotion != motion) {
            seenRecord = record
            seenMotion = motion
            clock?.notifyContentChanged()
        }
        val apron = if (apronPadding.isFinite() && apronPadding >= 0f) kotlin.math.ceil(apronPadding) else 0f
        archiveRimSampling?.noteGlassSample(
            role,
            coordinates,
            Rect(-apron, -apron, kotlin.math.ceil(contentSize.width + apron), kotlin.math.ceil(contentSize.height + apron)),
        )
        // Live TextureView/WebView immersive stages update asynchronously on GPU surfaces;
        // always re-record those while still benefiting from reduced opticalScale.
        val diagRole = source.diagnosticRole
        if (diagRole == com.songguomusic.app.diagnostics.RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_OUTER ||
            diagRole == com.songguomusic.app.diagnostics.RenderPipelineDiagnostics.ProducerRole.IMMERSIVE_INNER
        ) {
            state.reset()
            return false
        }
        val reused = state.matchesSingle(
            layer = source.layer,
            affine = affine,
            buffer = bufferSize,
            scale = opticalScale,
            external = external.value,
            contentSignal = record,
            sceneRev = motion,
        )
        if (reused) {
            // Keep Android display-list recovery alive on cache hit without re-recording the consumer FBO.
            clipRect(0f, 0f, 0f, 0f) { drawLayer(source.layer) }
        }
        return reused
    }

    private fun DrawScope.drawMapped(density: Density, coordinates: LayoutCoordinates?, role: ArchiveRimConsumer?) {
        val affine = readyMapping(coordinates, sample = true)
        if (affine == null) {
            archiveRimSampling?.noteGlassSample(role, coordinates, Rect.Zero)
            return
        }
        val record = source.contentSignal
        val motion = sceneRevision?.value ?: 0L
        if (seenRecord != record || seenMotion != motion) {
            seenRecord = record
            seenMotion = motion
            clock?.notifyContentChanged()
        }
        // Backdrop allocates a consumer-sized buffer with this exact filter padding.
        // Keep unrelated page overflow out of its command stream while retaining the
        // complete sampling apron. Palette and other non-effect callers keep their scope.
        val effectScope = density as? BackdropEffectScope
        val clippedScope = density as? ChromeClippedBackdropScope
        val extent = effectScope?.size ?: clippedScope?.contentSize
        val padding = effectScope?.padding ?: clippedScope?.apronPadding
        if (extent != null && padding != null && extent.width.isFinite() &&
            extent.height.isFinite() && extent.width > 0f && extent.height > 0f &&
            padding.isFinite() && padding >= 0f) {
            // Backdrop records a new effect layer here. This draw also restores the source
            // display list and registers it as a child of that recording.
            val apron = kotlin.math.ceil(padding)
            val right = kotlin.math.ceil(extent.width + apron)
            val bottom = kotlin.math.ceil(extent.height + apron)
            archiveRimSampling?.noteGlassSample(role, coordinates, Rect(-apron, -apron, right, bottom))
            clipRect(-apron, -apron, right, bottom) {
                withTransform({ transform(affine.cachedMatrix()) }) { drawLayer(source.layer) }
            }
        } else {
            archiveRimSampling?.noteGlassSample(role, coordinates,
                Rect(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY))
            // Keep pre-recovery for the other consumers, including appearance sampling.
            clipRect(0f, 0f, 0f, 0f) { drawLayer(source.layer) }
            withTransform({ transform(affine.cachedMatrix()) }) { drawLayer(source.layer) }
        }
    }
}

internal fun Backdrop.forArchiveRimConsumer(role: ArchiveRimConsumer?): Backdrop =
    if (role == null || this !is ChromeMappedSource) this else forArchiveRimConsumer(role)

private data class ArchiveChromeSampling(val source: CoverBackdrop, val observation: RootArchiveSelectedRim)
private val LocalArchiveChromeSampling = staticCompositionLocalOf<ArchiveChromeSampling?> { null }

internal data class ChromeBackdropHandoff(val resting: CoverBackdrop, val expandedWeight: () -> Float)

/** Align both live producers to the consumer before refraction, with one lens and one rim. */
private class ChromeMixedBackdrop(
    private val resting: ChromeMappedSource,
    private val expanded: ChromeMappedSource,
    private val expandedWeight: () -> Float,
) : Backdrop, ChromeReadySource, ChromeBackdropRecordingCache {
    private val groupPaint = Paint()
    private val weightPaint = Paint()
    override val isCoordinatesDependent = true

    override fun DrawScope.canReuseRecordedBackdrop(
        state: ChromeBackdropRecordingState,
        coordinates: LayoutCoordinates?,
        bufferSize: IntSize,
        opticalScale: Float,
        contentSize: Size,
        apronPadding: Float,
    ): Boolean {
        val amount = expandedWeight()
        return when {
            amount <= 0f -> with(resting) { canReuseRecordedBackdrop(state, coordinates, bufferSize, opticalScale, contentSize, apronPadding) }
            amount >= 1f -> with(expanded) { canReuseRecordedBackdrop(state, coordinates, bufferSize, opticalScale, contentSize, apronPadding) }
            else -> {
                state.reset()
                false
            }
        }
    }

    override fun isReady(coordinates: LayoutCoordinates?): Boolean = when (expandedWeight()) {
        0f -> resting.isReady(coordinates)
        1f -> expanded.isReady(coordinates)
        else -> resting.isReady(coordinates) || expanded.isReady(coordinates)
    }

    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?) {
        val amount = expandedWeight()
        if (amount <= 0f || (amount < 1f && !expanded.isReady(coordinates))) {
            with(resting) { drawBackdrop(density, coordinates, layerBlock) }
            return
        }
        if (amount >= 1f || !resting.isReady(coordinates)) {
            with(expanded) { drawBackdrop(density, coordinates, layerBlock) }
            return
        }
        val scope = density as? BackdropEffectScope
        val clipped = density as? ChromeClippedBackdropScope
        val sampleSize = scope?.size ?: clipped?.contentSize ?: size
        val apron = kotlin.math.ceil(scope?.padding ?: clipped?.apronPadding ?: 0f)
        val bounds = Rect(-apron, -apron, kotlin.math.ceil(sampleSize.width + apron),
            kotlin.math.ceil(sampleSize.height + apron))
        val canvas = drawContext.canvas
        // Premultiplied interpolation preserves transmission even if a producer has alpha.
        canvas.saveLayer(bounds, groupPaint)
        try {
            weightPaint.blendMode = BlendMode.SrcOver
            weightPaint.alpha = 1f - amount
            canvas.saveLayer(bounds, weightPaint)
            try { with(resting) { drawBackdrop(density, coordinates, layerBlock) } }
            finally { canvas.restore() }
            weightPaint.blendMode = BlendMode.Plus
            weightPaint.alpha = amount
            canvas.saveLayer(bounds, weightPaint)
            try { with(expanded) { drawBackdrop(density, coordinates, layerBlock) } }
            finally { canvas.restore() }
        } finally {
            canvas.restore()
        }
    }
}

private class ChromeMaterialEnvironment(
    val source: Backdrop?, val quality: SongChromeQuality, val dark: Boolean,
    val reducedMotion: Boolean,
    val appearancePolicy: ChromeAppearancePolicy,
)
private val LocalChromeMaterial = staticCompositionLocalOf<ChromeMaterialEnvironment?> { null }
internal val LocalSongChromeDark = compositionLocalOf { true }

/** Navigation's replica and lens reuse the exact same live source and appearance as its shell. */
internal data class SongChromeNavigationMaterial(
    val source: Backdrop,
    val quality: SongChromeQuality,
    val dark: Boolean,
    val reducedMotion: Boolean,
    val appearancePolicy: ChromeAppearancePolicy,
)

@Composable
internal fun rememberSongChromeNavigationMaterial(): SongChromeNavigationMaterial? {
    val environment = LocalChromeMaterial.current
    return remember(environment) {
        if (Build.VERSION.SDK_INT < 31) null else environment?.source?.let { source ->
            SongChromeNavigationMaterial(source, environment.quality, environment.dark,
                environment.reducedMotion, environment.appearancePolicy)
        }
    }
}

/** Scoped to the new chrome only. It never changes glyph color, theme or business state. */
@Composable
internal fun ProvideSongChromePlaybackMaterial(
    source: CoverBackdrop?,
    quality: SongChromeQuality = SongChromeQuality.Balanced,
    dark: Boolean,
    reducedMotion: Boolean,
    appearancePolicy: ChromeAppearancePolicy = ChromeAppearancePolicy.FixedAppearance,
    backdropHandoff: ChromeBackdropHandoff? = null,
    archiveRimSampling: RootArchiveSelectedRim? = null,
    reuseReadyMapping: Boolean = false,
    content: @Composable () -> Unit,
) {
    val inheritedClock = LocalChromeSceneClock.current
    // SONG retains explicit SongText/SoftLiquid colors. Independently switching only
    // their material's light/dark polarity made a grey coat appear during transitions.
    // Fixed foreground uses live optics with one appearance; real adaptive-ink callers
    // may opt in to the retained shared analysis implementation.
    val adaptive = appearancePolicy == ChromeAppearancePolicy.AdaptiveChrome
    val ownedClock = remember(adaptive, inheritedClock) { if (adaptive && inheritedClock == null) ChromeSceneClock() else null }
    val clock = if (adaptive) inheritedClock ?: ownedClock else null
    DisposableEffect(ownedClock) { onDispose { ownedClock?.close() } }
    LaunchedEffect(clock, inheritedClock) {
        if (inheritedClock != null || clock == null) return@LaunchedEffect
        for (ignored in clock.contentChanges) {
            while (clock.needsSettleFrames) withFrameNanos { clock.advanceFrame(it, false) }
        }
    }
    val external = rememberDemoExternalDrawSignal(source)
    val observer = LocalGlassTransformObserver.current
    val sceneRevision = LocalChromeSceneRevision.current
    val inheritedSampling = LocalArchiveChromeSampling.current
    val archiveSampling = remember(source, archiveRimSampling, inheritedSampling) {
        when {
            source == null -> null
            archiveRimSampling != null -> ArchiveChromeSampling(source, archiveRimSampling)
            inheritedSampling?.source === source -> inheritedSampling
            else -> null
        }
    }
    val canReuseMapping = reuseReadyMapping && !adaptive && backdropHandoff == null && archiveSampling == null
    val primary = remember(source, external, observer, clock, sceneRevision, archiveSampling, canReuseMapping) {
        source?.let { ChromeMappedSource(it, external, observer, clock, sceneRevision, archiveSampling?.observation, canReuseMapping) }
    }
    val handoff = backdropHandoff?.takeUnless { it.resting === source }
    val mapped = if (primary != null && handoff != null) {
        val restingSignal = rememberDemoExternalDrawSignal(handoff.resting)
        remember(primary, handoff, restingSignal, observer, clock, sceneRevision) {
            ChromeMixedBackdrop(ChromeMappedSource(handoff.resting, restingSignal, observer, clock, sceneRevision),
                primary, handoff.expandedWeight)
        }
    } else primary
    DisposableEffect(mapped, adaptive) {
        if (mapped != null && !adaptive) ChromeRuntimeDiagnostics.attachFixedForeground(mapped)
        onDispose { if (mapped != null) ChromeRuntimeDiagnostics.detachFixedForeground(mapped) }
    }
    val environment = remember(mapped, quality, dark, reducedMotion, appearancePolicy) {
        ChromeMaterialEnvironment(mapped, quality, dark, reducedMotion, appearancePolicy)
    }
    CompositionLocalProvider(LocalChromeSceneClock provides clock, LocalChromeMaterial provides environment,
        LocalArchiveChromeSampling provides archiveSampling, LocalSongChromeDark provides dark,
        content = content)
}

/** Empty background only; text, SoftLiquid pixels, click targets and semantics stay outside. */
internal fun Modifier.songChromePlaybackMaterial(
    shape: Shape,
    thickness: () -> Float = { 1f },
    morphProgress: (() -> Float)? = null,
    opticalSize: (() -> androidx.compose.ui.geometry.Size)? = null,
    fusion: (() -> SongChromeControlFusionGeometry)? = null,
    opticalCorners: CornerBasedShape? = null,
    accountFusion: (() -> AccountCardFusion?)? = null,
    opticalOffset: (() -> Offset)? = null,
    rimSoftening: (() -> Float)? = null,
    detailDiffusionProgress: (() -> Float)? = null,
    refractionScale: Float = 1f,
    refractionScaleAtPose: (() -> Float)? = null,
    archiveConsumer: ArchiveRimConsumer? = null,
): Modifier = composed {
    val environment = LocalChromeMaterial.current
    val source = environment?.source
    if (Build.VERSION.SDK_INT < 31 || environment == null || source == null) return@composed this
    val appearance = if (environment.appearancePolicy == ChromeAppearancePolicy.AdaptiveChrome)
        rememberChromeAppearance(source, environment.quality, environment.dark, policy = environment.appearancePolicy)
        else null
    val direction = LocalLayoutDirection.current
    val corners = remember(shape, direction, opticalCorners) { opticalCorners ?: chromeCorners(shape, direction) }
    val clock = LocalChromeSceneClock.current
    val geometry = remember(clock) {
        GlassGeometryObservation { _, _ -> clock?.notifyContentChanged() }
    }
    this.observeGlassGeometry(geometry)
        .drawWithContent {
            val basis = geometry.basis
            if (basis != null) {
                val ready = source as? ChromeReadySource
                if (ready == null) drawContent() else ready.drawWhenReady(geometry.coordinates) { drawContent() }
            }
        }
        .then(if (appearance != null) Modifier.chromeAppearance(appearance) else Modifier)
        .chromeReferenceGlass(source.forArchiveRimConsumer(archiveConsumer), environment.quality, environment.dark,
            if (opticalSize == null) corners else RoundedCornerShape(0.dp),
            ChromeMaterialRole.Playback, thickness = thickness, adaptiveAppearance = appearance,
            morphProgress = morphProgress,
            opticalSize = opticalSize, opticalShape = opticalSize?.let { { corners } },
            surfaceShape = if (opticalSize == null) shape else null,
            fusion = fusion, accountFusion = accountFusion, opticalOffset = opticalOffset,
            rimSoftening = rimSoftening,
            detailDiffusionProgress = detailDiffusionProgress,
            refractionScale = refractionScale,
            refractionScaleAtPose = refractionScaleAtPose,
            appearancePolicy = environment.appearancePolicy,
            // The retained, user-selected foreground does not follow adaptive ink.
            // Keep chromatic transmission; do not impose a broad grey contrast coat.
            protectForeground = environment.appearancePolicy == ChromeAppearancePolicy.AdaptiveChrome)
}

private fun chromeCorners(shape: Shape, direction: LayoutDirection): CornerBasedShape {
    if (shape is CornerBasedShape) return shape
    fun corner(index: Int) = object : CornerSize {
        override fun toPx(shapeSize: androidx.compose.ui.geometry.Size, density: Density): Float =
            when (val outline = shape.createOutline(shapeSize, direction, density)) {
                is Outline.Rounded -> when (index) {
                    0 -> outline.roundRect.topLeftCornerRadius.x
                    1 -> outline.roundRect.topRightCornerRadius.x
                    2 -> outline.roundRect.bottomRightCornerRadius.x
                    else -> outline.roundRect.bottomLeftCornerRadius.x
                }
                else -> 0f
            }
    }
    return AbsoluteRoundedCornerShape(corner(0), corner(1), corner(2), corner(3))
}
