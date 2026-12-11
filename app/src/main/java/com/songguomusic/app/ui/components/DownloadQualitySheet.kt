package com.songguomusic.app.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.download.DownloadConflictAction
import com.songguomusic.app.data.download.DownloadConflictPreview
import com.songguomusic.app.data.download.DownloadLocation
import com.songguomusic.app.data.download.SongDownloadRepository
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.PlaybackQualityOption
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.playbackQualityCap
import com.songguomusic.app.data.model.playbackQualityLongLabel
import com.songguomusic.app.data.model.playbackQualityOptions
import com.songguomusic.app.data.model.playbackQualityShortLabel
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.remote.NeteasePlaybackAccountRepository
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.glass.UiLayerSpec
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.theme.PineGreen
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.update.UpdateActionButton
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Global trigger for downloading one or more NetEase songs from any UI surface. */
val LocalSongDownloadRequest = staticCompositionLocalOf<((List<Song>) -> Unit)?> { null }

data class PendingDownloadConflict(
    val songs: List<Song>,
    val quality: PlaybackQuality,
    val preview: DownloadConflictPreview,
)

@HiltViewModel
class SongDownloadFlowViewModel @Inject constructor(
    private val downloadRepository: SongDownloadRepository,
    private val playbackAccountRepository: NeteasePlaybackAccountRepository,
) : ViewModel() {
    val location: StateFlow<DownloadLocation> = downloadRepository.location
    val defaultDownloadQuality: StateFlow<PlaybackQuality> = downloadRepository.defaultDownloadQuality
    val effectiveNeteaseSvipActive: StateFlow<Boolean?> = playbackAccountRepository.effectiveNeteaseSvipActive
    val isDedicatedPlaybackActive: StateFlow<Boolean> = playbackAccountRepository.isDedicatedPlaybackActive

    var pendingSongs by mutableStateOf<List<Song>?>(null)
        private set
    var inspectingQuality by mutableStateOf<PlaybackQuality?>(null)
        private set
    var pendingConflict by mutableStateOf<PendingDownloadConflict?>(null)
        private set
    private var inspectJob: Job? = null

    fun requestDownload(songs: List<Song>) {
        val candidates = songs.filter { it.source == MusicSource.NETEASE }.distinctBy { it.stableKey }
        if (candidates.isEmpty()) {
            AppNoticeCenter.post("仅支持下载网易云音乐歌曲", failure = true)
            return
        }
        inspectJob?.cancel()
        inspectingQuality = null
        pendingConflict = null
        pendingSongs = candidates
    }

    fun dismissSheet() {
        inspectJob?.cancel()
        inspectingQuality = null
        pendingSongs = null
    }

    fun dismissConflict() {
        pendingConflict = null
    }

    fun selectQuality(quality: PlaybackQuality) {
        val songs = pendingSongs ?: return
        if (inspectingQuality != null) return
        inspectingQuality = quality
        inspectJob?.cancel()
        inspectJob = viewModelScope.launch {
            try {
                downloadRepository.setDefaultDownloadQuality(quality)
                val preview = downloadRepository.inspectConflicts(songs, quality)
                if (pendingSongs !== songs) return@launch
                if (preview.hasConflicts) {
                    inspectingQuality = null
                    pendingSongs = null
                    pendingConflict = PendingDownloadConflict(songs, quality, preview)
                } else {
                    val count = downloadRepository.enqueueDownloads(songs, quality, DownloadConflictAction.SKIP)
                    inspectingQuality = null
                    pendingSongs = null
                    postEnqueuedNotice(songs, count, quality)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                inspectingQuality = null
                AppNoticeCenter.post("检查下载目录失败，请确认目录权限后重试", failure = true)
            }
        }
    }

    fun resolveConflict(action: DownloadConflictAction) {
        val conflict = pendingConflict ?: return
        pendingConflict = null
        viewModelScope.launch {
            try {
                val count = downloadRepository.enqueueDownloads(conflict.songs, conflict.quality, action)
                postEnqueuedNotice(conflict.songs, count, conflict.quality)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post("加入下载队列失败，请重试", failure = true)
            }
        }
    }

    fun setCustomDownloadTree(uri: Uri) {
        viewModelScope.launch {
            downloadRepository.setCustomDownloadTree(uri)
                .onSuccess { updated -> AppNoticeCenter.post("下载目录已切换至 ${updated.displayPath}") }
                .onFailure { AppNoticeCenter.post("无法使用该目录，请选择可写的公开文件夹", failure = true) }
        }
    }

    private fun postEnqueuedNotice(songs: List<Song>, count: Int, quality: PlaybackQuality) {
        if (count <= 0) return
        val qualityLabel = playbackQualityShortLabel(MusicSource.NETEASE, quality)
        val message = if (songs.size == 1) {
            "已开始下载《${songs.first().title}》（$qualityLabel）"
        } else {
            "已加入 $count 首歌曲到下载队列（$qualityLabel）"
        }
        AppNoticeCenter.post(message)
    }
}

@Composable
internal fun SongDownloadFlowHost(
    glassColor: Color,
    viewModel: SongDownloadFlowViewModel = hiltViewModel(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalSongDownloadRequest provides viewModel::requestDownload) {
        content()
        SongDownloadFlowModals(glassColor = glassColor, viewModel = viewModel)
    }
}

@Composable
internal fun SongDownloadFlowModals(
    glassColor: Color,
    viewModel: SongDownloadFlowViewModel,
) {
    val context = LocalContext.current
    val location by viewModel.location.collectAsStateWithLifecycle()
    val defaultQuality by viewModel.defaultDownloadQuality.collectAsStateWithLifecycle()
    val effectiveSvip by viewModel.effectiveNeteaseSvipActive.collectAsStateWithLifecycle()
    val dedicatedActive by viewModel.isDedicatedPlaybackActive.collectAsStateWithLifecycle()
    var pendingPermissionQuality by remember { mutableStateOf<PlaybackQuality?>(null) }
    val pickDirectory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.setCustomDownloadTree(uri)
    }
    val requestLegacyWritePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val quality = pendingPermissionQuality
        pendingPermissionQuality = null
        if (granted && quality != null) {
            viewModel.selectQuality(quality)
        } else if (!granted) {
            AppNoticeCenter.post("Android 8–9 写入默认目录需存储权限，也可在上方选择自定义目录", failure = true)
        }
    }

    LaunchedEffect(viewModel.pendingSongs) {
        if (viewModel.pendingSongs == null) {
            pendingPermissionQuality = null
        }
    }

    viewModel.pendingSongs?.let { songs ->
        DownloadQualitySheet(
            songs = songs,
            selectedQuality = defaultQuality,
            inspectingQuality = viewModel.inspectingQuality,
            neteaseSvipActive = effectiveSvip,
            dedicatedSourceActive = dedicatedActive,
            location = location,
            glassColor = glassColor,
            onSelectQuality = { quality ->
                val needsLegacyWritePermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                    location is DownloadLocation.DefaultMediaStore &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                if (needsLegacyWritePermission) {
                    pendingPermissionQuality = quality
                    requestLegacyWritePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                } else {
                    viewModel.selectQuality(quality)
                }
            },
            onChangeLocation = { pickDirectory.launch(null) },
            onDismiss = {
                pendingPermissionQuality = null
                viewModel.dismissSheet()
            },
        )
    }
    viewModel.pendingConflict?.let { conflict ->
        DownloadConflictDialog(
            conflict = conflict,
            glassColor = glassColor,
            onResolve = viewModel::resolveConflict,
            onDismiss = viewModel::dismissConflict,
        )
    }
}

private val DownloadSheetText: Color
    @Composable get() = playbackGlassForegroundColor(ClearGlassInk)
private val DownloadSheetSecondaryText: Color
    @Composable get() = playbackGlassForegroundColor(ClearGlassSecondaryInk)
private val MultiChannelWarningDarkTint = Color(0xFFFFCA7A)
private val MultiChannelWarningLightTint = Color(0xFFB36818)
private val DownloadQualityRowShape = RoundedCornerShape(16.dp)
private val DownloadQualityBadgeShape = RoundedCornerShape(6.dp)

@Composable
internal fun DownloadQualitySheet(
    songs: List<Song>,
    selectedQuality: PlaybackQuality,
    inspectingQuality: PlaybackQuality?,
    neteaseSvipActive: Boolean?,
    dedicatedSourceActive: Boolean,
    location: DownloadLocation,
    glassColor: Color,
    onSelectQuality: (PlaybackQuality) -> Unit,
    onChangeLocation: () -> Unit,
    onDismiss: () -> Unit,
) {
    val policy = LocalSongMotion.current
    val options = remember { playbackQualityOptions(MusicSource.NETEASE) }
    val singleSong = songs.singleOrNull()
    val panelMotion = rememberGlassPanelMotion(returnKey = "download-quality-sheet", kind = SourceSurfaceKind.PANEL)
    val currentDismiss by rememberUpdatedState(onDismiss)
    val dismiss: () -> Unit = { panelMotion.dismiss { currentDismiss() } }
    val acceptsInput: () -> Boolean = { !panelMotion.closing && panelMotion.referenceChildInput?.returningToBrowse != true }
    val title = if (singleSong != null) "下载歌曲" else "下载 ${songs.size} 首歌曲"
    val subtitle = if (singleSong != null) {
        "${singleSong.title} · ${singleSong.displayArtist}"
    } else {
        "默认按所选音质下载，无该档位时自动顺延至最高可用音质"
    }

    SourceModalSheet(
        panelMotion = panelMotion,
        onDismissRequest = dismiss,
        scrimColor = Color.Black.copy(alpha = 0.28f),
        title = title,
    ) {
        val backdrop = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current
        ProvideSongChromePlaybackMaterial(
            backdrop,
            dark = LocalSongChromeDark.current,
            reducedMotion = !policy.spatialMotionEnabled,
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                MenuChildSheetGlass(
                    shape = UiLayerSpec.ModalSheetShape,
                    modifier = Modifier.fillMaxWidth().testTag("download_quality_sheet"),
                    glassColor = glassColor,
                ) {
                    val darkSheet = LocalSongChromeDark.current
                    val primaryInk = DownloadSheetText
                    val secondaryInk = DownloadSheetSecondaryText
                    val readabilityScrim = if (darkSheet) {
                        Color(0xFF131D17).copy(alpha = 0.62f)
                    } else {
                        Color(0xFFFAF6EE).copy(alpha = 0.72f)
                    }
                    val listScrollState = rememberScrollState()
                    val selectedIndex = remember(options, selectedQuality) {
                        options.indexOfFirst { it.quality == selectedQuality }.coerceAtLeast(0)
                    }
                    LaunchedEffect(selectedIndex, listScrollState.maxValue) {
                        if (selectedIndex >= 4 && listScrollState.maxValue > 0) {
                            listScrollState.scrollTo(listScrollState.maxValue)
                        }
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(readabilityScrim)
                            .glassForegroundReveal()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Box(
                            Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(UiLayerSpec.SheetHandleWidth)
                                .height(UiLayerSpec.SheetHandleHeight)
                                .clip(UiLayerSpec.SheetHandleShape)
                                .background(UiLayerSpec.SheetHandleColor),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f).padding(start = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = title,
                                        color = primaryInk,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (dedicatedSourceActive) {
                                        Box(
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(PineGreen.copy(alpha = 0.22f))
                                                .border(0.75.dp, PineGreen.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                                .padding(horizontal = 7.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                text = "专属音源",
                                                color = primaryInk,
                                                fontSize = 10.sp,
                                                lineHeight = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = subtitle,
                                    color = secondaryInk,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            GlassIconButton(
                                onClick = dismiss,
                                modifier = Modifier.size(48.dp).testTag("download_quality_close"),
                                trackSource = false,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "关闭下载音质面板",
                                    modifier = Modifier.size(20.dp),
                                    tint = secondaryInk,
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 384.dp)
                                .verticalScroll(listScrollState),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            options.forEach { option ->
                                DownloadQualityOptionRow(
                                    option = option,
                                    singleSong = singleSong,
                                    isSelected = option.quality == selectedQuality,
                                    isInspecting = inspectingQuality == option.quality,
                                    anyInspecting = inspectingQuality != null,
                                    neteaseSvipActive = neteaseSvipActive,
                                    darkSheet = darkSheet,
                                    primaryInk = primaryInk,
                                    secondaryInk = secondaryInk,
                                    onClick = {
                                        if (acceptsInput()) onSelectQuality(option.quality)
                                    },
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        HorizontalDivider(color = primaryInk.copy(alpha = 0.12f))
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(primaryInk.copy(alpha = 0.06f))
                                .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = secondaryInk,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                Text(
                                    text = "保存位置",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = secondaryInk,
                                )
                                Text(
                                    text = location.displayPath,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = primaryInk,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("download_sheet_location"),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable(
                                        enabled = inspectingQuality == null && acceptsInput(),
                                        role = Role.Button,
                                        onClick = onChangeLocation,
                                    )
                                    .padding(horizontal = 12.dp)
                                    .testTag("download_sheet_change_dir"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "更换目录",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = SoftLiquidActiveTint,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadQualityOptionRow(
    option: PlaybackQualityOption,
    singleSong: Song?,
    isSelected: Boolean,
    isInspecting: Boolean,
    anyInspecting: Boolean,
    neteaseSvipActive: Boolean?,
    darkSheet: Boolean,
    primaryInk: Color,
    secondaryInk: Color,
    onClick: () -> Unit,
) {
    val unavailableForSong = singleSong != null && isPlaybackQualityUnavailableForSong(
        quality = option.quality,
        qualityCap = singleSong.playbackQualityCap,
        unavailableQualities = singleSong.unavailablePlaybackQualities.orEmpty(),
        qualityAvailabilityKnown = singleSong.hasPlaybackQualityAvailability,
    )
    val confirmedForSong = singleSong != null &&
        option.quality in singleSong.availablePlaybackQualities.orEmpty()
    val blockedByMembership = option.requiresSvip && neteaseSvipActive == false
    val enabled = option.isAvailable && !blockedByMembership && !anyInspecting
    val multiChannel = option.quality == PlaybackQuality.SKY || option.quality == PlaybackQuality.VIVID
    val contentAlpha = when {
        !option.isAvailable || blockedByMembership -> 0.44f
        unavailableForSong -> 0.72f
        else -> 1f
    }
    val shortBadge = remember(option.quality) {
        playbackQualityShortLabel(MusicSource.NETEASE, option.quality)
    }
    val detailText = when {
        blockedByMembership -> "当前音源非 SVIP，无法获取此档位"
        multiChannel && unavailableForSong -> "多声道，便携播放器可能不支持 · 此曲无此档将顺延"
        multiChannel -> "多声道，便携播放器可能不支持"
        unavailableForSong -> "当前歌曲暂无此档位，下载将自动顺延"
        confirmedForSong -> "${option.subtitle} · 当前歌曲已确认提供"
        else -> option.subtitle
    }
    val warningTint = if (darkSheet) MultiChannelWarningDarkTint else MultiChannelWarningLightTint
    val detailColor = when {
        multiChannel && !blockedByMembership -> warningTint.copy(alpha = 0.96f * contentAlpha)
        else -> secondaryInk.copy(alpha = secondaryInk.alpha * contentAlpha)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(DownloadQualityRowShape)
            .background(
                if (isSelected) PineGreen.copy(alpha = if (darkSheet) 0.34f else 0.18f)
                else primaryInk.copy(alpha = if (darkSheet) 0.08f else 0.05f),
            )
            .border(
                width = if (isSelected) 1.dp else 0.6.dp,
                color = if (isSelected) Color(0xFF9DE3B0).copy(alpha = 0.56f) else primaryInk.copy(alpha = 0.14f),
                shape = DownloadQualityRowShape,
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag("download_quality_${option.quality.name}")
            .semantics {
                role = Role.Button
                selected = isSelected
                contentDescription = buildString {
                    append(option.title)
                    option.membershipLabel?.let { append("，"); append(it) }
                    append("，")
                    append(detailText)
                }
            }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = option.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryInk.copy(alpha = contentAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (shortBadge.isNotBlank()) {
                    Box(
                        Modifier
                            .clip(DownloadQualityBadgeShape)
                            .background(primaryInk.copy(alpha = 0.09f * contentAlpha))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = shortBadge,
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = primaryInk.copy(alpha = 0.80f * contentAlpha),
                            maxLines = 1,
                        )
                    }
                }
            }
            Text(
                text = detailText,
                style = MaterialTheme.typography.bodySmall,
                color = detailColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            option.membershipLabel?.let { label ->
                val badgeColor = if (label == "免费") {
                    secondaryInk.copy(alpha = 0.72f * contentAlpha)
                } else {
                    SoftLiquidActiveTint.copy(alpha = 0.96f * contentAlpha)
                }
                Text(
                    text = label,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeColor,
                    maxLines = 1,
                )
            }
            if (isInspecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = SoftLiquidActiveTint,
                )
            } else if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "上次选择",
                    modifier = Modifier.size(18.dp),
                    tint = SoftLiquidActiveTint,
                )
            }
        }
    }
}

@Composable
internal fun DownloadConflictDialog(
    conflict: PendingDownloadConflict,
    glassColor: Color,
    onResolve: (DownloadConflictAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val preview = conflict.preview
    val qualityTitle = remember(conflict.quality) {
        playbackQualityLongLabel(MusicSource.NETEASE, conflict.quality)
    }
    if (conflict.songs.size <= 1) {
        val fileName = preview.sampleConflictNames.firstOrNull().orEmpty()
        LiquidGlassConfirmDialog(
            title = "文件已存在",
            message = buildString {
                append("目标目录已存在同名文件")
                if (fileName.isNotBlank()) append("：\n$fileName")
                append("\n\n是否使用 $qualityTitle 覆盖原文件？")
            },
            confirmLabel = "覆盖",
            dismissLabel = "取消",
            destructive = true,
            glassColor = glassColor,
            compact = false,
            confirmButtonModifier = Modifier.testTag("download_conflict_overwrite"),
            dismissButtonModifier = Modifier.testTag("download_conflict_cancel"),
            onConfirm = { onResolve(DownloadConflictAction.OVERWRITE) },
            onDismiss = onDismiss,
        )
        return
    }

    val samples = preview.sampleConflictNames.take(3).joinToString("\n") { "• $it" }
    val message = buildString {
        append("目标目录已存在 ${preview.conflictCount}/${preview.totalCount} 首同名歌曲。")
        if (samples.isNotBlank()) {
            append("\n\n")
            append(samples)
            if (preview.conflictCount > preview.sampleConflictNames.size.coerceAtMost(3)) {
                append("\n…等 ${preview.conflictCount} 个文件")
            }
        }
        append("\n\n请选择处理方式：")
    }
    LiquidGlassDialogFrame(
        title = "发现同名文件",
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        showHeader = true,
        headerTitleMaxLines = 2,
        motionKind = SourceSurfaceKind.PANEL,
    ) {
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp)
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UpdateActionButton(
                label = "跳过已存在",
                onClick = glassCommittedAction { onResolve(DownloadConflictAction.SKIP) },
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("download_conflict_skip"),
                containerColor = SoftLiquidActiveTint.copy(alpha = 0.16f),
                borderColor = SoftLiquidActiveTint.copy(alpha = 0.45f),
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
            UpdateActionButton(
                label = "全部覆盖",
                onClick = glassCommittedAction { onResolve(DownloadConflictAction.OVERWRITE) },
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("download_conflict_overwrite_all"),
                containerColor = Color(0xFFC94135).copy(alpha = 0.20f),
                borderColor = Color(0xFFC94135).copy(alpha = 0.52f),
                contentColor = if (!LocalGlassDarkInk.current) Color(0xFFFFBDB7) else Color(0xFFC94135),
            )
        }
    }
}
