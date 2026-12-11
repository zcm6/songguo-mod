package com.songguomusic.app.data.download

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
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

data class DownloadTransferProgress(
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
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

private const val FNV1A_64_OFFSET_BASIS = -3750763034362895579L // 0xcbf29ce484222325UL
private const val FNV1A_64_PRIME = 1099511628211L              // 0x100000001b3UL
private val MEDIA_STORE_AUDIO_PATH_REGEX = Regex("""^/[^/]+/audio/media/([1-9]\d*)$""")

internal fun fnv1a64(value: String): Long {
    var hash = FNV1A_64_OFFSET_BASIS
    for (byte in value.toByteArray(Charsets.UTF_8)) {
        hash = hash xor (byte.toLong() and 0xffL)
        hash *= FNV1A_64_PRIME
    }
    return hash
}

internal fun stableNonMediaStoreSongId(savedUri: String): Long =
    -(fnv1a64(savedUri) and Long.MAX_VALUE).coerceAtLeast(1L)

internal fun parseConfirmedMediaStoreAudioId(savedUri: String): Long? {
    val schemeSep = savedUri.indexOf("://")
    if (schemeSep <= 0) return null
    val scheme = savedUri.substring(0, schemeSep)
    if (scheme != "content") return null
    val afterScheme = savedUri.substring(schemeSep + 3)
    val pathStart = afterScheme.indexOf('/')
    if (pathStart <= 0) return null
    val authority = afterScheme.substring(0, pathStart)
    if (authority != "media") return null
    val path = afterScheme.substring(pathStart).substringBefore('?').substringBefore('#')
    val match = MEDIA_STORE_AUDIO_PATH_REGEX.matchEntire(path) ?: return null
    return match.groupValues[1].toLongOrNull()?.takeIf { it > 0L }
}

/**
 * Builds a locally playable [Song] from a completed [DownloadTask].
 * Confirmed MediaStore audio URIs retain their positive MediaStore row ID; SAF and legacy file URIs
 * receive a deterministic negative ID derived from [DownloadTask.savedUri] so they never collide
 * with MediaStore IDs or fall back to online provider IDs.
 */
fun DownloadTask.toPlayableLocalSong(): Song? {
    if (status != DownloadTaskStatus.COMPLETED) return null
    val uri = savedUri?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val localId = parseConfirmedMediaStoreAudioId(uri) ?: stableNonMediaStoreSongId(uri)
    return song.withoutAccountPlaybackResolution().copy(
        id = localId,
        source = MusicSource.LOCAL,
        remoteId = "download:$taskId",
        remoteStreamUrl = null,
        localContentUri = uri,
        path = savedDisplayPath.ifBlank { fileName },
        isTrial = false,
        externalPlaybackUri = null,
        remoteHeaders = emptyMap(),
    )
}
