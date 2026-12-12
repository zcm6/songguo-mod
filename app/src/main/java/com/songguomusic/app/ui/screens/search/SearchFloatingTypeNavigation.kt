/*
 * Search-only adaptation of SONG's SongChromeNavigationLens, using its shared
 * Glass Island 1.4.0 / AndroidLiquidGlass primitives and existing motion owner.
 * Upstream Apache-2.0 license and attribution remain in components/chrome/.
 */
package com.songguomusic.app.ui.screens.search

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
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
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.ui.components.SoftLiquidNavigationSelection
import androidx.compose.ui.text.font.FontWeight
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.chrome.ChromeMaterialRole
import com.songguomusic.app.ui.components.chrome.ChromeReadySource
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.chrome.SongChromeExpandedDockHeight
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationMotion
import com.songguomusic.app.ui.components.chrome.SongChromeQuality
import com.songguomusic.app.ui.components.chrome.chromeReferenceGlass
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromeNavigationPageAtDown
import com.songguomusic.app.ui.components.chrome.songChromeNavigationProjectedTarget
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

private val SearchTypeCapsule = RoundedCornerShape(percent = 50)

private class SearchTypeMetrics {
    var cell = 1f
    var inset = 0f
}

internal fun SearchResultKind.label(source: MusicSource): String = when (this) {
    SearchResultKind.SONGS -> if (source == MusicSource.QISHUI) "单曲" else "歌曲"
    SearchResultKind.ARTISTS -> "歌手"
    SearchResultKind.ALBUMS -> "专辑"
    SearchResultKind.PLAYLISTS -> "歌单"
}
private val SearchResultKind.glyph: SoftLiquidGlyph
    get() = when (this) {
        SearchResultKind.SONGS -> SoftLiquidGlyph.LIBRARY
        SearchResultKind.ARTISTS -> SoftLiquidGlyph.USER
        SearchResultKind.ALBUMS -> SoftLiquidGlyph.ALBUM
        SearchResultKind.PLAYLISTS -> SoftLiquidGlyph.QUEUE
    }

/** The real dock's two-stage optical navigation, scoped to this source's search kinds. */
@Composable
internal fun SearchFloatingTypeNavigation(
    selected: SearchResultKind,
    onSelect: (SearchResultKind) -> Unit,
    source: MusicSource,
    modifier: Modifier = Modifier,
    inputAllowed: () -> Boolean,
    kinds: List<SearchResultKind>,
) {
    val policy = LocalSongMotion.current
    val material = rememberSongChromeNavigationMaterial()
    val scope = rememberCoroutineScope()
    val selectedIndex = kinds.indexOf(selected).coerceAtLeast(0)
    val motion = remember(scope, kinds) {
        SongChromeNavigationMotion(scope, selectedIndex.toFloat(), kinds.size.coerceAtLeast(2), policy)
    }
    SideEffect { motion.updateMotion(policy) }
    val currentSelection by rememberUpdatedState(selectedIndex)
    val currentKinds by rememberUpdatedState(kinds)
    val currentMotion by rememberUpdatedState(motion)
    val currentSelect by rememberUpdatedState(onSelect)
    val currentInputAllowed by rememberUpdatedState(inputAllowed)
    val acceptsInput = inputAllowed()
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val haptic = LocalHapticFeedback.current
    val metrics = remember { SearchTypeMetrics() }
    var ownerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var touch by remember { mutableStateOf(Offset.Zero) }
    val elastic = policy.spatialMotionEnabled && material?.quality != SongChromeQuality.Efficient
    val recordSelection = material != null && material.quality != SongChromeQuality.Efficient
    val tabsBackdrop = rememberLayerBackdrop()
    // Page -> white replica -> lens is a one-way graph, identical to the dock.
    val selectionBackdrop = material?.source?.let { rememberCombinedBackdrop(it, tabsBackdrop) }

    fun commit(index: Int) {
        if (!currentInputAllowed() || currentMotion !== motion || currentKinds != kinds) return
        val target = index.coerceIn(0, kinds.lastIndex)
        if (target != currentSelection) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        if (currentInputAllowed()) currentSelect(kinds[target])
    }
    fun activate(index: Int) {
        if (!currentInputAllowed() || currentMotion !== motion || currentKinds != kinds) return
        val target = index.coerceIn(0, kinds.lastIndex)
        motion.release()
        motion.settle(target.toFloat())
        commit(target)
    }
    LaunchedEffect(selectedIndex, motion) {
        if (!motion.pressed) motion.settle(selectedIndex.toFloat())
    }
    LaunchedEffect(acceptsInput) {
        if (!acceptsInput) {
            motion.release()
            motion.settle(currentSelection.toFloat(), velocity = 0f)
        }
    }
    DisposableEffect(motion) { onDispose { motion.cancel() } }

    Box(modifier.fillMaxWidth().padding(
        start = SearchResultRowMetrics.ContentStart, end = SearchResultRowMetrics.PaintedEnd,
    ), contentAlignment = Alignment.Center) {
        // Only children stretch. The owner and root-space gesture coordinates stay stable.
        Box(Modifier.fillMaxWidth().height(SongChromeExpandedDockHeight)
            .testTag("search_floating_type_navigation")
            .onGloballyPositioned { ownerCoordinates = it }.selectableGroup()
            .then(if (!acceptsInput) Modifier.clearAndSetSemantics { } else Modifier.semantics {
                contentDescription = "搜索类型"
                stateDescription = kinds[currentSelection].label(source)
                customActions = listOf(
                    CustomAccessibilityAction("上一个搜索类型") { activate((currentSelection - 1).coerceAtLeast(0)); true },
                    CustomAccessibilityAction("下一个搜索类型") { activate((currentSelection + 1).coerceAtMost(kinds.lastIndex)); true },
                )
            })
            .pointerInput(motion, isLtr, acceptsInput) {
                if (!acceptsInput) return@pointerInput
                val tracker = VelocityTracker()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (down.isConsumed || !currentInputAllowed() ||
                        currentEvent.changes.count { it.pressed } != 1) return@awaitEachGesture
                    val coordinates = ownerCoordinates
                    if (coordinates?.isAttached != true) return@awaitEachGesture
                    val downRoot = coordinates.localToRoot(down.position)
                    val rootOrigin = coordinates.localToRoot(Offset.Zero)
                    val direction = if (isLtr) 1f else -1f
                    val step = metrics.cell.coerceAtLeast(1f)
                    val localX = downRoot.x - rootOrigin.x
                    val logicalX = if (isLtr) localX else size.width - localX
                    val tapped = songChromeNavigationPageAtDown(logicalX, metrics.inset, step,
                        kinds.size, compact = false, trailingActionHit = false) ?: return@awaitEachGesture
                    // Search's outer scrim must not acquire this control's DOWN.
                    down.consume()
                    val origin = motion.grab()
                    touch = downRoot - rootOrigin
                    motion.press()
                    if (abs(tapped - origin) > .45f) motion.preview(tapped.toFloat())
                    tracker.resetTracking()
                    tracker.addPosition(down.uptimeMillis, downRoot)
                    var previousRoot = downRoot
                    var dragValue = origin
                    var dragging = false
                    var cancelled = false
                    var released = false
                    try {
                        while (!released && !cancelled) {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null || !coordinates.isAttached || currentMotion !== motion || currentKinds != kinds ||
                                !currentInputAllowed() || event.changes.count { it.pressed } > 1) {
                                cancelled = true
                                continue
                            }
                            // The same DOWN reaches Final after our intentional consumption.
                            if (change.changedToDownIgnoreConsumed()) continue
                            if (change.isConsumed) { cancelled = true; continue }
                            val root = coordinates.localToRoot(change.position)
                            val delta = root - previousRoot
                            val distance = root - downRoot
                            previousRoot = root
                            touch = root - rootOrigin
                            tracker.addPosition(change.uptimeMillis, root)
                            if (change.changedToUpIgnoreConsumed()) {
                                val local = root - rootOrigin
                                val outside = local.x < -16.dp.toPx() || local.x > size.width + 16.dp.toPx() ||
                                    local.y < -20.dp.toPx() || local.y > size.height + 20.dp.toPx()
                                if (outside && !dragging) { cancelled = true; continue }
                                val fingerVelocity = (tracker.calculateVelocity().x * direction / step).coerceIn(-12f, 12f)
                                val releaseVelocity = if (dragging) motion.releaseVelocity(fingerVelocity) else fingerVelocity
                                val target = if (dragging)
                                    songChromeNavigationProjectedTarget(motion.value, releaseVelocity, kinds.size) else tapped
                                motion.release()
                                motion.settle(target.toFloat(), if (dragging) releaseVelocity else null)
                                commit(target)
                                change.consume()
                                released = true
                            } else if (change.pressed) {
                                if (!dragging && distance.getDistance() > viewConfiguration.touchSlop) {
                                    if (abs(distance.x) > abs(distance.y) && currentInputAllowed()) {
                                        dragging = true
                                        dragValue = motion.grab()
                                    } else { cancelled = true; continue }
                                }
                                if (dragging) {
                                    dragValue += delta.x * direction / step
                                    motion.drag(dragValue, tracker.calculateVelocity().x * direction / step)
                                    change.consume()
                                }
                            }
                        }
                    } finally {
                        if (currentMotion !== motion || currentKinds != kinds) {
                            motion.cancel()
                        } else if (!released) {
                            motion.release()
                            motion.settle(currentSelection.toFloat(), velocity = 0f)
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
                Box(Modifier.fillMaxSize().then(if (Build.VERSION.SDK_INT >= 31 && material != null)
                    Modifier.songChromePlaybackMaterial(SearchTypeCapsule,
                        thickness = { 1f + .13f * motion.pressProgress.coerceIn(0f, 1f) })
                    else Modifier.clearLiquidGlass(SearchTypeCapsule, role = GlassRenderRole.CONTROL))
                    .clip(SearchTypeCapsule))
                SearchTypeItems(kinds, selected, source, motion, replica = false,
                    enabled = acceptsInput, showDirectSelection = !recordSelection,
                    inputAllowed = { currentInputAllowed() }, onActivate = ::activate)
                if (recordSelection && material != null) {
                    SearchTypeItems(kinds, selected, source, motion, replica = true, enabled = false, showDirectSelection = false,
                        inputAllowed = { false }, onActivate = { },
                        modifier = Modifier.alpha(0f).layerBackdrop(tabsBackdrop)
                            .readySearchNavigationSource(material.source)
                            .chromeReferenceGlass(material.source, material.quality, material.dark, SearchTypeCapsule,
                                ChromeMaterialRole.Navigation, renderEdges = false,
                                appearancePolicy = material.appearancePolicy, protectForeground = false,
                                surfaceTint = { Color.White.copy(alpha = if (material.dark) .14f else .65f) })
                            .clip(SearchTypeCapsule))
                }
                val lensOptics = if (selectionBackdrop != null && material != null &&
                    material.quality != SongChromeQuality.Efficient) {
                    Modifier.readySearchNavigationSource(material.source)
                        .chromeReferenceGlass(selectionBackdrop, material.quality, material.dark, SearchTypeCapsule,
                            ChromeMaterialRole.Lens, appearancePolicy = material.appearancePolicy, protectForeground = false,
                            thickness = { .63f + .88f * motion.pressProgress.coerceIn(0f, 1f) +
                                .10f * abs(tanh(motion.velocity / 5f)) })
                } else Modifier.clip(SearchTypeCapsule)
                    .background(Color.White.copy(alpha = if (LocalSongChromeDark.current) .14f else .65f))
                Box(Modifier.fillMaxSize().testTag("search_type_navigation_lens")
                    .graphicsLayer {
                        if (elastic) {
                            val pressure = motion.pressProgress
                            val stretch = abs(tanh(motion.velocity / 5f)) * .15f
                            scaleX = 1f + .075f * pressure + stretch
                            scaleY = 1f - .075f * pressure - stretch * .40f
                        }
                    }.then(lensOptics).clearAndSetSemantics { })
                Box(Modifier.fillMaxSize().clip(SearchTypeCapsule).drawWithCache {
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
                }.clearAndSetSemantics { })
            }) { children, constraints ->
                val width = constraints.maxWidth
                val height = constraints.maxHeight
                val inset = 4.dp.toPx()
                val cell = ((width - inset * 2f) / kinds.size).coerceAtLeast(1f)
                metrics.cell = cell
                metrics.inset = inset
                val surface = children[0].measure(Constraints.fixed(width, height))
                val foreground = children[1].measure(Constraints.fixed(width, height))
                val replica = if (recordSelection) children[2].measure(Constraints.fixed(width, height)) else null
                val lens = children[children.lastIndex - 1].measure(Constraints.fixed(cell.roundToInt().coerceAtLeast(1),
                    (height - 2f * inset).roundToInt().coerceAtLeast(1)))
                val light = children.last().measure(Constraints.fixed(width, height))
                layout(width, height) {
                    val lensLeft = inset + motion.value * cell
                    val lensLeftInt = lensLeft.roundToInt()
                    val lensTopInt = inset.roundToInt()
                    val dx = lensLeft - lensLeftInt
                    val dy = inset - lensTopInt
                    fun placeLens() {
                        if (dx == 0f && dy == 0f) lens.placeRelative(lensLeftInt, lensTopInt)
                        else lens.placeRelativeWithLayer(lensLeftInt, lensTopInt) {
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
}

private fun Modifier.readySearchNavigationSource(source: Backdrop): Modifier = composed {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    this.onGloballyPositioned { coordinates = it }.drawWithContent {
        if (coordinates?.isAttached == true && (source as? ChromeReadySource)?.isReady(coordinates) != false) drawContent()
    }
}

/** Sharp normal symbols and the dock's white/active-colour optical input use one layout. */
@Composable
private fun SearchTypeItems(
    kinds: List<SearchResultKind>,
    selection: SearchResultKind,
    source: MusicSource,
    motion: SongChromeNavigationMotion,
    replica: Boolean,
    enabled: Boolean,
    showDirectSelection: Boolean,
    inputAllowed: () -> Boolean,
    onActivate: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    Layout(modifier = modifier.fillMaxSize().then(if (replica) Modifier.clearAndSetSemantics { } else Modifier), content = {
        kinds.forEachIndexed { index, kind ->
            val chosen = selection == kind
            val label = kind.label(source)
            var focused by remember { mutableStateOf(false) }
            val highlight = replica || (showDirectSelection && chosen)
            val tint = if (highlight) SoftLiquidNavigationSelection.icon else SoftLiquidPearlWhite
            Column(Modifier.fillMaxSize().graphicsLayer {
                if (replica) {
                    val scale = 1f + .09f * motion.pressProgress.coerceIn(0f, 1f)
                    scaleX = scale; scaleY = scale
                }
            }.then(if (!replica && enabled) Modifier
                .testTag("search_floating_tab_${kind.name.lowercase()}")
                .semantics(mergeDescendants = true) {
                    contentDescription = label
                    role = Role.Tab
                    selected = chosen
                    onClick("切换到$label") {
                        if (inputAllowed()) { onActivate(index); true } else false
                    }
                }.onFocusChanged { focused = it.isFocused }
                .onKeyEvent { event ->
                    val target = when (event.key) {
                        Key.DirectionRight -> (index + if (isLtr) 1 else -1).coerceIn(0, kinds.lastIndex)
                        Key.DirectionLeft -> (index + if (isLtr) -1 else 1).coerceIn(0, kinds.lastIndex)
                        Key.MoveHome -> 0
                        Key.MoveEnd -> kinds.lastIndex
                        Key.Enter, Key.Spacebar, Key.DirectionCenter -> index
                        else -> null
                    }
                    if (target == null || !inputAllowed()) false else {
                        if (event.type == KeyEventType.KeyUp) onActivate(target)
                        true
                    }
                }.focusable()
                else Modifier.clearAndSetSemantics { })
                .drawWithContent {
                    drawContent()
                    if (focused && !replica) drawRoundRect(SoftLiquidNavigationSelection.icon.copy(alpha = .8f),
                        cornerRadius = CornerRadius(size.height / 2f), style = Stroke(2.dp.toPx()))
                }, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                SoftLiquidIcon(kind.glyph, tint = tint, modifier = Modifier.size(25.dp))
                SongText(label, fontSize = 10.sp, lineHeight = 14.sp,
                    color = if (highlight) SoftLiquidNavigationSelection.label else SoftLiquidPearlWhite,
                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }) { children, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val inset = 4.dp.toPx()
        val cell = ((width - inset * 2f) / kinds.size).coerceAtLeast(1f)
        val itemWidth = cell.roundToInt().coerceAtLeast(1)
        val itemHeight = (height - inset * 2f).roundToInt().coerceAtLeast(1)
        val items = children.map { it.measure(Constraints.fixed(itemWidth, itemHeight)) }
        layout(width, height) {
            items.forEachIndexed { index, item -> item.placeRelative((inset + index * cell).roundToInt(), inset.roundToInt()) }
        }
    }
}
