package com.songguomusic.app.data.download

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

internal class CoverJpeg(val bytes: ByteArray, val width: Int, val height: Int)
internal data class AudioTags(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val track: String,
    val comment: String = "松果SONG",
)

internal object LosslessAudioTagger {
    private const val COPY_BUFFER_BYTES = 64 * 1024

    fun rewrite(
        source: File,
        target: File,
        extension: String,
        tags: AudioTags,
        cover: CoverJpeg?,
        checkCancelled: () -> Unit = {},
    ) {
        checkCancelled()
        require(source.canonicalFile != target.canonicalFile && source.length() > 0)
        if (extension.lowercase() in setOf("mp4", "m4a")) {
            RandomAccessFile(source, "r").use { input ->
                Mp4TagWriter(input, checkCancelled).rewrite(target, tags, cover)
            }
            return
        }
        DataInputStream(source.inputStream().buffered()).use { input ->
            DataOutputStream(target.outputStream().buffered()).use { out ->
                when (extension.lowercase()) {
                    "flac" -> flac(input, out, tags, cover, checkCancelled)
                    "mp3" -> mp3(input, out, tags, cover, checkCancelled)
                }
                copyCancellable(input, out, checkCancelled)
            }
        }
    }

    private fun copyCancellable(input: InputStream, out: OutputStream, checkCancelled: () -> Unit) {
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            checkCancelled()
            val count = input.read(buffer)
            checkCancelled()
            if (count < 0) break
            out.write(buffer, 0, count)
        }
    }

    private fun bytes(write: DataOutputStream.() -> Unit): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use(write)
        return buffer.toByteArray()
    }

    private fun flac(
        input: DataInputStream,
        out: DataOutputStream,
        tags: AudioTags,
        cover: CoverJpeg?,
        checkCancelled: () -> Unit,
    ) {
        checkCancelled()
        require(input.readInt() == 0x664c6143) { "FLAC 文件头无效" }
        out.writeBytes("fLaC")
        var first = true
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        do {
            checkCancelled()
            val header = input.readUnsignedByte()
            val type = header and 127
            val length = (input.readUnsignedByte() shl 16) or input.readUnsignedShort()
            require(type != 127 && (if (first) type == 0 && length == 34 else type != 0))
            first = false
            val keep = type != 4 && type != 6
            if (keep) out.blockHeader(type, length)
            var left = length
            while (left > 0) {
                checkCancelled()
                val count = minOf(left, buffer.size)
                input.readFully(buffer, 0, count)
                checkCancelled()
                if (keep) out.write(buffer, 0, count)
                left -= count
            }
        } while (header and 128 == 0)

        checkCancelled()

        val comments = bytes {
            fun field(value: String) {
                val text = value.toByteArray(Charsets.UTF_8)
                writeInt(Integer.reverseBytes(text.size))
                write(text)
            }
            field("Songguo SONG")
            val entries = buildList {
                add("TITLE=" + tags.title)
                add("ARTIST=" + tags.artist)
                add("ALBUM=" + tags.album)
                add("ALBUMARTIST=" + tags.albumArtist)
                if (tags.track.isNotBlank()) add("TRACKNUMBER=" + tags.track)
                if (tags.comment.isNotBlank()) add("COMMENT=" + tags.comment)
            }
            writeInt(Integer.reverseBytes(entries.size))
            entries.forEach(::field)
        }
        out.blockHeader(if (cover == null) 0x84 else 4, comments.size)
        out.write(comments)
        if (cover != null) {
            val picture = bytes {
                writeInt(3)
                writeInt(10)
                writeBytes("image/jpeg")
                writeInt(11)
                writeBytes("Album cover")
                writeInt(cover.width)
                writeInt(cover.height)
                writeInt(24)
                writeInt(0)
                writeInt(cover.bytes.size)
                write(cover.bytes)
            }
            out.blockHeader(0x86, picture.size)
            out.write(picture)
        }
        input.mark(2)
        require(input.readUnsignedShort() and 0xfffe == 0xfff8) { "缺少 FLAC 音频帧" }
        input.reset()
    }

    private fun DataOutputStream.blockHeader(type: Int, length: Int) {
        require(length in 0..0xffffff)
        writeByte(type)
        writeByte(length ushr 16)
        writeShort(length)
    }

    private fun mp3(
        input: DataInputStream,
        out: DataOutputStream,
        tags: AudioTags,
        cover: CoverJpeg?,
        checkCancelled: () -> Unit,
    ) {
        while (true) {
            checkCancelled()
            input.mark(10)
            if (input.readUnsignedShort() != 0x4944 || input.readUnsignedByte() != 0x33) {
                input.reset()
                break
            }
            val version = input.readUnsignedByte()
            require(version in 2..4)
            input.readUnsignedByte()
            val flags = input.readUnsignedByte()
            var remaining = 0
            repeat(4) {
                val part = input.readUnsignedByte()
                require(part < 128)
                remaining = (remaining shl 7) or part
            }
            if (version == 4 && flags and 16 != 0) remaining += 10
            while (remaining > 0) {
                checkCancelled()
                val skipped = input.skipBytes(minOf(remaining, COPY_BUFFER_BYTES))
                if (skipped == 0) throw EOFException("ID3 标签不完整")
                remaining -= skipped
            }
        }
        checkCancelled()
        input.mark(2)
        val sync = input.readUnsignedShort()
        require(sync and 0xffe0 == 0xffe0 && sync and 6 != 0) { "缺少 MPEG 音频帧" }
        input.reset()
        val frames = bytes {
            fun frame(id: String, payload: ByteArray) {
                writeBytes(id)
                writeInt(payload.size)
                writeShort(0)
                write(payload)
            }
            fun text(id: String, value: String) = frame(id, byteArrayOf(1) + value.toByteArray(Charsets.UTF_16))
            text("TIT2", tags.title)
            text("TPE1", tags.artist)
            text("TALB", tags.album)
            text("TPE2", tags.albumArtist)
            if (tags.track.isNotBlank()) text("TRCK", tags.track)
            if (tags.comment.isNotBlank()) frame("COMM", bytes {
                writeByte(1)
                writeBytes("eng")
                writeShort(0xfeff)
                writeShort(0)
                write(tags.comment.toByteArray(Charsets.UTF_16))
            })
            if (cover != null) frame("APIC", bytes {
                writeByte(0)
                writeBytes("image/jpeg")
                writeByte(0)
                writeByte(3)
                writeBytes("Album cover")
                writeByte(0)
                write(cover.bytes)
            })
        }
        out.writeBytes("ID3")
        out.writeByte(3)
        out.writeShort(0)
        require(frames.size < 1 shl 28)
        for (shift in listOf(21, 14, 7, 0)) out.writeByte((frames.size ushr shift) and 127)
        out.write(frames)
    }
}

/** Index boxes, validate every chunk and only then open the output. Audio never enters a metadata buffer. */
private class Mp4TagWriter(
    private val input: RandomAccessFile,
    private val checkCancelled: () -> Unit,
) {
    private class Box(val type: String, val start: Long, val payload: Long, val end: Long) {
        val size get() = end - start
        val length get() = end - payload
    }

    private val protected = setOf("drms", "drmi", "enca", "encv", "sinf", "schm", "schi", "tenc", "pssh", "frma")
    private val fragmented = setOf("moof", "mvex", "mfra", "sidx")
    private val audioEntries = setOf("mp4a", "alac", "ac-3", "ec-3", "fLaC", "Opus", ".mp3")
    private val containers = setOf("moov", "trak", "mdia", "minf", "stbl", "udta", "ilst", "edts", "dinf",
        "traf", "tref", "wave", "meco", "hnti", "strk")
    private val tables = mutableListOf<Box>()
    private val movie = mutableListOf<Box>()
    private val userData = mutableListOf<Box>()
    private val buffer = ByteArray(64 * 1024)
    private var boxCount = 0

    private fun uint() = input.readInt().toLong() and 0xffff_ffffL

    private fun scan(start: Long, end: Long, parent: String, depth: Int): List<Box> {
        check(depth <= 16) { "MP4 容器嵌套过深" }
        var pos = start
        val children = mutableListOf<Box>()
        while (pos < end) {
            checkCancelled()
            check(++boxCount <= 100_000 && end - pos >= 8) { "MP4 容器结构无效" }
            input.seek(pos)
            val short = uint()
            val type = String(ByteArray(4).also(input::readFully), Charsets.ISO_8859_1)
            check(type !in protected) { "检测到受保护的加密音频容器，已拒绝保存" }
            check(type !in fragmented) { "暂不支持分片 MP4 音频，已拒绝保存" }
            val size = when (short) {
                0L -> {
                    check(depth == 0)
                    end - pos
                }
                1L -> {
                    check(end - pos >= 16)
                    input.readLong()
                }
                else -> short
            }
            check(size >= input.filePointer - pos && size <= end - pos) { "MP4 数据块长度无效" }
            val box = Box(type, pos, input.filePointer, pos + size)
            children += box
            if (type == "stco" || type == "co64") tables += box
            val prefix = when {
                parent == "stsd" -> {
                    check(type in audioEntries) { "无法识别的 MP4 音频采样条目，已拒绝保存" }
                    check(box.length >= 28)
                    input.seek(box.payload + 8)
                    when (input.readUnsignedShort()) {
                        0 -> 28L
                        1 -> 44L
                        2 -> 64L
                        else -> error("不支持的 MP4 音频描述")
                    }
                }
                type in containers || parent == "ilst" -> 0L
                type == "meta" -> 4L
                type == "stsd" || type == "dref" -> 8L
                type == "ipro" -> 6L
                else -> null
            }
            if (prefix != null) {
                check(prefix <= box.length)
                val nested = scan(box.payload + prefix, box.end, type, depth + 1)
                when {
                    type == "moov" && depth == 0 -> movie += nested
                    type == "udta" && parent == "moov" && depth == 1 -> userData += nested.filter { it.type != "meta" }
                    type == "stsd" || type == "dref" -> {
                        input.seek(box.payload + 4)
                        check(uint() == nested.size.toLong())
                    }
                }
            }
            pos = box.end
        }
        return children
    }

    fun rewrite(target: File, tags: AudioTags, cover: CoverJpeg?) {
        val top = scan(0, input.length(), "", 0)
        val header = top.firstOrNull()
        check(header != null && header.type == "ftyp" && header.length >= 8 && header.length % 4 == 0L &&
            top.count { it.type == "ftyp" } == 1) { "MP4 文件头无效" }
        input.seek(header.payload)
        check(ByteArray(4).also(input::readFully).all { it.toInt() in 32..126 })
        val moov = checkNotNull(top.singleOrNull { it.type == "moov" }) { "MP4 缺少唯一的 moov" }
        val media = top.filter { it.type == "mdat" }
        check(media.isNotEmpty() && media.all { it.length > 0L } && movie.any { it.type == "trak" })
        val metadata = metadata(tags, cover)
        val udtaSize = 8L + userData.sumOf { it.size } + metadata.size
        val kept = movie.filter { it.type != "udta" }
        val moovSize = 8L + kept.sumOf { it.size } + udtaSize
        check(udtaSize in 8L..0xffff_ffffL && moovSize in 8L..0xffff_ffffL)
        val delta = moovSize - moov.size
        // Only moov changes length. A track may address samples on both sides of it.
        fun offsets(table: Box, output: DataOutputStream?) {
            check(table.start >= moov.payload && table.end <= moov.end && table.length >= 8)
            input.seek(table.payload)
            val wide = table.type == "co64"
            check(input.readInt() == 0)
            val count = uint()
            check(count <= Int.MAX_VALUE && table.length == 8L + count * (if (wide) 8 else 4))
            repeat(count.toInt()) { index ->
                if (index % 1024 == 0) checkCancelled()
                val old = if (wide) input.readLong() else uint()
                val found = media.binarySearch { box ->
                    when {
                        old < box.payload -> 1
                        old >= box.end -> -1
                        else -> 0
                    }
                }
                check(found >= 0) { "MP4 音频块偏移无效" }
                val value = Math.addExact(old, if (media[found].start > moov.start) delta else 0L)
                if (wide) output?.writeLong(value) else {
                    check(value in 0L..0xffff_ffffL) { "MP4 音频块偏移超出 32 位范围" }
                    output?.writeInt(value.toInt())
                }
            }
        }
        tables.forEach { offsets(it, null) }
        checkCancelled()
        DataOutputStream(target.outputStream().buffered()).use { out ->
            fun copy(start: Long, end: Long) {
                input.seek(start)
                while (input.filePointer < end) {
                    checkCancelled()
                    val count = minOf(buffer.size.toLong(), end - input.filePointer).toInt()
                    input.readFully(buffer, 0, count)
                    out.write(buffer, 0, count)
                }
            }
            fun keep(box: Box) {
                var pos = box.start
                val found = tables.binarySearchBy(pos) { it.start }
                val first = if (found < 0) -found - 1 else found
                for (index in first until tables.size) {
                    val table = tables[index]
                    if (table.start >= box.end) break
                    copy(pos, table.payload + 8)
                    offsets(table, out)
                    pos = table.end
                }
                copy(pos, box.end)
            }
            for (box in top) {
                if (box !== moov) copy(box.start, box.end) else {
                    out.writeInt(moovSize.toInt())
                    out.writeBytes("moov")
                    kept.forEach(::keep)
                    out.writeInt(udtaSize.toInt())
                    out.writeBytes("udta")
                    userData.forEach(::keep)
                    out.write(metadata)
                }
            }
            checkCancelled()
        }
    }

    private fun metadata(tags: AudioTags, cover: CoverJpeg?): ByteArray {
        fun box(type: String, content: DataOutputStream.() -> Unit): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeInt(0)
                out.writeBytes(type)
                out.content()
            }
            return bytes.toByteArray().also { java.nio.ByteBuffer.wrap(it).putInt(it.size) }
        }
        fun item(name: String, type: Int, payload: ByteArray) = box(name) {
            write(box("data") {
                writeInt(type)
                writeInt(0)
                write(payload)
            })
        }
        return box("meta") {
            writeInt(0)
            write(box("hdlr") {
                writeLong(0)
                writeBytes("mdirappl")
                writeLong(0)
                writeByte(0)
            })
            write(box("ilst") {
                for ((name, text) in listOf("©nam" to tags.title, "©ART" to tags.artist, "©alb" to tags.album,
                    "aART" to tags.albumArtist, "©cmt" to tags.comment)) {
                    write(item(name, 1, text.toByteArray(Charsets.UTF_8)))
                }
                val track = tags.track.substringBefore('/').toIntOrNull()?.coerceIn(0, 65535) ?: 0
                write(item("trkn", 0, java.nio.ByteBuffer.allocate(8).putInt(track).putInt(0).array()))
                if (cover != null) write(item("covr", 13, cover.bytes))
            })
        }
    }
}
