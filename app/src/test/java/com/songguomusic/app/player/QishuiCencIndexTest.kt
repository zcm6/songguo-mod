package com.songguomusic.app.player

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class QishuiCencIndexTest {
    private val moovOffset = 24L
    private val fileSize = 3072L + 179L

    @Test fun mapsSampleStartsAcrossTwoChunksWithDifferentSampleCounts() {
        val index = QishuiCencIndex.parse(movie(), moovOffset, fileSize)
        assertEquals(0, index.sampleAt(2048L))
        assertEquals(1, index.sampleAt(2161L))
        assertEquals(2, index.sampleAt(3072L))
        assertEquals(113, index.size(0))
        assertEquals(157, index.size(1))
        assertEquals(179, index.size(2))
    }

    @Test fun rejectsInteriorOffsetsChunkPaddingAndOffsetsOutsideTheFile() {
        val index = QishuiCencIndex.parse(movie(), moovOffset, fileSize)
        for (offset in listOf(-1L, 2047L, 2049L, 2160L, 2318L, 3071L, fileSize - 1, fileSize)) {
            assertThrows("offset=$offset", IllegalArgumentException::class.java) { index.sampleAt(offset) }
        }
    }

    @Test fun rejectsLastSampleExtendingOneBytePastEndOfFile() {
        assertThrows(IllegalArgumentException::class.java) {
            QishuiCencIndex.parse(movie(), moovOffset, fileSize - 1)
        }
    }

    @Test fun rejectsMismatchedSampleEncryptionCountAndTruncatedIvTable() {
        reject(movie(sencCount = 2))
        reject(movie(ivBytes = 23))
    }

    @Test fun requiresAbsoluteAuxiliaryOffsetAtFirstIv() {
        reject(movie(auxiliaryDelta = 1))
        reject(movie(auxiliaryDelta = -moovOffset.toInt()))
    }

    @Test fun rejectsOtherSchemesAndUnknownProtectionSystems() {
        reject(movie(scheme = "cbcs"))
        val unknownPssh = box("pssh", ints(0), ByteArray(16) { 0x33 }, ints(0))
        reject(movie(extraMovieBox = unknownPssh))
    }

    @Test fun rejectsDuplicateTracksAndNestedBoxesCrossingTheirParentBoundary() {
        reject(movie(duplicateTrack = true))
        reject(movie(oversizedTenc = true))
    }

    private fun reject(moov: ByteArray) {
        assertThrows(IllegalArgumentException::class.java) {
            QishuiCencIndex.parse(moov, moovOffset, fileSize)
        }
    }

    private fun movie(
        scheme: String = "cenc",
        sencCount: Int = 3,
        ivBytes: Int = 24,
        auxiliaryDelta: Int = 0,
        extraMovieBox: ByteArray = byteArrayOf(),
        duplicateTrack: Boolean = false,
        oversizedTenc: Boolean = false,
    ): ByteArray {
        val tenc = box("tenc", ints(0), byteArrayOf(0, 0, 1, 8), ByteArray(16) { (it + 1).toByte() })
        if (oversizedTenc) ByteBuffer.wrap(tenc).putInt(tenc.size + 1)
        val sinf = box("sinf",
            box("frma", "mp4a".toByteArray()),
            box("schm", ints(0), scheme.toByteArray(), ints(0x10000)),
            box("schi", tenc),
        )
        val audioHeader = ints(0, 1, 0, 0, 0x00020010, 0, 44100 shl 16)
        val stsd = box("stsd", ints(0, 1), box("enca", audioHeader, sinf))
        val stsz = box("stsz", ints(0, 0, 3, 113, 157, 179))
        val stsc = box("stsc", ints(0, 2, 1, 2, 1, 2, 1, 1))
        val stco = box("stco", ints(0, 2, 2048, 3072))
        val senc = box("senc", ints(0, sencCount), ByteArray(ivBytes) { (it + 1).toByte() })
        // Five container headers precede stsd: moov, trak, mdia, minf and stbl.
        val sencStart = moovOffset.toInt() + 5 * 8 + stsd.size + stsz.size + stsc.size + stco.size
        val saio = box("saio", ints(0, 1, sencStart + 16 + auxiliaryDelta))
        val saiz = box("saiz", ints(0), byteArrayOf(8), ints(3))
        val stbl = box("stbl", stsd, stsz, stsc, stco, senc, saio, saiz)
        val track = box("trak", box("mdia", box("minf", stbl)))
        return box("moov", track, if (duplicateTrack) track else byteArrayOf(), extraMovieBox)
    }

    private fun ints(vararg values: Int): ByteArray =
        ByteBuffer.allocate(values.size * 4).apply { values.forEach { putInt(it) } }.array()

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val size = 8 + parts.sumOf { it.size }
        return ByteBuffer.allocate(size).apply {
            putInt(size)
            put(type.toByteArray(Charsets.US_ASCII))
            parts.forEach { put(it) }
        }.array()
    }
}
