package com.songguomusic.app.ui.screens.player

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.supportsSongComments
import com.songguomusic.app.ui.components.NeteaseCommentsSheet

/** Opens metadata for a list selection; never changes the current song or playback queue. */
@Composable
internal fun SelectedSongCommentsSheet(
    song: Song,
    glassColor: Color,
    onDismiss: () -> Unit,
    viewModel: NowPlayingViewModel = hiltViewModel(key = "list-song-comments"),
) {
    if (!song.supportsSongComments()) return
    val favorite = rememberPlayerSongFavorite(song, viewModel)
    val actionScope = key(song.platformRowKey()) { rememberCoroutineScope() }
    val toggleFavorite = { viewModel.togglePlayerFavorite(song, favorite, requirePlayingSong = false, scope = actionScope) }
    if (song.source == MusicSource.QQ) {
        QqSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = favorite?.liked,
            onDismiss = onDismiss,
            onToggleFavorite = toggleFavorite,
            viewModel = hiltViewModel(key = "catalog-qq-comments"),
        )
        return
    }
    if (song.source == MusicSource.KUGOU) {
        KugouSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = favorite?.liked,
            onDismiss = onDismiss,
            onToggleFavorite = toggleFavorite,
            viewModel = hiltViewModel(key = "catalog-kugou-comments"),
        )
        return
    }
    if (song.source == MusicSource.QISHUI) {
        QishuiSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = favorite?.liked,
            onDismiss = onDismiss,
            onToggleFavorite = toggleFavorite,
            viewModel = hiltViewModel(key = "catalog-qishui-comments"),
        )
        return
    }
    if (song.source == MusicSource.BODIAN) {
        BodianSongCommentsSheet(
            song = song,
            glassColor = glassColor,
            isFavorite = favorite?.liked,
            onDismiss = onDismiss,
            onToggleFavorite = toggleFavorite,
            viewModel = hiltViewModel(key = "catalog-bodian-comments"),
        )
        return
    }
    val state by viewModel.commentsUiState.collectAsStateWithLifecycle()
    val loggedIn by viewModel.neteaseLoggedIn.collectAsStateWithLifecycle()
    LaunchedEffect(song.stableKey) { viewModel.ensureComments(song) }
    val matches = state.songKey == song.stableKey
    NeteaseCommentsSheet(
        song = song,
        lazyVoicePlayer = true,
        comments = if (matches) state.comments else emptyList(),
        totalCount = if (matches) state.totalCount else 0L,
        sort = state.sort,
        initialLoading = !matches || state.initialLoading,
        loadingMore = matches && state.loadingMore,
        hasMore = matches && state.hasMore,
        posting = matches && state.posting,
        errorMessage = state.errorMessage.takeIf { matches },
        paginationErrorMessage = state.paginationErrorMessage.takeIf { matches },
        replyThreads = if (matches) state.replyThreads else emptyMap(),
        isLoggedIn = loggedIn,
        isFavorite = favorite?.liked,
        glassColor = glassColor,
        onDismiss = onDismiss,
        onSortSelected = { viewModel.selectCommentSort(song, it) },
        onLoadMore = { viewModel.loadMoreComments(song) },
        onSendComment = { content, replyId, rootId ->
            viewModel.sendComment(song, content, replyId, rootId)
        },
        onToggleLike = { comment ->
            if (loggedIn) viewModel.toggleCommentLike(song, comment.id)
        },
        onLoadReplies = { viewModel.loadCommentReplies(song, it) },
        onLoadMoreReplies = { viewModel.loadMoreCommentReplies(song, it) },
        onToggleFavorite = toggleFavorite,
    )
}
