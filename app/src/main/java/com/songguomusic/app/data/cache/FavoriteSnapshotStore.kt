package com.songguomusic.app.data.cache

import android.content.Context
import com.songguomusic.app.data.model.MusicSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Only confirmed cloud state belongs here; an absent partial entry is not "unliked". */
@Serializable
data class FavoriteSnapshot(
    val known: Map<String, Boolean>,
    val complete: Boolean = false,
    val updatedAtMs: Long = 0L,
) {
    internal val qqBridges by lazy(LazyThreadSafetyMode.PUBLICATION) {
        FavoriteIdentityBridges().apply { known.keys.forEach(::observe) }
    }
    internal val qqFacts by lazy(LazyThreadSafetyMode.PUBLICATION) {
        QqFavoriteFacts(qqBridges).apply { known.forEach { (key, liked) -> add(key, liked) } }
    }

    fun lookup(key: String): Boolean? = if (key.startsWith("QQ:")) qqFacts.lookup(key, complete)
        else known[key] ?: if (complete) false else null
}

@Singleton
class FavoriteSnapshotStore @Inject constructor(
    @ApplicationContext context: Context,
    json: Json,
) {
    private val files = FavoriteSnapshotFiles(File(context.filesDir, "favorite_snapshots_v1"), json)

    suspend fun read(source: MusicSource, accountId: String): FavoriteSnapshot? =
        files.read(source.name, accountId)

    suspend fun write(source: MusicSource, accountId: String, snapshot: FavoriteSnapshot) =
        files.write(source.name, accountId, snapshot)

    suspend fun remove(source: MusicSource, accountId: String) = files.remove(source.name, accountId)
}

/** Small, account-isolated projection, not a second music database or credential store. */
internal class FavoriteSnapshotFiles(private val directory: File, private val json: Json) {
    private val lock = Mutex()

    suspend fun read(source: String, accountId: String): FavoriteSnapshot? = withContext(Dispatchers.IO) {
        if (accountId.isBlank()) return@withContext null
        lock.withLock {
            val file = file(source, accountId)
            if (!file.isFile || file.length() > MAX_BYTES) return@withLock null
            try {
                json.decodeFromString<FavoriteSnapshot>(file.readText())
            } catch (_: IOException) {
                null
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    suspend fun write(source: String, accountId: String, snapshot: FavoriteSnapshot): Unit =
        withContext(Dispatchers.IO) {
            if (accountId.isBlank()) return@withContext
            lock.withLock {
                // Cache failure must not turn an accepted cloud mutation into a failed action.
                try {
                    directory.mkdirs()
                    val target = file(source, accountId)
                    val temporary = File(directory, "${target.name}.tmp")
                    val encoded = json.encodeToString(snapshot)
                    if (encoded.toByteArray().size > MAX_BYTES) return@withLock
                    temporary.writeText(encoded)
                    try {
                        Files.move(temporary.toPath(), target.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } catch (_: IOException) {
                    // Keep the previous complete file. A partial temporary file is never read.
                }
            }
        }

    suspend fun remove(source: String, accountId: String): Unit = withContext(Dispatchers.IO) {
        if (accountId.isBlank()) return@withContext
        lock.withLock {
            file(source, accountId).delete()
            File(directory, "${file(source, accountId).name}.tmp").delete()
            Unit
        }
    }

    private fun file(source: String, accountId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$source\u0000$accountId".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$digest.json")
    }

    private companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}
