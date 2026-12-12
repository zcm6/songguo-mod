package com.songguomusic.app.data.cache

import android.content.Context
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemotePlaylist
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import retrofit2.HttpException

/** A successful metadata read keeps its original age when restored from disk. */
data class MetadataSnapshot<T>(val value: T, val updatedAtMs: Long) {
    fun isFresh(nowMs: Long = System.currentTimeMillis(), freshForMs: Long = METADATA_FRESH_MS): Boolean =
        updatedAtMs > 0L && nowMs >= updatedAtMs && nowMs - updatedAtMs < freshForMs

    fun isRetained(nowMs: Long = System.currentTimeMillis()): Boolean =
        updatedAtMs > 0L && nowMs >= updatedAtMs && nowMs - updatedAtMs <= METADATA_RETENTION_MS
}

/** Refresh failures accompany an existing value without presenting the refresh as successful. */
data class MetadataRefreshState(
    val isRefreshing: Boolean = false,
    val updatedAtMs: Long? = null,
    val isCached: Boolean = false,
    val errorMessage: String? = null,
)

const val METADATA_FRESH_MS = 10 * 60_000L
const val METADATA_RETENTION_MS = 14L * 24 * 60 * 60_000

/** The caller's state lock serializes the history shared by its outstanding reads. */
internal class ActiveReadRevisions<K : Any> {
    internal class Lease(val revision: Long)

    private val active = mutableSetOf<Lease>()
    private val changed = mutableMapOf<K, Long>()

    val changedKeyCount: Int get() = changed.size

    fun begin(revision: Long): Lease = Lease(revision).also { active.add(it) }

    fun contains(lease: Lease): Boolean = lease in active

    fun change(key: K, revision: Long) {
        if (active.isNotEmpty()) changed[key] = revision
    }

    fun revisionAt(key: K): Long = changed[key] ?: 0L

    fun keysChangedAfter(revision: Long): Set<K> =
        changed.filterValues { it > revision }.keys

    fun end(lease: Lease) {
        if (!active.remove(lease)) return
        val oldest = active.minOfOrNull { it.revision }
        if (oldest == null) changed.clear()
        else changed.values.removeAll { it <= oldest }
    }

    fun clear() {
        active.clear()
        changed.clear()
    }
}

/** Bounded completed results only. No requests, timers, account identity or disk ownership.
 * A larger single playlist may own the cache; its returned list is never truncated.
 * Values are caller-owned immutable results; published map structure is immutable. */
internal class PlaylistSongMemoryCache<K, V : Any> private constructor(
    private val state: MutableStateFlow<Map<K, V>>,
    private val maximumEntries: Int,
    private val maximumSongs: Int,
    private val songCount: (V) -> Int,
) : StateFlow<Map<K, V>> by state {
    constructor(maximumEntries: Int = 64, maximumSongs: Int = 40_000, songCount: (V) -> Int) :
        this(MutableStateFlow(emptyMap()), maximumEntries, maximumSongs, songCount)

    init { require(maximumEntries > 0 && maximumSongs > 0) }

    private val guard = Any()
    // Recency is separate from the published snapshot: a hit neither changes Map nor emits UI.
    private val recency = LinkedHashMap<K, Unit>(16, .75f, true)

    override var value: Map<K, V>
        get() = state.value
        set(value) { synchronized(guard) { publish(value) } }

    fun get(key: K): V? = synchronized(guard) {
        state.value[key]?.also { recency[key] = Unit }
    }

    /** All current call sites use short, side-effect-free Map transforms. */
    fun update(transform: (Map<K, V>) -> Map<K, V>) {
        synchronized(guard) { publish(transform(state.value)) }
    }

    private fun publish(proposed: Map<K, V>) {
        val old = state.value
        val next = LinkedHashMap(proposed)
        recency.keys.retainAll(next.keys)
        // Actual repository writes create a new CachedSongs value; promote those keys only.
        // Removal/account filters do not reorder surviving values.
        next.forEach { (key, value) ->
            if (old[key] !== value || !recency.containsKey(key)) recency[key] = Unit
        }
        val weights = HashMap<K, Int>(next.size)
        var total = 0L
        next.forEach { (key, value) ->
            val count = songCount(value)
            require(count >= 0) { "Song count must be non-negative" }
            weights[key] = count
            total += count.toLong()
        }
        while (next.size > maximumEntries || (total > maximumSongs.toLong() && next.size > 1)) {
            val oldest = recency.keys.first()
            recency.remove(oldest)
            next.remove(oldest)
            total -= checkNotNull(weights.remove(oldest)).toLong()
        }
        state.value = if (next.isEmpty()) emptyMap() else Collections.unmodifiableMap(next)
    }
}

/** Keeps the provider's explicit status separate from transport failures. */
class MetadataResponseException(val statusCode: Int, message: String) : Exception(message)

fun isTransientMetadataFailure(error: Throwable): Boolean = when (error) {
    is CancellationException -> false
    is MetadataResponseException -> error.statusCode == 408 || error.statusCode == 429 || error.statusCode in 500..599
    is HttpException -> error.code() == 408 || error.code() == 429 || error.code() in 500..599
    is SSLException -> false
    is IOException -> true
    else -> false
}

/**
 * Shares one read, including its failure, for an exact account/resource key. The repository owns
 * the scope so one screen leaving does not cancel another screen's read. Completed success
 * payloads are released here; the repository's bounded cache owns successful results.
 */
class MetadataReadCoordinator<K : Any, V>(
    private val scope: CoroutineScope,
    private val failureBackoffMs: Long = 3_000L,
    private val maxEntries: Int = 64,
    private val clock: () -> Long = System::currentTimeMillis,
    private val transientFailure: (Throwable) -> Boolean = ::isTransientMetadataFailure,
) {
    private data class FailedRead(val error: Throwable, val failedAtMs: Long)
    private val guard = Any()
    private val running = mutableMapOf<K, Deferred<V>>()
    private val failures = LinkedHashMap<K, FailedRead>(16, .75f, true)

    init {
        require(failureBackoffMs >= 0L && maxEntries > 0)
    }

    suspend fun read(key: K, load: suspend () -> V): V {
        val task = synchronized(guard) {
            val now = clock()
            failures.entries.removeAll { now < it.value.failedAtMs || now - it.value.failedAtMs >= failureBackoffMs }
            failures[key]?.let { throw it.error }
            running[key] ?: scope.async(start = CoroutineStart.LAZY) { load() }.also { created ->
                running[key] = created
                created.invokeOnCompletion { error ->
                    synchronized(guard) {
                        if (running[key] === created) {
                            running.remove(key)
                            if (error != null && transientFailure(error)) {
                                failures[key] = FailedRead(error, clock())
                                while (failures.size > maxEntries) failures.remove(failures.keys.first())
                            }
                        }
                    }
                }
            }
        }
        task.start()
        return task.await()
    }

    /** A confirmed mutation can clear its short failure backoff before an immediate new read. */
    fun forget(key: K) {
        synchronized(guard) { failures.remove(key) }
    }

    /** Owner/epoch invalidation retires its active reads as well as their failure receipts. */
    fun invalidate(predicate: (K) -> Boolean) {
        val retired = synchronized(guard) {
            failures.keys.removeAll(predicate)
            running.keys.filter(predicate).mapNotNull { running.remove(it) }
        }
        retired.forEach { it.cancel(CancellationException("Metadata owner changed")) }
    }
}

/** Account-owned song metadata. Short-lived audio URLs are resolved by the playback chain. */
@Singleton
class PlaylistSongDiskCache private constructor(
    private val files: MetadataSnapshotFiles,
) {
    @Inject constructor(@ApplicationContext context: Context, json: Json) :
        this(File(context.filesDir, "playlist_song_cache_v3"), json)

    internal constructor(directory: File, json: Json) : this(
        MetadataSnapshotFiles(directory, json, maximumFiles = 30, maximumTotalBytes = 64L * 1024 * 1024),
    )

    // v2 contains no account identity. Leave it intact without adopting its rows for a new owner.
    private val serializer = PlaylistSongSnapshot.serializer()

    suspend fun read(source: MusicSource, accountId: String, playlistId: String): MetadataSnapshot<List<Song>>? =
        readSnapshot(source, accountId, playlistId)?.let { MetadataSnapshot(it.value.songs, it.updatedAtMs) }

    suspend fun readSnapshot(source: MusicSource, accountId: String, playlistId: String): MetadataSnapshot<PlaylistSongSnapshot>? {
        val snapshot = files.read(source.name, accountId, playlistId, serializer,
            decodeValueDirectly = true) ?: return null
        if (!snapshot.value.matches(source, playlistId)) return null
        return snapshot.copy(value = snapshot.value.copy(songs = sanitize(source, snapshot.value.songs)))
    }

    suspend fun write(
        source: MusicSource,
        accountId: String,
        playlistId: String,
        songs: List<Song>,
        updatedAtMs: Long = System.currentTimeMillis(),
        neteaseMeta: RemotePlaylist? = null,
        platformMeta: PlatformPlaylist? = null,
        commit: ((() -> Unit) -> Boolean)? = null,
        isCurrent: suspend () -> Boolean = { true },
    ) {
        val value = PlaylistSongSnapshot(sanitize(source, songs), neteaseMeta, platformMeta)
        if (!value.matches(source, playlistId)) return
        files.write(source.name, accountId, playlistId, value, serializer, updatedAtMs,
            commit = commit, isCurrent = isCurrent)
    }

    suspend fun remove(source: MusicSource, accountId: String, playlistId: String) =
        files.remove(source.name, accountId, playlistId)

    private fun sanitize(source: MusicSource, songs: List<Song>): List<Song> = songs.map { original ->
        val song = original.withoutResolvedPlaybackQuality()
        if (source == MusicSource.KUGOU && "unplayable_reason" in song.platformData) {
            song.copy(platformData = song.platformData - "unplayable_reason")
        } else song
    }
}

/** The provider's real detail and its rows share one successful read time and atomic file. */
@Serializable
data class PlaylistSongSnapshot(
    val songs: List<Song>,
    val neteaseMeta: RemotePlaylist? = null,
    val platformMeta: PlatformPlaylist? = null,
) {
    internal fun matches(source: MusicSource, playlistId: String): Boolean {
        if (songs.any { it.source != source }) return false
        if (neteaseMeta != null && (source != MusicSource.NETEASE || neteaseMeta.id.toString() != playlistId)) return false
        if (platformMeta != null && (platformMeta.source != source || platformMeta.id != playlistId || source == MusicSource.NETEASE)) return false
        return neteaseMeta == null || platformMeta == null
    }
}

/** Small account-isolated metadata snapshots with independent freshness and retention. */
@Singleton
class PlaylistCatalogDiskCache @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
) {
    private val files = MetadataSnapshotFiles(File(context.filesDir, "playlist_catalog_cache_v2"), json,
        maximumFiles = 10, maximumTotalBytes = 16L * 1024 * 1024)
    private val neteaseSerializer = ListSerializer(RemotePlaylist.serializer())
    private val platformSerializer = ListSerializer(PlatformPlaylist.serializer())

    suspend fun readNetease(accountId: String): List<RemotePlaylist>? = readNeteaseSnapshot(accountId)?.value

    suspend fun readNeteaseSnapshot(accountId: String): MetadataSnapshot<List<RemotePlaylist>>? =
        read(MusicSource.NETEASE, accountId, neteaseSerializer)

    suspend fun writeNetease(
        accountId: String,
        playlists: List<RemotePlaylist>,
        updatedAtMs: Long = System.currentTimeMillis(),
        commit: ((() -> Unit) -> Boolean)? = null,
        isCurrent: suspend () -> Boolean = { true },
    ) = files.write(MusicSource.NETEASE.name, accountId, CATALOG_ID, playlists, neteaseSerializer, updatedAtMs,
        commit = commit, isCurrent = isCurrent)

    suspend fun readPlatform(source: MusicSource, accountId: String): List<PlatformPlaylist>? =
        readPlatformSnapshot(source, accountId)?.value

    suspend fun readPlatformSnapshot(source: MusicSource, accountId: String): MetadataSnapshot<List<PlatformPlaylist>>? =
        read(source, accountId, platformSerializer)

    suspend fun writePlatform(
        source: MusicSource,
        accountId: String,
        playlists: List<PlatformPlaylist>,
        updatedAtMs: Long = System.currentTimeMillis(),
        commit: ((() -> Unit) -> Boolean)? = null,
        isCurrent: suspend () -> Boolean = { true },
    ) = files.write(source.name, accountId, CATALOG_ID, playlists, platformSerializer, updatedAtMs,
        commit = commit, isCurrent = isCurrent)

    suspend fun remove(source: MusicSource, accountId: String) = files.remove(source.name, accountId, CATALOG_ID)

    private suspend fun <T> read(source: MusicSource, accountId: String, serializer: KSerializer<List<T>>): MetadataSnapshot<List<T>>? {
        files.read(source.name, accountId, CATALOG_ID, serializer)?.let { return it }
        // v1 catalogue file names already included the real account. Its original age is kept.
        // These legacy files remain untouched; v1 song files have no such ownership evidence.
        return withContext(Dispatchers.IO) {
            if (accountId.isBlank()) return@withContext null
            val digest = MessageDigest.getInstance("SHA-256").digest("${source.name}:$accountId".toByteArray())
                .joinToString("") { "%02x".format(it) }
            val file = File(context.filesDir, "playlist_catalog_cache_v1/$digest.json")
            if (!file.isFile || file.length() > 16 * 1024 * 1024) return@withContext null
            try {
                MetadataSnapshot(json.decodeFromString(serializer, file.readText()), file.lastModified())
                    .takeIf { it.isRetained() }
            } catch (_: IOException) {
                null
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    private companion object {
        const val CATALOG_ID = "catalog"
    }
}

/** Pure state machine. Its repository serializes transitions, never network I/O, with a mutex. */
internal class FavoriteStateLedger {
    data class ReadToken(val accountId: String, val epoch: Long, val revision: Long)
    class ReadLease internal constructor(internal val token: ReadToken, internal val lease: ActiveReadRevisions.Lease) {
        val accountId get() = token.accountId
    }
    data class Mutation(val read: ReadToken, val key: String, val revision: Long, val target: Boolean)

    private data class Pending(val mutation: Mutation, var key: String, val showPending: Boolean)
    private data class ConfirmedChange(val revision: Long, val liked: Boolean)

    private var accountId = ""
    private var epoch = 0L
    private var revision = 0L
    private var lastCompleteRead = 0L
    private val readRevisions = ActiveReadRevisions<String>()
    private val confirmedChanges = mutableMapOf<String, ConfirmedChange>()
    private val pending = LinkedHashMap<Long, Pending>()
    private var visible: FavoriteSnapshot? = null
    var confirmed: FavoriteSnapshot? = null
        private set

    fun bind(account: String): Boolean {
        if (accountId == account) return false
        accountId = account
        epoch++
        revision = 0L
        lastCompleteRead = 0L
        readRevisions.clear()
        confirmedChanges.clear()
        pending.clear()
        confirmed = null
        visible = null
        return true
    }

    fun token() = ReadToken(accountId, epoch, revision)
    fun isCurrent(token: ReadToken) = token.accountId == accountId && token.epoch == epoch
    fun isCurrent(read: ReadLease) = isCurrent(read.token) && readRevisions.contains(read.lease)

    fun beginRead(): ReadLease {
        revision++
        return ReadLease(token(), readRevisions.begin(revision))
    }

    fun endRead(read: ReadLease) {
        readRevisions.end(read.lease)
        if (readRevisions.changedKeyCount == 0) confirmedChanges.clear()
        else confirmedChanges.keys.removeAll { readRevisions.revisionAt(it) == 0L }
    }

    internal val retainedChangeCount: Int get() = readRevisions.changedKeyCount

    private fun noteChange(key: String, at: Long, liked: Boolean? = null) {
        if (readRevisions.revisionAt(key) < at) readRevisions.change(key, at)
        if (liked != null && readRevisions.revisionAt(key) != 0L &&
            (confirmedChanges[key]?.revision ?: 0L) < at) confirmedChanges[key] = ConfirmedChange(at, liked)
    }

    fun restore(snapshot: FavoriteSnapshot?) {
        if (confirmed == null) {
            confirmed = snapshot
            visible = null
        }
    }

    private fun bridges(incoming: Iterable<String>, changes: Set<String> = emptySet()) =
        FavoriteIdentityBridges().apply {
            confirmed?.known?.keys?.forEach(::observe)
            pending.values.forEach { observe(it.key) }
            changes.forEach(::observe)
            incoming.forEach(::observe)
        }

    /** A read can return a pair for an outstanding numeric-only write. Retain that identity
     * even when the read's membership value is stale. The pending value stays out of disk. */
    private fun refinePending(bridges: FavoriteIdentityBridges) {
        for (entry in pending.values) {
            val resolved = bridges.key(entry.key)
            if (resolved == entry.key) continue
            noteChange(resolved, entry.mutation.revision)
            entry.key = resolved
            visible = null
        }
    }

    private fun copyWithUpdates(
        previous: Map<String, Boolean>, updates: Map<String, Boolean>, bridges: FavoriteIdentityBridges,
    ): MutableMap<String, Boolean> {
        val result = previous.toMutableMap()
        if (updates.isEmpty()) return result
        // An accepted pair supersedes its former short spelling, including zero-padded v1 IDs.
        result.keys.removeAll { it !in updates && bridges.key(it) in updates }
        result.putAll(updates)
        return result
    }

    /** Both identifiers come from the song itself. A failed write rolls back membership while
     * preserving that verified link to a previously confirmed short record. */
    private fun learnPair(key: String, bridges: FavoriteIdentityBridges) {
        if (!key.startsWith("QQ:") || '|' !in key) return
        val previous = confirmed ?: return
        val value = previous.lookup(key) ?: return
        if (previous.known.keys.none { it != key && bridges.key(it) == key }) return
        confirmed = previous.copy(known = copyWithUpdates(previous.known, mapOf(key to value), bridges))
        visible = null
    }

    fun lookup(key: String): Boolean? = visibleSnapshot().lookup(key)

    fun visibleSnapshot(): FavoriteSnapshot {
        visible?.let { return it }
        val base = confirmed ?: FavoriteSnapshot(emptyMap())
        val visibleWrites = pending.values.filter(Pending::showPending)
        if (visibleWrites.isEmpty()) return base
        val bridges = bridges(emptyList())
        val updates = visibleWrites.associate { bridges.key(it.key) to it.mutation.target }
        return base.copy(known = copyWithUpdates(base.known, updates, bridges)).also { visible = it }
    }

    fun likedKeys(): Set<String> = visibleSnapshot().publishedLikedKeys()

    fun acceptRead(read: ReadLease, key: String, liked: Boolean, now: Long): Boolean {
        val start = read.lease.revision
        if (!isCurrent(read) || start < lastCompleteRead) return false
        val changes = readRevisions.keysChangedAfter(start)
        val bridges = bridges(listOf(key), changes)
        val resolved = bridges.key(key)
        if (resolved == UNKNOWN_QQ_FAVORITE) return false
        refinePending(bridges)
        if (pending.values.any { favoriteKeysMatch(it.key, resolved) } ||
            changes.any { favoriteKeysMatch(bridges.key(it), resolved) }) return false
        val previous = confirmed
        val values = copyWithUpdates(previous?.known.orEmpty(), mapOf(resolved to liked), bridges)
        confirmed = FavoriteSnapshot(values, previous?.complete == true, now)
        visible = null
        noteChange(resolved, start, liked)
        return true
    }

    fun acceptList(read: ReadLease, keys: Set<String>, complete: Boolean, now: Long, currentMembers: Boolean = false): Boolean {
        val start = read.lease.revision
        if (!isCurrent(read) || start < lastCompleteRead) return false
        val previous = confirmed
        val changes = readRevisions.keysChangedAfter(start)
        val bridges = bridges(keys, changes)
        refinePending(bridges)
        val protected = changes.mapTo(mutableSetOf(), bridges::key)
        pending.values.mapTo(protected) { it.key }
        val guard = FavoriteKeyMembership(protected)
        // The list may be the first evidence linking two contrary v1 entries. Keep the actual
        // confirmed response received since this list started, independent of map iteration order.
        val recent = mutableMapOf<String, ConfirmedChange>()
        for (raw in changes) {
            val receipt = confirmedChanges[raw] ?: continue
            val key = bridges.key(raw)
            if (receipt.revision > start && receipt.revision > (recent[key]?.revision ?: 0L)) recent[key] = receipt
        }
        val updates = mutableMapOf<String, Boolean>()
        for (raw in keys) {
            val key = bridges.key(raw)
            if (guard.matches(key)) continue
            // A verified current member of a partial account list supersedes an older observation.
            // Other partial sources supply hints and keep the last confirmed value.
            if (complete || currentMembers) updates[key] = true
            else if (key.startsWith("QQ:")) updates[key] = previous?.lookup(key) ?: true
            else if (previous?.lookup(key) == null) updates[key] = true
            if (!complete) updates[key]?.let { noteChange(key, start, it) }
        }
        val values = if (complete) updates else copyWithUpdates(previous?.known.orEmpty(), updates, bridges)
        var fullyKnown = complete || !currentMembers && previous?.complete == true
        // Retain original records when their values still disagree. Until a newer confirmation
        // resolves the pair, a conflicting short observation must remain unknown.
        if (protected.isNotEmpty()) {
            for ((raw, value) in previous?.known.orEmpty()) {
                if (guard.matches(bridges.key(raw))) values[raw] = value
            }
        }
        val preserved = mutableMapOf<String, Boolean>()
        for (key in protected) {
            val value = recent[key]?.liked ?: previous?.lookup(key)
            if (value == null) fullyKnown = false else preserved[key] = value
        }
        for (raw in changes) noteChange(bridges.key(raw), readRevisions.revisionAt(raw))
        recent.forEach { (key, receipt) -> noteChange(key, receipt.revision, receipt.liked) }
        if (complete) lastCompleteRead = start
        val merged = if (preserved.isEmpty()) values else copyWithUpdates(values, preserved, bridges)
        confirmed = FavoriteSnapshot(merged, fullyKnown, now)
        visible = null
        return true
    }

    fun beginMutation(key: String, target: Boolean, showPending: Boolean = true): Mutation {
        val bridges = bridges(listOf(key))
        val resolved = bridges.key(key)
        require(resolved != UNKNOWN_QQ_FAVORITE) { "歌曲缺少可核对的 QQ 音乐标识" }
        learnPair(resolved, bridges)
        refinePending(bridges)
        revision++
        noteChange(resolved, revision)
        val mutation = Mutation(token(), resolved, revision, target)
        pending[revision] = Pending(mutation, resolved, showPending)
        visible = null
        return mutation
    }

    fun finishMutation(mutation: Mutation, success: Boolean, now: Long): Boolean {
        if (!isCurrent(mutation.read)) return false
        val entry = pending[mutation.revision]?.takeIf { it.mutation === mutation } ?: return false
        val bridges = bridges(listOf(entry.key))
        val key = bridges.key(entry.key)
        revision++
        noteChange(key, revision, if (success) mutation.target else null)
        if (success) {
            val previous = confirmed
            val values = copyWithUpdates(previous?.known.orEmpty(), mapOf(key to mutation.target), bridges)
            confirmed = FavoriteSnapshot(values, previous?.complete == true, now)
            // An older success can be the rollback baseline of a newer pending action. Once the
            // newer success is confirmed, older responses cannot write that baseline again.
            pending.entries.removeAll { (order, older) ->
                order < mutation.revision && favoriteKeysMatch(bridges.key(older.key), key)
            }
        }
        pending.remove(mutation.revision)
        visible = null
        return true
    }
}
