package com.songguomusic.app.data.remote

import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.catalog.CatalogHttp
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqCommentsRepositoryTest {
    private val requests = mutableListOf<Request>()
    private val row = track("""{"id":42,"mid":"003SongMid","name":"Song"}""")

    private fun track(raw: String) = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement(raw).jsonObject))
    private fun envelope(data: String) = """{"code":0,"req":{"code":0,"data":$data}}"""
    private fun page(items: String, more: Boolean, total: Int, version: String = "\"0\"") = envelope(
        """{"TotalVer":$version,"CommentList":{"Total":$total,"HasMore":$more,"Comments":[$items]}}""",
    )

    private fun jsonBody(request: Request): JsonObject {
        val buffer = Buffer()
        requireNotNull(request.body).writeTo(buffer)
        return Json.parseToJsonElement(buffer.readUtf8()).jsonObject
    }

    private fun repository(reply: (Request) -> String): QqCommentsRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply(request).toResponseBody("application/json".toMediaType())).build()
        }.build()
        return QqCommentsRepository(QqCatalogProvider(CatalogHttp(client, Json)))
    }

    @Test fun midResolvesWithoutCredentialsAndUnsignedTokensRoundTripExactly() = runBlocking {
        val midOnly = track("""{"mid":"003SongMid","name":"Song","file":{"media_mid":"002FileMid"}}""")
        val seq = "18446744073709551615"
        val version = "18446744073709551614"
        val repo = repository { request ->
            val method = jsonBody(request).getValue("req").jsonObject
            when {
                method.getValue("method").jsonPrimitive.content == "get_song_detail_yqq" ->
                    envelope("""{"track_info":{"id":42,"mid":"003SongMid","name":"Song"}}""")
                method.getValue("param").jsonObject.getValue("PageNum").jsonPrimitive.content == "0" ->
                    page("""{"CmId":"a!","SeqNo":$seq,"Content":"A &amp; &lt;x&gt; &#x1F3B5; &apos; &amp;lt;","Nick":"Artist","PubTime":2,"PraiseNum":8,"Avatar":"//example.org/a.png"}""", true, 2, version)
                else -> page("""{"CmId":"b!","Content":"Second"}""", false, 2)
            }
        }
        val first = repo.load(midOnly)
        val comment = first.comments.single()
        assertEquals("a!", comment.opaqueId)
        assertEquals("A & <x> 🎵 ' &lt;", comment.content)
        assertEquals(2000L, comment.time)
        assertEquals(8L, comment.likedCount)
        assertEquals("https://example.org/a.png", comment.user.avatarUrl)
        val result = repo.load(midOnly, first)
        assertNull(result.next)
        assertEquals(listOf("a!", "b!"), result.comments.map { it.opaqueId })
        assertEquals(2L, result.total)

        val bodies = requests.map(::jsonBody)
        assertEquals(listOf("get_song_detail_yqq", "GetNewCommentList", "GetNewCommentList"),
            bodies.map { it.getValue("req").jsonObject.getValue("method").jsonPrimitive.content })
        val params = bodies.map { it.getValue("req").jsonObject.getValue("param").jsonObject }
        assertEquals("003SongMid", params[0].getValue("song_mid").jsonPrimitive.content)
        assertEquals("42", params[1].getValue("BizId").jsonPrimitive.content)
        assertEquals(JsonPrimitive(""), params[1]["LastCommentSeqNo"])
        assertEquals(JsonPrimitive("0"), params[1]["LastTotalVer"])
        assertEquals(JsonPrimitive(seq), params[2]["LastCommentSeqNo"])
        assertEquals(version, params[2].getValue("LastTotalVer").jsonPrimitive.content)
        assertFalse(params[2].getValue("LastTotalVer").jsonPrimitive.isString)
        assertEquals(JsonPrimitive(2), params[2]["LastTotal"])
        assertEquals(Json.parseToJsonElement("""{"ct":24,"cv":0}"""), bodies[1]["comm"])
        for (request in requests) {
            assertEquals("https://u.y.qq.com/cgi-bin/musicu.fcg", request.url.toString())
            assertEquals("SongguoMusic/${BuildConfig.VERSION_NAME}", request.header("User-Agent"))
            for (header in listOf("Cookie", "Authorization", "Origin", "Referer")) assertNull(request.header(header))
        }
    }

    @Test fun qqEscapesOneLayerAndKeepsExistingNeteaseDecodingIndependent() = runBlocking {
        val escaped = "&#38;lt; &#xD800; &#0; &unknown; &NBSP;"
        val result = repository {
            page("""{"CmId":"one","Content":"$escaped","Pic":"//example.org/image.jpg","Avatar":"file:///local.jpg"}""", false, 1)
        }.load(row).comments.single()
        assertEquals("&lt; &#xD800; &#0; &unknown; \u00a0", result.content)
        assertEquals("https://example.org/image.jpg", result.images.single().url)
        assertEquals("", result.user.avatarUrl)
        assertEquals("<", "&#38;lt;".decodeHtmlEntities())
    }

    @Test fun duplicateOnlyPageAdvancesLastRawSequenceAndFailedContinuationCanBeRetried() = runBlocking {
        val params = mutableListOf<JsonObject>()
        var deny = true
        val repo = repository { request ->
            val p = jsonBody(request).getValue("req").jsonObject.getValue("param").jsonObject
            params.add(p)
            when (p.getValue("PageNum").jsonPrimitive.content) {
                "0" -> page("""{"CmId":"a!","SeqNo":"begin"},{"CmId":"a!","SeqNo":"18446744073709551615"}""", true, 3, "\"00018446744073709551614\"")
                "1" -> if (deny) {
                    deny = false
                    """{"code":0,"req":{"code":0,"subcode":403,"data":{"CommentList":{"Total":0,"Comments":[]}}}}"""
                } else page("""{"CmId":"a!","SeqNo":"duplicate-only"}""", true, 3)
                "2" -> page("""{"CmId":"b!","SeqNo":"more"}""", true, 3)
                else -> page("""{"CmId":"c!"}""", false, 3)
            }
        }
        val first = repo.load(row)
        assertTrue(runCatching { repo.load(row, first) }.exceptionOrNull() is CatalogLoadException)
        assertEquals(listOf("a!"), first.comments.map { it.opaqueId })
        val second = repo.load(row, first)
        val final = repo.load(row, second)
        assertEquals(listOf("a!", "b!", "c!"), final.comments.map { it.opaqueId })
        assertEquals(listOf("0", "1", "1", "2", "3"), params.map { it.getValue("PageNum").jsonPrimitive.content })
        assertEquals(params[1], params[2])
        assertEquals(JsonPrimitive("00018446744073709551614"), params[2]["LastTotalVer"])
        assertEquals(JsonPrimitive("duplicate-only"), params[3]["LastCommentSeqNo"])
    }

    @Test fun repeatedOrMissingSequenceStopsAndDuplicateOnlyReadsAreBounded() = runBlocking {
        val repeated = repository { request ->
            val p = jsonBody(request).getValue("req").jsonObject.getValue("param").jsonObject
            val id = if (p.getValue("PageNum").jsonPrimitive.content == "0") "first" else "second"
            page("""{"CmId":"$id","SeqNo":"same"}""", true, 3)
        }
        val final = repeated.load(row, repeated.load(row))
        assertEquals(listOf("first", "second"), final.comments.map { it.opaqueId })
        assertNull(final.next)
        assertNull(repository { page("""{"CmId":"one"}""", true, 2) }.load(row).next)

        val duplicates = repository { request ->
            val pageNumber = jsonBody(request).getValue("req").jsonObject.getValue("param").jsonObject
                .getValue("PageNum").jsonPrimitive.content
            page("""{"CmId":"one","SeqNo":"offset-$pageNumber"}""", true, 8)
        }
        val first = duplicates.load(row)
        val receivedBeforeMore = requests.size
        assertTrue(runCatching { duplicates.load(row, first) }.exceptionOrNull() is CatalogLoadException)
        assertEquals(8, requests.size - receivedBeforeMore)
        assertEquals(1, first.next?.page)
        assertEquals(listOf("one"), first.comments.map { it.opaqueId })
    }

    @Test fun conflictingRowsWrongSourcesAndForeignCursorsCannotReadAnotherSong() = runBlocking {
        val repo = repository { page("""{"CmId":"one","SeqNo":"next"}""", true, 2) }
        val first = repo.load(row)
        val differentNumberSameMid = row.copy(platformData = row.platformData + ("songid" to "43"))
        assertTrue(runCatching { repo.load(differentNumberSameMid, first) }.exceptionOrNull() is CatalogLoadException)
        assertTrue(runCatching { repo.load(row.copy(source = MusicSource.KUGOU)) }.exceptionOrNull() is CatalogLoadException)
        assertTrue(runCatching { repo.load(row.copy(remoteId = "43")) }.exceptionOrNull() is CatalogLoadException)
        assertTrue(runCatching { repo.load(row.copy(remoteId = null, platformData = mapOf("media_mid" to "003SongMid"))) }
            .exceptionOrNull() is CatalogLoadException)
        assertEquals(1, requests.size)
        val numericLegacy = row.copy(id = 999L, remoteId = "42", platformData = mapOf("songmid" to "42"))
        repo.load(numericLegacy)
        assertEquals(JsonPrimitive("42"), jsonBody(requests.last()).getValue("req").jsonObject.getValue("param").jsonObject["BizId"])
        assertEquals(2, requests.size)

        val wrongDetail = repository { envelope("""{"track_info":{"mid":"otherMID","id":42,"name":"Other"}}""") }
        val midOnly = row.copy(platformData = mapOf("songmid" to "003SongMid"))
        assertTrue(runCatching { wrongDetail.load(midOnly) }.exceptionOrNull() is CatalogLoadException)
        assertEquals(3, requests.size)
    }

    @Test fun malformedDeniedAndConfirmedEmptyResponsesRemainDistinct() = runBlocking {
        val denied = """{"code":0,"req":{"code":403,"data":{"CommentList":{"Comments":[],"Total":0}}}}"""
        for (raw in listOf(denied, "{}", envelope("{}"), envelope("""{"CommentList":{}}"""),
            envelope("""{"CommentList":{"Comments":[]}}"""), page("{}", false, 1),
            page("", false, 3), page("", true, 0), page("", false, -1))) {
            assertTrue(runCatching { repository { raw }.load(row) }.exceptionOrNull() is CatalogLoadException)
        }
        val empty = repository { page("", false, 0) }.load(row)
        assertTrue(empty.comments.isEmpty())
        assertEquals(0L, empty.total)
        assertNull(empty.next)
        val unknown = repository { envelope("""{"CommentList":{"Comments":[{"CmId":"a!"}],"HasMore":0}}""") }.load(row)
        assertNull(unknown.total)
        assertEquals("a!", unknown.comments.single().opaqueId)
    }

    @Test fun cancellingTheSheetCancelsItsActiveHttpRead() = runBlocking {
        val started = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(chain.call())
            release.await(5, TimeUnit.SECONDS)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(page("", false, 0).toResponseBody()).build()
        }.build()
        val repo = QqCommentsRepository(QqCatalogProvider(CatalogHttp(client, Json)))
        val result = async { repo.load(row) }
        try {
            val call = withTimeout(5000) { started.await() }
            result.cancelAndJoin()
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
        }
    }
}
