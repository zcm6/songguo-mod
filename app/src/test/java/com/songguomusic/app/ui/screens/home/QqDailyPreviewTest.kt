package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.QqPlaybackBadgeObservations
import com.songguomusic.app.data.remote.RecommendationPreview
import com.songguomusic.app.data.remote.RemoteMusicRepository
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QqDailyPreviewTest {
    private val day = LocalDate.of(2026, 12, 9)
    private val first = RecommendationPreview("account-a", day, listOf("third", "first", "second"), true)

    @Test fun cardAndRowsRequireTheSameAccountDayAndOrderedTracks() {
        val displayed = first.songs.toList()
        assertSame(first, first.forAccountWindow("account-a", day))
        assertTrue(first.matchesQqDailyBatch("account-a", day, displayed))
        for (owner in listOf(null, "", "account-b")) {
            assertNull(first.forAccountWindow(owner, day))
            assertFalse(first.matchesQqDailyBatch(owner, day, displayed))
        }
        assertFalse(first.matchesQqDailyBatch("account-a", day.plusDays(1), displayed))
        assertFalse(first.matchesQqDailyBatch("account-a", day, displayed.reversed()))
        assertFalse(first.matchesQqDailyBatch("account-a", day, listOf("third", "other", "second")))
    }

    @Test fun aPlaybackBadgeCanChangeOnTheSelectedDailyRowWhileItsOriginalBatchStillMatches() = runBlocking {
        val selected = Song(9, "推荐曲目", "歌手", "专辑", 1, 180_000, null, 0, 2, MusicSource.QQ, remoteId = "9")
        val other = selected.copy(id = 7, remoteId = "7", track = 1)
        val batch = RecommendationPreview("42", day, listOf(other, selected), true)
        val session = PlatformSession(MusicSource.QQ, true, true, userId = "42", credentialGeneration = "fixture")
        val evidence = QqPlaybackBadgeObservations()
        val observed = selected.copy(platformData = mapOf("pay_play" to "1"))
        evidence.record("42", "fixture", selected, RemoteMusicRepository.PlaybackResolution(null, observedSong = observed, vipRequired = true))

        val badgeRows = evidence.applyTo(flowOf(batch.songs), flowOf(session)).first()
        assertSame(other, badgeRows.first())
        assertEquals("1", badgeRows[1].platformData["pay_play"])
        assertSame(selected, batch.songs[1])
        assertNull(selected.platformData["pay_play"])
        assertTrue(batch.matchesQqDailyBatch("42", day, batch.songs))
        assertFalse(batch.matchesQqDailyBatch("42", day, badgeRows))
    }

    @Test fun anEmptyDailyPlaylistStillHasAnOwnerAndDate() {
        val empty = first.copy(songs = emptyList())
        val missing: RecommendationPreview<String>? = null
        assertTrue(empty.matchesQqDailyBatch("account-a", day, emptyList()))
        assertFalse(empty.matchesQqDailyBatch("account-b", day, emptyList()))
        assertFalse(empty.matchesQqDailyBatch("account-a", day.minusDays(1), emptyList()))
        assertFalse(missing.matchesQqDailyBatch("account-a", day, emptyList()))
    }

    @Test fun homeKeepsTheVerifiedPreviewDuringLoadAndFollowsARefreshOrRevocation() = runBlocking {
        val previews = MutableStateFlow<RecommendationPreview<String>?>(first)
        val completeLoad = CompletableDeferred<Unit>()
        val published = mutableListOf<RecommendationPreview<String>?>()
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            observeQqDailyPreview("account-a", day, previews, load = { completeLoad.await() }) { published.add(it) }
        }
        try {
            assertEquals(first, published.last())
            completeLoad.complete(Unit)
            yield()
            val replacement = first.copy(songs = listOf("new", "third"))
            previews.value = replacement
            yield()
            assertEquals(replacement, published.last())
            assertFalse(previews.value.matchesQqDailyBatch("account-a", day, first.songs))
            assertTrue(previews.value.matchesQqDailyBatch("account-a", day, replacement.songs))
            previews.value = first.copy(songs = emptyList())
            yield()
            assertEquals(emptyList<String>(), published.last()?.songs)
            previews.value = null
            yield()
            assertNull(published.last())
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun failedInitialReadCanRecoverAndOtherAccountsOrDatesNeverReachTheCard() = runBlocking {
        val previews = MutableStateFlow<RecommendationPreview<String>?>(first.copy(accountId = "account-b"))
        val published = mutableListOf<RecommendationPreview<String>?>()
        val observer = launch(start = CoroutineStart.UNDISPATCHED) {
            observeQqDailyPreview("account-a", day, previews, load = { error("fixture read refused") }) { published.add(it) }
        }
        try {
            assertEquals(listOf<RecommendationPreview<String>?>(null), published)
            previews.value = first
            yield()
            assertEquals(first, published.last())
            previews.value = first.copy(windowDate = day.plusDays(1))
            yield()
            assertNull(published.last())
            previews.value = first.copy(accountId = "account-b")
            yield()
            assertTrue(published.filterNotNull().all { it == first })
        } finally {
            observer.cancelAndJoin()
        }
    }
}
