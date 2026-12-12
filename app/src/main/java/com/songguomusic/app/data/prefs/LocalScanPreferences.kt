package com.songguomusic.app.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.songguomusic.app.data.local.LocalScanFolder
import com.songguomusic.app.data.local.LocalScanSettings
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** 与其他本机设置共用 settings DataStore，三个条件在同一事务中生效。 */
internal class LocalScanPreferences(private val store: DataStore<Preferences>) {
    private val duration = longPreferencesKey("local_scan_min_duration_ms_v1")
    private val size = longPreferencesKey("local_scan_min_size_bytes_v1")
    private val folders = stringSetPreferencesKey("local_scan_excluded_folders_v1")

    val settings = store.data.map { preferences ->
        val values = preferences.asMap()
        LocalScanSettings(
            minDurationMs = (values[duration] as? Long)?.takeIf { it in LocalScanSettings.durationOptionsMs }
                ?: LocalScanSettings().minDurationMs,
            minSizeBytes = (values[size] as? Long)?.takeIf { it in LocalScanSettings.sizeOptionsBytes } ?: 0L,
            excludedFolders = (values[folders] as? Set<*>).orEmpty().mapNotNullTo(mutableSetOf()) {
                (it as? String)?.let(LocalScanFolder::fromStorageKey)
            },
        )
    }.distinctUntilChanged()

    suspend fun save(settings: LocalScanSettings) {
        require(settings.minDurationMs in LocalScanSettings.durationOptionsMs && settings.minSizeBytes in LocalScanSettings.sizeOptionsBytes)
        store.edit {
            it[duration] = settings.minDurationMs
            it[size] = settings.minSizeBytes
            it[folders] = settings.excludedFolders.mapTo(mutableSetOf(), LocalScanFolder::storageKey)
        }
    }
}
