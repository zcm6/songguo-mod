package com.songguomusic.app.player

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.songguomusic.app.data.model.Song
import kotlinx.coroutines.CancellationException
import androidx.core.content.ContextCompat

/**
 * Pure focus transition reducer so AudioFocus continuity rules are directly unit-testable.
 *
 * Key invariant: once focus is granted for continuous music playback, switching tracks,
 * overlapping A/B crossfade decks, or resolving the next online URL after `STATE_ENDED`
 * NEVER abandons and re-requests OS AudioFocus in the background (eliminating Android/OEM
 * background `AUDIOFOCUS_REQUEST_FAILED` stops and crossfade outgoing cuts).
 */
internal class SharedAudioFocusState {
    var hasFocus: Boolean = false
        private set
    var transientlyPaused: Boolean = false
        private set
    var duckScale: Float = 1f
        private set

    enum class EventResult {
        NONE,
        LOST_PERMANENT,
        LOST_TRANSIENT,
        DUCK_CHANGED,
        REGAINED_FROM_TRANSIENT,
        REGAINED_FROM_LOSS,
    }

    fun shouldRequestOsFocus(allowConcurrentPlayback: Boolean): Boolean =
        !allowConcurrentPlayback && !hasFocus

    fun onOsFocusGranted() {
        hasFocus = true
        transientlyPaused = false
        duckScale = 1f
    }

    fun onOsFocusDelayed() {
        hasFocus = false
        transientlyPaused = true
        duckScale = 1f
    }

    fun onAbandoned(): Boolean {
        val duckChanged = duckScale != 1f
        hasFocus = false
        transientlyPaused = false
        duckScale = 1f
        return duckChanged
    }

    fun onFocusChange(focusChange: Int, allowConcurrentPlayback: Boolean): EventResult {
        if (allowConcurrentPlayback) return EventResult.NONE
        return when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                transientlyPaused = false
                duckScale = 1f
                EventResult.LOST_PERMANENT
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasFocus = false
                transientlyPaused = true
                duckScale = 1f
                EventResult.LOST_TRANSIENT
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (duckScale == DUCK_VOLUME_SCALE) EventResult.NONE
                else {
                    duckScale = DUCK_VOLUME_SCALE
                    EventResult.DUCK_CHANGED
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                val hadFocusBefore = hasFocus
                val wasTransient = transientlyPaused
                val wasDucked = duckScale != 1f
                hasFocus = true
                transientlyPaused = false
                duckScale = 1f
                when {
                    wasTransient -> EventResult.REGAINED_FROM_TRANSIENT
                    wasDucked -> EventResult.DUCK_CHANGED
                    !hadFocusBefore -> EventResult.REGAINED_FROM_LOSS
                    else -> EventResult.NONE
                }
            }
            else -> EventResult.NONE
        }
    }

    companion object {
        internal const val DUCK_VOLUME_SCALE = 0.25f
    }
}

internal class PlaybackFocusRequest(val request: () -> Int, val abandon: () -> Unit)

internal fun platformFocusRequest(context: Context, onChange: (Int) -> Unit): PlaybackFocusRequest {
    val manager = context.getSystemService(AudioManager::class.java)
    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            PlatformAudioAttributes.Builder()
                .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setWillPauseWhenDucked(false)
        .setAcceptsDelayedFocusGain(true)
        .setOnAudioFocusChangeListener({ onChange(it) }, Handler(Looper.getMainLooper()))
        .build()
    return PlaybackFocusRequest(
        request = { manager.requestAudioFocus(request) },
        abandon = { manager.abandonAudioFocusRequest(request) },
    )
}

/**
 * Single controller-owned AudioFocus lease shared across primary and outgoing A/B decks.
 * All callbacks execute serialized on the Main Looper alongside [PlayerController].
 */
internal class SharedAudioFocusManager(
    private val createRequest: ((Int) -> Unit) -> PlaybackFocusRequest,
    initialAllowConcurrent: Boolean,
    private val onDuckScaleChanged: (Float) -> Unit,
    private val onFocusLost: (transient: Boolean) -> Boolean,
    private val onTransientFocusRegained: () -> Unit,
    private val onFocusDelayed: () -> Unit = {},
    context: Context? = null,
) {
    private var activeRequest: PlaybackFocusRequest? = null
    private var awaitingResume = false
    private val state = SharedAudioFocusState()
    private var allowConcurrentPlayback: Boolean = initialAllowConcurrent
    var isDelayedFocusPending = false
        private set

    init {
        // The process-wide controller also handles calls which never request AudioFocus.
        if (context != null && Build.VERSION.SDK_INT >= 31) {
            val manager = context.getSystemService(AudioManager::class.java)
            runCatching {
                manager.addOnModeChangedListener(ContextCompat.getMainExecutor(context)) { mode ->
                    if (mode != AudioManager.MODE_NORMAL && state.hasFocus && !allowConcurrentPlayback) {
                        onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                    }
                }
            }
        }
    }

    val hasFocus: Boolean get() = state.hasFocus
    val isTransientlyPaused: Boolean get() = state.transientlyPaused
    var lossGeneration: Long = 0L
        private set
    val duckScale: Float get() = state.duckScale

    private fun onFocusChange(focusChange: Int) {
        when (state.onFocusChange(focusChange, allowConcurrentPlayback)) {
            SharedAudioFocusState.EventResult.LOST_PERMANENT -> {
                abandonFocus()
                onFocusLost(false)
            }
            SharedAudioFocusState.EventResult.LOST_TRANSIENT -> {
                lossGeneration++
                isDelayedFocusPending = false
                onDuckScaleChanged(1f)
                awaitingResume = true
                if (!onFocusLost(true)) abandonFocus()
            }
            SharedAudioFocusState.EventResult.DUCK_CHANGED -> {
                onDuckScaleChanged(state.duckScale)
            }
            SharedAudioFocusState.EventResult.REGAINED_FROM_TRANSIENT,
            SharedAudioFocusState.EventResult.REGAINED_FROM_LOSS -> {
                onDuckScaleChanged(1f)
                isDelayedFocusPending = false
                onTransientFocusRegained()
            }
            SharedAudioFocusState.EventResult.NONE -> Unit
        }
    }

    private fun newRequest(): PlaybackFocusRequest {
        // The main looper can still deliver events for an abandoned request after a new Play.
        lateinit var request: PlaybackFocusRequest
        request = createRequest { change -> if (activeRequest === request) onFocusChange(change) }
        return request
    }

    /**
     * Ensures OS AudioFocus is held before starting playback.
     * - When [forceRequest] is `false` (background auto-advance / A-B crossfade), reuses an active
     *   grant with zero OS IPC so background track swaps never drop or cut outgoing tails.
     * - When [forceRequest] is `true` (explicit user Play/Resume/Switch), re-asserts top-of-stack
     *   OS AudioFocus without abandoning first, guaranteeing the next interrupting app triggers
     *   `AUDIOFOCUS_LOSS` even if OEM AudioService previously reordered/evicted focus.
     */
    fun acquireFocus(forceRequest: Boolean = false): Boolean {
        if (allowConcurrentPlayback) return true
        if (isDelayedFocusPending) return false
        if (!forceRequest && !state.shouldRequestOsFocus(allowConcurrentPlayback)) {
            awaitingResume = false
            if (state.duckScale != 1f) {
                state.onOsFocusGranted()
                onDuckScaleChanged(1f)
            }
            return true
        }
        val request = activeRequest ?: newRequest()
        val result = runCatching { request.request() }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        return when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                activeRequest = request
                awaitingResume = false
                state.onOsFocusGranted()
                onDuckScaleChanged(1f)
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                activeRequest = request
                awaitingResume = true
                isDelayedFocusPending = true
                state.onOsFocusDelayed()
                onDuckScaleChanged(1f)
                onFocusDelayed()
                false
            }
            else -> false
        }
    }

    @androidx.media3.common.util.UnstableApi
    fun handleDelayedFocus(active: Player, fade: PlaybackAudioFadeController, handler: PlaybackInterruptionHandler?) {
        // DELAYED runs inside acquireFocus. Retire the old pause before checking the new Play intent.
        if (fade.isFadingOutToPause) fade.cancelAll(active, restoreVolume = false)
        handler?.onDelayedFocus()
        if (fade.isOverlapPrimary(active)) fade.cancelAll(active, restoreVolume = true)
        active.pause()
        if (handler?.isWatching != true) cancelPendingResume()
    }

    fun describeState(): String =
        "hasFocus=${state.hasFocus} transient=${state.transientlyPaused} duck=${state.duckScale} concurrent=$allowConcurrentPlayback"

    fun abandonFocus() {
        val request = activeRequest
        lossGeneration++
        isDelayedFocusPending = false
        activeRequest = null
        awaitingResume = false
        val duckChanged = state.onAbandoned()
        if (duckChanged) onDuckScaleChanged(1f)
        if (request != null) runCatching { request.abandon() }
    }

    /** A GAIN only wakes the watcher. The lease is claimed by acquireFocus after its checks. */
    fun cancelPendingResume() {
        if (awaitingResume) abandonFocus()
    }

    /** Only an unfulfilled start may survive the cancellation of a pending URL lookup.
     * An already playing deck supplies its live intent at commit and rollback instead. */
    fun qualitySwitchIntent(pendingStart: PlaybackStart?): QualitySwitchIntent =
        QualitySwitchIntent(this, lossGeneration, pendingStart)

    fun updateAllowConcurrentPlayback(allow: Boolean, isActivelyPlaying: Boolean) {
        if (allowConcurrentPlayback == allow) return
        allowConcurrentPlayback = allow
        if (allow) {
            abandonFocus()
        } else if (isActivelyPlaying) {
            acquireFocus()
        }
    }
}

internal class QualitySwitchIntent(
    private val focus: SharedAudioFocusManager,
    private val generation: Long,
    private val pendingStart: PlaybackStart?,
) {
    /** A failed switch may still leave a playable original, including a deliberately paused one. */
    var mediaPrepared = false
        private set

    /** Both paths prepare the resource first and sample the live focus/intent afterwards. */
    fun replaceOrRestore(
        player: Player,
        replacement: Song,
        original: Song,
        install: (Song) -> Unit,
        isCurrent: () -> Boolean = { true },
        blocked: () -> Boolean,
        start: () -> Boolean,
    ): Boolean {
        fun commit(song: Song): Boolean {
            // A stale operation must neither install the original nor pause its successor.
            if (!isCurrent()) return false
            install(song)
            if (!isCurrent() || player.mediaItemCount == 0) return false
            player.prepare()
            if (!isCurrent() || player.playerError != null ||
                (player.playbackState != Player.STATE_BUFFERING && player.playbackState != Player.STATE_READY)
            ) return false
            apply(player, blocked(), start)
            mediaPrepared = true
            return true
        }
        try {
            if (commit(replacement)) return true
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
        }
        commit(original)
        return false
    }

    fun apply(player: Player, blocked: Boolean, start: () -> Boolean): Boolean {
        if (blocked || pendingStart?.isAuthorized() == false || focus.isTransientlyPaused ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        ) {
            player.pause()
            return false
        }
        // A later recovery or explicit Play owns the live intent. Never re-request on its behalf.
        if (generation != focus.lossGeneration) return player.playWhenReady
        if (!player.playWhenReady && pendingStart == null) return false
        return start()
    }
}
