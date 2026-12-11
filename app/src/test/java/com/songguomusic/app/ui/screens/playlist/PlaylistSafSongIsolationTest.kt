package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.data.download.DownloadTask
import com.songguomusic.app.data.download.DownloadTaskStatus
import com.songguomusic.app.data.download.toPlayableLocalSong
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSafSongIsolationTest {
    @Test
    fun safDownloadedSongWithSameNeteaseIdNeverCollidesWithMediaStoreSong() {
        val localMediaStoreSong = Song(
            id = 42L,
            title = "Local MediaStore Track 42",
            artist = "Local Artist",
            album = "Local Album",
            albumId = 7L,
            durationMs = 200_000L,
            path = "/storage/emulated/0/Music/local_42.flac",
            dateAddedSec = 0L,
            track = 0,
            source = MusicSource.LOCAL,
        )
        val neteaseSongWithId42 = Song(
            id = 42L,
            title = "Netease Track 42",
            artist = "Cloud Artist",
            album = "Cloud Album",
            albumId = 9L,
            durationMs = 210_000L,
            path = "",
            dateAddedSec = 0L,
            track = 0,
            source = MusicSource.NETEASE,
            remoteId = "42",
        )
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2F42.flac"
        val safTask = DownloadTask(
            taskId = "task-saf-42",
            song = neteaseSongWithId42,
            requestedQuality = PlaybackQuality.LOSSLESS,
            status = DownloadTaskStatus.COMPLETED,
            fileName = "Netease Track 42.flac",
            savedUri = safUri,
            savedDisplayPath = "Music/Netease Track 42.flac",
        )

        val playableSafSong = safTask.toPlayableLocalSong()
        assertNotNull(playableSafSong)
        playableSafSong!!
        assertTrue("SAF song must get a deterministic negative ID", playableSafSong.id < 0L)
        assertNotEquals(42L, playableSafSong.id)
        assertEquals(MusicSource.LOCAL, playableSafSong.source)
        assertEquals(safUri, playableSafSong.localContentUri)

        val merged = mergeLocalPlaylistSongsById(
            mediaStoreSongs = listOf(localMediaStoreSong),
            completedDownloadedSongs = listOf(playableSafSong),
        )

        assertEquals(2, merged.size)
        assertEquals(localMediaStoreSong, merged[42L])
        assertEquals(playableSafSong, merged[playableSafSong.id])

        // Favoriting the SAF downloaded song only resolves the SAF track, never local song 42.
        val favoriteIds = listOf(playableSafSong.id)
        assertEquals(listOf(playableSafSong), favoriteIds.mapNotNull(merged::get))
    }

    @Test
    fun mediaStorePositiveIdTakesPriorityWhileSafNegativeIdRemainsIsolated() {
        val mediaStoreSong = Song(
            id = 42L,
            title = "MediaStore Scanned Title",
            artist = "Scanned Artist",
            album = "Scanned Album",
            albumId = 100L,
            durationMs = 200_000L,
            path = "/storage/emulated/0/Music/song42.flac",
            dateAddedSec = 0L,
            track = 0,
            source = MusicSource.LOCAL,
        )
        val mediaStoreDownload = DownloadTask(
            taskId = "task-ms-42",
            song = mediaStoreSong.copy(title = "Pending Download Title", source = MusicSource.NETEASE),
            requestedQuality = PlaybackQuality.LOSSLESS,
            status = DownloadTaskStatus.COMPLETED,
            savedUri = "content://media/external/audio/media/42",
            savedDisplayPath = "Music/松果SONG/song42.flac",
        ).toPlayableLocalSong()!!
        val safDownload = DownloadTask(
            taskId = "task-saf-other",
            song = mediaStoreSong.copy(id = 42L, title = "SAF Track", source = MusicSource.NETEASE),
            requestedQuality = PlaybackQuality.LOSSLESS,
            status = DownloadTaskStatus.COMPLETED,
            savedUri = "content://com.android.externalstorage.documents/tree/primary%3ADownloads/document/primary%3ADownloads%2Fother.flac",
            savedDisplayPath = "Downloads/other.flac",
        ).toPlayableLocalSong()!!

        val merged = mergeLocalPlaylistSongsById(
            mediaStoreSongs = listOf(mediaStoreSong),
            completedDownloadedSongs = listOf(mediaStoreDownload, safDownload),
        )

        assertEquals(2, merged.size)
        assertEquals("MediaStore Scanned Title", merged[42L]?.title)
        assertEquals("SAF Track", merged[safDownload.id]?.title)
    }
}
