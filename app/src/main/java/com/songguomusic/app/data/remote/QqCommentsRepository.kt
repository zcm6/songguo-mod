package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.remote.catalog.qqCatalogResponseData
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal data class QqCommentCursor(
    val thread: String,
    val page: Int = 0,
    val sequence: String = "",
    val lastTotal: Long = 0,
    val version: JsonPrimitive = JsonPrimitive("0"),
)

internal data class QqCommentFeed(
    val songKey: String,
    val comments: List<NeteaseSongComment>,
    val total: Long?,
    val next: QqCommentCursor?,
)

@Singleton
internal class QqCommentsRepository @Inject constructor(private val catalog: QqCatalogProvider) {
    /** Each open sheet owns its continuation. Failed reads leave the last delivered page intact. */
    suspend fun load(song: Song, previous: QqCommentFeed? = null): QqCommentFeed {
        currentCoroutineContext().ensureActive()
        val key = song.platformRowKey()
        if (song.source != MusicSource.QQ) throw CatalogLoadException("这首歌曲不属于 QQ 音乐")
        var cursor = if (previous == null) {
            val known = song.qqSongIdentifiers()
            val id = known.id ?: known.mid?.let { catalog.resolveSongIdentifiers(song, publicAppRequest = true).id }
                ?: throw CatalogLoadException("这首 QQ 音乐歌曲缺少评论所需的曲目编号")
            QqCommentCursor(thread = id)
        } else {
            previous.next?.takeIf { previous.songKey == key }
                ?: throw CatalogLoadException("QQ 音乐评论的分页信息已失效，请重新打开")
        }
        val delivered = previous?.comments.orEmpty()
        val seenIds = delivered.mapNotNullTo(HashSet()) { it.opaqueId }
        val seenSequences = hashSetOf(cursor.sequence)
        var total = previous?.total
        // A changing feed can repeat a page. Only accept a new sequence and bound empty round trips.
        repeat(8) {
            currentCoroutineContext().ensureActive()
            val data = qqCatalogResponseData(catalog.requestEnvelope(
                "music.globalComment.CommentRead", "GetNewCommentList", cursor.parameters(), CommentComm,
            ))
            val section = data["CommentList"] as? JsonObject ?: throw invalidQqComments()
            val rows = section["Comments"] as? JsonArray ?: throw invalidQqComments()
            val parsed = rows.mapNotNull { row -> (row as? JsonObject)?.toQqComment() }
            if (rows.isNotEmpty() && parsed.isEmpty()) throw invalidQqComments()
            val additions = parsed.filter { seenIds.add(requireNotNull(it.opaqueId)) }
            section["Total"]?.let {
                total = (it as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { count -> count >= 0 }
                    ?: throw invalidQqComments()
            }
            val more = when (section.commentScalar("HasMore")) {
                "1", "true" -> true
                "0", "false" -> false
                null -> if ("HasMore" in section) throw invalidQqComments() else false
                else -> throw invalidQqComments()
            }
            if (rows.isEmpty() && (more || (previous == null && (total ?: 0) > 0) ||
                ("HasMore" !in section && total == null))) throw invalidQqComments()
            val sequence = (rows.lastOrNull() as? JsonObject)?.commentToken("SeqNo")?.content
            val next = if (more && sequence != null && seenSequences.add(sequence)) {
                QqCommentCursor(
                    thread = cursor.thread,
                    page = cursor.page + 1,
                    sequence = sequence,
                    lastTotal = total ?: cursor.lastTotal,
                    // A number may exceed Long.MAX_VALUE. Preserve its original JSON representation.
                    version = data.commentToken("TotalVer") ?: JsonPrimitive("0"),
                )
            } else null
            if (additions.isNotEmpty() || next == null) {
                return QqCommentFeed(key, delivered + additions, total, next)
            }
            cursor = next
        }
        throw CatalogLoadException("QQ 音乐连续返回重复评论，请稍后重试")
    }
}

private val CommentComm = buildJsonObject {
    put("ct", 24)
    put("cv", 0)
}

private fun QqCommentCursor.parameters() = buildJsonObject {
    put("BizType", 1)
    put("BizId", thread)
    put("PageNum", page)
    put("PageSize", 25)
    put("WithHot", 0)
    put("PicEnable", 1)
    put("FromCommentId", "")
    put("LastCommentSeqNo", sequence)
    put("LastTotal", lastTotal)
    put("LastTotalVer", version)
}

private fun invalidQqComments() = CatalogLoadException("QQ 音乐未返回完整的评论列表，请稍后重试")

private fun JsonObject.commentScalar(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.commentToken(key: String): JsonPrimitive? {
    val token = this[key] as? JsonPrimitive ?: return null
    val text = token.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
    return token.takeIf { it.isString || text.all { char -> char in '0'..'9' } }
}

private val QqCommentEntity = Regex("&(#x[0-9a-f]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);", RegexOption.IGNORE_CASE)

/** QQ escapes one layer of text. Leave unknown entities and invalid Unicode scalars as received. */
private fun String.qqCommentText(): String = QqCommentEntity.replace(this) { match ->
    when (val entity = match.groupValues[1].lowercase()) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "nbsp" -> "\u00a0"
        else -> {
            val point = if (entity.startsWith("#x")) entity.drop(2).toIntOrNull(16) else entity.drop(1).toIntOrNull()
            if (point != null && point in 1..Character.MAX_CODE_POINT && point !in 0xD800..0xDFFF) {
                String(Character.toChars(point))
            } else match.value
        }
    }
}

private fun JsonObject.toQqComment(): NeteaseSongComment? {
    val id = commentToken("CmId")?.content ?: return null
    val seconds = commentScalar("PubTime")?.toLongOrNull()?.takeIf { it in 1..Long.MAX_VALUE / 1000 }
    val picture = commentScalar("Pic")?.commentHttpUrl()
    return NeteaseSongComment(
        id = 0L,
        opaqueId = id,
        content = commentScalar("Content").orEmpty().qqCommentText(),
        user = NeteaseCommentUser(
            id = 0L,
            nickname = commentScalar("Nick").orEmpty().qqCommentText().ifBlank { "QQ 音乐用户" },
            avatarUrl = commentScalar("Avatar")?.commentHttpUrl().orEmpty(),
        ),
        likedCount = commentScalar("PraiseNum")?.toLongOrNull()?.coerceAtLeast(0) ?: 0L,
        liked = false,
        time = (seconds ?: 0L) * 1000L,
        images = listOfNotNull(picture?.let { NeteaseCommentImage(it) }),
    )
}
