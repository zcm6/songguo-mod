package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Source offsets are relative to the decoded windows. B[endSecB] follows the final sample. */
internal class AdaptiveBridge(
    val samples: FloatArray,
    val startSecA: Double,
    val endSecB: Double,
    val splitUs: Long,
)

/**
 * Original-speed route for pairs without a reliable phrase match. Slide the two real
 * edges against one another, then switch the bass, body and air at different times.
 * Neither a beat grid nor a silent gap is required. Never stretch or loop a syllable.
 */
internal object AdaptiveMix {
    private const val RATE = TransitionEngine.RATE
    private const val HOP = RATE / 100
    private const val HALF_PI = PI / 2.0
    private const val EPS = 1e-9
    private val bassCoeff = 1.0 - exp(-2.0 * PI * 165.0 / RATE)
    private val bodyCoeff = 1.0 - exp(-2.0 * PI * 2350.0 / RATE)

    private fun unit(x: Double) = x.coerceIn(0.0, 1.0)
    private fun ease(x: Double): Double {
        val u = unit(x)
        return u * u * (3.0 - 2.0 * u)
    }

    // 100 measurements per second. Keep stereo energy even for a phase-inverted
    // recording. Centre-weighted midrange is a masking risk, not a vocal stem.
    internal class Edge(val pcm: FloatArray) {
        val frames = pcm.size / 2
        val count = (frames + HOP - 1) / HOP
        val level = DoubleArray(count)
        val bass = DoubleArray(count)
        val body = DoubleArray(count)
        val air = DoubleArray(count)
        val lead = DoubleArray(count)
        val hit = DoubleArray(count)
        val accent = DoubleArray(count)
        var first = 0
        var end = count
        var ref = 0.0

        fun analyze(): Boolean {
            var lowL = 0.0
            var lowR = 0.0
            var topL = 0.0
            var topR = 0.0
            for (i in 0 until count) {
                if (i % 32 == 0) ensureFusionActive()
                val from = i * HOP
                val to = min(frames, from + HOP)
                var side = 0.0
                var lo = 0.0
                var mid = 0.0
                var hi = 0.0
                var power = 0.0
                for (j in from until to) {
                    val l = pcm[j * 2].toDouble()
                    val r = pcm[j * 2 + 1].toDouble()
                    lowL += bassCoeff * (l - lowL)
                    lowR += bassCoeff * (r - lowR)
                    topL += bodyCoeff * (l - topL)
                    topR += bodyCoeff * (r - topR)
                    val ml = topL - lowL
                    val mr = topR - lowR
                    lo += lowL * lowL + lowR * lowR
                    mid += ml * ml + mr * mr
                    side += (ml - mr) * (ml - mr)
                    hi += (l - topL) * (l - topL) + (r - topR) * (r - topR)
                    power += l * l + r * r
                }
                val n = 2.0 * (to - from)
                if (!power.isFinite()) return false
                level[i] = sqrt(power / n)
                bass[i] = sqrt(lo / n)
                body[i] = sqrt(mid / n)
                air[i] = sqrt(hi / n)
                lead[i] = unit(1.0 - .5 * side / (mid + EPS)) *
                    unit(1.7 * mid / (lo + mid + hi + EPS) - .25)
            }
            val sorted = level.copyOf().apply { sort() }
            ref = max(sorted[count * 85 / 100], sorted.last() * .10)
            val gate = max(.00003, ref * .014)
            first = level.indexOfFirst { it > gate }
            if (first < 0) return false
            end = level.indexOfLast { it > gate } + 1
            // Include a soft consonant or a reverb edge in the overlap.
            first = max(0, first - 3)
            end = min(count, end + 3)
            for (i in first until end) {
                fun rise(band: DoubleArray, floor: Double): Double {
                    val now = band[i]
                    val before = if (i == 0) 0.0 else
                        (band[i - 1] + band[max(0, i - 2)] + band[max(0, i - 3)]) / 3.0
                    return unit((now - before * 1.14) / (now + floor * ref + EPS))
                }
                val kick = rise(bass, .22)
                val attack = .40 * kick + .25 * rise(body, .16) + .58 * rise(air, .05)
                hit[i] = unit((attack - .11) * 1.55)
                accent[i] = .5 * hit[i] + .5 * kick
                lead[i] *= unit(level[i] / ref * 2.0) * (1.0 - .75 * hit[i])
            }
            return true
        }

        fun mean(values: DoubleArray, from: Int, to: Int): Double {
            var sum = 0.0
            for (i in from until to) sum += values[i]
            return sum / (to - from).coerceAtLeast(1)
        }

        fun strength(i: Int) = unit(level[i] / ref * 1.35)
    }

    private class PulseHint(val period: Int, val confidence: Double)

    // Use autocorrelation of local attacks only to choose a useful length. Actual
    // alignment below compares individual events, including pickups and offbeats.
    private fun pulse(edge: Edge, from: Int, to: Int): PulseHint {
        val x = edge.hit
        var norm = 0.0
        for (i in from until to) norm += x[i] * x[i]
        if (norm < .85) return PulseHint(0, 0.0)
        fun corr(lag: Int): Double {
            var sum = 0.0
            for (i in from + lag until to) sum += x[i] * x[i - lag]
            return sum / norm
        }
        var best = 0.0
        var period = 0
        for (lag in 33..88) {
            val score = corr(lag) + .55 * max(corr(lag * 2), max(corr(lag * 2 - 1), corr(lag * 2 + 1)))
            if (score > best) {
                period = lag
                best = score
            }
        }
        return PulseHint(period, unit((best - .20) / .78))
    }

    private class Plan(
        val overlap: Int, val pivot: Int, val conflict: Double, val brightness: Double,
        val locked: Double, val impact: Double,
    )

    private fun plan(a: Edge, b: Edge): Plan? {
        val audible = max(25, min(a.end - a.first, b.end - b.first))
        val maxLength = minOf(min(560, audible), a.end - 85, b.count - b.first - 85)
        if (maxLength < 25) return null
        val a0 = max(a.first, a.end - 760)
        val b1 = min(b.end, b.first + 760)
        val pa = pulse(a, a0, a.end)
        val pb = pulse(b, b.first, b1)
        val beat = (pa.period + pb.period) * .5
        val drums = min(pa.confidence, pb.confidence)
        val locked = drums * unit(1.0 - abs(pa.period - pb.period) / max(1.0, .11 * beat))
        val voiceA = a.mean(a.lead, max(a0, a.end - 120), a.end)
        val voiceB = b.mean(b.lead, b.first, min(b1, b.first + 120))
        val conflict = sqrt(voiceA * voiceB)
        val bodyShift = (voiceA - voiceB) * .16
        val brightA = a.mean(a.air, a0, a.end) / a.ref
        val brightB = b.mean(b.air, b.first, b1) / b.ref
        val brightness = ((brightB - brightA) * 3.2).coerceIn(-1.0, 1.0)
        val decay = 1.0 - unit(a.mean(a.level, max(a0, a.end - 75), a.end) / a.ref * 2.0)
        val loose = 245.0 + 110 * decay - 116 * drums
        val target = ((loose + locked * (beat * 6 - loose)) *
            (1.0 - .73 * conflict)).coerceIn(50.0, max(50.0, maxLength.toDouble()))

        var best = Double.NEGATIVE_INFINITY
        var chosen: Plan? = null
        for (n in 25..maxLength) {
            if (n % 32 == 0) ensureFusionActive()
            val start = a.end - n
            var match = 0.0
            var weights = 0.0
            var masking = 0.0
            var gap = 0.0
            var pivot = n / 2
            var pivotScore = Double.NEGATIVE_INFINITY
            var impact = 0.0
            for (k in 0 until n) {
                val x = start + k
                val y = b.first + k
                val u = k.toDouble() / n
                val span = 4 * u * (1 - u)
                val near = max(a.hit[x], .60 * max(a.hit[max(0, x - 1)], a.hit[min(a.count - 1, x + 1)]))
                match += near * b.hit[y]
                weights += near * near + b.hit[y] * b.hit[y]
                masking += span * a.lead[x] * b.lead[y]
                val sa = a.strength(x)
                val sb = b.strength(y)
                gap += span * (1.0 - max(sa, sb))
                if (u < .23 || u > .77) continue
                val accent = b.accent[y] * (.60 + .40 * a.accent[x])
                val location = u - .5 - bodyShift
                // Favour a strong incoming accent at a valley in the outgoing line.
                val score = .68 * accent + .25 * (sb - sa) - .42 * a.lead[x] * b.lead[y] -
                    4.8 * location * location
                if (score > pivotScore) {
                    pivotScore = score
                    pivot = k
                    impact = accent
                }
            }
            val distance = (n - target) / target
            val score = (1.35 + .95 * locked) * match / (weights + .75) + .35 * pivotScore -
                .87 * distance * distance - (1.1 * masking + 1.5 * gap) / n
            if (score > best) {
                best = score
                chosen = Plan(n, pivot, conflict, brightness, locked, impact)
            }
        }
        return chosen
    }

    // A narrow-band pickup can be in counterphase at exactly the best onset match.
    // In that case move the whole incoming clip a few ms, never just one channel.
    private fun phaseOffset(a: Edge, b: Edge, x: Int, y: Int, pivot: Int): Int {
        fun coherence(delta: Int): Double {
            var aa = 0.0
            var bb = 0.0
            var ab = 0.0
            for (k in pivot - 4 * HOP until pivot + 4 * HOP step 7) {
                val ai = (x + k + delta) * 2
                val bi = (y + k) * 2
                for (c in 0..1) {
                    val v = a.pcm[ai + c].toDouble()
                    val w = b.pcm[bi + c].toDouble()
                    aa += v * v
                    bb += w * w
                    ab += v * w
                }
            }
            return ab / sqrt(aa * bb + EPS)
        }
        var best = coherence(0)
        if (best >= -.3) return 0
        var shift = 0
        for (d in -288..288 step 12) {
            val score = min(.12, coherence(d)) - abs(d) * .00045
            if (score > best) {
                best = score
                shift = d
            }
        }
        return shift
    }

    // Complementary bands reconstruct the unfiltered input exactly at both ends.
    internal class Filter {
        private val low = DoubleArray(2)
        private val top = DoubleArray(2)
        fun sample(x: Float, ch: Int, bass: Double, body: Double, air: Double): Double {
            low[ch] += bassCoeff * (x - low[ch])
            top[ch] += bodyCoeff * (x - top[ch])
            return x * air + top[ch] * (body - air) + low[ch] * (bass - body)
        }
    }

    private class Gains {
        var low = 0.0
        var mid = 0.0
        var high = 0.0
        fun set(bass: Double, body: Double, air: Double, gain: Double) {
            low = bass * gain
            mid = body * gain
            high = air * gain
        }
    }

    private fun mix(a: Edge, b: Edge, p: Plan, out: FloatArray, lead: Int, x: Int, y: Int, length: Int) {
        val fa = Filter()
        val fb = Filter()
        val ga = Gains()
        val gb = Gains()
        val ta = Gains()
        val tb = Gains()
        val ratio = (a.ref / b.ref).pow(.25).coerceIn(.74, 1.35)
        val pivot = p.pivot * HOP.toDouble() / length
        val bassWidth = min(.48, (26.0 - 13 * p.locked - 8 * p.impact) / p.overlap)
        val bassCenter = pivot - .45 * p.impact * bassWidth
        val bodyWidth = .92 - .57 * p.conflict
        val airCenter = pivot - .13 + .1 * p.brightness
        fun envelope(frame: Int) {
            val u = frame.toDouble() / (length - 1)
            val k = min(p.overlap - 1, frame / HOP)
            val i = a.end - p.overlap + k
            val j = b.first + k
            val va = a.mean(a.level, max(0, i - 6), min(a.count, i + 7)) / a.ref
            val vb = b.mean(b.level, max(0, j - 6), min(b.count, j + 7)) / b.ref
            // A centre-heavy pickup can begin with a word rather than a beat.
            // Keep its body audible beneath the other line even on a short handoff.
            val holdA = .36 * a.mean(a.lead, max(0, i - 6), min(a.count, i + 7))
            val holdB = .36 * b.mean(b.lead, max(0, j - 6), min(b.count, j + 7))
            // Sweep through a decaying phrase earlier, wait for a quiet pickup.
            val balance = .15 * (unit(vb * 1.6) - unit(va * 1.6))
            val bass = ease((u - bassCenter) / bassWidth + .5) * HALF_PI
            val body = ease((u + balance - pivot) / bodyWidth + .5) * HALF_PI
            val air = ease((u + .5 * balance - airCenter) / 1.08 + .5) * HALF_PI
            val middle = 4 * u * (1 - u)
            val enter = ease(frame / (HOP * 2.0))
            val leave = ease((length - 1 - frame) / (HOP * 2.0))
            val gainA = 1 + (1 / ratio - 1) * middle
            val gainB = 1 + (ratio - 1) * middle
            ga.set(cos(bass) * leave, max(holdA, cos(body)) * leave, cos(air) * leave, gainA)
            gb.set(sin(bass) * enter, max(holdB, sin(body)) * enter, sin(air) * enter, gainB)
            // Even a very early accent or quiet tail must not step at the dry joins.
            if (enter < 1) {
                ga.low += (1 - ga.low) * (1 - enter)
                ga.mid += (1 - ga.mid) * (1 - enter)
                ga.high += (1 - ga.high) * (1 - enter)
            }
            if (leave < 1) {
                gb.low += (1 - gb.low) * (1 - leave)
                gb.mid += (1 - gb.mid) * (1 - leave)
                gb.high += (1 - gb.high) * (1 - leave)
            }
        }
        // Warm the crossover with the actual preceding samples. Interpolate gains
        // over 5 ms blocks instead of evaluating nonlinear curves at audio rate.
        for (f in x - min(x, 3 * HOP) until x) {
            for (c in 0..1) fa.sample(a.pcm[2 * f + c], c, 1.0, 1.0, 1.0)
        }
        var at = 0
        ta.set(1.0, 1.0, 1.0, 1.0)
        while (at < length - 1) {
            if (at % (HOP * 16) == 0) ensureFusionActive()
            val end = min(length - 1, at + HOP / 2)
            envelope(end)
            val step = 1.0 / (end - at)
            val al = (ga.low - ta.low) * step
            val am = (ga.mid - ta.mid) * step
            val ah = (ga.high - ta.high) * step
            val bl = (gb.low - tb.low) * step
            val bm = (gb.mid - tb.mid) * step
            val bh = (gb.high - tb.high) * step
            while (at < end) {
                for (c in 0..1) {
                    val first = fa.sample(a.pcm[2 * (x + at) + c], c, ta.low, ta.mid, ta.high)
                    val second = fb.sample(b.pcm[2 * (y + at) + c], c, tb.low, tb.mid, tb.high)
                    out[2 * (lead + at) + c] = (first + second).toFloat()
                }
                ta.low += al
                ta.mid += am
                ta.high += ah
                tb.low += bl
                tb.mid += bm
                tb.high += bh
                at++
            }
        }
    }

    private class Alignment(
        val tail: Edge, val head: Edge, val plan: Plan,
        val x: Int, val y: Int, val length: Int,
    )

    private fun align(a: FloatArray, b: FloatArray): Alignment? {
        ensureFusionActive()
        if (a.size % 2 != 0 || b.size % 2 != 0 || min(a.size, b.size) < RATE * 5) return null
        val tail = Edge(a)
        val head = Edge(b)
        if (!tail.analyze() || !head.analyze()) return null
        val p = plan(tail, head) ?: return null
        val endA = min(tail.frames, tail.end * HOP)
        val y = head.first * HOP
        val base = endA - p.overlap * HOP
        val pivot = p.pivot * HOP
        // The 80 ms coherence probe and its +/-6 ms adjustments must fit both
        // windows, even if their last hop is incomplete.
        if (base < HOP || pivot < 5 * HOP || p.overlap * HOP - pivot < 5 * HOP ||
            y + p.overlap * HOP > head.frames) return null
        val x = base + phaseOffset(tail, head, base, y, pivot)
        val length = endA - x
        if (x < HOP || length <= pivot || length > head.frames - y) return null
        return Alignment(tail, head, p, x, y, length)
    }

    /** Time saved by the same placement, including both silent edges. No PCM is rendered. */
    fun overlapMs(a: FloatArray, b: FloatArray): Long? {
        val aligned = align(a, b) ?: return null
        return (aligned.tail.frames - aligned.x + aligned.y) * 1000L / RATE
    }

    fun render(a: FloatArray, b: FloatArray): AdaptiveBridge? {
        val aligned = align(a, b) ?: return null
        val tail = aligned.tail
        val head = aligned.head
        val p = aligned.plan
        val x = aligned.x
        val y = aligned.y
        val length = aligned.length
        val pivot = p.pivot * HOP
        // Include dry handles for the sink's input/output clock mapping, especially
        // when either source contains seconds of digital silence. Keep the split
        // inside Media3's next-period read-ahead horizon, even after a late seek.
        val remainingA = tail.frames - x - pivot
        val lead = maxOf(55 * HOP, 125 * HOP - pivot, remainingA / 2 - pivot).coerceAtMost(x - HOP)
        val start = x - lead
        val split = max(lead + pivot, tail.frames - start - 865 * HOP)
        val rest = lead + length - split
        val follow = maxOf(62 * HOP, 125 * HOP - rest, (y + length - rest) / 2 - rest)
            .coerceAtMost(head.frames - y - length)
        val resume = y + length + follow
        val frames = lead + length + follow
        if (split < RATE || frames - split < RATE || resume <= frames - split) return null
        val samples = FloatArray(frames * 2)
        a.copyInto(samples, 0, start * 2, x * 2)
        // The final frame of the overlap is already dry B.
        b.copyInto(samples, (lead + length - 1) * 2, (y + length - 1) * 2, resume * 2)
        mix(tail, head, p, samples, lead, x, y, length)
        PhraseMix.protectPeaks(samples)
        return AdaptiveBridge(samples, start.toDouble() / RATE, resume.toDouble() / RATE,
            (split * 1_000_000L + RATE / 2) / RATE)
    }
}
