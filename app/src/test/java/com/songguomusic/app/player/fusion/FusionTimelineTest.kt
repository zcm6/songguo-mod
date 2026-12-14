package com.songguomusic.app.player.fusion

import kotlin.math.roundToLong
import org.junit.Assert.*
import org.junit.Test

class FusionTimelineTest {
    private val example = FusionTimeline(152757000L,178492000L,10000000L,21215479L,85.0,96.0)

    @Test fun clocksMeetAtAudiblePositionsAndSkipAlreadyMixedIntro() {
        val t = example
        assertTrue(t.valid)
        assertEquals(t.startUs,t.writtenUs(t.startUs))
        assertEquals(t.startUs,t.mediaUs(t.startUs))
        val split = t.writtenUs(t.durationUs)
        assertEquals(t.startUs+t.splitUs, split)
        near(169698176L, t.mediaUs(split-1), 3)
        near(5000000L,t.mediaUs(split)-t.durationUs,25)
        val end = t.writtenUs(t.durationUs+t.resumeUs)
        assertEquals(t.startUs+t.lengthUs,end)
        assertEquals(t.durationUs+10000000L,t.mediaUs(end))
        assertEquals(t.durationUs+24000000L,t.mediaUs(end+14000000L))
    }

    @Test fun fasterAndSlowerPairsStayMonotoneOnEitherSideOfBoundary() {
        for ((a,b) in listOf(85.0 to 96.0,102.0 to 96.0,110.0 to 110.0)) {
            val start = 100000000L
            val span = (1920e6/(a+b)*2).roundToLong()
            val t = FusionTimeline(start,start+(1920e6/a).roundToLong()+1500000L,(960e6/b).roundToLong(),span,a,b)
            assertTrue(t.valid)
            var input = start-2000L
            var clock = start-2000L
            for (pos in start..t.durationUs+t.resumeUs+1000000L step 25000L) {
                val output = t.writtenUs(pos)
                val media = t.mediaUs(output)
                assertTrue(output > input && media > clock)
                input = output
                clock = media
            }
        }
    }

    @Test fun arbitrarySeekOnEitherRampMapsToTheAudiblePosition() {
        for ((a,b) in listOf(85.0 to 96.0,96.0 to 85.0)) {
            val start = 150_000_000L
            val t = FusionTimeline(start, start + (1920e6 / a).roundToLong() + 2_000_000,
                (960e6 / b).roundToLong(), (3840e6 / (a+b)).roundToLong(), a, b)
            for (seek in listOf(start-6_000_000, start, start+8_300_000, start+13_500_000)) {
                assertTrue(t.canEnter(seek))
                val e = t.Entry(seek)
                near(seek, e.position(seek), 2)
                near(e.bridgeStart, e.writeAt(e.sourceStart), 1)
                near(t.startUs+t.splitUs, e.writeAt(t.durationUs), 1)
                val end = t.startUs + t.lengthUs + e.shiftUs
                near(t.durationUs+t.resumeUs, e.position(end), 1)
                near(t.durationUs+t.resumeUs, end+e.saving, 1)
                var last = seek-3L
                for (us in seek..end step 9000L) {
                    val now = e.position(us)
                    assertTrue(now>last)
                    last = now
                }
            }
            assertFalse(t.canEnter(t.durationUs-1000))
        }
    }

    @Test fun unboundedTrailingSilenceOrInvalidPeriodsFailClosed() {
        assertFalse(FusionTimeline(152757000L,198492000L,10000000L,21215479L,85.0,96.0).valid)
        assertFalse(FusionTimeline(152757000L,178492000L,2000000L,21215479L,85.0,96.0).valid)
    }

    private fun near(expected: Long, actual: Long, tolerance: Int) =
        assertTrue("Expected $expected ± $tolerance, got $actual", kotlin.math.abs(expected-actual)<=tolerance.toLong())
}
