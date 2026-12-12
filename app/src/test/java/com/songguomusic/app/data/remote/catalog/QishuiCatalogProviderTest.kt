package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.cache.MetadataSnapshotFiles
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogAlbumDetail
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.parseQishuiSongSearchPage
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QishuiCatalogProviderTest {
    @get:Rule val temporary = TemporaryFolder()
    private val source = MusicSource.QISHUI
    private val artist = CatalogArtist(source, "922337203685477580812", "导航歌手")
    private val album = CatalogAlbum(source, "922337203685477580813", "导航专辑")
    private val rawArtist = """{"id":${artist.id},"name":"歌手甲","url_avatar":{"url":"https://art.invalid/a.jpg"},
        "count_tracks":2,"count_albums":1,"artist_profile":{"intro":"平台简介","alias":["别名"]}}"""
    private val rawAlbum = """{"id":${album.id},"name":"同源专辑","artists":[$rawArtist],"count_tracks":2,
        "release_date":1446739200,"url_cover":{"url":"https://art.invalid/b.jpg"},"intro":"专辑资料"}"""

    private fun track(id: String) = """{"id":$id,"name":"曲目$id","duration":216973,"artists":[$rawArtist],
        "media_type":"track","album":$rawAlbum,"vid":"media-token","preview":{"url":"https://media.invalid/preview"}}"""

    private fun withHttp(reply: (Request) -> String, verify: suspend (CatalogHttp, List<Request>) -> Unit) {
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(reply(request).toResponseBody()).build()
        }.build()
        try {
            runBlocking { verify(CatalogHttp(client, Json), requests) }
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    private fun fixture(reply: (Request) -> String, verify: suspend (QishuiCatalogProvider, List<Request>) -> Unit) =
        withHttp(reply) { http, requests -> verify(QishuiCatalogProvider(http), requests) }

    private fun recording(id: String) = Song(1, "目录曲目", "", "", 0, 0, null, 0, 0, source, id)

    private suspend fun unavailable(block: suspend () -> Any?): CatalogLoadException {
        try {
            block()
            throw AssertionError("Expected an unavailable catalog result")
        } catch (error: CatalogLoadException) {
            return error
        }
    }

    @Test fun artistAndAlbumKeepExactIdsCreditsFieldsAndTrackOrderWithoutTransport() = fixture({ request ->
        if (request.url.encodedPath.contains("/artists/")) """{"status_info":{},"artist_info":$rawArtist}"""
        else """{"status_info":{},"album_info":$rawAlbum,"tracks":[${track("46")},${track("25")}]}"""
    }) { provider, requests ->
        val profile = provider.getArtist(artist)
        assertEquals(artist.id, profile.artist.id)
        assertEquals("歌手甲", profile.artist.name)
        assertEquals("平台简介", profile.description)
        assertEquals(listOf("别名"), profile.artist.aliases)
        assertEquals(2, profile.artist.songCount)
        assertEquals(1, profile.artist.albumCount)
        assertEquals("https://art.invalid/a.jpg", profile.artist.artworkUrl)
        val detail = provider.getAlbum(album)
        assertEquals(album.id, detail.album.id)
        assertEquals("同源专辑", detail.album.name)
        assertEquals(artist.id, detail.album.artists.single().id)
        assertEquals("2015-11-06", detail.album.releaseDate)
        assertEquals("https://art.invalid/b.jpg", detail.album.artworkUrl)
        assertEquals(2, detail.songs.total)
        assertEquals(listOf("46", "25"), detail.songs.items.map(Song::remoteId))
        val song = detail.songs.items.first()
        assertEquals("QISHUI:46", song.stableKey)
        assertEquals(216973L, song.durationMs)
        assertNull(song.path)
        assertNull(song.remoteStreamUrl)
        assertNull(song.externalPlaybackUri)
        assertTrue(song.remoteHeaders.isEmpty())
        assertTrue(song.platformData.isEmpty())
        assertEquals(listOf("25"), provider.getAlbumSongs(album, 1, 1).items.map(Song::remoteId))
        assertEquals("/luna/pc/artists/${artist.id}", requests.first().url.encodedPath)
        assertEquals(setOf("ignore_tracks"), requests[1].url.queryParameterNames)
        for (request in requests) {
            assertEquals("GET", request.method)
            assertEquals("api.qishui.com", request.url.host)
            assertEquals("SongguoMusic", request.header("User-Agent"))
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
            assertTrue(request.url.queryParameterNames.none { it in setOf("aid", "device_id", "iid", "app_name") })
        }
    }

    @Test fun publicRepositoryLoadsAllFiveDetailsAndRestoresOnlyAnonymousSnapshots() = fixture({ request ->
        when (request.url.encodedPath) {
            "/luna/pc/artists/${artist.id}" -> """{"status_info":{},"artist_info":$rawArtist}"""
            "/luna/pc/artists/${artist.id}/tracks" -> """{"tracks":[${track("46")}],"has_more":false}"""
            "/luna/pc/artists/${artist.id}/albums" -> """{"albums":[$rawAlbum],"has_more":false}"""
            "/luna/pc/albums/${album.id}" -> """{"status_info":{},"album_info":$rawAlbum,"tracks":[${track("46")},${track("25")}]}"""
            else -> """{"status_info":{"status_code":400}}"""
        }
    }) { provider, requests ->
        val directory = temporary.newFolder("public-catalog")
        fun files() = MetadataSnapshotFiles(directory, Json, maximumFiles = 16)
        fun repository() = MusicCatalogRepository(listOf(provider), CatalogMetadataCache(files(), Json))
        val key = Json.encodeToString(CatalogMetadataChange(source, CatalogMetadataKind.ALBUM, album.id))
        val privateCopy = CatalogMetadataPayload(album = CatalogAlbumDetail(album.copy(name = "账号库快照"), CatalogPage(emptyList())))
        files().write(source.name, "private-test-account", key, privateCopy, CatalogMetadataPayload.serializer())
        suspend fun readPublic(repo: MusicCatalogRepository): CatalogAlbumDetail {
            val detail = repo.getAlbum(album)
            assertEquals("同源专辑", detail.album.name)
            assertEquals(listOf("46", "25"), detail.songs.items.map(Song::remoteId))
            assertEquals("25", repo.getAlbumSongs(album, offset = 1, limit = 1).items.single().remoteId)
            assertEquals(artist.id, repo.getArtist(artist).artist.id)
            assertEquals("46", repo.getArtistSongs(artist).items.single().remoteId)
            assertEquals(album.id, repo.getArtistAlbums(artist).items.single().id)
            return detail
        }
        val first = repository()
        val live = readPublic(first)
        assertEquals(5, requests.size)
        assertSame(live, first.getAlbum(album))
        assertEquals(live, readPublic(repository()))
        assertEquals(5, requests.size)
        assertEquals(privateCopy, files().read(source.name, "private-test-account", key, CatalogMetadataPayload.serializer())?.value)
        assertEquals(live, files().read(source.name, "anonymous-public-v1", key, CatalogMetadataPayload.serializer())?.value?.album)
    }

    @Test fun accountGroupIdsForeignSourcesAndInvalidPublicKeysCannotLoadOrRestoreCatalogRows() = runBlocking {
        val metadata = CatalogMetadataCache()
        val key = CatalogMetadataChange(source, CatalogMetadataKind.ALBUM, album.id)
        val invalid = listOf(key.copy(referenceId = "song-library:album:${album.id}"), key.copy(referenceId = "0"),
            key.copy(referenceId = "-12"), key.copy(referenceId = " 123"), key.copy(referenceId = "1".repeat(33)),
            key.copy(secondaryId = "private-test-account"), key.copy(source = MusicSource.PLUGIN), key.copy(source = MusicSource.LOCAL),
            key.copy(offset = -1), key.copy(limit = 51))
        for (entry in invalid) {
            try {
                metadata.read(entry, 300_000, force = false) { throw AssertionError("Invalid key reached the loader") }
                throw AssertionError("Invalid key reached the cache")
            } catch (_: IllegalArgumentException) {
                // Reject the key before consulting a snapshot or starting a provider request.
            }
        }
    }

    @Test fun shareCreditsUseTheSelectedRecordingAndReportUnidentifiedCollaborators() = fixture({
        """{"seo_track":{"track":{"id":998,"artists":[$rawArtist,{"id":0,"name":"未识别合作歌手"}],"album":$rawAlbum}},
            "artist_tracks":[${track("996")}],"track_player":{"url":"https://media.invalid/forbidden"}}"""
    }) { provider, requests ->
        val song = recording("998")
        val credits = provider.resolveSongReferences(song)
        assertEquals(listOf(artist.id), credits.artists.map(CatalogArtist::id))
        assertFalse(credits.artistsComplete)
        assertEquals(album.id, credits.album?.id)
        assertEquals("beta-luna.douyin.com", requests.single().url.host)
        assertEquals(setOf("track_id", "id"), requests.single().url.queryParameterNames)
        assertEquals("998", requests.single().url.queryParameter("track_id"))
        assertNull(song.externalPlaybackUri)
        assertEquals("QISHUI:998", song.stableKey)
        unavailable { provider.resolveSongReferences(recording("996")) }
    }

    @Test fun artistPaginationPreservesOpaqueCursorsAndAlsoResumesInsideANativePage() {
        val token = "922337203685477580845/+="
        fixture({ request ->
            if (request.url.queryParameter("cursor").isNullOrEmpty())
                """{"status_info":{},"tracks":[${track("29")},${track("22")}],"has_more":true,"next_cursor":"$token"}"""
            else """{"status_info":{},"tracks":[${track("74")}],"has_more":false,"next_cursor":391}"""
        }) { provider, requests ->
            val first = provider.getArtistSongs(artist, 0, 1)
            assertEquals("29", first.items.single().remoteId)
            assertEquals(1, first.nextOffset)
            val second = provider.getArtistSongs(artist, first.nextOffset!!, 1)
            assertEquals("22", second.items.single().remoteId)
            assertEquals(2, second.nextOffset)
            assertEquals(1, requests.size)
            val last = provider.getArtistSongs(artist, second.nextOffset!!, 1)
            assertEquals("74", last.items.single().remoteId)
            assertEquals(3, last.total)
            assertNull(last.nextOffset)
            assertEquals(listOf("", token), requests.map { it.url.queryParameter("cursor") })
            assertEquals("0", requests.last().url.queryParameter("sort_type"))
        }
    }

    @Test fun emptyNativePagesCanAdvanceAndATemporarilyRepeatingCursorCanBeRetried() {
        var platformRecovered = false
        fixture({ request ->
            when (request.url.queryParameter("cursor")) {
                "" -> """{"tracks":[${track("54")}],"has_more":true,"next_cursor":"middle"}"""
                "middle" -> """{"tracks":[],"has_more":true,"next_cursor":"last"}"""
                else -> if (platformRecovered) """{"tracks":[${track("77")}],"has_more":false}"""
                    else """{"tracks":[${track("75")}],"has_more":true,"next_cursor":"last"}"""
            }
        }) { provider, requests ->
            assertEquals(1, provider.getArtistSongs(artist, 0, 30).nextOffset)
            unavailable { provider.getArtistSongs(artist, 1, 30) }
            platformRecovered = true
            val recovered = provider.getArtistSongs(artist, 1, 30)
            assertEquals("77", recovered.items.single().remoteId)
            assertEquals(2, recovered.total)
            assertNull(recovered.nextOffset)
            assertEquals(listOf("", "middle", "last", "last"), requests.map { it.url.queryParameter("cursor") })
        }
    }

    @Test fun laterAlbumPageRestoresFromTheServerCursorAfterProcessRestart() = fixture({ request ->
        if (request.url.queryParameter("cursor").isNullOrEmpty())
            """{"status_info":{},"albums":[$rawAlbum],"has_more":true,"next_cursor":"53"}"""
        else """{"status_info":{},"albums":[{"id":55,"name":"第二张"}],"next_cursor":"69"}"""
    }) { provider, requests ->
        val result = provider.getArtistAlbums(artist, 1, 30)
        assertEquals("55", result.items.single().id)
        assertEquals(2, result.total)
        assertNull(result.nextOffset)
        assertEquals(listOf("", "53"), requests.map { it.url.queryParameter("cursor") })
        assertTrue(requests.all { it.url.queryParameter("sort_type") == null })
    }

    @Test fun deniedMismatchedMalformedAndRepeatingPagesNeverBecomeSuccessfulReads() = fixture({ request ->
        when {
            request.url.encodedPath.endsWith("/albums") ->
                """{"status_info":{},"albums":[$rawAlbum],"has_more":true,"next_cursor":"7"}"""
            request.url.encodedPath.endsWith("/tracks") -> """{"status_info":{},"extra":{"empty_search":1},"tracks":[]}"""
            request.url.encodedPath.contains("/albums/") -> """{"album_info":{"id":1,"name":"其他专辑"},"tracks":[]}"""
            else -> """{"status_info":{"status_code":13},"artist_info":$rawArtist}"""
        }
    }) { provider, requests ->
        unavailable { provider.getArtist(artist) }
        unavailable { provider.getAlbum(album) }
        unavailable { provider.getArtistSongs(artist, 0, 10) }
        unavailable { provider.getArtistAlbums(artist, 1, 10) }
        val before = requests.size
        unavailable { provider.getArtist(artist.copy(source = MusicSource.QQ)) }
        unavailable { provider.getAlbum(album.copy(id = "../private")) }
        assertEquals(before, requests.size)
        assertTrue(unavailable { provider.searchAlbums("测试", 0, 10) }.message.orEmpty().contains("13"))
        assertTrue(unavailable { provider.searchArtists("测试", 0, 10) }.message.orEmpty().contains("13"))
        assertEquals(listOf("/luna/pc/search/album", "/luna/pc/search/artist"), requests.drop(before).map { it.url.encodedPath })
    }

    @Test fun publicKeywordSearchKeepsArtistAndAlbumIdsAndEachScreensOwnNativeCursor() = withHttp({ request ->
        val cursor = request.url.queryParameter("cursor")
        when (request.url.encodedPath) {
            "/luna/pc/search/artist" -> if (cursor == "0") """{"result_groups":[{"id":"artists","has_more":true,
                "next_cursor":"下一页 +/","data":[{"entity":{"track":{"id":1}}},{"entity":{"artist":$rawArtist}},{"entity":{"artist":$rawArtist}}]}]}"""
                else """{"result_groups":[{"id":"artists","has_more":false,"data":[{"entity":{"artist":{"id":42,"name":"第二位歌手"}}}]}]}"""
            "/luna/pc/search/album" -> """{"data":{"result_groups":[{"id":"albums","data":[{"entity":{"album":$rawAlbum}}],"has_more":false}]}}"""
            else -> throw AssertionError("Unexpected request for category search")
        }
    }) { http, requests ->
        val repo = MusicCatalogRepository(listOf(QishuiCatalogProvider(http)))
        val home = QishuiCatalogSearch(http)
        val standalone = QishuiCatalogSearch(http)
        val first = repo.searchArtists(source, "公开目录", 0, 20, home)
        val record = repo.searchAlbums(source, "公开目录", 0, 20, home).items.single()
        val other = repo.searchArtists(source, "公开目录", 0, 20, standalone)
        assertEquals(artist.id, first.items.single().id)
        assertEquals("歌手甲", first.items.single().name)
        assertEquals("https://art.invalid/a.jpg", first.items.single().artworkUrl)
        assertEquals(listOf("别名"), first.items.single().aliases)
        assertEquals(source, record.source)
        assertEquals(album.id, record.id)
        assertEquals(artist.id, record.artists.single().id)
        assertEquals("2015-11-06", record.releaseDate)
        assertEquals("https://art.invalid/b.jpg", record.artworkUrl)
        assertEquals("42", repo.searchArtists(source, "公开目录", requireNotNull(first.nextOffset), 20, home).items.single().id)
        assertEquals("42", repo.searchArtists(source, "公开目录", requireNotNull(other.nextOffset), 20, standalone).items.single().id)
        assertEquals(listOf("0", "0", "0", "下一页 +/", "下一页 +/"), requests.map { it.url.queryParameter("cursor") })
        val nativeIds = requests.map { UUID.fromString(it.url.queryParameter("search_id")) }
        assertEquals(3, nativeIds.take(3).distinct().size)
        assertEquals(nativeIds[0], nativeIds[3])
        assertEquals(nativeIds[2], nativeIds[4])
        for (request in requests) {
            assertEquals("GET", request.method)
            assertEquals("api.qishui.com", request.url.host)
            assertEquals("SongguoMusic", request.header("User-Agent"))
            assertEquals("公开目录", request.url.queryParameter("q"))
            assertEquals("input", request.url.queryParameter("search_method"))
            assertEquals(setOf("q", "cursor", "search_id", "search_method", "debug_params", "from_search_id", "search_scene"), request.url.queryParameterNames)
            assertNull(request.header("Cookie"))
            assertNull(request.header("Authorization"))
        }
    }

    @Test fun withheldCategoriesCanShowOnlyMatchingPreviouslyReadRecordingCreditsWithoutAnotherRequest() = fixture({ request ->
        if (request.url.encodedPath.endsWith("seo_track")) """{"seo_track":{"track":{"id":998,"artists":[$rawArtist],"album":$rawAlbum}},
            "artist_tracks":[{"id":22,"artists":[{"id":25,"name":"推荐歌手"}]}]}"""
        else when (request.url.queryParameter("q")) {
            "服务拒绝" -> """{"status_info":{"status_code":13},"extra":{"empty_search":1}}"""
            "无匹配" -> """{"result_groups":[]}"""
            else -> """{"status_info":{},"extra":{"empty_search":1}}"""
        }
    }) { provider, requests ->
        val repo = MusicCatalogRepository(listOf(provider))
        assertTrue(repo.matchingQishuiSongCredits("歌手甲").artists.isEmpty())
        assertTrue(unavailable { repo.searchArtists(source, "歌手甲") } is QishuiSearchResultsWithheld)
        repo.resolveSongReferences(recording("998"))
        unavailable { repo.resolveSongReferences(recording("999")) }
        val count = requests.size
        assertEquals(artist.id, repo.matchingQishuiSongCredits("歌手甲").artists.single().id)
        assertEquals(artist.id, repo.matchingQishuiSongCredits("别名").artists.single().id)
        assertEquals(album.id, repo.matchingQishuiSongCredits("同源专辑").albums.single().id)
        assertTrue(repo.matchingQishuiSongCredits("歌手甲").albums.isEmpty())
        assertTrue(repo.matchingQishuiSongCredits("推荐歌手").artists.isEmpty())
        assertTrue(repo.matchingQishuiSongCredits("目录曲目").albums.isEmpty())
        assertEquals(count, requests.size)
        assertTrue(unavailable { repo.searchAlbums(source, "同源专辑") } is QishuiSearchResultsWithheld)
        val denied = unavailable { repo.searchArtists(source, "服务拒绝") }
        assertFalse(denied is QishuiSearchResultsWithheld)
        assertTrue(denied.message.orEmpty().contains("13"))
        assertTrue(repo.searchAlbums(source, "无匹配").items.isEmpty())
        assertEquals(count + 4, requests.size)
        assertEquals("/luna/pc/sug", requests[count + 1].url.encodedPath)
    }

    @Test fun explicitForeignSourceOrMediaCannotBecomeASelectableQishuiRecording() {
        val root = Json.parseToJsonElement("""{"data":{"list":[
            {"source":"qishui","media_type":"music","item_id":922337203685477580812,"title":"正确"},
            {"source":"other","media_type":"music","item_id":33,"title":"异源同名"},
            {"source":"qishui","media_type":"video","item_id":47,"title":"视频"}
        ],"has_more":false}}""").jsonObject
        val songs = parseQishuiSongSearchPage(root, 0, 20).items
        assertEquals(listOf("922337203685477580812"), songs.map(Song::remoteId))
        assertNull(songs.single().externalPlaybackUri)
    }
}
