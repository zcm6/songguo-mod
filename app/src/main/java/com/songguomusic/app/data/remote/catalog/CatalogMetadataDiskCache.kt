package com.songguomusic.app.data.remote.catalog

import android.content.Context
import com.songguomusic.app.data.cache.MetadataReadCoordinator
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.cache.MetadataSnapshotFiles
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogAlbumDetail
import com.songguomusic.app.data.model.CatalogArtistDetail
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
enum class CatalogMetadataKind { ARTIST, ALBUM, ARTIST_SONGS, ALBUM_SONGS, ARTIST_ALBUMS }

/** This release admits only the providers' explicitly anonymous detail/page endpoints. */
@Serializable
data class CatalogMetadataChange(
    val source: MusicSource,
    val kind: CatalogMetadataKind,
    val referenceId: String,
    val secondaryId: String? = null,
    val offset: Int = 0,
    val limit: Int = 0,
    @Transient val state: MetadataRefreshState = MetadataRefreshState(),
    @Transient val contentUpdated: Boolean = false,
)

@Serializable
internal data class CatalogMetadataPayload(
    val artist: CatalogArtistDetail? = null,
    val album: CatalogAlbumDetail? = null,
    val songs: CatalogPage<Song>? = null,
    val albums: CatalogPage<CatalogAlbum>? = null,
) {
    fun sanitized(): CatalogMetadataPayload = copy(
        album = album?.copy(songs = album.songs.copy(items = album.songs.items.map(Song::withoutResolvedPlaybackQuality))),
        songs = songs?.copy(items = songs.items.map(Song::withoutResolvedPlaybackQuality)),
    )

    fun matches(key: CatalogMetadataChange): Boolean {
        if (listOfNotNull(artist, album, songs, albums).size != 1) return false
        return when (key.kind) {
            CatalogMetadataKind.ARTIST -> artist?.artist?.let {
                it.source == key.source && it.id == key.referenceId && it.isValidCatalogReference()
            } == true
            CatalogMetadataKind.ALBUM -> album?.let { detail ->
                val reference = detail.album
                reference.source == key.source && reference.isValidCatalogReference() &&
                    (reference.id == key.referenceId ||
                        (key.source == MusicSource.QQ && reference.secondaryId == key.referenceId)) &&
                    detail.songs.items.all { it.source == key.source }
            } == true
            CatalogMetadataKind.ARTIST_SONGS, CatalogMetadataKind.ALBUM_SONGS ->
                songs?.items?.all { it.source == key.source } == true
            CatalogMetadataKind.ARTIST_ALBUMS -> albums?.items?.all {
                it.source == key.source && it.isValidCatalogReference()
            } == true
        }
    }
}

@Singleton
class CatalogMetadataDiskCache @Inject constructor(
    @ApplicationContext context: Context,
    json: Json,
) {
    internal val cache = CatalogMetadataCache(
        files = MetadataSnapshotFiles(File(context.cacheDir, "catalog_metadata_v1"), json,
            maximumFiles = 128, maximumBytes = 4 * 1024 * 1024,
            maximumTotalBytes = 32L * 1024 * 1024),
        json = json,
    )
}

/** Successful snapshots retain their real age. A failed refresh never replaces one. */
internal class CatalogMetadataCache(
    private val files: MetadataSnapshotFiles? = null,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val snapshot: MetadataSnapshot<CatalogMetadataPayload>, val bytes: Long)
    private val memory = LinkedHashMap<CatalogMetadataChange, Entry>(48, .75f, true)
    private var retainedBytes = 0L
    private val refreshing = mutableMapOf<CatalogMetadataChange, Job>()
    private val refreshStates = LinkedHashMap<CatalogMetadataChange, MetadataRefreshState>(48, .75f, true)
    private val changes = MutableSharedFlow<CatalogMetadataChange>(extraBufferCapacity = 64,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val metadataChanges = changes.asSharedFlow()
    private val reads = MetadataReadCoordinator<CatalogMetadataChange, CatalogMetadataPayload>(scope,
        transientFailure = { error ->
            if (error is CatalogLoadException) error.cause?.let(::isTransientMetadataFailure) == true
            else isTransientMetadataFailure(error)
        })

    fun refreshState(key: CatalogMetadataChange): MetadataRefreshState = synchronized(refreshStates) {
        refreshStates[key.catalogRequestIdentity()] ?: MetadataRefreshState()
    }

    suspend fun read(
        key: CatalogMetadataChange,
        freshForMs: Long,
        force: Boolean,
        loader: suspend () -> CatalogMetadataPayload,
    ): CatalogMetadataPayload = withContext(Dispatchers.Default) {
        currentCoroutineContext().ensureActive()
        requirePublicRequest(key)
        val cached = memorySnapshot(key) ?: restore(key)
        currentCoroutineContext().ensureActive()
        if (!force && cached != null) {
            publish(key, refreshState(key).copy(updatedAtMs = cached.updatedAtMs, isCached = true), notify = false)
            if (!cached.isFresh(nowMs(), freshForMs)) refreshInBackground(key, cached, loader)
            return@withContext cached.value
        }
        if (force) reads.forget(key)
        try {
            refresh(key, loader, cached)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            cached?.takeIf { it.isRetained(nowMs()) }?.value ?: throw error
        }
    }

    private suspend fun restore(key: CatalogMetadataChange): MetadataSnapshot<CatalogMetadataPayload>? {
        val saved = files?.read(key.source.name, PUBLIC_OWNER, resourceId(key), CatalogMetadataPayload.serializer())
            ?: return null
        if (!saved.value.matches(key)) {
            files?.remove(key.source.name, PUBLIC_OWNER, resourceId(key))
            return null
        }
        val clean = saved.copy(value = saved.value.sanitized())
        remember(key, clean)
        return clean
    }

    private fun memorySnapshot(key: CatalogMetadataChange): MetadataSnapshot<CatalogMetadataPayload>? = synchronized(memory) {
        val entry = memory[key] ?: return@synchronized null
        if (entry.snapshot.isRetained(nowMs())) entry.snapshot else {
            retainedBytes -= memory.remove(key)?.bytes ?: 0L
            null
        }
    }

    private fun refreshInBackground(
        key: CatalogMetadataChange,
        cached: MetadataSnapshot<CatalogMetadataPayload>,
        loader: suspend () -> CatalogMetadataPayload,
    ) {
        val job = synchronized(refreshing) {
            if (refreshing.containsKey(key) || refreshing.size >= 8) return
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    refresh(key, loader, cached)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The existing public snapshot stays visible and keeps its original age.
                }
            }.also { created ->
                refreshing[key] = created
                created.invokeOnCompletion {
                    synchronized(refreshing) {
                        if (refreshing[key] === created) refreshing.remove(key)
                    }
                }
            }
        }
        job.start()
    }

    private suspend fun refresh(
        key: CatalogMetadataChange,
        loader: suspend () -> CatalogMetadataPayload,
        cached: MetadataSnapshot<CatalogMetadataPayload>?,
    ): CatalogMetadataPayload = reads.read(key) {
        val previous = cached?.takeIf { it.isRetained(nowMs()) } ?: memorySnapshot(key)
        publish(key, MetadataRefreshState(isRefreshing = true, updatedAtMs = previous?.updatedAtMs, isCached = previous != null))
        try {
            currentCoroutineContext().ensureActive()
            val loaded = loader().sanitized()
            if (!loaded.matches(key)) throw CatalogLoadException("平台资料与当前页面不匹配，请重试")
            currentCoroutineContext().ensureActive()
            val snapshot = MetadataSnapshot(loaded, nowMs())
            files?.write(key.source.name, PUBLIC_OWNER, resourceId(key), loaded, CatalogMetadataPayload.serializer(),
                snapshot.updatedAtMs, isCurrent = {
                    currentCoroutineContext().ensureActive()
                    true
                })
            currentCoroutineContext().ensureActive()
            remember(key, snapshot)
            publish(key, MetadataRefreshState(updatedAtMs = snapshot.updatedAtMs), contentUpdated = true)
            loaded
        } catch (cancelled: CancellationException) {
            publish(key, refreshState(key).copy(isRefreshing = false))
            throw cancelled
        } catch (error: Exception) {
            publish(key, MetadataRefreshState(updatedAtMs = previous?.updatedAtMs, isCached = previous != null,
                errorMessage = (error as? CatalogLoadException)?.message ?: "资料暂时无法更新，请稍后重试"))
            throw error
        }
    }

    private fun publish(
        key: CatalogMetadataChange,
        state: MetadataRefreshState,
        contentUpdated: Boolean = false,
        notify: Boolean = true,
    ) {
        val changed = synchronized(refreshStates) {
            val previous = refreshStates.put(key.catalogRequestIdentity(), state)
            while (refreshStates.size > 128) refreshStates.remove(refreshStates.keys.first())
            previous != state
        }
        if (notify && (changed || contentUpdated)) changes.tryEmit(key.copy(state = state, contentUpdated = contentUpdated))
    }

    private fun remember(key: CatalogMetadataChange, snapshot: MetadataSnapshot<CatalogMetadataPayload>) {
        val bytes = json.encodeToString(snapshot.value).toByteArray(Charsets.UTF_8).size.toLong()
        if (bytes > 4L * 1024 * 1024) return
        synchronized(memory) {
            memory.put(key, Entry(snapshot, bytes))?.let { retainedBytes -= it.bytes }
            retainedBytes += bytes
            val iterator = memory.entries.iterator()
            while (memory.size > 48 || retainedBytes > 8L * 1024 * 1024) {
                retainedBytes -= iterator.next().value.bytes
                iterator.remove()
            }
        }
    }

    private fun requirePublicRequest(key: CatalogMetadataChange) {
        val publicSource = when (key.source) {
            MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN -> true
            // Anonymous Qishui artist and album endpoints use a single native ID.
            MusicSource.QISHUI -> key.secondaryId == null
            else -> false
        }
        require(publicSource && validCatalogId(key.source, key.referenceId))
        require(key.offset >= 0 && key.limit in 0..50)
    }

    private fun resourceId(key: CatalogMetadataChange): String = json.encodeToString(key)

    private companion object {
        const val PUBLIC_OWNER = "anonymous-public-v1"
    }
}

internal fun CatalogMetadataChange.catalogRequestIdentity(): CatalogMetadataChange =
    copy(state = MetadataRefreshState(), contentUpdated = false)
