package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogAlbumDetail
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogArtistDetail
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.SongCatalogReferences
import com.songguomusic.app.data.remote.BODIAN_SOURCE_LIKED
import com.songguomusic.app.data.remote.BODIAN_SOURCE_OTHERS
import com.songguomusic.app.data.remote.BODIAN_SOURCE_OWN
import com.songguomusic.app.data.remote.BodianApiClient
import com.songguomusic.app.data.remote.BodianApiException
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.bodianArray
import com.songguomusic.app.data.remote.bodianInt
import com.songguomusic.app.data.remote.bodianObj
import com.songguomusic.app.data.remote.bodianText
import com.songguomusic.app.data.remote.bodianTrackId
import com.songguomusic.app.data.remote.isPositiveDigits
import com.songguomusic.app.data.remote.parseBodianAlbum
import com.songguomusic.app.data.remote.parseBodianArtist
import com.songguomusic.app.data.remote.parseBodianPlaylist
import com.songguomusic.app.data.remote.parseBodianPlaylistId
import com.songguomusic.app.data.remote.parseBodianSong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

@Singleton
class BodianCatalogProvider @Inject internal constructor(
    private val api: BodianApiClient,
) : CatalogProvider {
    override val source = MusicSource.BODIAN

    override suspend fun searchArtists(query: String, offset: Int, limit: Int): CatalogPage<CatalogArtist> {
        val size = limit.coerceIn(1, 50)
        val start = offset.coerceAtLeast(0)
        val pn = start / size
        val data = api.get(
            path = "search/artist/list",
            params = mapOf("keyword" to query.trim(), "pn" to pn.toString(), "rn" to size.toString()),
        )
        val items = data.bodianArray("resultList").mapNotNull(::parseBodianArtist)
        val total = data.bodianInt("total")
        val next = nextOffset(start, size, items.size, total)
        return CatalogPage(items = items, nextOffset = next, total = total)
    }

    override suspend fun searchAlbums(query: String, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
        val size = limit.coerceIn(1, 50)
        val start = offset.coerceAtLeast(0)
        val pn = start / size
        val data = api.get(
            path = "search/album/list",
            params = mapOf("keyword" to query.trim(), "pn" to pn.toString(), "rn" to size.toString()),
        )
        val items = data.bodianArray("resultList").mapNotNull(::parseBodianAlbum)
        val total = data.bodianInt("total")
        val next = nextOffset(start, size, items.size, total)
        return CatalogPage(items = items, nextOffset = next, total = total)
    }

    override suspend fun getArtist(artist: CatalogArtist): CatalogArtistDetail {
        val raw = artist.id.takeIf(String::isPositiveDigits) ?: throw CatalogLoadException("无效的波点歌手编号")
        val data = api.get("service/artist/$raw")
        val info = data.bodianObj("artistInfo") ?: throw CatalogLoadException("波点音乐暂无该歌手资料")
        val parsed = parseBodianArtist(info) ?: throw CatalogLoadException("波点音乐歌手资料解析失败")
        val desc = info.bodianText("desc", "info")
        return CatalogArtistDetail(artist = parsed, description = desc)
    }

    override suspend fun getArtistSongs(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<Song> {
        val raw = artist.id.takeIf(String::isPositiveDigits) ?: throw CatalogLoadException("无效的波点歌手编号")
        val size = limit.coerceIn(1, 50)
        val start = offset.coerceAtLeast(0)
        val pn = (start / size) + 1
        val data = api.get(
            path = "service/artist/music/$raw",
            params = mapOf("pn" to pn.toString(), "rn" to size.toString()),
        )
        val songs = data.bodianArray("resultList", "musicList", "list").mapNotNull(::parseBodianSong)
        val total = data.bodianInt("total")
        return CatalogPage(items = songs, nextOffset = nextOffset(start, size, songs.size, total), total = total)
    }

    override suspend fun getArtistAlbums(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<CatalogAlbum> {
        val raw = artist.id.takeIf(String::isPositiveDigits) ?: throw CatalogLoadException("无效的波点歌手编号")
        val size = limit.coerceIn(1, 50)
        val start = offset.coerceAtLeast(0)
        val pn = (start / size) + 1
        val data = api.get(
            path = "service/artist/album/$raw",
            params = mapOf("pn" to pn.toString(), "rn" to size.toString()),
        )
        val albums = data.bodianArray("resultList", "albumList", "list").mapNotNull(::parseBodianAlbum)
        val total = data.bodianInt("total")
        return CatalogPage(items = albums, nextOffset = nextOffset(start, size, albums.size, total), total = total)
    }

    override suspend fun getAlbum(album: CatalogAlbum): CatalogAlbumDetail {
        val raw = album.id.takeIf(String::isPositiveDigits) ?: throw CatalogLoadException("无效的波点专辑编号")
        val data = api.get("service/album/$raw")
        val info = data.bodianObj("albumInfo") ?: throw CatalogLoadException("波点音乐暂无该专辑资料")
        val parsed = parseBodianAlbum(info) ?: throw CatalogLoadException("波点音乐专辑资料解析失败")
        val songsPage = getAlbumSongs(parsed, offset = 0, limit = 50)
        val desc = info.bodianText("info", "desc", "description")
        return CatalogAlbumDetail(album = parsed, songs = songsPage, description = desc)
    }

    override suspend fun getAlbumSongs(album: CatalogAlbum, offset: Int, limit: Int): CatalogPage<Song> {
        val raw = album.id.takeIf(String::isPositiveDigits) ?: throw CatalogLoadException("无效的波点专辑编号")
        val size = limit.coerceIn(1, 100)
        val start = offset.coerceAtLeast(0)
        val pn = (start / size) + 1
        val data = api.get(
            path = "service/album/music/$raw",
            params = mapOf("pn" to pn.toString(), "rn" to size.toString()),
        )
        val songs = data.bodianArray("resultList", "musicList", "list").mapNotNull(::parseBodianSong)
        val total = data.bodianInt("total")
        return CatalogPage(items = songs, nextOffset = nextOffset(start, size, songs.size, total), total = total)
    }

    override suspend fun resolveSongReferences(song: Song): SongCatalogReferences {
        val rawId = bodianTrackId(song) ?: return SongCatalogReferences()
        val info = api.get("service/music/info", mapOf("musicId" to rawId))
        val parsed = parseBodianSong(info) ?: return SongCatalogReferences()
        return SongCatalogReferences(
            artists = parsed.catalogArtists,
            album = parsed.catalogAlbum,
            artistsComplete = parsed.catalogArtists.isNotEmpty(),
        )
    }

    internal suspend fun searchPlaylists(query: String, offset: Int, limit: Int): CatalogPage<PlatformPlaylist> {
        val size = limit.coerceIn(1, 50)
        val start = offset.coerceAtLeast(0)
        val pn = start / size
        val data = api.get(
            path = "search/playlist/list",
            params = mapOf("keyword" to query.trim(), "pn" to pn.toString(), "rn" to size.toString()),
        )
        val items = data.bodianArray("resultList", "playLists").mapNotNull { wire ->
            parseBodianPlaylist(wire, publicCatalog = true)
        }
        val total = data.bodianInt("total")
        return CatalogPage(items = items, nextOffset = nextOffset(start, size, items.size, total), total = total)
    }

    internal suspend fun publicPlaylist(id: String): Pair<PlatformPlaylist, List<Song>> {
        val parsedId = parseBodianPlaylistId(id) ?: throw CatalogLoadException("缺少有效的波点歌单编号")
        val candidates = listOf(parsedId.sourceType, BODIAN_SOURCE_OTHERS, BODIAN_SOURCE_OWN, BODIAN_SOURCE_LIKED)
            .filter { it > 0 }
            .distinct()
        var info: kotlinx.serialization.json.JsonObject? = null
        var matchedSource = BODIAN_SOURCE_OTHERS
        for (sourceType in candidates) {
            try {
                val resp = api.get("service/playlist/info/${parsedId.rawId}", mapOf("source" to sourceType.toString()))
                if (resp.bodianText("name", "title").isNotBlank()) {
                    info = resp
                    matchedSource = sourceType
                    break
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: BodianApiException) {
                continue
            }
        }
        val resolvedInfo = info ?: throw CatalogLoadException("波点歌单不存在或暂不可查看")
        val songs = buildList {
            for (pn in 1..10) {
                val page = try {
                    api.get(
                        path = "service/playlist/${parsedId.rawId}/musicList",
                        params = mapOf("pn" to pn.toString(), "rn" to "100", "source" to matchedSource.toString()),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (pn == 1) throw error else break
                }
                val batch = page.bodianArray("list", "musicList").mapNotNull(::parseBodianSong)
                if (batch.isEmpty()) break
                addAll(batch)
                val total = page.bodianInt("total") ?: 0
                if ((total > 0 && size >= total) || batch.size < 100 || size >= 500) break
            }
        }
        val playlist = parseBodianPlaylist(
            wire = resolvedInfo,
            forcedSource = if (parsedId.sourceType > 0) parsedId.sourceType else matchedSource,
            publicCatalog = true,
        )?.copy(id = id, trackCount = songs.size)
            ?: throw CatalogLoadException("波点歌单信息解析失败")
        return playlist to songs
    }

    private fun nextOffset(start: Int, size: Int, returned: Int, total: Int?): Int? = when {
        returned <= 0 -> null
        total != null && start + returned < total -> start + size
        total == null && returned >= size -> start + size
        else -> null
    }
}
