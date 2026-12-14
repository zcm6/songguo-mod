package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PercussionTest {
    private val rate = TransitionEngine.RATE
    private val plan = Plan(120.0,120.0,14.0,true,0,4*rate,.91)

    @Test fun carriesBassThroughLastAttackAndEndsOnCleanIncomingSamples() {
        val a = FloatArray(20*rate*2) { (.12*sin(2*PI*165*(it/2)/rate)).toFloat() }
        val b = FloatArray(16*rate*2)
        val x = PhraseMix.render(a,b,plan).samples
        fun rms(t: Double): Double {
            val start = (t*rate).roundToInt()
            val n = rate/10
            return sqrt((start until start+n).sumOf { x[2*it].toDouble().pow(2) } / n)
        }
        for (n in 0..34) assertTrue(rms(12.04+.1*n) > .055)
        assertTrue(rms(15.54)/rms(12.54) in .75..1.25)
        assertTrue(x.takeLast(480).all { it == 0f })
        assertTrue(x.all { it.isFinite() && abs(it) <= 1f })
    }

    @Test fun coincidentDrumHitsAlignOnBothChannelsButSeparateNotesStayPut() {
        val a = FloatArray(20*rate*2)
        val b = FloatArray(16*rate*2)
        fun pulse(y: FloatArray, ms: Int) {
            val i = 2*(ms*rate/1000)
            y[i] = .36f
            y[i+1] = -.36f
        }
        pulse(a,15000)
        pulse(b,5008)
        pulse(a,15500)
        pulse(b,5540)
        val x = PhraseMix.render(a,b,plan).samples
        fun hit(ms: Int) = x[2*(ms*rate/1000)]
        assertTrue(hit(13000) > .12f)
        assertEquals(0f,hit(13008),.005f)
        assertTrue(hit(13540) > .12f)
        for (i in 0 until x.size/2 step 12) assertEquals(-x[2*i],x[2*i+1],1e-6f)
    }
}
