package com.songguomusic.app.player

import android.media.AudioManager
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.QishuiPlaybackSession
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.*
import com.songguomusic.app.data.remote.RemoteMusicRepository.PlaybackResolution
import com.songguomusic.app.player.PlaybackAudioFadeControllerTest.Deck
import com.songguomusic.app.player.PlaybackAudioFadeControllerTest.Overlap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class QishuiDedicatedPlaybackStateMachineTest {
    private val source = MusicSource.QISHUI
    private val affected = setOf(source)
    private val url = "https://fixture.douyinvod.com/sample.m4a"
    private val track = Song(82001, "song", "artist", "", 0, 198000, null, 0, 1, source, "82001")
    private val dedicated = track.copy(remoteStreamUrl = url, platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated"))
    private fun protectedTrack() = dedicated.copy(qishuiPlayback = requireNotNull(QishuiPlaybackSession.forResponse(
        track, url, "000102030405060708090a0b0c0d0e0f", "mL8T+FqxEf1fsBDgaZkS5WyZEeVtnxfmRakK50SrCOBDpgAAAAA=",
        System.currentTimeMillis() + 60_000L)))
    private fun focus(code: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED) =
        SharedAudioFocusManager({ PlaybackFocusRequest({ code }) {} }, false, {}, { false }, {})
    private fun primary(scene: Overlap, deck: Deck, focus: SharedAudioFocusManager = focus()) =
        PrimaryPlaybackController(scene.accounts, focus, { deck.player }, { deck.media }, {}, { false })
    private fun invalidation(scene: Overlap, deck: Deck, cache: ScopedPlaybackCache, owners: CrossfadeOwners? = null) =
        PlaybackInvalidation(cache, primary(scene, deck), scene.fade, { owners },
            { owners?.isCurrent(scene.accounts) == true }, { fail("Unrelated fusion cancelled") }, { fail("Fusion forgotten") })

    @Test fun togglesRebindsAndExpiryInvalidateQishuiOnlyAndPreserveFusion() = runBlocking {
        val off = QishuiDedicatedPlaybackPolicyKey.from(false, null)
        val active = QishuiDedicatedPlaybackPolicyKey(true, "1", "A", 1, true, 123)
        val expired = QishuiDedicatedPlaybackPolicyKey.from(true, null)
        val changes = mutableListOf<Set<MusicSource>>()
        flowOf(off, active, active, active.copy(userId = "2"), active.copy(cookieFingerprint = "B"),
            active.copy(vipType = 2), expired, active, off).collectQishuiPlaybackChanges { changes += it }
        assertEquals(List(7) { affected }, changes)
        for (now in listOf(MusicSource.LOCAL, MusicSource.NETEASE, MusicSource.QQ, MusicSource.BODIAN, MusicSource.KUGOU)) {
            val scene = Overlap(this)
            val deck = scene.outgoing
            val cache = ScopedPlaybackCache(scene.accounts)
            val current = track.copy(source = now)
            val currentMedia = primary(scene, deck).identity(current, 1)
            deck.media = currentMedia
            val owners = CrossfadeOwners(scene.accounts.owner(track.copy(source = MusicSource.LOCAL)),
                scene.accounts.owner(track.copy(source = MusicSource.NETEASE)))
            val invalidation = invalidation(scene, deck, cache, owners)
            val rows = mutableListOf(current, protectedTrack(), dedicated, protectedTrack())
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
        val media = primary(scene, deck).identity(protectedTrack(), 1)
        deck.media = media
        val invalidation = invalidation(scene, deck, cache)
        assertTrue(cache.publish(media.owner, 0, null, true, "old"))
        invalidation.primaryQishuiChanged(true) { fail("Dedicated playback interrupted") }
        assertNull(cache.authority(dedicated, null))
        assertSame(media, deck.media)
        assertTrue(deck.playing)
        assertTrue(scene.accounts.isCurrent(media.owner))
        invalidation.primaryQishuiChanged(false) { invalidation.invalidateStreams(it) }
        assertNull(deck.media)
        assertEquals(1, deck.stopCalls)
    }

    @Test fun protectedPrimaryPrearmedAndOutgoingDecksAreRetiredSynchronously() = runBlocking {
        val song = protectedTrack()
        assertFalse(song.canPrefetchNeighborAudio())
        val scene = Overlap(this)
        val deck = scene.outgoing
        deck.media = primary(scene, deck).identity(song, 1)
        val owner = scene.accounts.owner(song)
        val owners = CrossfadeOwners(owner, owner)
        scene.fade.prepareIncomingDeck("prearmed", owners, {}) { scene.incoming }
        assertTrue(scene.fade.isIncomingPreparedFor("prearmed"))
        invalidation(scene, deck, ScopedPlaybackCache(scene.accounts)).invalidateStreams(affected)
        assertFalse(scene.accounts.isCurrent(owner))
        assertNull(deck.media)
        assertEquals(1, deck.stopCalls)
        assertTrue(scene.incoming.released)
        val fading = Overlap(this)
        val next = track.copy(source = MusicSource.NETEASE)
        fading.incoming.media = primary(fading, fading.incoming).identity(next, 2)
        fading.startAt(200L, CrossfadeOwners(fading.accounts.owner(song), fading.accounts.owner(next)))
        invalidation(fading, fading.incoming, ScopedPlaybackCache(fading.accounts)).invalidateStreams(affected)
        assertTrue(fading.outgoing.released)
        assertTrue(fading.incoming.playing)
        assertNotNull(fading.incoming.media)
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
        val tagged = PlaybackResolution(track.copy(remoteStreamUrl = url)).dedicatedQishuiResult { fail() }.song!!
        assertTrue(tagged.usesDedicatedPlaybackAccount)
        val main = track.copy(remoteStreamUrl = url)
        for ((resolved, other) in listOf(tagged to main, main to tagged)) {
            val warm = PrewarmedOnlineUrl(resolved, owner, null, 1L)
            assertTrue(warm.matches(resolved, accounts, null, 2L))
            assertFalse(warm.matches(other, accounts, null, 2L))
        }
        fun fingerprint(dedicated: Boolean, cookie: String) = qishuiAudioFingerprint(dedicated, "42", cookie, true, 1, 123, "g")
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

    @Test fun neighborAuthorizationIsRecheckedEvenWhenLoginRacesAnAnonymousRead() = runBlocking {
        assertTrue(effectiveQishuiLoginActive(false, true))
        assertTrue(effectiveQishuiLoginActive(true, false))
        assertFalse(effectiveQishuiLoginActive(false, false))
        val requests = PlaybackRequestCoordinator<Boolean, String>()
        var loggedIn = false
        var reads = 0
        val result = requests.executeCurrent({ loggedIn }, { it }, {
            assertFalse(it)
            loggedIn = true
            reads++
            "stale"
        }, { "denied" }, allowed = { !it })
        assertEquals("denied", result)
        assertEquals(1, reads)
    }

    @Test fun onlyTrack401WithCredentialExpiresAndRetriesUnderTheNewAuthorityOnce() = runBlocking {
        val requests = PlaybackRequestCoordinator<String, PlaybackResolution>()
        val seen = mutableListOf<String?>()
        var code = 401
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request.header("Cookie")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message("fixture").body("{}".toResponseBody()).build()
        }.build()
        suspend fun resolve(cookie: String?) = QishuiSongProvider.resolve(client, Json, track, PlaybackQuality.HIGH, cookie)
        try {
            for (fallback in listOf("sessionid=main", null)) {
                var active = true
                var expirations = 0
                seen.clear()
                val result = requests.executeCurrent({ active }, { it.toString() }, { dedicated ->
                    if (dedicated) resolve("sessionid=dedicated").dedicatedQishuiResult {
                        active = false
                        expirations++
                    } else resolve(fallback)
                }, { error("unstable") })
                assertEquals(listOf("sessionid=dedicated", fallback), seen)
                assertEquals(1, expirations)
                assertEquals(fallback != null, result.sessionExpired)
            }
            for (status in listOf(403, 429, 500, 503)) {
                code = status
                assertFalse(resolve("sessionid=test").dedicatedQishuiResult { fail() }.sessionExpired)
            }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
