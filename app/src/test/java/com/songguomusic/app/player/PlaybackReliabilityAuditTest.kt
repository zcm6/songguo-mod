package com.songguomusic.app.player

import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.songguomusic.app.data.local.mediaStoreSongSelection
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.bodianBitratePlan
import com.songguomusic.app.data.remote.detectKugouTrialResponse
import com.songguomusic.app.data.remote.extractKugouPlaybackUrl
import com.songguomusic.app.data.remote.kugouPlaybackCandidates
import com.songguomusic.app.data.remote.qqRequestCookie
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackReliabilityAuditTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun sharedAudioFocusStatePreservesContinuousLeaseAcrossSwapsAndHandlesDucking() {
        val state = SharedAudioFocusState()
        assertTrue(state.shouldRequestOsFocus(allowConcurrentPlayback = false))
        assertFalse(state.shouldRequestOsFocus(allowConcurrentPlayback = true))

        state.onOsFocusGranted()
        assertTrue(state.hasFocus)
        // Track switch / A-B crossfade / STATE_ENDED online URL resolve MUST NOT re-request OS focus.
        assertFalse(state.shouldRequestOsFocus(allowConcurrentPlayback = false))

        // Ducking reduces scale cleanly to 0.25f and restores on GAIN without dropping focus.
        assertEquals(
            SharedAudioFocusState.EventResult.DUCK_CHANGED,
            state.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, allowConcurrentPlayback = false),
        )
        assertEquals(SharedAudioFocusState.DUCK_VOLUME_SCALE, state.duckScale, 0.0001f)
        assertTrue(state.hasFocus)

        assertEquals(
            SharedAudioFocusState.EventResult.DUCK_CHANGED,
            state.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, allowConcurrentPlayback = false),
        )
        assertEquals(1f, state.duckScale, 0.0001f)

        // Transient loss pauses and marks transientlyPaused; GAIN resumes cleanly.
        assertEquals(
            SharedAudioFocusState.EventResult.LOST_TRANSIENT,
            state.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, allowConcurrentPlayback = false),
        )
        assertFalse(state.hasFocus)
        assertTrue(state.transientlyPaused)

        assertEquals(
            SharedAudioFocusState.EventResult.REGAINED_FROM_TRANSIENT,
            state.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, allowConcurrentPlayback = false),
        )
        assertTrue(state.hasFocus)
        assertFalse(state.transientlyPaused)

        // Permanent loss clears focus and does not mark transient pause.
        assertEquals(
            SharedAudioFocusState.EventResult.LOST_PERMANENT,
            state.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, allowConcurrentPlayback = false),
        )
        assertFalse(state.hasFocus)
        assertFalse(state.transientlyPaused)
        assertTrue(state.shouldRequestOsFocus(allowConcurrentPlayback = false))

        // Concurrent playback ignores focus loss events completely.
        state.onOsFocusGranted()
        assertEquals(
            SharedAudioFocusState.EventResult.NONE,
            state.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, allowConcurrentPlayback = true),
        )
        assertTrue(state.hasFocus)
    }

    @Test
    fun crossOriginRedirectStripsSecretsWhilePreservingUserAgentAndBilibiliReferer() {
        val from = "https://api.bilibili.com/x/player/playurl".toHttpUrl()
        val biliEdge = "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/audio.m4s".toHttpUrl()
        val foreign = "https://cdn.other-host.invalid/audio.mp3".toHttpUrl()

        assertFalse(shouldStripHeaderOnCrossOriginRedirect("User-Agent", from, foreign))
        assertFalse(shouldStripHeaderOnCrossOriginRedirect("Range", from, foreign))
        assertFalse(shouldStripHeaderOnCrossOriginRedirect("Accept", from, foreign))

        assertTrue(shouldStripHeaderOnCrossOriginRedirect("Cookie", from, biliEdge))
        assertTrue(shouldStripHeaderOnCrossOriginRedirect("Authorization", from, biliEdge))
        assertTrue(shouldStripHeaderOnCrossOriginRedirect("X-Custom-Token", from, foreign))

        assertFalse(shouldStripHeaderOnCrossOriginRedirect("Referer", from, biliEdge))
        assertTrue(shouldStripHeaderOnCrossOriginRedirect("Referer", from, foreign))
    }

    @Test
    fun smartMixAudioProcessorConsumesPartialFramesAndResistsNonFiniteInput() {
        val processor = SmartMixAudioProcessor(isActiveDeck = { true })
        // Reject impossible sample rates cleanly instead of producing NaN IIR coefficients.
        assertEquals(
            AudioProcessor.AudioFormat.NOT_SET,
            processor.configure(AudioProcessor.AudioFormat(1_000, 2, C.ENCODING_PCM_FLOAT)),
        )

        val format = processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT))
        assertEquals(C.ENCODING_PCM_FLOAT, format.encoding)
        @Suppress("DEPRECATION")
        processor.flush()
        processor.setDspState(
            SmartMixDspState(
                loudnessGain = 1.0f,
                lowGain = 0.8f,
                midGain = 1.0f,
                highGain = 0.9f,
                highPassHz = 120f,
                lowPassHz = 14_000f,
            ),
        )

        // Partial (< 1 stereo float frame = 8 bytes) input MUST be fully consumed to prevent DefaultAudioSink hangs.
        val tiny = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN)
        tiny.putFloat(0.25f)
        tiny.flip()
        processor.queueInput(tiny)
        assertFalse("Partial input buffer must be consumed", tiny.hasRemaining())

        // Non-finite input samples must never poison IIR state or output NaN/Infinity.
        val dirty = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.LITTLE_ENDIAN)
        dirty.putFloat(Float.NaN)
        dirty.putFloat(Float.POSITIVE_INFINITY)
        dirty.putFloat(Float.NEGATIVE_INFINITY)
        dirty.putFloat(0.5f)
        dirty.putFloat(-0.5f)
        dirty.putFloat(0.25f)
        dirty.putFloat(0.1f)
        dirty.putFloat(-0.1f)
        dirty.flip()
        processor.queueInput(dirty)
        assertFalse(dirty.hasRemaining())

        val out = processor.getOutput()
        assertTrue(out.remaining() == 8 * 4)
        while (out.hasRemaining()) {
            val sample = out.float
            assertTrue("Expected finite DSP output, got $sample", sample.isFinite())
        }
    }

    @Test
    fun audioOffloadRespectsOverlapAndBlockedFlagsWhilePreservingSteadyState() {
        assertTrue(
            shouldUseAudioOffload(
                preference = AudioDecoderPreference.SYSTEM,
                sdk = 37,
                visualObserverActive = false,
                smartMixActive = false,
                overlapActive = false,
                offloadBlockedForItem = false,
            ),
        )
        assertFalse(
            shouldUseAudioOffload(
                preference = AudioDecoderPreference.SYSTEM,
                sdk = 37,
                visualObserverActive = false,
                smartMixActive = false,
                overlapActive = true,
                offloadBlockedForItem = false,
            ),
        )
        assertFalse(
            shouldUseAudioOffload(
                preference = AudioDecoderPreference.HARDWARE,
                sdk = 37,
                visualObserverActive = false,
                smartMixActive = false,
                overlapActive = false,
                offloadBlockedForItem = true,
            ),
        )
    }

    @Test
    fun qqRequestCookieStripsNonAsciiProfileFieldsAndPreservesAuthTokens() {
        val raw = "uin=o123456; qm_keyst=Q_H_L_abc123; nick=松果🎵用户; ptnick_123456=中文昵称; wxopenid=ox_123; headpic=https://q.qlogo.cn/测试.jpg"
        val sanitized = qqRequestCookie(raw)
        assertTrue("uin=o123456" in sanitized)
        assertTrue("qm_keyst=Q_H_L_abc123" in sanitized)
        assertTrue("wxopenid=ox_123" in sanitized)
        assertFalse("nick=" in sanitized)
        assertFalse("ptnick_" in sanitized)
        assertFalse("headpic=" in sanitized)
        assertTrue("Sanitized cookie must be strict printable ASCII", sanitized.all { it.code in 0x20..0x7e })
    }

    @Test
    fun kugouV6PrivUrlArrayParsingTrialDetectionAndStandardFallbackWork() {
        val v6Response = json.parseToJsonElement(
            """
            {
              "status": 1,
              "data": [
                {
                  "hash": "abc",
                  "relate_goods": [
                    { "info": { "url": ["https://fs.open.kugou.com/v6_track.flac"] } }
                  ]
                }
              ]
            }
            """.trimIndent(),
        ) as JsonObject
        assertEquals("https://fs.open.kugou.com/v6_track.flac", extractKugouPlaybackUrl(v6Response))

        val trialByFlag = json.parseToJsonElement("""{"status":1,"is_free_part":1,"timeLength":60}""") as JsonObject
        val trialByFailProcess = json.parseToJsonElement("""{"status":1,"fail_process":4,"timeLength":60}""") as JsonObject
        val trialByShortClip = json.parseToJsonElement("""{"status":1,"timeLength":60}""") as JsonObject
        val fullTrack = json.parseToJsonElement("""{"status":1,"is_free_part":0,"timeLength":240}""") as JsonObject
        assertTrue(detectKugouTrialResponse(trialByFlag, 240_000L))
        assertTrue(detectKugouTrialResponse(trialByFailProcess, 240_000L))
        assertTrue(detectKugouTrialResponse(trialByShortClip, 240_000L))
        assertFalse(detectKugouTrialResponse(fullTrack, 240_000L))

        // When song.remoteId equals hq_hash, STANDARD quality must still produce a valid candidate!
        val hqHash = "a1b2c3d4e5f60718293a4b5c6d7e8f90"
        val sqHash = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"
        val kugouSong = Song(
            id = 99L,
            title = "测试酷狗",
            artist = "歌手",
            album = "专辑",
            albumId = 0L,
            durationMs = 240_000L,
            path = null,
            dateAddedSec = 0L,
            track = 0,
            source = MusicSource.KUGOU,
            remoteId = hqHash,
            platformData = mapOf(
                "hq_hash" to hqHash,
                "sq_hash" to sqHash,
            ),
        )
        val standardCandidates = kugouPlaybackCandidates(kugouSong, hqHash, PlaybackQuality.STANDARD)
        assertTrue("STANDARD candidates must not be empty when remoteId == hq_hash", standardCandidates.isNotEmpty())
        assertEquals(hqHash, standardCandidates.first().hash)
    }

    @Test
    fun bodianHighPlanExcludesHiResAndOnlineRetryPolicyStopsOnTerminalMessages() {
        assertEquals(listOf(320, 128), bodianBitratePlan(PlaybackQuality.HIGH))
        assertEquals(listOf(2000, 20000, 320, 128), bodianBitratePlan(PlaybackQuality.LOSSLESS))
        assertFalse(
            shouldRetryOnlinePlaybackResolution(
                RemoteMusicRepository.PlaybackResolution(null, "汽水音乐暂未向免费账号提供播放地址"),
                MusicSource.QISHUI,
            ),
        )
        assertFalse(
            shouldRetryOnlinePlaybackResolution(
                RemoteMusicRepository.PlaybackResolution(null, "此音源已停用，请在插件管理中启用"),
                MusicSource.PLUGIN,
            ),
        )
        assertFalse(
            shouldRetryOnlinePlaybackResolution(
                RemoteMusicRepository.PlaybackResolution(null, "YouTube Music 当前未提供可直接播放的音频，此路径需要另行适配 yt-dlp"),
                MusicSource.PLUGIN,
            ),
        )
        assertTrue(
            shouldRetryOnlinePlaybackResolution(
                RemoteMusicRepository.PlaybackResolution(null, "网络连接超时，请稍后重试"),
                MusicSource.QQ,
            ),
        )
        assertTrue(sourceOnlineUrlMaxAgeMs(MusicSource.QQ) < sourceOnlineUrlMaxAgeMs(MusicSource.NETEASE))
        assertNotNull(pluginStreamMimeType("webm"))
        assertEquals(10, QqVipQueueAdvance.MAX_CONSECUTIVE_AUTO_SKIPS)
    }

    @Test
    fun mediaStoreSelectionFiltersZeroBytePendingAndTrashedFilesBySdk() {
        val api26 = mediaStoreSongSelection(26)
        assertTrue("is_music != 0" in api26)
        assertTrue("_size > 0" in api26)
        assertFalse("is_pending" in api26)

        val api29 = mediaStoreSongSelection(29)
        assertTrue("is_pending = 0" in api29)
        assertFalse("is_trashed" in api29)

        val api30 = mediaStoreSongSelection(30)
        assertTrue("is_pending = 0" in api30)
        assertTrue("is_trashed = 0" in api30)
    }
}
