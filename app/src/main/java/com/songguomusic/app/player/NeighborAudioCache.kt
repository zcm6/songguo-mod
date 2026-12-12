package com.songguomusic.app.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.songguomusic.app.network.SongHttpClients
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Headers
import okhttp3.Request

internal const val NEIGHBOR_AUDIO_CACHE_KEY_PREFIX = "song-neighbor-audio:v1:"
private const val AUDIO_CACHE_BYTES = 384L * 1024 * 1024
private const val MAX_TRACK_BYTES = 96L * 1024 * 1024
// Pre-buffer 1.5 MB head (~35s MP3 / ~12s FLAC) for near-instant skip without downloading whole 40MB+ tracks.
private const val PREFETCH_HEAD_BYTES = 1536L * 1024L
private const val PREFETCH_MIN_USABLE_BYTES = 64L * 1024L

@UnstableApi
private object NeighborAudioDiskCache {
    val writer = Mutex()
    private val activeReaders = ConcurrentHashMap<String, AtomicInteger>()
    private var cache: SimpleCache? = null

    fun acquireReader(key: String) {
        activeReaders.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
    }

    fun releaseReader(key: String) {
        val counter = activeReaders[key] ?: return
        if (counter.decrementAndGet() <= 0) {
            activeReaders.remove(key, counter)
        }
    }

    fun hasActiveReader(key: String): Boolean = (activeReaders[key]?.get() ?: 0) > 0

    @Synchronized
    fun get(context: Context): SimpleCache? = runCatching {
        val instance = cache ?: SimpleCache(
            File(context.cacheDir, "neighbor-audio-v1"),
            LeastRecentlyUsedCacheEvictor(AUDIO_CACHE_BYTES),
            StandaloneDatabaseProvider(context),
        ).also { cache = it }
        instance.checkInitialization()
        instance
    }.getOrNull()
}

@UnstableApi
private fun SimpleCache.hasWholeTrack(key: String): Boolean {
    val bytes = ContentMetadata.getContentLength(getContentMetadata(key))
    return bytes in 1..MAX_TRACK_BYTES && isCached(key, 0, bytes)
}

@UnstableApi
private fun SimpleCache.hasVerifiedHead(key: String): Boolean {
    if (hasWholeTrack(key)) return true
    val knownTotal = ContentMetadata.getContentLength(getContentMetadata(key))
    if (knownTotal !in 1..MAX_TRACK_BYTES) return false
    val required = minOf(PREFETCH_HEAD_BYTES, knownTotal)
    return getCachedBytes(key, 0, required) >= required
}

@UnstableApi
private fun SimpleCache.hasUsableHead(key: String): Boolean = hasVerifiedHead(key)

/** The caller provides an already resolved playable resource and an opaque, scoped cache key. */
@UnstableApi
internal suspend fun cacheNeighborAudio(
    context: Context,
    clients: SongHttpClients,
    uri: Uri,
    headers: Map<String, String>,
    cacheKey: String,
): Boolean {
    if (uri.scheme !in setOf("http", "https") || !cacheKey.startsWith(NEIGHBOR_AUDIO_CACHE_KEY_PREFIX)) return false
    return NeighborAudioDiskCache.writer.withLock {
        withContext(Dispatchers.IO) {
            val cache = NeighborAudioDiskCache.get(context.applicationContext) ?: return@withContext false
            val alreadyCached = runCatching { cache.hasVerifiedHead(cacheKey) }.getOrElse {
                if (!NeighborAudioDiskCache.hasActiveReader(cacheKey)) {
                    runCatching { cache.removeResource(cacheKey) }
                }
                return@withContext false
            }
            if (alreadyCached) return@withContext true
            if (NeighborAudioDiskCache.hasActiveReader(cacheKey)) return@withContext false

            suspendCancellableCoroutine { continuation ->
                val calls = NeighborDownloadCalls(scopedPlaybackRequestClient(clients, headers.keys))
                val http = OkHttpDataSource.Factory(calls).setDefaultRequestProperties(headers)
                val observedTotalBytes = AtomicReference<Long>(C.LENGTH_UNSET.toLong())
                val source = CacheDataSource.Factory().setCache(cache)
                    .setUpstreamDataSourceFactory {
                        NeighborDownloadSource(http.createDataSource()) { total ->
                            if (total in 1..MAX_TRACK_BYTES) observedTotalBytes.set(total)
                        }
                    }
                    .setCacheWriteDataSinkFactory(CacheDataSink.Factory().setCache(cache)
                        .setFragmentSize(2L * 1024 * 1024))
                    .createDataSourceForDownloading()
                val request = DataSpec.Builder().setUri(uri).setKey(cacheKey)
                    .setPosition(0L)
                    .setLength(PREFETCH_HEAD_BYTES)
                    .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build()
                val writer = CacheWriter(source, request, ByteArray(64 * 1024), null)
                continuation.invokeOnCancellation {
                    writer.cancel()
                    calls.cancel()
                }
                val usable = runCatching {
                    // A new attempt should never splice an expired partial response into this track.
                    if (NeighborAudioDiskCache.hasActiveReader(cacheKey)) return@runCatching false
                    cache.removeResource(cacheKey)
                    writer.cache()
                    val authoritativeTotal = observedTotalBytes.get()
                    if (authoritativeTotal in 1..MAX_TRACK_BYTES) {
                        val expectedHead = minOf(PREFETCH_HEAD_BYTES, authoritativeTotal)
                        val cachedHead = cache.getCachedBytes(cacheKey, 0L, expectedHead)
                        // Reject premature upstream EOF before expectedHead; otherwise CacheDataSource
                        // would persist a truncated exo_len and cut playback off early with no error.
                        if (cachedHead < expectedHead) {
                            false
                        } else {
                            // Persist the true document size so ExoPlayer extractors get exact length
                            // instead of C.LENGTH_UNSET (enabling accurate seeking & duration).
                            val mutations = ContentMetadataMutations()
                            ContentMetadataMutations.setContentLength(mutations, authoritativeTotal)
                            cache.applyContentMetadataMutations(cacheKey, mutations)
                            cache.hasVerifiedHead(cacheKey)
                        }
                    } else {
                        // Without an authoritative Content-Range / Content-Length total size, never
                        // retain a partial prefetch that could poison exo_len on playback.
                        false
                    }
                }.getOrDefault(false)
                if (!usable && !NeighborAudioDiskCache.hasActiveReader(cacheKey)) {
                    runCatching { cache.removeResource(cacheKey) }
                }
                continuation.resume(usable)
            }
        }
    }
}

/** Removes an expired or poisoned partial disk-cache entry so recovery fetches fresh bytes upstream. */
@UnstableApi
internal suspend fun evictNeighborAudioCache(context: Context, cacheKey: String) {
    if (!cacheKey.startsWith(NEIGHBOR_AUDIO_CACHE_KEY_PREFIX)) return
    NeighborAudioDiskCache.writer.withLock {
        withContext(Dispatchers.IO) {
            runCatching { NeighborAudioDiskCache.get(context.applicationContext)?.removeResource(cacheKey) }
        }
    }
}

/**
 * Copies already-cached bytes from local [SimpleCache] into a temporary file for fast offline
 * acoustic analysis with zero extra network traffic. Returns `null` if the entry is not cached.
 */
@UnstableApi
internal suspend fun copyCachedAudioPrefixToTempFile(
    context: Context,
    cacheKey: String,
    maxBytes: Long = PREFETCH_HEAD_BYTES,
): File? {
    if (!cacheKey.startsWith(NEIGHBOR_AUDIO_CACHE_KEY_PREFIX)) return null
    return withContext(Dispatchers.IO) {
        val cache = NeighborAudioDiskCache.get(context.applicationContext) ?: return@withContext null
        val cachedBytes = runCatching { cache.getCachedBytes(cacheKey, 0L, maxBytes) }.getOrDefault(0L)
        if (cachedBytes < PREFETCH_MIN_USABLE_BYTES) return@withContext null
        val spans = runCatching { cache.getCachedSpans(cacheKey) }.getOrNull() ?: return@withContext null
        val tmpDir = File(context.cacheDir, "smart-mix-tmp").apply { mkdirs() }
        val tmpFile = File.createTempFile("edge_", ".bin", tmpDir)
        var written = 0L
        val success = runCatching {
            tmpFile.outputStream().use { out ->
                val buf = ByteArray(32 * 1024)
                var expectedPos = 0L
                for (span in spans) {
                    if (!span.isCached) continue
                    val spanFile = span.file ?: continue
                    if (span.position > expectedPos) break
                    val skip = (expectedPos - span.position).coerceAtLeast(0L)
                    val available = (span.length - skip).coerceAtLeast(0L)
                    if (available <= 0L) continue
                    val toCopy = minOf(available, maxBytes - written)
                    if (toCopy <= 0L) break
                    spanFile.inputStream().use { input ->
                        if (skip > 0L) input.skip(skip)
                        var remaining = toCopy
                        while (remaining > 0L) {
                            val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            remaining -= read
                            written += read
                            expectedPos += read
                        }
                    }
                    if (written >= maxBytes) break
                }
            }
            written >= PREFETCH_MIN_USABLE_BYTES
        }.getOrDefault(false)
        if (success) tmpFile else {
            runCatching { tmpFile.delete() }
            null
        }
    }
}

private class NeighborDownloadCalls(private val delegate: Call.Factory) : Call.Factory {
    private val cancelled = AtomicBoolean()
    private val current = AtomicReference<Call?>()

    override fun newCall(request: Request): Call = delegate.newCall(request).also { call ->
        current.set(call)
        if (cancelled.get()) call.cancel()
    }

    fun cancel() {
        cancelled.set(true)
        current.get()?.cancel()
    }
}

@UnstableApi
private class NeighborDownloadSource(
    private val upstream: DataSource,
    private val onAuthoritativeTotalBytes: (Long) -> Unit = {},
) : DataSource by upstream {
    private var requestUri: Uri? = null
    private var position = 0L

    override fun open(dataSpec: DataSpec): Long {
        requestUri = dataSpec.uri
        position = dataSpec.position
        val length = upstream.open(dataSpec)
        val headers = upstream.responseHeaders
        val cacheHeaders = Headers.Builder().apply {
            for ((name, values) in headers) {
                if (name.equals("Cache-Control", ignoreCase = true) || name.equals("Pragma", ignoreCase = true)) {
                    values.forEach { addUnsafeNonAscii(name, it) }
                }
            }
        }.build()
        val contentType = headers.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
            ?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase()
        val contentRange = headers.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
            ?.value?.firstOrNull()
        val contentLengthHeader = headers.entries.firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
            ?.value?.firstOrNull()
        val totalBytes = when {
            !contentRange.isNullOrBlank() -> HttpUtil.getDocumentSize(contentRange)
            position == 0L -> contentLengthHeader?.toLongOrNull()
                ?: length.takeIf { it != C.LENGTH_UNSET.toLong() }
                ?: C.LENGTH_UNSET.toLong()
            else -> C.LENGTH_UNSET.toLong()
        }
        if (totalBytes > MAX_TRACK_BYTES) {
            throw IOException("音频超过预缓存上限")
        }
        if (CacheControl.parse(cacheHeaders).noStore || contentType in nonAudioResponseTypes ||
            position > MAX_TRACK_BYTES || length > MAX_TRACK_BYTES - position) {
            // TeeDataSource has not opened its sink yet, so this response cannot touch disk.
            throw IOException("音频不适合预缓存")
        }
        if (totalBytes > 0L) onAuthoritativeTotalBytes(totalBytes)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        if (read > 0) {
            position += read
            if (position > MAX_TRACK_BYTES) throw IOException("音频超过预缓存上限")
        }
        return read
    }

    // CacheDataSource compares this with the request before recording a redirected URI.
    override fun getUri(): Uri? = requestUri
}

private val nonAudioResponseTypes = setOf(
    "text/html", "application/json", "text/plain", "application/dash+xml", "application/vnd.apple.mpegurl",
    "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl",
)

@UnstableApi
internal fun neighborCachedPlaybackSource(context: Context, key: String, upstream: DataSource.Factory): DataSource.Factory =
    DataSource.Factory { NeighborPlaybackDataSource(context.applicationContext, key, upstream) }

/** Opens on the playback loader thread. A cache miss does not wait for a prefetch writer. */
@UnstableApi
private class NeighborPlaybackDataSource(
    private val context: Context,
    private val key: String,
    private val upstream: DataSource.Factory,
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var active: DataSource? = null
    private var request: DataSpec? = null
    private var bytesRead = 0L
    private var fromCache = false
    private var cacheFailed = false
    private var holdingReaderLock = false

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.add(transferListener)
        active?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        request = dataSpec
        bytesRead = 0L
        val cache = if (cacheFailed || dataSpec.key != key) null else {
            NeighborAudioDiskCache.get(context)?.takeIf { runCatching { it.hasVerifiedHead(key) }.getOrDefault(false) }
        }
        if (cache == null) return openUpstream(dataSpec)
        NeighborAudioDiskCache.acquireReader(key)
        holdingReaderLock = true
        val source = CacheDataSource.Factory().setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
        fromCache = true
        return try {
            openSource(source, dataSpec)
        } catch (_: IOException) {
            fallbackToUpstream(dataSpec)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = try {
            checkNotNull(active).read(buffer, offset, length)
        } catch (error: IOException) {
            if (!fromCache) throw error
            val data = checkNotNull(request)
            if (data.length != C.LENGTH_UNSET.toLong() && bytesRead >= data.length) return C.RESULT_END_OF_INPUT
            fallbackToUpstream(data.subrange(bytesRead))
            checkNotNull(active).read(buffer, offset, length)
        }
        if (read > 0) bytesRead += read
        return read
    }

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = active?.responseHeaders.orEmpty()

    override fun close() {
        try {
            active?.close()
        } finally {
            active = null
            fromCache = false
            request = null
            if (holdingReaderLock) {
                holdingReaderLock = false
                NeighborAudioDiskCache.releaseReader(key)
            }
        }
    }

    private fun openSource(source: DataSource, data: DataSpec): Long {
        active = source
        listeners.forEach(source::addTransferListener)
        return source.open(data)
    }

    private fun openUpstream(data: DataSpec): Long = openSource(upstream.createDataSource(), data)

    private fun fallbackToUpstream(data: DataSpec): Long {
        cacheFailed = true
        fromCache = false
        runCatching { active?.close() }
        if (holdingReaderLock) {
            holdingReaderLock = false
            NeighborAudioDiskCache.releaseReader(key)
        }
        return openUpstream(data)
    }
}
