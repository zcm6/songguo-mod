package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.util.artworkDisplayIdentity
import com.songguomusic.app.util.artworkMemoryMatchIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistWallAnimationAndMatchingTest {
    @Test fun refreshedQqRowsKeepSelectionAndScrollKeysWithTheSameOfficialTrack() {
        val original = Song(
            id = 42, title = "Track", artist = "Artist", album = "Album", albumId = 1, durationMs = 180_000,
            path = null, dateAddedSec = 0, track = 1, source = MusicSource.QQ, remoteId = "003TrackA",
            platformData = mapOf("songid" to "42", "fileid" to "first-file"),
        )
        val changedTitle = original.copy(title = "Updated title")
        val conflict = original.copy(platformData = original.platformData + ("songid" to "43"))
        val otherFile = original.copy(platformData = original.platformData + ("fileid" to "other-file"))
        assertEquals(original.stableKey, conflict.stableKey)

        val selection = PlaylistBatchSelection().apply { start(); toggle(0, original) }
        val refreshed = listOf(changedTitle, conflict)
        selection.retain(refreshed)
        assertEquals(listOf(changedTitle), selection.selectedSongs(refreshed))
        selection.retain(listOf(conflict, changedTitle))
        assertEquals(0, selection.selectedCount)

        val keys = songCollectionRowKeys(listOf(original, conflict, original, otherFile))
        assertEquals(4, keys.toSet().size)
        assertEquals(listOf(keys[3], keys[1], keys[0], keys[2]),
            songCollectionRowKeys(listOf(otherFile, conflict, changedTitle, changedTitle)))
    }

    @Test fun scrollingSearchResultsPreservesTheNormalHeaderPosition() {
        val browsing = PlaylistHeaderCollapseState().apply {
            title = "本地音乐"
            measureHero(64f)
            configure(wall = 180f, hero = 64f)
            setOffset(212f)
        }
        val searching = browsing.copyForSearch()
        assertEquals(browsing.title, searching.title)
        assertEquals(browsing.measuredHeroPx, searching.measuredHeroPx, 0f)
        assertEquals(212f, searching.offsetPx, 0f)
        assertEquals(-32f, searching.consume(-100f), 0f)
        assertEquals(1f, searching.titleProgress, 0f)
        assertEquals(244f, searching.consume(300f), 0f)
        assertEquals(0f, searching.offsetPx, 0f)
        assertEquals(212f, browsing.offsetPx, 0f)
        assertEquals(.5f, browsing.titleProgress, 0f)
    }

    @Test fun memoryMatchIdentityAlignsSizeBucketsAcrossPublicCdns() {
        val neteaseOriginal = "https://p2.music.126.net/abcDEF123==/10995116999.jpg"
        val neteaseThumb = "https://p4.music.126.net/abcDEF123==/10995116999.jpg?param=160y160"
        val neteaseWall = "https://p1.music.126.net/abcDEF123==/10995116999.jpg?param=300y300"
        assertEquals(artworkMemoryMatchIdentity(neteaseOriginal), artworkMemoryMatchIdentity(neteaseThumb))
        assertEquals(artworkMemoryMatchIdentity(neteaseOriginal), artworkMemoryMatchIdentity(neteaseWall))
        // Display identity retains explicit query parameters while normalizing shards.
        assertNotEquals(artworkDisplayIdentity(neteaseOriginal), artworkDisplayIdentity(neteaseThumb))

        val signed = "https://p1.music.126.net/abc.jpg?param=160y160&token=secret"
        assertEquals(signed, artworkMemoryMatchIdentity(signed))

        val qqSmall = "https://y.gtimg.cn/music/photo_new/T002R150x150M000001abc.jpg"
        val qqMedium = "https://y.gtimg.cn/music/photo_new/T002R300x300M000001abc.jpg"
        val qqLarge = "https://y.gtimg.cn/music/photo_new/T002R500x500M000001abc.jpg"
        assertEquals(artworkMemoryMatchIdentity(qqSmall), artworkMemoryMatchIdentity(qqMedium))
        assertEquals(artworkMemoryMatchIdentity(qqMedium), artworkMemoryMatchIdentity(qqLarge))

        val kugou240 = "https://imge.kugou.com/stdmusic/240/20250101/cover.jpg"
        val kugou480 = "https://imge.kugou.com/stdmusic/480/20250101/cover.jpg"
        assertEquals(artworkMemoryMatchIdentity(kugou240), artworkMemoryMatchIdentity(kugou480))
    }

    @Test fun coalesceGateWaitsForBatchWhenMultipleCoversPending() {
        assertFalse(isPlaylistWallCoalesceReady(artworkDataReady = false, distinctCandidateCount = 1, readyDistinctCount = 1, hasRearCandidates = false))
        assertFalse(isPlaylistWallCoalesceReady(artworkDataReady = true, distinctCandidateCount = 17, readyDistinctCount = 1, hasRearCandidates = true))
        assertTrue(isPlaylistWallCoalesceReady(artworkDataReady = true, distinctCandidateCount = 17, readyDistinctCount = 9, hasRearCandidates = true))
        assertTrue(isPlaylistWallCoalesceReady(artworkDataReady = true, distinctCandidateCount = 4, readyDistinctCount = 4, hasRearCandidates = true))
        assertTrue(isPlaylistWallCoalesceReady(artworkDataReady = true, distinctCandidateCount = 1, readyDistinctCount = 1, hasRearCandidates = false))
    }

    @Test fun singleHeroCandidateDoesNotReplicateAcross17SlotsBeforeSongsArrive() {
        val heroOnly = selectStablePlaylistWallSlots(listOf("hero"), setOf("hero"), "hero")
        assertEquals(listOf("hero"), heroOnly)

        val candidates = (0 until 17).map { "c$it" }
        val fullReady = selectStablePlaylistWallSlots(candidates, candidates.toSet(), "c0")
        assertEquals(candidates, fullReady)
    }

    @Test fun staggeredTileEntrancePhaseIsMonotonicAndOrdered() {
        assertEquals(0f, playlistWallTileEntrancePhase(0f, 0f), 1e-4f)
        assertEquals(1f, playlistWallTileEntrancePhase(1f, 0.28f), 1e-4f)
        assertEquals(0f, playlistWallTileEntrancePhase(0.10f, 0.16f), 1e-4f)
        val centerAtMid = playlistWallTileEntrancePhase(0.45f, 0f)
        val rearAtMid = playlistWallTileEntrancePhase(0.45f, rearTileEntranceDelay(3))
        val lowerAtMid = playlistWallTileEntrancePhase(0.45f, lowerTileEntranceDelay(1, 1))
        assertTrue(centerAtMid > rearAtMid)
        assertTrue(rearAtMid > lowerAtMid)
        assertTrue(lowerAtMid > 0f)
        // Upper-bottom and lower-top tile delays must overlap seamlessly with no seam pause.
        assertTrue(lowerTileEntranceDelay(0, 0) <= rearTileEntranceDelay(7))
    }

    @Test fun dailyCdRendererWhitelistAcceptsAllNativeCoverFormats() {
        val jsFile = java.io.File("src/main/assets/daily_cd/renderer.js")
            .takeIf { it.isFile }
            ?: java.io.File("app/src/main/assets/daily_cd/renderer.js")
        assertTrue("daily_cd/renderer.js should exist", jsFile.isFile)
        val source = jsFile.readText()
        val match = Regex("""/\^\\/daily_cd\\/cover\\/[^;]+/""").find(source)
        assertTrue("cover path regex should be present in renderer.js", match != null)
        val pattern = match!!.value.removePrefix("/").removeSuffix("/").replace("\\/", "/")
        val regex = Regex(pattern)
        assertTrue(regex.matches("/daily_cd/cover/1-2/abcdef0123456789.webp"))
        assertTrue(regex.matches("/daily_cd/cover/1-2/abcdef0123456789.jpg"))
        assertTrue(regex.matches("/daily_cd/cover/1-2/abcdef0123456789.png"))
        assertFalse(regex.matches("/daily_cd/cover/1-2/abcdef0123456789.svg"))
        assertFalse(regex.matches("/daily_cd/cover/1-2/../secret.webp"))
    }
}
