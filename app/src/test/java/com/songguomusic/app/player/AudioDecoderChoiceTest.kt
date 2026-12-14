package com.songguomusic.app.player

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.common.Player
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.data.prefs.DEFAULT_CROSSFADE_DURATION_SECONDS
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.withPreferenceStore
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioDecoderChoiceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun playbackSectionsRemainInThePlaybackCategory() {
        for (section in listOf("audio-decoder", "audio-fade", "fusion-cache-limit", "audio-crossfade-duration")) {
            assertEquals(SettingsCategory.PLAYBACK, SettingsCategory.forSection(section))
        }
    }

    @Test fun preferenceMovesOnlyMatchingCandidatesAndKeepsEveryFallbackInOrder() {
        val mixed = listOf("s1", "h1", "u", "s2", "h2")
        val kind = { name: String -> when (name.first()) {
            'h' -> AudioDecoderKind.HARDWARE
            's' -> AudioDecoderKind.SOFTWARE
            else -> AudioDecoderKind.UNKNOWN
        } }
        assertSame(mixed, prioritizeAudioDecoders(mixed, AudioDecoderPreference.SYSTEM, 29, kind))
        assertEquals(listOf("h1", "h2", "s1", "u", "s2"), prioritizeAudioDecoders(mixed, AudioDecoderPreference.HARDWARE, 29, kind))
        assertEquals(listOf("s1", "s2", "h1", "u", "h2"), prioritizeAudioDecoders(mixed, AudioDecoderPreference.SOFTWARE, 29, kind))
        val fallback = listOf("u", "s1", "s2")
        assertSame(fallback, prioritizeAudioDecoders(fallback, AudioDecoderPreference.HARDWARE, 29, kind))
        val empty = emptyList<String>()
        assertSame(empty, prioritizeAudioDecoders(empty, AudioDecoderPreference.HARDWARE, 29, kind))
    }

    @Test fun android10AndLaterUseDeclaredCapabilitiesIncludingVendorSoftwareAndUnknown() {
        assertEquals(AudioDecoderKind.HARDWARE, audioDecoderKind("example", 29, hardware = true, software = false))
        assertEquals(AudioDecoderKind.SOFTWARE, audioDecoderKind("vendor.name", 37, hardware = false, software = true))
        assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind("vendor.name", 35, hardware = false, software = false))
        assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind("vendor.name", 35, hardware = true, software = true))
    }

    @Test fun conflictingTypeMarkersStayAvailableWithoutTakingPriorityOverVerifiedCodecs() {
        val conflicting = "c2.qti.alac.sw.decoder"
        val hardware = "c2.qti.alac.hw.decoder"
        val codecs = listOf(conflicting, hardware)
        val kind = { name: String -> audioDecoderKind(name, 37, hardware = true, software = false) }
        assertEquals(AudioDecoderKind.UNKNOWN, kind(conflicting))
        assertEquals(AudioDecoderKind.UNKNOWN, kind("c2.qti.flac.SW.decoder"))
        assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind(hardware, 29, hardware = false, software = true))
        assertEquals(AudioDecoderKind.HARDWARE, kind(hardware))
        assertEquals(listOf(hardware, conflicting), prioritizeAudioDecoders(codecs, AudioDecoderPreference.HARDWARE, 37, kind))
        assertSame(codecs, prioritizeAudioDecoders(codecs, AudioDecoderPreference.SOFTWARE, 37, kind))
        assertSame(codecs, prioritizeAudioDecoders(codecs, AudioDecoderPreference.SYSTEM, 37, kind))
    }

    @Test fun inProcessSoftwareDecodersArePromotedAheadOfSandboxedSoftware() {
        val codecs = listOf(
            "c2.android.aac.decoder",
            "c2.android.inproc.aac.decoder",
            "c2.qti.aac.hw.decoder",
        )
        val kind = { name: String ->
            if (name.contains(".hw.")) AudioDecoderKind.HARDWARE else AudioDecoderKind.SOFTWARE
        }
        assertEquals(
            listOf("c2.android.inproc.aac.decoder", "c2.android.aac.decoder", "c2.qti.aac.hw.decoder"),
            prioritizeAudioDecoders(codecs, AudioDecoderPreference.SYSTEM, 37, kind) { it },
        )
        assertEquals(
            listOf("c2.android.inproc.aac.decoder", "c2.android.aac.decoder", "c2.qti.aac.hw.decoder"),
            prioritizeAudioDecoders(codecs, AudioDecoderPreference.SOFTWARE, 37, kind) { it },
        )
        assertEquals(
            listOf("c2.qti.aac.hw.decoder", "c2.android.inproc.aac.decoder", "c2.android.aac.decoder"),
            prioritizeAudioDecoders(codecs, AudioDecoderPreference.HARDWARE, 37, kind) { it },
        )
    }

    @Test fun legacyHardwarePreferenceTriesUnclassifiedCodecsBeforeKnownSoftware() {
        val software = "OMX.google.aac.decoder"
        val firstVendor = "OMX.vendor.one"
        val secondVendor = "OMX.vendor.two"
        val systemOrder = listOf(software, firstVendor, secondVendor)
        for (sdk in 26..28) {
            val kind = { name: String -> audioDecoderKind(name, sdk, hardware = false, software = true) }
            val hardwareFirst = prioritizeAudioDecoders(systemOrder, AudioDecoderPreference.HARDWARE, sdk, kind)
            assertEquals(listOf(firstVendor, secondVendor, software), hardwareFirst)
            assertEquals(AudioDecoderKind.UNKNOWN, kind(hardwareFirst.first()))
            assertSame(systemOrder, prioritizeAudioDecoders(systemOrder, AudioDecoderPreference.SYSTEM, sdk, kind))
            assertEquals(systemOrder, prioritizeAudioDecoders(hardwareFirst, AudioDecoderPreference.SOFTWARE, sdk, kind))
        }
    }

    @Test fun legacyAudioFlagsAndVendorNamesCannotProveHardware() {
        for (sdk in 26..28) {
            assertEquals(AudioDecoderKind.SOFTWARE, audioDecoderKind("OMX.google.aac.decoder", sdk, false, true))
            assertEquals(AudioDecoderKind.SOFTWARE, audioDecoderKind("c2.android.flac.decoder", sdk, false, false))
            assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind("OMX.vendor.decoder", sdk, true, false))
            assertEquals(AudioDecoderKind.UNKNOWN, audioDecoderKind("c2.vendor.soft.decoder", sdk, false, true))
        }
    }

    @Test fun openingLegacySettingsPreservesOtherPreferencesAndEveryChoiceSurvivesRestart() = runBlocking {
        val path = File(folder.root, "settings.preferences_pb")
        val key = stringPreferencesKey("audio_decoder_preference_v1")
        val choices = listOf(null, AudioDecoderPreference.HARDWARE, AudioDecoderPreference.SOFTWARE, AudioDecoderPreference.SYSTEM)
        for ((index, saved) in choices.withIndex()) {
            withPreferenceStore(path) { store ->
                val settings = SettingsRepository(store)
                if (index == 0) {
                    settings.setAutoAdaptQualityByNetwork(false)
                    assertNull(store.data.first()[key])
                }
                assertEquals(saved ?: AudioDecoderPreference.SYSTEM, settings.audioDecoderPreference.first())
                assertEquals(false, settings.autoAdaptQualityByNetwork.first())
                choices.getOrNull(index + 1)?.let { settings.setAudioDecoderPreference(it) }
                if (index == choices.lastIndex) {
                    store.edit { it[key] = "unrecognized" }
                    assertEquals(AudioDecoderPreference.SYSTEM, settings.audioDecoderPreference.first())
                    assertEquals("unrecognized", store.data.first()[key])
                    val wrongType = intPreferencesKey(key.name)
                    store.edit { it[wrongType] = 12 }
                    assertEquals(AudioDecoderPreference.SYSTEM, settings.audioDecoderPreference.first())
                    assertEquals(12, store.data.first()[wrongType])
                }
            }
        }
    }

    @Test fun livePcmIsNotReopenedOnVisualizerExitOrOverlapCompletion() {
        for (state in listOf(Player.STATE_READY, Player.STATE_BUFFERING)) {
            assertEquals(true, deferAudioOffloadEnable(true, false, true, state))
            assertEquals(false, deferAudioOffloadEnable(false, false, true, state))
            assertEquals(false, deferAudioOffloadEnable(true, true, true, state))
            assertEquals(false, deferAudioOffloadEnable(true, false, false, state))
        }
        for (state in listOf(Player.STATE_IDLE, Player.STATE_ENDED)) {
            assertEquals(false, deferAudioOffloadEnable(true, false, true, state))
        }
    }

    @Test fun audioOffloadPolicyAndDecoderDisplayLabels() {
        assertEquals(true, shouldUseAudioOffload(AudioDecoderPreference.HARDWARE, sdk = 37, visualObserverActive = false))
        assertEquals(false, shouldUseAudioOffload(AudioDecoderPreference.HARDWARE, sdk = 37, visualObserverActive = true))
        assertEquals(false, shouldUseAudioOffload(AudioDecoderPreference.HARDWARE, sdk = 28, visualObserverActive = false))
        assertEquals(false, shouldUseAudioOffload(AudioDecoderPreference.SOFTWARE, sdk = 37, visualObserverActive = false))
        assertEquals(true, shouldUseAudioOffload(AudioDecoderPreference.SYSTEM, sdk = 37, visualObserverActive = false))
        assertEquals(false, shouldUseAudioOffload(AudioDecoderPreference.SYSTEM, sdk = 37, visualObserverActive = true))
        assertEquals(false, shouldUseAudioOffload(AudioDecoderPreference.SYSTEM, sdk = 28, visualObserverActive = false))

        assertEquals("硬件直通 (DSP)", ActiveAudioDecoder("AudioDSP (audio/mpeg)", AudioDecoderKind.HARDWARE_OFFLOAD).displayKindLabel)
        assertEquals("进程内软解", ActiveAudioDecoder("c2.android.inproc.aac.decoder", AudioDecoderKind.SOFTWARE).displayKindLabel)
        assertEquals("软件解码", ActiveAudioDecoder("c2.android.mp3.decoder", AudioDecoderKind.SOFTWARE).displayKindLabel)
        assertEquals("硬件解码", ActiveAudioDecoder("c2.qti.aac.hw.decoder", AudioDecoderKind.HARDWARE).displayKindLabel)

        assertEquals("AAC", audioDecoderFormatLabel("audio/mp4a-latm"))
        assertEquals("FLAC", audioDecoderFormatLabel("audio/flac"))
        assertEquals("MP3", audioDecoderFormatLabel("audio/mpeg"))
        assertNull(audioDecoderFormatLabel(null))

        val playingStatus = formatAudioDecoderStatus(
            AudioDecoderPreference.SYSTEM,
            ActiveAudioDecoder("c2.android.inproc.aac.decoder", AudioDecoderKind.SOFTWARE, mimeType = "audio/mp4a-latm"),
            isPlaying = true,
        )
        assertEquals("使用中 · 进程内软解 · AAC\nc2.android.inproc.aac.decoder", playingStatus)

        val pausedFallback = formatAudioDecoderStatus(
            AudioDecoderPreference.HARDWARE,
            ActiveAudioDecoder("c2.android.flac.decoder", AudioDecoderKind.SOFTWARE, mimeType = "audio/flac"),
            isPlaying = false,
        )
        assertEquals("已暂停 · 软件解码 · FLAC\nc2.android.flac.decoder（已回退）", pausedFallback)

        val idleStatus = formatAudioDecoderStatus(AudioDecoderPreference.SYSTEM, null, isPlaying = false)
        assertEquals("待播放", idleStatus)
    }

    @Test fun fusionCacheBudgetIsIndependentOfTransitionAndRejectsUnknownLimits() = runBlocking {
        val path = File(folder.root, "fusion_cache.preferences_pb")
        withPreferenceStore(path) { store ->
            val settings = SettingsRepository(store)
            assertEquals(128, settings.fusionCacheLimitMb.first())
            settings.setAudioTransitionMode(AudioTransitionMode.SMART)
            for (mb in listOf(32, 64, 128, 256, 512, 0)) {
                settings.setFusionCacheLimitMb(mb)
                assertEquals(mb, SettingsRepository(store).fusionCacheLimitMb.first())
            }
            for (invalid in listOf(-1, 12, 1024)) settings.setFusionCacheLimitMb(invalid)
            assertEquals(0, settings.fusionCacheLimitMb.first())
            assertEquals(AudioTransitionMode.SMART, settings.audioTransitionMode.first())
            settings.setAudioTransitionMode(AudioTransitionMode.CROSSFADE)
            assertEquals(0, settings.fusionCacheLimitMb.first())
            store.edit { it[intPreferencesKey("fusion_cache_limit_mb_v1")] = Int.MAX_VALUE }
            assertEquals(128, settings.fusionCacheLimitMb.first())
            store.edit { it[stringPreferencesKey("fusion_cache_limit_mb_v1")] = "unknown" }
            assertEquals(128, settings.fusionCacheLimitMb.first())
        }
    }

    @Test fun audioTransitionModeDefaultsCrossfadePersistsAllModesAndMigratesLegacyOff() = runBlocking {
        val path = File(folder.root, "fade_settings.preferences_pb")
        withPreferenceStore(path) { store ->
            val settings = SettingsRepository(store)
            assertEquals(AudioTransitionMode.CROSSFADE, settings.audioTransitionMode.first())
            assertEquals(true, settings.audioFadeEnabled.first())
            assertEquals(DEFAULT_CROSSFADE_DURATION_SECONDS, settings.crossfadeDurationSeconds.first())

            settings.setAudioTransitionMode(AudioTransitionMode.OFF)
            assertEquals(AudioTransitionMode.OFF, settings.audioTransitionMode.first())
            assertEquals(false, settings.audioFadeEnabled.first())

            settings.setAudioTransitionMode(AudioTransitionMode.CROSSFADE)
            assertEquals(AudioTransitionMode.CROSSFADE, settings.audioTransitionMode.first())
            assertEquals(true, settings.audioFadeEnabled.first())

            settings.setCrossfadeDurationSeconds(8)
            assertEquals(8, settings.crossfadeDurationSeconds.first())
            settings.setAudioTransitionMode(AudioTransitionMode.SMART)
            val saved = store.data.first()
            assertEquals("smart", saved[stringPreferencesKey("audio_transition_mode_v1")])
            assertEquals(true, saved[booleanPreferencesKey("audio_fade_enabled_v1")])
            assertEquals(AudioTransitionMode.SMART, SettingsRepository(store).audioTransitionMode.first())
            assertTrue(settings.audioFadeEnabled.first())
            settings.setAudioTransitionMode(AudioTransitionMode.CROSSFADE)
            assertEquals(8, settings.crossfadeDurationSeconds.first())
            settings.setCrossfadeDurationSeconds(99)
            assertEquals(12, settings.crossfadeDurationSeconds.first())

            assertEquals(
                listOf(AudioTransitionMode.OFF, AudioTransitionMode.CROSSFADE, AudioTransitionMode.SMART),
                AudioTransitionMode.entries,
            )
            assertEquals(AudioTransitionMode.CROSSFADE, AudioTransitionMode.fromStored("auto_mix"))
            assertTrue(shouldUseAudioOffload(AudioDecoderPreference.SYSTEM, sdk = 34))
            assertEquals(AudioTransitionMode.OFF, AudioTransitionMode.fromStored(null, legacyFadeEnabled = false))
            assertEquals(AudioTransitionMode.CROSSFADE, AudioTransitionMode.fromStored(null, legacyFadeEnabled = true))
        }
    }
}
