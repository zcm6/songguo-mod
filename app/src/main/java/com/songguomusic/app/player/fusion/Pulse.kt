package com.songguomusic.app.player.fusion

import kotlin.math.*

/** Phase is relative to frame zero of the supplied clip, not necessarily a bar boundary. */
internal data class Tempo(val bpm: Double, val confidence: Double, val phaseSec: Double)

/** Lightweight onset periodicity estimator for off-thread analysis of 48 kHz interleaved stereo. */
internal object Pulse {
    private const val HOP = 120
    private const val FPS = 400.0
    private val unknown = Tempo(0.0, 0.0, 0.0)

    fun estimate(pcm: FloatArray, tail: Boolean): Tempo {
        val n = pcm.size / (2 * HOP)
        if (n < 6 * FPS) return unknown
        val bands = Array(3) { DoubleArray(n) }
        var low = 0.0
        var mid = 0.0
        var p = 0
        for (i in 0 until n) {
            if (i % 512 == 0) ensureFusionActive()
            var el = 0.0
            var em = 0.0
            var eh = 0.0
            repeat(HOP) {
                val x = (pcm[p++] + pcm[p++]) * .5
                low += .016 * (x - low)
                mid += .23 * (x - mid)
                el += low * low
                em += (mid - low) * (mid - low)
                eh += (x - mid) * (x - mid)
            }
            bands[0][i] = el / HOP
            bands[1][i] = em / HOP
            bands[2][i] = eh / HOP
        }
        if (bands.sumOf { it.average() } < 1e-9) return unknown
        // A sustained sine can create a regular windowing ripple. Reject stationary
        // tones and noise before band normalization can amplify that ripple.
        if (bands.none { hasDynamicRange(it) }) return unknown
        for (b in bands) novelty(b)
        val flux = DoubleArray(n) { .65 * bands[0][it] + .70 * bands[1][it] + 1.5 * bands[2][it] }
        // Correlate at half resolution. Long lags separate the pulse from repeated subdivisions.
        val seq = DoubleArray(n / 2) { flux[2 * it] }
        val mean = seq.average()
        for (i in seq.indices) seq[i] -= mean
        val norm = seq.sumOf { it * it }
        if (!norm.isFinite() || norm < 1e-4) return unknown
        val corr = DoubleArray(min(seq.size, 3002))
        for (lag in 1 until corr.size) {
            if (lag % 32 == 0) ensureFusionActive()
            var c = 0.0
            for (i in lag until seq.size) c += seq[i] * seq[i - lag]
            corr[lag] = c / norm
        }
        fun ac(delay: Double): Double {
            val i = delay.toInt()
            if (i + 1 >= corr.size) return 0.0
            return corr[i] + (corr[i + 1] - corr[i]) * (delay - i)
        }
        // Prefer a moderate tactus; the same grid at double speed is often ambiguous.
        var bestScore = 0.0
        var bestPeriod = 0.0
        for (k in 3000..7500) {
            val d = k * .025 // 64–160 bpm
            val prior = ln(12000.0 / (108.0 * d)) / .75
            val score = (.8 * ac(d) + 1.1 * ac(2*d) + .3 * ac(3*d) + ac(4*d) +
                .25 * ac(6*d) + .7 * ac(8*d) + .25 * ac(12*d) + .5 * ac(16*d)) *
                exp(-.5 * prior * prior)
            if (score > bestScore) {
                bestScore = score
                bestPeriod = 2 * d
            }
        }
        if (bestScore < .18) return unknown
        val measured = 60 * FPS / bestPeriod
        val bpm = if (abs(measured - round(measured)) < .055) round(measured) else measured
        val period = 60 * FPS / bpm
        val count = period.roundToInt()
        val hist = DoubleArray(count)
        // High-frequency transients are sharper phase landmarks than sustained bass notes.
        for (i in flux.indices) {
            val bin = ((i / period) * count).roundToInt() % count
            hist[bin] += .12 * flux[i] + .88 * bands[2][i]
        }
        val smoothed = DoubleArray(count) { bin ->
            var v = 0.0
            for (j in -4..4) v += hist[(bin+j+count)%count]
            v
        }
        val peak = smoothed.indices.maxBy { smoothed[it] }
        // The forward attack window responds slightly before the actual transient.
        var phase = ((peak + 2.0) % count) / count * period / FPS
        if (!tail && min(phase, period / FPS - phase) < .012) phase = 0.0
        val contrast = smoothed[peak] / max(1e-8, smoothed.average())
        val confidence = ((bestScore - .18) / 1.7).coerceIn(0.0, 1.0) *
            ((contrast - 1.0) / 1.35).coerceIn(0.0, 1.0)
        return if (confidence < .1) unknown else Tempo(bpm, confidence, phase)
    }

    private fun hasDynamicRange(energy: DoubleArray): Boolean {
        val blocks = energy.size / 40
        var level = 0.0
        var variation = 0.0
        for (k in 1 until blocks) {
            var total = 0.0
            for (j in 0 until 40) total += energy[k * 40 + j]
            level += total
            variation += total * total
        }
        return level > 1e-6 && variation * (blocks - 1) > 1.02 * level * level
    }

    /** Log energy flux with local noise-floor removal and bandwise gain normalization. */
    private fun novelty(energy: DoubleArray) {
        val n = energy.size
        val scale = 10.0 / sqrt(max(1e-8, energy.average()))
        val sums = DoubleArray(n+1)
        for (i in energy.indices) sums[i+1] = sums[i] + ln1p(scale * sqrt(energy[i]))
        val onset = DoubleArray(n)
        for (i in 2 until n-7) {
            onset[i] = max(0.0, (sums[i+8] - 2*sums[i+3] + sums[i-2]) / 5)
        }
        for (i in onset.indices) sums[i+1] = sums[i] + onset[i]
        for (i in onset.indices) {
            val l = max(0, i-45)
            val r = min(n, i+45)
            onset[i] = max(0.0, onset[i] - 1.25 * (sums[r] - sums[l]) / (r-l))
            var v = 0.0
            for (j in max(0, i-3)..i) v += onset[j]
            energy[i] = v
        }
        val rms = sqrt(energy.sumOf { it*it } / n)
        if (rms < 1e-5) energy.fill(0.0)
        else for (i in energy.indices) energy[i] = min(9.0, energy[i] / rms)
    }
}
