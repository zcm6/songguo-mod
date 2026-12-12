package com.songguomusic.app.ui.screens.mine

import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.db.PlaylistSongEntity
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.LibraryVisit
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalMusicGroupsTest {
    private val local = MusicSource.LOCAL
    private val track = Song(7, "曲目", "歌手", "专辑", 31, 230_000, null, 0, 1)
    private val mine = PlaylistEntity(3, "自建歌单", 0)

    private fun rows(count: Int?, counts: Map<Long, Int>?) = buildUnifiedPlaylistModels(
        count, listOf(mine), counts, null, emptyList(), emptyMap(), emptyMap(),
    )

    @Test
    fun localCollectionOpensTheSameHeartPlaylistAsMyLibrary() {
        val rows = rows(2, mapOf(FAVORITES_PLAYLIST_ID to 1, mine.id to 2))
        assertEquals(setOf("LOCAL:library", "LOCAL:-1", "LOCAL:3"), rows.filter { it.owned }.map { it.stableKey }.toSet())
        val heart = rows.single { it.isCollectedPlaylist() }
        assertEquals(PlaylistDestination.LocalPlaylist(FAVORITES_PLAYLIST_ID), heart.destination)
        assertEquals(1, heart.songCount)
        assertEquals(2, rows.single { it.localEntity == mine }.songCount)
    }

    @Test
    fun countsMatchReadableSongsInTheDetail() {
        val memberships = listOf(PlaylistSongEntity(3, 7, 0), PlaylistSongEntity(3, 8, 0), PlaylistSongEntity(4, 9, 0))
        assertEquals(mapOf(FAVORITES_PLAYLIST_ID to 1, 3L to 1),
            readableLocalPlaylistCounts(setOf(7L), setOf(7L, 9L), memberships))
        assertEquals(mapOf(FAVORITES_PLAYLIST_ID to 0), readableLocalPlaylistCounts(emptySet(), setOf(7L), memberships))
    }

    @Test
    fun unknownCountsAndAConfirmedEmptyLibraryHaveDifferentDescriptions() {
        assertEquals("查看设备音乐", rows(null, null).single { it.destination == PlaylistDestination.LocalLibrary }.descriptionOverride)
        assertEquals("本地收藏", rows(null, null).single { it.isCollectedPlaylist() }.descriptionOverride)
        assertNull(rows(0, emptyMap()).single { it.isCollectedPlaylist() }.descriptionOverride)
    }

    @Test
    fun recentLocalVisitsResolveAgainstTheCurrentScanAndKeepTimeOrder() {
        val directory = LocalMusicDirectory(listOf(track))
        val album = (directory.albums.single().destination as PlaylistDestination.Album).album
        val artist = (directory.artists.single().destination as PlaylistDestination.Artist).artist
        val missing = album.copy(id = "removed")
        val online = CatalogAlbum(MusicSource.NETEASE, album.id, "同编号的在线专辑")
        val visits = listOf(
            LibraryVisit(online.stableKey, online.source, "user", 9, album = online),
            LibraryVisit(missing.stableKey, local, "local", 8, album = missing),
            LibraryVisit(artist.stableKey, local, "local", 7, artist = artist),
            LibraryVisit(album.stableKey, local, "local", 6, album = album.copy(name = "旧名称")),
            LibraryVisit(artist.stableKey, local, "local", 5, artist = artist),
            LibraryVisit("LOCAL:-1", local, "local", 4),
            LibraryVisit("LOCAL:library", local, "local", 3),
        )
        val entries = rows(1, emptyMap())
        assertEquals(listOf(artist.name, "专辑", "我喜欢的音乐", "本地音乐"),
            recentLibraryItems(visits, entries, mapOf(local to "local"), directory).map { it.name })
        assertEquals(listOf("LOCAL:-1", "LOCAL:library"),
            recentLibraryItems(visits, entries, mapOf(local to "local"), null).map { it.stableKey })
        assertEquals(listOf(online.stableKey), recentLibraryItems(visits, entries, mapOf(online.source to "user"), null).map { it.stableKey })
    }
}
