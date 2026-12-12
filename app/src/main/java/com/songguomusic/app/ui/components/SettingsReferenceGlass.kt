package com.songguomusic.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import com.songguomusic.app.ui.glass.DemoContinuousShape
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.glass.GlassRenderRole
import android.os.Build

internal val SettingsReferenceGlassInk = Color.White
internal val SettingsReferenceGlassSecondaryInk = Color.White.copy(alpha = .74f)
// The source button and both reference cards use these fixed foreground colors.
// Reopening a card need not construct another complete, identical color scheme.
internal val SettingsReferenceGlassColorScheme = androidx.compose.material3.lightColorScheme(
    primary = Color(0xFF24272D), onPrimary = Color.White,
    onSurface = SettingsReferenceGlassInk, onSurfaceVariant = SettingsReferenceGlassSecondaryInk,
)

/**
 * Reuse the current settings button's OTHER / default glass carrier at every size.
 * The caller retains its real body backdrop and ambient hue; only the empty background
 * is filtered. Geometry may follow an expanding card without changing the saved optics.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun SettingsReferenceGlassBackground(
    shape: Shape,
    modifier: Modifier = Modifier,
    glassColor: Color = Color.White,
    compact: Boolean = false,
    expansion: ButtonGlassExpansion? = null,
    cornerRadiusDp: Float? = null,
    playbackMaterial: Boolean = false,
    settingsTransmission: Boolean = false,
    preferOpticalOutline: Boolean = false,
) {
    val carrierShape = remember(shape, expansion) { expansion?.carrierShape() ?: shape }
    // This renderer reads the real outline in draw/placement. Do not observe a
    // radius used only by the legacy fallback and recompose the card each frame.
    if (playbackMaterial && expansion != null && Build.VERSION.SDK_INT >= 31) {
        ReferenceButtonCardBackground(carrierShape, modifier, expansion)
        return
    }
    val configuration = LocalGlassConfiguration.current
    val material = configuration?.effective(GlassComponent.OTHER)
    // Compact is the exact original button route, including its configured geometry.
    // demoLiquidGlass otherwise derives its lens from parameters for non-Demo shapes.
    val radius = if (compact) null else (
        expansion?.carrierCornerRadiusDp() ?: cornerRadiusDp
            ?: (shape as? DemoContinuousShape)?.radiusDp ?: 30f
    )
    val smoothing = (shape as? DemoContinuousShape)?.smoothing ?: .8125f
    if (playbackMaterial) {
        // Cards now use the actual Mini recipe; search and source buttons retain
        // their settings-button material. Only the moving geometry differs.
        val reveal = LocalGlassReveal.current
        val panel = LocalGlassPanelMotion.current
        Box(modifier.then(if (expansion != null) Modifier else Modifier.glassOutlineShadow(carrierShape, strength = {
            .12f * GlassOptics.materialPresence(reveal?.invoke() ?: panel?.visualProgress ?: 1f)
        }, role = GlassRenderRole.CONTROL))) {
            MiniPlayerGlassBackground(carrierShape, radius ?: 30f, smoothing,
                Modifier.matchParentSize(),
                opticalProfile = if (settingsTransmission) DemoGlassOpticalProfile.SETTINGS_TRANSMITTING
                    else DemoGlassOpticalProfile.MINIPLAYER_UNIFIED)
        }
        return
    }
    val localConfiguration = remember(configuration, radius, smoothing) {
        if (configuration == null || material == null || radius == null) configuration
        else configuration.copy(overrides = configuration.overrides + (GlassComponent.OTHER to
            material.copy(cornerRadiusDp = radius, cornerSmoothing = smoothing)))
    }
    // The empty page background can use its existing lens coverage. Demo glass
    // still applies the native outline if live mapping or the lens is unavailable.
    val opticalOutline = preferOpticalOutline && Build.VERSION.SDK_INT >= 33 &&
        carrierShape is DemoContinuousShape && localConfiguration != null &&
        LocalLiquidGlassMaterialMode.current != null &&
        (LocalDemoGlassRasterScale.current == .75f || LocalDemoGlassRasterScale.current == .5f)
    CompositionLocalProvider(
        LocalGlassConfiguration provides localConfiguration,
        LocalGlassComponent provides GlassComponent.OTHER,
        LocalPlaybackGlassOptics provides false,
        LocalGlassDarkInk provides false,
    ) {
        Box(modifier) {
            if (opticalOutline) {
                CompositionLocalProvider(LocalDemoGlassBackgroundCoverage provides true) {
                    Box(Modifier.matchParentSize().clearLiquidGlass(carrierShape))
                }
            } else {
                Box(Modifier.matchParentSize()
                    .then(if (compact) Modifier else Modifier.clip(carrierShape))
                    .clearLiquidGlass(carrierShape))
            }
        }
    }
}
