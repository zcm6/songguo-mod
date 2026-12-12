package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QqCollectedPlaylistsTest {
    private val owner = "10001"
    private val playlist = PlatformPlaylist(MusicSource.QQ, "901", "Saved", writable = false,
        platformData = mapOf("qq_owner" to owner, "collected" to "true"))
    private val first = """{"id":11,"mid":"TrackA","name":"One"}"""
    private val second = """{"id":12,"mid":"TrackB","name":"Two"}"""
    private val third = """{"id":13,"mid":"TrackC","name":"Three"}"""
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun musicu(data: String) = json("""{"code":0,"req":{"code":0,"data":$data}}""")
    private fun song(row: String) = parseQqPlaylistSong(json(row), QqPlaylistSection.STANDARD)
    private fun catalogEntry(id: Int) = """{"tid":$id,"name":"List $id"}"""
    private fun catalog(rows: String, fields: String) = musicu("""{$fields"v_list":[$rows]}""")
    private fun songs(rows: String, fields: String, info: String = "") =
        musicu("""{$info$fields"songlist":[$rows]}""")
    private val selected = """"dirinfo":{"id":901,"creator":{"musicid":817}},"""

    private fun fails(block: suspend () -> Unit) {
        assertThrows(IllegalStateException::class.java) { runBlocking { block() } }
    }

    @Test fun readsUseTheAccountTicketAndSongguoIdentity() {
        val cookie = "musicid=10001; qm_keyst=fixture; tmeLoginType=2; nickname=测试昵称; refresh_token=unused"
        fun payload(request: Request): JsonObject {
            assertEquals("u.y.qq.com", request.url.host)
            assertTrue(request.header("User-Agent").orEmpty().startsWith("SongguoMusic/"))
            assertEquals("uin=10001; qqmusic_uin=10001; qm_keyst=fixture; qqmusic_key=fixture", request.header("Cookie"))
            val buffer = Buffer()
            checkNotNull(request.body).writeTo(buffer)
            val body = json(buffer.readUtf8())
            assertEquals(setOf("uin", "authst", "format", "tmeLoginType"), body.getValue("comm").jsonObject.keys)
            assertEquals(owner, body.getValue("comm").jsonObject.getValue("uin").jsonPrimitive.content)
            return body.getValue("req").jsonObject
        }
        val directory = payload(qqCollectedRequest(cookie, owner, "encrypted", 100, 100))
        assertEquals("CgiGetPlaylistFavInfo", directory.getValue("method").jsonPrimitive.content)
        assertEquals(json("""{"uin":"encrypted","offset":100,"size":100}"""), directory["param"])
        val detail = payload(qqCollectedRequest(cookie, owner, "encrypted", 1000, 1000, 901))
        assertEquals("CgiGetDiss", detail.getValue("method").jsonPrimitive.content)
        val params = detail.getValue("param").jsonObject
        assertEquals("901", params.getValue("disstid").jsonPrimitive.content)
        assertEquals("0", params.getValue("dirid").jsonPrimitive.content)
        assertEquals("1000", params.getValue("song_begin").jsonPrimitive.content)
        assertEquals("encrypted", params.getValue("enc_host_uin").jsonPrimitive.content)
        assertThrows(IllegalStateException::class.java) { qqCollectedRequest(cookie, "999", "encrypted", 0, 100) }
        assertThrows(IllegalStateException::class.java) { qqCollectedRequest("musicid=10001; p_skey=web", owner, "encrypted", 0, 100) }
    }

    @Test fun onlyTheSignedInProfileCanSupplyTheEncryptedAccountId() {
        val root = json("""{"code":0,"data":{"creator":{"musicid":"10001","encrypt_uin":"right"},"other":{"creator":{"encrypt_uin":"wrong"}}}}""")
        assertEquals("right", qqCollectedProfileOwner(root, owner))
        assertEquals("right", qqCollectedProfileOwner(json("""{"code":0,"data":{"creator":{"encrypt_uin":"right"}}}"""), owner))
        for (invalid in listOf(
            root.toString().replace("10001", "999"), root.toString().replace("10001", "invalid"),
            root.toString().replace("\"musicid\"", "\"euin\":\"wrong\",\"musicid\""), root.toString().replace("\"code\":0", "\"code\":-1"),
            """{"code":0,"data":{"other":{"creator":{"encrypt_uin":"wrong"}}}}""",
        )) assertThrows(IllegalStateException::class.java) { qqCollectedProfileOwner(json(invalid), owner) }
        assertNull(qqCollectedEncryptedOwner(emptyMap<String, String>()::get))
        assertThrows(IllegalStateException::class.java) { qqCollectedEncryptedOwner(mapOf("euin" to "one", "encryptUin" to "two")::get) }
    }

    @Test fun directoryOffsetsCountRawRowsAndPreserveMetadataBeyondTheFirstHundred() = runBlocking {
        val offsets = mutableListOf<Int>()
        val results = readQqCollectedPlaylistPages(owner) { offset, size ->
            offsets += offset
            assertEquals(100, size)
            when (offset) {
                0 -> catalog((1..100).joinToString(",", transform = ::catalogEntry), """"total":103,"hasmore":1,""")
                100 -> catalog("${catalogEntry(100)},${catalogEntry(101)}", """"total":103,"hasmore":true,""")
                102 -> catalog("""${catalogEntry(102)},{"dissid":"103","dirName":"Last","song_cnt":"8","picUrl":"//img.test/a","creator":{"name":"Author"}}""", """"total":103,"hasmore":0,""")
                else -> throw AssertionError("Unexpected offset $offset")
            }
        }
        assertEquals(listOf(0, 100, 102), offsets)
        assertEquals((1..103).map(Int::toString), results.map { it.id })
        val last = results.last()
        assertEquals("Last", last.name)
        assertEquals("Author", last.creatorName)
        assertEquals(8, last.trackCount)
        assertEquals("https://img.test/a", last.artworkUrl)
        assertEquals("true", last.platformData["qq_count_known"])
        assertTrue(results.all { it.platformData["qq_owner"] == owner && !it.owned && !it.writable && !it.favorite })
    }

    @Test fun explicitEmptyAndUnavailableDirectoriesStayDistinct() = runBlocking {
        val empty = readQqCollectedPlaylistPages(owner) { _, _ -> catalog("", """"hasmore":0,""") }
        assertTrue(empty.isEmpty())
        for ((section, key) in listOf(QqPlaylistSection.CREATED to "disslist", QqPlaylistSection.COLLECTED to "cdlist")) {
            fails { validateQqCatalogStart(json("""{"code":0,"data":{"$key":[]}}"""), section) }
            validateQqCatalogStart(json("""{"code":0,"data":{"$key":[],"total":0}}"""), section)
            validateQqCatalogStart(json("""{"code":0,"data":{"$key":[],"hasmore":0}}"""), section)
        }
        for (invalid in listOf(
            catalog("", ""), catalog("", """"hasmore":1,"""), catalog("", """"hasmore":0,"total":1,"""),
            catalog("null", """"hasmore":0,"""), catalog("""{"tid":1,"name":false}""", """"hasmore":0,"""),
            catalog("""{"tid":1,"dissid":9,"name":"Wrong"}""", """"hasmore":0,"""),
            catalog("""{"tid":"wrong","id":1,"name":"Wrong"}""", """"hasmore":0,"""),
            catalog(catalogEntry(7), """"hasmore":0,"hasMore":1,"""), musicu("""{"hasmore":0}"""),
            musicu("""{"subcode":5,"hasmore":0,"v_list":[]}"""), json("""{"req":{"code":0,"data":{"hasmore":0,"v_list":[]}}}"""),
        )) fails { readQqCollectedPlaylistPages(owner) { _, _ -> invalid } }
        fails { readQqCollectedPlaylistPages(owner) { _, _ -> catalog(catalogEntry(7), """"hasmore":1,""") } }
        fails { readQqCollectedPlaylistPages(owner) { offset, _ -> if (offset == 0) catalog(catalogEntry(7), """"total":2,""")
            else catalog(catalogEntry(8), """"total":3,"hasmore":0,""") } }
    }

    @Test fun oneFailedGroupKeepsOnlyItsOwnAccountRows() = runBlocking {
        val liked = qqFavoritePlaylist(owner)
        val oldCreated = playlist.copy(id = "10", name = "Old", owned = true, writable = true)
        val transferred = playlist.copy(id = "15")
        val created = transferred.copy(name = "Now owned", owned = true, writable = true)
        val foreign = playlist.copy(id = "99", platformData = mapOf("qq_owner" to "987"))
        val legacy = playlist.copy(id = "77", platformData = emptyMap())
        val result = readQqLibraryDirectory(owner, listOf(liked, oldCreated, transferred, playlist, foreign, legacy)) { group ->
            when (group) {
                QqLibraryGroup.FAVORITES -> emptyList()
                QqLibraryGroup.CREATED -> listOf(created)
                QqLibraryGroup.COLLECTED -> throw QqMusicuRejected(403)
            }
        }
        assertEquals(listOf(created, playlist, legacy), result.rows)
        assertTrue(result.usedCachedRows)
        assertTrue(result.warning.orEmpty().contains("收藏歌单"))
        assertTrue(result.warning.orEmpty().contains("403"))
        val mixed = readQqLibraryDirectory(owner, listOf(playlist)) { group ->
            if (group == QqLibraryGroup.COLLECTED) listOf(foreign) else emptyList()
        }
        assertEquals(listOf(playlist), mixed.rows)
        assertTrue(mixed.usedCachedRows)
        val cleared = readQqLibraryDirectory(owner, result.rows) { emptyList() }
        assertTrue(cleared.rows.isEmpty())
        assertNull(cleared.warning)
        assertFalse(cleared.usedCachedRows)
    }

    @Test fun totalFailureAndCancellationCannotPublishAnEmptyCatalog() {
        assertThrows(IOException::class.java) { runBlocking { readQqLibraryDirectory(owner, listOf(playlist)) { throw IOException() } } }
        fails { readQqLibraryDirectory(owner, listOf(playlist)) { throw QqMusicuRejected(403) } }
        assertThrows(CancellationException::class.java) { runBlocking { readQqLibraryDirectory(owner, listOf(playlist)) { group ->
            if (group == QqLibraryGroup.COLLECTED) throw CancellationException("account switched")
            emptyList()
        } } }
    }

    @Test fun collectedSongWindowsUseTheRequestedSizeAndKeepOnlyObservableTracks() = runBlocking {
        val offsets = mutableListOf<Int>()
        val result = readQqCollectedSongPages(playlist) { offset, size ->
            assertEquals(1000, size)
            offsets += offset
            when (offset) {
                0 -> songs("$first,$second", """"hasmore":1,"total_song_num":5,""", selected)
                1000 -> songs("""$second,{"mid":"","title":"Upload"},$third""", """"hasmore":0,"total_song_num":5,""")
                else -> throw AssertionError("Unexpected offset $offset")
            }
        }
        assertEquals(listOf(0, 1000), offsets)
        assertEquals(listOf("TrackA", "TrackB", "TrackC"), result.map { it.remoteId })
        val matchedTitle = readQqCollectedSongPages(playlist) { _, _ -> songs(first, """"hasmore":0,""", """"dirinfo":{"title":"Saved"},""") }
        assertEquals(1, matchedTitle.size)
    }

    @Test fun missingOrConflictingSongIdentityAndIncompleteWindowsAreRejected() {
        for (bad in listOf(
            songs("", """"hasmore":0,"total_song_num":5,""", selected),
            songs("", """"hasmore":1,""", selected), songs(first, """"hasmore":0,""", """"dirinfo":{"id":902,"title":"Saved"},"""),
            songs(first, """"hasmore":0,""", """"dirinfo":{"title":"Other"},"""),
            songs("""{"title":"Missing IDs"}""", """"hasmore":0,""", selected),
            songs("""$first,{"id":12,"mid":"TrackA","name":"Conflict"}""", """"hasmore":0,""", selected),
            songs(first, """"total_song_num":10,""", selected), musicu("""{"subcode":5,"hasmore":0,"songlist":[]}"""),
        )) fails { readQqCollectedSongPages(playlist) { _, _ -> bad } }
        fails { readQqCollectedSongPages(playlist) { offset, _ -> songs(first, if (offset == 0) """"hasmore":1,""" else """"hasmore":0,""", selected) } }
        val empty = runBlocking { readQqCollectedSongPages(playlist.copy(trackCount = 3)) { _, _ ->
            songs("", """"total_song_num":0,"hasmore":0,""", selected) } }
        assertTrue(empty.isEmpty())
    }

    @Test fun legacyOnlyCompletesAnAcceptedNonemptyTruncatedDocumentOfTheSamePlaylist() = runBlocking {
        val target = playlist.copy(trackCount = 3)
        val tracks = listOf(song(first), song(second), song(third))
        suspend fun legacy(id: String, fields: String, rows: String): List<Song> {
            val document = json("""{"code":0,"cdlist":[{"disstid":"$id",$fields"songlist":[$rows]}]}""")
            validateQqCollectedDocument(document, target.id)
            return readQqSongPages(QqPlaylistSection.STANDARD, 500, target.id, target.trackCount) { _, _ -> document }
        }
        val calls = mutableListOf<String>()
        val result = readQqCollectedPlaylistSongs(target, { legacy("901", """"total_song_num":3,""", first) }) {
            calls += it
            target to tracks
        }
        assertEquals(tracks, result)
        assertEquals(listOf(target.id), calls)
        for (readPublic in listOf<suspend (String) -> Pair<PlatformPlaylist, List<Song>>>(
            { target.copy(id = "999") to tracks }, { target.copy(trackCount = 2) to tracks.take(2) },
            { target to tracks.take(2) }, { target to (tracks.take(2) + tracks.last().copy(source = MusicSource.LOCAL)) },
            { target to listOf(song(second), song(third), song("""{"id":14,"mid":"TrackD","name":"Different"}""")) },
        )) fails { readQqCollectedPlaylistSongs(target, { legacy("901", """"total_song_num":3,""", first) }, readPublic) }
        for (readAccount in listOf<suspend () -> List<Song>>(
            { throw QqMusicuRejected(403) }, { legacy("902", """"total_song_num":3,""", first) },
            { legacy("901", """"total_song_num":4,""", first) }, { legacy("901", """"total_song_num":3,"hasmore":0,""", first) },
            { legacy("901", "", first) }, { legacy("901", """"total_song_num":0,""", "") },
        )) fails { readQqCollectedPlaylistSongs(target, readAccount) { throw AssertionError("Unexpected public read") } }
        for (invalid in listOf(target.copy(writable = true), target.copy(owned = true), qqFavoritePlaylist(owner))) {
            fails { readQqCollectedPlaylistSongs(invalid, { throw AssertionError("Unexpected account read") }) { throw AssertionError("Unexpected public read") } }
            fails { readQqCollectedSongPages(invalid) { _, _ -> throw AssertionError("Unexpected song window") } }
        }
    }
}
