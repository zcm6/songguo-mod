package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.ui.components.chrome.LocalRootArchiveSelectedRim
import com.songguomusic.app.ui.motion.LocalRootArchiveRetentionSlot
import com.songguomusic.app.ui.components.chrome.ArchiveRimDrawing
import com.songguomusic.app.ui.components.chrome.ArchiveRimPose
import com.songguomusic.app.ui.components.chrome.ArchiveRimGeometry
import com.songguomusic.app.ui.components.chrome.archiveRimGeometry
import androidx.compose.ui.graphics.drawscope.DrawScope

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable as dateClickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.musicarchive.MusicArchiveCalendarCover
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.R
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.LocalKeepCoveredChromeAppearance
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.motion.LocalHomeWallPagerHandoff
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.RegisterRootArchiveReadiness
import com.songguomusic.app.ui.motion.RootArchiveRetentionSlot
import com.songguomusic.app.ui.motion.SongMotionScheme
import com.songguomusic.app.ui.motion.rootPagerAwareClickable as clickable
import com.songguomusic.app.ui.theme.SongText as Text
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val HOME_WALL_WEEKS = 10
private const val HomeWallWeekdayCount = 7
private const val HomeWallCoverPreparationHoldMs = 1_050L
private const val HomeWallHorizontalTailStart = .0035f
private const val HomeWallHorizontalTailRest = .00075f

private data class HomeWallTimelineClip(val heightPx: Int) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect(0f, 0f, size.width, heightPx.toFloat()))
}
internal const val HomeWallHeaderEntranceScale = .93f
private val homeListeningWallIconSize = 22.dp
private val homeListeningWallIconInkWidth = 17.dp
private val homeListeningWallIconInkHeight = 16.dp
private val homeListeningWallDateInset = 7.dp
private val homeListeningWallHeaderGap = 12.dp
private val homeListeningWallCollapseInset = 10.dp
private val noHomeArchiveTrackBounds: (String, Rect) -> Unit = { _, _ -> }
private val homeWallSelectionColors = listOf(
    Color(0xFF75CAFF), Color(0xFFC0ADFF), Color(0xFFFF9EBE), Color(0xFFFFD99A),
    Color(0xFF9DE8C7), Color(0xFF75CAFF),
)

// Tight path bounds in the original Material Rounded vectors' 24 × 24 viewport.
private enum class HomeWallHeaderGlyph(val inkBounds: Rect) {
    Headphones(Rect(3f, 3f, 21f, 21f)),
    Heart(Rect(1.996429f, 2.999346f, 22.004119f, 20.646257f)),
}

/** All rows start together and retain the sampled velocity when the target reverses. */
private class HomeArchiveCoverMotion(initial: Float) {
    val progress = Animatable(initial, visibilityThreshold = .0005f)
    private var carriedVelocity = 0f

    suspend fun retarget(target: Float, spec: FiniteAnimationSpec<Float>) {
        if (progress.value == target && carriedVelocity == 0f && !progress.isRunning) return
        progress.animateTo(target, spec, initialVelocity = carriedVelocity) {
            carriedVelocity = velocity
        }
        carriedVelocity = 0f
    }
}

internal fun homeWallHorizontalReturnProgress(progress: Float): Float {
    if (progress >= HomeWallHorizontalTailStart) return progress
    if (progress <= HomeWallHorizontalTailRest) return 0f
    val span = HomeWallHorizontalTailStart - HomeWallHorizontalTailRest
    val t = (progress - HomeWallHorizontalTailRest) / span
    // Match the ordinary slope at entry and reach the original source with zero slope.
    return t * t * (HomeWallHorizontalTailStart * (3f - 2f * t) + span * (t - 1f))
}

private fun homeArchiveWeekStart(date: LocalDate): LocalDate = date.minusDays((date.dayOfWeek.value - 1).toLong())

internal fun homeWallOpensWeek(tapped: LocalDate, selected: LocalDate, confirmedDay: Long?): Boolean =
    tapped == selected && confirmedDay == tapped.toEpochDay()

internal fun homeWallSharesCalendarDrag(
    deltaX: Float, forwardSign: Float, userInput: Boolean, canScrollForward: Boolean, atCalendarEndpoint: Boolean,
): Boolean = userInput && atCalendarEndpoint && !canScrollForward && deltaX * forwardSign > 0f

@Composable
private fun rememberHomeWallScrollContainment(calendar: ScrollableState, atCalendarEndpoint: Boolean): NestedScrollConnection {
    val forwardSign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    val root = LocalHomeWallPagerHandoff.current
    val endpoint by rememberUpdatedState(atCalendarEndpoint)
    return remember(calendar, forwardSign, root) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val shares = homeWallSharesCalendarDrag(available.x, forwardSign, source == NestedScrollSource.UserInput,
                    calendar.canScrollForward, endpoint)
                if (shares) root?.startAtCalendarEdge(available.x)
                return Offset(available.x, 0f)
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
                Velocity(available.x, 0f)
        }
    }
}

private fun homeArchiveCoverPrefetchWindow(month: YearMonth?, today: LocalDate): Pair<LocalDate, LocalDate>? {
    if (month == null || month > YearMonth.from(today)) return null
    val first = maxOf(YearMonth.of(1, 1), month.minusMonths(3)).atDay(1)
    val last = month.plusMonths(1).atEndOfMonth()
    return maxOf(LocalDate.of(1, 1, 1), homeArchiveWeekStart(first)) to
        minOf(last.plusDays((7 - last.dayOfWeek.value).toLong()), today)
}

/** Empty covered days and unread days remain different, even after another month is loaded. */
private data class HomeArchiveCoverCache(
    val covers: Map<LocalDate, MusicArchiveCalendarCover> = emptyMap(),
    val coveredDays: Set<LocalDate> = emptySet(),
) {
    fun merge(window: Pair<LocalDate, LocalDate>, payload: List<MusicArchiveCalendarCover>,
        first: LocalDate, today: LocalDate): HomeArchiveCoverCache {
        val from = maxOf(window.first, first)
        val through = minOf(window.second, today)
        val nextCovers = covers.toMutableMap()
        val nextDays = coveredDays.toMutableSet()
        var value = from
        while (value <= through) {
            nextCovers.remove(value)
            nextDays.add(value)
            value = value.plusDays(1)
        }
        payload.forEach { if (it.date in from..through) nextCovers[it.date] = it }
        return HomeArchiveCoverCache(nextCovers, nextDays)
    }
}

/** The archive month and week presentation, with the month endpoint reserved for the Home card. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeArchiveCoverCalendar(
    month: YearMonth, today: LocalDate, date: LocalDate, covers: List<MusicArchiveCalendarCover>,
    songsOnDate: Int?, heartsOnDate: Int?, revealDate: LocalDate?,
    expanded: Boolean, onExpanded: (Boolean) -> Unit, active: Boolean,
    onDate: (LocalDate) -> Unit, canPlayDay: Boolean, dayShowsPause: State<Boolean>,
    replayOpener: String, onPlayDay: (LocalDate) -> Unit,
    onOpenTrack: (MusicArchiveTrackReference, String) -> Unit, onBounds: ((String, Rect) -> Unit)?,
    loading: Boolean, error: String?, onRetry: () -> Unit,
    onBrowseMonth: (YearMonth) -> Unit, snapshotMonth: YearMonth?,
    includeShortListening: Boolean = false,
    excludedSources: Set<String> = emptySet(),
    onOpenDay: () -> Unit,
    openDateLabel: String = "打开藏馆",
    onLocateToday: () -> Unit = {},
    registerArchiveReadiness: Boolean = false,
    optimizeHomeCalendarMotion: Boolean = false,
    cacheRestingMonth: Boolean = false,
    weekContent: @Composable (interactive: Boolean) -> Unit,
) {
    val density = LocalDensity.current
    val optimizeLtrMotion = optimizeHomeCalendarMotion && LocalLayoutDirection.current == LayoutDirection.Ltr
    val policy = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val registerTrackOrigins = onBounds != null
    val publishTrackBounds = onBounds ?: noHomeArchiveTrackBounds
    // The spring lives above the conditional overlay, so its first frame starts at the wall.
    val coverMotion = remember { HomeArchiveCoverMotion(if (expanded) 1f else 0f) }
    var settleHorizontalTail by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, policy, optimizeLtrMotion) {
        // An interrupted return keeps its displayed position until it leaves the tail range.
        if (!optimizeLtrMotion || !expanded || coverMotion.progress.value == 0f) {
            settleHorizontalTail = optimizeLtrMotion && !expanded
        }
        coverMotion.retarget(if (expanded) 1f else 0f, policy.spatialSpring(visibilityThreshold = .0005f))
    }
    // Only endpoint ownership changes composition. Frame values are read by layout/draw.
    val allAtSource by remember { derivedStateOf(structuralEqualityPolicy()) {
        !coverMotion.progress.isRunning && coverMotion.progress.value == 0f
    } }
    val showMovingScene = expanded || !allAtSource
    val canRetireFlow = optimizeLtrMotion && active && policy.animationsEnabled
    val exitFlowRows = remember { mutableIntStateOf(0) }
    val hasExitFlow by remember { derivedStateOf(structuralEqualityPolicy()) { exitFlowRows.intValue > 0 } }
    LaunchedEffect(canRetireFlow, showMovingScene) {
        if (!canRetireFlow) {
            exitFlowRows.intValue = 0
        } else if (showMovingScene) {
            exitFlowRows.intValue = HomeWallWeekdayCount
        } else {
            // The month takes pixels and input immediately. Release only invisible rows here.
            for (rowsLeft in exitFlowRows.intValue - 1 downTo 0) {
                withFrameNanos { }
                exitFlowRows.intValue = rowsLeft
            }
        }
    }
    val monthOwnsCovers = allAtSource
    val committedMonthOwner = remember { mutableStateOf(monthOwnsCovers) }
    val monthArtworkOwner = committedMonthOwner.takeIf { optimizeHomeCalendarMotion && !registerTrackOrigins }
    val monthInteractive = active && !expanded && allAtSource
    val monthInput = rememberUpdatedState(monthInteractive).takeIf { monthArtworkOwner != null }
    // Prepared layers take over only after the mounted month tiles apply the same handoff.
    SideEffect { committedMonthOwner.value = monthOwnsCovers }
    val allExpanded by remember { derivedStateOf(structuralEqualityPolicy()) {
        !coverMotion.progress.isRunning && coverMotion.progress.value == 1f
    } }
    val progress = remember { { coverMotion.progress.value.coerceIn(0f, 1f) } }
    val horizontalProgress = remember { { q: Float ->
        if (q < HomeWallHorizontalTailStart && settleHorizontalTail) homeWallHorizontalReturnProgress(q) else q
    } }
    val wallAlpha = remember { { 1f - progress() } }
    val earliestMonth = earliestBrowsableJournalMonth(today)
    val latestMonth = YearMonth.from(today)
    val firstWeek = homeArchiveWeekStart(earliestMonth.atDay(1))
    val lastWeek = homeArchiveWeekStart(today)
    val weekCount = ChronoUnit.WEEKS.between(firstWeek, lastWeek).toInt() + 1
    val requestedMonth = month.coerceIn(earliestMonth, latestMonth)
    fun rightWeek(value: YearMonth): LocalDate = minOf(homeArchiveWeekStart(value.atEndOfMonth()), lastWeek)
    val initialRight = ChronoUnit.WEEKS.between(firstWeek, rightWeek(requestedMonth)).toInt()
    val wall = rememberLazyListState(initialFirstVisibleItemIndex = (initialRight - HOME_WALL_WEEKS + 1).coerceAtLeast(0))
    val rootBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
    DisposableEffect(rootBodyActivity, wall) {
        val unregister = rootBodyActivity?.registerBusySource { wall.isScrollInProgress || !allAtSource }
        onDispose { unregister?.invoke() }
    }
    val currentActive by rememberUpdatedState(active)
    val currentOnBrowse by rememberUpdatedState(onBrowseMonth)
    val currentDate by rememberUpdatedState(date)
    val currentOnDate by rememberUpdatedState(onDate)
    val currentOnExpanded by rememberUpdatedState(onExpanded)
    var armedDate by rememberSaveable { mutableStateOf<Long?>(null) }
    var coverPreparationRequest by remember { mutableIntStateOf(0) }
    var handledCoverPreparation by remember { mutableIntStateOf(0) }
    var preparedCoverRows by remember { mutableIntStateOf(0) }
    var calendarInViewport by remember { mutableStateOf(false) }
    LaunchedEffect(revealDate) { if (revealDate != null) armedDate = null }
    val tapMonthDate: (LocalDate) -> Unit = remember { { value: LocalDate ->
        if (homeWallOpensWeek(value, currentDate, armedDate)) {
            armedDate = null
            currentOnExpanded(true)
        } else {
            armedDate = value.toEpochDay()
            coverPreparationRequest++
            currentOnDate(value)
        }
    } }
    LaunchedEffect(coverPreparationRequest, active, expanded, allAtSource, calendarInViewport, policy.animationsEnabled) {
        if (coverPreparationRequest == handledCoverPreparation) return@LaunchedEffect
        handledCoverPreparation = coverPreparationRequest
        val preparingDate = armedDate ?: return@LaunchedEffect
        if (!active || expanded || !allAtSource || !calendarInViewport || !policy.animationsEnabled) {
            return@LaunchedEffect
        }
        val firstWeekIndex = wall.firstVisibleItemIndex
        val firstWeekOffset = wall.firstVisibleItemScrollOffset
        fun sameMonthSelection(): Boolean = armedDate == preparingDate && currentDate.toEpochDay() == preparingDate &&
            wall.firstVisibleItemIndex == firstWeekIndex && wall.firstVisibleItemScrollOffset == firstWeekOffset
        try {
            // A month tap selects the date before the next tap opens its week. Prepare one
            // hidden row per frame while the existing month tiles still own every pixel.
            for (count in 1..HomeWallWeekdayCount) {
                withFrameNanos { }
                if (wall.isScrollInProgress || (optimizeHomeCalendarMotion && !sameMonthSelection())) return@LaunchedEffect
                preparedCoverRows = count
            }
            if (optimizeHomeCalendarMotion) {
                // While this date and viewport are still armed, keep the same hidden artwork.
                // Opening hands it over and leaving the viewport cancels the effect.
                snapshotFlow { wall.isScrollInProgress || !sameMonthSelection() }.first { it }
            } else {
                withTimeoutOrNull(HomeWallCoverPreparationHoldMs) { snapshotFlow { wall.isScrollInProgress }.first { it } }
            }
        } finally {
            preparedCoverRows = 0
        }
    }
    var pendingMonth by remember { mutableStateOf(snapshotMonth ?: requestedMonth) }
    fun requestMonth(value: YearMonth) {
        val target = value.coerceIn(earliestMonth, latestMonth)
        if (target != pendingMonth) { pendingMonth = target; currentOnBrowse(target) }
    }
    val rootArchiveCalendar = registerArchiveReadiness && LocalRootArchiveRetentionSlot.current != null
    var cache by remember(includeShortListening, excludedSources) { mutableStateOf(HomeArchiveCoverCache()) }
    val currentCache by rememberUpdatedState(cache)
    LaunchedEffect(snapshotMonth, covers, includeShortListening, excludedSources) {
        val window = homeArchiveCoverPrefetchWindow(snapshotMonth, today) ?: return@LaunchedEffect
        cache = cache.merge(window, covers, firstWeek, today)
    }
    val selectedWeek = homeArchiveWeekStart(date)
    var heldWeek by remember { mutableStateOf(selectedWeek) }
    if (expanded || allAtSource) heldWeek = selectedWeek
    val overlayWeek = if (!expanded && !allAtSource) heldWeek else selectedWeek
    var locateRequest by remember { mutableIntStateOf(0) }
    var handledLocateRequest by remember { mutableIntStateOf(0) }
    var locateJob by remember { mutableStateOf<Job?>(null) }
    var wallBounds by remember { mutableStateOf(Rect.Zero) }
    val containWallScroll = rememberHomeWallScrollContainment(wall, !expanded && allAtSource)
    // Each new viewport month requests once while moving. A null in-flight snapshot never
    // resets this token, so its parent's cancelled read cannot be repeatedly restarted.
    LaunchedEffect(wall, firstWeek, lastWeek, includeShortListening, excludedSources) {
        var previousViewportMonth = pendingMonth
        snapshotFlow {
            val info = wall.layoutInfo
            val visible = info.visibleItemsInfo.filter {
                it.offset < info.viewportEndOffset && it.offset + it.size > info.viewportStartOffset
            }
            Triple(visible.firstOrNull()?.index, visible.lastOrNull()?.index, currentActive)
        }.collect { (left, right, enabled) ->
            if (!enabled || left == null || right == null) return@collect
            val viewportMonth = YearMonth.from(minOf(firstWeek.plusWeeks(right.toLong()).plusDays(6), today))
                .coerceIn(earliestMonth, latestMonth)
            val edgeFrom = maxOf(firstWeek, firstWeek.plusWeeks(left.toLong() - 2))
            val edgeThrough = minOf(today, firstWeek.plusWeeks(right.toLong() + 2).plusDays(6))
            var edge = edgeFrom
            var missingEdge = false
            while (edge <= edgeThrough && !missingEdge) {
                missingEdge = edge !in currentCache.coveredDays
                edge = edge.plusDays(1)
            }
            val enteredMonth = viewportMonth != previousViewportMonth
            previousViewportMonth = viewportMonth
            if ((enteredMonth || missingEdge) && viewportMonth != pendingMonth) {
                requestMonth(viewportMonth)
            }
        }
    }
    LaunchedEffect(expanded) { if (expanded) wall.stopScroll() }
    fun selectWeek(targetWeek: LocalDate) {
        if (!active || !expanded) return
        if (targetWeek !in firstWeek..lastWeek) return
        val selected = targetWeek.plusDays((date.dayOfWeek.value - 1).toLong()).coerceIn(earliestMonth.atDay(1), today)
        if (selected == date) return
        onDate(selected)
        val end = minOf(targetWeek.plusDays(6), today)
        if ((0..6).any { targetWeek.plusDays(it.toLong()) <= today && targetWeek.plusDays(it.toLong()) !in cache.coveredDays }) {
            requestMonth(YearMonth.from(end))
        }
    }
    val weekSwipe = rememberArchiveWeekSwipeState(firstWeek, lastWeek, overlayWeek, expanded, active) { week ->
        selectWeek(week)
    }
    val artworkStore = remember { ArchiveCalendarArtworkStore() }
    CompositionLocalProvider(LocalArchiveCalendarArtwork provides artworkStore) {
    Column(
        Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 12.dp)
            .testTag("home_archive_cover_calendar"),
    ) {
        HomeListeningWallHeader { actionIconScale ->
            // The header responds to the new mode while the covers keep moving to their cells.
            val showingWeek = expanded
            val valueStyle = MaterialTheme.typography.titleLarge.copy(
                fontSize = 22.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum",
            )
            Box(
                modifier = Modifier.sizeIn(
                    minWidth = PageHeaderMetrics.TouchSize, minHeight = PageHeaderMetrics.TouchSize,
                ).testTag("home_listening_wall_open_archive")
                    .clickable(enabled = active, onClickLabel = openDateLabel, onClick = onOpenDay)
                    .padding(start = homeListeningWallDateInset),
                contentAlignment = Alignment.CenterStart,
            ) {
                // Center the natural text height inside the separate touch target.
                HomeListeningWallValue(
                    number = if (showingWeek) date.monthValue else date.dayOfMonth,
                    suffix = if (showingWeek) '月' else '日',
                    style = valueStyle,
                )
            }
            HomeListeningWallCounts(songsOnDate, heartsOnDate, valueStyle)
            HomeListeningWallCalendarActions(
                expanded = expanded, active = active, iconScale = actionIconScale,
                onCollapse = { onExpanded(false) },
                onLocate = {
                    armedDate = null
                    onDate(today)
                    if (expanded) weekSwipe.locateWeek(lastWeek) else locateRequest++
                    requestMonth(latestMonth)
                    onLocateToday()
                },
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            val width = constraints.maxWidth.toFloat()
            val labelWidth = with(density) { 20.dp.toPx() }
            val headerHeight = with(density) { 24.sp.toPx() }
            val pitch = ((width - labelWidth) / HOME_WALL_WEEKS).coerceAtMost(with(density) { 32.dp.toPx() })
            val itemPitch = pitch.roundToInt().coerceAtLeast(1)
            val gap = minOf(with(density) { 4.dp.toPx() }, pitch * .2f)
            val heatSide = (pitch - gap).coerceAtLeast(1f)
            val rowPitch = maxOf(pitch, with(density) { 16.sp.toPx() })
            val gridHeight = headerHeight + 7f * rowPitch
            val coverPitch = width / 7f
            val coverSide = (coverPitch - with(density) { 4.dp.toPx() }).coerceAtLeast(1f)
            val sourceBottomGap = rowPitch - heatSide
            val targetBottomGap = with(density) { 4.dp.toPx() }
            val viewportWidth = (width - labelWidth).roundToInt().coerceAtLeast(1)
            var initialAligned by rememberSaveable { mutableStateOf(false) }
            var alignedMonthText by rememberSaveable { mutableStateOf(requestedMonth.toString()) }
            var handledReveal by remember { mutableStateOf<LocalDate?>(null) }
            val collapsedBoundary = !expanded && allAtSource
            val omitFoldedWeekdays = rootArchiveCalendar && collapsedBoundary
            // Folded tiles only select a date. Register detail origins when the
            // interactive week opens, and keep them through the cover handoff.
            val sourceViewport = if (registerTrackOrigins && !collapsedBoundary) wallBounds else Rect.Zero
            val legacyMonthInteractive = monthInput == null && monthInteractive
            val legacyArtworkHandoff = monthArtworkOwner == null && !allAtSource
            val monthRegistersSource = registerTrackOrigins && !collapsedBoundary
            if (registerArchiveReadiness) {
                RegisterRootArchiveReadiness(RootArchiveRetentionSlot.Readiness.Calendar) {
                    !expanded && !coverMotion.progress.isRunning && coverMotion.progress.value == 0f &&
                        !weekSwipe.aligning && !weekSwipe.pager.isScrollInProgress &&
                        !wall.isScrollInProgress && !wall.canScrollForward &&
                        wall.layoutInfo.visibleItemsInfo.isNotEmpty() && initialAligned &&
                        requestedMonth == latestMonth && alignedMonthText == latestMonth.toString() &&
                        locateRequest == handledLocateRequest && locateJob?.isCompleted != false &&
                        armedDate == null && (revealDate == null || revealDate == handledReveal)
                }
            }
            val alignmentBoundary = collapsedBoundary
            suspend fun alignMonth(value: YearMonth, animate: Boolean) {
                val index = ChronoUnit.WEEKS.between(firstWeek, rightWeek(value)).toInt().coerceIn(0, weekCount - 1)
                if (animate && policy.animationsEnabled) {
                    val distance = (index - wall.firstVisibleItemIndex) * itemPitch -
                        wall.firstVisibleItemScrollOffset + itemPitch - viewportWidth
                    wall.animateScrollBy(distance.toFloat(), animationSpec = policy.spatialSpring())
                } else wall.scrollToItem(index, itemPitch - viewportWidth)
            }
            // Only the host's explicit month changes position the wall. Prefetch never writes month.
            LaunchedEffect(month, firstWeek, itemPitch, viewportWidth, alignmentBoundary) {
                if (!alignmentBoundary) return@LaunchedEffect
                if (!initialAligned) {
                    initialAligned = true
                    alignedMonthText = requestedMonth.toString()
                    wall.scrollToItem(initialRight.coerceIn(0, weekCount - 1), itemPitch - viewportWidth)
                } else if (alignedMonthText != requestedMonth.toString()) {
                    alignedMonthText = requestedMonth.toString()
                    alignMonth(requestedMonth, animate = true)
                }
            }
            LaunchedEffect(locateRequest, collapsedBoundary) {
                if (!collapsedBoundary || locateRequest == handledLocateRequest) return@LaunchedEffect
                handledLocateRequest = locateRequest
                locateJob?.cancel()
                locateJob = scope.launch {
                    wall.stopScroll(MutatePriority.PreventUserInput)
                    alignMonth(latestMonth, animate = true)
                }
            }
            LaunchedEffect(revealDate, collapsedBoundary, active, initialAligned) {
                if (revealDate == null) {
                    handledReveal = null
                    return@LaunchedEffect
                }
                if (!active || !initialAligned || !collapsedBoundary || revealDate == handledReveal) return@LaunchedEffect
                val index = ChronoUnit.WEEKS.between(firstWeek, homeArchiveWeekStart(revealDate)).toInt()
                val info = wall.layoutInfo
                val visible = info.visibleItemsInfo.any {
                    it.index == index && it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset
                }
                if (!visible) {
                    locateJob?.cancel()
                    requestMonth(YearMonth.from(revealDate))
                    val scrollOffset = (itemPitch - viewportWidth) / 2
                    if (policy.animationsEnabled) wall.animateScrollToItem(index, scrollOffset)
                    else wall.scrollToItem(index, scrollOffset)
                }
                handledReveal = revealDate
            }
            // A week chosen outside the wall (curve / expanded-week browsing) is positioned
            // under its fully expanded overlay, so closing can return to a real lazy item.
            LaunchedEffect(expanded && allExpanded, overlayWeek) {
                if (!expanded || !allExpanded) return@LaunchedEffect
                val index = ChronoUnit.WEEKS.between(firstWeek, overlayWeek).toInt().coerceIn(0, weekCount - 1)
                val visible = wall.layoutInfo.visibleItemsInfo.any { it.index == index }
                if (!visible) wall.scrollToItem(index, -(viewportWidth / 2))
            }
            // Keep the old month endpoint reserved while the original timeline drawable
            // retracts to its week height. The new week gallery owns only the revealed space.
            val monthHeightPx = gridHeight.roundToInt()
            fun timelineHeightPx(q: Float): Int {
                val side = heatSide + (coverSide - heatSide) * q
                val envelope = 6 * rowPitch * (1f - q) + side +
                    sourceBottomGap + (targetBottomGap - sourceBottomGap) * q
                return (headerHeight + envelope).roundToInt()
            }
            val timelineTag = Modifier.testTag("archive_calendar_timeline")
            val timelineMask = if (optimizeLtrMotion) Modifier.graphicsLayer {
                // The covers keep their fixed measurements while the original envelope moves.
                val heightPx = timelineHeightPx(progress())
                clip = true
                shape = if (heightPx == monthHeightPx) RectangleShape else HomeWallTimelineClip(heightPx)
            } else Modifier
            Box(Modifier.fillMaxWidth().height(with(density) { gridHeight.toDp() })) {
            Box(Modifier.fillMaxWidth()
                .then(if (optimizeLtrMotion) timelineTag else Modifier.clipToBounds())
                .onGloballyPositioned {
                    // Do not feed the changing clip height back into the whole composition.
                    wallBounds = Rect(it.positionInWindow(), Size(it.size.width.toFloat(), gridHeight))
                    if (monthOwnsCovers) calendarInViewport = !it.boundsInWindow().isEmpty
                }
                .layout { measurable, incoming ->
                    // Pager, images and source grid retain identical measurement constraints.
                    val child = measurable.measure(incoming.copy(minHeight = monthHeightPx, maxHeight = monthHeightPx))
                    val reportedHeightPx = if (optimizeLtrMotion) {
                        if (allExpanded) timelineHeightPx(1f) else monthHeightPx
                    } else timelineHeightPx(progress())
                    layout(child.width, reportedHeightPx) { child.place(0, 0) }
                }
                .then(if (optimizeLtrMotion) timelineMask else timelineTag)) {
                // The selected-day rim is a sibling, so its animation can reuse the settled grid.
                // Horizontal scrolling still paints the live tiles through the original path.
                val monthRaster = if (cacheRestingMonth && optimizeLtrMotion && monthInteractive && !registerTrackOrigins) {
                    Modifier.graphicsLayer {
                        compositingStrategy = if (wall.isScrollInProgress) CompositingStrategy.Auto
                        else CompositingStrategy.Offscreen
                    }
                } else Modifier
                LazyRow(state = wall, userScrollEnabled = active && !expanded,
                    modifier = Modifier.offset { IntOffset(labelWidth.roundToInt(), 0) }
                        .width(with(density) { viewportWidth.toDp() })
                        .wrapContentHeight(Alignment.Top, unbounded = true).height(with(density) { gridHeight.toDp() })
                        .then(monthRaster)
                        .nestedScroll(containWallScroll).testTag("archive_calendar_weeks")
                        .then(if (monthInput != null && !monthInteractive) Modifier.clearAndSetSemantics {} else Modifier)) {
                    items(weekCount, key = { firstWeek.plusWeeks(it.toLong()).toEpochDay() }, contentType = { "calendar_week" }) { index ->
                        val week = remember(firstWeek, index) { firstWeek.plusWeeks(index.toLong()) }
                        HomeArchiveWeekColumn(week, today, date.takeIf { week == selectedWeek }, cache, heatSide, coverSide,
                            itemPitch, rowPitch, headerHeight, gridHeight,
                            movingCoversOwnSource = legacyArtworkHandoff,
                            artworkOwner = monthArtworkOwner, wallAlpha = wallAlpha,
                            batchBlankBackgrounds = rootArchiveCalendar,
                            interactive = legacyMonthInteractive, monthInput = monthInput,
                            registerSource = monthRegistersSource, viewport = sourceViewport,
                            onDate = tapMonthDate,
                            onBounds = publishTrackBounds)
                    }
                }
                listOf("一", "二", "三", "四", "五", "六", "日").forEachIndexed { index, label ->
                    Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.offset { IntOffset(0, (headerHeight + index * rowPitch).roundToInt()) }
                            .graphicsLayer { alpha = wallAlpha() }
                            .then(if (expanded) Modifier.clearAndSetSemantics {} else Modifier))
                    if (!omitFoldedWeekdays) {
                        Box(Modifier.offset { IntOffset((index * coverPitch).roundToInt(), 0) }
                            .width(with(density) { coverPitch.toDp() }).height(with(density) { headerHeight.toDp() })
                            .graphicsLayer { alpha = progress() }.clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                HomeArchiveCalendarReadError(loading, error, onRetry,
                    active = active && !expanded, alpha = wallAlpha)
                if (showMovingScene || preparedCoverRows > 0 || (canRetireFlow && hasExitFlow)) {
                    // Both cover layers use the same progress and dimensions during the handoff.
                    val movingShape = remember(heatSide, coverSide) { ArchiveCalendarMovingShape(heatSide, coverSide) }
                    HomeArchiveFlowCovers(weekSwipe, today, date, cache, wall, firstWeek, weekCount,
                        progress, horizontalProgress, committedMonthOwner, width, labelWidth, headerHeight, itemPitch, rowPitch,
                        heatSide, coverPitch, coverSide, movingShape,
                        retainArtwork = optimizeLtrMotion, limitOffscreenDates = optimizeLtrMotion && !allExpanded,
                        showMovingScene = showMovingScene, preparedRows = preparedCoverRows,
                        exitRows = exitFlowRows.takeIf { canRetireFlow },
                        preparingWeekIndex = if (optimizeLtrMotion && !showMovingScene && preparedCoverRows > 0) {
                            weekSwipe.targetPage()
                        } else null)
                    if (showMovingScene) {
                        HomeArchiveWeekOverlay(weekSwipe, today, date, cache, wall, firstWeek,
                            progress, horizontalProgress, !allAtSource, expanded, active, allExpanded, labelWidth, headerHeight, itemPitch, rowPitch,
                            heatSide, coverPitch, coverSide, sourceViewport, onDate, canPlayDay, dayShowsPause, replayOpener, onPlayDay,
                            onOpenTrack, registerTrackOrigins, publishTrackBounds, movingShape, optimizeLtrMotion)
                    }
                }
                val selectedWeekIndex = ChronoUnit.WEEKS.between(firstWeek, selectedWeek).toInt()
                if (selectedWeekIndex in 0 until weekCount) {
                    val selectedRow = date.dayOfWeek.value - 1
                    HomeWallSelectedDayVisual(
                        weekSwipe, wall, selectedWeekIndex, selectedRow, progress, horizontalProgress,
                        width, labelWidth, headerHeight, itemPitch, rowPitch, heatSide, coverPitch, coverSide,
                        wallBounds, active, showReplay = date <= today && canPlayDay, dayShowsPause = dayShowsPause,
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
            val hasWeekSpace by remember { derivedStateOf { progress() > .9f } }
            if (hasWeekSpace) {
                val weekBottom = with(density) { (headerHeight + coverSide + targetBottomGap).toDp() }
                val separator = MaterialTheme.colorScheme.onSurface.copy(alpha = .23f)
                Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(1.dp)
                    .offset { IntOffset(0, (headerHeight + coverSide + targetBottomGap / 2f - .5.dp.toPx()).roundToInt()) }
                    .graphicsLayer { alpha = ((progress() - .9f) * 10f).coerceIn(0f, 1f) }
                    .drawWithCache {
                        val tint = Brush.horizontalGradient(
                            0f to Color.Transparent, .14f to separator, .86f to separator, 1f to Color.Transparent,
                        )
                        onDrawBehind { drawRect(tint) }
                    })
                Box(Modifier.fillMaxSize().padding(top = weekBottom).graphicsLayer {
                    alpha = ((progress() - .9f) * 10f).coerceIn(0f, 1f)
                }.then(if (expanded) Modifier else Modifier.clearAndSetSemantics {})) {
                    weekContent(active && expanded && allExpanded && weekSwipe.ownsInput(weekSwipe.targetPage()))
                }
            }
            }
        }
    }
    }
}

@Composable
private fun HomeListeningWallHeader(content: @Composable (iconScale: () -> Float) -> Unit) {
    val actionScale = remember { mutableFloatStateOf(1f) }
    val readActionScale = remember { { actionScale.floatValue } }
    Layout(content = { content(readActionScale) }, modifier = Modifier.fillMaxWidth()) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val natural = loose.copy(maxWidth = Constraints.Infinity)
        val date = children[0].measure(natural)
        val counts = children[1].measure(natural)
        val action = children[2].measure(loose)
        val preferredGap = homeListeningWallHeaderGap.roundToPx()
        val textWidth = date.width + counts.width
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth
            else maxOf(constraints.minWidth, textWidth + action.width + 2 * preferredGap)
        val withoutAction = (width - action.width).coerceAtLeast(0)
        val gap = minOf(preferredGap, withoutAction / 8)
        // Fit both labels only when natural widths collide, while the action keeps its hit area.
        val fit = ((withoutAction - 2 * gap).toFloat() / textWidth.coerceAtLeast(1)).coerceIn(0f, 1f)
        val dateWidth = (date.width * fit).toInt()
        val countsWidth = (counts.width * fit).toInt()
        val countsLeft = dateWidth + gap
        val height = maxOf(date.height, counts.height, action.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            actionScale.floatValue = fit
            placeWallHeaderCentered(date, -(date.width - dateWidth) / 2, height, fit)
            placeWallHeaderCentered(counts, countsLeft - (counts.width - countsWidth) / 2, height, fit)
            placeWallHeaderCentered(action, width - action.width, height)
        }
    }
}

private fun Placeable.PlacementScope.placeWallHeaderCentered(child: Placeable, x: Int, parentHeight: Int, scale: Float = 1f) {
    val centerY = (parentHeight - child.height) * .5f
    val top = centerY.roundToInt()
    if (scale == 1f && centerY == top.toFloat()) child.placeRelative(x, top)
    else child.placeRelativeWithLayer(x, top) {
        translationY = centerY - top
        scaleX = scale
        scaleY = scale
    }
}

@Composable
private fun HomeListeningWallCounts(songs: Int?, hearts: Int?, valueStyle: TextStyle) {
    val songsShown = songs ?: 0
    val heartsShown = hearts ?: 0
    val neutral = MaterialTheme.colorScheme.onSurface
    Layout(
        modifier = Modifier.testTag("home_listening_wall_counts").clearAndSetSemantics {
            contentDescription = "当天听歌记录${songsShown}首，红心记录${heartsShown}首"
        },
        content = {
            HomeListeningWallValue(songsShown, valueStyle, Modifier.widthIn(min = 12.dp))
            HomeListeningWallGlyph(HomeWallHeaderGlyph.Headphones, Modifier.size(homeListeningWallIconSize), tint = neutral)
            HomeListeningWallValue(heartsShown, valueStyle, Modifier.widthIn(min = 12.dp))
            HomeListeningWallGlyph(HomeWallHeaderGlyph.Heart, Modifier.size(homeListeningWallIconSize), tint = Color(0xFFFF5576))
        },
    ) { measurables, constraints ->
        val children = measurables.map { it.measure(constraints) }
        val withinCount = 4.dp.roundToPx()
        val betweenCounts = homeListeningWallHeaderGap.roundToPx()
        val height = children.maxOf { it.height }
        layout(children.sumOf { it.width } + 2 * withinCount + betweenCounts, height) {
            var left = 0
            children.forEachIndexed { index, child ->
                placeWallHeaderCentered(child, left, height)
                left += child.width + if (index == 1) betweenCounts else withinCount
            }
        }
    }
}

@Composable
private fun HomeListeningWallGlyph(
    glyph: HomeWallHeaderGlyph,
    modifier: Modifier,
    tint: Color,
) {
    val vector = when (glyph) {
        HomeWallHeaderGlyph.Headphones -> Icons.Rounded.Headphones
        HomeWallHeaderGlyph.Heart -> Icons.Rounded.Favorite
    }
    val painter = rememberVectorPainter(vector)
    val color = remember(tint) { ColorFilter.tint(tint) }
    Canvas(modifier) {
        val ink = glyph.inkBounds
        val scaleX = homeListeningWallIconInkWidth.toPx() / ink.width
        val scaleY = homeListeningWallIconInkHeight.toPx() / ink.height
        translate(center.x - ink.center.x * scaleX, center.y - ink.center.y * scaleY) {
            with(painter) { draw(Size(vector.viewportWidth * scaleX, vector.viewportHeight * scaleY), colorFilter = color) }
        }
    }
}

private const val WallCalendarContourSegments = 32
private const val WallLocatorStrokeDp = 2.45f
private const val WallChevronStrokeDp = 3f

private fun wallLocatorAxis(value: Float): Float = value.sign * abs(value).pow(.72f)

// These paths use dp coordinates. Stroke width completes the outer size.
private val wallLocatorContour = List(WallCalendarContourSegments + 1) { index ->
    val angle = PI / 2 + index * 2 * PI / WallCalendarContourSegments
    val halfWidth = (20.5f - WallLocatorStrokeDp) / 2f
    val halfHeight = (20f - WallLocatorStrokeDp) / 2f
    Offset(wallLocatorAxis(cos(angle).toFloat()) * halfWidth, wallLocatorAxis(sin(angle).toFloat()) * halfHeight)
}
private val wallChevronContour = List(WallCalendarContourSegments + 1) { index ->
    val x = 2f * index / WallCalendarContourSegments - 1f
    val distance = abs(x)
    // Keep the crown broad and let the sides steepen smoothly into the round ends.
    val rise = distance * distance * (.75f + .25f * distance)
    val y = 2f * rise - 1f
    Offset(x * (16.5f - WallChevronStrokeDp) * .5f, y * (14.25f - WallChevronStrokeDp) * .5f)
}

@Composable
private fun HomeListeningWallCalendarActions(
    expanded: Boolean,
    active: Boolean,
    iconScale: () -> Float,
    onCollapse: () -> Unit,
    onLocate: () -> Unit,
) {
    val motion = LocalSongMotion.current
    val phase = animateFloatAsState(if (expanded) 1f else 0f,
        motion.spatialSpring(dampingRatio = .58f, stiffness = 670f, visibilityThreshold = .002f),
        label = "homeListeningWallCalendarActions")
    val collapseVisible by remember { derivedStateOf { phase.value > 0f } }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val target = Modifier.size(PageHeaderMetrics.TouchSize)
    // Reserve both touch targets so the date and counts stay in place through the transition.
    Row {
        if (expanded || collapseVisible) {
            val collapseSemantics = if (expanded) Modifier.testTag("home_listening_wall_calendar_collapse")
                .semantics { contentDescription = "收起当周" } else Modifier.clearAndSetSemantics {}
            GlassIconButton(onClick = onCollapse, modifier = target.then(collapseSemantics),
                enabled = active && expanded, trackSource = false, elasticTap = true) {
                HomeListeningWallCalendarGlyph(false, active, Modifier.graphicsLayer {
                    val split = phase.value.coerceIn(0f, 1.12f)
                    // Bring the glyphs closer while keeping their full, separate touch targets.
                    val inset = homeListeningWallCollapseInset.toPx()
                    val travel = PageHeaderMetrics.TouchSize.toPx() - inset
                    translationX = direction * (inset + travel * (1f - split))
                    alpha = split.coerceAtMost(1f).let { it * it }
                    scaleX = iconScale() * (.52f + .48f * split)
                    scaleY = scaleX
                })
            }
        } else Spacer(target)
        GlassIconButton(onClick = onLocate, modifier = target.testTag("home_listening_wall_calendar_action")
            .semantics { contentDescription = "定位到今天" },
            enabled = active, trackSource = false, elasticTap = true) {
            HomeListeningWallCalendarGlyph(true, active, Modifier.graphicsLayer {
                val split = phase.value.coerceIn(0f, 1f)
                val bounce = .22f * split * (1f - split)
                scaleX = iconScale() * (1f + bounce)
                scaleY = scaleX
            })
        }
    }
}

@Composable
private fun HomeListeningWallCalendarGlyph(locator: Boolean, active: Boolean, modifier: Modifier) {
    val tint = MaterialTheme.colorScheme.onSurface
    val visualActive = active || LocalKeepCoveredChromeAppearance.current
    val ink = tint.copy(alpha = tint.alpha * (if (visualActive) 1f else .38f))
    Spacer(Modifier.size(24.dp).then(modifier).drawWithCache {
        val origin = Offset(size.width / 2f, size.height / 2f)
        val pxPerDp = 1.dp.toPx()
        val points = if (locator) wallLocatorContour else wallChevronContour
        val contour = Path().apply {
            points.forEachIndexed { index, point ->
                val position = origin + point * pxPerDp
                if (index == 0) moveTo(position.x, position.y) else lineTo(position.x, position.y)
            }
            if (locator) close()
        }
        val width = (if (locator) WallLocatorStrokeDp else WallChevronStrokeDp) * pxPerDp
        val stroke = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val dotRadius = 2.15.dp.toPx()
        onDrawBehind {
            drawPath(contour, ink, style = stroke)
            if (locator) drawCircle(ink, radius = dotRadius, center = origin)
        }
    })
}

@Composable
private fun HomeListeningWallValue(
    number: Int,
    style: TextStyle,
    modifier: Modifier = Modifier,
    suffix: Char? = null,
) {
    val digits = number.toString()
    Box(modifier.clearAndSetSemantics { text = AnnotatedString(digits + (suffix ?: "")) },
        contentAlignment = Alignment.CenterEnd) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            digits.forEachIndexed { index, digit ->
                // From the units column so a carry keeps the columns it already has.
                key(digits.lastIndex - index) {
                    HomeListeningWallRollingGlyph(HomeWallRollingGlyph(digit, number), style)
                }
            }
            if (suffix != null) HomeListeningWallRollingGlyph(HomeWallRollingGlyph(suffix, number), style)
        }
    }
}

private data class HomeWallRollingGlyph(val glyph: Char, val number: Int)

@Composable
private fun HomeListeningWallRollingGlyph(value: HomeWallRollingGlyph, style: TextStyle) {
    val motion = LocalSongMotion.current
    AnimatedContent(
        targetState = value,
        modifier = Modifier.clipToBounds(),
        contentAlignment = Alignment.Center,
        contentKey = { it.glyph },
        transitionSpec = {
            val step = targetState.number.compareTo(initialState.number).let { if (it == 0) 1 else it }
            (slideInVertically(motion.response(165)) { (it * .48f * step).roundToInt() } +
                fadeIn(motion.optical(105)) +
                scaleIn(homeWallHeaderScaleSpec(motion), initialScale = HomeWallHeaderEntranceScale))
                .togetherWith(slideOutVertically(motion.response(140)) { (-it * .48f * step).roundToInt() } +
                    fadeOut(motion.optical(80))).using(null)
        },
        label = "homeListeningWallRollingGlyph",
    ) { glyph ->
        Text(glyph.glyph.toString(), style = style, maxLines = 1, softWrap = false)
    }
}

internal fun homeWallHeaderScaleSpec(motion: SongMotionScheme): FiniteAnimationSpec<Float> =
    motion.spatialSpring(dampingRatio = .63f, stiffness = 980f)

@Composable
private fun HomeArchiveWeekColumn(
    week: LocalDate, today: LocalDate, selectedDate: LocalDate?, cache: HomeArchiveCoverCache,
    heatSide: Float, decodeSide: Float, itemPitch: Int, rowPitch: Float, headerHeight: Float, gridHeight: Float,
    movingCoversOwnSource: Boolean, artworkOwner: State<Boolean>?, wallAlpha: () -> Float,
    batchBlankBackgrounds: Boolean,
    interactive: Boolean, monthInput: State<Boolean>?, registerSource: Boolean, viewport: Rect,
    onDate: (LocalDate) -> Unit, onBounds: (String, Rect) -> Unit,
) {
    val density = LocalDensity.current
    val artworkStore = LocalArchiveCalendarArtwork.current
    val dates = remember(week) { List(7) { week.plusDays(it.toLong()) } }
    val blankRows = if (batchBlankBackgrounds) dates.indices.fold(0) { rows, row ->
        val value = dates[row]
        if (value != selectedDate && cache.covers[value]?.reference == null) rows or (1 shl row) else rows
    } else 0
    val blankBackgrounds = if (blankRows == 0) Modifier else {
        val ink = MaterialTheme.colorScheme.onSurface
        Modifier.drawBehind {
            val side = heatSide.toDp().roundToPx().toFloat()
            val radius = CornerRadius(4.dp.toPx().coerceAtMost(side * .5f))
            val alpha = wallAlpha().coerceIn(0f, 1f)
            dates.forEachIndexed { row, value ->
                if ((blankRows and (1 shl row)) != 0) {
                    val top = (headerHeight + row * rowPitch).roundToInt().toFloat()
                    drawRoundRect(ink.copy(alpha = (if (value > today) .018f else .045f) * alpha),
                        Offset(0f, top), Size(side, side), radius)
                }
            }
        }
    }
    val labelMonth = remember(week) {
        val end = week.plusDays(6)
        when {
            week.dayOfMonth == 1 -> week.monthValue
            end.month != week.month -> end.monthValue
            else -> null
        }
    }
    Box(Modifier.width(with(density) { itemPitch.toDp() }).height(with(density) { gridHeight.toDp() }).then(blankBackgrounds)
        .then(if (monthInput == null && !interactive) Modifier.clearAndSetSemantics {} else Modifier)) {
        if (labelMonth != null) Text(labelMonth.toString() + "月",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.graphicsLayer { alpha = wallAlpha() })
        dates.forEachIndexed { row, value ->
            key(value) {
                val reference = cache.covers[value]?.reference
                // Read shared artwork readiness only when this row is transferring its cover ownership.
                val hidden = movingCoversOwnSource && (
                    reference == null || value > today || reference.metadata.coverUri.isNullOrBlank() ||
                        artworkStore?.isSettled(calendarArtworkKey(reference, decodeSide)) == true
                    )
                val artworkAlpha = if (artworkOwner != null && reference != null && value <= today) {
                    val artworkKey = remember(reference, decodeSide) { calendarArtworkKey(reference, decodeSide) }
                    remember(artworkOwner, artworkStore, artworkKey) {
                        {
                            if (!artworkOwner.value && (artworkKey.coverUri.isNullOrBlank() ||
                                    artworkStore?.isSettled(artworkKey) == true)) 0f else 1f
                        }
                    }
                } else null
                val batchedBackground = (blankRows and (1 shl row)) != 0
                val top = (headerHeight + row * rowPitch).roundToInt()
                val placement = if (batchedBackground) Modifier.offset(y = with(density) { top.toDp() })
                    else Modifier.offset { IntOffset(0, top) }
                HomeArchiveCalendarTile(value, today, value == selectedDate, reference,
                    covered = value in cache.coveredDays, fraction = 0f, side = heatSide, decodeSide = decodeSide,
                    alpha = if (hidden) 0f else 1f, artworkAlpha = artworkAlpha, backgroundAlpha = wallAlpha,
                    backgroundPaintedByWeek = batchedBackground,
                    showDate = false, dateAlpha = 0f,
                    interactive = interactive && !hidden, monthInput = monthInput, sourceEnabled = !hidden && registerSource,
                    viewport = viewport, onClick = { onDate(value) }, onLongClick = null, onBounds = onBounds,
                    modifier = placement)
            }
        }
    }
}

@Composable
private fun BoxScope.HomeArchiveCalendarReadError(
    loading: Boolean, error: String?, onRetry: () -> Unit, active: Boolean, alpha: () -> Float,
) {
    if (error == null || loading) return
    TextButton(onRetry, enabled = active,
        modifier = Modifier.align(Alignment.BottomEnd).graphicsLayer { this.alpha = alpha() }
            .then(if (!active) Modifier.clearAndSetSemantics {} else Modifier)) {
        Text("封面读取失败 · 重试", color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)
    }
}

internal fun homeWallDateDecorationCanReachViewport(
    sourceX: Float, targetX: Float, sourceSide: Float, targetSide: Float, width: Float, margin: Float,
): Boolean {
    // Both edges are linear from the start of the fade to the week endpoint.
    val fadeStartX = sourceX + (targetX - sourceX) * ArchiveMovingDateFadeStart
    val fadeStartSide = sourceSide + (targetSide - sourceSide) * ArchiveMovingDateFadeStart
    return minOf(fadeStartX, targetX) <= width + margin &&
        maxOf(fadeStartX + fadeStartSide, targetX + targetSide) >= -margin
}

internal fun homeWallRetainedCoverIndices(month: IntRange, week: IntRange): IntRange? {
    if (month.isEmpty() || week.isEmpty() || month.first > week.last + 1 || week.first > month.last + 1) return null
    // The viewport's fractional index boundaries are ratios of affine functions with
    // positive denominators. Intermediate ranges lie within the two endpoint ranges.
    return minOf(month.first, week.first)..maxOf(month.last, week.last)
}

private fun homeWallCoverViewportIndices(
    origin: Float, side: Float, stride: Float, width: Float, weekCount: Int,
): IntRange {
    val first = (floor((-side - origin) / stride).toInt() - 1).coerceAtLeast(0)
    val last = (ceil((width - origin) / stride).toInt() + 1).coerceAtMost(weekCount - 1)
    return first..last
}

private data class HomeArchiveFlowRowRange(val retained: IntRange?, val visible: IntRange)

private class HomeArchiveFlowExit(
    val firstWeek: LocalDate,
    val today: LocalDate,
    val date: LocalDate,
    val cache: HomeArchiveCoverCache,
    val rows: List<HomeArchiveFlowRowRange>,
)

private class HomeArchiveFlowExitSlot {
    var lastActive: HomeArchiveFlowExit? = null
}

/** Every date has a place on the day track, including weeks travelling out of the viewport. */
@Composable
private fun HomeArchiveFlowCovers(
    swipe: ArchiveWeekSwipeState, today: LocalDate, date: LocalDate, cache: HomeArchiveCoverCache,
    wall: LazyListState, firstWeek: LocalDate, weekCount: Int, progress: () -> Float,
    horizontalProgress: (Float) -> Float, monthOwnsCovers: State<Boolean>,
    width: Float, labelWidth: Float, headerHeight: Float, itemPitch: Int, rowPitch: Float, heatSide: Float,
    coverPitch: Float, coverSide: Float, movingShape: ArchiveCalendarMovingShape,
    retainArtwork: Boolean, limitOffscreenDates: Boolean, showMovingScene: Boolean,
    preparedRows: Int, exitRows: IntState?, preparingWeekIndex: Int?,
) {
    val exitSlot = if (exitRows != null) remember { HomeArchiveFlowExitSlot() } else null
    // Read the countdown in this subtree so removing a row does not recompose the whole calendar.
    val exit = if (showMovingScene) null else exitSlot?.lastActive
    val remainingRows = if (exit != null) exitRows?.intValue ?: 0 else 0
    val rowCount = if (showMovingScene) HomeWallWeekdayCount else maxOf(preparedRows, remainingRows)
    val hasLiveRows = showMovingScene || preparedRows > 0
    val pageWidth = (coverPitch * 7f).roundToInt().coerceAtLeast(1)
    val showDateDetails = remember(progress) {
        derivedStateOf(structuralEqualityPolicy()) { progress() > ArchiveMovingDateFadeStart }
    }.value
    val visibleRangeState = remember(wall, swipe, progress, horizontalProgress, pageWidth, width, labelWidth,
        itemPitch, heatSide, coverSide, coverPitch, weekCount) {
        derivedStateOf {
            // Recompose only when a complete date enters or leaves; pixels remain layer state.
            val sourceOrigin = labelWidth - wall.firstVisibleItemIndex * itemPitch - wall.firstVisibleItemScrollOffset
            val trackOrigin = swipe.flowOffset(0, pageWidth)
            val q = progress()
            val horizontal = horizontalProgress(q)
            val side = heatSide + (coverSide - heatSide) * q
            val stride = itemPitch * (1f - horizontal) + pageWidth * horizontal
            List(7) { row ->
                val targetInset = row * coverPitch + (coverPitch - coverSide) / 2f
                val origin = sourceOrigin * (1f - horizontal) + (targetInset + trackOrigin) * horizontal
                homeWallCoverViewportIndices(origin, side, stride, width, weekCount)
            }
        }
    }
    val retainedRanges = if (retainArtwork && hasLiveRows) {
        remember(wall, swipe, pageWidth, width, labelWidth, itemPitch, heatSide, coverSide, coverPitch, weekCount,
            preparingWeekIndex) {
            derivedStateOf(structuralEqualityPolicy()) {
                val sourceOrigin = labelWidth - wall.firstVisibleItemIndex * itemPitch - wall.firstVisibleItemScrollOffset
                val source = homeWallCoverViewportIndices(sourceOrigin, heatSide, itemPitch.toFloat(), width, weekCount)
                // A folded pager may still be anchored to the previously opened week.
                // Preparation only estimates the node range. Actual layers use native presentation.
                val trackOrigin = preparingWeekIndex?.let { -it * pageWidth.toFloat() } ?: swipe.flowOffset(0, pageWidth)
                List(HomeWallWeekdayCount) { row ->
                    val targetInset = row * coverPitch + (coverPitch - coverSide) / 2f
                    val target = homeWallCoverViewportIndices(targetInset + trackOrigin, coverSide, pageWidth.toFloat(),
                        width, weekCount)
                    homeWallRetainedCoverIndices(source, target)
                }
            }
        }.value
    } else null
    val decorationIndices = if (limitOffscreenDates && showDateDetails) {
        remember(visibleRangeState, wall, swipe, pageWidth, width, labelWidth, itemPitch, heatSide, coverSide, coverPitch) {
            derivedStateOf(structuralEqualityPolicy()) {
                // Paging or realigning changes the tracks underneath the motion. Keep their full decoration range.
                if (swipe.aligning || swipe.pager.isScrollInProgress || wall.isScrollInProgress) null else {
                    val firstMonthIndex = wall.firstVisibleItemIndex
                    val monthOffset = wall.firstVisibleItemScrollOffset
                    visibleRangeState.value.mapIndexed { row, indices ->
                        val targetInset = row * coverPitch + (coverPitch - coverSide) / 2f
                        indices.filter { index ->
                            homeWallDateDecorationCanReachViewport(
                                sourceX = labelWidth + (index - firstMonthIndex) * itemPitch - monthOffset,
                                targetX = targetInset + swipe.flowOffset(index, pageWidth),
                                sourceSide = heatSide, targetSide = coverSide, width = width, margin = coverPitch,
                            )
                        }
                    }
                }
            }
        }.value
    } else null
    fun liveRangeFor(row: Int): HomeArchiveFlowRowRange {
        val retained = retainedRanges?.get(row)
        val visible = if (retained == null || showDateDetails) visibleRangeState.value[row] else IntRange.EMPTY
        return HomeArchiveFlowRowRange(retained, visible)
    }
    val mounts = if (exitRows != null && showMovingScene) List(HomeWallWeekdayCount, ::liveRangeFor) else null
    if (mounts != null && exitSlot != null) {
        SideEffect {
            val old = exitSlot.lastActive
            if (old == null || old.firstWeek != firstWeek || old.today != today || old.date != date ||
                old.cache !== cache || old.rows != mounts) {
                exitSlot.lastActive = HomeArchiveFlowExit(firstWeek, today, date, cache, mounts)
            }
        }
    } else if (remainingRows == 0 && exitSlot?.lastActive != null) {
        // An armed month may keep prepared rows mounted after the last retired row leaves.
        SideEffect { exitSlot.lastActive = null }
    }
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}) {
        repeat(rowCount) { row ->
            val targetInset = row * coverPitch + (coverPitch - coverSide) / 2f
            // A new preparation owns each row as it arrives. Other hidden rows still retire in
            // their last active ranges, even if the native pager's frozen offsets were cleared.
            val fromExit = exit.takeIf { row >= preparedRows && row < remainingRows }
            val range = fromExit?.rows?.get(row) ?: mounts?.get(row) ?: liveRangeFor(row)
            val retained = range.retained
            val liveRange = range.visible
            val useLiveRange = retained != null
            val rowFirstWeek = fromExit?.firstWeek ?: firstWeek
            val rowToday = fromExit?.today ?: today
            val rowDate = fromExit?.date ?: date
            val rowCache = fromExit?.cache ?: cache
            for (index in retained ?: liveRange) {
                val week = rowFirstWeek.plusWeeks(index.toLong())
                val value = week.plusDays(row.toLong())
                val reference = rowCache.covers[value]?.reference
                val decorate = fromExit == null && showDateDetails && (decorationIndices?.get(row)?.contains(index) != false) &&
                    (retained == null || index in liveRange)
                // Keep the original artwork range, including dates whose details stay outside the clip.
                if (!decorate && (reference == null || value > rowToday)) continue
                key(value) {
                    ArchiveCalendarMovingTile(value, rowToday, rowDate, reference,
                        covered = value in rowCache.coveredDays, sourceSide = heatSide, decodeSide = coverSide,
                        progress = progress, interactive = false,
                        sourceEnabled = false, viewport = Rect.Zero, onClick = {}, onLongClick = null,
                        onBounds = noHomeArchiveTrackBounds,
                        visible = remember(monthOwnsCovers, useLiveRange, visibleRangeState, row, index, swipe, value) {
                            {
                                !monthOwnsCovers.value && (!useLiveRange || index in visibleRangeState.value[row]) &&
                                    !swipe.nativeOwnsCover(index, value)
                            }
                        },
                        showSelectionBorder = false,
                        sharedShape = movingShape,
                        showDateDetails = decorate,
                        retainLayerModifiers = retainArtwork,
                        position = remember(progress, horizontalProgress, labelWidth, index, wall, itemPitch, targetInset,
                            swipe, pageWidth, headerHeight, row, rowPitch) {
                            {
                                val q = progress()
                                val sourceX = labelWidth + (index - wall.firstVisibleItemIndex) * itemPitch -
                                    wall.firstVisibleItemScrollOffset
                                val targetX = targetInset + swipe.flowOffset(index, pageWidth)
                                translationX = sourceX + (targetX - sourceX) * horizontalProgress(q)
                                translationY = headerHeight + row * rowPitch * (1f - q)
                            }
                        })
                }
            }
        }
    }
}

@Composable
private fun HomeArchiveWeekOverlay(
    swipe: ArchiveWeekSwipeState, today: LocalDate, date: LocalDate, cache: HomeArchiveCoverCache,
    wall: LazyListState, firstWeek: LocalDate, progress: () -> Float, horizontalProgress: (Float) -> Float, ownsSource: Boolean,
    expanded: Boolean, active: Boolean, allExpanded: Boolean,
    labelWidth: Float, headerHeight: Float, itemPitch: Int, rowPitch: Float, heatSide: Float,
    coverPitch: Float, coverSide: Float, viewport: Rect, onDate: (LocalDate) -> Unit,
    canPlayDay: Boolean, dayShowsPause: State<Boolean>, replayOpener: String, onPlayDay: (LocalDate) -> Unit,
    onOpenTrack: (MusicArchiveTrackReference, String) -> Unit, registerTrackOrigins: Boolean,
    onBounds: (String, Rect) -> Unit, movingShape: ArchiveCalendarMovingShape, retainLayerModifiers: Boolean,
) {
    val surfaceSource = LocalSurfaceSource.current
    val containment = rememberHomeWallScrollContainment(swipe.pager, expanded && allExpanded)
    ArchiveWeekSwipeViewport(swipe, expanded, active, Modifier.fillMaxSize(), containment,
        directPaint = retainLayerModifiers) { week, ownsInput ->
        if (!ownsSource) return@ArchiveWeekSwipeViewport
        val index = ChronoUnit.WEEKS.between(firstWeek, week).toInt()
        if (retainLayerModifiers) {
            // The seven native cover slots enter and leave the Home pager together.
            DisposableEffect(swipe, index) {
                val token = swipe.attachNativePage(index)
                onDispose { swipe.detachNativePage(index, token) }
            }
        }
        repeat(7) { row ->
            val value = week.plusDays(row.toLong())
            key(value) {
                if (!retainLayerModifiers) {
                    DisposableEffect(swipe, index, value) {
                        val token = swipe.attachNativeCover(index, value)
                        onDispose { swipe.detachNativeCover(index, value, token) }
                    }
                }
                val reference = cache.covers[value]?.reference
                val interactive = active && expanded && ownsInput
                val selectedDay = value == date
                val canReplay = interactive && allExpanded && selectedDay && value <= today && canPlayDay
                val visible = remember(swipe, index, value) { { swipe.nativeOwnsCover(index, value) } }
                val onLongClick = reference?.let {
                    { if (!retainLayerModifiers || swipe.ownsInput(index)) onOpenTrack(it, "calendar:$value") }
                }
                val position = remember(progress, horizontalProgress, row, coverPitch, coverSide, swipe, index, headerHeight,
                    labelWidth, wall, itemPitch, rowPitch) {
                    val place: GraphicsLayerScope.() -> Unit = {
                        val q = progress()
                        val targetX = row * coverPitch + (coverPitch - coverSide) / 2f
                        val pageX = swipe.layoutOffset(index, (coverPitch * 7f).roundToInt())
                        val shownX = swipe.presentationOffset(index) ?: 0f
                        if (q == 1f) {
                            translationX = targetX + shownX - pageX
                            translationY = headerHeight
                        } else {
                            val sourceX = labelWidth + (index - wall.firstVisibleItemIndex) * itemPitch - wall.firstVisibleItemScrollOffset
                            val sourceY = headerHeight + row * rowPitch
                            translationX = sourceX + (targetX + shownX - sourceX) * horizontalProgress(q) - pageX
                            translationY = sourceY + (headerHeight - sourceY) * q
                        }
                    }
                    place
                }
                // Keep the genuine cover's layout and its transformed bounds. When the
                // play action takes over this date, it also owns the date's accessibility node.
                Box(Modifier.fillMaxSize().then(if (canReplay) Modifier.clearAndSetSemantics {} else Modifier)) {
                    ArchiveCalendarMovingTile(value, today, date, reference,
                        covered = value in cache.coveredDays, sourceSide = heatSide, decodeSide = coverSide,
                        progress = progress, interactive = interactive && !canReplay,
                        sourceEnabled = registerTrackOrigins && (!expanded || ownsInput), viewport = viewport,
                        onClick = { if (!retainLayerModifiers || swipe.ownsInput(index)) onDate(value) },
                        onLongClick = onLongClick, onBounds = onBounds, visible = visible, position = position,
                        showSelectionBorder = false, replayOpener = replayOpener.takeIf { canReplay }, sharedShape = movingShape,
                        retainLayerModifiers = retainLayerModifiers)
                }
                if (canReplay) HomeWallWeekReplayInput(
                    value, heatSide, coverSide, progress, position, dayShowsPause.value,
                    onPlay = {
                        if (swipe.ownsInput(index) && visible()) {
                            surfaceSource.returnAnchor(replayOpener)?.let { anchor ->
                                surfaceSource.recordAnchor(anchor) { surfaceSource.returnAnchor(replayOpener) }
                            }
                            onPlayDay(value)
                        }
                    },
                    onLongClick = onLongClick?.let { action -> { if (swipe.ownsInput(index) && visible()) action() } },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeWallWeekReplayInput(
    date: LocalDate, heatSide: Float, coverSide: Float, progress: () -> Float,
    position: GraphicsLayerScope.() -> Unit, showsPause: Boolean,
    onPlay: () -> Unit, onLongClick: (() -> Unit)?,
) {
    val density = LocalDensity.current
    val decode = coverSide.roundToInt().coerceAtLeast(1)
    val input = Modifier.combinedClickable(
        role = Role.Button, onClickLabel = if (showsPause) "暂停当天回听" else "播放当天听过的歌曲",
        onClick = onPlay, onLongClick = onLongClick,
    ).semantics {
        selected = true
        contentDescription = date.toString()
    }.testTag("home_listening_wall_play_day")
    Box(Modifier.size(with(density) { decode.toDp() }).graphicsLayer {
        val q = progress()
        position()
        val resize = (heatSide + (coverSide - heatSide) * q).coerceAtLeast(1f) / decode
        scaleX = resize
        scaleY = resize
        transformOrigin = TransformOrigin(0f, 0f)
    }.then(input))
}

internal fun homeWallReplayIconAlpha(progress: Float): Float {
    val eased = ((progress - .06f) / .40f).coerceIn(0f, 1f)
    return eased * eased * (3f - 2f * eased)
}

internal fun homeWallSelectionBreath(phase: Float): Float =
    .5f - .5f * cos((phase * (4.0 * PI)).toFloat())

/** One selected-day rim follows the artwork geometry independently of its painter handoff. */
@Composable
private fun HomeWallSelectedDayVisual(
    swipe: ArchiveWeekSwipeState, wall: LazyListState, selectedWeek: Int, selectedRow: Int,
    progress: () -> Float, horizontalProgress: (Float) -> Float, width: Float, labelWidth: Float, headerHeight: Float, itemPitch: Int,
    rowPitch: Float, heatSide: Float, coverPitch: Float, coverSide: Float, viewport: Rect,
    active: Boolean, showReplay: Boolean, dayShowsPause: State<Boolean>, modifier: Modifier,
) {
    val density = LocalDensity.current
    val windowBottom = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val animationsEnabled = LocalSongMotion.current.animationsEnabled
    val pageWidth = (coverPitch * 7f).roundToInt().coerceAtLeast(1)
    val targetInset = selectedRow * coverPitch + (coverPitch - coverSide) / 2f
    val topLeft = remember(swipe, wall, selectedWeek, selectedRow, labelWidth, headerHeight,
        itemPitch, rowPitch, pageWidth, targetInset, horizontalProgress) {
        { q: Float ->
            val sourceX = labelWidth + (selectedWeek - wall.firstVisibleItemIndex) * itemPitch -
                wall.firstVisibleItemScrollOffset
            val targetX = targetInset + swipe.flowOffset(selectedWeek, pageWidth)
            Offset(sourceX + (targetX - sourceX) * horizontalProgress(q), headerHeight + selectedRow * rowPitch * (1f - q))
        }
    }
    val isVisible by remember(topLeft, viewport, width, windowBottom, labelWidth, heatSide, coverSide, progress) {
        derivedStateOf {
            val q = progress()
            val origin = topLeft(q)
            val side = heatSide + (coverSide - heatSide) * q
            origin.x + side > labelWidth * (1f - q) && origin.x < width &&
                viewport.top + origin.y < windowBottom && viewport.top + origin.y + side > 0f
        }
    }
    val phase = rememberTimelineAmbientPhase(active && isVisible)
    val decodeSide = coverSide.roundToInt().coerceAtLeast(1)
    val prism = remember { Brush.sweepGradient(homeWallSelectionColors) }
    val paintRim: DrawScope.(Float, Float) -> Unit = { q, scale ->
        val breath = if (animationsEnabled) homeWallSelectionBreath(phase.value) else .5f
        val radius = (4f + 6f * q).dp.toPx() / scale
        val stroke = (1.45f + .75f * q).dp.toPx() / scale
        val halo = stroke + (1f + 1.25f * breath).dp.toPx() / scale
        val haloInset = halo / 2f
        drawRoundRect(prism, Offset(haloInset, haloInset),
            Size((size.width - halo).coerceAtLeast(0f), (size.height - halo).coerceAtLeast(0f)),
            CornerRadius((radius - haloInset).coerceAtLeast(0f)), alpha = .10f + .22f * breath,
            style = Stroke(halo))
        val inset = stroke / 2f
        drawRoundRect(prism, Offset(inset, inset),
            Size((size.width - stroke).coerceAtLeast(0f), (size.height - stroke).coerceAtLeast(0f)),
            CornerRadius((radius - inset).coerceAtLeast(0f)), alpha = .76f + .24f * breath,
            style = Stroke(stroke))
    }
    val selectedRim = LocalRootArchiveSelectedRim.current
    var originReporter: Modifier = Modifier
    val attachedRim = if (selectedRim != null) {
        var grid by remember { mutableStateOf<ArchiveRimGeometry?>(null) }
        val currentPose by rememberUpdatedState<() -> ArchiveRimPose?> {
            if (!active || !animationsEnabled || !isVisible || wall.isScrollInProgress) null else {
                val q = progress()
                when {
                    q == 0f && (!showReplay || homeWallReplayIconAlpha(q) == 0f) ->
                        ArchiveRimPose(topLeft(0f), heatSide.coerceAtLeast(1f), labelWidth, width, decodeSide, 0f)
                    q >= 0.999f && !swipe.pager.isScrollInProgress && swipe.pager.currentPageOffsetFraction == 0f ->
                        ArchiveRimPose(topLeft(1f), coverSide.coerceAtLeast(1f), 0f, width, decodeSide, 1f)
                    else -> null
                }
            }
        }
        val currentPaint by rememberUpdatedState(paintRim)
        val attached = remember(selectedRim) {
            ArchiveRimDrawing({ grid }, { currentPose() }) { q, scale -> currentPaint(this, q, scale) }
        }
        DisposableEffect(selectedRim, attached) {
            selectedRim.selectedRim = attached
            onDispose { if (selectedRim.selectedRim === attached) selectedRim.selectedRim = null }
        }
        val rimBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
        DisposableEffect(rimBodyActivity, selectedRim, attached) {
            val unregister = rimBodyActivity?.registerBusySource {
                active && animationsEnabled && isVisible && selectedRim.projection?.rim !== attached
            }
            onDispose { unregister?.invoke() }
        }
        originReporter = Modifier.onGloballyPositioned { grid = archiveRimGeometry(it) }
        attached
    } else null
    Box(modifier.then(originReporter).clearAndSetSemantics {}.drawWithContent {
        // The month clips under the weekday gutter; its edge opens with the date track.
        clipRect(left = labelWidth * (1f - progress())) { this@drawWithContent.drawContent() }
    }) {
        Box(Modifier.size(with(density) { decodeSide.toDp() }).graphicsLayer {
            val q = progress()
            val origin = topLeft(q)
            translationX = origin.x
            translationY = origin.y
            val scale = (heatSide + (coverSide - heatSide) * q).coerceAtLeast(1f) / decodeSide
            scaleX = scale
            scaleY = scale
            transformOrigin = TransformOrigin(0f, 0f)
        }.drawWithCache {
            onDrawBehind {
                if (attachedRim == null || selectedRim?.projection?.rim !== attachedRim) {
                    val q = progress()
                    val scale = (heatSide + (coverSide - heatSide) * q).coerceAtLeast(1f) / decodeSide
                    paintRim(this, q, scale)
                }
            }
        }) {
            if (showReplay) {
                HomeWallPearlIcon(if (dayShowsPause.value) R.drawable.soft_liquid_pause else R.drawable.soft_liquid_play,
                    Modifier.align(Alignment.BottomStart).padding(start = 5.dp, bottom = 4.dp)
                        .size(12.dp).graphicsLayer { alpha = homeWallReplayIconAlpha(progress()) })
            }
        }
    }
}

private val ArchiveTileDateBadgeShape = RoundedCornerShape(4.dp)
private val ArchiveTileDateScrimBrush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .62f)))

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeArchiveCalendarTile(
    value: LocalDate, today: LocalDate, selectedDay: Boolean, reference: MusicArchiveTrackReference?,
    covered: Boolean, fraction: Float, side: Float, decodeSide: Float, alpha: Float, showDate: Boolean, dateAlpha: Float,
    artworkAlpha: (() -> Float)? = null,
    backgroundAlpha: () -> Float = { alpha },
    backgroundPaintedByWeek: Boolean = false,
    interactive: Boolean, monthInput: State<Boolean>?, sourceEnabled: Boolean, viewport: Rect,
    onClick: () -> Unit, onLongClick: (() -> Unit)?, onBounds: (String, Rect) -> Unit, modifier: Modifier,
) {
    val density = LocalDensity.current
    val ink = MaterialTheme.colorScheme.onSurface
    val future = value > today
    val radius = lerp(4.dp, 10.dp, fraction)
    val shape = remember(radius) { RoundedCornerShape(radius) }
    val sourceKey = remember(reference, value) { reference?.let { archiveReferenceKey(it, "calendar:$value") } }
    fun report(bounds: Rect) {
        if (sourceEnabled && covered && sourceKey != null && alpha > .001f &&
            bounds.right > viewport.left && bounds.left < viewport.right &&
            bounds.bottom > viewport.top && bounds.top < viewport.bottom) onBounds(sourceKey, bounds)
    }
    val sourceGeometry = if (sourceEnabled && covered && sourceKey != null) {
        // Only a participating real cover publishes an origin for a detail card.
        val coordinates = remember(sourceKey) { arrayOfNulls<LayoutCoordinates>(1) }
        SideEffect {
            if (sourceEnabled && alpha > .001f)
                coordinates[0]?.takeIf { it.isAttached }?.let { report(it.boundsInWindow()) }
        }
        Modifier.onGloballyPositioned {
            coordinates[0] = it
            if (sourceEnabled && alpha > .001f) report(it.boundsInWindow())
        }
    } else Modifier
    val hasHiddenIdentity = reference?.let {
        LocalArchiveHiddenSources.current[it.accountScopeKey to it.trackKey].orEmpty().isNotEmpty()
    } == true
    val identity = if (covered && reference != null && (sourceEnabled || hasHiddenIdentity))
        Modifier.archiveIdentity(reference, ::report) else Modifier
    val paint = if (backgroundPaintedByWeek) {
        // Compose also uses the clip for rounded hit testing. Keep it on interactive cells.
        if (interactive && !future) Modifier.clip(shape) else Modifier
    } else Modifier.clip(shape).drawBehind {
        drawRect(ink.copy(alpha = (if (future) .018f else .045f) * backgroundAlpha().coerceIn(0f, 1f)))
    }
    val description = Modifier.semantics {
            selected = selectedDay
            contentDescription = buildString {
                append(value)
                if (future) append("，尚未到来")
                else if (!covered) append("，读取中")
                else if (reference == null) append("，暂无聆听封面")
                if (reference != null) append("，" + reference.metadata.title)
            }
        }.testTag("archive_calendar_day_$value").then(identity)
    HomeArchiveCalendarTileSurface(
        modifier.then(sourceGeometry).size(with(density) { side.toDp() }).then(paint),
        description, interactive, monthInput, future, onClick, onLongClick,
    ) {
        if (reference != null && !future) {
            val decode = decodeSide.roundToInt().coerceAtLeast(1)
            val display = side.roundToInt().coerceAtLeast(1)
            val scale = display.toFloat() / decode
            // The resize already has a layer. Add the outer opacity layer only for a handoff.
            val opacityLayer = if (alpha == 1f) Modifier else Modifier.graphicsLayer { this.alpha = alpha }
            val artworkPlacement = remember(display, decode, artworkAlpha) {
                Modifier.layout { measurable, _ ->
                    val artwork = measurable.measure(Constraints.fixed(decode, decode))
                    layout(display, display) {
                        artwork.placeWithLayer(0, 0) {
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0f)
                            this.alpha = artworkAlpha?.invoke() ?: 1f
                        }
                    }
                }
            }
            ArchiveCalendarArtwork(reference, decodeSide, artworkPlacement.then(opacityLayer)
                .testTag(if (showDate) "archive_week_cover_$value" else "archive_wall_cover_$value"),
                cornerRadius = radius / scale)
        }
        if (showDate) {
            val hasArtwork = reference != null && !future
            if (hasArtwork) Box(Modifier.align(Alignment.BottomEnd).width(24.dp).height(18.dp)
                .graphicsLayer { this.alpha = dateAlpha * alpha }.clip(ArchiveTileDateBadgeShape)
                .background(ArchiveTileDateScrimBrush))
            Text(value.dayOfMonth.toString(), color = if (hasArtwork) Color.White else ink,
                fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.labelSmall, fontSize = 10.sp, lineHeight = 12.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 4.dp, bottom = 3.dp)
                    .graphicsLayer { this.alpha = dateAlpha * alpha })
            if (!covered && !future) CircularProgressIndicator(Modifier.align(Alignment.Center).size(14.dp)
                .graphicsLayer { this.alpha = dateAlpha * alpha },
                color = ink, strokeWidth = 1.5.dp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeArchiveCalendarTileSurface(
    modifier: Modifier,
    description: Modifier,
    interactive: Boolean,
    monthInput: State<Boolean>?,
    future: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    content: @Composable BoxScope.() -> Unit,
) {
    // Disable the whole month at once. Only this host reads the flag for each cell's hit target.
    val input = when {
        future || !(monthInput?.value ?: interactive) -> Modifier
        monthInput != null -> Modifier.dateClickable(role = Role.Button) { if (monthInput.value) onClick() }
        else -> Modifier.combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongClick)
    }
    Box(modifier.then(input).then(description), content = content)
}
