/*
 * Foreground shelf adaptation of the retained SONG stage and Glass Island1.4.0 optics.
 * Original Apache-2.0/MIT notices remain in ui/components/chrome and assets/licenses.
 * Only the three original faces move to HWUI; the real cover, text raster and hit owner stay intact.
 */
package com.songguomusic.app.visual.immersive

import androidx.lifecycle.compose.currentStateAsState

import android.graphics.Bitmap
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.components.LocalPlaybackLight
import com.songguomusic.app.ui.components.chrome.ChromeMaterialRole
import com.songguomusic.app.ui.components.chrome.ChromeReadySource
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.chrome.SongChromeQuality
import com.songguomusic.app.ui.components.chrome.chromeReferenceGlass
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.LocalSongTextColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Visual sibling AFTER background+Emily's capture and BEFORE the existing shelf input owner.
 * It has no pointer handlers and never samples its own foreground or another shelf face.
 */
@Composable
internal fun StageShelfGlassFaces(
    cards: List<StageCard>,
    shelfPosition: Float,
    shelfReveal: Float,
    detailReveal: Float,
    shelfCenterFraction: Float,
    shelfHeightFraction: Float,
    shelfWidthFraction: Float,
    stageHorizontalInsetFraction: Float,
    playingPlaylistKey: String?,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    prepare: Boolean = shelfReveal > .001f,
    onReadyChanged: (Boolean) -> Unit = {},
) {
    val source = LocalGlassBackgroundBackdrop.current
    val density = LocalDensity.current
    val motion = LocalSongMotion.current
    val parameters = LocalGlassConfiguration.current?.effective(GlassComponent.MINI_PLAYER)
    val darkInk = StagePlaybackGlass.darkInk(parameters)
    val dark = if (parameters != null) !darkInk else LocalSongChromeDark.current
    val customInk = LocalSongTextColor.current.takeUnless { it == Color.Unspecified }?.let {
        it.toArgb()
    }
    val light = LocalPlaybackLight.current
    val cache = remember { ShelfWarmRasterCache<StageCardTextureKey, Bitmap>(isUsable = { !it.isRecycled }) }
    val revision = remember { mutableIntStateOf(0) }
    val loadEpoch = remember { mutableIntStateOf(0) }
    val phase = remember { mutableFloatStateOf(0f) }
    // A retiring page keeps its completed faces until its shared surface has returned.
    val visible = shelfReveal > .001f && cards.isNotEmpty()
    val currentVisible = rememberUpdatedState(visible)
    val application = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(cache, application, lifecycle) {
        val callbacks = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() = trim()
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) trim()
            }
            private fun trim() {
                val keepVisible = currentVisible.value && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                if (cache.trim(keepVisible)) {
                    // Re-enter even if an Activity pause/resume was coalesced before composition.
                    loadEpoch.intValue++
                    revision.intValue++
                }
            }
        }
        application.registerComponentCallbacks(callbacks)
        onDispose { application.unregisterComponentCallbacks(callbacks) }
    }
    DisposableEffect(cache) { onDispose { cache.close() } }
    val sharedClock = com.songguomusic.app.ui.motion.LocalSharedDecorativeClock.current
    val shelfLifecycleState by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val decorativeAllowed = com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed.current
    val animatePhase = active && visible && !reducedMotion && motion.spatialMotionEnabled &&
        playingPlaylistKey != null && shelfLifecycleState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
        windowFocused && decorativeAllowed
    if (sharedClock != null) {
        androidx.compose.runtime.DisposableEffect(sharedClock, animatePhase, motion.manualDurationScale, phase) {
            if (!animatePhase) return@DisposableEffect onDispose { }
            var previous = 0L
            val listener: (Long) -> Unit = { now ->
                if (previous != 0L) {
                    val elapsed = ((now - previous) / 1_000_000_000f).coerceIn(0f, .1f)
                    if (elapsed > 0f) {
                        phase.floatValue = (phase.floatValue + elapsed / motion.manualDurationScale.coerceAtLeast(.001f) *
                            (6.2831853f / 4.8f)) % 6.2831853f
                    }
                }
                previous = now
            }
            sharedClock.addDirectListener(listener)
            onDispose { sharedClock.removeDirectListener(listener) }
        }
    } else {
        LaunchedEffect(animatePhase, motion) {
            if (!animatePhase) return@LaunchedEffect
            var previous = withFrameNanos { it }
            while (currentCoroutineContext().isActive) {
                delay(33L)
                withFrameNanos { now ->
                    val elapsed = ((now - previous) / 1_000_000_000f).coerceIn(0f, .1f)
                    if (elapsed > 0f) {
                        phase.floatValue = (phase.floatValue + elapsed / motion.manualDurationScale.coerceAtLeast(.001f) *
                            (6.2831853f / 4.8f)) % 6.2831853f
                    }
                    previous = now
                }
            }
        }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val viewport = IntSize(constraints.maxWidth.coerceAtLeast(1), constraints.maxHeight.coerceAtLeast(1))
        val aspect = viewport.width.toFloat() / viewport.height
        val height = shelfHeightFraction.coerceIn(.035f, .30f)
        val cardAspect = if (shelfWidthFraction > 0f) aspect * shelfWidthFraction.coerceIn(.1f, 1f) / height
            else StageShelfLayout.CARD_ASPECT
        val bitmapWidth = (386f * cardAspect).roundToInt().coerceIn(512, 4096)
        val position = if (shelfPosition.isFinite()) shelfPosition.coerceIn(0f, max(0, cards.lastIndex).toFloat()) else 0f
        val center = position.roundToInt().coerceIn(0, max(0, cards.lastIndex))
        // Re-evaluate the cheap identity keys so in-place artwork generation changes
        // cannot strand a published raster. Equal request lists keep the same loader job.
        val wanted = if (!prepare || cards.isEmpty()) emptyList() else buildList {
                add(center)
                for (offset in 1..2) {
                    if (center - offset in cards.indices) add(center - offset)
                    if (center + offset in cards.indices) add(center + offset)
                }
            }.map { index -> ShelfCardRequest(cards[index], cardKey(cards[index], bitmapWidth, darkInk, customInk)) }
        LaunchedEffect(cache, wanted, loadEpoch.intValue) {
            val generation = cache.begin(wanted.map { it.key }.toSet())
            if (wanted.isEmpty()) {
                val remaining = cache.idleRemaining(generation)
                if (remaining > 0L) {
                    delay(remaining)
                    if (cache.expireIdle(generation)) revision.intValue++
                }
                return@LaunchedEffect
            }
            for (request in wanted) {
                if (!currentCoroutineContext().isActive) break
                val requestContext = currentCoroutineContext()
                val published = withContext(Dispatchers.Default) {
                    cache.prepare(generation, request.key,
                        stillValid = { requestContext.isActive && cardKey(request.card, request.key.width,
                            request.key.darkInk, request.key.textColorArgb) == request.key },
                        create = { makeStageCardBitmap(request.card, request.key.width, request.key.darkInk, request.key.textColorArgb) },
                        discardUnpublished = { it.recycle() })
                }
                if (published && cache.isCurrent(generation)) revision.intValue++
            }
        }
        revision.intValue
        val centerReady = cards.getOrNull(center)?.let { cache.get(cardKey(it, bitmapWidth, darkInk, customInk)) } != null
        SideEffect { if (prepare) onReadyChanged(centerReady) }
        if (visible && source != null) {
            // Preserve depth occlusion while replacing GL's depth buffer with painter order.
            // During a fractional drag the nearer neighbor can be on either side.
            val order = listOf(center - 1, center + 1, center).filter { it in cards.indices }
                .sortedByDescending { abs(it - position) }
            order.forEach { index -> key(cards[index].key) {
                val card = cards[index]
                val distance = index - position
                val geometry = remember { ShelfFaceProjection() }
                geometry.update(viewport, distance, shelfReveal, detailReveal.coerceIn(0f, 1f), shelfCenterFraction,
                    height, cardAspect, stageHorizontalInsetFraction)
                revision.intValue // Only completed identity-matched rasters invalidate composition.
                val bitmap = cache.get(cardKey(card, bitmapWidth, darkInk, customInk))
                val edgeFade = 1f - ((abs(distance) - 1f) * 2f).coerceIn(0f, 1f)
                val opacity = shelfReveal.coerceIn(0f, 1f) * (1f - detailReveal.coerceIn(0f, 1f) * .94f) *
                    (1f - min(abs(distance), 3.5f) * .11f) * edgeFade
                if (geometry.valid && opacity > .001f && bitmap != null) {
                    val localWidth = geometry.localWidth.roundToInt().coerceAtLeast(1)
                    val localHeight = geometry.localHeight.roundToInt().coerceAtLeast(1)
                    val shape = RoundedCornerShape(with(density) { (geometry.localHeight * .18f).toDp() })
                    val mapped = remember(source, geometry) { ShelfFaceBackdrop(source, geometry) }
                    val glass = if (Build.VERSION.SDK_INT >= 31) {
                        Modifier.chromeReferenceGlass(mapped, SongChromeQuality.Balanced, dark, shape,
                            ChromeMaterialRole.Playback)
                    } else Modifier.clip(shape).drawWithContent {
                        with(mapped) { drawBackdrop(this@drawWithContent, coordinates = null) }
                        drawContent()
                    }.background(if (dark) Color.White.copy(alpha = .06f) else Color.Black.copy(alpha = .04f), shape)
                    Box(Modifier.size(with(density) { localWidth.toDp() }, with(density) { localHeight.toDp() })
                        .onGloballyPositioned { mapped.coordinates = it }
                        .graphicsLayer { alpha = opacity; compositingStrategy = CompositingStrategy.ModulateAlpha }
                        .drawWithContent {
                            if (mapped.isReady(mapped.coordinates)) {
                                withTransform({ transform(geometry.glass) }) { this@drawWithContent.drawContent() }
                            }
                        }.then(glass)) {
                        if (card.key == playingPlaylistKey) {
                            Box(Modifier.matchParentSize().clip(shape).drawWithContent {
                                val accent = if (reducedMotion) .45f else .5f + sin(phase.floatValue) * .5f
                                drawRect(light.copy(alpha = accent * .06f))
                            })
                        }
                    }
                    val image = remember(bitmap) { bitmap.asImageBitmap() }
                    val brightnessBucket = ((.68f + exp(-distance * distance * 2.1f) * .32f) * 100f).roundToInt()
                    val colorFilter = remember(brightnessBucket) {
                        val brightness = brightnessBucket / 100f
                        ColorFilter.colorMatrix(ColorMatrix().apply {
                            this[0, 0] = brightness; this[1, 1] = brightness; this[2, 2] = brightness
                        })
                    }
                    Canvas(Modifier.size(with(density) { localWidth.toDp() }, with(density) { localHeight.toDp() })
                        .drawWithContent { withTransform({ transform(geometry.foreground) }) { this@drawWithContent.drawContent() } }) {
                        drawImage(image, dstSize = IntSize(localWidth, localHeight), alpha = opacity,
                            colorFilter = colorFilter)
                    }
                }
            } }
        }
    }
}

private data class ShelfCardRequest(val card: StageCard, val key: StageCardTextureKey)
private fun cardKey(card: StageCard, width: Int, darkInk: Boolean, textColor: Int?): StageCardTextureKey {
    val artwork = card.artwork?.takeUnless { it.isRecycled }
    return StageCardTextureKey(card.key, card.title, card.subtitle, artwork, artwork?.generationId ?: 0, width,
        darkInk, textColor, card.sourceMark)
}

/** Exact original P*V*M plane projection, including off-axis keystone and the foreground .008 offset. */
private class ShelfFaceProjection {
    val glass = Matrix()
    val glassInverse = Matrix()
    val foreground = Matrix()
    var localWidth = 1f; private set
    var localHeight = 1f; private set
    var valid = false; private set
    private val source = FloatArray(8)
    private val target = FloatArray(8)
    private val values = FloatArray(9)
    private val androidMatrix = android.graphics.Matrix()
    private val androidInverse = android.graphics.Matrix()
    fun update(viewport: IntSize, distance: Float, reveal: Float, detail: Float, center: Float,
        height: Float, aspect: Float, horizontalInset: Float) {
        val viewportAspect = viewport.width.toFloat() / viewport.height
        val halfHeight = max(2.8f, 1.52f / viewportAspect)
        val placement = StageShelfLayout.card(distance, halfHeight, viewportAspect, center, height, detail,
            horizontalInset.takeIf { it > 0f }, aspect)
        val angle = Math.toRadians(placement.yaw.toDouble())
        val sine = sin(angle).toFloat(); val cosine = cos(angle).toFloat()
        val focal = viewport.height * StageShelfLayout.CAMERA_DISTANCE / (2f * halfHeight)
        val depth = StageShelfLayout.CAMERA_DISTANCE - placement.z - StageShelfLayout.FACE_OFFSET * cosine
        localWidth = (focal * placement.width / depth).roundToInt().coerceAtLeast(1).toFloat()
        localHeight = (focal * placement.height / depth).roundToInt().coerceAtLeast(1).toFloat()
        source[0] = 0f; source[1] = 0f; source[2] = localWidth; source[3] = 0f
        source[4] = localWidth; source[5] = localHeight; source[6] = 0f; source[7] = localHeight
        val y = placement.y - (1f - reveal.coerceIn(0f, 1f)) * placement.height * StageShelfLayout.REVEAL_TRAVEL_HEIGHTS
        fun project(face: Float, output: Matrix, inverse: Matrix?): Boolean {
            for (corner in 0..3) {
                val xLocal = if (corner == 0 || corner == 3) -.5f else .5f
                val yLocal = if (corner < 2) .5f else -.5f
                val worldX = placement.x + placement.width * xLocal * cosine + face * sine
                val worldZ = placement.z - placement.width * xLocal * sine + face * cosine
                val d = StageShelfLayout.CAMERA_DISTANCE - worldZ
                target[corner * 2] = viewport.width * .5f + focal * worldX / d
                target[corner * 2 + 1] = viewport.height * .5f - focal * (y + placement.height * yLocal) / d
            }
            if (!androidMatrix.setPolyToPoly(source, 0, target, 0, 4)) return false
            androidMatrix.getValues(values); setComposeMatrix(output, values)
            if (inverse != null) {
                if (!androidMatrix.invert(androidInverse)) return false
                androidInverse.getValues(values); setComposeMatrix(inverse, values)
            }
            return true
        }
        valid = localWidth.isFinite() && localHeight.isFinite() && localWidth > 1f && localHeight > 1f &&
            project(StageShelfLayout.FACE_OFFSET, glass, glassInverse) &&
            project(StageShelfLayout.FACE_OFFSET + .008f, foreground, null)
    }
}

private fun setComposeMatrix(output: Matrix, v: FloatArray) {
    output.reset()
    output[0, 0] = v[0]; output[1, 0] = v[1]; output[3, 0] = v[2]
    output[0, 1] = v[3]; output[1, 1] = v[4]; output[3, 1] = v[5]
    output[0, 3] = v[6]; output[1, 3] = v[7]; output[3, 3] = v[8]
}

/** Full projective replay; deliberately bypasses the menu's affine-only mapping cache. */
private class ShelfFaceBackdrop(private val source: CoverBackdrop, private val projection: ShelfFaceProjection) : Backdrop, ChromeReadySource {
    override val isCoordinatesDependent = true
    var coordinates: LayoutCoordinates? = null
    private val mapping = Matrix()
    override fun isReady(coordinates: LayoutCoordinates?): Boolean = projection.valid &&
        (coordinates ?: this.coordinates)?.isAttached == true && source.coordinates?.isAttached == true &&
        source.contentSignal > 0L && !source.layer.isReleased && source.layer.size.width > 0 && source.layer.size.height > 0
    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?, layerBlock: (GraphicsLayerScope.() -> Unit)?) {
        val panel = coordinates ?: this@ShelfFaceBackdrop.coordinates ?: return
        val producer = source.coordinates ?: return
        if (!isReady(panel)) return
        mapping.reset()
        panel.transformFrom(producer, mapping)
        // Sampling is inverse-projected before the optical pass, then the completed
        // material is projected alongside its original foreground. No framebuffer readback.
        withTransform({ transform(projection.glassInverse); transform(mapping) }) { drawLayer(source.layer) }
    }
}
