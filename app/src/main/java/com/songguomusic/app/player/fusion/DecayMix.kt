package com.songguomusic.app.player.fusion

import kotlin.math.*

/** A beat-aligned stop with a long decay, facing a quiet four-bar pickup.
 * The two recordings must already share a tempo. No stretching or looping. */
internal object DecayMix {
    private const val RATE = TransitionEngine.RATE
    private fun frame(seconds: Double) = (seconds * RATE).roundToInt()
    private fun smooth(x: Double): Double {
        val v = x.coerceIn(0.0, 1.0)
        return v * v * (3.0 - 2.0 * v)
    }

    private fun power(x: FloatArray, from: Double, to: Double): Double {
        ensureFusionActive()
        val lo = frame(from).coerceAtLeast(0)
        val hi = min(frame(to), x.size / 2)
        if (hi <= lo) return 0.0
        var sum = 0.0
        for (i in lo until hi step 2) {
            val j = 2 * i
            sum += x[j] * x[j] + x[j + 1] * x[j + 1]
        }
        return sum / (hi - lo)
    }

    fun outro(a: FloatArray, tempo: Tempo): TransitionEngine.Outro? {
        if (tempo.confidence < .75 || tempo.bpm !in 64.0..160.0) return null
        val period = 60.0 / tempo.bpm
        val end = a.size / (2.0 * RATE)
        val minTail = max(5.5, 8 * period + .08)
        // Only test legal boundaries, avoiding a scan for arbitrary energy dips.
        val first = ceil((end - 9.1 - tempo.phaseSec) / period).toInt()
        val last = floor((end - minTail - tempo.phaseSec) / period).toInt()
        for (n in first..last) {
            val cue = tempo.phaseSec + n * period
            if (cue < 16 * period + .15) continue
            val body = power(a, cue - 6 * period, cue - .07)
            if (body < .0001 || power(a, cue - .36, cue - .045) < body * .18) continue
            val early = power(a, cue + .12, cue + .55) / body
            val mid = power(a, cue + .8, cue + 1.45) / body
            val late = power(a, cue + 2.6, cue + 3.5) / body
            if (early !in 0.001..0.20 || mid !in 0.00002..0.055 || mid > early * .78 ||
                late !in 1e-7..0.006 || late > mid * .42) continue
            // Reject silence, a new line, a drum fill or a late hidden ending.
            if (power(a, cue + 4.5, end) > body * .00065) continue
            val windows = ceil((end - cue - .55) / .16).toInt()
            if ((0 until windows).any {
                    val t = .55 + .16 * it
                    power(a, cue + t, cue + t + .16) > body * (if (t < 1.6) .15 else .035)
                }) continue
            if (TransitionEngine.bassFraction(a, cue - 6 * period, cue - .06) < .10) continue
            return TransitionEngine.Outro(tempo.bpm, cue, decay = true)
        }
        return null
    }

    fun plan(a: FloatArray, b: FloatArray, out: TransitionEngine.Outro, tempo: Tempo): Plan? {
        if (!out.decay || tempo.confidence < .75 || tempo.bpm != out.bpm) return null
        val period = 60.0 / out.bpm
        val pickup = tempo.phaseSec
        val drop = pickup + 16 * period
        if (drop + 2 * period > b.size / (2.0 * RATE)) return null
        val body = power(a, out.cue - 6 * period, out.cue - .07)
        val intro = power(b, pickup + 2 * period, drop - .15)
        val strong = power(b, drop + .06, drop + 2 * period)
        if (body < .0001 || intro / body !in 0.004..0.20 || strong / intro !in 5.0..100.0 ||
            strong / body !in .15..4.0) return null
        if (TransitionEngine.bassFraction(b, pickup + 2 * period, drop - .12) > .32) return null
        // The quiet pickup must start on the detected grid and actually build
        // at beat 16. A cold vocal or a silent lead-in cannot pass as a pickup.
        if (power(b, 0.0, pickup - .085) > intro * .01 ||
            power(b, pickup - .055, pickup + .16) < intro * .0005 ||
            power(b, drop - .45, drop - .085) > intro * 3.0 ||
            power(b, drop + .02, drop + .23) < intro * 3.0) return null
        for (beat in 2 until 16 step 2) {
            val level = power(b, pickup + beat * period, pickup + (beat + 2) * period - .08)
            if (level / intro !in .08..3.2) return null
        }
        val p = Plan(out.bpm, tempo.bpm, out.cue, true, frame(pickup), decay = true)
        return p.takeIf { available(a, b, it) }
    }

    fun available(a: FloatArray, b: FloatArray, p: Plan): Boolean {
        if (!p.decay || !p.smart || p.short || p.bpmA != p.bpmB || p.bpmA !in 64.0..160.0 ||
            !p.cueSec.isFinite() || p.firstFrame < 0) return false
        val period = 60.0 / p.bpmA
        val tail = a.size / (2.0 * RATE) - p.cueSec
        return p.cueSec >= 16 * period + .15 && tail in (8 * period + .05)..9.1 &&
            p.firstFrame <= frame(period) && p.firstFrame + frame(18 * period) <= b.size / 2
    }

    fun render(a: FloatArray, b: FloatArray, p: Plan): FusionBridge {
        require(available(a,b,p))
        ensureFusionActive()
        val period = 60.0 / p.bpmA
        val start = frame(p.cueSec - 16 * period)
        val length = frame(24 * period)
        val entry = length - frame(16 * period)
        val resume = p.firstFrame + length - entry
        val output = a.copyOfRange(start * 2, (start + length) * 2)
        val body = power(a, p.cueSec - 6 * period, p.cueSec - .07)
        val intro = power(b, (p.firstFrame + frame(2 * period)).toDouble() / RATE,
            resume.toDouble() / RATE - .15)
        val lift = (.52 * sqrt(body / max(1e-10, intro))).coerceIn(1.25, 2.6)
        val low = DoubleArray(2)
        val second = DoubleArray(2)
        val incoming = DoubleArray(2)
        // Introduce the bright part of the pickup first. The quiet guitar
        // body comes forward as the last phrase loses its top end.
        val pickupFilter = 1.0 - exp(-2*PI*1050.0/RATE)
        val tailFilter = 1.0 - exp(-2*PI*1750.0/RATE)
        for (i in entry until length) {
            if (i % 8192 == 0) ensureFusionActive()
            val beat = (i - entry) / (period * RATE)
            // Preserve the last syllable and let the recorded tail continue
            // under the pickup. Both gain envelopes settle before the downbeat.
            val carry = (1 - .16 * smooth((beat - 4) / 4)) * (1 - smooth((beat - 9) / 6.5))
            val tone = .90 * smooth((beat - 3.7) / 4.7)
            val highPass = .62 * (1 - smooth((beat - 4.6) / 5.0))
            val gain = smooth(beat / 2.25) * (1 + (lift - 1) *
                smooth((beat - 4.5) / 3.6) * (1 - smooth((beat - 11.6) / 4.1)))
            for (ch in 0..1) {
                val pos = i * 2 + ch
                val sample = output[pos]
                low[ch] += tailFilter * (sample - low[ch])
                second[ch] += tailFilter * (low[ch] - second[ch])
                val introSample = b[2 * (p.firstFrame + i - entry) + ch]
                incoming[ch] += pickupFilter * (introSample - incoming[ch])
                output[pos] = ((sample + tone * (second[ch] - sample)) * carry +
                    (introSample - highPass * incoming[ch]) * gain).toFloat()
            }
        }
        PhraseMix.protectPeaks(output)
        return FusionBridge(output, start.toDouble() / RATE, resume.toDouble() / RATE,
            entry.toDouble() / RATE, p.bpmA, p.bpmB, splitBeat = 16)
    }
}
