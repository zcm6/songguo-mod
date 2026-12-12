package com.songguomusic.app.data.remote

import java.net.URLDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** The three orderings exposed by NetEase's current resource-comment endpoint. */
enum class NeteaseCommentSort(val apiValue: Int, val displayName: String) {
    // NetEase's current Android resource-comment API uses 99 for the personalized
    // recommendation feed. Sending 1 is not a stable alias: some songs reject it with
    // parameter error 16001, while others silently return sortType=2 (the hot feed).
    RECOMMENDED(apiValue = 99, displayName = "推荐"),
    HOT(apiValue = 2, displayName = "最热"),
    LATEST(apiValue = 3, displayName = "最新"),
}

data class NeteaseCommentUser(
    val id: Long,
    val nickname: String,
    val avatarUrl: String,
    val vipLabel: String? = null,
)

data class NeteaseCommentReply(
    val nickname: String,
    val content: String,
    val id: Long = 0L,
    val user: NeteaseCommentUser = NeteaseCommentUser(
        id = 0L,
        nickname = nickname,
        avatarUrl = "",
    ),
    val likedCount: Long = 0L,
    val liked: Boolean = false,
    val time: Long = 0L,
    val location: String? = null,
    val voice: NeteaseVoiceComment? = null,
    val images: List<NeteaseCommentImage> = emptyList(),
)

/** A picture attached to a NetEase comment. Only validated HTTP(S) URLs enter this model. */
data class NeteaseCommentImage(
    val url: String,
    val width: Int? = null,
    val height: Int? = null,
)

/**
 * Voice comments are kept even when NetEase only returns an internal NOS key. A nullable URL keeps
 * the UI honest: it can show that the comment is a voice message without pretending that the key
 * is a public audio URL.
 */
data class NeteaseVoiceComment(
    val url: String?,
    val durationMs: Long,
    /** Internal identifier consumed by NetEase's verified `communication/voice/url/get` API. */
    val nosKey: String? = null,
    val whaleId: Long? = null,
    val rawExtension: String? = null,
)

data class NeteaseSongComment(
    val id: Long,
    val content: String,
    val user: NeteaseCommentUser,
    val likedCount: Long,
    val liked: Boolean,
    val time: Long,
    val location: String? = null,
    val replyCount: Long = 0,
    val replies: List<NeteaseCommentReply> = emptyList(),
    val voice: NeteaseVoiceComment? = null,
    val images: List<NeteaseCommentImage> = emptyList(),
    /** Read-only providers can supply an opaque key instead of a numeric action target. */
    val opaqueId: String? = null,
)

data class NeteaseCommentPage(
    val comments: List<NeteaseSongComment>,
    val totalCount: Long,
    val hasMore: Boolean,
    val cursor: String?,
    /** Sorting mode that the server actually applied. Used to reject silent HOT fallbacks. */
    val serverSortType: Int? = null,
)

/** One cursor-based page from NetEase's floor-comment endpoint. */
data class NeteaseCommentReplyPage(
    val parentCommentId: Long,
    val ownerComment: NeteaseSongComment?,
    val replies: List<NeteaseCommentReply>,
    val totalCount: Long,
    val hasMore: Boolean,
    /** Independent v2 pagination tokens; both must be returned unchanged on the next request. */
    val nextCursor: String?,
    val nextTime: Long?,
)

/**
 * The legacy WEAPI uses different endpoints for a root comment and a reply even though both
 * mutations share the same resource thread. Keeping that distinction in one tested builder avoids
 * accidentally posting a reply as a new top-level comment.
 */
internal data class NeteaseCommentSubmission(
    val path: String,
    val payload: JsonObject,
)

/**
 * Request used by the current Android floor-comment screen. The older non-v2 endpoint can still
 * return the reply text, but strips picture metadata (`contentPicUrl`/`pics`) from replies. Keeping
 * the complete scene payload here prevents a future transport change from silently regressing
 * image-only floor comments back into blank rows.
 */
internal data class NeteaseCommentFloorRequest(
    val path: String,
    val payload: JsonObject,
)

internal fun neteaseSongCommentFloorRequest(
    songId: Long,
    parentCommentId: Long,
    pageSize: Int,
    cursor: String?,
    time: Long?,
): NeteaseCommentFloorRequest {
    require(songId > 0L) { "无效的网易云歌曲 ID" }
    require(parentCommentId > 0L) { "无效的网易云评论 ID" }
    require(pageSize > 0) { "无效的网易云评论分页大小" }
    return NeteaseCommentFloorRequest(
        path = "/api/v2/resource/comment/floor/get",
        payload = buildJsonObject {
            // NetEase's Android v2 API has two independent pagination tokens. In particular,
            // first page is cursor="" + time=-1, not two copies of one numeric value.
            put("cursor", JsonPrimitive(cursor.orEmpty()))
            put("time", JsonPrimitive(time ?: -1L))
            put("threadId", JsonPrimitive("R_SO_4_$songId"))
            put("limit", JsonPrimitive(pageSize))
            put("parentCommentId", JsonPrimitive(parentCommentId))
            put("commentId", JsonPrimitive(0L))
            put("order", JsonPrimitive(0))
            put("source", JsonPrimitive(""))
            put("topCommentIds", JsonPrimitive(""))
            put("scene", JsonPrimitive("SONG_COMMENT"))
        },
    )
}

internal fun neteaseSongCommentSubmission(
    songId: Long,
    content: String,
    replyToCommentId: Long? = null,
): NeteaseCommentSubmission {
    require(songId > 0L) { "无效的网易云歌曲 ID" }
    replyToCommentId?.let { require(it > 0L) { "无效的网易云评论 ID" } }
    return NeteaseCommentSubmission(
        path = if (replyToCommentId == null) {
            "/api/resource/comments/add"
        } else {
            "/api/resource/comments/reply"
        },
        payload = buildJsonObject {
            put("threadId", JsonPrimitive("R_SO_4_$songId"))
            put("content", JsonPrimitive(content))
            replyToCommentId?.let { put("commentId", JsonPrimitive(it)) }
        },
    )
}

internal fun neteaseCommentCursor(
    sort: NeteaseCommentSort,
    pageNumber: Int,
    pageSize: Int,
    responseCursor: String?,
): String = when (sort) {
    // Every feed inherits the cursor returned by its own previous page. The textual HOT fallback
    // is retained only for older responses that omit a cursor entirely.
    NeteaseCommentSort.RECOMMENDED -> responseCursor?.takeIf(String::isNotBlank)
        ?: if (pageNumber <= 1) "0" else ((pageNumber - 1) * pageSize).toString()
    NeteaseCommentSort.HOT -> responseCursor?.takeIf(String::isNotBlank)
        ?: "normalHot#${(pageNumber - 1).coerceAtLeast(0) * pageSize}"
    NeteaseCommentSort.LATEST -> responseCursor?.takeIf(String::isNotBlank) ?: "0"
}

internal fun parseNeteaseCommentPage(
    raw: String,
    json: Json,
): NeteaseCommentPage {
    val root = json.parseToJsonElement(raw).asObject()
    val code = root.long("code") ?: 0L
    if (code != 200L) {
        val message = root.string("message") ?: root.string("msg")
        error(message?.takeIf(String::isNotBlank) ?: "网易云评论加载失败（$code）")
    }
    val data = root.obj("data") ?: root
    val comments = data.array("comments")
        ?.mapNotNull(::parseNeteaseComment)
        .orEmpty()
        .distinctBy(NeteaseSongComment::id)
    return NeteaseCommentPage(
        comments = comments,
        totalCount = data.long("totalCount") ?: root.long("total") ?: comments.size.toLong(),
        hasMore = data.boolean("hasMore") ?: root.boolean("more") ?: false,
        cursor = data.primitiveContent("cursor")?.takeIf(String::isNotBlank),
        serverSortType = data.long("sortType")?.toInt(),
    )
}

/**
 * Older cached/compatible responses may report either 1 or 99 for recommendation.
 * Never let a transport/client mismatch silently render a HOT response under the “推荐” tab.
 */
internal fun NeteaseCommentPage.requireServerSort(expected: NeteaseCommentSort): NeteaseCommentPage {
    val actual = serverSortType ?: return this
    val matches = if (expected == NeteaseCommentSort.RECOMMENDED) {
        actual == 1 || actual == 99
    } else {
        actual == expected.apiValue
    }
    check(matches) {
        "网易云评论排序异常：请求${expected.displayName}，服务端返回排序 $actual"
    }
    return this
}

internal fun parseNeteaseCommentReplyPage(
    raw: String,
    parentCommentId: Long,
    json: Json,
): NeteaseCommentReplyPage {
    val root = json.parseToJsonElement(raw).asObject()
    val code = root.long("code") ?: 0L
    if (code != 200L) {
        val message = root.string("message") ?: root.string("msg")
        error(message?.takeIf(String::isNotBlank) ?: "网易云评论回复加载失败（$code）")
    }
    val data = root.obj("data") ?: root
    val replies = data.array("comments")
        ?.mapNotNull { element -> parseNeteaseComment(element)?.toReply() }
        .orEmpty()
        .distinctBy(NeteaseCommentReply::id)
    val owner = data["ownerComment"]?.let(::parseNeteaseComment)
    return NeteaseCommentReplyPage(
        parentCommentId = parentCommentId,
        ownerComment = owner,
        replies = replies,
        totalCount = data.long("totalCount")
            ?: data.long("total")
            ?: replies.size.toLong(),
        hasMore = data.boolean("hasMore") ?: false,
        nextCursor = data.primitiveContent("cursor")?.takeIf(String::isNotBlank),
        nextTime = data.long("time")
            ?: replies.lastOrNull()?.time?.takeIf { it > 0L },
    )
}

private fun parseNeteaseComment(element: JsonElement): NeteaseSongComment? {
    val item = element.asObject()
    val id = item.long("commentId") ?: item.long("id") ?: return null
    val userObject = item.obj("user") ?: JsonObject(emptyMap())
    val nickname = userObject.string("nickname").orEmpty().ifBlank { "网易云用户" }
    val content = item.commentDisplayText()
    val replies = item.array("beReplied")
        ?.mapNotNull(::parseEmbeddedReply)
        .orEmpty()
    val floorReplyCount = item.obj("showFloorComment")?.long("replyCount") ?: 0L
    return NeteaseSongComment(
        id = id,
        content = content,
        user = NeteaseCommentUser(
            id = userObject.long("userId") ?: 0L,
            nickname = nickname,
            avatarUrl = userObject.string("avatarUrl").orEmpty().toHttps(),
            vipLabel = parseVipLabel(userObject),
        ),
        likedCount = item.long("likedCount") ?: 0L,
        liked = item.boolean("liked") ?: false,
        time = item.long("time") ?: 0L,
        location = item.obj("ipLocation")?.string("location")
            ?.removePrefix("IP属地：")
            ?.takeIf(String::isNotBlank),
        replyCount = maxOf(floorReplyCount, item.long("replyCount") ?: 0L, replies.size.toLong()),
        replies = replies,
        voice = parseVoiceComment(item),
        images = parseCommentImages(item),
    )
}

private fun parseEmbeddedReply(element: JsonElement): NeteaseCommentReply? {
    val item = element.asObject()
    val content = item.commentDisplayText()
    val voice = parseVoiceComment(item)
    val images = parseCommentImages(item)
    // Image-only and voice-only replies are valid comments. Do not discard them merely because
    // NetEase intentionally leaves the plain-text content empty.
    if (content.isBlank() && voice == null && images.isEmpty()) return null
    val userObject = item.obj("user") ?: JsonObject(emptyMap())
    val nickname = userObject.string("nickname").orEmpty()
    return NeteaseCommentReply(
        id = item.long("commentId") ?: item.long("id") ?: 0L,
        nickname = nickname,
        content = content,
        user = NeteaseCommentUser(
            id = userObject.long("userId") ?: 0L,
            nickname = nickname,
            avatarUrl = userObject.string("avatarUrl").orEmpty().toHttps(),
            vipLabel = parseVipLabel(userObject),
        ),
        likedCount = item.long("likedCount") ?: 0L,
        liked = item.boolean("liked") ?: false,
        time = item.long("time") ?: 0L,
        location = item.obj("ipLocation")?.string("location")
            ?.removePrefix("IP属地：")
            ?.takeIf(String::isNotBlank),
        voice = voice,
        images = images,
    )
}

private fun NeteaseSongComment.toReply(): NeteaseCommentReply = NeteaseCommentReply(
    id = id,
    nickname = user.nickname,
    content = content,
    user = user,
    likedCount = likedCount,
    liked = liked,
    time = time,
    location = location,
    voice = voice,
    images = images,
)

private fun parseVipLabel(user: JsonObject): String? {
    val redVipLevel = user.obj("vipRights")?.long("redVipLevel") ?: 0L
    val vipType = user.long("vipType") ?: 0L
    return when {
        redVipLevel > 0L -> "VIP·${redVipLevel}"
        vipType > 0L -> "VIP"
        else -> null
    }
}

/**
 * NetEase has shipped ordinary comment pictures under a few response shapes:
 *
 *  * `contentPicUrl` (+ optional `contentPicNosKey`) on the comment itself;
 *  * `pics[].originUrl/width/height` for multi-picture and compatibility responses;
 *  * `contentPicDatas` in some resource-comment responses;
 *  * `clipedPicUrl` as the official client's final legacy fallback.
 *
 * `contentResource` is reserved for voice/long-comment resources and `contentStickerExt` describes
 * expression stickers. Neither is a normal attached picture, so deliberately do not scan them.
 */
private fun parseCommentImages(item: JsonObject): List<NeteaseCommentImage> {
    val images = mutableListOf<NeteaseCommentImage>()
    val rootWidth = item.positiveImageDimension(
        "contentPicWidth", "picWidth", "imageWidth", "width",
    )
    val rootHeight = item.positiveImageDimension(
        "contentPicHeight", "picHeight", "imageHeight", "height",
    )

    item["contentPicUrl"]?.collectCommentImages(
        output = images,
        allowGenericUrl = true,
        inheritedWidth = rootWidth,
        inheritedHeight = rootHeight,
    )
    item["pics"]?.collectCommentImages(output = images, allowGenericUrl = true)
    item["contentPics"]?.collectCommentImages(output = images, allowGenericUrl = true)
    item["contentPicUrls"]?.collectCommentImages(output = images, allowGenericUrl = true)
    item["contentPicDatas"]?.collectCommentImages(output = images, allowGenericUrl = true)
    item.obj("tag")?.get("contentPicDatas")
        ?.collectCommentImages(output = images, allowGenericUrl = true)

    // The clipped URL is intentionally last: when the original is present it must win, otherwise
    // the same picture could be rendered twice at two different resolutions.
    if (images.isEmpty()) {
        item["clipedPicUrl"]?.collectCommentImages(
            output = images,
            allowGenericUrl = true,
            inheritedWidth = rootWidth,
            inheritedHeight = rootHeight,
        )
    }

    // The same picture is often repeated in `contentPicUrl`, `pics`, and `contentPicDatas`.
    // Preserve response order while collapsing those aliases.
    return images.distinctBy(NeteaseCommentImage::url)
}

private fun JsonElement.collectCommentImages(
    output: MutableList<NeteaseCommentImage>,
    allowGenericUrl: Boolean,
    inheritedWidth: Int? = null,
    inheritedHeight: Int? = null,
    depth: Int = 0,
) {
    if (depth > 6) return
    val embedded = asEmbeddedJson()
    if (embedded !== this && embedded != null) {
        embedded.collectCommentImages(
            output = output,
            allowGenericUrl = allowGenericUrl,
            inheritedWidth = inheritedWidth,
            inheritedHeight = inheritedHeight,
            depth = depth + 1,
        )
        return
    }
    when (this) {
        is JsonPrimitive -> {
            if (!allowGenericUrl) return
            contentOrNull?.normalizeCommentImageUrl()?.let { url ->
                output += NeteaseCommentImage(url, inheritedWidth, inheritedHeight)
            }
        }
        is JsonArray -> forEach { child ->
            child.collectCommentImages(
                output = output,
                allowGenericUrl = allowGenericUrl,
                inheritedWidth = inheritedWidth,
                inheritedHeight = inheritedHeight,
                depth = depth + 1,
            )
        }
        is JsonObject -> {
            val width = positiveImageDimension(
                "width", "w", "picWidth", "imageWidth", "originWidth", "originalWidth",
            ) ?: inheritedWidth
            val height = positiveImageDimension(
                "height", "h", "picHeight", "imageHeight", "originHeight", "originalHeight",
            ) ?: inheritedHeight
            val directKeys = listOf(
                "contentPicUrl", "clipedPicUrl", "picUrl", "imageUrl", "imgUrl", "originUrl", "originalUrl",
                "downloadUrl", "coverUrl", "thumbnailUrl", "thumbUrl",
            ) + if (allowGenericUrl) listOf("url") else emptyList()
            directKeys.forEach { key ->
                (get(key) as? JsonPrimitive)?.contentOrNull?.normalizeCommentImageUrl()?.let { url ->
                    output += NeteaseCommentImage(url, width, height)
                }
            }
            entries.forEach { (key, value) ->
                if (key in directKeys || key in COMMENT_IMAGE_METADATA_KEYS) return@forEach
                val normalizedKey = key.lowercase()
                val imageScoped = allowGenericUrl || COMMENT_IMAGE_KEY_HINTS.any(normalizedKey::contains)
                if (value is JsonArray || value is JsonObject || value.asEmbeddedJson() !== value) {
                    value.collectCommentImages(
                        output = output,
                        allowGenericUrl = imageScoped,
                        inheritedWidth = width,
                        inheritedHeight = height,
                        depth = depth + 1,
                    )
                }
            }
        }
        else -> Unit
    }
}

private fun JsonObject.positiveImageDimension(vararg keys: String): Int? =
    keys.firstNotNullOfOrNull { key ->
        long(key)?.takeIf { it in 1..MAX_COMMENT_IMAGE_DIMENSION }?.toInt()
    }

private fun String.normalizeCommentImageUrl(): String? {
    val decoded = decodeHtmlEntities().trim()
    val https = when {
        decoded.startsWith("https://", ignoreCase = true) ->
            "https://${decoded.substringAfter("://")}" 
        decoded.startsWith("http://", ignoreCase = true) ->
            "https://${decoded.substringAfter("://")}" 
        decoded.startsWith("//") -> "https:$decoded"
        else -> return null
    }
    if (https.any { it.isISOControl() || it == ' ' }) return null
    val authority = https.removePrefix("https://").substringBefore('/').substringBefore('?')
    if (authority.isBlank() || authority.contains('@')) return null
    return https
}

private const val MAX_COMMENT_IMAGE_DIMENSION = 100_000L
private val COMMENT_IMAGE_KEY_HINTS = listOf("image", "img", "pic", "photo", "cover")
private val COMMENT_IMAGE_METADATA_KEYS = setOf(
    "width", "w", "picWidth", "imageWidth", "originWidth", "originalWidth",
    "height", "h", "picHeight", "imageHeight", "originHeight", "originalHeight",
    "contentPicNosKey", "nosKey", "resourceType", "type", "kind", "contentType",
)

private fun parseVoiceComment(item: JsonObject): NeteaseVoiceComment? {
    val duration = sequenceOf(
        item.long("voiceDurationMillSecond"),
        item.long("voiceDurationMs"),
        item.long("voiceDuration"),
        item.obj("voiceInfo")?.long("duration"),
        item.obj("voiceInfo")?.long("durationMs"),
    ).filterNotNull().firstOrNull()?.let { value ->
        // Some older payloads use seconds while current payloads use milliseconds.
        if (value in 1..600) value * 1_000L else value
    } ?: 0L

    // Depending on the comment endpoint/version, voiceExt and contentResource can be returned as
    // an embedded JSON string, an object, or an array. Preserve all three forms instead of
    // assuming a string and silently dropping playable metadata.
    val rawVoiceExtElement = item["voiceExt"].nonNull()
    val parsedVoiceExt = rawVoiceExtElement.asEmbeddedJson()
    val parsedContentResource = item["contentResource"].nonNull().asEmbeddedJson()
    val directUrl = sequenceOf(
        item.string("voiceUrl"),
        item.string("audioUrl"),
        item.obj("voiceInfo")?.string("url"),
        item.obj("voiceInfo")?.string("voiceUrl"),
        item.obj("voiceInfo")?.string("playUrl"),
        parsedVoiceExt?.findAudioUrl(),
        parsedContentResource?.findAudioUrl(),
    ).filterNotNull().firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
        ?.toHttps()
    val hasVoiceMarker = directUrl != null ||
        !item.string("voiceNosKey").isNullOrBlank() ||
        !item.primitiveContent("voiceWhaleId").isNullOrBlank() ||
        parsedVoiceExt != null || duration > 0L
    return if (hasVoiceMarker) {
        NeteaseVoiceComment(
            url = directUrl,
            durationMs = duration,
            nosKey = item.string("voiceNosKey")?.takeIf(String::isNotBlank),
            whaleId = item.long("voiceWhaleId"),
            rawExtension = rawVoiceExtElement?.rawJsonContent(),
        )
    } else {
        null
    }
}

/** Applies URLs resolved from `voiceNosKey` without rebuilding unrelated comment state. */
internal fun NeteaseCommentPage.withResolvedVoiceUrls(
    resolvedUrls: Map<String, String>,
): NeteaseCommentPage {
    if (resolvedUrls.isEmpty()) return this
    return copy(
        comments = comments.map { comment ->
            val voice = comment.voice ?: return@map comment
            if (!voice.url.isNullOrBlank()) return@map comment
            val nosKey = voice.nosKey ?: return@map comment
            val resolved = resolvedUrls[nosKey]?.takeIf(::isHttpUrl) ?: return@map comment
            comment.copy(voice = voice.copy(url = resolved.toHttps()))
        },
    )
}

/** Parses `/api/communication/voice/url/get`; NetEase currently returns the URL in top-level data. */
internal fun parseNeteaseVoiceUrlResponse(raw: String, json: Json): String? {
    val root = runCatching { json.parseToJsonElement(raw).asObject() }.getOrNull() ?: return null
    if ((root.long("code") ?: 0L) != 200L) return null
    val data = root["data"].nonNull() ?: return null
    val direct = (data as? JsonPrimitive)?.contentOrNull?.takeIf(::isHttpUrl)
    return (direct ?: data.asEmbeddedJson()?.findAudioUrl())?.toHttps()
}

private val NumericHtmlEntity = Regex("&#(x[0-9a-fA-F]+|[0-9]+);")
private val NeteaseRichConversionTag = Regex("(?is)<c0m_cvt\\b[^>]*?/?>")
private val NeteaseRichAttribute = Regex("(?is)\\bj\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')")
private val RemainingRichTag = Regex("(?is)<[^>]+>")
private val NeteaseEmojiToken = Regex("\\[([^\\[\\]\\r\\n]{1,12})]")

/**
 * `content` is the API's plain-text representation and must win over `richContent`. Newer Android
 * responses put URL-encoded `<c0m_cvt .../>` metadata in `richContent`; rendering that field
 * directly exposes a long implementation token to the user. The rich field is only a fallback for
 * rare payloads that omit plain content, and malformed conversion tags are removed rather than
 * leaked into the comment.
 */
private fun JsonObject.commentDisplayText(): String {
    val plain = string("content").orEmpty()
    val source = if (plain.isNotBlank()) plain else decodeNeteaseRichContent(string("richContent").orEmpty())
    return source.decodeHtmlEntities().replaceKnownNeteaseEmojiTokens()
}

private fun decodeNeteaseRichContent(value: String): String {
    if (value.isBlank()) return ""
    val expanded = NeteaseRichConversionTag.replace(value) { match ->
        val attribute = NeteaseRichAttribute.find(match.value) ?: return@replace ""
        val encoded = attribute.groupValues[1].ifBlank { attribute.groupValues[2] }
        val decoded = runCatching { URLDecoder.decode(encoded.decodeHtmlEntities(), "UTF-8") }
            .getOrNull()
            .orEmpty()
        decoded.richConversionDisplayText()
    }
    return RemainingRichTag.replace(expanded, "")
}

private fun String.richConversionDisplayText(): String {
    val element = runCatching { Json.parseToJsonElement(this) }.getOrNull()
    return element?.findRichDisplayText().orEmpty()
}

private fun JsonElement.findRichDisplayText(depth: Int = 0): String? {
    if (depth > 5) return null
    return when (this) {
        is JsonObject -> {
            val displayKeys = listOf("text", "content", "emojiText", "emojiName", "name", "label")
            displayKeys.firstNotNullOfOrNull { key ->
                (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
            } ?: values.firstNotNullOfOrNull { it.findRichDisplayText(depth + 1) }
        }
        is JsonArray -> firstNotNullOfOrNull { it.findRichDisplayText(depth + 1) }
        else -> null
    }
}

private val KnownNeteaseEmoji = mapOf(
    "色" to "😍",
    "流感" to "🤧",
    "这边" to "👉",
    "弱" to "👎",
    "嘴唇" to "💋",
    "亲" to "😘",
    "庆祝" to "🎉",
    "开心" to "😄",
    "爱心" to "❤️",
    "红心" to "❤️",
    "呲牙" to "😁",
    "憨笑" to "😄",
    "微笑" to "🙂",
    "大笑" to "😄",
    "多多大笑" to "😄",
    "蛋仔大笑" to "😄",
    "爆笑" to "🤣",
    "笑了" to "😆",
    "笑哭了" to "😂",
    "多多笑哭" to "😂",
    "偷笑" to "🤭",
    "装可爱" to "🥰",
    "可爱" to "🥰",
    "脸红" to "😊",
    "亲亲" to "😘",
    "亲吻" to "😘",
    "钟情" to "😍",
    "心动" to "💓",
    "爱意" to "💕",
    "示爱" to "💗",
    "抱抱你" to "🤗",
    "感动" to "🥹",
    "流泪" to "😢",
    "哭哭" to "😭",
    "大哭" to "😭",
    "多多大哭" to "😭",
    "难过" to "😔",
    "多多难过" to "😔",
    "哀伤" to "😔",
    "唉" to "😮‍💨",
    "乞求" to "🥺",
    "多多可怜" to "🥺",
    "皱眉" to "😟",
    "害怕" to "😨",
    "惶恐" to "😨",
    "惊恐" to "😱",
    "痛苦" to "😣",
    "撇嘴" to "😒",
    "晕" to "😵",
    "呆" to "😐",
    "生气" to "😤",
    "发怒" to "😡",
    "怒" to "😠",
    "蛋仔生气" to "😡",
    "奸笑" to "😏",
    "搞怪" to "🤪",
    "鬼脸" to "😜",
    "吐舌" to "😛",
    "多多耍酷" to "😎",
    "汗" to "😓",
    "口罩" to "😷",
    "生病" to "🤒",
    "心碎" to "💔",
    "强" to "👍",
    "认可" to "👍",
    "很棒" to "👍",
    "拜" to "🙏",
    "许愿" to "🙏",
    "多多比耶" to "✌️",
    "牵手" to "🤝",
    "禁止" to "🚫",
    "叉" to "❌",
    "圈" to "⭕",
    "星星" to "⭐",
    "闪烁" to "✨",
    "礼物" to "🎁",
    "蛋糕" to "🎂",
    "生日" to "🎂",
    "钻石" to "💎",
    "珍宝" to "💎",
    "小红花" to "🌸",
    "火钳刘明" to "🔥",
    "蓝心" to "💙",
    "欣赏音乐" to "🎧",
    "EMO听歌" to "🎧",
    "单曲循环" to "🔂",
    "超好听" to "🎶",
    "嗨起来" to "🎶",
    "云比心" to "🫶",
    "跳舞" to "💃",
    "男孩" to "👦",
    "女孩" to "👧",
    "猫" to "🐱",
    "狗" to "🐶",
    "狗头" to "🐶",
    "手动狗头" to "🐶",
    "兔子" to "🐰",
    "猪" to "🐷",
    "小鸡" to "🐥",
    "公鸡" to "🐓",
    "幽灵" to "👻",
    "外星" to "👽",
    "便便" to "💩",
    "吃瓜" to "🍉",
    "圣诞" to "🎄",
    "偷窥" to "👀",
)

/** Unknown square-bracket text is deliberately preserved because it may be ordinary user text. */
private fun String.replaceKnownNeteaseEmojiTokens(): String =
    NeteaseEmojiToken.replace(this) { match ->
        KnownNeteaseEmoji[match.groupValues[1]] ?: match.value
    }

/** NetEase occasionally sends emoji as decimal HTML entities even in its JSON response. */
internal fun String.decodeHtmlEntities(): String {
    val numericDecoded = NumericHtmlEntity.replace(this) { match ->
        val encoded = match.groupValues[1]
        val codePoint = runCatching {
            if (encoded.startsWith('x', ignoreCase = true)) encoded.drop(1).toInt(16)
            else encoded.toInt(10)
        }.getOrNull()
        if (codePoint == null || !Character.isValidCodePoint(codePoint)) {
            match.value
        } else {
            String(Character.toChars(codePoint))
        }
    }
    return numericDecoded
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}

private fun JsonElement.findAudioUrl(depth: Int = 0): String? {
    if (depth > 5) return null
    return when (this) {
        is JsonObject -> {
            // Prefer explicitly audio/voice/play URL fields over a generic `url`, since a content
            // resource may also contain artwork URLs.
            val preferred = entries.firstNotNullOfOrNull { (key, value) ->
                val normalizedKey = key.lowercase()
                val isAudioKey = "voice" in normalizedKey || "audio" in normalizedKey ||
                    "play" in normalizedKey
                if (isAudioKey && ("url" in normalizedKey || "play" in normalizedKey)) {
                    value.directHttpUrl()
                } else null
            }
            preferred ?: entries.firstNotNullOfOrNull { (key, value) ->
                val normalizedKey = key.lowercase()
                val isUrlKey = "url" in normalizedKey
                val isVisualKey = listOf("cover", "image", "img", "pic", "avatar", "thumb")
                    .any(normalizedKey::contains)
                if (isUrlKey && !isVisualKey) value.directHttpUrl() else null
            } ?: entries.firstNotNullOfOrNull { (key, value) ->
                val normalizedKey = key.lowercase()
                val isVisualKey = listOf("cover", "image", "img", "pic", "avatar", "thumb")
                    .any(normalizedKey::contains)
                if (isVisualKey) null else value.asEmbeddedJson()?.findAudioUrl(depth + 1)
            }
        }
        is JsonArray -> firstNotNullOfOrNull { it.findAudioUrl(depth + 1) }
        is JsonPrimitive -> directHttpUrl()
        else -> null
    }
}

private fun JsonElement?.nonNull(): JsonElement? = takeUnless { it == null || it is JsonNull }

private fun JsonElement?.asEmbeddedJson(): JsonElement? {
    val element = nonNull() ?: return null
    if (element !is JsonPrimitive) return element
    val content = element.contentOrNull?.trim().orEmpty()
    if (content.isBlank()) return null
    return if (content.startsWith('{') || content.startsWith('[')) {
        runCatching { Json.parseToJsonElement(content) }.getOrNull() ?: element
    } else {
        element
    }
}

private fun JsonElement.directHttpUrl(): String? =
    (this as? JsonPrimitive)?.contentOrNull?.takeIf(::isHttpUrl)

private fun JsonElement.rawJsonContent(): String =
    (this as? JsonPrimitive)?.contentOrNull ?: toString()

private fun isHttpUrl(value: String): Boolean =
    value.startsWith("http://") || value.startsWith("https://")

private fun JsonElement.asObject(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.primitiveContent(key: String): String? {
    val element = this[key]
    if (element == null || element is JsonNull) return null
    return (element as? JsonPrimitive)?.contentOrNull
}

private fun String.toHttps(): String =
    if (startsWith("http://")) "https://${removePrefix("http://")}" else this
