package com.songguomusic.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.ReorderReleaseMotion
import com.songguomusic.app.ui.motion.ReorderSessionOwner
import com.songguomusic.app.ui.motion.consumeReorderRelease
import com.songguomusic.app.ui.motion.lazyReorderTarget
import com.songguomusic.app.ui.motion.movedCard
import com.songguomusic.app.ui.motion.reorderAnimationVelocity
import com.songguomusic.app.ui.motion.reorderCatchHit
import com.songguomusic.app.ui.motion.reorderCatchIndex
import com.songguomusic.app.ui.motion.reorderCommit
import com.songguomusic.app.ui.motion.reorderEdgeVelocity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private data class LazyRowDrag<T, K>(
    val epoch: Any,
    val items: List<T>,
    val keys: List<K>,
    val from: Int,
    val target: Int,
    val startY: Float,
    val pointerY: Float,
    val startViewportTop: Float,
    val startLogicalTop: Float,
    val scroll: Float = 0f,
    val releaseY: Float? = null,
    val releaseVelocity: Float = 0f,
)

internal val LocalRowLiftProgress = staticCompositionLocalOf<() -> Float> { { 1f } }

/**
 * Shared queue/library reorder surface. Only visible rows are composed. A single overlay keeps
 * the held row alive when its old slot leaves the viewport; the gesture belongs to the viewport,
 * not to a recyclable row. The real queue/repository is changed only once, at release.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun <T, K : Any> ReorderableLazyColumn(
    items: List<T>,
    keys: List<K>,
    state: LazyListState,
    rowHeight: Dp,
    onMove: (Int, Int) -> Unit,
    reorderEnabled: Boolean = true,
    nativeOverscrollEnabled: Boolean = true,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    bottomDragInset: Dp = 0.dp,
    occludeContentBehindLiftedRow: Boolean = false,
    liftedRowShadowElevation: Dp = 5.dp,
    liftedRowHorizontalOutset: Dp = 0.dp,
    header: LazyListScope.() -> Unit = {},
    footer: LazyListScope.() -> Unit = {},
    userScrollEnabled: Boolean = true,
    animatePlacement: Boolean = true,
    animateReorderPlacement: Boolean = true,
    row: @Composable (item: T, index: Int, lifted: Boolean) -> Unit,
) {
    val childOverscrollFactory = LocalOverscrollFactory.current
    val clearGlass = LocalCoverAmbient.current != null
    val motion = LocalSongMotion.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val haptics = LocalHapticFeedback.current
    val step = with(density) { rowHeight.toPx() }
    val bottomInsetPx = with(density) { bottomDragInset.toPx() }
    val edgeZone = with(density) { 44.dp.toPx() }
    val maxSpeed = with(density) { 360.dp.toPx() }
    val topInsetPx = with(density) { contentPadding.calculateTopPadding().toPx() }
    var session by remember { mutableStateOf<LazyRowDrag<T, K>?>(null) }
    val sessionOwner = remember { ReorderSessionOwner() }
    val releaseMotion = remember { ReorderReleaseMotion() }
    val latestMove by rememberUpdatedState(onMove)
    val latestItems by rememberUpdatedState(items)
    val latestKeys by rememberUpdatedState(keys)
    val keySet = remember(keys) { keys.toSet() }
    val shownItems = remember(items, session?.items, session?.target) {
        session?.let { movedCard(it.items, it.from, it.target) } ?: items
    }
    val shownKeys = remember(keys, session?.keys, session?.target) {
        session?.let { movedCard(it.keys, it.from, it.target) } ?: keys
    }

    fun logicalTop(drag: LazyRowDrag<T, K>): Float =
        (drag.startLogicalTop + drag.pointerY - drag.startY + drag.scroll)
            .coerceIn(0f, (drag.keys.size - 1).coerceAtLeast(0) * step)

    fun viewportTop(drag: LazyRowDrag<T, K>): Float =
        drag.startViewportTop + logicalTop(drag) - drag.startLogicalTop - drag.scroll

    fun update(drag: LazyRowDrag<T, K>) {
        val target = lazyReorderTarget(drag.target, logicalTop(drag), step, drag.keys.size)
        if (target != drag.target) {
            // Keep the viewport at its index/offset when stable keys change visual slots.
            state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        }
        session = drag.copy(target = target)
        releaseMotion.sample(viewportTop(drag), SystemClock.uptimeMillis())
    }

    fun finish(cancelled: Boolean) {
        val drag = session?.takeIf { it.releaseY == null } ?: return
        val returning = cancelled || latestKeys != drag.keys
        if (returning) state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        session = drag.copy(target = if (returning) drag.from else drag.target, releaseY = viewportTop(drag),
            releaseVelocity = releaseMotion.velocity(SystemClock.uptimeMillis(), returning, motion.spatialMotionEnabled))
        if (!returning) reorderCommit(drag.keys, latestKeys, drag.from, drag.target)?.let {
            latestMove(it.from, it.to)
        }
    }

    val start by rememberUpdatedState<(Float, Any) -> Unit>({ y, itemKey ->
        val index = keys.indexOfFirst { it == itemKey }
        val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == itemKey }
        if (index >= 0 && info != null && keys.size > 1 && session == null) {
            val top = (info.offset - state.layoutInfo.viewportStartOffset).toFloat()
            session = LazyRowDrag(sessionOwner.begin(), items, keys, index, index, y, y, top, index * step)
            releaseMotion.begin(top, step, SystemClock.uptimeMillis())
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    })
    val move by rememberUpdatedState<(Float) -> Unit>({ y ->
        session?.takeIf { it.releaseY == null }?.let { update(it.copy(pointerY = y)) }
    })
    val end by rememberUpdatedState<(Boolean) -> Unit>({ finish(it) })
    val activeKeys by rememberUpdatedState(keySet)
    val dragging by rememberUpdatedState(session != null)

    LaunchedEffect(keys, reorderEnabled) {
        val drag = session ?: return@LaunchedEffect
        val expectedReleaseOrder = if (drag.releaseY != null) movedCard(drag.keys, drag.from, drag.target) else drag.keys
        val keysChanged = keySet != drag.keys.toSet()
        // Queue occurrence keys can be renumbered after a committed duplicate moves.
        val orderChanged = !animateReorderPlacement && keys != drag.keys && keys != expectedReleaseOrder
        if (!reorderEnabled || keysChanged || orderChanged) {
            sessionOwner.clear()
            session = null
        }
    }

    // Frame-clock scrolling continues with a stationary finger, gently accelerating near edges.
    LaunchedEffect(session?.keys?.getOrNull(session?.from ?: -1), session?.releaseY) {
        if (session == null || session?.releaseY != null) return@LaunchedEffect
        var previousFrame = withFrameNanos { it }
        while (true) {
            val frame = withFrameNanos { it }
            val seconds = ((frame - previousFrame) / 1_000_000_000f).coerceIn(0f, 0.04f)
            previousFrame = frame
            val drag = session?.takeIf { it.releaseY == null } ?: break
            val bottom = state.layoutInfo.viewportSize.height - bottomInsetPx
            var velocity = reorderEdgeVelocity(drag.pointerY, topInsetPx, bottom, edgeZone, maxSpeed)
            if (drag.target == 0 && viewportTop(drag) >= topInsetPx && velocity < 0) velocity = 0f
            if (drag.target == drag.keys.lastIndex && viewportTop(drag) + step <= bottom && velocity > 0) velocity = 0f
            if (velocity != 0f) {
                val consumed = state.scrollBy(velocity * seconds)
                session?.takeIf { it.releaseY == null }?.let { update(it.copy(scroll = it.scroll + consumed)) }
            }
        }
    }

    val releasePosition = remember { Animatable(0f) }
    var releaseStarted by remember(session?.epoch, session?.releaseY) { mutableStateOf(false) }
    var releaseLanded by remember(session?.epoch, session?.releaseY) { mutableStateOf(false) }
    val showLift = reorderEnabled && !releaseLanded
    val lift by animateFloatAsState(
        if (session != null && session?.releaseY == null && motion.spatialMotionEnabled) 1f else 0f,
        motion.control(pressed = session?.releaseY == null && session != null, visibilityThreshold = 0.001f), label = "listRowPickup",
    )
    fun liftedRowTop(drag: LazyRowDrag<T, K>): Float =
        if (drag.releaseY != null) {
            if (releaseStarted) releasePosition.value else drag.releaseY
        } else viewportTop(drag)

    LaunchedEffect(session?.epoch, session?.releaseY, motion) {
        val drag = session?.takeIf { it.releaseY != null } ?: return@LaunchedEffect
        val freshRelease = !releaseStarted
        if (freshRelease) releasePosition.snapTo(drag.releaseY!!)
        releaseStarted = true
        if (motion.spatialMotionEnabled) withFrameNanos { }
        val key = drag.keys[drag.from]
        val fallbackY = drag.startViewportTop + drag.target * step - drag.startLogicalTop - drag.scroll
        val targetY = if (!motion.spatialMotionEnabled) fallbackY else
            state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let {
            (it.offset - state.layoutInfo.viewportStartOffset).toFloat()
        } ?: fallbackY
        if (!motion.spatialMotionEnabled) releasePosition.snapTo(targetY) else
            releasePosition.animateTo(targetY, motion.surface(0.5f), initialVelocity = if (freshRelease)
                reorderAnimationVelocity(drag.releaseVelocity, motion.systemDurationScale, true)
            else releasePosition.velocity)
        releaseLanded = true
        val expectedKeys = movedCard(drag.keys, drag.from, drag.target)
        val expectedItems = movedCard(drag.items, drag.from, drag.target)
        // Item equality also handles indistinguishable duplicate songs' occurrence-key renumbering.
        withTimeoutOrNull(1_500) {
            snapshotFlow { latestKeys == expectedKeys || latestItems == expectedItems }.first { it }
        }
        if (sessionOwner.finish(drag.epoch)) session = null
    }

    val catchRelease by rememberUpdatedState<(Float) -> Boolean>({ y ->
        val drag = session?.takeIf { it.releaseY != null && showLift }
        val top = drag?.let(::liftedRowTop)
        val expected = drag?.let { movedCard(it.keys, it.from, it.target) }
        val index = if (drag != null && expected != null)
            reorderCatchIndex(expected, latestKeys, drag.keys[drag.from]) else null
        val slot = index?.let { actual -> state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == latestKeys[actual] } }
        if (drag == null || top == null || index == null || slot == null ||
            !reorderCatchHit(y, top, step) || latestItems.size != latestKeys.size) false else {
            val slotTop = (slot.offset - state.layoutInfo.viewportStartOffset).toFloat()
            val logical = index * step + top - slotTop
            if (!logical.isFinite() || logical !in 0f..(latestKeys.lastIndex * step)) false else {
                session = LazyRowDrag(sessionOwner.begin(), latestItems, latestKeys, index, index, y, y, top, logical)
                releaseMotion.begin(top, step, SystemClock.uptimeMillis())
                true
            }
        }
    })

    Box(modifier) {
        Box(Modifier.fillMaxSize().clipReorderViewport(liftedRowHorizontalOutset).pointerInput(state, reorderEnabled) {
            if (!reorderEnabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val caught = dragging && catchRelease(down.position.y)
                if (dragging && !caught) {
                    // Unsafe/pending key correspondence keeps its natural landing; no stale
                    // visual index may start another business reorder or trigger a row action.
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
                } else {
                    val listY = down.position.y + state.layoutInfo.viewportStartOffset
                    val hit = state.layoutInfo.visibleItemsInfo.firstOrNull {
                        it.key in activeKeys && listY >= it.offset && listY < it.offset + it.size
                    } ?: return@awaitEachGesture // account/header children retain their own gestures
                    val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    start(pressed.position.y, hit.key)
                    pressed.id
                }
                try {
                    var completed = false
                    while (true) {
                        // This handler lives above LazyColumn: claim a confirmed long-press in
                        // Initial pass, before the child's normal scroll recognizer sees movement.
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == pointer } ?: break
                        if (event.changes.count { it.pressed } > 1) break
                        if (!change.pressed) {
                            completed = consumeReorderRelease(change)
                            break
                        }
                        if (change.position != change.previousPosition) move(change.position.y)
                        event.changes.forEach { it.consume() }
                    }
                    currentEvent.changes.forEach { it.consume() }
                    end(!completed)
                } catch (cancelled: CancellationException) {
                    end(true)
                    throw cancelled
                }
            }
        }) {
            CompositionLocalProvider(LocalOverscrollFactory provides
                if (nativeOverscrollEnabled) childOverscrollFactory else null) {
                LazyColumn(
                    state = state,
                    userScrollEnabled = userScrollEnabled,
                    modifier = Modifier.fillMaxSize().then(
                        if (occludeContentBehindLiftedRow) Modifier.drawWithCache {
                            val cutout = Path()
                            onDrawWithContent {
                                val drag = session?.takeIf { showLift }
                                if (drag == null) {
                                    drawContent()
                                } else {
                                    // Only clip list content, never the host's artwork backdrop. The
                                    // clear player lift can then overlap rows without text ghosting.
                                    // Follow the same scale/position during pickup, move and release.
                                    val scale = 1f + LiftedRowScaleDelta * lift
                                    cutout.reset()
                                    cutout.addRoundRect(liftedRowBounds(
                                        width = size.width,
                                        height = step,
                                        top = liftedRowTop(drag),
                                        horizontalOutset = liftedRowHorizontalOutset.toPx(),
                                        scale = scale,
                                        cornerRadius = LiftedRowCornerRadius.toPx(),
                                    ))
                                    clipPath(cutout, ClipOp.Difference) { this@onDrawWithContent.drawContent() }
                                }
                            }
                        } else Modifier,
                    ),
                    contentPadding = contentPadding,
                ) {
                    // Disable only this vertical viewport. Item children keep their original
                    // configuration, including horizontal source chips in the Library header.
                    val itemScope = if (nativeOverscrollEnabled) this else
                        ChildOverscrollLazyScope(this, childOverscrollFactory)
                    with(itemScope) {
                        header()
                        itemsIndexed(shownItems, key = { index, _ -> shownKeys[index] },
                            contentType = { _, _ -> "reorderable_item" }) { index, item ->
                            val held = showLift && session?.let { shownKeys[index] == it.keys[it.from] } == true
                            Box(Modifier.fillMaxWidth().animateItem(
                                fadeInSpec = null,
                                // The library projects stable slots during drag. A second position
                                // animation can make two sibling rows briefly occupy the same slot.
                                placementSpec = if (animatePlacement && (animateReorderPlacement || session == null))
                                    motion.surface() else null,
                                fadeOutSpec = null,
                            ).then(if (animatePlacement || held) Modifier.graphicsLayer {
                                alpha = if (held) 0f else 1f
                            } else Modifier)
                                .then(if (held) Modifier.clearAndSetSemantics { } else Modifier)) {
                                row(item, index, false)
                            }
                        }
                        footer()
                    }
                }
            }
            session?.takeIf { showLift }?.let { drag ->
                Box(Modifier.fillMaxSize().clipReorderViewport(liftedRowHorizontalOutset, bottomDragInset)) {
                    Box(Modifier.fillMaxWidth().padding(
                        start = contentPadding.calculateLeftPadding(layoutDirection),
                        end = contentPadding.calculateRightPadding(layoutDirection),
                    ).height(rowHeight).graphicsLayer {
                        translationY = liftedRowTop(drag)
                        scaleX = 1f + LiftedRowScaleDelta * lift
                        scaleY = scaleX
                        shadowElevation = if (clearGlass) 0f else liftedRowShadowElevation.toPx() * lift
                        shape = RoundedCornerShape(LiftedRowCornerRadius)
                    }.then(if (clearGlass) Modifier.glassOutlineShadow(RoundedCornerShape(LiftedRowCornerRadius)) {
                        lift * (liftedRowShadowElevation.value / 6f).coerceIn(0f, 1f)
                    } else Modifier)) {
                        CompositionLocalProvider(LocalRowLiftProgress provides {
                            if (motion.spatialMotionEnabled) lift.coerceIn(0f, 1f) else 1f
                        }) {
                            row(drag.items[drag.from], drag.target, true)
                        }
                    }
                }
            }
        }
    }
}

/** Restores descendant overscroll without changing lazy keys, composition or saved position. */
@OptIn(ExperimentalFoundationApi::class)
private class ChildOverscrollLazyScope(
    private val delegate: LazyListScope,
    private val configuration: OverscrollFactory?,
) : LazyListScope by delegate {
    override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        delegate.item(key, contentType) {
            CompositionLocalProvider(LocalOverscrollFactory provides this@ChildOverscrollLazyScope.configuration) { content() }
        }
    }

    override fun items(
        count: Int,
        key: ((Int) -> Any)?,
        contentType: (Int) -> Any?,
        itemContent: @Composable LazyItemScope.(Int) -> Unit,
    ) {
        delegate.items(count, key, contentType) { index ->
            CompositionLocalProvider(LocalOverscrollFactory provides this@ChildOverscrollLazyScope.configuration) { itemContent(index) }
        }
    }

    override fun stickyHeader(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
        delegate.stickyHeader(key, contentType) {
            CompositionLocalProvider(LocalOverscrollFactory provides this@ChildOverscrollLazyScope.configuration) { content() }
        }
    }
}
