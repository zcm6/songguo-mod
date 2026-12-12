package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogAlbumDetail
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogArtistDetail
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.SongCatalogReferences
import java.io.IOException

/** Read-only catalog metadata. Playback and account writes remain in their existing repositories. */
interface CatalogProvider {
    val source: MusicSource
    suspend fun searchArtists(query: String, offset: Int, limit: Int): CatalogPage<CatalogArtist>
    suspend fun searchAlbums(query: String, offset: Int, limit: Int): CatalogPage<CatalogAlbum> =
        throw CatalogLoadException("该音源暂不支持专辑搜索")
    suspend fun getArtist(artist: CatalogArtist): CatalogArtistDetail
    suspend fun getArtistSongs(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<Song>
    suspend fun getArtistAlbums(artist: CatalogArtist, offset: Int, limit: Int): CatalogPage<CatalogAlbum>
    suspend fun getAlbum(album: CatalogAlbum): CatalogAlbumDetail
    suspend fun getAlbumSongs(album: CatalogAlbum, offset: Int, limit: Int): CatalogPage<Song>
    suspend fun resolveSongReferences(song: Song): SongCatalogReferences
}

/** Safe UI message, not raw server payloads or account/session information. */
open class CatalogLoadException(message: String, cause: Throwable? = null) : IOException(message, cause)
