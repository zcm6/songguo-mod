package com.songguomusic.app.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.NeteaseCommentSort
import com.songguomusic.app.data.remote.QqCommentFeed
import com.songguomusic.app.data.remote.QqCommentsRepository
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.ui.components.NeteaseCommentsSheet
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@Composable
internal fun QqSongCommentsSheet(
    song: Song,
    glassColor: Color,
    isFavorite: Boolean?,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    viewModel: QqCommentsViewModel = hiltViewModel(),
) {
    val songKey = song.platformRowKey()
    DisposableEffect(viewModel, songKey) {
        viewModel.open(song)
        onDispose { viewModel.close(songKey) }
    }
    val current by viewModel.state.collectAsStateWithLifecycle()
    val state = current.takeIf { it.songKey == songKey }
    val feed = state?.feed
    key(songKey) {
        NeteaseCommentsSheet(
            song = song,
            comments = feed?.comments.orEmpty(),
            totalCount = feed?.total,
            sort = NeteaseCommentSort.LATEST,
            availableSorts = listOf(NeteaseCommentSort.LATEST),
            initialLoading = feed == null && state?.loading != false,
            loadingMore = feed != null && state?.loading == true,
            hasMore = feed?.next != null,
            posting = false,
            errorMessage = state?.error.takeIf { feed == null },
            paginationErrorMessage = state?.error.takeIf { feed != null },
            replyThreads = emptyMap(),
            isLoggedIn = false,
            isFavorite = isFavorite,
            glassColor = glassColor,
            onDismiss = onDismiss,
            onSortSelected = {},
            onLoadMore = { viewModel.load(song) },
            onSendComment = null,
            onToggleLike = null,
            onLoadReplies = null,
            onLoadMoreReplies = null,
            onToggleFavorite = onToggleFavorite,
            lazyVoicePlayer = true,
            providerName = "QQ 音乐",
            onRetryInitial = { viewModel.load(song) },
        )
    }
}

internal data class QqCommentsUiState(
    val songKey: String? = null,
    val feed: QqCommentFeed? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
internal class QqCommentsViewModel @Inject constructor(private val repository: QqCommentsRepository) : ViewModel() {
    private val mutableState = MutableStateFlow(QqCommentsUiState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null

    fun open(song: Song) {
        job?.cancel()
        mutableState.value = QqCommentsUiState(songKey = song.platformRowKey())
        load(song)
    }

    fun close(songKey: String) {
        if (state.value.songKey != songKey) return
        job?.cancel()
        mutableState.value = QqCommentsUiState()
    }

    fun load(song: Song) {
        val before = state.value
        if (before.songKey != song.platformRowKey() || before.loading) return
        if (before.feed != null && before.feed.next == null) return
        mutableState.value = before.copy(loading = true, error = null)
        job = viewModelScope.launch {
            try {
                val feed = repository.load(song, before.feed)
                ensureActive()
                mutableState.value = before.copy(feed = feed, error = null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                mutableState.value = before.copy(error = (failure as? CatalogLoadException)?.message
                    ?: "QQ 音乐评论加载失败，请稍后重试")
            }
        }
    }
}
