package com.songguomusic.app.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.data.remote.PRIVATE_PLAYBACK_MARKER
import com.songguomusic.app.data.remote.usesDedicatedPlaybackAccount
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackAudioFadeControllerTest {
    private fun testSong(
        id: Long,
        album: String,
        artist: String = "Artist A",
        source: MusicSource = MusicSource.NETEASE,
        albumId: String = "",
    ): Song = Song(
        id = id,
        title = "Track $id",
        artist = artist,
        album = album,
        albumId = if (source == MusicSource.LOCAL) album.hashCode().toLong() and 0x7FFFFFFFL else 0L,
        durationMs = 210_000L,
        path = null,
        dateAddedSec = 0L,
        track = id.toInt(),
        source = source,
        remoteId = id.toString(),
        platformData = if (albumId.isNotEmpty()) mapOf("album_id" to albumId) else emptyMap(),
    )

    @Test fun dedicatedSwitchInvalidatesEveryIncomingOccurrenceWithoutInterruptingLocalOrQq() {
        val incoming = testSong(2, "Next").copy(
            remoteStreamUrl = "https://example.invalid/old",
            remoteHeaders = mapOf("Cookie" to "fixture"),
            platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated", "playback_quality" to "lossless"),
        )
        val other = testSong(3, "Other", source = MusicSource.BODIAN)
        for (source in listOf(MusicSource.LOCAL, MusicSource.QQ)) {
            val current = testSong(1, "Now", source = source)
            val rows = mutableListOf(current, incoming, other, incoming.copy(isTrial = true))
            val cached = rows.indices.toMutableSet()
            invalidatePrivatePlaybackRows(rows, privatePlaybackSources(toggleChanged = false), keepIndex = 0) {
                cached.remove(it)
            }
            assertEquals(setOf(0, 2), cached)
            assertSame(current, rows[0])
            assertSame(other, rows[2])
            for (index in listOf(1, 3)) {
                val row = rows[index]
                assertEquals(incoming.stableKey, row.stableKey)
                assertNull(row.remoteStreamUrl)
                assertTrue(row.remoteHeaders.isEmpty())
                assertTrue(row.platformData.isEmpty())
                assertFalse(row.usesDedicatedPlaybackAccount)
                assertFalse(row.isTrial)
            }
        }
    }

    @Test fun privateToggleAlsoRetiresKugouAndBodianAndKeepsThePlayingRowOnly() {
        val sources = privatePlaybackSources(toggleChanged = true)
        assertEquals(setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN), sources)
        val rows = sources.mapIndexed { index, source ->
            testSong(index.toLong(), "Queue", source = source).copy(remoteStreamUrl = "https://example.invalid/$index")
        }.toMutableList()
        val playing = rows[0]
        invalidatePrivatePlaybackRows(rows, sources, keepIndex = 0) {}
        assertSame(playing, rows[0])
        assertTrue(rows.drop(1).all { it.remoteStreamUrl == null })
        invalidatePrivatePlaybackRows(rows, sources, keepIndex = -1) {}
        assertTrue(rows.all { it.remoteStreamUrl == null })
    }

    @Test fun fullDedicatedTrackIsEligibleForCrossfadeAndAutoMixPrefetch() {
        val song = testSong(2, "Next").copy(platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated"))
        assertTrue(song.canPrefetchNeighborAudio())
        assertFalse(song.copy(isTrial = true).canPrefetchNeighborAudio())
        assertFalse(song.copy(platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "1")).canPrefetchNeighborAudio())
        val current = testSong(1, "Now", source = MusicSource.LOCAL)
        for (mode in listOf(AudioTransitionMode.CROSSFADE, AudioTransitionMode.AUTO_MIX)) {
            assertTrue(shouldCrossfadeTracks(mode, current, song, PlayMode.LIST_LOOP, 0, 1, current.durationMs, 4, false))
        }
    }

    @Test fun equalPowerCurvesAreMonotonicAndBounded() {
        assertEquals(0f, equalPowerFadeInGain(0f), 1e-5f)
        assertEquals(1f, equalPowerFadeInGain(1f), 1e-5f)
        assertEquals(1f, equalPowerFadeOutGain(0f), 1e-5f)
        assertEquals(0f, equalPowerFadeOutGain(1f), 1e-5f)
        assertEquals(0f, equalPowerFadeInGain(-1f), 1e-5f)
        assertEquals(1f, equalPowerFadeInGain(2f), 1e-5f)

        var prevIn = -1f
        var prevOut = 2f
        for (i in 0..20) {
            val t = i / 20f
            val gIn = equalPowerFadeInGain(t)
            val gOut = equalPowerFadeOutGain(t)
            assertTrue(gIn >= prevIn)
            assertTrue(gOut <= prevOut)
            // Equal-power property: sin^2 + cos^2 == 1
            assertEquals(1f, gIn * gIn + gOut * gOut, 1e-4f)
            prevIn = gIn
            prevOut = gOut
        }
    }

    /** The fake deck intentionally sends no isPlaying callback when play() repeats. */
    private class Deck(var playing: Boolean = true) {
        var released = false
        val gains = mutableListOf(1f)
        val player = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getVolume" -> gains.last()
                "setVolume" -> gains.add(args!![0] as Float)
                "isPlaying", "getPlayWhenReady" -> playing
                "getPlaybackState" -> Player.STATE_READY
                "play" -> { playing = true }
                "pause", "stop" -> { playing = false }
                "release" -> { released = true }
                "addListener", "removeListener" -> Unit
                else -> error("Unexpected deck call: " + method.name)
            }
        } as ExoPlayer
    }

    private class Overlap(scope: CoroutineScope, ready: Boolean = true) {
        var now = 0L
        val fade = PlaybackAudioFadeController(scope, nowMs = { now }, logOverlapStart = {})
        val outgoing = Deck()
        val incoming = Deck(ready)
        val primary = incoming.player

        suspend fun startAt(elapsedMs: Long) {
            fade.beginManualOverlapCrossfade(outgoing.player, primary, fadeOutMs = 2_000L, fadeInMs = 2_000L)
            now = elapsedMs
            await { outgoing.player.volume == equalPowerFadeOutGain(elapsedMs / 2_000f) }
        }

        suspend fun freeze() {
            assertTrue(fade.pauseActiveCrossfade(primary))
            assertFalse(fade.canContinueManualOverlap(primary))
            now += AUDIO_FADE_CROSSFADE_PAUSE_MS
            await { !fade.isFadingOutToPause }
            assertTrue(fade.isOverlapCrossfadeActive)
            assertFalse(fade.canContinueManualOverlap(primary))
            assertFalse(primary.isPlaying)
            assertEquals(0f, primary.volume, 0f)
        }

        suspend fun finishRamp() {
            assertTrue(fade.isRampActive)
            now += 1_000L
            await { !fade.isRampActive }
            assertEquals(1f, primary.volume, 0f)
        }

        suspend fun await(done: () -> Boolean) {
            withTimeout(3_000L) {
                while (!done()) delay(1L)
            }
        }
    }

    @Test fun replacingFrozenDecksRetiresOldWriterEvenWhenResolutionStartedDuringOverlap() = runBlocking {
        for (continueManual in listOf(false, true)) {
            val scene = Overlap(this)
            scene.startAt(600L)
            scene.freeze()
            scene.fade.armTimelineFadeIn(scene.primary, AUDIO_FADE_MANUAL_SWITCH_IN_MS, continueManual)
            assertTrue(scene.outgoing.released)
            assertFalse(scene.fade.isOverlapCrossfadeActive)
            scene.primary.play()
            scene.fade.onPlaybackStarted(scene.primary)
            scene.finishRamp()
        }
    }

    @Test fun rebuildingEmptyPrimaryAfterPauseUsesAudibleResumeFloor() = runBlocking {
        val scene = Overlap(this, ready = false)
        scene.startAt(400L)
        assertTrue(scene.fade.canContinueManualOverlap(scene.primary))
        scene.fade.armTimelineFadeIn(scene.primary, AUDIO_FADE_MANUAL_SWITCH_IN_MS, continueManualOverlap = true)
        assertFalse(scene.outgoing.released)
        scene.freeze()
        scene.fade.armTimelineFadeIn(scene.primary, AUDIO_FADE_RESUME_MS, resume = true)
        assertTrue(scene.outgoing.released)
        assertEquals(AUDIO_FADE_RESUME_START_GAIN, scene.primary.volume, 0f)
        scene.primary.play()
        scene.fade.onPlaybackStarted(scene.primary)
        scene.finishRamp()
    }

    @Test fun resumingLateOverlapKeepsItsGainWhenRejoiningTheBlend() = runBlocking {
        val scene = Overlap(this)
        scene.startAt(1_900L)
        scene.freeze()
        assertTrue(scene.fade.resumeActiveCrossfade(scene.primary))
        val writesBeforeRamp = scene.incoming.gains.size
        scene.now += AUDIO_FADE_CROSSFADE_RESUME_MS
        scene.await { scene.incoming.gains.size >= writesBeforeRamp + 2 }
        val expected = equalPowerFadeInGain(.95f)
        assertTrue(scene.incoming.gains.drop(writesBeforeRamp).all { it >= expected - .0001f })
        assertFalse(scene.outgoing.released)
        scene.now += 200L
        scene.await { !scene.fade.isOverlapCrossfadeActive }
        assertTrue(scene.outgoing.released)
        assertEquals(1f, scene.primary.volume, 0f)
    }

    @Test fun reversingPauseInLastFramesCannotPauseTheSurvivingDeckLater() = runBlocking {
        val scene = Overlap(this)
        scene.startAt(1_980L)
        assertTrue(scene.fade.pauseActiveCrossfade(scene.primary))
        yield()
        assertTrue(scene.fade.resumeActiveCrossfade(scene.primary))
        scene.now += AUDIO_FADE_CROSSFADE_PAUSE_MS
        yield()
        assertFalse(scene.fade.isOverlapCrossfadeActive)
        assertTrue(scene.outgoing.released)
        assertTrue(scene.primary.isPlaying)
    }

    @Test fun stillPlayingSeekAndRepeatPlayConsumeOnlyTheirOwnPendingRampOnce() = runBlocking {
        val scene = Overlap(this)
        val other = Deck()
        for (resume in listOf(false, true)) {
            if (resume) scene.fade.armResumeFadeIn(scene.primary)
            else scene.fade.armFadeIn(scene.primary, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
            scene.fade.startPendingFadeIfPlaying(other.player)
            assertFalse(scene.fade.isRampActive)
            scene.primary.pause()
            scene.fade.startPendingFadeIfPlaying(scene.primary)
            assertFalse(scene.fade.isRampActive)
            scene.primary.play()
            scene.primary.play()
            scene.fade.startPendingFadeIfPlaying(scene.primary)
            scene.finishRamp()
            scene.primary.volume = 0f
            scene.fade.startPendingFadeIfPlaying(scene.primary)
            assertFalse(scene.fade.isRampActive)
            assertEquals(0f, scene.primary.volume, 0f)
        }
    }

    @Test fun effectiveCrossfadeWindowClampsToAppleMusicRangeAndShortTracks() {
        assertEquals(4_000L, effectiveCrossfadeWindowMs(210_000L, 4))
        assertEquals(1_000L, effectiveCrossfadeWindowMs(210_000L, 0))
        assertEquals(12_000L, effectiveCrossfadeWindowMs(210_000L, 20))
        // Short track (< 10s) skips crossfade cleanly.
        assertEquals(0L, effectiveCrossfadeWindowMs(8_000L, 4))
        // 18s track with 12s requested caps at duration / 3 (6s).
        assertEquals(6_000L, effectiveCrossfadeWindowMs(18_000L, 12))
    }

    @Test fun crossfadeRespectsAppleMusicAlbumGaplessRuleAndAutoMixPlaceholder() {
        val albumTrack1 = testSong(1L, album = "Dark Side", artist = "Pink Floyd")
        val albumTrack2 = testSong(2L, album = "Dark Side", artist = "Pink Floyd")
        val otherAlbumTrack = testSong(3L, album = "Wish You Were Here", artist = "Pink Floyd")

        // Different albums in sequential order -> crossfade enabled.
        assertTrue(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Consecutive tracks from the SAME album in sequential order -> gapless preserved (no crossfade).
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = albumTrack2,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Shuffling the same album -> crossfade active just like Apple Music.
        assertTrue(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = albumTrack2,
                playMode = PlayMode.SHUFFLE,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // OFF must NOT intervene; AUTO_MIX is active on non-same-album eligible tracks and still
        // respects same-album consecutive gapless continuity.
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.OFF,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )
        assertTrue(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.AUTO_MIX,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.AUTO_MIX,
                current = albumTrack1,
                next = albumTrack2,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Repeat-one and sleep-timer track-end stop never crossfade.
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.REPEAT_ONE,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = true,
            ),
        )
    }

    @Test fun fallbackOutroFadeAppliesOnlyInFinalWindowOfLongTracks() {
        val duration = 180_000L
        assertEquals(1f, trackOutroFadeGain(0L, duration), 1e-5f)
        assertEquals(1f, trackOutroFadeGain(duration - AUDIO_FADE_FALLBACK_OUTRO_MS, duration), 1e-5f)
        val half = trackOutroFadeGain(duration - AUDIO_FADE_FALLBACK_OUTRO_MS / 2, duration)
        assertTrue(half in 0.65f..0.76f)
        assertEquals(0f, trackOutroFadeGain(duration, duration), 1e-5f)
        assertEquals(1f, trackOutroFadeGain(9_500L, 9_900L), 1e-5f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun pauseAndResumeFadeEnvelopesAreSmoothAndFollowCrossfadeMode() {
        // Pause fade-out stays untouched (450 ms single-track, 380 ms mid-crossfade).
        assertEquals(450L, AUDIO_FADE_PAUSE_MS)
        assertEquals(380L, AUDIO_FADE_CROSSFADE_PAUSE_MS)
        // Play/Resume fade-in is shortened (~180 ms) and starts from an audible non-zero floor.
        assertTrue(AUDIO_FADE_RESUME_MS in 140L..240L)
        assertTrue(AUDIO_FADE_CROSSFADE_RESUME_MS in 140L..240L)
        assertTrue(AUDIO_FADE_RESUME_START_GAIN in 0.25f..0.50f)
        assertEquals(1_200L, manualCrossfadeWindowMs(1))
        assertEquals(2_000L, manualCrossfadeWindowMs(2))
        assertEquals(2_200L, manualCrossfadeWindowMs(4))
        assertEquals(2_200L, manualCrossfadeWindowMs(12))

        // Pause perceptual curve unchanged; play/resume starts non-zero and swells briskly to 1.0.
        assertEquals(0f, perceptualFadeInGain(0f), 1e-5f)
        assertEquals(1f, perceptualFadeInGain(1f), 1e-5f)
        assertEquals(1f, perceptualFadeOutGain(0f), 1e-5f)
        assertEquals(0f, perceptualFadeOutGain(1f), 1e-5f)
        assertTrue(perceptualFadeOutGain(0.5f) < 0.30f)
        assertTrue(perceptualFadeInGain(0.5f) < 0.30f)
        assertEquals(AUDIO_FADE_RESUME_START_GAIN, playResumeFadeInGain(0f), 1e-5f)
        assertTrue(playResumeFadeInGain(0.5f) > 0.70f)
        assertEquals(1f, playResumeFadeInGain(1f), 1e-5f)

        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val controller = PlaybackAudioFadeController(scope)
        assertTrue(controller.enabled)
        controller.setTransitionMode(AudioTransitionMode.OFF, activePlayer = null)
        assertFalse(controller.enabled)
        assertFalse(controller.isSmartAutoMix)
        controller.setTransitionMode(AudioTransitionMode.AUTO_MIX, activePlayer = null)
        assertTrue(controller.enabled)
        assertTrue(controller.isSmartAutoMix)
        controller.setAutoMixStyle(com.songguomusic.app.data.prefs.AutoMixStyle.DYNAMIC)
        assertEquals(com.songguomusic.app.data.prefs.AutoMixStyle.DYNAMIC, controller.autoMixStyle)
        controller.setTransitionMode(AudioTransitionMode.CROSSFADE, activePlayer = null)
        assertTrue(controller.enabled)
        assertFalse(controller.isSmartAutoMix)
    }

    @Test fun manualOverlapForegroundHoldClearsOnPauseAndHandoffStartsFadeInImmediately() = runBlocking {
        var now = 0L
        var holdTransitions = 0
        val fade = PlaybackAudioFadeController(
            this,
            nowMs = { now },
            logOverlapStart = {},
            onOverlapStateChanged = { holdTransitions++ },
        )
        val outgoing = Deck(playing = true)
        val incoming = Deck(playing = false)
        fade.beginManualOverlapCrossfade(outgoing.player, incoming.player, fadeOutMs = 1_200L, fadeInMs = 1_000L)
        assertTrue(fade.isActiveOverlapForForeground)
        assertTrue(holdTransitions > 0)

        // Pausing mid-crossfade must immediately release the active foreground hold.
        assertTrue(fade.pauseActiveCrossfade(incoming.player))
        assertFalse(fade.isActiveOverlapForForeground)
        now += AUDIO_FADE_CROSSFADE_PAUSE_MS
        withTimeout(3_000L) { while (fade.isFadingOutToPause) delay(1L) }
        assertTrue(fade.isCrossfadePaused)
        assertFalse(fade.isActiveOverlapForForeground)

        // Resuming restores active foreground hold until completion.
        assertTrue(fade.resumeActiveCrossfade(incoming.player))
        assertTrue(fade.isActiveOverlapForForeground)
        withTimeout(3_000L) {
            while (fade.isOverlapCrossfadeActive) {
                now += 200L
                delay(1L)
            }
        }
        assertFalse(fade.isActiveOverlapForForeground)
        assertEquals(1f, incoming.player.volume, 0f)

        // Manual-overlap handoff when outgoing finishes before incoming starts must not stick at volume 0.
        val outgoing2 = Deck(playing = true)
        val incoming2 = Deck(playing = false)
        fade.beginManualOverlapCrossfade(outgoing2.player, incoming2.player, fadeOutMs = 1_200L, fadeInMs = 900L)
        now += 1_500L
        withTimeout(3_000L) {
            while (fade.isOverlapCrossfadeActive) delay(1L)
        }
        assertFalse(fade.isActiveOverlapForForeground)
        assertEquals(1f, incoming2.player.volume, 0f)
    }
}
