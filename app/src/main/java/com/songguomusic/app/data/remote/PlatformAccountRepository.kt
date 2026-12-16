package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.catalog.qqPayPlayFlag
import com.songguomusic.app.data.remote.catalog.qqWrapperMatchesTrack
import com.songguomusic.app.data.model.readQqSongIdentifiers
import com.songguomusic.app.data.cache.favoriteIdentityKey
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.remote.catalog.parseKugouCatalogReferences
import com.songguomusic.app.data.remote.catalog.validCatalogId
import com.songguomusic.app.data.remote.catalog.CatalogLoadException

import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.cache.PlaylistCatalogDiskCache
import com.songguomusic.app.data.cache.MetadataReadCoordinator
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.cache.MetadataSnapshotFiles
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import com.songguomusic.app.data.cache.PlaylistSongMemoryCache
import com.songguomusic.app.data.cache.PlaylistSongDiskCache
import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.cache.FavoriteSnapshotStore
import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.plugins.PluginAppRepository
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.util.KeyedRequestLanes
import kotlinx.coroutines.flow.flowOn
import com.songguomusic.app.util.RecentAccessIndex
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal val Context.platformAccountStore: DataStore<Preferences> by preferencesDataStore("platform_accounts")

@Serializable
internal data class CachedPlatformDailyPayload(
    val windowDate: String,
    val loadedAt: Long,
    val songs: List<Song>,
    val accountId: String = "",
    val qqDailyPlaylistId: Long? = null,
) {
    fun canRestore(source: MusicSource, owner: String, window: LocalDate): Boolean =
        isRecommendationCacheForAccount(accountId, owner) && (source != MusicSource.QQ ||
            (qqDailyPlaylistId != null && qqDailyPlaylistId > 0 && windowDate == window.toString() &&
                songs.all { it.source == MusicSource.QQ }))
}

/** Pending hearts are presentation only. Persistence, system ratings and write decisions use snapshot. */
internal data class AccountFavoriteSnapshot(
    val accountId: String,
    val snapshot: FavoriteSnapshot?,
    private val pending: Map<String, QishuiHeartTap> = emptyMap(),
) {
    fun lookup(song: Song, owner: String?, includePending: Boolean = true): Boolean? {
        if (owner.isNullOrBlank() || owner != accountId) return null
        val key = song.favoriteIdentityKey()
        if (includePending && song.source == MusicSource.QISHUI) pending[key]?.target?.let { return it }
        return snapshot?.lookup(key)
    }

    fun beginTap(key: String, tap: QishuiHeartTap): AccountFavoriteSnapshot {
        if (key in pending) throw CancellationException("正在处理这首歌的红心")
        return copy(pending = pending + (key to tap))
    }

    fun updateTap(key: String, tap: QishuiHeartTap, target: Boolean?): AccountFavoriteSnapshot {
        val active = pending[key]?.takeIf { it.request === tap.request } ?: return this
        if (target == null) return copy(pending = pending - key)
        if (target == active.target) return this
        return copy(pending = pending + (key to active.copy(target = target)))
    }
}

data class PlatformSession(
    val source: MusicSource,
    val loggedIn: Boolean,
    val writeReady: Boolean,
    val userId: String = "",
    val message: String = "",
    val nickname: String = "",
    val avatarUrl: String = "",
    val vipType: Int = 0,
    val vipKnown: Boolean = false,
    val kugouEdition: KugouClientEdition? = null,
    val credentialGeneration: String = "",
    val qishuiDirectoryIdVerified: Boolean = false,
    val checkedInToday: Boolean = false,
)

internal val PlatformSession.credentialGenerationOrNull: String?
    get() = credentialGeneration.takeIf(String::isNotBlank)

@Serializable
data class PlatformPlaylist(
    val source: MusicSource,
    val id: String,
    val name: String,
    val trackCount: Int = 0,
    val artworkUrl: String = "",
    val writable: Boolean = true,
    val platformData: Map<String, String> = emptyMap(),
    val owned: Boolean = writable,
    val creatorName: String = "",
    val favorite: Boolean = false,
    /** Tracks explicitly returned with a Qishui library row. Null means no track list was obtained. */
    val qishuiTracks: List<Song>? = null,
)

data class PlatformPlaylistMutation(
    val source: MusicSource,
    val playlistId: String,
)

internal data class CachedPlatformSongs(
    val loadedAt: Long,
    val value: Pair<PlatformPlaylist, List<Song>>,
    val accountId: String,
    val networkReadRevision: Long = 0L,
    val qishuiDirectoryRow: PlatformPlaylist? = null,
)

/** A detail refresh can finish while a write's readback is waiting for this same playlist lock. */
internal suspend fun KeyedRequestLanes<String>.withPlaylistSongUpdate(
    key: String,
    readRevision: Long?,
    retained: () -> CachedPlatformSongs?,
    update: suspend (AtomicLong, CachedPlatformSongs?, Boolean) -> Unit,
) = withLane(key) { lane ->
    lane.mutex.withLock {
        val cached = retained()
        val mayReplaceDetail = readRevision == null || (cached?.networkReadRevision ?: 0L) <= readRevision
        update(lane.revision, cached, mayReplaceDetail)
    }
}

private fun sanitizeDailySong(song: Song): Song = song.copy(remoteStreamUrl = null)

private fun parseWindowDate(value: String): LocalDate? = runCatching { LocalDate.parse(value) }.getOrNull()

internal enum class KugouPlaylistCategory { CREATED, COLLECTED, UNKNOWN }

internal data class KugouPlaylistRow(
    val item: JsonObject,
    val category: KugouPlaylistCategory,
)

/** Mirrors Kugou's v7 catalog shape while retaining the order returned by the service. */
internal fun extractKugouPlaylistRows(root: JsonObject): List<KugouPlaylistRow> {
    val data = root["data"] as? JsonObject ?: root
    val direct = data["info"]
    val rows = mutableListOf<KugouPlaylistRow>()
    var foundList = false
    fun append(container: JsonObject, key: String, category: KugouPlaylistCategory) {
        val value = container[key] ?: return
        val items = value as? JsonArray ?: error("酷狗歌单目录格式异常，请刷新后重试")
        foundList = true
        items.forEach { raw ->
            val item = raw as? JsonObject ?: error("酷狗歌单目录含有无法识别的条目")
            rows.add(KugouPlaylistRow(item, category))
        }
    }
    if (direct is JsonArray) {
        append(data, "info", KugouPlaylistCategory.CREATED)
    } else {
        val info = if (direct == null) data else direct as? JsonObject ?: error("酷狗歌单目录格式异常")
        append(info, "collect", KugouPlaylistCategory.COLLECTED)
        append(info, "love", KugouPlaylistCategory.CREATED)
        append(info, "self", KugouPlaylistCategory.CREATED)
        append(info, "list", KugouPlaylistCategory.UNKNOWN)
        if (info !== data) append(data, "list", KugouPlaylistCategory.UNKNOWN)
        val legacy = (root["plist"] as? JsonObject)?.get("list") as? JsonObject
        legacy?.let { append(it, "info", KugouPlaylistCategory.COLLECTED) }
    }
    check(foundList) { "酷狗歌单目录响应缺少列表，请刷新后重试" }
    return rows
}

/** Kugou cloud lists are returned oldest-first; the reference client presents newest-first. */
internal fun <T> kugouDisplayOrder(rows: List<T>): List<T> = rows.asReversed()

/** User-facing order: 我喜欢, 默认收藏, then every other catalog row in reverse service order. */
internal fun orderKugouPlaylists(rows: List<PlatformPlaylist>): List<PlatformPlaylist> {
    fun PlatformPlaylist.defaultType() = platformData["is_def"]?.toIntOrNull()
    val liked = rows.filter { it.defaultType() == 2 }
    val defaultCollection = rows.filter { it.defaultType() == 1 }
    val others = rows.filter { it.defaultType() !in setOf(1, 2) }.asReversed()
    return liked + defaultCollection + others
}

internal fun parseKugouCloudListId(value: String): String {
    val id = value.trim()
    if (id.isEmpty()) return ""
    if (id.all(Char::isDigit)) return id
    return Regex("collection_\\d+_\\d+_(\\d+)_\\d+")
        .find(id)?.groupValues?.getOrNull(1).orEmpty()
}

/**
 * Returns the per-user cloud-list id accepted by Kugou's mutation endpoints.
 * `list_create_listid` is the creator-side id for a collected playlist and must
 * never override the current account's `listid`.
 */
internal fun kugouAccountListId(item: JsonObject, category: KugouPlaylistCategory): String {
    fun primitive(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    fun nonZero(key: String) = primitive(key).takeIf { it.isNotBlank() && it != "0" }

    nonZero("listid")?.let { return it }
    nonZero("list_id")?.let { return it }

    val wireType = primitive("type").toIntOrNull() ?: primitive("list_type").toIntOrNull()
    val created = wireType == 0 || (wireType == null && category == KugouPlaylistCategory.CREATED)
    return if (created) nonZero("list_create_listid").orEmpty() else ""
}

/** Stable identity key for deduplicating Kugou cloud-list entries across paginated reads. */
internal fun kugouCatalogRowIdentity(item: JsonObject, category: KugouPlaylistCategory): String {
    fun primitive(key: String) = (item[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val listId = kugouAccountListId(item, category)
    if (listId.isNotBlank()) return "list:$listId"
    val globalId = primitive("global_collection_id").ifBlank { primitive("global_specialid") }
    if (globalId.isNotBlank()) return "global:$globalId"
    val source = primitive("source")
    if (source == "2") {
        kugouCollectedAlbumId(item)?.let { return "album:$it" }
    }
    val specialId = primitive("specialid").takeUnless { it == "0" }.orEmpty()
    if (specialId.isNotBlank()) return "special:$specialId"
    return "raw:${source}:${primitive("name")}:${primitive("list_create_listid")}"
}

/**
 * Pure Kugou cloud-list row parser for playlists (excludes album rows and soft-deleted rows).
 * Treats `list_create_userid == "0"` as self/unspecified so self-created playlists are never
 * misclassified out of "我的歌单" into collected playlists.
 */
internal fun parseKugouPlaylistRow(
    row: KugouPlaylistRow,
    ownerUserId: String,
    cloudPrefix: String = "cloudlist:",
    normalizeCover: (String?) -> String = { it.orEmpty() },
): PlatformPlaylist? {
    val item = row.item
    if (isKugouDeletedCatalogItem(item) || isKugouAlbumCollection(item)) return null
    fun textField(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        (item[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
    }
    fun longField(vararg keys: String): Long? = keys.firstNotNullOfOrNull { key ->
        (item[key] as? JsonPrimitive)?.contentOrNull?.trim()?.toLongOrNull()
    }
    val globalCollectionId = textField("global_collection_id")
    val accountListId = kugouAccountListId(item, row.category)
    val creatorListId = textField("list_create_listid")?.takeUnless { it == "0" }
    val specialId = textField("specialid")?.takeUnless { it == "0" }
        ?: textField("global_specialid")
        ?: globalCollectionId
    val name = textField("name", "specialname", "listname") ?: return null
    val favorite = isKugouMyFavoritePlaylist(item)
    val wireType = longField("type", "list_type")?.toInt()
    val creatorId = textField(
        "list_create_userid", "create_userid", "creator_userid", "user_id", "userid", "uid",
    )?.filter(Char::isDigit)?.takeIf { it.isNotBlank() && it.any { c -> c != '0' } }.orEmpty()
    val owned = when {
        favorite -> true
        creatorId.isNotBlank() -> creatorId == ownerUserId
        wireType != null -> wireType == 0
        row.category == KugouPlaylistCategory.CREATED -> true
        row.category == KugouPlaylistCategory.COLLECTED -> false
        else -> accountListId.isNotBlank() && globalCollectionId.isNullOrBlank()
    }
    val writableListId = accountListId.takeIf { owned && it.isNotBlank() }
    val id = writableListId?.let { "$cloudPrefix$it" }
        ?: specialId
        ?: accountListId.takeIf(String::isNotBlank)?.let { "$cloudPrefix$it" }
        ?: return null
    val creator = textField("list_create_username", "username", "nickname", "creator_name").orEmpty()
    val count = longField("count", "songcount", "song_count")?.toInt()?.coerceAtLeast(0) ?: 0
    return PlatformPlaylist(
        MusicSource.KUGOU,
        id,
        name,
        count,
        normalizeCover(textField("pic", "imgurl")),
        writable = writableListId != null,
        platformData = buildMap {
            writableListId?.let { put("listid", it) }
            if (accountListId.isNotBlank()) put("account_listid", accountListId)
            creatorListId?.let { put("list_create_listid", it) }
            specialId?.let { put("specialid", it) }
            globalCollectionId?.let { put("global_collection_id", it) }
            textField("is_def")?.let { put("is_def", it) }
            put("category", if (owned) "created" else "collected")
        },
        owned = owned,
        creatorName = creator,
        favorite = owned && favorite,
    )
}

/**
 * Paginates Kugou's unified cloud-list catalogue across all pages (`page = 1, 2, ...`), advancing
 * by reported `total` when present so a server-filtered intermediate page (`rows.size < pageSize`)
 * never truncates later playlists, while stopping cleanly on empty pages, repeated pages
 * (`addedInPage == 0`), or [maxPages].
 */
internal suspend fun loadAllKugouCatalogPages(
    pageSize: Int = 50,
    maxPages: Int = 60,
    fetchPage: suspend (page: Int) -> JsonObject,
): List<KugouPlaylistRow> {
    val collected = mutableListOf<KugouPlaylistRow>()
    val seenKeys = mutableSetOf<String>()
    var page = 1
    while (page <= maxPages) {
        val root = fetchPage(page)
        val rows = extractKugouPlaylistRows(root)
        var addedInPage = 0
        for (row in rows) {
            val identity = kugouCatalogRowIdentity(row.item, row.category)
            if (seenKeys.add(identity)) {
                collected.add(row)
                addedInPage++
            }
        }
        if (rows.isEmpty() || addedInPage == 0) break
        val data = root["data"] as? JsonObject
        val total = listOf("total", "num", "list_count").firstNotNullOfOrNull { key ->
            (data?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        }
        val hasMore = if (total != null) page * pageSize < total else rows.size >= pageSize
        if (!hasMore) break
        page++
    }
    return collected
}

internal const val KUGOU_SONG_PAGE_SIZE = 300
internal const val KUGOU_SONG_MAX_PAGES = 40
internal const val KUGOU_SONG_MAX_ITEMS = KUGOU_SONG_PAGE_SIZE * KUGOU_SONG_MAX_PAGES

/**
 * Pure pagination policy for Kugou playlist track endpoints (`v4/get_list_all_file`,
 * `pubsongs/v2/get_other_list_file_nofilt`, `api/v3/special/song`).
 *
 * When a positive server [total] is reported, continue while the cursor/page has not reached
 * [total] even if an intermediate page returns fewer than [pageSize] rows due to filtered tracks.
 */
internal fun shouldContinueKugouSongPagination(
    cursorEnd: Int,
    pageNum: Int,
    pageSize: Int,
    pageRowsSize: Int,
    total: Int,
    previousPageKeys: List<String>,
    currentPageKeys: List<String>,
    maxPages: Int = KUGOU_SONG_MAX_PAGES,
    maxItems: Int = KUGOU_SONG_MAX_ITEMS,
): Boolean {
    if (pageNum <= 0 || pageSize <= 0 || pageNum >= maxPages || cursorEnd >= maxItems || pageRowsSize <= 0) return false
    if (previousPageKeys.isNotEmpty() && currentPageKeys == previousPageKeys) return false
    return if (total > 0) cursorEnd < total else pageRowsSize >= pageSize
}

private fun kugouRawPageKeys(rows: List<JsonElement>): List<String> = rows.mapNotNull { el ->
    val obj = el as? JsonObject ?: return@mapNotNull null
    listOf("fileid", "file_id", "hash", "Hash", "mixsongid", "MixSongID", "audio_id", "filename", "name")
        .firstNotNullOfOrNull { key -> (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
}

/** Only `is_def=2` identifies Kugou's account-level "我喜欢" cloudlist. */
internal fun isKugouMyFavoritePlaylist(item: JsonObject): Boolean {
    val isDef = (item["is_def"] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()
    return isDef == 2
}

internal enum class QqPlaylistSection { CREATED, COLLECTED, FAVORITES, DIRECTORY, STANDARD, MUSICU_DETAIL }

internal enum class QqWriteReceipt { ACCEPTED, REJECTED, UNKNOWN }

private fun JsonObject.qqField(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull?.trim()

/** Legacy CGI success is zero. HTTP status, generic status flags and missing codes cannot acknowledge a write. */
internal fun qqCgiReceipt(root: JsonObject, legacyDirectory: Boolean = false): QqWriteReceipt {
    val primary = if (legacyDirectory) listOf("code", "retcode", "ret") else listOf("code", "retcode")
    val containers = listOfNotNull(root, root["data"] as? JsonObject)
    val codes = containers.flatMap { value ->
        (primary + listOf("subcode", "retCode")).filter(value::containsKey).map { value.qqField(it)?.toLongOrNull() }
    }
    return when {
        codes.any { it != null && it != 0L } -> QqWriteReceipt.REJECTED
        primary.none(root::containsKey) || codes.any { it == null } -> QqWriteReceipt.UNKNOWN
        else -> QqWriteReceipt.ACCEPTED
    }
}

internal data class QqPlaylistPage(val rows: JsonArray, val total: Int?, val hasMore: Boolean?)

internal fun JsonObject.qqTotal(vararg names: String): Int? {
    val totals = names.filter(::containsKey).map { name ->
        qqField(name)?.toIntOrNull()?.takeIf { it >= 0 } ?: error("QQ 歌单总数无效")
    }.distinct()
    check(totals.size <= 1) { "QQ 歌单总数不一致，请重新刷新" }
    return totals.firstOrNull()
}

internal fun parseQqPlaylistPage(root: JsonObject, section: QqPlaylistSection, expectedId: String? = null): QqPlaylistPage {
    if (section != QqPlaylistSection.MUSICU_DETAIL) {
        check(qqCgiReceipt(root, section == QqPlaylistSection.DIRECTORY) == QqWriteReceipt.ACCEPTED) { "QQ 未确认歌单读取，请刷新核对" }
    }
    val container = when (section) {
        QqPlaylistSection.MUSICU_DETAIL -> qqMusicuData(root)
        QqPlaylistSection.DIRECTORY -> root
        QqPlaylistSection.STANDARD -> ((root["cdlist"] as? JsonArray)?.singleOrNull() as? JsonObject)?.also { cd ->
            val returned = cd.qqField("disstid") ?: cd.qqField("dissid")
            check(expectedId == null || returned == null || returned == expectedId) { "QQ 返回了其他歌单" }
        }
        else -> root["data"] as? JsonObject
    } ?: error("QQ 歌单响应缺少目录资料")
    val rowsKey = when (section) {
        QqPlaylistSection.CREATED -> "disslist"
        QqPlaylistSection.COLLECTED -> "cdlist"
        QqPlaylistSection.DIRECTORY -> "SongList"
        else -> "songlist"
    }
    val rows = container[rowsKey] as? JsonArray ?: error("QQ 歌单响应缺少列表，保留已有内容")
    check(rows.all { it is JsonObject }) { "QQ 歌单含有无法识别的条目，保留已有内容" }
    val total = when (section) {
        QqPlaylistSection.CREATED -> container.qqTotal("totaldiss", "total")
        QqPlaylistSection.COLLECTED -> container.qqTotal("totalcd", "totaldiss", "total")
        QqPlaylistSection.FAVORITES -> container.qqTotal("totalsong")
        QqPlaylistSection.DIRECTORY -> {
            val dir = container["DirInfo"] as? JsonObject
            val returned = dir?.qqField("DirId") ?: dir?.qqField("dirid")
            check(expectedId == null || returned == null || returned == expectedId) { "QQ 返回了其他目录" }
            dir?.qqTotal("SongNum", "SongCount", "songnum") ?: container.qqTotal("SongNum", "SongCount", "total")
        }
        QqPlaylistSection.STANDARD, QqPlaylistSection.MUSICU_DETAIL -> container.qqTotal("total_song_num") ?: container.qqTotal("songnum")
    }
    if (section == QqPlaylistSection.MUSICU_DETAIL) {
        check(container.qqTotal("songlist_size")?.let { it == rows.size } != false) { "QQ 歌单曲目数与当前页不一致" }
        check(total != null || "hasmore" in container) { "QQ 未确认歌单曲目完整度" }
    }
    val more = listOf("hasMore", "hasmore", "has_more").filter(container::containsKey).map {
        when (container.qqField(it)) {
            "1", "true" -> true
            "0", "false" -> false
            else -> error("QQ 歌单分页标记无效")
        }
    }.distinct()
    check(more.size <= 1) { "QQ 歌单分页标记不一致" }
    return QqPlaylistPage(rows, total, more.firstOrNull())
}

/** Each offset counts all wire rows, including system rows omitted from presentation. */
private suspend fun <T : Any> readQqPlaylistPages(
    section: QqPlaylistSection,
    pageSize: Int,
    expectedId: String? = null,
    catalogCount: Int? = null,
    decode: (JsonObject) -> Pair<T?, List<String>>,
    load: suspend (offset: Int, size: Int) -> JsonObject,
): List<T> {
    require(pageSize > 0)
    val collected = mutableListOf<T>()
    val previousKeys = mutableSetOf<String>()
    var offset = 0
    var total: Int? = null
    while (true) {
        check(offset <= Int.MAX_VALUE - pageSize) { "QQ 歌单条目数超出支持范围" }
        val page = parseQqPlaylistPage(load(offset, pageSize), section, expectedId)
        if (page.total != null) {
            check(total == null || total == page.total) { "QQ 歌单在翻页期间发生变化，请刷新" }
            total = page.total
        }
        for (row in page.rows) {
            val (item, keys) = decode(row as JsonObject)
            check(keys.isNotEmpty() && keys.none(previousKeys::contains)) { "QQ 歌单包含重复或冲突的条目，保留已有内容" }
            previousKeys.addAll(keys)
            if (item != null) collected.add(item)
        }
        check(page.rows.size <= Int.MAX_VALUE - offset) { "QQ 歌单条目数超出支持范围" }
        val end = offset + page.rows.size
        if (section == QqPlaylistSection.STANDARD) {
            // The CD response is a single document. Its request has no verified offset control.
            val expected = total ?: catalogCount
            if (end > 0 && page.hasMore != false && (total == null || total > end) &&
                (page.hasMore == true || total != null)) throw QqIncompleteStandardPlaylist(page.rows, total)
            check(page.hasMore != true && (expected?.let { end == it } ?: (page.hasMore == false))) {
                "QQ 未返回可核对的完整歌单，保留已有内容"
            }
            return collected
        }
        val knownTotal = total
        check(knownTotal == null || end <= knownTotal) { "QQ 歌单的条目数与总数不一致" }
        val more = page.hasMore ?: knownTotal?.let { end < it } ?: page.rows.isNotEmpty()
        check(knownTotal == null || more == (end < knownTotal)) { "QQ 歌单分页与总数不一致" }
        if (!more) {
            check(knownTotal != null || catalogCount == null || end >= catalogCount) { "QQ 歌单未达到目录所列数量，请刷新核对" }
            return collected
        }
        check(end > offset) { "QQ 歌单未读完，保留已有内容" }
        offset = end
    }
}

internal suspend fun readQqCatalogPages(
    section: QqPlaylistSection, pageSize: Int, owner: String, load: suspend (Int, Int) -> JsonObject,
): List<PlatformPlaylist> = readQqPlaylistPages(section, pageSize, decode = { row ->
    val playlist = parseQqCatalogPlaylist(row, section, owner)
    val dir = if (playlist == null) row.qqField("dirid") else playlist.platformData["dirid"]
    val keys = listOfNotNull(playlist?.id?.let { "playlist:$it" }, dir?.let { "dir:$it" })
    playlist to keys
}, load = load)

internal suspend fun readQqSongPages(
    section: QqPlaylistSection, pageSize: Int, expectedId: String? = null, catalogCount: Int? = null,
    load: suspend (Int, Int) -> JsonObject,
): List<Song> = readQqPlaylistPages(section, pageSize, expectedId, catalogCount, decode = { row ->
    val song = parseQqPlaylistSong(row, section)
    val ids = song.qqSongIdentifiers()
    song to listOfNotNull(ids.id, ids.mid)
}, load = load)

/** Only comparable QQ track identities can establish absence. A conflicting pair cannot prove a change. */
internal fun qqPlaylistMembership(songs: List<Song>, target: Song): Boolean? {
    val wanted = target.qqSongIdentifiers()
    if (wanted.id == null && wanted.mid == null) return null
    val matches = mutableSetOf<QqSongIdentifiers>()
    var incomparable = false
    for (row in songs) {
        if (row.source != MusicSource.QQ) return null
        val ids = row.qqSongIdentifiers()
        if (wanted.matches(ids)) {
            matches += ids
        } else if ((wanted.id != null && wanted.id == ids.id) || (wanted.mid != null && wanted.mid == ids.mid)) {
            return null
        } else if ((wanted.id == null || ids.id == null) && (wanted.mid == null || ids.mid == null)) {
            incomparable = true
        }
    }
    if (matches.mapNotNull { it.id }.distinct().size > 1 || matches.mapNotNull { it.mid }.distinct().size > 1) return null
    return when {
        matches.isNotEmpty() -> true
        incomparable -> null
        else -> false
    }
}

internal class QqReadbackConflict(val observed: Boolean) : IllegalStateException("QQ 歌单回读与请求不一致，请以刷新后的状态为准")

internal fun qqTrackWriteTarget(previous: Boolean, requested: Boolean?): Boolean? = (requested ?: !previous).takeIf { it != previous }

private class QqPlaylistWriteUnknown : IllegalStateException("QQ 未明确确认歌单操作，请刷新目录核对")
internal class QqMusicuRejected(val code: Long, favorite: Boolean = false) : IllegalStateException(
    if (favorite) "QQ 音乐未接受收藏操作（$code）"
    else "QQ 拒绝了歌单操作（$code），请核对登录与歌单权限",
)

/** The musicu envelope, the named request, and a write result each have their own status. */
internal fun qqPlaylistWriteData(root: JsonObject?): JsonObject = qqMusicuData(root, write = true)

internal fun qqMusicuData(root: JsonObject?, write: Boolean = false): JsonObject {
    val req = root?.get("req") as? JsonObject
    val data = req?.get("data") as? JsonObject
    val expected = listOf(root?.qqField("code"), req?.qqField("code")) +
        if (write) listOf(data?.qqField("retCode")) else emptyList()
    val additional = listOfNotNull(root, req, data).flatMap { layer ->
        listOf("code", "retCode", "retcode", "subcode").filter(layer::containsKey).map(layer::qqField)
    }
    val codes = (expected + additional).map { it?.toLongOrNull() }
    codes.firstOrNull { it != null && it != 0L }?.let { throw QqMusicuRejected(it) }
    if (codes.any { it != 0L } || data == null) throw QqPlaylistWriteUnknown()
    return data
}

private const val QQ_FAVORITES_ID = "profile:favorites"
private const val QQ_DIR_PREFIX = "profile:dir:"
private const val QQ_TRACK_COVER = "qq_track_cover"

internal fun PlatformPlaylist.withConfirmedSongs(songs: List<Song>): PlatformPlaylist {
    val trackCover = songs.firstOrNull()?.remoteArtworkUrl?.takeIf(String::isNotBlank)
    if (source != MusicSource.QQ || favorite || !owned || !writable) {
        return copy(trackCount = songs.size, artworkUrl = trackCover ?: artworkUrl)
    }
    // Directory artwork belongs to the playlist. A fallback cover follows its current first track.
    if (artworkUrl.isNotBlank() && platformData[QQ_TRACK_COVER] != "true") return copy(trackCount = songs.size)
    return copy(trackCount = songs.size, artworkUrl = trackCover.orEmpty(), platformData =
        if (trackCover == null) platformData - QQ_TRACK_COVER else platformData + (QQ_TRACK_COVER to "true"))
}

internal fun qqFavoritePlaylist(owner: String, cached: PlatformPlaylist? = null): PlatformPlaylist =
    cached?.takeIf { it.source == MusicSource.QQ && it.id == QQ_FAVORITES_ID && it.owned && it.writable && it.favorite &&
        it.platformData["qq_owner"] == owner }
        ?: PlatformPlaylist(MusicSource.QQ, QQ_FAVORITES_ID, "我喜欢的歌曲", writable = true, favorite = true,
            platformData = mapOf("virtual" to "favorite_songs", "qq_owner" to owner))

private fun JsonObject.qqId(name: String): String? = qqField(name)?.toLongOrNull()?.takeIf { it > 0L }?.toString()

internal fun validateQqOwnedPlaylistPage(root: JsonObject, owner: String, dirId: String, tid: Long, encryptedOwner: String?, first: Boolean) {
    val data = qqMusicuData(root)
    val info = data["dirinfo"] as? JsonObject
    if (info == null && !first) return
    check(info != null) { "QQ 未返回可核对的歌单目录信息" }
    val directories = listOfNotNull(info.qqId("dirid"), info.qqId("dirId"))
    val playlistIds = listOfNotNull(info.qqId("id"), info.qqId("tid"), info.qqId("dissid"), info.qqId("disstid"))
    check(directories.all { it == dirId } && (tid == 0L || playlistIds.all { it == tid.toString() })) { "QQ 返回了其他歌单" }
    check(directories.isNotEmpty() || (tid > 0L && playlistIds.isNotEmpty())) { "QQ 未确认返回的歌单编号" }
    val creator = info["creator"] as? JsonObject
    val musicId = creator?.qqId("musicid")
    val encUin = creator?.qqField("encrypt_uin")?.takeIf(String::isNotBlank)
    check((musicId == null || musicId == owner) && (encryptedOwner == null || encUin == null || encUin == encryptedOwner)) {
        "QQ 返回了其他账号的歌单"
    }
}

internal fun parseQqCatalogPlaylist(row: JsonObject, section: QqPlaylistSection, owner: String): PlatformPlaylist? {
    val created = section == QqPlaylistSection.CREATED
    require(created || section == QqPlaylistSection.COLLECTED)
    val dirId = if (created) row.qqId("dirid") else null
    val dissId = row.qqId("dissid") ?: if (created) row.qqId("tid") else null
    // The account's system row may have no published diss ID. The dedicated favorites entry represents it.
    if (created && (dirId == "201" || (row.qqField("dirid") == "0" && dissId == null))) return null
    val name = (if (created) row.qqField("diss_name") ?: row.qqField("title") else row.qqField("dissname"))
        ?.takeIf(String::isNotBlank) ?: error("QQ 歌单条目缺少名称，保留已有目录")
    val id = dissId ?: dirId?.let { "$QQ_DIR_PREFIX$it" } ?: error("QQ 歌单条目缺少编号，保留已有目录")
    val count = if (created) row.qqTotal("song_count", "song_num", "song_cnt") else row.qqTotal("songnum", "song_count")
    val cover = if (created) row.qqField("diss_cover") ?: row.qqField("cover") else row.qqField("logo")
    return PlatformPlaylist(MusicSource.QQ, id, name, count ?: 0, normalizeArtwork(cover),
        writable = created && dirId != null, owned = created,
        creatorName = if (created) "" else (row.qqField("nickname") ?: row.qqField("creator") ?: row.qqField("uin").orEmpty())
            .let { decodeQqNickname(it) },
        platformData = buildMap {
            put("qq_owner", owner)
            dirId?.let { put("dirid", it) }
            if (!created) put("collected", "true")
            if (count != null) put("qq_count_known", "true")
        })
}

/** The signed-in directory is authoritative only when the service returned all rows. */
internal fun parseQqOwnedCatalog(root: JsonObject, owner: String): List<PlatformPlaylist>? {
    val data = qqMusicuData(root)
    if (data.qqField("bFinish") !in setOf("1", "true")) return null
    val raw = data["v_playlist"] as? JsonArray ?: return null
    val total = data.qqTotal("total") ?: return null
    if (raw.size != total) return null
    val rows = raw.mapNotNull { value ->
        val row = value as? JsonObject ?: error("QQ 自建歌单响应有无法核对的条目")
        // uin may be encrypted. Check a numeric owner when the provider includes one.
        check(row.qqId("uin")?.let { it == owner } != false) { "QQ 返回了其他账号的歌单目录" }
        val aliases = mapOf(
            "dirid" to (row["dirid"] ?: row["dirId"]), "tid" to (row["tid"] ?: row["id"]),
            "diss_name" to (row["dirName"] ?: row["title"] ?: row["name"] ?: row["dissname"]),
            "song_count" to (row["songnum"] ?: row["songNum"] ?: row["song_cnt"]),
            "diss_cover" to (row["picUrl"] ?: row["picurl"] ?: row["cover"] ?: row["logo"] ?: row["bigpicUrl"]),
        ).mapNotNull { (name, item) -> item?.let { name to it } }.toMap()
        parseQqCatalogPlaylist(JsonObject(row + aliases), QqPlaylistSection.CREATED, owner)
    }
    check(rows.distinctBy(PlatformPlaylist::id).size == rows.size &&
        rows.mapNotNull(::qqDirectoryId).let { it.distinct().size == it.size }) { "QQ 自建歌单目录编号存在冲突" }
    return rows
}

private fun md5(value: String) = MessageDigest.getInstance("MD5").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
internal fun stablePlatformId(value: String) = md5(value).take(15).toLong(16)

internal fun normalizeArtwork(value: String?): String = value.orEmpty().trim().replace("{size}", "500").let {
    when {
        it.startsWith("//") -> "https:$it"
        it.startsWith("http://") -> "https://${it.removePrefix("http://")}"
        else -> it
    }
}

internal fun parseQqPlaylistSong(item: JsonObject, section: QqPlaylistSection): Song {
    val song = when (section) {
        QqPlaylistSection.DIRECTORY -> qqDirectorySong(item)
        QqPlaylistSection.FAVORITES, QqPlaylistSection.STANDARD, QqPlaylistSection.MUSICU_DETAIL -> qqSong(item)
        else -> error("QQ 歌单类型不支持曲目解析")
    } ?: error("QQ 曲目信息不完整，保留已有歌单")
    val ids = song.qqSongIdentifiers()
    check(ids.id != null || ids.mid != null) { "QQ 曲目标识无效，保留已有歌单" }
    return song
}

private fun Song.withQqIdentifiers(verified: QqSongIdentifiers): Song {
    val known = qqSongIdentifiers()
    check(known.matches(verified)) { "QQ 返回的歌曲标识不一致，已停止操作" }
    if (known == verified) return this
    return copy(platformData = platformData + buildMap {
        verified.id?.let { put("songid", it) }
        verified.mid?.let { put("songmid", it) }
    })
}

internal suspend fun resolveQqWriteSong(song: Song, lookup: suspend (Song) -> Song): Song {
    val ids = song.qqSongIdentifiers()
    check(ids.id != null || ids.mid != null) { "缺少有效的 QQ 曲目标识，无法操作歌单" }
    // Recommendation and playlist rows can carry the directory's type (e.g. 13) in the track field.
    // QQ's write API needs the type from the exact track detail before mapping it to the write protocol.
    val detail = try {
        lookup(song)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        error("QQ 曲目详情暂时无法核对歌曲标识，已停止操作")
    }
    val observed = detail.qqSongIdentifiers()
    check(observed.id != null) { "QQ 未提供可核对的数字歌曲 ID" }
    val verified = song.withQqIdentifiers(observed)
    val type = detail.platformData["songtype"]?.toIntOrNull()?.takeIf { it >= 0 }
        ?: error("QQ 未提供可核对的歌曲类型")
    return verified.copy(platformData = verified.platformData + ("songtype" to type.toString()))
}

internal data class QqDirectoryObservation(val rows: List<Song>, val track: Song, val present: Boolean) {
    /** Keep the newer detail's order and metadata while applying this write's verified membership. */
    fun reconcile(current: List<Song>): List<Song> = when (qqPlaylistMembership(current, track)) {
        true -> if (present) current else current.filterNot { it.matchesPlatformTrack(track) }
        false -> if (present) {
            val index = rows.indexOfFirst { it.matchesPlatformTrack(track) }
            if (index < 0) current else current.toMutableList().apply { add(index.coerceAtMost(size), rows[index]) }
        } else current
        null -> current
    }
}

/** A matching directory row can supply the missing alias. Ask QQ for it only when comparison requires it. */
internal suspend fun readQqTrackMembership(
    rows: List<Song>, song: Song, lookup: suspend (Song) -> QqSongIdentifiers,
): Pair<Song, Boolean> {
    var track = song
    var present = qqPlaylistMembership(rows, track)
    val ids = song.qqSongIdentifiers()
    if (present == null && (ids.id == null) != (ids.mid == null)) {
        val verified = try {
            lookup(song)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error("QQ 曲目详情暂时无法核对歌曲标识，已停止操作")
        }
        track = song.withQqIdentifiers(verified)
        present = qqPlaylistMembership(rows, track)
    }
    val confirmed = checkNotNull(present) { "QQ 歌单无法核对这首歌曲，保留已有状态" }
    if (confirmed) {
        val known = track.qqSongIdentifiers()
        val match = rows.firstOrNull { known.matches(it.qqSongIdentifiers()) }
        if (match != null) {
            val found = match.qqSongIdentifiers()
            track = track.withQqIdentifiers(QqSongIdentifiers(known.id ?: found.id, known.mid ?: found.mid))
            val type = match.platformData["songtype"]
            if (type != null && "songtype" !in track.platformData) track = track.copy(platformData = track.platformData + ("songtype" to type))
        }
    }
    return track to confirmed
}

internal fun qqDirectoryId(playlist: PlatformPlaylist): String? {
    if (playlist.source != MusicSource.QQ || !playlist.owned) return null
    if (playlist.id == QQ_FAVORITES_ID) return "201"
    val embedded = playlist.id.takeIf { it.startsWith(QQ_DIR_PREFIX) }?.removePrefix(QQ_DIR_PREFIX)
    val declared = playlist.platformData["dirid"]
    if (embedded != null && declared != null && declared != embedded) return null
    return (declared ?: embedded)?.toLongOrNull()?.takeIf { it > 0L && it != 201L }?.toString()
}

private fun qqDirectorySong(item: JsonObject): Song? {
    val type = item.qqField("type")?.toIntOrNull() ?: 0
    val packed = (item["data"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    if (packed.isNotBlank() && type % 10 in 2..4) {
        val values = packed.split('|')
        fun value(index: Int) = values.getOrNull(index).orEmpty().trim()
        val mid = value(0).takeIf(String::isNotBlank) ?: return null
        if (value(1).isBlank()) return null
        val albumMid = value(4)
        return Song(
            id = stablePlatformId("QQ:$mid"), title = value(1), artist = value(3), album = value(5),
            albumId = stablePlatformId("QQ_ALBUM:$albumMid"), durationMs = value(7).toLongOrNull()?.times(1_000L) ?: 0,
            path = null, dateAddedSec = 0, track = 0, source = MusicSource.QQ, remoteId = mid,
            remoteArtworkUrl = albumMid.takeIf(String::isNotBlank)?.let { qqArtwork(it) },
            platformData = buildMap {
                if (mid.toLongOrNull() != null) put("songid", mid) else put("songmid", mid)
                if (validCatalogId(MusicSource.QQ, albumMid)) put("album_mid", albumMid)
                if (item.qqWrapperMatchesTrack(readQqSongIdentifiers(mid) { null })) {
                    item.qqPayPlayFlag()?.let { put("pay_play", if (it) "1" else "0") }
                }
            },
            catalogAlbum = albumMid.takeIf { validCatalogId(MusicSource.QQ, it) }?.let {
                CatalogAlbum(MusicSource.QQ, it, value(5), value(3), qqArtwork(it))
            },
        )
    }
    return qqSong(item)
}

private fun qqSong(item: JsonObject): Song? {
    val song = parseQqCatalogSong(item) ?: return null
    // Preserve the numeric keys used in locally saved QQ playlists and sessions.
    return song.copy(
        id = song.platformData["songid"]?.toLongOrNull() ?: stablePlatformId("QQ:${song.remoteId}"),
        albumId = stablePlatformId("QQ_ALBUM:${song.platformData["album_mid"].orEmpty()}"),
    )
}

private fun qqArtwork(albumMid: String) = "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg"

internal fun qqGtkHash(skey: String): Long {
    var hash = 5381L
    skey.forEach { char -> hash += (hash shl 5) + char.code }
    return hash and 0x7fffffffL
}

/** Kugou Android requests sign sorted query pairs followed by the exact JSON body. */
internal fun kugouAndroidSignature(params: Map<String, String>, body: String, salt: String): String {
    val signText = params.entries.sortedBy { it.key }.joinToString("") { "${it.key}=${it.value}" }
    return MessageDigest.getInstance("MD5")
        .digest("$salt$signText$body$salt".toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/** Replaces one platform's authoritative liked-song snapshot without touching other sources. */
internal fun replaceSourceLikedKeys(
    current: Set<String>,
    source: MusicSource,
    replacement: Set<String>,
): Set<String> {
    val prefix = "${source.name}:"
    return current.filterNotTo(mutableSetOf()) { it.startsWith(prefix) } + replacement
}

internal fun kugouApiResponseSucceeded(root: JsonObject): Boolean {
    val data = root["data"] as? JsonObject
    val status = root["status"]?.jsonPrimitive?.longOrNull
        ?: root["status"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
    val dataStatus = data?.get("status")?.jsonPrimitive?.longOrNull
        ?: data?.get("status")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
    val errorCode = listOf("error_code", "errcode", "errorCode").firstNotNullOfOrNull { key ->
        root[key]?.jsonPrimitive?.longOrNull ?: root[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: data?.get(key)?.jsonPrimitive?.longOrNull
            ?: data?.get(key)?.jsonPrimitive?.contentOrNull?.toLongOrNull()
    }
    val explicitSuccess = status == 1L || status == 200L ||
        dataStatus == 1L || dataStatus == 200L
    return explicitSuccess && (errorCode == null || errorCode == 0L)
}

/** Confirms Kugou Concept daily check-in on explicit success or already-claimed (131001). */
internal fun classifyKugouDailyCheckInResponse(httpOk: Boolean, root: JsonObject?): Boolean {
    if (!httpOk || root == null) return false
    val status = root["status"]?.jsonPrimitive?.longOrNull
        ?: root["status"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
    val code = listOf("error_code", "errcode", "err_code", "errorCode").firstNotNullOfOrNull { key ->
        root[key]?.jsonPrimitive?.longOrNull ?: root[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
    } ?: 0L
    return code == 131001L || (status in setOf(1L, 200L) && code in setOf(0L, 200L))
}

/**
 * Normalizes Kugou's inconsistent `relate_goods` quality metadata.
 *
 * Different endpoints return bitrate in either kbps (320/835/1920) or bps
 * (320000/835000/1920000). When a discrete level is present it is more reliable than bitrate.
 */
internal fun classifyKugouRelatedQuality(
    bitrate: Long?,
    level: String?,
): PlaybackQuality? {
    val normalizedLevel = level?.trim()?.lowercase().orEmpty()
    when {
        normalizedLevel.contains("hires") || normalizedLevel.contains("hi-res") ||
            normalizedLevel.contains("res") || normalizedLevel.contains("master") ->
            return PlaybackQuality.HI_RES
        normalizedLevel.contains("flac") || normalizedLevel.contains("lossless") ||
            normalizedLevel == "sq" -> return PlaybackQuality.LOSSLESS
        normalizedLevel.contains("320") || normalizedLevel == "hq" -> return PlaybackQuality.HIGH
        normalizedLevel.contains("128") || normalizedLevel.contains("standard") ||
            normalizedLevel == "std" -> return PlaybackQuality.STANDARD
    }
    normalizedLevel.toLongOrNull()?.takeIf { it > 0L }?.let { numericLevel ->
        return when (numericLevel) {
            1L, 2L -> PlaybackQuality.STANDARD
            3L, 4L -> PlaybackQuality.HIGH
            5L -> PlaybackQuality.LOSSLESS
            else -> PlaybackQuality.HI_RES
        }
    }
    val raw = bitrate?.takeIf { it > 0L } ?: return null
    val kbps = if (raw >= 10_000L) raw / 1_000L else raw
    return when {
        kbps <= 160L -> PlaybackQuality.STANDARD
        kbps <= 400L -> PlaybackQuality.HIGH
        kbps < 900L -> PlaybackQuality.LOSSLESS
        else -> PlaybackQuality.HI_RES
    }
}

/** QQ's vip_login_base is authoritative only through data.identity. */
internal fun qqMusicVipState(root: JsonObject): Pair<Boolean, Boolean> {
    val request = root["req"] as? JsonObject ?: return false to false
    if (root.qqField("code")?.toLongOrNull() != 0L || request.qqField("code")?.toLongOrNull() != 0L) return false to false
    val data = request["data"] as? JsonObject ?: return false to false
    val identity = data["identity"] as? JsonObject ?: return false to false
    fun enabled(key: String): Boolean? {
        val flag = identity.qqField(key)?.lowercase() ?: return null
        return when (flag) {
            "1", "true", "yes" -> true
            "0", "false", "no" -> false
            else -> null
        }
    }
    val flags = listOf(enabled("HugeVip"), enabled("LMFlag"))
    return when {
        true in flags -> true to true
        flags.all { it == false } -> true to false
        else -> false to false
    }
}

private val QQ_PERCENT_ESCAPE_REGEX = Regex("%[0-9A-Fa-f]{2}")
private val QQ_HTML_NUMERIC_ENTITY_REGEX = Regex("&#(?:x([0-9A-Fa-f]{1,6})|([0-9]{1,7}));")

private fun decodeQqPercentUtf8(value: String): String {
    if (!QQ_PERCENT_ESCAPE_REGEX.containsMatchIn(value)) return value
    return runCatching {
        val out = java.io.ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val hi = value[i + 1].digitToIntOrNull(16)
                val lo = value[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val bytes = ch.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes)
            i++
        }
        String(out.toByteArray(), Charsets.UTF_8)
    }.getOrDefault(value)
}

internal fun decodeQqHexUtf8OrNull(value: String, allowAsciiOnly: Boolean = false): String? {
    if (value.length < 4 || value.length % 2 != 0) return null
    val allLowerHex = value.all { it in '0'..'9' || it in 'a'..'f' }
    val allUpperHex = !allLowerHex && value.all { it in '0'..'9' || it in 'A'..'F' }
    if (!allLowerHex && !allUpperHex) return null
    val bytes = ByteArray(value.length / 2)
    for (i in bytes.indices) {
        val hi = value[i * 2].digitToIntOrNull(16) ?: return null
        val lo = value[i * 2 + 1].digitToIntOrNull(16) ?: return null
        bytes[i] = ((hi shl 4) or lo).toByte()
    }
    val decoded = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: Exception) {
        return null
    }
    if (decoded.isBlank() || decoded.any { it == '\uFFFD' || it.isISOControl() }) return null
    val hasNonAscii = decoded.any { it.code > 0x7F && !Character.isWhitespace(it.code) }
    if (hasNonAscii) return decoded
    if (allowAsciiOnly && decoded.all { it.code in 0x20..0x7E }) return decoded
    return null
}

private fun decodeQqHtmlEntities(value: String): String {
    if ('&' !in value) return value
    val numericDecoded = QQ_HTML_NUMERIC_ENTITY_REGEX.replace(value) { match ->
        val codePoint = match.groupValues[1].takeIf(String::isNotEmpty)?.toIntOrNull(16)
            ?: match.groupValues[2].toIntOrNull()
        if (codePoint != null && Character.isValidCodePoint(codePoint) && !Character.isISOControl(codePoint)) {
            String(Character.toChars(codePoint))
        } else {
            match.value
        }
    }
    return numericDecoded
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
}

/**
 * Decodes QQ Music nicknames across API responses (`fcg_get_profile_homepage`, `GetPlaylistByUin`)
 * and login cookies (`ptnick_<uin>`). Handles URL percent-encoding, QQ's raw hex-encoded UTF-8
 * strings (e.g. `f09f8cb2f09f8cb2f09f8cb2` -> `🌲🌲🌲`, `e69dbee69e9c` -> `松果`), and HTML entities
 * while preserving plain ASCII/hex-like nicknames (e.g. `cafe`, `deadbeef`, `123456`).
 */
internal fun decodeQqNickname(
    raw: String,
    hexEncodedField: Boolean = false,
    knownReadableNickname: String = "",
): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val unescaped = decodeQqPercentUtf8(trimmed).trim()
    val hexDecoded = decodeQqHexUtf8OrNull(unescaped, allowAsciiOnly = hexEncodedField)
        ?: knownReadableNickname.trim().takeIf(String::isNotEmpty)?.let { readable ->
            decodeQqHexUtf8OrNull(unescaped, allowAsciiOnly = true)?.takeIf { it == readable }
        }
    return decodeQqHtmlEntities(hexDecoded ?: unescaped).trim()
}

/**
 * Resolves the QQ Music display nickname from `fcg_get_profile_homepage.fcg` and/or
 * `GetPlaylistByUin` without accidentally picking server `hostname` or unrelated fields.
 */
internal fun extractQqSessionNickname(
    profileRoot: JsonObject?,
    playlistRoot: JsonObject?,
    fallbackNickname: String = "",
): String {
    fun firstNonBlank(obj: JsonObject?, vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        (obj?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
    }
    fun deepFind(element: JsonElement?, keys: Set<String>): String? = when (element) {
        is JsonObject -> keys.firstNotNullOfOrNull { key ->
            (element[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        } ?: element.values.firstNotNullOfOrNull { deepFind(it, keys) }
        else -> null
    }
    val profileOk = profileRoot != null &&
        ((profileRoot["code"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L) == 0L
    val profileData = if (profileOk) profileRoot["data"] as? JsonObject else null
    val profileCreator = profileData?.get("creator") as? JsonObject
    val fromProfile = firstNonBlank(profileCreator, "nick", "nickname")
        ?: deepFind(profileData, setOf("nick", "nickname"))

    val reqObj = playlistRoot?.get("req") as? JsonObject
    val playlistOk = playlistRoot != null &&
        ((playlistRoot["code"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L) == 0L &&
        ((reqObj?.get("code") as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L) == 0L
    val playlistData = if (playlistOk) reqObj?.get("data") as? JsonObject else null
    val playlistCreator = playlistData?.get("creator") as? JsonObject
    val fromPlaylist = firstNonBlank(playlistCreator, "nick", "nickname", "Name")
        ?: firstNonBlank(playlistData, "nick", "nickname", "Name")
        ?: deepFind(playlistData, setOf("nick", "nickname"))

    val raw = fromProfile ?: fromPlaylist ?: return ""
    return decodeQqNickname(raw, hexEncodedField = false, knownReadableNickname = fallbackNickname)
}

internal fun resolveQqCookieNickname(values: Map<String, String>, uin: String): String {
    val plain = listOf("nickname", "nick", "qq_nickname")
        .firstNotNullOfOrNull { key -> values[key]?.trim()?.takeIf(String::isNotBlank) }
    if (plain != null) return decodeQqNickname(plain, hexEncodedField = false)
    val padded = uin.takeIf(String::isNotBlank)?.let { "0$it" }.orEmpty()
    val ptKeys = listOf("ptnick_$uin", "ptnick_$padded", "ptnick")
    val ptRaw = ptKeys.firstNotNullOfOrNull { key -> values[key]?.trim()?.takeIf(String::isNotBlank) }
        ?: values.entries.firstOrNull { (key, value) -> key.startsWith("ptnick_", true) && value.isNotBlank() }?.value
    return ptRaw?.let { decodeQqNickname(it, hexEncodedField = true) }.orEmpty()
}

/**
 * QQ、酷狗与汽水的账号边界。三个平台都通过各自的官方二维码协议登录；
 * 落盘 Cookie 使用 Android Keystore AES/GCM 加密。接口形状来自固定版本的参照实现。
 */
@Singleton
class PlatformAccountRepository @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val clientProvider: dagger.Lazy<OkHttpClient>,
    private val json: Json,
    private val spotify: SpotifyRepository,
    private val qqCatalog: QqCatalogProvider,
    private val qishuiPassport: QishuiPassportWebRuntime,
    private val bodianApi: BodianApiClient,
    private val playlistDiskCache: PlaylistSongDiskCache,
    private val playlistCatalogDiskCache: PlaylistCatalogDiskCache,
    private val favoriteSnapshotStore: FavoriteSnapshotStore,
    private val dailyHearts: com.songguomusic.app.data.prefs.DailyHeartRepository,
    private val musicPlugins: MusicPluginRepository,
    private val pluginApp: PluginAppRepository,
) {
    private val client: OkHttpClient get() = clientProvider.get()
    private val albumCollectionWriteClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .authenticator(okhttp3.Authenticator.NONE).proxyAuthenticator(okhttp3.Authenticator.NONE).build()
    }
    // Keep write dispatch single-shot, including any transport-level followup.
    private val qqWriteClient by lazy {
        albumCollectionWriteClient.newBuilder().cache(null).addNetworkInterceptor { chain ->
            val sent = checkNotNull(chain.request().tag(java.util.concurrent.atomic.AtomicBoolean::class.java))
            if (!sent.compareAndSet(false, true)) throw java.net.ProtocolException("QQ 写入回执未确认")
            chain.proceed(chain.request())
        }.build()
    }
    private object Keys {
        val QQ = stringPreferencesKey("qq_cookie_encrypted")
        val KUGOU = stringPreferencesKey("kugou_cookie_encrypted")
        val KUGOU_STANDARD = stringPreferencesKey("kugou_standard_cookie_encrypted")
        val KUGOU_CONCEPT = stringPreferencesKey("kugou_concept_cookie_encrypted")
        val KUGOU_BENEFIT_ATTEMPTS = stringSetPreferencesKey("kugou_concept_checkin_confirmed_v2")
        val QISHUI = stringPreferencesKey("qishui_cookie_encrypted")
        val QISHUI_PROFILE = stringPreferencesKey("qishui_profile_encrypted_v1")
        val BODIAN = stringPreferencesKey("bodian_cookie_encrypted")
        val BODIAN_CHECKIN_DAYS = stringSetPreferencesKey("bodian_daily_checkin_days")
        val QQ_DAILY_SONGS = stringPreferencesKey("qq_daily_songs_json")
        val KUGOU_DAILY_SONGS = stringPreferencesKey("kugou_daily_songs_json")
        val QISHUI_DAILY_SONGS = stringPreferencesKey("qishui_daily_songs_json")
        val BODIAN_DAILY_SONGS = stringPreferencesKey("bodian_daily_songs_v2_json")
    }

    private val crypto = PlatformSecretCrypto()
    private val verificationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val kugouBenefitLock = Mutex()
    private val bodianBenefitLock = Mutex()
    private val kugouBenefitRetryAfterMs = ConcurrentHashMap<String, Long>()
    private val bodianBenefitRetryAfterMs = ConcurrentHashMap<String, Long>()
    private val refreshedSessions = MutableStateFlow<Map<MusicSource, PlatformSession>>(emptyMap())
    private val playlistCache = MutableStateFlow<Map<MusicSource, List<PlatformPlaylist>>>(emptyMap())
    val playlistCatalog = playlistCache.asStateFlow()
    private val playlistCacheLoadedAt = MutableStateFlow<Map<MusicSource, Long>>(emptyMap())
    private val playlistLoadLocks = ConcurrentHashMap<MusicSource, Mutex>()
    private val playlistLoadRevisions = ConcurrentHashMap<MusicSource, AtomicLong>()
    private data class MetadataOwner(val source: MusicSource, val accountId: String, val epoch: Long, val credentialHash: String)
    private data class PlaylistReadKey(val owner: MetadataOwner, val playlistId: String)
    private data class ScopedRefresh(val owner: MetadataOwner, val state: MetadataRefreshState)
    private val metadataGuard = Any()
    private val metadataOwners = mutableMapOf<MusicSource, MetadataOwner>()
    private val metadataCredentialChanges = mutableMapOf<MusicSource, Int>()
    private val metadataEpochs = MutableStateFlow<Map<MusicSource, Long>>(emptyMap())
    private val catalogRefresh = MutableStateFlow<Map<MusicSource, ScopedRefresh>>(emptyMap())
    private val songRefresh = MutableStateFlow<Map<String, ScopedRefresh>>(emptyMap())
    private val pluginSnapshotRevision = MutableStateFlow(0L)
    private val catalogReads = MetadataReadCoordinator<MetadataOwner, List<PlatformPlaylist>>(verificationScope)
    private val songReads = MetadataReadCoordinator<PlaylistReadKey, Pair<PlatformPlaylist, List<Song>>>(verificationScope)
    private val songNetworkRevision = AtomicLong()
    private val playlistSongsCache = PlaylistSongMemoryCache<String, CachedPlatformSongs> { it.value.second.size }
    private val pluginAccountEpochs = MutableStateFlow<Map<String, Long>>(emptyMap())
    private val pluginPlaylistOwners = ConcurrentHashMap<String, String>()
    private val pluginCatalogStamps = LinkedHashMap<String, Pair<String, Long>>()
    private val pluginContentRevisions = ConcurrentHashMap<String, AtomicLong>()
    private val pluginPlaylistObservers = ConcurrentHashMap<String, AtomicLong>()

    /** Cache observation is read-only and scoped to source, playlist and the current account. */
    fun observePlaylistSongs(source: MusicSource, playlistId: String): Flow<PlaylistSongsSnapshot<PlatformPlaylist>> {
        if (source == MusicSource.QISHUI) return combine(session(source), playlistCache, catalogRefresh, qishuiCollectionState, playlistSongsCache) { account, _, _, _, _ ->
            synchronized(metadataGuard) {
                val scoped = catalogRefresh.value[source]?.takeIf {
                    account != null && it.owner.accountId == account.userId && it.owner.credentialHash == account.credentialGeneration
                }
                qishuiDetailSnapshot(playlistId, account, playlistCache.value[source].orEmpty(), scoped?.state,
                    qishuiCollectionState.value, playlistSongsCache.get("${source.name}:$playlistId"))
            }
        }.distinctUntilChanged()
        val snapshots = combine(playlistAccountOwner(source, playlistId), playlistSongsCache) { accountId, cached ->
            PlaylistSongsSnapshot(accountId, cached["${source.name}:$playlistId"]?.takeIf { it.accountId == accountId }?.value)
        }.distinctUntilChanged()
        if (source != MusicSource.PLUGIN) return snapshots
        return snapshots.onStart {
            pluginPlaylistObservers.compute(playlistId) { _, count ->
                (count ?: AtomicLong()).apply { incrementAndGet() }
            }
        }.onCompletion {
            pluginPlaylistObservers.computeIfPresent(playlistId) { _, count ->
                count.takeIf { it.decrementAndGet() > 0L }
            }
        }
    }
    fun catalogRefreshState(source: MusicSource): Flow<MetadataRefreshState> {
        if (source == MusicSource.PLUGIN) return combine(pluginApp.activeSource, pluginSnapshotRevision) { active, _ ->
            active?.let { pluginApp.snapshotRefreshState(it, "playlists") } ?: MetadataRefreshState()
        }.distinctUntilChanged()
        return combine(session(source), catalogRefresh, metadataEpochs) { active, states, epochs ->
            states[source]?.takeIf { it.owner.accountId == active?.userId.orEmpty() &&
                (source != MusicSource.QISHUI || it.owner.credentialHash == active?.credentialGeneration) &&
                it.owner.epoch == epochs[source] }?.state ?: MetadataRefreshState()
        }.distinctUntilChanged()
    }

    fun playlistRefreshState(source: MusicSource, playlistId: String): Flow<MetadataRefreshState> {
        if (source == MusicSource.PLUGIN) return combine(playlistAccountOwner(source, playlistId), pluginSnapshotRevision) { owner, _ ->
            if (owner == null) MetadataRefreshState() else pluginApp.playlistSnapshotRefreshState(playlistId)
        }.distinctUntilChanged()
        return combine(session(source), songRefresh, metadataEpochs) { active, states, epochs ->
            states["${source.name}:$playlistId"]?.takeIf { it.owner.accountId == active?.userId.orEmpty() &&
                (source != MusicSource.QISHUI || active?.credentialGeneration == it.owner.credentialHash) &&
                it.owner.epoch == epochs[source] }?.state ?: MetadataRefreshState()
        }.distinctUntilChanged()
    }
    private val playlistSongLanes = KeyedRequestLanes<String>()
    private data class CachedDailySongs(
        val date: LocalDate,
        val loadedAt: Long,
        val songs: List<Song>,
        val accountId: String,
    )
    private val dailySongsCache = MutableStateFlow<Map<MusicSource, CachedDailySongs>>(emptyMap())
    private val dailySongLoadLocks = ConcurrentHashMap<MusicSource, Mutex>()
    private val dailyPreviewStates = ConcurrentHashMap<MusicSource, AccountScopedRecommendationPreview<Song>>()
    private fun dailyPreviewState(source: MusicSource) =
        dailyPreviewStates.computeIfAbsent(source) { AccountScopedRecommendationPreview() }
    fun dailySongsPreview(source: MusicSource) = dailyPreviewState(source).snapshots
    val likedKeys = MutableStateFlow<Set<String>>(emptySet())
    private val favoriteStateLock = Mutex()
    private val pluginFavoriteOwners = ConcurrentHashMap<String, String>()
    private data class PluginFavoriteChange(
        val owner: String,
        val song: Song,
        val liked: Boolean,
        val updatedAt: Long = System.nanoTime(),
    )
    private val pluginFavoriteChanges = ConcurrentHashMap<String, PluginFavoriteChange>()
    private val _pluginFavoriteRevision = MutableStateFlow(0L)
    internal val pluginFavoriteRevision = _pluginFavoriteRevision.asStateFlow()
    private val favoriteStates = mutableMapOf<MusicSource, FavoriteStateLedger>()
    private val favoriteRestored = mutableSetOf<MusicSource>()
    private val favoriteReadLanes = KeyedRequestLanes<String>()
    private val favoriteWriteLanes = KeyedRequestLanes<String>()
    private val favoriteCheckedAt = RecentAccessIndex<String>(maxEntries = 512, maxAgeMs = 30_000L)
    private val favoriteKnowledge = MutableStateFlow<Map<MusicSource, AccountFavoriteSnapshot>>(emptyMap())
    internal val favoriteSnapshots = favoriteKnowledge.asStateFlow()
    private val restoredCatalogAccounts = ConcurrentHashMap<MusicSource, String>()
    private class ParsedAccount(val encrypted: String?, val session: PlatformSession?, val encryptedProfile: String? = null)
    private class QishuiLogin(val encrypted: String, val cookie: String, val session: PlatformSession)
    private val qishuiLoginLock = Mutex()
    private val qishuiProfileLanes = KeyedRequestLanes<String>()
    private val qishuiCollectionState = MutableStateFlow(QishuiLibraryCollectionState())
    internal val qishuiLibraryCollection: Flow<QishuiLibraryCollectionState> = combine(session(MusicSource.QISHUI), qishuiCollectionState) { session, state ->
        if (session?.loggedIn == true && state.generation == session.credentialGeneration && state.accountId == session.userId) state
        else QishuiLibraryCollectionState(accountId = session?.userId.orEmpty(), generation = session?.credentialGeneration.orEmpty())
    }.distinctUntilChanged()
    private val qishuiCollectionReads = MetadataReadCoordinator<MetadataOwner, List<PlatformPlaylist>>(verificationScope)
    private val qishuiCollectionFiles = MetadataSnapshotFiles(java.io.File(context.filesDir, "qishui_library_collection_v1"), json,
        maximumFiles = 6, maximumTotalBytes = 16L * 1024 * 1024)
    // The startup collector can receive persisted Qishui data on IO before this
    // constructor returns. Both session caches must exist before init launches it.
    private val decryptedCookieCache = ConcurrentHashMap<MusicSource, Pair<String, String>>()
    private val parsedAccounts = ConcurrentHashMap<MusicSource, ParsedAccount>()
    private val _playlistMutations = MutableSharedFlow<PlatformPlaylistMutation>(extraBufferCapacity = 16)
    val playlistMutations = _playlistMutations.asSharedFlow()

    init {
        verificationScope.launch {
            session(MusicSource.QISHUI).map { it?.credentialGeneration to it?.userId }
                .distinctUntilChanged().collect { (_, id) ->
                    if (!id.isNullOrBlank()) try {
                        restoreLiked(MusicSource.QISHUI)
                    } catch (cancelled: CancellationException) {
                        currentCoroutineContext().ensureActive()
                    } catch (_: java.io.IOException) {
                        // A later visible read can retry the local restore.
                    }
                }
        }
        verificationScope.launch {
            musicPlugins.accountChanges.collect { pluginId ->
                pluginAccountEpochs.update { it + (pluginId to ((it[pluginId] ?: 0L) + 1L)) }
                favoriteStateLock.withLock {
                    pluginFavoriteOwners.remove(pluginId)
                    pluginFavoriteChanges.entries.removeAll { it.value.song.pluginId == pluginId }
                    likedKeys.update { keys -> keys.filterNot { it.startsWith("PLUGIN:$pluginId:") }.toSet() }
                    _pluginFavoriteRevision.update { it + 1 }
                }
                invalidatePluginPlaylists(pluginId, notify = true)
            }
        }
        verificationScope.launch {
            musicPlugins.contentChanges.collect { pluginId -> invalidatePluginPlaylists(pluginId, notify = true) }
        }
        verificationScope.launch {
            pluginApp.snapshotChanges.collect { change ->
                if (!pluginApp.isCurrent(change)) return@collect
                pluginSnapshotRevision.update { it + 1L }
                if (!change.contentUpdated) return@collect
                if (change.method == "playlists") {
                    try {
                        loadPlaylists(MusicSource.PLUGIN, forceRefresh = false, pluginId = change.pluginId)
                    } catch (cancelled: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw cancelled
                    } catch (_: Exception) {
                        // The plugin's refresh state carries the current error.
                    }
                }
                if (!pluginApp.isCurrent(change)) return@collect
                val visible = pluginPlaylistObservers.keys.filter { pluginApp.snapshotMatchesPlaylist(change, it) }
                val cached = playlistSongsCache.value.values.map { it.value.first }
                    .filter { it.source == MusicSource.PLUGIN && pluginApp.snapshotMatchesPlaylist(change, it.id) }
                cached.forEach { playlist ->
                    if (!pluginApp.isCurrent(change)) return@collect
                    val key = "PLUGIN:${playlist.id}"
                    playlistSongsCache.update { values -> values[key]?.let { values + (key to it.copy(loadedAt = 0L)) } ?: values }
                }
                visible.forEach { id ->
                    if (pluginApp.isCurrent(change)) {
                        try {
                            val playlist = cached.firstOrNull { it.id == id } ?: cachedPlaylist(MusicSource.PLUGIN, id)
                                ?: pluginApp.playlistMetadata(id)
                            loadPlaylistSongs(playlist, forceRefresh = false)
                        } catch (cancelled: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw cancelled
                        } catch (_: Exception) {
                            // Preserve the existing detail and its plugin refresh status.
                        }
                    }
                }
            }
        }
    }

    private suspend fun metadataCredentialHash(source: MusicSource): String {
        val credential = when (source) {
            MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN ->
                context.platformAccountStore.data.first()[keyFor(source)].orEmpty()
            MusicSource.SPOTIFY -> {
                val preferences = context.spotifyDataStore.data.first()
                preferences[stringPreferencesKey("refresh_token")]?.takeIf(String::isNotBlank)
                    ?: preferences[stringPreferencesKey("access_token")].orEmpty()
            }
            else -> session(source).first()?.loggedIn.toString()
        }
        return credentialDigest(credential)
    }

    private fun credentialDigest(credential: String): String = MessageDigest.getInstance("SHA-256")
        .digest(credential.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun retireMetadataSource(source: MusicSource) = synchronized(metadataGuard) {
        metadataEpochs.update { it + (source to ((it[source] ?: 0L) + 1L)) }
        metadataOwners.remove(source)
        if (source == MusicSource.QISHUI) {
            qishuiCollectionState.value = QishuiLibraryCollectionState()
            qishuiCollectionReads.invalidate { it.source == source }
        }
        playlistCache.update { it - source }
        playlistCacheLoadedAt.update { it - source }
        restoredCatalogAccounts.remove(source)
        playlistSongsCache.update { cached -> cached.filterKeys { !it.startsWith("${source.name}:") } }
        catalogRefresh.update { it - source }
        songRefresh.update { states -> states.filterKeys { !it.startsWith("${source.name}:") } }
        catalogReads.invalidate { it.source == source }
        songReads.invalidate { it.owner.source == source }
    }

    private suspend fun metadataOwner(source: MusicSource): MetadataOwner = if (source == MusicSource.QISHUI) {
        qishuiLoginLock.withLock { readMetadataOwner(source) }
    } else readMetadataOwner(source)

    private suspend fun readMetadataOwner(source: MusicSource): MetadataOwner {
        val accountId = session(source).first()?.userId.orEmpty()
        val hash = metadataCredentialHash(source)
        val owner = synchronized(metadataGuard) {
            if ((metadataCredentialChanges[source] ?: 0) > 0) throw CancellationException("Account changing")
            val previous = metadataOwners[source]
            if (previous == null || previous.accountId != accountId || previous.credentialHash != hash) {
                retireMetadataSource(source)
                MetadataOwner(source, accountId, metadataEpochs.value[source] ?: 0L, hash)
                    .also { metadataOwners[source] = it }
            } else previous
        }
        requireMetadataOwner(owner)
        return owner
    }

    private suspend fun metadataOwnerIsCurrent(owner: MetadataOwner): Boolean =
        synchronized(metadataGuard) { (metadataCredentialChanges[owner.source] ?: 0) == 0 } &&
            metadataEpochs.value[owner.source] == owner.epoch &&
            session(owner.source).first()?.userId.orEmpty() == owner.accountId &&
            metadataCredentialHash(owner.source) == owner.credentialHash

    private suspend fun requireMetadataOwner(owner: MetadataOwner) {
        currentCoroutineContext().ensureActive()
        if (!metadataOwnerIsCurrent(owner)) throw CancellationException("Account changed")
    }

    private fun publishCatalogRefresh(owner: MetadataOwner, state: MetadataRefreshState) = synchronized(metadataGuard) {
        if (metadataOwners[owner.source] == owner) catalogRefresh.update { it + (owner.source to ScopedRefresh(owner, state)) }
    }

    private fun commitMetadata(owner: MetadataOwner, replace: () -> Unit, currentRevision: () -> Boolean = { true }): Boolean =
        synchronized(metadataGuard) {
            if ((metadataCredentialChanges[owner.source] ?: 0) > 0 ||
                metadataOwners[owner.source] != owner || !currentRevision()) false
            else {
                replace()
                true
            }
        }

    private suspend fun <T> withMetadataCredentialChange(source: MusicSource, change: suspend () -> T): T {
        if (source != MusicSource.QISHUI) return changeMetadataCredential(source, change)
        return qishuiLoginLock.withLock {
            favoriteStateLock.withLock {
                favoriteStates[source]?.bind("")
                favoriteRestored.remove(source)
                favoriteKnowledge.update { it - source }
                likedKeys.update { replaceSourceLikedKeys(it, source, emptySet()) }
                favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
            }
            changeMetadataCredential(source, change)
        }
    }

    private suspend fun <T> changeMetadataCredential(source: MusicSource, change: suspend () -> T): T {
        synchronized(metadataGuard) {
            metadataCredentialChanges[source] = (metadataCredentialChanges[source] ?: 0) + 1
            retireMetadataSource(source)
        }
        try {
            if (source == MusicSource.QQ || source == MusicSource.KUGOU || source == MusicSource.BODIAN) favoriteStateLock.withLock {
                favoriteStates[source]?.bind("")
                favoriteRestored.remove(source)
                favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
                favoriteKnowledge.update { it - source }
                likedKeys.update { replaceSourceLikedKeys(it, source, emptySet()) }
            }
            return change()
        } finally {
            synchronized(metadataGuard) {
                retireMetadataSource(source)
                val remaining = (metadataCredentialChanges[source] ?: 1) - 1
                if (remaining == 0) metadataCredentialChanges.remove(source) else metadataCredentialChanges[source] = remaining
            }
        }
    }

    private fun publishSongRefresh(owner: MetadataOwner, playlistId: String, state: MetadataRefreshState) {
        val key = "${owner.source.name}:$playlistId"
        songRefresh.update { current ->
            if (metadataEpochs.value[owner.source] != owner.epoch) return@update current
            val next = LinkedHashMap(current)
            next.remove(key)
            next[key] = ScopedRefresh(owner, state)
            while (next.size > 24) next.remove(next.keys.first())
            next
        }
    }

    private fun retainedCatalog(owner: MetadataOwner): MetadataSnapshot<List<PlatformPlaylist>>? = synchronized(metadataGuard) {
        MetadataSnapshot(playlistCache.value[owner.source].orEmpty(), playlistCacheLoadedAt.value[owner.source] ?: 0L)
            .takeIf { metadataEpochs.value[owner.source] == owner.epoch && it.isRetained() }
    }

    private fun retainedSongs(owner: MetadataOwner, playlistId: String): CachedPlatformSongs? =
        playlistSongsCache.get("${owner.source.name}:$playlistId")?.takeIf {
            it.accountId == owner.accountId && metadataEpochs.value[owner.source] == owner.epoch &&
                MetadataSnapshot(it.value, it.loadedAt).isRetained()
        }

    private fun currentDailyWindowDate(now: LocalDateTime = LocalDateTime.now()): LocalDate =
        DailyRecommendationRefresh.currentWindowDate(now)

    private fun dailyCacheKey(source: MusicSource): Preferences.Key<String>? = when (source) {
        MusicSource.QQ -> Keys.QQ_DAILY_SONGS
        MusicSource.KUGOU -> Keys.KUGOU_DAILY_SONGS
        MusicSource.QISHUI -> Keys.QISHUI_DAILY_SONGS
        MusicSource.BODIAN -> Keys.BODIAN_DAILY_SONGS
        else -> null
    }

    private suspend fun readDailySongsFromDisk(source: MusicSource, accountId: String, window: LocalDate): CachedPlatformDailyPayload? = withContext(Dispatchers.IO) { runCatching {
        val key = dailyCacheKey(source) ?: return@runCatching null
        context.platformAccountStore.data
            .first()[key]
            ?.let { json.decodeFromString<CachedPlatformDailyPayload>(it) }
            ?.takeIf { it.canRestore(source, accountId, window) }
    }.getOrElse { if (it is CancellationException) throw it else null } }

    private suspend fun writeDailySongsToDisk(source: MusicSource, payload: CachedPlatformDailyPayload) {
        val key = dailyCacheKey(source) ?: return
        if (session(source).first()?.userId != payload.accountId) return
        context.platformAccountStore.edit { prefs ->
            val latest = dailySongsCache.value[source]
            if (latest?.accountId == payload.accountId && latest.loadedAt == payload.loadedAt && latest.songs == payload.songs) {
                prefs[key] = json.encodeToString(payload)
            }
        }
    }

    fun session(source: MusicSource): Flow<PlatformSession?> = when (source) {
        MusicSource.PLUGIN -> pluginApp.activeSource.map { it?.toPlatformSession() }
        MusicSource.SPOTIFY -> spotify.status.map {
            PlatformSession(source, it.loggedIn, it.loggedIn, message = if (it.configured) "" else "缺少 Spotify Client ID")
        }
        MusicSource.QISHUI -> context.platformAccountStore.data.map(::qishuiSession).distinctUntilChanged().flowOn(Dispatchers.IO)
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN ->
            kotlinx.coroutines.flow.combine(context.platformAccountStore.data, refreshedSessions) { prefs, refreshed ->
                // Daily-cache edits in this DataStore must not decrypt/reparse each account again.
                val encrypted = prefs[keyFor(source)]
                val base = parsedAccounts.compute(source) { _, previous ->
                    if (previous != null && previous.encrypted == encrypted) previous
                    else ParsedAccount(encrypted, decryptCookie(prefs, source).takeIf(String::isNotBlank)?.let { cookie ->
                        val session = inspectSession(source, cookie)
                        if (encrypted != null && source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) {
                            session.copy(credentialGeneration = credentialDigest(encrypted))
                        } else session
                    })
                }?.session
                val merged = refreshed[source]?.takeIf { cached ->
                    base != null && cached.userId == base.userId && cached.loggedIn == base.loggedIn &&
                        cached.kugouEdition == base.kugouEdition && cached.credentialGeneration == base.credentialGeneration
                } ?: base
                merged?.let { active ->
                    val today = LocalDate.now(SHANGHAI_ZONE).toString()
                    val checkedIn = when {
                        source == MusicSource.KUGOU && active.kugouEdition == KugouClientEdition.CONCEPT && active.userId.isNotBlank() ->
                            "${md5(active.userId)}:$today" in prefs[Keys.KUGOU_BENEFIT_ATTEMPTS].orEmpty()
                        source == MusicSource.BODIAN && active.userId.isNotBlank() ->
                            "${md5(active.userId)}:$today" in prefs[Keys.BODIAN_CHECKIN_DAYS].orEmpty()
                        else -> false
                    }
                    if (active.checkedInToday == checkedIn) active else active.copy(checkedInToday = checkedIn)
                }
            }.distinctUntilChanged().flowOn(Dispatchers.IO)
        else -> kotlinx.coroutines.flow.flowOf(null)
    }

    private fun qishuiSession(prefs: Preferences): PlatformSession? {
        val source = MusicSource.QISHUI
        val encrypted = prefs[Keys.QISHUI]
        val profile = prefs[Keys.QISHUI_PROFILE]
        return parsedAccounts.compute(source) { _, previous ->
            if (previous != null && previous.encrypted == encrypted && previous.encryptedProfile == profile) previous
            else {
                val base = encrypted?.let { credential ->
                    decryptCookie(prefs, source).takeIf(String::isNotBlank)?.let { cookie ->
                        inspectSession(source, cookie).copy(credentialGeneration = credentialDigest(credential))
                    }
                }
                val restored = profile?.takeIf { base?.loggedIn == true }?.let {
                    runCatching { json.decodeFromString<QishuiProfile>(crypto.decrypt(it)).applyTo(base) }.getOrNull()
                }
                ParsedAccount(encrypted, restored ?: base, profile)
            }
        }?.session
    }

    private suspend fun captureQishuiLogin(): QishuiLogin? = qishuiLoginLock.withLock {
        val prefs = context.platformAccountStore.data.first()
        val encrypted = prefs[Keys.QISHUI] ?: return@withLock null
        val active = qishuiSession(prefs)?.takeIf { it.loggedIn } ?: return@withLock null
        decryptCookie(prefs, MusicSource.QISHUI).takeIf(String::isNotBlank)?.let { QishuiLogin(encrypted, it, active) }
    }

    private fun currentQishuiSession(prefs: Preferences, login: QishuiLogin): PlatformSession {
        if (prefs[Keys.QISHUI] != login.encrypted) throw CancellationException("汽水账号已切换")
        return qishuiSession(prefs)?.takeIf { it.loggedIn && login.session.acceptsQishuiIdentity(it.credentialGeneration, it.userId) }
            ?: throw CancellationException("汽水账号已切换")
    }

    private suspend fun requireQishuiLogin(login: QishuiLogin): PlatformSession {
        currentCoroutineContext().ensureActive()
        return currentQishuiSession(context.platformAccountStore.data.first(), login)
    }

    private suspend fun identifyQishuiLogin(login: QishuiLogin, force: Boolean = false): QishuiLogin =
        qishuiProfileLanes.withLock(login.session.credentialGeneration) {
            val current = requireQishuiLogin(login)
            if (current.qishuiDirectoryIdVerified && current.userId.isNotBlank() &&
                (!force || (!login.session.qishuiDirectoryIdVerified && current.vipKnown))
            ) {
                return@withLock QishuiLogin(login.encrypted, login.cookie, current)
            }
            val response = qishuiGet("/luna/pc/me", mapOf("aid" to "386088"), login.cookie)
            val baseProfile = parseQishuiProfile(response, login.session.credentialGeneration)
            val commerceVip = fetchQishuiCommerceVip(login)
            val profile = if (commerceVip != null) baseProfile.copy(vipType = commerceVip) else baseProfile
            qishuiLoginLock.withLock {
                context.platformAccountStore.edit { prefs ->
                    val merged = profile.applyTo(currentQishuiSession(prefs, login))
                        ?: error("汽水账号资料与当前登录不一致，请重新登录")
                    val complete = profile.copy(nickname = merged.nickname, avatarUrl = merged.avatarUrl,
                        vipType = merged.vipType.takeIf { merged.vipKnown })
                    prefs[Keys.QISHUI_PROFILE] = crypto.encrypt(json.encodeToString(complete))
                }
            }
            QishuiLogin(login.encrypted, login.cookie, requireQishuiLogin(login))
        }

    private val qishuiProfileClient by lazy {
        albumCollectionWriteClient.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES).cache(null).build()
    }

    /** No main account, WebView or cookie jar is consulted by either request. */
    internal suspend fun identifyQishuiProfileAndMembership(
        cookie: String, clientParams: Map<String, String>, previous: QishuiDedicatedSessionProfile? = null,
    ): QishuiDedicatedSessionProfile? {
        suspend fun read(request: Request) = qishuiProfileClient.newCall(request).readCancellable { response ->
            parseQishuiAccountResponse(response.code, if (response.code == 200) response.body.string() else "")
        }
        return readQishuiMembership(previous, me = {
            read(qishuiRequest("/luna/pc/me", mapOf("aid" to "386088"), cookie).get().build())
        }, commerce = {
            read(qishuiPostRequest("/luna/pc/commerce/v2/commerce_info", """{"includes":["membership"]}""",
                cookie, clientParams = clientParams))
        })
    }

    private suspend fun fetchQishuiCommerceVip(login: QishuiLogin): Int? = try {
        requireQishuiLogin(login)
        val body = buildJsonObject {
            put("includes", buildJsonArray { add(JsonPrimitive("membership")) })
        }.toString()
        val request = qishuiPostRequest("/luna/pc/commerce/v2/commerce_info", body, login.cookie)
        val root = albumCollectionWriteClient.newCall(request).readCancellable(::qishuiResponse)
        parseQishuiCommerceVip(root)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    internal class QishuiAuthenticatedSession(
        val cookie: String,
        val userId: String,
        val credentialGeneration: String,
        val nickname: String,
        val avatarUrl: String,
        val vipType: Int,
        val vipKnown: Boolean,
    ) {
        override fun toString(): String = "QishuiAuthenticatedSession(redacted)"
    }

    internal suspend fun qishuiAuthenticatedSession(
        expectedOwner: String? = null,
        expectedCredentialGeneration: String? = null,
        requireIdentity: Boolean = true,
    ): QishuiAuthenticatedSession? = withContext(Dispatchers.IO) {
        val captured = captureQishuiLogin() ?: return@withContext null
        if (!expectedCredentialGeneration.isNullOrBlank() &&
            captured.session.credentialGeneration != expectedCredentialGeneration
        ) {
            throw CancellationException("汽水账号已切换")
        }
        val verified = if (requireIdentity) identifyQishuiLogin(captured) else captured
        if (!expectedOwner.isNullOrBlank() && verified.session.userId != expectedOwner) {
            throw CancellationException("汽水账号已切换")
        }
        val session = verified.session
        QishuiAuthenticatedSession(
            cookie = verified.cookie,
            userId = session.userId,
            credentialGeneration = session.credentialGeneration,
            nickname = session.nickname,
            avatarUrl = session.avatarUrl,
            vipType = session.vipType,
            vipKnown = session.vipKnown,
        )
    }

    private suspend fun identifiedQishuiLibraryLogin(): QishuiLogin {
        val login = captureQishuiLogin() ?: error("请先登录汽水音乐")
        return try {
            identifyQishuiLogin(login)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            reportQishuiProfileFailure(login, error)
            throw error
        }
    }

    private suspend fun reportQishuiProfileFailure(login: QishuiLogin, error: Exception) {
        requireQishuiLogin(login)
        val owner = metadataOwner(MusicSource.QISHUI)
        if (owner.credentialHash != login.session.credentialGeneration || owner.accountId != login.session.userId) return
        val message = "汽水账号资料读取失败，${error.message ?: "请刷新重试"}"
        commitMetadata(owner, {
            val directory = retainedCatalog(owner)
            publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = directory?.updatedAtMs, isCached = directory != null, errorMessage = message))
            val collection = qishuiCollectionFor(owner)
            qishuiCollectionState.value = collection.copy(confirmedKinds = emptySet(), sectionWarnings = emptyMap(),
                refresh = collection.refresh.copy(isRefreshing = false, isCached = collection.refresh.updatedAtMs != null, errorMessage = message))
        })
    }

    /** A playlist keeps its own plugin account even when another source is selected globally. */
    fun playlistAccountOwner(source: MusicSource, playlistId: String): Flow<String?> {
        if (source != MusicSource.PLUGIN) return session(source).map { it?.userId }.distinctUntilChanged()
        val pluginId = pluginApp.pluginIdForPlaylist(playlistId)
            ?: return kotlinx.coroutines.flow.flowOf(null)
        return combine(musicPlugins.store.plugins, pluginAccountEpochs) { _, _ -> pluginAccountOwner(pluginId) }
            .onStart { musicPlugins.initialize() }
            .distinctUntilChanged()
    }

    fun playlistSession(source: MusicSource, playlistId: String): Flow<PlatformSession?> {
        if (source != MusicSource.PLUGIN) return session(source)
        val pluginId = pluginApp.pluginIdForPlaylist(playlistId)
            ?: return kotlinx.coroutines.flow.flowOf(null)
        return playlistAccountOwner(source, playlistId).map { owner ->
            if (owner == null) null else try {
                pluginApp.source(pluginId).toPlatformSession()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }.distinctUntilChanged()
    }

    private fun PluginAppSource.toPlatformSession(): PlatformSession = PlatformSession(
        source = MusicSource.PLUGIN,
        loggedIn = !accountId.isNullOrBlank(),
        writeReady = !accountId.isNullOrBlank() && capabilities.any {
            it in setOf("like", "addToPlaylist", "removeFromPlaylist", "createPlaylist", "deletePlaylist", "renamePlaylist")
        },
        userId = accountId.orEmpty(),
        nickname = nickname,
        avatarUrl = avatarUrl,
    )

    private fun pluginAccountOwner(pluginId: String): String? {
        val plugin = musicPlugins.store.plugins.value.firstOrNull { it.manifest.id == pluginId && it.enabled }
            ?: return null
        return "plugin:$pluginId:${plugin.contentHash}:${musicPlugins.accountScope(pluginId)}:${pluginAccountEpochs.value[pluginId] ?: 0L}"
    }

    fun pluginSongAccountOwner(song: Song): String? = song.pluginId
        ?.takeIf { song.source == MusicSource.PLUGIN }?.let(::pluginAccountOwner)

    suspend fun pluginPlaylistHistoryScope(playlistId: String): String? {
        musicPlugins.initialize()
        val pluginId = pluginApp.pluginIdForPlaylist(playlistId) ?: return null
        if (pluginAccountOwner(pluginId) == null) return null
        val recipeScope = pluginApp.scopeForPlaylist(playlistId) ?: return null
        if (musicPlugins.accountScope(pluginId) != recipeScope) return null
        return "plugin:$pluginId:$recipeScope"
    }

    private suspend fun invalidatePluginPlaylists(pluginId: String, notify: Boolean) {
        synchronized(metadataGuard) {
            pluginCatalogStamps.remove(pluginId)
            pluginContentRevisions.computeIfAbsent(pluginId) { AtomicLong() }.incrementAndGet()
        }
        val known = (playlistCache.value[MusicSource.PLUGIN].orEmpty() +
            playlistSongsCache.value.values.map { it.value.first })
            .filter { it.source == MusicSource.PLUGIN && it.platformData["pluginId"] == pluginId }
            .distinctBy(PlatformPlaylist::id)
        known.forEach { invalidatePlaylistSongs(MusicSource.PLUGIN, it.id) }
        pluginPlaylistOwners.entries.removeAll { (id, _) -> pluginApp.pluginIdForPlaylist(id) == pluginId }
        playlistCache.update { all -> all + (MusicSource.PLUGIN to all[MusicSource.PLUGIN].orEmpty()
            .filterNot { it.platformData["pluginId"] == pluginId }) }
        if (notify) pluginPlaylistObservers.keys.filter { pluginApp.pluginIdForPlaylist(it) == pluginId }.forEach {
            _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.PLUGIN, it))
        }
    }

    suspend fun playlistMetadata(
        source: MusicSource,
        playlistId: String,
        forceRefresh: Boolean = false,
    ): PlatformPlaylist {
        if (source == MusicSource.QISHUI) return qishuiPlaylistMetadata(playlistId, forceRefresh)
        if (source != MusicSource.PLUGIN) {
            val owner = metadataOwner(source)
            val metadata = (if (forceRefresh) null else cachedPlaylist(source, playlistId))
                ?: loadPlaylists(source, forceRefresh).findPlatformPlaylist(source, playlistId)
                ?: error("未找到该${source.displayName}歌单")
            requireMetadataOwner(owner)
            return metadata
        }
        musicPlugins.initialize()
        if (!forceRefresh) cachedPlaylist(source, playlistId)?.let { return it }
        val pluginId = pluginApp.pluginIdForPlaylist(playlistId) ?: error("插件歌单来源无效")
        val owner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
        val metadata = pluginApp.playlistMetadata(playlistId, force = forceRefresh)
        check(pluginAccountOwner(pluginId) == owner) { "插件账号已切换，请刷新后重试" }
        pluginPlaylistOwners[playlistId] = owner
        playlistCache.update { all -> all + (source to (all[source].orEmpty().filterNot { it.id == playlistId } + metadata)) }
        return metadata
    }

    /** Confirmed complexsearch album metadata only; no playlist/account mutation or cache write. */
    internal suspend fun searchKugouCatalogAlbums(query: String, offset: Int, limit: Int): JsonObject {
        val owner = session(MusicSource.KUGOU).first()?.takeIf { it.loggedIn && it.userId.isNotBlank() }
            ?: throw CatalogLoadException("请先登录酷狗音乐后搜索专辑")
        val cookie = try {
            requireCookie(MusicSource.KUGOU, expectedOwner = owner.userId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw CatalogLoadException("酷狗音乐登录状态已变化，请重新搜索")
        }
        val auth = kugouAuth(cookie)
        if (auth.userId != owner.userId) throw CatalogLoadException("酷狗音乐账号已变化，请重新搜索")
        val now = System.currentTimeMillis().div(1000).toString()
        val size = limit.coerceIn(1, 100)
        val params = linkedMapOf(
            "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
            "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token, "userid" to auth.userId,
            "keyword" to query.trim(), "page" to (offset.coerceAtLeast(0).toLong() / size + 1L).toString(),
            "pagesize" to size.toString(), "platform" to "AndroidFilter", "iscorrection" to "1",
            "category" to "1", "sorttype" to "0", "searchsong" to "0",
        )
        params["signature"] = kugouAndroidSignature(params, "", auth.edition.androidSalt)
        val url = Uri.parse("https://gateway.kugou.com/v1/search/album").buildUpon().apply {
            params.forEach { (key, value) -> appendQueryParameter(key, value) }
        }.build().toString()
        val message = "酷狗专辑搜索暂不可用，请确认登录状态后重试"
        val root = executeKugouJson(Request.Builder().url(url).get()
            .header("Cookie", kugouRequestCookie(cookie)).header("User-Agent", KUGOU_ANDROID_UA)
            .header("x-router", "complexsearch.kugou.com").header("dfid", auth.dfid)
            .header("mid", auth.mid).header("clienttime", now).header("kg-rc", "1")
            .build(), message).also { checkKugouApiSuccess(it, message) }
        if (session(MusicSource.KUGOU).first()?.takeIf { it.loggedIn }?.userId != owner.userId) {
            throw CatalogLoadException("酷狗音乐账号已变化，请重新搜索")
        }
        return root
    }

    /** 重新读取账号公开资料与会员状态；失败时保留可用的本地登录资料。 */
    suspend fun refreshSession(source: MusicSource): PlatformSession? = withContext(Dispatchers.IO) {
        if (source == MusicSource.QISHUI) {
            val login = captureQishuiLogin() ?: return@withContext null
            return@withContext try {
                identifyQishuiLogin(login, force = true).session
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val current = requireQishuiLogin(login)
                reportQishuiProfileFailure(login, error)
                current
            }
        }
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) return@withContext null
        val prefs = context.platformAccountStore.data.first()
        val encrypted = prefs[keyFor(source)]
        val cookie = decryptCookie(prefs, source)
        if (cookie.isBlank()) {
            refreshedSessions.update { it - source }
            return@withContext null
        }
        val parsed = inspectSession(source, cookie)
        val base = if (encrypted != null && source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) {
            parsed.copy(credentialGeneration = credentialDigest(encrypted))
        } else parsed
        val refreshed = try {
            when (source) {
                MusicSource.QQ -> refreshQqSession(base, cookie)
                MusicSource.KUGOU -> refreshKugouSession(base, cookie)
                MusicSource.BODIAN -> refreshBodianSession(base, cookie)
                else -> base
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: BodianApiException) {
            if (error.signedOut) base.copy(loggedIn = false, writeReady = false, vipKnown = false, vipType = 0)
            else base
        } catch (_: Exception) { base }
        if (context.platformAccountStore.data.first()[keyFor(source)] != encrypted) return@withContext session(source).first()
        refreshedSessions.update { it + (source to refreshed) }
        if (source == MusicSource.KUGOU && refreshed.kugouEdition == KugouClientEdition.CONCEPT) {
            verificationScope.launch { maintainKugouConceptBenefit() }
        } else if (source == MusicSource.BODIAN && refreshed.loggedIn) {
            verificationScope.launch { maintainBodianDailyCheckIn() }
        }
        refreshed
    }

    suspend fun saveWebCookies(source: MusicSource, cookieFragments: List<String>): PlatformSession {
        require(source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI)) { "该音源不使用网页 Cookie 登录" }
        val cookie = normalizeCookies(cookieFragments)
        return persistPlatformCookie(source, cookie)
    }

    internal suspend fun saveVerifiedQishuiQrCookies(raw: String, stillCurrent: () -> Boolean): PlatformSession {
        val cookie = normalizeCookies(listOf(raw))
        val result = qishuiGet("/luna/pc/me", mapOf("aid" to "386088"), cookie)
        parseQishuiProfile(result, "pending")
        currentCoroutineContext().ensureActive()
        check(stillCurrent()) { "汽水二维码已失效，请刷新" }
        return persistPlatformCookie(MusicSource.QISHUI, cookie)
    }

    internal suspend fun saveKugouQrCookies(edition: KugouClientEdition, credentials: String): PlatformSession {
        val cookie = normalizeCookies(listOf(credentials, "${KugouClientEdition.CookieKey}=${edition.storedValue}"))
        return persistPlatformCookie(MusicSource.KUGOU, cookie).also {
            if (edition == KugouClientEdition.CONCEPT) verificationScope.launch {
                maintainKugouConceptBenefit()
            }
        }
    }

    internal suspend fun saveBodianQrSession(auth: BodianAuth): PlatformSession {
        require(auth.isValid) { "波点音乐登录票据不完整" }
        val cookie = bodianSessionCookie(auth)
        return persistPlatformCookie(MusicSource.BODIAN, cookie).also {
            verificationScope.launch {
                refreshSession(MusicSource.BODIAN)
                maintainBodianDailyCheckIn()
            }
        }
    }

    fun savedKugouEditions(): Flow<Set<KugouClientEdition>> = context.platformAccountStore.data.map { prefs ->
        KugouClientEdition.entries.filterTo(linkedSetOf()) { !prefs[kugouEditionKey(it)].isNullOrBlank() }.toSet()
    }.distinctUntilChanged()

    internal suspend fun useSavedKugouEdition(edition: KugouClientEdition): PlatformSession {
        val encrypted = context.platformAccountStore.data.first()[kugouEditionKey(edition)]
        check(!encrypted.isNullOrBlank()) { "请先扫码登录${edition.displayName}" }
        return saveKugouQrCookies(edition, crypto.decrypt(encrypted))
    }

    private suspend fun persistPlatformCookie(source: MusicSource, cookie: String): PlatformSession {
        val session = inspectSession(source, cookie)
        check(session.loggedIn) { session.message.ifBlank { "${source.displayName}登录票据不完整" } }
        return withMetadataCredentialChange(source) {
            if (source == MusicSource.KUGOU || source == MusicSource.BODIAN) refreshedSessions.update { it - source }
            val encrypted = crypto.encrypt(cookie)
            context.platformAccountStore.edit { prefs ->
                if (source == MusicSource.KUGOU) {
                    val previous = decryptCookie(prefs, source)
                    val previousEdition = KugouClientEdition.fromCookie(previous)
                    if (previous.isNotBlank() && prefs[kugouEditionKey(previousEdition)] == null) {
                        prefs[Keys.KUGOU]?.let { prefs[kugouEditionKey(previousEdition)] = it }
                    }
                    session.kugouEdition?.let { prefs[kugouEditionKey(it)] = encrypted }
                }
                if (source == MusicSource.QISHUI) {
                    prefs.remove(Keys.QISHUI_PROFILE)
                    prefs.remove(Keys.QISHUI_DAILY_SONGS)
                }
                prefs[keyFor(source)] = encrypted
            }
            dailyPreviewState(source).bind(session.userId)
            dailySongsCache.update { caches -> caches.filter { (provider, value) -> provider != source || value.accountId == session.userId } }
            if (source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) restoreLiked(source)
            if (source == MusicSource.QQ || source == MusicSource.QISHUI) session.copy(credentialGeneration = credentialDigest(encrypted)) else session
        }
    }

    internal suspend fun maintainKugouConceptBenefit() {
        try {
            claimKugouConceptBenefitIfDue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("KugouAccount", "Daily benefit check failed (${failure.javaClass.simpleName})")
        }
    }

    internal suspend fun maintainBodianDailyCheckIn() {
        try {
            claimBodianDailyCheckInIfDue()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("BodianAccount", "Daily check-in failed (${failure.javaClass.simpleName})")
        }
    }

    private suspend fun claimKugouConceptBenefitIfDue() = kugouBenefitLock.withLock {
        val prefs = context.platformAccountStore.data.first()
        val edition = KugouClientEdition.CONCEPT
        val activeCookie = decryptCookie(prefs, MusicSource.KUGOU)
        val activeEdition = activeCookie.takeIf(String::isNotBlank)?.let(KugouClientEdition::fromCookie)
        val usingActive = activeEdition == edition
        val cookie = when {
            usingActive -> activeCookie
            else -> prefs[Keys.KUGOU_CONCEPT]?.let { runCatching { crypto.decrypt(it) }.getOrDefault("") }.orEmpty()
        }
        if (cookie.isBlank()) {
            android.util.Log.i("KugouAccount", "Daily check-in skipped: no Concept session (activeEdition=$activeEdition)")
            return@withLock
        }
        val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: run {
            android.util.Log.w("KugouAccount", "Daily check-in skipped: Concept cookie incomplete")
            return@withLock
        }
        val day = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
        val marker = "${md5(auth.userId)}:$day"
        if (marker in prefs[Keys.KUGOU_BENEFIT_ATTEMPTS].orEmpty()) {
            android.util.Log.i("KugouAccount", "Daily check-in already confirmed for $day")
            return@withLock
        }
        val nowMs = System.currentTimeMillis()
        if ((kugouBenefitRetryAfterMs[marker] ?: 0L) > nowMs) {
            android.util.Log.i("KugouAccount", "Daily check-in in retry backoff")
            return@withLock
        }
        val network = context.getSystemService(ConnectivityManager::class.java)
        if (network?.getNetworkCapabilities(network.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
            android.util.Log.w("KugouAccount", "Daily check-in skipped: no active internet capability")
            return@withLock
        }
        val now = (nowMs / 1000).toString()
        val params = linkedMapOf(
            "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to edition.appId,
            "clientver" to edition.clientVersion, "clienttime" to now, "token" to auth.token,
            "userid" to auth.userId, "source_id" to "90139", "receive_day" to day,
        )
        params["signature"] = kugouAndroidSignature(params, "", edition.androidSalt)
        val url = "https://gateway.kugou.com/youth/v1/recharge/receive_vip_listen_song".toHttpUrl().newBuilder().apply {
            params.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val request = Request.Builder().url(url).post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .header("Cookie", kugouRequestCookie(cookie))
            .header("User-Agent", KUGOU_ANDROID_UA).header("dfid", auth.dfid).header("mid", auth.mid)
            .header("clienttime", now).header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build()
        val confirmed = try {
            withContext(Dispatchers.IO) {
                albumCollectionWriteClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    val status = root?.firstLong("status")
                    val code = root?.firstLong("error_code", "errcode", "err_code", "errorCode")
                    val ok = classifyKugouDailyCheckInResponse(response.isSuccessful, root)
                    android.util.Log.i("KugouAccount", "Daily check-in http=${response.code} status=$status errorCode=$code confirmed=$ok")
                    ok
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("KugouAccount", "Daily check-in request failed (${failure.javaClass.simpleName})")
            false
        }
        if (confirmed) {
            kugouBenefitRetryAfterMs.remove(marker)
            context.platformAccountStore.edit { current ->
                val kept = current[Keys.KUGOU_BENEFIT_ATTEMPTS].orEmpty().filterTo(mutableSetOf()) { it.endsWith(":$day") }
                kept.add(marker)
                current[Keys.KUGOU_BENEFIT_ATTEMPTS] = kept
            }
            if (usingActive && context.platformAccountStore.data.first()[Keys.KUGOU] == prefs[Keys.KUGOU]) {
                refreshSession(MusicSource.KUGOU)
            }
        } else {
            kugouBenefitRetryAfterMs[marker] = System.currentTimeMillis() + 3 * 60_000L
        }
    }

    private suspend fun claimBodianDailyCheckInIfDue() = bodianBenefitLock.withLock {
        val prefs = context.platformAccountStore.data.first()
        val cookie = decryptCookie(prefs, MusicSource.BODIAN)
        val auth = parseBodianAuth(cookie) ?: return@withLock
        val day = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString()
        val marker = "${md5(auth.uid)}:$day"
        if (marker in prefs[Keys.BODIAN_CHECKIN_DAYS].orEmpty()) {
            android.util.Log.i("BodianAccount", "Daily check-in already confirmed for $day")
            return@withLock
        }
        val nowMs = System.currentTimeMillis()
        if ((bodianBenefitRetryAfterMs[marker] ?: 0L) > nowMs) {
            android.util.Log.i("BodianAccount", "Daily check-in in retry backoff")
            return@withLock
        }
        val network = context.getSystemService(ConnectivityManager::class.java)
        if (network?.getNetworkCapabilities(network.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true) {
            android.util.Log.w("BodianAccount", "Daily check-in skipped: no active internet capability")
            return@withLock
        }
        val confirmed = try {
            val (httpOk, root) = bodianApi.getRawRoot(
                path = "ucenter/vip/give/popup",
                params = mapOf("action" to "play"),
                auth = auth,
            )
            val code = root?.bodianLong("code")
            val ok = classifyBodianDailyCheckInResponse(httpOk, root)
            android.util.Log.i("BodianAccount", "Daily check-in httpOk=$httpOk code=$code confirmed=$ok")
            ok
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("BodianAccount", "Daily check-in request failed (${failure.javaClass.simpleName})")
            false
        }
        if (confirmed) {
            bodianBenefitRetryAfterMs.remove(marker)
            context.platformAccountStore.edit { current ->
                val kept = current[Keys.BODIAN_CHECKIN_DAYS].orEmpty().filterTo(mutableSetOf()) { it.endsWith(":$day") }
                kept.add(marker)
                current[Keys.BODIAN_CHECKIN_DAYS] = kept
            }
            if (context.platformAccountStore.data.first()[Keys.BODIAN] == prefs[Keys.BODIAN]) {
                refreshSession(MusicSource.BODIAN)
            }
        } else {
            bodianBenefitRetryAfterMs[marker] = System.currentTimeMillis() + 3 * 60_000L
        }
    }

    /** 仅供同进程的平台搜索/播放适配器使用；返回值不得写入日志。 */
    suspend fun cookieOrNull(source: MusicSource): String? {
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) return null
        val cookie = decryptCookie(context.platformAccountStore.data.first(), source).takeIf(String::isNotBlank)
            ?: return null
        return if (source == MusicSource.KUGOU) kugouSessionCookie(cookie) else cookie
    }

    suspend fun logout(source: MusicSource) {
        // QR confirmation takes Passport before the account lock. Never invert that order on logout.
        if (source == MusicSource.QISHUI) qishuiPassport.withLogout { logoutAccount(source) }
        else logoutAccount(source)
    }

    private suspend fun logoutAccount(source: MusicSource): Unit = withMetadataCredentialChange(source) {
        val accountId = session(source).first()?.userId.orEmpty()
        dailyPreviewState(source).clear()
        if (source == MusicSource.SPOTIFY) spotify.logout()
        else {
            context.platformAccountStore.edit {
                it.remove(keyFor(source))
                if (source == MusicSource.QISHUI) it.remove(Keys.QISHUI_PROFILE)
                if (source == MusicSource.KUGOU) {
                    it.remove(Keys.KUGOU_STANDARD)
                    it.remove(Keys.KUGOU_CONCEPT)
                }
            }
        }
        dailyCacheKey(source)?.let { key ->
            context.platformAccountStore.edit { it.remove(key) }
        }
        decryptedCookieCache.remove(source)
        refreshedSessions.value = refreshedSessions.value - source
        playlistCache.update { it - source }
        playlistCacheLoadedAt.update { it - source }
        playlistSongsCache.update { cached ->
            cached.filterKeys { !it.startsWith("${source.name}:") }
        }
        dailySongsCache.update { it - source }
        dailyPreviewState(source).clear()
        favoriteStateLock.withLock {
            favoriteStates[source]?.bind("")
            favoriteRestored.remove(source)
            favoriteKnowledge.update { it - source }
            likedKeys.update { current -> replaceSourceLikedKeys(current, source, emptySet()) }
            favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
            favoriteSnapshotStore.remove(source, accountId)
        }
        restoredCatalogAccounts.remove(source)
        playlistCatalogDiskCache.remove(source, accountId)
        if (source == MusicSource.QISHUI) qishuiCollectionFiles.remove(source.name, accountId, "mixed")
    }

    /** Local restore only. No per-song API or cloud catalogue request belongs on this path. */
    suspend fun restoreLiked(source: MusicSource) = withContext(Dispatchers.IO) {
        if (source == MusicSource.QISHUI) {
            val login = captureQishuiLogin() ?: return@withContext
            if (login.session.userId.isNotBlank()) withQishuiFavorites(login) { }
            return@withContext
        }
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) return@withContext
        favoriteStateLock.withLock {
            val accountId = session(source).first()?.takeIf { it.loggedIn }?.userId.orEmpty()
            val state = favoriteStates.getOrPut(source) { FavoriteStateLedger() }
            if (state.bind(accountId)) {
                favoriteRestored.remove(source)
                favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
                publishFavoriteState(source, state)
            }
            if (source !in favoriteRestored && accountId.isNotBlank()) {
                state.restore(favoriteSnapshotStore.read(source, accountId))
                favoriteRestored.add(source)
            }
            val latestAccount = session(source).first()?.takeIf { it.loggedIn }?.userId.orEmpty()
            if (latestAccount != accountId) {
                state.bind(latestAccount)
                favoriteRestored.remove(source)
                favoriteCheckedAt.removeAll { it.startsWith("${source.name}:") }
            }
            publishFavoriteState(source, state)
        }
    }

    fun cachedLiked(song: Song): Boolean? {
        if (song.source != MusicSource.PLUGIN) return favoriteKnowledge.value[song.source]?.snapshot?.lookup(song.favoriteIdentityKey())
        val pluginId = song.pluginId ?: return null
        val account = pluginAccountOwner(pluginId) ?: return null
        if (pluginFavoriteOwners[pluginId] != account) return null
        return pluginFavoriteChanges[song.stableKey]?.takeIf { it.owner == account }?.liked
            ?: true.takeIf { song.stableKey in likedKeys.value }
    }

    private fun publishFavoriteState(source: MusicSource, state: FavoriteStateLedger) {
        likedKeys.update { current -> replaceSourceLikedKeys(current, source, state.likedKeys()) }
        val owner = state.token().accountId
        favoriteKnowledge.update { current ->
            val existing = current[source]?.takeIf { it.accountId == owner }
            current + (source to (existing?.copy(snapshot = state.confirmed) ?: AccountFavoriteSnapshot(owner, state.confirmed)))
        }
    }

    private suspend fun persistFavoriteState(source: MusicSource, state: FavoriteStateLedger) {
        val account = state.token().accountId
        state.confirmed?.let { favoriteSnapshotStore.write(source, account, it) }
    }

    private suspend fun <T> withFavoriteRead(
        source: MusicSource,
        read: suspend (FavoriteStateLedger.ReadLease?) -> T,
    ): T {
        val lease = favoriteStateLock.withLock { favoriteStates[source]?.beginRead() }
        try {
            return read(lease)
        } finally {
            if (lease != null) withContext(NonCancellable) {
                favoriteStateLock.withLock { favoriteStates[source]?.endRead(lease) }
            }
        }
    }

    /** Restores the adjacent page's metadata without starting hidden-page network work. */
    suspend fun restoreCachedPlaylists(source: MusicSource) = withContext(Dispatchers.IO) {
        if (source !in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) return@withContext
        val owner = metadataOwner(source)
        if (owner.accountId.isBlank()) return@withContext
        playlistLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
            requireMetadataOwner(owner)
            if (restoredCatalogAccounts[source] == owner.accountId) return@withLock
            val disk = playlistCatalogDiskCache.readPlatformSnapshot(source, owner.accountId)?.takeIf { snapshot ->
                source != MusicSource.QISHUI || snapshot.value.all {
                    it.source == source && validQishuiId(it.id) && it.name.isNotBlank() && it.trackCount >= -1 &&
                        it.platformData[QISHUI_DIRECTORY_OWNER]?.let { id -> id == owner.accountId } != false
                }
            }
            requireMetadataOwner(owner)
            synchronized(metadataGuard) {
                if (metadataOwners[source] != owner) throw CancellationException("Account changed")
                restoredCatalogAccounts[source] = owner.accountId
                if (disk == null) return@withLock
                val rows = if (source == MusicSource.QISHUI) disk.value.map {
                    it.bindQishuiDirectory(owner.credentialHash, owner.accountId).unconfirmedDirectoryHeart()
                } else disk.value
                playlistCache.update { it + (source to rows) }
                playlistCacheLoadedAt.update { it + (source to disk.updatedAtMs) }
                publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = disk.updatedAtMs, isCached = true))
            }
        }
    }

    /** Returns the signed-in account's QQ 每日30首, Kugou 每日推荐, or Qishui 每日推荐 in service order. */
    suspend fun loadDailySongs(
        source: MusicSource,
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = true,
    ): List<Song> = withContext(Dispatchers.IO) {
        if (source == MusicSource.QQ) return@withContext loadAccountQqDaily(forceRefresh, allowStaleOnFailure)
        require(source == MusicSource.KUGOU || source == MusicSource.QISHUI || source == MusicSource.BODIAN) { "${source.displayName}不支持账号日推" }
        val qishuiLogin = if (source == MusicSource.QISHUI) {
            captureQishuiLogin()?.let { identifyQishuiLogin(it) }
        } else null
        val accountId = if (source == MusicSource.QISHUI) {
            qishuiLogin?.session?.userId.orEmpty()
        } else {
            session(source).first()?.takeIf { it.loggedIn }?.userId.orEmpty()
        }
        val preview = dailyPreviewState(source)
        if (accountId.isBlank()) {
            preview.clear()
            dailySongsCache.update { it - source }
            return@withContext emptyList()
        }
        val token = preview.bind(accountId)
        val targetWindow = currentDailyWindowDate()
        val requestedAt = System.currentTimeMillis()
        val targetWindowKey = targetWindow.toString()
        fun freshCache(): CachedDailySongs? = dailySongsCache.value[source]?.takeIf {
            it.accountId == accountId && it.date == targetWindow && !forceRefresh
        }

        fun publish(cache: CachedDailySongs) = preview.publish(token, cache.date, cache.songs, qualityReady = true)
        freshCache()?.let { publish(it); return@withContext it.songs }
        dailySongLoadLocks.getOrPut(source) { Mutex() }.withLock {
            if (!preview.isCurrent(token) || session(source).first()?.userId != accountId) return@withLock emptyList()
            dailySongsCache.update { all -> all.filter { (provider, value) -> provider != source || value.accountId == accountId } }
            freshCache()?.let { publish(it); return@withLock it.songs }
            var staleFallback: List<Song>? = null
            if (!forceRefresh) {
                if (dailySongsCache.value[source] == null) {
                    readDailySongsFromDisk(source, accountId, targetWindow)?.let { disk ->
                        val windowDate = parseWindowDate(disk.windowDate) ?: return@let
                        staleFallback = disk.songs
                        dailySongsCache.update {
                            it + (source to CachedDailySongs(
                                windowDate,
                                disk.loadedAt,
                                disk.songs,
                                accountId,
                            ))
                        }
                    }
                }
                dailySongsCache.value[source]?.let(::publish)
                dailySongsCache.value[source]?.takeIf { it.date == targetWindow }?.songs?.let { return@withLock it }
                staleFallback = staleFallback ?: dailySongsCache.value[source]?.songs?.takeIf { it.isNotEmpty() }
            }
            if (forceRefresh) {
                dailySongsCache.value[source]?.takeIf { it.date == targetWindow && it.loadedAt >= requestedAt }
                    ?.songs?.let { return@withLock it }
            }

            val songs = runCatching {
                when (source) {
                    MusicSource.QISHUI -> loadQishuiDailySongs(requireNotNull(qishuiLogin))
                    MusicSource.BODIAN -> loadBodianDailySongs()
                    else -> loadKugouDailySongs()
                }
            }.getOrElse { throwable ->
                if (throwable is CancellationException) throw throwable
                if (!preview.isCurrent(token) || session(source).first()?.userId != accountId) return@withLock emptyList()
                if (!allowStaleOnFailure) throw throwable
                readDailySongsFromDisk(source, accountId, targetWindow)?.takeIf { it.windowDate == targetWindowKey }?.let { payload ->
                    dailySongsCache.update {
                        it + (source to CachedDailySongs(targetWindow, payload.loadedAt, payload.songs, accountId))
                    }
                    preview.publish(token, targetWindow, payload.songs, qualityReady = true)
                    return@withLock payload.songs
                }
                staleFallback?.takeIf { it.isNotEmpty() }?.let { return@withLock it }
                throw throwable
            }

            currentCoroutineContext().ensureActive()
            if (!preview.isCurrent(token) || session(source).first()?.userId != accountId) return@withLock emptyList()
            val cache = CachedDailySongs(
                date = targetWindow,
                loadedAt = System.currentTimeMillis(),
                songs = songs.map(::sanitizeDailySong),
                accountId = accountId,
            )
            dailySongsCache.update { it + (source to cache) }
            publish(cache)
            writeDailySongsToDisk(source, CachedPlatformDailyPayload(targetWindowKey, cache.loadedAt, cache.songs, accountId))
            songs
        }
    }

    suspend fun toggleFavoriteFromUi(
        song: Song,
        expectedOwner: String? = null,
        expectedCredentialGeneration: String? = null,
        displayedLiked: Boolean? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (song.source == MusicSource.QISHUI) {
            return@withContext qishuiFavorite(song, QishuiFavoriteAction.TOGGLE, expectedOwner, expectedCredentialGeneration,
                displayedLiked.takeIf { !expectedCredentialGeneration.isNullOrBlank() && !expectedOwner.isNullOrBlank() })
        }
        if (song.source == MusicSource.QQ) return@withContext mutateQqTrack(null, song, desired = null,
            expectedOwner = expectedOwner, expectedCredentialGeneration = expectedCredentialGeneration)
        if (!expectedCredentialGeneration.isNullOrBlank()) check(metadataCredentialHash(song.source) == expectedCredentialGeneration) {
            "音乐账号已切换，请重试"
        }
        restoreLiked(song.source)
        val liked = cachedLiked(song) ?: refreshLiked(song)
        toggleLiked(song, liked, expectedOwner, expectedCredentialGeneration)
    }

    suspend fun toggleLiked(
        song: Song, currentlyLiked: Boolean, expectedOwner: String? = null, expectedCredentialGeneration: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (song.source == MusicSource.QISHUI) {
            val action = if (currentlyLiked) QishuiFavoriteAction.UNLIKE else QishuiFavoriteAction.LIKE
            return@withContext qishuiFavorite(song, action, expectedOwner, expectedCredentialGeneration)
        }
        if (song.source == MusicSource.PLUGIN) return@withContext togglePluginLiked(song, currentlyLiked, expectedOwner)
        if (song.source == MusicSource.QQ) return@withContext mutateQqTrack(null, song, !currentlyLiked, expectedOwner, expectedCredentialGeneration)
        val target = !currentlyLiked
        val key = song.platformKey()
        restoreLiked(song.source)
        val requestedMetadataOwner = metadataOwner(song.source)
        check(expectedCredentialGeneration.isNullOrBlank() || requestedMetadataOwner.credentialHash == expectedCredentialGeneration) {
            "音乐账号已切换，请重试"
        }
        val requestedAccount = session(song.source).first()?.userId
        check(expectedOwner == null || (expectedOwner.isNotBlank() && requestedAccount == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        check(expectedOwner == null || song.source == MusicSource.QQ || song.source == MusicSource.KUGOU || song.source == MusicSource.BODIAN) {
            "该来源暂不支持账号隔离的批量写入"
        }
        val requestedState = favoriteStateLock.withLock { favoriteStates[song.source]?.token() }
        favoriteWriteLanes.withLock<Unit>(key) {
            var mutation: FavoriteStateLedger.Mutation? = null
            var legacyMutationStarted = false
            try {
                check(session(song.source).first()?.userId == requestedAccount) { "音乐账号已切换，请重试" }
                val wasKnownLiked = cachedLiked(song)
                val boundCookie = if (song.source == MusicSource.QQ || song.source == MusicSource.KUGOU || song.source == MusicSource.BODIAN) {
                    requireCookie(song.source, expectedOwner).also {
                        check(inspectSession(song.source, it).userId == requestedAccount) { "音乐账号已切换，请重试" }
                    }
                } else null
                // Start the optimistic change in the same ordered lane as its official write.
                val change = favoriteStateLock.withLock {
                    check(requestedState == null || favoriteStates[song.source]?.isCurrent(requestedState) == true) {
                        "音乐账号已切换，请重试"
                    }
                    favoriteStates[song.source]?.takeIf { it.token().accountId.isNotBlank() }?.let { state ->
                        state.beginMutation(key, target).also { publishFavoriteState(song.source, state) }
                    }
                }
                mutation = change
                if (change == null) {
                    legacyMutationStarted = true
                    likedKeys.update { if (target) it + key else it - key }
                }
                when (song.source) {
                    MusicSource.SPOTIFY -> spotify.setLiked(song, target)
                    MusicSource.KUGOU -> kugouSetLiked(song, target, checkNotNull(boundCookie))
                    MusicSource.BODIAN -> bodianSetLiked(song, target, checkNotNull(boundCookie))
                    else -> error("${song.source.displayName}不属于平台账号写入")
                }
                var confirmedForAccount = change == null
                if (change != null) withContext(NonCancellable) {
                    favoriteStateLock.withLock {
                        val state = favoriteStates.getValue(song.source)
                        if (session(song.source).first()?.userId == change.read.accountId &&
                            state.finishMutation(change, true, System.currentTimeMillis())) {
                            confirmedForAccount = true
                            favoriteCheckedAt.mark(key)
                            publishFavoriteState(song.source, state)
                            persistFavoriteState(song.source, state)
                        }
                    }
                }
                if (confirmedForAccount && session(song.source).first()?.userId == requestedAccount &&
                    (!target || wasKnownLiked != true)) {
                    dailyHearts.recordConfirmed(song.source.name, requestedAccount.orEmpty(), key, target)
                }
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    val change = mutation
                    if (change != null) favoriteStateLock.withLock {
                        val state = favoriteStates.getValue(song.source)
                        if (session(song.source).first()?.userId == change.read.accountId &&
                            state.finishMutation(change, false, System.currentTimeMillis())) {
                            publishFavoriteState(song.source, state)
                        }
                    } else if (legacyMutationStarted && session(song.source).first()?.userId == requestedAccount) {
                        likedKeys.update { if (currentlyLiked) it + key else it - key }
                    }
                }
                throw error
            }
        }

        if (!metadataOwnerIsCurrent(requestedMetadataOwner) || session(song.source).first()?.userId != requestedAccount) return@withContext target

        val favorite = when (song.source) {
            MusicSource.KUGOU -> cachedPlaylists(MusicSource.KUGOU).firstOrNull(PlatformPlaylist::favorite)
                ?: loadPlaylists(MusicSource.KUGOU).firstOrNull(PlatformPlaylist::favorite)
            MusicSource.BODIAN -> cachedPlaylists(MusicSource.BODIAN).firstOrNull(PlatformPlaylist::favorite)
                ?: loadPlaylists(MusicSource.BODIAN).firstOrNull(PlatformPlaylist::favorite)
            else -> null
        }
        favorite?.let { playlist ->
            updateCachedPlaylistSongs(playlist, requestedAccount.orEmpty(), requestedMetadataOwner) { current ->
                if (target) {
                    if (current.any { it.matchesPlatformTrack(song) }) current else listOf(song) + current
                } else current.filterNot { it.matchesPlatformTrack(song) }
            }
            _playlistMutations.emit(PlatformPlaylistMutation(song.source, playlist.id))
        }

        // Confirmation remains asynchronous: it can diagnose eventual-consistency failures without
        // keeping the heart button blocked for several full Kugou cloud-list scans.
        if (song.source == MusicSource.KUGOU) {
            verificationScope.launch {
                delay(900)
                val confirmed = runCatching { isLikedOnCloud(song) }.getOrNull()
                if (confirmed != null && confirmed != target) {
                    Log.w("PlatformCloudWrite", "${song.source.name} liked verification pending for ${song.stableKey}")
                }
            }
        }
        target
    }

    suspend fun refreshLiked(song: Song): Boolean = withContext(Dispatchers.IO) {
        if (song.source == MusicSource.QISHUI) return@withContext qishuiFavorite(song, QishuiFavoriteAction.READ)
        if (song.source == MusicSource.PLUGIN) return@withContext refreshPluginLiked(song)
        if (song.source == MusicSource.QQ) return@withContext refreshQqLiked(song)
        restoreLiked(song.source)
        val key = song.favoriteIdentityKey()
        favoriteReadLanes.withLock(key) {
            val cached = favoriteStateLock.withLock { cachedLiked(song)?.takeIf { favoriteCheckedAt.isRecent(key) } }
            if (cached != null) return@withLock cached
            val requestedAccount = session(song.source).first()?.userId
            withFavoriteRead(song.source) { read ->
                val liked = isLikedOnCloud(song)
                currentCoroutineContext().ensureActive()
                favoriteStateLock.withLock {
                    if (session(song.source).first()?.userId != requestedAccount) throw CancellationException("Account changed")
                    val state = favoriteStates[song.source]
                    if (state != null && read != null) {
                        if (requestedAccount.orEmpty() != read.accountId || !state.isCurrent(read)) {
                            throw CancellationException("Account changed")
                        }
                        if (requestedAccount == read.accountId &&
                            state.acceptRead(read, key, liked, System.currentTimeMillis())) {
                            favoriteCheckedAt.mark(key)
                            publishFavoriteState(song.source, state)
                            persistFavoriteState(song.source, state)
                        }
                        state.lookup(key) ?: liked
                    } else {
                        likedKeys.update { if (liked) it + key else it - key }
                        liked
                    }
                }
            }
        }
    }

    /** Account replacement and all Qishui ledger/disk transitions use this same lock order. */
    private suspend fun <T> withQishuiFavorites(login: QishuiLogin, block: suspend (FavoriteStateLedger) -> T): T =
        qishuiLoginLock.withLock {
            val source = MusicSource.QISHUI
            val account = requireQishuiLogin(login).userId
            check(account.isNotBlank() && account == login.session.userId) { "汽水账号资料尚未确认" }
            favoriteStateLock.withLock {
                val state = favoriteStates.getOrPut(source) { FavoriteStateLedger() }
                if (state.bind(account)) favoriteRestored.remove(source)
                if (source !in favoriteRestored) {
                    // Older app versions could persist complete coverage from a mixed entity collection.
                    state.restore(favoriteSnapshotStore.read(source, account)?.copy(complete = false))
                    favoriteRestored.add(source)
                    publishFavoriteState(source, state)
                }
                block(state)
            }
        }

    /** One account-wide read can populate every unknown row without blocking list composition. */
    internal suspend fun prepareQishuiDailyHearts(rows: List<Song>, owner: String, generation: String) {
        val snapshot = favoriteSnapshots.value[MusicSource.QISHUI]
        val firstUnknown = rows.firstOrNull {
            it.source == MusicSource.QISHUI && it.remoteId?.let(::validQishuiId) == true && snapshot?.lookup(it, owner) == null
        } ?: return
        qishuiFavorite(firstUnknown, QishuiFavoriteAction.READ, owner, generation)
    }

    private suspend fun qishuiFavorite(
        song: Song, action: QishuiFavoriteAction, expectedOwner: String? = null, expectedCredentialGeneration: String? = null,
        displayedLiked: Boolean? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val id = song.remoteId?.takeIf(::validQishuiId) ?: error("缺少汽水歌曲 ID")
        val captured = captureQishuiLogin() ?: throw QishuiBusinessRejection.loginRequired()
        if (expectedCredentialGeneration != null && expectedCredentialGeneration != captured.session.credentialGeneration) {
            throw CancellationException("汽水账号已切换")
        }
        val login = readQishuiHeartState { identifyQishuiLogin(captured) }
        if (expectedOwner != null && expectedOwner != login.session.userId) throw CancellationException("汽水账号已切换")
        val key = song.platformKey()
        // Reserve this UI tap before the account-wide lane: a different track may be waiting for
        // a slow collection read. Account replacement clears the projection under the same locks.
        val tap = if (action == QishuiFavoriteAction.TOGGLE) withQishuiFavorites(login) { state ->
            val intent = QishuiHeartTap(displayedLiked)
            favoriteKnowledge.update { current ->
                val visible = current[MusicSource.QISHUI]?.takeIf { it.accountId == login.session.userId }
                    ?: AccountFavoriteSnapshot(login.session.userId, state.confirmed)
                current + (MusicSource.QISHUI to visible.beginTap(key, intent))
            }
            intent
        } else null
        try {
            val checks = QishuiFavoriteChecks(favoriteCheckedAt, login.session.credentialGeneration)
            favoriteWriteLanes.withLock(checks.collectionKey) {
                val checked = withQishuiFavorites(login) { state ->
                    state.confirmed?.lookup(key)?.takeIf { checks.isRecent(id) }
                }
                applyQishuiFavorite(action, checked, read = { readQishuiFavorite(login, id, checks) }, tap = tap) { target ->
                    if (tap != null && tap.target == null) updateQishuiTap(key, tap, target)
                    writeQishuiHeart(login, id, key, target, checks)
                }.also { requireQishuiLogin(login) }
            }
        } finally {
            // No suspension: cancellation, rejection and stale sessions cannot leave a preview behind.
            if (tap != null) updateQishuiTap(key, tap, null)
        }
    }

    private fun updateQishuiTap(key: String, tap: QishuiHeartTap, target: Boolean?) {
        favoriteKnowledge.update { current ->
            val previous = current[MusicSource.QISHUI] ?: return@update current
            val next = previous.updateTap(key, tap, target)
            if (next === previous) current else current + (MusicSource.QISHUI to next)
        }
    }

    private suspend fun writeQishuiHeart(
        login: QishuiLogin, id: String, key: String, target: Boolean, checks: QishuiFavoriteChecks,
    ) {
        val owner = qishuiMetadataOwner(login)
        restoreQishuiLibraryCollection(owner)
        val change = withQishuiFavorites(login) { state ->
            state.beginMutation(key, target, showPending = false)
        }
        var verified: QishuiFavoriteCollection? = null
        try {
            val detail = qishuiSetLiked(login, id, target)
            requireMetadataOwner(owner)
            val updated = qishuiCollectionFor(owner).withVerifiedHeartDetail(detail, System.currentTimeMillis())
            if (!commitMetadata(owner, {
                    qishuiCollectionState.value = updated
                    playlistSongsCache.update { it - "${owner.source.name}:$QISHUI_LIKED_VIEW_ID" }
                })) throw CancellationException("汽水账号已切换")
            verified = detail.qishuiFavoriteObservation()
            qishuiCollectionFiles.write(owner.source.name, owner.accountId, "mixed", QishuiLibraryCollection(
                updated.rows, updated.refresh.errorMessage, updated.confirmedKinds, updated.sectionWarnings),
                QishuiLibraryCollection.serializer(), checkNotNull(updated.refresh.updatedAtMs),
                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
        } finally {
            withContext(NonCancellable) {
                withQishuiFavorites(login) { state ->
                    val confirmed = verified != null
                    val now = System.currentTimeMillis()
                    if (!state.finishMutation(change, confirmed, now)) throw CancellationException("汽水账号已切换")
                    verified?.let { observed ->
                        val read = state.beginRead()
                        try {
                            if (observed.accept(state, read, now)) checks.recordRead(observed)
                        } finally {
                            state.endRead(read)
                        }
                    }
                    checks.finishWrite(id, confirmed)
                    publishFavoriteState(MusicSource.QISHUI, state)
                    if (confirmed) {
                        persistFavoriteState(MusicSource.QISHUI, state)
                        dailyHearts.recordConfirmed(MusicSource.QISHUI.name, login.session.userId, key, target)
                    }
                }
            }
        }
    }

    private suspend fun readQishuiFavorite(login: QishuiLogin, id: String, checks: QishuiFavoriteChecks): Boolean? =
        withFavoriteRead(MusicSource.QISHUI) { lease ->
            val result = try {
                qishuiLikedDetail(login).qishuiFavoriteObservation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                withQishuiFavorites(login) { checks.recordRead(null) }
                throw error
            }
            val observed = result.liked(id)
            withQishuiFavorites(login) { state ->
                if (lease == null || !state.isCurrent(lease)) throw CancellationException("汽水账号已切换")
                if (result.accept(state, lease, System.currentTimeMillis())) {
                    checks.recordRead(result)
                    publishFavoriteState(MusicSource.QISHUI, state)
                    persistFavoriteState(MusicSource.QISHUI, state)
                }
                observed
            }
        }

    private suspend fun togglePluginLiked(song: Song, currentlyLiked: Boolean, expectedOwner: String?): Boolean {
        val pluginId = requireNotNull(song.pluginId) { "歌曲缺少插件来源" }
        val trackId = song.remoteId ?: error("歌曲缺少原始编号")
        musicPlugins.initialize()
        val requestedOwner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
        check(expectedOwner == null || expectedOwner == requestedOwner) { "插件账号已切换，请刷新后重试" }
        return favoriteWriteLanes.withLock(song.stableKey) {
            check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
            val owner = musicPlugins.accountScope(pluginId)
            val target = !currentlyLiked
            favoriteStateLock.withLock {
                check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
                bindPluginFavoritesLocked(pluginId, requestedOwner)
            }
            val method = if (song.platformData["pluginKind"] == "episode") "likeEpisode" else "like"
            try {
                musicPlugins.call(pluginId, method, buildJsonObject { put("id", trackId); put("on", target) }, expectedAccountScope = owner)
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    favoriteStateLock.withLock {
                        if (pluginFavoriteOwners[pluginId] == requestedOwner) {
                            pluginFavoriteChanges.remove(song.stableKey)
                            likedKeys.update { it - song.stableKey }
                            _pluginFavoriteRevision.update { it + 1 }
                        }
                    }
                }
                throw error
            }
            favoriteStateLock.withLock {
                check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
                recordPluginLikedLocked(requestedOwner, song, target)
            }
            dailyHearts.recordConfirmed(song.source.name, requestedOwner, song.stableKey, target)
            target
        }
    }

    private suspend fun refreshPluginLiked(song: Song): Boolean {
        val pluginId = requireNotNull(song.pluginId) { "歌曲缺少插件来源" }
        val trackId = song.remoteId ?: error("歌曲缺少原始编号")
        musicPlugins.initialize()
        return favoriteWriteLanes.withLock(song.stableKey) {
            val requestedOwner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
            val owner = musicPlugins.accountScope(pluginId)
            favoriteStateLock.withLock {
                check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
                bindPluginFavoritesLocked(pluginId, requestedOwner)
            }
            val result = musicPlugins.call(pluginId, "isLiked", buildJsonObject {
                put("ids", buildJsonArray { add(JsonPrimitive(trackId)) })
            }, expectedAccountScope = owner) as? JsonObject ?: error("插件未返回收藏状态")
            val liked = (result[trackId] as? JsonPrimitive)?.booleanOrNull ?: error("插件未返回这首歌的收藏状态")
            favoriteStateLock.withLock {
                check(pluginAccountOwner(pluginId) == requestedOwner) { "插件账号已切换，请刷新后重试" }
                recordPluginLikedLocked(requestedOwner, song, liked)
            }
            liked
        }
    }

    private fun recordPluginLikedLocked(owner: String, song: Song, liked: Boolean) {
        pluginFavoriteChanges[song.stableKey] = PluginFavoriteChange(owner, song, liked)
        likedKeys.update { if (liked) it + song.stableKey else it - song.stableKey }
        _pluginFavoriteRevision.update { it + 1 }
    }

    private fun bindPluginFavoritesLocked(pluginId: String, owner: String) {
        if (pluginFavoriteOwners[pluginId] == owner) return
        pluginFavoriteChanges.entries.removeAll { it.value.song.pluginId == pluginId }
        likedKeys.update { keys -> keys.filterNot { it.startsWith("PLUGIN:$pluginId:") }.toSet() }
        pluginFavoriteOwners[pluginId] = owner
        _pluginFavoriteRevision.update { it + 1 }
    }

    private suspend fun isLikedOnCloud(song: Song): Boolean = when (song.source) {
            MusicSource.SPOTIFY -> spotify.isLiked(song)
            MusicSource.KUGOU -> {
                val cookie = requireCookie(MusicSource.KUGOU)
                val favorite = cachedPlaylists(MusicSource.KUGOU).firstOrNull { it.favorite }
                    ?: loadPlaylists(MusicSource.KUGOU).firstOrNull { it.favorite }
                    ?: error("酷狗喜欢歌单尚未加载，保留已有收藏状态")
                kugouFindFileId(favorite.id, song.remoteId.orEmpty(), cookie) != null
            }
            MusicSource.BODIAN -> bodianIsSongLiked(song)
            else -> false
        }

    fun cachedPlaylist(source: MusicSource, playlistId: String): PlatformPlaylist? =
        cachedPlaylists(source).findPlatformPlaylist(source, playlistId)

    private fun List<PlatformPlaylist>.findPlatformPlaylist(source: MusicSource, id: String): PlatformPlaylist? {
        firstOrNull { it.id == id }?.let { return it }
        if (source != MusicSource.QQ || !id.startsWith(QQ_DIR_PREFIX)) return null
        val directory = id.removePrefix(QQ_DIR_PREFIX)
        return singleOrNull { qqDirectoryId(it) == directory && !it.favorite }?.let {
            it.copy(id = id, platformData = it.platformData + ("qq_tid" to it.id))
        }
    }

    fun peekCachedPlaylistSongs(source: MusicSource, playlistId: String): Pair<PlatformPlaylist, List<Song>>? {
        val key = "${source.name}:$playlistId"
        val cached = playlistSongsCache.get(key) ?: return null
        if (source == MusicSource.PLUGIN) {
            val owner = cachedPlaylist(source, playlistId)?.platformData?.get("pluginId")?.let(::pluginAccountOwner)
                ?: pluginPlaylistOwners[playlistId]
            return cached.takeIf { owner != null && it.accountId == owner }?.value
        }
        return cached.value
    }

    fun cachedPlaylists(source: MusicSource): List<PlatformPlaylist> = playlistCache.value[source].orEmpty().filter { playlist ->
        source != MusicSource.PLUGIN || playlist.platformData["pluginId"]?.let { pluginId ->
            pluginPlaylistOwners[playlist.id] == pluginAccountOwner(pluginId)
        } == true
    }

    suspend fun loadCollectionPage(source: MusicSource, artists: Boolean, offset: Int,
        expectedOwner: String? = null): com.songguomusic.app.data.model.AccountCollectionPage {
        if (source == MusicSource.BODIAN) {
            return withContext(Dispatchers.IO) {
                val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
                val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
                val size = 100
                val start = offset.coerceAtLeast(0)
                if (artists) {
                    val pn = (start / size) + 1
                    val data = bodianApi.get(
                        path = "service/collect/$BODIAN_SOURCE_ARTIST/list",
                        params = mapOf(
                            "userId" to auth.uid,
                            "fromUid" to auth.uid,
                            "pn" to pn.toString(),
                            "rn" to size.toString(),
                        ),
                        auth = auth,
                    )
                    val total = data.bodianInt("total")
                    var items = data.bodianArray("artists", "artistList", "resultList", "list").mapNotNull(::parseBodianArtist)
                    val next = if (items.isNotEmpty() && ((total != null && start + items.size < total) || (total == null && items.size >= size))) {
                        start + size
                    } else null
                    if (items.isEmpty() && start == 0) {
                        // Fallback in case the account stores collected artists inside the mixed collect/4 list.
                        val fallback = runCatching {
                            bodianApi.get(
                                path = "service/collect/$BODIAN_SOURCE_OTHERS/list",
                                params = mapOf("userId" to auth.uid, "fromUid" to auth.uid, "pn" to "1", "rn" to size.toString()),
                                auth = auth,
                            ).bodianArray("playLists", "list")
                                .filter { it.bodianInt("sourceType", "source") == BODIAN_SOURCE_ARTIST }
                                .mapNotNull(::parseBodianArtist)
                        }.getOrDefault(emptyList())
                        if (fallback.isNotEmpty()) items = fallback
                    }
                    com.songguomusic.app.data.model.AccountCollectionPage(artists = items, nextOffset = next)
                } else {
                    if (start > 0) {
                        return@withContext com.songguomusic.app.data.model.AccountCollectionPage(albums = emptyList(), nextOffset = null)
                    }
                    // Bodian stores collected albums (sourceType == 6) inside service/collect/4/list alongside playlists (sourceType == 4).
                    // Walk raw unfiltered pages so a page full of playlists never truncates collected albums on later pages.
                    val collected = linkedMapOf<String, CatalogAlbum>()
                    for (pn in 1..10) {
                        val data = bodianApi.get(
                            path = "service/collect/$BODIAN_SOURCE_OTHERS/list",
                            params = mapOf(
                                "userId" to auth.uid,
                                "fromUid" to auth.uid,
                                "pn" to pn.toString(),
                                "rn" to size.toString(),
                            ),
                            auth = auth,
                        )
                        val rows = data.bodianArray("playLists", "albumList", "albums", "resultList", "list")
                        extractBodianCollectedAlbums(rows).forEach { album ->
                            collected.putIfAbsent(album.id, album)
                        }
                        val rawTotal = data.bodianInt("total")
                        val pageEnd = pn * size
                        val hasMore = rows.isNotEmpty() && (if (rawTotal != null && rawTotal >= 0) pageEnd < rawTotal else rows.size >= size)
                        if (!hasMore) break
                    }
                    com.songguomusic.app.data.model.AccountCollectionPage(albums = collected.values.toList(), nextOffset = null)
                }
            }
        }
        if (source == MusicSource.QISHUI) {
            return withContext(Dispatchers.IO) {
                val captured = captureQishuiLogin() ?: error("请先登录汽水音乐")
                val login = identifyQishuiLogin(captured)
                check(expectedOwner == null || (expectedOwner.isNotBlank() && login.session.userId == expectedOwner)) {
                    "音乐账号已变化，请重新读取"
                }
                if (offset > 0) {
                    return@withContext com.songguomusic.app.data.model.AccountCollectionPage()
                }
                if (artists) {
                    val collectedArtists = linkedMapOf<String, CatalogArtist>()
                    readQishuiPages(
                        listOf("artists"),
                        load = { cursor ->
                            qishuiLibraryPage(
                                login,
                                "/luna/me/collection/artist",
                                mapOf(
                                    "aid" to "386088",
                                    "app_name" to "luna_pc",
                                    "version_name" to "3.7.0",
                                    "version_code" to "30070000",
                                    "cursor" to cursor,
                                    "count" to "50",
                                ),
                            )
                        },
                        pcList = true,
                        allowEmptyCollection = true,
                    ) { raw ->
                        val artistObj = raw as? JsonObject ?: error("汽水收藏歌手目录包含未识别条目")
                        val artist = qishuiCollectedArtistFromJson(artistObj) ?: error("汽水收藏歌手目录包含未识别条目")
                        collectedArtists.putIfAbsent(artist.id, artist)
                    }
                    requireQishuiLogin(login)
                    return@withContext com.songguomusic.app.data.model.AccountCollectionPage(
                        artists = collectedArtists.values.toList(),
                        nextOffset = null,
                    )
                }
                val collection = readQishuiLibraryCollection(login.session.userId, entitiesOnly = true) { cursor ->
                    qishuiMixedCollectionPage(login, cursor, listOf("album", "playlist"))
                }
                check(collection.warning == null) { collection.warning ?: "汽水收藏专辑尚未确认" }
                val albumRows = collection.rows.filter { it.qishuiLibraryKind == QishuiLibraryKind.ALBUM && it.qishuiInCollection }
                val albums = albumRows.map { row ->
                    qishuiCollectedAlbumFromRow(row) ?: error("汽水收藏专辑目录包含未识别条目")
                }
                requireQishuiLogin(login)
                com.songguomusic.app.data.model.AccountCollectionPage(albums = albums, nextOffset = null)
            }
        }
        val before = session(source).first()?.takeIf { it.loggedIn } ?: error("请先登录${source.displayName}")
        check(expectedOwner == null || (expectedOwner.isNotBlank() && before.userId == expectedOwner)) {
            "音乐账号已变化，请重新读取"
        }
        val cookie = requireCookie(source, expectedOwner ?: before.userId)
        val result = when {
            source == MusicSource.QQ -> {
                val values = cookieMap(cookie)
                val euin = listOf("encryptUin", "euin", "wxuin").firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
                    ?: run {
                        val url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg?cid=205360838&userid=${qqUin(cookie)}&reqfrom=1&format=json"
                        val profile = getReadJson(url, cookie, "https://y.qq.com/")
                        findText(profile, setOf("encrypt_uin", "encryptUin", "EncryptedUin", "encryptuin"))
                    } ?: error("QQ 账号缺少收藏目录标识，请重新登录")
                val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
                    .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }.orEmpty()
                val payload = buildJsonObject {
                    put("comm", buildJsonObject { put("ct", 24); put("cv", 0); put("uin", qqUin(cookie)); put("authst", authKey) })
                    put("req", buildJsonObject {
                        put("module", if (artists) "music.concern.RelationList" else "music.musicasset.AlbumFavRead")
                        put("method", if (artists) "GetFollowSingerList" else "CgiGetAlbumFavInfo")
                        put("param", buildJsonObject {
                            put(if (artists) "HostUin" else "euin", euin)
                            put(if (artists) "From" else "offset", offset)
                            put(if (artists) "Size" else "size", 100)
                        })
                    })
                }
                val raw = executeReadJson(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                    .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
                    .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build())
                var page = parseQqCollection(raw, artists, offset)
                if (expectedOwner != null) {
                    val label = if (artists) "歌手" else "专辑"
                    check(raw.firstLong("code") == 0L) { "QQ 音乐${label}目录读取未确认" }
                    val data = raw.obj("req")?.obj("data") ?: error("QQ 音乐${label}目录响应不完整")
                    val rows = data.array(if (artists) "List" else "v_list") ?: error("QQ 音乐${label}目录响应不完整")
                    check(rows.all { row ->
                        val id = if (artists) (row as? JsonObject)?.firstText("MID")
                        else (row as? JsonObject)?.firstText("mid", "albumMid")
                        id?.let { validCatalogId(MusicSource.QQ, it) } == true
                    }) {
                        "QQ 音乐${label}目录包含未识别条目，暂时无法确认收藏状态"
                    }
                    val flags = listOf("HasMore", "hasmore").filter(data::containsKey)
                    check(flags.all { (data[it] as? JsonPrimitive)?.contentOrNull in setOf("true", "false", "1", "0") }) {
                        "QQ 音乐${label}目录分页无法确认"
                    }
                    check(flags.map { (data[it] as? JsonPrimitive)?.contentOrNull in setOf("true", "1") }.distinct().size <= 1) {
                        "QQ 音乐${label}目录分页标记不一致"
                    }
                    val more = data.firstText("HasMore", "hasmore")
                    check(rows.isNotEmpty() || more !in setOf("true", "1")) { "QQ 音乐${label}目录分页不完整" }
                    if (more == null) {
                        val total = data.firstLong("total", "Total")?.takeIf { it >= 0L }
                            ?: error("QQ 音乐未返回完整${label}分页依据，暂时无法确认收藏状态")
                        val end = offset.toLong() + rows.size
                        check(rows.isNotEmpty() || end >= total) { "QQ 音乐${label}目录分页不完整" }
                        check(end <= Int.MAX_VALUE) { "QQ 音乐${label}目录分页超出支持范围" }
                        page = page.copy(nextOffset = end.toInt().takeIf { end < total })
                    }
                }
                page
            }
            source == MusicSource.KUGOU && !artists -> {
                if (offset > 0) {
                    com.songguomusic.app.data.model.AccountCollectionPage(albums = emptyList(), nextOffset = null)
                } else {
                    val allRows = loadAllKugouCatalogPages { page ->
                        val raw = loadKugouCatalogRoot(cookie, page, readOnly = true)
                        if (expectedOwner != null) requireKugouAlbumCatalogShape(raw)
                        raw
                    }
                    // Present collected albums newest-first, matching playlists and the official client.
                    com.songguomusic.app.data.model.AccountCollectionPage(
                        albums = kugouDisplayOrder(parseKugouCollectedAlbumsFromRows(allRows)),
                        nextOffset = null,
                    )
                }
            }
            source == MusicSource.KUGOU && artists -> {
                val auth = kugouAuth(cookie)
                val plain = buildJsonObject { put("clienttime", System.currentTimeMillis() / 1000); put("token", auth.token) }.toString().toByteArray()
                check(plain.size <= 128) { "酷狗登录信息格式暂不支持" }
                // Use the edition's matching RSA public key so both Concept and Standard accounts work.
                val encrypted = Cipher.getInstance("RSA/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, auth.edition.devicePublicKey()) }
                    .doFinal(plain.copyOf(128)).joinToString("") { "%02X".format(it.toInt() and 255) }
                val body = buildJsonObject {
                    put("merge", 2); put("need_iden_type", 1); put("ext_params", "k_pic,jumptype,singerid,score")
                    put("userid", auth.userId); put("type", 0); put("id_type", 0); put("p", encrypted)
                }
                parseKugouFollowedArtists(kugouAndroidPost("https://gateway.kugou.com/v4/follow_list",
                    "relationuser.kugou.com", body, cookie, extraParams = mapOf("plat" to "1"), failureMessage = "酷狗关注歌手读取失败", readOnly = true))
            }
            else -> error("${source.displayName}暂未接入${if (artists) "关注歌手" else "收藏专辑"}同步")
        }
        currentCoroutineContext().ensureActive()
        check(session(source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "账号已变化，请刷新" }
        return result
    }

    /** Only a complete, structurally recognised cloud list can prove absence of an album. */
    private fun requireKugouAlbumCatalogShape(root: JsonObject) {
        val data = root.obj("data") ?: root
        val info = data.obj("info") ?: data
        val containers = listOf(info, data).distinct()
        check(containers.any { value -> listOf("info", "collect", "love", "self", "list")
            .any { value[it] is JsonArray } }) { "酷狗专辑目录响应不完整，暂时无法确认收藏状态" }
        check(containers.flatMap { value -> listOf("info", "collect", "love", "self", "list")
            .mapNotNull { value[it] as? JsonArray } }.all { array -> array.all { it is JsonObject } }) {
            "酷狗专辑目录存在无法识别的条目，暂时无法确认收藏状态"
        }
        // Validate full row extraction without rejecting accounts that also collect charts,
        // podcasts, radios, or special lists (source >= 3) or legacy delisted album entries.
        extractKugouPlaylistRows(root)
    }

    /** Direct single-album collection check for providers that expose one (Bodian). */
    internal suspend fun isAlbumCollectedDirectly(album: CatalogAlbum, expectedOwner: String): Boolean? = when (album.source) {
        MusicSource.BODIAN -> withContext(Dispatchers.IO) {
            require(album.id.isPositiveDigits() && expectedOwner.isNotBlank()) { "波点专辑标识无效" }
            val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
            val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
            bodianCollectState(BODIAN_SOURCE_ALBUM, album.id, auth)
        }
        else -> null
    }

    /** Desired album state only. The facade supplies a verified native identity and real owner. */
    internal suspend fun setAlbumCollected(album: CatalogAlbum, desired: Boolean, expectedOwner: String) {
        require(album.source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN) && expectedOwner.isNotBlank()) {
            "该音源暂不支持专辑收藏"
        }
        if (album.source == MusicSource.BODIAN) {
            withContext(Dispatchers.IO) {
                require(album.id.isPositiveDigits()) { "波点专辑标识无效" }
                val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
                val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
                bodianCollectWrite(BODIAN_SOURCE_ALBUM, album.id, desired, auth)
            }
            return
        }
        if (album.source == MusicSource.QISHUI) {
            withContext(Dispatchers.IO) {
                require(isQishuiCatalogId(album.id)) { "汽水专辑标识无效" }
                val captured = captureQishuiLogin() ?: error("请先登录汽水音乐")
                val login = identifyQishuiLogin(captured)
                check(login.session.userId == expectedOwner) { "音乐账号已变化，请重新读取收藏状态" }
                val path = if (desired) "/luna/pc/me/collection/album" else "/luna/pc/me/collection/album/delete"
                val body = buildJsonObject {
                    put("album_ids", buildJsonArray { add(JsonPrimitive(album.id)) })
                }.toString()
                val raw = qishuiPost(login, path, body)
                requireQishuiPcWriteSuccess(raw, "汽水音乐未确认专辑收藏结果，请先重新读取状态")
                requireQishuiLogin(login)
                invalidateQishuiCollectionAfterWrite(login)
            }
            return
        }
        val before = session(album.source).first()?.takeIf { it.loggedIn && it.userId == expectedOwner }
            ?: error("音乐账号已变化，请重新读取收藏状态")
        val cookie = requireCookie(album.source, expectedOwner)
        if (album.source == MusicSource.QQ) {
            val numericId = (album.secondaryId ?: album.id.takeIf { it.all(Char::isDigit) })
                ?.toLongOrNull()?.takeIf { it > 0L } ?: error("这张 QQ 专辑缺少真实平台数字标识")
            check(qqUin(cookie) == expectedOwner) { "QQ 音乐账号已变化，请重新读取" }
            val values = cookieMap(cookie)
            val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
                .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
                ?: error("QQ 音乐登录已失效，请重新登录")
            val payload = buildJsonObject {
                put("comm", buildJsonObject { put("ct", 24); put("cv", 0); put("uin", qqUin(cookie)); put("authst", authKey) })
                put("req", buildJsonObject {
                    put("module", "music.musicasset.AlbumFavWrite")
                    put("method", if (desired) "FavAlbum" else "CancelFavAlbum")
                    put("param", buildJsonObject { put("v_albumId", buildJsonArray { add(JsonPrimitive(numericId)) }) })
                })
            }
            check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
            val raw = executeAlbumCollectionWrite(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
                .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build())
            val response = raw.obj("req")
            val data = response?.obj("data")
            check(raw.firstLong("code") == 0L && response?.firstLong("code") == 0L && data != null &&
                data.firstLong("result") == 0L && (!data.containsKey("code") || data.firstLong("code") == 0L) &&
                (data["v_failedAlbumId"] as? JsonArray)?.isEmpty() == true) {
                "QQ 音乐未明确确认专辑收藏操作，请先重新读取状态"
            }
        } else {
            require(validCatalogId(MusicSource.KUGOU, album.id)) { "酷狗专辑标识无效" }
            val auth = kugouAuth(cookie)
            check(auth.userId == expectedOwner) { "酷狗音乐账号已变化" }
            if (desired) {
                val metadata = kugouAndroidPost("https://gateway.kugou.com/kmr/v2/albums", "openapi.kugou.com",
                    buildJsonObject {
                        put("data", buildJsonArray { add(buildJsonObject { put("album_id", album.id) }) })
                        put("is_buy", 0)
                        put("fields", "album_id,album_name,authors,author_name")
                    }, cookie, extraHeaders = mapOf("kg-tid" to "255"), failureMessage = "酷狗专辑资料读取失败")
                val rawData = metadata["data"]
                val candidates = (rawData as? JsonArray)?.mapNotNull { it as? JsonObject }
                    ?: (rawData as? JsonObject)?.let { data ->
                        (data.array("albums") ?: data.array("list") ?: data.array("info"))
                            ?.mapNotNull { it as? JsonObject } ?: listOfNotNull(data.obj("album") ?: data)
                    }.orEmpty()
                val target = candidates.singleOrNull { it.firstText("album_id", "AlbumID", "albumId") == album.id }
                    ?: error("酷狗未返回匹配的专辑资料，未提交收藏")
                val firstAuthor = target.array("authors")?.firstOrNull()?.let { it as? JsonObject }
                    ?.let { it.obj("base") ?: it }
                val creator = (target.firstText("list_create_userid", "create_userid", "author_id", "authorId", "userid")
                    ?: firstAuthor?.firstText("author_id", "authorId", "id"))
                    ?.toLongOrNull()?.takeIf { it > 0L } ?: error("酷狗专辑缺少平台收藏所需的作者标识，未提交收藏")
                val name = target.firstText("name", "album_name", "AlbumName")?.takeIf(String::isNotBlank)
                    ?: error("酷狗专辑资料不完整，未提交收藏")
                requireCookie(MusicSource.KUGOU, expectedOwner)
                check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
                val response = kugouAndroidPost("https://gateway.kugou.com/cloudlist.service/v5/add_list", null,
                    buildJsonObject {
                        put("userid", auth.userId); put("token", auth.token); put("total_ver", 0)
                        put("name", name); put("type", 1); put("source", 2); put("is_pri", 0)
                        put("list_create_userid", creator.toString()); put("list_create_listid", album.id)
                        put("list_create_gid", ""); put("from_shupinmv", 0)
                    }, cookie, failureMessage = "酷狗专辑收藏未确认", requestClient = albumCollectionWriteClient)
                requireKugouAlbumMutationAck(response)
                check(findLong(response, setOf("listid", "list_id", "listId"))
                    ?.let { it > 0L } == true) { "酷狗未返回明确的专辑收藏确认，请先重新读取状态" }
            } else {
                val allRows = loadAllKugouCatalogPages { page ->
                    check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
                    val root = loadKugouCatalogRoot(cookie, page)
                    requireKugouAlbumCatalogShape(root)
                    root
                }
                val found = allRows.filter { isKugouAlbumCollection(it.item) && kugouCollectedAlbumId(it.item) == album.id }
                check(found.size <= 1) { "酷狗目录返回重复专辑，请先重新读取状态" }
                val matched = found.singleOrNull()?.item
                // An authoritative complete absence is already the requested false state.
                if (matched != null) {
                    val listId = matched.firstLong("listid", "list_id")?.takeIf { it > 0L }
                        ?: error("酷狗专辑收藏缺少云端目录标识，未提交取消")
                    requireCookie(MusicSource.KUGOU, expectedOwner)
                    check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
                    deleteKugouCloudList(listId, cookie, albumCollection = true)
                }
            }
        }
        check(session(album.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) {
            "音乐账号已变化，请重新读取收藏状态"
        }
    }

    /** Direct single-artist follow check for providers that expose one (QQ & Qishui user-artists). */
    internal suspend fun isArtistCollectedDirectly(artist: CatalogArtist, expectedOwner: String): Boolean? = when (artist.source) {
        MusicSource.QQ -> {
            require(validCatalogId(MusicSource.QQ, artist.id) && expectedOwner.isNotBlank()) { "缺少有效的 QQ 歌手标识" }
            val before = session(MusicSource.QQ).first()?.takeIf { it.loggedIn && it.userId == expectedOwner }
                ?: error("音乐账号已变化，请重新读取收藏状态")
            val cookie = requireCookie(MusicSource.QQ, expectedOwner)
            check(qqUin(cookie) == expectedOwner) { "QQ 音乐账号已变化，请重新读取" }
            val values = cookieMap(cookie)
            val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
                .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
                ?: error("QQ 音乐登录已失效，请重新登录")
            val payload = buildJsonObject {
                put("comm", buildJsonObject { put("ct", 24); put("cv", 0); put("uin", qqUin(cookie)); put("authst", authKey) })
                put("req", buildJsonObject {
                    put("module", "Concern.ConcernSystemServer")
                    put("method", "cgi_qry_concern_status")
                    put("param", buildJsonObject {
                        put("vec_userinfo", buildJsonArray {
                            add(buildJsonObject {
                                put("usertype", 1)
                                put("userid", artist.id)
                            })
                        })
                        put("opertype", 5)
                        put("encrypt_singerid", 1)
                    })
                })
            }
            val raw = executeReadJson(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
                .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build())
            check(session(MusicSource.QQ).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化，请重新读取" }
            val response = raw.obj("req") ?: error("QQ 音乐关注状态响应不完整")
            check(raw.firstLong("code") == 0L && response.firstLong("code") == 0L) { "QQ 音乐关注状态读取未确认" }
            val data = response.obj("data") ?: error("QQ 音乐关注状态响应不完整")
            val statuses = data.obj("map_singer_status") ?: error("QQ 音乐关注状态响应不完整")
            (statuses[artist.id] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.let { it != 0L } ?: false
        }
        MusicSource.QISHUI -> withContext(Dispatchers.IO) {
            require(isQishuiCatalogId(artist.id) && expectedOwner.isNotBlank()) { "汽水歌手标识无效" }
            val captured = captureQishuiLogin() ?: error("请先登录汽水音乐")
            val login = identifyQishuiLogin(captured)
            check(login.session.userId == expectedOwner) { "音乐账号已变化，请重新读取收藏状态" }
            val detail = qishuiLibraryPage(
                login,
                "/luna/pc/artists/${artist.id}",
                mapOf(
                    "aid" to "386088",
                    "app_name" to "luna_pc",
                    "version_name" to "3.7.0",
                    "version_code" to "30070000",
                    "locate_item_id" to "",
                ),
            )
            when (val target = parseQishuiArtistFollowTarget(detail, artist.id)) {
                is QishuiArtistFollowTarget.User -> {
                    val userResult = qishuiLibraryPage(
                        login,
                        "/luna/user/info",
                        mapOf(
                            "aid" to "386088",
                            "app_name" to "luna_pc",
                            "version_name" to "3.7.0",
                            "version_code" to "30070000",
                            "user_id" to target.userId,
                            "sec_uid" to "",
                        ),
                    )
                    requireQishuiLogin(login)
                    parseQishuiUserFollowStatus(userResult, target.userId)
                }
                is QishuiArtistFollowTarget.Artist -> null
            }
        }
        MusicSource.BODIAN -> withContext(Dispatchers.IO) {
            require(artist.id.isPositiveDigits() && expectedOwner.isNotBlank()) { "波点歌手标识无效" }
            val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
            val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
            bodianCollectState(BODIAN_SOURCE_ARTIST, artist.id, auth)
        }
        else -> null
    }

    /** Desired artist follow state only. The facade supplies a verified native identity and real owner. */
    internal suspend fun setArtistCollected(artist: CatalogArtist, desired: Boolean, expectedOwner: String) {
        require(artist.source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN) && expectedOwner.isNotBlank()) {
            "该音源暂不支持关注歌手"
        }
        if (artist.source == MusicSource.BODIAN) {
            withContext(Dispatchers.IO) {
                require(artist.id.isPositiveDigits()) { "波点歌手标识无效" }
                val cookie = requireCookie(MusicSource.BODIAN, expectedOwner)
                val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
                bodianCollectWrite(BODIAN_SOURCE_ARTIST, artist.id, desired, auth)
            }
            return
        }
        if (artist.source == MusicSource.QISHUI) {
            withContext(Dispatchers.IO) {
                require(isQishuiCatalogId(artist.id)) { "汽水歌手标识无效" }
                val captured = captureQishuiLogin() ?: error("请先登录汽水音乐")
                val login = identifyQishuiLogin(captured)
                check(login.session.userId == expectedOwner) { "音乐账号已变化，请重新读取收藏状态" }
                val detail = qishuiLibraryPage(
                    login,
                    "/luna/pc/artists/${artist.id}",
                    mapOf(
                        "aid" to "386088",
                        "app_name" to "luna_pc",
                        "version_name" to "3.7.0",
                        "version_code" to "30070000",
                        "locate_item_id" to "",
                    ),
                )
                val target = parseQishuiArtistFollowTarget(detail, artist.id)
                val (path, body) = when (target) {
                    is QishuiArtistFollowTarget.User -> {
                        val endpoint = if (desired) "/luna/pc/me/follow" else "/luna/pc/me/unfollow"
                        endpoint to buildJsonObject { put("user_id", target.userId) }.toString()
                    }
                    is QishuiArtistFollowTarget.Artist -> {
                        val endpoint = if (desired) "/luna/pc/me/collection/artist" else "/luna/pc/me/collection/artist/delete"
                        endpoint to buildJsonObject {
                            put("artist_ids", buildJsonArray { add(JsonPrimitive(target.artistId)) })
                        }.toString()
                    }
                }
                val raw = qishuiPost(login, path, body)
                requireQishuiArtistFollowAck(raw, target, desired)
                requireQishuiLogin(login)
                invalidateQishuiCollectionAfterWrite(login)
            }
            return
        }
        val before = session(artist.source).first()?.takeIf { it.loggedIn && it.userId == expectedOwner }
            ?: error("音乐账号已变化，请重新读取收藏状态")
        val cookie = requireCookie(artist.source, expectedOwner)
        if (artist.source == MusicSource.QQ) {
            require(validCatalogId(MusicSource.QQ, artist.id)) { "QQ 歌手标识无效" }
            check(qqUin(cookie) == expectedOwner) { "QQ 音乐账号已变化，请重新读取" }
            val values = cookieMap(cookie)
            val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
                .firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }
                ?: error("QQ 音乐登录已失效，请重新登录")
            val payload = buildJsonObject {
                put("comm", buildJsonObject { put("ct", 24); put("cv", 0); put("uin", qqUin(cookie)); put("authst", authKey) })
                put("req", buildJsonObject {
                    put("module", "Concern.ConcernSystemServer")
                    put("method", "cgi_concern_user_v2")
                    put("param", buildJsonObject {
                        put("opertype", if (desired) 0 else 1)
                        put("source", 0)
                        put("userinfo", buildJsonObject {
                            put("usertype", 1)
                            put("userid", artist.id)
                        })
                        put("encrypt_singerid", 1)
                    })
                })
            }
            check(session(artist.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
            val raw = executeAlbumCollectionWrite(Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
                .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build())
            val response = raw.obj("req")
            val data = response?.obj("data")
            check(raw.firstLong("code") == 0L && response?.firstLong("code") == 0L &&
                (data == null || !data.containsKey("code") || data.firstLong("code") == 0L)) {
                "QQ 音乐未明确确认歌手关注操作，请先重新读取状态"
            }
        } else {
            val singerId = artist.id.toLongOrNull()?.takeIf { it > 0L && validCatalogId(MusicSource.KUGOU, artist.id) }
                ?: error("酷狗歌手标识无效")
            val auth = kugouAuth(cookie)
            check(auth.userId == expectedOwner) { "酷狗音乐账号已变化" }
            val userIdLong = auth.userId.toLongOrNull()?.takeIf { it > 0L } ?: error("酷狗账号标识无效")
            val nowSec = System.currentTimeMillis() / 1000L
            val tempKey = buildString(16) {
                val alphabet = "0123456789abcdef"
                repeat(16) { append(alphabet[KUGOU_DELETE_RANDOM.nextInt(alphabet.length)]) }
            }
            val aesKeyStr = md5(tempKey)
            val ivStr = aesKeyStr.takeLast(16)
            val encryptedPlain = buildJsonObject {
                put("singerid", singerId)
                put("token", auth.token)
            }.toString().toByteArray(Charsets.UTF_8)
            val aesCipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                init(
                    Cipher.ENCRYPT_MODE,
                    javax.crypto.spec.SecretKeySpec(aesKeyStr.toByteArray(Charsets.UTF_8), "AES"),
                    javax.crypto.spec.IvParameterSpec(ivStr.toByteArray(Charsets.UTF_8)),
                )
            }
            val paramsHex = aesCipher.doFinal(encryptedPlain).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val rsaPlain = buildJsonObject {
                put("clienttime", nowSec)
                put("key", tempKey)
            }.toString().toByteArray(Charsets.UTF_8)
            val pHex = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
                init(Cipher.ENCRYPT_MODE, auth.edition.devicePublicKey())
            }.doFinal(rsaPlain).joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val body = buildJsonObject {
                put("plat", 0)
                put("userid", userIdLong)
                put("singerid", singerId)
                put("source", 7)
                put("p", pHex)
                put("params", paramsHex)
            }
            val url = if (desired) "https://gateway.kugou.com/followservice/v3/follow_singer"
            else "https://gateway.kugou.com/followservice/v3/unfollow_singer"
            val extraParams = if (desired) mapOf("clienttime" to nowSec.toString()) else emptyMap()
            requireCookie(MusicSource.KUGOU, expectedOwner)
            check(session(artist.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) { "音乐账号已变化" }
            val response = kugouAndroidPost(
                endpoint = url,
                router = null,
                body = body,
                cookie = cookie,
                extraParams = extraParams,
                failureMessage = "酷狗歌手关注操作未确认",
                requestClient = albumCollectionWriteClient,
            )
            requireKugouAlbumMutationAck(response)
        }
        check(session(artist.source).first()?.takeIf { it.loggedIn }?.userId == before.userId) {
            "音乐账号已变化，请重新读取收藏状态"
        }
    }

    private suspend fun executeAlbumCollectionWrite(request: Request): JsonObject = withContext(Dispatchers.IO) {
        val body = request.body ?: error("专辑收藏请求不完整")
        val once = request.newBuilder().post(albumCollectionOneShotBody(body)).build()
        albumCollectionWriteClient.newCall(once).execute().use { response ->
            check(response.isSuccessful) { "平台未确认专辑收藏操作，请先重新读取状态" }
            val text = response.body?.string() ?: error("平台未返回专辑收藏确认")
            (runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject)
                ?: error("平台未返回明确的专辑收藏确认")
        }
    }

    private fun albumCollectionOneShotBody(body: okhttp3.RequestBody) = object : okhttp3.RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: okio.BufferedSink) = body.writeTo(sink)
    }

    private fun requireKugouAlbumMutationAck(root: JsonObject) {
        val containers = listOfNotNull(root, root.obj("data"))
        val statuses = containers.filter { it.containsKey("status") }.map { value -> value.firstLong("status") ?: Long.MIN_VALUE }
        val errors = containers.flatMap { value -> listOf("error_code", "errcode", "errorCode")
            .filter { value[it] != null }.map { key -> value.firstLong(key) ?: Long.MIN_VALUE } }
        check(statuses.isNotEmpty() && statuses.all { it == 1L || it == 200L } && errors.all { it == 0L }) {
            "酷狗未明确确认专辑收藏操作，请先重新读取状态"
        }
    }

    suspend fun loadPlaylists(
        source: MusicSource,
        forceRefresh: Boolean = false,
        pluginId: String? = null,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): List<PlatformPlaylist> = withContext(Dispatchers.IO) {
        if (source == MusicSource.PLUGIN) {
            musicPlugins.initialize()
            val selectedId = pluginId ?: pluginApp.activeSource.value?.id ?: error("请先选择插件音源")
            val pluginSource = pluginApp.source(selectedId)
            val owner = pluginAccountOwner(selectedId) ?: error("请先启用该音源")
            val snapshot = pluginApp.playlistDirectorySnapshot(pluginSource, forceRefresh)
            val loaded = snapshot.value
            currentCoroutineContext().ensureActive()
            check(pluginAccountOwner(selectedId) == owner) { "插件账号已切换，请刷新后重试" }
            return@withContext synchronized(metadataGuard) {
                if (pluginAccountOwner(selectedId) != owner) throw CancellationException("Plugin account changed")
                val newer = pluginCatalogStamps[selectedId]?.takeIf { it.first == owner && it.second > snapshot.updatedAtMs }
                if (newer != null) playlistCache.value[source].orEmpty().filter { it.platformData["pluginId"] == selectedId }
                else {
                    pluginCatalogStamps.remove(selectedId)
                    pluginCatalogStamps[selectedId] = owner to snapshot.updatedAtMs
                    while (pluginCatalogStamps.size > 24) pluginCatalogStamps.remove(pluginCatalogStamps.keys.first())
                    loaded.forEach { pluginPlaylistOwners[it.id] = owner }
                    playlistCache.update { all -> all + (source to (all[source].orEmpty()
                        .filterNot { it.platformData["pluginId"] == selectedId } + loaded)) }
                    loaded
                }
            }
        }
        val loadRevision = playlistLoadRevisions.computeIfAbsent(source) { AtomicLong() }
        val requestedRevision = loadRevision.get()
        val qishui = if (source == MusicSource.QISHUI) identifiedQishuiLibraryLogin() else null
        val owner = metadataOwner(source)
        if (qishui != null && (owner.credentialHash != qishui.session.credentialGeneration || owner.accountId != qishui.session.userId)) {
            throw CancellationException("汽水账号已切换")
        }
        restoreCachedPlaylists(source)
        requireMetadataOwner(owner)
        val retained = retainedCatalog(owner)
        if (!forceRefresh && retained != null) {
            val state = catalogRefresh.value[source]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishCatalogRefresh(owner, state.copy(updatedAtMs = retained.updatedAtMs, isCached = true))
            val bodianLegacyZeroCounts = source == MusicSource.BODIAN && retained.value.any { it.trackCount == 0 }
            if (!retained.isFresh() || bodianLegacyZeroCounts) refreshPlaylistsInBackground(source)
            return@withContext retained.value
        }
        try {
            catalogReads.read(owner) {
                playlistLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
                    requireMetadataOwner(owner)
                    val previous = retainedCatalog(owner)
                    if (previous != null && (!forceRefresh && previous.isFresh() ||
                            forceRefresh && loadRevision.get() != requestedRevision)) return@withLock previous.value
                    publishCatalogRefresh(owner, MetadataRefreshState(isRefreshing = true,
                        updatedAtMs = previous?.updatedAtMs, isCached = previous != null))
                    try {
                        val qishuiDirectory = qishui?.let { qishuiPlaylistReader(it).directory() }
                        val qqDirectory = if (source == MusicSource.QQ) loadQqPlaylists(owner, previous?.value.orEmpty()) else null
                        val directoryWarning = qqDirectory?.warning ?: qishuiDirectory?.warning
                        val loaded = when (source) {
                            MusicSource.SPOTIFY -> spotify.loadPlaylists().map {
                                PlatformPlaylist(source, it.id, it.name, it.trackCount, it.artworkUrl, it.writable)
                            }
                            MusicSource.QQ -> checkNotNull(qqDirectory).rows
                            MusicSource.KUGOU -> loadKugouPlaylists()
                            MusicSource.QISHUI -> checkNotNull(qishuiDirectory).retainingDirectoryRows(previous?.value.orEmpty())
                            MusicSource.BODIAN -> loadBodianPlaylists()
                            else -> emptyList()
                        }
                        check(loaded.all { it.source == source && it.id.isNotBlank() &&
                            (it.trackCount >= 0 || source == MusicSource.QISHUI && it.trackCount == -1) }) {
                            "平台歌单目录响应不完整"
                        }
                        requireMetadataOwner(owner)
                        val keepPreviousTimestamp = qqDirectory?.usedCachedRows == true ||
                            qishuiDirectory?.warning != null && qishuiDirectory.rows.isEmpty()
                        val updatedAt = if (previous != null && keepPreviousTimestamp) previous.updatedAtMs else System.currentTimeMillis()
                        synchronized(metadataGuard) {
                            if (metadataOwners[source] != owner) throw CancellationException("Account changed")
                            playlistCache.update { it + (source to loaded) }
                            playlistCacheLoadedAt.update { it + (source to updatedAt) }
                            loadRevision.incrementAndGet()
                            publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt,
                                isCached = qqDirectory?.usedCachedRows == true || qishuiDirectory?.usedPreviousRows(loaded) == true,
                                errorMessage = directoryWarning))
                            if (owner.accountId.isNotBlank()) restoredCatalogAccounts[source] = owner.accountId
                        }
                        if (directoryWarning == null) {
                            playlistCatalogDiskCache.writePlatform(source, owner.accountId, loaded, updatedAt,
                                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
                        }
                        requireMetadataOwner(owner)
                        loaded
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        requireMetadataOwner(owner)
                        val fallback = retainedCatalog(owner)
                        publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = fallback?.updatedAtMs,
                            isCached = fallback != null, errorMessage = error.message ?: "歌单刷新失败"))
                        throw error
                    }
                }
            }.also { requireMetadataOwner(owner) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireMetadataOwner(owner)
            if (allowStaleOnFailure && isTransientMetadataFailure(error)) {
                retainedCatalog(owner)?.let { return@withContext it.value }
            }
            throw error
        }
    }

    /** Creates a cloud playlist for providers whose account write protocol is verified. */
    suspend fun createPlaylist(
        source: MusicSource,
        name: String,
        expectedOwner: String? = null,
        onCreated: (PlatformPlaylist) -> Unit = {},
    ): List<PlatformPlaylist> = withContext(Dispatchers.IO) {
            val normalizedName = name.trim()
            require(normalizedName.isNotEmpty()) { "歌单名称不能为空" }
            if (source == MusicSource.PLUGIN) {
                musicPlugins.initialize()
                val selected = pluginApp.activeSource.value ?: error("请先选择插件音源")
                val owner = pluginAccountOwner(selected.id) ?: error("请先启用该音源")
                check(expectedOwner == null || expectedOwner == owner) { "插件账号已切换，请重新选择" }
                val created = pluginApp.createPlaylist(selected.id, normalizedName, expectedScope = selected.scope)
                check(pluginAccountOwner(selected.id) == owner) { "插件账号已切换，请刷新后重试" }
                pluginPlaylistOwners[created.id] = owner
                onCreated(created)
                val loaded = loadPlaylists(source, forceRefresh = true, pluginId = selected.id)
                if (loaded.any { it.id == created.id }) return@withContext loaded
                val merged = listOf(created) + loaded
                playlistCache.update { all -> all + (source to (all[source].orEmpty()
                    .filterNot { it.platformData["pluginId"] == selected.id } + merged)) }
                return@withContext merged
            }
            if (source == MusicSource.QQ) return@withContext createQqAccountPlaylist(normalizedName, expectedOwner, onCreated)
            if (source == MusicSource.QISHUI) return@withContext createQishuiAccountPlaylist(normalizedName, expectedOwner, onCreated)
            require(source == MusicSource.KUGOU || source == MusicSource.BODIAN) { "${source.displayName}暂不支持在应用内创建歌单" }
            val owner = metadataOwner(source)
            val accountId = owner.accountId
            check(accountId.isNotBlank() && (expectedOwner == null || expectedOwner == accountId)) {
                "音乐账号已变化，请重新选择"
            }
            // Compare fresh server ids so an existing same-named playlist cannot confirm a new request.
            val before = loadPlaylists(source, forceRefresh = true)
            val beforeIds = before.mapTo(mutableSetOf(), PlatformPlaylist::id)
            requireMetadataOwner(owner)
            val cookie = requireCookie(source, accountId)
            val created = when (source) {
                MusicSource.KUGOU -> kugouCreatePlaylist(normalizedName, cookie)
                MusicSource.BODIAN -> bodianCreatePlaylist(normalizedName, cookie)
                else -> null
            }
            requireMetadataOwner(owner)
            created?.let(onCreated)

            var refreshed = try {
                loadPlaylists(source, forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            requireMetadataOwner(owner)
            fun confirmedFromCatalog(): PlatformPlaylist? = refreshed?.filter { playlist ->
                playlist.owned && playlist.id !in beforeIds && playlist.name.trim() == normalizedName
            }?.singleOrNull()
            var confirmedCreated = created ?: confirmedFromCatalog()
            if (source == MusicSource.KUGOU && confirmedCreated == null) {
                // Some Kugou responses acknowledge the write without returning listid. Give its
                // eventually-consistent catalogue one brief second chance, then require proof of
                // the new row instead of showing a false success message.
                delay(650)
                refreshed = try {
                    loadPlaylists(source, forceRefresh = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    refreshed
                }
                requireMetadataOwner(owner)
                confirmedCreated = confirmedFromCatalog()
            }
            check(confirmedCreated != null) {
                "${source.displayName}已响应创建请求，但新歌单尚未同步，请稍后刷新确认"
            }
            val confirmed = checkNotNull(confirmedCreated)
            if (created == null) onCreated(confirmed)
            requireMetadataOwner(owner)

            playlistLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
                requireMetadataOwner(owner)
                val previous = retainedCatalog(owner)
                val base = if (refreshed != null) playlistCache.value[source].orEmpty() else previous?.value.orEmpty()
                val merged = if (base.any { it.id == confirmed.id }) {
                    base
                } else {
                    val favoriteIndex = base.indexOfFirst(PlatformPlaylist::favorite)
                    if (favoriteIndex >= 0) {
                        buildList(base.size + 1) {
                            addAll(base.subList(0, favoriteIndex + 1))
                            add(confirmed)
                            addAll(base.subList(favoriteIndex + 1, base.size))
                        }
                    } else {
                        listOf(confirmed) + base
                    }
                }
                val updatedAt = if (refreshed != null) playlistCacheLoadedAt.value[source] ?: System.currentTimeMillis()
                    else previous?.updatedAtMs ?: (System.currentTimeMillis() - PLAYLIST_CACHE_MS)
                synchronized(metadataGuard) {
                    if (metadataOwners[source] != owner) throw CancellationException("Account changed")
                    playlistCache.update { it + (source to merged) }
                    playlistCacheLoadedAt.update { it + (source to updatedAt) }
                    val state = catalogRefresh.value[source]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
                    publishCatalogRefresh(owner, state.copy(updatedAtMs = updatedAt, isCached = refreshed == null))
                }
                playlistCatalogDiskCache.writePlatform(source, accountId, merged, updatedAt,
                    commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
                requireMetadataOwner(owner)
                merged
            }
        }

    /** Deletes a verified cloud playlist without reusing song-level mutation notifications. */
    suspend fun deletePlaylist(
        source: MusicSource,
        playlistId: String,
        expectedOwner: String? = null,
    ): List<PlatformPlaylist> = withContext(Dispatchers.IO) {
        if (source == MusicSource.PLUGIN) {
            val target = playlistMetadata(source, playlistId, forceRefresh = true)
            val pluginId = target.platformData["pluginId"] ?: error("插件歌单来源无效")
            val owner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
            check(expectedOwner == null || expectedOwner == owner) { "插件账号已切换，请刷新后重试" }
            pluginApp.deletePlaylist(target)
            check(pluginAccountOwner(pluginId) == owner) { "插件账号已切换，请刷新后重试" }
            invalidatePlaylistSongs(source, playlistId)
            pluginPlaylistOwners.remove(playlistId)
            playlistCache.update { all -> all + (source to all[source].orEmpty().filterNot { it.id == playlistId }) }
            _playlistMutations.emit(PlatformPlaylistMutation(source, playlistId))
            return@withContext loadPlaylists(source, forceRefresh = true, pluginId = pluginId)
        }
        require(playlistId.isNotBlank()) { "歌单 ID 无效" }
        if (source == MusicSource.QQ) return@withContext deleteQqAccountPlaylist(playlistId, expectedOwner)
        if (source == MusicSource.QISHUI) return@withContext deleteQishuiAccountPlaylist(playlistId, expectedOwner)
        require(source == MusicSource.KUGOU || source == MusicSource.BODIAN) { "${source.displayName}暂不支持在应用内删除歌单" }
        val requestedOwner = expectedOwner ?: session(source).first()?.userId.orEmpty()
        check(requestedOwner.isNotBlank() && session(source).first()?.userId == requestedOwner) { "音乐账号已切换，请重试" }
        val owner = metadataOwner(source)
        check(owner.accountId == requestedOwner) { "音乐账号已切换，请重试" }

        // Re-read the provider catalogue before a destructive write. This prevents a stale detail
        // model (or Qishui's permissive legacy defaults) from bypassing ownership checks.
        loadPlaylists(source, forceRefresh = true)
        requireMetadataOwner(owner)
        val lock = playlistLoadLocks.computeIfAbsent(source) { Mutex() }
        lock.withLock {
            requireMetadataOwner(owner)
            val target = playlistCache.value[source].orEmpty().firstOrNull { it.id == playlistId }
                ?: error("未找到该${source.displayName}歌单，请刷新后重试")
            check(target.owned && target.writable) { "只能删除自己创建的${source.displayName}歌单" }
            check(!target.favorite) { "系统喜欢歌单不能删除" }
            check(session(source).first()?.userId == requestedOwner) { "音乐账号已切换，请重试" }
            val boundCookie = requireCookie(source, requestedOwner)

            when (source) {
                MusicSource.KUGOU -> kugouDeletePlaylist(target, boundCookie)
                MusicSource.BODIAN -> bodianDeletePlaylist(target, boundCookie)
                else -> error("${source.displayName}暂不支持在应用内删除歌单")
            }
            requireMetadataOwner(owner)

            // The provider has acknowledged the destructive write. Only now mutate memory/disk;
            // failures above leave every cache untouched.
            val updatedAt = System.currentTimeMillis()
            val remaining = synchronized(metadataGuard) {
                if (metadataOwners[source] != owner) throw CancellationException("Account changed")
                playlistCache.value[source].orEmpty().filterNot { it.id == playlistId }.also { value ->
                    playlistCache.update { it + (source to value) }
                    playlistCacheLoadedAt.update { it + (source to updatedAt) }
                    publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt))
                }
            }
            invalidatePlaylistSongs(source, playlistId)
            catalogReads.invalidate { it.source == source }
            playlistDiskCache.remove(source, requestedOwner, playlistId)
            playlistCatalogDiskCache.writePlatform(source, requestedOwner, remaining, updatedAt,
                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
            requireMetadataOwner(owner)
            remaining
        }
    }

    /** Edits an owned cloud playlist's title and description (supported by Bodian and Qishui). */
    suspend fun updatePlaylist(
        source: MusicSource,
        playlistId: String,
        name: String,
        description: String? = null,
        expectedOwner: String? = null,
    ): PlatformPlaylist = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "歌单名称不能为空" }
        if (source == MusicSource.QISHUI) {
            return@withContext updateQishuiAccountPlaylist(playlistId, cleanName, description, expectedOwner)
        }
        require(source == MusicSource.BODIAN) { "${source.displayName}暂不支持在应用内编辑歌单" }
        val owner = metadataOwner(source)
        val accountId = owner.accountId
        check(accountId.isNotBlank() && (expectedOwner == null || expectedOwner == accountId)) {
            "音乐账号已切换，请重试"
        }
        val cookie = requireCookie(source, accountId)
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val parsed = parseBodianPlaylistId(playlistId) ?: error("波点歌单编号无效")
        val currentInfo = bodianApi.get("service/playlist/info/${parsed.rawId}", mapOf("source" to BODIAN_SOURCE_OWN.toString()), auth)
        val descToWrite = description?.trim() ?: currentInfo.bodianText("description", "desc")
        val picToKeep = currentInfo.bodianText("pic")
        bodianApi.put(
            path = "service/playlist",
            body = buildJsonObject {
                put("id", parsed.rawId.toLong())
                put("name", cleanName)
                put("description", descToWrite)
                put("pic", picToKeep)
                put("categoryList", buildJsonArray {})
            },
            auth = auth,
        )
        requireMetadataOwner(owner)
        val updatedAt = System.currentTimeMillis()
        val updatedPlaylist = synchronized(metadataGuard) {
            if (metadataOwners[source] != owner) throw CancellationException("Account changed")
            val currentList = playlistCache.value[source].orEmpty()
            val updatedList = currentList.map { item ->
                if (item.id != playlistId) item
                else item.copy(
                    name = cleanName,
                    platformData = item.platformData + mapOf(BODIAN_PLAYLIST_DESC_KEY to descToWrite),
                )
            }
            playlistCache.update { it + (source to updatedList) }
            playlistCacheLoadedAt.update { it + (source to updatedAt) }
            val cacheKey = "${source.name}:$playlistId"
            playlistSongsCache.get(cacheKey)?.let { cached ->
                val updatedMeta = cached.value.first.copy(
                    name = cleanName,
                    platformData = cached.value.first.platformData + mapOf(BODIAN_PLAYLIST_DESC_KEY to descToWrite),
                )
                playlistSongsCache.update { it + (cacheKey to cached.copy(value = updatedMeta to cached.value.second)) }
            }
            updatedList.firstOrNull { it.id == playlistId }
                ?: PlatformPlaylist(
                    source = source,
                    id = playlistId,
                    name = cleanName,
                    writable = true,
                    owned = true,
                    platformData = mapOf(
                        BODIAN_PLAYLIST_RAW_ID_KEY to parsed.rawId,
                        BODIAN_PLAYLIST_SOURCE_KEY to BODIAN_SOURCE_OWN.toString(),
                        BODIAN_PLAYLIST_DESC_KEY to descToWrite,
                    ),
                )
        }
        playlistCatalogDiskCache.writePlatform(source, accountId, playlistCache.value[source].orEmpty(), updatedAt,
            commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
        _playlistMutations.emit(PlatformPlaylistMutation(source, playlistId))
        updatedPlaylist
    }

    /** Collects or uncollects another user's public/shared playlist (supported by Bodian and Qishui). */
    suspend fun setPlaylistCollected(
        source: MusicSource,
        playlistId: String,
        collect: Boolean,
        expectedOwner: String? = null,
    ) = withContext(Dispatchers.IO) {
        if (source == MusicSource.QISHUI) {
            setQishuiPlaylistCollected(playlistId, collect, expectedOwner)
            return@withContext
        }
        require(source == MusicSource.BODIAN) { "${source.displayName}暂不支持在应用内收藏歌单" }
        val owner = metadataOwner(source)
        val accountId = owner.accountId
        check(accountId.isNotBlank() && (expectedOwner == null || expectedOwner == accountId)) {
            "音乐账号已切换，请重试"
        }
        val cookie = requireCookie(source, accountId)
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val parsed = parseBodianPlaylistId(playlistId) ?: error("波点歌单编号无效")
        bodianCollectWrite(BODIAN_SOURCE_OTHERS, parsed.rawId, collect, auth)
        requireMetadataOwner(owner)
        catalogReads.invalidate { it.source == source }
        runCatching { loadPlaylists(source, forceRefresh = true) }
        _playlistMutations.emit(PlatformPlaylistMutation(source, playlistId))
    }

    private fun refreshPlaylistsInBackground(source: MusicSource) {
        verificationScope.launch {
            try {
                loadPlaylists(source, forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Existing metadata and the refresh error remain available independently.
            }
        }
    }

    private suspend fun <T> withPlaylistSongLock(key: String, block: suspend (AtomicLong) -> T): T =
        playlistSongLanes.withLane(key) { lane ->
            lane.mutex.withLock { block(lane.revision) }
        }

    /** 加载平台账号歌单的完整歌曲列表；歌单来源与返回歌曲来源始终一致。 */
    suspend fun loadPlaylistSongs(
        playlist: PlatformPlaylist,
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): Pair<PlatformPlaylist, List<Song>> = withContext(Dispatchers.IO) {
        if (playlist.source == MusicSource.QISHUI) return@withContext loadQishuiPlaylistSongs(playlist, forceRefresh)
        if (playlist.source == MusicSource.PLUGIN) return@withContext loadPluginPlaylistSongs(playlist, forceRefresh)
        val requestedNetworkRevision = songNetworkRevision.get()
        val owner = metadataOwner(playlist.source)
        if (playlist.source == MusicSource.QQ) check(playlist.platformData["qq_owner"]?.let { it == owner.accountId } != false) {
            "QQ 歌单所属账号已更改，请刷新"
        }
        val cacheKey = "${playlist.source.name}:${playlist.id}"
        val collectionNeedsMetadata = playlist.source == MusicSource.KUGOU &&
            playlist.platformData["global_collection_id"].orEmpty().startsWith("collection_")
        var cached = retainedSongs(owner, playlist.id)
        if (cached == null) {
            cached = withPlaylistSongLock(cacheKey) { loadRevision ->
                requireMetadataOwner(owner)
                val requestedRevision = loadRevision.get()
                retainedSongs(owner, playlist.id) ?: playlistDiskCache.readSnapshot(
                    playlist.source, owner.accountId, playlist.id)?.takeIf {
                    !collectionNeedsMetadata || it.value.platformMeta != null
                }?.let { disk ->
                    requireMetadataOwner(owner)
                    val metadata = disk.value.platformMeta ?: playlist.copy(trackCount = disk.value.songs.size)
                    val restored = CachedPlatformSongs(disk.updatedAtMs, metadata to disk.value.songs, owner.accountId)
                    synchronized(metadataGuard) {
                        if (metadataOwners[owner.source] != owner) throw CancellationException("Account changed")
                        if (loadRevision.get() != requestedRevision) throw CancellationException("Playlist changed")
                        playlistSongsCache.update { it + (cacheKey to restored) }
                        publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = disk.updatedAtMs, isCached = true))
                    }
                    restored
                }
            }
        }
        requireMetadataOwner(owner)
        if (!forceRefresh && cached != null) {
            val state = songRefresh.value[cacheKey]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishSongRefresh(owner, playlist.id, state.copy(updatedAtMs = cached.loadedAt, isCached = true))
            if (!MetadataSnapshot(cached.value, cached.loadedAt).isFresh()) {
                verificationScope.launch {
                    try {
                        loadPlaylistSongs(playlist, forceRefresh = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // The retained rows and refresh error remain observable.
                    }
                }
            }
            return@withContext cached.value
        }
        try {
            songReads.read(PlaylistReadKey(owner, playlist.id)) {
                // The producer outlives individual callers of songReads.read.
                withPlaylistSongLock(cacheKey) { loadRevision ->
                    requireMetadataOwner(owner)
                    val requestedRevision = loadRevision.get()
                    val previous = retainedSongs(owner, playlist.id)
                    if (previous != null && (!forceRefresh && MetadataSnapshot(previous.value, previous.loadedAt).isFresh() ||
                            forceRefresh && previous.networkReadRevision > requestedNetworkRevision)) return@withPlaylistSongLock previous.value
                    publishSongRefresh(owner, playlist.id, MetadataRefreshState(isRefreshing = true,
                        updatedAtMs = previous?.loadedAt, isCached = previous != null))
                    try {
                        if (playlist.favorite) restoreLiked(playlist.source)
                        val result = withFavoriteRead(playlist.source) { favoriteRead ->
                            val loaded = when (playlist.source) {
                                MusicSource.QQ -> loadQqPlaylistSongs(playlist, requireCookie(MusicSource.QQ, owner.accountId), owner)
                                MusicSource.KUGOU -> loadKugouPlaylistSongs(playlist)
                                MusicSource.BODIAN -> loadBodianPlaylistSongs(playlist, requireCookie(MusicSource.BODIAN, owner.accountId))
                                else -> error("${playlist.source.displayName}暂不支持在应用内查看歌单")
                            }
                            requireMetadataOwner(owner)
                            if (loadRevision.get() != requestedRevision) throw CancellationException("Playlist changed")
                            check(loaded.second.all { it.source == playlist.source }) { "平台返回了其他来源的歌曲" }
                            // Playable rows supply positive evidence; confirmed negatives and newer
                            // mutations remain authoritative.
                            if (loaded.first.favorite && favoriteRead != null) {
                                val favoriteKeys = loaded.second.mapTo(mutableSetOf()) { it.favoriteIdentityKey() }
                                favoriteStateLock.withLock {
                                    val state = favoriteStates.getValue(playlist.source)
                                    if (metadataOwnerIsCurrent(owner) && owner.accountId == favoriteRead.accountId &&
                                        state.acceptList(favoriteRead, favoriteKeys, complete = playlist.source in setOf(MusicSource.QQ, MusicSource.BODIAN), now = System.currentTimeMillis())) {
                                        publishFavoriteState(playlist.source, state)
                                        persistFavoriteState(playlist.source, state)
                                    }
                                }
                            }
                            loaded
                        }
                        requireMetadataOwner(owner)
                        val updatedAt = System.currentTimeMillis()
                        val committedRevision = synchronized(metadataGuard) {
                            if (metadataOwners[owner.source] != owner || loadRevision.get() != requestedRevision) {
                                throw CancellationException("Playlist changed")
                            }
                            playlistSongsCache.update { it + (cacheKey to CachedPlatformSongs(updatedAt, result,
                                owner.accountId, songNetworkRevision.incrementAndGet())) }
                            playlistCache.update { all ->
                                val rows = all[playlist.source].orEmpty()
                                if (rows.none { it.id == playlist.id }) all
                                else all + (playlist.source to rows.map { row ->
                                    if (row.id == playlist.id) {
                                        row.copy(
                                            trackCount = result.first.trackCount.takeIf { it >= 0 } ?: result.second.size,
                                            artworkUrl = row.artworkUrl.ifBlank { result.first.artworkUrl },
                                        )
                                    } else row
                                })
                            }
                            publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = updatedAt))
                            loadRevision.incrementAndGet()
                        }
                        playlistDiskCache.write(playlist.source, owner.accountId, playlist.id, result.second, updatedAt, platformMeta = result.first,
                            commit = { replace -> commitMetadata(owner, replace) { loadRevision.get() == committedRevision } }) {
                            metadataOwnerIsCurrent(owner) && loadRevision.get() == committedRevision
                        }
                        requireMetadataOwner(owner)
                        result
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        requireMetadataOwner(owner)
                        val fallback = retainedSongs(owner, playlist.id)
                        publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = fallback?.loadedAt,
                            isCached = fallback != null, errorMessage = error.message ?: "歌单歌曲刷新失败"))
                        throw error
                    }
                }
            }.also { requireMetadataOwner(owner) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireMetadataOwner(owner)
            if (allowStaleOnFailure && isTransientMetadataFailure(error)) {
                retainedSongs(owner, playlist.id)?.let { return@withContext it.value }
            }
            throw error
        }
    }

    private suspend fun loadPluginPlaylistSongs(
        playlist: PlatformPlaylist,
        forceRefresh: Boolean,
    ): Pair<PlatformPlaylist, List<Song>> {
        musicPlugins.initialize()
        val pluginId = playlist.platformData["pluginId"] ?: error("插件歌单来源无效")
        val owner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
        val key = "${playlist.source.name}:${playlist.id}"
        val existing = playlistSongsCache.get(key)?.takeIf { it.accountId == owner }
        if (!forceRefresh && existing != null) {
            if (!MetadataSnapshot(existing.value, existing.loadedAt).isFresh()) {
                // Return cached playlist immediately for zero-flicker re-entry and refresh in background.
                verificationScope.launch {
                    runCatching { loadPluginPlaylistSongs(playlist, forceRefresh = true) }
                }
            }
            return existing.value
        }
        return playlistSongLanes.withLane(key) { lane ->
            val contentRevision = pluginContentRevisions.computeIfAbsent(pluginId) { AtomicLong() }
            val requestedRevision = lane.revision.get()
            val requestedContentRevision = contentRevision.get()
            // Keep the revision alive over the coalesced plugin read without holding the projection lock.
            val snapshot = pluginApp.playlistSongsSnapshot(playlist, forceRefresh)
            val loadedTracks = snapshot.value
            fun requireCurrentProjection() {
                check(pluginAccountOwner(pluginId) == owner) { "插件账号已切换，请刷新后重试" }
                check(lane.revision.get() == requestedRevision && contentRevision.get() == requestedContentRevision) {
                    "插件歌单已更新，请刷新后重试"
                }
            }
            lane.mutex.withLock {
                currentCoroutineContext().ensureActive()
                requireCurrentProjection()
                check(loadedTracks.all { it.source == MusicSource.PLUGIN && it.pluginId == pluginId }) { "插件返回了其他来源的歌曲" }
                val newer = playlistSongsCache.get(key)?.takeIf { it.accountId == owner && it.loadedAt > snapshot.updatedAtMs }
                if (newer != null) return@withLock newer.value
                favoriteStateLock.withLock {
                    requireCurrentProjection()
                    val tracks = if (playlist.favorite) {
                        bindPluginFavoritesLocked(pluginId, owner)
                        val changes = pluginFavoriteChanges.values.filter { it.owner == owner && it.song.pluginId == pluginId }
                        val removed = changes.filterNot(PluginFavoriteChange::liked).mapTo(mutableSetOf()) { it.song.stableKey }
                        val loadedKeys = loadedTracks.mapTo(mutableSetOf(), Song::stableKey)
                        val additions = changes.filter { it.liked && it.song.stableKey !in loadedKeys }
                            .sortedByDescending(PluginFavoriteChange::updatedAt).map(PluginFavoriteChange::song)
                        (additions + loadedTracks).filterNot { it.stableKey in removed }.distinctBy(Song::stableKey)
                    } else loadedTracks
                    val result = playlist.copy(trackCount = tracks.size) to tracks
                    synchronized(metadataGuard) {
                        requireCurrentProjection()
                        pluginPlaylistOwners[playlist.id] = owner
                        playlistSongsCache.update { it + (key to CachedPlatformSongs(snapshot.updatedAtMs, result, owner)) }
                        if (playlist.favorite) {
                            val prefix = "PLUGIN:$pluginId:"
                            likedKeys.update { keys ->
                                keys.filterNot { it.startsWith(prefix) }.toSet() + tracks.map(Song::stableKey)
                            }
                            _pluginFavoriteRevision.update { it + 1 }
                        }
                    }
                    result
                }
            }
        }
    }

    private fun invalidatePlaylistSongs(source: MusicSource, playlistId: String) = synchronized(metadataGuard) {
        val key = "${source.name}:$playlistId"
        playlistSongLanes.invalidate(key)
        songReads.invalidate { it.owner.source == source && it.playlistId == playlistId }
        playlistSongsCache.update { it - key }
        songRefresh.update { it - key }
    }

    private suspend fun updateCachedPlaylistSongs(
        playlist: PlatformPlaylist,
        accountId: String,
        expectedMetadataOwner: MetadataOwner? = null,
        confirmedDetail: Pair<PlatformPlaylist, List<Song>>? = null,
        qqReadRevision: Long? = null,
        transform: (List<Song>) -> List<Song> = { it },
    ) {
        val owner = expectedMetadataOwner ?: metadataOwner(playlist.source)
        if (owner.accountId != accountId || !metadataOwnerIsCurrent(owner)) return
        val key = "${playlist.source.name}:${playlist.id}"
        songReads.invalidate { it.owner.source == playlist.source && it.playlistId == playlist.id }
        playlistSongLanes.withPlaylistSongUpdate(key, qqReadRevision, { retainedSongs(owner, playlist.id) }) { loadRevision, cached, mayReplaceDetail ->
            if (!metadataOwnerIsCurrent(owner)) return@withPlaylistSongUpdate
            val revision = synchronized(metadataGuard) {
                loadRevision.incrementAndGet()
            }
            val detail = confirmedDetail?.takeIf { mayReplaceDetail }
            val disk = if (detail == null && cached == null) playlistDiskCache.readSnapshot(playlist.source, accountId, playlist.id) else null
            val updatedSongs = detail?.second ?: transform(cached?.value?.second ?: disk?.value?.songs ?: return@withPlaylistSongUpdate)
            val baseMeta = detail?.first ?: cached?.value?.first ?: disk?.value?.platformMeta ?: playlist
            val updatedMeta = baseMeta.withConfirmedSongs(updatedSongs)
            if (!metadataOwnerIsCurrent(owner)) return@withPlaylistSongUpdate
            val retainedReadTime = if (playlist.source == MusicSource.QQ && playlist.favorite && detail == null)
                cached?.loadedAt ?: disk?.updatedAtMs else null
            val updatedAt = retainedReadTime ?: System.currentTimeMillis()
            synchronized(metadataGuard) {
                if (metadataOwners[owner.source] != owner || loadRevision.get() != revision) return@withPlaylistSongUpdate
                val networkRevision = when {
                    detail != null -> songNetworkRevision.incrementAndGet()
                    qqReadRevision != null -> cached?.networkReadRevision ?: 0L
                    else -> 0L
                }
                playlistSongsCache.update { it + (key to CachedPlatformSongs(updatedAt, updatedMeta to updatedSongs, accountId, networkRevision)) }
                playlistCache.update { all -> all + (playlist.source to all[playlist.source].orEmpty().map { row ->
                    if (row.id == playlist.id) updatedMeta else row
                }) }
                publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = updatedAt, isCached = retainedReadTime != null))
            }
            playlistDiskCache.write(playlist.source, accountId, playlist.id, updatedSongs, updatedAt, platformMeta = updatedMeta,
                commit = { replace -> commitMetadata(owner, replace) { loadRevision.get() == revision } }) {
                metadataOwnerIsCurrent(owner) && loadRevision.get() == revision
            }
        }
    }

    suspend fun removeFromPlaylist(playlist: PlatformPlaylist, song: Song, expectedOwner: String? = null) = withContext(Dispatchers.IO) {
        if (playlist.source == MusicSource.QQ) {
            mutateQqTrack(playlist, song, desired = false, expectedOwner = expectedOwner)
            return@withContext
        }
        if (playlist.source == MusicSource.QISHUI) {
            mutateQishuiPlaylist(playlist, song, desired = false, expectedOwner = expectedOwner)
            return@withContext
        }
        if (playlist.source == MusicSource.PLUGIN) {
            mutatePluginPlaylist(playlist, song, expectedOwner, removing = true)
            return@withContext
        }
        val owner = metadataOwner(playlist.source)
        val accountId = owner.accountId
        check(expectedOwner == null || (expectedOwner.isNotBlank() && accountId == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        check(playlist.source == song.source) { "歌曲来源与目标歌单不一致" }
        check(playlist.writable) { "该歌单不可编辑" }
        if (playlist.favorite && playlist.source in setOf(MusicSource.KUGOU, MusicSource.BODIAN)) {
            toggleLiked(song, currentlyLiked = true, expectedOwner = expectedOwner)
            return@withContext
        }
        val boundCookie = if (expectedOwner == null) null else requireCookie(playlist.source, expectedOwner)
        when (playlist.source) {
            MusicSource.KUGOU -> kugouRemove(playlist, song, boundCookie)
            MusicSource.BODIAN -> bodianRemoveSong(playlist, song, boundCookie ?: requireCookie(MusicSource.BODIAN))
            else -> error("该来源不支持从云端歌单移除")
        }
        requireMetadataOwner(owner)
        updateCachedPlaylistSongs(playlist, accountId, owner) { current ->
            current.filterNot { it.matchesPlatformTrack(song) }
        }
        _playlistMutations.emit(PlatformPlaylistMutation(playlist.source, playlist.id))
    }

    suspend fun addToPlaylist(
        playlist: PlatformPlaylist, song: Song, expectedOwner: String? = null, expectedCredentialGeneration: String? = null,
    ) = withContext(Dispatchers.IO) {
        if (playlist.source == MusicSource.QQ) {
            mutateQqTrack(playlist, song, desired = true, expectedOwner = expectedOwner,
                expectedCredentialGeneration = expectedCredentialGeneration)
            return@withContext
        }
        if (playlist.source == MusicSource.QISHUI) {
            mutateQishuiPlaylist(
                playlist = playlist,
                song = song,
                desired = true,
                expectedOwner = expectedOwner,
                expectedCredentialGeneration = expectedCredentialGeneration,
            )
            return@withContext
        }
        if (playlist.source == MusicSource.PLUGIN) {
            mutatePluginPlaylist(playlist, song, expectedOwner, removing = false)
            return@withContext
        }
        val owner = metadataOwner(playlist.source)
        val accountId = owner.accountId
        check(expectedOwner == null || (expectedOwner.isNotBlank() && accountId == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        check(playlist.source == song.source) { "歌曲来源与目标歌单不一致" }
        check(playlist.writable) { "该歌单不可编辑" }
        if (playlist.favorite && playlist.source in setOf(MusicSource.KUGOU, MusicSource.BODIAN)) {
            toggleLiked(song, currentlyLiked = false, expectedOwner = expectedOwner)
            return@withContext
        }
        check(expectedOwner == null || playlist.source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) {
            "该来源暂不支持账号隔离的批量写入"
        }
        val boundCookie = if (expectedOwner == null) null else requireCookie(playlist.source, expectedOwner)
        when (song.source) {
            MusicSource.SPOTIFY -> spotify.addToPlaylist(playlist.id, song)
            MusicSource.KUGOU -> kugouAdd(playlist, song, boundCookie)
            MusicSource.BODIAN -> bodianAddSong(playlist, song, boundCookie ?: requireCookie(MusicSource.BODIAN))
            MusicSource.QISHUI -> error("汽水音乐仅同步歌单目录")
            else -> error("该来源不支持云端歌单写入")
        }
        requireMetadataOwner(owner)
        updateCachedPlaylistSongs(playlist, accountId, owner) { current ->
            if (current.any { it.matchesPlatformTrack(song) }) current else listOf(song) + current
        }
        _playlistMutations.emit(PlatformPlaylistMutation(playlist.source, playlist.id))
    }

    private suspend fun mutatePluginPlaylist(
        playlist: PlatformPlaylist,
        song: Song,
        expectedOwner: String?,
        removing: Boolean,
    ) {
        musicPlugins.initialize()
        val pluginId = playlist.platformData["pluginId"] ?: error("插件歌单来源无效")
        val owner = pluginAccountOwner(pluginId) ?: error("请先启用该音源")
        check(expectedOwner == null || expectedOwner == owner) { "插件账号已切换，请刷新后重试" }
        check(song.source == MusicSource.PLUGIN && song.pluginId == pluginId) { "歌曲来源与目标歌单不一致" }
        check(if (removing) playlist.platformData["pluginCanRemove"] == "true" else playlist.writable) { "该歌单不可编辑" }
        if (playlist.favorite) {
            togglePluginLiked(song, currentlyLiked = removing, expectedOwner = owner)
        } else if (removing) {
            pluginApp.removeFromPlaylist(playlist, song)
        } else {
            pluginApp.addToPlaylist(playlist, song)
        }
        check(pluginAccountOwner(pluginId) == owner) { "插件账号已切换，请刷新后重试" }
        invalidatePlaylistSongs(playlist.source, playlist.id)
        _playlistMutations.emit(PlatformPlaylistMutation(playlist.source, playlist.id))
    }

    private val qqDailyReadClient = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private suspend fun loadAccountQqDaily(forceRefresh: Boolean, allowStaleOnFailure: Boolean): List<Song> {
        val source = MusicSource.QQ
        val store = context.platformAccountStore
        val preview = dailyPreviewState(source)
        val requestedAt = System.currentTimeMillis()
        return dailySongLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
            val prefs = store.data.first()
            val credential = prefs[Keys.QQ]
            val cookie = decryptCookie(prefs, source)
            val owner = qqUin(cookie)
            if (credential == null || owner.isBlank()) {
                preview.clear()
                return@withLock emptyList()
            }
            val window = currentDailyWindowDate()
            val token = preview.bind(owner)
            fun isCurrent(latest: Preferences): Boolean = latest[Keys.QQ] == credential &&
                preview.isCurrent(token) && currentDailyWindowDate() == window
            suspend fun checkSession() {
                currentCoroutineContext().ensureActive()
                check(isCurrent(store.data.first())) { "QQ 音乐账号或推荐日期已变化，请重新加载每日推荐" }
            }
            val cached = prefs[Keys.QQ_DAILY_SONGS]?.let { encoded ->
                runCatching { json.decodeFromString<CachedPlatformDailyPayload>(encoded) }.getOrNull()
            }?.takeIf { it.canRestore(source, owner, window) }
            val result = try {
                val values = normalizeQqQrCookies(cookieMap(cookie))
                val comm = qqDailyAccountComm(values, owner)
                if (cached != null && (!forceRefresh || cached.loadedAt >= requestedAt)) {
                    cached
                } else {
                    val daily = loadQqDailySongs(cookie, comm, values["euin"] ?: values["encryptUin"].orEmpty(), ::checkSession)
                    CachedPlatformDailyPayload(window.toString(), System.currentTimeMillis(), daily.songs.map(::sanitizeDailySong), owner, daily.id)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                checkSession()
                if (!isTransientMetadataFailure(failure)) {
                    preview.discard(token)
                    store.edit { latest -> if (isCurrent(latest)) latest.remove(Keys.QQ_DAILY_SONGS) }
                    throw failure
                }
                if (!allowStaleOnFailure || cached == null) throw failure
                cached
            }
            if (result !== cached) store.edit { latest ->
                check(isCurrent(latest)) { "QQ 音乐账号或推荐日期已变化，请重新加载每日推荐" }
                latest[Keys.QQ_DAILY_SONGS] = json.encodeToString(result)
            }
            checkSession()
            check(preview.publish(token, window, result.songs, qualityReady = true)) { "每日推荐已更新，请重新加载" }
            result.songs
        }
    }

    private suspend fun loadQqDailySongs(cookie: String, comm: JsonObject, encryptedHostUin: String,
        checkSession: suspend () -> Unit): QqDailyPlaylist =
        readQqDailyPlaylist(encryptedHostUin) { module, method, param ->
            checkSession()
            val payload = buildJsonObject {
                put("comm", comm)
                put("req", buildJsonObject {
                    put("module", module)
                    put("method", method)
                    put("param", param)
                })
            }
            val request = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
                .post(payload.toString().toRequestBody(JSON))
                .header("Cookie", qqRequestCookie(cookie)).header("Referer", "https://y.qq.com/").build()
            try {
                qqDailyReadClient.newCall(request).readCancellable { response ->
                    if (!response.isSuccessful) throw MetadataResponseException(response.code,
                        "QQ 音乐未提供每日推荐（HTTP ${response.code}），请检查登录状态后重试")
                    response.body?.string()?.let(::qqResponseJson) ?: error("QQ 音乐未返回每日推荐数据，请检查登录状态后重试")
                }
            } catch (failure: java.io.IOException) {
                if (failure is javax.net.ssl.SSLException) error("暂时无法验证 QQ 音乐连接，请稍后重试")
                throw java.io.IOException("无法连接 QQ 音乐，请检查网络后重新加载每日推荐")
            }
        }

    private suspend fun loadKugouDailySongs(): List<Song> {
        val cookie = requireCookie(MusicSource.KUGOU)
        val auth = kugouAuth(cookie)
        val body = buildJsonObject {
            put("platform", "android")
            put("userid", auth.userId)
        }
        val root = kugouAndroidPost(
            endpoint = "https://gateway.kugou.com/everyday_song_recommend",
            router = "everydayrec.service.kugou.com",
            body = body,
            cookie = cookie,
            failureMessage = "酷狗每日推荐加载失败",
        )
        val rows = findFirstArray(
            root,
            setOf("song_list", "songlist", "songs", "tracks", "info", "list"),
        )
        val songs = rows.mapNotNull { raw ->
            val item = raw as? JsonObject ?: return@mapNotNull null
            val embedded = item.obj("audio_info") ?: item.obj("song_info") ?: item.obj("track_info")
            // Daily rows frequently keep album_audio_id on the wrapper and quality hashes in
            // audio_info. Flatten both views so resolve-time KMR enrichment is never starved of
            // its entity id while the exact resource hashes remain available.
            val songItem = embedded?.let { JsonObject(item + it) } ?: item
            kugouSong(songItem)
        }.filter { it.title.isNotBlank() }.distinctBy(Song::stableKey)
        Log.i(
            "PlatformDaily",
            "KUGOU daily rows=${rows.size} songs=${songs.size} root=${root.keys.sorted()} data=${root.obj("data")?.keys?.sorted().orEmpty()}",
        )
        return songs
    }

    /**
     * Completes the exact 128/320/FLAC/Hi-Res media hashes for old cached and daily rows.
     * Kugou's KMR detail endpoint is keyed by album-audio ID and returns these resources together.
     */
    suspend fun enrichKugouPlaybackSong(song: Song, playbackCookie: String? = null): Song {
        if (song.source != MusicSource.KUGOU) return song
        val existing = song.platformData
        if (listOf("file_hash", "hq_hash", "sq_hash", "res_hash").all {
                existing[it]?.length == 32
            }) return song
        val cookie = playbackCookie ?: cookieOrNull(MusicSource.KUGOU)
        var working = song
        var albumAudioId = working.platformData["album_audio_id"]?.toLongOrNull()?.takeIf { it > 0L }
        // Listening History replays reconstruct Kugou tracks with only remoteId (hash) and empty
        // platformData. Hydrate album_audio_id, album_id, and quality hashes from /api/v3/song/info.
        if (albumAudioId == null) {
            val hash = working.remoteId?.trim()?.takeIf { it.length == 32 }
            if (hash != null) {
                val infoRoot = runCatching {
                    val req = Request.Builder()
                        .url("https://m.kugou.com/api/v3/song/info?hash=${Uri.encode(hash)}")
                        .get()
                        .header("Referer", "https://www.kugou.com/")
                        .header("User-Agent", KUGOU_PC_UA)
                        .apply { cookie?.let { header("Cookie", kugouRequestCookie(it)) } }
                        .build()
                    executeJson(req)
                }.getOrNull()
                val infoData = infoRoot?.obj("data")
                if (infoData != null) {
                    val extra = infoData.obj("extra")
                    val hydrated = buildMap<String, String> {
                        infoData.firstText("album_audio_id", "audio_id", "mixsongid", "MixSongID")?.let {
                            if (it.toLongOrNull() != null) put("album_audio_id", it)
                        }
                        infoData.firstText("album_id", "AlbumID")?.let { put("album_id", it) }
                        extra?.firstText("128hash", "hash")?.takeIf { it.length == 32 }?.let { put("file_hash", it) }
                        extra?.firstText("320hash")?.takeIf { it.length == 32 }?.let { put("hq_hash", it) }
                        extra?.firstText("sqhash")?.takeIf { it.length == 32 }?.let { put("sq_hash", it) }
                        extra?.firstText("highhash", "hash_high")?.takeIf { it.length == 32 }?.let { put("res_hash", it) }
                    }
                    if (hydrated.isNotEmpty()) {
                        working = working.copy(platformData = working.platformData + hydrated)
                        albumAudioId = working.platformData["album_audio_id"]?.toLongOrNull()?.takeIf { it > 0L }
                    }
                }
            }
        }
        if (albumAudioId == null || cookie == null) return working
        val body = buildJsonObject {
            put("data", buildJsonArray {
                add(buildJsonObject { put("entity_id", albumAudioId) })
            })
            put("fields", "base,audio_info,album_info")
        }
        val root = runCatching {
            kugouAndroidPost(
                endpoint = "https://gateway.kugou.com/kmr/v2/audio",
                router = "openapi.kugou.com",
                body = body,
                cookie = cookie,
                failureMessage = "酷狗音质信息加载失败",
                extraHeaders = mapOf("KG-TID" to "238"),
            )
        }.onFailure { error ->
            Log.w(
                "SongguoMusicQuality",
                "event=metadata source=KUGOU endpoint=kmr_v2 result=error " +
                    "errorClass=${error.javaClass.simpleName}",
            )
        }.getOrNull() ?: return working
        val item = findFirstArray(root, setOf("data", "info", "list"))
            .firstOrNull() as? JsonObject ?: return working
        val resources = kugouResourceData(item)
        if (resources.isEmpty()) return working
        Log.i(
            "SongguoMusicQuality",
            "event=metadata source=KUGOU endpoint=kmr_v2 result=available " +
                "std=${resources["file_hash"] != null} hq=${resources["hq_hash"] != null} " +
                "sq=${resources["sq_hash"] != null} hires=${resources["res_hash"] != null}",
        )
        // NEVER overwrite a non-blank song.remoteId: Artist/Album/Catalog rows store uppercase
        // remoteId and changing it breaks Song.stableKey / matchesPlatformTrack validation!
        return working.copy(
            remoteId = working.remoteId?.takeIf(String::isNotBlank) ?: resources["hash"],
            platformData = working.platformData + resources,
        )
    }

    private suspend fun loadQqPlaylists(owner: MetadataOwner, previous: List<PlatformPlaylist>): QqLibraryDirectory {
        val cookie = requireCookie(MusicSource.QQ, owner.accountId)
        val uin = qqUin(cookie)
        check(uin.isNotBlank() && uin == owner.accountId) { "QQ 登录账号不一致，请重新读取音乐库" }
        val values = normalizeQqQrCookies(cookieMap(cookie))
        val encryptedOwner = qqPlaylistEncryptedOwner(values)
        val hasMusicTicket = !values["qm_keyst"].isNullOrBlank()
        return readQqLibraryDirectory(uin, previous) { group ->
            when (group) {
                QqLibraryGroup.FAVORITES -> {
                    val section = if (hasMusicTicket && encryptedOwner != null) QqPlaylistSection.MUSICU_DETAIL
                        else QqPlaylistSection.FAVORITES
                    val response = if (section == QqPlaylistSection.MUSICU_DETAIL) {
                        qqMusicuPlaylistPage(cookie, uin, "201", 0L, encryptedOwner, offset = 0, size = 1)
                    } else qqRead(qqProfileOrderUrl(uin, "1", 0, 1), cookie)
                    val page = parseQqPlaylistPage(response, section)
                    val cover = page.rows.firstOrNull()?.let { parseQqPlaylistSong(it as JsonObject, section).remoteArtworkUrl }.orEmpty()
                    val total = page.total
                    check(total == null || page.rows.size <= total && (page.hasMore != true || page.rows.size < total)) {
                        "QQ 喜欢歌单数量与封面条目不一致"
                    }
                    val count = total ?: when {
                        page.hasMore == false -> page.rows.size
                        page.rows.isEmpty() -> error("QQ 暂未确认喜欢歌单的曲目总数")
                        else -> qqProfileSongs(cookie, uin).size.also { check(it >= page.rows.size) { "QQ 喜欢歌单在读取期间发生变化" } }
                    }
                    listOf(qqFavoritePlaylist(uin).copy(trackCount = count, artworkUrl = cover))
                }
                QqLibraryGroup.CREATED -> loadQqCreatedPlaylists(cookie, uin, confirmEmptySummary = true)
                QqLibraryGroup.COLLECTED -> if (hasMusicTicket) {
                    val encrypted = qqCollectedAccountId(values, cookie, uin)
                    readQqCollectedPlaylistPages(uin) { offset, size ->
                        requireMetadataOwner(owner)
                        executeQqMusicuRead(qqCollectedRequest(cookie, uin, encrypted, offset, size))
                    }
                } else {
                    readQqCatalogPages(QqPlaylistSection.COLLECTED, 100, uin) { offset, size ->
                        requireMetadataOwner(owner)
                        executeQqMusicuRead(qqCollectedCgiRequest(qqProfileOrderUrl(uin, "3", offset, offset + size - 1), cookie)).also {
                            if (offset == 0) validateQqCatalogStart(it, QqPlaylistSection.COLLECTED)
                        }
                    }
                }
            }
        }
    }

    private suspend fun loadQqCreatedPlaylists(cookie: String, owner: String, confirmEmptySummary: Boolean = false): List<PlatformPlaylist> {
        if (!normalizeQqQrCookies(cookieMap(cookie))["qm_keyst"].isNullOrBlank()) {
            val request = qqMusicLibraryRequest(cookie, owner, "music.musicasset.PlaylistBaseRead", "GetPlaylistByUin",
                buildJsonObject { put("uin", owner) })
            try {
                parseQqOwnedCatalog(executeQqMusicuRead(request), owner)?.let { return it }
            } catch (_: QqPlaylistWriteUnknown) {
                // Some sessions receive only an incomplete directory envelope. Read the paged web directory instead.
            }
        }
        return readQqCatalogPages(QqPlaylistSection.CREATED, 100, owner) { offset, size ->
            val url = Uri.parse("https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss").buildUpon()
                .appendQueryParameter("hostuin", owner).appendQueryParameter("sin", offset.toString()).appendQueryParameter("size", size.toString())
                .appendQueryParameter("format", "json").appendQueryParameter("inCharset", "utf8")
                .appendQueryParameter("outCharset", "utf-8").build().toString()
            qqRead(url, cookie, "https://y.qq.com/portal/profile.html").also {
                if (confirmEmptySummary && offset == 0) validateQqCatalogStart(it, QqPlaylistSection.CREATED)
            }
        }
    }

    private fun qqProfileOrderUrl(uin: String, reqType: String, start: Int, end: Int): String =
        Uri.parse("https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg").buildUpon().apply {
            linkedMapOf(
                "format" to "json", "inCharset" to "utf8", "outCharset" to "utf-8",
                "platform" to "yqq.json", "needNewCode" to "0", "loginUin" to uin,
                "hostUin" to "0", "notice" to "0", "g_tk" to "5381", "ct" to "20",
                "cid" to "205360956", "userid" to uin, "reqtype" to reqType,
                "sin" to start.toString(), "ein" to end.toString(),
            ).forEach { (key, value) -> appendQueryParameter(key, value) }
        }.build().toString()

    private suspend fun qqProfileSongs(cookie: String, uin: String, catalogCount: Int? = null): List<Song> =
        qqOwnedPlaylistSongs(qqFavoritePlaylist(uin), cookie, uin, catalogCount)

    private suspend fun qqOwnedPlaylistSongs(playlist: PlatformPlaylist, cookie: String, uin: String, catalogCount: Int? = null): List<Song> {
        val dirId = qqDirectoryId(playlist) ?: error("QQ 歌单目录编号无效")
        val tid = qqPublishedPlaylistId(playlist)
        val values = normalizeQqQrCookies(cookieMap(cookie))
        val encryptedUin = qqPlaylistEncryptedOwner(values)
        if (!values["qm_keyst"].isNullOrBlank() && (tid > 0L || encryptedUin != null)) {
            return readQqSongPages(QqPlaylistSection.MUSICU_DETAIL, 100, catalogCount = catalogCount) { offset, size ->
                qqMusicuPlaylistPage(cookie, uin, dirId, tid, encryptedUin, offset, size)
            }
        }
        // Older sessions may have no encrypted account ID or a separately published playlist ID.
        return if (dirId == "201") readQqSongPages(QqPlaylistSection.FAVORITES, 500, catalogCount = catalogCount) { offset, size ->
            qqRead(qqProfileOrderUrl(uin, "1", offset, offset + size - 1), cookie)
        } else qqDirectorySongs(cookie, uin, dirId, catalogCount)
    }

    private fun qqPlaylistEncryptedOwner(values: Map<String, String>): String? =
        listOf("encryptUin", "euin", "encrypt_uin", "encryptuin").firstNotNullOfOrNull { values[it]?.takeIf(String::isNotBlank) }

    private suspend fun qqCollectedAccountId(values: Map<String, String>, cookie: String, uin: String): String {
        qqCollectedEncryptedOwner(values::get)?.let { return it }
        val url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("cid", "205360838").addQueryParameter("userid", uin)
            .addQueryParameter("reqfrom", "1").addQueryParameter("format", "json").build()
        return qqCollectedProfileOwner(executeQqMusicuRead(qqCollectedCgiRequest(url.toString(), cookie)), uin)
    }

    private suspend fun qqMusicuPlaylistPage(
        cookie: String, uin: String, dirId: String, tid: Long, encryptedUin: String?, offset: Int, size: Int,
    ): JsonObject {
        val request = qqMusicLibraryRequest(cookie, uin, "music.srfDissInfo.DissInfo", "CgiGetDiss",
            qqPlaylistPageParams(dirId.toLong(), tid, encryptedUin, offset, size))
        return executeQqMusicuRead(request).also { validateQqOwnedPlaylistPage(it, uin, dirId, tid, encryptedUin, offset == 0) }
    }

    private suspend fun executeQqMusicuRead(request: Request): JsonObject =
        qqDailyReadClient.newCall(request.newBuilder().cacheControl(okhttp3.CacheControl.FORCE_NETWORK).build()).readCancellable { response ->
            if (!response.isSuccessful) throw MetadataResponseException(response.code, "QQ 歌单读取失败（HTTP ${response.code}）")
            qqResponseJson(response.body.string()) ?: error("QQ 歌单响应格式无效")
        }

    private suspend fun qqDirectorySongs(cookie: String, uin: String, dirId: String, catalogCount: Int? = null): List<Song> =
        readQqSongPages(QqPlaylistSection.DIRECTORY, 500, dirId, catalogCount) { offset, size ->
            val url = Uri.parse("https://s.plcloud.music.qq.com/fcgi-bin/fcg_musiclist_getinfo.fcg").buildUpon().apply {
                linkedMapOf(
                    "uin" to uin, "dirid" to dirId, "new" to "0", "dirinfo" to "1", "miniportal" to "1",
                    "fromDir2Diss" to "1", "mobile" to "1", "from" to offset.toString(), "to" to (offset + size - 1).toString(),
                    "format" to "json", "g_tk" to "5381",
                ).forEach { (key, value) -> appendQueryParameter(key, value) }
            }.build().toString()
            qqRead(url, cookie, "https://y.qq.com/w/myalbum.html")
        }

    private suspend fun loadQqPlaylistSongs(playlist: PlatformPlaylist, cookie: String, owner: MetadataOwner): Pair<PlatformPlaylist, List<Song>> {
        val uin = qqUin(cookie).takeIf(String::isNotBlank) ?: error("QQ 登录缺少账号标识")
        val dirId = qqDirectoryId(playlist)
        val catalogCount = playlist.trackCount.takeIf { it > 0 || playlist.platformData["qq_count_known"] == "true" }
        val collected = !playlist.owned && !playlist.writable && !playlist.favorite
        val values = normalizeQqQrCookies(cookieMap(cookie))
        val songs = when {
            dirId != null -> qqOwnedPlaylistSongs(playlist, cookie, uin, catalogCount)
            playlist.id.startsWith(QQ_DIR_PREFIX) -> error("QQ 歌单目录编号无效")
            collected && !values["qm_keyst"].isNullOrBlank() -> {
                val encrypted = qqCollectedAccountId(values, cookie, uin)
                readQqCollectedSongPages(playlist) { offset, size ->
                    requireMetadataOwner(owner)
                    executeQqMusicuRead(qqCollectedRequest(cookie, uin, encrypted, offset, size, playlist.id.toLong()))
                }
            }
            else -> {
                val url = Uri.parse("https://i.y.qq.com/qzone-music/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg").buildUpon().apply {
                    linkedMapOf(
                        "type" to "1", "json" to "1", "utf8" to "1", "onlysong" to "0",
                        "disstid" to playlist.id, "format" to "json", "g_tk" to "5381",
                        "loginUin" to "0", "hostUin" to "0", "inCharset" to "utf8",
                        "outCharset" to "utf-8", "notice" to "0", "platform" to "yqq", "needNewCode" to "0",
                    ).forEach { (key, value) -> appendQueryParameter(key, value) }
                }.build().toString()
                suspend fun readAccountSongs() = readQqSongPages(QqPlaylistSection.STANDARD, 500, playlist.id, catalogCount) { _, _ ->
                    if (collected) executeQqMusicuRead(qqCollectedCgiRequest(url, cookie)).also { validateQqCollectedDocument(it, playlist.id) }
                    else qqRead(url, cookie)
                }
                if (collected) {
                    readQqCollectedPlaylistSongs(playlist, ::readAccountSongs) { id ->
                        requireMetadataOwner(owner)
                        qqCatalog.publicPlaylist(id)
                    }
                } else readAccountSongs()
            }
        }
        return playlist.copy(trackCount = songs.size) to songs
    }

    private suspend fun createQqAccountPlaylist(name: String, expectedOwner: String?, onCreated: (PlatformPlaylist) -> Unit): List<PlatformPlaylist> =
        withQqCatalogWrite(expectedOwner) { owner, cookie ->
            val before = loadQqCreatedPlaylists(cookie, owner.accountId)
            requireMetadataOwner(owner)
            val receipt = try { qqCreatePlaylist(name, cookie, owner.accountId) } catch (_: QqPlaylistWriteUnknown) { null }
            val confirmed = readQqMutationResult(read = {
                val rows = readQqCreatedAfterWrite(owner, cookie) ?: return@readQqMutationResult null
                confirmedQqCreatedPlaylist(before, rows, name, receipt)?.let { it to rows }
            }) ?: error("QQ 目录未能确认新建的歌单，请稍后刷新核对")
            val rows = publishQqOwnedCatalog(owner, confirmed.second)
            onCreated(confirmed.first)
            rows
        }

    private suspend fun deleteQqAccountPlaylist(playlistId: String, expectedOwner: String?): List<PlatformPlaylist> =
        withQqCatalogWrite(expectedOwner) { owner, cookie ->
            val before = loadQqCreatedPlaylists(cookie, owner.accountId)
            val selected = cachedPlaylist(MusicSource.QQ, playlistId)
            val selectedDir = selected?.takeIf { it.platformData["qq_owner"] == owner.accountId }?.let(::qqDirectoryId)
            val target = before.singleOrNull { it.id == playlistId || (selectedDir != null && qqDirectoryId(it) == selectedDir) }
                ?: error("未找到当前 QQ 账号的自建歌单，请刷新后重试")
            requireMetadataOwner(owner)
            try { qqDeletePlaylist(target, cookie, owner.accountId) } catch (_: QqPlaylistWriteUnknown) { /* Confirm from the directory. */ }
            val directory = qqDirectoryId(target)
            val rows = readQqMutationResult(read = {
                readQqCreatedAfterWrite(owner, cookie)?.takeIf { current ->
                    current.none { it.id == target.id || qqDirectoryId(it) == directory }
                }
            }) ?: error("QQ 目录未能确认删除，请稍后刷新核对")
            val remaining = publishQqOwnedCatalog(owner, rows)
            for (id in setOf(playlistId, target.id)) {
                invalidatePlaylistSongs(MusicSource.QQ, id)
                playlistDiskCache.remove(MusicSource.QQ, owner.accountId, id)
            }
            requireMetadataOwner(owner)
            remaining
        }

    private suspend fun readQqCreatedAfterWrite(owner: MetadataOwner, cookie: String): List<PlatformPlaylist>? {
        requireMetadataOwner(owner)
        val rows = try {
            loadQqCreatedPlaylists(cookie, owner.accountId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        requireMetadataOwner(owner)
        return rows
    }

    private suspend fun <T> withQqCatalogWrite(expectedOwner: String?, write: suspend (MetadataOwner, String) -> T): T {
        val source = MusicSource.QQ
        val owner = metadataOwner(source)
        check(owner.accountId.isNotBlank() && (expectedOwner == null || owner.accountId == expectedOwner)) { "QQ 音乐账号已切换，请重试" }
        return favoriteWriteLanes.withLock("QQ:account:${owner.accountId}") {
            restoreCachedPlaylists(source)
            playlistLoadLocks.computeIfAbsent(source) { Mutex() }.withLock {
                requireMetadataOwner(owner)
                val cookie = requireCookie(source, owner.accountId)
                requireMetadataOwner(owner)
                write(owner, cookie)
            }
        }
    }

    /** Caller holds the account's catalog lock. Only the owned section was checked by this read. */
    private suspend fun publishQqOwnedCatalog(owner: MetadataOwner, owned: List<PlatformPlaylist>): List<PlatformPlaylist> {
        requireMetadataOwner(owner)
        val source = owner.source
        val previous = retainedCatalog(owner)
        val remaining = synchronized(metadataGuard) {
            if (metadataOwners[source] != owner) throw CancellationException("Account changed")
            val existing = playlistCache.value[source].orEmpty()
            val combined = (existing.filter { it.favorite } + owned + existing.filterNot { it.owned }).distinctBy(PlatformPlaylist::id)
            playlistCache.update { it + (source to combined) }
            playlistLoadRevisions.computeIfAbsent(source) { AtomicLong() }.incrementAndGet()
            combined
        }
        val completeCatalog = catalogRefresh.value[source]?.takeIf { it.owner == owner }?.state?.errorMessage == null
        if (previous != null && completeCatalog) playlistCatalogDiskCache.writePlatform(source, owner.accountId, remaining, previous.updatedAtMs,
            commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
        requireMetadataOwner(owner)
        return remaining
    }

    private suspend fun qqCreatePlaylist(name: String, cookie: String, owner: String): PlatformPlaylist {
        val request = qqMusicLibraryRequest(cookie, owner, QQ_PLAYLIST_BASE_WRITE, "AddPlaylist", buildJsonObject { put("dirName", name) })
        val data = qqPlaylistWriteData(sendQqWrite(request))
        // New responses put the IDs in result; older responses put them directly in data.
        val result = data["result"] as? JsonObject ?: data
        val dirId = (result.qqId("dirId") ?: result.qqId("dirid"))?.takeUnless { it == "201" }
        val tid = result.qqId("tid")
        if (dirId == null && tid == null) throw QqPlaylistWriteUnknown()
        return PlatformPlaylist(
            source = MusicSource.QQ, id = tid ?: "$QQ_DIR_PREFIX$dirId",
            name = result.qqField("dirName")?.takeIf(String::isNotBlank) ?: name,
            writable = dirId != null,
            platformData = buildMap { put("qq_owner", owner); dirId?.let { put("dirid", it) } }, owned = true,
        )
    }

    private suspend fun qqDeletePlaylist(playlist: PlatformPlaylist, cookie: String, owner: String) {
        check(playlist.source == MusicSource.QQ && playlist.owned && playlist.writable && !playlist.favorite &&
            playlist.platformData["qq_owner"] == owner) { "该 QQ 音乐歌单不能删除" }
        val dirId = qqDirectoryId(playlist)?.toLongOrNull() ?: error("QQ 音乐歌单缺少可写目录 ID，请刷新后重试")
        val request = qqMusicLibraryRequest(cookie, owner, QQ_PLAYLIST_BASE_WRITE, "DelPlaylist", buildJsonObject { put("dirId", dirId) })
        qqPlaylistWriteData(sendQqWrite(request))
    }

    private suspend fun readQqDirectoryMembership(owner: MetadataOwner, cookie: String, playlist: PlatformPlaylist, song: Song): QqDirectoryObservation {
        requireMetadataOwner(owner)
        val rows = qqOwnedPlaylistSongs(playlist, cookie, owner.accountId)
        requireMetadataOwner(owner)
        val (track, present) = readQqTrackMembership(rows, song, qqCatalog::resolveSongIdentifiers)
        requireMetadataOwner(owner)
        return QqDirectoryObservation(rows, track, present)
    }

    private suspend fun resolveQqWritablePlaylist(owner: MetadataOwner, cookie: String, selected: PlatformPlaylist): PlatformPlaylist {
        val playlist = playlistMetadata(MusicSource.QQ, selected.id)
        if (playlist.platformData["qq_owner"] == owner.accountId) return playlist
        check(playlist.platformData["qq_owner"] == null) { "QQ 歌单所属账号已更改，请刷新" }
        val directory = qqDirectoryId(playlist) ?: error("QQ 歌单缺少可核对的目录编号")
        val alternate = loadQqCreatedPlaylists(cookie, owner.accountId).findPlatformPlaylist(MusicSource.QQ, playlist.id)
        requireMetadataOwner(owner)
        return alternate?.takeIf { it.owned && it.writable && qqDirectoryId(it) == directory }
            ?: error("当前 QQ 账号尚未确认这个自建歌单，请刷新")
    }

    private fun qqSongHeart(owner: MetadataOwner, cookie: String, song: Song) = QqSongHeart(song, cookie, owner.accountId) { request ->
        requireMetadataOwner(owner)
        executeQqMusicuRead(request).also { requireMetadataOwner(owner) }
    }

    /** A response for one MID cannot replace the account's full favorites list. */
    private suspend fun publishQqFavoriteRead(
        owner: MetadataOwner, state: FavoriteStateLedger, read: FavoriteStateLedger.ReadLease, observed: QqSongHeartStatus, requestedKey: String,
    ): Boolean {
        requireMetadataOwner(owner)
        if (owner.accountId != read.accountId || !state.isCurrent(read)) throw CancellationException("Account changed")
        if (!state.acceptRead(read, observed.key, observed.liked, System.currentTimeMillis())) QqHeartIssue.STATE_CHANGED.fail()
        publishFavoriteState(MusicSource.QQ, state)
        persistFavoriteState(MusicSource.QQ, state)
        val liked = observed.confirmedFor(requestedKey, state)
        favoriteCheckedAt.mark(observed.key)
        if (requestedKey != observed.key) favoriteCheckedAt.mark(requestedKey)
        return liked
    }

    private suspend fun refreshQqLiked(song: Song): Boolean {
        val owner = metadataOwner(MusicSource.QQ)
        check(owner.accountId.isNotBlank()) { "请先登录 QQ 音乐" }
        val key = song.favoriteIdentityKey()
        restoreLiked(MusicSource.QQ)
        return favoriteReadLanes.withLock(key) {
            requireMetadataOwner(owner)
            val recent = favoriteStateLock.withLock {
                favoriteStates[MusicSource.QQ]?.takeIf { it.token().accountId == owner.accountId && favoriteCheckedAt.isRecent(key) }?.lookup(key)
            }
            if (recent != null) return@withLock recent
            withFavoriteRead(MusicSource.QQ) { lease ->
                val cookie = requireCookie(MusicSource.QQ, owner.accountId)
                val result = qqSongHeart(owner, cookie, song).status()
                favoriteStateLock.withLock {
                    publishQqFavoriteRead(owner, favoriteStates.getValue(MusicSource.QQ), checkNotNull(lease), result, key)
                }
            }
        }
    }

    private suspend fun mutateQqTrack(
        selected: PlatformPlaylist?, song: Song, desired: Boolean?, expectedOwner: String?, expectedCredentialGeneration: String? = null,
    ): Boolean {
        require(song.source == MusicSource.QQ && (selected == null || selected.source == MusicSource.QQ)) { "歌曲来源与目标歌单不一致" }
        val favorite = selected == null || selected.id == QQ_FAVORITES_ID
        val ids = song.qqSongIdentifiers()
        if (ids.id == null && ids.mid == null) {
            if (favorite) QqHeartIssue.TRACK_UNKNOWN.fail()
            error("缺少有效的 QQ 曲目标识，无法操作歌单")
        }
        val owner = metadataOwner(MusicSource.QQ)
        val account = owner.accountId
        check(account.isNotBlank()) { "请先登录 QQ 音乐" }
        check((expectedOwner == null || expectedOwner == account) &&
            (expectedCredentialGeneration.isNullOrBlank() || expectedCredentialGeneration == owner.credentialHash)) { "音乐账号已切换，请重试" }
        check(selected?.platformData?.get("qq_owner")?.let { it == account } != false) { "QQ 歌单所属账号已更改，请刷新" }
        // A number-only identity and a MID-only identity can refer to the same song.
        return favoriteWriteLanes.withLock("QQ:account:$account") {
            requireMetadataOwner(owner)
            val cookie = requireCookie(MusicSource.QQ, account)
            if (selected != null) {
                check(selected.writable && selected.owned) { "该 QQ 歌单不可编辑" }
                check(expectedOwner != null || selected.platformData["qq_owner"] == account) { "请刷新并重新选择当前 QQ 账号的歌单" }
            }
            val playlist = if (favorite) qqFavoritePlaylist(account, cachedPlaylist(MusicSource.QQ, QQ_FAVORITES_ID))
                else resolveQqWritablePlaylist(owner, cookie, checkNotNull(selected))
            val dirId = qqDirectoryId(playlist) ?: error("QQ 歌单缺少可编辑目录编号，请刷新后重试")
            check(playlist.writable && (selected == null || qqDirectoryId(selected)?.let { it == dirId } != false)) { "QQ 歌单归属已更改，请刷新" }

            if (favorite) return@withLock mutateQqSongHeart(owner, cookie, playlist, song, desired)
            suspend fun cacheObservation(observed: QqDirectoryObservation, readRevision: Long) {
                updateCachedPlaylistSongs(playlist, account, owner, confirmedDetail = playlist to observed.rows,
                    qqReadRevision = readRevision, transform = observed::reconcile)
            }

            val preflightRevision = songNetworkRevision.get()
            val before = readQqDirectoryMembership(owner, cookie, playlist, song)
            val target = qqTrackWriteTarget(before.present, desired) ?: run {
                cacheObservation(before, preflightRevision)
                requireMetadataOwner(owner)
                return@withLock before.present
            }
            val track = resolveQqWriteSong(before.track, qqCatalog::playlistWriteMetadata)
            check(qqPlaylistMembership(before.rows, track) == before.present) { "QQ 曲目标识与歌单不一致，已停止操作" }
            val request = qqTrackWriteRequest(cookie, account, playlist, track, target)
            requireMetadataOwner(owner)
            var readback: QqDirectoryObservation? = null
            var readbackRevision = preflightRevision
            try {
                confirmQqTrackWrite(target, write = {
                    submitQqTrackChange(owner, request, favorite = false)
                }, readBack = {
                    try {
                        val revision = songNetworkRevision.get()
                        readQqDirectoryMembership(owner, cookie, playlist, track).also {
                            readback = it
                            readbackRevision = revision
                        }.present
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                })
            } finally {
                withContext(NonCancellable) {
                    val actual = readback
                    if (actual != null && metadataOwnerIsCurrent(owner)) {
                        cacheObservation(actual, readbackRevision)
                        _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QQ, playlist.id))
                    }
                }
            }
            requireMetadataOwner(owner)
            target
        }
    }

    private suspend fun mutateQqSongHeart(
        owner: MetadataOwner, cookie: String, playlist: PlatformPlaylist, song: Song, desired: Boolean?,
    ): Boolean {
        val source = MusicSource.QQ
        val account = owner.accountId
        restoreLiked(source)
        val heart = qqSongHeart(owner, cookie, song)
        val before = withFavoriteRead(source) { read ->
            val status = heart.status()
            favoriteStateLock.withLock {
                publishQqFavoriteRead(owner, favoriteStates.getValue(source), checkNotNull(read), status, song.favoriteIdentityKey())
            }
        }
        val target = qqTrackWriteTarget(before, desired) ?: return before
        val track = heart.trackForWrite()
        val request = qqTrackWriteRequest(cookie, account, playlist, track, target)
        requireMetadataOwner(owner)
        val change = favoriteStateLock.withLock {
            val state = favoriteStates.getValue(source)
            check(state.token().accountId == account) { "音乐账号已切换，请重试" }
            state.beginMutation(track.favoriteIdentityKey(), target, showPending = false)
                .also { publishFavoriteState(source, state) }
        }
        var readback: QqSongHeartStatus? = null
        var readRevision = songNetworkRevision.get()
        try {
            confirmQqTrackWrite(target, unconfirmed = ::unconfirmedQqSongHeart, write = { submitQqTrackChange(owner, request, favorite = true) }, readBack = {
                try {
                    val revision = songNetworkRevision.get()
                    heart.status().also { readback = it; readRevision = revision }.liked
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (refused: QqMusicuRejected) {
                    throw refused
                } catch (http: MetadataResponseException) {
                    if (http.statusCode in 400..499) throw http
                    null
                } catch (_: Exception) {
                    null
                }
            })
        } finally {
            withContext(NonCancellable) {
                val actual = readback
                val current = favoriteStateLock.withLock {
                    val state = favoriteStates.getValue(source)
                    val sameOwner = metadataOwnerIsCurrent(owner)
                    val now = System.currentTimeMillis()
                    if (!state.finishMutation(change, sameOwner && actual?.liked == target, now) || !sameOwner) return@withLock false
                    favoriteCheckedAt.removeAll { it.startsWith("QQ:") }
                    if (actual != null) {
                        val read = state.beginRead()
                        try { state.acceptRead(read, actual.key, actual.liked, now) } finally { state.endRead(read) }
                        favoriteCheckedAt.mark(actual.key)
                    }
                    publishFavoriteState(source, state)
                    if (actual != null) persistFavoriteState(source, state)
                    true
                }
                if (current && actual != null && metadataOwnerIsCurrent(owner)) {
                    updateCachedPlaylistSongs(playlist, account, owner, qqReadRevision = readRevision) { rows ->
                        reconcileQqSongHeart(rows, track, actual.liked)
                    }
                    _playlistMutations.emit(PlatformPlaylistMutation(source, playlist.id))
                }
            }
        }
        requireMetadataOwner(owner)
        val verified = track.qqSongIdentifiers()
        if (target) dailyHearts.recordConfirmed("QQ", account, "QQ:${verified.mid}", true)
        else listOfNotNull(verified.mid, verified.id).forEach { dailyHearts.recordConfirmed("QQ", account, "QQ:$it", false) }
        return target
    }

    private suspend fun submitQqTrackChange(owner: MetadataOwner, request: Request, favorite: Boolean): QqWriteReceipt {
        requireMetadataOwner(owner)
        return try {
            val reply = sendQqWrite(request)
            if (favorite) qqSongHeartWriteReceipt(reply) else {
                qqPlaylistWriteData(reply)
                QqWriteReceipt.ACCEPTED
            }
        } catch (_: QqPlaylistWriteUnknown) {
            QqWriteReceipt.UNKNOWN
        } catch (refused: QqMusicuRejected) {
            if (favorite) throw QqMusicuRejected(refused.code, favorite = true)
            throw refused
        }
    }

    private suspend fun sendQqWrite(request: Request): JsonObject? {
        val once = request.newBuilder().tag(java.util.concurrent.atomic.AtomicBoolean::class.java, java.util.concurrent.atomic.AtomicBoolean())
        request.body?.let { once.method(request.method, albumCollectionOneShotBody(it)) }
        return try {
            qqWriteClient.newCall(once.build()).readCancellable { response ->
                when {
                    response.isSuccessful -> qqResponseJson(response.body.string())
                    response.code == 401 || response.code == 403 -> throw QqMusicuRejected(response.code.toLong())
                    else -> null
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (refused: QqMusicuRejected) {
            throw refused
        } catch (_: Exception) {
            null
        }
    }

    private fun qqResponseJson(body: String): JsonObject? {
        val text = body.trim()
        val jsonText = if (text.startsWith('{')) text else {
            val open = text.indexOf('(')
            if (open <= 0 || !text.substring(0, open).trim().matches(Regex("[a-zA-Z_$][a-zA-Z0-9_$.]*"))) return null
            val call = text.removeSuffix(";").trimEnd()
            if (!call.endsWith(')')) return null
            call.substring(open + 1, call.length - 1)
        }
        return runCatching { json.parseToJsonElement(jsonText) as? JsonObject }.getOrNull()
    }

    private suspend fun qqRead(url: String, cookie: String, referer: String = "https://y.qq.com/"): JsonObject {
        val request = Request.Builder().url(url).get().cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
            .header("Cookie", qqRequestCookie(cookie)).header("Referer", referer).build()
        return try {
            client.newCall(request).readCancellable { response ->
                if (!response.isSuccessful) throw MetadataResponseException(response.code, "QQ 歌单读取失败（HTTP ${response.code}）")
                response.body?.string()?.let(::qqResponseJson) ?: error("QQ 歌单响应格式无效，保留已有内容")
            }
        } catch (error: java.io.IOException) {
            throw java.io.IOException("QQ 歌单读取失败，请检查网络后刷新")
        }
    }

    private suspend fun loadKugouCatalogRoot(cookie: String, page: Int = 1, readOnly: Boolean = false): JsonObject {
        val auth = kugouAuth(cookie)
        val body = buildJsonObject {
            put("userid", auth.userId); put("token", auth.token); put("total_ver", 979)
            put("type", 2); put("page", page); put("pagesize", 50)
        }
        val now = System.currentTimeMillis().div(1000).toString()
        val params = linkedMapOf(
            "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
            "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token,
            "userid" to auth.userId, "plat" to "1",
            "page" to page.toString(), "pagesize" to "50",
        )
        params["signature"] = kugouAndroidSignature(params, body.toString(), auth.edition.androidSalt)
        val url = Uri.parse("https://gateway.kugou.com/v7/get_all_list").buildUpon().also { builder ->
            params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
        }.build().toString()
        val request = Request.Builder().url(url).post(body.toString().toRequestBody(JSON)).header("Cookie", kugouRequestCookie(cookie))
            .header("Content-Type", "application/json").header("x-router", "cloudlist.service.kugou.com")
            .header("User-Agent", "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi")
            .header("dfid", auth.dfid).header("clienttime", now).header("mid", auth.mid)
            .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build()
        return (if (readOnly) executeReadJson(request) else executeJson(request)).also { checkKugouApiSuccess(it, "酷狗收藏目录加载失败") }
    }

    private suspend fun loadKugouPlaylists(): List<PlatformPlaylist> {
        val cookie = requireCookie(MusicSource.KUGOU)
        val auth = kugouAuth(cookie)
        val allRows = loadAllKugouCatalogPages { page ->
            loadKugouCatalogRoot(cookie, page = page, readOnly = true)
        }
        val playlists = allRows.mapNotNull { row ->
            parseKugouPlaylistRow(
                row = row,
                ownerUserId = auth.userId,
                cloudPrefix = KUGOU_CLOUD_PREFIX,
                normalizeCover = ::normalizeArtwork,
            )
        }.distinctBy { it.id }
        val accountAvatar = refreshedSessions.value[MusicSource.KUGOU]?.avatarUrl.orEmpty()
            .ifBlank { inspectSession(MusicSource.KUGOU, cookie).avatarUrl }
        val playlistsWithSystemCovers = coroutineScope {
            playlists.map { playlist ->
                async {
                    if (playlist.platformData["is_def"]?.toIntOrNull() in setOf(1, 2)) {
                        playlist.copy(
                            artworkUrl = readAttemptOrNull {
                                kugouSystemPlaylistArtwork(playlist, cookie, accountAvatar)
                            } ?: accountAvatar.ifBlank { playlist.artworkUrl },
                        )
                    } else playlist
                }
            }.awaitAll()
        }
        val orderedPlaylists = orderKugouPlaylists(playlistsWithSystemCovers)
        val creator = orderedPlaylists.firstOrNull { it.owned && it.creatorName.isNotBlank() }?.creatorName
        if (!creator.isNullOrBlank()) {
            refreshedSessions.value[MusicSource.KUGOU]?.let { cached ->
                if (cached.nickname.isBlank()) {
                    refreshedSessions.value = refreshedSessions.value +
                        (MusicSource.KUGOU to cached.copy(nickname = creator))
                }
            }
        }
        return orderedPlaylists
    }

    /** Latest cloud-list row is the final row of the final page; empty lists use the account avatar. */
    private suspend fun kugouSystemPlaylistArtwork(
        playlist: PlatformPlaylist,
        cookie: String,
        accountAvatar: String,
    ): String {
        val fallback = accountAvatar.ifBlank { playlist.artworkUrl }
        if (playlist.trackCount <= 0) return fallback
        val listId = playlist.platformData["listid"]
            ?: playlist.platformData["account_listid"]
            ?: playlist.id.removePrefix(KUGOU_CLOUD_PREFIX).takeIf { playlist.id.startsWith(KUGOU_CLOUD_PREFIX) }
            ?: return fallback
        val auth = kugouAuth(cookie)
        val pageSize = 50

        suspend fun page(pageNumber: Int): Pair<List<JsonElement>, Int> {
            val body = buildJsonObject {
                put("listid", listId); put("userid", auth.userId); put("area_code", 1)
                put("show_relate_goods", 0); put("pagesize", pageSize); put("allplatform", 1)
                put("show_cover", 1); put("type", 0); put("token", auth.token); put("page", pageNumber)
            }
            val root = kugouAndroidPost(
                "https://gateway.kugou.com/v4/get_list_all_file",
                "cloudlist.service.kugou.com",
                body,
                cookie,
                failureMessage = "酷狗系统歌单封面加载失败",
                readOnly = true,
            )
            val data = root.obj("data")
            return data?.array("info").orEmpty() to (data?.numberOf("count", "total") ?: playlist.trackCount)
        }

        val hintedLastPage = ((playlist.trackCount + pageSize - 1) / pageSize).coerceAtLeast(1)
        val (hintedRows, total) = page(hintedLastPage)
        val actualLastPage = ((total + pageSize - 1) / pageSize).coerceAtLeast(1)
        val latestRows = if (actualLastPage == hintedLastPage) hintedRows else page(actualLastPage).first
        val latest = latestRows.lastOrNull() as? JsonObject ?: return fallback
        return kugouTrackArtwork(latest).ifBlank { fallback }
    }

    private suspend fun loadKugouPlaylistSongs(playlist: PlatformPlaylist): Pair<PlatformPlaylist, List<Song>> {
        var collectionRowCount: Int? = null
        val cookie = requireCookie(MusicSource.KUGOU)
        val songs = if (playlist.id.startsWith(KUGOU_CLOUD_PREFIX)) {
            val listId = playlist.platformData["listid"] ?: playlist.id.removePrefix(KUGOU_CLOUD_PREFIX)
            val pageSize = KUGOU_SONG_PAGE_SIZE
            val auth = kugouAuth(cookie)
            suspend fun page(pageNumber: Int): Pair<List<JsonElement>, Int> {
                val body = buildJsonObject {
                    put("listid", listId); put("userid", auth.userId); put("area_code", 1)
                    put("show_relate_goods", 1); put("pagesize", pageSize); put("allplatform", 1)
                    put("show_cover", 1); put("type", 0); put("token", auth.token); put("page", pageNumber)
                }
                val root = kugouAndroidPost(
                    "https://gateway.kugou.com/v4/get_list_all_file",
                    "cloudlist.service.kugou.com",
                    body,
                    cookie,
                    readOnly = true,
                )
                val data = root.obj("data")
                return data?.array("info").orEmpty() to (data?.numberOf("count", "total") ?: 0)
            }

            val (firstPage, total) = page(1)
            val allRows = mutableListOf<JsonElement>().apply { addAll(firstPage) }
            val firstKeys = kugouRawPageKeys(firstPage)
            if (shouldContinueKugouSongPagination(
                    cursorEnd = pageSize,
                    pageNum = 1,
                    pageSize = pageSize,
                    pageRowsSize = firstPage.size,
                    total = total,
                    previousPageKeys = emptyList(),
                    currentPageKeys = firstKeys,
                )
            ) {
                val knownLastPage = if (total > 0) {
                    ((total + pageSize - 1) / pageSize).coerceIn(1, KUGOU_SONG_MAX_PAGES)
                } else 0
                if (knownLastPage > 1) {
                    // Start the next page whenever a slot is free; a slow page must not hold up
                    // both slots. Keep the same two-request limit and original page order.
                    allRows.addAll(loadPlaylistPages(2..knownLastPage, parallelism = 2) { pageNumber ->
                        page(pageNumber).first
                    })
                } else if (knownLastPage == 0) {
                    // Older responses omit total. Walk sequentially with repeated-page protection.
                    var pageNumber = 2
                    var prevKeys = firstKeys
                    while (pageNumber <= KUGOU_SONG_MAX_PAGES) {
                        val rows = page(pageNumber).first
                        val pageKeys = kugouRawPageKeys(rows)
                        if (rows.isEmpty() || (prevKeys.isNotEmpty() && pageKeys == prevKeys)) break
                        allRows.addAll(rows)
                        val more = shouldContinueKugouSongPagination(
                            cursorEnd = pageNumber * pageSize,
                            pageNum = pageNumber,
                            pageSize = pageSize,
                            pageRowsSize = rows.size,
                            total = 0,
                            previousPageKeys = prevKeys,
                            currentPageKeys = pageKeys,
                        )
                        prevKeys = pageKeys
                        if (!more) break
                        pageNumber++
                    }
                }
            }
            val rawListIdForRows = playlist.platformData["listid"]?.takeIf(String::isNotBlank)
                ?: kugouListId(playlist.id)
            kugouDisplayOrder(
                allRows.mapNotNull { (it as? JsonObject)?.let { row -> kugouSong(row, fileIdListId = rawListIdForRows) } },
            )
        } else {
            val specialId = playlist.platformData["global_collection_id"]
                ?: playlist.platformData["specialid"] ?: playlist.id
            if (specialId.startsWith("collection_")) {
                // A collection identity is not a numeric legacy specialid. Keep the full ID.
                val auth = kugouAuth(cookie)
                val rows = mutableListOf<JsonElement>()
                val pageSize = KUGOU_SONG_PAGE_SIZE
                var begin = 0
                var pageNum = 0
                var prevKeys = emptyList<String>()
                while (true) {
                    pageNum++
                    val now = (System.currentTimeMillis() / 1000).toString()
                    val params = linkedMapOf(
                        "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
                        "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token, "userid" to auth.userId,
                        "area_code" to "1", "begin_idx" to begin.toString(), "plat" to "1", "type" to "1",
                        "mode" to "1", "personal_switch" to "1", "extend_fields" to "abtags,hot_cmt,popularization",
                        "pagesize" to pageSize.toString(), "global_collection_id" to specialId,
                    )
                    params["signature"] = kugouAndroidSignature(params, "", auth.edition.androidSalt)
                    val url = Uri.parse("https://gateway.kugou.com/pubsongs/v2/get_other_list_file_nofilt")
                        .buildUpon().apply { params.forEach { (key, value) -> appendQueryParameter(key, value) } }
                        .build().toString()
                    val root = executeKugouReadJson(Request.Builder().url(url).get()
                        .header("Cookie", kugouRequestCookie(cookie)).header("User-Agent", KUGOU_ANDROID_UA)
                        .header("mid", auth.mid).header("dfid", auth.dfid).header("clienttime", now)
                        .build(), "酷狗收藏歌单加载失败")
                        .also { checkKugouApiSuccess(it, "酷狗收藏歌单加载失败") }
                    val data = root.obj("data") ?: error("酷狗收藏歌单返回格式无效")
                    val page = data.array("songs") ?: error("酷狗收藏歌单返回格式无效")
                    val pageKeys = kugouRawPageKeys(page)
                    if (page.isEmpty() || (prevKeys.isNotEmpty() && pageKeys == prevKeys)) break
                    rows.addAll(page)
                    begin += page.size
                    val total = data.numberOf("count", "total")
                    val more = shouldContinueKugouSongPagination(
                        cursorEnd = begin,
                        pageNum = pageNum,
                        pageSize = pageSize,
                        pageRowsSize = page.size,
                        total = total,
                        previousPageKeys = prevKeys,
                        currentPageKeys = pageKeys,
                    )
                    prevKeys = pageKeys
                    if (!more) break
                }
                collectionRowCount = rows.size
                rows.mapNotNull { (it as? JsonObject)?.let(::kugouSong) }
            } else if (specialId.startsWith("gcid_")) {
                val request = Request.Builder().url("https://www.kugou.com/songlist/$specialId/").get()
                    .header("Cookie", kugouRequestCookie(cookie)).header("Referer", "https://www.kugou.com/").build()
                val html = client.newCall(request).readCancellable { response ->
                    check(response.isSuccessful) { "酷狗收藏歌单 HTTP ${response.code}" }
                    response.body?.string().orEmpty()
                }
                val payload = Regex(
                    "window\\.\\\$output\\s*=\\s*(\\{.*?})\\s*;\\s*</script>",
                    setOf(RegexOption.DOT_MATCHES_ALL),
                ).find(html)?.groupValues?.getOrNull(1) ?: error("酷狗收藏歌单内容不可用")
                (json.parseToJsonElement(payload) as? JsonObject)?.obj("info")?.array("songs")
                    .orEmpty().mapNotNull { (it as? JsonObject)?.let(::kugouSong) }
            } else {
                val pageSize = KUGOU_SONG_PAGE_SIZE
                val allRows = mutableListOf<JsonElement>()
                var prevKeys = emptyList<String>()
                var effectivePageSize = pageSize
                for (pageNumber in 1..KUGOU_SONG_MAX_PAGES) {
                    val url = Uri.parse("https://gateway.kugou.com/api/v3/special/song").buildUpon()
                        .appendQueryParameter("specialid", specialId)
                        .appendQueryParameter("page", pageNumber.toString())
                        .appendQueryParameter("pagesize", pageSize.toString())
                        .appendQueryParameter("version", "9108")
                        .appendQueryParameter("area_code", "1").build().toString()
                    val root = executeKugouReadJson(Request.Builder().url(url).get()
                        .header("Cookie", kugouRequestCookie(cookie)).header("Referer", "https://www.kugou.com/")
                        .header("x-router", "mobilecdn.kugou.com").build(), "酷狗收藏歌单加载失败")
                        .also { check(it.numberOf("status") == 1) { "酷狗收藏歌单暂时不可用，请重试" } }
                    val data = root.obj("data")
                    val pageRows = data?.array("info").orEmpty()
                    val pageKeys = kugouRawPageKeys(pageRows)
                    if (pageRows.isEmpty() || (prevKeys.isNotEmpty() && pageKeys == prevKeys)) break
                    allRows.addAll(pageRows)
                    val total = data?.numberOf("total", "count") ?: 0
                    // Kugou's legacy endpoint may cap pagesize server-side (e.g. 100 even when 300 is requested).
                    if (pageNumber == 1 && total > pageRows.size && pageRows.size < effectivePageSize) {
                        effectivePageSize = pageRows.size
                    }
                    val more = shouldContinueKugouSongPagination(
                        cursorEnd = allRows.size,
                        pageNum = pageNumber,
                        pageSize = effectivePageSize,
                        pageRowsSize = pageRows.size,
                        total = total,
                        previousPageKeys = prevKeys,
                        currentPageKeys = pageKeys,
                    )
                    prevKeys = pageKeys
                    if (!more) break
                }
                allRows.mapNotNull { (it as? JsonObject)?.let(::kugouSong) }
            }
        }
        // 云端歌单允许相同歌曲出现多次。这里必须保留服务端条目与顺序，
        // 否则模块数量会与详情不一致（实测“我喜欢”曾从 662 被去重成 661）。
        val unavailable = ((collectionRowCount ?: songs.size) - songs.size).coerceAtLeast(0)
        return playlist.copy(trackCount = collectionRowCount ?: songs.size,
            platformData = playlist.platformData + ("unavailable_track_count" to unavailable.toString())) to songs
    }

    private fun kugouSong(item: JsonObject, fileIdListId: String? = null): Song? {
        val catalog = parseKugouCatalogReferences(item)
        val albumInfo = item.obj("albuminfo")
        val hashes = kugouResourceData(item)
        val hash = hashes.values.firstOrNull() ?: return null
        val filename = item.firstText("name", "filename", "file_name", "songname", "song_name").orEmpty()
        val singerNames = item.array("singerinfo")?.mapNotNull { (it as? JsonObject)?.text("name") }.orEmpty()
        var artist = singerNames.joinToString("/").ifBlank { item.firstText("singername", "author_name").orEmpty() }
        var title = item.firstText("songname", "song_name").orEmpty()
        if (title.isBlank()) {
            val split = filename.split(" - ", limit = 2)
            if (split.size == 2) {
                if (artist.isBlank()) artist = split[0].trim()
                title = split[1].trim()
            } else title = filename
        }
        title = stripAudioFileExtension(title)
        val albumId = item.firstText("album_id", "AlbumID") ?: albumInfo?.firstText("id").orEmpty()
        val albumAudioId = item.firstText(
            "mixsongid", "MixSongID", "AlbumAudioID", "album_audio_id", "audio_id", "Audioid", "EMixSongID",
        ).orEmpty()
        val rawDuration = item.firstLong("timelen", "duration", "timeLength", "time_length", "time_len") ?: 0L
        val durationMs = if (rawDuration > 10_000L) rawDuration else rawDuration * 1_000L
        val artwork = kugouTrackArtwork(item)
        // Kugou's account-playlist endpoints are inconsistent: some expose
        // media_privilege while others use privilege/fee or an explicit VIP flag.
        // Normalize them once so the UI does not depend on the endpoint shape.
        val mediaPrivilege = item.firstLong("media_privilege", "MediaPrivilege", "privilege", "Privilege")
        val fee = item.firstLong("fee", "Fee") ?: 0L
        val explicitVip = item.firstText(
            "vip_required", "vipRequired", "need_vip", "needVip", "only_vip_playable", "onlyVipPlayable",
        )?.lowercase() in setOf("1", "true", "yes", "vip", "svip")
        val requiresVip = (mediaPrivilege ?: 0L) >= 8L || fee > 0L || explicitVip
        return Song(
            id = item.firstLong("mixsongid", "MixSongID", "EMixSongID", "album_audio_id", "audio_id", "Audioid")
                ?: stablePlatformId("KUGOU:$hash"),
            title = title, artist = artist,
            album = item.firstText("album_name", "AlbumName", "remark") ?: albumInfo?.text("name").orEmpty(),
            albumId = albumId.toLongOrNull() ?: stablePlatformId("KUGOU_ALBUM:$albumId"),
            durationMs = durationMs, path = null, dateAddedSec = 0, track = 0,
            source = MusicSource.KUGOU, remoteId = hash, remoteArtworkUrl = artwork,
            catalogArtists = catalog.artists,
            catalogAlbum = catalog.album,
            platformData = buildMap {
                putAll(hashes); put("album_id", albumId); put("album_audio_id", albumAudioId)
                item.firstText("fileid", "file_id")?.let { fid ->
                    put("fileid", fid)
                    if (!fileIdListId.isNullOrBlank()) put("fileid_listid", fileIdListId)
                }
                mediaPrivilege?.let {
                    put("media_privilege", it.toString())
                    put("privilege", it.toString())
                }
                if (requiresVip) put("requires_vip", "1")
            },
        )
    }

    private fun kugouTrackArtwork(item: JsonObject): String {
        val trans = item.obj("trans_param")
        val albumInfo = item.obj("albuminfo")
        return normalizeArtwork(
            item.firstText("cover", "imgurl", "image", "album_img", "album_imgurl")
                ?: trans?.text("union_cover")
                ?: albumInfo?.firstText("pic", "cover", "imgurl"),
        )
    }

    private suspend fun kugouVipInfo(cookie: String): JsonObject {
        runCatching {
            val auth = kugouAuth(cookie)
            val now = System.currentTimeMillis().div(1000).toString()
            val params = linkedMapOf(
                "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
                "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token,
                "userid" to auth.userId, "busi_type" to "concept",
            )
            params["signature"] = kugouAndroidSignature(params, "", auth.edition.androidSalt)
            val url = Uri.parse("https://kugouvip.kugou.com/v1/get_union_vip").buildUpon().also { builder ->
                params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
            }.build().toString()
            executeJson(
                Request.Builder().url(url).get().header("Cookie", kugouRequestCookie(cookie))
                    .header("User-Agent", KUGOU_ANDROID_UA).header("dfid", auth.dfid)
                    .header("clienttime", now).header("mid", auth.mid).header("kg-rc", "1")
                    .header("kg-thash", "5d816a0").header("kg-rec", "1")
                    .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build(),
            )
        }.getOrNull()?.let { root ->
            if (kugouVipState(root, KugouClientEdition.fromCookie(cookie)).first) return root
        }
        return executeJson(
            Request.Builder().url("https://vip.kugou.com/recharge/roleinfo").get()
                .header("Cookie", kugouRequestCookie(cookie)).header("Accept", "*/*")
                .header("Referer", "https://www.kugou.com/").header("User-Agent", KUGOU_PC_UA)
                .build(),
        )
    }

    /** first=状态可验证，second=当前为 VIP。 */
    private fun kugouVipState(root: JsonObject, edition: KugouClientEdition): Pair<Boolean, Boolean> {
        val errorCode = root.firstLong("error_code")
        val legacyKnown = root.firstLong("errno") == 0L && errorCode == 0L
        val mobileKnown = root.firstLong("status") in setOf(1L, 200L) && (errorCode == null || errorCode == 0L)
        val known = legacyKnown || mobileKnown
        if (!known) return false to false
        val legacyVip = legacyKnown &&
            (root.firstLong("vipRemains") ?: 0L) > 0L &&
            (root.firstLong("isExpiredMember") ?: 1L) == 0L &&
            (root.firstLong("role") ?: 0L) != 0L
        if (edition == KugouClientEdition.STANDARD && mobileKnown) {
            val data = root["data"] as? JsonObject
            val flag = data?.firstText("is_vip") ?: root.firstText("is_vip")
            return (flag != null) to (flag in setOf("1", "true"))
        }
        val data = root["data"] as? JsonObject
        val busiVip = data?.array("busi_vip")
        if (busiVip != null) {
            // Concept union_vip returns historical expired busi_vip entries carrying vip_type=6 with
            // is_vip=0. Only count entries that are explicitly active (is_vip == 1).
            val anyActiveBusi = busiVip.any { entry ->
                val obj = entry as? JsonObject ?: return@any false
                obj.firstLong("is_vip") == 1L || obj.firstText("is_vip")?.equals("true", ignoreCase = true) == true
            }
            val topIsVip = data.firstLong("is_vip") == 1L || root.firstLong("is_vip") == 1L
            return true to (legacyVip || topIsVip || anyActiveBusi)
        }
        val mobileValue = findMaxLong(root, setOf(
            "vip_type", "vipType", "viptype", "is_vip", "svip", "vip", "vip_level",
            "music_vip_level", "union_vip_type",
        )) ?: 0L
        val mobileFlag = findText(root, setOf("isVip", "is_vip", "vipFlag", "vipflag"))?.lowercase()
        return true to (legacyVip || mobileValue > 0L || mobileFlag in setOf("true", "yes"))
    }

    private suspend fun kugouAndroidPost(
        endpoint: String,
        router: String?,
        body: JsonObject,
        cookie: String,
        extraParams: Map<String, String> = emptyMap(),
        failureMessage: String = "酷狗请求失败",
        extraHeaders: Map<String, String> = emptyMap(),
        requestClient: OkHttpClient = client,
        readOnly: Boolean = false,
    ): JsonObject {
        val auth = kugouAuth(cookie)
        val now = System.currentTimeMillis().div(1000).toString()
        val params = linkedMapOf(
            "dfid" to auth.dfid, "mid" to auth.mid, "uuid" to "-", "appid" to auth.edition.appId,
            "clientver" to auth.edition.clientVersion, "clienttime" to now, "token" to auth.token, "userid" to auth.userId,
        )
        params.putAll(extraParams)
        params["signature"] = kugouAndroidSignature(params, body.toString(), auth.edition.androidSalt)
        val url = Uri.parse(endpoint).buildUpon().also { builder ->
            params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
        }.build().toString()
        val rawBody = body.toString().toRequestBody(JSON)
        val request = Request.Builder().url(url).post(if (requestClient === albumCollectionWriteClient)
            albumCollectionOneShotBody(rawBody) else rawBody)
            .header("Cookie", kugouRequestCookie(cookie)).header("Content-Type", "application/json")
            .header("User-Agent", KUGOU_ANDROID_UA).header("dfid", auth.dfid)
            .header("clienttime", now).header("mid", auth.mid).header("kg-rc", "1")
            .header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
            .apply {
                router?.let { header("x-router", it) }
                extraHeaders.forEach { (key, value) -> header(key, value) }
            }.build()
        val result = if (readOnly) executeKugouReadJson(request, failureMessage, requestClient)
            else executeKugouJson(request, failureMessage, requestClient)
        return result.also { checkKugouApiSuccess(it, failureMessage) }
    }

    private suspend fun kugouCreatePlaylist(name: String, cookie: String): PlatformPlaylist? {
        val auth = kugouAuth(cookie)
        val body = buildJsonObject {
            put("userid", auth.userId)
            put("token", auth.token)
            put("total_ver", 0)
            put("name", name)
            put("type", 0)
            put("source", 1)
            put("is_pri", 0)
            put("list_create_gid", "")
            put("from_shupinmv", 0)
        }
        val response = kugouAndroidPost(
            endpoint = "https://gateway.kugou.com/cloudlist.service/v5/add_list",
            router = null,
            body = body,
            cookie = cookie,
            extraParams = mapOf(
                "last_time" to System.currentTimeMillis().div(1000).toString(),
                "last_area" to "gztx",
            ),
            failureMessage = "酷狗歌单创建失败",
        )
        val listId = findLong(response, setOf("listid", "list_id", "listId"))
            ?.takeIf { it > 0L }
            ?: return null
        return PlatformPlaylist(
            source = MusicSource.KUGOU,
            id = "$KUGOU_CLOUD_PREFIX$listId",
            name = findText(response, setOf("name", "listname"))?.ifBlank { name } ?: name,
            writable = true,
            platformData = mapOf("listid" to listId.toString()),
            owned = true,
        )
    }

    private data class KugouPlaylistCiphertext(
        val seed: String,
        val encodedBody: String,
    )

    private suspend fun kugouDeletePlaylist(playlist: PlatformPlaylist, cookie: String) {
        check(
            playlist.source == MusicSource.KUGOU && playlist.owned &&
                playlist.writable && !playlist.favorite,
        ) { "该酷狗音乐歌单不能删除" }
        val listId = (playlist.platformData["listid"]
            ?: playlist.id.removePrefix(KUGOU_CLOUD_PREFIX)
                .takeIf { playlist.id.startsWith(KUGOU_CLOUD_PREFIX) })
            ?.toLongOrNull()?.takeIf { it > 0L }
            ?: error("酷狗音乐歌单缺少可写 listid，请刷新后重试")
        deleteKugouCloudList(listId, cookie)
    }

    /** The listid is from this account's actual catalogue; it is never an album id. */
    private suspend fun deleteKugouCloudList(listId: Long, cookie: String, albumCollection: Boolean = false) {
        val auth = kugouAuth(cookie)
        val plainBody = buildJsonObject {
            put("listid", listId)
            put("total_ver", 0)
            put("type", 1)
        }.toString()
        val encrypted = kugouPlaylistEncrypt(plainBody)
        val rsaPayload = buildJsonObject {
            put("aes", encrypted.seed)
            put("uid", auth.userId)
            put("token", auth.token)
        }.toString()
        val rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.ENCRYPT_MODE, KUGOU_DELETE_PUBLIC_KEY)
        }.doFinal(rsaPayload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it.toInt() and 0xff) }

        val now = System.currentTimeMillis().div(1000).toString()
        val params = linkedMapOf(
            "dfid" to auth.dfid,
            "mid" to auth.mid,
            "uuid" to "-",
            "appid" to auth.edition.appId,
            "clientver" to auth.edition.clientVersion,
            "clienttime" to now,
            "token" to auth.token,
            "userid" to auth.userId,
            "key" to md5(auth.edition.appId + auth.edition.androidSalt + auth.edition.clientVersion + now),
            "last_area" to "gztx",
            "last_time" to now,
            "p" to rsa,
        )
        params["signature"] = kugouAndroidSignature(
            params = params,
            body = encrypted.encodedBody,
            salt = auth.edition.androidSalt,
        )
        val url = Uri.parse("https://gateway.kugou.com/v2/delete_list").buildUpon().also { builder ->
            params.forEach { (key, value) -> builder.appendQueryParameter(key, value) }
        }.build().toString()
        val request = Request.Builder().url(url)
            .post(if (albumCollection) albumCollectionOneShotBody(encrypted.encodedBody.toRequestBody(FORM_TEXT))
                else encrypted.encodedBody.toRequestBody(FORM_TEXT))
            .header("Cookie", kugouRequestCookie(cookie))
            .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            .header("x-router", "cloudlist.service.kugou.com")
            .header("User-Agent", KUGOU_ANDROID_UA)
            .header("dfid", auth.dfid)
            .header("clienttime", now)
            .header("mid", auth.mid)
            .header("kg-rc", "1")
            .header("kg-thash", "5d816a0")
            .header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
            .build()
        val response = executeKugouPlaylistDelete(request, encrypted.seed,
            if (albumCollection) albumCollectionWriteClient else client)
        if (albumCollection) requireKugouAlbumMutationAck(response)
        else checkKugouApiSuccess(response, "酷狗歌单删除失败")
    }

    private fun kugouPlaylistEncrypt(plainText: String): KugouPlaylistCiphertext {
        val seed = buildString(6) {
            repeat(6) { append(('a'.code + KUGOU_DELETE_RANDOM.nextInt(26)).toChar()) }
        }
        val digest = md5(seed)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(digest.substring(0, 16).toByteArray(Charsets.UTF_8), "AES"),
                IvParameterSpec(digest.substring(16, 32).toByteArray(Charsets.UTF_8)),
            )
        }
        return KugouPlaylistCiphertext(
            seed = seed,
            encodedBody = Base64.getEncoder().encodeToString(cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))),
        )
    }

    private suspend fun executeKugouPlaylistDelete(
        request: Request,
        seed: String,
        requestClient: OkHttpClient = client,
    ): JsonObject = withContext(Dispatchers.IO) {
        requestClient.newCall(request).execute().use { response ->
            val encrypted = response.body?.bytes() ?: byteArrayOf()
            check(response.isSuccessful) { "酷狗歌单删除失败（HTTP ${response.code}）" }
            val ssaCode = response.header("ssa-code")
            check(ssaCode.isNullOrBlank()) {
                "酷狗歌单删除失败：酷狗要求安全验证，请重新登录酷狗后重试"
            }
            check(encrypted.isNotEmpty()) { "酷狗歌单删除失败：酷狗未返回结果" }
            val digest = md5(seed)
            val decoded = runCatching {
                Cipher.getInstance("AES/CBC/PKCS5Padding").run {
                    init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(digest.substring(0, 16).toByteArray(Charsets.UTF_8), "AES"),
                        IvParameterSpec(digest.substring(16, 32).toByteArray(Charsets.UTF_8)),
                    )
                    String(doFinal(encrypted), Charsets.UTF_8)
                }
            }.getOrElse { error("酷狗歌单删除失败：酷狗返回格式无效") }
            runCatching { json.parseToJsonElement(decoded) as? JsonObject }
                .getOrNull()
                ?: error("酷狗歌单删除失败：酷狗返回格式无效")
        }
    }

    private suspend fun kugouSetLiked(song: Song, liked: Boolean, cookie: String): String {
        val favorite = cachedPlaylists(MusicSource.KUGOU).firstOrNull { it.favorite }
            ?: loadPlaylists(MusicSource.KUGOU).firstOrNull { it.favorite }
            ?: error("未找到酷狗“我喜欢”歌单（is_def=2）")
        check(session(MusicSource.KUGOU).first()?.userId == inspectSession(MusicSource.KUGOU, cookie).userId) {
            "音乐账号已切换，请重试"
        }
        return if (liked) kugouAdd(favorite, song, cookie)
        else {
            val auth = kugouAuth(cookie)
            val rawListId = favorite.platformData["listid"].orEmpty()
            check(rawListId.isNotBlank()) { "酷狗我喜欢缺少当前账号的可写 listid，未执行删除" }
            check(rawListId.all(Char::isDigit)) { "酷狗“我喜欢”歌单 ID 无效：$rawListId" }
            val scopedFileId = song.platformData["fileid"]?.takeIf {
                song.platformData["fileid_listid"] == rawListId
            }
            val fileId = scopedFileId
                ?: kugouFindFileId(favorite.id, song.remoteId.orEmpty(), cookie)
                ?: error("酷狗收藏歌单中未找到该歌曲，未执行删除")
            val numericFileId = fileId.toLongOrNull() ?: error("酷狗歌曲文件 ID 无效：$fileId")
            val body = buildJsonObject {
                put("listid", rawListId); put("userid", auth.userId)
                put("token", auth.token); put("type", 0); put("list_ver", 0)
                put("data", buildJsonArray { add(buildJsonObject { put("fileid", numericFileId) }) })
            }
            val response = kugouAndroidPost(
                    "https://gateway.kugou.com/v4/delete_songs",
                    "cloudlist.service.kugou.com",
                    body,
                    cookie,
                    failureMessage = "酷狗取消喜欢失败",
                )
            kugouResponseSummary(response).also {
                Log.i("KugouCloudWrite", "unlike list=…${rawListId.takeLast(6)} android-lite $it")
            }
        }
    }

    private suspend fun kugouFindFileId(listId: String, targetHash: String, cookie: String): String? {
        val auth = kugouAuth(cookie)
        val rawListId = kugouListId(listId)
        check(rawListId.all(Char::isDigit)) { "酷狗歌单 ID 无效：$rawListId" }
        suspend fun page(page: Int): Pair<JsonArray, Int> {
            val body = buildJsonObject {
                put("listid", rawListId); put("userid", auth.userId)
                put("area_code", 1); put("pagesize", 50); put("page", page); put("type", 0)
                put("token", auth.token); put("allplatform", 1); put("show_cover", 1)
            }
            val root = kugouAndroidPost(
                "https://gateway.kugou.com/v4/get_list_all_file",
                "cloudlist.service.kugou.com",
                body,
                cookie,
                failureMessage = "酷狗歌单回读失败",
            )
            val rows = root.obj("data")?.let { findFirstArray(it, setOf("info", "songs", "file")) }
                ?: findFirstArray(root, setOf("info", "songs", "file"))
            val total = root.obj("data")?.numberOf("count", "total") ?: 0
            return rows to total
        }
        val (firstRows, total) = page(1)
        val lastPage = ((total.coerceAtLeast(firstRows.size) + 49) / 50).coerceAtLeast(1)
        val pageOrder = buildList {
            for (value in lastPage downTo 1) add(value)
        }
        for (pageNumber in pageOrder) {
            val rows = if (pageNumber == 1) firstRows else page(pageNumber).first
            rows.forEach { raw ->
                val item = raw as? JsonObject ?: return@forEach
                val trans = item.obj("trans_param")
                val hashes = listOfNotNull(
                    item.text("hash"), item.text("filehash"), item.text("FileHash"),
                    item.text("SQFileHash"), item.text("HQFileHash"), item.text("ResFileHash"),
                    trans?.text("ogg_320_hash"), trans?.text("ogg_128_hash"),
                )
                if (hashes.any { it.equals(targetHash, ignoreCase = true) }) {
                    return item.text("fileid") ?: item.text("file_id") ?: item.text("id")
                }
            }
        }
        return null
    }

    private suspend fun kugouAdd(playlist: PlatformPlaylist, song: Song, cookieOverride: String? = null): String {
        val cookie = cookieOverride ?: requireCookie(MusicSource.KUGOU)
        val auth = kugouAuth(cookie)
        val rawListId = playlist.platformData["listid"].orEmpty()
        check(rawListId.isNotBlank()) { "酷狗歌单缺少当前账号的可写 listid，未执行添加" }
        check(rawListId.all(Char::isDigit)) { "酷狗歌单 ID 无效：$rawListId" }
        val writeHash = song.platformData["hash"] ?: song.platformData["file_hash"] ?: song.remoteId.orEmpty()
        check(writeHash.length == 32) { "酷狗歌曲缺少有效 Hash，未执行添加" }
        val albumId = song.platformData["album_id"]?.toLongOrNull() ?: 0L
        val mixSongId = song.platformData["album_audio_id"]?.toLongOrNull() ?: 0L
        val resource = buildJsonObject {
            put("number", 1); put("name", song.title); put("hash", writeHash.lowercase())
            put("size", 0); put("sort", 0); put("timelen", song.durationMs)
            put("bitrate", 0); put("album_id", albumId); put("mixsongid", mixSongId)
        }
        val body = buildJsonObject {
            put("userid", auth.userId); put("token", auth.token); put("listid", rawListId)
            put("list_ver", 0); put("type", 0); put("slow_upload", 1); put("scene", "false;null")
            put("data", buildJsonArray { add(resource) })
        }
        val response = kugouAndroidPost(
            "https://gateway.kugou.com/cloudlist.service/v6/add_song",
            null,
            body,
            cookie,
            extraParams = mapOf(
                "last_time" to System.currentTimeMillis().div(1000).toString(),
                "last_area" to "gztx",
            ),
            failureMessage = "酷狗歌单添加失败",
        )
        return kugouResponseSummary(response).also {
            Log.i("KugouCloudWrite", "add list=…${rawListId.takeLast(6)} android-lite $it")
        }
    }

    private data class KugouRemoval(val fileId: String, val responseSummary: String)

    private suspend fun kugouRemove(playlist: PlatformPlaylist, song: Song, cookieOverride: String? = null): KugouRemoval {
        val cookie = cookieOverride ?: requireCookie(MusicSource.KUGOU)
        val auth = kugouAuth(cookie)
        val rawListId = playlist.platformData["listid"].orEmpty()
        check(rawListId.isNotBlank()) { "酷狗歌单缺少当前账号的可写 listid，未执行删除" }
        check(rawListId.all(Char::isDigit)) { "酷狗歌单 ID 无效：$rawListId" }
        val scopedFileId = song.platformData["fileid"]?.takeIf {
            song.platformData["fileid_listid"] == rawListId
        }
        val fileId = scopedFileId
            ?: kugouFindFileId(playlist.id, song.remoteId.orEmpty(), cookie)
            ?: error("酷狗歌单中未找到该歌曲，未执行删除")
        val numericFileId = fileId.toLongOrNull() ?: error("酷狗歌曲文件 ID 无效：$fileId")
        val body = buildJsonObject {
            put("listid", rawListId); put("userid", auth.userId)
            put("token", auth.token); put("type", 0); put("list_ver", 0)
            put("data", buildJsonArray { add(buildJsonObject { put("fileid", numericFileId) }) })
        }
        val response = kugouAndroidPost(
            "https://gateway.kugou.com/v4/delete_songs",
            "cloudlist.service.kugou.com",
            body,
            cookie,
            failureMessage = "酷狗歌单删除失败",
        )
        val summary = kugouResponseSummary(response)
        Log.i("KugouCloudWrite", "remove list=…${rawListId.takeLast(6)} android-lite $summary")
        return KugouRemoval(fileId, summary)
    }

    private fun kugouListId(value: String): String {
        val raw = value.removePrefix(KUGOU_CLOUD_PREFIX)
        return parseKugouCloudListId(raw).ifBlank { raw }
    }

    private suspend fun qishuiLibraryPage(login: QishuiLogin, path: String, query: Map<String, String>,
        itemTypes: List<String> = emptyList()): JsonObject {
        requireQishuiLogin(login)
        return qishuiGet(path, query, login.cookie, itemTypes).also { requireQishuiLogin(login) }
    }

    /**
     * Reads Qishui's mixed collection list; falls back to the non-PC `/luna/me/collection/mixed`
     * endpoint when `/luna/pc/me/collection/mixed` returns an empty envelope on page 0.
     */
    private suspend fun qishuiMixedCollectionPage(
        login: QishuiLogin,
        cursor: String,
        itemTypes: List<String>,
    ): JsonObject {
        val pcRoot = qishuiLibraryPage(
            login,
            "/luna/pc/me/collection/mixed",
            mapOf("aid" to "386088", "cursor" to cursor, "count" to "50"),
            itemTypes,
        )
        val pcData = (pcRoot["data"] as? JsonObject) ?: pcRoot
        val pcItems = pcData["mixed_collections"] as? JsonArray
        if (cursor.isNotEmpty() || (pcItems != null && pcItems.isNotEmpty())) return pcRoot
        return runCatching {
            qishuiLibraryPage(
                login,
                "/luna/me/collection/mixed",
                mapOf(
                    "aid" to "386088",
                    "app_name" to "luna_pc",
                    "version_name" to "3.7.0",
                    "version_code" to "30070000",
                    "cursor" to cursor,
                    "count" to "50",
                ),
                itemTypes,
            )
        }.getOrElse { pcRoot }
    }

    private fun qishuiPlaylistReader(login: QishuiLogin) = QishuiAccountPlaylists(login.session.userId, login.session.credentialGeneration) { path, query ->
        qishuiLibraryPage(login, path, query)
    }

    private suspend fun qishuiLikedDetail(login: QishuiLogin): PlatformPlaylist {
        val owner = qishuiMetadataOwner(login)
        val cached = retainedCatalog(owner)?.takeIf { it.isFresh() }?.value.orEmpty()
        val directoryStatus = catalogRefresh.value[owner.source]?.takeIf { it.owner == owner }?.state
        val prior = cached.confirmedQishuiHeartPlaylist(owner.accountId)?.takeIf {
            directoryStatus?.errorMessage == null && it.belongsToQishuiLibrary(owner.accountId, owner.credentialHash)
        }
        val liked = prior ?: qishuiLikedPlaylist(loadPlaylists(owner.source, forceRefresh = true, allowStaleOnFailure = false), owner.accountId)
        // Only songs observed by this network read may establish current heart membership.
        return qishuiPlaylistReader(login).detail(liked.copy(qishuiTracks = null))
    }

    private suspend fun qishuiMetadataOwner(login: QishuiLogin): MetadataOwner {
        val owner = metadataOwner(MusicSource.QISHUI)
        if (owner.accountId != login.session.userId || owner.credentialHash != login.session.credentialGeneration) {
            throw CancellationException("汽水账号已切换")
        }
        return owner
    }

    private fun qishuiCollectionFor(owner: MetadataOwner): QishuiLibraryCollectionState = qishuiCollectionState.value.takeIf {
        it.accountId == owner.accountId && it.generation == owner.credentialHash
    } ?: QishuiLibraryCollectionState(owner.accountId, owner.credentialHash)

    internal suspend fun restoreQishuiLibraryCollection() {
        val login = captureQishuiLogin()?.takeIf { validQishuiId(it.session.userId) } ?: return
        restoreQishuiLibraryCollection(qishuiMetadataOwner(login))
    }

    private suspend fun restoreQishuiLibraryCollection(owner: MetadataOwner) {
        if (qishuiCollectionFor(owner).refresh.updatedAtMs != null) return
        val disk = qishuiCollectionFiles.read(owner.source.name, owner.accountId, "mixed", QishuiLibraryCollection.serializer(),
            decodeValueDirectly = true) ?: return
        if (disk.value.rows.any { row -> row.source != owner.source || row.platformData[QISHUI_DIRECTORY_OWNER] != owner.accountId ||
                !validQishuiId(row.id) || row.name.isBlank() || row.trackCount < -1 || row.qishuiTracks.orEmpty().any {
                    it.source != owner.source || it.remoteId?.let(::validQishuiId) != true
                } }) return
        requireMetadataOwner(owner)
        val rows = disk.value.rows.map { it.bindQishuiDirectory(owner.credentialHash, owner.accountId) }
        commitMetadata(owner, {
            val current = qishuiCollectionFor(owner)
            if (current.refresh.updatedAtMs == null) qishuiCollectionState.value = current.copy(rows = rows,
                sectionWarnings = if (current.refresh.errorMessage == null) disk.value.sectionWarnings else current.sectionWarnings,
                refresh = current.refresh.copy(updatedAtMs = disk.updatedAtMs, isCached = true, errorMessage = current.refresh.errorMessage ?: disk.value.warning))
        })
    }

    internal suspend fun loadQishuiLibraryCollection(forceRefresh: Boolean = false): List<PlatformPlaylist> = withContext(Dispatchers.IO) {
        val login = identifiedQishuiLibraryLogin()
        val owner = qishuiMetadataOwner(login)
        restoreQishuiLibraryCollection(owner)
        val cached = qishuiCollectionFor(owner)
        if (!forceRefresh && !cached.refresh.isCached && cached.refresh.errorMessage == null &&
            cached.refresh.updatedAtMs?.let { MetadataSnapshot(Unit, it).isFresh() } == true) {
            requireMetadataOwner(owner)
            return@withContext cached.rows
        }
        qishuiCollectionReads.read(owner) {
            // Serialize likes detail and mutations for the same account generation.
            val checks = QishuiFavoriteChecks(favoriteCheckedAt, owner.credentialHash)
            favoriteWriteLanes.withLock(checks.collectionKey) {
                requireMetadataOwner(owner)
                val before = qishuiCollectionFor(owner)
                commitMetadata(owner, { qishuiCollectionState.value = before.copy(refresh = before.refresh.copy(isRefreshing = true)) })
                try {
                    withQishuiFavorites(login) { }
                    val fetched = withFavoriteRead(MusicSource.QISHUI) { lease ->
                        val collection = readQishuiAccountCollections(owner.accountId,
                            loadMixed = { cursor -> qishuiMixedCollectionPage(login, cursor, listOf("album", "playlist")) },
                            loadArtists = { cursor ->
                                qishuiLibraryPage(
                                    login,
                                    "/luna/me/collection/artist",
                                    mapOf(
                                        "aid" to "386088",
                                        "app_name" to "luna_pc",
                                        "version_name" to "3.7.0",
                                        "version_code" to "30070000",
                                        "cursor" to cursor,
                                        "count" to "50",
                                    ),
                                )
                            },
                            loadLiked = { qishuiLikedDetail(login) })
                        withQishuiFavorites(login) { state ->
                            if (lease == null || !state.isCurrent(lease)) throw CancellationException("汽水账号已切换")
                            val observations = collection.rows.firstOrNull { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS }?.qishuiFavoriteObservation()
                            if (observations == null) checks.recordRead(null)
                            else if (observations.accept(state, lease, System.currentTimeMillis())) {
                                checks.recordRead(observations)
                                publishFavoriteState(owner.source, state)
                                persistFavoriteState(owner.source, state)
                            }
                        }
                        collection
                    }
                    val now = System.currentTimeMillis()
                    val retainedRows = fetched.retainingPartial(before.rows)
                    val rows = retainedRows.map { it.bindQishuiDirectory(owner.credentialHash, owner.accountId) }
                    val observed = fetched.confirmedKinds.orEmpty().isNotEmpty() || fetched.rows.isNotEmpty()
                    val refresh = MetadataRefreshState(updatedAtMs = if (observed) now else before.refresh.updatedAtMs,
                        isCached = fetched.usedPreviousRows(retainedRows), errorMessage = fetched.warning)
                    requireMetadataOwner(owner)
                    if (!commitMetadata(owner, { qishuiCollectionState.value = before.copy(rows = rows, refresh = refresh,
                        confirmedKinds = fetched.confirmedKinds.orEmpty(), sectionWarnings = fetched.sectionWarnings) })) {
                        throw CancellationException("汽水账号已切换")
                    }
                    if (observed) {
                        qishuiCollectionFiles.write(owner.source.name, owner.accountId, "mixed", fetched.copy(rows = rows),
                            QishuiLibraryCollection.serializer(), now, commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
                    }
                    rows
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    requireMetadataOwner(owner)
                    commitMetadata(owner, { qishuiCollectionState.value = before.copy(confirmedKinds = emptySet(), sectionWarnings = emptyMap(),
                        refresh = before.refresh.copy(isRefreshing = false, isCached = before.refresh.updatedAtMs != null,
                            errorMessage = "汽水收藏读取失败，${error.message ?: "请刷新重试"}")) })
                    throw error
                }
            }
        }.also { requireMetadataOwner(owner) }
    }

    private suspend fun qishuiPlaylistMetadata(id: String, force: Boolean): PlatformPlaylist {
        val login = identifiedQishuiLibraryLogin()
        val owner = qishuiMetadataOwner(login)
        restoreCachedPlaylists(owner.source)
        restoreQishuiLibraryCollection(owner)
        val item = resolveQishuiLibraryItem(id, owner.accountId, owner.credentialHash,
            retainedCatalog(owner)?.value.orEmpty(), qishuiCollectionFor(owner).rows, force,
            loadDirectory = { loadPlaylists(owner.source, forceRefresh = force, allowStaleOnFailure = false) },
            loadCollection = { loadQishuiLibraryCollection(force) })
        requireMetadataOwner(owner)
        if (item != null) return item
        val fromDirectory = !qishuiMixedView(id) || id == QISHUI_LIKED_VIEW_ID
        val directoryIssue = catalogRefresh.value[owner.source]?.takeIf { fromDirectory && it.owner == owner }?.state?.errorMessage
        (directoryIssue ?: qishuiCollectionFor(owner).issueForItem(id))?.let { error(it) }
        throw QishuiLibraryItemMissing()
    }

    private suspend fun loadQishuiPlaylistSongs(playlist: PlatformPlaylist, force: Boolean): Pair<PlatformPlaylist, List<Song>> {
        val login = identifiedQishuiLibraryLogin()
        val owner = qishuiMetadataOwner(login)
        if (!playlist.belongsToQishuiLibrary(owner.accountId, owner.credentialHash)) throw CancellationException("汽水账号已切换")
        fun listed() = qishuiLibraryDetail(playlist.id, owner.accountId, owner.credentialHash,
            playlistCache.value[owner.source].orEmpty(), qishuiCollectionFor(owner).rows)
        val row = listed() ?: qishuiPlaylistMetadata(playlist.id, force)
        requireMetadataOwner(owner)
        if (!row.belongsToQishuiLibrary(owner.accountId, owner.credentialHash)) throw CancellationException("汽水账号已切换")
        availableQishuiPlaylistSongs(row, retainedSongs(owner, row.id), force)?.let { return it }
        val cacheKey = "${owner.source.name}:${row.id}"
        return songReads.read(PlaylistReadKey(owner, row.id)) {
            val current = listed() ?: throw QishuiLibraryItemMissing()
            if (current.qishuiNativePlaylistId != row.qishuiNativePlaylistId) throw CancellationException("汽水歌单目录已更新")
            val previous = retainedSongs(owner, row.id)?.takeIf { cached ->
                cached.qishuiDirectoryRow?.let { it.belongsToQishuiLibrary(owner.accountId, owner.credentialHash) &&
                    it.qishuiNativePlaylistId == current.qishuiNativePlaylistId } == true
            }
            publishSongRefresh(owner, row.id, MetadataRefreshState(isRefreshing = true, updatedAtMs = previous?.loadedAt, isCached = previous != null))
            try {
                val seed = current.copy(qishuiTracks = previous?.value?.second ?: current.qishuiTracks)
                val detail = qishuiPlaylistReader(login).detail(seed)
                val result = detail to detail.qishuiTracks.orEmpty()
                val now = System.currentTimeMillis()
                requireMetadataOwner(owner)
                val committed = commitMetadata(owner, {
                    playlistSongsCache.update { it + (cacheKey to CachedPlatformSongs(now, result, owner.accountId, qishuiDirectoryRow = current)) }
                    publishSongRefresh(owner, row.id, MetadataRefreshState(updatedAtMs = now, errorMessage = detail.qishuiTrackListNote))
                }) { listed() == current }
                if (!committed) throw CancellationException("汽水歌单目录已更新")
                result
            } catch (cancelled: CancellationException) {
                commitMetadata(owner, { publishSongRefresh(owner, row.id, MetadataRefreshState(updatedAtMs = previous?.loadedAt, isCached = previous != null)) })
                throw cancelled
            } catch (error: Exception) {
                requireMetadataOwner(owner)
                publishSongRefresh(owner, row.id, MetadataRefreshState(updatedAtMs = previous?.loadedAt, isCached = previous != null,
                    errorMessage = error.message ?: "汽水歌单曲目读取失败"))
                throw error
            }
        }.also { requireMetadataOwner(owner) }
    }

    /** Normalizes both flat search fields and KMR's nested `audio_info` aliases. */
    private fun kugouResourceData(item: JsonObject): Map<String, String> {
        val containers = listOfNotNull(
            item,
            item.obj("audio_info"),
            item.obj("base"),
            item.obj("song_info"),
            item.obj("track_info"),
        )
        fun pick(vararg keys: String): String? = containers.firstNotNullOfOrNull { container ->
            container.firstText(*keys)?.takeIf { it.length == 32 }
        }
        val goods = containers.flatMap { container ->
            container.array("relate_goods")?.mapNotNull { it as? JsonObject }.orEmpty()
        }
        fun relatedHash(quality: PlaybackQuality) = goods.firstNotNullOfOrNull { good ->
            val detected = classifyKugouRelatedQuality(
                bitrate = good.firstLong("bitrate", "bit_rate", "Bitrate", "BitRate"),
                level = good.firstText("level", "quality", "quality_level", "qualityLevel", "format"),
            )
            good.firstText("hash", "Hash", "file_hash", "FileHash")
                ?.takeIf { detected == quality && it.length == 32 }
        }
        val standard = pick(
            "FileHash", "filehash", "file_hash", "hash_128", "Hash_128", "hash", "Hash",
        ) ?: relatedHash(PlaybackQuality.STANDARD)
        val hq = pick(
            "HQFileHash", "hqfilehash", "hq_hash", "hash_320", "320hash", "HQHash", "Hash_320",
        ) ?: relatedHash(PlaybackQuality.HIGH)
        val sq = pick(
            "SQFileHash", "sqfilehash", "sq_hash", "hash_flac", "sqhash", "SQHash", "Hash_flac",
        ) ?: relatedHash(PlaybackQuality.LOSSLESS)
        val res = pick(
            "ResFileHash", "resfilehash", "res_hash", "hash_high", "hash_hires", "Hash_high",
        ) ?: relatedHash(PlaybackQuality.HI_RES)
        val trans = containers.firstNotNullOfOrNull { it.obj("trans_param") }
        return buildMap {
            standard?.let {
                put("hash", it)
                put("file_hash", it)
            }
            hq?.let { put("hq_hash", it) }
            sq?.let { put("sq_hash", it) }
            res?.let { put("res_hash", it) }
            trans?.text("ogg_320_hash")?.takeIf { it.length == 32 }?.let { put("ogg_320_hash", it) }
            trans?.text("ogg_128_hash")?.takeIf { it.length == 32 }?.let { put("ogg_128_hash", it) }
        }
    }

    private suspend fun qishuiSetLiked(login: QishuiLogin, id: String, liked: Boolean): PlatformPlaylist {
        val path = if (liked) "/luna/pc/me/collection/media" else "/luna/pc/me/collection/media/delete"
        val bodyText = buildJsonObject {
            put("media", buildJsonArray { add(buildJsonObject { put("type", "track"); put("id", id) }) })
            if (liked) put("scene", "")
        }.toString()
        val request = qishuiPostRequest(path, bodyText, login.cookie)
        requireQishuiLogin(login)
        return confirmQishuiFavoriteWrite(id, liked, write = {
            albumCollectionWriteClient.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> runCatching { json.parseToJsonElement(response.body?.string().orEmpty()) as? JsonObject }.getOrNull()
                    response.code in 400..499 && response.code != 408 -> throw QishuiBusinessRejection.httpDenied(response.code)
                    else -> null
                }
            }
        }, read = {
            requireQishuiLogin(login)
            qishuiLikedDetail(login)
        })
    }

    private fun qishuiRequest(path: String, extra: Map<String, String>, cookie: String, itemTypes: List<String> = emptyList()): Request.Builder = try {
        Request.Builder().url(qishuiAccountUrl(path, extra, itemTypes)).header("Cookie", cookie).header("Accept", "application/json")
    } catch (_: IllegalArgumentException) {
        error("汽水音乐请求参数无效")
    }

    private fun qishuiResponse(response: okhttp3.Response): JsonObject {
        if (!response.isSuccessful) {
            val message = when (response.code) {
                401 -> "汽水音乐登录授权失效，请重新登录"
                403 -> "汽水音乐未授权当前会话读取此项"
                429 -> "汽水音乐限制了请求频率，请稍后重试"
                else -> "汽水音乐请求失败"
            }
            throw MetadataResponseException(response.code, "$message（HTTP ${response.code}）")
        }
        val text = response.body?.string().orEmpty()
        check(text.isNotBlank()) { "汽水音乐未返回此项数据（HTTP ${response.code}）" }
        return runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: error("汽水音乐响应格式无效")
    }

    private suspend fun qishuiGet(path: String, extra: Map<String, String>, cookie: String, itemTypes: List<String> = emptyList()): JsonObject = try {
        val request = qishuiRequest(path, extra, cookie, itemTypes).get().build()
        albumCollectionWriteClient.newCall(request).readCancellable(::qishuiResponse)
    } catch (_: java.io.IOException) {
        throw java.io.IOException("汽水音乐连接失败，请稍后重试")
    }

    private fun qishuiPcClientParams(): Map<String, String> {
        val prefs = context.getSharedPreferences("qishui_passport_web_runtime", Context.MODE_PRIVATE)
        val deviceId = prefs.getString("device_id", null)?.takeIf { it.matches(Regex("^\\d{16}$")) }
            ?: "7412345678901234"
        val installId = prefs.getString("install_id", null)?.takeIf { it.matches(Regex("^\\d{15}$")) }
            ?: "741234567890123"
        return qishuiPcClientParams(deviceId, installId)
    }

    internal fun qishuiPcClientParams(deviceId: String, installId: String): Map<String, String> =
        mapOf(
            "ac" to "wifi",
            "aid" to "386088",
            "app_name" to "luna_pc",
            "build_mode" to "master",
            "cdid" to "",
            "channel" to "official",
            "device_id" to deviceId,
            "device_platform" to "windows",
            "device_type" to "Windows",
            "fp" to deviceId,
            "geo_region" to "cn",
            "iid" to installId,
            "network_carrier" to "",
            "os_region" to "cn",
            "os_version" to "Windows 10",
            "region" to "cn",
            "resolution" to "",
            "sim_region" to "",
            "tz_name" to "Asia/Shanghai",
            "version_code" to "30070000",
            "version_name" to "3.7.0",
        )

    private fun qishuiPostRequest(
        path: String,
        jsonBody: String,
        cookie: String,
        extra: Map<String, String> = emptyMap(),
        localUserHeader: String = "0",
        clientParams: Map<String, String> = qishuiPcClientParams(),
    ): Request {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val params = sortedMapOf<String, String>().apply {
            putAll(clientParams)
            putAll(extra)
        }
        val stub = MessageDigest.getInstance("MD5").digest(bytes)
            .joinToString("") { "%02X".format(it.toInt() and 255) }
        return qishuiRequest(path, params, cookie)
            .header("User-Agent", QISHUI_PC_USER_AGENT)
            .header("X-Luna-Background-Type", "foreground")
            .header("X-Luna-Is-Background-Req", "0")
            .header("X-Luna-Is-Local-User", localUserHeader)
            .header("X-SS-STUB", stub)
            .post(albumCollectionOneShotBody(bytes.toRequestBody(JSON)))
            .build()
    }

    private suspend fun qishuiPost(
        login: QishuiLogin,
        path: String,
        jsonBody: String,
        extra: Map<String, String> = emptyMap(),
        localUserHeader: String = "0",
    ): JsonObject {
        requireQishuiLogin(login)
        val request = qishuiPostRequest(path, jsonBody, login.cookie, extra, localUserHeader)
        return try {
            albumCollectionWriteClient.newCall(request).readCancellable(::qishuiResponse)
        } catch (_: java.io.IOException) {
            throw java.io.IOException("汽水音乐连接失败，请稍后重试")
        }.also { requireQishuiLogin(login) }
    }

    private suspend fun invalidateQishuiCollectionAfterWrite(login: QishuiLogin) {
        val owner = qishuiMetadataOwner(login)
        qishuiCollectionReads.invalidate { it.source == MusicSource.QISHUI }
        commitMetadata(owner, {
            val current = qishuiCollectionFor(owner)
            qishuiCollectionState.value = current.copy(
                refresh = current.refresh.copy(isCached = true, updatedAtMs = null),
            )
        })
    }

    private suspend fun loadQishuiDailySongs(login: QishuiLogin): List<Song> {
        val collected = linkedMapOf<String, Song>()
        val targetSize = 18
        for (batch in 1..3) {
            requireQishuiLogin(login)
            val body = buildJsonObject {
                put("played_media", buildJsonArray {
                    collected.values.take(30).forEach { song ->
                        val trackId = song.remoteId ?: return@forEach
                        add(buildJsonObject {
                            put("type", "track")
                            put("media_id", trackId)
                            put("duration", (song.durationMs / 1000L).coerceAtLeast(0L))
                            put("played_mills", -1)
                        })
                    }
                })
                put("is_first_request", batch == 1)
                put("is_did_first_request", false)
                put("feed_counts", buildJsonObject { put("mix_session_count", batch) })
            }.toString()
            val songs = try {
                val root = qishuiPost(login, "/luna/pc/feed/song-tab", body)
                parseQishuiFeedTracks(root)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (collected.isNotEmpty()) break
                throw error
            }
            if (songs.isEmpty()) break
            songs.forEach { song ->
                song.remoteId?.let { collected.putIfAbsent(it, song) }
            }
            if (collected.size >= targetSize) break
        }
        check(collected.isNotEmpty()) { "汽水音乐每日推荐暂时为空，请稍后重试" }
        return collected.values.toList()
    }

    internal suspend fun reportQishuiPlayed(song: Song) = withContext(Dispatchers.IO) {
        if (song.source != MusicSource.QISHUI) return@withContext
        val trackId = song.remoteId?.takeIf(::validQishuiId) ?: return@withContext
        val login = captureQishuiLogin() ?: return@withContext
        val body = buildJsonObject {
            put("media", buildJsonArray {
                add(buildJsonObject {
                    put("type", "track")
                    put("id", trackId)
                })
            })
        }.toString()
        try {
            val request = qishuiPostRequest(
                path = "/luna/pc/me/recently-played-media",
                jsonBody = body,
                cookie = login.cookie,
                localUserHeader = "1",
            )
            albumCollectionWriteClient.newCall(request).execute().use { /* fire-and-forget official play report */ }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            /* Playback remains owned by Media3. */
        }
    }

    private suspend fun createQishuiAccountPlaylist(
        normalizedName: String,
        expectedOwner: String?,
        onCreated: (PlatformPlaylist) -> Unit,
    ): List<PlatformPlaylist> {
        require(normalizedName.length <= 30 && normalizedName.none(Char::isISOControl)) {
            "汽水歌单名称最多 30 个字符且不能包含控制字符"
        }
        val login = identifiedQishuiLibraryLogin()
        val owner = qishuiMetadataOwner(login)
        check(expectedOwner == null || expectedOwner == owner.accountId) { "音乐账号已变化，请重新选择" }
        val body = buildJsonObject {
            put("name", normalizedName)
            put("is_private", false)
            put("media", buildJsonArray { })
        }.toString()
        val response = qishuiPost(login, "/luna/pc/me/playlist", body)
        requireQishuiPcWriteSuccess(response, "汽水音乐未确认新建歌单请求，请刷新后重试")
        val createdId = parseQishuiCreatedPlaylistId(response)
            ?: error("汽水音乐未返回新建歌单标识，请刷新确认")
        val optimistic = PlatformPlaylist(
            source = MusicSource.QISHUI,
            id = createdId,
            name = normalizedName,
            trackCount = 0,
            artworkUrl = "",
            writable = true,
            favorite = false,
            platformData = mapOf(
                "qishuiOwnership" to QishuiPlaylistOwnership.OWNED.name,
                QISHUI_DIRECTORY_OWNER to owner.accountId,
                QISHUI_DIRECTORY_GENERATION to owner.credentialHash,
                "qishuiNativePlaylistId" to createdId,
                "qishuiPlaylistType" to "2",
            ),
            owned = true,
            creatorName = login.session.nickname,
        ).bindQishuiDirectory(owner.credentialHash, owner.accountId)
        requireMetadataOwner(owner)
        onCreated(optimistic)
        val refreshed = try {
            loadPlaylists(MusicSource.QISHUI, forceRefresh = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        requireMetadataOwner(owner)
        return playlistLoadLocks.computeIfAbsent(MusicSource.QISHUI) { Mutex() }.withLock {
            requireMetadataOwner(owner)
            val previous = retainedCatalog(owner)
            val base = if (refreshed != null) playlistCache.value[MusicSource.QISHUI].orEmpty() else previous?.value.orEmpty()
            val merged = if (base.any { it.id == optimistic.id }) {
                base
            } else {
                val favoriteIndex = base.indexOfFirst(PlatformPlaylist::favorite)
                if (favoriteIndex >= 0) {
                    buildList(base.size + 1) {
                        addAll(base.subList(0, favoriteIndex + 1))
                        add(optimistic)
                        addAll(base.subList(favoriteIndex + 1, base.size))
                    }
                } else {
                    listOf(optimistic) + base
                }
            }
            val updatedAt = if (refreshed != null) playlistCacheLoadedAt.value[MusicSource.QISHUI] ?: System.currentTimeMillis()
            else previous?.updatedAtMs ?: (System.currentTimeMillis() - PLAYLIST_CACHE_MS)
            synchronized(metadataGuard) {
                if (metadataOwners[MusicSource.QISHUI] != owner) throw CancellationException("汽水账号已切换")
                playlistCache.update { it + (MusicSource.QISHUI to merged) }
                playlistCacheLoadedAt.update { it + (MusicSource.QISHUI to updatedAt) }
                val state = catalogRefresh.value[MusicSource.QISHUI]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
                publishCatalogRefresh(owner, state.copy(updatedAtMs = updatedAt, isCached = refreshed == null))
            }
            playlistCatalogDiskCache.writePlatform(
                MusicSource.QISHUI,
                owner.accountId,
                merged,
                updatedAt,
                commit = { replace -> commitMetadata(owner, replace) },
            ) { metadataOwnerIsCurrent(owner) }
            requireMetadataOwner(owner)
            merged
        }
    }

    private suspend fun updateQishuiAccountPlaylist(
        playlistId: String,
        normalizedName: String,
        description: String?,
        expectedOwner: String?,
    ): PlatformPlaylist {
        require(normalizedName.length <= 30 && normalizedName.none(Char::isISOControl)) {
            "汽水歌单名称最多 30 个字符且不能包含控制字符"
        }
        val login = identifiedQishuiLibraryLogin()
        val owner = qishuiMetadataOwner(login)
        check(expectedOwner == null || expectedOwner == owner.accountId) { "音乐账号已切换，请重试" }
        val lock = playlistLoadLocks.computeIfAbsent(MusicSource.QISHUI) { Mutex() }
        return lock.withLock {
            requireMetadataOwner(owner)
            val currentList = playlistCache.value[MusicSource.QISHUI].orEmpty()
            val target = currentList.firstOrNull { it.id == playlistId }
                ?: error("未找到该汽水歌单，请刷新后重试")
            check(target.isQishuiOrdinaryWritable()) { "只能编辑自己创建的普通汽水歌单" }
            val nativeId = checkNotNull(target.qishuiNativePlaylistId)
            val cleanDesc = description?.trim()
            val body = buildJsonObject {
                put("playlist_id", nativeId)
                put("name", normalizedName)
                if (cleanDesc != null) put("description", cleanDesc)
            }.toString()
            val response = qishuiPost(login, "/luna/pc/me/playlist/update", body)
            requireQishuiPcWriteSuccess(response, "汽水音乐未确认编辑歌单结果，请刷新确认")
            requireMetadataOwner(owner)
            val updatedAt = System.currentTimeMillis()
            val extraDesc = if (cleanDesc != null) mapOf("description" to cleanDesc) else emptyMap()
            val updatedPlaylist = synchronized(metadataGuard) {
                if (metadataOwners[MusicSource.QISHUI] != owner) throw CancellationException("汽水账号已切换")
                val updatedList = playlistCache.value[MusicSource.QISHUI].orEmpty().map { row ->
                    if (row.id != playlistId) row
                    else row.copy(name = normalizedName, platformData = row.platformData + extraDesc)
                }
                playlistCache.update { it + (MusicSource.QISHUI to updatedList) }
                playlistCacheLoadedAt.update { it + (MusicSource.QISHUI to updatedAt) }
                val cacheKey = "${MusicSource.QISHUI.name}:$playlistId"
                playlistSongsCache.get(cacheKey)?.let { cached ->
                    val updatedMeta = cached.value.first.copy(
                        name = normalizedName,
                        platformData = cached.value.first.platformData + extraDesc,
                    )
                    val updatedDir = cached.qishuiDirectoryRow?.copy(
                        name = normalizedName,
                        platformData = cached.qishuiDirectoryRow.platformData + extraDesc,
                    )
                    playlistSongsCache.update {
                        it + (cacheKey to cached.copy(value = updatedMeta to cached.value.second, qishuiDirectoryRow = updatedDir))
                    }
                }
                updatedList.firstOrNull { it.id == playlistId }
                    ?: target.copy(name = normalizedName, platformData = target.platformData + extraDesc)
            }
            playlistCatalogDiskCache.writePlatform(
                MusicSource.QISHUI,
                owner.accountId,
                playlistCache.value[MusicSource.QISHUI].orEmpty(),
                updatedAt,
                commit = { replace -> commitMetadata(owner, replace) },
            ) { metadataOwnerIsCurrent(owner) }
            _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QISHUI, playlistId))
            updatedPlaylist
        }
    }

    private suspend fun setQishuiPlaylistCollected(
        playlistId: String,
        collect: Boolean,
        expectedOwner: String?,
    ) {
        val login = identifiedQishuiLibraryLogin()
        val owner = qishuiMetadataOwner(login)
        check(expectedOwner == null || expectedOwner == owner.accountId) { "音乐账号已切换，请重试" }
        val nativeId = playlistId.removePrefix("song-library:playlist:").trim()
            .takeIf(::validQishuiId)
            ?: error("汽水歌单编号无效")
        val path = if (collect) "/luna/pc/me/collection/playlist" else "/luna/pc/me/collection/playlist/delete"
        val body = buildJsonObject {
            put("playlist_ids", buildJsonArray { add(JsonPrimitive(nativeId)) })
        }.toString()
        val response = qishuiPost(login, path, body)
        requireQishuiPcWriteSuccess(
            response,
            if (collect) "汽水音乐未确认收藏歌单结果，请刷新确认" else "汽水音乐未确认取消收藏歌单结果，请刷新确认",
        )
        requireMetadataOwner(owner)
        invalidateQishuiCollectionAfterWrite(login)
        catalogReads.invalidate { it.source == MusicSource.QISHUI }
        runCatching { loadQishuiLibraryCollection(forceRefresh = true) }
        runCatching { loadPlaylists(MusicSource.QISHUI, forceRefresh = true) }
        _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QISHUI, playlistId))
    }

    private suspend fun deleteQishuiAccountPlaylist(
        playlistId: String,
        expectedOwner: String?,
    ): List<PlatformPlaylist> {
        val login = identifiedQishuiLibraryLogin()
        val owner = qishuiMetadataOwner(login)
        check(expectedOwner == null || expectedOwner == owner.accountId) { "音乐账号已切换，请重试" }
        // Re-read authoritative directory before a destructive delete.
        loadPlaylists(MusicSource.QISHUI, forceRefresh = true, allowStaleOnFailure = false)
        requireMetadataOwner(owner)
        val lock = playlistLoadLocks.computeIfAbsent(MusicSource.QISHUI) { Mutex() }
        return lock.withLock {
            requireMetadataOwner(owner)
            val target = playlistCache.value[MusicSource.QISHUI].orEmpty().firstOrNull { it.id == playlistId }
                ?: error("未找到该汽水歌单，请刷新后重试")
            check(target.isQishuiOrdinaryWritable()) { "只能删除自己创建的普通汽水歌单" }
            val nativeId = checkNotNull(target.qishuiNativePlaylistId)
            val body = buildJsonObject {
                put("playlist_ids", buildJsonArray { add(JsonPrimitive(nativeId)) })
            }.toString()
            val response = qishuiPost(login, "/luna/pc/me/playlist/delete", body)
            requireQishuiPcWriteSuccess(response, "汽水音乐未确认删除歌单结果，请刷新确认")
            requireMetadataOwner(owner)
            val updatedAt = System.currentTimeMillis()
            val remaining = synchronized(metadataGuard) {
                if (metadataOwners[MusicSource.QISHUI] != owner) throw CancellationException("汽水账号已切换")
                playlistCache.value[MusicSource.QISHUI].orEmpty().filterNot { it.id == playlistId }.also { value ->
                    playlistCache.update { it + (MusicSource.QISHUI to value) }
                    playlistCacheLoadedAt.update { it + (MusicSource.QISHUI to updatedAt) }
                    publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt))
                }
            }
            invalidatePlaylistSongs(MusicSource.QISHUI, playlistId)
            catalogReads.invalidate { it.source == MusicSource.QISHUI }
            playlistDiskCache.remove(MusicSource.QISHUI, owner.accountId, playlistId)
            playlistCatalogDiskCache.writePlatform(
                MusicSource.QISHUI,
                owner.accountId,
                remaining,
                updatedAt,
                commit = { replace -> commitMetadata(owner, replace) },
            ) { metadataOwnerIsCurrent(owner) }
            requireMetadataOwner(owner)
            remaining
        }
    }

    private suspend fun mutateQishuiPlaylist(
        playlist: PlatformPlaylist,
        song: Song,
        desired: Boolean,
        expectedOwner: String? = null,
        expectedCredentialGeneration: String? = null,
    ) {
        check(playlist.source == MusicSource.QISHUI && song.source == MusicSource.QISHUI) { "歌曲来源与目标歌单不一致" }
        val trackId = song.remoteId?.takeIf(::validQishuiId) ?: error("缺少汽水歌曲 ID")
        val captured = captureQishuiLogin() ?: throw QishuiBusinessRejection.loginRequired()
        if (!expectedCredentialGeneration.isNullOrBlank() &&
            captured.session.credentialGeneration != expectedCredentialGeneration
        ) {
            throw CancellationException("汽水账号已切换")
        }
        val login = identifyQishuiLogin(captured)
        val owner = qishuiMetadataOwner(login)
        check(expectedOwner == null || (expectedOwner.isNotBlank() && owner.accountId == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        if (playlist.favorite) {
            qishuiFavorite(
                song = song,
                action = if (desired) QishuiFavoriteAction.LIKE else QishuiFavoriteAction.UNLIKE,
                expectedOwner = owner.accountId,
                expectedCredentialGeneration = owner.credentialHash,
            )
            _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QISHUI, playlist.id))
            return
        }
        check(playlist.isQishuiOrdinaryWritable()) { "该汽水歌单不可编辑" }
        val nativeId = checkNotNull(playlist.qishuiNativePlaylistId)
        val laneKey = "QISHUI:$nativeId"
        playlistSongLanes.withLock(laneKey) {
            requireMetadataOwner(owner)
            val path = if (desired) "/luna/pc/me/playlist/media/append" else "/luna/pc/me/playlist/media/delete"
            val body = buildJsonObject {
                put("playlist_id", nativeId)
                put("media", buildJsonArray {
                    add(buildJsonObject {
                        put("id", trackId)
                        put("type", "track")
                    })
                })
            }.toString()
            val response = qishuiPost(login, path, body)
            requireQishuiPcWriteSuccess(
                response,
                if (desired) "汽水音乐未确认加入歌单结果，请刷新后重试" else "汽水音乐未确认移出歌单结果，请刷新后重试",
            )
            requireMetadataOwner(owner)
            val cacheKey = "${MusicSource.QISHUI.name}:${playlist.id}"
            songReads.invalidate { it.owner.source == MusicSource.QISHUI && it.playlistId == playlist.id }
            val now = System.currentTimeMillis()
            synchronized(metadataGuard) {
                if (metadataOwners[MusicSource.QISHUI] != owner) throw CancellationException("汽水账号已切换")
                val cachedEntry = playlistSongsCache.get(cacheKey)?.takeIf { it.accountId == owner.accountId }
                val currentRow = playlistCache.value[MusicSource.QISHUI].orEmpty().firstOrNull { it.id == playlist.id }
                if (cachedEntry != null) {
                    val previousSongs = cachedEntry.value.second
                    val nextSongs = if (desired) {
                        if (previousSongs.any { it.matchesPlatformTrack(song) }) previousSongs else listOf(song) + previousSongs
                    } else {
                        previousSongs.filterNot { it.matchesPlatformTrack(song) }
                    }
                    val nextRow = (currentRow ?: cachedEntry.qishuiDirectoryRow ?: playlist).copy(
                        trackCount = nextSongs.size,
                        qishuiTracks = nextSongs,
                    )
                    val nextDetail = cachedEntry.value.first.copy(
                        trackCount = nextSongs.size,
                        qishuiTracks = nextSongs,
                    )
                    playlistCache.update { all ->
                        all + (MusicSource.QISHUI to all[MusicSource.QISHUI].orEmpty().map { row ->
                            if (row.id == playlist.id) nextRow else row
                        })
                    }
                    playlistSongsCache.update {
                        it + (cacheKey to CachedPlatformSongs(now, nextDetail to nextSongs, owner.accountId, qishuiDirectoryRow = nextRow))
                    }
                    publishSongRefresh(owner, playlist.id, MetadataRefreshState(updatedAtMs = now))
                } else {
                    if (currentRow != null && currentRow.trackCount >= 0) {
                        val nextCount = (currentRow.trackCount + if (desired) 1 else -1).coerceAtLeast(0)
                        val nextRow = currentRow.copy(trackCount = nextCount, qishuiTracks = null)
                        playlistCache.update { all ->
                            all + (MusicSource.QISHUI to all[MusicSource.QISHUI].orEmpty().map { row ->
                                if (row.id == playlist.id) nextRow else row
                            })
                        }
                    }
                    playlistSongsCache.update { it - cacheKey }
                }
            }
            _playlistMutations.emit(PlatformPlaylistMutation(MusicSource.QISHUI, playlist.id))
        }
    }

    // These entry points are used only by explicitly classified account reads. Mutation
    // transports below deliberately retain their existing execute/acknowledgement behavior.
    private suspend fun getReadJson(url: String, cookie: String, referer: String): JsonObject =
        executeReadJson(Request.Builder().url(url).get().header("Cookie", cookie).header("Referer", referer).build())

    private suspend fun executeReadJson(request: Request): JsonObject =
        client.readPlatformAccountJson(request, json)

    private suspend fun executeKugouReadJson(request: Request, failureMessage: String,
        requestClient: OkHttpClient = client): JsonObject =
        requestClient.readKugouAccountJson(request, json, failureMessage)

    private suspend fun getJson(url: String, cookie: String, referer: String): JsonObject =
        executeJson(Request.Builder().url(url).get().header("Cookie", cookie).header("Referer", referer).build())

    private suspend fun executeJson(request: Request): JsonObject = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty().trim()
            val text = if (raw.startsWith("{") || raw.startsWith("[")) raw else {
                val start = raw.indexOf('{'); val end = raw.lastIndexOf('}')
                if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
            }
            if (!response.isSuccessful) throw MetadataResponseException(response.code, "HTTP ${response.code}: $text")
            json.parseToJsonElement(text) as? JsonObject ?: error("平台返回格式无效")
        }
    }

    /**
     * Executes a Kugou account request without ever surfacing the signed URL or response body.
     * Android account endpoints can return HTTP 200 together with an `ssa-code` header when
     * the account needs a security challenge; treating that response as success would make a
     * local refresh look like a completed cloud mutation.
     */
    private suspend fun executeKugouJson(request: Request, failureMessage: String,
        requestClient: OkHttpClient = client): JsonObject =
        withContext(Dispatchers.IO) {
            requestClient.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty().trim()
                val text = if (raw.startsWith("{") || raw.startsWith("[")) raw else {
                    val start = raw.indexOf('{')
                    val end = raw.lastIndexOf('}')
                    if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
                }
                if (!response.isSuccessful) throw MetadataResponseException(response.code, "$failureMessage（HTTP ${response.code}）")
                val ssaCode = response.header("ssa-code")
                check(ssaCode.isNullOrBlank()) {
                    "$failureMessage：酷狗要求安全验证（ssa-code=${ssaCode.orEmpty().take(32)}），请重新登录酷狗后重试"
                }
                runCatching { json.parseToJsonElement(text) as? JsonObject }
                    .getOrNull()
                    ?: error("$failureMessage：酷狗返回格式无效")
            }
        }

    /** Capture the secret and the matching public authority from the same encrypted record. */
    internal suspend fun qqPlaybackCredentials(): Pair<PlatformSession?, String?> = withContext(Dispatchers.IO) {
        val prefs = context.platformAccountStore.data.first()
        val encrypted = prefs[Keys.QQ] ?: return@withContext null to null
        val cookie = decryptCookie(prefs, MusicSource.QQ).takeIf(String::isNotBlank) ?: return@withContext null to null
        val generation = credentialDigest(encrypted)
        val session = refreshedSessions.value[MusicSource.QQ]?.takeIf { it.credentialGeneration == generation }
            ?: inspectSession(MusicSource.QQ, cookie).copy(credentialGeneration = generation)
        if (session.loggedIn) session to cookie else null to null
    }

    private suspend fun executeQqIdentity(request: Request): JsonObject = withContext(Dispatchers.IO) {
        client.newBuilder().followRedirects(false).build().newCall(request).execute().use { response ->
            if (response.code != 200) throw MetadataResponseException(response.code, "QQ 音乐账号服务 HTTP ${response.code}")
            Json.parseToJsonElement(response.body.string()) as? JsonObject ?: error("QQ 音乐账号响应无效")
        }
    }

    /** Stateless read. A transient failure at any endpoint leaves the last encrypted session intact. */
    internal suspend fun identifyQqProfileAndMembership(
        cookie: String, previous: QqDedicatedSessionProfile?,
    ): QqDedicatedSessionProfile? {
        val uin = cookieMap(cookie).getValue("uin").removePrefix("o").trimStart('0')
        check(previous == null || previous.userId == uin)
        val vip = qqVipInfo(cookie, dedicated = true)
        if (!verifiedQqResponse(vip, uin, rpc = true)) return null
        val (known, active) = qqMusicVipState(vip)
        check(known)
        val profile = executeQqIdentity(qqProfileRequest(uin, cookie))
        if (!verifiedQqResponse(profile, uin, rpc = false)) return null
        val playlists = qqCreatedPlaylistProfile(cookie, dedicated = true)
        if (!verifiedQqResponse(playlists, uin, rpc = true)) return null
        val nickname = extractQqSessionNickname(profile, playlists, previous?.nickname.orEmpty())
        val avatar = listOf(profile, playlists).firstNotNullOfOrNull {
            findText(it, setOf("headpic", "avatar", "avatarUrl", "Avatar"))
        }?.let(::normalizeArtwork) ?: previous?.avatarUrl.orEmpty()
        return QqDedicatedSessionProfile(uin, nickname, avatar, if (active) 1 else 0, true)
    }

    private fun qqProfileRequest(uin: String, cookie: String): Request {
        val url = Uri.parse("https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg").buildUpon().apply {
            linkedMapOf(
                "cid" to "205360838", "userid" to uin, "reqfrom" to "1",
                "g_tk" to "5381", "loginUin" to uin, "hostUin" to "0",
                "format" to "json", "inCharset" to "utf8", "outCharset" to "utf-8",
                "notice" to "0", "platform" to "yqq.json", "needNewCode" to "0",
            ).forEach { (key, value) -> appendQueryParameter(key, value) }
        }.build().toString()
        val safeCookie = qqRequestCookie(cookie)
        return Request.Builder().url(url).get().header("Cookie", safeCookie)
            .header("Referer", "https://y.qq.com/n/ryqq/profile")
            .header("User-Agent", QQ_PC_UA).build()
    }

    private suspend fun refreshQqSession(base: PlatformSession, cookie: String): PlatformSession {
        if (!base.loggedIn) return base
        val root = executeJson(qqProfileRequest(base.userId, cookie))
        val playlistProfile = runCatching { qqCreatedPlaylistProfile(cookie) }.getOrNull()
        val nickname = extractQqSessionNickname(root, playlistProfile, fallbackNickname = base.nickname)
        val avatar = (findText(root, setOf("headpic", "avatar", "avatarUrl", "Avatar"))
            ?: playlistProfile?.let { findText(it, setOf("headpic", "avatar", "avatarUrl", "Avatar")) })
            ?.let(::normalizeArtwork).orEmpty()
        val profileVipValue = findMaxLong(root, setOf(
            "vipType", "vip_type", "viptype", "music_vip_level", "green_vip_level", "luxury_vip_level",
        ))
        val profileVipFlag = findText(root, setOf("isVip", "is_vip", "vipFlag", "vipflag"))
            ?.lowercase()
        val vipRoot = runCatching { qqVipInfo(cookie) }.getOrNull()
        val (vipKnownFromApi, isMusicVip) = vipRoot?.let(::qqMusicVipState) ?: (false to false)
        val vipKnown = vipKnownFromApi || profileVipValue != null || profileVipFlag != null || base.vipKnown
        val vipType = when {
            vipKnownFromApi -> if (isMusicVip) 1 else 0
            profileVipValue != null -> profileVipValue.toInt()
            profileVipFlag in setOf("1", "true", "yes") -> 1
            else -> base.vipType
        }
        return base.copy(
            nickname = nickname.ifBlank { base.nickname },
            avatarUrl = avatar.ifBlank { base.avatarUrl },
            vipType = vipType,
            vipKnown = vipKnown,
        )
    }

    private suspend fun qqCreatedPlaylistProfile(cookie: String, dedicated: Boolean = false): JsonObject {
        val map = cookieMap(cookie)
        val uin = if (dedicated) map.getValue("uin").removePrefix("o").trimStart('0') else qqUin(cookie)
        val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
            .firstNotNullOfOrNull { key -> map[key]?.takeIf(String::isNotBlank) }.orEmpty()
        val payload = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", 24); put("cv", 0); put("format", "json")
                put("uin", uin); put("authst", authKey)
            })
            put("req", buildJsonObject {
                put("module", "music.musicasset.PlaylistBaseRead")
                put("method", "GetPlaylistByUin")
                put("param", buildJsonObject { put("uin", uin) })
            })
        }
        val request = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
            .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build()
        return if (dedicated) executeQqIdentity(request) else executeJson(request)
    }

    private suspend fun qqVipInfo(cookie: String, dedicated: Boolean = false): JsonObject {
        val map = cookieMap(cookie)
        val uin = if (dedicated) map.getValue("uin").removePrefix("o").trimStart('0') else qqUin(cookie)
        val authKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "p_skey", "skey")
            .firstNotNullOfOrNull { key -> map[key]?.takeIf(String::isNotBlank) }.orEmpty()
        val payload = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", 24); put("cv", 0); put("format", "json")
                put("uin", uin); put("authst", authKey)
            })
            put("req", buildJsonObject {
                put("module", "VipLogin.VipLoginInter")
                put("method", "vip_login_base")
                put("param", buildJsonObject {})
            })
        }
        val request = Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .post(payload.toString().toRequestBody(JSON)).header("Cookie", qqRequestCookie(cookie))
            .header("Referer", "https://y.qq.com/").header("User-Agent", QQ_PC_UA).build()
        return if (dedicated) executeQqIdentity(request) else executeJson(request)
    }

    private suspend fun refreshKugouSession(base: PlatformSession, cookie: String): PlatformSession {
        if (!base.loggedIn) return base
        val root = kugouVipInfo(cookie)
        val (responseKnown, isVip) = kugouVipState(root, KugouClientEdition.fromCookie(cookie))
        return base.copy(
            vipType = if (isVip) 1 else 0,
            vipKnown = responseKnown,
        )
    }

    private suspend fun refreshBodianSession(base: PlatformSession, cookie: String): PlatformSession {
        if (!base.loggedIn) return base
        val auth = parseBodianAuth(cookie) ?: return base
        val data = bodianApi.get(
            path = "ucenter/users/pub/${auth.uid}",
            params = mapOf("fromUid" to auth.uid, "platform" to "ios"),
            auth = auth,
        )
        val userInfo = data.bodianObj("userInfo") ?: data
        val nickname = userInfo.bodianText("nickname", "name").ifBlank { base.nickname }
        val avatar = bodianArtworkUrl(userInfo.bodianText("headImg", "pic", "avatar")).ifBlank { base.avatarUrl }
        val vipRaw = userInfo.bodianLong("vip", "isVip", "vipType", "vip_type", "svip")
            ?: data.bodianLong("vip", "isVip", "vipType", "vip_type")
        val vipExpire = userInfo.bodianLong("vipEndTime", "vipExpireTime", "vip_expire_time")
        val vipExpireSec = vipExpire?.let { if (it > 9_999_999_999L) it / 1_000L else it }
        val vipActive = when {
            vipRaw != null -> vipRaw > 0L
            vipExpireSec != null -> vipExpireSec > System.currentTimeMillis() / 1000L
            else -> null
        }
        return base.copy(
            nickname = nickname,
            avatarUrl = avatar,
            vipType = if (vipActive == true) 1 else 0,
            vipKnown = vipActive != null,
        )
    }

    private suspend fun loadBodianDailySongs(): List<Song> {
        val cookie = requireCookie(MusicSource.BODIAN)
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val dailyDetail = runCatching {
            bodianApi.get("service/home/aiPlaylistDetail", mapOf("index" to "0", "fromUid" to auth.uid), auth)
        }.getOrNull()
        val dailySongs = dailyDetail?.let(::parseBodianDailySongsPayload).orEmpty()
        if (dailySongs.isNotEmpty()) return dailySongs

        val discoverModule = runCatching {
            bodianApi.get("service/home/module", mapOf("moduleId" to "1", "fromUid" to auth.uid), auth)
        }.getOrNull()
        val moduleDaily = discoverModule?.let(::parseBodianDailySongsPayload).orEmpty()
        if (moduleDaily.isNotEmpty()) return moduleDaily

        val fallback = bodianApi.get("service/home/module", mapOf("moduleId" to "3", "fromUid" to auth.uid), auth)
        return parseBodianDailySongsPayload(fallback)
    }

    private suspend fun bodianFondPlaylistId(auth: BodianAuth): String {
        val data = bodianApi.get("service/playlist/fond", mapOf("userId" to auth.uid, "fromUid" to auth.uid), auth)
        return data.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString().orEmpty()
    }

    private suspend fun loadBodianPlaylists(): List<PlatformPlaylist> {
        val cookie = requireCookie(MusicSource.BODIAN)
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val userParams = mapOf("userId" to auth.uid, "fromUid" to auth.uid)
        val result = mutableListOf<PlatformPlaylist>()
        val seenRawIds = mutableSetOf<String>()

        val fondData = runCatching {
            bodianApi.get("service/playlist/fond", userParams, auth)
        }.getOrNull()
        val fondRawId = fondData?.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString()
        if (fondData != null && fondRawId != null) {
            parseBodianPlaylist(fondData, forcedSource = BODIAN_SOURCE_OWN, owned = true, favorite = true)?.let { fond ->
                result += fond
                seenRawIds += fondRawId
            }
        }

        var prevCreatedIds = emptyList<Long>()
        for (pn in 1..10) {
            val createdData = try {
                bodianApi.get(
                    path = "service/playlist/userCreate",
                    params = userParams + mapOf("pn" to pn.toString(), "rn" to BODIAN_PLAYLIST_PAGE_SIZE.toString()),
                    auth = auth,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (pn == 1) throw error else break
            }
            val createdRows = createdData.bodianArray("playLists", "list")
            val createdIds = bodianRowIds(createdRows)
            if (createdRows.isEmpty() || (prevCreatedIds.isNotEmpty() && createdIds == prevCreatedIds)) break
            createdRows.forEach { wire ->
                val rawId = wire.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString() ?: return@forEach
                val isFond = rawId == fondRawId
                if (isFond) {
                    val idx = result.indexOfFirst { it.favorite }
                    if (idx >= 0) {
                        parseBodianPlaylist(wire, forcedSource = BODIAN_SOURCE_OWN, owned = true, favorite = true)?.let { enriched ->
                            result[idx] = enriched.copy(
                                name = result[idx].name.ifBlank { enriched.name },
                                artworkUrl = result[idx].artworkUrl.ifBlank { enriched.artworkUrl },
                                trackCount = maxOf(result[idx].trackCount, enriched.trackCount),
                            )
                        }
                    }
                    return@forEach
                }
                if (seenRawIds.add(rawId)) {
                    parseBodianPlaylist(wire, forcedSource = BODIAN_SOURCE_OWN, owned = true, favorite = false)?.let { result += it }
                }
            }
            val continueCreated = shouldContinueBodianPlaylistPagination(
                pageNum = pn,
                pageSize = BODIAN_PLAYLIST_PAGE_SIZE,
                rawBatchSize = createdRows.size,
                totalCount = createdData.bodianInt("total"),
                previousPageIds = prevCreatedIds,
                currentPageIds = createdIds,
                maxPages = 10,
            )
            prevCreatedIds = createdIds
            if (!continueCreated) break
        }

        runCatching {
            var prevCollectedIds = emptyList<Long>()
            for (pn in 1..20) {
                val collected = bodianApi.get(
                    path = "service/collect/$BODIAN_SOURCE_OTHERS/list",
                    params = userParams + mapOf("pn" to pn.toString(), "rn" to BODIAN_PLAYLIST_PAGE_SIZE.toString()),
                    auth = auth,
                )
                val rows = collected.bodianArray("playLists", "list")
                val rowIds = bodianRowIds(rows)
                if (rows.isEmpty() || (prevCollectedIds.isNotEmpty() && rowIds == prevCollectedIds)) break
                rows.forEach { wire ->
                    val rawId = wire.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString() ?: return@forEach
                    val st = wire.bodianInt("sourceType", "source") ?: BODIAN_SOURCE_OTHERS
                    if (st != BODIAN_SOURCE_ALBUM && st != BODIAN_SOURCE_ARTIST && seenRawIds.add("c:$rawId")) {
                        val effectiveSource = st.takeIf { it > 0 } ?: BODIAN_SOURCE_OTHERS
                        parseBodianPlaylist(wire, forcedSource = effectiveSource, owned = false, favorite = false)?.let {
                            result += it
                        }
                    }
                }
                val continueCollected = shouldContinueBodianPlaylistPagination(
                    pageNum = pn,
                    pageSize = BODIAN_PLAYLIST_PAGE_SIZE,
                    rawBatchSize = rows.size,
                    totalCount = collected.bodianInt("total"),
                    previousPageIds = prevCollectedIds,
                    currentPageIds = rowIds,
                    maxPages = 20,
                )
                prevCollectedIds = rowIds
                if (!continueCollected) break
            }
        }
        return result
    }

    private suspend fun loadBodianPlaylistSongs(
        playlist: PlatformPlaylist,
        cookie: String,
    ): Pair<PlatformPlaylist, List<Song>> {
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val parsed = parseBodianPlaylistId(playlist.id) ?: error("波点歌单编号无效")
        val sourceOrder = listOf(parsed.sourceType, BODIAN_SOURCE_OWN, BODIAN_SOURCE_OTHERS, BODIAN_SOURCE_LIKED)
            .filter { it > 0 }
            .distinct()
        var infoObj: JsonObject? = null
        var matchedSource = if (playlist.owned || playlist.favorite) BODIAN_SOURCE_OWN else BODIAN_SOURCE_OTHERS
        for (st in sourceOrder) {
            try {
                val candidate = bodianApi.get("service/playlist/info/${parsed.rawId}", mapOf("source" to st.toString()), auth)
                val candidateName = candidate.bodianText("name", "title")
                if (candidateName.isBlank()) continue
                val candidateCount = candidate.bodianInt("musicCount", "musicCnt", "musicnum", "musicNum", "songCount", "total") ?: 0
                if (infoObj == null || candidateCount > 0) {
                    infoObj = candidate
                    matchedSource = st
                }
                if (candidateCount > 0) break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BodianApiException) {
                continue
            }
        }
        val loaded = fetchAllBodianPlaylistSongs(
            api = bodianApi,
            rawId = parsed.rawId,
            sourceOrder = sourceOrder,
            preferredSource = matchedSource,
            auth = auth,
        )
        val songs = loaded.songs
        val resolvedSource = loaded.effectiveSource
        val updatedMeta = infoObj?.let { info ->
            val creatorId = info.bodianLong("creatorId", "creator_id")?.toString()
            val isOwned = playlist.owned || playlist.favorite || creatorId == auth.uid
            parseBodianPlaylist(
                wire = info,
                forcedSource = if (isOwned) BODIAN_SOURCE_OWN else resolvedSource,
                owned = isOwned,
                favorite = playlist.favorite,
            )?.copy(
                id = playlist.id,
                trackCount = songs.size,
                artworkUrl = bodianArtworkUrl(info.bodianText("pic")).ifBlank { playlist.artworkUrl },
            )
        } ?: playlist.copy(trackCount = songs.size)
        return updatedMeta to songs
    }

    private suspend fun bodianCreatePlaylist(name: String, cookie: String): PlatformPlaylist {
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val data = bodianApi.post(
            path = "service/playlist",
            body = buildJsonObject {
                put("name", name)
                put("private", false)
            },
            auth = auth,
        )
        val rawId = data.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString()
            ?: error("波点音乐未返回新建歌单编号")
        return PlatformPlaylist(
            source = MusicSource.BODIAN,
            id = bodianPlaylistId(BODIAN_SOURCE_OWN, rawId),
            name = name,
            trackCount = 0,
            writable = true,
            owned = true,
            platformData = mapOf(
                BODIAN_PLAYLIST_RAW_ID_KEY to rawId,
                BODIAN_PLAYLIST_SOURCE_KEY to BODIAN_SOURCE_OWN.toString(),
            ),
        )
    }

    private suspend fun bodianDeletePlaylist(playlist: PlatformPlaylist, cookie: String) {
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val parsed = parseBodianPlaylistId(playlist.id) ?: error("波点歌单编号无效")
        bodianApi.delete(
            path = "service/playlist",
            body = buildJsonObject {
                put("playlistIds", buildJsonArray { add(JsonPrimitive(parsed.rawId.toLong())) })
            },
            auth = auth,
        )
    }

    private suspend fun bodianAddSong(playlist: PlatformPlaylist, song: Song, cookie: String) {
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val parsed = parseBodianPlaylistId(playlist.id) ?: error("波点歌单编号无效")
        val trackId = bodianTrackId(song)?.toLongOrNull() ?: error("缺少有效的波点歌曲编号")
        bodianApi.post(
            path = "service/playlist/music",
            body = buildJsonObject {
                put("playListId", parsed.rawId.toLong())
                put("musicIdList", buildJsonArray { add(JsonPrimitive(trackId)) })
            },
            auth = auth,
        )
    }

    private suspend fun bodianRemoveSong(playlist: PlatformPlaylist, song: Song, cookie: String) {
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val parsed = parseBodianPlaylistId(playlist.id) ?: error("波点歌单编号无效")
        val trackId = bodianTrackId(song)?.toLongOrNull() ?: error("缺少有效的波点歌曲编号")
        bodianApi.post(
            path = "service/playlist/music/delete",
            body = buildJsonObject {
                put("playListId", parsed.rawId.toLong())
                put("musicIdList", buildJsonArray { add(JsonPrimitive(trackId)) })
            },
            auth = auth,
        )
    }

    private suspend fun bodianSetLiked(song: Song, target: Boolean, cookie: String) {
        val auth = parseBodianAuth(cookie) ?: error("请先登录波点音乐")
        val trackId = bodianTrackId(song)?.toLongOrNull() ?: error("缺少有效的波点歌曲编号")
        val fondId = bodianFondPlaylistId(auth).toLongOrNull() ?: error("当前波点账号尚未初始化红心歌单")
        bodianApi.post(
            path = if (target) "service/playlist/music" else "service/playlist/music/delete",
            body = buildJsonObject {
                put("playListId", fondId)
                put("musicIdList", buildJsonArray { add(JsonPrimitive(trackId)) })
            },
            auth = auth,
        )
    }

    private suspend fun bodianIsSongLiked(song: Song): Boolean {
        val trackId = bodianTrackId(song) ?: return false
        val cookie = requireCookie(MusicSource.BODIAN)
        val auth = parseBodianAuth(cookie) ?: return false
        val fondId = bodianFondPlaylistId(auth)
        if (fondId.isBlank()) return false
        var prevIds = emptyList<Long>()
        for (pn in 1..BODIAN_PLAYLIST_MAX_PAGES) {
            val page = bodianApi.get(
                path = "service/playlist/$fondId/musicList",
                params = mapOf("pn" to pn.toString(), "rn" to BODIAN_PLAYLIST_PAGE_SIZE.toString(), "source" to BODIAN_SOURCE_OWN.toString()),
                auth = auth,
            )
            val batch = page.bodianArray("list", "musicList")
            if (batch.any { it.bodianLong("id", "musicId")?.toString() == trackId }) return true
            val pageIds = bodianRowIds(batch)
            val continueMore = shouldContinueBodianPlaylistPagination(
                pageNum = pn,
                pageSize = BODIAN_PLAYLIST_PAGE_SIZE,
                rawBatchSize = batch.size,
                totalCount = page.bodianInt("total"),
                previousPageIds = prevIds,
                currentPageIds = pageIds,
            )
            prevIds = pageIds
            if (!continueMore) break
        }
        return false
    }

    private suspend fun bodianCollectState(sourceType: Int, rawId: String, auth: BodianAuth): Boolean {
        val data = bodianApi.get(
            path = "service/collect/multipleState",
            params = mapOf("source" to sourceType.toString(), "sourceIds" to rawId),
            auth = auth,
        )
        return data.bodianArray("result", "list").any { row ->
            row.bodianLong("id", "sourceId")?.toString() == rawId && row.bodianBool("collect", "isCollect", "collected") == true
        }
    }

    private suspend fun bodianCollectWrite(sourceType: Int, rawId: String, collect: Boolean, auth: BodianAuth) {
        val rawLong = rawId.toLongOrNull() ?: error("波点收藏目标编号无效")
        val uidLong = auth.uid.toLongOrNull() ?: error("波点音乐账号信息无效")
        bodianApi.post(
            path = "service/collect",
            body = buildJsonObject {
                put("source", sourceType)
                put("sourceId", buildJsonArray { add(JsonPrimitive(rawLong)) })
                put("op", if (collect) 1 else 2)
                put("uid", uidLong)
                put("token", auth.token)
            },
            auth = auth,
        )
    }

    private fun inspectSession(source: MusicSource, cookie: String): PlatformSession {
        val map = cookieMap(cookie)
        return when (source) {
            MusicSource.QQ -> {
                val uin = qqUin(cookie)
                val key = map["qm_keyst"] ?: map["qqmusic_key"] ?: map["music_key"] ?: map["musickey"]
                    ?: map["p_skey"] ?: map["skey"]
                val nickname = qqCookieNickname(map, uin)
                val avatar = listOf("qqmusic_avatar", "avatar", "avatarUrl", "headpic")
                    .firstNotNullOfOrNull { map[it]?.takeIf(String::isNotBlank) }
                    ?.let(Uri::decode)?.let(::normalizeArtwork)
                    ?: uin.takeIf(String::isNotBlank)?.let { "https://q1.qlogo.cn/g?b=qq&nk=$it&s=100" }.orEmpty()
                val vipRaw = listOf("vipType", "vip_type", "viptype")
                    .firstNotNullOfOrNull { keyName -> map[keyName]?.toIntOrNull() }
                PlatformSession(source, uin.isNotBlank() && !key.isNullOrBlank(), !map["qm_keyst"].isNullOrBlank(), uin,
                    if (uin.isBlank() || key.isNullOrBlank()) "QQ 扫码登录票据不完整" else if (map["qm_keyst"].isNullOrBlank()) "已登录，但缺少 QQ 音乐播放票据 qm_keyst" else "",
                    nickname = nickname,
                    avatarUrl = avatar,
                    vipType = vipRaw ?: 0,
                    vipKnown = vipRaw != null,
                )
            }
            MusicSource.KUGOU -> runCatching { kugouAuth(cookie) }.fold(
                {
                    val nickname = listOf("nickname", "username", "nick", "user_name")
                        .firstNotNullOfOrNull { key -> map[key]?.takeIf(String::isNotBlank) }
                        ?.let(::decodeKugouCookieValue).orEmpty()
                    val avatar = listOf("pic", "avatar", "avatarUrl", "headpic", "user_pic")
                        .firstNotNullOfOrNull { key -> map[key]?.takeIf(String::isNotBlank) }
                        ?.let(::decodeKugouCookieValue)?.let(::normalizeArtwork).orEmpty()
                    val vipRaw = listOf("vip_type", "vipType", "viptype", "role")
                        .firstNotNullOfOrNull { key -> map[key]?.toIntOrNull() }
                    PlatformSession(
                        source, true, true, it.userId,
                        nickname = nickname,
                        avatarUrl = avatar,
                        vipType = vipRaw ?: 0,
                        vipKnown = vipRaw != null,
                        kugouEdition = KugouClientEdition.fromStoredValue(map[KugouClientEdition.CookieKey]),
                    )
                },
                { PlatformSession(source, false, false, message = it.message.orEmpty()) },
            )
            MusicSource.QISHUI -> {
                val logged = listOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt", "uid_tt", "uid_tt_ss").any { !map[it].isNullOrBlank() }
                PlatformSession(source, logged, logged, message = if (logged) "" else "请使用汽水音乐扫码登录")
            }
            MusicSource.BODIAN -> {
                val auth = parseBodianAuth(cookie)
                if (auth != null) {
                    PlatformSession(
                        source = source,
                        loggedIn = true,
                        writeReady = true,
                        userId = auth.uid,
                        nickname = auth.nickname,
                        avatarUrl = auth.avatarUrl,
                        vipType = auth.vipType,
                        vipKnown = auth.vipKnown,
                    )
                } else {
                    PlatformSession(source, false, false, message = "请使用波点音乐扫码登录")
                }
            }
            else -> PlatformSession(source, false, false)
        }
    }

    private suspend fun requireCookie(source: MusicSource, expectedOwner: String? = null): String {
        val cookie = decryptCookie(context.platformAccountStore.data.first(), source)
        check(cookie.isNotBlank()) { "请先登录${source.displayName}" }
        // Validate the same immutable cookie that will be sent, after the DataStore suspension.
        check(expectedOwner == null || (expectedOwner.isNotBlank() && inspectSession(source, cookie).userId == expectedOwner)) {
            "音乐账号已切换，请重试"
        }
        return cookie
    }

    private fun decryptCookie(prefs: Preferences, source: MusicSource): String {
        val encrypted = prefs[keyFor(source)] ?: run {
            decryptedCookieCache.remove(source)
            return ""
        }
        decryptedCookieCache[source]?.takeIf { it.first == encrypted }?.let { return it.second }
        val decrypted = runCatching { crypto.decrypt(encrypted) }.getOrDefault("")
        if (decrypted.isNotEmpty()) {
            decryptedCookieCache[source] = encrypted to decrypted
        }
        return decrypted
    }

    private fun keyFor(source: MusicSource) = when (source) {
        MusicSource.QQ -> Keys.QQ
        MusicSource.KUGOU -> Keys.KUGOU
        MusicSource.QISHUI -> Keys.QISHUI
        MusicSource.BODIAN -> Keys.BODIAN
        else -> error("Unsupported cookie source")
    }

    private fun kugouEditionKey(edition: KugouClientEdition) = when (edition) {
        KugouClientEdition.STANDARD -> Keys.KUGOU_STANDARD
        KugouClientEdition.CONCEPT -> Keys.KUGOU_CONCEPT
    }

    private fun normalizeCookies(parts: List<String>): String {
        val merged = linkedMapOf<String, String>()
        parts.flatMap { it.split(';') }.forEach { raw ->
            val i = raw.indexOf('='); if (i <= 0) return@forEach
            val name = raw.substring(0, i).trim(); val value = raw.substring(i + 1).trim()
            if (name.isNotBlank() && value.isNotBlank()) merged[name] = value
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun qqUin(cookie: String): String {
        val map = cookieMap(cookie)
        return listOf("wxuin", "uin", "qqmusic_uin", "musicid", "userid")
            .firstNotNullOfOrNull { map[it]?.takeIf(String::isNotBlank) }.orEmpty()
            .removePrefix("o").trimStart('0').filter(Char::isDigit)
    }

    private fun qqCookieNickname(values: Map<String, String>, uin: String): String =
        resolveQqCookieNickname(values, uin)
    private fun Song.platformKey() = stableKey
    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.array(key: String) = this[key] as? JsonArray
    private fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.number(key: String) = this[key]?.jsonPrimitive?.intOrNull ?: 0
    private fun JsonObject.numberOf(vararg keys: String) = keys.firstNotNullOfOrNull {
        this[it]?.jsonPrimitive?.intOrNull
    } ?: 0
    private fun JsonObject.firstText(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
        text(key)?.trim()?.takeIf(String::isNotBlank)
    }
    private fun JsonObject.firstLong(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
        this[key]?.jsonPrimitive?.longOrNull ?: text(key)?.toLongOrNull()
    }
    private fun findFirstArray(element: JsonElement, keys: Set<String>): JsonArray {
        if (element is JsonObject) {
            keys.forEach { key -> (element[key] as? JsonArray)?.let { if (it.isNotEmpty()) return it } }
            element.values.forEach { child -> findFirstArray(child, keys).let { if (it.isNotEmpty()) return it } }
        }
        if (element is JsonArray) element.forEach { child -> findFirstArray(child, keys).let { if (it.isNotEmpty()) return it } }
        return JsonArray(emptyList())
    }

    private fun findText(element: JsonElement, keys: Set<String>): String? {
        if (element is JsonObject) {
            keys.forEach { key -> (element[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)?.let { return it } }
            element.values.forEach { child -> findText(child, keys)?.let { return it } }
        }
        return null
    }

    private fun findLong(element: JsonElement, keys: Set<String>): Long? {
        if (element is JsonObject) {
            keys.forEach { key ->
                val value = element[key] as? JsonPrimitive
                (value?.longOrNull ?: value?.contentOrNull?.toLongOrNull())?.let { return it }
            }
            element.values.forEach { child -> findLong(child, keys)?.let { return it } }
        }
        if (element is JsonArray) {
            element.forEach { child -> findLong(child, keys)?.let { return it } }
        }
        return null
    }

    private fun findMaxLong(element: JsonElement, keys: Set<String>): Long? {
        val values = mutableListOf<Long>()
        fun visit(value: JsonElement) {
            when (value) {
                is JsonObject -> {
                    keys.forEach { key ->
                        val primitive = value[key] as? JsonPrimitive
                        (primitive?.longOrNull ?: primitive?.contentOrNull?.toLongOrNull())?.let(values::add)
                    }
                    value.values.forEach(::visit)
                }
                is JsonArray -> value.forEach(::visit)
                else -> Unit
            }
        }
        visit(element)
        return values.maxOrNull()
    }

    private fun jsonContainsExactText(element: JsonElement, target: String): Boolean {
        if (target.isBlank()) return false
        return when (element) {
            is JsonPrimitive -> element.contentOrNull == target
            is JsonObject -> element.entries.any { (key, value) -> key == target || jsonContainsExactText(value, target) }
            is JsonArray -> element.any { jsonContainsExactText(it, target) }
        }
    }

    private fun checkApiSuccess(root: JsonObject, message: String) {
        val code = root["code"]?.jsonPrimitive?.longOrNull ?: root["status"]?.jsonPrimitive?.longOrNull
            ?: root["status_code"]?.jsonPrimitive?.longOrNull ?: 0L
        check(code == 0L || code == 1L || code == 200L) { "$message（code=$code）" }
    }

    private fun checkKugouApiSuccess(root: JsonObject, message: String) {
        val data = root.obj("data")
        val status = root.firstLong("status") ?: data?.firstLong("status")
        val errorCode = root.firstLong("error_code", "errcode", "errorCode")
            ?: data?.firstLong("error_code", "errcode", "errorCode")
        val detail = root.firstText("error", "msg", "message")
            ?: data?.firstText("error", "msg", "message")
            ?: ""
        check(kugouApiResponseSucceeded(root)) {
            buildString {
                append(message)
                if (detail.isNotBlank()) append("：").append(detail)
                else append("（status=").append(status).append(", code=").append(errorCode).append(')')
            }
        }
    }

    /** Safe response receipt for UI diagnostics: never includes URL, token, cookie, or response body. */
    private fun kugouResponseSummary(root: JsonObject): String {
        val data = root.obj("data")
        val status = root.firstLong("status") ?: data?.firstLong("status")
        val errorCode = root.firstLong("error_code", "errcode", "errorCode")
            ?: data?.firstLong("error_code", "errcode", "errorCode")
        val message = (root.firstText("error", "msg", "message")
            ?: data?.firstText("error", "msg", "message"))
            ?.replace(Regex("(?i)(token|signature|cookie)=[^&;\\s]+"), "$1=***")
            ?.take(120)
            .orEmpty()
        return buildList {
            status?.let { add("status=$it") }
            errorCode?.let { add("code=$it") }
            if (message.isNotBlank()) add(message)
        }.ifEmpty { listOf("酷狗未返回业务状态码") }.joinToString(", ")
    }



    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val FORM_TEXT = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
        val KUGOU_DELETE_RANDOM = SecureRandom()
        val KUGOU_DELETE_PUBLIC_KEY by lazy {
            val encoded = Base64.getDecoder().decode(KUGOU_LITE_RSA_PUBLIC_KEY)
            KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encoded))
        }
        const val KUGOU_CLOUD_PREFIX = "cloudlist:"
        const val PLAYLIST_CACHE_MS = 10 * 60_000L
        const val PLAYLIST_SONG_CACHE_MS = 10 * 60_000L
        const val DAILY_SONG_CACHE_MS = 10 * 60_000L
        const val KUGOU_LITE_RSA_PUBLIC_KEY =
            "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDECi0Np2UR87scwrvTr72L6oO01rBbbBPriSDFPxr3Z5syug0O24QyQO8bg27+0+4kBzTBTBOZ/WWU0WryL1JSXRTXLgFVxtzIY41Pe7lPOgsfTCn5kZcvKhYKJesKnnJDNr5/abvTGf+rHG3YRwsCHcQ08/q6ifSioBszvb3QiwIDAQAB"
        const val KUGOU_ANDROID_UA = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi"
        const val KUGOU_PC_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
        const val QQ_PC_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        const val QISHUI_PC_USER_AGENT = "LunaPC/3.7.0(452316191)"
        private val SHANGHAI_ZONE = java.time.ZoneId.of("Asia/Shanghai")
    }
}

internal class PlatformSecretCrypto {
    private val alias = "songguo_platform_accounts_v1"
    @Volatile
    private var cachedKey: SecretKey? = null

    private fun key(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey?.let { return@synchronized it }
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val resolved = (store.getKey(alias, null) as? SecretKey)
                ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                    init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                    generateKey()
                }
            cachedKey = resolved
            resolved
        }
    }
    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val payload = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(payload)
    }
    fun decrypt(value: String): String {
        val payload = Base64.getDecoder().decode(value)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, payload.copyOfRange(0, 12)))
        }
        return String(cipher.doFinal(payload.copyOfRange(12, payload.size)), Charsets.UTF_8)
    }
}
