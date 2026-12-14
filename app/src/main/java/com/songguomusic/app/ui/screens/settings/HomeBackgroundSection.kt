package com.songguomusic.app.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.LocalSettingsDetailStyle
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateLiquidGlassButtonBackdrop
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
        val ink = MaterialTheme.colorScheme.onSurface
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val motion = LocalSongMotion.current
        val haptic = LocalHapticFeedback.current
        val openPicker = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            picker.launch(arrayOf("image/*"))
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .settingsDetailSurface(shape)
                .testTag("settings_home_background"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .clickable(enabled = !viewModel.busy, role = Role.Button, onClick = openPicker)
                    .padding(start = 18.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("页面背景", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(
                        text = when {
                            viewModel.busy && viewModel.busyLabel.isNotBlank() -> viewModel.busyLabel
                            image == null -> "默认跟随当前歌曲"
                            else -> "已使用自定义图片"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                        modifier = Modifier.testTag("settings_home_background_status"),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AnimatedVisibility(
                        visible = image != null,
                        enter = expandHorizontally(
                            expandFrom = Alignment.End,
                            animationSpec = motion.spatialSpring(dampingRatio = 0.56f, stiffness = 420f),
                        ) + scaleIn(
                            initialScale = 0.70f,
                            transformOrigin = TransformOrigin(1f, 0.5f),
                            animationSpec = motion.spatialSpring(dampingRatio = 0.54f, stiffness = 460f),
                        ) + fadeIn(motion.optical(150)),
                        exit = shrinkHorizontally(
                            shrinkTowards = Alignment.End,
                            animationSpec = motion.spatialSpring(dampingRatio = 0.88f, stiffness = 560f),
                        ) + scaleOut(
                            targetScale = 0.78f,
                            transformOrigin = TransformOrigin(1f, 0.5f),
                            animationSpec = motion.spatialSpring(dampingRatio = 0.90f, stiffness = 580f),
                        ) + fadeOut(motion.optical(110)),
                        label = "backgroundEditCapsule",
                    ) {
                        BackgroundCustomActionsCapsule(
                            enabled = !viewModel.busy,
                            ink = ink,
                            onCrop = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.editCurrent()
                            },
                            onReset = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.restoreDefault()
                            },
                        )
                    }

                    BackgroundPickerCircleButton(
                        image = image,
                        enabled = !viewModel.busy,
                        ink = ink,
                        onClick = openPicker,
                    )
                }
            }
            AnimatedVisibility(visible = viewModel.feedback.isNotBlank()) {
                Text(
                    text = viewModel.feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    modifier = Modifier
                        .padding(start = 18.dp, end = 18.dp, bottom = 8.dp)
                        .testTag("settings_home_background_feedback")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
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

@Composable
private fun BackgroundCustomActionsCapsule(
    enabled: Boolean,
    ink: Color,
    onCrop: () -> Unit,
    onReset: () -> Unit,
) {
    val motion = LocalSongMotion.current
    val capsuleShape = remember { RoundedCornerShape(percent = 50) }
    val cropInteraction = remember { MutableInteractionSource() }
    val resetInteraction = remember { MutableInteractionSource() }
    val cropPressed by cropInteraction.collectIsPressedAsState()
    val resetPressed by resetInteraction.collectIsPressedAsState()
    val slotIndication = rememberGlassIconIndication(GlassPressKind.Capsule)
    val cropScale by animateFloatAsState(
        targetValue = if (cropPressed && enabled) 0.88f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.58f, stiffness = 700f),
        label = "bgCropScale",
    )
    val resetScale by animateFloatAsState(
        targetValue = if (resetPressed && enabled) 0.88f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.58f, stiffness = 700f),
        label = "bgResetScale",
    )
    val tint = if (enabled) SoftLiquidPearlWhite else SoftLiquidPearlWhite.copy(alpha = 0.42f)

    Box(modifier = Modifier.height(44.dp)) {
        UpdateLiquidGlassButtonBackdrop(
            shape = capsuleShape,
            ink = ink,
            modifier = Modifier.matchParentSize(),
        )
        Row(
            modifier = Modifier.fillMaxHeight().clip(capsuleShape),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(44.dp)
                    .fillMaxHeight()
                    .indication(cropInteraction, slotIndication)
                    .semantics { contentDescription = "重新裁剪背景" }
                    .testTag("settings_home_background_crop")
                    .clickable(
                        interactionSource = cropInteraction,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onCrop,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Crop,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier
                        .size(19.dp)
                        .graphicsLayer {
                            scaleX = cropScale
                            scaleY = cropScale
                        },
                )
            }
            Box(
                Modifier
                    .width(0.8.dp)
                    .height(18.dp)
                    .background(ink.copy(alpha = 0.16f)),
            )
            Box(
                modifier = Modifier
                    .width(44.dp)
                    .fillMaxHeight()
                    .indication(resetInteraction, slotIndication)
                    .semantics { contentDescription = "恢复默认背景" }
                    .testTag("settings_home_background_reset")
                    .clickable(
                        interactionSource = resetInteraction,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onReset,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.RestartAlt,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer {
                            scaleX = resetScale
                            scaleY = resetScale
                        },
                )
            }
        }
    }
}

@Composable
private fun BackgroundPickerCircleButton(
    image: Uri?,
    enabled: Boolean,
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
        label = "bgPickerScale",
    )
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = if (image == null) "选择背景图片" else "更换背景图片" }
            .testTag("settings_home_background_pick")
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
                if (image != null) {
                    AsyncImage(
                        model = image,
                        contentDescription = "当前页面背景",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .border(
                                width = 0.9.dp,
                                brush = Brush.verticalGradient(
                                    0f to Color.White.copy(alpha = 0.65f),
                                    1f to Color.White.copy(alpha = 0.22f),
                                ),
                                shape = CircleShape,
                            ),
                    )
                } else {
                    SoftLiquidIcon(
                        glyph = SoftLiquidGlyph.WALLPAPER,
                        tint = if (enabled) SoftLiquidPearlWhite else SoftLiquidPearlWhite.copy(alpha = 0.42f),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}
