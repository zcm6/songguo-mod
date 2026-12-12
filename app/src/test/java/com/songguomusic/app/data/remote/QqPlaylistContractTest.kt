package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.cache.favoriteIdentityKey
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.remote.catalog.qqHasPlaybackPayFlag
import com.songguomusic.app.util.KeyedRequestLanes
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPlaylistContractTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun track(text: String): Song = parseQqPlaylistSong(json(text), QqPlaylistSection.STANDARD)

    private val numeric = """{"songmid":"00042","songname":"Saved"}"""
    private val mid = """{"mid":"003TrackA","name":"Search"}"""
    private val both = """{"id":42,"mid":"003TrackA","name":"Directory"}"""
    private val other = """{"id":43,"mid":"003TrackB","name":"Other"}"""
    private val identifiers = QqSongIdentifiers("42", "003TrackA")

    @Test fun qqOrdinaryPlaylistKeepsItsOwnCoverWhenTrackMembershipChanges() {
        val metadata = PlatformPlaylist(MusicSource.QQ, "700", "Songs", artworkUrl = "directory-cover", writable = true)
        val first = track(both).copy(remoteArtworkUrl = "first-cover")
        val second = track(other).copy(remoteArtworkUrl = "second-cover")
        val added = metadata.withConfirmedSongs(listOf(first, second))
        val removed = added.withConfirmedSongs(listOf(second))
        assertEquals(2, added.trackCount)
        assertEquals(1, removed.trackCount)
        assertEquals("directory-cover", added.artworkUrl)
        assertEquals("directory-cover", removed.artworkUrl)
        assertEquals("directory-cover", removed.withConfirmedSongs(emptyList()).artworkUrl)

        val fallback = metadata.copy(artworkUrl = "").withConfirmedSongs(listOf(first, second))
        val next = fallback.withConfirmedSongs(listOf(second))
        assertEquals("first-cover", fallback.artworkUrl)
        assertEquals("second-cover", next.artworkUrl)
        assertEquals("", next.withConfirmedSongs(emptyList()).artworkUrl)
    }

    private fun favorites(rows: String, metadata: String = "") =
        """{"code":0,"data":{$metadata"songlist":[$rows]}}"""

    private fun standard(rows: String, metadata: String = "") =
        """{"code":0,"cdlist":[{"disstid":"700",$metadata"songlist":[$rows]}]}"""

    /** A duplicate request, an invented offset or one extra page is a test failure. */
    private inner class Pages(vararg responses: Pair<Int, String>) {
        private val expected = responses.toList()
        private var requests = 0

        suspend fun load(offset: Int, size: Int): JsonObject {
            val (expectedOffset, body) = expected.getOrNull(requests++)
                ?: throw AssertionError("Unexpected request at offset $offset")
            assertTrue(size > 0)
            assertEquals(expectedOffset, offset)
            return json(body)
        }

        fun assertComplete() = assertEquals(expected.size, requests)
    }

    private fun fails(action: suspend () -> Unit) {
        assertThrows(IllegalStateException::class.java) { runBlocking { action() } }
    }

    @Test fun cgiRequiresAnExplicitRecognizedBusinessCode() {
        for (body in listOf("{}", """{"status":1}""", """{"subcode":0}""", """{"data":{"code":0}}""",
            """{"code":null}""", """{"code":true}""", """{"code":"ok"}""", """{"code":0,"subcode":[]} """)) {
            assertEquals(body, QqWriteReceipt.UNKNOWN, qqCgiReceipt(json(body)))
        }
        assertEquals(QqWriteReceipt.ACCEPTED, qqCgiReceipt(json("""{"code":0,"data":{"retCode":"0"}}""")))
        assertEquals(QqWriteReceipt.ACCEPTED, qqCgiReceipt(json("""{"retcode":"0"}""")))
        assertEquals(QqWriteReceipt.UNKNOWN, qqCgiReceipt(json("""{"ret":0}""")))
        assertEquals(QqWriteReceipt.ACCEPTED, qqCgiReceipt(json("""{"ret":0}"""), legacyDirectory = true))
    }

    @Test fun cgiRejectionsOverrideAnySuccessfulOuterOrInnerCode() {
        for (body in listOf("""{"code":1,"data":{"retCode":0}}""", """{"code":0,"subcode":-2}""",
            """{"code":0,"retcode":1}""", """{"code":0,"data":{"retCode":"-9"}}""")) {
            assertEquals(body, QqWriteReceipt.REJECTED, qqCgiReceipt(json(body)))
        }
    }

    @Test fun musicuAcknowledgementRequiresEnvelopeNamedRequestAndDataStatus() {
        val accepted = qqPlaylistWriteData(json("""{"code":0,"req":{"code":"0","data":{"retCode":0,"dirId":17}}}"""))
        assertEquals("17", accepted["dirId"].toString())
        for (body in listOf("{}", """{"code":0,"req_0":{"code":0,"data":{"retCode":0}}}""",
            """{"req":{"code":0,"data":{"retCode":0}}}""", """{"code":0,"req":{"data":{"retCode":0}}}""",
            """{"code":0,"req":{"code":0,"data":{}}}""", """{"code":0,"req":{"code":0,"data":{"retCode":false}}}""")) {
            val error = assertThrows(IllegalStateException::class.java) { qqPlaylistWriteData(json(body)) }
            assertTrue(body, error.message.orEmpty().contains("未明确确认"))
        }
        for (body in listOf("""{"code":7,"req":{"code":0,"data":{"retCode":0}}}""",
            """{"code":0,"req":{"code":7,"data":{"retCode":0}}}""", """{"code":0,"req":{"code":0,"data":{"retCode":7}}}""")) {
            val error = assertThrows(IllegalStateException::class.java) { qqPlaylistWriteData(json(body)) }
            assertTrue(body, error.message.orEmpty().contains("拒绝"))
        }
    }

    @Test fun createdOffsetsIncludeOmittedSystemRowsAndHonorTheRawTotal() = runBlocking {
        val pages = Pages(
            0 to """{"code":0,"data":{"totaldiss":4,"disslist":[{"dirid":201},{"dirid":0}]}}""",
            2 to """{"code":0,"data":{"totaldiss":4,"disslist":[{"dirid":17,"tid":"700","diss_name":"One","song_cnt":0}]}}""",
            3 to """{"code":0,"data":{"totaldiss":4,"disslist":[{"dirid":18,"title":"Two"}]}}""",
        )
        val playlists = readQqCatalogPages(QqPlaylistSection.CREATED, 100, "owner", pages::load)
        assertEquals(listOf("700", "profile:dir:18"), playlists.map { it.id })
        assertEquals(listOf("17", "18"), playlists.map(::qqDirectoryId))
        assertTrue(playlists.all { it.writable && it.owned && it.platformData["qq_owner"] == "owner" })
        assertEquals("true", playlists.first().platformData["qq_count_known"])
        assertNull(playlists.last().platformData["qq_count_known"])
        pages.assertComplete()
    }

    @Test fun collectedDirectoryUsesItsOwnRowsAndContinuesWithoutATotal() = runBlocking {
        val pages = Pages(
            0 to """{"code":0,"data":{"cdlist":[{"dissid":700,"dissname":"First","nickname":"Author","songnum":12}]}}""",
            1 to """{"code":0,"data":{"cdlist":[{"dissid":701,"dissname":"Second"}]}}""",
            2 to """{"code":0,"data":{"cdlist":[]}}""",
        )
        val rows = readQqCatalogPages(QqPlaylistSection.COLLECTED, 100, "owner", pages::load)
        assertEquals(listOf("700", "701"), rows.map { it.id })
        assertEquals("Author", rows.first().creatorName)
        assertEquals(12, rows.first().trackCount)
        assertTrue(rows.all { !it.owned && !it.writable && qqDirectoryId(it) == null })
        pages.assertComplete()
    }

    @Test fun favoritePagesContinuePastAShortPageAndDecodeWrappedAndUnwrappedRows() = runBlocking {
        val pages = Pages(
            0 to favorites("""{"data":$both}""", """"totalsong":2,"hasMore":true,"""),
            1 to favorites(other, """"totalsong":2,"hasMore":false,"""),
        )
        val rows = readQqSongPages(QqPlaylistSection.FAVORITES, 500, catalogCount = 1, load = pages::load)
        assertEquals(listOf(identifiers, QqSongIdentifiers("43", "003TrackB")), rows.map { it.qqSongIdentifiers() })
        pages.assertComplete()
    }

    @Test fun oldDirectoryAdvancesAcrossPackedAndObjectRows() = runBlocking {
        val pages = Pages(
            0 to """{"ret":0,"DirInfo":{"DirId":17,"SongNum":2},"SongList":[{"type":13,"data":"42|Saved||Artist|002ALB|Album||180"}]}""",
            1 to """{"ret":0,"DirInfo":{"DirId":17,"SongNum":2},"SongList":[{"data":$other}]}""",
        )
        val rows = readQqSongPages(QqPlaylistSection.DIRECTORY, 500, "17", load = pages::load)
        assertEquals(listOf("42", "43"), rows.map { it.qqSongIdentifiers().id })
        assertNull(rows.first().qqSongIdentifiers().mid)
        assertEquals(180_000L, rows.first().durationMs)
        pages.assertComplete()
    }

    @Test fun favoritesAndOldDirectoryRowsPreserveOnlyTheSameTracksPlaybackFlag() {
        val packed = "42|Saved||Artist|002ALB|Album||180"
        fun directory(fields: String) = parseQqPlaylistSong(json("""{"type":13,"data":"$packed",$fields}"""), QqPlaylistSection.DIRECTORY)
        val paid = directory(""""pay":{"payplay":1}""")
        val downloadOnly = directory(""""pay":{"paydown":1}""")
        assertEquals(paid.stableKey, downloadOnly.stableKey)
        assertEquals(QqSongIdentifiers("42", null), paid.qqSongIdentifiers())
        assertTrue(paid.qqHasPlaybackPayFlag())
        assertFalse(downloadOnly.qqHasPlaybackPayFlag())
        assertFalse(directory(""""songid":43,"payplay":1""").qqHasPlaybackPayFlag())
        for (section in listOf(QqPlaylistSection.FAVORITES, QqPlaylistSection.DIRECTORY, QqPlaylistSection.STANDARD)) {
            val song = parseQqPlaylistSong(json("""{"payplay":1,"data":$both}"""), section)
            assertEquals(identifiers, song.qqSongIdentifiers())
            assertTrue(song.qqHasPlaybackPayFlag())
        }
    }

    @Test fun completeEmptyResponsesAreRecognizedByEachEndpoint() = runBlocking {
        for ((section, body) in mapOf(
            QqPlaylistSection.CREATED to """{"code":0,"data":{"disslist":[],"totaldiss":0}}""",
            QqPlaylistSection.COLLECTED to """{"code":0,"data":{"cdlist":[]}}""",
        )) {
            val pages = Pages(0 to body)
            assertTrue(readQqCatalogPages(section, 100, "owner", pages::load).isEmpty())
            pages.assertComplete()
        }
        for ((section, body) in mapOf(
            QqPlaylistSection.FAVORITES to favorites("", """"totalsong":0,"""),
            QqPlaylistSection.DIRECTORY to """{"code":0,"SongList":[],"DirInfo":{"SongNum":0}}""",
            QqPlaylistSection.STANDARD to standard("", """"total_song_num":0,"""),
        )) {
            val pages = Pages(0 to body)
            assertTrue(readQqSongPages(section, 500, catalogCount = 9, load = pages::load).isEmpty())
            pages.assertComplete()
        }
    }

    @Test fun standardDetailNeedsCompletenessEvidenceAndIsNeverFetchedAtAnInventedOffset() = runBlocking {
        for ((metadata, catalogCount) in listOf(""""total_song_num":1,""" to null, "" to 1, """"hasmore":0,""" to null)) {
            val pages = Pages(0 to standard(both, metadata))
            assertEquals(1, readQqSongPages(QqPlaylistSection.STANDARD, 500, "700", catalogCount, pages::load).size)
            pages.assertComplete()
        }
        for ((metadata, catalogCount) in listOf("" to null, "" to 2, """"total_song_num":2,""" to null, """"hasmore":1,""" to 1)) {
            val pages = Pages(0 to standard(both, metadata))
            fails { readQqSongPages(QqPlaylistSection.STANDARD, 500, "700", catalogCount, pages::load) }
            pages.assertComplete()
        }
    }

    @Test fun missingWrongOrPartiallyMalformedListsFailInsteadOfBecomingEmpty() {
        for ((section, body) in listOf(
            QqPlaylistSection.FAVORITES to """{"code":0,"data":{}}""",
            QqPlaylistSection.FAVORITES to """{"data":{"songlist":[]}}""",
            QqPlaylistSection.FAVORITES to """{"code":0,"data":{"retCode":2,"songlist":[]}}""",
            QqPlaylistSection.FAVORITES to favorites("$both,null"),
            QqPlaylistSection.FAVORITES to favorites("""$both,{"songid":44}"""),
            QqPlaylistSection.DIRECTORY to """{"ret":0,"DirInfo":{"DirId":19},"SongList":[]}""",
            QqPlaylistSection.DIRECTORY to """{"ret":0,"SongList":[{"type":13,"data":"42|Saved"},{"type":13,"data":"43|"}]}""",
            QqPlaylistSection.STANDARD to """{"code":0,"cdlist":[{"disstid":"900","songlist":[]}]}""",
        )) {
            val pages = Pages(0 to body)
            fails { readQqSongPages(section, 500, "17", load = pages::load) }
            pages.assertComplete()
        }
        for ((section, body) in listOf(
            QqPlaylistSection.CREATED to """{"code":0,"data":{"disslist":[{"dirid":17,"title":"Good"},{"dirid":18}]}}""",
            QqPlaylistSection.COLLECTED to """{"code":0,"data":{"disslist":[]}}""",
            QqPlaylistSection.COLLECTED to """{"code":0,"data":{"cdlist":[{"dissname":"Missing ID"}]}}""",
        )) {
            val pages = Pages(0 to body)
            fails { readQqCatalogPages(section, 100, "owner", pages::load) }
            pages.assertComplete()
        }
    }

    @Test fun repeatedPagesAndConflictingTrackOrDirectoryIdsFailTheWholeRead() {
        for (duplicate in listOf(both, """{"id":42,"mid":"003Other","name":"Other"}""",
            """{"id":99,"mid":"003TrackA","name":"Other"}""")) {
            val pages = Pages(0 to favorites(both), 1 to favorites(duplicate))
            fails { readQqSongPages(QqPlaylistSection.FAVORITES, 500, load = pages::load) }
            pages.assertComplete()
        }
        val pages = Pages(
            0 to """{"code":0,"data":{"disslist":[{"dirid":17,"tid":700,"title":"First"}]}}""",
            1 to """{"code":0,"data":{"disslist":[{"dirid":17,"tid":701,"title":"Different"}]}}""",
        )
        fails { readQqCatalogPages(QqPlaylistSection.CREATED, 100, "owner", pages::load) }
        pages.assertComplete()
    }

    @Test fun changingTotalsInvalidContinuationAndPrematureEndsCannotPublishPartialPages() {
        val partial = favorites(both, """"totalsong":2,""")
        val cases = listOf(
            Pages(0 to partial, 1 to favorites(other, """"totalsong":3,""")),
            Pages(0 to partial, 1 to favorites("")),
            Pages(0 to favorites(both, """"hasmore":false,"totalsong":2,""")),
            Pages(0 to favorites(both, """"hasmore":true,"totalsong":1,""")),
            Pages(0 to favorites(both, """"hasmore":false,"hasMore":true,""")),
            Pages(0 to favorites(both, """"hasmore":"later",""")),
            Pages(0 to favorites(both, """"totalsong":"?",""")),
            Pages(0 to favorites(both), 1 to favorites("")),
        )
        for (pages in cases) {
            fails { readQqSongPages(QqPlaylistSection.FAVORITES, 500, catalogCount = 2, load = pages::load) }
            pages.assertComplete()
        }
    }

    @Test fun writableDirectoryIdentityIsDistinctFromThePublishedPlaylistId() {
        val created = PlatformPlaylist(MusicSource.QQ, "700", "One", platformData = mapOf("dirid" to "17"))
        assertEquals("17", qqDirectoryId(created))
        assertEquals("201", qqDirectoryId(created.copy(id = "profile:favorites", platformData = emptyMap())))
        assertNull(qqDirectoryId(created.copy(platformData = emptyMap())))
        assertNull(qqDirectoryId(created.copy(id = "profile:dir:18")))
        assertNull(qqDirectoryId(created.copy(platformData = mapOf("dirid" to "201"))))
        assertNull(qqDirectoryId(created.copy(owned = false)))
        assertNull(qqDirectoryId(created.copy(source = MusicSource.KUGOU)))
    }

    @Test fun writeUsesTheNumericIdAndCatalogTypeWithoutChangingAnOldRowKey() = runBlocking {
        val detail = track("""{"id":42,"mid":"003TrackA","name":"Details","songtype":2}""")
        for (row in listOf(track(numeric), track(mid), track(both))) {
            val fields = resolveQqWriteSong(row) { requested -> assertSame(row, requested); detail }
            assertEquals(row.stableKey, fields.stableKey)
            assertEquals(row.title, fields.title)
            assertEquals(identifiers, fields.qqSongIdentifiers())
            assertEquals("2", fields.platformData["songtype"])
        }
    }

    @Test fun dailyDirectoryTypeCannotOverrideTheExactTrackType() = runBlocking {
        val daily = track("""{"id":42,"mid":"003TrackA","name":"Recommended","songtype":13}""")
        val detail = track("""{"id":42,"mid":"003TrackA","name":"Details","type":0,"file":{}}""")
        val verified = resolveQqWriteSong(daily) { requested -> assertSame(daily, requested); detail }
        assertEquals(daily.stableKey, verified.stableKey)
        assertEquals(identifiers, verified.qqSongIdentifiers())
        val cookie = "musicid=42; qm_keyst=fixture"
        for (adding in listOf(true, false)) {
            val request = qqTrackWriteRequest(cookie, "42", qqFavoritePlaylist("42"), verified, adding)
            val rows = body(request).getValue("req").jsonObject.getValue("param").jsonObject.getValue("v_songInfo").jsonArray
            assertEquals(json("""{"songId":42,"songType":0}"""), rows.single())
        }
    }

    @Test fun aLocalFileOrAlbumIdAndAConflictingDetailCannotSupplyAWriteId() {
        val localOnly = track(both).copy(id = 42L, remoteId = null, platformData = mapOf("media_mid" to "003TrackA", "album_mid" to "003TrackA"))
        fails { resolveQqWriteSong(localOnly) { throw AssertionError("Unexpected lookup") } }
        fails { resolveQqWriteSong(track(numeric)) { track(other) } }
        fails { resolveQqWriteSong(track(mid)) { track(other) } }
        fails { resolveQqWriteSong(track(mid)) { track(mid) } }
        fails { resolveQqWriteSong(track(mid)) { track(both) } }
    }

    private fun body(request: Request): JsonObject = json(Buffer().also { checkNotNull(request.body).writeTo(it) }.readUtf8())

    @Test fun accountRequestsCarryTheMusicTicketAndTheActualLoginType() {
        for ((cookie, loginType) in listOf(
            "uin=o00042; musickey=fixture; login_type=1" to 2,
            "musicid=42; qm_keyst=W_Xfixture; login_type=2" to 1,
            "musicid=42; qm_keyst=W_Xfixture" to 1,
            "musicid=42; qqmusic_key=fixture; tmeLoginType=2; p_skey=generic" to 2,
        )) {
            val request = qqMusicLibraryRequest(cookie, "42", QQ_PLAYLIST_BASE_WRITE, "AddPlaylist", json("""{"dirName":"新歌单"}"""))
            val payload = body(request)
            assertEquals("POST", request.method)
            assertEquals("https://u.y.qq.com/cgi-bin/musicu.fcg", request.url.toString())
            assertTrue(request.header("Cookie").orEmpty().contains("uin=42; qqmusic_uin=42; qm_keyst="))
            assertFalse(request.header("Cookie").orEmpty().contains("p_skey"))
            assertEquals(loginType.toString(), payload.getValue("comm").jsonObject["tmeLoginType"].toString())
            assertEquals("42", payload.getValue("comm").jsonObject["uin"].toString())
            assertEquals("\"AddPlaylist\"", payload.getValue("req").jsonObject["method"].toString())
        }
        for ((cookie, owner) in listOf("uin=42; p_skey=generic" to "42", "musicid=43; qm_keyst=fixture" to "42")) {
            assertThrows(IllegalStateException::class.java) { qqMusicLibraryRequest(cookie, owner, QQ_PLAYLIST_BASE_WRITE, "DelPlaylist", json("{}")) }
        }
    }

    @Test fun addRemoveAndHeartUseNumericSongAndDirectoryWithTheWireType() {
        val target = PlatformPlaylist(MusicSource.QQ, "900", "列表", platformData = mapOf("qq_owner" to "42", "dirid" to "17"))
        val hearts = target.copy(id = "profile:favorites", favorite = true, platformData = mapOf("qq_owner" to "42"))
        val cookie = "musicid=42; qm_keyst=fixture; tmeLoginType=2"
        for ((row, directory) in listOf(target to 17, hearts to 201)) {
            for (adding in listOf(true, false)) {
                for ((readType, writeType) in listOf(0 to 0, 1 to 0, 2 to 1, 5 to 5, 111 to 111, 112 to 112, 113 to 113, 114 to 1)) {
                    val song = track(both).copy(platformData = track(both).platformData + ("songtype" to readType.toString()))
                    val req = body(qqTrackWriteRequest(cookie, "42", row, song, adding)).getValue("req").jsonObject
                    assertEquals("\"$QQ_PLAYLIST_DETAIL_WRITE\"", req["module"].toString())
                    assertEquals(if (adding) "\"AddSonglist\"" else "\"DelSonglist\"", req["method"].toString())
                    val param = req.getValue("param").jsonObject
                    assertEquals(directory.toString(), param["dirId"].toString())
                    if (directory == 201) {
                        assertEquals(setOf("dirId", "v_songInfo"), param.keys)
                    } else {
                        assertEquals("900", param["tid"].toString())
                        assertEquals("true", param["bFmtUtf8"].toString())
                    }
                    assertEquals(json("""{"songId":42,"songType":$writeType}"""), param.getValue("v_songInfo").jsonArray.single())
                }
            }
        }
        for (unowned in listOf(target.copy(owned = false), target.copy(platformData = mapOf("qq_owner" to "43", "dirid" to "17")))) {
            assertThrows(IllegalStateException::class.java) { qqTrackWriteRequest(cookie, "42", unowned, track(both), false) }
        }
    }

    @Test fun favoriteWritesRebindAnOldSystemDirectoryToTheActiveLogin() {
        val old = PlatformPlaylist(MusicSource.QQ, "profile:favorites", "旧缓存", owned = true, writable = true,
            favorite = true, platformData = mapOf("virtual" to "favorite_songs"))
        for (row in listOf(old, old.copy(platformData = old.platformData + ("qq_owner" to "43")))) {
            val target = qqFavoritePlaylist("42", row)
            assertEquals(old.id, target.id)
            assertEquals("201", qqDirectoryId(target))
            assertEquals("42", target.platformData["qq_owner"])
            for (adding in listOf(true, false)) {
                val song = track("""{"id":42,"mid":"003TrackA","name":"Directory","songtype":0}""")
                val req = qqTrackWriteRequest("musicid=42; qm_keyst=fixture", "42", target, song, adding)
                assertEquals("201", body(req).getValue("req").jsonObject.getValue("param").jsonObject["dirId"].toString())
            }
        }
        val current = old.copy(platformData = old.platformData + ("qq_owner" to "42"))
        assertSame(current, qqFavoritePlaylist("42", current))
    }

    @Test fun acceptedCreationMatchesIdsEvenWhenQqRenamesADuplicateTitle() {
        fun row(id: String, dir: String, name: String) = PlatformPlaylist(MusicSource.QQ, id, name,
            platformData = mapOf("qq_owner" to "42", "dirid" to dir))
        val old = row("800", "17", "歌单")
        val received = row("900", "18", "歌单_1200")
        val receipt = received.copy(name = "歌单")
        val exactName = row("1000", "19", "歌单")
        assertSame(received, confirmedQqCreatedPlaylist(listOf(old), listOf(old, received, exactName), "歌单", receipt))
        assertSame(exactName, confirmedQqCreatedPlaylist(listOf(old), listOf(old, received, exactName), "歌单", null))
        assertNull(confirmedQqCreatedPlaylist(listOf(old), listOf(old, exactName), "歌单", receipt))
        assertNull(confirmedQqCreatedPlaylist(listOf(old), listOf(old, received.copy(id = "801", platformData = old.platformData)), "歌单", receipt))
    }

    @Test fun authenticatedDirectoryExposesOnlyACompleteAccountCatalogue() {
        val complete = """{"code":0,"req":{"code":0,"data":{"bFinish":true,"total":2,"v_playlist":[{"dirId":201},{"dirId":17,"tid":900,"dirName":"新歌单","songNum":0,"uin":"42"}]}}}"""
        val rows = requireNotNull(parseQqOwnedCatalog(json(complete), "42"))
        val row = rows.single()
        assertEquals("900", row.id)
        assertEquals("17", qqDirectoryId(row))
        assertEquals("新歌单", row.name)
        assertEquals("42", row.platformData["qq_owner"])
        assertTrue(row.writable)
        assertEquals(900L, qqPublishedPlaylistId(row.copy(id = "profile:dir:17", platformData = row.platformData + ("qq_tid" to row.id))))
        assertNull(parseQqOwnedCatalog(json(complete.replace("\"bFinish\":true", "\"bFinish\":false")), "42"))
        assertNull(parseQqOwnedCatalog(json(complete.replace("\"total\":2", "\"total\":3")), "42"))
        assertThrows(IllegalStateException::class.java) { parseQqOwnedCatalog(json(complete), "43") }
    }

    @Test fun authenticatedDetailValidatesTheAccountAndKeepsReadbackPagination() = runBlocking {
        val first = """{"code":0,"req":{"code":0,"data":{"dirinfo":{"dirid":201,"id":900,"creator":{"musicid":42}},"songlist":[$both],"songlist_size":1,"total_song_num":2,"hasmore":1}}}"""
        val second = """{"code":0,"req":{"code":0,"data":{"songlist":[$other],"songlist_size":1,"total_song_num":2,"hasmore":0}}}"""
        val pages = Pages(0 to first, 1 to second)
        val rows = readQqSongPages(QqPlaylistSection.MUSICU_DETAIL, 1) { offset, size ->
            pages.load(offset, size).also { validateQqOwnedPlaylistPage(it, "42", "201", 0, null, first = offset == 0) }
        }
        pages.assertComplete()
        assertEquals(listOf("42", "43"), rows.map { it.qqSongIdentifiers().id })
        assertTrue(qqPlaylistMembership(rows, track(both)) == true)
        fails { validateQqOwnedPlaylistPage(json(first), "99", "201", 0, null, first = true) }
        fails { validateQqOwnedPlaylistPage(json(first), "42", "17", 900, null, first = true) }
        fails { validateQqOwnedPlaylistPage(json(second), "42", "201", 0, null, first = true) }
        fails { parseQqPlaylistPage(json(first.replace("\"songlist_size\":1", "\"songlist_size\":0")), QqPlaylistSection.MUSICU_DETAIL) }
    }

    @Test fun membershipUsesMatchedRowsToEnrichAndLooksUpOnlyIncomparableAliases() = runBlocking {
        val oldRow = track(numeric)
        val matched = readQqTrackMembership(listOf(track(both)), oldRow) { throw AssertionError("Unexpected lookup") }
        assertTrue(matched.second)
        assertEquals(identifiers, matched.first.qqSongIdentifiers())
        assertEquals(oldRow.title, matched.first.title)
        val missing = readQqTrackMembership(listOf(track(other)), oldRow) { throw AssertionError("Unexpected lookup") }
        assertFalse(missing.second)
        assertSame(oldRow, missing.first)
        assertNull(qqPlaylistMembership(listOf(track(mid)), oldRow))
        var lookups = 0
        val bridged = readQqTrackMembership(listOf(track(mid)), oldRow) { lookups++; identifiers }
        assertTrue(bridged.second)
        assertEquals(identifiers, bridged.first.qqSongIdentifiers())
        assertEquals(1, lookups)
    }

    @Test fun conflictingRowsCannotEstablishMembershipOrAbsence() {
        val target = track(both)
        val conflict = track("""{"id":43,"mid":"003TrackA","name":"Other"}""")
        assertNull(qqPlaylistMembership(listOf(conflict), target))
        assertNull(qqPlaylistMembership(listOf(target, conflict), track(mid)))
        assertNull(qqPlaylistMembership(listOf(target.copy(source = MusicSource.NETEASE)), target))
        fails { readQqTrackMembership(listOf(conflict), target) { throw AssertionError("Unexpected lookup") } }
    }

    @Test fun explicitRetriesSendNothingOnceReadbackAlreadyHasTheTarget() {
        assertNull(qqTrackWriteTarget(previous = true, requested = true))
        assertNull(qqTrackWriteTarget(previous = false, requested = false))
        assertEquals(true, qqTrackWriteTarget(previous = false, requested = true))
        assertEquals(false, qqTrackWriteTarget(previous = true, requested = false))
        assertEquals(true, qqTrackWriteTarget(previous = false, requested = null))
        assertEquals(false, qqTrackWriteTarget(previous = true, requested = null))
    }

    @Test fun absentReceiptAndTransportLossConfirmOnlyThroughOneMatchingReadback() = runBlocking {
        for (write in listOf<suspend () -> QqWriteReceipt>(
            { qqCgiReceipt(json("{}")) }, { throw IOException("response lost") }, { qqCgiReceipt(json("""{"code":0}""")) },
        )) {
            val calls = mutableListOf<String>()
            val target = requireNotNull(qqTrackWriteTarget(previous = false, requested = true))
            confirmQqTrackWrite(target, write = { calls += "write"; write() }, readBack = { calls += "read"; true })
            assertEquals(listOf("write", "read"), calls)
        }
    }

    @Test fun contraryReadbackReportsTheObservedValueEvenForAnAcceptedReceipt() {
        for (receipt in listOf(QqWriteReceipt.ACCEPTED, QqWriteReceipt.UNKNOWN)) {
            for (target in listOf(true, false)) {
                var writes = 0
                val conflict = assertThrows(QqReadbackConflict::class.java) {
                    runBlocking { confirmQqTrackWrite(target, write = { writes++; receipt }, readBack = { !target }, waitForSync = {}) }
                }
                assertEquals(!target, conflict.observed)
                assertEquals(1, writes)
            }
        }
    }

    @Test fun delayedSyncOnlyReadsAgainAndKeepsSuccessForTheRequestedState() = runBlocking {
        for (receipt in listOf(QqWriteReceipt.ACCEPTED, QqWriteReceipt.UNKNOWN)) {
            for (first in listOf(null, false)) {
                val calls = mutableListOf<String>()
                val states = listOf(first, true).iterator()
                confirmQqTrackWrite(true, write = { calls += "write"; receipt }, readBack = { calls += "read"; states.next() },
                    waitForSync = { calls += "wait" })
                assertEquals(listOf("write", "read", "wait", "read"), calls)
            }
        }
    }

    @Test fun rejectionAndUnknownMembershipNeverBecomeSuccess() {
        fails { confirmQqTrackWrite(true, write = { QqWriteReceipt.REJECTED }, readBack = { throw AssertionError("Unexpected read") }) }
        for (receipt in listOf(QqWriteReceipt.UNKNOWN, QqWriteReceipt.ACCEPTED)) {
            val calls = mutableListOf<String>()
            fails { confirmQqTrackWrite(false, write = { calls += "write"; receipt }, readBack = { calls += "read"; null },
                waitForSync = { calls += "wait" }) }
            assertEquals(listOf("write", "read", "wait", "read"), calls)
        }
    }

    @Test fun delayedWriteVerificationKeepsALaterReadOfAnotherSongAndConfirmsTheTargetsAlias() = runBlocking {
        val selected = track(mid)
        val otherKey = track(other).favoriteIdentityKey()
        for (newerWholeList in listOf(false, true)) {
            val state = FavoriteStateLedger().apply {
                bind("owner")
                restore(FavoriteSnapshot(mapOf(otherKey to true), complete = true))
            }
            val change = state.beginMutation(selected.favoriteIdentityKey(), true)
            val pages = Pages(0 to favorites("$both,$other", """"totalsong":2,"""))
            lateinit var slow: FavoriteStateLedger.ReadLease
            lateinit var observed: List<Song>
            confirmQqTrackWrite(true, write = { qqCgiReceipt(json("{}")) }, readBack = {
                slow = state.beginRead()
                observed = readQqSongPages(QqPlaylistSection.FAVORITES, 500) { offset, size ->
                    val newer = state.beginRead()
                    if (newerWholeList) assertTrue(state.acceptList(newer, emptySet(), complete = true, now = 1L))
                    else assertTrue(state.acceptRead(newer, otherKey, liked = false, now = 1L))
                    state.endRead(newer)
                    pages.load(offset, size)
                }
                qqPlaylistMembership(observed, selected)
            })
            assertTrue(state.finishMutation(change, success = true, now = 2L))
            val keys = observed.mapTo(mutableSetOf()) { it.favoriteIdentityKey() }
            assertEquals(!newerWholeList, state.acceptList(slow, keys, complete = true, now = 2L))
            val (verified, present) = readQqTrackMembership(observed, selected) { throw AssertionError("Unexpected lookup") }
            val targetRead = state.beginRead()
            assertTrue(state.acceptRead(targetRead, verified.favoriteIdentityKey(), present, 2L))
            state.endRead(targetRead)
            state.endRead(slow)
            assertEquals(false, state.lookup(otherKey))
            assertEquals(true, state.lookup(track(numeric).favoriteIdentityKey()))
            assertEquals(true, state.lookup(selected.favoriteIdentityKey()))
            assertEquals(0, state.retainedChangeCount)
            pages.assertComplete()
        }
    }

    @Test fun readbackWaitingForThePlaylistLockKeepsTheDetailRefreshedAheadOfIt() = runBlocking {
        val target = track(both)
        val newest = track(other)
        val playlist = PlatformPlaylist(MusicSource.QQ, "profile:dir:17", "Playlist")
        val key = "QQ:${playlist.id}"
        val lanes = KeyedRequestLanes<String>()
        for (adding in listOf(true, false)) {
            val observed = QqDirectoryObservation(if (adding) listOf(target) else emptyList(), target, adding)
            var cache = CachedPlatformSongs(1L, playlist to emptyList(), "owner", networkReadRevision = 6L)
            val readRevision = cache.networkReadRevision
            val verification = lanes.withLock(key) {
                async(start = CoroutineStart.UNDISPATCHED) {
                    lanes.withPlaylistSongUpdate(key, readRevision, { cache }) { _, retained, mayReplace ->
                        assertFalse(mayReplace)
                        val current = checkNotNull(retained)
                        assertEquals(7L, current.networkReadRevision)
                        val rows = if (mayReplace) observed.rows else observed.reconcile(current.value.second)
                        assertEquals(if (adding) listOf(target, newest) else listOf(newest), rows)
                    }
                }.also { waiting ->
                    assertFalse(waiting.isCompleted)
                    val refreshed = if (adding) listOf(newest) else listOf(newest, target)
                    cache = CachedPlatformSongs(2L, playlist to refreshed, "owner", networkReadRevision = 7L)
                }
            }
            verification.await()
            lanes.withPlaylistSongUpdate(key, cache.networkReadRevision, { cache }) { _, _, mayReplace ->
                assertTrue(mayReplace)
            }
        }
    }

    @Test fun cancellationDuringLookupWriteOrReadRemainsCancellation() {
        val cancelled = CancellationException("owner changed")
        for (action in listOf<suspend () -> Unit>(
            { resolveQqWriteSong(track(numeric)) { throw cancelled } },
            { confirmQqTrackWrite(false, write = { throw cancelled }, readBack = { throw AssertionError("Unexpected read") }) },
            { confirmQqTrackWrite(false, write = { QqWriteReceipt.ACCEPTED }, readBack = { throw cancelled }) },
        )) {
            val thrown = assertThrows(CancellationException::class.java) { runBlocking { action() } }
            assertSame(cancelled, thrown)
        }
    }
}
