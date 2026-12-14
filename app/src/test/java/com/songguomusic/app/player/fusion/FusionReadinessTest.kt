package com.songguomusic.app.player.fusion

import com.songguomusic.app.player.ShuffleQueueNavigator
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class FusionReadinessTest {
    private val mb = 1024L * 1024L

    @Test fun pressureRechecksBeforeCompactAndKeepsHeadroomForAudio() {
        assertEquals(FusionBudget.WAIT, fusionBudget(29 * mb, 0, 200_000L))
        assertEquals(FusionBudget.COMPACT, fusionBudget(59 * mb, 1, 187_000L))
        assertEquals(FusionBudget.FULL, fusionBudget(64 * mb, 0, 197_000L))
        assertEquals(FusionBudget.FULL, fusionBudget(117 * mb, 1, 197_000L))
        assertEquals(FusionBudget.COMPACT, fusionBudget(29 * mb, 1, 197_000L))
        assertEquals(FusionBudget.COMPACT, fusionBudget(45 * mb, 0, 24_000L))
        assertEquals(FusionBudget.WAIT, fusionBudget(23 * mb, 3, 20_000L))
        assertEquals(2500L, fusionRetryDelayMs("memory_limit", 0, 200_000L, 7000L))
        assertEquals(6000L, fusionRetryDelayMs("memory_limit", 1, 150_000L, 7000L))
        assertNull(fusionRetryDelayMs("memory_limit", 2, 12_000L, 7000L))
        assertNull(fusionRetryDelayMs("allocation", 1, 120_000L, 7000L))
        assertNull(fusionRetryDelayMs("network", 2, 120_000L, 7000L))
        for (reason in listOf("ineligible","silent","late","stale"))
            assertNull(fusionRetryDelayMs(reason, 0, 120_000L, 7000L))
    }

    @Test fun reservedShuffleDoesNotAdvanceBeforeAutoTransitionOrRepeatAtBagBoundary() {
        val navigator = ShuffleQueueNavigator(Random(7))
        navigator.reset(2, 0)
        var row = 0
        repeat(6) {
            val expected = 1 - row
            assertEquals(expected, navigator.reserveNext(2, row))
            assertEquals(expected, navigator.reserveNext(2, row))
            assertFalse(navigator.commitReserved(2, row, row))
            assertTrue(navigator.commitReserved(2, row, expected))
            assertFalse(navigator.commitReserved(2, row, expected))
            assertEquals(row, navigator.previous(2, expected))
            assertEquals(expected, navigator.next(2, row))
            row = expected
        }
        navigator.reset(5, 0)
        val old = checkNotNull(navigator.reserveNext(5, 0))
        val forced = 1 + old % 4
        navigator.forceNext(5, 0, forced)
        assertFalse(navigator.commitReserved(5, 0, old))
        assertTrue(navigator.commitReserved(5, 0, forced))
        assertEquals(0, navigator.previous(5, forced))
        assertNull(navigator.reserveNext(6, 0))
    }

    private fun window(seconds: Int, hz: Double) =
        FloatArray(seconds * 96_000) { (.22 * sin((it / 2) * hz * 2 * Math.PI / 48_000)).toFloat() }

    @Test fun unmeteredEdgesProduceRealNativeBridgeInBothBudgets() {
        val a = TrackClip(window(12, 196.0), 158.0, 170.0, 44100, false)
        val b = TrackClip(window(10, 329.63), 0.0, 200.0, 44100, false)
        for (compact in listOf(false,true)) {
            val result = planFusion(a,b,170_000_000L,compact,true)
            val offer = checkNotNull(result.offer)
            val time = offer.time
            assertTrue(time.valid && time.native && time.savedUs > 0)
            assertEquals(if (compact) "compact" else "adaptive", result.origin)
            assertEquals(time.durationUs + time.resumeUs, time.mediaUs(time.startUs + time.lengthUs))
            assertTrue(offer.samples.all { it.isFinite() && it in -1f..1f })
            assertEquals(time.startUs + time.splitUs, time.writtenUs(time.durationUs))
            assertEquals(time.startUs + time.lengthUs, time.writtenUs(time.durationUs + time.resumeUs))
            assertTrue(time.canEnter(time.startUs + 150_000))
            assertFalse(time.canEnter(time.startUs + time.splitUs))
        }
    }

    @Test fun incompatibleClocksUseMeasuredWindowWithoutSplicingPcm() {
        val a = TrackClip(window(12, 175.0), 158.0, 170.0, 44100, false)
        val b = TrackClip(window(10, 247.0), 0.0, 180.0, 48000, false)
        val result = planFusion(a,b,170_000_000L,false,true)
        assertNull(result.offer)
        assertEquals("adaptive_window", result.origin)
        assertTrue(result.windowMs in 1000L..9000L)
    }
}
