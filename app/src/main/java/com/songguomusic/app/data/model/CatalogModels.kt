package com.songguomusic.app.data.model

import kotlinx.serialization.Serializable

/** Platform identities, not display-name matches. QQ uses MID; Netease/Kugou use numeric IDs. */
@Serializable
data class CatalogArtist(
    val source: MusicSource,
    val id: String,
    val name: String,
    val artworkUrl: String? = null,
    val secondaryId: String? = null,
    val songCount: Int? = null,
    val albumCount: Int? = null,
    val aliases: List<String> = emptyList(),
) {
    val stableKey: String get() = "artist:${source.name}:$id"
}

@Serializable
data class CatalogAlbum(
    val source: MusicSource,
    val id: String,
    val name: String,
    val artistName: String = "",
    val artworkUrl: String? = null,
    val secondaryId: String? = null,
    val releaseDate: String? = null,
    val songCount: Int? = null,
    val artists: List<CatalogArtist> = emptyList(),
) {
    val stableKey: String get() = "album:${source.name}:$id"
}

@Serializable
data class CatalogPage<T>(
    val items: List<T>,
    val nextOffset: Int? = null,
    val total: Int? = null,
    val stalledReason: String? = null,
    /** Server rows consumed before filtering and deduplication, when available. */
    val rawItemCount: Int? = null,
    /** A short page alone does not prove that pagination has ended. */
    val paginationExplicitlyEnded: Boolean = false,
) {
    val hasMore: Boolean get() = nextOffset != null
}

@Serializable
data class CatalogArtistDetail(
    val artist: CatalogArtist,
    val description: String = "",
)

@Serializable
data class CatalogAlbumDetail(
    val album: CatalogAlbum,
    val songs: CatalogPage<Song>,
    val description: String = "",
)

data class SongCatalogReferences(
    val artists: List<CatalogArtist> = emptyList(),
    val album: CatalogAlbum? = null,
    /** False when only a verified subset is available; do not silently pick the first collaborator. */
    val artistsComplete: Boolean = true,
)

val MusicSource.supportsArtistSearch: Boolean
    get() = this == MusicSource.NETEASE || this == MusicSource.QQ || this == MusicSource.KUGOU ||
        this == MusicSource.QISHUI || this == MusicSource.BODIAN

val MusicSource.supportsAlbumSearch: Boolean get() = supportsArtistSearch

val MusicSource.supportsArtistCatalog: Boolean get() = supportsArtistSearch
val MusicSource.supportsAlbumCatalog: Boolean get() = supportsAlbumSearch
