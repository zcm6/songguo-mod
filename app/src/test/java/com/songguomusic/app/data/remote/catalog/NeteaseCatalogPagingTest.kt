package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.screens.catalog.CatalogLoadAllResult
import com.songguomusic.app.ui.screens.catalog.CatalogSectionState
import com.songguomusic.app.ui.screens.catalog.mergeCatalogSectionPage
import com.songguomusic.app.ui.screens.catalog.runCatalogLoadAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseCatalogPagingTest {
    private fun parseShortPage(fields: String = "", ids: List<Int> = (31..40).toList()): CatalogPage<Song> {
        val rows = ids.joinToString(",") { id ->
            """{"id":$id,"name":"曲目$id","ar":[],"al":{"id":1,"name":"专辑"},"dt":80000}"""
        }
        val root = Json.parseToJsonElement("""{"code":200,"songs":[$rows]$fields}""").jsonObject
        return parseNeteaseArtistSongs(root, offset = 30, limit = 30, json = Json)
    }

    @Test fun shortPageWithoutPaginationMetadataKeepsRawCountThroughRepository() = runBlocking {
        val artist = CatalogArtist(MusicSource.NETEASE, "123", "歌手")
        val cache = CatalogMetadataCache()
        val key = CatalogMetadataChange(artist.source, CatalogMetadataKind.ARTIST_SONGS, artist.id, offset = 30, limit = 30)
        cache.read(key, 180_000L, force = false) { CatalogMetadataPayload(songs = parseShortPage()) }
        val page = MusicCatalogRepository(emptyList(), cache).getArtistSongs(artist, offset = 30)
        assertEquals(10, page.items.size)
        assertEquals(10, page.rawItemCount)
        assertNull(page.total)
        assertNull(page.nextOffset)
        assertNull(page.stalledReason)
        assertFalse(page.paginationExplicitlyEnded)
    }

    @Test fun explicitEndUsesServerRowsBeforeDeduplication() {
        val ids = List(10) { 31 }
        val last = parseShortPage(""","total":40""", ids)
        assertEquals(1, last.items.size)
        assertEquals(10, last.rawItemCount)
        assertTrue(last.paginationExplicitlyEnded)
        assertTrue(parseShortPage(""","more":false""").paginationExplicitlyEnded)
        assertFalse(parseShortPage(""","total":-1""").paginationExplicitlyEnded)
        val more = parseShortPage(""","total":90""", ids)
        assertFalse(more.paginationExplicitlyEnded)
        assertEquals(40, more.nextOffset)
    }

    @Test fun emptyPagePreservesEitherServerSignalEvenWhenMoreIsFalse() {
        fun parse(fields: String) = parseNeteaseArtistSongs(
            Json.parseToJsonElement("""{"code":200,"songs":[],$fields}""").jsonObject, 30, 30, Json,
        )
        for (fields in listOf(""""more":true""", """"total":90""", """"more":false,"total":90""")) {
            val page = parse(fields)
            assertEquals(0, page.rawItemCount)
            assertFalse(page.stalledReason.isNullOrBlank())
            assertNull(page.nextOffset)
        }
        assertNull(parse(""""more":false,"total":30""").stalledReason)
    }

    @Test fun cachedEmptyPageWithAnOutstandingTotalIsStillRetryable() = runBlocking {
        val artist = CatalogArtist(MusicSource.NETEASE, "123", "歌手")
        val cache = CatalogMetadataCache()
        val key = CatalogMetadataChange(artist.source, CatalogMetadataKind.ARTIST_SONGS, artist.id, offset = 30, limit = 30)
        cache.read(key, 180_000L, force = false) {
            CatalogMetadataPayload(songs = CatalogPage(emptyList(), total = 90))
        }
        val page = MusicCatalogRepository(emptyList(), cache).getArtistSongs(artist, offset = 30)
        assertFalse(page.stalledReason.isNullOrBlank())
        assertNull(page.nextOffset)
        assertEquals(90, page.total)
    }

    @Test fun emptySecondPageIsIncompleteAndRetriesTheSameOffsetThroughRepository() = runBlocking {
        val offsets = mutableListOf<Int>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val offset = request.url.queryParameter("offset")!!.toInt()
            offsets += offset
            val body = if (offsets.size == 2) {
                """{"code":200,"total":2,"more":true,"songs":[]}"""
            } else {
                """{"code":200,"total":2,"more":${offset == 0},"songs":[{"id":${offset + 1},"name":"曲目","ar":[],"al":{"id":1,"name":"专辑"},"dt":80000}]}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        try {
            val provider = NeteaseCatalogProvider(CatalogHttp(client, Json), Json)
            val repository = MusicCatalogRepository(listOf(provider))
            val artist = CatalogArtist(MusicSource.NETEASE, "123", "歌手")
            var state = CatalogSectionState<Song>()
            suspend fun load() = runCatalogLoadAll(
                isOwnerCurrent = { true }, readState = { state }, writeState = { state = it },
                fetchPage = { offset, force -> repository.getArtistSongs(artist, offset, 1, force) to true },
                recordPage = { offset, page, previous -> mergeCatalogSectionPage(previous, page, offset, Song::stableKey) },
            )
            assertTrue(load() is CatalogLoadAllResult.Incomplete)
            assertFalse(state.isPaginationComplete)
            assertEquals(1, state.stalledOffset)
            assertEquals(1, state.retryOffset)
            assertEquals(listOf(1L), state.items.map { it.id })
            assertTrue(load() is CatalogLoadAllResult.Complete)
            assertEquals(listOf(0, 1, 1), offsets)
            assertEquals(listOf(1L, 2L), state.items.map { it.id })
        } finally {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }
}
