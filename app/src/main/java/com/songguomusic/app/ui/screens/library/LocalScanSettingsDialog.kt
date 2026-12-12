package com.songguomusic.app.ui.screens.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.local.LocalScanFolder
import com.songguomusic.app.data.local.LocalScanSettings
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalCoverAmbient
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.LocalLiquidGlassColor
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.components.glassDismissAction
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun LocalScanSettingsDialog(viewModel: LibraryViewModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var settingsAttempt by remember(viewModel) { mutableIntStateOf(0) }
    val stored = rememberScanRead(viewModel, settingsAttempt, viewModel::readScanSettings)
    var draft by remember(viewModel) { mutableStateOf<LocalScanSettings?>(null) }
    val settings = draft ?: stored?.getOrNull()
    var choosingFolders by remember(viewModel) { mutableStateOf(false) }
    var folderAttempt by remember(viewModel) { mutableIntStateOf(0) }
    val folders = if (choosingFolders) rememberScanRead(viewModel, folderAttempt, viewModel::loadScanFolders) else null
    val requestPermission = rememberLocalAudioPermissionRequest { granted ->
        if (granted) {
            viewModel.onPermissionResult(true)
            folderAttempt++
        }
    }
    var saving by remember(viewModel) { mutableStateOf(false) }
    var saveFailed by remember(viewModel) { mutableStateOf(false) }
    val excluded = settings?.excludedFolders.orEmpty()
    val excludedRows = if (choosingFolders) emptyList() else remember(excluded) {
        excluded.sortedBy(LocalScanFolder::storageKey)
    }

    fun edit(change: (LocalScanSettings) -> LocalScanSettings) {
        val current = draft ?: stored?.getOrNull() ?: return
        if (saving) return
        draft = change(current)
        saveFailed = false
    }

    LiquidGlassDialogFrame(
        title = "扫描设置", song = null, glassColor = LocalCoverAmbient.current ?: LocalLiquidGlassColor.current, onDismiss = onDismiss,
        dismissEnabled = !saving, reopenInputAllowed = false, playlistPickerPresentation = true,
        preserveBackdropColor = true, cardHorizontalPadding = 24.dp,
    ) {
        val panel = LocalGlassPanelMotion.current
        val enabled = !saving && panel?.closing != true && panel?.parentBackGestureActive != true
        val dismiss = glassDismissAction(onDismiss)
        val finishSave = glassCommittedAction(onDismiss)
        val ink = MaterialTheme.colorScheme.onSurface
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 400.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (settings == null) {
                item {
                    if (stored == null) ScanStatus("正在读取扫描设置…")
                    else ScanStatus("暂时无法读取扫描设置", "重试", enabled) { settingsAttempt++ }
                }
            } else {
                item("duration") {
                    ScanThresholdChoices("最短时长", LocalScanSettings.durationOptionsMs, settings.minDurationMs, enabled,
                        label = { if (it == 0L) "不限" else "${it / 1000} 秒" },
                        onSelect = { duration -> edit { it.copy(minDurationMs = duration) } })
                }
                item("size") {
                    ScanThresholdChoices("最小文件大小", LocalScanSettings.sizeOptionsBytes, settings.minSizeBytes, enabled,
                        label = { bytes ->
                            when (bytes) {
                                0L -> "不限"
                                1024L * 1024 -> "1 MiB"
                                else -> "${bytes / 1024} KiB"
                            }
                        },
                        onSelect = { size -> edit { it.copy(minSizeBytes = size) } })
                }
                item("folders") {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("排除目录", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                        TextButton(
                            onClick = { choosingFolders = !choosingFolders }, enabled = enabled,
                            modifier = Modifier.semantics { stateDescription = if (choosingFolders) "目录选择已展开" else "目录选择已收起" },
                        ) {
                            Text(if (choosingFolders) "查看已排除" else "选择目录")
                        }
                    }
                    if (choosingFolders) Text("选中的目录及其子目录将跳过扫描。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val choices = folders?.getOrNull().orEmpty()
                when {
                    !choosingFolders -> {
                        if (excludedRows.isEmpty()) item { ScanStatus("尚未排除目录") }
                        items(excludedRows, key = { "excluded/${it.storageKey}" }, contentType = { "excluded" }) { folder ->
                            val remove = Modifier.clickable(enabled = enabled, role = Role.Button, onClickLabel = "解除排除") {
                                edit { it.withFolderExcluded(folder, false) }
                            }
                            ScanFolderRow(folder, remove) { Text("解除", style = MaterialTheme.typography.labelLarge) }
                        }
                    }
                    folders == null -> item { ScanStatus("正在读取设备目录…") }
                    folders.exceptionOrNull() is SecurityException -> item {
                        ScanStatus("查看目录需要读取设备音频的权限", "授权", enabled, requestPermission)
                    }
                    folders.isFailure -> item { ScanStatus("暂时无法读取设备目录", "重试", enabled) { folderAttempt++ } }
                    choices.isEmpty() -> item { ScanStatus("设备媒体库中暂无音频目录", "刷新", enabled) { folderAttempt++ } }
                    else -> items(choices, key = { "device/${it.storageKey}" }, contentType = { "device" }) { folder ->
                        val direct = folder in excluded
                        val inherited = !direct && folder.isExcludedBy(excluded)
                        val checked = direct || inherited
                        val editable = enabled && !inherited
                        val status = when {
                            inherited -> "随上级目录排除"
                            direct -> "已单独排除"
                            else -> "参与扫描"
                        }
                        val toggle = Modifier.toggleable(value = checked, enabled = editable, role = Role.Checkbox) { exclude ->
                            edit { it.withFolderExcluded(folder, exclude) }
                        }.semantics { stateDescription = status }
                        ScanFolderRow(folder, toggle, detail = if (inherited) status else null) {
                            Checkbox(checked = checked, onCheckedChange = null, enabled = editable)
                        }
                    }
                }
            }
        }
        if (saveFailed) Text("保存失败，请重试。", Modifier.padding(horizontal = 20.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            UpdateActionButton("取消", dismiss, Modifier.weight(1f), ink.copy(alpha = .06f), ink.copy(alpha = .16f), ink, enabled)
            UpdateActionButton(
                label = when {
                    saving -> "正在保存…"
                    saveFailed -> "重试保存"
                    else -> "保存"
                },
                onClick = save@{
                    val pending = draft ?: stored?.getOrNull() ?: return@save
                    if (saving || panel?.closing == true || panel?.parentBackGestureActive == true) return@save
                    saving = true
                    saveFailed = false
                    scope.launch {
                        if (scanResult { viewModel.saveScanSettings(pending) }.isSuccess) finishSave()
                        else {
                            saving = false
                            saveFailed = true
                        }
                    }
                },
                modifier = Modifier.weight(1f), containerColor = SoftLiquidActiveTint.copy(alpha = .18f),
                borderColor = SoftLiquidActiveTint.copy(alpha = .46f), contentColor = ink,
                enabled = enabled && settings != null,
            )
        }
    }
}

@Composable
private fun ScanThresholdChoices(
    title: String, options: List<Long>, value: Long, enabled: Boolean,
    label: (Long) -> String, onSelect: (Long) -> Unit,
) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { option ->
            val selected = value == option
            Row(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) { onSelect(option) }
                .semantics { stateDescription = if (selected) "$title，已选中" else "$title，未选中" }
                .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                RadioButton(selected = selected, onClick = null, enabled = enabled)
                Text(label(option), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun ScanFolderRow(folder: LocalScanFolder, action: Modifier, detail: String? = null, trailing: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).then(action).heightIn(min = 48.dp)
        .padding(horizontal = 6.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(folder.displayPath, style = MaterialTheme.typography.bodyMedium)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
private fun ScanStatus(message: String, actionLabel: String? = null, enabled: Boolean = true, onClick: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (actionLabel != null) TextButton(onClick = onClick, enabled = enabled) { Text(actionLabel) }
    }
}

@Composable
private fun <T> rememberScanRead(viewModel: LibraryViewModel, attempt: Int, read: suspend () -> T): Result<T>? {
    var result by remember(viewModel, attempt) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(viewModel, attempt) { result = scanResult(read) }
    return result
}

private suspend fun <T> scanResult(action: suspend () -> T): Result<T> = try {
    Result.success(action())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}
