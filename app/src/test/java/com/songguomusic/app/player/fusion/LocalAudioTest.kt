package com.songguomusic.app.player.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAudioTest {
    @Test fun compactSeeksCloserToTheEndAndLimitsBothPcmAllocations() {
        val duration = 180_345_000L
        for (compact in listOf(false, true)) {
            val tail = LocalAudio.Edge(true, duration, compact)
            val head = LocalAudio.Edge(false, duration, compact)
            val tailSeconds = if (compact) 12 else 38
            val headSeconds = if (compact) 10 else 32
            assertEquals(duration - tailSeconds * 1_000_000L, tail.wantedUs)
            assertEquals(0L, head.wantedUs)
            assertEquals(tailSeconds * 48_000, tail.capacityFrames)
            assertEquals(headSeconds * 48_000, head.capacityFrames)
            assertEquals(if (compact) 8_448_000 else 26_880_000,
                (tail.capacityFrames + head.capacityFrames) * 2 * Float.SIZE_BYTES)
        }
    }

    @Test fun tailDiscardsPrerollInPlaceAndUsesActualLastFrameTime() {
        val edge = LocalAudio.Edge(true, 180_000_000L, true)
        val sink = LocalAudio.Window(edge)
        val preroll = 12_000
        repeat(preroll) { sink.add(-.75f, .75f) }
        repeat(edge.capacityFrames) { i ->
            val sample = i.toFloat() / edge.capacityFrames
            sink.add(sample, -sample)
        }
        assertFalse(sink.done)
        val clip = sink.clip(167_762_000L, 44_100, false)
        assertEquals(168.012, clip.startSec, 1e-8)
        assertEquals(180.012, clip.durationSec, 1e-8)
        assertEquals(44_100, clip.sourceRate)
        assertFalse(clip.hasGaplessTrim)
        assertEquals(12 * 48_000 * 2, clip.pcm.size)
        for (frame in listOf(0, 1, preroll, edge.capacityFrames - 1)) {
            val expected = frame.toFloat() / edge.capacityFrames
            assertEquals(expected, clip.pcm[2 * frame], 0f)
            assertEquals(-expected, clip.pcm[2 * frame + 1], 0f)
        }
    }

    @Test fun introStopsAtTenSecondsWithoutChangingSourceClockOrTrimFlag() {
        val sink = LocalAudio.Window(LocalAudio.Edge(false, 187_123_000L, true))
        repeat(480_000) { sink.add(.1f, .2f) }
        assertTrue(sink.done)
        val clip = sink.clip(3_000L, 96_000, true)
        assertEquals(.003, clip.startSec, 1e-8)
        assertEquals(187.123, clip.durationSec, 1e-8)
        assertEquals(96_000, clip.sourceRate)
        assertTrue(clip.hasGaplessTrim)
        assertEquals(960_000, clip.pcm.size)
    }

    @Test fun shortAudioIsNeverPaddedAndTailClockMismatchIsRejected() {
        val edge = LocalAudio.Edge(true, 250_000L, true)
        assertEquals(0L, edge.wantedUs)
        val sink = LocalAudio.Window(edge)
        repeat(12_000) { sink.add(0f, 0f) }
        assertEquals(24_000, sink.clip(0, 48_000, false).pcm.size)
        assertTrue(runCatching { sink.clip(110_000L, 48_000, false) }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun rawPacketScratchGrowsInBoundedStepsAndKeepsLegacyFallback() {
        assertEquals(4096, LocalAudio.rawBufferBytes(1))
        assertEquals(8192, LocalAudio.rawBufferBytes(8192))
        assertEquals(16384, LocalAudio.rawBufferBytes(8193))
        assertEquals(1024 * 1024, LocalAudio.rawBufferBytes(-1))
        assertTrue(runCatching { LocalAudio.rawBufferBytes(Long.MAX_VALUE) }.isFailure)
    }
}
