package com.songguomusic.app.player.fusion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class DecayMixTest {
    private val rate = TransitionEngine.RATE
    private val tempo = Tempo(100.0, .93, .2)
    private val cue = 23.6
    private val pickup = .18
    private val period = .6
    private val downbeat = pickup + 16 * period

    private fun stereo(seconds: Int, value: (Double) -> Double): FloatArray {
        val x = FloatArray(2 * seconds * rate)
        for (i in 0 until seconds * rate) {
            val sample = value(i.toDouble() / rate).toFloat()
            x[2*i] = sample
            x[2*i+1] = sample * .83f
        }
        return x
    }

    private fun tail() = stereo(32) { t ->
        if (t < cue) .30 * sin(2 * PI * 75 * t)
        else .067 * exp(-(t - cue) / 1.15) * sin(2 * PI * 480 * t)
    }

    private fun head() = stereo(18) { t ->
        when {
            t < pickup -> 0.0
            t < downbeat -> .06 * sin(2 * PI * 600 * t)
            else -> .28 * sin(2 * PI * 100 * t)
        }
    }

    @Test fun alignedStopFeedsTheTailUnderThePickupAndRestoresTheOriginalDownbeat() {
        val a = tail()
        val b = head()
        val outro = checkNotNull(DecayMix.outro(a, tempo))
        assertEquals(cue, outro.cue, 1e-7)
        val plan = checkNotNull(DecayMix.plan(a,b,outro,tempo.copy(phaseSec = pickup)))
        assertTrue(plan.decay)
        assertTrue(PhraseMix.available(a,b,plan))
        val bridge = PhraseMix.render(a,b,plan)
        assertEquals(16, bridge.splitBeat)
        assertEquals(8*period, bridge.overlapSec, .5/rate)
        assertEquals(cue-16*period, bridge.startSecA, .5/rate)
        assertEquals(downbeat, bridge.endSecB, .5/rate)
        val time = FusionTimeline(
            (bridge.startSecA * 1e6).toLong(), 32_000_000, (bridge.endSecB * 1e6).toLong(),
            bridge.samples.size * 1_000_000L / 96_000L, bridge.bpmA, bridge.bpmB, bridge.splitBeat,
        )
        assertTrue(time.valid)
        assertEquals(23_600_000L, time.startUs + time.splitUs)
        val from = 14 * rate * 2
        val to = 978 * rate / 100 * 2
        val x = bridge.samples
        for (j in 0 until 1024) {
            assertEquals(a[from+j], x[j], 1e-7f)
            assertEquals(b[to-1-j], x[x.lastIndex-j], 1e-7f)
        }
        val overlap = (10.2*rate).toInt()*2
        assertTrue((overlap until overlap+4800).any { abs(x[it]) > .10f })
        assertTrue(x.all { it.isFinite() && abs(it) <= 1f })
    }

    @Test fun excludesTempoMismatchUncertainPulseAndMissingPickupOrDownbeat() {
        val a = tail()
        val b = head()
        val outro = checkNotNull(DecayMix.outro(a,tempo))
        val incoming = tempo.copy(phaseSec = pickup)
        assertNull(DecayMix.outro(a,tempo.copy(confidence = .55)))
        assertNull(DecayMix.plan(a,b,outro,incoming.copy(bpm = 98.0)))
        assertNull(DecayMix.plan(a,b,outro,incoming.copy(confidence = .50)))
        val at = 978 * rate / 100 * 2
        b.fill(0f, 0, at)
        assertNull(DecayMix.plan(a,b,outro,incoming))
        val quiet = head()
        quiet.fill(0f, at)
        assertNull(DecayMix.plan(a,quiet,outro,incoming))
    }

    @Test fun highFrequenciesLeaveBeforeTheLastBeatWithoutCuttingTheTail() {
        val a = stereo(32) { .15*sin(2 * PI * 7100 * it) }
        val b = FloatArray(18*rate*2)
        val plan = Plan(100.0,100.0,cue,true,(rate*pickup).toInt(),decay = true)
        val x = PhraseMix.render(a,b,plan).samples
        fun rms(start: Double): Double {
            val idx = (start*rate).toInt()
            return kotlin.math.sqrt((idx until idx+4800).sumOf { x[2*it].toDouble()*x[2*it] }/4800)
        }
        assertTrue(rms(4.9) > .10)
        assertTrue(rms(9.42) in .002..0.04)
        assertTrue(x.takeLast(480).all { it == 0f })
    }

    @Test fun silenceOrALaterPhraseCannotBeMistakenForReverb() {
        val a = tail()
        a.fill(.34f, 28 * rate * 2, 29 * rate * 2)
        assertNull(DecayMix.outro(a,tempo))
        a.fill(0f, 236 * rate / 10 * 2)
        assertNull(DecayMix.outro(a,tempo))
    }
}
