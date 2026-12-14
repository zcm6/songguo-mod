package com.songguomusic.app.ui.screens.immersive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImmersivePredictiveBackPolicyTest {
    @Test fun visualActiveStaysLiveAcrossPredictiveBackAndCancelButRespectsEntryAndBackground() {
        // First entry before RESUMED stays inactive so bounded entry preparation owns it.
        assertFalse(
            immersiveVisualActive(
                isPageActive = true,
                resumed = false,
                started = true,
                hasBeenResumed = false,
                activityResumed = true,
            ),
        )
        // Settled RESUMED stage is active.
        assertTrue(
            immersiveVisualActive(
                isPageActive = true,
                resumed = true,
                started = true,
                hasBeenResumed = true,
                activityResumed = true,
            ),
        )
        // Predictive back drag and cancel rebound drop entry lifecycle from RESUMED to STARTED:
        // keep visuals and lyrics live instead of wiping lyrics or pausing stage ambience.
        assertTrue(
            immersiveVisualActive(
                isPageActive = true,
                resumed = false,
                started = true,
                hasBeenResumed = true,
                activityResumed = true,
            ),
        )
        // App switch / screen lock immediately suspends visuals.
        assertFalse(
            immersiveVisualActive(
                isPageActive = true,
                resumed = false,
                started = true,
                hasBeenResumed = true,
                activityResumed = false,
            ),
        )
        // Covering with NowPlaying or committing pop immediately suspends visuals.
        assertFalse(
            immersiveVisualActive(
                isPageActive = false,
                resumed = false,
                started = true,
                hasBeenResumed = true,
                activityResumed = true,
            ),
        )
    }

    @Test fun prepareEntryAppliesOnlyBeforeFirstResumedPresentation() {
        assertTrue(
            immersivePrepareEntryEligible(
                isPageActive = true,
                started = true,
                resumed = false,
                hasBeenResumed = false,
                activityResumed = true,
                windowFocused = true,
            ),
        )
        // Never re-enter preparation (which hides WebView alpha) during predictive back.
        assertFalse(
            immersivePrepareEntryEligible(
                isPageActive = true,
                started = true,
                resumed = false,
                hasBeenResumed = true,
                activityResumed = true,
                windowFocused = true,
            ),
        )
        assertFalse(
            immersivePrepareEntryEligible(
                isPageActive = true,
                started = true,
                resumed = true,
                hasBeenResumed = true,
                activityResumed = true,
                windowFocused = true,
            ),
        )
    }

    @Test fun interactiveDisablesDuringPredictiveBackEvenWhileVisualsStayLive() {
        assertTrue(
            immersiveInteractive(
                isPageActive = true,
                resumed = true,
                backGestureActive = false,
                detailOpen = false,
                globalQueueOpen = false,
                hasFailure = false,
            ),
        )
        assertFalse(
            immersiveInteractive(
                isPageActive = true,
                resumed = false,
                backGestureActive = true,
                detailOpen = false,
                globalQueueOpen = false,
                hasFailure = false,
            ),
        )
        assertFalse(
            immersiveInteractive(
                isPageActive = true,
                resumed = true,
                backGestureActive = true,
                detailOpen = false,
                globalQueueOpen = false,
                hasFailure = false,
            ),
        )
        assertFalse(
            immersiveInteractive(
                isPageActive = true,
                resumed = true,
                backGestureActive = false,
                detailOpen = true,
                globalQueueOpen = false,
                hasFailure = false,
            ),
        )
    }
}
