package com.songguomusic.app.data.download

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.IIOImage
import org.junit.Assert.*
import org.junit.Test

class EchoCoverProcessorTest {
    @Test fun onlyNeteaseHostsGetOneSizeParameter() {
        val original = "https://p1.music.126.net/a.jpg?token=x"
        val wanted = "$original&param=500y500"
        assertEquals(wanted, EchoCoverProcessor.thumbnailUrl(original))
        assertEquals(wanted, EchoCoverProcessor.thumbnailUrl("$original&param=80y80&param=200y200"))
        val other = "https://music.126.net.example.org/a"
        assertEquals(other, EchoCoverProcessor.thumbnailUrl(other))
    }

    @Test fun boundsAndBaselineRgbAreEnforced() {
        assertEquals(500 to 250, EchoCoverProcessor.scaledSize(4000, 2000))
        assertEquals(125 to 500, EchoCoverProcessor.scaledSize(300, 1200))
        assertEquals(20 to 30, EchoCoverProcessor.scaledSize(20, 30))
        fun encode(width: Int, progressive: Boolean, type: Int = BufferedImage.TYPE_INT_RGB): ByteArray {
            val buffer = ByteArrayOutputStream()
            val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
            try {
                ImageIO.createImageOutputStream(buffer).use { out ->
                    writer.output = out
                    val param = writer.defaultWriteParam
                    param.progressiveMode = if (progressive) ImageWriteParam.MODE_DEFAULT else ImageWriteParam.MODE_DISABLED
                    writer.write(null, IIOImage(BufferedImage(width, 100, type), null, null), param)
                }
            } finally { writer.dispose() }
            return buffer.toByteArray()
        }
        assertEquals(500, EchoCoverProcessor.validateBaseline(encode(500, false)).width)
        assertThrows(IllegalArgumentException::class.java) { EchoCoverProcessor.validateBaseline(encode(300, true)) }
        assertThrows(IllegalArgumentException::class.java) { EchoCoverProcessor.validateBaseline(encode(501, false)) }
        assertThrows(IllegalArgumentException::class.java) { EchoCoverProcessor.validateBaseline(encode(300, false, BufferedImage.TYPE_BYTE_GRAY)) }
    }
}
