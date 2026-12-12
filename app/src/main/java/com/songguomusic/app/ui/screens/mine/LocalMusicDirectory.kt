package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.data.db.PlaylistSongEntity
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import com.songguomusic.app.ui.screens.library.localCatalogAlbums
import com.songguomusic.app.ui.screens.library.localCatalogArtists

/** All local groups refer to the same successful MediaStore read. */
internal class LocalMusicDirectory(val songs: List<Song>) {
    val songIds = songs.asSequence().filter(Song::isLocal).mapTo(HashSet(songs.size), Song::id)
    val albums = localCatalogAlbums(songs).map { it.libraryItem() }
    val artists = localCatalogArtists(songs).map { it.libraryItem() }
    val itemsByKey = buildMap {
        albums.forEach { put(it.stableKey, it) }
        artists.forEach { put(it.stableKey, it) }
    }
}

internal enum class LocalMusicReadStatus { LOADING, READY, PERMISSION_REQUIRED, UNAVAILABLE }

internal data class LocalMusicReadState(
    val status: LocalMusicReadStatus = LocalMusicReadStatus.LOADING,
    val directory: LocalMusicDirectory? = null,
)

internal data class LocalPlaylistCounts(val directory: LocalMusicDirectory, val counts: Map<Long, Int>)

/** A missing file stays in Room and can return if its volume is mounted again. */
internal fun readableLocalPlaylistCounts(
    songIds: Set<Long>, favorites: Set<Long>, memberships: List<PlaylistSongEntity>,
): Map<Long, Int> = buildMap {
    put(FAVORITES_PLAYLIST_ID, favorites.count(songIds::contains))
    for (entry in memberships) {
        if (entry.songId in songIds) put(entry.playlistId, getOrDefault(entry.playlistId, 0) + 1)
    }
}
