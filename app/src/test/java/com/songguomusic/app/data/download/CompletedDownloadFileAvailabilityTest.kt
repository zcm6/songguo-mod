package com.songguomusic.app.data.download

import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletedDownloadFileAvailabilityTest {
    @Test
    fun refreshProbesOnlyCompletedTasksWithUris() = runBlocking {
        val tasks = MutableStateFlow(listOf(
            task("overwritten"),
            task("blank", "  "),
            task("deleted", "file:///music/deleted.mp3"),
            task("playable", "content://media/external/audio/media/1"),
            task("failed", "content://documents/tree/downloads/document/failed").copy(status = DownloadTaskStatus.FAILED),
        ))
        val probed = ConcurrentHashMap.newKeySet<String>()
        val availability = CompletedDownloadFileAvailability(tasks, this) { uri ->
            probed += uri
            uri.startsWith("content://media/")
        }

        availability.refresh()

        assertEquals(setOf("overwritten", "blank", "deleted"), availability.missingFileTaskIds.value)
        assertEquals(setOf("file:///music/deleted.mp3", "content://media/external/audio/media/1"), probed)
    }

    @Test
    fun refreshClearsMissingIdWhenAccessReturns() = runBlocking {
        val tasks = MutableStateFlow(listOf(task("saf", "content://documents/tree/downloads/document/song")))
        var canRead = false
        val availability = CompletedDownloadFileAvailability(tasks, this) { canRead }

        availability.refresh()
        assertEquals(setOf("saf"), availability.missingFileTaskIds.value)

        canRead = true
        availability.refresh()
        assertTrue(availability.missingFileTaskIds.value.isEmpty())
    }

    @Test
    fun overwriteAndRemovalWinWhileProbesAreRunningInParallel() = runBlocking {
        val reusedUri = "file:///music/song.mp3"
        val overwritten = task("old", reusedUri)
        val removed = task("removed", "file:///music/removed.mp3")
        val tasks = MutableStateFlow(listOf(overwritten, removed))
        val bothStarted = CompletableDeferred<Unit>()
        val probesStarted = CountDownLatch(2)
        val releaseProbes = CountDownLatch(1)
        val availability = CompletedDownloadFileAvailability(tasks, this) {
            probesStarted.countDown()
            if (probesStarted.count == 0L) bothStarted.complete(Unit)
            check(releaseProbes.await(5, TimeUnit.SECONDS)) { "Timed out waiting to release probes" }
            false
        }

        val refresh = launch { availability.refresh() }
        try {
            withTimeout(5_000) { bothStarted.await() }
            availability.updateCompletedTasks {
                tasks.value = listOf(overwritten.copy(savedUri = null), task("replacement", reusedUri))
            }
            assertEquals(setOf("old"), availability.missingFileTaskIds.value)
        } finally {
            releaseProbes.countDown()
        }
        refresh.join()
        assertEquals(setOf("old"), availability.missingFileTaskIds.value)

        availability.updateCompletedTasks { tasks.value = emptyList() }
        assertTrue(availability.missingFileTaskIds.value.isEmpty())
    }

    @Test
    fun concurrentRefreshesShareOnePendingProbeRound() = runBlocking {
        val tasks = MutableStateFlow(listOf(task("saf", "content://documents/tree/downloads/document/song")))
        val started = CompletableDeferred<Unit>()
        val releaseFirst = CountDownLatch(1)
        val rounds = AtomicInteger()
        val availability = CompletedDownloadFileAvailability(tasks, this) {
            if (rounds.incrementAndGet() == 1) {
                started.complete(Unit)
                check(releaseFirst.await(5, TimeUnit.SECONDS))
            }
            true
        }

        val first = launch { availability.refresh() }
        val requests = try {
            withTimeout(5_000) { started.await() }
            List(25) { launch(start = CoroutineStart.UNDISPATCHED) { availability.refresh() } }
        } finally {
            releaseFirst.countDown()
        }
        first.join()
        requests.forEach { it.join() }
        assertEquals(2, rounds.get())
    }

    private fun task(id: String, uri: String? = null) = DownloadTask(
        taskId = id,
        song = Song(
            id = 1,
            title = id,
            artist = "",
            album = "",
            albumId = 0,
            durationMs = 0,
            path = null,
            dateAddedSec = 0,
            track = 0,
        ),
        requestedQuality = PlaybackQuality.LOSSLESS,
        status = DownloadTaskStatus.COMPLETED,
        savedUri = uri,
    )
}
