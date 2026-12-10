package com.songguomusic.app.data.download

import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.PlaybackQuality
import kotlinx.serialization.Serializable

@Serializable
enum class DownloadTaskStatus {
    QUEUED, RESOLVING, DOWNLOADING, TAGGING, SAVING,
    COMPLETED, PAUSED, FAILED, CANCELLED,
}

enum class DownloadConflictAction {
    OVERWRITE, SKIP,
}

sealed interface DownloadLocation {
    val displayPath: String
    data class DefaultMediaStore(
        val relativePath: String = "Music/松果SONG",
    ) : DownloadLocation {
        override val displayPath: String get() = relativePath
    }
    data class CustomTree(
        val treeUri: String,
        val label: String,
    ) : DownloadLocation {
        override val displayPath: String get() = label
    }
}

@Serializable
data class DownloadTask(
    val taskId: String,
    val song: Song,
    val requestedQuality: PlaybackQuality,
    val resolvedQuality: PlaybackQuality? = null,
    val status: DownloadTaskStatus = DownloadTaskStatus.QUEUED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val fileName: String = "",
    val savedUri: String? = null,
    val savedDisplayPath: String = "",
    val errorMessage: String? = null,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val destinationTreeUri: String? = null,
    val destinationLabel: String = "",
    val overwriteExisting: Boolean = false,
)

internal val DownloadTaskStatus.isUnfinished: Boolean
    get() = this != DownloadTaskStatus.COMPLETED && this != DownloadTaskStatus.FAILED &&
        this != DownloadTaskStatus.CANCELLED

internal val DownloadTask.destinationLocation: DownloadLocation
    get() = destinationTreeUri?.let { DownloadLocation.CustomTree(it, destinationLabel) }
        ?: DownloadLocation.DefaultMediaStore()

data class DownloadConflictPreview(
    val totalCount: Int,
    val conflictCount: Int,
    val sampleConflictNames: List<String>,
) {
    val hasConflicts: Boolean get() = conflictCount > 0
}

data class DownloadActiveSummary(
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val completedInBatch: Int = 0,
    val currentTitle: String = "",
    val progressPercent: Int = 0,
)
