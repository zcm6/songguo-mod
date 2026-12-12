package com.songguomusic.app.player

import java.nio.ByteBuffer

/**
 * ISO 14496-12/23001-7 sample index for a fast-start, single-track CENC M4A.
 * Ordinary MP4 has no moof. Bind auxiliary data to absolute sample offsets so a seek,
 * edit list or partial network read can never move the crypto metadata to another sample.
 * Only the bounded movie header is held in memory. No media payload or license is read here.
 */
internal class QishuiCencIndex private constructor(
    val keyId: ByteArray,
    private val offsets: LongArray,
    private val sizes: IntArray,
    private val vectors: ByteArray,
    val ivSize: Int,
) {
    fun sampleAt(offset: Long): Int = offsets.binarySearch(offset).also { require(it >= 0) }
    fun size(index: Int): Int = sizes[index]

    fun writeHeader(index: Int, target: ByteArray) {
        target[0] = ivSize.toByte() // One encrypted sample, no clear subsamples.
        vectors.copyInto(target, 1, index * ivSize, (index + 1) * ivSize)
    }

    private class Box(val bytes: ByteBuffer, val start: Int, val end: Int) {
        val body = start + 8
        val length = end - body
        fun int(at: Int): Int {
            require(at in 0..length - 4)
            return bytes.getInt(body + at)
        }
        fun long(at: Int): Long {
            require(at in 0..length - 8)
            return bytes.getLong(body + at)
        }
        fun byte(at: Int): Int {
            require(at in 0 until length)
            return bytes.get(body + at).toInt() and 255
        }
        fun childOrNull(name: String, skip: Int = 0): Box? {
            val kind = tag(name)
            var found: Box? = null
            var pos = body + skip
            while (pos < end) {
                require(end - pos >= 8)
                val size = bytes.getInt(pos)
                require(size in 8..end - pos)
                val type = bytes.getInt(pos + 4)
                require(type != PSSH && type != MVEX)
                if (type == kind) {
                    require(found == null)
                    found = Box(bytes, pos, pos + size)
                }
                pos += size
            }
            return found
        }
        fun child(name: String, skip: Int = 0): Box = requireNotNull(childOrNull(name, skip))
    }

    companion object {
        const val MAX_HEADER = 8 * 1024 * 1024
        const val MAX_LENGTH = 128L * 1024 * 1024
        private const val MAX_SAMPLES = 500_000
        private fun tag(name: String) = name.fold(0) { bits, c -> (bits shl 8) or c.code }
        private val PSSH = tag("pssh")
        private val MVEX = tag("mvex")
        private val CENC = tag("cenc")

        fun parse(moov: ByteArray, moovOffset: Long, fileSize: Long): QishuiCencIndex {
            require(moov.size in 8..MAX_HEADER && fileSize in 12..MAX_LENGTH)
            require(moovOffset in 0..fileSize - moov.size)
            val bytes = ByteBuffer.wrap(moov)
            require(bytes.getInt(0) == moov.size && bytes.getInt(4) == tag("moov"))
            val table = Box(bytes, 0, moov.size).child("trak").child("mdia").child("minf").child("stbl")
            val desc = table.child("stsd")
            require(desc.int(0) == 0 && desc.int(4) == 1)
            val audio = desc.child("enca", 8)
            require(audio.length + 16 == desc.length && audio.byte(8) == 0 && audio.byte(9) == 0)
            val protection = audio.child("sinf", 28)
            require(protection.child("frma").int(0) == tag("mp4a"))
            require(protection.child("schm").int(4) == CENC)
            val tenc = protection.child("schi").child("tenc")
            val tencVersionFlags = tenc.int(0)
            val tencVersion = tencVersionFlags ushr 24
            require(
                tenc.length == 24 &&
                    (tencVersion == 0 || tencVersion == 1) &&
                    (tencVersionFlags and 0x00FFFFFF) == 0 &&
                    tenc.byte(4) == 0 &&
                    tenc.byte(5) == 0,
            )
            val width = tenc.byte(7)
            require(tenc.byte(6) == 1 && (width == 8 || width == 16))
            val kid = moov.copyOfRange(tenc.body + 8, tenc.end)
            require(kid.any { it.toInt() != 0 })

            val stsz = table.child("stsz")
            val count = stsz.int(8)
            require(stsz.int(0) == 0 && stsz.int(4) == 0 && count in 1..MAX_SAMPLES && stsz.length == 12 + count * 4)
            val senc = table.child("senc")
            require(senc.int(0) == 0 && senc.int(4) == count && senc.length == 8 + width * count)

            val auxiliary = table.child("saiz")
            val saizVersionFlags = auxiliary.int(0)
            val saizFlags = saizVersionFlags and 0x00FFFFFF
            require((saizVersionFlags ushr 24) == 0 && (saizFlags == 0 || saizFlags == 1))
            val saizDataOffset = if (saizFlags == 1) {
                require(auxiliary.length == 17 && auxiliary.int(4) == CENC && auxiliary.int(8) == 0)
                12
            } else {
                require(auxiliary.length == 9)
                4
            }
            require(auxiliary.byte(saizDataOffset) == width && auxiliary.int(saizDataOffset + 1) == count)

            val location = table.child("saio")
            val saioVersionFlags = location.int(0)
            val saioVersion = saioVersionFlags ushr 24
            val saioFlags = saioVersionFlags and 0x00FFFFFF
            require((saioVersion == 0 || saioVersion == 1) && (saioFlags == 0 || saioFlags == 1))
            val saioEntryOffset = if (saioFlags == 1) {
                require(location.int(4) == CENC && location.int(8) == 0)
                12
            } else {
                4
            }
            val expectedSaioLength = saioEntryOffset + 4 + if (saioVersion == 1) 8 else 4
            require(location.length == expectedSaioLength && location.int(saioEntryOffset) == 1)
            val auxOffset = if (saioVersion == 1) {
                location.long(saioEntryOffset + 4)
            } else {
                location.int(saioEntryOffset + 4).toLong() and 0xFFFFFFFFL
            }
            require(auxOffset == moovOffset + senc.body + 8)
            val vectors = moov.copyOfRange(senc.body + 8, senc.end)

            val stco = table.childOrNull("stco")
            val co64 = if (stco == null) table.child("co64") else null
            val stsc = table.child("stsc")
            val chunks = if (stco != null) {
                require(stco.int(0) == 0)
                val c = stco.int(4)
                require(c in 1..count && stco.length == 8 + c * 4)
                c
            } else {
                require(co64!!.int(0) == 0)
                val c = co64.int(4)
                require(c in 1..count && co64.length == 8 + c * 8)
                c
            }
            val runs = stsc.int(4)
            require(stsc.int(0) == 0 && runs in 1..chunks && stsc.length == 8 + runs * 12 && stsc.int(8) == 1)
            val offsets = LongArray(count)
            val sizes = IntArray(count)
            var index = 0
            var lastEnd = moovOffset + moov.size
            for (run in 0 until runs) {
                val entry = 8 + run * 12
                val first = stsc.int(entry)
                val limit = if (run + 1 == runs) chunks + 1 else stsc.int(entry + 12)
                val perChunk = stsc.int(entry + 4)
                require(first in 1..chunks && limit in first + 1..chunks + 1 && perChunk in 1..count && stsc.int(entry + 8) == 1)
                for (chunk in first until limit) {
                    var offset = if (stco != null) {
                        stco.int(8 + (chunk - 1) * 4).toLong() and 0xFFFFFFFFL
                    } else {
                        co64!!.long(8 + (chunk - 1) * 8)
                    }
                    require(offset >= lastEnd && perChunk <= count - index)
                    repeat(perChunk) {
                        val size = stsz.int(12 + index * 4)
                        require(size in 1..65536 && offset + size <= fileSize)
                        offsets[index] = offset
                        sizes[index++] = size
                        offset += size
                    }
                    lastEnd = offset
                }
            }
            require(index == count)
            return QishuiCencIndex(kid, offsets, sizes, vectors, width)
        }
    }
}
