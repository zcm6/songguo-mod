package com.songguomusic.app.data.remote

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Only unfinished requests are shared. Completed URLs, failures and scopes are never cached. */
internal class PlaybackRequestCoordinator<K : Any, V : Any>(private val capacity: Int = 32) {
    private class Flight<V>(
        val result: CompletableDeferred<V> = CompletableDeferred(),
        val owner: CompletableJob = SupervisorJob(),
        var waiters: Int = 0,
        var started: Boolean = false,
    )
    private val guard = Any()
    private val flights = mutableMapOf<K, Flight<V>>()

    init { require(capacity > 0) }

    suspend fun execute(key: K, load: suspend () -> V): V {
        coroutineContext.ensureActive()
        val context = coroutineContext
        val flight = synchronized(guard) {
            val existing = flights[key]
            if (existing != null && !existing.result.isCompleted) {
                existing.also { it.waiters++ }
            } else {
                // Completion can win before its callback acquires this monitor. A caller
                // arriving after completion must still start a fresh resolution.
                if (existing != null && flights[key] === existing) flights.remove(key)
                if (flights.size >= capacity) null else Flight<V>(waiters = 1).also { created ->
                    flights[key] = created
                    created.result.invokeOnCompletion {
                        synchronized(guard) {
                            if (flights[key] === created) flights.remove(key)
                        }
                        created.owner.complete()
                    }
                }
            }
        }
        // Do not evict an operation that still has a caller. Overflow retains the original
        // caller-owned behavior without making this registry or its retained keys unbounded.
        if (flight == null) return load()
        try {
            val start = synchronized(guard) {
                if (flight.started) false else { flight.started = true; true }
            }
            if (start) {
                // Install the entry and completion handler before starting real work. Starting
                // undispatched preserves the original resolver's initial synchronous execution.
                CoroutineScope(context.minusKey(Job) + flight.owner).launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        coroutineContext.ensureActive()
                        flight.result.complete(load())
                    } catch (failure: Throwable) {
                        flight.result.completeExceptionally(failure)
                    } finally {
                        flight.owner.complete()
                    }
                }
            }
            return flight.result.await()
        } finally {
            // An already-cancelled waiter must still release its lease without a suspending,
            // cancellable Mutex acquisition in finally.
            val cancel = synchronized(guard) {
                check(flight.waiters > 0)
                flight.waiters--
                if (flight.waiters == 0) {
                    if (flights[key] === flight) flights.remove(key)
                    true
                } else false
            }
            if (cancel) {
                flight.result.cancel()
                flight.owner.cancel()
            }
        }
    }

    /** Recheck each caller's live scope after awaiting; an obsolete account result is discarded. */
    suspend fun <S : Any> executeCurrent(
        capture: suspend () -> S,
        keyOf: (S) -> K,
        load: suspend (S) -> V,
        scopeChanged: () -> V,
        maxAttempts: Int = 3,
        allowed: (S) -> Boolean = { true },
    ): V {
        require(maxAttempts in 1..3)
        repeat(maxAttempts) {
            coroutineContext.ensureActive()
            val snapshot = capture()
            if (!allowed(snapshot)) return scopeChanged()
            val key = keyOf(snapshot)
            val value = execute(key) { load(snapshot) }
            coroutineContext.ensureActive()
            if (keyOf(capture()) == key) return value
        }
        coroutineContext.ensureActive()
        return scopeChanged()
    }
}
