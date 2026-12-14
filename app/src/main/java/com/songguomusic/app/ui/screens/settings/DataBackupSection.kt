package com.songguomusic.app.ui.screens.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.MainActivity
import com.songguomusic.app.data.backup.BackupCodec
import com.songguomusic.app.data.backup.LocalBackup
import com.songguomusic.app.data.backup.LocalBackupRepository
import com.songguomusic.app.lyrics.computeLyricsSettingsFluidPose
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.ButtonGlassExpansion
import com.songguomusic.app.ui.components.ButtonGlassExpansionProfile
import com.songguomusic.app.ui.components.GlassDialogBackLease
import com.songguomusic.app.ui.components.GlassDialogBackTarget
import com.songguomusic.app.ui.components.GlassDialogSiblingOverlay
import com.songguomusic.app.ui.components.GlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalGlassReveal
import com.songguomusic.app.ui.components.LocalLiquidGlassColor
import com.songguomusic.app.ui.components.LocalModalSheetBackWindow
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.ModalSheetBackInterceptor
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.ProvideFloatingGlassBackdrop
import com.songguomusic.app.ui.components.SettingsCardPlacement
import com.songguomusic.app.ui.components.SettingsReferenceGlassBackground
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.SettingsReferenceGlassInk
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.SourceSurfaceReopenTarget
import com.songguomusic.app.ui.components.liquidTouchLight
import com.songguomusic.app.ui.components.nestedGlassFill
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.components.sharedTravelContentBlur
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.SourceReturnHandoff
import com.songguomusic.app.ui.motion.SourceReturnReceipt
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.cardBackPreviewProgress
import com.songguomusic.app.ui.motion.motionFrameRate
import com.songguomusic.app.ui.motion.rememberFloatingButtonCardBackdrop
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.visibleSurfaceAnchor
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import com.songguomusic.app.update.UpdateLiquidGlassButtonBackdrop
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val BackupExportSource = "settings_backup_export"
private const val BackupRestoreSource = "settings_backup_restore"
private const val BackupFluidCardCornerDp = 28f
private const val BackupFluidCardElevationDp = 12f
private val BackupConfirmEmerald = Color(0xFF34D87B)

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

private enum class BackupFluidCardKind {
    EXPORT_PASSWORD,
    RESTORE_PASSWORD,
    RESTORE_PREVIEW,
}

@Stable
private class BackupFluidCardState {
    var present by mutableStateOf(false)
        private set
    var kind by mutableStateOf(BackupFluidCardKind.EXPORT_PASSWORD)
        private set
    var closing by mutableStateOf(false)
        private set
    var session by mutableIntStateOf(0)
        private set
    var revision by mutableIntStateOf(0)
        private set
    var sourceAnchor by mutableStateOf<SurfaceAnchor?>(null)
        private set
    var targetBounds by mutableStateOf<Rect?>(null)
        private set
    var previewExit by mutableFloatStateOf(0f)
        private set
    var backGestureActive by mutableStateOf(false)
    private var needsReset = false
    private var pendingCommitAction: (() -> Unit)? = null

    val morphX = Animatable(0f)
    val morphY = Animatable(0f)
    val returnHandoff = SourceReturnHandoff()

    val motionActive: Boolean
        get() = present && (morphX.isRunning || morphY.isRunning || previewExit > 0f)

    fun consumeReset(): Boolean {
        if (!needsReset) return false
        needsReset = false
        return true
    }

    fun open(nextKind: BackupFluidCardKind, anchor: SurfaceAnchor?) {
        if (anchor == null) return
        val sameCardReopen = present && kind == nextKind
        kind = nextKind
        sourceAnchor = anchor
        pendingCommitAction = null
        returnHandoff.reclaim()
        previewExit = 0f
        backGestureActive = false
        closing = false
        revision++
        if (!sameCardReopen) {
            session++
            needsReset = true
            targetBounds = null
            present = true
        }
    }

    fun reopen(anchor: SurfaceAnchor?) {
        if (anchor != null) sourceAnchor = anchor
        pendingCommitAction = null
        returnHandoff.reclaim()
        previewExit = 0f
        backGestureActive = false
        closing = false
        revision++
    }

    fun updateAnchor(anchor: SurfaceAnchor?) {
        if (anchor != null) sourceAnchor = anchor
    }

    fun reportTarget(bounds: Rect) {
        if (bounds.width > 0f && bounds.height > 0f && targetBounds != bounds) {
            targetBounds = bounds
        }
    }

    fun close(afterClose: (() -> Unit)? = null) {
        if (!present || closing) return
        backGestureActive = false
        pendingCommitAction = afterClose
        closing = true
        revision++
    }

    fun beginPreview() {
        if (!present || closing) return
        backGestureActive = true
    }

    fun setPreview(progress: Float) {
        if (!present || closing) return
        previewExit = progress.coerceIn(0f, 1f)
    }

    fun cancelPreview() {
        backGestureActive = false
        previewExit = 0f
    }

    fun commitPreview() {
        backGestureActive = false
        close()
    }

    suspend fun finishClosed(onDismissed: (BackupFluidCardKind) -> Unit) {
        if (!closing) return
        returnHandoff.handBack()
        if (!closing) return
        val finishedKind = kind
        val commit = pendingCommitAction
        pendingCommitAction = null
        present = false
        closing = false
        previewExit = 0f
        targetBounds = null
        if (commit != null) commit() else onDismissed(finishedKind)
    }

    fun finishImmediately() {
        pendingCommitAction = null
        present = false
        closing = false
        previewExit = 0f
        backGestureActive = false
        targetBounds = null
    }
}

/** Result callbacks and fluid password/restore cards outlive the lazy card's composition. */
@Composable
internal fun rememberDataBackupSectionContent(
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    viewModel: DataBackupViewModel = hiltViewModel(),
    showDialogs: Boolean = true,
): @Composable () -> Unit {
    val context = LocalContext.current
    val surfaceSource = LocalSurfaceSource.current
    val hostCandidate = if (Build.VERSION.SDK_INT >= 33) rememberGlassDialogSiblingOverlayHost() else null
    val host = remember(hostCandidate) { hostCandidate?.takeIf { it.canAttach() } }
    val fluidCard = remember { BackupFluidCardState() }
    var fallbackPasswordAction by remember { mutableStateOf<String?>(null) }
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.song.songbackup"), viewModel::export)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            restoreUri = uri
            val anchor = surfaceSource.returnAnchor(BackupRestoreSource)
            if (host != null && anchor != null) {
                fluidCard.open(BackupFluidCardKind.RESTORE_PASSWORD, anchor)
            } else {
                fallbackPasswordAction = "restore"
            }
        }
    }

    LaunchedEffect(showDialogs, viewModel.restartReady) {
        if (!showDialogs) {
            if (fluidCard.present) fluidCard.finishImmediately()
            fallbackPasswordAction = null
            if (viewModel.restartReady) viewModel.cancelPreview()
        }
    }

    // Open the restore preview card from the Restore icon button once inspection succeeds.
    LaunchedEffect(viewModel.preview, showDialogs, host) {
        if (showDialogs && viewModel.preview != null && host != null) {
            val anchor = surfaceSource.returnAnchor(BackupRestoreSource)
            if (anchor != null && (!fluidCard.present || fluidCard.kind != BackupFluidCardKind.RESTORE_PREVIEW)) {
                fluidCard.open(BackupFluidCardKind.RESTORE_PREVIEW, anchor)
            }
        }
    }

    val content: @Composable () -> Unit = {
        val ink = MaterialTheme.colorScheme.onSurface
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val haptic = LocalHapticFeedback.current
        val actionsEnabled = !viewModel.busy && !viewModel.restartReady
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .settingsDetailSurface(RoundedCornerShape(22.dp), touchLight = false)
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            BackupActionRow(
                title = "备份到本地",
                subtitle = "加密保存记录、账号、歌单与设置，不含音频与封面",
                glyph = SoftLiquidGlyph.BACKUP_EXPORT,
                sourceKey = BackupExportSource,
                buttonDescription = "备份到本地",
                enabled = actionsEnabled,
                ink = ink,
                muted = muted,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val anchor = surfaceSource.returnAnchor(BackupExportSource)
                    if (host != null && anchor != null) {
                        fluidCard.open(BackupFluidCardKind.EXPORT_PASSWORD, anchor)
                    } else {
                        anchor?.let { a -> surfaceSource.recordAnchor(a) { surfaceSource.returnAnchor(BackupExportSource) } }
                        fallbackPasswordAction = "export"
                    }
                },
            )
            BackupActionRow(
                title = "从备份恢复",
                subtitle = "导入加密备份文件并还原本地数据",
                glyph = SoftLiquidGlyph.BACKUP_IMPORT,
                sourceKey = BackupRestoreSource,
                buttonDescription = "从备份恢复",
                enabled = actionsEnabled,
                ink = ink,
                muted = muted,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    surfaceSource.returnAnchor(BackupRestoreSource)?.let { a ->
                        surfaceSource.recordAnchor(a) { surfaceSource.returnAnchor(BackupRestoreSource) }
                    }
                    open.launch(arrayOf("*/*"))
                },
            )
            AnimatedVisibility(visible = viewModel.busy || viewModel.feedback.isNotBlank() || viewModel.restartReady) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (viewModel.busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("正在处理，请稍候…", style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                    if (viewModel.feedback.isNotBlank()) {
                        Text(
                            text = viewModel.feedback,
                            style = MaterialTheme.typography.bodySmall,
                            color = ink,
                            modifier = Modifier.testTag("backup_feedback"),
                        )
                    }
                    if (viewModel.restartReady) {
                        BackupAction("重启应用", { restart(context) })
                    }
                }
            }
        }
    }

    if (showDialogs) {
        if (host != null && fluidCard.present) {
            val activeSourceKey = if (fluidCard.kind == BackupFluidCardKind.EXPORT_PASSWORD) {
                BackupExportSource
            } else {
                BackupRestoreSource
            }
            val activeGlyph = if (fluidCard.kind == BackupFluidCardKind.EXPORT_PASSWORD) {
                SoftLiquidGlyph.BACKUP_EXPORT
            } else {
                SoftLiquidGlyph.BACKUP_IMPORT
            }
            val activeTitle = when (fluidCard.kind) {
                BackupFluidCardKind.EXPORT_PASSWORD -> "设置备份密码"
                BackupFluidCardKind.RESTORE_PASSWORD -> "输入备份密码"
                BackupFluidCardKind.RESTORE_PREVIEW -> "恢复备份"
            }
            val activeCardTag = when (fluidCard.kind) {
                BackupFluidCardKind.EXPORT_PASSWORD -> "backup_export_password_card"
                BackupFluidCardKind.RESTORE_PASSWORD -> "backup_import_password_card"
                BackupFluidCardKind.RESTORE_PREVIEW -> "backup_restore_preview"
            }
            val dismissAllowed = when (fluidCard.kind) {
                BackupFluidCardKind.RESTORE_PREVIEW -> !viewModel.busy && !viewModel.restartReady
                else -> true
            }
            val backdrop = rememberFloatingButtonCardBackdrop(
                retained = null,
                allowRootCapture = true,
                inherited = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current,
            )
            CompositionLocalProvider(
                LocalSettingsDetailStyle provides false,
                LocalPopupCoverBackdrop provides backdrop,
            ) {
                GlassDialogSiblingOverlay(
                    host = host,
                    onHostLost = {
                        fluidCard.finishImmediately()
                        restoreUri = null
                    },
                    overlayTag = "${activeCardTag}_overlay",
                    softInputAdjustMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
                ) {
                    BackupFluidCardOverlayHost(
                        state = fluidCard,
                        host = host,
                        title = activeTitle,
                        cardTag = activeCardTag,
                        sourceGlyph = activeGlyph,
                        glassColor = LocalLiquidGlassColor.current,
                        sourceAnchor = { surfaceSource.returnAnchor(activeSourceKey) },
                        dismissEnabled = dismissAllowed,
                        onDismissed = { finishedKind ->
                            when (finishedKind) {
                                BackupFluidCardKind.RESTORE_PASSWORD -> restoreUri = null
                                BackupFluidCardKind.RESTORE_PREVIEW -> viewModel.cancelPreview()
                                BackupFluidCardKind.EXPORT_PASSWORD -> Unit
                            }
                        },
                    ) { canEdit, requestClose ->
                        when (fluidCard.kind) {
                            BackupFluidCardKind.EXPORT_PASSWORD,
                            BackupFluidCardKind.RESTORE_PASSWORD -> {
                                val export = fluidCard.kind == BackupFluidCardKind.EXPORT_PASSWORD
                                BackupPasswordFields(
                                    export = export,
                                    canEdit = canEdit,
                                    autoFocusReady = !fluidCard.closing && fluidCard.morphX.value >= 0.85f,
                                    onSubmit = { submitted ->
                                        requestClose {
                                            if (export) {
                                                viewModel.prepareExport(submitted)
                                                create.launch(
                                                    "SONG-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.songbackup",
                                                )
                                            } else {
                                                restoreUri?.let { viewModel.inspect(it, submitted) }
                                                restoreUri = null
                                            }
                                        }
                                    },
                                )
                            }
                            BackupFluidCardKind.RESTORE_PREVIEW -> {
                                val summary = viewModel.preview.orEmpty()
                                val canAct = canEdit && !viewModel.busy && !viewModel.restartReady
                                LaunchedEffect(viewModel.restartReady) {
                                    if (viewModel.restartReady) requestClose { viewModel.cancelPreview() }
                                }
                                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    BackupGlassPillAction(
                                        label = "取消",
                                        enabled = canAct,
                                        primary = false,
                                        modifier = Modifier.weight(1f),
                                        onClick = { requestClose(null) },
                                    )
                                    BackupGlassPillAction(
                                        label = if (viewModel.busy) "正在准备…" else "确认恢复",
                                        enabled = canAct,
                                        primary = true,
                                        modifier = Modifier.weight(1f).testTag("backup_confirm_restore"),
                                        onClick = viewModel::restore,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else if (host == null) {
            CompositionLocalProvider(LocalSettingsDetailStyle provides false) {
                fallbackPasswordAction?.let { action ->
                    val export = action == "export"
                    BackupFallbackGlassCard(
                        title = if (export) "设置备份密码" else "输入备份密码",
                        sourceKey = if (export) BackupExportSource else BackupRestoreSource,
                        cardTag = if (export) "backup_export_password_card" else "backup_import_password_card",
                        onDismiss = { fallbackPasswordAction = null; restoreUri = null },
                    ) { dismiss ->
                        BackupPasswordFields(
                            export = export,
                            canEdit = true,
                            autoFocusReady = true,
                            onSubmit = { submitted ->
                                fallbackPasswordAction = null
                                dismiss()
                                if (export) {
                                    viewModel.prepareExport(submitted)
                                    create.launch(
                                        "SONG-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.songbackup",
                                    )
                                } else {
                                    restoreUri?.let { viewModel.inspect(it, submitted) }
                                    restoreUri = null
                                }
                            },
                        )
                    }
                }
                viewModel.preview?.let { summary ->
                    val canAct = !viewModel.busy && !viewModel.restartReady
                    BackupFallbackGlassCard(
                        title = "恢复备份",
                        sourceKey = BackupRestoreSource,
                        cardTag = "backup_restore_preview",
                        onDismiss = viewModel::cancelPreview,
                        dismissEnabled = canAct,
                    ) { dismiss ->
                        LaunchedEffect(viewModel.restartReady) {
                            if (viewModel.restartReady) {
                                dismiss()
                                viewModel.cancelPreview()
                            }
                        }
                        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            BackupGlassPillAction("取消", canAct, false, Modifier.weight(1f), dismiss)
                            BackupGlassPillAction(
                                if (viewModel.busy) "正在准备…" else "确认恢复",
                                canAct,
                                true,
                                Modifier.weight(1f).testTag("backup_confirm_restore"),
                                viewModel::restore,
                            )
                        }
                    }
                }
            }
        }
    }
    return content
}

@Composable
private fun BackupPasswordFields(
    export: Boolean,
    canEdit: Boolean,
    autoFocusReady: Boolean,
    onSubmit: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val haptic = LocalHapticFeedback.current
    val motion = LocalSongMotion.current
    val ink = MaterialTheme.colorScheme.onSurface
    val canSubmit = canEdit && Character.codePointCount(password, 0, password.length) >= BackupCodec.MIN_PASSWORD_LENGTH

    // Wait until the liquid-glass pour settles near its final size before opening the IME.
    var didAutoFocus by remember { mutableStateOf(false) }
    LaunchedEffect(autoFocusReady) {
        if (autoFocusReady && !didAutoFocus) {
            didAutoFocus = true
            delay(40L)
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    val commitSubmit: () -> Unit = {
        if (canSubmit) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            val submitted = password
            password = ""
            keyboard?.hide()
            onSubmit(submitted)
        }
    }

    val fieldFillAlpha by animateFloatAsState(
        targetValue = if (focused) 0.115f else 0.068f,
        animationSpec = motion.optical(160),
        label = "backupFieldFill",
    )
    val borderTopAlpha by animateFloatAsState(
        targetValue = if (focused) 0.50f else 0.24f,
        animationSpec = motion.optical(160),
        label = "backupFieldBorderTop",
    )
    val borderBottomAlpha by animateFloatAsState(
        targetValue = if (focused) 0.26f else 0.11f,
        animationSpec = motion.optical(160),
        label = "backupFieldBorderBottom",
    )

    val capsuleShape = remember { RoundedCornerShape(percent = 50) }

    Text(
        text = if (export) "至少 ${BackupCodec.MIN_PASSWORD_LENGTH} 位字符，恢复时需输入，忘记后无法找回"
        else "输入创建这个备份时设置的密码",
        style = MaterialTheme.typography.bodySmall,
        color = ink.copy(alpha = 0.72f),
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val inputCapsule: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(capsuleShape)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.14f),
                            0.45f to Color.White.copy(alpha = fieldFillAlpha),
                            1f to Color.White.copy(alpha = fieldFillAlpha + 0.04f),
                        ),
                        capsuleShape,
                    )
                    .border(
                        width = 1.dp,
                        brush = Brush.verticalGradient(
                            0f to Color.White.copy(alpha = borderTopAlpha),
                            1f to Color.White.copy(alpha = borderBottomAlpha),
                        ),
                        shape = capsuleShape,
                    )
                    .padding(start = 18.dp, end = if (password.isNotEmpty()) 8.dp else 18.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (password.isEmpty()) {
                            Text(
                                text = if (export) "输入至少 ${BackupCodec.MIN_PASSWORD_LENGTH} 位密码" else "输入密码",
                                style = MaterialTheme.typography.bodyMedium,
                                color = ink.copy(alpha = 0.42f),
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            value = password,
                            onValueChange = { if (it.length <= BackupCodec.MAX_PASSWORD_LENGTH) password = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .testTag("backup_password"),
                            enabled = canEdit,
                            singleLine = true,
                            interactionSource = interactionSource,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = ink),
                            cursorBrush = SolidColor(ink),
                            visualTransformation = if (export) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = if (export) KeyboardType.Text else KeyboardType.Password,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { commitSubmit() }),
                        )
                    }
                    if (password.isNotEmpty() && canEdit) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.10f), CircleShape)
                                .clickable(role = Role.Button) { password = "" }
                                .semantics { contentDescription = "清空密码" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = ink.copy(alpha = 0.70f),
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }
        }
        if (export) {
            InterceptPlatformTextInput(backupExportIme) { inputCapsule() }
        } else {
            inputCapsule()
        }

        BackupPasswordConfirmButton(
            enabled = canSubmit,
            contentDescription = if (export) "选择保存位置" else "读取备份",
            ink = ink,
            onClick = commitSubmit,
        )
    }
}

@Composable
private fun BackupPasswordConfirmButton(
    enabled: Boolean,
    contentDescription: String,
    ink: Color,
    onClick: () -> Unit,
) {
    val motion = LocalSongMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val indication = rememberGlassIconIndication(GlassPressKind.Icon)
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.90f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.58f, stiffness = 700f),
        label = "backupConfirmScale",
    )
    val fillTop by animateColorAsState(
        targetValue = if (enabled) BackupConfirmEmerald.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.08f),
        animationSpec = motion.optical(180),
        label = "backupConfirmFillTop",
    )
    val fillBottom by animateColorAsState(
        targetValue = if (enabled) BackupConfirmEmerald.copy(alpha = 0.90f) else Color.White.copy(alpha = 0.04f),
        animationSpec = motion.optical(180),
        label = "backupConfirmFillBottom",
    )
    val rimAlpha by animateFloatAsState(
        targetValue = if (enabled) 0.62f else 0.18f,
        animationSpec = motion.optical(180),
        label = "backupConfirmRim",
    )
    val iconTint by animateColorAsState(
        targetValue = if (enabled) Color.White else ink.copy(alpha = 0.36f),
        animationSpec = motion.optical(160),
        label = "backupConfirmIcon",
    )
    Box(
        modifier = Modifier
            .size(46.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(Brush.verticalGradient(0f to fillTop, 1f to fillBottom), CircleShape)
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = rimAlpha),
                    1f to Color.White.copy(alpha = rimAlpha * 0.45f),
                ),
                shape = CircleShape,
            )
            .indication(interactionSource, indication)
            .testTag("backup_password_confirm")
            .semantics { this.contentDescription = contentDescription }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
private fun BackupGlassPillAction(
    label: String,
    enabled: Boolean,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier
            .heightIn(min = 44.dp)
            .nestedGlassFill(CircleShape, strength = if (!enabled) 0.05f else if (primary) 0.18f else 0.09f)
            .liquidTouchLight(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = ink.copy(alpha = if (enabled) 1f else 0.42f),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun BackupFluidCardOverlayHost(
    state: BackupFluidCardState,
    host: GlassDialogSiblingOverlayHost,
    title: String,
    cardTag: String,
    sourceGlyph: SoftLiquidGlyph,
    glassColor: Color,
    sourceAnchor: () -> SurfaceAnchor?,
    dismissEnabled: Boolean,
    onDismissed: (BackupFluidCardKind) -> Unit,
    body: @Composable ColumnScope.(canEdit: Boolean, requestClose: ((() -> Unit)?) -> Unit) -> Unit,
) {
    val latestSource by rememberUpdatedState(sourceAnchor)
    val latestMotion by rememberUpdatedState(LocalSongMotion.current)
    val latestDismissed by rememberUpdatedState(onDismissed)
    val latestDismissEnabled by rememberUpdatedState(dismissEnabled)
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val backLease = remember(state) { GlassDialogBackLease() }

    SideEffect { state.updateAnchor(latestSource()) }
    DisposableEffect(state) {
        onDispose {
            backLease.dispose()
            state.backGestureActive = false
        }
    }

    val closeWithKeyboardCleanup: ((() -> Unit)?) -> Unit = { afterClose ->
        keyboard?.hide()
        focusManager.clearFocus(force = true)
        state.close(afterClose)
    }

    LaunchedEffect(state.present, state.closing) {
        if (state.closing) {
            keyboard?.hide()
            focusManager.clearFocus(force = true)
            host.ownerView.requestFocus()
        }
    }

    val targetReady = state.targetBounds != null
    LaunchedEffect(state.session, state.closing, targetReady, latestMotion.animationsEnabled) {
        if (!state.present) return@LaunchedEffect
        if (state.consumeReset()) {
            state.morphX.snapTo(0f)
            state.morphY.snapTo(0f)
        }
        if (!state.closing) {
            if (!targetReady) return@LaunchedEffect
            if (!latestMotion.animationsEnabled) {
                state.morphX.snapTo(1f)
                state.morphY.snapTo(1f)
            } else {
                // Coupled liquid springs pouring directly out of the circular backup/restore button.
                coroutineScope {
                    launch {
                        state.morphX.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = 0.68f,
                                stiffness = 360f,
                                visibilityThreshold = 0.0005f,
                            ),
                        )
                    }
                    launch {
                        state.morphY.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = 0.72f,
                                stiffness = 290f,
                                visibilityThreshold = 0.0005f,
                            ),
                        )
                    }
                }
            }
        } else {
            val preview = state.previewExit
            if (preview > 0f) {
                val factor = 1f - 0.26f * preview
                state.morphX.snapTo((state.morphX.value * factor).coerceAtLeast(0f))
                state.morphY.snapTo((state.morphY.value * factor).coerceAtLeast(0f))
                state.cancelPreview()
            }
            if (!latestMotion.animationsEnabled || !targetReady) {
                state.morphX.snapTo(0f)
                state.morphY.snapTo(0f)
            } else {
                coroutineScope {
                    launch {
                        state.morphY.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = 0.82f,
                                stiffness = 460f,
                                visibilityThreshold = 0.0005f,
                            ),
                        )
                    }
                    launch {
                        state.morphX.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(
                                dampingRatio = 0.80f,
                                stiffness = 390f,
                                visibilityThreshold = 0.0005f,
                            ),
                        )
                    }
                }
            }
            if (state.closing && abs(state.morphX.value) <= 0.01f && abs(state.morphY.value) <= 0.01f) {
                state.finishClosed(latestDismissed)
            }
        }
    }

    val livePose by remember(state, density.density) {
        derivedStateOf {
            val source = state.sourceAnchor?.bounds ?: return@derivedStateOf null
            val target = state.targetBounds ?: source
            computeLyricsSettingsFluidPose(
                source = source,
                target = target,
                morphX = state.morphX.value,
                morphY = state.morphY.value,
                velocityX = state.morphX.velocity,
                velocityY = state.morphY.velocity,
                closing = state.closing,
                previewExit = state.previewExit,
                density = density.density,
            )
        }
    }

    // Atomically conceal the original 44dp liquid-glass button while the overlay owns its pixels.
    val fullSource = state.sourceAnchor?.visual
    val sourceToken = remember { Any() }
    DisposableEffect(fullSource, state) {
        val conceal = {
            fullSource?.consumers?.set(sourceToken) { if (state.present) 1f else 0f }
            Unit
        }
        conceal()
        if (fullSource != null) {
            state.returnHandoff.bind(
                token = sourceToken,
                release = {
                    val painted = fullSource.awaitVisibleDraw(sourceToken)
                    fullSource.consumers.remove(sourceToken)
                    if (!fullSource.available || fullSource.replaced()) {
                        fullSource.cancelVisibleDraw(sourceToken, painted)
                        SourceReturnReceipt(null)
                    } else {
                        SourceReturnReceipt(painted) { fullSource.cancelVisibleDraw(sourceToken, painted) }
                    }
                },
                conceal = conceal,
            )
        }
        onDispose {
            state.returnHandoff.unbind(sourceToken)
            fullSource?.cancelVisibleDraw(sourceToken)
            fullSource?.consumers?.remove(sourceToken)
        }
    }

    val resolveBack = {
        val revision = state.revision
        GlassDialogBackTarget(
            onStarted = {
                if (latestDismissEnabled) {
                    keyboard?.hide()
                    state.beginPreview()
                }
            },
            onProgressed = {
                if (latestDismissEnabled && state.revision == revision && latestMotion.animationsEnabled) {
                    state.setPreview(cardBackPreviewProgress(it))
                }
            },
            onCancelled = { if (state.revision == revision) state.cancelPreview() },
            onCommitted = {
                if (latestDismissEnabled && state.revision == revision) {
                    focusManager.clearFocus(force = true)
                    state.commitPreview()
                }
            },
            onCommitWithoutPreview = {
                if (latestDismissEnabled && state.revision == revision) closeWithKeyboardCleanup(null)
            },
        )
    }
    val latestResolve by rememberUpdatedState(resolveBack)

    Box(Modifier.fillMaxSize().zIndex(105f).then(if (state.present && !state.closing) Modifier.focusGroup() else Modifier)) {
        key(state.session) {
            val bodyLayer = rememberGraphicsLayer()
            var recordedSize by remember { mutableStateOf(IntSize.Zero) }
            var overlayOrigin by remember { mutableStateOf(Offset.Zero) }

            CompositionLocalProvider(
                LocalModalSheetBackWindow provides host.window,
                LocalGlassComponent provides GlassComponent.OTHER,
                LocalPlaybackGlassOptics provides false,
                LocalGlassReveal provides { livePose?.glassPose?.opticalProgress ?: 0f },
            ) {
                ModalSheetBackInterceptor(
                    onBack = { backLease.commit { latestResolve() } },
                    onStarted = { backLease.start { latestResolve() } },
                    onProgressed = { backLease.progress(it) },
                    onCancelled = { backLease.cancel() },
                )

                ProvideFloatingGlassBackdrop {
                    Box(
                        Modifier.fillMaxSize()
                            .motionFrameRate { state.motionActive }
                            .onGloballyPositioned { overlayOrigin = it.localToScreen(Offset.Zero) },
                    ) {
                        // 1. Outside tap shield
                        if (!state.closing && dismissEnabled) {
                            BackupFluidOutsideShield(
                                cardBounds = { livePose?.glassPose?.bounds },
                                onOutsideTap = { closeWithKeyboardCleanup(null) },
                            )
                        }

                        // 2. Real Backdrop GPU SDF liquid-glass carrier + live card body projection
                        val glassAnchorProvider = remember(state) {
                            { state.sourceAnchor?.copy(embeddedIcon = false) }
                        }
                        val expansion = remember(state, density.density) {
                            ButtonGlassExpansion(
                                progress = { livePose?.glassPose?.opticalProgress ?: 0f },
                                anchor = glassAnchorProvider,
                                markDrawn = {},
                                radius = with(density) { BackupFluidCardCornerDp.dp.toPx() },
                                density = density.density,
                                profile = ButtonGlassExpansionProfile.POPOVER,
                                expandedElevationDp = BackupFluidCardElevationDp,
                                velocity = { livePose?.glassPose?.opticalVelocity ?: 0f },
                                returnHandoff = state.returnHandoff,
                                poseProvider = { livePose?.glassPose },
                                sourceIdentityEnabled = false,
                                alignCarrierToOutline = true,
                                accountFusionEnabled = true,
                            )
                        }
                        val contentPaint = remember { Paint() }
                        val aperturePath = remember { Path() }
                        val contentBlur = remember(density.density) { sharedTravelContentBlur(density.density) }

                        Layout(
                            modifier = Modifier.fillMaxSize(),
                            content = {
                                Box(
                                    Modifier.graphicsLayer {
                                        val pose = livePose
                                        scaleX = pose?.overshootScaleX ?: 1f
                                        scaleY = pose?.overshootScaleY ?: 1f
                                        clip = false
                                    }.then(expansion.motionModifier(trackSource = false)).drawWithContent {
                                        drawContent()
                                        val pose = livePose ?: return@drawWithContent
                                        val glass = pose.glassPose
                                        val alpha = glass.contentAlpha
                                        if (!bodyLayer.isReleased && recordedSize.width > 0 &&
                                            recordedSize.height > 0 && alpha > 0.001f
                                        ) {
                                            val aperture = glass.bounds.translate(center - glass.shellBounds.center)
                                            aperturePath.reset()
                                            aperturePath.addRoundRect(
                                                RoundRect(aperture, CornerRadius(glass.cornerRadiusPx)),
                                            )
                                            val blurIdx = (pose.contentBlur * (contentBlur.lastIndex.coerceAtMost(5)))
                                                .roundToInt().coerceIn(0, contentBlur.lastIndex)
                                            val blurEffect = contentBlur[blurIdx]
                                            if (bodyLayer.renderEffect !== blurEffect) {
                                                bodyLayer.renderEffect = blurEffect
                                            }
                                            clipPath(aperturePath) {
                                                val scaleFactor = pose.contentScale.coerceAtLeast(0.01f)
                                                val topLeft = aperture.center - Offset(
                                                    bodyLayer.size.width * scaleFactor * 0.5f,
                                                    bodyLayer.size.height * scaleFactor * 0.5f,
                                                )
                                                if (alpha < 0.999f) {
                                                    contentPaint.alpha = alpha
                                                    drawContext.canvas.saveLayer(aperture, contentPaint)
                                                }
                                                translate(topLeft.x, topLeft.y) {
                                                    if (scaleFactor == 1f) drawLayer(bodyLayer)
                                                    else scale(scaleFactor, scaleFactor, Offset.Zero) {
                                                        drawLayer(bodyLayer)
                                                    }
                                                }
                                                if (alpha < 0.999f) drawContext.canvas.restore()
                                            }
                                        }
                                    },
                                ) {
                                    SettingsReferenceGlassBackground(
                                        shape = RoundedCornerShape(BackupFluidCardCornerDp.dp),
                                        modifier = Modifier.matchParentSize().then(expansion.carrierModifier()),
                                        glassColor = glassColor,
                                        expansion = expansion,
                                        playbackMaterial = true,
                                        settingsTransmission = true,
                                    )
                                }
                            },
                        ) { measurables, constraints ->
                            val target = state.targetBounds ?: livePose?.glassPose?.bounds
                            val w = target?.width?.roundToInt()?.coerceAtLeast(1) ?: 1
                            val h = target?.height?.roundToInt()?.coerceAtLeast(1) ?: 1
                            val child = measurables.single().measure(Constraints.fixed(w, h))
                            if (target != null) expansion.updateDestination(target)
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                if (target != null) {
                                    child.place(
                                        (target.left - overlayOrigin.x).roundToInt(),
                                        (target.top - overlayOrigin.y).roundToInt(),
                                    )
                                }
                            }
                        }

                        // 3. Source-anchored interactive card body (anchored right at the button's original Y!)
                        CompositionLocalProvider(
                            LocalGlassDarkInk provides true,
                            LocalModalSheetBackWindow provides null,
                        ) {
                            GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
                                SettingsCardPlacement(
                                    anchor = { state.sourceAnchor },
                                    onPlaced = state::reportTarget,
                                    placeContent = { !state.closing },
                                    horizontalPadding = PageCardMetrics.HorizontalPadding,
                                ) {
                                    val canEdit = !state.closing && !state.backGestureActive
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .heightIn(max = 460.dp)
                                            .graphicsLayer {
                                                val live = livePose?.glassPose
                                                val native = state.targetBounds
                                                if (live == null || native == null) {
                                                    alpha = 0f
                                                } else {
                                                    val offset = live.bounds.center - native.center
                                                    translationX = offset.x
                                                    translationY = offset.y
                                                    alpha = 1f
                                                    shape = object : Shape {
                                                        override fun createOutline(
                                                            size: Size,
                                                            layoutDirection: LayoutDirection,
                                                            density: Density,
                                                        ): Outline {
                                                            val left = (size.width - live.bounds.width) * 0.5f
                                                            val top = (size.height - live.bounds.height) * 0.5f
                                                            return Outline.Rounded(
                                                                RoundRect(
                                                                    Rect(left, top, left + live.bounds.width, top + live.bounds.height),
                                                                    CornerRadius(live.cornerRadiusPx),
                                                                ),
                                                            )
                                                        }
                                                    }
                                                    clip = true
                                                }
                                            }
                                            .pointerInput(state) {
                                                awaitEachGesture {
                                                    val down = awaitFirstDown(
                                                        requireUnconsumed = false,
                                                        pass = PointerEventPass.Initial,
                                                    )
                                                    val interactive = !state.closing &&
                                                        (livePose?.glassPose?.contentAlpha ?: 0f) >= 0.45f
                                                    if (!interactive) {
                                                        down.consume()
                                                        do {
                                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                                            event.changes.forEach { it.consume() }
                                                        } while (event.changes.any { it.pressed })
                                                    }
                                                }
                                            }
                                            .drawWithContent {
                                                bodyLayer.record { this@drawWithContent.drawContent() }
                                                if (recordedSize != bodyLayer.size) recordedSize = bodyLayer.size
                                            }
                                            .then(if (!state.closing) Modifier else Modifier.clearAndSetSemantics {})
                                            .testTag(cardTag)
                                            .semantics { paneTitle = title },
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 20.dp, end = 9.dp, top = 9.dp, bottom = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = title,
                                                modifier = Modifier.weight(1f),
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = SettingsReferenceGlassInk,
                                            )
                                            GlassIconButton(
                                                onClick = { closeWithKeyboardCleanup(null) },
                                                enabled = dismissEnabled && canEdit,
                                                modifier = Modifier.testTag("${cardTag}_close"),
                                                trackSource = false,
                                                elasticTap = true,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Close,
                                                    contentDescription = "关闭",
                                                    tint = SettingsReferenceGlassInk,
                                                )
                                            }
                                        }
                                        HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = 0.09f))
                                        Column(
                                            modifier = Modifier
                                                .weight(1f, fill = false)
                                                .fillMaxWidth()
                                                .verticalScroll(rememberScrollState())
                                                .padding(horizontal = 18.dp, vertical = 14.dp),
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            body(canEdit, closeWithKeyboardCleanup)
                                        }
                                    }
                                }
                            }
                        }

                        // 4. Independent travelling Soft Liquid backup/restore icon inside the liquid pearl
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .zIndex(110f)
                                .graphicsLayer {
                                    val pose = livePose
                                    if (state.returnHandoff.sourceOwnsPixels || pose == null || pose.glyphAlpha <= 0.001f) {
                                        alpha = 0f
                                        renderEffect = null
                                    } else {
                                        val localCenter = pose.glyphCenter - overlayOrigin
                                        translationX = localCenter.x - size.width * 0.5f
                                        translationY = localCenter.y - size.height * 0.5f
                                        scaleX = pose.glyphScale.coerceAtLeast(0.01f)
                                        scaleY = pose.glyphScale.coerceAtLeast(0.01f)
                                        alpha = pose.glyphAlpha
                                        val blurIdx = (pose.glyphBlur * (contentBlur.lastIndex.coerceAtMost(4)))
                                            .roundToInt().coerceIn(0, contentBlur.lastIndex)
                                        renderEffect = contentBlur[blurIdx]
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            SoftLiquidIcon(
                                glyph = sourceGlyph,
                                tint = SoftLiquidPearlWhite,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                            )
                        }

                        // 5. Reopen target over the source icon while closing
                        SourceSurfaceReopenTarget(
                            enabled = state.closing,
                            sourceAnchor = latestSource,
                            movingCardBounds = { livePose?.glassPose?.bounds ?: Rect.Zero },
                            keyboardSelectable = false,
                            contentDescription = "重新展开$title",
                            testTag = "${cardTag}_reopen",
                            onReopen = { state.reopen(latestSource()) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupFluidOutsideShield(
    cardBounds: () -> Rect?,
    onOutsideTap: () -> Unit,
) {
    val latestBounds by rememberUpdatedState(cardBounds)
    val latestTap by rememberUpdatedState(onOutsideTap)
    var hostCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { hostCoordinates = it }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val screenPoint = hostCoordinates?.takeIf { it.isAttached }?.localToScreen(offset)
                        ?: return@detectTapGestures
                    val bounds = latestBounds()
                    if (bounds == null || !bounds.contains(screenPoint)) latestTap()
                }
            },
    )
}

@Composable
private fun BackupFallbackGlassCard(
    title: String,
    sourceKey: String,
    cardTag: String,
    onDismiss: () -> Unit,
    dismissEnabled: Boolean = true,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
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
        cardCenterYFraction = null,
        reopenContentDescription = "重新展开$title",
        reopenTestTag = "${cardTag}_reopen",
    ) {
        Column(
            Modifier.fillMaxWidth().testTag(cardTag).verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content(onDismiss)
        }
    }
}

@Composable
private fun BackupActionRow(
    title: String,
    subtitle: String,
    glyph: SoftLiquidGlyph,
    sourceKey: String,
    buttonDescription: String,
    enabled: Boolean,
    ink: Color,
    muted: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = ink,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = muted,
            )
        }
        BackupLiquidGlassIconButton(
            glyph = glyph,
            sourceKey = sourceKey,
            contentDescription = buttonDescription,
            enabled = enabled,
            ink = ink,
            onClick = onClick,
        )
    }
}

/**
 * Uses the exact same raw UpdateLiquidGlassButtonBackdrop stack as Software Update's refresh &
 * Lanzou buttons (no recordSurfaceVisual FBO wrapper altering optical refraction), while exposing
 * the 44dp circle's live anchor & atomic concealment lease for the GPU SDF fluid card pour.
 */
@Composable
private fun BackupLiquidGlassIconButton(
    glyph: SoftLiquidGlyph,
    sourceKey: String,
    contentDescription: String,
    enabled: Boolean,
    ink: Color,
    onClick: () -> Unit,
) {
    val motion = LocalSongMotion.current
    val surfaceSource = LocalSurfaceSource.current
    val density = LocalDensity.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val indication = rememberGlassIconIndication(GlassPressKind.Icon)
    val visual = rememberSurfaceVisual(recordOnDemand = true)
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val anchorToken = remember { Any() }
    val radiusPx = with(density) { 22.dp.toPx() }
    DisposableEffect(surfaceSource, sourceKey, visual, radiusPx) {
        surfaceSource.registerAnchorTarget(anchorToken, sourceKey) {
            coordinates[0]?.visibleSurfaceAnchor(radiusPx)?.copy(visual = visual, embeddedIcon = false)
        }
        onDispose { surfaceSource.unregisterReturnTarget(anchorToken) }
    }
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.90f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.58f, stiffness = 700f),
        label = "backupGlassIconScale",
    )
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics { this.contentDescription = contentDescription }
            .testTag(sourceKey)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .onGloballyPositioned { coordinates[0] = it }
                .drawWithContent {
                    drawContent()
                    if (!visual.replaced()) visual.markVisibleDraw()
                }
                .graphicsLayer {
                    alpha = if (visual.replaced()) 0f else 1f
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
                SoftLiquidIcon(
                    glyph = glyph,
                    tint = if (enabled) SoftLiquidPearlWhite else SoftLiquidPearlWhite.copy(alpha = 0.42f),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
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
