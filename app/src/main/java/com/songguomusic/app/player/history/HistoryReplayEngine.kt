package com.songguomusic.app.player.history

import com.songguomusic.app.data.listening.ListeningTrackMetadata
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.player.listening.TrackIdentity
import com.songguomusic.app.player.qqQueueTrackIndex
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet

internal fun historyReplayDayQueueSource(date: LocalDate): String = "$date 当天回听"

/** Older sessions only prove day replay when the saved ordered-day flag is set. */
internal fun restoredHistoryReplayDay(source: String, playlistKey: String?, orderedHistoryDay: Boolean, epochDay: Long?): LocalDate? {
    if (playlistKey != null) return null
    val date = when {
        epochDay != null -> runCatching { LocalDate.ofEpochDay(epochDay) }.getOrNull()
        orderedHistoryDay -> runCatching { LocalDate.parse(source.substringBefore(' ')) }.getOrNull()
        else -> null
    }
    return date?.takeIf { source == historyReplayDayQueueSource(it) }
}

internal fun historyReplayTrackMatches(recorded: TrackIdentity, current: TrackIdentity?): Boolean = when {
    recorded is TrackIdentity.Local -> recorded == current
    recorded is TrackIdentity.Online && current is TrackIdentity.Online ->
        recorded.source == current.source && recorded.id == current.id &&
            (recorded.source == MusicSource.NETEASE.name || !recorded.isFallback && !current.isFallback)
    else -> false
}

enum class HistoryReplayStatus { STARTED, ENQUEUED, FAILED, CANCELLED }

data class HistoryReplayResult(
    val status: HistoryReplayStatus,
    val message: String,
    val songCount: Int = 0,
    val skippedCount: Int = 0,
) {
    val successful: Boolean get() = status == HistoryReplayStatus.STARTED || status == HistoryReplayStatus.ENQUEUED
}

/** Only immutable recording identity/display data crosses the historical playback boundary. */
data class HistoryReplayTrack(
    val eventId: String,
    val identity: TrackIdentity,
    val metadata: ListeningTrackMetadata,
    val durationMs: Long? = null,
)

data class HistoryPlaybackGuard(
    val intentEpoch: Long,
    val queueRequest: Long,
    val listeningGeneration: Long,
    val accountSignature: String = "",
    val hasCurrentQueue: Boolean = true,
    val currentStableKey: String? = null,
)

enum class HistoryResourceFailure { OFFLINE, MISSING_LOCAL, PERMISSION, UNAVAILABLE, INVALID_ID, UNSUPPORTED }

data class HistoryResourceResolution(
    val song: Song? = null,
    val message: String? = null,
    val failure: HistoryResourceFailure? = null,
)

/** Reader returns the complete oldest-first day, or maxEntries + 1 to signal overflow. */
interface HistoryReplayReader {
    suspend fun event(eventId: String, date: LocalDate): HistoryReplayTrack?
    suspend fun day(date: LocalDate, maxEntries: Int): List<HistoryReplayTrack>
    suspend fun currentDeviceScope(): String
}

/** Current-account resolution and exact current-device MediaStore lookup; never a name search. */
interface HistoryReplayResources {
    suspend fun local(mediaStoreId: Long): HistoryResourceResolution
    suspend fun online(song: Song): HistoryResourceResolution
}

interface HistoryReplayPlayback {
    suspend fun captureGuard(): HistoryPlaybackGuard
    suspend fun isCurrent(guard: HistoryPlaybackGuard): Boolean
    suspend fun playSong(guard: HistoryPlaybackGuard, song: Song, stillRequested: () -> Boolean): Boolean
    suspend fun enqueueNext(guard: HistoryPlaybackGuard, song: Song, stillRequested: () -> Boolean): Boolean
    suspend fun playDay(guard: HistoryPlaybackGuard, songs: List<Song>, date: LocalDate, stillRequested: () -> Boolean): Boolean
}

/** Public replay seam. A newer request, UI cancellation or another player intent wins. */
class HistoryReplayEngine(
    private val reader: HistoryReplayReader,
    private val resources: HistoryReplayResources,
    private val playback: HistoryReplayPlayback,
) {
    internal data class Activity(val generation: Long = 0, val pending: Int = 0) {
        val quietGeneration: Long? get() = generation.takeIf { pending == 0 }
    }

    private val requests = MutableStateFlow(Activity())
    internal val activity = requests.asStateFlow()

    fun cancel() { requests.update { it.copy(generation = it.generation + 1) } }

    /** A moved Archive lifecycle edge cannot supersede a newer shared request. */
    internal fun cancelIfStillQuiet(generation: Long): Long? {
        val current = requests.value
        if (current.quietGeneration != generation) return null
        val next = current.copy(generation = generation + 1)
        return next.generation.takeIf { requests.compareAndSet(current, next) }
    }

    /** Reserve synchronously at the ViewModel entry before the replay coroutine is dispatched. */
    internal fun reserve(): Closeable {
        requests.update { it.copy(pending = it.pending + 1) }
        val closed = AtomicBoolean()
        return Closeable {
            if (closed.compareAndSet(false, true)) requests.update { it.copy(pending = it.pending - 1) }
        }
    }

    private suspend fun withRequest(block: suspend (Long) -> HistoryReplayResult): HistoryReplayResult {
        val request = requests.updateAndGet { Activity(it.generation + 1, it.pending + 1) }
        try {
            return block(request.generation)
        } finally {
            requests.update { it.copy(pending = it.pending - 1) }
        }
    }

    suspend fun play(eventId: String, date: LocalDate): HistoryReplayResult = single(eventId, date, false)
    suspend fun enqueueNext(eventId: String, date: LocalDate): HistoryReplayResult = single(eventId, date, true)

    private suspend fun single(eventId: String, date: LocalDate, next: Boolean): HistoryReplayResult = withRequest { request ->
        val guard = playback.captureGuard()
        safely {
            if (next && !guard.hasCurrentQueue) return@safely failed("当前没有播放队列，请先点播歌曲后再加入下一首")
            val track = reader.event(eventId, date) ?: return@safely failed("这条记录已不存在，请刷新历史列表")
            if (!stillCurrent(request, guard)) return@safely cancelled()
            val prepared = prepare(track)
            prepared.song ?: return@safely failed(prepared.message ?: "这首歌暂时无法回听")
            val resolution = resolve(prepared.song)
            if (!stillCurrent(request, guard)) return@safely cancelled()
            val song = resolution.song ?: return@safely failed(resolution.message ?: "这首歌暂时无法回听")
            if (song.stableKey != prepared.song.stableKey) return@safely failed("原来源未返回匹配的歌曲，已保留当前播放")
            val publish = { request == requests.value.generation }
            val accepted = if (next) playback.enqueueNext(guard, song, publish) else playback.playSong(guard, song, publish)
            if (!accepted) return@safely cancelled()
            HistoryReplayResult(
                if (next) HistoryReplayStatus.ENQUEUED else HistoryReplayStatus.STARTED,
                if (next && guard.currentStableKey == song.stableKey) "这首歌已是当前歌曲，已保留当前播放项" else if (next) "已加入下一首，当前播放保持不变" else resolution.message ?: if (song.isTrial) "已按当前账号权益开始试听" else "已从原来源开始回听",
                songCount = 1,
            )
        }
    }

    suspend fun playDay(date: LocalDate): HistoryReplayResult =
        playDay(date) { maxEntries -> reader.day(date, maxEntries) }

    internal suspend fun playDay(
        date: LocalDate,
        readDay: suspend (maxEntries: Int) -> List<HistoryReplayTrack>,
    ): HistoryReplayResult = withRequest { request ->
        val guard = playback.captureGuard()
        safely {
            val entries = readDay(MAX_DAY_QUEUE_ITEMS)
            if (!stillCurrent(request, guard)) return@safely cancelled()
            if (entries.isEmpty()) return@safely failed("这一天没有可回听的逐次记录；旧日汇总不包含歌曲明细")
            if (entries.size > MAX_DAY_QUEUE_ITEMS) return@safely failed("当天记录超过 $MAX_DAY_QUEUE_ITEMS 条，请筛选并逐首回听；当前队列未改变")
            val queue = mutableListOf<Song>()
            val reasons = linkedSetOf<String>()
            var skipped = 0
            var firstResolved = false
            entries.forEach { track ->
                if (!stillCurrent(request, guard)) return@safely cancelled()
                val prepared = prepare(track)
                val target = prepared.song
                if (target == null) {
                    skipped++
                    prepared.message?.let(reasons::add)
                    return@forEach
                }
                // Later online entries retain only identity/display metadata and are freshly
                // resolved by the existing lazy queue when reached, not by a bulk URL request.
                val resolution = if (!firstResolved) resolve(target) else HistoryResourceResolution(target)
                if (!stillCurrent(request, guard)) return@safely cancelled()
                if (resolution.failure == HistoryResourceFailure.OFFLINE) return@safely failed(
                    resolution.message ?: "当前无网络，历史仍可查看；联网后再回听", skipped,
                )
                val playable = resolution.song
                if (playable == null || playable.stableKey != target.stableKey) {
                    skipped++
                    reasons += resolution.message ?: "原来源暂时无法播放部分记录"
                } else {
                    queue += playable
                    firstResolved = true
                }
            }
            if (queue.isEmpty()) return@safely failed(reasons.firstOrNull() ?: "当天没有可播放的记录", skipped)
            if (!stillCurrent(request, guard) || !playback.playDay(guard, queue, date) { request == requests.value.generation }) return@safely cancelled()
            val notice = if (skipped > 0) "；已跳过 $skipped 条：${reasons.take(2).joinToString("；")}" else ""
            HistoryReplayResult(HistoryReplayStatus.STARTED,
                "已按记录先后开始当天回听，共 ${queue.size} 条；后续在线歌曲按当前账号权益解析$notice", queue.size, skipped)
        }
    }

    private suspend fun prepare(track: HistoryReplayTrack): HistoryResourceResolution = when (val identity = track.identity) {
        is TrackIdentity.Local -> if (identity.deviceScopeId != reader.currentDeviceScope()) {
            HistoryResourceResolution(message = "这条本地记录来自另一台设备，请在原设备回听", failure = HistoryResourceFailure.MISSING_LOCAL)
        } else resources.local(identity.mediaStoreId)
        is TrackIdentity.Online -> {
            val pluginId = identity.source.takeIf { it.startsWith("PLUGIN:") }?.removePrefix("PLUGIN:")
                ?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,128}")) }
            val source = if (pluginId != null) MusicSource.PLUGIN
                else MusicSource.entries.firstOrNull { it.name == identity.source && it != MusicSource.LOCAL && it != MusicSource.PLUGIN }
            // NETEASE's Song.id is itself the official numeric ID, even in legacy queue items
            // without remoteId. Other sources may use a UI hash as Song.id and cannot recover it.
            if (source == null || (identity.isFallback && source != MusicSource.NETEASE) || !validReplayId(source, identity.id)) {
                HistoryResourceResolution(message = "记录缺少可核验的原平台歌曲标识，无法安全回听", failure = HistoryResourceFailure.INVALID_ID)
            } else if (source == MusicSource.SPOTIFY) {
                HistoryResourceResolution(message = "${source.displayName}目前不能在松果 SONG 内回听，请在原平台查找", failure = HistoryResourceFailure.UNSUPPORTED)
            } else HistoryResourceResolution(Song(
                id = identity.id.toLongOrNull() ?: identity.id.hashCode().toLong(),
                title = track.metadata.title, artist = track.metadata.artist, album = track.metadata.album,
                albumId = 0, durationMs = track.durationMs?.coerceAtLeast(0) ?: 0,
                path = null, dateAddedSec = 0, track = 0, source = source, remoteId = identity.id, pluginId = pluginId,
                remoteArtworkUrl = track.metadata.coverUri?.takeIf { it.startsWith("https://") || it.startsWith("http://") },
            ))
        }
    }

    private suspend fun resolve(song: Song): HistoryResourceResolution = if (song.isLocal) HistoryResourceResolution(song) else resources.online(song)

    private suspend fun stillCurrent(request: Long, guard: HistoryPlaybackGuard): Boolean {
        currentCoroutineContext().ensureActive()
        return request == requests.value.generation && playback.isCurrent(guard)
    }

    private suspend fun safely(block: suspend () -> HistoryReplayResult): HistoryReplayResult = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { failed("回听暂时无法完成，请重试") }

    private fun failed(message: String, skipped: Int = 0) = HistoryReplayResult(HistoryReplayStatus.FAILED, message, skippedCount = skipped)
    private fun cancelled() = HistoryReplayResult(HistoryReplayStatus.CANCELLED, "已取消回听，保留最新播放操作")

    companion object { const val MAX_DAY_QUEUE_ITEMS = 2_000 }
}

private fun validReplayId(source: MusicSource, id: String): Boolean = when (source) {
    MusicSource.NETEASE, MusicSource.BODIAN -> id.all(Char::isDigit) && (id.toLongOrNull() ?: 0) > 0
    MusicSource.QQ -> id.length in 1..64 && id.all { it.code < 128 && it.isLetterOrDigit() }
    MusicSource.KUGOU -> id.length == 32 && id.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }
    MusicSource.QISHUI -> isQishuiCatalogId(id)
    MusicSource.SPOTIFY, MusicSource.PLUGIN -> id.length in 1..512 && id.isNotBlank()
    else -> false
}

data class HistorySingleQueuePlan(val songs: List<Song>, val startIndex: Int)

/** Explicit single replay reuses an exact existing entry, preserving all other queue items. */
fun planHistorySingleReplay(queue: List<Song>, currentIndex: Int, song: Song): HistorySingleQueuePlan {
    if (song.source == MusicSource.QQ) {
        val existing = qqQueueTrackIndex(queue, song, currentIndex)
        if (existing >= 0) return HistorySingleQueuePlan(queue.toList(), existing)
    } else {
        val existing = if (queue.getOrNull(currentIndex)?.stableKey == song.stableKey) currentIndex
            else queue.indexOfFirst { it.stableKey == song.stableKey }
        if (existing >= 0) return HistorySingleQueuePlan(queue.toMutableList().also { it[existing] = song }, existing)
    }
    val insert = if (queue.isEmpty()) 0 else (currentIndex + 1).coerceIn(0, queue.size)
    return HistorySingleQueuePlan(queue.toMutableList().also { it.add(insert, song) }, insert)
}
