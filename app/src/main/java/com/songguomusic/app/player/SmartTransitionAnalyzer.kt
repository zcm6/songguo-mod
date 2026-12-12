package com.songguomusic.app.player

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.Song
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val ANALYZER_TAG = "SongguoSmartMix"
private const val ANALYSIS_TARGET_SAMPLE_RATE = 11_025
private const val ANALYSIS_WINDOW_MS = 30_000L
private const val ANALYSIS_DECODE_TIMEOUT_MS = 1_400L
private const val MAX_PROFILE_CACHE_ENTRIES = 64

/**
 * Compact acoustic summary extracted from the head (first ~30s) or tail (last ~30s) of a track.
 * Pure value object usable by both JVM unit tests and runtime transition planning.
 */
internal data class TrackEdgeProfile(
    val windowStartMs: Long,
    val windowEndMs: Long,
    val trackDurationMs: Long,
    val audibleStartMs: Long,
    val audibleEndMs: Long,
    val energeticIntroMs: Long,
    val energyDropStartMs: Long,
    val rmsDb: Float,
    val bpm: Float,
    val beatConfidence: Float,
    val beatPhaseMs: Long,
    val keyIndex: Int,
    val isMajor: Boolean,
    val keyConfidence: Float,
    val camelotNumber: Int,
    val liveObservedOnly: Boolean = false,
)

// Krumhansl-Schmuckler tonal hierarchy templates (C=0 .. B=11).
private val MAJOR_KEY_PROFILE = floatArrayOf(
    6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f, 2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f,
)
private val MINOR_KEY_PROFILE = floatArrayOf(
    6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f, 2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f,
)

// Camelot wheel positions (1..12) indexed by pitch class C=0 .. B=11.
// Major (B wheel): C=8B, C#=3B, D=10B, Eb=5B, E=12B, F=7B, F#=2B, G=9B, Ab=4B, A=11B, Bb=6B, B=1B
private val MAJOR_CAMELOT = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)
// Minor (A wheel): Cm=5A, C#m=12A, Dm=7A, Ebm=2A, Em=9A, Fm=4A, F#m=11A, Gm=6A, Abm=1A, Am=8A, Bbm=3A, Bm=10A
private val MINOR_CAMELOT = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)

/**
 * Pure Kotlin, deterministic acoustic analysis over a mono PCM window (typically 11,025 Hz, up to 30s).
 * Extracts:
 * - Audible silence bounds & energetic intro / natural outro drop points
 * - Integrated perceptual RMS loudness (excluding silence)
 * - Multi-band onset strength BPM (`68..182 BPM`), confidence (`0..1`), and transient-locked beat phase
 * - 12-bin Chroma pitch-class profile -> Krumhansl-Schmuckler key + Camelot wheel index
 */
internal fun analyzeAudioWindowPcm(
    mono: FloatArray,
    sampleRate: Int,
    windowStartMs: Long,
    trackDurationMs: Long,
    isHeadWindow: Boolean,
    liveObservedOnly: Boolean = false,
): TrackEdgeProfile {
    val windowMs = if (sampleRate > 0) (mono.size.toLong() * 1_000L) / sampleRate else 0L
    val windowEndMs = windowStartMs + windowMs
    val effectiveDuration = max(trackDurationMs, windowEndMs)
    if (mono.size < sampleRate / 2 || sampleRate <= 0) {
        return TrackEdgeProfile(
            windowStartMs = windowStartMs,
            windowEndMs = windowEndMs,
            trackDurationMs = effectiveDuration,
            audibleStartMs = windowStartMs,
            audibleEndMs = windowEndMs,
            energeticIntroMs = windowStartMs,
            energyDropStartMs = (windowEndMs - 5_000L).coerceAtLeast(windowStartMs),
            rmsDb = -16f,
            bpm = 0f,
            beatConfidence = 0f,
            beatPhaseMs = windowStartMs,
            keyIndex = -1,
            isMajor = true,
            keyConfidence = 0f,
            camelotNumber = 0,
            liveObservedOnly = liveObservedOnly,
        )
    }

    // 1. Frame-level RMS envelope (20 ms hop = 50 Hz, 40 ms window) + multi-band onset strength.
    val hopSamples = max(1, (sampleRate * 0.020).roundToInt()) // 20 ms
    val frameSamples = hopSamples * 2 // 40 ms
    val frameCount = ((mono.size - frameSamples) / hopSamples).coerceAtLeast(1)
    val hopMs = hopSamples.toDouble() * 1_000.0 / sampleRate.toDouble()

    val rmsFrames = FloatArray(frameCount)
    val lowEnergy = FloatArray(frameCount)
    val highEnergy = FloatArray(frameCount)
    val lowAlpha = (1.0 - exp(-2.0 * PI * 220.0 / sampleRate.toDouble())).toFloat()
    var lpState = 0f

    var sampleCursor = 0
    val lowFiltered = FloatArray(mono.size)
    while (sampleCursor < mono.size) {
        val x = mono[sampleCursor]
        lpState += lowAlpha * (x - lpState)
        lowFiltered[sampleCursor] = lpState
        sampleCursor++
    }

    var maxRms = 0f
    for (f in 0 until frameCount) {
        val start = f * hopSamples
        var sumSq = 0.0
        var lowSq = 0.0
        var highSq = 0.0
        for (i in 0 until frameSamples) {
            val s = mono[start + i]
            val l = lowFiltered[start + i]
            val h = s - l
            sumSq += s * s
            lowSq += l * l
            highSq += h * h
        }
        val rms = sqrt(sumSq / frameSamples).toFloat()
        rmsFrames[f] = rms
        lowEnergy[f] = sqrt(lowSq / frameSamples).toFloat()
        highEnergy[f] = sqrt(highSq / frameSamples).toFloat()
        if (rms > maxRms) maxRms = rms
    }

    // 75th percentile active RMS as reference "body" energy (immune to long intros/outros).
    val sortedRms = rmsFrames.copyOf().apply { sort() }
    val bodyRms = sortedRms[((sortedRms.size - 1) * 0.78f).toInt().coerceIn(0, sortedRms.lastIndex)]
        .coerceAtLeast(maxRms * 0.35f)

    // Audible start & end (silence trimming threshold: -36 dB below body or -54 dBFS floor).
    val silenceThresh = max(bodyRms * 0.016f, 0.002f)
    var firstAudibleFrame = 0
    while (firstAudibleFrame < frameCount && rmsFrames[firstAudibleFrame] < silenceThresh) {
        firstAudibleFrame++
    }
    if (firstAudibleFrame >= frameCount) firstAudibleFrame = 0

    var lastAudibleFrame = frameCount - 1
    while (lastAudibleFrame > firstAudibleFrame && rmsFrames[lastAudibleFrame] < silenceThresh) {
        lastAudibleFrame--
    }
    val audibleStartMs = windowStartMs + (firstAudibleFrame * hopMs).toLong()
    val audibleEndMs = (windowStartMs + ((lastAudibleFrame + 1) * hopMs).toLong()).coerceAtMost(effectiveDuration)

    // Integrated perceived RMS (active frames above 20% of body RMS).
    var activeSqSum = 0.0
    var activeCount = 0
    val activeGate = max(bodyRms * 0.22f, silenceThresh)
    for (r in rmsFrames) {
        if (r >= activeGate) {
            activeSqSum += r * r
            activeCount++
        }
    }
    val activeRms = if (activeCount > 0) sqrt(activeSqSum / activeCount).toFloat() else maxRms
    val rmsDb = if (activeRms > 1e-5f) {
        (20.0 * log10(activeRms.toDouble())).toFloat().coerceIn(-48f, 0f)
    } else {
        -48f
    }

    // Smoothed energy curve (0.5 s moving average = 25 frames) for intro pickup & outro decay detection.
    val smoothHalf = 12
    val smoothRms = FloatArray(frameCount)
    var runSum = 0f
    var runLen = 0
    for (i in 0 until min(smoothHalf + 1, frameCount)) {
        runSum += rmsFrames[i]
        runLen++
    }
    for (f in 0 until frameCount) {
        smoothRms[f] = if (runLen > 0) runSum / runLen else 0f
        val addIdx = f + smoothHalf + 1
        if (addIdx < frameCount) {
            runSum += rmsFrames[addIdx]
            runLen++
        }
        val remIdx = f - smoothHalf
        if (remIdx >= 0) {
            runSum -= rmsFrames[remIdx]
            runLen--
        }
    }

    // Energetic intro pickup (first frame reaching >= 42% of body energy, capped to head window).
    val introThresh = max(bodyRms * 0.42f, silenceThresh * 2f)
    var introFrame = firstAudibleFrame
    while (introFrame < frameCount && smoothRms[introFrame] < introThresh) {
        introFrame++
    }
    val energeticIntroMs = if (introFrame < frameCount) {
        windowStartMs + (introFrame * hopMs).toLong()
    } else {
        audibleStartMs
    }

    // Outro energy drop start (walk backward from lastAudibleFrame while smoothed energy < 52% of body).
    val outroThresh = max(bodyRms * 0.52f, silenceThresh * 2f)
    var outroFrame = lastAudibleFrame
    while (outroFrame > firstAudibleFrame && smoothRms[outroFrame] < outroThresh) {
        outroFrame--
    }
    val energyDropStartMs = (windowStartMs + (outroFrame * hopMs).toLong())
        .coerceIn(audibleStartMs, audibleEndMs)

    // 2. Multi-band onset strength envelope for BPM & Beat Phase detection.
    val onset = FloatArray(frameCount)
    var prevLowLog = ln(1.0 + 35.0 * lowEnergy[0].toDouble())
    var prevHighLog = ln(1.0 + 35.0 * highEnergy[0].toDouble())
    var onsetSum = 0.0
    for (f in 1 until frameCount) {
        val curLowLog = ln(1.0 + 35.0 * lowEnergy[f].toDouble())
        val curHighLog = ln(1.0 + 35.0 * highEnergy[f].toDouble())
        val dLow = (curLowLog - prevLowLog).coerceAtLeast(0.0)
        val dHigh = (curHighLog - prevHighLog).coerceAtLeast(0.0)
        val valOnset = (0.64 * dLow + 0.36 * dHigh).toFloat()
        onset[f] = valOnset
        onsetSum += valOnset
        prevLowLog = curLowLog
        prevHighLog = curHighLog
    }

    // Subtract local mean (0.3s window) and half-wave rectify to sharpen rhythmic transients.
    val onsetNorm = FloatArray(frameCount)
    val localRad = 7
    for (f in 0 until frameCount) {
        val lo = max(0, f - localRad)
        val hi = min(frameCount - 1, f + localRad)
        var s = 0f
        for (k in lo..hi) s += onset[k]
        val localMean = s / (hi - lo + 1)
        onsetNorm[f] = (onset[f] - localMean * 0.85f).coerceAtLeast(0f)
    }

    // Gate beat confidence by genuine transient strength (95th percentile onset flux) so smooth
    // beatless drones / sustained classical strings with microscopic window ripple never score high.
    val sortedOnset = onsetNorm.copyOf().apply { sort() }
    val onsetP95 = sortedOnset[((sortedOnset.size - 1) * 0.95f).toInt().coerceIn(0, sortedOnset.lastIndex)]
    val transientGate = ((onsetP95 - 0.03f) / 0.14f).coerceIn(0f, 1f)

    // Autocorrelation across 68..182 BPM (lags ~ 16..44 at 50 Hz).
    val minLag = max(8, (60_000.0 / (182.0 * hopMs)).roundToInt())
    val maxLag = min(frameCount / 3, (60_000.0 / (68.0 * hopMs)).roundToInt())
    var bestBpm = 0f
    var beatConfidence = 0f
    var beatPhaseMs = audibleStartMs

    if (maxLag > minLag + 3 && onsetSum > 0.25 && transientGate > 0.02f) {
        val acf = FloatArray(maxLag + 1)
        val weighted = FloatArray(maxLag + 1)
        var energy0 = 0.0
        for (v in onsetNorm) energy0 += v * v

        if (energy0 > 1e-6) {
            var acfSum = 0.0
            var acfCount = 0
            for (lag in minLag..maxLag) {
                var corr = 0.0
                val limit = frameCount - lag
                for (i in 0 until limit) {
                    corr += onsetNorm[i] * onsetNorm[i + lag]
                }
                // Normalize by overlap length & total energy.
                val raw = ((corr / limit) * (frameCount / energy0)).toFloat().coerceAtLeast(0f)
                acf[lag] = raw
                acfSum += raw
                acfCount++

                // Mild perceptual prior around 118 BPM in log-tempo space (breaks half/double ambiguity cleanly).
                val bpmCandidate = (60_000.0 / (lag * hopMs))
                val octaveDist = ln(bpmCandidate / 118.0) / ln(2.0)
                val prior = exp(-0.5 * (octaveDist / 0.72).pow(2.0)).toFloat()
                // Harmonic reinforcement: reward lags whose 2x lag also shows strong periodicity.
                val doubleLag = lag * 2
                val harmonicBoost = if (doubleLag < frameCount / 2) {
                    var c2 = 0.0
                    val lim2 = frameCount - doubleLag
                    for (i in 0 until lim2) c2 += onsetNorm[i] * onsetNorm[i + doubleLag]
                    val r2 = ((c2 / lim2) * (frameCount / energy0)).toFloat().coerceAtLeast(0f)
                    1f + 0.35f * r2.coerceAtMost(1f)
                } else {
                    1f
                }
                weighted[lag] = raw * (0.72f + 0.28f * prior) * harmonicBoost
            }

            var bestLag = minLag
            for (lag in (minLag + 1)..maxLag) {
                if (weighted[lag] > weighted[bestLag]) bestLag = lag
            }

            // Parabolic sub-frame refinement around bestLag using unweighted acf.
            val refinedLag = if (bestLag in (minLag + 1) until maxLag) {
                val y0 = acf[bestLag - 1]
                val y1 = acf[bestLag]
                val y2 = acf[bestLag + 1]
                val denom = y0 - 2f * y1 + y2
                if (abs(denom) > 1e-6f) {
                    val delta = (0.5f * (y0 - y2) / denom).coerceIn(-0.5f, 0.5f)
                    bestLag + delta
                } else {
                    bestLag.toFloat()
                }
            } else {
                bestLag.toFloat()
            }

            bestBpm = (60_000.0 / (refinedLag * hopMs)).toFloat().coerceIn(68f, 182f)
            val meanAcf = if (acfCount > 0) (acfSum / acfCount).toFloat() else 0f
            val peakAcf = acf[bestLag]
            val ratioScore = if (meanAcf > 1e-4f) {
                ((peakAcf / meanAcf - 1.15f) / 2.2f).coerceIn(0f, 1f)
            } else {
                0f
            }
            val absoluteScore = ((peakAcf - 0.08f) / 0.32f).coerceIn(0f, 1f)

            // Phase lock: find exact beat phase maximizing onset energy along the grid.
            val periodFrames = refinedLag.toDouble()
            val phaseSteps = max(8, periodFrames.roundToInt() * 2)
            var bestPhaseScore = -1.0
            var worstPhaseScore = Double.MAX_VALUE
            var bestPhaseFrames = 0.0
            for (step in 0 until phaseSteps) {
                val offset = step.toDouble() * periodFrames / phaseSteps.toDouble()
                var score = 0.0
                var hits = 0
                var pos = offset
                while (pos < frameCount - 1) {
                    val idx = pos.roundToInt().coerceIn(0, frameCount - 1)
                    // Small 1-frame tolerance kernel around each beat instant.
                    val localPeak = max(
                        onsetNorm[idx],
                        max(
                            if (idx > 0) onsetNorm[idx - 1] * 0.6f else 0f,
                            if (idx + 1 < frameCount) onsetNorm[idx + 1] * 0.6f else 0f,
                        ),
                    )
                    score += localPeak
                    hits++
                    pos += periodFrames
                }
                val avg = if (hits > 0) score / hits else 0.0
                if (avg > bestPhaseScore) {
                    bestPhaseScore = avg
                    bestPhaseFrames = offset
                }
                if (avg < worstPhaseScore) worstPhaseScore = avg
            }
            val phaseContrast = if (bestPhaseScore > 1e-5) {
                ((bestPhaseScore - worstPhaseScore) / bestPhaseScore).toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }

            beatConfidence = ((0.45f * ratioScore + 0.35f * absoluteScore + 0.20f * phaseContrast) * transientGate)
                .coerceIn(0f, 1f)
            beatPhaseMs = windowStartMs + (bestPhaseFrames * hopMs).toLong()
        }
    }

    // 3. Lightweight 12-bin Chroma pitch-class profile via Goertzel across C3..B4 (24 semitones).
    val (keyIndex, isMajor, keyConfidence) = estimateMusicalKey(mono, sampleRate)
    val camelotNumber = if (keyIndex in 0..11) {
        if (isMajor) MAJOR_CAMELOT[keyIndex] else MINOR_CAMELOT[keyIndex]
    } else {
        0
    }

    return TrackEdgeProfile(
        windowStartMs = windowStartMs,
        windowEndMs = windowEndMs,
        trackDurationMs = effectiveDuration,
        audibleStartMs = audibleStartMs,
        audibleEndMs = audibleEndMs,
        energeticIntroMs = if (isHeadWindow) energeticIntroMs else audibleStartMs,
        energyDropStartMs = energyDropStartMs,
        rmsDb = rmsDb,
        bpm = bestBpm,
        beatConfidence = beatConfidence,
        beatPhaseMs = beatPhaseMs,
        keyIndex = keyIndex,
        isMajor = isMajor,
        keyConfidence = keyConfidence,
        camelotNumber = camelotNumber,
        liveObservedOnly = liveObservedOnly,
    )
}

private data class KeyEstimate(val keyIndex: Int, val isMajor: Boolean, val confidence: Float)

private fun estimateMusicalKey(mono: FloatArray, sampleRate: Int): KeyEstimate {
    val winLen = min(2048, mono.size)
    if (winLen < 512 || sampleRate <= 0) return KeyEstimate(-1, true, 0f)

    // Precompute Hann window and 24 semitone Goertzel coefficients (C3 = 130.8128 Hz .. B4 = 493.8833 Hz).
    val hann = FloatArray(winLen) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / (winLen - 1)))).toFloat() }
    val semitoneCount = 24
    val coeffs = DoubleArray(semitoneCount) { semi ->
        val freq = 130.81278265 * 2.0.pow(semi.toDouble() / 12.0)
        2.0 * cos(2.0 * PI * freq / sampleRate.toDouble())
    }

    val chroma = DoubleArray(12)
    val numSlices = min(14, max(1, (mono.size - winLen) / (winLen / 2) + 1))
    val step = if (numSlices > 1) (mono.size - winLen) / (numSlices - 1) else 0
    val sliceBuf = FloatArray(winLen)

    for (slice in 0 until numSlices) {
        val offset = slice * step
        var energy = 0.0
        for (i in 0 until winLen) {
            val v = mono[offset + i] * hann[i]
            sliceBuf[i] = v
            energy += v * v
        }
        if (energy < 1e-4) continue
        for (semi in 0 until semitoneCount) {
            val c = coeffs[semi]
            var s0 = 0.0
            var s1 = 0.0
            var s2 = 0.0
            for (i in 0 until winLen) {
                s0 = sliceBuf[i] + c * s1 - s2
                s2 = s1
                s1 = s0
            }
            val power = (s1 * s1 + s2 * s2 - c * s1 * s2).coerceAtLeast(0.0)
            chroma[semi % 12] += sqrt(power)
        }
    }

    var total = 0.0
    for (v in chroma) total += v
    if (total < 1e-4) return KeyEstimate(-1, true, 0f)
    val normChroma = FloatArray(12) { i -> (chroma[i] / total).toFloat() }

    var bestCorr = -2f
    var secondCorr = -2f
    var bestKey = -1
    var bestMajor = true

    for (key in 0 until 12) {
        val majCorr = pearsonCorrelationShifted(normChroma, MAJOR_KEY_PROFILE, key)
        if (majCorr > bestCorr) {
            secondCorr = bestCorr
            bestCorr = majCorr
            bestKey = key
            bestMajor = true
        } else if (majCorr > secondCorr) {
            secondCorr = majCorr
        }
        val minCorr = pearsonCorrelationShifted(normChroma, MINOR_KEY_PROFILE, key)
        if (minCorr > bestCorr) {
            secondCorr = bestCorr
            bestCorr = minCorr
            bestKey = key
            bestMajor = false
        } else if (minCorr > secondCorr) {
            secondCorr = minCorr
        }
    }

    val margin = (bestCorr - secondCorr).coerceAtLeast(0f)
    val conf = (bestCorr.coerceIn(0f, 1f) * 0.65f + (margin * 4f).coerceIn(0f, 1f) * 0.35f).coerceIn(0f, 1f)
    return if (bestCorr > 0.25f) KeyEstimate(bestKey, bestMajor, conf) else KeyEstimate(-1, true, 0f)
}

private fun pearsonCorrelationShifted(chroma: FloatArray, template: FloatArray, shift: Int): Float {
    var meanX = 0f
    var meanY = 0f
    for (i in 0 until 12) {
        meanX += chroma[(i + shift) % 12]
        meanY += template[i]
    }
    meanX /= 12f
    meanY /= 12f
    var num = 0f
    var denX = 0f
    var denY = 0f
    for (i in 0 until 12) {
        val dx = chroma[(i + shift) % 12] - meanX
        val dy = template[i] - meanY
        num += dx * dy
        denX += dx * dx
        denY += dy * dy
    }
    val den = sqrt((denX * denY).toDouble()).toFloat()
    return if (den > 1e-6f) num / den else 0f
}

/**
 * Lightweight on-device windowed audio analyzer for Smart AutoMix.
 * Decodes ONLY the head (~30s) or tail (~30s) from local files or already-cached [NeighborAudioCache]
 * files on [Dispatchers.IO] with bounded timeout and LRU caching — zero full-track decoding and
 * zero extra network traffic.
 */
@UnstableApi
internal class SmartTransitionAnalyzer(
    private val context: Context,
) {
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, TrackEdgeProfile>(MAX_PROFILE_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackEdgeProfile>?): Boolean =
            size > MAX_PROFILE_CACHE_ENTRIES
    }

    fun getCachedHead(songKey: String): TrackEdgeProfile? = synchronized(cacheLock) {
        cache["H:$songKey"]
    }

    fun getCachedTail(songKey: String): TrackEdgeProfile? = synchronized(cacheLock) {
        cache["T:$songKey"]
    }

    suspend fun analyzeIncomingHead(
        song: Song,
        cacheKey: String?,
    ): TrackEdgeProfile? {
        val memKey = "H:${song.stableKey}"
        synchronized(cacheLock) { cache[memKey] }?.let { return it }
        if (song.qishuiPlayback != null) return null

        val profile = withTimeoutOrNull(ANALYSIS_DECODE_TIMEOUT_MS) {
            if (song.isLocal) {
                decodeWindowFromUri(song.contentUri, startMs = 0L, windowMs = ANALYSIS_WINDOW_MS, trackDurationMs = song.durationMs, isHead = true)
                    ?: song.path?.takeIf(String::isNotBlank)?.let {
                        decodeWindowFromUri(Uri.fromFile(File(it)), startMs = 0L, windowMs = ANALYSIS_WINDOW_MS, trackDurationMs = song.durationMs, isHead = true)
                    }
            } else if (!cacheKey.isNullOrBlank()) {
                val tmp = copyCachedAudioPrefixToTempFile(context, cacheKey) ?: return@withTimeoutOrNull null
                try {
                    decodeWindowFromFile(tmp, startMs = 0L, windowMs = ANALYSIS_WINDOW_MS, trackDurationMs = song.durationMs, isHead = true)
                } finally {
                    runCatching { tmp.delete() }
                }
            } else {
                null
            }
        }
        if (profile != null) {
            synchronized(cacheLock) { cache[memKey] = profile }
        }
        return profile
    }

    suspend fun analyzeOutgoingTail(
        song: Song,
        durationMs: Long,
    ): TrackEdgeProfile? {
        val memKey = "T:${song.stableKey}"
        synchronized(cacheLock) { cache[memKey] }?.let { return it }
        if (!song.isLocal || durationMs < AUDIO_FADE_MIN_TRACK_MS) return null

        val startMs = (durationMs - ANALYSIS_WINDOW_MS).coerceAtLeast(0L)
        val profile = withTimeoutOrNull(ANALYSIS_DECODE_TIMEOUT_MS) {
            decodeWindowFromUri(song.contentUri, startMs = startMs, windowMs = ANALYSIS_WINDOW_MS, trackDurationMs = durationMs, isHead = false)
                ?: song.path?.takeIf(String::isNotBlank)?.let {
                    decodeWindowFromUri(Uri.fromFile(File(it)), startMs = startMs, windowMs = ANALYSIS_WINDOW_MS, trackDurationMs = durationMs, isHead = false)
                }
        }
        if (profile != null) {
            synchronized(cacheLock) { cache[memKey] = profile }
        }
        return profile
    }

    private suspend fun decodeWindowFromUri(
        uri: Uri,
        startMs: Long,
        windowMs: Long,
        trackDurationMs: Long,
        isHead: Boolean,
    ): TrackEdgeProfile? = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            if (uri.scheme.isNullOrBlank() || uri.scheme == "file") {
                extractor.setDataSource(uri.path ?: return@withContext null)
            } else {
                extractor.setDataSource(context, uri, null)
            }
            decodeWindowFromExtractor(extractor, startMs, windowMs, trackDurationMs, isHead)
        } catch (e: Exception) {
            Log.d(ANALYZER_TAG, "Skip offline window analysis (uri): ${e.message}")
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private suspend fun decodeWindowFromFile(
        file: File,
        startMs: Long,
        windowMs: Long,
        trackDurationMs: Long,
        isHead: Boolean,
    ): TrackEdgeProfile? = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            decodeWindowFromExtractor(extractor, startMs, windowMs, trackDurationMs, isHead)
        } catch (e: Exception) {
            Log.d(ANALYZER_TAG, "Skip offline window analysis (cached): ${e.message}")
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun decodeWindowFromExtractor(
        extractor: MediaExtractor,
        startMs: Long,
        windowMs: Long,
        trackDurationMs: Long,
        isHead: Boolean,
    ): TrackEdgeProfile? {
        var audioTrackIndex = -1
        var audioFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                audioFormat = fmt
                break
            }
        }
        if (audioTrackIndex < 0 || audioFormat == null) return null
        val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return null
        extractor.selectTrack(audioTrackIndex)

        val formatDurationMs = if (audioFormat.containsKey(MediaFormat.KEY_DURATION)) {
            audioFormat.getLong(MediaFormat.KEY_DURATION) / 1_000L
        } else {
            0L
        }
        val effectiveDurationMs = max(trackDurationMs, formatDurationMs)

        if (startMs > 0L) {
            extractor.seekTo(startMs * 1_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        }
        val actualStartMs = (extractor.sampleTime.takeIf { it >= 0L } ?: (startMs * 1_000L)) / 1_000L

        val codec = MediaCodec.createDecoderByType(mime)
        return try {
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            var sampleRate = audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var pcmEncoding = if (audioFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                audioFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                android.media.AudioFormat.ENCODING_PCM_16BIT
            }
            val targetCapacity = (ANALYSIS_TARGET_SAMPLE_RATE * (windowMs / 1_000L + 2L)).toInt()
                .coerceIn(ANALYSIS_TARGET_SAMPLE_RATE * 4, ANALYSIS_TARGET_SAMPLE_RATE * 34)
            val monoOut = FloatArray(targetCapacity)
            var outCount = 0
            var decimAccum = 0.0
            var decimCount = 0
            var decimPhase = 0.0

            val bufferInfo = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            val endLimitUs = (actualStartMs + windowMs) * 1_000L
            var iterations = 0

            while (!outputEos && outCount < targetCapacity && iterations++ < 4_000) {
                if (!inputEos) {
                    val inIndex = codec.dequeueInputBuffer(4_000L)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex) ?: continue
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        val ptsUs = extractor.sampleTime
                        if (sampleSize < 0 || (ptsUs > endLimitUs && endLimitUs > 0L)) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            // Abort gracefully if DRM-encrypted sample encountered.
                            val flags = extractor.sampleFlags
                            if ((flags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
                                return null
                            }
                            codec.queueInputBuffer(inIndex, 0, sampleSize, ptsUs.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, 4_000L)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIndex >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIndex)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                            val bytesPerSample = when (pcmEncoding) {
                                android.media.AudioFormat.ENCODING_PCM_16BIT -> 2
                                android.media.AudioFormat.ENCODING_PCM_FLOAT -> 4
                                21 -> 3 // ENCODING_PCM_24BIT_PACKED (API 31+)
                                22 -> 4 // ENCODING_PCM_32BIT (API 31+)
                                else -> 0
                            }
                            if (bytesPerSample == 0) {
                                codec.releaseOutputBuffer(outIndex, false)
                                return null
                            }
                            val frameBytes = channels * bytesPerSample
                            val frames = bufferInfo.size / frameBytes
                            val step = (sampleRate.toDouble() / ANALYSIS_TARGET_SAMPLE_RATE.toDouble()).coerceAtLeast(1.0)
                            val invChannels = 1.0 / channels.toDouble()

                            for (f in 0 until frames) {
                                var sum = 0.0
                                when (pcmEncoding) {
                                    android.media.AudioFormat.ENCODING_PCM_16BIT -> {
                                        for (c in 0 until channels) sum += slice.short.toDouble() * (1.0 / 32768.0)
                                    }
                                    android.media.AudioFormat.ENCODING_PCM_FLOAT -> {
                                        for (c in 0 until channels) {
                                            val v = slice.float
                                            if (v.isFinite()) sum += v.toDouble().coerceIn(-1.0, 1.0)
                                        }
                                    }
                                    21 -> {
                                        for (c in 0 until channels) {
                                            val b0 = slice.get().toInt() and 0xFF
                                            val b1 = slice.get().toInt() and 0xFF
                                            val b2 = slice.get().toInt() // signed MSB
                                            val s24 = (b2 shl 16) or (b1 shl 8) or b0
                                            sum += s24.toDouble() * (1.0 / 8388608.0)
                                        }
                                    }
                                    22 -> {
                                        for (c in 0 until channels) sum += slice.int.toDouble() * (1.0 / 2147483648.0)
                                    }
                                }
                                decimAccum += sum * invChannels
                                decimCount++
                                decimPhase += 1.0
                                if (decimPhase >= step) {
                                    decimPhase -= step
                                    if (outCount < targetCapacity) {
                                        monoOut[outCount++] = if (decimCount > 0) (decimAccum / decimCount).toFloat() else 0f
                                    }
                                    decimAccum = 0.0
                                    decimCount = 0
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                    }
                }
            }

            if (outCount < ANALYSIS_TARGET_SAMPLE_RATE * 2) return null
            val trimmed = if (outCount == monoOut.size) monoOut else monoOut.copyOf(outCount)
            analyzeAudioWindowPcm(
                mono = trimmed,
                sampleRate = ANALYSIS_TARGET_SAMPLE_RATE,
                windowStartMs = actualStartMs,
                trackDurationMs = effectiveDurationMs,
                isHeadWindow = isHead,
                liveObservedOnly = false,
            )
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }
}
