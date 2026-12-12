package com.songguomusic.app.ui.screens.mine

import android.util.Log
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.data.prefs.MineLayoutRepository
import com.songguomusic.app.data.prefs.MineModule
import com.songguomusic.app.data.prefs.DEFAULT_MUSIC_ACCOUNT_ORDER
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.KugouClientEdition
import com.songguomusic.app.data.remote.NeteaseSession
import com.songguomusic.app.data.remote.QrLoginResult
import com.songguomusic.app.data.remote.QrLoginTicket
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformQrLoginRepository
import com.songguomusic.app.data.remote.PlatformQrLoginResult
import com.songguomusic.app.data.remote.PlatformQrLoginTicket
import com.songguomusic.app.data.remote.PlatformQrLoginType
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.QishuiLibraryCollectionState
import com.songguomusic.app.data.remote.QishuiVerificationException
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.LibraryCategory
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.ui.VisibilityWorkGate
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject

internal data class PluginLibraryState(
    val sourceId: String = "",
    val scope: String = "",
    val category: LibraryCategory = LibraryCategory.CREATED,
    val entries: List<PlatformPlaylist> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val contentHash: String = "",
    val refreshState: MetadataRefreshState = MetadataRefreshState(),
)

internal data class RestoredLibraryBrowsingSource(val selection: String?)

@HiltViewModel
class MineViewModel @Inject constructor(
    private val playlistRepository: PlaylistRepository,
    private val musicRepository: MusicRepository,
    private val neteaseAccountRepository: NeteaseAccountRepository,
    private val mineLayoutRepository: MineLayoutRepository,
    private val platformAccountRepository: PlatformAccountRepository,
    private val platformQrLoginRepository: PlatformQrLoginRepository,
    private val pluginAppRepository: PluginAppRepository,
) : ViewModel() {

    private enum class AccountWork(val catalog: MusicSource? = null, val profile: MusicSource? = null) {
        NETEASE_SESSION, NETEASE_PLAYLISTS(catalog = MusicSource.NETEASE), NETEASE_LIKES,
        QQ_PLAYLISTS(catalog = MusicSource.QQ), KUGOU_PLAYLISTS(catalog = MusicSource.KUGOU),
        QISHUI_PLAYLISTS(catalog = MusicSource.QISHUI), QISHUI_COLLECTION(catalog = MusicSource.QISHUI),
        BODIAN_PLAYLISTS(catalog = MusicSource.BODIAN),
        QQ_PROFILE(profile = MusicSource.QQ),
        KUGOU_PROFILE(profile = MusicSource.KUGOU), QISHUI_PROFILE(profile = MusicSource.QISHUI),
        BODIAN_PROFILE(profile = MusicSource.BODIAN),
    }

    private val visibilityWork = VisibilityWorkGate<AccountWork>()
    private var libraryPageActive = false
    private var accountSurfaceActive = false
    private val platformRefreshJobs = mutableMapOf<MusicSource, Job>()
    private val platformProfileJobs = mutableMapOf<MusicSource, Job>()
    private var qishuiCollectionJob: Job? = null
    private val platformRefreshGenerations = mutableMapOf<MusicSource, Long>()
    private var cloudRefreshGeneration = 0L
    private var neteaseValidationJob: Job? = null
    private var neteaseLikesJob: Job? = null
    private var pluginLibraryJob: Job? = null
    private var pluginLibraryGeneration = 0L
    private var pluginLibraryLoadedAt = 0L
    private val pluginCategories = mutableMapOf<String, LibraryCategory>()
    private val mutablePluginCategory = MutableStateFlow(LibraryCategory.CREATED)
    internal val pluginCategory: StateFlow<LibraryCategory> = mutablePluginCategory
    private val mutablePluginLibraryState = MutableStateFlow(PluginLibraryState())
    internal val pluginLibraryState: StateFlow<PluginLibraryState> = mutablePluginLibraryState
    val activePluginSource = pluginAppRepository.activeSource
    internal val browsingSourceSelection = mineLayoutRepository.sourceSwitcherSelection
        .map(::RestoredLibraryBrowsingSource)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val catalogRefreshStates: StateFlow<Map<MusicSource, MetadataRefreshState>> = combine(
        neteaseAccountRepository.catalogRefreshState,
        platformAccountRepository.catalogRefreshState(MusicSource.QQ),
        platformAccountRepository.catalogRefreshState(MusicSource.KUGOU),
        platformAccountRepository.catalogRefreshState(MusicSource.QISHUI),
        platformAccountRepository.catalogRefreshState(MusicSource.BODIAN),
    ) { netease, qq, kugou, qishui, bodian ->
        mapOf(MusicSource.NETEASE to netease, MusicSource.QQ to qq,
            MusicSource.KUGOU to kugou, MusicSource.QISHUI to qishui, MusicSource.BODIAN to bodian)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000L), emptyMap())

    val playlists: StateFlow<List<PlaylistEntity>> = playlistRepository.playlists
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val mutableLocalMusic = MutableStateFlow(LocalMusicReadState())
    internal val localMusic: StateFlow<LocalMusicReadState> = mutableLocalMusic
    private var localMusicJob: Job? = null
    internal val localPlaylistSongCounts: StateFlow<LocalPlaylistCounts?> = combine(
        localMusic.map { it.directory }.distinctUntilChanged(),
        playlistRepository.favoriteIdsForUi,
        playlistRepository.playlistMemberships,
    ) { directory, favorites, memberships ->
        directory?.let { LocalPlaylistCounts(it, readableLocalPlaylistCounts(it.songIds, favorites, memberships)) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val neteaseSession: StateFlow<NeteaseSession?> = neteaseAccountRepository.session
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val neteasePlaylists = MutableStateFlow<List<RemotePlaylist>>(emptyList())
    private val mutableAccountOrder = MutableStateFlow(DEFAULT_MUSIC_ACCOUNT_ORDER)
    val accountOrder: StateFlow<List<MineModule>> = mutableAccountOrder
    private val mutablePlaylistOrder = MutableStateFlow<List<String>>(emptyList())
    val playlistOrder: StateFlow<List<String>> = mutablePlaylistOrder
    val cloudLoading = MutableStateFlow(false)
    val loginTicket = MutableStateFlow<QrLoginTicket?>(null)
    val loginStatus = MutableStateFlow("")
    val platformQrTicket = MutableStateFlow<PlatformQrLoginTicket?>(null)
    val platformQrStatus = MutableStateFlow("")
    internal val qishuiVerification = platformQrLoginRepository.qishuiVerification
    internal val qishuiQrRetryRequired = MutableStateFlow(false)
    val platformPlaylists = MutableStateFlow<Map<MusicSource, List<PlatformPlaylist>>>(emptyMap())
    val platformPlaylistLoading = MutableStateFlow<Set<MusicSource>>(emptySet())
    val notice = MutableStateFlow<String?>(null)
    val qqSession: StateFlow<PlatformSession?> = platformAccountRepository.session(MusicSource.QQ)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val kugouSession: StateFlow<PlatformSession?> = platformAccountRepository.session(MusicSource.KUGOU)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val savedKugouEditions = platformAccountRepository.savedKugouEditions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000L), emptySet())
    private val _savedKugouStatus = MutableStateFlow("")
    val savedKugouStatus: StateFlow<String> = _savedKugouStatus
    private var savedKugouJob: Job? = null
    val qishuiSession: StateFlow<PlatformSession?> = platformAccountRepository.session(MusicSource.QISHUI)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val bodianSession: StateFlow<PlatformSession?> = platformAccountRepository.session(MusicSource.BODIAN)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    internal val qishuiLibraryCollection: StateFlow<QishuiLibraryCollectionState?> = platformAccountRepository.qishuiLibraryCollection
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(60_000L), null)
    private var loginPollingJob: Job? = null
    private var platformQrPollingJob: Job? = null
    private var cloudRefreshJob: Job? = null
    private var playlistOrderSaveJob: Job? = null

    init {
        viewModelScope.launch { browsingSourceSelection.collect { updateAccountVisibility() } }
        viewModelScope.launch {
            var previousIdentity: Triple<String, String, String>? = null
            activePluginSource.collectLatest { source ->
                val identity = source?.let { Triple(it.id, it.scope, it.contentHash) }
                if (identity != previousIdentity) {
                    pluginLibraryJob?.cancel()
                    pluginLibraryGeneration += 1L
                    pluginLibraryLoadedAt = 0L
                    mutablePluginCategory.value = source?.let { pluginCategories[it.id] } ?: LibraryCategory.CREATED
                    mutablePluginLibraryState.value = PluginLibraryState()
                    previousIdentity = identity
                }
                updateAccountVisibility()
                if (libraryPageActive) loadPluginLibrary()
            }
        }
        viewModelScope.launch {
            pluginAppRepository.snapshotChanges.collect { change ->
                val source = activePluginSource.value ?: return@collect
                val category = mutablePluginCategory.value
                if (!pluginAppRepository.isCurrent(change) || change.pluginId != source.id ||
                    change.contentHash != source.contentHash || change.method != "playlists" ||
                    change.accountScope != null && change.accountScope != source.scope ||
                    category !in listOf(LibraryCategory.CREATED, LibraryCategory.COLLECTED)) return@collect
                mutablePluginLibraryState.update { previous ->
                    if (previous.sourceId == source.id && previous.scope == source.scope &&
                        previous.contentHash == source.contentHash && previous.category == category) {
                        previous.copy(loading = change.state.isRefreshing, error = change.state.errorMessage,
                            refreshState = change.state)
                    } else previous
                }
                if (change.contentUpdated) {
                    pluginLibraryLoadedAt = 0L
                    if (libraryPageActive) loadPluginLibrary(force = false)
                }
            }
        }
        viewModelScope.launch {
            pluginAppRepository.contentChanges.collectLatest { pluginId ->
                if (activePluginSource.value?.id == pluginId) {
                    pluginLibraryLoadedAt = 0L
                    if (libraryPageActive) loadPluginLibrary(force = true)
                }
            }
        }
        viewModelScope.launch {
            mutableAccountOrder.value = mineLayoutRepository.accountOrder.first()
        }
        viewModelScope.launch {
            mutablePlaylistOrder.value = mineLayoutRepository.playlistOrder.first()
        }
        viewModelScope.launch {
            neteaseAccountRepository.playlistCatalog.collectLatest { cached ->
                if (neteaseSession.value != null || cached.isEmpty()) neteasePlaylists.value = cached
            }
        }
        viewModelScope.launch {
            platformAccountRepository.playlistCatalog.collectLatest { cached ->
                platformPlaylists.value = cached
            }
        }
        viewModelScope.launch {
            // Updating a nickname/VIP field is not a new account. Those profile emissions used
            // to restart catalogue and favorite requests while the hidden page was composing.
            neteaseSession.map { it?.profile?.userId }.distinctUntilChanged().collectLatest { accountId ->
                cloudRefreshJob?.cancel()
                neteaseValidationJob?.cancel()
                neteaseLikesJob?.cancel()
                listOf(AccountWork.NETEASE_SESSION, AccountWork.NETEASE_PLAYLISTS, AccountWork.NETEASE_LIKES)
                    .forEach(visibilityWork::cancel)
                if (accountId == null) {
                    neteasePlaylists.value = emptyList()
                } else {
                    // Disk restoration is allowed while precomposed, but must not enqueue HTTP.
                    runCatching { neteaseAccountRepository.restoreCachedPlaylists() }
                        .onFailure { if (it is CancellationException) throw it }
                    requestAccountWork(AccountWork.NETEASE_SESSION)
                    requestAccountWork(AccountWork.NETEASE_PLAYLISTS)
                    requestAccountWork(AccountWork.NETEASE_LIKES)
                }
            }
        }
        viewModelScope.launch {
            neteaseAccountRepository.libraryRevision.drop(1).collectLatest {
                if (neteaseSession.value != null) requestAccountWork(AccountWork.NETEASE_PLAYLISTS)
            }
        }
        viewModelScope.launch {
            platformAccountRepository.playlistMutations.collectLatest { mutation ->
                if (mutation.source == MusicSource.PLUGIN) return@collectLatest
                runCatching {
                    platformAccountRepository.cachedPlaylists(mutation.source).ifEmpty {
                        platformAccountRepository.loadPlaylists(mutation.source)
                    }
                }
                    .onSuccess { updated ->
                        platformPlaylists.value = platformPlaylists.value + (mutation.source to updated)
                    }
            }
        }
        viewModelScope.launch {
            qishuiSession.map { session -> session?.takeIf { it.hasQishuiLibraryIdentity() }?.let {
                it.userId to it.credentialGeneration
            } }.distinctUntilChanged().collectLatest { identity ->
                qishuiCollectionJob?.cancel()
                visibilityWork.cancel(AccountWork.QISHUI_COLLECTION)
                if (identity != null) {
                    runCatching { platformAccountRepository.restoreQishuiLibraryCollection() }
                        .onFailure { if (it is CancellationException) throw it }
                    requestAccountWork(AccountWork.QISHUI_COLLECTION)
                }
            }
        }
        listOf(
            MusicSource.QQ to qqSession,
            MusicSource.KUGOU to kugouSession,
            MusicSource.QISHUI to qishuiSession,
            MusicSource.BODIAN to bodianSession,
        ).forEach { (source, sessionFlow) ->
            viewModelScope.launch {
                sessionFlow.map { session -> session?.takeIf(PlatformSession::loggedIn)?.let {
                    if (source == MusicSource.QISHUI) it.credentialGeneration else it.userId
                } }.distinctUntilChanged().collectLatest { identity ->
                        platformRefreshJobs[source]?.cancel()
                        platformProfileJobs[source]?.cancel()
                        val work = platformAccountWork(source)
                        val profile = AccountWork.entries.first { it.profile == source }
                        visibilityWork.cancel(work)
                        visibilityWork.cancel(profile)
                        if (identity == null) {
                            if (source != MusicSource.QISHUI) platformPlaylists.value = platformPlaylists.value - source
                        } else {
                            runCatching { platformAccountRepository.restoreCachedPlaylists(source) }
                                .onFailure { if (it is CancellationException) throw it }
                            requestAccountWork(profile)
                            requestAccountWork(work)
                        }
                    }
            }
        }
    }

    /** Called for the actual/entering pager page, never merely because it was precomposed. */
    fun setPageActive(active: Boolean) {
        libraryPageActive = active
        updateAccountVisibility()
        if (active) {
            loadPluginLibrary()
        } else {
            pluginLibraryJob?.cancel()
            pluginLibraryGeneration += 1L
            mutablePluginLibraryState.value = mutablePluginLibraryState.value.copy(loading = false)
        }
    }

    /** Home's account card and the library contribute independent visible surfaces. */
    fun setAccountSurfaceActive(active: Boolean) {
        accountSurfaceActive = active
        updateAccountVisibility()
    }

    private fun updateAccountVisibility() {
        val nativeLibraryVisible = libraryPageActive && activePluginSource.value == null
        val accountWorkVisible = nativeLibraryVisible || accountSurfaceActive
        val catalogs = automaticLibraryCatalogs(libraryPageActive, accountSurfaceActive, browsingSourceSelection.value)
        val ready = visibilityWork.setEligibility { work ->
            work.catalog?.let(catalogs::contains) ?: accountWorkVisible
        }
        ready.forEach(::runAccountWork)
    }

    internal fun selectPluginCategory(category: LibraryCategory, force: Boolean = false) {
        val source = activePluginSource.value ?: return
        pluginCategories[source.id] = category
        mutablePluginCategory.value = category
        loadPluginLibrary(force)
    }

    internal fun loadPluginLibrary(force: Boolean = false) {
        val source = activePluginSource.value ?: return
        if (!libraryPageActive) return
        val category = mutablePluginCategory.value
        val current = mutablePluginLibraryState.value
        val sameRequest = current.sourceId == source.id && current.scope == source.scope &&
            current.contentHash == source.contentHash && current.category == category
        if (!force && sameRequest && (current.loading ||
                (pluginLibraryLoadedAt > 0L && SystemClock.elapsedRealtime() - pluginLibraryLoadedAt < 60_000L))) return
        pluginLibraryJob?.cancel()
        val generation = ++pluginLibraryGeneration
        pluginLibraryLoadedAt = 0L
        mutablePluginLibraryState.value = PluginLibraryState(
            sourceId = source.id,
            scope = source.scope,
            category = category,
            entries = current.entries.takeIf { sameRequest }.orEmpty(),
            loading = true,
            contentHash = source.contentHash,
            refreshState = current.refreshState.takeIf { sameRequest }?.copy(isRefreshing = true, errorMessage = null)
                ?: MetadataRefreshState(isRefreshing = true),
        )
        pluginLibraryJob = viewModelScope.launch {
            try {
                val snapshot = pluginAppRepository.librarySnapshot(source, category, force)
                val entries = snapshot.value
                ensureActive()
                if (pluginLibraryRequestCurrent(source.id, source.scope, source.contentHash, category, generation)) {
                    val state = if (category in listOf(LibraryCategory.CREATED, LibraryCategory.COLLECTED))
                        pluginAppRepository.snapshotRefreshState(source, "playlists").let {
                            it.copy(updatedAtMs = snapshot.updatedAtMs,
                                isCached = it.isCached || it.updatedAtMs != snapshot.updatedAtMs)
                        } else MetadataRefreshState()
                    mutablePluginLibraryState.value = mutablePluginLibraryState.value.copy(entries = entries,
                        loading = state.isRefreshing, error = state.errorMessage, refreshState = state)
                    pluginLibraryLoadedAt = SystemClock.elapsedRealtime()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (pluginLibraryRequestCurrent(source.id, source.scope, source.contentHash, category, generation)) {
                    mutablePluginLibraryState.value = mutablePluginLibraryState.value.copy(
                        loading = false,
                        error = error.message ?: "${source.name}音乐库加载失败，点击刷新重试",
                        refreshState = mutablePluginLibraryState.value.refreshState.copy(isRefreshing = false,
                            errorMessage = error.message ?: "音乐库更新未完成"),
                    )
                }
            }
        }
    }

    private fun pluginLibraryRequestCurrent(
        pluginId: String,
        scope: String,
        contentHash: String,
        category: LibraryCategory,
        generation: Long,
    ): Boolean = libraryPageActive && generation == pluginLibraryGeneration &&
        activePluginSource.value?.let { it.id == pluginId && it.scope == scope && it.contentHash == contentHash } == true &&
        mutablePluginCategory.value == category

    private fun requestAccountWork(work: AccountWork) {
        visibilityWork.defer(work)
        updateAccountVisibility()
    }

    private fun runAccountWork(work: AccountWork) {
        when (work) {
            AccountWork.NETEASE_SESSION -> if (neteaseValidationJob?.isActive != true) {
                neteaseValidationJob = viewModelScope.launch {
                    runCatching { neteaseAccountRepository.validateStoredSession() }
                        .onFailure { if (it is CancellationException) throw it }
                }
            }
            AccountWork.NETEASE_PLAYLISTS -> refreshCloudPlaylists()
            AccountWork.NETEASE_LIKES -> if (neteaseLikesJob?.isActive != true) {
                neteaseLikesJob = viewModelScope.launch {
                    runCatching { neteaseAccountRepository.refreshLikedSongs() }
                        .onFailure { if (it is CancellationException) throw it }
                }
            }
            AccountWork.QQ_PLAYLISTS, AccountWork.KUGOU_PLAYLISTS, AccountWork.QISHUI_PLAYLISTS, AccountWork.BODIAN_PLAYLISTS ->
                refreshPlatformPlaylists(checkNotNull(work.catalog), forceRefresh = false, refreshProfile = false)
            AccountWork.QISHUI_COLLECTION -> refreshQishuiCollection(forceRefresh = false)
            AccountWork.QQ_PROFILE, AccountWork.KUGOU_PROFILE, AccountWork.QISHUI_PROFILE, AccountWork.BODIAN_PROFILE ->
                refreshPlatformProfile(checkNotNull(work.profile))
        }
    }

    private fun platformAccountWork(source: MusicSource): AccountWork = when (source) {
        MusicSource.QQ -> AccountWork.QQ_PLAYLISTS
        MusicSource.KUGOU -> AccountWork.KUGOU_PLAYLISTS
        MusicSource.QISHUI -> AccountWork.QISHUI_PLAYLISTS
        MusicSource.BODIAN -> AccountWork.BODIAN_PLAYLISTS
        else -> error("Unsupported account refresh source")
    }

    fun createPlaylist(source: MusicSource, name: String) {
        if (source == MusicSource.PLUGIN) {
            createPluginPlaylist(name)
            return
        }
        viewModelScope.launch {
            runCatching {
                when (source) {
                    MusicSource.LOCAL -> playlistRepository.createPlaylist(name)
                    MusicSource.NETEASE -> {
                        neteasePlaylists.value = neteaseAccountRepository.createPlaylist(name)
                    }
                    MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> {
                        val updated = platformAccountRepository.createPlaylist(source, name)
                        if (source != MusicSource.QISHUI) {
                            platformPlaylists.value = platformPlaylists.value + (source to updated)
                        }
                    }
                    MusicSource.SPOTIFY, MusicSource.PLUGIN -> {
                        error("${source.displayName}暂不支持在应用内创建歌单")
                    }
                }
            }.onSuccess {
                notice.value = if (source == MusicSource.LOCAL) {
                    "本地歌单已创建"
                } else {
                    "已在${source.displayName}创建歌单"
                }
            }.onFailure { error ->
                notice.value = error.message ?: "歌单创建失败，请稍后重试"
            }
        }
    }

    private fun createPluginPlaylist(name: String) {
        val source = activePluginSource.value ?: return
        viewModelScope.launch {
            try {
                pluginAppRepository.createPlaylist(source.id, name, expectedScope = source.scope)
                if (activePluginSource.value?.let { it.id == source.id && it.scope == source.scope } == true) {
                    selectPluginCategory(LibraryCategory.CREATED, force = true)
                }
                notice.value = "已在${source.name}创建歌单"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notice.value = error.message ?: "歌单创建失败，请稍后重试"
            }
        }
    }

    fun reportPlaylistCreationUnavailable(source: MusicSource) {
        notice.value = "${source.displayName}暂不支持在应用内创建歌单"
    }

    fun renamePlaylist(id: Long, name: String) {
        viewModelScope.launch { playlistRepository.renamePlaylist(id, name) }
    }

    fun deletePlaylist(id: Long) {
        viewModelScope.launch { playlistRepository.deletePlaylist(id) }
    }

    fun startNeteaseLogin() {
        loginPollingJob?.cancel()
        loginPollingJob = viewModelScope.launch {
            loginStatus.value = "正在生成二维码…"
            val ticket = runCatching { neteaseAccountRepository.createQrTicket() }
                .getOrElse {
                    loginStatus.value = "二维码生成失败，请检查网络"
                    return@launch
                }
            loginTicket.value = ticket
            loginStatus.value = "请使用网易云音乐扫码并确认"
            repeat(90) {
                delay(2_000)
                when (val result = runCatching { neteaseAccountRepository.checkQrLogin(ticket) }
                    .getOrElse { QrLoginResult.Failed("网络异常，正在重试…") }) {
                    QrLoginResult.Waiting -> loginStatus.value = "等待扫码…"
                    QrLoginResult.Scanned -> loginStatus.value = "已扫码，请在网易云音乐中确认"
                    QrLoginResult.Expired -> {
                        loginStatus.value = "二维码已过期，请刷新"
                        return@launch
                    }
                    is QrLoginResult.Success -> {
                        loginStatus.value = "登录成功"
                        loginTicket.value = null
                        notice.value = "已登录 ${result.profile.nickname}"
                        refreshCloudPlaylists()
                        return@launch
                    }
                    is QrLoginResult.Failed -> loginStatus.value = result.message
                }
            }
            loginStatus.value = "二维码已过期，请刷新"
        }
    }

    fun cancelNeteaseLogin() {
        loginPollingJob?.cancel()
        loginPollingJob = null
        loginTicket.value = null
        loginStatus.value = ""
    }

    fun clearSavedKugouStatus() {
        _savedKugouStatus.value = ""
    }

    fun useSavedKugouEdition(edition: KugouClientEdition, onSuccess: () -> Unit) {
        if (savedKugouJob?.isActive == true) return
        savedKugouJob = viewModelScope.launch {
            _savedKugouStatus.value = "正在切换…"
            try {
                platformAccountRepository.useSavedKugouEdition(edition)
                _savedKugouStatus.value = ""
                onSuccess()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _savedKugouStatus.value = "切换失败，请重新扫码"
            }
        }
    }

    internal suspend fun maintainKugouConceptBenefitInForeground() {
        val zone = ZoneId.of("Asia/Shanghai")
        delay(500L)
        while (currentCoroutineContext().isActive) {
            platformAccountRepository.maintainKugouConceptBenefit()
            platformAccountRepository.maintainBodianDailyCheckIn()
            val now = ZonedDateTime.now(zone)
            val nextDay = now.toLocalDate().plusDays(1).atStartOfDay(zone)
            delay(Duration.between(now, nextDay).toMillis().coerceIn(1L, 20 * 60_000L))
        }
    }

    fun startPlatformQrLogin(type: PlatformQrLoginType) {
        platformQrPollingJob?.cancel()
        platformQrLoginRepository.discard(platformQrTicket.value)
        platformQrTicket.value = null
        qishuiQrRetryRequired.value = false
        platformQrStatus.value = "正在生成二维码…"
        platformQrPollingJob = viewModelScope.launch {
            fun stopAttempt(message: String, ticket: PlatformQrLoginTicket? = null) {
                platformQrLoginRepository.discard(ticket)
                if (type == PlatformQrLoginType.QISHUI) {
                    platformQrTicket.value = null
                    qishuiQrRetryRequired.value = true
                }
                platformQrStatus.value = message
            }
            val ticket = runCatching { platformQrLoginRepository.create(type) }.getOrElse {
                currentCoroutineContext().ensureActive()
                stopAttempt(when {
                    it is QishuiVerificationException -> it.userMessage
                    type == PlatformQrLoginType.QISHUI -> "汽水二维码生成失败，请检查网络或系统 WebView 后刷新"
                    else -> it.message ?: "二维码生成失败，请检查网络"
                })
                return@launch
            }
            currentCoroutineContext().ensureActive()
            platformQrTicket.value = ticket
            platformQrStatus.value = when (type) {
                PlatformQrLoginType.QQ -> "请使用手机 QQ 扫码"
                PlatformQrLoginType.QQ_WECHAT -> "请使用微信扫码"
                PlatformQrLoginType.KUGOU -> "请使用酷狗音乐扫码"
                PlatformQrLoginType.KUGOU_CONCEPT -> "请使用酷狗概念版扫码"
                PlatformQrLoginType.QISHUI -> "请使用汽水音乐扫码并确认"
                PlatformQrLoginType.BODIAN -> "请使用波点音乐扫码并确认"
            }
            // Keep the same Passport session while the user confirms in the Qishui app.
            var nextPollDelay = if (type == PlatformQrLoginType.QISHUI) 2_500L else 2_000L
            while (System.currentTimeMillis() < ticket.expiresAt) {
                delay(nextPollDelay)
                val result = runCatching { platformQrLoginRepository.check(ticket) }
                    .getOrElse {
                        currentCoroutineContext().ensureActive()
                        if (it is QishuiVerificationException) {
                            PlatformQrLoginResult.Failed(it.userMessage, retryable = false)
                        } else {
                            PlatformQrLoginResult.Failed(if (type == PlatformQrLoginType.QISHUI)
                                "汽水登录暂未确认，正在重试…" else it.message ?: "网络异常，正在重试…")
                        }
                    }
                currentCoroutineContext().ensureActive()
                when (result) {
                    PlatformQrLoginResult.Waiting -> {
                        platformQrStatus.value = "等待扫码…"
                        nextPollDelay = if (type == PlatformQrLoginType.QISHUI) 3_000L else 2_000L
                    }
                    PlatformQrLoginResult.Scanned -> {
                        platformQrStatus.value = when (type) {
                            PlatformQrLoginType.QQ -> "已扫码，请在 QQ 中确认"
                            PlatformQrLoginType.QQ_WECHAT -> "已扫码，请在微信中确认"
                            PlatformQrLoginType.KUGOU -> "已扫码，请在酷狗音乐中确认"
                            PlatformQrLoginType.KUGOU_CONCEPT -> "已扫码，请在酷狗概念版中确认"
                            PlatformQrLoginType.QISHUI -> "已扫码，请在汽水音乐中确认"
                            PlatformQrLoginType.BODIAN -> "已扫码，请在波点音乐中确认"
                        }
                        nextPollDelay = if (type == PlatformQrLoginType.QISHUI) 2_400L else 2_000L
                    }
                    PlatformQrLoginResult.Expired -> {
                        stopAttempt("二维码已过期，请刷新", ticket)
                        return@launch
                    }
                    is PlatformQrLoginResult.Success -> {
                        platformQrStatus.value = "登录成功"
                        platformQrTicket.value = null
                        notice.value = "${type.source.displayName}登录成功"
                        return@launch
                    }
                    is PlatformQrLoginResult.Failed -> {
                        if (!result.retryable) {
                            stopAttempt(result.message, ticket)
                            return@launch
                        }
                        platformQrStatus.value = result.message
                        nextPollDelay = if (type == PlatformQrLoginType.QISHUI) 5_000L else 2_000L
                    }
                }
            }
            stopAttempt("二维码已过期，请刷新", ticket)
        }
    }

    fun cancelPlatformQrLogin() {
        platformQrPollingJob?.cancel()
        platformQrPollingJob = null
        platformQrLoginRepository.discard(platformQrTicket.value)
        platformQrTicket.value = null
        platformQrStatus.value = ""
        qishuiQrRetryRequired.value = false
    }

    override fun onCleared() {
        cancelPlatformQrLogin()
        super.onCleared()
    }

    fun refreshCloudPlaylists() {
        refreshCloudPlaylists(forceRefresh = false)
    }

    fun forceRefreshCloudPlaylists() {
        refreshCloudPlaylists(forceRefresh = true)
    }

    private fun refreshCloudPlaylists(forceRefresh: Boolean) {
        if (!forceRefresh && cloudRefreshJob?.isActive == true) return
        val generation = ++cloudRefreshGeneration
        cloudRefreshJob?.cancel()
        cloudRefreshJob = viewModelScope.launch {
            cloudLoading.value = true
            try {
                runCatching { neteaseAccountRepository.loadPlaylists(forceRefresh) }
                    .onSuccess {
                        ensureActive()
                        neteasePlaylists.value = it
                    }
                    .onFailure {
                        if (it is CancellationException) throw it
                        // Automatic refreshes retain the restored catalogue on transient errors;
                        // only an explicit user refresh displays an error notice.
                        if (forceRefresh) notice.value = "网易云歌单加载失败，请稍后重试"
                        else Log.w("MineViewModel", "Background NetEase playlist refresh failed (${it::class.java.simpleName})")
                    }
            } finally {
                if (generation == cloudRefreshGeneration) cloudLoading.value = false
            }
        }
    }

    fun refreshPlatformPlaylists(source: MusicSource) {
        refreshPlatformPlaylists(source, forceRefresh = false)
    }

    fun forceRefreshPlatformPlaylists(source: MusicSource) {
        refreshPlatformPlaylists(source, forceRefresh = true)
    }

    private fun refreshQishuiCollection(forceRefresh: Boolean) {
        if (qishuiSession.value?.hasQishuiLibraryIdentity() != true || !forceRefresh && qishuiCollectionJob?.isActive == true) return
        qishuiCollectionJob?.cancel()
        qishuiCollectionJob = viewModelScope.launch {
            try {
                platformAccountRepository.loadQishuiLibraryCollection(forceRefresh)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The collection flow retains its own rows and publishes its failure independently of playlists.
                Log.w("MineViewModel", "Qishui collection refresh failed (${error::class.java.simpleName})")
            }
        }
    }

    private fun refreshPlatformProfile(source: MusicSource) {
        if (platformProfileJobs[source]?.isActive == true) return
        platformProfileJobs[source] = viewModelScope.launch {
            runCatching { platformAccountRepository.refreshSession(source) }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    private fun refreshPlatformPlaylists(source: MusicSource, forceRefresh: Boolean, refreshProfile: Boolean = true) {
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) return
        if (source == MusicSource.QISHUI && refreshProfile) refreshQishuiCollection(forceRefresh)
        if (!forceRefresh && platformRefreshJobs[source]?.isActive == true) return
        val generation = (platformRefreshGenerations[source] ?: 0L) + 1L
        platformRefreshGenerations[source] = generation
        platformRefreshJobs[source]?.cancel()
        platformRefreshJobs[source] = viewModelScope.launch {
            platformPlaylistLoading.value = platformPlaylistLoading.value + source
            try {
                // Account profile/VIP refresh is independent from the catalogue. Do not keep the
                // user waiting for several profile requests before their playlists can appear.
                if (refreshProfile) refreshPlatformProfile(source)
                runCatching { platformAccountRepository.loadPlaylists(source, forceRefresh) }
                    .onSuccess {
                        ensureActive()
                        // Qishui publishes through its credential-checked catalogue, including empty results.
                        if (source != MusicSource.QISHUI) platformPlaylists.value = platformPlaylists.value + (source to it)
                    }
                    .onFailure {
                        if (it is CancellationException) throw it
                        if (forceRefresh) notice.value = it.message ?: "${source.displayName}歌单加载失败"
                        else Log.w("MineViewModel", "Background ${source.name} playlist refresh failed (${it::class.java.simpleName})")
                    }
            } finally {
                if (platformRefreshGenerations[source] == generation) {
                    platformPlaylistLoading.value = platformPlaylistLoading.value - source
                }
            }
        }
    }

    fun movePlaylist(
        currentKeys: List<String>,
        visibleKeys: List<String>,
        fromIndex: Int,
        toIndex: Int,
    ) {
        val updated = reorderPlaylistProjection(
            savedOrder = mutablePlaylistOrder.value,
            currentKeys = currentKeys,
            visibleKeys = visibleKeys,
            fromIndex = fromIndex,
            toIndex = toIndex,
        )
        if (updated == mutablePlaylistOrder.value) return
        mutablePlaylistOrder.value = updated
        playlistOrderSaveJob?.cancel()
        playlistOrderSaveJob = viewModelScope.launch {
            mineLayoutRepository.savePlaylistOrder(updated)
        }
    }

    internal fun refreshLocalLibrary(force: Boolean = false) {
        if (!musicRepository.canReadSongs) {
            localMusicJob?.cancel()
            musicRepository.invalidate()
            mutableLocalMusic.value = LocalMusicReadState(LocalMusicReadStatus.PERMISSION_REQUIRED)
            return
        }
        if (localMusicJob?.isActive == true && localMusic.value.status == LocalMusicReadStatus.LOADING && !force) return
        localMusicJob?.cancel()
        mutableLocalMusic.value = LocalMusicReadState(LocalMusicReadStatus.LOADING, localMusic.value.directory)
        localMusicJob = viewModelScope.launch {
            musicRepository.observeSongs(forceRefresh = force).collectLatest { result ->
                val previous = localMusic.value.directory
                try {
                    val songs = result.getOrThrow()
                    val directory = previous?.takeIf { it.songs === songs } ?: withContext(Dispatchers.Default) {
                        LocalMusicDirectory(songs)
                    }
                    mutableLocalMusic.value = if (musicRepository.canReadSongs) {
                        LocalMusicReadState(LocalMusicReadStatus.READY, directory)
                    } else LocalMusicReadState(LocalMusicReadStatus.PERMISSION_REQUIRED)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    mutableLocalMusic.value = if (musicRepository.canReadSongs) {
                        LocalMusicReadState(LocalMusicReadStatus.UNAVAILABLE, previous)
                    } else LocalMusicReadState(LocalMusicReadStatus.PERMISSION_REQUIRED)
                }
            }
        }
    }

    fun logoutNetease() {
        viewModelScope.launch {
            neteaseAccountRepository.clearSession()
            neteasePlaylists.value = emptyList()
            notice.value = "已退出网易云账号"
        }
    }

    fun logoutPlatform(source: MusicSource) {
        viewModelScope.launch {
            platformAccountRepository.logout(source)
            if (source != MusicSource.QISHUI) platformPlaylists.value = platformPlaylists.value - source
            notice.value = "已退出${source.displayName}"
        }
    }

    fun clearNotice() {
        notice.value = null
    }
}
