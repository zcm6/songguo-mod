package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QqMusicuRejected
import com.songguomusic.app.data.remote.QqPlaylistSection
import com.songguomusic.app.data.remote.QqWriteReceipt
import com.songguomusic.app.data.remote.parseQqPlaylistPage
import com.songguomusic.app.data.remote.qqCgiReceipt
import com.songguomusic.app.data.remote.readQqSongPages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal fun qqPublicPlaylistId(text: String?): Long? = text?.toLongOrNull()?.takeIf { it > 0 && it.toString() == text }

private fun invalidPlaylist() = CatalogLoadException("QQ 音乐返回的歌单资料不完整，请刷新重试")

private fun JsonObject.playlistText(vararg fields: String): String? = fields.firstNotNullOfOrNull { field ->
    (this[field] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.let(::qqCatalogText)?.takeIf(String::isNotBlank)
}

private fun JsonObject.publicMetadata(id: Long, count: Int?): PlatformPlaylist? {
    val title = playlistText("dissname", "title") ?: return null
    val cover = playlistText("imgurl", "logo", "picurl")?.let(::qqHttpsUrl).orEmpty()
    val author = qqObj("creator")?.playlistText("name", "nick") ?: playlistText("nickname", "nick")
    val description = playlistText("introduction", "desc", "subhead")
    return PlatformPlaylist(
        source = MusicSource.QQ, id = id.toString(), name = title, artworkUrl = cover,
        owned = false, writable = false, creatorName = author.orEmpty(), trackCount = count ?: -1,
        platformData = if (description == null) emptyMap() else mapOf("description" to description),
    )
}

internal fun parseQqPublicPlaylistSearch(root: JsonObject, offset: Int, limit: Int): CatalogPage<PlatformPlaylist> {
    val data = qqCatalogResponseData(root)
    val body = data.qqObj("body") ?: throw invalidPlaylist()
    val rows = body.qqArray("item_songlist")
        ?: body.qqObj("songlist")?.qqArray("list")
        ?: throw invalidPlaylist()
    val meta = data.qqObj("meta") ?: throw invalidPlaylist()
    val filter = if ("is_filter" in meta) meta.qqText("is_filter")?.toIntOrNull() ?: throw invalidPlaylist() else 0
    if (rows.isEmpty() && filter < 0) throw CatalogLoadException("QQ 音乐暂时限制了歌单搜索，请稍后重试")

    val selected = rows.drop(offset % limit)
    val playlists = selected.mapNotNull { raw ->
        val item = raw as? JsonObject ?: return@mapNotNull null
        val id = qqPublicPlaylistId(item.qqText("dissid")) ?: return@mapNotNull null
        item.publicMetadata(id, item.qqSearchCount("song_count") ?: item.qqSearchCount("songnum"))
    }.distinctBy(PlatformPlaylist::id)
    if (selected.isNotEmpty() && playlists.isEmpty()) throw invalidPlaylist()

    return qqNumberedSearchPage(playlists, offset, limit, rows.size, meta)
}

private fun verifyPlaylistId(info: JsonObject?, id: Long, required: Boolean) {
    val aliases = listOf("disstid", "dissid", "tid").filter { info?.containsKey(it) == true }
    val fields = aliases.ifEmpty { listOf("id").filter { info?.containsKey(it) == true } }
    if (required && fields.isEmpty()) {
        throw CatalogLoadException("QQ 音乐未确认所选的公开歌单，请刷新重试")
    }
    val disstidMatches = "disstid" in fields && qqPublicPlaylistId(info?.qqText("disstid")) == id
    val mismatch = fields.any { field ->
        val value = qqPublicPlaylistId(info?.qqText(field))
        if (field == "dissid" && disstidMatches && id >= 1_000_000L && value == id / 1_000L) {
            false
        } else {
            value != id
        }
    }
    if (mismatch) {
        throw CatalogLoadException("QQ 音乐未确认所选的公开歌单，请刷新重试")
    }
}

/** The public CGI returns one document. Only a successful, visibly truncated result needs paged song reads. */
internal suspend fun readQqPublicPlaylist(
    id: Long,
    document: JsonObject,
    loadPage: suspend (offset: Int, size: Int) -> JsonObject,
): Pair<PlatformPlaylist, List<Song>> {
    val context = currentCoroutineContext()
    context.ensureActive()
    try {
        val idText = id.toString()
        val section = QqPlaylistSection.STANDARD
        val summary = parseQqPlaylistPage(document, section, idText)
        val info = document.qqArray("cdlist")?.singleOrNull() as? JsonObject ?: throw invalidPlaylist()
        verifyPlaylistId(info, id, required = true)
        val playlist = info.publicMetadata(id, summary.total) ?: throw invalidPlaylist()
        val total = summary.total
        val count = summary.rows.size
        val complete = summary.hasMore != true && (total?.let { count == it } ?: (summary.hasMore == false))
        val songs = if (complete) {
            readQqSongPages(section, PUBLIC_SONG_PAGE_SIZE, idText) { _, _ -> document }
        } else {
            if (count == 0 || summary.hasMore == false || (total != null && count >= total) ||
                (total == null && summary.hasMore != true)) throw invalidPlaylist()
            // Restart from the first public song window so a refresh never splices two orderings together.
            var window = 0L
            val paged = readQqSongPages(QqPlaylistSection.MUSICU_DETAIL, PUBLIC_SONG_PAGE_SIZE, catalogCount = total) { _, size ->
                context.ensureActive()
                if (window > Int.MAX_VALUE) throw invalidPlaylist()
                val begin = window.toInt()
                val root = loadPage(begin, size)
                val data = qqCatalogResponseData(root)
                verifyPlaylistId(data.qqObj("dirinfo"), id, required = begin == 0)
                window += size
                root
            }
            if (paged.size < count || (total != null && paged.size != total)) throw invalidPlaylist()
            paged
        }
        context.ensureActive()
        return playlist.copy(trackCount = songs.size,
            artworkUrl = playlist.artworkUrl.ifBlank { songs.firstOrNull()?.remoteArtworkUrl.orEmpty() }) to songs
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: CatalogLoadException) {
        if (error.cause is QqMusicuRejected) throw CatalogLoadException(QQ_PUBLIC_PLAYLIST_UNAVAILABLE, error)
        throw error
    } catch (error: IllegalStateException) {
        val message = if (qqCgiReceipt(document) == QqWriteReceipt.REJECTED) {
            QQ_PUBLIC_PLAYLIST_UNAVAILABLE
        } else {
            "QQ 音乐未返回可核对的完整歌单，请刷新重试"
        }
        throw CatalogLoadException(message, error)
    }
}

private const val QQ_PUBLIC_PLAYLIST_UNAVAILABLE = "QQ 音乐暂未提供这张歌单的曲目"
private const val PUBLIC_SONG_PAGE_SIZE = 100
