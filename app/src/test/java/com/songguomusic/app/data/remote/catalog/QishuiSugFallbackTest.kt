package com.songguomusic.app.data.remote.catalog

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class QishuiSugFallbackTest {
    private fun catalogHttp(handler: (Request) -> Pair<Int, String>): CatalogHttp {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (code, body) = handler(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message("Test").body(body.toResponseBody()).build()
        }.build()
        return CatalogHttp(client, Json)
    }

    @Test fun withheldArtistSearchHydratesFromSugAndArtistDetail() = runBlocking {
        val http = catalogHttp { request ->
            when (request.url.encodedPath) {
                "/luna/pc/search/artist" -> 200 to """{"extra":{"empty_search":1},"result_groups":[]}"""
                "/luna/pc/sug" -> 200 to """{"sugs":[
                    {"suggestion":"邓紫棋","content_type":"artist","entity":{"artist":{"id":"7643295198814128168"}}}
                ]}"""
                "/luna/pc/artists/7643295198814128168" -> 200 to """{"status_info":{"log_id":"1"},"artist_info":{
                    "id":"7643295198814128168","name":"邓紫棋","count_tracks":120,"count_albums":15
                }}"""
                else -> 404 to "{}"
            }
        }
        val search = QishuiCatalogSearch(http)
        val page = search.searchArtists("邓紫棋", offset = 0, limit = 20)
        assertEquals(1, page.items.size)
        assertEquals("7643295198814128168", page.items.single().id)
        assertEquals("邓紫棋", page.items.single().name)
        assertEquals(120, page.items.single().songCount)
    }

    @Test fun withheldPlaylistSearchHydratesFromSugAndPlaylistDetail() = runBlocking {
        val http = catalogHttp { request ->
            when (request.url.encodedPath) {
                "/luna/pc/search/playlist" -> 200 to """{"extra":{"empty_search":1},"result_groups":[]}"""
                "/luna/pc/sug" -> 200 to """{"sugs":[
                    {"suggestion":"周杰伦精选","content_type":"playlist","entity":{"playlist":{"id":"7695319524933926946"}}}
                ]}"""
                "/luna/pc/playlist/detail" -> 200 to """{"status_info":{"log_id":"1"},"playlist":{
                    "id":"7695319524933926946","title":"周杰伦精选","count_tracks":30,"owner":{"nickname":"汽水编辑"}
                }}"""
                else -> 404 to "{}"
            }
        }
        val playlists = QishuiPublicPlaylists(http)
        val page = playlists.search("周杰伦", offset = 0, limit = 20)
        assertEquals(1, page.items.size)
        assertEquals("7695319524933926946", page.items.single().id)
        assertEquals("周杰伦精选", page.items.single().name)
        assertEquals(30, page.items.single().trackCount)
    }

    @Test fun withheldSearchStillThrowsWhenSugHasNoMatchingEntities() {
        val http = catalogHttp { request ->
            when (request.url.encodedPath) {
                "/luna/pc/search/artist" -> 200 to """{"extra":{"empty_search":1},"result_groups":[]}"""
                "/luna/pc/sug" -> 200 to """{"sugs":[]}"""
                else -> 404 to "{}"
            }
        }
        val search = QishuiCatalogSearch(http)
        assertThrows(QishuiSearchResultsWithheld::class.java) {
            runBlocking { search.searchArtists("无结果歌手", offset = 0, limit = 20) }
        }
    }
}
