package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class AdaptiveMixTest {
    private val rate = 48_000

    private inline fun stereo(seconds: Int, anti: Boolean = false, value: (Int) -> Double): FloatArray {
        val signal = FloatArray(2 * rate * seconds)
        for (i in 0 until signal.size / 2) {
            val v = value(i).toFloat()
            signal[2 * i] = v
            signal[2 * i + 1] = if (anti) -v else v
        }
        return signal
    }

    private fun checkBridge(a: FloatArray, b: FloatArray): AdaptiveBridge {
        val r = requireNotNull(AdaptiveMix.render(a, b))
        val first = (rate * r.startSecA).roundToInt()
        val next = (rate * r.endSecB).roundToInt()
        val length = r.samples.size * 1_000_000L / (rate * 2)
        assertTrue(first > 0 && next <= b.size / 2)
        assertTrue(r.splitUs >= 1_000_000L && length - r.splitUs >= 1_000_000L)
        assertTrue((a.size / 2 - first) * 1_000_000L / rate - r.splitUs in 0..9_000_000L)
        assertTrue(next * 1_000_000L / rate > length - r.splitUs)
        assertTrue(r.samples.all { it in -1f..1f })
        for (i in 0 until 512) {
            assertEquals(a[2 * first + i], r.samples[i], 0f)
            assertEquals(b[2 * next - 1 - i], r.samples[r.samples.lastIndex - i], 0f)
        }
        return r
    }

    private fun saved(a: FloatArray, r: AdaptiveBridge) =
        a.size / (2.0 * rate) - r.startSecA + r.endSecB - r.samples.size / (2.0 * rate)

    @Test fun irregularPhrasesDropTheSilentEdgesWithoutMutingTheJoin() {
        val a = stereo(12) { i ->
            if (i >= 10 * rate) 0.0 else .41 * sin(i * .042 + 2 * sin(i * .0004))
        }
        val b = stereo(10) { i ->
            if (i < rate * 3 / 2) 0.0 else .34 * sin(i * .029 + sin(i * .00017))
        }
        val r = checkBridge(a, b)
        assertTrue(saved(a, r) > 3.5)
        assertEquals(saved(a, r) * 1000, requireNotNull(AdaptiveMix.overlapMs(a, b)).toDouble(), 1.0)
        // No sustained zero hole from the removed 2 s tail or 1.5 s lead.
        val block = rate / 10 * 2
        for (start in 0..r.samples.size - block step block) {
            var energy = 0.0
            for (i in start until start + block) energy += r.samples[i] * r.samples[i]
            assertTrue(energy / block > .0001)
        }
    }

    @Test fun longSilentPaddingAndPartialHopsRespectTheReadAheadHorizon() {
        val a = stereo(12) { i -> if (i < 3 * rate) .36 * sin(.045 * i) else 0.0 }
            .copyOf(24 * rate - 146)
        val b = stereo(10) { i -> if (i < 4 * rate) 0.0 else .4 * sin(.028 * i) }
            .copyOf(20 * rate - 2)
        val r = checkBridge(a, b)
        val estimate = requireNotNull(AdaptiveMix.overlapMs(a, b))
        assertTrue(estimate > 13_000)
        assertEquals(saved(a, r) * 1000, estimate.toDouble(), 1.0)
    }

    @Test fun alignedAttacksKeepTheirOriginalGridWithoutAResampler() {
        fun drums(seconds: Int, offsetMs: Int) = stereo(seconds) { i ->
            val k = i - offsetMs * 48
            val t = k % (rate / 2)
            val pulse = if (k >= 0 && t < 4800)
                .67 * sin(t * .010) * exp(-t / 1400.0) + .22 * sin(t * 1.67) * exp(-t / 210.0)
            else 0.0
            pulse + .019 * sin(i * .015)
        }
        val a = drums(12, 190)
        val b = drums(10, 70)
        val r = checkBridge(a, b)
        // The two dry endpoints determine B's original time zero in A's coordinates.
        val offset = r.startSecA + r.samples.size / (2.0 * rate) - r.endSecB
        val turns = (offset - .120) / .500
        assertEquals(round(turns), turns, .045)
    }

    @Test fun sustainedMidrangeGetsLessOverlapThanLowInstrumentalBeds() {
        fun overlap(hz: Double): Double {
            val x = stereo(8) { i -> .55 * sin(i * hz * 2 * PI / rate) }
            return saved(x, checkBridge(x, x))
        }
        assertTrue(overlap(60.0) > overlap(650.0) + .45)
    }

    @Test fun stereoDoesNotDisappearWhenChannelsCancelAndPeaksAreLinked() {
        val a = stereo(6, anti = true) { i -> .98 * sin(i * 2 * PI * 400 / rate) }
        val r = checkBridge(a, a)
        var maximum = 0f
        for (i in r.samples.indices step 2) {
            maximum = max(maximum, abs(r.samples[i]))
            assertEquals(-r.samples[i], r.samples[i + 1], .00001f)
        }
        assertTrue(maximum > .97f)
    }

    @Test fun silentInvalidOrInterruptedInputsDoNotProduceABridge() {
        val silence = FloatArray(rate * 6)
        assertNull(AdaptiveMix.render(silence, silence))
        val tiny = stereo(3) { i -> if (i < 240) .1 else 0.0 }
        assertNull(AdaptiveMix.overlapMs(tiny, silence))
        assertNull(AdaptiveMix.render(tiny, tiny))
        assertNull(AdaptiveMix.render(FloatArray(11), silence))
        val invalid = FloatArray(rate * 6) { .2f }
        invalid[rate] = Float.NaN
        assertNull(AdaptiveMix.render(invalid, invalid))
        Thread.currentThread().interrupt()
        try {
            AdaptiveMix.render(silence, silence)
            fail("interruption must propagate")
        } catch (_: InterruptedException) {
            // Expected from ensureFusionActive().
        } finally {
            Thread.interrupted()
        }
    }
}
