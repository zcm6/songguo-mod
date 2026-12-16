package com.songguomusic.app.player

import android.media.AudioManager
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.*
import com.songguomusic.app.player.PlaybackAudioFadeControllerTest.Deck
import com.songguomusic.app.player.PlaybackAudioFadeControllerTest.Overlap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class QqDedicatedPlaybackStateMachineTest {
    private val source = MusicSource.QQ
    private val affected = setOf(source)
    private val url = "https://fixture.qq.com/sample.m4a"
    private val track = Song(82001, "song", "artist", "", 0, 198000, null, 0, 1, source, "82001")
    private val dedicated = track.copy(remoteStreamUrl = url, platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated"))
    private fun focus(code: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED) =
        SharedAudioFocusManager({ PlaybackFocusRequest({ code }) {} }, false, {}, { false }, {})
    private fun primary(scene: Overlap, deck: Deck, focus: SharedAudioFocusManager = focus()) =
        PrimaryPlaybackController(scene.accounts, focus, { deck.player }, { deck.media }, {}, { false })
    private fun invalidation(scene: Overlap, deck: Deck, cache: ScopedPlaybackCache, owners: CrossfadeOwners? = null) =
        PlaybackInvalidation(cache, primary(scene, deck), scene.fade, { owners },
            { owners?.isCurrent(scene.accounts) == true }, { fail("Unrelated fusion cancelled") }, { fail("Fusion forgotten") })

    @Test fun togglesRebindsAndExpiryInvalidateQqOnlyAndPreserveFusion() = runBlocking {
        val off = QqDedicatedPlaybackPolicyKey.from(false, null)
        val active = QqDedicatedPlaybackPolicyKey(true, "1", "A", 1, true)
        val expired = QqDedicatedPlaybackPolicyKey.from(true, null)
        val changes = mutableListOf<Set<MusicSource>>()
        flowOf(off, active, active, active.copy(userId = "2"), active.copy(cookieFingerprint = "B"),
            active.copy(vipType = 2), expired, active, off).collectQqPlaybackChanges { changes += affected }
        assertEquals(List(7) { affected }, changes)
        for (now in listOf(MusicSource.LOCAL, MusicSource.NETEASE, MusicSource.QISHUI, MusicSource.BODIAN, MusicSource.KUGOU)) {
            val scene = Overlap(this)
            val deck = scene.outgoing
            val cache = ScopedPlaybackCache(scene.accounts)
            val current = track.copy(source = now)
            val currentMedia = primary(scene, deck).identity(current, 1)
            deck.media = currentMedia
            val owners = CrossfadeOwners(scene.accounts.owner(track.copy(source = MusicSource.LOCAL)),
                scene.accounts.owner(track.copy(source = MusicSource.NETEASE)))
            val invalidation = invalidation(scene, deck, cache, owners)
            val rows = mutableListOf(current, dedicated, track.copy(remoteStreamUrl = url))
            cache.prewarmedOnlineUrls["current"] = PrewarmedOnlineUrl(current, currentMedia.owner, null, 1)
            cache.prewarmedOnlineUrls["old"] = PrewarmedOnlineUrl(dedicated, scene.accounts.owner(track), null, 1)
            val transfer = Job()
            cache.transfer = source to transfer
            changes.forEach { sources ->
                invalidation.invalidateStreams(sources) {
                    invalidatePrivatePlaybackRows(rows, sources, -1) {}
                }
            }
            assertTrue(transfer.isCancelled)
            assertEquals(setOf("current"), cache.prewarmedOnlineUrls.keys)
            assertSame(currentMedia, deck.media)
            assertTrue(deck.playing)
            assertTrue(owners.isCurrent(scene.accounts))
            assertSame(current, rows[0])
            assertTrue(rows.drop(1).all { it.remoteStreamUrl == null && it.qishuiPlayback == null && !it.usesDedicatedPlaybackAccount })
        }
    }

    @Test fun changingPrimaryOnlyRetiresToolsWhileDedicatedPlaybackIsActive() = runBlocking {
        val scene = Overlap(this)
        val deck = scene.outgoing
        val cache = ScopedPlaybackCache(scene.accounts)
        val media = primary(scene, deck).identity(dedicated, 1)
        deck.media = media
        val invalidation = invalidation(scene, deck, cache)
        assertTrue(cache.publish(media.owner, 0, null, true, "old"))
        invalidation.primaryQqChanged(true) { fail("Dedicated playback interrupted") }
        assertNull(cache.authority(dedicated, null))
        assertSame(media, deck.media)
        assertTrue(deck.playing)
        assertTrue(scene.accounts.isCurrent(media.owner))
        invalidation.primaryQqChanged(false) { invalidation.invalidateStreams(affected) }
        assertNull(deck.media)
        assertEquals(1, deck.stopCalls)
    }

    @Test fun pausedAndDelayedFocusHaveNoReplacementStart() = runBlocking {
        for (delayed in listOf(false, true)) {
            val scene = Overlap(this)
            val deck = scene.outgoing
            val focus = focus(if (delayed) AudioManager.AUDIOFOCUS_REQUEST_DELAYED else AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            val primary = primary(scene, deck, focus)
            deck.media = primary.identity(dedicated, 1)
            deck.playing = false
            if (delayed) {
                primary.advance(PlaybackStart(focus))
                assertFalse(focus.acquireFocus())
                assertTrue(focus.isDelayedFocusPending)
            }
            val start = primary.replacementStart(deck.playing)
            assertNull(start)
            primary.invalidate(affected, null)
            val request = primary.advance(start)
            assertFalse(primary.startPending(request) { fail("Unexpected resume"); true })
            assertFalse(deck.playing)
        }
    }

    @Test fun scopedCacheRequiresMatchingProvenanceAndFreshCredentials() = runBlocking {
        val accounts = PlaybackAuthorities()
        val cache = ScopedPlaybackCache(accounts)
        val owner = accounts.owner(track)
        val tagged = dedicated
        assertTrue(tagged.usesDedicatedPlaybackAccount)
        val main = track.copy(remoteStreamUrl = url)
        for ((resolved, other) in listOf(tagged to main, main to tagged)) {
            val warm = PrewarmedOnlineUrl(resolved, owner, null, 1L)
            assertTrue(warm.matches(resolved, accounts, null, 2L))
            assertFalse(warm.matches(other, accounts, null, 2L))
        }
        fun fingerprint(dedicated: Boolean, cookie: String) = qqAudioFingerprint(dedicated, "42", cookie, true, 1)
        val proof = fingerprint(true, "a")
        assertNotEquals(proof, fingerprint(false, "a"))
        assertNotEquals(proof, fingerprint(true, "b"))
        assertTrue(cache.publish(owner, 0, null, true, proof))
        assertEquals(proof, cache.authority(tagged, null))
        assertNull(cache.authority(track.copy(remoteStreamUrl = url), null))
        cache.invalidate(affected)
        assertFalse(cache.publish(owner, 0, null, true, proof))
        assertTrue(cache.publish(owner, 1, null, false, "main"))
        assertNull(cache.authority(tagged, null))
        assertEquals("main", cache.authority(track, null))
    }

}
