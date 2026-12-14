package com.songguomusic.app.player.fusion

import android.media.MediaDataSource
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.remote.allowsAccountScopedMediaTools
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.player.scopedPlaybackRequestClient
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

// Long, high-rate masters can exceed 256 MiB. File length is not a download budget:
// the source still reads at most MAX_PAGES bounded ranges for one edge.
private const val MAX_FILE = 1024L * 1024 * 1024
private const val MAX_PAGES = 32
private val contentRange = Regex("""bytes[ \t]+([0-9]+)-([0-9]+)/([0-9]+)""", RegexOption.IGNORE_CASE)

/** Only use the current full-quality resolution. Never request an API cookie or change source. */
internal fun neteaseFusionUrl(song: Song): HttpUrl? {
    if (song.source != MusicSource.NETEASE || song.durationMs <= 0L || song.isTrial ||
        !song.allowsAccountScopedMediaTools || song.resolvedPlaybackQuality == null ||
        song.qishuiPlayback != null || !song.externalPlaybackUri.isNullOrBlank()) return null
    val url = song.remoteStreamUrl?.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    if (url.encodedPath.substringAfterLast('.', "").lowercase() in
        setOf("m3u", "m3u8", "mpd", "ism", "isml")) return null
    // The Netease resolver supplies signed media URLs, never account credentials.
    if (song.remoteHeaders.keys.any { it.equals("Cookie", true) || it.equals("Authorization", true) ||
            it.equals("Proxy-Authorization", true) || it.equals("Host", true) }) return null
    return url
}

/** Fail closed on partial, ignored or inconsistent ranges. */
internal fun neteaseRangeTotal(header: String?, start: Long, requestedEnd: Long, known: Long): Long? {
    val m = contentRange.matchEntire(header?.trim() ?: return null) ?: return null
    val first = m.groupValues[1].toLongOrNull() ?: return null
    val last = m.groupValues[2].toLongOrNull() ?: return null
    val total = m.groupValues[3].toLongOrNull() ?: return null
    return total.takeIf {
        it in 1..MAX_FILE && (known < 0 || known == it) && first == start &&
            first <= last && last == minOf(requestedEnd, it-1)
    }
}

/** One decoder's short-lived range pages. Both the LRU and the request budget are per edge. */
internal class NeteasePageWindow(compact: Boolean) {
    val pageBytes = (if (compact) 512 else 768) * 1024
    private val capacity = if (compact) 2 else 3
    private val pages = LinkedHashMap<Long, ByteArray>(4, .75f, true)
    private var requests = 0

    // Called under the MediaDataSource read lock. Once evicted, a page cannot still be
    // in use: the extractor receives a copy, never a reference to this buffer.
    fun page(start: Long, fetch: (Long, ByteArray?) -> ByteArray): ByteArray {
        pages[start]?.let { return it }
        if (++requests > MAX_PAGES) throw IOException("超出分析窗口")
        val recycled = if (pages.size >= capacity) pages.remove(pages.keys.first()) else null
        return fetch(start, recycled).also { pages[start] = it }
    }
}

/** Never persist or share original audio ranges with the playback cache. */
private class NeteaseRangeSource(
    private val client: OkHttpClient,
    private val request: Request,
    compact: Boolean,
) : MediaDataSource() {
    private val closed = AtomicBoolean()
    private val inFlight = AtomicReference<Call?>()
    private val pages = NeteasePageWindow(compact)
    private val fetchPage = ::fetch
    @Volatile var readFailed = false
        private set
    private var version: String? = null
    @Volatile private var total = -1L

    private fun checkOpen() {
        if (closed.get() || Thread.currentThread().isInterrupted) throw IOException("音频分析已取消")
    }

    @Synchronized
    fun prime() {
        pages.page(0L, fetchPage)
    }

    override fun getSize(): Long = total

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= total) return -1
        checkOpen()
        try {
            var copied = 0
            while (copied < size && position + copied < total) {
                val at = position + copied
                val start = (at / pages.pageBytes) * pages.pageBytes
                val page = pages.page(start, fetchPage)
                val from = (at - start).toInt()
                val n = minOf(size-copied, page.size-from)
                page.copyInto(buffer, offset+copied, from, from+n)
                copied += n
            }
            return copied
        } catch (_: Exception) {
            readFailed = true
            close()
            throw IOException("网易云片段读取失败")
        }
    }

    private fun fetch(start: Long, recycled: ByteArray?): ByteArray {
        checkOpen()
        val end = minOf(start + pages.pageBytes - 1L, if (total > 0) total-1 else Long.MAX_VALUE)
        val call = client.newCall(request.newBuilder().header("Range", "bytes=$start-$end").build())
        inFlight.set(call)
        try {
            checkOpen()
            call.execute().use { reply ->
                val length = neteaseRangeTotal(reply.header("Content-Range"), start, end, total)
                val mime = reply.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                if (reply.code != 206 || length == null ||
                    !reply.header("Content-Encoding").orEmpty().ifBlank { "identity" }.equals("identity", true) ||
                    mime?.startsWith("text/") == true || mime == "application/json" ||
                    mime == "application/vnd.apple.mpegurl" || mime == "application/dash+xml") {
                    throw IOException("无可用的音频范围")
                }
                val identity = reply.header("ETag") ?: reply.header("Last-Modified")
                if (total > 0 && version != identity) throw IOException("音频已更新")
                version = identity
                total = length
                val required = (minOf(end+1, total) - start).toInt()
                // Never expose stale bytes on a short final page.
                val bytes = recycled?.takeIf { it.size == required } ?: ByteArray(required)
                val body = checkNotNull(reply.body)
                if (body.contentLength() >= 0L && body.contentLength() != bytes.size.toLong()) {
                    throw IOException("音频片段长度不一致")
                }
                val input = body.byteStream()
                var filled = 0
                while (filled < bytes.size) {
                    checkOpen()
                    val count = input.read(bytes, filled, bytes.size-filled)
                    if (count <= 0) throw IOException("音频片段不完整")
                    filled += count
                }
                return bytes
            }
        } finally {
            inFlight.compareAndSet(call, null)
        }
    }

    // Do not take the read lock here. Cancellation must be able to unblock a network read.
    override fun close() {
        closed.set(true)
        inFlight.getAndSet(null)?.cancel()
    }
}

private suspend fun decodeNeteaseEdge(
    clients: SongHttpClients, song: Song, url: HttpUrl, tail: Boolean, compact: Boolean,
): TrackClip = coroutineScope {
    val client = scopedPlaybackRequestClient(clients, song.remoteHeaders.keys).newBuilder()
        .callTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    val request = Request.Builder().url(url).apply {
        song.remoteHeaders.forEach { (name, value) -> header(name, value) }
        header("Accept-Encoding", "identity")
    }.build()
    val source = NeteaseRangeSource(client, request, compact)
    // Native extractor reads may run on a different thread from the decoder.
    // Interrupting the worker alone would leave an in-flight call alive.
    val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { source.close() }
    }
    try {
        runInterruptible {
            source.prime()
            LocalAudio.decode(source, tail, compact).also {
                // Some extractors report an underlying read error as end of stream.
                check(!source.readFailed && abs(it.durationSec*1000 - song.durationMs) < 1500.0)
            }
        }
    } finally {
        source.close()
        cancellation.cancel()
    }
}

internal suspend fun decodeNeteaseClip(
    httpClients: SongHttpClients,
    song: Song,
    tail: Boolean,
    compact: Boolean = false,
): TrackClip = withContext(Dispatchers.IO) {
    val url = requireNotNull(neteaseFusionUrl(song))
    try {
        decodeNeteaseEdge(httpClients, song, url, tail, compact)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        ensureActive()
        // OkHttp exceptions can contain URLs. Keep failures opaque to observers.
        throw IOException("网易云音频窗口不可用")
    }
}
