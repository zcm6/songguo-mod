package com.songguomusic.app.ui.screens.download

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.download.DownloadActiveSummary
import com.songguomusic.app.data.download.DownloadLocation
import com.songguomusic.app.data.download.DownloadTask
import com.songguomusic.app.data.download.DownloadTaskStatus
import com.songguomusic.app.data.download.DownloadTransferProgress
import com.songguomusic.app.data.download.SongDownloadRepository
import com.songguomusic.app.data.download.toPlayableLocalSong
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@androidx.annotation.OptIn(UnstableApi::class)
@HiltViewModel
class DownloadManagerViewModel @Inject constructor(
    private val downloadRepository: SongDownloadRepository,
    private val playerController: PlayerController,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val tasks: StateFlow<List<DownloadTask>> = downloadRepository.tasks
    val transferProgress: StateFlow<Map<String, DownloadTransferProgress>> = downloadRepository.transferProgress
    val missingFileTaskIds: StateFlow<Set<String>> = downloadRepository.missingFileTaskIds
    val activeSummary: StateFlow<DownloadActiveSummary> = downloadRepository.activeSummary
    val location: StateFlow<DownloadLocation> = downloadRepository.location

    fun refreshFileAvailability() {
        viewModelScope.launch { downloadRepository.refreshCompletedFileAvailability() }
    }

    fun pauseTask(taskId: String) {
        viewModelScope.launch { downloadRepository.pauseTask(taskId) }
    }

    fun resumeTask(taskId: String) {
        viewModelScope.launch { downloadRepository.resumeTask(taskId) }
    }

    fun cancelTask(taskId: String) {
        viewModelScope.launch { downloadRepository.cancelTask(taskId) }
    }

    fun retryTask(taskId: String) {
        viewModelScope.launch { downloadRepository.retryTask(taskId) }
    }

    fun pauseAll() {
        viewModelScope.launch { downloadRepository.pauseAll() }
    }

    fun resumeAll() {
        viewModelScope.launch { downloadRepository.resumeAll() }
    }

    fun retryAllFailed() {
        viewModelScope.launch { downloadRepository.retryAllFailed() }
    }

    fun removeTask(taskId: String, deleteLocalFile: Boolean) {
        viewModelScope.launch {
            try {
                downloadRepository.removeTask(taskId, deleteLocalFile = deleteLocalFile)
                AppNoticeCenter.post(if (deleteLocalFile) "已删除记录与本地文件" else "已移出下载列表")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post(
                    if (deleteLocalFile) "删除本地文件失败，可能已被移动或缺少权限" else "移除记录失败",
                    failure = true,
                )
            }
        }
    }

    fun clearCompleted() {
        viewModelScope.launch {
            downloadRepository.clearCompleted()
            AppNoticeCenter.post("已清空已完成记录")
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

    fun playCompletedTask(task: DownloadTask, onStarted: () -> Unit) {
        val rawUri = task.savedUri?.takeIf(String::isNotBlank)
        if (rawUri == null || task.taskId in missingFileTaskIds.value) {
            refreshFileAvailability()
            return
        }
        viewModelScope.launch {
            val readable = withContext(Dispatchers.IO) { isUriReadable(Uri.parse(rawUri)) }
            if (!readable) {
                downloadRepository.refreshCompletedFileAvailability()
                return@launch
            }
            val missingIds = missingFileTaskIds.value
            val completedTasks = tasks.value
                .filter {
                    it.status == DownloadTaskStatus.COMPLETED &&
                        !it.savedUri.isNullOrBlank() &&
                        it.taskId !in missingIds
                }
                .sortedByDescending { it.updatedAtMs }
            val playableQueue = completedTasks.mapNotNull(DownloadTask::toPlayableLocalSong)
            val startIndex = playableQueue.indexOfFirst { it.remoteId == "download:${task.taskId}" }
            if (startIndex >= 0) {
                playerController.playQueue(
                    songs = playableQueue,
                    startIndex = startIndex,
                    source = "已下载歌曲",
                )
                onStarted()
            } else {
                val single = task.toPlayableLocalSong() ?: return@launch
                playerController.playQueue(
                    songs = listOf(single),
                    startIndex = 0,
                    source = "已下载歌曲",
                )
                onStarted()
            }
        }
    }

    private fun isUriReadable(uri: Uri): Boolean = runCatching {
        if (uri.scheme == "file") {
            val path = uri.path ?: return@runCatching false
            File(path).isFile
        } else {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } == true
        }
    }.getOrDefault(false)
}
