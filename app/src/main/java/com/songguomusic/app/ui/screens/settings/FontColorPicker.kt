package com.songguomusic.app.ui.screens.settings

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.prefs.FontColorPreference
import kotlin.math.roundToInt

/** Continuous HSV editing. This composable changes only the caller's unsaved draft. */
@Composable
internal fun FontColorPicker(
    value: FontColorHsv,
    onValueChange: (FontColorHsv) -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val currentValue by rememberUpdatedState(value)
    val currentOnChange by rememberUpdatedState(onValueChange)
    val inset = with(LocalDensity.current) { 12.dp.toPx() }
    val pureHue = Color(FontColorHsv(value.hue, 1f, 1f).toArgb())
    val selected = Color(value.toArgb())
    val hex = FontColorPreference(value.toArgb()).hexRgb
    Column(modifier) {
        Spacer(
            Modifier.fillMaxWidth().height(156.dp)
                .then(colorPickerInput(enabled) { position, bounds ->
                    val width = (bounds.width - 2f * inset).coerceAtLeast(1f)
                    val height = (bounds.height - 2f * inset).coerceAtLeast(1f)
                    currentOnChange(currentValue.copy(
                        saturation = ((position.x - inset) / width).coerceIn(0f, 1f),
                        value = 1f - ((position.y - inset) / height).coerceIn(0f, 1f),
                    ))
                })
                .semantics {
                    contentDescription = "颜色面板"
                    stateDescription = "#$hex，饱和度 ${(value.saturation * 100).roundToInt()}%，亮度 ${(value.value * 100).roundToInt()}%"
                }
                .testTag("font_color_sv_panel")
                .drawWithCache {
                    val area = Size((size.width - 2f * inset).coerceAtLeast(1f),
                        (size.height - 2f * inset).coerceAtLeast(1f))
                    val origin = Offset(inset, inset)
                    val corners = CornerRadius(16.dp.toPx())
                    val valueShade = Brush.verticalGradient(listOf(Color.Transparent, Color.Black),
                        startY = inset, endY = inset + area.height)
                    val borderStroke = Stroke(1.dp.toPx())
                    val thumbStroke = Stroke(2.dp.toPx())
                    var cachedHueColor = Color.Unspecified
                    var cachedHueBrush: Brush? = null
                    onDrawBehind {
                        val live = currentValue
                        val liveHue = Color(FontColorHsv(live.hue, 1f, 1f).toArgb())
                        val hueBrush = cachedHueBrush?.takeIf { cachedHueColor == liveHue }
                            ?: Brush.horizontalGradient(listOf(Color.White, liveHue),
                                startX = inset, endX = inset + area.width).also {
                                cachedHueColor = liveHue
                                cachedHueBrush = it
                            }
                        drawRoundRect(hueBrush, topLeft = origin, size = area, cornerRadius = corners)
                        drawRoundRect(valueShade, topLeft = origin, size = area, cornerRadius = corners)
                        drawRoundRect(Color.White.copy(alpha = .18f), topLeft = origin, size = area,
                            cornerRadius = corners, style = borderStroke)
                        drawPickerThumb(Offset(inset + area.width * live.saturation,
                            inset + area.height * (1f - live.value)), Color(live.toArgb()), thumbStroke)
                    }
                },
        )
        Spacer(
            Modifier.fillMaxWidth().height(48.dp)
                .then(colorPickerInput(enabled) { position, bounds ->
                    val width = (bounds.width - 2f * inset).coerceAtLeast(1f)
                    currentOnChange(currentValue.copy(
                        hue = ((position.x - inset) / width).coerceIn(0f, 1f) * 360f,
                    ))
                })
                .semantics {
                    contentDescription = "色相条"
                    stateDescription = "#$hex，色相 ${value.hue.roundToInt()} 度"
                    progressBarRangeInfo = ProgressBarRangeInfo(value.hue, 0f..360f)
                    setProgress { hue ->
                        if (!enabled || !hue.isFinite()) false else {
                            currentOnChange(currentValue.copy(hue = hue.coerceIn(0f, 360f)))
                            true
                        }
                    }
                }
                .testTag("font_color_hue_bar")
                .drawWithCache {
                    val width = (size.width - 2f * inset).coerceAtLeast(1f)
                    val height = 14.dp.toPx()
                    val rainbow = Brush.horizontalGradient(listOf(Color.Red, Color.Yellow, Color.Green,
                        Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                        startX = inset, endX = inset + width)
                    val barTopLeft = Offset(inset, (size.height - height) / 2f)
                    val barSize = Size(width, height)
                    val barCorner = CornerRadius(height / 2f)
                    val thumbStroke = Stroke(2.dp.toPx())
                    onDrawBehind {
                        val live = currentValue
                        val liveHue = Color(FontColorHsv(live.hue, 1f, 1f).toArgb())
                        drawRoundRect(rainbow, topLeft = barTopLeft, size = barSize, cornerRadius = barCorner)
                        drawPickerThumb(Offset(inset + width * live.hue / 360f, size.height / 2f), liveHue, thumbStroke)
                    }
                },
        )
    }
}

/** Take ownership on DOWN so a vertical scroll ancestor cannot turn a color drag into scrolling. */
@Composable
private fun colorPickerInput(enabled: Boolean, onSelect: (Offset, IntSize) -> Unit): Modifier {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOnSelect by rememberUpdatedState(onSelect)
    return Modifier.pointerInput(Unit) {
        awaitEachGesture {
            // A flinging scroll parent may already consume DOWN in Initial. The picker still
            // owns a hit inside its bounds; the explicit gate protects the closing dialog.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (!currentEnabled) return@awaitEachGesture
            down.consume()
            currentOnSelect(down.position, size)
            var pressed = true
            while (pressed) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!currentEnabled || change.isConsumed) break
                currentOnSelect(change.position, size)
                event.changes.forEach { it.consume() }
                pressed = change.pressed
            }
        }
    }
}

private fun DrawScope.drawPickerThumb(center: Offset, color: Color, stroke: Stroke) {
    drawCircle(Color.Black.copy(alpha = .38f), radius = 10.dp.toPx(), center = center)
    drawCircle(color, radius = 8.dp.toPx(), center = center)
    drawCircle(Color.White, radius = 8.dp.toPx(), center = center, style = stroke)
}
