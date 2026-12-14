package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRecommendationShelfTest {
    private val daily = NeteaseRecommendationCollection.DAILY
    private val radar = NeteaseRecommendationCollection.RADAR

    @Test fun headerKeepsTheVisibleListWhenTheShelfTakesInputAndOnlyGraduallyReturns() {
        assertEquals(1f, dailyHeaderListWeight(0f, 1f), 0f)
        val firstFrame = dailyHeaderListWeight(.01f, .96f)
        assertTrue(firstFrame in .98f..1f)
        assertEquals(.75f, dailyHeaderListWeight(.20f, .60f), .0001f)
        assertEquals(0f, dailyHeaderListWeight(1f, 0f), 0f)
    }

    @Test fun headerBlendIsSymmetricAndNeverAddsBlackBetweenUnequalFades() {
        for (step in 0..100) {
            val enter = step / 100f
            val exit = (1f - enter * 1.375f).coerceAtLeast(0f)
            val list = dailyHeaderListWeight(exit, enter)
            val shelf = dailyHeaderListWeight(enter, exit)
            assertTrue(list in 0f..1f)
            assertEquals(1f, list + shelf, .0001f)
        }
        assertEquals(.5f, dailyHeaderListWeight(0f, 0f), 0f)
    }

    @Test fun shelfIsOnlyForTheFiveDailyCards() {
        val cards = setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU,
            MusicSource.QISHUI, MusicSource.BODIAN)
        for (source in MusicSource.entries) {
            assertEquals(source.name, source in cards, supportsDailyShelf(source, daily))
            assertFalse(source.name, supportsDailyShelf(source, radar))
        }
    }

    @Test fun shelfAndListKeepTheExistingSourceAndCollectionIdentity() {
        assertEquals("recommendation:NETEASE:DAILY", recommendationPlayerScope(MusicSource.NETEASE, daily))
        assertEquals("recommendation:NETEASE:RADAR", recommendationPlayerScope(MusicSource.NETEASE, radar))
        for (source in listOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) {
            assertEquals("recommendation:${source.name}", recommendationPlayerScope(source, daily))
        }
    }

    @Test fun staleRightsHintsDoNotDisableLiveQqAndQishuiResolution() {
        val song = Song(9, "推荐曲目", "歌手", "专辑", 1, 180_000, null, 0, 2, MusicSource.NETEASE,
            remoteId = "9", platformData = mapOf("unplayable_reason" to "暂无权益"))
        assertEquals("暂无权益", song.dailyUnavailableReason())
        assertNull(song.copy(source = MusicSource.QQ).dailyUnavailableReason())
        assertNull(song.copy(source = MusicSource.QISHUI).dailyUnavailableReason())
    }

    @Test fun refreshedShelfFollowsTheInspectedRecordAndBoundsMissingOrUnselectedPositions() {
        val first = Song(1, "第一首", "歌手", "专辑", 1, 180_000, null, 0, 1, MusicSource.QQ, remoteId = "1")
        val second = first.copy(id = 2, remoteId = "2", track = 2)
        val reordered = listOf(second, first)
        assertEquals(1f, restoredDailyShelfPosition(reordered, 0f, first.stableKey), 0f)
        assertEquals(0f, restoredDailyShelfPosition(reordered, .83f, second.stableKey), 0f)
        assertEquals(.3f, restoredDailyShelfPosition(reordered, .3f, null), 0f)
        assertEquals(0f, restoredDailyShelfPosition(listOf(second), 1f, first.stableKey), 0f)
        assertEquals(0f, restoredDailyShelfPosition(emptyList(), 1f, first.stableKey), 0f)
    }
}
