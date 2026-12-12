package com.songguomusic.app.visual.emily

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.player.PlaybackHttpRequest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Owns the first safe rendered frame of one retained scene lease. All calls belong to the UI
 * thread; a WebView visual-state callback may reveal only the exact ticket that scheduled it.
 */
internal class EmilyPresentationGate {
    class Ticket internal constructor(val id: Long, val key: String)

    var awaiting: Boolean = false
        private set

    private var epoch: Long? = null
    private var targetKey: String? = null
    private var pending: Ticket? = null
    private var nextTicketId: Long = 0L

    /** Every attachment is a new owner, including a repeated external epoch value. */
    fun begin(epoch: Long) {
        this.epoch = epoch
        targetKey = null
        pending = null
        awaiting = true
    }

    /** Repeated snapshots of the same song must not cancel its pending visual-state callback. */
    fun expect(epoch: Long, key: String) {
        if (!awaiting || this.epoch != epoch || targetKey == key) return
        targetKey = key
        pending = null
    }

    /** Called only after JS reports a safe draw; the caller then waits for WebView compositing. */
    fun rendered(epoch: Long, key: String): Ticket? {
        if (!awaiting || this.epoch != epoch || key.isBlank() || targetKey != key) return null
        return pending ?: Ticket(++nextTicketId, key).also { pending = it }
    }

    fun complete(ticket: Ticket, epoch: Long, currentKey: String): Boolean {
        if (!awaiting || this.epoch != epoch || pending !== ticket ||
            currentKey.isBlank() || targetKey != currentKey || ticket.key != currentKey) return false
        invalidate()
        return true
    }

    /** Detach/release cancels both the expected identity and every outstanding compositor reply. */
    fun invalidate() {
        awaiting = false
        epoch = null
        targetKey = null
        pending = null
    }
}

/** Serializes SONG data into the unmodified EmilyCoverDemo 0.3.2 structured lyric contract. */
object EmilyLyricsPayload {
    /**
     * [offsetMs] is the user's playback-time adjustment (positive means earlier lyrics).
     * A source LRC [offset:] is already applied to line/word times by the repository.
     * Preserve cue provenance when serializing native and estimated word timing.
     * Call EmilyLyrics.clear() for a null/empty document instead of importing empty lines.
     */
    fun encode(
        document: LyricDocument?,
        title: String = "",
        offsetMs: Long = 0L,
        showTranslation: Boolean = true,
    ): String = buildJsonObject {
        put("title", title)
        put("offsetSeconds", offsetMs / 1_000.0)
        put("lines", buildJsonArray {
            document?.lines?.forEach { line ->
                add(buildJsonObject {
                    put("t", line.timeMs / 1_000.0)
                    put("text", line.text)
                    line.durationMs?.takeIf { it > 0L }?.let { put("duration", it / 1_000.0) }
                    if (showTranslation) line.translation?.takeIf(String::isNotBlank)?.let { put("translation", it) }
                    put("charCount", line.text.length)
                    val words = line.words.filter { word ->
                        word.startChar >= 0 && word.endChar in (word.startChar + 1)..line.text.length &&
                            word.durationMs >= 0L && line.text.substring(word.startChar, word.endChar) == word.text
                    }
                    put("source", when {
                        words.isEmpty() -> "lrc"
                        line.wordTimingsEstimated -> "estimated-word"
                        else -> "yrc-word"
                    })
                    if (words.isNotEmpty()) put("words", buildJsonArray {
                        words.forEach { word ->
                            add(buildJsonObject {
                                put("text", word.text)
                                put("t", word.timeMs / 1_000.0)
                                put("d", word.durationMs / 1_000.0)
                                put("c0", word.startChar)
                                put("c1", word.endChar)
                            })
                        }
                    })
                })
            }
        })
    }.toString()
}

/** A confirmed session's held identity/clock. It carries no playable resource or playback command. */
internal data class EmilyPausedVisualSnapshot(
    val mediaKey: String,
    val positionMs: Long,
    val durationMs: Long,
)

// PAUSED_SESSION is the retained diagnostic label; its identity can also be held while play resolves.
internal enum class EmilyVisualSnapshotSource { TIMELINE, PAUSED_SESSION, EMPTY }

internal data class EmilyVisualSnapshot(
    val mediaKey: String,
    val positionMs: Long,
    val durationMs: Long,
    val source: EmilyVisualSnapshotSource,
)

/**
 * Read the same confirmed session that supplies the visible song, never an old captured song.
 * The controller's playing flag can mean pending URL resolution; it cannot invalidate identity.
 */
internal fun confirmedEmilyPausedVisualSnapshot(
    currentSongKey: String?,
    expectedSongKey: String,
    positionMs: Long,
    durationMs: Long,
    @Suppress("UNUSED_PARAMETER") controllerPlayIntent: Boolean,
): EmilyPausedVisualSnapshot? {
    if (currentSongKey.isNullOrBlank() || currentSongKey != expectedSongKey) return null
    return EmilyPausedVisualSnapshot(currentSongKey, positionMs.coerceAtLeast(0L), durationMs.coerceAtLeast(0L))
}

/**
 * A populated native timeline always owns identity and time. An empty timeline can
 * hold the controller's already-confirmed session while paused or resolving play, without loading media.
 * Both the controller and currently presented song must confirm that same identity.
 */
internal fun resolveEmilyVisualSnapshot(
    timelineMediaKey: String?,
    timelineItemCount: Int,
    timelinePositionMs: Long,
    timelineDurationMs: Long?,
    timelineIsPlaying: Boolean,
    @Suppress("UNUSED_PARAMETER") timelinePlayWhenReady: Boolean,
    presentedSongKey: String?,
    pausedSession: EmilyPausedVisualSnapshot?,
): EmilyVisualSnapshot {
    // null means no MediaItem. A present item with a blank ID must not borrow a
    // different session's identity, nor may an inconsistent nonempty timeline.
    if (timelineMediaKey != null || timelineItemCount != 0) {
        return EmilyVisualSnapshot(
            timelineMediaKey?.takeIf(String::isNotBlank).orEmpty(),
            timelinePositionMs.coerceAtLeast(0L),
            timelineDurationMs?.coerceAtLeast(0L) ?: 0L,
            EmilyVisualSnapshotSource.TIMELINE,
        )
    }
    // A request to play changes intent, not the identity or saved clock. Actual
    // playing/pwr/state still come directly from ExoPlayer in the transport.
    if (!timelineIsPlaying && !presentedSongKey.isNullOrBlank() &&
        pausedSession != null && pausedSession.mediaKey == presentedSongKey) {
        return EmilyVisualSnapshot(
            pausedSession.mediaKey,
            pausedSession.positionMs.coerceAtLeast(0L),
            pausedSession.durationMs.coerceAtLeast(0L),
            EmilyVisualSnapshotSource.PAUSED_SESSION,
        )
    }
    return EmilyVisualSnapshot("", 0L, 0L, EmilyVisualSnapshotSource.EMPTY)
}

// Protected audio is decoded only by the player. Emily can still observe its live PCM.
// The Qishui source factory uses a playback tag even when MediaItem has no DRM configuration.
internal fun emilyAllowsFileAnalysis(
    mediaKey: String,
    drmConfigured: Boolean,
    playbackTag: Any?,
    song: Song?,
): Boolean = mediaKey.isNotBlank() && !drmConfigured &&
    (playbackTag as? PlaybackHttpRequest)?.qishuiPlayback == null &&
    (song?.qishuiPlayback == null || song.stableKey != mediaKey)
