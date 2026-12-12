package com.songguomusic.app.update

import com.songguomusic.app.R
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.softLiquidDrawableFor
import com.songguomusic.app.ui.screens.settings.SettingsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePanelPolicyTest {
    @Test fun lanzouButtonCopiesExtractionCodeAndOpensOfficialUrl() {
        val copied = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val result = UpdateBackupPolicy.openAndCopyCode(
            openExternal = { opened += it },
            copyText = { copied += it },
        )
        assertEquals(LanzouOpenResult.OPENED_AND_COPIED, result)
        assertEquals(listOf(UPDATE_BACKUP_EXTRACTION_CODE), copied)
        assertEquals(listOf(UPDATE_BACKUP_SHARE_URL), opened)
        assertTrue(UpdateBackupPolicy.isOfficialShareUrl(UPDATE_BACKUP_SHARE_URL))
        assertFalse(UpdateBackupPolicy.isOfficialShareUrl("https://other.example.org/share"))
    }

    @Test fun lanzouButtonFallsBackToCopyingFullShareTextWhenBrowserUnavailable() {
        val copied = mutableListOf<String>()
        val result = UpdateBackupPolicy.openAndCopyCode(
            openExternal = { throw IllegalStateException("No browser") },
            copyText = { copied += it },
        )
        assertEquals(LanzouOpenResult.COPIED_FALLBACK, result)
        assertEquals(listOf(UPDATE_BACKUP_EXTRACTION_CODE, UPDATE_BACKUP_SHARE_TEXT), copied)
    }

    @Test fun failedLinkCopyDoesNotClaimTheFullShareWasCopied() {
        val result = UpdateBackupPolicy.openAndCopyCode(
            openExternal = { error("No browser") },
            copyText = { if (it != UPDATE_BACKUP_EXTRACTION_CODE) error("Link copy blocked") },
        )
        assertEquals(LanzouOpenResult.UNAVAILABLE, result)
    }

    @Test fun lanzouButtonStillOpensSiteWhenClipboardFails() {
        val opened = mutableListOf<String>()
        val result = UpdateBackupPolicy.openAndCopyCode(
            openExternal = { opened += it },
            copyText = { throw SecurityException("Clipboard blocked") },
        )
        assertEquals(LanzouOpenResult.OPENED_ONLY, result)
        assertEquals(listOf(UPDATE_BACKUP_SHARE_URL), opened)
    }

    @Test fun releaseNotesParserPreservesCompleteMultiSectionNotesWithoutTruncation() {
        val fullMarkdown = """
            ## 重要说明：汽水音乐播放时长限制

            - **汽水音乐播放时长（请先阅读）**：本版本已接入汽水音乐站内播放，免费曲目可正常播放完整时长；凡属汽水音乐 VIP 曲目，官方开放接口目前仍一律仅返回 30 秒或 60 秒试听片段。
            - 松果严格坚持非破解、不绕过平台风控签名、不解密受保护加密音频流。

            ## 更新内容

            - **全栈性能优化**：显著降低待机及日常使用 CPU/GPU 占用与内存消耗，并在 `设置 → 外观与动效 → 刷新率` 新增三档实时切换。
            - **四内置音源歌手收藏**：支持网易云、QQ、酷狗、汽水歌手详情页收藏与取消。

            ## 声明与防骗提示

            本项目依据 GNU GPL-3.0 免费开源，仅供学习与技术交流。${"完整内容保留校验。".repeat(40)}
        """.trimIndent()

        val blocks = parseReleaseNotesBlocks(fullMarkdown)
        assertEquals(8, blocks.size)
        assertEquals(ReleaseNotesBlock.Heading("重要说明：汽水音乐播放时长限制"), blocks[0])
        val firstBullet = blocks[1] as ReleaseNotesBlock.Bullet
        assertEquals("汽水音乐播放时长（请先阅读）", firstBullet.lead)
        assertTrue(firstBullet.body.contains("30 秒或 60 秒试听片段"))
        val plainBullet = blocks[2] as ReleaseNotesBlock.Bullet
        assertEquals(null, plainBullet.lead)
        assertTrue(plainBullet.body.contains("非破解"))
        assertEquals(ReleaseNotesBlock.Heading("更新内容"), blocks[3])
        val perfBullet = blocks[4] as ReleaseNotesBlock.Bullet
        assertEquals("全栈性能优化", perfBullet.lead)
        assertFalse(perfBullet.body.contains("`"))
        assertTrue(perfBullet.body.contains("设置 → 外观与动效 → 刷新率"))
        val lastParagraph = blocks.last() as ReleaseNotesBlock.Paragraph
        assertTrue("Long paragraph must never be truncated", lastParagraph.text.endsWith("完整内容保留校验。"))
        assertTrue(lastParagraph.text.length > 350)
    }

    @Test fun effectiveReleaseNotesPrefersFullBodyAndFallsBackToManifestSummary() {
        val manifest = UpdateManifest(
            schemaVersion = 1,
            versionCode = 41,
            versionName = "1.0.36-mod1",
            minSdk = 26,
            packageName = "com.songguomusic.app.mod",
            apkUrl = "$RELEASES_URL/download/v1.0.36-mod1/SONG-v1.0.36-mod1.apk",
            sizeBytes = 11_117_131L,
            sha256 = "2cf66907a2ec0d7a4d34916e66986927706a0023e08b46e888e44aaa7c5897d9",
            signingCertificateSha256 = RELEASE_CERTIFICATE_SHA256,
            releaseNotes = "简短摘要",
        )
        val summaryOnly = UpdateUiState(release = manifest)
        assertEquals("简短摘要", summaryOnly.effectiveReleaseNotes)
        val withFull = summaryOnly.copy(fullReleaseNotes = "## 完整说明\n\n详细条目")
        assertEquals("## 完整说明\n\n详细条目", withFull.effectiveReleaseNotes)
        assertEquals("10.6 MB", formatUpdateSize(11_117_131L))
    }

    @Test fun softwareUpdateCategoryTitleAndSoftLiquidGlyphsMatchSpec() {
        assertEquals("软件更新", SettingsCategory.UPDATES.title)
        assertEquals(R.drawable.soft_liquid_update_download, softLiquidDrawableFor(SoftLiquidGlyph.UPDATE_DOWNLOAD))
        assertEquals(R.drawable.soft_liquid_update_refresh, softLiquidDrawableFor(SoftLiquidGlyph.UPDATE_REFRESH))
        assertEquals(R.drawable.soft_liquid_update_upgrade, softLiquidDrawableFor(SoftLiquidGlyph.UPDATE_UPGRADE))
        assertEquals(R.drawable.soft_liquid_update_ready, softLiquidDrawableFor(SoftLiquidGlyph.UPDATE_READY))
        assertEquals(R.drawable.soft_liquid_update_notes, softLiquidDrawableFor(SoftLiquidGlyph.UPDATE_NOTES))
    }
}
