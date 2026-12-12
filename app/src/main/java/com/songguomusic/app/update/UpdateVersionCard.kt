package com.songguomusic.app.update

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.GlassPressKind
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.SettingsReferenceGlassBackground
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.components.SoftLiquidPearlWhite
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.rememberGlassIconIndication
import com.songguomusic.app.ui.components.settingsDetailSurface
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.screens.settings.LocalSettingsCardBackdrop
import com.songguomusic.app.ui.theme.SongText as Text

private enum class UpdateActionVisualStage {
    IDLE,
    DOWNLOADING,
    VERIFYING,
    READY,
}

/** Shared Soft Liquid rose-pearl accent so upgrade & release-notes glyphs stay in one color family. */
private val UpdateCapsuleAccentTint = Color(0xFFFF7085)
private val UpdateReadyGreen = Color(0xFF63E69A)

/** Matches Home MiniPlayer's exact refractive liquid glass recipe over the Settings card surface. */
@Composable
internal fun UpdateLiquidGlassButtonBackdrop(
    shape: Shape,
    ink: Color,
    modifier: Modifier = Modifier,
) {
    val motion = LocalSongMotion.current
    val backdrop = LocalSettingsCardBackdrop.current
        ?: LocalGlassBackgroundBackdrop.current
        ?: LocalCoverBackdrop.current
    if (Build.VERSION.SDK_INT >= 31 && backdrop != null) {
        ProvideSongChromePlaybackMaterial(
            source = backdrop,
            dark = true,
            reducedMotion = !motion.animationsEnabled,
        ) {
            Box(modifier.songChromePlaybackMaterial(shape))
        }
    } else if (backdrop != null) {
        SettingsReferenceGlassBackground(
            shape = shape,
            modifier = modifier,
            compact = shape == CircleShape,
            cornerRadiusDp = if (shape == CircleShape) null else 22f,
            playbackMaterial = true,
        )
    } else {
        Box(modifier.clearLiquidGlass(shape, role = GlassRenderRole.CONTROL))
    }
}

@Composable
internal fun UpdateVersionCheckCard(
    updateState: UpdateUiState,
    glassShape: Shape,
    interactive: Boolean,
    buttonContainerColor: Color,
    buttonBorderColor: Color,
    onRefreshCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onInstall: ((Intent) -> Unit) -> Unit,
    onPermissionNeeded: () -> Unit,
    onSettingsUnavailable: () -> Unit,
    onOpenNotes: () -> Unit,
) {
    val context = LocalContext.current
    val motion = LocalSongMotion.current
    val haptic = LocalHapticFeedback.current
    val surfaceSource = LocalSurfaceSource.current
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }

    val triggerInstall: () -> Unit = {
        if (!context.packageManager.canRequestPackageInstalls()) {
            onPermissionNeeded()
            AppNoticeCenter.post("请允许安装应用，返回后再次点击安装")
            try {
                permissionLauncher.launch(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ),
                )
            } catch (_: Exception) {
                onSettingsUnavailable()
                AppNoticeCenter.post("请在系统设置中允许松果SONG 专属版安装应用", failure = true)
            }
        } else {
            onInstall { context.startActivity(it) }
        }
    }

    val statusText: String? = when {
        updateState.checking -> "正在检查更新…"
        updateState.preparingInstall || updateState.progress == 100 -> "正在校验安装包…"
        updateState.progress != null -> "正在下载 ${updateState.progress}%"
        updateState.readyToInstall && updateState.release != null -> "v${updateState.release.versionName} 下载完成，点击安装"
        updateState.installBlockReason != null -> updateState.installBlockReason
        updateState.error != null -> updateState.error
        updateState.release != null -> "发现新版本 v${updateState.release.versionName}"
        updateState.hasCheckedOnce && updateState.status.isNotBlank() -> updateState.status
        else -> null
    }
    val statusColor = when {
        updateState.readyToInstall -> UpdateReadyGreen
        updateState.error != null -> Color(0xFFFFB454)
        updateState.release != null && updateState.installBlockReason == null -> UpdateCapsuleAccentTint
        else -> muted
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .settingsDetailSurface(glassShape)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .testTag("settings_version_update_card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("当前版本", style = MaterialTheme.typography.bodySmall, color = muted)
                Text(
                    text = "松果SONG 专属版 · ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AnimatedVisibility(visible = !statusText.isNullOrBlank()) {
                    AnimatedContent(
                        targetState = statusText.orEmpty(),
                        transitionSpec = {
                            (fadeIn(motion.optical(140)) togetherWith fadeOut(motion.optical(90)))
                                .using(SizeTransform(clip = false))
                        },
                        label = "updateCardStatus",
                    ) { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            color = statusColor,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("update_check_status"),
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(
                    visible = updateState.release != null,
                    enter = expandHorizontally(
                        expandFrom = Alignment.End,
                        animationSpec = motion.spatialSpring(dampingRatio = 0.56f, stiffness = 420f),
                    ) + scaleIn(
                        initialScale = 0.68f,
                        transformOrigin = TransformOrigin(1f, 0.5f),
                        animationSpec = motion.spatialSpring(dampingRatio = 0.52f, stiffness = 460f),
                    ) + fadeIn(motion.optical(150)),
                    exit = shrinkHorizontally(
                        shrinkTowards = Alignment.End,
                        animationSpec = motion.spatialSpring(dampingRatio = 0.88f, stiffness = 560f),
                    ) + scaleOut(
                        targetScale = 0.78f,
                        transformOrigin = TransformOrigin(1f, 0.5f),
                        animationSpec = motion.spatialSpring(dampingRatio = 0.90f, stiffness = 580f),
                    ) + fadeOut(motion.optical(110)),
                    label = "updateAvailableCapsule",
                ) {
                    UpdateAvailableCapsule(
                        updateState = updateState,
                        ink = ink,
                        interactive = interactive,
                        onUpgradeClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val block = updateState.installBlockReason
                            when {
                                block != null -> AppNoticeCenter.post(block, failure = true)
                                updateState.preparingInstall || updateState.progress == 100 -> Unit
                                updateState.progress != null -> {
                                    onCancelDownload()
                                    AppNoticeCenter.post("已取消下载")
                                }
                                updateState.readyToInstall -> triggerInstall()
                                else -> onDownload()
                            }
                        },
                        onNotesClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            surfaceSource.returnAnchor(UpdateNotesDialogSourceKey)?.let { anchor ->
                                surfaceSource.recordAnchor(anchor) { surfaceSource.returnAnchor(UpdateNotesDialogSourceKey) }
                            }
                            onOpenNotes()
                        },
                    )
                }

                UpdateRefreshButton(
                    checking = updateState.checking,
                    enabled = interactive && updateState.progress == null && !updateState.preparingInstall,
                    ink = ink,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onRefreshCheck()
                    },
                )
            }
        }
    }
}

@Composable
private fun UpdateAvailableCapsule(
    updateState: UpdateUiState,
    ink: Color,
    interactive: Boolean,
    onUpgradeClick: () -> Unit,
    onNotesClick: () -> Unit,
) {
    val motion = LocalSongMotion.current
    val capsuleShape = remember { RoundedCornerShape(percent = 50) }
    val upgradeInteraction = remember { MutableInteractionSource() }
    val notesInteraction = remember { MutableInteractionSource() }
    val upgradePressed by upgradeInteraction.collectIsPressedAsState()
    val notesPressed by notesInteraction.collectIsPressedAsState()
    val slotIndication = rememberGlassIconIndication(GlassPressKind.Capsule)

    val upgradeScale by animateFloatAsState(
        targetValue = if (upgradePressed) 0.88f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.58f, stiffness = 700f),
        label = "upgradeSlotScale",
    )
    val notesScale by animateFloatAsState(
        targetValue = if (notesPressed) 0.88f else 1f,
        animationSpec = motion.spatialSpring(dampingRatio = 0.58f, stiffness = 700f),
        label = "notesSlotScale",
    )

    val stage = when {
        updateState.preparingInstall || updateState.progress == 100 -> UpdateActionVisualStage.VERIFYING
        updateState.progress != null -> UpdateActionVisualStage.DOWNLOADING
        updateState.readyToInstall -> UpdateActionVisualStage.READY
        else -> UpdateActionVisualStage.IDLE
    }
    val upgradeDescription = when (stage) {
        UpdateActionVisualStage.IDLE -> "下载新版本更新"
        UpdateActionVisualStage.DOWNLOADING -> "正在下载 ${updateState.progress ?: 0}%，点击取消"
        UpdateActionVisualStage.VERIFYING -> "正在校验安装包"
        UpdateActionVisualStage.READY -> "下载完成，点击安装更新"
    }

    Box(
        modifier = Modifier
            .height(44.dp)
            .testTag("update_available_capsule"),
    ) {
        UpdateLiquidGlassButtonBackdrop(
            shape = capsuleShape,
            ink = ink,
            modifier = Modifier.matchParentSize(),
        )
        Row(
            modifier = Modifier.fillMaxHeight().clip(capsuleShape),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left slot: Soft Liquid Upgrade / Download progress / Completed install glyph
            Box(
                modifier = Modifier
                    .width(46.dp)
                    .fillMaxHeight()
                    .indication(upgradeInteraction, slotIndication)
                    .semantics { contentDescription = upgradeDescription }
                    .testTag("update_capsule_upgrade_button")
                    .clickable(
                        interactionSource = upgradeInteraction,
                        indication = null,
                        enabled = interactive && stage != UpdateActionVisualStage.VERIFYING,
                        role = Role.Button,
                        onClick = onUpgradeClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = stage,
                    transitionSpec = {
                        val bounce = targetState == UpdateActionVisualStage.READY
                        (fadeIn(motion.optical(150)) + scaleIn(
                            initialScale = if (bounce) 0.52f else 0.78f,
                            animationSpec = motion.spatialSpring(
                                dampingRatio = if (bounce) 0.48f else 0.68f,
                                stiffness = 520f,
                            ),
                        )) togetherWith (fadeOut(motion.optical(100)) + scaleOut(targetScale = 0.78f))
                    },
                    label = "upgradeIconStage",
                    modifier = Modifier.graphicsLayer {
                        scaleX = upgradeScale
                        scaleY = upgradeScale
                    },
                ) { currentStage ->
                    when (currentStage) {
                        UpdateActionVisualStage.IDLE -> {
                            SoftLiquidIcon(
                                glyph = SoftLiquidGlyph.UPDATE_UPGRADE,
                                tint = UpdateCapsuleAccentTint,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        UpdateActionVisualStage.DOWNLOADING -> {
                            UpdateDownloadProgressGlyph(
                                progress = updateState.progress ?: 0,
                                trackColor = ink.copy(alpha = 0.20f),
                                activeColor = UpdateCapsuleAccentTint,
                                stopColor = UpdateCapsuleAccentTint,
                            )
                        }
                        UpdateActionVisualStage.VERIFYING -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                color = UpdateCapsuleAccentTint,
                                trackColor = ink.copy(alpha = 0.16f),
                                strokeWidth = 2.2.dp,
                            )
                        }
                        UpdateActionVisualStage.READY -> {
                            SoftLiquidIcon(
                                glyph = SoftLiquidGlyph.UPDATE_READY,
                                tint = UpdateReadyGreen,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            // Subtle glass divider between the two capsule actions
            Box(
                Modifier
                    .width(0.8.dp)
                    .height(18.dp)
                    .background(ink.copy(alpha = 0.16f)),
            )

            // Right slot: Soft Liquid Release Notes glyph in the same color scheme as Upgrade
            Box(
                modifier = Modifier
                    .width(46.dp)
                    .fillMaxHeight()
                    .indication(notesInteraction, slotIndication)
                    .surfaceReturnTarget(
                        key = UpdateNotesDialogSourceKey,
                        enabled = interactive,
                        cornerRadius = 22.dp,
                    )
                    .semantics { contentDescription = "查看完整更新说明" }
                    .testTag("update_capsule_notes_button")
                    .clickable(
                        interactionSource = notesInteraction,
                        indication = null,
                        enabled = interactive && !updateState.notesDialogVisible,
                        role = Role.Button,
                        onClick = onNotesClick,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                SoftLiquidIcon(
                    glyph = SoftLiquidGlyph.UPDATE_NOTES,
                    tint = UpdateCapsuleAccentTint,
                    contentDescription = null,
                    modifier = Modifier
                        .size(22.dp)
                        .graphicsLayer {
                            scaleX = notesScale
                            scaleY = notesScale
                        },
                )
            }
        }
    }
}

@Composable
private fun UpdateDownloadProgressGlyph(
    progress: Int,
    trackColor: Color,
    activeColor: Color,
    stopColor: Color,
) {
    val connecting = progress <= 0
    val animatedSweep by animateFloatAsState(
        targetValue = if (connecting) 96f else (progress.coerceIn(1, 100) / 100f) * 360f,
        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
        label = "updateDownloadRingSweep",
    )
    val orbit = remember { Animatable(0f) }
    LaunchedEffect(connecting) {
        if (connecting) {
            while (true) {
                orbit.animateTo(orbit.value + 360f, animationSpec = tween(durationMillis = 860, easing = LinearEasing))
                if (orbit.value >= 3600f) orbit.snapTo(orbit.value % 360f)
            }
        } else {
            val rem = orbit.value % 360f
            if (rem > 1f) {
                orbit.animateTo(orbit.value + (360f - rem), animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
            }
            orbit.snapTo(0f)
        }
    }
    Canvas(modifier = Modifier.size(24.dp)) {
        val strokePx = 2.4.dp.toPx()
        val inset = strokePx / 2f
        val arcSize = Size(size.width - strokePx, size.height - strokePx)
        val topLeft = Offset(inset, inset)
        // Base ring track
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        // Orbiting arc while connecting (0%), then live clockwise sweep (1%..100%)
        val startAngle = -90f + if (connecting) orbit.value % 360f else 0f
        drawArc(
            color = activeColor,
            startAngle = startAngle,
            sweepAngle = animatedSweep.coerceAtLeast(18f),
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
        // Centered crisp stop square (tapping cancels download)
        val stopSide = 7.dp.toPx()
        val stopCorner = 2.dp.toPx()
        drawRoundRect(
            color = stopColor,
            topLeft = Offset((size.width - stopSide) / 2f, (size.height - stopSide) / 2f),
            size = Size(stopSide, stopSide),
            cornerRadius = CornerRadius(stopCorner, stopCorner),
        )
    }
}

@Composable
private fun UpdateRefreshButton(
    checking: Boolean,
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
        label = "refreshButtonScale",
    )
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(checking) {
        if (checking) {
            while (true) {
                val next = rotation.value + 360f
                rotation.animateTo(next, animationSpec = tween(durationMillis = 740, easing = LinearEasing))
                if (rotation.value >= 3600f) rotation.snapTo(rotation.value % 360f)
            }
        } else {
            val rem = rotation.value % 360f
            if (rem > 1f) {
                val target = rotation.value + (360f - rem)
                val remainingMs = ((360f - rem) / 360f * 420f).toInt().coerceIn(120, 420)
                rotation.animateTo(target, animationSpec = tween(durationMillis = remainingMs, easing = FastOutSlowInEasing))
            }
            rotation.snapTo(0f)
        }
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = if (checking) "正在检查更新" else "检查更新" }
            .testTag(UpdateDialogSourceKey)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled && !checking,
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
                SoftLiquidIcon(
                    glyph = SoftLiquidGlyph.UPDATE_REFRESH,
                    tint = if (enabled) SoftLiquidPearlWhite else SoftLiquidPearlWhite.copy(alpha = 0.42f),
                    contentDescription = null,
                    modifier = Modifier
                        .size(22.dp)
                        .graphicsLayer { rotationZ = rotation.value },
                )
            }
        }
    }
}
