package com.songguomusic.app.data.prefs

import com.songguomusic.app.ui.screens.settings.SettingsCategory
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutoSkipVipSongsPreferenceTest {
    @get:Rule val temporary = TemporaryFolder()

    private suspend fun withSettings(block: suspend (SettingsRepository) -> Unit) {
        withPreferenceStore(File(temporary.root, "settings.preferences_pb")) { store ->
            block(SettingsRepository(store))
        }
    }

    @Test fun defaultAndBothChoicesSurviveReopeningAlongsideOtherPlaybackSettings() = runBlocking {
        withSettings { settings ->
            assertTrue(settings.autoSkipVipSongs.first())
            settings.setAutoAdaptQualityByNetwork(false)
            settings.setAutoSkipVipSongs(false)
        }
        withSettings { settings ->
            assertFalse(settings.autoSkipVipSongs.first())
            assertFalse(settings.autoAdaptQualityByNetwork.first())
            settings.setAutoSkipVipSongs(true)
        }
        withSettings { settings ->
            assertTrue(settings.autoSkipVipSongs.first())
            assertFalse(settings.autoAdaptQualityByNetwork.first())
        }
    }

    @Test fun switchBelongsToPlaybackSettings() {
        assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection("auto-skip-vip-songs"))
    }
}
