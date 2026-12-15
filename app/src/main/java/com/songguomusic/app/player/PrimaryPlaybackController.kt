package com.songguomusic.app.player

import androidx.media3.common.Player
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Travels with the MediaItem, including when a pre-armed deck becomes primary. */
internal data class PrimaryMedia(val stableKey: String, val owner: PlaybackAuthority, val queueItemUid: Long)

/** Ordinary starts expire on any focus loss. Recovery borrows the interruption session's live permit. */
internal class PlaybackStart(
    private val focus: SharedAudioFocusManager,
    val interruptionCheck: (() -> Boolean)? = null,
) {
    private val lossGeneration = focus.lossGeneration

    fun isAuthorized(): Boolean = interruptionCheck?.invoke() ?: (focus.lossGeneration == lossGeneration)
}

/** Main-thread owner of the primary timeline and the focus retained during URL resolution. */
internal class PrimaryPlaybackController(
    private val authorities: PlaybackAuthorities,
    private val focus: SharedAudioFocusManager,
    private val player: () -> Player?,
    private val installed: () -> PrimaryMedia?,
    private val onDetached: () -> Unit,
    private val overlapActive: () -> Boolean,
) {
    // A queue request keeps its initial token even when a later Play or refresh takes ownership.
    private var operationToken = 0L
    var request = 0L
        private set
    private var failedRequest: Long? = null
    var pendingStart: PlaybackStart? = null
        private set

    fun advance(start: PlaybackStart? = null): Long {
        request = claimOperation(start)
        return request
    }

    private fun claimOperation(start: PlaybackStart?): Long {
        failedRequest = null
        pendingStart = start
        return ++operationToken
    }

    /** Refresh runs within the current queue request and has its own URL generation. */
    fun beginRefresh(start: PlaybackStart?) {
        claimOperation(start)
    }

    fun finishStart(generation: Long) {
        if (generation == request) pendingStart = null
    }

    fun replacementStart(livePlayback: Boolean): PlaybackStart? {
        if (focus.isDelayedFocusPending) return null
        val pending = pendingStart
        if (pending != null) return pending.takeIf { it.isAuthorized() }
        return if (livePlayback) PlaybackStart(focus) else null
    }

    fun startPending(generation: Long, start: (PlaybackStart) -> Boolean): Boolean {
        val pending = pendingStart ?: return false
        return generation == request && pending.isAuthorized() && start(pending)
    }

    fun clearQueue(): Long {
        val generation = advance()
        detach()
        focus.abandonFocus()
        return generation
    }

    fun identity(song: Song, queueItemUid: Long) = PrimaryMedia(song.stableKey, authorities.owner(song), queueItemUid)

    fun matches(selected: Song?, queueItemUid: Long?): Boolean =
        selected != null && queueItemUid != null && installed() == identity(selected, queueItemUid)

    fun manualFadeOwners(selected: Song?, uid: Long?, target: Song, removedUid: Long?): CrossfadeOwners? {
        // Removal advances the queue first. Only the exact removed occurrence may supply its tail.
        val outgoing = installed() ?: return null
        val expectedUid = removedUid ?: uid ?: return null
        if (selected == null || outgoing != identity(selected, expectedUid)) return null
        return CrossfadeOwners(outgoing.owner, authorities.owner(target))
    }

    fun fadeOutgoing(active: Player, fade: PlaybackAudioFadeController, generation: Long) {
        val outgoing = installed()
        fade.fadeOutOutgoingAsync(active, AUDIO_FADE_MANUAL_SWITCH_OUT_MS) {
            // A replacement installs a fresh tag, even for another occurrence of the same song.
            if (generation == request && player() === active && installed() === outgoing && active.mediaItemCount > 0) {
                detach()
                releaseFailedFocusIfIdle()
            }
        }
    }

    fun finishQueueResolution(generation: Long, mediaInstalled: Boolean, target: Song, uid: Long) {
        if (generation != request) return
        finishStart(generation)
        if (mediaInstalled) return
        // A terminal failure may beat (or interrupt) the outgoing ramp. Never leave its timeline live.
        if ((player()?.mediaItemCount ?: 0) > 0 && !matches(target, uid)) detach()
        resolutionFailed(generation)
    }

    fun refreshPosition(
        active: Player, selected: Song, queueItemUid: Long?, shownMs: Long, overrideMs: Long?,
    ): Long {
        // Even the duration and any caller-supplied native position may belong to a previous occurrence.
        if (active !== player() || !matches(selected, queueItemUid)) return shownMs.coerceAtLeast(0L)
        val position = (overrideMs ?: maxOf(active.currentPosition, shownMs)).coerceAtLeast(0L)
        return active.duration.takeIf { it > 0L }?.let { position.coerceAtMost(it) } ?: position
    }

    fun detach() {
        val active = player() ?: return
        active.pause()
        if (active.mediaItemCount > 0) {
            active.stop()
            active.clearMediaItems()
        }
        onDetached()
    }

    fun invalidate(sources: Set<MusicSource>, pluginId: String?): Boolean {
        val retrying = authorities.invalidate(sources, pluginId)
        // The selected row can already be B while the paused, buffered timeline still contains A.
        if (installed()?.let { !authorities.isCurrent(it.owner) } == true) {
            detach()
            releaseFailedFocusIfIdle()
        }
        return retrying
    }

    fun resume(selected: Song?, queueItemUid: Long?, rebuild: () -> Unit, resumeInstalled: () -> Unit) {
        if (matches(selected, queueItemUid)) {
            claimOperation(null)
            resumeInstalled()
        } else {
            if ((player()?.mediaItemCount ?: 0) > 0) detach()
            rebuild()
        }
    }

    /** Play and refresh can supersede a switch without changing the queue or its selected row. */
    fun ownsQualitySwitch(generation: Long): Boolean =
        generation == request && generation == operationToken

    /** Only the owning switch may finish its start and release the caller's foreground hold. */
    fun finishQualitySwitch(generation: Long, intent: QualitySwitchIntent): Boolean {
        if (!ownsQualitySwitch(generation)) return false
        if (intent.mediaPrepared) finishStart(generation) else resolutionFailed(generation)
        return true
    }

    fun resolutionFailed(generation: Long) {
        if (generation != request) return
        pendingStart = null
        failedRequest = generation
        releaseFailedFocusIfIdle()
    }

    /** A short failure may finish before the outgoing deck or single-deck fade does. */
    fun releaseFailedFocusIfIdle() {
        if (failedRequest != request || overlapActive()) return
        val active = player()
        if (active != null && active.mediaItemCount > 0 && active.playerError == null &&
            active.playWhenReady && (active.playbackState == Player.STATE_BUFFERING || active.playbackState == Player.STATE_READY)
        ) return
        failedRequest = null
        focus.abandonFocus()
    }
}

/** Only the DataStore write through commit/compensation is exclusive. URL lookups can overlap. */
internal class QualityPreferenceCommit {
    private val write = Mutex()

    enum class Result { APPLIED, SUPERSEDED, SAVE_FAILED, MEDIA_FAILED }

    suspend fun awaitSettled() = write.withLock { Unit }

    suspend fun commit(
        isCurrent: () -> Boolean,
        save: suspend () -> Boolean,
        restore: suspend () -> Unit,
        replaceMedia: () -> Boolean,
    ): Result = write.withLock {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return@withLock Result.SUPERSEDED
        // Once a write starts, learn its outcome even if the caller is cancelled mid-edit.
        if (!withContext(NonCancellable) { save() }) return@withLock Result.SAVE_FAILED
        var applied = false
        try {
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return@withLock Result.SUPERSEDED
            // A successful replacement has already published the queue and preference together.
            applied = replaceMedia()
            when {
                applied -> Result.APPLIED
                !isCurrent() -> Result.SUPERSEDED
                else -> Result.MEDIA_FAILED
            }
        } finally {
            // The switch mutex still excludes newer user edits. Undo only this preference,
            // even when the successor now exclusively owns the media and pending start.
            if (!applied) withContext(NonCancellable) { restore() }
        }
    }
}
