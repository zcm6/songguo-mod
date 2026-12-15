package com.songguomusic.app.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.GlassParameters
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.glass.appGlassConfiguration
import com.songguomusic.app.ui.glass.demoGlassPressGrowth
import com.songguomusic.app.ui.glass.demoGlassSpringSpec
import com.songguomusic.app.ui.glass.rememberDemoControlEnvelope
import com.songguomusic.app.ui.glass.rememberDemoGlassShape
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

internal data class SettingsSwitchThumbPose(
    val clampedProgress: Float,
    val centerFraction: Float,
    val lensLift: Float,
    val thumbScaleX: Float,
    val thumbScaleY: Float,
    val trackScaleX: Float,
    val trackScaleY: Float,
)

/**
 * Pure jelly-droplet physics helper for Settings liquid glass switches:
 * computes rubber-band drag bounds, volume-conserving velocity stretch,
 * elastic press inflation, and subtle track breathing.
 */
internal fun rubberBandSwitchDrag(raw: Float): Float = when {
    raw < 0f -> -0.14f * tanh(-raw * 2.2f)
    raw > 1f -> 1f + 0.14f * tanh((raw - 1f) * 2.2f)
    else -> raw
}

internal fun computeSettingsSwitchThumbPose(
    position: Float,
    velocity: Float,
    pressProgress: Float,
    spatialMotionEnabled: Boolean,
    enabled: Boolean,
): SettingsSwitchThumbPose {
    val clamped = position.coerceIn(0f, 1f)
    val bounded = position.coerceIn(-0.16f, 1.16f)
    val press = if (enabled) pressProgress.coerceIn(0f, 1.15f) else 0f
    val motionLift = if (spatialMotionEnabled && enabled) (abs(velocity) / 6.2f).coerceIn(0f, 0.94f) else 0f
    val lift = maxOf(press.coerceIn(0f, 1f), motionLift)
    if (!spatialMotionEnabled) {
        return SettingsSwitchThumbPose(
            clampedProgress = clamped,
            centerFraction = clamped,
            lensLift = 0f,
            thumbScaleX = 1f,
            thumbScaleY = 1f,
            trackScaleX = 1f,
            trackScaleY = 1f,
        )
    }
    val stretch = if (enabled) tanh(abs(velocity) / 5.5f) * 0.16f else 0f
    val overshoot = abs(bounded - clamped)
    val thumbScaleX = 1f + 0.15f * press + stretch
    val thumbScaleY = (1f + 0.10f * press - stretch * 0.50f).coerceAtLeast(0.84f)
    val trackScaleX = 1f + 0.024f * press + 0.020f * overshoot
    val trackScaleY = 1f + 0.016f * press - 0.014f * overshoot
    return SettingsSwitchThumbPose(
        clampedProgress = clamped,
        centerFraction = bounded,
        lensLift = lift,
        thumbScaleX = thumbScaleX,
        thumbScaleY = thumbScaleY,
        trackScaleX = trackScaleX,
        trackScaleY = trackScaleY,
    )
}

/** Material's existing 52 x 32 geometry and palette, with an interruptible thumb spring.
 * A null callback leaves semantics to the containing settings row, just like Material Switch.
 */
@Composable
internal fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: SwitchColors = SwitchDefaults.colors(),
    interactionSource: MutableInteractionSource? = null,
    settingsStyle: Boolean = false,
    steadyThumb: Boolean = false,
    @Suppress("UNUSED_PARAMETER") onDragToggle: ((Boolean) -> Unit)? = null,
) {
    val parameters = LocalGlassConfiguration.current?.effective(GlassComponent.SWITCH)
    if (parameters != null || settingsStyle) {
        DemoGlassSwitch(checked, onCheckedChange, modifier, enabled, colors, interactionSource,
            parameters ?: appGlassConfiguration().effective(GlassComponent.SWITCH), settingsStyle, steadyThumb)
        return
    }
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val motion = LocalSongMotion.current
    val materialMode = LocalLiquidGlassMaterialMode.current
    val position = animateFloatAsState(if (checked) 1f else 0f,
        motion.control(visibilityThreshold = .0005f), label = "glassSwitchPosition")
    val contact = animateFloatAsState(if (pressed && enabled && motion.spatialMotionEnabled) 1f else 0f,
        motion.control(pressed, .001f), label = "glassSwitchContact")
    val input = if (onCheckedChange == null) Modifier else Modifier
        .minimumInteractiveComponentSize()
        .toggleable(checked, source, null, enabled, Role.Switch, onCheckedChange)
    Canvas(modifier.then(input).requiredSize(52.dp, 32.dp)) {
        val tint = position.value.coerceIn(0f, 1f)
        val track = lerp(if (enabled) colors.uncheckedTrackColor else colors.disabledUncheckedTrackColor,
            if (enabled) colors.checkedTrackColor else colors.disabledCheckedTrackColor, tint)
        val border = lerp(if (enabled) colors.uncheckedBorderColor else colors.disabledUncheckedBorderColor,
            if (enabled) colors.checkedBorderColor else colors.disabledCheckedBorderColor, tint)
        val thumb = lerp(if (enabled) colors.uncheckedThumbColor else colors.disabledUncheckedThumbColor,
            if (enabled) colors.checkedThumbColor else colors.disabledCheckedThumbColor, tint)
        drawRoundRect(track, cornerRadius = CornerRadius(16.dp.toPx()))
        val stroke = 2.dp.toPx()
        drawRoundRect(border, Offset(stroke / 2, stroke / 2),
            Size(size.width - stroke, size.height - stroke), CornerRadius(15.dp.toPx()), style = Stroke(stroke))
        if (focused) drawRoundRect(Color.White.copy(alpha = .55f), Offset(stroke / 2, stroke / 2),
            Size(size.width - stroke, size.height - stroke), CornerRadius(15.dp.toPx()), style = Stroke(stroke))
        val p = position.value
        val logicalCenter = (16f + 20f * p).dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - logicalCenter else logicalCenter
        val diameter = (16f + 8f * p.coerceIn(0f, 1f)).dp.toPx()
        // Contact stretches only the thumb; labels, track and hit target stay stable.
        val lift = contact.value.coerceIn(0f, 1.1f)
        val width = diameter + 2.dp.toPx() * lift
        val height = diameter - 1.dp.toPx() * lift
        drawRoundRect(thumb, Offset(x - width / 2, center.y - height / 2),
            Size(width, height), CornerRadius(height / 2))
        if (materialMode != null && materialMode != PlayerMenuMaterialMode.OFF) {
            // Reflect only inside the existing thumb; its palette, position and hit region
            // remain owned by the original switch. OFF/null has no additional drawing.
            val reflectionDepth = minOf(2.dp.toPx(), height * .14f)
            val reflectionFraction = reflectionDepth / height
            val top = center.y - height / 2
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = .10f + .045f * lift),
                    reflectionFraction to Color.Transparent,
                    (1f - reflectionFraction) to Color.Transparent,
                    1f to Color.White.copy(alpha = .075f + .025f * lift),
                    startY = top,
                    endY = top + height,
                ),
                topLeft = Offset(x - width / 2, top),
                size = Size(width, height),
                cornerRadius = CornerRadius(height / 2),
            )
        }
    }
}

@Composable
private fun DemoGlassSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier,
    enabled: Boolean, colors: SwitchColors, interactionSource: MutableInteractionSource?,
    parameters: GlassParameters, settingsStyle: Boolean, steadyThumb: Boolean) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val motion = LocalSongMotion.current
    val density = LocalDensity.current
    val p = remember(parameters, settingsStyle) {
        if (settingsStyle) parameters.copy(
            springResponseSeconds = parameters.springResponseSeconds.coerceAtMost(.32f),
            springBounce = parameters.springBounce.coerceIn(.18f, .30f),
            cornerRadiusDp = 12f,
        ) else parameters
    }
    val position = remember { Animatable(if (checked) 1f else 0f) }
    var positionVelocity by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(checked, p.springResponseSeconds, p.springBounce, motion) {
        if (!motion.animationsEnabled) {
            position.snapTo(if (checked) 1f else 0f)
            positionVelocity = 0f
        } else {
            // A checkbox reversal or rate change starts with the last drawn velocity, which
            // Animatable otherwise clears when the preceding LaunchedEffect is cancelled.
            position.animateTo(if (checked) 1f else 0f, demoGlassSpringSpec(p, true,
                animationSpeed = motion.normalizedAnimationSpeed), initialVelocity = positionVelocity) {
                positionVelocity = velocity
            }
            positionVelocity = 0f
        }
    }
    val touchLift = rememberDemoControlEnvelope(pressed && enabled, p)
    val contact = animateFloatAsState(if (pressed && enabled) 1f else 0f,
        demoGlassSpringSpec(p, motion.animationsEnabled, release = !pressed || !enabled,
            animationSpeed = motion.normalizedAnimationSpeed),
        label = "switchGlassPress")
    val input = if (onCheckedChange == null) Modifier else Modifier.minimumInteractiveComponentSize()
        .toggleable(checked, source, null, enabled, Role.Switch, onCheckedChange)
    val progress = position.value.coerceIn(0f, 1f)
    val trackWidth = if (settingsStyle) 50f else 52f
    val trackHeight = if (settingsStyle) 29f else 32f
    val thumbWidth = if (settingsStyle) 23f else 16f + 8f * progress
    val thumbHeight = if (settingsStyle) 21f else thumbWidth
    val slide = if (settingsStyle) 21f else 20f
    val moving = if (settingsStyle && motion.spatialMotionEnabled && enabled)
        (abs(positionVelocity) / 10f).coerceAtMost(.72f) else 0f
    val lift = maxOf(touchLift, moving)
    val pressScale = if (motion.spatialMotionEnabled)
        1f + demoGlassPressGrowth(p, thumbWidth, thumbHeight) * contact.value.coerceAtLeast(0f) else 1f
    val stretch = if (motion.spatialMotionEnabled) (abs(position.velocity * slide) * p.velocityStretch)
        .coerceAtMost(p.maxVelocityStretch) * lift else 0f
    val width = thumbWidth * pressScale * (1f + stretch)
    val height = (thumbHeight * pressScale / sqrt(1f + stretch)).coerceAtMost(trackHeight - 2f)
    val direction = LocalLayoutDirection.current
    val logicalX = (trackWidth - slide) / 2f + slide * (if (steadyThumb) progress else position.value)
    val steadyHighlightBrush = remember(density, thumbHeight) {
        val hPx = with(density) { thumbHeight.dp.toPx() }.coerceAtLeast(1f)
        Brush.verticalGradient(listOf(Color.White.copy(alpha = .18f), Color.Transparent), startY = 0f, endY = hPx)
    }
    CompositionLocalProvider(LocalGlassComponent provides GlassComponent.SWITCH) {
        Box(modifier.then(input).requiredSize(trackWidth.dp, trackHeight.dp)) {
            Canvas(Modifier.matchParentSize()) {
                val track = lerp(if (enabled) colors.uncheckedTrackColor else colors.disabledUncheckedTrackColor,
                    if (enabled) colors.checkedTrackColor else colors.disabledCheckedTrackColor, progress)
                val border = lerp(if (enabled) colors.uncheckedBorderColor else colors.disabledUncheckedBorderColor,
                    if (enabled) colors.checkedBorderColor else colors.disabledCheckedBorderColor, progress)
                val thumb = lerp(if (enabled) colors.uncheckedThumbColor else colors.disabledUncheckedThumbColor,
                    if (enabled) colors.checkedThumbColor else colors.disabledCheckedThumbColor, progress)
                drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2f))
                val stroke = (if (settingsStyle) 1.dp else 2.dp).toPx()
                val rim = if (settingsStyle) border.copy(alpha = border.alpha * .60f) else border
                val inset = Offset(stroke / 2, stroke / 2)
                val inside = Size(size.width - stroke, size.height - stroke)
                val innerCorner = CornerRadius(inside.height / 2f)
                drawRoundRect(rim, inset, inside, innerCorner, style = Stroke(stroke))
                val physicalX = if (direction == LayoutDirection.Rtl) trackWidth - logicalX else logicalX
                val baseWidth = (if (settingsStyle) width else thumbWidth).dp.toPx()
                val baseHeight = (if (settingsStyle) height else thumbHeight).dp.toPx()
                val thumbTopLeft = Offset(physicalX.dp.toPx() - baseWidth / 2f, center.y - baseHeight / 2f)
                val thumbSize = Size(baseWidth, baseHeight)
                val thumbCorner = CornerRadius(baseHeight / 2f)
                val thumbFill = if (steadyThumb) thumb else
                    thumb.copy(alpha = thumb.alpha * (1f - lift * if (settingsStyle) .72f else 1f))
                drawRoundRect(thumbFill, thumbTopLeft, thumbSize, thumbCorner)
                if (steadyThumb && lift > .001f) {
                    translate(thumbTopLeft.x, thumbTopLeft.y) {
                        drawRoundRect(
                            steadyHighlightBrush,
                            Offset.Zero, thumbSize, thumbCorner,
                            alpha = lift,
                        )
                    }
                }
                val transitionAmount = 4f * progress * (1f - progress)
                if (steadyThumb && transitionAmount > .001f) {
                    // The knob and track pass through similar tones at the midpoint.
                    val edge = .9.dp.toPx()
                    val edgeInset = Offset(edge / 2f, edge / 2f)
                    drawRoundRect(
                        Color.Black.copy(alpha = .52f * transitionAmount),
                        thumbTopLeft + edgeInset,
                        Size(thumbSize.width - edge, thumbSize.height - edge),
                        CornerRadius((thumbCorner.x - edge / 2f).coerceAtLeast(0f)),
                        style = Stroke(edge),
                    )
                }
                if (focused) drawRoundRect(Color.White.copy(alpha = .55f), Offset(stroke / 2, stroke / 2),
                    inside, innerCorner, style = Stroke(stroke))
            }
            if (!steadyThumb) {
                val shape = rememberDemoGlassShape(p.cornerRadiusDp, p.cornerSmoothing)
                Box(Modifier.align(Alignment.CenterStart).offset {
                    IntOffset(with(density) { ((logicalX - width / 2f).dp).toPx().toInt() }, 0)
                }.width(width.dp).height(height.dp).demoLiquidGlass(shape, p.copy(opacity = p.opacity * lift))
                    .drawWithCache {
                        val radius = size.maxDimension.coerceAtLeast(1f)
                        val glowBrush = Brush.radialGradient(
                            listOf(Color.White, Color.Transparent),
                            center = Offset(size.width * .5f, size.height * .5f),
                            radius = radius,
                        )
                        onDrawWithContent {
                            drawContent()
                            val glow = (.14f * p.glowIntensity * lift * p.opacity).coerceIn(0f, 1f)
                            if (glow > .001f) drawRect(glowBrush, alpha = glow)
                        }
                    })
            }
        }
    }
}
