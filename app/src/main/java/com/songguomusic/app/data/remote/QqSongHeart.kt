package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.FavoriteStateLedger
import com.songguomusic.app.data.cache.favoriteIdentityKey
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.qqMusicMid
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.readQqSongIdentifiers
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Request

internal data class QqSongHeartStatus(val key: String, val liked: Boolean) {
    fun confirmedFor(requestedKey: String, state: FavoriteStateLedger): Boolean {
        if (state.lookup(key) != liked) QqHeartIssue.STATE_CHANGED.fail()
        if (requestedKey != key && state.lookup(requestedKey) != liked) QqHeartIssue.TRACK_UNKNOWN.fail()
        return liked
    }
}

internal class QqSongHeartException(issue: QqHeartIssue) : IllegalStateException(issue.userMessage) {
    val userMessage = issue.userMessage
}

internal enum class QqHeartIssue(val userMessage: String) {
    STATUS_UNKNOWN("QQ 音乐未返回这首歌的收藏状态，请刷新核对"),
    TRACK_UNKNOWN("QQ 音乐未确认这首歌的曲目标识，请刷新核对"),
    TYPE_UNKNOWN("QQ 音乐未确认这首歌的曲目类型，请刷新核对"),
    WRONG_DIRECTORY("QQ 音乐返回的收藏目录不一致，请刷新核对"),
    STATE_CHANGED("QQ 收藏状态已变化，请刷新核对"),
    REJECTED("QQ 音乐未接受这次收藏操作，请核对账号权限"),
    STILL_LIKED("QQ 回读显示这首歌仍在收藏中，请刷新核对"),
    STILL_UNLIKED("QQ 回读显示这首歌仍未收藏，请刷新核对"),
    ACCEPTED_UNVERIFIED("QQ 已受理请求，暂时无法确认这首歌的收藏状态"),
    WRITE_UNVERIFIED("QQ 未确认这次收藏操作，请稍后刷新核对");

    fun fail(): Nothing = throw QqSongHeartException(this)
}

internal fun unconfirmedQqSongHeart(receipt: QqWriteReceipt, observed: Boolean?): Nothing = when {
    receipt == QqWriteReceipt.REJECTED -> QqHeartIssue.REJECTED
    observed == true -> QqHeartIssue.STILL_LIKED
    observed == false -> QqHeartIssue.STILL_UNLIKED
    receipt == QqWriteReceipt.ACCEPTED -> QqHeartIssue.ACCEPTED_UNVERIFIED
    else -> QqHeartIssue.WRITE_UNVERIFIED
}.fail()

/** One song and one account operation. Only a matched detail can bind a number to the status MID. */
internal class QqSongHeart(
    private val song: Song,
    private val cookie: String,
    private val owner: String,
    private val read: suspend (Request) -> JsonObject,
) {
    private val known = song.qqSongIdentifiers()
    private var verifiedTrack: Song? = null

    suspend fun status(): QqSongHeartStatus {
        val mid = known.mid ?: checkNotNull(trackForWrite().qqSongIdentifiers().mid)
        val request = qqAccountMusicuRequest(cookie, owner, "music.musicasset.SongFavRead", "IsSongFanByMid", buildJsonObject {
            put("v_songMid", buildJsonArray { add(JsonPrimitive(mid)) })
        })
        val data = readData(request, QqHeartIssue.STATUS_UNKNOWN)
        val value = (data["m_fan"] as? JsonObject)?.get(mid) as? JsonPrimitive
        val liked = value?.takeUnless { it.isString }?.booleanOrNull
            ?: QqHeartIssue.STATUS_UNKNOWN.fail()
        return QqSongHeartStatus(verifiedTrack?.favoriteIdentityKey() ?: "QQ:$mid", liked)
    }

    suspend fun trackForWrite(): Song {
        verifiedTrack?.let { return it }
        if (known.id == null && known.mid == null) QqHeartIssue.TRACK_UNKNOWN.fail()
        val request = qqAccountMusicuRequest(cookie, owner, "music.pf_song_detail_svr", "get_song_detail_yqq", buildJsonObject {
            put("song_type", 0)
            if (known.mid != null) {
                put("song_mid", known.mid)
                put("song_id", "0")
            } else put("song_id", checkNotNull(known.id).toLong())
        })
        val info = readData(request, QqHeartIssue.TRACK_UNKNOWN)["track_info"] as? JsonObject ?: QqHeartIssue.TRACK_UNKNOWN.fail()
        val id = info.uniqueHeartIdentifier(listOf("id", "songid", "song_id", "songId")) {
            readQqSongIdentifiers(it.contentOrNull) { null }.id
        }
        val mid = info.uniqueHeartIdentifier(listOf("mid", "songmid", "song_mid", "songMid")) {
            if (it.isString) qqMusicMid(it.contentOrNull) else null
        }
        if (id == null || mid == null || !known.matches(QqSongIdentifiers(id, mid))) QqHeartIssue.TRACK_UNKNOWN.fail()
        val types = listOf("songtype", "type").filter(info::containsKey).map {
            (info[it] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.takeIf { value -> value >= 0 }
                ?: QqHeartIssue.TYPE_UNKNOWN.fail()
        }.distinct()
        if (types.size > 1) QqHeartIssue.TYPE_UNKNOWN.fail()
        val fields = song.platformData.toMutableMap().apply {
            put("songid", id)
            put("songmid", mid)
            remove("songtype") // A directory card may have supplied its own row type.
            types.singleOrNull()?.let { put("songtype", it.toString()) }
        }
        return song.copy(platformData = fields).also { verifiedTrack = it }
    }

    private suspend fun readData(request: Request, issue: QqHeartIssue): JsonObject {
        val root = try { read(request) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (refused: QqMusicuRejected) { throw refused }
        catch (_: IllegalStateException) { issue.fail() }
        return qqSongHeartData(root, write = false) ?: issue.fail()
    }
}

private fun JsonObject.uniqueHeartIdentifier(keys: List<String>, parse: (JsonPrimitive) -> String?): String? =
    keys.filter(::containsKey).map { key -> (this[key] as? JsonPrimitive)?.let(parse) }.distinct().singleOrNull()

/** A definite refusal takes precedence over a missing or malformed acknowledgement at another layer. */
private fun qqSongHeartCodes(root: JsonObject?, write: Boolean): Boolean {
    val req = root?.get("req") as? JsonObject
    val data = req?.get("data") as? JsonObject
    val result = if (write) data?.get("result") as? JsonObject else null
    var valid = true
    for (layer in listOfNotNull(root, req, data, result)) {
        for (field in listOf("code", "ret", "retCode", "retcode", "subcode")) {
            if (field !in layer) continue
            val code = (layer[field] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            if (code == null) valid = false else if (code != 0L) throw QqMusicuRejected(code, favorite = write)
        }
    }
    return valid
}

private fun qqSongHeartData(root: JsonObject?, write: Boolean): JsonObject? {
    if (!qqSongHeartCodes(root, write) || root == null || "code" !in root) return null
    val req = root["req"] as? JsonObject ?: return null
    val data = req["data"] as? JsonObject ?: return null
    return data.takeIf { "code" in req && (!write || "retCode" in data) }
}

internal fun qqSongHeartWriteReceipt(root: JsonObject?): QqWriteReceipt {
    val result = qqSongHeartData(root, write = true)?.get("result") as? JsonObject ?: return QqWriteReceipt.UNKNOWN
    for (field in listOf("dirId", "dirid")) {
        if (field in result && (result[field] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() != 201L) QqHeartIssue.WRONG_DIRECTORY.fail()
    }
    return QqWriteReceipt.ACCEPTED
}

/** Apply an individually confirmed heart only to a retained list with comparable track identities. */
internal fun reconcileQqSongHeart(current: List<Song>, track: Song, liked: Boolean): List<Song> =
    when (qqPlaylistMembership(current, track)) {
        true -> if (liked) current else current.filterNot { it.matchesPlatformTrack(track) }
        false -> if (liked) listOf(track) + current else current
        null -> current
    }
