package com.songguomusic.app.data.download

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream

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
