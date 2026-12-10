package com.songguomusic.app.data.download

import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json

internal interface SongDownloadHistory {
    suspend fun read(): List<DownloadTask>
    suspend fun write(tasks: List<DownloadTask>)
}

internal class FileSongDownloadHistory(
    private val file: () -> File,
    private val json: Json,
) : SongDownloadHistory {
    override suspend fun read(): List<DownloadTask> {
        val target = file()
        return if (target.isFile) json.decodeFromString(target.readText()) else emptyList()
    }

    override suspend fun write(tasks: List<DownloadTask>) {
        val target = file()
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeText(json.encodeToString(tasks))
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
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

internal fun Sequence<DownloadTask>.referencedDownloadTrees(): Set<String> = mapNotNull { task ->
    when {
        task.status.isUnfinished -> task.destinationTreeUri
        task.status == DownloadTaskStatus.COMPLETED -> task.destinationTreeUri ?: task.savedUri
            // Older history only recorded the document URI, which embeds the original tree.
            ?.substringBefore("/document/")
            ?.takeIf { it.startsWith("content://") && "/tree/" in it }
        else -> null
    }
}.toSet()
