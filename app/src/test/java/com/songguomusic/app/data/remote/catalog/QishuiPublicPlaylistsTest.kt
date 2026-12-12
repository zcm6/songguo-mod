package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiPublicPlaylistsTest {
    private val wideId = "922337203685477580812"
    private fun row(id: String) = """{"entity":{"playlist":{"id":"$id","public_title":"公开歌单 $id","count_tracks":0,
        "resource_cnt":{"track_cnt":8},"owner":{"nickname":"策划人"},"cover_url":{"url":"https://art.invalid/cover"},
        "desc":"歌单说明","owned":true,"favorite":true}}}"""
    private fun page(rows: List<String>, more: Boolean = false, cursor: String = "0") =
        """{"result_groups":[{"id":"playlists","data":[${rows.joinToString(",")}],"has_more":$more,"next_cursor":"$cursor"}]}"""
    private fun track(id: String) = """{"id":$id,"name":"歌曲$id","vid":"fixture-source","duration":212000,
        "artists":[{"id":"42","name":"歌手"}],"album":{"id":"43","name":"专辑"},"preview":{"url":"https://media.invalid/clip"}}"""

    private fun fixture(response: (Request) -> Pair<Int, String>, verify: suspend (QishuiPublicPlaylists, List<Request>) -> Unit) {
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            val (code, body) = response(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(body.toResponseBody()).build()
        }.build()
        try {
            runBlocking { verify(QishuiPublicPlaylists(CatalogHttp(client, Json)), requests) }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun assertAnonymous(request: Request, path: String, keys: Set<String>) {
        assertEquals("GET", request.method)
        assertEquals("https", request.url.scheme)
        assertEquals("api.qishui.com", request.url.host)
        assertEquals(path, request.url.encodedPath)
        assertEquals(keys, request.url.queryParameterNames)
        assertEquals("SongguoMusic", request.header("User-Agent"))
        assertEquals("application/json", request.header("Accept"))
        assertNull(request.header("Cookie"))
        assertNull(request.header("Authorization"))
    }

    private suspend fun rejected(read: suspend () -> Any?): String {
        try {
            read()
            throw AssertionError("Expected the public provider to report the rejected or incomplete read")
        } catch (error: CatalogLoadException) {
            return error.message.orEmpty()
        }
    }

    @Test fun publicSearchKeepsNativeSessionAndUniqueOffsetsThroughDuplicateAndEmptyPages() = fixture({ req ->
        val body = if (req.url.queryParameter("q") == "晨光") page(emptyList()) else when (req.url.queryParameter("cursor")) {
            "0" -> page(listOf(row(wideId), row(wideId), row("playlist-B")), true, "opaque +/first")
            "opaque +/first" -> page(listOf(row(wideId)), true, "duplicate")
            "duplicate" -> page(emptyList(), true, "last")
            "last" -> page(listOf(row("playlist-C")), false, "unused-terminal-cursor")
            else -> error("Unexpected fixture cursor")
        }
        200 to body
    }) { catalog, requests ->
        val first = catalog.search("民谣", 0, 1)
        val result = first.items.single()
        assertEquals(wideId, result.id)
        assertEquals("公开歌单 $wideId", result.name)
        assertEquals(8, result.trackCount)
        assertEquals("策划人", result.creatorName)
        assertEquals("https://art.invalid/cover", result.artworkUrl)
        assertEquals("歌单说明", result.platformData["description"])
        assertTrue(result.isPublicPlaylistResult())
        assertFalse(result.owned || result.favorite || result.writable)
        val second = catalog.search("民谣", requireNotNull(first.nextOffset), 1)
        assertEquals("playlist-B", second.items.single().id)
        assertEquals(1, requests.size)
        val last = catalog.search("民谣", requireNotNull(second.nextOffset), 20)
        assertEquals("playlist-C", last.items.single().id)
        assertNull(last.nextOffset)
        assertEquals(listOf("0", "opaque +/first", "duplicate", "last"), requests.map { it.url.queryParameter("cursor") })
        val session = requests.first().url.queryParameter("search_id")
        assertNotNull(UUID.fromString(session))
        assertTrue(requests.all { it.url.queryParameter("search_id") == session && it.url.queryParameter("q") == "民谣" })
        assertTrue(catalog.search("晨光", 0, 20).items.isEmpty())
        assertFalse(session == requests.last().url.queryParameter("search_id"))
        requests.forEach { request ->
            assertAnonymous(request, "/luna/pc/search/playlist", setOf("q", "cursor", "search_id", "search_method", "debug_params", "from_search_id", "search_scene"))
            assertEquals("input", request.url.queryParameter("search_method"))
        }
    }

    @Test fun publicSearchSeparatesConfirmedMissesFromUnavailableOrDeniedResults() {
        val cases = listOf(
            200 to """{"extra":{"empty_search":1}}""",
            200 to """{"data":{"extra":{"empty_search":true},"result_groups":[]}}""",
            200 to """{"status_info":{"status_code":7},"result_groups":[]}""",
            200 to """{"status_info":{}}""",
            200 to """{"result_groups":[{"id":"tracks","data":[]}]}""",
            200 to """{"result_groups":[{"id":"playlists","data":null}]}""",
            200 to page(listOf("""{"entity":{"track":{"id":5}}}""")),
            200 to page(emptyList(), more = true, cursor = "0"),
            403 to "{}",
        )
        for ((index, response) in cases.withIndex()) fixture({ response }) { provider, requests ->
            val message = rejected { provider.search("测试", 0, 20) }
            if (index <= 1) {
                assertTrue(message.contains("未提供"))
                assertEquals(2, requests.size)
                assertEquals("/luna/pc/sug", requests[1].url.encodedPath)
            } else {
                if (index == 2) assertTrue(message.contains("业务码 7"))
                if (response.first == 403) assertTrue(message.contains("403"))
                assertEquals(1, requests.size)
            }
        }
        for (body in listOf("""{"result_groups":[]}""", page(emptyList()))) fixture({ 200 to body }) { provider, requests ->
            val page = provider.search("没有匹配", 0, 20)
            assertTrue(page.items.isEmpty())
            assertNull(page.nextOffset)
            assertEquals(1, requests.size)
        }
    }

    @Test fun failedContinuationRetriesTheSameNativeCursorAndRejectsCycles() {
        var attempt = 0
        fixture({ request ->
            if (request.url.queryParameter("cursor") == "0") 200 to page(listOf(row("41")), true, "next")
            else if (++attempt == 1) 403 to "{}" else 200 to page(listOf(row("42")))
        }) { catalog, requests ->
            val offset = requireNotNull(catalog.search("夏天", 0, 20).nextOffset)
            assertTrue(rejected { catalog.search("夏天", offset, 20) }.contains("403"))
            assertEquals(2, requests.size)
            val next = catalog.search("夏天", offset, 20)
            assertEquals("42", next.items.single().id)
            assertEquals(listOf("0", "next", "next"), requests.map { it.url.queryParameter("cursor") })
            assertEquals(1, requests.map { it.url.queryParameter("search_id") }.distinct().size)
        }
        fixture({ r ->
            200 to if (r.url.queryParameter("cursor") == "0") page(listOf(row("51")), true, "first")
            else page(emptyList(), true, "0")
        }) { catalog, requests ->
            val offset = requireNotNull(catalog.search("循环", 0, 20).nextOffset)
            rejected { catalog.search("循环", offset, 20) }
            assertEquals(2, requests.size)
        }
    }

    @Test fun exactLookupReadsOnlyTheNamedPublicHeaderAndKeepsOrdinaryNumbersAsKeywords() = fixture({ request ->
        if (request.url.encodedPath.endsWith("/search/playlist")) 200 to page(emptyList())
        else 200 to """{"playlist":{"id":"$wideId","title":"公开曲单","count_tracks":34},"has_more":true}"""
    }) { catalog, requests ->
        val link = "https://music.douyin.com/qishui/share/playlist?playlist_id=$wideId&tracking=discard"
        for (query in listOf("歌单ID: $wideId", "歌单id：$wideId", link)) {
            val match = catalog.search(query, 0, 20)
            assertEquals(wideId, match.items.single().id)
            assertEquals(34, match.items.single().trackCount)
            assertTrue(match.items.single().isPublicPlaylistResult())
            assertNull(match.nextOffset)
            val request = requests.last()
            assertAnonymous(request, "/luna/pc/playlist/detail", setOf("playlist_id", "cursor", "count"))
            assertEquals(wideId, request.url.queryParameter("playlist_id"))
            assertEquals("1", request.url.queryParameter("count"))
        }
        assertTrue(catalog.search(link, 1, 20).items.isEmpty())
        assertEquals(3, requests.size)
        catalog.search("2000", 0, 20)
        assertEquals("2000", requests.last().url.queryParameter("q"))
    }

    @Test fun malformedPasteNeverMakesARequestAndWrongIdentityOrDenialNeverProducesAResult() {
        fixture({ error("Invalid paste must stay local") }) { catalog, requests ->
            for (query in listOf("歌单ID:000", "歌单ID:song-library:liked-tracks", "https://example.invalid/playlist?playlist_id=1",
                "https://music.douyin.com/qishui/share/track?playlist_id=1", "https://music.douyin.com/qishui/share/playlist?playlist_id=1&playlist_id=2")) {
                rejected { catalog.search(query, 0, 20) }
            }
            assertTrue(requests.isEmpty())
        }
        for (reply in listOf(403 to "{}", 200 to """{"playlist":{"id":"222","title":"另一个歌单"}}""")) {
            fixture({ reply }) { catalog, requests ->
                rejected { catalog.search("歌单ID:111", 0, 20) }
                assertEquals(1, requests.size)
            }
        }
    }

    @Test fun publicDetailReadsOnlyTheMatchingPlaylistAndNativeTrackPages() = fixture({ req ->
        val header = """{"id":"$wideId","title":"详情","resource_cnt":{"track_cnt":2},"owner":{"public_name":"公开作者"}}"""
        val body = when (req.url.queryParameter("cursor")) {
            "" -> """{"playlist":$header,"media_resources":[{"entity":{"track":${track("51")}}},{"type":"video","entity":{"video":{}}}],"has_more":true,"next_cursor":"detail +/2"}"""
            "detail +/2" -> """{"media_resources":[{"entity":{"track":${track("51")}}},{"entity":{"track_wrapper":{"track":${track("52")}}}}],"has_more":false,"next_cursor":"end"}"""
            else -> error("Unexpected fixture cursor")
        }
        200 to body
    }) { catalog, requests ->
        val (playlist, tracks) = catalog.detail(wideId)
        assertEquals(wideId, playlist.id)
        assertEquals("公开作者", playlist.creatorName)
        assertEquals(2, playlist.trackCount)
        assertTrue(playlist.isPublicPlaylistResult())
        assertEquals(listOf("51", "52"), tracks.map(Song::remoteId))
        assertTrue(tracks.all { it.source == MusicSource.QISHUI && it.path == null && it.catalogArtists.single().id == "42" && it.catalogAlbum?.id == "43" })
        assertEquals(listOf("", "detail +/2"), requests.map { it.url.queryParameter("cursor") })
        requests.forEach { request ->
            assertAnonymous(request, "/luna/pc/playlist/detail", setOf("playlist_id", "cursor", "count"))
            assertEquals(wideId, request.url.queryParameter("playlist_id"))
            assertEquals("100", request.url.queryParameter("count"))
        }
    }

    @Test fun detailRejectsMissingIdentityTracksAndDeniedReadsWithoutLibraryFallback() {
        val header = """{"id":"51","title":"已确认的公开歌单"}"""
        val failures = listOf(403 to "{}", 200 to """{"media_resources":[],"has_more":false}""",
            200 to """{"playlist":{"id":"50","title":"另一张"},"media_resources":[],"has_more":false}""",
            200 to """{"playlist":{"id":"51","title":"不完整","count_tracks":2},"has_more":false}""",
            200 to """{"playlist":{"id":"51","title":"计数异常","count_tracks":"未知"},"has_more":false}""",
            200 to """{"playlist":$header,"media_resources":[{"entity":{"track_wrapper":{}}}],"has_more":false}""",
            200 to """{"playlist":$header,"media_resources":[],"has_more":true,"next_cursor":""}""")
        for (failure in failures) fixture({ failure }) { catalog, requests ->
            rejected { catalog.detail("51") }
            assertEquals(listOf("/luna/pc/playlist/detail"), requests.map { it.url.encodedPath })
        }
        fixture({ request ->
            200 to if (request.url.queryParameter("cursor").isNullOrEmpty()) {
                """{"playlist":$header,"media_resources":[{"entity":{"track":${track("51")}}}],"has_more":true,"next_cursor":"next"}"""
            } else """{"status_info":{}}"""
        }) { provider, requests ->
            rejected { provider.detail("51") }
            assertEquals(2, requests.size)
        }
        fixture({ 200 to """{"playlist":{"id":"51","title":"空歌单","count_tracks":0},"has_more":false}""" }) { provider, _ ->
            val (playlist, tracks) = provider.detail("51")
            assertEquals(0, playlist.trackCount)
            assertTrue(tracks.isEmpty())
        }
    }
}
