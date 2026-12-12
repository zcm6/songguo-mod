package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.data.prefs.RecentSession
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.data.remote.RemoteMusicRepository.PlaybackResolution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentPlaybackRestoreTest {
    private val first = Song(11, "First", "Singer", "", 0, 180_000, null, 0, 0,
        source = MusicSource.QQ, remoteId = "003OldTrack")
    private val target = first.copy(id = 22, title = "Target", remoteId = "003TargetTrack")
    private val session = RecentSession("QQ", listOf(first.id, target.id), 1, 23_000, 1, listOf(first, target))

    @Test fun playerOpensOnlyAfterRequestedTrackResolvesAndQueueStarts() = runBlocking {
        val startedLookup = CompletableDeferred<Unit>()
        val response = CompletableDeferred<PlaybackResolution>()
        val events = mutableListOf<String>()
        val task = async {
            if (restoreRecentPlayback(session, { error("unexpected local lookup") }, { song ->
                    assertEquals(target, song)
                    startedLookup.complete(Unit)
                    response.await()
                }, { true }) { queue, playable ->
                    assertEquals(1, queue.index)
                    assertEquals(target.stableKey, playable?.stableKey)
                    events += "start"
                    true
                }) events += "open"
        }
        startedLookup.await()
        assertTrue(events.isEmpty())
        response.complete(PlaybackResolution(target.copy(remoteStreamUrl = "https://example.invalid/track")))
        task.await()
        assertEquals(listOf("start", "open"), events)
    }

    @Test fun queueRejectionKeepsThePlayerClosed() = runBlocking {
        val opened = restoreRecentPlayback(session, { emptyList() }, { PlaybackResolution(target) }, { true }) { _, _ -> false }
        assertFalse(opened)
    }

    @Test fun unavailableSongReportsTheSourceReasonWithoutReplacingPlayback() {
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking {
                restoreRecentPlayback(session, { emptyList() }, { PlaybackResolution(null, "当前账号无法播放这首歌") },
                    { true }) { _, _ -> throw AssertionError("Queue was replaced") }
            }
        }
        assertEquals("当前账号无法播放这首歌", error.message)
    }

    @Test fun changingAccountOrQueueWhileResolvingDiscardsTheResponse() = runBlocking {
        var current = true
        val opened = restoreRecentPlayback(session, { emptyList() }, {
            current = false
            PlaybackResolution(target)
        }, { current }) { _, _ -> throw AssertionError("Stale target started") }
        assertFalse(opened)
    }

    @Test fun resolverReturningADifferentSongCannotOpenItsPlayer() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                restoreRecentPlayback(session, { emptyList() }, { PlaybackResolution(first) }, { true }) { _, _ ->
                    throw AssertionError("Wrong track started")
                }
            }
        }
    }

    @Test fun numericQqHistoryCanResumeWithTheVerifiedMid() = runBlocking {
        val stored = target.copy(remoteId = "42")
        val refreshed = target.copy(id = 735L, platformData = mapOf("songid" to "42"),
            remoteStreamUrl = "https://example.invalid/42")
        val oldQueue = session.copy(songs = listOf(first, stored))
        assertTrue(restoreRecentPlayback(oldQueue, { emptyList() }, { PlaybackResolution(refreshed) }, { true }) { queue, playable ->
            assertSame(stored, queue.songs[queue.index])
            assertEquals(stored.id, playable?.id)
            assertEquals(stored.stableKey, playable?.stableKey)
            assertEquals(refreshed.remoteStreamUrl, playable?.remoteStreamUrl)
            assertEquals("42", playable?.platformData?.get("songid"))
            assertEquals(refreshed.remoteId, playable?.platformData?.get("songmid"))
            true
        })
    }

    @Test fun duplicateLegacyRowUsesItsOwnIndexAndTheQueuesVerifiedQqPair() = runBlocking {
        val selected = target.copy(id = 42, remoteId = "42", title = "Selected occurrence")
        val earlier = selected.copy(title = "Earlier occurrence")
        val pair = target.copy(platformData = mapOf("songid" to "42"))
        val songs = listOf(earlier, pair, selected)
        val saved = session.copy(songIds = songs.map(Song::id), songs = songs, index = 2)
        val fresh = target.copy(remoteStreamUrl = "https://example.invalid/current", remoteHeaders = mapOf("X-Track" to "42"))
        assertTrue(restoreRecentPlayback(saved, { emptyList() }, {
            assertSame(selected, it)
            PlaybackResolution(fresh)
        }, { true }) { queue, playable ->
            assertEquals(2, queue.index)
            assertSame(songs, queue.songs)
            assertEquals(selected.title, playable?.title)
            assertEquals(selected.stableKey, playable?.stableKey)
            assertEquals(fresh.remoteStreamUrl, playable?.remoteStreamUrl)
            assertEquals(fresh.remoteHeaders, playable?.remoteHeaders)
            true
        })
    }

    @Test fun competingQqPairsInEitherDirectionRejectTheResume() {
        val numeric = target.copy(remoteId = "42")
        val mid = target
        val pair = mid.copy(platformData = mapOf("songid" to "42"))
        for ((songs, resolved) in listOf(
            listOf(pair, pair.copy(remoteId = first.remoteId), numeric) to mid,
            listOf(pair, pair.copy(platformData = mapOf("songid" to "43")), mid) to numeric,
        )) {
            val saved = session.copy(songs = songs, songIds = songs.map(Song::id), index = 2)
            val error = assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    restoreRecentPlayback(saved, { emptyList() }, { PlaybackResolution(resolved) }, { true }) { _, _ ->
                        throw AssertionError("Ambiguous QQ track started")
                    }
                }
            }
            assertEquals("歌曲信息已变化，请重新选择", error.message)
        }
    }

    @Test fun conflictingQqQueuesDoNotInheritThePlaylistOrHideTheSavedQueue() {
        val historical = session.copy(accountOwner = "builtin:QQ|account:1",
            songs = listOf(first, target.copy(platformData = mapOf("songid" to "42"))))
        val stored = PlaybackSessionRepository.Session(historical.songIds, historical.index, historical.source,
            historical.positionMs, listOf(first, target.copy(platformData = mapOf("songid" to "43"))),
            playlistKey = "QQ:list", accountOwner = historical.accountOwner)
        val projected = recentPlaylistSession(historical, stored) { error("Unexpected artwork lookup") }
        assertNull(projected.playlistKey)
        assertEquals(listOf(null, "QQ:list"), recentWithSavedQueue(listOf(historical), stored) { null }.map { it.playlistKey })
    }

    @Test fun lateResolverExceptionAndExternalPlaybackDoNotStartAnInAppQueue() = runBlocking {
        var current = true
        assertFalse(restoreRecentPlayback(session, { emptyList() }, {
            current = false
            error("stale response")
        }, { current }) { _, _ -> error("Stale queue started") })
        assertFalse(restoreRecentPlayback(session, { emptyList() }, {
            PlaybackResolution(null, externalStarted = true)
        }, { true }) { _, _ -> error("External playback replaced the in-app queue") })
    }

    @Test fun sameMidWithConflictingNumericIdentityCannotReplacePlayback() {
        val oldQueue = session.copy(songs = listOf(first, target.copy(platformData = mapOf("songid" to "42"))))
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                restoreRecentPlayback(oldQueue, { emptyList() }, {
                    PlaybackResolution(target.copy(platformData = mapOf("songid" to "43")))
                }, { true }) { _, _ -> throw AssertionError("Conflicting song started") }
            }
        }
    }

    @Test fun qishuiHistoryRejectsInvalidForeignAndLocalRowsBeforeResolutionOrPlayback() {
        val local = target.copy(source = MusicSource.LOCAL, remoteId = null)
        val external = target.copy(source = MusicSource.SPOTIFY, externalPlaybackUri = "spotify:track:fixture")
        val invalidCatalog = target.copy(source = MusicSource.QISHUI, remoteId = null, remoteStreamUrl = "https://example.invalid/old")
        val mismatched = "歌曲来源与已保存的汽水歌单不一致，请从歌曲原音源重新选择"
        for ((row, playlistKey, reason) in listOf(
            Triple(local, "QISHUI:7", mismatched),
            Triple(external, "QISHUI:7", mismatched),
            Triple(invalidCatalog, null, requireNotNull(QishuiSongProvider.playbackUnavailableReason(invalidCatalog))),
        )) {
            val saved = session.copy(songIds = listOf(row.id), songs = listOf(row), index = 0, playlistKey = playlistKey)
            val failure = assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    restoreRecentPlayback(saved, { throw AssertionError("Unexpected local lookup") },
                        { throw AssertionError("Unavailable row reached resolver") }, { true }) { _, _ ->
                        throw AssertionError("Unavailable row replaced playback")
                    }
                }
            }
            assertEquals(reason, failure.message)
        }
        val validCatalog = target.copy(source = MusicSource.QISHUI, remoteId = "22", remoteStreamUrl = "https://example.invalid/old")
        val savedValid = session.copy(songIds = listOf(validCatalog.id), songs = listOf(validCatalog), index = 0, playlistKey = "QISHUI:7")
        val resolved = runBlocking {
            restoreRecentPlayback(savedValid, { error("Unexpected local lookup") }, { row ->
                PlaybackResolution(row.copy(remoteStreamUrl = "https://v1-luna.douyinvod.com/track.m4a"))
            }, { true }) { _, playable -> playable?.remoteStreamUrl == "https://v1-luna.douyinvod.com/track.m4a" }
        }
        assertTrue(resolved)
    }

    @Test fun validSelectedNeighborInAMixedHistoryResolvesOnlyItsOwnRecording() = runBlocking {
        val catalog = first.copy(source = MusicSource.QISHUI, remoteId = "11")
        val selected = target.copy(source = MusicSource.KUGOU, remoteId = "fixture-track")
        val rows = listOf(catalog, selected, catalog)
        val saved = session.copy(songs = rows, songIds = rows.map(Song::id), index = 1)
        val lookups = mutableListOf<Song>()
        val accepted = restoreRecentPlayback(saved, { error("Unexpected local lookup") }, { row ->
            lookups += row
            PlaybackResolution(row.copy(remoteStreamUrl = "https://example.invalid/neighbor"))
        }, { true }) { queue, playable ->
            assertEquals(saved.songs, queue.songs)
            assertEquals(saved.index, queue.index)
            assertEquals(selected.stableKey, playable?.stableKey)
            true
        }
        assertTrue(accepted)
        assertEquals(listOf(selected), lookups)
    }

    @Test fun oldLocalHistoryRestoresTheSelectedIdWithoutAnOnlineLookup() = runBlocking {
        val local = target.copy(source = MusicSource.LOCAL, remoteId = null)
        assertTrue(restoreRecentPlayback(session.copy(songs = emptyList(), playlistKey = "LOCAL:tracks"),
            { listOf(local) }, { error("unexpected online lookup") }, { true }) { queue, playable ->
            assertEquals(local, queue.songs[queue.index])
            assertNull(playable)
            true
        })
    }
}
