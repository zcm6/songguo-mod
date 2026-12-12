package com.songguomusic.app.ui.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImmersiveBottomBarTest {
    @Test fun lockAndReattachKeepBothHomeBarsHiddenUntilPop() {
        assertFalse(immersiveOwnsBottomBar("stage", null, false, false, false))
        assertTrue(immersiveOwnsBottomBar("stage", null, true, false, false))
        // STOP, temporary unmount and START can all precede RESUME.
        assertTrue(immersiveOwnsBottomBar("stage", "stage", false, false, false))
        assertTrue(immersiveOwnsBottomBar("stage", "stage", true, false, false))
        assertFalse(immersiveOwnsBottomBar(null, "stage", false, false, false))
    }

    @Test fun oldPresentationCannotHideHomeOrASecondLaunch() {
        assertFalse(immersiveOwnsBottomBar(null, null, true, false, false))
        assertFalse(immersiveOwnsBottomBar("next", "old", false, false, false))
        assertTrue(immersiveOwnsBottomBar("next", "old", true, false, false))
    }

    @Test fun predictiveBackAndCatalogUseTheActualHandoffUntilCancelled() {
        assertFalse(immersiveOwnsBottomBar("stage", "stage", true, true, false))
        assertFalse(immersiveOwnsBottomBar("stage", "stage", true, false, true))
        assertTrue(immersiveOwnsBottomBar("stage", "stage", false, false, false))
    }

    @Test fun staleDisposalCannotDisconnectTheRecreatedClock() {
        val link = ImmersivePlaybackBarLink()
        val old = Any()
        val current = Any()
        var position = 1f
        link.bindProgressProvider(old, { 0f }) { 0f }
        link.bindProgressProvider(current, { position }) { 0f }
        link.bindProgressProvider(old, null) { 0f }
        assertEquals(1f, link.progress(), 0f)
        position = .42f
        assertEquals(.42f, link.progress(), 0f)
        link.bindProgressProvider(current, null) { .12f }
        assertEquals(.12f, link.progress(), 0f)
    }
}
