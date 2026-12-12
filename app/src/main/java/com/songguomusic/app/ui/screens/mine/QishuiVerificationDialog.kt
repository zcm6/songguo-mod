package com.songguomusic.app.ui.screens.mine

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.data.remote.QishuiVerificationPrompt
import com.songguomusic.app.followDisplayRefreshRate
import com.songguomusic.app.ui.theme.SongText as Text

@Composable
internal fun QishuiVerificationDialog(prompt: QishuiVerificationPrompt) {
    key(prompt) {
        Dialog(
            onDismissRequest = { prompt.cancel() },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = false,
                securePolicy = SecureFlagPolicy.SecureOn,
            ),
        ) {
            FollowDisplayRefreshRate()
            val loading by prompt.loading.collectAsStateWithLifecycle()
            val title = "汽水音乐安全验证"
            Column(
                Modifier.fillMaxSize().followDisplayRefreshRate()
                    .background(MaterialTheme.colorScheme.surface)
                    .safeDrawingPadding().imePadding()
                    .testTag("qishui_verification")
                    .semantics { paneTitle = title },
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    TextButton(onClick = { prompt.cancel() }) { Text("关闭") }
                }
                HorizontalDivider()
                // Let the page own scrolling, text input and gestures within the available viewport.
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    AndroidView(
                        factory = { context ->
                            prompt.createView(context).apply {
                                isSaveEnabled = false
                                isSaveFromParentEnabled = false
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        onReset = null,
                        onRelease = { prompt.releaseView(it) },
                    )
                    if (loading) {
                        Row(
                            Modifier.align(Alignment.Center)
                                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp))
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("正在加载安全验证…", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}
