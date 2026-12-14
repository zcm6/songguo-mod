package com.songguomusic.app.util

import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import coil3.disk.DiskCache
import okhttp3.CacheControl
import okhttp3.Headers
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import okio.EOFException
import okio.buffer
import okio.source

/**
 * Import an exact requested key from Coil 2.6's immutable, retired cache. The old
 * directory is never opened by Coil 3 or modified. All journal/file work is on IO.
 */
internal class LegacyArtworkCacheImporter(
    private val legacyDirectory: File?,
    private val destination: () -> DiskCache?,
) {
    private data class Stamp(val bytes: Long, val modified: Long)
    private data class Entry(val metadataBytes: Long, val imageBytes: Long)
    private data class Index(val stamp: Stamp, val entries: Map<String, Entry>)
    private val lane = ArtworkRequestGate()
    private val indexLock = Any()
    @Volatile private var index: Index? = null
    @Volatile private var legacyJournalKnown: Boolean? = null

    /** Non-blocking Main-thread check: avoids disk stat() syscalls after first IO verification. */
    fun mayHaveLegacyJournal(): Boolean =
        if (legacyDirectory == null) false else legacyJournalKnown != false

    fun hasLegacyJournal(): Boolean {
        val dir = legacyDirectory ?: return false
        return File(dir, "journal").isFile.also { legacyJournalKnown = it }
    }

    /** True means a destination entry is now available; never returns a live stream. */
    suspend fun importIfAbsent(key: String): Boolean {
        if (legacyDirectory == null || legacyJournalKnown == false || !isNetworkArtworkKey(key)) return false
        return lane.withRequest(key) {
            withContext(Dispatchers.IO) {
                if (!hasLegacyJournal()) return@withContext false
                val context = currentCoroutineContext()
                context.ensureActive()
                val cache = destination() ?: return@withContext false
                try {
                    val oldPath = checkNotNull(legacyDirectory).canonicalFile.toPath()
                    val newPath = cache.directory.toFile().canonicalFile.toPath()
                    if (oldPath.startsWith(newPath) || newPath.startsWith(oldPath)) return@withContext false
                    if (cache.openSnapshot(key)?.use { true } == true) return@withContext true
                    importEntry(key, cache, context)
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: IOException) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
        }
    }

    private fun importEntry(key: String, cache: DiskCache, context: CoroutineContext): Boolean {
        val directory = checkNotNull(legacyDirectory).canonicalFile
        val journal = File(directory, "journal")
        if (!journal.isFile) return false
        val before = Stamp(journal.length(), journal.lastModified())
        val entries = synchronized(indexLock) {
            index?.takeIf { it.stamp == before }?.entries ?: readJournal(journal, context)?.also {
                if (Stamp(journal.length(), journal.lastModified()) == before) index = Index(before, it)
            }
        } ?: return false
        // Do not publish a snapshot read while another process was rewriting its journal.
        if (Stamp(journal.length(), journal.lastModified()) != before) return false
        val hash = key.encodeUtf8().sha256().hex()
        val entry = entries[hash] ?: return false
        val metadata = File(directory, "$hash.0").canonicalFile
        val image = File(directory, "$hash.1").canonicalFile
        if (metadata.parentFile != directory || image.parentFile != directory ||
            !metadata.isFile || !image.isFile || metadata.length() != entry.metadataBytes ||
            image.length() != entry.imageBytes) return false
        val metadataStamp = Stamp(metadata.length(), metadata.lastModified())
        val imageStamp = Stamp(image.length(), image.lastModified())
        val translated = translateMetadata(metadata, key) ?: return false
        context.ensureActive()
        val editor = cache.openEditor(key) ?: return false
        var committed = false
        try {
            cache.fileSystem.write(editor.metadata) { write(translated) }
            var copied = 0L
            image.inputStream().use { input ->
                cache.fileSystem.sink(editor.data).buffer().use { output ->
                    val bytes = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        context.ensureActive()
                        val count = input.read(bytes)
                        if (count < 0) break
                        output.write(bytes, 0, count)
                        copied += count
                    }
                }
            }
            context.ensureActive()
            if (copied != entry.imageBytes ||
                Stamp(metadata.length(), metadata.lastModified()) != metadataStamp ||
                Stamp(image.length(), image.lastModified()) != imageStamp ||
                Stamp(journal.length(), journal.lastModified()) != before) return false
            val snapshot = editor.commitAndOpenSnapshot()
            committed = true
            return snapshot?.use { true } ?: false
        } finally {
            // Remove only this editor's partial files; a committed editor is closed.
            if (!committed) runCatching { editor.abort() }
        }
    }

    private fun readJournal(journal: File, context: CoroutineContext): Map<String, Entry>? {
        journal.source().buffer().use { source ->
            if (source.readUtf8LineStrict() != "libcore.io.DiskLruCache" ||
                source.readUtf8LineStrict() != "1" || source.readUtf8LineStrict() != "1" ||
                source.readUtf8LineStrict() != "2" || source.readUtf8LineStrict().isNotEmpty()) return null
            val entries = mutableMapOf<String, Entry>()
            while (!source.exhausted()) {
                context.ensureActive()
                val line = try { source.readUtf8LineStrict() } catch (_: EOFException) {
                    // A trailing partial mutation cannot make a previously clean key safe.
                    val tail = source.readUtf8().split(' ')
                    if (tail.firstOrNull() == "READ") break
                    val prefix = tail.getOrNull(1).orEmpty()
                    if (prefix.isEmpty() || !prefix.all { it in "0123456789abcdef" }) return null
                    entries.keys.filter { it.startsWith(prefix) }.forEach { entries.remove(it) }
                    break
                }
                val fields = line.split(' ')
                val hash = fields.getOrNull(1) ?: return null
                if (!HASH.matches(hash)) return null
                when (fields[0]) {
                    "CLEAN" -> {
                        if (fields.size != 4) return null
                        val metadataBytes = fields[2].toLongOrNull() ?: return null
                        val imageBytes = fields[3].toLongOrNull() ?: return null
                        if (metadataBytes < 0 || imageBytes <= 0) return null
                        entries[hash] = Entry(metadataBytes, imageBytes)
                    }
                    "DIRTY", "REMOVE" -> {
                        if (fields.size != 2) return null
                        entries.remove(hash)
                    }
                    "READ" -> if (fields.size != 2) return null
                    else -> return null
                }
            }
            return entries
        }
    }

    private fun translateMetadata(file: File, key: String): ByteArray? {
        // Coil 2 explicitly supports a manually cached body with empty metadata.
        if (file.length() == 0L) return ByteArray(0)
        file.source().buffer().use { source ->
            val sent = source.readUtf8LineStrict().toLongOrNull() ?: return null
            val received = source.readUtf8LineStrict().toLongOrNull() ?: return null
            val tls = source.readUtf8LineStrict().toIntOrNull() ?: return null
            if (key.startsWith("https://", ignoreCase = true) && tls <= 0) return null
            val count = source.readUtf8LineStrict().toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val headers = Headers.Builder()
            repeat(count) {
                val line = source.readUtf8LineStrict()
                val colon = line.indexOf(':')
                if (colon <= 0) return null
                headers.addUnsafeNonAscii(line.substring(0, colon), line.substring(colon + 1))
            }
            val parsedHeaders = headers.build()
            if (!source.exhausted() || CacheControl.parse(parsedHeaders).noStore) return null
            // v2 has no status field. 200 here denotes an already-cached successful
            // image, not evidence of a newly performed HTTP 200 network request.
            return Buffer().apply {
                writeDecimalLong(200).writeByte(10)
                writeDecimalLong(sent).writeByte(10)
                writeDecimalLong(received).writeByte(10)
                writeDecimalLong(parsedHeaders.size.toLong()).writeByte(10)
                // v2 writes "Name: value", while v3's reader does not trim the value.
                // Serialize parsed OWS-free values so dates and MIME types remain usable.
                for (i in 0 until parsedHeaders.size) {
                    writeUtf8(parsedHeaders.name(i)).writeByte(':'.code)
                        .writeUtf8(parsedHeaders.value(i)).writeByte(10)
                }
            }.readByteArray()
        }
    }

    private companion object {
        val HASH = Regex("[0-9a-f]{64}")
    }
}

internal fun isNetworkArtworkKey(value: String): Boolean =
    value.startsWith("https://", ignoreCase = true) || value.startsWith("http://", ignoreCase = true)
