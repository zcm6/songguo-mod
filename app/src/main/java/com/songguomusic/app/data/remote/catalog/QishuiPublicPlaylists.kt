package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.qishuiAccountSong
import com.songguomusic.app.data.remote.qishuiArtwork
import com.songguomusic.app.data.remote.validQishuiId
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal const val QISHUI_PUBLIC_PLAYLIST = "qishuiPublicPlaylist"
private const val MAX_PAGES = 500
private const val MAX_ITEMS = 10_000

internal fun isQishuiPublicPlaylistId(id: String): Boolean = validQishuiId(id) && id.length <= 512 && !id.startsWith("song-library:")

private fun invalidPublicPlaylist() = CatalogLoadException("汽水音乐返回的公开歌单资料不完整，请重试")

private val playlistIdQuery = Regex("""歌单\s*ID\s*[:：]\s*(.*)""", RegexOption.IGNORE_CASE)
private val rawNumericPlaylistId = Regex("""^\d{15,22}$""")
private val shareHosts = setOf("music.douyin.com", "qishui.douyin.com", "qishui.com", "www.qishui.com")
private val printablePlaylistId = Regex("[A-Za-z0-9_-]{1,512}")

/** Extract the ID locally. Never request a pasted URL or forward its tracking parameters. */
private fun exactPlaylistId(query: String): String? {
    val trimmed = query.trim()
    val explicit = playlistIdQuery.matchEntire(trimmed)?.groupValues?.get(1)
    val id = when {
        explicit != null -> explicit.trim()
        rawNumericPlaylistId.matches(trimmed) -> trimmed
        else -> {
            if (!trimmed.startsWith("https://", true) && !trimmed.startsWith("http://", true)) return null
            val url = trimmed.toHttpUrlOrNull()
            if (url == null || !url.isHttps || url.host !in shareHosts || url.port != 443 ||
                url.username.isNotEmpty() || url.password.isNotEmpty() || "playlist" !in url.pathSegments) {
                throw CatalogLoadException("请粘贴包含歌单编号的汽水音乐歌单链接")
            }
            url.queryParameterValues("playlist_id").singleOrNull()
                ?: url.pathSegments.getOrNull(url.pathSegments.indexOf("playlist") + 1)
                    ?.takeIf(String::isNotBlank)
        }
    }
    return id?.takeIf { printablePlaylistId.matches(it) && isQishuiPublicPlaylistId(it) && it.any { c -> c != '0' } }
        ?: throw CatalogLoadException("汽水歌单编号无效，请核对后重新搜索")
}

/** Public keyword search and exact lookups share the same account-independent detail endpoint. */
class QishuiPublicPlaylists @Inject constructor(private val http: CatalogHttp) {
    private val keywords = QishuiPublicSearch(
        http = http,
        type = "playlist",
        label = "歌单",
        idOf = PlatformPlaylist::id,
        parse = { it.publicPlaylist() },
        suggestFallback = ::suggestPlaylists,
    )

    internal suspend fun search(query: String, offset: Int, limit: Int): CatalogPage<PlatformPlaylist> {
        val id = exactPlaylistId(query) ?: return keywords.search(query, offset, limit)
        if (limit !in 1..50 || offset < 0) throw invalidPublicPlaylist()
        if (offset > 0) return CatalogPage(emptyList())
        val playlist = readPage(id, "", 1).headerFor(id)?.publicPlaylist(strictCounts = true)
            ?: throw CatalogLoadException("汽水音乐未提供这份公开歌单的资料")
        return CatalogPage(listOf(playlist), total = 1)
    }

    private suspend fun suggestPlaylists(query: String, searchId: String, limit: Int): List<PlatformPlaylist> {
        val ids = http.qishuiSugEntities(query, searchId)
            .filter { it.contentType == "playlist" && isQishuiPublicPlaylistId(it.entityId) }
            .map { it.entityId }
            .distinct()
            .take(minOf(limit, 12))
        if (ids.isEmpty()) return emptyList()
        return coroutineScope {
            ids.map { id ->
                async {
                    try {
                        readPage(id, "", 1).headerFor(id)?.publicPlaylist(strictCounts = false)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun readPage(id: String, cursor: String, count: Int): JsonObject =
        http.qishuiPublicDirectory("/luna/pc/playlist/detail", mapOf("playlist_id" to id, "cursor" to cursor, "count" to count.toString()),
            "汽水音乐未提供这份公开歌单的内容，请稍后重试")

    internal suspend fun detail(id: String): Pair<PlatformPlaylist, List<Song>> {
        if (!isQishuiPublicPlaylistId(id)) throw invalidPublicPlaylist()
        var metadata: PlatformPlaylist? = null
        var cursor = ""
        val cursors = mutableSetOf(cursor)
        val tracks = linkedMapOf<String, Song>()
        while (cursors.size <= MAX_PAGES) {
            currentCoroutineContext().ensureActive()
            val data = readPage(id, cursor, 100)
            val header = data.headerFor(id)
            val playlist = metadata ?: header?.publicPlaylist(strictCounts = true) ?: throw invalidPublicPlaylist()
            metadata = playlist
            val next = data.qishuiPublicCursor(cursor, inferFromCursor = true, invalid = ::invalidPublicPlaylist)
            val terminalReceipt = data["has_more"].value() == "false" ||
                data["next_cursor"].value()?.let { it == "0" || it == cursor } == true
            val resources = when (val raw = data["media_resources"]) {
                is JsonArray -> raw
                null, JsonNull -> if (next == null && (cursor.isEmpty() && playlist.trackCount == 0 ||
                    terminalReceipt && (cursor.isNotEmpty() || playlist.trackCount < 0))) {
                    JsonArray(emptyList())
                } else throw invalidPublicPlaylist()
                else -> throw invalidPublicPlaylist()
            }
            for (resource in resources) {
                val row = resource as? JsonObject ?: throw invalidPublicPlaylist()
                val entity = row["entity"] as? JsonObject ?: throw invalidPublicPlaylist()
                if (row["type"].value() == "video" || entity["video"] is JsonObject) continue
                val raw = entity["track"] as? JsonObject ?: (entity["track_wrapper"] as? JsonObject)?.get("track") as? JsonObject
                    ?: throw invalidPublicPlaylist()
                val trackId = raw["id"].value()?.takeIf(::isQishuiCatalogId) ?: throw invalidPublicPlaylist()
                val song = qishuiAccountSong(raw)?.takeIf { raw.text("name") != null && it.remoteId == trackId }
                    ?: throw invalidPublicPlaylist()
                tracks.putIfAbsent(trackId, song)
                if (tracks.size > MAX_ITEMS) throw invalidPublicPlaylist()
            }
            if (next == null) {
                if (playlist.trackCount > 0 && tracks.isEmpty() ||
                    (cursor.isEmpty() && data["has_more"].value() == null && playlist.trackCount != tracks.size &&
                        (tracks.isNotEmpty() || playlist.trackCount > 0))) throw invalidPublicPlaylist()
                val count = playlist.trackCount.takeIf { it >= 0 } ?: tracks.size
                return playlist.copy(trackCount = count) to tracks.values.toList()
            }
            if (!cursors.add(next)) throw invalidPublicPlaylist()
            cursor = next
        }
        throw invalidPublicPlaylist()
    }
}

private fun JsonElement?.value() = (this as? JsonPrimitive)?.contentOrNull
private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
private fun JsonObject.id(): String? {
    val raw = this["id"] as? JsonPrimitive ?: return null
    return raw.contentOrNull?.takeIf { id -> (raw.isString || id.all { it in '0'..'9' }) && isQishuiPublicPlaylistId(id) }
}

private fun JsonObject.headerFor(expectedId: String): JsonObject? {
    val raw = get("playlist")?.takeUnless { it === JsonNull } ?: return null
    val header = raw as? JsonObject ?: throw invalidPublicPlaylist()
    if (header.id() != expectedId || ("playlist_id" in header && header["playlist_id"].value() != expectedId)) {
        throw CatalogLoadException("汽水音乐未确认所选的公开歌单，请重试")
    }
    return header
}

private fun JsonObject.publicPlaylist(strictCounts: Boolean = false): PlatformPlaylist {
    val id = id() ?: throw invalidPublicPlaylist()
    val title = text("title") ?: text("public_title") ?: throw invalidPublicPlaylist()
    val owner = this["owner"] as? JsonObject
    val counts = listOfNotNull(this["count_tracks"], (this["resource_cnt"] as? JsonObject)?.get("track_cnt"))
        .filterNot { it === JsonNull }.mapNotNull { raw ->
            raw.value()?.toIntOrNull()?.takeIf { it >= 0 } ?: if (strictCounts) throw invalidPublicPlaylist() else null
        }
    return PlatformPlaylist(MusicSource.QISHUI, id, title, trackCount = counts.firstOrNull { it > 0 } ?: counts.firstOrNull() ?: -1,
        artworkUrl = (qishuiArtwork(this["cover_url"]) ?: qishuiArtwork(this["url_cover"])).orEmpty(),
        creatorName = owner?.text("nickname") ?: owner?.text("public_name").orEmpty(), writable = false, owned = false,
        platformData = buildMap {
            put(QISHUI_PUBLIC_PLAYLIST, "true")
            text("desc")?.let { put("description", it) }
        })
}
