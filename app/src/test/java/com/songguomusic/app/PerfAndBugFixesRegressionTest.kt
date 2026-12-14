package com.songguomusic.app

import androidx.compose.ui.geometry.Rect
import androidx.media3.common.Player
import com.songguomusic.app.data.listening.ListeningHistoryQuery
import com.songguomusic.app.data.listening.isOnlineListeningSource
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.player.ONLINE_PREFETCH_URL_MAX_AGE_MS
import com.songguomusic.app.player.SystemFavoriteTarget
import com.songguomusic.app.player.SystemRatingHistory
import com.songguomusic.app.player.isPrefetchedOnlineUrlFresh
import com.songguomusic.app.player.requiresPlaybackForeground
import com.songguomusic.app.player.retainForegroundForOnlineTransition
import com.songguomusic.app.player.shouldRetryOnlinePlaybackResolution
import com.songguomusic.app.ui.components.chrome.ArchiveRimConsumer
import com.songguomusic.app.ui.components.chrome.ArchiveRimFootprint
import com.songguomusic.app.ui.components.chrome.archiveRimOutsideSamples
import com.songguomusic.app.ui.motion.resolveCoveredPagerSettleTarget
import com.songguomusic.app.ui.screens.home.canProjectImmersiveEntryCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfAndBugFixesRegressionTest {

    @Test
    fun bodianIsAcceptedAsOnlineListeningSourceAndHistoryFilter() {
        assertTrue(isOnlineListeningSource("BODIAN"))
        val normalized = ListeningHistoryQuery(source = "bodian").normalized()
        assertEquals("BODIAN", normalized.source)
        assertTrue("BODIAN" in ListeningHistoryQuery.SOURCES)
    }

    @Test
    fun systemRatingHistoryAllowsMonotonicQqSongIdEnrichmentUnderSameOwnerAndGeneration() {
        val history = SystemRatingHistory()
        val initial = SystemFavoriteTarget(
            songKey = "QQ:001abc",
            rowKey = "QQ::001abc",
            owner = "uin123",
            generation = "gen1",
        )
        val enriched = initial.copy(rowKey = "QQ:98765:001abc")
        history.publish(initial)
        assertTrue(history.accepts(initial.songKey, initial))
        history.publish(enriched)
        assertTrue(history.accepts(enriched.songKey, enriched))
        assertTrue(history.accepts(null, enriched))

        // Conflicting songid or different owner must still become ambiguous.
        val conflicting = enriched.copy(rowKey = "QQ:55555:001abc")
        history.publish(conflicting)
        assertFalse(history.accepts(conflicting.songKey, conflicting))
    }

    @Test
    fun archiveRimOutsideSamplesAcceptsLiveNonOverlappingChromeConsumers() {
        val rim = Rect(100f, 400f, 200f, 500f)
        val dock = ArchiveRimFootprint(ArchiveRimConsumer.Dock, Any(), Rect(80f, 900f, 1000f, 1080f))
        val account = ArchiveRimFootprint(ArchiveRimConsumer.Account, Any(), Rect(1020f, 900f, 1200f, 1080f))
        assertTrue(archiveRimOutsideSamples(rim, listOf(dock, account)))

        // Missing dock or overlapping consumer must still reject projection.
        assertFalse(archiveRimOutsideSamples(rim, listOf(account)))
        val overlappingMini = ArchiveRimFootprint(ArchiveRimConsumer.Mini, Any(), Rect(50f, 450f, 1200f, 650f))
        assertFalse(archiveRimOutsideSamples(rim, listOf(dock, account, overlappingMini)))
    }

    @Test
    fun immersiveEntryOverlayRejectsChromeOverlapAndApron() {
        val viewport = Rect(0f, 0f, 1440f, 3168f)
        val topSafe = 480f
        val miniTop = 2576f
        val apron = 160f

        // Default Home card partially behind MiniPlayer must stay inside root_body_backdrop_source
        // so MiniPlayer continuously refracts the moon/stars and never flashes on transitions.
        val behindMini = Rect(64f, 2514f, 1376f, 2802f)
        assertFalse(canProjectImmersiveEntryCard(behindMini, viewport, topSafe, miniTop, true, apron))

        // Card inside MiniPlayer's blur sampling apron must also stay in the backdrop source.
        val insideMiniApron = Rect(64f, 2200f, 1376f, 2488f)
        assertFalse(canProjectImmersiveEntryCard(insideMiniApron, viewport, topSafe, miniTop, true, apron))

        // Card touching top search bar apron must stay in the backdrop source.
        val insideTopApron = Rect(64f, 400f, 1376f, 688f)
        assertFalse(canProjectImmersiveEntryCard(insideTopApron, viewport, topSafe, miniTop, true, apron))

        // When MiniPlayer is shown but its bounds are not yet measured, reject projection.
        val midScreen = Rect(64f, 1400f, 1376f, 1688f)
        assertFalse(canProjectImmersiveEntryCard(midScreen, viewport, topSafe, null, true, apron))

        // Completely unclipped mid-screen card strictly clear of top/bottom chrome & aprons may project.
        assertTrue(canProjectImmersiveEntryCard(midScreen, viewport, topSafe, miniTop, true, apron))
    }

    @Test
    fun backgroundForegroundServiceRetainedAcrossCrossfadeSwapForBothOnlineAndLocal() {
        // Active crossfade swap holds FGS even during the brief playWhenReady=false deck handoff
        // for both online and local queues, preventing Background ForegroundServiceStartNotAllowedException.
        assertTrue(
            retainForegroundForOnlineTransition(
                alreadyForeground = true,
                playWhenReady = false,
                state = Player.STATE_READY,
                online = true,
                replacementPending = false,
                crossfadeActive = true,
            ),
        )
        assertTrue(
            retainForegroundForOnlineTransition(
                alreadyForeground = true,
                playWhenReady = false,
                state = Player.STATE_IDLE,
                online = false,
                replacementPending = false,
                crossfadeActive = true,
            ),
        )
        assertTrue(
            requiresPlaybackForeground(
                requested = false,
                playWhenReady = false,
                playbackState = Player.STATE_IDLE,
                interruptionPending = false,
                crossfadeActive = true,
            ),
        )
        // Paused non-crossfade playback still demotes normally.
        assertFalse(
            retainForegroundForOnlineTransition(
                alreadyForeground = true,
                playWhenReady = false,
                state = Player.STATE_READY,
                online = true,
                replacementPending = false,
                crossfadeActive = false,
            ),
        )
        assertFalse(
            requiresPlaybackForeground(
                requested = false,
                playWhenReady = false,
                playbackState = Player.STATE_READY,
                interruptionPending = false,
                crossfadeActive = false,
            ),
        )
    }

    @Test
    fun prefetchedOnlineUrlFreshnessExpiresStaleBackgroundUrls() {
        assertFalse(isPrefetchedOnlineUrlFresh(null, nowMs = 10_000L))
        assertTrue(isPrefetchedOnlineUrlFresh(resolvedAtMs = 1_000L, nowMs = 1_000L))
        assertTrue(isPrefetchedOnlineUrlFresh(resolvedAtMs = 1_000L, nowMs = 1_000L + ONLINE_PREFETCH_URL_MAX_AGE_MS - 1L))
        assertFalse(isPrefetchedOnlineUrlFresh(resolvedAtMs = 1_000L, nowMs = 1_000L + ONLINE_PREFETCH_URL_MAX_AGE_MS))
        assertFalse(isPrefetchedOnlineUrlFresh(resolvedAtMs = 50_000L, nowMs = 10_000L))
    }

    @Test
    fun transientOnlineResolutionRetrySkipsTerminalRejectionsAndRetriesNetworkGlitches() {
        val sampleSong = Song(
            id = 1L, title = "T", artist = "A", album = "Al", albumId = 0L,
            durationMs = 200_000L, path = null, dateAddedSec = 0L, track = 1,
            source = MusicSource.QQ, remoteId = "001mid",
        )
        for (source in listOf(
            MusicSource.QQ, MusicSource.NETEASE, MusicSource.KUGOU,
            MusicSource.QISHUI, MusicSource.BODIAN, MusicSource.PLUGIN,
        )) {
            assertTrue(
                shouldRetryOnlinePlaybackResolution(
                    RemoteMusicRepository.PlaybackResolution(null, "QQ 音乐播放地址获取失败，请稍后重试"),
                    source,
                ),
            )
            assertTrue(
                shouldRetryOnlinePlaybackResolution(
                    RemoteMusicRepository.PlaybackResolution(null, "播放地址暂时无法读取，请重试"),
                    source,
                ),
            )
            // Authoritative VIP / login / rate-limit / copyright rejections must NEVER retry.
            assertFalse(
                shouldRetryOnlinePlaybackResolution(
                    RemoteMusicRepository.PlaybackResolution(null, "当前 QQ 音乐账号没有这首歌的会员播放权益", vipRequired = true),
                    source,
                ),
            )
            assertFalse(
                shouldRetryOnlinePlaybackResolution(
                    RemoteMusicRepository.PlaybackResolution(null, "波点音乐登录状态已失效，请重新扫码登录"),
                    source,
                ),
            )
            assertFalse(
                shouldRetryOnlinePlaybackResolution(
                    RemoteMusicRepository.PlaybackResolution(null, "汽水音乐请求频率受限，请稍后重试"),
                    source,
                ),
            )
            assertFalse(
                shouldRetryOnlinePlaybackResolution(
                    RemoteMusicRepository.PlaybackResolution(null, "暂无版权", observedSong = sampleSong),
                    source,
                ),
            )
        }
        assertFalse(
            shouldRetryOnlinePlaybackResolution(
                RemoteMusicRepository.PlaybackResolution(null, "网络错误"),
                MusicSource.LOCAL,
            ),
        )
        assertFalse(
            shouldRetryOnlinePlaybackResolution(
                RemoteMusicRepository.PlaybackResolution(null, "已交给 Spotify 播放", externalStarted = true),
                MusicSource.SPOTIFY,
            ),
        )
    }

    @Test
    fun coveredPagerSettleTargetFinishesInFlightTransitionWithoutFreezingHalfway() {
        // Pending dock tap takes precedence while page switch is mid-flight.
        assertEquals(
            2,
            resolveCoveredPagerSettleTarget(
                currentPage = 0,
                targetPage = 1,
                settledPage = 0,
                offsetFraction = 0.38f,
                pageCount = 4,
                pendingTargetPage = 2,
            ),
        )
        // Active swipe fling settles cleanly onto fling targetPage instead of stopping halfway.
        assertEquals(
            2,
            resolveCoveredPagerSettleTarget(
                currentPage = 1,
                targetPage = 2,
                settledPage = 1,
                offsetFraction = 0.28f,
                pageCount = 4,
            ),
        )
        // Fractional drag settles to nearest page (>= 0.5 -> next, < 0.5 -> current, <= -0.5 -> prev).
        assertEquals(
            2,
            resolveCoveredPagerSettleTarget(
                currentPage = 1,
                targetPage = 1,
                settledPage = 1,
                offsetFraction = 0.62f,
                pageCount = 4,
            ),
        )
        assertEquals(
            1,
            resolveCoveredPagerSettleTarget(
                currentPage = 1,
                targetPage = 1,
                settledPage = 1,
                offsetFraction = 0.35f,
                pageCount = 4,
            ),
        )
        assertEquals(
            0,
            resolveCoveredPagerSettleTarget(
                currentPage = 1,
                targetPage = 1,
                settledPage = 1,
                offsetFraction = -0.58f,
                pageCount = 4,
            ),
        )
        // Already settled on target page -> resolves cleanly to the current settled page.
        assertEquals(
            1,
            resolveCoveredPagerSettleTarget(
                currentPage = 1,
                targetPage = 1,
                settledPage = 1,
                offsetFraction = 0f,
                pageCount = 4,
            ),
        )
    }
}
