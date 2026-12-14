package com.songguomusic.app.ui.components.chrome

import android.os.Build
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.MusicSourceAccountMark
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.components.musicSourceMarkLabel
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.visibleSurfaceAnchor

internal enum class SongChromeDestination(val label: String, val glyph: SoftLiquidGlyph) {
    Home("主页", SoftLiquidGlyph.HOME),
    Library("音乐库", SoftLiquidGlyph.LIBRARY),
    Archive("藏馆", SoftLiquidGlyph.LISTENING_ARCHIVE),
    Settings("设置", SoftLiquidGlyph.SETTINGS),
}

internal val SongChromeExpandedDockHeight = 60.dp
internal val SongChromeExpandedMiniGap = 12.dp

/** Routes and account business remain with Root. Only this dock's real bounds reflow. */
@Composable
internal fun SongChromeBottomNavigation(
    selected: SongChromeDestination,
    onSelect: (SongChromeDestination) -> Unit,
    collapse: () -> Float,
    verticalCollapse: () -> Float = collapse,
    onReveal: () -> Unit,
    onAccountCenter: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    accountModifier: Modifier = Modifier,
    accountSourceKeys: List<String> = emptyList(),
    onInteractionStart: () -> Unit = {},
    onInteractionEnd: () -> Unit = {},
    selectionIsSettled: Boolean = true,
    pagePosition: () -> Float = { selected.ordinal.toFloat() },
    pageDragged: () -> Boolean = { false },
    followPageSelection: Boolean = false,
    activeSourceSelection: String? = null,
    activeSourceLabel: String? = null,
    activeSourceAvatarUrl: String? = null,
    accountHaloPhase: AccountHaloPhase? = null,
    accountHaloOpacity: () -> Float = { if (enabled) 1f else 0f },
    accountHaloOnCarrier: Boolean = true,
    boundedAccountHalo: () -> Boolean = { false },
) {
    val density = LocalDensity.current
    val dark = LocalSongChromeDark.current
    val currentSelect by rememberUpdatedState(onSelect)
    val currentReveal by rememberUpdatedState(onReveal)
    val currentAccount by rememberUpdatedState(onAccountCenter)
    val currentStart by rememberUpdatedState(onInteractionStart)
    val currentEnd by rememberUpdatedState(onInteractionEnd)
    val currentEnabled by rememberUpdatedState(enabled)
    val accountVisual = rememberSurfaceVisual(recordOnDemand = true)
    val accountForeground = rememberSurfaceVisual(recordOnDemand = true)
    SideEffect {
        accountVisual.foreground = accountForeground
        accountForeground.recordingOwner = accountVisual
        accountVisual.fixedGlassDark = dark
    }
    val circle = remember { RoundedCornerShape(percent = 50) }
    val surfaceSource = LocalSurfaceSource.current
    val accountCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val sourceRadiusPx = with(density) { 30.dp.toPx() }
    val accountTargets = remember(accountSourceKeys) { accountSourceKeys.distinct().map { it to Any() } }

    fun accountAnchor(): SurfaceAnchor? {
        val button = accountCoordinates[0]?.visibleSurfaceAnchor(sourceRadiusPx) ?: return null
        return button.copy(visual = accountVisual)
    }
    DisposableEffect(surfaceSource, accountVisual, accountTargets, sourceRadiusPx) {
        for ((key, token) in accountTargets) surfaceSource.registerAnchorTarget(token, key) { accountAnchor() }
        onDispose {
            for ((_, token) in accountTargets) surfaceSource.unregisterReturnTarget(token)
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth().testTag("chrome_navigation")) {
        val fullWidthPx = if (constraints.hasBoundedWidth) constraints.maxWidth else with(density) { 254.dp.roundToPx() }
        val circlePx = with(density) { 54.dp.roundToPx() }
        val expandedCirclePx = with(density) { SongChromeExpandedDockHeight.roundToPx() }
        val gapPx = with(density) { 8.dp.roundToPx() }
        val diameterPx = { lerp(expandedCirclePx.toFloat(), circlePx.toFloat(), verticalCollapse().coerceIn(0f, 1f)).roundToInt() }
        val expandedWidth = (fullWidthPx - expandedCirclePx - gapPx).coerceAtLeast(circlePx)
        // Only the two visible glass surfaces own this observer. A full-width
        // observer here would hit-test the empty space over the compact player.
        val holdVisibleControl = Modifier.pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (!currentEnabled) return@awaitEachGesture
                currentStart()
                try {
                    do { val event = awaitPointerEvent(PointerEventPass.Initial) }
                    while (event.changes.any { it.pressed })
                } finally { currentEnd() }
            }
        }
        Row(Modifier.fillMaxWidth().layout { measurable, _ ->
            val height = diameterPx()
            val child = measurable.measure(Constraints.fixed(fullWidthPx, height))
            layout(fullWidthPx, height) { child.place(0, 0) }
        }, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.layout { measurable, _ ->
                val width = lerp(expandedWidth.toFloat(), circlePx.toFloat(), collapse().coerceIn(0f, 1f)).roundToInt()
                val height = diameterPx()
                val child = measurable.measure(Constraints.fixed(width, height))
                layout(width, height) { child.place(0, 0) }
            }.then(holdVisibleControl)) {
                SongChromeNavigationLens(
                    selected = selected,
                    onSelect = { currentSelect(it) },
                    onReveal = { currentReveal() },
                    collapse = collapse,
                    verticalCollapse = verticalCollapse,
                    expandedWidthPx = expandedWidth,
                    compactWidthPx = circlePx,
                    enabled = enabled,
                    selectionIsSettled = selectionIsSettled,
                    pagePosition = pagePosition,
                    pageDragged = pageDragged,
                    followPageSelection = followPageSelection,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.songChromeCircleSize(diameterPx).then(holdVisibleControl)
                .armSurfaceVisualOnTouch(accountVisual)
                .then(accountModifier)
                .onGloballyPositioned { accountCoordinates[0] = it }) {
                Box(Modifier.matchParentSize().recordSurfaceVisual(accountVisual).graphicsLayer {
                    shape = circle
                    shadowElevation = 6.dp.toPx()
                    ambientShadowColor = Color.Black.copy(alpha = .22f)
                    spotShadowColor = Color.Black.copy(alpha = .22f)
                }) {
                    ChromeDockBackground(circle, Modifier.matchParentSize())
                    Box(Modifier.fillMaxSize().recordSurfaceVisual(accountForeground)) {
                        GlassIconButton(onClick = { currentAccount() }, enabled = enabled, trackSource = false,
                            modifier = Modifier.fillMaxSize().onboardingAnchor("chrome_account").testTag("chrome_account_button")) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                val sourceLabel = musicSourceMarkLabel(activeSourceSelection, activeSourceLabel)
                                MusicSourceAccountMark(
                                    selection = activeSourceSelection,
                                    avatarUrl = activeSourceAvatarUrl,
                                    contentDescription = sourceLabel?.let { "音源，当前 $it" } ?: "账号",
                                    testTagPrefix = "dock_source",
                                    fillsDock = true,
                                )
                            }
                        }
                    }
                }
                if (accountHaloPhase != null) {
                    val latestBoundsEligibility by rememberUpdatedState(boundedAccountHalo)
                    val useBoundedHalo by remember(accountVisual) {
                        // A closing card can give back input before its last painted frame.
                        // Do not take the direct clock while the source is still leased.
                        derivedStateOf {
                            Build.VERSION.SDK_INT >= 33 && latestBoundsEligibility() && !accountVisual.replaced()
                        }
                    }
                    AccountButtonHalo(Modifier.matchParentSize(), accountHaloPhase, useBoundedHalo) {
                        if (accountHaloOnCarrier && accountVisual.replaced()) 0f else accountHaloOpacity()
                    }
                }
            }
        }
    }
}

/** The foreground, touch target and captured source share the live dock height. */
private fun Modifier.songChromeCircleSize(sizePx: () -> Int): Modifier = layout { measurable, _ ->
    val diameter = sizePx().coerceAtLeast(1)
    val child = measurable.measure(Constraints.fixed(diameter, diameter))
    layout(diameter, diameter) { child.place(0, 0) }
}

@Composable
private fun ChromeDockBackground(shape: androidx.compose.ui.graphics.Shape, modifier: Modifier) {
    Box(modifier.then(if (Build.VERSION.SDK_INT >= 31) Modifier.songChromePlaybackMaterial(shape, refractionScale = .46f, archiveConsumer = ArchiveRimConsumer.Account)
        else Modifier.clearLiquidGlass(shape, role = GlassRenderRole.CONTROL)))
}
