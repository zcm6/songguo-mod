package com.songguomusic.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil3.asDrawable
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import com.songguomusic.app.visual.immersive.stageArtworkTint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A bounded freshness check. Expiring an entry does not remove the underlying value. */
internal class RecentAccessIndex<K : Any>(
    private val maxEntries: Int,
    private val maxAgeMs: Long,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val guard = Any()
    private val entries = LinkedHashMap<K, Long>()

    init {
        require(maxEntries > 0 && maxAgeMs > 0)
    }

    val size: Int get() = synchronized(guard) {
        expire(nowMs())
        entries.size
    }

    fun isRecent(key: K): Boolean = synchronized(guard) {
        expire(nowMs())
        key in entries
    }

    fun mark(key: K) {
        synchronized(guard) {
            val now = nowMs()
            expire(now)
            // Writes, rather than checks, determine recency and expiration.
            entries.remove(key)
            entries[key] = now
            if (entries.size > maxEntries) entries.remove(entries.keys.first())
        }
    }

    fun removeAll(predicate: (K) -> Boolean) {
        synchronized(guard) { entries.keys.removeAll(predicate) }
    }

    private fun expire(now: Long) {
        entries.values.removeAll { now - it !in 0 until maxAgeMs }
    }
}

/** Small successful-result cache: one loader per key, without serializing unrelated keys. */
internal class SuspendingLruCache<K : Any, V : Any>(
    private val capacity: Int,
    private val maxAgeMs: Long,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class Value<V>(val data: V, val storedAt: Long)
    private class Lane(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val guard = Any()
    private val values = LinkedHashMap<K, Value<V>>(capacity, 0.75f, true)
    private val lanes = mutableMapOf<K, Lane>()

    init {
        require(capacity > 0 && maxAgeMs > 0)
    }

    private fun cached(key: K): V? = synchronized(guard) {
        val value = values[key] ?: return@synchronized null
        if (nowMs() - value.storedAt in 0 until maxAgeMs) value.data else {
            values.remove(key)
            null
        }
    }

    fun peek(key: K): V? = cached(key)

    fun removeAll(predicate: (K) -> Boolean) {
        synchronized(guard) { values.keys.removeAll(predicate) }
    }

    fun put(key: K, value: V) {
        synchronized(guard) {
            values[key] = Value(value, nowMs())
            while (values.size > capacity) values.remove(values.keys.first())
        }
    }

    suspend fun getOrLoad(key: K, load: suspend () -> V?): V? {
        cached(key)?.let { return it }
        val lane = synchronized(guard) { lanes.getOrPut(key) { Lane() }.also { it.users++ } }
        try {
            return lane.mutex.withLock {
                cached(key)?.let { return@withLock it }
                // Null, failure and cancellation are not cached; a later request can retry.
                load()?.also { value ->
                    synchronized(guard) {
                        values[key] = Value(value, nowMs())
                        while (values.size > capacity) values.remove(values.keys.first())
                    }
                }
            }
        } finally {
            synchronized(guard) {
                if (--lane.users == 0) lanes.remove(key)
            }
        }
    }
}

/** Only public, unsigned artwork CDN URLs are resized. Unknown URLs keep their exact identity. */
internal data class ArtworkRequestPlan(val original: String, val download: String) {
    val resized: Boolean get() = original != download
}

internal val neteaseArtworkHost = Regex("p[0-9]+\\.music\\.126\\.net", RegexOption.IGNORE_CASE)
internal val neteaseArtworkExt = Regex(".+\\.(jpg|jpeg|png|webp)", RegexOption.IGNORE_CASE)
private val neteaseArtworkParamSize = Regex("([0-9]+)y([0-9]+)")
internal val qqArtworkPath = Regex("(/music/photo_new/T00[12]R)([0-9]+)x([0-9]+)(M000[A-Za-z0-9_]+\\.jpg)")
internal val kugouArtworkPath = Regex("(/(?:stdmusic|uploadpic/(?:softhead|albumcover|head)))/([0-9]+)/(.+\\.(?:jpg|jpeg|png|webp))", RegexOption.IGNORE_CASE)
internal val kugouArtworkHosts = setOf("imge.kugou.com", "imgessl.kugou.com", "singerimg.kugou.com")

internal fun artworkRequestPlan(source: String, requestedSidePx: Int?): ArtworkRequestPlan {
    val unchanged = ArtworkRequestPlan(source, source)
    val url = source.toHttpUrlOrNull() ?: return unchanged
    if (url.scheme != "https" || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.port != 443 || url.fragment != null || requestedSidePx == null || requestedSidePx <= 0
    ) return unchanged
    val pixels = requestedSidePx
    val path = url.encodedPath
    val resized = when {
        neteaseArtworkHost.matches(url.host) && neteaseArtworkExt.matches(path) -> {
            // Do not remove tokens, crop instructions, version parameters or unknown query fields.
            if (url.queryParameterNames.any { it != "param" } || url.queryParameterValues("param").size > 1) return unchanged
            val existing = url.queryParameter("param")
            val maxSize = existing?.let {
                val match = neteaseArtworkParamSize.matchEntire(it) ?: return unchanged
                if (match.groupValues[1] != match.groupValues[2]) return unchanged
                match.groupValues[1].toIntOrNull() ?: return unchanged
            }
            val side = when {
                pixels <= 160 -> 160 // Dense daily mosaics still receive at least their layout pixels.
                pixels <= 300 -> 300
                pixels <= 600 -> 600
                else -> return unchanged // Keep large artwork and immersive rendering sharp.
            }
            if (maxSize != null && maxSize <= side) return unchanged
            url.newBuilder().setQueryParameter("param", "${side}y$side").build().toString()
        }
        url.host == "y.gtimg.cn" && url.query == null -> {
            val match = qqArtworkPath.matchEntire(path) ?: return unchanged
            val originalSize = match.groupValues[2].toIntOrNull() ?: return unchanged
            if (match.groupValues[2] != match.groupValues[3] || pixels > 300 || originalSize <= 300) return unchanged
            url.newBuilder().encodedPath("${match.groupValues[1]}300x300${match.groupValues[4]}").build().toString()
        }
        url.host in kugouArtworkHosts && url.query == null -> {
            val match = kugouArtworkPath.matchEntire(path) ?: return unchanged
            val originalSize = match.groupValues[2].toIntOrNull() ?: return unchanged
            val side = when {
                pixels <= 240 -> 240
                pixels <= 480 -> 480
                else -> return unchanged
            }
            if (originalSize <= side) return unchanged
            url.newBuilder().encodedPath("${match.groupValues[1]}/$side/${match.groupValues[3]}").build().toString()
        }
        else -> return unchanged
    }
    return ArtworkRequestPlan(source, resized)
}

private const val PALETTE_SAMPLE_SIZE = 192
private val artworkStageTints = SuspendingLruCache<String, Int>(32, 10 * 60_000L)
private val artworkPalettes = SuspendingLruCache<String, Palette>(32, 10 * 60_000L)

/** Share analysis across MiniPlayer, Now Playing and glass cards; never retain full bitmaps. */
suspend fun loadArtworkPalette(context: Context, uri: Uri): Palette? = withContext(Dispatchers.IO) {
    artworkPalettes.getOrLoad(uri.toString()) {
        withReadOnlyArtworkBitmap(context.applicationContext, uri, PALETTE_SAMPLE_SIZE) { bitmap ->
            Palette.from(bitmap).generate()
        }
    }
}

/**
 * Borrow Coil's decoded software ARGB_8888 bitmap directly for read-only analysis when available,
 * avoiding an extra pixel copy. Only temporary conversions/renders are recycled.
 */
private suspend fun <T> withReadOnlyArtworkBitmap(
    context: Context,
    uri: Uri,
    sampleSize: Int = PALETTE_SAMPLE_SIZE,
    block: (Bitmap) -> T,
): T? {
    val request = ImageRequest.Builder(context)
        .data(ArtworkRequest(uri))
        .size(sampleSize)
        .scale(Scale.FIT)
        .precision(Precision.EXACT)
        .allowHardware(false)
        .build()
    val result = context.imageLoader.execute(request) as? SuccessResult ?: return null
    val drawable = result.image.asDrawable(context.resources)
    if (drawable is BitmapDrawable) {
        val shared = drawable.bitmap
        if (!shared.isRecycled && shared.config == Bitmap.Config.ARGB_8888) {
            return block(shared)
        }
        val copy = shared.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        return try {
            block(copy)
        } finally {
            copy.recycle()
        }
    }
    val rendered = drawable.toBitmap(config = Bitmap.Config.ARGB_8888)
    return try {
        block(rendered)
    } finally {
        rendered.recycle()
    }
}

/**
 * 封面采样支持 MediaStore content:// 与在线 https://。取色沿用默认 FIT，
 * 清晰贴图可指定 FILL，使非正方形原图的裁方区域保留请求尺寸的像素。
 *
 * Coil 的 Drawable 可能直接持有内存缓存中的共享 Bitmap。调色板生成完成后调用方会
 * recycle 返回值，因此这里必须返回独立副本，不能把 Coil 缓存拥有的 Bitmap 暴露出去。
 */
suspend fun loadArtworkBitmap(
    context: Context,
    uri: Uri,
    sampleSize: Int = PALETTE_SAMPLE_SIZE,
    scale: Scale = Scale.FIT,
    onDiskCached: (() -> Unit)? = null,
): Bitmap? {
    val request = ImageRequest.Builder(context)
        .data(ArtworkRequest(uri))
        .size(sampleSize)
        .scale(scale)
        .precision(Precision.EXACT)
        .allowHardware(false)
        .build()
    val result = context.imageLoader.execute(request) as? SuccessResult ?: return null
    if (result.diskCacheKey != null) onDiskCached?.invoke()
    val drawable = result.image.asDrawable(context.resources)
    if (drawable is BitmapDrawable) {
        return drawable.bitmap.copy(Bitmap.Config.ARGB_8888, false)
    }
    return drawable.toBitmap(config = Bitmap.Config.ARGB_8888)
}

/** One source of truth for artwork hue across the stage, home cards and playback surfaces. */
suspend fun loadArtworkStageTint(context: Context, uri: Uri): Int? = withContext(Dispatchers.IO) {
    artworkStageTints.getOrLoad(uri.toString()) {
        withReadOnlyArtworkBitmap(context.applicationContext, uri, PALETTE_SAMPLE_SIZE) { bitmap ->
            stageArtworkTint(bitmap)
        }
    }
}
