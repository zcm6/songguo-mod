package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.AccountFavoriteSnapshot
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.ui.screens.player.PlayerFavoriteAccount
import com.songguomusic.app.ui.screens.playlist.playlistBatchPlaybackMessage
import com.songguomusic.app.ui.screens.playlist.playlistPlaybackUnavailableReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogQishuiActionsTest {
    private val source = MusicSource.QISHUI
    private val song = Song(999, "曲目", "歌手", "专辑", 555, 0, null, 0, 0, source = source, remoteId = "75123")

    @Test fun creditsComeFromTheNativeRecordingOrAnExplicitReferenceForThatSource() {
        val artist = CatalogArtist(source, "77", "署名歌手")
        val album = CatalogAlbum(source, "88", "署名专辑")
        assertEquals(CatalogSongLinks(true, true), song.catalogSongLinks())
        val legacy = song.copy(remoteId = null)
        assertFalse(legacy.catalogSongLinks().any)
        assertEquals(CatalogSongLinks(true, false), legacy.copy(catalogArtists = listOf(artist)).catalogSongLinks())
        assertEquals(CatalogSongLinks(false, true), legacy.copy(catalogAlbum = album).catalogSongLinks())
        assertFalse(legacy.copy(catalogArtists = listOf(artist.copy(source = MusicSource.QQ)),
            catalogAlbum = album.copy(id = "88/other")).catalogSongLinks().any)
    }

    @Test fun favoritesRequireTheDisplayedOwnerAndCredentialGeneration() {
        val active = PlayerFavoriteAccount("account", "login-a")
        assertTrue(active.matchesCatalogAction(source, "account", "login-a"))
        assertFalse(active.matchesCatalogAction(source, "other", "login-a"))
        assertFalse(active.matchesCatalogAction(source, "account", "login-b"))
        assertFalse(active.matchesCatalogAction(source, "account", null))
        assertFalse(active.matchesCatalogAction(source, null, "login-a"))
        assertFalse(PlayerFavoriteAccount("account").matchesCatalogAction(source, "account", null))
    }

    @Test fun incompleteLoginCanOnlyAcquireAnOwnerInTheDisplayedGeneration() = runBlocking {
        val pending = PlayerFavoriteAccount("", "login-a")
        val confirmed = PlayerFavoriteAccount("account", "login-a")
        assertEquals(confirmed, bindQishuiCatalogAccount(pending, null, "login-a") { confirmed })
        assertEquals(confirmed, bindQishuiCatalogAccount(confirmed, null, "login-a") { error("identity already known") })
        assertNull(bindQishuiCatalogAccount(pending, null, "login-b") { error("stale tap") })
        assertNull(bindQishuiCatalogAccount(pending, "old-owner", "login-a") { error("known owner disappeared") })
        assertNull(bindQishuiCatalogAccount(confirmed, "other", "login-a") { error("wrong owner") })
        assertNull(bindQishuiCatalogAccount(pending, null, "login-a") { confirmed.copy(credentialGeneration = "login-b") })
        assertNull(bindQishuiCatalogAccount(pending, null, "login-a") { null })
        val failure = runCatching { bindQishuiCatalogAccount(pending, null, "login-a") { pending } }.exceptionOrNull()
        assertTrue(failure is CatalogLoadException)
    }

    @Test fun partialFavoriteSnapshotsKeepUnknownSongsUnknown() {
        val snapshot = AccountFavoriteSnapshot("account", FavoriteSnapshot(mapOf("QISHUI:75123" to true, "QISHUI:88" to false)))
        val favorites = CatalogSongFavorites(source, "account", platform = snapshot, credentialGeneration = "login-a")
        assertEquals(true, favorites.lookup(song))
        assertEquals(false, favorites.lookup(song.copy(remoteId = "88")))
        assertNull(favorites.lookup(song.copy(remoteId = "77")))
        assertNull(favorites.copy(owner = "next").lookup(song))
        assertNull(favorites.copy(credentialGeneration = null).lookup(song))
        assertNull(favorites.lookup(song.copy(source = MusicSource.QQ)))
    }

    @Test fun catalogPlaybackPreservesNativeSongsOrderAndSelectedIndexAcrossSources() {
        val second = song.copy(remoteId = "75124", title = "另一首")
        val other = song.copy(source = MusicSource.NETEASE)
        val rows = listOf(song, other, second, song.copy(title = "同一录音"))
        val ordered = listOf(song, other, second)
        assertEquals(CatalogPlaybackSelection(ordered, 0), catalogPlaybackSelection(rows))
        assertEquals(CatalogPlaybackSelection(ordered, 2), catalogPlaybackSelection(rows, selected = second))
        assertEquals(CatalogPlaybackSelection(ordered, 1), catalogPlaybackSelection(rows, selected = other))
        val shuffled = requireNotNull(catalogPlaybackSelection(rows, shuffle = true, random = kotlin.random.Random(17)))
        assertEquals(ordered, shuffled.songs)
        assertTrue(shuffled.startIndex in ordered.indices)
        assertNull(catalogPlaybackSelection(rows, selected = song.copy(remoteId = "77")))
        assertNull(catalogPlaybackSelection(emptyList(), shuffle = true))
    }

    @Test fun playAllReadsEveryNativePageInOrderAndPreservesTheFirstOccurrence() = runBlocking {
        val second = song.copy(remoteId = "75124")
        val third = song.copy(remoteId = "75125")
        val fourth = song.copy(remoteId = "75126")
        val initial = CatalogSectionState(listOf(song, song.copy(title = "初始页重复"), second), nextOffset = 2)
        val offsets = mutableListOf<Int>()
        val rows = completeQishuiPlaybackRows(initial) { offset ->
            offsets += offset
            when (offset) {
                2 -> CatalogPage(listOf(second.copy(title = "分页重复"), third), nextOffset = 4)
                4 -> CatalogPage(listOf(fourth))
                else -> error("意外的分页位置 $offset")
            }
        }
        assertEquals(listOf(2, 4), offsets)
        assertEquals(listOf(song, second, third, fourth), rows)
        assertEquals(listOf(song), completeQishuiPlaybackRows(CatalogSectionState(listOf(song))) { error("专辑已完整") })
    }

    @Test fun playAllDiscardsPartialCollectionsWhenNavigationOrThePageChanges() = runBlocking {
        val initial = CatalogSectionState(listOf(song), nextOffset = 1)
        val offsets = mutableListOf<Int>()
        val cancelled = completeQishuiPlaybackRows(initial) { offset ->
            offsets += offset
            if (offset == 1) CatalogPage(listOf(song.copy(remoteId = "75124")), nextOffset = 2) else null
        }
        assertNull(cancelled)
        assertEquals(listOf(1, 2), offsets)
        for (invalid in listOf(CatalogPage(listOf(song), nextOffset = 1), CatalogPage(emptyList(), nextOffset = 2),
            CatalogPage(listOf(song.copy(source = MusicSource.NETEASE))))) {
            val failure = runCatching { completeQishuiPlaybackRows(initial) { invalid } }.exceptionOrNull()
            assertTrue(failure is CatalogLoadException)
        }
    }

    @Test fun playlistLetsTheResolverDecideValidQishuiRowsAndRejectsConflictingSavedSources() {
        assertNull(playlistPlaybackUnavailableReason(song, "QISHUI:451"))
        assertNull(playlistPlaybackUnavailableReason(song.copy(source = MusicSource.NETEASE), "NETEASE:451"))
        assertTrue(playlistPlaybackUnavailableReason(song.copy(source = MusicSource.NETEASE), "QISHUI:451")
            .orEmpty().contains("来源"))
        assertTrue(playlistPlaybackUnavailableReason(song.copy(remoteId = null), "QISHUI:451") != null)
        assertTrue(playlistPlaybackUnavailableReason(song.copy(remoteId = "song-library:42"), "QISHUI:451") != null)
        assertNull(playlistPlaybackUnavailableReason(song.copy(platformData = mapOf("unplayable_reason" to "旧缓存提示")), "QISHUI:451"))
    }

    @Test fun playlistQueueFeedbackPreservesTheSourceReasonForDeniedAndPartialBatches() {
        val reason = "当前汽水音乐账号无此曲播放权益"
        assertEquals(reason, playlistBatchPlaybackMessage(0, 2, reason))
        assertEquals("已加入下一首 1/2 首，其余歌曲暂时无法播放。$reason", playlistBatchPlaybackMessage(1, 2, reason))
        assertEquals("已将 2 首歌曲按原顺序设为下一首", playlistBatchPlaybackMessage(2, 2, null))
    }
}
