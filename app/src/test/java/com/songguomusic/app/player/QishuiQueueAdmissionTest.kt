package com.songguomusic.app.player

import com.songguomusic.app.data.local.resolveSavedPlaybackQueue
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.QishuiSongProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiQueueAdmissionTest {
    @Test fun onlyChangesToPlaybackIdentityRetireTheCurrentQishuiStream() {
        val account = PlatformSession(MusicSource.QISHUI, loggedIn = true, writeReady = true,
            userId = "fixture", credentialGeneration = "first")
        assertTrue(sameQishuiPlaybackAccount(null, null))
        assertTrue(sameQishuiPlaybackAccount(account, account.copy(nickname = "profile refreshed")))
        assertFalse(sameQishuiPlaybackAccount(null, account))
        assertFalse(sameQishuiPlaybackAccount(account, null))
        assertFalse(sameQishuiPlaybackAccount(account, account.copy(loggedIn = false)))
        assertFalse(sameQishuiPlaybackAccount(account, account.copy(userId = "other")))
        assertFalse(sameQishuiPlaybackAccount(account, account.copy(credentialGeneration = "second")))
    }

    private val local = Song(id = 7L, title = "Local", artist = "Artist", album = "Album", albumId = 5L,
        durationMs = 120_000L, path = null, dateAddedSec = 4L, track = 1)
    private val catalog = local.copy(id = 80L, source = MusicSource.QISHUI, remoteId = "180",
        title = "Catalog song", remoteArtworkUrl = "https://example.invalid/cover",
        remoteStreamUrl = "https://example.invalid/legacy-audio", remoteHeaders = mapOf("X-Fixture" to "legacy"),
        platformData = mapOf("album_id" to "19", "playback_old" to "stale"),
        externalPlaybackUri = "https://example.invalid/external", isTrial = true)
    private val invalidCatalog = catalog.copy(remoteId = null)
    private val other = local.copy(id = 91L, source = MusicSource.KUGOU, remoteId = "91",
        remoteStreamUrl = "https://example.invalid/neighbor")

    @Test fun legacySelectionKeepsItsOwnMetadataPositionAndNeighborsWithoutRestoringAnyTransport() = runBlocking<Unit> {
        val queue = listOf(local, catalog.copy(title = "First occurrence"), other, catalog)
        val savedIndex = 3
        val savedPosition = 52_345L
        val fromDisk = requireNotNull(resolveSavedPlaybackQueue(queue, queue.map(Song::id), savedIndex, null) {
            error("An embedded online queue cannot fall back to local files")
        })
        val restored = fromDisk.songs.map { it.restoredQueueMetadata() }
        val selected = requireNotNull(planPlaybackTimelineRecovery(restored, catalog.stableKey, savedPosition, fromDisk.index))
        assertEquals(savedIndex, selected.index)
        assertEquals(savedPosition, selected.positionMs)
        assertTrue(selected.lazyQueue)
        assertEquals(queue.map(Song::stableKey), restored.map(Song::stableKey))
        assertSame(local, restored[0])
        assertSame(other, restored[2])
        assertEquals(catalog.title, selected.song.title)
        assertEquals(catalog.remoteId, selected.song.remoteId)
        assertEquals(catalog.remoteArtworkUrl, selected.song.remoteArtworkUrl)
        assertEquals(mapOf("album_id" to "19"), selected.song.platformData)
        for (row in listOf(restored[1], selected.song)) {
            assertNull(row.remoteStreamUrl)
            assertNull(row.externalPlaybackUri)
            assertTrue(row.remoteHeaders.isEmpty())
            assertFalse(row.isTrial)
        }
    }

    @Test fun restoredPreviewUsesOriginalCatalogDurationForNewLogin() {
        val preview = catalog.copy(durationMs = 60_001L, platformData = mapOf(
            QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY to "294600",
            QishuiSongProvider.QISHUI_STREAM_TYPE_KEY to "m4a",
        ))
        val restored = preview.restoredQueueMetadata()
        assertEquals(294_600L, restored.durationMs)
        assertFalse(restored.isTrial)
        assertTrue(restored.platformData.isEmpty())
        assertNull(restored.remoteStreamUrl)
    }

    @Test fun validQishuiCatalogRowsAreAdmittedWhileMissingIdsAreRejected() {
        val (admitted, index) = requireNotNull(
            inAppQueueSelection(listOf(local, catalog, other), 1) { error("Valid Qishui track should be admitted") },
        )
        assertEquals(listOf(local, catalog, other), admitted)
        assertEquals(1, index)

        val notices = mutableListOf<String>()
        val rejected = inAppQueueSelection(listOf(local, invalidCatalog, other), 1, onUnavailable = notices::add)
        assertNull(rejected)
        assertEquals(listOf(requireNotNull(QishuiSongProvider.playbackUnavailableReason(invalidCatalog))), notices)
    }

    @Test fun selectingAPlayableDuplicateKeepsItsOccurrenceAcrossFilteredInvalidNeighbors() {
        val first = other.copy(title = "First copy")
        val selected = other.copy(title = "Selected copy")
        assertEquals(first.stableKey, selected.stableKey)
        val queue = listOf(invalidCatalog, first, invalidCatalog, local, selected, invalidCatalog)
        val (admitted, index) = requireNotNull(inAppQueueSelection(queue, 4) { error("Playable selection") })
        assertEquals(listOf(first, local, selected), admitted)
        assertEquals(2, index)
        assertSame(selected, admitted[index])
        assertEquals(6, queue.size)
        val (restored, restoredIndex) = requireNotNull(inAppQueueSelection(queue, 4, restoringSavedQueue = true) {
            error("Saved playable selection")
        })
        assertSame(queue, restored)
        assertEquals(4, restoredIndex)
    }

    @Test fun explicitQishuiPlaylistAdmitsRealQishuiTracksAndRejectsForeignRows() {
        val playlist = "QISHUI:fixture"
        val rows = listOf(other, catalog, local, other.copy(title = "Selected duplicate", isTrial = true))
        val saved = rows.map { it.restoredQueueMetadata(playlist) }
        assertEquals(rows.map(Song::stableKey), saved.map(Song::stableKey))
        assertEquals(rows.map(Song::title), saved.map(Song::title))
        saved.forEachIndexed { index, row ->
            assertNull(row.remoteStreamUrl)
            assertFalse(row.isTrial)
            val conflict = row.conflictsWithQishuiPlaylist(playlist)
            assertEquals(row.source != MusicSource.QISHUI, conflict)
            if (conflict) {
                assertFalse(canRecordRecentQueueSelection(row, conflict, row.stableKey, null))
                val expected = requireNotNull(queuePlaybackUnavailableReason(row, conflict))
                for (restoring in listOf(false, true)) {
                    val notices = mutableListOf<String>()
                    assertNull(inAppQueueSelection(rows, index, playlist, restoring, notices::add))
                    assertEquals(listOf(expected), notices)
                }
            } else {
                assertNull(queuePlaybackUnavailableReason(row, conflict))
                val (admitted, admittedIndex) = requireNotNull(inAppQueueSelection(rows, index, playlist, false) {
                    error("Qishui row in Qishui playlist should be admitted")
                })
                assertEquals(listOf(catalog), admitted)
                assertEquals(0, admittedIndex)
            }
        }
        assertNull(queuePlaybackUnavailableReason(other, other.conflictsWithQishuiPlaylist(null)))
        assertNull(queuePlaybackUnavailableReason(local, local.conflictsWithQishuiPlaylist("LOCAL:7")))
    }

    @Test fun ordinaryQueuesAndInvalidIndexesKeepTheExistingAdmissionContract() {
        val ordinary = listOf(local, other)
        val (admitted, index) = requireNotNull(inAppQueueSelection(ordinary, 1) { error("Unexpected notice") })
        assertSame(ordinary, admitted)
        assertEquals(1, index)
        assertNull(inAppQueueSelection(ordinary, -1) { error("No selection") })
        assertNull(inAppQueueSelection(ordinary, ordinary.size) { error("No selection") })
    }
}
