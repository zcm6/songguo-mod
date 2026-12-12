package com.songguomusic.app.ui.screens.mine

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.PluginLoginRequest
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalOnboardingAnchors
import com.songguomusic.app.ui.components.LocalRootCardSlotBridge
import com.songguomusic.app.ui.components.MusicSourceAccountMark
import com.songguomusic.app.ui.components.MusicSourceMark
import com.songguomusic.app.ui.components.SettingsReferenceGlassInk
import com.songguomusic.app.ui.components.SettingsReferenceGlassSecondaryInk
import com.songguomusic.app.ui.components.onboardingAnchor
import com.songguomusic.app.ui.components.songMetadataMarquee
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.screens.plugins.PluginLoginHost
import com.songguomusic.app.ui.screens.plugins.PluginManagementViewModel
import com.songguomusic.app.ui.theme.SongText as Text

private val SourceCardSwipeThreshold = 42.dp
private val SourceLogoutButtonSize = 44.dp
private val SourceCheckSize = 18.dp

private class SourceCardListPull {
    var pointerDown = false
    var distance = 0f
}

/** Both lists use the root account glass and its original source handoff. */
@Composable
internal fun MusicSourceSwitcher(
    accounts: List<MusicAccountUiModel>,
    palette: ListeningCardPalette,
    onLogin: (MusicSource) -> Unit,
    onRefresh: (MusicSource) -> Unit,
    onLogout: (MusicSource) -> Unit,
    onSourceSelected: () -> Unit,
    onCompactDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onBackHandlerChanged: ((() -> Boolean)?) -> Unit = {},
    onBackStateChanged: (Boolean) -> Unit = {},
    loginRequestKey: String? = null,
    onLoginRequestConsumed: () -> Unit = {},
) {
    val viewModel: MusicSourceSwitcherViewModel = hiltViewModel(key = "source-switcher")
    val pluginViewModel: PluginManagementViewModel = hiltViewModel(key = "source-switcher-plugin")
    val state by viewModel.state.collectAsStateWithLifecycle()
    val plugins by viewModel.plugins.collectAsStateWithLifecycle()
    val pluginState by pluginViewModel.state.collectAsStateWithLifecycle()
    val pluginRequest = if (pluginState.loginInProgress)
        pluginViewModel.repository.loginRequest.collectAsStateWithLifecycle().value else null
    val pluginPrompt = pluginRequest?.takeIf { !it.web && it.pluginId == pluginState.pluginId }
    var refreshingPrompt by remember { mutableStateOf<PluginLoginRequest?>(null) }
    val promptPage = refreshingPrompt ?: pluginPrompt
    val pluginAccounts = remember(plugins, state.accountRevision, pluginState.pluginId, pluginState.account) {
        plugins.filter { it.enabled }.mapNotNull { plugin ->
            viewModel.pluginAccount(plugin.manifest.id)?.let { plugin.manifest.id to it }
        }.toMap()
    }
    var complete by rememberSaveable { mutableStateOf(loginRequestKey != null) }
    var enteredFullFromQuick by rememberSaveable { mutableStateOf(false) }
    val rows = remember(accounts, plugins, pluginAccounts, complete) {
        sourceSwitcherRows(accounts, plugins, pluginAccounts, expanded = complete)
    }
    val onboardingAnchors = LocalOnboardingAnchors.current
    DisposableEffect(onboardingAnchors, complete, enabled) {
        onboardingAnchors.accountSheetExpanded.value = enabled && complete
        onDispose { onboardingAnchors.accountSheetExpanded.value = false }
    }
    val canReturnToQuick = enteredFullFromQuick && complete
    val card = LocalRootCardSlotBridge.current
    val density = LocalDensity.current
    val motion = LocalSongMotion.current
    val busy = state.loading || state.openingPluginId != null || pluginState.loading || pluginState.operation != null
    val canCancel = state.openingPluginId != null || pluginState.loading || pluginState.operation != null
    val canExpand = enabled && !complete && !canCancel
    val canFold = enabled && complete && canReturnToQuick && !canCancel
    val showHint = (!complete || canReturnToQuick) && !canCancel
    val quickScroll = rememberLazyListState()
    val fullScroll = rememberLazyListState()
    var armedLogout by remember { mutableStateOf<String?>(null) }
    var movingLogout by remember { mutableStateOf<String?>(null) }
    var swipeProgress by remember { mutableFloatStateOf(0f) }
    var compactOnReopen by remember { mutableStateOf(false) }
    val currentSelectionFinished by rememberUpdatedState {
        compactOnReopen = true
        onSourceSelected()
    }
    fun selectBuiltin(source: MusicSource) {
        pluginViewModel.leaveSection()
        viewModel.selectBuiltin(source)
        currentSelectionFinished()
    }
    fun openPlugin(id: String, select: Boolean, onReady: () -> Unit = {}) {
        pluginViewModel.leaveSection()
        viewModel.openPlugin(id, select, pluginViewModel::awaitPendingOperation, onReady)
    }
    fun startPluginLogin(id: String) {
        complete = true
        openPlugin(id, select = false) { pluginViewModel.loginSource(id) }
    }
    fun returnToQuick() {
        armedLogout = null
        complete = false
        enteredFullFromQuick = false
    }
    fun expandFullList() {
        if (!canExpand) return
        enteredFullFromQuick = true
        complete = true
    }
    fun cancelPending() {
        refreshingPrompt = null
        viewModel.cancelPendingOpen()
        pluginViewModel.leaveSection()
    }
    fun cancelPluginPrompt() {
        pluginPrompt?.let { pluginViewModel.repository.finishLogin(it.token, null, cancelled = true) }
        if (refreshingPrompt != null) cancelPending()
    }
    fun pluginPending(id: String): Boolean = state.openingPluginId == id ||
        (pluginState.pluginId == id && (pluginState.loading || pluginState.operation != null))
    val latestExpand by rememberUpdatedState(::expandFullList)
    val latestFold by rememberUpdatedState(::returnToQuick)
    val latestCompactDismiss by rememberUpdatedState(onCompactDismiss)
    val swipeThreshold = with(density) { SourceCardSwipeThreshold.toPx() }
    val sourceHaptics by rememberUpdatedState(LocalHapticFeedback.current)
    val listPull = remember { SourceCardListPull() }
    val topPullAvailable by rememberUpdatedState(canFold)
    val topPullConnection = remember(fullScroll, swipeThreshold) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!topPullAvailable || !listPull.pointerDown || source != NestedScrollSource.UserInput ||
                    available.y >= 0f || listPull.distance <= 0f) return Offset.Zero
                val reverse = available.y.coerceAtLeast(-listPull.distance)
                listPull.distance += reverse
                swipeProgress = (listPull.distance / swipeThreshold).coerceIn(0f, 1f)
                return Offset(0f, reverse)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!topPullAvailable || !listPull.pointerDown || source != NestedScrollSource.UserInput ||
                    fullScroll.canScrollBackward || available.y <= 0f) return Offset.Zero
                // Scroll the list to its top before counting any remaining finger travel.
                val wasReady = listPull.distance >= swipeThreshold
                listPull.distance += available.y
                val nowReady = listPull.distance >= swipeThreshold
                if (!wasReady && nowReady) {
                    sourceHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                swipeProgress = (listPull.distance / swipeThreshold).coerceIn(0f, 1f)
                return Offset(0f, available.y)
            }
        }
    }
    val back = {
        when {
            promptPage != null -> {
                cancelPluginPrompt()
                true
            }
            armedLogout != null -> {
                armedLogout = null
                true
            }
            canCancel -> {
                cancelPending()
                true
            }
            canReturnToQuick -> {
                returnToQuick()
                true
            }
            else -> false
        }
    }
    val latestBack by rememberUpdatedState(back)
    val backHandler = remember { { latestBack() } }
    val latestHandlerChanged by rememberUpdatedState(onBackHandlerChanged)
    val latestBackStateChanged by rememberUpdatedState(onBackStateChanged)
    val latestConsumed by rememberUpdatedState(onLoginRequestConsumed)
    SideEffect {
        onBackHandlerChanged(backHandler)
        onBackStateChanged(promptPage != null || armedLogout != null || canCancel || canReturnToQuick)
        if (promptPage == null && !showHint) card?.accountHeadingSize = IntSize.Zero
        val moved = movingLogout
        if (moved != null && !rows.hasSignedIn(moved)) {
            val index = fullScroll.firstVisibleItemIndex
            val firstKey = fullScroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
            // The departing account keeps its row key for placement animation. Keep the
            // viewport at the current row slot instead of scrolling down with that key.
            if (firstKey == moved) fullScroll.requestScrollToItem(index, fullScroll.firstVisibleItemScrollOffset)
            movingLogout = null
        }
    }
    LaunchedEffect(complete) {
        if (!complete) fullScroll.requestScrollToItem(0)
    }
    LaunchedEffect(rows) {
        if (!rows.hasSignedIn(armedLogout)) armedLogout = null
    }
    LaunchedEffect(refreshingPrompt?.token, pluginRequest?.token, busy, pluginState.loginInProgress) {
        val pending = refreshingPrompt ?: return@LaunchedEffect
        if ((pluginRequest != null && pluginRequest.token != pending.token) ||
            (!busy && !pluginState.loginInProgress)) refreshingPrompt = null
    }
    DisposableEffect(viewModel, pluginViewModel) {
        onDispose {
            viewModel.cancelPendingOpen()
            pluginViewModel.leaveSection()
            latestHandlerChanged(null)
            latestBackStateChanged(false)
        }
    }
    LaunchedEffect(enabled) {
        if (enabled) {
            // 切源收回途中若重新点开，仍进入新一轮紧凑卡。
            if (compactOnReopen) {
                returnToQuick()
                compactOnReopen = false
            }
            viewModel.initialize()
        } else if (pluginPrompt == null) {
            viewModel.cancelPendingOpen()
            pluginViewModel.leaveSection()
        }
    }
    LaunchedEffect(enabled, loginRequestKey) {
        val request = loginRequestKey?.takeIf { enabled } ?: return@LaunchedEffect
        complete = true
        enteredFullFromQuick = false
        when {
            request.startsWith("plugin:") -> startPluginLogin(request.removePrefix("plugin:"))
            request.startsWith("builtin:") -> {
                val account = accounts.firstOrNull { it.source.name == request.removePrefix("builtin:") }
                if (account != null && !account.loggedIn) onLogin(account.source)
            }
        }
        latestConsumed()
    }
    if (enabled && pluginState.loginInProgress) pluginState.pluginId?.let { id ->
        key(id, pluginState.loginRevision) {
            PluginLoginHost(pluginViewModel.repository, id, showQrDialog = false)
        }
    }
    if (promptPage != null) {
        val pluginName = plugins.firstOrNull { it.manifest.id == promptPage.pluginId }?.manifest?.name
        PluginAccountLoginContent(
            prompt = pluginPrompt.takeIf { refreshingPrompt == null },
            pluginName = pluginName,
            onRefresh = {
                if (enabled && refreshingPrompt == null) {
                    refreshingPrompt = promptPage
                    pluginViewModel.repository.finishLogin(promptPage.token, null, cancelled = true)
                    startPluginLogin(promptPage.pluginId)
                }
            },
            onDismiss = { if (enabled) cancelPluginPrompt() })
        return
    }

    // The Root carrier animates to each measured list. Do not feed its spring a moving target.
    val localResize = if (card == null)
        Modifier.animateContentSize(animationSpec = motion.spatialSpring(), alignment = Alignment.BottomEnd)
    else Modifier
    val firstRow = Modifier.onSizeChanged { card?.accountFirstRowHeight = it.height }
    val localRow: @Composable (Modifier) -> Unit = { rowModifier ->
        val localKey = SourceSwitcherRow.Local.key
        SourceRow(
            title = MusicSource.LOCAL.displayName,
            modifier = rowModifier,
            selected = state.selection == localKey,
            enabled = enabled,
            testTag = if (complete) "source_select_builtin_LOCAL" else "source_quick_builtin_LOCAL",
            checkInActionSlot = true,
            logo = { MusicSourceAccountMark(localKey, null,
                testTagPrefix = "source_local", tint = SettingsReferenceGlassInk) },
            onClick = { selectBuiltin(MusicSource.LOCAL) },
        )
    }
    Column(modifier.fillMaxWidth().onboardingAnchor("account_sheet_card", enabled = enabled).testTag("music_source_switcher").then(localResize)
        .sourceCardSwipe(
            enabled = canExpand,
            onProgress = { swipeProgress = (-it).coerceIn(0f, 1f) },
            onThresholdCrossed = { sourceHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
        ) { swipe ->
            sourceHaptics.performHapticFeedback(HapticFeedbackType.Confirm)
            if (swipe < 0f) latestExpand() else latestCompactDismiss()
        }) {
        // 先给紧凑卡的本地行分配高度，标题和账号列表使用余下的安全区域。
        Column(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            Column(Modifier.fillMaxWidth()
                .sourceCardSwipe(
                    enabled = canFold,
                    onProgress = { swipeProgress = it.coerceIn(0f, 1f) },
                    onThresholdCrossed = { sourceHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                ) { swipe ->
                    if (swipe > 0f) {
                        sourceHaptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        latestFold()
                    }
                }
                .onSizeChanged { card?.accountHeaderHeight = it.height }) {
                if (canCancel) {
                    Box(Modifier.fillMaxWidth().padding(end = 8.dp), contentAlignment = Alignment.CenterEnd) {
                        TextButton(enabled = enabled, colors = sourceTextButtonColors(), onClick = ::cancelPending) {
                            Text(if (pluginState.loginInProgress) "取消登录" else "取消")
                        }
                    }
                } else if (showHint) {
                    Box(Modifier.fillMaxWidth().onboardingAnchor("account_sheet_hint", enabled = enabled), contentAlignment = Alignment.Center) {
                        SourceExpandHint(expanded = complete, enabled = enabled,
                            onClick = {
                                sourceHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (complete) returnToQuick() else expandFullList()
                            },
                            progress = { if (motion.spatialMotionEnabled) swipeProgress else 0f },
                            modifier = Modifier.onSizeChanged { card?.accountHeadingSize = it })
                    }
                } else {
                    // The root reveal measures this inset before fading in its first account row.
                    Spacer(Modifier.height(6.dp))
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 18.dp))
                val pluginMessage = if (pluginState.pluginId != null)
                    pluginState.error ?: pluginState.operation ?: pluginState.notice else null
                val message = state.error ?: pluginMessage
                if (message != null) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = if (state.error != null || pluginState.error != null) MaterialTheme.colorScheme.error
                                else SettingsReferenceGlassSecondaryInk)
                        if (state.error != null || pluginState.error != null || pluginState.notice != null) {
                            TextButton(colors = sourceTextButtonColors(), onClick = {
                                viewModel.dismissError()
                                pluginViewModel.dismissMessage()
                            }) { Text("收起") }
                        }
                    }
                }
            }
            LazyColumn(
                state = if (complete) fullScroll else quickScroll,
                userScrollEnabled = complete,
                modifier = Modifier.fillMaxWidth().heightIn(max = 430.dp)
                    .nestedScroll(topPullConnection)
                    .pointerInput(canFold, swipeThreshold) {
                        if (!canFold) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            listPull.pointerDown = true
                            listPull.distance = 0f
                            var fold = false
                            try {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.changes.any { it.id != down.id && it.pressed }) break
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        fold = change.changedToUp() && listPull.distance >= swipeThreshold &&
                                            !fullScroll.canScrollBackward
                                        break
                                    }
                                }
                            } finally {
                                listPull.pointerDown = false
                                listPull.distance = 0f
                                swipeProgress = 0f
                            }
                            if (fold && topPullAvailable) {
                                sourceHaptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                latestFold()
                            }
                        }
                    },
            ) {
                val rowPlacement = motion.spatialSpring(dampingRatio = .85f, stiffness = 410f,
                    visibilityThreshold = IntOffset(1, 1))
                itemsIndexed(rows.items, key = { _, row -> row.key },
                    contentType = { _, row -> if (row == SourceSwitcherRow.Divider) null else "source-account" }) { index, row ->
                    val rowModifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null, placementSpec = rowPlacement)
                        .then(if (index == 0) firstRow else Modifier)
                    when (row) {
                        is SourceSwitcherRow.SignedIn -> {
                            val builtin = row.builtin
                            val plugin = row.plugin
                            val pluginId = plugin?.manifest?.id
                            val selected = state.selection == row.key
                            val rowEnabled = enabled && (pluginId == null || !pluginPending(pluginId))
                            val tagPrefix = if (complete) "source_select" else "source_quick"
                            val rowKey = row.key.replace(':', '_')
                            val confirmingLogout = complete && armedLogout == row.key
                            val refreshLabel = "刷新${row.sourceName}账号"
                            val refreshEnabled = rowEnabled && builtin?.loading != true
                            val avatarRefresh = if (complete) Modifier
                                .testTag("source_refresh_avatar_$rowKey")
                                .clickable(enabled = refreshEnabled, role = Role.Button, onClickLabel = refreshLabel, onClick = {
                                    if (builtin != null) onRefresh(builtin.source)
                                    else if (pluginId != null) pluginViewModel.select(pluginId)
                                })
                                .then(if (rowEnabled && !refreshEnabled) Modifier.pointerInput(Unit) {
                                    detectTapGestures(onTap = {})
                                } else Modifier)
                            else Modifier
                            SourceRow(
                                title = row.nickname,
                                subtitle = "今日已签到".takeIf { builtin?.checkedInToday == true },
                                sourceLabel = if (builtin?.checkedInToday == true) "${row.sourceName} · 今日已签到" else row.sourceName,
                                modifier = rowModifier,
                                selected = selected,
                                enabled = rowEnabled,
                                testTag = "${tagPrefix}_$rowKey",
                                reserveActionSpace = complete,
                                confirmingLogout = confirmingLogout,
                                logo = { MusicSourceAccountMark(row.key, row.avatarUrl,
                                    Modifier.size(44.dp).then(avatarRefresh),
                                    contentDescription = refreshLabel.takeIf { complete },
                                    tint = SettingsReferenceGlassInk) },
                                onClick = {
                                    if (confirmingLogout) armedLogout = null
                                    else if (builtin != null) selectBuiltin(builtin.source)
                                    else if (pluginId != null) openPlugin(pluginId, select = true) { currentSelectionFinished() }
                                },
                                actions = {
                                    if (complete && (builtin != null || plugin?.capabilities?.contains("signOut") == true)) {
                                        SourceLogoutButton(row.sourceName, rowKey, rowEnabled, confirmingLogout,
                                            onArm = { armedLogout = row.key },
                                            onConfirm = {
                                                if (armedLogout == row.key) {
                                                    armedLogout = null
                                                    movingLogout = row.key
                                                    if (builtin != null) onLogout(builtin.source)
                                                    else if (pluginId != null) {
                                                        openPlugin(pluginId, select = false) { pluginViewModel.logoutSource(pluginId) }
                                                    }
                                                }
                                            },
                                        )
                                    }
                                },
                            )
                        }
                        SourceSwitcherRow.Local -> localRow(rowModifier)
                        SourceSwitcherRow.Divider -> HorizontalDivider(
                            rowModifier.padding(horizontal = 18.dp).testTag("source_signed_in_separator"),
                            color = SettingsReferenceGlassInk.copy(alpha = .12f))
                        is SourceSwitcherRow.SignedOutBuiltin -> {
                            val account = row.account
                            val selection = row.key
                            SourceRow(
                                title = account.source.displayName,
                                modifier = rowModifier,
                                subtitle = "内置音源 · 尚未登录",
                                selected = state.selection == selection,
                                enabled = enabled,
                                testTag = "source_select_builtin_${account.source.name}",
                                reserveActionSpace = true,
                                logo = { SourcePlatformArtwork(selection) },
                                onClick = { selectBuiltin(account.source) },
                                actions = {
                                    SourceLoginButton("source_login_builtin_${account.source.name}", enabled) {
                                        onLogin(account.source)
                                    }
                                },
                            )
                        }
                        is SourceSwitcherRow.OtherPlugin -> {
                            val plugin = row.plugin
                            val id = plugin.manifest.id
                            val pending = pluginPending(id)
                            val status = when {
                                pluginState.pluginId == id && pluginState.loginInProgress -> "正在登录"
                                state.openingPluginId == id -> "正在启用"
                                plugin.capabilities.isNotEmpty() && "signIn" !in plugin.capabilities -> "可直接使用"
                                else -> "尚未登录"
                            }
                            SourceRow(
                                title = plugin.manifest.name,
                                modifier = rowModifier,
                                subtitle = "插件音源 · $status",
                                selected = state.selection == row.key,
                                enabled = enabled && !pending,
                                testTag = "source_select_plugin_$id",
                                reserveActionSpace = true,
                                logo = { SourcePlatformArtwork(row.key) },
                                onClick = { openPlugin(id, select = true) { currentSelectionFinished() } },
                                actions = {
                                    if ("signIn" in plugin.capabilities) {
                                        SourceLoginButton("source_login_plugin_$id", enabled && !pending) { startPluginLogin(id) }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
        if (rows.pinnedLocal != null) localRow(if (rows.items.isEmpty()) firstRow else Modifier)
    }
}

/** The compact card and the detail header have no scrollable content competing for this drag. */
private fun Modifier.sourceCardSwipe(
    enabled: Boolean,
    onProgress: (Float) -> Unit,
    onThresholdCrossed: () -> Unit = {},
    onRelease: (Float) -> Unit,
): Modifier = pointerInput(enabled) {
    if (!enabled) return@pointerInput
    val threshold = SourceCardSwipeThreshold.toPx()
    var distance = 0f
    var thresholdDir = 0
    try {
        detectVerticalDragGestures(
            onDragStart = { distance = 0f; thresholdDir = 0 },
            onDragCancel = { thresholdDir = 0; onProgress(0f) },
            onDragEnd = {
                thresholdDir = 0
                onProgress(0f)
                if (distance <= -threshold || distance >= threshold) onRelease(distance)
            },
            onVerticalDrag = { _, amount ->
                distance += amount
                val nextDir = when {
                    distance <= -threshold -> -1
                    distance >= threshold -> 1
                    kotlin.math.abs(distance) < threshold * 0.72f -> 0
                    else -> thresholdDir
                }
                if (nextDir != 0 && nextDir != thresholdDir) {
                    onThresholdCrossed()
                }
                thresholdDir = nextDir
                onProgress(distance / threshold)
            },
        )
    } finally {
        onProgress(0f)
    }
}

@Composable
private fun SourceExpandHint(
    expanded: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    progress: () -> Float,
    modifier: Modifier = Modifier,
) {
    val ink = SettingsReferenceGlassInk
    Box(modifier.size(width = 76.dp, height = 24.dp)
        .testTag(if (expanded) "source_back_quick" else "source_expand_hint")
        .semantics { contentDescription = if (expanded) "收起完整音源列表" else "上滑展开完整音源列表" }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(width = 28.dp, height = 18.dp)) {
            val lift = progress()
            val y = center.y + (if (expanded) 1f else -1f) * 1.dp.toPx() * lift
            val tip = (if (expanded) 2.dp else (-2).dp).toPx()
            val arrow = Path().apply {
                moveTo(center.x - 5.dp.toPx(), y - tip)
                lineTo(center.x, y + tip)
                lineTo(center.x + 5.dp.toPx(), y - tip)
            }
            drawPath(arrow, ink.copy(alpha = .07f + .08f * lift),
                style = Stroke(7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(arrow, ink.copy(alpha = .13f + .10f * lift),
                style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(arrow, ink.copy(alpha = .85f + .15f * lift),
                style = Stroke(1.75.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun SourceLogoutButton(
    sourceLabel: String,
    rowKey: String,
    enabled: Boolean,
    confirming: Boolean,
    onArm: () -> Unit,
    onConfirm: () -> Unit,
) {
    val motion = LocalSongMotion.current
    AnimatedContent(confirming, contentAlignment = Alignment.Center, transitionSpec = {
        (fadeIn(motion.optical(130)) togetherWith fadeOut(motion.optical(95))).using(null)
    }, label = "Account logout action") { confirm ->
        if (confirm) {
            AccountActionCapsule("确认", "source_logout_confirm_$rowKey",
                enabled = enabled && confirming, ink = MaterialTheme.colorScheme.error, onClick = onConfirm)
        } else {
            GlassIconButton(onClick = onArm, enabled = enabled && !confirming,
                modifier = Modifier.size(SourceLogoutButtonSize).testTag("source_logout_$rowKey"),
                trackSource = false, elasticTap = true) {
                Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = "退出${sourceLabel}账号",
                    tint = if (enabled) SettingsReferenceGlassInk else SettingsReferenceGlassSecondaryInk,
                    modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun SourcePlatformArtwork(selection: String) {
    // Center the platform artwork on the avatar circle, leaving room for the account badge.
    Box(Modifier.size(39.dp), contentAlignment = Alignment.Center) {
        MusicSourceMark(selection, Modifier.size(34.dp), tint = SettingsReferenceGlassInk)
    }
}

@Composable
private fun SourceLoginButton(tag: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(enabled = enabled, colors = sourceTextButtonColors(),
        modifier = Modifier.height(44.dp).testTag(tag),
        contentPadding = PaddingValues(horizontal = 4.dp), onClick = onClick) {
        Text("登录", maxLines = 1)
    }
}

@Composable
private fun SourceRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    sourceLabel: String = title,
    selected: Boolean,
    enabled: Boolean,
    testTag: String,
    reserveActionSpace: Boolean = false,
    checkInActionSlot: Boolean = false,
    confirmingLogout: Boolean = false,
    logo: @Composable () -> Unit,
    onClick: () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    val actionWidth = maxOf(58.dp, with(LocalDensity.current) { 34.sp.toDp() } + 14.dp)
    val logoutInk = MaterialTheme.colorScheme.error
    val feedback by animateColorAsState(
        if (confirmingLogout) logoutInk.copy(alpha = .09f) else Color.Transparent,
        animationSpec = LocalSongMotion.current.optical(170),
        label = "Account logout row",
    )
    Row(modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(testTag)
        .semantics { this.selected = selected }
        .background(feedback, RoundedCornerShape(16.dp))
        .clickable(enabled = enabled, role = Role.Button,
            onClickLabel = if (confirmingLogout) "取消退出" else "切换到$sourceLabel", onClick = onClick)
        .padding(start = 18.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).testTag("${testTag}_artwork")) { logo() }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, modifier = Modifier.fillMaxWidth().songMetadataMarquee(preserveLayoutDuringDecorativePause = true),
                color = SettingsReferenceGlassInk, style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val rowSubtitle = if (confirmingLogout) "确认退出？" else subtitle
            if (rowSubtitle != null) {
                Text(rowSubtitle, color = if (confirmingLogout) logoutInk else SettingsReferenceGlassSecondaryInk,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!checkInActionSlot && (selected || reserveActionSpace)) {
            Box(Modifier.width(24.dp), contentAlignment = Alignment.CenterEnd) {
                if (selected) SourceSelectionCheck(Modifier.size(SourceCheckSize))
            }
        }
        if (reserveActionSpace || (checkInActionSlot && selected)) {
            Row(
                Modifier.width(actionWidth).testTag("${testTag}_actions"),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (checkInActionSlot && selected) {
                    SourceSelectionCheck(Modifier.size(SourceLogoutButtonSize)
                        .padding((SourceLogoutButtonSize - SourceCheckSize) / 2))
                } else actions()
            }
        }
    }
}

@Composable
private fun SourceSelectionCheck(modifier: Modifier) {
    Icon(Icons.Filled.Check, contentDescription = "当前音源", tint = SettingsReferenceGlassInk, modifier = modifier)
}

@Composable
private fun sourceTextButtonColors() = ButtonDefaults.textButtonColors(
    contentColor = SettingsReferenceGlassInk,
    disabledContentColor = SettingsReferenceGlassSecondaryInk,
)

