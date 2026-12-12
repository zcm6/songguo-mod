package com.songguomusic.app.ui.screens.mine

import androidx.compose.runtime.Immutable
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.prefs.MineModule
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.LibraryCategory
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.NeteaseSession
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.belongsToQishuiLibrary
import com.songguomusic.app.data.remote.QishuiLibraryCollectionState
import com.songguomusic.app.data.remote.QishuiLibraryKind
import com.songguomusic.app.data.remote.QishuiPlaylistOwnership
import com.songguomusic.app.data.remote.mergeQishuiLibraryRows
import com.songguomusic.app.data.remote.qishuiFromLikedTracks
import com.songguomusic.app.data.remote.qishuiInCollection
import com.songguomusic.app.data.remote.qishuiLibraryKind
import com.songguomusic.app.data.remote.qishuiNativePlaylistId
import com.songguomusic.app.data.remote.qishuiOwnership
import com.songguomusic.app.data.remote.qishuiTrackListAvailable
import com.songguomusic.app.data.remote.qishuiTrackListNote
import com.songguomusic.app.data.remote.validQishuiId
import com.songguomusic.app.data.remote.RemotePlaylist
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID

@Immutable
internal data class MusicAccountUiModel(
    val source: MusicSource,
    val loggedIn: Boolean,
    val nickname: String,
    val avatarUrl: String,
    val isVip: Boolean,
    val writeReady: Boolean,
    val playlistCount: Int,
    val loading: Boolean,
    val statusMessage: String,
    val checkedInToday: Boolean = false,
)

internal sealed interface PlaylistDestination {
    data class Album(val album: CatalogAlbum) : PlaylistDestination
    data class Artist(val artist: CatalogArtist) : PlaylistDestination
    data object LocalLibrary : PlaylistDestination
    data class LocalPlaylist(val id: Long) : PlaylistDestination
    data class NeteasePlaylist(val id: Long) : PlaylistDestination
    data class Platform(val playlist: PlatformPlaylist) : PlaylistDestination
}

internal fun pluginLibraryItems(
    playlists: List<PlatformPlaylist>,
    category: LibraryCategory,
): List<UnifiedPlaylistUiModel> = playlists.map { playlist ->
    val collectionType = when (category) {
        LibraryCategory.ALBUMS -> "专辑"
        LibraryCategory.ARTISTS -> "歌手"
        else -> null
    }
    UnifiedPlaylistUiModel(
        stableKey = "PLUGIN:${playlist.id}",
        source = MusicSource.PLUGIN,
        name = playlist.name,
        songCount = playlist.trackCount,
        artworkUrl = playlist.artworkUrl,
        destination = PlaylistDestination.Platform(playlist),
        owned = playlist.owned,
        countsAsPlaylist = collectionType == null,
        descriptionOverride = when {
            collectionType != null -> buildList {
                add(collectionType)
                if (playlist.trackCount > 0) add("${playlist.trackCount} 首")
                if (playlist.creatorName.isNotBlank()) add(playlist.creatorName)
            }.joinToString(" · ")
            playlist.trackCount < 0 -> ""
            else -> null
        },
    )
}

@Immutable
internal data class UnifiedPlaylistUiModel(
    val stableKey: String,
    val source: MusicSource,
    val name: String,
    val songCount: Int,
    val artworkUrl: String = "",
    val detail: String = "",
    val destination: PlaylistDestination?,
    val localEntity: PlaylistEntity? = null,
    val countsAsPlaylist: Boolean = true,
    val owned: Boolean = true,
    val descriptionOverride: String? = null,
    val qishuiCatalogEntry: PlatformPlaylist? = null,
)

internal val UnifiedPlaylistUiModel.qishuiPlaylist: PlatformPlaylist?
    get() = qishuiCatalogEntry ?: (destination as? PlaylistDestination.Platform)?.playlist?.takeIf { it.source == MusicSource.QISHUI }

internal val UnifiedPlaylistUiModel.qishuiKind: QishuiLibraryKind? get() = qishuiPlaylist?.qishuiLibraryKind

/** “我的” also holds directory rows whose provider hasn't identified an owner. */
internal fun UnifiedPlaylistUiModel.isMineEntry(): Boolean {
    val row = qishuiPlaylist ?: return owned
    return when (row.qishuiLibraryKind) {
        QishuiLibraryKind.PLAYLIST -> row.qishuiOwnership == QishuiPlaylistOwnership.OWNED ||
            row.qishuiOwnership == QishuiPlaylistOwnership.UNKNOWN && !row.qishuiInCollection
        QishuiLibraryKind.LIKED_TRACKS -> true
        QishuiLibraryKind.ALBUM, QishuiLibraryKind.ARTIST -> false
    }
}

internal fun UnifiedPlaylistUiModel.isCollectedPlaylist(): Boolean {
    val row = qishuiPlaylist ?: return countsAsPlaylist &&
        (!owned || destination is PlaylistDestination.LocalPlaylist && destination.id == FAVORITES_PLAYLIST_ID)
    return when (row.qishuiLibraryKind) {
        QishuiLibraryKind.PLAYLIST -> row.qishuiOwnership == QishuiPlaylistOwnership.COLLECTED || row.qishuiInCollection
        QishuiLibraryKind.LIKED_TRACKS -> true
        QishuiLibraryKind.ALBUM, QishuiLibraryKind.ARTIST -> false
    }
}

internal fun UnifiedPlaylistUiModel.rowDescription(): String = descriptionOverride ?: buildList {
    if (songCount >= 0) add("$songCount 首")
    if (detail.isNotBlank()) add(detail)
    if (destination == null) add("仅同步目录")
}.joinToString(" · ")

/** “全部”保持原有的新建本地歌单语义；明确选中平台时才写入对应云端。 */
internal fun playlistCreationTarget(selectedSource: MusicSource?): MusicSource =
    selectedSource ?: MusicSource.LOCAL

internal fun supportsPlaylistCreation(source: MusicSource): Boolean =
    source in setOf(MusicSource.LOCAL, MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI, MusicSource.BODIAN)

/** Refresh the selected account, or every connected account while the combined tab is visible. */
internal fun accountPlaylistRefreshTargets(
    selectedSource: MusicSource?,
    availableSources: List<MusicSource>,
): List<MusicSource> {
    val connectedAccounts = availableSources.filter { source ->
        source in setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI, MusicSource.BODIAN)
    }
    return selectedSource?.takeIf(connectedAccounts::contains)?.let(::listOf)
        ?: if (selectedSource == null) connectedAccounts else emptyList()
}

/**
 * 来源入口跟随登录态，而不是跟随当前是否已经有歌单。
 * 这样一个刚登录、云端目录为空的账号也能创建自己的第一张歌单。
 */
internal fun availablePlaylistSources(
    neteaseLoggedIn: Boolean,
    loggedPlatformSources: Set<MusicSource>,
): List<MusicSource> = listOf(
    MusicSource.NETEASE,
    MusicSource.KUGOU,
    MusicSource.QQ,
    MusicSource.QISHUI,
    MusicSource.BODIAN,
    MusicSource.LOCAL,
).filter { source ->
    when (source) {
        MusicSource.NETEASE -> neteaseLoggedIn
        MusicSource.LOCAL -> true
        else -> source in loggedPlatformSources
    }
}

/**
 * Preserve every provider's native order while avoiding a new sequence of large platform blocks.
 * Account-card reordering intentionally does not affect this content order.
 */
internal fun interleavePlaylistsBySource(items: List<UnifiedPlaylistUiModel>): List<UnifiedPlaylistUiModel> {
    val sourceOrder = listOf(
        MusicSource.NETEASE,
        MusicSource.KUGOU,
        MusicSource.QQ,
        MusicSource.LOCAL,
        MusicSource.QISHUI,
        MusicSource.BODIAN,
    )
    val groups = sourceOrder.associateWith { source ->
        items.asSequence()
            .filter { it.source == source }
            .distinctBy(UnifiedPlaylistUiModel::stableKey)
            .toList()
    }
    val maximum = groups.values.maxOfOrNull { it.size } ?: 0
    return buildList(items.size) {
        repeat(maximum) { index ->
            sourceOrder.forEach { source -> groups.getValue(source).getOrNull(index)?.let(::add) }
        }
    }
}

/**
 * Applies the user's persisted master order to the playlists that are currently available.
 *
 * Persisted keys that temporarily disappear (for example while an account is signed out or a
 * provider refresh fails) deliberately stay in the master order. New playlists are appended in
 * the provider baseline order until the next drag persists the reconciled order.
 */
internal fun applyPlaylistOrder(
    items: List<UnifiedPlaylistUiModel>,
    savedOrder: List<String>,
): List<UnifiedPlaylistUiModel> {
    val uniqueItems = items.distinctBy(UnifiedPlaylistUiModel::stableKey)
    val byKey = uniqueItems.associateBy(UnifiedPlaylistUiModel::stableKey)
    return mergePlaylistOrder(savedOrder, uniqueItems.map(UnifiedPlaylistUiModel::stableKey))
        .mapNotNull(byKey::get)
}

/** Keeps stale saved keys, removes malformed duplicates, and appends genuinely new keys. */
internal fun mergePlaylistOrder(
    savedOrder: List<String>,
    currentBaselineKeys: List<String>,
): List<String> = buildList {
    val seen = HashSet<String>()
    (savedOrder + currentBaselineKeys).forEach { rawKey ->
        if (rawKey.isNotBlank() && seen.add(rawKey)) add(rawKey)
    }
}

/**
 * Reorders only the currently visible projection and replaces those slots in the master order.
 * Hidden providers and temporarily unavailable playlists therefore keep their exact positions.
 */
internal fun reorderPlaylistProjection(
    savedOrder: List<String>,
    currentKeys: List<String>,
    visibleKeys: List<String>,
    fromIndex: Int,
    toIndex: Int,
): List<String> {
    val master = mergePlaylistOrder(savedOrder, currentKeys)
    val visible = visibleKeys.distinct().filter(master::contains)
    if (fromIndex !in visible.indices || toIndex !in visible.indices || fromIndex == toIndex) {
        return master
    }

    val reordered = visible.toMutableList().apply {
        add(toIndex, removeAt(fromIndex))
    }
    val visibleSet = visible.toHashSet()
    val replacements = reordered.iterator()
    return master.map { key ->
        if (key in visibleSet) replacements.next() else key
    }
}

internal fun buildMusicAccountModels(
    order: List<MineModule>,
    neteaseSession: NeteaseSession?,
    platformSessions: Map<MusicSource, PlatformSession?>,
    neteasePlaylistCount: Int,
    platformPlaylistCounts: Map<MusicSource, Int>,
    loadingSources: Set<MusicSource>,
): List<MusicAccountUiModel> = order.mapNotNull { module ->
    val source = module.accountSource() ?: return@mapNotNull null
    if (source == MusicSource.SPOTIFY) return@mapNotNull null
    if (source == MusicSource.NETEASE) {
        MusicAccountUiModel(
            source = source,
            loggedIn = neteaseSession != null,
            nickname = neteaseSession?.profile?.nickname.orEmpty(),
            avatarUrl = neteaseSession?.profile?.avatarUrl.orEmpty(),
            isVip = (neteaseSession?.profile?.vipType ?: 0) > 0,
            writeReady = neteaseSession != null,
            playlistCount = neteasePlaylistCount,
            loading = source in loadingSources,
            statusMessage = "登录后管理云端歌单",
        )
    } else {
        val session = platformSessions[source]
        MusicAccountUiModel(
            source = source,
            loggedIn = session?.loggedIn == true,
            nickname = session?.nickname.orEmpty(),
            avatarUrl = session?.avatarUrl.orEmpty(),
            isVip = session?.vipKnown == true && session.vipType > 0,
            writeReady = session?.writeReady == true,
            playlistCount = platformPlaylistCounts[source] ?: 0,
            loading = source in loadingSources,
            statusMessage = session?.message?.takeIf(String::isNotBlank)
                ?: "登录后同步账号音乐",
            checkedInToday = session?.checkedInToday == true,
        )
    }
}

internal fun PlatformSession.hasQishuiLibraryIdentity(): Boolean =
    source == MusicSource.QISHUI && loggedIn && validQishuiId(userId) && credentialGeneration.isNotBlank()

internal fun PlatformPlaylist.canOpenForQishuiSession(session: PlatformSession?): Boolean =
    session != null && session.hasQishuiLibraryIdentity() && belongsToQishuiLibrary(session.userId, session.credentialGeneration)

internal fun QishuiLibraryCollectionState.forSession(session: PlatformSession?): QishuiLibraryCollectionState? =
    takeIf { session != null && session.hasQishuiLibraryIdentity() && accountId == session.userId && generation == session.credentialGeneration }

internal data class QishuiLibraryFeedback(val emptyMessage: String, val issue: String? = null)

/** Both saved entities and credits from the heart list contribute to the album and artist tabs. */
internal fun QishuiLibraryCollectionState.refreshFor(category: LibraryCategory): MetadataRefreshState {
    if (sectionWarnings.isEmpty() || refresh.isRefreshing) return refresh
    val kinds = when (category) {
        LibraryCategory.COLLECTED -> listOf(QishuiLibraryKind.PLAYLIST, QishuiLibraryKind.LIKED_TRACKS)
        LibraryCategory.ALBUMS -> listOf(QishuiLibraryKind.ALBUM, QishuiLibraryKind.LIKED_TRACKS)
        LibraryCategory.ARTISTS -> listOf(QishuiLibraryKind.ARTIST, QishuiLibraryKind.LIKED_TRACKS)
        LibraryCategory.RECENT -> QishuiLibraryKind.entries
        LibraryCategory.CREATED -> emptyList()
    }
    val issues = kinds.mapNotNull(sectionWarnings::get).distinct()
    return refresh.copy(isCached = refresh.isCached && kinds.any { it !in confirmedKinds },
        errorMessage = issues.takeIf { it.isNotEmpty() }?.joinToString("\n"))
}

internal fun qishuiLibraryFeedback(
    category: LibraryCategory, session: PlatformSession?, directory: MetadataRefreshState?,
    collection: MetadataRefreshState?, hasVisits: Boolean,
): QishuiLibraryFeedback {
    if (session?.loggedIn != true) return QishuiLibraryFeedback("登录汽水音乐后查看音乐库")
    if (!session.hasQishuiLibraryIdentity()) {
        val message = directory?.errorMessage?.takeIf(String::isNotBlank)
            ?: collection?.errorMessage?.takeIf(String::isNotBlank)
            ?: "尚未取得汽水账号资料，请刷新后重试"
        return QishuiLibraryFeedback(message, message)
    }
    val recentHint = "在本应用打开过的汽水歌单、专辑和歌手会显示在这里".takeIf {
        category == LibraryCategory.RECENT && !hasVisits
    }
    val reads = buildList {
        if (category != LibraryCategory.ALBUMS && category != LibraryCategory.ARTISTS) {
            add("汽水歌单目录" to (directory ?: MetadataRefreshState()))
        }
        if (category != LibraryCategory.CREATED) add("汽水收藏" to (collection ?: MetadataRefreshState()))
    }
    val refreshing = reads.any { it.second.isRefreshing }
    val problems = reads.mapNotNull { (label, state) ->
        val error = state.errorMessage?.takeIf(String::isNotBlank)
        when {
            state.isRefreshing -> null
            error != null -> buildString {
                if (!error.startsWith(label)) append("$label · ")
                append(error)
                if (state.isCached) append("，保留上次同步结果")
            }
            recentHint == null && !refreshing && state.updatedAtMs == null -> "${label}尚未同步"
            else -> null
        }
    }
    if (problems.isNotEmpty()) {
        val message = problems.joinToString("\n")
        return QishuiLibraryFeedback(listOfNotNull(recentHint, message).joinToString("\n"), message)
    }
    if (recentHint != null) return QishuiLibraryFeedback(recentHint)
    if (refreshing) return QishuiLibraryFeedback("正在同步汽水音乐库…")
    val empty = when (category) {
        LibraryCategory.RECENT -> "当前汽水目录中没有可打开的近期条目"
        LibraryCategory.CREATED -> "汽水目录中暂无自建歌单、收藏歌曲或归属待确认的歌单"
        LibraryCategory.COLLECTED -> "汽水目录中暂无已确认收藏的歌单或歌曲"
        LibraryCategory.ALBUMS -> "汽水收藏中暂无可显示的专辑"
        LibraryCategory.ARTISTS -> "汽水收藏中暂无可显示的歌手"
    }
    return QishuiLibraryFeedback(if (reads.any { it.second.isCached }) "$empty（上次同步结果）" else empty)
}

private fun PlatformPlaylist.qishuiCatalogDestination(): PlaylistDestination? {
    if (source != MusicSource.QISHUI || !qishuiInCollection || qishuiFromLikedTracks ||
        qishuiOwnership != QishuiPlaylistOwnership.COLLECTED) return null
    val prefix = when (qishuiLibraryKind) {
        QishuiLibraryKind.ALBUM -> "song-library:album:"
        QishuiLibraryKind.ARTIST -> "song-library:artist:"
        else -> return null
    }
    if (!id.startsWith(prefix)) return null
    val nativeId = id.removePrefix(prefix).takeIf(::isQishuiCatalogId) ?: return null
    val cover = artworkUrl.takeIf(String::isNotBlank)
    val count = trackCount.takeIf { it >= 0 }
    return if (qishuiLibraryKind == QishuiLibraryKind.ALBUM) {
        PlaylistDestination.Album(CatalogAlbum(source, nativeId, name, artistName = creatorName, artworkUrl = cover,
            releaseDate = platformData["releaseDate"], songCount = count))
    } else {
        PlaylistDestination.Artist(CatalogArtist(source, nativeId, name, artworkUrl = cover, songCount = count))
    }
}

private fun PlatformPlaylist.qishuiLibraryItem(): UnifiedPlaylistUiModel {
    val kind = qishuiLibraryKind
    val catalog = qishuiCatalogDestination()
    val detail = buildList {
        if (trackCount >= 0) add("$trackCount 首")
        add(when (kind) {
            QishuiLibraryKind.LIKED_TRACKS -> "收藏歌曲"
            QishuiLibraryKind.ALBUM -> if (qishuiFromLikedTracks) "专辑 · 来自收藏歌曲" else "收藏专辑"
            QishuiLibraryKind.ARTIST -> if (qishuiFromLikedTracks) "歌手 · 来自收藏歌曲" else "收藏歌手"
            QishuiLibraryKind.PLAYLIST -> when {
                qishuiOwnership == QishuiPlaylistOwnership.OWNED -> "我创建的"
                qishuiOwnership == QishuiPlaylistOwnership.UNKNOWN && !qishuiInCollection -> "归属未确认"
                creatorName.isNotBlank() -> "收藏自 $creatorName"
                else -> "我收藏的"
            }
        })
        if (catalog == null) {
            if (qishuiTrackListAvailable) qishuiTrackListNote?.let(::add)
            else if (qishuiNativePlaylistId == null) add("仅同步目录")
        }
    }.joinToString(" · ")
    return UnifiedPlaylistUiModel(
        stableKey = "QISHUI:$id", source = source, name = name, songCount = trackCount, artworkUrl = artworkUrl,
        destination = catalog ?: PlaylistDestination.Platform(this), owned = qishuiOwnership == QishuiPlaylistOwnership.OWNED,
        countsAsPlaylist = kind == QishuiLibraryKind.PLAYLIST || kind == QishuiLibraryKind.LIKED_TRACKS,
        descriptionOverride = detail, qishuiCatalogEntry = if (catalog != null) this else null,
    )
}

internal fun buildUnifiedPlaylistModels(
    localSongCount: Int?,
    localPlaylists: List<PlaylistEntity>,
    localPlaylistSongCounts: Map<Long, Int>?,
    neteaseSession: NeteaseSession?,
    neteasePlaylists: List<RemotePlaylist>,
    platformSessions: Map<MusicSource, PlatformSession?>,
    platformPlaylists: Map<MusicSource, List<PlatformPlaylist>>,
    qishuiCollection: QishuiLibraryCollectionState? = null,
): List<UnifiedPlaylistUiModel> {
    val raw = buildList {
        add(
            UnifiedPlaylistUiModel(
                stableKey = "LOCAL:library",
                source = MusicSource.LOCAL,
                name = "本地音乐",
                songCount = localSongCount ?: 0,
                detail = "设备音乐",
                descriptionOverride = if (localSongCount == null) "查看设备音乐" else null,
                destination = PlaylistDestination.LocalLibrary,
                countsAsPlaylist = false,
            ),
        )
        add(
            UnifiedPlaylistUiModel(
                stableKey = "LOCAL:$FAVORITES_PLAYLIST_ID",
                source = MusicSource.LOCAL,
                name = "我喜欢的音乐",
                songCount = localPlaylistSongCounts?.get(FAVORITES_PLAYLIST_ID) ?: 0,
                descriptionOverride = if (localPlaylistSongCounts == null) "本地收藏" else null,
                destination = PlaylistDestination.LocalPlaylist(FAVORITES_PLAYLIST_ID),
            ),
        )
        localPlaylists.forEach { playlist ->
            add(
                UnifiedPlaylistUiModel(
                    stableKey = "LOCAL:${playlist.id}",
                    source = MusicSource.LOCAL,
                    name = playlist.name,
                    songCount = localPlaylistSongCounts?.get(playlist.id) ?: 0,
                    descriptionOverride = if (localPlaylistSongCounts == null) "本地歌单" else null,
                    destination = PlaylistDestination.LocalPlaylist(playlist.id),
                    localEntity = playlist,
                ),
            )
        }
        if (neteaseSession != null) {
            neteasePlaylists.forEach { playlist ->
                add(
                    UnifiedPlaylistUiModel(
                        stableKey = "NETEASE:${playlist.id}",
                        source = MusicSource.NETEASE,
                        name = playlist.name,
                        songCount = playlist.trackCount,
                        artworkUrl = playlist.coverUrl,
                        detail = if (playlist.owned) "我创建的" else "我收藏的",
                        owned = playlist.owned,
                        destination = PlaylistDestination.NeteasePlaylist(playlist.id),
                    ),
                )
            }
        }
        listOf(MusicSource.KUGOU, MusicSource.QQ, MusicSource.QISHUI, MusicSource.BODIAN).forEach { source ->
            val session = platformSessions[source]?.takeIf { it.loggedIn } ?: return@forEach
            if (source == MusicSource.QISHUI) {
                if (!session.hasQishuiLibraryIdentity()) return@forEach
                fun belongs(row: PlatformPlaylist) = row.belongsToQishuiLibrary(session.userId, session.credentialGeneration)
                val directory = platformPlaylists[source].orEmpty().filter(::belongs)
                val collection = qishuiCollection?.forSession(session)?.rows.orEmpty().filter(::belongs)
                mergeQishuiLibraryRows(directory, collection).mapTo(this) { it.qishuiLibraryItem() }
                return@forEach
            }
            platformPlaylists[source].orEmpty().forEach { playlist ->
                add(
                    UnifiedPlaylistUiModel(
                        stableKey = "${source.name}:${playlist.id}",
                        source = source,
                        name = playlist.name,
                        songCount = playlist.trackCount,
                        artworkUrl = playlist.artworkUrl,
                        detail = when {
                            playlist.owned -> "我创建的"
                            playlist.creatorName.isNotBlank() -> "收藏自 ${playlist.creatorName}"
                            else -> "我收藏的"
                        },
                        destination = PlaylistDestination.Platform(playlist),
                        owned = playlist.owned,
                    ),
                )
            }
        }
    }
    return interleavePlaylistsBySource(raw)
}

private fun MineModule.accountSource(): MusicSource? = when (this) {
    MineModule.NETEASE -> MusicSource.NETEASE
    MineModule.KUGOU -> MusicSource.KUGOU
    MineModule.QQ -> MusicSource.QQ
    MineModule.QISHUI -> MusicSource.QISHUI
    MineModule.BODIAN -> MusicSource.BODIAN
    MineModule.SPOTIFY -> MusicSource.SPOTIFY
    MineModule.LOCAL -> null
}
