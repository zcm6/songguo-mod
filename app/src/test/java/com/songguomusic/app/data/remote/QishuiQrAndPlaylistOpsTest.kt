package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.remote.catalog.CatalogHttp
import com.songguomusic.app.data.remote.catalog.QishuiCatalogSearch
import com.songguomusic.app.data.remote.catalog.QishuiPublicPlaylists
import com.songguomusic.app.ui.screens.playlist.canEditPlatformPlaylist
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiQrAndPlaylistOpsTest {
    @Test fun qishuiAppReceivesDedicatedRouteWithScanTokenRatherThanPollingToken() {
        val sdk = "https://bff-pc.qishui.com/ucenter_web/app/sdk-next?next_url=login&token=scan%2Babc%3D"
        val native = qishuiScanUrl(sdk, "poll").toHttpUrl()
        assertEquals("bff-pc.qishui.com", native.host)
        assertEquals("/light/invoke/scan_login", native.encodedPath)
        assertEquals("scan+abc=", native.queryParameter("token"))
        assertEquals("SONG", native.queryParameter("computer_name"))
        assertFalse("poll" in native.toString())
        assertEquals(native.toString(), qishuiScanUrl(native.toString(), "poll"))
    }

    @Test fun qishuiNeverUsesUntrustedScanTicket() {
        listOf("", "https://evil.example/scan?token=rogue", "http://api.qishui.com/?token=rogue",
            "https://qishui.com@evil.example/scan?token=rogue").forEach {
            val qr = qishuiScanUrl(it, "official").toHttpUrl()
            assertEquals("bff-pc.qishui.com", qr.host)
            assertEquals("official", qr.queryParameter("token"))
        }
    }

    @Test fun qishuiCookiesAloneDoNotConfirmLogin() {
        assertFalse(qishuiPassportConfirmed(buildJsonObject { put("status", "2"); put("session_cookie", "old") }))
        assertFalse(qishuiPassportConfirmed(buildJsonObject { put("logged_in", false) }))
        assertTrue(qishuiPassportConfirmed(buildJsonObject { put("status", 3) }))
        assertTrue(qishuiPassportConfirmed(buildJsonObject { put("logged_in", true) }))
    }

    @Test fun qishuiRedirectUrlAndFrontierFlagValidation() {
        assertTrue(isSafeQishuiRedirectUrl("https://api.qishui.com/passport/web/sso/callback?x=1"))
        assertTrue(isSafeQishuiRedirectUrl("https://sso.douyin.com/passport/auth"))
        assertFalse(isSafeQishuiRedirectUrl("http://api.qishui.com/insecure"))
        assertFalse(isSafeQishuiRedirectUrl("https://evil.example/api.qishui.com"))

        assertFalse(parseQishuiFrontierFlag(buildJsonObject { put("is_frontier", false) }))
        assertTrue(parseQishuiFrontierFlag(buildJsonObject { put("is_frontier", true) }))
        assertFalse(parseQishuiFrontierFlag(buildJsonObject {}))
    }

    @Test fun qishuiPlaylistEditPermissionAllowsOwnedOrdinaryPlaylistsOnly() {
        assertTrue(canEditPlatformPlaylist(MusicSource.QISHUI, owned = true, writable = true, favorite = false))
        assertFalse(canEditPlatformPlaylist(MusicSource.QISHUI, owned = true, writable = true, favorite = true))
        assertFalse(canEditPlatformPlaylist(MusicSource.QISHUI, owned = false, writable = false, favorite = false))
    }

    @Test fun qishuiPublicPlaylistSearchAcceptsRawNumericIdAndPathLink() = runBlocking {
        val requestedIds = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requestedIds += req.url.queryParameter("playlist_id")
            val body = """{"status_info":{"log_id":"1"},"playlist":{
                "id":"7695319524933926946","title":"测试公开歌单","count_tracks":12,"owner":{"nickname":"汽水"}
            }}"""
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody()).build()
        }.build()
        try {
            val playlists = QishuiPublicPlaylists(CatalogHttp(client, Json))
            val byRawId = playlists.search("7695319524933926946", offset = 0, limit = 20)
            assertEquals("7695319524933926946", byRawId.items.single().id)

            val byPath = playlists.search("https://music.douyin.com/qishui/share/playlist/7695319524933926946", offset = 0, limit = 20)
            assertEquals("7695319524933926946", byPath.items.single().id)
            assertEquals(listOf("7695319524933926946", "7695319524933926946"), requestedIds)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun qishuiAlbumSugFallbackMergesArtistAlbumsWhenDirectAlbumsAreSparse() = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req: Request = chain.request()
            val body = when (req.url.encodedPath) {
                "/luna/pc/search/album" -> """{"extra":{"empty_search":1},"result_groups":[]}"""
                "/luna/pc/sug" -> """{"sugs":[
                    {"suggestion":"周杰伦","content_type":"artist","entity":{"artist":{"id":"10001"}}},
                    {"suggestion":"晴天Cover","content_type":"album","entity":{"album":{"id":"20001"}}}
                ]}"""
                "/luna/pc/albums/20001" -> """{"status_info":{"log_id":"1"},"album_info":{"id":"20001","name":"晴天Cover","count_tracks":1}}"""
                "/luna/pc/artists/10001/albums" -> """{"status_info":{"log_id":"1"},"has_more":false,"albums":[
                    {"id":"30001","name":"叶惠美","count_tracks":11},
                    {"id":"30002","name":"范特西","count_tracks":10}
                ]}"""
                else -> "{}"
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody()).build()
        }.build()
        try {
            val search = QishuiCatalogSearch(CatalogHttp(client, Json))
            val page = search.searchAlbums("周杰伦", offset = 0, limit = 20)
            assertEquals(listOf("30001", "30002", "20001"), page.items.map { it.id })
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
