package com.songguomusic.app.ui.screens.mine

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.PlatformQrLoginType
import com.songguomusic.app.data.remote.NeteaseSession
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.ui.components.GlassDialogWindow
import com.songguomusic.app.ui.components.AccountCardHost
import com.songguomusic.app.followDisplayRefreshRate
import com.songguomusic.app.ui.components.LocalModalSheetBackWindow
import com.songguomusic.app.ui.components.SettingsReferenceGlassBackground
import com.songguomusic.app.ui.components.SourceSurfaceReopenTarget
import com.songguomusic.app.ui.components.rememberButtonGlassExpansion
import com.songguomusic.app.ui.components.LocalGlassReveal
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.SettingsReferenceGlassInk
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.LocalRootCardSlotBridge
import com.songguomusic.app.ui.components.RootCardSlotBridge
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.components.ProvideFloatingGlassBackdrop
import com.songguomusic.app.ui.components.rememberGlassPanelMotion
import com.songguomusic.app.ui.components.GlassPanelMotion
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.SettingsCardSourceKey
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.SurfaceHandoff
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.LocalPagerTapRecovery
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.screens.home.ListeningCardPalette

internal const val HomeAccountsSourceKey = "home:music-accounts"

private sealed interface HomeAccountLoginPage {
    data object Netease : HomeAccountLoginPage
    data object QqChoice : HomeAccountLoginPage
    data object KugouChoice : HomeAccountLoginPage
    data class PlatformQr(val type: PlatformQrLoginType) : HomeAccountLoginPage
}

/** Data only: an opening still creates and disposes its real card and input owners. */
private data class HomeAccountsContent(
    val accounts: List<MusicAccountUiModel>,
    val palette: ListeningCardPalette,
    val neteaseSession: NeteaseSession?,
    val qqSession: PlatformSession?,
    val kugouSession: PlatformSession?,
    val qishuiSession: PlatformSession?,
    val bodianSession: PlatformSession?,
)

@Composable
private fun rememberHomeAccountsContent(viewModel: MineViewModel, playbackGlassColor: Color): HomeAccountsContent {
    // These are already hot StateFlows. Keep display subscriptions/model derivation
    // at the stable owner, rather than starting nine collectors during every morph.
    val accountOrder by viewModel.accountOrder.collectAsStateWithLifecycle()
    val neteaseSession by viewModel.neteaseSession.collectAsStateWithLifecycle()
    val qqSession by viewModel.qqSession.collectAsStateWithLifecycle()
    val kugouSession by viewModel.kugouSession.collectAsStateWithLifecycle()
    val qishuiSession by viewModel.qishuiSession.collectAsStateWithLifecycle()
    val bodianSession by viewModel.bodianSession.collectAsStateWithLifecycle()
    val neteasePlaylists by viewModel.neteasePlaylists.collectAsStateWithLifecycle()
    val platformPlaylists by viewModel.platformPlaylists.collectAsStateWithLifecycle()
    val cloudLoading by viewModel.cloudLoading.collectAsStateWithLifecycle()
    val platformLoading by viewModel.platformPlaylistLoading.collectAsStateWithLifecycle()
    val accounts = remember(accountOrder, neteaseSession, qqSession, kugouSession, qishuiSession, bodianSession,
        neteasePlaylists, platformPlaylists, cloudLoading, platformLoading) {
        buildMusicAccountModels(accountOrder, neteaseSession,
            mapOf(
                MusicSource.QQ to qqSession,
                MusicSource.KUGOU to kugouSession,
                MusicSource.QISHUI to qishuiSession,
                MusicSource.BODIAN to bodianSession,
            ),
            neteasePlaylists.size, platformPlaylists.mapValues { it.value.size },
            platformLoading + if (cloudLoading) setOf(MusicSource.NETEASE) else emptySet())
    }
    val palette = remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) }
    return remember(accounts, palette, neteaseSession, qqSession, kugouSession, qishuiSession, bodianSession) {
        HomeAccountsContent(accounts, palette, neteaseSession, qqSession, kugouSession, qishuiSession, bodianSession)
    }
}

/** The visible account surface shares Root's MineViewModel without owning the library page gate. */
@Composable
internal fun HomeAccountsPopup(
    visible: Boolean,
    viewModel: MineViewModel,
    playbackGlassColor: Color,
    horizontalPadding: Dp,
    onDismiss: () -> Unit,
    onSettingsDuringClose: (SurfaceHandoff) -> Boolean,
    onSettingsTransferFinished: (SurfaceHandoff, Boolean) -> Unit,
    entryHandoff: SurfaceHandoff? = null,
    loginRequestKey: String? = null,
    onLoginRequestConsumed: () -> Unit = {},
    onLegacyPanelChanged: ((GlassPanelMotion?) -> Unit)? = null,
) {
    val content = rememberHomeAccountsContent(viewModel, playbackGlassColor)
    val shared = LocalRootCardSlotBridge.current
    val surfaceActive = visible && (shared == null || shared.active)
    LifecycleResumeEffect(surfaceActive, viewModel) {
        viewModel.setAccountSurfaceActive(surfaceActive)
        onPauseOrDispose { viewModel.setAccountSurfaceActive(false) }
    }
    // Removing this branch gives every new opening its own compact UI state. It never writes
    // the former library accountsExpanded preference and leaves the underlying page scroll alone.
    if (visible) CompositionLocalProvider(LocalPagerTapRecovery provides null) {
        HomeAccountsWindow(viewModel, playbackGlassColor, horizontalPadding, content, onDismiss,
            onSettingsDuringClose, onSettingsTransferFinished, entryHandoff, loginRequestKey, onLoginRequestConsumed,
            onLegacyPanelChanged)
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun HomeAccountsWindow(
    viewModel: MineViewModel,
    playbackGlassColor: Color,
    horizontalPadding: Dp,
    content: HomeAccountsContent,
    onDismiss: () -> Unit,
    onSettingsDuringClose: (SurfaceHandoff) -> Boolean,
    onSettingsTransferFinished: (SurfaceHandoff, Boolean) -> Unit,
    entryHandoff: SurfaceHandoff?,
    loginRequestKey: String?,
    onLoginRequestConsumed: () -> Unit,
    onLegacyPanelChanged: ((GlassPanelMotion?) -> Unit)?,
) {
    val shared = LocalRootCardSlotBridge.current
    val accounts = content.accounts
    val palette = content.palette
    val neteaseSession = content.neteaseSession
    val qqSession = content.qqSession
    val kugouSession = content.kugouSession
    val qishuiSession = content.qishuiSession
    val bodianSession = content.bodianSession
    var sourceOwnsBack by remember { mutableStateOf(false) }
    var sourceBack by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var loginPage by remember { mutableStateOf<HomeAccountLoginPage?>(null) }
    val showNeteaseLogin = loginPage == HomeAccountLoginPage.Netease
    val platformQrType = (loginPage as? HomeAccountLoginPage.PlatformQr)?.type
    val savedKugouEditions by viewModel.savedKugouEditions.collectAsStateWithLifecycle()
    val activeKugouSession by viewModel.kugouSession.collectAsStateWithLifecycle()
    val savedKugouStatus by viewModel.savedKugouStatus.collectAsStateWithLifecycle()
    val sourceListState = rememberSaveableStateHolder()
    var ownsNeteaseLogin by remember { mutableStateOf(false) }
    var ownsPlatformLogin by remember { mutableStateOf(false) }
    // The account list has no reason to collect a login ticket.
    val loginTicket = if (showNeteaseLogin) viewModel.loginTicket.collectAsStateWithLifecycle().value else null
    val loginStatus = if (showNeteaseLogin) viewModel.loginStatus.collectAsStateWithLifecycle().value else ""
    val platformTicket = if (platformQrType != null) viewModel.platformQrTicket.collectAsStateWithLifecycle().value else null
    val platformStatus = if (platformQrType != null) viewModel.platformQrStatus.collectAsStateWithLifecycle().value else ""
    val ownsQishui = ownsPlatformLogin && platformQrType == PlatformQrLoginType.QISHUI
    val verification = if (ownsQishui) viewModel.qishuiVerification.collectAsStateWithLifecycle().value else null
    val retryQishui = if (ownsQishui) viewModel.qishuiQrRetryRequired.collectAsStateWithLifecycle().value else false
    val panel = shared?.panel ?: rememberGlassPanelMotion(kind = SourceSurfaceKind.PANEL, sourceKey = HomeAccountsSourceKey,
        entryHandoff = entryHandoff)
    val latestPanelObserver by rememberUpdatedState(onLegacyPanelChanged)
    if (shared == null) DisposableEffect(panel) {
        latestPanelObserver?.invoke(panel)
        onDispose { latestPanelObserver?.invoke(null) }
    }
    // A retiring sibling supplies the entry pose, while the account button still
    // supplies this card's final placement. Retain it when Root clears the token.
    val entryPlacementAnchor = remember { entryHandoff?.returnAnchor }
    val buttonExpansion = if (shared == null) rememberButtonGlassExpansion(panel, enabled = true,
        light = LocalSurfaceSource.current.accountLiquidLight,
        profile = com.songguomusic.app.ui.components.ButtonGlassExpansionProfile.POPOVER,
        expandedElevationDp = 12f) else null
    val currentDismiss by rememberUpdatedState(onDismiss)
    val currentSettingsDuringClose by rememberUpdatedState(onSettingsDuringClose)
    val currentTransferFinished by rememberUpdatedState(onSettingsTransferFinished)
    val surfaceSource = LocalSurfaceSource.current
    val accountVisual = rememberSurfaceVisual()
    var accountDestination by remember { mutableStateOf<Rect?>(null) }
    var activeTransfer by remember { mutableStateOf<SurfaceHandoff?>(null) }
    val density = LocalDensity.current

    fun cancelOwnedLogins() {
        if (ownsNeteaseLogin) viewModel.cancelNeteaseLogin()
        if (ownsPlatformLogin) viewModel.cancelPlatformQrLogin()
        ownsNeteaseLogin = false
        ownsPlatformLogin = false
    }
    val latestCleanup by rememberUpdatedState<() -> Unit>({ cancelOwnedLogins() })
    DisposableEffect(viewModel) {
        onDispose { activeTransfer?.complete(); latestCleanup() }
    }
    // A regular Activity pause is required while scanning in another platform app. Only
    // dismissal/disposal cancels our QR jobs; the surface visibility gate pauses independently.
    LaunchedEffect(showNeteaseLogin, loginTicket, loginStatus, neteaseSession) {
        if (showNeteaseLogin && loginTicket == null && loginStatus == "登录成功") {
            loginPage = null
            ownsNeteaseLogin = false
        }
    }
    LaunchedEffect(platformQrType, platformTicket, platformStatus, qqSession, kugouSession, qishuiSession, bodianSession) {
        if (platformQrType != null && platformTicket == null && platformStatus == "登录成功") {
            loginPage = null
            ownsPlatformLogin = false
        }
    }
    fun dismiss() {
        if (!panel.closing) {
            if (shared != null) shared.close() else panel.dismiss { currentDismiss() }
        }
    }
    fun backFromLogin(): Boolean {
        when (val page = loginPage) {
            null -> return false
            HomeAccountLoginPage.Netease -> {
                cancelOwnedLogins()
                loginPage = null
            }
            HomeAccountLoginPage.QqChoice, HomeAccountLoginPage.KugouChoice -> loginPage = null
            is HomeAccountLoginPage.PlatformQr -> {
                cancelOwnedLogins()
                loginPage = when (page.type) {
                    PlatformQrLoginType.QQ, PlatformQrLoginType.QQ_WECHAT -> HomeAccountLoginPage.QqChoice
                    PlatformQrLoginType.KUGOU, PlatformQrLoginType.KUGOU_CONCEPT -> HomeAccountLoginPage.KugouChoice
                    PlatformQrLoginType.QISHUI, PlatformQrLoginType.BODIAN -> null
                }
            }
        }
        return true
    }
    fun onCardBack() {
        if (!backFromLogin() && sourceBack?.invoke() != true) dismiss()
    }
    shared?.installBack(ownsChild = { loginPage != null || sourceOwnsBack }, gesture = null,
        onBack = ::onCardBack)

    fun startPlatform(type: PlatformQrLoginType) {
        loginPage = HomeAccountLoginPage.PlatformQr(type)
        ownsPlatformLogin = true
        viewModel.startPlatformQrLogin(type)
    }
    val onLogin: (MusicSource) -> Unit = { source ->
        when (source) {
            MusicSource.NETEASE -> {
                loginPage = HomeAccountLoginPage.Netease
                ownsNeteaseLogin = true
                viewModel.startNeteaseLogin()
            }
            MusicSource.QQ -> loginPage = HomeAccountLoginPage.QqChoice
            MusicSource.KUGOU -> {
                viewModel.clearSavedKugouStatus()
                loginPage = HomeAccountLoginPage.KugouChoice
            }
            MusicSource.QISHUI -> startPlatform(PlatformQrLoginType.QISHUI)
            MusicSource.BODIAN -> startPlatform(PlatformQrLoginType.BODIAN)
            MusicSource.SPOTIFY, MusicSource.LOCAL, MusicSource.PLUGIN -> Unit
        }
    }
    val shape = RoundedCornerShape(30.dp)
    val motion = LocalSongMotion.current

    SharedAwareAccountCardHost(shared, onDismiss = ::dismiss,
        returningInput = panel.closing,
        concealTransferredSource = { activeTransfer != null &&
            (accountVisual.replaced() || panel.sourceReturnHandoff.sourceOwnsPixels) }) { inline ->
        val dialogView = LocalView.current
        val dialogContent = dialogView.parent as? android.view.ViewGroup
        val dialogWindow = (dialogContent as? DialogWindowProvider)?.window
        val transferWindow = dialogWindow ?: LocalModalSheetBackWindow.current
        // Keep the outgoing pixels available, but allow the incoming Settings
        // presentation and its Back handler to own input during the transfer.
        DisposableEffect(dialogWindow, activeTransfer != null) {
            val flags = android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            val added = if (activeTransfer != null && dialogWindow != null)
                flags and dialogWindow.attributes.flags.inv() else 0
            if (added != 0) dialogWindow?.addFlags(added)
            onDispose { if (added != 0) dialogWindow?.clearFlags(added) }
        }
        SharedAwareAccountBackdrop(shared) {
        // Ordinary closing still owns repeated Back, independently of returned
        // pointer input. A real sibling transfer retires this native callback
        // before the incoming card installs its own gesture owner.
        if (shared == null && (!inline || !panel.closing || activeTransfer == null)) GlassDialogWindow(panel,
            enabled = !panel.closing, inPlaceBack = loginPage != null || sourceOwnsBack,
            fillDisplayBounds = true, onDismiss = ::onCardBack)
        CompositionLocalProvider(LocalGlassComponent provides GlassComponent.OTHER,
            LocalPlaybackGlassOptics provides false,
            LocalGlassReveal provides { panel.visualProgress },
            LocalContentColor provides SettingsReferenceGlassInk) {
        GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
        Box(Modifier.fillMaxSize().followDisplayRefreshRate().semantics { testTagsAsResourceId = true }) {
            // Like settings, the live page keeps its brightness during the liquid handoff.
            if (shared == null && (!inline || !panel.closing)) Box(Modifier.matchParentSize()
                .clickable(interactionSource = null, indication = null, enabled = !panel.closing, onClick = ::dismiss)
                .clearAndSetSemantics { })
            // The capsule is the travelling glass; place the menu relative to
            // the account icon's own hit area so it remains on the right.
            HomeAccountsPlacement(anchor = { (shared?.sourceAnchor() ?: entryPlacementAnchor?.invoke() ?: panel.anchor)?.let { source ->
                source.visibleBounds?.let { source.copy(bounds = it) } ?: source
            } }, horizontalPadding = horizontalPadding,
                onPlaced = {
                    shared?.onPlaced(it)
                    if (accountDestination != it) accountDestination = it
                    buttonExpansion?.updateDestination(it)
                }, placeContent = { shared?.participating != false }) {
                val actionsEnabled = !panel.closing && !panel.previewing && (shared == null || shared.active)
                Box((if (shared != null) shared.bodyModifier() else Modifier.graphicsLayer { alpha = if (accountVisual.replaced()) 0f else 1f }
                        .recordSurfaceVisual(accountVisual)
                        .then(buttonExpansion?.motionModifier() ?: Modifier))
                        .testTag("home_accounts_popup")
                        .semantics { paneTitle = "切换音源并登录"; dismiss { dismiss(); true } }
                        .pointerInput(panel.closing) {
                            if (panel.closing) awaitPointerEventScope {
                                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }) {
                        if (shared == null) SettingsReferenceGlassBackground(shape, Modifier.matchParentSize()
                            .then(buttonExpansion?.carrierModifier() ?: Modifier), playbackGlassColor,
                            expansion = buttonExpansion, playbackMaterial = true)
                        Box(Modifier.fillMaxWidth()
                            .clip(shape)
                            .then(buttonExpansion?.contentModifier() ?: Modifier)) {
                            AnimatedContent(
                                targetState = loginPage,
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.BottomEnd,
                                transitionSpec = {
                                    // Root animates the carrier to the measured page.
                                    (fadeIn(motion.optical(140)) togetherWith fadeOut(motion.optical(90))).using(null)
                                },
                                label = "Account login content",
                            ) { page ->
                                val current = page == loginPage && actionsEnabled
                                Box(if (page == loginPage) Modifier else Modifier.clearAndSetSemantics { }) {
                                    val back: () -> Unit = { if (current) backFromLogin() }
                                    when (page) {
                                        null -> sourceListState.SaveableStateProvider("source-list") {
                                            MusicSourceSwitcher(
                                                accounts = accounts, palette = palette, onLogin = onLogin,
                                                onRefresh = { source ->
                                                    if (source == MusicSource.NETEASE) viewModel.forceRefreshCloudPlaylists()
                                                    else viewModel.forceRefreshPlatformPlaylists(source)
                                                },
                                                onLogout = { source ->
                                                    if (source == MusicSource.NETEASE) viewModel.logoutNetease()
                                                    else viewModel.logoutPlatform(source)
                                                },
                                                onSourceSelected = ::dismiss,
                                                onCompactDismiss = ::dismiss,
                                                modifier = Modifier.fillMaxWidth().heightIn(max = 540.dp),
                                                enabled = current,
                                                loginRequestKey = loginRequestKey,
                                                onLoginRequestConsumed = onLoginRequestConsumed,
                                                onBackHandlerChanged = { sourceBack = it },
                                                onBackStateChanged = { sourceOwnsBack = it },
                                            )
                                        }
                                        HomeAccountLoginPage.Netease -> ModularNeteaseLoginContent(
                                            ticket = loginTicket,
                                            status = loginStatus,
                                            onRefresh = { if (current) viewModel.startNeteaseLogin() },
                                            onDismiss = back,
                                        )
                                        HomeAccountLoginPage.QqChoice -> QqLoginChoiceContent(
                                            onSelect = { if (current) startPlatform(it) },
                                            onDismiss = back,
                                        )
                                        HomeAccountLoginPage.KugouChoice -> KugouLoginChoiceContent(
                                            onSelect = { if (current) startPlatform(it) },
                                            savedEditions = activeKugouSession?.kugouEdition?.let { savedKugouEditions - it }
                                                ?: savedKugouEditions,
                                            savedStatus = savedKugouStatus,
                                            onUseSaved = { edition ->
                                                if (current) viewModel.useSavedKugouEdition(edition) {
                                                    if (loginPage == HomeAccountLoginPage.KugouChoice) loginPage = null
                                                }
                                            },
                                            onDismiss = back,
                                        )
                                        is HomeAccountLoginPage.PlatformQr -> PlatformQrLoginContent(
                                            type = page.type,
                                            ticket = platformTicket?.takeIf { it.type == page.type && verification == null },
                                            status = if (verification != null) "请完成汽水音乐安全验证" else platformStatus,
                                            retryRequired = page.type == PlatformQrLoginType.QISHUI && retryQishui,
                                            onRefresh = { if (current) startPlatform(page.type) },
                                            onDismiss = back,
                                        )
                                    }
                                }
                            }
                        }
                }
            }
            if (shared == null) SourceSurfaceReopenTarget(
                enabled = panel.closing && panel.canReopen && activeTransfer == null,
                sourceAnchor = { panel.anchor },
                movingCardBounds = { buttonExpansion?.paintedBoundsInScreen() },
                onReopen = { panel.reopen() },
                contentDescription = "重新打开音源切换与登录",
                testTag = "accounts_source_reopen",
                sharedReopenOwner = true,
            )
            // The clicked half becomes a new destination while the current
            // account outline and display list remain alive for its first frame.
            if (shared == null) SourceSurfaceReopenTarget(
                enabled = panel.closing && panel.canReopen && activeTransfer == null,
                sourceAnchor = { surfaceSource.returnAnchor(SettingsCardSourceKey) },
                movingCardBounds = { buttonExpansion?.paintedBoundsInScreen() },
                onReopen = {
                    val expansion = buttonExpansion
                    val destination = accountDestination
                    val painted = expansion?.paintedBoundsInScreen()
                    if (panel.closing && panel.canReopen && activeTransfer == null &&
                        transferWindow != null && expansion != null && destination != null && painted != null &&
                        painted.width > 0f && painted.height > 0f && accountVisual.available &&
                        !accountVisual.layer.isReleased && accountVisual.layer.size.width > 0 &&
                        accountVisual.layer.size.height > 0 && panel.holdExitForTransfer()) {
                        val held = expansion.paintedBoundsInScreen() ?: painted
                        val corner = with(density) { expansion.carrierCornerRadiusDp().dp.toPx() }
                        accountVisual.recordedVisualOffset = held.center - destination.center
                        // Once the old card has actually returned its pixels, the
                        // capsule itself is already the live source for Settings.
                        val entry = if (panel.sourceReturnHandoff.sourceOwnsPixels)
                            surfaceSource.returnAnchor(SettingsCardSourceKey)
                        else SurfaceAnchor(held, corner, visual = accountVisual, continuousPanel = true)
                        if (entry == null) {
                            panel.resumeExitAfterTransfer()
                            return@SourceSurfaceReopenTarget
                        }
                        lateinit var transfer: SurfaceHandoff
                        transfer = SurfaceHandoff(onCovered = {
                            if (activeTransfer === transfer) {
                                val arrived = transfer.progress >= .995f
                                val returnToSource = !arrived && transfer.consumeReturnToSource()
                                activeTransfer = null
                                if (arrived) panel.finishPendingExit()
                                else if (!returnToSource || !panel.reopenAfterTransferredReturn()) panel.resumeExitAfterTransfer()
                                currentTransferFinished(transfer, arrived)
                            }
                        }, entryAnchor = entry,
                            returnAnchor = { surfaceSource.returnAnchor(SettingsCardSourceKey) },
                            returnsToRetainedEntry = panel.returnsToRetainedEntry)
                        activeTransfer = transfer
                        if (!currentSettingsDuringClose(transfer)) transfer.complete()
                    }
                },
                contentDescription = "打开设置",
                testTag = "settings_during_accounts_close",
                sharedReopenOwner = true,
            )
        }
        }
        }
        }
    }
    // Host one verification view, independent of outgoing and incoming AnimatedContent pages.
    if (verification != null && !panel.closing) QishuiVerificationDialog(verification)
}

@Composable
private fun SharedAwareAccountCardHost(
    shared: RootCardSlotBridge?, onDismiss: () -> Unit, returningInput: Boolean,
    concealTransferredSource: () -> Boolean, content: @Composable (Boolean) -> Unit,
) {
    if (shared != null) content(true)
    else AccountCardHost(onDismiss, returningInput, concealTransferredSource, content)
}

@Composable
private fun SharedAwareAccountBackdrop(shared: RootCardSlotBridge?, content: @Composable () -> Unit) {
    if (shared != null) content() else ProvideFloatingGlassBackdrop(content = content)
}
