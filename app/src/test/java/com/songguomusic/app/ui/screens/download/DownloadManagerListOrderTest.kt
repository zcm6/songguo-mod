package com.songguomusic.app.ui.screens.download

import com.songguomusic.app.data.download.DownloadTask
import com.songguomusic.app.data.download.DownloadTaskStatus
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadManagerListOrderTest {
    private fun task(
        id: String,
        status: DownloadTaskStatus,
        createdAtMs: Long,
        updatedAtMs: Long = createdAtMs,
    ): DownloadTask = DownloadTask(
        taskId = id,
        song = Song(
            id = createdAtMs,
            title = "Song $id",
            artist = "Artist",
            album = "Album",
            albumId = 1L,
            durationMs = 180_000L,
            path = "",
            dateAddedSec = 0L,
            track = 0,
            source = MusicSource.NETEASE,
            remoteId = id,
        ),
        requestedQuality = PlaybackQuality.LOSSLESS,
        status = status,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )

    @Test
    fun activeDownloadOrderStaysStableAcrossUpdatedAtChangesAndStageTransitions() {
        val queued = (1..300).map { i ->
            task("q-$i", DownloadTaskStatus.QUEUED, createdAtMs = 1_000L + i)
        }
        val initial = listOf(
            task("w-3", DownloadTaskStatus.DOWNLOADING, createdAtMs = 300L, updatedAtMs = 9_000L),
            task("w-1", DownloadTaskStatus.RESOLVING, createdAtMs = 100L, updatedAtMs = 1_000L),
            task("w-2", DownloadTaskStatus.DOWNLOADING, createdAtMs = 200L, updatedAtMs = 5_000L),
            task("p-1", DownloadTaskStatus.PAUSED, createdAtMs = 50L, updatedAtMs = 8_000L),
            task("f-1", DownloadTaskStatus.FAILED, createdAtMs = 10L, updatedAtMs = 9_500L),
            task("c-1", DownloadTaskStatus.COMPLETED, createdAtMs = 5L, updatedAtMs = 10_000L),
        ) + queued

        val firstOrder = sortActiveDownloadTasks(initial).map(DownloadTask::taskId)

        // Simulate concurrent tasks advancing stages and updatedAtMs changing rapidly in reverse order.
        val mutated = initial.map { item ->
            when (item.taskId) {
                "w-1" -> item.copy(status = DownloadTaskStatus.TAGGING, updatedAtMs = 20_000L)
                "w-2" -> item.copy(status = DownloadTaskStatus.SAVING, updatedAtMs = 12_000L)
                "w-3" -> item.copy(status = DownloadTaskStatus.DOWNLOADING, updatedAtMs = 30_000L)
                else -> item
            }
        }
        val secondOrder = sortActiveDownloadTasks(mutated).map(DownloadTask::taskId)

        assertEquals(listOf("w-1", "w-2", "w-3"), firstOrder.take(3))
        assertEquals(firstOrder, secondOrder)
        assertEquals(305, firstOrder.size)
        assertEquals("p-1", firstOrder[303])
        assertEquals("f-1", firstOrder[304])
    }

    @Test
    fun completedDownloadsSortByUpdatedAtDescending() {
        val tasks = listOf(
            task("c-old", DownloadTaskStatus.COMPLETED, createdAtMs = 100L, updatedAtMs = 1_000L),
            task("c-new", DownloadTaskStatus.COMPLETED, createdAtMs = 200L, updatedAtMs = 3_000L),
            task("c-mid", DownloadTaskStatus.COMPLETED, createdAtMs = 300L, updatedAtMs = 2_000L),
            task("active", DownloadTaskStatus.DOWNLOADING, createdAtMs = 400L, updatedAtMs = 9_000L),
        )

        assertEquals(
            listOf("c-new", "c-mid", "c-old"),
            sortCompletedDownloadTasks(tasks).map(DownloadTask::taskId),
        )
    }
}
