package com.songguomusic.app.ui.screens.immersive

import com.songguomusic.app.data.db.PlaylistSongEntity
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ImmersiveLocalSafPlaylistTest {
    private fun mediaStoreSong(id: Long) = Song(
        id = id,
        title = "Local $id",
        artist = "Artist",
        album = "Album",
        albumId = 1L,
        durationMs = 180_000L,
        path = "/storage/emulated/0/Music/$id.flac",
        dateAddedSec = 0L,
        track = 1,
        source = MusicSource.LOCAL,
    )

    private fun safSong(negativeId: Long) = Song(
        id = negativeId,
        title = "SAF $negativeId",
        artist = "Artist",
        album = "Album",
        albumId = 0L,
        durationMs = 200_000L,
        path = null,
        dateAddedSec = 0L,
        track = 1,
        source = MusicSource.LOCAL,
        localContentUri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2F$negativeId.flac",
    )

    @Test
    fun pureSafLocalPlaylistCountMatchesDetailWhenMediaStorePermissionGranted() {
        val saf1 = safSong(-1001L)
        val saf2 = safSong(-1002L)
        val mediaSong = mediaStoreSong(10L)
        val playlistId = 42L
        val memberships = listOf(
            PlaylistSongEntity(playlistId = playlistId, songId = saf1.id, addedAt = 1L),
            PlaylistSongEntity(playlistId = playlistId, songId = saf2.id, addedAt = 2L),
        )

        val counts = resolveLocalStagePlaylistCounts(
            mediaStoreResult = Result.success(listOf(mediaSong)),
            completedDownloadedSongs = listOf(saf1, saf2),
            favorites = setOf(saf1.id),
            memberships = memberships,
            canReadMediaStore = true,
        )
        val detailSongs = resolveLocalStagePlaylistSongs(
            playlistSongIds = listOf(saf1.id, saf2.id),
            mediaStoreResult = Result.success(listOf(mediaSong)),
            completedDownloadedSongs = listOf(saf1, saf2),
            canReadMediaStore = true,
        )

        assertEquals(2, counts?.countFor(playlistId))
        assertEquals(1, counts?.countFor(FAVORITES_PLAYLIST_ID))
        assertEquals(0, counts?.countFor(99L))
        assertEquals(listOf(saf1.id, saf2.id), detailSongs.map(Song::id))
    }

    @Test
    fun safInvalidationUpdatesCountsAndDetailConsistently() = runBlocking {
        val saf1 = safSong(-2001L)
        val saf2 = safSong(-2002L)
        val playlistId = 50L
        val mediaFlow = MutableStateFlow(Result.success(emptyList<Song>()))
        val downloadedFlow = MutableStateFlow(listOf(saf1, saf2))
        val favoritesFlow = MutableStateFlow(setOf(saf1.id))
        val membershipsFlow = MutableStateFlow(
            listOf(
                PlaylistSongEntity(playlistId = playlistId, songId = saf1.id, addedAt = 1L),
                PlaylistSongEntity(playlistId = playlistId, songId = saf2.id, addedAt = 2L),
            ),
        )
        val countsFlow = observeLocalStagePlaylistCounts(
            canReadMediaStore = { true },
            mediaStoreSongs = mediaFlow,
            completedDownloadedSongs = downloadedFlow,
            favorites = favoritesFlow,
            memberships = membershipsFlow,
        )

        assertEquals(2, countsFlow.first()?.countFor(playlistId))
        assertEquals(1, countsFlow.first()?.countFor(FAVORITES_PLAYLIST_ID))

        // External file deletion removes saf2 from completedPlayableSongs.
        downloadedFlow.value = listOf(saf1)
        assertEquals(1, countsFlow.first()?.countFor(playlistId))
        assertEquals(
            listOf(saf1.id),
            resolveLocalStagePlaylistSongs(
                listOf(saf1.id, saf2.id),
                mediaFlow.value,
                downloadedFlow.value,
                canReadMediaStore = true,
            ).map(Song::id),
        )

        // All SAF files deleted -> count drops to 0 and detail becomes empty.
        downloadedFlow.value = emptyList()
        assertEquals(0, countsFlow.first()?.countFor(playlistId))
        assertEquals(0, countsFlow.first()?.countFor(FAVORITES_PLAYLIST_ID))
        assertEquals(
            emptyList<Song>(),
            resolveLocalStagePlaylistSongs(
                listOf(saf1.id, saf2.id),
                mediaFlow.value,
                downloadedFlow.value,
                canReadMediaStore = true,
            ),
        )
    }

    @Test
    fun permissionDeniedAndRestoredKeepsSafAndMediaStorePlaylistsAlignedWithDetail() {
        val media1 = mediaStoreSong(101L)
        val saf1 = safSong(-3001L)
        val pureSafPlaylist = 60L
        val mixedPlaylist = 61L
        val pureMediaPlaylist = 62L
        val memberships = listOf(
            PlaylistSongEntity(playlistId = pureSafPlaylist, songId = saf1.id, addedAt = 1L),
            PlaylistSongEntity(playlistId = mixedPlaylist, songId = media1.id, addedAt = 2L),
            PlaylistSongEntity(playlistId = mixedPlaylist, songId = saf1.id, addedAt = 3L),
            PlaylistSongEntity(playlistId = pureMediaPlaylist, songId = media1.id, addedAt = 4L),
        )

        // Storage permission denied: pure SAF & mixed playlists still show playable SAF counts and open cleanly,
        // while pure MediaStore playlist falls back to no count and throws SecurityException on detail.
        val deniedCounts = resolveLocalStagePlaylistCounts(
            mediaStoreResult = Result.failure(SecurityException("denied")),
            completedDownloadedSongs = listOf(saf1),
            favorites = setOf(media1.id),
            memberships = memberships,
            canReadMediaStore = false,
        )
        assertEquals(1, deniedCounts?.countFor(pureSafPlaylist))
        assertEquals(1, deniedCounts?.countFor(mixedPlaylist))
        assertNull(deniedCounts?.countFor(pureMediaPlaylist))
        assertNull(deniedCounts?.countFor(FAVORITES_PLAYLIST_ID))

        assertEquals(
            listOf(saf1.id),
            resolveLocalStagePlaylistSongs(
                listOf(saf1.id),
                Result.failure(SecurityException("denied")),
                listOf(saf1),
                canReadMediaStore = false,
            ).map(Song::id),
        )
        assertEquals(
            listOf(saf1.id),
            resolveLocalStagePlaylistSongs(
                listOf(media1.id, saf1.id),
                Result.failure(SecurityException("denied")),
                listOf(saf1),
                canReadMediaStore = false,
            ).map(Song::id),
        )
        assertThrows(SecurityException::class.java) {
            resolveLocalStagePlaylistSongs(
                listOf(media1.id),
                Result.failure(SecurityException("denied")),
                listOf(saf1),
                canReadMediaStore = false,
            )
        }

        // Storage permission granted: MediaStore + SAF merge without colliding negative SAF IDs.
        val grantedCounts = resolveLocalStagePlaylistCounts(
            mediaStoreResult = Result.success(listOf(media1)),
            completedDownloadedSongs = listOf(saf1),
            favorites = setOf(media1.id),
            memberships = memberships,
            canReadMediaStore = true,
        )
        assertEquals(1, grantedCounts?.countFor(pureSafPlaylist))
        assertEquals(2, grantedCounts?.countFor(mixedPlaylist))
        assertEquals(1, grantedCounts?.countFor(pureMediaPlaylist))
        assertEquals(1, grantedCounts?.countFor(FAVORITES_PLAYLIST_ID))
        assertEquals(
            listOf(media1.id, saf1.id),
            resolveLocalStagePlaylistSongs(
                listOf(media1.id, saf1.id),
                Result.success(listOf(media1)),
                listOf(saf1),
                canReadMediaStore = true,
            ).map(Song::id),
        )

        // While permission is denied and SAF file becomes invalid, count falls back to null and detail throws.
        val deniedAndInvalidatedCounts = resolveLocalStagePlaylistCounts(
            mediaStoreResult = Result.failure(SecurityException("denied")),
            completedDownloadedSongs = emptyList(),
            favorites = emptySet(),
            memberships = memberships,
            canReadMediaStore = false,
        )
        assertNull(deniedAndInvalidatedCounts)
        assertThrows(SecurityException::class.java) {
            resolveLocalStagePlaylistSongs(
                listOf(saf1.id),
                Result.failure(SecurityException("denied")),
                emptyList(),
                canReadMediaStore = false,
            )
        }
    }
}
