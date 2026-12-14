package com.songguomusic.app.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.MainActivityStartState
import com.songguomusic.app.data.musicarchive.ArchiveCollectionRepository
import com.songguomusic.app.data.musicarchive.MusicArchiveCalendarDay
import com.songguomusic.app.data.musicarchive.MusicArchiveDay
import com.songguomusic.app.data.musicarchive.MusicArchiveRepository
import com.songguomusic.app.data.musicarchive.MusicArchiveTrack
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackHistory
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.data.musicarchive.sameSong
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.player.history.HistoryReplayStatus
import com.songguomusic.app.player.history.ListeningHistoryReplay
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.YearMonth
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MusicArchiveState(
    val today: LocalDate = LocalDate.now(),
    val month: YearMonth = YearMonth.now(),
    val includeShortListening: Boolean = false,
    val excludedSources: Set<String> = emptySet(),
    val dailyTracks: Map<LocalDate, MusicArchiveDay> = emptyMap(),
    val dailyLoading: Set<LocalDate> = emptySet(),
    val dailyErrors: Map<LocalDate, String> = emptyMap(),
    val dailyRevision: Long = 0,
    val selectedTrack: MusicArchiveTrack? = null,
    val calendarDays: List<MusicArchiveCalendarDay> = emptyList(),
    val curveMonth: YearMonth = YearMonth.from(today),
    val curveSnapshotMonth: YearMonth? = null,
    val curveLoading: Boolean = true,
    val curveError: String? = null,
    val collection: List<MusicArchiveTrackReference> = emptyList(),
    val collectionSaving: Boolean = false,
    val collectionError: String? = null,
    val trackHistory: MusicArchiveTrackHistory? = null,
    val trackHistoryLoading: Boolean = false,
    val trackHistoryError: String? = null,
    val feedback: String? = null,
    val operation: String? = null,
    val canOpenPlayer: Boolean = false,
)

private data class ArchiveCurveReadScope(
    val month: YearMonth,
    val today: LocalDate,
    val includeShortListening: Boolean,
    val excludedSources: Set<String>,
)

internal enum class ArchiveRefreshSchedule { Initial, PreferenceChanged, RecordsChanged, None }

internal suspend fun awaitArchiveRecordRefresh(started: StateFlow<Boolean>) {
    if (started.value) {
        delay(250)
        return
    }
    while (!started.value) started.first { it }
    // Give the foreground resume window transition a clean settle window before firing archive Room queries.
    delay(320)
}

internal class ArchiveObservedRevision {
    private var latest: Long? = null
    val initialized: Boolean get() = latest != null

    fun accept(revision: Long, preferenceChanged: Boolean): ArchiveRefreshSchedule {
        val previous = latest
        if (previous == null || revision > previous) latest = revision
        return when {
            previous == null -> ArchiveRefreshSchedule.Initial
            preferenceChanged -> ArchiveRefreshSchedule.PreferenceChanged
            revision > previous -> ArchiveRefreshSchedule.RecordsChanged
            else -> ArchiveRefreshSchedule.None
        }
    }
}

/** Observes listening records, curve data, daily track projections, and archive collection. */
@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MusicArchiveViewModel @Inject constructor(
    private val archive: MusicArchiveRepository,
    private val replay: ListeningHistoryReplay,
    settings: SettingsRepository,
    private val collection: ArchiveCollectionRepository,
    mainActivityStartState: MainActivityStartState,
) : ViewModel() {
    private val mutableState = MutableStateFlow(MusicArchiveState())
    val state: StateFlow<MusicArchiveState> = mutableState.asStateFlow()
    private var replayJob: Job? = null
    private var replayGeneration = 0L
    private var refreshJob: Job? = null
    private val observedRevision = ArchiveObservedRevision()
    private var dailyGeneration = 0L
    private val dailyJobs = mutableMapOf<LocalDate, Job>()
    private val dailyLoadedRevision = mutableMapOf<LocalDate, Long>()
    private val dailyAccess = LinkedHashSet<LocalDate>()
    private var trackReadJob: Job? = null
    private var trackGeneration = 0L
    private var collectionReadJob: Job? = null
    private var curveReadJob: Job? = null
    private var curveGeneration = 0L
    private var curveReadScope: ArchiveCurveReadScope? = null
    private val pageActive = MutableStateFlow(true)
    private val activeForeground: StateFlow<Boolean> = combine(mainActivityStartState.started, pageActive) { started, active ->
        started && active
    }.distinctUntilChanged().stateIn(
        viewModelScope,
        kotlinx.coroutines.flow.SharingStarted.Eagerly,
        mainActivityStartState.started.value && pageActive.value,
    )

    fun setPageActive(active: Boolean) {
        pageActive.value = active
    }

    init {
        observeCollection()
        viewModelScope.launch {
            combine(
                archive.observeChanges(includeMemories = false),
                settings.archiveIncludeShortPreviews.distinctUntilChanged(),
                settings.listeningCalendarExcludedSources,
                ::Triple,
            ).collect { (revision, enabled, excludedSources) ->
                val current = mutableState.value
                val preferenceChanged = enabled != current.includeShortListening || excludedSources != current.excludedSources
                val schedule = observedRevision.accept(revision, preferenceChanged)
                if (schedule == ArchiveRefreshSchedule.None) return@collect

                if (preferenceChanged) {
                    invalidateDaily(clear = true)
                    curveReadJob?.cancel()
                    curveGeneration++
                    curveReadScope = null
                    mutableState.update {
                        it.copy(
                            includeShortListening = enabled,
                            excludedSources = excludedSources,
                            calendarDays = emptyList(),
                            curveSnapshotMonth = null,
                            curveLoading = true,
                            curveError = null,
                        )
                    }
                }
                refreshJob?.cancel()
                if (schedule == ArchiveRefreshSchedule.RecordsChanged) {
                    refreshJob = launch {
                        awaitArchiveRecordRefresh(activeForeground)
                        refresh()
                        refreshCurve(quiet = true)
                    }
                } else {
                    refresh()
                    refreshCurve()
                }
            }
        }
        viewModelScope.launch {
            while (true) {
                val zone = java.time.ZoneId.systemDefault()
                val nowMs = System.currentTimeMillis()
                val nextMidnightMs = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                delay((nextMidnightMs - nowMs).coerceAtLeast(1_000L))
                activeForeground.first { it }
                val today = LocalDate.now(zone)
                if (today != mutableState.value.today) {
                    mutableState.update { it.copy(today = today) }
                    if (observedRevision.initialized) {
                        refreshJob?.cancel()
                        refresh()
                        refreshCurve(quiet = true)
                    }
                }
            }
        }
    }

    /** The graph owns its requested month independently from the cover wall's Pager. */
    fun showCurveMonth(month: YearMonth) {
        val current = mutableState.value
        if (month > YearMonth.from(current.today) || month < YearMonth.of(1, 1)) return
        val scope = ArchiveCurveReadScope(month, current.today, current.includeShortListening, current.excludedSources)
        if (current.curveMonth == month && (current.curveSnapshotMonth == month ||
                (curveReadJob?.isActive == true && curveReadScope == scope))
        ) return
        mutableState.update { it.copy(curveMonth = month, curveError = null) }
        if (current.curveSnapshotMonth == month) {
            curveReadJob?.cancel()
            curveGeneration++
            curveReadScope = null
            mutableState.update { it.copy(curveLoading = false) }
        } else refreshCurve()
    }

    /** A retry or a committed-record refresh retains the last snapshot for the same filter. */
    fun refreshCurve(quiet: Boolean = false) {
        val current = mutableState.value
        val scope = ArchiveCurveReadScope(current.curveMonth, current.today, current.includeShortListening, current.excludedSources)
        curveReadJob?.cancel()
        val request = ++curveGeneration
        curveReadScope = scope
        mutableState.update {
            it.copy(
                curveLoading = !quiet || it.curveSnapshotMonth != current.curveMonth,
                curveError = null,
            )
        }
        curveReadJob = viewModelScope.launch {
            try {
                val days = archive.calendarDays(
                    current.curveMonth,
                    current.today,
                    current.includeShortListening,
                    wall = true,
                    excludedSources = current.excludedSources,
                )
                if (request == curveGeneration && mutableState.value.curveMonth == current.curveMonth &&
                    mutableState.value.today == current.today &&
                    mutableState.value.includeShortListening == current.includeShortListening &&
                    mutableState.value.excludedSources == current.excludedSources
                ) {
                    mutableState.update {
                        it.copy(
                            calendarDays = days,
                            curveSnapshotMonth = current.curveMonth,
                            curveLoading = false,
                            curveError = null,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == curveGeneration) mutableState.update {
                    it.copy(curveLoading = false, curveError = "曲线读取失败，点按重试")
                }
            }
        }
    }

    fun refresh() {
        if (mutableState.value.collectionError != null) observeCollection()
        invalidateDaily(clear = false)
    }

    fun loadDaily(date: LocalDate) = readDaily(date, more = false)

    fun loadMoreDaily(date: LocalDate) = readDaily(date, more = true)

    private fun readDaily(date: LocalDate, more: Boolean) {
        val current = mutableState.value
        if (date > current.today || dailyJobs[date]?.isActive == true) return
        val previous = current.dailyTracks[date]
        if (!more && dailyLoadedRevision[date] == current.dailyRevision && date !in current.dailyErrors) {
            touchDaily(date)
            return
        }
        val offset = if (more) previous?.nextOffset ?: return else 0
        if (more && dailyLoadedRevision[date] != current.dailyRevision) {
            readDaily(date, more = false)
            return
        }
        val request = dailyGeneration
        val revision = current.dailyRevision
        mutableState.update { it.copy(dailyLoading = it.dailyLoading + date, dailyErrors = it.dailyErrors - date) }
        dailyJobs[date] = viewModelScope.launch {
            try {
                var page = archive.day(
                    date,
                    limit = DAILY_PAGE_SIZE,
                    offset = offset,
                    includeShortListening = current.includeShortListening,
                    excludedSources = current.excludedSources,
                )
                val tracks = if (more) (previous?.tracks.orEmpty() + page.tracks).toMutableList() else page.tracks.toMutableList()
                val retainedExtent = previous?.tracks?.size ?: DAILY_PAGE_SIZE
                while (!more && tracks.size < retainedExtent && page.nextOffset != null) {
                    page = archive.day(
                        date,
                        limit = DAILY_PAGE_SIZE,
                        offset = checkNotNull(page.nextOffset),
                        includeShortListening = current.includeShortListening,
                        excludedSources = current.excludedSources,
                    )
                    tracks += page.tracks
                }
                if (request == dailyGeneration && revision == mutableState.value.dailyRevision &&
                    current.includeShortListening == mutableState.value.includeShortListening &&
                    current.excludedSources == mutableState.value.excludedSources
                ) {
                    val projection = page.copy(tracks = tracks.distinctBy { it.reference().let { ref -> ref.trackKey to ref.accountScopeKey } })
                    dailyLoadedRevision[date] = revision
                    mutableState.update { it.copy(dailyTracks = it.dailyTracks + (date to projection)) }
                    touchDaily(date)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == dailyGeneration) mutableState.update {
                    it.copy(dailyErrors = it.dailyErrors + (date to "歌曲读取失败，点按重试"))
                }
            } finally {
                if (request == dailyGeneration) {
                    dailyJobs.remove(date)
                    mutableState.update { it.copy(dailyLoading = it.dailyLoading - date) }
                }
            }
        }
    }

    private fun touchDaily(date: LocalDate) {
        dailyAccess.remove(date)
        dailyAccess.add(date)
        while (dailyAccess.size > DAILY_CACHE_SIZE) {
            val evicted = dailyAccess.first()
            dailyAccess.remove(evicted)
            dailyLoadedRevision.remove(evicted)
            mutableState.update { it.copy(dailyTracks = it.dailyTracks - evicted, dailyErrors = it.dailyErrors - evicted) }
        }
    }

    private fun invalidateDaily(clear: Boolean) {
        dailyGeneration++
        dailyJobs.values.forEach { it.cancel() }
        dailyJobs.clear()
        dailyLoadedRevision.clear()
        if (clear) dailyAccess.clear()
        mutableState.update {
            it.copy(
                dailyTracks = if (clear) emptyMap() else it.dailyTracks,
                dailyLoading = emptySet(),
                dailyErrors = emptyMap(),
                dailyRevision = it.dailyRevision + 1,
            )
        }
    }

    fun selectTrack(track: MusicArchiveTrack) {
        mutableState.update { it.copy(selectedTrack = track) }
        loadTrackHistory(track.reference())
    }

    private fun observeCollection() {
        collectionReadJob?.cancel()
        collectionReadJob = viewModelScope.launch {
            collection.collection.catch { mutableState.update { it.copy(collectionError = "珍藏读取失败，请重试") } }
                .collect { entries -> mutableState.update { it.copy(collection = entries, collectionError = null) } }
        }
    }

    fun loadTrackHistory(reference: MusicArchiveTrackReference, more: Boolean = false) {
        val previous = mutableState.value.trackHistory?.takeIf { it.reference.sameSong(reference) }
        if (more && (mutableState.value.trackHistoryLoading || previous?.nextBefore == null)) return
        trackReadJob?.cancel()
        val request = ++trackGeneration
        val current = mutableState.value
        mutableState.update {
            it.copy(trackHistory = previous, trackHistoryLoading = true, trackHistoryError = null)
        }
        trackReadJob = viewModelScope.launch {
            try {
                val result = archive.trackHistory(
                    reference,
                    if (more) previous?.nextBefore else null,
                    current.today,
                    current.includeShortListening,
                )
                if (request == trackGeneration) mutableState.update {
                    it.copy(
                        trackHistory = result.copy(days = if (more) (previous?.days.orEmpty() + result.days).distinctBy { day -> day.date } else result.days),
                        trackHistoryLoading = false,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == trackGeneration) mutableState.update {
                    it.copy(trackHistoryLoading = false, trackHistoryError = "歌曲历程读取失败，请重试")
                }
            }
        }
    }

    fun collectTrack(reference: MusicArchiveTrackReference) {
        if (mutableState.value.collectionSaving) return
        val selected = mutableState.value.collection.none { it.sameSong(reference) }
        mutableState.update { it.copy(collectionSaving = true) }
        viewModelScope.launch {
            try {
                collection.setCollected(reference, selected)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.update { it.copy(collectionError = "珍藏未保存，请重试") }
            } finally {
                mutableState.update { it.copy(collectionSaving = false) }
            }
        }
    }

    fun moveCollectedTrack(reference: MusicArchiveTrackReference, direction: Int) {
        if (mutableState.value.collectionSaving) return
        mutableState.update { it.copy(collectionSaving = true) }
        viewModelScope.launch {
            try {
                collection.move(reference, direction)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutableState.update { it.copy(collectionError = "顺序未保存，请重试") }
            } finally {
                mutableState.update { it.copy(collectionSaving = false) }
            }
        }
    }

    fun play(reference: MusicArchiveTrackReference) {
        cancelReplay()
        val request = ++replayGeneration
        mutableState.update { it.copy(operation = "正在准备原来源歌曲", feedback = null, canOpenPlayer = false) }
        val reservation = replay.reserve()
        replayJob = viewModelScope.launch {
            try {
                val result = replay.play(reference.eventId, LocalDate.parse(reference.activityDate))
                if (request == replayGeneration) mutableState.update {
                    it.copy(
                        operation = null,
                        feedback = result.message,
                        canOpenPlayer = result.status == HistoryReplayStatus.STARTED,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (request == replayGeneration) mutableState.update {
                    it.copy(operation = null, feedback = "回听准备失败，请稍后重试")
                }
            }
        }.also { it.invokeOnCompletion { reservation.close() } }
    }

    internal val replayIdle: Boolean get() = replayJob?.isActive != true && state.value.operation == null

    fun cancelReplay() = cancelReplay(cancelShared = true)

    internal fun cancelReplay(cancelShared: Boolean) {
        replayGeneration++
        replayJob?.cancel()
        if (cancelShared) replay.cancel()
        mutableState.update { it.copy(operation = null) }
    }

    override fun onCleared() {
        dailyJobs.values.forEach { it.cancel() }
        curveReadJob?.cancel()
        replayJob?.cancel()
        replay.cancel()
        super.onCleared()
    }

    private companion object {
        const val DAILY_PAGE_SIZE = 12
        const val DAILY_CACHE_SIZE = 24
    }
}
