package com.songguomusic.app.ui.screens.mine

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.prefs.LibraryHistoryRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.catalog.AlbumCollectionRepository
import com.songguomusic.app.data.remote.catalog.ArtistCollectionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal data class LibraryCollectionState(
    val requestKey: String = "",
    val entries: List<UnifiedPlaylistUiModel> = emptyList(),
    val loading: Boolean = false,
    val messages: List<String> = emptyList(),
)
internal fun onlineCollectionAccounts(accounts: Map<MusicSource, String>, selected: MusicSource?): Map<MusicSource, String> =
    accounts.filter { (source, owner) ->
        source in setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN) && owner.isNotBlank() &&
            (selected == null || source == selected)
    }

internal fun libraryCollectionKey(category: LibraryCategory, accounts: Map<MusicSource, String>) =
    category.name + accounts.entries.sortedBy { it.key.name }.joinToString { "${it.key.name}:${it.value}" }

/** Only the exact same category/account request may retain its displayed metadata. */
internal fun beginLibraryCollectionLoad(previous: LibraryCollectionState, key: String,
    loading: Boolean): LibraryCollectionState = LibraryCollectionState(
    requestKey = key,
    entries = if (previous.requestKey == key) previous.entries else emptyList(),
    loading = loading,
)

/** The real refresh publishes one complete source; stale requests cannot replace a new key. */
internal fun completeLibraryCollectionSource(current: LibraryCollectionState, key: String,
    request: Int, currentGeneration: Int, source: MusicSource,
    entries: List<UnifiedPlaylistUiModel>): LibraryCollectionState =
    if (request != currentGeneration || current.requestKey != key) current else current.copy(
        entries = current.entries.filterNot { it.source == source } + entries,
    )

/** Network/page failure retains old rows; a later cache-write failure retains confirmed new rows. */
internal fun failLibraryCollectionSource(current: LibraryCollectionState, key: String,
    request: Int, currentGeneration: Int, message: String): LibraryCollectionState =
    if (request != currentGeneration || current.requestKey != key) current else current.copy(
        messages = current.messages + message,
    )

@HiltViewModel
class LibraryCollectionsViewModel @Inject constructor(
    private val history: LibraryHistoryRepository,
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val albumCollections: AlbumCollectionRepository,
    private val artistCollections: ArtistCollectionRepository,
) : ViewModel() {
    val category = history.category.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), LibraryCategory.RECENT)
    val visits = history.visits.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    internal val state = MutableStateFlow(LibraryCollectionState())
    internal val collectionRevision: StateFlow<Pair<Long, Long>> = combine(
        albumCollections.revision,
        artistCollections.revision,
        ::Pair,
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), albumCollections.revision.value to artistCollections.revision.value)
    private var job: Job? = null
    private var generation = 0
    private var refreshedAt = 0L
    private var lastCategory = LibraryCategory.RECENT
    private var albumRevisionAtLoad = -1L
    private var artistRevisionAtLoad = -1L
    init {
        viewModelScope.launch {
            var seen = collectionRevision.value
            collectionRevision.collect { revisions ->
                if (revisions != seen) {
                    val (albumRev, artistRev) = revisions
                    seen = revisions
                    val albumsInvalidated = lastCategory == LibraryCategory.ALBUMS && albumRevisionAtLoad != albumRev
                    val artistsInvalidated = lastCategory == LibraryCategory.ARTISTS && artistRevisionAtLoad != artistRev
                    if (albumsInvalidated || artistsInvalidated) {
                        // An old in-flight directory cannot make a just-mutated album/artist cache fresh.
                        ++generation
                        job?.cancel()
                        refreshedAt = 0L
                        state.update { it.copy(loading = false) }
                    }
                }
            }
        }
    }
    fun select(category: LibraryCategory) { viewModelScope.launch { history.select(category) } }

    /** Group detail records its own visit. A public detail records this account-scoped library row. */
    internal fun openQishuiLibraryEntry(row: PlatformPlaylist, openAndConfirmCatalog: () -> Boolean) {
        val openedAt = System.currentTimeMillis()
        viewModelScope.launch {
            val session = platforms.session(MusicSource.QISHUI).first() ?: return@launch
            if (row.canOpenForQishuiSession(session) && openAndConfirmCatalog()) {
                history.recordPlaylist(row.source, row.id, session.userId, session.credentialGeneration, openedAt)
            }
        }
    }

    internal fun load(category: LibraryCategory, accounts: Map<MusicSource, String>, force: Boolean = false) {
        val key = libraryCollectionKey(category, accounts)
        val (albumRev, artistRev) = collectionRevision.value
        val albumsChanged = category == LibraryCategory.ALBUMS && albumRevisionAtLoad != albumRev
        val artistsChanged = category == LibraryCategory.ARTISTS && artistRevisionAtLoad != artistRev
        if (!force && !albumsChanged && !artistsChanged && state.value.requestKey == key &&
            (job?.isActive == true || System.currentTimeMillis() - refreshedAt < 60_000)) return
        val previous = state.value
        val refreshingSameRequest = previous.requestKey == key
        job?.cancel()
        val request = ++generation
        lastCategory = category
        if (category == LibraryCategory.ALBUMS) albumRevisionAtLoad = albumRev
        if (category == LibraryCategory.ARTISTS) artistRevisionAtLoad = artistRev
        fun stillCurrent() = generation == request &&
            (category != LibraryCategory.ALBUMS || collectionRevision.value.first == albumRev) &&
            (category != LibraryCategory.ARTISTS || collectionRevision.value.second == artistRev)
        state.value = beginLibraryCollectionLoad(previous, key,
            loading = category in listOf(LibraryCategory.ALBUMS, LibraryCategory.ARTISTS) && accounts.isNotEmpty())
        if (!state.value.loading) return
        val artists = category == LibraryCategory.ARTISTS
        job = viewModelScope.launch {
            supervisorScope {
                accounts.map { (source, account) -> async {
                    try {
                        // Existing rows (including a confirmed empty source) are fresher than
                        // a disk seed. First/different-key loads keep their original cache path.
                        if (!refreshingSameRequest) {
                            val cached = history.cachedCollection(source, account, artists)
                            val collected = withContext(Dispatchers.Default) {
                                cached.mapNotNull { it.album?.libraryItem() ?: it.artist?.libraryItem() }
                            }
                            if (stillCurrent()) state.update { it.copy(entries = it.entries + collected) }
                        }
                        val accumulated = LibraryCollectionAccumulator(source, account)
                        var offset = 0
                        val seenOffsets = mutableSetOf<Int>()
                        do {
                            if (!stillCurrent()) return@async
                            check(seenOffsets.add(offset)) { "目录分页重复，请重试" }
                            val page = if (source == MusicSource.NETEASE) netease.loadCollectionPage(artists, offset, expectedOwner = account)
                                else platforms.loadCollectionPage(source, artists, offset, expectedOwner = account)
                            val pageEntries = accumulated.append(page, prepareDisplay = !refreshingSameRequest)
                            if (pageEntries != null && stillCurrent()) state.update { current -> current.copy(
                                entries = current.entries.filterNot { it.source == source } + pageEntries) }
                            offset = page.nextOffset ?: break
                            check(accumulated.rawRowCount < 20_000) { "目录较大，已显示前 20000 项" }
                        } while (true)
                        if (refreshingSameRequest && stillCurrent()) {
                            val completedEntries = accumulated.displaySnapshot()
                            if (stillCurrent()) state.update { current ->
                                completeLibraryCollectionSource(current, key, request, generation, source, completedEntries)
                            }
                        }
                        // Keep valid remote results visible even if this original disk write fails.
                        if (stillCurrent()) {
                            val records = accumulated.recordsSnapshot()
                            if (stillCurrent()) history.cacheCollection(source, account, artists, records)
                        }
                    } catch (cancel: CancellationException) { throw cancel
                    } catch (_: Exception) {
                        val message = "${source.displayName}加载失败，请下拉刷新重试"
                        if (refreshingSameRequest && stillCurrent()) state.update { current ->
                            failLibraryCollectionSource(current, key, request, generation, message)
                        } else if (stillCurrent()) state.update { it.copy(messages = it.messages + message) }
                    }
                } }.awaitAll()
            }
            if (stillCurrent()) {
                refreshedAt = System.currentTimeMillis()
                state.update { it.copy(loading = false) }
            }
        }
    }
}
