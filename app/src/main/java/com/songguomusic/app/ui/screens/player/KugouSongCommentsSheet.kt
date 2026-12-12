package com.songguomusic.app.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.KugouCommentEntry
import com.songguomusic.app.data.remote.KugouCommentTarget
import com.songguomusic.app.data.remote.KugouCommentsRepository
import com.songguomusic.app.data.remote.NeteaseCommentSort
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.ui.components.NeteaseCommentsSheet
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Composable
internal fun KugouSongCommentsSheet(
    song: Song,
    glassColor: Color,
    isFavorite: Boolean?,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    rasterizeRepliesBackdrop: Boolean = false,
    viewModel: KugouCommentsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val canPost by viewModel.canPost.collectAsStateWithLifecycle()
    val commentsKey = song.kugouCommentsKey()
    LaunchedEffect(commentsKey) { viewModel.open(song) }
    val matches = state.songKey == commentsKey
    NeteaseCommentsSheet(
        song = song,
        comments = if (matches) state.comments else emptyList(),
        totalCount = if (matches) state.totalCount else 0L,
        sort = NeteaseCommentSort.RECOMMENDED,
        initialLoading = !matches || state.initialLoading,
        loadingMore = matches && state.loadingMore,
        hasMore = matches && state.hasMore,
        posting = matches && state.posting,
        errorMessage = state.errorMessage.takeIf { matches },
        paginationErrorMessage = state.paginationErrorMessage.takeIf { matches },
        replyThreads = if (matches) state.replyThreads else emptyMap(),
        isLoggedIn = canPost,
        isFavorite = isFavorite,
        glassColor = glassColor,
        onDismiss = onDismiss,
        onSortSelected = {},
        onLoadMore = { viewModel.loadMore(song) },
        onSendComment = { content, replyId, rootId -> viewModel.post(song, content, replyId, rootId) },
        onToggleLike = null,
        onLoadReplies = { viewModel.loadFloor(song, it, more = false) },
        onLoadMoreReplies = { viewModel.loadFloor(song, it, more = true) },
        onToggleFavorite = onToggleFavorite,
        rasterizeRepliesBackdrop = rasterizeRepliesBackdrop,
        lazyVoicePlayer = true,
        availableSorts = listOf(NeteaseCommentSort.RECOMMENDED),
        providerName = "酷狗",
        onRetryInitial = { viewModel.retry(song) },
        postedRevision = state.postedRevision.takeIf { matches },
    )
}

@HiltViewModel
internal class KugouCommentsViewModel @Inject constructor(
    private val repository: KugouCommentsRepository,
    accounts: PlatformAccountRepository,
) : ViewModel() {
    private val mutableState = MutableStateFlow(NeteaseCommentsUiState())
    val state = mutableState.asStateFlow()
    private val mutableCanPost = MutableStateFlow(false)
    val canPost = mutableCanPost.asStateFlow()

    private var song: Song? = null
    private var userId: String? = null
    private var target: KugouCommentTarget? = null
    private var entries = emptyMap<Long, KugouCommentEntry>()
    private var feedJob: Job? = null
    private var postJob: Job? = null
    private val floorJobs = mutableMapOf<Long, Job>()

    init {
        viewModelScope.launch {
            accounts.session(MusicSource.KUGOU)
                .map { session -> session?.userId?.takeIf { session.loggedIn && session.writeReady && it.isNotBlank() } }
                .distinctUntilChanged()
                .collect { currentUser ->
                    if (userId != currentUser) {
                        userId = currentUser
                        mutableCanPost.value = currentUser != null
                        song?.let(::reset)
                    }
                }
        }
    }

    fun open(song: Song) {
        if (state.value.songKey != song.kugouCommentsKey()) {
            reset(song)
        } else if (state.value.pageNumber == 0 && feedJob?.isActive != true) {
            loadFeed(song, page = 1)
        }
    }

    fun retry(song: Song) {
        if (state.value.songKey == song.kugouCommentsKey() && feedJob?.isActive != true) loadFeed(song, page = 1)
    }

    fun loadMore(song: Song) {
        val current = state.value
        if (current.songKey != song.kugouCommentsKey() || !current.hasMore || feedJob?.isActive == true) return
        loadFeed(song, page = current.pageNumber + 1)
    }

    fun loadFloor(song: Song, commentId: Long, more: Boolean) {
        if (state.value.songKey != song.kugouCommentsKey() || floorJobs[commentId]?.isActive == true) return
        val entry = entries[commentId] ?: return
        val current = state.value.replyThreads[commentId]
        if (more && current?.hasMore != true) return
        if (!more && current?.nextCursor != null && current.errorMessage == null) return
        val page = if (more) current?.nextCursor?.toIntOrNull() ?: return else 1
        loadFloorPage(song, entry, page)
    }

    fun post(song: Song, content: String, replyId: Long?, rootId: Long?) {
        if (state.value.songKey != song.kugouCommentsKey() || postJob?.isActive == true || content.isBlank()) return
        val author = userId ?: return
        val ownerId = rootId ?: replyId
        val owner = ownerId?.let(entries::get)
        val nested = if (ownerId != null && replyId != null && replyId != ownerId) {
            state.value.replyThreads[ownerId]?.replies?.firstOrNull { it.id == replyId }
        } else null
        val destination = if (ownerId == null) target else owner?.target
        if (destination == null || (replyId != null && replyId != ownerId && nested == null)) {
            mutableState.update { it.copy(posting = false, errorMessage = "酷狗未提供这条评论的发布入口") }
            return
        }
        mutableState.update { it.copy(posting = true, errorMessage = null) }
        postJob = viewModelScope.launch {
            try {
                repository.post(song, destination, content, owner, nested, author)
                mutableState.update { it.copy(posting = false, postedRevision = it.postedRevision + 1L) }
                if (owner == null) loadFeed(song, page = 1)
                else loadFloorPage(song, owner, page = 1)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.update {
                    it.copy(
                        posting = false,
                        errorMessage = failure.commentMessage("酷狗评论发送结果未确认，请先查看评论列表"),
                    )
                }
            }
        }
    }

    private fun reset(song: Song) {
        this.song = song
        feedJob?.cancel()
        postJob?.cancel()
        floorJobs.values.forEach { it.cancel() }
        floorJobs.clear()
        entries = emptyMap()
        target = null
        mutableState.value = NeteaseCommentsUiState(songKey = song.kugouCommentsKey(), initialLoading = true)
        loadFeed(song, page = 1)
    }

    private fun loadFeed(song: Song, page: Int) {
        feedJob?.cancel()
        mutableState.update {
            it.copy(
                initialLoading = page == 1 && it.comments.isEmpty(),
                loadingMore = page > 1,
                errorMessage = if (page == 1) null else it.errorMessage,
                paginationErrorMessage = null,
            )
        }
        feedJob = viewModelScope.launch {
            try {
                val result = repository.loadPage(song, page)
                val newEntries = result.entries.associateBy { it.comment.id }
                val ordered = if (page == 1) newEntries else entries + newEntries
                val continues = result.hasMore && (page == 1 || ordered.size > entries.size)
                entries = ordered
                target = result.target ?: target
                mutableState.update {
                    it.copy(
                        comments = ordered.values.map(KugouCommentEntry::comment),
                        totalCount = maxOf(result.total, ordered.size.toLong()),
                        pageNumber = page,
                        hasMore = continues,
                        initialLoading = false,
                        loadingMore = false,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = failure.commentMessage("酷狗评论加载失败，请稍后重试")
                mutableState.update {
                    it.copy(
                        initialLoading = false,
                        loadingMore = false,
                        errorMessage = if (page == 1) message else it.errorMessage,
                        paginationErrorMessage = message.takeIf { page > 1 },
                    )
                }
            }
        }
    }

    private fun loadFloorPage(song: Song, entry: KugouCommentEntry, page: Int) {
        val id = entry.comment.id
        floorJobs[id]?.cancel()
        val before = state.value.replyThreads[id] ?: NeteaseCommentRepliesUiState(commentId = id)
        updateFloor(before.copy(loading = page == 1, loadingMore = page > 1, errorMessage = null))
        floorJobs[id] = viewModelScope.launch {
            try {
                val result = repository.loadFloor(song, entry, page)
                val replies = if (page == 1) result.replies else {
                    (before.replies + result.replies).distinctBy { it.id }
                }
                val continues = result.hasMore && (page == 1 || replies.size > before.replies.size)
                updateFloor(
                    before.copy(
                        replies = replies,
                        totalCount = maxOf(result.total, replies.size.toLong()),
                        hasMore = continues,
                        nextCursor = (page + 1).toString(),
                        loading = false,
                        loadingMore = false,
                        errorMessage = null,
                    ),
                )
                if (page == 1) updateReplyCount(id, result.total)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                updateFloor(
                    before.copy(
                        loading = false,
                        loadingMore = false,
                        errorMessage = failure.commentMessage("酷狗回复加载失败，请稍后重试"),
                    ),
                )
            }
        }
    }

    private fun updateFloor(floor: NeteaseCommentRepliesUiState) {
        mutableState.update { it.copy(replyThreads = it.replyThreads + (floor.commentId to floor)) }
    }

    private fun updateReplyCount(commentId: Long, total: Long) {
        val entry = entries[commentId] ?: return
        val comment = entry.comment.copy(replyCount = total)
        entries = entries + (commentId to entry.copy(comment = comment))
        mutableState.update { state ->
            state.copy(comments = state.comments.map { if (it.id == commentId) comment else it })
        }
    }
}

private fun Song.kugouCommentsKey(): String {
    val release = platformData["album_audio_id"] ?: "hash:${platformData["album_id"] ?: catalogAlbum?.id.orEmpty()}"
    return "$stableKey:$release"
}

private fun Exception.commentMessage(fallback: String): String =
    (this as? IllegalStateException)?.message?.takeIf {
        it.startsWith("酷狗") || it.startsWith("这首酷狗") || it.startsWith("登录酷狗")
    } ?: fallback
