package com.songguomusic.app.player

import android.media.AudioAttributes as SystemAudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackInterruptionRecoveryTest {
    @Test fun unplugAfterTransientLossRevokesLeaseAndIgnoresLateGainEvenAfterNewPlay() {
        val callbacks = mutableListOf<(Int) -> Unit>()
        var abandoned = 0
        var wakeups = 0
        val focus = SharedAudioFocusManager(
            createRequest = { listener ->
                callbacks += listener
                PlaybackFocusRequest({ true }) { abandoned++ }
            },
            initialAllowConcurrent = false,
            onDuckScaleChanged = {},
            onFocusLost = { transient -> transient },
            onTransientFocusRegained = { wakeups++ },
        )
        assertTrue(focus.acquireFocus())
        val oldRequest = callbacks.single()
        oldRequest(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(focus.isTransientlyPaused)
        val permit = InterruptionResumeAuthorization("song", 0, requiresExternalOutput = true)
        assertFalse(permit.allows("song", 500, pausedByUser = false) { false })
        focus.cancelPendingResume()
        oldRequest(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(focus.isTransientlyPaused || focus.hasFocus)
        assertEquals(1, abandoned)
        assertTrue(focus.acquireFocus())
        callbacks.last()(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        oldRequest(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(focus.isTransientlyPaused)
        assertEquals(0, wakeups)
    }

    @Test fun gainOnlyWakesWatcherAndCannotBypassRouteSongPauseOrTimeoutChecks() {
        lateinit var change: (Int) -> Unit
        var abandoned = 0
        var wakeups = 0
        val focus = SharedAudioFocusManager(
            createRequest = { listener ->
                change = listener
                PlaybackFocusRequest({ true }) { abandoned++ }
            },
            initialAllowConcurrent = false,
            onDuckScaleChanged = {},
            onFocusLost = { true },
            onTransientFocusRegained = { wakeups++ },
        )
        assertTrue(focus.acquireFocus())
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val permit = InterruptionResumeAuthorization("song", 0, requiresExternalOutput = true)
        change(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1, wakeups)
        assertFalse(permit.allows("song", 500, false) { false })
        assertFalse(permit.allows("other", 500, false) { true })
        assertFalse(permit.allows("song", 500, true) { true })
        assertFalse(permit.allows("song", InterruptionResumeAuthorization.MAX_WATCH_MS, false) { true })
        assertTrue(permit.allows("song", 500, false) { true })
        focus.cancelPendingResume()
        assertEquals(1, abandoned)
        assertFalse(focus.hasFocus || focus.isTransientlyPaused)
    }

    @Test fun unplugThenReconnectDuringStreamRefreshPermanentlyRevokesDelayedPlay() = runBlocking {
        var connected = true
        val session = InterruptionResumeSession()
        lateinit var change: (Int) -> Unit
        var requests = 0
        val focus = SharedAudioFocusManager(
            createRequest = { callback ->
                change = callback
                PlaybackFocusRequest({ requests++; true }) {}
            },
            initialAllowConcurrent = false,
            onDuckScaleChanged = {},
            onFocusLost = { transient ->
                session.begin("song", 100, connected)
                transient
            },
            onTransientFocusRegained = {},
        )
        assertTrue(focus.acquireFocus())
        change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val permit = requireNotNull(session.current)
        fun mayPlay(nowMs: Long) = session.canResume(permit, "song", nowMs, false) { connected }
        assertTrue(mayPlay(2_000))
        val url = CompletableDeferred<Unit>()
        val delayedStart = async(start = CoroutineStart.UNDISPATCHED) {
            url.await()
            mayPlay(3_000) && focus.acquireFocus()
        }
        connected = false
        session.cancel()
        focus.cancelPendingResume()
        assertFalse(mayPlay(2_100))
        connected = true
        url.complete(Unit)
        assertFalse(delayedStart.await())
        assertFalse(permit.allows("song", 3_000, false) { connected })
        assertEquals(1, requests)
        assertFalse(focus.hasFocus)
    }

    @Test fun newInterruptionOfSameTrackCannotReuseAnEarlierRefresh() {
        val session = InterruptionResumeSession()
        val old = session.begin("same", 0, external = true)
        val delayedAuthorization = { session.canResume(old, "same", 2_000, false) { true } }
        assertTrue(delayedAuthorization())
        val fresh = session.begin("same", 1_500, external = true)
        assertFalse(delayedAuthorization())
        assertTrue(session.canResume(fresh, "same", 2_000, false) { true })
    }

    @Test fun permanentFocusLossIgnoresBriefShortVideoGapBeforeResuming() {
        val gate = InterruptionResumeGate()
        gate.arm("track-1", nowMs = 1_000L, transient = false)
        // Own AudioTrack draining (< 450ms) does not arm quiet recovery.
        assertFalse(gate.sample("track-1", nowMs = 1_300L, musicActive = false, communicationActive = false))
        // Other app plays short video.
        assertFalse(gate.sample("track-1", nowMs = 2_000L, musicActive = true, communicationActive = false))
        // User swipes to next video: 1.2s silent gap (< 1.6s OBSERVED_MEDIA_QUIET_MS) must NOT blast music.
        assertFalse(gate.sample("track-1", nowMs = 3_000L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-1", nowMs = 4_200L, musicActive = false, communicationActive = false))
        // Next video starts -> resets quiet clock.
        assertFalse(gate.sample("track-1", nowMs = 4_400L, musicActive = true, communicationActive = false))
        // Video ends and stays silent for >= 1.6s -> resumes cleanly.
        assertFalse(gate.sample("track-1", nowMs = 5_000L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-1", nowMs = 6_400L, musicActive = false, communicationActive = false))
        assertTrue(gate.sample("track-1", nowMs = 6_650L, musicActive = false, communicationActive = false))
        assertFalse(gate.pending)
    }

    @Test fun transientCallInterruptionCountsCommunicationAndRecoversCleanly() {
        val gate = InterruptionResumeGate()
        gate.arm("track-2", nowMs = 0L, transient = true)
        assertFalse(gate.sample("track-2", nowMs = 600L, musicActive = false, communicationActive = true))
        // Call ends at 2_000ms.
        assertFalse(gate.sample("track-2", nowMs = 2_000L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-2", nowMs = 2_900L, musicActive = false, communicationActive = false))
        // After 1.1s transient quiet settle window -> resumes.
        assertTrue(gate.sample("track-2", nowMs = 3_150L, musicActive = false, communicationActive = false))
    }

    @Test fun unobservedPermanentInterruptionWaitsFullGraceWindow() {
        val gate = InterruptionResumeGate()
        gate.arm("track-3", nowMs = 10_000L, transient = false)
        assertFalse(gate.sample("track-3", nowMs = 10_600L, musicActive = false, communicationActive = false))
        assertFalse(gate.sample("track-3", nowMs = 12_200L, musicActive = false, communicationActive = false))
        assertTrue(gate.sample("track-3", nowMs = 12_500L, musicActive = false, communicationActive = false))
    }

    @Test fun ghostUnknownUsageDoesNotBlockRecoveryWhileRealInterruptionsDo() {
        assertTrue(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_MEDIA))
        assertTrue(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_VOICE_COMMUNICATION))
        assertTrue(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_ALARM))
        assertTrue(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE))
        assertFalse(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_UNKNOWN))
        assertFalse(PlaybackInterruptionHandler.isInterruptingAudioUsage(SystemAudioAttributes.USAGE_ASSISTANCE_SONIFICATION))
    }

    @Test fun stalePausedMediaConfigDoesNotBlockRecoveryWhileNonMusicCallsAndAlarmsDo() {
        // USAGE_MEDIA / USAGE_GAME are checked via real-time AudioFlinger `isMusicActive`, never
        // via stale paused entries in `activePlaybackConfigurations` (which previously blocked
        // auto-resume until the user manually switched away from video/social apps).
        assertFalse(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_MEDIA))
        assertFalse(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_GAME))
        assertFalse(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_UNKNOWN))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_VOICE_COMMUNICATION))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_ALARM))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_NOTIFICATION_RINGTONE))
        assertTrue(PlaybackInterruptionHandler.isNonMusicInterruptingAudioUsage(SystemAudioAttributes.USAGE_ASSISTANT))
    }

    @Test fun externalOutputClassifierDistinguishesHeadphonesFromBuiltInSpeaker() {
        assertTrue(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertTrue(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertFalse(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(isExternalPlaybackDeviceType(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
    }
}
