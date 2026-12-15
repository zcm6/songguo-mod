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
    val startedAtMs: Long,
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
    ): Boolean {
        if (current !== permit || permit.generation != generation) return false
        if (permit.allows(mediaId, nowMs, pausedByUser, hasExternalOutput)) return true
        // A reconnect or a return to the original occurrence cannot revive a failed check.
        permit.revoke()
        return false
    }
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
/**
 * Pure continuation predicate for the interruption watcher loop:
 * - Stops watching once playback has already resumed unsuppressed or the logical track changed.
 * - Intentionally stays armed across `STATE_IDLE` / expired-URL errors that occur while paused
 *   during a phone call or long interruption so [PlayerController.resumePlaybackFromInterruption]
 *   can refresh the stream and resume cleanly once the interruption finishes.
 */
internal fun shouldContinueInterruptionWatch(
    playWhenReady: Boolean,
    transientlySuppressed: Boolean,
    liveTrackId: String?,
    watchedTrackId: String,
): Boolean {
    if (playWhenReady && !transientlySuppressed) return false
    return liveTrackId != null && liveTrackId == watchedTrackId
}

@UnstableApi
internal class PlaybackInterruptionHandler(
    private val audio: InterruptionAudio,
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    initialSettings: PlaybackInterruptionSettings,
    private val onPendingChanged: (Boolean) -> Unit,
    private val onFocusInterrupted: () -> Unit = {},
    private val shouldIgnoreFocusLoss: () -> Boolean = { false },
    private val isRecoveryInFlight: () -> Boolean = { false },
    private val focus: SharedAudioFocusManager,
    private val currentTrackKey: () -> String? = { null },
    private val resume: (stillAuthorized: () -> Boolean) -> Unit,
) : Player.Listener {
    private val gate = InterruptionResumeGate()
    private var settings = initialSettings
    private var watch: Job? = null
    private var watchWakeups: Channel<Unit>? = null
    private val session = InterruptionResumeSession()
    private var recoveringInternally = false
    private var recoveryAttemptActive = false
    private val generation get() = session.generation
    private var focusReStolenDuringVerify = false
    private var focusGranted = false

    val isWatching: Boolean get() = session.current != null

    /** Focus gain and foreground events may only wake an already authorized watch. */
    fun nudgeWatcher() {
        if (isWatching) {
            watchWakeups?.trySend(Unit)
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

    // Queue occurrence UIDs survive a temporary detach and distinguish repeated tracks.
    private fun activeTrackId(): String? = currentTrackKey() ?: player.currentMediaItem?.mediaId

    fun onDelayedFocus() {
        if (!isWatching && !shouldIgnoreFocusLoss() && settings.resumeAfterInterruption && !settings.allowConcurrentPlayback) {
            watchInterruption(transient = true)
        }
    }

    fun onFocusGranted() {
        if (isWatching) {
            focusGranted = true
            nudgeWatcher()
        }
    }

    fun onExternalFocusLoss(transient: Boolean) {
        audio.log("externalFocusLoss transient=$transient ignoring=${shouldIgnoreFocusLoss()}")
        if (shouldIgnoreFocusLoss()) {
            cancelResume()
            return
        }
        onFocusInterrupted()
        focusGranted = false
        if (recoveryAttemptActive && !isRecoveryInFlight()) {
            focusReStolenDuringVerify = true
            return
        }
        // An in-flight URL refresh must lose its borrowed permit on a second interruption.
        val previous = session.current
        if (previous != null && isRecoveryInFlight()) {
            if (!canResume(previous)) {
                cancelResume()
                return
            }
            cancelWatch(replacing = true)
            watchInterruption(transient, previous)
        } else if (isWatching || settings.canWatchAfterFocusLoss(player.playerError != null, activeTrackId() != null)) {
            watchInterruption(transient)
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        audio.log("ready=$playWhenReady reason=$reason suppression=${player.playbackSuppressionReason}")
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

    private fun canResume(permit: InterruptionResumeAuthorization): Boolean =
        settings.resumeAfterInterruption && !settings.allowConcurrentPlayback &&
            session.canResume(permit, activeTrackId(), audio.nowMs(),
                shouldIgnoreFocusLoss(), audio::hasExternalAudioOutput)

    private fun watchInterruption(transient: Boolean, previous: InterruptionResumeAuthorization? = null) {
        if (isWatching) {
            gate.onAdditionalFocusLoss(audio.nowMs(), transient)
            nudgeWatcher()
            return
        }
        val id = activeTrackId() ?: return
        val nowMs = audio.nowMs()
        val watchStartMs = previous?.startedAtMs ?: nowMs
        val permit = session.begin(id, watchStartMs, previous?.requiresExternalOutput == true || audio.hasExternalAudioOutput())
        val request = permit.generation
        gate.arm(id, nowMs, transient = transient)
        onPendingChanged(true)
        val changes = Channel<Unit>(Channel.CONFLATED)
        watchWakeups = changes
        audio.observe(
            wake = { if (request == generation) changes.trySend(Unit) },
            unplug = {
                if (request == generation && permit.requiresExternalOutput) {
                    audio.log("external output disconnected during interruption; cancelling auto-resume")
                    cancelResume()
                }
            },
            noisy = { if (request == generation) cancelResume() },
        )
        watch = scope.launch {
            try {
                var lastActivity: Pair<Boolean, Boolean>? = null
                var retryCount = 0
                while (gate.pending && request == generation) {
                    val now = audio.nowMs()
                    val remaining = InterruptionResumeAuthorization.MAX_WATCH_MS - (now - watchStartMs)
                    if (remaining <= 0) break
                    val pollMs = when {
                        lastActivity?.second == true && Build.VERSION.SDK_INT >= 31 -> CALL_POLL_INTERVAL_MS
                        lastActivity?.first == true -> ACTIVE_AUDIO_POLL_INTERVAL_MS
                        else -> POLL_INTERVAL_MS
                    }
                    withTimeoutOrNull(minOf(pollMs, remaining)) { changes.receive() }
                    if (request != generation) break
                    val liveTrackId = activeTrackId()
                    if (!shouldContinueInterruptionWatch(
                            playWhenReady = player.playWhenReady,
                            transientlySuppressed = isTransientlySuppressed(),
                            liveTrackId = liveTrackId,
                            watchedTrackId = id,
                        )
                    ) break

                    val sampleNow = audio.nowMs()
                    val activity = audio.activity(sampleNow - watchStartMs, player.isPlaying)
                    if (activity != lastActivity) {
                        audio.log("activeAudio=${activity.first} communication=${activity.second} transient=$transient")
                        lastActivity = activity
                    }
                    // Real ongoing interrupting audio resets quiet-failure retries so a long call or
                    // multi-video session never exhausts retries before the user finishes.
                    if (activity.first || activity.second) {
                        retryCount = 0
                    }
                    if (focus.isDelayedFocusPending) continue
                    val gained = focusGranted && !activity.first && !activity.second
                    if (gained || gate.sample(liveTrackId, sampleNow, activity.first, activity.second)) {
                        focusGranted = false
                        gate.cancel()
                        if (!canResume(permit)) break
                        audio.log("quiet recovery attempt=${retryCount + 1} transient=${isTransientlySuppressed()}")
                        focusReStolenDuringVerify = false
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
                        // Route removal and explicit pause can revoke the borrowed permit
                        // throughout a slow URL refresh, including a subsequent delayed grant.
                        while (request == generation && isRecoveryInFlight() && canResume(permit)) {
                            delay(POLL_INTERVAL_MS)
                        }
                        if (request != generation || !canResume(permit)) break
                        recoveryAttemptActive = false
                        val recovered = !focusReStolenDuringVerify && (player.isPlaying ||
                            (player.playWhenReady && !isTransientlySuppressed() &&
                                player.playbackState == Player.STATE_BUFFERING))
                        if (recovered) break
                        val delayedByOs = focus.isDelayedFocusPending
                        if (!delayedByOs && !focusReStolenDuringVerify && retryCount >= RECOVERY_RETRY_DELAYS_MS.size) {
                            audio.log("recovery did not stick after ${retryCount + 1} quiet attempts")
                            break
                        }
                        val retryWaitMs = when {
                            focusReStolenDuringVerify -> RESTOLEN_BACKOFF_DELAYS_MS[minOf(retryCount, RESTOLEN_BACKOFF_DELAYS_MS.lastIndex)]
                            delayedByOs -> DELAYED_FOCUS_RECHECK_MS
                            else -> RECOVERY_RETRY_DELAYS_MS[minOf(retryCount, RECOVERY_RETRY_DELAYS_MS.lastIndex)]
                        }
                        if (!delayedByOs) retryCount++
                        val retryId = permit.mediaId
                        val rearmTransient = !focusReStolenDuringVerify && delayedByOs
                        gate.arm(retryId, audio.nowMs() - InterruptionResumeGate.OWN_AUDIO_DRAIN_MS, transient = rearmTransient)
                        gate.rearmAfterRetry(
                            audio.nowMs(),
                            transient = rearmTransient,
                            heardMedia = !delayedByOs,
                        )
                        withTimeoutOrNull(retryWaitMs) { changes.receive() }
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
        // A playlist replacement may detach briefly while refreshing the same occurrence.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
            activeTrackId() == session.current?.mediaId &&
            (mediaItem != null || recoveryAttemptActive && isRecoveryInFlight())
        ) return
        cancelResume()
    }

    fun cancelResume() = cancelWatch(replacing = false)

    private fun cancelWatch(replacing: Boolean) {
        recoveryAttemptActive = false
        focusGranted = false
        watchWakeups = null
        val oldWatch = watch
        watch = null
        stopWatching(replacing)
        oldWatch?.cancel()
    }

    private fun stopWatching(replacing: Boolean = false) {
        gate.cancel()
        focusGranted = false
        if (!isWatching) return
        session.cancel()
        if (!replacing) {
            focus.cancelPendingResume()
            onPendingChanged(false)
        }
        audio.stopObserving()
    }

    fun release() { cancelResume(); player.removeListener(this) }

    companion object {
        private const val POLL_INTERVAL_MS = 350L
        private const val ACTIVE_AUDIO_POLL_INTERVAL_MS = 500L
        private const val CALL_POLL_INTERVAL_MS = 1_200L
        private const val RESUME_VERIFY_DELAY_MS = 450L
        private const val DELAYED_FOCUS_RECHECK_MS = 3_000L
        private val RECOVERY_RETRY_DELAYS_MS = longArrayOf(700L, 1_100L, 1_600L, 2_200L, 3_000L)
        private val RESTOLEN_BACKOFF_DELAYS_MS = longArrayOf(3_000L, 5_000L, 8_000L, 12_000L)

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

        internal fun isNonMusicInterruptingAudioConfig(config: AudioPlaybackConfiguration): Boolean =
            isNonMusicInterruptingAudioUsage(config.audioAttributes.usage)
    }
}

internal interface InterruptionAudio {
    fun nowMs(): Long
    fun log(message: String)
    fun hasExternalAudioOutput(): Boolean
    fun activity(elapsedMs: Long, playing: Boolean): Pair<Boolean, Boolean>
    fun observe(wake: () -> Unit, unplug: () -> Unit, noisy: () -> Unit)
    fun stopObserving()
}

@UnstableApi
internal class AndroidInterruptionAudio(private val context: Context) : InterruptionAudio {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = HandlerCompat.createAsync(Looper.getMainLooper())
    private var receiverRegistered = false
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var modeListener: Any? = null

    override fun nowMs() = SystemClock.elapsedRealtime()
    override fun log(message: String) { Log.i("SongInterruption", message) }

    override fun hasExternalAudioOutput(): Boolean = runCatching {
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { isExternalPlaybackDeviceType(it.type) }
    }.getOrDefault(false)

    override fun activity(elapsedMs: Long, playing: Boolean): Pair<Boolean, Boolean> {
        val communicationActive = audioManager.mode != AudioManager.MODE_NORMAL
        // Non-music interrupting streams (calls, alarms, ringtones, assistants) may not route on
        // STREAM_MUSIC, so inspect activePlaybackConfigurations specifically for them.
        val nonMusicConfigActive = runCatching {
            audioManager.activePlaybackConfigurations.any(PlaybackInterruptionHandler::isNonMusicInterruptingAudioConfig)
        }.getOrDefault(false)
        // For USAGE_MEDIA / USAGE_GAME (which always route on STREAM_MUSIC), use real-time
        // AudioFlinger `isMusicActive` so stale PAUSED/IDLE AudioTracks kept open by video/social
        // apps (or our own suppressed ExoPlayer) never block recovery until the user switches apps.
        val musicActive = elapsedMs >= InterruptionResumeGate.OWN_AUDIO_DRAIN_MS &&
            !playing && runCatching { audioManager.isMusicActive }.getOrDefault(false)
        return (nonMusicConfigActive || musicActive) to communicationActive
    }

    private var noisyReceiver: BroadcastReceiver? = null

    override fun observe(wake: () -> Unit, unplug: () -> Unit, noisy: () -> Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) noisy()
            }
        }
        noisyReceiver = receiver
        receiverRegistered = runCatching {
            ContextCompat.registerReceiver(context, receiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess

        val callback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
                wake()
            }
        }
        playbackCallback = callback
        runCatching { audioManager.registerAudioPlaybackCallback(callback, mainHandler) }

        // Guard against headphone/BT unplug while already paused in a phone call (where Android
        // often skips ACTION_AUDIO_BECOMING_NOISY because our stream wasn't actively outputting).
        val devCb = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (removedDevices.any { it.isSink && isExternalPlaybackDeviceType(it.type) }) {
                    unplug()
                }
            }
        }
        deviceCallback = devCb
        runCatching { audioManager.registerAudioDeviceCallback(devCb, mainHandler) }

        if (Build.VERSION.SDK_INT >= 31) {
            val listener = AudioManager.OnModeChangedListener {
                wake()
            }
            modeListener = listener
            runCatching {
                audioManager.addOnModeChangedListener(ContextCompat.getMainExecutor(context), listener)
            }
        }
    }

    override fun stopObserving() {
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
        noisyReceiver = null
    }
}
