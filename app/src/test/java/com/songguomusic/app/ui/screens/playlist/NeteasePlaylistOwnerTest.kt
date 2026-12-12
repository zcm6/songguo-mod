package com.songguomusic.app.ui.screens.playlist

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.NeteaseFavoriteIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeteasePlaylistOwnerTest {
    private val cached = Song(9001, "Track", "Artist", "Album", 0, 0, null, 0, 0,
        source = MusicSource.NETEASE, remoteId = "42")
    private val owner = NeteasePlaylistOwner("7")

    @Test fun cachedRowsUseConfirmedServiceMembershipForTheDisplayedOwner() {
        val index = NeteaseFavoriteIndex()
        val account = index.selectAccount(7L)
        val lookup = { id: Long, expected: String -> index.confirmedLiked(id, expected.toLong()) }
        assertNull(owner.favorite(cached, lookup))
        val read = requireNotNull(index.beginRead(account))
        assertTrue(index.acceptRead(read, setOf(42L), 1L))
        index.endRead(read)
        val pending = requireNotNull(index.beginMutation(account, 42L, false))
        assertEquals(false, index.lookup(42L))
        assertEquals(true, owner.favorite(cached, lookup))
        assertEquals(false, owner.favorite(cached.copy(remoteId = null), lookup))
        assertEquals(true, owner.favorite(cached.copy(remoteId = null, id = 42L), lookup))
        assertNull(owner.favorite(cached.copy(remoteId = "invalid"), lookup))
        assertNull(owner.favorite(cached.copy(source = MusicSource.QQ), lookup))
        assertNull(NeteasePlaylistOwner("8").favorite(cached, lookup))
        assertTrue(index.finishMutation(pending, success = true, nowMs = 2L))
        assertEquals(false, owner.favorite(cached, lookup))
    }

    @Test fun frozenPickerRequiresItsOriginalAccountVisitAndLiveSession() {
        val picked = NeteasePlaylistSelection(listOf(cached), owner, batch = false)
        val rows = listOf(cached.copy(id = 42, remoteId = null))
        val replacement = NeteasePlaylistOwner("8")
        val returned = NeteasePlaylistOwner("7")
        assertTrue(owner.isCurrent(owner, 7L))
        assertTrue(picked.isDisplayed(owner, rows))
        assertFalse(owner.isCurrent(owner, null))
        assertFalse(owner.isCurrent(owner, 8L))
        assertFalse(owner.isCurrent(replacement, 7L))
        assertFalse(owner.isCurrent(returned, 7L))
        assertFalse(picked.isDisplayed(null, rows))
        assertFalse(picked.isDisplayed(replacement, rows))
        assertFalse(picked.isDisplayed(returned, rows))
        assertFalse(picked.isDisplayed(owner, listOf(cached.copy(remoteId = "84"))))
    }

    @Test fun batchPickerRequiresAllSelectedServiceIdsInTheDisplayedPlaylist() {
        val second = cached.copy(id = 8001, remoteId = "84")
        val rows = listOf(second.copy(id = 84, remoteId = null), cached.copy(id = 42, remoteId = null))
        val selected = NeteasePlaylistSelection(listOf(cached, second), owner, batch = true)
        assertTrue(selected.isDisplayed(owner, rows))
        assertFalse(selected.isDisplayed(owner, rows.drop(1)))
        assertFalse(selected.isDisplayed(owner, listOf(second.copy(source = MusicSource.QQ), cached)))
        assertFalse(NeteasePlaylistSelection(listOf(cached.copy(remoteId = "invalid")), owner, batch = false)
            .isDisplayed(owner, listOf(cached.copy(remoteId = null))))
    }
}
