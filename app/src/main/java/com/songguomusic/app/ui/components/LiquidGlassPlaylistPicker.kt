package com.songguomusic.app.ui.components

import android.os.Build
import android.os.SystemClock
import com.songguomusic.app.ui.components.GlassMaterialTheme
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.LocalRootButtonCardBackdrop
import com.songguomusic.app.ui.motion.rememberFloatingButtonCardBackdrop
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.followDisplayRefreshRate
import androidx.compose.ui.zIndex
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.R
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.theme.WarmInk
import com.songguomusic.app.ui.theme.WarmInkMuted
import com.songguomusic.app.ui.glass.GlassAppearance
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.SurfaceHandoff
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.recordSurfaceVisual

private const val PlaylistPickerDiffusionDp = 12f
private const val PlaylistPickerRefreshIntervalMillis = 300L

/** Reveal the spring's overtravel while keeping the measured content and resting size fixed. */
internal fun playlistPickerOpeningScale(progress: Float): Float =
    1f + (progress - 1f).coerceIn(0f, .024f)

internal enum class PlaylistPickerLeadingKind {
    FAVORITE,
    ARTWORK,
    PLATFORM,
    ADD,
}

internal data class PlaylistPickerItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val artworkUri: Uri? = null,
    val fallbackSeed: Any = key,
    val source: MusicSource? = null,
    val leadingKind: PlaylistPickerLeadingKind = PlaylistPickerLeadingKind.ARTWORK,
)

/** Shared visual shell for local, Netease and platform playlist pickers. */
@Composable
internal fun LiquidGlassPlaylistPickerDialog(
    title: String,
    song: Song?,
    glassColor: Color,
    items: List<PlaylistPickerItem>,
    loading: Boolean = false,
    emptyMessage: String = "没有可用的歌单",
    onRefresh: (() -> Unit)? = null,
    onItemClick: (PlaylistPickerItem) -> Unit,
    onDismiss: () -> Unit,
    onCreate: (() -> Unit)? = null,
    editor: (@Composable ColumnScope.() -> Unit)? = null,
    editorTitle: String? = null,
    onEditorBack: (() -> Unit)? = null,
    editorBusy: Boolean = false,
    sourceMark: (@Composable () -> Unit)? = null,
) {
    val motion = LocalSongMotion.current
    val lastRefresh = remember(song?.stableKey, title) { longArrayOf(-PlaylistPickerRefreshIntervalMillis) }
    var refreshingItems by remember(song?.stableKey, title) { mutableStateOf(emptyList<PlaylistPickerItem>()) }
    val visibleItems = if (loading && refreshingItems.isNotEmpty()) refreshingItems else items
    val refresh = onRefresh?.let { action ->
        {
            val now = SystemClock.uptimeMillis()
            if (!loading && now - lastRefresh[0] >= PlaylistPickerRefreshIntervalMillis) {
                lastRefresh[0] = now
                refreshingItems = items
                action()
            }
        }
    }
    LaunchedEffect(loading) { if (!loading) refreshingItems = emptyList() }
    var retainedEditor by remember { mutableStateOf(editor) }
    SideEffect { if (editor != null) retainedEditor = editor }
    LiquidGlassDialogFrame(
        title = if (editor != null) editorTitle ?: title else title,
        song = song,
        glassColor = glassColor,
        onDismiss = if (editor != null) onEditorBack ?: onDismiss else onDismiss,
        ambientGlass = true,
        playbackBarMaterial = true,
        readingSurfaceBlurDp = PlaylistPickerDiffusionDp,
        preserveBackdropColor = true,
        playlistPickerPresentation = true,
        dismissEnabled = !editorBusy,
        navigateBackInPlace = editor != null,
        headerContent = if (editor == null) ({ dismiss, enabled ->
            PlaylistSelectionHeader(song, refresh, refreshEnabled = enabled && !loading,
                onDismiss = dismiss, dismissEnabled = enabled, sourceMark = sourceMark,
                selectionTitle = if (sourceMark == null) stringResource(R.string.select_playlist) else title)
        }) else null,
    ) {
        AnimatedContent(editor != null, transitionSpec = {
            (fadeIn(motion.fade()) togetherWith fadeOut(motion.fade()))
                .using(SizeTransform(clip = true) { _, _ -> motion.surface() })
        }, label = "playlistPickerEditor") { editing ->
        Column(Modifier.fillMaxWidth()) {
        if (editing) retainedEditor?.invoke(this) else {
        if (onCreate != null) {
            PlaylistPickerRow(
                item = PlaylistPickerItem("create", stringResource(R.string.new_playlist), "创建后收藏这首歌", leadingKind = PlaylistPickerLeadingKind.ADD),
                onClick = onCreate,
                modifier = Modifier.padding(top = 10.dp).testTag("collect_playlist_create"),
                enabled = !loading,
            )
            HorizontalDivider(Modifier.padding(start = 84.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f))
        }
        when {
            visibleItems.isEmpty() -> PickerMessage(
                message = if (loading) "正在读取账号歌单…" else emptyMessage, loading = loading,
            )
            else -> LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 390.dp),
                contentPadding = PaddingValues(vertical = 7.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    items = visibleItems,
                    key = { _, item -> item.key },
                ) { index, item ->
                    Column {
                        PlaylistPickerRow(item = item, onClick = glassCommittedAction { onItemClick(item) }, enabled = !loading)
                        if (index < visibleItems.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 84.dp, end = 24.dp)
                                    .testTag("collect_playlist_separator"),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f),
                            )
                        }
                    }
                }
            }
        }

        }
        }
        }
    }
}

// Only the optional inline carrier uses this full-size outer clip. Its empty
// outline excludes the entire hidden hit subtree without unplacing its layers.
private object HiddenInlineSceneShape : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rectangle(Rect.Zero)
}

@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun LiquidGlassDialogFrame(
    title: String,
    song: Song?,
    glassColor: Color,
    onDismiss: () -> Unit,
    showHeader: Boolean = true,
    ambientGlass: Boolean = true,
    dismissEnabled: Boolean = true,
    navigateBackInPlace: Boolean = false,
    motionKind: SourceSurfaceKind = SourceSurfaceKind.PANEL,
    headerTitleMaxLines: Int = 1,
    pageHandoff: GlassDialogPageHandoff? = null,
    playbackBarMaterial: Boolean = true,
    readingSurfaceBlurDp: Float = 7f,
    preserveBackdropColor: Boolean = false,
    playlistPickerPresentation: Boolean = false,
    backgroundPlaybackBar: (@Composable (Modifier) -> Unit)? = null,
    overlayHost: GlassDialogSiblingOverlayHost? = null,
    inlineInHostWindow: Boolean = false,
    overlayTag: String = GlassDialogSiblingOverlayTag,
    showBackdropReplay: Boolean = false,
    buttonGlassExpansion: Boolean = false,
    refractCardContent: Boolean = true,
    motionSourceKey: String? = null,
    inputHandoff: GlassPanelInputHandoff? = null,
    entryHandoff: com.songguomusic.app.ui.motion.SurfaceHandoff? = null,
    exitTransferTarget: GlassPanelExitTransferTarget? = null,
    reopenInputAllowed: Boolean = true,
    reopenContentDescription: String = "重新展开设置",
    reopenTestTag: String = "settings_reopen_target",
    retireCardInputOnClose: Boolean = false,
    cardCenterYFraction: Float? = null,
    cardBottomClearance: androidx.compose.ui.unit.Dp = 0.dp,
    cardTopClearance: androidx.compose.ui.unit.Dp = 0.dp,
    cardFollowSourceUpward: Boolean = false,
    cardHorizontalPadding: androidx.compose.ui.unit.Dp = 12.dp,
    cardCenterAboveIme: Boolean = false,
    keepCardOpenerVisible: Boolean = false,
    onPanelReady: ((GlassPanelMotion) -> (() -> Unit))? = null,
    dimBackdrop: Boolean = false,
    onNavigateBack: (() -> Unit)? = null,
    animateHeaderChanges: Boolean = false,
    inPlaceBackGesture: GlassInPlaceBackGesture? = null,
    childOwnsNextBack: (() -> Boolean)? = null,
    headerContent: (@Composable (() -> Unit, Boolean) -> Unit)? = null,
    windowOverlay: @Composable BoxScope.() -> Unit = {},
    cardOpeningBounce: Boolean = playlistPickerPresentation,
    reopenMotionSourceKey: String? = motionSourceKey,
    elasticButtonExpansion: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Only the Root Settings frame participates. Nested pickers/dialogs inherit
    // this local too and must retain their own ordinary modal lifecycle.
    val rootSlot = LocalRootCardSlotBridge.current?.takeIf {
        buttonGlassExpansion && motionSourceKey == com.songguomusic.app.ui.motion.SettingsCardSourceKey
    }
    if (rootSlot != null) {
        val latestNavigateBack by rememberUpdatedState(onNavigateBack)
        val latestDismiss by rememberUpdatedState(onDismiss)
        val backInPlace = onNavigateBack != null || navigateBackInPlace
        val dismiss = { rootSlot.close() }
        val back = {
            val navigate = latestNavigateBack
            if (navigate != null) navigate()
            else if (navigateBackInPlace) latestDismiss()
            else rootSlot.close()
        }
        rootSlot.installBack(
            ownsChild = { backInPlace && childOwnsNextBack?.invoke() != false },
            gesture = inPlaceBackGesture,
            onBack = back,
            enabled = dismissEnabled,
        )
        val canDismiss = dismissEnabled && rootSlot.active && !rootSlot.panel.parentBackGestureActive
        CompositionLocalProvider(
            LocalRootCardSlotBridge provides null,
            LocalGlassPanelMotion provides rootSlot.panel,
            LocalGlassDarkInk provides true,
            LocalPlaybackGlassOptics provides false,
        ) {
            GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
                Box(Modifier.fillMaxSize()) {
                    SettingsCardPlacement(
                        anchor = rootSlot::sourceAnchor,
                        onPlaced = rootSlot::onPlaced,
                        placeContent = { rootSlot.participating },
                    ) {
                        // Native business layout only. The Root carrier records and
                        // paints this foreground over its one shared glass surface.
                        Column(Modifier.fillMaxWidth().widthIn(max = 480.dp).heightIn(max = 620.dp)
                            .then(rootSlot.bodyModifier())
                            .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                            .semantics { paneTitle = title }) {
                            if (showHeader) {
                                if (headerContent != null) headerContent(dismiss, canDismiss)
                                else PlaylistPickerHeader(title = title, song = song, onDismiss = dismiss,
                                    dismissEnabled = canDismiss, titleMaxLines = headerTitleMaxLines,
                                    onNavigateBack = onNavigateBack, animateHeaderChanges = animateHeaderChanges)
                                HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .08f))
                            }
                            Column(Modifier.weight(1f, fill = false), content = content)
                        }
                    }
                    // Keep registrations composed, but an inactive slot places no
                    // overlay pixels, pointer handlers or accessibility descendants.
                    androidx.compose.ui.layout.Layout(
                        modifier = Modifier.fillMaxSize().then(
                            if (rootSlot.active) Modifier else Modifier.clearAndSetSemantics { }),
                        content = { Box(Modifier.fillMaxSize(), content = windowOverlay) },
                    ) { measurables, constraints ->
                        val overlay = measurables.single().measure(constraints)
                        layout(overlay.width, overlay.height) {
                            if (rootSlot.active) overlay.place(0, 0)
                        }
                    }
                }
            }
        }
        return
    }
    val panelMotion = rememberGlassPanelMotion(kind = motionKind, sourceKey = motionSourceKey,
        entryHandoff = entryHandoff, openingBounce = cardOpeningBounce)
    val motion = LocalSongMotion.current
    val referenceCard = buttonGlassExpansion || panelMotion.isReferenceMenuChild
    val hasOpener = panelMotion.placementAnchor != null
    // Navigation-linked cards continue using their existing carrier across window ownership changes.
    val anchoredRebound = pageHandoff == null && hasOpener &&
        (buttonGlassExpansion || cardOpeningBounce || panelMotion.elasticReferenceChild)
    val elasticContour = elasticButtonExpansion || anchoredRebound
    SideEffect { panelMotion.elasticButtonMotion = elasticContour }
    val fullWindowCard = referenceCard || playlistPickerPresentation
    val effectiveInputHandoff = inputHandoff ?: panelMotion.referenceChildInput
    val currentPanelReady by rememberUpdatedState(onPanelReady)
    DisposableEffect(panelMotion) {
        val unregister = currentPanelReady?.invoke(panelMotion)
        onDispose { unregister?.invoke() }
    }
    val explicitRetiringChild = referenceCard && retireCardInputOnClose && effectiveInputHandoff != null
    val automaticChildHost = if ((panelMotion.isReferenceMenuChild || explicitRetiringChild) &&
        pageHandoff == null && android.os.Build.VERSION.SDK_INT >= 33)
        rememberGlassDialogSiblingOverlayHost() else null
    val surfaceSource = com.songguomusic.app.ui.motion.LocalSurfaceSource.current
    val siblingHost = remember {
        (overlayHost ?: automaticChildHost)?.takeIf { pageHandoff == null && android.os.Build.VERSION.SDK_INT >= 33 && it.canAttach() }
    }
    // Native Dialog fallbacks retain their original modal ownership. Only a real
    // same-Window presentation can hand uncovered pixels back to the host.
    val inlinePageInput = referenceCard && pageHandoff?.acceptsInput == true && effectiveInputHandoff != null
    val canReturnInput = inlinePageInput || (referenceCard &&
        (inlineInHostWindow || panelMotion.isReferenceMenuChild || explicitRetiringChild) &&
        siblingHost != null && effectiveInputHandoff != null)
    val paintOnly = canReturnInput && effectiveInputHandoff?.returningToBrowse == true
    var activeTransfer by remember { mutableStateOf<SurfaceHandoff?>(null) }
    val currentExitTarget by rememberUpdatedState(exitTransferTarget)
    val currentReopenAllowed by rememberUpdatedState(dismissEnabled && reopenInputAllowed && activeTransfer == null)
    val reopen = {
        if (effectiveInputHandoff != null) effectiveInputHandoff.reopen()
        else currentReopenAllowed && panelMotion.reopen()
    }
    val buttonExpansion = rememberButtonGlassExpansion(panelMotion, referenceCard || anchoredRebound,
        profile = if (referenceCard) ButtonGlassExpansionProfile.POPOVER else ButtonGlassExpansionProfile.DEFAULT,
        expandedElevationDp = if (referenceCard) 12f else 18f,
        keepOpenerVisible = keepCardOpenerVisible, elasticCapsule = elasticContour)
    val embeddedReturnVisual = panelMotion.anchor?.takeIf { it.embeddedIcon }?.visual
    DisposableEffect(panelMotion, embeddedReturnVisual) {
        val readProgress: () -> Float = { if (panelMotion.drawStart.hasDrawn) panelMotion.visualProgress else 0f }
        if (embeddedReturnVisual != null) embeddedReturnVisual.embeddedReturnProgress = readProgress
        onDispose {
            if (embeddedReturnVisual != null && embeddedReturnVisual.embeddedReturnProgress === readProgress)
                embeddedReturnVisual.embeddedReturnProgress = null
        }
    }
    val currentExpansion by rememberUpdatedState(buttonExpansion)
    // Only presentations offering a sibling transfer record an additional live
    // display list. Keep that same recording alive if the target is withdrawn
    // while an accepted incoming card still consumes it.
    val transferVisual = if (referenceCard && (exitTransferTarget != null || activeTransfer != null))
        rememberSurfaceVisual() else null
    val currentTransferVisual by rememberUpdatedState(transferVisual)
    val transferDestination = remember { arrayOfNulls<Rect>(1) }
    val currentDensity by rememberUpdatedState(LocalDensity.current)
    SideEffect { transferVisual?.fixedGlassDark = buttonExpansion?.sourceAppearanceDark() }

    fun transferTo(key: String): Boolean {
        val target = currentExitTarget?.takeIf { it.key == key } ?: return false
        val expansion = currentExpansion ?: return false
        val visual = currentTransferVisual ?: return false
        val destination = transferDestination[0] ?: return false
        val sourceReturned = panelMotion.sourceReturnHandoff.sourceOwnsPixels
        val returnedEntry = if (sourceReturned) target.sourceAnchor() ?: return false else null
        val painted = returnedEntry?.bounds ?: expansion.paintedBoundsInScreen() ?: return false
        if (!canReturnInput || effectiveInputHandoff?.owns(panelMotion) != true ||
            effectiveInputHandoff?.returningToBrowse != true || !currentReopenAllowed ||
            !panelMotion.closing || !panelMotion.canReopen || activeTransfer != null ||
            painted.width <= 0f || painted.height <= 0f ||
            (!sourceReturned && (!visual.available || visual.layer.isReleased ||
                visual.layer.size.width <= 0 || visual.layer.size.height <= 0)) ||
            !panelMotion.holdExitForTransfer()) return false

        val held = if (sourceReturned) painted else expansion.paintedBoundsInScreen() ?: painted
        val corner = with(currentDensity) { expansion.carrierCornerRadiusDp().dp.toPx() }
        if (!sourceReturned) visual.recordedVisualOffset = held.center - destination.center
        // The old card may have just handed its pixels back. In that case use
        // the already-visible actual sibling source, not an empty retained card.
        val entry = if (sourceReturned) returnedEntry
            else SurfaceAnchor(held, corner, visual = visual, continuousPanel = true)
        if (entry == null) {
            panelMotion.resumeExitAfterTransfer()
            return false
        }
        lateinit var transfer: SurfaceHandoff
        transfer = SurfaceHandoff(onCovered = {
            if (activeTransfer === transfer) {
                val arrived = transfer.progress >= .995f
                val returnToSource = !arrived && transfer.consumeReturnToSource()
                activeTransfer = null
                if (arrived) panelMotion.finishPendingExit()
                else if (!returnToSource || effectiveInputHandoff?.reclaimAfterTransfer(panelMotion) {
                        panelMotion.reopenAfterTransferredReturn()
                    } != true) panelMotion.resumeExitAfterTransfer()
                target.onFinished(transfer, arrived)
            }
        }, entryAnchor = entry, returnAnchor = target.sourceAnchor,
            returnsToRetainedEntry = panelMotion.returnsToRetainedEntry)
        activeTransfer = transfer
        val accepted = target.onTransfer(transfer)
        if (!accepted) transfer.complete()
        return accepted
    }
    val currentTransferRequest by rememberUpdatedState<(String) -> Boolean>(::transferTo)
    DisposableEffect(panelMotion, effectiveInputHandoff) {
        effectiveInputHandoff?.bind(panelMotion,
            reopen = { currentReopenAllowed && panelMotion.reopen() },
            finishRetiring = { if (panelMotion.closing) panelMotion.finishPendingExit() },
            transferTo = { currentTransferRequest(it) })
        onDispose { effectiveInputHandoff?.unbind(panelMotion) }
    }
    DisposableEffect(panelMotion) { onDispose { activeTransfer?.complete() } }
    val (pageCapture, pageAction) = rememberGlassDialogPageCapture(pageHandoff)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnNavigateBack by rememberUpdatedState(onNavigateBack)
    val dismiss = {
        if (navigateBackInPlace) currentOnDismiss()
        else if (!panelMotion.closing) {
            pageHandoff?.activateReturningInput()
            panelMotion.dismiss { currentOnDismiss() }
            if (canReturnInput) effectiveInputHandoff?.returnToBrowse(panelMotion)
        }
        Unit
    }
    val back = {
        val navigate = currentOnNavigateBack
        if (navigate != null) navigate() else dismiss()
    }
    val backInPlace = onNavigateBack != null || navigateBackInPlace
    val canDismiss = dismissEnabled && !panelMotion.closing && pageHandoff?.acceptsInput != false
    val shape = RoundedCornerShape(30.dp)
    val hue = LocalCoverAmbient.current ?: coverAmbientHue(glassColor)
    val colors = if (ambientGlass) listOf(coverAmbientCenter(hue), coverAmbientBase(hue))
        else remember(glassColor) { liquidGlassSurfaceColors(glassColor) }
    val borderColors = remember(glassColor) { liquidGlassBorderColors(glassColor) }
    val sharedMaterial = LocalLiquidGlassMaterialMode.current != null
    val playbackSurface = playbackBarMaterial && LocalGlassConfiguration.current != null
    val appearance = if (playbackSurface) LocalGlassConfiguration.current
        ?.effective(GlassComponent.MINI_PLAYER)?.appearance else null
    val darkInk = if (referenceCard) true else when (appearance) {
        GlassAppearance.LIGHT -> true
        GlassAppearance.DARK -> false
        else -> !ambientGlass
    }
    val lightInk = if (referenceCard) SettingsReferenceGlassInk
        else if (playbackSurface) Color(0xFF16191C) else WarmInk
    val lightSecondaryInk = if (referenceCard) SettingsReferenceGlassSecondaryInk
        else if (playbackSurface) lightInk.copy(alpha = .74f) else WarmInkMuted
    val cardBackdrop = rememberFloatingButtonCardBackdrop(
        retained = panelMotion.referenceChildBackdrop,
        allowRootCapture = pageHandoff == null && (!inlineInHostWindow || siblingHost == null),
        inherited = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current,
    )

    CompositionLocalProvider(LocalGlassReveal provides { panelMotion.visualProgress },
        LocalGlassDarkInk provides darkInk,
        LocalPlaybackGlassOptics provides (playbackSurface || LocalPlaybackGlassOptics.current),
        LocalPopupCoverBackdrop provides cardBackdrop) {
    // Match labels to the selected material, independent of the screen that opens the dialog.
    GlassMaterialTheme(colorScheme = if (referenceCard) SettingsReferenceGlassColorScheme
    else if (!darkInk) androidx.compose.material3.darkColorScheme(
        primary = ClearGlassInk, onSurface = ClearGlassInk, onSurfaceVariant = ClearGlassSecondaryInk,
    ) else androidx.compose.material3.lightColorScheme(
        primary = lightInk, onSurface = lightInk, onSurfaceVariant = lightSecondaryInk,
    )) {
    val scene: @Composable () -> Unit = {
        ProvideFloatingGlassBackdrop {
        val pickerUsesMenuGlass = playlistPickerPresentation && Build.VERSION.SDK_INT >= 31 &&
            LocalGlassBackgroundBackdrop.current != null
        // Return clicks immediately, while repeated Back still belongs to this
        // closing card. Only an accepted sibling transfer replaces its Back owner.
        if (pageHandoff == null && (!paintOnly || activeTransfer == null) &&
            !((panelMotion.isReferenceMenuChild || explicitRetiringChild) && paintOnly)) GlassDialogWindow(panelMotion, canDismiss, backInPlace,
            fillDisplayBounds = fullWindowCard,
            inPlaceGesture = inPlaceBackGesture, childOwnsNextBack = childOwnsNextBack,
            onInPlaceBack = back, onDismiss = dismiss)
        GlassDialogPageWindow(pageHandoff)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .followDisplayRefreshRate()
                .then(pageCapture)
                .then(if (fullWindowCard) Modifier else Modifier.navigationBarsPadding().imePadding()),
        ) {
            if (showBackdropReplay) CardTransitionBackdrop({ panelMotion.visualProgress }, Modifier.matchParentSize())
            val pickerContent: @Composable BoxScope.() -> Unit = {
            if (dimBackdrop) {
                Box(Modifier.matchParentSize().drawBehind {
                    drawRect(Color.Black.copy(alpha = .28f * panelMotion.visualProgress))
                })
            }
            // A full-window custom Dialog does not receive platform "outside" clicks. Keep an
            // explicit transparent dismiss layer behind the card so its behavior matches the old
            // AlertDialog, while the card itself consumes blank-area taps.
            if (!paintOnly) Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (inlineInHostWindow) Modifier.pointerInput(canDismiss) {
                        // This sibling only receives remainder hits, behind the card.
                        // Keep consuming them throughout close without observing child moves.
                        detectTapGestures(onTap = { if (canDismiss && !panelMotion.parentBackGestureActive) dismiss() })
                    } else Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        enabled = canDismiss && !panelMotion.parentBackGestureActive,
                        onClick = dismiss,
                    ))
                    .clearAndSetSemantics { },
            )
            val frameCard: @Composable (Modifier) -> Unit = { placementModifier ->
            Box(
                modifier = placementModifier
                    .then(if ((retireCardInputOnClose || panelMotion.isReferenceMenuChild) && canReturnInput)
                        Modifier.paintOnlyRetiringScene { effectiveInputHandoff?.returningToBrowse == true }
                        else Modifier)
                    .then(if (transferVisual != null) Modifier.graphicsLayer {
                        alpha = if (transferVisual.replaced()) 0f else activeTransfer?.parentAlpha ?: 1f
                    }.recordSurfaceVisual(transferVisual) else Modifier)
                    .then(if (cardOpeningBounce && !(elasticContour && hasOpener)) Modifier.graphicsLayer {
                        val scale = playlistPickerOpeningScale(panelMotion.visualProgress)
                        scaleX = scale
                        scaleY = scale
                    } else Modifier)
                    .then(when {
                        buttonExpansion != null -> buttonExpansion.motionModifier()
                        // Off/reduced motion must keep the source visible too. Its owner snaps
                        // directly to the endpoint and needs neither morph nor source replacement.
                        referenceCard -> Modifier
                        else -> Modifier.glassPanelMotion(panelMotion)
                    })
                    .then(if (paintOnly) Modifier.clearAndSetSemantics { } else Modifier)
                    .then(if (pageHandoff != null && pageHandoff.pending) Modifier.pointerInput(pageHandoff) {
                        awaitPointerEventScope {
                            while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                .changes.forEach { it.consume() }
                        }
                    } else Modifier)
                    .pointerInput(panelMotion.closing, referenceCard, dismissEnabled, reopenInputAllowed) {
                        if (panelMotion.closing) awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                // Re-grab only the actual moving Settings card. Other modal
                                // exits still own their accepted action and retain this shield.
                                if (referenceCard && currentReopenAllowed && panelMotion.canReopen &&
                                    event.changes.any { it.type == PointerType.Touch && it.changedToDown() }) {
                                    reopen()
                                }
                                event.changes.forEach { it.consume() }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (pickerUsesMenuGlass) {
                    ReferenceButtonCardBackground(
                        buttonExpansion?.carrierShape() ?: shape,
                        Modifier.matchParentSize().then(buttonExpansion?.carrierModifier() ?: Modifier),
                        expansion = buttonExpansion,
                        standaloneMenuProgress = if (!referenceCard && motion.spatialMotionEnabled)
                            ({ panelMotion.visualProgress.coerceIn(0f, 1f) }) else null,
                    )
                } else if (referenceCard) {
                    SettingsReferenceGlassBackground(shape, Modifier.matchParentSize()
                        .then(buttonExpansion?.carrierModifier() ?: Modifier), glassColor,
                        expansion = buttonExpansion, playbackMaterial = true, settingsTransmission = true)
                } else if (playbackSurface) {
                    PlaybackGlassBackground(shape, Modifier.matchParentSize()
                        .then(buttonExpansion?.carrierModifier() ?: Modifier), glassColor, readingSurface = true,
                        readingSurfaceBlurDp = readingSurfaceBlurDp, preserveBackdropColor = preserveBackdropColor)
                } else if (ambientGlass || sharedMaterial) {
                    // Global material owns the complete background; the legacy panel is mode-gated.
                    if (ambientGlass) CoverBackdropPanel(Modifier.matchParentSize().clip(shape), fallbackColor = glassColor, transmissionWash = .16f)
                    Box(Modifier.matchParentSize().clearLiquidGlass(shape))
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 480.dp)
                        .heightIn(max = 620.dp)
                        .clip(shape)
                        .then(buttonExpansion?.contentModifier(refractContent = refractCardContent) ?: Modifier)
                        .then(if (referenceCard) Modifier else if (ambientGlass) Modifier.liquidTouchLight(shape) else if (sharedMaterial) Modifier else Modifier
                        .background(Brush.linearGradient(colors))
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.13f),
                                    Color.White.copy(alpha = 0.025f),
                                    Color.Transparent,
                                ),
                            ),
                        )
                        .border(BorderStroke(1.dp, Brush.linearGradient(borderColors)), shape))
                        .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                        .semantics { paneTitle = title },
                ) {
                    if (showHeader) {
                        if (headerContent != null) headerContent(dismiss, canDismiss && !panelMotion.parentBackGestureActive)
                        else PlaylistPickerHeader(title = title, song = song, onDismiss = dismiss,
                            dismissEnabled = canDismiss && !panelMotion.parentBackGestureActive, titleMaxLines = headerTitleMaxLines,
                            onNavigateBack = onNavigateBack, animateHeaderChanges = animateHeaderChanges)
                        HorizontalDivider(color = if (referenceCard) SettingsReferenceGlassInk.copy(alpha = .08f)
                            else Color.White.copy(alpha = if (ambientGlass) .16f else .34f))
                    }
                    CompositionLocalProvider(LocalGlassPanelMotion provides panelMotion) {
                        ProvideGlassDialogPageAction(pageHandoff, pageAction) {
                            Column(Modifier.weight(1f, fill = false).graphicsLayer { alpha = GlassOptics.contentAlpha(panelMotion.visualProgress) }, content = content)
                        }
                    }
                }
            }
            }
            if (fullWindowCard) {
                SettingsCardPlacement(anchor = {
                    if (panelMotion.isReferenceMenuChild) panelMotion.placementAnchor else panelMotion.anchor
                },
                    centerYFraction = if (panelMotion.isReferenceMenuChild || playlistPickerPresentation) .5f else cardCenterYFraction,
                    bottomClearance = cardBottomClearance,
                    topClearance = cardTopClearance,
                    followSourceUpward = cardFollowSourceUpward,
                    horizontalPadding = cardHorizontalPadding,
                    centerAboveIme = cardCenterAboveIme,
                    onPlaced = {
                        transferDestination[0] = it
                        buttonExpansion?.updateDestination(it)
                    }) {
                    frameCard(Modifier.fillMaxWidth())
                }
            } else {
                frameCard(Modifier.padding(horizontal = 24.dp, vertical = 32.dp)
                    .widthIn(max = 480.dp).fillMaxWidth().align(Alignment.Center))
            }
            windowOverlay()
            // A retiring menu child gives More back to the real menu. Selecting its
            // original item re-grabs this panel through the child registry instead.
            if (referenceCard && !panelMotion.isReferenceMenuChild) {
                SourceSurfaceReopenTarget(
                    enabled = panelMotion.closing && panelMotion.canReopen && currentReopenAllowed,
                    sourceAnchor = { reopenMotionSourceKey?.let(surfaceSource::returnAnchor) },
                    movingCardBounds = { buttonExpansion?.paintedBoundsInScreen() },
                    // The source and its retiring card both re-grab this same panel.
                    // Keep the source stable across the moving rounded corner's hit gap.
                    sharedReopenOwner = true,
                    onReopen = { reopen() },
                    modifier = if (paintOnly) Modifier.clearAndSetSemantics { } else Modifier,
                    contentDescription = reopenContentDescription,
                    testTag = reopenTestTag,
                )
                exitTransferTarget?.let { target ->
                    // This action is explicitly authorized by the retained
                    // presentation. Its only hit pixels are the sibling's live
                    // clipped half, above the old card's same-action reopen node.
                    SourceSurfaceReopenTarget(
                        enabled = paintOnly && panelMotion.closing && panelMotion.canReopen &&
                            currentReopenAllowed && activeTransfer == null,
                        sourceAnchor = target.sourceAnchor,
                        movingCardBounds = { buttonExpansion?.paintedBoundsInScreen() },
                        onReopen = { currentTransferRequest(target.key) },
                        sharedReopenOwner = true,
                        contentDescription = target.contentDescription,
                        testTag = target.testTag,
                    )
                }
            }
            }
            if (backgroundPlaybackBar == null) pickerContent()
            else {
                val body = LocalGlassBackgroundBackdrop.current
                // The artist picker owns its Mini while it is open. Record that
                // actual bar over the safe page source before the picker samples it.
                ProvideNestedGlassBackdrop(body = body) { capture, completed ->
                    CompositionLocalProvider(LocalGlassReveal provides { 1f }) {
                        backgroundPlaybackBar(Modifier.align(Alignment.BottomCenter)
                            .clearAndSetSemantics { }.then(capture))
                    }
                    val backdrop = completed.takeIf { it.geometrySignal != null } ?: body
                    CompositionLocalProvider(
                        LocalGlassBackgroundBackdrop provides backdrop,
                        LocalCoverBackdrop provides backdrop,
                        LocalPopupCoverBackdrop provides backdrop,
                        LocalRootButtonCardBackdrop provides null,
                    ) { pickerContent() }
                }
            }
        }
    }
    }
    if (pageHandoff == null) {
        // Decide once per opening. A detached host dismisses instead of creating a new Window.
        if (siblingHost != null && inlineInHostWindow) {
            val modalFocus = remember { FocusRequester() }
            val focusManager = LocalFocusManager.current
            LaunchedEffect(siblingHost, paintOnly) { if (!paintOnly) modalFocus.requestFocus() }
            DisposableEffect(siblingHost, paintOnly) {
                onDispose {
                    if (!paintOnly && siblingHost.decorView.hasWindowFocus()) {
                        focusManager.clearFocus(force = true)
                        siblingHost.ownerView.requestFocus()
                    }
                }
            }
            // Settings is already outside the body's backdrop capture. Reuse its
            // composition (including vector resources), not a new ComposeView.
            CompositionLocalProvider(LocalModalSheetBackWindow provides siblingHost.window) {
                Box(Modifier.fillMaxSize().zIndex(100f).testTag(overlayTag)
                    .then(if (!paintOnly) Modifier
                    .focusProperties { exit = { FocusRequester.Cancel } }
                    .focusGroup().focusRequester(modalFocus).focusable() else Modifier)
                    .semantics { testTagsAsResourceId = true }
                ) { scene() }
            }
        } else if (siblingHost != null) {
            GlassDialogSiblingOverlay(siblingHost,
                onHostLost = { currentOnDismiss() }, overlayTag = overlayTag,
                retiringInput = if ((panelMotion.isReferenceMenuChild || explicitRetiringChild) && canReturnInput)
                    ({ effectiveInputHandoff?.returningToBrowse == true }) else null,
                content = scene)
        } else {
        Dialog(
            onDismissRequest = { if (canDismiss) dismiss() },
            properties = DialogProperties(usePlatformDefaultWidth = !fullWindowCard, decorFitsSystemWindows = false,
                dismissOnBackPress = false, dismissOnClickOutside = false),
            content = {
                FollowDisplayRefreshRate()
                // A native child Dialog owns its Back dispatcher even when opened
                // from a sibling overlay that supplies the Activity's Window.
                CompositionLocalProvider(LocalModalSheetBackWindow provides null) { scene() }
            },
        )
        }
    } else {
        BackHandler(enabled = canDismiss) { back() }
        val preparationPaint = remember { Paint().apply { alpha = 0f } }
        Box(Modifier.paintOnlyRetiringScene { panelMotion.closing && panelMotion.canReopen }.fillMaxSize().zIndex(100f)
            // Keep the scene placed to retain its coordinator GraphicsLayers. Alpha
            // alone does not exclude hits; this independent full-size clip does.
            // It is outside pageCapture and cannot alter the frozen snapshot.
            .graphicsLayer {
                this.clip = pageHandoff.isHidden
                this.shape = HiddenInlineSceneShape
            }
            .then(if (pageHandoff.acceptsInput) Modifier else Modifier.clearAndSetSemantics { })
            .then(if (pageHandoff.pending) Modifier.pointerInput(pageHandoff) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        .changes.forEach { it.consume() }
                }
            } else Modifier)
            .layout { measurable, constraints ->
                // Keep the live composition, placement and measured row geometry.
                // The outer hidden clip and cleared semantics exclude input/exposure
                // while its coordinator layers remain available to the underlay.
                val retained = measurable.measure(constraints)
                layout(retained.width, retained.height) {
                    if (pageHandoff.inlineScenePlaced) retained.place(0, 0)
                }
            }.drawWithContent {
                if (!pageHandoff.inlineOverlayPresented) {
                    // Hide the live carrier while the retained underlay is visible.
                    // Canvas traversal preserves its placed DrawNodes; return preparation
                    // records into its distinct layer without a second dim/card carrier.
                    val canvas = drawContext.canvas
                    canvas.saveLayer(Rect(Offset.Zero, size), preparationPaint)
                    try { drawContent() } finally { canvas.restore() }
                } else drawContent()
            }) { scene() }
    }
    }
    }
}

@Composable
private fun PlaylistSelectionHeader(
    song: Song?,
    onRefresh: (() -> Unit)?,
    refreshEnabled: Boolean,
    onDismiss: () -> Unit,
    dismissEnabled: Boolean,
    sourceMark: (@Composable () -> Unit)?,
    selectionTitle: String,
) {
    val colors = MaterialTheme.colorScheme
    val marquee = LocalSongMotion.current.spatialMotionEnabled && LocalDecorativeMotionAllowed.current
    Row(
        Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }.testTag("collect_playlist_header")
            .padding(start = 18.dp, end = 9.dp, top = 15.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (song != null) {
            ArtworkImage(song.albumArtUri, Modifier.size(48.dp), cornerRadius = 13.dp, fallbackSeed = song.albumId)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song?.title?.takeIf(String::isNotBlank) ?: selectionTitle,
                    modifier = Modifier.weight(1f, fill = sourceMark == null)
                        .songMetadataMarquee(enabled = marquee && song != null)
                        .testTag("collect_playlist_title"),
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = PageHeaderMetrics.CompactTitleSize,
                    fontWeight = PageHeaderMetrics.TitleWeight,
                    color = colors.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = if (marquee && song != null) TextOverflow.Clip else TextOverflow.Ellipsis,
                )
                if (sourceMark != null) {
                    Spacer(Modifier.width(4.dp))
                    sourceMark()
                }
            }
            if (song != null) Text(
                text = song.displayArtist,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant.copy(alpha = .84f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(PageHeaderMetrics.ButtonContentGap))
        if (onRefresh != null) {
            IconButton(onClick = onRefresh, enabled = refreshEnabled, trackSource = false,
                modifier = Modifier.size(PageHeaderMetrics.TouchSize).testTag("collect_playlist_refresh")) {
                Icon(Icons.Filled.Refresh, stringResource(R.string.refresh_playlist), Modifier.size(PageHeaderMetrics.IconSize),
                    tint = colors.onSurfaceVariant.copy(alpha = if (refreshEnabled) .76f else .38f))
            }
        }
        IconButton(onClick = onDismiss, enabled = dismissEnabled,
            modifier = Modifier.size(PageHeaderMetrics.TouchSize).testTag("collect_playlist_close")) {
            Icon(Icons.Filled.Close, "关闭", Modifier.size(PageHeaderMetrics.IconSize),
                tint = colors.onSurfaceVariant.copy(alpha = .76f))
        }
    }
}

@Composable
private fun PlaylistPickerHeader(
    title: String,
    song: Song?,
    onDismiss: () -> Unit,
    dismissEnabled: Boolean = true,
    titleMaxLines: Int = 1,
    onNavigateBack: (() -> Unit)? = null,
    animateHeaderChanges: Boolean = false,
) {
    val motion = LocalSongMotion.current
    val animatedHeader = animateHeaderChanges && motion.animationsEnabled
    val targetStartPadding = if (onNavigateBack != null) 9.dp else 18.dp
    val startPadding = if (animatedHeader) animateDpAsState(
        targetValue = targetStartPadding,
        animationSpec = motion.response(260),
        label = "dialogHeaderStartPadding",
    ).value else targetStartPadding
    val backIcon: @Composable () -> Unit = {
        IconButton(onClick = { onNavigateBack?.invoke() }, enabled = dismissEnabled && onNavigateBack != null,
            modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "返回上一级",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.76f),
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(4.dp))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startPadding,
                end = 9.dp, top = 15.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (animatedHeader) {
            AnimatedVisibility(
                visible = onNavigateBack != null,
                enter = if (motion.spatialMotionEnabled) {
                    expandHorizontally(motion.response(260), expandFrom = Alignment.Start) +
                        fadeIn(motion.optical(180))
                } else fadeIn(motion.optical(180)),
                exit = if (motion.spatialMotionEnabled) {
                    shrinkHorizontally(motion.response(260), shrinkTowards = Alignment.Start) +
                        fadeOut(motion.optical(180))
                } else fadeOut(motion.optical(180)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) { backIcon() }
            }
        } else if (onNavigateBack != null) backIcon()
        song?.let {
            ArtworkImage(
                uri = it.albumArtUri,
                modifier = Modifier.size(48.dp),
                cornerRadius = 13.dp,
                fallbackSeed = it.albumId,
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            if (animatedHeader) {
                val direction = if (onNavigateBack != null) 1 else -1
                AnimatedContent(
                    targetState = title,
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.CenterStart,
                    transitionSpec = {
                        ((fadeIn(motion.optical(180)) + slideInHorizontally(motion.response(260)) {
                            if (motion.spatialMotionEnabled) direction * it / 18 else 0
                        }) togetherWith (fadeOut(motion.optical(180)) + slideOutHorizontally(motion.response(260)) {
                            if (motion.spatialMotionEnabled) -direction * it / 18 else 0
                        })).using(SizeTransform(clip = true) { _, _ -> motion.response(260) })
                    },
                    label = "dialogHeaderTitle",
                ) { visibleTitle ->
                    Text(
                        text = visibleTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = titleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            song?.let {
                Text(
                    text = "${it.title} · ${it.displayArtist}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.84f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onDismiss, enabled = dismissEnabled, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "关闭",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.76f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun PlaylistPickerRow(
    item: PlaylistPickerItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(shape)
            // The dialog's single playback-glass carrier owns the material. Rows
            // keep ordinary hit/press feedback without another refractive lens.
            .liquidTouchLight(shape)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button }
            .padding(start = 16.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlaylistPickerLeading(item)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun PlaylistPickerLeading(item: PlaylistPickerItem) {
    val shape = RoundedCornerShape(12.dp)
    when (item.leadingKind) {
        PlaylistPickerLeadingKind.FAVORITE -> Box(
            modifier = Modifier
                .size(44.dp)
                .clip(shape)
                .background(
                    Brush.linearGradient(
                        listOf(SoftLiquidActiveTint, Color(0xFF75665B)),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            SoftLiquidIcon(
                glyph = SoftLiquidGlyph.FAVORITE_FILLED,
                contentDescription = null,
                modifier = Modifier.size(23.dp),
                tint = SoftLiquidPearlWhite,
            )
        }

        PlaylistPickerLeadingKind.ADD -> Box(
            modifier = Modifier
                .size(44.dp)
                .clip(shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(23.dp),
            )
        }

        PlaylistPickerLeadingKind.PLATFORM -> Box(
            modifier = Modifier
                .size(44.dp)
                .clip(shape)
                .background(Color.White.copy(alpha = 0.24f)),
            contentAlignment = Alignment.Center,
        ) {
            item.source?.let {
                PlatformLogo(source = it, modifier = Modifier.size(28.dp), contentDescription = null)
            }
        }

        PlaylistPickerLeadingKind.ARTWORK -> ArtworkImage(
            uri = item.artworkUri,
            modifier = Modifier.size(44.dp),
            cornerRadius = 12.dp,
            fallbackSeed = item.fallbackSeed,
        )
    }
}

@Composable
private fun PickerMessage(message: String, loading: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(190.dp)
            .padding(horizontal = 28.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(30.dp),
                color = MaterialTheme.colorScheme.onSurface,
                strokeWidth = 2.5.dp,
            )
            Spacer(Modifier.height(14.dp))
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
