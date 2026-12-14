package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * A shared, continuous beat clock for two different recordings. No repeated phrase
 * or preselected cue is required. Only the decoded tail and pickup are inspected.
 */
internal object GrooveMix {
    private const val RATE = TransitionEngine.RATE
    private fun frame(t: Double) = (t * RATE).roundToInt()
    private fun unit(t: Double) = t.coerceIn(0.0, 1.0)
    private fun ease(t: Double) = unit(t).let { it * it * (3.0 - 2.0 * it) }
    private fun hop(t: Double) = (t * 100).roundToInt()

    internal class Route(
        val first: Int, val resume: Int, val frames: Int, val enter: Int, val leave: Int,
        val split: Int, val clock: PhraseMix.Clock, val conflict: Double, val score: Double,
    )

    private fun grid(edge: AdaptiveMix.Edge, tail: Boolean): Groove? {
        val lo = edge.first / 100.0
        val hi = min(edge.end / 100.0, edge.frames.toDouble() / RATE)
        val range = min(27.0, hi - lo)
        if (range < 7.0) return null
        fun detect(n: Double) = if (tail) GrooveGrid.detect(edge.pcm, hi-n, hi)
            else GrooveGrid.detect(edge.pcm, lo, lo+n)
        val span = detect(range)
        if (span != null && span.confidence >= .55) return span
        val near = if (range >= 17) detect(14.0) else null
        val winner = if (near != null && (span == null || near.confidence > span.confidence)) near else span
        return winner?.takeIf { it.confidence >= .30 && it.matchedBeats >= 6 }
    }

    // Match the accent pattern as well as tempo. Moving a pickup by one beat
    // changes which kicks and backbeats meet, even with perfect BPM estimates.
    private fun accent(e: AdaptiveMix.Edge, sec: Double): Double {
        val i = hop(sec)
        var score = 0.0
        for (k in max(0,i-3)..min(e.count-1,i+5)) {
            score = max(score, e.accent[k] + .25 * min(1.0, e.bass[k] / e.ref))
        }
        return score
    }

    private fun place(a: AdaptiveMix.Edge, b: AdaptiveMix.Edge, x: Groove, y: Groove): Route? {
        val aEnd = min(a.end / 100.0, a.frames.toDouble() / RATE)
        val bStart = b.first / 100.0
        val trailing = a.frames.toDouble() / RATE - aEnd
        if (trailing > 7.3 || bStart > 6.0) return null
        val confidence = min(x.confidence, y.confidence)
        // A half-time snare and a double-time hi-hat may describe the same pulse.
        val (ta,tb) = listOf(x.bpm to y.bpm, x.bpm*2 to y.bpm, x.bpm to y.bpm*2,
            x.bpm*.5 to y.bpm, x.bpm to y.bpm*.5)
            .filter { (l,r) -> l in 60.0..170.0 && r in 60.0..170.0 }
            .minByOrNull { (l,r) -> abs(ln(l/r)) } ?: return null
        val change = max(ta/tb,tb/ta) - 1.0
        if (change > .245 || (change > .16 && confidence < .46)) return null
        val pa = 60 / ta
        val pb = 60 / tb
        val anchorB = y.anchorSec + ceil((bStart-y.anchorSec)/pb) * pb
        val lastA = x.anchorSec + round((aEnd-x.anchorSec)/pa)*pa
        val enterBeat = 3
        val maxSeconds = when {
            confidence < .40 -> 10.0
            confidence < .54 || max(x.jitterSec,y.jitterSec) > .018 -> 16.0
            else -> 28.5
        }
        var best: Route? = null
        // Enumerate real relative placements, not a fixed crossfade duration.
        for (span in 8..min(72, (maxSeconds / pa).roundToInt()+2)) {
            ensureFusionActive()
            val anchorA = lastA - span*pa
            val start = anchorA - enterBeat*pa
            if (start < .09 || start < a.first / 100.0) continue
            val endBeat = (aEnd-start)/pa
            val firstBeat = enterBeat - (anchorB-bStart)/pb
            val latest = (a.frames.toDouble()/RATE - 8.70 - start) / pa
            val base = firstBeat + (endBeat-firstBeat)*.57
            val split = max(ceil(latest).toInt(),(base/2).roundToInt()*2)
            // More outgoing silence can force a late Media3 handover. Leave
            // additional beats after the tail for the incoming decoder to catch up.
            val capacity = min(floor((b.frames.toDouble()/RATE - anchorB-.04) / pb).toInt() + enterBeat,
                floor(31.9*(ta+tb)/120).toInt())
            val total = min(capacity, max(ceil(endBeat).toInt()+3,
                ceil((split*3.75-enterBeat)/2.75).toInt()+1))
            if (total < endBeat+.45) continue
            val resume = anchorB + (total-enterBeat)*pb
            val clock = PhraseMix.Clock(ta,tb,total)
            val enter = clock.time(firstBeat)
            val leave = clock.time(endBeat)
            val overlap = leave-enter
            if (overlap !in 4.0..maxSeconds || clock.length > 31.95 || resume >= b.frames.toDouble()/RATE) continue
            if (split !in 1..88 || split >= endBeat-.45 ||
                clock.length-clock.time(split.toDouble()) < max(.95,resume/4.25)) continue
            var same = 0.0
            var norm = 0.0
            var conflict = 0.0
            var quiet = 0.0
            var support = 0.0
            for (k in 0 until span) {
                val at = anchorA + k*pa
                val bt = anchorB + k*pb
                val l = accent(a,at)
                val r = accent(b,bt)
                same += 2*l*r
                norm += l*l+r*r
                val ai = hop(at).coerceIn(0,a.count-1)
                val bi = hop(bt).coerceIn(0,b.count-1)
                conflict += a.lead[ai] * b.lead[bi]
                val va = a.strength(ai)
                val vb = b.strength(bi)
                quiet += 1-max(va,vb)
                support += min(va,vb)
            }
            conflict /= span
            val target = (maxSeconds * (1.0 - .22*conflict)).coerceAtLeast(6.0)
            val fit = same / (norm+.01)
            val entry = accent(a,anchorA) * accent(b,anchorB)
            val pivot = accent(b, anchorB+(split-enterBeat)*pb)
            val score = 1.1*fit + .24*entry + .15*pivot + .24*support/span -
                .7*quiet/span - .45*conflict - 3.75*((overlap-target)/target).pow(2) +
                .74*overlap/maxSeconds + (if (span%4==0) .15 else if (span%2==0) .07 else 0.0)
            if (best == null || score > best.score) {
                best = Route(frame(start),frame(resume),frame(clock.length),frame(enter),
                    frame(leave),split,clock,conflict,score)
            }
        }
        return best
    }

    fun render(a: FloatArray, b: FloatArray, offsetSec: Double, durationUs: Long, report: (String) -> Unit = {}): FusionOffer? {
        if (a.size % 2 != 0 || b.size % 2 != 0 || min(a.size,b.size) < 8*RATE*2) return null
        val tail = AdaptiveMix.Edge(a)
        val head = AdaptiveMix.Edge(b)
        if (!tail.analyze() || !head.analyze()) return null
        val x = grid(tail,true)
        val y = grid(head,false)
        fun label(g: Groove?) = g?.let { "${(it.bpm*10).roundToInt()}@${(it.confidence*100).roundToInt()}" } ?: "na"
        report("${label(x)}-${label(y)}")
        if (x == null || y == null) return null
        val p = place(tail,head,x,y) ?: return null
        val t = FusionTimeline(((offsetSec + p.first.toDouble()/RATE)*1e6).roundToLong(),durationUs,
            p.resume*1_000_000L/RATE,p.frames*1_000_000L/RATE,p.clock.a,p.clock.b,p.split)
        if (!t.valid) return null
        // Both ramps are anchored at the original PCM boundaries. Rendering the
        // incoming deck backwards preserves the sample immediately before resume.
        val out = BeatWarp.stretch(a,p.first,p.frames,p.clock.up)
        val inc = BeatWarp.stretch(b,p.resume,p.frames-p.enter,p.clock.down,backwards=true)
        val layers = blend(out,inc,p,tail.ref,head.ref)
        if (layers.dualMs < 1400) return null
        PhraseMix.protectPeaks(out)
        return FusionOffer(t,out,layers)
    }

    // The incoming rhythm enters before the bass swap. Keep the stereo bed wide
    // but give the centre of the mix to one lead at a time. Exchange the bass
    // once at a matched beat instead of summing the two kick fundamentals.
    private fun blend(a: FloatArray, b: FloatArray, p: Route, refA: Double, refB: Double): FusionLayers {
        val fa = AdaptiveMix.Filter()
        val fb = AdaptiveMix.Filter()
        val pivot = p.clock.time(p.split.toDouble())
        val beat = 120.0/(p.clock.a+p.clock.b)
        val ratio = (refA/refB).pow(.42).coerceIn(.58,1.85)
        val halfPi = PI*.5
        val period = RATE/200
        for (i in p.enter-3*period until p.enter) {
            fa.sample((a[i*2]+a[i*2+1])*.5f,0,1.0,1.0,1.0)
            fa.sample((a[i*2]-a[i*2+1])*.5f,1,1.0,1.0,1.0)
        }
        val gains = DoubleArray(8)
        val next = DoubleArray(8)
        fun envelope(i: Int, dst: DoubleArray) {
            val t = i.toDouble()/RATE
            val u = unit((i-p.enter).toDouble()/(p.leave-p.enter-1))
            val swap = ease((t-pivot)/(.87*beat)+.92)
            val body = ease((t-pivot)/(beat*(5.0-3.1*p.conflict))+.57)
            val start = ease((i-p.enter)/(RATE*.38))
            val stop = ease((p.leave-1-i)/(RATE*.48))
            val pad = 4*u*(1-u)
            val ga = 1 + (1/ratio-1)*pad
            val gb = 1 + (ratio-1)*pad
            // Let the sides, percussion and filtered accompaniment arrive over
            // two beats. The sustained middle remains behind the foreground line.
            val inBed = ease((t-p.enter.toDouble()/RATE)/(beat*2.1))
            val outBed = ease((p.leave.toDouble()/RATE-t)/(beat*2.1))
            val air = .25*inBed + .50*ease((u-.08)/.76) + .25*(1-outBed)
            val side = .22*inBed + .56*u + .22*(1-outBed)
            val bed = .28-.14*p.conflict
            val low = .915*swap + .045*inBed + .04*(1-outBed)
            dst[0] = cos(low*halfPi)*ga*stop
            dst[1] = ((1-bed)*cos(body*halfPi)+bed*outBed)*ga*stop
            dst[2] = cos(air*halfPi)*ga
            dst[3] = (.81*cos(side*halfPi)+.19*cos(body*halfPi))*ga*stop
            dst[4] = sin(low*halfPi)*gb*start
            dst[5] = ((1-bed)*sin(body*halfPi)+bed*inBed)*gb*start
            dst[6] = sin(air*halfPi)*gb
            dst[7] = (.81*sin(side*halfPi)+.19*sin(body*halfPi))*gb*start
        }
        var i = p.enter
        var powerA = 0.0
        var powerB = 0.0
        var blocks = 0
        var dual = 0
        envelope(i,gains)
        while (i < p.leave) {
            if (blocks == 0) ensureFusionActive()
            val end = min(i+period,p.leave)
            envelope(end,next)
            for (k in 0..7) next[k] = (next[k]-gains[k])/(end-i)
            while (i < end) {
                val at = 2*i
                val bt = 2*(i-p.enter)
                // Split into mid and side before filtering, independently for each deck.
                val am = fa.sample((a[at]+a[at+1])*.5f,0,gains[0],gains[1],gains[2])
                val ax = fa.sample((a[at]-a[at+1])*.5f,1,gains[0],gains[3],gains[2])
                val bm = fb.sample((b[bt]+b[bt+1])*.5f,0,gains[4],gains[5],gains[6])
                val bx = fb.sample((b[bt]-b[bt+1])*.5f,1,gains[4],gains[7],gains[6])
                a[at] = (am+ax+bm+bx).toFloat()
                a[at+1] = (am-ax+bm-bx).toFloat()
                powerA += am*am + ax*ax
                powerB += bm*bm + bx*bx
                for (k in 0..7) gains[k] += next[k]
                i++
            }
            // Count complete 50 ms blocks only. Each deck must be within 24 dB
            // of the other and within 32 dB of its own active reference level.
            if (++blocks == 10) {
                if (i < p.leave &&
                    min(powerA,powerB) >= max(powerA,powerB)*.003981 &&
                    powerA >= refA*refA*.000631*period*10 && powerB >= refB*refB*.000631*period*10) dual += 50
                powerA = 0.0
                powerB = 0.0
                blocks = 0
            }
        }
        b.copyInto(a,p.leave*2,(p.leave-p.enter)*2)
        return FusionLayers(p.enter*1000/RATE,(p.leave*1000+RATE-1)/RATE,dual)
    }
}
