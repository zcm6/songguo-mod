package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogAlbumDetail
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogArtistDetail
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.SongCatalogReferences
import com.songguomusic.app.data.remote.NeteaseAlbum
import com.songguomusic.app.data.remote.NeteaseArtist
import com.songguomusic.app.data.remote.NeteaseTrack
import com.songguomusic.app.data.remote.withNeteasePlaybackAvailability
import com.songguomusic.app.util.SuspendingLruCache
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Public, anonymous metadata only; playback and all account privileges stay in existing paths. */
@Singleton
class NeteaseCatalogProvider @Inject constructor(
    private val http: CatalogHttp,
    private val json: Json,
) : CatalogProvider {
    override val source = MusicSource.NETEASE

    private val artistCache = SuspendingLruCache<String, NeteaseArtistCatalogPayload>(24, 5 * 60_000L)
    private val albumCache = SuspendingLruCache<String, CatalogAlbumDetail>(24, 5 * 60_000L)
    private val descriptionCache = SuspendingLruCache<String, String>(24, 30 * 60_000L)
    private val referencesCache = SuspendingLruCache<String, SongCatalogReferences>(96, 10 * 60_000L)

    override suspend fun searchArtists(query: String, offset: Int, limit: Int): CatalogPage<CatalogArtist> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList(), total = 0)
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceIn(1, 100)
        val root = read("api/search/get/web", mapOf(
            "s" to keyword, "type" to "100", "offset" to "$safeOffset", "limit" to "$safeLimit",
        ))
        return parseNeteaseArtistSearch(root, safeOffset, safeLimit)
    }

    override suspend fun searchAlbums(query: String, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList(), total = 0)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        return parseNeteaseAlbumSearch(read("api/search/get/web", mapOf(
            "s" to keyword, "type" to "10", "offset" to "$start", "limit" to "$size",
        )), start, size)
    }

    override suspend fun getArtist(artist: CatalogArtist): CatalogArtistDetail {
        val id = requireNeteaseCatalogId(artist.source, artist.id)
        val detail = artistPayload(id).detail
        // Biography is optional: a failed introduction request must not hide verified songs/profile.
        val description = try {
            descriptionCache.getOrLoad(id) {
                val root = read("api/artist/introduction", mapOf("id" to id))
                requireNeteaseCatalogSuccess(root)
                parseNeteaseArtistIntroduction(root, detail.description).takeIf(String::isNotBlank)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: CatalogLoadException) {
            null
        }
        return detail.copy(description = description ?: detail.description)
    }

    override suspend fun getArtistSongs(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<Song> {
        val id = requireNeteaseCatalogId(artist.source, artist.id)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        return parseNeteaseArtistSongs(read("api/v1/artist/songs", mapOf(
            "id" to id, "order" to "hot", "offset" to "$start", "limit" to "$size",
        )), start, size, json)
    }

    override suspend fun getArtistAlbums(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
        val id = requireNeteaseCatalogId(artist.source, artist.id)
        val safeOffset = offset.coerceAtLeast(0)
        val root = read("api/artist/albums/$id", mapOf(
            "offset" to "$safeOffset", "limit" to "${limit.coerceIn(1, 100)}",
        ))
        return parseNeteaseArtistAlbums(root, safeOffset, id)
    }

    override suspend fun getAlbum(album: CatalogAlbum): CatalogAlbumDetail {
        val id = requireNeteaseCatalogId(album.source, album.id)
        return albumPayload(id).let { it.copy(songs = neteaseCatalogSlice(it.songs.items, 0, 30)) }
    }

    override suspend fun getAlbumSongs(album: CatalogAlbum, offset: Int, limit: Int): CatalogPage<Song> {
        val id = requireNeteaseCatalogId(album.source, album.id)
        return neteaseCatalogSlice(albumPayload(id).songs.items, offset, limit)
    }

    override suspend fun resolveSongReferences(song: Song): SongCatalogReferences {
        val id = requireNeteaseCatalogId(song.source, song.remoteId ?: song.id.toString())
        val knownArtists = song.catalogArtists.filter { it.source == source && it.id.toLongOrNull()?.let { id -> id > 0 } == true }
        val knownAlbum = song.catalogAlbum?.takeIf { it.source == source && it.id.toLongOrNull()?.let { id -> id > 0 } == true }
        if (knownArtists.isNotEmpty() && knownAlbum != null) return SongCatalogReferences(knownArtists, knownAlbum)
        return referencesCache.getOrLoad(id) {
            // Older cached songs have display names only. Resolve by the original song ID, never name search.
            val root = read("api/v3/song/detail", mapOf("c" to "[{\"id\":$id}]"))
            parseNeteaseSongReferences(root, id, json)
        } ?: throw CatalogLoadException("暂时无法读取这首歌曲的歌手和专辑资料")
    }

    private suspend fun artistPayload(id: String): NeteaseArtistCatalogPayload =
        artistCache.getOrLoad(id) {
            parseNeteaseArtistPayload(read("api/v1/artist/$id"), id, json)
        } ?: throw CatalogLoadException("暂时无法读取歌手资料")

    private suspend fun albumPayload(id: String): CatalogAlbumDetail =
        albumCache.getOrLoad(id) {
            parseNeteaseAlbumPayload(read("api/v1/album/$id"), id, json)
        } ?: throw CatalogLoadException("暂时无法读取专辑资料")

    private suspend fun read(path: String, params: Map<String, String> = emptyMap()): JsonObject {
        val url = "https://music.163.com/$path".toHttpUrl().newBuilder().apply {
            params.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        return http.get(url.toString(), referer = "https://music.163.com/")
    }
}

internal data class NeteaseArtistCatalogPayload(
    val detail: CatalogArtistDetail,
    val songs: List<Song>,
)

internal fun requireNeteaseCatalogId(source: MusicSource, id: String): String {
    if (source != MusicSource.NETEASE || id.toLongOrNull()?.let { it > 0 } != true) {
        throw CatalogLoadException("缺少有效的网易云音乐资料标识")
    }
    return id.toLong().toString()
}

internal fun requireNeteaseCatalogSuccess(root: JsonObject) {
    when (root.number("code")) {
        200 -> Unit
        301, 302, 401, 403, -462 -> throw CatalogLoadException("网易云音乐暂不允许访问这项资料，请稍后重试")
        404 -> throw CatalogLoadException("网易云音乐未找到这项资料")
        429 -> throw CatalogLoadException("请求较频繁，请稍后重试")
        else -> throw CatalogLoadException("网易云音乐资料暂时无法读取，请稍后重试")
    }
}

/** Keep the biography sections, not just the short profile returned alongside hot songs. */
internal fun parseNeteaseArtistIntroduction(root: JsonObject, fallback: String): String {
    requireNeteaseCatalogSuccess(root)
    val brief = root.text("briefDesc")?.trim()?.takeIf(String::isNotBlank) ?: fallback.trim()
    val sections = root.array("introduction").orEmpty().mapNotNull { element ->
        val section = element as? JsonObject ?: return@mapNotNull null
        val body = section.text("txt")?.trim()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        if (body == brief) return@mapNotNull null
        listOfNotNull(section.text("ti")?.trim()?.takeIf(String::isNotBlank), body).joinToString("\n")
    }.distinct()
    return (listOf(brief).filter(String::isNotBlank) + sections).joinToString("\n\n")
}

internal fun parseNeteaseArtistSearch(root: JsonObject, offset: Int, limit: Int): CatalogPage<CatalogArtist> {
    requireNeteaseCatalogSuccess(root)
    val result = root.obj("result") ?: throw invalidNeteaseCatalog()
    val count = result.number("artistCount")?.takeIf { it >= 0 }
    val rows = result.array("artists") ?: if (count == 0) JsonArray(emptyList()) else throw invalidNeteaseCatalog()
    val items = rows.mapNotNull { (it as? JsonObject)?.let(::parseNeteaseCatalogArtist) }
        .distinctBy(CatalogArtist::stableKey)
    if (rows.isNotEmpty() && items.isEmpty()) throw invalidNeteaseCatalog()
    val end = offset.coerceAtLeast(0).toLong() + rows.size
    val more = rows.isNotEmpty() && if (count != null) end < count else rows.size >= limit.coerceIn(1, 100)
    return CatalogPage(items, end.takeIf { more && it <= Int.MAX_VALUE }?.toInt(), count)
}

internal fun parseNeteaseAlbumSearch(root: JsonObject, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
    requireNeteaseCatalogSuccess(root)
    val result = root.obj("result") ?: throw invalidNeteaseCatalog()
    val total = result.number("albumCount")?.takeIf { it >= 0 }
    val rows = result.array("albums") ?: if (total == 0) JsonArray(emptyList()) else throw invalidNeteaseCatalog()
    val albums = rows.mapNotNull { (it as? JsonObject)?.let(::parseNeteaseCatalogAlbum) }
        .distinctBy(CatalogAlbum::stableKey)
    if (rows.isNotEmpty() && albums.isEmpty()) throw invalidNeteaseCatalog()
    // Invalid or duplicate rows still consume actual server positions.
    val end = offset.coerceAtLeast(0).toLong() + rows.size
    val more = rows.isNotEmpty() && if (total != null) end < total else rows.size >= limit.coerceIn(1, 100)
    return CatalogPage(albums, end.takeIf { more && it <= Int.MAX_VALUE }?.toInt(), total)
}

internal fun parseNeteaseArtistPayload(root: JsonObject, expectedId: String, json: Json): NeteaseArtistCatalogPayload {
    requireNeteaseCatalogSuccess(root)
    val rawArtist = root.obj("artist") ?: throw invalidNeteaseCatalog()
    val artist = parseNeteaseCatalogArtist(rawArtist)?.takeIf { it.id == expectedId }
        ?: throw invalidNeteaseCatalog()
    val songs = parseNeteaseCatalogSongs(root.array("hotSongs") ?: throw invalidNeteaseCatalog(), json)
    return NeteaseArtistCatalogPayload(CatalogArtistDetail(artist, rawArtist.text("briefDesc").orEmpty().trim()), songs)
}

internal fun parseNeteaseArtistAlbums(root: JsonObject, offset: Int, expectedArtistId: String? = null): CatalogPage<CatalogAlbum> {
    requireNeteaseCatalogSuccess(root)
    if (expectedArtistId != null && root.obj("artist")?.long("id")?.toString() != expectedArtistId) {
        throw invalidNeteaseCatalog()
    }
    val rows = root.array("hotAlbums") ?: throw invalidNeteaseCatalog()
    val items = rows.mapNotNull { (it as? JsonObject)?.let(::parseNeteaseCatalogAlbum) }
        .distinctBy(CatalogAlbum::stableKey)
    if (rows.isNotEmpty() && items.isEmpty()) throw invalidNeteaseCatalog()
    val end = offset.coerceAtLeast(0).toLong() + rows.size
    val hasMore = root.boolean("more") == true && rows.isNotEmpty() && end <= Int.MAX_VALUE
    return CatalogPage(items, end.takeIf { hasMore }?.toInt(), root.obj("artist")?.number("albumSize")?.takeIf { it >= 0 })
}

internal fun parseNeteaseAlbumPayload(root: JsonObject, expectedId: String, json: Json): CatalogAlbumDetail {
    requireNeteaseCatalogSuccess(root)
    val rawAlbum = root.obj("album") ?: throw invalidNeteaseCatalog()
    val album = parseNeteaseCatalogAlbum(rawAlbum)?.takeIf { it.id == expectedId }
        ?: throw invalidNeteaseCatalog()
    val songs = parseNeteaseCatalogSongs(root.array("songs") ?: throw invalidNeteaseCatalog(), json)
    return CatalogAlbumDetail(album, CatalogPage(songs, total = songs.size), rawAlbum.text("description").orEmpty().trim())
}

internal fun parseNeteaseSongReferences(root: JsonObject, expectedId: String, json: Json): SongCatalogReferences {
    requireNeteaseCatalogSuccess(root)
    val row = root.array("songs")?.firstOrNull { (it as? JsonObject)?.long("id")?.toString() == expectedId } as? JsonObject
        ?: throw CatalogLoadException("网易云音乐未找到这首歌曲的资料")
    val song = parseNeteaseCatalogSong(row, json) ?: throw invalidNeteaseCatalog()
    if (song.catalogArtists.isEmpty() && song.catalogAlbum == null) throw invalidNeteaseCatalog()
    return SongCatalogReferences(song.catalogArtists, song.catalogAlbum)
}

internal fun parseNeteaseCatalogArtist(raw: JsonObject): CatalogArtist? {
    val id = raw.long("id")?.takeIf { it > 0 } ?: return null
    val name = raw.text("name")?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return CatalogArtist(
        source = MusicSource.NETEASE,
        id = id.toString(),
        name = name,
        artworkUrl = neteaseCatalogArtistArtwork(raw.text("img1v1Url")) ?: neteaseCatalogArtistArtwork(raw.text("picUrl")),
        songCount = raw.number("musicSize")?.takeIf { it >= 0 },
        albumCount = raw.number("albumSize")?.takeIf { it >= 0 },
        aliases = (raw.array("alias").orEmpty() + raw.array("alia").orEmpty())
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank) }.distinct(),
    )
}

internal fun parseNeteaseCatalogAlbum(raw: JsonObject): CatalogAlbum? {
    val id = raw.long("id")?.takeIf { it > 0 } ?: return null
    val name = raw.text("name")?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val artists = raw.array("artists").orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseNeteaseCatalogArtist) }
        .ifEmpty { listOfNotNull(raw.obj("artist")?.let(::parseNeteaseCatalogArtist)) }
        .distinctBy(CatalogArtist::stableKey)
    return CatalogAlbum(
        source = MusicSource.NETEASE,
        id = id.toString(),
        name = name,
        artistName = artists.joinToString(" / ", transform = CatalogArtist::name),
        artworkUrl = neteaseCatalogArtwork(raw.text("picUrl")),
        releaseDate = raw.long("publishTime")?.takeIf { it > 0 }?.let { timestamp ->
            SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
                .format(Date(timestamp))
        },
        songCount = raw.number("size")?.takeIf { it >= 0 },
        artists = artists,
    )
}

internal fun NeteaseArtist.toCatalogArtist(): CatalogArtist? =
    if (id > 0 && name.isNotBlank()) CatalogArtist(
        source = MusicSource.NETEASE,
        id = id.toString(),
        name = name,
        artworkUrl = neteaseCatalogArtistArtwork(img1v1Url) ?: neteaseCatalogArtistArtwork(picUrl),
        aliases = alias.filter(String::isNotBlank).distinct(),
    ) else null

internal fun NeteaseAlbum.toCatalogAlbum(artists: List<CatalogArtist> = emptyList()): CatalogAlbum? =
    if (id > 0 && name.isNotBlank()) CatalogAlbum(
        source = MusicSource.NETEASE,
        id = id.toString(),
        name = name,
        artistName = artists.joinToString(" / ", transform = CatalogArtist::name),
        artworkUrl = neteaseCatalogArtwork(picUrl),
        artists = artists,
    ) else null

internal fun parseNeteaseCatalogSong(raw: JsonObject, json: Json): Song? {
    if (raw.long("id")?.let { it > 0 } != true || raw.text("name").isNullOrBlank()) return null
    val track = try {
        // Artist pagination returns the legacy artists/album/duration structure; keep
        // the same rights-aware Song mapping as the modern ar/al/dt detail responses.
        val normalized = raw.toMutableMap()
        mapOf("ar" to "artists", "al" to "album", "dt" to "duration", "h" to "hMusic",
            "m" to "mMusic", "l" to "lMusic", "sq" to "sqMusic", "hr" to "hrMusic").forEach { (key, legacy) ->
            if (key !in normalized) raw[legacy]?.let { value ->
                normalized[key] = if (key in setOf("h", "m", "l", "sq", "hr") && value is JsonObject) {
                    JsonObject(value + listOfNotNull(value["bitrate"]?.let { "br" to it }).toMap())
                } else value
            }
        }
        json.decodeFromJsonElement<NeteaseTrack>(JsonObject(normalized))
    } catch (error: Exception) {
        throw CatalogLoadException("网易云音乐歌曲资料格式暂不支持，请稍后重试", error)
    }
    val artists = track.ar.mapNotNull { it.toCatalogArtist() }.distinctBy(CatalogArtist::stableKey)
    return Song(
        id = track.id,
        title = track.name,
        artist = track.ar.joinToString("/") { it.name },
        album = track.al.name,
        albumId = track.al.id,
        durationMs = track.dt,
        path = null,
        dateAddedSec = 0,
        track = raw.number("no")?.coerceAtLeast(0) ?: 0,
        source = MusicSource.NETEASE,
        remoteId = track.id.toString(),
        remoteArtworkUrl = neteaseCatalogArtwork(track.al.picUrl),
        platformData = mapOf("fee" to track.fee.toString()),
        catalogArtists = artists,
        catalogAlbum = track.al.toCatalogAlbum(artists),
    ).withNeteasePlaybackAvailability(track, track.privilege)
}

internal fun parseNeteaseArtistSongs(root: JsonObject, offset: Int, limit: Int, json: Json): CatalogPage<Song> {
    requireNeteaseCatalogSuccess(root)
    val rows = root.array("songs") ?: throw invalidNeteaseCatalog()
    val songs = parseNeteaseCatalogSongs(rows, json)
    val total = root.number("total")?.takeIf { it >= 0 }
    val end = offset.coerceAtLeast(0).toLong() + rows.size
    val declaredMore = root.boolean("more")
    val ended = declaredMore == false || (total != null && end >= total)
    val stalled = songs.isEmpty() && (declaredMore == true || (total != null && end < total))
    val more = !ended && (declaredMore == true || total != null || rows.size >= limit)
    return CatalogPage(
        items = songs,
        nextOffset = end.takeIf { more && rows.isNotEmpty() && it <= Int.MAX_VALUE }?.toInt(),
        total = total,
        stalledReason = if (stalled) "分页未返回新增歌曲，未能确认已加载全部歌曲" else null,
        rawItemCount = rows.size,
        paginationExplicitlyEnded = ended,
    )
}

private fun parseNeteaseCatalogSongs(rows: JsonArray, json: Json): List<Song> {
    val songs = rows.mapNotNull { (it as? JsonObject)?.let { row -> parseNeteaseCatalogSong(row, json) } }
        .distinctBy(Song::stableKey)
    if (rows.isNotEmpty() && songs.isEmpty()) throw invalidNeteaseCatalog()
    return songs
}

/** Pages a finite provider result; total describes this selection, never the artist's full count. */
internal fun <T> neteaseCatalogSlice(items: List<T>, offset: Int, limit: Int): CatalogPage<T> {
    val start = offset.coerceIn(0, items.size)
    val end = (start.toLong() + limit.coerceIn(1, 100)).coerceAtMost(items.size.toLong()).toInt()
    return CatalogPage(items.subList(start, end), end.takeIf { it < items.size }, items.size)
}

private fun neteaseCatalogArtwork(value: String?): String? = value?.trim()?.takeIf(String::isNotBlank)?.let {
    when {
        it.startsWith("https://") -> it
        it.startsWith("http://") -> "https://${it.removePrefix("http://")}"
        else -> null
    }
}?.takeUnless { isMissingCatalogArtistPortrait(MusicSource.NETEASE, it) }

private fun neteaseCatalogArtistArtwork(value: String?): String? = neteaseCatalogArtwork(value)
    ?.takeUnless { isMissingCatalogArtistPortrait(MusicSource.NETEASE, it) }

private fun invalidNeteaseCatalog() = CatalogLoadException("网易云音乐返回的资料不完整，请稍后重试")
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
