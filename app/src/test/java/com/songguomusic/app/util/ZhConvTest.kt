package com.songguomusic.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ZhConvTest {

    @Test
    fun convertsTraditionalCharactersAndPhrases() {
        assertEquals("测试", ZhConv.toSimple("測試"))
        assertEquals("繁体歌词音乐", ZhConv.toSimple("繁體歌詞音樂"))
        assertEquals("一目了然", ZhConv.toSimple("一目瞭然"))
        assertEquals("不了解", ZhConv.toSimple("不瞭解"))
        assertEquals("头发", ZhConv.toSimple("頭髮"))
        assertEquals("后台", ZhConv.toSimple("後臺"))
        assertEquals("乾坤", ZhConv.toSimple("乾坤"))
        assertEquals("乾隆", ZhConv.toSimple("乾隆"))
    }

    @Test
    fun returnsSameReferenceWhenAlreadySimplifiedOrAscii() {
        val simplified = "晴天 - 周杰伦 (Jay Chou) 2003"
        assertSame(simplified, ZhConv.toSimple(simplified))
        assertSame("", ZhConv.toSimple(""))
    }
}
