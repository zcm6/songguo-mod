package com.songguomusic.app.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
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
internal const val STREAM_AUDIO_CACHE_KEY_PREFIX = "song-stream-audio:v2:"
private const val AUDIO_CACHE_BYTES = 512L * 1024 * 1024
private const val MAX_TRACK_BYTES = 256L * 1024 * 1024
// Pre-buffer 2.5 MB head (~65s MP3 / ~18-24s FLAC) for instant skip & fast seeking.
private const val PREFETCH_HEAD_BYTES = 2560L * 1024L

internal fun isAudioDiskCacheKey(key: String?): Boolean =
    key != null && (key.startsWith(STREAM_AUDIO_CACHE_KEY_PREFIX) || key.startsWith(NEIGHBOR_AUDIO_CACHE_KEY_PREFIX))

@UnstableApi
private object NeighborAudioDiskCache {
    val writer = Mutex()
    private val activeReaders = ConcurrentHashMap<String, AtomicInteger>()
    private val activePrefetches = ConcurrentHashMap<String, () -> Unit>()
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

    fun registerPrefetch(key: String, cancel: () -> Unit) {
        activePrefetches[key] = cancel
    }

    fun unregisterPrefetch(key: String, cancel: () -> Unit) {
        activePrefetches.remove(key, cancel)
    }

    fun cancelPrefetchFor(key: String) {
        activePrefetches.remove(key)?.invoke()
    }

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

/** The caller provides an already resolved playable resource and an opaque, scoped cache key. */
@UnstableApi
internal suspend fun cacheNeighborAudio(
    context: Context,
    clients: SongHttpClients,
    uri: Uri,
    headers: Map<String, String>,
    cacheKey: String,
): Boolean {
    if (uri.scheme !in setOf("http", "https") || !isAudioDiskCacheKey(cacheKey)) return false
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
                val cancelAction: () -> Unit = {
                    writer.cancel()
                    calls.cancel()
                }
                NeighborAudioDiskCache.registerPrefetch(cacheKey, cancelAction)
                continuation.invokeOnCancellation { cancelAction() }
                val usable = try {
                    runCatching {
                        if (!continuation.isActive || NeighborAudioDiskCache.hasActiveReader(cacheKey)) return@runCatching false
                        // Preserve valid existing spans (e.g. body spans written during live playback);
                        // only clear entries lacking an authoritative total content length.
                        val existingTotal = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                        if (existingTotal !in 1..MAX_TRACK_BYTES) {
                            cache.removeResource(cacheKey)
                        }
                        if (!continuation.isActive) return@runCatching false
                        writer.cache()
                        if (!continuation.isActive) return@runCatching false
                        val authoritativeTotal = observedTotalBytes.get().takeIf { it in 1..MAX_TRACK_BYTES }
                            ?: existingTotal.takeIf { it in 1..MAX_TRACK_BYTES }
                            ?: C.LENGTH_UNSET.toLong()
                        if (authoritativeTotal in 1..MAX_TRACK_BYTES) {
                            val expectedHead = minOf(PREFETCH_HEAD_BYTES, authoritativeTotal)
                            val cachedHead = cache.getCachedBytes(cacheKey, 0L, expectedHead)
                            if (cachedHead < expectedHead) {
                                false
                            } else {
                                val mutations = ContentMetadataMutations()
                                ContentMetadataMutations.setContentLength(mutations, authoritativeTotal)
                                cache.applyContentMetadataMutations(cacheKey, mutations)
                                cache.hasVerifiedHead(cacheKey)
                            }
                        } else {
                            false
                        }
                    }.getOrDefault(false)
                } finally {
                    NeighborAudioDiskCache.unregisterPrefetch(cacheKey, cancelAction)
                }
                if (!usable && !NeighborAudioDiskCache.hasActiveReader(cacheKey)) {
                    val existingTotal = runCatching {
                        ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
                    }.getOrDefault(C.LENGTH_UNSET.toLong())
                    if (existingTotal !in 1..MAX_TRACK_BYTES) {
                        runCatching { cache.removeResource(cacheKey) }
                    }
                }
                continuation.resume(usable)
            }
        }
    }
}

/** Removes a corrupted disk-cache entry so recovery fetches fresh bytes upstream. */
@UnstableApi
internal suspend fun evictNeighborAudioCache(context: Context, cacheKey: String) {
    if (!isAudioDiskCacheKey(cacheKey)) return
    NeighborAudioDiskCache.cancelPrefetchFor(cacheKey)
    NeighborAudioDiskCache.writer.withLock {
        withContext(Dispatchers.IO) {
            if (!NeighborAudioDiskCache.hasActiveReader(cacheKey)) {
                runCatching { NeighborAudioDiskCache.get(context.applicationContext)?.removeResource(cacheKey) }
            }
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

private fun parseAuthoritativeAudioTotalBytes(
    headers: Map<String, List<String>>,
    position: Long,
    openedLength: Long,
): Pair<Long, Boolean> {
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
            ?: openedLength.takeIf { it != C.LENGTH_UNSET.toLong() }
            ?: C.LENGTH_UNSET.toLong()
        else -> C.LENGTH_UNSET.toLong()
    }
    val cacheable = totalBytes in 1..MAX_TRACK_BYTES &&
        !CacheControl.parse(cacheHeaders).noStore &&
        contentType !in nonAudioResponseTypes &&
        position <= MAX_TRACK_BYTES &&
        (openedLength == C.LENGTH_UNSET.toLong() || openedLength <= MAX_TRACK_BYTES - position)
    return totalBytes to cacheable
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
        val (totalBytes, cacheable) = parseAuthoritativeAudioTotalBytes(upstream.responseHeaders, position, length)
        if (totalBytes > MAX_TRACK_BYTES) {
            throw IOException("音频超过预缓存上限")
        }
        if (!cacheable) {
            // TeeDataSource has not opened its sink yet, so this response cannot touch disk.
            throw IOException("音频不适合预缓存")
        }
        onAuthoritativeTotalBytes(totalBytes)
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

/**
 * Wraps live playback's upstream [DataSource] so write-through caching ONLY writes spans when the
 * server supplies an authoritative total document length (`Content-Range` or `Content-Length`) and
 * cacheable audio headers—making truncated `exo_len` cache poisoning structurally impossible while
 * letting every played/buffered second persist automatically for instant seeking & track revisits!
 */
@UnstableApi
private class WriteThroughValidatedUpstream(
    private val upstream: DataSource,
    private val cache: SimpleCache,
    private val cacheKey: String,
    private val allowDiskWrite: AtomicBoolean,
) : DataSource by upstream {
    private var requestUri: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        requestUri = dataSpec.uri
        allowDiskWrite.set(false)
        val length = upstream.open(dataSpec)
        val (parsedTotal, cacheable) = parseAuthoritativeAudioTotalBytes(
            upstream.responseHeaders, dataSpec.position, length,
        )
        val recordedTotal = runCatching { ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey)) }
            .getOrDefault(C.LENGTH_UNSET.toLong())
        // If two CDN mirrors serve different file lengths for the same track key, never overwrite
        // `exo_len` or splice spans across mismatched encodings (which corrupts mid-track playback).
        val lengthMismatch = recordedTotal in 1..MAX_TRACK_BYTES &&
            parsedTotal in 1..MAX_TRACK_BYTES &&
            recordedTotal != parsedTotal
        val knownTotal = when {
            lengthMismatch -> C.LENGTH_UNSET.toLong()
            parsedTotal in 1..MAX_TRACK_BYTES -> parsedTotal
            else -> recordedTotal
        }
        val canPersist = !lengthMismatch && (cacheable || (dataSpec.position > 0L && knownTotal in 1..MAX_TRACK_BYTES &&
            length > 0L && dataSpec.position + length <= knownTotal))
        if (canPersist && knownTotal in 1..MAX_TRACK_BYTES) {
            allowDiskWrite.set(true)
            runCatching {
                if (recordedTotal != knownTotal) {
                    val mutations = ContentMetadataMutations()
                    ContentMetadataMutations.setContentLength(mutations, knownTotal)
                    cache.applyContentMetadataMutations(cacheKey, mutations)
                }
            }
            if (length == C.LENGTH_UNSET.toLong()) {
                return (knownTotal - dataSpec.position).coerceAtLeast(0L)
            }
        }
        return length
    }

    override fun getUri(): Uri? = requestUri
}

/** No-ops disk writes whenever [allowDiskWrite] is `false` (e.g. non-cacheable or unknown-length streams). */
@UnstableApi
private class GuardedAudioCacheDataSink(
    private val delegate: DataSink,
    private val allowDiskWrite: AtomicBoolean,
) : DataSink {
    private var active = false

    override fun open(dataSpec: DataSpec) {
        if (!allowDiskWrite.get()) {
            active = false
            return
        }
        delegate.open(dataSpec)
        active = true
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (active) delegate.write(buffer, offset, length)
    }

    override fun close() {
        if (active) {
            active = false
            delegate.close()
        }
    }
}

private val nonAudioResponseTypes = setOf(
    "text/html", "application/json", "text/plain", "application/dash+xml", "application/vnd.apple.mpegurl",
    "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl",
)

@UnstableApi
internal fun neighborCachedPlaybackSource(context: Context, key: String, upstream: DataSource.Factory): DataSource.Factory =
    DataSource.Factory { NeighborPlaybackDataSource(context.applicationContext, key, upstream) }

/**
 * Read + write-through streaming disk cache [DataSource]:
 * - Serves already-cached spans (from current play, earlier seeks, Next->Prev revisits, or neighbor
 *   prefetch) directly from local disk in <1 ms.
 * - Transparently writes newly downloaded spans to [SimpleCache] while streaming (zero extra network
 *   traffic), cancelling any competing background prefetch for the same key so seeks never stall.
 */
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
        val cache = if (cacheFailed || dataSpec.key != key || !isAudioDiskCacheKey(key)) null else {
            NeighborAudioDiskCache.get(context)
        }
        if (cache == null) return openUpstream(dataSpec)
        // Cancel any competing background prefetch for this exact track so live playback/seeking
        // immediately gets lock-free cache access and full network bandwidth.
        NeighborAudioDiskCache.cancelPrefetchFor(key)
        NeighborAudioDiskCache.acquireReader(key)
        holdingReaderLock = true
        val allowDiskWrite = AtomicBoolean(false)
        val rawSinkFactory = CacheDataSink.Factory()
            .setCache(cache)
            .setFragmentSize(2L * 1024 * 1024)
        val source = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory {
                WriteThroughValidatedUpstream(upstream.createDataSource(), cache, key, allowDiskWrite)
            }
            .setCacheWriteDataSinkFactory {
                GuardedAudioCacheDataSink(rawSinkFactory.createDataSink(), allowDiskWrite)
            }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
        fromCache = true
        return try {
            openSource(source, dataSpec)
        } catch (error: IOException) {
            val httpError = generateSequence<Throwable>(error) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()
            // Never retry an expired signed CDN URL (401/403/404/410) a second time on the same
            // stale URL; let SongLoadErrorHandlingPolicy trigger immediate URL refresh instead.
            if (httpError != null && httpError.responseCode in setOf(401, 403, 404, 410)) {
                close()
                throw error
            }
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
