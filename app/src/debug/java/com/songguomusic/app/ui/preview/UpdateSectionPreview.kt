package com.songguomusic.app.ui.preview

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.theme.CreamBackground
import com.songguomusic.app.ui.theme.CreamSurface
import com.songguomusic.app.ui.theme.MineradioTheme
import com.songguomusic.app.update.RELEASE_CERTIFICATE_SHA256
import com.songguomusic.app.update.RELEASES_URL
import com.songguomusic.app.update.UPDATE_BACKUP_SHARE_TEXT
import com.songguomusic.app.update.UpdateManifest
import com.songguomusic.app.update.UpdateUiState
import com.songguomusic.app.update.UpdateVersionCheckCard
import com.songguomusic.app.update.rememberUpdateBackupActionsContent

@Preview(
    name = "Update Section - Settings Cards",
    showBackground = true,
    backgroundColor = 0xFFFAF6EE,
    widthDp = 360,
)
@Composable
private fun UpdateSectionRegularPreview() {
    MineradioTheme {
        Surface(
            color = CreamBackground,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val shape = RoundedCornerShape(24.dp)
                val ink = MaterialTheme.colorScheme.onSurface
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                UpdateVersionCheckCard(
                    updateState = UpdateUiState(hasCheckedOnce = true, status = "当前已是最新版本"),
                    glassShape = shape,
                    interactive = true,
                    buttonContainerColor = ink.copy(alpha = 0.08f),
                    buttonBorderColor = muted.copy(alpha = 0.24f),
                    onRefreshCheck = {},
                    onDownload = {},
                    onCancelDownload = {},
                    onInstall = {},
                    onPermissionNeeded = {},
                    onSettingsUnavailable = {},
                    onOpenNotes = {},
                )
                Surface(
                    color = CreamSurface,
                    shape = shape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val backupContent = rememberUpdateBackupActionsContent(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                    )
                    backupContent()
                }
            }
        }
    }
}

@Preview(
    name = "Update Section - Available & Manual Link Fallback",
    showBackground = true,
    backgroundColor = 0xFFFAF6EE,
    widthDp = 360,
)
@Composable
private fun UpdateSectionAvailableFallbackPreview() {
    MineradioTheme {
        Surface(
            color = CreamBackground,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val shape = RoundedCornerShape(24.dp)
                val ink = MaterialTheme.colorScheme.onSurface
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                UpdateVersionCheckCard(
                    updateState = UpdateUiState(
                        hasCheckedOnce = true,
                        status = "发现新版本 v1.0.37-mod1",
                        release = UpdateManifest(
                            schemaVersion = 1,
                            versionCode = 42,
                            versionName = "1.0.37-mod1",
                            minSdk = 26,
                            packageName = "com.songguomusic.app.mod",
                            apkUrl = "$RELEASES_URL/download/v1.0.37-mod1/SONG-v1.0.37-mod1.apk",
                            sizeBytes = 24_800_000L,
                            sha256 = "0".repeat(64),
                            signingCertificateSha256 = RELEASE_CERTIFICATE_SHA256,
                            releaseNotes = "## 更新内容\n- 同步上游优化",
                        ),
                    ),
                    glassShape = shape,
                    interactive = true,
                    buttonContainerColor = ink.copy(alpha = 0.08f),
                    buttonBorderColor = muted.copy(alpha = 0.24f),
                    onRefreshCheck = {},
                    onDownload = {},
                    onCancelDownload = {},
                    onInstall = {},
                    onPermissionNeeded = {},
                    onSettingsUnavailable = {},
                    onOpenNotes = {},
                )
                Surface(
                    color = CreamSurface,
                    shape = shape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val backupContent = rememberUpdateBackupActionsContent(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp),
                        initialFeedback = "无法打开或复制，请手动使用下方链接。",
                        initialFailedLink = UPDATE_BACKUP_SHARE_TEXT,
                    )
                    backupContent()
                }
            }
        }
    }
}
