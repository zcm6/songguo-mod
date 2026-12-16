package com.songguomusic.app.data.download

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LosslessAudioTaggerTest {
    @get:Rule val folder = TemporaryFolder()
    private val tags = AudioTags("海屿你", "马也_Crabbit", "专辑", "合辑歌手", "3")

    private fun ffmpeg(vararg args: String): String {
        val exe = System.getenv("FFMPEG") ?: File("E:/Tools/ffmpeg/ffmpeg.exe").takeIf { it.isFile }?.path ?: "ffmpeg"
        val process = ProcessBuilder(listOf(exe, "-nostdin", "-hide_banner") + args)
            .directory(folder.root).redirectErrorStream(true).start()
        val result = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        assertEquals(result, 0, process.waitFor())
        return result
    }

    private fun verify(ext: String, codec: String) {
        val jpeg = folder.newFile("cover.jpg")
        ImageIO.write(BufferedImage(72, 48, BufferedImage.TYPE_INT_RGB), "jpg", jpeg)
        val cover = EchoCoverProcessor.validateBaseline(jpeg.readBytes())
        val source = File(folder.root, "old.$ext")
        val final = File(folder.root, "final.$ext")
        ffmpeg("-v", "error", "-f", "lavfi", "-i", "sine=frequency=997:duration=0.35",
            "-i", jpeg.name, "-map", "0:a", "-map", "1:v", "-c:a", codec, "-c:v", "copy",
            "-disposition:v", "attached_pic", "-metadata", "title=old", source.name)
        LosslessAudioTagger.rewrite(source, final, ext, tags, cover)
        fun hash(file: File, copy: Boolean): String {
            val args = listOf("-v", "error", "-i", file.name, "-map", "0:a:0") +
                (if (copy) listOf("-c:a", "copy") else emptyList()) + listOf("-f", "md5", "-")
            return ffmpeg(*args.toTypedArray()).trim().also { assertTrue(it.matches(Regex("MD5=[0-9a-f]{32}"))) }
        }
        assertEquals("PCM", hash(source, false), hash(final, false))
        assertEquals("Audio packets", hash(source, true), hash(final, true))
        val info = ffmpeg("-i", final.name, "-map", "0:a:0", "-f", "null", "-").substringBefore("Stream mapping:")
        assertEquals(info, 1, Regex("Video: mjpeg").findAll(info).count())
        val labels = if (ext == "m4a") listOf("attached pic") else listOf("Cover (front)", "Album cover")
        for (expected in labels + listOf("海屿你", "马也_Crabbit", "专辑", "合辑歌手")) {
            assertTrue(info, info.contains(expected))
        }
        for ((key, value) in mapOf("title" to tags.title, "artist" to tags.artist, "album" to tags.album,
                "album_artist" to tags.albumArtist)) {
            assertTrue(info, Regex("(?im)^\\s*" + key + "\\s*:\\s*" + Regex.escape(value) + "\\s*$").containsMatchIn(info))
        }
        if (ext == "mp3") assertArrayEquals(byteArrayOf(73,68,51,3,0), final.inputStream().use { it.readNBytes(5) })
    }

    @Test fun replacesExistingFlacPictureAndPreservesFrames() = verify("flac", "flac")
    @Test fun replacesExistingId3AndPreservesFrames() = verify("mp3", "libmp3lame")

    @Test fun replacesExistingMp4ArtworkAndPreservesAacPackets() = verify("m4a", "aac")

    @Test fun refusesRealFragmentedAacBeforeOpeningOutput() {
        val source = File(folder.root, "fragmented.mp4")
        val target = File(folder.root, "out.mp4")
        ffmpeg("-v", "error", "-f", "lavfi", "-i", "sine=duration=0.35",
            "-c:a", "aac", "-movflags", "+empty_moov+frag_keyframe", source.name)
        val boxes = source.readBytes().toString(Charsets.ISO_8859_1)
        for (marker in listOf("moof", "tfhd", "mvex")) assertTrue(marker in boxes)
        val failure = assertThrows(IllegalStateException::class.java) {
            LosslessAudioTagger.rewrite(source, target, "mp4", tags, null)
        }
        assertTrue("分片" in failure.message.orEmpty())
        assertFalse(target.exists())
    }

    @Test fun refusesProtectedAndUnknownSampleEntriesInRealAac() {
        val source = File(folder.root, "sample.m4a")
        val target = File(folder.root, "out.m4a")
        ffmpeg("-v", "error", "-f", "lavfi", "-i", "sine=duration=0.35", "-c:a", "aac", source.name)
        val bytes = source.readBytes()
        val text = bytes.toString(Charsets.ISO_8859_1)
        val entry = text.indexOf("mp4a", text.indexOf("stsd"))
        val config = text.indexOf("esds", entry)
        check(entry > 0 && config == entry + 36)
        for (type in listOf("drms", "drmi", "enca", "encv", "mp4a", ".mp3", "zzzz")) {
            val input = bytes.copyOf()
            type.toByteArray().copyInto(input, entry)
            if (type != "zzzz") {
                // Reuse the esds box length, nesting a frma box in its payload.
                val buffer = java.nio.ByteBuffer.wrap(input)
                buffer.position(config)
                buffer.put("sinf".toByteArray()).putInt(12).put("frmamp4a".toByteArray())
                buffer.putInt(buffer.getInt(config - 4) - 20).put("free".toByteArray())
            }
            source.writeBytes(input)
            val failure = assertThrows(type, IllegalStateException::class.java) {
                LosslessAudioTagger.rewrite(source, target, "m4a", tags, null)
            }
            if (type != "zzzz") assertTrue(type, "加密" in failure.message.orEmpty())
            assertFalse(target.exists())
        }
    }

    @Test fun unknownContainerIsCopiedByteForByte() {
        val input = folder.newFile().apply { writeBytes(ByteArray(10000) { it.toByte() }) }
        val output = folder.newFile()
        LosslessAudioTagger.rewrite(input, output, "bin", tags, null)
        assertArrayEquals(input.readBytes(), output.readBytes())
    }
}
