package com.songguomusic.app.ui.screens.download

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.download.DownloadLocation
import com.songguomusic.app.data.download.DownloadTask
import com.songguomusic.app.data.download.DownloadTaskStatus
import com.songguomusic.app.data.download.DownloadTransferProgress
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.playbackQualityShortLabel
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalPlaybackGlassOptics
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageGlassIconButton
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.SettingsReferenceGlassBackground
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.glass.rememberDemoGlassShape
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import com.songguomusic.app.ui.theme.PineGreen
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import java.util.Locale
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val ActiveStatuses = setOf(
    DownloadTaskStatus.QUEUED,
    DownloadTaskStatus.RESOLVING,
    DownloadTaskStatus.DOWNLOADING,
    DownloadTaskStatus.TAGGING,
    DownloadTaskStatus.SAVING,
)

private fun activeStatusSortPriority(status: DownloadTaskStatus): Int = when (status) {
    DownloadTaskStatus.RESOLVING,
    DownloadTaskStatus.DOWNLOADING,
    DownloadTaskStatus.TAGGING,
    DownloadTaskStatus.SAVING,
    -> 0
    DownloadTaskStatus.QUEUED -> 1
    DownloadTaskStatus.PAUSED -> 2
    DownloadTaskStatus.FAILED,
    DownloadTaskStatus.CANCELLED,
    -> 3
    DownloadTaskStatus.COMPLETED -> 4
}

/**
 * Stable grouping for active downloads: keeps concurrent in-flight tasks in deterministic
 * enqueue order so users can tap pause/cancel without rows jumping on progress ticks.
 */
internal fun sortActiveDownloadTasks(tasks: List<DownloadTask>): List<DownloadTask> =
    tasks.asSequence()
        .filter { it.status != DownloadTaskStatus.COMPLETED }
        .sortedWith(
            compareBy<DownloadTask>(
                { activeStatusSortPriority(it.status) },
                { it.createdAtMs },
                { it.taskId },
            ),
        )
        .toList()

internal fun sortCompletedDownloadTasks(tasks: List<DownloadTask>): List<DownloadTask> =
    tasks.asSequence()
        .filter { it.status == DownloadTaskStatus.COMPLETED }
        .sortedWith(
            compareByDescending<DownloadTask> { it.updatedAtMs }
                .thenByDescending { it.createdAtMs }
                .thenBy { it.taskId },
        )
        .toList()

@Composable
fun DownloadManagerScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: DownloadManagerViewModel = hiltViewModel(),
) {
    val tasksState = viewModel.tasks.collectAsStateWithLifecycle()
    val tasks = tasksState.value
    val missingFileTaskIds by viewModel.missingFileTaskIds.collectAsStateWithLifecycle()
    val location by viewModel.location.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val completedFileKeys by remember {
        derivedStateOf {
            tasksState.value
                .asSequence()
                .filter { it.status == DownloadTaskStatus.COMPLETED }
                .associate { it.taskId to it.savedUri }
        }
    }
    var lastRefreshedKeys by remember { mutableStateOf<Map<String, String?>?>(null) }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                lastRefreshedKeys = completedFileKeys
                viewModel.refreshFileAvailability()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(completedFileKeys) {
        if (lastRefreshedKeys != completedFileKeys) {
            lastRefreshedKeys = completedFileKeys
            viewModel.refreshFileAvailability()
        }
    }

    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    val buttonContainerColor = palette.accent.copy(alpha = 0.14f)
    val buttonBorderColor = palette.accentMuted.copy(alpha = 0.48f)

    val activeTasks = remember(tasks) { sortActiveDownloadTasks(tasks) }
    val completedTasks = remember(tasks) { sortCompletedDownloadTasks(tasks) }
    val hasRunning = remember(activeTasks) { activeTasks.any { it.status in ActiveStatuses } }
    val hasPaused = remember(activeTasks) { activeTasks.any { it.status == DownloadTaskStatus.PAUSED } }
    val hasFailed = remember(activeTasks) { activeTasks.any { it.status == DownloadTaskStatus.FAILED } }

    var deleteTarget by remember { mutableStateOf<DownloadTask?>(null) }
    var showClearCompletedConfirm by rememberSaveable { mutableStateOf(false) }

    val pickDirectory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.setCustomDownloadTree(uri)
    }

    val cardShape = rememberDemoGlassShape(24f, 0.8125f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("download_manager_screen"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            // Top bar matching Songguo page headers
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = PageCardMetrics.HorizontalPadding - PageHeaderMetrics.ButtonSurfaceInset,
                        end = PageCardMetrics.HorizontalPadding,
                        top = 8.dp,
                        bottom = 8.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PageGlassIconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("downloads_back"),
                    elasticTap = true,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        modifier = Modifier.size(PageHeaderMetrics.IconSize),
                    )
                }
                Text(
                    text = "下载管理",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = PageHeaderMetrics.PageTitleSize,
                        lineHeight = PageHeaderMetrics.PageTitleLineHeight,
                        fontWeight = PageHeaderMetrics.TitleWeight,
                    ),
                    modifier = Modifier.weight(1f).testTag("downloads_title"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            CompositionLocalProvider(
                LocalGlassDarkInk provides true,
                LocalPlaybackGlassOptics provides false,
            ) {
                GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("downloads_list"),
                        contentPadding = PaddingValues(
                            start = PageCardMetrics.HorizontalPadding,
                            end = PageCardMetrics.HorizontalPadding,
                            top = 6.dp,
                            bottom = 148.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        // 1. Current save location card
                        item(key = "location-card") {
                            DownloadGlassCard(
                                shape = cardShape,
                                modifier = Modifier.testTag("downloads_location_card"),
                            ) {
                                val isCustom = location is DownloadLocation.CustomTree
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.FolderOpen,
                                                contentDescription = null,
                                                modifier = Modifier.size(21.dp),
                                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f),
                                            )
                                        }
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Text(
                                                text = if (isCustom) "当前保存位置（自定义目录）" else "当前保存位置（公开音乐目录）",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                text = location.displayPath,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.testTag("downloads_location_path"),
                                            )
                                        }
                                    }
                                    Text(
                                        text = "音频与高清封面均以无损直拷方式保存在公开目录，卸载应用不丢失，本地曲库与文件管理器可直接访问。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        UpdateActionButton(
                                            label = "更换目录",
                                            onClick = { pickDirectory.launch(null) },
                                            containerColor = buttonContainerColor,
                                            borderColor = buttonBorderColor,
                                            contentColor = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f).testTag("downloads_change_dir"),
                                        )
                                        if (isCustom) {
                                            UpdateActionButton(
                                                label = "恢复默认",
                                                onClick = viewModel::resetDownloadLocationToDefault,
                                                containerColor = Color.Transparent,
                                                borderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f),
                                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(0.8f).testTag("downloads_reset_dir"),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 2. Active / In-progress tasks section
                        if (activeTasks.isNotEmpty()) {
                            item(key = "active-section-header") {
                                DownloadGlassCard(
                                    shape = cardShape,
                                    modifier = Modifier.testTag("downloads_active_card"),
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 18.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = "进行中（${activeTasks.size}）",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f).semantics { heading() },
                                            )
                                        }
                                        if (hasRunning || hasPaused || hasFailed) {
                                            Spacer(Modifier.height(10.dp))
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 18.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                if (hasRunning) {
                                                    UpdateActionButton(
                                                        label = "全部暂停",
                                                        onClick = viewModel::pauseAll,
                                                        containerColor = buttonContainerColor,
                                                        borderColor = buttonBorderColor,
                                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                                        modifier = Modifier.weight(1f).testTag("downloads_pause_all"),
                                                    )
                                                }
                                                if (hasPaused) {
                                                    UpdateActionButton(
                                                        label = "全部继续",
                                                        onClick = viewModel::resumeAll,
                                                        containerColor = buttonContainerColor,
                                                        borderColor = buttonBorderColor,
                                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                                        modifier = Modifier.weight(1f).testTag("downloads_resume_all"),
                                                    )
                                                }
                                                if (hasFailed) {
                                                    UpdateActionButton(
                                                        label = "重试失败",
                                                        onClick = viewModel::retryAllFailed,
                                                        containerColor = PineGreen.copy(alpha = 0.16f),
                                                        borderColor = PineGreen.copy(alpha = 0.42f),
                                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                                        modifier = Modifier.weight(1f).testTag("downloads_retry_failed"),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            itemsIndexed(
                                items = activeTasks,
                                key = { _, task -> task.taskId },
                                contentType = { _, _ -> "active_download" },
                            ) { _, task ->
                                DownloadGlassCard(
                                    shape = cardShape,
                                    modifier = Modifier.testTag("download_active_${task.taskId}"),
                                ) {
                                    ActiveDownloadRow(
                                        task = task,
                                        transferProgressFlow = viewModel.transferProgress,
                                        onPause = { viewModel.pauseTask(task.taskId) },
                                        onResume = { viewModel.resumeTask(task.taskId) },
                                        onCancel = { viewModel.cancelTask(task.taskId) },
                                        onRetry = { viewModel.retryTask(task.taskId) },
                                        onRemove = { viewModel.removeTask(task.taskId, deleteLocalFile = false) },
                                    )
                                }
                            }
                        }

                        // 3. Completed tasks section
                        if (completedTasks.isNotEmpty()) {
                            item(key = "completed-header") {
                                DownloadGlassCard(
                                    shape = cardShape,
                                    modifier = Modifier.testTag("downloads_completed_header_card"),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 18.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "已完成（${completedTasks.size}）",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f).semantics { heading() },
                                        )
                                        Box(
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .clickable(role = Role.Button) { showClearCompletedConfirm = true }
                                                .testTag("downloads_clear_completed")
                                                .padding(horizontal = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = "清空记录",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                }
                            }
                            itemsIndexed(
                                items = completedTasks,
                                key = { _, task -> task.taskId },
                                contentType = { _, _ -> "completed_download" },
                            ) { _, task ->
                                val fileMissing = task.savedUri.isNullOrBlank() || task.taskId in missingFileTaskIds
                                DownloadGlassCard(
                                    shape = cardShape,
                                    modifier = Modifier.testTag("download_completed_${task.taskId}"),
                                ) {
                                    CompletedDownloadRow(
                                        task = task,
                                        fileMissing = fileMissing,
                                        onPlay = { if (!fileMissing) viewModel.playCompletedTask(task, onOpenPlayer) },
                                        onDelete = { deleteTarget = task },
                                    )
                                }
                            }
                        }

                        // 4. Empty state
                        if (activeTasks.isEmpty() && completedTasks.isEmpty()) {
                            item(key = "empty-state") {
                                DownloadGlassCard(
                                    shape = cardShape,
                                    modifier = Modifier.testTag("downloads_empty_card"),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 24.dp, vertical = 34.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .clip(RoundedCornerShape(18.dp))
                                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DownloadDone,
                                                contentDescription = null,
                                                modifier = Modifier.size(28.dp),
                                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f),
                                            )
                                        }
                                        Text(
                                            text = "还没有下载任务",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "在网易云歌单、播放页更多菜单或搜索结果中点击「下载」，即可零重编码无损保存到上述目录。",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Delete completed task dialog (remove record only vs delete local file)
        deleteTarget?.let { target ->
            val hasFile = !target.savedUri.isNullOrBlank() && target.taskId !in missingFileTaskIds
            LiquidGlassDialogFrame(
                title = "移除下载记录",
                song = null,
                glassColor = playbackGlassColor,
                onDismiss = { deleteTarget = null },
                showHeader = true,
                motionKind = SourceSurfaceKind.PANEL,
            ) {
                Text(
                    text = buildString {
                        append("确定移除《${target.song.title}》的下载记录吗？")
                        if (target.fileName.isNotBlank()) {
                            append("\n\n文件：${target.fileName}")
                        }
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    UpdateActionButton(
                        label = "仅移出列表",
                        onClick = glassCommittedAction {
                            deleteTarget = null
                            viewModel.removeTask(target.taskId, deleteLocalFile = false)
                        },
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("download_delete_record_only"),
                        containerColor = SoftLiquidActiveTint.copy(alpha = 0.14f),
                        borderColor = SoftLiquidActiveTint.copy(alpha = 0.42f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                    if (hasFile) {
                        UpdateActionButton(
                            label = "删除本地文件",
                            onClick = glassCommittedAction {
                                deleteTarget = null
                                viewModel.removeTask(target.taskId, deleteLocalFile = true)
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight().testTag("download_delete_with_file"),
                            containerColor = Color(0xFFC94135).copy(alpha = 0.20f),
                            borderColor = Color(0xFFC94135).copy(alpha = 0.52f),
                            contentColor = Color(0xFFC94135),
                        )
                    }
                }
            }
        }

        if (showClearCompletedConfirm) {
            LiquidGlassConfirmDialog(
                title = "清空已完成记录",
                message = "仅清空列表中的 ${completedTasks.size} 条已完成记录，不会删除已保存到目录中的音频文件。",
                confirmLabel = "清空记录",
                dismissLabel = "取消",
                destructive = false,
                glassColor = playbackGlassColor,
                compact = false,
                confirmButtonModifier = Modifier.testTag("downloads_clear_completed_confirm"),
                onConfirm = {
                    showClearCompletedConfirm = false
                    viewModel.clearCompleted()
                },
                onDismiss = { showClearCompletedConfirm = false },
            )
        }
    }
}

@Composable
private fun DownloadGlassCard(
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier.fillMaxWidth()) {
        SettingsReferenceGlassBackground(
            shape = shape,
            modifier = Modifier.matchParentSize(),
            preferOpticalOutline = true,
        )
        CompositionLocalProvider(LocalSettingsDetailStyle provides true) {
            Box(Modifier.fillMaxWidth().clip(shape)) {
                content()
            }
        }
    }
}

@Composable
private fun ActiveDownloadRow(
    task: DownloadTask,
    transferProgressFlow: StateFlow<Map<String, DownloadTransferProgress>>,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
) {
    val qualityBadge = remember(task.resolvedQuality, task.requestedQuality) {
        playbackQualityShortLabel(MusicSource.NETEASE, task.resolvedQuality ?: task.requestedQuality)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ArtworkImage(
            uri = task.song.albumArtUri,
            modifier = Modifier.size(48.dp),
            cornerRadius = 11.dp,
            fallbackSeed = task.song.albumId,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = task.song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (qualityBadge.isNotBlank()) {
                    DownloadQualityTag(qualityBadge)
                }
            }
            Text(
                text = task.song.displayArtist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ActiveDownloadProgressAndStatus(
                task = task,
                transferProgressFlow = transferProgressFlow,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (task.status) {
                in ActiveStatuses -> {
                    GlassIconButton(
                        onClick = onPause,
                        modifier = Modifier.size(48.dp),
                        trackSource = false,
                    ) {
                        Icon(Icons.Rounded.Pause, contentDescription = "暂停", modifier = Modifier.size(21.dp))
                    }
                    GlassIconButton(
                        onClick = onCancel,
                        modifier = Modifier.size(48.dp),
                        trackSource = false,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "取消", modifier = Modifier.size(20.dp))
                    }
                }
                DownloadTaskStatus.PAUSED -> {
                    GlassIconButton(
                        onClick = onResume,
                        modifier = Modifier.size(48.dp),
                        trackSource = false,
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "继续", modifier = Modifier.size(22.dp))
                    }
                    GlassIconButton(
                        onClick = onCancel,
                        modifier = Modifier.size(48.dp),
                        trackSource = false,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "取消", modifier = Modifier.size(20.dp))
                    }
                }
                DownloadTaskStatus.FAILED -> {
                    GlassIconButton(
                        onClick = onRetry,
                        modifier = Modifier.size(48.dp),
                        trackSource = false,
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "重试", modifier = Modifier.size(21.dp))
                    }
                    GlassIconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(48.dp),
                        trackSource = false,
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除记录", modifier = Modifier.size(20.dp))
                    }
                }
                else -> {
                    GlassIconButton(
                        onClick = onRemove,
                        modifier = Modifier.size(48.dp),
                        trackSource = false,
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除记录", modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun CompletedDownloadRow(
    task: DownloadTask,
    fileMissing: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    val qualityBadge = remember(task.resolvedQuality, task.requestedQuality) {
        playbackQualityShortLabel(MusicSource.NETEASE, task.resolvedQuality ?: task.requestedQuality)
    }
    val sizeText = remember(task.totalBytes) {
        if (task.totalBytes > 0L) formatBytes(task.totalBytes) else ""
    }
    val decoration = if (fileMissing) TextDecoration.LineThrough else TextDecoration.None
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 74.dp)
            .clickable(enabled = !fileMissing, role = Role.Button, onClick = onPlay)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .alpha(if (fileMissing) 0.42f else 1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ArtworkImage(
                uri = task.song.albumArtUri,
                modifier = Modifier.size(50.dp),
                cornerRadius = 11.dp,
                fallbackSeed = task.song.albumId,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = task.song.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        textDecoration = decoration,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (qualityBadge.isNotBlank()) {
                        DownloadQualityTag(qualityBadge)
                    }
                }
                Text(
                    text = listOf(task.song.displayArtist, sizeText)
                        .filter(String::isNotBlank)
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (task.fileName.isNotBlank()) {
                    Text(
                        text = task.fileName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        textDecoration = decoration,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        GlassIconButton(
            onClick = onDelete,
            modifier = Modifier.size(48.dp).testTag("download_delete_${task.taskId}"),
            trackSource = false,
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "删除 ${task.song.title}",
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DownloadQualityTag(label: String) {
    val accent = Color(0xFF9DE3B0)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(accent.copy(alpha = 0.18f))
            .border(0.6.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Bold,
            color = accent,
            maxLines = 1,
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

@Composable
private fun ActiveDownloadProgressAndStatus(
    task: DownloadTask,
    transferProgressFlow: StateFlow<Map<String, DownloadTransferProgress>>,
) {
    val liveProgress by remember(task.taskId, transferProgressFlow) {
        transferProgressFlow
            .map { it[task.taskId] }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = transferProgressFlow.value[task.taskId])

    val downloadedBytes = liveProgress?.downloadedBytes ?: task.downloadedBytes
    val totalBytes = liveProgress?.totalBytes?.takeIf { it > 0L } ?: task.totalBytes
    val speedBytesPerSec = liveProgress?.speedBytesPerSec ?: 0L
    val fraction = if (totalBytes > 0L) {
        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val speedSuffix = if (task.status == DownloadTaskStatus.DOWNLOADING && speedBytesPerSec > 0L) {
        " · ${formatBytes(speedBytesPerSec)}/s"
    } else ""
    val statusText = when (task.status) {
        DownloadTaskStatus.QUEUED -> "等待队列中…"
        DownloadTaskStatus.RESOLVING -> "正在解析高品直链…"
        DownloadTaskStatus.DOWNLOADING -> if (totalBytes > 0L) {
            "下载中 ${(fraction * 100).toInt()}% · ${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}$speedSuffix"
        } else {
            "下载中 · ${formatBytes(downloadedBytes)}$speedSuffix"
        }
        DownloadTaskStatus.TAGGING -> "正在写入无损标签与封面…"
        DownloadTaskStatus.SAVING -> "正在保存到目标目录…"
        DownloadTaskStatus.PAUSED -> if (totalBytes > 0L) {
            "已暂停 · ${formatBytes(downloadedBytes)} / ${formatBytes(totalBytes)}"
        } else "已暂停"
        DownloadTaskStatus.FAILED -> task.errorMessage?.takeIf(String::isNotBlank) ?: "下载失败"
        DownloadTaskStatus.CANCELLED -> task.errorMessage?.takeIf(String::isNotBlank) ?: "已取消"
        DownloadTaskStatus.COMPLETED -> "已完成"
    }
    val statusColor = when (task.status) {
        DownloadTaskStatus.FAILED -> Color(0xFFC94135)
        DownloadTaskStatus.DOWNLOADING, DownloadTaskStatus.TAGGING, DownloadTaskStatus.SAVING -> PineGreen
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    if (task.status in setOf(
            DownloadTaskStatus.DOWNLOADING,
            DownloadTaskStatus.TAGGING,
            DownloadTaskStatus.SAVING,
            DownloadTaskStatus.PAUSED,
        )
    ) {
        val showIndeterminate = task.status == DownloadTaskStatus.TAGGING ||
            task.status == DownloadTaskStatus.SAVING ||
            (task.status == DownloadTaskStatus.DOWNLOADING && totalBytes <= 0L)
        if (showIndeterminate) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = PineGreen,
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                strokeCap = StrokeCap.Round,
            )
        } else {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = if (task.status == DownloadTaskStatus.PAUSED) {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                } else PineGreen,
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                strokeCap = StrokeCap.Round,
            )
        }
    }
    Text(
        text = statusText,
        style = MaterialTheme.typography.labelSmall,
        color = statusColor,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
