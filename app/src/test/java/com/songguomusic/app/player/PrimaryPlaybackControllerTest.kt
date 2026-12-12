package com.songguomusic.app.player

import android.media.AudioManager
import androidx.media3.common.Player
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimaryPlaybackControllerTest {
    private val qq = song(1, MusicSource.QQ)
    private val netease = song(2, MusicSource.NETEASE)

    private fun song(id: Long, source: MusicSource) = Song(
        id = id, title = "Track $id", artist = "Artist", album = "Album", albumId = 0,
        durationMs = 180_000, path = null, dateAddedSec = 0, track = 0, source = source,
        remoteId = id.toString(),
    )

    /** Media3 and the OS are fakes. The timeline, authority and focus controllers are production code. */
    private class Deck {
        var media: PrimaryMedia? = null
        var overlap = false
        var playing = false
        var clears = 0
        var requests = 0
        var abandons = 0
        val played = mutableListOf<String>()
        lateinit var focusEvent: (Int) -> Unit
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getMediaItemCount" -> if (media == null) 0 else 1
                "getPlaybackState" -> if (media == null) Player.STATE_IDLE else Player.STATE_READY
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getPlayerError" -> null
                "getBufferedPosition" -> if (media == null) 0L else 50_000L
                "getCurrentPosition" -> 10_000L
                "prepare" -> Unit
                "getPlayWhenReady", "isPlaying" -> playing
                "pause", "stop" -> playing = false
                "clearMediaItems" -> { clears++; media = null }
                "play" -> { played += requireNotNull(media).stableKey; playing = true }
                else -> error("Unexpected player call ${method.name}")
            }
        } as Player
        val focus = SharedAudioFocusManager(
            createRequest = { callback ->
                focusEvent = callback
                PlaybackFocusRequest({ requests++; true }) { abandons++ }
            },
            initialAllowConcurrent = false,
            onDuckScaleChanged = {},
            onFocusLost = { transient -> player.pause(); transient },
            onTransientFocusRegained = {},
        )
        val controller = PrimaryPlaybackController(
            PlaybackAuthorities(), focus, { player }, { media }, {}, { overlap },
        )

        fun start(): Boolean {
            if (!focus.acquireFocus()) return false
            player.play()
            return true
        }

        fun play(song: Song) {
            controller.advance()
            media = controller.identity(song)
            assertTrue(start())
        }
    }

    @Test fun pausedBufferedQqThenFailedNeteaseSelectionAndLogoutCannotResumeQq() {
        val deck = Deck()
        val queue = listOf(qq, netease)
        deck.play(queue.first())
        deck.player.pause()
        deck.focus.abandonFocus()
        val selected = queue[1]
        val request = deck.controller.advance()
        deck.controller.resolutionFailed(request)
        assertTrue(deck.player.bufferedPosition > deck.player.currentPosition + 1_000L)
        assertEquals(qq.stableKey, deck.media?.stableKey)

        deck.controller.invalidate(setOf(MusicSource.QQ), null)
        assertEquals(1, deck.clears)
        assertNull(deck.media)
        val lookups = mutableListOf<String>()
        deck.controller.resume(selected, rebuild = {
            val recovery = requireNotNull(planPlaybackTimelineRecovery(queue, selected.stableKey, 0, 1))
            lookups += recovery.song.stableKey
            deck.play(recovery.song)
        }, resumeInstalled = { deck.start() })
        assertEquals(listOf(netease.stableKey), lookups)
        assertEquals(listOf(qq.stableKey, netease.stableKey), deck.played)
    }

    @Test fun resumeRejectsBothWrongTrackAndSameTrackFromOldAuthority() {
        val deck = Deck()
        deck.play(qq)
        deck.player.pause()
        val old = deck.media
        var rebuilds = 0
        fun resume(song: Song) = deck.controller.resume(song, { rebuilds++ }, { deck.start() })
        resume(netease)
        deck.controller.invalidate(setOf(MusicSource.QQ), null)
        deck.media = old
        resume(qq)
        assertEquals(2, rebuilds)
        assertEquals(2, deck.clears)
        assertFalse(deck.playing)
        deck.media = deck.controller.identity(qq)
        resume(qq)
        assertTrue(deck.playing)
    }

    @Test fun accountChangeKeepsFocusThroughLookupButReleasesItOnTerminalFailure() {
        val deck = Deck()
        deck.play(qq)
        deck.controller.invalidate(setOf(MusicSource.QQ), null)
        val request = deck.controller.advance()
        assertNull(deck.media)
        assertTrue(deck.focus.hasFocus)
        deck.controller.resolutionFailed(request)
        assertFalse(deck.focus.hasFocus)
        assertEquals(1, deck.abandons)
    }

    @Test fun lateFailureCannotReleaseFocusDuringSuccessorLookupOrPlayback() = runBlocking {
        val deck = Deck()
        deck.play(netease)
        deck.controller.invalidate(setOf(MusicSource.NETEASE), null)
        val request = deck.controller.advance()
        val result = CompletableDeferred<Unit>()
        val oldRequest = launch(start = CoroutineStart.UNDISPATCHED) {
            result.await()
            deck.controller.resolutionFailed(request)
        }
        deck.controller.advance()
        result.complete(Unit)
        oldRequest.join()
        assertTrue(deck.focus.hasFocus)
        deck.play(qq)
        deck.controller.resolutionFailed(request)
        assertEquals(0, deck.abandons)
        assertEquals(1, deck.requests)
    }

    @Test fun failedLookupDefersReleaseUntilOutgoingDeckFinishes() {
        val deck = Deck()
        deck.play(qq)
        deck.overlap = true
        deck.controller.detach()
        deck.controller.resolutionFailed(deck.controller.advance())
        assertTrue(deck.focus.hasFocus)
        deck.overlap = false
        deck.controller.releaseFailedFocusIfIdle()
        assertEquals(1, deck.abandons)
    }

    @Test fun successorTakesOverDeferredReleaseBeforeFadeEnds() {
        val deck = Deck()
        deck.play(qq)
        deck.overlap = true
        deck.controller.detach()
        deck.controller.resolutionFailed(deck.controller.advance())
        deck.controller.advance()
        deck.overlap = false
        deck.controller.releaseFailedFocusIfIdle()
        assertTrue(deck.focus.hasFocus)
        assertEquals(0, deck.abandons)
    }

    @Test fun validPlayingMediaRetainsFocusOnFailedLookup() {
        val deck = Deck()
        deck.play(qq)
        deck.controller.resolutionFailed(deck.controller.advance())
        assertTrue(deck.focus.hasFocus)
        assertEquals(0, deck.abandons)
    }

    @Test fun qualityCommitDuringTransientLossCannotAcquireFocus() {
        val deck = Deck()
        deck.play(netease)
        val intent = deck.focus.qualitySwitchIntent(pendingStart = false)
        deck.focusEvent(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val replacement = netease.copy(remoteStreamUrl = "https://example.invalid/new")
        assertTrue(intent.replaceOrRestore(
            deck.player, replacement, netease,
            install = { deck.media = deck.controller.identity(it) },
            blocked = { false }, start = deck::start,
        ))
        assertFalse(deck.playing)
        assertEquals(1, deck.requests)
        assertTrue(deck.focus.isTransientlyPaused)
    }

    @Test fun qualityRollbackAfterLossAndGainCannotBypassQuietWindowOrRevivePendingStart() {
        val deck = Deck()
        deck.play(netease)
        val installed = mutableListOf<Song>()
        val replacement = netease.copy(remoteStreamUrl = "https://example.invalid/new")
        val intent = deck.focus.qualitySwitchIntent(pendingStart = true)
        deck.focusEvent(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        deck.focusEvent(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(intent.replaceOrRestore(
            deck.player, replacement, netease,
            install = { song ->
                installed += song
                if (song === replacement) error("Failed to install replacement")
                deck.media = deck.controller.identity(song)
            },
            blocked = { true }, start = deck::start,
        ))
        assertEquals(listOf(replacement, netease), installed)
        deck.focus.cancelPendingResume()
        assertFalse(intent.apply(deck.player, blocked = false, start = deck::start))
        assertFalse(deck.playing)
        assertEquals(1, deck.requests)
        assertEquals(listOf(netease.stableKey), deck.played)
    }

    @Test fun qualitySwitchHonorsLivePauseAndAnUninterruptedPendingStart() {
        val deck = Deck()
        deck.play(netease)
        val intent = deck.focus.qualitySwitchIntent(pendingStart = false)
        deck.player.pause()
        assertFalse(intent.apply(deck.player, blocked = false, start = deck::start))
        val pending = deck.focus.qualitySwitchIntent(pendingStart = true)
        assertTrue(pending.apply(deck.player, blocked = false, start = deck::start))
        assertTrue(deck.playing)
        assertEquals(1, deck.requests)
    }
}
