package com.songguomusic.app.ui.motion

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.imageLoader
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import coil3.BitmapImage

internal val PlaylistCoverLandingCorner = 3.dp

internal data class AlbumCoverEntryFrame(
    val bounds: Rect,
    val visibleBounds: Rect,
    val rotation: Float,
    val cornerRadius: Float,
)

/** Interpolate the image's full square independently of its ancestor's initial viewport clip. */
internal fun albumCoverEntryFrame(source: Rect, sourceVisible: Rect, target: Rect,
    progress: Float, targetRotation: Float = -6f,
    sourceCorner: Float = 0f, targetCorner: Float = 0f): AlbumCoverEntryFrame {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    fun lerp(a: Float, b: Float) = a + (b - a) * p
    fun lerpRect(a: Rect, b: Rect) = Rect(lerp(a.left, b.left), lerp(a.top, b.top),
        lerp(a.right, b.right), lerp(a.bottom, b.bottom))
    val radians = targetRotation * Math.PI.toFloat() / 180f
    val rotatedWidth = abs(target.width * cos(radians)) + abs(target.height * sin(radians))
    val rotatedHeight = abs(target.width * sin(radians)) + abs(target.height * cos(radians))
    val rotatedTarget = Rect(target.center - Offset(rotatedWidth / 2f, rotatedHeight / 2f),
        target.center + Offset(rotatedWidth / 2f, rotatedHeight / 2f))
    val bounds = lerpRect(source, target)
    val cornerRadius = lerp(sourceCorner, targetCorner).coerceIn(0f, bounds.size.minDimension * .5f)
    return AlbumCoverEntryFrame(bounds, lerpRect(sourceVisible, rotatedTarget), targetRotation * p, cornerRadius)
}

internal fun albumCoverEntryEligible(anchor: SurfaceAnchor?): Boolean = anchor?.let {
    it.artworkOnly && it.bounds.width > 0f && abs(it.bounds.width - it.bounds.height) < 1f
} == true

private fun coverEntryMix(progress: Float, start: Float, end: Float): Float {
    val t = ((progress - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** One artwork launch owns its live pixels and destination geometry. */
internal class AlbumCoverEntry(
    val source: SurfaceAnchor,
    val uri: Uri,
    val preview: Bitmap?,
    val waitForTarget: Boolean = true,
) {
    var progress: () -> Float = { 0f }
    var targetBounds by mutableStateOf<Rect?>(null)
    var targetLayer: GraphicsLayer? = null
    var targetReady by mutableStateOf(preview != null || !waitForTarget)
    var preparationExpired by mutableStateOf(false)
    var playlistBackdropReady by mutableStateOf(waitForTarget)
    var playlistSourceRetired by mutableStateOf(false)
    var landedDrawn by mutableStateOf(false)
    var suppressPlaylistWall: () -> Boolean = { false }
    var abortedByPager: () -> Boolean = { false }
    var onPlaylistWallDrawn: () -> Unit = {}
    fun backgroundAlpha(): Float = coverEntryMix(progress(), 0f, .40f)
    fun foregroundAlpha(): Float = coverEntryMix(progress(), .16f, .70f)
}

internal data class PlaylistOpeningFrame(val progress: Float, val reversing: Boolean)

/** An interrupted launch retraces the only visible pixels until a complete scene has drawn. */
internal class PlaylistOpeningFlight {
    var wallWasDrawn = false
    private var lastProgress = 0f
    private var lastClosing = 0f
    private var wasReturning = false
    private var returnProgress: Float? = null
    private var returnClock = 0f
    private var cancelProgress = 0f
    private var cancelClock = 0f

    fun frame(opening: Float, closing: Float, returning: Boolean): PlaylistOpeningFrame {
        if (returning && (returnProgress != null || !wallWasDrawn)) {
            if (!wasReturning) {
                returnProgress = lastProgress
                returnClock = lastClosing
            }
            val elapsed = ((closing - returnClock) / (1f - returnClock).coerceAtLeast(.001f)).coerceIn(0f, 1f)
            lastProgress = checkNotNull(returnProgress) * (1f - SongMotionEasings.SurfaceClose.transform(elapsed))
        } else if (returnProgress != null && closing > 0f) {
            if (wasReturning) {
                cancelProgress = lastProgress
                cancelClock = lastClosing
            }
            val recovery = (1f - closing / cancelClock.coerceAtLeast(.001f)).coerceIn(0f, 1f)
            lastProgress = cancelProgress + (opening - cancelProgress) * recovery
        } else {
            returnProgress = null
            lastProgress = opening
        }
        lastClosing = closing
        wasReturning = returning
        return PlaylistOpeningFrame(lastProgress, returnProgress != null)
    }
}

internal val LocalAlbumCoverEntry = staticCompositionLocalOf<AlbumCoverEntry?> { null }
internal val LocalPlaylistCoverEntry = staticCompositionLocalOf<AlbumCoverEntry?> { null }

private fun SurfaceVisual.hasDrawableCover(): Boolean =
    available && !layer.isReleased && layer.size.width > 0 && layer.size.height > 0

@Composable
internal fun rememberPlaylistCoverEntry(anchor: SurfaceAnchor?): AlbumCoverEntry? {
    val recorded = remember(anchor) { anchor?.visual?.hasDrawableCover() == true }
    if (!recorded || !LocalSongMotion.current.spatialMotionEnabled) return null
    return rememberAlbumCoverEntry(anchor, anchor?.artworkUri, waitForTarget = false)
        ?.takeUnless { it.playlistSourceRetired }
}

@Composable
internal fun rememberAlbumCoverEntry(anchor: SurfaceAnchor?, uri: Uri?, waitForTarget: Boolean = true): AlbumCoverEntry? {
    val loader = LocalContext.current.imageLoader
    val entry = remember(anchor, uri, loader, waitForTarget) {
        if (!albumCoverEntryEligible(anchor) || anchor?.visual?.available != true || uri == null) null
        else {
            // Reuse only this exact artwork identity's already-decoded cache pixels. The normal
            // wall request still supplies final-size quality; do not create a second bitmap cache.
            val memory = loader.memoryCache
            val preview = if (memory == null || memory.keys.isEmpty()) null else {
                val targetIdentity = com.songguomusic.app.util.artworkDisplayIdentity(uri.toString())
                var best: Bitmap? = null
                var bestPixels = 0L
                for (cacheKey in memory.keys) {
                    if (com.songguomusic.app.util.artworkDisplayIdentity(cacheKey.key) != targetIdentity) continue
                    val bitmap = (memory[cacheKey]?.image as? BitmapImage)?.bitmap ?: continue
                    if (bitmap.isRecycled) continue
                    val pixels = bitmap.width.toLong() * bitmap.height
                    if (pixels > bestPixels) {
                        best = bitmap
                        bestPixels = pixels
                    }
                }
                best
            }
            AlbumCoverEntry(anchor, uri, preview, waitForTarget)
        }
    }
    LaunchedEffect(entry) {
        if (entry != null && !entry.targetReady) {
            // Never hold navigation indefinitely for an unavailable remote resource.
            delay(180)
            entry.preparationExpired = true
        }
    }
    return entry
}

/** Drawn beneath native-size destination text and controls. */
@Composable
internal fun AlbumCoverEntryOverlay(entry: AlbumCoverEntry) {
    val source = entry.source.visual ?: return
    val token = remember { Any() }
    val playlist = !entry.waitForTarget
    val preview = remember(entry) { entry.preview?.takeUnless { it.isRecycled }?.asImageBitmap() }
    fun showsPlaylistCover(progress: Float): Boolean = !entry.abortedByPager() &&
        entry.targetBounds != null && progress > 0f &&
        (progress < 1f || !entry.landedDrawn || !entry.playlistBackdropReady || entry.suppressPlaylistWall()) &&
        (source.hasDrawableCover() || preview != null)
    DisposableEffect(entry, source) {
        source.consumers[token] = {
            if (entry.abortedByPager()) Float.NaN else {
                val progress = entry.progress()
                when {
                    entry.targetBounds == null -> Float.NaN
                    !playlist -> if (progress < 1f || !entry.landedDrawn) progress else Float.NaN
                    showsPlaylistCover(progress) -> progress
                    else -> Float.NaN
                }
            }
        }
        onDispose { source.consumers.remove(token) }
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val paint = remember { Paint() }
    val groupPaint = remember { Paint() }
    val coverOutline = remember { Path() }
    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.localToScreen(Offset.Zero) }
        .drawWithContent {
            if (entry.abortedByPager()) return@drawWithContent
            val p = entry.progress().coerceIn(0f, 1f)
            val target = entry.targetBounds ?: return@drawWithContent
            if (playlist) {
                if (!showsPlaylistCover(p)) return@drawWithContent
            } else if ((p >= 1f && entry.landedDrawn) || !source.hasDrawableCover()) return@drawWithContent
            val frame = albumCoverEntryFrame(entry.source.bounds,
                entry.source.visibleBounds ?: entry.source.bounds, target, p,
                sourceCorner = if (playlist) entry.source.radius else 0f,
                targetCorner = if (playlist) PlaylistCoverLandingCorner.toPx() else 0f)
            val image = frame.bounds.translate(-origin)
            if (playlist) {
                coverOutline.reset()
                coverOutline.addRoundRect(RoundRect(image, CornerRadius(frame.cornerRadius)))
            }
            val visible = frame.visibleBounds.translate(-origin)
            val group = visible.intersect(Rect(Offset.Zero, size))
            val targetLayer = entry.targetLayer?.takeIf { !it.isReleased && it.size.width > 0 && it.size.height > 0 }
            val mix = if (targetLayer != null && entry.targetReady) coverEntryMix(p, .60f, .96f) else 0f
            drawContext.canvas.saveLayer(group, groupPaint)
            clipRect(visible.left, visible.top, visible.right, visible.bottom) {
                fun imageLayer(layer: GraphicsLayer, alpha: Float, blend: BlendMode) {
                    paint.alpha = alpha
                    paint.blendMode = blend
                    drawContext.canvas.saveLayer(group, paint)
                    rotate(frame.rotation, image.center) {
                        val drawPixels = {
                            translate(image.left, image.top) {
                                scale(image.width / layer.size.width, image.height / layer.size.height, Offset.Zero) {
                                    drawLayer(layer)
                                }
                            }
                        }
                        if (playlist) clipPath(coverOutline) { drawPixels() } else drawPixels()
                    }
                    drawContext.canvas.restore()
                }
                if (source.hasDrawableCover()) imageLayer(source.layer, 1f - mix, BlendMode.SrcOver)
                else if (preview != null) rotate(frame.rotation, image.center) {
                    clipPath(coverOutline) {
                        translate(image.left, image.top) {
                            scale(image.width / preview.width, image.height / preview.height, Offset.Zero) {
                                drawImage(preview, alpha = 1f - mix)
                            }
                        }
                    }
                }
                if (mix > 0f && targetLayer != null) imageLayer(targetLayer, mix, BlendMode.Plus)
                // The playlist carries its landing shade throughout the flight. Album entry
                // keeps the existing gradual ink applied to its premultiplied mix.
                drawRect(Color.Black.copy(alpha = if (playlist) .40f else .40f * p),
                    blendMode = BlendMode.SrcAtop)
            }
            drawContext.canvas.restore()
        })
}
