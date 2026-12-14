package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * The first sample replaces A[startSecA]. The sample after the last one is
 * B[endSecB]. Both positions are relative to their decoded window origins.
 * overlapSec is the instant within the rendered buffer at which B fades in.
 */
internal class FusionBridge(
    val samples: FloatArray,
    val startSecA: Double,
    val endSecB: Double,
    val overlapSec: Double,
    val bpmA: Double,
    val bpmB: Double,
    val splitBeat: Int = 24,
)

/**
 * Eight bars of tempo alignment. During the last four bars the incoming
 * track takes over from the top of the spectrum down. No artist metadata,
 * source-specific timestamps, reference audio or time-domain resampling.
 */
internal object PhraseMix {
    private const val rate = TransitionEngine.RATE
    private fun frames(seconds: Double) = (seconds * rate).roundToInt()
    private fun smooth(value: Double): Double {
        val t = value.coerceIn(0.0,1.0)
        return t*t*(3.0-2.0*t)
    }

    fun available(a: FloatArray, b: FloatArray, p: Plan): Boolean {
        if (p.pickup) return PickupMix.available(a,b,p)
        if (p.decay) return DecayMix.available(a,b,p)
        if (!p.smart || p.bpmA !in 64.0..160.0 || p.bpmB !in 64.0..160.0 ||
            p.firstFrame < 0 ||
            p.cueSec !in 0.0..a.size / (2.0 * rate)) return false
        val period = 60.0 / p.bpmA
        if (p.short) return p.cueSec >= 12*period+.15 &&
            p.bpmA / p.bpmB in .875..1.145 &&
            p.firstFrame.toLong()+frames(7*60.0/p.bpmB) <= b.size/2
        if (p.correlation !in .74..1.001) return false
        val expected = frames(8 * 60.0 / p.bpmB)
        return p.loopFrames in expected-1450..expected+1450 &&
            p.bpmA / p.bpmB in .85..1.12 &&
            p.cueSec >= 24 * period + .15 &&
            frames(p.cueSec + 8 * period + .03) <= a.size / 2 &&
            p.firstFrame.toLong() + 2 * p.loopFrames + rate <= b.size / 2
    }

    internal class Clock(val a: Double, val b: Double, beats: Int = 32) {
        val length = 2 * beats * 60.0 / (a+b)
        private val slope = (b-a) / length
        fun time(beat: Double) = 120 * beat / (a + sqrt(a*a + 120*slope*beat))
        fun beats(time: Double) = time * (a + .5*slope*time) / 60
        val up = slope / (2*a*rate)
        val down = -slope / (2*b*rate)
    }

    fun render(a: FloatArray, b: FloatArray, p: Plan): FusionBridge {
        require(available(a, b, p))
        ensureFusionActive()
        if (p.pickup) return PickupMix.render(a,b,p)
        if (p.decay) return DecayMix.render(a,b,p)
        if (p.short) return shortBlend(a,b,p)
        val clock = Clock(p.bpmA, 8.0 * rate * 60 / p.loopFrames)
        val ramp = frames(p.cueSec - 24 * 60.0 / p.bpmA)
        val end = frames(clock.length)
        val entry = frames(clock.time(16.0))
        val bAnchor = p.firstFrame + 2 * p.loopFrames
        // Reuse the outgoing buffer for the result to keep down peak heap use.
        val out = BeatWarp.stretch(a, ramp, end, clock.up)
        val inc = BeatWarp.stretch(b, bAnchor, end-entry, clock.down, backwards = true)
        blend(out, inc, entry, end, clock)
        protectPeaks(out)
        return FusionBridge(
            samples = out,
            startSecA = ramp.toDouble() / rate,
            endSecB = bAnchor.toDouble() / rate,
            overlapSec = entry.toDouble() / rate,
            bpmA = clock.a,
            bpmB = clock.b,
        )
    }

    // A bass-light ending can keep its final syllable across the first two
    // incoming beats. Ease the incoming low band in first and hold the rest
    // of the pickup back until the previous line resolves.
    private fun shortBlend(a: FloatArray, b: FloatArray, p: Plan): FusionBridge {
        val clock = Clock(p.bpmA,p.bpmB,16)
        val start = frames(p.cueSec - 12*60.0/p.bpmA)
        val entry = frames(clock.time(10.0))
        val split = frames(clock.time(12.0))
        val end = frames(clock.length)
        val resume = p.firstFrame + frames(6*60.0/p.bpmB)
        val out = BeatWarp.stretch(a,start,split,clock.up).copyOf(end*2)
        val incoming = BeatWarp.stretch(b,resume,end-entry,clock.down,backwards = true)
        val bass = Split(false)
        bass.tune(240.0,1.36)
        for (i in entry until end) {
            if ((i and 8191) == 0) ensureFusionActive()
            val beat = clock.beats(i.toDouble()/rate)-10
            val keep = 1.0-smooth((beat-1.45)/.55)
            val gain = smooth(beat/.05) * (.74+.26*smooth((beat-.86)/1.14))
            val filter = .86*(1-smooth((beat-.70)/1.24))
            for (ch in 0..1) {
                val x = incoming[(i-entry)*2+ch]
                val y = x + filter*(bass.tick(x,ch)-x)
                out[i*2+ch] = (out[i*2+ch]*keep + y*gain).toFloat()
            }
        }
        protectPeaks(out)
        return FusionBridge(out,start.toDouble()/rate,resume.toDouble()/rate,
            entry.toDouble()/rate,p.bpmA,p.bpmB,splitBeat = 12)
    }

    // Linked stereo peak envelope, unity for all ordinary levels. Each 1 ms block
    // must stay below its own measured ceiling throughout interpolation. Look
    // ahead for peaks and release more slowly to avoid abrupt level changes.
    internal fun protectPeaks(x: FloatArray) {
        val block = rate / 1000
        val frames = x.size / 2
        val gain = FloatArray((frames + block - 1) / block) { 1f }
        for (i in 0 until frames) {
            if (i % 32768 == 0) ensureFusionActive()
            val peak = max(abs(x[2*i]), abs(x[2*i+1]))
            require(peak.isFinite())
            if (peak > 1f) {
                val k = i / block
                gain[k] = min(gain[k], .999f / peak)
            }
        }
        for (i in gain.size-2 downTo 0) gain[i] = min(gain[i], gain[i+1] + .055f)
        for (i in 1 until gain.size) gain[i] = min(gain[i], gain[i-1] + .009f)
        for (i in 0 until frames) {
            if (i % 32768 == 0) ensureFusionActive()
            val k = i / block
            val start = min(gain[k], gain[max(0,k-1)])
            val end = min(gain[k], gain[min(k+1,gain.lastIndex)])
            if (start == 1f && end == 1f) continue
            var level = start + (end-start) * ((i % block).toFloat() / block)
            // No gain step at the two joins. Respect sample headroom if an
            // input decoder overshot full scale at the boundary itself.
            val edge = min(i, frames-1-i)
            if (edge < block*4) {
                val peak = max(abs(x[2*i]), abs(x[2*i+1]))
                val ceiling = if (peak > 1f) .999f / peak else 1f
                level = min(ceiling, 1f + (level - 1f) * (edge.toFloat() / (block*4)))
            }
            x[2*i] *= level
            x[2*i+1] *= level
        }
    }

    // Topology-preserving state-variable filter. Smooth coefficient sweeps
    // without independent left/right timing or reinitialising the filter state.
    private class Split(val high: Boolean) {
        private val s1 = DoubleArray(2)
        private val s2 = DoubleArray(2)
        private var g = 0.0
        private var k = 0.0
        private var scale = 1.0
        fun tune(hz: Double, damping: Double) {
            g = tan(PI * hz.coerceIn(20.0, 20000.0) / rate)
            k = damping
            scale = 1.0 / (1.0 + g*(g+k))
        }
        fun tick(x: Float, ch: Int): Double {
            val v1 = (s1[ch] + g*(x-s2[ch])) * scale
            val v2 = s2[ch] + g*v1
            s1[ch] = 2*v1 - s1[ch]
            s2[ch] = 2*v2 - s2[ch]
            return if (high) x - k*v1 - v2 else v2
        }
    }

    /**
     * WSOLA edits can put two sharply coincident hits a few milliseconds
     * apart. Find the attack, not the loudest part of the sustained note.
     * Use the same displacement on both channels, restricted to that hit.
     */
    private fun alignPickup(a: FloatArray, b: FloatArray, start: Int, clock: Clock): FloatArray {
        val accents = FloatArray(b.size / 2)
        val step = rate / 1000
        fun attack(y: FloatArray, center: Int, sharp: Boolean): Int? {
            val amplitude = DoubleArray(84)
            val first = center - 42*step
            if (first < 4 || first + amplitude.size*step >= y.size/2) return null
            for (k in amplitude.indices) {
                var energy = 0.0
                val sample = 2*(first+k*step)
                for (i in sample until sample+2*step) {
                    val d = y[i] - (if (sharp) .98 else .88) * y[i-2]
                    energy += d*d
                }
                amplitude[k] = energy / (2*step)
            }
            var peak = -1
            var best = 0.0
            for (i in 18..66) {
                var previous = 0.0
                var next = 0.0
                for (j in 1..12) previous += amplitude[i-j] / 12.0
                for (j in 0..3) next += amplitude[i+j] / 4.0
                val rise = next / (previous + 1e-8)
                if (rise < (if (sharp) 1.75 else 4.0) || next < 2e-6) continue
                // Prefer the rising sample over any of the preceding quiet
                // bins which share its four-millisecond lookahead.
                val score = ln(rise) * sqrt(next + amplitude[i]) / (1 + abs(i-42)*.025)
                if (score > best) {
                    peak = i
                    best = score
                }
            }
            return if (peak < 0) null else (peak-42)*step
        }
        for (beat in 24..31) {
            val center = frames(clock.time(beat.toDouble()))
            val point = center-start
            val outgoing = attack(a,center,false) ?: continue
            val incoming = attack(b,point,true)
            val delta = if (incoming != null && abs(incoming-outgoing) in 2*step..15*step)
                incoming-outgoing else 0
            val at = point+outgoing
            for (n in -step*40 until step*144) {
                val j = at+n
                val ms = n.toDouble()/step
                accents[j] = (smooth((ms+12)/12)*(1-smooth((ms-20)/105))).toFloat()
            }
            if (delta == 0) continue
            val lo = at-step*40
            val hi = at+step*128
            val aligned = b.copyOfRange(2*(lo+delta), 2*(hi+delta))
            for (i in lo until hi) {
                val ms = (i-at).toDouble()/step
                val w = (smooth((ms+40)/26)*(1-smooth((ms-48)/80))).toFloat()
                for (ch in 0..1) {
                    val k = i*2+ch
                    b[k] += w*(aligned[(i-lo)*2+ch]-b[k])
                }
            }
        }
        return accents
    }

    private fun blend(a: FloatArray, b: FloatArray,
                      start: Int, end: Int, clock: Clock) {
        val accents = alignPickup(a,b,start,clock)
        val low = Split(false)
        val high = Split(true)
        // These bands shape the recorded mix, without assuming isolated
        // stems. The first keeps the end of the vocal phrase present.
        val vowel = Split(false).also { it.tune(1490.0,1.05) }
        val presence = Split(true).also { it.tune(855.0,1.04) }
        val body = Split(false).also { it.tune(228.0,1.27) }
        val tailHigh = Split(true).also { it.tune(135.0,1.22) }
        val treble = Split(true).also { it.tune(7750.0,1.15) }
        val tailLow = Split(false).also { it.tune(670.0,.84) }
        val sub = Split(true)
        val air = Split(true).also { it.tune(3780.0,.80) }
        val edge = Split(false).also { it.tune(5240.0,1.06) }
        var release = 0.0
        var support = 0.0
        var floor = 0.0
        var tailLevel = 0.0
        var foundation = 0.0
        var tailPower = 0.0
        var subWet = 0.0
        var lift = 0.0
        var color = 0.0
        var ending = 0.0
        var join = 1.0
        var wash = 0.0
        var airPower = 0.0
        var detail = 1.0
        // Four early reflections (17–56 ms). Store the dry signal only, no
        // feedback. An even ring length keeps both stereo channels separate.
        val taps = FloatArray(2*(rate/18))
        var pos = 0
        var aWet = 0.0
        var bWet = 0.0
        var aGain = 1.0
        var bGain = 0.0
        for (i in start until end) {
            val j = i-start
            if (j % 24 == 0) {
                ensureFusionActive()
                val beat = clock.beats(i.toDouble()/rate) - 16
                // Keep the last line present, then pull its top down as the
                // incoming transients appear. Bass changes hands last.
                val cutoffA = max(410.0,1460.0 * 2.0.pow((8-beat)*.22 - .6*smooth((beat-9)/3.8)))
                val tilt = 1.21*smooth((beat-7)/1.4)*(1-smooth((beat-9.8)/1.5))
                val cutoffB = 1870.0 * 2.0.pow((8-beat)*(.14+.16*smooth((beat-10)/6))+tilt)
                low.tune(cutoffA + 170*accents[j], 1.06-.08*accents[j])
                high.tune(cutoffB, 1.30)
                aWet = smooth(beat / 2.5)
                bWet = 1.0 - .068*smooth(beat/5) - .932*smooth((beat-14.8)/1.15)
                // Keep the outgoing bass underneath the incoming pluck for
                // the last bar, while the upper part leaves earlier.
                val turn = smooth((beat-8.07)/.72)
                // Sweep the cutoff instead of crossfading two out-of-phase
                // copies of the bass as the singer leaves.
                subWet = smooth((beat-7.0)/1.0)
                sub.tune(20.0 + 128*turn,1.27)
                floor = (1.0+.405*turn)*(1-smooth((beat-15.28)/.62))
                aGain = (1.0 - .54*turn)*(1-smooth((beat-13.2)/2.55))
                // Recover quiet low mids where the outro thins out. Both
                // channels share one envelope with a 2 ms attack, 22 ms release.
                val bed = (.072/sqrt(tailPower+.00008)).coerceIn(.19,1.41)
                foundation += (bed-foundation)*(if (bed<foundation) .22 else .022)
                tailLevel = smooth((beat-8)/.21)*(1-smooth((beat-11.15)/3.2))
                // Give the outgoing downbeat priority. Leave anticipatory
                // shaker notes in place instead of snapping them to the grid.
                val downbeat = .42*smooth((beat-7.74)/.22)*(1-smooth((beat-8.12)/.31))
                bGain = smooth((beat-1.3)/3.8) * (.66+.15*smooth((beat-8)/3)+.19*smooth((beat-14.4)/1.5)-downbeat)
                color = smooth((beat-7.5)/.52)*(1-smooth((beat-15.1)/.78))
                lift = .088*color
                release = color * (1-smooth((beat-10.7)/1.40))
                support = turn * (1-smooth((beat-14)/1.7))
                wash = .55*color*smooth((beat-8)/.5)
                // Linked stereo envelope lifts quiet brush detail between
                // attacks without boosting the loudest clicks equally.
                val target = (.047/sqrt(airPower + .000015)).coerceIn(.52, 1.41)
                ending = smooth((beat-11.6)/1.55)
                join = 1-.24*smooth((beat-14.45)/.90)*(1-smooth((beat-15.75)/.185))
                detail += (target-detail)*(if (target<detail) .21 else .027)
            }
            for (ch in 0..1) {
                val va = a[i*2+ch]
                val vb = b[j*2+ch]
                val thinned = (va + subWet*(sub.tick(va,ch)-va)).toFloat()
                val sa = thinned + aWet * (low.tick(thinned,ch)-thinned)
                val sb = vb + bWet * (high.tick(vb,ch)-vb)
                val accent = accents[j]
                val drum = aGain + .48*color*accent
                val midrange = vowel.tick(presence.tick(thinned,ch).toFloat(),ch)
                val hold = tailLow.tick(tailHigh.tick(thinned,ch).toFloat(),ch)
                tailPower += .0018*(hold*hold-tailPower)
                val carried = body.tick(thinned,ch)*max(0.0,floor-drum) +
                    hold*tailLevel*foundation*.83*(1-.57*accent)
                val texture = edge.tick(air.tick(vb,ch).toFloat(),ch)
                val reflections = .222*taps[(pos+taps.size-2*803)%taps.size] +
                    .173*taps[(pos+taps.size-2*1373)%taps.size] +
                    .156*taps[(pos+taps.size-2*1933)%taps.size] + .124*taps[pos]
                airPower += .0014*(texture*texture-airPower)
                val sheen = treble.tick(vb,ch)
                val dry = sb*(1-.085*color) + lift*texture*detail + .255*color*sheen
                taps[pos] = dry.toFloat()
                pos = (pos+1)%taps.size
                val pickup = (dry + wash*reflections)*join
                val outgoing = sa*drum + carried + (.12*release+.12*support)*midrange
                val incoming = pickup*bGain*(1-(.32-.33*ending)*accent*color)
                a[i*2+ch] = (outgoing + incoming).toFloat()
            }
        }
    }
}
