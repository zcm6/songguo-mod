package com.songguomusic.app.data.remote

import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.parseQqAlbumSearchPage
import com.songguomusic.app.data.remote.catalog.parseQqArtistSearchPage
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSongPage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SongSearchPagesTest {
    private val json = Json { ignoreUnknownKeys = true }
    private fun obj(body: String) = json.parseToJsonElement(body).jsonObject
    private fun netease(body: String, offset: Int = 0) = parseNeteaseSongSearchPage(obj(body), offset, 20, json)
    private fun kugou(body: String, offset: Int = 0) = parseKugouSongSearchPage(obj(body), offset, 20)
    private fun qishui(body: String, offset: Int = 0) = parseQishuiSongSearchPage(obj(body), offset, 20)
    private fun qq(rows: String, meta: String = "{}", offset: Int = 0) = parseQqSongSearchPage(obj("""
        {"code":0,"req":{"code":0,"data":{"meta":$meta,"body":{"song":{"list":[$rows]}}}}}
    """), offset, 20)

    @Test fun neteaseDistinguishesConfirmedZeroFromFailedOrMissingSongs() {
        assertTrue(netease("""{"code":200,"result":{"songCount":0}}""").items.isEmpty())
        assertNull(netease("""{"code":200,"result":{"songs":[]}}""").nextOffset)
        for (body in listOf(
            """{"code":403,"result":{"songs":[]}}""", """{"result":{"songCount":0}}""",
            """{"code":200,"result":{}}""", """{"code":200,"result":{"songCount":0,"songs":{}}}""",
            """{"code":200,"result":{"songs":[],"hasMore":"unknown"}}""",
        )) assertThrows(CatalogLoadException::class.java) { netease(body) }
    }

    @Test fun neteaseAdvancesBySourceRowsAndRejectsAnUnreadableLastPage() {
        val page = netease("""{"code":200,"result":{"songs":[{"id":"invalid"},{"id":51,"name":"可显示的歌"}],"songCount":27}}""", 20)
        assertEquals(listOf(51L), page.items.map { it.id })
        assertEquals(22, page.nextOffset)
        val skipped = netease("""{"code":200,"result":{"songs":[{}],"hasMore":true}}""")
        assertTrue(skipped.items.isEmpty())
        assertEquals(1, skipped.nextOffset)
        assertThrows(CatalogLoadException::class.java) {
            netease("""{"code":200,"result":{"songs":[{}],"hasMore":false}}""")
        }
    }

    @Test fun qqRequiresBothBusinessStatusesAndTheSongArray() {
        assertTrue(qq("", """{"nextpage":0,"sum":0}""").items.isEmpty())
        for (body in listOf(
            """{"code":1,"req":{"code":0,"data":{"body":{"song":{"list":[]}}}}}""",
            """{"code":0,"req":{"code":4,"data":{"body":{"song":{"list":[]}}}}}""",
            """{"code":0,"req":{"code":0,"data":{"body":{"song":{}}}}}""",
            """{"code":0,"req":{"code":0,"data":{"body":{"song":{"list":{}}}}}}""",
        )) assertThrows(CatalogLoadException::class.java) { parseQqSongSearchPage(obj(body), 0, 20) }
        assertThrows(CatalogLoadException::class.java) { qq("", """{"sum":"unknown"}""") }
    }

    @Test fun qqCountsAllTwentyRawPositionsAndRespectsExplicitNextPage() {
        val rows = (1..20).joinToString(",") { n -> if (n == 1) """{"id":1}""" else """{"id":$n,"name":"歌$n"}""" }
        val first = qq(rows)
        assertEquals(19, first.items.size)
        assertEquals("2", first.items.first().remoteId)
        assertEquals(20, first.nextOffset)
        val unaligned = qq(rows, """{"sum":99,"nextpage":3}""", offset = 3)
        assertEquals("4", unaligned.items.first().remoteId)
        assertEquals(17, unaligned.items.size)
        assertEquals(40, unaligned.nextOffset)
        assertEquals(20, qq("{}", """{"nextpage":2}""").nextOffset)
        assertNull(qq("""{"id":7,"name":"终页"}""", """{"nextpage":0,"sum":1}""").nextOffset)
        assertThrows(CatalogLoadException::class.java) { qq("{}", """{"nextpage":2}""", offset = 20) }
    }

    @Test fun qqArtistAndAlbumSearchAdvanceFullPageWindowsEvenWhenRowsAreMissing() {
        val rows = """{"mid":"M11","name":"第一项"},{"mid":"M12","name":"第二项"}"""
        fun data(rows: String, meta: String) = obj("""{"body":{"singer":{"list":[$rows]},"album":{"list":[$rows]}},"meta":$meta}""")
        val short = data(rows, """{"sum":95}""")
        val jump = data(rows, """{"sum":95,"nextpage":4}""")
        val last = data(rows, """{"sum":83,"nextpage":0}""")
        val repeated = data(rows, """{"sum":95,"nextpage":2}""")
        for (page in listOf(parseQqArtistSearchPage(short, 21, 20), parseQqAlbumSearchPage(short, 21, 20))) {
            assertEquals(1, page.items.size)
            assertEquals(40, page.nextOffset)
        }
        assertEquals(60, parseQqArtistSearchPage(jump, 20, 20).nextOffset)
        assertEquals(60, parseQqAlbumSearchPage(jump, 20, 20).nextOffset)
        assertNull(parseQqArtistSearchPage(last, 80, 20).nextOffset)
        assertNull(parseQqAlbumSearchPage(last, 80, 20).nextOffset)
        assertThrows(CatalogLoadException::class.java) { parseQqArtistSearchPage(repeated, 20, 20) }
        assertThrows(CatalogLoadException::class.java) { parseQqAlbumSearchPage(repeated, 20, 20) }
    }

    @Test fun qqCatalogKeepsConflictingPairsAndCountsDuplicateAndInvalidRows() {
        val rows = """[
            {"songInfo":{"id":42,"mid":"M42","name":"原曲"}},
            {"songInfo":{"id":43,"mid":"M42","name":"另一首"}},
            {"songInfo":{"id":42,"mid":"M42","name":"重复条目"}},
            {"songInfo":{"id":44}}
        ]"""
        for ((listKey, totalKey) in listOf("songList" to "totalNum", "songlist" to "total_song")) {
            val data = obj("""{"$listKey":$rows,"$totalKey":25}""")
            val page = parseQqCatalogSongPage(data, listKey, totalKey, offset = 20, limit = 4)
            assertEquals(listOf(42L, 43L), page.items.map { it.id })
            assertEquals(listOf("原曲", "另一首"), page.items.map { it.title })
            assertEquals(24, page.nextOffset)
            assertEquals(25, page.total)
        }
    }

    @Test fun kugouUsesRawPageSlotAndRetainsRealTrackMetadata() {
        val row = """{"MixSongID":52,"SongName":"<em>曲名</em>.mp3","FileHash":"123456789abcdef0123456789abcdef0","SingerName":"歌手","Duration":180}"""
        val page = kugou("""{"status":1,"errcode":0,"data":{"total":45,"lists":[{},$row]}}""", 21)
        assertEquals(40, page.nextOffset)
        assertEquals("曲名", page.items.single().title)
        assertEquals(180000L, page.items.single().durationMs)
        assertEquals("123456789abcdef0123456789abcdef0", page.items.single().remoteId)
        val filtered = kugou("""{"status":1,"data":{"total":45,"lists":[{}]}}""")
        assertTrue(filtered.items.isEmpty())
        assertEquals(20, filtered.nextOffset)
    }

    @Test fun kugouDistinguishesMissingRowsAndErrorsFromAnEmptyArray() {
        assertNull(kugou("""{"status":1,"data":{"total":0,"lists":[]}}""").nextOffset)
        for (body in listOf(
            """{"status":0,"data":{"lists":[]}}""", """{"status":1,"errcode":7,"data":{"lists":[]}}""",
            """{"status":1,"data":{}}""", """{"status":1,"data":{"lists":[{"SongName":"只有标题"}]}}""",
        )) assertThrows(CatalogLoadException::class.java) { kugou(body) }
    }

    @Test fun qishuiReadsRootOrDataCursorsEvenWhenAWholePageIsFiltered() {
        val first = qishui("""{"status_code":0,"has_more":1,"next_real_offset":47,"data":{"list":[{"item_id":"0","title":"无标识"}]}}""")
        assertTrue(first.items.isEmpty())
        assertEquals(47, first.nextOffset)
        val second = qishui("""{"data":{"list":[{"item_id":"98","title":"可收藏的歌"}],"has_more":true,"next_offset":63}}""", 47)
        assertEquals("98", second.items.single().remoteId)
        assertEquals(63, second.nextOffset)
        assertNull(qishui("""{"data":{"list":[],"has_more":false,"next_cursor":0}}""", 63).nextOffset)
    }

    @Test fun qishuiRejectsFailedEnvelopeAndUnusableContinuation() {
        assertTrue(qishui("""{"status_code":0,"data":{"list":[]}}""").items.isEmpty())
        val declined = assertThrows(CatalogLoadException::class.java) { qishui("""{"status_code":14,"data":{"list":[]}}""") }
        assertTrue(declined.message.orEmpty().contains("14"))
        val withheld = assertThrows(CatalogLoadException::class.java) {
            qishui("""{"data":{"extra":{"empty_search":1},"list":[],"has_more":false}}""")
        }
        assertTrue(withheld.message.orEmpty().contains("未提供单曲搜索结果"))
        for (body in listOf(
            """{"extra":{"empty_search":[]},"data":{"list":[]}}""", """{"data":{"list":[],"base_resp":{"status_code":13}}}""",
            """{"status_code":0,"data":{}}""", """{"data":{"list":{},"has_more":false}}""",
            """{"data":{"list":[],"has_more":true}}""", """{"data":{"list":[],"has_more":true,"next_offset":20}}""",
            """{"data":{"list":[],"next_offset":"invalid"}}""", """{"data":{"list":[],"has_more":"unknown"}}""",
        )) assertThrows(CatalogLoadException::class.java) { qishui(body, 20) }
    }
}
