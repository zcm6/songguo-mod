package com.songguomusic.app.data.download

import org.junit.Assert.*
import org.junit.Test

class EchoFileNamingTest {
    @Test fun echoExamples() {
        assertEquals("海屿你 - 马也_Crabbit.flac", EchoFileNaming.build("海屿你", "马也_Crabbit", ".FLAC"))
        assertEquals("千里之外 - 周杰伦、费玉清.flac", EchoFileNaming.build("千里之外", "周杰伦 / 费玉清", "flac"))
    }
    @Test fun keepsTitleBeforeTruncatingArtists() {
        val title = "曲".repeat(72)
        assertEquals(title + " - " + "人".repeat(5) + ".mp3", EchoFileNaming.build(title, "人".repeat(90), "mp3"))
        assertEquals("海".repeat(80) + ".flac", EchoFileNaming.build("海".repeat(91), "谁", "flac"))
        assertEquals("A B - C D.mp3", EchoFileNaming.build("A<>:|B", "C?*D", "mp3"))
        assertEquals("_CON.mp3", EchoFileNaming.build("CON", "", "mp3"))
    }
}
