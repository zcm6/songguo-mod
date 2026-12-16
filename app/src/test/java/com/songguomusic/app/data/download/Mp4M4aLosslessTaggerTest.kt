package com.songguomusic.app.data.download

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Mp4M4aLosslessTaggerTest {
    @get:Rule val folder = TemporaryFolder()
    private val source get() = File(folder.root, "in.m4a")
    private val target get() = File(folder.root, "out.m4a")
    private val tags = AudioTags("标题", "artist", "album", "group", "37", "comment")
    private val jpeg = byteArrayOf(-1, -40, 1, 2, 3, -1, -39)
    private val cover = CoverJpeg(jpeg, 1, 1)

    private fun bytes(action: DataOutputStream.() -> Unit) =
        ByteArrayOutputStream().apply { DataOutputStream(this).use(action) }.toByteArray()
    private fun box(name: String, payload: ByteArray = byteArrayOf(), large: Boolean = false) = bytes {
        writeInt(if (large) 1 else 8 + payload.size)
        writeBytes(name)
        if (large) writeLong(16L + payload.size)
        write(payload)
    }
    private val ftyp = box("ftyp", "M4A \u0000\u0000\u0000\u0000isom".toByteArray())
    private val first = ByteArray(140_000) { (it % 29).toByte() }
    private val second = ByteArray(36) { (it % 19).toByte() }
    private fun track(offsets: List<Int>, wide: Boolean) = box("trak", box("mdia", box("minf", box("stbl",
        box(if (wide) "co64" else "stco", bytes {
            writeInt(0)
            writeInt(offsets.size)
            offsets.forEach { if (wide) writeLong(it.toLong()) else writeInt(it) }
        })))))
    private fun movie(offsets: List<Int>, oldSize: Int = 0) = box("moov", box("mvhd") +
        track(offsets, false) + track(offsets, true) +
        box("udta", box("keep", "opaque".toByteArray()) +
            box("meta", ByteArray(4) + box("free", ByteArray(oldSize)))), large = true)

    @Test fun audioAndBothTablesSurviveGrowthAndShrinkBeforeBetweenOrAfterMedia() {
        for (placement in 0..2) for (padding in listOf(0, 1024)) {
            val a = box("mdat", first, large = true)
            val b = box("mdat", second)
            val oldLength = movie(listOf(0, 0), padding).size
            val old = listOf(ftyp.size + 16 + (if (placement == 0) oldLength else 0),
                ftyp.size + a.size + 8 + (if (placement < 2) oldLength else 0))
            val pieces = mutableListOf(a, b).apply { add(placement, movie(old, padding)) }
            source.writeBytes(pieces.fold(ftyp) { acc, part -> acc + part })
            LosslessAudioTagger.rewrite(source, target, if (placement == 0) "mp4" else "m4a", tags, cover)
            val out = target.readBytes()
            val text = out.toString(Charsets.ISO_8859_1)
            val pos = listOf(text.indexOf("mdat") + 12, text.lastIndexOf("mdat") + 4)
            val delta = out.size - source.length().toInt()
            assertEquals(if (padding == 0) 1 else -1, delta.compareTo(0))
            assertEquals(old.mapIndexed { index, value -> value + (if (index >= placement) delta else 0) }, pos)
            assertArrayEquals(first, out.copyOfRange(pos[0], pos[0] + first.size))
            assertArrayEquals(second, out.copyOfRange(pos[1], pos[1] + second.size))
            for (name in listOf("stco", "co64")) {
                val buf = ByteBuffer.wrap(out)
                buf.position(text.indexOf(name) + 8)
                assertEquals(2, buf.int)
                pos.forEach { assertEquals(it.toLong(), if (name == "stco") buf.int.toLong() else buf.long) }
            }
            for (name in listOf("mvhd", "keepopaque", "mdirappl", "ilst", "©nam", "©ART", "©alb",
                "aART", "©cmt", "trkn", "covr")) assertTrue(name, name in text)
            assertTrue("标题" in out.toString(Charsets.UTF_8))
            assertFalse("free" in text)
            val covr = text.indexOf("covr")
            assertEquals(13, ByteBuffer.wrap(out).getInt(covr + 12))
            assertArrayEquals(jpeg, out.copyOfRange(covr + 20, covr + 20 + jpeg.size))
            assertEquals(37, ByteBuffer.wrap(out).getInt(text.indexOf("trkn") + 20))
        }
    }

    @Test fun eachFragmentMarkerIndependentlyPreventsTruncatingAnExistingTarget() {
        target.writeText("untouched")
        for (name in listOf("moof", "mvex", "mfra", "sidx")) {
            val movie = box("moov", box("trak") + if (name == "mvex") box(name) else byteArrayOf())
            source.writeBytes(ftyp + movie + box("mdat", second) + if (name == "mvex") byteArrayOf() else box(name))
            val failure = assertThrows(IllegalStateException::class.java) {
                LosslessAudioTagger.rewrite(source, target, "mp4", tags, null)
            }
            assertTrue(name, "分片" in failure.message.orEmpty())
            assertEquals("untouched", target.readText())
        }
    }

    @Test fun rejectsDrmEvenInsideAudioSampleDescriptionsBeforeWritingAnything() {
        for (name in listOf("enca", "encv", "sinf", "schm", "schi", "tenc", "pssh", "frma")) {
            val entry = box("mp4a", ByteArray(28) + box(name))
            val nested = box("moov", box("trak", box("stsd", bytes { writeInt(0); writeInt(1); write(entry) })))
            for (part in listOf(nested, box(name) + movie(listOf(0)))) {
                source.writeBytes(ftyp + part + box("mdat", second))
                val failure = assertThrows(IllegalStateException::class.java) {
                    LosslessAudioTagger.rewrite(source, target, "m4a", tags, null)
                }
                assertEquals("检测到受保护的加密音频容器，已拒绝保存", failure.message)
                assertFalse(target.exists())
            }
        }
    }

    @Test fun invalidLengthsOffsetsAndBoxCountsFailClosedButFinalZeroSizeExtendsToEof() {
        val data = box("mdat", second)
        val movie = movie(listOf(ftyp.size + 8))
        val deep = (1..18).fold(box("free")) { child, _ -> box("trak", child) }
        val truncated = bytes { writeInt(1); writeBytes("free"); writeLong(Long.MAX_VALUE) }
        val zero = bytes { writeInt(0); writeBytes("free") }
        for (input in listOf(movie + data, ftyp + movie, ftyp + data, ftyp + data + movie + movie,
            ftyp + data + box("moov", deep), ftyp + data + box("moov", box("trak", zero)),
            ftyp + data + movie(listOf(1)), ftyp + data + movie + truncated,
            ftyp + data + movie + truncated.copyOf(11), ftyp + data + movie.copyOf(movie.size - 1))) {
            source.writeBytes(input)
            assertThrows(IllegalStateException::class.java) { LosslessAudioTagger.rewrite(source, target, "mp4", tags, null) }
            assertFalse(target.exists())
        }
        source.writeBytes(ftyp + movie(listOf(ftyp.size + movie.size + 8)) + data.apply { fill(0, 0, 4) })
        LosslessAudioTagger.rewrite(source, target, "m4a", tags, null)
        assertArrayEquals(second, target.readBytes().takeLast(second.size).toByteArray())
    }

    @Test fun cancellationIsCheckedThroughoutMediaCopy() {
        source.writeBytes(ftyp + box("mdat", ByteArray(1024 * 1024)) + movie(listOf(ftyp.size + 8)))
        assertThrows(CancellationException::class.java) {
            LosslessAudioTagger.rewrite(source, target, "m4a", tags, null) {
                if (target.length() >= 65536) throw CancellationException()
            }
        }
        assertTrue(target.length() in 65536L..150000L)
    }
}
