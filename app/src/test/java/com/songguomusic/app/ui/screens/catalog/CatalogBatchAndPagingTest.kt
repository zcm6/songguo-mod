package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.CatalogMetadataChange
import com.songguomusic.app.data.remote.catalog.CatalogMetadataKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogBatchAndPagingTest {
    private fun song(id: Long, source: MusicSource = MusicSource.NETEASE): Song = Song(
        id = id,
        title = "Track $id",
        artist = "Artist",
        album = "Album",
        albumId = 1L,
        durationMs = 180_000L,
        path = "",
        dateAddedSec = 0L,
        track = 0,
        source = source,
        remoteId = id.toString(),
    )

    private fun artistSongsRequest(offset: Int): CatalogMetadataChange = CatalogMetadataChange(
        source = MusicSource.NETEASE,
        kind = CatalogMetadataKind.ARTIST_SONGS,
        referenceId = "artist-1",
        secondaryId = null,
        offset = offset,
        limit = 30,
    )

    @Test
    fun batchFavoriteStopsImmediatelyWhenAccountChangesMidBatch() = runBlocking {
        var activeAccount: String? = "account-A"
        val writesByAccount = mutableMapOf<String, MutableList<Long>>()
        var writeAttempts = 0
        val tracks = listOf(song(1L), song(2L), song(3L))

        val outcome = runOwnerBoundBatch(
            tracks = tracks,
            initialExpectedOwner = "account-A",
            currentOwner = { activeAccount },
        ) { track, expectedOwner ->
            writeAttempts++
            assertEquals("account-A", expectedOwner)
            val current = activeAccount ?: error("not logged in")
            check(current == expectedOwner) { "网易云账号已变化，批量操作已停止" }
            writesByAccount.getOrPut(current) { mutableListOf() }.add(track.id)
            // Switch primary account right after the first track succeeds on A.
            if (track.id == 1L) {
                activeAccount = "account-B"
            }
            true
        }

        assertTrue(outcome.accountChanged)
        assertFalse(outcome.missingAccount)
        assertEquals(1, outcome.completed)
        assertEquals(0, outcome.failed)
        assertEquals(1, writeAttempts)
        assertEquals(listOf(1L), writesByAccount["account-A"])
        assertTrue(writesByAccount["account-B"].isNullOrEmpty())
    }

    @Test
    fun batchFavoriteStopsBeforeFirstWriteWhenAccountSwitchedWhileDialogOpen() = runBlocking {
        val activeAccount = "account-B"
        val writesByAccount = mutableMapOf<String, MutableList<Long>>()
        val tracks = listOf(song(10L), song(11L))

        val outcome = runOwnerBoundBatch(
            tracks = tracks,
            initialExpectedOwner = "account-A",
            currentOwner = { activeAccount },
        ) { track, _ ->
            writesByAccount.getOrPut(activeAccount) { mutableListOf() }.add(track.id)
            true
        }

        assertTrue(outcome.accountChanged)
        assertEquals(0, outcome.completed)
        assertTrue(writesByAccount.isEmpty())
    }

    @Test
    fun batchFavoriteAbortsImmediatelyWhenRepositoryThrowsAccountChanged() = runBlocking {
        var attempted = mutableListOf<Long>()
        val tracks = listOf(song(1L), song(2L), song(3L))

        val outcome = runOwnerBoundBatch(
            tracks = tracks,
            initialExpectedOwner = "account-A",
            currentOwner = { "account-A" },
        ) { track, _ ->
            attempted += track.id
            if (track.id == 2L) {
                throw IllegalStateException("网易云账号已变化，批量操作已停止")
            }
            true
        }

        assertTrue(outcome.accountChanged)
        assertEquals(1, outcome.completed)
        assertEquals(0, outcome.failed)
        assertEquals(listOf(1L, 2L), attempted)
    }

    @Test
    fun normalPagingDuplicatePagePreservesStallAndLoadAllReturnsIncomplete() = runBlocking {
        val pages = CatalogLoadedPages<Song>(Song::stableKey)
        val page0Songs = listOf(song(1L), song(2L))

        // Normal scroll: page 0 loads 2 tracks and server reports nextOffset = 30, total = 90.
        var state = pages.record(
            artistSongsRequest(0),
            CatalogPage(items = page0Songs, nextOffset = 30, total = 90),
            CatalogSectionState(),
        )
        assertEquals(30, state.nextOffset)
        assertNull(state.stalledReason)
        assertNull(state.stalledOffset)
        assertFalse(state.isPaginationComplete)

        // Normal scroll: page 1 returns duplicate tracks while server still claims nextOffset = 60.
        state = pages.record(
            artistSongsRequest(30),
            CatalogPage(items = page0Songs, nextOffset = 60, total = 90),
            state,
        )
        assertNull("Infinite scroll cursor must be cleared to prevent loop", state.nextOffset)
        assertNotNull("Pagination stall reason must be preserved", state.stalledReason)
        assertEquals(30, state.stalledOffset)
        assertFalse("Stalled section must not be treated as complete", state.isPaginationComplete)

        // Cache refresh replacing page 0 must keep the downstream stall state intact.
        state = pages.replace(
            artistSongsRequest(0),
            CatalogPage(items = page0Songs, nextOffset = 30, total = 90),
            state,
        )
        assertNotNull(state.stalledReason)
        assertEquals(30, state.stalledOffset)
        assertFalse(state.isPaginationComplete)

        // Trigger "Download All": retries offset 30, server still returns duplicates -> Incomplete.
        val retriedOffsets = mutableListOf<Pair<Int, Boolean>>()
        val result = runCatalogLoadAll(
            isOwnerCurrent = { true },
            readState = { state },
            writeState = { state = it },
            fetchPage = { offset, force ->
                retriedOffsets += offset to force
                CatalogPage(items = page0Songs, nextOffset = 60, total = 90) to true
            },
            recordPage = { offset, page, previous ->
                pages.record(artistSongsRequest(offset), page, previous)
            },
        )

        assertEquals(listOf(30 to true), retriedOffsets)
        assertTrue("Expected Incomplete instead of silent Complete truncation", result is CatalogLoadAllResult.Incomplete)
        val incomplete = result as CatalogLoadAllResult.Incomplete
        assertEquals(page0Songs, incomplete.loadedSongs)
        assertTrue(incomplete.reason.isNotBlank())
    }

    @Test
    fun stalledPaginationRecoversToCompleteWhenRetryReturnsRemainingSongs() = runBlocking {
        val pages = CatalogLoadedPages<Song>(Song::stableKey)
        val page0Songs = listOf(song(1L), song(2L))
        val page1Songs = listOf(song(3L), song(4L))

        var state = pages.record(
            artistSongsRequest(0),
            CatalogPage(items = page0Songs, nextOffset = 30, total = 90),
            CatalogSectionState(),
        )
        state = pages.record(
            artistSongsRequest(30),
            CatalogPage(items = page0Songs, nextOffset = 60, total = 90),
            state,
        )
        assertNotNull(state.stalledReason)
        assertEquals(30, state.stalledOffset)

        val result = runCatalogLoadAll(
            isOwnerCurrent = { true },
            readState = { state },
            writeState = { state = it },
            fetchPage = { offset, _ ->
                assertEquals(30, offset)
                CatalogPage(items = page1Songs, nextOffset = null, total = 32) to true
            },
            recordPage = { offset, page, previous ->
                pages.record(artistSongsRequest(offset), page, previous)
            },
        )

        assertTrue(result is CatalogLoadAllResult.Complete)
        assertEquals(page0Songs + page1Songs, (result as CatalogLoadAllResult.Complete).songs)
        assertNull(state.stalledReason)
        assertNull(state.stalledOffset)
        assertTrue(state.isPaginationComplete)
    }

    @Test
    fun normalPagingBackwardsCursorPreservesStallReasonAndOffset() {
        val page0 = mergeCatalogSectionPage(
            previous = CatalogSectionState(),
            page = CatalogPage(items = listOf(song(1L)), nextOffset = 30, total = 90),
            requestedOffset = 0,
            key = Song::stableKey,
        )
        val stalled = mergeCatalogSectionPage(
            previous = page0,
            page = CatalogPage(items = listOf(song(2L)), nextOffset = 30, total = 90),
            requestedOffset = 30,
            key = Song::stableKey,
        )
        assertNull(stalled.nextOffset)
        assertEquals("分页游标停滞，未能确认已加载全部歌曲", stalled.stalledReason)
        assertEquals(30, stalled.stalledOffset)
        assertFalse(stalled.isPaginationComplete)
    }
}
