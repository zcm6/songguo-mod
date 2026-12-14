package com.songguomusic.app.ui.screens.settings

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import com.songguomusic.app.ui.motion.elasticCapsuleMenuBounds
import com.songguomusic.app.ui.motion.limitedBackPreviewProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

internal data class SettingsCategoryPresentation(
    val offset: Offset,
    val aperture: Size,
    val radius: Float,
    val bodyHeight: Float,
) {
    /** Matches the rounded aperture used by the painted detail's clip. */
    fun contains(position: Offset): Boolean {
        val local = position - offset
        if (!local.x.isFinite() || !local.y.isFinite() || local.x < 0f || local.y < 0f ||
            local.x >= aperture.width || local.y >= aperture.height) return false
        val r = radius.coerceIn(0f, minOf(aperture.width, aperture.height) / 2f)
        val dx = local.x - local.x.coerceIn(r, aperture.width - r)
        val dy = local.y - local.y.coerceIn(r, aperture.height - r)
        return dx * dx + dy * dy <= r * r
    }
}

/** One presentation value owns taps, a rightward return drag and native predictive Back. */
internal class SettingsCategoryExpansionState internal constructor(
    private val scope: CoroutineScope,
    private var motion: SongMotionScheme,
    initialCategory: SettingsCategory? = null,
) {
    var category by mutableStateOf(initialCategory)
        private set
    var progress by mutableFloatStateOf(if (initialCategory == null) 0f else 1f)
        private set
    // Only the physical spring may travel beyond an endpoint. The content and
    // its input gates continue to use the bounded progress above.
    private var springProgress by mutableFloatStateOf(progress)
    internal val headingProgress: Float
        get() = if (motion.spatialMotionEnabled) springProgress else targetProgress

    internal fun glassSize(size: Size, density: Float): Size {
        val progress = headingProgress
        if (progress in 0f..1f) return size
        val resting = Rect(Offset.Zero, size)
        return elasticCapsuleMenuBounds(resting, resting, progress, density).size
    }
    var targetProgress by mutableFloatStateOf(progress)
        private set
    var isDragging by mutableStateOf(false)
        private set
    var isBackPreview by mutableStateOf(false)
        private set

    val isClosing: Boolean get() = category != null && targetProgress == 0f
    // The retired category stays painted, but an accepted return has already
    // yielded the next system Back to the parent Settings panel.
    internal val ownsBack: Boolean
        get() = !disposed && canReceiveInput && category != null && targetProgress == 1f
    internal val menuAlpha: Float get() = if (category == null) 1f else 1f - smooth(progress / .36f)
    internal val detailAlpha: Float get() = if (spatialMotionEnabled) smooth((progress - .04f) / .40f) else 1f
    private val menuVisible by derivedStateOf { menuAlpha > .001f }
    private val detailVisible by derivedStateOf { detailAlpha > 0f }
    val isMenuInteractive: Boolean
        get() = !disposed && canReceiveInput && (category == null ||
            ((isClosing || menuVisible) && !isDragging && !isBackPreview))
    val isDetailInteractive: Boolean
        get() = !disposed && canReceiveInput && category != null && detailVisible && targetProgress == 1f &&
            !isDragging && !isBackPreview
    internal val spatialMotionEnabled: Boolean get() = motion.spatialMotionEnabled

    private val rows = mutableStateMapOf<SettingsCategory, Rect>()
    private var fallbackRow: Rect? = null
    private var bodyOrigin by mutableStateOf(Offset.Zero)
    private var menuSize by mutableStateOf(Size.Zero)
    private var generation = 0L
    internal val inputRevision: Long get() = generation
    private var animation: Job? = null
    private var velocity = 0f // Animation-clock units; real release speeds are converted once.
    private var disposed = false
    private var inputAllowed by mutableStateOf(true)
    private var liveInputAllowed: () -> Boolean = { true }
    private val canReceiveInput: Boolean get() = inputAllowed && liveInputAllowed()
    private var presentationHandoff by mutableStateOf<PresentationHandoff?>(null)
    private var lastMeasurements: Measurements? = null
    private var drag: Drag? = null
    private var backStart = 1f
    private var backTime = 0L
    private var backPosition = 1f
    private var interruptedBackTarget = 1f
    private var backOwner = -1L

    private class Drag(val owner: Long, val category: SettingsCategory, val start: Float, val interruptedTarget: Float,
        val interruptedVelocity: Float) {
        var claimed = false
        var logicalProgress = start.coerceIn(0f, 1f)
    }

    private data class Measurements(val width: Float, val menuHeight: Float, val detailHeight: Float,
        val rowHeight: Float, val radius: Float)
    private data class PresentationDerivative(val offsetX: Float, val offsetY: Float, val width: Float,
        val height: Float, val radius: Float, val bodyHeight: Float)
    private data class PresentationHandoff(val frame: SettingsCategoryPresentation,
        val derivative: PresentationDerivative, val progress: Float, val target: Float)

    fun recordRow(category: SettingsCategory, rectInWindow: Rect) {
        if (rectInWindow.valid()) rows[category] = rectInWindow else rows.remove(category)
    }

    fun open(category: SettingsCategory, sourceRow: Rect? = null) {
        if (disposed || !canReceiveInput || (this.category != null && this.category != category && !isMenuInteractive)) return
        val redirect = this.category != null && this.category != category
        val handoff = if (redirect) lastMeasurements?.let {
            PresentationHandoff(presentation(it), presentationDerivative(it), progress, 1f)
        } else null
        sourceRow?.takeIf { it.valid() }?.let { recordRow(category, it) }
        if (this.category == null) {
            fallbackRow = sourceRow?.takeIf { it.valid() } ?: rows[category]
            this.category = category
            progress = 0f
            springProgress = 0f
            velocity = 0f
        } else if (redirect) {
            fallbackRow = sourceRow?.takeIf { it.valid() } ?: rows[category]
            this.category = category
            presentationHandoff = handoff
        }
        settle(1f)
    }

    fun close() {
        if (category != null && !disposed) settle(0f)
    }

    fun reset() {
        if (disposed) return
        interrupt()
        finish(generation, 0f)
    }

    fun beginBackPreview() {
        if (!ownsBack) return
        interrupt()
        backOwner = generation
        backStart = springProgress
        backPosition = springProgress
        backTime = System.nanoTime()
        interruptedBackTarget = targetProgress
        isBackPreview = true
    }

    fun previewBack(fraction: Float) {
        if (!isBackPreview || backOwner != generation || disposed || !fraction.isFinite()) return
        val next = backStart * (1f - limitedBackPreviewProgress(fraction))
        val now = System.nanoTime()
        val seconds = (now - backTime) / 1_000_000_000f
        if (seconds > 0f && seconds <= .12f) {
            velocity = animationVelocity((next - backPosition) / seconds)
        } else velocity = 0f
        backTime = now
        backPosition = next
        if (motion.spatialMotionEnabled) {
            progress = next.coerceIn(0f, 1f)
            springProgress = next
        }
    }

    fun cancelBackPreview() {
        if (isBackPreview && backOwner == generation && !disposed) settle(interruptedBackTarget)
    }

    fun commitBackPreview() {
        if (isBackPreview && backOwner == generation && ownsBack) close()
    }

    internal fun recordBodyOrigin(origin: Offset) { bodyOrigin = origin }
    internal fun recordMenuSize(size: Size) { menuSize = size }

    internal fun measureBodyHeight(width: Float, menuHeight: Float, detailHeight: Float,
        rowHeight: Float, radius: Float, wrapDetailHeight: Boolean): Float {
        val measured = Measurements(width, menuHeight, detailHeight, rowHeight, radius)
        lastMeasurements = measured
        return if (wrapDetailHeight) presentation(measured).bodyHeight else menuHeight
    }

    /** The same measured frame drives layout and paint; redirecting changes only its destination. */
    internal fun presentation(width: Float, menuHeight: Float, detailHeight: Float,
        rowHeight: Float, radius: Float): SettingsCategoryPresentation =
        Measurements(width, menuHeight, detailHeight, rowHeight, radius).let {
            lastMeasurements = it
            presentation(it)
        }

    internal fun detailPresentation(size: Size, rowHeight: Float, radius: Float): SettingsCategoryPresentation =
        presentation(size.width, menuSize.height.takeIf { it > 0f } ?: size.height, size.height, rowHeight, radius)

    private fun presentation(measured: Measurements): SettingsCategoryPresentation {
        val p = if (spatialMotionEnabled) progress else if (category == null) 0f else 1f
        val handoff = presentationHandoff ?: return canonicalPresentation(measured, p)
        val target = canonicalPresentation(measured, handoff.target)
        val span = (handoff.target - handoff.progress).toDouble()
        if (span == 0.0) return target
        // Negative fractions are intentional while the old physical velocity
        // briefly carries the presentation away from its newly requested target.
        val fraction = (p - handoff.progress).toDouble() / span
        fun channel(from: Float, to: Float, slope: Float, minimum: Float? = null): Float {
            val raw = hermiteValue(from, to, slope, span, fraction)
            val finite = raw.toFloat().takeIf { it.isFinite() } ?: from
            return if (minimum == null) finite else finite.coerceAtLeast(minimum)
        }
        return SettingsCategoryPresentation(
            Offset(channel(handoff.frame.offset.x, target.offset.x, handoff.derivative.offsetX),
                channel(handoff.frame.offset.y, target.offset.y, handoff.derivative.offsetY)),
            Size(channel(handoff.frame.aperture.width, target.aperture.width, handoff.derivative.width, 1f),
                channel(handoff.frame.aperture.height, target.aperture.height, handoff.derivative.height, 1f)),
            channel(handoff.frame.radius, target.radius, handoff.derivative.radius, 0f),
            channel(handoff.frame.bodyHeight, target.bodyHeight, handoff.derivative.bodyHeight, 1f),
        )
    }

    private fun canonicalPresentation(measured: Measurements, value: Float): SettingsCategoryPresentation {
        val source = sourceRect(measured.width, measured.rowHeight)
        return SettingsCategoryPresentation(
            Offset(source.left * (1f - value), source.top * (1f - value)),
            Size(blend(source.width, measured.width, value), blend(source.height, measured.detailHeight, value)),
            measured.radius * (1f - value), blend(measured.menuHeight, measured.detailHeight, value),
        )
    }

    /** d(painted geometry)/dp, so the unchanged progress velocity also preserves geometry velocity. */
    private fun presentationDerivative(measured: Measurements): PresentationDerivative {
        val handoff = presentationHandoff
        if (handoff == null) {
            val source = sourceRect(measured.width, measured.rowHeight)
            return PresentationDerivative(-source.left, -source.top, measured.width - source.width,
                measured.detailHeight - source.height, -measured.radius, measured.detailHeight - measured.menuHeight)
        }
        val span = (handoff.target - handoff.progress).toDouble()
        if (span == 0.0) return PresentationDerivative(0f, 0f, 0f, 0f, 0f, 0f)
        val fraction = (progress - handoff.progress).toDouble() / span
        val target = canonicalPresentation(measured, handoff.target)
        fun channel(from: Float, to: Float, slope: Float, minimum: Float? = null): Float {
            val raw = hermiteValue(from, to, slope, span, fraction)
            if (!raw.toFloat().isFinite() || (minimum != null && raw <= minimum)) return 0f
            return hermiteDerivative(from, to, slope, span, fraction).toFloat().takeIf { it.isFinite() } ?: 0f
        }
        return PresentationDerivative(
            channel(handoff.frame.offset.x, target.offset.x, handoff.derivative.offsetX),
            channel(handoff.frame.offset.y, target.offset.y, handoff.derivative.offsetY),
            channel(handoff.frame.aperture.width, target.aperture.width, handoff.derivative.width, 1f),
            channel(handoff.frame.aperture.height, target.aperture.height, handoff.derivative.height, 1f),
            channel(handoff.frame.radius, target.radius, handoff.derivative.radius, 0f),
            channel(handoff.frame.bodyHeight, target.bodyHeight, handoff.derivative.bodyHeight, 1f),
        )
    }

    private fun hermiteValue(from: Float, target: Float, slope: Float, span: Double, fraction: Double): Double {
        val position = fraction * fraction * (3.0 - 2.0 * fraction)
        val tangent = fraction * (fraction - 1.0) * (fraction - 1.0)
        return from.toDouble() + position * (target.toDouble() - from) + tangent * span * slope
    }

    private fun hermiteDerivative(from: Float, target: Float, slope: Float, span: Double, fraction: Double): Double {
        val position = 6.0 * fraction * (1.0 - fraction)
        val tangent = 3.0 * fraction * fraction - 4.0 * fraction + 1.0
        return (position * (target.toDouble() - from) + tangent * span * slope) / span
    }

    internal fun activateReturningMenu(owner: Long, selected: SettingsCategory): Boolean {
        val request = drag?.takeIf { it.owner == owner && it.owner == generation && !it.claimed } ?: return false
        if (request.category != category || !isMenuInteractive) return false
        open(selected)
        return category == selected && targetProgress == 1f
    }

    internal fun updateInputAllowed(allowed: Boolean) {
        if (disposed || inputAllowed == allowed) return
        inputAllowed = allowed
        if (!allowed) drag?.let { request ->
            velocity = request.interruptedVelocity
            settle(request.interruptedTarget)
        }
        if (!allowed && isBackPreview) settle(interruptedBackTarget)
    }

    /** Reads the parent's gesture ownership immediately, before the next composition. */
    internal fun updateLiveInputAllowed(allowed: () -> Boolean) { liveInputAllowed = allowed }

    /** Read live row geometry: scrolling/configuration changes never return to a stale row. */
    internal fun sourceRect(width: Float, fallbackHeight: Float): Rect {
        val selected = category
        val live = selected?.let { rows[it] } ?: fallbackRow
        val local = live?.translate(-bodyOrigin)
        val fullMenu = Rect(0f, 0f, width, menuSize.height.takeIf { it > 0f } ?: fallbackHeight)
        return local?.takeIf { it.valid() && it.overlaps(fullMenu) }?.intersect(fullMenu)
            ?.takeIf { it.valid() }
            ?: Rect(0f, 0f, width, fallbackHeight.coerceAtMost(fullMenu.height).coerceAtLeast(1f))
    }

    internal fun beginDrag(): Long? {
        val selected = category ?: return null
        if (disposed || !canReceiveInput) return null
        val oldTarget = targetProgress
        val oldVelocity = velocity
        interrupt()
        return generation.also { drag = Drag(it, selected, springProgress, oldTarget, oldVelocity) }
    }

    internal fun claimDrag(owner: Long) {
        val request = drag?.takeIf { it.owner == owner } ?: return
        request.claimed = true
        isDragging = true
        velocity = 0f
    }

    internal fun dragTo(owner: Long, distancePx: Float, travelPx: Float) {
        val request = drag?.takeIf { it.owner == owner && it.claimed } ?: return
        val next = request.start - distancePx / travelPx.coerceAtLeast(1f)
        request.logicalProgress = next.coerceIn(0f, 1f)
        if (motion.spatialMotionEnabled) {
            progress = request.logicalProgress
            // On a regrab, begin at the visible outline and let the finger
            // recover residual spring travel before reentering the normal range.
            springProgress = next.coerceIn(minOf(0f, request.start), maxOf(1f, request.start))
        }
    }

    internal fun endDrag(owner: Long, velocityPx: Float, travelPx: Float, cancelled: Boolean) {
        val request = drag?.takeIf { it.owner == owner } ?: return
        if (!request.claimed) {
            velocity = request.interruptedVelocity
            settle(request.interruptedTarget)
        } else if (cancelled) {
            velocity = 0f
            settle(1f)
        } else {
            val physicalSpeed = -velocityPx / travelPx.coerceAtLeast(1f)
            velocity = animationVelocity(physicalSpeed)
            val projected = request.logicalProgress + physicalSpeed.coerceIn(-8f, 8f) * .16f
            settle(if (projected < .55f) 0f else 1f)
        }
    }

    internal fun updateMotion(motion: SongMotionScheme) {
        if (this.motion == motion || disposed) return
        this.motion = motion
        // A finger owns its presentation; policy changes retime only an existing response.
        if (animation?.isActive == true && drag == null && !isBackPreview) settle(targetProgress)
    }

    internal fun dispose() {
        disposed = true
        interrupt()
    }

    private fun interrupt() {
        generation++
        animation?.cancel()
        animation = null
        drag = null
        isDragging = false
        isBackPreview = false
    }

    private fun animationVelocity(physical: Float): Float =
        if (!physical.isFinite() || !motion.spatialMotionEnabled) 0f
        else physical.coerceIn(-8f, 8f) * motion.systemDurationScale

    private fun finish(owner: Long, target: Float) {
        if (disposed || owner != generation) return
        progress = target
        springProgress = target
        targetProgress = target
        velocity = 0f
        animation = null
        presentationHandoff = null
        if (target == 0f) {
            category = null
            fallbackRow = null
        }
    }

    private fun settle(target: Float) {
        if (disposed || category == null) return
        if (presentationHandoff?.target?.let { it != target } == true) {
            presentationHandoff = lastMeasurements?.let {
                PresentationHandoff(presentation(it), presentationDerivative(it), progress, target)
            }
        }
        interrupt()
        targetProgress = target
        val owner = generation
        val resting = springProgress == target && velocity == 0f
        if (!motion.spatialMotionEnabled || resting) {
            finish(owner, target)
            return
        }
        val initial = springProgress
        val initialVelocity = velocity
        animation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            AnimationState(initial, initialVelocity = initialVelocity).animateTo(
                targetValue = target,
                animationSpec = motion.capsuleSurface(opening = target > .5f),
            ) {
                if (owner == generation && !disposed) {
                    progress = value.coerceIn(0f, 1f)
                    springProgress = value
                    this@SettingsCategoryExpansionState.velocity = this.velocity
                }
            }
            finish(owner, target)
        }
    }
}

@Composable
internal fun rememberSettingsCategoryExpansion(): SettingsCategoryExpansionState {
    val scope = rememberCoroutineScope()
    val motion = LocalSongMotion.current
    val state = remember(scope) { SettingsCategoryExpansionState(scope, motion) }
    SideEffect { state.updateMotion(motion) }
    DisposableEffect(state) { onDispose { state.dispose() } }
    return state
}

/** Remeasure just the empty glass around the top anchor. Text and input keep their native layout. */
internal fun Modifier.settingsCategoryGlassRebound(state: SettingsCategoryExpansionState): Modifier =
    layout { measurable, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val size = state.glassSize(Size(width.toFloat(), height.toFloat()), density)
        val glass = measurable.measure(Constraints.fixed(size.width.roundToInt(), size.height.roundToInt()))
        layout(width, height) {
            glass.place((width - glass.width) / 2, 0)
        }
    }.testTag("settings_glass_outline")

/** The parent glass/window never leaves composition. Both paths use this measured row aperture. */
@Composable
internal fun SettingsCategoryExpansion(
    state: SettingsCategoryExpansionState,
    modifier: Modifier = Modifier,
    inputEnabled: Boolean = true,
    returnDragEnabled: Boolean = true,
    wrapDetailHeight: Boolean = false,
    menuMaxBottomReservePx: Int = 0,
    menu: @Composable () -> Unit,
    detail: @Composable (SettingsCategory) -> Unit,
) {
    val density = LocalDensity.current
    val rowHeight = with(density) { 72.dp.toPx() }
    val radius = with(density) { 22.dp.toPx() }
    val selected = state.category
    val menuInteractive by remember(state) { derivedStateOf { state.isMenuInteractive } }
    val detailInteractive by remember(state) { derivedStateOf { state.isDetailInteractive } }
    SideEffect { state.updateInputAllowed(inputEnabled) }
    Layout(
        modifier = modifier.clipToBounds()
            .onGloballyPositioned { state.recordBodyOrigin(it.positionInWindow()) }
            .then(if (inputEnabled) Modifier else Modifier.clearAndSetSemantics { })
            .settingsReturnDrag(state, inputEnabled && returnDragEnabled),
        content = {
            SettingsCategoryInputPlane(inputActive = { state.isMenuInteractive },
                modifier = Modifier.fillMaxWidth()
                .then(if (menuInteractive) Modifier else Modifier.clearAndSetSemantics { })
                .graphicsLayer {
                    alpha = state.menuAlpha
                }) { menu() }
            if (selected != null) {
                SettingsCategoryInputPlane(inputActive = { state.isDetailInteractive },
                    modifier = Modifier.fillMaxWidth()
                    .then(if (detailInteractive) Modifier else Modifier.clearAndSetSemantics { })
                    .graphicsLayer {
                        val p = if (state.spatialMotionEnabled) state.progress else 1f
                        val frame = state.detailPresentation(size, rowHeight, radius)
                        translationX = frame.offset.x
                        translationY = frame.offset.y
                        alpha = state.detailAlpha
                        // A value shape invalidates the platform outline cache each changed pose.
                        // A remembered Shape reading mutable progress could keep its first outline.
                        shape = SettingsApertureShape(
                            frame.aperture, frame.radius,
                        )
                        clip = p < 1f
                    }) { detail(selected) }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val children = constraints.copy(minWidth = width)
        val menuMaxHeight = if (wrapDetailHeight && constraints.hasBoundedHeight && menuMaxBottomReservePx > 0) {
            (children.maxHeight - menuMaxBottomReservePx).coerceAtLeast(1)
        } else {
            children.maxHeight
        }
        val menuConstraints = if (wrapDetailHeight) {
            children.copy(minHeight = 0, maxHeight = menuMaxHeight)
        } else {
            children
        }
        val menuPlaceable = measurables.first().measure(menuConstraints)
        // Each subpage card adapts statically to its own content ONLY when switching categories
        // (never resizing during scroll): short subpages wrap to their content; tall scrollable
        // subpages fill the full static card height down above the collapsed MiniPlayer.
        val detailConstraints = if (wrapDetailHeight) children.copy(minHeight = 0)
            else children.copy(minHeight = menuPlaceable.height, maxHeight = menuPlaceable.height)
        val detailPlaceable = measurables.getOrNull(1)?.measure(detailConstraints)
        state.recordMenuSize(Size(menuPlaceable.width.toFloat(), menuPlaceable.height.toFloat()))
        val bodyHeight = state.measureBodyHeight(width.toFloat(), menuPlaceable.height.toFloat(),
            (detailPlaceable?.height ?: menuPlaceable.height).toFloat(), rowHeight, radius, wrapDetailHeight)
        layout(width, constraints.constrainHeight(bodyHeight.roundToInt())) {
            menuPlaceable.placeRelative(0, 0)
            detailPlaceable?.placeRelative(0, 0)
        }
    }
}

private data class SettingsApertureShape(val aperture: Size, val radiusPx: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val radius = radiusPx.coerceAtMost(aperture.width / 2f).coerceAtMost(aperture.height / 2f)
        return Outline.Rounded(RoundRect(Rect(Offset.Zero, aperture), CornerRadius(radius)))
    }
}

/** Retain foreground pixels without retaining the retired body's native input subtree. */
@Composable
private fun SettingsCategoryInputPlane(
    inputActive: () -> Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val layer = rememberGraphicsLayer()
    var hasRecorded by remember(layer) { mutableStateOf(false) }
    val currentInputActive by rememberUpdatedState(inputActive)
    Layout(modifier = modifier.drawWithContent {
        // An active producer records first; this pointer-free parent paints once.
        // The shared outer glass remains live and is not part of this sharp record.
        drawContent()
        if (!layer.isReleased && layer.size.width > 0 && layer.size.height > 0) drawLayer(layer)
    }, content = {
        Box(Modifier.drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            if (!hasRecorded && layer.size.width > 0 && layer.size.height > 0) {
                hasRecorded = true
            }
        }) { content() }
    }) { measurables, constraints ->
        val body = measurables.single().measure(constraints)
        layout(body.width, body.height) {
            // If Settings enters for the first time while already covered (e.g. Account card opened
            // mid-transition), place once to record its initial pixels so the glass card never blanks.
            if (currentInputActive() || !hasRecorded) body.place(0, 0)
        }
    }
}

private fun Modifier.settingsReturnDrag(state: SettingsCategoryExpansionState, inputEnabled: Boolean): Modifier =
    pointerInput(state, inputEnabled) {
    if (!inputEnabled) return@pointerInput
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.isConsumed) return@awaitEachGesture
        val observedCategory = state.category ?: return@awaitEachGesture
        val observedRevision = state.inputRevision
        var owner: Long? = null
        val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
        val travel = size.width.toFloat().coerceAtLeast(1f)
        var claimed = false
        var completed = false
        var direction = 1f
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id }
                    ?: break
                val total = change.position - down.position
                tracker.addPosition(change.uptimeMillis, change.position)
                if (event.changes.count { it.pressed } > 1) break
                if (!change.pressed) {
                    if (claimed) change.consume()
                    val speed = tracker.calculateVelocity().x.takeIf { it.isFinite() } ?: 0f
                    owner?.let { state.endDrag(it, speed, travel, cancelled = false) }
                    completed = true
                    break
                }
                if (!claimed) {
                    val slop = viewConfiguration.touchSlop
                    if (abs(total.y) > slop && abs(total.y) >= abs(total.x)) break
                    if (abs(total.x) <= slop || abs(total.x) <= abs(total.y) * 1.2f) continue
                    // A leftward pull can reverse a closing/partly open presentation.
                    if (total.x < 0f && state.progress >= 1f) break
                    // Sliders and scrollable children receive the first horizontal sample.
                    val childEvent = awaitPointerEvent(PointerEventPass.Final)
                    if (childEvent.changes.firstOrNull { it.id == down.id }?.isConsumed != false) break
                    if (state.category != observedCategory || state.inputRevision != observedRevision) break
                    val contact = state.beginDrag() ?: break
                    owner = contact
                    direction = sign(total.x)
                    state.claimDrag(contact)
                    claimed = true
                }
                change.consume()
                owner?.let { state.dragTo(it, total.x - direction * viewConfiguration.touchSlop, travel) }
            }
        } finally {
            if (!completed) owner?.let { state.endDrag(it, 0f, travel, cancelled = claimed) }
        }
    }
}

private fun Rect.valid(): Boolean = width > 0f && height > 0f &&
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()
private fun blend(start: Float, end: Float, progress: Float): Float = start + (end - start) * progress
private fun smooth(value: Float): Float = value.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
