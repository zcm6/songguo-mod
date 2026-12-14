package com.songguomusic.app.ui.screens.mine

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.GlassDialogSiblingOverlay
import com.songguomusic.app.ui.components.GlassMaterialTheme
import com.songguomusic.app.ui.components.GlassPanelMotion
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import com.songguomusic.app.ui.components.LocalRootCardSlotBridge
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.RootAccountSettingsCardHost
import com.songguomusic.app.ui.components.RootCardTarget
import com.songguomusic.app.ui.components.SettingsCardPlacement
import com.songguomusic.app.ui.components.SettingsReferenceGlassColorScheme
import com.songguomusic.app.ui.components.SettingsReferenceGlassInk
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.components.chrome.rememberSongChromeNavigationMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.components.liquidTouchLight
import com.songguomusic.app.ui.components.nestedGlassFill
import com.songguomusic.app.ui.components.rememberGlassDialogSiblingOverlayHost
import com.songguomusic.app.ui.components.rememberRootAccountSettingsState
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.referenceCardShadowElevationDp
import com.songguomusic.app.ui.motion.rememberFloatingButtonCardBackdrop
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.theme.SongOutlinedTextField
import com.songguomusic.app.ui.theme.SongText as Text

private const val LibraryPlaylistActionsSource = "library_playlist_actions"
private const val LibraryCreatePlaylistSource = "library_create_playlist"
private const val LibraryCreatePlaylistOverlay = "library_create_playlist_overlay"
private const val LibraryCreatePlaylistReopen = "library_create_playlist_reopen"

@Composable
internal fun LibraryCreatePlaylistAction(
    onCreate: () -> Unit,
    createEnabled: Boolean,
    createDescription: String,
    actionWidth: Dp,
    visuallyEnabled: Boolean = createEnabled,
) {
    val visual = rememberSurfaceVisual(recordOnDemand = true)
    val glyphs = rememberSurfaceVisual(recordOnDemand = true)
    val material = rememberSongChromeNavigationMaterial()
    val dark = LocalSongChromeDark.current
    SideEffect {
        visual.foreground = glyphs
        glyphs.recordingOwner = visual
        visual.fixedGlassDark = dark
    }
    val ink = MaterialTheme.colorScheme.onSurface
    val disabledInk = ink.copy(alpha = ink.alpha * .38f)
    val touch = PageHeaderMetrics.TouchSize
    val surface = minOf(PageHeaderMetrics.ButtonSurfaceSize, actionWidth)
    Box(
        Modifier.width(actionWidth).height(touch).armSurfaceVisualOnTouch(visual).testTag(LibraryPlaylistActionsSource),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(surface)
                .graphicsLayer {
                    shape = CircleShape
                    // Give the resting capsule the same outer shadow as the card's final pose.
                    shadowElevation = if (visual.replaced()) 0f else referenceCardShadowElevationDp(0f).dp.toPx()
                    ambientShadowColor = Color.Black.copy(alpha = .22f)
                    spotShadowColor = Color.Black.copy(alpha = .22f)
                }
                .surfaceControlSource(visual, listOf(LibraryCreatePlaylistSource), surface / 2),
        ) {
            Box(
                Modifier.matchParentSize().then(
                    if (Build.VERSION.SDK_INT >= 31 && material != null) {
                        Modifier.songChromePlaybackMaterial(
                            CircleShape, morphProgress = { 0f }, detailDiffusionProgress = { 0f },
                        )
                    } else {
                        Modifier.clearLiquidGlass(CircleShape, role = GlassRenderRole.CONTROL)
                    },
                ).clip(CircleShape),
            )
            Box(Modifier.matchParentSize().recordSurfaceVisual(glyphs), contentAlignment = Alignment.Center) {
                LibraryNavigationIcon(LibraryNavigationGlyph.NEW_PLAYLIST,
                    tint = if (visuallyEnabled) ink else disabledInk,
                    modifier = Modifier.size(22.dp))
            }
        }
        GlassIconButton(
            onClick = onCreate,
            enabled = createEnabled,
            modifier = Modifier.matchParentSize()
                .graphicsLayer { alpha = if (visual.replaced()) 0f else 1f }
                .testTag(LibraryCreatePlaylistSource)
                .semantics { contentDescription = createDescription },
            elasticTap = true,
            trackSource = false,
        ) {}
    }
}

@Composable
internal fun LibraryCreatePlaylistDialog(
    title: String,
    sourceName: String,
    glassColor: Color,
    onDismiss: () -> Unit,
    onPanelReady: (GlassPanelMotion) -> (() -> Unit),
    onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    val candidate = if (Build.VERSION.SDK_INT >= 33) rememberGlassDialogSiblingOverlayHost() else null
    val overlayHost = remember { candidate?.takeIf { it.canAttach() } }
    val surfaceSource = LocalSurfaceSource.current
    val anchor = { surfaceSource.returnAnchor(LibraryCreatePlaylistSource) }
    val useAccountCard = remember { overlayHost != null && anchor() != null }
    if (overlayHost != null && useAccountCard) {
        val state = rememberRootAccountSettingsState()
        val latestPanelReady by rememberUpdatedState(onPanelReady)
        DisposableEffect(state) {
            val unregister = latestPanelReady(state.panel)
            onDispose { unregister() }
        }
        LaunchedEffect(state) { state.select(RootCardTarget.ACCOUNT, anchor()) }
        val backdrop = rememberFloatingButtonCardBackdrop(
            retained = null, allowRootCapture = true,
            inherited = LocalPopupCoverBackdrop.current ?: LocalCoverBackdrop.current,
        )
        CompositionLocalProvider(LocalPopupCoverBackdrop provides backdrop) {
            GlassDialogSiblingOverlay(overlayHost, onHostLost = onDismiss, overlayTag = LibraryCreatePlaylistOverlay) {
                RootAccountSettingsCardHost(
                    state = state,
                    host = overlayHost,
                    glassColor = glassColor,
                    sourceAnchor = { anchor() },
                    eligible = state.present && state.closing && state.panel.canReopen,
                    onSelect = { state.select(it, anchor()) },
                    onClosed = onDismiss,
                    accountContent = {
                        val slot = requireNotNull(LocalRootCardSlotBridge.current)
                        CompositionLocalProvider(LocalGlassDarkInk provides true) {
                            GlassMaterialTheme(colorScheme = SettingsReferenceGlassColorScheme) {
                                SettingsCardPlacement(
                                    anchor = slot::sourceAnchor,
                                    onPlaced = slot::onPlaced,
                                    placeContent = { slot.participating },
                                    horizontalPadding = PageCardMetrics.HorizontalPadding,
                                ) {
                                    Column(Modifier.fillMaxWidth().heightIn(max = 620.dp)
                                        .then(slot.bodyModifier())
                                        .testTag("library_create_playlist_account_card")
                                        .semantics { paneTitle = title }) {
                                        LibraryPlaylistCreationHeader(sourceName, slot::close,
                                            slot.active && !slot.panel.parentBackGestureActive,
                                            modifier = Modifier.onSizeChanged {
                                                slot.accountHeadingSize = it
                                                slot.accountHeaderHeight = it.height
                                            })
                                        HorizontalDivider(color = SettingsReferenceGlassInk.copy(alpha = .08f))
                                        Box(Modifier.weight(1f, fill = false).onSizeChanged {
                                            slot.accountFirstRowHeight = it.height
                                        }) {
                                            LibraryPlaylistCreationFields(name, { name = it }, onConfirm)
                                        }
                                    }
                                }
                            }
                        }
                    },
                    settingsContent = {},
                    sourceTargets = listOf(RootCardTarget.ACCOUNT),
                    accountDescription = "重新展开新建歌单",
                    accountSourceTag = LibraryCreatePlaylistReopen,
                )
            }
        }
        return
    }

    LiquidGlassDialogFrame(
        title = title,
        song = null,
        glassColor = glassColor,
        onDismiss = onDismiss,
        buttonGlassExpansion = true,
        motionSourceKey = LibraryCreatePlaylistSource,
        overlayHost = overlayHost,
        overlayTag = LibraryCreatePlaylistOverlay,
        elasticButtonExpansion = true,
        cardHorizontalPadding = PageCardMetrics.HorizontalPadding,
        onPanelReady = onPanelReady,
        reopenContentDescription = "重新展开新建歌单",
        reopenTestTag = LibraryCreatePlaylistReopen,
        headerContent = { dismiss, dismissEnabled ->
            LibraryPlaylistCreationHeader(sourceName, dismiss, dismissEnabled)
        },
    ) { LibraryPlaylistCreationFields(name, { name = it }, onConfirm) }
}

@Composable
private fun LibraryPlaylistCreationHeader(
    sourceName: String,
    dismiss: () -> Unit,
    dismissEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth()
            .testTag("library_create_playlist_header")
            .padding(start = 20.dp, top = 12.dp, end = 10.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "新建歌单",
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                sourceName,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        GlassIconButton(
            onClick = dismiss,
            enabled = dismissEnabled,
            modifier = Modifier.testTag("library_create_playlist_close"),
            elasticTap = true,
            trackSource = false,
        ) {
            Icon(Icons.Filled.Close, contentDescription = "关闭", tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun LibraryPlaylistCreationFields(name: String, onNameChanged: (String) -> Unit, onConfirm: (String) -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    val canCreate = name.isNotBlank()
    val submit = glassCommittedAction { onConfirm(name.trim()) }
    Column(
        modifier = Modifier.fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SongOutlinedTextField(
            value = name,
            onValueChange = onNameChanged,
            label = { Text("歌单名称") },
            modifier = Modifier.fillMaxWidth().testTag("library_create_playlist_name"),
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ink.copy(alpha = .52f),
                unfocusedBorderColor = ink.copy(alpha = .24f),
                focusedLabelColor = ink.copy(alpha = .8f),
                cursorColor = ink,
            ),
        )
        Box(
            modifier = Modifier.widthIn(min = 92.dp)
                .heightIn(min = 48.dp)
                .testTag("library_create_playlist_submit")
                .nestedGlassFill(CircleShape, strength = if (canCreate) .16f else .06f)
                .liquidTouchLight(CircleShape)
                .clickable(enabled = canCreate, role = Role.Button, onClick = submit)
                .padding(horizontal = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "创建",
                color = ink.copy(alpha = if (canCreate) 1f else .42f),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}
