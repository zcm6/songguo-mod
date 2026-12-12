package com.songguomusic.app.ui.preview

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.theme.CreamBackground
import com.songguomusic.app.ui.theme.CreamSurface
import com.songguomusic.app.ui.theme.MineradioTheme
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
                )
            }
        }
    }
}

@Preview(
    name = "Update Backup - Settings Card Manual Link Fallback",
    showBackground = true,
    backgroundColor = 0xFFFAF6EE,
    widthDp = 360,
)
@Composable
private fun UpdateBackupUnavailableFallbackPreview() {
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
                val state = remember {
                    UpdateBackupActionsState(
                        initialFeedback = "无法打开或复制，请手动使用下方链接。",
                        initialShowManualShareText = true,
                    )
                }
                UpdateBackupActionsSection(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                    state = state,
                )
            }
        }
    }
}
