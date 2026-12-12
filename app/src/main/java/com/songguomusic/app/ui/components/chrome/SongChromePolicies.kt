/*
 * Fresh scoped adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * See LICENSE-APACHE-2.0.txt and NOTICE.txt here. Only SONG chrome consumes this core.
 */

/*
 * Fresh scoped adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * See LICENSE-APACHE-2.0.txt and NOTICE.txt here. Only SONG chrome consumes this core.
 */

/*
 * Fresh scoped adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * See LICENSE-APACHE-2.0.txt and NOTICE.txt here. Only SONG chrome consumes this core.
 */

package com.songguomusic.app.ui.components.chrome

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** The bottom glass follows the Full player's live pose in either direction. */
internal data class SongChromePlayerReturnFrame(
    val alpha: Float,
    val offsetFraction: Float,
    val scaleX: Float,
    val scaleY: Float,
)

internal fun songChromePlayerReturnFrame(
    fullProgress: Float,
    spatialMotionEnabled: Boolean,
): SongChromePlayerReturnFrame {
    val p = if (fullProgress.isFinite()) fullProgress.coerceIn(0f, 1f) else 1f
    val reveal = 1f - chromeSmoothPhase(p, .02f, .90f)
    return if (spatialMotionEnabled) SongChromePlayerReturnFrame(
        alpha = reveal,
        offsetFraction = 1f - reveal,
        scaleX = .92f + .08f * reveal,
        scaleY = .84f + .16f * reveal,
    ) else SongChromePlayerReturnFrame(
        alpha = 1f - p, offsetFraction = 0f, scaleX = 1f, scaleY = 1f,
    )
}

internal data class ChromeAnalysisPixels(val width: Int, val height: Int)
internal data class ChromeHistoryTiming(val deltaSeconds: Float, val meanBlend: Float, val inkBlend: Float)

/** CPU handles geometry/time only. Scene luminance and history stay on the GPU. */
internal object ChromeHistoryPolicy {
    const val MaxRows = 32
    const val SettleFrames = 72
    const val SettleNanos = 500_000_000L
    const val SubmitIntervalNanos = 33_333_333L

    fun analysisSize(widthPx: Float, heightPx: Float, high: Boolean): ChromeAnalysisPixels {
        val ratio = if (widthPx.isFinite() && heightPx.isFinite() && widthPx > 0f && heightPx > 0f)
            widthPx / heightPx else 1f
        val base = when {
            ratio >= 3f -> ChromeAnalysisPixels(32, 8)
            ratio >= 1.7f -> ChromeAnalysisPixels(24, 12)
            ratio >= 1.2f -> ChromeAnalysisPixels(20, 16)
            ratio >= 1f / 1.2f -> ChromeAnalysisPixels(16, 16)
            ratio >= 1f / 1.7f -> ChromeAnalysisPixels(16, 20)
            ratio >= 1f / 3f -> ChromeAnalysisPixels(12, 24)
            else -> ChromeAnalysisPixels(8, 32)
        }
        return if (high) ChromeAnalysisPixels((base.width * 1.5f).roundToInt(), (base.height * 1.5f).roundToInt()) else base
    }

    fun frameTiming(nowNanos: Long, previousNanos: Long): ChromeHistoryTiming {
        val seconds = if (previousNanos <= 0L) 1.0 / 30.0
            else ((nowNanos.toDouble() - previousNanos.toDouble()) * 1e-9).coerceIn(1.0 / 240.0, 1.0 / 15.0)
        val blend = (1.0 - exp(-seconds / .120)).toFloat()
        return ChromeHistoryTiming(seconds.toFloat(), blend, blend)
    }

    fun canSubmit(nowNanos: Long, previousNanos: Long, inFlight: Boolean): Boolean {
        if (inFlight || nowNanos <= 0L || nowNanos < previousNanos) return false
        return previousNanos <= 0L || nowNanos - previousNanos >= SubmitIntervalNanos
    }

    fun advanceSettle(remaining: Int, active: Boolean): Int =
        if (active) SettleFrames else (remaining - 1).coerceIn(0, SettleFrames)

    fun settleDeadline(nowNanos: Long): Long =
        if (nowNanos > Long.MAX_VALUE - SettleNanos) Long.MAX_VALUE else nowNanos + SettleNanos

    fun needsContinuation(nowNanos: Long, deadlineNanos: Long, remaining: Int): Boolean =
        remaining > 0 && nowNanos >= 0L && nowNanos < deadlineNanos
}

internal fun songChromeMiniBottomPadding(collapse: Float): Dp =
    10.dp + (SongChromeExpandedDockHeight + SongChromeExpandedMiniGap) * (1f - collapse.coerceIn(0f, 1f))

/** Keep a visible Mini target under the finger; the existing recognizers own the gesture. */
internal fun Modifier.songChromeInteractionHold(motion: SongChromeScrollMotion): Modifier =
    pointerInput(motion) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            motion.hold()
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                motion.releaseHold()
            }
        }
    }

/** Read the two springs in layout so dock travel does not recompose the whole AppRoot. */
internal fun Modifier.songChromeMiniPlacement(
    motion: SongChromeScrollMotion,
    rootDock: Boolean,
    legacyHorizontal: Dp,
    legacyBottom: Dp,
    rootDockProgress: (() -> Float)? = null,
): Modifier = if (!rootDock && rootDockProgress == null) padding(start = legacyHorizontal, end = legacyHorizontal,
    top = 8.dp, bottom = legacyBottom)
else layout { measurable, constraints ->
    val root = rootDockProgress?.invoke()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
        ?: if (rootDock) 1f else 0f
    val horizontal = if (root <= 0f) legacyHorizontal.roundToPx() else (legacyHorizontal.toPx() +
        62.dp.toPx() * motion.horizontalProgress.coerceIn(0f, 1f) * root).roundToInt()
    val top = 8.dp.roundToPx()
    // Keep the expanded player a small, consistent distance above the dock;
    // both still converge to the existing compact row when progress reaches 1.
    val rootBottom = songChromeMiniBottomPadding(motion.verticalProgress).toPx()
    val bottom = when {
        root <= 0f -> legacyBottom.roundToPx()
        root >= 1f -> rootBottom.roundToInt()
        else -> lerp(legacyBottom.toPx(), rootBottom, root).roundToInt()
    }
    val child = measurable.measure(constraints.offset(horizontal = -2 * horizontal, vertical = -top - bottom))
    layout(constraints.constrainWidth(child.width + 2 * horizontal), constraints.constrainHeight(child.height + top + bottom)) {
        child.placeRelative(horizontal, top)
    }
}

/** Shared by the transmitted surface and its transient foreground plane. */
internal fun chromePopoverOpticalThickness(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return 1f + .15f * chromeSmoothPhase(p) + .12f * sin(p * PI.toFloat())
}

internal fun chromePopoverOpticalBevelDp(progress: Float): Float =
    11f + chromeSmoothPhase(progress, 0f, .52f)

internal fun chromePopoverOpticalMagnification(progress: Float): Float =
    .006f + .004f * chromeSmoothPhase(progress, 0f, .52f)

internal fun chromePopoverOpticalBulge(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    return chromeSmoothPhase(p, .04f, .22f) * (1f - chromeSmoothPhase(p, .58f, .985f))
}

/**
 * One analytic rounded-surface field, in actual live surface pixels. `origin`
 * padding and final-content offsets belong to the caller, never to this field.
 * Both planes use the identical SDF, normal, curvature and ray map; the front
 * plane's optical depth becomes zero at rest so settled glyphs remain sharp.
 */
internal const val ChromeOpticalFieldShader = """
uniform float2 fieldSize;
uniform float4 fieldRadii;
uniform float fieldBevel;
uniform float fieldRefraction;
uniform float fieldMagnification;
uniform float fieldBulge;

float4 glassField(float2 point) {
    float2 halfSize = max(fieldSize * .5, float2(.5));
    float2 centered = point - halfSize;
    float radius = centered.x < 0.
        ? (centered.y < 0. ? fieldRadii.x : fieldRadii.w)
        : (centered.y < 0. ? fieldRadii.y : fieldRadii.z);
    float2 q = abs(centered) - (halfSize - float2(radius));
    float2 outside = max(q, 0.);
    float outsideLength = length(outside);
    float distance = outsideLength + min(max(q.x, q.y), 0.) - radius;
    float depth = max(-distance, 0.);
    float2 normal;
    if (outsideLength > .001) normal = sign(centered) * outside / outsideLength;
    else {
        float horizontal = step(q.y, q.x);
        normal = sign(centered) * float2(horizontal, 1. - horizontal);
    }
    float edge = 1. - smoothstep(0., max(fieldBevel, .001), depth);
    float curvature = 1. - sqrt(max(1. - edge * edge, .0001));
    return float4(depth, normal, curvature);
}

float2 glassRay(float2 point, float4 field, float planeDepth) {
    float2 center = fieldSize * .5;
    float magnification = (fieldMagnification + .55 * fieldBulge) * planeDepth;
    float2 transmitted = center + (point - center) / (1. + magnification);
    float2 displacement = field.yz * fieldRefraction * field.w
        * (1. + .25 * fieldBulge) * planeDepth;
    return transmitted - displacement;
}
"""

/** Current-frame, surface-wide sampling shared by the material and ink palette. */
internal const val ChromeAppearanceSamplingShader = """
// A transparent/offscreen sample is missing coverage, never a theme-dark texel.
float glassSampleLuminance(float2 position, float fallbackDark) {
    half4 texel = content.eval(position);
    if (texel.a <= .001) return -1. - fallbackDark;
    float3 rgb = clamp(float3(texel.rgb) / float(texel.a), 0., 1.);
    return dot(pow(rgb, float3(2.2)), float3(.2126, .7152, .0722));
}

void glassAccumulate(float luminance, inout float4 accumulator, inout float count) {
    if (luminance < 0.) return;
    accumulator.xy += float2(luminance, luminance * luminance);
    accumulator.z = min(accumulator.z, luminance);
    accumulator.w = max(accumulator.w, luminance);
    count += 1.;
}

float4 glassSceneStatistics(float2 origin, float2 extent, float highSampling, float fallbackDark) {
    float4 accumulator = float4(0., 0., 1., 0.);
    float count = 0.;
    for (int row = 0; row < 3; row++) {
        for (int column = 0; column < 3; column++) {
            float2 point = float2(.15 + float(column) * .35, .15 + float(row) * .35);
            glassAccumulate(glassSampleLuminance(origin + extent * point, fallbackDark), accumulator, count);
        }
    }
    if (highSampling > .5) {
        for (int row = 0; row < 2; row++) {
            for (int column = 0; column < 3; column++) {
                float2 point = float2(.15 + float(column) * .35, .325 + float(row) * .35);
                glassAccumulate(glassSampleLuminance(origin + extent * point, fallbackDark), accumulator, count);
            }
        }
    }
    if (count == 0.) return float4(-1., 0., 0., 0.);
    float mean = accumulator.x / count;
    return float4(mean, max(accumulator.y / count - mean * mean, 0.), accumulator.z, accumulator.w);
}

float glassMeanLuminance(float2 origin, float2 extent, float highSampling, float fallbackDark) {
    return glassSceneStatistics(origin, extent, highSampling, fallbackDark).x;
}

float glassInkWhite(float luminance) {
    // A narrow, continuous crossing avoids a long gray plateau. This is a
    // spatial strategy, not hysteresis or a claim of temporal filtering.
    return 1. - smoothstep(.169, .191, luminance);
}

float glassSurfaceDarkness(float luminance, float fallbackDark, float fixedAppearance) {
    float measured = 1. - smoothstep(.10, .32, luminance);
    return mix(measured, fallbackDark, fixedAppearance);
}

float glassRangePolarity(float luminance) {
    // Same .18 center as ink, with a broader response for the stronger local
    // range protection. Small sampling differences must not flash the body.
    return 1. - smoothstep(.12, .24, luminance);
}

float glassBridgeProtection(float luminance, float fixedAppearance) {
    float whiteInk = glassInkWhite(luminance);
    return 4. * whiteInk * (1. - whiteInk) * (1. - fixedAppearance);
}
"""
