package com.songguomusic.app.player.fusion

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class PickupMixTest {
    private val rate = TransitionEngine.RATE
    private val outgoing = Tempo(120.0, .82, .10)
    private val incoming = Tempo(87.0, .94, .15)
    private val uncertain = Tempo(0.0, 0.0, 0.0)

    private fun tones(seconds: Int, hz: Int, envelope: (Double) -> Double): FloatArray {
        val pcm = FloatArray(rate * seconds * 2)
        for (frame in 0 until rate * seconds) {
            val t = frame.toDouble() / rate
            val tone = (sin(t * hz * 2 * PI) * envelope(t)).toFloat()
            pcm[2 * frame] = tone
            pcm[2 * frame + 1] = -tone
        }
        return pcm
    }

    private fun tail() = tones(12, 300) {
        when {
            it < 9.5 -> .20
            it < 9.8 -> .002
            else -> 0.0
        }
    }

    private fun head(weak: Boolean) = tones(8, 500) {
        when {
            it < .15 -> 0.0
            weak && it < .65 -> .020
            else -> .24
        }
    }

    @Test fun differentMetersUseOriginalSpeedAndResumeAtFirstUnmixedFrame() {
        val a = tail()
        val b = head(false)
        val outro = checkNotNull(PickupMix.outro(a, outgoing))
        val p = checkNotNull(PickupMix.plan(a, b, outro, incoming))
        assertTrue(p.pickup)
        val clip = PickupMix.render(a,b,p)
        assertEquals(4, clip.splitBeat)
        assertEquals(incoming.bpm, clip.bpmA, 0.0)
        assertEquals(clip.bpmA, clip.bpmB, 0.0)
        val time = FusionTimeline(
            (clip.startSecA * 1e6).toLong(), 12_000_000L, (clip.endSecB * 1e6).toLong(),
            clip.samples.size * 1_000_000L / 96_000L, clip.bpmA, clip.bpmB, clip.splitBeat,
        )
        assertTrue(time.valid)
        assertTrue(time.savedUs > 2_000_000)
        val start = (clip.startSecA * rate).roundToInt() * 2
        val resume = (clip.endSecB * rate).roundToInt() * 2
        val x = clip.samples
        for (i in 0 until rate step 5) {
            assertEquals(a[start + i], x[i], 0f)
            assertEquals(b[resume - 1 - i], x[x.lastIndex - i], 0f)
        }
        // The last faint stereo samples are not treated as silence. The
        // incoming one is deliberately in a different phase and frequency.
        val i = rate * 97 / 10 + 17
        val offset = i - start / 2
        val sourceB = resume / 2 - (x.size / 2 - offset)
        assertTrue(abs(a[2*i]) > .0001f)
        assertEquals(a[2*i] + b[2*sourceB], x[2*offset], 1e-6f)
        assertEquals(-x[2*offset], x[2*offset+1], 0f)
    }

    @Test fun allowsQuietPickupWithoutIncomingPulseAndOnlyLiftsTheWeakBeginning() {
        val a = tail()
        val b = head(true)
        val out = checkNotNull(PickupMix.outro(a, outgoing))
        val p = checkNotNull(PickupMix.plan(a,b,out,uncertain))
        val clip = PickupMix.render(a,b,p)
        val resume = (clip.endSecB * rate).roundToInt()
        val pos = rate * 55 / 100 + 24
        val i = clip.samples.size / 2 - (resume - pos)
        assertTrue(clip.samples[2*i] / b[2*pos] in 1.05f..1.401f)
        assertEquals(b[2*resume-1], clip.samples.last(), 0f)
        assertNull(PickupMix.plan(a,head(false),out,uncertain))
        assertNull(PickupMix.plan(a,b,checkNotNull(PickupMix.outro(a,uncertain)),uncertain))
    }

    @Test fun fallingBackFromAnIncompatibleTempoStillProtectsThePickup() {
        val a = tail()
        val b = head(true)
        // The outgoing grid was measured with confidence, but the next
        // recording has a quiet upbeat and no clear pulse.
        val out = TransitionEngine.Outro(120.0,9.6,short=true,confidence=.88)
        val plan = TransitionEngine.analyze(a,b,out)
        assertTrue(plan.smart)
        assertTrue(plan.pickup)
        assertTrue(PhraseMix.available(a,b,plan))
        assertEquals(4,PhraseMix.render(a,b,plan).splitBeat)
        assertFalse(TransitionEngine.analyze(a,b,out.copy(confidence=.21)).smart)
    }

    @Test fun rejectsShortPaddingVeryLateQuietSoundAndSilence() {
        val a = tail()
        assertNull(PickupMix.outro(a.copyOf(10 * rate * 2), outgoing))
        a.fill(.0009f, 11 * rate * 2, 11 * rate * 2 + 1024)
        assertNull(PickupMix.outro(a, outgoing))
        a.fill(0f)
        assertNull(PickupMix.outro(a, outgoing))
    }

    @Test fun rejectsOffGridLoudEntryMissingHeadAndInvalidGeometry() {
        val a = tail()
        val b = head(false)
        val out = checkNotNull(PickupMix.outro(a, outgoing))
        assertNull(PickupMix.plan(a,b,out,incoming.copy(phaseSec = .43)))
        assertNull(PickupMix.plan(a,FloatArray(b.size),out,incoming))
        val p = checkNotNull(PickupMix.plan(a,b,out,incoming))
        assertFalse(PickupMix.available(a,b,p.copy(firstFrame = Int.MAX_VALUE)))
        assertFalse(PickupMix.available(a,b,p.copy(cueSec = Double.NaN)))
        assertFalse(PickupMix.available(a,b,p.copy(bpmA = 0.0)))
        assertFalse(PickupMix.available(a,b.copyOf(1000),p))
    }
}
