package com.songguomusic.app.ui.screens.settings

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.rounded.FolderOpen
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import coil3.compose.AsyncImage
import com.songguomusic.app.BuildConfig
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
import com.songguomusic.app.data.remote.PlatformQrLoginResult
import com.songguomusic.app.data.remote.PlatformQrLoginTicket
import com.songguomusic.app.data.remote.PrivatePlaybackAccounts
import com.songguomusic.app.data.remote.QrLoginResult
import com.songguomusic.app.data.remote.QrLoginTicket
import com.songguomusic.app.data.remote.QishuiDedicatedSession
import com.songguomusic.app.data.remote.QishuiPlaybackAccountRepository
import com.songguomusic.app.data.remote.QishuiVerificationException
import com.songguomusic.app.data.remote.QishuiVerificationPrompt
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.GlassSwitch as Switch
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.NeteaseQrCode
import com.songguomusic.app.ui.components.PlatformLogo
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.platformVisualStyle
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import com.songguomusic.app.ui.screens.mine.AccountLoginContent
import com.songguomusic.app.ui.screens.mine.QishuiVerificationDialog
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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

private enum class DedicatedBadgeTone {
    VIP,
    BOUND,
    WARNING,
    NEUTRAL,
}

internal enum class DedicatedDebugAction {
    LOGIN_NETEASE,
    LOGIN_QISHUI,
    MANAGE_DEMO_QISHUI,
    MANAGE_DEMO_NETEASE,
}

private class DedicatedQrExportPayload(
    val content: String?,
    val imageBytes: ByteArray?,
) {
    val isAvailable: Boolean get() = !content.isNullOrBlank() || imageBytes != null
}

private data class DedicatedManageDisplayModel(
    val source: MusicSource,
    val nickname: String,
    val avatarUrl: String,
    val badgeLabel: String,
    val badgeTone: DedicatedBadgeTone,
    val effectiveEnabled: Boolean,
    val statusDescription: String,
    val debugDemo: Boolean,
)

internal fun dedicatedRefreshNotice(outcome: DedicatedRefreshOutcome): Pair<String, Boolean> = when (outcome) {
    DedicatedRefreshOutcome.REFRESHED -> "专属音源状态已刷新" to false
    DedicatedRefreshOutcome.EXPIRED -> "专属音源登录已过期，请重新扫码或导入" to true
    DedicatedRefreshOutcome.NETWORK_UNAVAILABLE -> "当前网络不可用，暂时无法验证，已保留上次状态" to true
    DedicatedRefreshOutcome.NOT_CONFIGURED -> "尚未配置专属音源" to true
}

@HiltViewModel
class DedicatedNeteaseSourceViewModel @Inject constructor(
    private val playbackAccountRepository: NeteasePlaybackAccountRepository,
    private val qishuiPlaybackAccountRepository: QishuiPlaybackAccountRepository,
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

    val qishuiEnabled: StateFlow<Boolean> = settingsRepository.qishuiDedicatedPlaybackAccountEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)
    val qishuiSession: StateFlow<QishuiDedicatedSession?> = qishuiPlaybackAccountRepository.session
    val qishuiStatus: StateFlow<DedicatedPlaybackAccountStatus> = qishuiPlaybackAccountRepository.status
    val qishuiVipType: StateFlow<Int?> = qishuiPlaybackAccountRepository.vipType
    val isQishuiDedicatedActive: StateFlow<Boolean> = qishuiPlaybackAccountRepository.isDedicatedPlaybackActive
    internal val qishuiVerification: StateFlow<QishuiVerificationPrompt?> = qishuiPlaybackAccountRepository.verificationPrompt

    val downloadLocation: StateFlow<DownloadLocation> = downloadRepository.location
    val downloadSummary: StateFlow<DownloadActiveSummary> = downloadRepository.activeSummary
    val completedDownloadCount: StateFlow<Int> = downloadRepository.tasks
        .map { list -> list.count { it.status == DownloadTaskStatus.COMPLETED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    private val _qrTicket = MutableStateFlow<QrLoginTicket?>(null)
    val qrTicket: StateFlow<QrLoginTicket?> = _qrTicket.asStateFlow()

    private val _qrStatus = MutableStateFlow("")
    val qrStatus: StateFlow<String> = _qrStatus.asStateFlow()

    private val _qishuiQrTicket = MutableStateFlow<PlatformQrLoginTicket?>(null)
    val qishuiQrTicket: StateFlow<PlatformQrLoginTicket?> = _qishuiQrTicket.asStateFlow()

    private val _qishuiQrStatus = MutableStateFlow("")
    val qishuiQrStatus: StateFlow<String> = _qishuiQrStatus.asStateFlow()

    private val _qishuiQrRetryRequired = MutableStateFlow(false)
    val qishuiQrRetryRequired: StateFlow<Boolean> = _qishuiQrRetryRequired.asStateFlow()

    private val _refreshingNetease = MutableStateFlow(false)
    val refreshingNetease: StateFlow<Boolean> = _refreshingNetease.asStateFlow()

    private val _refreshingQishui = MutableStateFlow(false)
    val refreshingQishui: StateFlow<Boolean> = _refreshingQishui.asStateFlow()

    private val _importingCookie = MutableStateFlow(false)
    val importingCookie: StateFlow<Boolean> = _importingCookie.asStateFlow()

    private val _cookieError = MutableStateFlow<String?>(null)
    val cookieError: StateFlow<String?> = _cookieError.asStateFlow()

    private var qrPollingJob: Job? = null
    private var qishuiQrPollingJob: Job? = null
    private var cookieImportJob: Job? = null
    private var cookieImportScopeGeneration: Long = 0L
    private var cookieImportAttemptGeneration: Long = 0L

    fun setEnabled(value: Boolean) {
        viewModelScope.launch {
            try {
                settingsRepository.setPrivatePlaybackAccountEnabled(value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post("切换开关失败，请稍后重试", failure = true)
            }
        }
    }

    fun setQishuiEnabled(value: Boolean) {
        viewModelScope.launch {
            try {
                settingsRepository.setQishuiDedicatedPlaybackAccountEnabled(value)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post("切换开关失败，请稍后重试", failure = true)
            }
        }
    }

    fun startQrLogin(onLoggedIn: () -> Unit) {
        cancelQishuiQrLogin()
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

    fun startQishuiQrLogin(onLoggedIn: () -> Unit) {
        cancelQrLogin()
        qishuiQrPollingJob?.cancel()
        qishuiPlaybackAccountRepository.beginLogin()
        _qishuiQrTicket.value = null
        _qishuiQrRetryRequired.value = false
        _qishuiQrStatus.value = "正在生成二维码…"
        qishuiQrPollingJob = viewModelScope.launch {
            fun stopAttempt(message: String) {
                qishuiPlaybackAccountRepository.cancelLogin()
                _qishuiQrTicket.value = null
                _qishuiQrRetryRequired.value = true
                _qishuiQrStatus.value = message
            }
            val ticket = try {
                qishuiPlaybackAccountRepository.createQrTicket()
            } catch (_: TimeoutCancellationException) {
                stopAttempt("汽水二维码生成超时，请点击刷新重试")
                return@launch
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = when (error) {
                    is QishuiVerificationException -> error.userMessage
                    else -> "汽水二维码生成失败，请检查网络或系统 WebView 后刷新"
                }
                stopAttempt(message)
                return@launch
            }
            currentCoroutineContext().ensureActive()
            _qishuiQrTicket.value = ticket
            _qishuiQrStatus.value = "请使用汽水音乐扫码并确认"
            var nextPollDelay = 2_500L
            while (System.currentTimeMillis() < ticket.expiresAt) {
                delay(nextPollDelay)
                val result = try {
                    qishuiPlaybackAccountRepository.checkQrLogin(ticket)
                } catch (_: TimeoutCancellationException) {
                    PlatformQrLoginResult.Failed("汽水登录请求超时，请点击刷新重试", retryable = false)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (error is QishuiVerificationException) {
                        PlatformQrLoginResult.Failed(error.userMessage, retryable = false)
                    } else {
                        PlatformQrLoginResult.Failed("汽水登录暂未确认，正在重试…")
                    }
                }
                currentCoroutineContext().ensureActive()
                when (result) {
                    PlatformQrLoginResult.Waiting -> {
                        _qishuiQrStatus.value = "等待扫码…"
                        nextPollDelay = 3_000L
                    }
                    PlatformQrLoginResult.Scanned -> {
                        _qishuiQrStatus.value = "已扫码，请在汽水音乐中确认"
                        nextPollDelay = 2_400L
                    }
                    PlatformQrLoginResult.Expired -> {
                        stopAttempt("二维码已过期，请点击刷新")
                        return@launch
                    }
                    is PlatformQrLoginResult.Success -> {
                        _qishuiQrStatus.value = "登录成功"
                        _qishuiQrTicket.value = null
                        _qishuiQrRetryRequired.value = false
                        val nick = result.session.nickname.ifBlank { "汽水音乐" }
                        AppNoticeCenter.post("已绑定专属汽水音源：$nick")
                        onLoggedIn()
                        return@launch
                    }
                    is PlatformQrLoginResult.Failed -> {
                        if (!result.retryable) {
                            stopAttempt(result.message)
                            return@launch
                        }
                        _qishuiQrStatus.value = result.message
                        nextPollDelay = 5_000L
                    }
                }
            }
            stopAttempt("二维码已过期，请点击刷新")
        }
    }

    fun cancelQishuiQrLogin() {
        qishuiQrPollingJob?.cancel()
        qishuiQrPollingJob = null
        qishuiPlaybackAccountRepository.cancelLogin()
        _qishuiQrTicket.value = null
        _qishuiQrStatus.value = ""
        _qishuiQrRetryRequired.value = false
    }

    fun clearCookieError() {
        _cookieError.value = null
    }

    fun resetCookieImportScope() {
        cookieImportScopeGeneration++
        cookieImportJob?.cancel()
        cookieImportJob = null
        _importingCookie.value = false
        _cookieError.value = null
    }

    fun importCookie(source: MusicSource, rawCookie: String, onSuccess: () -> Unit) {
        if (_importingCookie.value) return
        val scopeGeneration = cookieImportScopeGeneration
        val attemptGeneration = ++cookieImportAttemptGeneration
        _importingCookie.value = true
        _cookieError.value = null
        cookieImportJob = viewModelScope.launch {
            fun isCurrentImport(): Boolean =
                cookieImportScopeGeneration == scopeGeneration &&
                    cookieImportAttemptGeneration == attemptGeneration
            try {
                when (source) {
                    MusicSource.QISHUI -> {
                        qishuiPlaybackAccountRepository.importCookie(rawCookie)
                            .onSuccess { session ->
                                if (!isCurrentImport()) return@onSuccess
                                val nick = session.profile.nickname.ifBlank { "汽水音乐" }
                                AppNoticeCenter.post("已绑定专属汽水音源：$nick")
                                onSuccess()
                            }
                            .onFailure { error ->
                                if (!isCurrentImport()) return@onFailure
                                _cookieError.value = error.message ?: "汽水音乐凭据无效或账号服务暂不可用"
                            }
                    }
                    else -> {
                        playbackAccountRepository.importCookie(rawCookie)
                            .onSuccess { profile ->
                                if (!isCurrentImport()) return@onSuccess
                                val nick = profile.nickname.ifBlank { "网易云音乐" }
                                AppNoticeCenter.post("已绑定专属音源：$nick")
                                onSuccess()
                            }
                            .onFailure { error ->
                                if (!isCurrentImport()) return@onFailure
                                _cookieError.value = error.message ?: "网易云凭据无效或账号服务暂不可用"
                            }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                if (isCurrentImport()) {
                    _importingCookie.value = false
                    cookieImportJob = null
                }
            }
        }
    }

    fun refreshStatus(source: MusicSource) {
        val stateFlow = if (source == MusicSource.QISHUI) _refreshingQishui else _refreshingNetease
        if (stateFlow.value) return
        stateFlow.value = true
        viewModelScope.launch {
            try {
                val outcome = if (source == MusicSource.QISHUI) {
                    qishuiPlaybackAccountRepository.refreshSessionAndVipOutcome()
                } else {
                    playbackAccountRepository.refreshSessionAndSvipOutcome()
                }
                val (message, failure) = dedicatedRefreshNotice(outcome)
                AppNoticeCenter.post(message, failure = failure)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post("当前网络不可用，暂时无法验证，已保留上次状态", failure = true)
            } finally {
                stateFlow.value = false
            }
        }
    }

    fun clearSession(source: MusicSource) {
        viewModelScope.launch {
            try {
                if (source == MusicSource.QISHUI) {
                    qishuiPlaybackAccountRepository.clearSession()
                    AppNoticeCenter.post("已退出专属汽水音源账号")
                } else {
                    playbackAccountRepository.clearSession()
                    AppNoticeCenter.post("已退出专属网易云音源账号")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post("退出专属账号失败，请稍后重试", failure = true)
            }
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
        cancelQishuiQrLogin()
        resetCookieImportScope()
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
    debugDedicatedAction: DedicatedDebugAction? = null,
    debugDedicatedActionToken: Int = 0,
    viewModel: DedicatedNeteaseSourceViewModel = hiltViewModel(),
): PlaybackSourceAndDownloadContent {
    var loginDialogSource by rememberSaveable { mutableStateOf<MusicSource?>(null) }
    var manageDialogSource by rememberSaveable { mutableStateOf<MusicSource?>(null) }
    var manageDialogDebugDemo by rememberSaveable { mutableStateOf(false) }
    var logoutConfirmSource by rememberSaveable { mutableStateOf<MusicSource?>(null) }
    var logoutConfirmDebugDemo by rememberSaveable { mutableStateOf(false) }

    val qishuiVerification by viewModel.qishuiVerification.collectAsStateWithLifecycle()

    val pickDirectory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.setCustomDownloadTree(uri)
    }

    LaunchedEffect(debugOpenLoginToken) {
        if (BuildConfig.DEBUG && debugOpenLoginToken > 0) {
            manageDialogSource = null
            manageDialogDebugDemo = false
            loginDialogSource = MusicSource.NETEASE
        }
    }

    LaunchedEffect(debugDedicatedActionToken, debugDedicatedAction) {
        if (BuildConfig.DEBUG && debugDedicatedActionToken > 0 && debugDedicatedAction != null) {
            when (debugDedicatedAction) {
                DedicatedDebugAction.LOGIN_NETEASE -> {
                    manageDialogSource = null
                    manageDialogDebugDemo = false
                    loginDialogSource = MusicSource.NETEASE
                }
                DedicatedDebugAction.LOGIN_QISHUI -> {
                    manageDialogSource = null
                    manageDialogDebugDemo = false
                    loginDialogSource = MusicSource.QISHUI
                }
                DedicatedDebugAction.MANAGE_DEMO_QISHUI -> {
                    loginDialogSource = null
                    manageDialogSource = MusicSource.QISHUI
                    manageDialogDebugDemo = true
                }
                DedicatedDebugAction.MANAGE_DEMO_NETEASE -> {
                    loginDialogSource = null
                    manageDialogSource = MusicSource.NETEASE
                    manageDialogDebugDemo = true
                }
            }
        }
    }

    LaunchedEffect(showDialogs) {
        if (!showDialogs) {
            viewModel.cancelQrLogin()
            viewModel.cancelQishuiQrLogin()
            viewModel.resetCookieImportScope()
        }
    }

    val dedicatedSourceCard: @Composable () -> Unit = {
        val neteaseEnabled by viewModel.enabled.collectAsStateWithLifecycle()
        val neteaseSession by viewModel.session.collectAsStateWithLifecycle()
        val neteaseStatus by viewModel.status.collectAsStateWithLifecycle()
        val neteaseSvipActive by viewModel.svipActive.collectAsStateWithLifecycle()
        val hasLegacyPrivateFallback by viewModel.hasLegacyPrivateFallback.collectAsStateWithLifecycle()

        val qishuiEnabled by viewModel.qishuiEnabled.collectAsStateWithLifecycle()
        val qishuiSession by viewModel.qishuiSession.collectAsStateWithLifecycle()
        val qishuiStatus by viewModel.qishuiStatus.collectAsStateWithLifecycle()
        val qishuiVipType by viewModel.qishuiVipType.collectAsStateWithLifecycle()

        DedicatedSourcesOverviewCard(
            neteaseEnabled = neteaseEnabled,
            neteaseSession = neteaseSession,
            neteaseStatus = neteaseStatus,
            neteaseSvipActive = neteaseSvipActive,
            hasLegacyPrivateFallback = hasLegacyPrivateFallback,
            qishuiEnabled = qishuiEnabled,
            qishuiSession = qishuiSession,
            qishuiStatus = qishuiStatus,
            qishuiVipType = qishuiVipType,
            palette = palette,
            onNeteaseRowClick = {
                if (neteaseStatus == DedicatedPlaybackAccountStatus.ACTIVE && neteaseSession != null) {
                    manageDialogDebugDemo = false
                    manageDialogSource = MusicSource.NETEASE
                } else {
                    loginDialogSource = MusicSource.NETEASE
                }
            },
            onNeteaseToggle = { next ->
                val hasActive = neteaseStatus == DedicatedPlaybackAccountStatus.ACTIVE && neteaseSession != null
                if (next && !hasActive && !hasLegacyPrivateFallback) {
                    loginDialogSource = MusicSource.NETEASE
                } else {
                    viewModel.setEnabled(next)
                }
            },
            onQishuiRowClick = {
                if (qishuiStatus == DedicatedPlaybackAccountStatus.ACTIVE && qishuiSession != null) {
                    manageDialogDebugDemo = false
                    manageDialogSource = MusicSource.QISHUI
                } else {
                    loginDialogSource = MusicSource.QISHUI
                }
            },
            onQishuiToggle = { next ->
                val hasActive = qishuiStatus == DedicatedPlaybackAccountStatus.ACTIVE && qishuiSession != null
                if (next && !hasActive) {
                    loginDialogSource = MusicSource.QISHUI
                } else {
                    viewModel.setQishuiEnabled(next)
                }
            },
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
            val activeManageSource = manageDialogSource
            if (activeManageSource != null && logoutConfirmSource == null) {
                val isDemo = BuildConfig.DEBUG && manageDialogDebugDemo
                val neteaseEnabled by viewModel.enabled.collectAsStateWithLifecycle()
                val neteaseSession by viewModel.session.collectAsStateWithLifecycle()
                val neteaseStatus by viewModel.status.collectAsStateWithLifecycle()
                val neteaseSvipActive by viewModel.svipActive.collectAsStateWithLifecycle()
                val refreshingNetease by viewModel.refreshingNetease.collectAsStateWithLifecycle()

                val qishuiEnabled by viewModel.qishuiEnabled.collectAsStateWithLifecycle()
                val qishuiSession by viewModel.qishuiSession.collectAsStateWithLifecycle()
                val qishuiStatus by viewModel.qishuiStatus.collectAsStateWithLifecycle()
                val qishuiVipType by viewModel.qishuiVipType.collectAsStateWithLifecycle()
                val refreshingQishui by viewModel.refreshingQishui.collectAsStateWithLifecycle()

                val manageModel = remember(
                    activeManageSource, isDemo,
                    neteaseEnabled, neteaseSession, neteaseStatus, neteaseSvipActive,
                    qishuiEnabled, qishuiSession, qishuiStatus, qishuiVipType,
                ) {
                    buildDedicatedManageDisplayModel(
                        source = activeManageSource,
                        debugDemo = isDemo,
                        neteaseEnabled = neteaseEnabled,
                        neteaseSession = neteaseSession,
                        neteaseStatus = neteaseStatus,
                        neteaseSvipActive = neteaseSvipActive,
                        qishuiEnabled = qishuiEnabled,
                        qishuiSession = qishuiSession,
                        qishuiStatus = qishuiStatus,
                        qishuiVipType = qishuiVipType,
                    )
                }

                LaunchedEffect(activeManageSource, isDemo, manageModel) {
                    if (!isDemo && manageModel == null) {
                        manageDialogSource = null
                    }
                }

                if (manageModel != null) {
                    val refreshing = if (activeManageSource == MusicSource.QISHUI) refreshingQishui else refreshingNetease
                    DedicatedSourceManageDialog(
                        model = manageModel,
                        refreshing = !isDemo && refreshing,
                        glassColor = palette.accent,
                        onRefresh = {
                            if (isDemo) {
                                AppNoticeCenter.post("专属音源状态已刷新")
                            } else {
                                viewModel.refreshStatus(activeManageSource)
                            }
                        },
                        onRebind = {
                            manageDialogSource = null
                            manageDialogDebugDemo = false
                            loginDialogSource = activeManageSource
                        },
                        onRequestLogout = {
                            logoutConfirmDebugDemo = isDemo
                            logoutConfirmSource = activeManageSource
                        },
                        onDismiss = {
                            manageDialogSource = null
                            manageDialogDebugDemo = false
                        },
                    )
                }
            }

            val activeLoginSource = loginDialogSource
            if (activeLoginSource != null) {
                DedicatedSourceLoginDialog(
                    source = activeLoginSource,
                    glassColor = palette.accent,
                    viewModel = viewModel,
                    onDismiss = {
                        viewModel.cancelQrLogin()
                        viewModel.cancelQishuiQrLogin()
                        viewModel.resetCookieImportScope()
                        if (loginDialogSource == activeLoginSource) {
                            loginDialogSource = null
                        }
                    },
                )
            }

            val confirmSource = logoutConfirmSource
            if (confirmSource != null) {
                val isQishui = confirmSource == MusicSource.QISHUI
                LiquidGlassConfirmDialog(
                    title = if (isQishui) "退出专属汽水音源" else "退出专属网易云音源",
                    message = if (isQishui) {
                        "退出后将清除本机加密保存的专属汽水凭据，汽水音乐在线播放、VIP 音质与沉浸分析将恢复使用主账号；你的主账号歌单、红心、评论与播放历史不受影响。"
                    } else {
                        "退出后将清除本机加密保存的专属网易云凭据，网易云在线播放与歌曲下载将恢复使用主账号；你的主账号歌单、红心与聆听记录不受影响。"
                    },
                    confirmLabel = "退出",
                    dismissLabel = "取消",
                    destructive = true,
                    glassColor = palette.accent,
                    compact = false,
                    confirmButtonModifier = Modifier.testTag("dedicated_source_logout_confirm"),
                    onConfirm = {
                        val wasDemo = BuildConfig.DEBUG && logoutConfirmDebugDemo
                        logoutConfirmSource = null
                        logoutConfirmDebugDemo = false
                        if (manageDialogSource == confirmSource) {
                            manageDialogSource = null
                            manageDialogDebugDemo = false
                        }
                        if (wasDemo) {
                            AppNoticeCenter.post("已关闭调试预览")
                        } else {
                            viewModel.clearSession(confirmSource)
                        }
                    },
                    onDismiss = {
                        logoutConfirmSource = null
                        logoutConfirmDebugDemo = false
                    },
                )
            }
        }
    }

    // Host Qishui security verification strictly at section root (outside AnimatedContent) so WebView is never recreated.
    if (showDialogs && qishuiVerification != null) {
        QishuiVerificationDialog(qishuiVerification!!)
    }

    return PlaybackSourceAndDownloadContent(
        dedicatedSourceCard = dedicatedSourceCard,
        songDownloadCard = songDownloadCard,
    )
}

private fun neteaseBadgeSpec(
    status: DedicatedPlaybackAccountStatus,
    session: NeteaseSession?,
    svipActive: Boolean?,
): Pair<String, DedicatedBadgeTone> = when {
    status == DedicatedPlaybackAccountStatus.ACTIVE && session != null -> when {
        svipActive == true -> "SVIP" to DedicatedBadgeTone.VIP
        session.profile.vipType > 0 -> "黑胶VIP" to DedicatedBadgeTone.VIP
        else -> "已绑定" to DedicatedBadgeTone.BOUND
    }
    status == DedicatedPlaybackAccountStatus.EXPIRED -> "已过期" to DedicatedBadgeTone.WARNING
    else -> "未配置" to DedicatedBadgeTone.NEUTRAL
}

private fun qishuiBadgeSpec(
    status: DedicatedPlaybackAccountStatus,
    session: QishuiDedicatedSession?,
    vipType: Int?,
): Pair<String, DedicatedBadgeTone> = when {
    status == DedicatedPlaybackAccountStatus.ACTIVE && session != null -> {
        val resolvedVip = vipType ?: session.profile.vipType.takeIf { session.profile.vipKnown }
        when (resolvedVip) {
            2 -> "SVIP" to DedicatedBadgeTone.VIP
            1 -> "VIP" to DedicatedBadgeTone.VIP
            else -> "已绑定" to DedicatedBadgeTone.BOUND
        }
    }
    status == DedicatedPlaybackAccountStatus.EXPIRED -> "已过期" to DedicatedBadgeTone.WARNING
    else -> "未配置" to DedicatedBadgeTone.NEUTRAL
}

private fun buildDedicatedManageDisplayModel(
    source: MusicSource,
    debugDemo: Boolean,
    neteaseEnabled: Boolean,
    neteaseSession: NeteaseSession?,
    neteaseStatus: DedicatedPlaybackAccountStatus,
    neteaseSvipActive: Boolean?,
    qishuiEnabled: Boolean,
    qishuiSession: QishuiDedicatedSession?,
    qishuiStatus: DedicatedPlaybackAccountStatus,
    qishuiVipType: Int?,
): DedicatedManageDisplayModel? {
    if (debugDemo) {
        return if (source == MusicSource.QISHUI) {
            DedicatedManageDisplayModel(
                source = MusicSource.QISHUI,
                nickname = "汽水音乐体验号",
                avatarUrl = "",
                badgeLabel = "SVIP",
                badgeTone = DedicatedBadgeTone.VIP,
                effectiveEnabled = true,
                statusDescription = "已生效：汽水音乐在线播放、VIP 音质与沉浸分析优先走此音源账号",
                debugDemo = true,
            )
        } else {
            DedicatedManageDisplayModel(
                source = MusicSource.NETEASE,
                nickname = "网易云黑胶体验号",
                avatarUrl = "",
                badgeLabel = "SVIP",
                badgeTone = DedicatedBadgeTone.VIP,
                effectiveEnabled = true,
                statusDescription = "已生效：网易云在线播放与歌曲下载优先走此音源账号",
                debugDemo = true,
            )
        }
    }
    return when (source) {
        MusicSource.QISHUI -> {
            if (qishuiStatus != DedicatedPlaybackAccountStatus.ACTIVE || qishuiSession == null) return null
            val (badgeLabel, badgeTone) = qishuiBadgeSpec(qishuiStatus, qishuiSession, qishuiVipType)
            DedicatedManageDisplayModel(
                source = MusicSource.QISHUI,
                nickname = qishuiSession.profile.nickname.ifBlank { "汽水音源账号" },
                avatarUrl = qishuiSession.profile.avatarUrl,
                badgeLabel = badgeLabel,
                badgeTone = badgeTone,
                effectiveEnabled = qishuiEnabled,
                statusDescription = if (qishuiEnabled) {
                    "已生效：汽水音乐在线播放、VIP 音质与沉浸分析优先走此音源账号"
                } else {
                    "已停用：当前汽水音乐在线播放、VIP 音质与沉浸分析走主账号"
                },
                debugDemo = false,
            )
        }
        else -> {
            if (neteaseStatus != DedicatedPlaybackAccountStatus.ACTIVE || neteaseSession == null) return null
            val (badgeLabel, badgeTone) = neteaseBadgeSpec(neteaseStatus, neteaseSession, neteaseSvipActive)
            DedicatedManageDisplayModel(
                source = MusicSource.NETEASE,
                nickname = neteaseSession.profile.nickname.ifBlank { "网易云音源账号" },
                avatarUrl = neteaseSession.profile.avatarUrl,
                badgeLabel = badgeLabel,
                badgeTone = badgeTone,
                effectiveEnabled = neteaseEnabled,
                statusDescription = if (neteaseEnabled) {
                    "已生效：网易云在线播放与歌曲下载优先走此音源账号"
                } else {
                    "已停用：当前网易云在线播放与歌曲下载走主账号"
                },
                debugDemo = false,
            )
        }
    }
}

@Composable
private fun DedicatedSourcesOverviewCard(
    neteaseEnabled: Boolean,
    neteaseSession: NeteaseSession?,
    neteaseStatus: DedicatedPlaybackAccountStatus,
    neteaseSvipActive: Boolean?,
    hasLegacyPrivateFallback: Boolean,
    qishuiEnabled: Boolean,
    qishuiSession: QishuiDedicatedSession?,
    qishuiStatus: DedicatedPlaybackAccountStatus,
    qishuiVipType: Int?,
    palette: ListeningCardPalette,
    onNeteaseRowClick: () -> Unit,
    onNeteaseToggle: (Boolean) -> Unit,
    onQishuiRowClick: () -> Unit,
    onQishuiToggle: (Boolean) -> Unit,
) {
    val cardShape = RoundedCornerShape(22.dp)
    val innerShape = RoundedCornerShape(16.dp)

    val neteaseActive = neteaseStatus == DedicatedPlaybackAccountStatus.ACTIVE && neteaseSession != null
    val neteaseChecked = neteaseEnabled && (neteaseActive || hasLegacyPrivateFallback)
    val (neteaseBadgeLabel, neteaseBadgeTone) = neteaseBadgeSpec(neteaseStatus, neteaseSession, neteaseSvipActive)
    val neteaseSubtitle = when {
        neteaseStatus == DedicatedPlaybackAccountStatus.ACTIVE && neteaseSession != null -> {
            val nick = neteaseSession.profile.nickname.ifBlank { "网易云音源账号" }
            if (neteaseChecked) "$nick · 生效中" else "$nick · 已停用"
        }
        neteaseStatus == DedicatedPlaybackAccountStatus.EXPIRED -> "登录态已过期，点击重新绑定"
        hasLegacyPrivateFallback && neteaseChecked -> "旧版配置生效中 · 点击绑定账号"
        else -> "点击扫码或导入 Cookie"
    }

    val qishuiActive = qishuiStatus == DedicatedPlaybackAccountStatus.ACTIVE && qishuiSession != null
    val qishuiChecked = qishuiEnabled && qishuiActive
    val (qishuiBadgeLabel, qishuiBadgeTone) = qishuiBadgeSpec(qishuiStatus, qishuiSession, qishuiVipType)
    val qishuiSubtitle = when {
        qishuiStatus == DedicatedPlaybackAccountStatus.ACTIVE && qishuiSession != null -> {
            val nick = qishuiSession.profile.nickname.ifBlank { "汽水音源账号" }
            if (qishuiChecked) "$nick · 生效中" else "$nick · 已停用"
        }
        qishuiStatus == DedicatedPlaybackAccountStatus.EXPIRED -> "登录态已过期，点击重新绑定"
        else -> "点击扫码或导入 Cookie"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .settingsDetailSurface(cardShape, touchLight = false)
            .testTag("settings_dedicated_netease_source")
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = "专属音源",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "仅用于播放直链（网易云含下载），歌单、红心与评论仍 100% 走主账号",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Single flat translucent dual-row container — strictly zero nested Backdrop refraction.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(innerShape)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.045f))
                .border(
                    width = 0.75.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                    shape = innerShape,
                ),
        ) {
            DedicatedSourceOverviewRow(
                source = MusicSource.NETEASE,
                title = "网易云音乐",
                badgeLabel = neteaseBadgeLabel,
                badgeTone = neteaseBadgeTone,
                subtitle = neteaseSubtitle,
                subtitleWarning = neteaseStatus == DedicatedPlaybackAccountStatus.EXPIRED,
                checked = neteaseChecked,
                palette = palette,
                rowTag = "settings_dedicated_netease_row",
                badgeTag = "dedicated_source_badge",
                subtitleTag = "dedicated_netease_subtitle",
                switchTag = "settings_dedicated_source_switch",
                onRowClick = onNeteaseRowClick,
                onToggle = onNeteaseToggle,
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 12.dp),
                thickness = 0.6.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f),
            )
            DedicatedSourceOverviewRow(
                source = MusicSource.QISHUI,
                title = "汽水音乐",
                badgeLabel = qishuiBadgeLabel,
                badgeTone = qishuiBadgeTone,
                subtitle = qishuiSubtitle,
                subtitleWarning = qishuiStatus == DedicatedPlaybackAccountStatus.EXPIRED,
                checked = qishuiChecked,
                palette = palette,
                rowTag = "settings_dedicated_qishui_row",
                badgeTag = "dedicated_qishui_badge",
                subtitleTag = "dedicated_qishui_subtitle",
                switchTag = "settings_dedicated_qishui_switch",
                onRowClick = onQishuiRowClick,
                onToggle = onQishuiToggle,
            )
        }
    }
}

@Composable
private fun DedicatedSourceOverviewRow(
    source: MusicSource,
    title: String,
    badgeLabel: String,
    badgeTone: DedicatedBadgeTone,
    subtitle: String,
    subtitleWarning: Boolean,
    checked: Boolean,
    palette: ListeningCardPalette,
    rowTag: String,
    badgeTag: String,
    subtitleTag: String,
    switchTag: String,
    onRowClick: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val switchInteraction = remember { MutableInteractionSource() }
    val haptic = LocalHapticFeedback.current
    val darkInk = MaterialTheme.colorScheme.onSurface.luminance() < 0.5f
    val warningColor = if (darkInk) Color(0xFFC94135) else Color(0xFFFF9B93)
    val toggleWithFeedback: (Boolean) -> Unit = { next ->
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onToggle(next)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left interactive body (>= 64dp height, completely separate hitbox from right switch)
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 64.dp)
                .clickable(role = Role.Button, onClick = onRowClick)
                .testTag(rowTag)
                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PlatformLogo(
                source = source,
                modifier = Modifier.size(30.dp),
                contentDescription = null,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    DedicatedSourceStatusBadge(
                        label = badgeLabel,
                        tone = badgeTone,
                        darkInk = darkInk,
                        modifier = Modifier.testTag(badgeTag),
                    )
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (subtitleWarning) warningColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(subtitleTag),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f),
            )
        }

        // 8dp breathing space + subtle 1dp x 18dp hairline divider between non-overlapping hitboxes
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(18.dp)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
        )
        Spacer(Modifier.width(4.dp))

        // Right independent switch target (min 56dp x 64dp >= 48dp, zero overlap with left body)
        Box(
            modifier = Modifier
                .widthIn(min = 56.dp)
                .heightIn(min = 64.dp)
                .toggleable(
                    value = checked,
                    interactionSource = switchInteraction,
                    indication = null,
                    role = Role.Switch,
                    onValueChange = toggleWithFeedback,
                )
                .testTag(switchTag)
                .padding(start = 4.dp, end = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Switch(
                checked = checked,
                onCheckedChange = null,
                interactionSource = switchInteraction,
                settingsStyle = true,
                onDragToggle = toggleWithFeedback,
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
    }
}

@Composable
private fun DedicatedSourceStatusBadge(
    label: String,
    tone: DedicatedBadgeTone,
    darkInk: Boolean,
    modifier: Modifier = Modifier,
) {
    val (bg, fg) = when (tone) {
        DedicatedBadgeTone.VIP -> if (darkInk) {
            PineGreen.copy(alpha = 0.20f) to PineGreen
        } else {
            PineGreen.copy(alpha = 0.34f) to Color(0xFFA9E5BA)
        }
        DedicatedBadgeTone.BOUND -> if (darkInk) {
            PineGreen.copy(alpha = 0.13f) to PineGreen
        } else {
            PineGreen.copy(alpha = 0.24f) to Color(0xFFBDE8CA)
        }
        DedicatedBadgeTone.WARNING -> if (darkInk) {
            Color(0xFFC94135).copy(alpha = 0.14f) to Color(0xFFC94135)
        } else {
            Color(0xFFC94135).copy(alpha = 0.28f) to Color(0xFFFF9B93)
        }
        DedicatedBadgeTone.NEUTRAL -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f) to
            MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            lineHeight = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun DedicatedSourceManageDialog(
    model: DedicatedManageDisplayModel,
    refreshing: Boolean,
    glassColor: Color,
    onRefresh: () -> Unit,
    onRebind: () -> Unit,
    onRequestLogout: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isQishui = model.source == MusicSource.QISHUI
    val title = if (isQishui) "专属汽水音源管理" else "专属网易云音源管理"
    val platformAccent = platformVisualStyle(model.source).accentColor
    val infoShape = RoundedCornerShape(16.dp)

    LiquidGlassDialogFrame(
        title = title,
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = false,
        motionKind = SourceSurfaceKind.PANEL,
    ) {
        val darkInk = MaterialTheme.colorScheme.onSurface.luminance() < 0.5f
        val positiveInk = if (darkInk) PineGreen else Color(0xFF8BE0A4)
        val destructiveInk = if (darkInk) Color(0xFFC94135) else Color(0xFFFF968E)
        val destructiveBg = if (darkInk) Color(0xFFC94135).copy(alpha = 0.12f) else Color(0xFFC94135).copy(alpha = 0.22f)
        val destructiveBorder = if (darkInk) Color(0xFFC94135).copy(alpha = 0.34f) else Color(0xFFFF968E).copy(alpha = 0.42f)
        val neutralBtnBg = if (darkInk) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.14f)
        val neutralBtnBorder = if (darkInk) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.28f)

        AccountLoginContent(
            source = model.source,
            name = title,
            onDismiss = onDismiss,
            iconOnlyBack = true,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dedicated_manage_dialog")
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Flat translucent account profile summary card (zero double refraction)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(infoShape)
                        .background(
                            if (model.effectiveEnabled) {
                                PineGreen.copy(alpha = if (darkInk) 0.09f else 0.18f)
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                            },
                        )
                        .border(
                            width = 0.75.dp,
                            color = if (model.effectiveEnabled) {
                                PineGreen.copy(alpha = if (darkInk) 0.24f else 0.36f)
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
                            },
                            shape = infoShape,
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(platformAccent.copy(alpha = 0.16f))
                                .border(0.75.dp, platformAccent.copy(alpha = 0.34f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            PlatformLogo(
                                source = model.source,
                                modifier = Modifier.size(26.dp),
                                contentDescription = null,
                            )
                            if (model.avatarUrl.isNotBlank()) {
                                AsyncImage(
                                    model = model.avatarUrl,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = model.nickname,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f, fill = false)
                                        .testTag("dedicated_manage_nickname"),
                                )
                                DedicatedSourceStatusBadge(
                                    label = model.badgeLabel,
                                    tone = model.badgeTone,
                                    darkInk = darkInk,
                                    modifier = Modifier.testTag("dedicated_manage_badge"),
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (model.effectiveEnabled) positiveInk
                                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.50f),
                                        ),
                                )
                                Text(
                                    text = if (model.effectiveEnabled) "当前已启用" else "当前已停用",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (model.effectiveEnabled) positiveInk else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    Text(
                        text = model.statusDescription,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("dedicated_manage_status_desc"),
                    )

                    Text(
                        text = "歌单、红心、评论与播放历史仍 100% 绑定主账号",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                // Three independent 48dp flat translucent action buttons (zero double refraction)
                val refreshInteraction = remember { MutableInteractionSource() }
                val rebindInteraction = remember { MutableInteractionSource() }
                val logoutInteraction = remember { MutableInteractionSource() }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DedicatedDialogActionButton(
                        label = if (refreshing) "刷新中…" else "刷新状态",
                        onClick = onRefresh,
                        enabled = !refreshing,
                        busy = refreshing,
                        interactionSource = refreshInteraction,
                        containerColor = neutralBtnBg,
                        borderColor = neutralBtnBorder,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dedicated_manage_refresh_btn"),
                    )
                    DedicatedDialogActionButton(
                        label = "重新绑定（扫码 / Cookie）",
                        onClick = onRebind,
                        interactionSource = rebindInteraction,
                        containerColor = PineGreen.copy(alpha = 0.78f),
                        borderColor = Color.White.copy(alpha = 0.34f),
                        contentColor = Color(0xFFFFFCF7),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dedicated_manage_rebind_btn"),
                    )
                    DedicatedDialogActionButton(
                        label = "退出专属账号",
                        onClick = onRequestLogout,
                        interactionSource = logoutInteraction,
                        containerColor = destructiveBg,
                        borderColor = destructiveBorder,
                        contentColor = destructiveInk,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dedicated_manage_logout_btn"),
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
private fun DedicatedSourceLoginDialog(
    source: MusicSource,
    glassColor: Color,
    viewModel: DedicatedNeteaseSourceViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isQishui = source == MusicSource.QISHUI
    val title = if (isQishui) "专属汽水音源" else "专属网易云音源"
    var activeTab by rememberSaveable(source) { mutableStateOf(DedicatedLoginTab.QR) }
    var cookieInput by remember(source) { mutableStateOf("") }
    var activeQrAction by remember(source, activeTab) { mutableStateOf<DedicatedQrAction?>(null) }

    val neteaseTicket by viewModel.qrTicket.collectAsStateWithLifecycle()
    val neteaseStatus by viewModel.qrStatus.collectAsStateWithLifecycle()
    val qishuiTicket by viewModel.qishuiQrTicket.collectAsStateWithLifecycle()
    val qishuiStatus by viewModel.qishuiQrStatus.collectAsStateWithLifecycle()
    val qishuiRetryRequired by viewModel.qishuiQrRetryRequired.collectAsStateWithLifecycle()
    val qishuiVerification by viewModel.qishuiVerification.collectAsStateWithLifecycle()
    val importingCookie by viewModel.importingCookie.collectAsStateWithLifecycle()
    val cookieError by viewModel.cookieError.collectAsStateWithLifecycle()
    val accent = platformVisualStyle(source).accentColor

    val waitingVerification = isQishui && qishuiVerification != null
    val retryRequired = isQishui && qishuiRetryRequired && !waitingVerification
    val effectiveStatus = when {
        waitingVerification -> "请完成汽水音乐安全验证"
        isQishui -> qishuiStatus
        else -> neteaseStatus
    }
    val qrExportPayload = when {
        waitingVerification || retryRequired -> DedicatedQrExportPayload(null, null)
        isQishui -> DedicatedQrExportPayload(
            content = qishuiTicket?.qrContent?.takeIf(String::isNotBlank),
            imageBytes = qishuiTicket?.image,
        )
        else -> DedicatedQrExportPayload(
            content = neteaseTicket?.url?.takeIf(String::isNotBlank),
            imageBytes = null,
        )
    }
    val isGeneratingQr = activeTab == DedicatedLoginTab.QR && !waitingVerification && !retryRequired &&
        (if (isQishui) qishuiTicket == null else neteaseTicket == null) &&
        effectiveStatus == "正在生成二维码…"

    val startQrForSource = {
        if (isQishui) {
            viewModel.startQishuiQrLogin(onLoggedIn = onDismiss)
        } else {
            viewModel.startQrLogin(onLoggedIn = onDismiss)
        }
    }

    LaunchedEffect(source, activeTab) {
        if (activeTab == DedicatedLoginTab.QR) {
            viewModel.resetCookieImportScope()
            startQrForSource()
        } else {
            viewModel.cancelQrLogin()
            viewModel.cancelQishuiQrLogin()
        }
    }
    DisposableEffect(source) {
        viewModel.resetCookieImportScope()
        onDispose {
            cookieInput = ""
            viewModel.cancelQrLogin()
            viewModel.cancelQishuiQrLogin()
            viewModel.resetCookieImportScope()
        }
    }

    LiquidGlassDialogFrame(
        title = title,
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = false,
        motionKind = SourceSurfaceKind.PANEL,
    ) {
        val darkInk = MaterialTheme.colorScheme.onSurface.luminance() < 0.5f
        val errorTint = if (darkInk) Color(0xFFC94135) else Color(0xFFFF8E85)
        val secondaryBtnBg = if (darkInk) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.14f)
        val secondaryBtnBorder = if (darkInk) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.28f)

        AccountLoginContent(
            source = source,
            name = title,
            onDismiss = onDismiss,
            onRefresh = if (activeTab == DedicatedLoginTab.QR) startQrForSource else null,
            refreshing = isGeneratingQr,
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
                // Segmented tab pill: QR login vs Cookie import (48dp touch targets)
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
                        when {
                            waitingVerification -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(34.dp),
                                    color = accent,
                                    strokeWidth = 2.6.dp,
                                )
                            }
                            retryRequired -> {
                                DedicatedDialogActionButton(
                                    label = "重新获取二维码",
                                    onClick = startQrForSource,
                                    containerColor = accent.copy(alpha = 0.88f),
                                    borderColor = Color.White.copy(alpha = 0.45f),
                                    contentColor = Color(0xFFFFFCF7),
                                    modifier = Modifier
                                        .padding(horizontal = 12.dp)
                                        .testTag("dedicated_qishui_qr_retry"),
                                )
                            }
                            isQishui -> {
                                val ticket = qishuiTicket
                                when {
                                    ticket == null -> CircularProgressIndicator(
                                        modifier = Modifier.size(34.dp),
                                        color = accent,
                                        strokeWidth = 2.6.dp,
                                    )
                                    !ticket.qrContent.isNullOrBlank() -> NeteaseQrCode(
                                        content = ticket.qrContent,
                                        modifier = Modifier.clip(RoundedCornerShape(18.dp)),
                                        contentDescription = "专属汽水音源登录二维码",
                                    )
                                    ticket.image != null -> QishuiQrImageFallback(
                                        ticketId = ticket.id,
                                        bytes = ticket.image,
                                        accent = accent,
                                    )
                                    else -> CircularProgressIndicator(
                                        modifier = Modifier.size(34.dp),
                                        color = accent,
                                        strokeWidth = 2.6.dp,
                                    )
                                }
                            }
                            else -> {
                                val ticket = neteaseTicket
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
                        }
                    }

                    if (effectiveStatus.isNotBlank()) {
                        Text(
                            text = effectiveStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("dedicated_qr_status"),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val saveInteraction = remember { MutableInteractionSource() }
                        val shareInteraction = remember { MutableInteractionSource() }
                        DedicatedDialogActionButton(
                            label = "保存二维码",
                            onClick = {
                                if (!qrExportPayload.isAvailable || activeQrAction != null) return@DedicatedDialogActionButton
                                activeQrAction = DedicatedQrAction.SAVE
                                scope.launch {
                                    try {
                                        saveDedicatedQrToGallery(context, source, qrExportPayload)
                                            .onSuccess { folder -> AppNoticeCenter.post("二维码已保存至 $folder") }
                                            .onFailure { AppNoticeCenter.post("保存二维码失败，请重试", failure = true) }
                                    } finally {
                                        activeQrAction = null
                                    }
                                }
                            },
                            enabled = qrExportPayload.isAvailable,
                            busy = activeQrAction == DedicatedQrAction.SAVE,
                            interactionSource = saveInteraction,
                            containerColor = secondaryBtnBg,
                            borderColor = secondaryBtnBorder,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f).testTag("dedicated_qr_save"),
                        )
                        DedicatedDialogActionButton(
                            label = "分享二维码",
                            onClick = {
                                if (!qrExportPayload.isAvailable || activeQrAction != null) return@DedicatedDialogActionButton
                                activeQrAction = DedicatedQrAction.SHARE
                                scope.launch {
                                    try {
                                        shareDedicatedQr(context, source, qrExportPayload)
                                            .onFailure { AppNoticeCenter.post("分享二维码失败，请先保存后发送", failure = true) }
                                    } finally {
                                        activeQrAction = null
                                    }
                                }
                            },
                            enabled = qrExportPayload.isAvailable,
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
                        text = if (isQishui) {
                            "粘贴汽水音乐完整 Cookie（含 sessionid / sid_tt）。凭据仅以 Keystore 加密存本机，不回显不上传。"
                        } else {
                            "粘贴网易云 Cookie（需含 MUSIC_U=...）。凭据仅以 Keystore 加密存本机，不回显不上传。"
                        },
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
                            label = { Text(if (isQishui) "汽水音乐 Cookie" else "网易云 Cookie") },
                            placeholder = {
                                Text(
                                    if (isQishui) "sessionid=...; sid_tt=..." else "MUSIC_U=...",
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
                            color = errorTint,
                            modifier = Modifier.fillMaxWidth().testTag("dedicated_cookie_error"),
                        )
                    }
                    DedicatedDialogActionButton(
                        label = if (importingCookie) "正在验证并加密保存…" else "导入并启用专属音源",
                        onClick = {
                            val raw = cookieInput
                            cookieInput = ""
                            viewModel.importCookie(source, raw) {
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

@Composable
private fun QishuiQrImageFallback(
    ticketId: String,
    bytes: ByteArray,
    accent: Color,
) {
    key(ticketId) {
        val decoded by produceState<Pair<Boolean, ImageBitmap?>>(false to null, ticketId) {
            val bitmap = withContext(Dispatchers.Default) {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }
            value = true to bitmap
        }
        val bitmap = decoded.second
        when {
            !decoded.first -> CircularProgressIndicator(
                modifier = Modifier.size(34.dp),
                color = accent,
                strokeWidth = 2.6.dp,
            )
            bitmap != null -> Image(
                bitmap = bitmap,
                contentDescription = "专属汽水音源登录二维码",
                modifier = Modifier
                    .size(224.dp)
                    .clip(RoundedCornerShape(18.dp)),
            )
            else -> Text(
                text = "二维码图片解析失败",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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

private fun writeQrPayloadPng(payload: DedicatedQrExportPayload, output: java.io.OutputStream) {
    when {
        !payload.content.isNullOrBlank() -> QrBitmapGenerator.writePng(payload.content, output, size = 768)
        payload.imageBytes != null -> output.write(payload.imageBytes)
        else -> throw IOException("二维码内容为空")
    }
    output.flush()
}

private suspend fun saveDedicatedQrToGallery(
    context: Context,
    source: MusicSource,
    payload: DedicatedQrExportPayload,
): Result<String> = withContext(Dispatchers.IO) {
    runCatching {
        val appContext = context.applicationContext
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val platformTag = if (source == MusicSource.QISHUI) "专属汽水音源" else "专属网易云音源"
        val fileName = "松果SONG_${platformTag}二维码_$stamp.png"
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
                    writeQrPayloadPng(payload, out)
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
                writeQrPayloadPng(payload, out)
            }
            "应用图片目录/松果SONG"
        }
    }
}

private suspend fun shareDedicatedQr(
    context: Context,
    source: MusicSource,
    payload: DedicatedQrExportPayload,
): Result<Unit> = runCatching {
    val shareUri = withContext(Dispatchers.IO) {
        val dir = File(context.applicationContext.cacheDir, "qr_share").apply { mkdirs() }
        val file = File(dir, "${source.name.lowercase(Locale.US)}_dedicated_qr.png")
        FileOutputStream(file).use { out ->
            writeQrPayloadPng(payload, out)
        }
        FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    }
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, shareUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooserTitle = if (source == MusicSource.QISHUI) "分享汽水音乐登录二维码" else "分享网易云登录二维码"
    val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    withContext(Dispatchers.Main) {
        context.startActivity(chooser)
    }
}
