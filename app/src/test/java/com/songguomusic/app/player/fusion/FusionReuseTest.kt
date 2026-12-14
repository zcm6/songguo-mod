package com.songguomusic.app.player.fusion

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.remote.PRIVATE_PLAYBACK_MARKER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionReuseTest {
    private val a = Song(
        id = 11L, title = "", artist = "", album = "", albumId = 0L,
        durationMs = 190_000L, path = null, dateAddedSec = 0L, track = 1,
        source = MusicSource.NETEASE, remoteId = "31",
        remoteStreamUrl = "https://m7.music.126.net/a.flac?v=1",
    ).withPlaybackQuality(PlaybackQuality.LOSSLESS, PlaybackQuality.LOSSLESS)
    private val b = a.copy(id = 12L, remoteId = "32", remoteStreamUrl = "https://m7.music.126.net/b.flac")
    private val cache = FusionReuse()
    private val durationUs = 190_000_000L
    private fun bridge(samples: Int = 96) = FusionOffer(
        FusionTimeline(1_000_000, 17_000_000, 8_000_000, 16_000_000, 120.0, 120.0),
        FloatArray(samples),
    )

    @Test fun fingerprintBindsOrderedServiceIdsRenditionsStreamUrlsAndDurations() {
        val key = checkNotNull(fusionReuseKey(a, b, durationUs))
        assertTrue(key.matches(Regex("[0-9a-f]{64}")))
        assertEquals(key, fusionReuseKey(a.copy(title = "different spelling"), b, durationUs))
        assertNotEquals(key, fusionReuseKey(b, a, durationUs))
        assertNotEquals(key, fusionReuseKey(a, b.copy(remoteId = "39"), durationUs))
        assertNotEquals(key, fusionReuseKey(a, b.copy(durationMs = 191_000L), durationUs))
        assertNotEquals(key, fusionReuseKey(a, b, durationUs + 1L))
        assertNotEquals(key, fusionReuseKey(a.copy(remoteStreamUrl = a.remoteStreamUrl + "2"), b, durationUs))
        assertNotEquals(key, fusionReuseKey(a, b.withPlaybackQuality(PlaybackQuality.HIGH, PlaybackQuality.HIGH), durationUs))
        assertNotEquals(key, fusionReuseKey(a.withPlaybackQuality(PlaybackQuality.HI_RES, PlaybackQuality.LOSSLESS), b, durationUs))
    }

    @Test fun dedicatedAndPrimaryStreamsCannotShareAnalysisEvenWithIdenticalUrls() {
        fun Song.dedicated() = copy(platformData = platformData + (PRIVATE_PLAYBACK_MARKER to "dedicated"))
        for (bound in listOf(false, true)) {
            val main = requireNotNull(fusionReuseKey(a, b, durationUs, bound))
            val dedicated = requireNotNull(fusionReuseKey(a.dedicated(), b.dedicated(), durationUs, bound))
            assertNotEquals(main, dedicated)
            cache.put(main, bridge(), 1L)
            assertNull(cache.get(dedicated, 2L))
        }
    }

    @Test fun accountBoundKeyAllowsOnlyCdnRotationAndRejectsChangedRenditions() {
        fun key(song: Song) = fusionReuseKey(song,b,durationUs,accountBound = true)
        val k = checkNotNull(key(a))
        assertEquals(k,key(a.copy(remoteStreamUrl = "https://m8.music.126.net/new/a.flac?v=2")))
        assertNotEquals(k,key(a.copy(remoteStreamUrl = "https://m8.music.126.net/new/remaster.flac")))
        assertNotEquals(k,key(a.copy(platformData=a.platformData + (PLAYBACK_QUALITY_BITRATE_KEY to "320000"))))
        assertNull(key(a.copy(isTrial = true)))
    }

    @Test fun fingerprintIsOrderIndependentForHeadersButProtectsFieldBoundaries() {
        val headers = mapOf("A" to "bc", "X" to "v")
        fun key(h: Map<String, String>) = fusionReuseKey(a, b.copy(remoteHeaders = h), durationUs)
        val expected = checkNotNull(key(headers))
        assertEquals(expected, key(mapOf("X" to "v", "A" to "bc")))
        assertNotEquals(expected, key(mapOf("Ab" to "c", "X" to "v")))
        assertNotEquals(expected, key(headers + ("X" to "w")))
        assertNull(key(headers + ("x" to "duplicate")))
    }

    @Test fun cannotLookupUnresolvedTrialOrPrivateStreamsOnEitherSide() {
        assertNull(fusionReuseKey(a, b, 0L))
        for (song in listOf(
            a.copy(remoteId = "invalid"),
            a.copy(remoteStreamUrl = null),
            a.copy(platformData = emptyMap()),
            a.copy(isTrial = true),
            a.copy(source = MusicSource.QQ),
            a.copy(remoteHeaders = mapOf("Authorization" to "")),
            a.copy(platformData = a.platformData + (PRIVATE_PLAYBACK_MARKER to "1")),
        )) {
            assertNull(fusionReuseKey(song, b, durationUs))
            assertNull(fusionReuseKey(b, song, durationUs))
        }
    }

    @Test fun hitsNeverExtendLifetimeAndDeclinedPlansExpireEarlier() {
        val offer = bridge()
        cache.put("mix", offer, 10L)
        cache.put("declined", null, 10L)
        assertNull(checkNotNull(cache.get("declined", 90_009L)).offer)
        assertNull(cache.get("declined", 90_010L))
        assertSame(offer, cache.get("mix", 600_009L)?.offer)
        assertNull(cache.get("mix", 600_010L))
        cache.put("outOfOrder", offer, 90L)
        assertNull(cache.get("outOfOrder", 89L))
    }

    @Test fun evictsByLastUseAlsoForNegativeResultsAndClearsOnAccountChange() {
        repeat(16) { cache.put(it.toString(), null, 100L) }
        assertNotNull(cache.get("0", 110L))
        cache.put("16", bridge(), 120L)
        assertNull(cache.get("1", 121L))
        assertNotNull(cache.get("0", 121L))
        assertNotNull(cache.get("16", 121L))
        cache.clear()
        assertNull(cache.get("0", 122L))
        assertNull(cache.get("16", 122L))
    }

    @Test fun respectsPcmBudgetReplacementsAndOversizedResults() {
        val one = bridge(1_100_000)
        val two = bridge(1_100_000)
        cache.put("one", one, 1L)
        cache.put("two", two, 2L)
        cache.put("one", one, 3L)
        assertSame(two, cache.get("two", 4L)?.offer)
        cache.put("three", bridge(1_100_000), 5L)
        assertNull(cache.get("one", 6L))
        assertSame(two, cache.get("two", 7L)?.offer)
        cache.put("three", bridge(3_200_000), 8L)
        assertNull(cache.get("three", 9L))
        assertSame(two, cache.get("two", 10L)?.offer)
    }
}
