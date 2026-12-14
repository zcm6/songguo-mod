package com.songguomusic.app.player

import android.media.AudioManager
import androidx.media3.common.Player
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_RESOLVED_QUALITY_KEY
import com.songguomusic.app.data.model.PLAYBACK_UNAVAILABLE_QUALITIES_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import com.songguomusic.app.data.remote.PRIVATE_PLAYBACK_MARKER
import com.songguomusic.app.data.remote.NeteasePlaybackResponse
import com.songguomusic.app.data.remote.sessionExpired
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimaryPlaybackControllerTest {
    private val qq = song(1, MusicSource.QQ)
    private val netease = song(2, MusicSource.NETEASE)

    private fun song(id: Long, source: MusicSource) = Song(
        id = id, title = "Track $id", artist = "Artist", album = "Album", albumId = 0,
        durationMs = 180_000, path = null, dateAddedSec = 0, track = 0, source = source,
        remoteId = id.toString(),
    )

    /** Media3 and the OS are fakes. The timeline, authority and focus controllers are production code. */
    private class Deck(private val settings: PlaybackInterruptionSettings = PlaybackInterruptionSettings()) {
        var media: PrimaryMedia? = null
        var failed = false
        var positionReads = 0
        var overlap = false
        var playing = false
        var clears = 0
        var focusResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var requests = 0
        var abandons = 0
        var positionMs = 10_000L
        var bufferedMs = 50_000L
        val played = mutableListOf<String>()
        lateinit var focusEvent: (Int) -> Unit
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
            when (method.name) {
                "getMediaItemCount" -> if (media == null) 0 else 1
                "getPlaybackState" -> if (media == null || failed) Player.STATE_IDLE else Player.STATE_READY
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getPlayerError" -> null
                "getBufferedPosition" -> if (media == null) 0L else bufferedMs
                "getCurrentPosition" -> { positionReads++; positionMs }
                "getDuration" -> 180_000L
                "prepare" -> failed = false
                "getPlayWhenReady", "isPlaying" -> playing
                "pause", "stop" -> playing = false
                "clearMediaItems" -> { clears++; media = null }
                "play" -> { played += requireNotNull(media).stableKey; playing = true }
                else -> error("Unexpected player call ${method.name}")
            }
        } as Player
        val focus = SharedAudioFocusManager(
            createRequest = { callback ->
                focusEvent = callback
                PlaybackFocusRequest({ requests++; focusResult }) { abandons++ }
            },
            initialAllowConcurrent = false,
            onDuckScaleChanged = {},
            onFocusLost = { transient ->
                player.pause()
                transient && settings.canWatchAfterFocusLoss(failed, media != null)
            },
            onTransientFocusRegained = {},
        )
        val controller = PrimaryPlaybackController(
            PlaybackAuthorities(), focus, { player }, { media }, {}, { overlap },
        )

        fun start(): Boolean {
            if (!focus.acquireFocus()) return false
            player.play()
            return true
        }

        fun play(song: Song, uid: Long = 1L) {
            controller.advance()
            media = controller.identity(song, uid)
            player.prepare()
            assertTrue(start())
        }

        fun beginErrorRefresh(song: Song, uid: Long = 1L): Boolean {
            if (!controller.matches(song, uid)) return false
            failed = true
            controller.beginRefresh(if (player.playWhenReady) PlaybackStart(focus) else null)
            return true
        }
    }

    @Test fun changingQualityOrAccountInvalidatesCachedAuthorityInFlightWriterAndSilentUrl() {
        val source = MusicSource.NETEASE
        val scoped = netease.copy(
            remoteStreamUrl = "https://example.invalid/track.flac",
            platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated"),
        )
        val primary = neteaseAudioFingerprint(false, "7", "cookie", "4", "true")
        val dedicated = neteaseAudioFingerprint(true, "7", "cookie", "4", "true")
        assertTrue(primary != dedicated)
        for (switchAccount in listOf(true, false)) {
            val accounts = PlaybackAuthorities()
            val cache = ScopedPlaybackCache(accounts)
            val owner = accounts.owner(scoped)
            val quality = PlaybackQuality.LOSSLESS
            val old = cache.revision(source)
            val entry = PrewarmedOnlineUrl(scoped, owner, quality, 1L)
            val writer = Job()
            cache.transfer = source to writer
            cache.prewarmedOnlineUrls["uid"] = entry
            assertTrue(cache.publish(owner, old, quality, true, dedicated))
            assertEquals(dedicated, cache.authority(scoped, quality))
            assertNull(cache.authority(netease, quality))
            assertNull(cache.authority(scoped, PlaybackQuality.STANDARD))
            assertTrue(entry.matches(scoped, accounts, quality, 2L))
            assertFalse(entry.matches(scoped, accounts, PlaybackQuality.STANDARD, 2L))
            assertFalse(PrewarmedOnlineUrl(scoped.copy(isTrial = true), owner, quality, 1L)
                .matches(scoped, accounts, quality, 2L))
            val affected = setOf(source)
            cache.invalidate(affected)
            if (switchAccount) accounts.invalidate(affected)
            assertTrue(writer.isCancelled)
            assertTrue(cache.prewarmedOnlineUrls.isEmpty())
            assertNull(cache.authority(scoped, quality))
            assertFalse(cache.publish(owner, old, quality, true, dedicated))
            if (switchAccount) assertFalse(entry.matches(scoped, accounts, quality, 2L))
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun localToDedicatedFusionRetractsOnlyTheRevokedNextOccurrence() {
        val accounts = PlaybackAuthorities()
        val local = song(-42L, MusicSource.LOCAL).copy(localContentUri = "content://example/track")
        val owners = CrossfadeOwners(accounts.owner(local), accounts.owner(netease))
        val appended = PrimaryMedia(netease.stableKey, owners.incoming, 23L)
        val removed = mutableListOf<Int>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getMediaItemCount" -> 2
                "getCurrentMediaItemIndex" -> 0
                "removeMediaItem" -> removed.add(args!![0] as Int)
                else -> error("Unexpected player call " + method.name)
            }
        } as Player
        val affected = privatePlaybackSources(toggleChanged = false)
        assertTrue(owners.isCurrent(accounts))
        assertTrue(owners.involves(affected))
        accounts.invalidate(affected)
        assertTrue(accounts.isCurrent(owners.outgoing))
        assertFalse(owners.isCurrent(accounts))
        player.retractFusionItem(appended) { appended.copy(queueItemUid = 24L) }
        player.retractFusionItem(appended) { appended.copy(owner = accounts.owner(netease)) }
        assertTrue(removed.isEmpty())
        player.retractFusionItem(appended) { appended }
        assertEquals(listOf(1), removed)
    }

    @Test fun clearingQueueRevokesDelayedGrantAndPendingStart() {
        val deck = Deck()
        deck.focusResult = AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        val start = PlaybackStart(deck.focus)
        val request = deck.controller.advance(start)
        deck.media = deck.controller.identity(netease, 1L)
        assertFalse(deck.controller.startPending(request) { deck.start() })
        assertTrue(deck.focus.isDelayedFocusPending)
        val late = deck.focusEvent
        deck.controller.clearQueue()
        late(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(start.isAuthorized())
        assertFalse(deck.controller.startPending(request) { deck.start() })
        assertTrue(deck.played.isEmpty())
        assertEquals(1, deck.abandons)
        assertFalse(deck.focus.hasFocus || deck.focus.isDelayedFocusPending)
    }

    @Test fun transientLossDuringErrorRefreshWithAutoResumeEnabled() = verifyInterruptedErrorRefresh(true)

    @Test fun transientLossDuringErrorRefreshWithAutoResumeDisabled() = verifyInterruptedErrorRefresh(false)

    private fun verifyInterruptedErrorRefresh(autoResume: Boolean) = runBlocking {
        val deck = Deck(PlaybackInterruptionSettings(resumeAfterInterruption = autoResume))
        deck.play(netease)
        assertTrue(deck.beginErrorRefresh(netease))
        val request = deck.controller.request
        val pending = requireNotNull(deck.controller.pendingStart)
        assertTrue(pending.isAuthorized())
        val result = CompletableDeferred<Song>()
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) {
            deck.media = deck.controller.identity(result.await(), 1L)
            deck.player.prepare()
            assertFalse(deck.controller.startPending(request) { deck.start() })
            deck.controller.finishStart(request)
        }
        deck.focusEvent(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(pending.isAuthorized())
        assertNull(deck.controller.replacementStart(livePlayback = true))
        result.complete(netease.copy(remoteStreamUrl = "https://example.invalid/fresh"))
        refresh.join()
        assertFalse(deck.playing || deck.focus.hasFocus)
        assertEquals(1, deck.requests)
        assertEquals(listOf(netease.stableKey), deck.played)
        // A new explicit request can still play the refreshed resource.
        val explicit = deck.controller.advance(PlaybackStart(deck.focus))
        assertTrue(deck.controller.startPending(explicit) { deck.start() })
        assertEquals(2, deck.requests)
    }

    private fun Deck.beginInterruptedRefresh(): InterruptionResumeSession {
        play(netease)
        focusEvent(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val session = InterruptionResumeSession()
        val permit = session.begin(netease.stableKey, 0L, external = true)
        focusEvent(AudioManager.AUDIOFOCUS_GAIN)
        controller.beginRefresh(PlaybackStart(focus) {
            session.canResume(permit, media?.stableKey, 2_000L, pausedByUser = false) { true }
        })
        assertTrue(requireNotNull(controller.pendingStart).isAuthorized())
        return session
    }

    @Test fun unplugBeforeDedicatedExpiryCannotAutoplaySuccessfulMainAccountFallback() = runBlocking {
        for (code in listOf(301, 401)) {
            val deck = Deck()
            val session = deck.beginInterruptedRefresh()
            val expired = CompletableDeferred<NeteasePlaybackResponse>()
            val original = deck.media
            val fallback = launch(start = CoroutineStart.UNDISPATCHED) {
                if (!expired.await().sessionExpired) return@launch
                val start = deck.controller.replacementStart(deck.player.playWhenReady)
                deck.controller.invalidate(setOf(MusicSource.NETEASE), null)
                val request = deck.controller.advance(start)
                deck.media = deck.controller.identity(netease.copy(remoteStreamUrl = "https://example.invalid/main"), 1L)
                assertFalse(deck.controller.startPending(request) { deck.start() })
            }
            session.cancel()
            deck.focus.cancelPendingResume()
            expired.complete(NeteasePlaybackResponse(code = code))
            fallback.join()
            assertTrue(requireNotNull(deck.media).owner != original?.owner)
            assertFalse(deck.playing || deck.focus.hasFocus)
            assertEquals(1, deck.requests)
            assertEquals(listOf(netease.stableKey), deck.played)
        }
    }

    @Test fun qualitySwitchAfterUnplugOrUnplugDuringSwitchCannotAcquireFocusOrPlay() {
        for (cancelBeforeSwitch in listOf(true, false)) {
            val deck = Deck()
            val session = deck.beginInterruptedRefresh()
            fun unplug() {
                session.cancel()
                deck.focus.cancelPendingResume()
            }
            if (cancelBeforeSwitch) unplug()
            val pending = deck.controller.pendingStart
            val intent = deck.focus.qualitySwitchIntent(pending)
            deck.controller.advance(pending)
            if (!cancelBeforeSwitch) unplug()
            val replacement = netease.copy(remoteStreamUrl = "https://example.invalid/new")
            assertTrue(intent.replaceOrRestore(
                deck.player, replacement, netease, install = { deck.media = deck.controller.identity(it, 1L) },
                blocked = { false }, start = deck::start,
            ))
            assertFalse(deck.playing || deck.focus.hasFocus)
            assertEquals(1, deck.requests)
            assertEquals(listOf(netease.stableKey), deck.played)
        }
    }

    @Test fun accountReplacementRetainsTheOriginalPermitUntilInstallation() {
        for (cancelDuringLookup in listOf(true, false)) {
            val deck = Deck()
            val session = deck.beginInterruptedRefresh()
            val pending = deck.controller.replacementStart(deck.player.playWhenReady)
            deck.controller.invalidate(setOf(MusicSource.NETEASE), null)
            val request = deck.controller.advance(pending)
            if (cancelDuringLookup) {
                session.cancel()
                deck.focus.cancelPendingResume()
            }
            deck.media = deck.controller.identity(netease, 1L)
            assertEquals(!cancelDuringLookup, deck.controller.startPending(request) { deck.start() })
            assertEquals(!cancelDuringLookup, deck.playing)
            assertEquals(1, deck.requests)
        }
    }

    @Test fun deletingLastRowDuringAccountLookupReleasesOnceAndLateCompletionCannotAffectNewPlay() = runBlocking {
        val deck = Deck()
        deck.play(netease)
        val pending = deck.controller.replacementStart(deck.player.playWhenReady)
        deck.controller.invalidate(setOf(MusicSource.NETEASE), null)
        val request = deck.controller.advance(pending)
        assertTrue(deck.focus.hasFocus)
        val result = CompletableDeferred<Unit>()
        val lookup = launch(start = CoroutineStart.UNDISPATCHED) {
            result.await()
            assertFalse(deck.controller.startPending(request) { deck.start() })
            deck.controller.resolutionFailed(request)
        }
        deck.controller.clearQueue()
        assertNull(deck.controller.pendingStart)
        assertNull(deck.media)
        assertEquals(1, deck.abandons)
        assertFalse(deck.focus.hasFocus)
        deck.play(qq, 2L)
        result.complete(Unit)
        lookup.join()
        assertTrue(deck.playing && deck.focus.hasFocus)
        assertEquals(2, deck.requests)
        assertEquals(1, deck.abandons)
        assertEquals(listOf(netease.stableKey, qq.stableKey), deck.played)
    }

    @Test fun lateErrorAndRefreshCannotTransferPausedPositionToDuplicateOccurrence() {
        val deck = Deck()
        deck.play(netease, 11L)
        deck.positionMs = 90_000L
        deck.player.pause()
        deck.focus.abandonFocus()
        val second = netease.copy(remoteStreamUrl = null)
        deck.controller.resolutionFailed(deck.controller.advance(PlaybackStart(deck.focus)))

        // A is still installed. Its late error and READY must not affect the selected B.
        assertFalse(deck.beginErrorRefresh(second, 12L))
        assertNull(deck.controller.pendingStart)
        assertFalse(deck.controller.matches(second, 12L))
        val resumeAt = deck.controller.refreshPosition(deck.player, second, 12L, 0L, null)
        assertEquals(0L, resumeAt)
        assertEquals(3_000L, deck.controller.refreshPosition(deck.player, second, 12L, 3_000L, 90_000L))
        assertEquals(0, deck.positionReads)

        deck.controller.beginRefresh(PlaybackStart(deck.focus))
        deck.media = deck.controller.identity(second.copy(remoteStreamUrl = "https://example.invalid/b"), 12L)
        deck.positionMs = resumeAt
        deck.player.prepare()
        assertTrue(deck.controller.startPending(deck.controller.request) { deck.start() })
        assertTrue(deck.controller.matches(second, 12L))
        assertEquals(0L, deck.player.currentPosition)
        deck.positionMs = 5_000L
        assertEquals(5_000L, deck.controller.refreshPosition(deck.player, second, 12L, 0L, null))
    }

    @Test fun failedSecondOccurrenceCannotResumeFirstOccurrencesBufferedNinetySeconds() {
        val deck = Deck()
        val queue = listOf(netease, netease)
        deck.play(queue[0], 11L)
        deck.positionMs = 90_000L
        deck.bufferedMs = 150_000L
        deck.player.pause()
        deck.focus.abandonFocus()
        deck.controller.resolutionFailed(deck.controller.advance(PlaybackStart(deck.focus)))
        assertTrue(deck.player.bufferedPosition > deck.player.currentPosition + 1_000L)
        assertTrue(deck.controller.matches(queue[0], 11L))
        assertFalse(deck.controller.matches(queue[1], 12L))
        deck.controller.resume(queue[1], 12L, rebuild = {
            assertNull(deck.media)
            val plan = requireNotNull(planPlaybackTimelineRecovery(queue, netease.stableKey, 0L, 1))
            assertEquals(1, plan.index)
            deck.positionMs = plan.positionMs
            deck.play(plan.song, 12L)
        }, resumeInstalled = { error("Resumed the first occurrence") })
        assertEquals(1, deck.clears)
        assertEquals(0L, deck.player.currentPosition)
        assertTrue(deck.controller.matches(queue[1], 12L))
    }

    @Test fun pausedBufferedQqThenFailedNeteaseSelectionAndLogoutCannotResumeQq() {
        val deck = Deck()
        val queue = listOf(qq, netease)
        deck.play(queue.first())
        deck.player.pause()
        deck.focus.abandonFocus()
        val selected = queue[1]
        val request = deck.controller.advance()
        deck.controller.resolutionFailed(request)
        assertTrue(deck.player.bufferedPosition > deck.player.currentPosition + 1_000L)
        assertEquals(qq.stableKey, deck.media?.stableKey)

        deck.controller.invalidate(setOf(MusicSource.QQ), null)
        assertEquals(1, deck.clears)
        assertNull(deck.media)
        val lookups = mutableListOf<String>()
        deck.controller.resume(selected, 2L, rebuild = {
            val recovery = requireNotNull(planPlaybackTimelineRecovery(queue, selected.stableKey, 0, 1))
            lookups += recovery.song.stableKey
            deck.play(recovery.song)
        }, resumeInstalled = { deck.start() })
        assertEquals(listOf(netease.stableKey), lookups)
        assertEquals(listOf(qq.stableKey, netease.stableKey), deck.played)
    }

    @Test fun resumeRejectsBothWrongTrackAndSameTrackFromOldAuthority() {
        val deck = Deck()
        deck.play(qq)
        deck.player.pause()
        val old = deck.media
        var rebuilds = 0
        fun resume(song: Song) = deck.controller.resume(song, 1L, { rebuilds++ }, { deck.start() })
        resume(netease)
        deck.controller.invalidate(setOf(MusicSource.QQ), null)
        deck.media = old
        resume(qq)
        assertEquals(2, rebuilds)
        assertEquals(2, deck.clears)
        assertFalse(deck.playing)
        deck.media = deck.controller.identity(qq, 1L)
        resume(qq)
        assertTrue(deck.playing)
    }

    @Test fun accountChangeKeepsFocusThroughLookupButReleasesItOnTerminalFailure() {
        val deck = Deck()
        deck.play(qq)
        deck.controller.invalidate(setOf(MusicSource.QQ), null)
        val request = deck.controller.advance()
        assertNull(deck.media)
        assertTrue(deck.focus.hasFocus)
        deck.controller.resolutionFailed(request)
        assertFalse(deck.focus.hasFocus)
        assertEquals(1, deck.abandons)
    }

    @Test fun lateFailureCannotReleaseFocusDuringSuccessorLookupOrPlayback() = runBlocking {
        val deck = Deck()
        deck.play(netease)
        deck.controller.invalidate(setOf(MusicSource.NETEASE), null)
        val request = deck.controller.advance()
        val result = CompletableDeferred<Unit>()
        val oldRequest = launch(start = CoroutineStart.UNDISPATCHED) {
            result.await()
            deck.controller.resolutionFailed(request)
        }
        deck.controller.advance()
        result.complete(Unit)
        oldRequest.join()
        assertTrue(deck.focus.hasFocus)
        deck.play(qq)
        deck.controller.resolutionFailed(request)
        assertEquals(0, deck.abandons)
        assertEquals(1, deck.requests)
    }

    @Test fun failedLookupDefersReleaseUntilOutgoingDeckFinishes() {
        val deck = Deck()
        deck.play(qq)
        deck.overlap = true
        deck.controller.detach()
        deck.controller.resolutionFailed(deck.controller.advance())
        assertTrue(deck.focus.hasFocus)
        deck.overlap = false
        deck.controller.releaseFailedFocusIfIdle()
        assertEquals(1, deck.abandons)
    }

    @Test fun successorTakesOverDeferredReleaseBeforeFadeEnds() {
        val deck = Deck()
        deck.play(qq)
        deck.overlap = true
        deck.controller.detach()
        deck.controller.resolutionFailed(deck.controller.advance())
        deck.controller.advance()
        deck.overlap = false
        deck.controller.releaseFailedFocusIfIdle()
        assertTrue(deck.focus.hasFocus)
        assertEquals(0, deck.abandons)
    }

    @Test fun validPlayingMediaRetainsFocusOnFailedLookup() {
        val deck = Deck()
        deck.play(qq)
        deck.controller.resolutionFailed(deck.controller.advance())
        assertTrue(deck.focus.hasFocus)
        assertEquals(0, deck.abandons)
    }

    /** One occurrence, three different streams. Only an installed stream can deliver READY. */
    private inner class SwitchRace(paused: Boolean = true) {
        val deck = Deck()
        val controller = deck.controller
        val notices = PlaybackFailureNotices()
        val preferences = QualityPreferenceCommit()
        var stored = PlaybackQuality.HIGH
        val original = stream("expired", PlaybackQuality.STANDARD)
        val queue = mutableListOf(original)
        var installed = original
        val installations = mutableListOf<Song>()
        val intent: QualitySwitchIntent
        val generation: Long

        init {
            deck.play(original)
            if (paused) {
                deck.player.pause()
                deck.focus.abandonFocus()
                deck.bufferedMs = deck.positionMs
            }
            intent = deck.focus.qualitySwitchIntent(null)
            generation = controller.advance()
            assertTrue(current())
        }

        fun current() = controller.ownsQualitySwitch(generation)

        private fun stream(path: String, quality: PlaybackQuality) = netease.copy(
            remoteStreamUrl = "https://example.invalid/$path",
            platformData = mapOf(PLAYBACK_RESOLVED_QUALITY_KEY to quality.name),
        )

        private fun install(song: Song) {
            installations += song
            installed = song
            deck.media = controller.identity(song, 1L)
        }

        fun resume(): PlaybackFailureNotices.Ticket {
            lateinit var ticket: PlaybackFailureNotices.Ticket
            controller.resume(queue.single(), 1L, rebuild = { error("Expected installed media") }) {
                assertFalse(current())
                ticket = notices.beginRecovery("refresh")
                controller.beginRefresh(PlaybackStart(deck.focus))
            }
            assertEquals(generation, controller.request)
            return ticket
        }

        suspend fun finishRefresh(ticket: PlaybackFailureNotices.Ticket) {
            preferences.awaitSettled()
            if (generation != controller.request || !notices.isCurrent(ticket)) return
            queue[0] = stream("fresh", stored)
            install(queue.single())
            deck.player.prepare()
            controller.startPending(generation) { deck.start() }
            controller.finishStart(generation)
            ready()
        }

        private fun ready() {
            assertEquals(Player.STATE_READY, deck.player.playbackState)
            if (controller.matches(queue.single(), 1L)) notices.clear()
        }

        suspend fun finishQuality(write: suspend () -> Unit = {}): QualityPreferenceCommit.Result {
            val previous = stored
            val replacement = stream("quality", PlaybackQuality.LOSSLESS)
            try {
                return preferences.commit(
                    isCurrent = ::current,
                    save = { stored = PlaybackQuality.LOSSLESS; write(); true },
                    restore = { stored = previous },
                    replaceMedia = {
                        intent.replaceOrRestore(
                            deck.player, replacement, original, ::install, isCurrent = ::current,
                            blocked = { false }, start = deck::start,
                        ).also { if (it) queue[0] = replacement }
                    },
                )
            } finally {
                controller.finishQualitySwitch(generation, intent)
                if (intent.mediaPrepared) ready()
            }
        }
    }

    @Test fun successfulQualityResponseBeforeRefreshCannotPrepareOrRetireRecovery() = runBlocking {
        val race = SwitchRace()
        val ticket = race.resume()
        val pending = requireNotNull(race.controller.pendingStart)
        assertEquals(QualityPreferenceCommit.Result.SUPERSEDED, race.finishQuality { error("Stale write") })
        assertTrue(race.installations.isEmpty())
        assertFalse(race.intent.mediaPrepared)
        assertTrue(race.notices.isCurrent(ticket))
        assertSame(pending, race.controller.pendingStart)
        race.finishRefresh(ticket)
        assertFalse(race.notices.isCurrent(ticket))
        assertNull(race.notices.failure)
        assertTrue(race.deck.playing && race.deck.focus.hasFocus)
        assertEquals(2, race.deck.requests)
        assertEquals(listOf(race.installed), race.installations)
    }

    @Test fun failedQualityObservationAfterRefreshCannotOverwriteFreshStream() = runBlocking {
        val race = SwitchRace()
        race.finishRefresh(race.resume())
        val freshMedia = requireNotNull(race.deck.media)
        val observedSong = race.original.copy(
            platformData = race.original.platformData + (PLAYBACK_UNAVAILABLE_QUALITIES_KEY to "LOSSLESS"),
        )
        race.original.qualitySwitchObservation(observedSong, race::current)?.let { race.queue[0] = it }
        assertFalse(race.controller.finishQualitySwitch(race.generation, race.intent))
        assertEquals("https://example.invalid/fresh", race.queue.single().remoteStreamUrl)
        assertEquals(PlaybackQuality.HIGH, race.queue.single().resolvedPlaybackQuality)
        assertSame(race.installed, race.queue.single())
        assertSame(freshMedia, race.deck.media)
        assertTrue(race.controller.matches(race.installed, 1L))
        assertTrue(race.deck.playing && race.deck.focus.hasFocus)
    }

    @Test fun ownedQualityCommitUpdatesPausedMediaWithoutRequestingFocus() = runBlocking {
        val race = SwitchRace()
        assertEquals(QualityPreferenceCommit.Result.APPLIED, race.finishQuality())
        assertEquals(PlaybackQuality.LOSSLESS, race.stored)
        assertEquals(race.stored, race.installations.single().resolvedPlaybackQuality)
        assertSame(race.queue.single(), race.installed)
        assertFalse(race.deck.playing || race.deck.focus.hasFocus)
        assertEquals(1, race.deck.requests)
    }

    @Test fun refreshDuringPreferenceWriteReadsOnlyRestoredQuality() = runBlocking {
        val race = SwitchRace()
        val written = CompletableDeferred<Unit>()
        val quality = async(start = CoroutineStart.UNDISPATCHED) { race.finishQuality { written.await() } }
        assertEquals(PlaybackQuality.LOSSLESS, race.stored)
        val ticket = race.resume()
        val refresh = launch(start = CoroutineStart.UNDISPATCHED) { race.finishRefresh(ticket) }
        assertFalse(refresh.isCompleted)
        assertTrue(race.installations.isEmpty())
        written.complete(Unit)
        assertEquals(QualityPreferenceCommit.Result.SUPERSEDED, quality.await())
        refresh.join()
        assertEquals(PlaybackQuality.HIGH, race.stored)
        assertEquals(race.stored, race.queue.single().resolvedPlaybackQuality)
        assertSame(race.installed, race.queue.single())
        assertEquals("https://example.invalid/fresh", race.installations.single().remoteStreamUrl)
        assertTrue(race.deck.playing && race.deck.focus.hasFocus)
    }

    @Test fun pauseOrTransientLossWhileRefreshOwnsStartCannotReviveEitherRequest() = runBlocking {
        for (pause in listOf(true, false)) {
            val race = SwitchRace(paused = false)
            val ticket = race.notices.beginRecovery("error")
            assertTrue(race.deck.beginErrorRefresh(race.original))
            assertFalse(race.current())
            if (pause) {
                race.notices.dismiss()
                race.controller.advance()
                race.deck.player.pause()
                race.deck.focus.abandonFocus()
            } else {
                race.deck.focusEvent(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                assertFalse(requireNotNull(race.controller.pendingStart).isAuthorized())
            }
            assertEquals(QualityPreferenceCommit.Result.SUPERSEDED, race.finishQuality())
            assertTrue(race.installations.isEmpty())
            race.finishRefresh(ticket)
            assertFalse(race.deck.playing || race.deck.focus.hasFocus)
            assertEquals(1, race.deck.requests)
            assertEquals(listOf(netease.stableKey), race.deck.played)
            assertNull(race.controller.pendingStart)
        }
    }

    @Test fun takeoverInsideFailedInstallationSkipsMediaRollback() {
        val race = SwitchRace()
        val attempted = mutableListOf<Song>()
        val replacement = netease.copy(remoteStreamUrl = "https://example.invalid/quality")
        assertFalse(race.intent.replaceOrRestore(
            race.deck.player, replacement, race.original,
            install = {
                attempted += it
                race.resume()
                error("Replacement failed")
            },
            isCurrent = race::current, blocked = { false }, start = race.deck::start,
        ))
        assertEquals(listOf(replacement), attempted)
        assertFalse(race.intent.mediaPrepared)
        assertTrue(requireNotNull(race.controller.pendingStart).isAuthorized())
    }

    @Test fun failedQualityLookupCannotRevokeExplicitResumeRefreshingAnExpiredUrl() {
        val deck = Deck()
        deck.play(netease)
        deck.player.pause()
        deck.focus.abandonFocus()
        deck.bufferedMs = deck.positionMs
        val intent = deck.focus.qualitySwitchIntent(null)
        val quality = deck.controller.advance()
        val resume = PlaybackStart(deck.focus)
        deck.controller.resume(netease, 1L, rebuild = { error("Expected installed media") }) {
            deck.controller.beginRefresh(resume)
        }
        assertEquals(quality, deck.controller.request)
        assertFalse(deck.controller.finishQualitySwitch(quality, intent))
        assertSame(resume, deck.controller.pendingStart)
        deck.media = deck.controller.identity(netease.copy(remoteStreamUrl = "https://example.invalid/fresh"), 1L)
        deck.player.prepare()
        assertTrue(deck.controller.startPending(quality) { deck.start() })
        deck.controller.finishStart(quality)
        assertTrue(deck.playing && deck.focus.hasFocus)
        assertEquals(2, deck.requests)
    }

    @Test fun failedQualityLookupCannotReleaseFocusOrPermitOfLaterErrorRefresh() {
        for (inheritedStart in listOf(false, true)) {
            val deck = Deck()
            deck.play(netease)
            if (inheritedStart) assertTrue(deck.beginErrorRefresh(netease))
            val pending = deck.controller.pendingStart
            val intent = deck.focus.qualitySwitchIntent(pending)
            val quality = deck.controller.advance(pending)
            assertTrue(deck.beginErrorRefresh(netease))
            val refresh = requireNotNull(deck.controller.pendingStart)
            assertEquals(quality, deck.controller.request)
            assertFalse(deck.controller.finishQualitySwitch(quality, intent))
            deck.controller.releaseFailedFocusIfIdle()
            assertTrue(deck.focus.hasFocus)
            assertEquals(0, deck.abandons)
            assertSame(refresh, deck.controller.pendingStart)
            deck.player.prepare()
            assertTrue(deck.controller.startPending(quality) { deck.start() })
            assertEquals(1, deck.requests)
        }
    }

    @Test fun laterRefreshCannotAutoplayAfterPauseOrTransientLossDuringQualityLookup() {
        for (userPause in listOf(true, false)) {
            val deck = Deck()
            deck.play(netease)
            val intent = deck.focus.qualitySwitchIntent(null)
            val quality = deck.controller.advance()
            assertTrue(deck.beginErrorRefresh(netease))
            val refresh = requireNotNull(deck.controller.pendingStart)
            if (userPause) {
                deck.controller.advance()
                deck.player.pause()
                deck.focus.abandonFocus()
            } else {
                deck.focusEvent(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                assertFalse(refresh.isAuthorized())
            }
            assertFalse(deck.controller.finishQualitySwitch(quality, intent))
            if (userPause) {
                assertNull(deck.controller.pendingStart)
            } else {
                assertSame(refresh, deck.controller.pendingStart)
            }
            deck.player.prepare()
            assertFalse(deck.controller.startPending(quality) { deck.start() })
            assertFalse(deck.playing || deck.focus.hasFocus)
            assertEquals(1, deck.requests)
            assertEquals(listOf(netease.stableKey), deck.played)
        }
    }

    @Test fun directPlayTakesOverQualitySwitchWithoutLeavingADeferredFocusRelease() {
        val deck = Deck()
        deck.play(netease)
        deck.player.pause()
        deck.focus.abandonFocus()
        val intent = deck.focus.qualitySwitchIntent(null)
        val quality = deck.controller.advance()
        deck.controller.resume(netease, 1L, rebuild = { error("Expected installed media") }) {
            assertTrue(deck.start())
        }
        assertFalse(deck.controller.finishQualitySwitch(quality, intent))
        deck.failed = true
        deck.controller.releaseFailedFocusIfIdle()
        assertTrue(deck.focus.hasFocus)
        assertEquals(1, deck.abandons)
    }

    @Test fun qualityLookupFailureAfterTakingOverErrorRefreshReleasesRetainedFocus() {
        val deck = Deck()
        deck.play(netease)
        assertTrue(deck.beginErrorRefresh(netease))
        val refresh = deck.controller.request
        val pending = requireNotNull(deck.controller.pendingStart)
        val intent = deck.focus.qualitySwitchIntent(pending)
        val quality = deck.controller.advance(pending)
        deck.controller.resolutionFailed(refresh)
        assertTrue(deck.focus.hasFocus)
        assertTrue(deck.controller.finishQualitySwitch(quality, intent))
        assertNull(deck.controller.pendingStart)
        assertFalse(deck.focus.hasFocus)
        assertEquals(1, deck.abandons)
    }

    @Test fun failedQualityReplacementWithoutPlayableOriginalReleasesFocus() {
        val deck = Deck()
        deck.play(netease)
        val intent = deck.focus.qualitySwitchIntent(null)
        val quality = deck.controller.advance()
        val replacement = netease.copy(remoteStreamUrl = "https://example.invalid/new")
        assertFalse(intent.replaceOrRestore(
            deck.player, replacement, netease,
            install = {
                if (it === replacement) error("Replacement failed")
                deck.controller.detach()
            },
            blocked = { false }, start = deck::start,
        ))
        deck.controller.finishQualitySwitch(quality, intent)
        assertNull(deck.media)
        assertFalse(deck.focus.hasFocus)
        assertEquals(1, deck.abandons)
    }

    @Test fun lateQualityFailureCannotReleaseNewPlaybackFocus() {
        val deck = Deck()
        deck.play(netease)
        assertTrue(deck.beginErrorRefresh(netease))
        val pending = requireNotNull(deck.controller.pendingStart)
        val intent = deck.focus.qualitySwitchIntent(pending)
        val quality = deck.controller.advance(pending)
        deck.play(qq, 2L)
        deck.controller.finishQualitySwitch(quality, intent)
        assertTrue(deck.playing && deck.focus.hasFocus)
        assertEquals(0, deck.abandons)
        assertEquals(1, deck.requests)
        assertEquals(listOf(netease.stableKey, qq.stableKey), deck.played)
    }

    @Test fun qualityCommitDuringTransientLossCannotAcquireFocus() {
        val deck = Deck()
        deck.play(netease)
        val intent = deck.focus.qualitySwitchIntent(pendingStart = null)
        deck.focusEvent(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val replacement = netease.copy(remoteStreamUrl = "https://example.invalid/new")
        assertTrue(intent.replaceOrRestore(
            deck.player, replacement, netease,
            install = { deck.media = deck.controller.identity(it, 1L) },
            blocked = { false }, start = deck::start,
        ))
        assertFalse(deck.playing)
        assertEquals(1, deck.requests)
        assertTrue(deck.focus.isTransientlyPaused)
    }

    @Test fun qualityRollbackAfterLossAndGainCannotBypassQuietWindowOrRevivePendingStart() {
        val deck = Deck()
        deck.play(netease)
        val installed = mutableListOf<Song>()
        val replacement = netease.copy(remoteStreamUrl = "https://example.invalid/new")
        val intent = deck.focus.qualitySwitchIntent(pendingStart = PlaybackStart(deck.focus))
        deck.focusEvent(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        deck.focusEvent(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(intent.replaceOrRestore(
            deck.player, replacement, netease,
            install = { song ->
                installed += song
                if (song === replacement) error("Failed to install replacement")
                deck.media = deck.controller.identity(song, 1L)
            },
            blocked = { true }, start = deck::start,
        ))
        assertEquals(listOf(replacement, netease), installed)
        assertTrue(intent.mediaPrepared)
        deck.focus.cancelPendingResume()
        assertFalse(intent.apply(deck.player, blocked = false, start = deck::start))
        assertFalse(deck.playing)
        assertEquals(1, deck.requests)
        assertEquals(listOf(netease.stableKey), deck.played)
    }

    @Test fun qualitySwitchHonorsLivePauseAndAnUninterruptedPendingStart() {
        val deck = Deck()
        deck.play(netease)
        val intent = deck.focus.qualitySwitchIntent(pendingStart = null)
        deck.player.pause()
        assertFalse(intent.apply(deck.player, blocked = false, start = deck::start))
        val pending = deck.focus.qualitySwitchIntent(pendingStart = PlaybackStart(deck.focus))
        assertTrue(pending.apply(deck.player, blocked = false, start = deck::start))
        assertTrue(deck.playing)
        assertEquals(1, deck.requests)
    }
}
