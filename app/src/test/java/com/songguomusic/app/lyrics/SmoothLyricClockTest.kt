package com.songguomusic.app.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmoothLyricClockTest {

    @Test
    fun extrapolatesSmoothlyAcrossCoarseAudioPositionBurstsAt120Hz() {
        val clock = SmoothLyricClock()
        val frameNs = 8_333_333L // ~120 Hz
        var nowNs = 1_000_000_000L
        var rawPosMs = 10_000L

        var previous = clock.sample(nowNs, rawPosMs, isPlaying = true)
        assertEquals(10_000.0, previous, 0.001)

        // Simulate 30 frames (~250 ms) where ExoPlayer dynamic scheduling/offload holds rawPosMs constant.
        repeat(30) {
            nowNs += frameNs
            val current = clock.sample(nowNs, rawPosMs, isPlaying = true)
            val delta = current - previous
            assertTrue("Expected smooth forward delta ~8.33ms, got $delta", delta in 8.0..8.7)
            previous = current
        }
        assertEquals(10_250.0, previous, 1.0)

        // Fresh audio clock sample arrives slightly ahead (+8 ms drift): converges gently without jumping.
        nowNs += frameNs
        rawPosMs = 10_266L
        val afterSync = clock.sample(nowNs, rawPosMs, isPlaying = true)
        val firstSyncStep = afterSync - previous
        assertTrue("Expected bounded smooth catchup step, got $firstSyncStep", firstSyncStep in 8.3..11.0)
        previous = afterSync

        repeat(20) {
            nowNs += frameNs
            val current = clock.sample(nowNs, rawPosMs, isPlaying = true)
            assertTrue("Clock must stay strictly forward during drift convergence", current >= previous)
            previous = current
        }
    }

    @Test
    fun absorbsSmallBackwardAudioJitterWithoutSteppingBackwards() {
        val clock = SmoothLyricClock()
        val frameNs = 8_333_333L
        var nowNs = 2_000_000_000L

        var previous = clock.sample(nowNs, 5_000L, isPlaying = true)
        repeat(12) {
            nowNs += frameNs
            previous = clock.sample(nowNs, 5_000L, isPlaying = true)
        }
        // ~5100 ms predicted, audio timestamp reports 5082 ms (-18 ms backward jitter).
        nowNs += frameNs
        val afterJitter = clock.sample(nowNs, 5_082L, isPlaying = true)
        assertTrue("Small AudioTrack jitter must not jump backward: $previous -> $afterJitter", afterJitter >= previous)
        assertTrue("Clock should slow down smoothly instead of snapping", afterJitter - previous < 8.34)
    }

    @Test
    fun snapsImmediatelyOnRealForwardOrBackwardSeekAndPause() {
        val clock = SmoothLyricClock()
        var nowNs = 3_000_000_000L
        clock.sample(nowNs, 20_000L, isPlaying = true)
        nowNs += 16_666_667L
        clock.sample(nowNs, 20_000L, isPlaying = true)

        // Forward seek by +15 s -> instant snap.
        nowNs += 16_666_667L
        assertEquals(35_000.0, clock.sample(nowNs, 35_000L, isPlaying = true), 0.001)

        // Backward seek by -10 s -> instant snap.
        nowNs += 16_666_667L
        assertEquals(25_000.0, clock.sample(nowNs, 25_000L, isPlaying = true), 0.001)

        // Pause -> freezes exactly on reported position.
        nowNs += 50_000_000L
        assertEquals(25_010.0, clock.sample(nowNs, 25_010L, isPlaying = false), 0.001)
    }

    @Test
    fun holdsSteadyWhenAudioStallsLongerThanStaleCap() {
        val clock = SmoothLyricClock(maxStaleExtrapolationMs = 500.0)
        var nowNs = 4_000_000_000L
        clock.sample(nowNs, 1_000L, isPlaying = true)

        // Advance 20 frames of 50ms each (1000ms total) while rawPositionMs stays stuck at 1000.
        var last = 1_000.0
        repeat(20) {
            nowNs += 50_000_000L
            last = clock.sample(nowNs, 1_000L, isPlaying = true)
        }
        assertEquals(1_500.0, last, 1.0)
    }
}
