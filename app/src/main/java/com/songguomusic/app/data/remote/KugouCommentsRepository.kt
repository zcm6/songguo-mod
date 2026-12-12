package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.catalog.KugouCatalogProvider
import java.math.BigInteger
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Authenticator
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

internal fun Song.supportsSongComments(): Boolean =
    source == MusicSource.NETEASE || source == MusicSource.KUGOU || source == MusicSource.QQ ||
        (source == MusicSource.QISHUI && remoteId?.let(::isQishuiCatalogId) == true) ||
        (source == MusicSource.BODIAN && bodianTrackId(this) != null)

internal data class KugouCommentTarget(val id: String, val name: String)

internal data class KugouCommentEntry(
    val comment: NeteaseSongComment,
    val threadId: String,
    val target: KugouCommentTarget?,
)

internal data class KugouCommentsPage(
    val entries: List<KugouCommentEntry>,
    val total: Long,
    val hasMore: Boolean,
    val target: KugouCommentTarget?,
)

internal data class KugouCommentFloor(
    val replies: List<NeteaseCommentReply>,
    val total: Long,
    val hasMore: Boolean,
)

@Singleton
internal class KugouCommentsRepository @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json,
    private val accounts: PlatformAccountRepository,
    private val catalog: KugouCatalogProvider,
) {
    private val writeClient = client.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .build()
    private val publicMid = BigInteger(1, digest(UUID.randomUUID().toString())).toString()

    suspend fun loadPage(song: Song, page: Int): KugouCommentsPage {
        val root = read(
            "/mcomment/v1/cmtlist",
            pageParams(mixId(song), page) + ("ver" to "6") + ("extdata" to "0"),
        )
        return parseKugouCommentsPage(root, page)
    }

    suspend fun loadFloor(song: Song, entry: KugouCommentEntry, page: Int): KugouCommentFloor {
        val target = entry.target ?: error("酷狗未提供这条评论的回复入口")
        val root = read(
            "/mcomment/v1/hot_replylist",
            pageParams(mixId(song), page) + ("childrenid" to target.id) + ("tid" to entry.threadId),
        )
        return parseKugouCommentFloor(root, page)
    }

    suspend fun post(
        song: Song,
        target: KugouCommentTarget,
        content: String,
        owner: KugouCommentEntry?,
        nestedReply: NeteaseCommentReply?,
        expectedUserId: String,
    ) {
        val body: String
        val operation: Map<String, String>
        if (owner == null) {
            body = buildJsonObject {
                put("data", buildJsonObject {
                    put("content", content)
                    put("album_audio_id", mixId(song))
                    put("images", buildJsonArray {})
                })
            }.toString()
            operation = mapOf("r" to "commentsv3/add")
        } else {
            body = ""
            val replyContent = if (nestedReply == null) content else {
                "$content//@${nestedReply.nickname}:${nestedReply.content}"
            }
            operation = mapOf(
                "r" to "commentsv2/reply",
                "content" to replyContent,
                "tid" to owner.threadId,
                "is_t" to if (nestedReply == null) "1" else "0",
                "pid" to (nestedReply?.id ?: 0L).toString(),
            )
        }
        val identity = identity()
        val userId = identity.userId
        val token = identity.token
        check(userId != null && userId == expectedUserId && token != null) {
            "酷狗账号已变化，请重新确认后发送"
        }
        val standard = identity.parameters()
        val edition = identity.edition
        val key = md5("${edition.appId}${edition.androidSalt}${edition.clientVersion}" +
            "${standard.getValue("clienttime")}${identity.mid}$body")
        val params = standard + operation + buildMap {
            put("code", CommentCode)
            put("childrenid", target.id)
            if (target.name.isNotBlank()) put("childrenname", target.name)
            put("kugouid", userId)
            put("clienttoken", token)
            put("ver", "6")
            put("key", key)
        }
        val result = writeClient.readKugouAccountJson(
            request("/index.php", params, body, router = "m.comment.service.kugou.com", oneShot = true),
            json,
            "酷狗评论发送结果未确认，请先查看评论列表",
        )
        checkKugouResult(result, "酷狗未接受这条评论", requireSuccess = true)
    }

    private suspend fun read(path: String, extra: Map<String, String>): JsonObject {
        val identity = identity()
        try {
            return read(path, extra, identity)
        } catch (expired: KugouCommentSessionExpired) {
            if (identity.token == null) throw expired
            return read(path, extra, identity.copy(userId = null, token = null))
        }
    }

    private suspend fun read(path: String, extra: Map<String, String>, identity: Identity): JsonObject {
        val params = identity.parameters() + extra + buildMap {
            identity.userId?.let { put("userid", it) }
            identity.token?.let { put("token", it) }
        }
        val signed = params + ("signature" to kugouAndroidSignature(params, "", identity.edition.androidSalt))
        val result = client.readKugouAccountJson(request(path, signed, ""), json, "酷狗评论加载失败")
        checkKugouResult(result, "酷狗评论加载失败")
        return result
    }

    private suspend fun identity(): Identity {
        val cookie = accounts.cookieOrNull(MusicSource.KUGOU)
        val values = cookie.orEmpty().split(';').mapNotNull {
            val separator = it.indexOf('=')
            if (separator <= 0) null else it.take(separator).trim() to it.drop(separator + 1).trim()
        }.toMap()
        return Identity(
            KugouClientEdition.fromCookie(cookie.orEmpty()),
            values["kg_mid"] ?: publicMid,
            values["kg_dfid"] ?: "-",
            values["userid"]?.takeIf(String::isNotBlank),
            values["token"]?.takeIf(String::isNotBlank),
        )
    }

    private suspend fun mixId(song: Song): String {
        check(song.source == MusicSource.KUGOU)
        return song.platformData["album_audio_id"]?.toLongOrNull()?.takeIf { it > 0L }?.toString()
            ?: catalog.resolveCommentAlbumAudioId(song)
            ?: error("这首酷狗歌曲缺少评论所需的曲目编号")
    }

    private data class Identity(
        val edition: KugouClientEdition,
        val mid: String,
        val dfid: String,
        val userId: String?,
        val token: String?,
    ) {
        fun parameters(): Map<String, String> = mapOf(
            "appid" to edition.appId,
            "clientver" to edition.clientVersion,
            "mid" to mid,
            "dfid" to dfid,
            "uuid" to "-",
            "clienttime" to (System.currentTimeMillis() / 1000L).toString(),
        )
    }
}

private const val CommentCode = "fc4be23b4e972707f36b8a828a93ba8a"
private const val CommentsPageSize = 30
private val KugouLocalTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
private val CommentJson = "application/json; charset=UTF-8".toMediaType()

private class KugouCommentSessionExpired : IllegalStateException("酷狗登录已过期，请重新登录后重试")

private fun pageParams(mixId: String, page: Int): Map<String, String> = mapOf(
    "code" to CommentCode,
    "mixsongid" to mixId,
    "need_show_image" to "1",
    "p" to page.toString(),
    "pagesize" to CommentsPageSize.toString(),
    "show_classify" to "1",
    "show_hotword_list" to "1",
)

private fun request(
    path: String,
    params: Map<String, String>,
    body: String,
    router: String? = null,
    oneShot: Boolean = false,
): Request {
    val url = "https://gateway.kugou.com$path".toHttpUrl().newBuilder().apply {
        params.forEach { (key, value) -> addQueryParameter(key, value) }
    }.build()
    val payload = body.toRequestBody(if (body.isEmpty()) null else CommentJson)
    val requestBody = if (!oneShot) payload else object : RequestBody() {
        override fun contentType(): MediaType? = payload.contentType()
        override fun contentLength(): Long = payload.contentLength()
        override fun isOneShot(): Boolean = true
        override fun writeTo(sink: BufferedSink) = payload.writeTo(sink)
    }
    return Request.Builder().url(url)
        .header("User-Agent", "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi")
        .header("dfid", params.getValue("dfid"))
        .header("mid", params.getValue("mid"))
        .header("clienttime", params.getValue("clienttime"))
        .header("kg-rc", "1")
        .header("kg-thash", "5d816a0")
        .header("kg-rec", "1")
        .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
        .apply { router?.let { header("x-router", it) } }
        .post(requestBody)
        .build()
}

private fun checkKugouResult(root: JsonObject, fallback: String, requireSuccess: Boolean = false) {
    val status = root.commentValue("status")
    val code = root.commentValue("error_code", "errcode", "err_code").toLongOrNull()
    if (code in setOf(20017L, 20018L, 34175L)) throw KugouCommentSessionExpired()
    if (status in setOf("0", "false") || (code != null && code != 0L && code != 200L)) error(fallback)
    if (requireSuccess && status !in setOf("1", "true") && code != 200L &&
        root.commentValue("addid", "id", "cmtid").isBlank()
    ) error("酷狗评论发送结果未确认，请先查看评论列表")
}

internal fun parseKugouCommentsPage(root: JsonObject, page: Int): KugouCommentsPage {
    val data = root["data"] as? JsonObject ?: root
    val rows = data.commentRows("list", "comments", "weightList")
    val total = data.commentCount("count", "combine_count", "total")
    check(total != null || rows.isNotEmpty() || data["list"] is JsonArray) { "酷狗没有返回有效的评论列表" }
    val defaultTarget = data.commentValue("childrenid").takeIf { it.isNotBlank() && it != "0" }
    val name = data.commentValue("childrenname").ifBlank {
        rows.firstOrNull { it.commentValue("special_child_id", "childrenid") == defaultTarget }
            ?.commentValue("special_child_name", "song_show_text").orEmpty()
    }
    val target = defaultTarget?.let { KugouCommentTarget(it, name) } ?: rows.firstOrNull()?.commentTarget()
    val entries = rows.mapNotNull { row ->
        val id = row.commentValue("id", "cmtid", "cid").toLongOrNull()?.takeIf { it > 0L } ?: return@mapNotNull null
        val reply = row.commentReply(id)
        KugouCommentEntry(
            NeteaseSongComment(
                id = id,
                content = reply.content,
                user = reply.user,
                likedCount = reply.likedCount,
                liked = reply.liked,
                time = reply.time,
                location = reply.location,
                replyCount = row.commentValue("reply_count", "reply_num", "replycount").toLongOrNull() ?: 0,
                images = reply.images,
            ),
            threadId = row.commentValue("tid").takeIf { it.isNotBlank() && it != "0" } ?: id.toString(),
            target = row.commentTarget()?.let {
                if (it.id == target?.id && it.name.isBlank()) target else it
            } ?: target,
        )
    }.distinctBy { it.comment.id }
    check(rows.isEmpty() || entries.isNotEmpty()) { "酷狗缺少评论编号，请稍后重试" }
    return KugouCommentsPage(entries, total ?: entries.size.toLong(), moreComments(rows.size, page, total), target)
}

internal fun parseKugouCommentFloor(root: JsonObject, page: Int): KugouCommentFloor {
    val data = root["data"] as? JsonObject ?: root
    val rows = data.commentRows("list", "reply_list", "replies", "comments", "weightList")
    val total = data.commentCount("comments_num", "count", "reply_count", "total", "combine_count")
    check(total != null || rows.isNotEmpty() || data["list"] is JsonArray) { "酷狗没有返回有效的回复列表" }
    val replies = rows.mapNotNull { row ->
        row.commentValue("id", "cmtid", "cid", "reply_id").toLongOrNull()
            ?.takeIf { it > 0L }?.let(row::commentReply)
    }.distinctBy(NeteaseCommentReply::id)
    check(rows.isEmpty() || replies.isNotEmpty()) { "酷狗缺少回复编号，请稍后重试" }
    return KugouCommentFloor(replies, total ?: replies.size.toLong(), moreComments(rows.size, page, total))
}

private fun JsonObject.commentTarget(): KugouCommentTarget? =
    commentValue("special_child_id", "childrenid").takeIf { it.isNotBlank() && it != "0" }?.let {
        KugouCommentTarget(it, commentValue("special_child_name", "song_show_text"))
    }

private fun JsonObject.commentReply(id: Long): NeteaseCommentReply {
    val nickname = commentValue("user_name", "username", "nickname").ifBlank { "酷狗用户" }
    val avatar = commentValue("user_pic").replace("{size}", "100")
    val rawTime = commentValue("addtime", "time")
    val time = rawTime.toLongOrNull()?.let { if (it in 1..9_999_999_999L) it * 1000L else it }
        ?: runCatching {
            LocalDateTime.parse(rawTime, KugouLocalTime).toInstant(ZoneOffset.ofHours(8)).toEpochMilli()
        }.getOrDefault(0L)
    val images = commentRows("images", "image_list", "img_list").mapNotNull { image ->
        image.commentValue("url", "pic", "img_url").commentHttpUrl()?.let { url ->
            NeteaseCommentImage(
                url,
                width = image.commentValue("width").toIntOrNull()?.takeIf { it > 0 },
                height = image.commentValue("height").toIntOrNull()?.takeIf { it > 0 },
            )
        }
    }
    return NeteaseCommentReply(
        nickname = nickname,
        content = commentValue("content"),
        id = id,
        user = NeteaseCommentUser(
            id = commentValue("user_id", "userid", "kugouid").toLongOrNull() ?: id,
            nickname = nickname,
            avatarUrl = avatar.commentHttpUrl().orEmpty(),
        ),
        likedCount = ((this["like"] as? JsonObject)?.commentValue("count")?.takeIf(String::isNotBlank)
            ?: commentValue("like_count")).toLongOrNull() ?: 0L,
        liked = (this["like"] as? JsonObject)?.commentValue("haslike") in setOf("true", "1"),
        time = time,
        location = commentValue("ip_location", "ip_city", "location").takeIf(String::isNotBlank),
        images = images,
    )
}

private fun JsonObject.commentValue(vararg keys: String): String = keys.firstNotNullOfOrNull {
    (this[it] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
}.orEmpty()

private fun JsonObject.commentRows(vararg keys: String): List<JsonObject> = keys.firstNotNullOfOrNull {
    (this[it] as? JsonArray)?.takeIf { rows -> rows.isNotEmpty() }
}?.filterIsInstance<JsonObject>().orEmpty()

private fun JsonObject.commentCount(vararg keys: String): Long? {
    val counts = keys.mapNotNull { commentValue(it).toLongOrNull()?.takeIf { value -> value >= 0L } }
    return counts.firstOrNull { it > 0L } ?: counts.firstOrNull()
}

internal fun String.commentHttpUrl(): String? {
    val url = (if (startsWith("//")) "https:$this" else this).toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return if (url.isHttps) url.toString() else url.newBuilder().scheme("https").build().toString()
}

private fun moreComments(received: Int, page: Int, total: Long?): Boolean =
    received > 0 && if (total != null && total > 0) page * CommentsPageSize.toLong() < total
    else received >= CommentsPageSize

private fun digest(value: String): ByteArray = MessageDigest.getInstance("MD5").digest(value.toByteArray())

private fun md5(value: String): String = digest(value).joinToString("") { "%02x".format(it) }
