package com.songguomusic.app.ui.screens.catalog

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.AccountFavoriteSnapshot
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.credentialGenerationOrNull
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QISHUI_DIRECTORY_GENERATION
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.CatalogMetadataChange
import com.songguomusic.app.data.remote.catalog.CatalogMetadataKind
import com.songguomusic.app.data.remote.catalog.catalogRequestIdentity
import com.songguomusic.app.data.remote.catalog.MusicCatalogRepository
import com.songguomusic.app.player.PlayMode
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.player.PlayNextQueueIdentities
import com.songguomusic.app.player.resolvedQueueSong
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.ui.screens.player.PlayerFavoriteAccount
import com.songguomusic.app.ui.screens.player.playerPlaylistDirectory
import com.songguomusic.app.ui.screens.player.writableForPlayerSong
import com.songguomusic.app.player.collectionPlaybackStartIndex
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random

private const val MAX_CATALOG_DOWNLOAD_PAGES = 100

sealed interface CatalogLoadAllResult {
    data class Complete(val songs: List<Song>) : CatalogLoadAllResult
    data class Incomplete(val loadedSongs: List<Song>, val reason: String) : CatalogLoadAllResult
}

internal fun catalogLoadAllStallReason(
    offset: Int,
    previousCount: Int,
    page: CatalogPage<Song>?,
    merged: CatalogSectionState<Song>,
    retryingExistingOffset: Boolean = false,
): String? {
    merged.stalledReason?.let { return it }
    page?.stalledReason?.takeIf(String::isNotBlank)?.let { return it }
    val total = merged.total
    if (page != null) {
        val rawCount = (page.rawItemCount ?: page.items.size).coerceAtLeast(0)
        val inheritedNextLong = offset.coerceAtLeast(0).toLong() + rawCount
        val inheritedNext = if (
            page.nextOffset == null &&
            !page.paginationExplicitlyEnded &&
            total != null &&
            rawCount > 0 &&
            inheritedNextLong < total &&
            inheritedNextLong <= Int.MAX_VALUE
        ) inheritedNextLong.toInt() else null
        val pageNext = page.nextOffset ?: inheritedNext
        val serverClaimsMore = pageNext != null && (total == null || pageNext < total)
        if (serverClaimsMore && pageNext <= offset) {
            return "分页游标停滞，未能确认已加载全部歌曲"
        }
        if (serverClaimsMore && (merged.nextOffset == null || (!retryingExistingOffset && offset > 0 && merged.items.size <= previousCount))) {
            return "分页未返回新增歌曲，未能确认已加载全部歌曲"
        }
        val emptyBeforeKnownTotal = !page.paginationExplicitlyEnded &&
            total != null &&
            offset < total &&
            merged.items.size < total &&
            (page.items.isEmpty() || (!retryingExistingOffset && offset > 0 && merged.items.size <= previousCount))
        if (emptyBeforeKnownTotal) {
            return "分页未返回新增歌曲，未能确认已加载全部歌曲"
        }
    }
    val mergedNext = merged.nextOffset
    if (mergedNext != null && mergedNext <= offset) {
        return "分页游标停滞，未能确认已加载全部歌曲"
    }
    if (mergedNext != null && !retryingExistingOffset && offset > 0 && merged.items.size <= previousCount) {
        return "分页未返回新增歌曲，未能确认已加载全部歌曲"
    }
    return null
}

/** A failed next page leaves already visible rows and its retry cursor intact. */
data class CatalogSectionState<T>(
    val items: List<T> = emptyList(),
    val loading: Boolean = false,
    val initialized: Boolean = false,
    val nextOffset: Int? = null,
    val total: Int? = null,
    val error: String? = null,
    val retryOffset: Int? = null,
    val refreshing: Boolean = false,
    val stalledReason: String? = null,
    val stalledOffset: Int? = null,
) {
    val isPaginationComplete: Boolean
        get() = initialized &&
            nextOffset == null &&
            retryOffset == null &&
            error == null &&
            stalledReason == null &&
            !loading
}

internal fun <T> mergeCatalogSectionPage(
    previous: CatalogSectionState<T>,
    page: CatalogPage<T>,
    requestedOffset: Int,
    key: (T) -> String,
    checkInheritedTotal: Boolean = false,
): CatalogSectionState<T> {
    val incoming = page.items.distinctBy(key)
    val existing = if (requestedOffset == 0) emptyList() else previous.items
    val seen = existing.mapTo(hashSetOf(), key)
    val additions = incoming.filter { seen.add(key(it)) }
    val mergedItems = existing + additions
    val resolvedTotal = page.total?.takeIf { it >= 0 } ?: previous.total
    val rawCount = (page.rawItemCount ?: page.items.size).coerceAtLeast(0)
    val nextCandidateLong = requestedOffset.coerceAtLeast(0).toLong() + rawCount
    val inheritedNext = if (
        checkInheritedTotal &&
        page.nextOffset == null &&
        !page.paginationExplicitlyEnded &&
        resolvedTotal != null &&
        rawCount > 0 &&
        nextCandidateLong < resolvedTotal &&
        nextCandidateLong <= Int.MAX_VALUE
    ) nextCandidateLong.toInt() else null
    val effectivePageNext = page.nextOffset ?: inheritedNext
    val serverClaimsMore = effectivePageNext != null && (resolvedTotal == null || effectivePageNext < resolvedTotal)
    val emptyBeforeKnownTotal = checkInheritedTotal &&
        !page.paginationExplicitlyEnded &&
        additions.isEmpty() &&
        resolvedTotal != null &&
        requestedOffset < resolvedTotal &&
        mergedItems.size < resolvedTotal
    val stalledReason = page.stalledReason?.takeIf(String::isNotBlank) ?: when {
        serverClaimsMore && effectivePageNext <= requestedOffset -> "分页游标停滞，未能确认已加载全部歌曲"
        serverClaimsMore && additions.isEmpty() -> "分页未返回新增歌曲，未能确认已加载全部歌曲"
        emptyBeforeKnownTotal -> "分页未返回新增歌曲，未能确认已加载全部歌曲"
        else -> null
    }
    // Empty or repeated pages cannot produce an endless "load more" loop, even with a bad cursor.
    val next = effectivePageNext?.takeIf { stalledReason == null && it > requestedOffset && additions.isNotEmpty() }
    return CatalogSectionState(
        items = mergedItems,
        initialized = true,
        nextOffset = next,
        total = resolvedTotal,
        stalledReason = stalledReason,
        stalledOffset = if (stalledReason != null) requestedOffset else null,
    )
}

internal fun <T> catalogSectionFailure(
    previous: CatalogSectionState<T>, message: String, requestedOffset: Int = previous.nextOffset ?: 0,
): CatalogSectionState<T> = previous.copy(loading = false, error = message, retryOffset = requestedOffset)

/** Page replacements rebuild the loaded range while preserving an unrelated in-flight/retry cursor. */
internal class CatalogLoadedPages<T>(private val keyOf: (T) -> String) {
    private data class Loaded<T>(val request: CatalogMetadataChange, val page: CatalogPage<T>)
    private val pages = sortedMapOf<Int, Loaded<T>>()
    val isEmpty: Boolean get() = pages.isEmpty()

    fun clear() { pages.clear() }

    fun accepts(request: CatalogMetadataChange): Boolean =
        pages[request.offset]?.request == request.catalogRequestIdentity()

    fun acceptsCompletion(request: CatalogMetadataChange, previous: CatalogSectionState<T>): Boolean =
        request.offset == 0 || accepts(request) ||
            request.offset == previous.nextOffset || request.offset == previous.retryOffset ||
            request.offset == previous.stalledOffset

    fun record(request: CatalogMetadataChange, page: CatalogPage<T>, previous: CatalogSectionState<T>): CatalogSectionState<T> {
        if (pages.isNotEmpty() && !acceptsCompletion(request, previous)) {
            return previous.copy(loading = false)
        }
        pages[request.offset] = Loaded(request.catalogRequestIdentity(), page)
        val total = page.total?.takeIf { it >= 0 } ?: previous.total
        val rebuilt = rebuildAndPrune(total)
        val retry = previous.retryOffset?.takeIf {
            it != request.offset && (it in pages || it == rebuilt.nextOffset)
        }
        return rebuilt.copy(
            total = total,
            retryOffset = retry,
            error = previous.error?.takeIf { retry != null },
        )
    }

    fun replace(request: CatalogMetadataChange, page: CatalogPage<T>, previous: CatalogSectionState<T>): CatalogSectionState<T> {
        if (!accepts(request)) return previous
        pages[request.offset] = Loaded(request.catalogRequestIdentity(), page)
        val total = page.total?.takeIf { it >= 0 } ?: previous.total
        val rebuilt = rebuildAndPrune(total)
        val retry = previous.retryOffset?.takeIf {
            it != request.offset && (it in pages || it == rebuilt.nextOffset)
        }
        return previous.copy(
            items = rebuilt.items,
            total = total,
            nextOffset = rebuilt.nextOffset,
            retryOffset = retry,
            error = previous.error?.takeIf { retry != null },
            stalledReason = rebuilt.stalledReason,
            stalledOffset = rebuilt.stalledOffset,
        )
    }

    private fun rebuildAndPrune(total: Int?): CatalogSectionState<T> {
        val reachable = mutableSetOf<Int>()
        var offset = pages.firstKey()
        var merged = CatalogSectionState<T>(total = total)
        while (true) {
            val loaded = pages[offset] ?: break
            reachable += offset
            val checkInheritedTotal = loaded.request.source == MusicSource.NETEASE &&
                (loaded.request.kind == CatalogMetadataKind.ARTIST_SONGS || loaded.request.kind == CatalogMetadataKind.ALBUM_SONGS)
            merged = mergeCatalogSectionPage(
                previous = merged,
                page = loaded.page,
                requestedOffset = offset,
                key = keyOf,
                checkInheritedTotal = checkInheritedTotal,
            )
            val next = merged.nextOffset?.takeIf { total == null || it < total }
            merged = merged.copy(nextOffset = next)
            if (next == null || next !in pages) break
            offset = next
        }
        pages.keys.retainAll(reachable)
        return merged
    }
}

internal suspend fun runCatalogLoadAll(
    isOwnerCurrent: () -> Boolean,
    readState: () -> CatalogSectionState<Song>,
    writeState: (CatalogSectionState<Song>) -> Unit,
    fetchPage: suspend (offset: Int, force: Boolean) -> Pair<CatalogPage<Song>, Boolean>,
    recordPage: (offset: Int, page: CatalogPage<Song>, previous: CatalogSectionState<Song>) -> CatalogSectionState<Song>,
    maxPages: Int = MAX_CATALOG_DOWNLOAD_PAGES,
    overflowMessage: String = "歌曲数量超过单次自动加载上限（$maxPages 页），仍有未加载曲目",
    fallbackErrorMessage: String = "歌曲加载失败，请重试",
): CatalogLoadAllResult? {
    var incompleteReason: String? = null
    var currentOffset = 0
    try {
        var pagesLoaded = 0
        while (pagesLoaded < maxPages) {
            currentCoroutineContext().ensureActive()
            if (!isOwnerCurrent()) return null
            val before = readState()
            val offset = if (!before.initialized) {
                0
            } else {
                before.retryOffset ?: before.nextOffset ?: before.stalledOffset ?: break
            }
            val retryingExistingOffset = before.retryOffset == offset ||
                (before.retryOffset == null && before.nextOffset == null && before.stalledOffset == offset)
            currentOffset = offset
            val previousCount = if (offset == 0) 0 else before.items.size
            writeState(before.copy(loading = true, error = null))
            val (page, appliedLocally) = fetchPage(offset, retryingExistingOffset)
            if (!isOwnerCurrent()) return null
            val merged = if (appliedLocally) {
                recordPage(offset, page, readState())
            } else {
                readState()
            }
            val stallReason = catalogLoadAllStallReason(
                offset = offset,
                previousCount = previousCount,
                page = if (appliedLocally) page else null,
                merged = merged,
                retryingExistingOffset = retryingExistingOffset,
            )
            if (stallReason != null) {
                incompleteReason = stallReason
                writeState(
                    catalogSectionFailure(merged, stallReason, offset).copy(
                        stalledReason = merged.stalledReason ?: stallReason,
                        stalledOffset = merged.stalledOffset ?: offset,
                    ),
                )
                break
            }
            val next = merged.nextOffset
            writeState(merged.copy(loading = next != null))
            pagesLoaded++
            if (next == null) break
        }
        if (isOwnerCurrent() && incompleteReason == null) {
            val finalState = readState()
            if (!finalState.initialized ||
                finalState.nextOffset != null ||
                finalState.retryOffset != null ||
                finalState.error != null ||
                finalState.stalledReason != null
            ) {
                incompleteReason = finalState.stalledReason
                    ?: finalState.error
                    ?: overflowMessage
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (isOwnerCurrent()) {
            val message = catalogMessage(error, fallbackErrorMessage)
            incompleteReason = message
            writeState(catalogSectionFailure(readState(), message, currentOffset))
        }
    }
    if (!isOwnerCurrent()) return null
    val allSongs = readState().items.distinctBy(Song::stableKey)
    val reason = incompleteReason
    return if (reason != null) {
        CatalogLoadAllResult.Incomplete(allSongs, reason)
    } else {
        CatalogLoadAllResult.Complete(allSongs)
    }
}

internal data class GuardedPlayNextBatchOutcome(
    val discarded: Boolean,
    val total: Int,
    val committed: Int,
    val message: String? = null,
    val failure: Boolean = false,
)

internal suspend fun runGuardedPlayNextBatch(
    tracks: List<Song>,
    isCurrent: () -> Boolean,
    resolve: suspend (Song) -> Song?,
    commit: (List<Song>) -> Unit,
    isRouteCurrent: () -> Boolean = { true },
    onNotice: (message: String, failure: Boolean) -> Unit = { _, _ -> },
    onCompleted: () -> Unit = {},
): GuardedPlayNextBatchOutcome {
    if (tracks.isEmpty() || !isCurrent()) {
        return GuardedPlayNextBatchOutcome(discarded = true, total = tracks.size, committed = 0)
    }
    val ready = mutableListOf<Song>()
    for (song in tracks) {
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) {
            return GuardedPlayNextBatchOutcome(discarded = true, total = tracks.size, committed = 0)
        }
        try {
            val resolved = resolve(song)
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) {
                return GuardedPlayNextBatchOutcome(discarded = true, total = tracks.size, committed = 0)
            }
            if (resolved != null) {
                resolvedQueueSong(song, resolved)?.let(ready::add)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (!isCurrent()) {
                return GuardedPlayNextBatchOutcome(discarded = true, total = tracks.size, committed = 0)
            }
            // Other selected songs can still resolve.
        }
    }
    currentCoroutineContext().ensureActive()
    if (!isCurrent()) {
        return GuardedPlayNextBatchOutcome(discarded = true, total = tracks.size, committed = 0)
    }
    if (ready.isEmpty()) {
        val message = "所选歌曲暂时无法播放，未加入下一首"
        onNotice(message, true)
        return GuardedPlayNextBatchOutcome(
            discarded = false,
            total = tracks.size,
            committed = 0,
            message = message,
            failure = true,
        )
    }
    // Re-check immediately before mutating the active queue.
    if (!isCurrent()) {
        return GuardedPlayNextBatchOutcome(discarded = true, total = tracks.size, committed = 0)
    }
    commit(ready.toList())
    // Synchronous commit increments PlayerController's playback intent epoch itself, so post-commit
    // feedback must check only whether this page route is still active rather than the pre-commit guard.
    if (!isRouteCurrent()) {
        return GuardedPlayNextBatchOutcome(discarded = true, total = tracks.size, committed = ready.size)
    }
    val message = if (ready.size == tracks.size) {
        "已将 ${ready.size} 首歌曲按原顺序设为下一首"
    } else {
        "已按原顺序加入下一首 ${ready.size}/${tracks.size} 首，其余歌曲暂时无法播放"
    }
    onNotice(message, false)
    if (ready.size == tracks.size) onCompleted()
    return GuardedPlayNextBatchOutcome(
        discarded = false,
        total = tracks.size,
        committed = ready.size,
        message = message,
        failure = false,
    )
}

internal data class CatalogBatchCollectTarget(
    val songs: List<Song>,
    val expectedOwner: String?,
)

internal data class OwnerBoundBatchOutcome(
    val completed: Int,
    val failed: Int,
    val accountChanged: Boolean,
    val missingAccount: Boolean = false,
)

private fun Throwable.isAccountChangedError(): Boolean {
    val msg = message ?: return false
    return "账号已变化" in msg || "账号已切换" in msg
}

internal suspend fun runOwnerBoundBatch(
    tracks: List<Song>,
    initialExpectedOwner: String?,
    currentOwner: suspend () -> String?,
    writeSong: suspend (song: Song, expectedOwner: String) -> Boolean,
): OwnerBoundBatchOutcome {
    val lockedOwner = initialExpectedOwner?.takeIf(String::isNotBlank)
        ?: currentOwner()?.takeIf(String::isNotBlank)
        ?: return OwnerBoundBatchOutcome(completed = 0, failed = 0, accountChanged = false, missingAccount = true)
    var completed = 0
    var failed = 0
    var accountChanged = false
    for (song in tracks) {
        currentCoroutineContext().ensureActive()
        if (currentOwner() != lockedOwner) {
            accountChanged = true
            break
        }
        try {
            val confirmed = writeSong(song, lockedOwner)
            currentCoroutineContext().ensureActive()
            if (confirmed) {
                completed++
            }
            if (currentOwner() != lockedOwner) {
                accountChanged = true
                break
            }
            if (!confirmed) {
                failed++
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (currentOwner() != lockedOwner || error.isAccountChangedError()) {
                accountChanged = true
                break
            }
            failed++
        }
    }
    if (!accountChanged) {
        currentCoroutineContext().ensureActive()
        if (currentOwner() != lockedOwner) {
            accountChanged = true
        }
    }
    return OwnerBoundBatchOutcome(
        completed = completed,
        failed = failed,
        accountChanged = accountChanged,
    )
}

internal fun catalogRefreshSummary(states: Collection<MetadataRefreshState>): MetadataRefreshState =
    states.firstOrNull { it.isRefreshing } ?: states.firstOrNull { it.errorMessage != null } ?:
        states.filter { it.isCached }.minByOrNull { it.updatedAtMs ?: Long.MAX_VALUE } ?: MetadataRefreshState()

internal data class CatalogPlaybackSelection(val songs: List<Song>, val startIndex: Int)

internal fun catalogPlaybackSelection(
    loaded: List<Song>,
    selected: Song? = null,
    shuffle: Boolean = false,
    random: Random = Random.Default,
): CatalogPlaybackSelection? {
    val identities = if (loaded.any { it.source == MusicSource.QQ }) PlayNextQueueIdentities(loaded, loaded + listOfNotNull(selected)) else null
    val items = identities?.distinctTargets(loaded) ?: loaded.distinctBy(Song::stableKey)
    if (items.isEmpty()) return null
    val selectedIndex = selected?.let { target -> items.indexOfFirst { row ->
        identities?.matches(row, target) ?: (row.stableKey == target.stableKey)
    } }
    if (selectedIndex != null && selectedIndex < 0) return null
    return CatalogPlaybackSelection(items, selectedIndex ?: if (shuffle) random.nextInt(items.size) else 0)
}

internal suspend fun completeQishuiPlaybackRows(
    section: CatalogSectionState<Song>, loadPage: suspend (Int) -> CatalogPage<Song>?,
): List<Song>? {
    val ordered = linkedMapOf<String, Song>()
    fun append(rows: List<Song>) {
        for (song in rows) {
            if (song.source != MusicSource.QISHUI) throw CatalogLoadException("汽水音乐返回的曲目来源不符，请重新加载")
            ordered.putIfAbsent(song.platformRowKey(), song)
        }
    }
    append(section.items)
    var offset = section.nextOffset
    while (offset != null) {
        val page = loadPage(offset) ?: return null
        append(page.items)
        val next = page.nextOffset
        if (next != null && (next <= offset || page.items.isEmpty())) {
            throw CatalogLoadException("汽水音乐曲目分页未能继续，请重新加载")
        }
        offset = next
    }
    return ordered.values.toList()
}

internal fun catalogSongsTitle(source: MusicSource, isArtist: Boolean): String =
    if (!isArtist) "专辑曲目" else "歌曲"

internal fun catalogLoadedSongsLabel(loaded: Int, hasMore: Boolean): String =
    "已加载 $loaded 首${if (hasMore) " · 下滑继续加载" else ""}"

internal data class CatalogSongFavorites(
    val source: MusicSource,
    val owner: String? = null,
    val platform: AccountFavoriteSnapshot? = null,
    val neteaseRevision: Long = 0L,
    val neteaseLookup: ((Long, String) -> Boolean?)? = null,
    val credentialGeneration: String? = null,
) {
    fun lookup(song: Song): Boolean? {
        if (song.source != source || owner.isNullOrBlank()) return null
        if (source == MusicSource.QISHUI && (credentialGeneration.isNullOrBlank() || !isQishuiCatalogId(song.remoteId.orEmpty()))) return null
        return if (source == MusicSource.NETEASE) song.neteaseServiceId()?.let { neteaseLookup?.invoke(it, owner) }
        else platform?.lookup(song, owner)
    }
}

private fun PlatformSession?.catalogFavoriteAccount(source: MusicSource): PlayerFavoriteAccount? {
    val active = this?.takeIf { it.source == source && it.loggedIn } ?: return null
    val generation = when (source) {
        MusicSource.QISHUI, MusicSource.QQ -> active.credentialGenerationOrNull
        MusicSource.KUGOU, MusicSource.BODIAN -> null
        else -> return null
    }
    // Catalog pages can finish identifying a Qishui login on tap. Daily rows already have an owner.
    return if (source == MusicSource.QISHUI) generation?.let { PlayerFavoriteAccount(active.userId, it) }
    else active.userId.takeIf(String::isNotBlank)?.let { PlayerFavoriteAccount(it, generation) }
}

/** The visible rows and the click must refer to the same login, even after the same user signs in again. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun platformSongFavorites(
    source: MusicSource,
    sessions: Flow<PlatformSession?>,
    snapshots: Flow<Map<MusicSource, AccountFavoriteSnapshot>>,
    displayedOwner: String? = null,
    restoreLiked: suspend () -> Unit,
): Flow<CatalogSongFavorites> {
    val accounts = sessions.map { session ->
        session.catalogFavoriteAccount(source)?.takeIf { displayedOwner == null || it.id == displayedOwner }
    }.distinctUntilChanged()
    return accounts.flatMapLatest { session ->
        flow {
            val account = CatalogSongFavorites(source, session?.id?.takeIf(String::isNotBlank),
                credentialGeneration = session?.credentialGeneration)
            emit(account)
            val owner = account.owner ?: return@flow
            try {
                restoreLiked()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A cache read failure must not detach the rows from later confirmed writes.
            }
            if (accounts.first() != session) return@flow
            emitAll(snapshots.map { all ->
                account.copy(platform = all[source]?.takeIf { it.accountId == owner })
            })
        }
    }.buffer(0).distinctUntilChanged()
}

internal fun PlayerFavoriteAccount.matchesCatalogAction(source: MusicSource, owner: String?, generation: String?): Boolean =
    id.isNotBlank() && id == owner && (source != MusicSource.QISHUI || !generation.isNullOrBlank()) &&
        (generation == null || generation == credentialGeneration)

internal suspend fun bindQishuiCatalogAccount(
    active: PlayerFavoriteAccount?, displayedOwner: String?, displayedGeneration: String?,
    identify: suspend () -> PlayerFavoriteAccount?,
): PlayerFavoriteAccount? {
    if (active == null || displayedGeneration.isNullOrBlank() || active.credentialGeneration != displayedGeneration) return null
    if (!displayedOwner.isNullOrBlank()) return active.takeIf {
        it.matchesCatalogAction(MusicSource.QISHUI, displayedOwner, displayedGeneration)
    }
    if (active.id.isNotBlank()) return active

    // A login can gain its real user ID during the profile read. A new login cannot inherit the tap.
    val confirmed = identify()?.takeIf { it.credentialGeneration == displayedGeneration } ?: return null
    if (confirmed.id.isBlank()) throw CatalogLoadException("未能确认汽水音乐账号，请重试")
    return confirmed
}

/** Shared actions use the existing same-source account and rights-aware playback repositories. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
abstract class CatalogViewModel(
    private val neteaseAccount: NeteaseAccountRepository,
    private val platformAccount: PlatformAccountRepository,
    private val remoteMusic: RemoteMusicRepository,
    private val player: PlayerController,
) : ViewModel() {
    private val _busyKeys = MutableStateFlow<Set<String>>(emptySet())
    val busyKeys: StateFlow<Set<String>> = _busyKeys.asStateFlow()
    private val _playbackBusy = MutableStateFlow(false)
    val playbackBusy: StateFlow<Boolean> = _playbackBusy.asStateFlow()
    private val _batchBusy = MutableStateFlow(false)
    val batchBusy: StateFlow<Boolean> = _batchBusy.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    private fun accounts(source: MusicSource): Flow<PlayerFavoriteAccount?> = when (source) {
        MusicSource.NETEASE -> neteaseAccount.session.map { session ->
            session?.profile?.userId?.let { PlayerFavoriteAccount(it.toString()) }
        }
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN ->
            platformAccount.session(source).map { it.catalogFavoriteAccount(source) }
        else -> flowOf(null)
    }.distinctUntilChanged()

    private fun accountOwners(source: MusicSource): Flow<String?> = accounts(source).map { it?.id }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun songFavorites(source: MusicSource): Flow<CatalogSongFavorites> {
        if (source != MusicSource.NETEASE) {
            return platformSongFavorites(source, platformAccount.session(source), platformAccount.favoriteSnapshots) {
                platformAccount.restoreLiked(source)
            }
        }
        val sessions = accounts(source)
        return sessions.flatMapLatest { session ->
            flow {
                val account = CatalogSongFavorites(source, session?.id?.takeIf(String::isNotBlank))
                emit(account)
                if (account.owner == null) return@flow
                try {
                    neteaseAccount.restoreLikedSongs()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Still observe later writes if the disk cache could not be restored.
                }
                if (sessions.first() != session) return@flow
                val confirmed = account.copy(neteaseLookup = neteaseAccount::cachedLiked)
                coroutineScope {
                    launch {
                        try {
                            neteaseAccount.refreshLikedSongs()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // The confirmed rows restored for this account remain visible.
                        }
                    }
                    emitAll(neteaseAccount.favoriteRevision.map { confirmed.copy(neteaseRevision = it) })
                }
            }
        }.buffer(0).distinctUntilChanged()
    }

    abstract val songs: StateFlow<CatalogSectionState<Song>>
    protected var routeRevision = 0L
    protected abstract suspend fun readPlaybackPage(offset: Int): CatalogPage<Song>?
    internal abstract fun queueLabel(): String

    fun clearNotice() { _notice.value = null }

    fun play(song: Song, onStarted: () -> Unit) = playSelection(song, null, onStarted)

    fun playLoaded(shuffle: Boolean? = null, onStarted: () -> Unit) = playSelection(null, shuffle, onStarted)

    private fun playSelection(selected: Song?, shuffle: Boolean?, onStarted: () -> Unit) {
        val section = songs.value
        val source = selected?.source ?: section.items.firstOrNull()?.source ?: return
        if (_playbackBusy.value) return
        val revision = routeRevision
        val guard = player.captureHistoryPlaybackGuard()
        fun current() = revision == routeRevision && player.isHistoryPlaybackGuardCurrent(guard)
        val fullCollection = selected == null && source == MusicSource.QISHUI && section.nextOffset != null
        val mode = player.playMode.value
        val randomStart = shuffle ?: (mode == PlayMode.SHUFFLE)
        if (source == MusicSource.QISHUI) clearNotice()
        _playbackBusy.value = true
        viewModelScope.launch {
            var busySong: Song? = null
            suspend fun completeRows() = completeQishuiPlaybackRows(section) { offset ->
                if (current()) readPlaybackPage(offset) else null
            }
            try {
                val rows = if (fullCollection && randomStart) completeRows() ?: return@launch else section.items
                if (!current()) return@launch
                val selection = catalogPlaybackSelection(rows, selected) ?: run {
                    _notice.value = "曲目已更新，请重新选择"
                    return@launch
                }
                val index = if (selected != null) selection.startIndex else
                    collectionPlaybackStartIndex(selection.songs.size, mode, shuffle) ?: return@launch
                val song = selection.songs[index]
                if (!beginAction(song)) return@launch
                busySong = song
                if (song.source == MusicSource.QQ) {
                    if (player.playQqQueueSelection(selection.songs, index, queueLabel(), shuffle = shuffle)) onStarted()
                    else _notice.value = "歌曲信息已变化，请重新选择"
                    return@launch
                }
                val resolution = remoteMusic.resolvePlayback(song)
                val playable = resolution.song
                if (!current()) return@launch
                if (playable == null) {
                    val message = resolution.message ?: "这首歌暂时无法播放"
                    _notice.value = message
                    if (song.source == MusicSource.QISHUI || song.source == MusicSource.BODIAN) AppNoticeCenter.post(message, failure = true)
                    return@launch
                }
                // Sequential play can report a denial immediately, before reading any additional pages.
                val queue = if (fullCollection && !randomStart) completeRows() ?: return@launch else selection.songs
                if (!current()) return@launch
                if (!player.playOnlineQueue(queue, index, playable, queueLabel(), shuffle = shuffle)) {
                    val message = "歌曲信息已变化，请重新选择"
                    _notice.value = message
                    if (song.source == MusicSource.QISHUI) AppNoticeCenter.post(message, failure = true)
                    return@launch
                }
                resolution.message?.let { _notice.value = it }
                onStarted()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (current()) {
                    val message = catalogMessage(error, "播放暂时失败，请稍后重试")
                    _notice.value = message
                    if (source == MusicSource.QISHUI || source == MusicSource.BODIAN) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                _playbackBusy.value = false
                busySong?.let(::endAction)
            }
        }
    }

    fun playNext(song: Song) {
        if (!beginAction(song)) return
        if (song.source == MusicSource.QISHUI) clearNotice()
        val revision = routeRevision
        val guard = player.captureHistoryPlaybackGuard()
        fun current() = routeRevision == revision && player.isHistoryPlaybackGuardCurrent(guard)
        viewModelScope.launch {
            try {
                val resolution = remoteMusic.resolvePlayback(song)
                if (!current()) return@launch
                resolution.song?.let { resolved ->
                    val next = resolvedQueueSong(song, resolved) ?: run {
                        val message = "歌曲信息已变化，请重新选择"
                        _notice.value = message
                        if (song.source == MusicSource.QISHUI) AppNoticeCenter.post(message, failure = true)
                        return@launch
                    }
                    player.playNext(next)
                    val message = "《${song.title}》已设为下一首"
                    _notice.value = message
                    if (song.source == MusicSource.QISHUI) AppNoticeCenter.post(message)
                } ?: run {
                    val message = resolution.message ?: "这首歌暂时无法播放"
                    _notice.value = message
                    if (song.source == MusicSource.QISHUI || song.source == MusicSource.BODIAN) AppNoticeCenter.post(message, failure = true)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (current()) {
                    val message = catalogMessage(error, "暂时无法设置下一首，请稍后重试")
                    _notice.value = message
                    if (song.source == MusicSource.QISHUI) AppNoticeCenter.post(message, failure = true)
                }
            } finally { endAction(song) }
        }
    }

    internal fun toggleFavorite(song: Song, displayed: CatalogSongFavorites) {
        if (song.source != displayed.source) return
        if (song.source == MusicSource.QISHUI && !isQishuiCatalogId(song.remoteId.orEmpty())) {
            AppNoticeCenter.post("缺少有效的汽水歌曲编号", failure = true)
            return
        }
        writeAccountSong(song, displayed.owner, "红心操作未完成", displayed.credentialGeneration) { owner ->
            val liked = when (song.source) {
                MusicSource.NETEASE -> {
                    val id = song.neteaseServiceId() ?: throw CatalogLoadException("这首歌缺少网易云歌曲 ID")
                    neteaseAccount.restoreLikedSongs()
                    val previous = neteaseAccount.cachedLiked(id, owner) ?: run {
                        neteaseAccount.refreshLikedSongs(forceRefresh = true)
                        neteaseAccount.cachedLiked(id, owner)
                    } ?: throw CatalogLoadException("未能确认这首歌的红心状态，请重试")
                    check(neteaseAccount.setSongLikedConfirmed(id, !previous, song, expectedOwner = owner)) { "网易云未确认红心操作" }
                    !previous
                }
                MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platformAccount.toggleFavoriteFromUi(
                    song, expectedOwner = owner, expectedCredentialGeneration = displayed.credentialGeneration,
                    displayedLiked = displayed.lookup(song),
                )
                else -> throw CatalogLoadException("这项操作不支持当前音源")
            }
            if (liked) "已添加到${song.source.displayName}我喜欢" else "已从${song.source.displayName}我喜欢移除"
        }
    }

    internal fun writableNeteasePlaylists(refreshes: Flow<Unit>) = playerPlaylistDirectory(
        accountOwners(MusicSource.NETEASE), refreshes, "请先登录网易云音乐，再收藏到歌单",
    ) { _, force ->
        neteaseAccount.loadPlaylists(forceRefresh = force, allowStaleOnFailure = false).filter(RemotePlaylist::owned)
    }

    internal fun writablePlatformPlaylists(song: Song, refreshes: Flow<Unit>) = playerPlaylistDirectory(
        accountOwners(song.source), refreshes, "请先登录${song.source.displayName}，再收藏到歌单",
    ) { _, force ->
        platformAccount.loadPlaylists(song.source, forceRefresh = force, allowStaleOnFailure = false)
            .filter { it.writableForPlayerSong(song) }
    }

    internal fun addToPlaylist(target: RemotePlaylist, song: Song, displayedOwner: String) {
        if (song.source != MusicSource.NETEASE || !target.owned) return
        writeAccountSong(song, displayedOwner, "未能加入《${target.name}》") { owner ->
            val id = song.neteaseServiceId() ?: throw CatalogLoadException("这首歌缺少网易云歌曲 ID")
            val confirmed = if (target.favorite) neteaseAccount.setSongLikedConfirmed(id, true, song, expectedOwner = owner)
                else neteaseAccount.addSongToPlaylistConfirmed(target.id, id, song, expectedOwner = owner)
            check(confirmed) { "网易云未确认收藏到歌单" }
            "已收藏到《${target.name}》"
        }
    }

    internal fun addToPlaylist(target: PlatformPlaylist, song: Song, displayedOwner: String) {
        if (!target.writableForPlayerSong(song)) return
        val generation = target.platformData[QISHUI_DIRECTORY_GENERATION].takeIf { song.source == MusicSource.QISHUI }
        writeAccountSong(song, displayedOwner, "未能加入《${target.name}》", displayedGeneration = generation) { owner ->
            platformAccount.addToPlaylist(
                playlist = target,
                song = song,
                expectedOwner = owner,
                expectedCredentialGeneration = generation,
            )
            "已收藏到《${target.name}》"
        }
    }

    private fun writeAccountSong(
        song: Song, displayedOwner: String?, failureMessage: String, displayedGeneration: String? = null,
        write: suspend (String) -> String,
    ) {
        if (!beginAction(song)) return
        viewModelScope.launch {
            val sessions = accounts(song.source)
            var bound: PlayerFavoriteAccount? = null
            try {
                val active = sessions.first()
                val current = if (song.source == MusicSource.QISHUI) {
                    bindQishuiCatalogAccount(active, displayedOwner, displayedGeneration) {
                        platformAccount.refreshSession(MusicSource.QISHUI)
                        sessions.first()
                    }
                } else active?.takeIf { it.matchesCatalogAction(song.source, displayedOwner, displayedGeneration) }
                if (current == null) {
                    val message = if (active == null) "请先登录${song.source.displayName}" else "账号已变化，请重新选择"
                    _notice.value = message
                    AppNoticeCenter.post(message, failure = true)
                    return@launch
                }
                bound = current
                val message = write(current.id)
                if (sessions.first() == current) {
                    _notice.value = message
                    AppNoticeCenter.post(message)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (bound == null || sessions.first() == bound) {
                    _notice.value = error.message ?: failureMessage
                    AppNoticeCenter.postFailure(failureMessage, error)
                }
            } finally { endAction(song) }
        }
    }

    fun playNextBatch(selected: List<Song>, onCompleted: () -> Unit) {
        val tracks = selected.distinctBy(Song::platformRowKey)
        if (tracks.isEmpty() || _batchBusy.value || _playbackBusy.value) return
        val revision = routeRevision
        val guard = player.captureHistoryPlaybackGuard()
        fun routeCurrent() = routeRevision == revision
        fun playbackCurrent() = routeCurrent() && player.isHistoryPlaybackGuardCurrent(guard)
        _batchBusy.value = true
        viewModelScope.launch {
            try {
                runGuardedPlayNextBatch(
                    tracks = tracks,
                    isCurrent = ::playbackCurrent,
                    resolve = { song -> remoteMusic.resolvePlayback(song).song },
                    commit = player::playNextBatch,
                    isRouteCurrent = ::routeCurrent,
                    onNotice = { message, failure ->
                        _notice.value = message
                        AppNoticeCenter.post(
                            if (failure) "所选歌曲暂时无法播放" else message,
                            failure = failure,
                        )
                    },
                    onCompleted = onCompleted,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (playbackCurrent()) {
                    _notice.value = "批量加入下一首未完成，请查看当前队列"
                    AppNoticeCenter.post("批量加入下一首未完成", failure = true)
                }
            } finally {
                _batchBusy.value = false
            }
        }
    }

    fun addBatchToPlaylist(
        target: RemotePlaylist,
        selected: List<Song>,
        onCompleted: () -> Unit,
        expectedOwner: String? = null,
    ) {
        val tracks = selected.filter { it.source == MusicSource.NETEASE }.distinctBy(Song::platformRowKey)
        if (!target.owned || tracks.isEmpty() || _batchBusy.value) return
        _batchBusy.value = true
        viewModelScope.launch {
            try {
                val currentNetease: suspend () -> String? = {
                    accounts(MusicSource.NETEASE).first()?.id?.takeIf(String::isNotBlank)
                }
                val outcome = runOwnerBoundBatch(
                    tracks = tracks,
                    initialExpectedOwner = expectedOwner?.takeIf(String::isNotBlank),
                    currentOwner = currentNetease,
                ) { song, owner ->
                    val id = song.neteaseServiceId() ?: return@runOwnerBoundBatch false
                    if (target.favorite) {
                        neteaseAccount.setSongLikedConfirmed(id, true, song, expectedOwner = owner)
                    } else {
                        neteaseAccount.addSongToPlaylistConfirmed(target.id, id, song, expectedOwner = owner)
                    }
                }
                val message = when {
                    outcome.missingAccount -> "请先在音乐库登录网易云音乐，再收藏到歌单"
                    outcome.accountChanged && outcome.completed > 0 ->
                        "账号已变化，批量收藏已停止（此前已收藏 ${outcome.completed} 首）"
                    outcome.accountChanged -> "账号已变化，批量收藏已停止"
                    outcome.failed == 0 -> "已将 ${outcome.completed} 首歌曲收藏到《${target.name}》"
                    outcome.completed == 0 -> "未能加入到《${target.name}》"
                    else -> "已收藏 ${outcome.completed}/${tracks.size} 首到《${target.name}》"
                }
                val isFailure = outcome.missingAccount || outcome.accountChanged || outcome.completed == 0
                _notice.value = message
                AppNoticeCenter.post(message, failure = isFailure)
                if (!outcome.missingAccount && !outcome.accountChanged && outcome.completed == tracks.size) {
                    onCompleted()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _notice.value = "批量收藏未完成"
                AppNoticeCenter.post("批量收藏未完成", failure = true)
            } finally {
                _batchBusy.value = false
            }
        }
    }

    fun addBatchToPlaylist(
        target: PlatformPlaylist,
        selected: List<Song>,
        onCompleted: () -> Unit,
        expectedOwner: String? = null,
    ) {
        val tracks = selected.filter { target.writableForPlayerSong(it) }.distinctBy(Song::platformRowKey)
        if (!target.writable || tracks.isEmpty() || _batchBusy.value) return
        val generation = target.platformData[QISHUI_DIRECTORY_GENERATION].takeIf { target.source == MusicSource.QISHUI }
        _batchBusy.value = true
        viewModelScope.launch {
            try {
                val currentPlatform: suspend () -> String? = {
                    val active = accounts(target.source).first()
                    if (generation != null && active?.credentialGeneration != generation) null
                    else active?.id?.takeIf(String::isNotBlank)
                }
                val outcome = runOwnerBoundBatch(
                    tracks = tracks,
                    initialExpectedOwner = expectedOwner?.takeIf(String::isNotBlank),
                    currentOwner = currentPlatform,
                ) { song, owner ->
                    platformAccount.addToPlaylist(
                        playlist = target,
                        song = song,
                        expectedOwner = owner,
                        expectedCredentialGeneration = generation,
                    )
                    true
                }
                val message = when {
                    outcome.missingAccount -> "请先登录${target.source.displayName}账号，再收藏到歌单"
                    outcome.accountChanged && outcome.completed > 0 ->
                        "账号已变化，批量收藏已停止（此前已收藏 ${outcome.completed} 首）"
                    outcome.accountChanged -> "账号已变化，批量收藏已停止"
                    outcome.failed == 0 -> "已将 ${outcome.completed} 首歌曲收藏到《${target.name}》"
                    outcome.completed == 0 -> "未能加入到《${target.name}》"
                    else -> "已收藏 ${outcome.completed}/${tracks.size} 首到《${target.name}》"
                }
                val isFailure = outcome.missingAccount || outcome.accountChanged || outcome.completed == 0
                _notice.value = message
                AppNoticeCenter.post(message, failure = isFailure)
                if (!outcome.missingAccount && !outcome.accountChanged && outcome.completed == tracks.size) {
                    onCompleted()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _notice.value = "批量收藏未完成"
                AppNoticeCenter.post("批量收藏未完成", failure = true)
            } finally {
                _batchBusy.value = false
            }
        }
    }

    private fun beginAction(song: Song): Boolean {
        val key = song.platformRowKey()
        if (key in _busyKeys.value) return false
        _busyKeys.update { it + key }
        return true
    }

    private fun endAction(song: Song) { _busyKeys.update { it - song.platformRowKey() } }
}

data class CatalogArtistUiState(
    val artist: CatalogArtist? = null,
    val description: String = "",
    val loading: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CatalogArtistViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    private val savedStateHandle: SavedStateHandle,
    private val catalog: MusicCatalogRepository,
    neteaseAccount: NeteaseAccountRepository,
    platformAccount: PlatformAccountRepository,
    remoteMusic: RemoteMusicRepository,
    player: PlayerController,
) : CatalogViewModel(neteaseAccount, platformAccount, remoteMusic, player) {
    private val initial = CatalogRoutes.decodeArtist(savedStateHandle.get<String>("ref"))
    private val _profile = MutableStateFlow(CatalogArtistUiState(artist = initial, error = if (initial == null) "歌手信息已失效，请返回重试" else null))
    val profile: StateFlow<CatalogArtistUiState> = _profile.asStateFlow()
    private val _songs = MutableStateFlow(CatalogSectionState<Song>())
    override val songs: StateFlow<CatalogSectionState<Song>> = _songs.asStateFlow()
    private val _albums = MutableStateFlow(CatalogSectionState<CatalogAlbum>())
    val albums: StateFlow<CatalogSectionState<CatalogAlbum>> = _albums.asStateFlow()
    val albumSort = savedStateHandle.getStateFlow("catalogAlbumSort", CatalogAlbumSort.DEFAULT)
    val albumGrid = savedStateHandle.getStateFlow("catalogAlbumGrid", true)
    private var activeArtist = initial
    private var profileJob: Job? = null
    private var songsJob: Job? = null
    private var albumsJob: Job? = null
    private var loadAllForDownloadJob: Job? = null
    private val _loadingAllForDownload = MutableStateFlow(false)
    val loadingAllForDownload: StateFlow<Boolean> = _loadingAllForDownload.asStateFlow()
    private val songPages = CatalogLoadedPages<Song>(Song::platformRowKey)
    private val albumPages = CatalogLoadedPages<CatalogAlbum>(CatalogAlbum::stableKey)
    private val appliedVersions = mutableMapOf<CatalogMetadataChange, Long>()
    private val activeReads = mutableSetOf<CatalogMetadataChange>()
    private val metadataStates = mutableMapOf<CatalogMetadataChange, MetadataRefreshState>()
    private val _refreshState = MutableStateFlow(MetadataRefreshState())
    val refreshState: StateFlow<MetadataRefreshState> = _refreshState.asStateFlow()

    fun setAlbumSort(sort: CatalogAlbumSort) {
        savedStateHandle["catalogAlbumSort"] = sort
        if (sort != CatalogAlbumSort.DEFAULT) loadAlbums()
    }

    fun toggleAlbumLayout() { savedStateHandle["catalogAlbumGrid"] = !albumGrid.value }

    init {
        viewModelScope.launch { catalog.metadataChanges.collect(::onMetadataChanged) }
        initial?.let { artist -> viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordArtist(artist) } }
        reloadPages(force = false)
    }

    internal fun bind(artist: CatalogArtist) {
        if (activeArtist?.stableKey == artist.stableKey) return
        routeRevision++
        clearNotice()
        profileJob?.cancel()
        songsJob?.cancel()
        albumsJob?.cancel()
        loadAllForDownloadJob?.cancel()
        _loadingAllForDownload.value = false
        activeArtist = artist
        songPages.clear()
        albumPages.clear()
        activeReads.clear()
        metadataStates.clear()
        appliedVersions.clear()
        _refreshState.value = MetadataRefreshState()
        _profile.value = CatalogArtistUiState(artist = artist)
        _songs.value = CatalogSectionState()
        _albums.value = CatalogSectionState()
        viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordArtist(artist) }
        reloadPages(force = false)
    }

    override suspend fun readPlaybackPage(offset: Int) = activeArtist?.let { catalog.getArtistSongs(it, offset, 30) }
    internal override fun queueLabel(): String = "${_profile.value.artist?.name.orEmpty()} · ${catalogSongsTitle(_profile.value.artist?.source ?: MusicSource.NETEASE, true)}"

    fun reload() = reloadPages(force = true)

    private fun reloadPages(force: Boolean) {
        loadAllForDownloadJob?.cancel()
        _loadingAllForDownload.value = false
        loadProfile(force)
        loadSongs(reset = true, force = force)
        if (force) {
            loadAlbums(reset = true, force = true)
        } else {
            val revision = routeRevision
            albumsJob?.cancel()
            albumsJob = viewModelScope.launch {
                kotlinx.coroutines.delay(380L)
                if (revision == routeRevision) loadAlbums(reset = true, force = false)
            }
        }
    }

    fun loadProfile() = loadProfile(force = true)

    private fun loadProfile(force: Boolean) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        val request = request(artist, CatalogMetadataKind.ARTIST)
        val appliedBefore = appliedVersion(request)
        if (_profile.value.loading) return
        _profile.update { it.copy(loading = true, error = null) }
        activeReads.add(request)
        profileJob = viewModelScope.launch {
            try {
                val detail = catalog.getArtist(artist, force)
                if (!owns(artist, revision)) return@launch
                if (appliedVersion(request) == appliedBefore) _profile.value = CatalogArtistUiState(detail.artist, detail.description)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (owns(artist, revision) && appliedVersion(request) == appliedBefore) {
                    _profile.update { it.copy(error = catalogMessage(error, "歌手资料加载失败，请重试")) }
                }
            } finally {
                if (owns(artist, revision)) {
                    activeReads.remove(request)
                    updateRefresh(request, catalog.metadataRefreshState(request))
                    _profile.update { it.copy(loading = false) }
                }
            }
        }
    }

    internal fun refreshSongs() = loadSongs(reset = true, force = true, userRefresh = true)

    fun loadSongs(reset: Boolean = false, force: Boolean = false, userRefresh: Boolean = false) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        val before = _songs.value
        if (before.loading || _loadingAllForDownload.value) return
        val offset = if (reset || !before.initialized) 0 else before.retryOffset ?: before.nextOffset ?: before.stalledOffset ?: return
        val request = request(artist, CatalogMetadataKind.ARTIST_SONGS, offset, 30)
        val appliedBefore = appliedVersion(request)
        _songs.value = before.copy(loading = true, error = null, refreshing = userRefresh)
        activeReads.add(request)
        songsJob = viewModelScope.launch {
            try {
                val page = catalog.getArtistSongs(artist, offset, 30, force || before.retryOffset == offset || before.stalledOffset == offset)
                if (!owns(artist, revision)) return@launch
                if (appliedVersion(request) == appliedBefore) _songs.value = songPages.record(request, page, _songs.value)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (owns(artist, revision) && appliedVersion(request) == appliedBefore && songPages.acceptsCompletion(request, _songs.value)) {
                    val message = catalogMessage(error, "歌曲加载失败，请重试")
                    _songs.value = catalogSectionFailure(_songs.value, message, offset)
                    if (userRefresh) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (owns(artist, revision)) {
                    activeReads.remove(request)
                    updateRefresh(request, if (songPages.acceptsCompletion(request, _songs.value))
                        catalog.metadataRefreshState(request) else MetadataRefreshState())
                    _songs.update { it.copy(loading = false, refreshing = false) }
                }
            }
        }
    }

    fun loadAllSongsForDownload(onResult: (CatalogLoadAllResult) -> Unit) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        if (_loadingAllForDownload.value) return
        val initial = _songs.value
        if (initial.isPaginationComplete) {
            val ready = initial.items.distinctBy(Song::stableKey)
            if (ready.isNotEmpty()) onResult(CatalogLoadAllResult.Complete(ready))
            return
        }
        _loadingAllForDownload.value = true
        loadAllForDownloadJob = viewModelScope.launch {
            val result = try {
                songsJob?.join()
                if (!owns(artist, revision)) return@launch
                val afterJoin = _songs.value
                if (afterJoin.nextOffset != null || !afterJoin.initialized || afterJoin.retryOffset != null || afterJoin.stalledOffset != null) {
                    AppNoticeCenter.post("正在加载歌手全部歌曲…")
                }
                runCatalogLoadAll(
                    isOwnerCurrent = { owns(artist, revision) },
                    readState = { _songs.value },
                    writeState = { _songs.value = it },
                    fetchPage = { offset, force ->
                        val request = request(artist, CatalogMetadataKind.ARTIST_SONGS, offset, 30)
                        val appliedBefore = appliedVersion(request)
                        activeReads.add(request)
                        val page = try {
                            catalog.getArtistSongs(artist, offset, 30, force)
                        } finally {
                            if (owns(artist, revision)) {
                                activeReads.remove(request)
                                updateRefresh(
                                    request,
                                    if (songPages.acceptsCompletion(request, _songs.value)) {
                                        catalog.metadataRefreshState(request)
                                    } else MetadataRefreshState(),
                                )
                            }
                        }
                        page to (appliedVersion(request) == appliedBefore)
                    },
                    recordPage = { offset, page, previous ->
                        songPages.record(request(artist, CatalogMetadataKind.ARTIST_SONGS, offset, 30), page, previous)
                    },
                    overflowMessage = "歌曲数量超过单次自动加载上限（$MAX_CATALOG_DOWNLOAD_PAGES 页），仍有未加载曲目",
                    fallbackErrorMessage = "歌曲加载失败，请重试",
                )
            } finally {
                if (owns(artist, revision)) {
                    _songs.update { it.copy(loading = false, refreshing = false) }
                    _loadingAllForDownload.value = false
                }
            }
            if (!owns(artist, revision) || result == null) return@launch
            when (result) {
                is CatalogLoadAllResult.Incomplete -> onResult(result)
                is CatalogLoadAllResult.Complete -> if (result.songs.isNotEmpty()) {
                    onResult(result)
                } else {
                    AppNoticeCenter.post("暂未获取到可下载的歌曲", failure = true)
                }
            }
        }
    }

    fun loadAlbums(reset: Boolean = false, force: Boolean = false) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        val before = _albums.value
        if (before.loading) return
        var offset = if (reset || !before.initialized) 0 else before.retryOffset ?: before.nextOffset ?: return
        var appliedBefore = 0L
        _albums.value = before.copy(loading = true, error = null)
        albumsJob = viewModelScope.launch {
            try {
                do {
                    val request = request(artist, CatalogMetadataKind.ARTIST_ALBUMS, offset, 24)
                    appliedBefore = appliedVersion(request)
                    activeReads.add(request)
                    val page = try {
                        catalog.getArtistAlbums(artist, offset, 24, force || before.retryOffset == offset)
                    } finally {
                        if (owns(artist, revision)) {
                            activeReads.remove(request)
                            updateRefresh(request, if (albumPages.acceptsCompletion(request, _albums.value))
                                catalog.metadataRefreshState(request) else MetadataRefreshState())
                        }
                    }
                    if (!owns(artist, revision)) return@launch
                    val merged = if (appliedVersion(request) == appliedBefore) albumPages.record(request, page, _albums.value) else _albums.value
                    // Non-default sorting covers the complete album index, not just the
                    // first page. Keep partial results visible and failures retryable.
                    val next = merged.nextOffset.takeIf { albumSort.value != CatalogAlbumSort.DEFAULT }
                    _albums.value = merged.copy(loading = next != null)
                    if (next == null) break
                    offset = next
                } while (true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val failedRequest = request(artist, CatalogMetadataKind.ARTIST_ALBUMS, offset, 24)
                if (owns(artist, revision) && appliedVersion(failedRequest) == appliedBefore && albumPages.acceptsCompletion(failedRequest, _albums.value)) {
                    _albums.value = catalogSectionFailure(_albums.value, catalogMessage(error, "专辑加载失败，请重试"), offset)
                }
            } finally {
                if (owns(artist, revision)) _albums.update { it.copy(loading = false) }
            }
        }
    }

    private fun request(artist: CatalogArtist, kind: CatalogMetadataKind, offset: Int = 0, limit: Int = 0) =
        CatalogMetadataChange(artist.source, kind, artist.id, artist.secondaryId, offset, limit)

    private fun owns(artist: CatalogArtist, revision: Long): Boolean =
        routeRevision == revision && activeArtist?.stableKey == artist.stableKey

    private fun updateRefresh(request: CatalogMetadataChange, state: MetadataRefreshState) {
        metadataStates[request.catalogRequestIdentity()] = state
        _refreshState.value = catalogRefreshSummary(metadataStates.values)
    }

    private fun appliedVersion(request: CatalogMetadataChange): Long = appliedVersions[request.catalogRequestIdentity()] ?: 0L

    private fun markApplied(request: CatalogMetadataChange) {
        appliedVersions[request.catalogRequestIdentity()] = appliedVersion(request) + 1L
    }

    private suspend fun onMetadataChanged(event: CatalogMetadataChange) {
        val artist = activeArtist ?: return
        val revision = routeRevision
        val request = event.catalogRequestIdentity()
        if (request.source != artist.source || request.referenceId != artist.id || request.secondaryId != artist.secondaryId) return
        val loaded = when (request.kind) {
            CatalogMetadataKind.ARTIST -> true
            CatalogMetadataKind.ARTIST_SONGS -> songPages.accepts(request)
            CatalogMetadataKind.ARTIST_ALBUMS -> albumPages.accepts(request)
            else -> false
        }
        if (!loaded && request !in activeReads) return
        updateRefresh(request, catalog.metadataRefreshState(request))
        if (!event.contentUpdated) return
        try {
            when (request.kind) {
                CatalogMetadataKind.ARTIST -> {
                    val detail = catalog.getArtist(artist)
                    if (owns(artist, revision)) {
                        _profile.update { it.copy(artist = detail.artist, description = detail.description, error = null) }
                        markApplied(request)
                    }
                }
                CatalogMetadataKind.ARTIST_SONGS -> {
                    val page = catalog.getArtistSongs(artist, request.offset, request.limit)
                    if (owns(artist, revision)) {
                        val current = _songs.value
                        _songs.value = if (songPages.accepts(request)) songPages.replace(request, page, current)
                            else songPages.record(request, page, current).copy(loading = current.loading, refreshing = current.refreshing)
                        markApplied(request)
                    }
                }
                CatalogMetadataKind.ARTIST_ALBUMS -> {
                    val page = catalog.getArtistAlbums(artist, request.offset, request.limit)
                    if (owns(artist, revision)) {
                        val current = _albums.value
                        _albums.value = if (albumPages.accepts(request)) albumPages.replace(request, page, current)
                            else albumPages.record(request, page, current).copy(loading = current.loading)
                        markApplied(request)
                    }
                }
                else -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (owns(artist, revision)) updateRefresh(request,
                event.state.copy(errorMessage = catalogMessage(error, "资料暂时无法更新，请稍后重试")))
        }
    }
}

data class CatalogAlbumUiState(
    val album: CatalogAlbum? = null,
    val description: String = "",
    val loading: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CatalogAlbumViewModel @Inject constructor(
    private val libraryHistory: com.songguomusic.app.data.prefs.LibraryHistoryRepository,
    savedStateHandle: SavedStateHandle,
    private val catalog: MusicCatalogRepository,
    neteaseAccount: NeteaseAccountRepository,
    platformAccount: PlatformAccountRepository,
    remoteMusic: RemoteMusicRepository,
    player: PlayerController,
) : CatalogViewModel(neteaseAccount, platformAccount, remoteMusic, player) {
    private val initial = CatalogRoutes.decodeAlbum(savedStateHandle.get<String>("ref"))
    private val _profile = MutableStateFlow(CatalogAlbumUiState(album = initial, error = if (initial == null) "专辑信息已失效，请返回重试" else null))
    val profile: StateFlow<CatalogAlbumUiState> = _profile.asStateFlow()
    private val _songs = MutableStateFlow(CatalogSectionState<Song>())
    override val songs: StateFlow<CatalogSectionState<Song>> = _songs.asStateFlow()
    private var activeAlbum = initial
    private var profileJob: Job? = null
    private var songsJob: Job? = null
    private var loadAllForDownloadJob: Job? = null
    private val _loadingAllForDownload = MutableStateFlow(false)
    val loadingAllForDownload: StateFlow<Boolean> = _loadingAllForDownload.asStateFlow()
    private val songPages = CatalogLoadedPages<Song>(Song::platformRowKey)
    private val appliedVersions = mutableMapOf<CatalogMetadataChange, Long>()
    private var bundlePopulatesSongs = false
    private val activeReads = mutableSetOf<CatalogMetadataChange>()
    private val metadataStates = mutableMapOf<CatalogMetadataChange, MetadataRefreshState>()
    private val _refreshState = MutableStateFlow(MetadataRefreshState())
    val refreshState: StateFlow<MetadataRefreshState> = _refreshState.asStateFlow()

    init {
        viewModelScope.launch { catalog.metadataChanges.collect(::onMetadataChanged) }
        initial?.let { album -> viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordAlbum(album) } }
        loadAlbumBundle(includeSongs = true, force = false)
    }

    internal fun bind(album: CatalogAlbum) {
        if (activeAlbum?.stableKey == album.stableKey) return
        routeRevision++
        clearNotice()
        profileJob?.cancel()
        songsJob?.cancel()
        loadAllForDownloadJob?.cancel()
        _loadingAllForDownload.value = false
        activeAlbum = album
        songPages.clear()
        appliedVersions.clear()
        bundlePopulatesSongs = false
        activeReads.clear()
        metadataStates.clear()
        _refreshState.value = MetadataRefreshState()
        _profile.value = CatalogAlbumUiState(album = album)
        _songs.value = CatalogSectionState()
        viewModelScope.launch { kotlinx.coroutines.delay(420L); libraryHistory.recordAlbum(album) }
        loadAlbumBundle(includeSongs = true, force = false)
    }

    override suspend fun readPlaybackPage(offset: Int) = activeAlbum?.let { catalog.getAlbumSongs(it, offset, 30) }
    internal override fun queueLabel(): String = "${_profile.value.album?.name.orEmpty()} · 专辑"

    fun reload() {
        loadAllForDownloadJob?.cancel()
        _loadingAllForDownload.value = false
        loadAlbumBundle(includeSongs = true, force = true)
    }

    fun loadProfile() = loadAlbumBundle(includeSongs = !_songs.value.initialized, force = true)

    private fun loadAlbumBundle(includeSongs: Boolean, force: Boolean) {
        val album = activeAlbum ?: return
        val revision = routeRevision
        val request = request(album, CatalogMetadataKind.ALBUM)
        val appliedBefore = appliedVersion(request)
        if (_profile.value.loading) return
        val beforeSongs = _songs.value
        val populateSongs = includeSongs && !beforeSongs.loading && (songPages.isEmpty || songPages.accepts(request))
        bundlePopulatesSongs = populateSongs
        _profile.update { it.copy(loading = true, error = null) }
        if (populateSongs) _songs.value = beforeSongs.copy(loading = true, error = null)
        if (includeSongs && !populateSongs && !beforeSongs.loading) loadSongs(reset = true, force = force)
        activeReads.add(request)
        profileJob = viewModelScope.launch {
            try {
                val detail = catalog.getAlbum(album, force)
                if (!owns(album, revision)) return@launch
                if (appliedVersion(request) == appliedBefore) {
                    _profile.value = CatalogAlbumUiState(detail.album, detail.description)
                    // Album responses already carry their first track page. Reuse it on initial load.
                    if (populateSongs) _songs.value = songPages.record(request, detail.songs, _songs.value)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!owns(album, revision)) return@launch
                if (appliedVersion(request) != appliedBefore) return@launch
                _profile.update { it.copy(error = catalogMessage(error, "专辑资料加载失败，请重试")) }
                if (populateSongs) {
                    // Metadata failure must not block an independently available song section.
                    _songs.update { it.copy(loading = false) }
                    loadSongs(reset = true, force = force)
                }
            } finally {
                if (owns(album, revision)) {
                    activeReads.remove(request)
                    bundlePopulatesSongs = false
                    updateRefresh(request, catalog.metadataRefreshState(request))
                    _profile.update { it.copy(loading = false) }
                    if (populateSongs && songsJob?.isActive != true) _songs.update { it.copy(loading = false) }
                }
            }
        }
    }

    internal fun refreshSongs() = loadSongs(reset = true, force = true, userRefresh = true)

    fun loadSongs(reset: Boolean = false, force: Boolean = false, userRefresh: Boolean = false) {
        val album = activeAlbum ?: return
        val revision = routeRevision
        val before = _songs.value
        if (before.loading || _loadingAllForDownload.value) return
        val offset = if (reset || !before.initialized) 0 else before.retryOffset ?: before.nextOffset ?: before.stalledOffset ?: return
        val request = request(album, CatalogMetadataKind.ALBUM_SONGS, offset, 30)
        val appliedBefore = appliedVersion(request)
        _songs.value = before.copy(loading = true, error = null, refreshing = userRefresh)
        activeReads.add(request)
        songsJob = viewModelScope.launch {
            try {
                val page = catalog.getAlbumSongs(album, offset, 30, force || before.retryOffset == offset || before.stalledOffset == offset)
                if (!owns(album, revision)) return@launch
                if (appliedVersion(request) == appliedBefore) _songs.value = songPages.record(request, page, _songs.value)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (owns(album, revision) && appliedVersion(request) == appliedBefore && songPages.acceptsCompletion(request, _songs.value)) {
                    val message = catalogMessage(error, "专辑曲目加载失败，请重试")
                    _songs.value = catalogSectionFailure(_songs.value, message, offset)
                    if (userRefresh) AppNoticeCenter.post(message, failure = true)
                }
            } finally {
                if (owns(album, revision)) {
                    activeReads.remove(request)
                    updateRefresh(request, if (songPages.acceptsCompletion(request, _songs.value))
                        catalog.metadataRefreshState(request) else MetadataRefreshState())
                    _songs.update { it.copy(loading = false, refreshing = false) }
                }
            }
        }
    }

    fun loadAllSongsForDownload(onResult: (CatalogLoadAllResult) -> Unit) {
        val album = activeAlbum ?: return
        val revision = routeRevision
        if (_loadingAllForDownload.value) return
        val initial = _songs.value
        if (initial.isPaginationComplete) {
            val ready = initial.items.distinctBy(Song::stableKey)
            if (ready.isNotEmpty()) onResult(CatalogLoadAllResult.Complete(ready))
            return
        }
        _loadingAllForDownload.value = true
        loadAllForDownloadJob = viewModelScope.launch {
            val result = try {
                if (bundlePopulatesSongs) profileJob?.join()
                songsJob?.join()
                if (!owns(album, revision)) return@launch
                val afterJoin = _songs.value
                if (afterJoin.nextOffset != null || !afterJoin.initialized || afterJoin.retryOffset != null || afterJoin.stalledOffset != null) {
                    AppNoticeCenter.post("正在加载专辑全部曲目…")
                }
                runCatalogLoadAll(
                    isOwnerCurrent = { owns(album, revision) },
                    readState = { _songs.value },
                    writeState = { _songs.value = it },
                    fetchPage = { offset, force ->
                        val request = request(album, CatalogMetadataKind.ALBUM_SONGS, offset, 30)
                        val appliedBefore = appliedVersion(request)
                        activeReads.add(request)
                        val page = try {
                            catalog.getAlbumSongs(album, offset, 30, force)
                        } finally {
                            if (owns(album, revision)) {
                                activeReads.remove(request)
                                updateRefresh(
                                    request,
                                    if (songPages.acceptsCompletion(request, _songs.value)) {
                                        catalog.metadataRefreshState(request)
                                    } else MetadataRefreshState(),
                                )
                            }
                        }
                        page to (appliedVersion(request) == appliedBefore)
                    },
                    recordPage = { offset, page, previous ->
                        songPages.record(request(album, CatalogMetadataKind.ALBUM_SONGS, offset, 30), page, previous)
                    },
                    overflowMessage = "曲目数量超过单次自动加载上限（$MAX_CATALOG_DOWNLOAD_PAGES 页），仍有未加载曲目",
                    fallbackErrorMessage = "专辑曲目加载失败，请重试",
                )
            } finally {
                if (owns(album, revision)) {
                    _songs.update { it.copy(loading = false, refreshing = false) }
                    _loadingAllForDownload.value = false
                }
            }
            if (!owns(album, revision) || result == null) return@launch
            when (result) {
                is CatalogLoadAllResult.Incomplete -> onResult(result)
                is CatalogLoadAllResult.Complete -> if (result.songs.isNotEmpty()) {
                    onResult(result)
                } else {
                    AppNoticeCenter.post("暂未获取到可下载的专辑曲目", failure = true)
                }
            }
        }
    }

    private fun request(album: CatalogAlbum, kind: CatalogMetadataKind, offset: Int = 0, limit: Int = 0) =
        CatalogMetadataChange(album.source, kind, album.id, album.secondaryId, offset, limit)

    private fun owns(album: CatalogAlbum, revision: Long): Boolean =
        routeRevision == revision && activeAlbum?.stableKey == album.stableKey

    private fun updateRefresh(request: CatalogMetadataChange, state: MetadataRefreshState) {
        metadataStates[request.catalogRequestIdentity()] = state
        _refreshState.value = catalogRefreshSummary(metadataStates.values)
    }

    private fun appliedVersion(request: CatalogMetadataChange): Long = appliedVersions[request.catalogRequestIdentity()] ?: 0L

    private fun markApplied(request: CatalogMetadataChange) {
        appliedVersions[request.catalogRequestIdentity()] = appliedVersion(request) + 1L
    }

    private suspend fun onMetadataChanged(event: CatalogMetadataChange) {
        val album = activeAlbum ?: return
        val revision = routeRevision
        val request = event.catalogRequestIdentity()
        if (request.source != album.source || request.referenceId != album.id || request.secondaryId != album.secondaryId) return
        if (request.kind != CatalogMetadataKind.ALBUM && request.kind != CatalogMetadataKind.ALBUM_SONGS) return
        if (request.kind == CatalogMetadataKind.ALBUM_SONGS && !songPages.accepts(request) && request !in activeReads) return
        updateRefresh(request, catalog.metadataRefreshState(request))
        if (!event.contentUpdated) return
        try {
            when (request.kind) {
                CatalogMetadataKind.ALBUM -> {
                    val detail = catalog.getAlbum(album)
                    if (!owns(album, revision)) return
                    _profile.update { it.copy(album = detail.album, description = detail.description, error = null) }
                    val current = _songs.value
                    _songs.value = when {
                        songPages.accepts(request) -> songPages.replace(request, detail.songs, current)
                        bundlePopulatesSongs && request in activeReads -> songPages.record(request, detail.songs, current).copy(loading = current.loading)
                        else -> current
                    }
                    markApplied(request)
                }
                CatalogMetadataKind.ALBUM_SONGS -> {
                    val page = catalog.getAlbumSongs(album, request.offset, request.limit)
                    if (owns(album, revision)) {
                        val current = _songs.value
                        _songs.value = if (songPages.accepts(request)) songPages.replace(request, page, current)
                            else songPages.record(request, page, current).copy(loading = current.loading, refreshing = current.refreshing)
                        markApplied(request)
                    }
                }
                else -> Unit
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (owns(album, revision)) updateRefresh(request,
                event.state.copy(errorMessage = catalogMessage(error, "资料暂时无法更新，请稍后重试")))
        }
    }
}

private fun catalogMessage(error: Throwable, fallback: String): String =
    (error as? CatalogLoadException)?.message ?: fallback
