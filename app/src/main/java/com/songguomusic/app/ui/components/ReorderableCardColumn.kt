package com.songguomusic.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.zIndex
import com.songguomusic.app.ui.motion.CardSlot
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.ReorderReleaseMotion
import com.songguomusic.app.ui.motion.ReorderSessionOwner
import com.songguomusic.app.ui.motion.cardDropIndex
import com.songguomusic.app.ui.motion.cardSlots
import com.songguomusic.app.ui.motion.consumeReorderRelease
import com.songguomusic.app.ui.motion.movedCard
import com.songguomusic.app.ui.motion.reorderAnimationVelocity
import com.songguomusic.app.ui.motion.reorderCatchIndex
import com.songguomusic.app.ui.motion.reorderCommit
import com.songguomusic.app.ui.motion.settleReorderPosition
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

private data class CardDrag<K>(
    val epoch: Any,
    val key: K,
    val original: List<K>,
    val from: Int,
    val target: Int,
    val startTop: Float,
    val startLeft: Float,
    val startPointer: Offset,
    val pointer: Offset,
    val startScroll: Float,
    val lift: State<Float>?,
    val dropActivated: Boolean = false,
    val releaseTop: Float? = null,
    val releaseLeft: Float = 0f,
    val releaseVelocity: Float = 0f,
    val droppedOutside: Boolean = false,
)

private class CardColumnCoordinates {
    var layout: LayoutCoordinates? = null
}

internal data class CardColumnDropPreview<K : Any>(val key: K, val index: Int, val heightPx: Int)

internal fun cardColumnDropOffset(index: Int, movingIndex: Float, extent: Float): Float =
    (index + 1f - movingIndex).coerceIn(0f, 1f) * extent

internal data class CardColumnGap(val top: Float, val height: Float, val share: Float)

/** Between slots the available space is split around the passing card. Keep the outline inside it. */
internal fun cardColumnVisibleGap(slots: List<CardSlot>, spacing: Float, movingIndex: Float, extent: Float): CardColumnGap {
    val slot = movingIndex.roundToInt().coerceIn(0, slots.size)
    val slotTop = slots.getOrNull(slot)?.top ?: slots.lastOrNull()?.let { it.top + it.height + spacing } ?: 0f
    val above = if (slot == 0) 0f else cardColumnDropOffset(slot - 1, movingIndex, 1f)
    val below = if (slot == slots.size) 1f else cardColumnDropOffset(slot, movingIndex, 1f)
    return CardColumnGap(slotTop + above * extent, (below - above) * extent, below - above)
}

private fun cardLiftScale(lift: Float): Float = 1f + 0.012f * lift

private fun <K : Any> cardColumnMeasuredHeights(heights: Map<K, Int>, preview: CardColumnDropPreview<K>?): Map<K, Int> =
    if (preview != null && (heights[preview.key] ?: 0) == 0) heights + (preview.key to preview.heightPx) else heights

internal fun <K : Any> cardColumnDropSlots(
    keys: List<K>,
    heights: Map<K, Int>,
    spacing: Float,
    preview: CardColumnDropPreview<K>,
): Map<K, CardSlot> {
    if (preview.key in keys) return cardSlots(keys, cardColumnMeasuredHeights(heights, preview), spacing)
    val ordered = keys.toMutableList().apply { add(preview.index.coerceIn(0, size), preview.key) }
    return cardSlots(ordered, heights + (preview.key to preview.heightPx), spacing)
}

/**
 * Small, measured card groups. During a drag only the visual slots change; persistence happens
 * once at release. Absolute animated positions survive the repository's eventual order update.
 */
@Composable
internal fun <T, K : Any> ReorderableCardColumn(
    items: List<T>,
    itemKey: (T) -> K,
    spacing: Dp,
    shape: Shape,
    onMove: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    dragWholeCard: Boolean = false,
    autoScrollCompensation: () -> Float = { 0f },
    onDragPositionInWindow: (Float) -> Unit = {},
    reorderEnabled: Boolean = true,
    dragHandleOnDown: Boolean = false,
    editWiggle: Boolean = false,
    canCatchOnDown: Boolean = true,
    liftShadow: Boolean = true,
    onCardDragStarted: (() -> Unit)? = null,
    onCardDragBounds: (Rect?) -> Unit = {},
    onCardDrop: (T, Rect) -> Boolean = { _, _ -> false },
    externalDropPreview: CardColumnDropPreview<K>? = null,
    externalDropPreviewContent: @Composable (K) -> Unit = {},
    content: @Composable (item: T, index: Int, handle: Modifier, lifted: Boolean) -> Unit,
) {
    val keys = items.map(itemKey)
    val heights = remember { mutableStateMapOf<K, Int>() }
    var drag by remember { mutableStateOf<CardDrag<K>?>(null) }
    val sessionOwner = remember { ReorderSessionOwner() }
    val releaseMotion = remember { ReorderReleaseMotion() }
    val columnCoordinates = remember { CardColumnCoordinates() }
    val motion = LocalSongMotion.current
    val freeDrag = onCardDragStarted != null
    val spacingPx = with(LocalDensity.current) {
        // Arrangement.spacedBy places measured children on integer-pixel slots.
        if (freeDrag) spacing.roundToPx().toFloat() else spacing.toPx()
    }
    val haptics = LocalHapticFeedback.current
    val latestMove by rememberUpdatedState(onMove)
    val latestDragPosition by rememberUpdatedState(onDragPositionInWindow)
    val latestStart by rememberUpdatedState(onCardDragStarted)
    val latestCanCatch by rememberUpdatedState(canCatchOnDown)
    val latestBounds by rememberUpdatedState(onCardDragBounds)
    val latestDrop by rememberUpdatedState(onCardDrop)
    val latestItems by rememberUpdatedState(items)
    val latestScroll by rememberUpdatedState(autoScrollCompensation)
    val latestKeys by rememberUpdatedState(keys)
    val editClock = rememberCardEditClock(editWiggle)
    var departingPreview by remember { mutableStateOf<CardColumnDropPreview<K>?>(null) }
    val requestedPreview = externalDropPreview?.takeIf { drag == null && it.heightPx > 0 }
    val dropPreview = requestedPreview ?: departingPreview
    val installedPreview = dropPreview?.takeIf { it.key in keys }
    val measuredHeights = cardColumnMeasuredHeights(heights, installedPreview)
    val ready = keys.all { (measuredHeights[it] ?: 0) > 0 }
    val baseSlots = if (installedPreview == null) cardSlots(keys, measuredHeights, spacingPx)
        else cardColumnDropSlots(keys, heights, spacingPx, installedPreview)
    val previewKeys = drag?.let { movedCard(it.original, it.from, it.target) } ?: keys
    val previewSlots = cardSlots(previewKeys, measuredHeights, spacingPx)
    val previewIndex = when {
        installedPreview != null -> keys.indexOf(installedPreview.key)
        dropPreview != null -> dropPreview.index.coerceIn(0, keys.size)
        else -> 0
    }
    val movingIndex = if (dropPreview != null) animateFloatAsState(previewIndex.toFloat(), motion.surface(.5f),
        label = "externalCardDropIndex") else null
    val fullPreviewExtent = dropPreview?.let {
        val height = if (installedPreview != null) measuredHeights.getValue(it.key) else it.heightPx
        height.toFloat() + if (keys.isEmpty() || installedPreview != null && keys.size == 1) 0f else spacingPx
    } ?: 0f
    val extentTarget = if (ready && (requestedPreview != null || installedPreview != null)) fullPreviewExtent else 0f
    val movingExtent = animateFloatAsState(extentTarget, motion.surface(.5f), label = "externalCardDropExtent", finishedListener = {
        if (it == 0f && requestedPreview == null && installedPreview == null) departingPreview = null
    })
    // Keep the previous slot long enough to animate a cancel or seed the just-added card's first measurement.
    SideEffect {
        if (requestedPreview != null) departingPreview = requestedPreview
        else if (installedPreview != null && (heights[installedPreview.key] ?: 0) > 0) departingPreview = null
    }
    fun previewExtent() = if (!motion.spatialMotionEnabled) extentTarget
        else movingExtent.value.coerceIn(0f, fullPreviewExtent)
    fun visualIndex() = if (motion.spatialMotionEnabled) (movingIndex?.value ?: previewIndex.toFloat())
        .coerceIn(0f, (keys.size - if (installedPreview == null) 0 else 1).toFloat()) else previewIndex.toFloat()
    val slotList = baseSlots.values.toList()
    fun visibleGap() = cardColumnVisibleGap(slotList, spacingPx, visualIndex(), previewExtent())

    fun leftOf(session: CardDrag<K>) = session.startLeft + session.pointer.x - session.startPointer.x

    fun topOf(session: CardDrag<K>, clampToSlots: Boolean = !freeDrag): Float {
        val top = session.startTop + session.pointer.y - session.startPointer.y + latestScroll() - session.startScroll
        if (!clampToSlots) return top
        val totalHeight = baseSlots.values.maxOfOrNull { it.top + it.height } ?: 0f
        val maxTop = (totalHeight - (heights[session.key] ?: 0)).coerceAtLeast(0f)
        return top.coerceIn(0f, maxTop)
    }

    fun windowBounds(session: CardDrag<K>): Rect? {
        val layout = columnCoordinates.layout?.takeIf { it.isAttached } ?: return null
        val width = layout.size.width.toFloat()
        val height = (heights[session.key] ?: 0).toFloat()
        if (width <= 0f || height <= 0f) return null

        // Project the exact frame translation and center-pivot scale from the untransformed
        // column. The scroll origin is read live and never feeds translated card bounds back in.
        val centerX = leftOf(session) + width / 2f
        val centerY = topOf(session) + height / 2f
        val scale = cardLiftScale(session.lift?.value ?: 0f)
        val halfWidth = width * scale / 2f
        val halfHeight = height * scale / 2f
        val a = layout.localToWindow(Offset(centerX - halfWidth, centerY - halfHeight))
        val b = layout.localToWindow(Offset(centerX + halfWidth, centerY - halfHeight))
        val c = layout.localToWindow(Offset(centerX - halfWidth, centerY + halfHeight))
        val d = layout.localToWindow(Offset(centerX + halfWidth, centerY + halfHeight))
        val left = minOf(a.x, b.x, c.x, d.x)
        val top = minOf(a.y, b.y, c.y, d.y)
        val right = maxOf(a.x, b.x, c.x, d.x)
        val bottom = maxOf(a.y, b.y, c.y, d.y)
        return if (left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite()) {
            Rect(left, top, right, bottom)
        } else null
    }

    val readWindowBounds by rememberUpdatedState<(CardDrag<K>) -> Rect?>(::windowBounds)
    LaunchedEffect(freeDrag) {
        if (freeDrag) snapshotFlow {
            drag?.takeIf { it.releaseTop == null && it.dropActivated }?.let(readWindowBounds)
        }.collect { latestBounds(it) }
    }

    fun updateTarget(session: CardDrag<K>): CardDrag<K> {
        val target = cardDropIndex(
            original = session.original,
            from = session.from,
            currentTarget = session.target,
            draggedCenter = topOf(session, clampToSlots = true) + (heights[session.key] ?: 0) / 2f,
            heights = heights,
            spacing = spacingPx,
        )
        return session.copy(target = target)
    }

    fun publishPoint(point: Offset?) {
        latestDragPosition(point?.y ?: Float.NaN)
    }

    fun finish(cancelled: Boolean) {
        val active = drag?.takeIf { it.releaseTop == null } ?: return
        val updated = updateTarget(active)
        val returning = cancelled || latestKeys != updated.original
        val droppedOutside = freeDrag && updated.dropActivated && !returning &&
            windowBounds(updated)?.let { latestDrop(latestItems[updated.from], it) } == true
        drag = updated.copy(
            target = if (returning || droppedOutside) updated.from else updated.target,
            releaseTop = topOf(updated),
            releaseLeft = if (freeDrag) leftOf(updated) else 0f,
            releaseVelocity = releaseMotion.velocity(SystemClock.uptimeMillis(), returning, motion.spatialMotionEnabled),
            droppedOutside = droppedOutside,
        )
        publishPoint(null)
        if (!returning && !droppedOutside) reorderCommit(updated.original, latestKeys, updated.from, updated.target)?.let {
            latestMove(it.from, it.to)
        }
    }

    // A stationary finger at the screen edge must still advance through slots as the page scrolls.
    val draggingCard = drag?.releaseTop == null && drag != null
    LaunchedEffect(draggingCard) {
        if (!draggingCard) return@LaunchedEffect
        snapshotFlow { latestScroll() }.collect { scroll ->
            drag?.takeIf { it.releaseTop == null }?.let {
                drag = updateTarget(it)
                releaseMotion.sample(topOf(it) - scroll, SystemClock.uptimeMillis())
            }
        }
    }
    LaunchedEffect(keys, reorderEnabled) {
        if (!reorderEnabled) finish(cancelled = true)
        if (drag?.original?.toSet()?.let { it != keys.toSet() } == true) {
            sessionOwner.clear()
            drag = null
            publishPoint(null)
        }
        heights.keys.toList().filterNot { it in keys }.forEach(heights::remove)
    }
    DisposableEffect(Unit) {
        onDispose {
            sessionOwner.clear()
            publishPoint(null)
            if (freeDrag) latestBounds(null)
        }
    }

    CardColumnLayout(
        modifier = modifier.then(if (freeDrag) Modifier.onGloballyPositioned { columnCoordinates.layout = it } else Modifier),
        spacing = spacing,
        extraExtent = { if (installedPreview == null) previewExtent() else 0f },
        previewHeight = dropPreview?.heightPx?.takeIf { installedPreview == null } ?: 0,
        previewTop = { visibleGap().top },
        previewClipHeight = { visibleGap().height },
        previewAlpha = {
            val gap = visibleGap()
            // At the halfway point both gaps are small. Fade the single outline across the handoff.
            if (fullPreviewExtent > 0f) (previewExtent() / fullPreviewExtent) *
                ((gap.share - .5f) * 2f).coerceIn(0f, 1f) else 0f
        },
        preview = { dropPreview?.let { externalDropPreviewContent(it.key) } },
    ) {
        items.forEachIndexed { index, item ->
            val id = itemKey(item)
            key(id) {
                val session = drag?.takeIf { it.key == id }
                val previewOffset: (() -> Float)? = if (dropPreview != null && dropPreview.key != id && drag == null && ready) {
                    val afterInserted = installedPreview != null && index > previewIndex
                    val originalIndex = if (afterInserted) index - 1 else index
                    val installedOffset = if (afterInserted) fullPreviewExtent else 0f
                    val previewDisplacement = { cardColumnDropOffset(originalIndex, visualIndex(), previewExtent()) - installedOffset }
                    previewDisplacement
                } else null
                val position = remember(ready) { Animatable(baseSlots.getValue(id).top) }
                val releaseStarted = remember(session?.epoch, session?.releaseTop) { mutableStateOf(false) }
                val horizontal = if (freeDrag) remember { Animatable(0f) } else null
                val releaseLeft = session?.releaseLeft?.takeIf { session.releaseTop != null }
                val horizontalStarted = remember(session?.epoch, releaseLeft) { mutableStateOf(false) }
                val activeLift = session != null && session.releaseTop == null
                val lift = animateFloatAsState(
                    if (activeLift && motion.spatialMotionEnabled) 1f else 0f,
                    motion.control(pressed = activeLift, visibilityThreshold = 0.001f), label = "cardPickup",
                )
                var handleCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                val startDrag by rememberUpdatedState<(Offset, Boolean) -> Boolean>({ point, catching ->
                    val previous = drag
                    val caughtIndex = previous?.takeIf { it.key == id && it.releaseTop != null && !it.droppedOutside }?.let {
                        reorderCatchIndex(movedCard(it.original, it.from, it.target), latestKeys, id)
                    }
                    val top = session?.releaseTop?.takeIf { !releaseStarted.value } ?: position.value
                    val maxTop = (baseSlots.values.maxOfOrNull { it.top + it.height } ?: 0f) - (heights[id] ?: 0)
                    val canStart = reorderEnabled && ready && (freeDrag || keys.size > 1) && point.x.isFinite() &&
                        point.y.isFinite() && top.isFinite() && (freeDrag || top in 0f..maxTop.coerceAtLeast(0f)) &&
                        (if (catching) caughtIndex != null else previous == null)
                    if (canStart) {
                        val from = caughtIndex ?: index
                        val left = if (!horizontalStarted.value && releaseLeft != null) releaseLeft else horizontal?.value ?: 0f
                        val currentScroll = latestScroll()
                        drag = CardDrag(sessionOwner.begin(), id, latestKeys, from, from, top, left, point, point, currentScroll,
                            lift.takeIf { freeDrag })
                        releaseMotion.begin(top - currentScroll, (heights[id] ?: 0).toFloat(), SystemClock.uptimeMillis())
                        if (!catching) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            latestStart?.invoke()
                        }
                        publishPoint(point)
                    }
                    canStart
                })
                val moveDrag by rememberUpdatedState<(Offset, Float) -> Unit>({ point, touchSlop ->
                    drag?.takeIf { it.key == id && it.releaseTop == null }?.let {
                        val dropActivated = it.dropActivated || freeDrag &&
                            (point - it.startPointer).getDistance() >= touchSlop
                        val updated = updateTarget(it.copy(pointer = point, dropActivated = dropActivated))
                        drag = updated
                        releaseMotion.sample(topOf(updated) - latestScroll(), SystemClock.uptimeMillis())
                        publishPoint(point)
                    }
                })
                val endDrag by rememberUpdatedState<(Boolean) -> Unit>({ finish(it) })
                val hasSession by rememberUpdatedState(drag != null)
                // Translate pointer positions into window coordinates before calculating deltas:
                // moving/scaling the card must not feed its own transform back into the gesture.
                val handle = if (!reorderEnabled) Modifier else Modifier.onGloballyPositioned { handleCoordinates = it }
                    .then(if (freeDrag) Modifier.semantics {
                        onLongClick(label = "编辑主页卡片") {
                            latestStart?.invoke() != null
                        }
                    } else Modifier)
                    .pointerInput(id, dragHandleOnDown, freeDrag) {
                        fun windowPoint(local: Offset): Offset? = handleCoordinates
                            ?.takeIf { it.isAttached }?.localToWindow(local)
                            ?.takeIf { it.x.isFinite() && it.y.isFinite() }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val caught = latestCanCatch && windowPoint(down.position)?.let { startDrag(it, true) } == true
                            if (hasSession && !caught) {
                                down.consume()
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                                return@awaitEachGesture
                            }
                            val pointer = if (caught) {
                                down.consume()
                                down.id
                            } else if (dragHandleOnDown) {
                                val started = windowPoint(down.position)?.let { startDrag(it, false) } == true
                                if (!started) return@awaitEachGesture
                                down.consume()
                                down.id
                            } else {
                                val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                                if (freeDrag && (pressed.id != down.id || currentEvent.changes.count { it.pressed } > 1))
                                    return@awaitEachGesture
                                val started = windowPoint(pressed.position)?.let { startDrag(it, false) } == true
                                if (!started) return@awaitEachGesture
                                pressed.id
                            }
                            try {
                                var completed = false
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == pointer } ?: break
                                    if (event.changes.count { it.pressed } > 1) break
                                    if (!change.pressed) {
                                        completed = consumeReorderRelease(change)
                                        if (freeDrag && completed && change.position != change.previousPosition)
                                            windowPoint(change.position)?.let { moveDrag(it, viewConfiguration.touchSlop) }
                                        break
                                    }
                                    if (change.position != change.previousPosition)
                                        windowPoint(change.position)?.let { moveDrag(it, viewConfiguration.touchSlop) }
                                    event.changes.forEach { it.consume() }
                                }
                                currentEvent.changes.forEach { it.consume() }
                                endDrag(!completed)
                            } catch (cancelled: CancellationException) {
                                endDrag(true)
                                throw cancelled
                            }
                        }
                    }
                ReorderableCardFrame(
                    epoch = session?.epoch,
                    position = position,
                    releaseStarted = releaseStarted,
                    horizontal = horizontal,
                    horizontalStarted = horizontalStarted,
                    baseTop = baseSlots.getValue(id).top,
                    targetTop = previewSlots[id]?.top ?: baseSlots.getValue(id).top,
                    ready = ready,
                    draggingTop = session?.takeIf { it.releaseTop == null }?.let { topOf(it) },
                    draggingLeft = session?.takeIf { freeDrag && it.releaseTop == null }?.let(::leftOf),
                    releaseTop = session?.releaseTop,
                    releaseLeft = releaseLeft,
                    releaseVelocity = session?.releaseVelocity ?: 0f,
                    lift = lift,
                    droppedOutside = session?.droppedOutside == true,
                    liftShadow = liftShadow,
                    previewOffset = previewOffset,
                    installedPreview = installedPreview != null,
                    editRotation = if (editClock == null) null else {
                        { cardEditAngle(editClock.longValue, id.hashCode(), motion.manualDurationScale) }
                    },
                    shape = shape,
                    onSettled = { completedEpoch ->
                        // Keep the preview if disk-backed order hasn't arrived yet; no snap back.
                        if (session != null && session.epoch === completedEpoch &&
                            (keys == previewKeys || keys != session.original) &&
                            sessionOwner.finish(session.epoch)) drag = null
                    },
                    modifier = Modifier.fillMaxWidth()
                        .onSizeChanged { heights[id] = it.height }
                        .then(if (dragWholeCard) handle else Modifier),
                ) {
                    content(item, index, if (dragWholeCard) Modifier else handle, session != null)
                }
            }
        }
    }
}

@Composable
private fun CardColumnLayout(
    modifier: Modifier,
    spacing: Dp,
    extraExtent: () -> Float,
    previewHeight: Int,
    previewTop: () -> Float,
    previewClipHeight: () -> Float,
    previewAlpha: () -> Float,
    preview: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Layout(content = {
        Column(verticalArrangement = Arrangement.spacedBy(spacing)) { content() }
        if (previewHeight > 0) Box(Modifier.graphicsLayer { alpha = previewAlpha() }.drawWithContent {
            clipRect(bottom = previewClipHeight().coerceIn(0f, size.height)) { this@drawWithContent.drawContent() }
        }) { preview() }
    }, modifier = modifier) { measurables, constraints ->
        // Keep the cards' native column slots and reserve the extra measured extent only once.
        val cardConstraints = if (previewHeight > 0 && constraints.hasBoundedWidth) constraints.copy(minWidth = constraints.maxWidth)
            else constraints
        val cards = measurables[0].measure(cardConstraints)
        val placeholder = measurables.getOrNull(1)?.measure(Constraints.fixed(cards.width, previewHeight))
        val height = constraints.constrainHeight(cards.height + extraExtent().roundToInt())
        layout(cards.width, height) {
            placeholder?.place(0, previewTop().roundToInt(), zIndex = -1f)
            cards.place(0, 0)
        }
    }
}

@Composable
private fun ReorderableCardFrame(
    epoch: Any?,
    position: Animatable<Float, AnimationVector1D>,
    releaseStarted: MutableState<Boolean>,
    horizontal: Animatable<Float, AnimationVector1D>?,
    horizontalStarted: MutableState<Boolean>,
    baseTop: Float,
    targetTop: Float,
    ready: Boolean,
    draggingTop: Float?,
    draggingLeft: Float?,
    releaseTop: Float?,
    releaseLeft: Float?,
    releaseVelocity: Float,
    lift: State<Float>,
    droppedOutside: Boolean,
    liftShadow: Boolean,
    previewOffset: (() -> Float)?,
    installedPreview: Boolean,
    editRotation: (() -> Float)?,
    shape: Shape,
    onSettled: (Any?) -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val clearGlass = LocalCoverAmbient.current != null
    val motion = LocalSongMotion.current
    val latestSettled = rememberUpdatedState(onSettled)
    LaunchedEffect(epoch, targetTop, draggingTop != null, releaseTop, ready, motion, installedPreview) {
        if (!ready) return@LaunchedEffect
        if (draggingTop != null) {
            position.stop()
        } else if (installedPreview && previewOffset != null) {
            position.snapTo(targetTop)
        } else {
            val freshRelease = releaseTop != null && !releaseStarted.value
            if (freshRelease) {
                position.snapTo(releaseTop!!)
                releaseStarted.value = true
            }
            settleReorderPosition(position, targetTop, motion, initialVelocity = if (freshRelease)
                    reorderAnimationVelocity(releaseVelocity, motion.systemDurationScale, true)
                else position.velocity, completedEpoch = epoch.takeIf { releaseTop != null },
                latestSettled = latestSettled)
        }
    }
    if (horizontal != null) {
        LaunchedEffect(epoch, draggingLeft != null, releaseLeft, motion) {
            if (draggingLeft != null) {
                horizontal.stop()
            } else {
                if (releaseLeft != null && !horizontalStarted.value) {
                    horizontal.snapTo(releaseLeft)
                    horizontalStarted.value = true
                }
                if (motion.spatialMotionEnabled) horizontal.animateTo(0f, motion.surface(.5f))
                else horizontal.snapTo(0f)
            }
        }
    }
    // Repository acknowledgement may follow the completed settling animation.
    LaunchedEffect(baseTop, epoch) {
        if (releaseTop != null && releaseStarted.value && !position.isRunning && position.value == targetTop)
            latestSettled.value(epoch)
    }
    Box(
        modifier.zIndex(if (draggingTop != null || releaseTop != null) 2f else 0f)
            .graphicsLayer {
                translationY = if (!ready) 0f else if (previewOffset != null && installedPreview) previewOffset()
                    else (draggingTop ?: if (releaseTop != null && !releaseStarted.value) releaseTop else position.value) -
                        baseTop + (previewOffset?.invoke() ?: 0f)
                translationX = draggingLeft ?: if (releaseLeft != null && !horizontalStarted.value) releaseLeft
                    else horizontal?.value ?: 0f
                if (droppedOutside) alpha = 0f else alpha = 1f
                scaleX = cardLiftScale(lift.value)
                scaleY = scaleX
                rotationZ = if (draggingTop == null && releaseTop == null) editRotation?.invoke() ?: 0f else 0f
                shadowElevation = if (liftShadow && !clearGlass) 6f * density * lift.value else 0f
                this.shape = shape
                clip = false
            }.then(if (liftShadow && clearGlass) Modifier.glassOutlineShadow(shape) { lift.value } else Modifier),
    ) { content() }
}
