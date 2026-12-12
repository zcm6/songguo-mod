package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.qqSongIdentifiers
import kotlinx.coroutines.CancellationException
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPublicPlaylistTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun rpc(data: String) = """{"code":0,"req":{"code":0,"data":$data}}"""
    private fun search(rows: String, meta: String) = rpc("""{"body":{"songlist":{"list":[$rows]}},"meta":$meta}""")
    private fun playlist(id: Int) = """{"dissid":$id,"dissname":"歌单 $id"}"""
    private fun song(id: Int) = """{"id":$id,"mid":"00Track$id","name":"歌曲 $id"}"""
    private fun document(rows: String, fields: String) =
        """{"code":0,"cdlist":[{"disstid":"700","dissname":"公开歌单",$fields"songlist":[$rows]}]}"""
    private fun songPage(rows: String, fields: String) = rpc("""{$fields"songlist":[$rows]}""")

    private class Service(vararg responses: String) {
        val requests = mutableListOf<Request>()
        private val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val text = responses.getOrNull(requests.size) ?: """{"code":-1}"""
            requests += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val provider = QqCatalogProvider(CatalogHttp(client, Json))

        fun assertAnonymousCatalogHeaders() {
            for (request in requests) {
                assertEquals("https://y.qq.com/", request.header("Referer"))
                assertNull(request.header("Cookie"))
            }
        }

        fun assertAppHeaders() {
            for (request in requests) {
                assertEquals("SongguoMusic/${BuildConfig.VERSION_NAME}", request.header("User-Agent"))
                assertNull(request.header("Referer"))
                assertNull(request.header("Origin"))
                assertNull(request.header("Cookie"))
            }
        }

        fun payload(index: Int): JsonObject {
            val buffer = Buffer()
            requireNotNull(requests[index].body).writeTo(buffer)
            return Json.parseToJsonElement(buffer.readUtf8()).jsonObject
        }
    }

    @Test fun searchUsesTheAnonymousPlaylistCategoryAndReturnsRestorableReadOnlyResults() = runBlocking {
        val row = """{"dissid":"9000000007","dissname":"<em>清晨</em> &amp; 吉他","imgurl":"//y.gtimg.cn/cover",
            "song_count":"18","creator":{"name":"林 &amp; 海"},"introduction":"琴房"}"""
        val service = Service(search("$row,{},${playlist(7)}", """{"sum":5,"nextpage":2}"""),
            search("${playlist(6)},${playlist(5)}", """{"sum":5,"nextpage":0}"""))
        val result = service.provider.searchPlaylists("  清晨  ", 0, 3)
        assertEquals(listOf("9000000007", "7"), result.items.map { it.id })
        assertEquals(3, result.nextOffset)
        assertEquals(5, result.total)
        val first = result.items.first()
        assertEquals("清晨 & 吉他", first.name)
        assertEquals("林 & 海", first.creatorName)
        assertEquals("https://y.gtimg.cn/cover", first.artworkUrl)
        assertEquals(18, first.trackCount)
        assertEquals(mapOf("description" to "琴房"), first.platformData)
        assertEquals(-1, result.items.last().trackCount)
        assertTrue(result.items.all { it.source == MusicSource.QQ && !it.writable && !it.owned && !it.favorite })
        val last = service.provider.searchPlaylists("清晨", requireNotNull(result.nextOffset), 3)
        assertEquals(listOf("6", "5"), last.items.map { it.id })
        assertNull(last.nextOffset)
        assertEquals(2, service.requests.size)
        service.assertAnonymousCatalogHeaders()
        service.requests.forEachIndexed { index, request ->
            assertEquals("POST", request.method)
            assertEquals("https://u.y.qq.com/cgi-bin/musicu.fcg", request.url.toString())
            assertNull(request.header("Cookie"))
            assertEquals(json("""{"ct":19,"cv":1859,"uin":0}"""), service.payload(index)["comm"])
            val call = service.payload(index).getValue("req").jsonObject
            assertEquals("music.search.SearchCgiService", call.qqText("module"))
            assertEquals("DoSearchForQQMusicMobile", call.qqText("method"))
            assertEquals(json("""{"query":"清晨","page_num":${index + 1},"num_per_page":3,"search_type":3}"""), call["param"])
        }
    }

    @Test fun mobileArtistAlbumAndPlaylistSearchSupportRealArrayBodiesAndMinusOneNextPage() = runBlocking {
        val artistPayload = rpc("""{
            "body":{"singer":[{"singerID":4558,"singerMID":"0025NhlN2yWrP4","singerName":"周杰伦","songNum":1012,"albumNum":43}]},
            "meta":{"sum":1,"nextpage":-1}
        }""")
        val albumPayload = rpc("""{
            "body":{"item_album":[{"id":87495226,"albummid":"0041WVfh2vtlJE","name":"太阳之子","singer":"<em>周杰伦</em>","publish_date":"2026-03-25","song_num":13,"pmid":"0041WVfh2vtlJE_1"}]},
            "meta":{"sum":1,"nextpage":-1}
        }""")
        val playlistPayload = rpc("""{
            "body":{"item_songlist":[{"dissid":"7039749142","dissname":"百听不厌的<em>周杰伦</em>","logo":"http://qpic.y.qq.com/a/300","nickname":"今晚月色很美","songnum":99,"subhead":"介绍"}]},
            "meta":{"sum":1,"nextpage":-1}
        }""")
        val service = Service(artistPayload, albumPayload, playlistPayload)
        val artists = service.provider.searchArtists("周杰伦", 0, 20)
        assertEquals(listOf("0025NhlN2yWrP4"), artists.items.map { it.id })
        assertEquals("周杰伦", artists.items.single().name)
        assertNull(artists.nextOffset)
        val albums = service.provider.searchAlbums("周杰伦", 0, 20)
        assertEquals(listOf("0041WVfh2vtlJE"), albums.items.map { it.id })
        assertEquals("周杰伦", albums.items.single().artistName)
        assertEquals("2026-03-25", albums.items.single().releaseDate)
        assertEquals(13, albums.items.single().songCount)
        assertNull(albums.nextOffset)
        val playlists = service.provider.searchPlaylists("周杰伦", 0, 20)
        assertEquals(listOf("7039749142"), playlists.items.map { it.id })
        assertEquals("百听不厌的周杰伦", playlists.items.single().name)
        assertEquals(99, playlists.items.single().trackCount)
        assertEquals("介绍", playlists.items.single().platformData["description"])
        assertNull(playlists.nextOffset)
        service.assertAnonymousCatalogHeaders()
    }

    @Test fun sharedAnonymousRequestRejectsMalformedAndNonzeroStatusAtEveryLayer() {
        val cases = listOf(
            """{"code":0,"subcode":17,"req":{"code":0,"data":{}}}""",
            """{"code":0,"req":{"code":0,"subcode":{},"data":{}}}""",
            """{"code":0,"req":{"code":0,"data":{"subcode":-17}}}""",
            """{"code":0,"req":{"code":0,"data":{"code":"unknown"}}}""",
        )
        val service = Service(*cases.toTypedArray())
        repeat(cases.size) {
            assertThrows(CatalogLoadException::class.java) { runBlocking {
                service.provider.requestEnvelope("music.search.SearchCgiService", "DoSearchForQQMusicDesktop", json("{}"), json("{}"))
            } }
        }
        service.assertAppHeaders()
    }

    @Test fun shortPagesAndUnalignedOffsetsUseRemotePositionsEvenWhenRowsAreFiltered() {
        val raw = search("${playlist(3)},${playlist(7)},${playlist(7)},{}", """{"sum":31,"nextpage":3}""")
        val page = parseQqPublicPlaylistSearch(json(raw), 1, 4)
        assertEquals(listOf("7"), page.items.map { it.id })
        assertEquals(8, page.nextOffset)
        val short = parseQqPublicPlaylistSearch(json(search(playlist(1), """{"sum":32}""")), 0, 20)
        assertEquals(20, short.nextOffset)
    }

    @Test fun emptySearchIsDistinctFromRefusalMalformedResultsAndAnUnusableCursor() = runBlocking {
        val service = Service(search("", """{"sum":0,"is_filter":0}"""))
        assertTrue(service.provider.searchPlaylists(" \t ", 0, 20).items.isEmpty())
        assertTrue(service.requests.isEmpty())
        val empty = service.provider.searchPlaylists("无人匹配", 0, 20)
        assertEquals(0, empty.total)
        assertFalse(empty.hasMore)
        val rejected = search("", """{"sum":0,"is_filter":-9}""")
        assertTrue(assertThrows(CatalogLoadException::class.java) {
            parseQqPublicPlaylistSearch(json(rejected), 0, 20)
        }.message.orEmpty().contains("限制"))
        for (body in listOf(
            rpc("""{"body":{"songlist":{"list":[]}}}"""), rpc("""{"body":{"song":{"list":[]}},"meta":{"sum":0}}"""),
            search("", """{"sum":2}"""), search("{}", """{"sum":1}"""), search(playlist(1), """{"sum":"bad"}"""),
            search(playlist(1), """{"sum":100,"nextpage":1}"""), search(playlist(1), """{"sum":99,"nextpage":0}"""),
            search(playlist(1), """{"sum":25,"nextpage":9}"""),
            """{"code":0,"req":{"code":0,"subcode":1000,"data":{"body":{"songlist":{"list":[]}},"meta":{"sum":0}}}}""",
        )) assertThrows(CatalogLoadException::class.java) { parseQqPublicPlaylistSearch(json(body), 0, 20) }
    }

    @Test fun publicDetailUsesOnlyTheSelectedGlobalIdAndKeepsQqSongMetadataAndOrder() = runBlocking {
        val paid = """{"songid":81,"songmid":"003TrackPaid","songname":"歌二","strMediaMid":"000FileA",
            "albummid":"001AlbumA","albumname":"专辑","playtime":196,"pay":{"payplay":1}}"""
        val free = """{"songInfo":{"id":17,"mid":"003TrackFree","name":"歌一","pay":{"pay_play":0,"pay_down":1}}}"""
        val service = Service(document("$paid,$free", """"songnum":2,"nickname":"小林","logo":"http://y.gtimg.cn/playlist","desc":"录音", """))
        val (meta, songs) = service.provider.publicPlaylist("700")
        assertEquals("700", meta.id)
        assertEquals("公开歌单", meta.name)
        assertEquals("小林", meta.creatorName)
        assertEquals(2, meta.trackCount)
        assertEquals("https://y.gtimg.cn/playlist", meta.artworkUrl)
        assertEquals("录音", meta.platformData["description"])
        assertFalse(meta.owned)
        assertFalse(meta.writable)
        assertEquals(listOf(QqSongIdentifiers("81", "003TrackPaid"), QqSongIdentifiers("17", "003TrackFree")),
            songs.map { it.qqSongIdentifiers() })
        assertEquals("000FileA", songs[0].qqFileMid)
        assertEquals(196_000L, songs[0].durationMs)
        assertTrue(songs[0].remoteArtworkUrl.orEmpty().endsWith("001AlbumA.jpg"))
        assertEquals(listOf(true, false), songs.map { it.qqPlaybackPayFlag() })
        service.assertAnonymousCatalogHeaders()
        val request = service.requests.single()
        assertEquals("GET", request.method)
        assertEquals("c.y.qq.com", request.url.host)
        assertEquals("/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg", request.url.encodedPath)
        assertEquals("700", request.url.queryParameter("disstid"))
        assertEquals("1", request.url.queryParameter("new_format"))
        assertNull(request.header("Cookie"))
    }

    @Test fun confirmedEmptyPlaylistNeedsNoSecondReadAndInvalidRouteIdsNeverSendARequest() = runBlocking {
        val service = Service(document("", """"total_song_num":0,"""))
        for (invalid in listOf("profile:favorites", "chart:62", "0", "000700", "+700", "700&x=1", "9223372036854775808")) {
            assertThrows(CatalogLoadException::class.java) { runBlocking { service.provider.publicPlaylist(invalid) } }
        }
        assertTrue(service.requests.isEmpty())
        val (playlist, songs) = service.provider.publicPlaylist("700")
        assertEquals(0, playlist.trackCount)
        assertTrue(songs.isEmpty())
        assertEquals(1, service.requests.size)
    }

    @Test fun publicDocumentMustConfirmTheSelectedGlobalIdEvenForAnEmptyPlaylist() = runBlocking {
        val empty = document("", """"songnum":0,""")
        val missing = empty.replace("\"disstid\":\"700\",", "")
        val directoryOnly = empty.replace("\"disstid\"", "\"dirid\"")
        val canonicalAlias = empty.replace("\"disstid\"", "\"tid\"")
        val service = Service(missing, directoryOnly, canonicalAlias)
        repeat(2) { index ->
            assertThrows(CatalogLoadException::class.java) { runBlocking { service.provider.publicPlaylist("700") } }
            assertEquals(index + 1, service.requests.size)
        }
        assertEquals("700", service.provider.publicPlaylist("700").first.id)
        assertEquals(3, service.requests.size)
    }

    @Test fun aTruncatedPublicDocumentRestartsFromTheFirstRealPagedWindow() = runBlocking {
        val initial = document(song(3), """"total_song_num":3,""")
        val first = songPage("${song(2)},${song(3)}", """"dirinfo":{"tid":"700"},"total_song_num":3,"hasmore":1,""")
        val last = songPage(song(1), """"total_song_num":3,"hasmore":0,""")
        val service = Service(initial, first, last)
        val (meta, songs) = service.provider.publicPlaylist("700")
        assertEquals(listOf("00Track2", "00Track3", "00Track1"), songs.map { it.remoteId })
        assertEquals(3, meta.trackCount)
        assertEquals(3, service.requests.size)
        service.assertAnonymousCatalogHeaders()
        val firstWindow = service.payload(1).getValue("req").jsonObject
        assertEquals("music.srfDissInfo.DissInfo", firstWindow.qqText("module"))
        assertEquals("CgiGetDiss", firstWindow.qqText("method"))
        val params = (1..2).map { index ->
            val request = service.requests[index]
            assertEquals("u.y.qq.com", request.url.host)
            assertNull(request.header("Cookie"))
            assertEquals("0", service.payload(index).getValue("comm").jsonObject.qqText("uin"))
            service.payload(index).getValue("req").jsonObject.getValue("param").jsonObject
        }
        val windowSize = requireNotNull(params[0].qqText("song_num")).toInt()
        assertTrue(windowSize > 2)
        assertEquals(listOf("0", windowSize.toString()), params.map { it.qqText("song_begin") })
        assertTrue(params.all { it.qqText("disstid") == "700" && "enc_host_uin" !in it })
    }

    @Test fun refusalMissingSongsAndConflictingIdentityDoNotStartAnotherRead() {
        val valid = document(song(1), """"total_song_num":1,""")
        val refused = """{"code":0,"subcode":1}"""
        val documents = listOf(refused, valid.replace("\"code\":0", "\"code\":23"),
            valid.replace("\"code\":0", "\"code\":0,\"subcode\":-7"), valid.replace("\"700\"", "\"701\""),
            valid.replace("\"700\"", "\"700\",\"dissid\":701"), valid.replace("\"songlist\"", "\"other\""),
            document("", """"total_song_num":1,"""), document(song(1), ""),
            document(song(1), """"total_song_num":2,"hasmore":0,"""), document("{}", """"total_song_num":1,"""))
        val service = Service(*documents.toTypedArray())
        for ((index, document) in documents.withIndex()) {
            val error = assertThrows(CatalogLoadException::class.java) { runBlocking { service.provider.publicPlaylist("700") } }
            if (document == refused) assertEquals("QQ 音乐暂未提供这张歌单的曲目", error.message)
            assertEquals(index + 1, service.requests.size)
        }
        assertTrue(service.requests.all { it.method == "GET" })

        val truncated = document(song(1), """"total_song_num":2,""")
        val refusedPage = Service(truncated, """{"code":0,"req":{"code":0,"subcode":1}}""")
        val error = assertThrows(CatalogLoadException::class.java) { runBlocking { refusedPage.provider.publicPlaylist("700") } }
        assertEquals("QQ 音乐暂未提供这张歌单的曲目", error.message)
        assertEquals(2, refusedPage.requests.size)
    }

    @Test fun pagedReadRejectsRepeatedRowsChangedTotalsAndUnconfirmedPlaylistIdentity() {
        val initial = document(song(1), """"total_song_num":2,""")
        val first = songPage(song(1), """"dirinfo":{"id":700},"total_song_num":2,"hasmore":1,""")
        for (pages in listOf(
            listOf(songPage(song(1), """"dirinfo":{"id":701},"total_song_num":2,"hasmore":1,""")),
            listOf(songPage(song(1), """"total_song_num":2,"hasmore":1,""")),
            listOf(first, songPage(song(2), """"dirinfo":{"id":701},"total_song_num":2,"hasmore":0,""")),
            listOf(first, songPage(song(1), """"total_song_num":2,"hasmore":0,""")),
            listOf(first, songPage("", """"total_song_num":2,"hasmore":1,""")),
            listOf(songPage(song(1), """"dirinfo":{"id":700},"total_song_num":1,"hasmore":0,""")),
        )) {
            val service = Service(initial, *pages.toTypedArray())
            assertThrows(CatalogLoadException::class.java) { runBlocking { service.provider.publicPlaylist("700") } }
            assertEquals(pages.size + 1, service.requests.size)
        }
    }

    @Test fun realPublicDocumentAcceptsQqTruncatedLegacyDissidWhenDisstidMatches() = runBlocking {
        val realDocument = """{"code":0,"subcode":0,"cdlist":[{"disstid":"7039749142","dissid":7039749,"dissname":"百听不厌的周杰伦","total_song_num":1,"songlist":[${song(1)}]}]}"""
        val service = Service(realDocument)
        val (meta, songs) = service.provider.publicPlaylist("7039749142")
        assertEquals("7039749142", meta.id)
        assertEquals("百听不厌的周杰伦", meta.name)
        assertEquals(1, songs.size)
        service.assertAnonymousCatalogHeaders()
    }

    @Test fun cancellationFromAContinuationReadIsPropagated() {
        val cancelled = CancellationException("navigation changed")
        val initial = json(document(song(1), """"total_song_num":2,"""))
        val thrown = assertThrows(CancellationException::class.java) {
            runBlocking { readQqPublicPlaylist(700, initial) { _, _ -> throw cancelled } }
        }
        assertSame(cancelled, thrown)
    }
}
