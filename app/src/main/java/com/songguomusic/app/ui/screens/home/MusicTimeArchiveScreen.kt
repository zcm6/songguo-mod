package com.songguomusic.app.ui.screens.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.musicarchive.MusicArchiveTrack
import com.songguomusic.app.data.musicarchive.MusicArchiveTrackReference
import com.songguomusic.app.ui.motion.LocalPagerTapRecovery
import com.songguomusic.app.ui.motion.LocalRootArchiveRetentionSlot
import com.songguomusic.app.ui.motion.RegisterRootArchiveReadiness
import com.songguomusic.app.ui.motion.RootArchiveRetentionSlot
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.StateFlow

/** Retained Root pages keep their draft and selection while yielding input offscreen. */
internal val LocalMusicArchivePageActive = compositionLocalOf { true }

/** A visible incoming page may accept a tap before it owns global Back or modal input. */
internal val LocalMusicArchiveBackOwner = compositionLocalOf { true }

@Composable
internal fun ArchiveInputModal(visible: Boolean, content: @Composable () -> Unit) {
    if (visible && LocalMusicArchivePageActive.current && LocalMusicArchiveBackOwner.current) {
        CompositionLocalProvider(LocalPagerTapRecovery provides null, content = content)
    }
}

data class MusicArchiveActions(
    val track: (MusicArchiveTrack) -> Unit = {},
    val play: (MusicArchiveTrackReference) -> Unit = {},
    val day: (LocalDate) -> Unit = {},
    val player: () -> Unit = {},
    val loadDaily: (LocalDate) -> Unit = {},
    val moreDaily: (LocalDate) -> Unit = {},
    val cancelReplay: () -> Unit = {},
    val loadTrack: (MusicArchiveTrackReference) -> Unit = {},
    val moreTrackDays: (MusicArchiveTrackReference) -> Unit = {},
    val collectTrack: (MusicArchiveTrackReference) -> Unit = {},
    val moveCollectedTrack: (MusicArchiveTrackReference, Int) -> Unit = { _, _ -> },
    val curveMonth: (YearMonth) -> Unit = {},
    val refreshCurve: () -> Unit = {},
)

/** Production entry for the listening archive. */
@Composable
fun MusicTimeArchiveScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: MusicArchiveViewModel = hiltViewModel(),
    historyViewModel: ListeningHistoryDetailViewModel = hiltViewModel(),
    isPageActive: Boolean = true,
    contentBottomPadding: Dp = 140.dp,
    browseBottomPadding: (() -> Dp)? = null,
    onScrollAtTopChanged: (Boolean) -> Unit = {},
    ownsBack: Boolean = isPageActive,
) {
    val slot = LocalRootArchiveRetentionSlot.current
    val listeningWall: HomeListeningWallViewModel = hiltViewModel(key = "archive_listening_wall")
    val offscreen = slot?.offscreen?.value == true
    DisposableEffect(viewModel, isPageActive, offscreen) {
        viewModel.setPageActive(isPageActive && !offscreen)
        onDispose { viewModel.setPageActive(false) }
    }
    val state = archiveUiValue(viewModel.state, slot)
    val history = archiveUiValue(historyViewModel.state, slot)
    if (slot != null) {
        DisposableEffect(slot, historyViewModel) {
            slot.quietReplayGeneration = { historyViewModel.replayActivity.value.quietGeneration }
            onDispose { slot.quietReplayGeneration = null }
        }
        LaunchedEffect(slot, historyViewModel) {
            historyViewModel.replayActivity.collect {
                if (it.pending > 0) slot.retention.replayChanged(slot)
            }
        }
        LaunchedEffect(slot, viewModel, state.today, state.includeShortListening, state.excludedSources) {
            viewModel.state.collect {
                if (it.today != state.today || it.includeShortListening != state.includeShortListening ||
                    it.excludedSources != state.excludedSources
                ) {
                    slot.retention.release(slot)
                }
            }
        }
        RegisterRootArchiveReadiness(RootArchiveRetentionSlot.Readiness.Screen) {
            val archiveNow = viewModel.state.value
            val historyNow = historyViewModel.state.value
            viewModel.replayIdle && historyViewModel.replayIdle && listeningWall.replayIdle &&
                archiveNow.today == state.today && archiveNow.includeShortListening == state.includeShortListening &&
                archiveNow.excludedSources == state.excludedSources &&
                !archiveNow.curveLoading && !archiveNow.collectionSaving &&
                archiveNow.curveError == null &&
                archiveNow.selectedTrack == null && archiveNow.feedback == null &&
                historyNow.date == archiveNow.today && !historyNow.loading && !historyNow.loadingMore &&
                historyNow.focusedEventId == null && !historyNow.canReturnToSearch && historyNow.feedback == null
        }
    }
    if (!offscreen) ArchiveHistoryLifetime(viewModel, historyViewModel, state.today, slot, slot?.bodyEpoch?.intValue)
    LaunchedEffect(listeningWall, isPageActive) { if (!isPageActive) listeningWall.cancelOwnReplay() }
    DisposableEffect(listeningWall) {
        onDispose { listeningWall.cancelOwnReplay() }
    }
    val actions = MusicArchiveActions(
        track = viewModel::selectTrack,
        play = viewModel::play,
        day = { historyViewModel.showDay(it) },
        player = { viewModel.cancelReplay(); onOpenPlayer() },
        loadDaily = viewModel::loadDaily,
        moreDaily = viewModel::loadMoreDaily,
        cancelReplay = viewModel::cancelReplay,
        loadTrack = { viewModel.loadTrackHistory(it) },
        moreTrackDays = { viewModel.loadTrackHistory(it, more = true) },
        collectTrack = viewModel::collectTrack,
        moveCollectedTrack = viewModel::moveCollectedTrack,
        curveMonth = viewModel::showCurveMonth,
        refreshCurve = { viewModel.refreshCurve() },
    )
    ArchiveRecordsContent(
        state,
        history,
        actions,
        ArchiveHistoryActions(
            historyViewModel::search,
            { historyViewModel.showDay(it) },
            historyViewModel::refresh,
            historyViewModel::loadMore,
            historyViewModel::play,
            historyViewModel::enqueueNext,
            { historyViewModel.playDay(state.excludedSources) },
            historyViewModel::cancelReplay,
            { historyViewModel.showDay(it.date, it.eventId) },
        ),
        glassColor = playbackGlassColor,
        isPageActive = isPageActive,
        ownsBack = ownsBack,
        contentBottomPadding = contentBottomPadding,
        browseBottomPadding = browseBottomPadding,
        onScrollAtTopChanged = onScrollAtTopChanged,
        listeningWallViewModel = listeningWall,
    )
}

/** The native item can outlive the ordinary history lifetime for one offscreen hold. */
@Composable
private fun ArchiveHistoryLifetime(
    viewModel: MusicArchiveViewModel,
    historyViewModel: ListeningHistoryDetailViewModel,
    today: LocalDate,
    slot: RootArchiveRetentionSlot?,
    bodyEpoch: Int?,
) {
    fun cancelQuietReplay(slot: RootArchiveRetentionSlot) {
        slot.replayGeneration = slot.replayGeneration?.let(historyViewModel::cancelSharedReplayIfStillQuiet)
        if (slot.replayGeneration == null) slot.retention.release(slot)
    }
    LaunchedEffect(historyViewModel) {
        val restored = slot?.takeIf { it.parked }
        if (restored == null) {
            historyViewModel.initialize(today)
        } else {
            restored.parked = false
            cancelQuietReplay(restored)
            historyViewModel.initialize(today, cancelShared = false)
        }
    }
    DisposableEffect(viewModel, historyViewModel) {
        onDispose {
            val retiring = slot?.takeIf { it.offscreen.value || it.bodyEpoch.intValue != bodyEpoch }
            if (retiring == null) {
                viewModel.cancelReplay()
                historyViewModel.leave()
            } else {
                retiring.parked = true
                cancelQuietReplay(retiring)
                viewModel.cancelReplay(cancelShared = false)
                historyViewModel.leave(cancelShared = false)
            }
        }
    }
}

/** Drops ordinary Compose collectors while the retained item is wholly outside the Pager range. */
@Composable
private fun <T> archiveUiValue(flow: StateFlow<T>, slot: RootArchiveRetentionSlot?): T {
    if (slot == null) return flow.collectAsStateWithLifecycle().value
    var lastValue by remember(flow) { mutableStateOf(flow.value) }
    if (slot.offscreen.value) return lastValue
    val value by flow.collectAsStateWithLifecycle()
    SideEffect { lastValue = value }
    return value
}
