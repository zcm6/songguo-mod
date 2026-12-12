package com.songguomusic.app.player

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformIdentityKeys
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.player.history.planHistorySingleReplay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QqQueueIdentityTest {
    private fun track(raw: String) = requireNotNull(parseQqCatalogSong(Json.parseToJsonElement(raw).jsonObject))

    private val saved = Json.decodeFromString<Song>("""{
        "id":9001,"title":"Saved title","artist":"Saved artist","album":"Saved album","albumId":7,
        "durationMs":0,"path":null,"dateAddedSec":12,"track":3,"source":"QQ","remoteId":"42",
        "platformData":{"songmid":"42","album_mid":"001AlbumABC"}
    }""")
    private val search = track("""{"id":42,"mid":"003TrackABC","name":"Song","file":{"media_mid":"002AudioXYZ"},"interval":214}""")
    private val midOnly = track("""{"mid":"003TrackABC","name":"Song"}""")
    private val other = track("""{"mid":"004OtherMID","id":8,"name":"Song"}""")
    private val foreign = search.copy(source = MusicSource.KUGOU)

    @Test fun playNextKeepsThePlayingRowAndUidWhenDuplicatesSurroundIt() {
        val current = saved.copy(remoteStreamUrl = "https://example.invalid/current", isTrial = true)
        val queue = mutableListOf(midOnly, other, current, search, saved, foreign)
        val mediaTimeline = queue.toMutableList()
        val uids = MutableList(queue.size) { "u$it" }
        val plan = planPlayNextQueueMutation(queue, 2, search.copy(title = "Selected row"))
        assertTrue(plan.currentIsTarget)
        assertEquals(listOf(4, 3, 0), plan.removalIndexesDescending)
        plan.applyTo(queue, uids, search, { error("Unexpected new UID") },
            removeMediaItem = { mediaTimeline.removeAt(it) }, addMediaItem = { error("Unexpected insertion") })
        assertEquals(listOf(other, current, foreign), queue)
        assertEquals(queue, mediaTimeline)
        assertEquals(listOf("u1", "u2", "u5"), uids)
        assertSame(current, queue[plan.currentIndexAfterRemoval])
    }

    @Test fun midOnlySelectionMovesAllProvenAliasesAfterCurrentUsingTheOriginalUid() {
        val queue = mutableListOf(saved, search, other, foreign, midOnly)
        val mediaTimeline = queue.toMutableList()
        val uids = MutableList(queue.size) { "u$it" }
        val selected = midOnly.copy(remoteStreamUrl = "https://example.invalid/resolved")
        val plan = planPlayNextQueueMutation(queue, 2, selected)
        assertFalse(plan.currentIsTarget)
        plan.applyTo(queue, uids, selected, { error("Expected an existing UID") },
            removeMediaItem = { mediaTimeline.removeAt(it) }, addMediaItem = { mediaTimeline.add(it, selected) })
        assertEquals(listOf(other, selected, foreign), queue)
        assertEquals(queue, mediaTimeline)
        assertSame(other, queue[plan.currentIndexAfterRemoval])
        assertEquals(listOf("u2", "u0", "u3"), uids)
        assertEquals(1, plan.insertionIndex)
    }

    @Test fun noEvidenceConnectsNumericAndMidOnlyRowsSharingTitleAlbumOrFile() {
        val current = saved.copy(title = midOnly.title, platformData = saved.platformData +
            mapOf("album_mid" to "003TrackABC", "diskid" to "003TrackABC", "media_mid" to "003TrackABC"))
        val synthetic = saved.copy(id = 42, remoteId = null, platformData = emptyMap())
        val queue = mutableListOf(current, synthetic, foreign)
        val uids = mutableListOf("current", "synthetic", "foreign")
        val plan = planPlayNextQueueMutation(queue, 0, midOnly)
        plan.applyTo(queue, uids, midOnly, { "new" })
        assertEquals(listOf(current, midOnly, synthetic, foreign), queue)
        val withKnownPair = planPlayNextQueueMutation(queue, 0, search)
        withKnownPair.applyTo(queue, uids, search, { error("Current row already owns a UID") })
        assertEquals(listOf(current, synthetic, foreign), queue)
        assertEquals(listOf("current", "synthetic", "foreign"), uids)
    }

    @Test fun conflictingExplicitIdsSharingAStableKeyDoNotConsumeEachOtherOrAnAmbiguousRow() {
        val differentRecording = track("""{"id":43,"mid":"003TrackABC","name":"Song"}""")
        assertEquals(search.stableKey, differentRecording.stableKey)
        val queue = mutableListOf(differentRecording, midOnly, search, saved, other)
        val uids = MutableList(queue.size) { "u$it" }
        val plan = planPlayNextQueueMutation(queue, 0, search)
        plan.applyTo(queue, uids, search, { error("Expected an existing UID") })
        assertEquals(listOf(differentRecording, search, midOnly, other), queue)
        assertEquals(listOf("u0", "u2", "u1", "u4"), uids)
        assertSame(differentRecording, queue[plan.currentIndexAfterRemoval])

        val sameNumberDifferentMid = track("""{"id":42,"mid":"004OtherMID","name":"Song"}""")
        val secondQueue = mutableListOf(sameNumberDifferentMid, saved, search, midOnly)
        val secondPlan = planPlayNextQueueMutation(secondQueue, 0, search)
        secondPlan.applyTo(secondQueue, mutableListOf("a", "b", "c", "d"), search, { error("Expected UID c") })
        assertEquals(listOf(sameNumberDifferentMid, search, saved), secondQueue)
    }

    @Test fun batchKeepsFirstSelectedOrderAndOtherSourcesStaySeparate() {
        val pluginA = search.copy(source = MusicSource.PLUGIN, pluginId = "first")
        val pluginB = pluginA.copy(pluginId = "second")
        val selected = listOf(saved, other, search, midOnly, pluginA, pluginA.copy(title = "Renamed"), pluginB)
        val queue = mutableListOf(foreign)
        val uids = mutableListOf("current")
        val identities = PlayNextQueueIdentities(queue, selected)
        val ordered = playNextBatchInsertionOrder(identities.distinctTargets(selected), queue.isEmpty())
        ordered.forEach { song ->
            planPlayNextQueueMutation(queue, 0, song, identities).applyTo(queue, uids, song, { "u${uids.size}" })
        }
        assertEquals(listOf(foreign, saved, other, pluginA, pluginB), queue)
        assertEquals(uids.size, uids.distinct().size)
    }

    @Test fun pendingResolutionFollowsThePlayingUidAndCannotReplaceAConflictingOccurrence() {
        val conflicting = track("""{"id":43,"mid":"003TrackABC","name":"Same key"}""")
        val queue = mutableListOf(search, conflicting, saved, midOnly, other)
        val uids = mutableListOf("duplicate", "conflict", "playing", "ambiguous", "neighbor")
        val originalIndex = 2
        val pendingUid = uids[originalIndex]
        val plan = planPlayNextQueueMutation(queue, originalIndex, search)
        plan.applyTo(queue, uids, search, { error("Expected to keep the playing row") })
        // The unpaired MID cannot be assigned when two numeric IDs carry it.
        assertEquals(listOf(conflicting, saved, midOnly, other), queue)
        val movedIndex = requireNotNull(currentQueueItemIndex(uids, plan.currentIndexAfterRemoval, pendingUid))
        assertEquals(1, movedIndex)
        assertSame(saved, queue[movedIndex])
        assertNull(currentQueueItemIndex(uids, originalIndex, pendingUid))
        val playable = search.copy(remoteStreamUrl = "https://example.invalid/verified")
        queue[movedIndex] = requireNotNull(resolvedQueueSong(queue[movedIndex], playable, queue))
        assertEquals(saved.stableKey, queue[movedIndex].stableKey)
        assertEquals(playable.remoteStreamUrl, queue[movedIndex].remoteStreamUrl)
        assertSame(conflicting, queue[movedIndex - 1])
        uids.removeAt(movedIndex)
        assertNull(currentQueueItemIndex(uids, movedIndex, pendingUid))
    }

    @Test fun timelineRecoveryUsesTheSavedOccurrenceAndPositionAfterAQueueEdit() {
        val savedSecond = track("""{"id":43,"mid":"003TrackABC","name":"Saved second"}""")
        val queue = mutableListOf(other, search, savedSecond)
        val uids = mutableListOf("neighbor", "same-key", "selected")
        val savedUid = uids[2]
        val edit = planPlayNextQueueMutation(queue, 2, other)
        edit.applyTo(queue, uids, other, { error("Expected to move the existing neighbor") })
        val index = requireNotNull(currentQueueItemIndex(uids, edit.currentIndexAfterRemoval, savedUid))
        val recovery = requireNotNull(planPlaybackTimelineRecovery(queue, savedSecond.stableKey, 51_234L, index))
        assertEquals(1, recovery.index)
        assertSame(savedSecond, recovery.song)
        assertEquals(51_234L, recovery.positionMs)
        assertEquals(search.stableKey, recovery.song.stableKey)
        uids.removeAt(index)
        queue.removeAt(index)
        assertEquals(search.stableKey, queue.first().stableKey)
        assertNull(currentQueueItemIndex(uids, 0, savedUid))
    }

    @Test fun conflictingPairsCannotSupplyTransportToAnAmbiguousPartialRow() {
        val second = track("""{"id":43,"mid":"003TrackABC","name":"Other recording"}""")
        val sameMid = listOf(search, midOnly, second)
        assertNull(resolvedQueueSong(midOnly, search, sameMid))
        assertNull(resolvedQueueSong(search, midOnly, sameMid))
        assertNull(resolvedQueueSong(midOnly, midOnly.copy(remoteStreamUrl = "https://example.invalid/other"), sameMid))
        assertNull(resolvedQueueSong(saved, midOnly, sameMid))
        assertEquals(saved.stableKey, requireNotNull(resolvedQueueSong(saved, search, sameMid)).stableKey)

        val otherMid = track("""{"id":42,"mid":"004OtherMID","name":"Other recording"}""")
        val sameId = listOf(search, saved, otherMid)
        assertNull(resolvedQueueSong(saved, search, sameId))
        assertNull(resolvedQueueSong(search, saved, sameId))
        assertEquals(midOnly.stableKey, requireNotNull(resolvedQueueSong(midOnly, search, sameId)).stableKey)
    }

    @Test fun singleHistoryReplayReusesTheSelectedOccurrenceAndPreservesEveryOtherRow() {
        val conflicting = track("""{"id":43,"mid":"003TrackABC","name":"Same key"}""")
        val queue = listOf(search, other, saved, midOnly)
        val replay = planHistorySingleReplay(queue, 2, midOnly)
        assertEquals(2, replay.startIndex)
        assertEquals(queue, replay.songs)
        val bound = requireNotNull(resolvedQueueSong(replay.songs[replay.startIndex], midOnly, replay.songs))
        assertEquals(saved.stableKey, bound.stableKey)
        assertEquals(setOf("QQ:42", "QQ:003TrackABC"), bound.platformIdentityKeys())
        val conflict = planHistorySingleReplay(listOf(other, search), 1, conflicting)
        assertEquals(listOf(other, search, conflicting), conflict.songs)
        assertEquals(2, conflict.startIndex)
        assertNull(resolvedQueueSong(search, conflicting, conflict.songs))
        assertEquals(-1, qqQueueTrackIndex(queue, saved.copy(remoteId = null, platformData = emptyMap())))
    }

    @Test fun selectedLegacyRowKeepsItsKeyAndUsesOnlyTheResolvedTransport() {
        val old = saved.copy(isTrial = true, platformData = saved.platformData + ("playback_old" to "old"),
            remoteStreamUrl = "https://example.invalid/old", remoteHeaders = mapOf("X-Fixture" to "old"))
        val playable = search.copy(remoteStreamUrl = "https://example.invalid/new")
        val bound = requireNotNull(resolvedQueueSong(old, playable))
        assertEquals(old.stableKey, bound.stableKey)
        assertEquals(old.id, bound.id)
        assertEquals(old.title, bound.title)
        assertEquals(setOf("QQ:42", "QQ:003TrackABC"), bound.platformIdentityKeys())
        assertEquals("001AlbumABC", bound.platformData["album_mid"])
        assertNull(bound.platformData["playback_old"])
        assertEquals(playable.remoteHeaders, bound.remoteHeaders)
        assertEquals(playable.remoteStreamUrl, bound.remoteStreamUrl)
        assertEquals(playable.isTrial, bound.isTrial)
        assertEquals(playable.durationMs, bound.durationMs)
        val sameKey = playable.copy(remoteId = old.remoteId, id = 42L)
        val boundSameKey = requireNotNull(resolvedQueueSong(old, sameKey))
        assertEquals(bound, boundSameKey)
        assertNull(resolvedQueueSong(old, other))
        assertNull(resolvedQueueSong(search, search.copy(platformData = search.platformData + ("songid" to "43"))))
        assertNull(resolvedQueueSong(old, foreign))
    }
}
