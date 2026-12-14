package com.songguomusic.app.player.fusion

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FusionDiskCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val directory get() = File(temp.root, "bridges")
    private val cache by lazy { FusionDiskCache(directory) }
    private val mix by lazy {
        FusionOffer(
            FusionTimeline(1_000_000, 17_000_000, 8_000_000, 16_000_000, 120.0, 120.0),
            FloatArray(16 * 96_000) { ((it % 997) - 500) / 509f },
        )
    }

    @Test fun measuredDualSourceTimeSurvivesReopeningWithoutCountingDryHandles() {
        val time = FusionTimeline(155_000_000, 180_000_000, 25_000_000, 26_000_000,
            0.0, 0.0, 0, nativeSplitUs = 17_000_000)
        val layers = FusionLayers(1_000, 25_000, 21_320)
        val offer = FusionOffer(time, FloatArray(26 * 96_000) { .125f }, layers)
        cache.setLimitMb(10)
        cache.write(a, offer)
        assertEquals(88L + offer.samples.size * 4L, File(directory, "$a.mix").length())
        val restored = checkNotNull(FusionDiskCache(directory).apply { setLimitMb(10) }.read(a))
        assertEquals(layers, restored.layers)
        assertEquals(24_000_000L, restored.time.savedUs)
        assertEquals(time.lengthUs, restored.time.lengthUs)
        assertArrayEquals(offer.samples, restored.samples, 0f)
    }

    @Test fun invalidLayerTimesDoNotEvictOrOverwriteAnExistingHit() {
        cache.setLimitMb(6)
        cache.write(a, mix)
        for (invalid in listOf(
            FusionLayers(-1, -1, -1), FusionLayers(-1, 700, 20), FusionLayers(700, 700, 0),
            FusionLayers(900, 800, 0), FusionLayers(0, 16_001, 0), FusionLayers(0, 90, -1),
            FusionLayers(20, 90, 71), FusionLayers(Int.MIN_VALUE, Int.MAX_VALUE, 1),
        )) {
            cache.write(b, FusionOffer(mix.time, mix.samples, invalid))
            assertFalse(File(directory, "$b.mix").exists())
        }
        assertNull(checkNotNull(cache.read(a)).layers)
    }

    private fun repairCrc(bytes: ByteArray) {
        val crc = CRC32()
        crc.update(a.toByteArray(Charsets.US_ASCII))
        crc.update(bytes, 0, bytes.size - 4)
        ByteBuffer.wrap(bytes).putInt(bytes.size - 4, crc.value.toInt())
    }

    @Test fun crcProtectsLayerMetadataAndAnInvalidIntervalFailsEvenWithMatchingCrc() {
        val time = FusionTimeline(1_000_000, 1_800_000, 700_000, 1_000_000,
            0.0, 0.0, 0, nativeSplitUs = 500_000)
        cache.setLimitMb(1)
        cache.write(a, FusionOffer(time, FloatArray(96_000), FusionLayers(100, 900, 510)))
        val file = File(directory, "$a.mix")
        val encoded = file.readBytes()
        val header = ByteBuffer.wrap(encoded)
        assertEquals(6, header.getInt(4))
        header.putInt(80, 511)
        file.writeBytes(encoded)
        assertNull(cache.read(a))
        header.putInt(80, 801)
        repairCrc(encoded)
        file.writeBytes(encoded)
        assertNull(cache.read(a))
        assertFalse(file.exists())
    }

    @Test fun legacyTempoAndNativeEntriesDoNotInventLayerMetrics() {
        cache.setLimitMb(1)
        val file = File(directory, "$a.mix")
        for (version in listOf(4, 5)) {
            val time = if (version == 4) FusionTimeline(1_000_000, 1_800_000, 700_000, 1_000_000, 120.0, 120.0, 1)
                else FusionTimeline(1_000_000, 1_800_000, 700_000, 1_000_000, 0.0, 0.0, 0, nativeSplitUs = 510_000)
            val pcm = FloatArray(96_000) { .25f }
            cache.write(a, FusionOffer(time, pcm))
            val encoded = file.readBytes()
            val headerBytes = if (version == 4) 64 else 72
            val legacy = ByteArray(headerBytes + pcm.size * 4 + 4)
            encoded.copyInto(legacy, 0, 0, headerBytes)
            ByteBuffer.wrap(legacy).putInt(4, version)
            encoded.copyInto(legacy, headerBytes, 84, encoded.size - 4)
            repairCrc(legacy)
            file.writeBytes(legacy)
            val restored = checkNotNull(cache.read(a))
            assertNull(restored.layers)
            assertEquals(time.splitUs, restored.time.splitUs)
            assertArrayEquals(pcm, restored.samples, 0f)
        }
    }

    @Test fun nativeBridgeRestoresAnExactNonBeatSplit() {
        cache.setLimitMb(8)
        val t = FusionTimeline(60_000_000, 64_000_000, 4_000_000, 5_000_000,
            0.0, 0.0, 0, nativeSplitUs = 2_456_780)
        assertTrue(t.valid)
        val pcm = FloatArray(5 * 96_000) { .18f }
        cache.write(b, FusionOffer(t, pcm))
        val restored = checkNotNull(cache.read(b))
        assertEquals(t.splitUs, restored.time.splitUs)
        assertEquals(t.savedUs, restored.time.savedUs)
        assertArrayEquals(pcm, restored.samples, 0f)
    }

    @Test fun disabledByDefaultAndFullPrecisionAcrossInstances() {
        cache.write(a, mix)
        assertFalse(directory.exists())
        cache.setLimitMb(6)
        cache.write(a, mix)
        val next = FusionDiskCache(directory)
        next.setLimitMb(6)
        val restored = checkNotNull(next.read(a))
        assertArrayEquals(mix.samples, restored.samples, 0f)
        assertEquals(mix.time.startUs, restored.time.startUs)
        assertEquals(mix.time.durationUs, restored.time.durationUs)
        assertEquals(mix.time.resumeUs, restored.time.resumeUs)
        assertEquals(mix.time.lengthUs, restored.time.lengthUs)
        assertEquals(mix.time.bpmA, restored.time.bpmA, 0.0)
        assertEquals(mix.time.bpmB, restored.time.bpmB, 0.0)
        assertEquals(1, directory.listFiles()!!.size)
    }

    @Test fun mostRecentReadSurvivesEvictionAndReducingTheLimitTrimsImmediately() {
        cache.setLimitMb(12)
        cache.write(a, mix)
        cache.write(b, mix)
        assertNotNull(cache.read(a))
        cache.write(c, mix)
        assertNull(cache.read(b))
        assertNotNull(cache.read(a))
        cache.setLimitMb(6)
        assertNull(cache.read(c))
        assertNotNull(cache.read(a))
        assertTrue(directory.listFiles()!!.sumOf { it.length() } <= 6 * 1024 * 1024L)
        cache.setLimitMb(0)
        assertTrue(directory.listFiles()!!.isEmpty())
        cache.write(b, mix)
        assertNull(cache.read(b))
    }

    @Test fun oversizeTraversalInvalidSamplesAndInvalidDurationsAreRejected() {
        cache.setLimitMb(5)
        cache.write(a, mix)
        assertNull(cache.read(a))
        cache.setLimitMb(12)
        cache.write("../$a", mix)
        assertFalse(File(temp.root, "$a.mix").exists())
        cache.write(a, FusionOffer(mix.time, FloatArray(96)))
        mix.samples[80] = Float.NaN
        cache.write(b, mix)
        assertNull(cache.read(a))
        assertNull(cache.read(b))
    }

    @Test fun corruptVersionOversizedCountTruncationKeySwapAndCrcAreMisses() {
        cache.setLimitMb(32)
        val file = File(directory, "$a.mix")
        fun corrupt(edit: RandomAccessFile.() -> Unit) {
            cache.write(a, mix)
            RandomAccessFile(file, "rw").use { it.edit() }
            assertNull(cache.read(a))
            assertFalse(file.exists())
        }
        corrupt { seek(4L); writeInt(-1) }
        corrupt { seek(8L); writeInt(Int.MAX_VALUE) }
        corrupt { setLength(19) }
        corrupt {
            seek(108L)
            val value = readUnsignedByte()
            seek(108L)
            writeByte(value xor 1)
        }
        cache.write(a, mix)
        file.copyTo(File(directory, "$b.mix"))
        assertNull(cache.read(b))
        assertNotNull(cache.read(a))
    }

    @Test fun cleanupKeepsUnrelatedFilesAndStorageFailureDoesNotEscape() {
        cache.setLimitMb(12)
        cache.write(a, mix)
        val stale = File(directory, "$b.part").apply { writeText("aborted") }
        val other = File(directory, "unrelated.txt").apply { writeText("keep") }
        cache.clear()
        assertFalse(stale.exists())
        assertTrue(other.exists())
        cache.write(a, mix)
        assertNotNull(cache.read(a))
        val unavailable = FusionDiskCache(other)
        unavailable.setLimitMb(12)
        unavailable.write(a, mix)
        assertNull(unavailable.read(a))
        unavailable.clear()
        assertEquals("keep", other.readText())
    }
}
