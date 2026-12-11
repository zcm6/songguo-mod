package com.songguomusic.app.data.download

import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json

internal sealed interface HistoryLoadResult {
    data object Missing : HistoryLoadResult
    data class Loaded(val tasks: List<DownloadTask>) : HistoryLoadResult
    data class Failed(val cause: Throwable) : HistoryLoadResult
}

internal interface SongDownloadHistory {
    suspend fun read(): HistoryLoadResult
    suspend fun write(tasks: List<DownloadTask>)
    suspend fun backupUnreadable(): File? = null
}

internal class FileSongDownloadHistory(
    private val file: () -> File,
    private val json: Json,
) : SongDownloadHistory {
    override suspend fun read(): HistoryLoadResult {
        val target = file()
        if (!target.exists()) return HistoryLoadResult.Missing
        return try {
            if (!target.isFile) {
                HistoryLoadResult.Failed(IOException("Download history path is not a regular file: ${target.name}"))
            } else {
                HistoryLoadResult.Loaded(json.decodeFromString(target.readText()))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Throwable) {
            HistoryLoadResult.Failed(cause)
        }
    }

    override suspend fun write(tasks: List<DownloadTask>) {
        val target = file()
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeText(json.encodeToString(tasks))
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    override suspend fun backupUnreadable(): File? {
        val target = file()
        if (!target.isFile) return null
        return runCatching {
            val backup = File(target.parentFile, "${target.name}.corrupt-${System.currentTimeMillis()}")
            Files.copy(target.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            backup
        }.getOrNull()
    }
}

internal fun List<DownloadTask>.historySnapshot(): List<DownloadTask> {
    var terminalToSkip = (count { !it.status.isUnfinished } - 500).coerceAtLeast(0)
    return filter { task ->
        when {
            task.status.isUnfinished -> true
            terminalToSkip == 0 -> true
            else -> {
                terminalToSkip--
                false
            }
        }
    }
}

internal fun DownloadTask.withoutTransientPlayback(): DownloadTask =
    copy(song = song.withoutAccountPlaybackResolution().copy(isTrial = song.isTrial))

internal fun extractSafTreeUri(rawUri: String?): String? {
    val uri = rawUri?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (!uri.startsWith("content://") || "/tree/" !in uri) return null
    return uri.substringBefore("/document/").substringBefore('?').substringBefore('#')
}

internal fun Sequence<DownloadTask>.referencedDownloadTrees(): Set<String> = flatMap { task ->
    sequenceOf(
        task.destinationTreeUri?.takeIf(String::isNotBlank),
        extractSafTreeUri(task.savedUri),
    ).filterNotNull()
}.toSet()
