package com.songguomusic.app.data.prefs

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.songguomusic.app.data.local.LocalAudioCatalog
import com.songguomusic.app.data.local.LocalAudioEntry
import com.songguomusic.app.data.local.LocalCatalogCache
import com.songguomusic.app.data.local.LocalScanFolder
import com.songguomusic.app.data.local.LocalScanSettings
import com.songguomusic.app.data.local.VolumeRevision
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.MusicRepository
import java.io.File
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalScanPreferencesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun settingsSurviveReopeningAndMissingFoldersCanBeRemoved() = runBlocking {
        val file = File(temporary.root, "settings.preferences_pb")
        val unrelated = stringPreferencesKey("unrelated_setting")
        val folder = requireNotNull(LocalScanFolder.fromMediaStore("1234-ABCD", "Music/节选, # /A\\B/", null, null))
        val saved = LocalScanSettings(0, 1_048_576, setOf(folder))
        withPreferenceStore(file) { store ->
            val prefs = LocalScanPreferences(store)
            assertEquals(LocalScanSettings(), prefs.settings.first())
            store.edit { it[unrelated] = "保留" }
            prefs.save(saved)
        }
        withPreferenceStore(file) { store ->
            val prefs = LocalScanPreferences(store)
            assertEquals(saved, prefs.settings.first())
            prefs.save(saved.copy(excludedFolders = emptySet()))
        }
        withPreferenceStore(file) { store ->
            assertEquals(saved.copy(excludedFolders = emptySet()), LocalScanPreferences(store).settings.first())
            assertEquals("保留", store.data.first()[unrelated])
        }
    }

    @Test fun savingSettingsUpdatesAnOpenQueryAndKeepsPlaybackSongs() = runBlocking {
        val excluded = requireNotNull(LocalScanFolder.fromStorageKey("external_primary/Music/Live"))
        val child = requireNotNull(LocalScanFolder.fromStorageKey("external_primary/Music/Live/Tour"))
        fun entry(id: Long, duration: Long, size: Long, folder: LocalScanFolder? = null) = LocalAudioEntry(
            Song(id, "歌曲 $id", "", "", 0L, duration, null, 0L, 0), size, folder,
        )
        val catalog = LocalAudioCatalog(listOf(
            entry(1, 8_000, 524_288), entry(2, 60_000, 524_288, child),
            entry(3, 35_000, 524_287), entry(4, 35_000, 524_288),
        ))
        var scans = 0
        val cache = LocalCatalogCache({ true }, { 0L }, { mapOf("external_primary" to VolumeRevision("v1", 1)) }) {
            scans++
            catalog
        }
        withPreferenceStore(File(temporary.root, "library.preferences_pb")) { store ->
            val repository = MusicRepository(LocalScanPreferences(store), cache)
            withTimeout(10_000L) {
                val results = Channel<List<Song>>()
                val observer = launch { repository.observeSongs().collect { results.send(it.getOrThrow()) } }
                try {
                    val initial = results.receive()
                    assertEquals(listOf(2L, 3L, 4L), initial.map(Song::id))
                    val draft = LocalScanSettings(0L, 524_288L, setOf(excluded))
                    assertEquals(LocalScanSettings(), repository.readScanSettings())
                    repository.saveScanSettings(draft)
                    val filtered = results.receive()
                    assertEquals(listOf(1L, 4L), filtered.map(Song::id))
                    assertEquals(filtered, repository.loadSongs())
                    assertEquals(listOf(1L, 2L, 3L, 4L), repository.loadSongsForPlayback().map(Song::id))
                    assertEquals(listOf("Music", "Music/Live", "Music/Live/Tour"), repository.loadScanFolders().map { it.path })
                    repository.saveScanSettings(LocalScanSettings())
                    assertEquals(initial, results.receive())
                    assertEquals(1, scans)
                } finally {
                    observer.cancelAndJoin()
                }
            }
        }
    }

    @Test fun malformedPreferencesFallBackWithoutBroadeningExclusions() = runBlocking {
        withPreferenceStore(File(temporary.root, "invalid.preferences_pb")) { store ->
            store.edit {
                it[stringPreferencesKey("local_scan_min_duration_ms_v1")] = "0"
                it[longPreferencesKey("local_scan_min_size_bytes_v1")] = -1L
                it[stringSetPreferencesKey("local_scan_excluded_folders_v1")] = setOf(
                    "external_primary/Music", "external_primary/Music/..", "external_primary//", "broken", "/",
                )
            }
            val folder = requireNotNull(LocalScanFolder.fromStorageKey("external_primary/Music"))
            assertEquals(LocalScanSettings(excludedFolders = setOf(folder)), LocalScanPreferences(store).settings.first())
        }
    }
}
