/*
 * Fresh scoped adaptation of Glass Island Android demo 1.4.0, Apache-2.0.
 * See LICENSE-APACHE-2.0.txt and NOTICE.txt here. Only SONG chrome consumes this core.
 */
package com.songguomusic.app.ui.components.chrome

import com.songguomusic.app.diagnostics.RenderPipelineDiagnostics
import com.songguomusic.app.ui.components.BackdropBlurEffects

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.songguomusic.app.ui.components.AccountCardFusion
import com.songguomusic.app.ui.components.MenuBackdropAffine
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Lightweight Density carrier passing clip extent + apron into ChromeMappedSource. */
internal interface ChromeClippedBackdropScope : Density {
    val contentSize: Size
    val apronPadding: Float
}

/**
 * Optional zero-allocation cache contract implemented by live backdrop sources.
 * HWUI automatically invalidates an Offscreen consumer layer whenever a recorded child
 * RenderNode (e.g. a scrolled LazyColumn inside the same Window) dirties; re-recording
 * is only required when the recorded command graph itself (source layer, affine matrix,
 * buffer size, optical scale, or cross-window draw serial) changes.
 */
internal class ChromeBackdropRecordingState {
    var hasRecorded = false
    var sourceLayer: GraphicsLayer? = null
    var secondaryLayer: GraphicsLayer? = null
    var secondaryRevision = Long.MIN_VALUE
    var combinedRevision = Long.MIN_VALUE
    var recordedContentSignal = Long.MIN_VALUE
    var recordedSceneRevision = Long.MIN_VALUE
    var externalDraw = Long.MIN_VALUE
    var bufferWidth = 0
    var bufferHeight = 0
    var opticalScale = Float.NaN
    var m0 = 0; var m1 = 0; var m2 = 0; var m3 = 0; var m4 = 0; var m5 = 0
    var extraWeight = Float.NaN

    fun reset() {
        hasRecorded = false
        sourceLayer = null
        secondaryLayer = null
        secondaryRevision = Long.MIN_VALUE
        combinedRevision = Long.MIN_VALUE
        recordedContentSignal = Long.MIN_VALUE
        recordedSceneRevision = Long.MIN_VALUE
        externalDraw = Long.MIN_VALUE
        bufferWidth = 0
        bufferHeight = 0
        opticalScale = Float.NaN
        extraWeight = Float.NaN
    }

    fun matchesSingle(
        layer: GraphicsLayer,
        affine: MenuBackdropAffine,
        buffer: IntSize,
        scale: Float,
        external: Long,
        contentSignal: Long = 0L,
        sceneRev: Long = 0L,
        weight: Float = 0f,
        secondary: GraphicsLayer? = null,
        secRev: Long = 0L,
    ): Boolean {
        val b0 = affine.xx.toRawBits()
        val b1 = affine.xy.toRawBits()
        val b2 = affine.yx.toRawBits()
        val b3 = affine.yy.toRawBits()
        val b4 = affine.tx.toRawBits()
        val b5 = affine.ty.toRawBits()
        val hit = hasRecorded &&
            sourceLayer === layer &&
            secondaryLayer === secondary &&
            secondaryRevision == secRev &&
            recordedContentSignal == contentSignal &&
            recordedSceneRevision == sceneRev &&
            externalDraw == external &&
            bufferWidth == buffer.width &&
            bufferHeight == buffer.height &&
            opticalScale == scale &&
            extraWeight == weight &&
            m0 == b0 && m1 == b1 && m2 == b2 && m3 == b3 && m4 == b4 && m5 == b5
        if (!hit) {
            hasRecorded = true
            sourceLayer = layer
            secondaryLayer = secondary
            secondaryRevision = secRev
            recordedContentSignal = contentSignal
            recordedSceneRevision = sceneRev
            externalDraw = external
            bufferWidth = buffer.width
            bufferHeight = buffer.height
            opticalScale = scale
            extraWeight = weight
            m0 = b0; m1 = b1; m2 = b2; m3 = b3; m4 = b4; m5 = b5
        }
        return hit
    }
}

internal interface ChromeBackdropRecordingCache {
    /**
     * Checks whether the previously recorded Offscreen layer commands are still valid.
     * On a hit, implementations must still touch [sourceLayer] inside an empty clip for
     * Android display-list recovery and update any side-channel observations (such as scene
     * clock notifications). Returns true if the caller may reuse the cached Offscreen layer.
     */
    fun DrawScope.canReuseRecordedBackdrop(
        state: ChromeBackdropRecordingState,
        coordinates: LayoutCoordinates?,
        bufferSize: IntSize,
        opticalScale: Float,
        contentSize: Size,
        apronPadding: Float,
    ): Boolean
}

internal enum class ChromeMaterialRole { Navigation, Playback, Button, Lens, Popover }

private val Capsule: CornerBasedShape = RoundedCornerShape(percent = 50)

private data class OpticalRecipe(
    val diffusionDp: Float,
    val bevelDp: Float,
    val refractionDp: Float,
    val rimStrength: Float,
    val lightWash: Float,
    val darkWash: Float,
    val magnification: Float,
    val shadowRadiusDp: Float,
    val shadowOffsetDp: Float,
)

// Navigation, playback and standalone buttons occupy the same floating plane.
// Share the whole shell, not just the rim multiplier: different diffusion,
// refraction and tint made identical background colors look like other materials.
private val SharedShellOptics = OpticalRecipe(
    diffusionDp = 3.5f, bevelDp = 11f, refractionDp = 18f, rimStrength = 0.80f,
    lightWash = 0.035f, darkWash = 0.05f, magnification = 0.006f,
    shadowRadiusDp = 14f, shadowOffsetDp = 4f,
)
private val SelectionOptics = OpticalRecipe(
    diffusionDp = 0.45f, bevelDp = 7f, refractionDp = 5f, rimStrength = 0f,
    lightWash = 0.005f, darkWash = 0.012f, magnification = 0.022f,
    shadowRadiusDp = 8f, shadowOffsetDp = 2f,
)
// A menu is a local, thicker body of Regular glass. Its real diffusion is
// stronger than the shared navigation plane; whitening that plane cannot
// replace the scattering visible behind an expanded menu.
private val PopoverOptics = OpticalRecipe(
    diffusionDp = 8f, bevelDp = 12f, refractionDp = 18f, rimStrength = 0.90f,
    lightWash = 0.07f, darkWash = 0.08f, magnification = 0.01f,
    shadowRadiusDp = 18f, shadowOffsetDp = 4f,
)

/**
 * A clear, color-preserving optical layer over the real recorded [backdrop].
 * The caller records scrolling content separately and draws foreground above
 * this modifier. Text/icons do not pass through the blur or refraction shader.
 *
 * [thickness] is observed only in effect/draw callbacks: 0 removes diffusion,
 * refraction and rim, 1 is the resting material, and 1.2–1.8 visibly deepens the
 * edge during touch/drag. Keep position, scale and visibility on the owner.
 * [ChromeMaterialRole.Lens] is the especially clear, magnifying selected control.
 * [opticalSize] optionally keeps the exact live surface dimensions separate
 * from a larger reusable allocation. The caller must clip to that live outline.
 * The three outer controls share one fixed diffusion kernel and optical recipe;
 * refraction, rim, magnification and tint still respond to [thickness]. This also
 * preserves the player's reusable allocation path without special visual tuning.
 *
 * API 33+ uses one blur and one cached optical shader. Adaptive small surfaces
 * use a common low-frequency footprint (9 samples, 15 in High); fixed-appearance
 * menus skip that analysis. High adds two channel samples near the curved edge
 * for dispersion and uses a clearer blur. The restrained range protection
 * cannot guarantee text contrast over arbitrary artwork.
 *
 * API 31–32 retains true backdrop blur, a single contact outline and highlight,
 * without claiming refraction/dispersion. Efficient draws a neutral surface and performs
 * no backdrop capture or filter for this control. This is an Android optical
 * approximation, not Apple's private Liquid Glass implementation.
 */
internal fun Modifier.chromeReferenceGlass(
    backdrop: Backdrop,
    quality: SongChromeQuality,
    dark: Boolean,
    shape: CornerBasedShape = Capsule,
    role: ChromeMaterialRole = ChromeMaterialRole.Navigation,
    thickness: () -> Float = { 1f },
    opticalSize: (() -> Size)? = null,
    opticalShape: (() -> CornerBasedShape)? = null,
    renderEdges: Boolean = true,
    morphProgress: (() -> Float)? = null,
    appearancePolicy: ChromeAppearancePolicy = if (role == ChromeMaterialRole.Popover)
        ChromeAppearancePolicy.FixedAppearance else ChromeAppearancePolicy.AdaptiveChrome,
    adaptiveAppearance: ChromeAppearance? = null,
    protectForeground: Boolean = true,
    surfaceTint: () -> Color = { Color.Transparent },
    surfaceShape: Shape? = null,
    fusion: (() -> SongChromeControlFusionGeometry)? = null,
    accountFusion: (() -> AccountCardFusion?)? = null,
    opticalOffset: (() -> Offset)? = null,
    rimSoftening: (() -> Float)? = null,
    detailDiffusionProgress: (() -> Float)? = null,
    refractionScale: Float = 1f,
    refractionScaleAtPose: (() -> Float)? = null,
): Modifier {
    val materialShape = {
        accountFusion?.invoke()?.let { AccountCardMaterialShape(it, opticalOffset?.invoke() ?: Offset.Zero) }
            ?: fusion?.invoke()?.let(::SongChromeControlFusionShape)
            ?: surfaceShape ?: shape
    }
    if (quality == SongChromeQuality.Efficient) {
        val fill = if (dark) Color(0xFF282828) else Color(0xFFF4F4F4)
        return if (fusion == null && accountFusion == null) background(fill, surfaceShape ?: shape) else graphicsLayer {
            this.shape = materialShape()
            clip = true
        }.background(fill)
    }

    val diagnosticDraw = when (role) {
        ChromeMaterialRole.Navigation -> RenderPipelineDiagnostics.Role.CHROME_NAV_DRAW
        ChromeMaterialRole.Playback -> RenderPipelineDiagnostics.Role.CHROME_PLAYBACK_DRAW
        ChromeMaterialRole.Button -> RenderPipelineDiagnostics.Role.CHROME_BUTTON_DRAW
        ChromeMaterialRole.Lens -> RenderPipelineDiagnostics.Role.CHROME_LENS_DRAW
        ChromeMaterialRole.Popover -> RenderPipelineDiagnostics.Role.CHROME_POPOVER_DRAW
    }
    val diagnosticSample = when (role) {
        ChromeMaterialRole.Navigation -> RenderPipelineDiagnostics.Role.CHROME_NAV_SAMPLE
        ChromeMaterialRole.Playback -> RenderPipelineDiagnostics.Role.CHROME_PLAYBACK_SAMPLE
        ChromeMaterialRole.Button -> RenderPipelineDiagnostics.Role.CHROME_BUTTON_SAMPLE
        ChromeMaterialRole.Lens -> RenderPipelineDiagnostics.Role.CHROME_LENS_SAMPLE
        ChromeMaterialRole.Popover -> RenderPipelineDiagnostics.Role.CHROME_POPOVER_SAMPLE
    }
    val diagnosticEffects = when (role) {
        ChromeMaterialRole.Navigation -> RenderPipelineDiagnostics.Role.CHROME_NAV_EFFECTS
        ChromeMaterialRole.Playback -> RenderPipelineDiagnostics.Role.CHROME_PLAYBACK_EFFECTS
        ChromeMaterialRole.Button -> RenderPipelineDiagnostics.Role.CHROME_BUTTON_EFFECTS
        ChromeMaterialRole.Lens -> RenderPipelineDiagnostics.Role.CHROME_LENS_EFFECTS
        ChromeMaterialRole.Popover -> RenderPipelineDiagnostics.Role.CHROME_POPOVER_EFFECTS
    }
    val optics = when (role) {
        ChromeMaterialRole.Lens -> SelectionOptics
        ChromeMaterialRole.Popover -> PopoverOptics
        else -> SharedShellOptics
    }
    val high = quality == SongChromeQuality.High
    val supportsOptics = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    if (supportsOptics) {
        return then(
            ChromeReferenceGlassElement(
                backdrop = backdrop,
                quality = quality,
                dark = dark,
                shape = shape,
                role = role,
                thickness = thickness,
                opticalSize = opticalSize,
                opticalShape = opticalShape,
                renderEdges = renderEdges,
                morphProgress = morphProgress,
                appearancePolicy = appearancePolicy,
                adaptiveAppearance = adaptiveAppearance,
                protectForeground = protectForeground,
                surfaceTint = surfaceTint,
                surfaceShape = surfaceShape,
                fusion = fusion,
                accountFusion = accountFusion,
                opticalOffset = opticalOffset,
                rimSoftening = rimSoftening,
                detailDiffusionProgress = detailDiffusionProgress,
                refractionScale = refractionScale,
                refractionScaleAtPose = refractionScaleAtPose,
            ),
        )
    }
    val effectCache: ChromeReferenceEffectCache? = null
    val needsFallbackHighlight = !supportsOptics && renderEdges && role != ChromeMaterialRole.Lens && opticalShape == null
    val fallbackHighlight = if (needsFallbackHighlight) {
        Highlight(
            width = 1.2.dp,
            blurRadius = 0.65.dp,
            style = HighlightStyle.Ambient(intensity = if (dark) 0.48f else 0.40f),
        )
    } else null

    return drawBackdrop(
        backdrop = backdrop,
        shape = materialShape,
        effects = {
            RenderPipelineDiagnostics.section(diagnosticEffects) {
                val weight = thickness().coerceIn(0f, 1.8f)
                val morph = morphProgress?.invoke()?.coerceIn(0f, 1f)
                val fieldWeight = morph?.let(::chromePopoverOpticalThickness) ?: weight
                // A shared stable shell kernel keeps press feedback optical rather
                // than turning buttons into a heavier frost, and permits RT reuse.
                val diffusionWeight = if (supportsOptics && role != ChromeMaterialRole.Lens) {
                    if (weight == 0f) 0f else 1f
                } else weight
                val detailDiffusion = detailDiffusionProgress?.invoke()?.let {
                    // Reuse a small set of single-pass blur graphs as a button
                    // becomes a reading surface. Transmitted color stays intact.
                    (chromeSmoothPhase(it, .15f, .88f) * 9f).roundToInt() * .5f
                } ?: 0f
                val blurRadius = ((optics.diffusionDp + detailDiffusion) * diffusionWeight *
                    if (high) 0.70f else 1f).dp.toPx()
                val sharedBlur = if (Build.VERSION.SDK_INT >= 31 && renderEffect == null)
                    BackdropBlurEffects.effect(blurRadius) else null
                if (sharedBlur != null) renderEffect = sharedBlur else blur(blurRadius)
                val surfaceSize = opticalSize?.invoke() ?: size
                val liveShape = opticalShape?.invoke() ?: shape
                if (supportsOptics && surfaceSize.width > 0f && surfaceSize.height > 0f) {
                    val maxRadius = surfaceSize.minDimension / 2f
                    val physicalCorners = liveShape is AbsoluteRoundedCornerShape ||
                        layoutDirection == LayoutDirection.Ltr
                    val topLeft = (if (physicalCorners) liveShape.topStart else liveShape.topEnd)
                        .toPx(surfaceSize, this).coerceIn(0f, maxRadius)
                    val topRight = (if (physicalCorners) liveShape.topEnd else liveShape.topStart)
                        .toPx(surfaceSize, this).coerceIn(0f, maxRadius)
                    val bottomRight = (if (physicalCorners) liveShape.bottomEnd else liveShape.bottomStart)
                        .toPx(surfaceSize, this).coerceIn(0f, maxRadius)
                    val bottomLeft = (if (physicalCorners) liveShape.bottomStart else liveShape.bottomEnd)
                        .toPx(surfaceSize, this).coerceIn(0f, maxRadius)
                    val inset = padding
                    // The foreground-bearing selection has a much smaller optical
                    // excursion: a thick rim must not sample across the symbol and
                    // fold another copy of it onto the opposite edge under pressure.
                    val refractionPx = (optics.refractionDp * fieldWeight *
                        (refractionScaleAtPose?.invoke() ?: refractionScale)).dp.toPx()
                        .coerceAtMost(if (role == ChromeMaterialRole.Lens) maxRadius * .16f
                            else surfaceSize.minDimension * .84f)
                    val union = fusion?.invoke()
                    val fusionEnabled = union != null
                    val fusionAx = union?.settingsCenterX ?: 0f
                    val fusionAy = union?.settingsCenterY ?: 0f
                    val fusionAr = union?.settingsRadius ?: 0f
                    val fusionBx = union?.accountCenterX ?: 0f
                    val fusionBy = union?.accountCenterY ?: 0f
                    val fusionBr = union?.accountRadius ?: 0f
                    val fusionSmooth = union?.smoothness ?: 0f
                    val account = accountFusion?.invoke()
                    val body = account?.materialBody
                    val accountFusionEnabled = account != null
                    val accountBoxX = body?.center?.x ?: 0f
                    val accountBoxY = body?.center?.y ?: 0f
                    val accountBoxHalfW = (body?.width ?: 0f) * .5f
                    val accountBoxHalfH = (body?.height ?: 0f) * .5f
                    val accountCornerRadius = account?.materialCornerRadius ?: 0f
                    val accountCircleX = account?.sourceCenter?.x ?: 0f
                    val accountCircleY = account?.sourceCenter?.y ?: 0f
                    val accountCircleR = account?.materialSourceRadius ?: 0f
                    val accountSmooth = account?.smoothness ?: 0f
                    val offset = opticalOffset?.invoke() ?: Offset.Zero
                    val originX = inset + offset.x
                    val originY = inset + offset.y
                    val bevelPx = ((morph?.let(::chromePopoverOpticalBevelDp) ?: optics.bevelDp) * fieldWeight)
                        .dp.toPx().coerceAtMost(maxRadius * 0.96f)
                    val soften = rimSoftening?.invoke()?.coerceIn(0f, 1f) ?: 0f
                    // A moving fused edge crosses bright artwork and icons. Keep its
                    // frosted sample in place as the recorded button changes shape.
                    val travelRefraction = if (account == null) 1f else 1f - .82f * soften
                    val fieldRefractionPx = refractionPx * travelRefraction
                    val rimWidthX = (0.7f + 0.50f * soften).dp.toPx()
                    val rimWidthY = 2.8.dp.toPx()
                    // Soften the constant ring, directional highlight and contact shadow
                    // together while leaving the transmitted image on the same optical field.
                    val rimLightX = 1f - .80f * soften
                    val rimLightY = 1f - .68f * soften
                    val rimLightZ = 1f - .67f * soften
                    // One shared outer edge for navigation, playback and search.
                    // A recording used by the selection lens excludes that edge
                    // so resampling cannot create a second concentric contour.
                    val rimStrengthVal = if (renderEdges) optics.rimStrength * weight * if (high) 1.1f else 1f else 0f
                    val magnificationVal = (morph?.let(::chromePopoverOpticalMagnification) ?: optics.magnification) *
                        fieldWeight * travelRefraction
                    val bulgeVal = (morph?.let(::chromePopoverOpticalBulge) ?: 0f) * travelRefraction
                    val dispersionVal = if (high) 0.075f * travelRefraction else 0f
                    val fixedAppearance = appearancePolicy == ChromeAppearancePolicy.FixedAppearance
                    val washLight = optics.lightWash * weight
                    val washDark = optics.darkWash * weight
                    val adaptationVal = (if (role == ChromeMaterialRole.Lens) 0.02f else 0.06f) * weight
                    val protectFg = role != ChromeMaterialRole.Lens && protectForeground
                    val commonState = adaptiveAppearance?.stateShaderSnapshot
                    val stateGeneration = adaptiveAppearance?.stateGeneration ?: 0L
                    val stateRowVal = adaptiveAppearance?.stateRow?.toFloat() ?: 0f
                    val protEdgeX = .7.dp.toPx()
                    val protEdgeY = 3.dp.toPx()
                    val baseEffect = renderEffect
                    val cached = effectCache?.match(
                        baseEffect = baseEffect,
                        blurRadius = blurRadius,
                        width = surfaceSize.width,
                        height = surfaceSize.height,
                        originX = originX,
                        originY = originY,
                        topLeft = topLeft,
                        topRight = topRight,
                        bottomRight = bottomRight,
                        bottomLeft = bottomLeft,
                        bevelPx = bevelPx,
                        refractionPx = fieldRefractionPx,
                        rimWidthX = rimWidthX,
                        rimWidthY = rimWidthY,
                        rimLightX = rimLightX,
                        rimLightY = rimLightY,
                        rimLightZ = rimLightZ,
                        rimStrength = rimStrengthVal,
                        magnification = magnificationVal,
                        bulge = bulgeVal,
                        dispersion = dispersionVal,
                        dark = dark,
                        fixedAppearance = fixedAppearance,
                        high = high,
                        washLight = washLight,
                        washDark = washDark,
                        adaptation = adaptationVal,
                        protectFg = protectFg,
                        appearanceState = commonState,
                        stateGeneration = stateGeneration,
                        stateRow = stateRowVal,
                        protEdgeX = protEdgeX,
                        protEdgeY = protEdgeY,
                        fusionEnabled = fusionEnabled,
                        fusionAx = fusionAx,
                        fusionAy = fusionAy,
                        fusionAr = fusionAr,
                        fusionBx = fusionBx,
                        fusionBy = fusionBy,
                        fusionBr = fusionBr,
                        fusionSmooth = fusionSmooth,
                        accountFusionEnabled = accountFusionEnabled,
                        accountBoxX = accountBoxX,
                        accountBoxY = accountBoxY,
                        accountBoxHalfW = accountBoxHalfW,
                        accountBoxHalfH = accountBoxHalfH,
                        accountCornerRadius = accountCornerRadius,
                        accountCircleX = accountCircleX,
                        accountCircleY = accountCircleY,
                        accountCircleR = accountCircleR,
                        accountSmooth = accountSmooth,
                    )
                    if (cached != null) {
                        renderEffect = cached
                    } else {
                        // Process-wide main-thread RuntimeShader avoids recompiling 200+ lines of AGSL
                        // on Frame 0 every time a menu, picker, sheet, account card, or route mounts.
                        val shader = SharedTransmittedOpticsShader.get()
                        shader.setFloatUniform("fieldFusionEnabled", if (fusionEnabled) 1f else 0f)
                        shader.setFloatUniform("fusionCircleA", fusionAx, fusionAy, fusionAr)
                        shader.setFloatUniform("fusionCircleB", fusionBx, fusionBy, fusionBr)
                        shader.setFloatUniform("fusionSmoothness", fusionSmooth)
                        shader.setFloatUniform("fieldAccountFusionEnabled", if (accountFusionEnabled) 1f else 0f)
                        shader.setFloatUniform("accountFusionBox", accountBoxX, accountBoxY, accountBoxHalfW, accountBoxHalfH)
                        shader.setFloatUniform("accountFusionCornerRadius", accountCornerRadius)
                        shader.setFloatUniform("accountFusionCircle", accountCircleX, accountCircleY, accountCircleR)
                        shader.setFloatUniform("accountFusionSmoothness", accountSmooth)
                        shader.setFloatUniform("fieldSize", surfaceSize.width, surfaceSize.height)
                        shader.setFloatUniform("origin", originX, originY)
                        shader.setFloatUniform("fieldRadii", topLeft, topRight, bottomRight, bottomLeft)
                        shader.setFloatUniform("fieldBevel", bevelPx)
                        shader.setFloatUniform("fieldRefraction", fieldRefractionPx)
                        shader.setFloatUniform("rimWidth", rimWidthX, rimWidthY)
                        shader.setFloatUniform("rimLighting", rimLightX, rimLightY, rimLightZ)
                        shader.setFloatUniform("rimStrength", rimStrengthVal)
                        shader.setFloatUniform("fieldMagnification", magnificationVal)
                        shader.setFloatUniform("fieldBulge", bulgeVal)
                        shader.setFloatUniform("dispersion", dispersionVal)
                        shader.setFloatUniform("appearance", if (dark) 1f else 0f)
                        shader.setFloatUniform("fixedAppearance", if (fixedAppearance) 1f else 0f)
                        shader.setFloatUniform("highSampling", if (high) 1f else 0f)
                        shader.setFloatUniform("wash", washLight, washDark)
                        shader.setFloatUniform("adaptation", adaptationVal)
                        shader.setFloatUniform("foregroundProtection", if (protectFg) 1f else 0f)
                        shader.setInputBuffer("appearanceState", commonState ?: EmptyAppearanceState.shader)
                        shader.setFloatUniform("hasAppearanceState", if (commonState != null) 1f else 0f)
                        shader.setFloatUniform("stateRow", stateRowVal)
                        shader.setFloatUniform("protectionEdge", protEdgeX, protEdgeY)
                        val shaderEffect = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
                        val current = baseEffect?.asAndroidRenderEffect()
                        val built = (if (current != null) {
                            android.graphics.RenderEffect.createChainEffect(shaderEffect, current)
                        } else shaderEffect).asComposeRenderEffect()
                        effectCache?.store(
                            built = built,
                            baseEffect = baseEffect,
                            blurRadius = blurRadius,
                            width = surfaceSize.width,
                            height = surfaceSize.height,
                            originX = originX,
                            originY = originY,
                            topLeft = topLeft,
                            topRight = topRight,
                            bottomRight = bottomRight,
                            bottomLeft = bottomLeft,
                            bevelPx = bevelPx,
                            refractionPx = fieldRefractionPx,
                            rimWidthX = rimWidthX,
                            rimWidthY = rimWidthY,
                            rimLightX = rimLightX,
                            rimLightY = rimLightY,
                            rimLightZ = rimLightZ,
                            rimStrength = rimStrengthVal,
                            magnification = magnificationVal,
                            bulge = bulgeVal,
                            dispersion = dispersionVal,
                            dark = dark,
                            fixedAppearance = fixedAppearance,
                            high = high,
                            washLight = washLight,
                            washDark = washDark,
                            adaptation = adaptationVal,
                            protectFg = protectFg,
                            appearanceState = commonState,
                            stateGeneration = stateGeneration,
                            stateRow = stateRowVal,
                            protEdgeX = protEdgeX,
                            protEdgeY = protEdgeY,
                            fusionEnabled = fusionEnabled,
                            fusionAx = fusionAx,
                            fusionAy = fusionAy,
                            fusionAr = fusionAr,
                            fusionBx = fusionBx,
                            fusionBy = fusionBy,
                            fusionBr = fusionBr,
                            fusionSmooth = fusionSmooth,
                            accountFusionEnabled = accountFusionEnabled,
                            accountBoxX = accountBoxX,
                            accountBoxY = accountBoxY,
                            accountBoxHalfW = accountBoxHalfW,
                            accountBoxHalfH = accountBoxHalfH,
                            accountCornerRadius = accountCornerRadius,
                            accountCircleX = accountCircleX,
                            accountCircleY = accountCircleY,
                            accountCircleR = accountCircleR,
                            accountSmooth = accountSmooth,
                        )
                        renderEffect = built
                    }
                }
            }
        },
        onDrawBackdrop = { sample ->
            // This is the source-command callback inside the library's recordLayer,
            // not GPU blur execution or a unique RenderNode identity.
            RenderPipelineDiagnostics.section(diagnosticSample, width = size.width.toInt(), height = size.height.toInt()) {
                sample()
            }
        },
        // Modern rim is part of the optical pass, behind sharp foreground.
        // Avoid a second highlight shader/offscreen layer on the modern path.
        highlight = fallbackHighlight?.let { hl ->
            { hl.copy(alpha = (thickness().coerceIn(0f, 1.8f) * .85f).coerceAtMost(1f)) }
        },
        // The player is already clipped by its exact live outline. Its outer
        // shadow was fully clipped/covered but still allocated a second layer.
        shadow = null, // This scoped chrome adds no outer shadow.
        onDrawSurface = {
            RenderPipelineDiagnostics.mark(diagnosticDraw, size.width.toInt(), size.height.toInt())
            val weight = thickness().coerceIn(0f, 1.8f)
            if (!supportsOptics) {
                val alpha = ((if (dark) 0.10f else 0.075f) * weight).coerceAtMost(0.16f)
                drawRect((if (dark) Color(0xFF171717) else Color.White).copy(alpha = alpha))
            }
            // Keep the same quiet surface density for all outer controls.
            // The selected body's explicit tint is applied afterwards, below
            // its separately recorded sharp symbols.
            if (role != ChromeMaterialRole.Lens && weight > 0f) {
                drawRect(if (dark) Color.White.copy(alpha = .010f) else Color.Black.copy(alpha = .035f))
            }
            val tint = surfaceTint()
            if (tint.alpha > 0f) drawRect(tint)
            if (!supportsOptics && renderEdges && role != ChromeMaterialRole.Lens && weight > 0f) {
                // One stroke at the actual contour, never an offset inner ring.
                drawOutline(
                    outline = (accountFusion?.invoke()?.let { AccountCardMaterialShape(it, opticalOffset?.invoke() ?: Offset.Zero) }
                        ?: fusion?.invoke()?.let(::SongChromeControlFusionShape)
                        ?: opticalShape?.invoke() ?: surfaceShape ?: shape)
                        .createOutline(opticalSize?.invoke() ?: size, layoutDirection, this),
                    color = if (dark) Color.White.copy(alpha = .16f) else Color.Black.copy(alpha = .12f),
                    style = Stroke(1.dp.toPx()),
                )
            }
        },
    )
}

private data class AccountCardMaterialShape(val fusion: AccountCardFusion, val offset: Offset) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        fusion.outline(offset)
}

/** Initialized once; scalar fallback only, never a pixel readback of content. */
private object EmptyAppearanceState {
    private val pixel = Bitmap.createBitmap(intArrayOf(android.graphics.Color.BLACK), 1, 1, Bitmap.Config.ARGB_8888)
    val shader = BitmapShader(pixel, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
}

// Rounded-rectangle geometry is evaluated from the current size and four corner
// radii. A capsule and a shape that changes during the player transition share
// this shader; content motion is sampled live in the surface's coordinates.
private const val AccountCardFusionFieldShader = """
uniform float fieldAccountFusionEnabled;
uniform float4 accountFusionBox;
uniform float accountFusionCornerRadius;
uniform float3 accountFusionCircle;
uniform float accountFusionSmoothness;

float4 chromeAccountFusionField(float2 point, out float2 lensCenter) {
    float2 bodyPoint = point - accountFusionBox.xy;
    float2 halfSize = accountFusionBox.zw;
    float radius = clamp(accountFusionCornerRadius, 0., min(halfSize.x, halfSize.y));
    float2 q = abs(bodyPoint) - halfSize + float2(radius);
    float2 outside = max(q, 0.);
    float outsideLength = length(outside);
    float boxDistance = outsideLength + min(max(q.x, q.y), 0.) - radius;
    float horizontal = step(q.y, q.x);
    float2 boxNormal = sign(bodyPoint) * (outsideLength > .001
        ? outside / outsideLength : float2(horizontal, 1. - horizontal));

    float2 discPoint = point - accountFusionCircle.xy;
    float discLength = length(discPoint);
    float discDistance = discLength - accountFusionCircle.z;
    float k = accountFusionSmoothness;
    float boxWeight = 1.;
    if (accountFusionCircle.z > 0.) {
        boxWeight = boxDistance < discDistance ? 1. : 0.;
        if (k > 0.) boxWeight = clamp(.5 + .5 * (discDistance - boxDistance) / k, 0., 1.);
    }
    // Differentiate the same polynomial smooth minimum as the CPU outline.
    // Its gradient is the weighted sum of the primitive gradients.
    float distance = mix(discDistance, boxDistance, boxWeight) - k * boxWeight * (1. - boxWeight);
    float2 discNormal = discPoint / max(discLength, .001);
    float2 gradient = mix(discNormal, boxNormal, boxWeight);
    float2 normal = gradient / max(length(gradient), .001);
    float depth = max(-distance, 0.);
    float edge = 1. - smoothstep(0., max(fieldBevel, .001), depth);
    lensCenter = mix(accountFusionCircle.xy, accountFusionBox.xy, boxWeight);
    return float4(depth, normal, 1. - sqrt(max(1. - edge * edge, .0001)));
}
"""

private const val TransmittedOpticsShader =
    ChromeOpticalFieldShader + ChromeControlFusionFieldShader + AccountCardFusionFieldShader + """
uniform shader content;
uniform float2 origin;
uniform float2 rimWidth;
uniform float rimStrength;
uniform float3 rimLighting;
uniform float dispersion;
uniform float appearance;
uniform float fixedAppearance;
uniform float highSampling;
uniform float2 wash;
uniform float adaptation;
uniform float foregroundProtection;
uniform shader appearanceState;
uniform float hasAppearanceState;
uniform float stateRow;
uniform float2 protectionEdge;
""" + ChromeAppearanceSamplingShader + """
float3 sceneColor(half4 transmitted) {
    float fallback = appearance > .5 ? .065 : .99;
    return transmitted.a > .001
        ? clamp(float3(transmitted.rgb) / float(transmitted.a), 0., 1.)
        : float3(fallback);
}

float3 transmittedColor(half4 transmitted, float sceneDark, float bridgeProtection, float rangePolarity, float bodyProtection, float sceneSpread) {
    float3 rgb = sceneColor(transmitted);
    float neutral = mix(.99, .065, sceneDark);
    float luminance = dot(rgb, float3(.2126, .7152, .0722));
    float lightNeed = 1. - smoothstep(.08, .40, luminance);
    float darkNeed = smoothstep(.55, .95, luminance);
    float localNeed = mix(lightNeed, darkNeed, sceneDark);
    // Low-frequency protection shares the narrow ink bridge. It is restrained
    // range compression, not an opaque white strip or a glyph outline. A
    // continuous polarity crossing cannot guarantee contrast on every scene.
    float protection = adaptation * (localNeed + bridgeProtection * .45);
    rgb = mix(rgb, float3(neutral), clamp(mix(wash.x, wash.y, sceneDark) + protection, 0., .16));
    if (foregroundProtection > .5 && bodyProtection > .001) {
        // Regular glass protects the common foreground across mixed artwork.
        // Lift only dark patches for dark ink; compress only bright patches
        // for white ink. This preserves local color instead of painting a
        // uniform white/black scrim over the complete control. These limits
        // are Android choices, not published Apple material constants.
        float3 linearRgb = pow(clamp(rgb, 0., 1.), float3(2.2));
        float y = dot(linearRgb, float3(.2126, .7152, .0722));
        float knee = .04;
        float lift = max(.24 + knee - y, 0.);
        float shade = max(y - (.12 - knee), 0.);
        float liftedY = y + lift * lift / (knee + lift);
        float shadedY = y - shade * shade / (knee + shade);
        // The broad material response stays gradual even when input textures
        // and the small foreground palette have different spatial resolution.
        float target = mix(liftedY, shadedY, rangePolarity);
        // Busy, mixed imagery needs stronger separation. Calm regions retain
        // more transmitted detail; the curved silhouette remains transparent.
        float strength = bodyProtection * mix(.84, 1., smoothstep(.04, .28, sceneSpread));
        target = mix(y, target, strength);
        // Skip inverse gamma pow() triplet when pixel luminance is already in range.
        if (abs(target - y) > .0005) {
            if (target > y) {
                linearRgb = mix(linearRgb, float3(1.), clamp((target - y) / max(1. - y, .001), 0., 1.));
            } else {
                linearRgb *= target / max(y, .001);
            }
            rgb = pow(clamp(linearRgb, 0., 1.), float3(1. / 2.2));
        }
    }
    return rgb;
}

half4 main(float2 coord) {
    float2 local = coord - origin;
    float2 fusionCenter = fieldSize * .5;
    float4 field;
    if (fieldAccountFusionEnabled > .5) field = chromeAccountFusionField(local, fusionCenter);
    else if (fieldFusionEnabled > .5) field = chromeFusionField(local, fusionCenter);
    else field = glassField(local);
    float depth = field.x;
    float2 normal = field.yz;
    // A surface-wide footprint replaces the moving single center texel.
    // Large menus keep explicit appearance polarity while retaining their
    // actual transmitted scene and continuous local range protection.
    float sceneDark = appearance;
    float rangePolarity = appearance;
    float bridgeProtection = 0.;
    float sceneSpread = .16;
    if (fixedAppearance < .5) {
        bool useSpatialAppearance = true;
        if (hasAppearanceState > .5) {
            // The exact same completed immutable GPU snapshot drives ink and
            // material once this row has valid coverage.
            float4 state = float4(appearanceState.eval(float2(.5, stateRow + .5)));
            if (state.a > .5) {
                sceneDark = clamp(state.b, 0., 1.);
                rangePolarity = sceneDark;
                sceneSpread = clamp(state.g, 0., 1.);
                bridgeProtection = 4. * sceneDark * (1. - sceneDark);
                useSpatialAppearance = false;
            }
        }
        if (useSpatialAppearance) {
            // A present snapshot may still contain an uninitialized/missing row.
            // Sample once only on that path; valid history needs no current scan.
            float4 statistics = glassSceneStatistics(origin, fieldSize, highSampling, appearance);
            float rawMean = statistics.x;
            // Seed the material with the same continuous polarity as the first history row.
            // Missing coverage still uses explicit appearance, never a dark observation.
            float coldPolarity = rawMean < 0. ? appearance : glassInkWhite(rawMean);
            sceneDark = coldPolarity;
            rangePolarity = coldPolarity;
            sceneSpread = clamp(statistics.w - statistics.z, 0., 1.);
            bridgeProtection = rawMean < 0. ? 0. : glassBridgeProtection(rawMean, fixedAppearance);
        }
    }
    float bodyProtection = smoothstep(protectionEdge.x, protectionEdge.y, depth);
    float2 refracted = origin + (fieldFusionEnabled > .5 || fieldAccountFusionEnabled > .5
        ? chromeFusionRay(local, field, fusionCenter) : glassRay(local, field, 1.));
    half4 transmitted = content.eval(refracted);
    if (transmitted.a <= .001) return half4(0.);
    if (depth > max(fieldBevel, rimWidth.y * 7.)) {
        float3 result = transmittedColor(transmitted, sceneDark, bridgeProtection, rangePolarity, bodyProtection, sceneSpread);
        return half4(half3(result) * transmitted.a, transmitted.a);
    }
    if (dispersion > 0. && field.w > .001) {
        float2 displacement = normal * fieldRefraction * field.w * (1. + .25 * fieldBulge);
        float2 split = displacement * dispersion;
        half4 red = content.eval(refracted + split);
        half4 blue = content.eval(refracted - split);
        transmitted = half4(red.r, transmitted.g, blue.b, transmitted.a);
    }
    float3 rgb = transmittedColor(transmitted, sceneDark, bridgeProtection, rangePolarity, bodyProtection, sceneSpread);
    float sceneLuminance = dot(rgb, float3(.2126, .7152, .0722));
    float keyDot = max(dot(normal, float2(-.55, -.835)), 0.);
    float key = keyDot * keyDot * sqrt(keyDot);
    float counterDot = max(dot(normal, float2(.68, .733)), 0.);
    float counter = counterDot * counterDot * counterDot;
    float outerBand = exp(-depth / max(rimWidth.x, .001));
    float innerBand = exp(-depth / max(rimWidth.y, .001));
    float darkRim = innerBand * .045 * counter * rimStrength * rimLighting.z;
    rgb *= 1. - clamp(darkRim, 0., .28);
    float brightRim = (outerBand * (.12 * rimLighting.x + (.62 * key + .25 * counter) * rimLighting.y)
        + innerBand * .08 * key * rimLighting.y) * rimStrength;
    rgb = mix(rgb, float3(1.), clamp(brightRim, 0., .85));
    float lightContact = mix(.07, .14, smoothstep(.35, .85, sceneLuminance));
    float contactAmount = mix(lightContact, .02, sceneDark);
    float edgeVisibility = clamp(rimStrength / .80, 0., 1.);
    rgb *= 1. - outerBand * contactAmount * edgeVisibility * rimLighting.z;
    return half4(half3(rgb) * transmitted.a, transmitted.a);
}
"""

/** Per-modifier-instance single-slot RenderEffect cache (main-thread draw confined). */
private class ChromeReferenceEffectCache {
    private var effect: androidx.compose.ui.graphics.RenderEffect? = null
    private var baseEffect: androidx.compose.ui.graphics.RenderEffect? = null
    private var blurRadius = Float.NaN
    private var width = Float.NaN
    private var height = Float.NaN
    private var originX = Float.NaN
    private var originY = Float.NaN
    private var topLeft = Float.NaN
    private var topRight = Float.NaN
    private var bottomRight = Float.NaN
    private var bottomLeft = Float.NaN
    private var bevelPx = Float.NaN
    private var refractionPx = Float.NaN
    private var rimWidthX = Float.NaN
    private var rimWidthY = Float.NaN
    private var rimLightX = Float.NaN
    private var rimLightY = Float.NaN
    private var rimLightZ = Float.NaN
    private var rimStrength = Float.NaN
    private var magnification = Float.NaN
    private var bulge = Float.NaN
    private var dispersion = Float.NaN
    private var dark = false
    private var fixedAppearance = false
    private var high = false
    private var washLight = Float.NaN
    private var washDark = Float.NaN
    private var adaptation = Float.NaN
    private var protectFg = false
    private var appearanceState: BitmapShader? = null
    private var stateGeneration = -1L
    private var stateRow = Float.NaN
    private var protEdgeX = Float.NaN
    private var protEdgeY = Float.NaN
    private var fusionEnabled = false
    private var fusionAx = Float.NaN
    private var fusionAy = Float.NaN
    private var fusionAr = Float.NaN
    private var fusionBx = Float.NaN
    private var fusionBy = Float.NaN
    private var fusionBr = Float.NaN
    private var fusionSmooth = Float.NaN
    private var accountFusionEnabled = false
    private var accountBoxX = Float.NaN
    private var accountBoxY = Float.NaN
    private var accountBoxHalfW = Float.NaN
    private var accountBoxHalfH = Float.NaN
    private var accountCornerRadius = Float.NaN
    private var accountCircleX = Float.NaN
    private var accountCircleY = Float.NaN
    private var accountCircleR = Float.NaN
    private var accountSmooth = Float.NaN

    fun match(
        baseEffect: androidx.compose.ui.graphics.RenderEffect?,
        blurRadius: Float,
        width: Float,
        height: Float,
        originX: Float,
        originY: Float,
        topLeft: Float,
        topRight: Float,
        bottomRight: Float,
        bottomLeft: Float,
        bevelPx: Float,
        refractionPx: Float,
        rimWidthX: Float,
        rimWidthY: Float,
        rimLightX: Float,
        rimLightY: Float,
        rimLightZ: Float,
        rimStrength: Float,
        magnification: Float,
        bulge: Float,
        dispersion: Float,
        dark: Boolean,
        fixedAppearance: Boolean,
        high: Boolean,
        washLight: Float,
        washDark: Float,
        adaptation: Float,
        protectFg: Boolean,
        appearanceState: BitmapShader?,
        stateGeneration: Long,
        stateRow: Float,
        protEdgeX: Float,
        protEdgeY: Float,
        fusionEnabled: Boolean,
        fusionAx: Float,
        fusionAy: Float,
        fusionAr: Float,
        fusionBx: Float,
        fusionBy: Float,
        fusionBr: Float,
        fusionSmooth: Float,
        accountFusionEnabled: Boolean,
        accountBoxX: Float,
        accountBoxY: Float,
        accountBoxHalfW: Float,
        accountBoxHalfH: Float,
        accountCornerRadius: Float,
        accountCircleX: Float,
        accountCircleY: Float,
        accountCircleR: Float,
        accountSmooth: Float,
    ): androidx.compose.ui.graphics.RenderEffect? {
        val current = effect ?: return null
        if (this.baseEffect !== baseEffect ||
            this.blurRadius != blurRadius ||
            this.width != width ||
            this.height != height ||
            this.originX != originX ||
            this.originY != originY ||
            this.topLeft != topLeft ||
            this.topRight != topRight ||
            this.bottomRight != bottomRight ||
            this.bottomLeft != bottomLeft ||
            this.bevelPx != bevelPx ||
            this.refractionPx != refractionPx ||
            this.rimWidthX != rimWidthX ||
            this.rimWidthY != rimWidthY ||
            this.rimLightX != rimLightX ||
            this.rimLightY != rimLightY ||
            this.rimLightZ != rimLightZ ||
            this.rimStrength != rimStrength ||
            this.magnification != magnification ||
            this.bulge != bulge ||
            this.dispersion != dispersion ||
            this.dark != dark ||
            this.fixedAppearance != fixedAppearance ||
            this.high != high ||
            this.washLight != washLight ||
            this.washDark != washDark ||
            this.adaptation != adaptation ||
            this.protectFg != protectFg ||
            this.appearanceState !== appearanceState ||
            this.stateGeneration != stateGeneration ||
            this.stateRow != stateRow ||
            this.protEdgeX != protEdgeX ||
            this.protEdgeY != protEdgeY ||
            this.fusionEnabled != fusionEnabled ||
            this.accountFusionEnabled != accountFusionEnabled
        ) return null
        if (fusionEnabled && (
            this.fusionAx != fusionAx ||
            this.fusionAy != fusionAy ||
            this.fusionAr != fusionAr ||
            this.fusionBx != fusionBx ||
            this.fusionBy != fusionBy ||
            this.fusionBr != fusionBr ||
            this.fusionSmooth != fusionSmooth
        )) return null
        if (accountFusionEnabled && (
            this.accountBoxX != accountBoxX ||
            this.accountBoxY != accountBoxY ||
            this.accountBoxHalfW != accountBoxHalfW ||
            this.accountBoxHalfH != accountBoxHalfH ||
            this.accountCornerRadius != accountCornerRadius ||
            this.accountCircleX != accountCircleX ||
            this.accountCircleY != accountCircleY ||
            this.accountCircleR != accountCircleR ||
            this.accountSmooth != accountSmooth
        )) return null
        return current
    }

    fun store(
        built: androidx.compose.ui.graphics.RenderEffect,
        baseEffect: androidx.compose.ui.graphics.RenderEffect?,
        blurRadius: Float,
        width: Float,
        height: Float,
        originX: Float,
        originY: Float,
        topLeft: Float,
        topRight: Float,
        bottomRight: Float,
        bottomLeft: Float,
        bevelPx: Float,
        refractionPx: Float,
        rimWidthX: Float,
        rimWidthY: Float,
        rimLightX: Float,
        rimLightY: Float,
        rimLightZ: Float,
        rimStrength: Float,
        magnification: Float,
        bulge: Float,
        dispersion: Float,
        dark: Boolean,
        fixedAppearance: Boolean,
        high: Boolean,
        washLight: Float,
        washDark: Float,
        adaptation: Float,
        protectFg: Boolean,
        appearanceState: BitmapShader?,
        stateGeneration: Long,
        stateRow: Float,
        protEdgeX: Float,
        protEdgeY: Float,
        fusionEnabled: Boolean,
        fusionAx: Float,
        fusionAy: Float,
        fusionAr: Float,
        fusionBx: Float,
        fusionBy: Float,
        fusionBr: Float,
        fusionSmooth: Float,
        accountFusionEnabled: Boolean,
        accountBoxX: Float,
        accountBoxY: Float,
        accountBoxHalfW: Float,
        accountBoxHalfH: Float,
        accountCornerRadius: Float,
        accountCircleX: Float,
        accountCircleY: Float,
        accountCircleR: Float,
        accountSmooth: Float,
    ) {
        this.effect = built
        this.baseEffect = baseEffect
        this.blurRadius = blurRadius
        this.width = width
        this.height = height
        this.originX = originX
        this.originY = originY
        this.topLeft = topLeft
        this.topRight = topRight
        this.bottomRight = bottomRight
        this.bottomLeft = bottomLeft
        this.bevelPx = bevelPx
        this.refractionPx = refractionPx
        this.rimWidthX = rimWidthX
        this.rimWidthY = rimWidthY
        this.rimLightX = rimLightX
        this.rimLightY = rimLightY
        this.rimLightZ = rimLightZ
        this.rimStrength = rimStrength
        this.magnification = magnification
        this.bulge = bulge
        this.dispersion = dispersion
        this.dark = dark
        this.fixedAppearance = fixedAppearance
        this.high = high
        this.washLight = washLight
        this.washDark = washDark
        this.adaptation = adaptation
        this.protectFg = protectFg
        this.appearanceState = appearanceState
        this.stateGeneration = stateGeneration
        this.stateRow = stateRow
        this.protEdgeX = protEdgeX
        this.protEdgeY = protEdgeY
        this.fusionEnabled = fusionEnabled
        this.fusionAx = fusionAx
        this.fusionAy = fusionAy
        this.fusionAr = fusionAr
        this.fusionBx = fusionBx
        this.fusionBy = fusionBy
        this.fusionBr = fusionBr
        this.fusionSmooth = fusionSmooth
        this.accountFusionEnabled = accountFusionEnabled
        this.accountBoxX = accountBoxX
        this.accountBoxY = accountBoxY
        this.accountBoxHalfW = accountBoxHalfW
        this.accountBoxHalfH = accountBoxHalfH
        this.accountCornerRadius = accountCornerRadius
        this.accountCircleX = accountCircleX
        this.accountCircleY = accountCircleY
        this.accountCircleR = accountCircleR
        this.accountSmooth = accountSmooth
    }
}

/** Main-thread-confined shared RuntimeShader so repeated menu/sheet/route mounts compile zero AGSL. */
private object SharedTransmittedOpticsShader {
    private var shader: Any? = null

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun get(): android.graphics.RuntimeShader =
        (shader as? android.graphics.RuntimeShader)
            ?: android.graphics.RuntimeShader(TransmittedOpticsShader).also { shader = it }
}

/**
 * API 33+ cached Offscreen liquid-glass renderer replacing unconditional per-frame
 * DrawBackdropNode.recordLayer calls. Reuses HWUI's filtered Offscreen FBO across unchanged
 * frames and applies high-DPI optical sub-resolution rasterization for blurred chrome shells
 * while keeping clip silhouettes and foreground glyphs at crisp 100% native resolution.
 */
@androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class ChromeReferenceGlassElement(
    val backdrop: Backdrop,
    val quality: SongChromeQuality,
    val dark: Boolean,
    val shape: CornerBasedShape,
    val role: ChromeMaterialRole,
    val thickness: () -> Float,
    val opticalSize: (() -> Size)?,
    val opticalShape: (() -> CornerBasedShape)?,
    val renderEdges: Boolean,
    val morphProgress: (() -> Float)?,
    val appearancePolicy: ChromeAppearancePolicy,
    val adaptiveAppearance: ChromeAppearance?,
    val protectForeground: Boolean,
    val surfaceTint: () -> Color,
    val surfaceShape: Shape?,
    val fusion: (() -> SongChromeControlFusionGeometry)?,
    val accountFusion: (() -> AccountCardFusion?)?,
    val opticalOffset: (() -> Offset)?,
    val rimSoftening: (() -> Float)?,
    val detailDiffusionProgress: (() -> Float)?,
    val refractionScale: Float,
    val refractionScaleAtPose: (() -> Float)?,
) : ModifierNodeElement<ChromeReferenceGlassNode>() {
    override fun create() = ChromeReferenceGlassNode(this)
    override fun update(node: ChromeReferenceGlassNode) = node.update(this)
    override fun InspectorInfo.inspectableProperties() { name = "chromeReferenceGlass" }
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChromeReferenceGlassElement) return false
        return backdrop == other.backdrop &&
            quality == other.quality &&
            dark == other.dark &&
            shape == other.shape &&
            role == other.role &&
            renderEdges == other.renderEdges &&
            appearancePolicy == other.appearancePolicy &&
            adaptiveAppearance == other.adaptiveAppearance &&
            protectForeground == other.protectForeground &&
            surfaceShape == other.surfaceShape &&
            refractionScale == other.refractionScale &&
            thickness === other.thickness &&
            opticalSize === other.opticalSize &&
            opticalShape === other.opticalShape &&
            morphProgress === other.morphProgress &&
            surfaceTint === other.surfaceTint &&
            fusion === other.fusion &&
            accountFusion === other.accountFusion &&
            opticalOffset === other.opticalOffset &&
            rimSoftening === other.rimSoftening &&
            detailDiffusionProgress === other.detailDiffusionProgress &&
            refractionScaleAtPose === other.refractionScaleAtPose
    }

    override fun hashCode(): Int {
        var result = backdrop.hashCode()
        result = 31 * result + quality.hashCode()
        result = 31 * result + dark.hashCode()
        result = 31 * result + shape.hashCode()
        result = 31 * result + role.hashCode()
        result = 31 * result + renderEdges.hashCode()
        result = 31 * result + appearancePolicy.hashCode()
        result = 31 * result + (adaptiveAppearance?.hashCode() ?: 0)
        result = 31 * result + protectForeground.hashCode()
        result = 31 * result + (surfaceShape?.hashCode() ?: 0)
        result = 31 * result + refractionScale.hashCode()
        return result
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class ChromeReferenceGlassNode(
    private var spec: ChromeReferenceGlassElement,
) : Modifier.Node(), LayoutModifierNode, LayoutAwareModifierNode, DrawModifierNode, GlobalPositionAwareModifierNode {
    // Two-layer post-effect cache: HWUI executes backdropLayer's RenderEffect (blur + AGSL)
    // when rendering into outputLayer's persistent Offscreen SkSurface (renderEffect = null).
    // On unchanged frames (marquee/halo/idle), drawLayer(outputLayer) is a plain texture blit
    // with zero blur/shader execution, while HWUI child-dirty tracking auto-updates on scroll.
    private var backdropLayer: GraphicsLayer? = null
    private var outputLayer: GraphicsLayer? = null
    private var lastOutputEffect: androidx.compose.ui.graphics.RenderEffect? = null
    private var layoutCoordinates: LayoutCoordinates? = null
    private var lastPositionedOrigin: Offset = Offset.Unspecified
    private var lastPositionedFar: Offset = Offset.Unspecified
    private var lastPositionedSize: IntSize = IntSize.Zero
    // Snapshot-observed geometry revision: updated only when window-space bounds actually change,
    // so both this node's layer and any enclosing CaptureCoverBackdrop (e.g. RootArchivePage)
    // redraw when a lens/control slides without adding any idle-frame invalidation.
    private var positionedRevision by mutableLongStateOf(0L)
    private val effectCache = ChromeReferenceEffectCache()
    private val recordingState = ChromeBackdropRecordingState()
    private val effectScope = ChromeBackdropEffectScopeBridge()

    private val layoutLayerBlock: androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit = {
        val current = spec
        shape = current.accountFusion?.invoke()?.let { AccountCardMaterialShape(it, current.opticalOffset?.invoke() ?: Offset.Zero) }
            ?: current.fusion?.invoke()?.let(::SongChromeControlFusionShape)
            ?: current.surfaceShape ?: current.shape
        clip = true
    }

    override fun onAttach() {
        val gc = requireGraphicsContext()
        backdropLayer = gc.createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Auto
        }
        outputLayer = gc.createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
        lastOutputEffect = null
        recordingState.reset()
    }

    override fun onDetach() {
        val gc = requireGraphicsContext()
        backdropLayer?.let(gc::releaseGraphicsLayer)
        outputLayer?.let(gc::releaseGraphicsLayer)
        backdropLayer = null
        outputLayer = null
        lastOutputEffect = null
        layoutCoordinates = null
        lastPositionedOrigin = Offset.Unspecified
        lastPositionedFar = Offset.Unspecified
        lastPositionedSize = IntSize.Zero
        recordingState.reset()
    }

    fun update(next: ChromeReferenceGlassElement) {
        if (spec.backdrop != next.backdrop || spec.role != next.role) {
            recordingState.reset()
        }
        spec = next
        invalidateDraw()
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        updateCoordinates(coordinates)
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        updateCoordinates(coordinates)
    }

    private fun updateCoordinates(coordinates: LayoutCoordinates) {
        layoutCoordinates = coordinates
        if (coordinates.isAttached) {
            val sz = coordinates.size
            val origin = coordinates.localToWindow(Offset.Zero)
            val far = coordinates.localToWindow(Offset(sz.width.toFloat(), sz.height.toFloat()))
            if (origin != lastPositionedOrigin || far != lastPositionedFar || sz != lastPositionedSize) {
                lastPositionedOrigin = origin
                lastPositionedFar = far
                lastPositionedSize = sz
                positionedRevision++
                invalidateDraw()
            }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(0, 0, layerBlock = layoutLayerBlock)
        }
    }

    override fun ContentDrawScope.draw() {
        val current = spec
        val layer = backdropLayer
        val cachedOutput = outputLayer
        if (layer == null || layer.isReleased || cachedOutput == null || cachedOutput.isReleased ||
            size.width <= 0f || size.height <= 0f ||
            !size.width.isFinite() || !size.height.isFinite()) {
            drawContent()
            return
        }
        val optics = when (current.role) {
            ChromeMaterialRole.Lens -> SelectionOptics
            ChromeMaterialRole.Popover -> PopoverOptics
            else -> SharedShellOptics
        }
        val diagnosticDraw = when (current.role) {
            ChromeMaterialRole.Navigation -> RenderPipelineDiagnostics.Role.CHROME_NAV_DRAW
            ChromeMaterialRole.Playback -> RenderPipelineDiagnostics.Role.CHROME_PLAYBACK_DRAW
            ChromeMaterialRole.Button -> RenderPipelineDiagnostics.Role.CHROME_BUTTON_DRAW
            ChromeMaterialRole.Lens -> RenderPipelineDiagnostics.Role.CHROME_LENS_DRAW
            ChromeMaterialRole.Popover -> RenderPipelineDiagnostics.Role.CHROME_POPOVER_DRAW
        }
        val diagnosticSample = when (current.role) {
            ChromeMaterialRole.Navigation -> RenderPipelineDiagnostics.Role.CHROME_NAV_SAMPLE
            ChromeMaterialRole.Playback -> RenderPipelineDiagnostics.Role.CHROME_PLAYBACK_SAMPLE
            ChromeMaterialRole.Button -> RenderPipelineDiagnostics.Role.CHROME_BUTTON_SAMPLE
            ChromeMaterialRole.Lens -> RenderPipelineDiagnostics.Role.CHROME_LENS_SAMPLE
            ChromeMaterialRole.Popover -> RenderPipelineDiagnostics.Role.CHROME_POPOVER_SAMPLE
        }
        val diagnosticEffects = when (current.role) {
            ChromeMaterialRole.Navigation -> RenderPipelineDiagnostics.Role.CHROME_NAV_EFFECTS
            ChromeMaterialRole.Playback -> RenderPipelineDiagnostics.Role.CHROME_PLAYBACK_EFFECTS
            ChromeMaterialRole.Button -> RenderPipelineDiagnostics.Role.CHROME_BUTTON_EFFECTS
            ChromeMaterialRole.Lens -> RenderPipelineDiagnostics.Role.CHROME_LENS_EFFECTS
            ChromeMaterialRole.Popover -> RenderPipelineDiagnostics.Role.CHROME_POPOVER_EFFECTS
        }

        val high = current.quality == SongChromeQuality.High
        val weight = current.thickness().coerceIn(0f, 1.8f)
        val morph = current.morphProgress?.invoke()?.coerceIn(0f, 1f)
        val fieldWeight = morph?.let(::chromePopoverOpticalThickness) ?: weight
        val diffusionWeight = if (current.role != ChromeMaterialRole.Lens) {
            if (weight == 0f) 0f else 1f
        } else weight
        val detailDiffusion = current.detailDiffusionProgress?.invoke()?.let {
            (chromeSmoothPhase(it, .15f, .88f) * 9f).roundToInt() * .5f
        } ?: 0f
        val fullBlurRadius = ((optics.diffusionDp + detailDiffusion) * diffusionWeight *
            if (high) 0.70f else 1f).dp.toPx()

        // High-DPI blurred glass renders its blur+refraction pass into a half/reduced Offscreen
        // FBO (2.56x–4x fewer GPU fragments) while the outer clip outline and foreground glyphs
        // remain at crisp 100% native resolution. The clear magnifying Lens stays at 1.0x.
        val opticalScale = if (current.role != ChromeMaterialRole.Lens &&
            fullBlurRadius >= 1.5f * density &&
            size.width <= 4096f && size.height <= 4096f
        ) {
            when {
                density >= 3.25f -> 0.5f
                density >= 2.5f -> 0.625f
                else -> 1f
            }
        } else 1f

        val bufferWidth = ceil(size.width * opticalScale).toInt().coerceIn(1, 4096)
        val bufferHeight = ceil(size.height * opticalScale).toInt().coerceIn(1, 4096)
        val bufferSize = IntSize(bufferWidth, bufferHeight)

        val builtEffect = RenderPipelineDiagnostics.section(diagnosticEffects) {
            val scaledBlurRadius = fullBlurRadius * opticalScale
            val baseEffect = BackdropBlurEffects.effect(scaledBlurRadius)
            val rawSurfaceSize = current.opticalSize?.invoke() ?: size
            val liveShape = current.opticalShape?.invoke() ?: current.shape
            if (rawSurfaceSize.width > 0f && rawSurfaceSize.height > 0f) {
                val maxRadius = rawSurfaceSize.minDimension / 2f
                val physicalCorners = liveShape is AbsoluteRoundedCornerShape ||
                    layoutDirection == LayoutDirection.Ltr
                val topLeft = (if (physicalCorners) liveShape.topStart else liveShape.topEnd)
                    .toPx(rawSurfaceSize, this).coerceIn(0f, maxRadius) * opticalScale
                val topRight = (if (physicalCorners) liveShape.topEnd else liveShape.topStart)
                    .toPx(rawSurfaceSize, this).coerceIn(0f, maxRadius) * opticalScale
                val bottomRight = (if (physicalCorners) liveShape.bottomEnd else liveShape.bottomStart)
                    .toPx(rawSurfaceSize, this).coerceIn(0f, maxRadius) * opticalScale
                val bottomLeft = (if (physicalCorners) liveShape.bottomStart else liveShape.bottomEnd)
                    .toPx(rawSurfaceSize, this).coerceIn(0f, maxRadius) * opticalScale
                val surfaceW = rawSurfaceSize.width * opticalScale
                val surfaceH = rawSurfaceSize.height * opticalScale
                val refractionPx = (optics.refractionDp * fieldWeight *
                    (current.refractionScaleAtPose?.invoke() ?: current.refractionScale)).dp.toPx()
                    .coerceAtMost(if (current.role == ChromeMaterialRole.Lens) maxRadius * .16f
                        else rawSurfaceSize.minDimension * .84f) * opticalScale
                val union = current.fusion?.invoke()
                val fusionEnabled = union != null
                val fusionAx = (union?.settingsCenterX ?: 0f) * opticalScale
                val fusionAy = (union?.settingsCenterY ?: 0f) * opticalScale
                val fusionAr = (union?.settingsRadius ?: 0f) * opticalScale
                val fusionBx = (union?.accountCenterX ?: 0f) * opticalScale
                val fusionBy = (union?.accountCenterY ?: 0f) * opticalScale
                val fusionBr = (union?.accountRadius ?: 0f) * opticalScale
                val fusionSmooth = (union?.smoothness ?: 0f) * opticalScale
                val account = current.accountFusion?.invoke()
                val body = account?.materialBody
                val accountFusionEnabled = account != null
                val accountBoxX = (body?.center?.x ?: 0f) * opticalScale
                val accountBoxY = (body?.center?.y ?: 0f) * opticalScale
                val accountBoxHalfW = (body?.width ?: 0f) * .5f * opticalScale
                val accountBoxHalfH = (body?.height ?: 0f) * .5f * opticalScale
                val accountCornerRadius = (account?.materialCornerRadius ?: 0f) * opticalScale
                val accountCircleX = (account?.sourceCenter?.x ?: 0f) * opticalScale
                val accountCircleY = (account?.sourceCenter?.y ?: 0f) * opticalScale
                val accountCircleR = (account?.materialSourceRadius ?: 0f) * opticalScale
                val accountSmooth = (account?.smoothness ?: 0f) * opticalScale
                val offset = current.opticalOffset?.invoke() ?: Offset.Zero
                val originX = offset.x * opticalScale
                val originY = offset.y * opticalScale
                val bevelPx = ((morph?.let(::chromePopoverOpticalBevelDp) ?: optics.bevelDp) * fieldWeight)
                    .dp.toPx().coerceAtMost(maxRadius * 0.96f) * opticalScale
                val soften = current.rimSoftening?.invoke()?.coerceIn(0f, 1f) ?: 0f
                val travelRefraction = if (account == null) 1f else 1f - .82f * soften
                val fieldRefractionPx = refractionPx * travelRefraction
                val rimWidthX = (0.7f + 0.50f * soften).dp.toPx() * opticalScale
                val rimWidthY = 2.8.dp.toPx() * opticalScale
                val rimLightX = 1f - .80f * soften
                val rimLightY = 1f - .68f * soften
                val rimLightZ = 1f - .67f * soften
                val rimStrengthVal = if (current.renderEdges) optics.rimStrength * weight * if (high) 1.1f else 1f else 0f
                val magnificationVal = (morph?.let(::chromePopoverOpticalMagnification) ?: optics.magnification) *
                    fieldWeight * travelRefraction
                val bulgeVal = (morph?.let(::chromePopoverOpticalBulge) ?: 0f) * travelRefraction
                val dispersionVal = if (high) 0.075f * travelRefraction else 0f
                val fixedAppearance = current.appearancePolicy == ChromeAppearancePolicy.FixedAppearance
                val washLight = optics.lightWash * weight
                val washDark = optics.darkWash * weight
                val adaptationVal = (if (current.role == ChromeMaterialRole.Lens) 0.02f else 0.06f) * weight
                val protectFg = current.role != ChromeMaterialRole.Lens && current.protectForeground
                val commonState = current.adaptiveAppearance?.stateShaderSnapshot
                val stateGeneration = current.adaptiveAppearance?.stateGeneration ?: 0L
                val stateRowVal = current.adaptiveAppearance?.stateRow?.toFloat() ?: 0f
                val protEdgeX = .7.dp.toPx() * opticalScale
                val protEdgeY = 3.dp.toPx() * opticalScale
                val cached = effectCache.match(
                    baseEffect = baseEffect,
                    blurRadius = scaledBlurRadius,
                    width = surfaceW,
                    height = surfaceH,
                    originX = originX,
                    originY = originY,
                    topLeft = topLeft,
                    topRight = topRight,
                    bottomRight = bottomRight,
                    bottomLeft = bottomLeft,
                    bevelPx = bevelPx,
                    refractionPx = fieldRefractionPx,
                    rimWidthX = rimWidthX,
                    rimWidthY = rimWidthY,
                    rimLightX = rimLightX,
                    rimLightY = rimLightY,
                    rimLightZ = rimLightZ,
                    rimStrength = rimStrengthVal,
                    magnification = magnificationVal,
                    bulge = bulgeVal,
                    dispersion = dispersionVal,
                    dark = current.dark,
                    fixedAppearance = fixedAppearance,
                    high = high,
                    washLight = washLight,
                    washDark = washDark,
                    adaptation = adaptationVal,
                    protectFg = protectFg,
                    appearanceState = commonState,
                    stateGeneration = stateGeneration,
                    stateRow = stateRowVal,
                    protEdgeX = protEdgeX,
                    protEdgeY = protEdgeY,
                    fusionEnabled = fusionEnabled,
                    fusionAx = fusionAx,
                    fusionAy = fusionAy,
                    fusionAr = fusionAr,
                    fusionBx = fusionBx,
                    fusionBy = fusionBy,
                    fusionBr = fusionBr,
                    fusionSmooth = fusionSmooth,
                    accountFusionEnabled = accountFusionEnabled,
                    accountBoxX = accountBoxX,
                    accountBoxY = accountBoxY,
                    accountBoxHalfW = accountBoxHalfW,
                    accountBoxHalfH = accountBoxHalfH,
                    accountCornerRadius = accountCornerRadius,
                    accountCircleX = accountCircleX,
                    accountCircleY = accountCircleY,
                    accountCircleR = accountCircleR,
                    accountSmooth = accountSmooth,
                )
                if (cached != null) {
                    cached
                } else {
                    val shader = SharedTransmittedOpticsShader.get()
                    shader.setFloatUniform("fieldFusionEnabled", if (fusionEnabled) 1f else 0f)
                    shader.setFloatUniform("fusionCircleA", fusionAx, fusionAy, fusionAr)
                    shader.setFloatUniform("fusionCircleB", fusionBx, fusionBy, fusionBr)
                    shader.setFloatUniform("fusionSmoothness", fusionSmooth)
                    shader.setFloatUniform("fieldAccountFusionEnabled", if (accountFusionEnabled) 1f else 0f)
                    shader.setFloatUniform("accountFusionBox", accountBoxX, accountBoxY, accountBoxHalfW, accountBoxHalfH)
                    shader.setFloatUniform("accountFusionCornerRadius", accountCornerRadius)
                    shader.setFloatUniform("accountFusionCircle", accountCircleX, accountCircleY, accountCircleR)
                    shader.setFloatUniform("accountFusionSmoothness", accountSmooth)
                    shader.setFloatUniform("fieldSize", surfaceW, surfaceH)
                    shader.setFloatUniform("origin", originX, originY)
                    shader.setFloatUniform("fieldRadii", topLeft, topRight, bottomRight, bottomLeft)
                    shader.setFloatUniform("fieldBevel", bevelPx)
                    shader.setFloatUniform("fieldRefraction", fieldRefractionPx)
                    shader.setFloatUniform("rimWidth", rimWidthX, rimWidthY)
                    shader.setFloatUniform("rimLighting", rimLightX, rimLightY, rimLightZ)
                    shader.setFloatUniform("rimStrength", rimStrengthVal)
                    shader.setFloatUniform("fieldMagnification", magnificationVal)
                    shader.setFloatUniform("fieldBulge", bulgeVal)
                    shader.setFloatUniform("dispersion", dispersionVal)
                    shader.setFloatUniform("appearance", if (current.dark) 1f else 0f)
                    shader.setFloatUniform("fixedAppearance", if (fixedAppearance) 1f else 0f)
                    shader.setFloatUniform("highSampling", if (high) 1f else 0f)
                    shader.setFloatUniform("wash", washLight, washDark)
                    shader.setFloatUniform("adaptation", adaptationVal)
                    shader.setFloatUniform("foregroundProtection", if (protectFg) 1f else 0f)
                    shader.setInputBuffer("appearanceState", commonState ?: EmptyAppearanceState.shader)
                    shader.setFloatUniform("hasAppearanceState", if (commonState != null) 1f else 0f)
                    shader.setFloatUniform("stateRow", stateRowVal)
                    shader.setFloatUniform("protectionEdge", protEdgeX, protEdgeY)
                    val shaderEffect = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content")
                    val currentBase = baseEffect?.asAndroidRenderEffect()
                    val built = (if (currentBase != null) {
                        android.graphics.RenderEffect.createChainEffect(shaderEffect, currentBase)
                    } else shaderEffect).asComposeRenderEffect()
                    effectCache.store(
                        built = built,
                        baseEffect = baseEffect,
                        blurRadius = scaledBlurRadius,
                        width = surfaceW,
                        height = surfaceH,
                        originX = originX,
                        originY = originY,
                        topLeft = topLeft,
                        topRight = topRight,
                        bottomRight = bottomRight,
                        bottomLeft = bottomLeft,
                        bevelPx = bevelPx,
                        refractionPx = fieldRefractionPx,
                        rimWidthX = rimWidthX,
                        rimWidthY = rimWidthY,
                        rimLightX = rimLightX,
                        rimLightY = rimLightY,
                        rimLightZ = rimLightZ,
                        rimStrength = rimStrengthVal,
                        magnification = magnificationVal,
                        bulge = bulgeVal,
                        dispersion = dispersionVal,
                        dark = current.dark,
                        fixedAppearance = fixedAppearance,
                        high = high,
                        washLight = washLight,
                        washDark = washDark,
                        adaptation = adaptationVal,
                        protectFg = protectFg,
                        appearanceState = commonState,
                        stateGeneration = stateGeneration,
                        stateRow = stateRowVal,
                        protEdgeX = protEdgeX,
                        protEdgeY = protEdgeY,
                        fusionEnabled = fusionEnabled,
                        fusionAx = fusionAx,
                        fusionAy = fusionAy,
                        fusionAr = fusionAr,
                        fusionBx = fusionBx,
                        fusionBy = fusionBy,
                        fusionBr = fusionBr,
                        fusionSmooth = fusionSmooth,
                        accountFusionEnabled = accountFusionEnabled,
                        accountBoxX = accountBoxX,
                        accountBoxY = accountBoxY,
                        accountBoxHalfW = accountBoxHalfW,
                        accountBoxHalfH = accountBoxHalfH,
                        accountCornerRadius = accountCornerRadius,
                        accountCircleX = accountCircleX,
                        accountCircleY = accountCircleY,
                        accountCircleR = accountCircleR,
                        accountSmooth = accountSmooth,
                    )
                    built
                }
            } else baseEffect
        }

        val effectChanged = layer.renderEffect !== builtEffect
        if (effectChanged) {
            layer.renderEffect = builtEffect
        }

        // Observe geometry changes through Compose's snapshot draw scope (zero writes when settled).
        positionedRevision
        val coords = layoutCoordinates?.takeIf { it.isAttached }
        val cacheable = current.backdrop as? ChromeBackdropRecordingCache
        val sizeMatches = layer.size == bufferSize
        val fingerprintMatches = cacheable != null && with(cacheable) {
            canReuseRecordedBackdrop(recordingState, coords, bufferSize, opticalScale, size, fullBlurRadius)
        }
        val canReuse = sizeMatches && fingerprintMatches
        if (!canReuse) {
            effectScope.update(this, size, fullBlurRadius)
            val recordScale = opticalScale
            val backdrop = current.backdrop
            layer.record(size = bufferSize) {
                RenderPipelineDiagnostics.section(diagnosticSample, width = bufferSize.width, height = bufferSize.height) {
                    if (recordScale != 1f) {
                        scale(recordScale, recordScale, Offset.Zero) {
                            with(backdrop) {
                                drawBackdrop(density = effectScope, coordinates = coords, layerBlock = null)
                            }
                        }
                    } else {
                        with(backdrop) {
                            drawBackdrop(density = effectScope, coordinates = coords, layerBlock = null)
                        }
                    }
                }
            }
        }
        if (!canReuse || effectChanged || cachedOutput.size != bufferSize || lastOutputEffect !== builtEffect) {
            cachedOutput.record(size = bufferSize) {
                drawLayer(layer)
            }
            lastOutputEffect = builtEffect
        }

        if (opticalScale != 1f) {
            scale(1f / opticalScale, 1f / opticalScale, Offset.Zero) {
                drawLayer(cachedOutput)
            }
        } else {
            drawLayer(cachedOutput)
        }

        RenderPipelineDiagnostics.mark(diagnosticDraw, size.width.toInt(), size.height.toInt())
        if (current.role != ChromeMaterialRole.Lens && weight > 0f) {
            drawRect(if (current.dark) Color.White.copy(alpha = .010f) else Color.Black.copy(alpha = .035f))
        }
        val tint = current.surfaceTint()
        if (tint.alpha > 0f) drawRect(tint)
        drawContent()
    }
}

private class ChromeBackdropEffectScopeBridge : ChromeClippedBackdropScope {
    override var density: Float = 1f
        private set
    override var fontScale: Float = 1f
        private set
    override var contentSize: Size = Size.Zero
        private set
    override var apronPadding: Float = 0f
        private set

    fun update(drawScope: DrawScope, size: Size, pad: Float) {
        density = drawScope.density
        fontScale = drawScope.fontScale
        contentSize = size
        apronPadding = pad
    }
}
