package com.songguomusic.app.data.remote

import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.qqSongIdentifiers
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal fun qqPlaylistPageParams(dirId: Long, tid: Long, encryptedUin: String?, offset: Int, size: Int) = buildJsonObject {
    put("disstid", tid)
    put("dirid", dirId)
    put("song_begin", offset)
    put("song_num", size)
    put("tag", true)
    put("userinfo", true)
    put("orderlist", true)
    put("onlysonglist", offset != 0)
    encryptedUin?.let { put("enc_host_uin", it) }
}

internal fun qqCollectedCgiRequest(url: String, cookie: String): Request = Request.Builder().url(url)
    .header("User-Agent", "SongguoMusic/${BuildConfig.VERSION_NAME}").header("Cookie", cookie).build()

/** Sends the user's own music ticket under the app's identity. */
internal fun qqAccountMusicuRequest(cookie: String, owner: String, module: String, method: String, params: JsonObject): Request {
    // Stored QR sessions also contain profile text and refresh credentials. Only the music ticket belongs on this request.
    val session = normalizeQqQrCookies(cookieMap(cookie))
    val comm = qqDailyAccountComm(session, owner)
    val body = buildJsonObject {
        put("comm", comm)
        put("req", buildJsonObject { put("module", module); put("method", method); put("param", params) })
    }
    return qqCollectedCgiRequest("https://u.y.qq.com/cgi-bin/musicu.fcg", qqMusicTicketCookie(owner, session.getValue("qm_keyst"))).newBuilder()
        .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
}

internal fun qqCollectedRequest(cookie: String, owner: String, encryptedOwner: String, offset: Int, size: Int, playlistId: Long? = null): Request {
    require(encryptedOwner.isNotBlank() && offset >= 0 && size > 0 && (playlistId == null || playlistId > 0))
    return if (playlistId == null) {
        qqAccountMusicuRequest(cookie, owner, "music.musicasset.PlaylistFavRead", "CgiGetPlaylistFavInfo", buildJsonObject {
            put("uin", encryptedOwner); put("offset", offset); put("size", size)
        })
    } else {
        qqAccountMusicuRequest(cookie, owner, "music.srfDissInfo.DissInfo", "CgiGetDiss",
            qqPlaylistPageParams(0, playlistId, encryptedOwner, offset, size))
    }
}

internal enum class QqLibraryGroup(val title: String) {
    FAVORITES("我喜欢的歌曲"), CREATED("自建歌单"), COLLECTED("收藏歌单"),
}

internal data class QqLibraryDirectory(
    val rows: List<PlatformPlaylist>,
    val warning: String?,
    val usedCachedRows: Boolean,
)

/** The caller supplies the current account's retained snapshot, including legacy rows without a row-level owner. */
internal suspend fun readQqLibraryDirectory(
    owner: String,
    previous: List<PlatformPlaylist>,
    load: suspend (QqLibraryGroup) -> List<PlatformPlaylist>,
): QqLibraryDirectory = coroutineScope {
    val results = QqLibraryGroup.entries.map { group ->
        async {
            val result = try {
                val rows = load(group)
                check(rows.all { it.source == MusicSource.QQ && it.platformData["qq_owner"] == owner }) { "QQ 返回了其他账号的歌单目录" }
                Result.success(rows)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            group to result
        }
    }.awaitAll().toMap()
    val failures = results.filterValues { it.isFailure }
    val failedNames = failures.map { (group, result) ->
        when (val error = result.exceptionOrNull()) {
            is QqMusicuRejected -> "${group.title}（平台返回 ${error.code}）"
            is MetadataResponseException -> "${group.title}（HTTP ${error.statusCode}）"
            else -> group.title
        }
    }.joinToString("、")
    if (failures.size == results.size) {
        val message = "QQ 音乐暂时无法读取$failedNames，请稍后刷新"
        if (failures.values.all { isTransientMetadataFailure(checkNotNull(it.exceptionOrNull())) }) throw IOException(message)
        error(message)
    }
    val freshIds = results.values.flatMap { it.getOrNull().orEmpty() }.mapTo(hashSetOf(), PlatformPlaylist::id)
    val cached = previous.filter {
        it.source == MusicSource.QQ && it.platformData["qq_owner"]?.let { id -> id == owner } != false && it.id !in freshIds
    }.groupBy { row ->
        when {
            row.favorite || row.id == "profile:favorites" -> QqLibraryGroup.FAVORITES
            row.owned -> QqLibraryGroup.CREATED
            else -> QqLibraryGroup.COLLECTED
        }
    }
    val usedCachedRows = failures.keys.any { !cached[it].isNullOrEmpty() }
    val rows = results.flatMap { (group, result) -> result.getOrNull() ?: cached[group].orEmpty() }
    val warning = if (failures.isEmpty()) null else buildString {
        append("QQ 音乐暂时无法读取").append(failedNames)
        if (usedCachedRows) append("，保留了上次读取的歌单")
        append("，请稍后刷新")
    }
    QqLibraryDirectory(rows.distinctBy(PlatformPlaylist::id), warning, usedCachedRows)
}

private fun JsonObject.playlistText(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
}

private fun JsonObject.playlistLabel(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
}

/** Only the creator on the requested profile can supply an encrypted directory ID. */
internal fun qqCollectedProfileOwner(root: JsonObject, owner: String): String {
    check(qqCgiReceipt(root) == QqWriteReceipt.ACCEPTED) { "QQ 未确认当前账号的个人资料" }
    val creator = (root["data"] as? JsonObject)?.get("creator") as? JsonObject ?: error("QQ 未返回当前账号的资料")
    if ("musicid" in creator) check(creator.playlistText("musicid")?.removePrefix("o")?.toLongOrNull()?.toString() == owner) {
        "QQ 返回了其他账号的个人资料"
    }
    val numericUin = creator.playlistText("uin")?.removePrefix("o")?.toLongOrNull()
    check(numericUin == null || numericUin.toString() == owner) { "QQ 返回了其他账号的个人资料" }
    return qqCollectedEncryptedOwner { creator.playlistLabel(it) } ?: error("QQ 账号缺少可核对的收藏目录标识，请重新登录")
}

internal fun qqCollectedEncryptedOwner(field: (String) -> String?): String? {
    val ids = listOf("encryptUin", "euin", "encrypt_uin", "encryptuin").mapNotNull { field(it)?.trim()?.takeIf(String::isNotEmpty) }.distinct()
    check(ids.size <= 1) { "QQ 登录中的账号标识不一致，请重新登录" }
    return ids.firstOrNull()
}

private fun JsonObject.collectedId(): Long? {
    fun number(key: String): Long? {
        if (key !in this) return null
        val id = playlistText(key)?.toLongOrNull()?.takeIf { it >= 0 } ?: error("QQ 收藏歌单编号无效")
        return id.takeIf { it > 0 }
    }
    val ids = listOf("tid", "dissid", "disstid").mapNotNull(::number).distinct()
    check(ids.size <= 1) { "QQ 收藏歌单编号不一致，请刷新核对" }
    return ids.firstOrNull() ?: number("id")
}

private fun parseQqCollectedPlaylist(row: JsonObject, owner: String): PlatformPlaylist {
    val id = row.collectedId() ?: error("QQ 收藏歌单缺少编号")
    val name = row.playlistLabel("name", "title", "dissname", "dirName") ?: error("QQ 收藏歌单缺少名称")
    val count = row.qqTotal("songNum", "songnum", "song_cnt", "song_count", "total_song_num")
    val cover = row.playlistLabel("bigpicUrl", "picUrl", "picurl", "coverUrl", "logo", "albumPicUrl")
    val creator = row.playlistLabel("nickname", "nick", "creatorName", "creator")
        ?: (row["creator"] as? JsonObject)?.playlistLabel("nickname", "nick", "name")
    return PlatformPlaylist(MusicSource.QQ, id.toString(), name, count ?: 0, normalizeArtwork(cover),
        writable = false, owned = false, creatorName = creator.orEmpty(), platformData = buildMap {
            put("qq_owner", owner)
            put("collected", "true")
            if (count != null) put("qq_count_known", "true")
        })
}

/** QQ offsets count all returned rows. Adjacent pages may overlap, so deduplication never drives the cursor. */
internal suspend fun readQqCollectedPlaylistPages(
    owner: String,
    load: suspend (offset: Int, size: Int) -> JsonObject,
): List<PlatformPlaylist> {
    val playlists = linkedMapOf<String, PlatformPlaylist>()
    var offset = 0
    var total: Int? = null
    while (true) {
        val data = qqMusicuData(load(offset, 100))
        val rows = data["v_list"] as? JsonArray ?: error("QQ 收藏歌单响应缺少列表")
        check(rows.size <= 100) { "QQ 收藏歌单条目超出请求范围" }
        data.qqTotal("total")?.let { count ->
            check(total == null || total == count) { "QQ 收藏歌单在翻页期间发生变化，请刷新" }
            total = count
        }
        val moreFlags = listOf("hasmore", "hasMore", "HasMore").filter(data::containsKey).map { key ->
            when (data.playlistText(key)) {
                "1", "true" -> true
                "0", "false" -> false
                else -> error("QQ 收藏歌单分页标记无效")
            }
        }.distinct()
        check(moreFlags.size <= 1) { "QQ 收藏歌单分页标记不一致" }
        val before = playlists.size
        for (value in rows) {
            val row = value as? JsonObject ?: error("QQ 收藏歌单含有无法识别的条目")
            val playlist = parseQqCollectedPlaylist(row, owner)
            playlists.putIfAbsent(playlist.id, playlist)
        }
        check(rows.size <= Int.MAX_VALUE - offset) { "QQ 收藏歌单数量超出支持范围" }
        offset += rows.size
        val count = total
        val more = moreFlags.firstOrNull() ?: count?.let { playlists.size < it } ?: error("QQ 未确认收藏歌单分页是否结束")
        check(count == null || playlists.size <= count && more == (playlists.size < count)) { "QQ 收藏歌单分页与总数不一致" }
        check(before == 0 || rows.isEmpty() || playlists.size > before) { "QQ 收藏歌单分页重复，请刷新" }
        if (!more) {
            check(count == null || playlists.size == count) { "QQ 收藏歌单尚未读全，请刷新" }
            return playlists.values.toList()
        }
        check(playlists.size > before) { "QQ 收藏歌单分页没有新条目，请刷新" }
    }
}

internal fun validateQqCatalogStart(root: JsonObject, section: QqPlaylistSection) {
    val page = parseQqPlaylistPage(root, section)
    check(page.rows.isNotEmpty() || page.total == 0 || page.hasMore == false) { "QQ 未确认当前歌单目录为空，请刷新" }
}

internal fun validateQqCollectedDocument(document: JsonObject, id: String) {
    check(qqCgiReceipt(document) == QqWriteReceipt.ACCEPTED) { "QQ 未确认收藏歌单读取，请刷新" }
    val info = (document["cdlist"] as? JsonArray)?.singleOrNull() as? JsonObject
    check(info?.collectedId()?.toString() == id) { "QQ 未确认所选的收藏歌单" }
}

/** The account's song service uses fixed windows. Its total can include rows with no readable track. */
internal suspend fun readQqCollectedSongPages(
    playlist: PlatformPlaylist,
    load: suspend (offset: Int, size: Int) -> JsonObject,
): List<Song> {
    val id = playlist.id.toLongOrNull()
    check(playlist.source == MusicSource.QQ && !playlist.owned && !playlist.writable && !playlist.favorite && id != null && id > 0) {
        "QQ 收藏歌单编号或归属无效"
    }
    val songs = mutableListOf<Song>()
    val identities = mutableMapOf<String, QqSongIdentifiers>()
    val uploads = mutableSetOf<JsonObject>()
    val size = 1_000
    var offset = 0
    var rawCount = 0L
    var total: Int? = null
    while (true) {
        val root = load(offset, size)
        val page = parseQqPlaylistPage(root, QqPlaylistSection.MUSICU_DETAIL)
        val data = qqMusicuData(root)
        val info = data["dirinfo"] as? JsonObject
        val returnedId = info?.collectedId()
        if (returnedId != null) check(returnedId == id) { "QQ 返回了其他收藏歌单" }
        else if (offset == 0) {
            // Some signed-in responses omit the numeric ID. A named, nonempty result can still be displayed.
            check(page.rows.isNotEmpty() && info?.playlistLabel("title", "dissname", "name") == playlist.name) { "QQ 未确认所选的收藏歌单" }
        }
        check(page.rows.size <= size) { "QQ 收藏歌单曲目超出请求范围" }
        page.total?.let { value ->
            check(total == null || total == value) { "QQ 收藏歌单在翻页期间发生变化，请刷新" }
            total = value
        }
        val before = songs.size + uploads.size
        for (row in page.rows) {
            val item = row as JsonObject
            val track = (item["data"] as? JsonObject) ?: item
            val mid = listOf("mid", "songmid").firstOrNull(track::containsKey)
            val number = track.playlistText("id", "songid")
            if (mid != null && (track[mid] as? JsonPrimitive)?.contentOrNull == "" && (number == null || number == "0") &&
                track.playlistLabel("title", "name", "songname") != null) {
                uploads += track // A local upload has no service song ID, but its row advances the window.
                continue
            }
            val song = parseQqPlaylistSong(item, QqPlaylistSection.MUSICU_DETAIL)
            val ids = song.qqSongIdentifiers()
            val prior = listOfNotNull(ids.id?.let(identities::get), ids.mid?.let(identities::get)).distinct()
            check(prior.size <= 1 && prior.all { it.matches(ids) }) { "QQ 收藏歌单曲目标识冲突，请刷新" }
            val known = prior.firstOrNull()
            if (known == null) songs += song
            val joined = QqSongIdentifiers(ids.id ?: known?.id, ids.mid ?: known?.mid)
            joined.id?.let { identities[it] = joined }
            joined.mid?.let { identities[it] = joined }
        }
        val count = total
        rawCount += page.rows.size
        val more = page.hasMore ?: when {
            count == null -> error("QQ 未确认收藏歌单的最后一页")
            rawCount == count.toLong() -> false
            rawCount < count && page.rows.size == size -> true
            else -> error("QQ 收藏歌单缺少可核对的分页标记")
        }
        val advanced = songs.size + uploads.size > before
        check(offset == 0 || advanced) { "QQ 收藏歌单分页未返回新曲目，请刷新" }
        check(count == null || songs.size <= count) { "QQ 收藏歌单曲目与总数不一致" }
        if (!more) {
            if (songs.isEmpty()) check(offset == 0 && page.rows.isEmpty() && returnedId == id &&
                (count == 0 || count == null && page.hasMore == false && playlist.trackCount == 0)) { "QQ 未确认收藏歌单为空，请刷新" }
            return songs
        }
        check(page.rows.isNotEmpty() && advanced && offset <= Int.MAX_VALUE - size &&
            (count == null || songs.size < count)) { "QQ 收藏歌单曲目分页未完成，请刷新" }
        offset += size
    }
}

internal class QqIncompleteStandardPlaylist(val observed: JsonArray, val expected: Int?) :
    IllegalStateException("QQ 未返回可核对的完整歌单，保留已有内容")

/** A successfully read but truncated account document can be completed from the ordinary public playlist. */
internal suspend fun readQqCollectedPlaylistSongs(
    playlist: PlatformPlaylist,
    readAccount: suspend () -> List<Song>,
    readPublic: suspend (String) -> Pair<PlatformPlaylist, List<Song>>,
): List<Song> {
    check(playlist.source == MusicSource.QQ && !playlist.owned && !playlist.writable && !playlist.favorite &&
        playlist.id.toLongOrNull()?.let { it > 0 } == true) { "QQ 收藏歌单编号或归属无效" }
    val songs = try {
        readAccount()
    } catch (short: QqIncompleteStandardPlaylist) {
        val received = short.observed.size
        if (received == 0 || short.expected?.let { it <= received } == true) throw short
        val catalogCount = playlist.trackCount.takeIf { it > 0 || playlist.platformData["qq_count_known"] == "true" }
        check(catalogCount == null || short.expected == null || catalogCount == short.expected) { "QQ 收藏歌单的数量已变化，请刷新音乐库" }
        val (detail, rows) = readPublic(playlist.id)
        check(detail.source == MusicSource.QQ && detail.id == playlist.id && detail.trackCount == rows.size &&
            rows.size > received && (short.expected == null || rows.size == short.expected) &&
            (catalogCount == null || rows.size == catalogCount) && rows.all { it.source == MusicSource.QQ }) { "QQ 公开歌单与收藏详情不一致，请刷新" }
        val visible = buildMap<String, QqSongIdentifiers> {
            for (row in rows) {
                val ids = row.qqSongIdentifiers()
                ids.id?.let { put(it, ids) }
                ids.mid?.let { put(it, ids) }
            }
        }
        check(short.observed.all { row ->
            val accountIds = parseQqPlaylistSong(row as JsonObject, QqPlaylistSection.STANDARD).qqSongIdentifiers()
            (accountIds.id?.let(visible::get) ?: accountIds.mid?.let(visible::get))?.matches(accountIds) == true
        }) { "QQ 公开曲目与已读取的收藏歌单不一致，请刷新" }
        rows
    }
    check(songs.all { it.source == MusicSource.QQ }) { "QQ 收藏歌单返回了其他来源的歌曲" }
    check(songs.isNotEmpty() || playlist.trackCount == 0) { "QQ 收藏目录仍列有歌曲，详情暂未确认，请刷新音乐库" }
    return songs
}
