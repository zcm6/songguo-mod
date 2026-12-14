package com.songguomusic.app.ui.screens.playlist

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.components.chrome.*
import com.songguomusic.app.ui.motion.*
import com.songguomusic.app.ui.screens.catalog.LocalArtistPickerPlaybackOwner
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.ui.theme.songTextColor
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

private val TopBarCapsule = RoundedCornerShape(percent = 50)
private val TopBarHeight = 52.dp
private val TopBarTitleEndGap = 12.dp
private val TopBarSearchTextStart =
    (PageHeaderMetrics.TouchSize + PageHeaderMetrics.IconSize) / 2 + PageHeaderMetrics.ButtonContentGap

private class TopBarSearchMotion(initial: Float) {
    val progress = Animatable(initial)
    // Retain the last derivative before LaunchedEffect cancels the old animation.
    var velocity = 0f
    var heldProgress by mutableStateOf<Float?>(null)
    var measuredProgress = initial
    var revision = 0
    fun holdPresentation() {
        if (heldProgress != null) return
        heldProgress = measuredProgress
        velocity = 0f
        revision++
    }
}

/** One persistent inline shell. Logical input ownership never waits for its spring. */
@Composable
internal fun PlaylistTopBarMorph(
    searchActive: Boolean,
    searchQuery: String,
    onSearchActiveChange: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    overflowActions: List<PlaylistOverflowAction>,
    menuGlassColor: Color,
    modifier: Modifier = Modifier,
    showSearch: Boolean = true,
    searchLabel: String = "搜索歌单内歌曲",
) {
    val active = showSearch && searchActive
    val inputActive = remember { mutableStateOf(active) }
    SideEffect { inputActive.value = active }
    val motion = LocalSongMotion.current
    val animation = remember { TopBarSearchMotion(if (active) 1f else 0f) }
    val rawProgress: () -> Float = { animation.heldProgress ?: animation.progress.value }
    val progress: () -> Float = { rawProgress().coerceIn(0f, 1f) }
    var moreExpanded by remember { mutableStateOf(false) }
    val owner = LocalSurfaceOwner.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val menuPlayback = remember(owner) { PlaylistMenuPlaybackGate() }
    DisposableEffect(menuPlayback, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) menuPlayback.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            menuPlayback.cancel()
        }
    }
    val moreKey = remember { "playlist-topbar-more:${java.util.UUID.randomUUID()}" }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val pickerOwner = LocalArtistPickerPlaybackOwner.current
    val pickerOwnsSource = pickerOwner != null && pickerOwner == LocalSurfaceOwner.current
    val currentPickerOwnsSource by rememberUpdatedState(pickerOwnsSource)
    val closeSearch: () -> Unit = {
        inputActive.value = false
        onSearchQueryChange("")
        onSearchActiveChange(false)
        focusManager.clearFocus()
        keyboard?.hide()
    }
    BackHandler(enabled = inputActive.value, onBack = closeSearch)
    val wall = LocalGlassBackgroundBackdrop.current ?: LocalCoverBackdrop.current
    val toolbarBackdrop = LocalPlaylistToolbarBackdrop.current.takeIf { showSearch }
    val capsuleBackdrop = toolbarBackdrop ?: wall
    val dark = !LocalGlassDarkInk.current
    val source = LocalSurfaceSource.current
    val shell = rememberSurfaceVisual(recordOnDemand = true)
    val shellForeground = rememberSurfaceVisual(recordOnDemand = true)
    val shellCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val moreCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val sourceToken = remember { Any() }
    val sourceRadius = with(LocalDensity.current) { PageHeaderMetrics.ButtonSurfaceSize.toPx() / 2f }
    val holdForMenu by remember { derivedStateOf {
        moreExpanded || shell.replaced()
    } }
    val searchHeader = LocalPlaylistHeaderCollapse.current
    val waitForList = rememberUpdatedState(LocalPlaylistSearchLift.current)
    val readyForInput by remember(searchHeader) { derivedStateOf {
        val lift = searchHeader?.lift ?: 0f
        // The playlist and the input share the same spring. Other search surfaces retain direct focus.
        !waitForList.value || lift >= .97f
    } }
    val fieldVisible = remember { derivedStateOf { inputActive.value && !holdForMenu } }
    val editable = remember(searchHeader) { derivedStateOf { fieldVisible.value && readyForInput } }
    LaunchedEffect(active, showSearch, holdForMenu, readyForInput) {
        // Focus follows the real field once the menu returns its shared shell.
        if (active && editable.value && !pickerOwnsSource) {
            withFrameNanos { }
            if (editable.value && !currentPickerOwnsSource) focus.requestFocus()
        }
    }
    LaunchedEffect(active, showSearch) {
        if (!active && !pickerOwnsSource) {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    LaunchedEffect(active, motion, holdForMenu) {
        if (holdForMenu) return@LaunchedEffect
        animation.heldProgress?.let { held ->
            val revision = animation.revision
            animation.progress.snapTo(held)
            if (revision != animation.revision) return@LaunchedEffect
            animation.heldProgress = null
        }
        animation.progress.animateTo(if (active) 1f else 0f, motion.capsuleSurface(active),
            initialVelocity = animation.velocity) { animation.velocity = velocity }
    }
    SideEffect {
        shell.foreground = shellForeground
        shellForeground.recordingOwner = shell
        shell.fixedGlassDark = dark
    }
    DisposableEffect(source, shell, moreKey, sourceRadius, showSearch) {
        source.registerAnchorTarget(sourceToken, moreKey) {
            val button = moreCoordinates[0]?.visibleSurfaceAnchor(sourceRadius) ?: return@registerAnchorTarget null
            val whole = shellCoordinates[0]?.visibleSurfaceAnchor(sourceRadius)
            if (whole == null) null else
                whole.copy(visual = shell, visibleBounds = whole.bounds.intersect(button.bounds))
        }
        onDispose { source.unregisterReturnTarget(sourceToken) }
    }
    // The product uses physical left/right controls; geometry, glyphs and hits share that direction.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    ProvideSongChromePlaybackMaterial(source = wall, dark = dark,
        reducedMotion = !motion.spatialMotionEnabled) {
        val header = LocalPlaylistHeaderCollapse.current
        val travelingTitle = LocalPlaylistTravelingTitle.current
        val searchOwnsBar by remember { derivedStateOf {
            // Keep the left lane free until the returning glass has reached its closed size.
            inputActive.value || rawProgress() != 0f
        } }
        val backAllowed by remember(travelingTitle, header) {
            derivedStateOf { !travelingTitle || header == null || header.titleProgress <= 0f }
        }
        val showCollapsedTitle by remember(header) {
            derivedStateOf { !searchOwnsBar && header != null && header.titleProgress >= 1f }
        }
        val surfaceInset = PageHeaderMetrics.ButtonSurfaceInset
        Box(modifier.fillMaxWidth().height(TopBarHeight)
            .padding(horizontal = PageCardMetrics.HorizontalPadding - surfaceInset)
            .then(if (travelingTitle) Modifier.zIndex(1f) else Modifier)) {
            if (travelingTitle && header != null) {
                TravelingPlaylistTitle(header, searchOwnsBar,
                    rightControls = (if (showSearch) PageHeaderMetrics.TouchSize else 0.dp) +
                        (if (overflowActions.isNotEmpty()) PageHeaderMetrics.TouchSize else 0.dp),
                    modifier = Modifier.matchParentSize().padding(horizontal = surfaceInset))
            } else if (showCollapsedTitle && header != null) {
                Box(Modifier.fillMaxSize().padding(horizontal = surfaceInset + (if (showSearch) 96.dp else 56.dp)),
                    contentAlignment = Alignment.Center) {
                    Text(header.title, Modifier.fillMaxWidth().songMetadataMarquee()
                        .testTag("playlist_collapsed_title"), style = playlistCompactTitleStyle(), textAlign = TextAlign.Center,
                        maxLines = 1, overflow = TextOverflow.Clip)
                }
            }
            // The open field takes the whole page lane. The closed buttons stay anchored at the right.
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val density = LocalDensity.current
                val width = with(density) { maxWidth.toPx() }
                val referenceSourceLimit = maxWidth + 1.dp
                val diameter = with(density) { PageHeaderMetrics.TouchSize.toPx() }
                val surfaceInsetPx = with(density) { surfaceInset.toPx() }
                val glyphInsetPx = with(density) {
                    (PageHeaderMetrics.ButtonSurfaceSize - PageHeaderMetrics.IconSize).toPx() / 2f
                }
                val top = with(density) { TopBarHeight.toPx() / 2f } - diameter / 2f
                val closedWidth = (if (showSearch) diameter else 0f) +
                    (if (overflowActions.isNotEmpty()) diameter else 0f)
                val geometry = remember(width, diameter, closedWidth, top) {
                    ReferenceCardMorphGeometry(Rect((width - closedWidth).coerceAtLeast(0f), top, width, top + diameter),
                        Rect(0f, top, width, top + diameter), opensUp = false, attachedRight = true)
                }
                val bounds: () -> Rect = { geometry.elasticSearchSurfaceAt(rawProgress(), density.density) }
                if (backAllowed) {
                    val backLaneEnd = diameter + with(density) { PageHeaderMetrics.ButtonContentGap.toPx() }
                    val backAvailable by remember(geometry, backLaneEnd) { derivedStateOf {
                        !inputActive.value && (rawProgress() == 0f || bounds().left >= backLaneEnd)
                    } }
                    SearchReturningBack(backAvailable, onBack,
                        Modifier.size(PageHeaderMetrics.TouchSize).align(Alignment.CenterStart))
                }
                Box(Modifier.fillMaxWidth().height(TopBarHeight).align(Alignment.CenterEnd)) {
                    // Only the empty optical carrier changes measure. Text keeps native final metrics.
                    Box(Modifier.align(Alignment.CenterEnd).layout { measurable, constraints ->
                        val live = bounds()
                        animation.measuredProgress = rawProgress()
                        val lens = measurable.measure(Constraints.fixed(live.width.roundToInt().coerceAtLeast(1),
                            live.height.roundToInt().coerceIn(1, constraints.maxHeight)))
                        layout(lens.width, lens.height) { lens.place(0, 0) }
                    }) {
                        Box(Modifier.matchParentSize().padding(surfaceInset)) {
                            Box(Modifier.fillMaxSize()
                                .onboardingAnchor("playlist_top_actions", enabled = !inputActive.value)
                                .onGloballyPositioned { shellCoordinates[0] = it }
                                .recordSurfaceVisual(shell)) {
                                // Use the same painted bounds for the visible glass and menu handoff.
                                if (toolbarBackdrop != null) {
                                    CompositionLocalProvider(LocalGlassBackgroundBackdrop provides toolbarBackdrop) {
                                        ProvideSongChromePlaybackMaterial(source = toolbarBackdrop, dark = dark,
                                            reducedMotion = !motion.spatialMotionEnabled) {
                                            TopBarMorphGlass(Modifier.matchParentSize())
                                        }
                                    }
                                } else TopBarMorphGlass(Modifier.matchParentSize())
                                Box(Modifier.matchParentSize().recordSurfaceVisual(shellForeground)) {
                                    NavigationSearchCapsuleGlyphs(rawProgress, showSearch, overflowActions.isNotEmpty(),
                                        glyphInsetPx, Modifier.matchParentSize())
                                }
                            }
                        }
                    }
                    if (showSearch) {
                        val searchClip = remember { Path() }
                        val inputStyle = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = PageHeaderMetrics.ButtonLabelSize,
                            lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                        )
                        Box(Modifier.fillMaxSize().drawWithContent {
                            if (shell.replaced()) return@drawWithContent
                            val live = bounds().deflate(surfaceInsetPx)
                            searchClip.reset()
                            searchClip.addRoundRect(RoundRect(live, CornerRadius(live.height / 2f)))
                            clipPath(searchClip) { this@drawWithContent.drawContent() }
                        }) {
                            val textStart = with(density) { TopBarSearchTextStart.toPx() }
                            val textEnd = with(density) { PageHeaderMetrics.TouchSize.toPx() }
                            Box(Modifier.fillMaxWidth().height(PageHeaderMetrics.TouchSize).align(Alignment.Center).drawWithContent {
                                val left = bounds().left + textStart
                                val right = size.width - textEnd
                                if (left < right) clipRect(left = left, right = right) {
                                    this@drawWithContent.drawContent()
                                }
                            }) {
                                TopBarRetainedInput(fieldVisible, Modifier.fillMaxSize()
                                    .graphicsLayer {
                                        // Keep final text metrics; move its origin with the one search
                                        // glyph, then clip before the fixed close button's lane.
                                        translationX = bounds().left
                                        alpha = navigationSearchCapsuleTextAlpha(progress())
                                    }.padding(start = TopBarSearchTextStart, end = PageHeaderMetrics.TouchSize)) {
                                    BasicTextField(value = searchQuery,
                                        onValueChange = { if (editable.value) onSearchQueryChange(it) },
                                        readOnly = !editable.value, singleLine = true,
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                                        textStyle = inputStyle.copy(
                                            color = songTextColor(MaterialTheme.colorScheme.onSurface)),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                                        modifier = Modifier.fillMaxSize().focusRequester(focus)
                                            .focusProperties { canFocus = editable.value && !currentPickerOwnsSource },
                                        decorationBox = { field ->
                                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                                                if (searchQuery.isBlank()) Text(searchLabel,
                                                    style = inputStyle,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f))
                                                field()
                                            }
                                        })
                                }
                            }
                        }
                        TopBarInput(inputActive = { !inputActive.value },
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end =
                                if (overflowActions.isNotEmpty()) PageHeaderMetrics.TouchSize else 0.dp).height(PageHeaderMetrics.TouchSize)
                                .layout { measurable, constraints ->
                                    val liveWidth = bounds().width - if (overflowActions.isNotEmpty()) diameter else 0f
                                    val child = measurable.measure(Constraints.fixed(
                                        liveWidth.roundToInt().coerceIn(1, constraints.maxWidth.coerceAtLeast(1)), constraints.maxHeight))
                                    layout(child.width, child.height) { child.place(0, 0) }
                                }) {
                            GlassIconButton(onClick = {
                                if (!inputActive.value) {
                                    moreExpanded = false
                                    inputActive.value = true
                                    onSearchActiveChange(true)
                                }
                            }, trackSource = false, modifier = Modifier.fillMaxSize()
                                .semantics { contentDescription = searchLabel }) { }
                        }
                    }
                    if (overflowActions.isNotEmpty()) {
                        Box(Modifier.size(PageHeaderMetrics.TouchSize).align(Alignment.CenterEnd)) {
                            Box(Modifier.align(Alignment.Center).size(PageHeaderMetrics.ButtonSurfaceSize)
                                .onGloballyPositioned { moreCoordinates[0] = it })
                            TopBarInput({ !inputActive.value }, Modifier.fillMaxSize()) {
                                GlassIconButton(onClick = { if (!inputActive.value && !moreExpanded) {
                                    menuPlayback.cancel()
                                    animation.holdPresentation()
                                    moreExpanded = true
                                } },
                                    trackSource = false, modifier = Modifier.fillMaxSize()
                                        // Capture the shared capsule on the menu button's own hit target.
                                        .armSurfaceVisualOnTouch(shell)
                                        .semantics { contentDescription = "更多" }) { }
                            }
                            // This owner remains mounted while search opens and while its menu retires.
                            CompositionLocalProvider(LocalPopupCoverBackdrop provides capsuleBackdrop,
                                LocalCoverBackdrop provides capsuleBackdrop) {
                                LiquidGlassDropdownMenu(expanded = moreExpanded,
                                    onDismissRequest = { moreExpanded = false }, glassColor = menuGlassColor,
                                    returnTargetKey = moreKey, anchorToReturnTarget = true, ownerInline = true,
                                    anchorOpensDown = true, referenceSourceMaxSize = referenceSourceLimit,
                                    liveReferenceAnchor = true, sourceCapsuleMorph = showSearch,
                                    alignToAnchorEnd = true, sourceShadowElevationDp = 0f,
                                    onImmediateSelectionSettled = menuPlayback::menuSettled) {
                                    overflowActions.forEach { action ->
                                        GlassDropdownMenuItem(text = {
                                            Text(action.label, color = if (!action.destructive) Color.Unspecified
                                                else Color(0xFFC94135).copy(alpha = if (action.enabled) 1f else .38f))
                                        }, enabled = action.enabled, executeImmediately = action.executeImmediately, onClick = {
                                            val playback = action.playback
                                            if (playback != null) {
                                                playback.start(menuPlayback.begin {
                                                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                                        playback.openPlayer()
                                                    }
                                                })
                                            } else {
                                                moreExpanded = false
                                                action.onClick()
                                            }
                                        })
                                    }
                                }
                            }
                        }
                    }
                    if (showSearch) {
                        TopBarInput({ fieldVisible.value }, Modifier.size(PageHeaderMetrics.TouchSize).align(Alignment.CenterEnd)) {
                            GlassIconButton(onClick = { if (inputActive.value) closeSearch() }, trackSource = false,
                                modifier = Modifier.fillMaxSize().semantics { contentDescription = "关闭搜索" }) { }
                        }
                    }
                }
            }
        }
    }
}
}

@Composable
private fun SearchReturningBack(visible: Boolean, onBack: () -> Unit, modifier: Modifier) {
    val motion = LocalSongMotion.current
    val reveal by animateFloatAsState(
        if (visible) 1f else 0f,
        if (visible) motion.spatialSpring(dampingRatio = .52f, stiffness = 440f, visibilityThreshold = .0025f)
        else motion.direct(),
        label = "searchBackReturn",
    )
    TopBarInput({ visible }, modifier) {
        GlassIconButton(onClick = onBack, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                alpha = referenceCardSmoothPhase(reveal, .02f, .72f)
                scaleX = .64f + .36f * reveal
                scaleY = scaleX
            }, contentAlignment = Alignment.Center) {
                TopBarMorphGlass(Modifier.matchParentSize().padding(PageHeaderMetrics.ButtonSurfaceInset))
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", Modifier.size(PageHeaderMetrics.IconSize))
            }
        }
    }
}

@Composable
private fun TravelingPlaylistTitle(
    header: PlaylistHeaderCollapseState,
    searchOwnsBar: Boolean,
    rightControls: Dp,
    modifier: Modifier,
) {
    val currentSearchOwnsBar by rememberUpdatedState(searchOwnsBar)
    val hidden by remember(header) {
        derivedStateOf { header.title.isBlank() || (header.titleProgress > 0f && currentSearchOwnsBar) }
    }
    val lifting = LocalPlaylistSearchLift.current
    val faded by remember(header) { derivedStateOf { header.lift >= .46f } }
    val atRest by remember(header) { derivedStateOf { header.lift == 0f } }
    if (faded || (hidden && !lifting && atRest)) return
    val titleStyle = playlistHeroTitleStyle()
    val settled by remember(header) { derivedStateOf { header.titleProgress >= 1f } }
    val motion = LocalSongMotion.current
    val currentMotion by rememberUpdatedState(motion)
    val marquee = !searchOwnsBar && settled && motion.spatialMotionEnabled && LocalDecorativeMotionAllowed.current
    // The list still drives the vertical travel. Keep the horizontal spring in placement
    // via Animatable + snapshotFlow so scrolling never recomposes this Composable per pixel.
    val horizontalSpring = remember(header) { Animatable(header.titleProgress) }
    LaunchedEffect(header, motion.spatialMotionEnabled) {
        snapshotFlow { header.titleProgress }.collectLatest { target ->
            if (currentMotion.spatialMotionEnabled) {
                horizontalSpring.animateTo(target, currentMotion.capsuleSurface(opening = true))
            } else {
                horizontalSpring.snapTo(target)
            }
        }
    }

    Layout(content = {
        Text(header.title.replace('\n', ' ').replace('\r', ' '),
            modifier = (if (searchOwnsBar) Modifier.clearAndSetSemantics { } else Modifier.semantics { heading() }).then(
                if (settled) Modifier.songMetadataMarquee(enabled = marquee).testTag("playlist_collapsed_title") else Modifier,
            ),
            style = titleStyle,
            textAlign = if (settled) TextAlign.Start else TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = if (marquee) TextOverflow.Clip else TextOverflow.Ellipsis)
    }, modifier = modifier.graphicsLayer {
        alpha = if (header.searchLift != null) (1f - header.lift * 2.2f).coerceIn(0f, 1f)
            else if (hidden) 0f else 1f
    }) { measurables, constraints ->
        val position = header.titleProgress
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        // The marquee is measured in its own lane, clear of the trailing glass and hit targets.
        val reservedWidth = if (rightControls > 0.dp) rightControls + TopBarTitleEndGap else 0.dp
        val compactWidth = width - reservedWidth.toPx()
        val labelWidth = (width + (compactWidth - width) * position).roundToInt().coerceAtLeast(1)
        val label = measurables.single().measure(Constraints(maxWidth = labelWidth))
        val startX = (width - label.width) / 2f
        val startY = height + (header.wallRangePx - header.offsetPx).coerceAtLeast(0f)
        val endY = (height - titleStyle.lineHeight.toPx()) / 2f
        val scrollX = startX * (1f - position)
        val rightLimit = maxOf(scrollX, compactWidth - label.width)
        val reboundPx = 3.dp.toPx()
        val y = startY + (endY - startY) * position
        layout(width, height) {
            val x = if (currentMotion.spatialMotionEnabled) {
                (startX * (1f - horizontalSpring.value)).coerceIn(-reboundPx, rightLimit)
            } else scrollX
            val xi = x.roundToInt()
            val yi = y.roundToInt()
            val dx = x - xi
            val dy = y - yi
            if (dx == 0f && dy == 0f) label.place(xi, yi)
            else label.placeWithLayer(xi, yi) {
                translationX = dx
                translationY = dy
            }
        }
    }
}

/** One spatial clock drives the icon handoff; text has its own reveal, never a second timer. */
internal fun navigationSearchCapsuleTextAlpha(progress: Float): Float =
    referenceCardSmoothPhase(progress, .18f, .68f)

@Composable
internal fun NavigationSearchCapsuleGlyphs(
    progress: () -> Float,
    showSearch: Boolean,
    showMore: Boolean,
    glyphInsetPx: Float,
    modifier: Modifier,
) {
    Box(modifier) {
        // It is the same search glyph throughout the expansion, at native size and opacity.
        if (showSearch) Icon(Icons.Filled.Search, null,
            Modifier.size(PageHeaderMetrics.IconSize).align(Alignment.CenterStart).graphicsLayer {
                translationX = glyphInsetPx
            })
        PlaylistTopBarTrailingGlyph(progress, showSearch, showMore,
            Modifier.size(PageHeaderMetrics.IconSize).align(Alignment.CenterEnd).graphicsLayer {
                translationX = -glyphInsetPx
            })
    }
}

@Composable
internal fun TopBarMorphGlass(modifier: Modifier) {
    val material = rememberSongChromeNavigationMaterial()
    Box(modifier.then(if (Build.VERSION.SDK_INT >= 31 && material != null)
        Modifier.songChromePlaybackMaterial(TopBarCapsule)
        else Modifier.clearLiquidGlass(TopBarCapsule, role = com.songguomusic.app.ui.glass.GlassRenderRole.CONTROL))
        .clip(TopBarCapsule))
}

/** Native hit/semantics nodes are not placed when their logical owner has changed. */
@Composable
private fun TopBarInput(inputActive: () -> Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val current by rememberUpdatedState(inputActive)
    Layout(content = content, modifier = modifier) { children, constraints ->
        val child = children.single().measure(constraints)
        layout(child.width, child.height) { if (current()) child.place(0, 0) }
    }
}

/** A retiring field is measured but unplaced; this pointer-free parent paints its last sharp record once. */
@Composable
private fun TopBarRetainedInput(active: State<Boolean>, modifier: Modifier, content: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer()
    Layout(modifier = modifier.drawWithContent {
        drawContent()
        if (!layer.isReleased && layer.size.width > 0 && layer.size.height > 0) drawLayer(layer)
    }, content = {
        Box(Modifier.drawWithContent { layer.record { this@drawWithContent.drawContent() } }) { content() }
    }) { children, constraints ->
        val child = children.single().measure(constraints)
        layout(child.width, child.height) { if (active.value) child.place(0, 0) }
    }
}

