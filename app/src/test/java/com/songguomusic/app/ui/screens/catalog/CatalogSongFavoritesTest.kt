package com.songguomusic.app.ui.screens.catalog

import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.AccountFavoriteSnapshot
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.ui.screens.player.PlayerFavoriteAccount
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogSongFavoritesTest {
    private val track = Song(9001, "Track", "Artist", "Album", 0, 0, null, 0, 0,
        source = MusicSource.NETEASE, remoteId = "42")

    @Test fun neteaseRowsUseTheProviderIdAndDistinguishUnknownFromUnliked() {
        val rows = mapOf(42L to true, 17L to false, 9001L to false)
        val favorites = CatalogSongFavorites(MusicSource.NETEASE, "owner", neteaseLookup = { id, owner ->
            rows[id].takeIf { owner == "owner" }
        })
        assertEquals(true, favorites.lookup(track))
        assertEquals(false, favorites.lookup(track.copy(remoteId = "17")))
        assertNull(favorites.lookup(track.copy(remoteId = "73")))
        assertNull(favorites.lookup(track.copy(remoteId = "invalid")))
        assertEquals(false, favorites.lookup(track.copy(remoteId = null)))
        assertNull(favorites.lookup(track.copy(remoteId = "0")))
        assertNull(favorites.lookup(track.copy(source = MusicSource.KUGOU)))
        assertNull(favorites.copy(owner = null).lookup(track))
    }

    @Test fun qqRowsOnlyUseTheDisplayedAccountsConfirmedProviderIdentity() {
        val qq = track.copy(source = MusicSource.QQ, remoteId = "003TrackA", platformData = mapOf("songid" to "42"))
        val other = qq.copy(platformData = mapOf("songid" to "73"))
        val snapshot = AccountFavoriteSnapshot("owner", FavoriteSnapshot(mapOf("QQ:42|003TrackA" to true, "QQ:73|003TrackA" to false)))
        val favorites = CatalogSongFavorites(MusicSource.QQ, "owner", platform = snapshot)
        assertEquals(true, favorites.lookup(qq))
        assertEquals(false, favorites.lookup(other))
        assertNull(favorites.lookup(qq.copy(platformData = emptyMap())))
        assertNull(favorites.lookup(qq.copy(id = 42L, remoteId = null, platformData = emptyMap())))
        assertNull(favorites.copy(owner = "next-owner").lookup(qq))
        assertNull(favorites.copy(owner = null).lookup(qq))
        assertNull(favorites.lookup(track))
    }

    private val soda = track.copy(source = MusicSource.QISHUI, remoteId = "75123")
    private val signedIn = PlatformSession(MusicSource.QISHUI, loggedIn = true, writeReady = true,
        userId = "owner", credentialGeneration = "login-a")
    private fun snapshots(liked: Boolean, owner: String = "owner") = mapOf(
        MusicSource.QISHUI to AccountFavoriteSnapshot(owner, FavoriteSnapshot(mapOf("QISHUI:75123" to liked))),
    )

    @Test fun dailyRowTracksConfirmedChangesWithoutReplacingTheSongOrRefreshingRecommendations() = runBlocking {
        val sessions = MutableStateFlow<PlatformSession?>(signedIn)
        val facts = MutableStateFlow(snapshots(false))
        val frames = Channel<CatalogSongFavorites>(Channel.UNLIMITED)
        var restores = 0
        val collect = launch {
            platformSongFavorites(MusicSource.QISHUI, sessions, facts, displayedOwner = "owner") {
                restores++
            }.collect { frames.send(it) }
        }
        try {
            withTimeout(5_000) {
                val first = frames.receive()
                assertEquals("login-a", first.credentialGeneration)
                assertNull(first.lookup(soda))
                assertEquals(false, frames.receive().lookup(soda))
                facts.value = snapshots(true)
                val liked = frames.receive()
                assertEquals(true, liked.lookup(soda))
                assertEquals(true, liked.lookup(soda.copy(id = 42L, title = "Same provider recording")))
                assertNull(liked.lookup(soda.copy(remoteId = "75124")))
                assertNull(liked.lookup(soda.copy(remoteId = "invalid")))
                assertNull(liked.lookup(soda.copy(source = MusicSource.QQ)))
                facts.value = snapshots(false)
                assertEquals(false, frames.receive().lookup(soda))
                assertEquals(1, restores)
                sessions.value = signedIn.copy(credentialGeneration = "login-b")
                val relogged = frames.receive()
                assertEquals("login-b", relogged.credentialGeneration)
                assertNull(relogged.lookup(soda))
                assertFalse(PlayerFavoriteAccount("owner", "login-b").matchesCatalogAction(
                    soda.source, liked.owner, liked.credentialGeneration))
                assertEquals(false, frames.receive().lookup(soda))
                assertEquals(2, restores)
                sessions.value = signedIn.copy(userId = "other")
                val switched = frames.receive()
                assertNull(switched.owner)
                assertNull(switched.credentialGeneration)
                assertNull(switched.lookup(soda))
            }
        } finally {
            collect.cancelAndJoin()
        }
    }

    @Test fun dailyRowsRejectForeignSessionsAndSnapshotsAndMissingQishuiGeneration() = runBlocking {
        for (session in listOf(null, signedIn.copy(loggedIn = false), signedIn.copy(userId = "other"),
            signedIn.copy(source = MusicSource.QQ), signedIn.copy(credentialGeneration = ""))) {
            val frame = platformSongFavorites(soda.source, flowOf(session), flowOf(snapshots(true)), "owner") {
                error("A different session cannot restore this account")
            }.toList().single()
            assertNull(frame.owner)
            assertNull(frame.lookup(soda))
        }
        val frames = platformSongFavorites(soda.source, flowOf(signedIn), flowOf(snapshots(true, "other")), "owner") {}.toList()
        assertNull(frames.single().lookup(soda))
    }

    @Test fun failedLocalRestoreDoesNotStopConfirmedSnapshotsOnDailyOrCatalogPages() = runBlocking {
        for (owner in listOf("owner", null)) {
            val rows = platformSongFavorites(soda.source, flowOf(signedIn), flowOf(snapshots(true), snapshots(false)), owner) {
                throw java.io.IOException("unavailable local cache")
            }.toList()
            assertEquals(listOf(null, true, false), rows.map { it.lookup(soda) })
        }
    }

    @Test fun qqGenerationIsBoundButKugouAndBodianDoNotRequireOne() = runBlocking {
        for (source in listOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN)) {
            val frame = platformSongFavorites(source, flowOf(signedIn.copy(source = source)),
                flowOf(emptyMap()), "owner") {}.first()
            assertEquals("owner", frame.owner)
            assertEquals(if (source == MusicSource.QQ) "login-a" else null, frame.credentialGeneration)
        }
    }
}
