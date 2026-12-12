package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.catalog.CatalogMetadataChange
import com.songguomusic.app.data.remote.catalog.CatalogMetadataKind
import com.songguomusic.app.data.remote.catalog.parseNeteaseArtistSongs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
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

    @Test
    fun neteaseEmptyPageJsonWithMoreTrueFlowsIntoStallAndIncompleteLoadAll() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        val page0Json = """
            {
              "code": 200,
              "more": true,
              "total": 90,
              "songs": [
                {"id": 101, "name": "Song 101", "ar": [{"id": 1, "name": "Artist"}], "al": {"id": 10, "name": "Album"}, "dt": 180000},
                {"id": 102, "name": "Song 102", "ar": [{"id": 1, "name": "Artist"}], "al": {"id": 10, "name": "Album"}, "dt": 180000}
              ]
            }
        """.trimIndent()
        val emptyStalledPageJson = """{"code":200,"more":true,"total":90,"songs":[]}"""
        val recoveredPageJson = """
            {
              "code": 200,
              "more": false,
              "total": 31,
              "songs": [
                {"id": 103, "name": "Song 103", "ar": [{"id": 1, "name": "Artist"}], "al": {"id": 10, "name": "Album"}, "dt": 180000}
              ]
            }
        """.trimIndent()

        val pages = CatalogLoadedPages<Song>(Song::platformRowKey)
        val parsedPage0 = parseNeteaseArtistSongs(json.parseToJsonElement(page0Json).jsonObject, offset = 0, limit = 30, json = json)
        var state = pages.record(artistSongsRequest(0), parsedPage0, CatalogSectionState())
        assertEquals(2, state.nextOffset)
        assertFalse(state.isPaginationComplete)

        val parsedEmpty = parseNeteaseArtistSongs(json.parseToJsonElement(emptyStalledPageJson).jsonObject, offset = 30, limit = 30, json = json)
        assertFalse("Provider must surface stalledReason on empty more=true page", parsedEmpty.stalledReason.isNullOrBlank())
        assertNull(parsedEmpty.nextOffset)

        // Feed real parsed empty page at offset 30 (simulating page 1 of a 30-item first page).
        val page0Full = CatalogPage(items = parsedPage0.items, nextOffset = 30, total = 90)
        val pagesFrom30 = CatalogLoadedPages<Song>(Song::platformRowKey)
        state = pagesFrom30.record(artistSongsRequest(0), page0Full, CatalogSectionState())
        state = pagesFrom30.record(artistSongsRequest(30), parsedEmpty, state)
        assertNull(state.nextOffset)
        assertNotNull(state.stalledReason)
        assertEquals(30, state.stalledOffset)
        assertFalse("Stalled empty page must never report pagination complete", state.isPaginationComplete)

        // Trigger loadAll while server still returns empty more=true JSON -> must return Incomplete and retain retry offset 30.
        val attempted = mutableListOf<Pair<Int, Boolean>>()
        val incomplete = runCatalogLoadAll(
            isOwnerCurrent = { true },
            readState = { state },
            writeState = { state = it },
            fetchPage = { offset, force ->
                attempted += offset to force
                parseNeteaseArtistSongs(json.parseToJsonElement(emptyStalledPageJson).jsonObject, offset, 30, json) to true
            },
            recordPage = { offset, page, previous ->
                pagesFrom30.record(artistSongsRequest(offset), page, previous)
            },
        )
        assertEquals(listOf(30 to true), attempted)
        assertTrue("Empty more=true page must return Incomplete instead of Complete", incomplete is CatalogLoadAllResult.Incomplete)
        assertEquals(listOf(101L, 102L), (incomplete as CatalogLoadAllResult.Incomplete).loadedSongs.map(Song::id))
        assertEquals(30, state.retryOffset)
        assertEquals(30, state.stalledOffset)
        assertFalse(state.isPaginationComplete)

        // Retry again once server returns remaining tracks -> recovers to Complete.
        val recovered = runCatalogLoadAll(
            isOwnerCurrent = { true },
            readState = { state },
            writeState = { state = it },
            fetchPage = { offset, force ->
                attempted += offset to force
                parseNeteaseArtistSongs(json.parseToJsonElement(recoveredPageJson).jsonObject, offset, 30, json) to true
            },
            recordPage = { offset, page, previous ->
                pagesFrom30.record(artistSongsRequest(offset), page, previous)
            },
        )
        assertEquals(listOf(30 to true, 30 to true), attempted)
        assertTrue(recovered is CatalogLoadAllResult.Complete)
        assertEquals(listOf(101L, 102L, 103L), (recovered as CatalogLoadAllResult.Complete).songs.map(Song::id))
        assertNull(state.stalledReason)
        assertNull(state.stalledOffset)
        assertTrue(state.isPaginationComplete)
    }

    @Test
    fun playNextBatchDiscardsResultsAndSkipsNoticeWhenQueueSwitchesMidBatch() = runBlocking {
        var queueGuardEpoch = 1L
        val capturedEpoch = queueGuardEpoch
        val resolvedOrder = mutableListOf<Long>()
        val committedBatches = mutableListOf<List<Song>>()
        val tracks = listOf(song(1L), song(2L), song(3L))

        val outcome = runGuardedPlayNextBatch(
            tracks = tracks,
            isCurrent = { queueGuardEpoch == capturedEpoch },
            resolve = { track ->
                resolvedOrder += track.id
                // Simulate user switching to a new playback queue while track 1 is resolving.
                if (track.id == 1L) queueGuardEpoch++
                track.copy(remoteStreamUrl = "https://cdn.example.org/${track.id}.mp3")
            },
            commit = { committedBatches += it },
        )

        assertTrue("Stale batch must be marked discarded", outcome.discarded)
        assertEquals(0, outcome.committed)
        assertNull("Discarded batch must not emit a success or failure notice", outcome.message)
        assertTrue("New playback queue must never be mutated by stale batch", committedBatches.isEmpty())
        assertEquals("Should stop resolving remaining tracks once guard invalidates", listOf(1L), resolvedOrder)
    }

    @Test
    fun playNextBatchDiscardsBeforeCommitWhenGuardInvalidatesAfterFinalResolution() = runBlocking {
        var guardValid = true
        val committedBatches = mutableListOf<List<Song>>()
        val tracks = listOf(song(10L), song(11L))

        var checksAfterSecondResolve = 0
        val outcome = runGuardedPlayNextBatch(
            tracks = tracks,
            isCurrent = {
                if (!guardValid) false
                else {
                    if (checksAfterSecondResolve > 0) {
                        guardValid = false
                        false
                    } else true
                }
            },
            resolve = { track ->
                if (track.id == 11L) checksAfterSecondResolve = 1
                track.copy(remoteStreamUrl = "https://cdn.example.org/${track.id}.mp3")
            },
            commit = { committedBatches += it },
        )

        assertTrue(outcome.discarded)
        assertNull(outcome.message)
        assertTrue(committedBatches.isEmpty())
    }

    @Test
    fun playNextBatchCommitsInOrderWhenGuardRemainsCurrent() = runBlocking {
        val committedBatches = mutableListOf<List<Song>>()
        val tracks = listOf(song(21L), song(22L))

        val outcome = runGuardedPlayNextBatch(
            tracks = tracks,
            isCurrent = { true },
            resolve = { track -> track.copy(remoteStreamUrl = "https://cdn.example.org/${track.id}.mp3") },
            commit = { committedBatches += it },
        )

        assertFalse(outcome.discarded)
        assertFalse(outcome.failure)
        assertEquals(2, outcome.committed)
        assertEquals("已将 2 首歌曲按原顺序设为下一首", outcome.message)
        assertEquals(1, committedBatches.size)
        assertEquals(listOf(21L, 22L), committedBatches.single().map(Song::id))
    }

    @Test
    fun playNextBatchEmitsNoticeAndFinishesSelectionWhenCommitIncrementsPlaybackEpoch() = runBlocking {
        var historyPlaybackIntentEpoch = 10L
        val capturedEpoch = historyPlaybackIntentEpoch
        var routeRevision = 3L
        val capturedRevision = routeRevision
        val committedBatches = mutableListOf<List<Song>>()
        val notices = mutableListOf<Pair<String, Boolean>>()
        var completedCount = 0
        val tracks = listOf(song(31L), song(32L))

        val outcome = runGuardedPlayNextBatch(
            tracks = tracks,
            isCurrent = { routeRevision == capturedRevision && historyPlaybackIntentEpoch == capturedEpoch },
            resolve = { track -> track.copy(remoteStreamUrl = "https://cdn.example.org/${track.id}.mp3") },
            commit = { batch ->
                // Simulate PlayerController.playNextBatch -> placeNext incrementing historyPlaybackIntentEpoch++.
                historyPlaybackIntentEpoch += batch.size
                committedBatches += batch
            },
            isRouteCurrent = { routeRevision == capturedRevision },
            onNotice = { message, failure -> notices += message to failure },
            onCompleted = { completedCount++ },
        )

        assertFalse("Self-induced epoch increment during commit must not discard feedback", outcome.discarded)
        assertFalse(outcome.failure)
        assertEquals(2, outcome.committed)
        assertEquals(listOf(31L, 32L), committedBatches.single().map(Song::id))
        assertEquals(listOf("已将 2 首歌曲按原顺序设为下一首" to false), notices)
        assertEquals("selection::finish callback must run after full commit", 1, completedCount)

        // Partial commit with self-induced epoch increment must still post partial notice without exiting selection.
        val partialCapturedEpoch = historyPlaybackIntentEpoch
        val partialNotices = mutableListOf<Pair<String, Boolean>>()
        var partialCompleted = 0
        val partialOutcome = runGuardedPlayNextBatch(
            tracks = tracks,
            isCurrent = { routeRevision == capturedRevision && historyPlaybackIntentEpoch == partialCapturedEpoch },
            resolve = { track ->
                if (track.id == 31L) track.copy(remoteStreamUrl = "https://cdn.example.org/31.mp3") else null
            },
            commit = { batch -> historyPlaybackIntentEpoch += batch.size },
            isRouteCurrent = { routeRevision == capturedRevision },
            onNotice = { message, failure -> partialNotices += message to failure },
            onCompleted = { partialCompleted++ },
        )
        assertFalse(partialOutcome.discarded)
        assertEquals(1, partialOutcome.committed)
        assertEquals(listOf("已按原顺序加入下一首 1/2 首，其余歌曲暂时无法播放" to false), partialNotices)
        assertEquals(0, partialCompleted)

        // Queue change BEFORE commit must still discard and suppress both notice and onCompleted.
        var staleEpoch = 50L
        val staleCaptured = staleEpoch
        val staleCommitted = mutableListOf<List<Song>>()
        val staleNotices = mutableListOf<Pair<String, Boolean>>()
        var staleCompleted = 0
        val staleOutcome = runGuardedPlayNextBatch(
            tracks = tracks,
            isCurrent = { routeRevision == capturedRevision && staleEpoch == staleCaptured },
            resolve = { track ->
                if (track.id == 31L) staleEpoch++
                track.copy(remoteStreamUrl = "https://cdn.example.org/${track.id}.mp3")
            },
            commit = { batch ->
                staleEpoch += batch.size
                staleCommitted += batch
            },
            isRouteCurrent = { routeRevision == capturedRevision },
            onNotice = { message, failure -> staleNotices += message to failure },
            onCompleted = { staleCompleted++ },
        )
        assertTrue(staleOutcome.discarded)
        assertTrue(staleCommitted.isEmpty())
        assertTrue(staleNotices.isEmpty())
        assertEquals(0, staleCompleted)
    }

    @Test
    fun neteaseSubsequentEmptyPageMissingTotalAndMoreUsesInheritedTotalAndRecoversOnRetry() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        fun songsJsonRange(ids: IntRange, more: Boolean, total: Int): String {
            val rows = ids.joinToString(",") { id ->
                """{"id":$id,"name":"Song $id","ar":[{"id":1,"name":"Artist"}],"al":{"id":10,"name":"Album"},"dt":180000}"""
            }
            return """{"code":200,"more":$more,"total":$total,"songs":[$rows]}"""
        }
        val page0Json = songsJsonRange(1..30, more = true, total = 90)
        // Missing both `more` and `total`: single-page parser returns nextOffset = null, stalledReason = null.
        val bareEmptyPageJson = """{"code":200,"songs":[]}"""
        val page1RecoveredJson = songsJsonRange(31..60, more = true, total = 90)
        val page2RecoveredJson = songsJsonRange(61..90, more = false, total = 90)

        val parsedPage0 = parseNeteaseArtistSongs(json.parseToJsonElement(page0Json).jsonObject, offset = 0, limit = 30, json = json)
        assertEquals(30, parsedPage0.items.size)
        assertEquals(30, parsedPage0.nextOffset)
        assertEquals(90, parsedPage0.total)

        val parsedBareEmpty = parseNeteaseArtistSongs(json.parseToJsonElement(bareEmptyPageJson).jsonObject, offset = 30, limit = 30, json = json)
        assertTrue(parsedBareEmpty.items.isEmpty())
        assertNull(parsedBareEmpty.nextOffset)
        assertNull(parsedBareEmpty.total)
        assertNull(parsedBareEmpty.stalledReason)

        val pages = CatalogLoadedPages<Song>(Song::platformRowKey)
        var state = pages.record(artistSongsRequest(0), parsedPage0, CatalogSectionState())
        state = pages.record(artistSongsRequest(30), parsedBareEmpty, state)
        assertNull("Stalled bare empty page must clear nextOffset", state.nextOffset)
        assertEquals(90, state.total)
        assertNotNull("Inherited total=90 at offset=30 must flag stalledReason", state.stalledReason)
        assertEquals(30, state.stalledOffset)
        assertFalse("Must never report pagination complete with only 30/90 songs", state.isPaginationComplete)

        // First loadAll retries offset=30 (force=true); server still returns bare empty JSON -> Incomplete.
        val attempts = mutableListOf<Pair<Int, Boolean>>()
        val incomplete = runCatalogLoadAll(
            isOwnerCurrent = { true },
            readState = { state },
            writeState = { state = it },
            fetchPage = { offset, force ->
                attempts += offset to force
                parseNeteaseArtistSongs(json.parseToJsonElement(bareEmptyPageJson).jsonObject, offset, 30, json) to true
            },
            recordPage = { offset, page, previous ->
                pages.record(artistSongsRequest(offset), page, previous)
            },
        )
        assertEquals(listOf(30 to true), attempts)
        assertTrue("Bare empty page under inherited total must return Incomplete", incomplete is CatalogLoadAllResult.Incomplete)
        assertEquals(30, (incomplete as CatalogLoadAllResult.Incomplete).loadedSongs.size)
        assertEquals(30, state.stalledOffset)
        assertEquals(30, state.retryOffset)
        assertFalse(state.isPaginationComplete)

        // Second loadAll retries offset=30 and receives pages 31..60 and 61..90 -> Complete with all 90 songs.
        val recovered = runCatalogLoadAll(
            isOwnerCurrent = { true },
            readState = { state },
            writeState = { state = it },
            fetchPage = { offset, force ->
                attempts += offset to force
                val raw = when (offset) {
                    30 -> page1RecoveredJson
                    60 -> page2RecoveredJson
                    else -> error("Unexpected offset $offset")
                }
                parseNeteaseArtistSongs(json.parseToJsonElement(raw).jsonObject, offset, 30, json) to true
            },
            recordPage = { offset, page, previous ->
                pages.record(artistSongsRequest(offset), page, previous)
            },
        )
        assertEquals(listOf(30 to true, 30 to true, 60 to false), attempts)
        assertTrue("Retry returning remaining songs must recover to Complete", recovered is CatalogLoadAllResult.Complete)
        assertEquals((1L..90L).toList(), (recovered as CatalogLoadAllResult.Complete).songs.map(Song::id))
        assertNull(state.stalledReason)
        assertNull(state.stalledOffset)
        assertTrue(state.isPaginationComplete)
    }

    @Test
    fun neteaseNonEmptyShortPageMissingTotalAndMoreContinuesFromRawOffsetAndHandlesRetry() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        fun songsRows(ids: Iterable<Int>): String = ids.joinToString(",") { id ->
            """{"id":$id,"name":"Song $id","ar":[{"id":1,"name":"Artist"}],"al":{"id":10,"name":"Album"},"dt":180000}"""
        }
        val page0Json = """{"code":200,"more":true,"total":90,"songs":[${songsRows(1..30)}]}"""
        // Non-empty short page (10 raw rows, including 1 duplicate id=30) missing both `more` and `total`.
        // Continuation cursor must advance by rawItemCount (30 + 10 = 40), not deduplicated additions (9).
        val shortPageMissingFieldsJson = """{"code":200,"songs":[${songsRows(listOf(30) + (31..39).toList())}]}"""
        val page40Json = """{"code":200,"more":true,"total":90,"songs":[${songsRows(40..69)}]}"""
        val page70Json = """{"code":200,"more":false,"total":90,"songs":[${songsRows(70..89)}]}"""

        val parsedPage0 = parseNeteaseArtistSongs(json.parseToJsonElement(page0Json).jsonObject, offset = 0, limit = 30, json = json)
        val parsedShort = parseNeteaseArtistSongs(json.parseToJsonElement(shortPageMissingFieldsJson).jsonObject, offset = 30, limit = 30, json = json)
        assertNull(parsedShort.nextOffset)
        assertNull(parsedShort.total)
        assertEquals(10, parsedShort.rawItemCount)
        assertFalse(parsedShort.paginationExplicitlyEnded)

        // Feed page 0 and non-empty short page 1 -> must NOT complete early; must advance nextOffset to 40.
        val pages = CatalogLoadedPages<Song>(Song::platformRowKey)
        var state = pages.record(artistSongsRequest(0), parsedPage0, CatalogSectionState())
        state = pages.record(artistSongsRequest(30), parsedShort, state)
        assertEquals(39, state.items.size)
        assertEquals(90, state.total)
        assertEquals("Short page must advance cursor by rawItemCount (30 + 10 = 40)", 40, state.nextOffset)
        assertNull(state.stalledReason)
        assertFalse("Short page under inherited total=90 must never report Complete", state.isPaginationComplete)

        // First loadAll: offset 40 fails transiently -> must return retryable Incomplete retaining all 39 loaded songs.
        val attempts = mutableListOf<Pair<Int, Boolean>>()
        val failedAt40 = runCatalogLoadAll(
            isOwnerCurrent = { true },
            readState = { state },
            writeState = { state = it },
            fetchPage = { offset, force ->
                attempts += offset to force
                if (offset == 40) throw IllegalStateException("临时网络波动")
                error("Unexpected offset $offset")
            },
            recordPage = { offset, page, previous ->
                pages.record(artistSongsRequest(offset), page, previous)
            },
        )
        assertEquals(listOf(40 to false), attempts)
        assertTrue(failedAt40 is CatalogLoadAllResult.Incomplete)
        assertEquals(39, (failedAt40 as CatalogLoadAllResult.Incomplete).loadedSongs.size)
        assertEquals(40, state.retryOffset)
        assertFalse(state.isPaginationComplete)

        // Second loadAll: retries offset 40 (force=true), then 70 (more=false -> explicitly ended) -> Complete with all 89 unique tracks.
        val completed = runCatalogLoadAll(
            isOwnerCurrent = { true },
            readState = { state },
            writeState = { state = it },
            fetchPage = { offset, force ->
                attempts += offset to force
                val raw = when (offset) {
                    40 -> page40Json
                    70 -> page70Json
                    else -> error("Unexpected offset $offset")
                }
                parseNeteaseArtistSongs(json.parseToJsonElement(raw).jsonObject, offset, 30, json) to true
            },
            recordPage = { offset, page, previous ->
                pages.record(artistSongsRequest(offset), page, previous)
            },
        )
        assertEquals(listOf(40 to false, 40 to true, 70 to false), attempts)
        assertTrue(completed is CatalogLoadAllResult.Complete)
        assertEquals((1L..89L).toList(), (completed as CatalogLoadAllResult.Complete).songs.map(Song::id))
        assertNull(state.nextOffset)
        assertNull(state.stalledReason)
        assertTrue(state.isPaginationComplete)

        // Explicitly ended short page (`more=false`) must finish as Complete without inventing a continuation cursor.
        val explicitEndJson = """{"code":200,"more":false,"songs":[${songsRows(31..40)}]}"""
        val explicitPages = CatalogLoadedPages<Song>(Song::platformRowKey)
        var explicitState = explicitPages.record(artistSongsRequest(0), parsedPage0, CatalogSectionState())
        val parsedExplicitEnd = parseNeteaseArtistSongs(json.parseToJsonElement(explicitEndJson).jsonObject, offset = 30, limit = 30, json = json)
        assertTrue(parsedExplicitEnd.paginationExplicitlyEnded)
        explicitState = explicitPages.record(artistSongsRequest(30), parsedExplicitEnd, explicitState)
        assertNull(explicitState.nextOffset)
        assertNull(explicitState.stalledReason)
        assertTrue(explicitState.isPaginationComplete)
    }
}
