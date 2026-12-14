package com.songguomusic.app.ui.screens.home

import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.miniPlayerBottomPaddingTargetDp
import com.songguomusic.app.ui.components.chrome.ProvideSongChromePlaybackMaterial
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSongPlayerListScope
import com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin
import com.songguomusic.app.util.loadArtworkStageTint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class DailyCdSwitchPhase(val description: String) {
    RETURNING("收回"), EXPANDING("恢复高排"), MOVING("移动"),
    COMPACTING("准备抽出"), IDLE("停稳"),
}

/** Only the selected real artwork produces the backdrop sampled by the sibling controls. */
@Composable
internal fun DailyCoverShelfScene(song: Song, playerListScope: String, fallbackColor: Color, content: @Composable () -> Unit) {
    val motion = LocalSongMotion.current
    val tint = animateColorAsState(
        rememberArtworkGlassColor(song.albumArtUri, song.albumId), motion.color(), label = "dailyShelfTint",
    )
    val diffuse = rememberArtworkDiffusion(song.albumArtUri)
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { CoverBackdrop(layer).also { it.backgroundOnly = true } }
    val floor = remember(fallbackColor) { lerp(Color.Black, fallbackColor, .28f) }
    val baseScheme = MaterialTheme.colorScheme
    val scheme = remember(baseScheme, floor) {
        baseScheme.copy(
            background = floor, surface = floor,
            onBackground = Color.White, onSurface = Color.White,
            onSurfaceVariant = Color.White.copy(alpha = .78f),
        )
    }
    com.songguomusic.app.ui.components.GlassMaterialTheme(colorScheme = scheme) {
        Box(Modifier.fillMaxSize().clipToBounds()) {
            CompositionLocalProvider(LocalGlassBackgroundBackdrop provides null, LocalCoverBackdrop provides null) {
                Box(Modifier.fillMaxSize().captureGlassBackdrop(backdrop).drawWithCache {
                    val glowCenter = androidx.compose.ui.geometry.Offset(size.width * .5f, size.height * .32f)
                    val glowRadius = maxOf(size.width, size.height) * .72f
                    var cachedTint = Color.Unspecified
                    var cachedGlow: Brush? = null
                    onDrawBehind {
                        val currentTint = tint.value
                        drawRect(currentTint)
                        val glow = cachedGlow?.takeIf { cachedTint == currentTint }
                            ?: Brush.radialGradient(
                                colors = listOf(lerp(currentTint, Color.White, .18f).copy(alpha = .45f), Color.Transparent),
                                center = glowCenter,
                                radius = glowRadius,
                            ).also {
                                cachedTint = currentTint
                                cachedGlow = it
                            }
                        drawRect(glow)
                    }
                }) {
                    Crossfade(diffuse, animationSpec = motion.color(), label = "dailyShelfArtworkAtmosphere") { bitmap ->
                        if (bitmap != null) Image(
                            bitmap.asImageBitmap(), null,
                            Modifier.fillMaxSize().graphicsLayer { alpha = .78f },
                            contentScale = ContentScale.Crop,
                        )
                    }
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                        Color.Black.copy(alpha = .36f), Color.Black.copy(alpha = .16f),
                        Color.Black.copy(alpha = .54f),
                    ))))
                }
            }
            CompositionLocalProvider(
                LocalGlassBackgroundBackdrop provides backdrop,
                LocalCoverBackdrop provides backdrop,
                LocalPopupCoverBackdrop provides backdrop,
                LocalGlassDarkInk provides false,
                LocalSongPlayerListScope provides playerListScope,
            ) {
                ProvideSongChromePlaybackMaterial(
                    source = backdrop,
                    dark = true,
                    reducedMotion = !motion.animationsEnabled,
                    content = content,
                )
            }
        }
    }
}

/** Browsing owns only this route's fractional cover position. Playback is an explicit action. */
@Composable
internal fun DailyCoverShelf(
    songs: List<Song>,
    badgeSongs: List<Song>,
    rendererOwnerKey: String,
    positionState: MutableFloatState,
    openedSongKey: String?,
    inspectedSongKey: String?,
    onInspect: (String?) -> Unit,
    busy: Boolean,
    playBusy: Boolean,
    favoritePendingKeys: Set<String>,
    canStartPlayback: () -> Boolean,
    favoriteFor: (Song) -> Boolean?,
    onPlay: (Int) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onShowList: () -> Unit,
    onPlayNext: (Song) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
    moreExpanded: Boolean,
    onMoreExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    swipeProgress: () -> Float = { 0f },
) {
    if (songs.isEmpty()) return
    val position = positionState.floatValue
    val selected = clampDailyCoverShelfPosition(position, songs.size).roundToInt()
    val song = songs[selected]
    val viewing = song.stableKey == inspectedSongKey
    val latestInspected by rememberUpdatedState(inspectedSongKey)
    val playSelected = rememberPlayerLaunchWithoutSongOrigin { onPlay(selected) }
    val motion = LocalSongMotion.current
    val context = LocalContext.current
    val haptics by rememberUpdatedState(LocalHapticFeedback.current)
    val scope = rememberCoroutineScope()
    val latestCount by rememberUpdatedState(songs.size)
    var settling by remember { mutableStateOf<Job?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var directBrowse by remember(rendererOwnerKey) { mutableStateOf(false) }
    var galleryFeedbackIndex by remember(rendererOwnerKey) { mutableIntStateOf(selected) }
    var galleryLastTickAt by remember(rendererOwnerKey) { mutableLongStateOf(0L) }
    var touchArtworkColor by remember(song.albumArtUri) { mutableStateOf<Color?>(null) }
    LaunchedEffect(context, song.albumArtUri) {
        touchArtworkColor = try {
            loadArtworkStageTint(context, song.albumArtUri)?.let { Color(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    val touchColor by animateColorAsState(
        touchArtworkColor?.let { lerp(it, Color.White, .22f) } ?: Color.White,
        animationSpec = motion.optical(120), label = "dailyCdTouchColor",
    )
    val touchActive = dragging
    val touchIntensity by animateFloatAsState(if (touchActive) 1f else 0f,
        animationSpec = motion.response(if (touchActive) 80 else 160), label = "dailyCdTouchLight")
    fun galleryTick() {
        val now = SystemClock.uptimeMillis()
        if (latestCount > 1 && now - galleryLastTickAt >= 55L) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            galleryLastTickAt = now
        }
    }
    var scenePosition by remember(rendererOwnerKey) { mutableFloatStateOf(position) }
    var sceneVelocity by remember(rendererOwnerKey) { mutableFloatStateOf(0f) }
    var switchPhase by remember(rendererOwnerKey) { mutableStateOf(DailyCdSwitchPhase.IDLE) }
    var rackCompactTarget by remember(rendererOwnerKey) { mutableFloatStateOf(if (viewing) 1f else 0f) }
    val rackCompact by animateFloatAsState(
        rackCompactTarget,
        animationSpec = motion.spatialSpring(stiffness = 2000f, visibilityThreshold = .001f),
        label = "dailyCdRackCompact",
    )
    val latestRackCompact by rememberUpdatedState(rackCompact)
    val inputMoving = dragging || settling?.isActive == true
    val sceneAligned = abs(scenePosition - position) <= .001f
    val canExtract = !inputMoving && sceneAligned &&
        (switchPhase == DailyCdSwitchPhase.COMPACTING || switchPhase == DailyCdSwitchPhase.IDLE) &&
        rackCompactTarget == 1f && rackCompact >= .85f
    fun focus(index: Int, velocity: Float = 0f, followInput: Boolean = false) {
        directBrowse = followInput
        val target = index.coerceIn(0, (latestCount - 1).coerceAtLeast(0)).toFloat()
        if (abs(positionState.floatValue - target) < .001f && settling?.isActive != true) return
        settling?.cancel()
        settling = scope.launch {
            try {
                animate(positionState.floatValue, target, initialVelocity = velocity,
                    animationSpec = motion.spatialSpring(stiffness = 340f, visibilityThreshold = .001f)) { value, _ ->
                    positionState.floatValue = clampDailyCoverShelfPosition(value, latestCount)
                }
            } finally {
                if (settling == currentCoroutineContext().job) settling = null
            }
        }
    }
    fun inspect(index: Int, velocity: Float = 0f) {
        val target = index.coerceIn(songs.indices)
        onInspect(songs[target].stableKey)
        focus(target, velocity)
    }
    // A changed account/list cancels its old landing. Returning from the list finishes the
    // saved fractional pose instead of leaving a half-turned cover permanently at rest.
    LaunchedEffect(songs, motion) {
        settling?.cancelAndJoin()
        val target = restoredDailyShelfPosition(songs, positionState.floatValue, latestInspected).roundToInt()
        if (!dragging && abs(positionState.floatValue - target) > .001f) focus(target)
    }
    val extractions = songs.associate { item ->
        key(item.stableKey) {
            val extracting = inspectedSongKey == item.stableKey && song.stableKey == item.stableKey && canExtract
            val extractionDuration = if (extracting) 320 else 260
            val extraction by animateFloatAsState(
                if (extracting) 1f else 0f,
                animationSpec = motion.response(durationMillis = extractionDuration,
                    responseSeconds = extractionDuration / 1000f),
                label = "dailyCdRackExtraction",
            )
            item.stableKey to extraction
        }
    }
    val latestExtractions by rememberUpdatedState(extractions)
    LaunchedEffect(position, inputMoving, directBrowse, inspectedSongKey, rendererOwnerKey, songs, motion) {
        val restingRackTarget = if (viewing) 1f else 0f
        if (!inputMoving && sceneAligned && switchPhase == DailyCdSwitchPhase.IDLE &&
            rackCompactTarget == restingRackTarget && rackCompact == restingRackTarget) return@LaunchedEffect
        // Retargeting cancels this coroutine without unlocking the returning CD.
        // Even A -> B -> A completes the return before any fresh extraction begins.
        switchPhase = DailyCdSwitchPhase.RETURNING
        snapshotFlow { latestExtractions.values.all { it <= .001f } }.first { it }
        // Keep the outgoing face clear until it is fully returned, then restore the
        // complete tall row before allowing any horizontal shelf movement.
        switchPhase = DailyCdSwitchPhase.EXPANDING
        rackCompactTarget = 0f
        snapshotFlow { latestRackCompact == 0f }.first { it }
        switchPhase = DailyCdSwitchPhase.MOVING
        if (inputMoving && directBrowse && !viewing) {
            // Dragging and its landing spring already supply continuous positions.
            // A second spring restarted by every input would lag behind that clock.
            scenePosition = clampDailyCoverShelfPosition(position, latestCount)
            sceneVelocity = 0f
            return@LaunchedEffect
        }
        animate(scenePosition, clampDailyCoverShelfPosition(position, latestCount),
            initialVelocity = sceneVelocity,
            animationSpec = motion.spatialSpring(stiffness = 340f, visibilityThreshold = .001f)) { value, velocity ->
            scenePosition = clampDailyCoverShelfPosition(value, latestCount)
            sceneVelocity = velocity
        }
        sceneVelocity = 0f
        if (!inputMoving) {
            switchPhase = DailyCdSwitchPhase.COMPACTING
            rackCompactTarget = restingRackTarget
            snapshotFlow { latestRackCompact == restingRackTarget }.first { it }
            switchPhase = DailyCdSwitchPhase.IDLE
        }
    }
    val renderedPosition = if (inputMoving && directBrowse && !viewing && switchPhase == DailyCdSwitchPhase.MOVING &&
        rackCompact == 0f && extractions.values.all { it <= .001f }) position else scenePosition
    val extraction = extractions[song.stableKey] ?: 0f
    val opening by animateFloatAsState(
        if (openedSongKey == song.stableKey && extraction >= .999f && canExtract) 1f else 0f,
        animationSpec = motion.spatialSpring(stiffness = 160f, visibilityThreshold = .001f),
        label = "dailyCdCaseOpening",
    )
    val hintBottomClearance = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
        miniPlayerChromeGeometry(true, 0f).heightDp.dp + miniPlayerBottomPaddingTargetDp().dp + 6.dp
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(bottom = hintBottomClearance + DailyShelfListHintHeight)
            .testTag("daily_cd_switch_state").semantics {
            stateDescription = switchPhase.description
        }) {
            Column(Modifier.weight(1f).fillMaxWidth().testTag("daily_cd_case_state").semantics {
                stateDescription = when {
                    opening >= .999f -> "CD盒已开启68度"
                    opening <= .001f -> "CD盒已合上"
                    else -> "CD盒正在开合"
                }
                progressBarRangeInfo = ProgressBarRangeInfo(opening, 0f..1f)
            }) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()
                    .padding(horizontal = RecommendationHorizontalPadding)
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                        clip = true
                    }
                    .drawWithCache {
                        var cachedFadeBucket = -1
                        var cachedFadeBrush: Brush? = null
                        onDrawWithContent {
                            drawContent()
                            val bottomFadeStart = .90f + .09f *
                                dailyCdRackPull(extractions.values.maxOrNull() ?: 0f)
                            val bucket = kotlin.math.round(bottomFadeStart * 1000f).toInt()
                            val fadeBrush = cachedFadeBrush?.takeIf { cachedFadeBucket == bucket }
                                ?: Brush.verticalGradient(colorStops = arrayOf(
                                    0f to Color.Transparent, .10f to Color.White,
                                    bottomFadeStart to Color.White, 1f to Color.Transparent,
                                )).also {
                                    cachedFadeBucket = bucket
                                    cachedFadeBrush = it
                                }
                            drawRect(fadeBrush, blendMode = BlendMode.DstIn)
                        }
                    }.onboardingAnchor("daily_cd_shelf").testTag("daily_cover_shelf")) {
                    val density = LocalDensity.current
                    val cardSize = minOf((maxWidth + RecommendationHorizontalPadding * 2f) * .76f,
                        maxHeight * .72f, 276.dp)
                    val spacing = androidx.compose.ui.unit.lerp(
                        maxOf(cardSize * .084f, 19.dp),
                        maxOf(cardSize * .070f, 16.dp) * .84f,
                        rackCompact.coerceIn(0f, 1f),
                    )
                    val spacingPx = with(density) { spacing.toPx() }.coerceAtLeast(1f)
                    val drag = rememberDraggableState { delta ->
                        settling?.cancel()
                        dragging = true
                        val target = clampDailyCoverShelfPosition(positionState.floatValue - delta / spacingPx, latestCount)
                        positionState.floatValue = target
                        val nextFeedback = dailyRulerHapticIndex(target, galleryFeedbackIndex, latestCount)
                        if (nextFeedback != galleryFeedbackIndex) {
                            galleryFeedbackIndex = nextFeedback
                            galleryTick()
                        }
                    }
                    Box(Modifier.fillMaxSize().draggable(
                        state = drag, orientation = Orientation.Horizontal,
                        startDragImmediately = settling?.isActive == true || switchPhase != DailyCdSwitchPhase.IDLE || !sceneAligned,
                        onDragStarted = {
                            onInspect(null)
                            directBrowse = true
                            galleryFeedbackIndex = clampDailyCoverShelfPosition(positionState.floatValue, latestCount).roundToInt()
                            galleryLastTickAt = SystemClock.uptimeMillis() - 55L
                            galleryTick()
                            dragging = true
                            settling?.cancelAndJoin()
                        },
                        onDragStopped = { velocity ->
                            dragging = false
                            val indexVelocity = -velocity / spacingPx
                            val target = dailyCoverShelfSettledIndex(positionState.floatValue, indexVelocity, latestCount) ?: 0
                            focus(target, indexVelocity.coerceIn(-18f, 18f), followInput = true)
                        },
                    ).semantics {
                        contentDescription = "每日推荐唱片"
                        stateDescription = "${selected + 1} / ${songs.size}，${song.title}，${song.displayArtist}"
                        progressBarRangeInfo = ProgressBarRangeInfo(position, 0f..songs.lastIndex.toFloat(),
                            (songs.size - 2).coerceAtLeast(0))
                        setProgress { value ->
                            onInspect(null)
                            focus(value.roundToInt())
                            true
                        }
                        customActions = buildList {
                            add(CustomAccessibilityAction("上一首推荐") {
                                onInspect(null)
                                focus(selected - 1)
                                true
                            })
                            add(CustomAccessibilityAction("下一首推荐") {
                                onInspect(null)
                                focus(selected + 1)
                                true
                            })
                            if (viewing) {
                                add(CustomAccessibilityAction("放回唱片") { onInspect(null); true })
                            } else {
                                add(CustomAccessibilityAction("取出唱片") { inspect(selected); true })
                            }
                        }
                    }, contentAlignment = Alignment.Center) {
                        DailyCdShelfScene(songs, rendererOwnerKey, renderedPosition, openedSongKey, opening, extractions, rackCompact,
                            cardSize, spacingPx, touchIntensity, touchColor,
                            touchArtworkColor != null, song.stableKey, artworkFocusIndex = selected, onSelect = { index ->
                                if (inspectedSongKey == songs[index].stableKey ||
                                    (extractions[songs[index].stableKey] ?: 0f) > .001f) onInspect(null)
                                else inspect(index)
                            })
                    }
                }
            }
            val metadata = badgeSongs.getOrNull(selected)?.takeIf { it.stableKey == song.stableKey } ?: song
            Crossfade(metadata, animationSpec = motion.optical(if (dragging || settling?.isActive == true) 0 else 140),
                label = "dailyShelfMetadata") { displayedSong ->
                DailyShelfMetadata(displayedSong)
            }
            DailyShelfRuler(
                position = position,
                count = songs.size,
                title = song.title,
                onBegin = {
                    settling?.cancel()
                    onInspect(null)
                    directBrowse = true
                    dragging = true
                },
                onDrag = {
                    val target = clampDailyCoverShelfPosition(it, latestCount)
                    positionState.floatValue = target
                },
                onFinish = { tappedIndex, velocity ->
                    dragging = false
                    val landingVelocity = dailyRulerReleaseVelocity(positionState.floatValue, velocity,
                        latestCount, motion.springStiffness(340f))
                    val target = tappedIndex ?: positionState.floatValue.roundToInt()
                    if (tappedIndex != null) inspect(target, landingVelocity)
                    else focus(target, landingVelocity, followInput = true)
                },
                onSelect = {
                    onInspect(null)
                    focus(it)
                },
            )
            DailyShelfControls(
                song = song,
                isFavorite = favoriteFor(song),
                busy = busy,
                playBusy = playBusy,
                favoriteBusy = song.platformRowKey() in favoritePendingKeys,
                canStartPlayback = canStartPlayback,
                onPlay = playSelected,
                onToggleFavorite = { onToggleFavorite(song) },
                onPlayNext = { onPlayNext(song) },
                onAddToPlaylist = { onAddToPlaylist(song) },
                moreExpanded = moreExpanded,
                onMoreExpandedChange = onMoreExpandedChange,
            )
        }
        DailyShelfListHint(onShowList, swipeProgress,
            Modifier.align(Alignment.BottomCenter).padding(bottom = hintBottomClearance)
                .onboardingAnchor("daily_cd_list"))
    }
}

