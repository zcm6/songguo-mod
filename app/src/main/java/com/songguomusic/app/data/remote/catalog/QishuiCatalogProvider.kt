package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogAlbumDetail
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogArtistDetail
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.SongCatalogReferences
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.qishuiAccountSong
import com.songguomusic.app.data.remote.qishuiAccountUrl
import com.songguomusic.app.data.remote.qishuiArtwork
import com.songguomusic.app.data.remote.qishuiBusinessSuccess
import com.songguomusic.app.data.remote.qishuiReleaseDate
import com.songguomusic.app.util.SuspendingLruCache
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

/** An independent set of native keyword-search cursors for each search screen. */
class QishuiCatalogSearch @Inject constructor(private val http: CatalogHttp) {
    private val artists = QishuiPublicSearch(
        http = http,
        type = "artist",
        label = "歌手",
        idOf = CatalogArtist::id,
        parse = JsonObject::artist,
        suggestFallback = ::suggestArtists,
    )
    private val albums = QishuiPublicSearch(
        http = http,
        type = "album",
        label = "专辑",
        idOf = CatalogAlbum::id,
        parse = JsonObject::album,
        suggestFallback = ::suggestAlbums,
    )

    internal suspend fun searchArtists(query: String, offset: Int, limit: Int) = artists.search(query, offset, limit)
    internal suspend fun searchAlbums(query: String, offset: Int, limit: Int) = albums.search(query, offset, limit)

    private suspend fun suggestArtists(query: String, searchId: String, limit: Int): List<CatalogArtist> {
        val entities = http.qishuiSugEntities(query, searchId)
        val directIds = entities
            .filter { it.contentType == "artist" && isQishuiCatalogId(it.entityId) }
            .map { it.entityId }
            .distinct()
            .take(minOf(limit, MAX_SUG_HYDRATE))
        val direct = hydrateConcurrently(directIds) { id ->
            val root = readAnonymousCatalog(qishuiAccountUrl("/luna/pc/artists/$id", emptyMap()))
            root.obj("artist_info")?.artist()?.takeIf { it.id == id }
        }
        if (direct.isNotEmpty()) return direct
        val trackIds = entities
            .filter { it.contentType == "track" && isQishuiCatalogId(it.entityId) }
            .map { it.entityId }
            .distinct()
            .take(3)
        val keyword = query.trim()
        val fromTracks = hydrateConcurrently(trackIds) { id ->
            val credits = readSeoTrackCredits(id)
            credits.artists.filter { artist ->
                artist.name.contains(keyword, ignoreCase = true) ||
                    artist.aliases.any { it.contains(keyword, ignoreCase = true) }
            }
        }.flatten().distinctBy(CatalogArtist::id).take(minOf(limit, MAX_SUG_HYDRATE))
        return fromTracks
    }

    private suspend fun suggestAlbums(query: String, searchId: String, limit: Int): List<CatalogAlbum> {
        val entities = http.qishuiSugEntities(query, searchId)
        val directIds = entities
            .filter { it.contentType == "album" && isQishuiCatalogId(it.entityId) }
            .map { it.entityId }
            .distinct()
            .take(minOf(limit, MAX_SUG_HYDRATE))
        val direct = hydrateConcurrently(directIds) { id ->
            val root = readAnonymousCatalog(qishuiAccountUrl("/luna/pc/albums/$id", mapOf("ignore_tracks" to "true")))
            root.obj("album_info")?.album()?.takeIf { it.id == id }
        }
        val artistId = entities
            .firstOrNull { it.contentType == "artist" && isQishuiCatalogId(it.entityId) }
            ?.entityId
        val fromArtist = if (artistId != null && direct.size < 3) {
            try {
                val root = readAnonymousCatalog(
                    qishuiAccountUrl("/luna/pc/artists/$artistId/albums", mapOf("cursor" to "", "count" to "20")),
                )
                root.artistPage("albums", null, JsonObject::album).items.take(limit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        val combined = (fromArtist + direct).distinctBy(CatalogAlbum::id).take(limit)
        if (combined.isNotEmpty()) return combined

        val trackIds = entities
            .filter { it.contentType == "track" && isQishuiCatalogId(it.entityId) }
            .map { it.entityId }
            .distinct()
            .take(4)
        val keyword = query.trim()
        val matchingAlbums = hydrateConcurrently(trackIds) { id ->
            val credits = readSeoTrackCredits(id)
            val album = credits.album ?: return@hydrateConcurrently null
            val matches = album.name.contains(keyword, ignoreCase = true) ||
                album.artistName.contains(keyword, ignoreCase = true) ||
                credits.artists.any { it.name.contains(keyword, ignoreCase = true) }
            album.takeIf { matches }
        }.distinctBy(CatalogAlbum::id).take(minOf(limit, MAX_SUG_HYDRATE))
        return matchingAlbums
    }

    private suspend fun readAnonymousCatalog(url: HttpUrl): JsonObject {
        val root = http.getAnonymousDirectory(url)
        qishuiBusinessSuccess(root)
        check(root.obj("extra")?.count("empty_search") != 1)
        return root
    }

    private suspend fun readSeoTrackCredits(trackId: String): SongCatalogReferences {
        val url = "https://beta-luna.douyin.com/luna/h5/seo_track".toHttpUrl().newBuilder()
            .addQueryParameter("track_id", trackId)
            .addQueryParameter("id", trackId)
            .build()
        val track = readAnonymousCatalog(url).obj("seo_track")?.obj("track")
            ?: return SongCatalogReferences()
        if (track.nativeId() != trackId) return SongCatalogReferences()
        val credits = track["artists"] as? JsonArray
        val artists = credits.orEmpty().mapNotNull { (it as? JsonObject)?.artist() }
        return SongCatalogReferences(
            artists = artists.distinctBy(CatalogArtist::id),
            album = track.obj("album")?.album(),
            artistsComplete = credits != null && credits.size == artists.size,
        )
    }

    private suspend fun <T : Any> hydrateConcurrently(
        ids: List<String>,
        load: suspend (String) -> T?,
    ): List<T> = coroutineScope {
        ids.map { id ->
            async {
                try {
                    load(id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        }.awaitAll().filterNotNull()
    }

    private companion object {
        const val MAX_SUG_HYDRATE = 8
    }
}

internal data class QishuiCreditMatches(val artists: List<CatalogArtist> = emptyList(), val albums: List<CatalogAlbum> = emptyList())

/** Public recording credits, artist directories and album track lists from Qishui. */
@Singleton
class QishuiCatalogProvider @Inject constructor(private val http: CatalogHttp) : CatalogProvider {
    override val source = MusicSource.QISHUI
    private val tracks = SuspendingLruCache<Pair<String, String>, ArtistPage<Song>>(96, 180_000L)
    private val albums = SuspendingLruCache<Pair<String, String>, ArtistPage<CatalogAlbum>>(64, 180_000L)

    private val keywords = QishuiCatalogSearch(http)
    private val recordingCredits = LinkedHashMap<String, SongCatalogReferences>(32, 0.75f, true)

    private fun rememberCredits(trackId: String, credits: SongCatalogReferences) {
        if (credits.artists.isEmpty() && credits.album == null) return
        synchronized(recordingCredits) {
            recordingCredits[trackId] = credits
            if (recordingCredits.size > 128) recordingCredits.remove(recordingCredits.keys.first())
        }
    }

    private fun rememberPublicSongs(songs: List<Song>) {
        for (song in songs) song.remoteId?.let { rememberCredits(it, song.knownCatalogReferences()) }
    }

    /** Only metadata previously returned with an identified public recording participates. */
    internal fun matchingSongCredits(query: String): QishuiCreditMatches {
        val keyword = query.trim().takeIf(String::isNotEmpty) ?: return QishuiCreditMatches()
        fun matches(name: String) = name.contains(keyword, ignoreCase = true)
        val credits = synchronized(recordingCredits) { recordingCredits.values.toList().asReversed() }
        return QishuiCreditMatches(
            credits.flatMap { it.artists }.filter { matches(it.name) || it.aliases.any(::matches) }.distinctBy(CatalogArtist::id),
            credits.mapNotNull { it.album }.filter { matches(it.name) }.distinctBy(CatalogAlbum::id),
        )
    }

    override suspend fun searchArtists(query: String, offset: Int, limit: Int): CatalogPage<CatalogArtist> =
        keywords.searchArtists(query, offset, limit)

    override suspend fun searchAlbums(query: String, offset: Int, limit: Int): CatalogPage<CatalogAlbum> =
        keywords.searchAlbums(query, offset, limit)

    override suspend fun resolveSongReferences(song: Song): SongCatalogReferences {
        val id = catalogId(song.source, song.remoteId)
        val url = "https://beta-luna.douyin.com/luna/h5/seo_track".toHttpUrl().newBuilder()
            .addQueryParameter("track_id", id).addQueryParameter("id", id).build()
        // The public page also contains related recordings. Only the requested recording owns these credits.
        val track = read(url).obj("seo_track")?.obj("track")
        if (track == null || track.nativeId() != id) throw CatalogLoadException("汽水音乐未返回这首歌曲的署名资料")
        val credits = track["artists"] as? JsonArray
        val artists = credits.orEmpty().mapNotNull { (it as? JsonObject)?.artist() }
        return SongCatalogReferences(
            artists = artists.distinctBy(CatalogArtist::id),
            album = track.obj("album")?.album(),
            artistsComplete = credits != null && credits.size == artists.size,
        ).also { rememberCredits(id, it) }
    }

    override suspend fun getArtist(artist: CatalogArtist): CatalogArtistDetail {
        val id = catalogId(artist.source, artist.id)
        val raw = read(qishuiAccountUrl("/luna/pc/artists/$id", emptyMap())).obj("artist_info")
        val confirmed = raw?.artist()
        if (raw == null || confirmed == null || confirmed.id != id) throw CatalogLoadException("汽水音乐未返回这位歌手的资料")
        return CatalogArtistDetail(confirmed, raw.obj("artist_profile")?.text("intro").orEmpty())
    }

    override suspend fun getArtistSongs(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<Song> =
        artistPage(artist, "tracks", offset, limit, tracks, JsonObject::catalogSong).also { rememberPublicSongs(it.items) }

    override suspend fun getArtistAlbums(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<CatalogAlbum> =
        artistPage(artist, "albums", offset, limit, albums, JsonObject::album)

    /** The platform chooses the native page size and its opaque cursor independently of displayed rows. */
    private suspend fun <T : Any> artistPage(
        artist: CatalogArtist, kind: String, offset: Int, limit: Int,
        cache: SuspendingLruCache<Pair<String, String>, ArtistPage<T>>, parse: (JsonObject) -> T?,
    ): CatalogPage<T> {
        val id = catalogId(artist.source, artist.id)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 50)
        val visited = mutableSetOf<String>()
        var cursor = ""
        var passed = 0L
        var consecutiveEmptyPages = 0
        while (visited.add(cursor)) {
            val key = id to cursor
            suspend fun load(): ArtistPage<T> {
                val parameters = buildMap {
                    put("cursor", cursor)
                    put("count", "50")
                    if (kind == "tracks") put("sort_type", "0")
                }
                val root = read(qishuiAccountUrl("/luna/pc/artists/$id/$kind", parameters))
                val expected = if (kind == "tracks") artist.songCount else artist.albumCount
                return root.artistPage(kind, expected, parse)
            }
            val page = if (start == 0 && cursor.isEmpty()) load().also { first ->
                cache.removeAll { it.first == id }
                cache.put(key, first)
            } else checkNotNull(cache.getOrLoad(key) { load() })
            consecutiveEmptyPages = if (page.items.isEmpty()) consecutiveEmptyPages + 1 else 0
            if (page.next != null && (page.next in visited || consecutiveEmptyPages > MAX_EMPTY_ARTIST_PAGES)) {
                cache.removeAll { it == key }
                throw invalidCatalog()
            }
            val pageEnd = passed + page.items.size
            if (pageEnd > Int.MAX_VALUE) throw invalidCatalog()
            val total = pageEnd.toInt().takeIf { page.next == null }
            if (start < pageEnd) {
                val from = (start - passed).toInt()
                val items = page.items.drop(from).take(size)
                val end = start + items.size
                return CatalogPage(items, end.takeIf { end < pageEnd || page.next != null }, total)
            }
            cursor = page.next ?: return CatalogPage(emptyList(), total = total)
            passed = pageEnd
        }
        throw invalidCatalog()
    }

    override suspend fun getAlbum(album: CatalogAlbum): CatalogAlbumDetail {
        val id = catalogId(album.source, album.id)
        val root = read(qishuiAccountUrl("/luna/pc/albums/$id", mapOf("ignore_tracks" to "false")))
        val raw = root.obj("album_info")
        val confirmed = raw?.album()
        if (raw == null || confirmed == null || confirmed.id != id) throw CatalogLoadException("汽水音乐未返回这张专辑的资料")
        val rows = root["tracks"] as? JsonArray ?: if ("tracks" !in root && confirmed.songCount == 0) JsonArray(emptyList())
            else throw CatalogLoadException("汽水音乐暂未返回这张专辑的曲目")
        val songs = rows.map { (it as? JsonObject)?.catalogSong() ?: throw invalidCatalog() }
        val note = confirmed.songCount?.takeIf { it != songs.size }?.let {
            "平台标注 $it 首，本次返回 ${songs.size} 首曲目"
        }
        rememberPublicSongs(songs)
        return CatalogAlbumDetail(
            confirmed, CatalogPage(songs, total = songs.size),
            listOfNotNull(raw.text("intro"), note).joinToString("\n\n"),
        )
    }

    override suspend fun getAlbumSongs(album: CatalogAlbum, offset: Int, limit: Int): CatalogPage<Song> {
        val songs = getAlbum(album).songs.items
        val start = offset.coerceIn(0, songs.size)
        val items = songs.drop(start).take(limit.coerceIn(1, 50))
        return CatalogPage(items, (start + items.size).takeIf { it < songs.size }, songs.size)
    }

    private suspend fun read(url: HttpUrl): JsonObject {
        val root = http.get(url.toString(), headers = mapOf("User-Agent" to "SongguoMusic", "Accept" to "application/json"))
        try {
            qishuiBusinessSuccess(root)
            check(root.obj("extra")?.count("empty_search") != 1)
        } catch (error: IllegalStateException) {
            throw CatalogLoadException("汽水音乐暂未提供这份公开目录资料", error)
        }
        return root
    }
}

private fun catalogId(source: MusicSource, id: String?): String =
    id?.takeIf { source == MusicSource.QISHUI && isQishuiCatalogId(it) }
        ?: throw CatalogLoadException("缺少有效的汽水音乐目录编号")

private fun invalidCatalog() = CatalogLoadException("汽水音乐返回的目录资料不完整，请刷新后重试")
private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
private fun JsonObject.text(key: String) = this[key].text()
private fun JsonObject.nativeId() = (this["id"] as? JsonPrimitive)?.contentOrNull?.takeIf(::isQishuiCatalogId)
private fun JsonObject.count(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.takeIf { it >= 0 }

private fun JsonObject.artist(): CatalogArtist? {
    val id = nativeId() ?: return null
    val name = text("name") ?: return null
    val aliases = obj("artist_profile")?.get("alias") as? JsonArray
    return CatalogArtist(
        MusicSource.QISHUI, id, name, qishuiArtwork(this["url_avatar"]),
        songCount = count("count_tracks"), albumCount = count("count_albums"),
        aliases = aliases.orEmpty().mapNotNull { it.text() }.distinct(),
    )
}

private fun JsonObject.album(): CatalogAlbum? {
    val id = nativeId() ?: return null
    val name = text("name") ?: return null
    val credits = (this["artists"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    return CatalogAlbum(
        MusicSource.QISHUI, id, name, artistName = credits.mapNotNull { it.text("name") }.distinct().joinToString(" / "),
        artworkUrl = qishuiArtwork(this["url_cover"] ?: this["cover_url"]), releaseDate = qishuiReleaseDate(),
        songCount = count("count_tracks"), artists = credits.mapNotNull { it.artist() }.distinctBy(CatalogArtist::id),
    )
}

private fun JsonObject.catalogSong(): Song? {
    val id = nativeId() ?: return null
    if (text("name") == null) return null
    return qishuiAccountSong(this)?.takeIf { it.remoteId == id }
}

private const val MAX_EMPTY_ARTIST_PAGES = 8
private data class ArtistPage<T>(val items: List<T>, val next: String?)

private fun <T : Any> JsonObject.artistPage(kind: String, expected: Int?, parse: (JsonObject) -> T?): ArtistPage<T> {
    val more = when ((this["has_more"] as? JsonPrimitive)?.contentOrNull) {
        "true" -> true
        "false" -> false
        null -> if ("has_more" in this) throw invalidCatalog() else null
        else -> throw invalidCatalog()
    }
    val rows = this[kind] as? JsonArray ?: if (kind !in this && obj("status_info") != null &&
        more != true && (more == false || expected == 0 || "next_cursor" in this)) JsonArray(emptyList()) else throw invalidCatalog()
    val next = if (more == true) (this["next_cursor"] as? JsonPrimitive)?.let {
        it.contentOrNull?.takeIf { text -> (it.isString || text.all { digit -> digit in '0'..'9' }) &&
            text.isNotBlank() && text.length <= 8192 && text == text.trim() && text.none(Char::isISOControl) }
    } ?: throw invalidCatalog() else null
    return ArtistPage(rows.map { (it as? JsonObject)?.let(parse) ?: throw invalidCatalog() }, next)
}
