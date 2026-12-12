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
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.BodianCommentFeed
import com.songguomusic.app.data.remote.BodianCommentsRepository
import com.songguomusic.app.data.remote.NeteaseCommentSort
import com.songguomusic.app.data.remote.NeteaseSongComment
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.NeteaseCommentsSheet
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Composable
internal fun BodianSongCommentsSheet(
    song: Song,
    glassColor: Color,
    isFavorite: Boolean?,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    viewModel: BodianCommentsViewModel = hiltViewModel(),
) {
    val songKey = song.platformRowKey()
    DisposableEffect(viewModel, songKey) {
        viewModel.open(song)
        onDispose { viewModel.close(songKey) }
    }
    val current by viewModel.state.collectAsStateWithLifecycle()
    val loggedIn by viewModel.loggedIn.collectAsStateWithLifecycle()
    val state = current.takeIf { it.songKey == songKey }
    val feed = state?.feed
    key(songKey) {
        NeteaseCommentsSheet(
            song = song,
            comments = feed?.comments.orEmpty(),
            totalCount = feed?.total,
            sort = NeteaseCommentSort.HOT,
            availableSorts = listOf(NeteaseCommentSort.HOT),
            initialLoading = feed == null && state?.loading != false,
            loadingMore = feed != null && state?.loading == true,
            hasMore = feed?.hasMore == true,
            posting = state?.posting == true,
            errorMessage = state?.error.takeIf { feed == null },
            paginationErrorMessage = state?.error.takeIf { feed != null },
            replyThreads = emptyMap(),
            isLoggedIn = loggedIn,
            isFavorite = isFavorite,
            glassColor = glassColor,
            onDismiss = onDismiss,
            onSortSelected = {},
            onLoadMore = { viewModel.load(song) },
            onSendComment = { content, _, _ -> viewModel.post(song, content) },
            onToggleLike = { comment ->
                if (loggedIn) viewModel.toggleLike(song, comment)
                else AppNoticeCenter.post("请先登录波点音乐再点赞评论", failure = true)
            },
            onLoadReplies = null,
            onLoadMoreReplies = null,
            onToggleFavorite = onToggleFavorite,
            lazyVoicePlayer = true,
            providerName = "波点音乐",
            onRetryInitial = { viewModel.retry(song) },
            postedRevision = state?.postedRevision,
        )
    }
}

internal data class BodianCommentsUiState(
    val songKey: String? = null,
    val feed: BodianCommentFeed? = null,
    val loading: Boolean = false,
    val posting: Boolean = false,
    val error: String? = null,
    val postedRevision: Long = 0L,
)

@HiltViewModel
internal class BodianCommentsViewModel @Inject constructor(
    private val repository: BodianCommentsRepository,
    accounts: PlatformAccountRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(BodianCommentsUiState())
    val state = mutableState.asStateFlow()
    private val mutableLoggedIn = MutableStateFlow(false)
    val loggedIn = mutableLoggedIn.asStateFlow()

    private var activeSong: Song? = null
    private var loadJob: Job? = null
    private var postJob: Job? = null
    private val likeInFlight = mutableSetOf<Long>()

    init {
        viewModelScope.launch {
            accounts.session(MusicSource.BODIAN)
                .map { it?.loggedIn == true }
                .distinctUntilChanged()
                .collect { mutableLoggedIn.value = it }
        }
    }

    fun open(song: Song) {
        val key = song.platformRowKey()
        activeSong = song
        if (mutableState.value.songKey == key && (mutableState.value.feed != null || mutableState.value.loading)) return
        loadJob?.cancel()
        mutableState.value = BodianCommentsUiState(songKey = key, loading = true)
        load(song, reset = true)
    }

    fun close(songKey: String) {
        if (activeSong?.platformRowKey() == songKey) {
            loadJob?.cancel()
            loadJob = null
            activeSong = null
            mutableState.update { current ->
                if (current.songKey == songKey && current.loading) {
                    if (current.feed == null) BodianCommentsUiState() else current.copy(loading = false)
                } else current
            }
        }
    }

    fun retry(song: Song) {
        load(song, reset = true)
    }

    fun load(song: Song, reset: Boolean = false) {
        val key = song.platformRowKey()
        val current = mutableState.value
        if (!reset && (current.loading || current.feed?.hasMore == false)) return
        val previous = if (reset || current.songKey != key) null else current.feed
        loadJob?.cancel()
        mutableState.update {
            if (it.songKey == key) it.copy(loading = true, error = null)
            else BodianCommentsUiState(songKey = key, loading = true)
        }
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                val feed = repository.load(song, previous)
                if (mutableState.value.songKey == key) {
                    mutableState.update { it.copy(feed = feed, loading = false, error = null) }
                }
            } catch (cancelled: CancellationException) {
                if (loadJob === job && mutableState.value.songKey == key && mutableState.value.loading) {
                    mutableState.update { it.copy(loading = false) }
                }
                throw cancelled
            } catch (error: Exception) {
                if (mutableState.value.songKey == key) {
                    mutableState.update {
                        it.copy(loading = false, error = error.message ?: "读取波点音乐评论失败")
                    }
                }
            }
        }
        loadJob = job
    }

    fun toggleLike(song: Song, comment: NeteaseSongComment) {
        val key = song.platformRowKey()
        if (!likeInFlight.add(comment.id)) return
        val desired = !comment.liked
        viewModelScope.launch {
            try {
                repository.toggleLike(song, comment.id, desired)
                mutableState.update { current ->
                    if (current.songKey != key) current
                    else current.copy(
                        feed = current.feed?.copy(
                            comments = current.feed.comments.map { item ->
                                if (item.id != comment.id) item
                                else item.copy(
                                    liked = desired,
                                    likedCount = (item.likedCount + if (desired) 1L else -1L).coerceAtLeast(0L),
                                )
                            },
                        ),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AppNoticeCenter.post(error.message ?: "评论点赞失败", failure = true)
            } finally {
                likeInFlight.remove(comment.id)
            }
        }
    }

    fun post(song: Song, content: String) {
        val key = song.platformRowKey()
        if (mutableState.value.posting) return
        postJob?.cancel()
        mutableState.update { it.copy(posting = true) }
        postJob = viewModelScope.launch {
            try {
                val posted = repository.postComment(song, content)
                if (mutableState.value.songKey == key) {
                    mutableState.update { current ->
                        val existing = current.feed
                        val updatedFeed = if (existing != null) {
                            existing.copy(
                                comments = listOf(posted) + existing.comments.filterNot { it.id == posted.id },
                                total = (existing.total ?: existing.comments.size.toLong()) + 1L,
                            )
                        } else {
                            BodianCommentFeed(key, listOf(posted), total = 1L, nextPage = 2, hasMore = false)
                        }
                        current.copy(
                            feed = updatedFeed,
                            posting = false,
                            postedRevision = current.postedRevision + 1L,
                        )
                    }
                }
                AppNoticeCenter.post("评论已发表")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (mutableState.value.songKey == key) mutableState.update { it.copy(posting = false) }
                AppNoticeCenter.post(error.message ?: "发表评论失败", failure = true)
            }
        }
    }
}
