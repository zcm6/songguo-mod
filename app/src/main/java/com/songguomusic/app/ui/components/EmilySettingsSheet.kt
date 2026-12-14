/*
 * Local controls adapted from Glass Island Android demo 1.4.0 MusicGlassSlider.kt
 * and SONG's existing glass navigation/switch integration. Apache-2.0 upstream
 * attribution remains in components/chrome/NOTICE.txt and LICENSE-APACHE-2.0.txt.
 * SONG keeps the existing settings/state host, motion policy and real page sampling.
 */
package com.songguomusic.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.songguomusic.app.data.prefs.EmilyVisualSettings
import com.songguomusic.app.data.prefs.LYRICS_OFFSET_LIMIT_MS
import com.songguomusic.app.ui.components.chrome.ChromeMaterialRole
import com.songguomusic.app.ui.components.chrome.ChromeReadySource
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationLens
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationMotion
import com.songguomusic.app.ui.components.chrome.SongChromeQuality
import com.songguomusic.app.ui.components.chrome.chromeReferenceGlass
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassTabItem
import com.songguomusic.app.ui.glass.UiLayerSpec
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.rootPagerAwareClickable
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val EmilySettingsReturnKey = "emily-settings"

private enum class EmilyTuningSection(val label: String) {
    COVER("封面粒子"),
    RHYTHM("节拍镜头"),
    LYRICS("歌词舞台"),
}

private data class EmilyStagePreset(
    val id: String,
    val label: String,
    val apply: (EmilyVisualSettings) -> EmilyVisualSettings,
)

private val EmilyStagePresets = listOf(
    EmilyStagePreset("balanced", "均衡沉浸") { base ->
        base.copy(
            stageJumpStrength = EmilyVisualSettings.DEFAULT_STAGE_JUMP,
            intensity = .85f,
            cameraStrength = EmilyVisualSettings.DEFAULT_CAMERA,
            depth = .28f,
            pointScale = 1.0f,
            colorBoost = 1.1f,
            flowSpeed = 1.0f,
        )
    },
    EmilyStagePreset("live", "律动现场") { base ->
        base.copy(
            stageJumpStrength = 1.25f,
            intensity = 1.25f,
            cameraStrength = 1.05f,
            depth = .42f,
            pointScale = 1.12f,
            colorBoost = 1.32f,
            flowSpeed = 1.35f,
        )
    },
    EmilyStagePreset("sculpt", "立体浮雕") { base ->
        base.copy(
            stageJumpStrength = .35f,
            intensity = .70f,
            cameraStrength = .35f,
            depth = .78f,
            pointScale = .88f,
            colorBoost = 1.20f,
            flowSpeed = .80f,
        )
    },
    EmilyStagePreset("calm", "静谧极简") { base ->
        base.copy(
            stageJumpStrength = 0f,
            intensity = .35f,
            cameraStrength = .12f,
            depth = .18f,
            pointScale = .92f,
            colorBoost = .95f,
            flowSpeed = .55f,
        )
    },
)

private fun matchingPresetId(value: EmilyVisualSettings): String? = EmilyStagePresets.firstOrNull { preset ->
    val target = preset.apply(value)
    kotlin.math.abs(value.stageJumpStrength - target.stageJumpStrength) < .03f &&
        kotlin.math.abs(value.intensity - target.intensity) < .03f &&
        kotlin.math.abs(value.cameraStrength - target.cameraStrength) < .03f &&
        kotlin.math.abs(value.depth - target.depth) < .03f &&
        kotlin.math.abs(value.pointScale - target.pointScale) < .03f &&
        kotlin.math.abs(value.colorBoost - target.colorBoost) < .03f &&
        kotlin.math.abs(value.flowSpeed - target.flowSpeed) < .03f
}?.id

/** The immersive player's more card and this card share the existing continuous glass carrier. */
@Composable
internal fun EmilySettingsSheet(
    settings: EmilyVisualSettings,
    showTranslation: Boolean,
    lyricsOffsetMs: Long,
    glassColor: Color,
    onSettingsChange: (EmilyVisualSettings) -> Unit,
    onShowTranslationChange: (Boolean) -> Unit,
    onLyricsOffsetChange: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val panelMotion = rememberGlassPanelMotion(returnKey = EmilySettingsReturnKey, kind = SourceSurfaceKind.PANEL)
    val currentDismiss by rememberUpdatedState(onDismiss)
    val currentChange by rememberUpdatedState(onSettingsChange)
    val currentTranslationChange by rememberUpdatedState(onShowTranslationChange)
    val currentOffsetChange by rememberUpdatedState(onLyricsOffsetChange)
    // Keep the finger's current value independent of asynchronous preference write acknowledgements.
    // Opening the card again always starts from the persisted settings shared with the renderer.
    var draft by remember { mutableStateOf(settings.normalized()) }
    var translation by remember { mutableStateOf(showTranslation) }
    var offset by remember { mutableLongStateOf(lyricsOffsetMs) }
    var edited by remember { mutableStateOf(false) }
    var section by remember { mutableStateOf(EmilyTuningSection.COVER) }
    LaunchedEffect(settings, showTranslation, lyricsOffsetMs) {
        if (!edited) { draft = settings.normalized(); translation = showTranslation; offset = lyricsOffsetMs }
    }
    val policy = LocalSongMotion.current
    val haptics = LocalHapticFeedback.current
    // Lock a single consistent half-screen height across all three tabs so switching
    // between Cover / Rhythm / Lyrics never causes uncomfortable card height jumps.
    val fixedSheetHeight = (LocalConfiguration.current.screenHeightDp * .52f).dp.coerceIn(360.dp, 468.dp)
    val coverScroll = rememberScrollState()
    val rhythmScroll = rememberScrollState()
    val lyricsScroll = rememberScrollState()
    val sectionItems = remember {
        EmilyTuningSection.entries.map { GlassTabItem(it.label, SoftLiquidGlyph.HOME) }
    }
    fun acceptsInput() = !panelMotion.closing && panelMotion.referenceChildInput?.returningToBrowse != true
    fun change(value: EmilyVisualSettings) {
        if (!acceptsInput()) return
        edited = true
        draft = value.normalized()
        currentChange(draft)
    }
    val dismiss: () -> Unit = { panelMotion.dismiss { currentDismiss() } }
    SourceModalSheet(panelMotion = panelMotion, onDismissRequest = dismiss,
        scrimColor = Color.Black.copy(alpha = .08f), title = "沉浸舞台调参") {
        val backdrop = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current
        ProvideSongChromePlaybackMaterial(backdrop, dark = LocalSongChromeDark.current,
            reducedMotion = !policy.spatialMotionEnabled) {
            val ink = playbackGlassForegroundColor(ClearGlassInk)
            val secondary = playbackGlassForegroundColor(ClearGlassSecondaryInk)
            Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                MenuChildSheetGlass(UiLayerSpec.ModalSheetShape, Modifier.fillMaxWidth(), glassColor) {
                    Column(Modifier.fillMaxWidth().height(fixedSheetHeight).glassForegroundReveal()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .testTag("emily_settings_card")) {
                        Box(Modifier.align(Alignment.CenterHorizontally)
                            .width(UiLayerSpec.SheetHandleWidth).height(UiLayerSpec.SheetHandleHeight)
                            .clip(UiLayerSpec.SheetHandleShape).background(UiLayerSpec.SheetHandleColor))
                        Spacer(Modifier.height(6.dp))
                        val active = acceptsInput()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("沉浸舞台调参", color = ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                                Text("上方舞台实时预览，参数即时生效", color = secondary, fontSize = 11.sp)
                            }
                            EmilyHeaderActionCapsule(
                                enabled = active,
                                ink = ink,
                                onReset = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    change(EmilyVisualSettings())
                                },
                                onClose = dismiss,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        // Home-navigation-bar liquid glass lens for Cover / Beat / Lyrics tabs.
                        SongChromeNavigationLens(
                            selectedIndex = section.ordinal,
                            items = sectionItems,
                            onSelect = { index -> section = EmilyTuningSection.entries[index] },
                            onReveal = {},
                            collapse = { 0f },
                            verticalCollapse = { 0f },
                            enabled = active,
                            navigationLabel = "沉浸调参分区",
                            itemTestTag = { "emily_tuning_tab_${EmilyTuningSection.entries[it].name.lowercase()}" },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            itemContent = { index, tint ->
                                Text(
                                    EmilyTuningSection.entries[index].label,
                                    color = tint,
                                    fontSize = 13.sp,
                                    fontWeight = if (section.ordinal == index) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                        val tabScroll = when (section) {
                            EmilyTuningSection.COVER -> coverScroll
                            EmilyTuningSection.RHYTHM -> rhythmScroll
                            EmilyTuningSection.LYRICS -> lyricsScroll
                        }
                        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(tabScroll)) {
                            when (section) {
                                EmilyTuningSection.COVER -> {
                                    val activePreset = matchingPresetId(draft)
                                    Text("快捷风格预设", color = secondary, fontSize = 12.sp)
                                    Spacer(Modifier.height(4.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        EmilyStagePresets.forEach { preset ->
                                            val chosen = activePreset == preset.id
                                            EmilyGlassButton(
                                                onClick = { change(preset.apply(draft)) },
                                                enabled = active,
                                                selected = chosen,
                                                modifier = Modifier.weight(1f).heightIn(min = 38.dp),
                                            ) {
                                                Text(
                                                    preset.label,
                                                    color = if (chosen) ink else secondary,
                                                    fontSize = 12.sp,
                                                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    EmilyStrength(
                                        label = "粒子起伏振幅",
                                        subtitle = "封面粒子随音乐上下波动的高度",
                                        value = draft.intensity,
                                        minimum = 0f,
                                        maximum = 1.6f,
                                        enabled = active,
                                        ink = ink,
                                        secondary = secondary,
                                        tag = "emily_particle_intensity",
                                    ) { change(draft.copy(intensity = it)) }
                                    EmilyStrength(
                                        label = "封面立体纵深",
                                        subtitle = "封面的 3D 浮雕景深与前后层次感",
                                        value = draft.depth,
                                        minimum = 0f,
                                        maximum = 1f,
                                        enabled = active,
                                        ink = ink,
                                        secondary = secondary,
                                        tag = "emily_cover_depth",
                                    ) { change(draft.copy(depth = it)) }
                                    EmilyStrength(
                                        label = "粒子颗粒大小",
                                        subtitle = "细腻沙画质感 ↔ 饱满光斑颗粒",
                                        value = draft.pointScale,
                                        minimum = .55f,
                                        maximum = 1.75f,
                                        enabled = active,
                                        ink = ink,
                                        secondary = secondary,
                                        tag = "emily_point_scale",
                                    ) { change(draft.copy(pointScale = it)) }
                                    EmilyStrength(
                                        label = "色彩鲜艳度",
                                        subtitle = "调节粒子封面的饱和与通透程度",
                                        value = draft.colorBoost,
                                        minimum = .6f,
                                        maximum = 1.8f,
                                        enabled = active,
                                        ink = ink,
                                        secondary = secondary,
                                        tag = "emily_color_boost",
                                    ) { change(draft.copy(colorBoost = it)) }
                                    EmilyStrength(
                                        label = "律动流动速度",
                                        subtitle = "粒子波浪随旋律推进的快慢",
                                        value = draft.flowSpeed,
                                        minimum = .3f,
                                        maximum = 2.0f,
                                        enabled = active,
                                        ink = ink,
                                        secondary = secondary,
                                        tag = "emily_flow_speed",
                                    ) { change(draft.copy(flowSpeed = it)) }
                                }
                                EmilyTuningSection.RHYTHM -> {
                                    EmilyStrength(
                                        label = "全舞台鼓点跳动",
                                        subtitle = "重低音鼓点触发封面与歌词同步弹跳（0% 关闭）",
                                        value = draft.stageJumpStrength,
                                        minimum = 0f,
                                        maximum = 2f,
                                        enabled = active,
                                        ink = ink,
                                        secondary = secondary,
                                        tag = "emily_stage_jump",
                                    ) { change(draft.copy(stageJumpStrength = it)) }
                                    EmilyStrength(
                                        label = "镜头随拍摆动",
                                        subtitle = "3D 视角随音乐节拍的摇摆运镜幅度",
                                        value = draft.cameraStrength,
                                        minimum = 0f,
                                        maximum = 1.8f,
                                        enabled = active,
                                        ink = ink,
                                        secondary = secondary,
                                        tag = "emily_camera_strength",
                                    ) { change(draft.copy(cameraStrength = it)) }
                                }
                                EmilyTuningSection.LYRICS -> {
                                    EmilyToggle("3D 粒子歌词", draft.particleLyrics, active, ink) {
                                        change(draft.copy(particleLyrics = it))
                                    }
                                    EmilyStrength(
                                        label = "3D 歌词大小",
                                        subtitle = "缩放舞台中央悬浮歌词字号",
                                        value = draft.lyricScale,
                                        minimum = .65f,
                                        maximum = 1.4f,
                                        enabled = active && draft.particleLyrics,
                                        ink = ink,
                                        secondary = secondary,
                                        tag = "emily_lyric_scale",
                                    ) { change(draft.copy(lyricScale = it)) }
                                    EmilyChoices("显示行数", draft.lyricDisplayMode,
                                        listOf("dual" to "双行", "triple" to "三行", "cinema" to "影院"),
                                        active && draft.particleLyrics, ink) { change(draft.copy(lyricDisplayMode = it)) }
                                    EmilyChoices("歌词入场动效", draft.lyricMotionStyle,
                                        listOf("float" to "浮动", "glass" to "玻璃", "smooth" to "平滑",
                                            "quick" to "轻快", "shine" to "闪耀", "glitch" to "故障"),
                                        active && draft.particleLyrics, ink, columns = 3) { change(draft.copy(lyricMotionStyle = it)) }
                                    EmilyToggle("歌词光晕", draft.lyricGlow, active && draft.particleLyrics, ink) {
                                        change(draft.copy(lyricGlow = it))
                                    }
                                    EmilyToggle("显示翻译", translation, active, ink) {
                                        if (acceptsInput()) { edited = true; translation = it; currentTranslationChange(it) }
                                    }
                                    EmilyChoices("翻译行数", draft.lyricTranslationMode,
                                        listOf("current" to "当前行", "dual" to "双行", "multi" to "多行"),
                                        active && translation && draft.particleLyrics, ink) { change(draft.copy(lyricTranslationMode = it)) }
                                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("歌词时间偏移", color = ink, fontSize = 14.sp)
                                            Text("${if (offset > 0) "+" else ""}${offset} ms", color = secondary, fontSize = 12.sp)
                                        }
                                        EmilyGlassButton(onClick = {
                                            if (acceptsInput()) { edited = true; offset = (offset - 100L).coerceAtLeast(-LYRICS_OFFSET_LIMIT_MS); currentOffsetChange(offset) }
                                        }, enabled = active && offset > -LYRICS_OFFSET_LIMIT_MS,
                                            modifier = Modifier.size(44.dp)) {
                                            Icon(Icons.Rounded.Remove, "歌词延后 100 毫秒", Modifier.size(19.dp), tint = ink)
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        EmilyGlassButton(onClick = {
                                            if (acceptsInput()) { edited = true; offset = (offset + 100L).coerceAtMost(LYRICS_OFFSET_LIMIT_MS); currentOffsetChange(offset) }
                                        }, enabled = active && offset < LYRICS_OFFSET_LIMIT_MS,
                                            modifier = Modifier.size(44.dp)) {
                                            Icon(Icons.Rounded.Add, "歌词提前 100 毫秒", Modifier.size(19.dp), tint = ink)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmilyStrength(
    label: String,
    subtitle: String,
    value: Float,
    minimum: Float,
    maximum: Float,
    enabled: Boolean,
    ink: Color,
    secondary: Color,
    tag: String,
    onChange: (Float) -> Unit,
) {
    val span = (maximum - minimum).coerceAtLeast(0.01f)
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, color = ink.copy(alpha = if (enabled) 1f else .45f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, color = secondary.copy(alpha = if (enabled) .85f else .4f), fontSize = 11.sp)
            }
            Text("${(value * 100).roundToInt()}%", color = ink.copy(alpha = if (enabled) .85f else .4f), fontSize = 13.sp)
        }
        EmilyGlassSlider(
            value = { ((value - minimum) / span).coerceIn(0f, 1f) },
            onValue = { fraction ->
                val raw = minimum + fraction.coerceIn(0f, 1f) * span
                onChange((raw * 100f).roundToInt() / 100f)
            },
            label = label,
            maximum = maximum,
            tint = ink,
            enabled = enabled,
            modifier = Modifier.testTag(tag),
        )
    }
}

/**
 * The existing playback material supplies the real page; only the track is added
 * to that sampling input while the pressure lens is visible.
 * The thumb is a later sibling, so it can refract the track without sampling
 * itself. Neither this component nor its backdrop reads pixels back to the CPU.
 */
@Composable
private fun EmilyGlassSlider(
    value: () -> Float,
    onValue: (Float) -> Unit,
    label: String,
    maximum: Float,
    tint: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onInteractionChange: (Boolean) -> Unit = {},
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val material = rememberSongChromeNavigationMaterial()
    val policy = LocalSongMotion.current
    val reduced = !policy.spatialMotionEnabled || material?.quality == SongChromeQuality.Efficient
    val motion = remember(scope, reduced, policy) { EmilySliderPressure(scope, reduced, policy) }
    val currentValue by rememberUpdatedState(value)
    val currentChange by rememberUpdatedState(onValue)
    val currentInteraction by rememberUpdatedState(onInteractionChange)
    val haptics = LocalHapticFeedback.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val trackBackdrop = rememberLayerBackdrop()
    val thumbBackdrop = material?.source?.let { rememberCombinedBackdrop(it, trackBackdrop) }
    val capsule = remember { RoundedCornerShape(50) }
    val rectangle = remember { RoundedCornerShape(0.dp) }
    val opticalSize = remember { mutableStateOf(Size.Zero) }
    val showGlass by remember(motion) { derivedStateOf { motion.pressure > .001f } }
    DisposableEffect(motion) { onDispose { currentInteraction(false); motion.cancel() } }

    BoxWithConstraints(
        modifier.fillMaxWidth().height(48.dp)
            .semantics {
                val shown = currentValue().coerceIn(0f, 1f)
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(shown * maximum, 0f..maximum)
                stateDescription = "${(shown * maximum * 100f).roundToInt()}%"
                if (enabled) setProgress { currentChange((it / maximum).coerceIn(0f, 1f)); true }
                else disabled()
            }
            .focusable(enabled)
            .onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) false
                else when (event.key) {
                    Key.DirectionLeft -> { currentChange((currentValue() + if (isLtr) -.05f else .05f).coerceIn(0f, 1f)); true }
                    Key.DirectionRight -> { currentChange((currentValue() + if (isLtr) .05f else -.05f).coerceIn(0f, 1f)); true }
                    Key.MoveHome -> { currentChange(0f); true }
                    Key.MoveEnd -> { currentChange(1f); true }
                    else -> false
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val inset = with(density) { 14.dp.toPx() }.coerceAtMost(constraints.maxWidth / 3f)
        val length = (constraints.maxWidth - inset * 2f).coerceAtLeast(1f)
        val edgeExtent = with(density) { 24.dp.toPx() }
        val grabRadius = with(density) { 24.dp.toPx() }
        fun physicalFraction(): Float = if (isLtr) currentValue().coerceIn(0f, 1f) else 1f - currentValue().coerceIn(0f, 1f)
        fun centerX(): Float = inset + physicalFraction() * length + motion.edgeOffset

        Canvas(Modifier.fillMaxSize().then(
            if (showGlass && material != null && material.quality != SongChromeQuality.Efficient) Modifier.layerBackdrop(trackBackdrop) else Modifier,
        )) {
            val y = size.height / 2f
            val p = motion.pressure.coerceIn(0f, 1f)
            val width = (4f + 1.5f * p).dp.toPx()
            val end = inset + length
            drawLine(tint.copy(alpha = if (enabled) .24f else .10f), Offset(inset, y), Offset(end, y), width, StrokeCap.Round)
            val fill = inset + physicalFraction() * length
            if (isLtr) drawLine(tint.copy(alpha = if (enabled) .90f else .30f), Offset(inset, y), Offset(fill, y), width, StrokeCap.Round)
            else drawLine(tint.copy(alpha = if (enabled) .90f else .30f), Offset(fill, y), Offset(end, y), width, StrokeCap.Round)
        }

        // The pointer owner spans the complete 48dp track, not the moving lens.
        // Local touch coordinates therefore stay stable while the thumb grows.
        Box(Modifier.fillMaxSize().pointerInput(enabled, isLtr, length, inset, motion) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                val visualCenter = centerX()
                val grabOffset = if (abs(down.position.x - visualCenter) <= grabRadius) down.position.x - visualCenter else 0f
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                val touchSlop = viewConfiguration.touchSlop
                var horizontalOwner = false
                currentInteraction(true)
                try {
                    // Pressure responds immediately; the stable track does not take the scroll
                    // gesture or change settings until horizontal intent (or a released tap).
                    motion.press()
                    var lastLogical = currentValue().coerceIn(0f, 1f)
                    fun dragTo(x: Float) {
                        val physical = x - inset - grabOffset
                        val bounded = physical.coerceIn(0f, length)
                        motion.dragEdge(physical - bounded, edgeExtent)
                        val logical = (if (isLtr) bounded / length else 1f - bounded / length).coerceIn(0f, 1f)
                        if ((logical == 0f && lastLogical > 0f) || (logical == 1f && lastLogical < 1f)) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        lastLogical = logical
                        currentChange(logical)
                    }
                    motion.updateTouch(down.position.x - centerX(), down.position.y - size.height / 2f)
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull { it.id == down.id } ?: break
                        tracker.addPosition(change.uptimeMillis, change.position)
                        // A parent which already claimed this pointer owns its cancellation.
                        if (change.isConsumed) break
                        val dx = abs(change.position.x - down.position.x)
                        val dy = abs(change.position.y - down.position.y)
                        if (!horizontalOwner) {
                            if (dy >= touchSlop && dy >= dx) break
                            if (dx >= touchSlop && dx > dy) {
                                horizontalOwner = true
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                        if (horizontalOwner) {
                            dragTo(change.position.x)
                            motion.updateTouch(change.position.x - centerX(), change.position.y - size.height / 2f)
                            change.consume()
                        } else if (!change.pressed) {
                            // A stationary released tap commits once. Cancellation and vertical
                            // scroll never write the tentative DOWN coordinate into preferences.
                            dragTo(change.position.x)
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            change.consume()
                        }
                        if (!change.pressed) break
                    }
                } finally {
                    try { motion.release(if (horizontalOwner) tracker.calculateVelocity().x else 0f) }
                    finally { currentInteraction(false) }
                }
            }
        })

        Layout(
            modifier = Modifier
                .offset {
                    val p = motion.pressure.coerceIn(0f, 1f)
                    val width = with(density) { (8f + 32f * p).dp.toPx() }
                    IntOffset((centerX() - width / 2f).roundToInt(), 0)
                }
                .layout { measurable, _ ->
                    val p = motion.pressure.coerceIn(0f, 1f)
                    val width = with(density) { (8f + 32f * p).dp.roundToPx() }.coerceAtLeast(1)
                    val height = with(density) { (8f + 20f * p).dp.roundToPx() }.coerceAtLeast(1)
                    val child = measurable.measure(Constraints.fixed(width, height))
                    layout(width, height) { child.place(0, 0) }
                }
                .graphicsLayer { shape = capsule; clip = true },
            content = {
                Box(Modifier.fillMaxSize()
                    .then(if (showGlass && material != null && thumbBackdrop != null) Modifier.readyEmilySource(material.source).chromeReferenceGlass(
                        backdrop = thumbBackdrop, quality = material.quality, dark = material.dark,
                        shape = rectangle, role = ChromeMaterialRole.Lens,
                        thickness = { 1f + .32f * motion.pressure.coerceIn(0f, 1f) },
                        opticalSize = { opticalSize.value }, opticalShape = { capsule },
                    ) else if (showGlass) Modifier.clearLiquidGlass(capsule)
                        .background(Color.White.copy(alpha = .18f), capsule) else Modifier)
                    .drawWithCache {
                        val maxRadius = size.maxDimension.coerceAtLeast(1f)
                        val glowBrush = Brush.radialGradient(
                            listOf(Color.White.copy(alpha = .27f), Color.Transparent),
                            center = Offset.Zero,
                            radius = maxRadius,
                        )
                        val clipRoundPath = androidx.compose.ui.graphics.Path()
                        onDrawWithContent {
                            drawContent()
                            val p = motion.pressure.coerceIn(0f, 1f)
                            val actual = opticalSize.value
                            val radius = CornerRadius(actual.minDimension / 2f)
                            // Calm thumb is an unfiltered small dot. Pressure
                            // removes the solid body and reveals transmitted track.
                            if (p < 1f) drawRoundRect(tint.copy(alpha = (1f - p) * if (enabled) 1f else .35f), size = actual, cornerRadius = radius)
                            if (p > .001f && actual.width > 0f && actual.height > 0f) {
                                clipRoundPath.reset()
                                clipRoundPath.addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, actual.width, actual.height, radius))
                                val cx = (actual.width / 2f + motion.touchX).coerceIn(0f, actual.width)
                                val cy = (actual.height / 2f + motion.touchY).coerceIn(0f, actual.height)
                                clipPath(clipRoundPath) {
                                    translate(cx, cy) {
                                        drawCircle(glowBrush, radius = actual.maxDimension, center = Offset.Zero, alpha = p)
                                    }
                                }
                            }
                        }
                    })
            },
        ) { children, parentConstraints ->
            opticalSize.value = Size(parentConstraints.maxWidth.toFloat(), parentConstraints.maxHeight.toFloat())
            // Fixed maximum-size allocation throughout the short pressure
            // animation; live clipping and optical geometry stay exact.
            val child = children.single().measure(Constraints.fixed(
                with(density) { 40.dp.roundToPx() }, with(density) { 28.dp.roundToPx() },
            ))
            layout(parentConstraints.maxWidth, parentConstraints.maxHeight) { child.place(0, 0) }
        }
    }
}

@Stable
private class EmilySliderPressure(private val scope: CoroutineScope, private val reduced: Boolean,
    private val policy: SongMotionScheme) {
    private val press = Animatable(0f)
    private val edge = Animatable(0f)
    private var pressJob: Job? = null
    private var edgeJob: Job? = null
    private var directEdge by mutableFloatStateOf(Float.NaN)
    private var edgeDerivative = 1f
    var touchX by mutableFloatStateOf(0f)
        private set
    var touchY by mutableFloatStateOf(0f)
        private set
    val pressure: Float get() = press.value
    val edgeOffset: Float get() = if (directEdge.isNaN()) edge.value else directEdge

    fun updateTouch(x: Float, y: Float) { touchX = x; touchY = y }

    fun press() {
        edgeJob?.cancel()
        directEdge = edgeOffset
        animatePressure(1f)
    }

    fun dragEdge(overrun: Float, extent: Float) {
        val ratio = abs(overrun) / extent.coerceAtLeast(1f)
        directEdge = if (reduced) 0f else sign(overrun) * extent * .35f * ratio / (1f + ratio)
        edgeDerivative = if (reduced) 0f else .35f / ((1f + ratio) * (1f + ratio))
    }

    fun release(velocity: Float) {
        animatePressure(0f)
        val shown = edgeOffset
        val speed = if (abs(shown) > .01f) velocity * edgeDerivative else 0f
        edgeJob?.cancel()
        edgeJob = scope.launch {
            edge.snapTo(shown)
            directEdge = Float.NaN
            if (reduced) edge.snapTo(0f)
            else edge.animateTo(0f, policy.spatialSpring(1f, 480f, .01f), initialVelocity = speed.coerceIn(-1600f, 1600f))
        }
    }

    private fun animatePressure(target: Float) {
        val velocity = press.velocity
        pressJob?.cancel()
        pressJob = scope.launch {
            if (reduced) press.snapTo(target)
            else press.animateTo(target, policy.spatialSpring(if (target > 0f) .92f else .84f,
                if (target > 0f) 1050f else 500f, .001f), initialVelocity = velocity)
        }
    }

    fun cancel() { pressJob?.cancel(); edgeJob?.cancel() }
}

private val EmilyCapsule = RoundedCornerShape(percent = 50)

@Composable
private fun EmilyToggle(label: String, checked: Boolean, enabled: Boolean, ink: Color, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = ink.copy(alpha = if (enabled) 1f else .45f), fontSize = 14.sp)
        EmilyGlassSwitch(checked, ink, label, enabled, onChange)
    }
}

/** Combined Reset + Close dual-icon glass capsule for unified L2 header actions. */
@Composable
private fun EmilyHeaderActionCapsule(
    enabled: Boolean,
    ink: Color,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val pressure = remember(scope) { SongChromeNavigationMotion(scope, 0f, 2, policy) }
    val resetInteraction = remember { MutableInteractionSource() }
    val closeInteraction = remember { MutableInteractionSource() }
    val resetPressed by resetInteraction.collectIsPressedAsState()
    val closePressed by closeInteraction.collectIsPressedAsState()
    val anyPressed = resetPressed || closePressed
    val actionIndication = rememberGlassIconIndication(GlassPressKind.Action, recordSourceAnchor = false)
    SideEffect { pressure.updateMotion(policy) }
    LaunchedEffect(anyPressed, enabled) { if (anyPressed && enabled) pressure.press() else pressure.release() }
    DisposableEffect(pressure) { onDispose { pressure.cancel() } }
    Box(
        Modifier.heightIn(min = UiLayerSpec.ActionCapsuleTouchMinHeight).width(92.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxWidth().height(UiLayerSpec.ActionCapsuleHeight)
                .graphicsLayer {
                    val p = if (policy.spatialMotionEnabled) pressure.pressProgress else 0f
                    scaleX = 1f + .035f * p
                    scaleY = 1f + .035f * p
                }
                .then(emilyGlassSurface(UiLayerSpec.FloatingCapsuleShape) {
                    .76f + .56f * pressure.pressProgress.coerceIn(0f, 1f)
                }),
        )
        Row(
            Modifier.fillMaxWidth().height(UiLayerSpec.ActionCapsuleTouchMinHeight)
                .alpha(if (enabled) 1f else .4f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .clip(UiLayerSpec.FloatingCapsuleShape)
                    .rootPagerAwareClickable(
                        interactionSource = resetInteraction,
                        indication = actionIndication,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onReset,
                    )
                    .testTag("emily_reset_button"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Refresh, "重置舞台参数", Modifier.size(19.dp), tint = ink.copy(alpha = .90f))
            }
            Box(
                Modifier.width(UiLayerSpec.ActionCapsuleDividerWidth)
                    .height(UiLayerSpec.ActionCapsuleDividerHeight)
                    .background(ink.copy(alpha = .18f)),
            )
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .clip(UiLayerSpec.FloatingCapsuleShape)
                    .rootPagerAwareClickable(
                        interactionSource = closeInteraction,
                        indication = actionIndication,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClose,
                    )
                    .testTag("emily_close_button"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, "关闭调参面板", Modifier.size(19.dp), tint = ink.copy(alpha = .90f))
            }
        }
    }
}

/** Nested pill/circle button inside an L5 glass sheet: lightweight nested glass + specular rim + spring press. */
@Composable
private fun EmilyGlassButton(
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    content: @Composable () -> Unit,
) {
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val pressure = remember(scope) { SongChromeNavigationMotion(scope, 0f, 2, policy) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val dark = LocalSongChromeDark.current
    val ink = playbackGlassForegroundColor(ClearGlassInk)
    SideEffect { pressure.updateMotion(policy) }
    LaunchedEffect(pressed, enabled) { if (pressed && enabled) pressure.press() else pressure.release() }
    DisposableEffect(pressure) { onDispose { pressure.cancel() } }
    val fillAlpha = when {
        selected -> if (dark) .26f else .52f
        else -> if (dark) .10f else .22f
    }
    val rimAlpha = if (selected) .42f else .22f
    Box(modifier.heightIn(min = 48.dp)
        .rootPagerAwareClickable(interactionSource = interaction, indication = null,
            enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().padding(4.dp).graphicsLayer {
            val p = if (policy.spatialMotionEnabled) pressure.pressProgress else 0f
            scaleX = 1f + .045f * p
            scaleY = 1f + .045f * p
        }.clip(EmilyCapsule)
            .background(Color.White.copy(alpha = fillAlpha))
            .border(.75.dp, Color.White.copy(alpha = rimAlpha), EmilyCapsule)
            .drawWithContent {
                drawContent()
                val p = pressure.pressProgress.coerceIn(0f, 1f)
                if (p > .001f) drawRoundRect(Color.White.copy(alpha = .12f * p), cornerRadius = CornerRadius(size.height / 2f))
                if (focused) drawRoundRect(ink.copy(alpha = .75f), cornerRadius = CornerRadius(size.height / 2f),
                    style = Stroke(2.dp.toPx()))
            })
        Box(Modifier.alpha(if (enabled) 1f else .4f), contentAlignment = Alignment.Center) { content() }
    }
}

/**
 * Nested segmented control inside an L5 glass sheet: follows L1/L5 nested-surface rule
 * (zero redundant offscreen Backdrop blur passes) while retaining full spring slide,
 * velocity squash-stretch, press feedback and haptic detent.
 */
@Composable
private fun EmilyChoices(label: String, value: String, options: List<Pair<String, String>>, enabled: Boolean,
    ink: Color, columns: Int = options.size, onChange: (String) -> Unit) {
    val selected = options.indexOfFirst { it.first == value }.coerceAtLeast(0)
    val rows = (options.size + columns - 1) / columns
    val scope = rememberCoroutineScope()
    val policy = LocalSongMotion.current
    val dark = LocalSongChromeDark.current
    val motion = remember(scope, options.size) { SongChromeNavigationMotion(scope, selected.toFloat(), options.size, policy) }
    val gridPosition = remember(scope, columns, rows) {
        if (rows > 1) EmilyChoiceLensPosition(scope, Offset((selected % columns).toFloat(),
            (selected / columns).toFloat()), policy) else null
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val currentChange by rememberUpdatedState(onChange)
    val haptics = LocalHapticFeedback.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    SideEffect { motion.updateMotion(policy); gridPosition?.updateMotion(policy) }
    LaunchedEffect(selected, motion, gridPosition) {
        if (gridPosition != null) gridPosition.settle(Offset((selected % columns).toFloat(), (selected / columns).toFloat()))
        else motion.settle(selected.toFloat())
    }
    LaunchedEffect(pressed, enabled) { if (pressed && enabled) motion.press() else motion.release() }
    DisposableEffect(motion, gridPosition) { onDispose { motion.cancel(); gridPosition?.cancel() } }
    fun lensVelocity(): Float = gridPosition?.velocity?.let { hypot(it.x, it.y) } ?: motion.velocity
    val trackShape = remember { RoundedCornerShape(24.dp) }
    val trackFill = Color.White.copy(alpha = if (dark) .09f else .18f)
    val trackRim = Color.White.copy(alpha = if (dark) .18f else .30f)
    val pillFill = Color.White.copy(alpha = if (dark) .24f else .64f)
    val pillRim = Color.White.copy(alpha = if (dark) .38f else .75f)
    Column {
        if (label.isNotBlank()) Text(label, color = ink.copy(alpha = if (enabled) .8f else .4f), fontSize = 12.sp)
        val rowHeight = 46.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Layout(modifier = Modifier.fillMaxWidth().height(rowHeight * rows + 6.dp * (rows - 1)).selectableGroup(), content = {
            Box(Modifier.fillMaxSize().clip(trackShape).background(trackFill).border(.75.dp, trackRim, trackShape))
            Box(Modifier.fillMaxSize().graphicsLayer {
                if (policy.spatialMotionEnabled) {
                    val p = motion.pressProgress
                    val stretch = abs(tanh(lensVelocity() / 5f)) * .08f
                    scaleX = 1f + .045f * p + stretch
                    scaleY = 1f - .045f * p - stretch * .4f
                }
            }.clip(EmilyCapsule).background(pillFill).border(.75.dp, pillRim, EmilyCapsule).clearAndSetSemantics { })
            EmilyChoiceLabels(options, selected, columns, rowHeight, false, enabled, ink, interaction,
                onActivate = { idx ->
                    if (idx != selected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentChange(options[idx].first)
                }, onArrow = { index, forward ->
                    val nextIdx = (index + if (forward == isLtr) 1 else -1).coerceIn(0, options.lastIndex)
                    if (nextIdx != selected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentChange(options[nextIdx].first)
                })
        }) { children, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val inset = 4.dp.roundToPx()
            val gap = 6.dp.roundToPx()
            val rowPx = ((height - gap * (rows - 1)).toFloat() / rows)
            val cell = ((width - inset * 2f) / columns).coerceAtLeast(1f)
            val surface = children[0].measure(Constraints.fixed(width, height))
            val selection = children[1].measure(Constraints.fixed(cell.roundToInt().coerceAtLeast(1),
                (rowPx - inset * 2).roundToInt().coerceAtLeast(1)))
            val labels = children[2].measure(Constraints.fixed(width, height))
            val live = motion.value.coerceIn(0f, options.lastIndex.toFloat())
            val from = live.toInt()
            val to = (from + 1).coerceAtMost(options.lastIndex)
            val fraction = live - from
            val grid = gridPosition?.value
            val col = grid?.x ?: (from % columns + (to % columns - from % columns) * fraction)
            val row = grid?.y ?: (from / columns + (to / columns - from / columns) * fraction)
            layout(width, height) {
                surface.place(0, 0)
                selection.placeRelative((inset + cell * col).roundToInt(), (inset + (rowPx + gap) * row).roundToInt())
                labels.place(0, 0)
            }
        }
    }
}


/** Two physical axes share one spring clock; re-targeting inherits both live velocities. */
private class EmilyChoiceLensPosition(
    private val scope: CoroutineScope,
    initial: Offset,
    private var policy: SongMotionScheme,
) {
    private val position = Animatable(initial, Offset.VectorConverter, Offset(.001f, .001f))
    private var direct by mutableStateOf<Offset?>(null)
    private var directVelocity = Offset.Zero
    private var movement: Job? = null
    private var generation = 0
    private var goal = initial
    val value: Offset get() = direct ?: position.value
    val velocity: Offset get() = if (direct != null) directVelocity else position.velocity

    fun settle(target: Offset) {
        val shown = value
        val speed = velocity
        goal = target
        val currentGeneration = ++generation
        movement?.cancel()
        // Hold the displayed pose while the previous animation releases its mutator.
        direct = shown
        directVelocity = speed
        movement = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            position.snapTo(shown)
            if (currentGeneration != generation) return@launch
            direct = null
            if (!policy.spatialMotionEnabled) position.snapTo(target)
            else position.animateTo(target, policy.spatialSpring(dampingRatio = .82f,
                stiffness = 620f, visibilityThreshold = Offset(.001f, .001f)), initialVelocity = speed)
        }
    }

    fun updateMotion(next: SongMotionScheme) {
        if (next == policy) return
        val moving = movement?.isActive == true
        policy = next
        if (moving || !next.spatialMotionEnabled) settle(goal)
    }

    fun cancel() {
        generation++
        movement?.cancel()
        movement = null
    }
}

@Composable
private fun EmilyChoiceLabels(
    options: List<Pair<String, String>>, selected: Int, columns: Int, rowHeight: Dp,
    replica: Boolean, enabled: Boolean, ink: Color, interaction: MutableInteractionSource,
    onActivate: (Int) -> Unit, onArrow: (Int, Boolean) -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().padding(horizontal = 4.dp)
        .then(if (replica) Modifier.clearAndSetSemantics { } else Modifier),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.chunked(columns).forEachIndexed { row, entries ->
            Row(Modifier.fillMaxWidth().height(rowHeight)) {
                entries.forEachIndexed { column, (_, title) ->
                    val index = row * columns + column
                    var focused by remember { mutableStateOf(false) }
                    Box(Modifier.weight(1f).fillMaxSize().clip(EmilyCapsule)
                        .then(if (replica) Modifier.clearAndSetSemantics { }
                            else Modifier.semantics { this.selected = selected == index }
                                .onFocusChanged { focused = it.isFocused }
                                .onKeyEvent { event ->
                                    if (!enabled || (event.key != Key.DirectionLeft && event.key != Key.DirectionRight)) false
                                    else { if (event.type == KeyEventType.KeyUp) onArrow(index, event.key == Key.DirectionRight); true }
                                }.rootPagerAwareClickable(interactionSource = interaction, indication = null,
                                    enabled = enabled, role = Role.Tab, onClick = { onActivate(index) }))
                        .drawWithContent {
                            drawContent()
                            if (focused && !replica) drawRoundRect(ink.copy(alpha = .75f),
                                cornerRadius = CornerRadius(size.height / 2f), style = Stroke(2.dp.toPx()))
                        }, contentAlignment = Alignment.Center) {
                        Text(title, color = ink.copy(alpha = if (enabled || replica) 1f else .4f),
                            fontSize = 13.sp, fontWeight = if (selected == index) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1)
                    }
                }
            }
        }
    }
}

/** Nested glass switch inside an L5 glass sheet: zero nested Backdrop blur, full spring physics + haptics. */
@Composable
private fun EmilyGlassSwitch(
    checked: Boolean,
    activeTint: Color,
    label: String,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val motion = remember(scope) { SongChromeNavigationMotion(scope, if (checked) 1f else 0f, 2, policy) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val dark = LocalSongChromeDark.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val trackFill = Color.White.copy(alpha = if (dark) .12f else .22f)
    val trackRim = Color.White.copy(alpha = if (dark) .22f else .34f)
    val thumbFill = Color.White.copy(alpha = if (dark) .88f else .96f)
    SideEffect { motion.updateMotion(policy) }
    LaunchedEffect(checked, motion) { motion.settle(if (checked) 1f else 0f) }
    LaunchedEffect(pressed, enabled) { if (pressed && enabled) motion.press() else motion.release() }
    DisposableEffect(motion) { onDispose { motion.cancel() } }
    Box(Modifier.size(60.dp, 48.dp).semantics {
        contentDescription = label
        stateDescription = if (checked) "已开启" else "已关闭"
    }.toggleable(checked, source, null, enabled, Role.Switch) { next ->
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onCheckedChange(next)
    }, contentAlignment = Alignment.Center) {
        Layout(modifier = Modifier.size(56.dp, 34.dp), content = {
            Box(Modifier.fillMaxSize().clip(EmilyCapsule).background(trackFill).border(.75.dp, trackRim, EmilyCapsule).drawWithContent {
                drawRoundRect(activeTint.copy(alpha = .34f * motion.value.coerceIn(0f, 1f)),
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
            }.clip(EmilyCapsule).background(thumbFill).clearAndSetSemantics { })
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
private fun emilyGlassSurface(shape: RoundedCornerShape, thickness: () -> Float = { 1f }): Modifier =
    if (rememberSongChromeNavigationMaterial() != null) Modifier.songChromePlaybackMaterial(shape, thickness = thickness)
    else Modifier.clearLiquidGlass(shape)

/** Skip unready recordings rather than briefly drawing an unrelated/grey optical input. */
private fun Modifier.readyEmilySource(source: Backdrop): Modifier = composed {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    onGloballyPositioned { coordinates = it }.drawWithContent {
        if (coordinates?.isAttached == true && (source as? ChromeReadySource)?.isReady(coordinates) != false) drawContent()
    }
}

