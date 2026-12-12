package com.songguomusic.app.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.prefs.FontColorPreference
import com.songguomusic.app.ui.components.GlassPanelMotion
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.components.liquidTouchLight
import com.songguomusic.app.ui.components.nestedGlassFill
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.theme.LocalSongTextColor
import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton

private const val FontColorSource = "settings-font-color"
private val QuickFontColors = listOf(
    0xFFF6F4EF, 0xFF242631, 0xFFF6A9B7, 0xFFEBC689, 0xFFA8DAC6, 0xFFAEC8F8,
)

/** Keep the draft and dialog host outside the scrolling category's card composition. */
@Composable
internal fun rememberFontColorSectionContent(
    preference: FontColorPreference?,
    onChange: (FontColorPreference) -> Unit,
    glassColor: Color,
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    showDialogs: Boolean = true,
): @Composable () -> Unit {
    var customDialogOpen by remember { mutableStateOf(false) }
    var colorDialogPanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    var openingPreviewArgb by remember { mutableStateOf(0xFFFFFFFFL) }
    val currentOnChange by rememberUpdatedState(onChange)
    LaunchedEffect(showDialogs) {
        if (!showDialogs) customDialogOpen = false
    }
    val shape = RoundedCornerShape(22.dp)
    val loaded = preference != null
    val selected = preference ?: FontColorPreference.Auto
    val content: @Composable () -> Unit = {
        val previewInk = LocalContentColor.current
        Column(
            Modifier.fillMaxWidth().settingsDetailSurface(shape)
                .testTag("settings_font_color").padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("字体颜色", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    if (!loaded) "正在读取…" else selected.hexRgb?.let { "自定义 · #$it" } ?: "自动 · 跟随当前界面",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("settings_font_color_status"),
                )
            }
            FontColorPreview(selected)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                UpdateActionButton(
                    label = "恢复自动",
                    onClick = { currentOnChange(FontColorPreference.Auto) },
                    enabled = loaded && selected.argb != null,
                    containerColor = buttonContainerColor,
                    borderColor = buttonBorderColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag("settings_font_color_auto")
                        .semantics { stateDescription = if (selected.argb == null) "已选自动" else "恢复当前界面原有字体颜色" },
                )
                UpdateActionButton(
                    label = "选择颜色",
                    onClick = {
                        if (!customDialogOpen) {
                            // The page's actual preview ink is resolved inside the shared Settings glass.
                            openingPreviewArgb = selected.argb
                                ?: (0xFF000000L or (previewInk.toArgb().toLong() and 0x00FFFFFFL))
                        } else colorDialogPanel?.takeIf { it.closing && it.canReopen }?.reopen()
                        customDialogOpen = true
                    },
                    enabled = loaded,
                    containerColor = buttonContainerColor,
                    borderColor = buttonBorderColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag("settings_font_color_custom")
                        .surfaceReturnTarget(FontColorSource, cornerRadius = 14.dp),
                )
            }
        }
    }
    if (showDialogs && customDialogOpen && loaded) {
        FontColorDialog(
            initialArgb = openingPreviewArgb, glassColor = glassColor,
            onDismiss = { customDialogOpen = false },
            onApply = { currentOnChange(it); customDialogOpen = false },
            onPanelReady = { panel ->
                colorDialogPanel = panel
                val unregister = { if (colorDialogPanel === panel) colorDialogPanel = null }
                unregister
            },
        )
    }
    return content
}

@Composable
private fun FontColorPreview(preference: FontColorPreference?) {
    val neutralInk = LocalContentColor.current
    val sampleColor = preference?.argb?.let(::Color) ?: neutralInk
    val swatchShape = RoundedCornerShape(12.dp)
    // Codes stay readable while the sample and swatch display the exact unsaved draft.
    CompositionLocalProvider(LocalSongTextColor provides Color.Unspecified) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp)
                .background(if (preference == null) Color.Transparent else sampleColor, swatchShape)
                .border(1.dp, neutralInk.copy(alpha = neutralInk.alpha * .28f), swatchShape)
                .semantics {
                    contentDescription = "当前选择的颜色"
                    stateDescription = preference?.hexRgb?.let { "#$it" }
                        ?: if (preference == null) "无效颜色" else "自动"
                }
                .testTag("font_color_preview_swatch"))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    preference?.hexRgb?.let { "#$it" }
                        ?: if (preference == null) "等待有效颜色" else "自动 · 跟随当前界面",
                    color = neutralInk, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.testTag("font_color_preview_code"),
                )
                Text(
                    if (preference == null) "输入完整颜色后预览" else "松果 SONG · 字体预览",
                    color = sampleColor, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("font_color_preview"),
                )
            }
        }
    }
}

@Composable
private fun FontColorDialog(
    initialArgb: Long,
    glassColor: Color,
    onDismiss: () -> Unit,
    onApply: (FontColorPreference) -> Unit,
    onPanelReady: (GlassPanelMotion) -> (() -> Unit),
) {
    var hsv by remember { mutableStateOf(FontColorHsv.fromArgb(initialArgb)) }
    var input by remember { mutableStateOf(FontColorPreference(hsv.toArgb()).hexRgb!!) }
    fun updateColor(next: FontColorHsv) {
        hsv = next
        input = FontColorPreference(next.toArgb()).hexRgb!!
    }
    val parsed = FontColorPreference.fromHexRgb(input)
    SettingsAppearanceCard(
        title = "选择字体颜色", glassColor = glassColor, sourceKey = FontColorSource,
        cardTag = "settings_font_color_dialog", onDismiss = onDismiss, onPanelReady = onPanelReady,
    ) {
        val panel = LocalGlassPanelMotion.current
        val editable = panel?.let { !it.closing && !it.parentBackGestureActive } != false
        val ink = MaterialTheme.colorScheme.onSurface
        CompositionLocalProvider(LocalSongTextColor provides Color.Unspecified) {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                SettingsAppearanceCardHeader("选择字体颜色", onDismiss, closeTag = "font_color_cancel")
                Column(Modifier.weight(1f, fill = false).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
                    FontColorDraftPreview(parsed, hsv)
                    Row(Modifier.fillMaxWidth().selectableGroup().padding(top = 3.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly) {
                        QuickFontColors.forEach { argb ->
                            val swatch = Color(argb)
                            val selected = parsed?.argb == argb
                            Box(
                                Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape)
                                    .selectable(selected, enabled = editable, role = Role.RadioButton,
                                        onClick = { updateColor(FontColorHsv.fromArgb(argb, hsv.hue)) })
                                    .semantics { contentDescription = "#${FontColorPreference(argb).hexRgb}" },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.size(29.dp).background(swatch, CircleShape)
                                    .border(1.dp, ink.copy(alpha = .16f), CircleShape),
                                    contentAlignment = Alignment.Center) {
                                    if (selected) Icon(Icons.Filled.Check, contentDescription = null,
                                        tint = if (swatch.luminance() > .36f) Color.Black else Color.White,
                                        modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                    FontColorPicker(value = hsv, enabled = editable, onValueChange = ::updateColor)
                }
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, top = 6.dp, end = 20.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FontColorHexEntry(
                        value = input, valid = parsed != null, enabled = editable,
                        onValueChange = { next ->
                            input = next.take(16)
                            FontColorPreference.fromHexRgb(input)?.argb?.let {
                                hsv = FontColorHsv.fromArgb(it, fallbackHue = hsv.hue)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    val commit = glassCommittedAction { parsed?.let(onApply) }
                    val canApply = editable && parsed != null
                    Box(
                        Modifier.widthIn(min = 90.dp).heightIn(min = 48.dp).testTag("font_color_apply")
                            .nestedGlassFill(CircleShape, strength = if (canApply) .16f else .06f)
                            .liquidTouchLight(CircleShape)
                            .clickable(enabled = canApply, role = Role.Button, onClick = commit)
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("应用", color = ink.copy(alpha = if (canApply) 1f else .42f),
                            style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun FontColorHexEntry(
    value: String,
    valid: Boolean,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    modifier: Modifier,
) {
    var editing by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    val ink = MaterialTheme.colorScheme.onSurface
    val tokenInk = if (valid) ink else MaterialTheme.colorScheme.error
    val control = modifier.testTag("font_color_hex_input")
    if (editing) {
        val focus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) {
            withFrameNanos { }
            focus.requestFocus()
            keyboard?.show()
        }
        OutlinedTextField(
            value = value, onValueChange = onValueChange, modifier = control.focusRequester(focus),
            enabled = enabled, singleLine = true, isError = !valid, shape = shape,
            label = { Text("HEX", color = ink) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = ink.copy(alpha = .55f),
                unfocusedBorderColor = ink.copy(alpha = .24f), cursorColor = ink),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters,
                keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); editing = false }),
        )
    } else {
        // Install an actual editor only in response to a tap, so a fresh overlay's
        // focus restoration cannot start the IME just by opening the picker.
        Row(control.heightIn(min = 54.dp).clip(shape).border(1.dp, tokenInk.copy(alpha = .24f), shape)
            .semantics { contentDescription = "编辑 HEX 颜色值"; stateDescription = value }
            .clickable(enabled = enabled, role = Role.Button) { editing = true }
            .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Text("HEX", color = ink.copy(alpha = .72f), style = MaterialTheme.typography.labelMedium)
            Text(value, color = tokenInk, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        }
    }
}

@Composable
private fun FontColorDraftPreview(parsed: FontColorPreference?, hsv: FontColorHsv) {
    val sample = Color(hsv.toArgb())
    val ink = MaterialTheme.colorScheme.onSurface
    Row(Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) {
        val sampleBackground = if (sample.luminance() > .36f) Color(0xFF242631) else Color(0xFFF6F4EF)
        Box(Modifier.size(54.dp).background(sampleBackground, RoundedCornerShape(14.dp))
            .testTag("font_color_preview_swatch"), contentAlignment = Alignment.Center) {
            Text("Aa", color = sample, style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("font_color_preview"))
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("字体预览", color = ink, style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold)
            Text(parsed?.hexRgb?.let { "#$it" } ?: "请输入 6 位 HEX",
                Modifier.testTag("font_color_preview_code"), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium)
        }
    }
}
