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
import com.songguomusic.app.data.remote.NeteaseCommentSort
import com.songguomusic.app.data.remote.NeteaseSongComment
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.QishuiCommentFeed
import com.songguomusic.app.data.remote.QishuiCommentsRepository
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.components.NeteaseCommentsSheet
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Composable
internal fun QishuiSongCommentsSheet(
    song: Song,
    glassColor: Color,
    isFavorite: Boolean?,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    viewModel: QishuiCommentsViewModel = hiltViewModel(),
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
            sort = NeteaseCommentSort.RECOMMENDED,
            availableSorts = listOf(NeteaseCommentSort.RECOMMENDED),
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
            onSendComment = { content, replyId, rootId ->
                viewModel.post(song, content, replyId, rootId)
            },
            onToggleLike = { comment ->
                if (loggedIn) viewModel.toggleLike(song, comment)
                else AppNoticeCenter.post("请先登录汽水音乐再点赞评论", failure = true)
            },
            onLoadReplies = null,
            onLoadMoreReplies = null,
            onToggleFavorite = onToggleFavorite,
            lazyVoicePlayer = true,
            providerName = "汽水音乐",
            onRetryInitial = { viewModel.retry(song) },
            postedRevision = state?.postedRevision,
        )
    }
}

internal data class QishuiCommentsUiState(
    val songKey: String? = null,
    val feed: QishuiCommentFeed? = null,
    val loading: Boolean = false,
    val posting: Boolean = false,
    val error: String? = null,
    val postedRevision: Long = 0L,
)

@HiltViewModel
internal class QishuiCommentsViewModel @Inject constructor(
    private val repository: QishuiCommentsRepository,
    accounts: PlatformAccountRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(QishuiCommentsUiState())
    val state = mutableState.asStateFlow()
    private val mutableLoggedIn = MutableStateFlow(false)
    val loggedIn = mutableLoggedIn.asStateFlow()

    private var activeSong: Song? = null
    private var accountOwner: String? = null
    private var accountGeneration: String? = null
    private var loadJob: Job? = null
    private var postJob: Job? = null
    private val likeInFlight = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            accounts.session(MusicSource.QISHUI)
                .map { session ->
                    session?.takeIf { it.loggedIn && it.credentialGeneration.isNotBlank() }?.let {
                        it.userId.takeIf(String::isNotBlank) to it.credentialGeneration
                    }
                }
                .distinctUntilChanged()
                .collect { identity ->
                    val changed = accountGeneration != identity?.second
                    accountOwner = identity?.first
                    accountGeneration = identity?.second
                    mutableLoggedIn.value = identity != null
                    if (changed) {
                        likeInFlight.clear()
                        activeSong?.let { open(it) }
                    }
                }
        }
    }

    fun open(song: Song) {
        activeSong = song
        loadJob?.cancel()
        postJob?.cancel()
        likeInFlight.clear()
        mutableState.value = QishuiCommentsUiState(songKey = song.platformRowKey())
        load(song)
    }

    fun close(songKey: String) {
        if (state.value.songKey != songKey) return
        activeSong = null
        loadJob?.cancel()
        postJob?.cancel()
        likeInFlight.clear()
        mutableState.value = QishuiCommentsUiState()
    }

    fun retry(song: Song) {
        if (state.value.songKey != song.platformRowKey() || state.value.loading) return
        mutableState.update { it.copy(error = null) }
        load(song)
    }

    fun load(song: Song) {
        val before = state.value
        val key = song.platformRowKey()
        if (before.songKey != key || before.loading) return
        if (before.feed != null && !before.feed.hasMore) return
        mutableState.value = before.copy(loading = true, error = null)
        loadJob = viewModelScope.launch {
            try {
                val feed = repository.load(song, before.feed)
                ensureActive()
                mutableState.update { current ->
                    if (current.songKey != key) current
                    else current.copy(feed = feed, loading = false, error = null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                val message = (failure as? CatalogLoadException)?.message
                    ?: "汽水音乐评论加载失败，请稍后重试"
                mutableState.update { current ->
                    if (current.songKey != key) current
                    else current.copy(loading = false, error = message)
                }
            }
        }
    }

    fun post(song: Song, content: String, replyId: Long?, rootId: Long?) {
        val key = song.platformRowKey()
        if (state.value.songKey != key || postJob?.isActive == true || content.isBlank()) return
        val generation = accountGeneration ?: run {
            AppNoticeCenter.post("请先登录汽水音乐再发表评论", failure = true)
            return
        }
        val owner = accountOwner
        if (replyId != null || rootId != null) {
            AppNoticeCenter.post("汽水音乐当前仅支持发表主评论", failure = true)
            return
        }
        mutableState.update { it.copy(posting = true) }
        postJob = viewModelScope.launch {
            try {
                val created = repository.postComment(song, content, owner, generation)
                ensureActive()
                mutableState.update { current ->
                    if (current.songKey != key) current else {
                        val existing = current.feed
                        val updatedFeed = if (existing == null) {
                            QishuiCommentFeed(key, listOf(created), 1L, "", hasMore = false)
                        } else {
                            val nextComments = listOf(created) + existing.comments.filterNot {
                                it.opaqueId == created.opaqueId
                            }
                            existing.copy(
                                comments = nextComments,
                                total = maxOf((existing.total ?: 0L) + 1L, nextComments.size.toLong()),
                            )
                        }
                        current.copy(
                            feed = updatedFeed,
                            posting = false,
                            postedRevision = current.postedRevision + 1L,
                        )
                    }
                }
                AppNoticeCenter.post("评论已发布")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                mutableState.update { if (it.songKey == key) it.copy(posting = false) else it }
                AppNoticeCenter.post((failure as? CatalogLoadException)?.message ?: "发表评论失败，请重试", failure = true)
            }
        }
    }

    fun toggleLike(song: Song, comment: NeteaseSongComment) {
        val key = song.platformRowKey()
        if (state.value.songKey != key) return
        val commentId = comment.opaqueId ?: comment.id.takeIf { it > 0L }?.toString() ?: return
        val generation = accountGeneration ?: run {
            AppNoticeCenter.post("请先登录汽水音乐再点赞评论", failure = true)
            return
        }
        val owner = accountOwner
        if (!likeInFlight.add(commentId)) return
        val desired = !comment.liked
        applyLikeState(key, commentId, desired)
        viewModelScope.launch {
            try {
                repository.toggleLike(song, commentId, desired, owner, generation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (accountGeneration == generation) {
                    applyLikeState(key, commentId, !desired)
                }
                AppNoticeCenter.post((failure as? CatalogLoadException)?.message ?: "评论点赞失败，请稍后重试", failure = true)
            } finally {
                likeInFlight.remove(commentId)
            }
        }
    }

    private fun applyLikeState(songKey: String, commentId: String, liked: Boolean) {
        mutableState.update { current ->
            val feed = current.feed?.takeIf { current.songKey == songKey } ?: return@update current
            val next = feed.comments.map { item ->
                val id = item.opaqueId ?: item.id.toString()
                if (id != commentId || item.liked == liked) item else {
                    val delta = if (liked) 1L else -1L
                    item.copy(liked = liked, likedCount = (item.likedCount + delta).coerceAtLeast(0L))
                }
            }
            current.copy(feed = feed.copy(comments = next))
        }
    }
}
