package com.songguomusic.app.ui.components

import com.songguomusic.app.data.remote.DedicatedRefreshOutcome
import com.songguomusic.app.ui.screens.settings.dedicatedRefreshNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerGeometryAndSettingsNoticeTest {
    @Test
    fun miniPlayerExpandedButtonsProvideNonOverlapping48dpTouchSlots() {
        val expanded = miniPlayerChromeGeometry(referenceChrome = true, compactProgress = 0f)
        assertTrue(expanded.hasSecondaryControls)
        assertTrue("Secondary control slot must be at least 48dp", expanded.secondaryControlSlotDp >= 48f)
        assertTrue("Gap between 48dp buttons must be non-negative", expanded.secondaryControlGapDp >= 0f)
        assertTrue("End padding must remain positive for optical alignment", expanded.contentEndDp > 0f)
        assertTrue(PlaybackChromeContentAlignment.miniEndPaddingDp > 0f)

        val compact = miniPlayerChromeGeometry(referenceChrome = true, compactProgress = 1f)
        assertFalse(compact.hasSecondaryControls)
        assertEquals(0f, compact.secondaryControlSlotDp, 0.001f)
    }

    @Test
    fun dedicatedRefreshOutcomeMapsDistinctUserFacingNotices() {
        val (refreshedMsg, refreshedFail) = dedicatedRefreshNotice(DedicatedRefreshOutcome.REFRESHED)
        assertEquals("专属音源状态已刷新", refreshedMsg)
        assertFalse(refreshedFail)

        val (expiredMsg, expiredFail) = dedicatedRefreshNotice(DedicatedRefreshOutcome.EXPIRED)
        assertTrue(expiredMsg.contains("过期"))
        assertTrue(expiredFail)

        val (offlineMsg, offlineFail) = dedicatedRefreshNotice(DedicatedRefreshOutcome.NETWORK_UNAVAILABLE)
        assertTrue(offlineMsg.contains("网络不可用"))
        assertFalse(offlineMsg.contains("已刷新"))
        assertTrue(offlineFail)

        val (unconfiguredMsg, unconfiguredFail) = dedicatedRefreshNotice(DedicatedRefreshOutcome.NOT_CONFIGURED)
        assertFalse(unconfiguredMsg.contains("已刷新"))
        assertTrue(unconfiguredFail)
    }
}
