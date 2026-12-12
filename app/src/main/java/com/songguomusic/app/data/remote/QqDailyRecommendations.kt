package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.qqSongIdentifiers
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private const val QQ_DAILY_FEED_TITLE = "每日30首"
internal data class QqDailyPlaylist(val id: Long, val songs: List<Song>)

/** Use only the QQ Music ticket from the account login. Generic web and refresh keys cannot stand in for it. */
internal fun qqDailyAccountComm(normalized: Map<String, String>, owner: String): JsonObject {
    val musicId = normalized["musicid"].orEmpty().removePrefix("o").trimStart('0')
    check(musicId.isNotEmpty() && musicId.all { it in '0'..'9' } && musicId == owner) {
        "QQ 音乐账号标识不一致，请重新登录后加载每日推荐"
    }
    val key = normalized["qm_keyst"]?.takeIf(String::isNotBlank) ?: error("请完成 QQ 音乐登录后读取每日推荐")
    return buildJsonObject {
        put("format", "json")
        put("uin", musicId)
        put("authst", key)
        (normalized["tmeLoginType"] ?: normalized["loginType"])?.toIntOrNull()?.let { put("tmeLoginType", it) }
    }
}

private fun JsonObject.field(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull

/** Both musicu and the requested method must acknowledge this read. Retain data-level refusals. */
private fun dailyResponse(root: JsonObject): JsonObject {
    val result = root["req"] as? JsonObject ?: error("QQ 音乐未返回每日推荐请求结果")
    val data = result["data"] as? JsonObject
    check(root.field("code")?.toLongOrNull() == 0L && result.field("code")?.toLongOrNull() == 0L && data != null) {
        "QQ 音乐未确认每日推荐请求，请检查登录状态后重试"
    }
    for (container in listOf(root, result, data)) {
        for (key in listOf("code", "ret", "retcode", "retCode", "subcode")) {
            check(key !in container || container.field(key)?.toLongOrNull() == 0L) {
                "QQ 音乐未允许读取每日推荐，请检查登录状态后重试"
            }
        }
    }
    return data
}

private fun JsonObject.children(key: String): List<JsonObject> =
    (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

private data class QqDailyCard(val playlistId: Long, val songCount: Int?)

private fun dailyPlaylistCard(feed: JsonObject): QqDailyCard {
    val cards = feed.children("v_shelf").flatMap { it.children("v_niche") }.flatMap { it.children("v_card") }
        .filter { it.field("type")?.toIntOrNull() == 500 && it.field("title") == QQ_DAILY_FEED_TITLE }
    check(cards.isNotEmpty()) { "当前 QQ 音乐账号的推荐页未提供每日推荐" }
    val ids = cards.map { card ->
        card.field("id")?.toLongOrNull()?.takeIf { it > 0 } ?: error("QQ 音乐的每日推荐卡片缺少有效歌单编号")
    }.distinct()
    val id = ids.singleOrNull() ?: error("QQ 音乐返回了多个每日推荐歌单，请刷新后重试")
    val counts = cards.mapNotNull { it.count("song_cnt") }.distinct()
    check(counts.size <= 1) { "QQ 音乐的每日推荐卡片数量已变化，请重新加载" }
    return QqDailyCard(id, counts.singleOrNull())
}

private fun JsonObject.count(key: String): Int? {
    if (key !in this) return null
    return field(key)?.toIntOrNull()?.takeIf { it >= 0 } ?: error("QQ 音乐返回的每日推荐数量无效")
}

/** Discover the account's shelf card, then follow that same disstid for every detail page. */
internal suspend fun readQqDailyPlaylist(
    encryptedHostUin: String,
    request: suspend (module: String, method: String, param: JsonObject) -> JsonObject,
): QqDailyPlaylist {
    val feed = dailyResponse(request("music.recommend.RecommendFeed", "get_recommend_feed", buildJsonObject {
        put("direction", 0)
        put("page", 1)
        put("v_cache", buildJsonArray {})
        put("v_uniq", buildJsonArray {})
        put("s_num", 0)
    }))
    val (playlistId, expectedCount) = dailyPlaylistCard(feed)
    val songs = mutableListOf<Song>()
    val seen = mutableSetOf<String>()
    var total = expectedCount
    do {
        val begin = songs.size
        val data = dailyResponse(request("music.srfDissInfo.aiDissInfo", "uniform_get_Dissinfo", buildJsonObject {
            put("disstid", playlistId)
            put("userinfo", 1)
            put("tag", 1)
            put("orderlist", 1)
            put("song_begin", begin)
            put("song_num", 100)
            put("onlysonglist", if (begin == 0) 0 else 1)
            put("enc_host_uin", encryptedHostUin)
        }))
        val info = data["dirinfo"]?.let { it as? JsonObject ?: error("QQ 音乐返回的日推歌单信息无效") }
        if (info != null) {
            // A tid/dissid names the global playlist. dirid is the user's local folder number.
            val explicitIds = listOf("disstid", "dissid", "tid").filter(info::containsKey)
            val echoedIds = explicitIds.ifEmpty { listOf("id").filter(info::containsKey) }
            check(echoedIds.all { info.field(it)?.toLongOrNull() == playlistId }) {
                "QQ 音乐返回了其他歌单，请重新加载每日推荐"
            }
        }
        val totals = listOfNotNull(total, data.count("total_song_num"), info?.count("songnum"), info?.count("songNum"),
            info?.count("song_cnt")).distinct()
        check(totals.size <= 1) { "QQ 音乐在读取期间更新了每日推荐，请刷新后重试" }
        total = totals.singleOrNull()
        val rows = data["songlist"] as? JsonArray ?: error("QQ 音乐未返回每日推荐曲目列表")
        check(data.count("songlist_size")?.let { it == rows.size } != false) { "QQ 音乐返回的每日推荐曲目不完整" }
        for (row in rows) {
            val item = row as? JsonObject ?: error("QQ 音乐返回了无法识别的日推曲目")
            val song = try {
                parseQqPlaylistSong(item["track"] as? JsonObject ?: item, QqPlaylistSection.STANDARD)
            } catch (_: IllegalStateException) {
                error("QQ 音乐返回的每日推荐曲目信息不完整，请重新加载")
            }
            val ids = song.qqSongIdentifiers()
            check(listOfNotNull(ids.id, ids.mid).all(seen::add)) { "QQ 音乐返回了重复的日推曲目，请重新加载" }
            songs += song
        }
        val more = when (data.field("hasmore")) {
            "1", "true" -> true
            "0", "false" -> false
            else -> if ("hasmore" in data) error("QQ 音乐返回的日推分页标记无效") else null
        }
        val remaining = total?.let {
            check(songs.size <= it) { "QQ 音乐返回的日推曲目超过了歌单总数" }
            songs.size < it
        }
        check(more == null || remaining == null || more == remaining) { "QQ 音乐返回的每日推荐列表不完整" }
        val nextPage = more ?: remaining ?: error("QQ 音乐未确认每日推荐列表完整，请重新加载")
        if (!nextPage) return QqDailyPlaylist(playlistId, songs)
        check(rows.isNotEmpty()) { "QQ 音乐未返回每日推荐的后续曲目" }
    } while (true)
}
