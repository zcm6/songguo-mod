package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.util.RecentAccessIndex
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun qishuiAccountUrl(path: String, parameters: Map<String, String>, itemTypes: List<String> = emptyList()): HttpUrl {
    val url = "https://api.qishui.com".toHttpUrl().newBuilder().encodedPath(path)
    parameters.forEach { (key, value) -> url.addQueryParameter(key, value) }
    itemTypes.forEach { url.addQueryParameter("item_types", it) }
    return url.build()
}

internal class QishuiAccountPlaylists(
    private val accountId: String,
    private val generation: String,
    private val get: suspend (String, Map<String, String>) -> JsonObject,
) {
    suspend fun directory(): QishuiLibraryCollection {
        val directory = readQishuiDirectory(accountId) { cursor ->
            get("/luna/pc/me/playlist", mapOf("aid" to "386088", "version_code" to "30020100", "cursor" to cursor, "count" to "50"))
        }
        return directory.copy(rows = directory.rows.map { it.bindQishuiDirectory(generation, accountId) })
    }

    suspend fun detail(row: PlatformPlaylist): PlatformPlaylist {
        if (!row.belongsToQishuiLibrary(accountId, generation)) throw CancellationException("汽水账号已切换")
        val id = row.qishuiNativePlaylistId ?: error("此项没有汽水原生歌单标识")
        return readQishuiAccountPlaylist(row) { cursor ->
            get("/luna/pc/playlist/detail", mapOf("aid" to "386088", "playlist_id" to id, "cursor" to cursor, "count" to "100"))
        }
    }
}

/** The login generation is a digest of randomized ciphertext, independent of the public user ID. */
@Serializable
internal data class QishuiProfile(
    val generation: String,
    val userId: String,
    val nickname: String = "",
    val avatarUrl: String = "",
    val vipType: Int? = null,
    val verifiedDirectoryId: Boolean = false,
) {
    fun applyTo(base: PlatformSession?): PlatformSession? {
        if (base == null || !validQishuiId(userId) || !base.acceptsQishuiIdentity(generation, userId)) return null
        // Older profiles could store sec_uid or open_id. Keep their display fields for this login,
        // and wait for the account service to identify the directory before selecting its cache.
        return base.copy(userId = if (verifiedDirectoryId) userId else base.userId, nickname = nickname.ifBlank { base.nickname },
            avatarUrl = avatarUrl.ifBlank { base.avatarUrl }, vipType = vipType ?: base.vipType,
            vipKnown = vipType != null || base.vipKnown, qishuiDirectoryIdVerified = verifiedDirectoryId || base.qishuiDirectoryIdVerified)
    }
}

internal fun PlatformSession.acceptsQishuiIdentity(generation: String, identifiedId: String): Boolean =
    source == MusicSource.QISHUI && loggedIn && generation.isNotBlank() && credentialGeneration == generation &&
        (userId.isBlank() || userId == identifiedId)

private fun JsonObject.text(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
}

internal fun validQishuiId(id: String): Boolean = id.isNotBlank() && id == id.trim() &&
    id.lowercase() !in setOf("0", "-1", "null", "undefined", "true", "false") && id.none(Char::isISOControl)

private fun JsonObject.id(vararg keys: String): String? = keys.firstNotNullOfOrNull { key -> text(key)?.takeIf(::validQishuiId) }

private fun JsonElement?.flag(): Boolean? = when ((this as? JsonPrimitive)?.contentOrNull) {
    "true", "1" -> true
    "false", "0" -> false
    else -> null
}

internal fun qishuiArtwork(value: JsonElement?): String? {
    fun url(raw: JsonElement?): HttpUrl? {
        val text = (raw as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
        return (if (text.startsWith("//")) "https:$text" else text).toHttpUrlOrNull()
    }
    if (value !is JsonObject) return url(value)?.toString()
    (listOfNotNull(value["url"]) + (value["url_list"] as? JsonArray).orEmpty())
        .firstNotNullOfOrNull(::url)?.let { return it.toString() }
    val uri = value.text("uri")?.trim('/')?.takeIf { it.isNotEmpty() && it.split('/').none { part -> part in setOf(".", "..", "") } }
    val template = value.text("template_prefix")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) }
    val urls = (value["urls"] as? JsonArray).orEmpty().mapNotNull(::url)
    urls.firstOrNull { it.pathSegments.last().isNotEmpty() }?.let { return it.toString() }
    if (uri == null) return null
    val base = urls.firstOrNull() ?: if (template != null) "https://p3-luna.douyinpic.com/img/".toHttpUrl() else return null
    val image = if (template == null) "$uri~c5_512x512.jpg" else "$uri~$template-resize:512:512.png"
    return base.newBuilder().addPathSegments(image).build().toString()
}

/** User-facing messages are application text. Only numeric provider status codes may be included. */
internal class QishuiBusinessRejection private constructor(message: String, val code: Long? = null) : IllegalStateException(message) {
    companion object {
        fun declined(code: Long? = null) = QishuiBusinessRejection(
            if (code == null) "汽水音乐未接受该请求" else "汽水音乐未接受该请求（业务码 $code）", code)

        fun httpDenied(code: Int) = QishuiBusinessRejection(when (code) {
            401 -> "汽水音乐登录授权失效，请重新登录（HTTP 401）"
            403 -> "汽水音乐未授权本次红心操作（HTTP 403）"
            429 -> "汽水音乐限制了请求频率，请稍后重试（HTTP 429）"
            else -> "汽水音乐未接受本次红心操作（HTTP $code）"
        })

        fun loginRequired() = QishuiBusinessRejection("请先在松果的账号入口登录汽水音乐")

        fun heartDirectoryUnavailable() = QishuiBusinessRejection("汽水尚未确认当前账号的红心歌单，请在音乐库刷新歌单目录")

        fun stateUnavailable() = QishuiBusinessRejection("汽水音乐未能确认这首歌的红心状态，请在音乐库刷新收藏歌曲")

        fun readFailed(code: Int) = QishuiBusinessRejection(when (code) {
            401 -> "汽水音乐登录授权失效，请在账号入口重新登录（HTTP 401）"
            403 -> "汽水音乐未授权读取红心状态（HTTP 403）"
            429 -> "汽水音乐限制了请求频率，请稍后刷新收藏歌曲（HTTP 429）"
            else -> "汽水红心状态读取失败，请刷新收藏歌曲（HTTP $code）"
        })

        fun unconfirmed(acknowledged: Boolean) = QishuiBusinessRejection(
            if (acknowledged) "汽水已接收请求，红心更改尚未确认，请在音乐库刷新收藏歌曲"
            else "汽水红心操作结果未确认，请在音乐库刷新收藏歌曲")
    }
}

/** An identified, structurally valid read can carry data without a receipt. Writes need explicit success. */
internal fun qishuiBusinessSuccess(root: JsonObject): Boolean {
    val payload = listOfNotNull(root, root["data"] as? JsonObject)
    var invalid = false
    val status = payload + payload.flatMap { obj ->
        listOf("status_info", "base_resp", "BaseResp").mapNotNull { key ->
            val value = obj[key] ?: return@mapNotNull null
            (value as? JsonObject).also { if (it == null) invalid = true }
        }
    }
    var confirmed = false
    for (obj in status) {
        for (key in listOf("status_code", "code", "error_code", "err_no", "err_code", "errno", "errcode", "errorCode", "status", "StatusCode")) {
            val raw = obj[key] ?: continue
            val code = (raw as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            when (code) {
                null -> invalid = true
                0L -> confirmed = true
                else -> throw QishuiBusinessRejection.declined(code)
            }
        }
        obj["success"]?.let {
            when (it.flag()) {
                true -> confirmed = true
                false -> throw QishuiBusinessRejection.declined()
                null -> invalid = true
            }
        }
        val error = obj["error"]
        if (error != null && error !== JsonNull && !(error is JsonPrimitive && error.content in setOf("", "0", "false")) ||
            obj.text("message")?.lowercase() in setOf("error", "fail", "failed")) {
            throw QishuiBusinessRejection.declined()
        }
    }
    check(!invalid) { "汽水音乐响应状态无效" }
    return confirmed
}

internal fun requireQishuiWriteSuccess(root: JsonObject) {
    val data = root["data"]
    check(qishuiBusinessSuccess(root) && (data == null || data === JsonNull || data is JsonObject)) {
        "汽水音乐未返回收藏确认，请刷新红心状态"
    }
}

private fun qishuiPayload(root: JsonObject): JsonObject {
    qishuiBusinessSuccess(root)
    return root["data"]?.let { it as? JsonObject ?: error("汽水音乐响应数据无效") } ?: root
}

internal class QishuiGuestProfile : IllegalStateException("汽水账号资料缺少用户 ID")

internal fun parseQishuiProfile(root: JsonObject, generation: String): QishuiProfile {
    val data = qishuiPayload(root)
    fun JsonObject.profileObject(key: String) = get(key)?.takeUnless { it === JsonNull }
        ?.let { it as? JsonObject ?: error("汽水账号资料无效") }
    val envelope = listOf("my_info", "myInfo", "user", "user_info", "userInfo", "account", "me")
        .firstNotNullOfOrNull { key -> data.profileObject(key) }
    val profile = envelope?.profileObject("user_info") ?: envelope?.profileObject("user") ?: envelope ?: data
    val userIds = listOfNotNull(profile, envelope, data).flatMap { obj ->
        listOf("user_id", "userId", "uid").mapNotNull { obj.id(it) }
    }.distinct()
    check(userIds.size <= 1) { "汽水账号资料标识不一致" }
    // The signed-in profile and playlist owner share an ID namespace. open_id and sec_uid use other namespaces.
    val nativeId = profile.id("id")?.takeIf { envelope != null }
    check(nativeId == null || userIds.isEmpty() || userIds.single() == nativeId) { "汽水账号资料标识不一致" }
    val id = nativeId ?: userIds.singleOrNull() ?: run {
        // A broken envelope or an arbitrary JSON object is not proof of logout.
        val fields = listOfNotNull(profile, envelope, data).flatMap { obj ->
            listOf("user_id", "userId", "uid").mapNotNull { obj[it] }
        } + listOfNotNull(profile["id"].takeIf { envelope != null })
        check(fields.all { it is JsonPrimitive && it.content in setOf("", "0", "-1", "null") })
        check(envelope != null || fields.isNotEmpty() || qishuiBusinessSuccess(root) ||
            data["is_login"].flag() == false || data["is_guest"].flag() == true)
        throw QishuiGuestProfile()
    }
    val nickname = profile.text("nickname", "nick_name", "nickName", "display_name", "displayName", "name", "public_name", "douyin_id")
    val avatar = listOf("larger_avatar_url", "medium_avatar_url", "avatar_url", "thumb_avatar_url", "url_avatar", "avatarUrl", "avatar", "user_avatar", "pic", "icon")
        .firstNotNullOfOrNull { qishuiArtwork(profile[it]) }
    val vip = listOfNotNull(profile, profile["vip_info"] as? JsonObject, profile["member_info"] as? JsonObject,
        profile["vip"] as? JsonObject, data["vip"] as? JsonObject, data)
        .firstNotNullOfOrNull { obj ->
            val explicitType = obj.text("vip_type", "vipType", "vip_level", "vipLevel", "member_type", "memberType")
                ?.toIntOrNull()?.takeIf { it >= 0 }
            val explicitFlag = obj["is_vip"].flag() ?: obj["vip"].flag()
            when {
                explicitType != null -> explicitType
                explicitFlag == true -> qishuiVipStageToType(obj.text("vip_stage", "vipStage")) ?: 1
                explicitFlag == false -> 0
                else -> qishuiVipStageToType(obj.text("vip")) ?: obj.text("vip")?.toIntOrNull()?.takeIf { it in 0..2 }
            }
        }
    return QishuiProfile(generation, id, nickname.orEmpty(), avatar.orEmpty(), vip, verifiedDirectoryId = true)
}

private const val QISHUI_MAX_PAGES = 500
private const val QISHUI_MAX_ITEMS = 25_000

private fun JsonObject.qishuiCursor(): String? {
    val raw = this["next_cursor"] ?: this["cursor"] ?: return null
    if (raw === JsonNull) return ""
    check(raw is JsonPrimitive && (raw.isString || raw.content.toLongOrNull()?.let { it >= 0 } == true)) { "汽水音乐分页游标无效" }
    return raw.content.also { check(it.length <= 8192 && it.none(Char::isISOControl)) { "汽水音乐分页游标无效" } }
}

internal suspend fun readQishuiPages(
    arrayKeys: List<String>,
    load: suspend (String) -> JsonObject,
    pcList: Boolean = false,
    allowEmptyCollection: Boolean = false,
    consume: (JsonElement) -> Unit,
) {
    val cursors = mutableSetOf("")
    var cursor = ""
    var count = 0L
    var total: Long? = null
    while (true) {
        val root = load(cursor)
        val data = qishuiPayload(root)
        val page = if (data === root) data else JsonObject(root + data)
        val hasMore = page["has_more"]?.let { it.flag() ?: error("汽水音乐分页标记无效") }
        val next = page.qishuiCursor()
        val pageTotal = listOf("total_num", "total_count", "total").firstNotNullOfOrNull { key ->
            page[key]?.let { (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { n -> n >= 0 }
                ?: error("汽水音乐列表总数无效") }
        }
        val arrayKey = arrayKeys.firstOrNull(data::containsKey)
        val rows = when {
            arrayKey != null -> data[arrayKey] as? JsonArray ?: error("汽水音乐列表格式无效")
            allowEmptyCollection && hasMore != true -> {
                val field = page["next_cursor"] ?: page["cursor"]
                val terminalCursorValue = next == "" || next == "0" || next == "-1" || next == cursor
                val terminalCursor = field != null && field !== JsonNull && terminalCursorValue
                val emptyPcArtistFirstPage = cursor.isEmpty() && pcList && hasMore != true &&
                    pageTotal == null && "artists" in arrayKeys && page["status_info"] is JsonObject
                val advancingCursor = !emptyPcArtistFirstPage && !next.isNullOrEmpty() && !terminalCursorValue
                val omittedEmpty = if (cursor.isEmpty()) {
                    pageTotal == 0L || pageTotal == null && (qishuiBusinessSuccess(page) ||
                        hasMore == false ||
                        ("mixed_collections" in arrayKeys || "artists" in arrayKeys) && page["status_info"] is JsonObject)
                } else hasMore == false || terminalCursor
                check(omittedEmpty && !advancingCursor) { "汽水音乐响应缺少可确认的列表终页" }
                JsonArray(emptyList())
            }
            else -> error("汽水音乐响应缺少列表")
        }
        if (pageTotal != null) {
            check(total == null || total == pageTotal) { "汽水音乐列表已变化，请刷新后重试" }
            total = pageTotal
        }
        count += rows.size
        check(count <= QISHUI_MAX_ITEMS) { "汽水音乐列表超出可读取范围" }
        rows.forEach(consume)
        check(total == null || count <= total) { "汽水音乐列表总数不一致" }
        val more = hasMore ?: when {
            pcList || arrayKey == "mixed_collections" || total == count -> false
            !next.isNullOrBlank() && next != "0" -> true
            next != null || rows.isEmpty() -> false
            else -> error("汽水音乐未返回完整的分页信息")
        }
        if (!more) {
            check(total == null || count == total) { "汽水音乐列表尚未读取完整" }
            return
        }
        check(total == null || count < total) { "汽水音乐分页标记与总数不一致" }
        check(!next.isNullOrBlank() && next != "0" && cursors.add(next)) { "汽水音乐分页游标未推进" }
        check(cursors.size <= QISHUI_MAX_PAGES) { "汽水音乐分页超出可读取范围" }
        cursor = next
    }
}

internal data class QishuiFavoriteCollection(val trackIds: Set<String>, val allItemsRecognized: Boolean) {
    fun liked(trackId: String): Boolean? = when {
        trackId in trackIds -> true
        allItemsRecognized -> false
        else -> null
    }

    fun accept(state: FavoriteStateLedger, read: FavoriteStateLedger.ReadLease, now: Long): Boolean =
        state.acceptList(read, trackIds.mapTo(linkedSetOf()) { "QISHUI:$it" }, allItemsRecognized, now, currentMembers = true)
}

private val nonTrackTypes = setOf("album", "artist", "playlist", "episode", "podcast", "video")
private val mixedArrayKeys = listOf("mixed_collections", "media_list", "medias", "media", "items", "list")
private data class QishuiMedia(val type: String, val id: String?, val value: JsonObject)

/** A typed wrapper owns its ID. Album/artist credits of a track never establish collection membership. */
private fun qishuiMedia(raw: JsonElement, trackArray: Boolean = false): QishuiMedia? {
    val item = raw as? JsonObject ?: return null
    val media = (item["entity"] ?: item["media"])?.let { it as? JsonObject ?: return null } ?: item
    val types = listOf(item, media).distinct().flatMap { obj ->
        listOf("item_type", "media_type", "type").mapNotNull { key ->
            val rawType = obj[key] ?: return@mapNotNull null
            // A playlist's numeric type describes its purpose. The surrounding item_type identifies the entity.
            if (key == "type" && (rawType as? JsonPrimitive)?.contentOrNull?.toIntOrNull() != null) null
            else obj.text(key)?.lowercase() ?: return null
        }
    }.distinct()
    if (types.size > 1) return null
    val type = types.singleOrNull() ?: when {
        "track_wrapper" in media || "track" in media || "track_id" in media || trackArray -> "track"
        media.size == 1 -> nonTrackTypes.singleOrNull { media[it] is JsonObject } ?: return null
        else -> return null
    }
    if (type != "track" && type !in nonTrackTypes) return null
    if (("item_type" in item || "entity" in item) && type !in media && !(type == "track" && "track_wrapper" in media)) return null
    val value = when {
        type == "track" && ("track" in media || "track_wrapper" in media) -> (media["track"] as? JsonObject)
            ?: ((media["track_wrapper"] as? JsonObject)?.get("track") as? JsonObject) ?: return null
        type in media -> media[type] as? JsonObject ?: return null
        else -> media
    }
    val id = when {
        value !== media || trackArray -> value.id("${type}_id", "id")
        types.isNotEmpty() -> value.id("${type}_id", "media_id", "id")
        else -> value.id("${type}_id")
    }
    return QishuiMedia(type, id, value)
}

private fun collectQishuiTrack(raw: JsonElement, tracks: MutableSet<String>): Boolean {
    val media = qishuiMedia(raw) ?: return false
    if (media.type != "track") return true
    // A repeated track can indicate that pages overlapped while the collection was changing.
    return media.id?.let(tracks::add) == true
}

internal suspend fun readQishuiFavorites(load: suspend (String) -> JsonObject): QishuiFavoriteCollection {
    val tracks = linkedSetOf<String>()
    var recognized = true
    readQishuiPages(mixedArrayKeys, { cursor ->
        load(cursor).also { if ("mixed_collections" in qishuiPayload(it)) recognized = false }
    }) { raw ->
        if (!collectQishuiTrack(raw, tracks)) recognized = false
    }
    return QishuiFavoriteCollection(tracks, recognized)
}

internal fun qishuiCollectionKey(generation: String): String = "QISHUI:$generation:collection"

/** A new partial page can confirm its members. Older list and track checks can no longer prove current membership. */
internal class QishuiFavoriteChecks(private val recent: RecentAccessIndex<String>, generation: String) {
    val collectionKey = qishuiCollectionKey(generation)
    private val trackPrefix = "QISHUI:$generation:track:"

    fun isRecent(trackId: String): Boolean = recent.isRecent(collectionKey) || recent.isRecent(trackPrefix + trackId)

    fun recordRead(observed: QishuiFavoriteCollection?) {
        if (observed?.allItemsRecognized == true) {
            recent.mark(collectionKey)
        } else {
            recent.removeAll { it == collectionKey || it.startsWith(trackPrefix) }
            observed?.trackIds?.forEach { recent.mark(trackPrefix + it) }
        }
    }

    fun finishWrite(trackId: String, confirmed: Boolean) {
        val trackKey = trackPrefix + trackId
        if (confirmed) recent.mark(trackKey)
        else recent.removeAll { it == collectionKey || it == trackKey }
    }
}

internal enum class QishuiFavoriteAction { READ, TOGGLE, LIKE, UNLIKE }

internal suspend fun <T> readQishuiHeartState(read: suspend () -> T): T = try {
    read()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (refused: QishuiBusinessRejection) {
    throw refused
} catch (error: MetadataResponseException) {
    throw QishuiBusinessRejection.readFailed(error.statusCode)
} catch (_: Exception) {
    throw QishuiBusinessRejection.stateUnavailable()
}

/** A tap with no known membership must wait for a real read. Never infer a like from an unknown row. */
internal data class QishuiHeartTap(
    val previous: Boolean?,
    val target: Boolean? = previous?.not(),
    val request: Any = Any(),
)

internal suspend fun applyQishuiFavorite(
    action: QishuiFavoriteAction,
    checked: Boolean?,
    read: suspend () -> Boolean?,
    tap: QishuiHeartTap? = null,
    write: suspend (Boolean) -> Unit,
): Boolean {
    // Only a UI intent matching this login's fresh verified observation can skip the pre-read.
    // Explicit writes (playlist and system ratings) retain their cross-device reconciliation.
    val current = checked?.takeIf {
        action == QishuiFavoriteAction.READ || (action == QishuiFavoriteAction.TOGGLE && tap?.previous == it)
    } ?: readQishuiHeartState(read) ?: throw QishuiBusinessRejection.stateUnavailable()
    val target = when (action) {
        QishuiFavoriteAction.READ -> return current
        QishuiFavoriteAction.TOGGLE -> tap?.target ?: !current
        QishuiFavoriteAction.LIKE -> true
        QishuiFavoriteAction.UNLIKE -> false
    }
    if (target != current) write(target)
    return target
}

internal enum class QishuiPlaylistOwnership { OWNED, COLLECTED, UNKNOWN }
private const val OWNERSHIP = "qishuiOwnership"
internal const val QISHUI_DIRECTORY_GENERATION = "qishuiDirectoryGeneration"
internal const val QISHUI_DIRECTORY_OWNER = "qishuiDirectoryOwner"
internal enum class QishuiLibraryKind { PLAYLIST, LIKED_TRACKS, ALBUM, ARTIST }
private const val LIBRARY_KIND = "qishuiLibraryKind"
private const val TRACK_LIST_NOTE = "qishuiTrackListNote"
private const val LIKED_CREDITS = "qishuiLikedCredits"
private const val TRACKS_FROM_CREDITS = "qishuiTracksFromCredits"
private const val IN_COLLECTION = "qishuiInCollection"
internal const val QISHUI_LIKED_VIEW_ID = "song-library:liked-tracks"
private const val LOCAL_VIEW_PREFIX = "song-library:"
private const val NATIVE_PLAYLIST_ID = "qishuiNativePlaylistId"
private const val PLAYLIST_TYPE = "qishuiPlaylistType"
private const val MINIMUM_NATIVE_COUNT = "qishuiMinimumNativeTrackCount"
private const val UNCONFIRMED_LIKED_DIRECTORY = "qishuiUnconfirmedLikedDirectory"

internal val PlatformPlaylist.qishuiNativePlaylistId: String?
    get() = if (source == MusicSource.QISHUI && qishuiLibraryKind in setOf(QishuiLibraryKind.PLAYLIST, QishuiLibraryKind.LIKED_TRACKS)) {
        (platformData[NATIVE_PLAYLIST_ID] ?: id.takeUnless(::qishuiMixedView)?.removePrefix("${LOCAL_VIEW_PREFIX}playlist:"))?.takeIf(::validQishuiId)
    } else null

internal fun PlatformPlaylist.belongsToQishuiLibrary(owner: String?, generation: String?): Boolean =
    source == MusicSource.QISHUI && !owner.isNullOrBlank() && !generation.isNullOrBlank() &&
        platformData[QISHUI_DIRECTORY_OWNER] == owner && platformData[QISHUI_DIRECTORY_GENERATION] == generation

internal val PlatformPlaylist.qishuiLibraryKind: QishuiLibraryKind
    get() = QishuiLibraryKind.entries.firstOrNull { it.name == platformData[LIBRARY_KIND] } ?: QishuiLibraryKind.PLAYLIST
internal val PlatformPlaylist.qishuiFromLikedTracks: Boolean get() = platformData[LIKED_CREDITS] == "true"
internal val PlatformPlaylist.qishuiInCollection: Boolean get() = platformData[IN_COLLECTION] == "true"
internal val PlatformPlaylist.qishuiTrackListAvailable: Boolean get() = qishuiTracks != null || trackCount == 0
internal val PlatformPlaylist.qishuiTrackListNote: String?
    get() = platformData[TRACK_LIST_NOTE] ?: "平台目录尚未返回曲目明细".takeUnless { qishuiTrackListAvailable }

internal data class QishuiLibraryCollectionState(
    val accountId: String = "",
    val generation: String = "",
    val rows: List<PlatformPlaylist> = emptyList(),
    val refresh: MetadataRefreshState = MetadataRefreshState(),
    val confirmedKinds: Set<QishuiLibraryKind> = emptySet(),
    val sectionWarnings: Map<QishuiLibraryKind, String> = emptyMap(),
)

@Serializable
internal data class QishuiLibraryCollection(
    val rows: List<PlatformPlaylist>,
    val warning: String? = null,
    val confirmedKinds: Set<QishuiLibraryKind>? = null,
    val sectionWarnings: Map<QishuiLibraryKind, String> = emptyMap(),
)

// Keep native IDs and old history keys. Escape the reserved local namespace only on an actual collision.
private fun qishuiPlaylistKey(id: String) = if (id.startsWith(LOCAL_VIEW_PREFIX)) "${LOCAL_VIEW_PREFIX}playlist:$id" else id
internal fun qishuiMixedView(id: String) = id.startsWith(LOCAL_VIEW_PREFIX) && !id.startsWith("${LOCAL_VIEW_PREFIX}playlist:")

internal val PlatformPlaylist.qishuiOwnership: QishuiPlaylistOwnership
    get() = QishuiPlaylistOwnership.entries.firstOrNull { it.name == platformData[OWNERSHIP] } ?: QishuiPlaylistOwnership.UNKNOWN

private val QISHUI_WRITABLE_PLAYLIST_TYPES = setOf(2, 3, 11)

internal val PlatformPlaylist.qishuiPlaylistType: Int?
    get() = platformData[PLAYLIST_TYPE]?.toIntOrNull()

internal fun PlatformPlaylist.isQishuiOrdinaryWritable(): Boolean =
    source == MusicSource.QISHUI &&
        qishuiLibraryKind == QishuiLibraryKind.PLAYLIST &&
        owned &&
        !favorite &&
        qishuiNativePlaylistId != null &&
        qishuiPlaylistType in QISHUI_WRITABLE_PLAYLIST_TYPES

internal fun PlatformPlaylist.isQishuiWritable(): Boolean =
    source == MusicSource.QISHUI &&
        owned &&
        qishuiNativePlaylistId != null &&
        (favorite || (qishuiLibraryKind == QishuiLibraryKind.PLAYLIST && qishuiPlaylistType in QISHUI_WRITABLE_PLAYLIST_TYPES))

/** Old snapshots used the writable/owned defaults even for unclassified rows. */
internal fun PlatformPlaylist.bindQishuiDirectory(generation: String, accountId: String = ""): PlatformPlaylist {
    val bound = copy(
        owned = qishuiOwnership == QishuiPlaylistOwnership.OWNED,
        writable = false,
        favorite = qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS,
        trackCount = if (OWNERSHIP !in platformData && trackCount == 0) -1 else trackCount,
        platformData = platformData + (QISHUI_DIRECTORY_GENERATION to generation) +
            (if (accountId.isNotBlank()) mapOf(QISHUI_DIRECTORY_OWNER to accountId) else emptyMap()),
    )
    return bound.copy(writable = bound.isQishuiWritable())
}

private fun JsonObject.qishuiTrackCounts(): List<Int> {
    fun number(obj: JsonObject?, key: String): Int? {
        val raw = obj?.get(key)?.takeUnless { it === JsonNull } ?: return null
        return (raw as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.takeIf { it >= 0 } ?: error("汽水歌单曲目数无效")
    }
    return listOfNotNull(number(this, "count_tracks"), number(this["resource_cnt"] as? JsonObject, "track_cnt"),
        number(this, "track_count"), number(this, "media_count"))
}

// The two native counts can differ. Zero is a common default alongside a real positive count.
private fun List<Int>.preferredQishuiCount(): Int? = firstOrNull { it > 0 } ?: firstOrNull()
private fun List<Int>.minimumQishuiCount(): Int? = filter { it > 0 }.minOrNull() ?: firstOrNull()

private fun qishuiPlaylist(raw: JsonElement, accountId: String, mixedId: String? = null): PlatformPlaylist {
    val row = raw as? JsonObject ?: error("汽水歌单条目无效")
    val item = row["playlist"]?.let { it as? JsonObject ?: error("汽水歌单条目无效") } ?: row
    val id = mixedId ?: item.id("playlist_id", "id") ?: error("汽水歌单缺少标识")
    val title = item.text("title", "public_title", "name")
    val name = title ?: mixedId?.let { "歌单名称暂未获取（$it）" } ?: error("汽水歌单缺少名称")
    val counts = try {
        item.qishuiTrackCounts()
    } catch (error: IllegalStateException) {
        if (title == null) throw error
        emptyList() // An optional sidebar count cannot erase a named playlist with a native ID.
    }
    val count = counts.preferredQishuiCount() ?: -1
    val containers = if (row === item) listOf(item) else listOf(row, item)
    val creators = containers.flatMap { obj -> listOfNotNull(obj["owner"] as? JsonObject, obj["creator"] as? JsonObject, obj["user_info"] as? JsonObject) }
    val ownershipEvidence = buildSet {
        for (obj in containers) {
            listOf("owner_id", "creator_id").forEach { key -> obj.id(key)?.let { add(it == accountId) } }
            listOf("is_owner", "is_self", "is_owned").forEach { key -> obj[key].flag()?.let(::add) }
        }
        creators.forEach { creator -> creator.id("user_id", "uid", "id")?.let { add(it == accountId) } }
    }
    val collected = containers.flatMap { listOfNotNull(it["is_collected"].flag(), (it["state"] as? JsonObject)?.get("is_collected").flag()) }
        .distinct().singleOrNull()
    val nativeType = item.text("type")?.toIntOrNull()
    val ownership = when {
        ownershipEvidence.size > 1 -> QishuiPlaylistOwnership.UNKNOWN
        ownershipEvidence.singleOrNull() == true && (nativeType == null || nativeType in setOf(1, 2, 3, 4, 11)) -> QishuiPlaylistOwnership.OWNED
        collected == true -> QishuiPlaylistOwnership.COLLECTED
        else -> QishuiPlaylistOwnership.UNKNOWN
    }
    val liked = nativeType == 1 && ownership == QishuiPlaylistOwnership.OWNED && (item["owner"] as? JsonObject)?.id("id") == accountId
    val owned = ownership == QishuiPlaylistOwnership.OWNED
    val writable = owned && (liked || nativeType in QISHUI_WRITABLE_PLAYLIST_TYPES)
    val playlist = PlatformPlaylist(MusicSource.QISHUI, if (liked) QISHUI_LIKED_VIEW_ID else qishuiPlaylistKey(id), name, count,
        item.cover().orEmpty(), writable = writable, favorite = liked,
        platformData = buildMap {
            put(OWNERSHIP, ownership.name)
            put(QISHUI_DIRECTORY_OWNER, accountId)
            put(NATIVE_PLAYLIST_ID, id)
            if (nativeType != null) put(PLAYLIST_TYPE, nativeType.toString())
            item.text("desc", "description")?.let { put("description", it) }
            if (liked) {
                put(LIBRARY_KIND, QishuiLibraryKind.LIKED_TRACKS.name)
                counts.minimumQishuiCount()?.takeIf { it != count }?.let { put(MINIMUM_NATIVE_COUNT, it.toString()) }
            }
            if (collected == true || liked) put(IN_COLLECTION, "true")
        }, owned = ownership == QishuiPlaylistOwnership.OWNED,
        creatorName = creators.firstNotNullOfOrNull { it.text("nickname", "public_name", "name") } ?: item.text("creator_name", "owner_name").orEmpty())
    return playlist.withEmbeddedTracks(item, row)
}

private fun JsonObject.cover(): String? = listOf("cover_url", "url_cover", "cover", "image_url", "cover_image", "image", "url_avatar", "avatar_url", "avatar")
    .firstNotNullOfOrNull { qishuiArtwork(this[it]) }

internal fun JsonObject.qishuiReleaseDate(): String? = text("release_date")?.toLongOrNull()?.takeIf { it in 1..253402300799L }
    ?.let { Instant.ofEpochSecond(it).atOffset(ZoneOffset.ofHours(8)).toLocalDate().toString() }

private fun JsonObject.credits(): List<JsonObject> = when (val credits = this["artists"]) {
    is JsonArray -> credits.filterIsInstance<JsonObject>()
    else -> listOfNotNull(this["artist"] as? JsonObject ?: this["author_info"] as? JsonObject)
}

internal fun qishuiAccountSong(raw: JsonObject): Song? = qishuiMedia(raw, trackArray = true)?.song()

private fun QishuiMedia.song(nativeCredits: Boolean = true): Song? {
    val trackId = id?.takeIf { type == "track" } ?: return null
    val credits = value.credits()
    val artists = credits.mapNotNull { artist ->
        val artistId = artist.id("artist_id", "id")?.takeIf { !nativeCredits || isQishuiCatalogId(it) } ?: return@mapNotNull null
        val name = artist.text("name", "title") ?: return@mapNotNull null
        CatalogArtist(MusicSource.QISHUI, artistId, name, artworkUrl = artist.cover())
    }.takeIf { it.size == ((value["artists"] as? JsonArray)?.size ?: credits.size) }.orEmpty().distinctBy { it.id }
    val album = value["album"] as? JsonObject
    val albumId = album?.id("album_id", "id") ?: value.id("album_id", "collection_id")
    val albumName = album?.text("name", "title") ?: value.text("album_name", "collection_name").orEmpty()
    val artistName = credits.mapNotNull { it.text("name", "title") }.distinct().joinToString(" / ")
        .ifBlank { value.text("artist_name").orEmpty() }
    val albumRef = if (albumId != null && (!nativeCredits || isQishuiCatalogId(albumId)) && albumName.isNotBlank()) CatalogAlbum(MusicSource.QISHUI, albumId, albumName,
        artistName = album?.credits().orEmpty().mapNotNull { it.text("name") }.joinToString(" / "), artworkUrl = album?.cover(),
        releaseDate = album?.qishuiReleaseDate()) else null
    val durationMs = value.text("duration_ms", "duration")?.toLongOrNull()?.takeIf { it >= 0 }
        ?: value.text("duration_sec")?.toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE / 1000 }?.times(1000) ?: 0L
    return Song(id = searchStableId("QISHUI:$trackId"), title = value.text("name", "title") ?: "曲名暂未获取（$trackId）",
        artist = artistName, album = albumName, albumId = searchStableId("QISHUI_ALBUM:${albumId.orEmpty()}"),
        durationMs = durationMs, path = null, dateAddedSec = 0, track = 0, source = MusicSource.QISHUI,
        remoteId = trackId, remoteArtworkUrl = value.cover() ?: album?.cover(), catalogAlbum = albumRef, catalogArtists = artists)
}

private fun PlatformPlaylist.withEmbeddedTracks(item: JsonObject, wrapper: JsonObject = item): PlatformPlaylist {
    for (container in listOf(item, wrapper).distinct()) {
        val key = listOf("media_resources", "tracks", "track_list", "media_list").firstOrNull(container::containsKey) ?: continue
        val array = container[key] as? JsonArray ?: return copy(trackCount = if (trackCount == 0) -1 else trackCount,
            platformData = platformData + (TRACK_LIST_NOTE to "平台返回的曲目列表格式无效"))
        val songs = array.mapNotNull { raw -> qishuiMedia(raw, trackArray = key == "tracks" || key == "track_list")?.song() }
        val hasMore = container["has_more"].flag()
        val endConsistent = "has_more" !in container || hasMore == false
        val complete = songs.size == array.size && endConsistent && (trackCount == songs.size || trackCount < 0 && hasMore == false)
        val note = when {
            complete -> null
            songs.isEmpty() -> "目录尚未提供可确认的曲目"
            else -> "仅显示目录已返回的 ${songs.size} 首，完整曲目尚未确认"
        }
        val count = when {
            complete -> songs.size
            trackCount == 0 || trackCount < songs.size -> -1
            else -> trackCount
        }
        return copy(trackCount = count, qishuiTracks = songs.takeIf { complete || it.isNotEmpty() },
            platformData = if (note == null) platformData else platformData + (TRACK_LIST_NOTE to note))
    }
    return this
}

private fun mixedEntity(media: QishuiMedia, accountId: String): PlatformPlaylist? {
    val id = media.id ?: return null
    val item = media.value
    if (media.type == "playlist") {
        val playlist = qishuiPlaylist(item, accountId, mixedId = id)
        val ownership = if (playlist.owned) QishuiPlaylistOwnership.OWNED else QishuiPlaylistOwnership.COLLECTED
        return playlist.copy(platformData = playlist.platformData + (OWNERSHIP to ownership.name) + (IN_COLLECTION to "true"))
    }
    val kind = if (media.type == "album") QishuiLibraryKind.ALBUM else QishuiLibraryKind.ARTIST
    val label = if (kind == QishuiLibraryKind.ALBUM) "专辑" else "歌手"
    val count = item.qishuiTrackCounts().preferredQishuiCount() ?: -1
    return PlatformPlaylist(MusicSource.QISHUI, "$LOCAL_VIEW_PREFIX${media.type}:$id",
        item.text("name", "title") ?: "${label}名称暂未获取（$id）", count, item.cover().orEmpty(), writable = false,
        platformData = buildMap {
            put(LIBRARY_KIND, kind.name)
            put(OWNERSHIP, QishuiPlaylistOwnership.COLLECTED.name)
            put(IN_COLLECTION, "true")
            if (kind == QishuiLibraryKind.ALBUM) item.qishuiReleaseDate()?.let { put("releaseDate", it) }
            if (kind == QishuiLibraryKind.ARTIST) {
                item.text("count_albums", "album_count")?.toIntOrNull()?.takeIf { it >= 0 }?.let { put("albumCount", it.toString()) }
            }
        },
        creatorName = item.credits().mapNotNull { it.text("name") }.joinToString(" / ")).withEmbeddedTracks(item)
}

private fun addCreditedGroup(rows: MutableMap<String, PlatformPlaylist>, kind: QishuiLibraryKind, id: String,
    name: String, cover: String?, songs: List<Song>, incomplete: Boolean) {
    val key = "$LOCAL_VIEW_PREFIX${kind.name.lowercase()}:$id"
    val entity = rows[key]
    if (entity != null) {
        if (!entity.qishuiTrackListAvailable) rows[key] = entity.copy(qishuiTracks = songs,
            platformData = entity.platformData + (TRACKS_FROM_CREDITS to "true") + (TRACK_LIST_NOTE to "仅列出收藏歌曲中署名于此的 ${songs.size} 首"))
        return
    }
    val data = mapOf(LIBRARY_KIND to kind.name, OWNERSHIP to QishuiPlaylistOwnership.UNKNOWN.name, LIKED_CREDITS to "true")
    rows[key] = PlatformPlaylist(MusicSource.QISHUI, key, name, if (incomplete) -1 else songs.size, cover.orEmpty(), writable = false,
        platformData = data + (TRACK_LIST_NOTE to "仅列出收藏歌曲中署名于此的 ${songs.size} 首"), qishuiTracks = songs)
}

/** Older mixed media payloads explicitly carried liked tracks. The PC mixed collection contains only saved entities. */
internal suspend fun readQishuiLibraryCollection(accountId: String, entitiesOnly: Boolean = false,
    load: suspend (String) -> JsonObject): QishuiLibraryCollection {
    check(validQishuiId(accountId)) { "汽水账号资料缺少用户 ID" }
    val tracks = linkedMapOf<String, Song>()
    val entities = linkedMapOf<String, PlatformPlaylist>()
    var warning: String? = null
    var received = 0
    var includesLikes = !entitiesOnly
    try {
        readQishuiPages(mixedArrayKeys, { cursor ->
            load(cursor).also { root ->
                val data = qishuiPayload(root)
                if ("mixed_collections" in data || mixedArrayKeys.none(data::containsKey)) includesLikes = false
            }
        }, pcList = entitiesOnly, allowEmptyCollection = true) { raw ->
            received++
            val media = qishuiMedia(raw)
            val recognized = when (media?.type) {
                "track" -> includesLikes && media.song(nativeCredits = false)?.let { tracks.putIfAbsent(checkNotNull(it.remoteId), it) == null } == true
                "album", "artist", "playlist" -> try {
                    mixedEntity(media, accountId)?.let { entities.putIfAbsent(it.id, it) == null } == true
                } catch (_: IllegalStateException) {
                    false
                }
                "episode", "podcast", "video" -> true
                else -> false
            }
            if (!recognized) warning = "汽水收藏中有部分条目无法确认，可刷新重试"
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (received == 0) throw error
        warning = "汽水收藏只取得部分条目，${error.message ?: "请刷新重试"}"
    }
    val songs = tracks.values.toList()
    val rows = linkedMapOf<String, PlatformPlaylist>()
    if (includesLikes && (songs.isNotEmpty() || warning == null)) {
        val key = QISHUI_LIKED_VIEW_ID
        val data = mapOf(LIBRARY_KIND to QishuiLibraryKind.LIKED_TRACKS.name, OWNERSHIP to QishuiPlaylistOwnership.COLLECTED.name,
            IN_COLLECTION to "true")
        rows[key] = PlatformPlaylist(MusicSource.QISHUI, key, "我喜欢的音乐", if (warning == null) songs.size else -1,
            songs.firstNotNullOfOrNull { it.remoteArtworkUrl }.orEmpty(), writable = false, favorite = true,
            platformData = if (warning == null) data else data + (TRACK_LIST_NOTE to "仅显示已确认的收藏歌曲"), qishuiTracks = songs)
    }
    rows.putAll(entities)
    addQishuiLikedCredits(rows, songs, warning != null)
    return QishuiLibraryCollection(rows.values.toList(), warning)
}

private fun addQishuiLikedCredits(rows: MutableMap<String, PlatformPlaylist>, songs: List<Song>, incomplete: Boolean) {
    songs.filter { it.catalogAlbum != null }.groupBy { checkNotNull(it.catalogAlbum).id }.forEach { (id, credited) ->
        val album = checkNotNull(credited.first().catalogAlbum)
        addCreditedGroup(rows, QishuiLibraryKind.ALBUM, id, album.name, album.artworkUrl, credited, incomplete)
    }
    val artistGroups = linkedMapOf<String, Pair<CatalogArtist, MutableList<Song>>>()
    for (song in songs) for (artist in song.catalogArtists) {
        artistGroups.getOrPut(artist.id) { artist to mutableListOf() }.second.add(song)
    }
    artistGroups.values.forEach { (artist, credited) ->
        addCreditedGroup(rows, QishuiLibraryKind.ARTIST, artist.id, artist.name, artist.artworkUrl, credited, incomplete)
    }
}

/** GET /me/playlist uses an owner and a native type to identify the single fixed likes playlist. */
internal fun List<PlatformPlaylist>.confirmedQishuiHeartPlaylist(accountId: String): PlatformPlaylist? =
    singleOrNull { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS && it.owned &&
        UNCONFIRMED_LIKED_DIRECTORY !in it.platformData && it.platformData[QISHUI_DIRECTORY_OWNER] == accountId &&
        it.platformData[PLAYLIST_TYPE] == "1" && it.qishuiNativePlaylistId != null }

internal fun qishuiLikedPlaylist(rows: List<PlatformPlaylist>, accountId: String): PlatformPlaylist =
    rows.confirmedQishuiHeartPlaylist(accountId) ?: throw QishuiBusinessRejection.heartDirectoryUnavailable()

private const val DETAIL_COMPLETE = "qishuiDetailComplete"
private const val OBSERVED_LIKE_COUNT = "qishuiObservedLikeCount"

/** An authenticated detail is scoped to its directory identity, including on pages that omit the playlist header. */
internal suspend fun readQishuiAccountPlaylist(playlist: PlatformPlaylist, load: suspend (String) -> JsonObject): PlatformPlaylist {
    val id = playlist.qishuiNativePlaylistId ?: error("此项没有汽水原生歌单标识")
    val songs = linkedMapOf<String, Song>()
    var metadata = playlist
    var declaredCount = playlist.trackCount
    val directoryMinimum = playlist.platformData[MINIMUM_NATIVE_COUNT]?.toIntOrNull() ?: declaredCount
    var detailMinimum: Int? = null
    var identified = false
    var explicitEnd = false
    var implicitSinglePage = false
    var warning: String? = null
    try {
        readQishuiPages(listOf("media_resources"), { cursor ->
            val data = qishuiPayload(load(cursor))
            check(listOf("playlist", "media_resources", "has_more", "status_info").any(data::containsKey)) { "汽水歌单详情格式无效" }
            val header = data["playlist"]?.takeUnless { it === JsonNull }?.let { it as? JsonObject ?: error("汽水歌单详情格式无效") }
            if (header != null) {
                val ids = listOf("id", "playlist_id").filter { header[it] != null && header[it] !== JsonNull }
                check(ids.all { header.id(it) == id }) { "汽水返回了其他歌单的详情" }
                val owner = header["owner"] as? JsonObject
                if (playlist.owned && owner != null && owner["id"] != null && owner["id"] !== JsonNull) {
                    check(owner.id("id") == playlist.platformData[QISHUI_DIRECTORY_OWNER]) { "汽水歌单所有者已变化，请刷新目录" }
                }
                if (playlist.favorite) header.text("type")?.let { check(it == "1") { "汽水返回的歌单类型已变化" } }
                val counts = header.qishuiTrackCounts()
                if (ids.isNotEmpty()) {
                    identified = true
                    metadata = metadata.copy(name = header.text("title", "public_title", "name") ?: metadata.name,
                        artworkUrl = header.cover() ?: metadata.artworkUrl,
                        creatorName = owner?.text("nickname", "public_name", "name") ?: metadata.creatorName)
                    counts.preferredQishuiCount()?.let { declaredCount = it }
                    counts.minimumQishuiCount()?.let { detailMinimum = it }
                }
            }
            val hasMore = data["has_more"]?.let { it.flag() ?: error("汽水音乐分页标记无效") }
            val cursorValue = data["next_cursor"] ?: data["cursor"]
            val next = if (cursorValue == null || cursorValue === JsonNull) null else data.qishuiCursor()
            val advancingCursor = !next.isNullOrBlank() && next != "0" && next != cursor
            val terminalCursor = next != null && (next.isEmpty() || next == "0" || next == cursor)
            val more = hasMore ?: advancingCursor
            val raw = data["media_resources"]
            val resources = when {
                raw is JsonArray -> raw
                raw != null && raw !== JsonNull -> error("汽水歌单曲目格式无效")
                else -> {
                    // A missing array cannot end a page on its own. On a continuation, an identified earlier
                    // page may supply the playlist identity while this page supplies the terminal marker.
                    val end = hasMore == false || terminalCursor
                    val omittedEmpty = if (cursor.isNotEmpty()) end else detailMinimum == 0 ||
                        declaredCount <= 0 && (hasMore == false || next == "0")
                    check(identified && !more && !advancingCursor && omittedEmpty) { "汽水歌单尚未返回可确认的终页曲目" }
                    JsonArray(emptyList())
                }
            }
            if (!more) {
                explicitEnd = hasMore == false
                implicitSinglePage = cursor.isEmpty() && hasMore == null
            }
            JsonObject(mapOf("media_resources" to resources, "has_more" to JsonPrimitive(more), "next_cursor" to JsonPrimitive(next.orEmpty())))
        }) { resource ->
            val obj = resource as? JsonObject
            val entity = obj?.get("entity") as? JsonObject
            if (obj?.text("type") == "video" || entity?.get("video") is JsonObject) return@readQishuiPages
            val media = qishuiMedia(resource)
            if (media?.type in nonTrackTypes) return@readQishuiPages
            val song = media?.song()
            if (song == null || songs.putIfAbsent(checkNotNull(song.remoteId), song) != null) {
                warning = "汽水歌单有部分曲目或重复页尚未确认"
            }
        }
        // A directory count can precede a membership change. A current, identified terminal
        // detail replaces that count. Keep stricter evidence when proving an absent heart.
        val minimum = when {
            playlist.favorite -> detailMinimum ?: if (explicitEnd && identified) -1 else directoryMinimum
            explicitEnd -> -1
            else -> declaredCount
        }
        if (warning == null && (minimum > songs.size || implicitSinglePage && declaredCount < 0 && songs.isNotEmpty())) {
            warning = "汽水歌单没有确认完整曲目，请刷新重试"
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (songs.isEmpty() && playlist.qishuiTracks.isNullOrEmpty()) throw error
        warning = error.message ?: "汽水歌单详情读取失败"
    }
    if (warning != null) {
        val observedCount = songs.size
        playlist.qishuiTracks.orEmpty().forEach { song -> song.remoteId?.let { songs.putIfAbsent(it, song) } }
        val data = (playlist.platformData - DETAIL_COMPLETE - OBSERVED_LIKE_COUNT) + (TRACK_LIST_NOTE to "仅保留已读取的曲目，$warning")
        return metadata.copy(qishuiTracks = songs.values.toList().takeIf { it.isNotEmpty() },
            trackCount = declaredCount.takeIf { it > 0 && it >= songs.size } ?: -1,
            platformData = if (playlist.favorite) data + (OBSERVED_LIKE_COUNT to observedCount.toString()) else data)
    }
    return metadata.copy(qishuiTracks = songs.values.toList(), trackCount = songs.size,
        platformData = playlist.platformData - TRACK_LIST_NOTE - OBSERVED_LIKE_COUNT + (DETAIL_COMPLETE to "true"))
}

internal fun PlatformPlaylist.qishuiFavoriteObservation(): QishuiFavoriteCollection {
    check(qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS && qishuiNativePlaylistId != null) { "汽水红心歌单未确认" }
    val complete = platformData[DETAIL_COMPLETE] == "true"
    val tracks = qishuiTracks.orEmpty()
    // An incomplete read appends older rows after the songs observed on its own pages.
    val count = if (complete) tracks.size else platformData[OBSERVED_LIKE_COUNT]?.toIntOrNull()?.takeIf { it in 0..tracks.size } ?: 0
    return QishuiFavoriteCollection(tracks.subList(0, count).mapNotNullTo(linkedSetOf(), Song::remoteId), complete)
}

internal suspend fun confirmQishuiFavoriteWrite(
    id: String,
    liked: Boolean,
    write: suspend () -> JsonObject?,
    read: suspend () -> PlatformPlaylist,
): PlatformPlaylist {
    val receipt = try { write() } catch (_: java.io.IOException) { null }
    val acknowledged = if (receipt == null) false else try {
        requireQishuiWriteSuccess(receipt)
        true
    } catch (refused: QishuiBusinessRejection) {
        throw refused
    } catch (_: IllegalStateException) {
        false
    }
    val verified = try {
        read().takeIf { it.qishuiFavoriteObservation().liked(id) == liked }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    return verified ?: throw QishuiBusinessRejection.unconfirmed(acknowledged)
}

internal suspend fun readQishuiAccountCollections(
    accountId: String,
    loadMixed: suspend (String) -> JsonObject,
    loadArtists: suspend (String) -> JsonObject,
    loadLiked: suspend () -> PlatformPlaylist,
): QishuiLibraryCollection = coroutineScope {
    suspend fun section(name: String, read: suspend () -> QishuiLibraryCollection): QishuiLibraryCollection = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        QishuiLibraryCollection(emptyList(), "$name · ${error.message ?: "读取失败"}")
    }
    val mixedRead = async { section("汽水收藏歌单与专辑") { readQishuiLibraryCollection(accountId, entitiesOnly = true, load = loadMixed) } }
    val artistRead = async { section("汽水收藏歌手") {
        val rows = linkedMapOf<String, PlatformPlaylist>()
        var warning: String? = null
        try {
            readQishuiPages(listOf("artists"), loadArtists, pcList = true, allowEmptyCollection = true) { raw ->
                val artist = raw as? JsonObject
                val row = artist?.let { mixedEntity(QishuiMedia("artist", it.id("id"), it), accountId) }
                if (row == null || rows.putIfAbsent(row.id, row) != null) warning = "汽水收藏歌手有部分条目尚未确认"
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (rows.isEmpty()) throw error
            warning = "汽水收藏歌手只取得部分条目，${error.message ?: "请刷新重试"}"
        }
        QishuiLibraryCollection(rows.values.toList(), warning)
    } }
    val likedRead = async { section("汽水红心歌单") {
        val liked = loadLiked()
        val observations = liked.qishuiFavoriteObservation()
        QishuiLibraryCollection(listOf(liked), if (observations.allItemsRecognized) null else liked.qishuiTrackListNote ?: "汽水红心歌单曲目尚未完整读取")
    } }
    val mixed = mixedRead.await()
    val artists = artistRead.await()
    val liked = likedRead.await()
    val rows = (mixed.rows.filter { it.qishuiLibraryKind != QishuiLibraryKind.LIKED_TRACKS } + artists.rows + liked.rows)
        .associateByTo(linkedMapOf()) { it.id }
    addQishuiLikedCredits(rows, liked.rows.firstOrNull()?.qishuiTracks.orEmpty(), liked.warning != null)
    val complete = buildSet {
        if (mixed.warning == null) { add(QishuiLibraryKind.ALBUM); add(QishuiLibraryKind.PLAYLIST) }
        if (artists.warning == null) add(QishuiLibraryKind.ARTIST)
        if (liked.warning == null) add(QishuiLibraryKind.LIKED_TRACKS)
    }
    val warnings = buildMap {
        liked.warning?.let { put(QishuiLibraryKind.LIKED_TRACKS, it) }
        mixed.warning?.let { put(QishuiLibraryKind.PLAYLIST, it); put(QishuiLibraryKind.ALBUM, it) }
        artists.warning?.let { put(QishuiLibraryKind.ARTIST, it) }
    }
    QishuiLibraryCollection(rows.values.toList(), warnings.combinedQishuiWarning(), complete, warnings)
}

private fun Map<QishuiLibraryKind, String>.combinedQishuiWarning(): String? =
    values.distinct().takeIf { it.isNotEmpty() }?.joinToString("\n")

/** A verified heart change updates only its own section. Keep the other sections' last read results. */
internal fun QishuiLibraryCollectionState.withVerifiedHeartDetail(detail: PlatformPlaylist, now: Long): QishuiLibraryCollectionState {
    val complete = detail.qishuiFavoriteObservation().allItemsRecognized
    val kind = QishuiLibraryKind.LIKED_TRACKS
    val warnings = sectionWarnings.toMutableMap()
    if (warnings.isEmpty() && (refresh.errorMessage != null || refresh.updatedAtMs == null)) {
        for (other in QishuiLibraryKind.entries - kind - confirmedKinds) {
            warnings[other] = refresh.errorMessage ?: when (other) {
                QishuiLibraryKind.ARTIST -> "汽水收藏歌手尚未同步"
                else -> "汽水收藏歌单与专辑尚未同步"
            }
        }
    }
    if (complete) warnings.remove(kind) else warnings[kind] = detail.qishuiTrackListNote ?: "汽水红心歌单曲目尚未完整读取"
    return copy(rows = replaceQishuiLikedDetails(rows, detail).map { it.bindQishuiDirectory(generation, accountId) },
        confirmedKinds = if (complete) confirmedKinds + kind else confirmedKinds - kind,
        sectionWarnings = warnings, refresh = refresh.copy(updatedAtMs = refresh.updatedAtMs ?: now, errorMessage = warnings.combinedQishuiWarning()))
}

private fun PlatformPlaylist.withoutQishuiCreditedTracks(): PlatformPlaylist =
    if (platformData[TRACKS_FROM_CREDITS] == "true" || qishuiTrackListNote?.startsWith("仅列出收藏歌曲中署名") == true) {
        copy(qishuiTracks = null, platformData = platformData - TRACKS_FROM_CREDITS - TRACK_LIST_NOTE)
    } else this

internal fun replaceQishuiLikedDetails(previous: List<PlatformPlaylist>, detail: PlatformPlaylist): List<PlatformPlaylist> {
    val complete = detail.qishuiFavoriteObservation().allItemsRecognized
    val rows = previous.filterNot { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS || it.qishuiFromLikedTracks }
        .associateByTo(linkedMapOf(), { it.id }, PlatformPlaylist::withoutQishuiCreditedTracks)
    rows[detail.id] = detail
    addQishuiLikedCredits(rows, detail.qishuiTracks.orEmpty(), !complete)
    return if (complete) rows.values.toList() else QishuiLibraryCollection(rows.values.toList(), detail.qishuiTrackListNote,
        setOf(QishuiLibraryKind.ALBUM, QishuiLibraryKind.ARTIST, QishuiLibraryKind.PLAYLIST)).retainingPartial(previous)
}

private fun combineQishuiPlaylist(regular: PlatformPlaylist, collected: PlatformPlaylist): PlatformPlaylist {
    if (regular.qishuiNativePlaylistId != collected.qishuiNativePlaylistId) return regular
    if (collected.platformData[DETAIL_COMPLETE] == "true") {
        return regular.copy(trackCount = collected.trackCount, qishuiTracks = collected.qishuiTracks,
            artworkUrl = regular.artworkUrl.ifBlank { collected.artworkUrl },
            platformData = regular.platformData - TRACK_LIST_NOTE + (DETAIL_COMPLETE to "true"))
    }
    val ownership = regular.qishuiOwnership.takeUnless { it == QishuiPlaylistOwnership.UNKNOWN } ?: collected.qishuiOwnership
    val sources = listOf(regular, collected)
    val withSongs = sources.filter { !it.qishuiTracks.isNullOrEmpty() }
    val complete = withSongs.firstOrNull { it.qishuiTrackListNote == null }
    val detail = complete ?: withSongs.maxByOrNull { it.qishuiTracks.orEmpty().size }
        ?: sources.firstOrNull { it.qishuiTrackListAvailable } ?: sources.firstOrNull { TRACK_LIST_NOTE in it.platformData } ?: regular
    var songs = detail.qishuiTracks
    var note = detail.platformData[TRACK_LIST_NOTE]
    if (withSongs.size == 2) {
        val primary = detail.qishuiTracks.orEmpty()
        val alternate = if (detail === regular) collected else regular
        val otherSongs = alternate.qishuiTracks.orEmpty()
        val primaryIds = primary.map(Song::remoteId)
        val known = primaryIds.toMutableSet()
        val additional = otherSongs.filter { known.add(it.remoteId) }
        if (additional.isNotEmpty()) {
            songs = primary + additional
            note = "两处目录共返回 ${songs.size} 首，完整曲目与顺序尚未确认"
        } else if (complete != null && alternate.qishuiTrackListNote == null && primaryIds != otherSongs.map(Song::remoteId)) {
            note = "两处目录返回的曲目或顺序不一致，请刷新重试"
        }
    }
    val counts = sources.map { it.trackCount }.filter { it >= 0 }.distinct()
    val count = counts.singleOrNull()?.takeIf { it >= songs.orEmpty().size } ?: -1
    if (counts.isNotEmpty() && count < 0) {
        note = "两处目录返回的曲数不一致，请刷新重试"
        if (songs.isNullOrEmpty()) songs = null
    }
    val data = (collected.platformData + regular.platformData - TRACK_LIST_NOTE - OBSERVED_LIKE_COUNT - DETAIL_COMPLETE) + (OWNERSHIP to ownership.name)
    val merged = regular.copy(owned = ownership == QishuiPlaylistOwnership.OWNED, trackCount = count,
        qishuiTracks = songs, artworkUrl = regular.artworkUrl.ifBlank { collected.artworkUrl },
        creatorName = regular.creatorName.ifBlank { collected.creatorName },
        platformData = if (note == null) data else data + (TRACK_LIST_NOTE to note))
    return merged.copy(writable = merged.isQishuiWritable())
}

internal fun mergeQishuiLibraryRows(directory: List<PlatformPlaylist>, collection: List<PlatformPlaylist>): List<PlatformPlaylist> {
    val rows = directory.associateByTo(linkedMapOf()) { it.id }
    for (item in collection) rows[item.id] = rows[item.id]?.let { combineQishuiPlaylist(it, item) } ?: item
    return rows.values.toList()
}

internal fun qishuiLibraryDetail(id: String, owner: String?, generation: String?, directory: List<PlatformPlaylist>,
    collection: List<PlatformPlaylist>): PlatformPlaylist? {
    fun List<PlatformPlaylist>.matching() = firstOrNull { it.id == id && it.belongsToQishuiLibrary(owner, generation) }
    val regular = directory.matching() ?: return collection.matching()
    return collection.matching()?.let { combineQishuiPlaylist(regular, it) } ?: regular
}

internal suspend fun resolveQishuiLibraryItem(
    id: String,
    accountId: String,
    generation: String,
    directory: List<PlatformPlaylist>,
    collection: List<PlatformPlaylist>,
    forceRefresh: Boolean,
    loadDirectory: suspend () -> List<PlatformPlaylist>,
    loadCollection: suspend () -> List<PlatformPlaylist>,
): PlatformPlaylist? {
    fun match(regular: List<PlatformPlaylist>, saved: List<PlatformPlaylist>) =
        qishuiLibraryDetail(id, accountId, generation, regular, saved)
    if (!forceRefresh) match(directory, collection)?.let { return it }
    var directoryFailure: Exception? = null
    if (!qishuiMixedView(id) || id == QISHUI_LIKED_VIEW_ID) {
        val regular = try { loadDirectory() } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
            directoryFailure = error
            emptyList()
        }
        // An identified native playlist opens even when the independent collection sections are unavailable.
        match(regular, emptyList())?.let { return match(listOf(it), collection) }
    }
    val saved = loadCollection()
    return match(emptyList(), saved) ?: directoryFailure?.let { throw it }
}

internal fun availableQishuiPlaylistSongs(row: PlatformPlaylist, cached: CachedPlatformSongs?, forceRefresh: Boolean,
    now: Long = System.currentTimeMillis()): Pair<PlatformPlaylist, List<Song>>? {
    if (row.qishuiNativePlaylistId == null) {
        val songs = row.qishuiTracks ?: if (row.trackCount == 0) emptyList() else error(row.qishuiTrackListNote ?: "平台尚未提供此项曲目")
        return row to songs
    }
    if (forceRefresh || cached == null || cached.qishuiDirectoryRow != row || cached.accountId != row.platformData[QISHUI_DIRECTORY_OWNER] ||
        cached.value.first.platformData[DETAIL_COMPLETE] != "true" || !MetadataSnapshot(Unit, cached.loadedAt).isFresh(now)) return null
    return cached.value
}

internal const val QISHUI_LIBRARY_ITEM_MISSING = "当前汽水账号目录未返回此项，可刷新重试"
internal class QishuiLibraryItemMissing : NoSuchElementException(QISHUI_LIBRARY_ITEM_MISSING)

private fun qishuiKindForId(id: String): QishuiLibraryKind = when {
    id == QISHUI_LIKED_VIEW_ID -> QishuiLibraryKind.LIKED_TRACKS
    id.startsWith("${LOCAL_VIEW_PREFIX}album:") -> QishuiLibraryKind.ALBUM
    id.startsWith("${LOCAL_VIEW_PREFIX}artist:") -> QishuiLibraryKind.ARTIST
    else -> QishuiLibraryKind.PLAYLIST
}

internal fun QishuiLibraryCollectionState.issueForItem(id: String): String? {
    if (sectionWarnings.isEmpty()) return refresh.errorMessage
    val kind = qishuiKindForId(id)
    val fromCredits = kind == QishuiLibraryKind.ALBUM || kind == QishuiLibraryKind.ARTIST
    return sectionWarnings.filterKeys { it == kind || fromCredits && it == QishuiLibraryKind.LIKED_TRACKS }.combinedQishuiWarning()
}

internal fun qishuiDetailSnapshot(
    id: String,
    session: PlatformSession?,
    directory: List<PlatformPlaylist>,
    directoryRefresh: MetadataRefreshState?,
    collection: QishuiLibraryCollectionState,
    cached: CachedPlatformSongs? = null,
): PlaylistSongsSnapshot<PlatformPlaylist> {
    val active = session?.takeIf {
        it.source == MusicSource.QISHUI && it.loggedIn && validQishuiId(it.userId) && it.credentialGeneration.isNotBlank()
    } ?: return PlaylistSongsSnapshot(null, null)
    val mixed = collection.takeIf { it.accountId == active.userId && it.generation == active.credentialGeneration }
    val row = qishuiLibraryDetail(id, active.userId, active.credentialGeneration, directory, mixed?.rows.orEmpty())
    if (row != null) {
        val detail = cached?.takeIf { it.accountId == active.userId && it.qishuiDirectoryRow == row }?.value
        return PlaylistSongsSnapshot(active.userId, detail ?: (row to row.qishuiTracks.orEmpty()))
    }

    fun MetadataRefreshState?.confirmed(): Boolean =
        this != null && updatedAtMs != null && !isRefreshing && !isCached && errorMessage == null
    val kind = qishuiKindForId(id)
    val sections = mixed?.takeUnless { it.refresh.isRefreshing }?.confirmedKinds.orEmpty()
    val mixedAbsent = mixed?.refresh.confirmed() || kind in sections &&
        (kind == QishuiLibraryKind.PLAYLIST || QishuiLibraryKind.LIKED_TRACKS in sections)
    val needsDirectory = kind == QishuiLibraryKind.PLAYLIST
    val absent = mixedAbsent && (!needsDirectory || directoryRefresh.confirmed())
    return PlaylistSongsSnapshot(active.userId, null, active.credentialGeneration.takeIf { absent })
}

internal fun QishuiLibraryCollection.usedPreviousRows(retained: List<PlatformPlaylist>): Boolean {
    if (warning == null) return false
    val received = rows.associateBy { it.id }
    return retained.any { received[it.id] != it }
}

internal fun QishuiLibraryCollection.retainingPartial(previous: List<PlatformPlaylist>): List<PlatformPlaylist> {
    if (warning == null || previous.isEmpty()) return rows
    val liked = rows.firstOrNull { it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS }
    val changedLikes = liked != null && previous.any {
        it.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS && it.qishuiNativePlaylistId != liked.qishuiNativePlaylistId
    }
    val retained = previous.filter { row ->
        val origin = if (row.qishuiFromLikedTracks) QishuiLibraryKind.LIKED_TRACKS else row.qishuiLibraryKind
        confirmedKinds?.contains(origin) != true && !(changedLikes && origin == QishuiLibraryKind.LIKED_TRACKS)
    }.associateByTo(linkedMapOf(), { it.id }) { row ->
        when {
            changedLikes -> row.withoutQishuiCreditedTracks()
            confirmedKinds == null -> row
            QishuiLibraryKind.LIKED_TRACKS in confirmedKinds -> row.withoutQishuiCreditedTracks()
            row.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS -> row.copy(platformData =
                row.platformData - DETAIL_COMPLETE - OBSERVED_LIKE_COUNT + (TRACK_LIST_NOTE to "红心歌单尚未完成同步，保留上次已读曲目"))
            else -> row
        }
    }
    for (row in rows) {
        val old = retained[row.id]
        val partialSongs = row.qishuiLibraryKind == QishuiLibraryKind.LIKED_TRACKS || row.qishuiFromLikedTracks
        retained[row.id] = when {
            old == null -> row
            row.qishuiFromLikedTracks && old.qishuiInCollection -> {
                if (old.qishuiTrackListNote == null) old else {
                    val songs = (row.qishuiTracks.orEmpty() + old.qishuiTracks.orEmpty()).distinctBy(Song::remoteId)
                    old.copy(qishuiTracks = songs, trackCount = old.trackCount.takeIf { it >= songs.size } ?: -1,
                        platformData = old.platformData + (TRACKS_FROM_CREDITS to "true") + (TRACK_LIST_NOTE to "上次同步已收藏，保留已读曲目及本次收藏歌曲中署名的曲目"))
                }
            }
            partialSongs && !old.qishuiTracks.isNullOrEmpty() -> {
                val combined = (row.qishuiTracks.orEmpty() + old.qishuiTracks).distinctBy(Song::remoteId)
                if (combined.size == row.qishuiTracks.orEmpty().size) row else row.copy(qishuiTracks = combined, trackCount = -1,
                    platformData = row.platformData + (TRACK_LIST_NOTE to "部分收藏尚未确认，含上次同步的曲目"))
            }
            !row.qishuiTrackListAvailable && !old.qishuiTracks.isNullOrEmpty() -> row.copy(qishuiTracks = old.qishuiTracks,
                platformData = row.platformData + (TRACK_LIST_NOTE to "本次未取得曲目明细，保留上次同步的曲目"))
            else -> row
        }
    }
    return retained.values.toList()
}

internal fun PlatformPlaylist.unconfirmedDirectoryHeart(): PlatformPlaylist {
    if (!favorite) return this
    val data = platformData - DETAIL_COMPLETE - OBSERVED_LIKE_COUNT + (UNCONFIRMED_LIKED_DIRECTORY to "true")
    return copy(platformData = if (qishuiTracks.isNullOrEmpty() || TRACK_LIST_NOTE in data) data
        else data + (TRACK_LIST_NOTE to "红心歌单身份尚未确认"))
}

/** Retained directory rows are available for browsing. Only the current directory can identify the writable heart. */
internal fun QishuiLibraryCollection.retainingDirectoryRows(previous: List<PlatformPlaylist>): List<PlatformPlaylist> =
    if (warning == null) rows else retainingPartial(previous.map { it.unconfirmedDirectoryHeart() })

internal suspend fun readQishuiDirectory(accountId: String, load: suspend (String) -> JsonObject): QishuiLibraryCollection {
    check(validQishuiId(accountId)) { "汽水账号资料缺少用户 ID" }
    val playlists = linkedMapOf<String, PlatformPlaylist>()
    var warning: String? = null
    var conflictingLikes = false
    var readAllPossibleLikes = true
    try {
        readQishuiPages(listOf("playlists", "playlist", "items", "list"), load, pcList = true) { raw ->
            val item = try {
                qishuiPlaylist(raw, accountId)
            } catch (error: IllegalStateException) {
                val wrapper = raw as? JsonObject
                val item = (wrapper?.get("playlist") as? JsonObject) ?: wrapper
                val type = item?.text("type")?.toIntOrNull()
                if (type == null || type == 1) readAllPossibleLikes = false
                warning = "汽水歌单目录有部分条目无法确认，${error.message ?: "请刷新重试"}"
                return@readQishuiPages
            }
            val previous = playlists.putIfAbsent(item.id, item)
            if (previous != null) {
                warning = "汽水歌单目录分页有重叠，部分条目尚未确认"
                if (item.favorite && previous.qishuiNativePlaylistId != item.qishuiNativePlaylistId) conflictingLikes = true
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (playlists.isEmpty()) throw error
        readAllPossibleLikes = false
        warning = "汽水歌单目录只取得部分条目，${error.message ?: "请刷新重试"}"
    }
    if (conflictingLikes) playlists.remove(QISHUI_LIKED_VIEW_ID)
    else if (!readAllPossibleLikes) playlists[QISHUI_LIKED_VIEW_ID]?.let { playlists[it.id] = it.unconfirmedDirectoryHeart() }
    return QishuiLibraryCollection(playlists.values.toList(), warning)
}

internal suspend fun readQishuiPlaylists(accountId: String, load: suspend (String) -> JsonObject): List<PlatformPlaylist> {
    val result = readQishuiDirectory(accountId, load)
    check(result.warning == null) { result.warning.orEmpty() }
    return result.rows
}

private fun qishuiVipStageToType(stage: String?): Int? = when (stage?.trim()?.lowercase()) {
    "svip" -> 2
    "vip", "free_vip" -> 1
    else -> null
}

/**
 * PC write endpoints often serialize protobuf `status_code = 0` by omitting the field while
 * returning a clean `status_info` envelope (`{"status_info":{"log_id":"..."}}`). Any non-zero
 * business code or error still throws [QishuiBusinessRejection] immediately.
 */
internal fun requireQishuiPcWriteSuccess(
    root: JsonObject,
    failureMessage: String = "汽水音乐未确认本次操作，请刷新后重试",
) {
    val confirmed = qishuiBusinessSuccess(root)
    val data = root["data"]
    val statusInfo = root["status_info"] as? JsonObject
        ?: (data as? JsonObject)?.get("status_info") as? JsonObject
    val cleanEnvelope = statusInfo != null && (
        !statusInfo.text("log_id", "logId").isNullOrBlank() ||
            statusInfo["now"] != null ||
            statusInfo.isEmpty()
        )
    check((confirmed || cleanEnvelope) && (data == null || data === JsonNull || data is JsonObject)) {
        failureMessage
    }
}

internal fun parseQishuiCreatedPlaylistId(root: JsonObject): String? {
    val data = qishuiPayload(root)
    val playlist = data["playlist"] as? JsonObject ?: root["playlist"] as? JsonObject
    return playlist?.id("id", "playlist_id") ?: data.id("playlist_id", "id")
}

internal fun parseQishuiCommerceVip(
    root: JsonObject,
    nowEpochSec: Long = Instant.now().epochSecond,
): Int? = parseQishuiCommerceMembership(root, nowEpochSec)?.vipType

internal data class QishuiCommerceMembership(val vipType: Int, val expireTimeMs: Long)

internal fun parseQishuiCommerceMembership(
    root: JsonObject,
    nowEpochSec: Long = Instant.now().epochSecond,
): QishuiCommerceMembership? {
    val data = qishuiPayload(root)
    val membership = (data["membership"] as? JsonObject) ?: (root["membership"] as? JsonObject) ?: return null
    val active = membership["is_membership"]?.flag() ?: return null
    val inactive = QishuiCommerceMembership(0, 0L)
    if (!active) return inactive
    val expireRaw = membership["expire_time"]?.takeUnless { it === JsonNull }
    val seconds = if (expireRaw == null) 0L else
        (expireRaw as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return inactive
    if (seconds < 0L || (seconds > 0L && seconds <= nowEpochSec)) return inactive
    val type = qishuiVipStageToType(membership.text("membership_type", "membershipType")) ?: return inactive
    return QishuiCommerceMembership(type, seconds.takeIf { it <= Long.MAX_VALUE / 1000L }?.times(1000L) ?: 0L)
}

internal fun parseQishuiFeedTracks(root: JsonObject): List<Song> {
    val data = qishuiPayload(root)
    val rawItems = (data["items"] as? JsonArray)
        ?: (data["track_list"] as? JsonArray)
        ?: (data["tracks"] as? JsonArray)
        ?: return emptyList()
    val result = linkedMapOf<String, Song>()
    for (item in rawItems) {
        val song = qishuiMedia(item)?.song() ?: continue
        val trackId = song.remoteId ?: continue
        result.putIfAbsent(trackId, song)
    }
    return result.values.toList()
}

internal fun qishuiCollectedAlbumFromRow(row: PlatformPlaylist): CatalogAlbum? {
    if (row.source != MusicSource.QISHUI || row.qishuiLibraryKind != QishuiLibraryKind.ALBUM || !row.qishuiInCollection) {
        return null
    }
    val nativeId = row.id.removePrefix("${LOCAL_VIEW_PREFIX}album:").takeIf {
        it != row.id && isQishuiCatalogId(it)
    } ?: return null
    return CatalogAlbum(
        source = MusicSource.QISHUI,
        id = nativeId,
        name = row.name,
        artistName = row.creatorName,
        artworkUrl = row.artworkUrl.takeIf(String::isNotBlank),
        releaseDate = row.platformData["releaseDate"],
        songCount = row.trackCount.takeIf { it > 0 },
    )
}

internal fun qishuiCollectedArtistFromJson(item: JsonObject): CatalogArtist? {
    val id = item.id("id", "artist_id")?.takeIf(::isQishuiCatalogId) ?: return null
    val name = item.text("name", "title") ?: return null
    val songCount = item.qishuiTrackCounts().preferredQishuiCount()?.takeIf { it > 0 }
    val albumCount = item.text("count_albums", "album_count")?.toIntOrNull()?.takeIf { it >= 0 }
    return CatalogArtist(
        source = MusicSource.QISHUI,
        id = id,
        name = name,
        artworkUrl = item.cover(),
        songCount = songCount,
        albumCount = albumCount,
    )
}

internal sealed interface QishuiArtistFollowTarget {
    data class Artist(val artistId: String) : QishuiArtistFollowTarget
    data class User(val userId: String) : QishuiArtistFollowTarget
}

internal fun parseQishuiArtistFollowTarget(root: JsonObject, expectedArtistId: String): QishuiArtistFollowTarget {
    require(isQishuiCatalogId(expectedArtistId)) { "汽水歌手标识无效" }
    val data = qishuiPayload(root)
    val info = (data["artist_info"] as? JsonObject) ?: (root["artist_info"] as? JsonObject)
        ?: error("汽水音乐未返回歌手资料")
    val returnedId = info.id("id", "artist_id")
    check(returnedId == expectedArtistId) { "汽水音乐返回的歌手身份不符" }
    return when (info.text("user_artist_type")?.toIntOrNull()) {
        2 -> {
            val userId = (info["user"] as? JsonObject)?.id("id", "user_id")
                ?: error("汽水音乐人缺少用户标识")
            QishuiArtistFollowTarget.User(userId)
        }
        null, 0, 1 -> QishuiArtistFollowTarget.Artist(expectedArtistId)
        else -> error("汽水音乐暂不支持关注此类型歌手")
    }
}

internal fun isQishuiFollowStatusFollowed(status: Int): Boolean {
    require(status in 0..7) { "汽水音乐返回的关注状态无效" }
    return status !in setOf(0, 3)
}

internal fun parseQishuiUserFollowStatus(root: JsonObject, expectedUserId: String): Boolean {
    val data = qishuiPayload(root)
    val user = (data["user"] as? JsonObject) ?: (root["user"] as? JsonObject)
        ?: error("汽水音乐未返回用户资料")
    check(user.id("id", "user_id") == expectedUserId) { "汽水音乐返回的用户身份不符" }
    val state = (data["my_user_state"] as? JsonObject) ?: (root["my_user_state"] as? JsonObject)
        ?: error("汽水音乐未返回关注状态")
    val status = state.text("follow_status")?.toIntOrNull()
        ?: error("汽水音乐返回的关注状态无效")
    return isQishuiFollowStatusFollowed(status)
}

internal fun requireQishuiArtistFollowAck(
    root: JsonObject,
    target: QishuiArtistFollowTarget,
    desired: Boolean,
) {
    requireQishuiPcWriteSuccess(root, "汽水音乐未确认歌手关注结果，请先重新读取状态")
    val data = qishuiPayload(root)
    when (target) {
        is QishuiArtistFollowTarget.User -> {
            val returnedUserId = data.id("user_id") ?: root.id("user_id")
            if (returnedUserId != null) {
                check(returnedUserId == target.userId) { "汽水音乐返回的用户身份不符" }
            }
            val followStatus = (data.text("follow_status") ?: root.text("follow_status"))?.toIntOrNull()
            if (followStatus != null) {
                check(isQishuiFollowStatusFollowed(followStatus) == desired) {
                    "汽水音乐未确认歌手关注结果，请先重新读取状态"
                }
            }
        }
        is QishuiArtistFollowTarget.Artist -> {
            val statusKey = if (desired) "collect_artist_status" else "deleted_artist_status"
            val statuses = (data[statusKey] as? JsonObject) ?: (root[statusKey] as? JsonObject)
            val status = statuses?.text(target.artistId)?.toIntOrNull()
            if (status != null) {
                check(isQishuiFollowStatusFollowed(status) == desired) {
                    "汽水音乐未确认歌手关注结果，请先重新读取状态"
                }
            }
            val idsKey = if (desired) "artist_ids" else "deleted_artists"
            val ids = (data[idsKey] as? JsonArray) ?: (root[idsKey] as? JsonArray)
            if (ids != null) {
                check(ids.any { (it as? JsonPrimitive)?.contentOrNull == target.artistId }) {
                    "汽水音乐未确认歌手关注结果，请先重新读取状态"
                }
            }
        }
    }
}
