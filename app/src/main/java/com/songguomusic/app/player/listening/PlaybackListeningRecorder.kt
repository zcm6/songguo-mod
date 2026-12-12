package com.songguomusic.app.player.listening

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.songguomusic.app.data.listening.ListeningTrackMetadata
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID

/** Disk boundary. Inputs are sampled before this boundary is reached. */
interface PlaybackListeningStore {
    suspend fun initialize(): ListeningRecorderBootstrap
    suspend fun commit(write: ListeningWrite, mutationEpoch: Long)
    suspend fun commit(write: ListeningWrite, mutationEpoch: Long, metadata: ListeningTrackMetadata?) =
        commit(write, mutationEpoch)
}

data class ListeningRecorderBootstrap(
    val recoverySnapshots: List<ListeningEventSnapshot> = emptyList(),
    val recordingEnabled: Boolean = true,
    val mutationEpoch: Long = 0,
)

/** Serial ledger runner. submit never waits for disk and never substitutes a processing time. */
class PlaybackListeningRecorder(
    private val processSessionId: String,
    private val clock: ListeningClock,
    private val idFactory: ListeningIdFactory,
    private val store: PlaybackListeningStore,
    scope: CoroutineScope,
) {
    private sealed interface Command {
        data class Sample(val input: ListeningInput, val metadata: ListeningTrackMetadata?) : Command
        data class Barrier(val result: CompletableDeferred<Unit>) : Command
        data class Pause(val input: ListeningInput, val result: CompletableDeferred<Unit>) : Command
        data class Restart(val input: ListeningInput?, val metadata: ListeningTrackMetadata?, val reset: Boolean, val result: CompletableDeferred<Unit>) : Command
        data class Close(val result: CompletableDeferred<Unit>) : Command
    }

    private val commands = Channel<Command>(256)
    private val overflowed = AtomicBoolean(false)
    private val _failure = MutableStateFlow<String?>(null)
    val failure: StateFlow<String?> = _failure.asStateFlow()
    private var reducer: ListeningEventReducer? = null
    private var mutationEpoch = 0L
    private var managementPaused = false
    private val pending = linkedMapOf<String, Pending>()
    private val metadataByEvent = mutableMapOf<String, ListeningTrackMetadata>()
    private data class Pending(val write: ListeningWrite, val metadata: ListeningTrackMetadata?)

    private val worker = scope.launch(Dispatchers.IO) {
        initialize()
        for (command in commands) {
            when (command) {
                is Command.Sample -> if (!managementPaused && !overflowed.get()) {
                    accept(command.input, command.metadata)
                }
                is Command.Barrier -> completeBarrier(command.result)
                is Command.Pause -> {
                    managementPaused = true
                    accept(command.input, null)
                    completeBarrier(command.result)
                }
                is Command.Restart -> {
                    if (managementPaused && !command.reset) {
                        // Retrying persistence does not authorize the end of a management gap.
                        completeBarrier(command.result)
                        continue
                    }
                    persistPending()
                    if (pending.isEmpty()) {
                        if (command.reset || reducer == null || overflowed.get() || managementPaused) {
                            // Management changed the persisted epoch or a sample was dropped. Only
                            // confirmed disk state is safe in those cases. An ordinary disk retry
                            // keeps the live event, its metadata and its original sample anchor.
                            initialize(recoverSameProcess = reducer != null)
                        } else {
                            _failure.value = null
                        }
                        if (reducer != null && _failure.value == null) {
                            overflowed.set(false)
                            managementPaused = false
                            command.input?.let { original ->
                                val checkpoint = if (original.boundary == null) original.copy(
                                    boundary = ListeningBoundary(
                                        UUID.randomUUID().toString(), ListeningBoundaryKind.CHECKPOINT,
                                        beforeState = original.state,
                                    ),
                                ) else original
                                accept(checkpoint, command.metadata)
                            }
                        }
                    }
                    completeBarrier(command.result)
                }
                is Command.Close -> {
                    command.result.complete(Unit)
                    break
                }
            }
        }
    }

    private suspend fun initialize(recoverSameProcess: Boolean = false) {
        try {
            val bootstrap = store.initialize()
            mutationEpoch = bootstrap.mutationEpoch
            reducer = ListeningEventReducer(
                processSessionId, clock, idFactory,
                bootstrap.recordingEnabled, bootstrap.recoverySnapshots,
            )
            metadataByEvent.clear()
            reducer!!.recoverySnapshots.forEach {
                val recovered = if (recoverSameProcess && it.processSessionId == processSessionId) {
                    it.copy(endReason = ListeningEndReason.CONTEXT_CHANGED_UNOBSERVED)
                } else it
                pending[it.eventId] = Pending(ListeningWrite(ListeningWriteKind.END, recovered), null)
            }
            _failure.value = null
            persistPending()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reducer = null
            _failure.value = "聆听记录尚未就绪，请重试；等待期间不会补录"
        }
    }

    private suspend fun accept(input: ListeningInput, metadata: ListeningTrackMetadata?) {
        val active = reducer ?: return
        try {
            val previousId = active.currentEventId
            val output = active.reduceForPersistence(input)
            val currentId = active.currentEventId
            if (currentId != null && metadata != null) {
                metadataByEvent.putIfAbsent(currentId, metadata)
            }
            output.writes.forEach { write ->
                if (pending.size >= 64 && write.snapshot.eventId !in pending) {
                    overflowed.set(true)
                    _failure.value = "聆听记录写入缓冲已满，记录暂时暂停，请重试"
                    return
                }
                pending[write.snapshot.eventId] = Pending(write, metadataByEvent[write.snapshot.eventId])
            }
            if (previousId != null && previousId != currentId && previousId !in pending) {
                metadataByEvent.remove(previousId)
            }
            if (output.writes.isNotEmpty()) persistPending()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            overflowed.set(true)
            _failure.value = "聆听记录采样失败，记录暂时暂停，请重试"
        }
    }

    private suspend fun persistPending() {
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val (_, next) = iterator.next()
            try {
                store.commit(next.write, mutationEpoch, next.metadata)
                if (next.write.snapshot.status == ListeningEventStatus.ENDED) {
                    metadataByEvent.remove(next.write.snapshot.eventId)
                }
                iterator.remove()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                // Non-retryable schema/source rejection must not head-of-line deadlock all subsequent writes.
                metadataByEvent.remove(next.write.snapshot.eventId)
                iterator.remove()
            } catch (_: Exception) {
                _failure.value = "聆听记录未能保存，请重试；播放不受影响"
                return
            }
        }
        if (reducer != null && !overflowed.get()) _failure.value = null
    }

    private suspend fun completeBarrier(result: CompletableDeferred<Unit>) {
        persistPending()
        val failure = _failure.value
        if (failure != null || pending.isNotEmpty() || reducer == null) {
            result.completeExceptionally(PlaybackListeningFailureException(failure ?: "聆听记录未能保存"))
        } else result.complete(Unit)
    }

    fun submit(input: ListeningInput, metadata: ListeningTrackMetadata? = null): Boolean {
        if (overflowed.get()) return false
        val accepted = commands.trySend(Command.Sample(input, metadata)).isSuccess
        if (!accepted) {
            overflowed.set(true)
            _failure.value = "聆听记录采样缓冲已满，记录暂时暂停，请重试"
        }
        return accepted
    }

    suspend fun flush() {
        val result = CompletableDeferred<Unit>()
        commands.send(Command.Barrier(result))
        result.await()
    }

    suspend fun pauseForManagement(input: ListeningInput) {
        val result = CompletableDeferred<Unit>()
        commands.send(Command.Pause(input, result))
        result.await()
    }

    suspend fun retry(input: ListeningInput? = null, metadata: ListeningTrackMetadata? = null) {
        val result = CompletableDeferred<Unit>()
        commands.send(Command.Restart(input, metadata, false, result))
        result.await()
    }

    suspend fun resumeAfterManagement(input: ListeningInput, metadata: ListeningTrackMetadata? = null) {
        val result = CompletableDeferred<Unit>()
        commands.send(Command.Restart(input, metadata, true, result))
        result.await()
    }

    suspend fun close() {
        val result = CompletableDeferred<Unit>()
        commands.send(Command.Close(result))
        result.await()
        worker.join()
        commands.close()
    }
}

class PlaybackListeningFailureException(message: String) : IllegalStateException(message)
