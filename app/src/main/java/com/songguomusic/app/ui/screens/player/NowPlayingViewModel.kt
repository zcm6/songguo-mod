package com.songguomusic.app.ui.screens.player

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.data.repository.lyricsCacheKey
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.EmilyVisualSettings
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.NeteasePlaybackAccountRepository
import com.songguomusic.app.data.remote.QishuiPlaybackAccountRepository
import com.songguomusic.app.data.remote.QqPlaybackAccountRepository
import com.songguomusic.app.data.remote.NeteaseCommentPage
import com.songguomusic.app.data.remote.NeteaseCommentReply
import com.songguomusic.app.data.remote.NeteaseCommentSort
import com.songguomusic.app.data.remote.NeteaseSongComment
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.QueueFavoriteFrame
import com.songguomusic.app.ui.QueueSongFavorite
import com.songguomusic.app.ui.favoriteSourceName
import com.songguomusic.app.ui.queueFavoriteStates
import com.songguomusic.app.ui.toggleDisplayedFavorite
import com.songguomusic.app.util.loadArtworkStageTint
import com.songguomusic.app.util.LastArtworkTint
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.Color
import javax.inject.Inject

data class NeteaseCommentsUiState(
    val songKey: String? = null,
    val sort: NeteaseCommentSort = NeteaseCommentSort.RECOMMENDED,
    val comments: List<NeteaseSongComment> = emptyList(),
    val totalCount: Long = 0L,
    val pageNumber: Int = 0,
    val cursor: String? = null,
    val hasMore: Boolean = false,
    val initialLoading: Boolean = false,
    val loadingMore: Boolean = false,
    val paginationErrorMessage: String? = null,
    val posting: Boolean = false,
    val errorMessage: String? = null,
    /** Reply pagination is isolated per owner comment so multiple expanded floors never collide. */
    val replyThreads: Map<Long, NeteaseCommentRepliesUiState> = emptyMap(),
    /** Incremented only after the server accepts a comment, allowing the composer to clear. */
    val postedRevision: Long = 0L,
)

data class NeteaseCommentRepliesUiState(
    val commentId: Long,
    val replies: List<NeteaseCommentReply> = emptyList(),
    val totalCount: Long = 0L,
    val nextCursor: String? = null,
    val nextTime: Long? = null,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val errorMessage: String? = null,
)

@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class NowPlayingViewModel @Inject constructor(
    private val playerController: PlayerController,
    private val lyricsRepository: LyricsRepository,
    private val playlistRepository: PlaylistRepository,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val neteasePlaybackAccountRepository: NeteasePlaybackAccountRepository,
    private val qishuiPlaybackAccountRepository: QishuiPlaybackAccountRepository,
    private val qqPlaybackAccountRepository: QqPlaybackAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val musicPlugins: MusicPluginRepository,
    private val settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    val currentSong = playerController.currentSong
    val isPlaying = playerController.isPlaying
    internal val playbackControlShowsPause = playerController.miniPlayPauseShowsPause
    val positionMs = playerController.positionMs
    val durationMs = playerController.durationMs
    val shuffleEnabled = playerController.shuffleEnabled
    val repeatMode = playerController.repeatMode
    val playMode = playerController.playMode
    val sleepTimerState = playerController.sleepTimerState
    val queue = playerController.queue
    internal val currentQueuePosition = playerController.currentQueuePosition
    val queueSource = playerController.queueSource
    val queuePlaylistKey = playerController.queuePlaylistKey
    val playbackError = playerController.playbackError
    val playbackQualityPreferences = playerController.playbackQualityPreferences
    val qualitySwitching = playerController.qualitySwitching
    /** `null` means the account membership endpoint has not answered authoritatively yet. */
    val neteaseSvipActive: StateFlow<Boolean?> = neteasePlaybackAccountRepository.effectiveNeteaseSvipActive

    val playlists: StateFlow<List<PlaylistEntity>> = playlistRepository.playlists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val _commentsUiState = MutableStateFlow(NeteaseCommentsUiState())
    val commentsUiState: StateFlow<NeteaseCommentsUiState> = _commentsUiState.asStateFlow()
    val neteaseLoggedIn: StateFlow<Boolean> = neteaseAccountRepository.session
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)
    private var commentsLoadJob: Job? = null
    private var commentsRequestToken = 0L
    private val commentFeedCache = NeteaseCommentFeedCache()
    private val commentReplyLoadJobs = mutableMapOf<Long, Job>()
    private val commentReplyRequestTokens = mutableMapOf<Long, Long>()
    private var nextCommentReplyRequestToken = 0L
    private val commentLikeRequests = mutableSetOf<Pair<String, Long>>()

    val showLyricsTranslation: StateFlow<Boolean> = settingsRepository.showLyricsTranslation
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)
    private val liveEmilyVisualSettings = MutableStateFlow<EmilyVisualSettings?>(null)
    val emilyVisualSettings: StateFlow<EmilyVisualSettings> = combine(
        settingsRepository.emilyVisualSettings,
        liveEmilyVisualSettings,
    ) { persisted, live -> live ?: persisted }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), EmilyVisualSettings())
    private var emilySettingsWriteJob: Job? = null

    fun setEmilyVisualSettings(settings: EmilyVisualSettings) {
        val normalized = settings.normalized()
        // Publish immediately in memory for smooth live stage preview, while debouncing
        // DataStore disk persistence so continuous slider drags never thrash I/O.
        liveEmilyVisualSettings.value = normalized
        emilySettingsWriteJob?.cancel()
        emilySettingsWriteJob = viewModelScope.launch {
            delay(120L)
            settingsRepository.setEmilyVisualSettings(normalized)
            if (liveEmilyVisualSettings.value == normalized) {
                liveEmilyVisualSettings.value = null
            }
        }
    }
    val lyricsOffsetMs: StateFlow<Long> = settingsRepository.lyricsOffsetMs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0L)
    val lyricsFontSizeSp: StateFlow<Float> = settingsRepository.lyricsFontSizeSp
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 26f)

    internal fun songFavorite(song: Song): Flow<QueueSongFavorite> {
        if (song.isLocal) return playlistRepository.favoriteIdsForUi.map { QueueSongFavorite(null, null, song.id in it) }
        return playerAccountFavorite(playerAccounts(song)) { account ->
            when (song.source) {
                MusicSource.NETEASE -> {
                    val id = song.neteaseServiceId()
                    neteaseAccountRepository.favoriteRevision.map { id?.let { neteaseAccountRepository.cachedLiked(it, account.id) } }
                }
                MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platformAccountRepository.favoriteSnapshots
                    .map { it[song.source]?.lookup(song, account.id) }
                    .onStart {
                        try {
                            platformAccountRepository.restoreLiked(song.source)
                            // A song opened from a catalog's comment sheet may never have entered the playback queue.
                            if (currentSong.value?.platformRowKey() != song.platformRowKey() &&
                                platformAccountRepository.favoriteSnapshots.value[song.source]?.lookup(song, account.id) == null) {
                                platformAccountRepository.refreshLiked(song)
                            }
                        } catch (_: Exception) {
                            currentCoroutineContext().ensureActive()
                        }
                    }
                MusicSource.PLUGIN -> platformAccountRepository.pluginFavoriteRevision.map { platformAccountRepository.cachedLiked(song) }
                else -> flow {
                    // Spotify can confirm a negative without changing its positive-key set.
                    val cached = platformAccountRepository.cachedLiked(song)
                    val checked = cached ?: try {
                        platformAccountRepository.refreshLiked(song)
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        null
                    }
                    emitAll(platformAccountRepository.likedKeys.map { keys ->
                        platformAccountRepository.cachedLiked(song) ?: when {
                            song.stableKey in keys -> true
                            checked != null -> false
                            else -> null
                        }
                    })
                }
            }
        }
    }

    internal val favoriteFrame = queueFavoriteStates(
        queue, playlistRepository.favoriteIdsForUi, neteaseAccountRepository, platformAccountRepository,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), QueueFavoriteFrame.Empty)

    init {
        viewModelScope.launch {
            kotlinx.coroutines.delay(1_800L)
            runCatching { neteaseAccountRepository.refreshSvipStatus() }
            runCatching { neteasePlaybackAccountRepository.refreshSessionAndSvip() }
            runCatching { qishuiPlaybackAccountRepository.refreshSessionAndVip() }
            runCatching { qqPlaybackAccountRepository.refreshSessionAndVip() }
        }
    }

    internal val lyricsState: StateFlow<PlayingLyricsState> = combine(
        currentSong.distinctPlaybackLyricsRequests(),
        settingsRepository.onlineLyricsEnabled,
    ) { song, _ -> song }
        .flatMapLatest { song ->
            flow {
                if (song == null) {
                    emit(PlayingLyricsState())
                } else {
                    val instant = lyricsRepository.peekCachedLyrics(
                        song,
                        includeWordTimings = true,
                        preferNativeWordLines = true,
                    )
                    if (instant != null) {
                        emit(PlayingLyricsState(song.stableKey, instant))
                        return@flow
                    }
                    emit(PlayingLyricsState(song.stableKey, loading = true))
                    var attempt = 0
                    val document = loadLyricsWithSingleRetry(song.source) {
                        val forceRefresh = attempt > 0
                        attempt++
                        lyricsRepository.loadLyrics(
                            song,
                            includeWordTimings = true,
                            forceRefresh = forceRefresh,
                            preferNativeWordLines = true,
                        )
                    }
                    emit(PlayingLyricsState(song.stableKey, document))
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), PlayingLyricsState())

    /** 专辑封面主色调，用于粒子与歌词舞台着色 */
    private val lastArtworkTint = LastArtworkTint(context)
    val paletteColors: StateFlow<List<Color>> = currentSong
        .map { it?.albumArtUri }
        .distinctUntilChanged()
        .mapLatest { artwork -> if (artwork == null) emptyList() else loadPalette(artwork) }
        // Missing metadata / a failed request must not flash the fallback hue between tracks.
        .filter { it.isNotEmpty() }
        .onStart {
            withContext(Dispatchers.IO) { lastArtworkTint.read() }?.let { emit(listOf(Color(it))) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private suspend fun loadPalette(artwork: android.net.Uri): List<Color> = withContext(Dispatchers.IO) {
        try {
            val tint = loadArtworkStageTint(context, artwork) ?: return@withContext emptyList()
            listOf(Color(tint))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun togglePlay() = playerController.toggleMiniPlayback()
    fun next() = playerController.next()
    fun previous() = playerController.previous()
    fun seekTo(ms: Long) = playerController.seekTo(ms)
    internal fun currentLyricPlaybackPositionMs(songKey: String): Long? =
        playerController.currentLyricPlaybackPositionMs(songKey)
    internal fun currentLyricPlaybackClockSample(songKey: String): com.songguomusic.app.player.LyricPlaybackClockSample? =
        playerController.currentLyricPlaybackClockSample(songKey)
    internal fun acquireWordTimedLyricsClock() = playerController.acquireWordTimedLyricsClock()
    internal fun releaseWordTimedLyricsClock() = playerController.releaseWordTimedLyricsClock()

    fun setShowLyricsTranslation(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setShowLyricsTranslation(enabled)
    }
    fun setLyricsOffsetMs(offsetMs: Long) = viewModelScope.launch {
        settingsRepository.setLyricsOffsetMs(offsetMs)
    }
    fun setLyricsFontSizeSp(fontSizeSp: Float) = viewModelScope.launch {
        settingsRepository.setLyricsFontSizeSp(fontSizeSp)
    }
    fun cyclePlayMode() = playerController.cyclePlayMode()
    fun setSleepTimer(minutes: Int?, finishCurrentTrack: Boolean = false) =
        playerController.setSleepTimer(minutes, finishCurrentTrack)
    fun setSleepTimerFinishCurrentTrack(enabled: Boolean) =
        playerController.setSleepTimerFinishCurrentTrack(enabled)
    fun playAt(index: Int) = playerController.playAt(index)
    fun removeCurrentSong() = playerController.removeCurrentSong()
    fun removeAt(index: Int) = playerController.removeAt(index)
    fun moveAt(fromIndex: Int, toIndex: Int) = playerController.moveItem(fromIndex, toIndex)

    suspend fun refreshPlaybackAvailability() = playerController.refreshCurrentPlaybackAvailability()

    fun changePlaybackQuality(source: MusicSource, quality: PlaybackQuality) {
        viewModelScope.launch {
            playerController.changePlaybackQuality(source, quality)
        }
    }

    fun togglePlayAt(index: Int) = playerController.togglePlayAt(index)

    internal fun togglePlayerFavorite(
        song: Song, displayed: QueueSongFavorite?, requirePlayingSong: Boolean = true, scope: CoroutineScope = viewModelScope,
    ) {
        val trackKey = song.platformRowKey()
        val visible = if (requirePlayingSong) currentSong.map { it?.platformRowKey() == trackKey } else flowOf(true)
        changeFavorite(song, displayed, visible, scope)
    }

    internal fun toggleQueueFavorite(song: Song, displayed: QueueSongFavorite) {
        val trackKey = song.platformRowKey()
        changeFavorite(song, displayed, queue.map { tracks -> tracks.any { it.platformRowKey() == trackKey } }, viewModelScope)
    }

    private fun changeFavorite(song: Song, displayed: QueueSongFavorite?, visible: Flow<Boolean>, scope: CoroutineScope) {
        if (displayed == null) return
        val sourceName = song.favoriteSourceName()
        scope.launch {
            if (!visible.first()) return@launch
            val accounts = playerAccounts(song)
            val signedOut = if (song.source == MusicSource.SPOTIFY) accounts.first() == null
                else displayed.owner == null && displayed.credentialGeneration == null
            if (!song.isLocal && signedOut) {
                val message = if (song.source == MusicSource.PLUGIN) "请先启用这首歌曲对应的音源" else "请先登录$sourceName"
                AppNoticeCenter.post(message, failure = true)
                return@launch
            }
            val target = if (song.isLocal) visible else visible.combine(accounts) { shown, account ->
                shown && account?.accepts(displayed) == true
            }
            whilePlayerTarget(target) {
                try {
                    val message = toggleDisplayedFavorite(song, displayed, playlistRepository, neteaseAccountRepository, platformAccountRepository)
                    if (target.first()) AppNoticeCenter.post(message)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (target.first()) AppNoticeCenter.postFailure("${sourceName}收藏操作未完成", error)
                }
            }
        }
    }

    private fun playerAccounts(song: Song): Flow<PlayerFavoriteAccount?> = when (song.source) {
        MusicSource.LOCAL -> flowOf(null)
        MusicSource.NETEASE -> neteaseAccountRepository.session.map { session ->
            session?.profile?.userId?.let { PlayerFavoriteAccount(it.toString()) }
        }
        MusicSource.PLUGIN -> combine(musicPlugins.store.plugins, musicPlugins.accountChanges.onStart { emit("") }) { _, _ ->
            platformAccountRepository.pluginSongAccountOwner(song)?.let { PlayerFavoriteAccount(it) }
        }.onStart { musicPlugins.initialize() }
        else -> platformAccountRepository.session(song.source).map { session ->
            if (session?.loggedIn != true) return@map null
            val generation = session.credentialGeneration.takeIf(String::isNotBlank)
            when {
                song.source == MusicSource.QISHUI && generation == null -> null
                session.userId.isNotBlank() || generation != null || song.source == MusicSource.SPOTIFY ->
                    PlayerFavoriteAccount(session.userId, generation)
                else -> null
            }
        }
    }.distinctUntilChanged()

    private fun platformAccountOwners(song: Song): Flow<String?> = playerAccounts(song).map { account ->
        if (song.source == MusicSource.QISHUI) account?.credentialGeneration else account?.id
    }

    private fun Song.writeOwner(account: String): String? = when (source) {
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN, MusicSource.PLUGIN -> account
        MusicSource.QISHUI -> account.takeIf(String::isNotBlank)
        else -> null
    }

    fun addToPlaylist(playlistId: Long, songId: Long) {
        if (queue.value.none { it.isLocal && it.id == songId }) return
        viewModelScope.launch {
            runCatching { playlistRepository.addSongToPlaylist(playlistId, songId) }
                .onSuccess { AppNoticeCenter.post("已加入本地歌单") }
                .onFailure { AppNoticeCenter.postFailure("未能加入本地歌单", it) }
        }
    }

    fun createAndAdd(name: String, songId: Long) {
        if (queue.value.none { it.isLocal && it.id == songId }) return
        viewModelScope.launch {
            runCatching {
                val id = playlistRepository.createPlaylist(name)
                playlistRepository.addSongToPlaylist(id, songId)
            }.onSuccess { AppNoticeCenter.post("已加入《$name》") }
                .onFailure { AppNoticeCenter.postFailure("未能加入《$name》", it) }
        }
    }

    /** Opens the current song's last feed without turning every sheet reopen into a refresh. */
    fun ensureComments(song: Song) {
        if (song.source != MusicSource.NETEASE) return
        val current = _commentsUiState.value
        val preferredSort = if (current.songKey == song.stableKey) {
            current.sort
        } else {
            NeteaseCommentSort.RECOMMENDED
        }
        selectCommentSort(song, preferredSort)
    }

    fun selectCommentSort(song: Song, sort: NeteaseCommentSort) {
        if (song.source != MusicSource.NETEASE) return
        val current = _commentsUiState.value
        if (current.songKey == song.stableKey && current.sort == sort &&
            (current.initialLoading || current.pageNumber > 0)
        ) return

        if (current.songKey == song.stableKey) commentFeedCache.store(current)
        commentFeedCache.prepareSong(song.stableKey)
        val cached = commentFeedCache.restore(song.stableKey, sort, current)
        if (cached != null) {
            commentsLoadJob?.cancel()
            commentsLoadJob = null
            commentsRequestToken += 1L
            commentReplyLoadJobs.values.forEach { it.cancel() }
            commentReplyLoadJobs.clear()
            commentReplyRequestTokens.clear()
            _commentsUiState.value = cached
            return
        }
        loadComments(song = song, sort = sort, reset = true)
    }

    fun loadMoreComments(song: Song) {
        val state = _commentsUiState.value
        if (song.source != MusicSource.NETEASE ||
            state.songKey != song.stableKey ||
            state.initialLoading || state.loadingMore || !state.hasMore
        ) return
        loadComments(song = song, sort = state.sort, reset = false)
    }

    fun loadCommentReplies(song: Song, commentId: Long, reset: Boolean = true) {
        val commentsState = _commentsUiState.value
        if (song.source != MusicSource.NETEASE ||
            commentId <= 0L || commentsState.songKey != song.stableKey
        ) return
        val previous = commentsState.replyThreads[commentId]
        if (!reset && (previous == null || previous.loading || previous.loadingMore || !previous.hasMore)) {
            return
        }

        if (reset) commentReplyLoadJobs.remove(commentId)?.cancel()
        val token = ++nextCommentReplyRequestToken
        commentReplyRequestTokens[commentId] = token
        val loadingState = if (reset) {
            NeteaseCommentRepliesUiState(
                commentId = commentId,
                totalCount = commentsState.comments
                    .firstOrNull { it.id == commentId }
                    ?.replyCount
                    ?: 0L,
                loading = true,
            )
        } else {
            previous!!.copy(loadingMore = true, errorMessage = null)
        }
        _commentsUiState.value = commentsState.copy(
            replyThreads = commentsState.replyThreads + (commentId to loadingState),
        )

        val job = viewModelScope.launch {
            try {
                runCatching {
                    neteaseAccountRepository.loadSongCommentReplies(
                        songId = checkNotNull(song.neteaseServiceId()) { "缺少有效的网易云歌曲 ID" },
                        parentCommentId = commentId,
                        cursor = if (reset) null else previous?.nextCursor,
                        time = if (reset) null else previous?.nextTime,
                    )
                }.onSuccess { page ->
                    val current = _commentsUiState.value
                    val thread = current.replyThreads[commentId]
                    if (commentReplyRequestTokens[commentId] != token ||
                        current.songKey != song.stableKey || thread == null
                    ) return@onSuccess
                    val merged = if (reset) page.replies else {
                        (thread.replies + page.replies).distinctBy(NeteaseCommentReply::id)
                    }
                    _commentsUiState.value = current.copy(
                        replyThreads = current.replyThreads + (commentId to thread.copy(
                            replies = merged,
                            totalCount = page.totalCount,
                            nextCursor = page.nextCursor,
                            nextTime = page.nextTime,
                            hasMore = page.hasMore,
                            loading = false,
                            loadingMore = false,
                            errorMessage = null,
                        )),
                    )
                }.onFailure { error ->
                    val current = _commentsUiState.value
                    val thread = current.replyThreads[commentId]
                    if (commentReplyRequestTokens[commentId] != token ||
                        current.songKey != song.stableKey || thread == null
                    ) return@onFailure
                    _commentsUiState.value = current.copy(
                        replyThreads = current.replyThreads + (commentId to thread.copy(
                            loading = false,
                            loadingMore = false,
                            errorMessage = error.message ?: "评论回复加载失败",
                        )),
                    )
                }
            } finally {
                if (commentReplyRequestTokens[commentId] == token) {
                    commentReplyLoadJobs.remove(commentId)
                }
            }
        }
        commentReplyLoadJobs[commentId] = job
    }

    fun loadMoreCommentReplies(song: Song, commentId: Long) {
        loadCommentReplies(song = song, commentId = commentId, reset = false)
    }

    private fun loadComments(
        song: Song,
        sort: NeteaseCommentSort,
        reset: Boolean,
        preserveCurrentFeed: Boolean = true,
    ) {
        val previous = _commentsUiState.value
        val nextPage = if (reset) 1 else previous.pageNumber + 1
        // Each sort owns its pagination state. Carry the server cursor only within the selected
        // feed; switching tabs resets both the list and cursor below.
        val responseCursor = if (!reset) previous.cursor else null
        if (reset) {
            if (preserveCurrentFeed && previous.songKey == song.stableKey) {
                commentFeedCache.store(previous)
            }
            commentFeedCache.prepareSong(song.stableKey)
            commentsLoadJob?.cancel()
            commentReplyLoadJobs.values.forEach { it.cancel() }
            commentReplyLoadJobs.clear()
            commentReplyRequestTokens.clear()
        }
        val token = ++commentsRequestToken
        _commentsUiState.value = if (reset) {
            NeteaseCommentsUiState(
                songKey = song.stableKey,
                sort = sort,
                totalCount = if (previous.songKey == song.stableKey) previous.totalCount else 0L,
                initialLoading = true,
                posting = previous.posting,
                postedRevision = previous.postedRevision,
            )
        } else {
            previous.copy(
                loadingMore = true,
                errorMessage = null,
                paginationErrorMessage = null,
            )
        }
        commentsLoadJob = viewModelScope.launch {
            runCatching {
                neteaseAccountRepository.loadSongComments(
                    songId = checkNotNull(song.neteaseServiceId()) { "缺少有效的网易云歌曲 ID" },
                    sort = sort,
                    pageNumber = nextPage,
                    cursor = responseCursor,
                )
            }.onSuccess { page ->
                val current = _commentsUiState.value
                if (token != commentsRequestToken ||
                    current.songKey != song.stableKey || current.sort != sort
                ) return@onSuccess
                val merged = if (reset) page.comments else {
                    (current.comments + page.comments).distinctBy(NeteaseSongComment::id)
                }
                val updated = current.copy(
                    comments = merged,
                    totalCount = page.totalCount,
                    pageNumber = nextPage,
                    cursor = page.cursor,
                    hasMore = page.hasMore,
                    initialLoading = false,
                    loadingMore = false,
                    errorMessage = null,
                    paginationErrorMessage = null,
                )
                _commentsUiState.value = updated
                commentFeedCache.store(updated)
                resolveCommentVoicesInBackground(
                    songKey = song.stableKey,
                    sort = sort,
                    page = page,
                )
            }.onFailure { error ->
                val current = _commentsUiState.value
                if (token != commentsRequestToken || current.songKey != song.stableKey) {
                    return@onFailure
                }
                val message = error.message ?: "评论加载失败"
                val updated = if (reset) {
                    current.copy(
                        initialLoading = false,
                        loadingMore = false,
                        errorMessage = message,
                    )
                } else {
                    current.copy(
                        initialLoading = false,
                        loadingMore = false,
                        paginationErrorMessage = message,
                    )
                }
                _commentsUiState.value = updated
                commentFeedCache.store(updated)
            }
        }
    }

    private fun resolveCommentVoicesInBackground(
        songKey: String,
        sort: NeteaseCommentSort,
        page: NeteaseCommentPage,
    ) {
        if (page.comments.none { it.voice?.url.isNullOrBlank() && !it.voice?.nosKey.isNullOrBlank() }) {
            return
        }
        viewModelScope.launch {
            runCatching { neteaseAccountRepository.resolveSongCommentVoiceUrls(page) }
                .onSuccess { resolvedPage ->
                    val voiceByCommentId = resolvedPage.comments
                        .mapNotNull { comment -> comment.voice?.let { comment.id to it } }
                        .toMap()
                    if (voiceByCommentId.isEmpty()) return@onSuccess
                    val patchVoices: (NeteaseCommentsUiState) -> NeteaseCommentsUiState = { state ->
                        state.copy(
                            comments = state.comments.map { comment ->
                                voiceByCommentId[comment.id]?.let { voice ->
                                    comment.copy(voice = voice)
                                } ?: comment
                            },
                        )
                    }
                    commentFeedCache.updateFeeds(songKey, patchVoices)
                    val current = _commentsUiState.value
                    if (current.songKey != songKey || current.sort != sort) return@onSuccess
                    val updated = patchVoices(current)
                    _commentsUiState.value = updated
                    commentFeedCache.store(updated)
                }
            // A missing voice attachment is non-fatal: text comments remain fully usable.
        }
    }

    fun sendComment(
        song: Song,
        content: String,
        replyToCommentId: Long? = null,
        replyThreadRootCommentId: Long? = replyToCommentId,
    ) {
        if (song.source != MusicSource.NETEASE || _commentsUiState.value.posting) return
        val normalized = content.trim()
        if (normalized.isEmpty() || (replyToCommentId != null && replyToCommentId <= 0L)) return
        _commentsUiState.value = _commentsUiState.value.copy(posting = true, errorMessage = null)
        viewModelScope.launch {
            runCatching {
                neteaseAccountRepository.sendSongComment(
                    checkNotNull(song.neteaseServiceId()) { "缺少有效的网易云歌曲 ID" },
                    normalized,
                    replyToCommentId,
                )
            }.onSuccess {
                val current = _commentsUiState.value
                val revision = current.postedRevision + 1L
                val rootCommentId = replyThreadRootCommentId ?: replyToCommentId
                val updated = current.copy(
                    posting = false,
                    postedRevision = revision,
                    comments = if (replyToCommentId == null || current.songKey != song.stableKey) {
                        current.comments
                    } else {
                        current.comments.map { comment ->
                            if (comment.id == rootCommentId) {
                                comment.copy(replyCount = comment.replyCount + 1L)
                            } else {
                                comment
                            }
                        }
                    },
                )
                _commentsUiState.value = updated
                if (current.songKey == song.stableKey) {
                    commentFeedCache.store(current)
                    if (replyToCommentId != null && rootCommentId != null) {
                        commentFeedCache.updateFeeds(song.stableKey) { state ->
                            state.copy(
                                comments = state.comments.map { comment ->
                                    if (comment.id == rootCommentId) {
                                        comment.copy(replyCount = comment.replyCount + 1L)
                                    } else {
                                        comment
                                    }
                                },
                            )
                        }
                    }
                    commentFeedCache.store(updated)
                }
                if (replyToCommentId == null && current.songKey == song.stableKey) {
                    // Newly submitted root comments are deterministic in the chronological feed.
                    commentFeedCache.invalidate(song.stableKey, NeteaseCommentSort.LATEST)
                    loadComments(
                        song = song,
                        sort = NeteaseCommentSort.LATEST,
                        reset = true,
                        preserveCurrentFeed = false,
                    )
                } else if (current.songKey == song.stableKey) {
                    // Keep the selected root feed in place and refresh only the affected floor.
                    rootCommentId?.let { loadCommentReplies(song, it, reset = true) }
                }
            }.onFailure { error ->
                _commentsUiState.value = _commentsUiState.value.copy(
                    posting = false,
                    errorMessage = error.message ?: "评论发送失败",
                )
            }
        }
    }

    fun toggleCommentLike(song: Song, commentId: Long) {
        if (song.source != MusicSource.NETEASE) return
        val before = _commentsUiState.value
        val target = before.comments.firstOrNull { it.id == commentId } ?: return
        val requestKey = song.stableKey to commentId
        if (!commentLikeRequests.add(requestKey)) return
        val liked = !target.liked
        val optimistic = before.copy(
            comments = before.comments.map { comment ->
                if (comment.id != commentId) comment else comment.copy(
                    liked = liked,
                    likedCount = (comment.likedCount + if (liked) 1 else -1).coerceAtLeast(0L),
                )
            },
            errorMessage = null,
        )
        _commentsUiState.value = optimistic
        commentFeedCache.store(before)
        commentFeedCache.updateFeeds(song.stableKey) { state ->
            state.copy(
                comments = state.comments.map { comment ->
                    if (comment.id != commentId) comment else comment.copy(
                        liked = liked,
                        likedCount = (comment.likedCount + if (liked) 1 else -1).coerceAtLeast(0L),
                    )
                },
            )
        }
        commentFeedCache.store(optimistic)
        viewModelScope.launch {
            runCatching {
                neteaseAccountRepository.setSongCommentLiked(
                    songId = checkNotNull(song.neteaseServiceId()) { "缺少有效的网易云歌曲 ID" },
                    commentId = commentId,
                    liked = liked,
                )
            }.onFailure { error ->
                val current = _commentsUiState.value
                if (current.songKey == song.stableKey) {
                    val reverted = current.copy(
                        comments = current.comments.map { comment ->
                            if (comment.id != commentId) comment else comment.copy(
                                liked = target.liked,
                                likedCount = target.likedCount,
                            )
                        },
                        errorMessage = error.message ?: "评论点赞失败",
                    )
                    _commentsUiState.value = reverted
                    commentFeedCache.updateFeeds(song.stableKey) { state ->
                        state.copy(
                            comments = state.comments.map { comment ->
                                if (comment.id != commentId) comment else comment.copy(
                                    liked = target.liked,
                                    likedCount = target.likedCount,
                                )
                            },
                        )
                    }
                    commentFeedCache.store(reverted)
                }
            }.also {
                commentLikeRequests.remove(requestKey)
            }
        }
    }

    internal fun writableNeteasePlaylists(refreshes: Flow<Unit>): Flow<PlayerPlaylistDirectory<RemotePlaylist>> =
        playerPlaylistDirectory(neteaseAccountRepository.session.map { it?.profile?.userId?.toString() }, refreshes,
            signedOutMessage = "请先登录网易云音乐") { _, forceRefresh ->
            neteaseAccountRepository.loadPlaylists(forceRefresh, allowStaleOnFailure = false).filter(RemotePlaylist::owned)
        }

    internal fun addNeteaseToPlaylist(playlist: RemotePlaylist, song: Song, owner: String) {
        val id = song.neteaseServiceId() ?: return
        if (!playlist.owned) return
        addPlayerPlaylist(song, owner, playlist.name) {
            check(if (playlist.favorite) neteaseAccountRepository.setSongLikedConfirmed(id, true, song, expectedOwner = owner)
                else neteaseAccountRepository.addSongToPlaylistConfirmed(playlist.id, id, song, expectedOwner = owner))
        }
    }

    internal fun writablePlayerPlaylists(song: Song, refreshes: Flow<Unit>): Flow<PlayerPlaylistDirectory<PlatformPlaylist>> {
        val signedOut = if (song.source == MusicSource.PLUGIN) "请先启用这首歌对应的音源" else "请先登录${song.source.displayName}"
        return playerPlaylistDirectory(platformAccountOwners(song), refreshes, signedOut) { _, forceRefresh ->
            platformAccountRepository.loadPlaylists(
                source = song.source, forceRefresh = forceRefresh, pluginId = song.pluginId, allowStaleOnFailure = false,
            ).filter { it.writableForPlayerSong(song) }
        }
    }

    internal fun addPlatformToPlaylist(playlist: PlatformPlaylist, song: Song, owner: String) {
        if (!playlist.writableForPlayerSong(song)) return
        addPlayerPlaylist(song, owner, playlist.name) {
            if (song.source == MusicSource.QISHUI) {
                platformAccountRepository.addToPlaylist(
                    playlist = playlist,
                    song = song,
                    expectedCredentialGeneration = owner.takeIf(String::isNotBlank),
                )
            } else {
                platformAccountRepository.addToPlaylist(playlist, song, expectedOwner = song.writeOwner(owner))
            }
        }
    }

    private fun addPlayerPlaylist(song: Song, owner: String, name: String, add: suspend () -> Unit) {
        val trackKey = song.platformRowKey()
        viewModelScope.launch {
            val matches = platformAccountOwners(song).combine(currentSong) { activeOwner, current ->
                activeOwner == owner && current?.platformRowKey() == trackKey
            }
            whilePlayerTarget(matches) {
                try {
                    add()
                    if (matches.first()) AppNoticeCenter.post("已加入《$name》")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (matches.first()) AppNoticeCenter.postFailure("未能加入《$name》", error)
                }
            }
        }
    }

}

internal data class PlayingLyricsState(
    val songKey: String? = null,
    val document: LyricDocument? = null,
    val loading: Boolean = false,
)

/** Transport URL, headers and artwork may arrive after the track is already visible. */
internal fun Flow<Song?>.distinctPlaybackLyricsRequests(): Flow<Song?> = distinctUntilChangedBy { song ->
    if (song == null) null else lyricsCacheKey(song) to (if (song.isLocal) song.path else null)
}

/** Remote protocols occasionally return a transient empty body; retry once without caching null. */
internal suspend fun loadLyricsWithSingleRetry(
    source: MusicSource,
    retryDelayMs: Long = 800L,
    loader: suspend () -> LyricDocument?,
): LyricDocument? {
    val first = loader()
    if (first != null || source == MusicSource.LOCAL) return first
    delay(retryDelayMs.coerceAtLeast(0L))
    return loader()
}
