package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Authenticator
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal const val BODIAN_API_BASE = "https://bd-api.kuwo.cn/api/"
internal const val BODIAN_LYRIC_BASE = "https://mlyric.kuwo.cn/mobi.s"
internal const val BODIAN_QR_URL_PREFIX = "https://bodian-oia.kuwo.cn/bodian/download.html?pageName=login_pc&pt=3&id="
internal const val BODIAN_USER_AGENT = "Dart/3.3 (dart:io)"

internal const val BODIAN_SOURCE_OTHERS = 4
internal const val BODIAN_SOURCE_OWN = 5
internal const val BODIAN_SOURCE_ALBUM = 6
internal const val BODIAN_SOURCE_ARTIST = 7
internal const val BODIAN_SOURCE_LIKED = 13

internal const val BODIAN_PUBLIC_PLAYLIST_KEY = "bodian_public_playlist"
internal const val BODIAN_PLAYLIST_RAW_ID_KEY = "bodian_playlist_raw_id"
internal const val BODIAN_PLAYLIST_SOURCE_KEY = "bodian_playlist_source"
internal const val BODIAN_PLAYLIST_DESC_KEY = "bodian_playlist_description"
internal const val BODIAN_PLAYLIST_PIC_KEY = "bodian_playlist_pic"

internal val BODIAN_SIGNED_OUT_CODES = setOf(-101L, 11012L)
internal val BODIAN_UNAVAILABLE_CODES = setOf(20012L, 20018L, 20019L)

internal data class BodianAuth(
    val uid: String,
    val token: String,
    val devId: String,
    val nickname: String = "",
    val avatarUrl: String = "",
    val vipType: Int = 0,
    val vipKnown: Boolean = false,
) {
    val isValid: Boolean
        get() = uid.isPositiveDigits() && token.isNotBlank() && devId.isNotBlank()
}

internal class BodianApiException(
    val code: Long,
    message: String,
    val signedOut: Boolean = code in BODIAN_SIGNED_OUT_CODES,
    val unavailable: Boolean = code in BODIAN_UNAVAILABLE_CODES,
) : CatalogLoadException(message)

internal fun generateBodianDeviceId(): String {
    val bytes = ByteArray(16).also(SecureRandom()::nextBytes)
    return bytes.joinToString("") { "%02x".format(it) }
}

internal fun String?.isPositiveDigits(): Boolean {
    val value = this?.trim().orEmpty()
    return value.isNotEmpty() && value.all(Char::isDigit) && (value.toLongOrNull() ?: 0L) > 0L
}

internal fun bodianEncodeCookieValue(value: String): String =
    URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

internal fun bodianDecodeCookieValue(value: String): String =
    runCatching { URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name()) }.getOrDefault(value)

internal fun bodianSessionCookie(auth: BodianAuth): String = buildList {
    add("uid=${auth.uid.trim()}")
    add("token=${bodianEncodeCookieValue(auth.token.trim())}")
    add("devid=${auth.devId.trim()}")
    if (auth.nickname.isNotBlank()) add("nickname=${bodianEncodeCookieValue(auth.nickname.trim())}")
    if (auth.avatarUrl.isNotBlank()) add("avatarUrl=${bodianEncodeCookieValue(auth.avatarUrl.trim())}")
    if (auth.vipKnown) {
        add("vip_type=${auth.vipType}")
        add("vip_known=1")
    }
}.joinToString("; ")

internal fun parseBodianAuth(cookie: String): BodianAuth? {
    if (cookie.isBlank()) return null
    val map = linkedMapOf<String, String>()
    cookie.split(';').forEach { part ->
        val idx = part.indexOf('=')
        if (idx <= 0) return@forEach
        val key = part.substring(0, idx).trim()
        val value = part.substring(idx + 1).trim()
        if (key.isNotBlank() && value.isNotBlank()) map[key] = value
    }
    val uid = map["uid"]?.trim().orEmpty()
    val token = map["token"]?.let(::bodianDecodeCookieValue)?.trim().orEmpty()
    val devId = map["devid"]?.trim().orEmpty()
    if (!uid.isPositiveDigits() || token.isBlank() || devId.isBlank()) return null
    val nickname = map["nickname"]?.let(::bodianDecodeCookieValue)?.trim().orEmpty()
    val avatar = map["avatarUrl"]?.let(::bodianDecodeCookieValue)?.trim()?.let(::bodianArtworkUrl).orEmpty()
    val vipKnown = map["vip_known"] == "1" || map.containsKey("vip_type")
    val vipType = map["vip_type"]?.toIntOrNull() ?: 0
    return BodianAuth(
        uid = uid,
        token = token,
        devId = devId,
        nickname = nickname,
        avatarUrl = avatar,
        vipType = vipType,
        vipKnown = vipKnown,
    )
}

internal fun bodianSafeHttpUrl(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val normalized = when {
        trimmed.startsWith("//") -> "https:$trimmed"
        trimmed.startsWith("http://", ignoreCase = true) -> "https://${trimmed.substring(7)}"
        else -> trimmed
    }
    val parsed = normalized.toHttpUrlOrNull() ?: return ""
    if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return ""
    return parsed.toString()
}

/** Upgrades artwork URLs to HTTPS and swaps `.webp` to `.jpg` for system MediaSession artwork decoding. */
internal fun bodianArtworkUrl(raw: String?): String {
    val safe = bodianSafeHttpUrl(raw)
    if (safe.isEmpty()) return ""
    return safe.replace(BODIAN_WEBP_REGEX, ".jpg$1")
}

private val BODIAN_WEBP_REGEX = Regex("\\.webp($|[?#])", RegexOption.IGNORE_CASE)

internal fun bodianPlaylistId(sourceType: Int, rawId: String): String =
    "pl-${sourceType.coerceAtLeast(0)}-${rawId.trim()}"

internal data class ParsedBodianPlaylistId(
    val sourceType: Int,
    val rawId: String,
)

internal fun parseBodianPlaylistId(id: String): ParsedBodianPlaylistId? {
    val trimmed = id.trim()
    val prefixed = BODIAN_PLAYLIST_ID_REGEX.matchEntire(trimmed)
    if (prefixed != null) {
        val source = prefixed.groupValues[1].toIntOrNull() ?: return null
        val raw = prefixed.groupValues[2]
        if (!raw.isPositiveDigits()) return null
        return ParsedBodianPlaylistId(source, raw)
    }
    if (trimmed.isPositiveDigits()) return ParsedBodianPlaylistId(0, trimmed)
    return null
}

internal fun isBodianPublicPlaylistId(id: String): Boolean = parseBodianPlaylistId(id) != null

private val BODIAN_PLAYLIST_ID_REGEX = Regex("^pl-(\\d+)-(\\d+)$")

internal fun bodianTrackId(song: Song): String? =
    song.remoteId?.trim()?.takeIf(String::isPositiveDigits)
        ?: song.platformData["bodian_id"]?.trim()?.takeIf(String::isPositiveDigits)
        ?: song.id.takeIf { song.source == MusicSource.BODIAN && it > 0L }?.toString()

internal fun JsonObject.bodianText(vararg keys: String): String {
    for (key in keys) {
        val value = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()
        if (!value.isNullOrEmpty() && !value.equals("null", ignoreCase = true)) return value
    }
    return ""
}

internal fun JsonObject.bodianLong(vararg keys: String): Long? {
    for (key in keys) {
        val prim = this[key] as? JsonPrimitive ?: continue
        prim.longOrNull?.let { return it }
        prim.contentOrNull?.trim()?.toLongOrNull()?.let { return it }
    }
    return null
}

internal fun JsonObject.bodianInt(vararg keys: String): Int? = bodianLong(*keys)?.toInt()

internal fun JsonObject.bodianBool(vararg keys: String): Boolean? {
    for (key in keys) {
        val prim = this[key] as? JsonPrimitive ?: continue
        prim.booleanOrNull?.let { return it }
        when (prim.contentOrNull?.trim()?.lowercase()) {
            "1", "true", "yes" -> return true
            "0", "false", "no" -> return false
        }
    }
    return null
}

internal fun JsonObject.bodianArray(vararg keys: String): List<JsonObject> {
    for (key in keys) {
        val arr = this[key] as? JsonArray ?: continue
        return arr.mapNotNull { it as? JsonObject }
    }
    return emptyList()
}

internal fun JsonObject.bodianObj(vararg keys: String): JsonObject? {
    for (key in keys) {
        val obj = this[key] as? JsonObject
        if (obj != null) return obj
    }
    return null
}

internal fun parseBodianArtist(wire: JsonObject): CatalogArtist? {
    val rawId = wire.bodianLong("artistId", "id")?.takeIf { it > 0L }?.toString() ?: return null
    val name = wire.bodianText("name", "artist", "artistName")
    if (name.isBlank()) return null
    val pic = bodianArtworkUrl(wire.bodianText("pic", "artistPic", "headImg", "pic300", "pic120"))
    val alias = wire.bodianText("aliasName", "alias").takeIf(String::isNotBlank)?.let(::listOf).orEmpty()
    return CatalogArtist(
        source = MusicSource.BODIAN,
        id = rawId,
        name = name,
        artworkUrl = pic.takeIf(String::isNotBlank),
        songCount = wire.bodianInt("musicCount", "songCount", "songNum", "musicCnt", "musicNum"),
        albumCount = wire.bodianInt("albumCount", "albumNum", "albumCnt"),
        aliases = alias,
    )
}

internal fun parseBodianAlbum(wire: JsonObject): CatalogAlbum? {
    val rawId = wire.bodianLong("albumId", "id")?.takeIf { it > 0L }?.toString() ?: return null
    val name = wire.bodianText("name", "album", "albumName")
    if (name.isBlank()) return null
    val artists = parseBodianArtistsFromWire(wire)
    val artistName = artists.joinToString(" / ") { it.name }.ifBlank { wire.bodianText("artist", "artistName") }
    val pic = bodianArtworkUrl(wire.bodianText("pic", "albumPic", "albumPic120", "cover"))
    val releaseDate = wire.bodianText("showtime", "releaseDate", "pubTime", "publishTime").takeIf(String::isNotBlank)
    return CatalogAlbum(
        source = MusicSource.BODIAN,
        id = rawId,
        name = name,
        artistName = artistName,
        artworkUrl = pic.takeIf(String::isNotBlank),
        releaseDate = releaseDate,
        songCount = wire.bodianInt("musicCount", "musicCnt", "musicNum", "songCount", "songNum", "total"),
        artists = artists,
    )
}

private fun parseBodianArtistsFromWire(wire: JsonObject): List<CatalogArtist> {
    val list = wire.bodianArray("artists").mapNotNull { item ->
        val id = item.bodianLong("id", "artistId")?.takeIf { it > 0L }?.toString() ?: return@mapNotNull null
        val name = item.bodianText("name", "artist").ifBlank { return@mapNotNull null }
        val pic = bodianArtworkUrl(item.bodianText("pic", "artistPic")).takeIf(String::isNotBlank)
        CatalogArtist(source = MusicSource.BODIAN, id = id, name = name, artworkUrl = pic)
    }.distinctBy(CatalogArtist::stableKey)
    if (list.isNotEmpty()) return list
    val fallbackId = wire.bodianLong("artistId")?.takeIf { it > 0L }?.toString() ?: return emptyList()
    val fallbackName = wire.bodianText("artist", "artistName")
    if (fallbackName.isBlank()) return emptyList()
    val fallbackPic = bodianArtworkUrl(wire.bodianText("artistPic")).takeIf(String::isNotBlank)
    return listOf(CatalogArtist(source = MusicSource.BODIAN, id = fallbackId, name = fallbackName, artworkUrl = fallbackPic))
}

internal fun parseBodianSong(wire: JsonObject): Song? {
    val idLong = wire.bodianLong("id", "musicId", "rid")?.takeIf { it > 0L } ?: return null
    val idStr = idLong.toString()
    val title = wire.bodianText("name", "songName", "title")
    if (title.isBlank()) return null
    val catalogArtists = parseBodianArtistsFromWire(wire)
    val artistName = wire.bodianText("artist", "artistName")
        .ifBlank { catalogArtists.joinToString(" / ") { it.name } }
        .ifBlank { Song.UNKNOWN_ARTIST }
    val albumIdLong = wire.bodianLong("albumId", "albumid")?.takeIf { it > 0L } ?: 0L
    val albumName = wire.bodianText("album", "albumName")
    val artwork = bodianArtworkUrl(wire.bodianText("albumPic", "albumPic120", "pic", "artistPic"))
    val rawDuration = wire.bodianLong("duration") ?: 0L
    val durationMs = when {
        rawDuration <= 0L -> 0L
        rawDuration > 36_000L -> rawDuration
        else -> rawDuration * 1000L
    }
    val catalogAlbum = if (albumIdLong > 0L && albumName.isNotBlank()) {
        CatalogAlbum(
            source = MusicSource.BODIAN,
            id = albumIdLong.toString(),
            name = albumName,
            artistName = artistName,
            artworkUrl = artwork.takeIf(String::isNotBlank),
            artists = catalogArtists,
        )
    } else null
    val platformData = buildMap {
        put("bodian_id", idStr)
        if (albumIdLong > 0L) put("album_id", albumIdLong.toString())
        catalogArtists.firstOrNull()?.id?.let { put("artist_id", it) }
        val pay = wire.bodianLong("pay", "isPay", "vip")
        if (pay != null && pay > 0L) put("bodian_pay", pay.toString())
    }
    return Song(
        id = stablePlatformId("BODIAN:$idStr"),
        title = title,
        artist = artistName,
        album = albumName.ifBlank { Song.UNKNOWN_ALBUM },
        albumId = if (albumIdLong > 0L) stablePlatformId("BODIAN_ALBUM:$albumIdLong") else 0L,
        durationMs = durationMs,
        path = null,
        dateAddedSec = 0L,
        track = 0,
        source = MusicSource.BODIAN,
        remoteId = idStr,
        remoteArtworkUrl = artwork.takeIf(String::isNotBlank),
        platformData = platformData,
        catalogArtists = catalogArtists,
        catalogAlbum = catalogAlbum,
    )
}

internal const val BODIAN_PLAYLIST_PAGE_SIZE = 100
internal const val BODIAN_PLAYLIST_MAX_PAGES = 100
internal const val BODIAN_PLAYLIST_PARALLEL_BATCH = 4

internal data class BodianPlaylistSongsResult(
    val songs: List<Song>,
    val effectiveSource: Int,
    val reportedTotal: Int?,
)

/**
 * Decides whether Bodian 1-based pagination (`pn = 1, 2, ...`, `rn = pageSize`) should continue.
 *
 * Crucially, Bodian strips unavailable/deleted tracks *after* SQL `LIMIT/OFFSET`, so an
 * intermediate page can return `< pageSize` rows (e.g. 99 out of 100) while hundreds of valid
 * tracks remain on subsequent pages. When the server reports a positive `total`, advance by
 * `pageNum * pageSize < total` rather than stopping on `rawBatchSize < pageSize`.
 */
internal fun shouldContinueBodianPlaylistPagination(
    pageNum: Int,
    pageSize: Int,
    rawBatchSize: Int,
    totalCount: Int?,
    previousPageIds: List<Long>,
    currentPageIds: List<Long>,
    maxPages: Int = BODIAN_PLAYLIST_MAX_PAGES,
): Boolean {
    if (pageNum <= 0 || pageSize <= 0 || pageNum >= maxPages || rawBatchSize <= 0) return false
    if (previousPageIds.isNotEmpty() && currentPageIds == previousPageIds) return false
    if (totalCount != null && totalCount > 0) {
        return pageNum * pageSize < totalCount
    }
    return rawBatchSize >= pageSize
}

internal fun bodianRowIds(rows: List<JsonObject>): List<Long> =
    rows.mapNotNull { it.bodianLong("id", "musicId", "rid", "playlistId", "playListId") }

internal suspend fun fetchAllBodianPlaylistSongs(
    api: BodianApiClient,
    rawId: String,
    sourceOrder: List<Int>,
    preferredSource: Int,
    auth: BodianAuth? = null,
    pageSize: Int = BODIAN_PLAYLIST_PAGE_SIZE,
    maxPages: Int = BODIAN_PLAYLIST_MAX_PAGES,
): BodianPlaylistSongsResult {
    val candidates = (listOf(preferredSource) + sourceOrder).filter { it > 0 }.distinct()
    var effectiveSource = preferredSource
    var firstPage: JsonObject? = null
    var firstRawRows: List<JsonObject> = emptyList()
    var lastError: Exception? = null

    for (source in candidates) {
        try {
            val page = api.get(
                path = "service/playlist/$rawId/musicList",
                params = mapOf("pn" to "1", "rn" to pageSize.toString(), "source" to source.toString()),
                auth = auth,
            )
            val rows = page.bodianArray("list", "musicList")
            if (firstPage == null) {
                firstPage = page
                effectiveSource = source
            }
            if (rows.isNotEmpty() || (page.bodianInt("total") ?: 0) > 0) {
                firstPage = page
                firstRawRows = rows
                effectiveSource = source
                break
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (apiError: BodianApiException) {
            if (apiError.signedOut) throw apiError
            lastError = apiError
        } catch (error: Exception) {
            if (firstPage == null && source == candidates.last()) throw error
            lastError = error
        }
    }

    val page1 = firstPage ?: throw (lastError ?: CatalogLoadException("波点歌单歌曲读取失败"))
    if (firstRawRows.isEmpty()) {
        return BodianPlaylistSongsResult(emptyList(), effectiveSource, page1.bodianInt("total"))
    }

    val songs = ArrayList<Song>(maxOf(firstRawRows.size, (page1.bodianInt("total") ?: 0).coerceAtMost(maxPages * pageSize)))
    firstRawRows.mapNotNullTo(songs, ::parseBodianSong)
    var previousIds = bodianRowIds(firstRawRows)
    var reportedTotal = page1.bodianInt("total")?.takeIf { it > 0 }

    suspend fun fetchPageWithRetry(pn: Int): JsonObject {
        var attempt = 0
        while (true) {
            try {
                return api.get(
                    path = "service/playlist/$rawId/musicList",
                    params = mapOf("pn" to pn.toString(), "rn" to pageSize.toString(), "source" to effectiveSource.toString()),
                    auth = auth,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (apiError: BodianApiException) {
                if (apiError.signedOut || attempt >= 1) throw apiError
                attempt++
                delay(180L)
            } catch (error: Exception) {
                if (attempt >= 1) throw error
                attempt++
                delay(180L)
            }
        }
    }

    if (!shouldContinueBodianPlaylistPagination(1, pageSize, firstRawRows.size, reportedTotal, emptyList(), previousIds, maxPages)) {
        return BodianPlaylistSongsResult(songs, effectiveSource, reportedTotal)
    }

    var nextPage = 2
    if (reportedTotal != null) {
        val expectedPages = ((reportedTotal + pageSize - 1) / pageSize).coerceIn(1, maxPages)
        var stopped = false
        while (nextPage <= expectedPages && !stopped) {
            val batchEnd = minOf(expectedPages, nextPage + BODIAN_PLAYLIST_PARALLEL_BATCH - 1)
            val pages = coroutineScope {
                (nextPage..batchEnd).map { pn ->
                    async { pn to fetchPageWithRetry(pn) }
                }.awaitAll()
            }
            for ((pn, page) in pages) {
                val rawRows = page.bodianArray("list", "musicList")
                val pageIds = bodianRowIds(rawRows)
                if (rawRows.isEmpty() || (previousIds.isNotEmpty() && pageIds == previousIds)) {
                    stopped = true
                    break
                }
                rawRows.mapNotNullTo(songs, ::parseBodianSong)
                previousIds = pageIds
                page.bodianInt("total")?.takeIf { it > 0 }?.let { reportedTotal = maxOf(reportedTotal ?: 0, it) }
                if (pn >= maxPages) {
                    stopped = true
                    break
                }
            }
            nextPage = batchEnd + 1
        }
        // If the server grew past `expectedPages` (or reported a slightly low total) and the last page was full,
        // walk any trailing pages sequentially until empty or partial.
        if (!stopped && nextPage <= maxPages && previousIds.size >= pageSize) {
            while (nextPage <= maxPages) {
                val page = fetchPageWithRetry(nextPage)
                val rawRows = page.bodianArray("list", "musicList")
                val pageIds = bodianRowIds(rawRows)
                if (rawRows.isEmpty() || (previousIds.isNotEmpty() && pageIds == previousIds)) break
                rawRows.mapNotNullTo(songs, ::parseBodianSong)
                val pageTotal = page.bodianInt("total")?.takeIf { it > 0 } ?: reportedTotal
                val continueMore = shouldContinueBodianPlaylistPagination(
                    pageNum = nextPage,
                    pageSize = pageSize,
                    rawBatchSize = rawRows.size,
                    totalCount = pageTotal,
                    previousPageIds = previousIds,
                    currentPageIds = pageIds,
                    maxPages = maxPages,
                )
                previousIds = pageIds
                if (!continueMore) break
                nextPage++
            }
        }
    } else {
        while (nextPage <= maxPages) {
            val page = fetchPageWithRetry(nextPage)
            val rawRows = page.bodianArray("list", "musicList")
            val pageIds = bodianRowIds(rawRows)
            if (rawRows.isEmpty() || (previousIds.isNotEmpty() && pageIds == previousIds)) break
            rawRows.mapNotNullTo(songs, ::parseBodianSong)
            val pageTotal = page.bodianInt("total")?.takeIf { it > 0 }
            if (pageTotal != null) reportedTotal = maxOf(reportedTotal ?: 0, pageTotal)
            val continueMore = shouldContinueBodianPlaylistPagination(
                pageNum = nextPage,
                pageSize = pageSize,
                rawBatchSize = rawRows.size,
                totalCount = pageTotal,
                previousPageIds = previousIds,
                currentPageIds = pageIds,
                maxPages = maxPages,
            )
            previousIds = pageIds
            if (!continueMore) break
            nextPage++
        }
    }

    return BodianPlaylistSongsResult(songs, effectiveSource, reportedTotal)
}

internal fun parseBodianPlaylist(
    wire: JsonObject,
    forcedSource: Int? = null,
    owned: Boolean = false,
    favorite: Boolean = false,
    publicCatalog: Boolean = false,
): PlatformPlaylist? {
    val rawId = wire.bodianLong("id", "playlistId", "playListId")?.takeIf { it > 0L }?.toString() ?: return null
    val name = wire.bodianText("name", "title").ifBlank { if (favorite) "我喜欢的音乐" else return null }
    val sourceType = forcedSource
        ?: wire.bodianInt("sourceType", "source")
        ?: if (owned || favorite) BODIAN_SOURCE_OWN else BODIAN_SOURCE_OTHERS
    val trackCount = wire.bodianInt(
        "musicCount", "musicCnt", "musicnum", "musicNum", "songCount", "songNum",
        "total", "count", "music_count", "song_count", "trackCount",
    ) ?: 0
    val rawPic = wire.bodianText("pic", "cover", "img").ifBlank {
        (wire["musicPics"] as? JsonArray)
            ?.firstNotNullOfOrNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank) }
            .orEmpty()
    }
    val artwork = bodianArtworkUrl(rawPic)
    val creator = wire.bodianText("creatorName", "creator_name", "uname", "userName")
    val description = wire.bodianText("description", "desc", "info")
    val creatorId = wire.bodianLong("creatorId", "creator_id")?.takeIf { it > 0L }?.toString().orEmpty()
    val data = buildMap {
        put(BODIAN_PLAYLIST_RAW_ID_KEY, rawId)
        put(BODIAN_PLAYLIST_SOURCE_KEY, sourceType.toString())
        if (description.isNotBlank()) put(BODIAN_PLAYLIST_DESC_KEY, description)
        if (rawPic.isNotBlank()) put(BODIAN_PLAYLIST_PIC_KEY, rawPic)
        if (creatorId.isNotBlank()) put("creator_id", creatorId)
        if (publicCatalog) put(BODIAN_PUBLIC_PLAYLIST_KEY, "true")
    }
    return PlatformPlaylist(
        source = MusicSource.BODIAN,
        id = bodianPlaylistId(sourceType, rawId),
        name = name,
        trackCount = trackCount,
        artworkUrl = artwork,
        writable = owned && !publicCatalog,
        platformData = data,
        owned = owned && !publicCatalog,
        creatorName = creator,
        favorite = favorite && !publicCatalog,
    )
}

internal fun parseBodianComment(wire: JsonObject): NeteaseSongComment? {
    val idLong = wire.bodianLong("id", "commentId") ?: return null
    val content = wire.bodianText("content")
    if (content.isBlank()) return null
    val userObj = wire.bodianObj("userInfo")
    val uid = wire.bodianLong("uid") ?: userObj?.bodianLong("id") ?: 0L
    val nickname = wire.bodianText("nickname")
        .ifBlank { userObj?.bodianText("nickname").orEmpty() }
        .ifBlank { "波点乐迷" }
    val avatar = bodianArtworkUrl(
        wire.bodianText("headImg").ifBlank { userObj?.bodianText("headImg").orEmpty() },
    )
    val likedCount = wire.bodianLong("likeCount", "like_count") ?: 0L
    val liked = wire.bodianBool("like", "liked") == true
    val replyCount = wire.bodianLong("replyCount", "reply_count") ?: 0L
    val location = listOf(wire.bodianText("ipProvince"), wire.bodianText("ipCity"))
        .filter(String::isNotBlank)
        .distinct()
        .joinToString(" ")
        .takeIf(String::isNotBlank)
    val timeMs = parseBodianCommentTime(wire)
    return NeteaseSongComment(
        id = idLong,
        content = content,
        user = NeteaseCommentUser(id = uid, nickname = nickname, avatarUrl = avatar),
        likedCount = likedCount,
        liked = liked,
        time = timeMs,
        location = location,
        replyCount = replyCount,
        opaqueId = idLong.toString(),
    )
}

private val BODIAN_SHANGHAI_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
private val BODIAN_COMMENT_TIME_FORMATTERS: List<DateTimeFormatter> = listOf(
    DateTimeFormatter.ofPattern("yy-MM-dd HH:mm"),
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"),
)

private fun parseBodianCommentTime(wire: JsonObject): Long {
    val numeric = wire.bodianLong("timestamp", "time")
    if (numeric != null && numeric > 0L) return if (numeric < 1_000_000_000_000L) numeric * 1000L else numeric
    val publish = wire.bodianText("publishTime")
    if (publish.isNotBlank()) {
        for (formatter in BODIAN_COMMENT_TIME_FORMATTERS) {
            runCatching {
                LocalDateTime.parse(publish, formatter)
                    .atZone(BODIAN_SHANGHAI_ZONE).toInstant().toEpochMilli()
            }.getOrNull()?.let { return it }
        }
    }
    val create = wire.bodianText("createTime")
    if (create.isNotBlank()) {
        runCatching {
            LocalDate.parse(create).atStartOfDay(BODIAN_SHANGHAI_ZONE).toInstant().toEpochMilli()
        }.getOrNull()?.let { return it }
    }
    return Instant.now().toEpochMilli()
}

/**
 * Bodian stores collected albums (`sourceType == 6`) alongside collected playlists (`sourceType == 4`)
 * inside `service/collect/4/list` under `data.playLists[]`.
 */
internal fun extractBodianCollectedAlbums(rows: List<JsonObject>): List<CatalogAlbum> =
    rows.filter { it.bodianInt("sourceType", "source") == BODIAN_SOURCE_ALBUM }
        .mapNotNull(::parseBodianAlbum)

/**
 * Extracts Bodian "Daily Songs" (`潮趣日推`) tracks from `service/home/aiPlaylistDetail?index=0`
 * (primary `musicList`) or `service/home/module?moduleId=1` (`songList[id=0].songs`).
 */
internal fun parseBodianDailySongsPayload(data: JsonObject): List<Song> {
    val direct = data.bodianArray("musicList", "list", "songs").mapNotNull(::parseBodianSong)
    if (direct.isNotEmpty()) return direct
    val songLists = data.bodianArray("songList")
    val dailyBlock = songLists.firstOrNull { it.bodianInt("id") == 0 }
        ?: songLists.firstOrNull { it.bodianText("title").contains("日推") }
        ?: songLists.firstOrNull()
    return dailyBlock?.bodianArray("songs", "musicList", "list")?.mapNotNull(::parseBodianSong).orEmpty()
}

private val BODIAN_KUWO_TAG = Regex("""\[kuwo:([0-7]+)(?:][^\]]*)?]""")
private val BODIAN_WORD_TAG = Regex("""<(-?\d+),(-?\d+)>""")
private val BODIAN_LRC_LINE = Regex("""^\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?](.*)$""")

internal data class BodianDecodedLyrics(
    val plainLrc: String,
    val wordTimedKrc: String? = null,
)

internal fun decodeBodianLyricsPayload(rawBody: String, json: Json): BodianDecodedLyrics? {
    val decoded = decodeBodianLyricResponse(rawBody, json) ?: return null
    val plain = decoded
        .replace(BODIAN_WORD_TAG, "")
        .replace(BODIAN_KUWO_TAG, "")
        .trim()
        .takeIf(String::isNotBlank) ?: return null
    val krc = if (BODIAN_WORD_TAG.containsMatchIn(decoded)) {
        convertBodianLrcxToKrc(decoded)
    } else null
    return BodianDecodedLyrics(plainLrc = plain, wordTimedKrc = krc)
}

internal fun convertBodianLrcxToKrc(content: String): String? {
    val tagMatch = BODIAN_KUWO_TAG.find(content)
    val factors = tagMatch?.groupValues?.get(1)?.toIntOrNull(8) ?: 11
    val startFactor = factors / 10
    val durationFactor = factors % 10
    if (startFactor <= 0 || durationFactor <= 0) return null

    data class TimedRow(val startMs: Long, val krcBody: String, val maxEndOffsetMs: Long)
    val rows = mutableListOf<TimedRow>()
    var offsetHeader: String? = null
    for (rawLine in content.lineSequence()) {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty() || BODIAN_KUWO_TAG.matches(trimmed)) continue
        if (trimmed.startsWith("[offset:", ignoreCase = true) && trimmed.endsWith("]")) {
            offsetHeader = trimmed
            continue
        }
        val lineMatch = BODIAN_LRC_LINE.matchEntire(trimmed) ?: continue
        val minutes = lineMatch.groupValues[1].toLongOrNull() ?: continue
        val seconds = lineMatch.groupValues[2].toLongOrNull() ?: continue
        val fracRaw = lineMatch.groupValues[3]
        val millis = when (fracRaw.length) {
            0 -> 0L
            1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
            2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
            else -> fracRaw.take(3).toLongOrNull() ?: 0L
        }
        val lineStartMs = minutes * 60_000L + seconds * 1_000L + millis
        val body = lineMatch.groupValues[4]
        if (!BODIAN_WORD_TAG.containsMatchIn(body)) continue
        var maxEnd = 0L
        val krcBody = BODIAN_WORD_TAG.replace(body) { match ->
            val a = match.groupValues[1].toLongOrNull() ?: 0L
            val b = match.groupValues[2].toLongOrNull() ?: 0L
            val start = kotlin.math.abs((a + b) / (2L * startFactor))
            val duration = kotlin.math.abs((a - b) / (2L * durationFactor))
            if (start + duration > maxEnd) maxEnd = start + duration
            "<$start,$duration,0>"
        }
        rows += TimedRow(lineStartMs, krcBody, maxEnd)
    }
    if (rows.isEmpty()) return null
    val out = StringBuilder()
    offsetHeader?.let { out.append(it).append('\n') }
    rows.forEachIndexed { index, row ->
        val nextStart = rows.getOrNull(index + 1)?.startMs
        val fallbackDuration = if (nextStart != null && nextStart > row.startMs) nextStart - row.startMs else 5_000L
        val lineDuration = maxOf(row.maxEndOffsetMs, 1L).takeIf { row.maxEndOffsetMs > 0L } ?: fallbackDuration
        out.append('[').append(row.startMs).append(',').append(lineDuration).append(']').append(row.krcBody).append('\n')
    }
    return out.toString().trim().takeIf(String::isNotBlank)
}

internal fun decodeBodianLyricResponse(rawBody: String, json: Json): String? {
    val root = runCatching { json.parseToJsonElement(rawBody) as? JsonObject }.getOrNull() ?: return null
    val data = root.bodianObj("data") ?: root
    val encoded = data.bodianText("content")
    if (encoded.isBlank()) return null
    val decoded = runCatching {
        String(Base64.getMimeDecoder().decode(encoded), Charsets.UTF_8)
    }.getOrNull()?.trim().orEmpty()
    return decoded.takeIf(String::isNotBlank)
}

/** Confirms Bodian daily check-in only when HTTP 200 and API code == 200. */
internal fun classifyBodianDailyCheckInResponse(httpOk: Boolean, root: JsonObject?): Boolean =
    httpOk && root?.bodianLong("code") == 200L

@Singleton
internal class BodianApiClient @Inject constructor(
    private val client: OkHttpClient,
    private val json: Json,
) {
    private val fallbackDeviceId = generateBodianDeviceId()

    private val writeClient: OkHttpClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .build()
    }

    suspend fun get(
        path: String,
        params: Map<String, String> = emptyMap(),
        auth: BodianAuth? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        deviceIdOverride: String? = null,
    ): JsonObject = execute(
        method = "GET",
        path = path,
        params = params,
        body = null,
        auth = auth,
        extraHeaders = extraHeaders,
        deviceIdOverride = deviceIdOverride,
        write = false,
    )

    suspend fun getRawRoot(
        path: String,
        params: Map<String, String> = emptyMap(),
        auth: BodianAuth? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        deviceIdOverride: String? = null,
    ): Pair<Boolean, JsonObject?> = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val devId = deviceIdOverride?.takeIf(String::isNotBlank) ?: auth?.devId?.takeIf(String::isNotBlank) ?: fallbackDeviceId
        val url = buildUrl(path, params, auth)
        val request = Request.Builder()
            .url(url)
            .get()
            .applyBodianHeaders(devId, auth, extraHeaders)
            .build()
        writeClient.newCall(request).readCancellable { response ->
            val raw = response.body?.string().orEmpty()
            val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            response.isSuccessful to root
        }
    }

    suspend fun post(
        path: String,
        body: JsonObject,
        auth: BodianAuth? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        deviceIdOverride: String? = null,
    ): JsonObject = execute(
        method = "POST",
        path = path,
        params = emptyMap(),
        body = body,
        auth = auth,
        extraHeaders = extraHeaders,
        deviceIdOverride = deviceIdOverride,
        write = true,
    )

    suspend fun put(
        path: String,
        body: JsonObject,
        auth: BodianAuth? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JsonObject = execute(
        method = "PUT",
        path = path,
        params = emptyMap(),
        body = body,
        auth = auth,
        extraHeaders = extraHeaders,
        deviceIdOverride = null,
        write = true,
    )

    suspend fun delete(
        path: String,
        body: JsonObject,
        auth: BodianAuth? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JsonObject = execute(
        method = "DELETE",
        path = path,
        params = emptyMap(),
        body = body,
        auth = auth,
        extraHeaders = extraHeaders,
        deviceIdOverride = null,
        write = true,
    )

    private suspend fun execute(
        method: String,
        path: String,
        params: Map<String, String>,
        body: JsonObject?,
        auth: BodianAuth?,
        extraHeaders: Map<String, String>,
        deviceIdOverride: String?,
        write: Boolean,
    ): JsonObject = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        val devId = deviceIdOverride?.takeIf(String::isNotBlank) ?: auth?.devId?.takeIf(String::isNotBlank) ?: fallbackDeviceId
        val url = buildUrl(path, params, auth)
        val requestBody = body?.toString()?.toRequestBody(JSON_MEDIA_TYPE)
        val builder = Request.Builder()
            .url(url)
            .applyBodianHeaders(devId, auth, extraHeaders)
        when (method) {
            "GET" -> builder.get()
            "POST" -> builder.post(requestBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
            "PUT" -> builder.put(requestBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
            "DELETE" -> builder.delete(requestBody ?: "{}".toRequestBody(JSON_MEDIA_TYPE))
            else -> error("Unsupported method $method")
        }
        val activeClient = if (write) writeClient else client
        val (httpCode, rawBody) = try {
            activeClient.newCall(builder.build()).readCancellable { response ->
                response.code to response.body?.string().orEmpty()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            throw CatalogLoadException("波点音乐网络连接失败，请稍后重试", error)
        }
        if (httpCode !in 200..299) {
            throw CatalogLoadException("波点音乐接口响应异常（HTTP $httpCode）")
        }
        val root = runCatching { json.parseToJsonElement(rawBody) as? JsonObject }.getOrNull()
            ?: throw CatalogLoadException("波点音乐返回数据格式异常")
        val code = root.bodianLong("code")
        if (code != null && code != 200L) {
            val serverMsg = root.bodianText("msg", "message")
            val uiMsg = when {
                code in BODIAN_SIGNED_OUT_CODES -> "波点音乐登录状态已失效，请重新扫码登录"
                code in BODIAN_UNAVAILABLE_CODES -> serverMsg.ifBlank { "波点音乐暂无法提供该内容" }
                else -> serverMsg.ifBlank { "波点音乐请求失败（$code）" }
            }
            throw BodianApiException(code = code, message = uiMsg)
        }
        val dataObj = root["data"] as? JsonObject
        if (code == null && dataObj == null) {
            val serverMsg = root.bodianText("msg", "message", "error")
            throw CatalogLoadException(serverMsg.ifBlank { "波点音乐返回数据不完整，请稍后重试" })
        }
        dataObj ?: JsonObject(emptyMap())
    }

    private fun buildUrl(path: String, params: Map<String, String>, auth: BodianAuth?): HttpUrl {
        val cleanPath = path.trimStart('/')
        return "$BODIAN_API_BASE$cleanPath".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) ->
                if (key.isNotBlank()) addQueryParameter(key, value)
            }
            if (auth != null && auth.isValid) {
                if ("uid" !in params) addQueryParameter("uid", auth.uid)
                if ("token" !in params) addQueryParameter("token", auth.token)
            }
        }.build()
    }

    private fun Request.Builder.applyBodianHeaders(
        devId: String,
        auth: BodianAuth?,
        extraHeaders: Map<String, String>,
    ): Request.Builder {
        header("User-Agent", BODIAN_USER_AGENT)
        header("Accept", "application/json")
        header("plat", "win")
        header("channel", "W1")
        header("ver", "1.1.7")
        header("svrver", "13")
        header("api-ver", "application/json")
        header("brand", "Windows")
        header("net", "wifi")
        header("devid", devId)
        header("qimei36", devId)
        if (auth != null && auth.isValid) {
            header("uid", auth.uid)
            header("token", auth.token)
        }
        extraHeaders.forEach { (key, value) -> header(key, value) }
        return this
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
