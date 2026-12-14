package com.songguomusic.app.player.fusion

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class ShortFusionTest {
    private val rate = 48_000
    private val a by lazy { tone(16, 385) }
    private val b by lazy { tone(10, 70) }
    private fun tone(sec: Int, frequency: Int) = FloatArray(sec*rate*2) {
        (.4*sin(2*PI*frequency*(it/2)/rate)).toFloat()
    }

    @Test fun shortPickupBridgesTheLastLineWithoutLosingTheTwoPcmJoins() {
        val p = Plan(96.0,85.0,14.25,true,12000,short = true)
        assertTrue(PhraseMix.available(a,b,p))
        val mix = PhraseMix.render(a,b,p)
        assertEquals(12,mix.splitBeat)
        val t = FusionTimeline((mix.startSecA*1e6).toLong(),16_000_000,(mix.endSecB*1e6).toLong(),
            mix.samples.size*1_000_000L/96_000L,mix.bpmA,mix.bpmB,mix.splitBeat)
        assertTrue(t.valid)
        assertTrue(t.mediaUs(t.startUs + t.splitUs) - t.durationUs in 1_600_000..1_700_000)
        val begin = (mix.startSecA*rate).roundToInt()*2
        val resume = (mix.endSecB*rate).roundToInt()*2
        for (i in 0 until 512) {
            assertEquals(a[begin+i],mix.samples[i],0f)
            assertEquals(b[resume-1-i],mix.samples[mix.samples.lastIndex-i],0f)
        }
        assertTrue(mix.samples.all { it in -1f..1f })
    }

    @Test fun uncertainOrIncompatiblePickupCannotForceTheShortRoute() {
        val p = Plan(96.0,85.0,14.25,true,12000,short = true)
        assertFalse(PhraseMix.available(a,b,p.copy(bpmB=68.0)))
        assertFalse(PhraseMix.available(a,b,p.copy(cueSec=7.3)))
        assertFalse(PhraseMix.available(a,b,p.copy(firstFrame=Int.MAX_VALUE)))
        assertFalse(PhraseMix.available(a,b,p.copy(short=false)))
        assertFalse(TransitionEngine.analyze(a,b,TransitionEngine.Outro(96.0,14.25,true)).smart)
    }
}
