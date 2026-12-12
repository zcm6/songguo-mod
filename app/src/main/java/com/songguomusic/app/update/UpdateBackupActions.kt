package com.songguomusic.app.update

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.delay

private const val BACKUP_DOWNLOAD_NOTICE =
    "网页下载不经过 App 内校验；仅使用官方目录正式包。测试版不能覆盖，请勿卸载或清除数据。"
private const val TRANSIENT_FEEDBACK_DURATION_MS = 4_000L

@Stable
internal class UpdateBackupActionsState(
    initialFeedback: String? = null,
    initialShowManualShareText: Boolean = false,
) {
    var feedback by mutableStateOf(initialFeedback)
        internal set
    var showManualShareText by mutableStateOf(initialShowManualShareText)
        internal set
    var feedbackAutoClear by mutableStateOf(false)
        internal set
    var transientFeedbackToken by mutableIntStateOf(0)
        internal set

    internal fun recordOutcome(outcome: BackupOpenOutcome) {
        transientFeedbackToken++
        showManualShareText = outcome.result == BackupActionResult.UNAVAILABLE
        feedbackAutoClear = outcome.result == BackupActionResult.OPENED && outcome.extractionCodeCopied
        feedback = when {
            feedbackAutoClear -> "已复制提取码 $UPDATE_BACKUP_EXTRACTION_CODE，正在打开蓝奏云…"
            outcome.result == BackupActionResult.OPENED -> null
            outcome.result == BackupActionResult.COPIED ->
                "无法打开浏览器，蓝奏云链接和提取码已复制。"
            else -> "无法打开或复制，请手动使用下方链接。"
        }
    }

    internal fun clearTransientFeedbackIfMatching(token: Int) {
        if (feedbackAutoClear && transientFeedbackToken == token) {
            feedback = null
            feedbackAutoClear = false
        }
    }
}

@Composable
private fun AutoClearTransientBackupFeedback(state: UpdateBackupActionsState) {
    val token = state.transientFeedbackToken
    val shouldAutoClear = state.feedback != null && state.feedbackAutoClear
    LaunchedEffect(shouldAutoClear, token) {
        if (!shouldAutoClear) return@LaunchedEffect
        delay(TRANSIENT_FEEDBACK_DURATION_MS)
        state.clearTransientFeedbackIfMatching(token)
    }
}

/** Feedback remains page-owned even while a lazy list has disposed the visible card. */
@Composable
internal fun rememberUpdateBackupActionsContent(
    modifier: Modifier = Modifier,
    ink: Color = MaterialTheme.colorScheme.onSurface,
    muted: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    compact: Boolean = false,
    buttonContainerColor: Color = ink.copy(alpha = 0.08f),
    buttonBorderColor: Color = muted.copy(alpha = 0.24f),
): @Composable () -> Unit {
    val state = remember { UpdateBackupActionsState() }
    AutoClearTransientBackupFeedback(state)
    return {
        UpdateBackupActionsSection(
            modifier = modifier,
            state = state,
            ink = ink,
            muted = muted,
            compact = compact,
            buttonContainerColor = buttonContainerColor,
            buttonBorderColor = buttonBorderColor,
            autoClearTransientFeedback = false,
        )
    }
}

@Composable
internal fun UpdateBackupActionsSection(
    modifier: Modifier = Modifier,
    state: UpdateBackupActionsState = remember { UpdateBackupActionsState() },
    ink: Color = MaterialTheme.colorScheme.onSurface,
    muted: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    compact: Boolean = false,
    buttonContainerColor: Color = ink.copy(alpha = 0.08f),
    buttonBorderColor: Color = muted.copy(alpha = 0.24f),
    autoClearTransientFeedback: Boolean = true,
) {
    if (autoClearTransientFeedback) {
        AutoClearTransientBackupFeedback(state)
    }
    val context = LocalContext.current
    val copyToClipboard: (String, String) -> Unit = { label, text ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: error("Clipboard unavailable")
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
    val copyCode: (String) -> Unit = { code ->
        copyToClipboard("松果SONG 蓝奏云提取码", code)
    }
    val copyLink: (String) -> Unit = { url ->
        copyToClipboard("松果SONG 专属版备用下载", url)
    }
    val openExternal: (String) -> Unit = { url ->
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    Column(modifier.testTag("update_backup_downloads"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "备用下载",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = ink,
        )
        Text(
            text = "GitHub 无法连接时，可通过蓝奏云下载。",
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        UpdateActionButton(
            label = "蓝奏云",
            onClick = {
                state.recordOutcome(
                    UpdateBackupPolicy.openWithExtractionCode(
                        openExternal = openExternal,
                        copyLink = copyLink,
                        copyExtractionCode = copyCode,
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth().testTag("update_backup_lanzou"),
            containerColor = buttonContainerColor,
            borderColor = buttonBorderColor,
            contentColor = ink,
        )
        Text(
            text = "蓝奏云无需登录 · 提取码 $UPDATE_BACKUP_EXTRACTION_CODE（点击自动复制提取码）",
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        // Keep installation guidance in fallback dialogs, not the settings cards.
        if (compact) {
            Text(BACKUP_DOWNLOAD_NOTICE, style = MaterialTheme.typography.bodySmall, color = muted)
        }
        state.feedback?.let { message ->
            Text(message, style = MaterialTheme.typography.bodySmall, color = ink)
            if (state.showManualShareText) {
                Text(UPDATE_BACKUP_SHARE_TEXT, style = MaterialTheme.typography.bodySmall, color = ink)
            }
        }
    }
}
