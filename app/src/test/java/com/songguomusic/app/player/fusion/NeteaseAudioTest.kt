package com.songguomusic.app.player.fusion

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.remote.PRIVATE_PLAYBACK_MARKER
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseAudioTest {
    private val playable = Song(
        id = 17, title = "", artist = "", album = "", albumId = 1,
        durationMs = 180_000, path = null, dateAddedSec = 0, track = 1,
        source = MusicSource.NETEASE, remoteStreamUrl = "https://m7.music.126.net/track.flac",
    ).withPlaybackQuality(PlaybackQuality.LOSSLESS, PlaybackQuality.LOSSLESS)

    @Test fun fullResolvedNeteaseStreamsOnly() {
        assertEquals(playable.remoteStreamUrl, neteaseFusionUrl(playable)?.toString())
        val dedicated = playable.copy(platformData = playable.platformData + (PRIVATE_PLAYBACK_MARKER to "dedicated"))
        assertEquals(playable.remoteStreamUrl, neteaseFusionUrl(dedicated)?.toString())
        assertNull(neteaseFusionUrl(dedicated.copy(isTrial = true)))
        assertNull(neteaseFusionUrl(playable.copy(source = MusicSource.QQ)))
        assertNull(neteaseFusionUrl(playable.copy(isTrial = true)))
        assertNull(neteaseFusionUrl(playable.copy(remoteStreamUrl = null)))
        assertNull(neteaseFusionUrl(playable.copy(platformData = emptyMap())))
        assertNull(neteaseFusionUrl(playable.copy(
            platformData = playable.platformData + (PRIVATE_PLAYBACK_MARKER to "1"),
        )))
        for (header in listOf("Cookie", "authorization", "Proxy-Authorization", "Host")) {
            assertNull(neteaseFusionUrl(playable.copy(remoteHeaders = mapOf(header to ""))))
        }
        assertNull(neteaseFusionUrl(playable.copy(durationMs = 0)))
        assertNull(neteaseFusionUrl(playable.copy(remoteStreamUrl = "http://m7.music.126.net/track.flac")))
        assertNull(neteaseFusionUrl(playable.copy(externalPlaybackUri = "https://example.invalid")))
        assertNull(neteaseFusionUrl(playable.copy(remoteStreamUrl = "https://m7.music.126.net/playlist.m3u8")))
    }

    @Test fun onlyAcceptExactRangesAndAnUnchangedTotal() {
        assertEquals(1024L, neteaseRangeTotal("bytes 0-255/1024", 0, 255, -1))
        assertEquals(1024L, neteaseRangeTotal(" BYTES  \t0-255/1024 ", 0, 255, -1))
        assertEquals(1024L, neteaseRangeTotal("bytes 900-1023/1024", 900, 1155, 1024))
        assertNull(neteaseRangeTotal(null, 0, 255, -1))
        assertNull(neteaseRangeTotal("bytes 128-255/1024", 0, 255, -1))
        assertNull(neteaseRangeTotal("bytes 0-244/1024", 0, 255, -1))
        assertNull(neteaseRangeTotal("bytes 0-255/1048", 0, 255, 1024))
        assertNull(neteaseRangeTotal("bytes 0-255/*", 0, 255, -1))
        assertEquals(536870912L, neteaseRangeTotal("bytes 0-255/536870912", 0, 255, -1))
        assertNull(neteaseRangeTotal("bytes 0-255/4294967296", 0, 255, -1))
    }

    @Test fun compactReusesOnlyEvictedPagesAndHitsDoNotCostNetworkRequests() {
        val pages = NeteasePageWindow(compact = true)
        assertEquals(512 * 1024, pages.pageBytes)
        var fetched = 0
        fun get(index: Long) = pages.page(index * pages.pageBytes) { _, reusable ->
            fetched++
            reusable ?: ByteArray(8)
        }
        val first = get(0)
        val second = get(1)
        assertSame(first, get(0))
        assertSame(second, get(2))
        assertSame(first, get(0))
        assertEquals(3, fetched)
        assertSame(second, get(1))
        assertEquals(4, fetched)
    }

    @Test fun bothProfilesCapRequestsIncludingRepeatedSeeks() {
        for (compact in listOf(false, true)) {
            val pages = NeteasePageWindow(compact)
            assertEquals((if (compact) 512 else 768) * 1024, pages.pageBytes)
            var allocations = 0
            fun get(index: Int) = pages.page((index % 4) * pages.pageBytes.toLong()) { _, reusable ->
                reusable ?: ByteArray(8).also { allocations++ }
            }
            repeat(32) { get(it) }
            assertEquals(if (compact) 2 else 3, allocations)
            assertSame(get(31), get(31))
            assertTrue(runCatching { get(32) }.exceptionOrNull() is IOException)
        }
    }
}
