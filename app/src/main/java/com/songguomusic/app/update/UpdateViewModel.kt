package com.songguomusic.app.update

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UpdateUiState(
    val checking: Boolean = false,
    val hasCheckedOnce: Boolean = false,
    val status: String = "",
    val release: UpdateManifest? = null,
    val fullReleaseNotes: String? = null,
    val loadingFullNotes: Boolean = false,
    val installBlockReason: String? = null,
    val dialogVisible: Boolean = false,
    val notesDialogVisible: Boolean = false,
    val progress: Int? = null,
    val readyToInstall: Boolean = false,
    val preparingInstall: Boolean = false,
    val error: String? = null,
    val backupReason: UpdateFallbackReason? = null,
) {
    val effectiveReleaseNotes: String
        get() = fullReleaseNotes?.takeIf { it.isNotBlank() } ?: release?.releaseNotes.orEmpty()
}

@HiltViewModel
class UpdateViewModel : ViewModel {
    private val repository: UpdateGateway

    @Inject
    constructor(repository: AppUpdateRepository) : super() {
        this.repository = repository
    }

    internal constructor(gateway: UpdateGateway, scope: CoroutineScope) : super(scope) {
        repository = gateway
    }

    private val mutableState = MutableStateFlow(UpdateUiState())
    val state = mutableState.asStateFlow()
    private var automaticAttempted = false
    private var revealAutomaticUpdate = false
    private val downloadGeneration = AtomicLong()
    private var manualCheckRequested = false
    private var downloadJob: Job? = null
    private var notesJob: Job? = null
    private var downloaded: File? = null

    fun check(manual: Boolean, showDialog: Boolean = false) {
        val current = mutableState.value
        if (current.checking) {
            if (manual) {
                manualCheckRequested = true
                if (showDialog) {
                    revealAutomaticUpdate = false
                    mutableState.update { it.copy(dialogVisible = true) }
                }
            }
            return
        }
        if (downloadJob?.isCompleted == false || current.preparingInstall) {
            if (manual && showDialog) mutableState.update { it.copy(dialogVisible = true) }
            return
        }
        if (!manual) {
            if (automaticAttempted || current.dialogVisible) return
            automaticAttempted = true
        }
        manualCheckRequested = false
        revealAutomaticUpdate = !manual
        val openDialog = manual && showDialog
        mutableState.update {
            it.copy(
                checking = true,
                dialogVisible = openDialog || it.dialogVisible,
                status = if (manual) "正在检查 GitHub 更新…" else it.status,
                error = null,
                backupReason = null,
            )
        }
        viewModelScope.launch {
            val result = try {
                repository.check(manual)
            } catch (cancelled: CancellationException) {
                mutableState.update { it.copy(checking = false) }
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                val reason = UpdateFallbackPolicy.checkFailure(error)
                val message = if (reason != null) "GitHub 检查失败，可使用蓝奏云下载" else error.userMessage()
                finishCheck(message, manual = manual || manualCheckRequested, backupReason = reason)
                return@launch
            }
            when (result) {
                UpdateCheckResult.Throttled -> {
                    if (!manual && manualCheckRequested) {
                        manualCheckRequested = false
                        mutableState.update { it.copy(checking = false) }
                        check(manual = true, showDialog = mutableState.value.dialogVisible)
                        return@launch
                    }
                    manualCheckRequested = false
                    finishCheck("本次未发起 GitHub 检查，请重试", manual = manual)
                }
                UpdateCheckResult.NotPublished,
                UpdateCheckResult.UpToDate -> {
                    downloaded = null
                    notesJob?.cancel()
                    mutableState.update { cur ->
                        UpdateUiState(
                            hasCheckedOnce = true,
                            dialogVisible = cur.dialogVisible,
                            status = "当前已是最新版本",
                        )
                    }
                }
                is UpdateCheckResult.Available -> {
                    val cachedApk = try {
                        if (result.installBlockReason == null) repository.verifiedDownloadOrNull(result.release) else null
                    } catch (cancelled: CancellationException) {
                        mutableState.update { it.copy(checking = false) }
                        throw cancelled
                    } catch (_: Exception) {
                        // An unreadable local cache must not prevent a new download.
                        null
                    }
                    ensureActive()
                    downloaded = cachedApk
                    val sameVersion = mutableState.value.release?.versionName == result.release.versionName
                    val keptNotes = if (sameVersion) mutableState.value.fullReleaseNotes else null
                    mutableState.update { cur ->
                        val show = cur.dialogVisible || (revealAutomaticUpdate && result.installBlockReason == null)
                        cur.copy(
                            checking = false,
                            hasCheckedOnce = true,
                            status = "发现新版本 v${result.release.versionName}",
                            release = result.release,
                            fullReleaseNotes = keptNotes,
                            loadingFullNotes = false,
                            notesDialogVisible = sameVersion && cur.notesDialogVisible,
                            installBlockReason = result.installBlockReason,
                            readyToInstall = cachedApk != null,
                            dialogVisible = show,
                            error = null,
                            backupReason = null,
                        )
                    }
                    if (keptNotes == null) fetchFullNotesInBackground(result.release.versionName)
                }
            }
        }
    }

    private fun fetchFullNotesInBackground(versionName: String) {
        notesJob?.cancel()
        notesJob = viewModelScope.launch {
            mutableState.update { it.copy(loadingFullNotes = true) }
            try {
                val body = repository.fetchReleaseNotesBody(versionName)
                ensureActive()
                mutableState.update { cur ->
                    if (cur.release?.versionName == versionName) {
                        cur.copy(fullReleaseNotes = body ?: cur.fullReleaseNotes, loadingFullNotes = false)
                    } else cur
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                ensureActive()
                mutableState.update { it.copy(loadingFullNotes = false) }
            }
        }
    }

    private fun finishCheck(
        message: String,
        manual: Boolean,
        backupReason: UpdateFallbackReason? = null,
    ) {
        mutableState.update { current ->
            val visible = manual || current.dialogVisible
            current.copy(
                checking = false,
                hasCheckedOnce = manual || current.hasCheckedOnce,
                status = if (visible) message else current.status,
                error = if (visible) message else null,
                backupReason = backupReason,
            )
        }
    }

    fun openNotesDialog() {
        val release = mutableState.value.release ?: return
        mutableState.update { it.copy(notesDialogVisible = true) }
        if (mutableState.value.fullReleaseNotes == null && !mutableState.value.loadingFullNotes) {
            fetchFullNotesInBackground(release.versionName)
        }
    }

    fun dismissNotesDialog() {
        mutableState.update { it.copy(notesDialogVisible = false) }
    }

    fun download() {
        val current = mutableState.value
        val release = current.release ?: return
        if (current.checking || current.installBlockReason != null || current.preparingInstall || downloadJob != null) return
        val generation = downloadGeneration.incrementAndGet()
        downloaded = null
        mutableState.update {
            it.copy(
                progress = 0,
                status = "正在下载 0%",
                error = null,
                readyToInstall = false,
                backupReason = null,
            )
        }
        // Register the job before Main.immediate can run it to completion.
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val file = repository.download(release) { progress ->
                    if (downloadGeneration.get() == generation) {
                        mutableState.update { state ->
                            if (downloadGeneration.get() == generation && state.progress != null) {
                                state.copy(
                                    progress = progress,
                                    status = if (progress >= 100) "正在校验安装包…" else "正在下载 $progress%",
                                )
                            } else state
                        }
                    }
                }
                ensureActive()
                if (downloadGeneration.get() != generation) return@launch
                downloaded = file
                mutableState.update {
                    it.copy(
                        progress = null,
                        readyToInstall = true,
                        status = "v${release.versionName} 下载完成，点击安装",
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                ensureActive()
                if (downloadGeneration.get() != generation) return@launch
                val msg = error.userMessage()
                mutableState.update {
                    it.copy(
                        progress = null,
                        status = msg,
                        error = msg,
                        backupReason = UpdateFallbackPolicy.downloadFailure(error),
                    )
                }
            } finally {
                if (downloadGeneration.get() == generation) {
                    downloadJob = null
                    mutableState.update { if (it.progress != null) it.copy(progress = null) else it }
                }
            }
        }
        downloadJob = job
        job.start()
    }

    fun dismiss() {
        revealAutomaticUpdate = false
        mutableState.update { it.copy(dialogVisible = false) }
    }

    fun cancelDownload() {
        downloadGeneration.incrementAndGet()
        downloadJob?.cancel()
        downloadJob = null
        repository.cancelDownload()
        val version = mutableState.value.release?.versionName
        mutableState.update {
            it.copy(
                progress = null,
                status = if (version != null) "已取消下载，可重新下载 v$version" else "下载已取消，可重新下载",
                error = "下载已取消，可重新下载",
                backupReason = null,
            )
        }
    }

    fun install(onIntent: (Intent) -> Unit) {
        val current = mutableState.value
        if (current.checking || current.installBlockReason != null || current.preparingInstall || downloadJob != null) return
        val release = current.release ?: return
        val file = downloaded
        if (file == null) {
            mutableState.update {
                val message = "安装包已失效，请重新下载"
                it.copy(readyToInstall = false, status = message, error = message, backupReason = null)
            }
            return
        }
        mutableState.update { it.copy(preparingInstall = true, status = "正在校验安装包…", error = null, backupReason = null) }
        viewModelScope.launch {
            try {
                val intent = try {
                    repository.installIntent(file, release)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    downloaded = null
                    mutableState.update {
                        it.copy(readyToInstall = false, error = error.userMessage(), backupReason = null)
                    }
                    return@launch
                }
                try {
                    onIntent(intent)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    mutableState.update { it.copy(error = "无法打开系统安装程序，请稍后重试。") }
                }
            } finally {
                mutableState.update { cur ->
                    cur.copy(
                        preparingInstall = false,
                        status = if (cur.error != null) cur.error
                            else if (cur.readyToInstall) "v${release.versionName} 下载完成，点击安装"
                            else cur.status,
                    )
                }
            }
        }
    }

    fun installationPermissionNeeded() {
        mutableState.update {
            it.copy(
                status = "请允许安装应用，返回后再次点击安装",
                error = "请允许安装应用；返回后再次点击安装。",
            )
        }
    }

    fun installationSettingsUnavailable() {
        mutableState.update {
            it.copy(
                status = "请在系统设置中允许安装应用",
                error = "请在系统设置中允许松果SONG 专属版安装应用，然后重试。",
            )
        }
    }

    override fun onCleared() {
        downloadGeneration.incrementAndGet()
        notesJob?.cancel()
        repository.cancelDownload()
        super.onCleared()
    }

    private fun Exception.userMessage(): String = when (this) {
        is UpdateNetworkException -> "GitHub 连接失败，可重试或使用蓝奏云下载"
        is javax.net.ssl.SSLException -> "更新连接安全校验失败，已停止。请检查设备时间与网络后重试"
        is IllegalArgumentException, is IllegalStateException -> message ?: "更新信息校验失败，请稍后重试"
        is IOException -> "网络或文件读取失败，请检查网络与剩余空间后重试"
        else -> "暂时无法完成更新，请稍后重试"
    }
}
