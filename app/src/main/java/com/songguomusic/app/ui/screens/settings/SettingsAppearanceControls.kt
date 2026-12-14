package com.songguomusic.app.ui.screens.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.prefs.AnimationSpeed
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassPanelMotion
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LiquidGlassDropdownMenu
import com.songguomusic.app.ui.components.LocalGlassMenuExit
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.glassDismissAction
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.songRowDots
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.theme.SongText as Text

internal val SettingsChoiceHeight = 40.dp
internal val SettingsChoiceMenuVerticalPadding = 4.dp

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun rememberAnimationSpeedSettingContent(
    speed: AnimationSpeed,
    onSelect: (AnimationSpeed) -> Unit,
    showDialogs: Boolean,
): @Composable () -> Unit {
    var expanded by remember { mutableStateOf(false) }
    val currentOnSelect by rememberUpdatedState(onSelect)
    LaunchedEffect(showDialogs) { if (!showDialogs) expanded = false }
    val sourceKey = remember { "settings-animation-speed:" + java.util.UUID.randomUUID() }
    return {
        val ink = MaterialTheme.colorScheme.onSurface
        val valueStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
        Row(
            Modifier.fillMaxWidth().testTag("settings_animation_speed")
                .heightIn(min = 52.dp)
                .padding(start = 18.dp, end = 10.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("动画速率", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium)
            Box {
                val visual = rememberSurfaceVisual()
                SideEffect { visual.foreground = visual }
                val density = LocalDensity.current
                val screenHeight = LocalConfiguration.current.screenHeightDp.dp
                var anchorTop by remember { mutableStateOf(0.dp) }
                val fullHeight = SettingsChoiceHeight * AnimationSpeed.entries.size + SettingsChoiceMenuVerticalPadding * 2
                val roomBelow = screenHeight - anchorTop - 24.dp
                // Keep the drop-down below the value when at least three options fit.
                // Near the window's bottom edge the shared menu placement opens above.
                val menuHeight = if (roomBelow >= SettingsChoiceHeight * 3 + SettingsChoiceMenuVerticalPadding * 2)
                    minOf(fullHeight, roomBelow) else minOf(fullHeight, (screenHeight - 56.dp).coerceAtLeast(48.dp))
                Row(
                    Modifier.heightIn(min = 48.dp).testTag("settings_animation_speed_button")
                        .semantics {
                            contentDescription = "调整动画速率"
                            stateDescription = speed.label
                        }
                        .clickable(role = Role.Button, enabled = showDialogs) { expanded = true }
                        .padding(start = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(speed.label, Modifier.testTag("settings_animation_speed_value"),
                        style = valueStyle, color = ink, maxLines = 1, softWrap = false)
                    // Align trailing chevron and value edge with PlaybackChoiceSetting rows above.
                    Box(
                        Modifier.size(36.dp)
                            .surfaceControlSource(visual, listOf(sourceKey), 18.dp, embeddedIcon = true)
                            .onGloballyPositioned { anchorTop = with(density) { it.positionInWindow().y.toDp() } },
                        contentAlignment = Alignment.Center,
                    ) {
                        SettingsChoiceChevrons(visual, ink.copy(alpha = .64f))
                    }
                }
                LiquidGlassDropdownMenu(
                    expanded = showDialogs && expanded,
                    onDismissRequest = { expanded = false },
                    modifier = Modifier.width(120.dp * density.fontScale.coerceIn(1f, 1.5f))
                        .heightIn(max = menuHeight)
                        .testTag("settings_animation_speed_popup")
                        .semantics { testTagsAsResourceId = true },
                    returnTargetKey = sourceKey,
                    ownerInline = true,
                    songRowFluidMorph = true,
                    paneTitle = "动画速率",
                    alignToAnchorEnd = true,
                    anchorToReturnTarget = true,
                    anchorOpensDown = true,
                    verticalContentPadding = SettingsChoiceMenuVerticalPadding,
                ) {
                    AnimationSpeedChoices(speed, ink, allowDragSelection = menuHeight >= fullHeight) { choice ->
                        currentOnSelect(choice)
                        expanded = false
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsChoiceChevrons(visual: SurfaceVisual, ink: Color) {
    Canvas(Modifier.size(15.dp)) {
        val travel = visual.songRowGlyphTravel?.invoke()
        val pose = travel?.let { songRowDots(it.progress, it.returningBodyProgress) }
        val alpha = pose?.alpha ?: 1f
        if (alpha <= 0f) return@Canvas
        val separation = pose?.separation ?: 1f
        val middle = center + (travel?.direction ?: Offset.Zero) * (size.minDimension * .22f * (1f - separation))
        val halfWidth = 3.3.dp.toPx()
        val stroke = 1.35.dp.toPx()
        val tint = ink.copy(alpha = ink.alpha * alpha)
        for (direction in -1..1 step 2) {
            val tip = middle.y + direction * size.height * .27f * separation
            val shoulder = middle.y + direction * size.height * .09f * separation
            val apex = Offset(middle.x, tip)
            drawLine(tint, Offset(middle.x - halfWidth, shoulder), apex, stroke, cap = StrokeCap.Round)
            drawLine(tint, apex, Offset(middle.x + halfWidth, shoulder), stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun AnimationSpeedChoices(
    selected: AnimationSpeed,
    ink: Color,
    allowDragSelection: Boolean,
    onSelect: (AnimationSpeed) -> Unit,
) {
    val options = AnimationSpeed.entries
    val labelStyle = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val numberWidth = remember(labelStyle, textMeasurer, density) {
        val widest = options.filterNot { it == AnimationSpeed.OFF }.maxOf {
            textMeasurer.measure(it.storedValue, style = labelStyle, maxLines = 1, softWrap = false).size.width
        }
        with(density) { widest.toDp() }
    }
    val requestExit = LocalGlassMenuExit.current
    val motion = LocalSongMotion.current
    var preview by remember { mutableStateOf<AnimationSpeed?>(null) }
    val select by rememberUpdatedState<(AnimationSpeed) -> Unit>({ choice ->
        val action = { onSelect(choice) }
        if (requestExit == null) action() else requestExit(action)
    })
    val listInput = if (allowDragSelection) Modifier.pointerInput(Unit) {
        fun optionAt(y: Float): AnimationSpeed =
            options[(y / SettingsChoiceHeight.toPx()).toInt().coerceIn(options.indices)]
        detectDragGestures(
            onDragStart = { position -> preview = optionAt(position.y) },
            onDragCancel = { preview = null },
            onDragEnd = { preview?.let(select); preview = null },
            onDrag = { change, _ -> change.consume(); preview = optionAt(change.position.y) },
        )
    } else Modifier
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)
        .selectableGroup().testTag("settings_animation_speed_tabs").then(listInput)) {
        options.forEach { option ->
            val highlighted = (preview ?: selected) == option
            val fill by animateColorAsState(
                if (preview == option) ink.copy(alpha = .08f) else Color.Transparent,
                motion.optical(155), label = "speedChoice",
            )
            Row(
                Modifier.fillMaxWidth().height(SettingsChoiceHeight).clip(RoundedCornerShape(11.dp))
                    .background(fill).testTag("settings_animation_speed_" + option.storedValue)
                    .selectable(selected = selected == option, role = Role.RadioButton,
                        onClick = { select(option) })
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).clearAndSetSemantics { text = AnnotatedString(option.label) },
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (option == AnimationSpeed.OFF) {
                        Text(option.label, color = ink, style = labelStyle, maxLines = 1)
                    } else {
                        Text(option.storedValue, Modifier.width(numberWidth).alignByBaseline(),
                            color = ink, style = labelStyle, maxLines = 1, softWrap = false)
                        Text(option.label.removePrefix(option.storedValue), Modifier.alignByBaseline(),
                            color = ink, style = labelStyle, maxLines = 1)
                    }
                }
                Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                    if (highlighted) Icon(Icons.Filled.Check, contentDescription = null, tint = ink)
                }
            }
        }
    }
}

/** Appearance dialogs use the same source expansion and surface as New Playlist. */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun SettingsAppearanceCard(
    title: String,
    glassColor: Color,
    sourceKey: String,
    cardTag: String,
    onDismiss: () -> Unit,
    onPanelReady: (GlassPanelMotion) -> (() -> Unit),
    content: @Composable ColumnScope.() -> Unit,
) {
    val overlayHost = rememberGlassDialogSiblingOverlayHost()
    CompositionLocalProvider(LocalSettingsDetailStyle provides false) {
        LiquidGlassDialogFrame(
            title = title, song = null, glassColor = glassColor, onDismiss = onDismiss,
            showHeader = false, buttonGlassExpansion = true, cardOpeningBounce = true,
            motionSourceKey = sourceKey, overlayHost = overlayHost, overlayTag = "${cardTag}_overlay",
            cardCenterYFraction = .5f, cardHorizontalPadding = PageCardMetrics.HorizontalPadding,
            cardCenterAboveIme = true, keepCardOpenerVisible = true,
            onPanelReady = onPanelReady,
        ) {
            Column(Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }.testTag(cardTag),
                content = content)
        }
    }
}

@Composable
internal fun SettingsAppearanceCardHeader(
    title: String,
    onDismiss: () -> Unit,
    closeTag: String = "settings_appearance_card_close",
) {
    val panel = LocalGlassPanelMotion.current
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 9.dp, top = 9.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MaterialText(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
        GlassIconButton(
            onClick = glassDismissAction(onDismiss),
            enabled = panel?.let { !it.closing && !it.parentBackGestureActive } != false,
            modifier = Modifier.testTag(closeTag),
            elasticTap = true,
            trackSource = false,
        ) {
            Icon(Icons.Filled.Close, contentDescription = "关闭", tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}
