package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteaseConfirmedFavoriteTest {
    @Test
    fun playlistUpdatesUseTheServiceIdForOldRowsAndKeepOtherTracks() {
        val stored = Song(9001, "A", "Artist", "Album", 0, 0, null, 0, 0,
            source = MusicSource.NETEASE, remoteId = "42")
        val refreshed = stored.copy(id = 42L)
        val other = stored.copy(id = 42L, remoteId = "73")
        val rows = listOf(stored, other)
        assertEquals(rows, rows.withNeteasePlaylistTrack(42L, refreshed))
        assertEquals(listOf(other), rows.withNeteasePlaylistTrack(42L, null))
        assertEquals(listOf(refreshed, other), listOf(other).withNeteasePlaylistTrack(42L, refreshed))
    }
    @Test
    fun emptyConfirmationNotifiesEvenWhenLikedIdsStayEmpty() {
        val index = NeteaseFavoriteIndex()
        val account = index.selectAccount(7L)
        val revision = index.favoriteRevision.value
        assertNull(index.confirmedLiked(32L, 7L))
        val read = requireNotNull(index.beginRead(account))
        assertTrue(index.acceptRead(read, emptySet(), 1L))
        index.endRead(read)
        assertTrue(index.favoriteRevision.value > revision)
        assertTrue(index.likedIds.value.isEmpty())
        assertEquals(false, index.confirmedLiked(32L, 7L))
    }

    @Test
    fun confirmedLookupRejectsOtherAccountsAndUnconfirmedWrites() {
        val index = NeteaseFavoriteIndex()
        val first = index.selectAccount(7L)
        val change = requireNotNull(index.beginMutation(first, 32L, true))
        assertNull(index.confirmedLiked(32L, 7L))
        assertTrue(index.finishMutation(change, success = true, nowMs = 1L))
        assertEquals(true, index.confirmedLiked(32L, 7L))
        assertNull(index.confirmedLiked(32L, 8L))
        index.selectAccount(8L)
        assertNull(index.confirmedLiked(32L, 7L))
        assertNull(index.confirmedLiked(32L, 8L))
    }
}
