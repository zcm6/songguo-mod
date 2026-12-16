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
import com.songguomusic.app.data.remote.downloadMedia
import com.songguomusic.app.data.remote.resolveFullNeteaseDownload
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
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

    @Test fun downloadMatchesTheServiceIdAndRejectsInvalidOrMismatchedRemoteIds() = runBlocking {
        val remote = song().copy(id = 99, remoteId = full.id.toString())
        val resolved = resolveFullNeteaseDownload(remote, quality) { _, _ ->
            NeteasePlaybackResponse(listOf(full), 200)
        }
        assertEquals(full, resolved)
        val mismatched = runCatching {
            resolveFullNeteaseDownload(remote, quality) { _, _ ->
                NeteasePlaybackResponse(listOf(full.copy(id = remote.id)), 200)
            }
        }
        assertTrue(mismatched.exceptionOrNull() is IllegalStateException)
        for (badId in listOf("0", "-1", "not-a-number")) {
            val invalid = runCatching {
                resolveFullNeteaseDownload(song().copy(remoteId = badId), quality) { _, _ ->
                    throw AssertionError("Invalid service ID reached the playback endpoint")
                }
            }
            assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)
        }
    }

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
            val persisted = (disk.read() as HistoryLoadResult.Loaded).tasks
            assertEquals(listOf("keep", newId), persisted.map(DownloadTask::taskId))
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

    @Test fun unreadableInitialHistoryIsBackedUpAndNeverOverwritten() = runBlocking {
        val dir = temp.newFolder()
        val seed = Fixture(dir)
        val original = listOf(task("precious-1"), task("precious-2"))
        seed.disk.write(original)
        val originalJson = seed.file.readText()

        val broken = Fixture(dir, readOverride = { HistoryLoadResult.Failed(IOException("transient decode error")) })
        broken.use {
            repo.enqueueDownloads(listOf(song()), quality)
            settings.setDownloadTree(treeB, "Folder B")
            assertTrue(repo.isHistoryWriteBlocked)
            assertEquals(originalJson, file.readText())
            assertTrue(dir.listFiles()?.any { it.name.startsWith("history.json.corrupt-") } == true)
        }
        assertEquals(originalJson, seed.file.readText())
    }

    @Test fun failedRetryableTaskAndPlaybackQueueRetainOldSafTreeGrant() = runBlocking {
        val playbackUris = MutableStateFlow<List<String>>(emptyList())
        val storage = RecordingStorage(setOf(treeA, treeB))
        val fixture = Fixture(
            directory = temp.newFolder(),
            storage = storage,
            referencedPlaybackUris = { playbackUris.value },
        )
        fixture.settings.setDownloadTree(treeA, "Folder A")
        fixture.disk.write(listOf(
            task("failed-a", FAILED).copy(destinationTreeUri = treeA, destinationLabel = "Folder A"),
            task("played-a", COMPLETED).copy(savedUri = "$treeA/document/primary%3AMusic%2FA%2Fplayed.flac"),
        ))
        playbackUris.value = listOf("$treeA/document/primary%3AMusic%2FA%2Fplayed.flac")

        fixture.use {
            settings.setDownloadTree(treeB, "Folder B")
            repo.enqueueDownloads(listOf(song()), quality)
            assertEquals(setOf(treeA, treeB), withTimeout(5_000) { storage.grants.receive() })

            // Removing completed history still keeps treeA because both failed-a and playback queue reference it.
            repo.clearCompleted()
            assertEquals(setOf(treeA, treeB), withTimeout(5_000) { storage.grants.receive() })

            // Removing failed-a STILL keeps treeA because the persisted playback queue still references it.
            repo.removeTask("failed-a")
            assertEquals(setOf(treeA, treeB), withTimeout(5_000) { storage.grants.receive() })

            // Once playback queue drops treeA too, the next save releases treeA.
            playbackUris.value = emptyList()
            repo.enqueueDownloads(listOf(song().copy(id = 8)), quality)
            withTimeout(5_000) {
                while (storage.grants.receive() != setOf(treeB)) continue
            }
        }
    }

    @Test fun overwriteRecoveryRestoresOriginalFileAfterMidCommitCrash() {
        val dir = temp.newFolder()
        val journal = OverwriteRecoveryJournal({ File(dir, "overwrite.json") }, Json)
        val entry = OverwriteJournalEntry(
            id = "op-1",
            targetName = "歌名 - 歌手.flac",
            originalName = "歌名 - 歌手.flac",
            backupName = "song-backup-1.flac",
            stageName = "song-stage-1.flac",
            stageUri = "content://tree/stage-1",
            backupUri = "content://tree/backup-1",
            isTree = true,
            location = OverwriteJournalLocation(isTree = true, treeUri = treeA, label = "Folder A"),
        )
        journal.upsert(entry)

        val files = linkedMapOf(
            "content://tree/backup-1" to "song-backup-1.flac",
            "content://tree/stage-1" to "song-stage-1.flac",
        )
        recoverPendingOverwriteEntries(journal, object : OverwriteRecoveryOps {
            override fun entries(location: DownloadLocation): Map<String, String> =
                files.entries.associate { it.value to it.key }
            override fun displayName(uri: String): String? = files[uri]
            override fun rename(uri: String, newName: String, isTree: Boolean): String {
                files[uri] = newName
                return uri
            }
            override fun delete(uri: String) {
                files.remove(uri)
            }
        })

        assertEquals("歌名 - 歌手.flac", files["content://tree/backup-1"])
        assertFalse(files.containsKey("content://tree/stage-1"))
        assertTrue(journal.read().isEmpty())
    }

    @Test fun overwriteRecoveryRestoresPendingMediaStoreRowAndPreservesBackupOnExternalCollision() {
        val dir = temp.newFolder()
        val journal = OverwriteRecoveryJournal({ File(dir, "overwrite-pending.json") }, Json)
        val entry = OverwriteJournalEntry(
            id = "op-ms-1",
            targetName = "歌名 - 歌手.flac",
            originalName = "歌名 - 歌手.flac",
            backupName = "song-backup-ms.flac",
            stageName = "song-stage-ms.flac",
            stageUri = "content://media/external/audio/media/901",
            backupUri = "content://media/external/audio/media/900",
            publishedUri = "content://media/external/audio/media/901",
            isTree = false,
            location = OverwriteJournalLocation(isTree = false, relativePath = "Music/松果SONG"),
        )
        journal.upsert(entry)

        // Case 1: crashed after rename to targetName, BEFORE IS_PENDING=0 -> discard pending stage & restore original.
        val pendingFiles = linkedMapOf(
            "content://media/external/audio/media/900" to "song-backup-ms.flac",
            "content://media/external/audio/media/901" to "歌名 - 歌手.flac",
        )
        recoverPendingOverwriteEntries(journal, object : OverwriteRecoveryOps {
            override fun entries(location: DownloadLocation): Map<String, String> =
                pendingFiles.entries.associate { it.value to it.key }
            override fun displayName(uri: String): String? = pendingFiles[uri]
            override fun isPublishedTarget(uri: String, isTree: Boolean): Boolean = false
            override fun rename(uri: String, newName: String, isTree: Boolean): String {
                pendingFiles[uri] = newName
                return uri
            }
            override fun delete(uri: String) { pendingFiles.remove(uri) }
        })
        assertEquals("歌名 - 歌手.flac", pendingFiles["content://media/external/audio/media/900"])
        assertFalse(pendingFiles.containsKey("content://media/external/audio/media/901"))
        assertTrue(journal.read().isEmpty())

        // Case 2: external app created an unrelated file at targetName -> MUST keep backup & journal untouched!
        journal.upsert(entry)
        val externalFiles = linkedMapOf(
            "content://media/external/audio/media/900" to "song-backup-ms.flac",
            "content://media/external/audio/media/999" to "歌名 - 歌手.flac",
        )
        recoverPendingOverwriteEntries(journal, object : OverwriteRecoveryOps {
            override fun entries(location: DownloadLocation): Map<String, String> =
                externalFiles.entries.associate { it.value to it.key }
            override fun displayName(uri: String): String? = externalFiles[uri]
            override fun isPublishedTarget(uri: String, isTree: Boolean): Boolean = true
            override fun rename(uri: String, newName: String, isTree: Boolean): String {
                externalFiles[uri] = newName
                return uri
            }
            override fun delete(uri: String) { externalFiles.remove(uri) }
        })
        assertEquals("song-backup-ms.flac", externalFiles["content://media/external/audio/media/900"])
        assertEquals(1, journal.read().size)
    }

    @Test fun unreadableOverwriteJournalBlocksDestructiveUpsertAndPreservesFile() {
        val dir = temp.newFolder()
        val journalFile = File(dir, "overwrite-corrupt.json").apply { writeText("{corrupt json") }
        val journal = OverwriteRecoveryJournal({ journalFile }, Json)
        assertTrue(journal.readResult() is OverwriteJournalReadResult.Failed)
        val newEntry = OverwriteJournalEntry(
            id = "op-2",
            targetName = "a.flac",
            originalName = "a.flac",
            backupName = "song-backup-2.flac",
            stageName = "song-stage-2.flac",
            stageUri = "content://tree/stage-2",
            backupUri = "content://tree/backup-2",
            isTree = true,
            location = OverwriteJournalLocation(isTree = true, treeUri = treeA, label = "Folder A"),
        )
        try {
            journal.upsert(newEntry)
            fail("Expected IOException when journal is unreadable")
        } catch (_: IOException) {
            assertEquals("{corrupt json", journalFile.readText())
        }
    }

    @Test fun oversizedUnknownLengthCoverNeverInvokesDecoder() = runBlocking {
        val decoderCalls = AtomicInteger()
        val chunk = ByteArray(64 * 1024) { 1 }
        val oversizedClient = audioClient {
            val totalChunks = (12 * 1024 * 1024 / chunk.size) + 2
            val src = object : Source {
                var emitted = 0
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (emitted >= totalChunks) return -1L
                    sink.write(chunk)
                    emitted++
                    return chunk.size.toLong()
                }
                override fun timeout() = Timeout.NONE
                override fun close() = Unit
            }.buffer()
            object : ResponseBody() {
                override fun contentLength() = -1L
                override fun contentType() = null
                override fun source() = src
            }
        }
        val processor = EchoCoverProcessor(artworkCalls = oversizedClient) {
            decoderCalls.incrementAndGet()
            null
        }
        assertNull(processor.fetch("https://example.invalid/huge-cover.jpg"))
        assertEquals(0, decoderCalls.get())
    }

    @Test fun pauseDuringSlowCoverFetchAbortsCallAndUnblocksQueueControls() = runBlocking {
        val coverReading = CompletableDeferred<Unit>()
        val coverClient = audioClient { call ->
            val blocked = object : Source {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    coverReading.complete(Unit)
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                    while (!call.isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
                    throw IOException(if (call.isCanceled()) "cancelled" else "cover timed out")
                }
                override fun timeout() = Timeout.NONE
                override fun close() = Unit
            }.buffer()
            object : ResponseBody() {
                override fun contentLength() = 64L
                override fun contentType() = null
                override fun source() = blocked
            }
        }
        val coverProcessor = EchoCoverProcessor(artworkCalls = coverClient, decodeCover = { null })
        val mp3Bytes = byteArrayOf(0x49, 0x44, 0x33, 3, 0, 0, 0, 0, 0, 0, 1, 2)
        val mp3Full = full.copy(type = "mp3", url = "https://example.invalid/song.mp3", size = mp3Bytes.size.toLong())
        val audioResp = audioClient { mp3Bytes.toResponseBody() }
        val songWithCover = song().copy(remoteArtworkUrl = "https://p1.music.126.net/cover.jpg")

        Fixture(
            directory = temp.newFolder(),
            calls = audioResp,
            resolve = { s, _ -> grant(s, mp3Full) },
            fetchCover = { coverProcessor.fetch(it) },
        ).use {
            repo.enqueueDownloads(listOf(songWithCover), quality)
            withTimeout(5_000) { coverReading.await() }
            val firstId = repo.tasks.value.single().taskId
            withTimeout(2_000) { repo.pauseTask(firstId) }
            assertEquals(PAUSED, repo.tasks.value.single().status)
            assertEquals(1, withTimeout(2_000) { repo.enqueueDownloads(listOf(song().copy(id = 88)), quality) })
        }
    }

    @Test fun losslessAudioTaggerChecksCancellationDuringLargeAudioCopy() {
        val dir = temp.newFolder()
        val src = File(dir, "large.bin").apply { writeBytes(ByteArray(512 * 1024) { it.toByte() }) }
        val dst = File(dir, "out.bin")
        var checks = 0
        try {
            LosslessAudioTagger.rewrite(src, dst, "bin", AudioTags("T", "A", "Alb", "A", "1"), null) {
                if (++checks >= 3) throw CancellationException("cancelled mid-copy")
            }
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            assertTrue(checks >= 3)
        }
    }

    @Test fun serviceLifecycleStopsImmediatelyWhenTaskTerminatesBeforeSummaryChanges() = runBlocking {
        val working = MutableStateFlow(true)
        val summary = MutableStateFlow(DownloadActiveSummary())
        val stopped = CompletableDeferred<Unit>()
        val job = launch {
            collectDownloadServiceLifecycle(
                hasWorkingTasks = working,
                summary = summary,
                onUpdateNotification = {},
                onStopService = { stopped.complete(Unit) },
            )
        }
        working.value = false
        withTimeout(2_000) { stopped.await() }
        job.join()

        val immediateStop = CompletableDeferred<Unit>()
        collectDownloadServiceLifecycle(
            hasWorkingTasks = MutableStateFlow(false),
            summary = summary,
            onUpdateNotification = {},
            onStopService = { immediateStop.complete(Unit) },
        )
        assertTrue(immediateStop.isCompleted)
    }

    @Test fun safDownloadedSongNeverCollidesWithMediaStoreOrNeteaseIds() {
        val collidingNeteaseSong = song().copy(id = 42L)
        val safTask = DownloadTask(
            taskId = "saf-1",
            song = collidingNeteaseSong,
            requestedQuality = quality,
            status = COMPLETED,
            savedUri = "$treeA/document/primary%3AMusic%2FA%2F42.flac",
            savedDisplayPath = "Folder A/42.flac",
        )
        val playableSaf = requireNotNull(safTask.toPlayableLocalSong())
        assertTrue(playableSaf.id < 0L)
        assertNotEquals(42L, playableSaf.id)
        assertEquals(MusicSource.LOCAL, playableSaf.source)
        assertEquals(safTask.savedUri, playableSaf.localContentUri)
        assertNull(playableSaf.remoteStreamUrl)
        assertEquals(playableSaf.id, safTask.toPlayableLocalSong()!!.id)

        val mediaStoreTask = safTask.copy(
            taskId = "ms-1",
            savedUri = "content://media/external/audio/media/88",
        )
        assertEquals(88L, mediaStoreTask.toPlayableLocalSong()!!.id)
    }

    @Test fun highFrequencyByteProgressDoesNotMutateOrReorderLargeTaskList() = runBlocking {
        val chunkGate = CompletableDeferred<Unit>()
        val client = audioClient {
            val payload = ByteArray(128 * 1024) { 7 }
            val src = object : Source {
                var offset = 0
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (offset >= payload.size) return -1L
                    val n = minOf(8 * 1024, payload.size - offset)
                    sink.write(payload, offset, n)
                    offset += n
                    if (offset == 8 * 1024) {
                        chunkGate.complete(Unit)
                        Thread.sleep(280)
                    }
                    return n.toLong()
                }
                override fun timeout() = Timeout.NONE
                override fun close() = Unit
            }.buffer()
            object : ResponseBody() {
                override fun contentLength() = payload.size.toLong()
                override fun contentType() = null
                override fun source() = src
            }
        }
        val manySongs = List(220) { idx -> song().copy(id = 1000L + idx, title = "Song $idx") }
        Fixture(
            directory = temp.newFolder(),
            calls = client,
            resolve = { s, _ -> grant(s, full.copy(id = s.id, size = 128L * 1024)) },
        ).use {
            assertEquals(220, repo.enqueueDownloads(manySongs, quality))
            withTimeout(5_000) { chunkGate.await() }
            val beforeOrder = repo.tasks.value.map { it.taskId }
            val downloading = withTimeout(5_000) {
                repo.tasks.first { list -> list.any { it.status == DOWNLOADING } }
            }.first { it.status == DOWNLOADING }
            val updatedAtBefore = downloading.updatedAtMs
            withTimeout(5_000) {
                repo.transferProgress.first { (it[downloading.taskId]?.downloadedBytes ?: 0L) > 0L }
            }
            val afterOrder = repo.tasks.value.map { it.taskId }
            assertEquals(beforeOrder, afterOrder)
            val afterRow = repo.tasks.value.first { it.taskId == downloading.taskId }
            if (afterRow.status == DOWNLOADING) {
                assertEquals(updatedAtBefore, afterRow.updatedAtMs)
            }
        }
    }

    private fun song() = Song(7, "Fixture", "Artist", "Album", 1, 180_000, null, 0, 1, MusicSource.NETEASE)

    private fun task(id: String, status: DownloadTaskStatus = COMPLETED) = DownloadTask(id, song(), quality, status = status)

    private fun grant(song: Song, data: NeteasePlaybackData): RemoteMusicRepository.DownloadGrant {
        val scope = PlaybackAuthorizationScope(null, null, null, false, null, null)
        return RemoteMusicRepository.DownloadGrant(data.downloadMedia(quality), PlaybackRequestIdentity(song, quality, true, scope))
    }

    private fun audioClient(body: (Call) -> ResponseBody) = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body(chain.call())).build()
    }.build()

    private class Fixture(
        directory: File,
        val storage: RecordingStorage = RecordingStorage(),
        beforeRead: suspend () -> Unit = {},
        readOverride: (suspend () -> HistoryLoadResult)? = null,
        beforeWrite: suspend (List<DownloadTask>) -> Unit = {},
        calls: Call.Factory = Call.Factory { error("CDN must not be called") },
        resolve: suspend (Song, PlaybackQuality) -> RemoteMusicRepository.DownloadGrant = { _, _ -> awaitCancellation() },
        fetchCover: suspend (String?) -> CoverJpeg? = { null },
        referencedPlaybackUris: suspend () -> Collection<String> = { emptyList() },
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
                override suspend fun read(): HistoryLoadResult {
                    beforeRead()
                    return readOverride?.invoke() ?: disk.read()
                }
                override suspend fun write(tasks: List<DownloadTask>) {
                    beforeWrite(tasks)
                    disk.write(tasks)
                    writes.send(tasks)
                }
                override suspend fun backupUnreadable(): File? = disk.backupUnreadable()
            }, scope, { serviceStarts.incrementAndGet() }, {
                cacheAccesses.incrementAndGet()
                directory
            }, Call.Factory {
                cdnRequests.incrementAndGet()
                calls.newCall(it)
            }, resolve, { _, _, _ -> }, fetchCover, referencedPlaybackUris)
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
            beforePublish: suspend () -> Unit, onPublished: (String, String?) -> Unit): String? {
            beforePublish()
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
