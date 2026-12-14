package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class GrooveMixTest {
    private val rate = 48000

    // Different pitches, a changing melody, alternating kick levels, no identical loops.
    private fun track(seconds: Int, bpm: Double, pitch: Double, pickup: Double = .09): FloatArray {
        val result = FloatArray(seconds*2*rate)
        for (i in 0 until seconds*rate) {
            val t = i.toDouble()/rate-pickup
            if (t < 0) continue
            val beat = t*bpm/60
            val phase = (beat-floor(beat))*60/bpm
            val hit = exp(-phase*24) * (if (beat.toInt()%4==0) .63 else .46) * sin(phase*390)
            val note = sin(t*pitch+2.5*sin(.83*t)) * (.052+.042*exp(-phase*14))
            val top = exp(-phase*95)*.19*sin(phase*17543)
            result[2*i] = (note+hit+top).toFloat()
            result[2*i+1] = (note*.6+hit-top).toFloat()
        }
        return result
    }

    @Test fun realLayerTimeExcludesDryHandlesAndBothDryJoinsAreExact() {
        val a = track(32,107.0,2507.0)
        val b = track(28,130.0,3341.0)
        val result = planFusion(TrackClip(a,128.0,160.0,44100,false),
            TrackClip(b,0.0,185.0,44100,false),160000000L,false,true)
        assertEquals("groove",result.origin)
        val offer = requireNotNull(result.offer)
        val layers = requireNotNull(offer.layers)
        val time = offer.time
        assertTrue(time.valid)
        assertEquals(107.0,time.bpmA,.4)
        assertEquals(130.0,time.bpmB,.4)
        assertTrue(layers.dualMs >= 18_000)
        assertTrue(layers.lastMs-layers.firstMs >= 20_000)
        assertTrue(layers.firstMs > 0 && layers.lastMs*1000 < time.lengthUs)
        val first = ((time.startUs-128000000L)*.048).roundToInt()
        val after = (time.resumeUs*.048).roundToInt()
        for (i in 0..400) {
            assertEquals(a[first*2+i],offer.samples[i],0f)
            assertEquals(b[after*2-i-1],offer.samples[offer.samples.lastIndex-i],0f)
        }
        assertTrue(offer.samples.all { it in -1f..1f })
        assertTrue(time.durationUs-time.mediaUs(time.startUs+time.splitUs-1) in 0..9150000L)
        assertEquals(time.durationUs+time.resumeUs,time.mediaUs(time.startUs+time.lengthUs))
    }

    @Test fun reversedTempoRampSupportsLateEntryWithoutRestartingTheClock() {
        val offer = requireNotNull(GrooveMix.render(track(32,128.0,1215.0),track(28,112.0,1894.0),0.0,32000000L))
        val t = offer.time
        val seek = t.startUs + 3_000_000
        assertTrue(t.canEnter(seek))
        val e = t.Entry(seek)
        assertTrue(abs(e.position(seek)-seek) <= 2L)
        assertEquals(t.durationUs+t.resumeUs,e.position(t.startUs+t.lengthUs+e.shiftUs))
    }

    @Test fun aStationaryIntroCannotEarnAClockFromTheOtherSong() {
        val a = track(32,120.0,2111.0)
        val b = FloatArray(28*2*rate) { (.22*sin((it/2)*.018)).toFloat() }
        assertNull(GrooveMix.render(a,b,0.0,32000000L))
        assertNull(GrooveMix.render(a,FloatArray(2*rate),0.0,32000000L))
    }
}
