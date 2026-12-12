package com.songguomusic.app.player

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.RemoteMusicRepository.PlaybackResolution
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqVipQueuePlaybackTest {
    private val legacy = Song(
        id = 9001L, title = "Selected row", artist = "Artist", album = "Album", albumId = 7L,
        durationMs = 0L, path = null, dateAddedSec = 12L, track = 3, source = MusicSource.QQ, remoteId = "42",
        platformData = mapOf("songmid" to "42", "album_mid" to "001AlbumABC", "playback_old" to "stale"),
        remoteStreamUrl = "https://example.invalid/old", remoteHeaders = mapOf("X-Fixture" to "old"),
        externalPlaybackUri = "https://example.invalid/external", isTrial = true,
    )
    private val observed = legacy.copy(id = 42L, remoteId = "003TrackABC", title = "Service title", durationMs = 190_000L,
        platformData = mapOf("songid" to "42", "songmid" to "003TrackABC", "pay_play" to "1"),
        remoteStreamUrl = null, remoteHeaders = emptyMap(), externalPlaybackUri = null, isTrial = false)
    private val denial = PlaybackResolution(null, "需要会员", observedSong = observed, vipRequired = true)

    @Test fun matchingDenialUpdatesAnUnmarkedLegacyRowAndRetiresItsOldTransport() {
        val queue = listOf(observed, legacy, legacy.copy(title = "Another occurrence"))
        val metadata = requireNotNull(denial.qqVipDeniedMetadata(queue[1], queue))
        assertTrue(denial.deniesQqVip(queue[1], queue))
        assertEquals(legacy.stableKey, metadata.stableKey)
        assertEquals(legacy.id, metadata.id)
        assertEquals(legacy.remoteId, metadata.remoteId)
        assertEquals(legacy.title, metadata.title)
        assertEquals(legacy.track, metadata.track)
        assertEquals("1", metadata.platformData["pay_play"])
        assertEquals("003TrackABC", metadata.platformData["songmid"])
        assertEquals("001AlbumABC", metadata.platformData["album_mid"])
        assertNull(metadata.platformData["playback_old"])
        assertNull(metadata.remoteStreamUrl)
        assertNull(metadata.externalPlaybackUri)
        assertTrue(metadata.remoteHeaders.isEmpty())
        assertFalse(metadata.isTrial)
    }

    @Test fun ordinaryFailureMissingObservationAndConflictingRecordingsCannotTriggerSkipping() {
        val other = observed.copy(platformData = observed.platformData + ("songid" to "43"))
        assertEquals(observed.stableKey, other.stableKey)
        val queue = listOf(observed, other)
        listOf(
            PlaybackResolution(null, "需要会员", observedSong = observed),
            denial.copy(observedSong = null),
            denial.copy(observedSong = other),
            denial.copy(observedSong = observed.copy(source = MusicSource.KUGOU)),
            denial.copy(externalStarted = true),
        ).forEach { result -> assertFalse(result.deniesQqVip(observed, queue)) }
        assertFalse(denial.deniesQqVip(observed.copy(source = MusicSource.NETEASE), queue))
        val midOnly = observed.copy(platformData = mapOf("songmid" to "003TrackABC"))
        assertFalse(denial.deniesQqVip(midOnly, queue + midOnly))
    }

    @Test fun currentFullStreamAndPreviewKeepTheirOwnUrlHeadersAndTrialScope() {
        val queue = listOf(legacy)
        listOf(false, true).forEach { trial ->
            val returned = observed.copy(remoteStreamUrl = "https://example.invalid/current-$trial",
                remoteHeaders = mapOf("X-Fixture" to "current"), isTrial = trial)
            val playable = requireNotNull(authorizedQqQueueSong(legacy, returned, queue, 1L, 1L))
            assertEquals(legacy.stableKey, playable.stableKey)
            assertEquals(returned.remoteStreamUrl, playable.remoteStreamUrl)
            assertEquals(returned.remoteHeaders, playable.remoteHeaders)
            assertEquals(trial, playable.isTrial)
            assertFalse(denial.copy(song = returned).deniesQqVip(legacy, queue))
        }
        assertNull(authorizedQqQueueSong(legacy, observed, queue, 1L, 1L))
        assertNull(authorizedQqQueueSong(legacy, observed.copy(remoteStreamUrl = "content://media/external/audio/42"), queue, 1L, 1L))
        val wrongSource = observed.copy(source = MusicSource.KUGOU, remoteStreamUrl = "https://example.invalid/other")
        assertNull(authorizedQqQueueSong(legacy, wrongSource, queue, 1L, 1L))
        assertNull(authorizedQqQueueSong(wrongSource, wrongSource, listOf(wrongSource), 1L, 1L))
    }

    @Test fun onlyTheAuthorizedInstalledOccurrenceCanCreateATimedQqRecent() {
        val denied = requireNotNull(denial.qqVipDeniedMetadata(legacy, listOf(legacy)))
        val playable = requireNotNull(authorizedQqQueueSong(legacy,
            observed.copy(remoteStreamUrl = "https://example.invalid/current"), listOf(legacy), 1L, 1L))
        assertFalse(canRecordRecentQueueSelection(denied, false, denied.stableKey, denied.platformRowKey()))
        assertFalse(canRecordRecentQueueSelection(playable, false, null, null))
        assertFalse(canRecordRecentQueueSelection(playable, false, playable.stableKey, "another-row"))
        assertFalse(canRecordRecentQueueSelection(playable, false, "another-media", playable.platformRowKey()))
        assertTrue(canRecordRecentQueueSelection(playable, false, playable.stableKey, playable.platformRowKey()))
    }

    @Test fun listLoopAndRepeatOneTryEachRealOccurrenceOnceAfterOneGracePeriod() = runBlocking<Unit> {
        for (mode in listOf(PlayMode.LIST_LOOP, PlayMode.REPEAT_ONE)) {
            val action = QqVipQueueAdvance()
            val uids = listOf("first copy", "middle", "second copy")
            val navigator = ShuffleQueueNavigator(Random(7))
            val visited = mutableListOf(2)
            val waits = mutableListOf<Long>()
            var notices = 0
            for (attempt in uids.indices) {
                val index = visited.last()
                val next = action.nextAfterDenial(uids[index], uids, { index }, { true }, mode, navigator,
                    postNotice = { notices++ }, wait = { waits.add(it) })
                if (attempt == uids.lastIndex) assertNull(next) else visited += requireNotNull(next)
            }
            assertEquals(listOf(2, 0, 1), visited)
            assertEquals(listOf(3_000L), waits)
            assertEquals(1, notices)
            assertNull(action.nextAfterDenial(uids[2], uids, { 2 }, { true }, mode, navigator,
                postNotice = { error("Duplicate notice") }, wait = { error("Duplicate wait") }))
        }
    }

    @Test fun shuffleUsesItsRetainedForwardHistoryAndStopsAfterAllRealEntries() = runBlocking<Unit> {
        val uids = listOf("a", "b", "c", "d")
        val navigator = ShuffleQueueNavigator(Random(11))
        val path = listOf(0, 2, 0, 2, 3)
        navigator.reset(uids.size, path.first())
        path.zipWithNext().forEach { (from, to) -> navigator.select(uids.size, from, to) }
        path.asReversed().zipWithNext().forEach { (from, to) -> assertEquals(to, navigator.previous(uids.size, from)) }
        val action = QqVipQueueAdvance()
        val visited = mutableListOf(0)
        var notices = 0
        var waits = 0
        for (attempt in uids.indices) {
            val index = visited.last()
            val next = action.nextAfterDenial(uids[index], uids, { index }, { true }, PlayMode.SHUFFLE, navigator,
                postNotice = { notices++ }, wait = { waits++ })
            if (attempt == uids.lastIndex) assertNull(next) else visited += requireNotNull(next)
        }
        assertEquals(listOf(0, 2, 3, 1), visited)
        assertEquals(1, notices)
        assertEquals(1, waits)
    }

    @Test fun disabledSkippingSingleItemAndReauthorizationWithoutAdvanceStillReportTheDenial() = runBlocking<Unit> {
        val navigator = ShuffleQueueNavigator(Random(14))
        var notices = 0
        suspend fun deny(action: QqVipQueueAdvance, uids: List<String>, enabled: Boolean) = action.nextAfterDenial(
            uids.first(), uids, { 0 }, { enabled }, PlayMode.REPEAT_ONE, navigator, postNotice = { notices++ },
            wait = { error("No advance scheduled") },
        )
        assertNull(deny(QqVipQueueAdvance(), listOf("one", "two"), false))
        assertNull(deny(QqVipQueueAdvance(), listOf("one"), true))
        assertNull(deny(QqVipQueueAdvance(allowAdvance = false), listOf("one", "two"), true))
        assertEquals(3, notices)
    }

    @Test fun settingRequestAccountAndSelectedUidAreCheckedAgainAfterTheGracePeriod() = runBlocking<Unit> {
        val navigator = ShuffleQueueNavigator(Random(17))
        val original = listOf("one", "two")
        val selection = PendingQueueSelection(10L, original[0], 7L)
        for (change in listOf("setting", "request", "account", "uid")) {
            var enabled = true
            var request = 10L
            var account = 7L
            var uids = original
            var notices = 0
            val next = QqVipQueueAdvance().nextAfterDenial(original[0], original,
                { selection.index(request, account, uids, 0) }, { enabled }, PlayMode.LIST_LOOP, navigator,
                postNotice = { notices++ }, wait = { duration ->
                    assertEquals(3_000L, duration)
                    when (change) {
                        "setting" -> enabled = false
                        "request" -> request++
                        "account" -> account++
                        "uid" -> uids = listOf("replacement", "two")
                        else -> error("Unknown change: $change")
                    }
                })
            assertNull(change, next)
            assertEquals(1, notices)
        }
        assertNull(QqVipQueueAdvance().nextAfterDenial(original[0], original,
            { selection.index(11L, 7L, original, 0) }, { true }, PlayMode.LIST_LOOP, navigator,
            postNotice = { error("Notice for obsolete selection") }, wait = { error("Obsolete wait") }))
    }

    @Test(timeout = 5_000L) fun pauseOrReplacementCancelsTheAttachedDelayAndCannotAdvanceTheNewSelection() = runBlocking<Unit> {
        for (wholeSelection in listOf(false, true)) {
            val action = QqVipQueueAdvance()
            val waiting = CompletableDeferred<Unit>()
            var notices = 0
            var advances = 0
            val resolving = async(start = CoroutineStart.LAZY) {
                val next = action.nextAfterDenial("a", listOf("a", "b"), { 0 }, { true }, PlayMode.LIST_LOOP,
                    ShuffleQueueNavigator(), postNotice = { notices++ }, wait = {
                        waiting.complete(Unit)
                        awaitCancellation()
                    })
                if (next != null) advances++
            }
            action.attach(resolving)
            resolving.start()
            waiting.await()
            action.cancel(wholeSelection)
            resolving.join()
            assertTrue(resolving.isCancelled)
            assertFalse(action.canAdvance)
            assertEquals(1, notices)
            assertEquals(0, advances)
        }
    }

    @Test(timeout = 5_000L) fun latePrefetchedQqResultCannotReplaceFailedNewAccountResolution() = runBlocking<Unit> {
        val accounts = PlaybackAuthorities()
        val oldOwner = accounts.owner(observed)
        val stream = observed.copy(remoteStreamUrl = "https://example.invalid/old")
        val cached = NeighborAudioResolution(observed.neighborAudioIdentity(), stream, oldOwner, "old", "old-key", 0L)
        val oldStarted = CompletableDeferred<Unit>()
        val oldReturns = CompletableDeferred<Unit>()
        val replacementFailed = CompletableDeferred<Unit>()
        val installed = mutableListOf<Song>()
        val read = async {
            accounts.qqReads.read(selected = { true }) { revision ->
                val result = if (revision == oldOwner.revision) {
                    oldStarted.complete(Unit)
                    withContext(NonCancellable) { oldReturns.await() }
                    PlaybackResolution(cached.song, null)
                } else {
                    assertFalse(cached.isUsableFor(observed, accounts.owner(observed), 100L))
                    replacementFailed.complete(Unit)
                    PlaybackResolution(null, "新账号未获授权")
                }
                result.song?.let {
                    authorizedQqQueueSong(observed, it, listOf(observed), revision, accounts.qqReads.revision)
                        ?.let(installed::add)
                }
            }
        }
        oldStarted.await()
        assertTrue(accounts.invalidate(setOf(MusicSource.QQ)))
        replacementFailed.await()
        oldReturns.complete(Unit)
        read.await()
        assertTrue(installed.isEmpty())
    }

    @Test(timeout = 5_000L) fun ordinaryAccountRefreshRetriesAtTheLatestPositionForBothPlayAndPausedPreparation() = runBlocking<Unit> {
        val account = PlatformSession(MusicSource.QQ, loggedIn = true, writeReady = true, vipKnown = false, vipType = 0)
        assertFalse(sameQqPlaybackAccount(account, account.copy(vipKnown = true)))
        for (autoplay in listOf(true, false)) {
            val reads = QqPlaybackAccountReads()
            val oldStarted = CompletableDeferred<Unit>()
            val oldReturns = CompletableDeferred<Unit>()
            val installed = CompletableDeferred<Unit>()
            val revisions = mutableListOf<Long>()
            val installedItems = mutableListOf<Triple<Int, Long, Boolean>>()
            val uid = "selected occurrence"
            var queue = listOf("other copy", uid)
            var index = 1
            var position = 9_000L
            val owner = async {
                reads.read({ queue.getOrNull(index) == uid }) { revision ->
                    revisions.add(revision)
                    val selection = PendingQueueSelection(12L, uid, revision)
                    if (revision == 0L) {
                        oldStarted.complete(Unit)
                        // An obsolete transport may still return after the new session grants the track.
                        withContext(NonCancellable) { oldReturns.await() }
                    }
                    val live = selection.index(12L, reads.revision, queue, index) ?: return@read
                    installedItems.add(Triple(live, position, autoplay))
                    installed.complete(Unit)
                }
            }
            oldStarted.await()
            queue = queue.reversed()
            index = 0
            position = 37_000L
            assertTrue(reads.accountChanged())
            assertTrue(reads.accountChanged())
            installed.await()
            oldReturns.complete(Unit)
            owner.await()
            assertEquals(listOf(0L, 2L), revisions)
            assertEquals(listOf(Triple(0, 37_000L, autoplay)), installedItems)
            assertFalse(reads.accountChanged())
        }
    }

    @Test(timeout = 5_000L) fun aReturningMiniPlayerReadCannotClearTheNewQueueSelectionWaitingForItsAccount() = runBlocking<Unit> {
        val reads = QqPlaybackAccountReads()
        val miniStarted = CompletableDeferred<Unit>()
        val miniReturns = CompletableDeferred<Unit>()
        val replacementStarted = CompletableDeferred<Unit>()
        var selected = "first occurrence"
        val installed = mutableListOf<String>()
        val first = async {
            reads.read({ selected == "first occurrence" }) { revision ->
                miniStarted.complete(Unit)
                miniReturns.await()
                if (selected == "first occurrence" && revision == reads.revision) installed.add(selected)
            }
        }
        miniStarted.await()
        selected = "replacement occurrence"
        assertFalse(reads.accountChanged())
        val second = async {
            reads.read({ selected == "replacement occurrence" }) { revision ->
                if (revision == 1L) {
                    replacementStarted.complete(Unit)
                    awaitCancellation()
                }
                installed.add(selected)
            }
        }
        replacementStarted.await()
        miniReturns.complete(Unit)
        first.await()
        assertTrue(reads.accountChanged())
        second.await()
        assertEquals(listOf("replacement occurrence"), installed)
    }

    @Test(timeout = 5_000L) fun pauseAndAConcludedVipDecisionCannotBeRestartedByTheNextAccount() = runBlocking<Unit> {
        for (inGracePeriod in listOf(false, true)) {
            val reads = QqPlaybackAccountReads()
            val advance = QqVipQueueAdvance()
            val waiting = CompletableDeferred<Unit>()
            var count = 0
            val owner = async(start = CoroutineStart.LAZY) {
                reads.read({ true }) {
                    count++
                    if (inGracePeriod) {
                        reads.finishRead(currentCoroutineContext().job)
                        val next = advance.nextAfterDenial("a", listOf("a", "b"), { 0 }, { true }, PlayMode.LIST_LOOP,
                            ShuffleQueueNavigator(), postNotice = {}, wait = { waiting.complete(Unit); awaitCancellation() })
                        assertNull(next)
                    } else {
                        waiting.complete(Unit)
                        awaitCancellation()
                    }
                }
            }
            advance.attach(owner)
            owner.start()
            waiting.await()
            if (!inGracePeriod) owner.cancel()
            assertFalse(reads.accountChanged())
            advance.cancel(wholeSelection = true)
            owner.join()
            assertTrue(owner.isCancelled)
            assertEquals(1, count)
        }
    }

    @Test(timeout = 5_000L) fun accountRefreshDuringAnAutomaticSuccessorReadKeepsTheSameAdvanceAndNotice() = runBlocking<Unit> {
        val reads = QqPlaybackAccountReads()
        val advance = QqVipQueueAdvance()
        val rows = listOf("a", "b", "c")
        val navigator = ShuffleQueueNavigator()
        var index = 0
        var notices = 0
        var waits = 0
        suspend fun next() = advance.nextAfterDenial(rows[index], rows, { index }, { true }, PlayMode.LIST_LOOP,
            navigator, postNotice = { notices++ }, wait = { waits++ })
        index = requireNotNull(next())
        assertEquals(1, index)
        val readingSuccessor = CompletableDeferred<Unit>()
        val owner = async(start = CoroutineStart.LAZY) {
            reads.read({ advance.canAdvance && index == 1 }) { revision ->
                if (revision == 0L) {
                    readingSuccessor.complete(Unit)
                    awaitCancellation()
                }
                reads.finishRead(currentCoroutineContext().job)
                index = requireNotNull(next())
            }
        }
        advance.attach(owner)
        owner.start()
        readingSuccessor.await()
        assertTrue(reads.accountChanged())
        owner.await()
        assertEquals(2, index)
        assertEquals(1, notices)
        assertEquals(1, waits)
    }

    @Test fun onlyPlaybackAccountAndEntitlementChangesRetireQqEvidence() {
        val account = PlatformSession(MusicSource.QQ, loggedIn = true, writeReady = true, userId = "fixture-owner",
            vipKnown = true, vipType = 1, credentialGeneration = "fixture-session")
        assertTrue(sameQqPlaybackAccount(account, account.copy(nickname = "New display name", message = "Refreshed")))
        listOf(account.copy(userId = "other"), account.copy(credentialGeneration = "other"), account.copy(vipKnown = false),
            account.copy(vipType = 0), account.copy(writeReady = false), account.copy(loggedIn = false), null).forEach {
            assertFalse(sameQqPlaybackAccount(account, it))
        }
    }
}
