package com.songguomusic.app.data.repository

import android.content.Context
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.parsePluginLyrics
import com.songguomusic.app.data.remote.PlatformLyricsPayload
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Only source-provided lyric fields belong here. Display options are applied after retrieval. */
@Serializable
internal data class LyricsCachePayload(
    val originalLrc: String? = null,
    val translationLrc: String? = null,
    val wordTimedLyrics: String? = null,
    val wordTimingFormat: String? = null,
    val pluginLyrics: JsonObject? = null,
    val wordTimingProbeVersion: Int = 0,
    val neteaseLrcSourceRevision: Int = 0,
) {
    fun platformPayload(): PlatformLyricsPayload? = originalLrc?.let {
        PlatformLyricsPayload(it, translationLrc, wordTimedLyrics,
            LyricWordTimingFormat.entries.firstOrNull { format -> format.name == wordTimingFormat })
    }

    fun isSuccessful(): Boolean {
        if (pluginLyrics == null) return originalLrc?.let(::isUsableLyricText) == true &&
            (wordTimingFormat == null || LyricWordTimingFormat.entries.any { it.name == wordTimingFormat })
        if (originalLrc != null || translationLrc != null || wordTimedLyrics != null || wordTimingFormat != null) return false
        if (pluginLyrics != lyricOnlyPluginPayload(pluginLyrics)) return false
        val document = parsePluginLyrics("", pluginLyrics) ?: return false
        // Keep plugin line/word timings intact while applying the existing placeholder rejection.
        return isUsableLyricText(document.lines.joinToString("\n") { "[00:00.00]${it.text}" }) &&
            document.lines.all { line ->
                line.timeMs >= 0L && (line.durationMs == null || line.durationMs >= 0L) &&
                    line.words.all { it.timeMs >= 0L && it.durationMs >= 0L }
            }
    }

    /** Recheck old line-only entries so a fresh TTL cannot hide newly supported timings. */
    fun needsWordTimingUpgrade(): Boolean {
        if (wordTimingProbeVersion >= PlatformWordTimingProbeVersion) return false
        return !hasNativeWordTimings()
    }

    fun needsNeteaseLrcSourceRefresh(): Boolean = neteaseLrcSourceRevision < NeteaseLrcSourceRevision

    fun retainMissingWordTimings(previous: LyricsCachePayload?): LyricsCachePayload {
        if (pluginLyrics != null || previous == null || hasNativeWordTimings() || !previous.hasNativeWordTimings()) return this
        return copy(wordTimedLyrics = previous.wordTimedLyrics, wordTimingFormat = previous.wordTimingFormat)
    }

    private fun hasNativeWordTimings(): Boolean {
        val format = LyricWordTimingFormat.entries.firstOrNull { it.name == wordTimingFormat } ?: return false
        return wordTimedLyrics?.let { WordTimedLyricsParser.containsWordTimings(it, format) } == true
    }

    companion object {
        fun platform(value: PlatformLyricsPayload, source: MusicSource? = null) = LyricsCachePayload(
            value.originalLrc, value.translationLrc, value.wordTimedLyrics, value.wordTimingFormat?.name,
            wordTimingProbeVersion = PlatformWordTimingProbeVersion,
            neteaseLrcSourceRevision = if (source == MusicSource.NETEASE) NeteaseLrcSourceRevision else 0,
        )

        fun plugin(value: JsonObject) = LyricsCachePayload(pluginLyrics = lyricOnlyPluginPayload(value))
    }
}

private const val PlatformWordTimingProbeVersion = 1
private const val NeteaseLrcSourceRevision = 1

/** Explicit projection excludes plugin transport URLs, headers, credentials and unrelated metadata. */
internal fun lyricOnlyPluginPayload(value: JsonObject): JsonObject {
    fun primitives(source: JsonObject, fields: Set<String>): MutableMap<String, kotlinx.serialization.json.JsonElement> =
        source.filter { (key, item) -> key in fields && item is JsonPrimitive }.toMutableMap()

    val result = primitives(value, setOf("lrc", "translation"))
    (value["lines"] as? JsonArray)?.let { lines ->
        result["lines"] = JsonArray(lines.mapNotNull { element ->
            val line = element as? JsonObject ?: return@mapNotNull null
            val fields = primitives(line, setOf("text", "translation", "start", "time", "duration", "end"))
            (line["words"] as? JsonArray)?.let { words ->
                fields["words"] = JsonArray(words.mapNotNull { word ->
                    (word as? JsonObject)?.let {
                        JsonObject(primitives(it, setOf("text", "start", "duration", "end")))
                    }
                })
            }
            JsonObject(fields)
        })
    }
    return JsonObject(result)
}

@Serializable
internal data class LyricsDiskEntry(
    val schema: Int = 1,
    val keyDigest: String,
    val storedAtMs: Long,
    val payload: LyricsCachePayload,
)

@Singleton
class LyricsDiskCache @Inject constructor(
    @ApplicationContext context: Context,
    json: Json,
) {
    private val files = LyricsCacheFiles(File(context.cacheDir, "lyrics_payloads_v1"), json)

    internal suspend fun read(key: String): LyricsDiskEntry? = files.read(key)

    internal suspend fun write(
        key: String,
        payload: LyricsCachePayload,
        storedAtMs: Long,
        isCurrent: suspend () -> Boolean,
    ): Boolean = files.write(key, payload, storedAtMs, isCurrent)

    internal suspend fun remove(key: String) = files.remove(key)
}

/** A small disposable cache. Atomic replacement preserves the last complete successful entry. */
internal class LyricsCacheFiles(
    private val directory: File,
    private val json: Json,
    private val maxEntries: Int = 256,
    private val maxBytes: Long = 16L * 1024 * 1024,
    private val maxEntryBytes: Long = 2L * 1024 * 1024,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private var tempCleanedOnStartup = false

    init { require(maxEntries > 0 && maxBytes > 0 && maxEntryBytes > 0) }

    suspend fun read(key: String): LyricsDiskEntry? = withContext(Dispatchers.IO) {
        lock.withLock {
            currentCoroutineContext().ensureActive()
            val digest = digest(key)
            val target = File(directory, "$digest.json")
            try {
                if (!tempCleanedOnStartup) {
                    cleanTemporaryFiles()
                    tempCleanedOnStartup = true
                }
                if (!target.isFile) return@withLock null
                if (target.length() !in 1..maxEntryBytes) {
                    discard(target)
                    return@withLock null
                }
                val entry = json.decodeFromString<LyricsDiskEntry>(target.readText())
                if (entry.schema != 1 || entry.keyDigest != digest ||
                    !isRetainedLyricsAge(entry.storedAtMs, nowMs()) || !entry.payload.isSuccessful()
                ) {
                    discard(target)
                    return@withLock null
                }
                currentCoroutineContext().ensureActive()
                val now = nowMs()
                if (now - target.lastModified() >= 60 * 60_000L) {
                    target.setLastModified(now)
                }
                entry
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                null
            } catch (_: SerializationException) {
                discard(target)
                null
            } catch (_: IllegalArgumentException) {
                discard(target)
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }

    suspend fun write(
        key: String,
        payload: LyricsCachePayload,
        storedAtMs: Long,
        isCurrent: suspend () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            currentCoroutineContext().ensureActive()
            if (!payload.isSuccessful() || !isRetainedLyricsAge(storedAtMs, nowMs()) || !isCurrent()) return@withLock false
            val digest = digest(key)
            val target = File(directory, "$digest.json")
            val temporary = File(directory, "$digest.tmp")
            try {
                val bytes = json.encodeToString(LyricsDiskEntry(keyDigest = digest, storedAtMs = storedAtMs, payload = payload))
                    .toByteArray(Charsets.UTF_8)
                if (bytes.size > maxEntryBytes || bytes.size > maxBytes) return@withLock false
                if (!directory.isDirectory && !directory.mkdirs()) return@withLock false
                temporary.outputStream().use { output ->
                    output.write(bytes)
                }
                currentCoroutineContext().ensureActive()
                if (!isCurrent()) return@withLock false
                // Stay on the same filesystem and keep the old entry if atomic moves are unavailable.
                Files.move(temporary.toPath(), target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                if (!isCurrent()) {
                    discard(target)
                    return@withLock false
                }
                trim()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AtomicMoveNotSupportedException) {
                false
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            } finally {
                discard(temporary)
            }
        }
    }

    suspend fun remove(key: String): Unit = withContext(Dispatchers.IO) {
        lock.withLock {
            discard(File(directory, "${digest(key)}.json"))
            Unit
        }
    }

    private fun trim() {
        val files = directory.listFiles { file -> file.isFile && CACHE_FILE_NAME.matches(file.name) }
            ?.sortedByDescending(File::lastModified).orEmpty()
        var retainedBytes = 0L
        files.forEachIndexed { index, file ->
            val bytes = file.length()
            if (index >= maxEntries || retainedBytes + bytes > maxBytes) discard(file)
            else retainedBytes += bytes
        }
        cleanTemporaryFiles()
    }

    private fun cleanTemporaryFiles() {
        directory.listFiles { file -> file.isFile && TEMP_FILE_NAME.matches(file.name) }?.forEach(::discard)
    }

    private fun discard(file: File) {
        try {
            file.delete()
        } catch (_: SecurityException) {
            // Failure to remove disposable cache data must not stop live lyric loading.
        }
    }

    private fun digest(key: String): String = MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private companion object {
        val CACHE_FILE_NAME = Regex("[0-9a-f]{64}\\.json")
        val TEMP_FILE_NAME = Regex("[0-9a-f]{64}\\.tmp")
    }
}

internal const val LYRICS_FRESH_AGE_MS = 24L * 60 * 60 * 1_000
internal const val LYRICS_RETAINED_AGE_MS = 7L * 24 * 60 * 60 * 1_000

internal fun isRetainedLyricsAge(storedAtMs: Long, nowMs: Long): Boolean =
    storedAtMs > 0L && nowMs >= storedAtMs && nowMs - storedAtMs <= LYRICS_RETAINED_AGE_MS

internal fun isFreshLyricsAge(storedAtMs: Long, nowMs: Long): Boolean =
    isRetainedLyricsAge(storedAtMs, nowMs) && nowMs - storedAtMs <= LYRICS_FRESH_AGE_MS
