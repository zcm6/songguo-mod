package com.songguomusic.app.data.model

import com.songguomusic.app.ui.components.launchOfficialTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfficialTrackLinksTest {
    private val song = Song(42, "曲目", "歌手", "专辑", 37, 0, null, 0, 0,
        source = MusicSource.QQ, remoteId = "0039MnYb0qxYhV",
        remoteStreamUrl = "https://example.invalid/audio", externalPlaybackUri = "https://example.invalid/home",
        platformData = mapOf("media_mid" to "fileOnly", "share_link" to "https://example.invalid/another"))
    private val qqUrl = "https://y.qq.com/n/ryqq/songDetail/0039MnYb0qxYhV"
    private val trackId = "7358421987654321001"
    private val qishui = song.copy(source = MusicSource.QISHUI, remoteId = trackId)

    @Test fun qqUsesOnlyAnUnambiguousRecordingMid() {
        val mid = requireNotNull(song.remoteId)
        assertEquals(qqUrl, song.officialTrackUrl())
        assertEquals(qqUrl, song.copy(remoteId = "42", platformData = mapOf("songid" to "42", "songmid" to mid)).officialTrackUrl())
        assertNull(song.copy(platformData = mapOf("songmid" to "AnotherMid")).officialTrackUrl())
        assertNull(song.copy(remoteId = "42", platformData = mapOf("songid" to "43", "songmid" to mid)).officialTrackUrl())
        for (invalid in listOf(null, "", "42", "0", "UNDEFINED", "Null", "true", "false", "中12", "a/b", "a?b=1", "a".repeat(65))) {
            assertNull("QQ MID $invalid", song.copy(remoteId = invalid).officialTrackUrl())
        }
        assertNull(song.copy(remoteId = null, platformData = mapOf("album_mid" to "AlbumAbc", "media_mid" to "FileAbc")).officialTrackUrl())
    }

    @Test fun qishuiCatalogKeepsExactNativeRecordingIdsForInAppActions() {
        assertTrue(isQishuiCatalogId(trackId))
        assertTrue(isQishuiCatalogId("0".repeat(31) + "9"))
        for (invalid in listOf("", "0", "0000", "1".repeat(33), "+42", " 42", "42\n", "４２", "٤٢", "123&other=1", "123/45")) {
            assertFalse("Qishui ID $invalid", isQishuiCatalogId(invalid))
        }
    }

    @Test fun otherSourcesCannotAcquireARecordingPageFromTheirNameIdOrStoredUrls() {
        for (source in MusicSource.entries.filter { it != MusicSource.QQ }) {
            assertNull(song.copy(source = source, pluginId = "qq", externalPlaybackUri = qqUrl).officialTrackUrl())
        }
    }

    @Test fun qqExternalMenuOpensItsOfficialApplicationOnceWhenAvailable() {
        val attempts = mutableListOf<Pair<String, String?>>()
        assertTrue(launchOfficialTrack(song) { url, app -> attempts.add(url to app) })
        assertEquals(listOf(qqUrl to "com.tencent.qqmusic"), attempts)
    }

    @Test fun qishuiHasNoOpenOrCopyMenuAndNeverLaunchesAnExternalHandler() {
        assertNull(qishui.officialTrackUrl())
        assertNull(qishui.copy(platformData = mapOf("track_id" to trackId, "share_link" to qqUrl)).officialTrackUrl())
        assertFalse(launchOfficialTrack(qishui) { _, _ -> error("汽水歌曲应停留在松果内") })
    }

    @Test fun browserFallbackReceivesTheSameRecordingAndReportsWhenBothHandlersFail() {
        for (browserAvailable in listOf(true, false)) {
            val attempts = mutableListOf<Pair<String, String?>>()
            val opened = launchOfficialTrack(song) { url, app ->
                attempts.add(url to app)
                app == null && browserAvailable
            }
            assertEquals(browserAvailable, opened)
            assertEquals(listOf(qqUrl to "com.tencent.qqmusic", qqUrl to null), attempts)
        }
    }

    @Test fun missingIdentityDoesNotInvokeAnyHandler() {
        for (track in listOf(song.copy(remoteId = null), qishui.copy(remoteId = "broken"), song.copy(source = MusicSource.LOCAL))) {
            assertFalse(launchOfficialTrack(track) { _, _ -> error("unexpected external launch") })
        }
    }
}
