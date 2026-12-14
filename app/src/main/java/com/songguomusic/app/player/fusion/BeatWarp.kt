package com.songguomusic.app.player.fusion

import kotlin.math.*

/**
 * Stereo WSOLA on a linear tempo ramp. Sample addresses, not the previous edit,
 * determine the clock. All edits use the same displacement for both channels.
 * Start from the unaltered end of each deck so the PCM joins are exact there.
 */
internal object BeatWarp {
    private const val hop = 1344       // 28 ms
    private const val overlap = 768    // 16 ms
    private const val search = 456     // 9.5 ms

    fun stretch(src: FloatArray, anchor: Int, frames: Int, curvature: Double,
                backwards: Boolean = false): FloatArray {
        val out = FloatArray(2 * frames)
        val fade = FloatArray(overlap) { i ->
            (0.5 - 0.5 * cos(i * PI / (overlap - 1))).toFloat()
        }
        val srcOrigin = if (backwards) anchor - 1 else anchor
        val outOrigin = if (backwards) frames - 1 else 0
        val dir = if (backwards) -1 else 1
        val limit = if (backwards) anchor else src.size / 2 - anchor
        require(limit >= hop + overlap && frames >= hop + overlap)
        var offset = 0
        var previous = 0
        while (offset < frames) {
            ensureFusionActive()
            val span = min(frames - offset, hop + overlap)
            val base = outOrigin + dir * offset
            val clock = offset + overlap * .5
            val target = (offset + clock * clock * curvature).roundToInt().coerceIn(0, limit - span)
            val start = when {
                offset == 0 -> 0
                span <= overlap -> break
                else -> align(src, out, srcOrigin, base, dir, target, limit - span, previous + hop)
            }
            val first = srcOrigin + dir * start
            for (i in 0 until span) {
                val s = 2 * (first + dir * i)
                val d = 2 * (base + dir * i)
                if (offset == 0 || i >= overlap) {
                    out[d] = src[s]
                    out[d+1] = src[s+1]
                } else {
                    val gain = fade[i]
                    out[d] += gain * (src[s] - out[d])
                    out[d+1] += gain * (src[s+1] - out[d+1])
                }
            }
            if (offset + span >= frames) break
            previous = start
            offset += hop
        }
        return out
    }

    // Match waveform and first differences. The latter keep the search from
    // locking exclusively to the bass period under a bright voice or snare hit.
    private fun align(src: FloatArray, out: FloatArray, origin: Int, base: Int,
                      dir: Int, target: Int, maxStart: Int, continuation: Int): Int {
        val lo = max(0, target - search)
        val hi = min(maxStart, target + search)
        var best = target
        var bestScore = -10.0
        fun evaluate(pos: Int) {
            val first = origin + dir * pos
            var cross = 0f
            var power = 1e-8f
            var i = 2
            while (i < overlap) {
                val a = (base + dir * i) * 2
                val b = (first + dir * i) * 2
                val back = 4 * dir
                val xl = out[a] - .82f * out[a-back]
                val xr = out[a+1] - .82f * out[a+1-back]
                val yl = src[b] - .82f * src[b-back]
                val yr = src[b+1] - .82f * src[b+1-back]
                cross += xl * yl + xr * yr
                power += xl * xl + xr * xr + yl * yl + yr * yr
                i += 5
            }
            val err = (pos - target).toDouble() / search
            val score = 2 * cross / power - .24 * err * err
            if (score > bestScore) {
                bestScore = score
                best = pos
            }
        }
        if (continuation in lo..hi) evaluate(continuation)
        for (j in lo..hi step 4) evaluate(j)
        val pivot = best
        for (j in max(lo,pivot-4)..min(hi,pivot+4)) evaluate(j)
        return best
    }
}
