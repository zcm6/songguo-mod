package com.songguomusic.app.update

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class UpdateUiState(
    val checking: Boolean = false,
    val status: String = "",
    val release: UpdateManifest? = null,
    val installBlockReason: String? = null,
    val dialogVisible: Boolean = false,
    val progress: Int? = null,
    val readyToInstall: Boolean = false,
    val preparingInstall: Boolean = false,
    val error: String? = null,
    val backupReason: UpdateFallbackReason? = null,
)

@HiltViewModel
class UpdateViewModel @Inject constructor(private val repository: AppUpdateRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(UpdateUiState())
    val state = mutableState.asStateFlow()
    private var automaticAttempted = false
    private var revealAutomaticUpdate = false
    private var downloadJob: Job? = null
    private var downloaded: File? = null

    fun check(manual: Boolean) {
        val current = mutableState.value
        if (current.checking) {
            if (manual) {
                // Manual presentation adopts the existing request and owns its dismissal.
                revealAutomaticUpdate = false
                mutableState.update { it.copy(dialogVisible = true) }
            }
            return
        }
        if (downloadJob?.isCompleted == false || current.readyToInstall || current.preparingInstall) {
            if (manual) mutableState.update { it.copy(dialogVisible = true) }
            return
        }
        if (!manual) {
            if (automaticAttempted || current.dialogVisible) return
            automaticAttempted = true
        }
        revealAutomaticUpdate = !manual
        mutableState.update {
            it.copy(checking = true, dialogVisible = manual, status = "正在检查 GitHub 更新…",
                release = null, installBlockReason = null, error = null, backupReason = null)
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
                val message = if (reason != null) "GitHub 检查失败，可使用备用下载" else error.userMessage()
                finishCheck(message, failed = true, backupReason = reason)
                return@launch
            }
            when (result) {
                UpdateCheckResult.CoexistenceBuild -> finishCheck(COEXISTENCE_UPDATE_NOTICE)
                UpdateCheckResult.Throttled -> finishCheck("本次未发起 GitHub 检查，请重试", failed = true)
                UpdateCheckResult.NotPublished -> finishCheck("GitHub 暂无更新清单，可使用备用下载",
                    failed = true, backupReason = UpdateFallbackPolicy.checkResult(result))
                UpdateCheckResult.UpToDate -> finishCheck("当前已是最新版本")
                is UpdateCheckResult.Available -> mutableState.update {
                    val show = it.dialogVisible || (revealAutomaticUpdate && result.installBlockReason == null)
                    it.copy(checking = false, status = if (show) "发现新版本 ${result.release.versionName}" else "",
                        release = result.release, installBlockReason = result.installBlockReason, dialogVisible = show)
                }
            }
        }
    }

    private fun finishCheck(message: String, failed: Boolean = false, backupReason: UpdateFallbackReason? = null) {
        mutableState.update { current ->
            current.copy(checking = false, status = if (current.dialogVisible) message else "",
                error = if (failed && current.dialogVisible) message else null, backupReason = backupReason)
        }
    }

    fun download() {
        val current = mutableState.value
        val release = current.release ?: return
        if (current.installBlockReason != null || downloadJob?.isCompleted == false) return
        mutableState.update {
            it.copy(progress = 0, error = null, readyToInstall = false, backupReason = null)
        }
        downloadJob = viewModelScope.launch {
            try {
                downloaded = repository.download(release) { progress -> mutableState.update { it.copy(progress = progress) } }
                mutableState.update { it.copy(progress = null, readyToInstall = true) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                ensureActive()
                mutableState.update {
                    it.copy(progress = null, error = error.userMessage(),
                        backupReason = UpdateFallbackPolicy.downloadFailure(error))
                }
            }
        }
    }

    fun dismiss() {
        revealAutomaticUpdate = false
        mutableState.update { it.copy(dialogVisible = false) }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        repository.cancelDownload()
        mutableState.update {
            it.copy(progress = null, error = "下载已取消，可重新下载", backupReason = null)
        }
    }

    fun install(onIntent: (Intent) -> Unit) {
        val release = mutableState.value.release ?: return
        val file = downloaded ?: return
        if (mutableState.value.preparingInstall) return
        mutableState.update { it.copy(preparingInstall = true, error = null, backupReason = null) }
        viewModelScope.launch {
            try { onIntent(repository.installIntent(file, release)) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { mutableState.update { it.copy(error = error.userMessage()) } }
            finally { mutableState.update { it.copy(preparingInstall = false) } }
        }
    }

    fun installationPermissionNeeded() { mutableState.update { it.copy(error = "请允许安装应用；返回后再次点击“安装更新”。") } }

    fun installationSettingsUnavailable() { mutableState.update { it.copy(error = "请在系统设置中允许松果SONG安装应用，然后重试。") } }

    override fun onCleared() { repository.cancelDownload(); super.onCleared() }

    private fun Exception.userMessage(): String = when (this) {
        is UpdateNetworkException -> "GitHub 连接失败，可重试或使用备用下载"
        is javax.net.ssl.SSLException -> "更新连接安全校验失败，已停止。请检查设备时间与网络后重试"
        is IllegalArgumentException, is IllegalStateException -> message ?: "更新信息校验失败，请稍后重试"
        is IOException -> "网络或文件读取失败，请检查网络与剩余空间后重试"
        else -> "暂时无法完成更新，请稍后重试"
    }
}
