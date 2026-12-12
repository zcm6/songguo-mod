package com.songguomusic.app.ui.motion

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/**
 * Navigation can temporarily dispose the stage while the device sleeps. Its animation
 * reporting zero then says nothing about who owns the bottom of the window. A new entry
 * must still animate in, and a popped entry must let the return clock run immediately.
 */
internal fun immersiveOwnsBottomBar(
    topImmersiveId: String?,
    presentedId: String?,
    resumed: Boolean,
    returning: Boolean,
    catalogHandoff: Boolean,
): Boolean = topImmersiveId != null && (topImmersiveId == presentedId || resumed) &&
    !returning && !catalogHandoff

/** Row transform in the destination card's local space; its transform origin is (0, 0). */
internal data class ImmersiveBarRowPose(val scale: Float = 1f, val translation: Offset = Offset.Zero)

private fun Rect.validBarBounds(): Boolean = left.isFinite() && top.isFinite() && right.isFinite() &&
    bottom.isFinite() && width.isFinite() && height.isFinite() && width > 0f && height > 0f

private fun safeBarProgress(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 1f

/** The native row keeps the existing 12dp/6dp padding, 40dp artwork and measured row height. */
internal fun immersiveBarTargetArtwork(destination: Rect, rowHeightPx: Float, density: Float): Rect? {
    if (!destination.validBarBounds() || !rowHeightPx.isFinite() || rowHeightPx <= 0f ||
        !density.isFinite() || density <= 0f) return null
    val side = 40f * density
    val left = destination.left + 12f * density
    val top = destination.top + 6f * density + (rowHeightPx - side) / 2f
    return Rect(left, top, left + side, top + side).takeIf { it.validBarBounds() }
}

internal fun immersiveBarArtworkFrame(source: Rect, target: Rect, progress: Float): Rect? {
    if (!source.validBarBounds() || !target.validBarBounds()) return null
    val p = safeBarProgress(progress)
    fun blend(a: Float, b: Float) = a * (1f - p) + b * p
    return Rect(blend(source.left, target.left), blend(source.top, target.top),
        blend(source.right, target.right), blend(source.bottom, target.bottom)).takeIf { it.validBarBounds() }
}

/** Invert the existing uniform surface transform, rather than applying another animation. */
internal fun immersiveBarLocalPoint(point: Offset, frame: SurfaceFrame, destination: Rect): Offset? {
    if (!point.x.isFinite() || !point.y.isFinite() || !destination.validBarBounds() ||
        !frame.bounds.validBarBounds() || !frame.scale.isFinite() || frame.scale <= 0f) return null
    val local = Offset(destination.width / 2f, destination.height / 2f) +
        (point - frame.bounds.center) / frame.scale
    return local.takeIf { it.x.isFinite() && it.y.isFinite() }
}

internal fun immersiveBarRowPose(sourceArtwork: Rect, destination: Rect, frame: SurfaceFrame,
    rowHeightPx: Float, density: Float, progress: Float): ImmersiveBarRowPose {
    val target = immersiveBarTargetArtwork(destination, rowHeightPx, density) ?: return ImmersiveBarRowPose()
    val artwork = immersiveBarArtworkFrame(sourceArtwork, target, progress) ?: return ImmersiveBarRowPose()
    val center = immersiveBarLocalPoint(artwork.center, frame, destination) ?: return ImmersiveBarRowPose()
    val scale = artwork.width / (target.width * frame.scale)
    if (!scale.isFinite() || scale <= 0f) return ImmersiveBarRowPose()
    val origin = Offset(12f * density, 6f * density)
    val nativeCenter = Offset(20f * density, rowHeightPx / 2f)
    val translation = center - origin - nativeCenter * scale
    return if (translation.x.isFinite() && translation.y.isFinite()) ImmersiveBarRowPose(scale, translation)
        else ImmersiveBarRowPose()
}

/** Align the real recorded Mini artwork with that same screen-space artwork path. */
internal fun immersiveBarSourceOffset(anchor: SurfaceAnchor, sourceArtwork: Rect, sourceLayerSize: Size,
    frame: SurfaceFrame, zoom: Float, destination: Rect, targetArtwork: Rect, progress: Float): Offset {
    if (!anchor.bounds.validBarBounds() || !sourceArtwork.validBarBounds() ||
        !sourceLayerSize.width.isFinite() || !sourceLayerSize.height.isFinite() ||
        sourceLayerSize.width <= 0f || sourceLayerSize.height <= 0f || !zoom.isFinite() || zoom <= 0f)
        return Offset.Zero
    val desired = immersiveBarArtworkFrame(sourceArtwork, targetArtwork, progress) ?: return Offset.Zero
    val desiredCenter = immersiveBarLocalPoint(desired.center, frame, destination) ?: return Offset.Zero
    val recordedCenter = Offset(
        (sourceArtwork.center.x - anchor.bounds.left) * sourceLayerSize.width / anchor.bounds.width,
        (sourceArtwork.center.y - anchor.bounds.top) * sourceLayerSize.height / anchor.bounds.height,
    )
    val defaultCenter = Offset(destination.width / 2f, destination.height / 2f) +
        (recordedCenter - Offset(sourceLayerSize.width / 2f, sourceLayerSize.height / 2f)) * zoom
    val offset = desiredCenter - defaultCenter
    return offset.takeIf { it.x.isFinite() && it.y.isFinite() } ?: Offset.Zero
}

/**
 * One Home-to-immersive handoff. Root owns the actual source and the scene clock;
 * this object only projects their latest pose. It has no coroutine, timer or idle work.
 */
internal class ImmersivePlaybackBarLink {
    /** Only the Home bridge hands pixels back at p=0; catalog links keep their lease. */
    var handoffToSourceAtOrigin: Boolean = false
        private set
    var source: SurfaceAnchor? by mutableStateOf(null)
    var sourceArtwork: Rect? by mutableStateOf(null)
    var readProgress: (() -> Float)? by mutableStateOf(null)
    private var progressOwner: Any? = null

    /** A recreated transition can have the same entry id. Only its own lease may detach it. */
    fun bindProgressProvider(owner: Any, provider: (() -> Float)?, fallback: () -> Float) {
        if (provider != null) {
            progressOwner = owner
            readProgress = provider
        } else if (progressOwner === owner) {
            progressOwner = null
            readProgress = fallback
        }
    }

    /** Reserve the actual source before Navigation composes its first clock. */
    fun begin(source: SurfaceAnchor?, artwork: Rect?) {
        progressOwner = null
        handoffToSourceAtOrigin = source != null
        this.source = source
        sourceArtwork = artwork
        readProgress = if (source == null) null else ({ 0f })
    }

    /** Geometry and pixels must describe the same live Home Mini throughout return. */
    fun updateHomeSource(anchor: SurfaceAnchor) {
        if (!handoffToSourceAtOrigin || !anchor.bounds.validBarBounds() ||
            !anchor.radius.isFinite() || anchor.radius < 0f || anchor.visual?.available != true) return
        source = anchor
    }

    fun updateHomeArtwork(bounds: Rect) {
        if (handoffToSourceAtOrigin && bounds.validBarBounds()) sourceArtwork = bounds
    }

    private var destination: Rect? by mutableStateOf(null)
    private var rowHeightPx by mutableStateOf(0f)
    private var density by mutableStateOf(1f)

    /** Bind only from measurement callbacks, never while drawing the projection. */
    fun bindDestination(bounds: Rect, rowHeightPx: Float, density: Float) {
        if (!bounds.validBarBounds() || !rowHeightPx.isFinite() || rowHeightPx <= 0f ||
            !density.isFinite() || density <= 0f) return
        destination = bounds
        this.rowHeightPx = rowHeightPx
        this.density = density
    }

    fun progress(): Float = safeBarProgress(readProgress?.invoke() ?: 1f)

    fun frame(destination: Rect, radius: Float): SurfaceFrame? {
        val anchor = source ?: return null
        if (!anchor.bounds.validBarBounds() || !destination.validBarBounds() ||
            !anchor.radius.isFinite() || anchor.radius < 0f || !radius.isFinite() || radius < 0f) return null
        return surfaceFrame(anchor, destination, progress(), radius)
            .takeIf { it.bounds.validBarBounds() && it.scale.isFinite() && it.scale > 0f && it.localRadius.isFinite() }
    }

    fun sourceMagnification(anchor: SurfaceAnchor, p: Float): Float {
        val sourceArt = sourceArtwork ?: return 1f
        if (!anchor.bounds.validBarBounds() || !sourceArt.validBarBounds()) return 1f
        val target = destination?.let { immersiveBarTargetArtwork(it, rowHeightPx, density) } ?: return 1f
        val desired = immersiveBarArtworkFrame(sourceArt, target, p) ?: return 1f
        return (desired.width / sourceArt.width).takeIf { it.isFinite() }?.coerceIn(1f, 1.45f) ?: 1f
    }

    fun sourceOffset(anchor: SurfaceAnchor, frame: SurfaceFrame, zoom: Float, p: Float, destination: Rect): Offset {
        val art = sourceArtwork ?: return Offset.Zero
        val target = immersiveBarTargetArtwork(destination, rowHeightPx, density) ?: return Offset.Zero
        val layer = anchor.visual?.layer
        val layerSize = if (layer != null && !layer.isReleased && layer.size.width > 0 && layer.size.height > 0)
            Size(layer.size.width.toFloat(), layer.size.height.toFloat()) else anchor.bounds.size
        return immersiveBarSourceOffset(anchor, art, layerSize, frame, zoom, destination, target, p)
    }

    fun rowPose(destination: Rect, rowHeightPx: Float, density: Float): ImmersiveBarRowPose {
        val art = sourceArtwork ?: return ImmersiveBarRowPose()
        val frame = frame(destination, 20f * density) ?: return ImmersiveBarRowPose()
        return immersiveBarRowPose(art, destination, frame, rowHeightPx, density, progress())
    }
}

/** The existing immersive shell contracts to the real catalog Mini, on the page's clock. */
internal class ImmersiveCatalogBarHandoff(val sourceOwner: String, val sourceLinkedToHome: Boolean) {
    val link = ImmersivePlaybackBarLink().apply { readProgress = { 1f - pageProgress() } }
    var destinationOwner: String? by mutableStateOf(null)
    private var pageReader: (() -> Float)? by mutableStateOf(null)
    private var lastProgress by mutableStateOf(0f)
    var ready by mutableStateOf(false)
        private set
    private fun acceptReadyGeometry() {
        if (link.source?.visual?.available == true && link.sourceArtwork != null) ready = true
    }

    fun pageProgress(): Float = safeBarProgress(pageReader?.invoke() ?: lastProgress)
    fun bindProgress(owner: String, reader: (() -> Float)?) {
        if (owner != destinationOwner) return
        if (reader == null) lastProgress = pageProgress()
        pageReader = reader
    }
    fun bindMini(anchor: SurfaceAnchor) {
        if (anchor.bounds.validBarBounds() && anchor.visual?.available == true) link.source = anchor
        acceptReadyGeometry()
    }
    fun bindArtwork(bounds: Rect) {
        if (bounds.validBarBounds()) link.sourceArtwork = bounds
        acceptReadyGeometry()
    }
}
