/*
 * Adapted from Glass Island Android demo 1.4.0 MusicGlassNavigation.kt,
 * following Kyant0/AndroidLiquidGlass 2.0.1 (Apache-2.0).
 * See this directory's LICENSE-APACHE-2.0.txt and NOTICE.txt.
 * SONG keeps its three destinations, source glyphs, dock bounds and Root routes.
 */
package com.songguomusic.app.ui.components.chrome

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.songguomusic.app.ui.components.AccountCardFusion
import androidx.compose.ui.graphics.Shape
import com.songguomusic.app.ui.components.SoftLiquidNavigationSelection
import androidx.compose.ui.text.font.FontWeight
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.glass.GlassTabItem
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SettingsCardSourceKey
import com.songguomusic.app.ui.motion.SurfaceVisual
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.theme.SongText
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.tanh

/** The physical outer glass shared by the bottom dock and short action notices. */
internal fun Modifier.songChromeNavigationBody(
    shape: Shape,
    thickness: () -> Float = { 1f },
    accountFusion: (() -> AccountCardFusion?)? = null,
    archiveConsumer: ArchiveRimConsumer? = null,
): Modifier = then(
    if (Build.VERSION.SDK_INT >= 31) Modifier.songChromePlaybackMaterial(
        shape, thickness = thickness, accountFusion = accountFusion, archiveConsumer = archiveConsumer,
    ) else Modifier.clearLiquidGlass(shape, role = GlassRenderRole.CONTROL)
)

private val NavigationCapsule = RoundedCornerShape(percent = 50)

internal val SongChromeNavigationLensPositionKey = SemanticsPropertyKey<Float>("SongChromeNavigationLensPosition")
internal var SemanticsPropertyReceiver.chromeNavigationLensPosition by SongChromeNavigationLensPositionKey
internal val SongChromeNavigationLensPressedKey = SemanticsPropertyKey<Boolean>("SongChromeNavigationLensPressed")
internal var SemanticsPropertyReceiver.chromeNavigationLensPressed by SongChromeNavigationLensPressedKey

private data class NavigationPageInput(val position: Float, val settled: Boolean, val dragged: Boolean)

private class NavigationMetrics {
    var expandedCell = 1f
    var inset = 0f
}

private class NavigationOuterBodyHolder {
    var rect: Rect = Rect.Zero
}

/** Monotonic collapse geometry: width and centers travel linearly without mid-flight overshoot. */
internal data class SongChromeNavigationSpan(
    val inset: Float,
    val cell: Float,
    val slotWidth: Float,
    val compactCenter: Float,
    val expandedInset: Float,
) {
    fun slotLeft(position: Float, collapse: Float): Float {
        val c = collapse.coerceIn(0f, 1f)
        val center = lerp(expandedInset + (position + .5f) * cell, compactCenter, c)
        return center - slotWidth * .5f
    }
}

internal fun songChromeNavigationSpan(
    widthPx: Float,
    expandedWidthPx: Float,
    compactWidthPx: Float,
    slotCount: Int,
    collapse: Float,
    expandedInsetPx: Float,
    compactInsetPx: Float,
): SongChromeNavigationSpan {
    val c = collapse.coerceIn(0f, 1f)
    val inset = lerp(expandedInsetPx, compactInsetPx, c)
    val cell = ((expandedWidthPx - 2f * expandedInsetPx) / slotCount.coerceAtLeast(1)).coerceAtLeast(1f)
    val compactInnerW = (compactWidthPx - 2f * compactInsetPx).coerceAtLeast(1f)
    val maxSlotW = (widthPx - 2f * inset).coerceAtLeast(1f)
    val slotWidth = lerp(cell, compactInnerW, c).coerceIn(1f, maxSlotW)
    return SongChromeNavigationSpan(
        inset = inset,
        cell = cell,
        slotWidth = slotWidth,
        compactCenter = compactWidthPx * .5f,
        expandedInset = expandedInsetPx,
    )
}

/** Grow one shoulder through the existing capsule contour around the selected tab. */
private fun navigationOuterGlassContour(
    body: Rect,
    tabCenterFromStart: Float,
    isLtr: Boolean,
    rebound: Float,
    density: Float,
): AccountCardFusion? {
    if (body.isEmpty) return null
    val radius = body.size.minDimension / 2f
    if (rebound <= .001f) return AccountCardFusion(body, radius, body.center, 0f, 0f)

    val discRadius = radius + 4f * density * rebound
    val blend = 16f * density * rebound
    val endInset = (discRadius + .55f * blend).coerceAtMost(body.width / 2f)
    val centerFromLeft = if (isLtr) tabCenterFromStart else body.width - tabCenterFromStart
    val center = body.left + centerFromLeft.coerceIn(endInset, body.width - endInset)
    return AccountCardFusion(body, radius, Offset(center, body.center.y), discRadius, blend)
}

/** An action DOWN belongs to its own control, never to a fourth page or a clamped tab tap. */
internal fun songChromeNavigationPageAtDown(logicalX: Float, inset: Float, cellWidth: Float,
    pageCount: Int, compact: Boolean, trailingActionHit: Boolean): Int? {
    if (!compact && trailingActionHit) return null
    return floor((logicalX - inset) / cellWidth.coerceAtLeast(1f)).toInt().coerceIn(0, pageCount - 1)
}

/**
 * Real page -> separately recorded white body and coloured glyphs -> moving Lens.
 * The transparent replica is an input only. It cannot record the Lens or itself.
 * MOVE previews the optical selection; UP remains the sole pointer route commit.
 */
@Composable
internal fun SongChromeNavigationLens(
    selected: SongChromeDestination,
    onSelect: (SongChromeDestination) -> Unit,
    onReveal: () -> Unit,
    collapse: () -> Float,
    verticalCollapse: () -> Float,
    expandedWidthPx: Int,
    compactWidthPx: Int? = null,
    enabled: Boolean,
    selectionIsSettled: Boolean = true,
    pagePosition: () -> Float = { selected.ordinal.toFloat() },
    pageDragged: () -> Boolean = { false },
    modifier: Modifier = Modifier,
    trailingSettings: (() -> Unit)? = null,
    followPageSelection: Boolean = false,
) {
    val destinations = SongChromeDestination.entries
    val items = remember { destinations.map { GlassTabItem(it.label, it.glyph) } }
    SongChromeNavigationLens(
        selectedIndex = selected.ordinal,
        items = items,
        onSelect = { onSelect(destinations[it]) },
        onReveal = onReveal,
        collapse = collapse,
        verticalCollapse = verticalCollapse,
        expandedWidthPx = expandedWidthPx,
        compactWidthPx = compactWidthPx,
        enabled = enabled,
        selectionIsSettled = selectionIsSettled,
        pagePosition = pagePosition,
        pageDragged = pageDragged,
        followPageSelection = followPageSelection,
        modifier = modifier,
        trailingSettings = trailingSettings,
        itemTestTag = { "chrome_tab_${destinations[it].name.lowercase()}" },
    )
}

/** Local filters use their measured width. Collapsing navigation supplies its full width. */
@Composable
internal fun SongChromeNavigationLens(
    selectedIndex: Int,
    items: List<GlassTabItem>,
    onSelect: (Int) -> Unit,
    onReveal: () -> Unit,
    collapse: () -> Float,
    verticalCollapse: () -> Float,
    expandedWidthPx: Int? = null,
    compactWidthPx: Int? = null,
    enabled: Boolean,
    selectionIsSettled: Boolean = true,
    pagePosition: () -> Float = { selectedIndex.toFloat() },
    pageDragged: () -> Boolean = { false },
    modifier: Modifier = Modifier,
    trailingSettings: (() -> Unit)? = null,
    navigationLabel: String = "音乐底栏",
    itemTestTag: (Int) -> String = { "chrome_tab_$it" },
    itemContent: (@Composable (Int, Color) -> Unit)? = null,
    followPageSelection: Boolean = false,
) {
    require(items.isNotEmpty() && selectedIndex in items.indices)
    val policy = LocalSongMotion.current
    val material = rememberSongChromeNavigationMaterial()
    val scope = rememberCoroutineScope()
    val count = items.size
    val motionCount = count.coerceAtLeast(2)
    val slotCount = count + if (trailingSettings != null) 1 else 0
    val motion = remember(scope, count, followPageSelection) {
        SongChromeNavigationMotion(scope, selectedIndex.toFloat(), motionCount, policy, followPageSelection)
    }
    SideEffect { motion.updateMotion(policy) }
    val currentSelection by rememberUpdatedState(selectedIndex)
    val currentPagePosition by rememberUpdatedState(pagePosition)
    val currentPageDragged by rememberUpdatedState(pageDragged)
    val currentPageSettled by rememberUpdatedState(selectionIsSettled)
    fun presentedPosition() = motion.pageValue(currentPagePosition(), currentPageDragged())
    val currentSelect by rememberUpdatedState(onSelect)
    val currentReveal by rememberUpdatedState(onReveal)
    val currentCollapse by rememberUpdatedState(collapse)
    val compact by remember(collapse) { derivedStateOf { collapse() > .60f } }
    val fullyCompact by remember(collapse) { derivedStateOf { collapse() >= .999f } }
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val haptic = LocalHapticFeedback.current
    val metrics = remember { NavigationMetrics() }
    var ownerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var settingsCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val settingsVisual = rememberSurfaceVisual()
    val settingsForeground = rememberSurfaceVisual()
    val settingsDark = material?.dark ?: LocalSongChromeDark.current
    SideEffect { settingsVisual.foreground = settingsForeground; settingsVisual.fixedGlassDark = settingsDark }
    var touch by remember { mutableStateOf(Offset.Zero) }
    var touchedTab by remember { mutableIntStateOf(-1) }
    val elastic = policy.spatialMotionEnabled && material?.quality != SongChromeQuality.Efficient
    val tapFeedbackIndex: (() -> Int)? = if (followPageSelection) ({ if (elastic) touchedTab else -1 }) else null
    val recordSelection = material != null && material.quality != SongChromeQuality.Efficient && !fullyCompact
    val tabsBackdrop = rememberLayerBackdrop()
    // Plain non-snapshot counter so updating during replica draw never triggers a draw invalidation loop.
    val replicaDrawRevision = remember { longArrayOf(0L) }
    val selectionBackdrop = material?.source?.let { primary ->
        val tagged = primary.forArchiveRimConsumer(ArchiveRimConsumer.Lens)
        remember(tagged, tabsBackdrop, replicaDrawRevision) {
            ChromeCombinedSelectionBackdrop(tagged, tabsBackdrop) { replicaDrawRevision[0] }
        }
    }

    fun commit(index: Int, revealOnly: Boolean = false) {
        if (!enabled) return
        val destination = index.coerceIn(0, count - 1)
        if (!revealOnly) {
            if (destination != currentSelection) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            currentSelect(destination)
        }
        currentReveal()
    }
    fun releaseTab(destination: Int, acceptedTap: Boolean, compactAtDown: Boolean) {
        val lensDestination = destination.takeIf {
            followPageSelection && acceptedTap && !compactAtDown &&
                abs(currentPagePosition() - it) > RootNavigationLensArrivalDistance
        }
        motion.release(acceptedTap, lensDestination)
    }
    fun activate(index: Int) {
        val destination = if (compact) currentSelection else index.coerceIn(0, count - 1)
        touchedTab = destination
        releaseTab(destination, acceptedTap = true, compactAtDown = compact)
        if (followPageSelection) motion.releaseDockToPage(currentPagePosition(), velocity = 0f,
            destination = destination)
        else motion.settle(destination.toFloat())
        commit(destination, compact)
    }

    // The root follows the pager. Local filters still own their autonomous selection.
    LaunchedEffect(motion, followPageSelection) {
        snapshotFlow { NavigationPageInput(currentPagePosition(), currentPageSettled, currentPageDragged()) }
            .collect {
                if (followPageSelection) motion.syncRootLensPage(it.position, it.dragged, it.settled)
                else motion.syncPage(it.position, it.settled, it.dragged)
            }
    }
    LaunchedEffect(enabled) {
        if (!enabled) {
            motion.release()
            if (followPageSelection) motion.releaseDockToPage(currentPagePosition(), velocity = 0f)
            else motion.settle(currentSelection.toFloat(), velocity = 0f)
        }
    }
    DisposableEffect(motion) { onDispose { motion.cancel() } }

    // This owner stays unscaled. Only its children receive the elastic transform,
    // so a held finger keeps its original root-space grab offset while the glass grows.
    Box(modifier.onGloballyPositioned { ownerCoordinates = it }
        .then(if (compact) Modifier else Modifier.selectableGroup())
        .then(if (!enabled) Modifier.clearAndSetSemantics {} else Modifier.semantics {
            contentDescription = if (compact) "$navigationLabel：已收缩" else "$navigationLabel：已展开"
            stateDescription = items[currentSelection].label
            if (!compact) customActions = listOf(
                CustomAccessibilityAction("上一个标签") { activate((currentSelection - 1).coerceAtLeast(0)); true },
                CustomAccessibilityAction("下一个标签") { activate((currentSelection + 1).coerceAtMost(count - 1)); true },
            )
        })
        .pointerInput(enabled, motion, isLtr) {
            if (!enabled) return@pointerInput
            val tracker = VelocityTracker()
            awaitEachGesture {
                val down = awaitFirstDown(false, PointerEventPass.Initial)
                val coordinates = ownerCoordinates
                if (coordinates?.isAttached != true) return@awaitEachGesture
                val downRoot = coordinates.localToRoot(down.position)
                val rootOrigin = coordinates.localToRoot(Offset.Zero)
                var previousRoot = downRoot
                val compactAtDown = currentCollapse() > .60f
                val committed = currentSelection
                val direction = if (isLtr) 1f else -1f
                val step = metrics.expandedCell.coerceAtLeast(1f)
                val localX = downRoot.x - rootOrigin.x
                val logicalX = if (isLtr) localX else size.width - localX
                val settingsHit = settingsCoordinates?.takeIf { it.isAttached && it.size.width > 0 && it.size.height > 0 }
                    ?.boundsInRoot()?.contains(downRoot) == true
                val tapped = songChromeNavigationPageAtDown(logicalX, metrics.inset, step,
                    count, compactAtDown, settingsHit) ?: return@awaitEachGesture
                val origin = if (followPageSelection) presentedPosition() else motion.grab(presentedPosition())
                touch = downRoot - rootOrigin
                touchedTab = if (compactAtDown) committed else tapped
                motion.press()
                if (!followPageSelection && !compactAtDown && count > 1 && abs(tapped - origin) > .45f)
                    motion.preview(tapped.toFloat())
                tracker.resetTracking()
                tracker.addPosition(down.uptimeMillis, downRoot)
                var dragValue = origin
                var dragging = false
                var cancelled = false
                var released = false
                try {
                    while (!released && !cancelled) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || change.isConsumed || coordinates.isAttached.not() ||
                            event.changes.count { it.pressed } > 1) {
                            cancelled = true
                            continue
                        }
                        val root = coordinates.localToRoot(change.position)
                        touch = root - rootOrigin
                        tracker.addPosition(change.uptimeMillis, root)
                        val delta = root - previousRoot
                        val distance = root - downRoot
                        previousRoot = root
                        if (change.changedToUpIgnoreConsumed()) {
                            val local = root - rootOrigin
                            val outside = local.x < -16.dp.toPx() || local.x > size.width + 16.dp.toPx() ||
                                local.y < -20.dp.toPx() || local.y > size.height + 20.dp.toPx()
                            if (outside && !dragging) { cancelled = true; continue }
                            val velocity = (tracker.calculateVelocity().x * direction / step).coerceIn(-12f, 12f)
                            val releaseVelocity = if (dragging && !compactAtDown) motion.releaseVelocity(velocity) else velocity
                            val target = when {
                                compactAtDown -> committed
                                dragging -> songChromeNavigationProjectedTarget(motion.value, releaseVelocity, motionCount).coerceIn(0, count - 1)
                                else -> tapped
                            }
                            releaseTab(target, acceptedTap = !dragging, compactAtDown = compactAtDown)
                            if (followPageSelection) motion.releaseDockToPage(currentPagePosition(), releaseVelocity,
                                destination = target)
                            else motion.settle(target.toFloat(), if (dragging) releaseVelocity else null)
                            commit(target, compactAtDown)
                            change.consume()
                            released = true
                        } else if (change.pressed) {
                            if (!dragging && distance.getDistance() > viewConfiguration.touchSlop) {
                                if (abs(distance.x) > abs(distance.y)) {
                                    dragging = true
                                    dragValue = motion.grab(presentedPosition())
                                } else { cancelled = true; continue }
                            }
                            if (dragging) {
                                if (!compactAtDown && count > 1) {
                                    dragValue += delta.x * direction / step
                                    motion.drag(dragValue, tracker.calculateVelocity().x * direction / step)
                                }
                                change.consume()
                            }
                        }
                    }
                } finally {
                    if (!released) {
                        motion.release()
                        if (followPageSelection) motion.releaseDockToPage(currentPagePosition(), velocity = 0f)
                        else motion.settle(currentSelection.toFloat(), velocity = 0f)
                    }
                }
            }
        }) {
        Layout(modifier = Modifier.fillMaxSize().graphicsLayer {
            if (elastic) {
                val pressure = motion.pressProgress
                scaleX = 1f + 3.dp.toPx() / size.width.coerceAtLeast(1f) * pressure
                scaleY = 1f + 1.5f.dp.toPx() / size.height.coerceAtLeast(1f) * pressure
                translationX = 3.dp.toPx() * tanh((touch.x - size.width / 2f) / size.width.coerceAtLeast(1f)) * pressure
            }
        }, content = {
            val thickness = { 1f + .13f * motion.pressProgress.coerceIn(0f, 1f) }
            if (followPageSelection && Build.VERSION.SDK_INT >= 33 && material != null &&
                material.quality != SongChromeQuality.Efficient) {
                val density = LocalDensity.current.density
                // Keep outer bounds synchronous with layout so per-frame resizing never lags by 1 frame.
                val outerBodyHolder = remember { NavigationOuterBodyHolder() }
                // Reserve a fixed drawing margin inside the empty optical layer.
                // The same contour clips the live backdrop and shapes its refraction.
                Box(Modifier.fillMaxSize()
                    .layout { measurable, constraints ->
                        val sideApron = 4.dp.roundToPx()
                        val verticalApron = 8.dp.roundToPx()
                        val width = constraints.maxWidth
                        val height = constraints.maxHeight
                        val surface = measurable.measure(Constraints.fixed(width + 2 * sideApron,
                            height + 2 * verticalApron))
                        outerBodyHolder.rect = Rect(sideApron.toFloat(), verticalApron.toFloat(),
                            (sideApron + width).toFloat(), (verticalApron + height).toFloat())
                        layout(width, height) { surface.place(-sideApron, -verticalApron) }
                    }
                    .songChromeNavigationBody(NavigationCapsule, thickness = thickness,
                        accountFusion = {
                            val body = outerBodyHolder.rect
                            val collapsed = currentCollapse().coerceIn(0f, 1f)
                            val tabIndex = touchedTab.takeIf { it in 0 until count } ?: currentSelection
                            val tabCenter = lerp(metrics.inset + (tabIndex + .5f) * metrics.expandedCell,
                                body.width / 2f, collapsed)
                            val rebound = if (elastic) motion.lensReboundProgress *
                                (1f - chromeSmoothPhase(collapsed, .12f, .84f)) else 0f
                            navigationOuterGlassContour(body, tabCenter, isLtr, rebound, density)
                        }, archiveConsumer = ArchiveRimConsumer.Dock))
            } else {
                val outerGlassRebound = if (followPageSelection && elastic) Modifier.graphicsLayer {
                    val expanded = 1f - chromeSmoothPhase(currentCollapse(), .12f, .84f)
                    val press = motion.pressProgress.coerceIn(0f, 1f)
                    val rebound = motion.lensReboundProgress
                    scaleX = 1f + expanded * (12.dp.toPx() * rebound - 6.dp.toPx() * press) /
                        size.width.coerceAtLeast(1f)
                    scaleY = 1f + expanded * (8.dp.toPx() * rebound - 3.dp.toPx() * press) /
                        size.height.coerceAtLeast(1f)
                }.drawWithContent {
                    motion.lensReboundProgress
                    drawContent()
                } else Modifier
                Box(Modifier.fillMaxSize().then(outerGlassRebound)
                    .songChromeNavigationBody(NavigationCapsule, thickness = thickness,
                        archiveConsumer = ArchiveRimConsumer.Dock).clip(NavigationCapsule))
            }

            NavigationItems(selectedIndex, items, itemTestTag, itemContent, collapse, verticalCollapse, compact, enabled, expandedWidthPx,
                compactWidthPx, motion, replica = false, showDirectSelection = !recordSelection,
                onActivate = ::activate, settingsAction = trailingSettings, settingsVisual = settingsVisual,
                settingsForeground = settingsForeground, onSettingsPositioned = { settingsCoordinates = it },
                tapFeedbackIndex = tapFeedbackIndex)

            if (recordSelection && material != null) {
                NavigationItems(selectedIndex, items, itemTestTag, itemContent, collapse, verticalCollapse, compact, false, expandedWidthPx,
                    compactWidthPx, motion, replica = true, showDirectSelection = false, onActivate = {},
                    settingsAction = trailingSettings, settingsVisual = settingsVisual, tapFeedbackIndex = tapFeedbackIndex,
                    modifier = Modifier.alpha(0f)
                        .drawWithContent {
                            drawContent()
                            replicaDrawRevision[0]++
                        }
                        .layerBackdrop(tabsBackdrop)
                        .readyNavigationSource(material.source)
                        .chromeReferenceGlass(material.source.forArchiveRimConsumer(ArchiveRimConsumer.Replica),
                            material.quality, material.dark, NavigationCapsule,
                            ChromeMaterialRole.Navigation, renderEdges = false,
                            appearancePolicy = material.appearancePolicy, protectForeground = false,
                            surfaceTint = { Color.White.copy(alpha = (if (material.dark) .14f else .65f) *
                                (1f - chromeSmoothPhase(collapse()))) })
                        .clip(NavigationCapsule))
            }

            val lensOptics = if (fullyCompact) Modifier else if (recordSelection && selectionBackdrop != null && material != null)
                Modifier.readyNavigationSource(material.source)
                .chromeReferenceGlass(selectionBackdrop, material.quality, material.dark, NavigationCapsule,
                    ChromeMaterialRole.Lens, appearancePolicy = material.appearancePolicy, protectForeground = false,
                    thickness = {
                        // Observe the animated lens position so motion.velocity (non-snapshot on
                        // Animatable) and sliding-lens backdrop re-sampling stay live during glide
                        // and completely silent once settled.
                        presentedPosition()
                        .63f + .88f * motion.pressProgress.coerceIn(0f, 1f) +
                            .10f * abs(tanh(motion.velocity / 5f))
                    })
            else Modifier.clip(NavigationCapsule)
                .background(Color.White.copy(alpha = if (LocalSongChromeDark.current) .14f else .65f))
            Box(Modifier.fillMaxSize().testTag("chrome_navigation_lens")
                .graphicsLayer {
                    alpha = 1f - chromeSmoothPhase(collapse(), .12f, .84f)
                    if (elastic) {
                        presentedPosition()
                        val pressure = motion.pressProgress
                        val stretch = abs(tanh(motion.velocity / 5f)) * .15f
                        if (followPageSelection) {
                            val squash = pressure.coerceIn(0f, 1.04f)
                            val rebound = motion.lensReboundProgress
                            scaleX = 1f - .09f * squash + .095f * rebound + stretch
                            scaleY = 1f - .16f * squash + .14f * rebound - stretch * .40f
                        } else {
                            scaleX = 1f + .075f * pressure + stretch
                            scaleY = 1f - .075f * pressure - stretch * .40f
                        }
                    }
                }.then(lensOptics)
                .then(if (enabled && !compact) Modifier.semantics {
                    chromeNavigationLensPosition = presentedPosition()
                    chromeNavigationLensPressed = motion.pressed
                } else Modifier.clearAndSetSemantics {}))

            // Draw the touch reflection only once, above the optical selection.
            Box(Modifier.fillMaxSize().clip(NavigationCapsule).drawWithCache {
                val radius = (size.minDimension * 1.5f).coerceAtLeast(36.dp.toPx())
                val glow = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = .075f), Color.Transparent),
                    Offset.Zero,
                    radius,
                )
                onDrawWithContent {
                    val pressure = if (elastic) motion.pressProgress.coerceIn(0f, 1f) else 0f
                    if (pressure > .001f) {
                        val center = Offset(touch.x.coerceIn(0f, size.width), touch.y.coerceIn(0f, size.height))
                        translate(center.x, center.y) {
                            drawCircle(glow, radius, Offset.Zero, alpha = pressure)
                        }
                    }
                }
            })
        }) { children, constraints ->
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            val c = collapse().coerceIn(0f, 1f)
            val span = songChromeNavigationSpan(
                widthPx = w.toFloat(),
                expandedWidthPx = (expandedWidthPx ?: w).toFloat(),
                compactWidthPx = (compactWidthPx ?: w).toFloat(),
                slotCount = slotCount,
                collapse = c,
                expandedInsetPx = 4.dp.toPx(),
                compactInsetPx = 3.dp.toPx(),
            )
            val inset = span.inset
            val cell = span.cell
            metrics.expandedCell = cell
            metrics.inset = inset
            val lensW = span.slotWidth.coerceIn(1f, w.toFloat())
            val lensH = (h - 2f * inset).coerceAtLeast(1f)
            val surface = children[0].measure(Constraints.fixed(w, h))
            val foreground = children[1].measure(Constraints.fixed(w, h))
            val replica = if (recordSelection) children[2].measure(Constraints.fixed(w, h)) else null
            val lens = children[children.lastIndex - 1].measure(Constraints.fixed(lensW.roundToInt().coerceAtLeast(1), lensH.roundToInt().coerceAtLeast(1)))
            val light = children.last().measure(Constraints.fixed(w, h))
            layout(w, h) {
                val x = span.slotLeft(presentedPosition(), c)
                val xi = x.roundToInt()
                val yi = inset.roundToInt()
                val dx = x - xi
                val dy = inset - yi
                fun placeLens() {
                    if (dx == 0f && dy == 0f) lens.placeRelative(xi, yi)
                    else lens.placeRelativeWithLayer(xi, yi) {
                        translationX = if (isLtr) dx else -dx
                        translationY = dy
                    }
                }
                surface.place(0, 0)
                if (!recordSelection) placeLens()
                foreground.place(0, 0)
                replica?.place(0, 0)
                if (recordSelection) placeLens()
                light.place(0, 0)
            }
        }
    }
}

/** The existing page mapping must be ready before either new optical input draws. */
private class ChromeCombinedSelectionBackdrop(
    private val primary: Backdrop,
    private val secondary: LayerBackdrop,
    private val secondaryRevision: () -> Long,
) : Backdrop, ChromeBackdropRecordingCache {
    override val isCoordinatesDependent: Boolean = primary.isCoordinatesDependent || secondary.isCoordinatesDependent

    override fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBackdrop(
        density: androidx.compose.ui.unit.Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit)?,
    ) {
        with(primary) { drawBackdrop(density, coordinates, layerBlock) }
        with(secondary) { drawBackdrop(density, coordinates, layerBlock) }
    }

    override fun androidx.compose.ui.graphics.drawscope.DrawScope.canReuseRecordedBackdrop(
        state: ChromeBackdropRecordingState,
        coordinates: LayoutCoordinates?,
        bufferSize: androidx.compose.ui.unit.IntSize,
        opticalScale: Float,
        contentSize: androidx.compose.ui.geometry.Size,
        apronPadding: Float,
    ): Boolean {
        val cacheable = primary as? ChromeBackdropRecordingCache ?: return false
        val rev = secondaryRevision()
        val prevRev = state.combinedRevision
        val primaryMatches = with(cacheable) {
            canReuseRecordedBackdrop(state, coordinates, bufferSize, opticalScale, contentSize, apronPadding)
        }
        state.combinedRevision = rev
        return primaryMatches && prevRev == rev
    }
}

private fun Modifier.readyNavigationSource(source: Backdrop): Modifier = composed {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    this.onGloballyPositioned { coordinates = it }.drawWithContent {
        val positioned = coordinates
        if (positioned?.isAttached == true) {
            val ready = source as? ChromeReadySource
            if (ready == null) drawContent() else ready.drawWhenReady(positioned) { drawContent() }
        }
    }
}

@Composable
private fun NavigationItems(
    selection: Int,
    destinations: List<GlassTabItem>,
    itemTestTag: (Int) -> String,
    itemContent: (@Composable (Int, Color) -> Unit)?,
    collapse: () -> Float,
    verticalCollapse: () -> Float,
    compact: Boolean,
    enabled: Boolean,
    expandedWidthPx: Int?,
    compactWidthPx: Int?,
    motion: SongChromeNavigationMotion,
    replica: Boolean,
    showDirectSelection: Boolean,
    onActivate: (Int) -> Unit,
    modifier: Modifier = Modifier,
    settingsAction: (() -> Unit)? = null,
    settingsVisual: SurfaceVisual? = null,
    settingsForeground: SurfaceVisual? = null,
    onSettingsPositioned: (LayoutCoordinates) -> Unit = {},
    tapFeedbackIndex: (() -> Int)? = null,
) {
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val inputModeManager = LocalInputModeManager.current
    Layout(modifier = modifier.fillMaxSize().then(if (replica) Modifier.clearAndSetSemantics {} else Modifier), content = {
        destinations.forEachIndexed { index, destination ->
            val chosen = selection == index
            val shown = !compact || chosen
            var focused by remember { mutableStateOf(false) }
            val highlight = replica || ((compact || showDirectSelection) && chosen)
            val tint = if (highlight) SoftLiquidNavigationSelection.icon else SoftLiquidPearlWhite
            Column(Modifier.fillMaxSize()
                .graphicsLayer {
                    alpha = if (chosen) 1f else 1f - chromeSmoothPhase(collapse(), .08f, .60f)
                    if (replica && tapFeedbackIndex == null) {
                        val scale = 1f + .09f * motion.pressProgress.coerceIn(0f, 1f)
                        scaleX = scale; scaleY = scale
                    }
                }
                .then(if (!replica && shown && enabled) Modifier
                    .testTag(itemTestTag(index))
                    .semantics(mergeDescendants = true) {
                        contentDescription = destination.label
                        role = if (compact) Role.Button else Role.Tab
                        selected = chosen
                        onClick(if (compact) "展开音乐底栏" else "切换到${destination.label}") { onActivate(index); true }
                    }.onFocusChanged { focused = it.isFocused }
                    .onKeyEvent { event ->
                        val target = when (event.key) {
                            Key.DirectionRight -> (index + if (isLtr) 1 else -1).coerceIn(0, destinations.lastIndex)
                            Key.DirectionLeft -> (index + if (isLtr) -1 else 1).coerceIn(0, destinations.lastIndex)
                            Key.MoveHome -> 0
                            Key.MoveEnd -> destinations.lastIndex
                            Key.Enter, Key.Spacebar, Key.DirectionCenter -> index
                            else -> null
                        }
                        if (target == null) false else {
                            if (event.type == KeyEventType.KeyUp) onActivate(if (compact) selection else target)
                            true
                        }
                    }.focusable()
                else Modifier.clearAndSetSemantics {})
                .drawWithContent {
                    if (tapFeedbackIndex?.invoke() == index && motion.pressProgress != 0f) {
                        val zoom = 1f - .16f * motion.pressProgress.coerceIn(-.42f, 1.04f)
                        scale(zoom) { this@drawWithContent.drawContent() }
                    } else drawContent()
                    if (focused && !replica && shown && enabled && inputModeManager.inputMode == InputMode.Keyboard)
                        drawRoundRect(SoftLiquidNavigationSelection.icon.copy(alpha = .8f),
                        cornerRadius = CornerRadius(size.height / 2f), style = Stroke(2.dp.toPx()))
                }, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                if (itemContent != null) itemContent(index, tint)
                else {
                    SoftLiquidIcon(destination.glyph, tint = tint,
                        modifier = Modifier.size(25.dp).graphicsLayer { translationY = 7.dp.toPx() * verticalCollapse().coerceIn(0f, 1f) })
                    SongText(destination.label, fontSize = 10.sp, lineHeight = 14.sp,
                        color = if (highlight) SoftLiquidNavigationSelection.label else SoftLiquidPearlWhite,
                        fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.width(IntrinsicSize.Max).graphicsLayer { alpha = 1f - chromeSmoothPhase(collapse(), 0f, .65f) })
                }
            }
        }
        if (settingsAction != null) {
            val currentSettings by rememberUpdatedState(settingsAction)
            val tint = if (replica) SoftLiquidNavigationSelection.icon else SoftLiquidPearlWhite
            val source = if (replica || settingsVisual == null) Modifier else Modifier
                .onGloballyPositioned(onSettingsPositioned)
                .surfaceControlSource(settingsVisual, listOf(SettingsCardSourceKey), 27.dp)
            Box(Modifier.fillMaxSize().clipToBounds().then(source)
                .graphicsLayer {
                    alpha = if (replica && settingsVisual?.replaced() == true) 0f
                        else 1f - chromeSmoothPhase(collapse(), .08f, .60f)
                }
                .then(if (!replica && !compact && enabled) Modifier
                    .testTag("chrome_tab_settings")
                    .semantics(mergeDescendants = true) { contentDescription = "设置" }
                    .clickable(interactionSource = null, indication = null, role = Role.Button,
                        onClickLabel = "打开设置", onClick = { currentSettings() })
                else Modifier.clearAndSetSemantics {}), contentAlignment = Alignment.Center) {
                Column(Modifier.fillMaxSize().then(if (!replica && settingsForeground != null)
                    Modifier.recordSurfaceVisual(settingsForeground) else Modifier),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    SoftLiquidIcon(SoftLiquidGlyph.SETTINGS, tint = tint,
                        modifier = Modifier.size(25.dp).graphicsLayer { translationY = 7.dp.toPx() * verticalCollapse().coerceIn(0f, 1f) })
                    SongText("设置", fontSize = 10.sp, lineHeight = 14.sp,
                        color = if (replica) SoftLiquidNavigationSelection.label else SoftLiquidPearlWhite,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.graphicsLayer { alpha = 1f - chromeSmoothPhase(collapse(), 0f, .65f) })
                }
            }
        }
    }) { children, constraints ->
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val c = collapse().coerceIn(0f, 1f)
        val slotCount = destinations.size + if (settingsAction != null) 1 else 0
        val span = songChromeNavigationSpan(
            widthPx = w.toFloat(),
            expandedWidthPx = (expandedWidthPx ?: w).toFloat(),
            compactWidthPx = (compactWidthPx ?: w).toFloat(),
            slotCount = slotCount,
            collapse = c,
            expandedInsetPx = 4.dp.toPx(),
            compactInsetPx = 3.dp.toPx(),
        )
        val inset = span.inset
        val cell = span.cell
        val itemW = span.slotWidth.roundToInt().coerceIn(1, w)
        val itemH = (h - 2f * inset).roundToInt().coerceAtLeast(1)
        val settingsWidth = if (compact) 0 else (cell * (1f - chromeSmoothPhase(c, 0f, .60f)))
            .roundToInt().coerceIn(0, w)
        val items = children.mapIndexed { index, child ->
            if (index == destinations.size) child.measure(Constraints.fixed(settingsWidth, if (settingsWidth == 0) 0 else itemH))
            else child.measure(Constraints.fixed(itemW, itemH))
        }
        val yi = inset.roundToInt()
        val dy = inset - yi
        layout(w, h) { items.forEachIndexed { index, item ->
            val x = if (index == destinations.size) w - inset - settingsWidth
                else span.slotLeft(index.toFloat(), c) + (span.slotWidth - itemW) * .5f
            val xi = x.roundToInt()
            val dx = x - xi
            if (dx == 0f && dy == 0f) item.placeRelative(xi, yi)
            else item.placeRelativeWithLayer(xi, yi) {
                translationX = if (isLtr) dx else -dx
                translationY = dy
            }
        } }
    }
}
