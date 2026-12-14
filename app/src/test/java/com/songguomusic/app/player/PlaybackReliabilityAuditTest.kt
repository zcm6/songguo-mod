package com.songguomusic.app.player

import android.media.AudioManager
import androidx.compose.ui.geometry.Rect
import androidx.media3.common.C
import androidx.media3.common.Player
import com.songguomusic.app.data.local.mediaStoreSongSelection
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.bodianBitratePlan
import com.songguomusic.app.data.remote.decodeQqNickname
import com.songguomusic.app.data.remote.detectKugouTrialResponse
import com.songguomusic.app.data.remote.extractKugouPlaybackUrl
import com.songguomusic.app.data.remote.extractQqSessionNickname
import com.songguomusic.app.data.remote.kugouPlaybackCandidates
import com.songguomusic.app.data.remote.qqRequestCookie
import com.songguomusic.app.data.remote.resolveQqCookieNickname
import com.songguomusic.app.lyrics.computeLyricsSettingsFluidPose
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
    fun lyricsSettingsFluidMorphMaintainsContinuousGlassAndExactGlyphHandoff() {
        val source = Rect(1040f, 259f, 1154f, 373f)
        val target = Rect(96f, 405f, 1344f, 1001f)

        // At rest (0, 0): pixel-exact match to source gear icon, zero glass shell, 100% crisp gear glyph.
        val rest = computeLyricsSettingsFluidPose(source, target, 0f, 0f, 0f, 0f, closing = false, previewExit = 0f, density = 3f)
        assertEquals(source, rest.glassPose.bounds)
        assertEquals(0f, rest.glassPose.shellAlpha, 1e-4f)
        assertEquals(1f, rest.glyphAlpha, 1e-4f)
        assertEquals(0f, rest.glyphRotationDeg, 1e-4f)
        assertEquals(0f, rest.glyphBlur, 1e-4f)
        assertEquals(1f, rest.glyphScale, 1e-4f)
        assertEquals(source.center, rest.glyphCenter)
        assertEquals(null, rest.glassPose.accountFusion)

        // Mid-collapse (0.30, 0.28): glass shell stays 100% solid AND carries a continuous GPU SDF
        // liquid neck connecting the card into the gear-icon pearl while the gear icon re-emerges.
        val midClose = computeLyricsSettingsFluidPose(source, target, 0.30f, 0.28f, -1f, -1f, closing = true, previewExit = 0f, density = 3f)
        assertEquals(1f, midClose.glassPose.shellAlpha, 1e-4f)
        assertNotNull("Liquid SDF bridge must link card to gear pearl mid-flight", midClose.glassPose.accountFusion)
        assertTrue("SDF smoothness must be active mid-flight", midClose.glassPose.accountFusion!!.smoothness > 10f)
        assertTrue("Gear icon should smoothly re-emerge during collapse", midClose.glyphAlpha in 0.1f..0.9f)
        assertTrue("Bounds should stay strictly between source and target", midClose.glassPose.bounds.width in source.width..target.width)

        // Compact pearl near landing (0.14, 0.14): glass shell MUST remain solid all the way down to the gear pearl.
        val nearPearl = computeLyricsSettingsFluidPose(source, target, 0.14f, 0.14f, -1f, -1f, closing = true, previewExit = 0f, density = 3f)
        assertEquals(1f, nearPearl.glassPose.shellAlpha, 1e-4f)

        // Fully open (1, 1): exact target bounds, full glass & content, gear icon dissolved, fusion absorbed.
        val open = computeLyricsSettingsFluidPose(source, target, 1f, 1f, 0f, 0f, closing = false, previewExit = 0f, density = 3f)
        assertEquals(target, open.glassPose.bounds)
        assertEquals(1f, open.glassPose.shellAlpha, 1e-4f)
        assertEquals(1f, open.glassPose.contentAlpha, 1e-4f)
        assertEquals(0f, open.glyphAlpha, 1e-4f)
        assertEquals(null, open.glassPose.accountFusion)
    }

    @Test
    fun audioOffloadRespectsOverlapAndBlockedFlagsWhilePreservingSteadyState() {
        assertTrue(
            shouldUseAudioOffload(
                preference = AudioDecoderPreference.SYSTEM,
                sdk = 37,
                visualObserverActive = false,
                overlapActive = false,
                offloadBlockedForItem = false,
            ),
        )
        assertFalse(
            shouldUseAudioOffload(
                preference = AudioDecoderPreference.SYSTEM,
                sdk = 37,
                visualObserverActive = false,
                overlapActive = true,
                offloadBlockedForItem = false,
            ),
        )
        assertFalse(
            shouldUseAudioOffload(
                preference = AudioDecoderPreference.HARDWARE,
                sdk = 37,
                visualObserverActive = false,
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

    @Test
    fun qqNicknameDecodesHexUtf8PercentAndEntitiesWithoutCorruptingPlainAscii() {
        // Real observed regression: 🌲🌲🌲 returned as UTF-8 hex "f09f8cb2f09f8cb2f09f8cb2"
        assertEquals("🌲🌲🌲", decodeQqNickname("f09f8cb2f09f8cb2f09f8cb2"))
        assertEquals("松果", decodeQqNickname("e69dbee69e9c"))
        assertEquals("Song松果", decodeQqNickname("536f6e67e69dbee69e9c"))
        assertEquals("松果+音乐", decodeQqNickname("%E6%9D%BE%E6%9E%9C+%E9%9F%B3%E4%B9%90"))
        assertEquals("🌲&松果", decodeQqNickname("&#127794;&amp;&#x677E;&#x679C;"))

        // Plain ASCII/hex-looking real nicknames must NOT be corrupted.
        assertEquals("cafe", decodeQqNickname("cafe"))
        assertEquals("deadbeef", decodeQqNickname("deadbeef"))
        assertEquals("123456", decodeQqNickname("123456"))
        assertEquals("31323334", decodeQqNickname("31323334"))

        // Known ASCII hex from ptnick_* cookies or matching base nickname decodes cleanly.
        assertEquals("Song", decodeQqNickname("536f6e67", hexEncodedField = true))
        assertEquals("Song", decodeQqNickname("536f6e67", knownReadableNickname = "Song"))

        // Cookie resolution prefers explicit plain nickname over raw hex ptnick_, and decodes ptnick_ when alone.
        assertEquals(
            "松果",
            resolveQqCookieNickname(mapOf("ptnick_12345" to "e69dbee69e9c", "nickname" to "松果"), "12345"),
        )
        assertEquals(
            "松果",
            resolveQqCookieNickname(mapOf("ptnick_12345" to "e69dbee69e9c"), "12345"),
        )
        assertEquals(
            "Song",
            resolveQqCookieNickname(mapOf("ptnick_12345" to "536f6e67"), "12345"),
        )

        // Session extraction ignores server hostname and decodes hex creator nick from homepage or playlist profile.
        val profileWithHexNick = json.parseToJsonElement(
            """{"code":0,"hostname":"gzc-node-01","data":{"creator":{"nick":"f09f8cb2f09f8cb2f09f8cb2"}}}""",
        ) as JsonObject
        assertEquals("🌲🌲🌲", extractQqSessionNickname(profileWithHexNick, null))

        val failedProfile = json.parseToJsonElement("""{"code":1000,"hostname":"gzc-node-01","data":{}}""") as JsonObject
        val playlistWithHexNick = json.parseToJsonElement(
            """{"code":0,"req":{"code":0,"data":{"Name":"e69dbee69e9c","v_playlist":[]}}}""",
        ) as JsonObject
        assertEquals("松果", extractQqSessionNickname(failedProfile, playlistWithHexNick))
        assertEquals("", extractQqSessionNickname(failedProfile, null))
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun backgroundLongPauseResumePoliciesPreventStallAndZeroProgressWipe() {
        // 1. Warm RAM buffer (>= 3s ahead) resumes INSTANTLY without blocking on an API re-resolve,
        // even after a long background pause; background URL pre-warming refreshes the CDN URL silently.
        assertFalse(
            shouldRefreshOnlineStreamOnResume(
                isLocal = false,
                hasPlayerError = false,
                expiredGrant = false,
                playbackState = Player.STATE_READY,
                currentPositionMs = 95_000L,
                savedPositionMs = 95_000L,
                bufferedPositionMs = 120_000L,
                durationMs = 240_000L,
                urlFresh = false,
                pausedDurationMs = 900_000L,
            ),
        )
        assertTrue(
            shouldPrewarmOnlineUrlInBackground(
                isLocal = false,
                expiredGrant = false,
                bufferedPositionMs = 120_000L,
                durationMs = 240_000L,
                urlFresh = false,
            ),
        )
        // Entire song already buffered in RAM to EOF: neither blocking refresh nor background pre-warm needed.
        assertFalse(
            shouldRefreshOnlineStreamOnResume(
                isLocal = false,
                hasPlayerError = false,
                expiredGrant = false,
                playbackState = Player.STATE_READY,
                currentPositionMs = 95_000L,
                savedPositionMs = 95_000L,
                bufferedPositionMs = 239_500L,
                durationMs = 240_000L,
                urlFresh = false,
                pausedDurationMs = 900_000L,
            ),
        )
        assertFalse(
            shouldPrewarmOnlineUrlInBackground(
                isLocal = false,
                expiredGrant = false,
                bufferedPositionMs = 239_500L,
                durationMs = 240_000L,
                urlFresh = false,
            ),
        )
        // Brief pause with fresh URL: instant resume without network round-trip.
        assertFalse(
            shouldRefreshOnlineStreamOnResume(
                isLocal = false,
                hasPlayerError = false,
                expiredGrant = false,
                playbackState = Player.STATE_READY,
                currentPositionMs = 95_000L,
                savedPositionMs = 95_000L,
                bufferedPositionMs = 120_000L,
                durationMs = 240_000L,
                urlFresh = true,
                pausedDurationMs = 15_000L,
            ),
        )
        // Shallow remaining buffer (< 3s) after long pause: proactively refresh before playback starves.
        assertTrue(
            shouldRefreshOnlineStreamOnResume(
                isLocal = false,
                hasPlayerError = false,
                expiredGrant = false,
                playbackState = Player.STATE_READY,
                currentPositionMs = 95_000L,
                savedPositionMs = 95_000L,
                bufferedPositionMs = 96_500L,
                durationMs = 240_000L,
                urlFresh = false,
                pausedDurationMs = 240_000L,
            ),
        )
        // Expired grant (e.g. Qishui session): always refresh immediately.
        assertTrue(
            shouldRefreshOnlineStreamOnResume(
                isLocal = false,
                hasPlayerError = false,
                expiredGrant = true,
                playbackState = Player.STATE_READY,
                currentPositionMs = 95_000L,
                savedPositionMs = 95_000L,
                bufferedPositionMs = 160_000L,
                durationMs = 240_000L,
                urlFresh = true,
                pausedDurationMs = 10_000L,
            ),
        )
        // Premature STATE_ENDED mid-track refreshes at saved position instead of resetting to 0:00.
        assertTrue(
            shouldRefreshOnlineStreamOnResume(
                isLocal = false,
                hasPlayerError = false,
                expiredGrant = false,
                playbackState = Player.STATE_ENDED,
                currentPositionMs = 95_000L,
                savedPositionMs = 95_000L,
                bufferedPositionMs = 95_000L,
                durationMs = 240_000L,
                urlFresh = true,
                pausedDurationMs = 10_000L,
            ),
        )
        // Genuine end-of-track STATE_ENDED allows normal replay from 0:00.
        assertFalse(
            shouldRefreshOnlineStreamOnResume(
                isLocal = false,
                hasPlayerError = false,
                expiredGrant = false,
                playbackState = Player.STATE_ENDED,
                currentPositionMs = 239_000L,
                savedPositionMs = 239_000L,
                bufferedPositionMs = 240_000L,
                durationMs = 240_000L,
                urlFresh = false,
                pausedDurationMs = 600_000L,
            ),
        )

        // 2. UI progress guard never wipes a non-zero saved position to 0 during IDLE/BUFFERING/recovery.
        assertFalse(
            shouldSyncPlayerPositionToUi(
                livePositionMs = 0L,
                existingUiPositionMs = 95_000L,
                playbackState = Player.STATE_BUFFERING,
                hasPlayerError = false,
                recoveryInFlight = false,
                hasPendingResumeSeek = false,
            ),
        )
        assertFalse(
            shouldSyncPlayerPositionToUi(
                livePositionMs = 200L,
                existingUiPositionMs = 95_000L,
                playbackState = Player.STATE_READY,
                hasPlayerError = false,
                recoveryInFlight = false,
                hasPendingResumeSeek = true,
            ),
        )
        assertTrue(
            shouldSyncPlayerPositionToUi(
                livePositionMs = 95_500L,
                existingUiPositionMs = 95_000L,
                playbackState = Player.STATE_READY,
                hasPlayerError = false,
                recoveryInFlight = false,
                hasPendingResumeSeek = false,
            ),
        )

        // 3. Stall watchdog triggers fast recovery for frozen STATE_BUFFERING or frozen STATE_READY.
        assertEquals(
            PlaybackStallAction.REFRESH_ONLINE_URL,
            detectPlaybackStallAction(
                isLocal = false,
                playWhenReady = true,
                isPlaying = false,
                playbackState = Player.STATE_BUFFERING,
                suppressed = false,
                fadingOutToPause = false,
                recoveryInFlight = false,
                stalledElapsedMs = 8_000L,
            ),
        )
        assertEquals(
            PlaybackStallAction.RECOVER_STALLED_READY,
            detectPlaybackStallAction(
                isLocal = false,
                playWhenReady = true,
                isPlaying = false,
                playbackState = Player.STATE_READY,
                suppressed = false,
                fadingOutToPause = false,
                recoveryInFlight = false,
                stalledElapsedMs = 4_000L,
            ),
        )
        assertEquals(
            PlaybackStallAction.NONE,
            detectPlaybackStallAction(
                isLocal = false,
                playWhenReady = false,
                isPlaying = false,
                playbackState = Player.STATE_BUFFERING,
                suppressed = false,
                fadingOutToPause = false,
                recoveryInFlight = false,
                stalledElapsedMs = 20_000L,
            ),
        )

        // 4. SongLoadErrorHandlingPolicy fails immediately on expired HTTP 403/410 and gives
        // transient 5xx / network handoffs 3 bounded retries (~5.1s total) before erroring out.
        assertEquals(C.TIME_UNSET, playbackLoadErrorRetryDelayMs(401, 1))
        assertEquals(C.TIME_UNSET, playbackLoadErrorRetryDelayMs(403, 1))
        assertEquals(C.TIME_UNSET, playbackLoadErrorRetryDelayMs(404, 1))
        assertEquals(C.TIME_UNSET, playbackLoadErrorRetryDelayMs(410, 1))
        assertEquals(600L, playbackLoadErrorRetryDelayMs(502, 1))
        assertEquals(1_500L, playbackLoadErrorRetryDelayMs(502, 2))
        assertEquals(3_000L, playbackLoadErrorRetryDelayMs(502, 3))
        assertEquals(C.TIME_UNSET, playbackLoadErrorRetryDelayMs(502, 4))
        assertEquals(600L, playbackLoadErrorRetryDelayMs(null, 1))
        assertEquals(1_500L, playbackLoadErrorRetryDelayMs(null, 2))
        assertEquals(3_000L, playbackLoadErrorRetryDelayMs(null, 3))
        assertEquals(C.TIME_UNSET, playbackLoadErrorRetryDelayMs(null, 4))
    }

    @Test
    fun spontaneousPauseGuardsHandleFocusLossDelayedFocusPrematureEndAndIdleStall() {
        // 1. Permanent focus loss sets pausedByAudioFocusLoss + suppressPendingAutoplay to hold stale
        // async URL fetches, WITHOUT causing shouldIgnoreAudioFocusLoss() to block auto-resume!
        assertFalse(
            shouldIgnoreAudioFocusLoss(
                isFadingOutToPause = false,
                suppressPendingAutoplay = true,
                pausedByAudioFocusLoss = true,
            ),
        )
        // Explicit user/noisy/sleep pause (pausedByAudioFocusLoss = false) STILL ignores focus loss.
        assertTrue(
            shouldIgnoreAudioFocusLoss(
                isFadingOutToPause = false,
                suppressPendingAutoplay = true,
                pausedByAudioFocusLoss = false,
            ),
        )
        assertTrue(
            shouldIgnoreAudioFocusLoss(
                isFadingOutToPause = true,
                suppressPendingAutoplay = false,
                pausedByAudioFocusLoss = true,
            ),
        )

        // 2. AUDIOFOCUS_GAIN resumes after focus loss even while suppressPendingAutoplay blocked stale URLs,
        // but NEVER resumes after an explicit user pause.
        assertTrue(
            canResumeAfterFocusRegain(
                resumeAfterInterruption = true,
                allowConcurrentPlayback = false,
                isFadingOutToPause = false,
                suppressPendingAutoplay = true,
                pausedByAudioFocusLoss = true,
            ),
        )
        assertFalse(
            canResumeAfterFocusRegain(
                resumeAfterInterruption = true,
                allowConcurrentPlayback = false,
                isFadingOutToPause = false,
                suppressPendingAutoplay = true,
                pausedByAudioFocusLoss = false,
            ),
        )
        assertFalse(
            canResumeAfterFocusRegain(
                resumeAfterInterruption = false,
                allowConcurrentPlayback = false,
                isFadingOutToPause = false,
                suppressPendingAutoplay = true,
                pausedByAudioFocusLoss = true,
            ),
        )

        // 3. Delayed AudioFocus grant transitions cleanly to REGAINED_FROM_TRANSIENT upon AUDIOFOCUS_GAIN,
        // and unexpected AUDIOFOCUS_GAIN after permanent loss yields REGAINED_FROM_LOSS.
        val focus = SharedAudioFocusState()
        focus.onOsFocusDelayed()
        assertFalse(focus.hasFocus)
        assertTrue(focus.transientlyPaused)
        assertEquals(
            SharedAudioFocusState.EventResult.REGAINED_FROM_TRANSIENT,
            focus.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, allowConcurrentPlayback = false),
        )
        assertTrue(focus.hasFocus)
        assertFalse(focus.transientlyPaused)
        assertEquals(
            SharedAudioFocusState.EventResult.LOST_PERMANENT,
            focus.onFocusChange(AudioManager.AUDIOFOCUS_LOSS, allowConcurrentPlayback = false),
        )
        assertEquals(
            SharedAudioFocusState.EventResult.REGAINED_FROM_LOSS,
            focus.onFocusChange(AudioManager.AUDIOFOCUS_GAIN, allowConcurrentPlayback = false),
        )
        assertTrue(focus.hasFocus)

        // 4. Premature online STATE_ENDED mid-track triggers stream refresh, while genuine endings,
        // local files, trials, sleep-timer stops, and exhausted retries do not loop.
        assertTrue(
            isPrematureOnlineTrackEnd(
                isLocal = false,
                isTrial = false,
                playWhenReady = true,
                suppressPendingAutoplay = false,
                fadingOutToPause = false,
                sleepWaitingForTrackEnd = false,
                mediaDurationMs = 240_000L,
                positionMs = 75_000L,
                recoveryAttempts = 0,
            ),
        )
        assertFalse(
            isPrematureOnlineTrackEnd(
                isLocal = false,
                isTrial = false,
                playWhenReady = true,
                suppressPendingAutoplay = false,
                fadingOutToPause = false,
                sleepWaitingForTrackEnd = false,
                mediaDurationMs = 240_000L,
                positionMs = 236_500L,
                recoveryAttempts = 0,
            ),
        )
        assertFalse(
            isPrematureOnlineTrackEnd(
                isLocal = false,
                isTrial = true,
                playWhenReady = true,
                suppressPendingAutoplay = false,
                fadingOutToPause = false,
                sleepWaitingForTrackEnd = false,
                mediaDurationMs = 240_000L,
                positionMs = 30_000L,
                recoveryAttempts = 0,
            ),
        )
        assertFalse(
            isPrematureOnlineTrackEnd(
                isLocal = false,
                isTrial = false,
                playWhenReady = true,
                suppressPendingAutoplay = false,
                fadingOutToPause = false,
                sleepWaitingForTrackEnd = false,
                mediaDurationMs = 240_000L,
                positionMs = 75_000L,
                recoveryAttempts = 2,
            ),
        )

        // 5. Stall watchdog recovers an un-errored STATE_IDLE deck that still has playWhenReady = true.
        assertEquals(
            PlaybackStallAction.RECOVER_STALLED_READY,
            detectPlaybackStallAction(
                isLocal = false,
                playWhenReady = true,
                isPlaying = false,
                playbackState = Player.STATE_IDLE,
                suppressed = false,
                fadingOutToPause = false,
                recoveryInFlight = false,
                stalledElapsedMs = 4_000L,
                hasPlayerError = false,
                hasMediaItem = true,
            ),
        )
        assertEquals(
            PlaybackStallAction.NONE,
            detectPlaybackStallAction(
                isLocal = false,
                playWhenReady = true,
                isPlaying = false,
                playbackState = Player.STATE_IDLE,
                suppressed = false,
                fadingOutToPause = false,
                recoveryInFlight = false,
                stalledElapsedMs = 4_000L,
                hasPlayerError = true,
                hasMediaItem = true,
            ),
        )
    }
}
