package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.ui.components.AppNoticeCenter

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith

import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.LocalPopupCoverBackdrop
import android.annotation.SuppressLint
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.NeteaseRecommendationRefresh
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.remote.hasFreshNeteaseQualityCatalog
import com.songguomusic.app.data.remote.withNeteaseAvailabilityFrom
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.collectionPlaybackStartIndex
import com.songguomusic.app.ui.components.AccountPlaylistSongRow
import com.songguomusic.app.ui.components.LocalSongDownloadRequest
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.components.paintOnlyRetiringScene
import com.songguomusic.app.ui.components.NeteaseAddToPlaylistDialog
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassLazyColumn
import com.songguomusic.app.ui.screens.playlist.SongCollectionPagePullRefresh
import com.songguomusic.app.ui.screens.playlist.SongCollectionRefresh
import com.songguomusic.app.ui.screens.playlist.songCollectionRowKeys
import com.songguomusic.app.ui.screens.playlist.LocalPlaylistHeaderCollapse
import com.songguomusic.app.ui.screens.playlist.PlaylistDetailScene
import com.songguomusic.app.ui.screens.playlist.playlistWallHeaderCollapseSpace
import com.songguomusic.app.ui.screens.playlist.PlaylistGlassListCard
import com.songguomusic.app.ui.screens.playlist.PlaylistBatchBar
import com.songguomusic.app.ui.screens.playlist.PlaylistBatchSelection
import com.songguomusic.app.ui.screens.playlist.PlaylistSelectableSongRow
import com.songguomusic.app.ui.screens.playlist.rememberPlaylistBatchSelection
import com.songguomusic.app.ui.motion.LocalSongPlayerListScope
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.screens.playlist.PlaylistSongDivider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlin.math.roundToInt
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.launch

enum class NeteaseRecommendationCollection(val title: String) {
    DAILY("每日推荐"),
    RADAR("私人雷达"),
}

/** Freeze real songs and their owner before a picker or a sequential account mutation. */
internal data class DailyRecommendationBatch(
    val songs: List<Song>,
    val source: MusicSource,
    val accountId: String,
    val collection: NeteaseRecommendationCollection,
)

@HiltViewModel
@SuppressLint("UnsafeOptInUsageError")
class DailyRecommendationViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val playerController: PlayerController,
) : ViewModel() {
    val source: MusicSource = runCatching {
        MusicSource.valueOf(savedStateHandle.get<String>("source").orEmpty())
    }.getOrDefault(MusicSource.NETEASE)
    val collection: NeteaseRecommendationCollection = if (source == MusicSource.NETEASE) runCatching {
        NeteaseRecommendationCollection.valueOf(savedStateHandle.get<String>("collection").orEmpty())
    }.getOrDefault(NeteaseRecommendationCollection.DAILY) else NeteaseRecommendationCollection.DAILY
    val supportsBatchActions: Boolean = source == MusicSource.NETEASE ||
        source == MusicSource.QQ || source == MusicSource.KUGOU
    private val initialNeteaseAccountId: String? = if (source == MusicSource.NETEASE) {
        neteaseAccountRepository.peekActiveAccountId()
    } else null
    private val initialCachedSongs: List<Song> = if (source == MusicSource.NETEASE && initialNeteaseAccountId != null) {
        when (collection) {
            NeteaseRecommendationCollection.DAILY -> neteaseAccountRepository.peekCachedDailySongs(initialNeteaseAccountId)
            NeteaseRecommendationCollection.RADAR -> neteaseAccountRepository.peekCachedPrivateRadarSongs(initialNeteaseAccountId)
        }
    } else emptyList()

    val loggedIn = MutableStateFlow(initialNeteaseAccountId != null)
    val songs = MutableStateFlow(initialCachedSongs)
    val loading = MutableStateFlow(false)
    val refreshing = MutableStateFlow(false)
    val resolvingKey = MutableStateFlow<String?>(null)
    val playbackRequestKey = MutableStateFlow<String?>(null)
    val favoritePendingKeys = MutableStateFlow<Set<String>>(emptySet())
    val notice = MutableStateFlow<String?>(null)
    val neteaseLikedSongIds = neteaseAccountRepository.likedSongIds
    val platformLikedKeys = platformAccountRepository.likedKeys
    val writableNeteasePlaylists = MutableStateFlow<List<RemotePlaylist>>(emptyList())
    val writablePlatformPlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    val playlistsLoading = MutableStateFlow(false)
    val batchBusy = MutableStateFlow(false)
    val accountId = MutableStateFlow(initialNeteaseAccountId)
    private var loadJob: Job? = null
    private var batchJob: Job? = null
    private var singleActionJob: Job? = null
    private var playlistsJob: Job? = null
    private val favoriteJobs = mutableMapOf<String, Job>()
    private val playbackAvailability = mutableMapOf<String, Song>()

    init {
        val accountFlow: Flow<String> = when (source) {
            MusicSource.NETEASE ->
                neteaseAccountRepository.session
                    .map { it?.profile?.userId?.takeIf { id -> id > 0 }?.toString().orEmpty() }
            MusicSource.QQ, MusicSource.KUGOU ->
                platformAccountRepository.session(source)
                    .map { it?.takeIf { session -> session.loggedIn }?.userId.orEmpty() }
            else -> kotlinx.coroutines.flow.flowOf("")
        }
        viewModelScope.launch {
            accountFlow.distinctUntilChanged().collectLatest { activeAccount ->
                val sameSeededAccount = activeAccount.isNotBlank() &&
                    activeAccount == accountId.value &&
                    songs.value.isNotEmpty()
                if (!sameSeededAccount) {
                    // Revoke UI admission before waiting for any old account request to retire.
                    accountId.value = null
                    loggedIn.value = false
                    clearSongs()
                }
                writableNeteasePlaylists.value = emptyList()
                writablePlatformPlaylists.value = emptyList()
                val retiring = listOfNotNull(loadJob, batchJob, singleActionJob, playlistsJob) + favoriteJobs.values.toList()
                retiring.forEach { it.cancel() }
                retiring.forEach { it.join() }
                loadJob = null
                batchJob = null
                singleActionJob = null
                playlistsJob = null
                favoriteJobs.clear()
                favoritePendingKeys.value = emptySet()
                batchBusy.value = false
                resolvingKey.value = null
                playbackRequestKey.value = null
                playlistsLoading.value = false
                loading.value = source == MusicSource.NETEASE && activeAccount.isNotBlank() && !sameSeededAccount
                refreshing.value = false
                accountId.value = activeAccount.takeIf(String::isNotBlank)
                loggedIn.value = activeAccount.isNotBlank()
                if (loggedIn.value && source != MusicSource.NETEASE) load()
            }
        }
    }

    internal fun refresh() = load(forceRefresh = true)

    internal suspend fun checkNeteaseRecommendations(expectedAccountId: String) {
        // A pull already running can finish first. Its fresh result is reused below.
        loadJob?.join()
        currentCoroutineContext().ensureActive()
        if (accountId.value == expectedAccountId) load()
    }

    private fun load(forceRefresh: Boolean = false) {
        if (!loggedIn.value || loadJob?.isActive == true || batchBusy.value) return
        loading.value = true
        refreshing.value = forceRefresh
        loadJob = viewModelScope.launch {
            try {
                val loaded = if (source == MusicSource.NETEASE) when (collection) {
                    NeteaseRecommendationCollection.DAILY -> neteaseAccountRepository.loadDailySongs(
                        forceRefresh, allowStaleOnFailure = !forceRefresh,
                    )
                    NeteaseRecommendationCollection.RADAR -> neteaseAccountRepository.loadPrivateRadar(
                        forceRefresh, allowStaleOnFailure = !forceRefresh,
                    ).second
                } else {
                    platformAccountRepository.loadDailySongs(source, forceRefresh, allowStaleOnFailure = !forceRefresh)
                }
                currentCoroutineContext().ensureActive()
                val loadedKeys = loaded.mapTo(HashSet(), Song::stableKey)
                playbackAvailability.keys.retainAll(loadedKeys)
                songs.value = loaded
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                notice.value = error.message ?: "${collection.title}加载失败"
                if (forceRefresh) AppNoticeCenter.post("刷新暂未完成，请稍后重试", failure = true)
            } finally {
                loading.value = false
                refreshing.value = false
            }
        }
    }

    internal suspend fun warmPlaybackTransport() = neteaseAccountRepository.warmPlaybackTransport()

    fun playAll(onStarted: () -> Unit) {
        val index = collectionPlaybackStartIndex(songs.value.size, playerController.playMode.value) ?: return
        play(index, onStarted)
    }

    fun play(index: Int, onStarted: () -> Unit) {
        playResolved(index, false, onStarted)
    }

    fun playFromCd(index: Int, onPlaying: () -> Unit) {
        playResolved(index, true, onPlaying)
    }

    private fun playResolved(index: Int, confirmPlaying: Boolean, onStarted: () -> Unit) {
        val snapshot = songs.value.toList()
        val selected = snapshot.getOrNull(index) ?: return
        launchSingle(selected, playback = true) { owner ->
            playerController.warmTrackForPlayback(selected)
            val resolution = resolvePlayback(selected, owner)
            currentCoroutineContext().ensureActive()
            checkBatchOwner(owner)
            val playable = resolution.song
            if (playable == null) {
                notice.value = resolution.message ?: "这首歌暂时无法播放"
            } else if (playable.stableKey != selected.stableKey) {
                notice.value = "歌曲信息已变化，请重试"
            } else {
                val listName = if (source == MusicSource.NETEASE) collection.title else "每日推荐"
                playerController.playOnlineQueue(snapshot, index, playable, "${source.displayName}$listName")
                resolution.message?.let { notice.value = it }
                if (confirmPlaying && !awaitCdPlayback(playable.stableKey)) return@launchSingle
                checkBatchOwner(owner)
                onStarted()
            }
        }
    }

    /** Confirm this media item on the real engine, independently of the smoothed UI play flag. */
    private suspend fun awaitCdPlayback(songKey: String): Boolean = callbackFlow {
        val active = playerController.player
        fun publish() {
            when {
                active.currentMediaItem?.mediaId != songKey || active.playerError != null ||
                    !active.playWhenReady || active.playbackState == Player.STATE_ENDED -> trySend(false)
                active.playbackState == Player.STATE_READY && active.isPlaying -> trySend(true)
            }
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = publish()
        }
        active.addListener(listener)
        publish()
        awaitClose { active.removeListener(listener) }
    }.first()

    fun playNext(song: Song) {
        if (song.platformData["unplayable_reason"] != null) return
        launchSingle(song) { owner ->
            val resolution = resolvePlayback(song, owner)
            currentCoroutineContext().ensureActive()
            checkBatchOwner(owner)
            resolution.song?.let {
                playerController.playNext(it)
                notice.value = "《${song.title}》已设为下一首"
            } ?: run { notice.value = resolution.message ?: "当前歌曲暂时无法播放" }
        }
    }

    fun toggleFavorite(song: Song) {
        if (song.source != source || !loggedIn.value || batchBusy.value || song.stableKey in favoritePendingKeys.value) return
        val owner = accountId.value ?: return
        val songKey = song.stableKey
        // The account repositories publish optimistic hearts and roll back a failed mutation.
        favoritePendingKeys.value += songKey
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                checkBatchOwner(owner)
                if (song.source == MusicSource.NETEASE) {
                    val liked = song.id in neteaseLikedSongIds.value
                    check(neteaseAccountRepository.setSongLikedConfirmed(song.id, !liked, song, expectedOwner = owner))
                    checkBatchOwner(owner)
                    notice.value = if (liked) "已从网易云我喜欢移除" else "已添加到网易云我喜欢"
                } else {
                    val key = song.stableKey
                    val nowLiked = platformAccountRepository.toggleLiked(song, key in platformLikedKeys.value, expectedOwner = owner)
                    checkBatchOwner(owner)
                    notice.value = if (nowLiked) "已添加到${song.source.displayName}我喜欢" else "已从${song.source.displayName}我喜欢移除"
                }
                notice.value?.let { AppNoticeCenter.post(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BatchAccountChanged) {
                notice.value = "账号已变化，收藏操作已停止"
                AppNoticeCenter.post("账号已变化，收藏操作已停止", failure = true)
            } catch (error: Exception) {
                notice.value = error.message ?: "收藏未完成，请重试"
                AppNoticeCenter.post("收藏未完成，请重试", failure = true)
            } finally {
                if (favoriteJobs[songKey] === currentCoroutineContext()[Job]) {
                    favoriteJobs.remove(songKey)
                    favoritePendingKeys.value -= songKey
                }
            }
        }
        favoriteJobs[songKey] = job
        job.start()
    }

    private suspend fun resolvePlayback(song: Song, owner: String): RemoteMusicRepository.PlaybackResolution {
        val observed = playbackAvailability[song.stableKey]?.takeIf { it.hasFreshNeteaseQualityCatalog() }
        val request = if (song.hasFreshNeteaseQualityCatalog()) song
            else observed?.let { song.withNeteaseAvailabilityFrom(it) } ?: song
        val resolution = remoteMusicRepository.resolvePlayback(request)
        checkBatchOwner(owner)
        resolution.observedSong?.takeIf {
            it.hasFreshNeteaseQualityCatalog() && it.stableKey == song.stableKey &&
                songs.value.any { current -> current.stableKey == song.stableKey }
        }?.let {
            // Retain catalog metadata only, using the existing six-hour freshness policy.
            playbackAvailability[song.stableKey] = song.copy(remoteStreamUrl = null).withNeteaseAvailabilityFrom(it)
        }
        return resolution
    }

    fun loadWritablePlaylists(song: Song) = loadWritablePlaylistsForSource(song.source, accountId.value)

    internal fun loadWritableBatchPlaylists(batch: DailyRecommendationBatch) {
        if (batch.source != source || batch.accountId != accountId.value || batch.collection != collection) return
        loadWritablePlaylistsForSource(batch.source, batch.accountId)
    }

    private fun loadWritablePlaylistsForSource(targetSource: MusicSource, owner: String?) {
        if (targetSource != source || !loggedIn.value || owner == null || playlistsJob?.isActive == true) return
        playlistsLoading.value = true
        playlistsJob = viewModelScope.launch {
            try {
                checkBatchOwner(owner)
                if (targetSource == MusicSource.NETEASE) {
                    val playlists = neteaseAccountRepository.loadPlaylists().filter(RemotePlaylist::owned)
                    checkBatchOwner(owner)
                    writableNeteasePlaylists.value = playlists
                } else {
                    val playlists = platformAccountRepository.loadPlaylists(targetSource)
                        .filter { it.source == source && it.writable }
                    checkBatchOwner(owner)
                    writablePlatformPlaylists.value = playlists
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BatchAccountChanged) {
                notice.value = "账号已变化，请重新打开歌单列表"
            } catch (error: Exception) {
                notice.value = error.message ?: "${targetSource.displayName}歌单加载失败"
            } finally {
                playlistsLoading.value = false
            }
        }
    }

    fun addToNeteasePlaylist(target: RemotePlaylist, song: Song) {
        if (!target.owned || writableNeteasePlaylists.value.none { it.id == target.id && it.owned }) return
        launchSingle(song) { owner ->
            checkBatchOwner(owner)
            check(if (target.favorite) neteaseAccountRepository.setSongLikedConfirmed(song.id, true, song, expectedOwner = owner)
            else neteaseAccountRepository.addSongToPlaylistConfirmed(target.id, song.id, song, expectedOwner = owner))
            checkBatchOwner(owner)
            notice.value = "已收藏到《${target.name}》"
            AppNoticeCenter.post("已加入《${target.name}》")
        }
    }

    fun addToPlatformPlaylist(target: PlatformPlaylist, song: Song) {
        if (!validPlatformTarget(target)) return
        launchSingle(song) { owner ->
            platformAccountRepository.addToPlaylist(target, song, expectedOwner = owner)
            checkBatchOwner(owner)
            notice.value = "已收藏到《${target.name}》"
            AppNoticeCenter.post("已加入《${target.name}》")
        }
    }

    private fun launchSingle(song: Song, playback: Boolean = false, operation: suspend (String) -> Unit) {
        if (song.source != source || !loggedIn.value || batchBusy.value || resolvingKey.value != null) return
        val owner = accountId.value ?: return
        // Reserve synchronously so a second click cannot race the coroutine's first frame.
        resolvingKey.value = song.stableKey
        if (playback) playbackRequestKey.value = song.stableKey
        singleActionJob = viewModelScope.launch {
            try {
                checkBatchOwner(owner)
                operation(owner)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BatchAccountChanged) {
                notice.value = "账号已变化，歌曲操作已停止"
                AppNoticeCenter.post("账号已变化，歌曲操作已停止", failure = true)
            } catch (error: Exception) {
                notice.value = error.message ?: "歌曲操作未完成，请刷新后检查"
                AppNoticeCenter.post("歌曲操作未完成，请重试", failure = true)
            } finally {
                resolvingKey.value = null
                if (playback) playbackRequestKey.value = null
            }
        }
    }

    internal fun captureBatch(selected: List<Song>): DailyRecommendationBatch? {
        if (!supportsBatchActions || batchBusy.value || resolvingKey.value != null ||
            favoritePendingKeys.value.isNotEmpty() || !loggedIn.value) return null
        val owner = accountId.value ?: return null
        val keys = songs.value.mapTo(HashSet(), Song::stableKey)
        val targets = selected.filter { it.source == source && it.stableKey in keys }
            .distinctBy(Song::stableKey)
        return targets.takeIf { it.isNotEmpty() }?.let { DailyRecommendationBatch(it.toList(), source, owner, collection) }
    }

    private class BatchAccountChanged : IllegalStateException()

    private suspend fun checkBatchOwner(expected: String) {
        currentCoroutineContext().ensureActive()
        if (accountId.value != expected || !loggedIn.value) throw BatchAccountChanged()
        val actualOwner = when (source) {
            MusicSource.NETEASE -> neteaseAccountRepository.session.first()?.profile?.userId?.toString()
            MusicSource.QQ, MusicSource.KUGOU -> platformAccountRepository.session(source).first()
                ?.takeIf { it.loggedIn }?.userId
            else -> null
        }
        if (actualOwner != expected) throw BatchAccountChanged()
    }

    private fun canStartBatch(batch: DailyRecommendationBatch): Boolean = supportsBatchActions && loggedIn.value &&
        batch.source == source && batch.accountId == accountId.value && batch.collection == collection &&
        !batchBusy.value && resolvingKey.value == null && favoritePendingKeys.value.isEmpty() &&
        batch.songs.isNotEmpty() && batch.songs.all { it.source == source }

    internal fun playNextBatch(batch: DailyRecommendationBatch, onCompleted: () -> Unit) {
        if (!canStartBatch(batch)) return
        batchBusy.value = true
        batchJob = viewModelScope.launch {
            val ready = mutableListOf<Song>()
            var queueCommitStarted = false
            try {
                for (song in batch.songs) {
                    checkBatchOwner(batch.accountId)
                    try {
                        val resolution = resolvePlayback(song, batch.accountId)
                        checkBatchOwner(batch.accountId)
                        resolution.song?.let(ready::add)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (changed: BatchAccountChanged) {
                        throw changed
                    } catch (_: Exception) { /* Other real songs can still resolve. */ }
                }
                checkBatchOwner(batch.accountId)
                if (ready.isEmpty()) {
                    notice.value = "所选歌曲暂时无法播放，未加入下一首"
                    return@launch
                }
                // One ordered commit: cancellation during resolution leaves the queue untouched.
                queueCommitStarted = true
                playerController.playNextBatch(ready.toList())
                notice.value = if (ready.size == batch.songs.size) "已将 ${ready.size} 首歌曲按原顺序设为下一首"
                    else "已按原顺序加入下一首 ${ready.size}/${batch.songs.size} 首，其余歌曲暂时无法播放"
                if (ready.size == batch.songs.size) onCompleted()
            } catch (cancelled: CancellationException) {
                notice.value = if (queueCommitStarted) "批量加入下一首已中断，请查看当前队列"
                    else "批量加入下一首已取消，未修改队列"
                throw cancelled
            } catch (_: BatchAccountChanged) {
                notice.value = "账号已变化，批量操作已取消，未修改队列"
            } catch (_: Exception) {
                notice.value = "批量加入下一首未完成，请查看当前队列"
            } finally {
                batchBusy.value = false
            }
        }
    }

    internal fun addBatchToPlaylist(target: RemotePlaylist, batch: DailyRecommendationBatch, onCompleted: () -> Unit) {
        if (source != MusicSource.NETEASE || !canStartBatch(batch)) return
        if (!target.owned || writableNeteasePlaylists.value.none { it.id == target.id && it.owned && it.favorite == target.favorite }) {
            notice.value = "请选择当前账号可编辑的网易云歌单"
            return
        }
        collectBatch(batch, target.name, onCompleted) { song ->
            if (target.favorite) neteaseAccountRepository.setSongLiked(song.id, true, song, expectedOwner = batch.accountId)
            else neteaseAccountRepository.addSongToPlaylist(target.id, song.id, song, expectedOwner = batch.accountId)
        }
    }

    private fun validPlatformTarget(target: PlatformPlaylist): Boolean =
        source != MusicSource.NETEASE && target.source == source && target.writable &&
            writablePlatformPlaylists.value.any {
                it.source == source && it.id == target.id && it.writable && it.favorite == target.favorite
            }

    internal fun addBatchToPlaylist(target: PlatformPlaylist, batch: DailyRecommendationBatch, onCompleted: () -> Unit) {
        if (!canStartBatch(batch)) return
        if (!validPlatformTarget(target)) {
            notice.value = "请选择当前账号可编辑的${source.displayName}歌单"
            return
        }
        collectBatch(batch, target.name, onCompleted) { song ->
            platformAccountRepository.addToPlaylist(target, song, expectedOwner = batch.accountId)
        }
    }

    private fun collectBatch(batch: DailyRecommendationBatch, targetName: String, onCompleted: () -> Unit,
        addSong: suspend (Song) -> Unit) {
        if (!canStartBatch(batch)) return
        batchBusy.value = true
        batchJob = viewModelScope.launch {
            var completed = 0
            var failed = 0
            var attempted = 0
            var accountChanged = false
            try {
                for (song in batch.songs) {
                    try {
                        checkBatchOwner(batch.accountId)
                        attempted++
                        addSong(song)
                        checkBatchOwner(batch.accountId)
                        completed++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: BatchAccountChanged) {
                        accountChanged = true
                        break
                    } catch (_: Exception) {
                        failed++
                    }
                }
                if (!accountChanged) try { checkBatchOwner(batch.accountId) }
                    catch (_: BatchAccountChanged) { accountChanged = true }
                notice.value = when {
                    accountChanged -> "账号已变化，批量操作已停止；此前确认完成 $completed 首"
                    failed == 0 -> "已将 $completed 首歌曲收藏到《$targetName》"
                    completed == 0 -> "$failed 首歌曲的收藏未能确认完成，请刷新歌单后检查"
                    else -> "已确认收藏 $completed 首，另有 $failed 首未能确认，请刷新歌单后检查"
                }
                if (completed == batch.songs.size && !accountChanged) onCompleted()
            } catch (cancelled: CancellationException) {
                notice.value = "批量收藏已取消；此前确认完成 $completed/${batch.songs.size} 首" +
                    if (attempted > completed) "，其余请刷新歌单后核对" else ""
                throw cancelled
            } catch (_: Exception) {
                notice.value = "批量收藏未完成；此前确认完成 $completed/${batch.songs.size} 首，请刷新歌单后检查"
            } finally {
                batchBusy.value = false
            }
        }
    }

    internal fun cancelBatch() { batchJob?.cancel() }

    fun clearNotice() { notice.value = null }

    private fun clearSongs() {
        songs.value = emptyList()
        playbackAvailability.clear()
    }
}

@Composable
fun DailyRecommendationScreen(
    onOpenMine: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: DailyRecommendationViewModel = hiltViewModel(),
) {
    val motion = LocalSongMotion.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val loggedIn by viewModel.loggedIn.collectAsStateWithLifecycle()
    val songs by viewModel.songs.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val resolvingKey by viewModel.resolvingKey.collectAsStateWithLifecycle()
    val playbackRequestKey by viewModel.playbackRequestKey.collectAsStateWithLifecycle()
    val favoritePendingKeys by viewModel.favoritePendingKeys.collectAsStateWithLifecycle()
    val neteaseLikedSongIds by viewModel.neteaseLikedSongIds.collectAsStateWithLifecycle()
    val platformLikedKeys by viewModel.platformLikedKeys.collectAsStateWithLifecycle()
    val writableNeteasePlaylists by viewModel.writableNeteasePlaylists.collectAsStateWithLifecycle()
    val writablePlatformPlaylists by viewModel.writablePlatformPlaylists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val batchBusy by viewModel.batchBusy.collectAsStateWithLifecycle()
    val accountId by viewModel.accountId.collectAsStateWithLifecycle()
    val batchAvailable = viewModel.supportsBatchActions
    val coverShelfEnabled = viewModel.source == MusicSource.NETEASE &&
        viewModel.collection == NeteaseRecommendationCollection.DAILY
    val shelfPosition = rememberSaveable(accountId) { mutableFloatStateOf(0f) }
    var openedCdSongKey by rememberSaveable(accountId) { mutableStateOf<String?>(null) }
    var inspectedCdSongKey by rememberSaveable(accountId) { mutableStateOf<String?>(null) }
    var showSongList by rememberSaveable(accountId) { mutableStateOf(false) }
    var cdMoreExpanded by remember(accountId) { mutableStateOf(false) }
    val shelfAvailable = coverShelfEnabled && loggedIn && !accountId.isNullOrBlank() && songs.isNotEmpty()
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var addTarget by remember { mutableStateOf<Song?>(null) }
    var addOwner by remember { mutableStateOf<String?>(null) }
    val addToPlaylist: (Song) -> Unit = { song ->
        addTarget = song
        addOwner = accountId
        viewModel.loadWritablePlaylists(song)
    }
    var batchAddTarget by remember { mutableStateOf<DailyRecommendationBatch?>(null) }
    val selection = rememberPlaylistBatchSelection(songs,
        resetKey = "${viewModel.source}:${viewModel.collection}:$accountId")
    val refreshAvailable = loggedIn && !batchBusy && !selection.active && !cdMoreExpanded &&
        addTarget == null && batchAddTarget == null
    val activeAccount = accountId
    if (viewModel.source == MusicSource.NETEASE && activeAccount != null && refreshAvailable) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        // NavHost resumes only the owning route. Retained surfaces remain idle.
        LaunchedEffect(viewModel, lifecycle, activeAccount) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Let the card-to-page expansion animation settle before background revalidation.
                delay(380L)
                viewModel.checkNeteaseRecommendations(activeAccount)
                while (viewModel.collection == NeteaseRecommendationCollection.DAILY && isActive) {
                    delay(NeteaseRecommendationRefresh.millisUntilNextDailyWindow())
                    viewModel.checkNeteaseRecommendations(activeAccount)
                }
            }
        }
    }
    val visibleSongs = remember(songs) { songs.mapIndexed { index, song -> index to song } }
    val playAll = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        viewModel.playAll(onOpenPlayer)
    }
    val leaveSelection = {
        // Read no last-composed busy flag: a just-started job must also accept this Back.
        viewModel.cancelBatch()
        selection.finish()
    }
    BackHandler(enabled = batchAvailable && selection.active, onBack = leaveSelection)
    BackHandler(enabled = shelfAvailable && showSongList && !selection.active) { showSongList = false }
    LaunchedEffect(showSongList) {
        focusManager.clearFocus()
        cdMoreExpanded = false
    }
    LaunchedEffect(songs) { shelfPosition.floatValue = clampDailyCoverShelfPosition(shelfPosition.floatValue, songs.size) }
    val canWarmPlaybackTransport = viewModel.source == MusicSource.NETEASE && loggedIn && songs.isNotEmpty()
    LaunchedEffect(viewModel, accountId, canWarmPlaybackTransport) {
        if (canWarmPlaybackTransport && !accountId.isNullOrBlank()) {
            delay(460L)
            viewModel.warmPlaybackTransport()
        }
    }
    LaunchedEffect(accountId) {
        addTarget = null
        addOwner = null
        batchAddTarget = null
    }

    val pageContent: @Composable (Boolean, Boolean, () -> Float) -> Unit = { displayShelf, ownsInput, swipeProgress ->
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (displayShelf) DailyShelfHeader(
                    refreshEnabled = !loading && !batchBusy,
                    onRefresh = viewModel::refresh,
                ) else DailyRecommendationHeader(
                    source = viewModel.source,
                    collection = viewModel.collection,
                    refreshEnabled = loggedIn && !loading && !batchBusy,
                    onRefresh = viewModel::refresh,
                    onReturnToShelf = if (shelfAvailable && !selection.active) ({ showSongList = false }) else null,
                )
    
                if (!displayShelf) Box(Modifier.fillMaxWidth().playlistWallHeaderCollapseSpace(LocalPlaylistHeaderCollapse.current))
                val dailyDownloadRequest = LocalSongDownloadRequest.current
                if (batchAvailable && loggedIn && !displayShelf) PlaylistBatchBar(
                    selection = selection,
                    visibleSongs = visibleSongs,
                    countLabel = "${songs.size} 首",
                    canPlay = songs.isNotEmpty() && resolvingKey == null && !batchBusy,
                    onPlayAll = playAll,
                    busy = batchBusy || resolvingKey != null || favoritePendingKeys.isNotEmpty(),
                    canRemove = false,
                    onPlayNext = {
                        viewModel.captureBatch(selection.selectedSongs(songs))?.let {
                            viewModel.playNextBatch(it, selection::finish)
                        }
                    },
                    onCollect = {
                        viewModel.captureBatch(selection.selectedSongs(songs))?.let {
                            batchAddTarget = it
                            viewModel.loadWritableBatchPlaylists(it)
                        }
                    },
                    onDownload = if (viewModel.source == MusicSource.NETEASE && dailyDownloadRequest != null) {
                        {
                            val picked = selection.selectedSongs(songs)
                            if (picked.isNotEmpty()) {
                                dailyDownloadRequest(picked)
                                selection.finish()
                            }
                        }
                    } else null,
                )
    
                when {
                    !loggedIn -> LoginRequired(viewModel.source, onOpenMine)
                    loading && !refreshing && songs.isEmpty() -> {
                        if (coverShelfEnabled) {
                            val status = "正在准备每日推荐"
                            Box(Modifier.fillMaxSize().semantics { stateDescription = status },
                                contentAlignment = Alignment.Center) {
                                DailyCdPreparationLabel(status)
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        }
                    }
                    displayShelf -> DailyCoverShelf(
                        songs = songs,
                        rendererOwnerKey = "${viewModel.source.name}:${viewModel.collection.name}:${accountId.orEmpty()}",
                        positionState = shelfPosition,
                        openedSongKey = openedCdSongKey,
                        inspectedSongKey = inspectedCdSongKey,
                        onInspect = { inspectedCdSongKey = it },
                        busy = batchBusy || (resolvingKey != null && playbackRequestKey == null),
                        playBusy = playbackRequestKey != null,
                        favoritePendingKeys = favoritePendingKeys,
                        canStartPlayback = { viewModel.resolvingKey.value == null && !viewModel.batchBusy.value },
                        likedSongIds = neteaseLikedSongIds,
                        onPlay = { index ->
                            val requestedSong = songs.getOrNull(index)
                            if (requestedSong != null) {
                                inspectedCdSongKey = requestedSong.stableKey
                                viewModel.playFromCd(index) {
                                    openedCdSongKey = requestedSong.stableKey
                                }
                            }
                        },
                        onToggleFavorite = viewModel::toggleFavorite,
                        onShowList = { showSongList = true },
                        onPlayNext = viewModel::playNext,
                        onAddToPlaylist = addToPlaylist,
                        moreExpanded = cdMoreExpanded,
                        onMoreExpandedChange = { cdMoreExpanded = it },
                        modifier = Modifier.weight(1f),
                        swipeProgress = swipeProgress,
                    )
                    else -> Box(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
                        RecommendationSongList(
                            songs = songs,
                            playerListScope = if (viewModel.source == MusicSource.NETEASE)
                                "recommendation:${viewModel.source.name}:${viewModel.collection.name}"
                                else "recommendation:${viewModel.source.name}",
                            title = if (batchAvailable) null else "今日歌曲",
                            palette = palette,
                            resolvingKey = resolvingKey,
                            canStartPlayback = { viewModel.resolvingKey.value == null && !viewModel.batchBusy.value },
                            neteaseLikedSongIds = neteaseLikedSongIds,
                            platformLikedKeys = platformLikedKeys,
                            refreshing = refreshing,
                            refreshEnabled = ownsInput && (refreshing || refreshAvailable && !loading),
                            onReload = viewModel::refresh,
                            onPlay = { index -> viewModel.play(index, onOpenPlayer) },
                            onPlayNext = viewModel::playNext,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onAddToPlaylist = addToPlaylist,
                            selection = selection.takeIf { batchAvailable },
                            batchBusy = batchBusy,
                        )
                    }
                }
            }
        }
    
        if (ownsInput) {
            batchAddTarget?.let { batch ->
                if (batch.source == MusicSource.NETEASE) {
                    NeteaseAddToPlaylistDialog(
                        playlists = writableNeteasePlaylists,
                        loading = playlistsLoading,
                        onRefresh = { viewModel.loadWritableBatchPlaylists(batch) },
                        onAddTo = { id ->
                            writableNeteasePlaylists.firstOrNull { it.id == id }?.let {
                                viewModel.addBatchToPlaylist(it, batch, selection::finish)
                            }
                            batchAddTarget = null
                        },
                        onDismiss = { batchAddTarget = null },
                        song = null,
                        glassColor = playbackGlassColor,
                    )
                } else {
                    PlatformAddToPlaylistDialog(
                        source = batch.source,
                        playlists = writablePlatformPlaylists,
                        loading = playlistsLoading,
                        onRefresh = { viewModel.loadWritableBatchPlaylists(batch) },
                        onAddTo = {
                            viewModel.addBatchToPlaylist(it, batch, selection::finish)
                            batchAddTarget = null
                        },
                        onDismiss = { batchAddTarget = null },
                        song = null,
                        glassColor = playbackGlassColor,
                    )
                }
            }
    
            addTarget?.let { target ->
                if (target.source == MusicSource.NETEASE) {
                    NeteaseAddToPlaylistDialog(
                        playlists = writableNeteasePlaylists,
                        loading = playlistsLoading,
                        onRefresh = { viewModel.loadWritablePlaylists(target) },
                        onAddTo = { id ->
                            writableNeteasePlaylists.firstOrNull { it.id == id }
                                ?.let { if (addOwner == viewModel.accountId.value) viewModel.addToNeteasePlaylist(it, target) }
                            addTarget = null
                        },
                        onDismiss = { addTarget = null },
                        song = target,
                        glassColor = playbackGlassColor,
                    )
                } else {
                    PlatformAddToPlaylistDialog(
                        source = target.source,
                        playlists = writablePlatformPlaylists,
                        loading = playlistsLoading,
                        onAddTo = {
                            if (addOwner == viewModel.accountId.value) viewModel.addToPlatformPlaylist(it, target)
                            addTarget = null
                        },
                        onRefresh = { viewModel.loadWritablePlaylists(target) },
                        onDismiss = { addTarget = null },
                        song = target,
                        glassColor = playbackGlassColor,
                    )
                }
            }
        }
    }
    val pageScene: @Composable (Boolean, Boolean, () -> Float) -> Unit = { displayShelf, ownsInput, swipeProgress ->
        if (displayShelf && shelfAvailable) DailyCoverShelfScene(
            song = songs[clampDailyCoverShelfPosition(shelfPosition.floatValue, songs.size).roundToInt().coerceIn(songs.indices)],
            fallbackColor = playbackGlassColor,
        ) {
            SongCollectionPagePullRefresh(
                refresh = SongCollectionRefresh(refreshing && ownsInput,
                    ownsInput && (refreshing || refreshAvailable && !loading), viewModel::refresh),
                needsVerticalGestureSource = true,
            ) { pageContent(true, ownsInput, swipeProgress) }
        }
        else PlaylistDetailScene(
            songs = songs,
            palette = palette,
            selectionActive = batchAvailable && selection.active,
            artworkDataReady = !loading || refreshing,
            hasHeroContent = false,
            navigationHeight = RecommendationHeaderHeight,
            refresh = SongCollectionRefresh(refreshing && ownsInput,
                ownsInput && (refreshing || refreshAvailable && !loading), viewModel::refresh),
        ) {
            val wall = LocalGlassBackgroundBackdrop.current
            // Every platform and its floating pickers share this real wall outside its producer.
            CompositionLocalProvider(LocalCoverBackdrop provides wall, LocalPopupCoverBackdrop provides wall) {
                pageContent(false, ownsInput, swipeProgress)
            }
        }
    }
    if (shelfAvailable) key(viewModel.source, viewModel.collection, accountId) {
        val travel = with(density) { 16.dp.roundToPx() }
        AnimatedContent(
            targetState = showSongList,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                val direction = if (targetState) 1 else -1
                ((fadeIn(motion.optical(220)) + slideInVertically(motion.response(280)) {
                    if (motion.spatialMotionEnabled) direction * travel else 0
                }) togetherWith (fadeOut(motion.optical(160)) + slideOutVertically(motion.response(280)) {
                    if (motion.spatialMotionEnabled) -direction * travel / 2 else 0
                })).using(null)
            },
            label = "dailyRecommendationView",
        ) { displayedList ->
            val ownsInput = displayedList == showSongList
            Box(Modifier.paintOnlyRetiringScene(!ownsInput).fillMaxSize()) {
                DailyRecommendationSwipeViewport(
                    showingList = displayedList,
                    enabled = ownsInput && !selection.active && !batchBusy && !cdMoreExpanded &&
                        addTarget == null && batchAddTarget == null,
                    onSwitch = { showSongList = !displayedList },
                ) { swipeProgress ->
                    pageScene(!displayedList, ownsInput, swipeProgress)
                }
            }
        }
    } else pageScene(false, true) { 0f }
}

@Composable
private fun RecommendationSongList(
    songs: List<Song>,
    playerListScope: String,
    title: String?,
    palette: ListeningCardPalette,
    resolvingKey: String?,
    canStartPlayback: () -> Boolean,
    neteaseLikedSongIds: Set<Long>,
    platformLikedKeys: Set<String>,
    refreshing: Boolean,
    refreshEnabled: Boolean,
    onReload: () -> Unit,
    onPlay: (Int) -> Unit,
    onPlayNext: (Song) -> Unit,
    onToggleFavorite: (Song) -> Unit,
    onAddToPlaylist: (Song) -> Unit,
    joinedContainer: Boolean = false,
    selection: PlaylistBatchSelection? = null,
    batchBusy: Boolean = false,
) {
    val rowKeys = remember(songs) { songCollectionRowKeys(songs) }
    val content: @Composable () -> Unit = {
        PlaylistGlassLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 132.dp),
        ) {
            if (songs.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 56.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Filled.CloudOff, contentDescription = null)
                        Spacer(Modifier.height(8.dp))
                        Text("这份推荐暂时不可用")
                        Button(onClick = onReload, enabled = refreshEnabled && !refreshing,
                            modifier = Modifier.padding(top = 12.dp)) {
                            Text("重新加载")
                        }
                    }
                }
            } else {
                if (title != null) item {
                    Text(
                        "$title · ${songs.size} 首",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = RecommendationHorizontalPadding, vertical = 16.dp),
                    )
                    HorizontalDivider(
                        Modifier.padding(horizontal = RecommendationHorizontalPadding),
                        color = Color.White.copy(alpha = .18f),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                itemsIndexed(songs, key = { index, _ -> rowKeys[index] }, contentType = { _, _ -> "daily_song" }) { index, song ->
                    val isFavorite = if (song.source == MusicSource.NETEASE) {
                        song.id in neteaseLikedSongIds
                    } else {
                        song.stableKey in platformLikedKeys
                    }
                    val row: @Composable () -> Unit = { AccountPlaylistSongRow(
                        song = song,
                        isFavorite = isFavorite,
                        busy = resolvingKey == song.stableKey || batchBusy,
                        selectionMode = selection?.active == true,
                        onLongPress = if (selection != null) {
                            {
                                if (!batchBusy && resolvingKey == null) {
                                    selection.startWith(index, song)
                                }
                            }
                        } else null,
                        canStartPlayback = canStartPlayback,
                        canRemoveFromCurrent = false,
                        onPlay = { onPlay(index) },
                        onPlayNext = { onPlayNext(song) },
                        onToggleFavorite = { onToggleFavorite(song) },
                        onAddToPlaylist = { onAddToPlaylist(song) },
                        onRemoveFromCurrent = {},
                    ) }
                    if (selection != null) PlaylistSelectableSongRow(selection, index, song,
                        enabled = !batchBusy && resolvingKey == null, content = row)
                    else row()
                    if (index < songs.lastIndex) {
                        PlaylistSongDivider(
                            palette = palette,
                            contentStartPadding = 80.dp,
                        )
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalSongPlayerListScope provides playerListScope) {
        if (joinedContainer) {
            content()
        } else {
            PlaylistGlassListCard(
                palette = palette,
                followSongListEnd = true,
                modifier = Modifier.fillMaxSize().padding(horizontal = PageCardMetrics.HorizontalPadding),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun LoginRequired(source: MusicSource, onOpenMine: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.CloudOff, contentDescription = null)
            Spacer(Modifier.height(10.dp))
            Text("登录${source.displayName}后获取专属推荐", fontWeight = FontWeight.SemiBold)
            Button(onClick = onOpenMine, modifier = Modifier.padding(top = 14.dp)) { Text("前往我的账号") }
        }
    }
}
