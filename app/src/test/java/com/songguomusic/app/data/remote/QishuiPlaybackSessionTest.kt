package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.QishuiPlaybackSession
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import com.songguomusic.app.player.PlaybackHttpRequest
import com.songguomusic.app.visual.emily.emilyAllowsFileAnalysis
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiPlaybackSessionTest {
    // Entirely synthetic, generated locally from a repeating test pattern and a sequential ID.
    private val field = "mL8T+FqxEf1fsBDgaZkS5WyZEeVtnxfmRakK50SrCOBDpgAAAAA="
    private val kid = "000102030405060708090a0b0c0d0e0f"
    private val requestKid = "AAECAwQFBgcICQoLDA0ODw"
    private val url = "https://fixture.douyinvod.com/sample.m4a"
    private val song = Song(
        id = 82001L, title = "测试曲目", artist = "测试歌手", album = "", albumId = 0,
        durationMs = 198_000L, path = null, dateAddedSec = 0, track = 0,
        source = MusicSource.QISHUI, remoteId = "82001",
    )

    @Test fun protectedTracksNeverEnterTheOptionalWebAudioDecoder() {
        val session = requireNotNull(
            QishuiPlaybackSession.forResponse(song, url, kid, field, System.currentTimeMillis() + 60_000L),
        )
        val tagged = PlaybackHttpRequest(emptyMap(), session)
        val protectedSong = song.copy(qishuiPlayback = session)
        assertFalse(emilyAllowsFileAnalysis(song.stableKey, false, tagged, null))
        assertFalse(emilyAllowsFileAnalysis(song.stableKey, false, tagged, song))
        assertFalse(emilyAllowsFileAnalysis(song.stableKey, false, null, protectedSong))
        assertFalse(emilyAllowsFileAnalysis(song.stableKey, true, null, song))
    }

    @Test fun ordinaryTracksRemainEligibleAcrossSongAndTagChanges() {
        val session = requireNotNull(
            QishuiPlaybackSession.forResponse(song, url, kid, field, System.currentTimeMillis() + 60_000L),
        )
        assertTrue(emilyAllowsFileAnalysis(song.stableKey, false, PlaybackHttpRequest(emptyMap()), song))
        assertTrue(emilyAllowsFileAnalysis("LOCAL:9", false, null, song.copy(qishuiPlayback = session)))
        assertFalse(emilyAllowsFileAnalysis("", false, null, null))
    }

    @Test fun temporaryResponseRequiresTheSameSongUrlAndKeyId() {
        val session = requireNotNull(
            QishuiPlaybackSession.forResponse(song, url, kid, field, System.currentTimeMillis() + 60_000L),
        )
        assertTrue(session.matches(song.stableKey, url))
        assertFalse(session.matches("QQ:82001", url))
        assertFalse(session.matches(song.stableKey, null))
        assertNull(session.respond("QISHUI:82002", url, requestKid))
        assertNull(session.respond(song.stableKey, "$url?alternate=1", requestKid))
        assertNull(session.respond(song.stableKey, url, requestKid.reversed()))
        val response = requireNotNull(session.respond(song.stableKey, url, requestKid))
        try {
            assertTrue(response.isNotEmpty())
        } finally {
            response.fill(0)
        }
    }

    @Test fun expiredMalformedAndForeignGrantsAreRejected() {
        val now = System.currentTimeMillis()
        assertNull(QishuiPlaybackSession.forResponse(song, url, kid, field, now - 1))
        assertNull(QishuiPlaybackSession.forResponse(song, url, kid.drop(1), field, now + 60_000L))
        assertNull(QishuiPlaybackSession.forResponse(song, url, "0".repeat(32), field, now + 60_000L))
        assertNull(QishuiPlaybackSession.forResponse(song, url, kid, "x".repeat(52), now + 60_000L))
        assertNull(QishuiPlaybackSession.forResponse(song.copy(source = MusicSource.QQ), url, kid, field, now + 60_000L))
    }

    @Test fun accountReceiptWithReadyModelGrantsOnlyTheSelectedRecording() {
        val paths = mutableListOf<String>()
        val resolved = requireNotNull(resolve(fixture(), paths = paths))
        assertEquals(listOf("/luna/track"), paths)
        assertEquals(song.stableKey, resolved.stableKey)
        assertEquals(song.durationMs, resolved.durationMs)
        assertEquals(url, resolved.remoteStreamUrl)
        assertFalse(resolved.isTrial)
        assertTrue(requireNotNull(resolved.qishuiPlayback).matches(resolved.stableKey, resolved.remoteStreamUrl))
        assertFalse(resolved.remoteHeaders.keys.any { it.equals("Cookie", ignoreCase = true) })
    }

    @Test fun queueSerializationAndDiagnosticsDoNotContainTheGrant() {
        val resolved = requireNotNull(resolve(fixture()))
        val session = requireNotNull(resolved.qishuiPlayback)
        val snapshot = resolved.withoutResolvedPlaybackQuality()
        assertNull(snapshot.qishuiPlayback)
        assertNull(snapshot.remoteStreamUrl)
        val saved = Json.encodeToString(Song.serializer(), resolved)
        assertFalse("qishuiPlayback" in saved)
        for (value in listOf(saved, session.toString(), resolved.toString(), resolved.remoteHeaders.toString())) {
            assertFalse(field in value || kid in value || requestKid in value || "offline-cookie" in value)
        }
        assertFalse(url in session.toString())
        val restored = Json.decodeFromString(Song.serializer(), saved)
        assertEquals(song.stableKey, restored.stableKey)
        assertNull(restored.qishuiPlayback)
        assertTrue(restored.remoteHeaders.isEmpty())
    }

    @Test fun previewFlagsAndShortAudioNeverGrantFullPlayback() {
        assertNull(resolve(fixture(modelType = 2)))
        assertNull(resolve(fixture(preview = true)))
        assertNull(resolve(fixture(duration = 60.0)))
    }

    @Test fun mismatchedTrackExpiredGrantAndUnreadyModelAreRejected() {
        assertNull(resolve(fixture(trackId = "82002")))
        assertNull(resolve(fixture(expires = 1L)))
        assertNull(resolve(fixture(status = -1)))
        assertNull(resolve(fixture(authorization = "")))
        assertNull(resolve(fixture(authorization = "invalid")))
    }

    @Test fun publicFallbackCannotReuseAnAccountGrant() {
        val paths = mutableListOf<String>()
        assertNull(resolve(fixture(), account = false, paths = paths))
        assertTrue(paths.isNotEmpty())
        assertFalse("/luna/track" in paths)
    }

    // Every endpoint, including fallbacks, receives the fixture before any connection can open.
    private fun resolve(
        body: String,
        account: Boolean = true,
        paths: MutableList<String> = mutableListOf(),
    ): Song? = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            paths += request.url.encodedPath
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("Fixture").body(body.toResponseBody()).build()
        }.build()
        try {
            QishuiSongProvider.resolve(
                client, Json, song, PlaybackQuality.HIGH, cookie = if (account) "test=offline-cookie" else null,
            ).song
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun fixture(
        trackId: String = "82001",
        expires: Long = System.currentTimeMillis() / 1000L + 600L,
        status: Int = 10,
        modelType: Int = 1,
        duration: Double = 198.0,
        preview: Boolean = false,
        authorization: String = field,
    ): String {
        val model = """{"status":$status,"video_duration":$duration,"video_list":[{
            "main_url":"$url","is_preview":$preview,
            "video_meta":{"codec_type":"aac","vtype":"m4a","size":3200000,"quality":"highest","bitrate":257000},
            "encrypt_info":{"encrypt":true,"encryption_method":"cenc-aes-ctr","kid":"$kid","spade_a":"$authorization"}
        }]}"""
        return """{"status_info":{"log_id":"offline-receipt"},"track":{"id":"$trackId","duration":198000},
            "track_player":{"expire_at":$expires,"video_model_type":$modelType,"video_model":${JsonPrimitive(model)}}}"""
    }
}
