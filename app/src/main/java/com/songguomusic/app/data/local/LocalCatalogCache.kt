package com.songguomusic.app.data.local

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class VolumeRevision(val version: String?, val generation: Long)

internal class LocalCatalogCache(
    private val canReadAll: () -> Boolean,
    private val elapsedMillis: () -> Long,
    private val revisions: suspend () -> Map<String, VolumeRevision>?,
    private val scan: suspend () -> LocalAudioCatalog?,
) {
    private data class Snapshot(val loadedAt: Long, val fullAccess: Boolean,
        val volumes: Map<String, VolumeRevision>?, val catalog: LocalAudioCatalog)

    // 独立标识区分两次空缓存。失效操作不会被更早开始的扫描覆盖。
    private class State(val snapshot: Snapshot? = null)
    private val cache = AtomicReference(State())
    private val lock = Mutex()
    val hasFullAccess: Boolean get() = canReadAll()

    suspend fun load(forceRefresh: Boolean, checkMediaChanges: Boolean): LocalAudioCatalog? {
        val observed = cache.get()
        return lock.withLock {
            val state = cache.get()
            val fullAccess = canReadAll()
            val volumes = if (checkMediaChanges && fullAccess) revisions() else null
            val current = state.snapshot
            if (current != null && current.fullAccess == fullAccess && elapsedMillis() - current.loadedAt < 60_000L) {
                val refreshedWhileWaiting = observed !== state
                val mediaUnchanged = !checkMediaChanges || current.volumes == volumes && (volumes != null || refreshedWhileWaiting)
                if (mediaUnchanged && (!forceRefresh || refreshedWhileWaiting)) {
                    return@withLock current.catalog.takeIf { cache.get() === state && canReadAll() == fullAccess }
                }
            }
            val catalog = try {
                scan()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                cache.compareAndSet(state, State())
                throw error
            }
            if (catalog == null || canReadAll() != fullAccess) {
                cache.compareAndSet(state, State())
                return@withLock null
            }
            val next = State(Snapshot(elapsedMillis(), fullAccess, volumes, catalog))
            if (cache.compareAndSet(state, next)) catalog else null
        }
    }

    fun invalidate() {
        cache.set(State())
    }
}
