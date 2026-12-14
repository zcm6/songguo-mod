package com.songguomusic.app

import com.songguomusic.app.ui.components.MARQUEE_OFFSCREEN_MAX_HEIGHT_PX
import com.songguomusic.app.ui.components.MARQUEE_OFFSCREEN_MAX_WIDTH_PX
import com.songguomusic.app.ui.components.SongMarqueeMotionState
import com.songguomusic.app.ui.components.SongMarqueeTickOutcome
import com.songguomusic.app.ui.components.marqueeUsesOffscreenSubpixelLayer
import com.songguomusic.app.ui.motion.SharedDecorativeClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongPacedMarqueeTest {

    @Test
    fun overflowingMarqueeAdvancesComposeOffsetStateAndClampsLargeFrameGaps() {
        val state = SongMarqueeMotionState().apply {
            contentWidth = 1000
            containerWidth = 500
            densityPx = 2f
        }

        // First tick records baseline without moving offset.
        assertEquals(
            SongMarqueeTickOutcome.CONTINUE,
            state.advance(
                nowNanos = 1_000_000_000L,
                running = true,
                isAttached = true,
                iterations = Int.MAX_VALUE,
                spacingDp = 28f,
                velocityDpPerSec = 26f,
            ),
        )
        assertEquals(0f, state.offsetPxState.floatValue, 0.001f)

        // 50ms tick at 26dp/s * 2px/dp = 52px/s -> 2.6px.
        assertEquals(
            SongMarqueeTickOutcome.CONTINUE,
            state.advance(
                nowNanos = 1_050_000_000L,
                running = true,
                isAttached = true,
                iterations = Int.MAX_VALUE,
                spacingDp = 28f,
                velocityDpPerSec = 26f,
            ),
        )
        assertEquals(2.6f, state.offsetPxState.floatValue, 0.01f)

        // 500ms frame gap is clamped to 100ms -> +5.2px instead of +26px.
        assertEquals(
            SongMarqueeTickOutcome.CONTINUE,
            state.advance(
                nowNanos = 1_550_000_000L,
                running = true,
                isAttached = true,
                iterations = Int.MAX_VALUE,
                spacingDp = 28f,
                velocityDpPerSec = 26f,
            ),
        )
        assertEquals(7.8f, state.offsetPxState.floatValue, 0.01f)
    }

    @Test
    fun nonOverflowingOrPausedMarqueeStopsWithoutAdvancingOffset() {
        val state = SongMarqueeMotionState().apply {
            contentWidth = 400
            containerWidth = 500
            densityPx = 3f
        }

        assertFalse(state.overflows)
        assertEquals(
            SongMarqueeTickOutcome.STOP,
            state.advance(
                nowNanos = 1_000_000_000L,
                running = true,
                isAttached = true,
                iterations = Int.MAX_VALUE,
                spacingDp = 28f,
                velocityDpPerSec = 26f,
            ),
        )
        assertEquals(0f, state.offsetPxState.floatValue, 0.001f)

        state.contentWidth = 800
        assertTrue(state.overflows)
        assertEquals(
            SongMarqueeTickOutcome.STOP,
            state.advance(
                nowNanos = 2_000_000_000L,
                running = false,
                isAttached = true,
                iterations = Int.MAX_VALUE,
                spacingDp = 28f,
                velocityDpPerSec = 26f,
            ),
        )
        assertEquals(0f, state.offsetPxState.floatValue, 0.001f)
    }

    @Test
    fun finiteIterationsPauseBetweenSweepsAndStopCleanlyAtZeroOffset() {
        val state = SongMarqueeMotionState().apply {
            contentWidth = 100
            containerWidth = 50
            densityPx = 1f
        }
        // pacePx = 100 + 28 = 128px; at velocity 2600px/s with 0.1s dt clamp -> 260px > 128px in one step.
        val t0 = 1_000_000_000L
        assertEquals(SongMarqueeTickOutcome.CONTINUE, state.advance(t0, true, true, 2, 28f, 2600f))
        assertEquals(
            SongMarqueeTickOutcome.REPEAT_DELAY,
            state.advance(t0 + 100_000_000L, true, true, 2, 28f, 2600f),
        )
        assertEquals(1, state.completedIterations)
        assertEquals(0f, state.offsetPxState.floatValue, 0.001f)
        assertEquals(0L, state.lastTickNanos)

        // Second and final sweep completes and stops permanently.
        val t1 = 3_000_000_000L
        assertEquals(SongMarqueeTickOutcome.CONTINUE, state.advance(t1, true, true, 2, 28f, 2600f))
        assertEquals(
            SongMarqueeTickOutcome.STOP,
            state.advance(t1 + 100_000_000L, true, true, 2, 28f, 2600f),
        )
        assertEquals(2, state.completedIterations)
        assertEquals(0f, state.offsetPxState.floatValue, 0.001f)

        // Subsequent ticks stay stopped until reset().
        assertEquals(SongMarqueeTickOutcome.STOP, state.advance(t1 + 200_000_000L, true, true, 2, 28f, 2600f))
        state.reset()
        assertEquals(0, state.completedIterations)
        assertEquals(0f, state.offsetPxState.floatValue, 0.001f)
    }

    @Test
    fun sharedDecorativeClockDispatchesDirectMarqueeListenersAndSleepsWhenUnsubscribed() {
        val clock = SharedDecorativeClock()
        assertFalse(clock.hasSubscribers)

        val state = SongMarqueeMotionState().apply {
            contentWidth = 100
            containerWidth = 50
            densityPx = 1f
        }
        var ticks = 0
        lateinit var listener: (Long) -> Unit
        listener = { now ->
            ticks++
            val outcome = state.advance(now, true, true, 1, 28f, 2600f)
            if (outcome != SongMarqueeTickOutcome.CONTINUE) {
                clock.removeDirectListener(listener)
            }
        }

        clock.addDirectListener(listener)
        assertTrue(clock.hasSubscribers)

        clock.dispatchFrame(1_000_000_000L)
        assertEquals(1, ticks)
        assertTrue(clock.hasSubscribers)

        // Second frame completes the single sweep and removes listener safely during dispatch.
        clock.dispatchFrame(1_100_000_000L)
        assertEquals(2, ticks)
        assertFalse(clock.hasSubscribers)
        assertEquals(1, state.completedIterations)
        assertEquals(0f, state.offsetPxState.floatValue, 0.001f)
    }

    @Test
    fun highRefreshRate120HzSubpixelAdvanceIsDriftFreeAndBoundedForOffscreenLayer() {
        val state = SongMarqueeMotionState().apply {
            contentWidth = 2000
            containerWidth = 800
            densityPx = 4f
        }
        val frameNanos = 8_333_333L // 120Hz VSync
        var t = 10_000_000_000L
        assertEquals(SongMarqueeTickOutcome.CONTINUE, state.advance(t, true, true, Int.MAX_VALUE, 28f, 26f))
        repeat(120) {
            t += frameNanos
            assertEquals(SongMarqueeTickOutcome.CONTINUE, state.advance(t, true, true, Int.MAX_VALUE, 28f, 26f))
        }
        // 120 frames at 1/120s = 1.0s -> exact 26dp/s * 4px/dp = 104.0px travel without drift.
        assertEquals(104.0f, state.offsetPxState.floatValue, 0.05f)

        assertTrue(marqueeUsesOffscreenSubpixelLayer(1400, 88))
        assertTrue(marqueeUsesOffscreenSubpixelLayer(MARQUEE_OFFSCREEN_MAX_WIDTH_PX, MARQUEE_OFFSCREEN_MAX_HEIGHT_PX))
        assertFalse(marqueeUsesOffscreenSubpixelLayer(0, 88))
        assertFalse(marqueeUsesOffscreenSubpixelLayer(MARQUEE_OFFSCREEN_MAX_WIDTH_PX + 1, 88))
        assertFalse(marqueeUsesOffscreenSubpixelLayer(1400, MARQUEE_OFFSCREEN_MAX_HEIGHT_PX + 1))
    }
}
