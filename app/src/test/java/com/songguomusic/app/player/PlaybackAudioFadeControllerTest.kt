package com.songguomusic.app.player

import android.media.AudioManager
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.remote.NeteaseSession
import com.songguomusic.app.data.remote.NeteaseSessionProfile
import com.songguomusic.app.data.remote.dedicatedPlaybackPolicy
import com.songguomusic.app.data.remote.resolveDedicatedRefreshOutcome
import com.songguomusic.app.data.remote.PRIVATE_PLAYBACK_MARKER
import com.songguomusic.app.data.remote.usesDedicatedPlaybackAccount
import com.songguomusic.app.player.PlaybackAudioFadeController.ResumeResult
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackAudioFadeControllerTest {
    private fun focus(request: () -> Boolean = { true }) = SharedAudioFocusManager(
        createRequest = { PlaybackFocusRequest({ if (request()) AudioManager.AUDIOFOCUS_REQUEST_GRANTED else AudioManager.AUDIOFOCUS_REQUEST_FAILED }) {} },
        initialAllowConcurrent = false,
        onDuckScaleChanged = {},
        onFocusLost = { false },
        onTransientFocusRegained = {},
    )

    private fun testSong(
        id: Long,
        album: String,
        artist: String = "Artist A",
        source: MusicSource = MusicSource.NETEASE,
        albumId: String = "",
    ): Song = Song(
        id = id,
        title = "Track $id",
        artist = artist,
        album = album,
        albumId = if (source == MusicSource.LOCAL) album.hashCode().toLong() and 0x7FFFFFFFL else 0L,
        durationMs = 210_000L,
        path = null,
        dateAddedSec = 0L,
        track = id.toInt(),
        source = source,
        remoteId = id.toString(),
        platformData = if (albumId.isNotEmpty()) mapOf("album_id" to albumId) else emptyMap(),
    )

    @Test fun dedicatedSwitchInvalidatesEveryIncomingOccurrenceWithoutInterruptingLocalOrQq() {
        val incoming = testSong(2, "Next").copy(
            remoteStreamUrl = "https://example.invalid/old",
            remoteHeaders = mapOf("Cookie" to "fixture"),
            platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated", "playback_quality" to "lossless"),
        )
        val other = testSong(3, "Other", source = MusicSource.BODIAN)
        for (source in listOf(MusicSource.LOCAL, MusicSource.QQ)) {
            val current = testSong(1, "Now", source = source)
            val rows = mutableListOf(current, incoming, other, incoming.copy(isTrial = true))
            val cached = rows.indices.toMutableSet()
            invalidatePrivatePlaybackRows(rows, privatePlaybackSources(toggleChanged = false), keepIndex = 0) {
                cached.remove(it)
            }
            assertEquals(setOf(0, 2), cached)
            assertSame(current, rows[0])
            assertSame(other, rows[2])
            for (index in listOf(1, 3)) {
                val row = rows[index]
                assertEquals(incoming.stableKey, row.stableKey)
                assertNull(row.remoteStreamUrl)
                assertTrue(row.remoteHeaders.isEmpty())
                assertTrue(row.platformData.isEmpty())
                assertFalse(row.usesDedicatedPlaybackAccount)
                assertFalse(row.isTrial)
            }
        }
    }

    @Test fun privateToggleAlsoRetiresKugouAndBodianAndKeepsThePlayingRowOnly() {
        val sources = privatePlaybackSources(toggleChanged = true)
        assertEquals(setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN), sources)
        val rows = sources.mapIndexed { index, source ->
            testSong(index.toLong(), "Queue", source = source).copy(remoteStreamUrl = "https://example.invalid/$index")
        }.toMutableList()
        val playing = rows[0]
        invalidatePrivatePlaybackRows(rows, sources, keepIndex = 0) {}
        assertSame(playing, rows[0])
        assertTrue(rows.drop(1).all { it.remoteStreamUrl == null })
        invalidatePrivatePlaybackRows(rows, sources, keepIndex = -1) {}
        assertTrue(rows.all { it.remoteStreamUrl == null })
    }

    @Test fun fullDedicatedTrackIsEligibleForCrossfadeAndSmartPrefetch() {
        val song = testSong(2, "Next").copy(platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated"))
        assertTrue(song.canPrefetchNeighborAudio())
        assertFalse(song.copy(isTrial = true).canPrefetchNeighborAudio())
        assertFalse(song.copy(platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "1")).canPrefetchNeighborAudio())
        val current = testSong(1, "Now", source = MusicSource.LOCAL)
        for (mode in listOf(AudioTransitionMode.CROSSFADE, AudioTransitionMode.SMART)) {
            assertTrue(shouldCrossfadeTracks(mode, current, song, PlayMode.LIST_LOOP, 0, 1, current.durationMs, 4, false))
        }
    }

    @Test fun equalPowerCurvesAreMonotonicAndBounded() {
        assertEquals(0f, equalPowerFadeInGain(0f), 1e-5f)
        assertEquals(1f, equalPowerFadeInGain(1f), 1e-5f)
        assertEquals(1f, equalPowerFadeOutGain(0f), 1e-5f)
        assertEquals(0f, equalPowerFadeOutGain(1f), 1e-5f)
        assertEquals(0f, equalPowerFadeInGain(-1f), 1e-5f)
        assertEquals(1f, equalPowerFadeInGain(2f), 1e-5f)

        var prevIn = -1f
        var prevOut = 2f
        for (i in 0..20) {
            val t = i / 20f
            val gIn = equalPowerFadeInGain(t)
            val gOut = equalPowerFadeOutGain(t)
            assertTrue(gIn >= prevIn)
            assertTrue(gOut <= prevOut)
            // Equal-power property: sin^2 + cos^2 == 1
            assertEquals(1f, gIn * gIn + gOut * gOut, 1e-4f)
            prevIn = gIn
            prevOut = gOut
        }
    }

    /** The fake deck intentionally sends no isPlaying callback when play() repeats. */
    internal class Deck(var playing: Boolean = true) : PlaybackDeckBundle {
        override val renderer: PreferredAudioRenderer get() = error("A fade must not interact with the renderer")
        var playCalls = 0
        var stopCalls = 0
        var released = false
        var media: PrimaryMedia? = null
        var appended: PrimaryMedia? = null
        var repeat = Player.REPEAT_MODE_OFF
        private val listeners = mutableListOf<Player.Listener>()
        val gains = mutableListOf(1f)
        override val player = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getVolume" -> gains.last()
                "getMediaItemCount" -> listOfNotNull(media, appended).size
                "getCurrentMediaItemIndex" -> 0
                "removeMediaItem" -> { assertEquals(1, args!![0]); appended = null }
                "clearMediaItems" -> { media = null; appended = null }
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "getPlayerError" -> null
                "setRepeatMode" -> { repeat = args!![0] as Int }
                "setVolume" -> gains.add(args!![0] as Float)
                "setPlayWhenReady" -> { playing = args!![0] as Boolean }
                "isPlaying", "getPlayWhenReady" -> playing
                "getPlaybackState" -> Player.STATE_READY
                "prepare" -> listeners.toList().forEach { it.onPlaybackStateChanged(Player.STATE_READY) }
                "play" -> { playCalls++; playing = true }
                "pause" -> { playing = false }
                "stop" -> { stopCalls++; playing = false }
                "release" -> { released = true }
                "addListener" -> listeners.add(args!![0] as Player.Listener)
                "removeListener" -> listeners.remove(args!![0] as Player.Listener)
                else -> error("Unexpected deck call: " + method.name)
            }
        } as ExoPlayer
    }

    internal class Overlap(scope: CoroutineScope, ready: Boolean = true) {
        var now = 0L
        val accounts = PlaybackAuthorities()
        val fade = PlaybackAudioFadeController(scope, nowMs = { now }, logOverlapStart = {}, authorities = accounts)
        val outgoing = Deck()
        val incoming = Deck(ready)
        val primary = incoming.player

        suspend fun startAt(elapsedMs: Long, owners: CrossfadeOwners = localOwners) {
            fade.beginManualOverlapCrossfade(
                outgoing.player, primary, owners, fadeOutMs = 2_000L, fadeInMs = 2_000L,
            )
            now = elapsedMs
            await { outgoing.player.volume == equalPowerFadeOutGain(elapsedMs / 2_000f) }
        }

        suspend fun freeze() {
            assertTrue(fade.pauseActiveCrossfade(primary))
            assertFalse(fade.canContinueManualOverlap(primary))
            now += AUDIO_FADE_CROSSFADE_PAUSE_MS
            await { !fade.isFadingOutToPause }
            assertTrue(fade.isOverlapCrossfadeActive)
            assertFalse(fade.canContinueManualOverlap(primary))
            assertFalse(primary.isPlaying)
            assertEquals(0f, primary.volume, 0f)
        }

        suspend fun finishRamp() {
            assertTrue(fade.isRampActive)
            now += 1_000L
            await { !fade.isRampActive }
            assertEquals(1f, primary.volume, 0f)
        }

        suspend fun await(done: () -> Boolean) {
            withTimeout(3_000L) {
                while (!done()) delay(1L)
            }
        }
    }

    private companion object {
        val local = PlaybackAuthority(MusicSource.LOCAL, 0L)
        val localOwners = CrossfadeOwners(local, local)
    }

    @Test fun vipOnlyRefreshRetiresPreparedFusionAndSignedUrlBeforeReauthorization() = runBlocking {
        val scene = Overlap(this, ready = false)
        val cache = ScopedPlaybackCache(scene.accounts)
        val current = testSong(1, "Local", source = MusicSource.LOCAL)
        val next = testSong(2, "Next").copy(
            remoteStreamUrl = "https://example.invalid/old.flac",
            platformData = mapOf(PRIVATE_PLAYBACK_MARKER to "dedicated"),
        )
        val deck = scene.outgoing
        val primary = PrimaryPlaybackController(scene.accounts, focus(), { deck.player }, { deck.media }, {}, { false })
        deck.media = primary.identity(current, 1)
        val appended = primary.identity(next, 2)
        deck.appended = appended
        val owners = CrossfadeOwners(requireNotNull(deck.media).owner, appended.owner)
        scene.fade.prepareIncomingDeck("next", owners, {}) { scene.incoming }
        val quality = PlaybackQuality.LOSSLESS
        val entry = PrewarmedOnlineUrl(next, appended.owner, quality, 1L)
        cache.prewarmedOnlineUrls["2"] = entry
        assertTrue(cache.publish(appended.owner, 0L, quality, true, "old"))
        assertEquals("old", cache.authority(next, quality))
        assertTrue(entry.matches(next, scene.accounts, quality, 2L))
        assertTrue(scene.fade.isIncomingReadyFor("next"))
        var forgotten = 0
        val invalidation = PlaybackInvalidation(
            cache, primary, scene.fade, fusionOwners = { owners }, ownsFusion = { true },
            cancelFusion = { deck.player.retractFusionItem(appended) { deck.appended } },
            forgetFusion = { forgotten++ },
        )
        val initial = NeteaseSession(NeteaseSessionProfile(7, "listener", vipType = 11, svipKnown = true), "fixture")
        val sessions = flow {
            emit(initial)
            emit(initial.copy(profile = initial.profile.copy(nickname = "renamed")))
            resolveDedicatedRefreshOutcome(initial, { it.profile.copy(vipType = 0) }, { initial.cookie },
                onSave = { cookie, profile -> emit(NeteaseSession(profile, cookie)) },
                onExpire = { error("Unexpected logout") })
        }
        val changes = mutableListOf<Set<MusicSource>>()
        dedicatedPlaybackPolicy(flowOf(true), sessions).collectPlaybackChanges { affected ->
            changes.add(affected)
            invalidation.invalidateStreams(affected)
        }
        assertEquals(listOf(setOf(MusicSource.NETEASE)), changes)
        assertEquals(appended.owner.revision + 1, scene.accounts.owner(next).revision)
        assertEquals(1L, cache.revision(next.source))
        assertNull(cache.authority(next, quality))
        assertNull(cache.prewarmedOnlineUrls["2"])
        assertFalse(entry.matches(next, scene.accounts, quality, 3L))
        assertFalse(owners.isCurrent(scene.accounts))
        assertNull(deck.appended)
        assertEquals(1, forgotten)
        assertTrue(scene.incoming.released)
        assertTrue(primary.matches(current, 1))
        assertTrue(deck.playing)
        assertTrue(cache.publish(scene.accounts.owner(next), 1L, quality, true, "new"))
        assertEquals("new", cache.authority(next, quality))
        dedicatedPlaybackPolicy(flowOf(false), sessions).collectPlaybackChanges { error("Disabled account changed playback") }
    }

    @Test fun explicitResumeDuringPauseFadeWaitsForGainAndHonorsRevocation() = runBlocking {
        for (cancel in listOf("none", "pause", "unplug", "clear")) {
            val scene = Overlap(this)
            val deck = scene.incoming
            var result = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            var abandons = 0
            lateinit var event: (Int) -> Unit
            lateinit var handler: PlaybackInterruptionHandler
            lateinit var focus: SharedAudioFocusManager
            focus = SharedAudioFocusManager(
                createRequest = { event = it; PlaybackFocusRequest({ result }) { abandons++ } },
                initialAllowConcurrent = false, onDuckScaleChanged = {}, onFocusLost = { false },
                onTransientFocusRegained = { handler.onFocusGranted() },
                onFocusDelayed = { focus.handleDelayedFocus(deck.player, scene.fade, handler) },
            )
            val primary = PrimaryPlaybackController(scene.accounts, focus, { deck.player }, { deck.media }, {}, { false })
            deck.media = primary.identity(testSong(1, "Local", source = MusicSource.LOCAL), 1)
            val audio = object : InterruptionAudio {
                lateinit var disconnect: () -> Unit
                override fun nowMs() = scene.now
                override fun log(message: String) {}
                override fun hasExternalAudioOutput() = true
                override fun activity(elapsedMs: Long, playing: Boolean) = false to false
                override fun observe(wake: () -> Unit, unplug: () -> Unit, noisy: () -> Unit) { disconnect = unplug }
                override fun stopObserving() {}
            }
            handler = PlaybackInterruptionHandler(
                audio, deck.player, this, PlaybackInterruptionSettings(resumeAfterInterruption = true),
                onPendingChanged = {},
                shouldIgnoreFocusLoss = { shouldIgnoreAudioFocusLoss(scene.fade.isFadingOutToPause, false, false) },
                focus = focus,
                currentTrackKey = { deck.media?.queueItemUid?.toString() },
            ) { permit ->
                assertTrue(permit())
                assertTrue(focus.acquireFocus())
                deck.player.play()
            }
            try {
                assertTrue(focus.acquireFocus())
                scene.fade.fadeOutAndThen(deck.player, AUDIO_FADE_PAUSE_MS, forPause = true) { deck.player.pause() }
                scene.now = 100L
                scene.await { deck.player.volume < 1f }
                assertTrue(scene.fade.isFadingOutToPause)
                result = AudioManager.AUDIOFOCUS_REQUEST_DELAYED
                assertEquals(ResumeResult.FOCUS_DENIED, scene.fade.resumePausedTransition(deck.player, focus))
                assertFalse(deck.playing)
                assertEquals(0, deck.playCalls)
                assertTrue(focus.isDelayedFocusPending)
                assertTrue(handler.isWatching)
                assertEquals(0, abandons)
                scene.now = 1_000L
                handler.nudgeWatcher()
                yield()
                assertEquals(0, deck.playCalls)
                when (cancel) {
                    "pause" -> handler.cancelResume()
                    "unplug" -> audio.disconnect()
                    "clear" -> { handler.cancelResume(); primary.clearQueue() }
                }
                if (cancel != "none") {
                    assertFalse(focus.isDelayedFocusPending)
                    assertEquals(1, abandons)
                }
                event(AudioManager.AUDIOFOCUS_GAIN)
                scene.await { !handler.isWatching }
                event(AudioManager.AUDIOFOCUS_GAIN)
                yield()
                assertEquals(if (cancel == "none") 1 else 0, deck.playCalls)
                assertEquals(cancel == "none", deck.playing)
            } finally {
                handler.release()
                scene.fade.cancelAll(deck.player)
            }
        }
    }

    @Test fun failedPluginAfterRemovalCannotReviveSingleDeckEvenOnRepeatOne() = runBlocking {
        for (repeat in listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE)) {
            val scene = Overlap(this)
            val deck = scene.outgoing
            val focus = focus()
            val primary = PrimaryPlaybackController(scene.accounts, focus, { deck.player }, { deck.media }, {}, { false })
            val queue = mutableListOf(
                testSong(1, "Local", source = MusicSource.LOCAL) to 1L,
                testSong(2, "Disabled", source = MusicSource.PLUGIN) to 2L,
            )
            deck.media = primary.identity(queue.first().first, 1)
            deck.player.repeatMode = repeat
            assertTrue(focus.acquireFocus())
            queue.removeAt(0)
            val (target, uid) = queue.single()
            val generation = primary.advance(PlaybackStart(focus))
            primary.fadeOutgoing(deck.player, scene.fade, generation)
            scene.now = 100L
            scene.await { deck.player.volume < 1f }
            primary.finishQueueResolution(generation, false, target, uid)
            scene.now = 500L
            scene.await { !scene.fade.isRampActive }
            scene.fade.ensureAudibleWhenPlaying(deck.player)
            assertFalse(deck.playing)
            assertNull(deck.media)
            assertEquals(1, deck.stopCalls)
            assertFalse(focus.hasFocus)
        }
    }

    @Test fun outgoingFadeDistinguishesTwoOccurrencesAndCannotClearTheReplacement() = runBlocking {
        for (replaced in listOf(false, true)) {
            val scene = Overlap(this)
            val deck = scene.outgoing
            val focus = focus()
            val primary = PrimaryPlaybackController(scene.accounts, focus, { deck.player }, { deck.media }, {}, { false })
            val track = testSong(1, "Local", source = MusicSource.LOCAL)
            deck.media = primary.identity(track, 1)
            assertTrue(focus.acquireFocus())
            val generation = primary.advance(PlaybackStart(focus))
            primary.fadeOutgoing(deck.player, scene.fade, generation)
            if (replaced) {
                deck.media = primary.identity(track, 2)
                primary.finishQueueResolution(generation, true, track, 2)
            }
            scene.now = 300L
            scene.await { !scene.fade.isRampActive }
            scene.fade.ensureAudibleWhenPlaying(deck.player)
            assertEquals(replaced, deck.playing)
            assertEquals(replaced, primary.matches(track, 2))
            assertTrue(focus.hasFocus)
            if (!replaced) {
                assertNull(deck.media)
                primary.finishQueueResolution(generation, false, track, 2)
                assertFalse(focus.hasFocus)
            }
        }
    }

    @Test fun removedOccurrenceMayFadeOnDetachedDeckOnlyWhileAuthorized() = runBlocking {
        val scene = Overlap(this, ready = false)
        val deck = scene.outgoing
        var active = deck
        val focus = focus()
        val primary = PrimaryPlaybackController(scene.accounts, focus, { active.player }, { active.media }, {},
            { scene.fade.isOverlapCrossfadeActive })
        val current = testSong(1, "Local", source = MusicSource.LOCAL)
        val target = testSong(2, "Disabled", source = MusicSource.PLUGIN)
        deck.media = primary.identity(current, 1)
        assertTrue(focus.acquireFocus())
        val generation = primary.advance(PlaybackStart(focus))
        assertNull(primary.manualFadeOwners(current, 2, target, removedUid = 3))
        val owners = requireNotNull(primary.manualFadeOwners(current, 2, target, removedUid = 1))
        active = scene.incoming
        scene.startAt(100L, owners)
        primary.finishQueueResolution(generation, false, target, 2)
        primary.releaseFailedFocusIfIdle()
        assertTrue(focus.hasFocus)
        scene.now = 2_100L
        scene.await { !scene.fade.isOverlapCrossfadeActive }
        primary.releaseFailedFocusIfIdle()
        assertFalse(focus.hasFocus)
        assertTrue(deck.released)
        assertFalse(deck.playing)
        assertFalse(active.playing)
        val privateTrack = testSong(3, "Private")
        active.media = primary.identity(privateTrack, 3)
        scene.accounts.invalidate(setOf(MusicSource.NETEASE))
        assertNull(primary.manualFadeOwners(privateTrack, 4, target, removedUid = 3))
    }

    @Test fun qqSwitchAndFailedNewLookupCannotPromoteOrReinstallAPrefetchedStream() = runBlocking {
        val scene = Overlap(this, ready = false)
        val old = testSong(42, "QQ", source = MusicSource.QQ).copy(
            remoteStreamUrl = "https://example.invalid/old", platformData = mapOf("songid" to "42"),
        )
        val rows = mutableListOf(testSong(1, "Now", source = MusicSource.LOCAL), old)
        val owner = scene.accounts.owner(old)
        val owners = CrossfadeOwners(local, owner)
        val cached = NeighborAudioResolution(old.neighborAudioIdentity(), old, owner, "old", "bytes", 10L)
        val cache = mutableMapOf(1 to cached)
        assertTrue(cached.isUsableFor(old, owner, 11L))
        assertEquals(old, authorizedQqQueueSong(old, old, rows, owner.revision, owner.revision))
        scene.fade.prepareIncomingDeck("next", owners, {}) { scene.incoming }
        assertTrue(scene.fade.isIncomingReadyFor("next"))

        invalidatePrivatePlaybackRows(rows, setOf(MusicSource.QQ), -1) { cache.remove(it) }
        scene.accounts.invalidate(setOf(MusicSource.QQ))
        scene.fade.retireUnauthorizedDecks()
        val current = scene.accounts.owner(rows[1])
        assertTrue(cache.isEmpty())
        assertNull(rows[1].remoteStreamUrl)
        assertFalse(cached.isUsableFor(rows[1], current, 12L))
        assertNull(authorizedQqQueueSong(rows[1], old, rows, owner.revision, current.revision))
        assertNull(authorizedQqQueueSong(rows[1], rows[1], rows, current.revision, current.revision))
        assertTrue(scene.incoming.released)
        assertEquals(1, scene.incoming.stopCalls)
        scene.fade.prepareIncomingDeck("next", owners, {}) { error("stale prepare") }
        assertFalse(scene.fade.beginOverlapCrossfade("next", owners, scene.outgoing.player, 2_000L, { error("stale promote") }))
        assertTrue(scene.outgoing.playing)
        assertEquals(0, scene.incoming.playCalls)
    }

    @Test fun promotionRechecksThePreparedDeckOwnerEvenBeforeCleanupRuns() = runBlocking {
        val scene = Overlap(this, ready = false)
        val owners = CrossfadeOwners(local, PlaybackAuthority(MusicSource.QQ, 0))
        scene.fade.prepareIncomingDeck("next", owners, {}) { scene.incoming }
        assertTrue(scene.fade.isIncomingReadyFor("next"))
        scene.accounts.invalidate(setOf(MusicSource.QQ))
        assertFalse(scene.fade.beginOverlapCrossfade("next", owners, scene.outgoing.player, 2_000L, { error("promoted") }))
        assertTrue(scene.incoming.released)
        assertTrue(scene.outgoing.playing)
    }

    @Test fun dedicatedSwitchDuringAutomaticOverlapReleasesOnlyOutgoingAndNeutralizesPrimary() = runBlocking {
        val scene = Overlap(this, ready = false)
        val owners = CrossfadeOwners(PlaybackAuthority(MusicSource.NETEASE, 0), local)
        scene.fade.prepareIncomingDeck("local", owners, {}) { scene.incoming }
        assertTrue(scene.fade.beginOverlapCrossfade("local", owners, scene.outgoing.player, 2_000L,
            promoteIncoming = { it.player.play(); true }))
        yield()
        scene.now = 600L
        scene.await { scene.primary.volume > 0f }
        scene.accounts.invalidate(setOf(MusicSource.QQ))
        scene.fade.retireUnauthorizedDecks()
        assertTrue(scene.fade.isActiveOverlapForForeground)
        scene.accounts.invalidate(privatePlaybackSources(toggleChanged = false))
        scene.fade.retireUnauthorizedDecks()
        assertTrue(scene.outgoing.released)
        assertEquals(1, scene.outgoing.stopCalls)
        assertFalse(scene.outgoing.playing || scene.incoming.released || scene.fade.isOverlapCrossfadeActive)
        assertTrue(scene.incoming.playing)
        assertEquals(1f, scene.primary.volume, 0f)
    }

    @Test fun switchingDuringOrAfterPauseCannotWakeRevokedOutgoingOnResume() = runBlocking {
        for (frozen in listOf(true, false)) {
            val scene = Overlap(this)
            scene.startAt(600L, CrossfadeOwners(PlaybackAuthority(MusicSource.NETEASE, 0), local))
            if (frozen) scene.freeze() else assertTrue(scene.fade.pauseActiveCrossfade(scene.primary))
            scene.accounts.invalidate(privatePlaybackSources(toggleChanged = false))
            scene.fade.retireUnauthorizedDecks()
            assertTrue(scene.outgoing.released)
            assertEquals(1, scene.outgoing.stopCalls)
            assertFalse(scene.primary.playWhenReady || scene.fade.isActiveOverlapForForeground)
            assertEquals(1f, scene.primary.volume, 0f)
            assertEquals(ResumeResult.SINGLE_DECK, scene.fade.resumePausedTransition(scene.primary, focus()))
            scene.primary.play()
            scene.now += AUDIO_FADE_CROSSFADE_PAUSE_MS
            yield()
            assertTrue(scene.primary.isPlaying)
            assertEquals(0, scene.outgoing.playCalls)
        }
    }

    @Test fun revokedIncomingStopsBothDecksBeforePrimaryReResolution() = runBlocking {
        val scene = Overlap(this)
        scene.startAt(600L, CrossfadeOwners(local, PlaybackAuthority(MusicSource.QQ, 0)))
        scene.accounts.invalidate(setOf(MusicSource.QQ))
        scene.fade.retireUnauthorizedDecks()
        assertTrue(scene.outgoing.released)
        assertFalse(scene.primary.playWhenReady || scene.fade.isOverlapCrossfadeActive)
        assertFalse(scene.incoming.released)
    }

    @Test fun replacingFrozenDecksRetiresOldWriterEvenWhenResolutionStartedDuringOverlap() = runBlocking {
        for (continueManual in listOf(false, true)) {
            val scene = Overlap(this)
            scene.startAt(600L)
            scene.freeze()
            scene.fade.armTimelineFadeIn(scene.primary, AUDIO_FADE_MANUAL_SWITCH_IN_MS, continueManual)
            assertTrue(scene.outgoing.released)
            assertFalse(scene.fade.isOverlapCrossfadeActive)
            scene.primary.play()
            scene.fade.onPlaybackStarted(scene.primary)
            scene.finishRamp()
        }
    }

    @Test fun rebuildingEmptyPrimaryAfterPauseUsesAudibleResumeFloor() = runBlocking {
        val scene = Overlap(this, ready = false)
        scene.startAt(400L)
        assertTrue(scene.fade.canContinueManualOverlap(scene.primary))
        scene.fade.armTimelineFadeIn(scene.primary, AUDIO_FADE_MANUAL_SWITCH_IN_MS, continueManualOverlap = true)
        assertFalse(scene.outgoing.released)
        scene.freeze()
        scene.fade.armTimelineFadeIn(scene.primary, AUDIO_FADE_RESUME_MS, resume = true)
        assertTrue(scene.outgoing.released)
        assertEquals(AUDIO_FADE_RESUME_START_GAIN, scene.primary.volume, 0f)
        scene.primary.play()
        scene.fade.onPlaybackStarted(scene.primary)
        scene.finishRamp()
    }

    @Test fun deniedFocusKeepsBothDecksFrozenUntilAnExplicitGrantedRetry() = runBlocking {
        val scene = Overlap(this)
        scene.startAt(600L)
        scene.freeze()
        var granted = false
        val manager = focus {
            assertFalse(scene.outgoing.playing || scene.incoming.playing)
            granted
        }
        assertEquals(ResumeResult.FOCUS_DENIED, scene.fade.resumePausedTransition(scene.primary, manager))
        assertFalse(scene.outgoing.playing || scene.incoming.playing || manager.hasFocus)
        assertTrue(scene.fade.isCrossfadePaused)
        assertFalse(scene.fade.isActiveOverlapForForeground)
        granted = true
        assertEquals(ResumeResult.RESUMED, scene.fade.resumePausedTransition(scene.primary, manager))
        assertTrue(scene.outgoing.playing && scene.incoming.playing && manager.hasFocus)
        scene.fade.cancelAll(scene.primary)
    }

    @Test fun deniedFocusDuringPauseRampSilencesBothDecksImmediately() = runBlocking {
        val scene = Overlap(this)
        scene.startAt(600L)
        assertTrue(scene.fade.pauseActiveCrossfade(scene.primary))
        val manager = focus { false }
        assertEquals(ResumeResult.FOCUS_DENIED, scene.fade.resumePausedTransition(scene.primary, manager))
        assertFalse(scene.primary.playWhenReady || scene.outgoing.playing)
        assertFalse(scene.fade.isActiveOverlapForForeground)
        assertTrue(scene.outgoing.released)
    }

    @Test fun focusRequestExceptionDoesNotPlayOrHoldForeground() = runBlocking {
        val scene = Overlap(this)
        scene.startAt(600L)
        scene.freeze()
        val manager = focus { throw SecurityException("focus unavailable") }
        assertEquals(ResumeResult.FOCUS_DENIED, scene.fade.resumePausedTransition(scene.primary, manager))
        assertFalse(scene.outgoing.playing || scene.incoming.playing || manager.hasFocus)
        assertFalse(scene.fade.isActiveOverlapForForeground)
        assertTrue(scene.fade.isCrossfadePaused)
        scene.fade.cancelAll(scene.primary)
    }

    @Test fun resumingLateOverlapKeepsItsGainWhenRejoiningTheBlend() = runBlocking {
        val scene = Overlap(this)
        scene.startAt(1_900L)
        scene.freeze()
        assertEquals(ResumeResult.RESUMED, scene.fade.resumePausedTransition(scene.primary, focus()))
        val writesBeforeRamp = scene.incoming.gains.size
        scene.now += AUDIO_FADE_CROSSFADE_RESUME_MS
        scene.await { scene.incoming.gains.size >= writesBeforeRamp + 2 }
        val expected = equalPowerFadeInGain(.95f)
        assertTrue(scene.incoming.gains.drop(writesBeforeRamp).all { it >= expected - .0001f })
        assertFalse(scene.outgoing.released)
        scene.now += 200L
        scene.await { !scene.fade.isOverlapCrossfadeActive }
        assertTrue(scene.outgoing.released)
        assertEquals(1f, scene.primary.volume, 0f)
    }

    @Test fun reversingPauseInLastFramesCannotPauseTheSurvivingDeckLater() = runBlocking {
        val scene = Overlap(this)
        scene.startAt(1_980L)
        assertTrue(scene.fade.pauseActiveCrossfade(scene.primary))
        yield()
        assertEquals(ResumeResult.RESUMED, scene.fade.resumePausedTransition(scene.primary, focus()))
        scene.now += AUDIO_FADE_CROSSFADE_PAUSE_MS
        yield()
        assertFalse(scene.fade.isOverlapCrossfadeActive)
        assertTrue(scene.outgoing.released)
        assertTrue(scene.primary.isPlaying)
    }

    @Test fun stillPlayingSeekAndRepeatPlayConsumeOnlyTheirOwnPendingRampOnce() = runBlocking {
        val scene = Overlap(this)
        val other = Deck()
        for (resume in listOf(false, true)) {
            if (resume) scene.fade.armResumeFadeIn(scene.primary)
            else scene.fade.armFadeIn(scene.primary, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
            scene.fade.startPendingFadeIfPlaying(other.player)
            assertFalse(scene.fade.isRampActive)
            scene.primary.pause()
            scene.fade.startPendingFadeIfPlaying(scene.primary)
            assertFalse(scene.fade.isRampActive)
            scene.primary.play()
            scene.primary.play()
            scene.fade.startPendingFadeIfPlaying(scene.primary)
            scene.finishRamp()
            scene.primary.volume = 0f
            scene.fade.startPendingFadeIfPlaying(scene.primary)
            assertFalse(scene.fade.isRampActive)
            assertEquals(0f, scene.primary.volume, 0f)
        }
    }

    @Test fun effectiveCrossfadeWindowClampsToAppleMusicRangeAndShortTracks() {
        assertEquals(4_000L, effectiveCrossfadeWindowMs(210_000L, 4))
        assertEquals(1_000L, effectiveCrossfadeWindowMs(210_000L, 0))
        assertEquals(12_000L, effectiveCrossfadeWindowMs(210_000L, 20))
        // Short track (< 10s) skips crossfade cleanly.
        assertEquals(0L, effectiveCrossfadeWindowMs(8_000L, 4))
        // 18s track with 12s requested caps at duration / 3 (6s).
        assertEquals(6_000L, effectiveCrossfadeWindowMs(18_000L, 12))
    }

    @Test fun crossfadeRespectsAppleMusicAlbumGaplessRule() {
        val albumTrack1 = testSong(1L, album = "Dark Side", artist = "Pink Floyd")
        val albumTrack2 = testSong(2L, album = "Dark Side", artist = "Pink Floyd")
        val otherAlbumTrack = testSong(3L, album = "Wish You Were Here", artist = "Pink Floyd")

        // An explicit smart playlist is a user-selected order, not an album queue.
        fun automatic(key: String?, mode: AudioTransitionMode) = shouldCrossfadeTracks(
            mode, albumTrack1, albumTrack2, PlayMode.LIST_LOOP, 0, 1, 210_000L, 4, false, key)
        assertTrue(automatic("NETEASE:5678", AudioTransitionMode.SMART))
        assertTrue(automatic("LOCAL:13", AudioTransitionMode.SMART))
        assertFalse(automatic(null, AudioTransitionMode.SMART))
        assertFalse(automatic("NETEASE:5678", AudioTransitionMode.CROSSFADE))

        // Different albums in sequential order -> crossfade enabled.
        assertTrue(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Consecutive tracks from the SAME album in sequential order -> gapless preserved (no crossfade).
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = albumTrack2,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Shuffling the same album -> crossfade active just like Apple Music.
        assertTrue(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = albumTrack2,
                playMode = PlayMode.SHUFFLE,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // OFF must NOT intervene.
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.OFF,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )

        // Repeat-one and sleep-timer track-end stop never crossfade.
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.REPEAT_ONE,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = false,
            ),
        )
        assertFalse(
            shouldCrossfadeTracks(
                mode = AudioTransitionMode.CROSSFADE,
                current = albumTrack1,
                next = otherAlbumTrack,
                playMode = PlayMode.LIST_LOOP,
                currentIndex = 0,
                nextIndex = 1,
                durationMs = 210_000L,
                requestedSeconds = 4,
                sleepWaitingForTrackEnd = true,
            ),
        )
    }

    @Test fun fallbackOutroFadeAppliesOnlyInFinalWindowOfLongTracks() {
        val duration = 180_000L
        assertEquals(1f, trackOutroFadeGain(0L, duration), 1e-5f)
        assertEquals(1f, trackOutroFadeGain(duration - AUDIO_FADE_FALLBACK_OUTRO_MS, duration), 1e-5f)
        val half = trackOutroFadeGain(duration - AUDIO_FADE_FALLBACK_OUTRO_MS / 2, duration)
        assertTrue(half in 0.65f..0.76f)
        assertEquals(0f, trackOutroFadeGain(duration, duration), 1e-5f)
        assertEquals(1f, trackOutroFadeGain(9_500L, 9_900L), 1e-5f)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun pauseAndResumeFadeEnvelopesAreSmoothAndFollowCrossfadeMode() {
        // Pause fade-out stays untouched (450 ms single-track, 380 ms mid-crossfade).
        assertEquals(450L, AUDIO_FADE_PAUSE_MS)
        assertEquals(380L, AUDIO_FADE_CROSSFADE_PAUSE_MS)
        // Play/Resume fade-in is shortened (~180 ms) and starts from an audible non-zero floor.
        assertTrue(AUDIO_FADE_RESUME_MS in 140L..240L)
        assertTrue(AUDIO_FADE_CROSSFADE_RESUME_MS in 140L..240L)
        assertTrue(AUDIO_FADE_RESUME_START_GAIN in 0.25f..0.50f)
        assertEquals(1_200L, manualCrossfadeWindowMs(1))
        assertEquals(2_000L, manualCrossfadeWindowMs(2))
        assertEquals(2_200L, manualCrossfadeWindowMs(4))
        assertEquals(2_200L, manualCrossfadeWindowMs(12))

        // Pause perceptual curve unchanged; play/resume starts non-zero and swells briskly to 1.0.
        assertEquals(0f, perceptualFadeInGain(0f), 1e-5f)
        assertEquals(1f, perceptualFadeInGain(1f), 1e-5f)
        assertEquals(1f, perceptualFadeOutGain(0f), 1e-5f)
        assertEquals(0f, perceptualFadeOutGain(1f), 1e-5f)
        assertTrue(perceptualFadeOutGain(0.5f) < 0.30f)
        assertTrue(perceptualFadeInGain(0.5f) < 0.30f)
        assertEquals(AUDIO_FADE_RESUME_START_GAIN, playResumeFadeInGain(0f), 1e-5f)
        assertTrue(playResumeFadeInGain(0.5f) > 0.70f)
        assertEquals(1f, playResumeFadeInGain(1f), 1e-5f)

        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val controller = PlaybackAudioFadeController(scope)
        assertTrue(controller.enabled)
        controller.setTransitionMode(AudioTransitionMode.OFF, activePlayer = null)
        assertFalse(controller.enabled)
        controller.setTransitionMode(AudioTransitionMode.CROSSFADE, activePlayer = null)
        assertTrue(controller.enabled)
    }

    @Test fun manualOverlapForegroundHoldClearsOnPauseAndHandoffStartsFadeInImmediately() = runBlocking {
        var now = 0L
        var holdTransitions = 0
        val fade = PlaybackAudioFadeController(
            this,
            nowMs = { now },
            logOverlapStart = {},
            onOverlapStateChanged = { holdTransitions++ },
        )
        val outgoing = Deck(playing = true)
        val incoming = Deck(playing = false)
        fade.beginManualOverlapCrossfade(outgoing.player, incoming.player, localOwners, fadeOutMs = 1_200L, fadeInMs = 1_000L)
        assertTrue(fade.isActiveOverlapForForeground)
        assertTrue(holdTransitions > 0)

        // Pausing mid-crossfade must immediately release the active foreground hold.
        assertTrue(fade.pauseActiveCrossfade(incoming.player))
        assertFalse(fade.isActiveOverlapForForeground)
        now += AUDIO_FADE_CROSSFADE_PAUSE_MS
        withTimeout(3_000L) { while (fade.isFadingOutToPause) delay(1L) }
        assertTrue(fade.isCrossfadePaused)
        assertFalse(fade.isActiveOverlapForForeground)

        // Resuming restores active foreground hold until completion.
        assertEquals(ResumeResult.RESUMED, fade.resumePausedTransition(incoming.player, focus()))
        assertTrue(fade.isActiveOverlapForForeground)
        withTimeout(3_000L) {
            while (fade.isOverlapCrossfadeActive) {
                now += 200L
                delay(1L)
            }
        }
        assertFalse(fade.isActiveOverlapForForeground)
        assertEquals(1f, incoming.player.volume, 0f)

        // Manual-overlap handoff when outgoing finishes before incoming starts must not stick at volume 0.
        val outgoing2 = Deck(playing = true)
        val incoming2 = Deck(playing = false)
        fade.beginManualOverlapCrossfade(outgoing2.player, incoming2.player, localOwners, fadeOutMs = 1_200L, fadeInMs = 900L)
        now += 1_500L
        withTimeout(3_000L) {
            while (fade.isOverlapCrossfadeActive) delay(1L)
        }
        assertFalse(fade.isActiveOverlapForForeground)
        assertEquals(1f, incoming2.player.volume, 0f)
    }
}
