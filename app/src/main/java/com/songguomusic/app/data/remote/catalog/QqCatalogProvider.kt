package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogAlbumDetail
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogArtistDetail
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.SongCatalogReferences
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.qqMusicMid as qqMid
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.readQqSongIdentifiers
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QqMusicuRejected
import com.songguomusic.app.data.remote.qqMusicuData
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Public QQ Music metadata only. Song playback and membership checks stay in the player. */
@Singleton
class QqCatalogProvider @Inject constructor(private val http: CatalogHttp) : CatalogProvider {
    override val source = MusicSource.QQ

    override suspend fun searchArtists(query: String, offset: Int, limit: Int): CatalogPage<CatalogArtist> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList(), total = 0)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        val data = request("music.search.SearchCgiService", "DoSearchForQQMusicMobile", buildJsonObject {
            put("query", keyword)
            put("num_per_page", size)
            put("page_num", start.toLong() / size + 1L)
            put("search_type", 1)
        }, search = true)
        return parseQqArtistSearchPage(data, start, size)
    }

    override suspend fun searchAlbums(query: String, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList(), total = 0)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        val data = request("music.search.SearchCgiService", "DoSearchForQQMusicMobile", buildJsonObject {
            put("query", keyword)
            put("num_per_page", size)
            put("page_num", start.toLong() / size + 1L)
            put("search_type", 2)
        }, search = true)
        return parseQqAlbumSearchPage(data, start, size)
    }

    suspend fun searchPlaylists(query: String, offset: Int, limit: Int): CatalogPage<PlatformPlaylist> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList(), total = 0)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        val root = postEnvelope(
            module = "music.search.SearchCgiService",
            method = "DoSearchForQQMusicMobile",
            param = buildJsonObject {
                put("search_type", 3)
                put("query", keyword)
                put("page_num", start.toLong() / size + 1)
                put("num_per_page", size)
            },
            comm = qqCatalogComm(search = true),
            publicAppRequest = false,
        )
        return parseQqPublicPlaylistSearch(root, start, size)
    }

    suspend fun publicPlaylist(id: String): Pair<PlatformPlaylist, List<Song>> {
        val playlistId = qqPublicPlaylistId(id) ?: throw CatalogLoadException("缺少有效的 QQ 音乐公开歌单编号")
        val document = http.get(
            url = "$QQ_PUBLIC_PLAYLIST_DOCUMENT&disstid=$playlistId",
            referer = "https://y.qq.com/",
            headers = mapOf("User-Agent" to QQ_CATALOG_USER_AGENT),
        )
        return readQqPublicPlaylist(playlistId, document) { start, size ->
            postEnvelope(
                module = "music.srfDissInfo.DissInfo",
                method = "CgiGetDiss",
                param = buildJsonObject {
                    put("disstid", playlistId)
                    put("dirid", 0)
                    put("song_begin", start)
                    put("song_num", size)
                    put("onlysonglist", start != 0)
                    put("orderlist", true)
                    put("userinfo", true)
                    put("tag", true)
                },
                comm = qqCatalogComm(),
                publicAppRequest = false,
            ).also { qqCatalogResponseData(it) }
        }
    }

    override suspend fun getArtist(artist: CatalogArtist): CatalogArtistDetail {
        requireArtist(artist)
        return parseQqArtistDetail(artistData(artist, 0, 1), artist)
    }

    override suspend fun getArtistSongs(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<Song> {
        requireArtist(artist)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        val data = artistData(artist, start, size)
        parseQqArtistDetail(data, artist) // Do not accept a different/default singer from the server.
        return parseQqCatalogSongPage(data, "songlist", "total_song", start, size)
    }

    override suspend fun getArtistAlbums(
        artist: CatalogArtist,
        offset: Int,
        limit: Int,
    ): CatalogPage<CatalogAlbum> {
        requireArtist(artist)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        val data = request("music.musichallAlbum.AlbumListServer", "GetAlbumList", buildJsonObject {
            put("singerMid", artist.id)
            put("order", 0) // Official newest-first order, not popularity order.
            put("begin", start)
            put("num", size)
            put("songNumTag", 1)
        })
        val rows = data.qqArray("albumList") ?: throw qqInvalidCatalog()
        val albums = rows.mapNotNull { (it as? JsonObject)?.let { item -> parseQqCatalogAlbum(item, listOf(artist)) } }
        qqRequireParsedRows(rows, albums)
        return qqCatalogPage(albums.distinctBy { it.stableKey }, start, rows.size, size, data.qqCount("total"))
    }

    override suspend fun getAlbum(album: CatalogAlbum): CatalogAlbumDetail = coroutineScope {
        requireAlbum(album)
        // Numeric legacy references first resolve their canonical MID from the album itself.
        // MID references can load metadata and tracks concurrently without an extra request.
        val tracks = if (qqMid(album.id) != null) async { getAlbumSongs(album, 0, 100) } else null
        val (parsed, description) = albumMetadata(album)
        val page = tracks?.await() ?: getAlbumSongs(parsed, 0, 100)
        CatalogAlbumDetail(
            album = parsed.copy(songCount = page.total ?: parsed.songCount),
            songs = page,
            description = description,
        )
    }

    override suspend fun getAlbumSongs(album: CatalogAlbum, offset: Int, limit: Int): CatalogPage<Song> {
        requireAlbum(album)
        val target = if (qqMid(album.id) != null) album else albumMetadata(album).first
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 100)
        val data = request("music.musichallAlbum.AlbumSongList", "GetAlbumSongList", buildJsonObject {
            put("albumMid", target.id)
            target.secondaryId?.toLongOrNull()?.takeIf { it > 0 }?.let { put("albumID", it) }
            put("begin", start)
            put("num", size)
            put("order", 2) // Album track order, including multi-disc order supplied by QQ.
        })
        data.qqText("albumMid")?.takeIf { it != target.id }?.let { throw qqInvalidCatalog() }
        return parseQqCatalogSongPage(data, "songList", "totalNum", start, size)
    }

    override suspend fun resolveSongReferences(song: Song): SongCatalogReferences {
        if (song.source != source) throw CatalogLoadException("这首歌曲不属于 QQ 音乐")
        val existingArtists = song.catalogArtists.filter { it.source == source && qqMid(it.id) != null }
        val existingAlbum = song.catalogAlbum?.takeIf { it.source == source && qqAlbumIdentity(it.id) != null }
        if (existingArtists.isNotEmpty() && existingAlbum != null) {
            return SongCatalogReferences(existingArtists, existingAlbum)
        }
        val identifiers = song.qqSongIdentifiers()
        if (identifiers.mid == null && identifiers.id == null) {
            if (existingArtists.isNotEmpty() || existingAlbum != null) return SongCatalogReferences(existingArtists, existingAlbum)
            throw CatalogLoadException("这首 QQ 音乐歌曲缺少平台标识，暂时无法查看歌手或专辑")
        }
        val parsed = trackDetail(song, identifiers)
        return SongCatalogReferences(parsed.catalogArtists.ifEmpty { existingArtists }, parsed.catalogAlbum ?: existingAlbum)
    }

    internal suspend fun playbackMetadata(song: Song): Song {
        val hasPlaybackFields = song.qqTrackMid != null && song.qqFileMid != null && song.durationMs > 0
        // A nonzero type on a playlist row can identify the directory entry rather than the recording.
        val listedType = song.platformData["songtype"]?.toIntOrNull() ?: 0
        if (hasPlaybackFields && listedType == 0 && song.qqPlaybackPayFlag() != null) return song
        val detail = try {
            trackDetail(song)
        } catch (failure: CatalogLoadException) {
            if (hasPlaybackFields) return song
            throw failure
        }
        if (hasPlaybackFields) {
            // trackDetail checked the recording IDs. Keep the selected file, duration and queue key.
            val price = detail.platformData["pay_play"]
            val type = detail.platformData["songtype"]
            if (price == null && type == null) return song
            return song.copy(platformData = song.platformData.toMutableMap().apply {
                detail.platformData["songid"]?.let { put("songid", it) }
                if (price != null) put("pay_play", price)
                if (type != null) put("songtype", type)
            })
        }
        // Keep the queue and favorites keys, including numeric IDs from older playlists.
        return song.copy(
            platformData = song.platformData + detail.platformData,
            durationMs = detail.durationMs.takeIf { it > 0 } ?: song.durationMs,
        )
    }

    /** Public track metadata only. Account writes can request a missing MID or number here. */
    internal suspend fun resolveSongIdentifiers(song: Song): QqSongIdentifiers =
        resolveSongIdentifiers(song, publicAppRequest = false)

    internal suspend fun resolveSongIdentifiers(song: Song, publicAppRequest: Boolean): QqSongIdentifiers {
        val known = song.qqSongIdentifiers()
        if (known.id != null && known.mid != null) return known
        return trackDetail(song, known, publicAppRequest).qqSongIdentifiers()
    }

    internal suspend fun playlistWriteMetadata(song: Song): Song = trackDetail(song)

    private suspend fun trackDetail(
        song: Song,
        known: QqSongIdentifiers = song.qqSongIdentifiers(),
        publicAppRequest: Boolean = false,
    ): Song {
        if (known.mid == null && known.id == null) throw qqInvalidCatalog()
        val data = request("music.pf_song_detail_svr", "get_song_detail_yqq", buildJsonObject {
            if (known.mid != null) put("song_mid", known.mid) else put("song_id", requireNotNull(known.id).toLong())
            put("song_type", song.platformData["songtype"]?.toIntOrNull() ?: 0)
        }, publicAppRequest = publicAppRequest)
        if (data.qqObj("track_info") == null) throw qqInvalidCatalog()
        val parsed = parseQqCatalogSong(data) ?: throw qqInvalidCatalog()
        val received = parsed.qqSongIdentifiers()
        // The queried identifier must be echoed. Any additional identifier present on both sides must agree.
        if (!known.matches(received) || (known.mid != null && received.mid != known.mid)) throw qqInvalidCatalog()
        return parsed
    }

    private suspend fun artistData(artist: CatalogArtist, offset: Int, limit: Int): JsonObject =
        request("music.web_singer_info_svr", "get_singer_detail_info", buildJsonObject {
            put("sort", 5)
            put("singermid", artist.id)
            put("sin", offset)
            put("num", limit)
        })

    private suspend fun albumMetadata(album: CatalogAlbum): Pair<CatalogAlbum, String> {
        val mid = qqMid(album.id)
        val data = request("music.musichallAlbum.AlbumInfoServer", "GetAlbumDetail", buildJsonObject {
            if (mid != null) put("albumMid", mid) else put("albumID", album.id.toLong())
        })
        val info = data.qqObj("basicInfo") ?: throw qqInvalidCatalog()
        val artists = data.qqObj("singer")?.qqArray("singerList").orEmpty()
            .mapNotNull { (it as? JsonObject)?.let(::parseQqCatalogArtist) }
        val parsed = parseQqCatalogAlbum(info, artists) ?: throw qqInvalidCatalog()
        if (qqMid(parsed.id) == null ||
            (mid != null && parsed.id != mid) ||
            (mid == null && parsed.secondaryId?.toLongOrNull() != album.id.toLongOrNull())
        ) throw qqInvalidCatalog()
        return parsed to qqCatalogText(info.qqText("desc").orEmpty())
    }

    private suspend fun request(
        module: String, method: String, param: JsonObject, search: Boolean = false, publicAppRequest: Boolean = false,
    ): JsonObject = qqCatalogResponseData(postEnvelope(module, method, param, qqCatalogComm(search), publicAppRequest))

    private fun qqCatalogComm(search: Boolean = false): JsonObject = buildJsonObject {
        put("ct", if (search) 19 else 24)
        put("cv", if (search) 1859 else 0)
        put("uin", 0)
    }

    internal suspend fun requestEnvelope(module: String, method: String, param: JsonObject, comm: JsonObject): JsonObject =
        postEnvelope(module, method, param, comm, publicAppRequest = true).also { qqCatalogResponseData(it) }

    private suspend fun postEnvelope(
        module: String, method: String, param: JsonObject, comm: JsonObject, publicAppRequest: Boolean,
    ): JsonObject = http.postJson(
        url = QQ_CATALOG_URL,
        payload = buildJsonObject {
            put("comm", comm)
            put("req", buildJsonObject {
                put("module", module)
                put("method", method)
                put("param", param)
            })
        },
        referer = if (publicAppRequest) null else "https://y.qq.com/",
        headers = if (publicAppRequest) QQ_PUBLIC_APP_HEADERS else mapOf("User-Agent" to QQ_CATALOG_USER_AGENT),
    )

    private fun requireArtist(artist: CatalogArtist) {
        if (artist.source != source || qqMid(artist.id) == null) throw CatalogLoadException("缺少有效的 QQ 音乐歌手标识")
    }

    private fun requireAlbum(album: CatalogAlbum) {
        if (album.source != source || qqAlbumIdentity(album.id) == null) throw CatalogLoadException("缺少有效的 QQ 音乐专辑标识")
    }
}

internal val Song.qqTrackMid: String?
    get() = qqSongIdentifiers().mid

// Older cached rows filled a missing file MID with the song MID. Only QQ can confirm that pair.
private const val QQ_EXPLICIT_FILE_MID = "qq_explicit_file_mid"
internal val Song.qqFileMid: String?
    get() = qqMid(platformData["media_mid"])?.takeIf { it != qqTrackMid || platformData[QQ_EXPLICIT_FILE_MID] == "1" }

// QQ exposes separate prices for playback and download. Only the playback flag belongs on a song badge.
private fun qqPayPlayFlag(field: (String) -> String?): Boolean? {
    for (name in listOf("pay_play", "payplay")) {
        when (field(name)?.trim()?.lowercase()) {
            "1", "true" -> return true
            "0", "false" -> return false
        }
    }
    return null
}

internal fun JsonObject.qqPayPlayFlag(): Boolean? =
    qqObj("pay")?.let { pay -> qqPayPlayFlag(pay::qqText) } ?: qqPayPlayFlag(this::qqText)

internal fun Song.qqPlaybackPayFlag(): Boolean? = if (source == MusicSource.QQ) qqPayPlayFlag(platformData::get) else null

internal fun Song.qqHasPlaybackPayFlag(): Boolean = qqPlaybackPayFlag() == true

internal fun JsonObject.qqWrapperMatchesTrack(track: QqSongIdentifiers): Boolean {
    var declaresTrack = false
    val wrapper = readQqSongIdentifiers(null) { key ->
        if (key in this) declaresTrack = true
        qqTrackField(key)
    }
    return !declaresTrack || track.matches(wrapper)
}

/** Song metadata shared by QQ playlists, search, album and artist tracks. */
internal fun parseQqCatalogSong(raw: JsonObject): Song? {
    val layers = generateSequence(raw) { row ->
        row.qqObj("songInfo") ?: row.qqObj("track_info") ?: row.qqObj("Track") ?: row.qqObj("musicData") ?: row.qqObj("data")
    }.toList()
    val item = layers.last()
    val identifiers = readQqSongIdentifiers(null, item::qqTrackField)
    val (numericId, mid) = identifiers
    val remoteId = mid ?: numericId ?: return null
    val title = qqCatalogText(item.qqFirstText("name", "songname", "title").orEmpty())
    if (title.isBlank()) return null
    val artists = item.qqArray("singer").orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseQqCatalogArtist) }
        .distinctBy { it.stableKey }
    val displayArtists = item.qqArray("singer").orEmpty().mapNotNull { (it as? JsonObject)?.qqFirstText("name", "singerName", "title") }
    val artistName = qqCatalogText(displayArtists.joinToString("/").ifBlank {
        item.qqFirstText("singername", "singer").orEmpty()
    })
    val nestedAlbum = item.qqObj("album")
    val albumMid = nestedAlbum?.qqFirstMid("mid", "albumMid") ?: item.qqFirstMid("albummid", "diskid")
    val albumNumericId = nestedAlbum?.qqPositiveId("id", "albumID") ?: item.qqPositiveId("albumid", "albumID")
    val albumName = qqCatalogText(nestedAlbum?.qqFirstText("name", "title", "albumName")
        ?: item.qqFirstText("albumname", "diskname").orEmpty())
    val album = (albumMid ?: albumNumericId)?.let {
        CatalogAlbum(
            source = MusicSource.QQ, id = it, name = albumName, artistName = artistName,
            artworkUrl = (nestedAlbum?.qqText("pmid") ?: albumMid)?.let(::qqAlbumArtwork),
            secondaryId = albumNumericId, releaseDate = nestedAlbum?.qqFirstText("time_public", "publishDate"),
            artists = artists,
        )
    }
    val file = item.qqObj("file")
    val mediaMid = file?.qqFirstMid("media_mid", "mediaMid") ?: item.qqFirstMid("strMediaMid", "media_mid", "mediaMid")
    // The legacy directory wrapper's type describes its row format. The track's own type
    // is available beside file on the newer track schema.
    val songType = item.qqCount("songtype") ?: item.qqCount("song_type")
        ?: if (file != null) item.qqCount("type") else null
    val seconds = item.qqPositiveId("interval", "playtime")?.toLongOrNull() ?: 0L
    val payPlay = layers.asReversed().asSequence()
        .takeWhile { it === item || it.qqWrapperMatchesTrack(identifiers) }
        .firstNotNullOfOrNull { it.qqPayPlayFlag() }
    return Song(
        id = numericId?.toLongOrNull() ?: qqStableId("QQ:$remoteId"),
        title = title, artist = artistName, album = albumName,
        albumId = albumNumericId?.toLongOrNull() ?: qqStableId("QQ_ALBUM:${albumMid.orEmpty()}"),
        durationMs = seconds.coerceAtMost(Long.MAX_VALUE / 1_000L) * 1_000L,
        path = null, dateAddedSec = 0L, track = item.qqCount("index_album") ?: 0,
        source = MusicSource.QQ, remoteId = remoteId, remoteArtworkUrl = album?.artworkUrl,
        platformData = buildMap {
            mid?.let { put("songmid", it) }
            numericId?.let { put("songid", it) }
            mediaMid?.let {
                put("media_mid", it)
                if (it == mid) put(QQ_EXPLICIT_FILE_MID, "1")
            }
            songType?.let { put("songtype", it.toString()) }
            albumMid?.let { put("album_mid", it) }
            albumNumericId?.let { put("album_id", it) }
            payPlay?.let { put("pay_play", if (it) "1" else "0") }
        },
        catalogArtists = artists, catalogAlbum = album,
    )
}

internal fun parseQqCatalogArtist(item: JsonObject): CatalogArtist? {
    val mid = qqMid(item.qqFirstText("singerMID", "singerMid", "mid")) ?: return null
    val name = qqCatalogText(item.qqFirstText("singerName", "name", "title").orEmpty())
    if (name.isBlank()) return null
    val image = item.qqFirstText("singerPic", "pic", "picurl")?.let(::qqHttpsUrl)
        ?: qqArtistArtwork(item.qqText("pmid") ?: mid)
    return CatalogArtist(
        MusicSource.QQ, mid, name, image, item.qqPositiveId("singerID", "singerId", "id"),
        songCount = item.qqCount("songNum"), albumCount = item.qqCount("albumNum"),
        aliases = listOfNotNull(item.qqFirstText("transName", "other_name")?.let(::qqCatalogText)?.takeIf { it != name && it.isNotBlank() }),
    )
}

internal fun parseQqCatalogAlbum(item: JsonObject, artists: List<CatalogArtist> = emptyList()): CatalogAlbum? {
    val mid = qqMid(item.qqFirstText("albumMid", "albumMID", "albummid", "mid"))
    val numericId = item.qqPositiveId("albumID", "albumid", "id")
    val id = mid ?: numericId ?: return null
    val name = qqCatalogText(item.qqFirstText("albumName", "albumname", "name", "title").orEmpty())
    if (name.isBlank()) return null
    return CatalogAlbum(
        source = MusicSource.QQ, id = id, name = name,
        artistName = qqCatalogText(item.qqFirstText("singerName", "singername", "singer").orEmpty())
            .ifBlank { artists.joinToString("/") { it.name } },
        artworkUrl = (item.qqText("pmid") ?: mid)?.let(::qqAlbumArtwork)
            ?: item.qqFirstText("pic", "picurl")?.let(::qqHttpsUrl),
        secondaryId = numericId,
        releaseDate = item.qqFirstText("publishDate", "publish_date", "time_public"),
        songCount = item.qqCount("totalNum") ?: item.qqCount("songNum") ?: item.qqCount("song_num"), artists = artists,
    )
}

internal fun parseQqArtistDetail(data: JsonObject, requested: CatalogArtist): CatalogArtistDetail {
    val info = data.qqObj("singer_info")?.let(::parseQqCatalogArtist) ?: throw qqInvalidCatalog()
    if (info.id != requested.id) throw qqInvalidCatalog()
    return CatalogArtistDetail(
        info.copy(
            artworkUrl = requested.artworkUrl ?: info.artworkUrl,
            songCount = data.qqCount("total_song") ?: requested.songCount,
            albumCount = data.qqCount("total_album") ?: requested.albumCount,
            aliases = (info.aliases + requested.aliases).distinct(),
        ),
        description = qqCatalogText(data.qqText("singer_brief").orEmpty()),
    )
}

internal fun parseQqArtistSearchPage(data: JsonObject, offset: Int, limit: Int): CatalogPage<CatalogArtist> {
    val body = data.qqObj("body") ?: throw qqInvalidCatalog()
    val rows = body.qqArray("singer")
        ?: body.qqObj("singer")?.qqArray("list")
        ?: throw qqInvalidCatalog()
    val size = limit.coerceIn(1, 100)
    val start = offset.coerceAtLeast(0)
    val selected = rows.drop(start % size)
    val artists = selected.mapNotNull { (it as? JsonObject)?.let(::parseQqCatalogArtist) }
    qqRequireParsedRows(selected, artists)
    return qqNumberedSearchPage(artists.distinctBy(CatalogArtist::stableKey), start, size, rows.size, data.qqObj("meta"))
}

internal fun parseQqAlbumSearchPage(data: JsonObject, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
    val body = data.qqObj("body") ?: throw qqInvalidCatalog()
    val rows = body.qqArray("item_album")
        ?: body.qqObj("album")?.qqArray("list")
        ?: throw qqInvalidCatalog()
    val size = limit.coerceIn(1, 100)
    val start = offset.coerceAtLeast(0)
    val selected = rows.drop(start % size)
    val albums = selected.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val artists = (item.qqArray("singerList") ?: item.qqArray("singer_list") ?: item.qqArray("singer"))
            .orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseQqCatalogArtist) }
            .ifEmpty {
                // Search can flatten the singer's genuine MID/name beside albumMID.
                val mid = qqMid(item.qqFirstText("singerMID", "singerMid"))
                val name = item.qqFirstText("singerName", "singername", "singer")?.let(::qqCatalogText)
                if (mid != null && !name.isNullOrBlank()) listOf(CatalogArtist(MusicSource.QQ, mid, name,
                    artworkUrl = qqArtistArtwork(mid), secondaryId = item.qqPositiveId("singerID", "singerId", "singer_id")))
                else emptyList()
            }.distinctBy(CatalogArtist::stableKey)
        parseQqCatalogAlbum(item, artists)
    }
    qqRequireParsedRows(selected, albums)
    return qqNumberedSearchPage(albums.distinctBy(CatalogAlbum::stableKey), start, size, rows.size, data.qqObj("meta"))
}

/** QQ search accepts page numbers. Short or partially hidden results still occupy their requested window. */
internal fun <T> qqNumberedSearchPage(
    items: List<T>, offset: Int, limit: Int, rawCount: Int, meta: JsonObject?,
): CatalogPage<T> {
    val total = meta?.qqSearchCount("sum")
    val nextPage = meta?.qqSearchNextPage()
    val pageStart = (offset - offset % limit).toLong()
    val boundary = pageStart + limit
    if (rawCount > limit || (rawCount > 0 && total != null && pageStart + rawCount > total)) throw qqInvalidCatalog()
    if (rawCount == 0 && nextPage != -1 && (total?.let { offset < it } ?: ((nextPage ?: 0) > 0))) throw qqInvalidCatalog()

    val more = if (nextPage == -1) false else total?.let { boundary < it } ?: nextPage?.let { it > 0 } ?: (rawCount == limit)
    if (!more) return CatalogPage(items, total = total)
    if (nextPage == 0 || rawCount == 0) throw qqInvalidCatalog()
    val next = nextPage?.let { (it - 1L) * limit } ?: boundary
    if (next <= offset || next > Int.MAX_VALUE || (total != null && next >= total)) throw qqInvalidCatalog()
    return CatalogPage(items, next.toInt(), total)
}

internal fun JsonObject.qqSearchCount(field: String): Int? {
    if (field !in this) return null
    return qqText(field)?.toIntOrNull()?.takeIf { it >= 0 } ?: throw qqInvalidCatalog()
}

private fun JsonObject.qqSearchNextPage(): Int? {
    if ("nextpage" !in this) return null
    return qqText("nextpage")?.toIntOrNull()?.takeIf { it >= -1 } ?: throw qqInvalidCatalog()
}

internal fun parseQqCatalogSongPage(
    data: JsonObject,
    listKey: String,
    totalKey: String,
    offset: Int,
    limit: Int,
): CatalogPage<Song> {
    val rows = data.qqArray(listKey) ?: throw qqInvalidCatalog()
    val songs = rows.mapNotNull { (it as? JsonObject)?.let(::parseQqCatalogSong) }
    qqRequireParsedRows(rows, songs)
    // Keep album order and distinct track versions; repeated rows still consume server positions.
    return qqCatalogPage(songs.distinctBy(Song::platformRowKey), offset, rows.size, limit, data.qqCount(totalKey))
}

internal fun qqCatalogResponseData(root: JsonObject): JsonObject = try {
    qqMusicuData(root)
} catch (rejected: QqMusicuRejected) {
    throw CatalogLoadException("QQ 音乐暂未开放这项资料，请稍后重试", rejected)
} catch (_: IllegalStateException) {
    throw qqInvalidCatalog()
}

internal fun <T> qqCatalogPage(items: List<T>, offset: Int, consumed: Int, limit: Int, total: Int?): CatalogPage<T> {
    val next = offset.toLong() + consumed
    val hasMore = consumed > 0 && next <= Int.MAX_VALUE &&
        (total?.let { next < it } ?: (consumed >= limit))
    return CatalogPage(items, next.toInt().takeIf { hasMore }, total)
}

private fun qqRequireParsedRows(rows: List<*>, parsed: List<*>) {
    if (rows.isNotEmpty() && parsed.isEmpty()) throw qqInvalidCatalog()
}

private fun JsonObject.qqTrackField(key: String) = (this[key] as? JsonPrimitive)
    ?.takeIf { it.isString || it.longOrNull != null }?.contentOrNull
internal fun JsonObject.qqObj(key: String) = this[key] as? JsonObject
internal fun JsonObject.qqArray(key: String) = this[key] as? JsonArray
internal fun JsonObject.qqText(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.qqFirstMid(vararg keys: String) = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull?.let(::qqMid)
}
private fun JsonObject.qqFirstText(vararg keys: String) = keys.firstNotNullOfOrNull { qqText(it)?.trim()?.takeIf(String::isNotEmpty) }
private fun JsonObject.qqPositiveId(vararg keys: String) = keys.firstNotNullOfOrNull {
    qqText(it)?.toLongOrNull()?.takeIf { id -> id > 0 }?.toString()
}
private fun JsonObject.qqCount(key: String) = qqText(key)?.toIntOrNull()?.takeIf { it >= 0 }
private fun qqAlbumIdentity(value: String?): String? = qqMid(value)
    ?: value?.toLongOrNull()?.takeIf { it > 0 }?.toString()
private fun qqImageId(value: String) = value.takeIf { it.isNotBlank() && it.length <= 96 && it.all { char -> char.isLetterOrDigit() || char == '_' } }
private fun qqArtistArtwork(mid: String) = qqImageId(mid)?.let { "https://y.gtimg.cn/music/photo_new/T001R500x500M000$it.jpg" }
private fun qqAlbumArtwork(mid: String) = qqImageId(mid)?.let { "https://y.gtimg.cn/music/photo_new/T002R500x500M000$it.jpg" }
internal fun qqHttpsUrl(value: String): String? = when {
    value.startsWith("https://") -> value
    value.startsWith("http://") -> "https://${value.removePrefix("http://")}"
    value.startsWith("//") -> "https:$value"
    else -> null
}
private val QQ_EM_TAG_REGEX = Regex("(?i)</?em(?:\\s[^>]*)?>")

internal fun qqCatalogText(value: String): String = value
    .replace(QQ_EM_TAG_REGEX, "")
    .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ").replace("&amp;", "&").trim()
private fun qqStableId(value: String): Long {
    val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    var id = 0L
    for (index in 0 until 8) id = (id shl 8) or (bytes[index].toLong() and 0xff)
    return id and Long.MAX_VALUE
}
private fun qqInvalidCatalog() = CatalogLoadException("QQ 音乐返回的资料不完整，请稍后重试")
private val QQ_PUBLIC_APP_HEADERS = mapOf("User-Agent" to "SongguoMusic/${BuildConfig.VERSION_NAME}")
private const val QQ_PUBLIC_PLAYLIST_DOCUMENT = "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg" +
    "?format=json&outCharset=utf-8&type=1&json=1&utf8=1&onlysong=0&new_format=1"
private const val QQ_CATALOG_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"
private const val QQ_CATALOG_USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
