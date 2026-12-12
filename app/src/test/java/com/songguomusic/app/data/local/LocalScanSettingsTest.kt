package com.songguomusic.app.data.local

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalScanSettingsTest {
    private fun song(id: Long, duration: Long = 20_000L) = Song(
        id = id, title = "歌曲 $id", artist = "", album = "", albumId = 0L,
        durationMs = duration, path = null, dateAddedSec = 0L, track = 0,
    )

    private fun folder(path: String, volume: String = "external_primary") =
        requireNotNull(LocalScanFolder.fromMediaStore(volume, path, null, null))

    @Test fun durationAndSizeUseInclusiveLimitsAndCanBeCleared() {
        val catalog = LocalAudioCatalog(listOf(
            LocalAudioEntry(song(4, 19_999), 524_288, null),
            LocalAudioEntry(song(7), 524_288, null),
            LocalAudioEntry(song(9, 60_000), 524_287, null),
            LocalAudioEntry(song(12), null, null),
            LocalAudioEntry(song(15, 0), 5_000_000_000L, null),
        ))
        val defaults = LocalScanSettings()
        fun ids(settings: LocalScanSettings) = catalog.visibleSongs(settings).map(Song::id)
        assertEquals(listOf(7L, 9L, 12L), ids(defaults))
        assertEquals(listOf(7L), ids(defaults.copy(minSizeBytes = 524_288)))
        assertEquals(listOf(9L), ids(defaults.copy(minDurationMs = 60_000)))
        assertEquals(listOf(15L), ids(defaults.copy(minDurationMs = 0, minSizeBytes = 1_048_576)))
        assertEquals(listOf(4L, 7L, 9L, 12L, 15L), ids(defaults.copy(minDurationMs = 0)))
        assertSame(catalog.playbackSongs, catalog.visibleSongs(defaults.copy(minDurationMs = 0)))
    }

    @Test fun folderExclusionsMatchWholeSegmentsOnTheirOwnVolume() {
        val blocked = folder("Music/Live")
        val catalog = LocalAudioCatalog(listOf(
            LocalAudioEntry(song(1), null, blocked),
            LocalAudioEntry(song(2), null, folder("Music/Live/Tour/")),
            LocalAudioEntry(song(3), null, folder("Music/Livehouse")),
            LocalAudioEntry(song(4), null, folder("Music/live/Tour")),
            LocalAudioEntry(song(5), null, folder("Music/Live", "abcd-1234")),
            LocalAudioEntry(song(6), null, null),
        ))
        val settings = LocalScanSettings(excludedFolders = setOf(blocked))
        assertEquals(listOf(3L, 4L, 5L, 6L), catalog.visibleSongs(settings).map(Song::id))
        assertSame(catalog.visibleSongs(settings), catalog.visibleSongs(settings.copy()))
        assertEquals(listOf(5L, 6L), catalog.visibleSongs(settings.copy(excludedFolders = setOf(folder("/")))).map(Song::id))
        assertEquals(catalog.playbackSongs, catalog.visibleSongs(settings.copy(excludedFolders = emptySet())))
    }

    @Test fun undoingParentExclusionKeepsAnExplicitChildRule() {
        val child = folder("Music/Live")
        val parent = folder("Music")
        val original = LocalScanSettings().withFolderExcluded(child, true)
        val draft = original.withFolderExcluded(parent, true)
        assertEquals(setOf(child), original.excludedFolders)
        assertEquals(setOf(child, parent), draft.excludedFolders)
        assertEquals(original, draft.withFolderExcluded(parent, false))
    }

    @Test fun scopedAndLegacyPathsKeepVolumeAndFolderIdentity() {
        val primary = "/storage/emulated/10"
        val name = "Music/节选, # /A\\B"
        fun legacy(path: String) = LocalScanFolder.fromMediaStore(null, null, path, primary)
        assertEquals(folder(name), legacy("$primary/$name/song.mp3"))
        assertEquals(folder(name), legacy("/sdcard/$name/song.mp3"))
        assertEquals(folder(name, "abcd-1234"), legacy("/mnt/media_rw/ABCD-1234/$name/song.mp3"))
        assertEquals(folder(name, "abcd-1234"), LocalScanFolder.fromMediaStore("ABCD-1234", null, "/storage/ABCD-1234/$name/song.mp3", primary))
        assertEquals(folder(name), LocalScanFolder.fromMediaStore("external_primary", "$name//", null, primary))
        assertEquals(folder(""), legacy("$primary/song.mp3"))
        val unusualMount = requireNotNull(legacy("/mnt/vendor/$name/song.mp3"))
        assertEquals("/mnt/vendor/$name", unusualMount.displayPath)
        assertEquals(unusualMount, LocalScanFolder.fromStorageKey(unusualMount.storageKey))
        assertFalse(unusualMount.isExcludedBy(setOf(folder(name))))
        assertNull(LocalScanFolder.fromMediaStore(null, "Music/", null, primary))
        assertNull(LocalScanFolder.fromMediaStore("external_primary", "Music/../", null, primary))
        assertNull(legacy("$primary/Music/../song.mp3"))
    }

    @Test fun folderChoicesIncludeAncestorsEvenWhenAllSongsAreHidden() {
        val short = folder("Music/Live/Tour/")
        val card = folder("Music", "1234-abcd")
        val catalog = LocalAudioCatalog(listOf(LocalAudioEntry(song(5, 20), 0, short), LocalAudioEntry(song(9, 0), null, card)))
        assertTrue(catalog.visibleSongs(LocalScanSettings()).isEmpty())
        assertEquals(listOf(card, folder("Music"), folder("Music/Live"), short), catalog.folders)
        assertTrue(LocalAudioCatalog(emptyList()).folders.isEmpty())
        assertTrue(short.isExcludedBy(setOf(folder("Music"))))
        assertFalse(card.isExcludedBy(setOf(folder("Music"))))
    }

    @Test fun mediaStoreAddsDirectoryColumnsAt29AndAlbumArtistAt30() {
        for (sdk in listOf(26, 28, 29, 30, 37)) {
            val columns = mediaStoreSongProjection(sdk).toSet()
            assertTrue("_size" in columns && "_data" in columns && "artist_id" in columns)
            assertEquals(sdk >= 29, "relative_path" in columns)
            assertEquals(sdk >= 29, "volume_name" in columns)
            assertEquals(sdk >= 30, "album_artist" in columns)
        }
    }

    @Test fun legacyRestoreKeepsTheSelectedOccurrenceAfterMissingFiles() = runBlocking {
        val hidden = song(8, 1)
        val catalog = LocalAudioCatalog(listOf(LocalAudioEntry(hidden, null, null), LocalAudioEntry(song(3), null, null)))
        assertEquals(listOf(3L), catalog.visibleSongs(LocalScanSettings()).map(Song::id))
        val ids = listOf(99L, 8L, 3L, 8L)
        val restored = requireNotNull(resolveSavedPlaybackQueue(emptyList(), ids, 3, "LOCAL:7") { catalog.playbackSongs })
        assertEquals(listOf(8L, 3L, 8L), restored.songs.map(Song::id))
        assertEquals(2, restored.index)
        assertEquals(hidden.stableKey, restored.songs[restored.index].stableKey)
        assertNull(resolveSavedPlaybackQueue(emptyList(), ids, 0, null) { catalog.playbackSongs })
    }

    @Test fun partialSnapshotsResolveTheSavedIdInsteadOfClampingItsIndex() = runBlocking {
        val ids = listOf(2L, 5L, 9L)
        val restored = requireNotNull(resolveSavedPlaybackQueue(listOf(song(2)), ids, 2, "LOCAL:7") {
            listOf(song(9), song(2))
        })
        assertEquals(listOf(2L, 9L), restored.songs.map(Song::id))
        assertEquals(1, restored.index)
        assertNull(resolveSavedPlaybackQueue(listOf(song(2)), ids, 3, null) { error("无此队列位置") })
        assertNull(resolveSavedPlaybackQueue(listOf(song(2).copy(source = MusicSource.QQ)), ids, 2, null) {
            error("远程快照缺失时不应查询本地")
        })
    }

    @Test fun embeddedQueuesAndRemoteIdsNeverNeedLocalLookup() = runBlocking {
        val embedded = listOf(song(2).copy(source = MusicSource.QQ), song(5))
        val restored = requireNotNull(resolveSavedPlaybackQueue(embedded, listOf(2L, 5L), 1, null) { error("不应扫描") })
        assertSame(embedded, restored.songs)
        assertEquals(1, restored.index)
        assertNull(resolveSavedPlaybackQueue(emptyList(), listOf(2L), 0, "QQ:7") { error("不应扫描") })
    }
}
