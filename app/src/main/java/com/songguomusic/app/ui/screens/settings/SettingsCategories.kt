package com.songguomusic.app.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.trackSurfaceSource

/** Presentation groups only: opening a category never writes a setting. */
internal enum class SettingsCategory(
    val title: String,
    val description: String,
    val sectionKeys: Set<String>,
) {
    PLAYBACK(
        title = "播放与搜索",
        description = "过渡、解码、焦点与搜索",
        sectionKeys = setOf(
            "audio-fade", "audio-crossfade-duration", "fusion-cache-limit", "audio-decoder", "auto-adapt-quality",
            "resume-after-interruption", "concurrent-playback", "background-playback",
            "neighbor-prefetch", "auto-skip-vip-songs", "logged-in-sources",
        ),
    ),
    DEDICATED_SOURCE_DOWNLOAD(
        title = "专属音源与下载",
        description = "专属网易云、QQ 与汽水音源、下载目录与下载管理",
        sectionKeys = setOf("dedicated-netease-source", "song-download"),
    ),
    APPEARANCE(
        title = "外观与动效",
        description = "背景、字体、帧率与动效",
        sectionKeys = setOf("home-background", "font-color", "refresh-rate", "animation-speed"),
    ),
    LISTENING(
        title = "聆听藏馆",
        description = "记录规则与统计音源",
        sectionKeys = setOf("listening-record", "archive-short-previews", "listening-calendar-sources"),
    ),
    PLUGINS(
        title = "插件管理",
        description = "插件与音源账号",
        sectionKeys = setOf("music-plugins"),
    ),
    BACKUP(
        title = "备份与恢复",
        description = "本地数据备份与恢复",
        sectionKeys = setOf("data-backup"),
    ),
    UPDATES(
        title = "软件更新",
        description = "检查更新与备用下载",
        sectionKeys = setOf("version-update", "backup-downloads"),
    ),
    STATEMENT(
        title = "使用声明",
        description = "免责说明与开源致谢",
        sectionKeys = setOf("app-statement"),
    );

    val returnKey: String get() = "settings-category:$name"
    val testTag: String get() = "settings_group_$name"

    companion object {
        fun forSection(key: String): SettingsCategory? = entries.firstOrNull { key in it.sectionKeys }
    }
}

/** The caller supplies the single parent glass surface; rows add no glass layers. */
@Composable
internal fun SettingsCategoryMenu(
    onRowPositioned: (SettingsCategory, Rect) -> Unit = { _, _ -> },
    onSelect: (SettingsCategory) -> Unit,
) {
    val surfaceSource = LocalSurfaceSource.current
    Column(Modifier.fillMaxWidth()) {
        SettingsCategory.entries.forEach { category ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)
                    .onGloballyPositioned { onRowPositioned(category, it.boundsInWindow(clipBounds = false)) }
                    .surfaceReturnTarget(category.returnKey, cornerRadius = 22.dp)
                    .trackSurfaceSource(cornerRadius = 22.dp)
                    .testTag(category.testTag)
                    .clickable(role = Role.Button) {
                        // Accessibility activation has no pointer DOWN; use the actual live row too.
                        surfaceSource.returnAnchor(category.returnKey)?.let { anchor ->
                            surfaceSource.recordAnchor(anchor) {
                                surfaceSource.returnAnchor(category.returnKey)
                            }
                        }
                        onSelect(category)
                    }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SoftLiquidIcon(
                    tint = MaterialTheme.colorScheme.onSurface,
                    glyph = when (category) {
                        SettingsCategory.APPEARANCE -> SoftLiquidGlyph.APPEARANCE
                        SettingsCategory.DEDICATED_SOURCE_DOWNLOAD -> SoftLiquidGlyph.DEDICATED_SOURCE_DOWNLOAD
                        SettingsCategory.PLAYBACK -> SoftLiquidGlyph.PLAYBACK_SEARCH
                        SettingsCategory.PLUGINS -> SoftLiquidGlyph.LIBRARY
                        SettingsCategory.LISTENING -> SoftLiquidGlyph.LISTENING_ARCHIVE
                        SettingsCategory.BACKUP -> SoftLiquidGlyph.BACKUP_RESTORE
                        SettingsCategory.UPDATES -> SoftLiquidGlyph.UPDATE_DOWNLOAD
                        SettingsCategory.STATEMENT -> SoftLiquidGlyph.STATEMENT
                    },
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.width(14.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(category.title, style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold)
                    Text(category.description, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(12.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f),
                )
            }
        }
    }
}
