package com.songguomusic.app.data.cache

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QqFavoriteIdentityTest {
    @get:Rule val temporary = TemporaryFolder()

    private val number = "QQ:42"
    private val mid = "QQ:003TrackA"
    private val pair = "QQ:42|003TrackA"
    private val other = "QQ:17|002TrackB"
    private val track = Song(9001, "Track", "Artist", "Album", 0, 0, null, 0, 0,
        source = MusicSource.QQ, remoteId = "003TrackA", platformData = mapOf("songid" to "42"))
    private val numberOnly = track.copy(remoteId = "00042", platformData = emptyMap())
    private val midOnly = track.copy(platformData = emptyMap())

    private fun ledger(snapshot: FavoriteSnapshot? = null) = FavoriteStateLedger().apply {
        bind("owner")
        restore(snapshot)
    }

    private fun assertForms(state: FavoriteStateLedger, expected: Boolean?) {
        val published = state.likedKeys()
        for (song in listOf(track, numberOnly, midOnly)) {
            assertEquals(expected, state.lookup(song.favoriteIdentityKey()))
            assertEquals(expected == true, hasQqFavoriteIdentity(published, song))
        }
    }

    @Test fun keysComeOnlyFromTheProviderAndRetainBothIdentifiers() {
        assertEquals(pair, track.favoriteIdentityKey())
        assertEquals(number, numberOnly.favoriteIdentityKey())
        assertEquals(mid, midOnly.favoriteIdentityKey())
        val surrogate = track.copy(id = 42, remoteId = null, platformData = emptyMap())
        val conflict = track.copy(remoteId = "41")
        val state = ledger(FavoriteSnapshot(mapOf(number to true), complete = true))
        for (row in listOf(surrogate, conflict)) {
            val key = row.favoriteIdentityKey()
            assertNull(state.lookup(key))
            assertFalse(hasQqFavoriteIdentity(state.likedKeys(), row))
            assertThrows(IllegalArgumentException::class.java) { state.beginMutation(key, true) }
            val read = state.beginRead()
            assertFalse(state.acceptRead(read, key, true, 1))
            state.endRead(read)
        }
        val kugou = numberOnly.copy(source = MusicSource.KUGOU)
        assertEquals(kugou.stableKey, kugou.favoriteIdentityKey())
        assertFalse(hasQqFavoriteIdentity(setOf(number), kugou))
    }

    @Test fun restoredV1FileAndNewPairsUseTheSameAccountAndFileFormat() = runBlocking {
        val directory = temporary.newFolder()
        val files = FavoriteSnapshotFiles(directory, Json)
        files.write("QQ", "owner", FavoriteSnapshot(emptyMap()))
        val file = directory.listFiles()!!.single()
        file.writeText("""{"known":{"QQ:00042":true,"QQ:002TrackB":true},"complete":true,"updatedAtMs":7}""")
        assertNull(files.read("QQ", "another-owner"))
        val state = ledger(files.read("QQ", "owner"))
        assertEquals(true, state.lookup(pair))
        assertEquals(true, state.lookup(number))
        assertNull(state.lookup(mid))
        assertTrue(hasQqFavoriteIdentity(setOf("QQ:00042"), track))
        val write = state.beginMutation(pair, false)
        assertTrue(state.finishMutation(write, true, 11))
        files.write("QQ", "owner", state.confirmed!!)
        val restored = ledger(files.read("QQ", "owner"))
        assertForms(restored, false)
        assertEquals(mapOf(pair to false, "QQ:002TrackB" to true), restored.confirmed!!.known)
        assertEquals(11L, restored.confirmed!!.updatedAtMs)
    }

    @Test fun completeAbsenceRequiresAComparableFieldForEveryLikedRow() {
        val numbers = FavoriteSnapshot(mapOf("QQ:17" to true, "QQ:002TrackB" to false), complete = true)
        assertEquals(false, numbers.lookup(number))
        assertNull(numbers.lookup(mid))
        assertEquals(false, numbers.lookup(pair))
        val mids = FavoriteSnapshot(mapOf("QQ:002TrackB" to true), complete = true)
        assertNull(mids.lookup(number))
        assertEquals(false, mids.lookup(mid))
        val paired = FavoriteSnapshot(mapOf(other to true), complete = true)
        assertEquals(false, paired.lookup(number))
        assertEquals(false, paired.lookup(mid))
        val incompleteRow = FavoriteSnapshot(mapOf(UNKNOWN_QQ_FAVORITE to true), complete = true)
        assertNull(incompleteRow.lookup(pair))
        assertNull(incompleteRow.lookup(UNKNOWN_QQ_FAVORITE))
        assertFalse(hasQqFavoriteIdentity(incompleteRow.publishedLikedKeys(), track))
        assertEquals(false, FavoriteSnapshot(emptyMap(), complete = true).lookup(number))
    }

    @Test fun sharingOneFieldCannotLightConflictingPairsOrJoinTwoDifferentLikedRows() {
        val state = ledger(FavoriteSnapshot(mapOf(pair to true, other to true), complete = true))
        assertForms(state, true)
        for (row in listOf(track.copy(remoteId = "002TrackB"),
            track.copy(platformData = mapOf("songid" to "17")))) {
            assertEquals(false, state.lookup(row.favoriteIdentityKey()))
            assertFalse(hasQqFavoriteIdentity(state.likedKeys(), row))
        }
        assertFalse(hasQqFavoriteIdentity(setOf("KUGOU:42", "PLUGIN:third-party:003TrackA"), track))
    }

    @Test fun oppositeObservationsStayUnknownUntilAReadConfirmsThePair() {
        val state = ledger(FavoriteSnapshot(mapOf(number to true, mid to false)))
        assertNull(state.lookup(pair))
        assertFalse(hasQqFavoriteIdentity(state.likedKeys(), track))
        val read = state.beginRead()
        assertTrue(state.acceptRead(read, pair, true, 2))
        state.endRead(read)
        assertForms(state, true)
        assertEquals(mapOf(pair to true), state.confirmed!!.known)
    }

    @Test fun aShortQueryCannotChooseBetweenIncompatibleConfirmedRecords() {
        val state = ledger(FavoriteSnapshot(mapOf(pair to true, "QQ:42|002Other" to false)))
        assertNull(state.lookup(number))
        assertFalse(hasQqFavoriteIdentity(state.likedKeys(), numberOnly))
        assertTrue(hasQqFavoriteIdentity(state.likedKeys(), track))
        assertFalse(hasQqFavoriteIdentity(state.likedKeys(), track.copy(remoteId = "002Other")))
    }

    @Test fun optimisticUnlikeRollbackAndConfirmedUndoWorkFromEitherAlias() {
        val state = ledger(FavoriteSnapshot(mapOf("QQ:00042" to true), updatedAtMs = 1))
        val rejected = state.beginMutation(pair, false)
        assertForms(state, false)
        assertEquals(true, state.confirmed!!.lookup(pair))
        assertTrue(state.finishMutation(rejected, false, 2))
        assertForms(state, true)
        assertEquals(1L, state.confirmed!!.updatedAtMs)
        val unlike = state.beginMutation(mid, false)
        assertTrue(state.finishMutation(unlike, true, 3))
        assertForms(state, false)
        val undo = state.beginMutation(number, true)
        assertTrue(state.finishMutation(undo, true, 4))
        assertForms(state, true)
        assertEquals(mapOf(pair to true), state.confirmed!!.known)
    }

    @Test fun qqHeartsShowConfirmedMembershipWhileAddOrRemoveIsPending() {
        val state = ledger(FavoriteSnapshot(mapOf(pair to false), updatedAtMs = 1))
        val refusedAdd = state.beginMutation(mid, true, showPending = false)
        assertForms(state, false)
        assertTrue(state.finishMutation(refusedAdd, false, 2))
        assertForms(state, false)

        val add = state.beginMutation(number, true, showPending = false)
        assertForms(state, false)
        assertTrue(state.finishMutation(add, true, 3))
        assertForms(state, true)

        val refusedRemove = state.beginMutation(mid, false, showPending = false)
        assertForms(state, true)
        assertTrue(state.finishMutation(refusedRemove, false, 4))
        assertForms(state, true)

        val remove = state.beginMutation(number, false, showPending = false)
        assertForms(state, true)
        assertTrue(state.finishMutation(remove, true, 5))
        assertForms(state, false)
    }

    @Test fun pendingUnknownCannotBeConfirmedByAListAndRollbackRestoresUnknown() {
        val state = ledger()
        val list = state.beginRead()
        val write = state.beginMutation(number, true)
        assertTrue(state.acceptList(list, setOf(pair, mid, other), complete = true, now = 1))
        state.endRead(list)
        assertForms(state, true)
        assertNull(state.confirmed!!.lookup(mid))
        assertEquals(true, state.confirmed!!.lookup(other))
        assertTrue(state.finishMutation(write, false, 2))
        assertForms(state, null)
        assertEquals(0, state.retainedChangeCount)
    }

    @Test fun olderPartialAndCompleteListsCannotResurrectAliasesAfterAConfirmedUnlike() {
        for (complete in listOf(false, true)) {
            val state = ledger(FavoriteSnapshot(mapOf(number to true)))
            val list = state.beginRead()
            val write = state.beginMutation(number, false)
            assertTrue(state.finishMutation(write, true, 1))
            assertTrue(state.acceptList(list, setOf(mid, pair, other), complete, 2))
            state.endRead(list)
            assertForms(state, false)
            assertEquals(true, state.lookup(other))
        }
    }

    @Test fun listFirstConnectingTwoOldAliasesKeepsTheLatestConfirmedWriteInEitherMapOrder() {
        for (legacy in listOf(mapOf(number to true, mid to true), mapOf(mid to true, number to true))) {
            for (complete in listOf(false, true)) {
                val state = ledger(FavoriteSnapshot(legacy))
                val list = state.beginRead()
                val write = state.beginMutation(number, false)
                assertTrue(state.finishMutation(write, true, 1))
                assertTrue(state.acceptList(list, setOf(pair, other), complete, 2))
                state.endRead(list)
                assertForms(state, false)
                assertEquals(true, state.lookup(other))
                assertEquals(mapOf(pair to false, other to true), state.confirmed!!.known)
            }
        }
    }

    @Test fun lateReadsAreRejectedAcrossAliasesButCanStillConfirmAnUnrelatedRecord() {
        val state = ledger(FavoriteSnapshot(mapOf(pair to false)))
        val older = state.beginRead()
        val independent = state.beginRead()
        val newer = state.beginRead()
        assertTrue(state.acceptRead(newer, mid, true, 1))
        assertFalse(state.acceptRead(older, number, false, 2))
        assertTrue(state.acceptRead(independent, "QQ:42|002Different", false, 3))
        state.endRead(older)
        state.endRead(independent)
        state.endRead(newer)
        assertEquals(true, state.lookup(pair))
        assertEquals(false, state.lookup("QQ:42|002Different"))
        assertEquals(0, state.retainedChangeCount)
    }

    @Test fun acceptedCompleteListsKeepTheirRequestOrderEvenForMissingSongs() {
        val state = ledger()
        val older = state.beginRead()
        val oldSong = state.beginRead()
        val newer = state.beginRead()
        assertTrue(state.acceptList(newer, setOf(other), true, 1))
        assertFalse(state.acceptList(older, setOf(pair), true, 2))
        assertFalse(state.acceptRead(oldSong, pair, true, 3))
        listOf(older, oldSong, newer).forEach(state::endRead)
        assertForms(state, false)
        assertEquals(true, state.lookup(other))

        val first = state.beginRead()
        val second = state.beginRead()
        assertTrue(state.acceptList(first, setOf(pair), true, 4))
        assertTrue(state.acceptList(second, emptySet(), true, 5))
        state.endRead(first)
        state.endRead(second)
        assertTrue(state.likedKeys().isEmpty())
    }

    @Test fun newerSuccessfulWriteRetiresAnOlderAliasAndNeverRetiresADifferentPair() {
        val state = ledger(FavoriteSnapshot(mapOf(pair to false)))
        val old = state.beginMutation(number, true)
        val otherWrite = state.beginMutation("QQ:42|002Different", true)
        val latest = state.beginMutation(mid, false)
        assertTrue(state.finishMutation(latest, true, 1))
        assertFalse(state.finishMutation(old, true, 2))
        assertFalse(state.finishMutation(latest, true, 3))
        assertTrue(state.finishMutation(otherWrite, true, 4))
        assertEquals(false, state.lookup(pair))
        assertEquals(true, state.lookup("QQ:42|002Different"))
    }

    @Test fun earlierSuccessCanRollBackANewerFailedOptimisticWrite() {
        val state = ledger(FavoriteSnapshot(mapOf(pair to false)))
        val first = state.beginMutation(number, true)
        val second = state.beginMutation(mid, false)
        assertTrue(state.finishMutation(first, true, 1))
        assertForms(state, false)
        assertTrue(state.finishMutation(second, false, 2))
        assertForms(state, true)
    }

    @Test fun switchingAccountsRetiresReadsAndWritesEvenWhenTheSameAccountReturns() {
        val state = ledger(FavoriteSnapshot(mapOf(pair to true)))
        val oldRead = state.beginRead()
        val oldWrite = state.beginMutation(mid, false)
        state.bind("another-owner")
        state.bind("owner")
        assertFalse(state.acceptRead(oldRead, number, false, 1))
        assertFalse(state.acceptList(oldRead, setOf(pair), true, 2))
        assertFalse(state.finishMutation(oldWrite, true, 3))
        assertForms(state, null)
        assertEquals(0, state.retainedChangeCount)
    }

    @Test fun kugouKeepsExactKeysAndPartialListSemantics() {
        val state = ledger(FavoriteSnapshot(mapOf("KUGOU:42" to false)))
        val read = state.beginRead()
        assertTrue(state.acceptList(read, setOf("KUGOU:42", "KUGOU:00042"), false, 1))
        state.endRead(read)
        assertEquals(false, state.lookup("KUGOU:42"))
        assertEquals(true, state.lookup("KUGOU:00042"))
        assertNull(state.lookup(number))
        assertEquals(setOf("KUGOU:00042"), state.likedKeys())
    }
}
