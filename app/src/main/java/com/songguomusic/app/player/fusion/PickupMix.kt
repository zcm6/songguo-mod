package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * A short release into the next pickup when the meters need not agree.
 * All samples stay at their recorded speed. Only demonstrated quiet padding
 * is removed. The last line and a strong opening attack never have to compete.
 */
internal object PickupMix {
    private const val RATE = TransitionEngine.RATE
    private const val HOP = RATE / 100
    private fun frames(sec: Double) = (RATE * sec).roundToInt()
    private fun smooth(x: Double): Double {
        val v = x.coerceIn(0.0, 1.0)
        return v * v * (3.0 - 2.0 * v)
    }

    // Stereo power, including the final partial block. Antiphase or one-sided
    // vocals must not be classed as silence by a mono downmix.
    private fun levels(x: FloatArray, offset: Int, count: Int): DoubleArray {
        return DoubleArray((count + HOP - 1) / HOP) { k ->
            if (k % 64 == 0) ensureFusionActive()
            val from = offset + k * HOP
            val to = min(offset + count, from + HOP)
            var sum = 0.0
            for (i in 2 * from until 2 * to) sum += x[i] * x[i]
            sum / (2 * (to - from))
        }
    }

    private fun reference(e: DoubleArray): Double {
        if (e.isEmpty() || e.any { !it.isFinite() }) return 0.0
        return e.sortedArray()[e.size * 85 / 100]
    }

    fun outro(a: FloatArray, tempo: Tempo): TransitionEngine.Outro? {
        if (a.size % 2 != 0 || a.size / 2 < 8 * RATE) return null
        val count = min(16 * RATE, a.size / 2)
        val offset = a.size / 2 - count
        val e = levels(a, offset, count)
        val ref = reference(e)
        if (ref < 4e-5) return null
        val last = e.indexOfLast { it >= max(1e-10, ref * .000004) }
        val content = e.indexOfLast { it >= ref * .001 }
        if (content < 200 || last - content !in 0..165) return null
        // Reject a stray noise or a hidden phrase after an apparently quiet gap.
        if ((content-199..content).count { e[it] >= ref * .015 } < 35) return null
        var gap = 0
        for (i in content..last) {
            gap = if (e[i] < ref * .000004) gap + 1 else 0
            if (gap >= 36) return null
        }
        // The original tail plays unattenuated through its final audible
        // block. Only a faint decay (below -30 dB) can overlap the pickup.
        val boundary = max(content + 5, last + 1 - 18)
        val cue = (offset + boundary * HOP).toDouble() / RATE
        val padding = (count - (last + 1) * HOP).toDouble() / RATE
        if (padding < .48 || a.size / (2.0 * RATE) - cue !in .42..8.9 || cue < 4.0) return null
        val bpm = tempo.bpm.takeIf { tempo.confidence >= .5 && it in 64.0..160.0 } ?: 0.0
        return TransitionEngine.Outro(bpm, cue, pickup = true)
    }

    fun plan(a: FloatArray, b: FloatArray, out: TransitionEngine.Outro, tempo: Tempo): Plan? {
        if (!out.pickup || b.size % 2 != 0 || b.size / 2 < 6 * RATE) return null
        val e = levels(b, 0, min(8 * RATE, b.size / 2))
        val ref = reference(e)
        if (ref < 4e-5) return null
        val first = e.indexOfFirst { it >= max(1e-10, ref * .000004) }
        if (first !in 0..150) return null
        val onset = e.indexOfFirst { it >= ref * .002 }
        if (onset !in first..first + 55) return null
        val led = (onset until onset + 28).sumOf { e[it] } / 28 / ref
        val body = (onset + 48 until onset + 195).sumOf { e[it] } / 147 / ref
        if (led !in .002..4.0 || body !in .06..4.0) return null
        val pulse = tempo.confidence >= .55 && tempo.bpm in 64.0..160.0
        val weak = led <= body * .25 && (onset until onset + 28).count { e[it] > ref * .002 } >= 9
        if (!weak && !pulse) return null
        if (!weak) {
            val period = 60 / tempo.bpm
            val phase = (onset * .01 - tempo.phaseSec) / period
            if (abs(phase - round(phase)) * period > .095) return null
        }
        // A single clock only defines the bridge length. No tempo is invented
        // when both windows have uncertain pulse.
        val bpm = if (pulse) tempo.bpm else out.bpm
        val plan = Plan(bpm, bpm, out.cue, true, first * HOP, pickup = true)
        return plan.takeIf { available(a,b,it) }
    }

    fun available(a: FloatArray, b: FloatArray, p: Plan): Boolean {
        if (!p.pickup || !p.smart || p.short || p.decay || p.bpmA !in 64.0..160.0 ||
            p.bpmA != p.bpmB || !p.cueSec.isFinite() || p.firstFrame !in 0..frames(1.5)) return false
        val side = frames(240.0 / p.bpmA)
        return p.cueSec in 4.0..a.size / (2.0 * RATE) &&
            a.size / (2.0 * RATE) - p.cueSec in .42..8.9 &&
            p.firstFrame + side + HOP < b.size / 2
    }

    fun render(a: FloatArray, b: FloatArray, p: Plan): FusionBridge {
        require(available(a,b,p))
        ensureFusionActive()
        val side = frames(240.0 / p.bpmA)
        val start = frames(p.cueSec) - side
        // Leave a little room on the incoming side of the timeline even
        // for recordings which start on the very first sample.
        val pickup = side - frames(.008)
        val entry = pickup - min(p.firstFrame, frames(.050))
        val resume = p.firstFrame + 2 * side - pickup
        val output = FloatArray(4 * side)
        a.copyInto(output, 0, start * 2, (start + entry) * 2)
        val energy = levels(b, p.firstFrame, side)
        val ref = reference(energy)
        val first = energy.take(30).average()
        val lift = if (first > 0) (.48 * sqrt(ref / first) - 1).coerceIn(0.0, .40) else 0.0
        val release = min(78, energy.indexOfFirst { it >= ref * .50 }.let { if (it < 0) 78 else it })
        for (i in entry until 2 * side) {
            if ((i and 8191) == 0) ensureFusionActive()
            val sec = (i - pickup).toDouble() / RATE
            val inGain = smooth((i - entry) / (RATE * .0015)) *
                (1 + lift * (1 - smooth((sec - release * .01 + .16) / .16)))
            val outGain = 1 - smooth((sec - .21) / .15)
            for (ch in 0..1) {
                val tail = if (outGain > 0) a[(start + i) * 2 + ch] * outGain else 0.0
                output[i * 2 + ch] = (tail + b[(p.firstFrame + i - pickup) * 2 + ch] * inGain).toFloat()
            }
        }
        PhraseMix.protectPeaks(output)
        return FusionBridge(output, start.toDouble() / RATE, resume.toDouble() / RATE,
            entry.toDouble() / RATE, p.bpmA, p.bpmA, splitBeat = 4)
    }
}
