package com.songguomusic.app.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.songguomusic.app.data.prefs.BackgroundCropRect
import com.songguomusic.app.data.prefs.BackgroundImageDraft
import com.songguomusic.app.data.prefs.HomeBackgroundRepository
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.update.UpdateActionButton
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class HomeBackgroundSettingsViewModel @Inject constructor(
    private val repository: HomeBackgroundRepository,
) : ViewModel() {
    val image = repository.image.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    var busy by mutableStateOf(false)
        private set
    var feedback by mutableStateOf("")
        private set
    var busyLabel by mutableStateOf("")
        private set
    var draft by mutableStateOf<BackgroundImageDraft?>(null)
        private set

    fun select(uri: Uri?) {
        if (uri == null) return // Canceling the system picker never changes the saved image.
        execute("", "正在读取…") { draft = repository.prepareImage(uri) }
    }

    fun editCurrent() = execute("", "正在读取…") { draft = repository.prepareCurrent() }

    fun confirm(crop: BackgroundCropRect) {
        val editing = draft ?: return
        execute("页面背景已更新") {
            repository.saveCrop(editing, crop)
            draft = null
        }
    }

    fun dismissCrop() {
        if (busy) return
        draft?.let(repository::discardDraft)
        draft = null
    }

    override fun onCleared() {
        draft?.let(repository::discardDraft)
        super.onCleared()
    }

    fun restoreDefault() = execute("已恢复默认背景", "正在恢复…") { repository.restoreDefault() }

    private fun execute(success: String, label: String = "正在保存…", operation: suspend () -> Unit) {
        if (busy) return
        busy = true
        busyLabel = label
        feedback = ""
        viewModelScope.launch {
            try {
                operation()
                feedback = success
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                feedback = when (error) {
                    is SecurityException -> "无法访问图片，请重新选择"
                    is IllegalArgumentException, is IllegalStateException ->
                        error.message?.takeIf { it.any { c -> c in '\u4e00'..'\u9fff' } }
                            ?: "这张图片无法读取，请换一张重试"
                    else -> "图片保存失败，请检查文件和剩余存储空间后重试"
                }
            } finally {
                busyLabel = ""
                busy = false
            }
        }
    }
}

/** Keep the picker registration, draft and crop host alive when its card leaves a lazy viewport. */
@Composable
internal fun rememberHomeBackgroundSectionContent(
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    viewModel: HomeBackgroundSettingsViewModel = hiltViewModel(),
    showDialogs: Boolean = true,
): @Composable () -> Unit {
    val image by viewModel.image.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), viewModel::select)
    val shape = RoundedCornerShape(22.dp)
    val content: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().settingsDetailSurface(shape)
                .testTag("settings_home_background").padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("页面背景", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    Text(if (image == null) "默认跟随当前歌曲" else "已使用自定义图片",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("settings_home_background_status"))
                }
                if (image != null) AsyncImage(model = image, contentDescription = "当前页面背景",
                    contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)))
            }
            if (image != null) UpdateActionButton(label = "重新裁剪", onClick = viewModel::editCurrent,
                enabled = !viewModel.busy, containerColor = buttonContainerColor,
                borderColor = buttonBorderColor, contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth().testTag("settings_home_background_crop"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                UpdateActionButton(label = if (viewModel.busy) viewModel.busyLabel else if (image == null) "选择图片" else "更换图片",
                    onClick = { picker.launch(arrayOf("image/*")) }, enabled = !viewModel.busy,
                    containerColor = buttonContainerColor, borderColor = buttonBorderColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag("settings_home_background_pick"))
                UpdateActionButton(label = "恢复默认", onClick = viewModel::restoreDefault,
                    enabled = image != null && !viewModel.busy,
                    containerColor = buttonContainerColor, borderColor = buttonBorderColor,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).testTag("settings_home_background_reset"))
            }
            if (viewModel.feedback.isNotBlank()) Text(viewModel.feedback, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("settings_home_background_feedback")
                    .semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
    if (showDialogs) {
        CompositionLocalProvider(LocalSettingsDetailStyle provides false) {
            viewModel.draft?.let { draft ->
                BackgroundCropDialog(draft = draft, busy = viewModel.busy,
                    onDismiss = viewModel::dismissCrop, onConfirm = viewModel::confirm,
                    feedback = viewModel.feedback)
            }
        }
    }
    return content
}
