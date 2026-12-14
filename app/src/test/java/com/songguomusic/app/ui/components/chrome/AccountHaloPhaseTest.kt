package com.songguomusic.app.ui.components.chrome

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountHaloPhaseTest {
    @Test
    fun missingDisplayListFallsBackAndRejoinsWithoutRestartingTheCycle() {
        val phase = AccountHaloPhase()
        var ready = false
        var nativePhase = 0f
        val draw: (Float) -> Boolean = { value ->
            nativePhase = value
            ready
        }
        phase.attach(draw)
        phase.advance(10, 100.0)
        assertEquals(.17f, phase.floatValue, .0001f)

        ready = true
        phase.advance(20, 100.0)
        assertEquals(.37f, nativePhase, .0001f)
        // A successful bounded draw leaves Compose idle.
        assertEquals(.17f, phase.floatValue, .0001f)

        ready = false
        phase.advance(10, 100.0)
        assertEquals(.47f, phase.floatValue, .0001f)
        ready = true
        phase.advance(60, 100.0)
        assertEquals(.07f, nativePhase, .0001f)
        phase.detach(draw)
        assertEquals(.07f, phase.floatValue, .0001f)
    }

    @Test
    fun lateDisposalOfPreviousDockCannotDetachItsSuccessor() {
        val phase = AccountHaloPhase()
        val previous: (Float) -> Boolean = { true }
        phase.attach(previous)
        phase.advance(25, 100.0)
        var nextPhase = 0f
        val next: (Float) -> Boolean = { value ->
            nextPhase = value
            false
        }
        phase.attach(next)
        assertEquals(.32f, phase.floatValue, .0001f)
        phase.detach(previous)
        phase.advance(15, 100.0)
        assertEquals(.47f, nextPhase, .0001f)
        assertEquals(.47f, phase.floatValue, .0001f)
    }
}
