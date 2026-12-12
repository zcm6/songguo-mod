package com.songguomusic.app.data.prefs

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.songguomusic.app.DisplayRefreshMode
import com.songguomusic.app.selectDisplayRefreshMode
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DisplayRefreshRatePreferenceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun refreshModeSelectionHonorsUncappedAnd60HzCapAtSameResolution() {
        val current = DisplayRefreshMode(id = 1, width = 1440, height = 3168, refreshRate = 60f)
        val modes = listOf(
            current,
            DisplayRefreshMode(id = 2, width = 1440, height = 3168, refreshRate = 90f),
            DisplayRefreshMode(id = 3, width = 1440, height = 3168, refreshRate = 120f),
            DisplayRefreshMode(id = 4, width = 1080, height = 2376, refreshRate = 144f),
        )
        assertEquals(120f, selectDisplayRefreshMode(current, modes).refreshRate, 0.01f)
        assertEquals(3, selectDisplayRefreshMode(current, modes).id)
        assertEquals(60f, selectDisplayRefreshMode(current, modes, 60f).refreshRate, 0.01f)
        assertEquals(1, selectDisplayRefreshMode(current, modes, 60f).id)
    }

    @Test fun refreshRatePreferencePersistsSafelyAndLivesInAppearanceSettings() = runBlocking {
        val path = File(folder.root, "refresh_settings.preferences_pb")
        val key = stringPreferencesKey("display_refresh_rate_v1")
        val choices = listOf(
            null,
            DisplayRefreshRatePreference.LOCKED_HIGH,
            DisplayRefreshRatePreference.POWER_SAVING_60,
            DisplayRefreshRatePreference.FOLLOW_DISPLAY,
        )
        for ((index, saved) in choices.withIndex()) {
            withPreferenceStore(path) { store ->
                val settings = SettingsRepository(store)
                if (index == 0) {
                    assertNull(store.data.first()[key])
                }
                assertEquals(saved ?: DisplayRefreshRatePreference.FOLLOW_DISPLAY, settings.displayRefreshRatePreference.first())
                choices.getOrNull(index + 1)?.let { settings.setDisplayRefreshRatePreference(it) }
                if (index == choices.lastIndex) {
                    store.edit { it[key] = "unknown_mode" }
                    assertEquals(DisplayRefreshRatePreference.FOLLOW_DISPLAY, settings.displayRefreshRatePreference.first())
                    assertEquals("unknown_mode", store.data.first()[key])
                    val wrongType = intPreferencesKey(key.name)
                    store.edit { it[wrongType] = 120 }
                    assertEquals(DisplayRefreshRatePreference.FOLLOW_DISPLAY, settings.displayRefreshRatePreference.first())
                    assertEquals(120, store.data.first()[wrongType])
                }
            }
        }
        assertEquals(SettingsCategory.APPEARANCE, SettingsCategory.forSection("refresh-rate"))
    }
}
