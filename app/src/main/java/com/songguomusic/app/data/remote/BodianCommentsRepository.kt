package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class BodianCommentFeed(
    val songKey: String,
    val comments: List<NeteaseSongComment>,
    val total: Long?,
    val nextPage: Int,
    val hasMore: Boolean,
)

@Singleton
internal class BodianCommentsRepository @Inject constructor(
    private val api: BodianApiClient,
    private val accounts: PlatformAccountRepository,
) {
    suspend fun load(song: Song, previous: BodianCommentFeed? = null): BodianCommentFeed = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (song.source != MusicSource.BODIAN) throw CatalogLoadException("仅支持读取波点音乐歌曲评论")
        val rawId = bodianTrackId(song) ?: throw CatalogLoadException("缺少有效的波点音乐歌曲编号")
        val numericId = rawId.toLongOrNull() ?: throw CatalogLoadException("波点音乐歌曲编号无效")
        val key = song.platformRowKey()
        if (previous != null && (previous.songKey != key || !previous.hasMore)) {
            throw CatalogLoadException("波点音乐评论分页信息已失效，请重新打开")
        }
        if (numericId > Int.MAX_VALUE.toLong()) {
            return@withContext BodianCommentFeed(key, emptyList(), total = 0L, nextPage = 2, hasMore = false)
        }
        val page = previous?.nextPage ?: 1
        val auth = try {
            accounts.cookieOrNull(MusicSource.BODIAN)?.let(::parseBodianAuth)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val data = api.get(
            path = "comments/v3/hot",
            params = mapOf(
                "moduleType" to "2",
                "moduleId" to rawId,
                "pn" to page.toString(),
                "rn" to PAGE_SIZE.toString(),
            ),
            auth = auth,
            extraHeaders = COMMENT_HEADERS,
        )
        val parsed = data.bodianArray("comment_list").mapNotNull(::parseBodianComment)
        val merged = if (previous == null) parsed else (previous.comments + parsed).distinctBy { it.id }
        val total = data.bodianLong("comment_total") ?: previous?.total ?: merged.size.toLong()
        val hasMore = (data.bodianBool("more") == true || parsed.size >= PAGE_SIZE) && parsed.isNotEmpty()
        BodianCommentFeed(
            songKey = key,
            comments = merged,
            total = total,
            nextPage = page + 1,
            hasMore = hasMore,
        )
    }

    suspend fun toggleLike(song: Song, commentId: Long, desiredLiked: Boolean) = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val rawId = bodianTrackId(song)?.toLongOrNull() ?: throw CatalogLoadException("缺少有效的波点音乐歌曲编号")
        val auth = accounts.cookieOrNull(MusicSource.BODIAN)?.let(::parseBodianAuth)
            ?: throw CatalogLoadException("请先登录波点音乐再点赞评论")
        val uidLong = auth.uid.toLongOrNull() ?: throw CatalogLoadException("波点音乐账号信息无效")
        api.post(
            path = "comments/v3/like",
            body = buildJsonObject {
                put("uid", uidLong)
                put("moduleType", 2)
                put("moduleId", rawId)
                put("commentId", commentId)
                put("op", if (desiredLiked) 1 else 2)
            },
            auth = auth,
            extraHeaders = COMMENT_HEADERS,
        )
    }

    suspend fun postComment(song: Song, content: String): NeteaseSongComment = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val rawId = bodianTrackId(song)?.toLongOrNull() ?: throw CatalogLoadException("缺少有效的波点音乐歌曲编号")
        val text = content.trim()
        if (text.isBlank()) throw CatalogLoadException("请输入评论内容")
        val auth = accounts.cookieOrNull(MusicSource.BODIAN)?.let(::parseBodianAuth)
            ?: throw CatalogLoadException("请先登录波点音乐再发表评论")
        val data = api.post(
            path = "comments/v3/publish",
            body = buildJsonObject {
                put("moduleType", 2)
                put("moduleId", rawId)
                put("content", text)
            },
            auth = auth,
            extraHeaders = COMMENT_HEADERS,
        )
        val wire = data.bodianObj("comment_info", "comment")
        val parsed = wire?.let(::parseBodianComment)
        parsed ?: NeteaseSongComment(
            id = System.currentTimeMillis(),
            content = text,
            user = NeteaseCommentUser(
                id = auth.uid.toLongOrNull() ?: 0L,
                nickname = auth.nickname.ifBlank { "波点乐迷" },
                avatarUrl = auth.avatarUrl,
            ),
            likedCount = 0L,
            liked = false,
            time = System.currentTimeMillis(),
        )
    }

    private companion object {
        const val PAGE_SIZE = 30
        val COMMENT_HEADERS = mapOf("plat" to "android")
    }
}
