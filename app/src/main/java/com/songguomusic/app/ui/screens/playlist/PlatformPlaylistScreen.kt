package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.ui.motion.contentArrival
import com.songguomusic.app.ui.motion.LocalSongPlayerOrigins

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import com.songguomusic.app.ui.theme.SongOutlinedTextField as OutlinedTextField
import com.songguomusic.app.ui.theme.SongText as Text

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.hasPlatformFavoriteKey
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.supportsSongDownload
import com.songguomusic.app.data.remote.catalog.PublicPlaylistCatalog
import com.songguomusic.app.data.remote.BODIAN_PLAYLIST_DESC_KEY
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.belongsToQishuiLibrary
import com.songguomusic.app.data.remote.parseBodianPlaylistId
import com.songguomusic.app.data.remote.QISHUI_LIBRARY_ITEM_MISSING
import com.songguomusic.app.data.remote.QishuiLibraryItemMissing
import com.songguomusic.app.data.remote.credentialGenerationOrNull
import com.songguomusic.app.data.remote.qishuiNativePlaylistId
import com.songguomusic.app.data.remote.qishuiTrackListNote
import com.songguomusic.app.data.remote.validQishuiId
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.conflictsWithQishuiPlaylist
import com.songguomusic.app.player.queuePlaybackUnavailableReason
import com.songguomusic.app.player.resolvedQueueSong
import com.songguomusic.app.player.deniesQqVip
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.player.collectionPlaybackStartIndex
import com.songguomusic.app.ui.components.GlassPanelMotion
import com.songguomusic.app.ui.components.LiquidGlassConfirmDialog
import com.songguomusic.app.ui.components.LiquidGlassDialogFrame
import com.songguomusic.app.ui.components.LocalSongDownloadRequest
import com.songguomusic.app.ui.components.PlatformAddToPlaylistDialog
import com.songguomusic.app.ui.components.SoftLiquidActiveTint
import com.songguomusic.app.ui.components.glassCommittedAction
import com.songguomusic.app.ui.components.glassDismissAction
import com.songguomusic.app.ui.components.musicSourceMarkSelection
import com.songguomusic.app.update.UpdateActionButton
import com.songguomusic.app.ui.screens.home.animateListeningCardPalette
import com.songguomusic.app.ui.screens.home.deriveAmbientCollectionPalette
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Each appearance of an account gets a new object so callbacks cannot survive a switch away and back.
internal class PlaylistPageAccount(val owner: String?, val credentialGeneration: String? = null) {
    fun matches(other: PlaylistPageAccount): Boolean =
        owner == other.owner && credentialGeneration == other.credentialGeneration
}

internal fun PlaylistPageAccount.qishuiEntryProblem(openedFor: PlaylistPageAccount?): String? = when {
    credentialGeneration.isNullOrBlank() -> "请登录汽水音乐后重新打开"
    !validQishuiId(owner.orEmpty()) -> "尚未取得汽水账号资料，请返回音乐库刷新"
    openedFor == null || !matches(openedFor) -> "汽水账号已切换，请返回音乐库重新打开"
    else -> null
}

internal fun PlaylistPageAccount.qqEntryProblem(expectedOwner: String?, expectedGeneration: String?): String? = when {
    owner.isNullOrBlank() || credentialGeneration.isNullOrBlank() -> "请登录 QQ 音乐后重新打开"
    expectedOwner != null && owner != expectedOwner || expectedGeneration != null && credentialGeneration != expectedGeneration ->
        "QQ 音乐账号已切换，请返回音乐库重新打开"
    else -> null
}

internal fun PlatformPlaylist.qishuiDetailCountLabel(): String {
    val readCount = qishuiTracks?.size
    return when {
        readCount != null && readCount > 0 && qishuiTrackListNote != null ->
            if (trackCount > readCount) "已读取 $readCount / $trackCount 首" else "已读取 $readCount 首"
        trackCount >= 0 -> "$trackCount 首"
        readCount != null && qishuiTrackListNote == null -> "$readCount 首"
        else -> "曲数未提供"
    }
}

internal fun playlistPlaybackUnavailableReason(song: Song, playlistKey: String): String? {
    if (song.source == MusicSource.QISHUI && isQishuiCatalogId(song.remoteId.orEmpty())) return null
    return queuePlaybackUnavailableReason(song, song.conflictsWithQishuiPlaylist(playlistKey))
}

internal fun playlistBatchPlaybackMessage(ready: Int, total: Int, firstBlockedReason: String?): String {
    if (ready == 0 && firstBlockedReason != null) return firstBlockedReason
    val summary = when (ready) {
        0 -> "所选歌曲暂时无法播放，未修改播放队列"
        total -> "已将 $ready 首歌曲按原顺序设为下一首"
        else -> "已加入下一首 $ready/$total 首，其余歌曲暂时无法播放"
    }
    return if (firstBlockedReason == null) summary else "$summary。$firstBlockedReason"
}

private class PlaylistAddSelection(val songs: List<Song>, val batch: Boolean)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltViewModel
class PlatformPlaylistViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    savedStateHandle: SavedStateHandle,
    private val accountRepository: PlatformAccountRepository,
    private val publicCatalog: PublicPlaylistCatalog,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val playerController: PlayerController,
) : ViewModel() {
    private val source = MusicSource.valueOf(checkNotNull(savedStateHandle["source"]))
    private val playlistId: String = checkNotNull(savedStateHandle["playlistId"])
    internal val playback = PlaylistPlaybackBinding(playerController, "${source.name}:$playlistId")
    internal val publicPlaylist = savedStateHandle.get<Boolean>("fromPlaylistSearch") == true &&
        source in setOf(MusicSource.QQ, MusicSource.QISHUI, MusicSource.BODIAN)
    private val privateQishuiPlaylist = source == MusicSource.QISHUI && !publicPlaylist
    private val legacyLibrarySearch = publicPlaylist && source == MusicSource.QISHUI &&
        (savedStateHandle.get<String>("qishuiOwner") != null || savedStateHandle.get<String>("qishuiGeneration") != null)
    private val privateQqPlaylist = source == MusicSource.QQ && !publicPlaylist
    private var qqEntryOwner = savedStateHandle.get<String>("qqOwner")
    private var qqEntryGeneration = savedStateHandle.get<String>("qqGeneration")
    private val publicSummary = if (publicPlaylist) savedStateHandle.get<String>("qqTitle")?.takeIf(String::isNotBlank)?.let { title ->
        PlatformPlaylist(source, playlistId, title, trackCount = savedStateHandle.get<Int>("qqCount") ?: -1,
            artworkUrl = savedStateHandle.get<String>("qqCover").orEmpty(), writable = false, owned = false,
            creatorName = savedStateHandle.get<String>("qqCreator").orEmpty())
    } else null
    internal val unavailablePlaylistMessage = when {
        publicPlaylist -> "暂时无法读取这张公开歌单，请重试"
        source == MusicSource.QISHUI -> QISHUI_LIBRARY_ITEM_MISSING
        else -> "歌单不可用，请确认账号登录状态"
    }
    private val openedAt = savedStateHandle.get<Long>("qishuiOpenedAt") ?: System.currentTimeMillis().also {
        if (privateQishuiPlaylist) savedStateHandle["qishuiOpenedAt"] = it
    }
    private var qishuiEntryAccount: PlaylistPageAccount? = if (privateQishuiPlaylist) {
        val owner = savedStateHandle.get<String>("qishuiOwner")
        val generation = savedStateHandle.get<String>("qishuiGeneration")
        if (owner == null && generation == null) null else PlaylistPageAccount(owner, generation)
    } else null
    private var loadRequest = 0L
    private var writableRequest = 0L
    private val playlistSession = accountRepository.playlistSession(source, playlistId)
    private val pageAccounts = (if (source == MusicSource.PLUGIN) {
        accountRepository.playlistAccountOwner(source, playlistId).map { PlaylistPageAccount(it) }
    } else {
        playlistSession.map { session ->
            val active = session?.takeIf { it.loggedIn }
            PlaylistPageAccount(active?.userId, active?.credentialGenerationOrNull?.takeIf { source == MusicSource.QQ || source == MusicSource.QISHUI })
        }
    }).distinctUntilChanged(PlaylistPageAccount::matches)
    internal val pageAccount = MutableStateFlow<PlaylistPageAccount?>(null)
    val playlist = MutableStateFlow<PlatformPlaylist?>(null)
    val songs = MutableStateFlow<List<Song>>(emptyList())
    internal val displaySongs = if (source == MusicSource.QQ) remoteMusicRepository.withQqPlaybackBadges(songs) else songs
    internal suspend fun readMissingQqPrice(song: Song, page: PlaylistPageAccount) {
        val owner = page.owner ?: return
        if (pageAccount.value === page) remoteMusicRepository.readMissingQqPlaylistPrice(song, owner, page.credentialGeneration)
    }

    val loading = MutableStateFlow(true)
    val refreshing = MutableStateFlow(false)
    val resolvingIndex = MutableStateFlow<Int?>(null)
    val notice = MutableStateFlow<String?>(null)
    val loadError = MutableStateFlow<String?>(null)
    val cachedRefreshError = if (publicPlaylist) kotlinx.coroutines.flow.flowOf(null) else accountRepository.playlistRefreshState(source, playlistId).map { state ->
        if (!state.isRefreshing && state.errorMessage != null) "${source.displayName}歌单刷新失败，请重试" else null
    }.distinctUntilChanged()
    internal fun favoriteLookup(owner: String?, favoritePlaylist: Boolean): Flow<(Song) -> Boolean?> = when (source) {
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> accountRepository.favoriteSnapshots
            .map { it[source] }.distinctUntilChanged().map { snapshot ->
                { song: Song -> snapshot?.lookup(song, owner) }
            }
        MusicSource.PLUGIN -> accountRepository.pluginFavoriteRevision.map {
            { song: Song ->
                if (owner == null || accountRepository.pluginSongAccountOwner(song) != owner) null
                else accountRepository.cachedLiked(song).takeIf { accountRepository.pluginSongAccountOwner(song) == owner }
            }
        }
        else -> accountRepository.likedKeys.map { liked ->
            { song: Song -> favoritePlaylist || song.hasPlatformFavoriteKey(liked) }
        }
    }
    val writablePlaylists = MutableStateFlow<List<PlatformPlaylist>>(emptyList())
    val playlistsLoading = MutableStateFlow(false)
    val playlistsError = MutableStateFlow<String?>(null)
    val deletingPlaylist = MutableStateFlow(false)
    val editingPlaylist = MutableStateFlow(false)
    val collectingPlaylist = MutableStateFlow(false)
    val batchBusy = MutableStateFlow(false)
    internal val playlistCollected: Flow<Boolean> = when (source) {
        MusicSource.BODIAN -> {
            val targetRawId = parseBodianPlaylistId(playlistId)?.rawId
            accountRepository.playlistCatalog.map { catalog ->
                catalog[MusicSource.BODIAN].orEmpty().any { row ->
                    !row.owned && !row.favorite && (row.id == playlistId ||
                        (targetRawId != null && parseBodianPlaylistId(row.id)?.rawId == targetRawId))
                }
            }.distinctUntilChanged()
        }
        MusicSource.QISHUI -> {
            val targetNativeId = playlistId.removePrefix("song-library:playlist:").trim()
                .takeIf { it.isNotEmpty() && !it.startsWith("song-library:") }
            combine(accountRepository.playlistCatalog, accountRepository.qishuiLibraryCollection) { catalog, collection ->
                val all = catalog[MusicSource.QISHUI].orEmpty() + collection.rows
                all.any { row ->
                    !row.owned && !row.favorite && (row.id == playlistId ||
                        (targetNativeId != null && row.qishuiNativePlaylistId == targetNativeId))
                }
            }.distinctUntilChanged()
        }
        else -> kotlinx.coroutines.flow.flowOf(false)
    }
    val accountAvatarUrl = playlistSession
        .map { it?.takeIf { account -> account.loggedIn }?.avatarUrl.orEmpty() }
        .distinctUntilChanged()

    init {
        if (source != MusicSource.QQ && source != MusicSource.QISHUI) viewModelScope.launch {
            delay(420L)
            libraryHistory.recordPlaylist(source, playlistId)
        }
        viewModelScope.launch {
            var privateVisitRecorded = savedStateHandle.get<Boolean>("qishuiVisitRecorded") == true ||
                savedStateHandle.get<Boolean>("qqVisitRecorded") == true
            pageAccounts.collectLatest { account ->
                val switched = pageAccount.value != null
                val keepPublicDetail = publicPlaylist && switched
                ++writableRequest
                pageAccount.value = account
                if (!keepPublicDetail) {
                    ++loadRequest
                    playlist.value = publicSummary
                    songs.value = emptyList()
                    loadError.value = null
                    loading.value = false
                    refreshing.value = false
                }
                notice.value = null
                writablePlaylists.value = emptyList()
                playlistsError.value = null
                playlistsLoading.value = false
                resolvingIndex.value = null
                deletingPlaylist.value = false
                editingPlaylist.value = false
                collectingPlaylist.value = false
                batchBusy.value = false
                if (privateQishuiPlaylist) {
                    if (qishuiEntryAccount == null) {
                        // Older routes carry only the ID. Bind them once, including a signed-out first appearance.
                        qishuiEntryAccount = account
                        savedStateHandle["qishuiOwner"] = account.owner.orEmpty()
                        savedStateHandle["qishuiGeneration"] = account.credentialGeneration.orEmpty()
                    }
                    account.qishuiEntryProblem(qishuiEntryAccount)?.let { message ->
                        loadError.value = message
                        return@collectLatest
                    }
                }
                if (privateQqPlaylist) {
                    account.qqEntryProblem(qqEntryOwner, qqEntryGeneration)?.let { message ->
                        loadError.value = message
                        return@collectLatest
                    }
                    qqEntryOwner = account.owner
                    qqEntryGeneration = account.credentialGeneration
                    savedStateHandle["qqOwner"] = account.owner
                    savedStateHandle["qqGeneration"] = account.credentialGeneration
                }
                if (publicPlaylist) {
                    if (source == MusicSource.BODIAN && account.owner != null) {
                        accountRepository.restoreCachedPlaylists(MusicSource.BODIAN)
                    }
                    if (legacyLibrarySearch) loadError.value = "请返回搜索，从公开结果重新打开歌单"
                    else if (!keepPublicDetail) load()
                    return@collectLatest
                }
                if (account.owner == null) return@collectLatest
                load(forceRefresh = switched, refreshMetadata = switched)
                coroutineScope {
                    if ((privateQqPlaylist || source == MusicSource.QISHUI) && !privateVisitRecorded) launch {
                        delay(420L)
                        playlist.filterNotNull().first { row -> row.id == playlistId &&
                            (privateQqPlaylist || row.belongsToQishuiLibrary(account.owner, account.credentialGeneration)) }
                        if (isCurrent(account)) {
                            libraryHistory.recordPlaylist(source, playlistId, account.owner, account.credentialGeneration, openedAt)
                            privateVisitRecorded = true
                            savedStateHandle[if (privateQqPlaylist) "qqVisitRecorded" else "qishuiVisitRecorded"] = true
                        }
                    }
                    accountRepository.observePlaylistSongs(source, playlistId).collect { snapshot ->
                        if (snapshot.accountId != account.owner) return@collect
                        val cached = snapshot.value
                        if (cached != null) {
                            if (source == MusicSource.QISHUI && !cached.first.belongsToQishuiLibrary(account.owner, account.credentialGeneration)) return@collect
                            playlist.value = cached.first
                            songs.value = cached.second
                        } else if (source == MusicSource.QISHUI && snapshot.confirmedAbsentGeneration != null &&
                            snapshot.confirmedAbsentGeneration == account.credentialGeneration) {
                            playlist.value = null
                            songs.value = emptyList()
                        }
                    }
                }
            }
        }
        if (!publicPlaylist) viewModelScope.launch {
            accountRepository.playlistMutations.collectLatest { mutation ->
                if (mutation.source == source && mutation.playlistId == playlistId && !batchBusy.value && !refreshing.value) load()
            }
        }
    }

    internal fun canRefreshAccount(account: PlaylistPageAccount?): Boolean =
        when {
            privateQqPlaylist -> account != null && account.qqEntryProblem(qqEntryOwner, qqEntryGeneration) == null
            legacyLibrarySearch -> false
            privateQishuiPlaylist -> account != null && account.qishuiEntryProblem(qishuiEntryAccount) == null
            else -> true
        }

    internal fun refresh() {
        if (loading.value || refreshing.value || batchBusy.value || deletingPlaylist.value || resolvingIndex.value != null) return
        load(forceRefresh = true, refreshMetadata = true, userRefresh = true)
    }

    private fun load(forceRefresh: Boolean = false, refreshMetadata: Boolean = false, userRefresh: Boolean = false) {
        val account = pageAccount.value?.takeIf { publicPlaylist || it.owner != null } ?: return
        if (!canRefreshAccount(account)) return
        val request = ++loadRequest
        loading.value = songs.value.isEmpty()
        refreshing.value = userRefresh
        loadError.value = null
        viewModelScope.launch {
            try {
                if (request != loadRequest) return@launch
                if (publicPlaylist) {
                    val (detail, rows) = publicCatalog.detail(source, playlistId)
                    if (request == loadRequest) {
                        playlist.value = detail
                        songs.value = rows
                    }
                    return@launch
                }
                if (!isCurrent(account)) return@launch
                val resolvedMeta = accountRepository.playlistMetadata(source, playlistId, forceRefresh = refreshMetadata)
                if (!isCurrent(account) || request != loadRequest) return@launch
                if (source == MusicSource.QISHUI) {
                    check(resolvedMeta.belongsToQishuiLibrary(account.owner, account.credentialGeneration)) { "汽水目录归属已变化" }
                    // The account repository also publishes hydrated tracks through the account-scoped snapshot.
                    accountRepository.loadPlaylistSongs(resolvedMeta, forceRefresh = forceRefresh, allowStaleOnFailure = false)
                    return@launch
                }
                if (playlist.value == null) playlist.value = resolvedMeta
                accountRepository.loadPlaylistSongs(resolvedMeta, forceRefresh = forceRefresh, allowStaleOnFailure = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (request == loadRequest && (publicPlaylist || isCurrent(account))) {
                    if (error is QishuiLibraryItemMissing) return@launch
                    val message = if (publicPlaylist && error is com.songguomusic.app.data.remote.catalog.CatalogLoadException)
                        error.message ?: unavailablePlaylistMessage else playlistLoadErrorMessage(error, source.displayName)
                    loadError.value = message
                    notice.value = message
                    if (userRefresh || songs.value.isNotEmpty()) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (request == loadRequest) {
                    loading.value = false
                    refreshing.value = false
                }
            }
        }
    }

    private suspend fun isCurrent(account: PlaylistPageAccount): Boolean =
        account.matches(pageAccounts.first()) && pageAccount.value === account

    private fun accountForWrite(account: PlaylistPageAccount): String? = when (source) {
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN, MusicSource.PLUGIN ->
            account.owner?.takeIf(String::isNotBlank) ?: error("请先登录${source.displayName}账号")
        MusicSource.QISHUI -> account.owner?.takeIf(String::isNotBlank)
        else -> null
    }

    private fun unavailablePlaybackReason(song: Song): String? =
        playlistPlaybackUnavailableReason(song, "${source.name}:$playlistId")

    fun playAll(shuffle: Boolean? = null, onStarted: () -> Unit) {
        val index = collectionPlaybackStartIndex(songs.value.size, playerController.playMode.value, shuffle) ?: return
        play(index, shuffle, onStarted)
    }

    fun play(index: Int, shuffle: Boolean? = null, onStarted: () -> Unit) {
        if (resolvingIndex.value != null || batchBusy.value) return
        val snapshot = songs.value
        val song = snapshot.getOrNull(index) ?: return
        if (source == MusicSource.QISHUI) clearNotice()
        unavailablePlaybackReason(song)?.let { message ->
            AppNoticeCenter.post(message, failure = true)
            return
        }
        val rowKey = song.platformRowKey()
        song.platformData["unplayable_reason"]?.takeUnless { song.source == MusicSource.QQ || song.source == MusicSource.QISHUI }?.let {
            notice.value = it
            return
        }
        val account = pageAccount.value ?: return
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) return@launch
                if (song.source == MusicSource.QQ) {
                    val rows = songs.value
                    if (rows.getOrNull(index)?.platformRowKey() != rowKey) return@launch
                    if (playerController.playQqQueueSelection(rows, index, playlist.value?.name ?: source.displayName,
                            playlistKey = playback.key, playlistArtworkUrl = playlist.value?.artworkUrl, shuffle = shuffle)) {
                        notice.value = null
                        onStarted()
                    }
                    return@launch
                }
                playerController.warmTrackForPlayback(song)
                val resolution = remoteMusicRepository.resolvePlayback(song)
                val playable = resolution.song
                if (!isCurrent(account) || !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) return@launch
                val currentSongs = songs.value
                if (currentSongs.getOrNull(index)?.platformRowKey() != rowKey) return@launch
                if (playable == null) {
                    val message = resolution.message ?: "当前账号暂不支持播放这首歌"
                    notice.value = message
                    if (source == MusicSource.QISHUI || source == MusicSource.BODIAN) AppNoticeCenter.post(message, failure = true)
                    return@launch
                }
                val sourceLabel = playlist.value?.name ?: source.displayName
                val started = playerController.playOnlineQueue(
                    songs = currentSongs,
                    startIndex = index,
                    playableCurrent = playable,
                    source = sourceLabel,
                    playlistKey = playback.key,
                    playlistArtworkUrl = playlist.value?.artworkUrl,
                    shuffle = shuffle,
                )
                if (started) {
                    resolution.message?.let { notice.value = it }
                    onStarted()
                } else if (source == MusicSource.QISHUI) {
                    val message = "歌曲信息已变化，请重新选择"
                    notice.value = message
                    AppNoticeCenter.post(message, failure = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (source != MusicSource.QISHUI) throw error
                if (isCurrent(account)) {
                    val message = "暂时无法读取汽水音乐播放信息，请重试"
                    notice.value = message
                    AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    fun playNext(song: Song) {
        if (batchBusy.value || resolvingIndex.value != null || deletingPlaylist.value) return
        if (source == MusicSource.QISHUI) clearNotice()
        unavailablePlaybackReason(song)?.let { message ->
            AppNoticeCenter.post(message, failure = true)
            return
        }
        val rowKey = song.platformRowKey()
        val index = songs.value.indexOfFirst { it.platformRowKey() == rowKey }.takeIf { it >= 0 } ?: return
        val account = pageAccount.value ?: return
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || songs.value.none { it.platformRowKey() == rowKey }) return@launch
                playerController.warmTrackForPlayback(song)
                val resolution = remoteMusicRepository.resolvePlayback(song)
                if (!isCurrent(account) || songs.value.none { it.platformRowKey() == rowKey } ||
                    !playerController.isHistoryPlaybackGuardCurrent(playerGuard)) return@launch
                val resolved = resolution.song
                if (resolved == null) {
                    val message = resolution.message ?: if (resolution.deniesQqVip(song, songs.value)) {
                        "当前 QQ 音乐账号没有这首歌的会员播放权益"
                    } else "当前歌曲暂时无法播放"
                    if (song.source == MusicSource.QQ || song.source == MusicSource.QISHUI || song.source == MusicSource.BODIAN) AppNoticeCenter.post(message, failure = true) else notice.value = message
                    return@launch
                }
                val playable = selectedPlaybackResult(song, resolved) ?: run {
                    val message = "${song.source.displayName}返回的播放资料与所选歌曲不符，请重试"
                    AppNoticeCenter.post(message, failure = true)
                    return@launch
                }
                playerController.playNext(playable)
                val message = "《${song.title}》已设为下一首"
                if (song.source == MusicSource.QQ || song.source == MusicSource.QISHUI || song.source == MusicSource.BODIAN) AppNoticeCenter.post(message) else notice.value = message
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (source != MusicSource.QISHUI) throw error
                if (isCurrent(account)) {
                    val message = "暂时无法读取汽水音乐播放信息，请重试"
                    notice.value = message
                    AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    private fun selectedPlaybackResult(row: Song, playable: Song): Song? =
        if (row.source == MusicSource.QQ || row.source == MusicSource.QISHUI) resolvedQueueSong(row, playable, songs.value) else playable

    internal fun containsDisplayedTracks(tracks: List<Song>): Boolean {
        if (tracks.size == 1) return displayedIndex(tracks.first()) != null
        val displayed = songs.value.mapTo(HashSet(), Song::platformRowKey)
        return tracks.all { it.platformRowKey() in displayed }
    }

    private fun displayedIndex(song: Song): Int? {
        val rowKey = song.platformRowKey()
        return songs.value.indexOfFirst { it.platformRowKey() == rowKey }.takeIf { it >= 0 }
    }

    internal fun remove(song: Song, account: PlaylistPageAccount?) {
        if (account == null || pageAccount.value !== account || batchBusy.value ||
            resolvingIndex.value != null || deletingPlaylist.value) return
        val target = playlist.value?.takeIf { it.canBatchRemoveSongs() && !it.favorite && it.matchesSource(song) } ?: return
        val index = displayedIndex(song) ?: return
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || displayedIndex(song) == null) return@launch
                accountRepository.removeFromPlaylist(target, song, expectedOwner = accountForWrite(account))
                if (isCurrent(account)) {
                    val message = if (source == MusicSource.PLUGIN) "已从《${target.name}》移除，歌单已刷新"
                        else "已从${source.displayName}云端移除，歌单已自动刷新"
                    notice.value = message
                    if (source == MusicSource.QISHUI) AppNoticeCenter.post(message)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) {
                    val message = error.message ?: "移除歌曲失败"
                    notice.value = message
                    if (source == MusicSource.QISHUI) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    internal fun toggleFavorite(song: Song, account: PlaylistPageAccount?, displayedLiked: Boolean?) {
        if (account == null || pageAccount.value !== account || batchBusy.value ||
            resolvingIndex.value != null || deletingPlaylist.value || playlist.value?.matchesSource(song) != true) return
        val index = displayedIndex(song) ?: return
        val sourceName = song.platformData["pluginName"] ?: song.source.displayName
        val favoriteName = if (song.source == MusicSource.PLUGIN) "${sourceName}喜欢的音乐" else "${sourceName}我喜欢"
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || displayedIndex(song) == null) return@launch
                if (source == MusicSource.QISHUI) check(!account.credentialGeneration.isNullOrBlank()) { "请重新确认汽水音乐登录状态" }
                val liked = accountRepository.toggleFavoriteFromUi(song, expectedOwner = accountForWrite(account),
                    expectedCredentialGeneration = account.credentialGeneration, displayedLiked = displayedLiked)
                if (!isCurrent(account)) return@launch
                val message = if (liked) "已添加到$favoriteName" else "已从${favoriteName}移除"
                notice.value = message
                AppNoticeCenter.post(message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) {
                    notice.value = error.message ?: "${sourceName}红心操作失败"
                    AppNoticeCenter.postFailure("${sourceName}红心操作未完成", error)
                }
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    internal fun loadWritablePlaylists(account: PlaylistPageAccount?, forceRefresh: Boolean = false) {
        if (account == null || pageAccount.value !== account) return
        val request = ++writableRequest
        val pluginId = playlist.value?.platformData?.get("pluginId")
        playlistsLoading.value = true
        playlistsError.value = null
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || request != writableRequest) return@launch
                check(source != MusicSource.PLUGIN || !pluginId.isNullOrBlank()) { "插件歌单来源无效" }
                val targets = accountRepository.loadPlaylists(source, forceRefresh = forceRefresh, pluginId = pluginId,
                    allowStaleOnFailure = false).filter { target ->
                    target.writable && target.source == source &&
                        (source != MusicSource.PLUGIN || target.platformData["pluginId"] == pluginId)
                }
                if (isCurrent(account) && request == writableRequest) writablePlaylists.value = targets
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account) && request == writableRequest) {
                    playlistsError.value = playlistLoadErrorMessage(error, source.displayName)
                }
            } finally {
                if (request == writableRequest) playlistsLoading.value = false
            }
        }
    }

    internal fun closeWritablePlaylists(account: PlaylistPageAccount?) {
        if (account == null || pageAccount.value !== account) return
        ++writableRequest
        playlistsLoading.value = false
        playlistsError.value = null
    }

    internal fun addToPlaylist(target: PlatformPlaylist, song: Song, account: PlaylistPageAccount?) {
        if (account == null || pageAccount.value !== account || batchBusy.value || resolvingIndex.value != null ||
            deletingPlaylist.value || target !in writablePlaylists.value || !target.matchesSource(song)) return
        val index = displayedIndex(song) ?: return
        resolvingIndex.value = index
        viewModelScope.launch {
            try {
                if (!isCurrent(account) || displayedIndex(song) == null) return@launch
                accountRepository.addToPlaylist(target, song, expectedOwner = accountForWrite(account))
                if (isCurrent(account)) {
                    notice.value = "已收藏到《${target.name}》"
                    AppNoticeCenter.post("已加入《${target.name}》")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) {
                    notice.value = error.message ?: "收藏到歌单失败"
                    AppNoticeCenter.post("未能加入《${target.name}》", failure = true)
                }
            } finally {
                if (pageAccount.value === account) resolvingIndex.value = null
            }
        }
    }

    internal fun playNextBatch(selected: List<Song>, account: PlaylistPageAccount?, onCompleted: () -> Unit) {
        if (account == null || pageAccount.value !== account || batchBusy.value || resolvingIndex.value != null || deletingPlaylist.value) return
        val tracks = selected.distinctBy(Song::platformRowKey)
        if (tracks.isEmpty()) return
        if (source == MusicSource.QISHUI) clearNotice()
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        batchBusy.value = true
        viewModelScope.launch {
            val readySongs = mutableListOf<Song>()
            var firstBlockedReason: String? = null
            try {
                // Resolve in playlist order and commit only after the whole preparation remains valid.
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    if (!isCurrent(account)) return@launch
                    val unavailable = unavailablePlaybackReason(song)
                    if (unavailable != null) {
                        if (firstBlockedReason == null) firstBlockedReason = unavailable
                        continue
                    }
                    try {
                        val resolution = remoteMusicRepository.resolvePlayback(song)
                        val playable = resolution.song
                        if (playable == null) {
                            if (firstBlockedReason == null) {
                                firstBlockedReason = when {
                                    song.source == MusicSource.QISHUI -> resolution.message ?: "汽水音乐未提供这首歌的可播音源"
                                    resolution.deniesQqVip(song, songs.value) -> resolution.message ?: "当前 QQ 音乐账号没有这首歌的会员播放权益"
                                    else -> null
                                }
                            }
                            continue
                        }
                        val next = selectedPlaybackResult(song, playable)
                        if (next != null) readySongs += next
                        else if (song.source == MusicSource.QISHUI && firstBlockedReason == null) {
                            firstBlockedReason = "汽水音乐返回的播放资料与所选歌曲不符，请重试"
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (song.source == MusicSource.QISHUI && firstBlockedReason == null) {
                            firstBlockedReason = "暂时无法读取汽水音乐播放信息，请重试"
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!isCurrent(account) || !containsDisplayedTracks(tracks)) return@launch
                if (!playerController.isHistoryPlaybackGuardCurrent(playerGuard)) {
                    notice.value = "播放状态已变化，未修改播放队列"
                    return@launch
                }
                if (readySongs.isNotEmpty()) playerController.playNextBatch(readySongs.toList())
                val message = playlistBatchPlaybackMessage(readySongs.size, tracks.size, firstBlockedReason)
                if (firstBlockedReason != null || source == MusicSource.QISHUI) {
                    notice.value = null
                    AppNoticeCenter.post(message, failure = readySongs.isEmpty())
                } else notice.value = message
                if (readySongs.size == tracks.size) onCompleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent(account)) notice.value = "加入下一首未完成，请查看播放队列"
            } finally {
                if (pageAccount.value === account) batchBusy.value = false
            }
        }
    }

    internal fun addBatchToPlaylist(target: PlatformPlaylist, selected: List<Song>, account: PlaylistPageAccount?, onCompleted: () -> Unit) {
        mutateBatch(target, selected, account, removing = false, onCompleted = onCompleted)
    }

    internal fun removeBatch(target: PlatformPlaylist, selected: List<Song>, account: PlaylistPageAccount?, onCompleted: () -> Unit) {
        mutateBatch(target, selected, account, removing = true, onCompleted = onCompleted)
    }

    private fun mutateBatch(
        target: PlatformPlaylist,
        selected: List<Song>,
        account: PlaylistPageAccount?,
        removing: Boolean,
        onCompleted: () -> Unit,
    ) {
        if (account == null || pageAccount.value !== account || batchBusy.value || resolvingIndex.value != null || deletingPlaylist.value) return
        val tracks = selected.distinctBy(Song::platformRowKey)
        if (tracks.isEmpty()) return
        if ((!removing && target !in writablePlaylists.value) || target.source != source || tracks.any { !target.matchesSource(it) } ||
            (removing && (!target.canBatchRemoveSongs() || target.id != playlistId))) {
            notice.value = "当前歌单不支持这项批量操作"
            return
        }
        batchBusy.value = true
        viewModelScope.launch {
            var completed = 0
            try {
                if (!isCurrent(account) || !containsDisplayedTracks(tracks)) return@launch
                val owner = account.owner
                if (owner.isNullOrBlank()) {
                    notice.value = "请先登录${target.source.displayName}账号"
                    return@launch
                }
                for (song in tracks) {
                    currentCoroutineContext().ensureActive()
                    if (!isCurrent(account)) return@launch
                    try {
                        // Captured songs retain stable identity even as cache updates remove rows.
                        if (removing) accountRepository.removeFromPlaylist(target, song, expectedOwner = owner)
                        else accountRepository.addToPlaylist(target, song, expectedOwner = owner)
                        currentCoroutineContext().ensureActive()
                        if (!isCurrent(account)) return@launch
                        completed++
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Count only acknowledged operations; do not turn partial success into success.
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!isCurrent(account)) return@launch
                val action = if (removing && target.favorite) "取消收藏" else if (removing) "移除" else "收藏"
                val confirmation = if (target.source == MusicSource.PLUGIN) "" else "，云端已确认"
                val message = if (completed == tracks.size) {
                    if (removing && target.favorite) "已取消收藏 $completed 首歌曲$confirmation"
                    else if (removing) "已从《${target.name}》移除 $completed 首歌曲$confirmation"
                    else "已收藏 $completed 首歌曲到《${target.name}》$confirmation"
                } else {
                    "已$action $completed/${tracks.size} 首，其余 ${tracks.size - completed} 首未完成，请确认账号与歌单权限"
                }
                notice.value = message
                AppNoticeCenter.post(message, failure = completed != tracks.size)
                if (completed == tracks.size) onCompleted()
                if (completed > 0) load(forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrent(account)) notice.value = "批量操作未完成，已确认 $completed/${tracks.size} 首"
            } finally {
                if (pageAccount.value === account) batchBusy.value = false
            }
        }
    }

    fun clearNotice() { notice.value = null }

    internal fun deletePlaylist(account: PlaylistPageAccount?, onDeleted: () -> Unit) {
        if (account == null || pageAccount.value !== account || deletingPlaylist.value || batchBusy.value) return
        val target = playlist.value ?: run {
            notice.value = "该平台歌单不可删除"
            return
        }
        if (!canDeletePlatformPlaylist(
                source = target.source,
                playlistId = target.id,
                platformData = target.platformData,
                owned = target.owned,
                writable = target.writable,
                favorite = target.favorite,
            )
        ) {
            notice.value = "该平台歌单不可删除"
            return
        }
        deletingPlaylist.value = true
        viewModelScope.launch {
            try {
                if (!isCurrent(account)) return@launch
                accountRepository.deletePlaylist(target.source, target.id, expectedOwner = accountForWrite(account))
                if (isCurrent(account)) onDeleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) {
                    val message = error.message ?: "删除${target.source.displayName}歌单失败"
                    notice.value = message
                    if (target.source == MusicSource.QISHUI) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (pageAccount.value === account) deletingPlaylist.value = false
            }
        }
    }

    internal fun updatePlaylist(
        name: String,
        description: String,
        account: PlaylistPageAccount?,
        onUpdated: () -> Unit,
    ) {
        if (account == null || pageAccount.value !== account || editingPlaylist.value || deletingPlaylist.value || batchBusy.value) return
        val target = playlist.value ?: return
        if (!canEditPlatformPlaylist(target.source, target.owned, target.writable, target.favorite)) {
            notice.value = "该平台歌单暂不支持编辑"
            return
        }
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            notice.value = "歌单名称不能为空"
            return
        }
        editingPlaylist.value = true
        viewModelScope.launch {
            try {
                if (!isCurrent(account)) return@launch
                val updated = accountRepository.updatePlaylist(
                    source = target.source,
                    playlistId = target.id,
                    name = cleanName,
                    description = description.trim(),
                    expectedOwner = accountForWrite(account),
                )
                if (isCurrent(account)) {
                    playlist.value = playlist.value?.copy(
                        name = updated.name,
                        platformData = playlist.value?.platformData.orEmpty() + updated.platformData,
                    ) ?: updated
                    notice.value = "歌单已更新"
                    AppNoticeCenter.post("歌单已更新")
                    onUpdated()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) {
                    val message = error.message ?: "更新${target.source.displayName}歌单失败"
                    notice.value = message
                    AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (pageAccount.value === account) editingPlaylist.value = false
            }
        }
    }

    internal fun togglePlaylistCollected(collect: Boolean, account: PlaylistPageAccount?) {
        if (account == null || pageAccount.value !== account || collectingPlaylist.value || deletingPlaylist.value || batchBusy.value) return
        val target = playlist.value ?: return
        if ((target.source != MusicSource.BODIAN && target.source != MusicSource.QISHUI) || target.owned || target.favorite) return
        collectingPlaylist.value = true
        viewModelScope.launch {
            try {
                if (!isCurrent(account)) return@launch
                accountRepository.setPlaylistCollected(
                    source = target.source,
                    playlistId = target.id,
                    collect = collect,
                    expectedOwner = accountForWrite(account),
                )
                if (isCurrent(account)) {
                    val message = if (collect) "已收藏歌单《${target.name}》" else "已取消收藏歌单《${target.name}》"
                    notice.value = message
                    AppNoticeCenter.post(message)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isCurrent(account)) {
                    val message = error.message ?: if (collect) "收藏歌单失败" else "取消收藏歌单失败"
                    notice.value = message
                    AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (pageAccount.value === account) collectingPlaylist.value = false
            }
        }
    }
}

@Composable
fun PlatformPlaylistScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    playbackGlassColor: Color = Color(0xFF33573E),
    viewModel: PlatformPlaylistViewModel = hiltViewModel(),
    onOpenCollectionPlayer: () -> Unit = onOpenPlayer,
) {
    val playlist by viewModel.playlist.collectAsStateWithLifecycle()
    val songs by viewModel.displaySongs.collectAsStateWithLifecycle(initialValue = viewModel.songs.value)
    val account = viewModel.pageAccount.collectAsStateWithLifecycle().value
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val songArrival = Modifier.contentArrival(viewModel, hasContent = songs.isNotEmpty(), loading = loading && !refreshing)
    val requestError by viewModel.loadError.collectAsStateWithLifecycle()
    val cachedRefreshError by viewModel.cachedRefreshError.collectAsStateWithLifecycle(initialValue = null)
    val loadError = requestError ?: cachedRefreshError.takeIf { account?.owner != null && !loading && !refreshing }
    val trackListNote = playlist?.takeIf { !viewModel.publicPlaylist && it.source == MusicSource.QISHUI }?.qishuiTrackListNote
    val emptyTrackMessage = if (songs.isEmpty()) listOfNotNull(trackListNote, loadError).distinct().takeIf { it.isNotEmpty() }
        ?.joinToString("\n") else loadError
    val resolvingIndexState = viewModel.resolvingIndex.collectAsStateWithLifecycle()
    val favoritePlaylist = playlist?.favorite == true
    val isSongFavoriteState = key(viewModel, account, favoritePlaylist) {
        remember { viewModel.favoriteLookup(account?.owner, favoritePlaylist) }
            .collectAsStateWithLifecycle(initialValue = { _: Song -> null })
    }
    val stableIsSongFavorite = remember(isSongFavoriteState) {
        { song: Song -> isSongFavoriteState.value(song) }
    }
    val anyResolving by remember(resolvingIndexState) { derivedStateOf { resolvingIndexState.value != null } }
    val writablePlaylists by viewModel.writablePlaylists.collectAsStateWithLifecycle()
    val playlistsLoading by viewModel.playlistsLoading.collectAsStateWithLifecycle()
    val playlistsError by viewModel.playlistsError.collectAsStateWithLifecycle()
    val deletingPlaylist by viewModel.deletingPlaylist.collectAsStateWithLifecycle()
    val editingPlaylist by viewModel.editingPlaylist.collectAsStateWithLifecycle()
    val collectingPlaylist by viewModel.collectingPlaylist.collectAsStateWithLifecycle()
    val playlistCollected by viewModel.playlistCollected.collectAsStateWithLifecycle(initialValue = false)
    val batchBusyState = viewModel.batchBusy.collectAsStateWithLifecycle()
    val batchBusy by batchBusyState
    val accountAvatarUrl by viewModel.accountAvatarUrl.collectAsStateWithLifecycle(initialValue = "")
    val accountAvatarUri = remember(accountAvatarUrl) {
        accountAvatarUrl.takeIf(String::isNotBlank)?.let(Uri::parse)
    }
    val selection = rememberPlaylistBatchSelection(songs, resetKey = account)
    val palette = animateListeningCardPalette(
        remember(playbackGlassColor) { deriveAmbientCollectionPalette(playbackGlassColor) },
    )
    var addTarget by remember(account) { mutableStateOf<PlaylistAddSelection?>(null) }
    var batchUnfavoriteTarget by remember(account) { mutableStateOf<Pair<PlatformPlaylist, List<Song>>?>(null) }
    var showEditPlaylistDialog by rememberSaveable(account) { mutableStateOf(false) }
    var showDeletePlaylistConfirm by rememberSaveable(account) { mutableStateOf(false) }
    fun openPicker(selected: List<Song>, batch: Boolean) {
        if (account == null || viewModel.pageAccount.value !== account || selected.isEmpty() || !viewModel.containsDisplayedTracks(selected)) return
        addTarget = PlaylistAddSelection(selected.toList(), batch)
        viewModel.loadWritablePlaylists(account)
    }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val visibleSongs = remember(songs, searchQuery) { playlistVisibleSongs(songs, searchQuery) }
    val rowKeys = remember(songs) { songCollectionRowKeys(songs) }
    val canEditPlaylist = playlist?.let { current ->
        canEditPlatformPlaylist(
            source = current.source,
            owned = current.owned,
            writable = current.writable,
            favorite = current.favorite,
        )
    } == true
    val canCollectPlaylist = playlist?.let { current ->
        (current.source == MusicSource.BODIAN || current.source == MusicSource.QISHUI) &&
            !current.owned && !current.favorite && account?.owner != null
    } == true
    val canDeletePlaylist = playlist?.let { current ->
        canDeletePlatformPlaylist(
            source = current.source,
            playlistId = current.id,
            platformData = current.platformData,
            owned = current.owned,
            writable = current.writable,
            favorite = current.favorite,
        )
    } == true
    val operationBusy = batchBusy || anyResolving || deletingPlaylist || editingPlaylist || collectingPlaylist
    val accountCanRefresh = viewModel.canRefreshAccount(account)
    val refreshEnabled = accountCanRefresh && (refreshing || !loading && !selection.active && !operationBusy)
    val playAll = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        if (viewModel.pageAccount.value === account) viewModel.playAll(onStarted = {})
    }
    val shuffle = com.songguomusic.app.ui.motion.rememberPlayerLaunchWithoutSongOrigin {
        if (viewModel.pageAccount.value === account) viewModel.playAll(shuffle = true, onStarted = onOpenCollectionPlayer)
    }
    val playerOrigins = LocalSongPlayerOrigins.current
    val downloadRequest = LocalSongDownloadRequest.current
    val canDownloadPlaylist = playlist?.source?.supportsSongDownload() == true && downloadRequest != null
    val hero = playlist?.let { current ->
        val countLabel = when {
            current.source == MusicSource.QISHUI -> when {
                songs.isNotEmpty() -> "${songs.size} 首"
                current.trackCount >= 0 -> "${current.trackCount} 首"
                else -> "曲数未提供"
            }
            viewModel.publicPlaylist && current.trackCount < 0 -> "曲数未提供"
            (current.platformData["unavailable_track_count"]?.toIntOrNull() ?: 0) > 0 -> "${songs.size} / ${current.trackCount} 首可用"
            else -> "${current.trackCount.takeIf { it > 0 } ?: songs.size} 首"
        }
        val heroDetails = listOfNotNull(
            countLabel,
            "刷新失败".takeIf { loadError != null && songs.isNotEmpty() && current.source != MusicSource.QISHUI },
        ).joinToString(" · ")
        RemotePlaylistHeroSpec(
            artworkUri = current.artworkUrl.takeIf(String::isNotBlank)?.let(Uri::parse),
            fallbackSeed = "${current.source.name}:${current.id}",
            title = current.name,
            source = current.source,
            accountAvatarUri = accountAvatarUri.takeUnless { viewModel.publicPlaylist },
            creatorLabel = current.creatorName,
            sourceSelection = musicSourceMarkSelection(current.source, current.platformData["pluginId"]),
            sourceLabel = current.platformData["pluginName"]?.takeIf(String::isNotBlank) ?: current.source.displayName,
            countLabel = heroDetails,
            favorite = current.favorite,
            canBatchRemove = current.canBatchRemoveSongs(),
            canRemoveFromCurrent = current.canBatchRemoveSongs() && !current.favorite,
        )
    }

    RemotePlaylistDetailScaffold(
        playback = viewModel.playback,
        hero = hero,
        songs = songs,
        visibleSongs = visibleSongs,
        rowKeys = rowKeys,
        palette = palette,
        selection = selection,
        loading = loading,
        refreshing = refreshing,
        refreshEnabled = refreshEnabled,
        onRefresh = viewModel::refresh,
        backdropOwner = account?.credentialGeneration ?: account?.owner,
        songArrival = songArrival,
        searchActive = searchActive,
        searchQuery = searchQuery,
        onSearchActiveChange = { searchActive = it },
        onSearchQueryChange = { searchQuery = it },
        onBack = onBack,
        overflowActions = buildList {
            add(
                PlaylistOverflowAction(
                    label = "随机播放",
                    enabled = songs.isNotEmpty() && !operationBusy,
                    playback = PlaylistOverflowPlayback(
                        start = { onStarted ->
                            if (viewModel.pageAccount.value === account) {
                                playerOrigins?.cancelPending()
                                viewModel.playAll(shuffle = true, onStarted = onStarted)
                            }
                        },
                        openPlayer = onOpenCollectionPlayer,
                    ),
                ),
            )
            if (canDownloadPlaylist) {
                add(
                    PlaylistOverflowAction(
                        label = "下载歌单",
                        enabled = songs.isNotEmpty() && !operationBusy,
                        onClick = { downloadRequest?.invoke(songs) },
                    ),
                )
            }
            add(
                PlaylistOverflowAction(
                    label = "刷新歌单",
                    enabled = accountCanRefresh && !loading && !refreshing && !operationBusy,
                    onClick = viewModel::refresh,
                ),
            )
            if (canEditPlaylist) {
                add(
                    PlaylistOverflowAction(
                        label = "编辑歌单",
                        enabled = !loading && !operationBusy,
                        onClick = { showEditPlaylistDialog = true },
                    ),
                )
            }
            if (canCollectPlaylist) {
                add(
                    PlaylistOverflowAction(
                        label = if (playlistCollected) "取消收藏歌单" else "收藏歌单",
                        enabled = !loading && !operationBusy,
                        onClick = { viewModel.togglePlaylistCollected(!playlistCollected, account) },
                    ),
                )
            }
            if (canDeletePlaylist) {
                add(
                    PlaylistOverflowAction(
                        label = "删除歌单",
                        enabled = !loading && !operationBusy,
                        destructive = true,
                        onClick = { showDeletePlaylistConfirm = true },
                    ),
                )
            }
        },
        unavailableMessage = loadError ?: viewModel.unavailablePlaylistMessage,
        canPlay = songs.isNotEmpty() && !operationBusy,
        batchBarBusy = operationBusy,
        rowSelectionEnabled = !operationBusy,
        onPlayAll = playAll,
        onShuffle = shuffle,
        onBatchPlayNext = { viewModel.playNextBatch(selection.selectedSongs(songs), account, selection::finish) },
        onBatchCollect = { openPicker(selection.selectedSongs(songs), batch = true) },
        onBatchRemove = {
            val currentPlaylist = playlist ?: return@RemotePlaylistDetailScaffold
            selection.selectedSongs(songs).toList().takeIf { it.isNotEmpty() }?.let {
                if (currentPlaylist.favorite) batchUnfavoriteTarget = currentPlaylist to it
                else viewModel.removeBatch(currentPlaylist, it, account, selection::finish)
            }
        },
        onBatchDownload = if (canDownloadPlaylist) {
            {
                val picked = selection.selectedSongs(songs)
                if (picked.isNotEmpty()) {
                    downloadRequest?.invoke(picked)
                    selection.finish()
                }
            }
        } else null,
        loadError = emptyTrackMessage,
        onRetryLoad = viewModel::refresh,
        isSongFavorite = stableIsSongFavorite,
        isSongBusy = remember(resolvingIndexState, batchBusyState) {
            { originalIndex: Int, _: Song -> batchBusyState.value || resolvingIndexState.value == originalIndex }
        },
        canStartPlayback = { !selection.active && !viewModel.batchBusy.value && viewModel.resolvingIndex.value == null },
        onPlaySong = { originalIndex, song ->
            if (viewModel.pageAccount.value === account && viewModel.songs.value.getOrNull(originalIndex)?.platformRowKey() == song.platformRowKey()) {
                viewModel.play(originalIndex, onStarted = onOpenPlayer)
            }
        },
        onPlayNextSong = { song -> if (viewModel.pageAccount.value === account) viewModel.playNext(song) },
        onToggleFavoriteSong = { song -> viewModel.toggleFavorite(song, account, isSongFavoriteState.value(song)) },
        onAddSongToPlaylist = { song -> openPicker(listOf(song), batch = false) },
        onRemoveSongFromCurrent = { song -> viewModel.remove(song, account) },
        onDownloadSong = if (canDownloadPlaylist) {
            { song -> downloadRequest?.invoke(listOf(song)) }
        } else null,
        onReadMissingQqPrice = if (hero?.source == MusicSource.QQ && account?.owner != null) {
            { song -> viewModel.readMissingQqPrice(song, account) }
        } else null,
    )

    addTarget?.let { picked ->
        val first = picked.songs.first()
        fun closePicker() {
            if (addTarget === picked) {
                addTarget = null
                viewModel.closeWritablePlaylists(account)
            }
        }
        PlatformAddToPlaylistDialog(
            source = first.source,
            playlists = writablePlaylists.filter { it.id != playlist?.id && it.matchesSource(first) },
            loading = playlistsLoading,
            errorMessage = playlistsError,
            onAddTo = { target ->
                if (addTarget === picked) {
                    closePicker()
                    if (picked.batch) viewModel.addBatchToPlaylist(target, picked.songs, account, selection::finish)
                    else viewModel.addToPlaylist(target, first, account)
                }
            },
            onRefresh = { if (addTarget === picked) viewModel.loadWritablePlaylists(account, forceRefresh = true) },
            onDismiss = ::closePicker,
            song = first.takeUnless { picked.batch },
            expectedOwner = account?.owner,
            glassColor = playbackGlassColor,
        )
    }

    batchUnfavoriteTarget?.let { captured ->
        val (target, selectedSongs) = captured
        LiquidGlassConfirmDialog(
            title = "取消收藏所选歌曲",
            message = "确定取消收藏“${target.name}”中的所选 ${selectedSongs.distinctBy(Song::platformRowKey).size} 首歌曲吗？",
            confirmLabel = "取消收藏",
            confirmEnabled = !operationBusy,
            destructive = true,
            glassColor = palette.accent,
            onConfirm = {
                if (batchUnfavoriteTarget === captured) {
                    batchUnfavoriteTarget = null
                    viewModel.removeBatch(target, selectedSongs, account, selection::finish)
                }
            },
            onDismiss = { if (batchUnfavoriteTarget === captured) batchUnfavoriteTarget = null },
        )
    }

    if (showEditPlaylistDialog && canEditPlaylist) {
        playlist?.let { target ->
            PlatformPlaylistEditDialog(
                initialName = target.name,
                initialDescription = target.platformData["description"]
                    ?: target.platformData[BODIAN_PLAYLIST_DESC_KEY].orEmpty(),
                saving = editingPlaylist,
                glassColor = palette.accent,
                onDismiss = { if (!editingPlaylist) showEditPlaylistDialog = false },
                onConfirm = { newName, newDesc, dismissDialog ->
                    viewModel.updatePlaylist(newName, newDesc, account) {
                        dismissDialog()
                    }
                },
            )
        }
    }

    if (showDeletePlaylistConfirm && canDeletePlaylist) {
        playlist?.let { target ->
            LiquidGlassConfirmDialog(
                title = "删除歌单",
                message = "确定删除${target.source.displayName}歌单“${target.name}”吗？",
                confirmLabel = "删除",
                confirmEnabled = !deletingPlaylist,
                destructive = true,
                glassColor = palette.accent,
                onConfirm = {
                    showDeletePlaylistConfirm = false
                    viewModel.deletePlaylist(account, onBack)
                },
                onDismiss = { showDeletePlaylistConfirm = false },
            )
        }
    }
}

private fun PlatformPlaylist.canBatchRemoveSongs(): Boolean =
    if (source == MusicSource.PLUGIN) platformData["pluginCanRemove"] == "true"
    else writable && (!favorite || (owned && source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)))

private fun PlatformPlaylist.matchesSource(song: Song): Boolean = source == song.source &&
    (source != MusicSource.PLUGIN || platformData["pluginId"] == song.pluginId)

@Composable
private fun PlatformPlaylistEditDialog(
    initialName: String,
    initialDescription: String,
    saving: Boolean,
    glassColor: Color,
    onDismiss: () -> Unit,
    onConfirm: (String, String, () -> Unit) -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var description by remember(initialDescription) { mutableStateOf(initialDescription) }
    var dialogPanel by remember { mutableStateOf<GlassPanelMotion?>(null) }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = MaterialTheme.colorScheme.onSurface,
        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
        focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        focusedContainerColor = Color.White.copy(alpha = 0.27f),
        unfocusedContainerColor = Color.White.copy(alpha = 0.19f),
        focusedBorderColor = SoftLiquidActiveTint.copy(alpha = 0.72f),
        unfocusedBorderColor = Color.White.copy(alpha = 0.42f),
        cursorColor = SoftLiquidActiveTint,
    )
    LiquidGlassDialogFrame(
        title = "编辑歌单",
        song = null,
        glassColor = glassColor,
        dismissEnabled = !saving,
        onPanelReady = { panel ->
            dialogPanel = panel
            { if (dialogPanel === panel) dialogPanel = null }
        },
        onDismiss = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = !saving,
                label = { Text("歌单名称") },
                placeholder = {
                    Text(
                        "请输入歌单名称",
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.64f),
                    )
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                shape = RoundedCornerShape(18.dp),
                colors = fieldColors,
            )
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
                enabled = !saving,
                label = { Text("歌单简介") },
                placeholder = {
                    Text(
                        "选填歌单简介",
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.64f),
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                shape = RoundedCornerShape(18.dp),
                colors = fieldColors,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                UpdateActionButton(
                    label = "取消",
                    onClick = glassDismissAction(onDismiss),
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                    containerColor = Color.White.copy(alpha = .08f),
                    borderColor = Color.White.copy(alpha = .28f),
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                UpdateActionButton(
                    label = if (saving) "保存中…" else "保存",
                    onClick = {
                        onConfirm(name.trim(), description.trim()) {
                            val panel = dialogPanel
                            if (panel != null && !panel.closing) {
                                panel.dismiss(allowReopen = false) { onDismiss() }
                            } else {
                                onDismiss()
                            }
                        }
                    },
                    enabled = !saving && name.isNotBlank(),
                    modifier = Modifier.weight(1f),
                    containerColor = SoftLiquidActiveTint.copy(alpha = .20f),
                    borderColor = SoftLiquidActiveTint.copy(alpha = .52f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
