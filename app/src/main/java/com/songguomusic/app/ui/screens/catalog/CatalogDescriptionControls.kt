package com.songguomusic.app.ui.screens.catalog

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.ui.miniPlayerBottomPaddingTargetDp
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.GlassPanelInputHandoff
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.miniPlayerChromeGeometry
import com.songguomusic.app.ui.motion.LocalForegroundMenuBackdrop
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.OwnerInlineMenuSlot
import com.songguomusic.app.ui.motion.SurfaceVisual
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.visibleSurfaceAnchor
import java.util.UUID

/** Retain the same card and clock throughout closing, including a source-button re-grab. */
internal class CatalogDescriptionMotion(val sourceKey: String, private val expanded: MutableState<Boolean>) {
    val input = GlassPanelInputHandoff()
    val visible: Boolean get() = expanded.value
    fun open() {
        // The exit callback can finish before this frame's composition is removed.
        // Re-grab that owner first, even when false -> true coalesces in one frame.
        if (input.reopen()) expanded.value = true else if (!visible) {
            input.prepareOpen()
            expanded.value = true
        }
    }
    fun finish() { expanded.value = false }
}

@Composable
internal fun rememberCatalogDescriptionMotion(sourceKey: String): CatalogDescriptionMotion {
    val expanded = rememberSaveable(sourceKey) { mutableStateOf(false) }
    val instance = rememberSaveable(sourceKey) { UUID.randomUUID().toString() }
    return remember(sourceKey, instance, expanded) { CatalogDescriptionMotion("$sourceKey:$instance", expanded) }
}

/** A joined source travels as one glass body; only the information half can reopen it. */
internal class CatalogDescriptionSource(val shell: SurfaceVisual, private val foreground: SurfaceVisual) {
    var whole: LayoutCoordinates? = null
    var hit: LayoutCoordinates? = null
    fun shellModifier() = Modifier.recordSurfaceVisual(shell)
    fun boundsModifier() = Modifier.onGloballyPositioned { whole = it }
    fun foregroundModifier() = Modifier.recordSurfaceVisual(foreground)
    fun hitModifier() = Modifier.armSurfaceVisualOnTouch(shell).onGloballyPositioned { hit = it }
}

@Composable
internal fun rememberCatalogDescriptionSource(sourceKey: String, dark: Boolean): CatalogDescriptionSource {
    val source = LocalSurfaceSource.current
    val shell = rememberSurfaceVisual(recordOnDemand = true)
    val foreground = rememberSurfaceVisual(recordOnDemand = true)
    val state = remember(sourceKey, shell, foreground) { CatalogDescriptionSource(shell, foreground) }
    val radius = with(LocalDensity.current) { PageHeaderMetrics.ButtonSurfaceSize.toPx() / 2f }
    SideEffect {
        shell.foreground = foreground
        foreground.recordingOwner = shell
        shell.fixedGlassDark = dark
    }
    DisposableEffect(source, sourceKey, state, radius) {
        source.registerAnchorTarget(state, sourceKey) {
            val whole = state.whole?.visibleSurfaceAnchor(radius)
            val hit = state.hit?.visibleSurfaceAnchor(radius)
            if (whole == null || hit == null) null else whole.copy(visual = shell,
                visibleBounds = whole.bounds.intersect(hit.bounds))
        }
        onDispose { source.unregisterReturnTarget(state) }
    }
    return state
}

/** Draw the card over the completed artist page and its playback chrome. */
@Composable
internal fun CatalogArtistDescriptionOverlay(content: @Composable () -> Unit) {
    val registry = LocalSurfaceSource.current.inlineMenus
    val owner = LocalSurfaceOwner.current
    if (owner == null || !registry.hasHost(owner)) {
        content()
        return
    }

    val slot = remember(registry, owner) { OwnerInlineMenuSlot(owner) }
    val callerLocals by rememberUpdatedState(currentCompositionLocalContext)
    val currentContent by rememberUpdatedState(content)
    DisposableEffect(registry, slot) {
        slot.aboveChrome = true
        slot.content = {
            val scene = LocalForegroundMenuBackdrop.current ?: registry.bodyBackdrop(owner to "page")
            CompositionLocalProvider(callerLocals) {
                val backdrop = scene ?: LocalGlassBackgroundBackdrop.current
                CompositionLocalProvider(LocalGlassBackgroundBackdrop provides backdrop) {
                    currentContent()
                }
            }
        }
        registry.register(slot, slot)
        onDispose { registry.remove(slot) }
    }
}

@Composable
internal fun CatalogDescriptionDialog(
    title: String,
    heading: String,
    description: String,
    loading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    emptyMessage: String,
    source: MusicSource,
    glassColor: Color,
    motion: CatalogDescriptionMotion,
    testTag: String,
    openingBounce: Boolean = false,
) {
    val backdrop = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current
    val host = if (Build.VERSION.SDK_INT >= 33) rememberGlassDialogSiblingOverlayHost() else null
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    var fixedBodyHeightPx by remember(motion.sourceKey, configuration.screenWidthDp,
        density.density, density.fontScale) { mutableStateOf<Int?>(null) }
    // Catalog destinations use the original 72dp Mini plus its existing 14dp dock gap.
    // The placement's normal edge adds the separation above it, beyond system insets.
    val playbackClearance = (miniPlayerChromeGeometry(false, 0f).heightDp + miniPlayerBottomPaddingTargetDp()).dp
    CompositionLocalProvider(LocalPopupCoverBackdrop provides backdrop, LocalCoverBackdrop provides backdrop) {
        LiquidGlassDialogFrame(title, null, glassColor, motion::finish,
            ambientGlass = true, playbackBarMaterial = true,
            buttonGlassExpansion = true, motionSourceKey = motion.sourceKey,
            overlayHost = host, inlineInHostWindow = true, inputHandoff = motion.input,
            overlayTag = "${testTag}_overlay", reopenContentDescription = "重新展开$title",
            reopenTestTag = "${testTag}_reopen", retireCardInputOnClose = true,
            cardCenterYFraction = .46f, cardBottomClearance = playbackClearance, cardTopClearance = 52.dp,
            cardFollowSourceUpward = true,
            cardOpeningBounce = openingBounce,
            dimBackdrop = false) {
            key(motion.sourceKey, configuration.screenWidthDp, density.density, density.fontScale,
                description.isNotBlank()) {
                Box(Modifier.fillMaxWidth().heightIn(max = 440.dp)
                    .then(fixedBodyHeightPx?.let { pixels -> Modifier.height(with(density) { pixels.toDp() }) } ?: Modifier)
                    .onSizeChanged {
                        // Fix the first real description's native height for this presentation.
                        // Scrolling/retry/reversal keeps the viewport; a new window/width remeasures.
                        if (fixedBodyHeightPx == null && description.isNotBlank() && it.height > 0)
                            fixedBodyHeightPx = it.height
                    }.testTag(testTag)) {
                    CatalogDescriptionSection(heading, description, loading, error, onRetry, emptyMessage, source)
                }
            }
        }
    }
}
