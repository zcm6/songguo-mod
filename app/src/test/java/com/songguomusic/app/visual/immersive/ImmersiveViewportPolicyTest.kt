package com.songguomusic.app.visual.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImmersiveViewportPolicyTest {

    @Test
    fun usesRealEglSurfaceSizeWhenTextureViewResetsBufferOnAppResume() {
        // TextureView.getTextureLayer() resets SurfaceTexture to full 1440x3168 after app switch
        // while backgroundOnly desires 1/4 resolution 360x792. Viewport must fill full 1440x3168.
        val resolved = resolveImmersiveViewportSize(
            eglWidth = 1440,
            eglHeight = 3168,
            desiredWidth = 360,
            desiredHeight = 792,
        )
        assertEquals(ImmersiveViewportSize(1440, 3168), resolved)
        assertTrue(shouldReapplyImmersiveBufferSize(1440, 3168, 360, 792, attemptsUsed = 0))
        assertTrue(shouldReapplyImmersiveBufferSize(1440, 3168, 360, 792, attemptsUsed = 2))
        assertFalse(shouldReapplyImmersiveBufferSize(1440, 3168, 360, 792, attemptsUsed = 3))
    }

    @Test
    fun staysSteadyOnceBufferReturnsToQuarterResolution() {
        val resolved = resolveImmersiveViewportSize(
            eglWidth = 360,
            eglHeight = 792,
            desiredWidth = 360,
            desiredHeight = 792,
        )
        assertEquals(ImmersiveViewportSize(360, 792), resolved)
        assertFalse(shouldReapplyImmersiveBufferSize(360, 792, 360, 792, attemptsUsed = 0))
    }

    @Test
    fun fallsBackToDesiredViewportWhenEglQueryReturnsInvalidDimensions() {
        val resolved = resolveImmersiveViewportSize(
            eglWidth = 0,
            eglHeight = -1,
            desiredWidth = 360,
            desiredHeight = 792,
        )
        assertEquals(ImmersiveViewportSize(360, 792), resolved)
        assertFalse(shouldReapplyImmersiveBufferSize(0, 792, 360, 792, attemptsUsed = 0))
    }
}
