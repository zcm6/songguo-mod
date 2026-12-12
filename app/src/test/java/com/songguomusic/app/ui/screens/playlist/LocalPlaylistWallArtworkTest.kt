package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalPlaylistWallArtworkTest {
    private fun song(id: Long, album: Long) = Song(
        id = id, title = "Track $id", artist = "Artist", album = "Album $album", albumId = album,
        durationMs = 180_000, path = null, dateAddedSec = 0, track = 1,
    )

    private fun artwork(id: Long) = "${Song.ARTWORK_URI_BASE}/$id"

    @Test fun wallWaitsForTheCatalogAndMembershipInEitherArrivalOrder() = runBlocking {
        val track = song(5, 42)
        for (catalogFirst in listOf(true, false)) {
            val catalog = Channel<List<Song>?>()
            val members = Channel<List<Long>>()
            val pages = Channel<List<Song>>(Channel.UNLIMITED)
            val observer = launch {
                observeLocalPlaylistSongs(catalog.receiveAsFlow(), members.receiveAsFlow()).collect { pages.send(it) }
            }
            try {
                catalog.send(null)
                if (catalogFirst) catalog.send(listOf(track)) else members.send(listOf(track.id))
                yield()
                assertTrue(pages.tryReceive().isFailure)
                if (catalogFirst) members.send(listOf(track.id)) else catalog.send(listOf(track))
                assertEquals(listOf(track), pages.receive())
                members.send(emptyList())
                assertEquals(emptyList<Song>(), pages.receive())
            } finally {
                observer.cancelAndJoin()
                catalog.close()
                members.close()
                pages.close()
            }
        }
    }

    @Test fun localWallSamplesAcrossTheLibraryAndPrioritizesTheEntryAlbum() {
        val songs = (1L..2001).map { song(it, it) }
        val sample = localPlaylistWallSample(songs)
        assertEquals(17, sample.size)
        assertEquals(1L, sample.first().albumId)
        assertEquals(1001L, sample[8].albumId)
        assertEquals(2001L, sample.last().albumId)
        val withSource = localPlaylistWallSample(songs, artwork(42))
        assertEquals(42L, withSource.first().albumId)
        assertEquals(17, withSource.map(Song::albumId).distinct().size)
        assertTrue(localPlaylistWallContainsArtwork(songs, artwork(42)))
        assertFalse(localPlaylistWallContainsArtwork(songs.filterNot { it.albumId == 42L }, artwork(42)))
    }

    @Test fun localWallContinuesAfterFailedSamplesAndStopsWhenSeventeenAlbumsDecode() = runBlocking {
        val songs = (1L..2000).flatMap { listOf(song(it * 2, it), song(it * 2 + 1, it)) }
        val sample = localPlaylistWallSample(songs)
        val firstAlbumIds = sample.map(Song::albumId).toSet()
        val readable = (1L..2000).filterNot(firstAlbumIds::contains).take(20)
        val attempted = mutableListOf<Long>()
        var concurrent = 0
        var peak = 0
        val batches = loadLocalPlaylistWallCovers(songs, sample) { item ->
            attempted += item.albumId
            concurrent++
            peak = maxOf(peak, concurrent)
            yield()
            concurrent--
            item.albumId.takeIf(readable::contains)
        }.toList()
        assertTrue(batches.first().isEmpty())
        assertEquals(firstAlbumIds, attempted.take(firstAlbumIds.size).toSet())
        assertEquals(readable.take(17), batches.flatten())
        assertEquals(attempted.size, attempted.distinct().size)
        assertFalse(readable[17] in attempted)
        assertTrue(peak in 2..4)
    }

    @Test fun localWallUsesRealLocalAlbumUrisAndSkipsMissingOrForeignSources() = runBlocking {
        val explicit = song(5, 0).copy(remoteArtworkUrl = artwork(42))
        val songs = listOf(
            song(1, 0), song(2, -1), song(3, 4).copy(remoteArtworkUrl = "https://example.org/cover.jpg"),
            song(4, 7).copy(source = MusicSource.NETEASE, remoteArtworkUrl = artwork(7)),
            explicit, song(6, 42), song(7, 9), song(8, 0).copy(remoteArtworkUrl = artwork(0)),
        )
        val loadedIds = loadLocalPlaylistWallCovers(songs, localPlaylistWallSample(songs)) { it.id }.toList().flatten()
        assertEquals(listOf(5L, 7L), loadedIds)
        assertTrue(localPlaylistWallContainsArtwork(listOf(explicit), artwork(42)))
        assertFalse(localPlaylistWallContainsArtwork(songs, artwork(7)))
        assertFalse(localPlaylistWallContainsArtwork(songs, artwork(0)))
        assertFalse(localPlaylistWallContainsArtwork(songs, "https://example.org/cover.jpg"))
    }

    @Test fun localWallDropsRemovedFrontAndUsesOnlyCurrentDecodedArtForSingleOrEmptyCollections() {
        val a = artwork(2)
        val b = artwork(3)
        val c = artwork(4)
        val decoded = linkedSetOf(a, b, c)
        assertEquals(listOf(c, a, b), localPlaylistWallSlots(decoded, c, complete = false))
        val full = localPlaylistWallSlots(decoded, c, complete = true)
        assertEquals(listOf(c, a, b), full.take(3))
        assertEquals(17, full.size)
        assertEquals(listOf(b), localPlaylistWallSlots(setOf(b), c, complete = false))
        assertEquals(List(17) { b }, localPlaylistWallSlots(setOf(b), c, complete = true))
        assertEquals(emptyList<String>(), localPlaylistWallSlots(emptySet(), c, complete = true))
        assertEquals(setOf(a, b), localPlaylistWallSlots(linkedSetOf(a, b), c, complete = true).toSet())
    }
}
