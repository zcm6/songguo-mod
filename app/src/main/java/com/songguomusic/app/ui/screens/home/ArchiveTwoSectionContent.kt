package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.ui.components.chrome.LocalRootArchiveSelectedRim
import com.songguomusic.app.ui.motion.LocalRootArchiveRetentionSlot
import com.songguomusic.app.ui.motion.RegisterRootArchiveReadiness
import com.songguomusic.app.ui.motion.RootArchiveRetentionSlot

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.songguomusic.app.data.listening.ListeningHistoryQuery
import com.songguomusic.app.data.listening.ListeningHistoryDaySummary
import com.songguomusic.app.data.listening.accountKey as listeningAccountKey
import com.songguomusic.app.data.listening.trackKey as listeningTrackKey
import com.songguomusic.app.data.musicarchive.MusicArchiveTrack
import com.songguomusic.app.data.musicarchive.MusicArchiveDay
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.data.prefs.DailyHeartHistory
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.referenceCardContentAlpha
import com.songguomusic.app.ui.theme.SongText as Text
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect

private const val ArchiveWallDayRecords = "archive_wall_day_records"

@Composable
internal fun ArchiveRecordsContent(
    state: MusicArchiveState,
    history: ListeningHistoryDetailState,
    actions: MusicArchiveActions,
    historyActions: ArchiveHistoryActions,
    glassColor: androidx.compose.ui.graphics.Color,
    isPageActive: Boolean,
    contentBottomPadding: Dp,
    browseBottomPadding: (() -> Dp)? = null,
    onScrollAtTopChanged: (Boolean) -> Unit,
    ownsBack: Boolean,
    listeningWallViewModel: HomeListeningWallViewModel,
) {
    val archiveSlot = LocalRootArchiveRetentionSlot.current
    val palette = animateListeningCardPalette(
        remember(glassColor) { deriveAmbientCollectionPalette(glassColor) },
        animate = isPageActive,
    )
    val density = LocalDensity.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val recordsScroll = rememberLazyListState()
    val searchScroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val details = remember { ArchiveDetailController() }
    val pageBoundsRef = remember { arrayOf(Rect.Zero) }
    val rootWindowOffsetRef = remember { arrayOf(Offset.Zero) }
    val anchors = remember { mutableMapOf<String, Rect>() }
    val currentAtTop by rememberUpdatedState(onScrollAtTopChanged)
    var monthText by rememberSaveable { mutableStateOf(state.month.toString()) }
    var dateText by rememberSaveable { mutableStateOf((history.date ?: state.today).toString()) }
    val month = runCatching { YearMonth.parse(monthText) }.getOrDefault(YearMonth.from(state.today))
    val date = runCatching { LocalDate.parse(dateText) }.getOrDefault(state.today)
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val searchMotion = remember { ArchiveSearchMotion(if (searchOpen) 1f else 0f) }
    val rootBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
    DisposableEffect(rootBodyActivity, recordsScroll, searchScroll, searchMotion) {
        val unregister = rootBodyActivity?.registerBusySource {
            recordsScroll.isScrollInProgress || searchScroll.isScrollInProgress || searchMotion.progress.isRunning
        }
        onDispose { unregister?.invoke() }
    }
    val searchReveal = remember { { referenceCardContentAlpha(searchMotion.progress.value) } }
    val retainSearchScene by remember { derivedStateOf {
        searchOpen || searchMotion.progress.isRunning || searchMotion.progress.value > 0f
    } }
    val scroll = if (searchOpen) searchScroll else recordsScroll
    var filtersOpen by rememberSaveable { mutableStateOf(false) }
    var keyword by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf<String?>(null) }
    var fromText by rememberSaveable { mutableStateOf("") }
    var toText by rememberSaveable { mutableStateOf("") }
    var confirmDay by rememberSaveable { mutableStateOf(false) }
    var wallReplay by remember { mutableStateOf<Pair<LocalDate, ListeningWallFilter>?>(null) }
    var skipDayReplayPrompt by remember(listeningWallViewModel) { mutableStateOf(false) }
    val calendarWeekMode = rememberSaveable { mutableStateOf(false) }
    var calendarExpanded by calendarWeekMode
    var curveLocateRequest by rememberSaveable { mutableIntStateOf(0) }
    var metricName by rememberSaveable { mutableStateOf(ArchiveListeningMetric.MINUTES.name) }
    val metric = ArchiveListeningMetric.entries.firstOrNull { it.name == metricName } ?: ArchiveListeningMetric.MINUTES
    val motion = LocalSongMotion.current
    val metricMixState = animateFloatAsState(if (metric == ArchiveListeningMetric.SONGS) 1f else 0f,
        motion.spatialSpring(), label = "archiveListeningMetric")
    val metricMix = remember { { metricMixState.value } }
    val from = runCatching { LocalDate.parse(fromText) }.getOrNull()
    val to = runCatching { LocalDate.parse(toText) }.getOrNull()
    val searchValid = (fromText.isBlank() || from != null) && (toText.isBlank() || to != null) &&
        (from == null || to == null || from <= to)
    val hasDetails = details.owner != null
    val wallActive = isPageActive && !searchOpen && !hasDetails
    val selectedRim = LocalRootArchiveSelectedRim.current
    if (selectedRim != null) {
        val settledMonthReady by rememberUpdatedState(
            wallActive && ownsBack && !retainSearchScene && !calendarExpanded && !confirmDay && wallReplay == null,
        )
        DisposableEffect(selectedRim, recordsScroll) {
            val ready = { settledMonthReady && !recordsScroll.isScrollInProgress }
            selectedRim.wallPageReady = ready
            onDispose { if (selectedRim.wallPageReady === ready) selectedRim.wallPageReady = null }
        }
    }
    val wallDate = rememberUpdatedState(date)
    val noCurve = remember { mutableStateOf<YearMonth?>(null) }
    val wallDays = rememberHomeListeningDays(listeningWallViewModel, state.today, wallDate, noCurve, readCurve = false, active = wallActive)
    var wallHearts by remember(listeningWallViewModel) { mutableStateOf<DailyHeartHistory?>(null) }
    val archiveLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(listeningWallViewModel, wallActive, archiveLifecycle) {
        if (wallActive) archiveLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch { listeningWallViewModel.dailyHeartHistory.collect { wallHearts = it } }
            listeningWallViewModel.skipDayReplayPrompt.collect { skipDayReplayPrompt = it }
        }
    }
    val desiredSearch = ListeningHistoryQuery(keyword.trim(), from, to, source)
    var lastSearchHistory by remember { mutableStateOf<ListeningHistoryDetailState?>(null) }
    RegisterRootArchiveReadiness(RootArchiveRetentionSlot.Readiness.Records) {
        !retainSearchScene && !filtersOpen && keyword.isEmpty() && source == null &&
            fromText.isEmpty() && toText.isEmpty() && lastSearchHistory == null &&
            details.sessions.isEmpty() && !confirmDay && wallReplay == null && !calendarExpanded &&
            dateText == state.today.toString() && monthText == YearMonth.from(state.today).toString() &&
            metricName == ArchiveListeningMetric.MINUTES.name && metricMixState.value == 0f &&
            !recordsScroll.isScrollInProgress && recordsScroll.firstVisibleItemIndex == 0 &&
            recordsScroll.firstVisibleItemScrollOffset == 0 && !searchScroll.isScrollInProgress
    }
    val searchHistory = history.takeIf { it.date == null && it.query == desiredSearch }
        ?: lastSearchHistory?.takeIf { it.query == desiredSearch } ?: history
    val searchSnapshotMatches = searchValid && searchHistory.date == null && searchHistory.query == desiredSearch
    val searchRequestReady = history.date == null && history.query == desiredSearch
    SideEffect {
        if (searchOpen && history.date == null && history.query == desiredSearch) lastSearchHistory = history
    }
    val dayDetail = details.sessions.lastOrNull { it.target is ArchiveDetail.Day }
    val dailyVisible = dayDetail != null
    val requestedDay = (dayDetail?.target as? ArchiveDetail.Day)?.date ?: date
    var lastVisibleDay by remember(dailyVisible, state.includeShortListening, state.excludedSources) { mutableStateOf<MusicArchiveDay?>(null) }
    var lastVisibleDaySummary by remember(dailyVisible, state.includeShortListening, state.excludedSources) { mutableStateOf<ListeningHistoryDaySummary?>(null) }
    val dayLoading = requestedDay in state.dailyLoading
    val dayError = state.dailyErrors[requestedDay]
    val dayProjection = archiveDayForDisplay(requestedDay, state.dailyTracks, lastVisibleDay, dayError)
    val displayedDay = dayProjection?.date ?: requestedDay
    val dayMatchesSelection = displayedDay == requestedDay
    val displayedDaySummary = history.summary?.takeIf { it.date == displayedDay }
        ?: lastVisibleDaySummary?.takeIf { it.date == displayedDay }
    SideEffect {
        if (isPageActive && dailyVisible && !searchOpen && dayMatchesSelection && dayProjection != null) {
            lastVisibleDay = dayProjection
            lastVisibleDaySummary = displayedDaySummary
        }
    }
    fun recordAnchor(key: String, bounds: Rect) { anchors[key] = bounds }
    fun sourceAnchor(key: String): Rect = anchors[key]
        ?: Rect(pageBoundsRef[0].center - Offset(24f, 24f), pageBoundsRef[0].center + Offset(24f, 24f))
    fun open(target: ArchiveDetail, key: String, corner: Dp = 24.dp, openingCover: ArchiveDetailCoverCarry? = null) {
        focus.clearFocus()
        keyboard?.hide()
        details.open(target, key, sourceAnchor(key), with(density) { corner.toPx() },
            anchors["$key:title"], anchors["$key:artist"], openingCover)
    }
    fun chooseDate(value: LocalDate) {
        dateText = value.toString()
        monthText = YearMonth.from(value).toString()
        searchOpen = false
        focus.clearFocus()
        keyboard?.hide()
        historyActions.day(value)
    }
    fun chooseCalendarDate(value: LocalDate) {
        dateText = value.toString()
        searchOpen = false
        focus.clearFocus()
        keyboard?.hide()
        historyActions.day(value)
    }
    fun showRecords(value: LocalDate) {
        chooseDate(value)
        details.closeAll()
        open(ArchiveDetail.Day(value), ArchiveWallDayRecords, 28.dp)
    }
    fun closeSearch() {
        searchOpen = false
        filtersOpen = false
        focus.clearFocus()
        keyboard?.hide()
        historyActions.day(date)
    }
    fun openSearch() {
        searchOpen = true
        details.closeAll()
        scope.launch { searchScroll.scrollToItem(0) }
    }
    fun trackKey(value: MusicArchiveTrack, context: String) =
        "$context:track:${value.reference().accountScopeKey}:${value.reference().trackKey}"
    fun openTrack(value: MusicArchiveTrack, context: String, openingCover: ArchiveDetailCoverCarry? = null) {
        actions.track(value)
        val radius = if (context.contains(":day:")) 11.dp else 12.dp
        open(ArchiveDetail.Track(value.reference(), value), trackKey(value, context), radius, openingCover)
    }
    fun openReference(value: MusicArchiveTrackReference, context: String) {
        actions.loadTrack(value)
        open(ArchiveDetail.Track(value), archiveReferenceKey(value, context), 10.dp)
    }
    val browseActions = actions.copy(
        day = ::showRecords,
        track = { value -> openTrack(value, "rewind:rediscovery") },
    )
    if (archiveSlot?.offscreen?.value != true) {
        LaunchedEffect(scroll, isPageActive, hasDetails) {
            snapshotFlow { scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset == 0 }
                .distinctUntilChanged().collect { currentAtTop(it && !hasDetails) }
        }
    }
    LaunchedEffect(isPageActive, searchOpen, keyword, source, fromText, toText) {
        if (isPageActive && searchOpen && searchValid) {
            delay(250)
            historyActions.search(ListeningHistoryQuery(keyword.trim(), from, to, source))
        }
    }
    LaunchedEffect(isPageActive, searchOpen, date) {
        if (isPageActive && !searchOpen && history.date != date) historyActions.day(date)
    }
    LaunchedEffect(isPageActive, dailyVisible, searchOpen, requestedDay, state.dailyRevision, state.includeShortListening, state.excludedSources) {
        if (isPageActive && dailyVisible && !searchOpen) actions.loadDaily(requestedDay)
    }
    LaunchedEffect(history.focusedEventId, history.entries, requestedDay, dayProjection, dayDetail, searchOpen) {
        if (dailyVisible && !searchOpen && dayMatchesSelection && history.date == requestedDay) {
            val focused = history.entries.firstOrNull { it.eventId == history.focusedEventId }
            val index = if (focused == null) -1 else dayProjection?.tracks.orEmpty().indexOfFirst {
                val reference = it.reference()
                reference.trackKey == listeningTrackKey(focused.snapshot.context.trackIdentity) &&
                    reference.accountScopeKey == listeningAccountKey(focused.snapshot.context.accountScope)
            }
            if (index >= 0) {
                dayDetail?.scroll?.scrollToItem(1 + index)
            }
        }
    }
    BackHandler(enabled = isPageActive && ownsBack && searchOpen && details.owner == null) { closeSearch() }
    val replayPreparing = history.operation != null || state.operation != null
    val replayFeedback = history.operation ?: state.operation ?: history.feedback ?: state.feedback
    val replayFeedbackContent: @Composable () -> Unit = {
        if (replayFeedback != null) {
            Column(Modifier.padding(24.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(replayFeedback, style = MaterialTheme.typography.bodyMedium)
                if (replayPreparing) TextButton({ historyActions.cancel(); actions.cancelReplay() }) { Text("取消准备") }
                if (history.canOpenPlayer || state.canOpenPlayer) TextButton(actions.player) { Text("打开播放器") }
            }
        }
    }
    fun ArchivePageItems.dailySections(sceneEnabled: Boolean) {
        item("day-heading") {
            ArchiveDayCollectionHeader(displayedDay, state.today,
                summary = dayProjection?.let { "${it.totalTrackCount} 首 · ${it.eventCount} 次 · ${compactArchiveDuration(it.recordedListenedMs)}" }
                    ?: if (dayError != null) "暂时无法读取" else "正在读取",
                active = sceneEnabled,
                canReplay = dayMatchesSelection && (dayProjection?.eventCount ?: 0) > 0 && history.date == requestedDay &&
                    history.operation == null && state.operation == null && listeningWallViewModel.replayIdle,
                onReplay = { if (skipDayReplayPrompt) historyActions.playDay() else confirmDay = true })
            dayProjection?.takeIf { it.legacyListenedMs > 0 }?.let { day ->
                Text("旧汇总 ${compactArchiveDuration(day.legacyListenedMs)}",
                    Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            displayedDaySummary?.let { day ->
                if (state.excludedSources.isEmpty() && day.legacySongCount > 0) Text("旧汇总 ${day.legacySongCount} 首，未保存逐次记录",
                    Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!day.recordingEnabled) Text("聆听记录已暂停", Modifier.padding(horizontal = 24.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            replayFeedbackContent()
        }
        if (dayProjection != null && dayProjection.tracks.isEmpty() && dayError == null) item("day-empty") {
            Text("这一天没有符合当前设置的歌曲记录", Modifier.padding(24.dp).testTag("archive_records_empty"),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(dayProjection?.tracks.orEmpty(), key = { trackKey(it, "day") }, contentType = { "archive_day_track" }) { track ->
            ArchiveFullTrackRow(track, browseActions, palette,
                daily = true, enabled = sceneEnabled && dayMatchesSelection, onBoundsChanged = { value, bounds ->
                    recordAnchor(trackKey(value, "day:$displayedDay"), bounds.translate(rootWindowOffsetRef[0]))
                }, onOpenWithCover = { value, cover -> openTrack(value, "day:$displayedDay", cover) })
        }
        dayError?.let { error -> item("day-error") {
            ArchiveInlineError(error, { actions.loadDaily(requestedDay) })
        } }
        if (dayProjection?.nextOffset != null) item("day-more") {
            TextButton({ actions.moreDaily(requestedDay) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .testTag("archive_more_records"), enabled = sceneEnabled && dayMatchesSelection && !dayLoading) {
                Text(if (dayMatchesSelection && dayLoading) "读取中" else "更多歌曲")
            }
        }
    }
    fun LazyListScope.archiveItems(searchMode: Boolean, sceneEnabled: Boolean) {
        if (searchMode) item("search") {
            ArchiveSearchPanel(keyword, { keyword = it.take(4096) }, filtersOpen, { filtersOpen = !filtersOpen },
                source, { source = it }, fromText, { fromText = it.take(10) }, toText, { toText = it.take(10) },
                searchValid, palette, showKeyword = false)
        }
        if (!searchMode) {
            item("calendar") {
                Column(Modifier.fillMaxWidth()) {
                    HomeListeningWall(
                        modifier = Modifier.padding(top = 12.dp)
                            .onboardingAnchor("archive_wall", enabled = sceneEnabled)
                            .onGloballyPositioned {
                            recordAnchor(ArchiveWallDayRecords, it.boundsInWindow())
                        },
                        today = state.today, date = date,
                        songsOnDate = wallDays.value.songCount(date),
                        heartsOnDate = wallHearts?.countOn(date), palette = palette,
                        onDateSelected = ::chooseCalendarDate,
                        onOpenDate = ::showRecords,
                        viewModel = listeningWallViewModel,
                        active = sceneEnabled, weekModeState = calendarWeekMode,
                        ownsBack = ownsBack, openDateLabel = "查看当天记录",
                        onLocateToday = { curveLocateRequest++ },
                        onOpenTrack = ::openReference, onTrackBounds = ::recordAnchor,
                        onRequestDayReplay = { value, filter ->
                            if (state.operation == null && history.operation == null && listeningWallViewModel.replayIdle) {
                                if (skipDayReplayPrompt) listeningWallViewModel.playDay(value, filter)
                                else wallReplay = value to filter
                            }
                        },
                        registerArchiveReadiness = true,
                    )
                    Box(Modifier.fillMaxWidth().padding(start = 24.dp, top = 12.dp, end = 24.dp, bottom = 4.dp)
                        .onboardingAnchor("archive_curve", enabled = sceneEnabled)) {
                        ArchiveListeningCurve(
                            state.curveMonth, state.today, date, state.calendarDays, metric, metricMix,
                            onMetric = { metricName = it.name }, onDate = {},
                            active = sceneEnabled,
                            loading = state.curveLoading, error = state.curveError, onRetry = actions.refreshCurve,
                            weekStart = startOfWeek(date), onWeekChange = {}, snapshotMonth = state.curveSnapshotMonth,
                            onRequestMonth = actions.curveMonth, includeShortListening = state.includeShortListening,
                            excludedSources = state.excludedSources, locateRequest = curveLocateRequest,
                        )
                    }
                }
            }
        } else item("search-heading") { ArchiveHeading("查找结果") }
        if (searchMode) {
            if (!searchSnapshotMatches) item("search-pending") {
                Text(if (searchValid) "正在查找" else "请检查筛选日期",
                    Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                if (searchHistory.hasChanges) item("record-changes") {
                    TextButton({ if (searchRequestReady) historyActions.refresh() }, Modifier.padding(horizontal = 16.dp),
                        enabled = sceneEnabled && searchRequestReady) { Text("有新记录，刷新") }
                }
                if (searchHistory.loading) item("records-loading") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp)) }
                if (!searchHistory.loading && searchHistory.entries.isEmpty() && searchHistory.error == null) item("records-empty") {
                    Text("没有符合条件的记录", Modifier.padding(24.dp).testTag("archive_records_empty"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(searchHistory.entries, key = { "record:${it.eventId}:${it.date}" }, contentType = { "archive_search_record" }) { entry ->
                    val key = "search:${searchHistory.query}:record:${entry.eventId}:${entry.date}"
                    ArchiveRecordCard(entry, true, sceneEnabled && searchRequestReady && history.operation == null && state.operation == null,
                        palette, { recordAnchor(key, it) }, { if (searchRequestReady) open(ArchiveDetail.Record(entry), key, 16.dp) },
                        { if (searchRequestReady) historyActions.play(entry) }, openEnabled = sceneEnabled && searchRequestReady)
                }
                searchHistory.error?.let { error -> item("records-error") {
                    ArchiveInlineError(error, { if (searchRequestReady) {
                        if (searchHistory.entries.isEmpty()) historyActions.refresh() else historyActions.more()
                    } })
                } }
                if (searchHistory.cursor != null) item("records-more") {
                    TextButton({ if (searchRequestReady) historyActions.more() }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("archive_more_records"),
                        enabled = sceneEnabled && searchRequestReady && !searchHistory.loading && !searchHistory.loadingMore) { Text(if (searchHistory.loadingMore) "读取中" else "更多记录") }
                }
            }
        }
        if (replayFeedback != null) item("feedback") { replayFeedbackContent() }
    }
    CompositionLocalProvider(LocalMusicArchivePageActive provides isPageActive,
        LocalMusicArchiveBackOwner provides (isPageActive && ownsBack),
        LocalArchiveHiddenSources provides details.sessions.filter { it.target is ArchiveDetail.Track }
            .groupBy { (it.target as ArchiveDetail.Track).reference.let { ref -> ref.accountScopeKey to ref.trackKey } }
            .mapValues { (_, sessions) -> sessions.flatMap { listOfNotNull(it.source, it.sourceTitle, it.sourceArtist) }.toSet() }) {
    TintedGlassContent {
        Box(Modifier.fillMaxSize().sharedPageBackground(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding().onGloballyPositioned {
                pageBoundsRef[0] = it.boundsInWindow()
                rootWindowOffsetRef[0] = it.boundsInWindow().topLeft - it.boundsInRoot().topLeft
            }.testTag("archive_page")) {
            Column(Modifier.fillMaxSize().paintOnlyRetiringScene { !isPageActive || details.owner != null }) {
                ArchiveRecordsHeader(
                    active = isPageActive && !hasDetails,
                    searchOpen = searchOpen,
                    keyword = keyword,
                    onKeyword = { keyword = it.take(4096) },
                    onSearchOpen = ::openSearch,
                    onSearchClose = ::closeSearch,
                    animation = searchMotion,
                )
                Box(Modifier.weight(1f).fillMaxWidth().imePadding()) {
                    val listContentPadding = remember(contentBottomPadding, browseBottomPadding) {
                        val base = PaddingValues(bottom = contentBottomPadding)
                        browseBottomPadding?.let { bottom ->
                            object : PaddingValues by base {
                                override fun calculateBottomPadding(): Dp = bottom()
                            }
                        } ?: base
                    }
                    listOf(false, true).filter { !it || retainSearchScene }.forEach { searchMode -> key(searchMode) {
                        val sceneEnabled = isPageActive && !hasDetails && searchOpen == searchMode
                        LazyColumn(state = if (searchMode) searchScroll else recordsScroll,
                            modifier = Modifier.paintOnlyRetiringScene { !isPageActive || details.owner != null || searchOpen != searchMode }.fillMaxSize()
                                .graphicsLayer { alpha = if (searchMode) searchReveal() else 1f - searchReveal() }
                                .testTag(if (searchMode) "archive_search_records" else "archive_records"),
                            contentPadding = listContentPadding, userScrollEnabled = sceneEnabled) {
                            archiveItems(searchMode, sceneEnabled)
                        }
                    } }
                }
            }
            ArchiveDetailHost(details, { pageBoundsRef[0] }, contentBottomPadding, isPageActive, ownsBack, glassColor,
                title = ::archiveDetailTitle) { session ->
                ArchiveDetailContent(session, state, browseActions, historyActions,
                    isPageActive && details.owner === session, history.operation == null, ::showRecords,
                    daySections = { it.dailySections(isPageActive && details.owner === session) })
            }
        }
    }
    }
    val showReplay = (wallReplay != null && details.owner == null) ||
        (confirmDay && details.owner?.target is ArchiveDetail.Day)
    ArchiveInputModal(showReplay && isPageActive && ownsBack) {
        val request = wallReplay
        ListeningWallReplayDialog(
            date = request?.first ?: requestedDay,
            filtersSources = (request?.second?.excludedSources ?: state.excludedSources).isNotEmpty(),
            glassColor = glassColor,
            sourceKey = if (request == null) ArchiveDayReplayOpener else ArchiveWallReplayOpener,
            onDismiss = {
                confirmDay = false
                wallReplay = null
            },
            onConfirm = { skipFuturePrompt ->
                confirmDay = false
                wallReplay = null
                if (skipFuturePrompt) listeningWallViewModel.rememberDayReplayPromptChoice()
                if (request == null) historyActions.playDay()
                else listeningWallViewModel.playDay(request.first, request.second)
            },
        )
    }
}

internal fun archiveDayForDisplay(
    date: LocalDate,
    snapshots: Map<LocalDate, MusicArchiveDay>,
    previous: MusicArchiveDay?,
    error: String?,
): MusicArchiveDay? = snapshots[date]?.takeIf { it.date == date } ?: previous.takeIf { error == null }

