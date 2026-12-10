package com.songguomusic.app.data.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.songguomusic.app.data.download.DownloadTaskStatus.*
import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.NeteasePlaybackData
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
import okhttp3.HttpUrl.Companion.toHttpUrl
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
) {
    @Inject internal constructor(
        @ApplicationContext context: Context,
        remote: RemoteMusicRepository,
        storage: DownloadStorageManager,
        covers: EchoCoverProcessor,
        clients: SongHttpClients,
        settings: SettingsRepository,
        json: Json,
    ) : this(
        storage, settings,
        FileSongDownloadHistory({ File(context.filesDir, "song_download_history.json") }, json),
        CoroutineScope(Dispatchers.IO + SupervisorJob()),
        { checkNotNull(context.startForegroundService(Intent(context, SongDownloadService::class.java))) },
        { context.cacheDir },
        Call.Factory { clients.api.newCall(it) },
        remote::resolveDownload,
        remote::requireCurrentGrant,
        covers::fetch,
    )

    private val controls = Mutex()
    private val slots = Semaphore(3)
    private val historyLoaded = CompletableDeferred<Unit>()
    private val historySaves = Channel<Unit>(Channel.CONFLATED)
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
    val tasks = rows.asStateFlow()
    private val completedFileAvailability = CompletedDownloadFileAvailability(tasks, scope) { uri ->
        storage.isUriAccessible(Uri.parse(uri))
    }
    /** IDs of completed downloads whose saved file is missing or unreadable. */
    val missingFileTaskIds: StateFlow<Set<String>> = completedFileAvailability.missingFileTaskIds
    private val batchStart = MutableStateFlow(0L)
    val activeSummary = combine(rows, batchStart) { list, since ->
        val running = list.filter { it.status in working && it.status != QUEUED }
        val current = running.firstOrNull()
        DownloadActiveSummary(running.size, list.count { it.status == QUEUED },
            list.count { it.status == COMPLETED && it.updatedAtMs >= since },
            current?.song?.title.orEmpty(),
            if (current != null && current.totalBytes > 0) (current.downloadedBytes * 100.0 / current.totalBytes).toInt().coerceIn(0,100) else 0)
    }.stateIn(scope, SharingStarted.Eagerly, DownloadActiveSummary())
    private val selected = settings.downloadTree.map { tree ->
        tree?.let { DownloadLocation.CustomTree(it.first, it.second) } ?: DownloadLocation.DefaultMediaStore()
    }
    val location: StateFlow<DownloadLocation> = selected.stateIn(scope, SharingStarted.Eagerly, DownloadLocation.DefaultMediaStore())
    val defaultDownloadQuality = settings.defaultDownloadQuality.stateIn(scope, SharingStarted.Eagerly, PlaybackQuality.LOSSLESS)

    init {
        scope.launch {
            try {
                restoreHistory()
            } finally {
                historyLoaded.complete(Unit)
            }
            for (signal in historySaves) saveHistory()
        }
    }

    private suspend fun restoreHistory() {
        val loaded = try {
            history.read()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing or unreadable history must not prevent starting new downloads.
            return
        }
        val restored = loaded.map { task ->
            val clean = task.withoutTransientPlayback()
            if (clean.status.isUnfinished) clean.copy(status = PAUSED, downloadedBytes = 0L) else clean
        }
        completedFileAvailability.updateCompletedTasks { rows.value = restored }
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
        // Read the latest state only after the previous write has finished.
        val snapshot = rows.value.historySnapshot()
        try {
            history.write(snapshot)
            controls.withLock {
                // Keep grants referenced by either the saved history or the live queue.
                val referenced = (snapshot.asSequence() + rows.value.asSequence()).referencedDownloadTrees()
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

    private fun candidates(songs: List<Song>) = songs.filter { it.source == MusicSource.NETEASE }.distinctBy { it.stableKey }
    private fun extension(data: NeteasePlaybackData): String {
        val type = data.type?.takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) }
        val urlType = data.url?.toHttpUrl()?.pathSegments?.lastOrNull()?.substringAfterLast('.', "")
        return (type ?: urlType?.takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) } ?: "bin").lowercase()
    }

    private fun expectedExtensions(quality: PlaybackQuality): List<String> = when (normalizePlaybackQuality(MusicSource.NETEASE, quality)) {
        PlaybackQuality.SKY, PlaybackQuality.JYMASTER, PlaybackQuality.JYEFFECT,
        PlaybackQuality.HI_RES, PlaybackQuality.LOSSLESS,
        -> listOf("flac", "mp3")
        else -> listOf("mp3", "flac")
    }

    suspend fun inspectConflicts(songs: List<Song>, quality: PlaybackQuality): DownloadConflictPreview = withContext(Dispatchers.IO) {
        val list = candidates(songs)
        if (list.isEmpty()) return@withContext DownloadConflictPreview(0, 0, emptyList())
        val names = runCatching { storage.entries(selected.first()).keys.associateBy { it.lowercase() } }
            .getOrDefault(emptyMap())
        if (names.isEmpty()) return@withContext DownloadConflictPreview(list.size, 0, emptyList())
        val probeExts = expectedExtensions(quality)
        val conflicts = list.mapNotNull { song ->
            probeExts.firstNotNullOfOrNull { ext ->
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
            DownloadTask(UUID.randomUUID().toString(), it, quality,
                createdAtMs = now, updatedAtMs = now,
                destinationTreeUri = (target as? DownloadLocation.CustomTree)?.treeUri,
                destinationLabel = target.displayPath,
                overwriteExisting = conflictAction == DownloadConflictAction.OVERWRITE,
            ).withoutTransientPlayback()
        }
        if (new.isEmpty()) return@controlDownloads 0
        if (tasks.value.none { it.status in working }) batchStart.value = now
        rows.update { it + new }
        scheduleHistorySave()
        start(new)
        new.size
    }

    private fun start(list: List<DownloadTask>) {
        if (list.isEmpty()) return
        try {
            startDownloadService()
        } catch (failure: Exception) {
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
                    // HTTP and provider exceptions may contain signed URLs.
                    update(id) { it.copy(status = FAILED, errorMessage = when (failure) {
                        is SecurityException -> if (failure.message == LEGACY_STORAGE_PERMISSION_MESSAGE)
                            LEGACY_STORAGE_PERMISSION_MESSAGE else "目标目录没有写入权限，请重新选择下载目录"
                        is IOException -> "网络或文件写入失败"
                        is IllegalStateException -> failure.message?.takeIf { it.length <= 48 && !it.contains("http", true) }
                            ?: "未取得完整音频或文件处理失败"
                        else -> "未取得完整音频或文件处理失败"
                    }) }
                } finally {
                    if (id !in pausing) discardPartial(id)
                }
            }
            jobs[id] = job
            job.invokeOnCompletion { jobs.remove(id, job) }
            job.start()
        }
    }

    private fun update(id: String, change: (DownloadTask) -> DownloadTask) {
        var statusChanged = false
        rows.update { items -> items.map { item ->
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
        val data = grant.data
        val ext = extension(data)
        val name = EchoFileNaming.build(song.title, song.artist, ext)
        val resolved = inferPlaybackQuality(data.level, data.br, row.requestedQuality)
        update(id) { it.copy(fileName = name, resolvedQuality = resolved, status = DOWNLOADING, totalBytes = data.size) }
        if (!target.overwrite && storage.entries(target.location).keys.any { it.equals(name, true) }) {
            update(id) { it.copy(status = CANCELLED, errorMessage = "已跳过同名文件") }
            return
        }
        val cdn = requireNotNull(data.url).toHttpUrl().newBuilder().scheme("https").build()
        val resource = cdn.newBuilder().query(null).fragment(null).build().toString()
        val partial = partials[id]?.takeIf {
            it.resource == resource && it.grant.identity == grant.identity &&
                it.grant.data.size == data.size && it.grant.data.level == data.level && it.file.exists()
        } ?: run {
            discardPartial(id)
            Partial(File.createTempFile("song-", ".part", scratch), grant, resource).also { partials[id] = it }
        }
        val raw = partial.file
        transfer(id, data, partial, cdn)
        update(id) { it.copy(status = TAGGING) }
        val tagged = File.createTempFile("song-", ".tagged", scratch)
        try {
            val albumArtist = song.catalogAlbum?.artistName?.takeIf { it.isNotBlank() } ?: song.artist
            val tags = AudioTags(song.title, song.artist, song.album, albumArtist, song.track.takeIf { it > 0 }?.toString().orEmpty())
            val cover = if (ext == "mp3" || ext == "flac") fetchCover(song.remoteArtworkUrl) else null
            LosslessAudioTagger.rewrite(raw, tagged, ext, tags, cover)
            requireCurrentGrant(song, row.requestedQuality, grant)
            currentCoroutineContext().ensureActive()
            update(id) { it.copy(status = SAVING) }
            val saved = storage.save(target.location, name, tagged, target.overwrite) { uri, replaced ->
                completedFileAvailability.updateCompletedTasks {
                    rows.update { list -> list.map { task ->
                        when {
                            task.taskId == id -> task.copy(status = COMPLETED, savedUri = uri.toString(),
                                savedDisplayPath = target.location.displayPath + "/" + name, updatedAtMs = System.currentTimeMillis())
                            replaced != null && task.savedUri == replaced.toString() -> task.copy(savedUri = null)
                            else -> task
                        }
                    } }
                }
                scheduleHistorySave()
            }
            if (saved == null) update(id) { it.copy(status = CANCELLED, errorMessage = "已跳过同名文件") }
        } finally { tagged.delete() }
    }

    private suspend fun transfer(id: String, data: NeteasePlaybackData, part: Partial, url: okhttp3.HttpUrl) {
        val offset = part.file.length()
        val resume = offset > 0 && part.etag != null && (data.size <= 0 || offset < data.size)
        val request = Request.Builder().url(url).apply {
            header("Accept-Encoding", "identity")
            if (resume) {
                header("Range", "bytes=$offset-")
                header("If-Range", requireNotNull(part.etag))
            }
        }.build()
        val context = currentCoroutineContext()
        cdnCalls.newCall(request).runCancellable { response ->
            val append = resume && response.code == 206
            check(response.code == 200 || append)
            val body = response.body
            val length = body.contentLength()
            if (append) {
                val range = Regex("""bytes (\d+)-(\d+)/(\d+)""").matchEntire(response.header("Content-Range").orEmpty())
                check(range != null && range.groupValues[1].toLong() == offset &&
                    range.groupValues[2].toLong() == range.groupValues[3].toLong() - 1 &&
                    (data.size <= 0 || range.groupValues[3].toLong() == data.size) &&
                    response.header("ETag") == part.etag)
            }
            part.etag = response.header("ETag")?.takeIf { it.startsWith('"') && it.endsWith('"') }
            val start = if (append) offset else 0L
            val total = data.size.takeIf { it > 0 } ?: if (length >= 0) start + length else 0L
            val buffer = ByteArray(64 * 1024)
            var received = start
            var nextUpdate = 0L
            java.io.FileOutputStream(part.file, append).use { out ->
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
                        update(id) { it.copy(downloadedBytes = received, totalBytes = total) }
                        nextUpdate = now + 250
                    }
                }
            }
            check(received > 0 && (length < 0 || received - start == length) && (data.size <= 0 || received == data.size))
            update(id) { it.copy(downloadedBytes = received, totalBytes = received) }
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
            val terminal = rows.value.filter { it.taskId in targets && !it.status.isUnfinished }
            if (next == CANCELLED) targets.forEach(::discardPartial) else terminal.forEach { discardPartial(it.taskId) }
            rows.update { list -> list.map {
                if (it.taskId in targets && (it.status in working || next == CANCELLED && it.status == PAUSED))
                    it.copy(status = next, updatedAtMs = System.currentTimeMillis()) else it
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
        rows.update { list -> list.map { pending[it.taskId] ?: it } }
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
        completedFileAvailability.updateCompletedTasks {
            rows.update { list -> list.filterNot { it.taskId == taskId } }
        }
        scheduleHistorySave()
    }

    suspend fun clearCompleted() = controlDownloads {
        completedFileAvailability.updateCompletedTasks {
            rows.update { list -> list.filterNot { it.status == COMPLETED } }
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
    suspend fun setDefaultDownloadQuality(quality: PlaybackQuality) = settings.setDefaultDownloadQuality(quality)
}

private suspend fun Call.runCancellable(read: (okhttp3.Response) -> Unit) =
    suspendCancellableCoroutine<Unit> { continuation ->
        // Keep the cancellation hook installed until the response body has also been closed.
        continuation.invokeOnCancellation { cancel() }
        val result = runCatching {
            continuation.context.ensureActive()
            execute().use(read)
        }
        continuation.resumeWith(result)
    }
