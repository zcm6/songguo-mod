package com.songguomusic.app.data.download

import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.songguomusic.app.data.download.DownloadTaskStatus.*
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.NeteaseFreeTrialInfo
import com.songguomusic.app.data.remote.NeteasePlaybackData
import com.songguomusic.app.data.remote.NeteasePlaybackResponse
import com.songguomusic.app.data.remote.PlaybackAuthorizationScope
import com.songguomusic.app.data.remote.PlaybackRequestIdentity
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.resolveFullNeteaseDownload
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SongDownloadRepositoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val quality = PlaybackQuality.LOSSLESS
    private val treeA = "content://documents/tree/primary%3AMusic%2FA"
    private val treeB = "content://documents/tree/primary%3AMusic%2FB"
    private val full = NeteasePlaybackData(id = 7, code = 200, url = "https://example.invalid/song.bin", type = "bin", size = 3)

    @Test fun rejectedPlaybackNeverStartsCdnOrStagesAudio() = runBlocking {
        val rejected = listOf(
            NeteasePlaybackResponse(listOf(full.copy(freeTrialInfo = NeteaseFreeTrialInfo(0, 30_000))), 200),
            NeteasePlaybackResponse(listOf(full.copy(url = null)), 200),
            NeteasePlaybackResponse(listOf(full.copy(url = " ")), 200),
            NeteasePlaybackResponse(listOf(full.copy(id = 99)), 200),
            NeteasePlaybackResponse(listOf(full.copy(code = 403)), 200),
            NeteasePlaybackResponse(listOf(full), 403),
        )
        for (reply in rejected) {
            val requests = AtomicInteger()
            val fixture = Fixture(temp.newFolder(), resolve = { song, requested ->
                val data = resolveFullNeteaseDownload(song, requested) { _, _ ->
                    requests.incrementAndGet()
                    reply
                }
                grant(song, data)
            })
            fixture.use {
                assertEquals(1, repo.enqueueDownloads(listOf(song()), quality))
                val failed = withTimeout(5_000) { repo.tasks.first { it.singleOrNull()?.status == FAILED }.single() }
                assertEquals("该歌曲暂无可下载的完整音频（试听片段已拦截）", failed.errorMessage)
                assertTrue(requests.get() > 0)
                assertEquals(0, cdnRequests.get())
                assertEquals(0, cacheAccesses.get())
                assertEquals(0, storage.saveCalls.get())
            }
        }
    }

    @Test fun coldEnqueueRetainsHistoryAndSlowOlderWriteCannotRestoreDeletedRow() = runBlocking {
        val readStarted = CompletableDeferred<Unit>()
        val allowRead = CompletableDeferred<Unit>()
        val firstWrite = CompletableDeferred<List<DownloadTask>>()
        val allowWrite = CompletableDeferred<Unit>()
        val fixture = Fixture(temp.newFolder(), beforeRead = {
            readStarted.complete(Unit)
            allowRead.await()
        }, beforeWrite = {
            if (firstWrite.complete(it)) allowWrite.await()
        })
        fixture.disk.write(listOf(task("keep"), task("remove")))

        fixture.use {
            val enqueue = async(start = CoroutineStart.UNDISPATCHED) { repo.enqueueDownloads(listOf(song()), quality) }
            withTimeout(5_000) { readStarted.await() }
            assertFalse(enqueue.isCompleted)
            assertEquals(0, serviceStarts.get())
            assertTrue(repo.tasks.value.isEmpty())
            allowRead.complete(Unit)
            assertEquals(1, withTimeout(5_000) { enqueue.await() })
            assertTrue(withTimeout(5_000) { firstWrite.await() }.any { it.taskId == "remove" })
            val newId = repo.tasks.value.single { it.taskId != "keep" && it.taskId != "remove" }.taskId
            repo.removeTask("remove")
            assertEquals(listOf("keep", newId), repo.tasks.value.map { it.taskId })
            allowWrite.complete(Unit)
            awaitWrite { it.map(DownloadTask::taskId) == listOf("keep", newId) }
            assertEquals(listOf("keep", newId), disk.read().map(DownloadTask::taskId))
        }
    }

    @Test fun largeMixedHistoryRetainsAllUnfinishedAndUsesStoredDestinationOnResume() = runBlocking {
        val unfinishedStates = listOf(QUEUED, RESOLVING, DOWNLOADING, TAGGING, SAVING, PAUSED)
        val unfinished = List(506) { i ->
            task("pending-$i", unfinishedStates[i % unfinishedStates.size]).copy(
                destinationTreeUri = treeA, destinationLabel = "Folder A", overwriteExisting = true, downloadedBytes = 7,
            )
        }
        val terminals = List(503) { i -> task("terminal-$i", listOf(COMPLETED, FAILED, CANCELLED)[i % 3]) }
        val directory = temp.newFolder()
        val first = Fixture(directory)
        first.disk.write(unfinished.take(1) + terminals + unfinished.drop(1))
        first.use {
            assertEquals(1009, withTimeout(5_000) { repo.tasks.first { it.isNotEmpty() }.size })
            val persisted = awaitWrite { it.size == 1006 }
            assertEquals(terminals.takeLast(500), persisted.filterNot { it.status.isUnfinished })
            assertEquals(unfinished.map { it.taskId }, persisted.filter { it.status.isUnfinished }.map { it.taskId })
            assertTrue(persisted.filter { it.status.isUnfinished }.all {
                it.status == PAUSED && it.downloadedBytes == 0L && it.destinationTreeUri == treeA &&
                    it.destinationLabel == "Folder A" && it.overwriteExisting
            })
        }

        val response = audioClient { byteArrayOf(1, 2, 3).toResponseBody() }
        val restarted = Fixture(directory, calls = response, resolve = { song, _ -> grant(song, full) })
        restarted.settings.setDownloadTree(treeB, "Folder B")
        restarted.use {
            repo.resumeTask("pending-0")
            val saved = withTimeout(5_000) { storage.saved.await() }
            assertEquals(DownloadLocation.CustomTree(treeA, "Folder A") to true, saved)
        }
    }

    @Test fun signedStreamFromPlayingSongNeverEntersHistoryJson() = runBlocking {
        val fixture = Fixture(temp.newFolder())
        val url = "https://example.invalid/short-lived?signature=fixture"
        lateinit var saved: Song
        fixture.use {
            val playing = song().copy(remoteStreamUrl = url, remoteHeaders = mapOf("Cookie" to "fixture"))
            repo.enqueueDownloads(listOf(playing), quality)
            saved = awaitWrite { it.singleOrNull()?.status == RESOLVING }.single().song
        }
        assertNull(saved.remoteStreamUrl)
        assertTrue(saved.remoteHeaders.isEmpty())
        assertFalse(fixture.file.readText().contains(url))
    }

    @Test fun completedRecordRetainsOldTreeAfterDirectorySwitchUntilRemoved() = runBlocking {
        val storage = RecordingStorage(setOf(treeA, treeB))
        val fixture = Fixture(temp.newFolder(), storage = storage)
        fixture.settings.setDownloadTree(treeA, "Folder A")
        fixture.disk.write(listOf(task("legacy").copy(savedUri = "$treeA/document/primary%3AMusic%2FA%2Fsong.flac")))
        fixture.use {
            // Simulate the new setting after the Android directory-picker boundary.
            settings.setDownloadTree(treeB, "Folder B")
            repo.enqueueDownloads(listOf(song()), quality)
            assertEquals(setOf(treeA, treeB), withTimeout(5_000) { storage.grants.receive() })
            repo.removeTask("legacy")
            withTimeout(5_000) {
                while (storage.grants.receive() != setOf(treeB)) continue
            }
        }
    }

    @Test fun pauseAndCancelAbortAnInFlightCdnBodyRead() = runBlocking {
        for (target in listOf(PAUSED, CANCELLED)) {
            val reading = CompletableDeferred<Unit>()
            val client = audioClient { call ->
                val blocked = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        reading.complete(Unit)
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                        while (!call.isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
                        throw IOException(if (call.isCanceled()) "cancelled" else "read timed out")
                    }
                    override fun timeout() = Timeout.NONE
                    override fun close() = Unit
                }.buffer()
                object : ResponseBody() {
                    override fun contentLength() = 3L
                    override fun contentType() = null
                    override fun source() = blocked
                }
            }
            Fixture(temp.newFolder(), calls = client, resolve = { song, _ -> grant(song, full) }).use {
                repo.enqueueDownloads(listOf(song()), quality)
                withTimeout(5_000) { reading.await() }
                val id = repo.tasks.value.single().taskId
                withTimeout(2_000) {
                    if (target == PAUSED) repo.pauseTask(id) else repo.cancelTask(id)
                }
                assertEquals(target, repo.tasks.value.single().status)
                assertEquals(0, storage.saveCalls.get())
            }
        }
    }

    @Test fun safUriSurvivesPlaybackSanitizersAndSessionRoundTrip() = runBlocking {
        val local = song().copy(source = MusicSource.LOCAL, localContentUri = "$treeA/document/song",
            remoteStreamUrl = "https://example.invalid/temporary", remoteHeaders = mapOf("Cookie" to "fixture"))
        val clean = local.withoutResolvedPlaybackQuality()
        assertNull(clean.remoteStreamUrl)
        assertTrue(clean.remoteHeaders.isEmpty())
        val accountClean = local.withoutAccountPlaybackResolution()
        assertEquals(local.localContentUri, accountClean.localContentUri)
        assertTrue(accountClean.remoteHeaders.isEmpty())
        assertEquals(local.localContentUri, Json.decodeFromString<Song>(Json.encodeToString(clean)).localContentUri)
        assertNull(Json.decodeFromString<Song>(Json.encodeToString(song())).localContentUri)

        val sessions = MemoryPreferences()
        val progress = MemoryPreferences()
        PlaybackSessionRepository(sessions, Json, progress).saveQueue(listOf(local), 0, "LOCAL")
        val restored = PlaybackSessionRepository(sessions, Json, progress).session.first()!!.songs.single()
        assertEquals(local.localContentUri, restored.localContentUri)
        assertNull(restored.remoteStreamUrl)
    }

    private fun song() = Song(7, "Fixture", "Artist", "Album", 1, 180_000, null, 0, 1, MusicSource.NETEASE)

    private fun task(id: String, status: DownloadTaskStatus = COMPLETED) = DownloadTask(id, song(), quality, status = status)

    private fun grant(song: Song, data: NeteasePlaybackData): RemoteMusicRepository.DownloadGrant {
        val scope = PlaybackAuthorizationScope(null, null, null, false, null, null)
        return RemoteMusicRepository.DownloadGrant(data, PlaybackRequestIdentity(song, quality, true, scope))
    }

    private fun audioClient(body: (Call) -> ResponseBody) = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body(chain.call())).build()
    }.build()

    private class Fixture(
        directory: File,
        val storage: RecordingStorage = RecordingStorage(),
        beforeRead: suspend () -> Unit = {},
        beforeWrite: suspend (List<DownloadTask>) -> Unit = {},
        calls: Call.Factory = Call.Factory { error("CDN must not be called") },
        resolve: suspend (Song, PlaybackQuality) -> RemoteMusicRepository.DownloadGrant = { _, _ -> awaitCancellation() },
    ) {
        private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val file = File(directory, "history.json")
        val disk = FileSongDownloadHistory({ file }, Json)
        val settings = SettingsRepository(MemoryPreferences())
        private val writes = Channel<List<DownloadTask>>(Channel.UNLIMITED)
        val cdnRequests = AtomicInteger()
        val cacheAccesses = AtomicInteger()
        val serviceStarts = AtomicInteger()
        val repo by lazy {
            SongDownloadRepository(storage, settings, object : SongDownloadHistory {
                override suspend fun read(): List<DownloadTask> {
                    beforeRead()
                    return disk.read()
                }
                override suspend fun write(tasks: List<DownloadTask>) {
                    beforeWrite(tasks)
                    disk.write(tasks)
                    writes.send(tasks)
                }
            }, scope, { serviceStarts.incrementAndGet() }, {
                cacheAccesses.incrementAndGet()
                directory
            }, Call.Factory {
                cdnRequests.incrementAndGet()
                calls.newCall(it)
            }, resolve, { _, _, _ -> }, { null })
        }

        suspend fun use(block: suspend Fixture.() -> Unit) {
            try { block() } finally { scope.coroutineContext.job.cancelAndJoin() }
        }

        suspend fun awaitWrite(matches: (List<DownloadTask>) -> Boolean): List<DownloadTask> = withTimeout(5_000) {
            var tasks = writes.receive()
            while (!matches(tasks)) tasks = writes.receive()
            tasks
        }
    }

    private class RecordingStorage(initialGrants: Set<String> = emptySet()) : DownloadStorage {
        private var persisted = initialGrants
        val grants = Channel<Set<String>>(Channel.UNLIMITED)
        val saveCalls = AtomicInteger()
        val saved = CompletableDeferred<Pair<DownloadLocation, Boolean>>()
        override fun choose(tree: Uri): DownloadLocation.CustomTree = error("Android directory picker unavailable on JVM")
        override fun isUriAccessible(uri: Uri): Boolean = error("Unexpected file probe")
        override fun entries(location: DownloadLocation): Map<String, Uri> = emptyMap()
        override fun releaseUnusedTreePermissions(activeTreeUri: String?, referencedTreeUris: Set<String>) {
            persisted = persisted - unusedDownloadTrees(persisted, activeTreeUri, referencedTreeUris)
            grants.trySend(persisted)
        }
        override suspend fun deleteSaved(uri: Uri, stillOwned: () -> Boolean) = error("Unexpected file deletion")
        override suspend fun save(location: DownloadLocation, fileName: String, source: File, overwrite: Boolean,
            onPublished: (Uri, Uri?) -> Unit): Uri? {
            saveCalls.incrementAndGet()
            saved.complete(location to overwrite)
            return null
        }
    }

    private class MemoryPreferences : DataStore<Preferences> {
        private val lock = Mutex()
        private val values = MutableStateFlow(emptyPreferences())
        override val data = values
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = lock.withLock {
            transform(values.value).also { values.value = it }
        }
    }
}
