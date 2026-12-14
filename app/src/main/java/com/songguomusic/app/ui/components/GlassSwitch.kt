package com.songguomusic.app.ui.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.chrome.ChromeMaterialRole
import com.songguomusic.app.ui.components.chrome.ChromeReadySource
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.SongChromeQuality
import com.songguomusic.app.ui.components.chrome.chromeReferenceGlass
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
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
import com.songguomusic.app.ui.screens.settings.LocalSettingsCardBackdrop
import kotlin.math.abs
import kotlin.math.roundToInt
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
    onDragToggle: ((Boolean) -> Unit)? = null,
) {
    if (settingsStyle) {
        SettingsLiquidGlassSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            onDragToggle = onDragToggle,
            modifier = modifier,
            enabled = enabled,
            interactionSource = interactionSource,
        )
        return
    }
    val parameters = LocalGlassConfiguration.current?.effective(GlassComponent.SWITCH)
    if (parameters != null) {
        DemoGlassSwitch(checked, onCheckedChange, modifier, enabled, colors, interactionSource,
            parameters, false, steadyThumb)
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

private val SwitchTrackOffBase = Color(0x4710141C)
private val SwitchTrackOnTop = Color(0xDE1FAE60)
private val SwitchTrackOnMid = Color(0xEE34D87B)
private val SwitchTrackOnBottom = Color(0xE857EA96)
private val SwitchTrackOnGlow = Color(0xFFA8FFD0)
private val SwitchPearlTop = Color(0xFFFFFFFF)
private val SwitchPearlMid = Color(0xFFF7F2E9)
private val SwitchPearlBottom = Color(0xFFE4DCD1)

/**
 * Unified Q-bounce Liquid Glass switch for Settings (Listening Archive, Playback, Plugins, Lyrics).
 * At rest it renders a sculpted 3D pearl-glass droplet over a recessed translucent glass trough with
 * zero nested Backdrop blur passes; while pressed, dragged, or bouncing it inflates with jelly
 * squash-and-stretch and turns into a crystal-clear optical refracting glass lens.
 */
@Composable
private fun SettingsLiquidGlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    onDragToggle: ((Boolean) -> Unit)?,
    modifier: Modifier,
    enabled: Boolean,
    interactionSource: MutableInteractionSource?,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val motion = LocalSongMotion.current
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val backdrop = LocalSettingsCardBackdrop.current
        ?: LocalGlassBackgroundBackdrop.current
        ?: LocalCoverBackdrop.current
    val fallbackGlassParams = remember {
        appGlassConfiguration().effective(GlassComponent.SWITCH).copy(cornerRadiusDp = 12f)
    }

    val trackWidthDp = 56f
    val trackHeightDp = 30f
    val thumbWidthDp = 30f
    val thumbHeightDp = 22f
    val insetDp = 4f
    val slideDp = trackWidthDp - thumbWidthDp - insetDp * 2f // 18dp travel
    val slidePx = with(density) { slideDp.dp.toPx() }.coerceAtLeast(1f)

    val position = remember { Animatable(if (checked) 1f else 0f, visibilityThreshold = 0.0005f) }
    var positionVelocity by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var dragProgress by remember { mutableFloatStateOf(if (checked) 1f else 0f) }
    var dragVelocity by remember { mutableFloatStateOf(0f) }
    var rawDrag by remember { mutableFloatStateOf(if (checked) 1f else 0f) }
    var pendingSnapPosition by remember { mutableFloatStateOf(Float.NaN) }
    var syncToken by remember { mutableStateOf(0) }

    val currentChecked by rememberUpdatedState(checked)
    val currentOnChecked by rememberUpdatedState(onCheckedChange)
    val currentOnDragToggle by rememberUpdatedState(onDragToggle)

    LaunchedEffect(checked, dragging, motion, syncToken) {
        if (dragging) return@LaunchedEffect
        if (!pendingSnapPosition.isNaN()) {
            position.snapTo(pendingSnapPosition)
            pendingSnapPosition = Float.NaN
        }
        val target = if (checked) 1f else 0f
        if (!motion.animationsEnabled) {
            position.snapTo(target)
            positionVelocity = 0f
        } else {
            val initialV = positionVelocity
            position.animateTo(
                targetValue = target,
                animationSpec = motion.spatialSpring(
                    dampingRatio = 0.56f,
                    stiffness = 460f,
                    visibilityThreshold = 0.0005f,
                ),
                initialVelocity = initialV,
            ) {
                positionVelocity = velocity
            }
            positionVelocity = 0f
        }
    }

    val contactActive = (pressed || dragging) && enabled
    val pressProgress by animateFloatAsState(
        targetValue = if (contactActive) 1f else 0f,
        animationSpec = if (contactActive) {
            motion.spatialSpring(dampingRatio = 0.58f, stiffness = 620f, visibilityThreshold = 0.001f)
        } else {
            motion.spatialSpring(dampingRatio = 0.54f, stiffness = 460f, visibilityThreshold = 0.001f)
        },
        label = "settingsGlassSwitchPress",
    )

    val livePosition = if (dragging) dragProgress else position.value
    val liveVelocity = if (dragging) dragVelocity else positionVelocity
    val lensTarget = if (contactActive || (enabled && motion.spatialMotionEnabled && (abs(livePosition - (if (checked) 1f else 0f)) > 0.09f || abs(liveVelocity) > 2.2f))) {
        1f
    } else {
        0f
    }
    val smoothLensLift by animateFloatAsState(
        targetValue = lensTarget,
        animationSpec = if (lensTarget > 0.5f) {
            motion.spatialSpring(dampingRatio = 0.92f, stiffness = 780f, visibilityThreshold = 0.002f)
        } else {
            motion.spatialSpring(dampingRatio = 1.0f, stiffness = 320f, visibilityThreshold = 0.002f)
        },
        label = "settingsGlassSwitchLens",
    )

    val rawPose = computeSettingsSwitchThumbPose(
        position = livePosition,
        velocity = liveVelocity,
        pressProgress = pressProgress,
        spatialMotionEnabled = motion.spatialMotionEnabled,
        enabled = enabled,
    )
    val pose = rawPose.copy(
        lensLift = if (motion.spatialMotionEnabled && enabled) smoothLensLift.coerceIn(0f, 1f) else 0f,
    )
    val lensActive by remember {
        derivedStateOf {
            motion.spatialMotionEnabled && enabled && smoothLensLift > 0.008f
        }
    }

    val toggleModifier = if (onCheckedChange == null) {
        Modifier
    } else {
        Modifier
            .minimumInteractiveComponentSize()
            .toggleable(
                value = checked,
                interactionSource = source,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCheckedChange(next)
                },
            )
    }

    val dragModifier = if (!enabled || (onCheckedChange == null && onDragToggle == null)) {
        Modifier
    } else {
        Modifier.pointerInput(enabled, isLtr, slidePx) {
            detectHorizontalDragGestures(
                onDragStart = {
                    val start = position.value.coerceIn(0f, 1f)
                    rawDrag = start
                    dragProgress = start
                    dragVelocity = 0f
                    dragging = true
                },
                onHorizontalDrag = { change, dragAmount ->
                    change.consume()
                    val delta = (if (isLtr) dragAmount else -dragAmount) / slidePx
                    rawDrag = (rawDrag + delta).coerceIn(-0.45f, 1.45f)
                    dragProgress = rubberBandSwitchDrag(rawDrag)
                    dragVelocity = (delta * 45f).coerceIn(-14f, 14f)
                },
                onDragEnd = {
                    val startChecked = currentChecked
                    val targetChecked = when {
                        abs(dragVelocity) > 2.4f -> dragVelocity > 0f
                        else -> rawDrag >= 0.5f
                    }
                    val releasePos = dragProgress
                    val releaseVel = dragVelocity * 0.65f
                    pendingSnapPosition = releasePos
                    dragging = false
                    dragVelocity = 0f
                    positionVelocity = releaseVel
                    syncToken++
                    if (targetChecked != startChecked) {
                        val dragHandler = currentOnDragToggle
                        if (dragHandler != null) {
                            dragHandler(targetChecked)
                        } else {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnChecked?.invoke(targetChecked)
                        }
                    }
                },
                onDragCancel = {
                    pendingSnapPosition = dragProgress
                    dragging = false
                    dragVelocity = 0f
                    syncToken++
                },
            )
        }
    }

    val logicalThumbLeftDp = insetDp + slideDp * pose.centerFraction
    val physicalThumbLeftDp = if (isLtr) logicalThumbLeftDp else trackWidthDp - thumbWidthDp - logicalThumbLeftDp
    val disabledAlpha = if (enabled) 1f else 0.44f

    CompositionLocalProvider(LocalGlassComponent provides GlassComponent.SWITCH) {
        Box(
            modifier = modifier
                .then(toggleModifier)
                .then(dragModifier)
                .requiredSize(trackWidthDp.dp, trackHeightDp.dp)
                .graphicsLayer { alpha = disabledAlpha },
        ) {
            // Layer 1: Recessed translucent liquid glass capsule track with luminous emerald fill & travelling caustic.
            Canvas(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        scaleX = pose.trackScaleX
                        scaleY = pose.trackScaleY
                    },
            ) {
                val r = size.height / 2f
                val corner = CornerRadius(r, r)
                val progress = pose.clampedProgress
                val lift = pose.lensLift

                // Base smoked glass trough (OFF)
                drawRoundRect(color = SwitchTrackOffBase, cornerRadius = corner)
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.07f),
                        0.45f to Color.White.copy(alpha = 0.03f),
                        1f to Color.White.copy(alpha = 0.14f),
                    ),
                    cornerRadius = corner,
                )

                // Luminous liquid emerald glass fill (ON)
                if (progress > 0.001f) {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            0f to SwitchTrackOnTop,
                            0.52f to SwitchTrackOnMid,
                            1f to SwitchTrackOnBottom,
                        ),
                        cornerRadius = corner,
                        alpha = progress,
                    )
                }

                // Inner recessed top shadow & bottom caustic reflection for liquid depth
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.24f * (1f - 0.45f * progress)),
                        0.34f to Color.Transparent,
                        0.72f to Color.Transparent,
                        1f to lerp(Color.White, SwitchTrackOnGlow, progress).copy(alpha = 0.16f + 0.14f * progress),
                    ),
                    cornerRadius = corner,
                )

                // Live travelling under-caustic light right beneath the moving glass droplet
                val thumbCenterPx = (physicalThumbLeftDp + thumbWidthDp * 0.5f).dp.toPx()
                val causticRadius = size.height * (0.85f + 0.28f * lift)
                drawRoundRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            lerp(Color.White, SwitchTrackOnGlow, progress * 0.65f)
                                .copy(alpha = 0.12f + 0.18f * lift),
                            Color.Transparent,
                        ),
                        center = Offset(thumbCenterPx.coerceIn(0f, size.width), center.y),
                        radius = causticRadius,
                    ),
                    cornerRadius = corner,
                )

                // Directional dual-tone glass capsule rim
                val rimStroke = 1.dp.toPx()
                val rimInset = Offset(rimStroke / 2f, rimStroke / 2f)
                val rimSize = Size(size.width - rimStroke, size.height - rimStroke)
                val rimCorner = CornerRadius(rimSize.height / 2f)
                drawRoundRect(
                    brush = Brush.linearGradient(
                        0f to Color.White.copy(alpha = 0.40f + 0.20f * progress),
                        0.45f to Color.White.copy(alpha = 0.12f + 0.08f * progress),
                        1f to lerp(Color.White, SwitchTrackOnGlow, progress).copy(alpha = 0.28f + 0.18f * progress),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height),
                    ),
                    topLeft = rimInset,
                    size = rimSize,
                    cornerRadius = rimCorner,
                    style = Stroke(width = rimStroke),
                )

                if (focused) {
                    val focusStroke = 2.dp.toPx()
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.72f),
                        topLeft = Offset(focusStroke / 2f, focusStroke / 2f),
                        size = Size(size.width - focusStroke, size.height - focusStroke),
                        cornerRadius = CornerRadius((size.height - focusStroke) / 2f),
                        style = Stroke(width = focusStroke),
                    )
                }
            }

            // Layer 2: Sculpted Q-bounce liquid glass droplet thumb (pearl at rest -> clear refracting lens on touch/glide)
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset {
                        IntOffset(with(density) { physicalThumbLeftDp.dp.toPx() }.roundToInt(), 0)
                    }
                    .width(thumbWidthDp.dp)
                    .height(thumbHeightDp.dp)
                    .graphicsLayer {
                        scaleX = pose.thumbScaleX
                        scaleY = pose.thumbScaleY
                    },
            ) {
                // Real optical lens glass ONLY while pressed/dragging/bouncing (zero idle GPU blur!)
                if (lensActive) {
                    SettingsSwitchActiveLensOverlay(
                        backdrop = backdrop,
                        lift = { pose.lensLift },
                        progress = { pose.clampedProgress },
                        reducedMotion = !motion.animationsEnabled,
                        fallbackParams = fallbackGlassParams,
                    )
                }

                Canvas(Modifier.fillMaxSize()) {
                    val lift = pose.lensLift
                    val progress = pose.clampedProgress
                    val r = size.height / 2f
                    val corner = CornerRadius(r, r)

                    // Soft floating contact shadow inside the trough (relaxes as droplet melts into clear glass)
                    val shadowAlpha = (1f - lift * 0.55f).coerceIn(0.35f, 1f)
                    drawRoundRect(
                        color = Color.Black.copy(alpha = 0.14f * shadowAlpha),
                        topLeft = Offset(0f, 1.5.dp.toPx()),
                        size = size,
                        cornerRadius = corner,
                    )
                    drawRoundRect(
                        color = Color.Black.copy(alpha = 0.12f * shadowAlpha),
                        topLeft = Offset(0f, 0.75.dp.toPx()),
                        size = size,
                        cornerRadius = corner,
                    )

                    // Sculpted Soft Liquid pearl core -> fades into crystal-clear liquid glass during lift
                    val pearlAlpha = (1f - lift * 0.80f).coerceIn(0.16f, 1f)
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            0f to SwitchPearlTop,
                            0.55f to SwitchPearlMid,
                            1f to SwitchPearlBottom,
                        ),
                        cornerRadius = corner,
                        alpha = pearlAlpha,
                    )

                    // Crystal-clear liquid glass lens internal tint + upper meniscus & lower bounce caustics
                    if (lift > 0.005f) {
                        val lensTint = lerp(Color.White, SwitchTrackOnGlow, progress * 0.45f)
                        drawRoundRect(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.24f * lift),
                                    lensTint.copy(alpha = 0.12f * lift),
                                    Color.Transparent,
                                ),
                                center = Offset(size.width * 0.5f, size.height * 0.34f),
                                radius = size.maxDimension * 0.72f,
                            ),
                            cornerRadius = corner,
                        )
                    }

                    // Upper dome specular sheen
                    val sheenInset = 1.2.dp.toPx()
                    val sheenHeight = size.height * 0.46f
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.60f + 0.32f * lift),
                            1f to Color.Transparent,
                            startY = sheenInset,
                            endY = sheenInset + sheenHeight,
                        ),
                        topLeft = Offset(sheenInset, sheenInset),
                        size = Size((size.width - sheenInset * 2f).coerceAtLeast(1f), sheenHeight),
                        cornerRadius = CornerRadius(sheenHeight / 2f),
                    )

                    // Crisp Fresnel refractive glass rim
                    val strokePx = (0.9.dp + 0.25.dp * lift).toPx()
                    val inset = Offset(strokePx / 2f, strokePx / 2f)
                    val rimSize = Size(size.width - strokePx, size.height - strokePx)
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.90f + 0.10f * lift),
                            0.48f to Color.White.copy(alpha = 0.24f + 0.16f * lift),
                            1f to lerp(Color.White, SwitchTrackOnGlow, progress * 0.40f)
                                .copy(alpha = 0.54f + 0.30f * lift),
                        ),
                        topLeft = inset,
                        size = rimSize,
                        cornerRadius = CornerRadius(rimSize.height / 2f),
                        style = Stroke(width = strokePx),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitchActiveLensOverlay(
    backdrop: CoverBackdrop?,
    lift: () -> Float,
    progress: () -> Float,
    reducedMotion: Boolean,
    fallbackParams: GlassParameters,
) {
    if (Build.VERSION.SDK_INT >= 31 && backdrop != null) {
        ProvideSongChromePlaybackMaterial(
            source = backdrop,
            dark = true,
            reducedMotion = reducedMotion,
        ) {
            val material = rememberSongChromeNavigationMaterial()
            if (material != null && material.quality != SongChromeQuality.Efficient) {
                var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { coords = it }
                        .drawWithContent {
                            val ready = material.source as? ChromeReadySource
                            if (coords?.isAttached == true && ready?.isReady(coords) != false) {
                                drawContent()
                            }
                        }
                        .graphicsLayer { alpha = (lift().coerceIn(0f, 1f) * 0.78f) }
                        .chromeReferenceGlass(
                            backdrop = material.source,
                            quality = material.quality,
                            dark = true,
                            shape = CircleShape,
                            role = ChromeMaterialRole.Lens,
                            thickness = { 0.85f + 0.90f * lift().coerceIn(0f, 1f) },
                            surfaceTint = {
                                val p = progress().coerceIn(0f, 1f)
                                val l = lift().coerceIn(0f, 1f)
                                lerp(
                                    Color.White.copy(alpha = 0.12f + 0.08f * l),
                                    SwitchTrackOnMid.copy(alpha = 0.24f + 0.10f * l),
                                    p * 0.72f,
                                )
                            },
                        ),
                )
            }
        }
    } else {
        val alphaVal = lift().coerceIn(0f, 1f)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .demoLiquidGlass(CircleShape, fallbackParams.copy(opacity = fallbackParams.opacity * alphaVal)),
        )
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
