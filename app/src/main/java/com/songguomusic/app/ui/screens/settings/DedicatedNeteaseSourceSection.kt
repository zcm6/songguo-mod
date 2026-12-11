package com.songguomusic.app.ui.screens.settings

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.download.DownloadActiveSummary
import com.songguomusic.app.data.download.DownloadLocation
import com.songguomusic.app.data.download.DownloadTaskStatus
import com.songguomusic.app.data.download.SongDownloadRepository
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.DedicatedPlaybackAccountStatus
import com.songguomusic.app.data.remote.DedicatedRefreshOutcome
import com.songguomusic.app.data.remote.NeteasePlaybackAccountRepository
import com.songguomusic.app.data.remote.NeteaseSession
import com.songguomusic.app.data.remote.PrivatePlaybackAccounts
import com.songguomusic.app.data.remote.QrLoginResult
import com.songguomusic.app.data.remote.QrLoginTicket
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.GlassSwitch as Switch
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.NeteaseQrCode
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.platformVisualStyle
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.screens.mine.AccountLoginContent
import com.songguomusic.app.ui.theme.PineGreen
import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import com.songguomusic.app.util.QrBitmapGenerator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val cookiePasteIme = PlatformTextInputInterceptor { request, next ->
    next.startInputMethod { info ->
        request.createInputConnection(info).also {
            info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
    }
}

private enum class DedicatedLoginTab {
    QR,
    COOKIE,
}

private enum class DedicatedQrAction {
    SAVE,
    SHARE,
}

internal fun dedicatedRefreshNotice(outcome: DedicatedRefreshOutcome): Pair<String, Boolean> = when (outcome) {
    DedicatedRefreshOutcome.REFRESHED -> "专属音源状态已刷新" to false
    DedicatedRefreshOutcome.EXPIRED -> "专属音源登录已过期，请重新扫码或导入" to true
    DedicatedRefreshOutcome.NETWORK_UNAVAILABLE -> "当前网络不可用，暂时无法验证，已保留上次状态" to true
    DedicatedRefreshOutcome.NOT_CONFIGURED -> "尚未配置专属音源" to true
}

@HiltViewModel
class DedicatedNeteaseSourceViewModel @Inject constructor(
    private val playbackAccountRepository: NeteasePlaybackAccountRepository,
    private val settingsRepository: SettingsRepository,
    private val privateAccounts: PrivatePlaybackAccounts,
    private val downloadRepository: SongDownloadRepository,
) : ViewModel() {
    val enabled: StateFlow<Boolean> = settingsRepository.privatePlaybackAccountEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)
    val session: StateFlow<NeteaseSession?> = playbackAccountRepository.session
    val status: StateFlow<DedicatedPlaybackAccountStatus> = playbackAccountRepository.status
    val svipActive: StateFlow<Boolean?> = playbackAccountRepository.svipActive
    val isDedicatedActive: StateFlow<Boolean> = playbackAccountRepository.isDedicatedPlaybackActive
    val hasLegacyPrivateFallback: StateFlow<Boolean> = privateAccounts.configuredSourcesFlow
        .map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    val downloadLocation: StateFlow<DownloadLocation> = downloadRepository.location
    val downloadSummary: StateFlow<DownloadActiveSummary> = downloadRepository.activeSummary
    val completedDownloadCount: StateFlow<Int> = downloadRepository.tasks
        .map { list -> list.count { it.status == DownloadTaskStatus.COMPLETED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    private val _qrTicket = MutableStateFlow<QrLoginTicket?>(null)
    val qrTicket: StateFlow<QrLoginTicket?> = _qrTicket.asStateFlow()

    private val _qrStatus = MutableStateFlow("")
    val qrStatus: StateFlow<String> = _qrStatus.asStateFlow()

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _importingCookie = MutableStateFlow(false)
    val importingCookie: StateFlow<Boolean> = _importingCookie.asStateFlow()

    private val _cookieError = MutableStateFlow<String?>(null)
    val cookieError: StateFlow<String?> = _cookieError.asStateFlow()

    private var qrPollingJob: Job? = null

    fun setEnabled(value: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPrivatePlaybackAccountEnabled(value)
        }
    }

    fun startQrLogin(onLoggedIn: () -> Unit) {
        qrPollingJob?.cancel()
        qrPollingJob = viewModelScope.launch {
            _qrTicket.value = null
            _qrStatus.value = "正在生成二维码…"
            val ticket = try {
                playbackAccountRepository.createQrTicket()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _qrStatus.value = "二维码生成失败，请检查网络后重试"
                return@launch
            }
            _qrTicket.value = ticket
            _qrStatus.value = "请使用网易云音乐扫码，或转发到微信扫码"
            repeat(90) {
                delay(2_000L)
                val result = try {
                    playbackAccountRepository.checkQrLogin(ticket)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    QrLoginResult.Failed("网络异常，正在重试…")
                }
                when (result) {
                    QrLoginResult.Waiting -> _qrStatus.value = "等待扫码…"
                    QrLoginResult.Scanned -> _qrStatus.value = "已扫码，请在网易云音乐中确认"
                    QrLoginResult.Expired -> {
                        _qrStatus.value = "二维码已过期，请点击刷新"
                        return@launch
                    }
                    is QrLoginResult.Success -> {
                        _qrStatus.value = "登录成功"
                        _qrTicket.value = null
                        AppNoticeCenter.post("已绑定专属音源：${result.profile.nickname}")
                        onLoggedIn()
                        return@launch
                    }
                    is QrLoginResult.Failed -> _qrStatus.value = result.message
                }
            }
            _qrStatus.value = "二维码已过期，请点击刷新"
        }
    }

    fun cancelQrLogin() {
        qrPollingJob?.cancel()
        qrPollingJob = null
        _qrTicket.value = null
        _qrStatus.value = ""
    }

    fun clearCookieError() {
        _cookieError.value = null
    }

    fun importCookie(rawCookie: String, onSuccess: () -> Unit) {
        if (_importingCookie.value) return
        _importingCookie.value = true
        _cookieError.value = null
        viewModelScope.launch {
            try {
                playbackAccountRepository.importCookie(rawCookie)
                    .onSuccess { profile ->
                        AppNoticeCenter.post("已绑定专属音源：${profile.nickname}")
                        onSuccess()
                    }
                    .onFailure { error ->
                        _cookieError.value = error.message ?: "网易云凭据无效或账号服务暂不可用"
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                _importingCookie.value = false
            }
        }
    }

    fun refreshStatus() {
        if (_refreshing.value) return
        _refreshing.value = true
        viewModelScope.launch {
            try {
                val outcome = playbackAccountRepository.refreshSessionAndSvipOutcome()
                val (message, failure) = dedicatedRefreshNotice(outcome)
                AppNoticeCenter.post(message, failure = failure)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post("当前网络不可用，暂时无法验证，已保留上次状态", failure = true)
            } finally {
                _refreshing.value = false
            }
        }
    }

    fun clearSession() {
        viewModelScope.launch {
            playbackAccountRepository.clearSession()
            AppNoticeCenter.post("已退出专属音源账号")
        }
    }

    fun setCustomDownloadTree(uri: Uri) {
        viewModelScope.launch {
            downloadRepository.setCustomDownloadTree(uri)
                .onSuccess { updated -> AppNoticeCenter.post("下载目录已切换至 ${updated.displayPath}") }
                .onFailure { AppNoticeCenter.post("所选目录不可写，请重新选择公开文件夹", failure = true) }
        }
    }

    fun resetDownloadLocationToDefault() {
        viewModelScope.launch {
            downloadRepository.resetDownloadLocationToDefault()
            AppNoticeCenter.post("已恢复默认目录 Music/松果SONG")
        }
    }

    override fun onCleared() {
        cancelQrLogin()
        super.onCleared()
    }
}

internal data class PlaybackSourceAndDownloadContent(
    val dedicatedSourceCard: @Composable () -> Unit,
    val songDownloadCard: @Composable () -> Unit,
)

@Composable
internal fun rememberPlaybackSourceAndDownloadSections(
    palette: ListeningCardPalette,
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    showDialogs: Boolean,
    onOpenDownloads: () -> Unit,
    debugOpenLoginToken: Int = 0,
    viewModel: DedicatedNeteaseSourceViewModel = hiltViewModel(),
): PlaybackSourceAndDownloadContent {
    var showLoginDialog by rememberSaveable { mutableStateOf(false) }
    var showLogoutConfirm by rememberSaveable { mutableStateOf(false) }

    val pickDirectory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.setCustomDownloadTree(uri)
    }

    LaunchedEffect(debugOpenLoginToken) {
        if (debugOpenLoginToken > 0) showLoginDialog = true
    }

    LaunchedEffect(showDialogs) {
        if (!showDialogs) {
            viewModel.cancelQrLogin()
        }
    }

    val dedicatedSourceCard: @Composable () -> Unit = {
        val enabled by viewModel.enabled.collectAsStateWithLifecycle()
        val session by viewModel.session.collectAsStateWithLifecycle()
        val status by viewModel.status.collectAsStateWithLifecycle()
        val svipActive by viewModel.svipActive.collectAsStateWithLifecycle()
        val hasLegacyPrivateFallback by viewModel.hasLegacyPrivateFallback.collectAsStateWithLifecycle()
        val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
        DedicatedNeteaseSourceCard(
            enabled = enabled,
            session = session,
            status = status,
            svipActive = svipActive,
            hasLegacyFallback = hasLegacyPrivateFallback,
            refreshing = refreshing,
            palette = palette,
            buttonContainerColor = buttonContainerColor,
            buttonBorderColor = buttonBorderColor,
            onToggleEnabled = { next ->
                if (next && status != DedicatedPlaybackAccountStatus.ACTIVE && !hasLegacyPrivateFallback) {
                    showLoginDialog = true
                } else {
                    viewModel.setEnabled(next)
                }
            },
            onOpenLogin = { showLoginDialog = true },
            onRefreshStatus = viewModel::refreshStatus,
            onRequestLogout = { showLogoutConfirm = true },
        )
    }

    val songDownloadCard: @Composable () -> Unit = {
        val location by viewModel.downloadLocation.collectAsStateWithLifecycle()
        val summary by viewModel.downloadSummary.collectAsStateWithLifecycle()
        val completedCount by viewModel.completedDownloadCount.collectAsStateWithLifecycle()
        SongDownloadSettingsCard(
            location = location,
            summary = summary,
            completedCount = completedCount,
            buttonContainerColor = buttonContainerColor,
            buttonBorderColor = buttonBorderColor,
            onPickDirectory = { pickDirectory.launch(null) },
            onResetDefault = viewModel::resetDownloadLocationToDefault,
            onOpenDownloads = onOpenDownloads,
        )
    }

    if (showDialogs) {
        CompositionLocalProvider(LocalSettingsDetailStyle provides false) {
            if (showLoginDialog) {
                DedicatedNeteaseLoginDialog(
                    glassColor = palette.accent,
                    viewModel = viewModel,
                    onDismiss = {
                        viewModel.cancelQrLogin()
                        viewModel.clearCookieError()
                        showLoginDialog = false
                    },
                )
            }
            if (showLogoutConfirm) {
                LiquidGlassConfirmDialog(
                    title = "退出专属音源账号",
                    message = "退出后将清除本机加密保存的专属音源凭据，网易云播放与下载将恢复使用主账号；你的主账号歌单、红心与聆听记录不受影响。",
                    confirmLabel = "退出",
                    dismissLabel = "取消",
                    destructive = true,
                    glassColor = palette.accent,
                    compact = false,
                    confirmButtonModifier = Modifier.testTag("dedicated_source_logout_confirm"),
                    onConfirm = {
                        showLogoutConfirm = false
                        viewModel.clearSession()
                    },
                    onDismiss = { showLogoutConfirm = false },
                )
            }
        }
    }

    return PlaybackSourceAndDownloadContent(
        dedicatedSourceCard = dedicatedSourceCard,
        songDownloadCard = songDownloadCard,
    )
}

@Composable
private fun DedicatedNeteaseSourceCard(
    enabled: Boolean,
    session: NeteaseSession?,
    status: DedicatedPlaybackAccountStatus,
    svipActive: Boolean?,
    hasLegacyFallback: Boolean,
    refreshing: Boolean,
    palette: ListeningCardPalette,
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenLogin: () -> Unit,
    onRefreshStatus: () -> Unit,
    onRequestLogout: () -> Unit,
) {
    val cardShape = RoundedCornerShape(22.dp)
    val pillShape = RoundedCornerShape(16.dp)
    val switchInteraction = remember { MutableInteractionSource() }
    val hasActiveAccount = status == DedicatedPlaybackAccountStatus.ACTIVE && session != null
    val effectiveChecked = enabled && (hasActiveAccount || hasLegacyFallback)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .settingsDetailSurface(cardShape, touchLight = false)
            .testTag("settings_dedicated_netease_source")
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("settings_dedicated_source_switch")
                .toggleable(
                    value = effectiveChecked,
                    interactionSource = switchInteraction,
                    indication = null,
                    role = Role.Switch,
                    onValueChange = onToggleEnabled,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "专属网易云音源",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "仅用于网易云播放直链与下载，歌单/红心/评论仍 100% 走主账号",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = effectiveChecked,
                onCheckedChange = null,
                interactionSource = switchInteraction,
                settingsStyle = true,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFFFFFCF7),
                    checkedTrackColor = palette.accent,
                    checkedBorderColor = palette.todayOutline,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.74f),
                    uncheckedTrackColor = palette.comparisonTrack,
                    uncheckedBorderColor = palette.accentMuted.copy(alpha = 0.72f),
                ),
            )
        }

        // Inner status panel uses lightweight tinted fill (never nested Backdrop refraction).
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(pillShape)
                .background(
                    when (status) {
                        DedicatedPlaybackAccountStatus.EXPIRED -> Color(0xFFC94135).copy(alpha = 0.10f)
                        DedicatedPlaybackAccountStatus.ACTIVE -> PineGreen.copy(alpha = 0.09f)
                        DedicatedPlaybackAccountStatus.UNCONFIGURED -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.045f)
                    },
                )
                .border(
                    width = 0.75.dp,
                    color = when (status) {
                        DedicatedPlaybackAccountStatus.EXPIRED -> Color(0xFFC94135).copy(alpha = 0.28f)
                        DedicatedPlaybackAccountStatus.ACTIVE -> PineGreen.copy(alpha = 0.24f)
                        DedicatedPlaybackAccountStatus.UNCONFIGURED -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                    },
                    shape = pillShape,
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                hasActiveAccount && session != null -> {
                    val profile = session.profile
                    val badgeLabel = when {
                        svipActive == true -> "SVIP"
                        profile.vipType > 0 -> "黑胶VIP"
                        else -> "已绑定"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (effectiveChecked) PineGreen else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)),
                        )
                        Text(
                            text = profile.nickname.ifBlank { "网易云音源账号" },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).testTag("dedicated_source_nickname"),
                        )
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (svipActive == true) PineGreen.copy(alpha = 0.22f)
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f),
                                )
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = badgeLabel,
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (svipActive == true) PineGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("dedicated_source_badge"),
                            )
                        }
                    }
                    Text(
                        text = if (effectiveChecked) "已生效：网易云在线播放与歌曲下载优先走此音源账号"
                        else "已暂停：当前使用网易云主账号播放与下载",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UpdateActionButton(
                            label = if (refreshing) "刷新中…" else "刷新状态",
                            onClick = onRefreshStatus,
                            enabled = !refreshing,
                            containerColor = buttonContainerColor,
                            borderColor = buttonBorderColor,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f).testTag("dedicated_source_refresh_btn"),
                        )
                        UpdateActionButton(
                            label = "重新绑定",
                            onClick = onOpenLogin,
                            containerColor = buttonContainerColor,
                            borderColor = buttonBorderColor,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f).testTag("dedicated_source_rebind_btn"),
                        )
                        UpdateActionButton(
                            label = "退出",
                            onClick = onRequestLogout,
                            containerColor = Color(0xFFC94135).copy(alpha = 0.12f),
                            borderColor = Color(0xFFC94135).copy(alpha = 0.34f),
                            contentColor = Color(0xFFC94135),
                            modifier = Modifier.weight(0.75f).testTag("dedicated_source_logout_btn"),
                        )
                    }
                }
                status == DedicatedPlaybackAccountStatus.EXPIRED -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = Color(0xFFC94135),
                        )
                        Text(
                            text = "专属音源登录态已失效，请重新登录或导入凭据",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFC94135),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.testTag("dedicated_source_expired_label"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        UpdateActionButton(
                            label = "重新登录",
                            onClick = onOpenLogin,
                            containerColor = buttonContainerColor,
                            borderColor = buttonBorderColor,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f).testTag("dedicated_source_login_btn"),
                        )
                        UpdateActionButton(
                            label = "清除状态",
                            onClick = onRequestLogout,
                            containerColor = Color.Transparent,
                            borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).testTag("dedicated_source_clear_btn"),
                        )
                    }
                }
                else -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)),
                        )
                        Text(
                            text = "未配置 · 支持扫码转发微信或 Cookie 导入",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("dedicated_source_unconfigured_label"),
                        )
                    }
                    UpdateActionButton(
                        label = "登录 / 导入专属音源",
                        onClick = onOpenLogin,
                        containerColor = buttonContainerColor,
                        borderColor = buttonBorderColor,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().testTag("dedicated_source_login_btn"),
                    )
                }
            }
        }
    }
}

@Composable
private fun SongDownloadSettingsCard(
    location: DownloadLocation,
    summary: DownloadActiveSummary,
    completedCount: Int,
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    onPickDirectory: () -> Unit,
    onResetDefault: () -> Unit,
    onOpenDownloads: () -> Unit,
) {
    val cardShape = RoundedCornerShape(22.dp)
    val inProgressCount = summary.activeCount + summary.queuedCount
    val isCustomTree = location is DownloadLocation.CustomTree
    val managerStatusText = when {
        inProgressCount > 0 -> "$inProgressCount 首进行中"
        completedCount > 0 -> "已下载 $completedCount 首"
        else -> "查看队列与文件"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .settingsDetailSurface(cardShape, touchLight = false)
            .testTag("settings_song_download")
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "歌曲下载",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "无损直拷封包，写入标准封面与标签，公开目录文件管理器可见",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (inProgressCount > 0) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(PineGreen.copy(alpha = 0.18f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = "下载中 $inProgressCount",
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = PineGreen,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.045f))
                .border(0.75.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = if (isCustomTree) "当前保存目录（自定义）" else "当前保存目录（默认公开）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = location.displayPath,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("settings_download_location_path"),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                UpdateActionButton(
                    label = "选择下载目录",
                    onClick = onPickDirectory,
                    containerColor = buttonContainerColor,
                    borderColor = buttonBorderColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag("settings_download_pick_dir"),
                )
                if (isCustomTree) {
                    UpdateActionButton(
                        label = "恢复默认",
                        onClick = onResetDefault,
                        containerColor = Color.Transparent,
                        borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(0.8f).testTag("settings_download_reset_dir"),
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(RoundedCornerShape(14.dp))
                .clickable(role = Role.Button, onClick = onOpenDownloads)
                .testTag("settings_open_download_manager")
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "下载管理",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = managerStatusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (inProgressCount > 0) PineGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (inProgressCount > 0) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
            )
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
            )
        }
    }
}

@Composable
private fun DedicatedNeteaseLoginDialog(
    glassColor: Color,
    viewModel: DedicatedNeteaseSourceViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeTab by rememberSaveable { mutableStateOf(DedicatedLoginTab.QR) }
    var cookieInput by remember { mutableStateOf("") }
    var activeQrAction by remember { mutableStateOf<DedicatedQrAction?>(null) }

    val qrTicket by viewModel.qrTicket.collectAsStateWithLifecycle()
    val qrStatus by viewModel.qrStatus.collectAsStateWithLifecycle()
    val importingCookie by viewModel.importingCookie.collectAsStateWithLifecycle()
    val cookieError by viewModel.cookieError.collectAsStateWithLifecycle()
    val accent = platformVisualStyle(MusicSource.NETEASE).accentColor

    LaunchedEffect(activeTab) {
        if (activeTab == DedicatedLoginTab.QR) {
            viewModel.startQrLogin(onLoggedIn = onDismiss)
        } else {
            viewModel.cancelQrLogin()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            cookieInput = ""
            viewModel.cancelQrLogin()
        }
    }

    LiquidGlassDialogFrame(
        title = "专属网易云音源",
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = false,
        motionKind = SourceSurfaceKind.PANEL,
    ) {
        AccountLoginContent(
            source = MusicSource.NETEASE,
            name = "专属网易云音源",
            onDismiss = onDismiss,
            onRefresh = if (activeTab == DedicatedLoginTab.QR) {
                { viewModel.startQrLogin(onLoggedIn = onDismiss) }
            } else null,
            refreshing = activeTab == DedicatedLoginTab.QR && qrTicket == null && qrStatus == "正在生成二维码…",
            qrActions = activeTab == DedicatedLoginTab.QR,
            iconOnlyBack = activeTab != DedicatedLoginTab.QR,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Segmented tab pill: QR login vs Cookie import
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    DedicatedLoginTabButton(
                        label = "扫码登录",
                        selected = activeTab == DedicatedLoginTab.QR,
                        tag = "dedicated_login_tab_qr",
                        modifier = Modifier.weight(1f),
                        onClick = { activeTab = DedicatedLoginTab.QR },
                    )
                    DedicatedLoginTabButton(
                        label = "Cookie 导入",
                        selected = activeTab == DedicatedLoginTab.COOKIE,
                        tag = "dedicated_login_tab_cookie",
                        modifier = Modifier.weight(1f),
                        onClick = { activeTab = DedicatedLoginTab.COOKIE },
                    )
                }

                if (activeTab == DedicatedLoginTab.QR) {
                    DedicatedQrGlassPane(accent = accent) {
                        val ticket = qrTicket
                        if (ticket == null) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(34.dp),
                                color = accent,
                                strokeWidth = 2.6.dp,
                            )
                        } else {
                            NeteaseQrCode(
                                content = ticket.url,
                                modifier = Modifier.clip(RoundedCornerShape(18.dp)),
                                contentDescription = "专属网易云音源登录二维码",
                            )
                        }
                    }

                    if (qrStatus.isNotBlank()) {
                        Text(
                            text = qrStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("dedicated_qr_status"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val currentUrl = qrTicket?.url
                        val saveInteraction = remember { MutableInteractionSource() }
                        val shareInteraction = remember { MutableInteractionSource() }
                        DedicatedDialogActionButton(
                            label = "保存二维码",
                            onClick = {
                                if (currentUrl == null || activeQrAction != null) return@DedicatedDialogActionButton
                                activeQrAction = DedicatedQrAction.SAVE
                                scope.launch {
                                    try {
                                        saveDedicatedQrToGallery(context, currentUrl)
                                            .onSuccess { folder -> AppNoticeCenter.post("二维码已保存至 $folder") }
                                            .onFailure { AppNoticeCenter.post("保存二维码失败，请重试", failure = true) }
                                    } finally {
                                        activeQrAction = null
                                    }
                                }
                            },
                            enabled = currentUrl != null,
                            busy = activeQrAction == DedicatedQrAction.SAVE,
                            interactionSource = saveInteraction,
                            containerColor = Color.White.copy(alpha = 0.14f),
                            borderColor = Color.White.copy(alpha = 0.28f),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f).testTag("dedicated_qr_save"),
                        )
                        DedicatedDialogActionButton(
                            label = "分享二维码",
                            onClick = {
                                if (currentUrl == null || activeQrAction != null) return@DedicatedDialogActionButton
                                activeQrAction = DedicatedQrAction.SHARE
                                scope.launch {
                                    try {
                                        shareDedicatedQr(context, currentUrl)
                                            .onFailure { AppNoticeCenter.post("分享二维码失败，请先保存后发送", failure = true) }
                                    } finally {
                                        activeQrAction = null
                                    }
                                }
                            },
                            enabled = currentUrl != null,
                            busy = activeQrAction == DedicatedQrAction.SHARE,
                            interactionSource = shareInteraction,
                            containerColor = PineGreen.copy(alpha = 0.72f),
                            borderColor = Color.White.copy(alpha = 0.34f),
                            contentColor = Color(0xFFFFFCF7),
                            modifier = Modifier.weight(1f).testTag("dedicated_qr_share"),
                        )
                    }
                } else {
                    Text(
                        text = "粘贴网易云 Cookie（需含 MUSIC_U=...）。凭据仅以 Keystore 加密存本机，不回显不上传。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    InterceptPlatformTextInput(cookiePasteIme) {
                        OutlinedTextField(
                            value = cookieInput,
                            onValueChange = {
                                cookieInput = it.take(16384)
                                if (cookieError != null) viewModel.clearCookieError()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dedicated_cookie_input"),
                            enabled = !importingCookie,
                            singleLine = false,
                            maxLines = 4,
                            label = { Text("网易云 Cookie") },
                            placeholder = {
                                Text(
                                    "MUSIC_U=...",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.62f),
                                )
                            },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Password,
                            ),
                            shape = RoundedCornerShape(18.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                focusedContainerColor = Color.White.copy(alpha = 0.14f),
                                unfocusedContainerColor = Color.White.copy(alpha = 0.08f),
                                focusedBorderColor = SoftLiquidActiveTint.copy(alpha = 0.72f),
                                unfocusedBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
                                cursorColor = SoftLiquidActiveTint,
                            ),
                        )
                    }
                    if (!cookieError.isNullOrBlank()) {
                        Text(
                            text = cookieError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFF8E85),
                            modifier = Modifier.fillMaxWidth().testTag("dedicated_cookie_error"),
                        )
                    }
                    DedicatedDialogActionButton(
                        label = if (importingCookie) "正在验证并加密保存…" else "导入并启用专属音源",
                        onClick = {
                            val raw = cookieInput
                            cookieInput = ""
                            viewModel.importCookie(raw) {
                                onDismiss()
                            }
                        },
                        enabled = cookieInput.isNotBlank() && !importingCookie,
                        containerColor = PineGreen.copy(alpha = 0.72f),
                        borderColor = Color.White.copy(alpha = 0.34f),
                        contentColor = Color(0xFFFFFCF7),
                        modifier = Modifier.fillMaxWidth().testTag("dedicated_cookie_submit"),
                    )
                }
            }
        }
    }
}

/** Flat translucent button inside a liquid-glass dialog — strictly avoids double lens refraction. */
@Composable
private fun DedicatedDialogActionButton(
    label: String,
    onClick: () -> Unit,
    containerColor: Color,
    borderColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val shape = RoundedCornerShape(14.dp)
    val bg = when {
        !enabled -> containerColor.copy(alpha = containerColor.alpha * 0.45f)
        busy -> containerColor.copy(alpha = containerColor.alpha * 0.84f)
        else -> containerColor
    }
    val border = when {
        !enabled -> borderColor.copy(alpha = borderColor.alpha * 0.45f)
        busy -> borderColor.copy(alpha = borderColor.alpha * 0.84f)
        else -> borderColor
    }
    val fg = when {
        !enabled -> contentColor.copy(alpha = 0.46f)
        busy -> contentColor.copy(alpha = 0.78f)
        else -> contentColor
    }
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, border, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
        )
    }
}

@Composable
private fun DedicatedLoginTabButton(
    label: String,
    selected: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(13.dp)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) Color.White.copy(alpha = 0.24f) else Color.Transparent)
            .border(
                width = if (selected) 0.75.dp else 0.dp,
                color = if (selected) Color.White.copy(alpha = 0.44f) else Color.Transparent,
                shape = shape,
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .testTag(tag)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DedicatedQrGlassPane(
    accent: Color,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(25.dp)
    Box(
        modifier = Modifier
            .size(246.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.64f),
                        lerp(accent, Color.White, 0.88f).copy(alpha = 0.48f),
                    ),
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.66f), shape)
            .padding(11.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

private suspend fun saveDedicatedQrToGallery(
    context: Context,
    qrContent: String,
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        val appContext = context.applicationContext
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "松果SONG_专属音源二维码_$stamp.png"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/松果SONG")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("无法创建相册图片")
            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    QrBitmapGenerator.writePng(qrContent, out, size = 768)
                    out.flush()
                } ?: throw IOException("无法写入二维码图片")
                resolver.update(itemUri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            } catch (error: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw error
            }
            "相册 Pictures/松果SONG"
        } else {
            val base = appContext.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                ?: File(appContext.filesDir, "Pictures")
            val dir = File(base, "松果SONG").apply { mkdirs() }
            FileOutputStream(File(dir, fileName)).use { out ->
                QrBitmapGenerator.writePng(qrContent, out, size = 768)
                out.flush()
            }
            "应用图片目录/松果SONG"
        }
    }
}

private suspend fun shareDedicatedQr(
    context: Context,
    qrContent: String,
): Result<Unit> = runCatching {
    val shareUri = withContext(Dispatchers.IO) {
        val dir = File(context.applicationContext.cacheDir, "qr_share").apply { mkdirs() }
        val file = File(dir, "netease_dedicated_qr.png")
        FileOutputStream(file).use { out ->
            QrBitmapGenerator.writePng(qrContent, out, size = 768)
            out.flush()
        }
        FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    }
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, shareUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(sendIntent, "分享网易云登录二维码").apply {
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    withContext(Dispatchers.Main) {
        context.startActivity(chooser)
    }
}
