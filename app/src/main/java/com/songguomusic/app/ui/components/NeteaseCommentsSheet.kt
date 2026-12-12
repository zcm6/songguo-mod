package com.songguomusic.app.ui.components

import com.songguomusic.app.ui.theme.songTextColor
import android.net.Uri
import android.os.Build
import android.view.KeyEvent
import android.view.Window
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.trackSurfaceSource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.songguomusic.app.R
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.NeteaseCommentImage
import com.songguomusic.app.data.remote.NeteaseCommentReply
import com.songguomusic.app.data.remote.NeteaseCommentSort
import com.songguomusic.app.data.remote.NeteaseSongComment
import com.songguomusic.app.data.remote.NeteaseVoiceComment
import com.songguomusic.app.ui.glass.LocalGlassConfiguration
import com.songguomusic.app.ui.components.chrome.LocalSongChromeDark
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.player.NeteaseCommentRepliesUiState
import com.songguomusic.app.util.ArtworkRequest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import coil3.request.crossfade

private val CommentsText: Color
    @Composable get() = playbackGlassForegroundColor(SoftLiquidPearlWhite.copy(alpha = 0.98f))
private val CommentsSecondaryText: Color
    @Composable get() = playbackGlassForegroundColor(SoftLiquidPearlWhite.copy(alpha = 0.66f))
private val CommentsDivider = SoftLiquidPearlWhite.copy(alpha = 0.13f)

private data class CommentReplyTarget(
    val commentId: Long,
    val nickname: String,
    /** Root comment whose floor must be refreshed after replying to this target. */
    val threadRootCommentId: Long,
)

internal data class CommentSortFeed(
    val comments: List<NeteaseSongComment>,
    val errorMessage: String?,
)

internal fun commentSortFeedForPage(
    pageSort: NeteaseCommentSort,
    activeSort: NeteaseCommentSort,
    liveFeed: CommentSortFeed?,
    lastShown: CommentSortFeed?,
): CommentSortFeed? = if (pageSort == activeSort) liveFeed ?: lastShown else lastShown

/**
 * 网易云歌曲评论卡片。
 *
 * 评论卡片使用独立的 [ExoPlayer] 播放语音评论，不会替换或改写主播放器队列。评论请求、
 * 分页和账号写入都留在调用方；这个组件只负责稳定呈现状态和派发用户操作。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NeteaseCommentsSheet(
    song: Song,
    comments: List<NeteaseSongComment>,
    totalCount: Long?,
    sort: NeteaseCommentSort,
    initialLoading: Boolean,
    loadingMore: Boolean,
    hasMore: Boolean,
    posting: Boolean,
    errorMessage: String?,
    paginationErrorMessage: String?,
    replyThreads: Map<Long, NeteaseCommentRepliesUiState>,
    isLoggedIn: Boolean,
    isFavorite: Boolean?,
    glassColor: Color,
    onDismiss: () -> Unit,
    onSortSelected: (NeteaseCommentSort) -> Unit,
    onLoadMore: () -> Unit,
    onSendComment: ((String, Long?, Long?) -> Unit)?,
    onToggleLike: ((NeteaseSongComment) -> Unit)?,
    onLoadReplies: ((Long) -> Unit)?,
    onLoadMoreReplies: ((Long) -> Unit)?,
    onToggleFavorite: () -> Unit,
    rasterizeRepliesBackdrop: Boolean = false,
    lazyVoicePlayer: Boolean = false,
    availableSorts: List<NeteaseCommentSort> = NeteaseCommentSort.entries,
    providerName: String = "网易云",
    onRetryInitial: (() -> Unit)? = null,
    postedRevision: Long? = null,
) {
    val context = LocalContext.current
    val panelMotion = rememberGlassPanelMotion(returnKey = "comments:${song.stableKey}")
    val sheetScope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val recommendedListState = rememberLazyListState()
    val hotListState = rememberLazyListState()
    val latestListState = rememberLazyListState()
    val listState = when (sort) {
        NeteaseCommentSort.RECOMMENDED -> recommendedListState
        NeteaseCommentSort.HOT -> hotListState
        NeteaseCommentSort.LATEST -> latestListState
    }
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    val currentCommentsSize by rememberUpdatedState(comments.size)
    val currentHasMore by rememberUpdatedState(hasMore)
    val currentLoadingMore by rememberUpdatedState(loadingMore)
    val currentInitialLoading by rememberUpdatedState(initialLoading)
    val currentSort by rememberUpdatedState(sort)
    val currentOnSortSelected by rememberUpdatedState(onSortSelected)
    val sortPagerState = rememberPagerState(
        initialPage = neteaseCommentSortPage(sort, availableSorts),
    ) { availableSorts.size }
    val motion = LocalSongMotion.current
    val shownFeeds = remember(song.stableKey) {
        mutableStateMapOf<NeteaseCommentSort, CommentSortFeed>()
    }
    val liveFeed = if (initialLoading && comments.isEmpty()) null else CommentSortFeed(comments, errorMessage)
    fun createVoicePlayer(): ExoPlayer = ExoPlayer.Builder(context).build().apply {
        repeatMode = Player.REPEAT_MODE_OFF
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            true,
        )
    }
    // Existing callers remain eager; the ordinary full-player comments surface opts in.
    val voicePlayer = if (lazyVoicePlayer) null else remember(context) { createVoicePlayer() }
    val deferredVoicePlayer = remember(context) { arrayOfNulls<Pair<ExoPlayer, Player.Listener>>(1) }
    var playingVoiceCommentId by remember { mutableStateOf<Long?>(null) }
    var voiceIsPlaying by remember { mutableStateOf(false) }
    var draft by rememberSaveable(song.stableKey) { mutableStateOf("") }
    var replyTarget by remember(song.stableKey) { mutableStateOf<CommentReplyTarget?>(null) }
    var replyFocusRequest by remember(song.stableKey) { mutableStateOf(0L) }
    var repliesTarget by remember(song.stableKey) { mutableStateOf<NeteaseSongComment?>(null) }
    var repliesOverlayHost by remember(song.stableKey) { mutableStateOf<GlassDialogSiblingOverlayHost?>(null) }
    var repliesBackdrop by remember(song.stableKey) { mutableStateOf<CoverBackdrop?>(null) }
    var lastPaginationRequestSize by remember(song.stableKey, sort) {
        mutableStateOf<Int?>(null)
    }
    var submittedDraft by remember { mutableStateOf<String?>(null) }
    var submittedRevision by remember { mutableStateOf<Long?>(null) }
    val cardShape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)

    fun voiceListenerFor(player: ExoPlayer): Player.Listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            voiceIsPlaying = isPlaying
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                // Detach an ended item so the next tap starts it exactly once from the beginning.
                player.pause()
                player.seekTo(0L)
                player.clearMediaItems()
                playingVoiceCommentId = null
                voiceIsPlaying = false
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            player.pause()
            player.clearMediaItems()
            playingVoiceCommentId = null
            voiceIsPlaying = false
        }
    }

    DisposableEffect(voicePlayer) {
        if (voicePlayer == null) {
            onDispose { }
        } else {
            val listener = voiceListenerFor(voicePlayer)
            voicePlayer.addListener(listener)
            onDispose {
                voicePlayer.removeListener(listener)
                voicePlayer.release()
            }
        }
    }
    DisposableEffect(deferredVoicePlayer) {
        onDispose {
            deferredVoicePlayer[0]?.let { (player, listener) ->
                player.removeListener(listener)
                player.release()
            }
            deferredVoicePlayer[0] = null
        }
    }

    fun currentVoicePlayer(create: Boolean): ExoPlayer? {
        voicePlayer?.let { return it }
        deferredVoicePlayer[0]?.first?.let { return it }
        if (!create) return null
        return createVoicePlayer().also { player ->
            val listener = voiceListenerFor(player)
            player.addListener(listener)
            deferredVoicePlayer[0] = player to listener
        }
    }

    LaunchedEffect(song.stableKey) {
        currentVoicePlayer(create = false)?.let { player ->
            player.pause()
            player.clearMediaItems()
        }
        playingVoiceCommentId = null
        voiceIsPlaying = false
    }

    LaunchedEffect(song.stableKey) {
        recommendedListState.scrollToItem(0)
        hotListState.scrollToItem(0)
        latestListState.scrollToItem(0)
    }

    SideEffect {
        // Keep each visited sort's committed feed available during both directions of travel.
        // This only stores the rows and empty/error display the sheet already rendered.
        if (liveFeed != null) shownFeeds[sort] = liveFeed
    }

    LaunchedEffect(song.stableKey, sort) {
        val targetPage = neteaseCommentSortPage(sort, availableSorts)
        if (!sortPagerState.isScrollInProgress && sortPagerState.settledPage != targetPage) {
            sortPagerState.requestScrollToPage(targetPage)
        }
    }

    LaunchedEffect(song.stableKey, sortPagerState) {
        snapshotFlow { sortPagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                neteaseCommentSortForPage(page, availableSorts)
                    ?.takeIf { it != currentSort }
                    ?.let(currentOnSortSelected)
            }
    }

    LaunchedEffect(listState, song.stableKey, sort) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val nearEnd = lastVisible >= (layoutInfo.totalItemsCount - 4).coerceAtLeast(0)
            nearEnd to currentCommentsSize
        }
            .distinctUntilChanged()
            .collect { (nearEnd, commentCount) ->
                if (!nearEnd) {
                    // A failed page may be retried only after the user deliberately scrolls away
                    // and reaches the end again; loading-state recomposition cannot create a loop.
                    lastPaginationRequestSize = null
                } else if (
                    commentCount > 0 &&
                    currentHasMore &&
                    !currentLoadingMore &&
                    !currentInitialLoading &&
                    lastPaginationRequestSize != commentCount
                ) {
                    lastPaginationRequestSize = commentCount
                    currentOnLoadMore()
                }
            }
    }

    // Only clear a submitted draft after the repository has completed without an error. A failed
    // post therefore leaves the user's text intact for retrying.
    LaunchedEffect(posting, errorMessage, postedRevision) {
        val submitted = submittedDraft
        if (!posting && submitted != null) {
            if (commentPostAccepted(postedRevision, submittedRevision, errorMessage) && draft == submitted) {
                draft = ""
                replyTarget = null
            }
            submittedDraft = null
        }
    }

    val submitDraft = {
        val content = draft.trim()
        if (content.isNotEmpty() && isLoggedIn && !posting && onSendComment != null) {
            submittedDraft = content
            submittedRevision = postedRevision
            onSendComment(
                content,
                replyTarget?.commentId,
                replyTarget?.threadRootCommentId,
            )
        }
    }

    val toggleVoiceComment: (Long, NeteaseVoiceComment) -> Unit = { commentId, voice ->
        val current = currentVoicePlayer(create = false)
        when {
            playingVoiceCommentId == commentId && current?.isPlaying == true -> current.pause()
            playingVoiceCommentId == commentId && current != null -> current.play()
            else -> {
                voice.url?.takeIf(String::isNotBlank)?.let { url ->
                    // Attach the listener before starting the first voice, in the same click.
                    val player = checkNotNull(currentVoicePlayer(create = true))
                    player.pause()
                    player.clearMediaItems()
                    playingVoiceCommentId = commentId
                    voiceIsPlaying = false
                    player.setMediaItem(MediaItem.fromUri(url))
                    player.prepare()
                    player.play()
                }
            }
        }
    }

    val dismissWithAnimation = { panelMotion.dismiss { currentOnDismiss() } }

    SourceModalSheet(
        panelMotion = panelMotion,
        onDismissRequest = dismissWithAnimation,
        scrimColor = Color.Black.copy(alpha = 0.30f),
        focusContainerOnOpen = true,
        contentRequestsFocusOnOpen = replyFocusRequest > 0L,
        softInputAdjustMode = android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
    ) {
        val childHost = rememberGlassDialogSiblingOverlayHost()
        SideEffect { repliesOverlayHost = childHost }
        DisposableEffect(childHost) {
            onDispose { if (repliesOverlayHost === childHost) repliesOverlayHost = null }
        }
        ResetTransientReplyTargetWhenImeHides(
            hasTransientTarget = replyTarget != null,
            onImeHidden = { replyTarget = null },
        )
        CommentsGlassSheet(
            shape = cardShape,
            heightFraction = 0.92f,
            glassColor = glassColor,
            onBackdrop = { repliesBackdrop = it },
            footer = { backdrop ->
                if (onSendComment != null) {
                    CommentComposer(
                        value = draft,
                        onValueChange = { draft = it },
                        loggedIn = isLoggedIn,
                        providerName = providerName,
                        posting = posting,
                        replyToNickname = replyTarget?.nickname,
                        focusRequest = replyFocusRequest,
                        glassColor = glassColor,
                        backdrop = backdrop,
                        onCancelReply = { replyTarget = null },
                        onSend = submitDraft,
                    )
                }
            },
        ) {
            CommentSongHeader(
                song = song,
                isFavorite = isFavorite,
                onToggleFavorite = onToggleFavorite,
            )
            HorizontalDivider(color = CommentsDivider)
            CommentsToolbar(
                totalCount = totalCount,
                availableSorts = availableSorts,
                pageProgress = { sortPagerState.currentPage + sortPagerState.currentPageOffsetFraction },
                selectedPage = { sortPagerState.settledPage },
                onSortSelected = { targetSort ->
                    val targetPage = neteaseCommentSortPage(targetSort, availableSorts)
                    sheetScope.launch {
                        sortPagerState.animateScrollToPage(
                            page = targetPage,
                            animationSpec = motion.page(),
                        )
                    }
                },
            )
            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    color = SoftLiquidActiveTint.copy(alpha = 0.92f),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 5.dp),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                HorizontalPager(
                    state = sortPagerState,
                    modifier = Modifier.fillMaxSize(),
                    // Compose only the active sort feed on Frame 0 so opening Comments never lays out
                    // all three tabs synchronously during the sheet reveal.
                    beyondViewportPageCount = 0,
                    userScrollEnabled = availableSorts.size > 1,
                    key = { page -> availableSorts[page].name },
                ) { page ->
                    val pageSort = availableSorts[page]
                    val activeFeed = pageSort == sort
                    val interactive = activeFeed && sortPagerState.settledPage == page
                    val feed = commentSortFeedForPage(pageSort, sort, liveFeed, shownFeeds[pageSort])
                    when {
                        feed == null && activeFeed -> CommentLoadingState()
                        feed == null -> UnvisitedCommentSort(pageSort)
                        feed.comments.isEmpty() -> CommentEmptyState(
                            errorMessage = feed.errorMessage,
                            onRetry = onRetryInitial,
                        )
                        else -> LazyColumn(
                            state = when (pageSort) {
                                NeteaseCommentSort.RECOMMENDED -> recommendedListState
                                NeteaseCommentSort.HOT -> hotListState
                                NeteaseCommentSort.LATEST -> latestListState
                            },
                            modifier = Modifier.fillMaxSize(),
                            userScrollEnabled = interactive,
                            // The composer floats above the scrolling comments instead of
                            // owning a full-width footer. Keep only enough trailing space for
                            // the last row to scroll completely above the glass pill.
                            contentPadding = PaddingValues(
                                bottom = if (onSendComment == null) 12.dp else commentComposerClearance(replyTarget != null),
                            ),
                        ) {
                            itemsIndexed(
                                items = feed.comments,
                                key = { index, comment -> comment.opaqueId?.let { "qq-row:$it" } ?: "${comment.id}:$index" },
                                contentType = { _, _ -> "comment_row" },
                            ) { index, comment ->
                                CommentRow(
                                    comment = comment,
                                    interactive = interactive,
                                    voicePlaying = playingVoiceCommentId == comment.id && voiceIsPlaying,
                                    onToggleVoice = { voice -> toggleVoiceComment(comment.id, voice) },
                                    onToggleLike = onToggleLike?.let { toggle -> { toggle(comment) } },
                                    onReply = {
                                        replyTarget = CommentReplyTarget(
                                            commentId = comment.id,
                                            nickname = comment.user.nickname.ifBlank { "${providerName}用户" },
                                            threadRootCommentId = comment.id,
                                        )
                                        replyFocusRequest += 1L
                                    }.takeIf { onSendComment != null },
                                    onOpenReplies = onLoadReplies?.let { loadReplies ->
                                        {
                                            repliesTarget = comment
                                            loadReplies(comment.id)
                                        }
                                    },
                                )
                                if (index < feed.comments.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 67.dp, end = 18.dp),
                                        color = CommentsDivider,
                                        thickness = 0.7.dp,
                                    )
                                }
                            }
                            if (activeFeed && loadingMore) {
                                item(key = "comments-loading-more") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(54.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(22.dp),
                                            color = CommentsText.copy(alpha = 0.72f),
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                }
                            } else if (activeFeed && !paginationErrorMessage.isNullOrBlank()) {
                                item(key = "comments-load-more-error") {
                                    Text(
                                        text = "加载失败，点击重试",
                                        color = CommentsSecondaryText,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = interactive, onClick = onLoadMore)
                                            .padding(vertical = 17.dp),
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }

            }
        }
    }

    if (onLoadReplies != null) repliesTarget?.let { openedOwner ->
        // Voice URLs can resolve after the reply card has been opened. Always render the latest
        // root-comment snapshot instead of freezing the pre-resolution object in repliesTarget.
        val owner = latestReplySheetOwner(openedOwner, comments)
        val thread = replyThreads[owner.id]
        NeteaseCommentRepliesSheet(
            owner = owner,
            overlayHost = repliesOverlayHost,
            parentBackdrop = repliesBackdrop,
            rasterizeBackdrop = rasterizeRepliesBackdrop,
            state = thread,
            glassColor = glassColor,
            posting = posting,
            postedRevision = postedRevision,
            errorMessage = errorMessage,
            isLoggedIn = isLoggedIn,
            providerName = providerName,
            onDismiss = { repliesTarget = null },
            onLoadMore = { onLoadMoreReplies?.invoke(owner.id) },
            onRetry = { onLoadReplies(owner.id) },
            onSendReply = { content, targetCommentId ->
                onSendComment?.invoke(content, targetCommentId, owner.id)
            },
            ownerVoicePlaying = playingVoiceCommentId == owner.id && voiceIsPlaying,
            onToggleOwnerVoice = { voice -> toggleVoiceComment(owner.id, voice) },
        )
    }
}

/**
 * Material's dialog-level back callback normally hides the sheet at the same time as the IME.
 * Keep this callback at DEFAULT priority. The platform IME registers after the sheet and therefore
 * consumes the first back while it is visible; after the IME unregisters, the next back reaches
 * this callback and returns the sheet to its captured source point.
 * A sibling overlay can register after an already-visible IME in the same Window. Only that
 * explicit override checks real WindowInsets and gives the IME its own first Back.
 */
@Composable
internal fun ModalSheetBackInterceptor(
    onBack: () -> Unit,
    onStarted: () -> Unit = {},
    onProgressed: (Float) -> Unit = {},
    onCancelled: () -> Unit = {},
) {
    val view = LocalView.current
    val currentOnBack by rememberUpdatedState(onBack)
    val currentStart by rememberUpdatedState(onStarted)
    val currentProgress by rememberUpdatedState(onProgressed)
    val currentCancel by rememberUpdatedState(onCancelled)
    val windowOverride = LocalModalSheetBackWindow.current
    DisposableEffect(view, windowOverride) {
        val window = windowOverride ?: (view.parent as? DialogWindowProvider)?.window
            ?: (view as? DialogWindowProvider)?.window
        if (window == null) {
            onDispose { }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val dispatcher = window.onBackInvokedDispatcher
            fun overlayImeVisible(): Boolean = windowOverride != null &&
                (view.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true ||
                    window.decorView.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true)
            fun hideOverlayIme() {
                (window.insetsController ?: view.windowInsetsController ?: window.decorView.windowInsetsController)
                    ?.hide(android.view.WindowInsets.Type.ime())
            }
            var imeOwnedGesture = false
            var panelPreviewStarted = false
            fun invokeBack() {
                val consumeIme = imeOwnedGesture || overlayImeVisible()
                val cancelPreview = consumeIme && panelPreviewStarted
                imeOwnedGesture = false
                panelPreviewStarted = false
                if (consumeIme) {
                    if (cancelPreview) currentCancel()
                    hideOverlayIme()
                } else currentOnBack()
            }
            val callback = if (Build.VERSION.SDK_INT >= 34) {
                object : android.window.OnBackAnimationCallback {
                    override fun onBackStarted(event: android.window.BackEvent) {
                        imeOwnedGesture = overlayImeVisible()
                        panelPreviewStarted = false
                        if (!imeOwnedGesture) {
                            currentStart()
                            panelPreviewStarted = windowOverride != null
                        }
                    }
                    override fun onBackProgressed(event: android.window.BackEvent) {
                        if (!imeOwnedGesture) currentProgress(event.progress)
                    }
                    override fun onBackCancelled() {
                        val consumedIme = imeOwnedGesture
                        imeOwnedGesture = false
                        panelPreviewStarted = false
                        if (!consumedIme) currentCancel()
                    }
                    override fun onBackInvoked() { invokeBack() }
                }
            } else OnBackInvokedCallback { invokeBack() }
            dispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
            onDispose { dispatcher.unregisterOnBackInvokedCallback(callback) }
        } else {
            val previous = window.callback
            val wrapper = object : Window.Callback by previous {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) currentOnBack()
                        return true
                    }
                    return previous.dispatchKeyEvent(event)
                }
            }
            window.callback = wrapper
            onDispose {
                if (window.callback === wrapper) window.callback = previous
            }
        }
    }
}

/**
 * Reply targets selected from a row are intentionally temporary: once the user dismisses the IME,
 * the main composer returns to a normal comment and a floor composer returns to its root comment.
 */
@Composable
private fun ResetTransientReplyTargetWhenImeHides(
    hasTransientTarget: Boolean,
    onImeHidden: () -> Unit,
) {
    val density = LocalDensity.current
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    val currentOnImeHidden by rememberUpdatedState(onImeHidden)
    var wasImeVisible by remember { mutableStateOf(false) }

    LaunchedEffect(imeVisible) {
        if (shouldResetTransientCommentReplyTarget(wasImeVisible, imeVisible) && hasTransientTarget) {
            currentOnImeHidden()
        }
        wasImeVisible = imeVisible
    }
}

internal fun shouldResetTransientCommentReplyTarget(
    wasImeVisible: Boolean,
    isImeVisible: Boolean,
): Boolean = wasImeVisible && !isImeVisible

/** Keeps the reply sheet in sync with asynchronously resolved voice URLs and other root updates. */
internal fun latestReplySheetOwner(
    openedOwner: NeteaseSongComment,
    currentComments: List<NeteaseSongComment>,
): NeteaseSongComment = currentComments.firstOrNull { it.id == openedOwner.id } ?: openedOwner

@Composable
private fun CommentSongHeader(
    song: Song,
    isFavorite: Boolean?,
    onToggleFavorite: () -> Unit,
) {
    val favoriteFeedback = rememberFavoriteCelebration(song.stableKey, isFavorite)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 12.dp, top = 13.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkImage(
            uri = song.albumArtUri,
            modifier = Modifier.size(54.dp),
            contentScale = ContentScale.Crop,
            cornerRadius = 14.dp,
            fallbackSeed = song.albumId,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                color = CommentsText,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = song.displayArtist,
                color = CommentsSecondaryText,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { favoriteFeedback.toggle(isFavorite, onToggleFavorite) },
            modifier = Modifier.size(40.dp).testTag("comment_song_favorite")) {
            SoftLiquidIcon(
                glyph = if (isFavorite == true) {
                    SoftLiquidGlyph.FAVORITE_FILLED
                } else {
                    SoftLiquidGlyph.FAVORITE_OUTLINE
                },
                contentDescription = when (isFavorite) {
                    true -> "取消收藏"
                    false -> "收藏"
                    null -> stringResource(R.string.favorite_unknown)
                },
                tint = when (isFavorite) {
                    true -> SoftLiquidActiveTint
                    false -> CommentsText.copy(alpha = .78f)
                    null -> CommentsText.copy(alpha = .56f)
                },
                modifier = Modifier.size(22.dp).favoriteCelebration(favoriteFeedback),
            )
        }
    }
}

@Composable
private fun CommentsToolbar(
    totalCount: Long?,
    availableSorts: List<NeteaseCommentSort>,
    pageProgress: () -> Float,
    selectedPage: () -> Int,
    onSortSelected: (NeteaseCommentSort) -> Unit,
) {
    val progress = pageProgress()
    val selected = selectedPage()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp, end = 14.dp, top = 11.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = totalCount?.let { "评论（${formatCompactCount(it)}）" } ?: "评论",
            color = CommentsText.copy(alpha = 0.92f),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        availableSorts.forEachIndexed { index, item ->
            SortTab(
                sort = item,
                selected = index == selected,
                emphasis = (1f - kotlin.math.abs(index - progress)).coerceIn(0f, 1f),
                onClick = { onSortSelected(item) },
            )
        }
    }
}

@Composable
private fun SortTab(
    sort: NeteaseCommentSort,
    selected: Boolean,
    emphasis: Float,
    onClick: () -> Unit,
) {
    val textColor = androidx.compose.ui.graphics.lerp(CommentsSecondaryText, CommentsText, emphasis)
    Column(
        modifier = Modifier
            .testTag("comments_sort_${sort.name.lowercase(Locale.ROOT)}")
            .clip(RoundedCornerShape(10.dp))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = sort.uiDisplayName(),
            color = textColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(3.dp))
        Box(
            Modifier
                .width(18.dp)
                .height(2.dp)
                .clip(CircleShape)
                .background(SoftLiquidActiveTint.copy(alpha = emphasis)),
        )
    }
}

@Composable
private fun CommentRow(
    comment: NeteaseSongComment,
    interactive: Boolean,
    voicePlaying: Boolean,
    onToggleVoice: (NeteaseVoiceComment) -> Unit,
    onToggleLike: (() -> Unit)?,
    onReply: (() -> Unit)?,
    onOpenReplies: (() -> Unit)?,
) {
    val replyInteractionSource = remember { MutableInteractionSource() }
    val likeFeedback = rememberFavoriteCelebration(comment.id.toString().takeIf { onToggleLike != null }, comment.liked)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onReply == null) Modifier else Modifier.clickable(
                enabled = interactive,
                interactionSource = replyInteractionSource,
                indication = null,
                onClick = onReply,
            ))
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.Top,
    ) {
        CommentAvatar(
            url = comment.user.avatarUrl,
            fallbackSeed = comment.user.id,
        )
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CommentNameAndDate(
                    nickname = comment.user.nickname,
                    time = comment.time,
                    location = comment.location,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                )
                Row(
                    modifier = Modifier
                        .width(66.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .then(
                            if (onToggleLike == null) Modifier
                            else Modifier.clickable(enabled = interactive) { likeFeedback.toggle(comment.liked, onToggleLike) }
                        )
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatCompactCount(comment.likedCount),
                        color = if (comment.liked) {
                            SoftLiquidActiveTint
                        } else {
                            CommentsSecondaryText
                        },
                        fontSize = 11.sp,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        modifier = Modifier.width(42.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    SoftLiquidIcon(
                        glyph = if (comment.liked) {
                            SoftLiquidGlyph.FAVORITE_FILLED
                        } else {
                            SoftLiquidGlyph.FAVORITE_OUTLINE
                        },
                        contentDescription = when {
                            onToggleLike == null -> "点赞数"
                            comment.liked -> "取消点赞"
                            else -> "点赞"
                        },
                        tint = if (comment.liked) SoftLiquidActiveTint else CommentsText.copy(alpha = 0.50f),
                        modifier = Modifier.size(17.dp).favoriteCelebration(likeFeedback),
                    )
                }
            }
            if (comment.content.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                CommentBody(comment.content)
            }
            if (comment.images.isNotEmpty()) {
                Spacer(Modifier.height(if (comment.content.isBlank()) 8.dp else 10.dp))
                CommentImageGallery(images = comment.images, interactive = interactive)
            }
            comment.voice?.let { voice ->
                Spacer(
                    Modifier.height(
                        if (comment.content.isBlank() && comment.images.isEmpty()) 8.dp else 10.dp,
                    ),
                )
                VoiceCommentChip(
                    voice = voice,
                    playing = voicePlaying,
                    interactive = interactive,
                    onClick = { onToggleVoice(voice) },
                )
            }
            CommentReplies(
                sourceKey = "comment-replies:${comment.id}",
                replies = comment.replies,
                replyCount = comment.replyCount,
                interactive = interactive,
                onClick = onOpenReplies,
            )
        }
    }
}

/**
 * Comment pictures share the already loaded URL with Coil's normal memory/disk cache. The image is
 * always fitted inside its bounded surface: even unusually tall screenshots remain complete instead
 * of being cropped just to fill a fixed thumbnail rectangle.
 */
@Composable
private fun CommentImageGallery(images: List<NeteaseCommentImage>, interactive: Boolean = true) {
    if (images.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        images.take(9).forEach { image ->
            CommentImage(image = image, interactive = interactive)
        }
    }
}

@Composable
private fun CommentImage(image: NeteaseCommentImage, interactive: Boolean) {
    val declaredAspectRatio = remember(image.width, image.height) {
        val width = image.width?.takeIf { it > 0 }
        val height = image.height?.takeIf { it > 0 }
        if (width != null && height != null) {
            (width.toFloat() / height.toFloat()).coerceIn(0.18f, 5.50f)
        } else {
            null
        }
    }
    var decodedAspectRatio by remember(image.url) { mutableStateOf<Float?>(null) }
    var loading by remember(image.url) { mutableStateOf(true) }
    var failed by remember(image.url) { mutableStateOf(false) }
    var reloadAttempt by remember(image.url) { mutableStateOf(0) }
    val context = LocalContext.current
    val request = remember(context, image.url, reloadAttempt) {
        ImageRequest.Builder(context)
            .data(image.url)
            .size(960)
            .crossfade(180)
            // Keep an explicit stable key across retries. Coil will reuse a successfully decoded
            // attachment for the root row and reply floor while sharing the disk file across sizes.
            .memoryCacheKey("${image.url}#960")
            .diskCacheKey(image.url)
            .build()
    }
    val aspectRatio = decodedAspectRatio ?: declaredAspectRatio ?: 1f
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // Size the composable to the picture itself. A fixed wide container would leave invisible
        // letterbox space around a portrait image, making the picture look indented even after its
        // old frame was removed.
        val maximumImageWidth = maxWidth.coerceAtMost(258.dp)
        val maximumImageHeight = 286.dp
        val imageWidth = minOf(maximumImageWidth, maximumImageHeight * aspectRatio)
        val imageHeight = imageWidth / aspectRatio
        Box(
            modifier = Modifier
                .width(imageWidth)
                .height(imageHeight)
                // The attachment lives directly in the comment flow, just like body text. Keep
                // only the image's own soft corner clipping—no card surface, frame or outline.
                .clip(RoundedCornerShape(13.dp)),
            contentAlignment = Alignment.CenterStart,
        ) {
            AsyncImage(
                model = request,
                contentDescription = "评论图片",
                contentScale = ContentScale.Fit,
                onLoading = {
                    loading = true
                    failed = false
                },
                onSuccess = { state ->
                    loading = false
                    failed = false
                    val size = state.painter.intrinsicSize
                    if (
                        size.width.isFinite() && size.height.isFinite() &&
                        size.width > 0f && size.height > 0f
                    ) {
                        decodedAspectRatio = (size.width / size.height).coerceIn(0.18f, 5.50f)
                    }
                },
                onError = {
                    loading = false
                    failed = true
                },
                modifier = Modifier.fillMaxSize(),
            )
            when {
                loading -> CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = CommentsText.copy(alpha = 0.50f),
                    strokeWidth = 1.5.dp,
                )
                failed -> Text(
                    text = "图片加载失败 · 点击重试",
                    color = CommentsSecondaryText,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = interactive) { reloadAttempt += 1 }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                )
            }
        }
    }
}

@Composable
private fun CommentReplyImagePreview(
    reply: NeteaseCommentReply,
) {
    val firstImage = reply.images.firstOrNull() ?: return
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (reply.content.isBlank() && reply.nickname.isNotBlank()) {
            Text(
                text = "${reply.nickname}：",
                color = CommentsText.copy(alpha = 0.68f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Measure the fixed thumbnail first, then give the nickname only the remaining
                // width. A long nickname must never push an image-only reply off-screen.
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 6.dp),
            )
        }
        CommentReplyImageThumbnail(image = firstImage)
        if (reply.images.size > 1) {
            Text(
                text = "+${reply.images.size - 1}",
                color = CommentsSecondaryText,
                fontSize = 11.sp,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

@Composable
private fun CommentReplyImageThumbnail(image: NeteaseCommentImage) {
    val context = LocalContext.current
    val thumbPx = with(LocalDensity.current) { 48.dp.roundToPx() }
    var loading by remember(image.url) { mutableStateOf(true) }
    var failed by remember(image.url) { mutableStateOf(false) }
    var reloadAttempt by remember(image.url) { mutableStateOf(0) }
    val request = remember(context, image.url, thumbPx, reloadAttempt) {
        ImageRequest.Builder(context)
            .data(image.url)
            .size(thumbPx)
            .crossfade(140)
            .memoryCacheKey("${image.url}#thumb_$thumbPx")
            .diskCacheKey(image.url)
            .build()
    }
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(Color.White.copy(alpha = 0.065f))
            .border(
                width = 0.6.dp,
                color = Color.White.copy(alpha = 0.11f),
                shape = RoundedCornerShape(9.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = request,
            contentDescription = "回复图片",
            contentScale = ContentScale.Fit,
            onLoading = {
                loading = true
                failed = false
            },
            onSuccess = {
                loading = false
                failed = false
            },
            onError = {
                loading = false
                failed = true
            },
            modifier = Modifier.fillMaxSize(),
        )
        when {
            loading -> CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                color = CommentsText.copy(alpha = 0.46f),
                strokeWidth = 1.3.dp,
            )
            failed -> Text(
                text = "重试",
                color = CommentsSecondaryText,
                fontSize = 9.sp,
                modifier = Modifier
                    .clickable { reloadAttempt += 1 }
                    .padding(6.dp),
            )
        }
    }
}

@Composable
private fun CommentAvatar(url: String, fallbackSeed: Long) {
    val fallbackHue = remember(fallbackSeed) { ((fallbackSeed * 37L) and 0x7fffffff) % 360L }
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(Color.hsv(fallbackHue.toFloat(), 0.24f, 0.46f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Person,
            contentDescription = null,
            tint = CommentsText.copy(alpha = 0.48f),
            modifier = Modifier.size(21.dp),
        )
        if (url.isNotBlank()) {
            val context = LocalContext.current
            val avatarPx = with(LocalDensity.current) { 38.dp.roundToPx() }
            val avatarRequest = remember(context, url, avatarPx) {
                ImageRequest.Builder(context)
                    .data(ArtworkRequest(Uri.parse(url)))
                    .size(avatarPx)
                    .build()
            }
            AsyncImage(
                model = avatarRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun VoiceCommentChip(
    voice: NeteaseVoiceComment,
    playing: Boolean,
    interactive: Boolean = true,
    onClick: () -> Unit,
) {
    val playable = !voice.url.isNullOrBlank()
    val durationWidth = voiceCommentChipWidthDp(voice.durationMs).dp
    val chipWidth = if (playable) durationWidth else maxOf(durationWidth, 176.dp)
    Row(
        modifier = Modifier
            .width(chipWidth)
            .clip(RoundedCornerShape(15.dp))
            .then(if (LocalLiquidGlassMaterialMode.current != null) Modifier.nestedGlassFill(RoundedCornerShape(15.dp), strength = .07f)
                else Modifier.background(Color.White.copy(alpha = 0.10f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.13f), RoundedCornerShape(15.dp)))
            .clickable(enabled = playable && interactive, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = when {
                !playable -> "语音资源暂不可用"
                playing -> "暂停语音评论"
                else -> "播放语音评论"
            },
            tint = CommentsText.copy(alpha = if (playable) 0.84f else 0.34f),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = if (playable) {
                formatVoiceDuration(voice.durationMs)
            } else {
                "${formatVoiceDuration(voice.durationMs)} · 语音资源暂不可用"
            },
            color = CommentsText.copy(alpha = if (playable) 0.76f else 0.42f),
            fontSize = if (playable) 13.sp else 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun CommentReplies(
    sourceKey: String,
    replies: List<NeteaseCommentReply>,
    replyCount: Long,
    interactive: Boolean,
    onClick: (() -> Unit)?,
) {
    val canOpenThread = onClick != null && replyCount > 0L
    if (replies.isEmpty() && !canOpenThread) return
    Spacer(Modifier.height(9.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (interactive && onClick != null) Modifier.surfaceReturnTarget(sourceKey, cornerRadius = 13.dp)
                .trackSurfaceSource(captureBounds = true, cornerRadius = 13.dp) else Modifier)
            .clip(RoundedCornerShape(13.dp))
            .then(if (LocalLiquidGlassMaterialMode.current != null) Modifier.nestedGlassFill(RoundedCornerShape(13.dp), strength = .045f)
                else Modifier.background(Color.White.copy(alpha = 0.055f)))
            .then(if (onClick != null) Modifier.clickable(enabled = interactive, onClick = onClick) else Modifier)
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        replies.take(2).forEach { reply ->
            if (reply.content.isNotBlank()) {
                Text(
                    text = buildString {
                        if (reply.nickname.isNotBlank()) append(reply.nickname).append("：")
                        append(reply.content.trim())
                    },
                    color = CommentsText.copy(alpha = 0.68f),
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (reply.images.isNotEmpty()) {
                CommentReplyImagePreview(reply = reply)
            }
        }
        if (canOpenThread) {
            Text(
                text = "查看 ${formatCompactCount(replyCount)} 条回复  ›",
                color = SoftLiquidActiveTint.copy(alpha = 0.86f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NeteaseCommentRepliesSheet(
    owner: NeteaseSongComment,
    overlayHost: GlassDialogSiblingOverlayHost?,
    parentBackdrop: CoverBackdrop?,
    rasterizeBackdrop: Boolean,
    state: NeteaseCommentRepliesUiState?,
    glassColor: Color,
    posting: Boolean,
    postedRevision: Long?,
    errorMessage: String?,
    isLoggedIn: Boolean,
    providerName: String,
    onDismiss: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onSendReply: (String, Long) -> Unit,
    ownerVoicePlaying: Boolean,
    onToggleOwnerVoice: (NeteaseVoiceComment) -> Unit,
) {
    val panelMotion = rememberGlassPanelMotion(returnKey = "comment-replies:${owner.id}")
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnSendReply by rememberUpdatedState(onSendReply)
    var draft by rememberSaveable(owner.id) { mutableStateOf("") }
    var replyTarget by remember(owner.id) { mutableStateOf<CommentReplyTarget?>(null) }
    var replyFocusRequest by remember(owner.id) { mutableStateOf(0L) }
    var submittedDraft by remember(owner.id) { mutableStateOf<String?>(null) }
    var submittedRevision by remember(owner.id) { mutableStateOf<Long?>(null) }
    var sendErrorMessage by remember(owner.id) { mutableStateOf<String?>(null) }
    val ownerNickname = owner.user.nickname.ifBlank { "${providerName}用户" }
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val dismissWithAnimation = { panelMotion.dismiss { currentOnDismiss() } }
    val selectReplyTarget: (Long, String) -> Unit = { commentId, nickname ->
        if (commentId > 0L) {
            replyTarget = CommentReplyTarget(
                commentId = commentId,
                nickname = nickname.ifBlank { "${providerName}用户" },
                threadRootCommentId = owner.id,
            )
            sendErrorMessage = null
            replyFocusRequest += 1L
        }
        Unit
    }
    val submitDraft = {
        val content = draft.trim()
        val targetCommentId = replyTarget?.commentId ?: owner.id
        if (content.isNotEmpty() && isLoggedIn && !posting && targetCommentId > 0L) {
            submittedDraft = content
            submittedRevision = postedRevision
            sendErrorMessage = null
            currentOnSendReply(content, targetCommentId)
        }
    }

    // Posting is owned by the shared comments ViewModel. Keep this floor open while it refreshes,
    // and only clear the local composer after the reply has actually succeeded.
    LaunchedEffect(posting, errorMessage, postedRevision) {
        val submitted = submittedDraft
        if (!posting && submitted != null) {
            val accepted = commentPostAccepted(postedRevision, submittedRevision, errorMessage)
            if (accepted && draft == submitted) {
                draft = ""
                replyTarget = null
                sendErrorMessage = null
            } else if (!accepted && !errorMessage.isNullOrBlank()) {
                sendErrorMessage = errorMessage
            }
            submittedDraft = null
        }
    }

    SourceModalSheet(
        panelMotion = panelMotion,
        onDismissRequest = dismissWithAnimation,
        scrimColor = Color.Black.copy(alpha = 0.20f),
        title = "评论回复",
        focusContainerOnOpen = true,
        contentRequestsFocusOnOpen = replyFocusRequest > 0L,
        softInputAdjustMode = android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
        overlayHost = overlayHost,
        overlayTag = "comments_replies_same_window_overlay",
        rasterizeBackdrop = rasterizeBackdrop,
        parentBackdrop = parentBackdrop,
    ) {
        ResetTransientReplyTargetWhenImeHides(
            hasTransientTarget = replyTarget != null,
            onImeHidden = {
                // A floor always replies to its root by default. Hiding the keyboard only clears
                // a temporary child target and returns the composer to that root target.
                replyTarget = null
            },
        )
        CommentsGlassSheet(
            shape = shape,
            heightFraction = 0.76f,
            glassColor = glassColor,
            footer = { backdrop ->
                Column {
                    if (!sendErrorMessage.isNullOrBlank()) {
                        Text(
                            text = sendErrorMessage.orEmpty(),
                            color = SoftLiquidActiveTint.copy(alpha = 0.92f),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 5.dp),
                        )
                    }
                    CommentComposer(
                        value = draft,
                        onValueChange = {
                            draft = it
                            sendErrorMessage = null
                        },
                        loggedIn = isLoggedIn,
                        providerName = providerName,
                        posting = posting,
                        replyToNickname = replyTarget?.nickname ?: ownerNickname,
                        focusRequest = replyFocusRequest,
                        glassColor = glassColor,
                        backdrop = backdrop,
                        showCancelReply = replyTarget != null,
                        onCancelReply = {
                            replyTarget = null
                            sendErrorMessage = null
                        },
                        onSend = submitDraft,
                    )
                }
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 9.dp, top = 10.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "回复",
                    color = CommentsText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                val count = state?.totalCount?.takeIf { it > 0L } ?: owner.replyCount
                if (count > 0L) {
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = formatCompactCount(count),
                        color = CommentsSecondaryText,
                        fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = dismissWithAnimation, modifier = Modifier.size(38.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "收起回复",
                        tint = CommentsText.copy(alpha = 0.72f),
                        modifier = Modifier.size(23.dp),
                    )
                }
            }
            HorizontalDivider(color = CommentsDivider)
            // Root and floor replies share one scrolling surface. The composer is an overlay on
            // this surface (matching the MiniPlayer treatment), so there is no opaque footer
            // between the reply list and the system navigation/IME area.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        bottom = commentComposerClearance(
                            hasReplyTarget = true,
                            hasError = !sendErrorMessage.isNullOrBlank(),
                        ),
                    ),
                ) {
                    item(key = "reply-owner-${owner.id}") {
                        ReplyOwnerSummary(
                            comment = owner,
                            voicePlaying = ownerVoicePlaying,
                            onToggleVoice = onToggleOwnerVoice,
                            onReply = {
                                selectReplyTarget(owner.id, ownerNickname)
                            },
                        )
                    }
                    item(key = "reply-owner-divider") {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 18.dp),
                            color = CommentsDivider,
                        )
                    }
                    when {
                        state == null || (state.loading && state.replies.isEmpty()) -> item(
                            key = "reply-loading",
                        ) {
                            ReplySheetStatus(height = 150.dp) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    color = CommentsText.copy(alpha = 0.70f),
                                    strokeWidth = 2.dp,
                                )
                            }
                        }

                        state.errorMessage != null && state.replies.isEmpty() -> item(
                            key = "reply-error",
                        ) {
                            ReplySheetStatus(
                                height = 150.dp,
                                onClick = onRetry,
                            ) {
                                Text(
                                    text = "回复加载失败，点击重试",
                                    color = CommentsSecondaryText,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }

                        state.replies.isEmpty() -> item(key = "reply-empty") {
                            ReplySheetStatus(height = 130.dp) {
                                Text(
                                    text = "还没有回复",
                                    color = CommentsSecondaryText,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }

                        else -> {
                            itemsIndexed(
                                items = state.replies,
                                key = { index, reply -> "${reply.id}:$index" },
                                contentType = { _, _ -> "reply_row" },
                            ) { index, reply ->
                                ReplyRow(
                                    reply = reply,
                                    onReply = {
                                        selectReplyTarget(
                                            reply.id,
                                            reply.user.nickname.ifBlank { reply.nickname },
                                        )
                                    },
                                )
                                if (index < state.replies.lastIndex) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 67.dp, end = 18.dp),
                                        color = CommentsDivider,
                                        thickness = 0.7.dp,
                                    )
                                }
                            }
                            if (state.loadingMore) {
                                item(key = "reply-loading-more") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(50.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = CommentsText.copy(alpha = 0.68f),
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                }
                            } else if (state.hasMore) {
                                item(key = "reply-load-more") {
                                    Text(
                                        text = if (state.errorMessage == null) "加载更多回复" else "加载失败，点击重试",
                                        color = CommentsSecondaryText,
                                        fontSize = 12.sp,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(onClick = onLoadMore)
                                            .padding(vertical = 17.dp),
                                    )
                                }
                            }
                        }
                    }
                }

            }
        }
    }
}

private fun commentPostAccepted(revision: Long?, before: Long?, errorMessage: String?): Boolean =
    if (before == null) errorMessage.isNullOrBlank() else revision != null && revision > before

@Composable
private fun ReplySheetStatus(
    height: androidx.compose.ui.unit.Dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun ReplyOwnerSummary(
    comment: NeteaseSongComment,
    voicePlaying: Boolean,
    onToggleVoice: (NeteaseVoiceComment) -> Unit,
    onReply: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            // Surround the original comment with spacing on the sheet's existing surface.
            // The outer and inner padding align it with the replies' 18dp content grid.
            .padding(horizontal = 9.dp, vertical = 11.dp)
            .fillMaxWidth()
            .liquidTouchLight(RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onReply,
            )
            .padding(horizontal = 9.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        CommentAvatar(url = comment.user.avatarUrl, fallbackSeed = comment.user.id)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            CommentNameAndDate(
                nickname = comment.user.nickname,
                time = comment.time,
                location = comment.location,
            )
            if (comment.content.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                CommentBody(comment.content)
            }
            if (comment.images.isNotEmpty()) {
                Spacer(Modifier.height(if (comment.content.isBlank()) 7.dp else 9.dp))
                CommentImageGallery(images = comment.images)
            }
            comment.voice?.let { voice ->
                Spacer(
                    Modifier.height(
                        if (comment.content.isBlank() && comment.images.isEmpty()) 7.dp else 9.dp,
                    ),
                )
                VoiceCommentChip(
                    voice = voice,
                    playing = voicePlaying,
                    onClick = { onToggleVoice(voice) },
                )
            }
        }
    }
}

@Composable
private fun ReplyRow(
    reply: NeteaseCommentReply,
    onReply: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = reply.id > 0L,
                interactionSource = interactionSource,
                indication = null,
                onClick = onReply,
            )
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        CommentAvatar(
            url = reply.user.avatarUrl,
            fallbackSeed = reply.user.id.takeIf { it != 0L } ?: reply.id,
        )
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            CommentNameAndDate(
                nickname = reply.user.nickname.ifBlank { reply.nickname },
                time = reply.time,
                location = reply.location,
            )
            if (reply.content.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                CommentBody(reply.content)
            }
            if (reply.images.isNotEmpty()) {
                Spacer(Modifier.height(if (reply.content.isBlank()) 7.dp else 9.dp))
                CommentImageGallery(images = reply.images)
            }
        }
    }
}

@Composable
private fun CommentBody(content: String) {
    Text(
        text = content.trim(),
        color = CommentsText,
        style = MaterialTheme.typography.bodyMedium,
        lineHeight = 22.sp,
    )
}

@Composable
private fun CommentNameAndDate(
    nickname: String,
    time: Long,
    location: String?,
    modifier: Modifier = Modifier,
) {
    val metadataText = commentMetadataText(
        dateText = formatCommentTime(time),
        location = location,
    )
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = nickname.ifBlank { "网易云用户" },
            color = CommentsText.copy(alpha = 0.78f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            // Keep comment reading still: an overflowing nickname must not continuously
            // invalidate the surrounding glass. Text semantics retain the complete name.
            // The weighted viewport keeps the date/IP and like control in their own lanes.
            modifier = Modifier.weight(1f),
        )
        if (metadataText.isNotBlank()) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = metadataText,
                color = CommentsSecondaryText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    // Keep metadata pinned to a predictable trailing boundary. Very long IP text
                    // is clipped inside its own lane instead of stealing all nickname space.
                    .widthIn(max = 124.dp),
            )
        }
    }
}

internal fun commentMetadataText(dateText: String, location: String?): String =
    listOf(dateText.trim(), location?.trim().orEmpty())
        .filter(String::isNotBlank)
        .joinToString(" · ")

@Composable
private fun CommentComposer(
    value: String,
    onValueChange: (String) -> Unit,
    loggedIn: Boolean,
    providerName: String,
    posting: Boolean,
    replyToNickname: String?,
    focusRequest: Long,
    glassColor: Color,
    backdrop: CoverBackdrop,
    showCancelReply: Boolean = replyToNickname != null,
    onCancelReply: () -> Unit,
    onSend: () -> Unit,
) {
    val fieldHeight = 46.dp
    val composerShape = RoundedCornerShape(25.dp)
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(focusRequest) {
        if (focusRequest > 0L) {
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp)
        .clip(composerShape).testTag("comment_composer")) {
        val source = backdrop.takeIf { it.geometrySignal != null && !it.layer.isReleased }
            ?: LocalGlassBackgroundBackdrop.current
        val dark = LocalReferenceMenuSheetExpansion.current?.sourceAppearanceDark() ?: LocalSongChromeDark.current
        androidx.compose.runtime.CompositionLocalProvider(
            LocalGlassBackgroundBackdrop provides source,
            LocalCoverBackdrop provides source,
            LocalSongChromeDark provides dark,
        ) {
            // The editor samples the live scene painted immediately underneath it.
            val settled = if (LocalSongMotion.current.spatialMotionEnabled) ({ 1f }) else null
            CommentGlassBackground(composerShape, Modifier.matchParentSize(), glassColor, settled)
        }
        Column(Modifier.fillMaxWidth().liquidTouchLight(composerShape).padding(4.dp)) {
        replyToNickname?.let { nickname ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .padding(start = 13.dp, end = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "回复 @$nickname",
                    color = SoftLiquidActiveTint.copy(alpha = 0.90f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (showCancelReply) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onCancelReply),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "×",
                            color = CommentsSecondaryText,
                            fontSize = 18.sp,
                        )
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                enabled = loggedIn && !posting,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() }),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = songTextColor(if (loggedIn) CommentsText else CommentsSecondaryText),
                ),
                cursorBrush = Brush.verticalGradient(listOf(SoftLiquidActiveTint, SoftLiquidActiveTint)),
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = when {
                                    !loggedIn -> "登录${providerName}后发表评论"
                                    replyToNickname != null -> "写下回复"
                                    else -> "写下你的评论"
                                },
                                color = CommentsSecondaryText,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .height(fieldHeight)
                    .clip(RoundedCornerShape(21.dp))
                    .padding(horizontal = 14.dp)
                    .focusRequester(focusRequester),
            )
            Spacer(Modifier.width(5.dp))
            val enabled = loggedIn && value.isNotBlank() && !posting
            Box(
                modifier = Modifier
                    .height(fieldHeight)
                    .width(68.dp)
                    .clip(RoundedCornerShape(21.dp))
                    .background(
                        if (enabled) {
                            Brush.linearGradient(
                                listOf(
                                    lerp(SoftLiquidActiveTint, Color.White, 0.12f),
                                    SoftLiquidActiveTint.copy(alpha = 0.88f),
                                ),
                            )
                        } else {
                            Brush.linearGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.08f),
                                    Color.White.copy(alpha = 0.05f),
                                ),
                            )
                        },
                    )
                    .clickable(enabled = enabled, onClick = onSend),
                contentAlignment = Alignment.Center,
            ) {
                if (posting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = CommentsText.copy(alpha = 0.82f),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(
                        text = "发送",
                        color = CommentsText.copy(alpha = if (enabled) 0.96f else 0.36f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
}

private fun commentComposerClearance(
    hasReplyTarget: Boolean,
    hasError: Boolean = false,
) = when {
    hasReplyTarget && hasError -> 154.dp
    hasReplyTarget -> 112.dp
    hasError -> 112.dp
    else -> 84.dp
}

/**
 * Display-only neighbor used while the comments pager is being dragged. Visited categories reuse
 * their latest rendered rows; an unvisited category shows a quiet destination cue until the pager
 * settles and the existing ViewModel starts that feed's real request.
 */
@Composable
private fun UnvisitedCommentSort(sort: NeteaseCommentSort) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = sort.uiDisplayName(),
            color = CommentsText.copy(alpha = 0.86f),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "继续滑动查看",
            color = CommentsSecondaryText,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun CommentLoadingState() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            modifier = Modifier.size(28.dp),
            color = CommentsText.copy(alpha = 0.72f),
            strokeWidth = 2.3.dp,
        )
    }
}

@Composable
private fun CommentEmptyState(errorMessage: String?, onRetry: (() -> Unit)?) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val canRetry = !errorMessage.isNullOrBlank() && onRetry != null
        Text(
            text = when {
                errorMessage.isNullOrBlank() -> "还没有评论"
                canRetry -> "评论加载失败，点击重试"
                else -> "评论加载失败"
            },
            color = CommentsSecondaryText,
            style = MaterialTheme.typography.bodyMedium,
            modifier = if (canRetry && onRetry != null) Modifier.clickable(onClick = onRetry).padding(12.dp)
                else Modifier,
        )
    }
}

/** One backdrop lens for the whole sheet; rows and editor remain sharp above it. */
@Composable
private fun CommentsGlassSheet(
    shape: Shape,
    heightFraction: Float,
    glassColor: Color,
    onBackdrop: ((CoverBackdrop) -> Unit)? = null,
    footer: @Composable (CoverBackdrop) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val bounds = Modifier.fillMaxWidth().fillMaxHeight(heightFraction)
    ProvideNestedGlassBackdrop { capture, completed ->
        SideEffect { onBackdrop?.invoke(completed) }
        // Body and footer are separate siblings so the glass can't re-sample itself or its text.
        val footerOverlay: @Composable BoxScope.() -> Unit = {
            Box(Modifier.matchParentSize().glassForegroundReveal().navigationBarsPadding().imePadding(),
                contentAlignment = Alignment.BottomCenter) { footer(completed) }
        }
        if (LocalReferenceMenuSheetExpansion.current != null) {
            MenuChildSheetGlass(shape, bounds, glassColor, backdropCapture = capture,
                foregroundOverlay = footerOverlay) {
                Column(Modifier.fillMaxSize().glassForegroundReveal().navigationBarsPadding().imePadding(),
                    content = content)
            }
            return@ProvideNestedGlassBackdrop
        }
        val menuMaterial = Build.VERSION.SDK_INT >= 31 && LocalGlassBackgroundBackdrop.current != null
        val playbackMaterial = LocalGlassConfiguration.current != null
        val reveal = LocalGlassReveal.current
        val opticalProgress = if (LocalSongMotion.current.spatialMotionEnabled && reveal != null) {
            { reveal().coerceIn(0f, 1f) }
        } else null
        androidx.compose.runtime.CompositionLocalProvider(LocalPlaybackGlassOptics provides (menuMaterial || playbackMaterial)) {
            Box(bounds.clip(shape)) {
                Box(Modifier.matchParentSize().then(capture)) {
                    CommentGlassBackground(shape, Modifier.matchParentSize(), glassColor, opticalProgress)
                    Column(
                        Modifier.fillMaxSize().then(if (menuMaterial) Modifier else Modifier.liquidTouchLight(shape))
                            .glassForegroundReveal().navigationBarsPadding().imePadding(),
                        content = content,
                    )
                }
                footerOverlay()
            }
        }
    }
}

@Composable
private fun CommentGlassBackground(
    shape: Shape,
    modifier: Modifier,
    glassColor: Color,
    opticalProgress: (() -> Float)?,
) {
    when {
        Build.VERSION.SDK_INT >= 31 && LocalGlassBackgroundBackdrop.current != null ->
            ReferenceButtonCardBackground(shape, modifier, standaloneMenuProgress = opticalProgress)
        LocalGlassConfiguration.current != null ->
            PlaybackGlassBackground(shape, modifier, glassColor, readingSurface = true)
        else -> Box(modifier) {
            CoverBackdropPanel(Modifier.matchParentSize(), fallbackColor = glassColor, transmissionWash = .24f)
            Box(Modifier.matchParentSize().clearLiquidGlass(shape))
        }
    }
}

private fun NeteaseCommentSort.uiDisplayName(): String = when (this) {
    NeteaseCommentSort.RECOMMENDED -> "推荐"
    NeteaseCommentSort.HOT -> "最热"
    NeteaseCommentSort.LATEST -> "最新"
}

internal fun neteaseCommentSortPage(
    sort: NeteaseCommentSort,
    availableSorts: List<NeteaseCommentSort> = NeteaseCommentSort.entries,
): Int = availableSorts.indexOf(sort).coerceAtLeast(0)

internal fun neteaseCommentSortForPage(
    page: Int,
    availableSorts: List<NeteaseCommentSort> = NeteaseCommentSort.entries,
): NeteaseCommentSort? = availableSorts.getOrNull(page)

private fun formatCompactCount(value: Long): String = when {
    value < 10_000L -> value.coerceAtLeast(0L).toString()
    value < 100_000_000L -> String.format(Locale.CHINA, "%.1f万", value / 10_000.0)
        .replace(".0万", "万")
    else -> String.format(Locale.CHINA, "%.1f亿", value / 100_000_000.0)
        .replace(".0亿", "亿")
}

private fun formatVoiceDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "语音"
    val seconds = ((durationMs.coerceAtLeast(0L) + 999L) / 1_000L).coerceAtLeast(1L)
    return "${seconds}″"
}

/**
 * Maps NetEase's voice-comment duration to a compact bubble width. One-second clips remain easy to
 * tap, while longer clips grow steadily until 60 seconds without taking over the comment column.
 */
internal fun voiceCommentChipWidthDp(durationMs: Long): Float {
    val seconds = if (durationMs <= 0L) {
        1L
    } else {
        ((durationMs + 999L) / 1_000L).coerceIn(1L, 60L)
    }
    return 90f + seconds * 2f
}

private val COMMENT_TIME_HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val COMMENT_TIME_MD: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd")
private val COMMENT_TIME_YMD: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

private fun formatCommentTime(epochMillis: Long): String {
    if (epochMillis <= 0L) return ""
    val zone = ZoneId.systemDefault()
    val dateTime = Instant.ofEpochMilli(epochMillis).atZone(zone)
    val today = LocalDate.now(zone)
    return when {
        dateTime.toLocalDate() == today -> dateTime.format(COMMENT_TIME_HM)
        dateTime.year == today.year -> dateTime.format(COMMENT_TIME_MD)
        else -> dateTime.format(COMMENT_TIME_YMD)
    }
}

