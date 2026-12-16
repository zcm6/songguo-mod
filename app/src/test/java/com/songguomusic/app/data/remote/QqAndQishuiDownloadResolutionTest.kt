package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class QqAndQishuiDownloadResolutionTest {
    private val qq = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement("""{
        "mid":"003TestSongKey","name":"test","file":{"media_mid":"002TestFileKey"}
    }""").jsonObject))
    private val qishui = Song(82001, "test", "artist", "", 0, 198000, null, 0, 0, MusicSource.QISHUI, "82001")
    private val requested = PlaybackQuality.JYMASTER
    private val candidates = qqPlaybackCandidates(requested)
    private val base = "https://fixture.qq.com/"
    private val media = "https://v1-luna.douyinvod.com"

    private fun vkey(
        filename: String = "F000002TestFileKey.flac", uin: String = "42", result: Int = 0,
        key: String = "", purl: String = filename, preview: String = "", mid: String = "003TestSongKey",
        sip: String = base,
    ): RemoteMusicRepository.PlaybackResolution {
        val hosts = buildJsonArray { if (sip.isNotEmpty()) add(sip) }
        val json = Json.parseToJsonElement("""{
            "code":0,"req_0":{"code":0,"data":{"uin":"$uin","sip":$hosts,"midurlinfo":[
                {"filename":"$filename","songmid":"$mid","result":$result,"ekey":"$key",
                 "purl":"$purl","opi30surl":"$preview","size":12345}]}}}
        """).jsonObject
        return parseQqPlaybackResponse(qq, requested, candidates, json, "42", downloadMode = true)
    }

    @Test fun onlyExplicitUnencryptedQqFullFilesAreAccepted() {
        assertEquals(listOf("AI00", "F000", "M800", "M500", "C400"), candidates.map { it.prefix })
        for (candidate in candidates) {
            val filename = candidate.filename("002TestFileKey")
            val result = vkey(filename)
            assertEquals(base + filename, result.song?.remoteStreamUrl)
            assertEquals(candidate.quality, result.song?.resolvedPlaybackQuality)
            assertEquals(candidate.extension, result.mediaExtension)
            assertEquals(12345L, result.mediaSizeBytes)
            assertNull(result.observedSong)
            assertFalse(result.song!!.isTrial)
        }
        assertEquals("仅提供加密流暂不支持离线下载", vkey(key = "protected").message)
        assertEquals("仅提供 30 秒试听不支持下载", vkey(purl = "", preview = "sample").message)
        assertEquals("当前账号无此曲目完整下载权限", vkey(result = 1).message)
        assertTrue(vkey(uin = "0").sessionExpired)
        assertFalse(vkey(uin = "43").sessionExpired)
        for (bad in listOf(vkey(mid = "different"), vkey(filename = "M800other.mp3"), vkey(purl = "M800other.mp3"), vkey(result = 2),
            vkey(uin = "43"), vkey(uin = "0"), vkey(purl = "preview/a"), vkey(key = "encrypted"),
            vkey(purl = "same?key=1", preview = "same?key=2"), vkey(purl = "http://fixture.qq.com/file"),
            vkey(purl = "https://u:p@fixture.qq.com/file"), vkey(purl = "https://10.1.2.3/file"))) {
            assertNull(bad.song)
            assertNull(bad.observedSong)
        }
    }

    @Test fun qqPreviewPathIgnoresSchemeHostCaseAndQueryButDownloadStillRequiresHttps() {
        for (preview in listOf("http://fixture.qq.com/sample.mp3", "http://FIXTURE.qq.com/sample.mp3?token=x",
            "http://other.qq.com/sample.mp3", "http://fixture.qq.com/%73ample.mp3")) {
            val result = vkey(purl = base + "sample.mp3", preview = preview)
            assertNull(preview, result.song)
            assertEquals("仅提供 30 秒试听不支持下载", result.message)
        }
        assertNull(vkey(purl = "http://fixture.qq.com/full.mp3").song)
        assertNotNull(vkey(purl = base + "full.mp3", preview = "http://fixture.qq.com/sample.mp3").song)
    }

    @Test fun relativeQqPreviewStillBlocksAbsoluteHttpsWithOnlyHttpSip() {
        val sip = "http://fixture.qq.com/"
        val result = vkey(sip = sip, preview = "/sample.mp3", purl = base + "sample.mp3")
        assertNull(result.song)
        assertEquals("仅提供 30 秒试听不支持下载", result.message)
        assertNull(vkey(sip = sip, purl = "/full.mp3").song)
        assertNotNull(vkey(sip = sip, preview = "/sample.mp3", purl = base + "full.mp3").song)
    }

    @Test fun emptySipStillBlocksRelativeQqPreviewPaths() {
        for (path in listOf("/sample.mp3", "sample.mp3?vkey=x", "//other.qq.com/%73ample.mp3")) {
            val result = vkey(sip = "", preview = path, purl = base + "sample.mp3")
            assertNull(path, result.song)
            assertEquals("仅提供 30 秒试听不支持下载", result.message)
        }
        assertNull(vkey(sip = "", purl = "full.mp3").song)
        assertNotNull(vkey(sip = "", preview = "/sample.mp3", purl = base + "full.mp3").song)
    }

    private fun track(
        codec: String = "aac", quality: String = "higher", duration: Int = 198, extra: String = "",
        player: String = "", info: Boolean = false, millis: Long = 198000,
    ): String {
        val link = if (info) """"url_player_info":"https://player.douyinvod.com/info",""" else ""
        return """{"status_code":0,"track":{"id":"82001","duration":$millis},"track_player":{
            $player "video_model_type":1,$link
            "video_model":{"video_duration":$duration,"video_list":[{"main_url":"$media/$quality",
            "video_meta":{"codec_type":"$codec","quality":"$quality","size":4321}$extra}]}}}"""
    }

    private fun info(encrypted: Boolean = false) = """{"Result":{"Data":{"PlayInfoList":[{
        "MainPlayUrl":"$media/high","Format":"aac","Quality":"highest","Duration":198,
        "Encrypt":$encrypted}]}}}"""

    private suspend fun resolve(
        quality: PlaybackQuality = PlaybackQuality.LOSSLESS, cookie: String? = "sessionid=dedicated",
        song: Song = qishui, response: (Request) -> Pair<Int, String>,
    ): RemoteMusicRepository.PlaybackResolution {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val (code, json) = response(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code)
                .message("fixture").body(json.toResponseBody()).build()
        }.build()
        return QishuiSongProvider.resolveForDownload(client, Json, song, quality, cookie)
    }

    @Test fun qishuiComparesPlainCandidatesAcrossFourStagesAndSendsNoCookieToInfoHost() = runBlocking {
        val paths = mutableListOf<String>()
        val full = resolve { request ->
            paths += request.url.encodedPath
            if (request.url.host != "api.qishui.com") assertNull(request.header("Cookie"))
            200 to when (paths.last()) {
                "/luna/track" -> track(info = true)
                "/info" -> info()
                "/luna/h5/track_v2" -> track("flac", "lossless", extra = ""","spade_a":"protected"""")
                else -> track("flac", "lossless")
            }
        }
        assertEquals(listOf("/luna/track", "/info", "/luna/h5/track_v2", "/luna/h5/seo_track"), paths)
        assertEquals(PlaybackQuality.LOSSLESS, full.song?.resolvedPlaybackQuality)
        assertEquals(4321L, full.mediaSizeBytes)
        assertNull(full.song!!.qishuiPlayback)
        assertFalse(full.song.isTrial)
        val lower = resolve(PlaybackQuality.HIGH) { request ->
            200 to if (request.url.encodedPath == "/info") info() else track("flac", "lossless", info = true)
        }
        assertEquals(PlaybackQuality.HIGH, lower.song?.resolvedPlaybackQuality)
        assertEquals("$media/high", lower.song?.remoteStreamUrl)
        val fallback = resolve { request ->
            200 to if (request.url.encodedPath == "/info") info(true) else track(info = true)
        }
        assertEquals(PlaybackQuality.STANDARD, fallback.song?.resolvedPlaybackQuality)
        assertNull(fallback.song!!.qishuiPlayback)
    }

    @Test fun laterLosslessClipCannotReplaceConfirmedFullTrackEvenThroughPlayerInfo() = runBlocking {
        for (viaInfo in listOf(false, true)) {
            val result = resolve(song = qishui.copy(durationMs = 0)) { request ->
                200 to when (request.url.encodedPath) {
                    "/luna/track" -> track()
                    "/luna/h5/track_v2" -> track("flac", "lossless", 30, info = viaInfo, millis = 30000,
                        extra = if (viaInfo) ""","encrypt":true""" else "")
                    "/info" -> info().replace("198", "30").replace("highest", "lossless").replace("aac", "flac")
                    else -> "{}"
                }
            }
            assertEquals(198000L, result.song?.durationMs)
            assertEquals("$media/higher", result.song?.remoteStreamUrl)
        }
    }

    @Test fun previewDurationCannotAuthorizeLaterUnmarkedClip() = runBlocking {
        val clip = track("flac", "lossless", 30, millis = 30000)
        val unmarked = track("flac", "lossless", 30, millis = 0).replace("/lossless", "/other.flac")
        for (preview in listOf(
            clip.replace("\"id\"", """"is_preview":true,"id""""),
            clip.replace("\"video_model_type\":1", "\"video_model_type\":2"),
            clip.replace("\"video_duration\"", """"is_trial":true,"video_duration""""),
            clip.replace("\"status_code\"", """"data":{"is_preview":true},"status_code""""),
        )) {
            val result = resolve(song = qishui.copy(durationMs = 0)) { request ->
                200 to when (request.url.encodedPath) {
                    "/luna/track" -> preview
                    "/luna/h5/track_v2" -> unmarked
                    else -> "{}"
                }
            }
            assertNull(preview, result.song)
            assertEquals("该曲目当前仅提供试听片段，不支持离线下载", result.message)
        }
        // A genuine full recording must have a distinct path from the explicitly marked clip.
        val full = resolve(song = qishui.copy(durationMs = 30000)) { request ->
            200 to when (request.url.encodedPath) {
                "/luna/track" -> clip.replace("\"video_model_type\":1", "\"video_model_type\":2")
                "/luna/h5/track_v2" -> track("flac", "lossless").replace("/lossless", "/full.flac")
                else -> "{}"
            }
        }
        assertEquals(198000L, full.song?.durationMs)
        assertEquals("$media/full.flac", full.song?.remoteStreamUrl)
    }

    private fun videoRow(main: String, backup: String? = null, marked: Boolean = false): String {
        val alias = backup?.let { ""","backup_url":"$media/$it"""" }.orEmpty()
        val flag = if (marked) ""","is_preview":true""" else ""
        return """{"main_url":"$media/$main"$alias$flag,"video_meta":{"codec_type":"flac","quality":"lossless","size":4321}}"""
    }

    private fun clipTrack(vararg rows: String, info: Boolean = false): String {
        val link = if (info) """"url_player_info":"https://player.douyinvod.com/info",""" else ""
        return """{"status_code":0,"track":{"id":"82001","duration":30000},"track_player":{
            $link "video_model_type":1,"video_model":{"video_duration":30,"video_list":[${rows.joinToString()}]}}}"""
    }

    private suspend fun assertPreviewResponses(vararg responses: Pair<String, String>) {
        val fixtures = responses.toMap()
        val result = resolve(song = qishui.copy(durationMs = 0)) { request ->
            200 to (fixtures[request.url.encodedPath] ?: "{}")
        }
        assertNull(fixtures.toString(), result.song)
        assertEquals("该曲目当前仅提供试听片段，不支持离线下载", result.message)
    }

    @Test fun videoAliasesRejectBothRowOrders() = runBlocking {
        val marked = videoRow("A", marked = true)
        val pair = videoRow("B", "A")
        assertPreviewResponses("/luna/track" to clipTrack(marked, pair))
        assertPreviewResponses("/luna/track" to clipTrack(pair, marked))
    }

    @Test fun playerInfoAliasesRejectBothRowOrders() = runBlocking {
        val fields = """"Format":"flac","Quality":"lossless","Duration":30"""
        val marked = """{"MainPlayUrl":"$media/A","IsPreview":true,$fields}"""
        val pair = """{"MainPlayUrl":"$media/B","BackupPlayUrl":"$media/A",$fields}"""
        for (rows in listOf("$marked,$pair", "$pair,$marked")) {
            assertPreviewResponses("/luna/track" to clipTrack(info = true),
                "/info" to """{"Result":{"Data":{"PlayInfoList":[$rows]}}}""")
        }
    }

    @Test fun losslessAliasesRejectBothEndpointOrders() = runBlocking {
        val marked = clipTrack(videoRow("A", marked = true))
        for (pair in listOf(videoRow("B", "A"), videoRow("A", "B"))) {
            assertPreviewResponses("/luna/track" to marked, "/luna/h5/track_v2" to clipTrack(pair))
            assertPreviewResponses("/luna/track" to clipTrack(pair), "/luna/h5/track_v2" to marked)
        }
    }

    @Test fun latePlayerInfoPreviewInvalidatesTransitiveAliasesButKeepsIndependentTrack() = runBlocking {
        val result = resolve(song = qishui.copy(durationMs = 0)) { request ->
            200 to when (request.url.encodedPath) {
                "/luna/track" -> clipTrack(videoRow("full"), videoRow("C", "B"))
                "/luna/h5/track_v2" -> clipTrack(videoRow("B", "A"), info = true)
                "/info" -> """{"Result":{"Data":{"PlayInfoList":[{"MainPlayUrl":"$media/A?new","IsPreview":true,
                    "Format":"flac","Quality":"lossless","Duration":30}]}}}"""
                else -> "{}"
            }
        }
        assertEquals("$media/full", result.song?.remoteStreamUrl)
        assertEquals(PlaybackQuality.LOSSLESS, result.song?.resolvedPlaybackQuality)
    }

    @Test fun previewRowPreservesFullDurationAndBlocksReusedMediaAcrossEndpoints() = runBlocking {
        val preview = track("flac", "lossless", 30, extra = ""","is_preview":true""")
        val clip = track("flac", "lossless", 30, millis = 30000)
        for ((first, later) in listOf(
            preview to clip,
            preview to clip.replace("/lossless", "/another"),
            preview.replace("198000", "30000") to clip.replace("/lossless", "/lossless?token=new"),
            preview to track("flac", "lossless", millis = 0),
            clip.replace("\"video_model_type\":1", "\"video_model_type\":2") to track("flac", "lossless"),
            preview.replace("\"main_url\"", """"backup_url":"$media/backup","main_url"""") to
                track("flac", "lossless").replace("/lossless", "/backup?new=1"),
        )) {
            val result = resolve(song = qishui.copy(durationMs = 0)) { request ->
                200 to when (request.url.encodedPath) {
                    "/luna/track" -> first
                    "/luna/h5/track_v2" -> later
                    else -> "{}"
                }
            }
            assertNull(later, result.song)
            assertEquals("该曲目当前仅提供试听片段，不支持离线下载", result.message)
        }
        val replay = resolve(song = qishui.copy(durationMs = 0)) { request ->
            200 to when (request.url.encodedPath) {
                "/luna/track" -> preview.replace("198000", "30000")
                "/luna/h5/track_v2" -> clip
                else -> track("flac", "lossless", 30, millis = 0).replace("/lossless", "/other")
            }
        }
        assertNull(replay.song)
    }

    @Test fun confirmedDurationSurvivesEvenWhenFirstResponseIsEncrypted() = runBlocking {
        val result = resolve(song = qishui.copy(durationMs = 0)) { request ->
            200 to if (request.url.encodedPath == "/luna/track") track(extra = ""","encrypt":true""")
                else track("flac", "lossless", 30, millis = 30000)
        }
        assertNull(result.song)
    }

    @Test fun transportAndMalformedResponsesAreNotReportedAsPermissionDenials() = runBlocking {
        assertEquals("汽水音乐连接失败，请稍后重试", resolve { throw java.io.IOException("offline") }.message)
        assertEquals("汽水音乐返回的播放资料不完整，请重试", resolve { 200 to "{" }.message)
        assertEquals("汽水音乐播放地址获取失败（HTTP 503）", resolve { 503 to "" }.message)
    }

    @Test fun encryptedAndIncompleteStreamsRemainDistinctAndNeverCreateSessions() = runBlocking {
        for (input in listOf(track(extra = ""","encrypt_info":{"spade_a":"x"}"""),
            track(extra = ""","encrypt_info":{"kid":"x"}"""), track(player = """"spade_a":"x","""),
            track().replace("\"video_duration\"", """"encrypt":true,"video_duration""""))) {
            val failure = resolve { 200 to input }
            assertNull(failure.song)
            assertEquals("该曲目当前仅提供加密在线流，不支持离线下载", failure.message)
        }
        for (input in listOf(track(duration = 60), track(duration = 209), track(extra = ""","is_preview":true"""))) {
            val failure = resolve { 200 to input }
            assertNull(failure.song)
            assertEquals("该曲目当前仅提供试听片段，不支持离线下载", failure.message)
        }
        for (seconds in listOf(75, 76)) {
            val result = resolve(song = qishui.copy(durationMs = 0)) { 200 to track(duration = seconds, millis = 0) }
            assertEquals(seconds > 75, result.song != null)
        }
        assertNull(resolve { 200 to track(duration = 60, millis = 60_000) }.song)
        val placeholder = resolve { 200 to track(extra = ""","encrypt_info":{"spade_a":"","encrypt":false}""") }
        assertEquals(PlaybackQuality.STANDARD, placeholder.song?.resolvedPlaybackQuality)
        assertNull(resolve(PlaybackQuality.STANDARD) { 200 to track("flac", "lossless") }.song)
    }

    @Test fun dedicatedDenialsRetryOnceWithFreshPrimaryAuthority() = runBlocking {
        for (song in listOf(qq, qishui)) {
            val seen = mutableListOf<String?>()
            var dedicated = true
            fun snapshot(): RemoteMusicRepository.PlaybackResolutionSnapshot {
                val cookie = if (dedicated) "dedicated" else "primary"
                val auth = PlaybackAuthorizationScope("42", cookie, null, true, null, null, dedicated)
                val key = PlaybackRequestIdentity(song, requested, true, auth)
                return RemoteMusicRepository.PlaybackResolutionSnapshot(key, "42", cookie, null, "gen", false, null, dedicated)
            }
            val grant = resolveGrantedDownload({ snapshot() }, {
                assertTrue(it.dedicated)
                dedicated = false
            }) { snap ->
                seen += snap.primaryCookie
                val result = if (song.source == MusicSource.QQ) vkey(uin = if (snap.dedicated) "0" else "42")
                else resolve(cookie = snap.primaryCookie) { req ->
                    assertEquals(snap.primaryCookie, req.header("Cookie"))
                    if (snap.dedicated) 401 to "" else 200 to track("flac", "lossless")
                }
                if (result.sessionExpired) null else ResolvedDownloadMedia(song.source, result.song!!.remoteStreamUrl!!,
                    "flac", PlaybackQuality.LOSSLESS, 0)
            }
            assertEquals(listOf("dedicated", "primary"), seen)
            assertEquals(snapshot().identity, grant.identity)
        }
    }

    @Test fun expiredReplyCannotRevokeOrRetryAnAlreadyReplacedDedicatedAccount() = runBlocking {
        var generation = "first"
        var calls = 0
        var expirations = 0
        val result = runCatching {
            resolveGrantedDownload(capture = {
                val scope = PlaybackAuthorizationScope("42", "same-cookie", null, true, null, null,
                    dedicated = true, platformCredentialGeneration = generation)
                RemoteMusicRepository.PlaybackResolutionSnapshot(PlaybackRequestIdentity(qq, requested, true, scope),
                    "42", "same-cookie", null, generation, false, null, true)
            }, expire = { expirations++ }) {
                calls++
                generation = "second"
                null
            }
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(1, calls)
        assertEquals(0, expirations)
    }

    @Test fun neteaseStillRequiresAnExactSuccessfulNonTrialTrack() {
        val endpoint = MusicSourceApi::class.java.declaredMethods.single { it.name == "playbackUrl" }
            .getAnnotation(retrofit2.http.POST::class.java)
        assertEquals("api/song/enhance/player/url/v1", endpoint?.value)
        val full = NeteasePlaybackData(id = 7, code = 200, url = "https://fixture.invalid/song.flac")
        assertTrue(full.isFullDownloadFor(7))
        assertFalse(full.copy(freeTrialInfo = NeteaseFreeTrialInfo(end = 30000)).isFullDownloadFor(7))
        assertFalse(full.copy(id = 8).isFullDownloadFor(7))
        assertFalse(full.copy(code = 403).isFullDownloadFor(7))
        assertFalse(full.copy(url = "").isFullDownloadFor(7))
    }
}
