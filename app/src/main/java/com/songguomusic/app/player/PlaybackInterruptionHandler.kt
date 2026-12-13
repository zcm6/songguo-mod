package com.songguomusic.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as SystemAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.os.HandlerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure policy classifying external headphone / Bluetooth / USB audio output devices.
 * Used to avoid blasting music through the phone speaker if headphones disconnect mid-call.
 */
internal fun isExternalPlaybackDeviceType(deviceType: Int): Boolean = when (deviceType) {
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_LINE_ANALOG,
    AudioDeviceInfo.TYPE_LINE_DIGITAL,
    AudioDeviceInfo.TYPE_AUX_LINE,
    -> true
    else -> Build.VERSION.SDK_INT >= 31 && (
        deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
            (Build.VERSION.SDK_INT >= 33 && deviceType == AudioDeviceInfo.TYPE_BLE_BROADCAST)
        )
}

/** One interruption owns the original track, route requirement and deadline across all retries. */
internal class InterruptionResumeAuthorization(
    val mediaId: String,
    private val startedAtMs: Long,
    val requiresExternalOutput: Boolean,
    val generation: Long = 0L,
) {
    private var revoked = false

    fun revoke() { revoked = true }

    fun allows(currentId: String?, nowMs: Long, pausedByUser: Boolean, hasExternalOutput: () -> Boolean): Boolean =
        !revoked && !pausedByUser && currentId == mediaId && nowMs - startedAtMs in 0 until MAX_WATCH_MS &&
            (!requiresExternalOutput || hasExternalOutput())

    companion object {
        const val MAX_WATCH_MS = 30 * 60_000L
    }
}

/** The asynchronous URL callback borrows a permit. Only this session may issue or retire it. */
internal class InterruptionResumeSession {
    var generation = 0L
        private set
    var current: InterruptionResumeAuthorization? = null
        private set

    fun begin(id: String, nowMs: Long, external: Boolean): InterruptionResumeAuthorization {
        current?.revoke()
        return InterruptionResumeAuthorization(id, nowMs, external, ++generation).also { current = it }
    }

    fun cancel() {
        generation++
        current?.revoke()
        current = null
    }

    fun canResume(
        permit: InterruptionResumeAuthorization, mediaId: String?, nowMs: Long,
        pausedByUser: Boolean, hasExternalOutput: () -> Boolean,
    ): Boolean = current === permit && permit.generation == generation &&
        permit.allows(mediaId, nowMs, pausedByUser, hasExternalOutput)
}

internal fun PlaybackInterruptionSettings.canWatchAfterFocusLoss(hasError: Boolean, hasMedia: Boolean): Boolean =
    resumeAfterInterruption && !allowConcurrentPlayback && !hasError && hasMedia

/**
 * SharedAudioFocusManager owns AudioFocus; this handler owns auto-resume authorization:
 * - Uses real-time AudioFlinger [AudioManager.isMusicActive] as ground truth for `USAGE_MEDIA`/
 *   `USAGE_GAME` streams so stale PAUSED/IDLE AudioTracks retained by short-video/social apps in
 *   [AudioManager.getActivePlaybackConfigurations] (until the user manually leaves that app)
 *   never deadlock auto-resume.
 * - Still inspects [AudioManager.getActivePlaybackConfigurations] for non-`STREAM_MUSIC` usages
 *   (calls, alarms, ringtones, voice assistants) and `AudioManager.OnModeChangedListener` on API 31+.
 * - Responsive active-audio polling (500 ms) so playback resumes crisply once the interrupting clip ends,
 *   while preserving quiet settle windows so inter-video swipes don't falsely cut in.
 * - Cancels/pauses any outgoing dual-deck overlap immediately on focus loss so our own fade-out
 *   tail neither leaks into a call nor tricks `isMusicActive`.
 * - Guards against "zombie speaker blast" when wired/BT headphones disconnect while paused in a call.
 * - Resilient 5-step backoff retry (up to ~8.6 s) for slow BT SCO->A2DP / VoIP focus handoffs.
 */
@UnstableApi
internal class PlaybackInterruptionHandler(
    private val context: Context,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    initialSettings: PlaybackInterruptionSettings,
    private val onPendingChanged: (Boolean) -> Unit,
    private val onFocusInterrupted: () -> Unit = {},
    private val shouldIgnoreFocusLoss: () -> Boolean = { false },
    private val isRecoveryInFlight: () -> Boolean = { false },
    private val resume: (stillAuthorized: () -> Boolean) -> Unit,
) : Player.Listener {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = HandlerCompat.createAsync(Looper.getMainLooper())
    private val gate = InterruptionResumeGate()
    private var settings = initialSettings
    private var watch: Job? = null
    private var watchWakeups: Channel<Unit>? = null
    private var receiverRegistered = false
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var modeListener: Any? = null
    private val session = InterruptionResumeSession()
    private var recoveringInternally = false
    private var recoveryAttemptActive = false
    private val generation get() = session.generation

    val isWatching: Boolean get() = session.current != null

    /** Focus gain and foreground events may only wake an already authorized watch. */
    fun nudgeWatcher() {
        if (isWatching) {
            watchWakeups?.trySend(Unit)
        }
    }
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) cancelResume()
        }
    }

    init { player.addListener(this) }

    fun updateSettings(value: PlaybackInterruptionSettings) {
        settings = value
        if (!value.resumeAfterInterruption || value.allowConcurrentPlayback) cancelResume()
        if (!value.resumeAfterInterruption &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
            player.pause()
        }
    }

    /**
     * Entry point called by [SharedAudioFocusManager] whenever OS AudioFocus is lost while
     * [player] is the active deck. Keeps the exact same recovery state machine without needing
     * per-deck ExoPlayer focus re-acquisition.
     */
    fun onExternalFocusLoss(transient: Boolean) {
        Log.i("SongInterruption", "externalFocusLoss transient=$transient ignoring=${shouldIgnoreFocusLoss()}")
        if (shouldIgnoreFocusLoss()) {
            cancelResume()
            return
        }
        onFocusInterrupted()
        // A new OS loss invalidates even a URL refresh that already left the polling loop.
        val canWatch = settings.canWatchAfterFocusLoss(player.playerError != null, player.currentMediaItem != null)
        if (isWatching) cancelWatch(replacing = canWatch)
        if (canWatch) watchInterruption(transient = transient)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        Log.i("SongInterruption", "ready=$playWhenReady reason=$reason suppression=${player.playbackSuppressionReason}")
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
            cancelResume()
            return
        }
        if (recoveringInternally) return
        if (recoveryAttemptActive && isRecoveryInFlight() &&
            (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS || isTransientlySuppressed())
        ) {
            onExternalFocusLoss(transient = isTransientlySuppressed())
            return
        }
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
            if (shouldIgnoreFocusLoss()) return
            onFocusInterrupted()
            // Ignore a synchronous/queued focus-loss bounce while our own retry loop is already
            // verifying recovery; otherwise it would kill the retry coroutine and restart from 0.
            if (recoveryAttemptActive) return
            if (settings.resumeAfterInterruption && !settings.allowConcurrentPlayback && player.playerError == null) {
                watchInterruption(transient = false)
            }
        } else if (playWhenReady && isTransientlySuppressed()) {
            if (shouldIgnoreFocusLoss()) return
            onFocusInterrupted()
            if (recoveryAttemptActive) return
            if (settings.resumeAfterInterruption && !settings.allowConcurrentPlayback) {
                watchInterruption(transient = true)
            }
        } else if (playWhenReady && !isTransientlySuppressed() && recoveryAttemptActive) {
            // Recovery succeeded; let the verification loop see `player.isPlaying` and finish cleanly.
            watchWakeups?.trySend(Unit)
        } else if (playWhenReady) {
            cancelResume()
        }
    }

    private fun isTransientlySuppressed() =
        player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS

    private fun hasExternalAudioOutput(): Boolean = runCatching {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { isExternalPlaybackDeviceType(it.type) }
    }.getOrDefault(false)

    private fun canResume(permit: InterruptionResumeAuthorization): Boolean =
        settings.resumeAfterInterruption && !settings.allowConcurrentPlayback && player.playerError == null &&
            session.canResume(permit, player.currentMediaItem?.mediaId, SystemClock.elapsedRealtime(),
                shouldIgnoreFocusLoss(), ::hasExternalAudioOutput)

    private fun isAudioBusy(elapsedSinceInterruptMs: Long): Pair<Boolean, Boolean> {
        val communicationActive = audioManager.mode != AudioManager.MODE_NORMAL
        // Non-music interrupting streams (calls, alarms, ringtones, assistants) may not route on
        // STREAM_MUSIC, so inspect activePlaybackConfigurations specifically for them.
        val nonMusicConfigActive = runCatching {
            audioManager.activePlaybackConfigurations.any(::isNonMusicInterruptingAudioConfig)
        }.getOrDefault(false)
        // For USAGE_MEDIA / USAGE_GAME (which always route on STREAM_MUSIC), use real-time
        // AudioFlinger `isMusicActive` so stale PAUSED/IDLE AudioTracks kept open by video/social
        // apps (or our own suppressed ExoPlayer) never block recovery until the user switches apps.
        val musicActive = elapsedSinceInterruptMs >= InterruptionResumeGate.OWN_AUDIO_DRAIN_MS &&
            !player.isPlaying && runCatching { audioManager.isMusicActive }.getOrDefault(false)
        return (nonMusicConfigActive || musicActive) to communicationActive
    }

    private fun watchInterruption(transient: Boolean) {
        if (isWatching) {
            gate.markTransient(transient)
            return
        }
        val id = player.currentMediaItem?.mediaId ?: return
        val watchStartMs = SystemClock.elapsedRealtime()
        val permit = session.begin(id, watchStartMs, hasExternalAudioOutput())
        val request = permit.generation
        gate.arm(id, watchStartMs, transient = transient)
        onPendingChanged(true)
        receiverRegistered = runCatching {
            ContextCompat.registerReceiver(context, noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess

        val changes = Channel<Unit>(Channel.CONFLATED)
        watchWakeups = changes
        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
                if (request == generation) changes.trySend(Unit)
            }
        }
        playbackCallback = callback
        runCatching { audioManager.registerAudioPlaybackCallback(callback, mainHandler) }

        // Guard against headphone/BT unplug while already paused in a phone call (where Android
        // often skips ACTION_AUDIO_BECOMING_NOISY because our stream wasn't actively outputting).
        val devCb = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (request != generation) return
                if (permit.requiresExternalOutput &&
                    removedDevices.any { it.isSink && isExternalPlaybackDeviceType(it.type) }
                ) {
                    Log.i("SongInterruption", "external output disconnected during interruption; cancelling auto-resume")
                    cancelResume()
                }
            }
        }
        deviceCallback = devCb
        runCatching { audioManager.registerAudioDeviceCallback(devCb, mainHandler) }

        if (Build.VERSION.SDK_INT >= 31) {
            val listener = AudioManager.OnModeChangedListener {
                if (request == generation) changes.trySend(Unit)
            }
            modeListener = listener
            runCatching {
                audioManager.addOnModeChangedListener(ContextCompat.getMainExecutor(context), listener)
            }
        }

        watch = scope.launch {
            try {
                var lastActivity: Pair<Boolean, Boolean>? = null
                var retryCount = 0
                while (gate.pending && request == generation) {
                    val now = SystemClock.elapsedRealtime()
                    val remaining = InterruptionResumeAuthorization.MAX_WATCH_MS - (now - watchStartMs)
                    if (remaining <= 0) break
                    val pollMs = when {
                        lastActivity?.second == true && Build.VERSION.SDK_INT >= 31 -> CALL_POLL_INTERVAL_MS
                        lastActivity?.first == true -> ACTIVE_AUDIO_POLL_INTERVAL_MS
                        else -> POLL_INTERVAL_MS
                    }
                    withTimeoutOrNull(minOf(pollMs, remaining)) { changes.receive() }
                    if (request != generation) break
                    if ((player.playWhenReady && !isTransientlySuppressed()) || player.playerError != null ||
                        player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) break

                    val sampleNow = SystemClock.elapsedRealtime()
                    val activity = isAudioBusy(sampleNow - watchStartMs)
                    if (activity != lastActivity) {
                        Log.i("SongInterruption", "activeAudio=${activity.first} communication=${activity.second} transient=$transient")
                        lastActivity = activity
                    }
                    val shouldResume = gate.sample(player.currentMediaItem?.mediaId, sampleNow,
                        activity.first, activity.second)
                    if (shouldResume) {
                        if (!canResume(permit)) break
                        Log.i("SongInterruption", "quiet recovery attempt=${retryCount + 1} transient=${isTransientlySuppressed()}")
                        recoveryAttemptActive = true
                        recoveringInternally = true
                        try {
                            resume { canResume(permit) }
                        } finally {
                            recoveringInternally = false
                        }
                        // Verify focus was actually granted; Telecom / BT SCO->A2DP / OEM focus handoff
                        // can briefly delay focus release, so allow bounded backoff retries.
                        delay(RESUME_VERIFY_DELAY_MS)
                        if (request != generation) break
                        // Hand off retries, but keep unplug/noisy callbacks and the permit alive
                        // until the asynchronous refresh completes or the original deadline expires.
                        if (isRecoveryInFlight()) {
                            while (request == generation && isRecoveryInFlight() &&
                                SystemClock.elapsedRealtime() - watchStartMs < InterruptionResumeAuthorization.MAX_WATCH_MS
                            ) delay(POLL_INTERVAL_MS)
                            break
                        }
                        recoveryAttemptActive = false
                        val recovered = player.isPlaying ||
                            (player.playWhenReady && !isTransientlySuppressed() &&
                                player.playbackState == Player.STATE_BUFFERING)
                        if (recovered) break
                        if (retryCount >= RECOVERY_RETRY_DELAYS_MS.size || player.playerError != null) {
                            Log.i("SongInterruption", "recovery did not stick after ${retryCount + 1} attempts")
                            break
                        }
                        val retryWaitMs = RECOVERY_RETRY_DELAYS_MS[retryCount]
                        retryCount++
                        gate.arm(permit.mediaId, SystemClock.elapsedRealtime() - InterruptionResumeGate.OWN_AUDIO_DRAIN_MS, transient = true)
                        gate.rearmAfterRetry(SystemClock.elapsedRealtime())
                        delay(retryWaitMs)
                    }
                }
            } finally {
                if (watchWakeups === changes) watchWakeups = null
                changes.close()
                if (request == generation) {
                    recoveryAttemptActive = false
                    watch = null
                    stopWatching()
                }
            }
        }
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (recoveringInternally) return
        if (isTransientlySuppressed()) {
            if (recoveryAttemptActive && isRecoveryInFlight()) {
                onExternalFocusLoss(transient = true)
                return
            }
            onFocusInterrupted()
            if (recoveryAttemptActive) return
            if (!settings.resumeAfterInterruption) player.pause()
            else if (player.playWhenReady && !settings.allowConcurrentPlayback) watchInterruption(transient = true)
        } else if (player.playWhenReady) {
            if (recoveryAttemptActive) {
                watchWakeups?.trySend(Unit)
            } else {
                cancelResume()
            }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        // A same-track replacement may detach synchronously (QQ) or later on account expiry.
        // Keep watching for unplug until the replacement can validate the original permit.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
            (mediaItem != null && mediaItem.mediaId == session.current?.mediaId ||
                mediaItem == null && recoveryAttemptActive && isRecoveryInFlight())
        ) return
        cancelResume()
    }
    override fun onPlayerError(error: PlaybackException) { cancelResume() }

    fun cancelResume() = cancelWatch(replacing = false)

    private fun cancelWatch(replacing: Boolean) {
        recoveryAttemptActive = false
        watchWakeups = null
        val oldWatch = watch
        watch = null
        stopWatching(replacing)
        oldWatch?.cancel()
    }

    private fun stopWatching(replacing: Boolean = false) {
        gate.cancel()
        if (!isWatching) return
        session.cancel()
        if (!replacing) onPendingChanged(false)
        playbackCallback?.let { runCatching { audioManager.unregisterAudioPlaybackCallback(it) } }
        playbackCallback = null
        deviceCallback?.let { runCatching { audioManager.unregisterAudioDeviceCallback(it) } }
        deviceCallback = null
        if (Build.VERSION.SDK_INT >= 31) {
            (modeListener as? AudioManager.OnModeChangedListener)?.let { listener ->
                runCatching { audioManager.removeOnModeChangedListener(listener) }
            }
        }
        modeListener = null
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(noisyReceiver) }
            receiverRegistered = false
        }
    }

    fun release() { cancelResume(); player.removeListener(this) }

    companion object {
        private const val POLL_INTERVAL_MS = 350L
        private const val ACTIVE_AUDIO_POLL_INTERVAL_MS = 500L
        private const val CALL_POLL_INTERVAL_MS = 1_200L
        private const val RESUME_VERIFY_DELAY_MS = 450L
        private val RECOVERY_RETRY_DELAYS_MS = longArrayOf(700L, 1_100L, 1_600L, 2_200L, 3_000L)

        internal fun isInterruptingAudioUsage(usage: Int): Boolean =
            when (usage) {
                SystemAudioAttributes.USAGE_MEDIA,
                SystemAudioAttributes.USAGE_GAME,
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION,
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
                SystemAudioAttributes.USAGE_ALARM,
                SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                SystemAudioAttributes.USAGE_ASSISTANT,
                -> true
                else -> false
            }

        /**
         * Non-`STREAM_MUSIC` interrupting usages whose activity must be observed via
         * [AudioManager.getActivePlaybackConfigurations] (since they may not set `isMusicActive`).
         * `USAGE_MEDIA` and `USAGE_GAME` are intentionally excluded here and checked via real-time
         * `AudioManager.isMusicActive` so stale paused video players never block auto-resume.
         */
        internal fun isNonMusicInterruptingAudioUsage(usage: Int): Boolean =
            when (usage) {
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION,
                SystemAudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
                SystemAudioAttributes.USAGE_ALARM,
                SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE,
                SystemAudioAttributes.USAGE_ASSISTANT,
                -> true
                else -> false
            }

        private fun isNonMusicInterruptingAudioConfig(config: AudioPlaybackConfiguration): Boolean =
            isNonMusicInterruptingAudioUsage(config.audioAttributes.usage)
    }
}
