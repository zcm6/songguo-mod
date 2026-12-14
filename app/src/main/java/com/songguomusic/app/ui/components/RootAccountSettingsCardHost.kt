package com.songguomusic.app.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import com.songguomusic.app.ui.components.chrome.AccountHaloPaint
import com.songguomusic.app.ui.components.chrome.accountHaloPaint
import com.songguomusic.app.ui.motion.*
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import kotlin.math.roundToInt

internal val LocalRootCardSlotBridge = staticCompositionLocalOf<RootCardSlotBridge?> { null }
internal val LocalRootAccountChildBackdrop = staticCompositionLocalOf<CoverBackdrop?> { null }

private class RootBackContact {
    var started = false
    var superseded = false
}

/** One business body, with no material, native callback, window or source recording of its own. */
internal class RootCardSlotBridge(
    val kind: RootCardTarget,
    val state: RootAccountSettingsState,
    internal val bodyLayer: GraphicsLayer,
    private val anchor: () -> SurfaceAnchor?,
) {
    val active: Boolean get() = state.target == kind && !state.closing
    val participating: Boolean get() = state.present && active
    val panel: GlassPanelMotion get() = state.panel
    fun sourceAnchor(): SurfaceAnchor? = anchor()
    fun onPlaced(bounds: Rect) = state.reportTarget(kind, bounds)
    fun close() = state.close()
    private var backBinding: Any? = null
    private var ownsChild: () -> Boolean = { false }
    private var childGesture: GlassInPlaceBackGesture? = null
    private var childBack: () -> Unit = {}
    private var backEnabled = true
    internal var recordedSize by mutableStateOf(IntSize.Zero)
        private set
    internal var accountHeadingSize by mutableStateOf(IntSize.Zero)
    internal var accountHeaderHeight by mutableIntStateOf(0)
    internal var accountFirstRowHeight by mutableIntStateOf(0)
    private var materialBackdropReaders by mutableIntStateOf(0)
    internal val captureChildBackdrop: Boolean get() = materialBackdropReaders > 0

    internal fun retainMaterialBackdrop(): () -> Unit {
        materialBackdropReaders++
        return { materialBackdropReaders-- }
    }

    @Composable
    fun installBack(ownsChild: () -> Boolean, gesture: GlassInPlaceBackGesture?, onBack: () -> Unit,
        enabled: Boolean = true) {
        val token = remember { Any() }
        SideEffect {
            backBinding = token
            this.ownsChild = ownsChild
            childGesture = gesture
            childBack = onBack
            backEnabled = enabled
        }
        DisposableEffect(token) { onDispose {
            if (backBinding === token) {
                backBinding = null
                this@RootCardSlotBridge.ownsChild = { false }
                childGesture = null
                childBack = {}
            }
        } }
    }

    internal fun backTarget(): GlassDialogBackTarget? {
        if (!active) return null
        if (!backEnabled) return GlassDialogBackTarget({}, {}, {}, {})
        if (!ownsChild()) return null
        val gesture = childGesture
        val back = childBack
        return GlassDialogBackTarget(
            onStarted = { gesture?.onStarted?.invoke() },
            onProgressed = { gesture?.onProgressed?.invoke(it) },
            onCancelled = { gesture?.onCancelled?.invoke() },
            onCommitted = gesture?.onCommitted ?: back,
            onCommitWithoutPreview = back,
        )
    }

    fun bodyModifier(): Modifier = Modifier.graphicsLayer {
        val live = state.pose
        val native = state.getTarget(kind)
        if (live == null || native == null) alpha = 0f else {
            val account = kind == RootCardTarget.ACCOUNT
            val offset = if (account) live.bounds.topLeft - native.topLeft else live.bounds.center - native.center
            translationX = offset.x
            translationY = offset.y
            alpha = 1f
            shape = object : Shape {
                override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
                    val left = if (account) 0f else (size.width - live.bounds.width) / 2f
                    val top = if (account) 0f else (size.height - live.bounds.height) / 2f
                    return Outline.Rounded(RoundRect(Rect(left, top,
                        left + live.bounds.width, top + live.bounds.height), CornerRadius(live.cornerRadiusPx)))
                }
            }
            clip = true
        }
    }.pointerInput(kind) {
        if (kind == RootCardTarget.ACCOUNT) awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val current = state.pose ?: return@awaitEachGesture
            val blocked = if (current.accountContentScale != null) state.motionActive else {
                val ink = accountInk(current, density)
                val revealed = if (down.position.y < accountHeaderHeight) ink.header else ink.rows
                revealed < .5f
            }
            if (blocked) {
                down.consume()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }.drawWithContent {
        // Record sharp business content only. The host paints it once over its own glass.
        // An inactive slot is not placed, so it cannot intercept a newer body's input.
        bodyLayer.record { this@drawWithContent.drawContent() }
        if (recordedSize != bodyLayer.size) recordedSize = bodyLayer.size
    }.then(if (active) Modifier else Modifier.clearAndSetSemantics {})

    internal fun accountInk(pose: ButtonGlassPose, density: Float): AccountCardInk {
        val native = Size(recordedSize.width.toFloat(), recordedSize.height.toFloat())
        val bounds = Size(accountHeadingSize.width + 36f * density, accountHeaderHeight.toFloat())
        return accountCardInk(pose.bounds.size, native, bounds, accountFirstRowHeight.toFloat(),
            density, pose.opticalProgress)
    }
}

/** Exactly one material carrier; the two ordinary content slots never sample one another. */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun RootAccountSettingsCardHost(
    state: RootAccountSettingsState,
    host: GlassDialogSiblingOverlayHost,
    glassColor: Color,
    sourceAnchor: (RootCardTarget) -> SurfaceAnchor?,
    eligible: Boolean,
    onSelect: (RootCardTarget) -> Unit,
    onClosed: () -> Unit,
    accountContent: @Composable () -> Unit,
    settingsContent: @Composable () -> Unit,
    sourceTargets: List<RootCardTarget> = RootCardTarget.entries,
    accountDescription: String = "切换音源并登录",
    accountSourceTag: String = "root_card_select_account",
    accountHaloPhase: FloatState? = null,
) {
    val latestSource by rememberUpdatedState(sourceAnchor)
    val latestSelect by rememberUpdatedState(onSelect)
    val latestClosed by rememberUpdatedState(onClosed)
    val latestMotion by rememberUpdatedState(LocalSongMotion.current)
    // The restored source-bottom endpoint occupies the capsule while fully open.
    // Its business rows own those pixels once the source glyph has faded away.
    // Closing remains paint-only, so either original button can retarget immediately.
    val sourceButtonsSelectable by remember(state) { derivedStateOf {
        !state.present || state.closing ||
            rootCardSourceIconAlpha(state.target, state.pose) > .001f
    } }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(state.present, state.closing) {
        if (state.present && !state.closing) focus.requestFocus()
        else if (state.closing) {
            focusManager.clearFocus(force = true)
            host.ownerView.requestFocus()
        }
    }
    SideEffect {
        state.onClosed = { latestClosed() }
        sourceTargets.forEach { state.updateAnchor(it, latestSource(it)) }
    }
    val backLease = remember(state) { GlassDialogBackLease() }
    val backContact = remember(state) { RootBackContact() }
    DisposableEffect(state) { onDispose { backLease.dispose(); state.panel.parentBackGestureActive = false } }
    // Any target change revokes an in-flight native Back before it can commit onto the new body.
    SideEffect { state.onSelection = {
        if (backContact.started) backContact.superseded = true
        backLease.cancel()
        state.panel.parentBackGestureActive = false
    } }
    Box(Modifier.fillMaxSize().zIndex(105f).then(if (state.present && !state.closing) Modifier
        .focusProperties { exit = { FocusRequester.Cancel } }
        .focusGroup().focusRequester(focus).focusable() else Modifier)) {
    if (state.present) key(state.session) {
        val accountLayer = rememberGraphicsLayer()
        val settingsLayer = rememberGraphicsLayer()
        val account = remember { RootCardSlotBridge(RootCardTarget.ACCOUNT, state, accountLayer) { latestSource(RootCardTarget.ACCOUNT) } }
        val settings = remember { RootCardSlotBridge(RootCardTarget.SETTINGS, state, settingsLayer) { latestSource(RootCardTarget.SETTINGS) } }
        var accountVisited by remember { mutableStateOf(false) }
        var settingsVisited by remember { mutableStateOf(false) }
        // The active slot is already prepared. Its visit write only matters when another slot is active.
        val prepareAccount = state.target == RootCardTarget.ACCOUNT || accountVisited
        val prepareSettings = state.target == RootCardTarget.SETTINGS || settingsVisited
        SideEffect {
            if (state.target == RootCardTarget.ACCOUNT) accountVisited = true
            if (state.target == RootCardTarget.SETTINGS) settingsVisited = true
        }
        val resolveBack = {
            val slot = if (state.target == RootCardTarget.ACCOUNT) account else settings
            slot.backTarget() ?: run {
                val revision = state.revision
                GlassDialogBackTarget(
                    onStarted = { state.panel.parentBackGestureActive = true; state.beginPreview() },
                    onProgressed = {
                        if (state.revision == revision && latestMotion.animationsEnabled)
                            state.setPreview(cardBackPreviewProgress(it))
                    },
                    onCancelled = { if (state.revision == revision) state.cancelPreview() },
                    onCommitted = { if (state.revision == revision) state.commitPreview() },
                    onCommitWithoutPreview = { if (state.revision == revision) state.close() },
                )
            }
        }
        val latestResolve by rememberUpdatedState(resolveBack)
        CompositionLocalProvider(LocalModalSheetBackWindow provides host.window,
            LocalGlassPanelMotion provides state.panel,
            LocalGlassComponent provides GlassComponent.OTHER,
            LocalPlaybackGlassOptics provides false,
            LocalGlassReveal provides { state.pose?.opticalProgress ?: 0f }) {
            ModalSheetBackInterceptor(onBack = {
                if (backContact.superseded) {
                    backContact.superseded = false
                    backLease.cancel()
                } else backLease.commit { latestResolve() }
                backContact.started = false
                state.panel.parentBackGestureActive = false
            }, onStarted = {
                backContact.started = true
                backContact.superseded = false
                backLease.start { latestResolve() }
            }, onProgressed = { if (!backContact.superseded) backLease.progress(it) },
                onCancelled = {
                    backContact.started = false
                    backContact.superseded = false
                    state.panel.parentBackGestureActive = false
                    backLease.cancel()
                })
            LaunchedEffect(state.panel.closing) { if (state.panel.closing) state.close() }
            ProvideFloatingGlassBackdrop {
            Box(Modifier.fillMaxSize().zIndex(105f)) {
                if (!state.closing) RootCardOutsideShield(state)
                ProvideNestedGlassBackdrop { capture, completedAccount ->
                    val captureActive = account.captureChildBackdrop
                    if (!captureActive) SideEffect {
                        completedAccount.coordinates = null
                        completedAccount.updateGeometry(null)
                    }
                    RootSharedCarrier(state, glassColor, account, settings,
                        if (captureActive) capture else Modifier)
                if (accountHaloPhase != null) {
                    RootAccountCarrierHalo(state, accountHaloPhase, Modifier.matchParentSize())
                }
                if (prepareAccount) CompositionLocalProvider(LocalRootCardSlotBridge provides account,
                    LocalModalSheetBackWindow provides null,
                    LocalRootAccountChildBackdrop provides completedAccount) {
                    Box(Modifier.fillMaxSize().then(if (account.active) Modifier else Modifier.clearAndSetSemantics {})) { accountContent() }
                }
                }
                if (prepareSettings) CompositionLocalProvider(LocalRootCardSlotBridge provides settings,
                    LocalModalSheetBackWindow provides null) {
                    Box(Modifier.fillMaxSize().then(if (settings.active) Modifier else Modifier.clearAndSetSemantics {})) { settingsContent() }
                }
            }
            }
        }
    }
    // These are the actual visible source controls. This owner also exists while closed,
    // so the first DOWN never waits for an old modal's closing-only target to be installed.
    Box(Modifier.fillMaxSize().zIndex(120f)) {
        for (kind in sourceTargets) {
            SourceSurfaceReopenTarget(enabled = eligible && sourceButtonsSelectable,
                sourceAnchor = { latestSource(kind) }, movingCardBounds = { Rect.Zero },
                keyboardSelectable = state.present,
                onReopen = { latestSelect(kind) }, sharedReopenOwner = true,
                contentDescription = if (kind == RootCardTarget.ACCOUNT) accountDescription else "设置",
                testTag = if (kind == RootCardTarget.ACCOUNT) accountSourceTag else "root_card_select_settings")
        }
    }
    }
}

/** Paint outside the sampled material and its content, following the real account lobe. */
@Composable
private fun RootAccountCarrierHalo(state: RootAccountSettingsState, phase: FloatState, modifier: Modifier) {
    // Placement may arrive after the first draw, including after window reattachment.
    // Observe the screen origin just as the shared glass carrier does.
    var origin by remember { mutableStateOf<Offset?>(null) }
    Box(modifier.onGloballyPositioned {
        origin = it.localToScreen(Offset.Zero).takeIf { point ->
            point != Offset.Unspecified && point.x.isFinite() && point.y.isFinite()
        }
    }.accountHaloPaint(phase) {
        if (!state.present || state.target != RootCardTarget.ACCOUNT || state.sourceAnchor?.visual?.replaced() != true)
            return@accountHaloPaint null
        val pose = state.pose ?: return@accountHaloPaint null
        val opacity = accountHaloCarrierOpacity(pose)
        if (opacity <= .001f) return@accountHaloPaint null
        val screenOrigin = origin ?: return@accountHaloPaint null
        val lobe = pose.accountFusion
        AccountHaloPaint(
            center = (lobe?.sourceCenter ?: pose.bounds.center) - screenOrigin,
            radius = lobe?.sourceRadius ?: pose.bounds.size.minDimension * .5f,
            opacity = opacity,
        )
    })
}

internal fun accountHaloCarrierOpacity(pose: ButtonGlassPose): Float {
    val rim = 1f - referenceCardSmoothPhase(pose.opticalProgress, .015f, .30f)
    val foreground = pose.accountGlyphAlpha ?: rim
    val emptyGlass = 1f - referenceCardSmoothPhase(pose.contentAlpha, .05f, .48f)
    return maxOf(rim, foreground) * emptyGlass
}

@Composable
private fun RootCardOutsideShield(state: RootAccountSettingsState) {
    val coordinates = remember { arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1) }
    Box(Modifier.fillMaxSize().onGloballyPositioned { coordinates[0] = it }
        .clearAndSetSemantics {}.pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Main)
                val point = coordinates[0]?.takeIf { it.isAttached }?.localToScreen(down.position)
                val pose = state.pose
                val inside = point != null && pose != null && rootCardContains(pose, point)
                down.consume()
                if (!inside) state.close()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Main)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        })
}

@Composable
private fun RootSharedCarrier(state: RootAccountSettingsState, glassColor: Color,
    account: RootCardSlotBridge, settings: RootCardSlotBridge, capture: Modifier) {
    val density = LocalDensity.current
    val embeddedSource = state.sourceAnchor?.embeddedIcon == true
    val poseProvider = remember(state) {
        {
            state.pose?.let { pose ->
                if (state.sourceAnchor?.embeddedIcon == true) {
                    pose.copy(elevationPx = pose.elevationPx * embeddedCardMaterialPresence(pose.opticalProgress))
                } else pose
            }
        }
    }
    val expansion = remember(state.panel, density.density) {
        ButtonGlassExpansion(progress = { state.pose?.opticalProgress ?: 0f },
            anchor = { state.sourceAnchor }, markDrawn = { state.panel.drawStart.markDrawn() },
            radius = with(density) { 30.dp.toPx() }, density = density.density,
            profile = ButtonGlassExpansionProfile.POPOVER, expandedElevationDp = 12f,
            velocity = { state.pose?.opticalVelocity ?: 0f },
            returnHandoff = state.panel.sourceReturnHandoff,
            poseProvider = poseProvider, sourceIdentityEnabled = false, alignCarrierToOutline = true,
            accountFusionEnabled = true,
            rimSoftening = {
                if (state.target == RootCardTarget.ACCOUNT)
                    accountCardRimSoftening(state.pose?.opticalProgress ?: 0f) else 0f
            })
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val foregroundPaint = remember { Paint() }
    val bodySlots = remember(account, settings) { arrayOf(account, settings) }
    val contentBlur = remember(density.density) { sharedTravelContentBlur(density.density) }
    val aperturePath = remember { Path() }
    val lobePath = remember { Path() }
    val fullSource = state.sourceAnchor?.visual
    val token = remember { Any() }
    DisposableEffect(fullSource, state) {
        val conceal = {
            fullSource?.consumers?.set(token) {
                rootCardSourceConsumerProgress(state.target, state.pose, state.sourceAnchor?.bounds, state.present)
            }
            Unit
        }
        conceal()
        if (fullSource != null) state.panel.sourceReturnHandoff.bind(token,
            release = {
                val painted = fullSource.awaitVisibleDraw(token)
                fullSource.consumers.remove(token)
                if (!fullSource.available || fullSource.replaced()) {
                    fullSource.cancelVisibleDraw(token, painted)
                    SourceReturnReceipt(null)
                } else SourceReturnReceipt(painted) { fullSource.cancelVisibleDraw(token, painted) }
            }, conceal = conceal)
        onDispose {
            state.panel.sourceReturnHandoff.unbind(token)
            fullSource?.cancelVisibleDraw(token)
            fullSource?.consumers?.remove(token)
        }
    }
    Layout(modifier = Modifier.fillMaxSize().motionFrameRate { state.motionActive }
        .onGloballyPositioned { origin = it.localToScreen(Offset.Zero) }, content = {
        Box(Modifier.then(expansion.motionModifier(trackSource = false)).drawWithContent {
            drawContent()
            val live = state.pose
            if (live != null) {
                val materialPresence = if (embeddedSource) embeddedCardMaterialPresence(live.opticalProgress) else 1f
                val aperture = live.bounds.translate(center - live.shellBounds.center)
                aperturePath.reset()
                aperturePath.addRoundRect(RoundRect(aperture, CornerRadius(live.cornerRadiusPx)))
                clipPath(aperturePath) {
                    for (slot in bodySlots) {
                        val layer = slot.bodyLayer
                        val recordedSize = slot.recordedSize
                        val accountBody = slot.kind == RootCardTarget.ACCOUNT
                        val weight = state.weight(slot.kind)
                        val sampledBlur = if (accountBody) live.accountContentBlur else null
                        val alpha = (if (accountBody && sampledBlur == null) weight else weight * live.contentAlpha) *
                            materialPresence
                        if (!layer.isReleased && recordedSize.width > 0 && recordedSize.height > 0 && alpha > .001f) {
                            if (accountBody) {
                                val blur = if (sampledBlur != null)
                                    (sampledBlur.coerceIn(0f, 1f) * contentBlur.lastIndex).roundToInt()
                                else (accountCardContentBlur(live.opticalProgress) * 8).roundToInt()
                                val effect = contentBlur[blur]
                                if (layer.renderEffect !== effect) layer.renderEffect = effect
                            }
                            val sampledScale = if (accountBody) live.accountContentScale else null
                            fun drawBody(opacity: Float) {
                                if (opacity <= .001f) return
                                if (opacity < .999f) {
                                    foregroundPaint.alpha = opacity
                                    drawContext.canvas.saveLayer(aperture, foregroundPaint)
                                }
                                val bodyScale = sampledScale?.coerceAtLeast(.001f) ?: 1f
                                val at = if (accountBody && sampledScale == null) aperture.topLeft else
                                    aperture.center - Offset(layer.size.width * bodyScale / 2f, layer.size.height * bodyScale / 2f)
                                translate(at.x, at.y) {
                                    if (bodyScale == 1f) drawLayer(layer)
                                    else scale(bodyScale, bodyScale, Offset.Zero) { drawLayer(layer) }
                                }
                                if (opacity < .999f) drawContext.canvas.restore()
                            }
                            if (accountBody && sampledBlur == null && live.opticalProgress < 1f) {
                                val ink = slot.accountInk(live, density.density)
                                val split = (aperture.top + slot.accountHeaderHeight).coerceAtMost(aperture.bottom)
                                clipRect(aperture.left, aperture.top, aperture.right, split) { drawBody(alpha * ink.header) }
                                clipRect(aperture.left, split, aperture.right, aperture.bottom) { drawBody(alpha * ink.rows) }
                            } else drawBody(alpha)
                        }
                    }
                }
            }
            val source = state.sourceAnchor
            val foreground = source?.visual?.foreground
            val pose = state.pose
            val account = state.target == RootCardTarget.ACCOUNT
            val glyphAlpha = rootCardSourceIconAlpha(state.target, pose)
            // The embedded icon stays visible by itself until its glass begins to appear.
            val alpha = if (embeddedSource && pose != null)
                maxOf(glyphAlpha, 1f - embeddedCardMaterialPresence(pose.opticalProgress)) else glyphAlpha
            if (source != null && foreground?.available == true && !foreground.layer.isReleased && pose != null && alpha > 0f) {
                val fusion = pose.accountFusion
                val origin = center - pose.shellBounds.center
                val at = origin + (fusion?.sourceCenter ?: if (account) pose.bounds.center else source.center)
                val iconScale = fusion?.let { it.sourceRadius / source.radius.coerceAtLeast(1f) } ?: 1f
                val half = Offset(foreground.layer.size.width * iconScale / 2f,
                    foreground.layer.size.height * iconScale / 2f)
                val glyphClip = if (fusion == null) aperturePath else lobePath.apply {
                    reset()
                    val radius = Offset(fusion.sourceRadius, fusion.sourceRadius)
                    addOval(Rect(at - radius, at + radius))
                }
                foregroundPaint.alpha = alpha
                clipPath(glyphClip) {
                    val sourceBounds = Rect(at - half, at + half)
                    drawContext.canvas.saveLayer(sourceBounds, foregroundPaint)
                    translate(sourceBounds.left, sourceBounds.top) {
                        if (iconScale == 1f) drawLayer(foreground.layer)
                        else scale(iconScale, iconScale, Offset.Zero) { drawLayer(foreground.layer) }
                    }
                    drawContext.canvas.restore()
                }
            }
        }) {
            // An inline child can sample the card material, never the replay of its own body.
            val materialModifier = Modifier.matchParentSize().then(capture).then(expansion.carrierModifier())
                .then(if (embeddedSource) Modifier.graphicsLayer {
                    alpha = embeddedCardMaterialPresence(state.pose?.opticalProgress ?: 0f)
                } else Modifier)
            SettingsReferenceGlassBackground(RoundedCornerShape(30.dp), materialModifier, glassColor, expansion = expansion,
                playbackMaterial = true, settingsTransmission = true)
        }
    }) { measurables, constraints ->
        val target = state.target?.let(state::getTarget) ?: state.pose?.bounds
        val width = target?.width?.roundToInt()?.coerceAtLeast(1) ?: 1
        val height = target?.height?.roundToInt()?.coerceAtLeast(1) ?: 1
        val body = measurables.single().measure(Constraints.fixed(width, height))
        if (target != null) expansion.updateDestination(target)
        layout(constraints.maxWidth, constraints.maxHeight) {
            if (target != null) body.place((target.left - origin.x).roundToInt(), (target.top - origin.y).roundToInt())
        }
    }
}

/** An embedded glyph has no resting glass. Use one reversible curve for its material and shadow. */
private fun embeddedCardMaterialPresence(progress: Float): Float =
    referenceCardSmoothPhase(progress, .38f, .70f)

private fun rootCardSourceIconAlpha(target: RootCardTarget?, pose: ButtonGlassPose?): Float {
    val progress = pose?.opticalProgress ?: 1f
    return if (target == RootCardTarget.ACCOUNT)
        pose?.accountGlyphAlpha?.coerceIn(0f, 1f) ?: (1f - referenceCardSmoothPhase(progress, .035f, .26f))
    else referenceCardSourceIconAlpha(progress)
}
