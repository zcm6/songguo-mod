package com.songguomusic.app.data.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.songguomusic.app.data.download.DownloadTaskStatus.*
import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.ResolvedDownloadMedia
import com.songguomusic.app.data.remote.checkedDownloadUrl
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.network.SongHttpClients
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request

private val working = setOf(QUEUED, RESOLVING, DOWNLOADING, TAGGING, SAVING)

@Singleton
class SongDownloadRepository internal constructor(
    private val storage: DownloadStorage,
    private val settings: SettingsRepository,
    private val history: SongDownloadHistory,
    private val scope: CoroutineScope,
    private val startDownloadService: () -> Unit,
    private val cacheDirectory: () -> File,
    private val cdnCalls: Call.Factory,
    private val resolveDownload: suspend (Song, PlaybackQuality) -> RemoteMusicRepository.DownloadGrant,
    private val requireCurrentGrant: suspend (Song, PlaybackQuality, RemoteMusicRepository.DownloadGrant) -> Unit,
    private val fetchCover: suspend (String?) -> CoverJpeg?,
    private val referencedPlaybackUris: suspend () -> Collection<String> = { emptyList() },
) {
    @Inject internal constructor(
        @ApplicationContext context: Context,
        remote: RemoteMusicRepository,
        storage: DownloadStorageManager,
        covers: EchoCoverProcessor,
        clients: SongHttpClients,
        settings: SettingsRepository,
        playbackSessions: PlaybackSessionRepository,
        json: Json,
    ) : this(
        storage, settings,
        FileSongDownloadHistory({ File(context.filesDir, "song_download_history.json") }, json),
        CoroutineScope(Dispatchers.IO + SupervisorJob()),
        { checkNotNull(context.startForegroundService(Intent(context, SongDownloadService::class.java))) },
        { context.cacheDir },
        Call.Factory { clients.downloadCdn.newCall(it) },
        remote::resolveDownload,
        remote::requireCurrentGrant,
        covers::fetch,
        { playbackSessions.session.first()?.songs?.mapNotNull(Song::localContentUri).orEmpty() },
    )

    private val controls = Mutex()
    private val rowLock = Any()
    private val slots = Semaphore(3)
    private val historyLoaded = CompletableDeferred<Unit>()
    private val historySaves = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var historyWriteBlocked = false
    internal val isHistoryWriteBlocked: Boolean get() = historyWriteBlocked
    private val scratch by lazy {
        File(cacheDirectory(), "song_download_staging").apply {
            check(isDirectory || mkdirs())
            // Tasks are process-local. Files from a terminated worker have no live owner.
            listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        }
    }
    private val jobs = ConcurrentHashMap<String, Job>()
    private class Partial(val file: File, val grant: RemoteMusicRepository.DownloadGrant, val resource: String) {
        var etag: String? = null
    }
    private val partials = ConcurrentHashMap<String, Partial>()
    private val pausing = ConcurrentHashMap.newKeySet<String>()
    private fun discardPartial(id: String) { partials.remove(id)?.file?.delete() }
    private data class Destination(val location: DownloadLocation, val overwrite: Boolean)
    private val rows = MutableStateFlow(emptyList<DownloadTask>())
    val tasks: StateFlow<List<DownloadTask>> = rows.asStateFlow()
    private val workingState = MutableStateFlow(false)
    val hasWorkingTasks: StateFlow<Boolean> = workingState.asStateFlow()
    private val progressByTask = MutableStateFlow<Map<String, DownloadTransferProgress>>(emptyMap())
    val transferProgress: StateFlow<Map<String, DownloadTransferProgress>> = progressByTask.asStateFlow()
    private val completedFileAvailability = CompletedDownloadFileAvailability(tasks, scope) { uri ->
        storage.isUriAccessible(Uri.parse(uri))
    }
    /** IDs of completed downloads whose saved file is missing or unreadable. */
    val missingFileTaskIds: StateFlow<Set<String>> = completedFileAvailability.missingFileTaskIds
    val completedPlayableSongs: StateFlow<List<Song>> = combine(rows, missingFileTaskIds) { list, missing ->
        list.asSequence()
            .filter { it.status == COMPLETED && !it.savedUri.isNullOrBlank() && it.taskId !in missing }
            .sortedByDescending { it.updatedAtMs }
            .mapNotNull { it.toPlayableLocalSong() }
            .distinctBy { it.id }
            .toList()
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())
    private val batchStart = MutableStateFlow(0L)
    val activeSummary: StateFlow<DownloadActiveSummary> = combine(rows, progressByTask, batchStart) { list, progress, since ->
        val running = list.filter { it.status in working && it.status != QUEUED }
        val current = running.firstOrNull()
        val live = current?.let { progress[it.taskId] }
        val downloaded = live?.downloadedBytes ?: current?.downloadedBytes ?: 0L
        val total = live?.totalBytes?.takeIf { it > 0L } ?: current?.totalBytes ?: 0L
        val percent = if (current != null && total > 0L) (downloaded * 100.0 / total).toInt().coerceIn(0, 100) else 0
        DownloadActiveSummary(
            activeCount = running.size,
            queuedCount = list.count { it.status == QUEUED },
            completedInBatch = list.count { it.status == COMPLETED && it.updatedAtMs >= since },
            currentTitle = current?.song?.title.orEmpty(),
            progressPercent = percent,
        )
    }.stateIn(scope, SharingStarted.Eagerly, DownloadActiveSummary())
    private val selected = settings.downloadTree.map { tree ->
        tree?.let { DownloadLocation.CustomTree(it.first, it.second) } ?: DownloadLocation.DefaultMediaStore()
    }
    val location: StateFlow<DownloadLocation> = selected.stateIn(scope, SharingStarted.Eagerly, DownloadLocation.DefaultMediaStore())
    val defaultDownloadQualities = settings.downloadQualityPreferences.stateIn(scope, SharingStarted.Eagerly,
        DownloadableMusicSources.associateWith { PlaybackQuality.LOSSLESS })
    val defaultDownloadQuality = defaultDownloadQualities.map { it.getValue(MusicSource.NETEASE) }
        .stateIn(scope, SharingStarted.Eagerly, PlaybackQuality.LOSSLESS)

    init {
        scope.launch {
            try {
                try {
                    storage.recoverPendingOverwrites()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Pending overwrite recovery must not prevent startup.
                }
                restoreHistory()
            } finally {
                historyLoaded.complete(Unit)
            }
            for (signal in historySaves) saveHistory()
        }
    }

    private fun mutateRows(transform: (List<DownloadTask>) -> List<DownloadTask>): List<DownloadTask> = synchronized(rowLock) {
        val updated = transform(rows.value)
        rows.value = updated
        workingState.value = updated.any { it.status in working }
        updated
    }

    private fun updateTransferProgress(id: String, progress: DownloadTransferProgress) {
        progressByTask.update { current -> current + (id to progress) }
    }

    private fun clearTransferProgress(ids: Collection<String>) {
        if (ids.isEmpty()) return
        progressByTask.update { current ->
            if (ids.any(current::containsKey)) current - ids.toSet() else current
        }
    }

    private suspend fun restoreHistory() {
        val loaded = when (val result = try {
            history.read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cause: Throwable) {
            HistoryLoadResult.Failed(cause)
        }) {
            HistoryLoadResult.Missing -> emptyList()
            is HistoryLoadResult.Loaded -> result.tasks
            is HistoryLoadResult.Failed -> {
                // Keep the on-disk history file untouched and prevent any subsequent write from overwriting it.
                historyWriteBlocked = true
                runCatching { history.backupUnreadable() }
                return
            }
        }
        val restored = loaded.map { task ->
            val clean = task.withoutTransientPlayback()
            if (clean.status.isUnfinished) clean.copy(status = PAUSED, downloadedBytes = 0L) else clean
        }
        completedFileAvailability.updateCompletedTasks { mutateRows { restored } }
        if (restored != loaded || restored.historySnapshot().size < restored.size) scheduleHistorySave()
    }

    /** Rechecks saved files for changes made outside the app. */
    suspend fun refreshCompletedFileAvailability() {
        historyLoaded.await()
        completedFileAvailability.refresh()
    }

    private fun scheduleHistorySave() {
        historySaves.trySend(Unit)
    }

    private suspend fun saveHistory() {
        if (historyWriteBlocked) return
        // Read the latest state only after the previous write has finished.
        val snapshot = rows.value.historySnapshot()
        try {
            history.write(snapshot)
            val playbackTrees = try {
                referencedPlaybackUris().mapNotNull(::extractSafTreeUri).toSet()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Do not release SAF grants if the persisted playback queue could not be read.
                return
            }
            controls.withLock {
                // Keep grants referenced by saved history, live tasks (including retryable tasks), or the playback queue.
                val referenced = (snapshot.asSequence() + rows.value.asSequence()).referencedDownloadTrees() + playbackTrees
                storage.releaseUnusedTreePermissions(settings.downloadTree.first()?.first, referenced)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Preserve the last atomic snapshot and let the next change retry the write.
        }
    }

    private suspend fun <T> controlDownloads(action: suspend () -> T): T = withContext(Dispatchers.IO) {
        historyLoaded.await()
        controls.withLock { action() }
    }

    private fun candidates(songs: List<Song>) =
        songs.filter { it.source.supportsSongDownload() }.distinctBy { it.stableKey }

    suspend fun inspectConflicts(songs: List<Song>, quality: PlaybackQuality): DownloadConflictPreview = withContext(Dispatchers.IO) {
        val list = candidates(songs)
        if (list.isEmpty()) return@withContext DownloadConflictPreview(0, 0, emptyList())
        val names = runCatching { storage.entries(selected.first()).keys.associateBy { it.lowercase() } }
            .getOrDefault(emptyMap())
        if (names.isEmpty()) return@withContext DownloadConflictPreview(list.size, 0, emptyList())
        val conflicts = list.mapNotNull { song ->
            expectedExtensions(song.source, quality).firstNotNullOfOrNull { ext ->
                names[EchoFileNaming.build(song.title, song.artist, ext).lowercase()]
            }
        }
        DownloadConflictPreview(list.size, conflicts.size, conflicts.take(5))
    }

    suspend fun enqueueDownloads(songs: List<Song>, quality: PlaybackQuality,
        conflictAction: DownloadConflictAction = DownloadConflictAction.SKIP): Int = controlDownloads {
        val target = selected.first()
        val now = System.currentTimeMillis()
        val new = candidates(songs).map {
            DownloadTask(UUID.randomUUID().toString(), it, normalizePlaybackQuality(it.source, quality),
                createdAtMs = now, updatedAtMs = now,
                destinationTreeUri = (target as? DownloadLocation.CustomTree)?.treeUri,
                destinationLabel = target.displayPath,
                overwriteExisting = conflictAction == DownloadConflictAction.OVERWRITE,
            ).withoutTransientPlayback()
        }
        if (new.isEmpty()) return@controlDownloads 0
        if (tasks.value.none { it.status in working }) batchStart.value = now
        mutateRows { it + new }
        scheduleHistorySave()
        start(new)
        new.size
    }

    private fun start(list: List<DownloadTask>) {
        if (list.isEmpty()) return
        try {
            startDownloadService()
        } catch (failure: Exception) {
            clearTransferProgress(list.map { it.taskId })
            list.forEach { row -> update(row.taskId) { it.copy(status = FAILED, errorMessage = "下载前台服务未能启动") } }
            return
        }
        list.forEach { row ->
            val id = row.taskId
            val destination = Destination(row.destinationLocation, row.overwriteExisting)
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    slots.withPermit { download(row, destination) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    val latest = progressByTask.value[id]
                    clearTransferProgress(setOf(id))
                    // HTTP and provider exceptions may contain signed URLs.
                    update(id) { task ->
                        task.copy(
                            status = FAILED,
                            downloadedBytes = latest?.downloadedBytes ?: partials[id]?.file?.length() ?: task.downloadedBytes,
                            totalBytes = latest?.totalBytes?.takeIf { it > 0L } ?: task.totalBytes,
                            errorMessage = when (failure) {
                                is SecurityException -> if (failure.message == LEGACY_STORAGE_PERMISSION_MESSAGE)
                                    LEGACY_STORAGE_PERMISSION_MESSAGE else "目标目录没有写入权限，请重新选择下载目录"
                                is IOException -> "网络或文件写入失败"
                                is IllegalStateException -> failure.message?.takeIf { it.length <= 48 && !it.contains("http", true) }
                                    ?: "未取得完整音频或文件处理失败"
                                else -> "未取得完整音频或文件处理失败"
                            },
                        )
                    }
                } finally {
                    if (id !in pausing) discardPartial(id)
                    if (rows.value.find { it.taskId == id }?.status !in working) clearTransferProgress(setOf(id))
                }
            }
            jobs[id] = job
            job.invokeOnCompletion { jobs.remove(id, job) }
            job.start()
        }
    }

    private fun update(id: String, change: (DownloadTask) -> DownloadTask) {
        var statusChanged = false
        mutateRows { items -> items.map { item ->
            if (item.taskId == id) {
                val updated = change(item).copy(updatedAtMs = System.currentTimeMillis())
                if (updated.status != item.status) statusChanged = true
                updated
            } else item
        } }
        if (statusChanged) scheduleHistorySave()
    }

    private suspend fun download(row: DownloadTask, target: Destination) {
        val id = row.taskId
        update(id) { it.copy(status = RESOLVING) }
        val song = row.song
        val grant = resolveDownload(song, row.requestedQuality)
        val data = grant.media
        check(data.source == song.source)
        val ext = data.extension
        val name = EchoFileNaming.build(song.title, song.artist, ext)
        val resolved = data.resolvedQuality
        update(id) { it.copy(fileName = name, resolvedQuality = resolved, status = DOWNLOADING, totalBytes = data.sizeBytes) }
        if (!target.overwrite && storage.entries(target.location).keys.any { it.equals(name, true) }) {
            clearTransferProgress(setOf(id))
            update(id) { it.copy(status = CANCELLED, errorMessage = "已跳过同名文件") }
            return
        }
        val cdn = checkedDownloadUrl(data.source, data.url)
        val resource = cdn.newBuilder().query(null).fragment(null).build().toString()
        val partial = partials[id]?.takeIf {
            it.resource == resource && it.grant.identity == grant.identity &&
                it.grant.media.source == data.source && it.grant.media.sizeBytes == data.sizeBytes &&
                it.grant.media.resolvedQuality == data.resolvedQuality && it.grant.media.extension == ext &&
                it.file.isFile && strongETag(it.etag) != null
        } ?: run {
            discardPartial(id)
            Partial(File.createTempFile("song-", ".part", scratch), grant, resource).also { partials[id] = it }
        }
        val raw = partial.file
        val finalBytes = transfer(id, data, partial, cdn)
        requireCurrentGrant(song, row.requestedQuality, grant)
        update(id) { it.copy(status = TAGGING, downloadedBytes = finalBytes, totalBytes = finalBytes) }
        val tagged = File.createTempFile("song-", ".tagged", scratch)
        try {
            val albumArtist = song.catalogAlbum?.artistName?.takeIf { it.isNotBlank() } ?: song.artist
            val tags = AudioTags(song.title, song.artist, song.album, albumArtist, song.track.takeIf { it > 0 }?.toString().orEmpty())
            val cover = if (ext in setOf("mp3", "flac", "m4a", "mp4")) fetchCover(song.remoteArtworkUrl) else null
            val coroutineContext = currentCoroutineContext()
            LosslessAudioTagger.rewrite(raw, tagged, ext, tags, cover) {
                coroutineContext.ensureActive()
            }
            requireCurrentGrant(song, row.requestedQuality, grant)
            currentCoroutineContext().ensureActive()
            update(id) { it.copy(status = SAVING) }
            val saved = storage.save(target.location, name, tagged, target.overwrite,
                beforePublish = { requireCurrentGrant(song, row.requestedQuality, grant) },
            ) { uri, replaced ->
                clearTransferProgress(setOf(id))
                completedFileAvailability.updateCompletedTasks {
                    mutateRows { list -> list.map { task ->
                        when {
                            task.taskId == id -> task.copy(
                                status = COMPLETED,
                                downloadedBytes = finalBytes,
                                totalBytes = finalBytes,
                                savedUri = uri.toString(),
                                savedDisplayPath = target.location.displayPath + "/" + name,
                                updatedAtMs = System.currentTimeMillis(),
                            )
                            replaced != null && task.savedUri == replaced.toString() -> task.copy(savedUri = null)
                            else -> task
                        }
                    } }
                }
                scheduleHistorySave()
            }
            if (saved == null) {
                clearTransferProgress(setOf(id))
                update(id) { it.copy(status = CANCELLED, errorMessage = "已跳过同名文件") }
            }
        } finally { tagged.delete() }
    }

    private suspend fun transfer(id: String, data: ResolvedDownloadMedia, part: Partial, url: HttpUrl): Long {
        val offset = part.file.length()
        var resume = offset > 0 && strongETag(part.etag) != null && (data.sizeBytes <= 0 || offset < data.sizeBytes)
        val context = currentCoroutineContext()
        var current = url
        var redirects = 0
        var sendReferer = true
        while (true) {
            val request = Request.Builder().url(current).apply {
                header("Accept-Encoding", "identity")
                data.headers["User-Agent"]?.let { header("User-Agent", it) }
                if (sendReferer) data.headers["Referer"]?.let { header("Referer", it) }
                if (resume) {
                    header("Range", "bytes=$offset-")
                    header("If-Range", checkNotNull(part.etag))
                }
            }.build()
            var finished: Long? = null
            cdnCalls.newCall(request).runCancellable { response ->
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    check(++redirects <= 5) { "下载重定向次数过多" }
                    val next = checkedDownloadUrl(data.source, checkNotNull(response.header("Location")), current)
                    if (current.host != next.host || current.port != next.port) sendReferer = false
                    current = next
                    return@runCancellable
                }
                val append = response.code == 206 && resume
                check(response.code == 200 || append) { "下载服务器未返回完整音频" }
                val body = response.body
                val length = body.contentLength()
                val tag = strongETag(response.headers("ETag").singleOrNull())
                val rangeTotal = if (append) verifiedRangeTotal(
                    offset, data.sizeBytes, length, part.etag, tag, response.headers("Content-Range").singleOrNull(),
                ) else null
                if (append && rangeTotal == null) {
                    // A partial body cannot replace a complete object. Close it and issue a fresh GET.
                    part.etag = null
                    resume = false
                    return@runCancellable
                }
                val start = if (append) offset else 0L
                val total = rangeTotal ?: data.sizeBytes.takeIf { it > 0 } ?: length.coerceAtLeast(0L)
                val buffer = ByteArray(64 * 1024)
                var received = start
                var lastMeasuredBytes = start
                var lastMeasuredMs = System.nanoTime() / 1_000_000L
                var nextUpdate = lastMeasuredMs + 250L
                updateTransferProgress(id, DownloadTransferProgress(downloadedBytes = start, totalBytes = total, speedBytesPerSec = 0L))
                java.io.FileOutputStream(part.file, append).use { out ->
                    part.etag = tag
                    val stream = body.byteStream()
                    while (true) {
                        context.ensureActive()
                        val count = stream.read(buffer)
                        context.ensureActive()
                        if (count < 0) break
                        out.write(buffer, 0, count)
                        received += count
                        val now = System.nanoTime() / 1_000_000L
                        if (now >= nextUpdate) {
                            val elapsedMs = (now - lastMeasuredMs).coerceAtLeast(1L)
                            val deltaBytes = (received - lastMeasuredBytes).coerceAtLeast(0L)
                            val speed = (deltaBytes * 1000L) / elapsedMs
                            updateTransferProgress(id, DownloadTransferProgress(received, total, speed))
                            lastMeasuredBytes = received
                            lastMeasuredMs = now
                            nextUpdate = now + 250L
                        }
                    }
                }
                check(received > 0 && (length < 0 || received - start == length) && (total <= 0 || received == total))
                finished = received
                updateTransferProgress(id, DownloadTransferProgress(received, received, 0L))
            }
            finished?.let { return it }
        }
    }

    // Called with controls held. Once jobs are cancelled, finish the corresponding row changes.
    private suspend fun stop(targets: Set<String>, next: DownloadTaskStatus) {
        val stopping = targets.mapNotNull { jobs[it] }
        withContext(NonCancellable) {
            if (next == PAUSED) pausing.addAll(targets)
            try {
                stopping.forEach { it.cancel() }
                stopping.joinAll()
            } finally { pausing.removeAll(targets) }
            val progressSnapshot = progressByTask.value
            val partialBytes = targets.associateWith { partials[it]?.file?.length() }
            val terminal = rows.value.filter { it.taskId in targets && !it.status.isUnfinished }
            if (next == CANCELLED) targets.forEach(::discardPartial) else terminal.forEach { discardPartial(it.taskId) }
            clearTransferProgress(targets)
            mutateRows { list -> list.map { task ->
                if (task.taskId in targets && (task.status in working || next == CANCELLED && task.status == PAUSED)) {
                    val progress = progressSnapshot[task.taskId]
                    val persistedBytes = when (next) {
                        PAUSED -> partialBytes[task.taskId] ?: progress?.downloadedBytes ?: task.downloadedBytes
                        else -> progress?.downloadedBytes ?: task.downloadedBytes
                    }
                    val persistedTotal = progress?.totalBytes?.takeIf { it > 0L } ?: task.totalBytes
                    task.copy(
                        status = next,
                        downloadedBytes = persistedBytes,
                        totalBytes = persistedTotal,
                        updatedAtMs = System.currentTimeMillis(),
                    )
                } else task
            } }
            scheduleHistorySave()
        }
    }

    private fun restart(taskId: String?, from: DownloadTaskStatus) {
        val pending = rows.value.filter { (taskId == null || it.taskId == taskId) && it.status == from }.map {
            it.copy(status = QUEUED, downloadedBytes = partials[it.taskId]?.file?.length() ?: 0L,
                errorMessage = null, updatedAtMs = System.currentTimeMillis())
        }.associateBy { it.taskId }
        if (pending.isEmpty()) return
        if (rows.value.none { it.status in working }) batchStart.value = System.currentTimeMillis()
        clearTransferProgress(pending.keys)
        mutateRows { list -> list.map { pending[it.taskId] ?: it } }
        scheduleHistorySave()
        start(pending.values.toList())
    }

    suspend fun pauseTask(taskId: String) = controlDownloads { stop(setOf(taskId), PAUSED) }
    suspend fun resumeTask(taskId: String) = controlDownloads { restart(taskId, PAUSED) }
    suspend fun cancelTask(taskId: String) = controlDownloads { stop(setOf(taskId), CANCELLED) }
    suspend fun retryTask(taskId: String) = controlDownloads { restart(taskId, FAILED) }
    suspend fun pauseAll() = controlDownloads { stop(rows.value.map { it.taskId }.toSet(), PAUSED) }
    suspend fun resumeAll() = controlDownloads { restart(null, PAUSED) }
    suspend fun retryAllFailed() = controlDownloads { restart(null, FAILED) }

    suspend fun removeTask(taskId: String, deleteLocalFile: Boolean = false) = controlDownloads {
        if (jobs.containsKey(taskId)) stop(setOf(taskId), CANCELLED)
        val row = rows.value.find { it.taskId == taskId }
        if (deleteLocalFile) row?.savedUri?.let { uri ->
            storage.deleteSaved(Uri.parse(uri)) { rows.value.any { it.taskId == taskId && it.savedUri == uri } }
        }
        discardPartial(taskId)
        clearTransferProgress(setOf(taskId))
        completedFileAvailability.updateCompletedTasks {
            mutateRows { list -> list.filterNot { it.taskId == taskId } }
        }
        scheduleHistorySave()
    }

    suspend fun clearCompleted() = controlDownloads {
        val completedIds = rows.value.filter { it.status == COMPLETED }.map { it.taskId }
        clearTransferProgress(completedIds)
        completedFileAvailability.updateCompletedTasks {
            mutateRows { list -> list.filterNot { it.status == COMPLETED } }
        }
        scheduleHistorySave()
    }

    suspend fun setCustomDownloadTree(treeUri: Uri): Result<DownloadLocation> = controlDownloads {
        try {
            val tree = storage.choose(treeUri)
            settings.setDownloadTree(tree.treeUri, tree.label)
            scheduleHistorySave()
            Result.success(tree)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { Result.failure(error) }
    }
    suspend fun resetDownloadLocationToDefault() = controlDownloads {
        settings.setDownloadTree(null)
        scheduleHistorySave()
    }
    suspend fun setDefaultDownloadQuality(source: MusicSource, quality: PlaybackQuality) = settings.setDownloadQuality(source, quality)
    suspend fun setDefaultDownloadQuality(quality: PlaybackQuality) = setDefaultDownloadQuality(MusicSource.NETEASE, quality)
}

internal fun expectedExtensions(source: MusicSource, quality: PlaybackQuality): List<String> {
    val normalized = normalizePlaybackQuality(source, quality)
    val lossless = normalized.rank >= PlaybackQuality.LOSSLESS.rank
    return when (source) {
        MusicSource.NETEASE -> if (lossless && normalized != PlaybackQuality.VIVID) listOf("flac", "mp3") else listOf("mp3", "flac")
        MusicSource.QQ -> if (lossless) listOf("flac", "mp3", "m4a") else listOf("mp3", "m4a")
        MusicSource.QISHUI -> if (lossless) listOf("flac", "m4a", "mp3") else listOf("m4a", "mp3")
        else -> emptyList()
    }
}

private val entityTag = Regex(""""[!#-~]+"""")
internal fun strongETag(raw: String?) = raw?.takeIf(entityTag::matches)

private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+)""")
internal fun verifiedRangeTotal(
    offset: Long, expected: Long, length: Long, previous: String?, current: String?, range: String?,
): Long? {
    if (offset <= 0 || strongETag(previous) == null || previous != current) return null
    val fields = contentRange.matchEntire(range.orEmpty())?.groupValues ?: return null
    val total = fields[3].toLongOrNull() ?: return null
    return total.takeIf {
        total > offset && (expected <= 0L || expected == total) && (length < 0L || length == total - offset) &&
            fields[1].toLongOrNull() == offset && fields[2].toLongOrNull() == total - 1
    }
}

private suspend fun Call.runCancellable(read: (okhttp3.Response) -> Unit) =
    suspendCancellableCoroutine<Unit> { continuation ->
        // Keep the cancellation hook installed until the response body has also been closed.
        continuation.invokeOnCancellation { cancel() }
        val result = runCatching {
            continuation.context.ensureActive()
            execute().use(read)
        }
        if (continuation.isActive) {
            continuation.resumeWith(result)
        }
    }
