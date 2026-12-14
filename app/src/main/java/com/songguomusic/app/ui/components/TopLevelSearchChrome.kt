package com.songguomusic.app.ui.components

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.updateTransition
import com.songguomusic.app.ui.motion.rootPagerAwareClickable as clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import com.songguomusic.app.ui.theme.songTextColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import com.songguomusic.app.ui.motion.armSurfaceVisualOnTouch
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalPagerTapRecovery
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.recordSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.ui.motion.trackSurfaceSource
import com.songguomusic.app.ui.glass.GlassComponent
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.components.chrome.songChromePlaybackMaterial
import com.songguomusic.app.ui.screens.search.HomeSearchEvent
import com.songguomusic.app.ui.screens.search.HomeSearchSurface
import com.songguomusic.app.ui.screens.search.SearchDetailReturn
import com.songguomusic.app.ui.screens.search.SearchGlassOverlay
import com.songguomusic.app.ui.screens.search.SearchOverlayReopenController
import com.songguomusic.app.ui.screens.search.SearchViewModel
import com.songguomusic.app.ui.screens.search.deriveSearchCardPalette
import com.songguomusic.app.ui.screens.search.reduceHomeSearchSurface
import com.songguomusic.app.ui.screens.search.searchPlaceholder

/** A settings cover blocks input without making the still-visible page look disabled. */
internal val LocalKeepCoveredChromeAppearance = staticCompositionLocalOf { false }

/** Fixed browsing chrome. Its body backdrop must be captured by a sibling, never this layer. */
@Composable
internal fun TopLevelSearchChrome(
    searchViewModel: SearchViewModel,
    playbackGlassColor: Color,
    isPageActive: Boolean,
    leftGlyph: SoftLiquidGlyph = SoftLiquidGlyph.USER,
    leftLabel: String = "切换音源并登录",
    onLeftClick: () -> Unit = {},
    rightGlyph: SoftLiquidGlyph = SoftLiquidGlyph.SETTINGS,
    rightLabel: String = "设置",
    onRightClick: () -> Unit = {},
    onOpenPlayer: () -> Unit,
    onSearchVisibilityChanged: (Boolean) -> Unit,
    testTagPrefix: String,
    leftEnabled: Boolean = true,
    leftActive: Boolean = false,
    leftModifier: Modifier = Modifier,
    rightModifier: Modifier = Modifier,
    navigationCollapsed: Boolean = false,
    showNavigationButtons: Boolean = false,
    chromeModifier: Modifier = Modifier,
    retainSearchForeground: Boolean = false,
) {
    val sourceScope by searchViewModel.sourceScope.collectAsStateWithLifecycle()
    var searchSurface by rememberSaveable { mutableStateOf(HomeSearchSurface.NONE) }
    var searchReturningToBrowse by remember { mutableStateOf(false) }
    var searchReopenRequest by remember { mutableIntStateOf(0) }
    var restoredSearch by remember { mutableStateOf<SearchDetailReturn?>(null) }
    val searchReopenController = remember { SearchOverlayReopenController() }
    val sourceOwner = LocalSurfaceOwner.current
    val searchSourceKey = remember(sourceOwner, testTagPrefix) { "search-field:$sourceOwner:$testTagPrefix" }
    val searchSourceVisual = rememberSurfaceVisual(recordOnDemand = true)
    val searchSourceForeground = rememberSurfaceVisual(recordOnDemand = true)
    val sourceDark = !LocalGlassDarkInk.current
    SideEffect {
        searchSourceVisual.foreground = searchSourceForeground
        searchSourceForeground.recordingOwner = searchSourceVisual
        searchSourceVisual.fixedGlassDark = sourceDark
    }
    val searchPaintVisible = (isPageActive || searchReturningToBrowse) && searchSurface == HomeSearchSurface.SEARCH
    val searchOwnsInput = searchPaintVisible && !searchReturningToBrowse
    val navigationHidden = searchOwnsInput || navigationCollapsed
    val currentVisibilityChanged by rememberUpdatedState(onSearchVisibilityChanged)
    val currentPagerContext by rememberUpdatedState(LocalPagerTapRecovery.current)
    val reopenSearchOnDown by rememberUpdatedState<() -> Boolean> {
        if (!isPageActive || searchSurface != HomeSearchSurface.SEARCH ||
            !searchReopenController.isReturning() || currentPagerContext?.allowed?.invoke() == false) false
        else if (!searchReopenController.reopen()) false
        else {
            searchReturningToBrowse = false
            searchReopenRequest++
            currentVisibilityChanged(true)
            true
        }
    }
    val motion = LocalSongMotion.current
    var searchContact by remember { mutableStateOf(false) }
    val pressing = searchContact && isPageActive && !searchPaintVisible && motion.spatialMotionEnabled
    val searchPressure = animateFloatAsState(
        targetValue = if (pressing) 1f else 0f,
        animationSpec = motion.spatialSpring(
            dampingRatio = if (pressing) .90f else .74f,
            stiffness = if (pressing) 1150f else 580f,
            visibilityThreshold = .005f,
        ),
        label = "SearchLensPress",
    )
    val navigationTransition = updateTransition(
        targetState = navigationHidden,
        label = "${testTagPrefix}SearchNavigation",
    )
    val sideVisibility by navigationTransition.animateFloat(
        transitionSpec = { motion.surface() },
        label = "${testTagPrefix}SearchNavigationVisibility",
    ) { hidden -> if (hidden) 0f else 1f }
    val searchFieldExpanded = !showNavigationButtons || (navigationTransition.currentState &&
        navigationTransition.targetState && !navigationTransition.isRunning)
    // The input overlay and the persistent lens use the exact same horizontal geometry.
    val sideInset = if (showNavigationButtons) 52.dp * sideVisibility.coerceIn(0f, 1f) else 0.dp
    val searchShape = RoundedCornerShape(percent = 50)
    val secondaryInk = playbackGlassForegroundColor(ClearGlassSecondaryInk)
    LaunchedEffect(searchOwnsInput) {
        currentVisibilityChanged(isPageActive && searchSurface == HomeSearchSurface.SEARCH && !searchReturningToBrowse)
    }
    LaunchedEffect(isPageActive, searchSourceKey) {
        if (isPageActive) {
            searchViewModel.takeCatalogReturn(searchSourceKey)?.let { origin ->
                restoredSearch = origin
                searchSurface = HomeSearchSurface.SEARCH
                searchReturningToBrowse = false
                searchReopenRequest = 0
                currentVisibilityChanged(true)
            }
        } else if (!searchReturningToBrowse) {
            searchSurface = HomeSearchSurface.NONE
            searchReturningToBrowse = false
            searchReopenRequest = 0
            currentVisibilityChanged(false)
        }
    }
    DisposableEffect(Unit) {
        onDispose { currentVisibilityChanged(false) }
    }

    CompositionLocalProvider(
        LocalPopupCoverBackdrop provides LocalCoverBackdrop.current,
        LocalGlassBackgroundBackdrop provides LocalCoverBackdrop.current,
        LocalGlassComponent provides GlassComponent.MINI_PLAYER,
        LocalPlaybackGlassOptics provides true,
    ) {
    ProvideSongChromePlaybackMaterial(source = LocalCoverBackdrop.current,
        dark = !LocalGlassDarkInk.current, reducedMotion = !motion.animationsEnabled) {
    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = chromeModifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = PageCardMetrics.HorizontalPadding)
                .padding(top = 8.dp)
                .height(PageHeaderMetrics.TouchSize)
                .testTag("${testTagPrefix}_topbar"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showNavigationButtons) TopLevelNavigationSlot(
                glyph = leftGlyph,
                label = leftLabel,
                visibility = sideVisibility,
                enabled = leftEnabled && isPageActive && !navigationHidden,
                hidden = navigationHidden,
                onClick = onLeftClick,
                alignEnd = false,
                modifier = Modifier.testTag(if (leftGlyph == SoftLiquidGlyph.USER) "topbar_user_center" else "topbar_home"),
                visualModifier = leftModifier,
                active = leftActive,
            )
            Box(
                modifier = Modifier.weight(1f).height(PageHeaderMetrics.TouchSize)
                    .testTag("${testTagPrefix}_search_lens"),
            ) {
                Box(
                    Modifier.matchParentSize()
                        .armSurfaceVisualOnTouch(searchSourceVisual)
                        // A ripple on the touch slot outlives the source and paints through the card.
                        .clickable(interactionSource = remember { MutableInteractionSource() },
                            indication = null, enabled = isPageActive, role = Role.Button, onClickLabel = "在线搜索") {
                            val reopening = searchSurface == HomeSearchSurface.SEARCH && searchReopenController.isReturning()
                            if (searchSurface == HomeSearchSurface.SEARCH && !reopening) return@clickable
                            // Cancel the old exit completion in this input callback, before
                            // its final animation frame can remove the same retiring instance.
                            if (!reopening || searchReopenController.reopen()) {
                                if (!reopening) {
                                    restoredSearch = null
                                    searchViewModel.beginNewSearch()
                                }
                                searchSurface = reduceHomeSearchSurface(searchSurface, HomeSearchEvent.SEARCH_FIELD_TAPPED)
                                searchReturningToBrowse = false
                                if (reopening) searchReopenRequest++
                                currentVisibilityChanged(true)
                            }
                        }.testTag("topbar_search_entry")
                        // Inner Main-pass handler sees the legal DOWN before clickable.
                        // Only a retiring search re-grabs here; fresh opens keep normal UP semantics.
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Main)
                                if (!reopenSearchOnDown()) {
                                    // Observe immediately, without consuming a potential pager drag.
                                    searchContact = true
                                    try {
                                        waitForUpOrCancellation()
                                    } finally {
                                        searchContact = false
                                    }
                                    return@awaitEachGesture
                                }
                                down.consume()
                                do {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    event.changes.forEach { it.consume() }
                                } while (event.changes.any { it.pressed })
                            }
                        }
                        .then(if (searchOwnsInput) Modifier.clearAndSetSemantics { } else Modifier)
                ) {
                    Box(Modifier.fillMaxWidth().height(PageHeaderMetrics.ButtonSurfaceSize)
                        .align(Alignment.Center)
                        .surfaceControlSource(searchSourceVisual, listOf(searchSourceKey),
                            cornerRadius = PageHeaderMetrics.ButtonSurfaceSize / 2)) {
                        if (android.os.Build.VERSION.SDK_INT >= 31)
                            Box(Modifier.matchParentSize().songChromePlaybackMaterial(searchShape))
                        else SettingsReferenceGlassBackground(searchShape, Modifier.matchParentSize(),
                            playbackGlassColor, cornerRadiusDp = PageHeaderMetrics.ButtonSurfaceSize.value / 2f)
                        // Keep the search foreground available to the handoff without re-recording it when the shell updates.
                        val foregroundLayer = if (retainSearchForeground && android.os.Build.VERSION.SDK_INT >= 31)
                            Modifier.graphicsLayer() else Modifier
                        Row(Modifier.fillMaxSize().then(foregroundLayer)
                            .recordSurfaceVisual(searchSourceForeground)
                            // Keep the measured glass anchor fixed. The recorded foreground carries
                            // the release spring through the first frames of the expanding shell.
                            .graphicsLayer {
                                val pressure = searchPressure.value
                                scaleX = 1f - .014f * pressure
                                scaleY = scaleX
                                translationY = .75.dp.toPx() * pressure
                            }.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Search, null, tint = secondaryInk, modifier = Modifier.size(PageHeaderMetrics.IconSize))
                            Spacer(Modifier.width(PageHeaderMetrics.ButtonContentGap))
                            Text(
                                text = searchPlaceholder(sourceScope.source, sourceScope.pluginName),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = PageHeaderMetrics.ButtonLabelSize,
                                    lineHeight = PageHeaderMetrics.ButtonLabelLineHeight,
                                ).withAutoGlassReadability(songTextColor(secondaryInk)),
                                color = secondaryInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (showNavigationButtons) TopLevelNavigationSlot(
                glyph = rightGlyph,
                label = rightLabel,
                visibility = sideVisibility,
                enabled = isPageActive && !navigationHidden,
                hidden = navigationHidden,
                onClick = onRightClick,
                alignEnd = true,
                modifier = Modifier.testTag(if (rightGlyph == SoftLiquidGlyph.LIBRARY) "topbar_library" else "topbar_settings"),
                visualModifier = rightModifier,
            )
        }
        if (searchPaintVisible) {
            CompositionLocalProvider(LocalGlassBackgroundBackdrop provides LocalCoverBackdrop.current,
                LocalPagerTapRecovery provides null) {
                SearchGlassOverlay(
                    glassColor = deriveSearchCardPalette(playbackGlassColor).glassColor,
                    onDismiss = {
                        searchSurface = HomeSearchSurface.NONE
                        searchReturningToBrowse = false
                        searchReopenRequest = 0
                        currentVisibilityChanged(false)
                    },
                    onOpenPlayer = onOpenPlayer,
                    onOpenPublicPlaylist = com.songguomusic.app.ui.screens.catalog.rememberSourceCatalogNavigation().openPublicPlaylist,
                    viewModel = searchViewModel,
                    searchFieldSideInset = sideInset,
                    searchFieldStartInset = sideInset,
                    searchFieldEndInset = sideInset,
                    searchFieldHeight = PageHeaderMetrics.TouchSize,
                    searchFieldShape = searchShape,
                    searchFieldExpanded = searchFieldExpanded,
                    compactSourceSelector = true,
                    returningToBrowse = searchReturningToBrowse,
                    onReturnToBrowsing = {
                        searchReturningToBrowse = true
                        currentVisibilityChanged(false)
                    },
                    reopenRequest = searchReopenRequest,
                    reopenController = searchReopenController,
                    sourceKey = searchSourceKey,
                    restoredSearch = restoredSearch,
                )
            }
        }
    }
    }
    }
}

@Composable
private fun TopLevelNavigationSlot(
    glyph: SoftLiquidGlyph,
    label: String,
    visibility: Float,
    enabled: Boolean,
    hidden: Boolean,
    onClick: () -> Unit,
    alignEnd: Boolean,
    modifier: Modifier,
    visualModifier: Modifier = Modifier,
    active: Boolean = false,
) {
    val visible = visibility.coerceIn(0f, 1f)
    val selection by animateFloatAsState(if (active) 1f else 0f,
        LocalSongMotion.current.fade(), label = "topbarNavigationSelection")
    val settingsReference = glyph == SoftLiquidGlyph.SETTINGS && alignEnd
    val accountReference = glyph == SoftLiquidGlyph.USER && !alignEnd
    val referenceButton = settingsReference || accountReference
    val source = LocalSurfaceSource.current
    val referenceLight = if (accountReference) source.accountLiquidLight else source.settingsLiquidLight
    val referenceInteraction = remember { MutableInteractionSource() }
    val lightScope = rememberCoroutineScope()
    val lightMotion = LocalSongMotion.current
    val rimLight = remember { SettingsLiquidRimLight() }
    SideEffect { if (referenceButton) referenceLight.updatePolicy(lightMotion) }
    DisposableEffect(referenceButton, referenceLight) {
        onDispose { if (referenceButton) referenceLight.clearContact() }
    }
    LaunchedEffect(referenceButton, referenceInteraction, referenceLight, lightMotion) {
        if (!referenceButton) return@LaunchedEffect
        val contacts = mutableSetOf<PressInteraction.Press>()
        referenceInteraction.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> {
                    val wasEmpty = contacts.isEmpty()
                    contacts.add(event)
                    if (wasEmpty) referenceLight.press(lightScope, lightMotion)
                }
                is PressInteraction.Release -> {
                    contacts.remove(event.press)
                    if (contacts.isEmpty()) referenceLight.release(lightScope, lightMotion)
                }
                is PressInteraction.Cancel -> {
                    contacts.remove(event.press)
                    if (contacts.isEmpty()) referenceLight.cancel(lightScope, lightMotion)
                }
            }
        }
    }
    val keepCoveredAppearance = LocalKeepCoveredChromeAppearance.current
    val iconInk = if (referenceButton) SettingsReferenceGlassInk else playbackGlassForegroundColor(SoftLiquidPearlWhite)
    val buttonIndication = rememberGlassIconIndication()
    Box(
        modifier = Modifier.width(52.dp * visible).height(PageHeaderMetrics.TouchSize).zIndex(1f)
            .then(when {
                // Disabled hidden buttons must not intercept the expanded search lens.
                hidden && visible < 1f -> Modifier.clipToBounds()
                // Preserve the painted reveal while the returning real 48dp target is live.
                visible < 1f -> Modifier.drawWithContent { clipRect { this@drawWithContent.drawContent() } }
                else -> Modifier
            }),
        contentAlignment = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = modifier.semantics { selected = active }
                .wrapContentSize(
                    align = if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
                    unbounded = true,
                )
                .requiredSize(PageHeaderMetrics.TouchSize)
                .then(if (referenceButton) Modifier.pointerInput(referenceLight, lightMotion, enabled) {
                    if (!enabled) return@pointerInput
                    try {
                        awaitPointerEventScope {
                            var tracked: PointerId? = null
                            while (true) {
                                // Observe raw contact without consuming it or replacing clickable's
                                // eligibility, cancellation, accessibility or 48dp hit geometry.
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val down = event.changes.firstOrNull { it.changedToDownIgnoreConsumed() }
                                if (tracked == null && down != null) {
                                    tracked = down.id
                                    referenceLight.pointerDown(lightScope, lightMotion, Offset(
                                        down.position.x / size.width.coerceAtLeast(1) * 2f - 1f,
                                        down.position.y / size.height.coerceAtLeast(1) * 2f - 1f,
                                    ))
                                }
                                event.changes.firstOrNull { it.id == tracked }?.let { change ->
                                    referenceLight.moveContact(Offset(
                                        change.position.x / size.width.coerceAtLeast(1) * 2f - 1f,
                                        change.position.y / size.height.coerceAtLeast(1) * 2f - 1f,
                                    ))
                                    if (change.changedToUpIgnoreConsumed()) {
                                        referenceLight.pointerUp(lightScope, lightMotion)
                                        tracked = null
                                    }
                                }
                            }
                        }
                    } finally {
                        referenceLight.cancel(lightScope, lightMotion)
                    }
                } else Modifier)
                .then(if (hidden) Modifier.clearAndSetSemantics {} else Modifier)
                .trackSurfaceSource(captureBounds = true)
                .clickable(
                    interactionSource = referenceInteraction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                ) {
                    if (referenceButton) referenceLight.commit(lightScope, lightMotion)
                    onClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            // The visible circle and search glass share the same contour height.
            // Entry and return anchors continue to measure this actual painted surface.
            Box(
                modifier = Modifier.graphicsLayer {
                    // Keep the old requiredSize centering in the pixels only. The actual
                    // button stays at its fixed edge and retains the full 48dp hit area.
                    val clippedWidth = (PageHeaderMetrics.TouchSize.roundToPx() - (52.dp * visible).roundToPx()).coerceAtLeast(0)
                    translationX = if (alignEnd) {
                        (clippedWidth - clippedWidth / 2).toFloat()
                    } else -(clippedWidth / 2).toFloat()
                    alpha = visible
                    scaleX = .72f + .28f * visible
                    scaleY = scaleX
                }.indication(referenceInteraction, buttonIndication)
                    .clip(CircleShape)
                    .then(visualModifier).requiredSize(PageHeaderMetrics.ButtonSurfaceSize)
                    .then(if (referenceButton) Modifier.graphicsLayer {
                        // Draw-only compression preserves the measured source and hit area.
                        // A central touch still visibly squashes; off-centre touch adds a
                        // bounded lean, and the opening lends the same lens a short pull.
                        val pressure = referenceLight.pressure
                        val touch = referenceLight.touch
                        val flow = referenceLight.surfaceFlow
                        scaleX = 1f + .07f * pressure - .025f * flow
                        scaleY = 1f - .16f * pressure + .055f * flow
                        translationX = touch.x * 1.4.dp.toPx() * pressure
                        translationY = touch.y * 1.4.dp.toPx() * pressure + 1.4.dp.toPx() * flow
                        rotationZ = touch.x * 2.5f * pressure
                    } else Modifier)
                    .then(if (referenceButton) Modifier.drawWithContent {
                        drawContent()
                        val phase = referenceLight.phase
                        val travel = ((phase - .18f) / .30f).coerceIn(0f, 1f)
                        val handoff = 1f - travel * travel * (3f - 2f * travel)
                        val radius = CornerRadius(size.minDimension / 2f)
                        val outline = Outline.Rounded(RoundRect(0f, 0f, size.width, size.height,
                            radius, radius, radius, radius))
                        rimLight.draw(this, outline, phase, referenceLight.energy * handoff)
                    } else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (referenceButton) {
                    SettingsReferenceGlassBackground(CircleShape, Modifier.matchParentSize(), compact = true)
                } else {
                    // Other navigation retains its original carrier and selected-state accent.
                    CompositionLocalProvider(
                        LocalGlassComponent provides GlassComponent.OTHER,
                        LocalPlaybackGlassOptics provides false,
                        LocalGlassDarkInk provides false,
                    ) {
                        Box(Modifier.matchParentSize().drawWithContent {
                            drawContent()
                            if (selection > 0f) {
                                drawCircle(Color.White.copy(alpha = .18f * selection))
                                val rim = 1.dp.toPx()
                                drawCircle(Color.White.copy(alpha = .38f * selection),
                                    radius = (size.minDimension - rim) / 2f, style = Stroke(rim))
                            }
                        }.clearLiquidGlass(CircleShape))
                    }
                }
                SoftLiquidIcon(
                    glyph = glyph,
                    contentDescription = label,
                    tint = iconInk.copy(alpha = if (!enabled && !hidden && !keepCoveredAppearance) .55f else 1f),
                    modifier = Modifier.size(PageHeaderMetrics.IconSize),
                )
            }
        }
    }
}
