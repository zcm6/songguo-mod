package com.songguomusic.app.ui.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.theme.CreamBackground
import com.songguomusic.app.ui.theme.CreamSurface
import com.songguomusic.app.ui.theme.MineradioTheme
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateBackupActionsSection
import com.songguomusic.app.update.UpdateBackupActionsState

@Preview(
    name = "Update Backup - Settings Card",
    showBackground = true,
    backgroundColor = 0xFFFAF6EE,
    widthDp = 360,
)
@Composable
private fun UpdateBackupRegularPreview() {
    MineradioTheme {
        Surface(
            color = CreamBackground,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Surface(
                color = CreamSurface,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
            ) {
                UpdateBackupActionsSection(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                    compact = false,
                )
            }
        }
    }
}

@Preview(
    name = "Update Backup - Dialog Compact",
    showBackground = true,
    backgroundColor = 0xFFFAF6EE,
    widthDp = 340,
)
@Composable
private fun UpdateBackupCompactDialogPreview() {
    MineradioTheme {
        Surface(
            color = CreamSurface,
            shape = RoundedCornerShape(30.dp),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            val ink = MaterialTheme.colorScheme.onSurface
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 17.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "软件更新",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                )
                Text(
                    text = "GitHub 暂无更新清单，可使用备用下载",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ink,
                )
                UpdateBackupActionsSection(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    ink = ink,
                    muted = MaterialTheme.colorScheme.onSurfaceVariant,
                    compact = true,
                    buttonContainerColor = ink.copy(alpha = .06f),
                    buttonBorderColor = ink.copy(alpha = .16f),
                )
            }
        }
    }
}

@Preview(
    name = "Update Backup - Unavailable Manual Link",
    showBackground = true,
    backgroundColor = 0xFFFAF6EE,
    widthDp = 340,
)
@Composable
private fun UpdateBackupUnavailableFallbackPreview() {
    MineradioTheme {
        Surface(
            color = CreamSurface,
            shape = RoundedCornerShape(30.dp),
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            val ink = MaterialTheme.colorScheme.onSurface
            val state = remember {
                UpdateBackupActionsState(
                    initialFeedback = "无法打开或复制，请手动使用下方链接。",
                    initialShowManualShareText = true,
                )
            }
            UpdateBackupActionsSection(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 17.dp),
                state = state,
                ink = ink,
                muted = MaterialTheme.colorScheme.onSurfaceVariant,
                compact = true,
                buttonContainerColor = ink.copy(alpha = .06f),
                buttonBorderColor = ink.copy(alpha = .16f),
            )
        }
    }
}
