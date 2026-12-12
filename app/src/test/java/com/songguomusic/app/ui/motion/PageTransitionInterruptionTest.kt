package com.songguomusic.app.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTransitionInterruptionTest {
    @Test fun defersPredictiveBackOnlyWhenNavigationEntryIsInFlight() {
        assertTrue(shouldDeferNavigationPredictiveBack(usesNavigationEvents = true, hasInFlightEntry = true))
        assertFalse(shouldDeferNavigationPredictiveBack(usesNavigationEvents = true, hasInFlightEntry = false))
        assertFalse(shouldDeferNavigationPredictiveBack(usesNavigationEvents = false, hasInFlightEntry = true))
    }

    @Test fun midEntryLocalPreviewTracksFingerAndHandsOffWithoutScaleJump() {
        val motion = PageReturnMotion()
        val held = motion.frame(clock = 0f, dragging = true, exiting = false, returning = true, localPreview = 0.20f)
        assertEquals(0f, held.departure, 1e-5f)
        assertTrue(held.previewScale < 0.99f)

        // Handoff to NavHost once entry finishes at exact same preview progress produces 0 jump.
        val handoff = motion.frame(clock = 0.20f, dragging = true, exiting = true, returning = true, localPreview = 0.20f)
        assertEquals(0f, handoff.departure, 1e-5f)
        assertEquals(held.previewScale, handoff.previewScale, 1e-5f)

        // Committing directly from a deferred mid-entry local preview (NavHost pop clock starts at 0)
        // preserves the exact held preview scale on frame 0 and blends smoothly to 1.0.
        val commitMotion = PageReturnMotion()
        commitMotion.seedPreviewClock(0.20f)
        val firstCommitFrame = commitMotion.frame(clock = 0f, dragging = false, exiting = true, returning = true)
        assertEquals(0f, firstCommitFrame.departure, 1e-5f)
        assertEquals(held.previewScale, firstCommitFrame.previewScale, 1e-5f)
        val midCommitFrame = commitMotion.frame(clock = 0.5f, dragging = false, exiting = true, returning = true)
        assertTrue(midCommitFrame.departure > 0f && midCommitFrame.departure < 1f)
        assertTrue(midCommitFrame.previewScale > firstCommitFrame.previewScale)
    }

    @Test fun pagerInterruptedReturnFadesOutCleanlyBeforeCrossingTabs() {
        assertEquals(1f, pagerInterruptedReturnAlpha(1f, 0f), 1e-5f)
        assertTrue(pagerInterruptedReturnAlpha(1f, 0.15f) in 0.5f..0.65f)
        assertEquals(0f, pagerInterruptedReturnAlpha(1f, 0.40f), 1e-5f)
        assertEquals(0f, pagerInterruptedReturnAlpha(1f, -0.50f), 1e-5f)
    }
}
