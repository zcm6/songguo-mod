package com.songguomusic.app.player

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemFavoriteIdentityTest {
    private val track = Song(72, "Track", "Artist", "", 0, 0, null, 0, 0,
        source = MusicSource.QQ, remoteId = "003TrackABC", platformData = mapOf("songid" to "42"))

    @Test fun neteaseRatingUsesProviderIdAndRejectsInvalidRemoteId() {
        val netease = track.copy(source = MusicSource.NETEASE, remoteId = "123")
        assertTrue(systemSongIsFavorite(netease, emptySet(), setOf(123L), emptySet()))
        assertFalse(systemSongIsFavorite(netease, emptySet(), setOf(netease.id), emptySet()))
        assertFalse(systemSongIsFavorite(netease.copy(remoteId = "bad"), emptySet(), setOf(netease.id), emptySet()))
    }

    @Test fun systemMediaIdAndNativeRowMustBothMatch() {
        val conflict = track.copy(platformData = mapOf("songid" to "43"))
        val target = SystemFavoriteTarget(track.stableKey, track.platformRowKey(), "owner", "login")
        val state = SystemFavoriteState(target, false)
        assertTrue(state.matches(track, track.stableKey, track.platformRowKey()))
        assertFalse(state.matches(conflict, track.stableKey, track.platformRowKey()))
        assertFalse(state.matches(track, track.stableKey, conflict.platformRowKey()))
        assertFalse(state.matches(track, "old-media", track.platformRowKey()))
        assertFalse(SystemFavoriteState.Empty.matches(track, track.stableKey, track.platformRowKey()))
    }

    @Test fun explicitRatingIsIdempotentAndRequiresKnownOwnerBoundState() {
        val target = SystemFavoriteTarget("media", "row", "A", "login")
        for (liked in listOf(true, false)) {
            val state = SystemFavoriteState(target, liked)
            assertFalse(state.needsWrite(target, liked))
            assertTrue(state.needsWrite(target, !liked))
            assertTrue(runCatching { state.needsWrite(target.copy(owner = "B"), !liked) }.isFailure)
            assertTrue(runCatching { state.needsWrite(target.copy(generation = "new"), !liked) }.isFailure)
            assertTrue(runCatching { state.copy(liked = null).needsWrite(target, liked) }.isFailure)
        }
    }

    @Test fun currentItemRatingFollowsPublishedTrackAcrossNormalSwitches() {
        val controller = SystemRatingHistory()
        val a = SystemFavoriteTarget("A", "row-A", "account", "login")
        val b = a.copy(songKey = "B", rowKey = "row-B")
        for (current in listOf(a, b, a)) {
            controller.publish(current)
            assertTrue(controller.accepts(null, current))
            assertTrue(controller.accepts(current.songKey, current))
            val stale = if (current == a) b else a
            assertFalse(controller.accepts(null, stale))
            assertFalse(controller.accepts(stale.songKey, current))
        }
    }

    @Test fun standardRatingsRequireAnUnambiguousPublishedAccountAndRow() {
        val a = SystemFavoriteTarget("same-media", "row", "A", "gen1")
        for (b in listOf(a.copy(rowKey = "other-row"), a.copy(owner = "B"), a.copy(generation = "gen2"))) {
            val controller = SystemRatingHistory()
            controller.publish(a)
            assertTrue(controller.accepts(null, a))
            assertTrue(controller.accepts(a.songKey, a))
            controller.publish(b)
            assertFalse(controller.accepts(null, b))
            assertFalse(controller.accepts(b.songKey, b))
            val next = b.copy(songKey = "next-media")
            controller.publish(next)
            assertFalse(controller.accepts(a.songKey, next))
            assertTrue(controller.accepts(next.songKey, next))
            assertTrue(controller.accepts(null, next))
            controller.publish(a)
            assertFalse(controller.accepts(null, a))
            assertFalse(controller.accepts(a.songKey, a))
        }
    }

    @Test fun legacyIndexAndSearchIndexLightTheSameHeart() {
        assertTrue(systemSongIsFavorite(track, emptySet(), emptySet(), setOf("QQ:42")))
        val saved = track.copy(remoteId = "00042", platformData = mapOf("songmid" to "003TrackABC"))
        assertTrue(systemSongIsFavorite(saved, emptySet(), emptySet(), setOf("QQ:003TrackABC")))
        assertTrue(systemSongIsFavorite(saved, emptySet(), emptySet(), setOf("QQ:00042")))
    }

    @Test fun localSurrogatesConflictingIdsAndOtherSourcesCannotLightTheHeart() {
        val index = setOf("QQ:42")
        val surrogate = track.copy(id = 42, remoteId = null, platformData = emptyMap())
        val conflict = track.copy(remoteId = "42", platformData = mapOf("songid" to "43"))
        assertFalse(systemSongIsFavorite(surrogate, emptySet(), emptySet(), index))
        assertFalse(systemSongIsFavorite(conflict, emptySet(), emptySet(), index))
        assertFalse(systemSongIsFavorite(track.copy(source = MusicSource.QISHUI, remoteId = "42"), emptySet(), emptySet(), index))
    }
}
