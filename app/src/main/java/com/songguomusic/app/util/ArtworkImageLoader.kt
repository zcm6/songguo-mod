package com.songguomusic.app.util

import android.content.Context
import android.net.Uri
import java.io.File
import coil3.ImageLoader
import coil3.request.addLastModifiedToFileCacheKey
import coil3.annotation.ExperimentalCoilApi
import coil3.disk.DiskCache
import coil3.imageDecoderEnabled
import coil3.intercept.Interceptor
import coil3.memory.MemoryCache
import coil3.network.CacheStrategy
import coil3.network.HttpException
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.maxBitmapSize
import coil3.size.Dimension
import coil3.size.Size
import com.songguomusic.app.network.artworkHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.Headers
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath

/** Opt in only cover/portrait requests. Attachments and full-screen artwork keep their URLs. */
data class ArtworkRequest(val uri: Uri)

/** The tiny diffusion output shares the palette's 192px request and completed CDN rendition. */
internal fun artworkDiffusionImageRequest(context: Context, uri: Uri?): ImageRequest =
    ImageRequest.Builder(context)
        .data(uri?.let(::ArtworkRequest))
        .size(192)
        .allowHardware(false)
        .build()

@OptIn(ExperimentalCoilApi::class)
internal fun createArtworkImageLoader(
    context: Context,
    client: OkHttpClient = artworkHttpClient(),
    legacyCacheDirectory: File? = File(context.cacheDir, "image_cache"),
    configure: ImageLoader.Builder.() -> Unit = {},
): ImageLoader {
    lateinit var loader: ImageLoader
    val importer = LegacyArtworkCacheImporter(legacyCacheDirectory) { loader.diskCache }
    val memoryKeys = KnownMemoryKeyIndex()
    loader = ImageLoader.Builder(context)
        .memoryCache {
            MemoryCache.Builder()
                // Use the ordinary memory class, even with the audio renderer's larger heap.
                .maxSizeBytes((context.getSystemService(android.app.ActivityManager::class.java)
                    ?.memoryClass ?: 128) * 1024L * 1024L / 4)
                .strongReferencesEnabled(true)
                .weakReferencesEnabled(true)
                .build()
        }
        .diskCache { SongArtworkDiskCache.get(context) }
        .imageDecoderEnabled(false)
        .addLastModifiedToFileCacheKey(true)
        .maxBitmapSize(Size(2560, 2560))
        .components {
            add(ArtworkRequestInterceptor({ loader }, importer, memoryKeys))
            add(LegacyArtworkCacheInterceptor({ loader }, importer, memoryKeys))
            add(ArtworkNetworkFetcherFactory(context, client))
        }
        .apply(configure)
        .build()
    return loader
}

/** Preserve the old singleton disk ownership, but never open v2's directory as v3. */
private object SongArtworkDiskCache {
    private var instance: DiskCache? = null

    @Synchronized fun get(context: Context): DiskCache = instance ?: DiskCache.Builder()
        .directory(File(context.cacheDir, "coil3_disk_cache").toOkioPath())
        .cleanupCoroutineContext(Dispatchers.IO)
        .build()
        .also { instance = it }
}

/** Coil 2 rejected failed responses before writing them to disk. */
@OptIn(ExperimentalCoilApi::class)
internal class ArtworkCacheStrategy(
    private val delegate: CacheStrategy = CacheControlCacheStrategy(),
) : CacheStrategy {
    override suspend fun read(cacheResponse: NetworkResponse, networkRequest: NetworkRequest, options: Options) =
        delegate.read(
            cacheResponse.copy(headers = cacheResponse.headers.forCacheStrategy()),
            networkRequest.copy(headers = networkRequest.headers.forCacheStrategy()),
            options,
        )

    override suspend fun write(
        cacheResponse: NetworkResponse?, networkRequest: NetworkRequest, networkResponse: NetworkResponse, options: Options,
    ): CacheStrategy.WriteResult = if (networkResponse.code !in 200 until 300 && networkResponse.code != 304) {
        CacheStrategy.WriteResult.DISABLED
    } else delegate.write(
        cacheResponse?.copy(headers = cacheResponse.headers.forCacheStrategy()),
        networkRequest.copy(headers = networkRequest.headers.forCacheStrategy()),
        networkResponse.copy(headers = networkResponse.headers.forCacheStrategy()),
        options,
    )
}

/** Retain HTTP OWS semantics and all directives, including already-imported v2 headers. */
private fun NetworkHeaders.forCacheStrategy(): NetworkHeaders {
    var builder: NetworkHeaders.Builder? = null
    for ((name, values) in asMap()) {
        val trimmed = values.map { it.trim(' ', '\t') }
        // Coil 3.6's parser inspects only the first value; Coil 2 parsed every header.
        val normalized = if (trimmed.size > 1 &&
            (name.equals("Cache-Control", true) || name.equals("Pragma", true))) {
            listOf(trimmed.joinToString(", "))
        } else trimmed
        if (normalized != values) {
            val target = builder ?: newBuilder().also { builder = it }
            target.set(name, normalized)
        }
    }
    return builder?.build() ?: this
}

private fun ImageRequest.allowsLegacyImport(): Boolean =
    diskCachePolicy.readEnabled && diskCachePolicy.writeEnabled && !CacheControl.parse(
        Headers.Builder().apply {
            listOf("Cache-Control", "Pragma").forEach { name ->
                httpHeaders.getAll(name).forEach { addUnsafeNonAscii(name, it) }
            }
        }.build(),
    ).noStore

/**
 * Bounded O(1) index from URL to its observed Coil [MemoryCache.Key]s (including size/parameter
 * extras). Hits are always verified live against Coil's memory cache so evicted entries are never
 * falsely reported as present.
 */
private class KnownMemoryKeyIndex {
    private val guard = Any()
    private val keysByUrl = LinkedHashMap<String, ArrayList<MemoryCache.Key>>(256, 0.75f, true)

    fun record(url: String, result: ImageResult) {
        val key = (result as? SuccessResult)?.memoryCacheKey ?: return
        synchronized(guard) {
            addLocked(key.key, key)
            if (url != key.key) addLocked(url, key)
            while (keysByUrl.size > MAX_TRACKED_URLS) {
                keysByUrl.remove(keysByUrl.keys.first())
            }
        }
    }

    private fun addLocked(url: String, key: MemoryCache.Key) {
        val list = keysByUrl.getOrPut(url) { ArrayList(2) }
        if (key !in list) {
            if (list.size >= MAX_KEYS_PER_URL) list.removeAt(0)
            list.add(key)
        }
    }

    fun contains(loader: ImageLoader, url: String): Boolean {
        val memory = loader.memoryCache ?: return false
        if (memory[MemoryCache.Key(url)] != null) return true
        val candidates = synchronized(guard) {
            keysByUrl[url]?.toList() ?: return false
        }
        for (candidate in candidates) {
            if (memory[candidate] != null) return true
        }
        synchronized(guard) {
            keysByUrl[url]?.let { list ->
                list.removeAll { it in candidates && memory[it] == null }
                if (list.isEmpty()) keysByUrl.remove(url)
            }
        }
        return false
    }

    private companion object {
        const val MAX_TRACKED_URLS = 512
        const val MAX_KEYS_PER_URL = 4
    }
}

private val LegacyImportHandledKey = coil3.Extras.Key(false)

/** Also preserve old cached avatars/attachments that do not opt in to artwork resizing. */
private class LegacyArtworkCacheInterceptor(
    private val imageLoader: () -> ImageLoader,
    private val importer: LegacyArtworkCacheImporter,
    private val memoryKeys: KnownMemoryKeyIndex,
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val url = when (val data = request.data) {
            is String -> data
            is Uri -> data.toString()
            is coil3.Uri -> data.toString()
            else -> null
        }
        val alreadyHandled = request.extras[LegacyImportHandledKey] == true
        val inMemory = url != null && request.memoryCachePolicy.readEnabled &&
            memoryKeys.contains(imageLoader(), url)
        if (!alreadyHandled && !inMemory && url != null &&
            importer.mayHaveLegacyJournal() && request.allowsLegacyImport()
        ) {
            importer.importIfAbsent(request.diskCacheKey ?: url)
        }
        val result = chain.withRequest(request).proceed()
        if (url != null) memoryKeys.record(url, result)
        return result
    }
}

private class ArtworkRequestInterceptor(
    private val imageLoader: () -> ImageLoader,
    private val importer: LegacyArtworkCacheImporter,
    private val memoryKeys: KnownMemoryKeyIndex,
) : Interceptor {
    private val gate = ArtworkRequestGate()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val artwork = chain.request.data as? ArtworkRequest ?: return chain.proceed()
        val width = (chain.size.width as? Dimension.Pixels)?.px
        val height = (chain.size.height as? Dimension.Pixels)?.px
        val side = if (width != null && height != null) maxOf(width, height) else null
        val plan = artworkRequestPlan(artwork.uri.toString(), side)
        val request = chain.request.newBuilder()
            .data(plan.download)
            .apply { extras[LegacyImportHandledKey] = true }
            .build()
        val loader = imageLoader()
        // Zero-IO memory fast path: when Coil already holds this resized/original key in memory,
        // skip the request gate and disk probes completely.
        if (request.memoryCachePolicy.readEnabled && memoryCacheContains(loader, plan.download)) {
            return chain.withRequest(request).proceed()
        }
        return gate.withRequest(plan.download) {
            if (importer.mayHaveLegacyJournal() && request.allowsLegacyImport()) {
                importer.importIfAbsent(plan.download)
            }
            if (plan.resized) {
                cached(chain, request, plan.original)?.let { return@withRequest it }
            }
            val result = chain.withRequest(request).proceed()
            val failure = (result as? ErrorResult)?.throwable as? HttpException
            if (plan.resized && failure?.response?.code in setOf(400, 404)) {
                chain.withRequest(request.newBuilder().data(plan.original).build()).proceed()
            } else result
        }
    }

    private fun memoryCacheContains(loader: ImageLoader, url: String): Boolean =
        memoryKeys.contains(loader, url)

    private suspend fun cached(chain: Interceptor.Chain, request: ImageRequest, url: String): SuccessResult? {
        val loader = imageLoader()
        val inMemory = request.memoryCachePolicy.readEnabled && memoryCacheContains(loader, url)
        val onDisk = !inMemory && request.diskCachePolicy.readEnabled && withContext(Dispatchers.IO) {
            if (importer.mayHaveLegacyJournal() && request.allowsLegacyImport()) importer.importIfAbsent(url)
            loader.diskCache?.openSnapshot(url)?.use { true } ?: false
        }
        if (!inMemory && !onDisk) return null
        return chain.withRequest(
            request.newBuilder().data(url).networkCachePolicy(CachePolicy.DISABLED).build(),
        ).proceed() as? SuccessResult
    }
}
