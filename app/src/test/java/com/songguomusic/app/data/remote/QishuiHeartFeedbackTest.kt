package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.FavoriteSnapshot
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.util.RecentAccessIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiHeartFeedbackTest {
    private val owner = "account-a"
    private val song = Song(1, "测试曲目", "歌手", "", 0, 0, null, 0, 0, source = MusicSource.QISHUI, remoteId = "42")
    private val key = song.stableKey

    private fun confirmed(liked: Boolean) = FavoriteSnapshot(mapOf(key to liked))

    @Test fun knownMembershipChangesImmediatelyOnlyForTheDisplayedAccountAndSong() {
        for (previous in listOf(false, true)) {
            val stored = confirmed(previous)
            val tap = QishuiHeartTap(previous)
            val frame = AccountFavoriteSnapshot(owner, stored).beginTap(key, tap)
            assertEquals(!previous, frame.lookup(song.copy(title = "同一录音"), owner))
            assertNull(frame.lookup(song, "account-b"))
            assertNull(frame.lookup(song, null))
            assertNull(frame.lookup(song.copy(source = MusicSource.BODIAN), owner))
            assertSame(stored, frame.snapshot)
            assertEquals(previous, frame.lookup(song, owner, includePending = false))
            val settled = frame.copy(snapshot = confirmed(!previous)).updateTap(key, tap, null)
            assertEquals(!previous, settled.lookup(song, owner))
            assertEquals(!previous, settled.lookup(song, owner, includePending = false))
        }
    }

    @Test fun unknownStateWaitsForARealReadAndRollsBackToItsObservation() = runBlocking {
        val tap = QishuiHeartTap(null)
        var frame = AccountFavoriteSnapshot(owner, null).beginTap(key, tap)
        assertNull(frame.lookup(song, owner))
        var reads = 0
        val error = runCatching {
            applyQishuiFavorite(QishuiFavoriteAction.TOGGLE, checked = true, read = {
                reads++
                frame = frame.copy(snapshot = confirmed(true))
                true
            }, tap = tap) { target ->
                assertFalse(target)
                frame = frame.updateTap(key, tap, target)
                assertEquals(false, frame.lookup(song, owner))
                assertEquals(true, frame.lookup(song, owner, includePending = false))
                throw CancellationException("cancelled")
            }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(1, reads)
        frame = frame.updateTap(key, tap, null)
        assertEquals(true, frame.lookup(song, owner))
    }

    @Test fun duplicateTapIsRejectedButOtherRowsCanWaitIndependently() {
        val other = song.copy(remoteId = "43")
        val first = QishuiHeartTap(false)
        val second = QishuiHeartTap(true)
        val stored = FavoriteSnapshot(mapOf(key to false, other.stableKey to true))
        val frame = AccountFavoriteSnapshot(owner, stored).beginTap(key, first)
        assertThrows(CancellationException::class.java) { frame.beginTap(key, QishuiHeartTap(false)) }
        val both = frame.beginTap(other.stableKey, second)
        assertEquals(true, both.lookup(song, owner))
        assertEquals(false, both.lookup(other, owner))
        val afterFirst = both.updateTap(key, first, null)
        assertEquals(false, afterFirst.lookup(song, owner))
        assertEquals(false, afterFirst.lookup(other, owner))
        assertEquals(true, afterFirst.lookup(other, owner, includePending = false))
        assertEquals(true, afterFirst.updateTap(other.stableKey, second, null).lookup(other, owner))
    }

    @Test fun oldRequestCannotChangeOrClearANewerTapEvenForTheSameLoginOwner() {
        val retired = QishuiHeartTap(false)
        val active = QishuiHeartTap(false)
        val current = AccountFavoriteSnapshot(owner, confirmed(false)).beginTap(key, active)
        assertSame(current, current.updateTap(key, retired, false))
        assertSame(current, current.updateTap(key, retired, null))
        assertEquals(true, current.lookup(song, owner))
        val cleared = current.updateTap(key, active, null)
        assertSame(cleared, cleared.updateTap(key, active, true))
        assertEquals(false, cleared.lookup(song, owner))
    }

    @Test fun freshMatchingTapSkipsOnlyThePreReadAndExpiredObservationReadsAgain() = runBlocking {
        var now = 1L
        val recent = RecentAccessIndex<String>(16, 30_000L) { now }
        val checks = QishuiFavoriteChecks(recent, "login-a")
        checks.recordRead(QishuiFavoriteCollection(emptySet(), allItemsRecognized = true))
        assertFalse(QishuiFavoriteChecks(recent, "login-b").isRecent("42"))
        val events = mutableListOf<String>()
        suspend fun toggle(previous: Boolean): Boolean = applyQishuiFavorite(
            QishuiFavoriteAction.TOGGLE, previous.takeIf { checks.isRecent("42") },
            read = { events += "read"; previous }, tap = QishuiHeartTap(previous),
        ) { target -> events += if (target) "like" else "unlike" }
        assertTrue(toggle(false))
        assertEquals(listOf("like"), events)
        checks.finishWrite("42", confirmed = true)
        now += 30_000L
        assertFalse(toggle(true))
        assertEquals(listOf("like", "read", "unlike"), events)
    }

    @Test fun contradictoryOrExpiredObservationDoesNotUndoAnotherClientsMatchingChange() = runBlocking {
        for (previous in listOf(true, false)) {
            for (checked in listOf(null, !previous)) {
                var reads = 0
                val result = applyQishuiFavorite(QishuiFavoriteAction.TOGGLE, checked, read = {
                    reads++
                    !previous
                }, tap = QishuiHeartTap(previous)) { error("target already reached") }
                assertEquals(!previous, result)
                assertEquals(1, reads)
            }
        }
    }

    @Test fun unresolvedPartialReadNeverWritesOrGuessesATarget() = runBlocking {
        val tap = QishuiHeartTap(null)
        val frame = AccountFavoriteSnapshot(owner, null).beginTap(key, tap)
        var writes = 0
        val failure = runCatching {
            applyQishuiFavorite(QishuiFavoriteAction.TOGGLE, null, read = { null }, tap = tap) { writes++ }
        }.exceptionOrNull()
        assertTrue(failure is QishuiBusinessRejection)
        assertEquals(0, writes)
        assertNull(frame.updateTap(key, tap, null).lookup(song, owner))
    }

    @Test fun deniedWriteIsNotRetriedAndClearingThePreviewRestoresTheActualState() = runBlocking {
        val tap = QishuiHeartTap(false)
        val frame = AccountFavoriteSnapshot(owner, confirmed(false)).beginTap(key, tap)
        val denied = QishuiBusinessRejection.httpDenied(403)
        var writes = 0
        var reads = 0
        val failure = runCatching {
            applyQishuiFavorite(QishuiFavoriteAction.TOGGLE, false, read = { error("already fresh") }, tap = tap) { target ->
                confirmQishuiFavoriteWrite("42", target, write = {
                    writes++
                    throw denied
                }, read = { reads++; error("explicit rejection") })
            }
        }.exceptionOrNull()
        assertSame(denied, failure)
        assertEquals(1, writes)
        assertEquals(0, reads)
        assertEquals(false, frame.updateTap(key, tap, null).lookup(song, owner))
    }

    @Test fun uncertainWriteReadsBackOnceWithoutReplayingTheMutation() = runBlocking {
        var writes = 0
        var reads = 0
        val failure = runCatching {
            applyQishuiFavorite(QishuiFavoriteAction.TOGGLE, true, read = { error("already fresh") },
                tap = QishuiHeartTap(true)) { target ->
                confirmQishuiFavoriteWrite("42", target, write = {
                    writes++
                    throw java.io.IOException("offline")
                }, read = { reads++; throw java.io.IOException("offline") })
            }
        }.exceptionOrNull()
        assertTrue(failure is QishuiBusinessRejection)
        assertEquals(1, writes)
        assertEquals(1, reads)
    }
}
