package com.songguomusic.app.player

import android.content.Context
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Pure focus transition reducer so AudioFocus continuity rules are directly unit-testable.
 *
 * Key invariant: once focus is granted for continuous music playback, switching tracks,
 * overlapping A/B crossfades/AutoMix decks, or resolving the next online URL after `STATE_ENDED`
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
    }

    fun shouldRequestOsFocus(allowConcurrentPlayback: Boolean): Boolean =
        !allowConcurrentPlayback && !hasFocus

    fun onOsFocusGranted() {
        hasFocus = true
        transientlyPaused = false
        duckScale = 1f
    }

    fun onAbandoned(): Boolean {
        val duckChanged = duckScale != 1f
        hasFocus = false
        transientlyPaused = false
        duckScale = 1f
        return duckChanged
    }

    fun clearTransientPause() {
        transientlyPaused = false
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
                val wasTransient = transientlyPaused
                val wasDucked = duckScale != 1f
                hasFocus = true
                transientlyPaused = false
                duckScale = 1f
                when {
                    wasTransient -> EventResult.REGAINED_FROM_TRANSIENT
                    wasDucked -> EventResult.DUCK_CHANGED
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

/**
 * Single controller-owned AudioFocus lease shared across primary and outgoing A/B decks.
 * All callbacks execute serialized on the Main Looper alongside [PlayerController].
 */
internal class SharedAudioFocusManager(
    context: Context,
    initialAllowConcurrent: Boolean,
    private val onDuckScaleChanged: (Float) -> Unit,
    private val onFocusLost: (transient: Boolean) -> Unit,
    private val onTransientFocusRegained: () -> Unit,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val state = SharedAudioFocusState()
    private var allowConcurrentPlayback: Boolean = initialAllowConcurrent

    val hasFocus: Boolean get() = state.hasFocus
    val isTransientlyPaused: Boolean get() = state.transientlyPaused
    val duckScale: Float get() = state.duckScale

    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        Log.i("SongAudioFocus", "change=$focusChange allowConcurrent=$allowConcurrentPlayback")
        when (state.onFocusChange(focusChange, allowConcurrentPlayback)) {
            SharedAudioFocusState.EventResult.LOST_PERMANENT -> {
                onDuckScaleChanged(1f)
                onFocusLost(false)
            }
            SharedAudioFocusState.EventResult.LOST_TRANSIENT -> {
                onDuckScaleChanged(1f)
                onFocusLost(true)
            }
            SharedAudioFocusState.EventResult.DUCK_CHANGED -> {
                onDuckScaleChanged(state.duckScale)
            }
            SharedAudioFocusState.EventResult.REGAINED_FROM_TRANSIENT -> {
                onDuckScaleChanged(1f)
                onTransientFocusRegained()
            }
            SharedAudioFocusState.EventResult.NONE -> Unit
        }
    }

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            PlatformAudioAttributes.Builder()
                .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setWillPauseWhenDucked(false)
        .setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener(focusListener, mainHandler)
        .build()

    /**
     * Ensures OS AudioFocus is held before starting playback.
     * Reuses the existing grant with zero OS IPC during continuous track transitions / crossfades.
     */
    fun acquireFocus(): Boolean {
        if (allowConcurrentPlayback) return true
        if (!state.shouldRequestOsFocus(allowConcurrentPlayback)) {
            if (state.duckScale != 1f) {
                state.onOsFocusGranted()
                onDuckScaleChanged(1f)
            }
            return true
        }
        val granted = runCatching {
            audioManager.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(true)
        if (granted) {
            state.onOsFocusGranted()
            onDuckScaleChanged(1f)
        }
        return granted
    }

    fun abandonFocus() {
        val hadFocusOrTransient = state.hasFocus || state.transientlyPaused || state.duckScale != 1f
        val duckChanged = state.onAbandoned()
        if (duckChanged) onDuckScaleChanged(1f)
        if (hadFocusOrTransient) {
            runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        }
    }

    fun clearTransientPause() {
        state.clearTransientPause()
    }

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
