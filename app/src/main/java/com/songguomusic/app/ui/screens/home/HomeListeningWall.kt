package com.songguomusic.app.ui.screens.home

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.musicarchive.MusicArchiveCalendarCover
import com.songguomusic.app.data.musicarchive.MusicArchiveCalendarDay
import com.songguomusic.app.data.musicarchive.MusicArchiveRepository
import com.songguomusic.app.data.musicarchive.MusicArchiveTrack
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.data.prefs.DailyHeartRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.history.HistoryReplayResult
import com.songguomusic.app.player.history.HistoryReplayStatus
import com.songguomusic.app.player.history.ListeningHistoryReplay
import com.songguomusic.app.player.listening.TrackIdentity
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.LocalDemoGlassBackgroundCoverage
import com.songguomusic.app.ui.components.LocalDemoGlassRasterScale
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassPanelMotion
import com.songguomusic.app.ui.components.LocalGlassReveal
import com.songguomusic.app.ui.components.LocalLiquidGlassColor
import com.songguomusic.app.ui.components.LocalLiquidGlassMaterialMode
import com.songguomusic.app.ui.components.LocalModalSheetBackWindow
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.TintedGlassContent
import com.songguomusic.app.ui.components.tintedGlassCard
import com.songguomusic.app.ui.components.tintedGlassSurfaceColors
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.glass.LocalGlassComponent
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal data class ListeningWallFilter(val includeShortListening: Boolean, val excludedSources: Set<String>)

internal val LocalRootListeningCoverReader = staticCompositionLocalOf<HomeListeningWallViewModel?> { null }

private const val HomeWallReplayOpener = "home_wall_day_replay"
internal const val ArchiveWallReplayOpener = "archive_wall_day_replay"
internal const val ArchiveDayReplayOpener = "archive_day_header_replay"

@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class HomeListeningWallViewModel @Inject constructor(
    private val archive: MusicArchiveRepository,
    private val settings: SettingsRepository,
    private val replay: ListeningHistoryReplay,
    private val player: PlayerController,
    dailyHearts: DailyHeartRepository,
) : ViewModel() {
    private var replayJob: Job? = null
    private val dayPages = HomeListeningCoverPages()
    private val completedMonth = HomeListeningCoverReferences<List<MusicArchiveCalendarCover>>()
    val dailyHeartHistory = dailyHearts.history
    val skipDayReplayPrompt = settings.skipListeningDayReplayPrompt.catch { failure ->
        if (failure is IOException) emit(false) else throw failure
    }
    val replayIdle: Boolean get() = replayJob?.isActive != true

    fun rememberDayReplayPromptChoice() {
        viewModelScope.launch {
            try {
                settings.skipFutureListeningDayReplayPrompts()
            } catch (_: IOException) {
                AppNoticeCenter.post("暂时无法保存回听提示设置", failure = true)
            }
        }
    }

    fun cancelOwnReplay() {
        replayJob?.cancel()
    }

    val changes = combine(
        archive.observeChanges(includeMemories = false), settings.archiveIncludeShortPreviews,
        settings.listeningCalendarExcludedSources,
    ) { _, short, excluded -> ListeningWallChange(ListeningWallFilter(short, excluded)) }
        .onEach(completedMonth::observe).onCompletion { completedMonth.stop() }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(60_000L), replay = 1)

    suspend fun monthCovers(month: YearMonth, today: LocalDate, filter: ListeningWallFilter) =
        archive.calendarCovers(month, today, filter.includeShortListening, wall = true,
            prefetchNeighbours = true, excludedSources = filter.excludedSources)

    suspend fun completedMonthCovers(month: YearMonth, today: LocalDate, change: ListeningWallChange) =
        completedMonth.load(month, today, change) { monthCovers(month, today, change.filter) }

    fun completedMonthWindow(month: YearMonth, today: LocalDate) = completedMonth.completedWindow(month, today)

    suspend fun retainCompletedMonthObservation(today: LocalDate) {
        val completed = completedMonthWindow(YearMonth.from(today), today) ?: return
        // Only keep the already-live generation. The ordinary upstream grace is another 5 seconds.
        withTimeoutOrNull(10_000L) { changes.first { it !== completed.change } }
    }

    suspend fun dayCovers(date: LocalDate, change: ListeningWallChange, offset: Int) =
        dayPages.load(date, offset, change) {
            archive.day(date, limit = 24, offset = offset, includeShortListening = change.filter.includeShortListening,
                excludedSources = change.filter.excludedSources, prioritizeCalendarCover = true)
        }

    suspend fun calendarDays(firstMonth: YearMonth, lastMonth: YearMonth, today: LocalDate, filter: ListeningWallFilter) =
        archive.calendarDays(firstMonth, lastMonth, today, filter.includeShortListening, filter.excludedSources)

    fun trackShowsPause(identity: TrackIdentity): Boolean =
        player.miniPlayPauseShowsPause.value && player.matchesHistoryReplayTrack(identity, player.currentSong.value)

    fun observeTrackShowsPause(identity: TrackIdentity) = combine(player.currentSong, player.miniPlayPauseShowsPause) { song, pause ->
        pause && player.matchesHistoryReplayTrack(identity, song)
    }.distinctUntilChanged()

    fun dayShowsPause(date: LocalDate): Boolean = player.miniPlayPauseShowsPause.value && isCurrentDayQueue(date)

    fun observeDayShowsPause(date: LocalDate) = combine(player.historyReplayDay,
        player.currentSong, player.miniPlayPauseShowsPause) { replayDay, song, pause ->
        pause && song != null && replayDay == date
    }.distinctUntilChanged()

    private fun isCurrentDayQueue(date: LocalDate): Boolean = player.currentSong.value != null &&
        player.historyReplayDay.value == date

    fun toggleDayPlaybackIfCurrent(date: LocalDate): Boolean {
        if (!isCurrentDayQueue(date)) return false
        toggleCurrentPlayback()
        return true
    }

    fun playTrack(date: LocalDate, track: MusicArchiveTrackReference, identity: TrackIdentity) {
        if (player.matchesHistoryReplayTrack(identity, player.currentSong.value)) toggleCurrentPlayback()
        else runReplay { replay.play(track.eventId, date) }
    }

    fun enqueueTrack(date: LocalDate, track: MusicArchiveTrackReference) = runReplay {
        replay.enqueueNext(track.eventId, date)
    }

    private fun toggleCurrentPlayback() {
        replay.cancel()
        cancelOwnReplay()
        player.toggleMiniPlayback()
    }

    fun playDay(date: LocalDate, filter: ListeningWallFilter) = runReplay {
        replay.playArchiveDay(date) { maxEntries ->
            archive.dayReplayEntries(date, limit = maxEntries + 1,
                includeShortListening = filter.includeShortListening, excludedSources = filter.excludedSources)
        }
    }

    private fun runReplay(action: suspend () -> HistoryReplayResult) {
        val reservation = replay.reserve()
        replayJob?.cancel()
        replayJob = viewModelScope.launch {
            try {
                val result = action()
                if (result.status != HistoryReplayStatus.CANCELLED) {
                    AppNoticeCenter.post(result.message, failure = !result.successful)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AppNoticeCenter.post("回听准备失败，请稍后重试", failure = true)
            }
        }.also { it.invokeOnCompletion { reservation.close() } }
    }
}

internal class HomeListeningDays(
    private val months: Map<YearMonth, List<MusicArchiveCalendarDay>> = emptyMap(),
) {
    val days = months.values.flatten()
    val coveredMonths: Set<YearMonth> = months.keys

    fun songCount(date: LocalDate): Int? = months[YearMonth.from(date)]?.let { days ->
        days.firstOrNull { it.date == date }?.songCount ?: 0
    }
}

@Composable
internal fun rememberHomeListeningDays(
    viewModel: HomeListeningWallViewModel,
    today: LocalDate,
    selectedDate: State<LocalDate>,
    curveMonth: State<YearMonth?>,
    readCurve: Boolean,
    active: Boolean,
): State<HomeListeningDays> {
    val changeSource = LocalRootListeningCoverReader.current ?: viewModel
    val result = remember(viewModel) { mutableStateOf(HomeListeningDays()) }
    val cache = remember(viewModel) { HomeListeningMonthCache() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, changeSource, today, readCurve, active, lifecycle) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val firstMonth = earliestBrowsableJournalMonth(today)
            val lastMonth = YearMonth.from(today)
            val requestedMonths = snapshotFlow {
                val selection = YearMonth.from(selectedDate.value)
                val viewport = if (readCurve) curveMonth.value ?: selection else selection
                if (readCurve) listOf(selection, viewport, viewport.minusMonths(1), viewport.plusMonths(1))
                    .distinct().filter { it in firstMonth..lastMonth }
                else listOf(selection)
            }
            combine(changeSource.changes, requestedMonths) { change, months -> change to months }
                .collectLatest { (change, months) ->
                    cache.refresh(months, today, change,
                        read = { first, last -> viewModel.calendarDays(first, last, today, change.filter) },
                        publish = { result.value = it })
                }
        }
    }
    return result
}

private data class ListeningWallDayCovers(
    val date: LocalDate,
    val filter: ListeningWallFilter,
    val revision: Int,
    val tracks: List<MusicArchiveTrack>,
    val totalTrackCount: Int,
    val nextOffset: Int?,
)

@Composable
internal fun HomeListeningWall(
    today: LocalDate,
    date: LocalDate,
    songsOnDate: Int?,
    heartsOnDate: Int?,
    palette: ListeningCardPalette,
    onDateSelected: (LocalDate) -> Unit,
    onOpenDate: (LocalDate) -> Unit,
    viewModel: HomeListeningWallViewModel,
    modifier: Modifier = Modifier,
    sourceKey: String? = null,
    active: Boolean = true,
    revealDate: LocalDate? = null,
    weekModeState: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    ownsBack: Boolean = false,
    openDateLabel: String = "打开藏馆",
    onLocateToday: () -> Unit = {},
    onOpenTrack: ((MusicArchiveTrackReference, String) -> Unit)? = null,
    onTrackBounds: ((String, Rect) -> Unit)? = null,
    onRequestDayReplay: ((LocalDate, ListeningWallFilter) -> Unit)? = null,
    registerArchiveReadiness: Boolean = false,
    coverReader: HomeListeningWallViewModel? = LocalRootListeningCoverReader.current,
    optimizeHomeCalendarMotion: Boolean = false,
) {
    var weekMode by weekModeState
    BackHandler(enabled = active && ownsBack && weekMode) { weekMode = false }
    val firstMonth = earliestBrowsableJournalMonth(today)
    var readMonth by rememberSaveable { mutableStateOf(YearMonth.from(today).toString()) }
    val month = (runCatching { YearMonth.parse(readMonth) }.getOrNull() ?: YearMonth.from(today))
        .coerceIn(firstMonth, YearMonth.from(today))
    val changeSource = coverReader ?: viewModel
    var filter by remember(changeSource) { mutableStateOf<ListeningWallFilter?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var coverChange by remember(changeSource, active) { mutableStateOf<ListeningWallChange?>(null) }
    val wallLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(changeSource, active, wallLifecycle) {
        if (active) wallLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            changeSource.changes.collect {
                filter = it.filter
                revision++
                coverChange = it
            }
        }
    }
    val currentFilter = filter
    var pendingDayReplay by remember(viewModel, active) { mutableStateOf<Pair<LocalDate, ListeningWallFilter>?>(null) }
    var skipDayReplayPrompt by remember(viewModel) { mutableStateOf(false) }
    val handlesReplay = onRequestDayReplay == null
    val replayOpener = if (handlesReplay) HomeWallReplayOpener else ArchiveWallReplayOpener
    LaunchedEffect(viewModel, active, handlesReplay, wallLifecycle) {
        if (active && handlesReplay) wallLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            viewModel.skipDayReplayPrompt.collect { skipDayReplayPrompt = it }
        }
    }
    val currentCoverChange = coverChange
    val coverReads = remember(viewModel, changeSource, currentFilter) { HomeListeningCoverReads() }
    var coverWindow by remember(currentFilter) {
        mutableStateOf<Pair<YearMonth, List<MusicArchiveCalendarCover>>?>(null)
    }
    var coverError by remember(currentFilter) { mutableStateOf<String?>(null) }
    var coverLoading by remember(currentFilter) { mutableStateOf(true) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(active, month, today, currentCoverChange, coverReader, retry) {
        // Wait for the live history observer on return before deciding whether to reuse covers.
        if (!active || currentCoverChange == null) return@LaunchedEffect
        if (coverWindow == null && coverReader?.completedMonthWindow(month, today)?.change === currentCoverChange) {
            // Keep cache hits off the first layout of the Archive and its glass.
            withFrameNanos { }
        }
        coverError = null
        try {
            coverReads.load(month, today, currentCoverChange) {
                coverLoading = true
                val covers = if (coverReader != null) coverReader.completedMonthCovers(month, today, currentCoverChange)
                else viewModel.monthCovers(month, today, currentCoverChange.filter)
                coverWindow = month to covers
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { coverError = "封面暂时无法读取" }
        finally { coverLoading = false }
    }
    var dayCovers by remember(currentFilter) { mutableStateOf<ListeningWallDayCovers?>(null) }
    var requestedOffset by remember(date, currentFilter, revision) { mutableIntStateOf(0) }
    LaunchedEffect(active, weekMode, date, currentCoverChange, revision, requestedOffset) {
        if (!active || !weekMode || currentCoverChange == null) return@LaunchedEffect
        try {
            var page = viewModel.dayCovers(date, currentCoverChange, requestedOffset)
            val previous = dayCovers?.takeIf { requestedOffset > 0 && it.date == date && it.revision == revision }
            val tracks = previous?.tracks.orEmpty().toMutableList()
            tracks += page.tracks.filter { !it.entry.metadata.coverUri.isNullOrBlank() }
            // Keep looking when the first page has no available real cover.
            while (tracks.isEmpty() && page.nextOffset != null) {
                page = viewModel.dayCovers(date, currentCoverChange, checkNotNull(page.nextOffset))
                tracks += page.tracks.filter { !it.entry.metadata.coverUri.isNullOrBlank() }
            }
            dayCovers = ListeningWallDayCovers(date, currentCoverChange.filter, revision,
                tracks.distinctBy { it.reference().let { ref -> ref.trackKey to ref.accountScopeKey } },
                page.totalTrackCount, page.nextOffset)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Opening the day remains available even when art could not be read. */ }
    }
    val dayArtwork = dayCovers?.takeIf { it.date == date && it.filter == currentFilter }
    val canPlayDay = currentFilter != null && homeWallCanReplayDay(songsOnDate, dayArtwork?.totalTrackCount)
    val dayShowsPause = if (active && canPlayDay) {
        key(viewModel, date) {
            remember { viewModel.observeDayShowsPause(date) }
                .collectAsStateWithLifecycle(initialValue = viewModel.dayShowsPause(date))
        }
    } else remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(28.dp)
    val animatedPalette = animateListeningCardPalette(palette, animate = active)
    val openArchive = { onOpenDate(date) }
    val glassSurface = Modifier.tintedGlassCard(
        tintedGlassSurfaceColors(animatedPalette.backgroundColors), animatedPalette.accent,
        shape, role = GlassRenderRole.CONTENT,
    )
    val material = LocalGlassConfiguration.current?.effective(LocalGlassComponent.current)
    // The calendar's inset covers the default corners. Keep clipping its contents when
    // custom corner geometry can reach into the header or its press feedback.
    val opticalBackground = Build.VERSION.SDK_INT >= 33 &&
        material?.cornerRadiusDp == 24f && material.cornerSmoothing == .8125f &&
        LocalDemoGlassRasterScale.current == .75f && LocalLiquidGlassMaterialMode.current != null &&
        LocalGlassBackgroundBackdrop.current != null && LocalGlassReveal.current == null &&
        LocalGlassPanelMotion.current == null && LocalModalSheetBackWindow.current == null
    Box(modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding)
        .then(sourceKey?.let { Modifier.surfaceReturnTarget(it, cornerRadius = 28.dp) } ?: Modifier)
        .then(if (opticalBackground) Modifier else glassSurface).testTag("home_listening_wall")) {
        if (opticalBackground) {
            // Inset content stays separate from the continuous outline of this glass background.
            CompositionLocalProvider(LocalDemoGlassBackgroundCoverage provides true) {
                Box(Modifier.matchParentSize().then(glassSurface))
            }
        }
        TintedGlassContent {
            HomeArchiveCoverCalendar(
                month = YearMonth.from(today), today = today, date = date, covers = coverWindow?.second.orEmpty(),
                songsOnDate = songsOnDate, heartsOnDate = heartsOnDate, revealDate = revealDate,
                expanded = weekMode, onExpanded = { weekMode = it }, active = active,
                onDate = onDateSelected,
                canPlayDay = canPlayDay,
                dayShowsPause = dayShowsPause,
                replayOpener = replayOpener,
                onPlayDay = { selected ->
                    if (active && weekMode && selected == date && currentFilter != null) {
                        when {
                            viewModel.toggleDayPlaybackIfCurrent(selected) -> Unit
                            onRequestDayReplay != null -> onRequestDayReplay(selected, currentFilter)
                            !viewModel.replayIdle -> Unit
                            skipDayReplayPrompt -> viewModel.playDay(selected, currentFilter)
                            else -> pendingDayReplay = selected to currentFilter
                        }
                    }
                },
                onOpenTrack = onOpenTrack ?: { reference, _ -> onDateSelected(LocalDate.parse(reference.activityDate)) },
                onBounds = onTrackBounds, loading = coverLoading, error = coverError, onRetry = { retry++ },
                onBrowseMonth = { readMonth = it.toString() }, snapshotMonth = coverWindow?.first,
                includeShortListening = currentFilter?.includeShortListening ?: false,
                excludedSources = currentFilter?.excludedSources.orEmpty(), onOpenDay = openArchive,
                openDateLabel = openDateLabel, onLocateToday = onLocateToday,
                registerArchiveReadiness = registerArchiveReadiness,
                optimizeHomeCalendarMotion = optimizeHomeCalendarMotion,
                cacheRestingMonth = opticalBackground && optimizeHomeCalendarMotion,
            ) { galleryInteractive ->
                if (dayArtwork == null || dayArtwork.tracks.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (dayArtwork != null) Text("这一天暂无歌曲封面",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                    }
                } else {
                    HomeListeningWallSongGallery(
                        date = date, tracks = dayArtwork.tracks, active = galleryInteractive,
                        playback = viewModel,
                        nextOffset = dayArtwork.nextOffset.takeIf { dayArtwork.revision == revision },
                        onLoadMore = { requestedOffset = it },
                    )
                }
            }
        }
    }
    if (active && handlesReplay) pendingDayReplay?.let { (replayDate, replayFilter) ->
        ListeningWallReplayDialog(
            date = replayDate,
            filtersSources = replayFilter.excludedSources.isNotEmpty(),
            glassColor = LocalLiquidGlassColor.current,
            sourceKey = replayOpener,
            onDismiss = { pendingDayReplay = null },
            onConfirm = { skipFuturePrompt ->
                pendingDayReplay = null
                if (skipFuturePrompt) viewModel.rememberDayReplayPromptChoice()
                viewModel.playDay(replayDate, replayFilter)
            },
        )
    }
}

// A known gallery count is authoritative. The filtered day summary is already available before opening.
internal fun homeWallCanReplayDay(songsOnDate: Int?, galleryTrackCount: Int?): Boolean =
    (galleryTrackCount ?: songsOnDate ?: 0) > 0
