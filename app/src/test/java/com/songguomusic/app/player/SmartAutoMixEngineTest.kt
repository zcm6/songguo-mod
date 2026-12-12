package com.songguomusic.app.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.LyricLine
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.AutoMixStyle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class SmartAutoMixEngineTest {

    private fun song(
        id: Long,
        album: String = "Album-$id",
        albumId: Long = id,
        artist: String = "Artist $id",
        durationMs: Long = 200_000L,
    ) = Song(
        id = id,
        title = "Track $id",
        artist = artist,
        album = album,
        albumId = albumId,
        durationMs = durationMs,
        path = "/music/track_$id.flac",
        dateAddedSec = 0L,
        track = id.toInt(),
        source = MusicSource.LOCAL,
    )

    private fun synthesizeRhythmicTrack(
        sampleRate: Int = 11_025,
        totalSeconds: Float = 18f,
        leadingSilenceSec: Float = 2.0f,
        trailingSilenceSec: Float = 2.0f,
        bpm: Float = 124f,
    ): FloatArray {
        val totalSamples = (sampleRate * totalSeconds).toInt()
        val out = FloatArray(totalSamples)
        val startSample = (sampleRate * leadingSilenceSec).toInt()
        val endSample = (sampleRate * (totalSeconds - trailingSilenceSec)).toInt().coerceAtMost(totalSamples)
        val beatPeriodSamples = sampleRate * 60.0 / bpm.toDouble()
        for (i in startSample until endSample) {
            val t = i.toDouble() / sampleRate.toDouble()
            // C-major triad harmonic bed (C4=261.63, E4=329.63, G4=392.00)
            val chord = (0.14 * sin(2.0 * PI * 261.6256 * t) +
                0.11 * sin(2.0 * PI * 329.6276 * t) +
                0.12 * sin(2.0 * PI * 391.9954 * t)).toFloat()
            // Tight 75 Hz kick impulse right on every beat
            val beatOffset = (i - startSample) % beatPeriodSamples
            val kickT = beatOffset / sampleRate.toDouble()
            val kick = if (kickT < 0.14) {
                (0.65 * exp(-kickT * 26.0) * sin(2.0 * PI * (65.0 + 95.0 * exp(-kickT * 30.0)) * kickT)).toFloat()
            } else {
                0f
            }
            out[i] = (chord + kick).coerceIn(-0.98f, 0.98f)
        }
        return out
    }

    @Test
    fun analyzeAudioWindowPcmDetectsBpmSilenceBoundsAndHarmonicKey() {
        val sr = 11_025
        val pcm = synthesizeRhythmicTrack(
            sampleRate = sr,
            totalSeconds = 18f,
            leadingSilenceSec = 2.0f,
            trailingSilenceSec = 2.5f,
            bpm = 124f,
        )
        val profile = analyzeAudioWindowPcm(
            mono = pcm,
            sampleRate = sr,
            windowStartMs = 0L,
            trackDurationMs = 18_000L,
            isHeadWindow = true,
        )
        assertTrue("Expected BPM near 124, got ${profile.bpm}", abs(profile.bpm - 124f) <= 2.5f)
        assertTrue("Expected strong beat confidence, got ${profile.beatConfidence}", profile.beatConfidence >= 0.50f)
        assertTrue("Expected audible start near 2000ms, got ${profile.audibleStartMs}", profile.audibleStartMs in 1_850L..2_200L)
        assertTrue("Expected audible end near 15500ms, got ${profile.audibleEndMs}", profile.audibleEndMs in 15_200L..15_800L)
        assertTrue("Expected confident key detection, got conf=${profile.keyConfidence}", profile.keyConfidence >= 0.35f)
        assertEquals("C major / A minor share Camelot 8", 8, profile.camelotNumber)
    }

    @Test
    fun analyzeAudioWindowPcmAssignsLowBeatConfidenceToAmbientDrone() {
        val sr = 11_025
        val total = sr * 14
        val drone = FloatArray(total) { i ->
            val t = i.toDouble() / sr.toDouble()
            (0.25 * sin(2.0 * PI * 220.0 * t) + 0.15 * sin(2.0 * PI * 330.0 * t)).toFloat()
        }
        val profile = analyzeAudioWindowPcm(
            mono = drone,
            sampleRate = sr,
            windowStartMs = 0L,
            trackDurationMs = 14_000L,
            isHeadWindow = false,
        )
        assertTrue("Ambient drone must have low beat confidence, got ${profile.beatConfidence}", profile.beatConfidence < 0.35f)
    }

    @Test
    fun camelotWheelHarmonicScoringAndOctaveTempoMatchingWorkAccurately() {
        fun keyProfile(camelot: Int, major: Boolean) = TrackEdgeProfile(
            windowStartMs = 0L, windowEndMs = 20_000L, trackDurationMs = 200_000L,
            audibleStartMs = 0L, audibleEndMs = 200_000L, energeticIntroMs = 0L,
            energyDropStartMs = 190_000L, rmsDb = -12f, bpm = 120f, beatConfidence = 0.8f,
            beatPhaseMs = 0L, keyIndex = 0, isMajor = major, keyConfidence = 0.8f,
            camelotNumber = camelot,
        )
        assertEquals(1.0f, camelotCompatibility(keyProfile(8, true), keyProfile(8, true)), 1e-4f)
        assertEquals(0.95f, camelotCompatibility(keyProfile(8, true), keyProfile(8, false)), 1e-4f)
        assertEquals(0.90f, camelotCompatibility(keyProfile(12, true), keyProfile(1, true)), 1e-4f)
        assertTrue(camelotCompatibility(keyProfile(8, true), keyProfile(2, true)) < 0.35f)

        val close = matchTempoForTransition(120f, 125f, maxStretchRatio = 0.06f)
        assertTrue(close.compatible)
        assertTrue(close.incomingStartSpeed in 0.94f..1.00f)

        // Half/double-time equivalence: 70 BPM <-> 140 BPM locks cleanly at ~1.0x!
        val octave = matchTempoForTransition(140f, 70f, maxStretchRatio = 0.06f)
        assertTrue(octave.compatible)
        assertEquals(1.0f, octave.incomingStartSpeed, 0.01f)

        val far = matchTempoForTransition(90f, 130f, maxStretchRatio = 0.06f)
        assertFalse(far.compatible)
    }

    @Test
    fun planSmartTransitionRespectsStylesVocalBoundariesAndSameAlbumContinuity() {
        val trackA = song(1, album = "Album A", albumId = 10L, artist = "Same Artist", durationMs = 200_000L)
        val trackA2 = song(2, album = "Album A", albumId = 10L, artist = "Same Artist", durationMs = 200_000L)
        val trackB = song(3, album = "Album B", albumId = 20L, artist = "Other Artist", durationMs = 210_000L)

        // Consecutive tracks in the same album MUST remain gapless (null plan).
        assertNull(
            planSmartTransition(
                style = AutoMixStyle.BALANCED,
                currentSong = trackA,
                nextSong = trackA2,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                currentDurationMs = 200_000L,
                nextDurationMs = 200_000L,
                outgoingProfile = null,
                incomingProfile = null,
                outgoingLyrics = null,
                incomingLyrics = null,
                sleepWaitingForTrackEnd = false,
            ),
        )

        val outProf = TrackEdgeProfile(
            windowStartMs = 170_000L, windowEndMs = 200_000L, trackDurationMs = 200_000L,
            audibleStartMs = 170_000L, audibleEndMs = 198_500L, energeticIntroMs = 170_000L,
            energyDropStartMs = 188_000L, rmsDb = -10f, bpm = 122f, beatConfidence = 0.82f,
            beatPhaseMs = 170_200L, keyIndex = 0, isMajor = true, keyConfidence = 0.78f,
            camelotNumber = 8,
        )
        val inProf = TrackEdgeProfile(
            windowStartMs = 0L, windowEndMs = 30_000L, trackDurationMs = 210_000L,
            audibleStartMs = 1_400L, audibleEndMs = 30_000L, energeticIntroMs = 3_800L,
            energyDropStartMs = 25_000L, rmsDb = -15f, bpm = 126f, beatConfidence = 0.80f,
            beatPhaseMs = 1_450L, keyIndex = 9, isMajor = false, keyConfidence = 0.75f,
            camelotNumber = 8,
        )

        val naturalPlan = planSmartTransition(
            style = AutoMixStyle.NATURAL,
            currentSong = trackA, nextSong = trackB, playMode = PlayMode.LIST_LOOP,
            currentIndex = 0, nextIndex = 1, currentDurationMs = 200_000L, nextDurationMs = 210_000L,
            outgoingProfile = outProf, incomingProfile = inProf,
            outgoingLyrics = null, incomingLyrics = null, sleepWaitingForTrackEnd = false,
        )
        val balancedPlan = planSmartTransition(
            style = AutoMixStyle.BALANCED,
            currentSong = trackA, nextSong = trackB, playMode = PlayMode.LIST_LOOP,
            currentIndex = 0, nextIndex = 1, currentDurationMs = 200_000L, nextDurationMs = 210_000L,
            outgoingProfile = outProf, incomingProfile = inProf,
            outgoingLyrics = null, incomingLyrics = null, sleepWaitingForTrackEnd = false,
        )
        val dynamicPlan = planSmartTransition(
            style = AutoMixStyle.DYNAMIC,
            currentSong = trackA, nextSong = trackB, playMode = PlayMode.LIST_LOOP,
            currentIndex = 0, nextIndex = 1, currentDurationMs = 200_000L, nextDurationMs = 210_000L,
            outgoingProfile = outProf, incomingProfile = inProf,
            outgoingLyrics = null, incomingLyrics = null, sleepWaitingForTrackEnd = false,
        )
        assertNotNull(naturalPlan)
        assertNotNull(balancedPlan)
        assertNotNull(dynamicPlan)

        // 122 vs 126 BPM (~3.2%): NATURAL (3% cap) stays gentle without warping, BALANCED & DYNAMIC beat-match!
        assertEquals(SmartTransitionStrategy.NATURAL_BLEND, naturalPlan!!.strategy)
        assertEquals(SmartTransitionStrategy.BEAT_MATCH_EQ, balancedPlan!!.strategy)
        assertEquals(SmartTransitionStrategy.BEAT_MATCH_EQ, dynamicPlan!!.strategy)
        assertTrue(dynamicPlan.sweepIntensity > balancedPlan.sweepIntensity)
        // Louder track A (-10 dB) vs quieter track B (-15 dB) boosts incoming loudness smoothly.
        assertTrue(balancedPlan.incomingLoudnessGain > 1.05f)
        assertTrue(balancedPlan.outgoingLoudnessGain < 0.98f)

        // Vocal-clash guard: credits ignored; Track A sings until 194_500ms, Track B sings at 2_000ms.
        val outLyrics = LyricDocument(
            lines = listOf(
                LyricLine(0L, "作词：测试"),
                LyricLine(191_000L, "最后一句歌词", durationMs = 3_500L),
            ),
        )
        val inLyrics = LyricDocument(
            lines = listOf(
                LyricLine(500L, "作曲：测试"),
                LyricLine(2_000L, "第一句开唱", durationMs = 3_000L),
            ),
        )
        val outBounds = extractVocalBoundaries(outLyrics, 200_000L)
        val inBounds = extractVocalBoundaries(inLyrics, 210_000L)
        assertEquals(194_500L, outBounds.lastVocalEndMs)
        assertEquals(2_000L, inBounds.firstVocalMs)

        val vocalGuarded = planSmartTransition(
            style = AutoMixStyle.BALANCED,
            currentSong = trackA, nextSong = trackB, playMode = PlayMode.LIST_LOOP,
            currentIndex = 0, nextIndex = 1, currentDurationMs = 200_000L, nextDurationMs = 210_000L,
            outgoingProfile = outProf.copy(beatConfidence = 0.2f),
            incomingProfile = inProf.copy(beatConfidence = 0.2f),
            outgoingLyrics = outLyrics, incomingLyrics = inLyrics, sleepWaitingForTrackEnd = false,
        )!!
        val incomingFirstVocalWallMs = vocalGuarded.outTriggerPositionMs +
            (inBounds.firstVocalMs!! - vocalGuarded.inStartPositionMs).coerceAtLeast(0L)
        assertTrue(
            "Expected Track B vocal ($incomingFirstVocalWallMs) to land after Track A vocal (${outBounds.lastVocalEndMs})",
            incomingFirstVocalWallMs >= outBounds.lastVocalEndMs!!,
        )
    }

    @Test
    fun evaluateSmartMixFramePerformsCleanBassSwapAndEndsAtExactNeutral() {
        val plan = SmartTransitionPlan(
            strategy = SmartTransitionStrategy.BEAT_MATCH_EQ,
            style = AutoMixStyle.BALANCED,
            outTriggerPositionMs = 190_000L,
            inStartPositionMs = 1_200L,
            overlapDurationMs = 6_400L,
            outgoingSpeedStart = 1f,
            outgoingSpeedEnd = 1.01f,
            incomingSpeedStart = 0.96f,
            incomingSpeedEnd = 1f,
            outgoingLoudnessGain = 0.92f,
            incomingLoudnessGain = 1.18f,
            bassSwapPivot = 0.48f,
            useSweepFilter = true,
            sweepIntensity = 0.6f,
        )
        val start = evaluateSmartMixFrame(plan, 0f)
        assertEquals(1f, start.outgoing.volume, 1e-4f)
        assertEquals(0f, start.incoming.volume, 1e-4f)
        assertTrue("Incoming starts bass-light before pivot", start.incoming.dsp.lowGain < 0.25f)
        assertEquals(0.96f, start.incoming.playbackSpeed, 1e-4f)

        val afterPivot = evaluateSmartMixFrame(plan, 0.72f)
        assertTrue("Outgoing drops bass after pivot", afterPivot.outgoing.dsp.lowGain < 0.15f)
        assertTrue("Incoming owns bass after pivot", afterPivot.incoming.dsp.lowGain > 0.95f)
        assertTrue("Outgoing HPF sweeps upward", afterPivot.outgoing.dsp.highPassHz > 120f)

        val end = evaluateSmartMixFrame(plan, 1f)
        assertEquals(0f, end.outgoing.volume, 1e-4f)
        assertEquals(1f, end.incoming.volume, 1e-4f)
        assertTrue("Incoming must end strictly neutral for zero-math bypass", end.incoming.dsp.isNeutral)
        assertEquals(1f, end.incoming.playbackSpeed, 1e-4f)
    }

    @Test
    fun smartMixAudioProcessorAttenuatesLowBandCleanlyAndTracksLiveTail() {
        val tracker = LiveTailAcousticTracker().apply { enabled = true }
        val processor = SmartMixAudioProcessor(
            isActiveDeck = { true },
            liveTailTracker = tracker,
            currentMediaKey = { "song-live-1" },
        )
        val format = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        @Suppress("DEPRECATION")
        processor.flush()

        fun processTone(freqHz: Double, frames: Int): Pair<Float, Float> {
            val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
            var inSq = 0.0
            for (i in 0 until frames) {
                val s = (0.5 * sin(2.0 * PI * freqHz * i / 44_100.0)).toFloat()
                val pcm = (s * 32767f).toInt().toShort()
                buf.putShort(pcm).putShort(pcm)
                inSq += s * s
            }
            buf.flip()
            processor.queueInput(buf)
            val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)
            var outSq = 0.0
            var count = 0
            while (out.remaining() >= 4) {
                val l = out.short.toFloat() / 32768f
                out.short
                outSq += l * l
                count++
            }
            return sqrt(inSq / frames).toFloat() to sqrt(outSq / count.coerceAtLeast(1)).toFloat()
        }

        // Neutral passthrough must preserve amplitude cleanly.
        val (inNeutral, outNeutral) = processTone(80.0, 8192)
        assertEquals(inNeutral, outNeutral, 0.01f)

        // Apply DJ Bass Cut (lowGain = 0.05) + HPF 320 Hz: 70 Hz bass drops dramatically while 1800 Hz stays strong!
        processor.setDspState(SmartMixDspState(lowGain = 0.05f, highPassHz = 320f))
        // Prime smoother + filter state.
        processTone(70.0, 4096)
        val (inBass, outBass) = processTone(70.0, 8192)
        assertTrue("70 Hz bass must attenuate strongly (in=$inBass, out=$outBass)", outBass < inBass * 0.25f)

        processor.setDspState(SmartMixDspState(lowGain = 0.05f, highPassHz = SmartMixDspState.NEUTRAL_HPF_HZ))
        processTone(1800.0, 4096)
        val (inMid, outMid) = processTone(1800.0, 8192)
        assertTrue("1800 Hz mid must stay intact during bass cut (in=$inMid, out=$outMid)", outMid > inMid * 0.80f)

        // Feed >= 5 seconds of rhythmic PCM into tracker and verify live snapshot works!
        val rhythmic = synthesizeRhythmicTrack(sampleRate = 11_025, totalSeconds = 8f, leadingSilenceSec = 0f, trailingSilenceSec = 0f, bpm = 120f)
        tracker.reset("song-live-2")
        tracker.offerMonoSamples("song-live-2", 11_025, rhythmic, rhythmic.size)
        val liveSnap = tracker.snapshotTailProfile("song-live-2", currentPositionMs = 180_000L, durationMs = 200_000L)
        assertNotNull(liveSnap)
        assertTrue(liveSnap!!.liveObservedOnly)
        assertTrue("Live tracker should detect ~120 BPM, got ${liveSnap.bpm}", abs(liveSnap.bpm - 120f) <= 3.0f)
    }
}
