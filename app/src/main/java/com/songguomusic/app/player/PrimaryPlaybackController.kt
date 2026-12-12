package com.songguomusic.app.player

import androidx.media3.common.Player
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song

/** Travels with the MediaItem, including when a pre-armed deck becomes primary. */
internal data class PrimaryMedia(val stableKey: String, val owner: PlaybackAuthority, val queueItemUid: Long)

/** An interruption borrows the session's live permit, never a snapshot of its result. */
internal class PlaybackStart(val interruptionCheck: (() -> Boolean)? = null) {
    fun isAuthorized(): Boolean = interruptionCheck?.invoke() != false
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
    var request = 0L
        private set
    private var failedRequest: Long? = null
    var pendingStart: PlaybackStart? = null
        private set

    fun advance(start: PlaybackStart? = null): Long {
        failedRequest = null
        pendingStart = start
        return ++request
    }

    /** Refresh runs within the current queue request and has its own URL generation. */
    fun beginRefresh(start: PlaybackStart?) {
        pendingStart = start
    }

    fun finishStart(generation: Long) {
        if (generation == request) pendingStart = null
    }

    fun replacementStart(livePlayback: Boolean): PlaybackStart? {
        val pending = pendingStart
        if (pending != null) return pending.takeIf { it.isAuthorized() }
        return if (livePlayback) PlaybackStart() else null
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
            resumeInstalled()
        } else {
            if ((player()?.mediaItemCount ?: 0) > 0) detach()
            rebuild()
        }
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
