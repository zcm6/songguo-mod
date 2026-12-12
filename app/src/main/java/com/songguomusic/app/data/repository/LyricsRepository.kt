package com.songguomusic.app.data.repository

import android.util.Log
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.InstalledMusicPlugin
import com.songguomusic.app.data.plugins.parsePluginLyrics
import com.songguomusic.app.util.ZhConv
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.BodianLyricsProvider
import com.songguomusic.app.data.remote.KugouLyricsProvider
import com.songguomusic.app.data.remote.NeteaseLyricsProvider
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.NeteaseSession
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.PlatformLyricsPayload
import com.songguomusic.app.data.remote.PlatformLyricsProvider
import com.songguomusic.app.data.remote.QishuiLyricsProvider
import com.songguomusic.app.data.remote.QqLyricsProvider
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.convertWordTimedLyricsToLrc
import com.songguomusic.app.data.remote.decodeQqWordTimedLyrics
import com.songguomusic.app.data.remote.isUsableTimedLyrics
import com.songguomusic.app.data.remote.qishuiWordTimingFormat
import com.songguomusic.app.lyrics.withEstimatedWordTimings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 歌词仓库。
 * 歌词按 Song.source 路由：网易云、QQ、酷狗和汽水均只取本平台歌词；本地歌曲先取
 * 同目录 LRC，再使用 LRCLIB。Spotify 只使用中立的 LRCLIB 严格匹配，不借其他平台猜版本。
 */
@Singleton
class LyricsRepository @Inject constructor(
    private val remoteMusicRepository: RemoteMusicRepository,
    private val settingsRepository: SettingsRepository,
    private val neteaseLyricsProvider: NeteaseLyricsProvider,
    private val kugouLyricsProvider: KugouLyricsProvider,
    private val qqLyricsProvider: QqLyricsProvider,
    private val qishuiLyricsProvider: QishuiLyricsProvider,
    private val bodianLyricsProvider: BodianLyricsProvider,
    private val musicPlugins: MusicPluginRepository,
    private val neteaseAccounts: NeteaseAccountRepository,
    private val platformAccounts: PlatformAccountRepository,
    private val diskCache: LyricsDiskCache,
) {

    companion object {
        private const val TAG = "SongguoMusicLyrics"
        private const val MAX_CACHE_ENTRIES = 96
        private const val MAX_MEMORY_BYTES = 4L * 1024 * 1024
    }

    private data class CacheEntry(
        val payload: LyricsCachePayload,
        val storedAtMs: Long,
        val estimatedBytes: Long,
    )

    private val cache = LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true)
    private var memoryBytes = 0L
    // Fixed stripes avoid an unbounded per-song lock map and also avoid removing a mutex while
    // another waiter is about to acquire it (which could otherwise duplicate the same request).
    private val cacheLocks = Array(32) { Mutex() }
    private val parsedDocuments = ParsedLyricsCache()
    private val failedReads = LyricsFailureBackoff()
    @Volatile private var lastSimplifyLyrics: Boolean? = null
    @Volatile private var lastOnlineLyricsEnabled: Boolean? = null

    /** Zero-IO memory lookup for already-prefetched or recently played tracks to eliminate track-switch spinner flash. */
    internal suspend fun peekCachedLyrics(
        song: Song,
        preserveEmptyCues: Boolean = false,
        includeWordTimings: Boolean = false,
        preferNativeWordLines: Boolean = false,
    ): LyricDocument? {
        if (song.source == MusicSource.LOCAL || song.source == MusicSource.PLUGIN) return null
        val onlineEnabled = lastOnlineLyricsEnabled ?: return null
        val simplify = lastSimplifyLyrics ?: return null
        if (!onlineEnabled) return null
        val owner = try {
            captureOwner(song)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return null
        if (!owner.eligible) return null
        val cacheKey = lyricsCacheKey(song)
        val scopedKey = owner.diskNamespace?.let { "$it\u0000$cacheKey" } ?: return null
        val cached = memoryEntry(scopedKey) ?: return null
        if (!isFreshLyricsAge(cached.storedAtMs, System.currentTimeMillis())) return null
        if (includeWordTimings && song.source in nativeWordTimingSources && cached.payload.needsWordTimingUpgrade()) return null
        if (song.source == MusicSource.NETEASE && cached.payload.needsNeteaseLrcSourceRefresh()) return null
        val platformPayload = cached.payload.platformPayload()?.restoreLegacyWordTiming(song.source) ?: return null
        val parsedKey = ParsedLyricsKey(
            sourceKey = scopedKey,
            payload = platformPayload,
            simplify = simplify,
            preserveEmptyCues = preserveEmptyCues,
            includeWordTimings = includeWordTimings,
            preferNativeWordLines = preferNativeWordLines && song.source == MusicSource.QQ,
            neteaseLrcTimeline = song.source == MusicSource.NETEASE,
            estimateWordTimingsForTrackDurationMs = song.durationMs.takeIf { includeWordTimings },
        )
        return parsedDocuments.peek(parsedKey)
    }

    suspend fun loadLyrics(
        song: Song,
        preserveEmptyCues: Boolean = false,
        includeWordTimings: Boolean = false,
        forceRefresh: Boolean = false,
        preferNativeWordLines: Boolean = false,
        recordReadFailure: Boolean = true,
    ): LyricDocument? {
        val simplify = settingsRepository.simplifyLyrics.first().also { lastSimplifyLyrics = it }
        val onlineEnabled = settingsRepository.onlineLyricsEnabled.first().also { lastOnlineLyricsEnabled = it }
        val cacheKey = lyricsCacheKey(song)

        // The current sidecar always wins, including after it was edited or added while offline.
        if (song.source == MusicSource.LOCAL) {
            val localLrc = readLocalLrc(song)
            if (localLrc != null) {
                return parseLyrics(cacheKey, PlatformLyricsPayload(localLrc), simplify, preserveEmptyCues,
                    includeWordTimings, trackDurationMs = song.durationMs)
            }
        }
        if (!onlineEnabled) return null

        return withLyricsScope(song) { owner, isCurrent ->
            val scopedKey = owner.diskNamespace?.let { "$it\u0000$cacheKey" }
            val payload = loadAndCache(
                scopedKey, cacheKey, owner, forceRefresh,
                upgradeLegacyWordCache = includeWordTimings && song.source in nativeWordTimingSources,
                refreshNeteaseLrcSource = song.source == MusicSource.NETEASE,
                recordReadFailure = recordReadFailure,
                isCurrent = isCurrent,
            ) {
                if (song.source == MusicSource.PLUGIN) {
                    musicPlugins.lyricsPayload(song)?.let { LyricsCachePayload.plugin(it) }
                } else {
                    loadPlatformPayload(song)?.let { LyricsCachePayload.platform(it, song.source) }
                }
            } ?: return@withLyricsScope null
            if (!isCurrent()) return@withLyricsScope null
            val document = if (song.source == MusicSource.PLUGIN) {
                payload.pluginLyrics?.let { value ->
                    withContext(Dispatchers.Default) {
                        val document = parsePluginLyrics(song.pluginId.orEmpty(), value) ?: return@withContext null
                        val selected = document.copy(lines = document.lines.mapNotNull { line ->
                            if (!preserveEmptyCues && line.text.isBlank()) return@mapNotNull null
                            line.copy(
                                text = if (simplify) ZhConv.toSimple(line.text) else line.text,
                                translation = line.translation?.let { if (simplify) ZhConv.toSimple(it) else it },
                                words = if (!includeWordTimings) emptyList() else line.words.map { word ->
                                    word.copy(text = if (simplify) ZhConv.toSimple(word.text) else word.text)
                                },
                            )
                        })
                        if (includeWordTimings) selected.withEstimatedWordTimings(song.durationMs) else selected
                    }
                }
            } else {
                payload.platformPayload()?.let {
                    parseLyrics(
                        scopedKey ?: cacheKey, it.restoreLegacyWordTiming(song.source),
                        simplify, preserveEmptyCues, includeWordTimings,
                        preferNativeWordLines = preferNativeWordLines && song.source == MusicSource.QQ,
                        neteaseLrcTimeline = song.source == MusicSource.NETEASE,
                        trackDurationMs = song.durationMs,
                    )
                }
            }
            if (!isCurrent()) return@withLyricsScope null
            if (document == null && scopedKey != null) {
                removeMemory(scopedKey)
                diskCache.remove(scopedKey)
            }
            document
        }
    }

    private suspend fun loadAndCache(
        key: String?,
        requestKey: String,
        owner: LyricsOwnerScope,
        forceRefresh: Boolean,
        upgradeLegacyWordCache: Boolean,
        refreshNeteaseLrcSource: Boolean,
        recordReadFailure: Boolean,
        isCurrent: suspend () -> Boolean,
        loader: suspend () -> LyricsCachePayload?,
    ): LyricsCachePayload? {
        // Fast path: fresh in-memory payload avoids Dispatchers.IO hop and mutex contention.
        if (!forceRefresh && key != null) {
            val hot = memoryEntry(key)
            if (hot != null && isFreshLyricsAge(hot.storedAtMs, System.currentTimeMillis()) &&
                !(upgradeLegacyWordCache && hot.payload.needsWordTimingUpgrade()) &&
                !(refreshNeteaseLrcSource && hot.payload.needsNeteaseLrcSourceRefresh()) &&
                isCurrent()
            ) {
                return hot.payload
            }
        }
        return withContext(Dispatchers.IO) {
        val mutex = cacheLocks[((key ?: requestKey).hashCode() and Int.MAX_VALUE) % cacheLocks.size]
        mutex.withLock {
            if (!isCurrent()) return@withLock null
            val cached = key?.let { memoryEntry(it) ?: diskCache.read(it)?.let { entry ->
                remember(it, entry.payload, entry.storedAtMs)
                memoryEntry(it)
            } }
            if (!isCurrent()) return@withLock null
            val failureKey = key ?: requestKey
            if (forceRefresh) failedReads.clear(failureKey)
            if (!forceRefresh && cached != null && isFreshLyricsAge(cached.storedAtMs, System.currentTimeMillis()) &&
                !(upgradeLegacyWordCache && cached.payload.needsWordTimingUpgrade()) &&
                !(refreshNeteaseLrcSource && cached.payload.needsNeteaseLrcSourceRefresh())) {
                return@withLock cached.payload
            }
            if (failedReads.isBlocked(failureKey, owner)) return@withLock cached
                ?.takeIf { isRetainedLyricsAge(it.storedAtMs, System.currentTimeMillis()) }?.payload
            val payload = runCatching { loader() }
                .onFailure {
                    if (it is CancellationException) throw it
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "歌词读取暂不可用: ${it.javaClass.simpleName}")
                }
                .getOrNull()
                ?.takeIf(LyricsCachePayload::isSuccessful)
                ?.retainMissingWordTimings(cached?.payload)
            // Failed/empty reads share a short in-memory retry receipt, never a persistent payload.
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return@withLock null
            if (payload != null) {
                failedReads.clear(failureKey)
            } else if (recordReadFailure) {
                failedReads.recordFailure(failureKey, owner)
            }
            if (payload != null && key != null) {
                val storedAt = System.currentTimeMillis()
                diskCache.write(key, payload, storedAt, isCurrent)
                if (!isCurrent()) return@withLock null
                remember(key, payload, storedAt)
            }
            payload ?: cached?.takeIf { isRetainedLyricsAge(it.storedAtMs, System.currentTimeMillis()) }?.payload
        }
        }
    }

    private fun memoryEntry(key: String): CacheEntry? {
        val entry = synchronized(cache) { cache[key] } ?: return null
        if (isRetainedLyricsAge(entry.storedAtMs, System.currentTimeMillis())) return entry
        removeMemory(key)
        return null
    }

    private fun remember(key: String, payload: LyricsCachePayload, storedAtMs: Long) {
        val bytes = 256L + 2L * (payload.originalLrc.orEmpty().length.toLong() + payload.translationLrc.orEmpty().length +
            payload.wordTimedLyrics.orEmpty().length + (payload.pluginLyrics?.toString()?.length ?: 0))
        if (bytes > MAX_MEMORY_BYTES) return
        synchronized(cache) {
            cache.put(key, CacheEntry(payload, storedAtMs, bytes))?.let { memoryBytes -= it.estimatedBytes }
            memoryBytes += bytes
            val iterator = cache.entries.iterator()
            while (cache.size > MAX_CACHE_ENTRIES || memoryBytes > MAX_MEMORY_BYTES) {
                memoryBytes -= iterator.next().value.estimatedBytes
                iterator.remove()
            }
        }
    }

    private fun removeMemory(key: String) = synchronized(cache) {
        cache.remove(key)?.let { memoryBytes -= it.estimatedBytes }
        Unit
    }

    private suspend fun <T> withLyricsScope(
        song: Song,
        block: suspend (LyricsOwnerScope, suspend () -> Boolean) -> T?,
    ): T? = coroutineScope {
        val owner = try {
            if (song.source == MusicSource.PLUGIN) musicPlugins.initialize()
            captureOwner(song)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@coroutineScope null
        }
        if (!owner.eligible) return@coroutineScope null
        val guard = LyricsOwnerGuard(owner)
        val ready = CompletableDeferred<Unit>()
        val observer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                ownerEvents(song).collect { event ->
                    if (event.invalidate) guard.invalidate()
                    event.owner?.let(guard::observe)
                    ready.complete(Unit)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                guard.invalidate()
            } finally {
                ready.complete(Unit)
            }
        }
        val isCurrent: suspend () -> Boolean = {
            currentCoroutineContext().ensureActive()
            try {
                guard.isCurrent(captureOwner(song)) && settingsRepository.onlineLyricsEnabled.first()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                guard.invalidate()
                false
            }
        }
        try {
            ready.await()
            if (!isCurrent()) return@coroutineScope null
            block(owner, isCurrent)
        } finally {
            observer.cancelAndJoin()
        }
    }

    private data class OwnerEvent(val owner: LyricsOwnerScope? = null, val invalidate: Boolean = false)

    private fun ownerEvents(song: Song): Flow<OwnerEvent> = when (song.source) {
        MusicSource.NETEASE -> neteaseAccounts.session.map { OwnerEvent(neteaseOwner(it)) }
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platformAccounts.session(song.source)
            .map { OwnerEvent(platformOwner(song.source, it)) }
        MusicSource.PLUGIN -> merge(
            musicPlugins.store.plugins.map { OwnerEvent(pluginOwner(song.pluginId.orEmpty(), it)) },
            musicPlugins.accountChanges.filter { it == song.pluginId }.map { OwnerEvent(invalidate = true) },
        )
        MusicSource.LOCAL, MusicSource.SPOTIFY -> flowOf(OwnerEvent(LyricsOwnerScope("LRCLIB:${song.source.name}", null)))
    }

    private suspend fun captureOwner(song: Song): LyricsOwnerScope = when (song.source) {
        MusicSource.NETEASE -> neteaseOwner(neteaseAccounts.session.first())
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platformOwner(song.source, platformAccounts.session(song.source).first())
        MusicSource.PLUGIN -> pluginOwner(song.pluginId.orEmpty(), musicPlugins.store.plugins.value)
        // These routes call the independent LRCLIB endpoint without a source account credential.
        MusicSource.LOCAL, MusicSource.SPOTIFY -> LyricsOwnerScope("LRCLIB:${song.source.name}", null)
    }

    private fun neteaseOwner(session: NeteaseSession?): LyricsOwnerScope {
        val profile = session?.profile
        return LyricsOwnerScope(
            "NETEASE:${profile?.userId ?: "guest"}:${profile?.vipType}:${profile?.svipKnown}:${profile?.svipActive}",
            session?.cookie,
        )
    }

    private suspend fun platformOwner(source: MusicSource, session: PlatformSession?): LyricsOwnerScope {
        val cookie = platformAccounts.cookieOrNull(source)
        val account = session?.userId?.takeIf(String::isNotBlank)
        val owner = when {
            cookie.isNullOrBlank() -> "guest"
            account != null -> "$account:${session?.loggedIn}:${session?.vipKnown}:${session?.vipType}"
            else -> null // An unidentified credential cannot establish a persistent cache owner.
        }
        return LyricsOwnerScope(owner?.let { "${source.name}:$it" }, cookie)
    }

    private fun pluginOwner(id: String, plugins: List<InstalledMusicPlugin>): LyricsOwnerScope {
        val plugin = plugins.firstOrNull { it.manifest.id == id }
        val account = musicPlugins.liveMetadataCacheScope(id)
        val persistentAccount = musicPlugins.persistentMetadataAccountScope(id)
        val namespace = persistentAccount?.let { "PLUGIN:$id:${plugin?.contentHash}:$it" }
        return LyricsOwnerScope(namespace, account, eligible = plugin?.enabled == true, sourceRevision = plugin?.contentHash)
    }

    private suspend fun loadPlatformPayload(song: Song): PlatformLyricsPayload? = when (lyricsRouteFor(song.source)) {
        LyricsRoute.PLUGIN -> null
        LyricsRoute.NETEASE -> loadFromProvider(neteaseLyricsProvider, song)
        LyricsRoute.QQ -> loadFromProvider(qqLyricsProvider, song)
        LyricsRoute.KUGOU -> loadFromProvider(kugouLyricsProvider, song)
        LyricsRoute.QISHUI -> loadFromProvider(qishuiLyricsProvider, song)
        LyricsRoute.BODIAN -> loadFromProvider(bodianLyricsProvider, song)
        LyricsRoute.LOCAL -> remoteMusicRepository.fetchLrclibLyrics(
            title = song.title,
            artist = song.artist,
            album = song.album,
            durationMs = song.durationMs,
        )?.let { PlatformLyricsPayload(it) }
        // Spotify 没有可用的官方歌词接口；只使用独立歌词库的严格元数据请求，不借别的平台猜版本。
        LyricsRoute.LRCLIB -> remoteMusicRepository.fetchLrclibLyrics(
            title = song.title,
            artist = song.artist,
            album = song.album,
            durationMs = song.durationMs,
        )?.let { PlatformLyricsPayload(it) }
    }.also { payload ->
        if (payload == null) {
            Log.w(TAG, "${song.source.displayName}歌词未找到: ${song.title} - ${song.artist}")
        } else {
            Log.d(TAG, "歌词来源: ${song.source.displayName} | ${song.stableKey}")
        }
    }

    private suspend fun loadFromProvider(
        provider: PlatformLyricsProvider,
        song: Song,
    ): PlatformLyricsPayload? = provider.takeIf { it.source == song.source }?.fetch(song)

    /** 可选繁体转简体后解析（转换在后台线程进行） */
    private suspend fun parseLyrics(
        sourceKey: String,
        payload: PlatformLyricsPayload,
        simplify: Boolean,
        preserveEmptyCues: Boolean,
        includeWordTimings: Boolean,
        trackDurationMs: Long,
        preferNativeWordLines: Boolean = false,
        neteaseLrcTimeline: Boolean = false,
    ): LyricDocument? {
        val key = ParsedLyricsKey(
            sourceKey, payload, simplify, preserveEmptyCues, includeWordTimings, preferNativeWordLines,
            neteaseLrcTimeline, estimateWordTimingsForTrackDurationMs = trackDurationMs.takeIf { includeWordTimings },
        )
        return parsedDocuments.getOrParse(key) { parseLyricPayload(key) }
    }

    private suspend fun readLocalLrc(song: Song): String? =
        withContext(Dispatchers.IO) {
            try {
                val audioFile = song.path?.let { File(it) } ?: return@withContext null
                val dir = audioFile.parentFile ?: return@withContext null
                val base = audioFile.nameWithoutExtension
                val candidates = listOf(
                    File(dir, "$base.lrc"),
                    File(dir, "${song.title} - ${song.artist}.lrc"),
                    File(dir, "${song.artist} - ${song.title}.lrc"),
                )
                candidates
                    .firstOrNull { it.isFile && it.length() in 1..(512 * 1024) }
                    ?.readText()
            } catch (_: Exception) {
                // 分区存储 / 权限限制下无法读取，回退到在线歌词
                null
            }
        }
}

private val nativeWordTimingSources = setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI)

internal fun PlatformLyricsPayload.restoreLegacyWordTiming(source: MusicSource): PlatformLyricsPayload {
    val raw = wordTimedLyrics ?: return this
    return when (source) {
        MusicSource.QISHUI -> if (wordTimingFormat == LyricWordTimingFormat.YRC &&
            qishuiWordTimingFormat(raw) == LyricWordTimingFormat.KRC
        ) copy(wordTimingFormat = LyricWordTimingFormat.KRC) else this
        MusicSource.QQ -> if (wordTimingFormat == LyricWordTimingFormat.QRC &&
            originalLrc == convertWordTimedLyricsToLrc(raw)
        ) {
            decodeQqWordTimedLyrics(raw).takeIf(String::isNotBlank)
                ?.let { copy(originalLrc = it) } ?: this
        } else this
        else -> this
    }
}

internal enum class LyricsRoute { LOCAL, NETEASE, QQ, KUGOU, QISHUI, BODIAN, LRCLIB, PLUGIN }

internal fun lyricsRouteFor(source: MusicSource): LyricsRoute = when (source) {
    MusicSource.LOCAL -> LyricsRoute.LOCAL
    MusicSource.NETEASE -> LyricsRoute.NETEASE
    MusicSource.QQ -> LyricsRoute.QQ
    MusicSource.KUGOU -> LyricsRoute.KUGOU
    MusicSource.QISHUI -> LyricsRoute.QISHUI
    MusicSource.BODIAN -> LyricsRoute.BODIAN
    MusicSource.SPOTIFY -> LyricsRoute.LRCLIB
    MusicSource.PLUGIN -> LyricsRoute.PLUGIN
}

internal fun lyricsCacheKey(song: Song): String = buildString {
    fun field(value: String) { append(value.length).append(':').append(value) }
    field(song.stableKey)
    field(song.title.trim())
    field(song.artist.trim())
    field(song.album.trim())
    field(song.durationMs.toString())
    listOf(
        "songid", "item_id", "album_audio_id", "hash", "file_hash",
        "hq_hash", "sq_hash", "res_hash", "ogg_320_hash", "ogg_128_hash",
    ).forEach { key -> song.platformData[key]?.let { field(key); field(it) } }
}

internal fun isUsableLyricText(value: String): Boolean = isUsableTimedLyrics(value)

/** Credentials participate only in live comparisons and are never exposed as a cache namespace. */
internal class LyricsOwnerScope(
    val diskNamespace: String?,
    private val authorization: String?,
    val eligible: Boolean = true,
    private val sourceRevision: String? = null,
) {
    override fun equals(other: Any?): Boolean = other is LyricsOwnerScope &&
        diskNamespace == other.diskNamespace && authorization == other.authorization &&
        eligible == other.eligible && sourceRevision == other.sourceRevision

    override fun hashCode(): Int {
        var result = diskNamespace?.hashCode() ?: 0
        result = 31 * result + (authorization?.hashCode() ?: 0)
        result = 31 * result + eligible.hashCode()
        return 31 * result + (sourceRevision?.hashCode() ?: 0)
    }

    override fun toString(): String = "LyricsOwnerScope(redacted)"
}

/** A request stays revoked after any observed account transition, including A -> B -> A. */
internal class LyricsOwnerGuard(private val initial: LyricsOwnerScope) {
    @Volatile private var revoked = false

    fun observe(current: LyricsOwnerScope) {
        if (current != initial) revoked = true
    }

    fun invalidate() { revoked = true }

    fun isCurrent(current: LyricsOwnerScope): Boolean = !revoked && current == initial
}

/** Callers hold the existing song stripe while sharing this bounded failure receipt. */
internal class LyricsFailureBackoff(
    private val capacity: Int = 96,
    private val delayMs: Long = 3_000L,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private data class Failure(val owner: LyricsOwnerScope, val atMs: Long)
    private val failures = LinkedHashMap<String, Failure>(16, .75f, true)

    init { require(capacity > 0 && delayMs > 0) }

    @Synchronized fun isBlocked(key: String, owner: LyricsOwnerScope): Boolean {
        val failure = failures[key] ?: return false
        if (failure.owner == owner && nowMs() - failure.atMs in 0 until delayMs) return true
        failures.remove(key)
        return false
    }

    @Synchronized fun recordFailure(key: String, owner: LyricsOwnerScope) {
        failures[key] = Failure(owner, nowMs())
        while (failures.size > capacity) failures.remove(failures.keys.first())
    }

    @Synchronized fun clear(key: String) { failures.remove(key) }
}
