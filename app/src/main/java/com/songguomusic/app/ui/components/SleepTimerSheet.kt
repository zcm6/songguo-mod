/*
 * The local selector reuses SONG's Glass Island 1.4 / AndroidLiquidGlass
 * navigation optics and motion primitives. Upstream Apache-2.0 attribution
 * remains in components/chrome/LICENSE-APACHE-2.0.txt and NOTICE.txt.
 */
package com.songguomusic.app.ui.components

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.songguomusic.app.player.SleepTimerState
import com.songguomusic.app.ui.components.chrome.ChromeMaterialRole
import com.songguomusic.app.ui.components.chrome.ChromeReadySource
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationMotion
import com.songguomusic.app.ui.components.chrome.SongChromeQuality
import com.songguomusic.app.ui.components.chrome.chromeReferenceGlass
import com.songguomusic.app.ui.components.chrome.chromeSmoothPhase
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.rootPagerAwareClickable
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

private val TimerText: Color
    @Composable get() = playbackGlassForegroundColor(ClearGlassInk)
private val TimerSecondaryText: Color
    @Composable get() = playbackGlassForegroundColor(ClearGlassSecondaryInk)
private val TimerPresets = listOf(10, 20, 30, 45, 60, 90)
private val TimerCapsule = RoundedCornerShape(percent = 50)

/** The outer source-to-sheet carrier and all timer actions remain owned by their existing hosts. */
@Composable
fun SleepTimerSheet(
    timerState: SleepTimerState,
    glassColor: Color,
    activeTint: Color = SoftLiquidActiveTint,
    onSetTimer: (minutes: Int, finishCurrentTrack: Boolean) -> Unit,
    onCancelTimer: () -> Unit,
    onFinishCurrentTrackChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val policy = LocalSongMotion.current
    var showCustom by rememberSaveable { mutableStateOf(false) }
    var customHours by rememberSaveable { mutableIntStateOf((timerState.durationMinutes ?: 30) / 60) }
    var customMinutes by rememberSaveable { mutableIntStateOf((timerState.durationMinutes ?: 30) % 60) }
    var finishCurrentTrack by rememberSaveable { mutableStateOf(timerState.finishCurrentTrack) }
    LaunchedEffect(timerState.finishCurrentTrack) { finishCurrentTrack = timerState.finishCurrentTrack }
    val panelMotion = rememberGlassPanelMotion(returnKey = "sleep-timer", kind = SourceSurfaceKind.PANEL)
    val currentDismiss by rememberUpdatedState(onDismiss)
    val currentTimer by rememberUpdatedState(timerState)
    val currentSetTimer by rememberUpdatedState(onSetTimer)
    val currentCancelTimer by rememberUpdatedState(onCancelTimer)
    val currentFinishChange by rememberUpdatedState(onFinishCurrentTrackChange)
    val scope = rememberCoroutineScope()
    val mode = remember(scope) { SongChromeNavigationMotion(scope, if (showCustom) 1f else 0f, 2, policy) }
    SideEffect { mode.updateMotion(policy) }
    LaunchedEffect(showCustom, mode) { mode.settle(if (showCustom) 1f else 0f) }
    DisposableEffect(mode) { onDispose { mode.cancel() } }

    fun acceptsInput() = !panelMotion.closing && panelMotion.referenceChildInput?.returningToBrowse != true
    fun selectMode(custom: Boolean) {
        if (!acceptsInput()) return
        if (custom && !showCustom) {
            val last = currentTimer.durationMinutes ?: 30
            customHours = last / 60
            customMinutes = last % 60
        }
        showCustom = custom
        mode.settle(if (custom) 1f else 0f)
    }
    val dismiss: () -> Unit = { panelMotion.dismiss { currentDismiss() } }
    SourceModalSheet(
        panelMotion = panelMotion,
        onDismissRequest = dismiss,
        scrimColor = Color.Black.copy(alpha = .28f),
        title = "定时关闭",
    ) {
        // Explicitly use this sheet's real page/artwork recording, never a control or a replica.
        val backdrop = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current
        ProvideSongChromePlaybackMaterial(backdrop, dark = LocalSongChromeDark.current,
            reducedMotion = !policy.spatialMotionEnabled) {
            Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                MenuChildSheetGlass(com.songguomusic.app.ui.glass.UiLayerSpec.ModalSheetShape, Modifier.fillMaxWidth(), glassColor) {
                    Column(Modifier.fillMaxWidth().glassForegroundReveal()
                        .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Box(Modifier.align(Alignment.CenterHorizontally)
                            .width(com.songguomusic.app.ui.glass.UiLayerSpec.SheetHandleWidth)
                            .height(com.songguomusic.app.ui.glass.UiLayerSpec.SheetHandleHeight)
                            .clip(com.songguomusic.app.ui.glass.UiLayerSpec.SheetHandleShape)
                            .background(com.songguomusic.app.ui.glass.UiLayerSpec.SheetHandleColor))
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("定时关闭", color = TimerText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(3.dp))
                                TimerStatus(timerState)
                            }
                            TimerGlassSwitch(timerState.isActive, activeTint,
                                label = "定时开关", enabled = acceptsInput(), onCheckedChange = {
                                    if (acceptsInput()) {
                                        if (it) currentSetTimer(currentTimer.durationMinutes ?: 30, finishCurrentTrack)
                                        else currentCancelTimer()
                                    }
                                })
                            GlassIconButton(onClick = dismiss, modifier = Modifier.size(44.dp), trackSource = false) {
                                Icon(Icons.Rounded.Close, "关闭定时面板", Modifier.size(20.dp), tint = TimerSecondaryText)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        TimerModeNavigation(showCustom, mode, activeTint, enabled = acceptsInput(),
                            onSelect = ::selectMode)
                        Spacer(Modifier.height(8.dp))

                        // Both modes have one destination size. Only their layers move; changing the
                        // logical target immediately removes the old native input subtree.
                        val editorHeight = 152.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                        val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
                        Box(Modifier.fillMaxWidth().height(editorHeight).clipToBounds()) {
                            Column(Modifier.fillMaxSize().paintOnlyRetiringScene(showCustom)
                                .graphicsLayer {
                                    val p = mode.value.coerceIn(0f, 1f)
                                    translationX = (if (ltr) -1f else 1f) * size.width * .12f * p
                                    alpha = 1f - chromeSmoothPhase(p)
                                }.verticalScroll(rememberScrollState()).heightIn(min = editorHeight),
                                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                                TimerPresets.chunked(3).forEach { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        row.forEach { minutes ->
                                            TimerPresetButton(minutes,
                                                chosen = timerState.isActive && timerState.durationMinutes == minutes,
                                                activeTint = activeTint,
                                                enabled = !showCustom && acceptsInput(),
                                                onClick = {
                                                    if (!showCustom && acceptsInput()) currentSetTimer(minutes, finishCurrentTrack)
                                                }, modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                            Column(Modifier.fillMaxSize().paintOnlyRetiringScene(!showCustom)
                                .graphicsLayer {
                                    val p = mode.value.coerceIn(0f, 1f)
                                    translationX = (if (ltr) 1f else -1f) * size.width * .12f * (1f - p)
                                    alpha = chromeSmoothPhase(p)
                                }.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                TimerTimePickers(customHours, customMinutes, enabled = showCustom && acceptsInput(),
                                    onHoursChange = { if (showCustom && acceptsInput()) customHours = it.coerceIn(0, 12) },
                                    onMinutesChange = { if (showCustom && acceptsInput()) customMinutes = it.coerceIn(0, 59) })
                                val duration = customDurationMinutes(customHours, customMinutes)
                                TimerGlassAction(if (timerState.isActive) "更新定时" else "开始定时",
                                    enabled = showCustom && acceptsInput() && duration != null,
                                    onClick = {
                                        if (showCustom && acceptsInput()) {
                                            customDurationMinutes(customHours, customMinutes)?.let {
                                                currentSetTimer(it, finishCurrentTrack)
                                                selectMode(false)
                                            }
                                        }
                                    })
                                if (duration == null) {
                                    Text(if (customHours == 0 && customMinutes == 0) "请选择至少 1 分钟" else "最长 12 小时",
                                        color = TimerSecondaryText, fontSize = 12.sp, textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(TimerSecondaryText.copy(alpha = .12f)))
                        Spacer(Modifier.height(6.dp))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("播完整首歌再停止", color = TimerText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                            Spacer(Modifier.width(8.dp))
                            TimerGlassSwitch(finishCurrentTrack, activeTint,
                                label = "播完整首歌再停止", enabled = acceptsInput(),
                                onCheckedChange = {
                                    if (acceptsInput()) {
                                        finishCurrentTrack = it
                                        if (currentTimer.isActive) currentFinishChange(it)
                                    }
                                })
                        }
                    }
                }
            }
        }
    }
}

/** The one-second countdown invalidates its label, not the glass controls or editor. */
@Composable
private fun TimerStatus(timerState: SleepTimerState) {
    var nowEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(timerState.endEpochMs, lifecycle) {
        if (timerState.endEpochMs == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (timerState.endEpochMs != null) {
                nowEpochMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }
    Text(when {
        timerState.waitingForTrackEnd -> "将在本曲结束后停止"
        timerState.endEpochMs != null -> "剩余 ${formatRemaining(timerState.endEpochMs, nowEpochMs)}"
        else -> "未开启 · 选择时长开始"
    }, color = TimerSecondaryText, fontSize = 12.sp, style = TextStyle(fontFeatureSettings = "tnum"))
}

/** Same one-way page -> white replica -> refracting lens graph as the bottom navigation. */
@Composable
private fun TimerModeNavigation(
    custom: Boolean,
    motion: SongChromeNavigationMotion,
    activeTint: Color,
    enabled: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    val material = rememberSongChromeNavigationMaterial()
    val selectionLayer = rememberLayerBackdrop()
    val recordSelection = material != null && material.quality != SongChromeQuality.Efficient
    val lensSource = material?.source?.let { rememberCombinedBackdrop(it, selectionLayer) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val policy = LocalSongMotion.current
    LaunchedEffect(pressed, enabled) { if (pressed && enabled) motion.press() else motion.release() }
    val currentSelect by rememberUpdatedState(onSelect)
    val currentEnabled by rememberUpdatedState(enabled)
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val shell = timerGlassSurface(TimerCapsule)
    val lens = if (recordSelection && material != null && lensSource != null) {
        Modifier.readyTimerSource(material.source).chromeReferenceGlass(lensSource, material.quality,
            material.dark, TimerCapsule, ChromeMaterialRole.Lens,
            thickness = { .63f + .88f * motion.pressProgress.coerceIn(0f, 1f) +
                .10f * abs(tanh(motion.velocity / 5f)) })
    } else Modifier.clearLiquidGlass(TimerCapsule)
        .background(Color.White.copy(alpha = if (LocalSongChromeDark.current) .14f else .65f), TimerCapsule)
    Layout(modifier = Modifier.fillMaxWidth()
        .height(48.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)).selectableGroup(), content = {
        Box(Modifier.fillMaxSize().then(shell))
        TimerModeLabels(custom, false, activeTint, enabled, interaction,
            onActivate = { if (currentEnabled) currentSelect(it == 1) },
            onArrow = { index, forward ->
                if (currentEnabled) currentSelect((index + if (forward == isLtr) 1 else -1).coerceIn(0, 1) == 1)
            })
        if (recordSelection && material != null) {
            TimerModeLabels(custom, true, activeTint, false, interaction, onActivate = {}, onArrow = { _, _ -> },
                modifier = Modifier.alpha(0f).layerBackdrop(selectionLayer)
                    .readyTimerSource(material.source)
                    .chromeReferenceGlass(material.source, material.quality, material.dark, TimerCapsule,
                        ChromeMaterialRole.Navigation, renderEdges = false,
                        surfaceTint = { Color.White.copy(alpha = if (material.dark) .14f else .65f) })
                    .clip(TimerCapsule))
        }
        Box(Modifier.fillMaxSize().graphicsLayer {
            if (policy.spatialMotionEnabled) {
                val pressure = motion.pressProgress
                val stretch = abs(tanh(motion.velocity / 5f)) * .10f
                scaleX = 1f + .045f * pressure + stretch
                scaleY = 1f - .045f * pressure - stretch * .4f
            }
        }.then(lens).clearAndSetSemantics { })
    }) { children, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val inset = 4.dp.roundToPx()
        val cell = ((width - inset * 2f) / 2f).coerceAtLeast(1f)
        val surface = children[0].measure(Constraints.fixed(width, height))
        val labels = children[1].measure(Constraints.fixed(width, height))
        val replica = if (recordSelection) children[2].measure(Constraints.fixed(width, height)) else null
        val selection = children.last().measure(Constraints.fixed(cell.roundToInt().coerceAtLeast(1),
            (height - inset * 2).coerceAtLeast(1)))
        layout(width, height) {
            surface.place(0, 0)
            labels.place(0, 0)
            replica?.place(0, 0)
            selection.placeRelative((inset + cell * motion.value).roundToInt(), inset)
        }
    }
}

@Composable
private fun TimerModeLabels(
    custom: Boolean,
    replica: Boolean,
    activeTint: Color,
    enabled: Boolean,
    interaction: MutableInteractionSource,
    onActivate: (Int) -> Unit,
    onArrow: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxSize().padding(4.dp).then(if (replica) Modifier.clearAndSetSemantics { } else Modifier)) {
        listOf("常用时长", "自定义").forEachIndexed { index, label ->
            var focused by remember { mutableStateOf(false) }
            // One shared pressure source is intentional: either segment deforms the same lens.
            Box(Modifier.weight(1f).fillMaxSize().clip(TimerCapsule)
                .then(if (!replica) Modifier.semantics { selected = custom == (index == 1) }
                    .onFocusChanged { focused = it.isFocused }
                    .onKeyEvent { event ->
                        if (!enabled || (event.key != Key.DirectionLeft && event.key != Key.DirectionRight)) false
                        else {
                            if (event.type == KeyEventType.KeyUp) onArrow(index, event.key == Key.DirectionRight)
                            true
                        }
                    }.rootPagerAwareClickable(interactionSource = interaction, indication = null, enabled = enabled,
                        role = Role.Tab, onClick = { onActivate(index) })
                    else Modifier.clearAndSetSemantics { })
                .drawWithContent {
                    drawContent()
                    if (focused && !replica) drawRoundRect(activeTint.copy(alpha = .75f),
                        cornerRadius = CornerRadius(size.height / 2f), style = Stroke(2.dp.toPx()))
                }, contentAlignment = Alignment.Center) {
                Text(label, color = if (replica) activeTint else TimerText, fontSize = 14.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun TimerPresetButton(
    minutes: Int,
    chosen: Boolean,
    activeTint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val policy = LocalSongMotion.current
    val selection = animateFloatAsState(if (chosen) 1f else 0f, policy.control(), label = "timerPresetSelection")
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.height(48.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)).clip(shape)
        .then(timerGlassSurface(shape)).drawWithContent {
            drawRoundRect(activeTint.copy(alpha = .13f * selection.value.coerceIn(0f, 1f)),
                cornerRadius = CornerRadius(16.dp.toPx()))
            drawContent()
            if (focused) drawRoundRect(activeTint.copy(alpha = .75f), cornerRadius = CornerRadius(16.dp.toPx()),
                style = Stroke(2.dp.toPx()))
        }.semantics(mergeDescendants = true) {
            selected = chosen
            contentDescription = "$minutes 分钟"
        }.rootPagerAwareClickable(interaction, rememberGlassIconIndication(GlassPressKind.Capsule,
            recordSourceAnchor = false), enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(minutes.toString(), color = TimerText, fontSize = 20.sp, fontWeight = FontWeight.Medium,
                style = TextStyle(fontFeatureSettings = "tnum"))
            Text("分", color = TimerSecondaryText, fontSize = 12.sp)
        }
    }
}

@Composable
private fun TimerTimePickers(
    hours: Int,
    minutes: Int,
    enabled: Boolean,
    onHoursChange: (Int) -> Unit,
    onMinutesChange: (Int) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // In a narrow split window the two 48dp controls must not overlap or shrink.
        if (maxWidth < 234.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TimerTimeUnitPicker(hours, "小时", 12, enabled, onHoursChange, Modifier.fillMaxWidth())
                TimerTimeUnitPicker(minutes, "分钟", 59, enabled, onMinutesChange, Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TimerTimeUnitPicker(hours, "小时", 12, enabled, onHoursChange, Modifier.weight(1f))
                TimerTimeUnitPicker(minutes, "分钟", 59, enabled, onMinutesChange, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun TimerTimeUnitPicker(
    value: Int,
    unit: String,
    max: Int,
    enabled: Boolean,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.clip(RoundedCornerShape(22.dp)).then(timerGlassSurface(RoundedCornerShape(22.dp)))
        .padding(horizontal = 4.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "$value $unit" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(String.format(Locale.getDefault(), "%02d", value), color = TimerText,
                fontSize = 28.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                maxLines = 1, style = TextStyle(fontFeatureSettings = "tnum"))
            Text(unit, color = TimerSecondaryText, fontSize = 12.sp, maxLines = 1)
        }
        // A separate control row keeps both native 48dp targets intact in narrow columns.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            GlassIconButton(onClick = { onChange(value - 1) }, enabled = enabled && value > 0,
                modifier = Modifier.size(48.dp), trackSource = false) {
                Icon(Icons.Rounded.Remove, "$unit 减少", Modifier.size(18.dp), tint = TimerSecondaryText)
            }
            GlassIconButton(onClick = { onChange(value + 1) }, enabled = enabled && value < max,
                modifier = Modifier.size(48.dp), trackSource = false) {
                Icon(Icons.Rounded.Add, "$unit 增加", Modifier.size(18.dp), tint = TimerSecondaryText)
            }
        }
    }
}

@Composable
private fun TimerGlassAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val tint = TimerText
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(TimerCapsule).then(timerGlassSurface(TimerCapsule))
        .graphicsLayer { alpha = if (enabled) 1f else .4f }
        .drawWithContent {
            drawContent()
            if (focused) drawRoundRect(tint.copy(alpha = .65f), cornerRadius = CornerRadius(size.height / 2f),
                style = Stroke(2.dp.toPx()))
        }.rootPagerAwareClickable(interaction, rememberGlassIconIndication(GlassPressKind.Capsule,
            recordSourceAnchor = false), enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = tint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Native switch semantics and touch target; the track and travelling thumb sample the real page. */
@Composable
private fun TimerGlassSwitch(
    checked: Boolean,
    activeTint: Color,
    label: String,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val motion = remember(scope) { SongChromeNavigationMotion(scope, if (checked) 1f else 0f, 2, policy) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val material = rememberSongChromeNavigationMaterial()
    val dark = LocalSongChromeDark.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val track = timerGlassSurface(TimerCapsule)
    val thumb = if (material != null && material.quality != SongChromeQuality.Efficient) {
        Modifier.readyTimerSource(material.source).chromeReferenceGlass(material.source, material.quality,
            material.dark, TimerCapsule, ChromeMaterialRole.Lens,
            thickness = { .68f + .72f * motion.pressProgress.coerceIn(0f, 1f) },
            surfaceTint = { Color.White.copy(alpha = if (dark) .30f else .70f) })
    } else Modifier.clearLiquidGlass(TimerCapsule).background(Color.White.copy(alpha = .72f), TimerCapsule)
    SideEffect { motion.updateMotion(policy) }
    LaunchedEffect(checked, motion) { motion.settle(if (checked) 1f else 0f) }
    LaunchedEffect(pressed, enabled) { if (pressed && enabled) motion.press() else motion.release() }
    DisposableEffect(motion) { onDispose { motion.cancel() } }
    Box(Modifier.size(60.dp, 48.dp).semantics {
        contentDescription = label
        stateDescription = if (checked) "已开启" else "已关闭"
    }.toggleable(checked, source, null, enabled, Role.Switch, onCheckedChange), contentAlignment = Alignment.Center) {
        Layout(modifier = Modifier.size(56.dp, 34.dp), content = {
            Box(Modifier.fillMaxSize().then(track).drawWithContent {
                drawRoundRect(activeTint.copy(alpha = .20f * motion.value.coerceIn(0f, 1f)),
                    cornerRadius = CornerRadius(size.height / 2f))
                drawContent()
                if (focused) drawRoundRect(activeTint.copy(alpha = .75f),
                    cornerRadius = CornerRadius(size.height / 2f), style = Stroke(2.dp.toPx()))
            })
            Box(Modifier.fillMaxSize().graphicsLayer {
                if (policy.spatialMotionEnabled) {
                    val pressure = motion.pressProgress
                    val stretch = abs(tanh(motion.velocity / 5f)) * .08f
                    scaleX = 1f + .12f * pressure + stretch
                    scaleY = 1f - .08f * pressure - stretch * .5f
                }
            }.then(thumb).clearAndSetSemantics { })
        }) { children, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val inset = 3.dp.roundToPx()
            val diameter = (height - inset * 2).coerceAtLeast(1)
            val shell = children[0].measure(Constraints.fixed(width, height))
            val lens = children[1].measure(Constraints.fixed(diameter, diameter))
            layout(width, height) {
                shell.place(0, 0)
                val logicalX = inset + (width - diameter - inset * 2) * motion.value
                lens.place((if (isLtr) logicalX else width - diameter - logicalX).roundToInt(), inset)
            }
        }
    }
}

@Composable
private fun timerGlassSurface(shape: RoundedCornerShape): Modifier =
    if (rememberSongChromeNavigationMaterial() != null) Modifier.songChromePlaybackMaterial(shape)
    else Modifier.clearLiquidGlass(shape)

/** Skip unready recordings rather than briefly drawing an unrelated/grey optical input. */
private fun Modifier.readyTimerSource(source: Backdrop): Modifier = composed {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    onGloballyPositioned { coordinates = it }.drawWithContent {
        if (coordinates?.isAttached == true && (source as? ChromeReadySource)?.isReady(coordinates) != false) drawContent()
    }
}

internal fun customDurationMinutes(hours: Int, minutes: Int): Int? =
    (hours * 60 + minutes).takeIf { it in 1..720 }

internal fun formatRemaining(endEpochMs: Long, nowEpochMs: Long): String {
    val totalSeconds = ((endEpochMs - nowEpochMs).coerceAtLeast(0L) + 999L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
    }
}
