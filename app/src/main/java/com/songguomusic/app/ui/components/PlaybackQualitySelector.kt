package com.songguomusic.app.ui.components

import com.songguomusic.app.ui.motion.sourceSurfaceSpec
import com.songguomusic.app.ui.motion.SourceSurfaceKind
import com.songguomusic.app.ui.motion.sourceSurfaceMotion
import com.songguomusic.app.ui.motion.trackSurfaceSource
import com.songguomusic.app.ui.motion.rememberSurfaceOpener
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.songguomusic.app.FollowDisplayRefreshRate
import com.songguomusic.app.followDisplayRefreshRate
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.PlaybackQualityOption
import com.songguomusic.app.data.model.playbackQualityOptions
import com.songguomusic.app.data.model.playbackQualityShortLabel
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.motion.LocalSongMotion

private val QualityMenuShape = RoundedCornerShape(16.dp)
private val QualityChipShape = RoundedCornerShape(5.dp)
private val QualityRowShape = RoundedCornerShape(9.dp)
private val QualityMenuMinimumWidth = 128.dp
private val QualityMenuMaximumWidth = 154.dp
private val QualityMenuRowHorizontalPadding = 10.dp
private val QualityMenuBadgeGap = 4.dp
private val QualityMenuOuterHorizontalPadding = 6.dp
private val QualityMenuRowHeight = 34.dp
private val QualityMenuRowGap = 2.dp
private const val QualityMenuVisibleRows = 5
// Exactly five compact rows remain visible; longer provider lists scroll without exposing a sliver.
private val QualityMenuMaxHeight = 184.dp
private val QualityLongMenuMaxHeight = 183.dp
private val QualityMenuHorizontalMargin = 16.dp
private val QualityMenuVerticalMargin = 16.dp
private val QualityMenuAnchorGap = 6.dp
private const val QualityMenuOpeningDamping = .60f

/** Compact status/entry used by the full player's metadata row. */
@Composable
fun PlaybackQualityChip(
    source: MusicSource,
    quality: PlaybackQuality,
    switching: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    returnTargetKey: String? = null,
    lightweightSurface: Boolean = false,
) {
    val label = remember(source, quality) { qualityChipLabel(source, quality) }
    val sourceVisual = if (returnTargetKey != null) rememberSurfaceVisual() else null
    val glassDark = LocalSongChromeDark.current
    SideEffect {
        // Blend the recorded badge fill, rim and label into the moving glass together.
        // A separate label recording would replace the badge tint as soon as the menu is placed.
        sourceVisual?.fixedGlassDark = glassDark
    }
    val accessibilityLabel = if (switching) {
        "正在切换${source.displayName}音质"
    } else {
        "${source.displayName}当前音质$label，点击切换"
    }

    Box(
        modifier = modifier
            .height(24.dp)
            .then(if (sourceVisual == null) Modifier.trackSurfaceSource(captureBounds = true, cornerRadius = 7.dp)
                else Modifier)
            .clip(RoundedCornerShape(7.dp))
            .clickable(enabled = !switching, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = accessibilityLabel
            }
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = if (sourceVisual != null && returnTargetKey != null)
                Modifier.surfaceControlSource(sourceVisual, listOf(returnTargetKey), 5.dp) else Modifier,
        ) {
            if (lightweightSurface) {
                Box(
                    Modifier.matchParentSize()
                        .background(Color.White.copy(alpha = 0.14f), QualityChipShape)
                        .border(0.75.dp, Color.White.copy(alpha = 0.26f), QualityChipShape),
                )
            } else {
                ReferenceButtonCardBackground(QualityChipShape, Modifier.matchParentSize(),
                    standaloneMenuProgress = { 0f })
            }
            Box(
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = SoftLiquidPearlWhite.copy(alpha = if (switching) .18f else .92f),
                    fontSize = 9.sp,
                    lineHeight = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                if (switching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(8.dp),
                        strokeWidth = 1.2.dp,
                        color = SoftLiquidPearlWhite.copy(alpha = 0.82f),
                        trackColor = Color.Transparent,
                    )
                }
            }
        }
    }
}

/**
 * Expand the playback badge into the shared live-glass menu on both player surfaces.
 *
 * [qualityCap] records the last resolved lower tier for this song. It is descriptive rather than
 * a permanent lock: account tickets and CDN availability can change, so users may explicitly retry.
 */
@Composable
fun PlaybackQualityMenu(
    expanded: Boolean,
    source: MusicSource,
    selectedQuality: PlaybackQuality,
    qualityCap: PlaybackQuality?,
    unavailableQualities: Set<PlaybackQuality>,
    qualityAvailabilityKnown: Boolean,
    availableQualities: Set<PlaybackQuality>,
    neteaseSvipActive: Boolean?,
    switching: Boolean,
    glassColor: Color,
    onDismissRequest: () -> Unit,
    onQualitySelected: (PlaybackQuality) -> Unit,
    modifier: Modifier = Modifier,
    harmonizeWithArtwork: Boolean = false,
    returnTargetKey: String? = null,
) {
    val options = remember(source) { playbackQualityOptions(source) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val motion = LocalSongMotion.current
    val textMeasurer = rememberTextMeasurer()
    val titleStyle = remember {
        TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
    val membershipStyle = remember {
        TextStyle(fontSize = 8.sp, fontWeight = FontWeight.SemiBold)
    }
    val menuWidth = remember(options, density, textMeasurer, titleStyle, membershipStyle) {
        val widestRow = options.maxOfOrNull { option ->
            val titleWidth = textMeasurer.measure(option.title, style = titleStyle).size.width
            val membershipWidth = option.membershipLabel?.let { label ->
                textMeasurer.measure(label, style = membershipStyle).size.width
            } ?: 0
            titleWidth + membershipWidth
        } ?: 0
        with(density) { widestRow.toDp() }
            .plus(QualityMenuRowHorizontalPadding)
            .plus(QualityMenuBadgeGap)
            .plus(QualityMenuOuterHorizontalPadding)
            .coerceIn(QualityMenuMinimumWidth, QualityMenuMaximumWidth)
    }
    val menuMaxHeight = if (options.size > QualityMenuVisibleRows) {
        QualityLongMenuMaxHeight
    } else {
        QualityMenuMaxHeight
    }
    val selectedIndex = options.indexOfFirst { it.quality == selectedQuality }.coerceAtLeast(0)
    val firstVisibleIndex = calculateQualityMenuFirstVisibleIndex(
        selectedIndex = selectedIndex,
        optionCount = options.size,
    )
    val selectedScrollOffset = with(density) {
        ((QualityMenuRowHeight + QualityMenuRowGap) * firstVisibleIndex).roundToPx()
    }
    val scrollState = rememberScrollState(initial = selectedScrollOffset)
    LaunchedEffect(expanded, source, selectedQuality, scrollState.maxValue) {
        if (expanded) {
            scrollState.scrollTo(selectedScrollOffset.coerceAtMost(scrollState.maxValue))
        }
    }
    val menuTag = if (harmonizeWithArtwork) "immersive_playback_quality_menu" else "playback_quality_menu"
    val menuContent: @Composable () -> Unit = {
        val contentTint = MaterialTheme.colorScheme.onSurface
        Column(
            Modifier.heightIn(max = menuMaxHeight).verticalScroll(scrollState).padding(4.dp),
        ) {
            options.forEachIndexed { index, option ->
                QualityOptionRow(
                    source = source,
                    option = option,
                    selected = option.quality == selectedQuality,
                    qualityCap = qualityCap,
                    unavailableQualities = unavailableQualities,
                    qualityAvailabilityKnown = qualityAvailabilityKnown,
                    availableQualities = availableQualities,
                    neteaseSvipActive = neteaseSvipActive,
                    switching = switching,
                    contentTint = contentTint,
                    accentTint = SoftLiquidActiveTint,
                    onClick = { onQualitySelected(option.quality) },
                )
                if (index != options.lastIndex) Spacer(Modifier.height(QualityMenuRowGap))
            }
        }
    }
    if (returnTargetKey != null) {
        LiquidGlassDropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            modifier = modifier.width(menuWidth).testTag(menuTag),
            glassColor = glassColor,
            returnTargetKey = returnTargetKey,
            ownerInline = true,
            paneTitle = "播放音质",
            anchorToReturnTarget = true,
            sourceCapsuleMorph = true,
            matchSourceCapsuleBackdrop = true,
            capsuleOpeningDamping = QualityMenuOpeningDamping,
            sourceShadowElevationDp = 0f,
            verticalContentPadding = 0.dp,
        ) { menuContent() }
        return
    }
    var menuOrigin by remember { mutableStateOf(TransformOrigin(0f, 1f)) }
    val positionProvider = remember(density) {
        PlaybackQualityPopupPositionProvider(density) { _, origin -> menuOrigin = origin }
    }
    val opener = rememberSurfaceOpener(expanded)
    val visibilityState = remember { MutableTransitionState(false) }
    visibilityState.targetState = expanded
    val transition = rememberTransition(visibilityState, label = "qualityMenu")
    val animatedReveal by transition.animateFloat(
        transitionSpec = { sourceSurfaceSpec(motion, targetState, SourceSurfaceKind.MENU) },
        label = "qualityReveal",
    ) { if (it) 1f else 0f }
    val reveal = if (motion.animationsEnabled) animatedReveal else if (expanded) 1f else 0f
    if (expanded || (motion.animationsEnabled &&
            (visibilityState.currentState || visibilityState.targetState || !visibilityState.isIdle))) {
        Popup(
            popupPositionProvider = positionProvider,
            onDismissRequest = onDismissRequest,
            properties = if (!expanded) PopupProperties(
                flags = android.view.WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            ) else PopupProperties(
                focusable = true,
                dismissOnBackPress = true,
                dismissOnClickOutside = true,
                clippingEnabled = true,
            ),
        ) {
            FollowDisplayRefreshRate()
            ProvideFloatingGlassBackdrop {
                Box(
                    Modifier.followDisplayRefreshRate()
                        .sourceSurfaceMotion({ reveal }, fallbackOrigin = menuOrigin,
                            anchor = opener.anchor(expanded), exitToBottom = opener.exitsDown(expanded), cornerRadius = 16.dp)
                        .trackSurfaceSource()
                        .pointerInput(expanded) {
                            if (!expanded) awaitPointerEventScope {
                                while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                    .changes.forEach { it.consume() }
                            }
                        },
                ) {
                    Surface(
                        modifier = modifier.width(menuWidth).testTag(menuTag),
                        shape = QualityMenuShape,
                        color = Color.Transparent,
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                    ) {
                        LiquidGlassOverlay(shape = QualityMenuShape, glassColor = glassColor, revealProgress = { reveal }) {
                            menuContent()
                        }
                    }
                }
            }
        }
    }
}

internal fun calculateQualityMenuFirstVisibleIndex(
    selectedIndex: Int,
    optionCount: Int,
    visibleRows: Int = QualityMenuVisibleRows,
): Int {
    if (optionCount <= 0 || visibleRows <= 0) return 0
    val safeSelectedIndex = selectedIndex.coerceIn(0, optionCount - 1)
    val maximumFirstIndex = (optionCount - visibleRows).coerceAtLeast(0)
    return (safeSelectedIndex - (visibleRows - 1)).coerceIn(0, maximumFirstIndex)
}

@Composable
private fun QualityOptionRow(
    source: MusicSource,
    option: PlaybackQualityOption,
    selected: Boolean,
    qualityCap: PlaybackQuality?,
    unavailableQualities: Set<PlaybackQuality>,
    qualityAvailabilityKnown: Boolean,
    availableQualities: Set<PlaybackQuality>,
    neteaseSvipActive: Boolean?,
    switching: Boolean,
    contentTint: Color,
    accentTint: Color,
    onClick: () -> Unit,
) {
    // New songs carry an explicit (possibly sparse) unavailable set. Only old cached/session rows
    // fall back to the former monotonic cap so they are corrected immediately after upgrading.
    val blockedBySong = isPlaybackQualityUnavailableForSong(
        quality = option.quality,
        qualityCap = qualityCap,
        unavailableQualities = unavailableQualities,
        qualityAvailabilityKnown = qualityAvailabilityKnown,
    )
    val blockedByMembership = source == MusicSource.NETEASE &&
        option.requiresSvip &&
        neteaseSvipActive == false
    val unconfirmed = isNeteaseQualityUnconfirmed(source, option.quality, availableQualities, unavailableQualities)
    val enabled = !switching && option.isAvailable && !blockedByMembership && !blockedBySong && !unconfirmed
    val alpha = when {
        !option.isAvailable -> 0.46f
        blockedByMembership -> 0.46f
        blockedBySong -> 0.42f
        unconfirmed -> 0.46f
        else -> 1f
    }
    val accessibilityDetail = when {
        !option.isAvailable -> option.unavailableReason ?: "当前不可用"
        blockedByMembership -> "当前账号非 SVIP，切换失败"
        blockedBySong -> "当前歌曲不提供此档音质"
        unconfirmed -> "尚未确认当前歌曲提供此档音质，请稍后重新打开播放页"
        selected && switching -> "正在切换"
        selected -> "当前选中"
        else -> null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(QualityMenuRowHeight)
            .clip(QualityRowShape)
            .then(if (selected) Modifier.background(accentTint.copy(alpha = .16f))
                .border(.75.dp, accentTint.copy(alpha = .26f), QualityRowShape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics {
                role = Role.Button
                this.selected = selected
                contentDescription = buildString {
                    append(option.title)
                    option.membershipLabel?.let {
                        append('，')
                        append(it)
                    }
                    accessibilityDetail?.let {
                        append('，')
                        append(it)
                    }
                }
            }
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = option.title,
            color = contentTint.copy(alpha = 0.92f * alpha),
            fontSize = 13.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        option.membershipLabel?.let { membership ->
            Spacer(Modifier.width(QualityMenuBadgeGap))
            Text(
                text = if (unconfirmed && !blockedByMembership && !blockedBySong) "待确认" else membership,
                color = if (membership == "免费") {
                    contentTint.copy(alpha = 0.54f * alpha)
                } else {
                    accentTint.copy(alpha = 0.94f * alpha)
                },
                fontSize = 8.sp,
                lineHeight = 9.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

internal fun isPlaybackQualityUnavailableForSong(
    quality: PlaybackQuality,
    qualityCap: PlaybackQuality?,
    unavailableQualities: Set<PlaybackQuality>,
    qualityAvailabilityKnown: Boolean,
): Boolean = quality in unavailableQualities || (
    !qualityAvailabilityKnown &&
        qualityCap != null &&
        quality.rank > qualityCap.rank
    )

internal fun isNeteaseQualityUnconfirmed(
    source: MusicSource,
    quality: PlaybackQuality,
    available: Set<PlaybackQuality>,
    unavailable: Set<PlaybackQuality>,
): Boolean = source == MusicSource.NETEASE && quality in setOf(
    PlaybackQuality.SKY, PlaybackQuality.JYMASTER, PlaybackQuality.VIVID, PlaybackQuality.JYEFFECT,
) && quality !in available && quality !in unavailable

internal data class PlaybackQualityPopupPlacement(
    val x: Int,
    val y: Int,
    val placedAboveAnchor: Boolean,
)

/**
 * Aligns the selector's leading edge with the VIP/quality badge group while keeping it inside the
 * window. The compact popup grows from the badge into the artwork space above; very short windows
 * fall back below the anchor without changing the player layout.
 */
internal fun calculatePlaybackQualityPopupPlacement(
    windowWidth: Int,
    windowHeight: Int,
    popupWidth: Int,
    popupHeight: Int,
    anchorLeft: Int,
    anchorTop: Int,
    anchorBottom: Int,
    horizontalMargin: Int,
    verticalMargin: Int,
    anchorGap: Int,
): PlaybackQualityPopupPlacement {
    val horizontalRoom = (windowWidth - popupWidth).coerceAtLeast(0)
    val minimumX = horizontalMargin.coerceIn(0, horizontalRoom)
    val maximumX = (horizontalRoom - horizontalMargin).coerceAtLeast(minimumX)
    val x = anchorLeft.coerceIn(minimumX, maximumX)

    val minimumY = verticalMargin.coerceAtLeast(0)
    val maximumY = (windowHeight - verticalMargin - popupHeight).coerceAtLeast(minimumY)
    val aboveY = anchorTop - anchorGap - popupHeight
    val belowY = anchorBottom + anchorGap
    val fitsAbove = aboveY >= minimumY
    val placedAbove = fitsAbove
    val targetY = if (placedAbove) aboveY else belowY

    return PlaybackQualityPopupPlacement(
        x = x,
        y = targetY.coerceIn(minimumY, maximumY),
        placedAboveAnchor = placedAbove,
    )
}

private class PlaybackQualityPopupPositionProvider(
    density: Density,
    private val onPlacement: (Boolean, TransformOrigin) -> Unit,
) : PopupPositionProvider {
    private val horizontalMargin = with(density) { QualityMenuHorizontalMargin.roundToPx() }
    private val verticalMargin = with(density) { QualityMenuVerticalMargin.roundToPx() }
    private val anchorGap = with(density) { QualityMenuAnchorGap.roundToPx() }

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val placement = calculatePlaybackQualityPopupPlacement(
            windowWidth = windowSize.width,
            windowHeight = windowSize.height,
            popupWidth = popupContentSize.width,
            popupHeight = popupContentSize.height,
            anchorLeft = anchorBounds.left,
            anchorTop = anchorBounds.top,
            anchorBottom = anchorBounds.bottom,
            horizontalMargin = horizontalMargin,
            verticalMargin = verticalMargin,
            anchorGap = anchorGap,
        )
        onPlacement(placement.placedAboveAnchor, TransformOrigin(
            (anchorBounds.center.x - placement.x).toFloat() / popupContentSize.width.coerceAtLeast(1),
            (anchorBounds.center.y - placement.y).toFloat() / popupContentSize.height.coerceAtLeast(1),
        ))
        return IntOffset(placement.x, placement.y)
    }
}

private fun qualityChipLabel(source: MusicSource, quality: PlaybackQuality): String {
    val short = playbackQualityShortLabel(source, quality)
    return when (source) {
        MusicSource.QQ -> short.removePrefix("QQ ")
        MusicSource.KUGOU -> short.removePrefix("KG ")
        else -> short
    }
}
