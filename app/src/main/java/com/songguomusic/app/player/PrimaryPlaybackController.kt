package com.songguomusic.app.player

import androidx.media3.common.Player
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song

/** Travels with the MediaItem, including when a pre-armed deck becomes primary. */
internal data class PrimaryMedia(val stableKey: String, val owner: PlaybackAuthority)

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

    fun advance(): Long {
        failedRequest = null
        return ++request
    }

    fun identity(song: Song) = PrimaryMedia(song.stableKey, authorities.owner(song))

    fun matches(selected: Song?): Boolean = selected != null && installed() == identity(selected)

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

    fun resume(selected: Song?, rebuild: () -> Unit, resumeInstalled: () -> Unit) {
        if (matches(selected)) {
            resumeInstalled()
        } else {
            if ((player()?.mediaItemCount ?: 0) > 0) detach()
            rebuild()
        }
    }

    fun resolutionFailed(generation: Long) {
        if (generation != request) return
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
