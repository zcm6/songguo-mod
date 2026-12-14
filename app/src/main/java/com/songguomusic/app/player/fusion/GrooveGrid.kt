package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Times are relative to PCM frame zero. The anchor is a supported beat, not a bar number. */
internal data class Groove(
    val bpm: Double,
    val anchorSec: Double,
    val confidence: Double,
    val matchedBeats: Int,
    val jitterSec: Double,
)

/** A bounded, off-thread beat estimate for a section of 48 kHz interleaved stereo. */
internal object GrooveGrid {
    private const val RATE = TransitionEngine.RATE
    private const val FPS = 200
    private const val HOP = RATE / FPS
    private const val MIN_PERIOD = FPS * 60.0 / 170.0
    private const val MAX_PERIOD = FPS * 60.0 / 60.0
    private const val RADIUS = 7 // 35 ms tolerance for differences between two attacks
    private val low = 1.0 - exp(-2.0 * PI * 155.0 / RATE)
    private val high = 1.0 - exp(-2.0 * PI * 2400.0 / RATE)

    fun detect(pcm: FloatArray, fromSec: Double, toSec: Double): Groove? {
        ensureFusionActive()
        if (pcm.size % 2 != 0 || !fromSec.isFinite() || !toSec.isFinite()) return null
        val duration = pcm.size / (2.0 * RATE)
        val start = (fromSec.coerceIn(0.0, duration) * RATE).roundToInt()
        val end = (toSec.coerceIn(0.0, duration) * RATE).roundToInt()
        if (end - start !in 6 * RATE..30 * RATE) return null
        val n = (end - start) / HOP
        // Prefix sums of stereo power. Mixing to mono first would lose side-panned
        // or phase-inverted percussion. No PCM slice, FFT or per-sample allocation.
        val bass = DoubleArray(n + 1)
        val body = DoubleArray(n + 1)
        val air = DoubleArray(n + 1)
        var l0 = 0.0
        var r0 = 0.0
        var l1 = 0.0
        var r1 = 0.0
        var l2 = 0.0
        var r2 = 0.0
        var l3 = 0.0
        var r3 = 0.0
        var p = 2 * start
        for (i in 0 until n) {
            if (i % 64 == 0) ensureFusionActive()
            var a = 0.0
            var b = 0.0
            var c = 0.0
            repeat(HOP) {
                val l = pcm[p++].toDouble()
                val r = pcm[p++].toDouble()
                l0 += low * (l - l0)
                r0 += low * (r - r0)
                l1 += high * (l - l1)
                r1 += high * (r - r1)
                // Additional high-pass stages keep sustained instruments out of
                // the quiet percussion detector without raising the bass floor.
                val hl = l - l1
                val hr = r - r1
                l2 += high * (hl - l2)
                r2 += high * (hr - r2)
                val tl = hl - l2
                val tr = hr - r2
                l3 += high * (tl - l3)
                r3 += high * (tr - r3)
                a += l0 * l0 + r0 * r0
                b += (l1 - l0) * (l1 - l0) + (r1 - r0) * (r1 - r0)
                c += (tl - l3) * (tl - l3) + (tr - r3) * (tr - r3)
            }
            bass[i + 1] = bass[i] + a
            body[i + 1] = body[i] + b
            air[i + 1] = air[i] + c
        }
        val power = (bass[n] + body[n] + air[n]) / n
        if (!power.isFinite() || power < 2.0 * HOP * 1e-10) return null
        val flux = DoubleArray(n)
        // Longer bass windows avoid following the carrier itself. Log-like relative
        // gain lets a fading kick or a quiet hi-hat coexist with a loud sustained bed.
        addAttacks(bass, flux, power, 6, .56)
        addAttacks(body, flux, power, 3, .31)
        addAttacks(air, flux, power, 2, .46)
        val peaks = IntArray(n / 7 + 1)
        var count = 0
        var sum = 0.0
        var squares = 0.0
        for (i in 6 until n - 6) {
            val w = flux[i]
            if (w < .070) continue
            var peak = true
            for (j in 1..6) if (flux[i - j] > w || flux[i + j] >= w) {
                peak = false
                break
            }
            if (!peak) continue
            peaks[count++] = i
            sum += w
            squares += w * w
        }
        if (count < 5) return null
        // At the start of a clip, an attack at frame zero lacks a preceding
        // window. It may break a phase tie, but never counts as a detected hit.
        val leadingAccent = start == 0 && bass[2] + body[2] + air[2] > 2.2 * power
        return estimate(peaks, count, flux, sum, squares, start.toDouble() / RATE, leadingAccent)
    }

    private fun addAttacks(energy: DoubleArray, flux: DoubleArray, power: Double, width: Int, weight: Double) {
        val n = flux.size
        val mean = energy[n] / n
        if (mean < power * 1e-7) return
        // Reject stationary energy before normalization magnifies window ripple.
        val blocks = n / 20
        var variance = 0.0
        for (i in 0 until blocks) {
            val v = (energy[i * 20 + 20] - energy[i * 20]) / 20.0 - mean
            variance += v * v
        }
        val minimumVariance = if (width == 2) .0009 else .008
        if (variance < blocks * mean * mean * minimumVariance) return
        val floor = sqrt(width.toDouble()) * (.11 * sqrt(mean) + .001 * sqrt(power))
        for (i in width..n - width) {
            val now = sqrt(energy[i + width] - energy[i])
            val prior = sqrt(energy[i] - energy[i - width])
            val attack = (now - 1.14 * prior) / (now + floor)
            if (attack > 0.0) flux[i] += weight * attack
        }
    }

    private fun estimate(peaks: IntArray, count: Int, flux: DoubleArray, sum: Double,
                         squares: Double, originSec: Double, leadingAccent: Boolean): Groove? {
        val n = flux.size
        // Sparse onset autocorrelation. Pair distances remain valid across a missing
        // beat, an instrumental break or a few extra subdivisions.
        val distances = DoubleArray(8 * MAX_PERIOD.toInt() + RADIUS + 2)
        for (i in 0 until count) {
            if (i % 32 == 0) ensureFusionActive()
            for (j in i + 1 until count) {
                val d = peaks[j] - peaks[i]
                if (d >= distances.size) break
                distances[d] += flux[peaks[i]] * flux[peaks[j]]
            }
        }
        val chance = RADIUS * sum * sum / (n * squares)
        val corr = DoubleArray(distances.size)
        for (d in MIN_PERIOD.toInt()..min(n - 1, distances.lastIndex - RADIUS)) {
            var raw = 0.0
            for (k in 1 - RADIUS until RADIUS) raw += distances[d + k] * (RADIUS - abs(k))
            val overlap = 1.0 - d.toDouble() / n
            corr[d] = (raw / (RADIUS * squares) - chance * overlap) / max(.5, overlap)
        }
        fun at(d: Double): Double {
            val i = d.toInt()
            return corr[i] + (d - i) * (corr[i + 1] - corr[i])
        }
        // A second and fourth beat often carry different accents from the first.
        // Keep several local maxima so a regular offbeat cannot win on pairs alone.
        val scores = DoubleArray(((MAX_PERIOD - MIN_PERIOD) * 5).toInt() + 1)
        for (i in scores.indices) {
            val t = MAX_PERIOD - i * .2
            val ac = 1.2 * at(t) + at(2*t) + .6 * at(3*t) + .95 * at(4*t) + .4 * at(6*t) + .45 * at(8*t)
            scores[i] = ac / 4.6 * (1.0 - .22 * abs(ln(60.0 * FPS / (108.0 * t))))
        }
        var best: Groove? = null
        var bestRank = 0.0
        repeat(6) {
            ensureFusionActive()
            var index = 0
            for (i in scores.indices) if (scores[i] > scores[index]) index = i
            val score = scores[index]
            if (score < .055) return best
            val period = MAX_PERIOD - index * .2
            val candidate = fit(peaks, count, flux, sum, period, score, originSec, leadingAccent)
            // Subdivisions may explain more hits while losing the recurring accents.
            val rank = .6 * score + .4 * (candidate?.confidence ?: 0.0)
            if (candidate != null && rank > bestRank) {
                best = candidate
                bestRank = rank
            }
            val radius = (period * .025 * 5).roundToInt()
            scores.fill(0.0, max(0, index - radius), min(scores.size, index + radius + 1))
        }
        return best
    }

    private fun fit(peaks: IntArray, count: Int, flux: DoubleArray, sum: Double,
                    estimate: Double, correlation: Double, originSec: Double, leadingAccent: Boolean): Groove? {
        val bins = estimate.roundToInt()
        val histogram = DoubleArray(bins)
        for (i in 0 until count) {
            val time = peaks[i]
            val bin = (time / estimate * bins).roundToInt() % bins
            for (d in 1 - RADIUS until RADIUS) {
                histogram[(bin + d + bins) % bins] += flux[time] * (RADIUS - abs(d))
            }
        }
        val peak = histogram.indices.maxBy { histogram[it] }
        var period = estimate
        var phase = if (leadingAccent && histogram[0] >= .88 * histogram[peak]) 0.0 else peak * period / bins
        // Centre beat numbers around the middle to decouple phase and tempo.
        phase += round((flux.size * .5 - phase) / period) * period
        repeat(3) { pass ->
            var w = 0.0
            var x = 0.0
            var y = 0.0
            var xx = 0.0
            var xy = 0.0
            var yy = 0.0
            var first = Int.MAX_VALUE
            var last = Int.MIN_VALUE
            var hits = 0
            var anchor = 0.0
            var strength = 0.0
            val tolerance = if (pass == 0) 8.0 else 6.0
            for (i in 0 until count) {
                val time = peaks[i]
                val beat = ((time - phase) / period).roundToInt()
                val residual = time - phase - beat * period
                if (abs(residual) > tolerance) continue
                val weight = flux[time] * (1.0 - .65 * residual * residual / (tolerance * tolerance))
                if (last != beat) hits++
                first = min(first, beat)
                last = beat
                w += weight
                x += weight * beat
                y += weight * residual
                xx += weight * beat * beat
                xy += weight * beat * residual
                yy += weight * residual * residual
                val support = weight / (1.0 + abs(residual) * .4 + abs(beat) * .12)
                if (support > strength) {
                    strength = support
                    anchor = time.toDouble()
                }
            }
            if (hits < 5 || (last - first) * period < flux.size * .35) return null
            if (pass == 2) {
                val jitter = sqrt(yy / w)
                val coverage = min(1.0, hits * period / flux.size)
                val share = w / sum
                val precision = (1.0 - jitter / 5.0).coerceIn(0.0, 1.0)
                val confidence = (.38 * correlation + .30 * coverage + .20 * share + .12 * precision)
                    .coerceIn(0.0, 1.0)
                if (confidence < .31 || coverage < .26) return null
                return Groove(60.0 * FPS / period, originSec + anchor / FPS, confidence, hits, jitter / FPS)
            }
            val slope = (w * xy - x * y) / (w * xx - x * x)
            phase += (y - slope * x) / w
            period = (period + slope).coerceIn(MIN_PERIOD, MAX_PERIOD)
        }
        return null
    }
}
