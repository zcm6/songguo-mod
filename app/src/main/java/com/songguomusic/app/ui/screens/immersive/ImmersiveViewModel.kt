package com.songguomusic.app.ui.screens.immersive

import android.graphics.Bitmap
import android.content.Context
import android.os.SystemClock
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.db.PlaylistSongEntity
import com.songguomusic.app.data.model.LyricDocument
import com.songguomusic.app.data.download.SongDownloadRepository
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.MineLayoutRepository
import com.songguomusic.app.data.prefs.browsingBuiltinSource
import com.songguomusic.app.data.prefs.browsingPluginId
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.NeteasePlaybackAccountRepository
import com.songguomusic.app.data.remote.DedicatedPlaybackPolicyKey
import com.songguomusic.app.data.remote.QishuiDedicatedPlaybackPolicyKey
import com.songguomusic.app.data.remote.QqDedicatedPlaybackPolicyKey
import com.songguomusic.app.data.remote.QishuiPlaybackAccountRepository
import com.songguomusic.app.data.remote.QqPlaybackAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QISHUI_DIRECTORY_GENERATION
import com.songguomusic.app.data.remote.belongsToQishuiLibrary
import com.songguomusic.app.data.remote.qishuiTrackListNote
import com.songguomusic.app.ui.screens.playlist.qishuiDetailCountLabel
import com.songguomusic.app.data.remote.neteaseAuthStore
import com.songguomusic.app.data.remote.platformAccountStore
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.visual.emily.EmilyPausedVisualSnapshot
import com.songguomusic.app.visual.emily.confirmedEmilyPausedVisualSnapshot
import com.songguomusic.app.ui.screens.player.loadLyricsWithSingleRetry
import com.songguomusic.app.ui.screens.player.distinctPlaybackLyricsRequests
import com.songguomusic.app.ui.screens.mine.mergePlaylistOrder
import com.songguomusic.app.ui.screens.mine.readableLocalPlaylistCounts
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope

data class ImmersivePlaylist(
    val key: String,
    val title: String,
    val subtitle: String,
    val artwork: String? = null,
    val localId: Long? = null,
    val neteaseId: Long? = null,
    val platform: PlatformPlaylist? = null,
    val source: MusicSource? = null,
) {
    /** Library ordering uses source + playlist id; account-scoped stage identity stays intact. */
    val libraryOrderKey: String get() = when {
        localId != null -> "LOCAL:$localId"
        neteaseId != null -> "NETEASE:$neteaseId"
        platform != null -> "${platform.source.name}:${platform.id}"
        else -> key
    }
    val sourceLabel: String get() = when (source) {
        null -> "播放队列"
        MusicSource.LOCAL -> "本地"
        MusicSource.PLUGIN -> platform?.platformData?.get("pluginName") ?: source.displayName
        else -> source.displayName
    }
    val sourceKey: String? get() = when (source) {
        null -> null
        MusicSource.PLUGIN -> platform?.platformData?.get("pluginId")?.let { "plugin:$it" }
        else -> "builtin:${source.name}"
    }
}

internal val StageOnlineSources = listOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI, MusicSource.BODIAN)

internal fun filterStagePlaylists(playlists: List<ImmersivePlaylist>, selection: String?): List<ImmersivePlaylist> =
    playlists.filter {
        if (selection == null) it.source != null && it.source != MusicSource.PLUGIN else it.sourceKey == selection
    }

internal fun orderStagePlaylists(playlists: List<ImmersivePlaylist>, savedOrder: List<String>): List<ImmersivePlaylist> {
    val byKey = playlists.associateBy { it.libraryOrderKey }
    return mergePlaylistOrder(savedOrder, byKey.keys.toList()).mapNotNull(byKey::get)
}

/** Focus only; never reorder. Restored older sessions have a label but no stable playlist id. */
internal fun playingStagePlaylistIndex(catalog: List<ImmersivePlaylist>, source: MusicSource?,
    queueLabel: String, playlistKey: String?): Int {
    val exact = playlistKey?.let { key -> catalog.indexOfFirst { it.libraryOrderKey == key && it.source == source } } ?: -1
    if (exact >= 0) return exact
    val matches = catalog.indices.filter { catalog[it].source == source && catalog[it].title == queueLabel && queueLabel.isNotBlank() }
    return matches.singleOrNull() ?: -1
}

internal fun stageCatalogNeedsRefresh(nowMs: Long, loadedAtMs: Long?): Boolean =
    loadedAtMs == null || nowMs < loadedAtMs || nowMs - loadedAtMs >= 300_000L

internal data class LocalStagePlaylistCounts(
    val counts: Map<Long, Int>,
    val mediaStoreReadable: Boolean,
) {
    fun countFor(playlistId: Long): Int? = when {
        mediaStoreReadable -> counts[playlistId] ?: 0
        else -> counts[playlistId]?.takeIf { it > 0 }
    }
}

internal fun resolveLocalStagePlaylistSongs(
    playlistSongIds: List<Long>,
    mediaStoreResult: Result<List<Song>>,
    completedDownloadedSongs: List<Song>,
    canReadMediaStore: Boolean = true,
): List<Song> {
    if (playlistSongIds.isEmpty()) return emptyList()
    val downloadedById = com.songguomusic.app.ui.screens.playlist.mergeLocalPlaylistSongsById(
        mediaStoreSongs = emptyList(),
        completedDownloadedSongs = completedDownloadedSongs,
    )
    val effectiveMediaStore = if (canReadMediaStore) mediaStoreResult else Result.failure(SecurityException())
    val mediaStoreSongs = effectiveMediaStore.getOrElse { error ->
        if (error is SecurityException && playlistSongIds.any(downloadedById::containsKey)) {
            emptyList()
        } else {
            throw error
        }
    }
    val byId = com.songguomusic.app.ui.screens.playlist.mergeLocalPlaylistSongsById(
        mediaStoreSongs = mediaStoreSongs,
        completedDownloadedSongs = completedDownloadedSongs,
    )
    return playlistSongIds.mapNotNull(byId::get)
}

internal fun resolveLocalStagePlaylistCounts(
    mediaStoreResult: Result<List<Song>>?,
    completedDownloadedSongs: List<Song>,
    favorites: Set<Long>,
    memberships: List<PlaylistSongEntity>,
    canReadMediaStore: Boolean = true,
): LocalStagePlaylistCounts? {
    val effectiveResult = if (canReadMediaStore) mediaStoreResult else Result.failure(SecurityException())
    if (effectiveResult == null) return null
    val mediaStoreSongs = effectiveResult.getOrNull()
    if (mediaStoreSongs != null) {
        val mergedIds = com.songguomusic.app.ui.screens.playlist.mergeLocalPlaylistSongsById(
            mediaStoreSongs = mediaStoreSongs,
            completedDownloadedSongs = completedDownloadedSongs,
        ).keys
        return LocalStagePlaylistCounts(
            counts = readableLocalPlaylistCounts(mergedIds, favorites, memberships),
            mediaStoreReadable = true,
        )
    }
    val error = effectiveResult.exceptionOrNull()
    if (error !is SecurityException || completedDownloadedSongs.isEmpty()) return null
    val downloadedIds = com.songguomusic.app.ui.screens.playlist.mergeLocalPlaylistSongsById(
        mediaStoreSongs = emptyList(),
        completedDownloadedSongs = completedDownloadedSongs,
    ).keys
    val safCounts = readableLocalPlaylistCounts(downloadedIds, favorites, memberships)
        .filterValues { it > 0 }
    return safCounts.takeIf { it.isNotEmpty() }?.let {
        LocalStagePlaylistCounts(counts = it, mediaStoreReadable = false)
    }
}

internal fun observeLocalStagePlaylistCounts(
    canReadMediaStore: () -> Boolean,
    mediaStoreSongs: Flow<Result<List<Song>>>,
    completedDownloadedSongs: Flow<List<Song>>,
    favorites: Flow<Set<Long>>,
    memberships: Flow<List<PlaylistSongEntity>>,
): Flow<LocalStagePlaylistCounts?> = combine(
    mediaStoreSongs,
    completedDownloadedSongs,
    favorites,
    memberships,
) { result, downloaded, favs, members ->
    resolveLocalStagePlaylistCounts(
        mediaStoreResult = result,
        completedDownloadedSongs = downloaded,
        favorites = favs,
        memberships = members,
        canReadMediaStore = canReadMediaStore(),
    )
}

data class StagePlaylistDetail(
    val playlist: ImmersivePlaylist,
    val songs: List<Song> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
) {
    val countLabel: String get() = when {
        loading -> "正在读取歌曲…"
        else -> "${songs.size} 首"
    }
}

// Consume one policy snapshot. Combining independent session, enabled and VIP flows can
// transiently give a new credential the rights of the previous one.
internal fun effectiveNeteaseAnalysisScope(
    primary: EmilyAnalysisSourceScope, policy: DedicatedPlaybackPolicyKey,
): EmilyAnalysisSourceScope = with(policy) {
    if (!hasActiveDedicatedAccount) return primary
    val rights = "dedicated:$vipType:$svipKnown:$svipActive:$svipExpireTime"
    val stamp = analysisScopeDigest("dedicated", userId.toString(), cookieFingerprint, rights)
    analysisSourceScope("NETEASE", stamp, userId?.takeIf { it > 0 }?.toString(),
        loggedIn = true, rightsKnown = svipKnown == true && vipType != null && vipType >= 0,
        rightsTag = rights, rightsDeadlineMs = if (svipActive == true) svipExpireTime ?: 0L else Long.MAX_VALUE)
}

internal fun effectiveQishuiAnalysisScope(
    primary: EmilyAnalysisSourceScope, policy: QishuiDedicatedPlaybackPolicyKey,
): EmilyAnalysisSourceScope = with(policy) {
    if (!hasActiveDedicatedAccount) return primary
    val rights = "dedicated:$vipKnown:$vipType:$vipExpireTime"
    val stamp = analysisScopeDigest("dedicated", userId, cookieFingerprint, rights)
    analysisSourceScope("QISHUI", stamp, userId, loggedIn = true,
        rightsKnown = vipKnown == true && vipType != null && vipType in 0..2, rightsTag = rights,
        rightsDeadlineMs = vipExpireTime?.takeIf { it > 0 } ?: Long.MAX_VALUE)
}

internal fun effectiveQqAnalysisScope(
    primary: EmilyAnalysisSourceScope, policy: QqDedicatedPlaybackPolicyKey,
): EmilyAnalysisSourceScope = with(policy) {
    if (!hasActiveDedicatedAccount) return primary
    val rights = "dedicated:$vipKnown:$vipType"
    val stamp = analysisScopeDigest("dedicated", userId, cookieFingerprint, rights)
    analysisSourceScope("QQ", stamp, userId, loggedIn = true,
        rightsKnown = vipKnown == true && vipType != null && vipType in 0..2, rightsTag = rights,
        rightsDeadlineMs = Long.MAX_VALUE)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ImmersiveViewModel @Inject constructor(
    private val player: PlayerController,
    private val lyricsRepository: LyricsRepository,
    private val local: PlaylistRepository,
    private val music: MusicRepository,
    private val downloadRepository: SongDownloadRepository,
    private val netease: NeteaseAccountRepository,
    private val neteasePlayback: NeteasePlaybackAccountRepository,
    private val qishuiPlayback: QishuiPlaybackAccountRepository,
    private val qqPlayback: QqPlaybackAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val plugins: PluginAppRepository,
    mineLayout: MineLayoutRepository,
    private val settings: SettingsRepository,
    internal val emilyHttpClient: okhttp3.OkHttpClient,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _shelfPreference = MutableStateFlow<Boolean?>(null)
    val shelfPreference = _shelfPreference.asStateFlow()
    init {
        viewModelScope.launch {
            val saved = settings.immersiveShelfOpen.first()
            if (_shelfPreference.value == null) _shelfPreference.value = saved
        }
    }

    fun setShelfPreference(open: Boolean) {
        _shelfPreference.value = open
        viewModelScope.launch { settings.setImmersiveShelfOpen(open) }
    }
    val queueSource = player.queueSource
    val queuePlaylistKey = player.queuePlaylistKey
    val song = player.currentSong
    val playing = player.isPlaying
    val position = player.positionMs
    val queue = player.queue
    val playbackError = player.playbackError
    val neteaseSvipActive: StateFlow<Boolean?> = neteasePlayback.effectiveNeteaseSvipActive
    val features = player.spectrumProcessor.energyFeatures
    // Read-only adapters: the Emily presentation never creates or controls a player.
    internal val emilyPlayer get() = player.player
    internal val emilySpectrum get() = player.spectrumProcessor
    private fun neteaseAnalysisStamp(prefs: Preferences): String? =
        prefs[stringPreferencesKey("cookie_ciphertext")]?.takeIf(String::isNotBlank)?.let { encrypted ->
            analysisScopeDigest(encrypted, prefs[stringPreferencesKey("profile_json")])
        }
    private fun platformAnalysisKey(source: MusicSource) = stringPreferencesKey(when (source) {
        MusicSource.QQ -> "qq_cookie_encrypted"
        MusicSource.KUGOU -> "kugou_cookie_encrypted"
        MusicSource.QISHUI -> "qishui_cookie_encrypted"
        MusicSource.BODIAN -> "bodian_cookie_encrypted"
        else -> error("Unsupported analysis source")
    })
    private fun platformAnalysisStamp(prefs: Preferences, source: MusicSource): String? =
        prefs[platformAnalysisKey(source)]?.takeIf(String::isNotBlank)?.let { analysisScopeDigest(it) }
    private val neteaseAnalysisScope = fencedAnalysisScopes("NETEASE",
        context.neteaseAuthStore.data.map(::neteaseAnalysisStamp), { netease.session },
        { neteaseAnalysisStamp(context.neteaseAuthStore.data.first()) }) { session, stamp ->
        val profile = session?.profile
        val deadline = if (profile?.svipActive == true) profile.svipExpireTime.takeIf { it > 0 } ?: 0L else Long.MAX_VALUE
        analysisSourceScope("NETEASE", stamp, profile?.userId?.takeIf { it > 0 }?.toString(),
            loggedIn = !session?.cookie.isNullOrBlank(), rightsKnown = profile?.svipKnown == true && profile.vipType >= 0,
            rightsTag = "${profile?.vipType}:${profile?.svipKnown}:${profile?.svipActive}:${profile?.svipExpireTime}",
            rightsDeadlineMs = deadline)
    }
    private fun platformAnalysisScope(source: MusicSource) = fencedAnalysisScopes(source.name,
        context.platformAccountStore.data.map { platformAnalysisStamp(it, source) }, { platforms.session(source) },
        { platformAnalysisStamp(context.platformAccountStore.data.first(), source) }) { session, stamp ->
        analysisSourceScope(source.name, stamp, session?.userId,
            loggedIn = session?.loggedIn == true && session.source == source,
            rightsKnown = session?.vipKnown == true && session.vipType >= 0,
            rightsTag = "${session?.vipKnown}:${session?.vipType}:${session?.writeReady}")
    }
    // Optional analysis identity only. Store/session failures cannot alter the original player/catalog.
    private val effectiveNeteaseAnalysisScope = combine(neteaseAnalysisScope, neteasePlayback.policy) { primary, policy ->
        effectiveNeteaseAnalysisScope(primary, policy)
    }.distinctUntilChanged()
    private val effectiveQishuiAnalysisScope = combine(
        platformAnalysisScope(MusicSource.QISHUI), qishuiPlayback.policy,
    ) { primary, policy -> effectiveQishuiAnalysisScope(primary, policy) }.distinctUntilChanged()
    private val effectiveQqAnalysisScope = combine(
        platformAnalysisScope(MusicSource.QQ), qqPlayback.policy,
    ) { primary, policy -> effectiveQqAnalysisScope(primary, policy) }.distinctUntilChanged()
    private val analysisAuthorityTracker = EmilyAnalysisAuthorityTracker()
    internal val emilyAnalysisAuthority = combine(effectiveNeteaseAnalysisScope,
        platformAnalysisScope(MusicSource.KUGOU), effectiveQqAnalysisScope,
        effectiveQishuiAnalysisScope, platformAnalysisScope(MusicSource.BODIAN)) { n, k, q, s, b ->
        analysisAuthorityTracker.update(listOf(n, k, q, s, b))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L),
        com.songguomusic.app.visual.emily.EmilyAnalysisAuthority(
            com.songguomusic.app.visual.emily.EmilyAnalysisAuthority.nextEpoch(), emptySet()))
    /** A confirmed song/clock can outlive the timeline and remain valid while its URL is resolving. */
    internal fun emilyPausedVisualSnapshot(expectedSongKey: String): EmilyPausedVisualSnapshot? {
        val current = player.currentSong.value
        return confirmedEmilyPausedVisualSnapshot(
            currentSongKey = current?.stableKey,
            expectedSongKey = expectedSongKey,
            positionMs = player.positionMs.value,
            durationMs = player.durationMs.value.takeIf { it > 0L } ?: current?.durationMs ?: 0L,
            controllerPlayIntent = player.isPlaying.value,
        )
    }
    val emilySettings = settings.emilyVisualSettings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L),
        com.songguomusic.app.data.prefs.EmilyVisualSettings())
    private val active = MutableStateFlow(false)
    private val foreground = MutableStateFlow(false)
    private val stageVisited = MutableStateFlow(false)
    private val shelf = MutableStateFlow(false)
    val lyricsLoading = MutableStateFlow(true)
    val lyrics = active
        .flatMapLatest { enabled ->
            if (!enabled) {
                lyricsLoading.value = false
                flowOf(null)
            } else {
                song.distinctPlaybackLyricsRequests().flatMapLatest { current ->
                    flow<LyricDocument?> {
                        emit(null)
                        lyricsLoading.value = current != null
                        try {
                            if (current != null) emit(loadLyricsWithSingleRetry(current.source) {
                                lyricsRepository.loadLyrics(
                                    current,
                                    preserveEmptyCues = true,
                                    includeWordTimings = true,
                                    preferNativeWordLines = true,
                                )
                            })
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { emit(null) }
                        finally { lyricsLoading.value = false }
                    }
                }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    val translation = settings.showLyricsTranslation.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), true)
    val lyricOffset = settings.lyricsOffsetMs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0L)
    private val accounts = combine(netease.session, platforms.session(MusicSource.KUGOU),
        platforms.session(MusicSource.QQ), platforms.session(MusicSource.QISHUI),
        platforms.session(MusicSource.BODIAN)) { n, k, q, s, b ->
        buildMap {
            n?.let { put(MusicSource.NETEASE, StageCatalogAccount(it.profile.userId.toString())) }
            listOfNotNull(k, q, s, b).filter { it.loggedIn && it.userId.isNotBlank() }.forEach { session ->
                val generation = session.credentialGeneration.takeIf { session.source == MusicSource.QISHUI }
                if (generation == null || generation.isNotBlank()) {
                    put(session.source, StageCatalogAccount(session.userId, generation))
                }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    private data class StageBrowsingSelection(val key: String?)
    private val browsingSelection = mineLayout.sourceSwitcherSelection
        .map(::StageBrowsingSelection).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val selectedSource = browsingSelection.map { it?.key }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)
    private val localCounts = combine(active, shelf, browsingSelection, foreground) { visible, open, selection, inForeground ->
        visible && open && inForeground && selection != null && (selection.key == null || browsingBuiltinSource(selection.key) == MusicSource.LOCAL)
    }.distinctUntilChanged().flatMapLatest { needed ->
        if (!needed) return@flatMapLatest flowOf(null)
        viewModelScope.launch { runCatching { downloadRepository.refreshCompletedFileAvailability() } }
        observeLocalStagePlaylistCounts(
            canReadMediaStore = { music.canReadSongs },
            mediaStoreSongs = if (music.canReadSongs) music.observeSongs() else flowOf(Result.failure(SecurityException())),
            completedDownloadedSongs = downloadRepository.completedPlayableSongs,
            favorites = local.favoriteIdsForUi,
            memberships = local.playlistMemberships,
        ).onStart { emit(null) }
    }.flowOn(Dispatchers.Default)
    private val localCatalog = combine(local.playlists, localCounts) { lists, counts ->
        fun subtitle(id: Long, fallback: String) = counts?.countFor(id)?.let { "$it 首" } ?: fallback
        listOf(ImmersivePlaylist("local:$FAVORITES_PLAYLIST_ID", "我喜欢的音乐", subtitle(FAVORITES_PLAYLIST_ID, "本地收藏"),
            localId = FAVORITES_PLAYLIST_ID, source = MusicSource.LOCAL)) + lists.map {
            ImmersivePlaylist("local:${it.id}", it.name, subtitle(it.id, "本地歌单"), localId = it.id, source = MusicSource.LOCAL)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    private val remoteCatalog = MutableStateFlow<Map<MusicSource, CachedStageCatalog>>(emptyMap())
    private val pluginCatalog = MutableStateFlow<CachedPluginCatalog?>(null)
    private val storedCatalog = combine(accounts, localCatalog, remoteCatalog) { users, localLists, remote ->
        localLists + StageOnlineSources.flatMap { source ->
            remote[source]?.takeIf { it.account == users[source] }?.playlists.orEmpty()
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    val catalog = combine(storedCatalog, pluginCatalog, browsingSelection, plugins.activeSource, mineLayout.playlistOrder) {
            lists, cachedPlugin, selected, livePlugin, order ->
        val visible = when {
            selected == null -> emptyList()
            browsingPluginId(selected.key) != null -> cachedPlugin
                ?.takeIf { it.matches(livePlugin) && "plugin:${livePlugin?.id}" == selected.key }
                ?.playlists.orEmpty()
            else -> filterStagePlaylists(lists, selected.key)
        }
        orderStagePlaylists(visible, order)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    private val stageArtworkCache = StageArtworkCache<Bitmap>(isUsable = { !it.isRecycled && it.width > 0 && it.height > 0 })
    internal val stageArtwork = stageArtworkCache.entries
    val catalogLoading = MutableStateFlow(false)
    val catalogRestored = MutableStateFlow(false)
    val detail = MutableStateFlow<StagePlaylistDetail?>(null)
    private var detailJob: Job? = null
    private var detailGeneration = 0L

    init {
        // Restore confirmed repository snapshots only once Immersive has been entered,
        // avoiding unnecessary multi-platform disk reads on Home cold startup.
        viewModelScope.launch {
            stageVisited.first { it }
            accounts.collectLatest { users ->
                catalogRestored.value = false
                remoteCatalog.update { cache -> cache.filter { (source, entry) -> entry.account == users[source] } }
                try {
                    coroutineScope {
                        users.forEach { (source, account) -> launch {
                            catalogRead {
                                if (source == MusicSource.NETEASE) netease.restoreCachedPlaylists()
                                else platforms.restoreCachedPlaylists(source)
                                val cached = if (source == MusicSource.NETEASE)
                                    netease.playlistCatalog.value.map { neteasePlaylist(it, account.owner) }
                                else stagePlatformPlaylists(source, platforms.playlistCatalog.value[source].orEmpty(), account)
                                if (accounts.value[source] == account) remoteCatalog.update { existing ->
                                    if (existing[source]?.account == account) existing
                                    else existing + (source to CachedStageCatalog(account, 0L, cached))
                                }
                            }
                        } }
                    }
                } finally { catalogRestored.value = true }
            }
        }
        viewModelScope.launch {
            // The retained background still uses its original real energy response.
            // Emily's independent PCM lease feeds its own unchanged WebAudio DSP.
            combine(active, foreground, stageVisited, playing) { a, visible, visited, running -> a && visible && visited && running }
                .distinctUntilChanged().collect { player.spectrumProcessor.setAnalysisEnabled(it) }
        }
        viewModelScope.launch {
            combine(active, shelf, accounts, browsingSelection, plugins.activeSource) { a, s, users, selected, plugin ->
                CatalogRequest(a, s, users, selected, plugin)
            }.collectLatest { request ->
                remoteCatalog.update { cached -> cached.filter { (source, entry) -> entry.account == request.users[source] } }
                if (!request.active) {
                    catalogLoading.value = false
                    closeDetail()
                    return@collectLatest
                }
                // Hidden shelves retain account-bound metadata. Do not reconstruct every card on toggle.
                if (!request.shelfOpen) {
                    catalogLoading.value = false
                    return@collectLatest
                }
                val selection = request.selected ?: return@collectLatest
                val pluginId = browsingPluginId(selection.key)
                if (pluginId != null) {
                    val source = request.plugin?.takeIf { it.id == pluginId }
                    if (source != null) {
                        catalogLoading.value = pluginCatalog.value?.matches(source) != true
                        try {
                            catalogRead {
                                val list = plugins.playlistDirectory(source).map { platformPlaylist(it, source.scope) }
                                if (browsingSelection.value == selection && source == plugins.activeSource.value) {
                                    pluginCatalog.value = CachedPluginCatalog(source, list)
                                }
                            }
                        } finally { catalogLoading.value = false }
                    } else catalogLoading.value = false
                    return@collectLatest
                }
                val builtin = browsingBuiltinSource(selection.key)
                val refresh = StageOnlineSources.filter { source ->
                    (builtin == null || source == builtin) && source in request.users &&
                        stageCatalogNeedsRefresh(SystemClock.elapsedRealtime(), remoteCatalog.value[source]?.loadedAtMs)
                }
                catalogLoading.value = refresh.isNotEmpty()
                try {
                    coroutineScope { refresh.forEach { source -> launch {
                        val account = request.users.getValue(source)
                        catalogRead {
                            val loaded = if (source == MusicSource.NETEASE) {
                                netease.restoreCachedPlaylists()
                                netease.loadPlaylists().map { neteasePlaylist(it, account.owner) }
                            } else {
                                platforms.restoreCachedPlaylists(source)
                                stagePlatformPlaylists(source, platforms.loadPlaylists(source), account)
                            }
                            if (accounts.value[source] == account) {
                                remoteCatalog.update { it + (source to CachedStageCatalog(account, SystemClock.elapsedRealtime(), loaded)) }
                            }
                        }
                    } } }
                } finally { catalogLoading.value = false }
            }
        }
        // Repository rename/delete/favorite updates remain authoritative while the shelf is hidden.
        viewModelScope.launch {
            combine(netease.playlistCatalog, platforms.playlistCatalog, accounts) { n, p, users -> Triple(n, p, users) }
                .collect { (n, p, users) ->
                    remoteCatalog.update { cache -> cache.mapValues { (source, entry) ->
                        if (entry.account != users[source]) entry else entry.copy(playlists =
                            if (source == MusicSource.NETEASE) n.map { neteasePlaylist(it, entry.account.owner) }
                            else stagePlatformPlaylists(source, p[source].orEmpty(), entry.account))
                    } }
                }
        }
        viewModelScope.launch {
            catalog.collect {
                detail.value?.playlist?.let { if (!isCurrentPlaylist(it)) closeDetail() }
            }
        }
        viewModelScope.launch {
            merge(accounts.map { Unit }, localCatalog.map { Unit }, remoteCatalog.map { Unit },
                browsingSelection.map { Unit }, pluginCatalog.map { Unit }, plugins.activeSource.map { Unit }, netease.playlistCatalog.map { Unit },
                platforms.playlistCatalog.map { Unit }).collect { stageArtworkCache.retain(::isCurrentStageArtwork) }
        }
    }

    private fun neteasePlaylist(item: com.songguomusic.app.data.remote.RemotePlaylist, accountId: String) =
        ImmersivePlaylist("netease:$accountId:${item.id}", item.name, "${item.trackCount} 首", item.coverUrl,
            neteaseId = item.id, source = MusicSource.NETEASE)

    private fun stagePlatformPlaylists(source: MusicSource, rows: List<PlatformPlaylist>, account: StageCatalogAccount) =
        rows.filter { it.source == source && account.accepts(it) }.map { platformPlaylist(it, account.owner) }

    private fun platformPlaylist(item: PlatformPlaylist, accountId: String): ImmersivePlaylist {
        val scope = if (item.source == MusicSource.QISHUI) "$accountId:${item.platformData[QISHUI_DIRECTORY_GENERATION]}" else accountId
        val subtitle = if (item.source == MusicSource.QISHUI) item.qishuiDetailCountLabel()
            else "${item.trackCount} 首"
        return ImmersivePlaylist("${item.source.name}:$scope:${item.id}", item.name, subtitle,
            item.artworkUrl, platform = item, source = item.source)
    }

    private fun currentPluginPlaylists(selection: String?): List<ImmersivePlaylist> {
        val plugin = plugins.activeSource.value ?: return emptyList()
        if (browsingPluginId(selection) != plugin.id) return emptyList()
        return pluginCatalog.value?.takeIf { it.matches(plugin) }?.playlists.orEmpty()
    }

    private fun isCurrentPlaylist(item: ImmersivePlaylist): Boolean {
        val selected = browsingSelection.value ?: return false
        val source = item.source ?: return false
        if (selected.key != null && selected.key != item.sourceKey) return false
        return when (source) {
            MusicSource.PLUGIN -> currentPluginPlaylists(selected.key).any { it.key == item.key }
            MusicSource.LOCAL -> localCatalog.value.any { it.key == item.key }
            else -> remoteCatalog.value[source]?.takeIf { it.account == accounts.value[source] }
                ?.playlists?.any { it.key == item.key && it.source == source } == true
        }
    }

    // Validate reads and late completions against current typed account/catalog state. The
    // combined display catalog can briefly lag an account or cover-address change.
    private fun currentStageArtworkPlaylist(key: String): ImmersivePlaylist? {
        val selection = browsingSelection.value ?: return null
        if (browsingPluginId(selection.key) != null) return currentPluginPlaylists(selection.key).firstOrNull { it.key == key }
        val selected = browsingBuiltinSource(selection.key)
        if (selected == null || selected == MusicSource.LOCAL) {
            localCatalog.value.firstOrNull { it.key == key && it.source == MusicSource.LOCAL }?.let { return it }
        }
        for (source in StageOnlineSources) {
            if (selected != null && selected != source) continue
            val current = remoteCatalog.value[source]?.takeIf { it.account == accounts.value[source] } ?: continue
            val confirmed = current.playlists.firstOrNull { it.key == key && it.source == source } ?: continue
            // Repository metadata is authoritative even before the combined display list updates.
            val latest = if (source == MusicSource.NETEASE)
                netease.playlistCatalog.value.firstOrNull { it.id == confirmed.neteaseId }?.let { neteasePlaylist(it, current.account.owner) }
            else platforms.playlistCatalog.value[source].orEmpty().firstOrNull {
                it.id == confirmed.platform?.id && it.source == source && current.account.accepts(it)
            }?.let { platformPlaylist(it, current.account.owner) }
            if (latest?.key == key) return latest
        }
        return null
    }

    private fun isCurrentStageArtwork(identity: StageArtworkIdentity): Boolean {
        val current = currentStageArtworkPlaylist(identity.playlistKey) ?: return false
        return identity.requestSize == StageArtworkRequestSize && current.artwork == identity.artworkUri
    }

    internal fun matchingStageArtwork(item: ImmersivePlaylist): Bitmap? =
        stageArtworkIdentity(item, currentStageArtworkPlaylist(item.key))?.let(stageArtworkCache::matching)

    internal fun retainStageArtworkWindow(window: List<ImmersivePlaylist>) {
        val identities = window.mapNotNull { stageArtworkIdentity(it, currentStageArtworkPlaylist(it.key)) }.toSet()
        stageArtworkCache.retain { it in identities && isCurrentStageArtwork(it) }
    }

    internal suspend fun loadStageCardArtwork(item: ImmersivePlaylist, load: suspend () -> Bitmap?) {
        val identity = stageArtworkIdentity(item, currentStageArtworkPlaylist(item.key)) ?: return
        stageArtworkCache.loadIfMissing(identity, ::isCurrentStageArtwork, load)
    }

    private suspend fun catalogRead(block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Retain the last confirmed catalog when an individual source cannot be read.
        }
    }

    fun setActive(value: Boolean) {
        active.value = value
        if (value) stageVisited.value = true
        updateAnalysis()
        if (!value) closeDetail()
    }
    fun setForeground(value: Boolean) {
        foreground.value = value
        updateAnalysis()
    }
    private fun updateAnalysis() {
        // Only run the PCM observer when Immersive is actively visible and playing;
        // covering with NowPlaying pauses PCM analysis so DSP offload and normal clock cadence resume.
        player.spectrumProcessor.setAnalysisEnabled(active.value && foreground.value && stageVisited.value && playing.value)
    }
    fun setShelfOpen(value: Boolean) {
        shelf.value = value
        if (!value) closeDetail()
    }
    fun openDetail(item: ImmersivePlaylist) {
        if (!active.value || !shelf.value || !isCurrentPlaylist(item)) return
        closeDetail()
        val generation = detailGeneration
        detail.value = StagePlaylistDetail(item)
        detailJob = viewModelScope.launch {
            try {
                val rows = when {
                    item.localId != null -> local.observeSongIds(item.localId).flatMapLatest { ids ->
                        if (ids.isEmpty()) flowOf(emptyList()) else {
                            val mediaStoreFlow = if (music.canReadSongs) {
                                music.observeSongs(checkMediaChanges = false)
                            } else {
                                flowOf(Result.failure(SecurityException()))
                            }
                            combine(
                                mediaStoreFlow,
                                downloadRepository.completedPlayableSongs,
                            ) { result, downloaded ->
                                resolveLocalStagePlaylistSongs(
                                    playlistSongIds = ids,
                                    mediaStoreResult = result,
                                    completedDownloadedSongs = downloaded,
                                    canReadMediaStore = music.canReadSongs,
                                )
                            }
                        }
                    }.flowOn(Dispatchers.Default)
                    item.neteaseId != null -> flowOf(netease.loadPlaylistSongs(item.neteaseId).second)
                    item.source == MusicSource.PLUGIN && item.platform != null -> flowOf(plugins.playlistSongs(item.platform))
                    item.platform != null -> flowOf(platforms.loadPlaylistSongs(item.platform).second)
                    else -> flowOf(emptyList())
                }
                rows.collect { songs ->
                    if (generation == detailGeneration && isCurrentPlaylist(item)) {
                        detail.value = StagePlaylistDetail(item, songs, loading = false)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (generation == detailGeneration && isCurrentPlaylist(item)) detail.value = StagePlaylistDetail(item, loading = false,
                    error = when {
                        item.source == MusicSource.QISHUI -> item.platform?.qishuiTrackListNote ?: "汽水歌单暂时无法读取，请重试"
                        e is SecurityException || item.localId != null && !music.canReadSongs -> "请先到音乐库允许读取本地音乐"
                        else -> "歌单暂时无法读取，请重试"
                    })
            }
        }
    }
    fun closeDetail() { detailGeneration++; detailJob?.cancel(); detailJob = null; detail.value = null }
    fun playDetail(current: StagePlaylistDetail, index: Int): Boolean {
        if (!active.value || !shelf.value || detail.value !== current) return false
        val row = current.songs.getOrNull(index) ?: return false
        if (!isCurrentPlaylist(current.playlist)) return false
        val list = current.playlist
        val started = if (row.source == MusicSource.QQ) {
            player.playQqQueueSelection(current.songs, index, list.title, list.libraryOrderKey, list.artwork)
        } else {
            player.playQueue(current.songs, index, source = list.title,
                playlistKey = list.libraryOrderKey, playlistArtworkUrl = list.artwork)
        }
        if (started) closeDetail()
        return started
    }
    override fun onCleared() { stageArtworkCache.clear(); player.spectrumProcessor.setAnalysisEnabled(false); super.onCleared() }

    private data class CatalogRequest(
        val active: Boolean,
        val shelfOpen: Boolean,
        val users: Map<MusicSource, StageCatalogAccount>,
        val selected: StageBrowsingSelection?,
        val plugin: PluginAppSource?,
    )
    private data class StageCatalogAccount(val owner: String, val generation: String? = null) {
        fun accepts(row: PlatformPlaylist) = row.source != MusicSource.QISHUI || row.belongsToQishuiLibrary(owner, generation)
    }
    private data class CachedStageCatalog(val account: StageCatalogAccount, val loadedAtMs: Long, val playlists: List<ImmersivePlaylist>)
    private data class CachedPluginCatalog(val source: PluginAppSource, val playlists: List<ImmersivePlaylist>) {
        fun matches(current: PluginAppSource?): Boolean = current != null && source.id == current.id &&
            source.scope == current.scope && source.contentHash == current.contentHash &&
            source.liveScopeForCache() == current.liveScopeForCache()
    }
}
