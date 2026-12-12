package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.qqSongIdentifiers
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val qqMusicJson = "application/json; charset=utf-8".toMediaType()
internal const val QQ_PLAYLIST_BASE_WRITE = "music.musicasset.PlaylistBaseWrite"
internal const val QQ_PLAYLIST_DETAIL_WRITE = "music.musicasset.PlaylistDetailWrite"

internal fun qqMusicTicketCookie(owner: String, ticket: String) =
    "uin=$owner; qqmusic_uin=$owner; qm_keyst=$ticket; qqmusic_key=$ticket"

internal fun qqMusicLibraryRequest(
    cookie: String,
    owner: String,
    module: String,
    method: String,
    params: JsonObject,
): Request {
    val credentials = normalizeQqQrCookies(cookieMap(cookie))
    val musicId = credentials["musicid"]?.removePrefix("o")?.toLongOrNull()?.takeIf { it > 0L }
    check(musicId != null && musicId.toString() == owner) { "QQ 音乐登录账号不一致，请重新登录" }
    val ticket = credentials["qm_keyst"]?.takeIf(String::isNotBlank)
        ?: error("请重新扫码登录 QQ 音乐后操作歌单")
    val loginType = sequenceOf("tmeLoginType", "loginType")
        .mapNotNull { credentials[it]?.toIntOrNull()?.takeIf { value -> value > 0 } }.firstOrNull()
        ?: when (credentials["login_type"]) {
            "1" -> 2 // The original cookie uses 1 for QQ and 2 for WeChat.
            "2" -> 1
            else -> if (ticket.startsWith("W_X")) 1 else 2 // Older logins stored only the QQ Music ticket.
        }
    val payload = buildJsonObject {
        put("comm", buildJsonObject {
            put("ct", 24)
            put("cv", 0)
            put("format", "json")
            put("platform", "yqq")
            put("tmeAppID", "qqmusic")
            put("uin", musicId)
            put("authst", ticket)
            put("tmeLoginType", loginType)
            put("g_tk", qqGtkHash(ticket))
        })
        put("req", buildJsonObject {
            put("module", module)
            put("method", method)
            put("param", params)
        })
    }
    return Request.Builder().url("https://u.y.qq.com/cgi-bin/musicu.fcg")
        .header("Cookie", qqMusicTicketCookie(musicId.toString(), ticket))
        .header("Origin", "https://y.qq.com")
        .header("Referer", "https://y.qq.com/")
        .post(payload.toString().toRequestBody(qqMusicJson))
        .build()
}

internal fun qqPublishedPlaylistId(playlist: PlatformPlaylist): Long =
    (playlist.id.toLongOrNull() ?: playlist.platformData["qq_tid"]?.toLongOrNull())?.takeIf { it > 0L } ?: 0L

internal fun qqTrackWriteRequest(cookie: String, owner: String, playlist: PlatformPlaylist, song: Song, adding: Boolean): Request {
    val directory = qqDirectoryId(playlist)?.toLongOrNull()
    check(directory != null && playlist.writable && playlist.platformData["qq_owner"] == owner) { "QQ 歌单归属无法核对，请刷新" }
    val songId = song.qqSongIdentifiers().id?.toLongOrNull() ?: error("QQ 未提供可核对的数字歌曲 ID")
    val catalogType = if (directory == 201L && "songtype" !in song.platformData) 0
        else song.platformData["songtype"]?.toIntOrNull()?.takeIf { it >= 0 } ?: error("QQ 未提供可核对的歌曲类型")
    val type = when (catalogType) {
        0, 1 -> 0
        5, 111, 112, 113 -> catalogType
        else -> 1
    }
    val params = buildJsonObject {
        put("dirId", directory)
        if (directory != 201L) {
            put("tid", qqPublishedPlaylistId(playlist))
            put("bFmtUtf8", true)
        }
        put("v_songInfo", buildJsonArray {
            add(buildJsonObject {
                put("songId", songId)
                put("songType", type)
            })
        })
    }
    val method = if (adding) "AddSonglist" else "DelSonglist"
    return if (directory == 201L) qqAccountMusicuRequest(cookie, owner, QQ_PLAYLIST_DETAIL_WRITE, method, params)
        else qqMusicLibraryRequest(cookie, owner, QQ_PLAYLIST_DETAIL_WRITE, method, params)
}

/** Submit once. Only the requested state observed after the submission confirms success. */
internal suspend fun confirmQqTrackWrite(
    target: Boolean,
    write: suspend () -> QqWriteReceipt,
    readBack: suspend () -> Boolean?,
    waitForSync: (suspend () -> Unit)? = null,
    unconfirmed: (QqWriteReceipt, Boolean?) -> Nothing = ::unconfirmedQqPlaylistWrite,
) {
    val receipt = try { write() } catch (_: java.io.IOException) { QqWriteReceipt.UNKNOWN }
    if (receipt == QqWriteReceipt.REJECTED) unconfirmed(receipt, null)
    var lastObserved: Boolean? = null
    val confirmed = readQqMutationResult(read = {
        val observed = readBack()
        if (observed != null) lastObserved = observed
        observed?.takeIf { it == target }
    }, waitForSync = waitForSync)
    if (confirmed == null) unconfirmed(receipt, lastObserved)
}

private fun unconfirmedQqPlaylistWrite(receipt: QqWriteReceipt, observed: Boolean?): Nothing {
    check(receipt != QqWriteReceipt.REJECTED) { "QQ 拒绝了歌单操作，请核对账号与歌单权限" }
    observed?.let { throw QqReadbackConflict(it) }
    error(if (receipt == QqWriteReceipt.ACCEPTED) "QQ 已受理请求，歌单状态暂时无法核对，请稍后刷新"
        else "QQ 未返回明确回执，歌单状态暂时无法核对，请稍后刷新")
}

internal suspend fun <T : Any> readQqMutationResult(
    read: suspend () -> T?,
    waitForSync: (suspend () -> Unit)? = null,
): T? {
    val immediate = read()
    if (immediate != null) return immediate
    if (waitForSync == null) delay(650L) else waitForSync()
    return read()
}

internal fun confirmedQqCreatedPlaylist(
    before: List<PlatformPlaylist>,
    refreshed: List<PlatformPlaylist>,
    name: String,
    receipt: PlatformPlaylist?,
): PlatformPlaylist? {
    val previousIds = before.mapTo(hashSetOf(), PlatformPlaylist::id)
    val previousDirectories = before.mapNotNullTo(hashSetOf(), ::qqDirectoryId)
    val receiptDirectory = receipt?.let(::qqDirectoryId)
    val receiptTid = receipt?.id?.toLongOrNull()?.toString()
    return refreshed.singleOrNull { row ->
        val directory = qqDirectoryId(row)
        row.source == MusicSource.QQ && row.owned && row.writable && !row.favorite && directory != null &&
            row.id !in previousIds && directory !in previousDirectories &&
            when {
                receiptDirectory != null -> directory == receiptDirectory && (receiptTid == null || row.id == receiptTid)
                receiptTid != null -> row.id == receiptTid
                else -> row.name.trim() == name
            }
    }
}
