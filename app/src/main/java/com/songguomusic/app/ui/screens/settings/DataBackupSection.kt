package com.songguomusic.app.ui.screens.settings

import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField

import com.songguomusic.app.ui.theme.SongText as Text

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.MainActivity
import com.songguomusic.app.data.backup.BackupCodec
import com.songguomusic.app.data.backup.LocalBackup
import com.songguomusic.app.data.backup.LocalBackupRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.update.UpdateActionButton
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val BackupExportSource = "settings_backup_export"
private const val BackupRestoreSource = "settings_backup_restore"
private val backupExportIme = PlatformTextInputInterceptor { request, next ->
    next.startInputMethod { info ->
        request.createInputConnection(info).also {
            info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
    }
}

@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DataBackupViewModel @Inject constructor(
    private val repository: LocalBackupRepository,
    private val player: PlayerController,
) : ViewModel() {
    var busy by mutableStateOf(false); private set
    var feedback by mutableStateOf(repository.consumeResult().orEmpty()); private set
    var preview by mutableStateOf<String?>(null); private set
    var restartReady by mutableStateOf(false); private set
    private var inspected: LocalBackup? = null
    private var exportPassword: CharArray? = null
    fun prepareExport(password: String) { clearPassword(); exportPassword = password.toCharArray() }
    fun clearPassword() { exportPassword?.fill('\u0000'); exportPassword = null }
    fun export(uri: Uri?) {
        val password = exportPassword ?: return
        exportPassword = null
        if (uri == null) { password.fill('\u0000'); return }
        execute {
            try {
                player.flushForLocalBackup()
                val result = repository.export(uri, password)
                val sizeText = formatBackupSize(result.bytes)
                val skippedNote = if (result.skippedUndecryptableCredentials > 0)
                    "（${result.skippedUndecryptableCredentials} 项失效账号登录态已跳过，恢复后重新登录即可）"
                else ""
                feedback = "备份已保存（$sizeText，含 ${result.listeningEvents} 条聆听记录、${result.playlists} 个本地歌单）$skippedNote，请妥善保管文件和密码"
            } finally { password.fill('\u0000') }
        }
    }
    fun inspect(uri: Uri, password: String) = execute {
        inspected = null; preview = null
        val chars = password.toCharArray()
        val backup = try { repository.inspect(uri, chars) } finally { chars.fill('\u0000') }
        inspected = backup
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(backup.createdAt))
        val eventsCount = backup.listeningRecords?.events?.size ?: 0
        val legacyDaysCount = backup.listeningRecords?.legacyDays?.size ?: 0
        val listeningDetail = buildString {
            append("含 $eventsCount 条聆听记录")
            if (legacyDaysCount > 0) append("、$legacyDaysCount 天早期汇总")
            append("、${backup.playlists.size} 个本地歌单、${backup.favorites.size} 首本地收藏")
        }
        val archiveSummary = backup.musicArchive?.let { "\n同时包含 ${it.memories.size} 条历史馆藏记录。" }
            ?: "\n这是早期格式备份；恢复后会以该备份内容替换当前本地数据。"
        preview = "备份时间：$date\n$listeningDetail，以及账号登录信息与全部设置。" + archiveSummary + "\n\n恢复会替换当前本地数据并重启应用，云端收藏和歌单不受影响。账号登录状态若已过期，需要重新登录。" +
            if (repository.sameDevice(backup)) "" else "\n\n这是来自其他设备或不同签名的备份：为避免本地歌曲标识错配，将保留本地歌单名称，但不迁移本地歌曲关联、自定义壁纸文件与播放队列；请按需重新扫描本地音乐。"
    }
    fun cancelPreview() { if (!busy) { inspected = null; preview = null } }
    fun restore() {
        val backup = inspected ?: return
        execute {
            repository.stage(backup)
            player.pausePlayback()
            // The finished preview keeps its content until the closing card returns to the button.
            inspected = null
            restartReady = true
            feedback = "恢复文件已准备好，重启后生效"
        }
    }
    private fun execute(block: suspend () -> Unit) {
        if (busy || restartReady) return
        busy = true; feedback = ""
        viewModelScope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                feedback = when {
                    error is IllegalArgumentException || error is IllegalStateException ->
                        error.message?.takeIf { it.any { char -> char in '\u4e00'..'\u9fff' } } ?: "备份文件不兼容或数据不完整"
                    error is SecurityException -> "无法访问文件，请重新选择保存位置或备份文件"
                    else -> "操作未完成，请检查文件、密码和剩余存储空间后重试"
                }
            } finally { busy = false }
        }
    }
    override fun onCleared() { clearPassword(); inspected = null }
}

/** Result callbacks and password/restore dialogs outlive the lazy card's composition. */
@Composable
internal fun rememberDataBackupSectionContent(
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    viewModel: DataBackupViewModel = hiltViewModel(),
    showDialogs: Boolean = true,
): @Composable () -> Unit {
    val context = LocalContext.current
    var passwordAction by remember { mutableStateOf<String?>(null) }
    var passwordPanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.song.songbackup"), viewModel::export)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { restoreUri = uri; passwordAction = "restore" }
    }
    LaunchedEffect(showDialogs, viewModel.restartReady) {
        if (!showDialogs && viewModel.restartReady) viewModel.cancelPreview()
    }
    val content: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().settingsDetailSurface(RoundedCornerShape(22.dp), touchLight = false).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("本地备份与恢复", style = MaterialTheme.typography.titleMedium)
            Text("加密保存记录、账号、歌单与设置，不含音频与封面。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                UpdateActionButton(label = "备份", onClick = {
                    passwordPanel?.takeIf { it.closing && it.canReopen }?.reopen()
                    passwordAction = "export"
                },
                    enabled = !viewModel.busy && !viewModel.restartReady,
                    containerColor = buttonContainerColor, borderColor = buttonBorderColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag(BackupExportSource)
                        .surfaceReturnTarget(BackupExportSource, cornerRadius = 14.dp))
                UpdateActionButton(label = "恢复", onClick = { open.launch(arrayOf("*/*")) },
                    enabled = !viewModel.busy && !viewModel.restartReady,
                    containerColor = buttonContainerColor, borderColor = buttonBorderColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag(BackupRestoreSource)
                        .surfaceReturnTarget(BackupRestoreSource, cornerRadius = 14.dp))
            }
            if (viewModel.busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("正在处理，请稍候…", style = MaterialTheme.typography.bodySmall) }
            if (viewModel.feedback.isNotBlank()) Text(viewModel.feedback, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("backup_feedback"))
            if (viewModel.restartReady) BackupAction("重启应用", { restart(context) })
        }
    }
    if (showDialogs) {
        CompositionLocalProvider(LocalSettingsDetailStyle provides false) {
            passwordAction?.let { action ->
                BackupPasswordDialog(export = action == "export", onDismiss = { passwordAction = null; restoreUri = null }, onConfirm = { password ->
                    passwordAction = null
                    if (action == "export") {
                        viewModel.prepareExport(password)
                        create.launch("SONG-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.songbackup")
                    } else { restoreUri?.let { viewModel.inspect(it, password) }; restoreUri = null }
                }, onPanelReady = { panel ->
                    passwordPanel = panel;
                    { if (passwordPanel === panel) passwordPanel = null }
                })
            }
            viewModel.preview?.let { summary ->
                val canAct = !viewModel.busy && !viewModel.restartReady
                BackupGlassCard(
                    title = "恢复备份",
                    sourceKey = BackupRestoreSource,
                    cardTag = "backup_restore_preview",
                    onDismiss = viewModel::cancelPreview,
                    dismissEnabled = canAct,
                ) {
                    val closeCompletedRestore = glassCommittedAction(viewModel::cancelPreview)
                    LaunchedEffect(viewModel.restartReady) {
                        if (viewModel.restartReady) closeCompletedRestore()
                    }
                    Text(summary, color = MaterialTheme.colorScheme.onSurface)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BackupAction("取消", glassDismissAction(viewModel::cancelPreview), canAct, Modifier.weight(1f))
                        BackupAction(if (viewModel.busy) "正在准备…" else "确认恢复", viewModel::restore, canAct,
                            Modifier.weight(1f).testTag("backup_confirm_restore"))
                    }
                }
            }
        }
    }
    return content
}

@Composable
private fun BackupPasswordDialog(export: Boolean, onDismiss: () -> Unit, onConfirm: (String) -> Unit,
    onPanelReady: ((GlassPanelMotion) -> (() -> Unit))? = null) {
    var password by remember { mutableStateOf("") }
    BackupGlassCard(
        title = if (export) "设置备份密码" else "输入备份密码",
        sourceKey = if (export) BackupExportSource else BackupRestoreSource,
        cardTag = if (export) "backup_export_password_card" else "backup_import_password_card",
        onDismiss = onDismiss,
        onPanelReady = onPanelReady,
    ) {
        val panel = LocalGlassPanelMotion.current
        val canEdit = panel?.let { !it.closing && !it.parentBackGestureActive } != false
        val submit = glassCommittedAction {
            val submitted = password
            password = ""
            onConfirm(submitted)
        }
        val canSubmit = canEdit && Character.codePointCount(password, 0, password.length) >= BackupCodec.MIN_PASSWORD_LENGTH
        val ink = MaterialTheme.colorScheme.onSurface
        val secondaryInk = MaterialTheme.colorScheme.onSurfaceVariant
        Text(if (export) "密码至少 ${BackupCodec.MIN_PASSWORD_LENGTH} 个字符，恢复时需要输入；忘记后无法找回。"
            else "输入创建这个备份时设置的密码。",
            style = MaterialTheme.typography.bodySmall,
            color = ink.copy(alpha = .84f))
        val passwordField: @Composable (Modifier) -> Unit = { modifier ->
            OutlinedTextField(
                value = password,
                onValueChange = { if (it.length <= BackupCodec.MAX_PASSWORD_LENGTH) password = it },
                modifier = modifier.testTag("backup_password"),
                label = { Text("备份密码") },
                shape = RoundedCornerShape(18.dp),
                enabled = canEdit,
                singleLine = true,
                visualTransformation = if (export) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = if (export) KeyboardOptions(autoCorrectEnabled = false)
                    else KeyboardOptions(keyboardType = KeyboardType.Password),
                colors = if (export) OutlinedTextFieldDefaults.colors(
                    focusedTextColor = ink, unfocusedTextColor = ink,
                    disabledTextColor = secondaryInk, cursorColor = ink,
                    focusedContainerColor = Color.White.copy(alpha = .07f), unfocusedContainerColor = Color.White.copy(alpha = .04f),
                    disabledContainerColor = Color.White.copy(alpha = .025f),
                    focusedBorderColor = Color.White.copy(alpha = .65f), unfocusedBorderColor = Color.White.copy(alpha = .25f),
                    focusedLabelColor = ink, unfocusedLabelColor = secondaryInk,
                ) else OutlinedTextFieldDefaults.colors(),
            )
        }
        if (export) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InterceptPlatformTextInput(backupExportIme) { passwordField(Modifier.weight(1f)) }
                GlassIconButton(
                    onClick = submit,
                    enabled = canSubmit,
                    modifier = Modifier.size(48.dp)
                        .border(1.dp, Color.White.copy(alpha = if (canSubmit) .35f else .15f), CircleShape)
                        .testTag("backup_password_confirm")
                        .semantics { contentDescription = "选择保存位置" },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color.White.copy(alpha = .10f), contentColor = ink,
                        disabledContainerColor = Color.White.copy(alpha = .035f),
                        disabledContentColor = ink.copy(alpha = .42f),
                    ),
                    trackSource = false,
                    elasticTap = true,
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(24.dp))
                }
            }
        } else {
            passwordField(Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BackupAction("取消", glassDismissAction(onDismiss), canEdit, Modifier.weight(1f))
                BackupAction("读取备份", submit, canSubmit, Modifier.weight(1f).testTag("backup_password_confirm"))
            }
        }
    }
}

@Composable
private fun BackupGlassCard(
    title: String,
    sourceKey: String,
    cardTag: String,
    onDismiss: () -> Unit,
    dismissEnabled: Boolean = true,
    onPanelReady: ((GlassPanelMotion) -> (() -> Unit))? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val overlayHost = rememberGlassDialogSiblingOverlayHost()
    LiquidGlassDialogFrame(
        title = title,
        song = null,
        glassColor = LocalLiquidGlassColor.current,
        onDismiss = onDismiss,
        dismissEnabled = dismissEnabled,
        buttonGlassExpansion = true,
        motionSourceKey = sourceKey,
        overlayHost = overlayHost,
        overlayTag = "${cardTag}_overlay",
        cardOpeningBounce = true,
        cardCenterYFraction = .5f,
        cardCenterAboveIme = true,
        reopenContentDescription = "重新展开$title",
        reopenTestTag = "${cardTag}_reopen",
        onPanelReady = onPanelReady,
    ) {
        Column(
            Modifier.fillMaxWidth().testTag(cardTag).verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
private fun BackupAction(label: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    UpdateActionButton(label, onClick, modifier, Color.White.copy(alpha = .06f), Color.White.copy(alpha = .20f),
        MaterialTheme.colorScheme.onSurface, enabled)
}

private fun formatBackupSize(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun restart(context: Context) {
    var current = context
    while (current is ContextWrapper && current !is Activity) current = current.baseContext
    (current as? Activity)?.finishAffinity()
    context.startActivity(Intent.makeRestartActivityTask(android.content.ComponentName(context, MainActivity::class.java)))
    android.os.Process.killProcess(android.os.Process.myPid())
}
