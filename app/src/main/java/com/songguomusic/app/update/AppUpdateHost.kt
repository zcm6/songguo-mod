package com.songguomusic.app.update

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.glassDismissAction
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import com.songguomusic.app.ui.theme.SongText as Text
import kotlinx.coroutines.delay

private enum class UpdateDialogStage { Checking, Current, Failed, Available }

internal const val UpdateDialogSourceKey = "settings_update_check"
internal const val UpdateNotesDialogSourceKey = "settings_update_notes"
private const val UnanchoredUpdateDialogKey = "update_dialog_without_opener"
private val UpdateDialogAccentCoral = Color(0xFFFF5C72)

private fun UpdateUiState.dialogStage(): UpdateDialogStage = when {
    checking -> UpdateDialogStage.Checking
    release != null -> UpdateDialogStage.Available
    error != null || backupReason != null -> UpdateDialogStage.Failed
    else -> UpdateDialogStage.Current
}

@Composable
fun AppUpdateHost(
    viewModel: UpdateViewModel,
    allowAutomaticCheck: Boolean,
    canShowDialog: Boolean,
    glassColor: Color,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(allowAutomaticCheck, lifecycle) {
        if (allowAutomaticCheck) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Never compete with the initial Home request/decode/render burst.
            delay(5_000)
            viewModel.check(manual = false)
        }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (!canShowDialog) return

    if (state.notesDialogVisible && state.release != null) {
        UpdateReleaseNotesDialog(
            state = state,
            glassColor = glassColor,
            onDismiss = viewModel::dismissNotesDialog,
            onDownload = viewModel::download,
            onCancelDownload = viewModel::cancelDownload,
            onInstall = viewModel::install,
            onPermissionNeeded = viewModel::installationPermissionNeeded,
            onSettingsUnavailable = viewModel::installationSettingsUnavailable,
        )
        return
    }

    if (!state.dialogVisible) return

    val context = LocalContext.current
    val motion = LocalSongMotion.current
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    val surfaceSource = LocalSurfaceSource.current
    val sourceKey = remember(surfaceSource) {
        // A live Settings page alone does not mean its button opened this dialog.
        val live = surfaceSource.returnAnchor(UpdateDialogSourceKey)
        if (live?.visual != null && live.visual === surfaceSource.recentAnchor()?.visual) {
            UpdateDialogSourceKey
        } else UnanchoredUpdateDialogKey
    }
    val anchored = sourceKey == UpdateDialogSourceKey
    val overlayHost = if (anchored) rememberGlassDialogSiblingOverlayHost() else null
    LiquidGlassDialogFrame(
        title = "软件更新",
        song = null,
        glassColor = glassColor,
        onDismiss = viewModel::dismiss,
        showHeader = false,
        dismissEnabled = !state.preparingInstall,
        buttonGlassExpansion = anchored,
        refractCardContent = false,
        motionSourceKey = sourceKey,
        overlayHost = overlayHost,
        overlayTag = "update_dialog_overlay",
        cardOpeningBounce = true,
        cardCenterYFraction = .5f,
        cardHorizontalPadding = 22.dp,
        cardCenterAboveIme = true,
        keepCardOpenerVisible = true,
        reopenInputAllowed = false,
        preserveBackdropColor = true,
        readingSurfaceBlurDp = 10f,
    ) {
        val ink = MaterialTheme.colorScheme.onSurface
        val panel = LocalGlassPanelMotion.current
        val closing = panel?.closing == true
        val acceptsInput = !closing && panel?.parentBackGestureActive != true
        val dismiss = glassDismissAction(viewModel::dismiss)
        // Keep the outgoing panel geometry stable if the network completes during cancellation.
        var heldState by remember { mutableStateOf(state) }
        SideEffect { if (!closing) heldState = state }
        val presented = if (closing) heldState else state
        val currentStage = presented.dialogStage()
        Column(
            Modifier.fillMaxWidth().graphicsLayer {
                if (anchored && panel != null) {
                    alpha = referenceCardSmoothPhase(panel.referenceVisualProgress, .88f, .99f)
                }
            }.padding(horizontal = 20.dp, vertical = 18.dp).testTag("update_dialog"),
        ) {
            Text("软件更新", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = ink)
            AnimatedContent(
                targetState = presented,
                modifier = Modifier.fillMaxWidth(),
                contentKey = { it.dialogStage() },
                transitionSpec = {
                    (fadeIn(motion.optical(150)) + scaleIn(
                        motion.spatialSpring(dampingRatio = .78f, stiffness = 760f), initialScale = .97f,
                    ) togetherWith (fadeOut(motion.optical(100)) + scaleOut(
                        motion.spatialSpring(dampingRatio = .95f, stiffness = 820f), targetScale = .99f,
                    ))).using(SizeTransform(clip = true) { _, _ ->
                        motion.spatialSpring(dampingRatio = .85f, stiffness = 680f)
                    })
                },
                label = "updateDialogBody",
            ) { displayed ->
                val stage = displayed.dialogStage()
                val ownsInput = stage == currentStage
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())
                        .padding(top = 11.dp)
                        .then(when {
                            !ownsInput -> Modifier.clearAndSetSemantics {}
                            stage != UpdateDialogStage.Available -> Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            else -> Modifier
                        }),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    when (stage) {
                        UpdateDialogStage.Checking -> Row(
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = ink, strokeWidth = 2.dp)
                            Text("正在检查 GitHub 更新", style = MaterialTheme.typography.bodyMedium, color = ink)
                        }
                        UpdateDialogStage.Current -> Text(
                            "当前已是最新版本",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ink,
                        )
                        UpdateDialogStage.Failed -> Text(
                            if (displayed.backupReason != null) "GitHub 检查失败，可使用蓝奏云下载"
                            else displayed.error ?: "GitHub 检查失败，可使用蓝奏云下载",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ink,
                        )
                        UpdateDialogStage.Available -> UpdateAvailableContent(displayed)
                    }
                }
            }
            UpdateDialogFooter(
                state = presented,
                enabled = acceptsInput,
                dismissLabel = "取消",
                onDismiss = dismiss,
                onRetry = { viewModel.check(manual = true, showDialog = true) },
                onDownload = viewModel::download,
                onCancelDownload = viewModel::cancelDownload,
                onInstall = {
                    if (!context.packageManager.canRequestPackageInstalls()) {
                        viewModel.installationPermissionNeeded()
                        try {
                            permissionLauncher.launch(Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${context.packageName}"),
                            ))
                        } catch (_: Exception) {
                            viewModel.installationSettingsUnavailable()
                        }
                    } else viewModel.install { context.startActivity(it) }
                },
            )
        }
    }
}

@Composable
private fun UpdateReleaseNotesDialog(
    state: UpdateUiState,
    glassColor: Color,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: ((Intent) -> Unit) -> Unit,
    onPermissionNeeded: () -> Unit,
    onSettingsUnavailable: () -> Unit,
) {
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    val surfaceSource = LocalSurfaceSource.current
    val sourceKey = remember(surfaceSource) {
        val live = surfaceSource.returnAnchor(UpdateNotesDialogSourceKey)
        if (live != null) UpdateNotesDialogSourceKey else UnanchoredUpdateDialogKey
    }
    val anchored = sourceKey == UpdateNotesDialogSourceKey
    val overlayHost = if (anchored) rememberGlassDialogSiblingOverlayHost() else null
    LiquidGlassDialogFrame(
        title = "更新说明",
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = false,
        dismissEnabled = !state.preparingInstall,
        buttonGlassExpansion = anchored,
        refractCardContent = false,
        motionSourceKey = sourceKey,
        overlayHost = overlayHost,
        overlayTag = "update_notes_dialog_overlay",
        cardOpeningBounce = true,
        cardCenterYFraction = .48f,
        cardHorizontalPadding = 20.dp,
        cardCenterAboveIme = true,
        keepCardOpenerVisible = true,
        reopenInputAllowed = false,
        preserveBackdropColor = true,
        readingSurfaceBlurDp = 10f,
    ) {
        val ink = MaterialTheme.colorScheme.onSurface
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val panel = LocalGlassPanelMotion.current
        val closing = panel?.closing == true
        val acceptsInput = !closing && panel?.parentBackGestureActive != true
        val dismiss = glassDismissAction(onDismiss)
        var heldState by remember { mutableStateOf(state) }
        SideEffect { if (!closing) heldState = state }
        val presented = if (closing) heldState else state
        val release = presented.release

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    if (anchored && panel != null) {
                        alpha = referenceCardSmoothPhase(panel.referenceVisualProgress, .82f, .98f)
                    }
                }
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .testTag("update_release_notes_dialog"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "更新说明",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    modifier = Modifier.weight(1f),
                )
                if (release != null) {
                    val sizeLabel = remember(release.sizeBytes) { formatUpdateSize(release.sizeBytes) }
                    val badge = if (sizeLabel.isNotEmpty()) "v${release.versionName} · $sizeLabel" else "v${release.versionName}"
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(percent = 50))
                            .background(ink.copy(alpha = 0.09f))
                            .border(0.8.dp, ink.copy(alpha = 0.16f), RoundedCornerShape(percent = 50))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(badge, style = MaterialTheme.typography.labelMedium, color = ink)
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 100.dp, max = 440.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 13.dp, bottom = 8.dp)
                    .testTag("update_release_notes_scroll"),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (presented.loadingFullNotes && presented.fullReleaseNotes == null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(14.dp), color = muted, strokeWidth = 1.8.dp)
                        Text("正在读取完整更新说明…", style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                }
                ReleaseNotesFormattedBody(
                    rawNotes = presented.effectiveReleaseNotes,
                    ink = ink,
                    muted = muted,
                )
            }

            // Live progress/status bar inside the dialog if downloading or ready
            val progress = presented.progress
            val liveStatus = when {
                presented.installBlockReason != null -> presented.installBlockReason
                presented.preparingInstall || progress == 100 -> "正在校验安装包…"
                progress != null -> "正在下载 $progress%"
                presented.readyToInstall -> "安装包已校验完成，点击下方即可安装"
                presented.error != null -> presented.error
                else -> null
            }
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0, 100) / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    color = UpdateDialogAccentCoral,
                    trackColor = ink.copy(alpha = 0.14f),
                    strokeCap = StrokeCap.Round,
                )
            }
            if (!liveStatus.isNullOrBlank()) {
                Text(
                    text = liveStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            UpdateDialogFooter(
                state = presented,
                enabled = acceptsInput,
                dismissLabel = "关闭",
                showRetryWhenUnavailable = false,
                onDismiss = dismiss,
                onRetry = {},
                onDownload = onDownload,
                onCancelDownload = onCancelDownload,
                onInstall = {
                    if (!context.packageManager.canRequestPackageInstalls()) {
                        onPermissionNeeded()
                        try {
                            permissionLauncher.launch(Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${context.packageName}"),
                            ))
                        } catch (_: Exception) {
                            onSettingsUnavailable()
                        }
                    } else onInstall { context.startActivity(it) }
                },
            )
        }
    }
}

@Composable
private fun UpdateAvailableContent(state: UpdateUiState) {
    val release = state.release ?: return
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = SoftLiquidActiveTint
    val sizeLabel = remember(release.sizeBytes) { formatUpdateSize(release.sizeBytes) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "新版本 v${release.versionName}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = ink,
        )
        if (sizeLabel.isNotEmpty()) {
            Text(sizeLabel, style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
    if (state.effectiveReleaseNotes.isNotBlank()) {
        ReleaseNotesFormattedBody(rawNotes = state.effectiveReleaseNotes, ink = ink, muted = muted)
    }

    val progress = state.progress
    val message = when {
        state.installBlockReason != null -> state.installBlockReason
        state.preparingInstall || progress == 100 -> "正在校验安装包"
        progress != null -> "正在下载 $progress%"
        state.error != null -> state.error
        state.readyToInstall -> "安装会关闭应用"
        else -> null
    }
    if (progress != null) {
        LinearProgressIndicator(
            progress = { progress.coerceIn(0, 100) / 100f },
            modifier = Modifier.fillMaxWidth(),
            color = accent,
            trackColor = ink.copy(alpha = 0.14f),
            strokeCap = StrokeCap.Round,
        )
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
}

@Composable
private fun ReleaseNotesFormattedBody(
    rawNotes: String,
    ink: Color,
    muted: Color,
) {
    val blocks = remember(rawNotes) { parseReleaseNotesBlocks(rawNotes) }
    if (blocks.isEmpty()) {
        Text("暂无详细更新说明", style = MaterialTheme.typography.bodyMedium, color = muted)
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEachIndexed { index, block ->
            when (block) {
                is ReleaseNotesBlock.Heading -> {
                    Text(
                        text = block.text,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = ink,
                        modifier = if (index > 0) Modifier.padding(top = 6.dp) else Modifier,
                    )
                }
                is ReleaseNotesBlock.Bullet -> {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Box(
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(UpdateDialogAccentCoral.copy(alpha = 0.90f)),
                        )
                        Spacer(Modifier.width(9.dp))
                        val styled = remember(block, ink, muted) {
                            buildAnnotatedString {
                                if (!block.lead.isNullOrBlank()) {
                                    withStyle(SpanStyle(color = ink, fontWeight = FontWeight.SemiBold)) {
                                        append(block.lead)
                                        append("：")
                                    }
                                }
                                withStyle(SpanStyle(color = ink.copy(alpha = 0.88f))) {
                                    append(block.body)
                                }
                            }
                        }
                        Text(
                            text = styled,
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 21.sp,
                            color = ink.copy(alpha = 0.88f),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                is ReleaseNotesBlock.Paragraph -> {
                    Text(
                        text = block.text,
                        style = MaterialTheme.typography.bodyMedium,
                        lineHeight = 21.sp,
                        color = ink.copy(alpha = 0.88f),
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdateDialogFooter(
    state: UpdateUiState,
    enabled: Boolean,
    dismissLabel: String,
    showRetryWhenUnavailable: Boolean = true,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onSurface
    val container = ink.copy(alpha = .06f)
    val rim = ink.copy(alpha = .16f)
    val downloading = state.progress != null
    val canUpdate = state.release != null && state.installBlockReason == null
    val installing = canUpdate && state.readyToInstall
    val showPrimaryAction = canUpdate || showRetryWhenUnavailable
    Row(Modifier.fillMaxWidth().padding(top = 15.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        UpdateActionButton(
            label = if (downloading) "取消下载" else dismissLabel,
            onClick = if (downloading) onCancelDownload else onDismiss,
            enabled = enabled && !state.preparingInstall,
            modifier = Modifier.weight(1f).testTag(if (downloading) "update_dialog_cancel_download" else "update_dialog_cancel"),
            containerColor = container,
            borderColor = rim,
            contentColor = ink,
        )
        if (showPrimaryAction) {
            UpdateActionButton(
                label = when {
                    installing -> "安装更新"
                    canUpdate -> "下载更新"
                    else -> "重试"
                },
                onClick = when {
                    installing -> onInstall
                    canUpdate -> onDownload
                    else -> onRetry
                },
                enabled = enabled && !state.checking && !downloading && !state.preparingInstall,
                modifier = Modifier.weight(1f).testTag(when {
                    installing -> "update_dialog_install"
                    canUpdate -> "update_dialog_download"
                    else -> "update_dialog_retry"
                }),
                containerColor = container,
                borderColor = rim,
                contentColor = ink,
            )
        }
    }
}
