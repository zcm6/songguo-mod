package com.songguomusic.app.data.remote

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KugouDirectoryValidationTest {
    private fun rows(json: String) = extractKugouPlaylistRows(Json.parseToJsonElement(json).jsonObject)

    @Test fun knownEmptyDirectoriesAreValid() {
        assertEquals(emptyList<KugouPlaylistRow>(), rows("""{"data":{"info":[]}}"""))
        assertEquals(emptyList<KugouPlaylistRow>(), rows("""{"data":{"info":{"collect":[],"self":[]}}}"""))
        assertEquals(emptyList<KugouPlaylistRow>(), rows("""{"plist":{"list":{"info":[]}}}"""))
    }

    @Test fun directoryOrderAndOwnershipSurviveShapeChecks() {
        val categorized = rows("""{"data":{"info":{"collect":[{"name":"A"}],"self":[{"name":"B"}]},"list":[{"name":"C"}]}}""")
        assertEquals(listOf(KugouPlaylistCategory.COLLECTED, KugouPlaylistCategory.CREATED, KugouPlaylistCategory.UNKNOWN),
            categorized.map { it.category })
    }

    @Test fun malformedOrMissingRowsFailTheWholeRefresh() {
        for (json in listOf("""{"data":{}}""", """{"data":{"info":null}}""",
            """{"data":{"info":{"self":[{"name":"A"}],"collect":{}}}}""",
            """{"data":{"info":[{"name":"A"},null]}}""", """{"plist":{"list":{"info":false}}}""")) {
            assertThrows(IllegalStateException::class.java) { rows(json) }
        }
    }

    @Test fun multiPageCatalogLoadsAllPlaylistsAndStopsCleanlyOnRepeatedPage() = runBlocking {
        fun pagePayload(startId: Int, count: Int) = buildJsonObject {
            put("data", buildJsonObject {
                put("info", buildJsonArray {
                    for (i in 0 until count) {
                        add(buildJsonObject {
                            put("listid", startId + i)
                            put("name", "Playlist ${startId + i}")
                            put("type", 0)
                            put("source", 1)
                            put("list_create_userid", 0)
                        })
                    }
                })
            })
        }
        val fetchedPages = mutableListOf<Int>()
        val all = loadAllKugouCatalogPages(pageSize = 50) { page ->
            fetchedPages += page
            when (page) {
                1 -> pagePayload(1, 50)
                2 -> pagePayload(51, 12)
                else -> error("Should stop after short page 2")
            }
        }
        assertEquals(listOf(1, 2), fetchedPages)
        assertEquals(62, all.size)

        // If a server ignores `page` and repeats page 1 identically, pagination must stop immediately.
        val repeatedPages = mutableListOf<Int>()
        val deduped = loadAllKugouCatalogPages(pageSize = 50) { page ->
            repeatedPages += page
            pagePayload(1, 50)
        }
        assertEquals(listOf(1, 2), repeatedPages)
        assertEquals(50, deduped.size)
    }

    @Test fun zeroCreatorUserIdSelfPlaylistRemainsOwnedAndSoftDeletedRowsAreFiltered() {
        val selfWithZeroCreator = rows(
            """{"data":{"info":[{"listid":108,"name":"我的自建歌单","type":0,"source":1,"list_create_userid":0,"count":23}]}}""",
        ).single()
        val parsedOwned = parseKugouPlaylistRow(selfWithZeroCreator, ownerUserId = "99887766")
        assertNotNull(parsedOwned)
        assertTrue("Self playlist with list_create_userid=0 must stay owned", parsedOwned!!.owned)
        assertTrue(parsedOwned.writable)
        assertEquals("cloudlist:108", parsedOwned.id)

        val collectedOther = rows(
            """{"data":{"info":[{"listid":209,"name":"别人歌单","type":1,"source":1,"list_create_userid":12345,"global_collection_id":"collection_3_12345_1_0"}]}}""",
        ).single()
        val parsedCollected = parseKugouPlaylistRow(collectedOther, ownerUserId = "99887766")
        assertNotNull(parsedCollected)
        assertFalse(parsedCollected!!.owned)

        val deletedRow = rows(
            """{"data":{"info":[{"listid":310,"name":"已删除","type":0,"source":1,"is_del":1}]}}""",
        ).single()
        assertNull(parseKugouPlaylistRow(deletedRow, ownerUserId = "99887766"))
    }

    @Test fun collectedAlbumsSurviveNonMusicSourcesAndFallbackAlbumIdFields() {
        val mixedRows = rows(
            """{"data":{"info":[
                {"listid":1,"name":"我喜欢","type":0,"source":1,"is_def":2},
                {"listid":2,"name":"飙升榜","type":1,"source":3,"specialid":8888},
                {"listid":3,"name":"有声书","type":1,"source":5},
                {"listid":4,"name":"已下架旧专辑","type":1,"source":2,"musiclib_id":0,"list_create_listid":0},
                {"listid":5,"name":"正常专辑A","type":1,"source":2,"musiclib_id":900123,"count":12,"authors":[{"author_id":7,"author_name":"周杰伦"}]},
                {"listid":6,"name":"备用ID专辑B","type":1,"source":2,"musiclib_id":0,"list_create_listid":900456,"list_create_username":"陈奕迅","count":10},
                {"listid":7,"name":"已删专辑","type":1,"source":2,"musiclib_id":900789,"is_del":1}
            ]}}""",
        )
        val albums = parseKugouCollectedAlbumsFromRows(mixedRows)
        assertEquals(listOf("900123", "900456"), albums.map { it.id })
        assertEquals("周杰伦", albums[0].artistName)
        assertEquals("陈奕迅", albums[1].artistName)
        assertEquals(12, albums[0].songCount)
        assertEquals(10, albums[1].songCount)
    }

    @Test fun kugouCatalogAndSongPaginationSurvivePartialPagesAndExceed3000Tracks() = runBlocking {
        // Catalog page 1 has 49 rows (< pageSize=50) while server reports total=70 -> must fetch page 2!
        fun catalogPage(startId: Int, count: Int, total: Int) = buildJsonObject {
            put("data", buildJsonObject {
                put("total", total)
                put("info", buildJsonArray {
                    for (i in 0 until count) {
                        add(buildJsonObject {
                            put("listid", startId + i)
                            put("name", "PL ${startId + i}")
                            put("type", 0)
                            put("source", 1)
                            put("list_create_userid", 0)
                        })
                    }
                })
            })
        }
        val visited = mutableListOf<Int>()
        val catalog = loadAllKugouCatalogPages(pageSize = 50) { page ->
            visited += page
            when (page) {
                1 -> catalogPage(1, 49, total = 70)
                2 -> catalogPage(51, 20, total = 70)
                else -> error("Unexpected catalog page $page")
            }
        }
        assertEquals(listOf(1, 2), visited)
        assertEquals(69, catalog.size)

        // Song pagination: partial intermediate page (299/300) when total=662 must continue.
        assertTrue(
            shouldContinueKugouSongPagination(
                cursorEnd = 300,
                pageNum = 1,
                pageSize = 300,
                pageRowsSize = 299,
                total = 662,
                previousPageKeys = emptyList(),
                currentPageKeys = listOf("a", "b"),
            ),
        )
        // Playlists exceeding the old 3,000-track cap must continue past page 10.
        assertTrue(
            shouldContinueKugouSongPagination(
                cursorEnd = 3_300,
                pageNum = 11,
                pageSize = 300,
                pageRowsSize = 300,
                total = 4_500,
                previousPageKeys = listOf("p10"),
                currentPageKeys = listOf("p11"),
            ),
        )
        // Stop cleanly once cursorEnd reaches total, or on repeated identical page, or empty page.
        assertFalse(
            shouldContinueKugouSongPagination(
                cursorEnd = 4_500,
                pageNum = 15,
                pageSize = 300,
                pageRowsSize = 300,
                total = 4_500,
                previousPageKeys = listOf("p14"),
                currentPageKeys = listOf("p15"),
            ),
        )
        assertFalse(
            shouldContinueKugouSongPagination(
                cursorEnd = 600,
                pageNum = 2,
                pageSize = 300,
                pageRowsSize = 300,
                total = 1_200,
                previousPageKeys = listOf("same1", "same2"),
                currentPageKeys = listOf("same1", "same2"),
            ),
        )
        assertFalse(
            shouldContinueKugouSongPagination(
                cursorEnd = 600,
                pageNum = 2,
                pageSize = 300,
                pageRowsSize = 0,
                total = 1_200,
                previousPageKeys = listOf("a"),
                currentPageKeys = emptyList(),
            ),
        )
    }
}
