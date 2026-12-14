package com.songguomusic.app.player.fusion

import kotlin.math.*

internal fun ensureFusionActive() {
    if (Thread.currentThread().isInterrupted) throw InterruptedException()
}

/** All source times are relative to the two decoded PCM windows. */
internal data class Plan(
    val bpmA: Double,
    val bpmB: Double,
    val cueSec: Double,
    val smart: Boolean,
    val firstFrame: Int,
    val loopFrames: Int = 0,
    val correlation: Double = 0.0,
    val short: Boolean = false,
    val decay: Boolean = false,
    val pickup: Boolean = false,
)

/**
 * Detect a quieter two-bar outro and a sparse intro with two correlated cycles.
 * All inputs are interleaved 48 kHz stereo. An uncertain beat grid leaves the
 * same windows available for a native-speed transition.
 */
internal object TransitionEngine {
    const val RATE = 48_000
    private const val BEATS = 8
    private fun frame(sec: Double) = (RATE * sec).roundToInt()

    private fun power(x: FloatArray, start: Int, end: Int): Double {
        var sum = 0.0
        val l = max(0, start) * 2
        val r = min(end, x.size / 2) * 2
        for (i in l until r step 4) sum += x[i] * x[i] + x[i+1] * x[i+1]
        return 2 * sum / max(1, r-l)
    }

    // Threshold relative to this recording's own RMS over 10 ms windows.
    private fun audible(x: FloatArray, tail: Boolean): Int {
        val w = RATE / 100
        val limit = max(1e-8, power(x, 0, x.size / 2) * .00095)
        val count = x.size / 2 / w
        for (j in 0 until count) {
            val k = if (tail) count-j-1 else j
            if (power(x, w*k, w*(k+1)) > limit) return (if (tail) k+1 else k) * w
        }
        return if (tail) x.size / 2 else 0
    }

    private fun repeatScore(x: FloatArray, offset: Int, d: Int, stride: Int): Double {
        if (d <= 0 || offset < 0 || offset + 2*d > x.size/2) return -1.0
        var aa = 0.0
        var bb = 0.0
        var ab = 0.0
        var i = offset * 2
        // Allow a short pickup before the vocal at the end of the second cycle.
        val end = i + (d * 1.88).toInt()
        while (i < end) {
            val a = x[i] + x[i+1]
            val b = x[i+2*d] + x[i+2*d+1]
            aa += a*a
            bb += b*b
            ab += a*b
            i += stride*2
        }
        return ab / sqrt(max(1e-12, aa*bb))
    }

    private fun loopLength(x: FloatArray, offset: Int, tempo: Double): Pair<Int,Double> {
        val center = frame(60 * BEATS / tempo)
        var best = center
        var score = 0.0
        for (lag in center-1440..center+1440 step 8) {
            ensureFusionActive()
            val c = repeatScore(x, offset, lag, 96)
            if (c > score) {
                score = c
                best = lag
            }
        }
        val lo = best - 10
        score = 0.0
        for (lag in lo..lo+20) {
            val c = repeatScore(x, offset, lag, 6)
            if (c > score) {
                score = c
                best = lag
            }
        }
        return best to score
    }

    // Separate attacks by a rise over the preceding 24 ms of energy.
    private fun sparseIntro(x: FloatArray, start: Int, length: Int): Boolean {
        val step = RATE / 500
        val e = DoubleArray(length / step) { sqrt(power(x, start + it*step, start + (it+1)*step)) }
        var last = 0
        var count = 1
        val peak = e.maxOrNull() ?: return false
        for (i in 15 until e.size-8) {
            if (i*step - last < RATE/10) continue
            var prev = 0.0
            for (j in i-13 until i-1) prev += e[j]/12
            if (e[i] > max(.19*peak, prev*2.25) && e[i+1]+e[i+2] > .47*peak) {
                count++
                last = i*step
            }
        }
        return count in 5..22 && length-last >= frame(.08)
    }

    internal data class Outro(
        val bpm: Double, val cue: Double, val short: Boolean = false, val decay: Boolean = false,
        val pickup: Boolean = false, val confidence: Double = 0.0,
    )

    // Compare the energy of the rhythm section with the whole stereo signal.
    // No assumption that the mid channel is a vocal stem.
    internal fun bassFraction(x: FloatArray, start: Double, end: Double): Double {
        val lo = frame(start)
        val hi = min(x.size/2,frame(end))
        if (lo < 0 || hi <= lo) return 0.0
        var low = 0.0
        var full = 0.0
        for (ch in 0..1) {
            var z = 0.0
            for (i in lo until hi) {
                if ((i and 32767) == 0) ensureFusionActive()
                val v = x[i*2+ch].toDouble()
                z += .01945 * (v-z)
                full += v*v
                low += z*z
            }
        }
        return low / max(1e-8,full)
    }

    private fun shortOutro(a: FloatArray, ta: Tempo, audibleEnd: Double): Outro? {
        if (ta.confidence < .52) return null
        val period = 60.0 / ta.bpm
        val beat = ta.phaseSec + ceil((audibleEnd-ta.phaseSec-.025)/period) * period
        val entry = beat - 2*period
        if (beat - audibleEnd > period*.60 || a.size/(2.0*RATE)-beat !in .2..8.8 ||
            beat < 12*period+.20) return null
        val prior = power(a,frame(entry-6*period),frame(entry))
        val last = power(a,frame(entry),frame(audibleEnd))
        if (prior < 1e-5 || last / prior !in .04..1.25) return null
        val low = bassFraction(a,entry,beat)
        val before = bassFraction(a,entry-6*period,entry)
        // Let a drum-led pickup occupy the last two beats only when the
        // outgoing rhythm section has already given way to the last line.
        if (low > .21 || before < .22 || low > before*.62) return null
        return Outro(ta.bpm,beat,short = true)
    }

    // Complete the outgoing gate before opening the second stream. A rejected
    // tail must not cost a second range request, decode or tempo estimate.
    fun outro(a: FloatArray): Outro? {
        ensureFusionActive()
        require(a.size % 2 == 0)
        val ta = Pulse.estimate(a, true)
        if (ta.confidence < .40 || ta.bpm <= 0) return PickupMix.outro(a,ta)
        val end = audible(a, true)
        val pa = 60.0 / ta.bpm
        if (end < frame(pa*14)) return PickupMix.outro(a,ta)
        val aligned = longOutro(a,ta,end,pa) ?: shortOutro(a,ta,end.toDouble()/RATE)
            ?: DecayMix.outro(a,ta)
        return aligned?.copy(confidence = ta.confidence) ?: PickupMix.outro(a,ta)
    }

    private fun longOutro(a: FloatArray, ta: Tempo, end: Int, pa: Double): Outro? {
        val endGrid = ta.phaseSec + ((end.toDouble()/RATE - ta.phaseSec)/pa).roundToInt() * pa
        val cue = endGrid - BEATS * pa
        val c = frame(cue)
        if (cue < 24*pa+.15 || frame(endGrid+.06) > a.size/2 ||
            abs(endGrid-end.toDouble()/RATE) > pa*.32) return null
        val body = power(a, c-frame(4*pa), c-frame(.08))
        val ending = power(a, c+frame(.09), c+frame(7.8*pa))
        val drop = 10 * log10((body+1e-9) / (ending+1e-9))
        if (drop !in 4.2..24.0 || ending < 1e-7) return null
        // Reject a short break followed by a loud final phrase.
        for (i in 0 until BEATS) {
            val level = power(a, c+frame(i*pa+.09), c+frame((i+1)*pa))
            if (level > body*.75 || level < ending*.024) return null
        }
        if (a.size / (2.0 * RATE) - cue > 9.15) return null
        return Outro(ta.bpm, cue)
    }

    fun analyze(a: FloatArray, b: FloatArray, outro: Outro? = outro(a)): Plan {
        ensureFusionActive()
        require(a.size % 2 == 0 && b.size % 2 == 0)
        val reject = Plan(outro?.bpm ?: 0.0, 0.0, 0.0, false, 0)
        if (outro == null) return reject
        val tb = Pulse.estimate(b, false)
        if (outro.pickup) return PickupMix.plan(a,b,outro,tb) ?: reject
        val candidate = rhythmic(a,b,outro,tb,reject)
        if (candidate.smart) return candidate
        // A usable ending need not be followed by a matching intro. Reuse
        // both decoded windows and the measured pulse. Never extend a fade
        // into a vocal just because bar alignment failed.
        val direct = PickupMix.outro(a, Tempo(outro.bpm, outro.confidence, 0.0)) ?: return reject
        return PickupMix.plan(a,b,direct,tb) ?: reject
    }

    private fun rhythmic(
        a: FloatArray, b: FloatArray, outro: Outro, tb: Tempo, reject: Plan,
    ): Plan {
        if (tb.confidence < .40 || tb.bpm <= 0) return reject
        if (outro.decay) return DecayMix.plan(a,b,outro,tb) ?: reject
        val first = (audible(b, false) - frame(.014)).coerceAtLeast(0)
        if (outro.short) {
            if (tb.confidence < .50 || outro.bpm/tb.bpm !in .875..1.145) return reject
            val start = first.toDouble()/RATE
            val period = 60.0/tb.bpm
            val beat = tb.phaseSec + round((start-tb.phaseSec)/period)*period
            if (start > 1.25 || abs(start-beat) > .065 ||
                start+7*period > b.size/(2.0*RATE) ||
                bassFraction(b,start,start+.24*period) < .49 ||
                bassFraction(b,start,start+2*period) < .42) return reject
            return Plan(outro.bpm,tb.bpm,outro.cue,true,first,short = true)
        }
        if (outro.bpm / tb.bpm !in .85..1.12) return reject
        if (b.size/2-first < frame(17*60.0/tb.bpm)) return reject
        val (loop, similarity) = loopLength(b, first, tb.bpm)
        val p = Plan(outro.bpm, tb.bpm, outro.cue, true, first, loop, similarity)
        return if (PhraseMix.available(a,b,p) && sparseIntro(b,first,loop)) p else reject
    }
}
