package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class QishuiSongProviderTest {
    @Before fun resetTrackV2Cooldown() {
        QishuiSongProvider.resetTrackV2CooldownForTest()
    }
    private val catalog = """{"status_code":0,"data":{"list":[{
        "item_id":"82001","title":"曲目甲","author_info":{"name":"歌手甲"},
        "collection_id":"72","collection_name":"专辑甲","duration":198,
        "cover_url":"https://artwork.invalid/cover.jpg"
    }],"has_more":false}}"""

    // The interceptor responds before a connection is opened. These fixtures describe client behavior only.
    private fun search(
        body: String = catalog, status: Int = 200, query: String = "曲目甲", limit: Int = 20, offset: Int = 0,
        onRequest: (Request) -> Unit = {},
    ) = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            onRequest(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("Test response").body(body.toResponseBody()).build()
        }.build()
        try {
            QishuiSongProvider.search(client, Json, query, limit, offset)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun seoTrackFixture(
        trackId: String = "82001",
        trackDurationMs: Long = 198_000L,
        videoDurationSec: Double = 198.0,
        videoModelType: Int = 1,
        spadeA: String = "",
        includeFlac: Boolean = false,
        urlHost: String = "v1-luna.douyinvod.com",
    ): String {
        val highUrl = "https://$urlHost/high.m4a"
        val stdUrl = "https://$urlHost/std.m4a"
        val medUrl = "https://$urlHost/med.m4a"
        val flacEntry = if (includeFlac) {
            """,{"main_url":"https://$urlHost/lossless.flac","video_meta":{"quality":"lossless","bitrate":920000,"codec_type":"flac","size":25000000},"encrypt_info":{"spade_a":"$spadeA"}}"""
        } else ""
        val videoModel = """{"video_duration":$videoDurationSec,"video_list":[
            {"main_url":"$highUrl","video_meta":{"quality":"highest","bitrate":257000,"codec_type":"aac","size":6400000},"encrypt_info":{"spade_a":"$spadeA"}},
            {"main_url":"$stdUrl","video_meta":{"quality":"higher","bitrate":129000,"codec_type":"aac","size":3200000},"encrypt_info":{"spade_a":"$spadeA"}},
            {"main_url":"$medUrl","video_meta":{"quality":"medium","bitrate":65000,"codec_type":"aac","size":1600000},"encrypt_info":{"spade_a":"$spadeA"}}
            $flacEntry
        ]}"""
        val escapedModel = videoModel.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "")
        return """{"status_code":0,"seo_track":{"track":{"id":"$trackId","name":"曲目甲","duration":$trackDurationMs}},"track_player":{"video_model_type":$videoModelType,"video_model":"$escapedModel"}}"""
    }

    @Test fun publicSearchPreservesTheRecordingAndNeverSendsAnAccountIdentity() {
        lateinit var sent: Request
        val keyword = "汽水 & B+C?"
        val page = search(query = keyword, limit = 100, offset = -2) { sent = it }
        assertEquals("https", sent.url.scheme)
        assertEquals("api-vehicle.volcengine.com", sent.url.host)
        assertEquals("/v2/search/type", sent.url.encodedPath)
        assertEquals(setOf("keyword", "search_type", "limit", "real_offset", "search_source"), sent.url.queryParameterNames)
        assertEquals(keyword, sent.url.queryParameter("keyword"))
        assertEquals("music", sent.url.queryParameter("search_type"))
        assertEquals("qishui", sent.url.queryParameter("search_source"))
        assertEquals("30", sent.url.queryParameter("limit"))
        assertEquals("0", sent.url.queryParameter("real_offset"))
        assertEquals("SongguoMusic", sent.header("User-Agent"))
        assertNull(sent.header("Cookie"))
        assertNull(sent.header("Authorization"))
        assertNull(sent.header("Referer"))
        val song = page.items.single()
        assertEquals("QISHUI:82001", song.stableKey)
        assertEquals("曲目甲", song.title)
        assertEquals("歌手甲", song.artist)
        assertEquals("专辑甲", song.album)
        assertEquals(198_000L, song.durationMs)
        assertEquals("https://artwork.invalid/cover.jpg", song.remoteArtworkUrl)
        assertNull(page.nextOffset)
    }

    @Test fun searchNeverCopiesOpaquePlayUrlsIntoCatalogRows() {
        val page = search("""{"status_code":0,"data":{"list":[{
            "item_id":82002,"title":"曲目乙","url":"https://other.invalid/file.mp3",
            "play_url":"https://other.invalid/full.mp3","download_url":"https://other.invalid/download",
            "preview_url":"https://other.invalid/preview.mp3","share_url":"https://other.invalid/share",
            "play_info":{"encrypted":true,"file_id":"opaque","url_list":["https://other.invalid/encrypted"]}
        }],"has_more":false}}""")
        val song = page.items.single()
        assertEquals("82002", song.remoteId)
        assertNull(song.remoteStreamUrl)
        assertNull(song.externalPlaybackUri)
        assertNull(song.path)
        assertTrue(song.remoteHeaders.isEmpty())
        assertTrue(song.platformData.isEmpty())
        assertNull(QishuiSongProvider.playbackUnavailableReason(song))
    }

    @Test fun invalidTrackIdsAreRejectedBeforeNetworkResolution() = runBlocking {
        val catalogSong = search().items.single()
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(500)
                .message("Unexpected network").body("".toResponseBody()).build()
        }.build()
        try {
            for (missing in listOf(null, "", "0", "000", "song-library:liked-tracks", "https://other.invalid/123")) {
                val noId = catalogSong.copy(remoteId = missing)
                val result = QishuiSongProvider.resolve(client, Json, noId)
                assertTrue(result.message.orEmpty().contains("曲目标识"))
                assertNull(result.song)
                assertNotNull(QishuiSongProvider.playbackUnavailableReason(noId))
            }
            assertTrue(requests.isEmpty())
            assertNull(QishuiSongProvider.playbackUnavailableReason(catalogSong.copy(source = MusicSource.QQ)))
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun resolveSelectsRequestedUnencryptedQualityAndReportsAvailability() {
        val song = search().items.single()
        val root = Json.parseToJsonElement(seoTrackFixture()) as JsonObject

        val high = QishuiSongProvider.parsePlaybackResponse(song, PlaybackQuality.HIGH, root, Json)
        val highSong = requireNotNull(high.song)
        assertEquals("https://v1-luna.douyinvod.com/high.m4a", highSong.remoteStreamUrl)
        assertEquals(PlaybackQuality.HIGH, highSong.resolvedPlaybackQuality)
        assertEquals("m4a", highSong.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY])
        assertFalse(highSong.isTrial)
        assertEquals(setOf(PlaybackQuality.HIGH, PlaybackQuality.STANDARD), highSong.availablePlaybackQualities)
        assertEquals(setOf(PlaybackQuality.LOSSLESS), highSong.unavailablePlaybackQualities)
        assertFalse("Cookie" in highSong.remoteHeaders.keys)

        val std = QishuiSongProvider.parsePlaybackResponse(song, PlaybackQuality.STANDARD, root, Json)
        assertEquals("https://v1-luna.douyinvod.com/std.m4a", requireNotNull(std.song).remoteStreamUrl)
        assertEquals(PlaybackQuality.STANDARD, requireNotNull(std.song).resolvedPlaybackQuality)

        val losslessFallback = QishuiSongProvider.parsePlaybackResponse(song, PlaybackQuality.LOSSLESS, root, Json)
        assertEquals(PlaybackQuality.HIGH, requireNotNull(losslessFallback.song).resolvedPlaybackQuality)
        assertTrue(losslessFallback.message.orEmpty().contains("极高"))
    }

    @Test fun previewTracksAreMarkedAsTrialWithPreviewDuration() {
        val song = search().items.single()
        val root = Json.parseToJsonElement(
            seoTrackFixture(videoDurationSec = 60.001, videoModelType = 2),
        ) as JsonObject
        val resolution = QishuiSongProvider.parsePlaybackResponse(song, PlaybackQuality.HIGH, root, Json)
        val resolved = requireNotNull(resolution.song)
        assertTrue(resolved.isTrial)
        assertEquals(60_001L, resolved.durationMs)
        assertEquals("198000", resolved.platformData[QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY])
        assertTrue(resolution.message.orEmpty().contains("60 秒试听"))
    }

    @Test fun encryptedSpadeACandidatesAreNeverPlayedOrCracked() {
        val song = search().items.single()
        val root = Json.parseToJsonElement(seoTrackFixture(spadeA = "cenc-key-token")) as JsonObject
        val resolution = QishuiSongProvider.parsePlaybackResponse(song, PlaybackQuality.HIGH, root, Json)
        assertNull(resolution.song)
        assertFalse(resolution.externalStarted)
        assertEquals(QishuiSongProvider.ENCRYPTED_ONLY_UNAVAILABLE, resolution.message)
    }

    @Test fun resolvePrefersLightweightTrackV2WithoutRedundantFallbackRequests() = runBlocking {
        val song = search().items.single()
        val paths = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            paths += "${req.url.host}${req.url.encodedPath}"
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(seoTrackFixture().toResponseBody()).build()
        }.build()
        try {
            val result = QishuiSongProvider.resolve(client, Json, song, PlaybackQuality.HIGH)
            val resolved = requireNotNull(result.song)
            assertFalse(resolved.isTrial)
            assertEquals(198_000L, resolved.durationMs)
            assertEquals(listOf("api.qishui.com/luna/h5/track_v2"), paths)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun resolveFallsBackToSeoTrackOnlyWhenTrackV2Fails() = runBlocking {
        val song = search().items.single()
        val requests = mutableListOf<Pair<String, String?>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requests += "${req.url.host}${req.url.encodedPath}" to req.header("Cookie")
            val failPrimary = req.url.encodedPath != "/luna/h5/seo_track"
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(if (failPrimary) 503 else 200)
                .message("Test")
                .body((if (failPrimary) "" else seoTrackFixture()).toResponseBody()).build()
        }.build()
        try {
            val result = QishuiSongProvider.resolve(client, Json, song, PlaybackQuality.HIGH, cookie = "sessionid=abc")
            assertNotNull(result.song)
            assertFalse(requireNotNull(result.song).isTrial)
            assertEquals(
                listOf(
                    "api.qishui.com/luna/track" to "sessionid=abc",
                    "api.qishui.com/luna/h5/track_v2" to "sessionid=abc",
                    "api.qishui.com/luna/h5/seo_track" to "sessionid=abc",
                ),
                requests,
            )
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun cookieIsSentOnlyToFirstPartyApiAndNeverToDouyinFallback() = runBlocking {
        val song = search().items.single()
        val hostsAndCookies = mutableListOf<Pair<String, String?>>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            hostsAndCookies += req.url.host to req.header("Cookie")
            val body = if (req.url.host == "api.qishui.com") "" else seoTrackFixture()
            val code = if (req.url.host == "api.qishui.com") 502 else 200
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code)
                .message("Test").body(body.toResponseBody()).build()
        }.build()
        try {
            val result = QishuiSongProvider.resolve(client, Json, song, PlaybackQuality.HIGH, cookie = "sessionid=abc")
            assertNotNull(result.song)
            assertTrue(hostsAndCookies.any { it == ("api.qishui.com" to "sessionid=abc") })
            assertTrue(hostsAndCookies.filter { it.first == "beta-luna.douyin.com" }.all { it.second == null })
            assertEquals("beta-luna.douyin.com" to null, hostsAndCookies.last())
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun deniedCatalogRequestsCannotReturnSongsFromAnOtherwiseReadableBody() {
        val denied = assertThrows(CatalogLoadException::class.java) { search(status = 403) }
        assertTrue(denied.message.orEmpty().contains("403"))
        assertThrows(CatalogLoadException::class.java) { search(catalog.replace("\"status_code\":0", "\"status_code\":14")) }
        val malformed = assertThrows(CatalogLoadException::class.java) { search("<html>unusable response</html>") }
        assertFalse(malformed.message.orEmpty().contains("unusable response"))
    }

    private fun resolveAccount(
        seen: MutableList<Request>,
        response: (Request) -> Pair<Int, String>,
    ) = runBlocking {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request
            val (code, body) = response(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                .message("Fixture").body(body.toResponseBody()).build()
        }.build()
        try {
            QishuiSongProvider.resolve(client, Json, search().items.single(), PlaybackQuality.HIGH, "sessionid=test")
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun accountFirstUsesOnlyTheSelectedTrackAndDoesNotForwardCredentialsToMedia() {
        val seen = mutableListOf<Request>()
        val grant = seoTrackFixture().replace("\"seo_track\":{", "").replace("}},\"track_player\"", "},\"track_player\"")
        val resolved = requireNotNull(resolveAccount(seen) { 200 to grant }.song)
        val request = seen.single()
        assertEquals("GET", request.method)
        assertEquals("api.qishui.com", request.url.host)
        assertEquals("/luna/track", request.url.encodedPath)
        assertEquals(setOf("track_id", "aid", "media_type", "device_platform"), request.url.queryParameterNames)
        assertEquals("82001", request.url.queryParameter("track_id"))
        assertEquals("386088", request.url.queryParameter("aid"))
        assertEquals("track", request.url.queryParameter("media_type"))
        assertEquals("web", request.url.queryParameter("device_platform"))
        assertEquals("sessionid=test", request.header("Cookie"))
        assertEquals("QISHUI:82001", resolved.stableKey)
        assertEquals(setOf("User-Agent"), resolved.remoteHeaders.keys)
        assertFalse(resolved.isTrial)
        assertFalse(resolved.platformData.containsKey(QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY))
    }

    @Test fun accountTrackCanOmitDefaultStatusWhenMatchingTrackAndReceiptArePresent() {
        val seen = mutableListOf<Request>()
        val grant = seoTrackFixture().replace("\"status_code\":0", "\"status_info\":{\"log_id\":\"receipt\"}")
        val result = resolveAccount(seen) { 200 to grant }
        assertFalse(requireNotNull(result.song).isTrial)
        assertEquals("/luna/track", seen.single().url.encodedPath)
    }

    @Test fun playbackTransportRejectsAutoRedirectsAndImplicitCookies() {
        val base = OkHttpClient()
        val restricted = QishuiSongProvider.playbackClient(base)
        assertTrue(base.followRedirects)
        assertFalse(restricted.followRedirects)
        assertFalse(restricted.followSslRedirects)
        assertEquals(okhttp3.CookieJar.NO_COOKIES, restricted.cookieJar)
    }

    @Test fun previewIsKeptUntilSameTrackFullGrantArrives() {
        val seen = mutableListOf<Request>()
        val trial = seoTrackFixture(videoDurationSec = 60.001, videoModelType = 2)
        val full = resolveAccount(seen) {
            200 to if (it.url.encodedPath == "/luna/track") trial else seoTrackFixture()
        }
        assertFalse(requireNotNull(full.song).isTrial)
        assertEquals(listOf("/luna/track", "/luna/h5/track_v2"), seen.map { it.url.encodedPath })
        seen.clear()
        val preview = resolveAccount(seen) { 200 to trial }
        assertTrue(requireNotNull(preview.song).isTrial)
        assertEquals(60_001L, requireNotNull(preview.song).durationMs)
        assertTrue(preview.message.orEmpty().contains("60 秒试听"))
        assertTrue(seen.all { it.url.host == "api.qishui.com" })
    }

    @Test fun deniedOrUnrelatedGrantsNeverReachPlayerInfoOrAnotherEndpoint() {
        val grant = """{"status_code":0,"track":{"id":"82001"},"track_player":{
            "url_player_info":"https://vod.volcengineapi.com/playinfo?id=82001"}}"""
        for ((status, body) in listOf(
            403 to grant, 401 to grant, 429 to grant,
            200 to grant.replace("status_code\":0", "status_code\":7"),
            200 to grant.replace("\"82001\"", "\"99999\""),
            200 to grant.replace("\"82001\"", "\"82001\",\"status\":1"),
            200 to grant.replace("\"82001\"", "\"82001\",\"can_play\":false"),
            200 to grant.replace("\"82001\"", "\"82001\",\"display_hint\":{\"view_only_msg\":\"禁止播放\"}"),
        )) {
            val seen = mutableListOf<Request>()
            val result = resolveAccount(seen) { status to body }
            assertNull(result.song)
            assertEquals("/luna/track", seen.single().url.encodedPath)
        }
    }

    @Test fun protectedOrUnidentifiedMediaIsNeverPassedToMedia3() {
        val song = search().items.single()
        for (body in listOf(
            seoTrackFixture(spadeA = "protected").replace("spade_a", "PlayAuth"),
            seoTrackFixture(spadeA = "true").replace("spade_a", "encrypt"),
            seoTrackFixture().replace("\"id\":\"82001\"", "\"not_id\":\"82001\""),
            seoTrackFixture(urlHost = "example.invalid"),
        )) {
            val parsed = QishuiSongProvider.parsePlaybackResponse(
                song, PlaybackQuality.HIGH, Json.parseToJsonElement(body) as JsonObject, Json,
            )
            assertNull(parsed.song)
        }
    }

    @Test fun playerInfoOnlyComparesTheSelectedRenditionAndPrefersAnAuthorizedCompleteTrack() {
        val song = search().items.single()
        val root = Json.parseToJsonElement("""{"status_code":0,"track":{"id":"82001","duration":198000},"track_player":{}}""") as JsonObject
        fun resolveRows(vararg rows: String) = QishuiSongProvider.parsePlayerInfoFallback(
            song, PlaybackQuality.HIGH, root,
            Json.parseToJsonElement("""{"Result":{"Data":{"PlayInfoList":[${rows.joinToString()}]}}}""") as JsonObject,
        )?.song
        val high = """{"Quality":"highest","Format":"m4a","Duration":30,"MainPlayUrl":"https://v1-luna.douyinvod.com/high.m4a"}"""
        val standard = """{"Quality":"standard","Format":"m4a","Duration":198,"MainPlayUrl":"https://v1-luna.douyinvod.com/standard.m4a"}"""
        val full = requireNotNull(resolveRows(high, standard))
        assertFalse(full.isTrial)
        assertEquals(PlaybackQuality.STANDARD, full.resolvedPlaybackQuality)
        assertEquals(setOf(PlaybackQuality.STANDARD), full.availablePlaybackQualities)
        assertEquals(198_000L, full.durationMs)
        val short = requireNotNull(resolveRows(high, standard.replace("198", "60")))
        assertTrue(short.isTrial)
        assertEquals(30_000L, short.durationMs)
        assertEquals("198000", short.platformData[QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY])
        assertNull(resolveRows(standard.replace("198", "289")))
        assertNull(resolveRows(standard.replace("\"Duration\":198,", "")))
        assertNull(resolveRows(standard.replace("\"Duration\"", "\"TrackID\":\"888\",\"Duration\"")))
        assertNull(resolveRows(standard.replace("\"Duration\"", "\"Encrypt\":1,\"Duration\"")))
    }

    @Test fun malformedRowsKeepTheirCursorPositionsWithoutInventingTitlesOrDurations() {
        val page = search("""{"data":{"list":[
            {"item_id":"1","title":false},
            {"item_id":"2","title":"有效标题","duration":9223372036854775807},
            {"item_id":"3","title":"未知时长","duration":-1}
        ],"has_more":true}}""", offset = 20)
        assertEquals(listOf("2", "3"), page.items.map { it.remoteId })
        assertEquals(listOf(0L, 0L), page.items.map { it.durationMs })
        assertEquals(23, page.nextOffset)
    }

    @Test fun urlPlayerInfoFallbackResolvesPlainStreamsWithoutCookieAndSkipsEncrypted() = runBlocking {
        val song = search().items.single()
        val seenCookies = mutableMapOf<String, String?>()
        val trackBody = """{"status_code":0,"track":{"id":"82001","name":"曲目甲","duration":198000},"track_player":{"video_model_type":1,"url_player_info":"https://vod.volcengineapi.com/playinfo?id=82001"}}"""
        val playerInfoBody = """{"Result":{"Data":{"PlayInfoList":[
            {"Quality":"lossless","Format":"flac","Bitrate":920000,"Duration":198.0,"PlayAuth":"encrypted-spade","MainPlayUrl":"https://v1-luna.douyinvod.com/enc.flac"},
            {"Quality":"highest","Format":"m4a","Bitrate":257000,"Duration":198.0,"PlayAuth":"","MainPlayUrl":"https://v1-luna.douyinvod.com/plain_high.m4a"}
        ]}}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            seenCookies[req.url.host] = req.header("Cookie")
            val body = if (req.url.host == "vod.volcengineapi.com") playerInfoBody else trackBody
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody()).build()
        }.build()
        try {
            val result = QishuiSongProvider.resolve(client, Json, song, PlaybackQuality.LOSSLESS, cookie = "sessionid=secret")
            val resolved = requireNotNull(result.song)
            assertEquals("https://v1-luna.douyinvod.com/plain_high.m4a", resolved.remoteStreamUrl)
            assertEquals(PlaybackQuality.HIGH, resolved.resolvedPlaybackQuality)
            assertFalse(resolved.isTrial)
            assertEquals("sessionid=secret", seenCookies["api.qishui.com"])
            assertNull(seenCookies["vod.volcengineapi.com"])
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun emptyTrackV2ResponseCooldownSkipsRedundantCallsOnSubsequentResolve() = runBlocking {
        val song = search().items.single()
        val calls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            calls += req.url.encodedPath
            val body = if (req.url.encodedPath == "/luna/h5/track_v2") "" else seoTrackFixture()
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(body.toResponseBody()).build()
        }.build()
        try {
            val first = QishuiSongProvider.resolve(client, Json, song, PlaybackQuality.HIGH)
            assertNotNull(first.song)
            val second = QishuiSongProvider.resolve(client, Json, song, PlaybackQuality.HIGH)
            assertNotNull(second.song)
            assertEquals(listOf("/luna/h5/track_v2", "/luna/h5/seo_track", "/luna/h5/seo_track"), calls)
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
