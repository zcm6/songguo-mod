package com.songguomusic.app.lyrics

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.LyricWord
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.songTextColor
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** The native text keeps its layout and accessibility while the current line repaints its ink. */
@Composable
internal fun WordTimedLyricText(
    line: LyricLine,
    active: Boolean,
    lyricPositionMs: () -> Long,
    style: TextStyle,
    modifier: Modifier = Modifier,
    lyricPositionExactMs: (() -> Double)? = null,
) {
    var layout by remember(line.text) { mutableStateOf<TextLayoutResult?>(null) }
    val currentPosition by rememberUpdatedState(lyricPositionMs)
    val currentExactPosition by rememberUpdatedState(lyricPositionExactMs)
    val words = remember(line) { drawableLyricWords(line) }
    val ink = songTextColor(Color.White)
    val animateHalo = LocalSongMotion.current.spatialMotionEnabled
    val highlight = if (active && words.isNotEmpty()) {
        Modifier.testTag("lyrics_word_timed_line").drawWithCache {
            val textLayout = layout
            val cues = textLayout?.let { result ->
                words.mapNotNull { word ->
                    result.wordInkSlices(word).takeIf { it.isNotEmpty() }
                        ?.let { LyricInkCue(word, it) }
                }
            }.orEmpty()
            val dimInk = ink.copy(alpha = ink.alpha * .58f)
            val gradient = android.graphics.LinearGradient(
                0f, 0f, 1f, 0f,
                intArrayOf(ink.toArgb(), ink.copy(alpha = 0f).toArgb()),
                null,
                android.graphics.Shader.TileMode.CLAMP,
            )
            val gradientMatrix = android.graphics.Matrix()
            val frontBrush = androidx.compose.ui.graphics.ShaderBrush(gradient)
            val completedInk = Path()
            val featherWidth = 7.dp.toPx()
            val haloRadius = 3.dp.toPx()
            val haloShadows = Array(17) { step ->
                Shadow(ink.copy(alpha = ink.alpha * .32f * (step / 16f)), Offset.Zero, haloRadius)
            }
            onDrawWithContent {
                if (textLayout == null || cues.isEmpty()) {
                    drawContent()
                    return@onDrawWithContent
                }
                // The timeline is observed here. Neither the text nor the surrounding list
                // recomposes as the visible word advances.
                val positionMs = currentExactPosition?.invoke() ?: currentPosition().toDouble()
                var allCompleted = true
                for (i in cues.indices) {
                    if (lyricWordProgress(cues[i].word, positionMs) != 1f) {
                        allCompleted = false
                        break
                    }
                }
                if (allCompleted) {
                    drawContent()
                    return@onDrawWithContent
                }
                var haloCue: LyricInkCue? = null
                var haloStrength = 0f
                if (animateHalo) for (cue in cues) {
                    val strength = lyricWordHaloStrength(cue.word, positionMs)
                    if (strength > haloStrength) {
                        haloCue = cue
                        haloStrength = strength
                    }
                }
                // Dim and bright ink share the same text layout and glyph positions.
                if (dimInk.alpha > 0.005f) drawText(textLayout, color = dimInk)
                completedInk.reset()
                for (cue in cues) {
                    if (cue !== haloCue) {
                        drawLyricCueFront(
                            textLayout, cue, positionMs, ink,
                            gradient, gradientMatrix, frontBrush, featherWidth, completedInk,
                        )
                    }
                }
                if (!completedInk.isEmpty) clipPath(completedInk) { drawText(textLayout, color = ink) }

                if (haloCue != null) {
                    val halo = haloShadows[(haloStrength * 16f).toInt().coerceIn(0, 16)]
                    completedInk.reset()
                    drawLyricCueFront(
                        textLayout, haloCue, positionMs, ink,
                        gradient, gradientMatrix, frontBrush, featherWidth, completedInk, halo,
                    )
                    if (!completedInk.isEmpty) {
                        clipPath(completedInk) { drawText(textLayout, color = ink, shadow = halo) }
                    }
                }
            }
        }
    } else Modifier
    Text(
        text = line.text,
        style = style,
        color = ink,
        modifier = modifier.then(highlight),
        onTextLayout = { if (words.isNotEmpty()) layout = it },
    )
}

internal fun drawableLyricWords(line: LyricLine): List<LyricWord> = line.words.mapNotNull { word ->
    val text = line.text
    if (word.startChar !in text.indices || word.endChar !in (word.startChar + 1)..text.length ||
        word.timeMs < 0L || word.durationMs < 0L ||
        text.splitsSurrogateAt(word.startChar) || text.splitsSurrogateAt(word.endChar) ||
        !text.regionMatches(word.startChar, word.text, 0, word.text.length) ||
        word.text.length != word.endChar - word.startChar
    ) return@mapNotNull null
    val start = (word.startChar until word.endChar).firstOrNull { !text[it].isWhitespace() }
        ?: return@mapNotNull null
    val end = (word.endChar - 1 downTo start).first { !text[it].isWhitespace() } + 1
    word.copy(text = text.substring(start, end), startChar = start, endChar = end)
}

private fun String.splitsSurrogateAt(boundary: Int): Boolean =
    boundary in 1 until length && this[boundary - 1].isHighSurrogate() && this[boundary].isLowSurrogate()

internal fun lyricWordProgress(word: LyricWord, positionMs: Long): Float =
    lyricWordProgress(word, positionMs.toDouble())

internal fun lyricWordProgress(word: LyricWord, positionMs: Double): Float = when {
    positionMs < word.timeMs -> 0f
    word.durationMs <= 0L -> 1f
    else -> ((positionMs - word.timeMs) / word.durationMs).coerceIn(0.0, 1.0).toFloat()
}

internal fun lyricWordSliceClip(bounds: Rect, remaining: Float, rtl: Boolean): Rect? {
    if (remaining <= 0f) return null
    if (remaining >= bounds.width) return bounds
    return if (rtl) bounds.copy(left = bounds.right - remaining)
    else bounds.copy(right = bounds.left + remaining)
}

/** The transition trails the current time and narrows as the run becomes fully lit. */
internal fun lyricWordFeatherWidth(runWidth: Float, sungWidth: Float, maximum: Float): Float =
    minOf(maximum, sungWidth, runWidth - sungWidth, runWidth * .42f).coerceAtLeast(0f)

private const val LyricHaloResponseNorm = 1.284614873126397 // 1.0 + exp(-0.40 * PI)

/** The glow fades before the timed cue ends. */
internal fun lyricWordHaloStrength(word: LyricWord, positionMs: Long): Float =
    lyricWordHaloStrength(word, positionMs.toDouble())

internal fun lyricWordHaloStrength(word: LyricWord, positionMs: Double): Float {
    if (word.durationMs <= 160L || positionMs <= word.timeMs) return 0f
    val elapsed = (positionMs - word.timeMs).toFloat()
    val duration = word.durationMs.toFloat()
    val haloEnd = duration - minOf(40f, duration * .10f)
    if (elapsed >= haloEnd) return 0f

    val release = smoothLyricEmphasis((haloEnd - elapsed) / minOf(190f, haloEnd * .31f))
    val firstPeak = minOf(115f, haloEnd * .28f)
    val phase = PI * (elapsed / firstPeak).toDouble()
    val damping = .40
    val response = 1.0 - exp(-damping * phase) * (cos(phase) + damping * sin(phase))
    val boundedResponse = (response / LyricHaloResponseNorm).toFloat()
    val durationWeight = smoothLyricEmphasis((duration - 160f) / 520f)
    val hold = smoothLyricEmphasis((elapsed - firstPeak * 2f) / haloEnd) * durationWeight
    val envelope = boundedResponse + (1f - boundedResponse) * hold * .55f
    val strength = (.5f * smoothLyricEmphasis((duration - 160f) / 100f) + .5f * durationWeight)
    return (envelope * release * strength).coerceIn(0f, 1f)
}

private fun smoothLyricEmphasis(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private data class LyricInkSlice(val selection: Path, val bounds: Rect, val rtl: Boolean)

private class LyricInkCue(val word: LyricWord, val slices: List<LyricInkSlice>) {
    val width = slices.fold(0f) { total, slice -> total + slice.bounds.width }
}

private fun DrawScope.drawLyricCueFront(
    layout: TextLayoutResult,
    cue: LyricInkCue,
    positionMs: Double,
    solidColor: Color,
    gradient: android.graphics.LinearGradient,
    gradientMatrix: android.graphics.Matrix,
    frontBrush: androidx.compose.ui.graphics.ShaderBrush,
    featherWidth: Float,
    completedInk: Path,
    shadow: Shadow? = null,
) {
    var remaining = cue.width * lyricWordProgress(cue.word, positionMs)
    for (slice in cue.slices) {
        val painted = lyricWordSliceClip(slice.bounds, remaining, slice.rtl) ?: break
        if (painted == slice.bounds) {
            completedInk.addPath(slice.selection)
        } else {
            val front = if (slice.rtl) painted.left else painted.right
            val feather = lyricWordFeatherWidth(slice.bounds.width, painted.width, featherWidth)
            clipPath(slice.selection) {
                // Keep the shadow and interpolation from spilling ahead of the sung position.
                clipRect(painted.left, painted.top, painted.right, painted.bottom) {
                    if (feather > 0f) {
                        val lit = front + if (slice.rtl) feather else -feather
                        val span = front - lit
                        if (kotlin.math.abs(span) > 0.001f) {
                            gradientMatrix.setScale(span, 1f)
                            gradientMatrix.postTranslate(lit, 0f)
                            gradient.setLocalMatrix(gradientMatrix)
                            drawText(layout, brush = frontBrush, shadow = shadow)
                        } else {
                            drawText(layout, color = solidColor, shadow = shadow)
                        }
                    } else {
                        drawText(layout, color = solidColor, shadow = shadow)
                    }
                }
            }
        }
        remaining -= slice.bounds.width
    }
}

private fun TextLayoutResult.wordInkSlices(word: LyricWord): List<LyricInkSlice> = buildList {
    val text = layoutInput.text.text
    val firstLine = getLineForOffset(word.startChar)
    val lastLine = getLineForOffset(word.endChar - 1)
    for (lineIndex in firstLine..lastLine) {
        var offset = maxOf(word.startChar, getLineStart(lineIndex))
        val end = minOf(word.endChar, getLineEnd(lineIndex, visibleEnd = true))
        while (offset < end) {
            val direction = getBidiRunDirection(offset)
            var next = offset + Character.charCount(text.codePointAt(offset))
            while (next < end && getBidiRunDirection(next) == direction) {
                next += Character.charCount(text.codePointAt(next))
            }
            val selection = getPathForRange(offset, next.coerceAtMost(end))
            val area = selection.getBounds()
            if (area.width > 0f && area.height > 0f) {
                add(LyricInkSlice(selection, area, rtl = direction == ResolvedTextDirection.Rtl))
            }
            offset = next
        }
    }
}
