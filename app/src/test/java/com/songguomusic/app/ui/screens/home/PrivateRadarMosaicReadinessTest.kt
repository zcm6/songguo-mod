package com.songguomusic.app.ui.screens.home

import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateRadarMosaicReadinessTest {
    @Test fun mosaicKeyAllowsSingleMissingCoverInThirtyFiveSongRadar() {
        val today = LocalDate.of(2026, 12, 11)
        val identity = RecommendationMosaicIdentity("NETEASE_RADAR", "123456", today)
        val members = (1..34).map { "NETEASE:$it" to "https://example.com/$it.jpg" } +
            ("NETEASE:35" to "")
        val key = recommendationMosaicKey(identity, members, width = 1000, height = 360, density = 3f, currentWindow = today)
        assertNotNull(key)
        assertEquals64Hex(key!!)
    }

    @Test fun mosaicKeyAllowsPreviousDayWindowForStaleWhileRevalidateDisplay() {
        val today = LocalDate.of(2026, 12, 11)
        val yesterday = today.minusDays(1)
        val stale = RecommendationMosaicIdentity("NETEASE_RADAR", "123456", yesterday)
        val tooOld = RecommendationMosaicIdentity("NETEASE_RADAR", "123456", today.minusDays(2))
        val members = listOf("NETEASE:1" to "https://example.com/1.jpg")
        assertNotNull(recommendationMosaicKey(stale, members, 800, 300, 3f, currentWindow = today))
        assertNull(recommendationMosaicKey(tooOld, members, 800, 300, 3f, currentWindow = today))
    }

    @Test fun mosaicKeyRejectsAllBlankArtworkList() {
        val today = LocalDate.of(2026, 12, 11)
        val identity = RecommendationMosaicIdentity("NETEASE_RADAR", "123456", today)
        val members = listOf("NETEASE:1" to "", "NETEASE:2" to "null")
        assertNull(recommendationMosaicKey(identity, members, 800, 300, 3f, currentWindow = today))
    }

    @Test fun homeContentReadinessRequiresRadarDiskCheckForNeteaseAndAllSources() {
        val withoutRadar = HomeContentReadiness(
            loaded = setOf(
                HomeContentPart.SESSION,
                HomeContentPart.RECENT,
                HomeContentPart.ORDER,
                HomeContentPart.NETEASE,
                HomeContentPart.QQ,
                HomeContentPart.KUGOU,
                HomeContentPart.QISHUI,
                HomeContentPart.BODIAN,
            ),
        )
        assertFalse(withoutRadar.readyFor(null))
        assertFalse(withoutRadar.readyFor("builtin:NETEASE"))
        assertTrue(withoutRadar.readyFor("builtin:QQ"))
        assertTrue(withoutRadar.readyFor("builtin:BODIAN"))
        assertTrue(withoutRadar.readyFor("builtin:LOCAL"))

        val withRadar = withoutRadar.copy(loaded = withoutRadar.loaded + HomeContentPart.NETEASE_RADAR)
        assertTrue(withRadar.readyFor(null))
        assertTrue(withRadar.readyFor("builtin:NETEASE"))
    }

    private fun assertEquals64Hex(key: String) {
        assertTrue(key.matches(Regex("[a-f0-9]{64}")))
    }
}
