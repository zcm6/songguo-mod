package com.songguomusic.app.ui

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.AccountWriteTarget
import com.songguomusic.app.data.model.accountWriteTarget
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.systemSongIsFavorite
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.util.loadArtworkStageTint
import com.songguomusic.app.util.LastArtworkTint
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

internal data class QueueSongFavorite(val owner: String?, val credentialGeneration: String?, val liked: Boolean?)

internal data class QueueFavoriteFrame(private val rows: Map<String, QueueSongFavorite>) {
    val known: Map<String, Boolean> = buildMap {
        for ((key, row) in rows) row.liked?.let { put(key, it) }
    }
    operator fun get(song: Song): QueueSongFavorite? = rows[song.platformRowKey()]

    companion object { val Empty = QueueFavoriteFrame(emptyMap()) }
}

private val favoriteSessionSources = listOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)

internal fun queueFavoriteStates(
    songs: Flow<List<Song>>, localIds: Flow<Set<Long>>, netease: NeteaseAccountRepository, platform: PlatformAccountRepository,
    includePending: Boolean = true,
): Flow<QueueFavoriteFrame> {
    val sessions = combine(favoriteSessionSources.map { source ->
        platform.session(source).map { source to it?.takeIf(PlatformSession::loggedIn) }
    }) { it.toMap() }
    val neteaseOwner = combine(netease.session.map { it?.profile?.userId?.toString() }.distinctUntilChanged(),
        netease.favoriteRevision) { owner, _ -> owner }
    val platformStates = combine(platform.favoriteSnapshots, platform.likedKeys, platform.pluginFavoriteRevision) {
        snapshots, legacyKeys, _ -> snapshots to legacyKeys
    }
    return combine(songs, localIds, sessions, neteaseOwner, platformStates) { queue, local, accounts, owner, (snapshots, legacyKeys) ->
        QueueFavoriteFrame(queue.associate { song ->
            val state = when (song.source) {
                MusicSource.LOCAL -> QueueSongFavorite(null, null, song.id in local)
                MusicSource.NETEASE -> {
                    val id = song.neteaseServiceId()
                    QueueSongFavorite(owner, null, if (owner != null && id != null) netease.cachedLiked(id, owner) else null)
                }
                MusicSource.PLUGIN -> {
                    val pluginOwner = platform.pluginSongAccountOwner(song)
                    val liked = pluginOwner?.let { platform.cachedLiked(song) }
                    QueueSongFavorite(pluginOwner, null, liked.takeIf { platform.pluginSongAccountOwner(song) == pluginOwner })
                }
                MusicSource.SPOTIFY -> QueueSongFavorite(null, null, systemSongIsFavorite(song, local, emptySet(), legacyKeys))
                MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> {
                    val account = accounts[song.source]
                    val user = account?.userId?.takeIf(String::isNotBlank)
                    QueueSongFavorite(user, account?.credentialGeneration?.takeIf(String::isNotBlank), snapshots[song.source]?.lookup(song, user, includePending))
                }
            }
            song.platformRowKey() to state
        })
    }.distinctUntilChanged().flowOn(Dispatchers.Default)
}

internal suspend fun toggleDisplayedFavorite(
    song: Song, displayed: QueueSongFavorite, playlist: PlaylistRepository, netease: NeteaseAccountRepository,
    platform: PlatformAccountRepository,
): String {
    val sourceName = song.favoriteSourceName()
    return when (song.source.accountWriteTarget) {
        AccountWriteTarget.LOCAL_DATABASE -> {
            playlist.toggleFavorite(song.id)
            "本地红心已更新"
        }
        AccountWriteTarget.NETEASE_ACCOUNT -> {
            val id = checkNotNull(song.neteaseServiceId()) { "缺少有效的网易云歌曲 ID" }
            val owner = checkNotNull(displayed.owner) { "请先登录$sourceName" }
            check(netease.session.first()?.profile?.userId?.toString() == owner) { "网易云账号已切换，请重试" }
            netease.restoreLikedSongs()
            val liked = netease.cachedLiked(id, owner) ?: run {
                netease.refreshLikedSongs()
                checkNotNull(netease.cachedLiked(id, owner)) { "未能读取网易云红心状态" }
            }
            check(netease.setSongLikedConfirmed(id, !liked, song, expectedOwner = owner))
            favoriteResult(sourceName, !liked)
        }
        AccountWriteTarget.SOURCE_ACCOUNT -> {
            when (song.source) {
                MusicSource.PLUGIN -> check(displayed.owner != null && displayed.owner == platform.pluginSongAccountOwner(song)) {
                    "插件或账号已变化，请重新读取"
                }
                MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN -> check(!displayed.owner.isNullOrBlank()) { "请先登录$sourceName" }
                MusicSource.QISHUI -> check(displayed.owner != null || displayed.credentialGeneration != null) { "请先登录$sourceName" }
                else -> Unit
            }
            val updated = platform.toggleFavoriteFromUi(song, displayed.owner, displayed.credentialGeneration, displayed.liked)
            favoriteResult(sourceName, updated)
        }
    }
}

/** AppRoot 层使用的播放状态载体（MiniPlayer 等） */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val controller: PlayerController,
    private val playlistRepository: PlaylistRepository,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val musicPlugins: MusicPluginRepository,
    private val lyricsRepository: LyricsRepository,
    settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val song = controller.currentSong
    val sessionMetadataReady = controller.sessionMetadataReady
    val isPlaying = controller.isPlaying
    internal val miniPlayPauseShowsPause = controller.miniPlayPauseShowsPause
    val positionMs = controller.positionMs
    val durationMs = controller.durationMs
    val queue = controller.queue
    internal val currentQueuePosition = controller.currentQueuePosition
    internal val playbackPrefetchNeighbors = controller.playbackPrefetchNeighbors
    internal val neighborPrefetchCount = settingsRepository.neighborPrefetchCount
    internal suspend fun prefetchNeighborAudio(song: Song): Boolean = controller.prefetchNeighborAudio(song)
    internal suspend fun prefetchNeighborLyrics(song: Song) {
        try {
            lyricsRepository.loadLyrics(
                song,
                includeWordTimings = true,
                preferNativeWordLines = true,
                recordReadFailure = false,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Best-effort warming must leave the current song and the other lanes alone.
        }
    }
    val playbackQualityPreferences = controller.playbackQualityPreferences
    val qualitySwitching = controller.qualitySwitching

    private val favoriteAccounts = favoriteSessionSources.associateWith { source ->
        platformAccountRepository.session(source).map { it?.takeIf(PlatformSession::loggedIn) }
            .distinctUntilChanged { old, new -> old?.userId == new?.userId && old?.credentialGeneration == new?.credentialGeneration }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    }

    private val visibleFavoriteSongs = combine(controller.queue, controller.currentSong) { queue, current ->
        if (current == null || current in queue) queue else queue + current
    }.distinctUntilChanged()
    internal val favoriteFrame = queueFavoriteStates(
        visibleFavoriteSongs, playlistRepository.favoriteIdsForUi, neteaseAccountRepository, platformAccountRepository,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), QueueFavoriteFrame.Empty)

    private suspend fun restorePlatformFavorite(source: MusicSource) {
        try {
            platformAccountRepository.restoreLiked(source)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
        }
    }

    init {
        viewModelScope.launch {
            neteaseAccountRepository.session.map { it?.profile?.userId }.distinctUntilChanged().collectLatest { account ->
                neteaseAccountRepository.restoreLikedSongs()
                if (account != null) runCatching { neteaseAccountRepository.refreshLikedSongs() }
            }
        }
        favoriteSessionSources.forEach { source ->
            viewModelScope.launch {
                favoriteAccounts.getValue(source).collectLatest { restorePlatformFavorite(source) }
            }
        }
        viewModelScope.launch {
            controller.currentSong.distinctUntilChanged { previous, next -> previous?.platformRowKey() == next?.platformRowKey() }
                .flatMapLatest { current ->
                    val accounts = favoriteAccounts[current?.source]
                    if (accounts != null) accounts.map { if (it != null) current else null }
                    else if (current?.source == MusicSource.PLUGIN) musicPlugins.accountChanges
                        .filter { it == current.pluginId }.map { current }.onStart { emit(current) }
                    else flowOf(current)
                }
                .collectLatest { current ->
                if (current != null && current.source.accountWriteTarget == AccountWriteTarget.SOURCE_ACCOUNT) {
                    restorePlatformFavorite(current.source)
                    // Fast skipping should not launch a cloud-favourite lookup for every transient
                    // queue item. Cached hearts are already visible while verification waits.
                    delay(700)
                    runCatching { platformAccountRepository.refreshLiked(current) }
                }
            }
        }
    }

    /** 当前歌曲封面主色系（播放条取色用） */
    private val lastArtworkTint = LastArtworkTint(context)
    val paletteColors: StateFlow<List<Color>> = controller.currentSong
        .map { it?.albumArtUri }
        .distinctUntilChanged()
        .mapLatest { artwork -> if (artwork == null) emptyList() else loadPalette(artwork) }
        // Missing metadata / a failed request must not flash the fallback hue between tracks.
        .filter { it.isNotEmpty() }
        .onEach { colors -> withContext(Dispatchers.IO) { lastArtworkTint.save(colors.first().toArgb()) } }
        .onStart {
            withContext(Dispatchers.IO) { lastArtworkTint.read() }?.let { emit(listOf(Color(it))) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    fun togglePlay() = controller.togglePlay()
    internal fun toggleMiniPlayback() = controller.toggleMiniPlayback()
    fun next() = controller.next()
    fun previous() = controller.previous()
    fun playAt(index: Int) = controller.playAt(index)
    fun removeAt(index: Int) = controller.removeAt(index)
    fun moveAt(fromIndex: Int, toIndex: Int) = controller.moveItem(fromIndex, toIndex)

    fun changePlaybackQuality(source: MusicSource, quality: PlaybackQuality) {
        viewModelScope.launch {
            controller.changePlaybackQuality(source, quality)
        }
    }

    fun togglePlayAt(index: Int) = controller.togglePlayAt(index)

    internal fun toggleFavorite(song: Song, displayed: QueueSongFavorite, requireCurrent: Boolean = false) {
        viewModelScope.launch {
            if (!controller.sessionMetadataReady.value) controller.sessionMetadataReady.first { it }
            if (requireCurrent && controller.currentSong.value != song) return@launch
            runCatching { toggleDisplayedFavorite(song, displayed, playlistRepository, neteaseAccountRepository, platformAccountRepository) }
                .onSuccess { AppNoticeCenter.post(it) }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    AppNoticeCenter.postFailure("${song.favoriteSourceName()}收藏操作未完成", error)
                }
        }
    }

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

}

internal fun Song.favoriteSourceName(): String =
    if (source == MusicSource.PLUGIN) platformData["pluginName"] ?: pluginId ?: source.displayName
    else source.displayName

internal fun favoriteResult(sourceName: String, liked: Boolean): String =
    if (liked) "已添加到${sourceName}红心" else "已从${sourceName}红心移除"
