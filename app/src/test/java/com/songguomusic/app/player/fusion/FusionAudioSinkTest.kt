package com.songguomusic.app.player.fusion

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FusionAudioSinkTest {
    private val port = FusionPort()
    private var clock = 0L
    private var blockOnce = false
    private val writes = mutableListOf<Pair<Long, Int>>()
    private var firstSample = 0
    private val output = Proxy.newProxyInstance(
        AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java),
    ) { _, method, args ->
        when (method.name) {
            "configure", "flush", "setOutputStreamOffsetUs", "handleDiscontinuity" -> Unit
            "getCurrentPositionUs" -> clock
            "handleBuffer" -> {
                val b = args!![0] as ByteBuffer
                firstSample = b.getShort(b.position()).toInt()
                val n = if (blockOnce) 4 else b.remaining()
                writes.add((args[1] as Long) to n)
                b.position(b.position() + n)
                (!blockOnce).also { blockOnce = false }
            }
            else -> error("Unexpected call " + method.name)
        }
    } as AudioSink
    private val pcm = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setChannelCount(2).setSampleRate(48000).setPcmEncoding(C.ENCODING_PCM_16BIT).build()
    private val sink = FusionAudioSink(output, port).apply {
        configure(AudioSink.AudioSinkConfig.Builder(pcm).build())
    }

    private fun input(ms: Int) =
        ByteBuffer.allocateDirect(ms * 48 * 4).order(ByteOrder.nativeOrder())

    // At 120 BPM: A's last 16 seconds become 12, B's first 8 become 4.
    private fun arm() {
        val t = FusionTimeline(1_000_000, 17_000_000, 8_000_000, 16_000_000, 120.0, 120.0)
        assertTrue(t.valid)
        port.offered.set(FusionOffer(t, FloatArray(16 * 48000 * 2) { .5f }))
    }

    @Test fun nativeBridgeAdvancesTrackOnceAtMeasuredSplitAndReturnsDry() {
        val t = FusionTimeline(20_000_000L, 24_000_000L, 4_000_000L, 5_000_000L,
            0.0, 0.0, 0, nativeSplitUs = 2_350_000L)
        port.offered.set(FusionOffer(t, FloatArray(5 * 96_000) { .2f }))
        repeat(80) { i -> assertTrue(sink.handleBuffer(input(100), 20_000_000L + i * 100_000L, 1)) }
        assertEquals(5 * 48_000 * 4, writes.sumOf { it.second })
        clock = 22_349_999L
        assertEquals(clock, sink.getCurrentPositionUs(false))
        clock++
        assertEquals(25_350_000L, sink.getCurrentPositionUs(false))
        assertTrue(port.mixing)
        clock = 25_000_000L
        assertEquals(28_000_000L, sink.getCurrentPositionUs(false))
        assertEquals(1, port.joins)
        assertFalse(port.mixing)
        assertTrue(sink.handleBuffer(input(100), 28_000_000L, 1))
        assertEquals(25_000_000L, writes.last().first)
    }

    @Test fun retryDrainsOnlyRemainingPcmAndFlushRestoresOriginalClock() {
        arm()
        val original = input(100)
        blockOnce = true
        assertFalse(sink.handleBuffer(original, 1_000_000, 1))
        assertEquals(0, original.position())
        assertTrue(sink.handleBuffer(original, 1_000_000, 1))
        assertFalse(original.hasRemaining())
        assertEquals(listOf(1_000_000L to 4, 1_000_000L to (75 * 48 * 4 - 4)), writes)
        assertEquals(16384, firstSample)
        sink.flush()
        assertFalse(port.mixing)
        assertTrue(sink.handleBuffer(input(100), 2_000_000, 1))
        assertEquals(2_000_000L to (100 * 48 * 4), writes.last())
        assertEquals(0, firstSample)
        assertEquals(0, port.joins)
    }

    @Test fun enteringEightSecondsLateDoesNotReplayTheRampOrIntro() {
        arm()
        assertTrue(sink.handleBuffer(input(8000), 9_000_000, 1))
        assertEquals(8000L, port.enteredMs)
        assertEquals(0, firstSample)
        assertEquals(9_000_000L to (4000 * 48 * 4), writes.last())
        clock = 9_500_000
        assertEquals(clock, sink.getCurrentPositionUs(false))
        sink.setOutputStreamOffsetUs(17_000_000)
        assertTrue(sink.handleBuffer(input(8000), 17_000_000, 1))
        assertEquals(16384, firstSample)
        clock = 13_000_000
        assertEquals(21_000_000L, sink.getCurrentPositionUs(false))
        clock = 17_000_000
        assertEquals(25_000_000L, sink.getCurrentPositionUs(false))
        assertEquals(1, port.joins)
    }

    @Test fun twoConsecutiveJoinsCarryDebtExactlyOnceOnOneSink() {
        for (i in 0L..1L) {
            val origin = i * 25_000_000L
            val debt = i * 8_000_000L
            val t = FusionTimeline(9_000_000, 25_000_000, 8_000_000, 16_000_000, 120.0, 120.0)
            port.offered.set(FusionOffer(t, FloatArray(16 * 48000 * 2) { .42f }))
            assertTrue(sink.handleBuffer(input(16000), origin + t.startUs, 1))
            assertEquals(origin + t.startUs - debt, writes.last().first)
            sink.setOutputStreamOffsetUs(origin + t.durationUs)
            assertTrue(sink.handleBuffer(input(8000), origin + t.durationUs, 1))
            clock = origin + t.startUs + t.lengthUs - debt
            assertEquals(origin + t.durationUs + t.resumeUs, sink.getCurrentPositionUs(false))
            assertEquals(i.toInt()+1, port.joins)
            assertFalse(port.mixing)
        }
    }

    @Test fun lateOfferWaitsForRetryAndCannotStealTheLastHalfSecond() {
        val raw = input(100)
        blockOnce = true
        assertFalse(sink.handleBuffer(raw, 9_000_000, 1))
        arm()
        assertTrue(sink.handleBuffer(raw, 9_000_000, 1))
        assertFalse(port.mixing)
        assertTrue(sink.handleBuffer(input(100), 12_500_000, 1))
        assertFalse(port.mixing)
        assertEquals("late", port.state)
        assertEquals(0, port.joins)
    }

    @Test fun unexpectedTrimCancelsBufferedMixAndReturnsToDecoderClock() {
        arm()
        assertTrue(sink.handleBuffer(input(100), 1_000_000, 1))
        assertTrue(port.mixing)
        val trimmed = pcm.buildUpon().setEncoderDelay(1024).build()
        sink.configure(AudioSink.AudioSinkConfig.Builder(trimmed).build())
        assertFalse(port.mixing)
        assertFalse(port.playable)
        clock = 19_000_000
        assertEquals(clock, sink.getCurrentPositionUs(false))
        assertTrue(sink.handleBuffer(input(100), clock, 1))
        assertEquals(clock to (100 * 48 * 4), writes.last())
        assertEquals(0, port.joins)
    }

    @Test fun joinOnceWhenAudibleThenPassOriginalPcmWithShiftedTimestamp() {
        arm()
        assertTrue(sink.handleBuffer(input(100), 0, 1))
        assertEquals(0, firstSample)
        assertTrue(sink.handleBuffer(input(16000), 1_000_000, 1))
        sink.setOutputStreamOffsetUs(17_000_000)
        assertTrue(sink.handleBuffer(input(8000), 17_000_000, 1))
        assertEquals(13_000_000L to (4 * 48000 * 4), writes.last())
        assertTrue(port.mixing)
        assertEquals(0, port.joins)
        clock = 17_000_000
        repeat(2) { assertEquals(25_000_000L, sink.getCurrentPositionUs(false)) }
        assertEquals(1, port.joins)
        assertFalse(port.mixing)
        assertTrue(sink.handleBuffer(input(100), 25_000_000, 1))
        assertEquals(17_000_000L to (100 * 48 * 4), writes.last())
        assertEquals(0, firstSample)
        sink.flush()
        assertEquals(clock, sink.getCurrentPositionUs(false))
    }

    @Test fun tempoRampUsesOneFrameClockAcrossCodecPacketsAndMidBridgeSeeks() {
        val t = FusionTimeline(1_000_000, 26_000_000, 10_000_000, 21_215_479, 85.0, 96.0)
        assertTrue(t.valid)
        val source = FloatArray(2 * (t.lengthUs * .048).roundToInt()) {
            ((it / 2) % 113 - 56) / 64f
        }
        val packet = ByteBuffer.allocateDirect(1024 * 4).order(ByteOrder.nativeOrder())
        for (rate in listOf(44100, 48000, 96000)) {
            sink.configure(AudioSink.AudioSinkConfig.Builder(pcm.buildUpon().setSampleRate(rate).build()).build())
            for (start in listOf(990_000L, 9_000_000L)) {
                sink.flush()
                sink.setOutputStreamOffsetUs(0)
                port.offered.set(FusionOffer(t, source))
                val entry = t.Entry(start)
                val head = ((entry.sourceStart - start) * rate / 1e6).roundToInt()
                val bridge = ((t.startUs + t.lengthUs - entry.bridgeStart) * rate / 1e6).roundToInt()
                var emitted = 0
                fun feed(origin: Long, frames: Int) {
                    var read = 0
                    while (read < frames) {
                        val size = minOf(1024, frames-read)
                        packet.clear()
                        packet.limit(size * 4)
                        val pts = origin + (read * 1e6 / rate).roundToLong()
                        val before = writes.size
                        assertTrue(sink.handleBuffer(packet, pts, 1))
                        assertFalse(packet.hasRemaining())
                        if (writes.size > before) {
                            val frame = emitted-head
                            // Ignore the initial late-join crossfade and dry edges.
                            if (frame >= rate/25 && frame < bridge-8) {
                                val at = (entry.bridgeStart-t.startUs)*.048 + frame*(48000.0/rate)
                                val i = at.toInt()*2
                                val v = source[i] + (at-at.toInt()).toFloat()*(source[i+2]-source[i])
                                assertEquals((v*32767).roundToInt(), firstSample)
                                assertEquals(start+(emitted*1e6/rate).roundToLong(), writes.last().first)
                            }
                            emitted += writes.last().second / 4
                        }
                        read += size
                    }
                }
                feed(start, ((t.durationUs-start)*rate/1e6).roundToInt())
                sink.setOutputStreamOffsetUs(t.durationUs)
                val tail = rate/100
                feed(t.durationUs, 10*rate+tail)
                assertEquals("rate=$rate start=$start", head + bridge + tail, emitted)
                clock = t.startUs + t.lengthUs + entry.shiftUs
                assertEquals(t.durationUs + t.resumeUs, sink.getCurrentPositionUs(false))
                assertFalse(port.mixing)
            }
        }
    }
}
