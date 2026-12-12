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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
private const val UnanchoredUpdateDialogKey = "update_dialog_without_opener"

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
    if (!canShowDialog || !state.dialogVisible) return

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
        cardHorizontalPadding = 24.dp,
        cardCenterAboveIme = true,
        keepCardOpenerVisible = true,
        reopenInputAllowed = false,
        preserveBackdropColor = true,
        readingSurfaceBlurDp = 9f,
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
                    // Keep the update text clear of the moving perimeter in both directions.
                    alpha = referenceCardSmoothPhase(panel.referenceVisualProgress, .88f, .99f)
                }
            }.padding(horizontal = 20.dp, vertical = 17.dp).testTag("update_dialog"),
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
                    Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())
                        .padding(top = 11.dp)
                        .then(when {
                            !ownsInput -> Modifier.clearAndSetSemantics {}
                            stage != UpdateDialogStage.Available -> Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            else -> Modifier
                        }),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (stage) {
                        UpdateDialogStage.Checking -> Row(
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = ink, strokeWidth = 2.dp)
                            Text("正在检查 GitHub 更新", style = MaterialTheme.typography.bodyMedium, color = ink)
                        }
                        UpdateDialogStage.Current -> Text("当前已是最新版本",
                            style = MaterialTheme.typography.bodyMedium, color = ink)
                        UpdateDialogStage.Failed -> Text(
                            displayed.error ?: "GitHub 检查失败，可使用备用下载",
                            style = MaterialTheme.typography.bodyMedium, color = ink,
                        )
                        UpdateDialogStage.Available -> UpdateAvailableContent(displayed)
                    }
                    if (displayed.backupReason != null &&
                        (stage == UpdateDialogStage.Failed || stage == UpdateDialogStage.Available)
                    ) {
                        UpdateBackupActionsSection(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            ink = ink,
                            muted = MaterialTheme.colorScheme.onSurfaceVariant,
                            compact = true,
                            buttonContainerColor = ink.copy(alpha = .06f),
                            buttonBorderColor = ink.copy(alpha = .16f),
                            enabled = acceptsInput && ownsInput && !displayed.preparingInstall,
                        )
                    }
                }
            }
            UpdateDialogFooter(
                state = presented,
                enabled = acceptsInput,
                onDismiss = dismiss,
                onRetry = { viewModel.check(manual = true) },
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
private fun UpdateAvailableContent(state: UpdateUiState) {
    val release = state.release ?: return
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = SoftLiquidActiveTint
    val notes = remember(release.releaseNotes) { release.releaseNotes.trim().take(420).trimEnd() }
    Text("新版本 ${release.versionName}", style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold, color = ink)
    if (notes.isNotBlank() && state.progress == null && !state.readyToInstall) {
        Text(notes, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 4,
            overflow = TextOverflow.Ellipsis)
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
        LinearProgressIndicator(progress = { progress.coerceIn(0, 100) / 100f },
            modifier = Modifier.fillMaxWidth(), color = accent)
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted) }
}

@Composable
private fun UpdateDialogFooter(
    state: UpdateUiState,
    enabled: Boolean,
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
    Row(Modifier.fillMaxWidth().padding(top = 15.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        UpdateActionButton(
            label = if (downloading) "取消下载" else "取消",
            onClick = if (downloading) onCancelDownload else onDismiss,
            enabled = enabled && !state.preparingInstall,
            modifier = Modifier.weight(1f).testTag(if (downloading) "update_dialog_cancel_download" else "update_dialog_cancel"),
            containerColor = container, borderColor = rim, contentColor = ink,
        )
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
            containerColor = container, borderColor = rim, contentColor = ink,
        )
    }
}
