package com.songguomusic.app.update

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.songguomusic.app.R
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text

/** Feedback remains page-owned even while a lazy list has disposed the visible card. */
@Composable
internal fun rememberUpdateBackupActionsContent(
    modifier: Modifier = Modifier,
    ink: Color = MaterialTheme.colorScheme.onSurface,
    muted: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    compact: Boolean = false,
    buttonContainerColor: Color = ink.copy(alpha = 0.08f),
    buttonBorderColor: Color = muted.copy(alpha = 0.24f),
    initialFeedback: String? = null,
    initialFailedLink: String? = null,
): @Composable () -> Unit {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var feedback by remember(initialFeedback) { mutableStateOf(initialFeedback) }
    var failedLink by remember(initialFailedLink) { mutableStateOf(initialFailedLink) }
    val copyText: (String) -> Unit = { text ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: error("Clipboard unavailable")
        clipboard.setPrimaryClip(ClipData.newPlainText("松果SONG 专属版蓝奏云提取码", text))
    }
    val openExternal: (String) -> Unit = { url ->
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    val downloadNotice = "网页下载不经过 App 内校验；仅使用官方目录正式包。测试版不能覆盖，请勿卸载或清除数据。"
    return {
        Column(modifier.testTag("update_backup_downloads"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "备用下载",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                    )
                    Text(
                        text = "提取码：$UPDATE_BACKUP_EXTRACTION_CODE",
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                    )
                }
                LanzouBackupIconButton(
                    ink = ink,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        failedLink = UPDATE_BACKUP_SHARE_TEXT
                        when (UpdateBackupPolicy.openAndCopyCode(openExternal = openExternal, copyText = copyText)) {
                            LanzouOpenResult.OPENED_AND_COPIED -> {
                                feedback = null
                                AppNoticeCenter.post("已复制提取码 $UPDATE_BACKUP_EXTRACTION_CODE，正在打开蓝奏云")
                            }
                            LanzouOpenResult.OPENED_ONLY -> {
                                feedback = null
                                AppNoticeCenter.post("正在打开蓝奏云，提取码：$UPDATE_BACKUP_EXTRACTION_CODE")
                            }
                            LanzouOpenResult.COPIED_FALLBACK -> {
                                feedback = "无法打开浏览器，蓝奏云链接和提取码已复制。"
                                AppNoticeCenter.post("蓝奏云链接与提取码已复制")
                            }
                            LanzouOpenResult.UNAVAILABLE -> {
                                feedback = "无法打开或复制，请手动使用下方链接。"
                                AppNoticeCenter.post("无法打开蓝奏云链接", failure = true)
                            }
                        }
                    },
                )
            }
            if (compact) {
                Text(downloadNotice, style = MaterialTheme.typography.bodySmall, color = muted)
            }
            feedback?.let { message ->
                Text(message, style = MaterialTheme.typography.bodySmall, color = ink)
                if (message.contains("下方链接")) {
                    Text(failedLink.orEmpty(), style = MaterialTheme.typography.bodySmall, color = ink)
                }
            }
        }
    }
}

@Composable
private fun LanzouBackupIconButton(
    ink: Color,
    onClick: () -> Unit,
) {
    val motion = LocalSongMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.60f, stiffness = 700f),
        label = "lanzouIconScale",
    )
    val indication = rememberGlassIconIndication(GlassPressKind.Icon)
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = "打开蓝奏云并复制提取码" }
            .testTag("update_backup_lanzou_button")
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            contentAlignment = Alignment.Center,
        ) {
            UpdateLiquidGlassButtonBackdrop(
                shape = CircleShape,
                ink = ink,
                modifier = Modifier.matchParentSize(),
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(CircleShape)
                    .indication(interactionSource, indication),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.lanzou_cloud_mark),
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}
