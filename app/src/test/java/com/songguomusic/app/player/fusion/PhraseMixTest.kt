package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PhraseMixTest {
    private val rate = TransitionEngine.RATE
    private fun signal(sec: Int) = FloatArray(sec * rate * 2) {
        (.24 * sin(2.0 * PI * (it / 2) * 330 / rate) * if (it % 2 == 0) 1 else -1).toFloat()
    }

    @Test fun unchangedClockPreservesAllSamplesInBothDirections() {
        val source = signal(2)
        val frames = 60121
        val expected = source.copyOf(2*frames)
        assertArrayEquals(expected,BeatWarp.stretch(source,0,frames,0.0),0f)
        assertArrayEquals(expected,BeatWarp.stretch(source,frames,frames,0.0,true),0f)
    }

    @Test fun oppositeChannelPolarityAndPitchSurviveBothTempoDirections() {
        val source = signal(4)
        for (factor in listOf(-.057,.057)) {
            val n = rate*3
            val x = BeatWarp.stretch(source,0,n,factor/n)
            val crossings = (1 until n).count { x[2*it-2] <= 0 && x[2*it] > 0 }
            assertEquals(330.0, crossings / 3.0, 1.4)
            for (i in 0 until n step 13) {
                assertEquals(x[2*i], -x[2*i+1], 1e-6f)
                assertTrue(x[2*i].isFinite())
            }
        }
    }

    @Test fun fourBarOverlapEndsAtSecondCycleAndContinuesSampleAccurately() {
        val a = signal(31)
        val b = signal(22)
        val loop = rate*5 + 191
        val pickup = 367
        val p = Plan(86.0, 96.0, 24.0, true, pickup, loop, .91)
        assertTrue(PhraseMix.available(a,b,p))
        val x = PhraseMix.render(a,b,p)
        val bpmB = 480.0*rate / loop
        val seconds = 32*120.0 / (p.bpmA+bpmB)
        val origin = p.cueSec - 24*60/p.bpmA
        assertEquals(origin,x.startSecA,.51/rate)
        assertEquals((pickup+loop*2).toDouble()/rate,x.endSecB,.51/rate)
        assertEquals(seconds,x.samples.size/(2.0*rate),.51/rate)
        assertEquals(p.bpmA,x.bpmA,0.0)
        assertEquals(bpmB,x.bpmB,1e-6)
        val slope = (bpmB-p.bpmA) / seconds
        assertEquals(16.0,x.overlapSec * (x.bpmA + slope*x.overlapSec/2) / 60,.0001)
        val ramp = (origin*rate).roundToInt()
        val gate = x.samples.size/2
        for (i in 0 until 480) {
            for (ch in 0..1) {
                assertEquals(a[(ramp+i)*2+ch],x.samples[2*i+ch],1e-6f)
                assertEquals(b[(pickup+loop*2-1-i)*2+ch],x.samples[(gate-1-i)*2+ch],1e-6f)
            }
        }
        assertTrue(x.samples.all { it.isFinite() })
    }

    @Test fun tooLittlePrerollOrUnclearSecondCycleDeclinesMix() {
        val a = signal(29)
        val b = signal(18)
        val p = Plan(90.0, 96.0, 22.0, true, 0, rate*5, .91)
        assertTrue(PhraseMix.available(a,b,p))
        assertFalse(PhraseMix.available(a,b,p.copy(cueSec=12.0)))
        assertFalse(PhraseMix.available(a,b,p.copy(correlation=.69)))
        assertFalse(PhraseMix.available(a,b.copyOf(rate*20),p))
        assertFalse(PhraseMix.available(a,b,p.copy(smart=false)))
        assertFalse(PhraseMix.available(a,b,p.copy(firstFrame=-1)))
        assertFalse(PhraseMix.available(a,b,p.copy(loopFrames=Int.MAX_VALUE)))
        assertFalse(PhraseMix.available(a,b,p.copy(bpmA=72.0)))
    }

    @Test fun noFusionForSilenceOrSteadyTones() {
        val a = FloatArray(rate*2*8)
        val b = signal(8)
        assertFalse(TransitionEngine.analyze(a,b).smart)
        assertFalse(TransitionEngine.analyze(b,b).smart)
    }

    @Test fun limiterProtectsPeaksTogetherWithoutChangingNominalLevelOrEdges() {
        val audio = FloatArray(2*rate) { if (it % 2 == 0) .40f else -.2f }
        val center = rate/2
        audio[center*2] = 1.8f
        audio[center*2+1] = -.9f
        PhraseMix.protectPeaks(audio)
        assertEquals(.40f, audio[0], 0f)
        assertEquals(-.2f, audio.last(), 0f)
        assertEquals(.40f, audio[rate/2], 0f)
        assertTrue(audio[center*2] in .99f..1f)
        assertTrue(audio[(center-48)*2] < .4f)
        assertTrue(audio[(center+48)*2] < .4f)
        for (i in audio.indices step 2) assertEquals(-audio[i]*.5f, audio[i+1], 1e-6f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun neverEmitNonfinitePcm() {
        PhraseMix.protectPeaks(floatArrayOf(Float.NaN, 0f))
    }

    @Test fun interruptStopsWorkBeforeAnalysis() {
        Thread.currentThread().interrupt()
        try {
            TransitionEngine.analyze(floatArrayOf(), floatArrayOf())
            fail("analysis ignored cancellation")
        } catch (_: InterruptedException) {
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }
}
