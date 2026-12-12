package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QqLyricsIdentityTest {
    private val requests = mutableListOf<Request>()
    private var cookieReads = 0
    private fun provider(reply: (Request) -> String): QqLyricsProvider {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply(request).toResponseBody("application/json".toMediaType())).build()
        }.build()
        return QqLyricsProvider(client, Json) { cookieReads++; null }
    }

    private fun track(raw: String): Song = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement(raw).jsonObject))

    private fun params(request: Request): JsonObject {
        val buffer = Buffer()
        requireNotNull(request.body).writeTo(buffer)
        return Json.parseToJsonElement(buffer.readUtf8()).jsonObject.getValue("lyric").jsonObject.getValue("param").jsonObject
    }

    @Test fun numericLegacyRowUsesOnlyNumericMusicUQueriesThroughTheFallback() = runBlocking {
        val saved = track("""{"songid":42,"name":"Song","diskid":"001Album"}""").copy(id = 9001L,
            platformData = mapOf("songmid" to "42", "media_mid" to "002AudioXYZ", "album_mid" to "001Album"))
        val lyrics = provider { request ->
            if (request.method == "POST" && "qrc" !in params(request)) {
                """{"lyric":{"data":{"lyric":"[00:01.00]Second read"}}}"""
            } else "{}"
        }.fetch(saved)
        assertEquals("[00:01.00]Second read", lyrics?.originalLrc)
        assertEquals(listOf("POST", "POST"), requests.map { it.method })
        assertEquals(listOf(
            Json.parseToJsonElement("""{"songId":42,"type":1,"crypt":1,"qrc":1,"trans":1}"""),
            Json.parseToJsonElement("""{"songId":42}"""),
        ), requests.map(::params))
        assertEquals(1, cookieReads)
    }

    @Test fun midOnlyRowUsesTheActualSongMidForBothLyricRoutes() = runBlocking {
        val row = track("""{"mid":"003TrackABC","name":"Song","album":{"mid":"001Album"},"file":{"media_mid":"002AudioXYZ"}}""")
        val lyrics = provider { request ->
            if (request.method == "GET") """{"lyric":"[00:01.00]Original line","trans":"[00:01.00]译文"}""" else "{}"
        }.fetch(row)
        assertEquals("[00:01.00]Original line", lyrics?.originalLrc)
        assertEquals("[00:01.00]译文", lyrics?.translationLrc)
        assertEquals(listOf("POST", "GET"), requests.map { it.method })
        assertEquals(Json.parseToJsonElement("""{"songMid":"003TrackABC","type":1,"crypt":1,"qrc":1,"trans":1}"""),
            params(requests.first()))
        assertEquals("003TrackABC", requests.last().url.queryParameter("songmid"))
    }

    @Test fun bothVerifiedTrackFieldsSurviveButConflictsAndLocalOnlyIdsMakeNoRequest() = runBlocking {
        val row = track("""{"id":42,"mid":"003TrackABC","name":"Song"}""")
        val provider = provider { """{"lyric":{"data":{"lyric":"[00:01.00]Line","trans":"[00:01.00]Translated"}}}""" }
        assertEquals("[00:01.00]Line", provider.fetch(row)?.originalLrc)
        assertEquals(Json.parseToJsonElement("""{"songId":42,"songMid":"003TrackABC","type":1,"crypt":1,"qrc":1,"trans":1}"""),
            params(requests.single()))
        for (invalid in listOf(
            row.copy(source = MusicSource.KUGOU),
            row.copy(remoteId = "43"),
            row.copy(remoteId = null, id = 42, platformData = mapOf("songid" to "bad42", "media_mid" to "003TrackABC")),
        )) assertNull(provider.fetch(invalid))
        assertEquals(1, requests.size)
        assertEquals(1, cookieReads)
    }
}
