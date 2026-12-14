/*
 * Scoped adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * Derived from GlassPopoverGeometry.kt, GlassOpticalField.kt,
 * AnchoredGlassCard.kt and MusicPopoverSources.kt. See the retained
 * app/src/main/assets/licenses/Glass-Island-1.4-SONG-chrome-Apache-2.0.txt.
 * SONG integration: pure seekable policy; input ownership and animation clocks
 * remain with the existing surface owner.
 */
package com.songguomusic.app.ui.motion

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The attached source edge remains the spatial origin of this one live shell. */
internal data class ReferenceCardMorphGeometry(
    val anchor: Rect,
    val target: Rect,
    val opensUp: Boolean,
    val attachedRight: Boolean,
) {
    /**
     * Width leads height slightly. Both axes depend on the same presentation
     * progress, so closing and a mid-flight reversal retrace the same surface.
     * The renderer measures this rectangle; it must not scale the final text.
     */
    fun surfaceAt(progress: Float): Rect {
        val p = referenceCardProgress(progress)
        if (p <= 0f) return anchor
        if (p >= 1f) return target
        val shoulder = p * (1f - p)
        val width = referenceCardMix(anchor.width, target.width, p + .12f * shoulder)
        val height = referenceCardMix(anchor.height, target.height, p - .08f * shoulder)
        val attachedX = if (attachedRight) referenceCardMix(anchor.right, target.right, p)
            else referenceCardMix(anchor.left, target.left, p)
        val attachedY = if (opensUp) referenceCardMix(anchor.bottom, target.bottom, p)
            else referenceCardMix(anchor.top, target.top, p)
        val left = if (attachedRight) attachedX - width else attachedX
        val top = if (opensUp) attachedY - height else attachedY
        return Rect(left, top, left + width, top + height)
    }
}

/** The renderer and its regression share this native-scale final-canvas frame. */
internal fun referenceCardMorphFrame(anchor: SurfaceAnchor, destination: Rect,
    progress: Float, radius: Float, density: Float): SurfaceFrame {
    val bounds = referenceCardGeometry(anchor, destination).surfaceAt(progress)
    val center = androidx.compose.ui.geometry.Offset(destination.width / 2f, destination.height / 2f)
    val half = androidx.compose.ui.geometry.Offset(bounds.width / 2f, bounds.height / 2f)
    return SurfaceFrame(bounds, 1f, Rect(center - half, center + half),
        referenceCardMorphRadius(bounds.size, progress, density, radius / density))
}

private fun referenceCardGeometry(anchor: SurfaceAnchor, destination: Rect): ReferenceCardMorphGeometry =
    ReferenceCardMorphGeometry(anchor.bounds, destination, anchor.center.y >= destination.center.y,
        anchor.center.x >= destination.center.x)

internal fun anchoredSearchCardBounds(anchor: SurfaceAnchor, destination: Rect,
    progress: Float, density: Float): Rect {
    val live = referenceCardGeometry(anchor, destination).surfaceAt(progress)
    val growth = (destination.height - anchor.bounds.height).coerceAtLeast(0f)
    val stretch = growth * .055f * anchoredSearchGlassFlow(progress)
    // Continue surfaceAt's height slope beyond either endpoint, then ease into the
    // travel limit. A hard cap freezes tall cards for several frames at the peak.
    val overtravel = capsuleOvertravel(progress)
    val travel = overtravel * growth * if (overtravel > 0f) 1.08f else .92f
    val limit = if (overtravel > 0f) 12f * density else minOf(2.4f * density, live.height * .1f)
    val ratio = if (limit > 0f) travel / limit else 0f
    val rebound = if (limit > 0f) travel / sqrt(1f + ratio * ratio) else 0f
    return Rect(live.left, live.top, live.right, live.bottom - stretch + rebound)
}

/** The lower corners and the real backdrop bulge together while the neck is stretching. */
internal fun anchoredSearchGlassFlow(progress: Float): Float =
    referenceCardSmoothPhase(progress, .10f, .40f) *
        (1f - referenceCardSmoothPhase(progress, .58f, .96f))

internal fun anchoredSearchLowerCorner(radius: Float, height: Float, width: Float,
    progress: Float, density: Float): Float =
    (radius + 34f * density * anchoredSearchGlassFlow(progress))
        .coerceIn(0f, minOf(height, width).coerceAtLeast(0f) / 2f)

internal fun searchCardOpeningSpring(motion: SongMotionScheme) =
    motion.spatialSpring(dampingRatio = .71f, stiffness = 390f, visibilityThreshold = .001f)

/** The anchored side holds while the free edges overshoot the card and compress on return. */
internal fun elasticCapsuleMenuBounds(
    anchor: Rect,
    destination: Rect,
    progress: Float,
    density: Float,
    bottomDocked: Boolean = false,
): Rect {
    val opensUp = anchor.center.y >= destination.center.y
    val attachedRight = anchor.center.x >= destination.center.x
    val base = ReferenceCardMorphGeometry(anchor, destination, opensUp, attachedRight).surfaceAt(progress)
    val travel = capsuleOvertravel(progress)
    val widthChange = (travel * maxOf(base.width, 128f * density)).coerceIn(-6f * density, 10f * density)
    // Even a single-row strip needs a readable shoulder. Tall cards use their
    // own height, with bounded travel around the measured resting rectangle.
    val heightRate = maxOf(base.height, (if (travel > 0f) 180f else 224f) * density)
    val heightChange = (travel * heightRate).coerceIn(-6f * density, 13f * density)
    // A full-width sheet has room for the rebound above its upper edge.
    if (bottomDocked && travel > 0f) {
        return Rect(base.left, base.top - heightChange, base.right, base.bottom)
    }
    val width = (base.width + widthChange).coerceAtLeast(1f)
    val height = (base.height + heightChange).coerceAtLeast(1f)
    val left = if (attachedRight) base.right - width else base.left
    val top = if (opensUp) base.bottom - height else base.top
    return Rect(left, top, left + width, top + height)
}

/** The field uses its available width at rest, so opening rebound uses height. */
internal fun ReferenceCardMorphGeometry.elasticSearchSurfaceAt(progress: Float, density: Float): Rect {
    val base = surfaceAt(progress)
    val travel = capsuleOvertravel(progress)
    val height = (base.height + (travel * 196f * density).coerceIn(-4f * density, 6f * density))
        .coerceAtLeast(1f)
    val left = (base.left + (-travel * 172f * density).coerceIn(0f, 5f * density))
        .coerceAtMost(base.right - 1f)
    return Rect(left, base.center.y - height / 2f, base.right, base.center.y + height / 2f)
}

private fun capsuleOvertravel(progress: Float): Float =
    if (progress.isFinite()) progress - progress.coerceIn(0f, 1f) else 0f

/** AnchoredGlassCard's isMenu=false branch: reveal fixed final content through a growing panel. */
internal fun referencePanelMorphFrame(anchor: SurfaceAnchor, destination: Rect,
    progress: Float, radius: Float): SurfaceFrame {
    val p = referenceCardProgress(progress)
    fun edge(a: Float, b: Float) = referenceCardMix(a, b, p)
    val bounds = Rect(edge(anchor.bounds.left, destination.left), edge(anchor.bounds.top, destination.top),
        edge(anchor.bounds.right, destination.right), edge(anchor.bounds.bottom, destination.bottom))
    val center = androidx.compose.ui.geometry.Offset(destination.width / 2f, destination.height / 2f)
    val half = androidx.compose.ui.geometry.Offset(bounds.width / 2f, bounds.height / 2f)
    return SurfaceFrame(bounds, 1f, Rect(center - half, center + half),
        referenceCardMix(anchor.bounds.size.minDimension / 2f, radius, p).coerceIn(0f, bounds.size.minDimension / 2f))
}

internal fun referencePanelBodyOffset(destination: Rect, live: Rect) = destination.center - live.center

/** AnchoredGlassCard's panel target: the original control corner stays attached. */
internal fun referenceAnchoredCardTarget(anchor: Rect, safe: Rect,
    preferredWidth: Float, preferredHeight: Float): Rect {
    val width = min(preferredWidth, safe.width).coerceAtLeast(1f)
    val height = min(preferredHeight, safe.height).coerceAtLeast(1f)
    val left = (if (anchor.center.x >= safe.center.x) anchor.right - width else anchor.left)
        .coerceIn(safe.left, (safe.right - width).coerceAtLeast(safe.left))
    val below = safe.bottom - anchor.top
    val above = anchor.bottom - safe.top
    val top = (if (below >= height || below >= above) anchor.top else anchor.bottom - height)
        .coerceIn(safe.top, (safe.bottom - height).coerceAtLeast(safe.top))
    return Rect(left, top, left + width, top + height)
}

internal fun referencePanelOpticalThickness(progress: Float, velocity: Float): Float =
    1f + .25f * sin(referenceCardProgress(progress) * PI.toFloat()) +
        .025f * kotlin.math.abs(velocity.takeIf { it.isFinite() } ?: 0f).coerceAtMost(4f)

/** Align the source icon with the nearest menu row/icon column inside the safe viewport. */
internal fun referenceCardMorphTarget(
    anchor: Rect,
    safe: Rect,
    width: Float,
    height: Float,
    preferUp: Boolean = true,
    iconInset: Float = anchor.width * .64f,
    rowInset: Float = anchor.height * .64f,
): ReferenceCardMorphGeometry {
    val targetWidth = min(width, safe.width).coerceAtLeast(1f)
    val targetHeight = min(height, safe.height).coerceAtLeast(1f)
    val roomAbove = anchor.center.y + rowInset - safe.top
    val roomBelow = safe.bottom - (anchor.center.y - rowInset)
    val opensUp = when {
        preferUp && roomAbove >= targetHeight -> true
        !preferUp && roomBelow >= targetHeight -> false
        roomAbove >= targetHeight -> true
        roomBelow >= targetHeight -> false
        else -> roomAbove >= roomBelow
    }
    val attachedRight = anchor.center.x >= safe.center.x
    val preferredLeft = if (attachedRight) anchor.center.x + iconInset - targetWidth
        else anchor.center.x - iconInset
    val preferredTop = if (opensUp) anchor.center.y + rowInset - targetHeight
        else anchor.center.y - rowInset
    val left = preferredLeft.coerceIn(safe.left, (safe.right - targetWidth).coerceAtLeast(safe.left))
    val top = preferredTop.coerceIn(safe.top, (safe.bottom - targetHeight).coerceAtLeast(safe.top))
    return ReferenceCardMorphGeometry(anchor, Rect(left, top, left + targetWidth, top + targetHeight),
        opensUp, attachedRight)
}

/** Menu corner transition follows the actual optical size, never a padded allocation. */
internal fun referenceCardMorphRadius(
    liveSize: Size,
    progress: Float,
    density: Float,
    expandedRadiusDp: Float = 30f,
): Float {
    val half = liveSize.minDimension.coerceAtLeast(0f) / 2f
    return referenceCardMix(half, expandedRadiusDp * density,
        referenceCardSmoothPhase(progress, .30f, 1f)).coerceIn(0f, half)
}

/** Source glyph stays native size and exits while the real body opens around it. */
internal fun referenceCardSourceIconAlpha(progress: Float): Float =
    1f - referenceCardSmoothPhase(progress, .04f, .30f)

internal fun referenceCardContentAlpha(progress: Float): Float =
    referenceCardSmoothPhase(progress, .10f, .45f)

/** Two fixed material recipes briefly blend instead of changing blur kernels every frame. */
internal fun referenceCardMaterialMix(progress: Float): Float =
    referenceCardSmoothPhase(progress, 0f, .52f)

internal fun referenceCardOpticalThickness(progress: Float): Float {
    val p = referenceCardProgress(progress)
    return 1f + .15f * referenceCardSmoothPhase(p) + .12f * sin(p * PI.toFloat())
}

internal fun referenceCardOpticalBevelDp(progress: Float): Float =
    11f + referenceCardMaterialMix(progress)

internal fun referenceCardOpticalMagnification(progress: Float): Float =
    .006f + .004f * referenceCardMaterialMix(progress)

/** One temporary field for both transmitted glass and the foreground; absent at rest. */
internal fun referenceCardOpticalBulge(progress: Float): Float {
    val p = referenceCardProgress(progress)
    return referenceCardSmoothPhase(p, .04f, .22f) *
        (1f - referenceCardSmoothPhase(p, .58f, .985f))
}

/** Source and expanded shell use the same shadow renderer with a nonzero source endpoint. */
internal fun referenceCardShadowElevationDp(progress: Float, expandedElevationDp: Float = 12f): Float =
    referenceCardMix(6f, expandedElevationDp, referenceCardSmoothPhase(progress))

internal fun referenceCardSmoothPhase(progress: Float, start: Float = 0f, end: Float = 1f): Float {
    val p = ((referenceCardProgress(progress) - start) / (end - start)).coerceIn(0f, 1f)
    return p * p * (3f - 2f * p)
}

private fun referenceCardProgress(progress: Float): Float =
    if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f

private fun referenceCardMix(from: Float, to: Float, progress: Float): Float =
    from + (to - from) * progress
