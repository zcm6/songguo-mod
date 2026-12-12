package com.songguomusic.app.ui.screens.player

import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.cache.favoriteIdentityKey
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.AccountFavoriteSnapshot
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QqPlaylistSection
import com.songguomusic.app.data.remote.parseQqPlaylistSong
import com.songguomusic.app.data.remote.readQqCatalogPages
import com.songguomusic.app.ui.QueueSongFavorite
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerOnlineActionsTest {
    private fun track(id: Int = 42) = parseQqPlaylistSong(
        Json.parseToJsonElement("""{"id":$id,"mid":"003PlayerTrack","name":"Track"}""").jsonObject,
        QqPlaylistSection.STANDARD,
    )

    private fun created(name: String) =
        """{"code":0,"data":{"totaldiss":1,"disslist":[{"dirid":17,"tid":"700","title":"$name","song_cnt":1}]}}"""

    private suspend fun directory(owner: String, body: String, section: QqPlaylistSection = QqPlaylistSection.CREATED) =
        readQqCatalogPages(section, 100, owner) { offset, _ ->
            assertEquals(0, offset)
            Json.parseToJsonElement(body).jsonObject
        }

    @Test(timeout = 8_000) fun failedReadsRetainOnlyTheLastSuccessAndAnEmptySuccessClearsIt() = runBlocking {
        val missing = """{"code":0,"data":{}}"""
        val empty = """{"code":0,"data":{"totaldiss":0,"disslist":[]}}"""
        val bodies = listOf(missing, created("Old"), missing, created("Renamed"), empty).iterator()
        val requests = mutableListOf<Boolean>()
        val refresh = Channel<Unit>(Channel.UNLIMITED)
        val frames = Channel<PlayerPlaylistDirectory<PlatformPlaylist>>(Channel.UNLIMITED)
        val owner = MutableStateFlow<String?>("A")
        val job = launch {
            playerPlaylistDirectory(owner, refresh.receiveAsFlow(), "登录") { account, forceRefresh ->
                requests += forceRefresh
                directory(account, bodies.next())
            }.collect { frames.send(it) }
        }
        try {
            assertTrue(frames.receive().loading)
            val failed = frames.receive()
            assertTrue(failed.rows.isEmpty())
            assertNotNull(failed.errorMessage)

            refresh.send(Unit)
            assertTrue(frames.receive().loading)
            val success = frames.receive()
            assertNull(success.errorMessage)
            assertEquals("Old", success.rows.single().name)

            refresh.send(Unit)
            val refreshing = frames.receive()
            assertTrue(refreshing.loading)
            assertEquals(success.rows, refreshing.rows)
            assertNull(success.currentRow(refreshing, "700") { it.id })
            val failedAgain = frames.receive()
            assertEquals(success.rows, failedAgain.rows)
            assertNotNull(failedAgain.errorMessage)

            refresh.send(Unit)
            assertTrue(frames.receive().loading)
            val renamed = frames.receive()
            assertEquals("Renamed", renamed.rows.single().name)
            assertSame(renamed.rows.single(), success.currentRow(renamed, "700") { it.id })

            refresh.send(Unit)
            assertTrue(frames.receive().loading)
            val nowEmpty = frames.receive()
            assertFalse(nowEmpty.loading)
            assertNull(nowEmpty.errorMessage)
            assertTrue(nowEmpty.rows.isEmpty())
            assertNull(success.currentRow(nowEmpty, "700") { it.id })
            assertEquals(listOf(false, true, true, true, true), requests)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test(timeout = 8_000) fun aLateRefreshCannotRestoreRowsAfterLogoutOrAfterTheSameAccountReturns() = runBlocking {
        val owners = MutableStateFlow<String?>("A")
        val refresh = Channel<Unit>(Channel.UNLIMITED)
        val frames = Channel<PlayerPlaylistDirectory<PlatformPlaylist>>(Channel.UNLIMITED)
        val oldStarted = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val oldReturned = CompletableDeferred<Unit>()
        var initialReads = 0
        val job = launch {
            playerPlaylistDirectory(owners, refresh.receiveAsFlow(), "登录") { owner, force ->
                if (force) {
                    withContext(NonCancellable) {
                        oldStarted.complete(Unit)
                        releaseOld.await()
                        oldReturned.complete(Unit)
                    }
                    directory(owner, created("Late"))
                } else {
                    directory(owner, created("$owner-${++initialReads}"))
                }
            }.collect { frames.send(it) }
        }
        try {
            assertTrue(frames.receive().loading)
            val firstA = frames.receive()
            refresh.send(Unit)
            assertTrue(frames.receive().loading)
            oldStarted.await()

            owners.value = null
            val signedOut = frames.receive()
            assertNull(signedOut.owner)
            assertTrue(signedOut.rows.isEmpty())
            assertEquals("登录", signedOut.errorMessage)
            owners.value = "B"
            val bLoading = frames.receive()
            assertTrue(bLoading.loading && bLoading.rows.isEmpty())
            val accountB = frames.receive()
            assertEquals("B-2", accountB.rows.single().name)
            assertNull(firstA.currentRow(accountB, "700") { it.id })

            owners.value = "A"
            assertTrue(frames.receive().loading)
            val lastA = frames.receive()
            assertEquals("A-3", lastA.rows.single().name)
            assertNull(firstA.currentRow(lastA, "700") { it.id })
            releaseOld.complete(Unit)
            oldReturned.await()
            owners.value = null
            assertNull(frames.receive().owner)
        } finally {
            releaseOld.complete(Unit)
            job.cancelAndJoin()
        }
    }

    @Test(timeout = 8_000) fun anotherOpenPickerForTheSameSongAndOwnerCannotUseTheClosedPickersRows() = runBlocking {
        val owner = MutableStateFlow<String?>("A")
        val refresh = Channel<Unit>(Channel.UNLIMITED)
        val oldFrames = Channel<PlayerPlaylistDirectory<PlatformPlaylist>>(Channel.UNLIMITED)
        val newFrames = Channel<PlayerPlaylistDirectory<PlatformPlaylist>>(Channel.UNLIMITED)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val states = playerPlaylistDirectory(owner, refresh.receiveAsFlow(), "登录") { account, force ->
            if (force) withContext(NonCancellable) { started.complete(Unit); release.await() }
            directory(account, created(if (force) "Late" else "Playlist"))
        }
        val first = launch { states.collect { oldFrames.send(it) } }
        try {
            assertTrue(oldFrames.receive().loading)
            val old = oldFrames.receive()
            refresh.send(Unit)
            assertTrue(oldFrames.receive().loading)
            started.await()
            first.cancel()
            val second = launch { states.collect { newFrames.send(it) } }
            try {
                assertTrue(newFrames.receive().loading)
                val current = newFrames.receive()
                assertEquals(old.owner, current.owner)
                assertEquals(old.accountRevision, current.accountRevision)
                assertNull(old.currentRow(current, "700") { it.id })
                assertSame(current.rows.single(), current.currentRow(current, "700") { it.id })
                release.complete(Unit)
                first.join()
                assertTrue(oldFrames.tryReceive().isFailure)
                assertTrue(newFrames.tryReceive().isFailure)
            } finally {
                second.cancelAndJoin()
            }
        } finally {
            release.complete(Unit)
            first.cancelAndJoin()
        }
    }

    @Test fun onlyMatchingWritableDirectoriesWithARealWriteTargetAreSelectable() = runBlocking {
        val song = track()
        val own = directory("A", created("Mine")).single()
        val collected = directory("A", """{"code":0,"data":{"total":1,"cdlist":[{"dissid":701,"dissname":"Other"}]}}""",
            QqPlaylistSection.COLLECTED).single()
        assertTrue(own.writableForPlayerSong(song))
        assertFalse(collected.writableForPlayerSong(song))
        assertFalse(own.copy(writable = false).writableForPlayerSong(song))
        assertFalse(own.copy(platformData = emptyMap()).writableForPlayerSong(song))
        val kugouSong = song.copy(source = MusicSource.KUGOU)
        val kugou = own.copy(source = MusicSource.KUGOU, id = "cloud:17", platformData = mapOf("listid" to "17"))
        assertFalse(own.writableForPlayerSong(kugouSong))
        assertTrue(kugou.writableForPlayerSong(kugouSong))
        assertFalse(kugou.copy(owned = false).writableForPlayerSong(kugouSong))
        assertFalse(kugou.copy(platformData = emptyMap()).writableForPlayerSong(kugouSong))
        assertTrue(kugou.copy(favorite = true, platformData = emptyMap()).writableForPlayerSong(kugouSong))
        assertFalse(own.copy(source = MusicSource.QISHUI).writableForPlayerSong(song.copy(source = MusicSource.QISHUI)))
        val plugin = own.copy(source = MusicSource.PLUGIN, platformData = mapOf("pluginId" to "one"))
        assertTrue(plugin.writableForPlayerSong(song.copy(source = MusicSource.PLUGIN, pluginId = "one")))
        assertFalse(plugin.writableForPlayerSong(song.copy(source = MusicSource.PLUGIN, pluginId = "two")))
    }

    @Test(timeout = 8_000) fun anExplicitFalseReachesTheHeartAndOldOwnerFactsCannotEnterANewFrame() = runBlocking {
        val song = track()
        val alpha = PlayerFavoriteAccount("A", "login-1")
        val beta = PlayerFavoriteAccount("B", "login-2")
        val owners = MutableStateFlow<PlayerFavoriteAccount?>(alpha)
        val index = MutableStateFlow(AccountFavoriteSnapshot(alpha.id, null))
        fun facts(account: PlayerFavoriteAccount, liked: Boolean) = AccountFavoriteSnapshot(account.id,
            FavoriteSnapshot(mapOf(song.favoriteIdentityKey() to liked), complete = false))
        val frames = Channel<QueueSongFavorite>(Channel.UNLIMITED)
        val staleObserved = CompletableDeferred<Unit>()
        val job = launch {
            playerAccountFavorite(owners) { account ->
                index.map { snapshot ->
                    if (account == beta && snapshot.lookup(song, alpha.id) == true) staleObserved.complete(Unit)
                    snapshot.lookup(song, account.id)
                }
            }.collect { frames.send(it) }
        }
        try {
            assertEquals(alpha.favorite(null), frames.receive())
            index.value = facts(alpha, false)
            assertEquals(alpha.favorite(false), frames.receive())
            owners.value = beta
            assertEquals(beta.favorite(null), frames.receive())
            index.value = facts(alpha, true)
            staleObserved.await()
            index.value = facts(beta, false)
            assertEquals(beta.favorite(false), frames.receive())
            owners.value = null
            assertEquals(QueueSongFavorite(null, null, null), frames.receive())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test(timeout = 8_000) fun pendingUnknownHeartIsCancelledWhenTheVisibleTrackOrLoginChanges() = runBlocking {
        val song = track()
        val conflict = track(99)
        assertEquals(song.stableKey, conflict.stableKey)
        val account = PlayerFavoriteAccount("A", "first-login")
        val displayed = account.favorite(null)
        for (switchTrack in listOf(true, false)) {
            val shown = MutableStateFlow(song)
            val owner = MutableStateFlow(account)
            val target = shown.combine(owner) { current, user ->
                current.platformRowKey() == song.platformRowKey() && user.accepts(displayed)
            }
            val started = CompletableDeferred<Unit>()
            val lookup = CompletableDeferred<Boolean>()
            var write: Boolean? = null
            val job = launch { whilePlayerTarget(target) { started.complete(Unit); write = !lookup.await() } }
            started.await()
            if (switchTrack) shown.value = conflict else owner.value = account.copy(credentialGeneration = "next-login")
            job.join()
            lookup.complete(false)
            assertNull(write)
        }
        val unresolved = PlayerFavoriteAccount("", "same-login").favorite(null)
        assertTrue(PlayerFavoriteAccount("resolved", "same-login").accepts(unresolved))
        assertFalse(PlayerFavoriteAccount("resolved", "another-login").accepts(unresolved))
    }
}
