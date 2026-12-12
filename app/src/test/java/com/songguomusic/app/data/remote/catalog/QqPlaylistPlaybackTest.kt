package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.platformIdentityKeys
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.ui.components.requiresVipBadge
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPlaylistPlaybackTest {
    private fun track(raw: String) = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement(raw).jsonObject))

    @Test fun playlistAndSearchKeepTheSameAudioFileAndDuration() {
        val playlist = track("""{"songid":42,"songmid":"003TrackABC","songname":"Song","strMediaMid":"002AudioXYZ","interval":0,"playtime":214,"pay":{"payplay":1}}""")
        val search = track("""{"id":42,"mid":"003TrackABC","name":"Song","file":{"media_mid":"002AudioXYZ"},"interval":214,"pay":{"pay_play":1}}""")
        assertEquals(search.stableKey, playlist.stableKey)
        assertEquals("002AudioXYZ", playlist.platformData["media_mid"])
        assertEquals(search.platformData["media_mid"], playlist.platformData["media_mid"])
        assertEquals(214_000L, playlist.durationMs)
        assertEquals(search.platformData["pay_play"], playlist.platformData["pay_play"])
    }

    @Test fun nestedTrackOverridesItsWrapperAndOnlyPlaybackChargesRaiseTheBadge() {
        val paid = track("""{"songInfo":{"track_info":{"id":42,"name":"Song","pay":{"pay_play":1,"pay_down":1}}}}""")
        val legacy = track("""{"Track":{"musicData":{"songid":42,"songname":"Song","payplay":"1"}}}""")
        val inherited = track("""{"songid":42,"pay":{"payplay":true},"data":{"id":42,"name":"Song"}}""")
        for (song in listOf(paid, legacy, inherited)) {
            assertTrue(song.qqHasPlaybackPayFlag())
            assertEquals("1", song.platformData["pay_play"])
        }
        val free = track("""{"pay_play":1,"songInfo":{"id":42,"name":"Song","pay":{"pay_play":0,"pay_down":1}}}""")
        assertFalse(free.qqHasPlaybackPayFlag())
        assertEquals("0", free.platformData["pay_play"])
        for (raw in listOf(
            """{"id":42,"name":"Song","pay":{"pay_down":1,"paydownload":1,"price_track":200}}""",
            """{"pay_play":1,"songid":43,"data":{"id":42,"name":"Song"}}""",
            """{"pay_play":1,"songmid":false,"data":{"id":42,"name":"Song"}}""",
            """{"pay_play":1,"data":{"id":43,"Track":{"id":42,"name":"Song"}}}""",
        )) {
            val song = track(raw)
            assertFalse(song.qqHasPlaybackPayFlag())
            assertNull(song.platformData["pay_play"])
        }
    }

    @Test fun oldPersistedFlagsRemainReadableWithoutPromotingDownloadOnlyRows() {
        val saved = track("""{"songid":42,"songname":"Saved"}""")
        fun withFields(vararg fields: Pair<String, String>) = saved.copy(platformData = mapOf(*fields))
        assertTrue(withFields("payplay" to "1").requiresVipBadge())
        assertFalse(withFields("pay_play" to "0", "payplay" to "1").requiresVipBadge())
        assertFalse(withFields("pay_down" to "1", "paydownload" to "1").requiresVipBadge())
        assertFalse(withFields("payplay" to "1").copy(source = MusicSource.LOCAL).qqHasPlaybackPayFlag())
    }

    @Test fun missingFileIsKeptDistinctFromTheSongMid() {
        val playlist = track("""{"songid":42,"songmid":"003TrackABC","songname":"Song","file":{"media_mid":"0"}}""")
        assertNull(playlist.platformData["media_mid"])
        val malformed = track("""{"id":42,"mid":"003TrackABC","name":"Song","album":{"mid":true},"diskid":"001AlbumABC","file":{"media_mid":false}}""")
        assertEquals("001AlbumABC", malformed.catalogAlbum?.id)
        assertNull(malformed.qqFileMid)
    }

    private val numericQueueRow = Song(
        id = 9_001L, title = "Song", artist = "Saved artist", album = "Saved album", albumId = 71L,
        durationMs = 0L, path = null, dateAddedSec = 123L, track = 3, source = MusicSource.QQ,
        remoteId = "42", remoteArtworkUrl = "https://example.invalid/cover", isTrial = true,
        platformData = mapOf("songmid" to "42", "album_mid" to "001SavedAlbum"),
    )
    private val legacyFileRow = numericQueueRow.copy(
        remoteId = "003TrackABC", durationMs = 180_000L,
        platformData = mapOf("songid" to "42", "songmid" to "003TrackABC", "media_mid" to "003TrackABC", "songtype" to "1"),
    )
    private val requests = mutableListOf<JsonObject>()

    private fun detailProvider(trackInfo: String): QqCatalogProvider {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            requests += Json.parseToJsonElement(buffer.readUtf8()).jsonObject.getValue("req").jsonObject
            val body = """{"code":0,"req":{"code":0,"data":{"track_info":$trackInfo}}}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return QqCatalogProvider(CatalogHttp(client, Json))
    }

    private fun assertDetailRequests(vararg params: String) {
        val expected = params.map { param ->
            Json.parseToJsonElement("""{"module":"music.pf_song_detail_svr","method":"get_song_detail_yqq","param":$param}""")
        }
        assertEquals(expected, requests)
    }

    @Test fun legacyFileMidCopiedFromSongMidTriggersLookupByOriginalMid() = runBlocking {
        val provider = detailProvider("""{"id":42,"mid":"003TrackABC","name":"Song","file":{"media_mid":"002AudioXYZ"},"interval":214}""")
        val result = provider.playbackMetadata(legacyFileRow)
        assertDetailRequests("""{"song_mid":"003TrackABC","song_type":1}""")
        assertEquals("002AudioXYZ", result.qqFileMid)
        assertEquals(214_000L, result.durationMs)
    }

    @Test fun numericLookupKeepsTheOriginalQueueRowAndAddsPlaybackFields() = runBlocking {
        val provider = detailProvider("""{"id":42,"mid":"003TrackABC","name":"Updated title","file":{"media_mid":"002AudioXYZ"},"interval":214}""")
        val result = provider.playbackMetadata(numericQueueRow)
        assertDetailRequests("""{"song_id":42,"song_type":0}""")
        assertEquals(numericQueueRow.stableKey, result.stableKey)
        assertEquals(numericQueueRow, result.copy(durationMs = numericQueueRow.durationMs, platformData = numericQueueRow.platformData))
        assertEquals("001SavedAlbum", result.platformData["album_mid"])
        assertEquals("003TrackABC", result.qqTrackMid)
        assertEquals(setOf(numericQueueRow.stableKey, "QQ:003TrackABC"), result.platformIdentityKeys())
        assertEquals("002AudioXYZ", result.qqFileMid)
        assertEquals(214_000L, result.durationMs)
    }

    @Test fun sameTitleAndNumericIdCannotSubstituteAnotherSongMid() {
        val provider = detailProvider("""{"id":42,"mid":"004OtherMID","name":"Song","file":{"media_mid":"002OtherFile"},"interval":214}""")
        assertThrows(CatalogLoadException::class.java) { runBlocking { provider.playbackMetadata(legacyFileRow) } }
        assertDetailRequests("""{"song_mid":"003TrackABC","song_type":1}""")
    }

    @Test fun conflictingNumericIdIsRejectedForBothLookupForms() {
        val provider = detailProvider("""{"id":43,"mid":"003TrackABC","name":"Song","file":{"media_mid":"002OtherFile"},"interval":214}""")
        for (row in listOf(numericQueueRow, legacyFileRow)) {
            assertThrows(CatalogLoadException::class.java) { runBlocking { provider.playbackMetadata(row) } }
        }
        assertDetailRequests("""{"song_id":42,"song_type":0}""", """{"song_mid":"003TrackABC","song_type":1}""")
    }

    @Test fun onlyTrackFieldsCreateAliasesAndNumericMidsStayNumeric() {
        val row = track("""{"songmid":"00042","name":"Song","diskid":"001AlbumABC","file":{"media_mid":"002FileABC"}}""")
        assertEquals(QqSongIdentifiers("42", null), row.qqSongIdentifiers())
        assertEquals(setOf("QQ:42"), row.platformIdentityKeys())
        assertEquals("001AlbumABC", row.catalogAlbum?.id)
        assertEquals("002FileABC", row.qqFileMid)
        val onlyAlbumAndFile = """{"name":"Song","diskid":"001AlbumABC","album":{"mid":"001AlbumABC"},"file":{"media_mid":"002FileABC"}}"""
        assertNull(parseQqCatalogSong(Json.parseToJsonElement(onlyAlbumAndFile).jsonObject))

        val midOnly = track("""{"songid":"id-42","song_mid":"003TrackABC","name":"Song"}""")
        assertEquals(QqSongIdentifiers(null, "003TrackABC"), midOnly.qqSongIdentifiers())
        val localKeyOnly = numericQueueRow.copy(id = 42L, remoteId = null, platformData = mapOf(
            "diskid" to "003TrackABC", "media_mid" to "003TrackABC", "album_mid" to "003TrackABC"))
        assertEquals(setOf("QQ:42"), localKeyOnly.platformIdentityKeys())
        assertEquals(QqSongIdentifiers(null, null), localKeyOnly.qqSongIdentifiers())
        assertFalse(localKeyOnly.matchesPlatformTrack(row))
        assertFalse(row.matchesPlatformTrack(localKeyOnly))
    }

    @Test fun contradictoryExplicitTrackFieldsDoNotPublishAnAlias() {
        for (raw in listOf(
            """{"songid":42,"id":43,"mid":"003TrackABC","name":"Song"}""",
            """{"id":42,"songmid":"003TrackABC","mid":"004TrackXYZ","name":"Song"}""",
            """{"songmid":true,"name":"Malformed row"}""",
        )) assertNull(parseQqCatalogSong(Json.parseToJsonElement(raw).jsonObject))
        val conflict = numericQueueRow.copy(platformData = mapOf("songid" to "43", "songmid" to "003TrackABC"))
        assertEquals(QqSongIdentifiers(null, null), conflict.qqSongIdentifiers())
        assertEquals(setOf(conflict.stableKey), conflict.platformIdentityKeys())
        assertFalse(conflict.matchesPlatformTrack(numericQueueRow))
        val foreign = numericQueueRow.copy(source = MusicSource.NETEASE)
        assertEquals(QqSongIdentifiers(null, null), foreign.qqSongIdentifiers())
        assertEquals(setOf(foreign.stableKey), foreign.platformIdentityKeys())
        assertFalse(numericQueueRow.matchesPlatformTrack(foreign))
    }

    @Test fun writeIdentifiersUseTheVerifiedDetailEvenWhenPlaybackFieldsAreComplete() = runBlocking {
        val provider = detailProvider("""{"id":42,"mid":"003TrackABC","name":"Detail"}""")
        val midOnly = track("""{"mid":"003TrackABC","name":"Song","interval":214,"file":{"media_mid":"002AudioXYZ"}}""")
        val expected = QqSongIdentifiers("42", "003TrackABC")
        assertEquals(expected, provider.resolveSongIdentifiers(midOnly))
        assertEquals(expected, provider.resolveSongIdentifiers(numericQueueRow))
        assertEquals(expected, provider.resolveSongIdentifiers(legacyFileRow))
        assertDetailRequests("""{"song_mid":"003TrackABC","song_type":0}""", """{"song_id":42,"song_type":0}""")
    }

    @Test fun writeLookupRejectsMismatchedTrackAndSkipsRowsWithoutRemoteEvidence() {
        val provider = detailProvider("""{"id":43,"mid":"003TrackABC","name":"Song"}""")
        val synthetic = numericQueueRow.copy(id = 43L, remoteId = null, platformData = emptyMap())
        for (row in listOf(numericQueueRow, synthetic, legacyFileRow.copy(source = MusicSource.KUGOU))) {
            assertThrows(CatalogLoadException::class.java) { runBlocking { provider.resolveSongIdentifiers(row) } }
        }
        assertDetailRequests("""{"song_id":42,"song_type":0}""")
    }

    @Test fun detailMustEchoTheExactFieldUsedForTheRead() {
        val provider = detailProvider("""{"id":42,"name":"Same number but no echoed MID"}""")
        assertThrows(CatalogLoadException::class.java) { runBlocking { provider.playbackMetadata(legacyFileRow) } }
        val numeric = detailProvider("""{"mid":"003TrackABC","name":"MID without the queried number"}""")
        assertThrows(CatalogLoadException::class.java) { runBlocking { numeric.resolveSongIdentifiers(numericQueueRow) } }
        assertDetailRequests("""{"song_mid":"003TrackABC","song_type":1}""", """{"song_id":42,"song_type":0}""")
    }

    @Test fun completeRowsIncludingExplicitlyEqualMidsSkipDetailRequests() = runBlocking {
        val provider = detailProvider("{}")
        for ((fileMid, price) in listOf("002AudioXYZ" to 1, "003TrackABC" to 0)) {
            val row = track("""{"id":42,"mid":"003TrackABC","name":"Song","file":{"media_mid":"$fileMid"},"interval":214,"pay":{"pay_play":$price}}""")
            val result = provider.playbackMetadata(row)
            assertEquals(row, result)
            assertEquals(fileMid, result.qqFileMid)
        }
        assertDetailRequests()
    }

    @Test fun completePlaylistRowUsesThePlaybackTypeOfTheSameRecording() = runBlocking {
        val row = track("""{"id":42,"mid":"003TrackABC","name":"测试曲目","songtype":13,
            "file":{"media_mid":"002AudioXYZ"},"interval":265,"pay":{"pay_play":0}}""")
        val provider = detailProvider("""{"id":42,"mid":"003TrackABC","name":"详情","type":0,
            "file":{"media_mid":"002AudioXYZ"},"interval":265,"pay":{"pay_play":0}}""")
        val resolved = provider.playbackMetadata(row)
        assertEquals(row.copy(platformData = row.platformData + ("songtype" to "0")), resolved)
        assertEquals(resolved, provider.playbackMetadata(resolved))
        assertDetailRequests("""{"song_mid":"003TrackABC","song_type":13}""")
    }

    @Test fun directoryTypeIsReplacedOnlyWhenTheDetailConfirmsTheRecordingAndType() = runBlocking {
        val row = track("""{"id":42,"mid":"003TrackABC","name":"Song","songtype":13,
            "file":{"media_mid":"002AudioXYZ"},"interval":214,"pay":{"pay_play":0}}""")
        fun info(id: Int, mid: String, type: Int?) =
            """{"id":$id,"mid":"$mid","name":"Detail","type":$type,"file":{"media_mid":"002AudioXYZ"}}"""
        val special = detailProvider(info(42, "003TrackABC", 5)).playbackMetadata(row)
        assertEquals(row.copy(platformData = row.platformData + ("songtype" to "5")), special)
        for (detail in listOf(info(42, "003TrackABC", 13), info(42, "003TrackABC", null),
                info(43, "003TrackABC", 0), info(42, "004OtherMID", 0))) {
            assertEquals(row, detailProvider(detail).playbackMetadata(row))
        }
    }

    @Test fun missingPriceOnPlayableRowUsesMatchingDetailWithoutReplacingItsFile() = runBlocking {
        val row = track("""{"mid":"003TrackABC","name":"Song","file":{"media_mid":"003TrackABC"},"interval":214}""")
        val provider = detailProvider("""{"id":42,"mid":"003TrackABC","name":"Updated","file":{"media_mid":"003OtherFile"},"interval":180,"pay":{"pay_play":1}}""")
        val result = provider.playbackMetadata(row)
        assertEquals(row.copy(platformData = row.platformData + mapOf("songid" to "42", "pay_play" to "1")), result)
        assertEquals(row.qqFileMid, result.qqFileMid)
        assertDetailRequests("""{"song_mid":"003TrackABC","song_type":0}""")
    }

    @Test fun inconclusivePriceLookupLeavesThePlayableRecordingIntact() = runBlocking {
        val row = track("""{"id":42,"mid":"003TrackABC","name":"Song","file":{"media_mid":"002AudioXYZ"},"interval":214}""")
        for (detail in listOf("{}", """{"id":43,"mid":"003TrackABC","name":"Other","pay":{"pay_play":1}}""",
                """{"id":42,"mid":"003TrackABC","name":"Song","pay":{"pay_down":1}}""")) {
            assertEquals(row, detailProvider(detail).playbackMetadata(row))
        }
        val lookup = """{"song_mid":"003TrackABC","song_type":0}"""
        assertDetailRequests(lookup, lookup, lookup)
    }
}
