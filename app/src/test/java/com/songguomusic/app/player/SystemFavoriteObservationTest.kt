package com.songguomusic.app.player

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemFavoriteObservationTest {
    private val song = Song(1, "曲目", "歌手", "", 0, 0, null, 0, 0, source = MusicSource.QISHUI, remoteId = "42")
    private fun state(
        item: Song = song, owner: String? = "100", generation: String? = "login", liked: Boolean? = null,
    ) = SystemFavoriteState(SystemFavoriteTarget(item.stableKey, item.platformRowKey(), owner, generation), liked)

    @Test fun updatingTheSameRecordingKeepsTheConfirmedRatingAndTheCommandIdentity() = runBlocking {
        var subscriptions = 0
        val known = state(liked = true)
        val frames = observeSystemFavorites(
            flowOf(song, song.copy(durationMs = 233000), song.copy(title = "新标题")),
            states = { subscriptions++; flowOf(known) },
            restore = { error("already known") }, refresh = { error("already known") }, waitForForeground = {},
        ).toList()
        assertEquals(1, subscriptions)
        assertEquals(listOf(SystemFavoriteState.Empty, known), frames)
    }

    @Test fun diskOrForegroundConfirmationPreventsASecondReadIncludingForUnlikedSongs() = runBlocking {
        for (liked in listOf(false, true)) {
            val restoring = CompletableDeferred<Unit>()
            val published = CompletableDeferred<Unit>()
            var refreshes = 0
            val frames = withTimeout(5_000) {
                observeSystemFavorites(flowOf(song), states = {
                    flow {
                        emit(state())
                        restoring.await()
                        emit(state(liked = liked))
                        published.complete(Unit)
                    }
                }, restore = { restoring.complete(Unit) }, refresh = { refreshes++ },
                    waitForForeground = { published.await() }).toList()
            }
            assertEquals(0, refreshes)
            assertEquals(state(liked = liked), frames.last())
        }
    }

    @Test fun serviceAloneRecoversUnknownRatingsAndLetsTheConfirmingReadFinish() = runBlocking {
        for (source in listOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) {
            val item = song.copy(source = source)
            val read = CompletableDeferred<Unit>()
            val published = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val frames = withTimeout(5_000) {
                observeSystemFavorites(flowOf(item), states = {
                    flow {
                        emit(state(item))
                        read.await()
                        emit(state(item, liked = false))
                        published.complete(Unit)
                    }
                }, restore = { events += "restore" }, refresh = {
                    events += "read"
                    read.complete(Unit)
                    published.await()
                    events += "persist"
                }, waitForForeground = {}).toList()
            }
            assertEquals(listOf("restore", "read", "persist"), events)
            assertEquals(state(item, liked = false), frames.last())
        }
    }

    @Test fun replacementLoginCancelsTheOldLookupEvenWithTheSameAccountId() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        var restores = 0
        var reads = 0
        val frames = withTimeout(5_000) {
            observeSystemFavorites(flowOf(song), states = {
                flow {
                    emit(state(generation = "first"))
                    waiting.await()
                    emit(state(generation = "second"))
                }
            }, restore = { restores++ }, refresh = { reads++ }, waitForForeground = {
                if (waiting.complete(Unit)) awaitCancellation()
            }).toList()
        }
        assertEquals(2, restores)
        assertEquals(1, reads)
        assertEquals(state(generation = "second"), frames.last())
    }

    @Test fun aConflictingQqRowCancelsThePreviousLookupEvenWhenMediaIdStaysTheSame() = runBlocking {
        val first = song.copy(source = MusicSource.QQ, remoteId = "003TrackABC", platformData = mapOf("songid" to "42"))
        val second = first.copy(platformData = mapOf("songid" to "43"))
        val waiting = CompletableDeferred<Unit>()
        val reads = mutableListOf<String>()
        val frames = withTimeout(5_000) {
            observeSystemFavorites(flow {
                emit(first)
                waiting.await()
                emit(second)
            }, states = { flowOf(state(it)) }, restore = {}, refresh = { reads += it.platformRowKey() },
                waitForForeground = { if (waiting.complete(Unit)) awaitCancellation() }).toList()
        }
        assertEquals(listOf(second.platformRowKey()), reads)
        assertEquals(state(second), frames.last())
    }

    @Test fun guestInvalidAndUnboundTargetsCannotReadAccountFavorites() = runBlocking {
        val attempts = mutableListOf<String>()
        val frames = observeSystemFavorites(flowOf(song), states = {
            flowOf(state(owner = null), state(generation = null), state(item = song.copy(remoteId = "43")))
        }, restore = { attempts += "restore" }, refresh = { attempts += "remote" }, waitForForeground = {}).toList()
        assertTrue(attempts.isEmpty())
        assertTrue(frames.all { it.liked == null })
    }

    @Test fun aFailedLookupDoesNotPublishFalseOrLoopOnFurtherStateUpdates() = runBlocking {
        val failed = CompletableDeferred<Unit>()
        var reads = 0
        val frames = withTimeout(5_000) {
            observeSystemFavorites(flowOf(song), states = {
                flow {
                    emit(state())
                    failed.await()
                    emit(state(liked = true))
                    emit(state())
                }
            }, restore = { throw IOException("local snapshot unavailable") }, refresh = {
                reads++
                failed.complete(Unit)
                throw IOException("offline")
            }, waitForForeground = {}).toList()
        }
        assertEquals(1, reads)
        assertTrue(frames.none { it.liked == false })
        assertEquals(state(), frames.last())
    }
}
