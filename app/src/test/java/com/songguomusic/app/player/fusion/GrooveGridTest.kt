package com.songguomusic.app.player.fusion

import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class GrooveGridTest {
    private val rate = 48_000
    private val onset = .189

    private fun drums(bpm: Double, seconds: Int = 12, amplitude: Double = .8,
                      bed: Double = .012, fade: Double = 0.0, hats: Double = 0.0,
                      anti: Boolean = false, missing: Set<Int> = emptySet()): FloatArray {
        val pcm = FloatArray(seconds * rate * 2)
        val period = 60.0 / bpm
        val muted = BooleanArray((seconds / period).toInt() + 1) { it in missing }
        for (i in 0 until pcm.size / 2) {
            val sec = i.toDouble() / rate
            val beat = floor((sec - onset) / period).toInt()
            val t = sec - onset - beat * period
            val kick = if (beat >= 0 && !muted[beat] && t < .14) amplitude *
                (.77 * sin(t * 2 * PI * 83) * exp(-30 * t) +
                    .23 * sin(t * 2 * PI * 4500) * exp(-149 * t)) else 0.0
            val u = t - period / 2
            val hat = if (hats > 0 && beat >= 0 && u >= 0)
                hats * sin(u * 2 * PI * 7160) * exp(-172 * u) else 0.0
            val v = (bed * sin(i * .031) + (1.0 - fade * sec / seconds) * (kick + hat)).toFloat()
            pcm[2 * i] = v
            pcm[2 * i + 1] = if (anti) -v else v
        }
        return pcm
    }

    private fun checkGrid(g: Groove, bpm: Double, start: Double, end: Double) {
        assertEquals(bpm, g.bpm, .20)
        assertTrue(g.anchorSec in start..end)
        val beat = (g.anchorSec - onset) * bpm / 60.0
        assertEquals(onset + round(beat) * 60.0 / bpm, g.anchorSec, .010)
        assertTrue(g.jitterSec in 0.0.. .010)
        assertTrue(g.confidence in .60..1.0)
    }

    @Test fun nonAlignedSixSecondWindowReportsOriginalPcmTimeAndIgnoresOutsideSamples() {
        val pcm = drums(132.4, seconds = 14)
        pcm[0] = Float.NaN
        pcm[pcm.lastIndex] = Float.NaN
        val grid = requireNotNull(GrooveGrid.detect(pcm, 3.383, 9.383))
        checkGrid(grid, 132.4, 3.383, 9.383)
        assertTrue(grid.matchedBeats >= 12)
    }

    @Test fun weakPercussionSurvivesAChanneledFadeUnderALouderSustainedBed() {
        val pcm = drums(97.2, amplitude = .025, bed = .2, fade = .84, anti = true)
        checkGrid(requireNotNull(GrooveGrid.detect(pcm, 0.0, 12.0)), 97.2, 0.0, 12.0)
    }

    @Test fun aLongDynamicTailKeepsItsFractionalTempo() {
        val pcm = drums(140.75, seconds = 30, fade = .55)
        val g = requireNotNull(GrooveGrid.detect(pcm, 0.0, 30.0))
        checkGrid(g, 140.75, 0.0, 30.0)
        assertTrue(g.matchedBeats >= 68)
    }

    @Test fun alternatingHatsDoNotDoubleTheAccentedKickTempo() {
        val pcm = drums(80.0, hats = .40)
        checkGrid(requireNotNull(GrooveGrid.detect(pcm, 0.0, 12.0)), 80.0, 0.0, 12.0)
    }

    @Test fun missingBeatsLowerConfidenceButIsolatedDrumsCannotInventATailGrid() {
        val drops = setOf(3, 4, 5, 6, 10, 11, 18)
        val full = requireNotNull(GrooveGrid.detect(drums(118.0), 0.0, 12.0))
        val partial = requireNotNull(GrooveGrid.detect(drums(118.0, fade = .98, missing = drops), 0.0, 12.0))
        checkGrid(partial, 118.0, 0.0, 12.0)
        assertTrue(partial.confidence < full.confidence)
        assertTrue(partial.matchedBeats < full.matchedBeats)
        assertNull(GrooveGrid.detect(drums(120.0, missing = (4..23).toSet()), 0.0, 12.0))
    }

    @Test fun silenceNoiseAndStationaryTonesHaveNoSupportedGrid() {
        val pcm = FloatArray(12 * rate)
        assertNull(GrooveGrid.detect(pcm, 0.0, 6.0))
        val random = Random(131)
        for (i in pcm.indices) pcm[i] = random.nextFloat() - .5f
        assertNull(GrooveGrid.detect(pcm, 0.0, 6.0))
        for (i in pcm.indices) pcm[i] = sin((i / 2) * 2.0 * PI * 55.0 / rate).toFloat()
        assertNull(GrooveGrid.detect(pcm, 0.0, 6.0))
    }

    @Test fun invalidWindowsFailClosedAndInterruptionPropagates() {
        val pcm = drums(110.0, seconds = 6)
        assertNull(GrooveGrid.detect(pcm, .5, 6.0))
        assertNull(GrooveGrid.detect(pcm, 5.0, 1.0))
        assertNull(GrooveGrid.detect(pcm, Double.NaN, 6.0))
        assertNull(GrooveGrid.detect(pcm.copyOf(pcm.size - 1), 0.0, 6.0))
        pcm[100_001] = Float.NaN
        assertNull(GrooveGrid.detect(pcm, 0.0, 6.0))
        Thread.currentThread().interrupt()
        try {
            GrooveGrid.detect(pcm, 0.0, 6.0)
            fail("interruption must propagate")
        } catch (_: InterruptedException) {
            // Expected on the analysis worker.
        } finally {
            Thread.interrupted()
        }
    }
}
