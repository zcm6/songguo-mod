package com.songguomusic.app.player

import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.AutoMixStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

internal enum class SmartTransitionStrategy {
    /** Beat-locked & phase-snapped DJ transition with 3-band EQ Bass Swap and smooth tempo recovery. */
    BEAT_MATCH_EQ,
    /** Musical phrase & vocal-clash avoidance with 3-band EQ / sweep filter bloom and loudness match. */
    PHRASE_FILTER,
    /** Gentle loudness-matched overlap preserving natural intro/outro artistry (classical/jazz/ambient). */
    NATURAL_BLEND,
}

internal data class VocalBoundaries(
    val firstVocalMs: Long?,
    val lastVocalEndMs: Long?,
)

internal data class SmartTransitionPlan(
    val strategy: SmartTransitionStrategy,
    val style: AutoMixStyle,
    val outTriggerPositionMs: Long,
    val inStartPositionMs: Long,
    val overlapDurationMs: Long,
    val outgoingSpeedStart: Float = 1f,
    val outgoingSpeedEnd: Float = 1f,
    val incomingSpeedStart: Float = 1f,
    val incomingSpeedEnd: Float = 1f,
    val outgoingLoudnessGain: Float = 1f,
    val incomingLoudnessGain: Float = 1f,
    val bassSwapPivot: Float = 0.46f,
    val useSweepFilter: Boolean = false,
    val sweepIntensity: Float = 0f,
    val harmonicScore: Float = 0.65f,
    val beatConfidence: Float = 0f,
    val outgoingBpm: Float? = null,
    val incomingBpm: Float? = null,
)

internal data class SmartMixDeckFrame(
    val volume: Float,
    val dsp: SmartMixDspState,
    val playbackSpeed: Float,
)

internal data class SmartMixFramePair(
    val outgoing: SmartMixDeckFrame,
    val incoming: SmartMixDeckFrame,
)

private val CREDIT_LINE_PATTERN = Regex(
    """^(?:作词|作曲|编曲|制作人?|词|曲|演唱|歌手|混音|母带|录音|和声|吉他|贝斯|鼓|弦乐|监制|出品|发行|OP|SP|Lyric|Music|Composed|Arranged|Produced|Mixed|Mastered)\s*[:：]""",
    RegexOption.IGNORE_CASE,
)

/**
 * Extracts genuine first vocal entry and last vocal finish timestamps from a [LyricDocument],
 * skipping credit/metadata lines (e.g. `作词：xxx`) and instrumental placeholders.
 */
internal fun extractVocalBoundaries(
    lyrics: LyricDocument?,
    trackDurationMs: Long,
): VocalBoundaries {
    val lines = lyrics?.lines ?: return VocalBoundaries(null, null)
    if (lines.isEmpty()) return VocalBoundaries(null, null)

    val sung = lines.filter { line ->
        val text = line.text.trim()
        text.isNotEmpty() &&
            !CREDIT_LINE_PATTERN.containsMatchIn(text) &&
            !text.contains("纯音乐") &&
            !text.equals("instrumental", ignoreCase = true) &&
            text.any { it.isLetterOrDigit() }
    }
    if (sung.isEmpty()) return VocalBoundaries(null, null)

    val firstVocalMs = sung.first().timeMs.coerceAtLeast(0L)
    val lastLine = sung.last()
    val lastWordEnd = lastLine.words.lastOrNull()?.let { it.timeMs + it.durationMs.coerceAtLeast(250L) }
    val rawLastEnd = when {
        lastWordEnd != null && lastWordEnd > lastLine.timeMs -> lastWordEnd
        lastLine.durationMs != null && lastLine.durationMs > 0L -> lastLine.timeMs + lastLine.durationMs
        else -> lastLine.timeMs + 3_500L
    }
    val lastVocalEndMs = if (trackDurationMs > 0L) {
        rawLastEnd.coerceIn(lastLine.timeMs, trackDurationMs)
    } else {
        rawLastEnd
    }
    return VocalBoundaries(firstVocalMs = firstVocalMs, lastVocalEndMs = lastVocalEndMs)
}

/**
 * Computes Camelot wheel harmonic compatibility (`0.25 .. 1.0`).
 * Neutral `0.65` when either track's key confidence is low.
 */
internal fun camelotCompatibility(
    outProfile: TrackEdgeProfile?,
    inProfile: TrackEdgeProfile?,
): Float {
    if (outProfile == null || inProfile == null) return 0.65f
    if (outProfile.camelotNumber !in 1..12 || inProfile.camelotNumber !in 1..12) return 0.65f
    if (outProfile.keyConfidence < 0.25f || inProfile.keyConfidence < 0.25f) return 0.65f

    val rawDiff = abs(outProfile.camelotNumber - inProfile.camelotNumber)
    val wheelDist = min(rawDiff, 12 - rawDiff)
    val sameMode = outProfile.isMajor == inProfile.isMajor
    return when {
        wheelDist == 0 && sameMode -> 1.00f      // Identical key
        wheelDist == 0 && !sameMode -> 0.95f     // Relative major/minor (8A <-> 8B)
        wheelDist == 1 && sameMode -> 0.90f      // Perfect 5th / 4th (8A <-> 9A / 7A)
        wheelDist == 1 && !sameMode -> 0.72f     // Diagonal energy lift
        wheelDist == 2 && sameMode -> 0.68f      // +2 energy boost
        wheelDist == 2 && !sameMode -> 0.50f
        else -> 0.28f                            // Semitone / tritone clash
    }
}

internal data class TempoMatchResult(
    val compatible: Boolean,
    val effectiveIncomingBpm: Float,
    val incomingStartSpeed: Float,
    val outgoingEndSpeed: Float,
)

/**
 * Evaluates tempo compatibility between outgoing and incoming tracks, checking 1x, 2x, and 0.5x
 * half/double-time equivalence so e.g. 70 BPM <-> 140 BPM locks cleanly at ~1.0x speed.
 */
internal fun matchTempoForTransition(
    outgoingBpm: Float,
    incomingBpm: Float,
    maxStretchRatio: Float,
): TempoMatchResult {
    if (outgoingBpm < 60f || incomingBpm < 60f) {
        return TempoMatchResult(false, incomingBpm, 1f, 1f)
    }
    val candidates = floatArrayOf(incomingBpm, incomingBpm * 2f, incomingBpm * 0.5f)
    var bestEffective = incomingBpm
    var bestRatio = outgoingBpm / incomingBpm
    var bestErr = abs(1f - bestRatio)
    for (cand in candidates) {
        if (cand < 55f || cand > 210f) continue
        val r = outgoingBpm / cand
        val err = abs(1f - r)
        if (err < bestErr) {
            bestErr = err
            bestRatio = r
            bestEffective = cand
        }
    }
    if (bestErr > maxStretchRatio) {
        return TempoMatchResult(false, bestEffective, 1f, 1f)
    }
    // Split tiny speed pull gently: incoming absorbs 75%, outgoing nudges up to 25% (capped at +-2.5%)
    // so neither song ever sounds noticeably pitched or warped.
    val totalDelta = bestRatio - 1f
    val outPull = (-totalDelta * 0.25f).coerceIn(-0.025f, 0.025f)
    val outEndSpeed = (1f + outPull).coerceIn(0.975f, 1.025f)
    val inStartSpeed = ((outgoingBpm * outEndSpeed) / bestEffective)
        .coerceIn(1f - maxStretchRatio, 1f + maxStretchRatio)
    return TempoMatchResult(
        compatible = true,
        effectiveIncomingBpm = bestEffective,
        incomingStartSpeed = inStartSpeed,
        outgoingEndSpeed = outEndSpeed,
    )
}

/**
 * Core Smart AutoMix planner: fuses acoustic tail/head analysis, Camelot harmonic scoring,
 * vocal lyric boundaries, and the user's chosen [AutoMixStyle] into a deterministic transition plan.
 *
 * Returns `null` when transitions must stay natively gapless (e.g. consecutive same-album tracks,
 * repeat-one, sleep timer track-end stop, or tracks shorter than 10s).
 */
internal fun planSmartTransition(
    style: AutoMixStyle,
    currentSong: Song?,
    nextSong: Song?,
    playMode: PlayMode,
    currentIndex: Int,
    nextIndex: Int,
    currentDurationMs: Long,
    nextDurationMs: Long,
    outgoingProfile: TrackEdgeProfile?,
    incomingProfile: TrackEdgeProfile?,
    outgoingLyrics: LyricDocument?,
    incomingLyrics: LyricDocument?,
    sleepWaitingForTrackEnd: Boolean,
): SmartTransitionPlan? {
    if (sleepWaitingForTrackEnd || playMode == PlayMode.REPEAT_ONE) return null
    if (currentSong == null || nextSong == null || currentIndex == nextIndex) return null
    if (currentDurationMs < AUDIO_FADE_MIN_TRACK_MS) return null
    if (isSameAlbumConsecutiveTracks(currentSong, nextSong, playMode, currentIndex, nextIndex)) return null

    // Style-specific tuning profile.
    val minOverlapMs: Long
    val baseOverlapMs: Long
    val maxOverlapMs: Long
    val maxIntroSkipMs: Long
    val maxOutroTrimMs: Long
    val maxTempoStretch: Float
    val minBeatConfidence: Float
    val minHarmonicForBeatMatch: Float
    val sweepIntensity: Float

    when (style) {
        AutoMixStyle.NATURAL -> {
            minOverlapMs = 3_500L
            baseOverlapMs = 4_800L
            maxOverlapMs = 6_500L
            maxIntroSkipMs = 2_500L
            maxOutroTrimMs = 8_000L
            maxTempoStretch = 0.03f
            minBeatConfidence = 0.65f
            minHarmonicForBeatMatch = 0.65f
            sweepIntensity = 0.30f
        }
        AutoMixStyle.BALANCED -> {
            minOverlapMs = 4_200L
            baseOverlapMs = 6_200L
            maxOverlapMs = 8_500L
            maxIntroSkipMs = 5_000L
            maxOutroTrimMs = 13_000L
            maxTempoStretch = 0.06f
            minBeatConfidence = 0.48f
            minHarmonicForBeatMatch = 0.40f
            sweepIntensity = 0.58f
        }
        AutoMixStyle.DYNAMIC -> {
            minOverlapMs = 5_200L
            baseOverlapMs = 7_800L
            maxOverlapMs = 10_500L
            maxIntroSkipMs = 9_000L
            maxOutroTrimMs = 18_000L
            maxTempoStretch = 0.08f
            minBeatConfidence = 0.38f
            minHarmonicForBeatMatch = 0.25f
            sweepIntensity = 0.85f
        }
    }

    val harmonic = camelotCompatibility(outgoingProfile, incomingProfile)
    val outVocals = extractVocalBoundaries(outgoingLyrics, currentDurationMs)
    val inVocals = extractVocalBoundaries(incomingLyrics, nextDurationMs)

    val outConf = outgoingProfile?.beatConfidence ?: 0f
    val inConf = incomingProfile?.beatConfidence ?: 0f
    val combinedBeatConf = if (outgoingProfile != null && incomingProfile != null) {
        min(outConf, inConf) * 0.65f + ((outConf + inConf) * 0.5f) * 0.35f
    } else {
        max(outConf, inConf) * 0.45f
    }

    val tempoMatch = if (outgoingProfile != null && incomingProfile != null &&
        combinedBeatConf >= minBeatConfidence && harmonic >= minHarmonicForBeatMatch
    ) {
        matchTempoForTransition(outgoingProfile.bpm, incomingProfile.bpm, maxTempoStretch)
    } else {
        TempoMatchResult(false, incomingProfile?.bpm ?: 0f, 1f, 1f)
    }

    val strategy = when {
        tempoMatch.compatible -> SmartTransitionStrategy.BEAT_MATCH_EQ
        (style != AutoMixStyle.NATURAL && (combinedBeatConf >= 0.30f || harmonic >= 0.50f)) ||
            (outgoingProfile != null && incomingProfile != null && harmonic < 0.45f) ->
            SmartTransitionStrategy.PHRASE_FILTER
        else -> SmartTransitionStrategy.NATURAL_BLEND
    }

    // 1. Incoming cue point: trim dead silence, and in BALANCED/DYNAMIC optionally skip quiet pad
    //    while strictly respecting the first vocal entry with a comfortable safety buffer.
    val safeVocalHeadCap = inVocals.firstVocalMs?.let { (it - 1_600L).coerceAtLeast(0L) } ?: maxIntroSkipMs
    val hardIntroCap = minOf(maxIntroSkipMs, safeVocalHeadCap, (nextDurationMs / 6L).coerceAtLeast(2_000L))
    var inStartMs = when {
        incomingProfile == null -> 0L
        style == AutoMixStyle.NATURAL -> incomingProfile.audibleStartMs.coerceIn(0L, min(hardIntroCap, 2_000L))
        style == AutoMixStyle.BALANCED -> {
            val pickup = incomingProfile.energeticIntroMs
            val silence = incomingProfile.audibleStartMs
            // Step past silence and gentle pad if energy enters cleanly within budget.
            if (pickup - silence in 800L..hardIntroCap) {
                (pickup - 400L).coerceIn(silence, hardIntroCap)
            } else {
                silence.coerceIn(0L, hardIntroCap)
            }
        }
        else -> {
            val pickup = incomingProfile.energeticIntroMs
            val silence = incomingProfile.audibleStartMs
            if (pickup > silence + 400L) {
                (pickup - 300L).coerceIn(silence, hardIntroCap)
            } else {
                silence.coerceIn(0L, hardIntroCap)
            }
        }
    }

    // 2. Effective audible end of outgoing track (trims trailing dead silence when offline tail is known).
    val audibleEndMs = if (outgoingProfile != null && !outgoingProfile.liveObservedOnly) {
        outgoingProfile.audibleEndMs.coerceIn((currentDurationMs - 14_000L).coerceAtLeast(0L), currentDurationMs)
    } else {
        currentDurationMs
    }

    // 3. Target overlap duration adapted to harmonic compatibility & style.
    var overlapMs = when (strategy) {
        SmartTransitionStrategy.BEAT_MATCH_EQ -> {
            // Align overlap to an integer multiple of beats (4 / 8 / 12 / 16 beats) for musical phrasing!
            val bpm = outgoingProfile?.bpm?.coerceIn(68f, 182f) ?: 120f
            val beatMs = 60_000.0 / bpm.toDouble()
            val desiredBeats = when {
                harmonic < 0.45f -> 8
                style == AutoMixStyle.DYNAMIC -> 16
                style == AutoMixStyle.BALANCED -> 12
                else -> 8
            }
            val barAligned = (desiredBeats * beatMs).roundToLong()
            val harmonicCap = if (harmonic < 0.45f) min(maxOverlapMs, 5_500L) else maxOverlapMs
            barAligned.coerceIn(minOverlapMs, harmonicCap)
        }
        SmartTransitionStrategy.PHRASE_FILTER -> {
            val scaled = if (harmonic < 0.45f) (baseOverlapMs * 0.78f).toLong() else baseOverlapMs
            scaled.coerceIn(minOverlapMs, maxOverlapMs)
        }
        SmartTransitionStrategy.NATURAL_BLEND -> {
            min(baseOverlapMs, 5_500L).coerceIn(minOverlapMs, maxOverlapMs)
        }
    }
    overlapMs = min(overlapMs, (currentDurationMs / 3L).coerceAtLeast(minOverlapMs))
    if (nextDurationMs > 0L) {
        overlapMs = min(overlapMs, ((nextDurationMs - inStartMs) / 3L).coerceAtLeast(1_500L))
    }

    // 4. Outgoing trigger position: blend energy decay point + vocal-clash avoidance!
    var outTriggerMs = (audibleEndMs - overlapMs).coerceAtLeast(0L)

    // In BALANCED/DYNAMIC, if offline tail shows an extended quiet outro after singing finishes,
    // pull outTriggerMs slightly earlier onto the natural energy decay (still capped by maxOutroTrimMs).
    if (outgoingProfile != null && !outgoingProfile.liveObservedOnly && style != AutoMixStyle.NATURAL) {
        val dropAnchor = outgoingProfile.energyDropStartMs
        val earliestTrimAnchor = (audibleEndMs - maxOutroTrimMs).coerceAtLeast(0L)
        if (dropAnchor in earliestTrimAnchor until outTriggerMs) {
            val pullWeight = if (style == AutoMixStyle.DYNAMIC) 0.75f else 0.40f
            outTriggerMs = (outTriggerMs - ((outTriggerMs - dropAnchor) * pullWeight).toLong())
                .coerceAtLeast(earliestTrimAnchor)
        }
    }

    // Vocal-clash guard: ensure Track B's first sung phrase enters AFTER Track A's last sung phrase!
    val outLastVocal = outVocals.lastVocalEndMs
    val inFirstVocal = inVocals.firstVocalMs
    if (outLastVocal != null && outLastVocal < currentDurationMs - 1_500L) {
        val inIntroBeforeVocal = if (inFirstVocal != null) (inFirstVocal - inStartMs).coerceAtLeast(0L) else 0L
        val vocalSafeTrigger = (outLastVocal - inIntroBeforeVocal + 350L).coerceAtLeast(0L)
        // Push trigger later if Track B's vocals would collide with Track A's final line.
        if (outTriggerMs < vocalSafeTrigger && vocalSafeTrigger <= audibleEndMs - 2_000L) {
            outTriggerMs = vocalSafeTrigger
        }
        // Conversely, if Track A stops singing very early (long instrumental outro) and style is DYNAMIC/BALANCED,
        // we can step in gracefully ~1.2s after Track A's final lyric.
        val postVocalGrace = if (style == AutoMixStyle.DYNAMIC) 1_200L else 2_500L
        val earliestAfterVocal = (outLastVocal + postVocalGrace - (inIntroBeforeVocal / 2L)).coerceAtLeast(0L)
        val earliestTrimAnchor = (audibleEndMs - maxOutroTrimMs).coerceAtLeast(0L)
        if (style == AutoMixStyle.DYNAMIC && outTriggerMs > earliestAfterVocal && earliestAfterVocal >= earliestTrimAnchor) {
            outTriggerMs = ((outTriggerMs + earliestAfterVocal) / 2L).coerceAtLeast(earliestTrimAnchor)
        }
    }

    // Never let overlap exceed remaining audible audio.
    overlapMs = min(overlapMs, (audibleEndMs - outTriggerMs).coerceAtLeast(1_500L))
    if (outTriggerMs + overlapMs > currentDurationMs) {
        outTriggerMs = (currentDurationMs - overlapMs).coerceAtLeast(0L)
    }

    // 5. Phase-lock snapping when BEAT_MATCH_EQ is active: snap both cue points onto real beats!
    if (strategy == SmartTransitionStrategy.BEAT_MATCH_EQ && outgoingProfile != null && incomingProfile != null) {
        val outBeatPeriodMs = 60_000.0 / outgoingProfile.bpm.coerceIn(68f, 182f)
        val inBeatPeriodMs = 60_000.0 / tempoMatch.effectiveIncomingBpm.coerceIn(68f, 182f)

        // Snap incoming start to nearest strong beat phase >= 0 (within +-half beat).
        val snappedIn = snapTimestampToBeatGrid(inStartMs, incomingProfile.beatPhaseMs, inBeatPeriodMs)
            .coerceIn(0L, hardIntroCap.coerceAtLeast(inStartMs))
        inStartMs = snappedIn

        // Snap outgoing trigger to nearest strong beat phase (keeps overlap inside valid track range).
        val snappedOut = snapTimestampToBeatGrid(outTriggerMs, outgoingProfile.beatPhaseMs, outBeatPeriodMs)
            .coerceIn(0L, (currentDurationMs - minOverlapMs).coerceAtLeast(0L))
        outTriggerMs = snappedOut
        overlapMs = min(overlapMs, (currentDurationMs - outTriggerMs).coerceAtLeast(1_500L))
    }

    // 6. Perceptual loudness matching (RMS dB leveling during overlap).
    val (outGain, inGain) = computeLoudnessMatchGains(outgoingProfile?.rmsDb, incomingProfile?.rmsDb)

    val bassSwapPivot = when (strategy) {
        SmartTransitionStrategy.BEAT_MATCH_EQ -> if (style == AutoMixStyle.DYNAMIC) 0.42f else 0.48f
        SmartTransitionStrategy.PHRASE_FILTER -> 0.50f
        SmartTransitionStrategy.NATURAL_BLEND -> 0.54f
    }

    return SmartTransitionPlan(
        strategy = strategy,
        style = style,
        outTriggerPositionMs = outTriggerMs,
        inStartPositionMs = inStartMs,
        overlapDurationMs = overlapMs.coerceAtLeast(1_500L),
        outgoingSpeedStart = 1f,
        outgoingSpeedEnd = if (strategy == SmartTransitionStrategy.BEAT_MATCH_EQ) tempoMatch.outgoingEndSpeed else 1f,
        incomingSpeedStart = if (strategy == SmartTransitionStrategy.BEAT_MATCH_EQ) tempoMatch.incomingStartSpeed else 1f,
        incomingSpeedEnd = 1f,
        outgoingLoudnessGain = outGain,
        incomingLoudnessGain = inGain,
        bassSwapPivot = bassSwapPivot,
        useSweepFilter = strategy != SmartTransitionStrategy.NATURAL_BLEND,
        sweepIntensity = if (strategy == SmartTransitionStrategy.NATURAL_BLEND) 0.18f else sweepIntensity,
        harmonicScore = harmonic,
        beatConfidence = combinedBeatConf,
        outgoingBpm = outgoingProfile?.bpm?.takeIf { it > 0f },
        incomingBpm = incomingProfile?.bpm?.takeIf { it > 0f },
    )
}

/** Manual Next/Prev/tap smart transition plan (snappy EQ bass swap without warping playback speed). */
internal fun createManualSmartMixPlan(style: AutoMixStyle): SmartTransitionPlan {
    val overlapMs = when (style) {
        AutoMixStyle.NATURAL -> 1_550L
        AutoMixStyle.BALANCED -> 1_900L
        AutoMixStyle.DYNAMIC -> 2_200L
    }
    val sweep = when (style) {
        AutoMixStyle.NATURAL -> 0.25f
        AutoMixStyle.BALANCED -> 0.50f
        AutoMixStyle.DYNAMIC -> 0.78f
    }
    return SmartTransitionPlan(
        strategy = SmartTransitionStrategy.PHRASE_FILTER,
        style = style,
        outTriggerPositionMs = 0L,
        inStartPositionMs = 0L,
        overlapDurationMs = overlapMs,
        bassSwapPivot = 0.44f,
        useSweepFilter = true,
        sweepIntensity = sweep,
    )
}

internal fun snapTimestampToBeatGrid(
    targetMs: Long,
    beatPhaseMs: Long,
    beatPeriodMs: Double,
): Long {
    if (beatPeriodMs < 200.0 || beatPeriodMs > 1_200.0) return targetMs
    val steps = ((targetMs - beatPhaseMs).toDouble() / beatPeriodMs).roundToLong()
    return (beatPhaseMs + (steps * beatPeriodMs).roundToLong()).coerceAtLeast(0L)
}

internal fun computeLoudnessMatchGains(outRmsDb: Float?, inRmsDb: Float?): Pair<Float, Float> {
    if (outRmsDb == null || inRmsDb == null) return 1f to 1f
    if (outRmsDb <= -45f || inRmsDb <= -45f) return 1f to 1f
    val diffDb = (outRmsDb - inRmsDb).coerceIn(-12f, 12f)
    if (abs(diffDb) < 1.2f) return 1f to 1f
    // Split adjustment gently (60% on incoming, 40% on outgoing) so neither track jumps abruptly.
    val inAdjustDb = (diffDb * 0.55f).coerceIn(-4.0f, 3.5f)
    val outAdjustDb = (-diffDb * 0.35f).coerceIn(-3.0f, 2.5f)
    return dbToLoudnessGain(outAdjustDb) to dbToLoudnessGain(inAdjustDb)
}

/**
 * Evaluates per-deck volume, 3-band EQ / Bass Swap, sweep filter cutoffs, loudness trim, and
 * playback speed at normalized overlap progress `progress in 0..1`.
 */
internal fun evaluateSmartMixFrame(
    plan: SmartTransitionPlan,
    progress: Float,
): SmartMixFramePair {
    val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 1f
    val pivot = plan.bassSwapPivot.coerceIn(0.28f, 0.72f)

    // Smooth S-curve helper (cubic Hermite smoothstep).
    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // 1. Macro equal-power volume envelope (clean 1->0 and 0->1).
    val outVol = cos(p.toDouble() * (PI / 2.0)).toFloat().coerceIn(0f, 1f)
    val inVol = sin(p.toDouble() * (PI / 2.0)).toFloat().coerceIn(0f, 1f)

    // 2. 3-band DJ Isolator / Bass Swap:
    //    - Outgoing holds low-end until [pivot - 0.14], then smoothly yields bass by [pivot + 0.10].
    //    - Incoming enters bass-light (0.14..0.28) and swells bass crisply right on the swap pivot!
    val bassDropDepth = when (plan.strategy) {
        SmartTransitionStrategy.BEAT_MATCH_EQ -> 0.94f
        SmartTransitionStrategy.PHRASE_FILTER -> 0.80f
        SmartTransitionStrategy.NATURAL_BLEND -> 0.45f
    }
    val outBassCut = smoothstep(pivot - 0.14f, pivot + 0.10f, p)
    val outLowGain = (1f - bassDropDepth * outBassCut).coerceIn(0.05f, 1f)

    val inBassFloor = (1f - bassDropDepth * 0.90f).coerceIn(0.10f, 0.70f)
    val inBassRise = smoothstep(pivot - 0.08f, pivot + 0.14f, p)
    val inLowGain = (inBassFloor + (1f - inBassFloor) * inBassRise).coerceIn(0.10f, 1f)

    // Midrange anti-mud scoop: when two tracks have clashing harmony, scoop overlapping mids slightly more.
    val midOverlapDip = if (plan.harmonicScore < 0.45f) 0.28f else 0.14f
    val bell = sin(p.toDouble() * PI).toFloat() // 0 at edges, 1 at center
    val outMidGain = (1f - midOverlapDip * bell - 0.18f * smoothstep(0.55f, 1f, p)).coerceIn(0.55f, 1f)
    val inMidGain = (1f - midOverlapDip * 0.7f * bell).coerceIn(0.65f, 1f)

    // Highs stay open and airy so hi-hats / reverb glide gracefully.
    val outHighGain = (1f - 0.12f * smoothstep(0.65f, 1f, p)).coerceIn(0.80f, 1f)
    val inHighGain = (0.78f + 0.22f * smoothstep(0f, 0.35f, p)).coerceIn(0.75f, 1f)

    // 3. Optional DJ Sweep Filter (exponential frequency glide for musical ear response):
    //    - Outgoing HPF sweeps upward (20 Hz -> 220..680 Hz) clearing low-mid congestion as Track A exits.
    //    - Incoming LPF opens smoothly (2.4..5.5 kHz -> 20 kHz) over first 48% so Track B blooms cleanly.
    val outHpfHz = if (plan.useSweepFilter && plan.sweepIntensity > 0.05f) {
        val maxHpf = 20f + 640f * plan.sweepIntensity
        val sweepT = smoothstep(0.20f, 0.96f, p)
        expLogLerp(SmartMixDspState.NEUTRAL_HPF_HZ, maxHpf, sweepT)
    } else {
        SmartMixDspState.NEUTRAL_HPF_HZ
    }
    val inLpfHz = if (plan.useSweepFilter && plan.sweepIntensity > 0.05f) {
        val startLpf = (7_200f - 4_600f * plan.sweepIntensity).coerceIn(2_200f, 9_000f)
        val openT = smoothstep(0f, 0.52f, p)
        expLogLerp(startLpf, SmartMixDspState.NEUTRAL_LPF_HZ, openT)
    } else {
        SmartMixDspState.NEUTRAL_LPF_HZ
    }

    // 4. Loudness gain trim: smoothly ramps in at start and relaxes incoming back toward 1.0 near end
    //    so post-transition mastering stays faithful to the song.
    val outLoud = 1f + (plan.outgoingLoudnessGain - 1f) * smoothstep(0f, 0.25f, p)
    val inLoud = plan.incomingLoudnessGain + (1f - plan.incomingLoudnessGain) * smoothstep(0.72f, 1f, p)

    // 5. Smooth tempo envelope (only active when BEAT_MATCH_EQ matched BPM):
    //    - Outgoing nudges gently from 1.0 -> outgoingSpeedEnd.
    //    - Incoming enters beat-locked at incomingSpeedStart, holds lock through the Bass Swap pivot,
    //      then glides imperceptibly back to 1.0 by p = 1.0!
    val outSpeed = plan.outgoingSpeedStart + (plan.outgoingSpeedEnd - plan.outgoingSpeedStart) * smoothstep(0f, 0.60f, p)
    val inSpeed = plan.incomingSpeedStart + (plan.incomingSpeedEnd - plan.incomingSpeedStart) * smoothstep(pivot, 1f, p)

    val outDsp = SmartMixDspState(
        loudnessGain = outLoud,
        lowGain = outLowGain,
        midGain = outMidGain,
        highGain = outHighGain,
        highPassHz = outHpfHz,
        lowPassHz = SmartMixDspState.NEUTRAL_LPF_HZ,
    )
    // At exact end (p >= 0.999f) snap incoming cleanly to NEUTRAL so zero-math bypass engages immediately.
    val inDsp = if (p >= 0.999f) {
        SmartMixDspState.NEUTRAL
    } else {
        SmartMixDspState(
            loudnessGain = inLoud,
            lowGain = inLowGain,
            midGain = inMidGain,
            highGain = inHighGain,
            highPassHz = SmartMixDspState.NEUTRAL_HPF_HZ,
            lowPassHz = inLpfHz,
        )
    }

    return SmartMixFramePair(
        outgoing = SmartMixDeckFrame(volume = outVol, dsp = outDsp, playbackSpeed = outSpeed),
        incoming = SmartMixDeckFrame(volume = inVol, dsp = inDsp, playbackSpeed = if (p >= 0.999f) 1f else inSpeed),
    )
}

private fun expLogLerp(startHz: Float, endHz: Float, t: Float): Float {
    val clampedT = t.coerceIn(0f, 1f)
    if (clampedT <= 0f) return startHz
    if (clampedT >= 1f) return endHz
    val a = ln(startHz.coerceAtLeast(1f).toDouble())
    val b = ln(endHz.coerceAtLeast(1f).toDouble())
    return exp(a + (b - a) * clampedT.toDouble()).toFloat()
}
