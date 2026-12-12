package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Authenticator
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink

internal data class QishuiCommentFeed(
    val songKey: String,
    val comments: List<NeteaseSongComment>,
    val total: Long?,
    val cursor: String,
    val hasMore: Boolean,
    val cursors: Set<String> = setOf(""),
)

@Singleton
internal class QishuiCommentsRepository @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json,
    private val accounts: PlatformAccountRepository,
) {
    private val writeClient = client.newBuilder()
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .build()

    suspend fun load(song: Song, previous: QishuiCommentFeed? = null): QishuiCommentFeed = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val key = song.platformRowKey()
        val trackId = requireTrackId(song)
        if (previous != null && (previous.songKey != key || !previous.hasMore)) {
            throw CatalogLoadException("汽水音乐评论分页信息已失效，请重新打开")
        }
        val cursor = previous?.cursor.orEmpty()
        val session = try {
            accounts.qishuiAuthenticatedSession(requireIdentity = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val url = qishuiAccountUrl(
            "/luna/pc/comments",
            linkedMapOf(
                "aid" to "386088",
                "app_name" to "luna_pc",
                "version_name" to "3.7.0",
                "version_code" to "30070000",
                "group_id" to trackId,
                "group_type" to "0",
                "cursor" to cursor,
                "count" to PAGE_SIZE.toString(),
                "image_strategy" to "2",
            ),
        )
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", QISHUI_COMMENT_UA)
            .apply {
                session?.cookie?.takeIf(String::isNotBlank)?.let { header("Cookie", it) }
            }
            .build()
        val root = executeJson(request, allowRetryClient = true)
        parseQishuiCommentsPage(root, previous, key)
    }

    suspend fun toggleLike(
        song: Song,
        commentId: String,
        desiredLiked: Boolean,
        expectedOwner: String?,
        expectedGeneration: String?,
    ) = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val trackId = requireTrackId(song)
        val cleanCommentId = commentId.trim().takeIf(::isQishuiCommentId)
            ?: throw CatalogLoadException("这条评论缺少有效的汽水评论编号")
        val session = accounts.qishuiAuthenticatedSession(
            expectedOwner = expectedOwner,
            expectedCredentialGeneration = expectedGeneration,
            requireIdentity = true,
        ) ?: throw CatalogLoadException("请先登录汽水音乐再点赞评论")
        val body = buildJsonObject {
            put("comment_id", cleanCommentId)
            put("reply_id", "")
            put("group_id", trackId)
            put("type", if (desiredLiked) 1 else 3)
            put("scene_name", "comment_detail")
        }.toString()
        val request = buildPostRequest("/luna/pc/comments/action", body, session.cookie)
        val root = executeJson(request, allowRetryClient = false)
        try {
            requireQishuiPcWriteSuccess(root, "汽水音乐未确认点赞结果，请稍后重试")
        } catch (error: IllegalStateException) {
            throw CatalogLoadException(error.message ?: "汽水音乐未确认点赞结果，请稍后重试", error)
        }
    }

    suspend fun postComment(
        song: Song,
        rawText: String,
        expectedOwner: String?,
        expectedGeneration: String?,
    ): NeteaseSongComment = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val trackId = requireTrackId(song)
        val text = normalizeQishuiCommentText(rawText)
        val session = accounts.qishuiAuthenticatedSession(
            expectedOwner = expectedOwner,
            expectedCredentialGeneration = expectedGeneration,
            requireIdentity = true,
        ) ?: throw CatalogLoadException("请先登录汽水音乐再发表评论")
        val authorBase = session.nickname.trim().ifBlank { "汽水音乐用户" }
        val author = formatQishuiMemberAuthor(
            name = authorBase,
            vipTier = when {
                !session.vipKnown -> null
                session.vipType >= 2 -> "SVIP"
                session.vipType == 1 -> "VIP"
                else -> null
            },
        )
        val body = buildJsonObject {
            put("group_id", trackId)
            put("group_type", 0)
            put("comment_type", 0)
            put("text", text)
            put("hashtags", buildJsonArray { })
            put("reply_id", "")
            put("reply_to_reply_id", "")
            put("reply_to_user_id", "")
            put("text_extra", buildJsonArray { })
        }.toString()
        val request = buildPostRequest("/luna/pc/comments/create", body, session.cookie)
        val root = executeJson(request, allowRetryClient = false)
        parseQishuiCreatedComment(
            root = root,
            text = text,
            author = author,
            avatarUrl = session.avatarUrl,
            nowMs = System.currentTimeMillis(),
        )
    }

    private fun requireTrackId(song: Song): String {
        if (song.source != MusicSource.QISHUI) throw CatalogLoadException("这首歌曲不属于汽水音乐")
        return song.remoteId?.takeIf(::isQishuiCatalogId)
            ?: throw CatalogLoadException("这首汽水音乐歌曲缺少评论所需的曲目编号")
    }

    private fun buildPostRequest(path: String, jsonBody: String, cookie: String): Request {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val stub = MessageDigest.getInstance("MD5").digest(bytes)
            .joinToString("") { "%02X".format(it.toInt() and 255) }
        val url = qishuiAccountUrl(
            path,
            linkedMapOf(
                "aid" to "386088",
                "app_name" to "luna_pc",
                "version_name" to "3.7.0",
                "version_code" to "30070000",
            ),
        )
        val oneShot = oneShotJsonBody(bytes.toRequestBody(JSON_MEDIA_TYPE))
        return Request.Builder()
            .url(url)
            .post(oneShot)
            .header("Cookie", cookie)
            .header("Accept", "application/json")
            .header("User-Agent", QISHUI_COMMENT_UA)
            .header("X-Luna-Background-Type", "foreground")
            .header("X-Luna-Is-Background-Req", "0")
            .header("X-Luna-Is-Local-User", "0")
            .header("X-SS-STUB", stub)
            .build()
    }

    private suspend fun executeJson(request: Request, allowRetryClient: Boolean): JsonObject {
        val callClient = if (allowRetryClient) client else writeClient
        return try {
            callClient.newCall(request).readCancellable { response ->
                val code = response.code
                if (!response.isSuccessful) {
                    val message = when (code) {
                        401 -> "汽水音乐登录已失效，请重新登录（HTTP 401）"
                        403 -> "汽水音乐未授权本次评论操作（HTTP 403）"
                        429 -> "汽水音乐请求过于频繁，请稍后重试（HTTP 429）"
                        else -> "汽水音乐评论请求失败（HTTP $code）"
                    }
                    throw CatalogLoadException(message)
                }
                val text = response.body.string()
                if (text.isBlank()) throw CatalogLoadException("汽水音乐未返回评论内容，请稍后重试")
                runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
                    ?: throw CatalogLoadException("汽水音乐返回的评论数据格式无效")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (known: CatalogLoadException) {
            throw known
        } catch (_: Exception) {
            throw CatalogLoadException("汽水音乐连接失败，请稍后重试")
        }
    }

    private fun oneShotJsonBody(delegate: RequestBody): RequestBody = object : RequestBody() {
        override fun contentType(): MediaType? = delegate.contentType()
        override fun contentLength(): Long = delegate.contentLength()
        override fun isOneShot(): Boolean = true
        override fun writeTo(sink: BufferedSink) = delegate.writeTo(sink)
    }

    private companion object {
        const val PAGE_SIZE = 20
        const val QISHUI_COMMENT_UA = "LunaPC/3.7.0(452316191)"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private val QishuiCommentIdPattern = Regex("\\d{1,32}")
private val QishuiCommentControlChars = Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f]")

internal fun isQishuiCommentId(value: String): Boolean =
    QishuiCommentIdPattern.matches(value) && value.any { it != '0' }

internal fun normalizeQishuiCommentText(raw: String): String {
    val normalized = raw.trim().replace(Regex("\r\n?"), "\n").replace(Regex("\n+"), "\n")
    if (normalized.isEmpty()) throw CatalogLoadException("评论内容不能为空")
    if (QishuiCommentControlChars.containsMatchIn(normalized)) {
        throw CatalogLoadException("评论包含不支持的控制字符")
    }
    if (normalized.codePointCount(0, normalized.length) > 280) {
        throw CatalogLoadException("汽水音乐评论最多 280 个字符")
    }
    return normalized
}

internal fun parseQishuiCommentsPage(
    root: JsonObject,
    previous: QishuiCommentFeed?,
    songKey: String,
): QishuiCommentFeed {
    try {
        qishuiBusinessSuccess(root)
    } catch (rejected: QishuiBusinessRejection) {
        throw CatalogLoadException(rejected.message ?: "汽水音乐未接受评论读取请求", rejected)
    } catch (invalid: IllegalStateException) {
        throw CatalogLoadException("汽水音乐返回的评论状态无效，请重试", invalid)
    }
    val data = (root["data"] as? JsonObject) ?: root
    val rawRows = when (val value = data["comments"]) {
        is JsonArray -> value
        null, JsonNull -> JsonArray(emptyList())
        else -> throw CatalogLoadException("汽水音乐返回的评论列表格式无效")
    }
    val delivered = previous?.comments.orEmpty()
    val seenIds = delivered.mapNotNullTo(HashSet()) { it.opaqueId ?: it.id.toString() }
    val additions = buildList {
        for (item in rawRows) {
            val obj = item as? JsonObject ?: continue
            val parsed = obj.toQishuiSongComment() ?: continue
            val idKey = parsed.opaqueId ?: parsed.id.toString()
            if (seenIds.add(idKey)) add(parsed)
        }
    }
    if (rawRows.isNotEmpty() && additions.isEmpty() && delivered.isEmpty()) {
        throw CatalogLoadException("汽水音乐未返回可识别的评论条目，请稍后重试")
    }
    val hasMoreFlag = when (val raw = data["has_more"]) {
        null, JsonNull -> false
        is JsonPrimitive -> raw.contentOrNull == "true" || raw.contentOrNull == "1"
        else -> false
    }
    val nextCursor = (data["cursor"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val previousCursors = previous?.cursors ?: setOf("")
    val canContinue = hasMoreFlag && nextCursor.isNotBlank() && nextCursor !in previousCursors &&
        nextCursor.length <= 8192 && nextCursor.none(Char::isISOControl)
    val merged = delivered + additions
    val reportedTotal = (data["count"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { it >= 0L }
    val total = maxOf(reportedTotal ?: previous?.total ?: 0L, merged.size.toLong())
    return QishuiCommentFeed(
        songKey = songKey,
        comments = merged,
        total = total,
        cursor = if (canContinue) nextCursor else "",
        hasMore = canContinue,
        cursors = if (canContinue) previousCursors + nextCursor else previousCursors,
    )
}

internal fun parseQishuiCreatedComment(
    root: JsonObject,
    text: String,
    author: String,
    avatarUrl: String,
    nowMs: Long,
): NeteaseSongComment {
    try {
        requireQishuiPcWriteSuccess(root, "汽水音乐未确认评论发送结果，请刷新确认")
    } catch (error: IllegalStateException) {
        throw CatalogLoadException(error.message ?: "汽水音乐未确认评论发送结果，请刷新确认", error)
    }
    val data = (root["data"] as? JsonObject) ?: root
    val rawId = (data["created_comment"] as? JsonPrimitive)?.contentOrNull?.trim()
        ?: (root["created_comment"] as? JsonPrimitive)?.contentOrNull?.trim()
    val commentId = rawId?.takeIf(::isQishuiCommentId)
        ?: throw CatalogLoadException("汽水音乐未返回新评论编号，请刷新评论列表确认")
    return NeteaseSongComment(
        id = commentId.toLongOrNull() ?: searchStableId("QISHUI_CMT:$commentId"),
        opaqueId = commentId,
        content = text,
        user = NeteaseCommentUser(
            id = 0L,
            nickname = author.ifBlank { "汽水音乐用户" },
            avatarUrl = avatarUrl,
        ),
        likedCount = 0L,
        liked = false,
        time = nowMs,
    )
}

private fun JsonObject.toQishuiSongComment(): NeteaseSongComment? {
    val id = (this["id"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(::isQishuiCommentId) ?: return null
    val content = (this["content"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
    val user = this["user"] as? JsonObject
    val artistBrief = (this["user_artist_info"] as? JsonObject)?.get("artist_brief") as? JsonObject
    val artistName = (artistBrief?.get("name") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    val baseName = artistName
        ?: (user?.get("nickname") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
        ?: "汽水音乐用户"
    val author = formatQishuiMemberAuthor(baseName, qishuiCommentVipTier(user))
    val avatar = if (artistName != null) {
        qishuiArtwork(artistBrief["url_avatar"]) ?: qishuiArtwork(artistBrief["thumb_avatar_url"])
    } else {
        qishuiArtwork(user?.get("url_avatar")) ?: qishuiArtwork(user?.get("thumb_avatar_url"))
    }.orEmpty()
    val likes = (this["count_digged"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    val timeSec = (this["time_created"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        ?.takeIf { it in 1..Long.MAX_VALUE / 1000L } ?: 0L
    val liked = (this["user_digged"] as? JsonPrimitive)?.contentOrNull?.let { it == "true" || it == "1" } == true
    return NeteaseSongComment(
        id = id.toLongOrNull() ?: searchStableId("QISHUI_CMT:$id"),
        opaqueId = id,
        content = content,
        user = NeteaseCommentUser(
            id = 0L,
            nickname = author,
            avatarUrl = avatar,
        ),
        likedCount = likes,
        liked = liked,
        time = timeSec * 1000L,
    )
}

private fun qishuiCommentVipTier(user: JsonObject?): String? {
    if (user == null) return null
    val isVipRaw = user["is_vip"] as? JsonPrimitive
    if (isVipRaw != null && isVipRaw.contentOrNull !in setOf("true", "1")) return null
    return when ((user["vip_stage"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()) {
        "svip" -> "SVIP"
        "vip", "free_vip" -> "VIP"
        else -> null
    }
}

private fun formatQishuiMemberAuthor(name: String, vipTier: String?): String =
    if (vipTier.isNullOrBlank()) name else "$vipTier · $name"
