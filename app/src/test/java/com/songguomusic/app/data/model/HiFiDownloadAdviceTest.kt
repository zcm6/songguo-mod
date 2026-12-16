package com.songguomusic.app.data.model

import com.songguomusic.app.data.model.HiFiAdviceTier.*
import org.junit.Assert.*
import org.junit.Test

class HiFiDownloadAdviceTest {
    @Test fun everyDownloadOptionHasTheIntendedEchoRecommendation() {
        val expected = mapOf(
            MusicSource.NETEASE to listOf(INCOMPATIBLE_WARNING, ULTIMATE, INCOMPATIBLE_WARNING, SPATIAL_HINT,
                RECOMMENDED, SOLID, STANDARD_LOSSY, STANDARD_LOSSY),
            MusicSource.QQ to listOf(ULTIMATE, UNAVAILABLE, RECOMMENDED, STANDARD_LOSSY, STANDARD_LOSSY),
            MusicSource.QISHUI to listOf(RECOMMENDED, STANDARD_LOSSY, STANDARD_LOSSY),
        )
        assertEquals(expected.keys, DownloadableMusicSources)
        for (source in MusicSource.entries) {
            assertEquals(source in expected, source.supportsSongDownload())
            val options = playbackQualityOptions(source)
            assertEquals(expected[source].orEmpty(), options.mapNotNull { hifiDownloadAdvice(source, it.quality)?.tier })
            for (quality in PlaybackQuality.entries) {
                val advice = hifiDownloadAdvice(source, quality)
                if (source !in expected || options.none { it.quality == quality }) {
                    assertNull(advice)
                    continue
                }
                assertNotNull(advice)
                assertTrue(advice!!.summary.isNotBlank())
                assertEquals(advice.tier == INCOMPATIBLE_WARNING, advice.warning)
                assertEquals(when (advice.tier) {
                    ULTIMATE -> "HiFi 极致"
                    RECOMMENDED -> "ECHO 推荐"
                    SOLID -> "ECHO 稳妥"
                    SPATIAL_HINT -> "空间渲染"
                    else -> null
                }, advice.badgeLabel)
            }
        }
    }
}
