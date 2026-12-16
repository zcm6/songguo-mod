package com.songguomusic.app.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.remote.allowsAccountScopedMediaTools
import com.songguomusic.app.data.remote.usesDedicatedPlaybackAccount
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.QishuiPlaybackSession
import com.songguomusic.app.data.model.hasPlatformFavoriteKey
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.ui.queueFavoriteStates
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.data.remote.RemoteMusicRepository.PlaybackResolution
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import com.songguomusic.app.data.repository.FAVORITES_PLAYLIST_ID
import com.songguomusic.app.data.repository.PlaylistRepository
import com.songguomusic.app.network.SongHttpClients
import java.io.IOException
import java.nio.ByteBuffer
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

internal data class EmilyRhythmEvent(val generation: Long, val outputStreamOffsetUs: Long, val frame: RhythmTransientFrame)

/** Source-clock expiry preserves legitimately buffered future events, regardless of wall arrival. */
internal class EmilyRhythmQueue(private val capacity: Int = 256) {
    private val events = ArrayDeque<EmilyRhythmEvent>()
    init { require(capacity in 1..256) }
    fun clear() = events.clear()
    fun offer(event: EmilyRhythmEvent) {
        if (event.frame.sampleTimeUs == Long.MIN_VALUE) return
        while (events.size >= capacity) events.removeFirst()
        events.addLast(event)
    }
    fun drain(generation: Long, sourcePositionUs: Long, limit: Int = 128): List<EmilyRhythmEvent> {
        val result = ArrayList<EmilyRhythmEvent>()
        while (events.isNotEmpty() && result.size < limit) {
            val event = events.removeFirst()
            if (event.generation != generation || sourcePositionUs != Long.MIN_VALUE &&
                event.frame.sampleTimeUs < sourcePositionUs - 1_500_000L) continue
            result += event
        }
        return result
    }
    fun size(): Int = events.size
}

/** Preserve every detected attack; decimate only the continuous control stream to 20 Hz. */
internal class RhythmEventCadence {
    private var lastContinuousUs = Long.MIN_VALUE
    fun reset() { lastContinuousUs = Long.MIN_VALUE }
    fun accepts(frame: RhythmTransientFrame): Boolean {
        if (frame.sampleTimeUs == Long.MIN_VALUE) return false
        val attack = maxOf(frame.lowImpact, frame.wideImpact, frame.highImpact) > 0f
        val continuous = lastContinuousUs == Long.MIN_VALUE || frame.sampleTimeUs < lastContinuousUs ||
            frame.sampleTimeUs - lastContinuousUs >= 50_000L
        if (continuous) lastContinuousUs = frame.sampleTimeUs
        return attack || continuous
    }
}

/** Restore only the small confirmed index before publishing the resumed song. Never calls HTTP. */
class StartupFavoriteRestorer @Inject constructor(
    private val netease: NeteaseAccountRepository,
    private val platform: PlatformAccountRepository,
) {
    suspend fun restore(song: Song) {
        val startedAt = SystemClock.elapsedRealtime()
        try {
            when (song.source) {
                MusicSource.NETEASE -> netease.restoreLikedSongs()
                MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platform.restoreLiked(song.source)
                else -> Unit
            }
            if (BuildConfig.DEBUG) {
                val cached = when (song.source) {
                    MusicSource.NETEASE -> song.neteaseServiceId()?.let(netease::cachedLiked)
                    MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platform.cachedLiked(song)
                    else -> null
                }
                Log.d("StartupFavorite", "local index ready before song publication: source=${song.source}, " +
                    "known=${cached != null}, liked=$cached, elapsedMs=${SystemClock.elapsedRealtime() - startedAt}")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A missing/corrupt local snapshot must not prevent session restoration or playback.
        }
    }
}

internal const val SYSTEM_FAVORITE_ROW_KEY = "com.songguomusic.app.FAVORITE_ROW_KEY"

internal data class SystemFavoriteTarget(val songKey: String, val rowKey: String, val owner: String?, val generation: String?)
internal data class SystemFavoriteState(val target: SystemFavoriteTarget?, val liked: Boolean?) {
    fun matches(song: Song?, mediaId: String?, mediaRow: String?): Boolean = target != null && song != null &&
        song.stableKey == target.songKey && mediaId == target.songKey &&
        song.platformRowKey() == target.rowKey && mediaRow == target.rowKey

    fun needsWrite(displayed: SystemFavoriteTarget, desired: Boolean): Boolean {
        check(target == displayed && liked != null) { "歌曲或收藏账号已变化" }
        return liked != desired
    }

    companion object { val Empty = SystemFavoriteState(null, null) }
}

/** Standard ratings carry no account token; only accept an unambiguous target on this connection. */
internal class SystemRatingHistory {
    private val firstByMediaId = mutableMapOf<String, SystemFavoriteTarget>()
    private val ambiguous = mutableSetOf<String>()
    private var latest: SystemFavoriteTarget? = null

    fun publish(target: SystemFavoriteTarget) {
        latest = target
        val existing = firstByMediaId[target.songKey]
        if (existing == null) {
            firstByMediaId[target.songKey] = target
        } else if (existing != target) {
            if (target.songKey !in ambiguous && isMonotonicQqEnrichment(existing, target)) {
                firstByMediaId[target.songKey] = target
            } else {
                ambiguous.add(target.songKey)
            }
        }
    }

    private fun isMonotonicQqEnrichment(
        previous: SystemFavoriteTarget,
        next: SystemFavoriteTarget,
    ): Boolean {
        if (previous.songKey != next.songKey || previous.owner != next.owner ||
            previous.generation != next.generation) return false
        if (!previous.rowKey.startsWith("QQ:") || !next.rowKey.startsWith("QQ:")) return false
        val prevParts = previous.rowKey.split(':')
        val nextParts = next.rowKey.split(':')
        if (prevParts.size != 3 || nextParts.size != 3) return false
        val (prevId, prevMid) = prevParts[1] to prevParts[2]
        val (nextId, nextMid) = nextParts[1] to nextParts[2]
        val idEnriched = prevId.isEmpty() && nextId.isNotEmpty() && prevMid.isNotEmpty() && prevMid == nextMid
        val midEnriched = prevMid.isEmpty() && nextMid.isNotEmpty() && prevId.isNotEmpty() && prevId == nextId
        return idEnriched || midEnriched
    }

    fun accepts(mediaId: String?, target: SystemFavoriteTarget): Boolean =
        latest == target && (mediaId == null || mediaId == target.songKey) && target.songKey !in ambiguous
}

internal fun systemSongIsFavorite(
    song: Song?, local: Set<Long>, netease: Set<Long>, platform: Set<String>,
): Boolean = song != null && when (song.source) {
    MusicSource.LOCAL -> song.id in local
    MusicSource.NETEASE -> song.neteaseServiceId()?.let { it in netease } == true
    else -> song.hasPlatformFavoriteKey(platform)
}

private fun SystemFavoriteTarget.canReadMembership(song: Song): Boolean {
    if (owner.isNullOrBlank() || songKey != song.stableKey || rowKey != song.platformRowKey()) return false
    return when (song.source) {
        MusicSource.NETEASE -> song.neteaseServiceId() != null
        MusicSource.QISHUI -> !generation.isNullOrBlank() && isQishuiCatalogId(song.remoteId.orEmpty())
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN -> true
        else -> false
    }
}

/** Service lifetime is independent of the activity. Only repository observations can set a rating. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun observeSystemFavorites(
    songs: Flow<Song?>,
    states: (Song) -> Flow<SystemFavoriteState>,
    restore: suspend (Song) -> Unit,
    refresh: suspend (Song) -> Unit,
    waitForForeground: suspend () -> Unit = { delay(1_200L) },
): Flow<SystemFavoriteState> = songs.distinctUntilChanged { old, new ->
    old?.stableKey == new?.stableKey && old?.platformRowKey() == new?.platformRowKey()
}.flatMapLatest { song ->
    if (song == null) return@flatMapLatest flowOf(SystemFavoriteState.Empty)
    channelFlow {
        send(SystemFavoriteState.Empty)
        val latest = MutableStateFlow(SystemFavoriteState.Empty)
        var lookup: Job? = null
        states(song).distinctUntilChanged().collect { state ->
            if (latest.value.target != state.target) {
                lookup?.cancel()
                lookup = null
            }
            latest.value = state
            send(state)
            // Keep the completed job as a one-attempt marker until this item or login leaves.
            // A confirmation for the same target must not cancel its own disk persistence.
            if (lookup == null && state.liked == null && state.target?.canReadMembership(song) == true) {
                lookup = launch {
                    try {
                        restore(song)
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                    }
                    // The foreground player's normal check starts at 700 ms. In-flight reads
                    // additionally share the repositories' per-account/recording freshness locks.
                    waitForForeground()
                    if (latest.value != state) return@launch
                    try {
                        refresh(song)
                    } catch (_: Exception) {
                        currentCoroutineContext().ensureActive()
                        // Keep observing. Failure does not establish a negative rating.
                    }
                }
            }
        }
    }
}.buffer(0).distinctUntilChanged()

class MediaSessionFavorites @Inject constructor(
    private val local: PlaylistRepository,
    private val netease: NeteaseAccountRepository,
    private val platform: PlatformAccountRepository,
) {
    private fun stateFor(song: Song): Flow<SystemFavoriteState> =
        queueFavoriteStates(flowOf(listOf(song)), local.favoriteIdsForUi, netease, platform, includePending = false).map { frame ->
            val row = frame[song] ?: return@map SystemFavoriteState.Empty
            SystemFavoriteState(SystemFavoriteTarget(song.stableKey, song.platformRowKey(), row.owner, row.credentialGeneration), row.liked)
        }

    internal fun observe(song: Flow<Song?>): Flow<SystemFavoriteState> = observeSystemFavorites(
        songs = song,
        states = ::stateFor,
        restore = { current ->
            if (current.source == MusicSource.NETEASE) netease.restoreLikedSongs()
            else platform.restoreLiked(current.source)
        },
        refresh = { current ->
            if (current.source == MusicSource.NETEASE) netease.refreshLikedSongs()
            else platform.refreshLiked(current)
        },
    )

    internal suspend fun setLiked(song: Song, displayed: SystemFavoriteTarget, liked: Boolean, stillCurrent: () -> Boolean) {
        val current = stateFor(song).first()
        check(stillCurrent()) { "当前播放歌曲已变化" }
        if (!current.needsWrite(displayed, liked)) return
        when (song.source) {
            MusicSource.LOCAL -> if (liked) local.addSongToPlaylist(FAVORITES_PLAYLIST_ID, song.id)
                else local.removeSongFromPlaylist(FAVORITES_PLAYLIST_ID, song.id)
            MusicSource.NETEASE -> check(netease.setSongLikedConfirmed(checkNotNull(song.neteaseServiceId()), liked, song,
                expectedOwner = checkNotNull(displayed.owner)))
            else -> check(platform.toggleLiked(song, currentlyLiked = !liked, expectedOwner = displayed.owner,
                expectedCredentialGeneration = displayed.generation) == liked)
        }
    }
}

internal val mediaSessionQueueCommands = intArrayOf(
    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_PREVIOUS,
    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    Player.COMMAND_SEEK_TO_NEXT,
)

internal fun isMediaSessionQueueCommand(command: Int): Boolean =
    command in mediaSessionQueueCommands

internal fun mediaSessionHasQueueItem(queueSize: Int, playerHasItem: Boolean): Boolean =
    queueSize > 0 || playerHasItem

@UnstableApi
internal fun Player.Commands.withQueueNavigation(): Player.Commands =
    buildUpon().addAll(*mediaSessionQueueCommands).build()

/**
 * Bridges system media controls to [PlayerController]'s complete queue.
 *
 * Online playback deliberately keeps only the current resolved item in ExoPlayer while the full
 * metadata queue lives in PlayerController. Exposing the raw ExoPlayer to MediaSession therefore
 * made Android hide Next and made Previous operate on the single resolved item. This forwarding
 * player keeps the transport commands available and routes them through the real app queue.
 */
@UnstableApi
class MediaSessionPlayer(
    private val controller: PlayerController,
) : SystemFavoritePlayer(controller.player) {
    override fun play() = controller.resumePlayback()
    override fun pause() = controller.pausePlayback()
    override fun stop() = controller.stopPlayback()
    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) controller.resumePlayback() else controller.pausePlayback()
    }

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().withQueueNavigation()

    override fun transformAvailableCommands(commands: Player.Commands): Player.Commands =
        commands.withQueueNavigation()

    override fun isCommandAvailable(command: Int): Boolean =
        isMediaSessionQueueCommand(command) || super.isCommandAvailable(command)

    override fun hasNextMediaItem(): Boolean =
        mediaSessionHasQueueItem(controller.queue.value.size, super.hasNextMediaItem())

    override fun hasPreviousMediaItem(): Boolean =
        mediaSessionHasQueueItem(controller.queue.value.size, super.hasPreviousMediaItem())

    override fun seekToNextMediaItem() = controller.next()

    override fun seekToNext() = controller.next()

    override fun seekToPreviousMediaItem() = controller.previous()

    override fun seekToPrevious() = controller.previous()

    override fun seekTo(positionMs: Long) = controller.seekTo(positionMs)

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (mediaItemIndex == currentMediaItemIndex) {
            controller.seekTo(positionMs)
        } else {
            controller.playAt(controller.sessionQueueIndex(mediaItemIndex))
            if (positionMs > 0L) controller.seekTo(positionMs)
        }
    }

    override fun seekBack() = controller.seekBy(-10_000L)

    override fun seekForward() = controller.seekBy(10_000L)
}

/** Observe the sink's media clock; all audio operations and buffers delegate unchanged. */
@UnstableApi
internal class VisualClockAudioSink(
    sink: AudioSink,
    private val spectrum: SpectrumProcessor,
    private val isActiveDeck: () -> Boolean = { true },
) : ForwardingAudioSink(sink) {
    private var input: ByteBuffer? = null
    private var inputTimeUs = Long.MIN_VALUE
    private var lastOffsetUs = 0L
    private var offsetSyncedForActive = false
    init { spectrum.usePresentationClock() }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        lastOffsetUs = outputStreamOffsetUs
        if (isActiveDeck()) {
            spectrum.setOutputStreamOffsetUs(outputStreamOffsetUs)
            offsetSyncedForActive = true
        } else {
            offsetSyncedForActive = false
        }
        super.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (isActiveDeck()) {
            if (!offsetSyncedForActive) {
                spectrum.setOutputStreamOffsetUs(lastOffsetUs)
                offsetSyncedForActive = true
            }
            if (input !== buffer || inputTimeUs != presentationTimeUs) {
                spectrum.beginSinkBuffer(presentationTimeUs)
                input = buffer
                inputTimeUs = presentationTimeUs
            }
        }
        val consumed = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (consumed) input = null
        return consumed
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (!isActiveDeck() || !spectrum.hasActiveObserver) return super.getCurrentPositionUs(sourceEnded)
        val epoch = spectrum.presentationClockEpoch()
        val before = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
        val position = super.getCurrentPositionUs(sourceEnded)
        val after = SystemClock.elapsedRealtimeNanos() / 1_000_000.0
        spectrum.updatePresentationPosition(position, (before + after) * .5, (after - before) * .5, epoch)
        return position
    }

    override fun flush() {
        input = null
        if (isActiveDeck()) spectrum.clearPresentationClock()
        super.flush()
    }

    override fun reset() {
        input = null
        if (isActiveDeck()) spectrum.clearPresentationClock()
        super.reset()
    }
}

/**
 * Keeps a failure available to playback policy while an owned automatic recovery stays quiet.
 * The controller calls this on its serialized playback thread; a ticket owns only one recovery.
 */
internal class PlaybackFailureNotices {
    private val mutableNotice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = mutableNotice.asStateFlow()

    var failure: String? = null
        private set

    class Ticket internal constructor(internal val failure: String)

    private var recovery: Ticket? = null

    /** A successful/new playback request retires both the failure and all older callbacks. */
    fun clear() {
        recovery = null
        failure = null
        mutableNotice.value = null
    }

    /** An explicit pause hides feedback without changing the internal resource-failure policy. */
    fun dismiss() {
        recovery = null
        mutableNotice.value = null
    }

    fun report(message: String) {
        recovery = null
        failure = message
        mutableNotice.value = message
    }

    fun beginRecovery(message: String): Ticket {
        val ticket = Ticket(message)
        recovery = ticket
        failure = message
        mutableNotice.value = null
        return ticket
    }

    fun isCurrent(ticket: Ticket): Boolean = recovery === ticket

    /** A final failure is published once, only while the recovery still owns the presentation. */
    fun finishRecovery(ticket: Ticket, message: String? = null): Boolean {
        if (!isCurrent(ticket)) return false
        report(message ?: ticket.failure)
        return true
    }
}

/** Called only when a resolver returned no local playable song. External handoff can be success. */
internal fun playbackResolutionFailureNotice(
    message: String?,
    externalStarted: Boolean,
    fallback: String,
): String? = if (externalStarted) null else message?.trim()?.takeIf(String::isNotEmpty) ?: fallback

internal fun Song.conflictsWithQishuiPlaylist(playlistKey: String?): Boolean =
    source != MusicSource.QISHUI && playlistKey?.startsWith("QISHUI:") == true

internal fun queuePlaybackUnavailableReason(song: Song, conflictingQishuiSource: Boolean = false): String? =
    if (conflictingQishuiSource) "歌曲来源与已保存的汽水歌单不一致，请从歌曲原音源重新选择"
    else QishuiSongProvider.playbackUnavailableReason(song)

/** Keep the saved occurrence and position. A named Qishui playlist cannot authenticate another source's audio. */
internal fun Song.restoredQueueMetadata(playlistKey: String? = null): Song =
    if (source == MusicSource.QQ || source == MusicSource.QISHUI || conflictsWithQishuiPlaylist(playlistKey)) {
        withoutAccountPlaybackResolution().copy(remoteHeaders = emptyMap(), externalPlaybackUri = null)
    } else this

/** A stored selection can resume later even when it never qualified for a timestamped recent play. */
internal fun canRecordRecentQueueSelection(song: Song, conflictingQishuiSource: Boolean, mediaId: String?, mediaRow: String?): Boolean =
    queuePlaybackUnavailableReason(song, conflictingQishuiSource) == null && (song.source != MusicSource.QQ ||
        song.remoteStreamUrl?.toHttpUrlOrNull() != null && mediaId == song.stableKey && mediaRow == song.platformRowKey())

/** Only new queues filter catalog-only neighbors. A restored queue retains every saved occurrence and index. */
internal fun inAppQueueSelection(
    songs: List<Song>, index: Int, playlistKey: String? = null, restoringSavedQueue: Boolean = false, onUnavailable: (String) -> Unit,
): Pair<List<Song>, Int>? {
    val selected = songs.getOrNull(index) ?: return null
    queuePlaybackUnavailableReason(selected, selected.conflictsWithQishuiPlaylist(playlistKey))?.let { reason ->
        onUnavailable(reason)
        return null
    }
    if (restoringSavedQueue || songs.none { queuePlaybackUnavailableReason(it, it.conflictsWithQishuiPlaylist(playlistKey)) != null }) {
        return songs to index
    }
    val newIndex = songs.subList(0, index).count {
        queuePlaybackUnavailableReason(it, it.conflictsWithQishuiPlaylist(playlistKey)) == null
    }
    return songs.filter {
        queuePlaybackUnavailableReason(it, it.conflictsWithQishuiPlaylist(playlistKey)) == null
    } to newIndex
}

/** In-memory provenance only. No credentials or signed URLs are carried by a deck owner. */
internal data class PlaybackAuthority(val source: MusicSource, val revision: Long, val pluginId: String? = null)

internal data class CrossfadeOwners(val outgoing: PlaybackAuthority, val incoming: PlaybackAuthority) {
    fun isCurrent(authorities: PlaybackAuthorities) =
        authorities.isCurrent(outgoing) && authorities.isCurrent(incoming)

    fun involves(sources: Set<MusicSource>) = outgoing.source in sources || incoming.source in sources
}

private val dedicatedSources = setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.QISHUI)

/** Main-thread only. Never retain raw credentials or persist the short-lived playback URL. */
internal class PrewarmedOnlineUrl(
    val song: Song,
    val owner: PlaybackAuthority,
    val requestedQuality: PlaybackQuality?,
    val resolvedAtMs: Long,
) {
    fun matches(target: Song, authorities: PlaybackAuthorities, quality: PlaybackQuality?, nowMs: Long): Boolean =
        authorities.isCurrent(owner) && owner == authorities.owner(target) && requestedQuality == quality &&
            song.source == target.source && song.stableKey == target.stableKey && !song.isTrial &&
            (song.source !in dedicatedSources || song.usesDedicatedPlaybackAccount == target.usesDedicatedPlaybackAccount) &&
            song.allowsAccountScopedMediaTools && !song.remoteStreamUrl.isNullOrBlank() &&
            (song.requestedPlaybackQuality == null || song.requestedPlaybackQuality == quality) &&
            song.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) != false &&
            isPrefetchedOnlineUrlFresh(resolvedAtMs, nowMs, sourceOnlineUrlMaxAgeMs(target.source))
}

/** A quality change invalidates cache reads without revoking a still-playing timeline. */
internal class ScopedPlaybackCache(private val authorities: PlaybackAuthorities) {
    private class Authority(
        val digest: String, val owner: PlaybackAuthority, val quality: PlaybackQuality?, val dedicated: Boolean,
    )

    private val cachedAudioAuthorityBySource = mutableMapOf<MusicSource, Authority>()
    private val revisions = mutableMapOf<MusicSource, Long>()
    val prewarmedOnlineUrls = mutableMapOf<String, PrewarmedOnlineUrl>()
    var transfer: Pair<MusicSource, Job>? = null

    fun revision(source: MusicSource) = revisions[source] ?: 0L

    fun publish(
        owner: PlaybackAuthority, revision: Long, quality: PlaybackQuality?, dedicated: Boolean, digest: String,
    ): Boolean {
        if (!authorities.isCurrent(owner) || revision(owner.source) != revision) return false
        cachedAudioAuthorityBySource[owner.source] = Authority(digest, owner, quality, dedicated)
        return true
    }

    fun authority(song: Song, quality: PlaybackQuality?): String? {
        val entry = cachedAudioAuthorityBySource[song.source] ?: return null
        return entry.digest.takeIf {
            entry.owner == authorities.owner(song) && entry.quality == quality &&
                (song.source !in dedicatedSources || entry.dedicated == song.usesDedicatedPlaybackAccount)
        }
    }

    fun invalidate(sources: Set<MusicSource>) {
        for (source in sources) {
            revisions[source] = revision(source) + 1
            cachedAudioAuthorityBySource.remove(source)
        }
        prewarmedOnlineUrls.values.removeAll { it.owner.source in sources }
        // The single writer's cancellation handler interrupts CacheWriter and the current OkHttp call.
        transfer?.takeIf { it.first in sources }?.second?.cancel()
    }
}

/** Main-thread snapshot shared by queue resolution, prefetch and the two overlap decks. */
internal class PlaybackAuthorities {
    val qqReads = QqPlaybackAccountReads()
    private val revisions = mutableMapOf<MusicSource, Long>()
    private val pluginRevisions = mutableMapOf<String, Long>()

    private fun revision(source: MusicSource, pluginId: String?): Long = when (source) {
        MusicSource.QQ -> qqReads.revision
        MusicSource.PLUGIN -> pluginRevisions[pluginId] ?: 0L
        else -> revisions[source] ?: 0L
    }

    fun owner(song: Song) = PlaybackAuthority(song.source, revision(song.source, song.pluginId), song.pluginId)
    fun isCurrent(owner: PlaybackAuthority) = owner.revision == revision(owner.source, owner.pluginId)

    /** Returns true if an in-flight selected QQ read owns the retry. */
    fun invalidate(sources: Set<MusicSource>, pluginId: String? = null): Boolean {
        for (source in sources) {
            when (source) {
                MusicSource.QQ -> Unit
                MusicSource.PLUGIN -> pluginRevisions[requireNotNull(pluginId)] = revision(source, pluginId) + 1
                else -> revisions[source] = revision(source, null) + 1
            }
        }
        return MusicSource.QQ in sources && qqReads.accountChanged()
    }
}

/** A QQ metadata row without a stream would otherwise fall back to a local MediaStore URI. */
internal fun authorizedQqQueueSong(
    row: Song, resolved: Song, queue: List<Song>, resolvedRevision: Long, currentRevision: Long,
): Song? =
    resolved.takeIf {
        resolvedRevision == currentRevision && row.source == MusicSource.QQ && it.remoteStreamUrl?.toHttpUrlOrNull() != null
    }
        ?.let { resolvedQueueSong(row, it, queue) }

internal fun PlaybackResolution.qqVipDeniedMetadata(row: Song, queue: List<Song>): Song? {
    if (row.source != MusicSource.QQ || !vipRequired || song != null || externalStarted) return null
    val observed = observedSong ?: return null
    return resolvedQueueSong(row, observed, queue)?.restoredQueueMetadata()
}

internal fun PlaybackResolution.deniesQqVip(row: Song, queue: List<Song>): Boolean =
    qqVipDeniedMetadata(row, queue) != null

internal fun sameQishuiPlaybackAccount(first: PlatformSession?, second: PlatformSession?): Boolean =
    first?.loggedIn == second?.loggedIn && first?.credentialGeneration == second?.credentialGeneration &&
        first?.userId == second?.userId && first?.vipKnown == second?.vipKnown && first?.vipType == second?.vipType

internal fun sameQqPlaybackAccount(first: PlatformSession?, second: PlatformSession?): Boolean =
    first?.userId == second?.userId && first?.loggedIn == second?.loggedIn &&
        first?.credentialGeneration == second?.credentialGeneration && first?.vipKnown == second?.vipKnown &&
        first?.vipType == second?.vipType && first?.writeReady == second?.writeReady

/** Prefetched online stream URLs expire in background playlists; TTL varies by platform CDN. */
internal const val ONLINE_PREFETCH_URL_MAX_AGE_MS = 10 * 60_000L

internal fun sourceOnlineUrlMaxAgeMs(source: MusicSource): Long = when (source) {
    MusicSource.NETEASE -> 10 * 60_000L
    MusicSource.QQ -> 6 * 60_000L
    MusicSource.KUGOU, MusicSource.BODIAN, MusicSource.QISHUI -> 4 * 60_000L
    MusicSource.PLUGIN -> 3 * 60_000L
    MusicSource.LOCAL, MusicSource.SPOTIFY -> ONLINE_PREFETCH_URL_MAX_AGE_MS
}

internal val ONLINE_RESOLUTION_RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L, 3_500L, 5_000L)

internal fun isPrefetchedOnlineUrlFresh(
    resolvedAtMs: Long?,
    nowMs: Long,
    maxAgeMs: Long = ONLINE_PREFETCH_URL_MAX_AGE_MS,
): Boolean {
    if (resolvedAtMs == null || maxAgeMs <= 0L) return false
    val age = nowMs - resolvedAtMs
    return age in 0L until maxAgeMs
}

internal const val LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS = 45_000L
internal const val LONG_BACKGROUND_PAUSE_REFRESH_MS = 180_000L
internal const val BUFFERING_STALL_RECOVERY_MS = 7_500L
internal const val READY_FROZEN_RECOVERY_MS = 3_500L

/**
 * Decides whether resuming a paused/idle online track MUST block to refresh a fresh signed stream
 * URL before playing, versus starting immediately from warm RAM buffer (0 ms delay!).
 *
 * Key responsiveness invariant: whenever ExoPlayer is `STATE_READY` with >= 3 s of audio still
 * buffered in RAM (and no error / expired DRM grant), resume plays IMMEDIATELY without calling
 * `stop()` or waiting on network API round-trips, while [shouldPrewarmOnlineUrlInBackground]
 * quietly pre-fetches a fresh signed URL off-main for seamless continuation or seeking.
 */
internal fun shouldRefreshOnlineStreamOnResume(
    isLocal: Boolean,
    hasPlayerError: Boolean,
    expiredGrant: Boolean,
    playbackState: Int,
    currentPositionMs: Long,
    savedPositionMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long,
    urlFresh: Boolean,
    pausedDurationMs: Long,
): Boolean {
    if (isLocal) return false
    if (hasPlayerError || expiredGrant) return true
    // Truncated / broken online stream that hit premature STATE_ENDED well before true track end:
    // refresh at saved position instead of letting STATE_ENDED reset progress to 0:00!
    if (playbackState == Player.STATE_ENDED) {
        val effectivePos = maxOf(currentPositionMs, savedPositionMs)
        return durationMs > 10_000L && effectivePos in 1_000L until (durationMs - 3_000L)
    }
    // If the entire song is already buffered in RAM all the way to EOF, no further CDN read is needed.
    val fullyBufferedToEnd = durationMs > 0L && bufferedPositionMs >= durationMs - 1_500L
    if (fullyBufferedToEnd && playbackState == Player.STATE_READY) return false
    // Warm RAM buffer still holds >= 3 s of audio in STATE_READY: start playback IMMEDIATELY (0 ms)
    // instead of tearing down warm MediaCodec/AudioTrack and waiting on a blocking URL API call!
    val remainingBufferMs = (bufferedPositionMs - currentPositionMs).coerceAtLeast(0L)
    if (playbackState == Player.STATE_READY && remainingBufferMs >= 3_000L) return false
    // Cold / shallow buffer: refresh synchronously only when URL expired or pause exceeded 3 min.
    if (!urlFresh) return true
    return pausedDurationMs >= LONG_BACKGROUND_PAUSE_REFRESH_MS && remainingBufferMs < 3_000L
}

/**
 * Returns `true` when an online track should silently pre-resolve a fresh signed URL in the
 * background (e.g., on foreground return while paused, or immediately after warm-buffer resume)
 * so later buffer extensions or user seeks never wait on a network API round-trip.
 */
internal fun shouldPrewarmOnlineUrlInBackground(
    isLocal: Boolean,
    expiredGrant: Boolean,
    bufferedPositionMs: Long,
    durationMs: Long,
    urlFresh: Boolean,
): Boolean {
    if (isLocal || expiredGrant) return false
    val fullyBufferedToEnd = durationMs > 0L && bufferedPositionMs >= durationMs - 1_500L
    if (fullyBufferedToEnd) return false
    return !urlFresh
}

/**
 * Guards UI `_positionMs` against being wiped to `0:00` by transient `STATE_IDLE` / `STATE_BUFFERING`
 * / error / mid-recovery reads of `player.currentPosition`.
 */
internal fun shouldSyncPlayerPositionToUi(
    livePositionMs: Long,
    existingUiPositionMs: Long,
    playbackState: Int,
    hasPlayerError: Boolean,
    recoveryInFlight: Boolean,
    hasPendingResumeSeek: Boolean,
): Boolean {
    if (livePositionMs < 0L) return false
    if (existingUiPositionMs <= 0L) return true
    if (hasPendingResumeSeek && livePositionMs < 1_500L) return false
    if (livePositionMs == 0L && (recoveryInFlight || hasPlayerError ||
            playbackState == Player.STATE_IDLE || playbackState == Player.STATE_BUFFERING)
    ) {
        return false
    }
    return true
}

internal enum class PlaybackStallAction {
    NONE,
    REFRESH_ONLINE_URL,
    RECOVER_STALLED_READY,
}

/**
 * Distinguishes explicit user/noisy/sleep pauses (which must ignore OS focus loss and never
 * auto-resume) from focus-loss-induced pauses (where `suppressPendingAutoplay` only holds stale
 * async URL resolutions while the interruption watcher owns recovery).
 */
internal fun shouldIgnoreAudioFocusLoss(
    isFadingOutToPause: Boolean,
    suppressPendingAutoplay: Boolean,
    pausedByAudioFocusLoss: Boolean,
): Boolean = isFadingOutToPause || (suppressPendingAutoplay && !pausedByAudioFocusLoss)

/**
 * Allows OS `AUDIOFOCUS_GAIN` to resume when playback was paused by an external focus loss,
 * even though `suppressPendingAutoplay` temporarily blocked stale in-flight URL resolutions.
 */
internal fun canResumeAfterFocusRegain(
    resumeAfterInterruption: Boolean,
    allowConcurrentPlayback: Boolean,
    isFadingOutToPause: Boolean,
    suppressPendingAutoplay: Boolean,
    pausedByAudioFocusLoss: Boolean,
): Boolean = resumeAfterInterruption && !allowConcurrentPlayback && !isFadingOutToPause &&
    (!suppressPendingAutoplay || pausedByAudioFocusLoss)

/**
 * Detects a mid-track truncated online HTTP stream that triggered premature `STATE_ENDED`
 * well before the container's own parsed [mediaDurationMs] (never comparing against catalog
 * metadata so legitimately shorter audio files or trial clips never loop).
 */
internal fun isPrematureOnlineTrackEnd(
    isLocal: Boolean,
    isTrial: Boolean,
    playWhenReady: Boolean,
    suppressPendingAutoplay: Boolean,
    fadingOutToPause: Boolean,
    sleepWaitingForTrackEnd: Boolean,
    mediaDurationMs: Long,
    positionMs: Long,
    recoveryAttempts: Int,
): Boolean {
    if (isLocal || isTrial || !playWhenReady || suppressPendingAutoplay || fadingOutToPause || sleepWaitingForTrackEnd) {
        return false
    }
    if (recoveryAttempts >= 2) return false
    return mediaDurationMs > 15_000L && positionMs in 1_000L until (mediaDurationMs - 5_000L)
}

/** Evaluates active playback watchdog state (never fires while paused or already recovering). */
internal fun detectPlaybackStallAction(
    isLocal: Boolean,
    playWhenReady: Boolean,
    isPlaying: Boolean,
    playbackState: Int,
    suppressed: Boolean,
    fadingOutToPause: Boolean,
    recoveryInFlight: Boolean,
    stalledElapsedMs: Long,
    hasPlayerError: Boolean = false,
    hasMediaItem: Boolean = true,
): PlaybackStallAction {
    if (!playWhenReady || suppressed || fadingOutToPause || recoveryInFlight) return PlaybackStallAction.NONE
    if (playbackState == Player.STATE_BUFFERING && !isLocal && stalledElapsedMs >= BUFFERING_STALL_RECOVERY_MS) {
        return PlaybackStallAction.REFRESH_ONLINE_URL
    }
    if (playbackState == Player.STATE_READY && !isPlaying && stalledElapsedMs >= READY_FROZEN_RECOVERY_MS) {
        return PlaybackStallAction.RECOVER_STALLED_READY
    }
    if (playbackState == Player.STATE_IDLE && !hasPlayerError && hasMediaItem &&
        stalledElapsedMs >= READY_FROZEN_RECOVERY_MS
    ) {
        return PlaybackStallAction.RECOVER_STALLED_READY
    }
    return PlaybackStallAction.NONE
}

internal fun playbackLoadErrorRetryDelayMs(httpResponseCode: Int?, errorCount: Int): Long {
    if (httpResponseCode != null && httpResponseCode in setOf(401, 403, 404, 410)) {
        return C.TIME_UNSET
    }
    return when (errorCount) {
        1 -> 600L
        2 -> 1_500L
        3 -> 3_000L
        else -> C.TIME_UNSET
    }
}

/**
 * Fails fast on expired signed CDN HTTP errors (401/403/404/410) so [PlayerController] immediately
 * refreshes a fresh URL in ~250ms, while permitting 3 quick retries (up to ~5.1s total) across
 * transient Wi-Fi/5G handoffs, idle CDN socket resets, and 5xx blips without aborting playback.
 */
@UnstableApi
internal class SongLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(3) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val httpError = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
        if (httpError != null) {
            return playbackLoadErrorRetryDelayMs(httpError.responseCode, loadErrorInfo.errorCount)
        }
        if (super.getRetryDelayMsFor(loadErrorInfo) == C.TIME_UNSET) {
            return C.TIME_UNSET
        }
        return playbackLoadErrorRetryDelayMs(null, loadErrorInfo.errorCount)
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = 3
}

/**
 * Distinguishes transient network/vkey outages during background playback from authoritative
 * terminal rejections (VIP/rights denial, expired login, rate limit, unavailable/copyright track).
 */
internal fun shouldRetryOnlinePlaybackResolution(
    resolution: PlaybackResolution,
    source: MusicSource,
): Boolean {
    if (source == MusicSource.LOCAL || source == MusicSource.SPOTIFY) return false
    if (resolution.song != null || resolution.externalStarted || resolution.vipRequired) return false
    if (resolution.observedSong != null) return false
    val message = resolution.message.orEmpty()
    if (message.isBlank()) return true
    val terminalMarkers = listOf(
        "会员", "绿钻", "VIP", "vip", "登录", "版权", "下架", "试听", "无权",
        "频率受限", "429", "401", "403", "暂未提供", "暂未向", "未提供", "已停用",
        "需要另行适配", "插件未返回", "缺少有效", "缺少歌曲标识", "未提供这首歌的音频",
        "不符", "不可播放", "账号或播放设置正在变化",
    )
    return terminalMarkers.none { it in message }
}

/** The same visible occurrence must still own this request when its account-scoped resolver returns. */
internal class PendingQueueSelection(private val request: Long, private val itemUid: String, private val qqAccountRevision: Long?) {
    fun index(liveRequest: Long, liveQqAccount: Long, uids: List<String>, currentIndex: Int?): Int? {
        if (request != liveRequest || qqAccountRevision != null && qqAccountRevision != liveQqAccount) return null
        return currentQueueItemIndex(uids, currentIndex, itemUid)
    }
}

/** Main-thread reads retry for a new QQ session while their original queue occurrence still owns playback. */
internal class QqPlaybackAccountReads {
    var revision = 0L
        private set

    private class Attempt(
        val owner: Job,
        val read: Job,
        val selected: () -> Boolean,
        val changed: CompletableDeferred<Unit> = CompletableDeferred(),
    )

    private var pending: Attempt? = null

    fun accountChanged(): Boolean {
        revision++
        val attempt = pending ?: return false
        if (!attempt.owner.isActive || !attempt.selected()) return false
        if (!attempt.read.isActive && !attempt.changed.isCompleted) return false
        attempt.changed.complete(Unit)
        attempt.read.cancel()
        return true
    }

    fun finishRead(job: Job?) {
        if (pending?.read === job) pending = null
    }

    suspend fun read(selected: () -> Boolean, resolve: suspend (Long) -> Unit) = supervisorScope {
        while (selected()) {
            val account = revision
            val work = async(start = CoroutineStart.LAZY) { resolve(account) }
            val attempt = Attempt(coroutineContext.job, work, selected)
            pending = attempt
            try {
                work.start()
                val retry = select {
                    attempt.changed.onAwait { true }
                    work.onAwait { false }
                }
                if (!retry) break
            } finally {
                if (pending === attempt) pending = null
            }
        }
    }
}

/** One playback action owns its notice, three-second grace and any subsequent denied queue entries. */
internal class QqVipQueueAdvance(allowAdvance: Boolean = true) {
    private val denied = mutableSetOf<String>()
    private var job: Job? = null
    private var cancelled = !allowAdvance
    val canAdvance: Boolean get() = !cancelled

    fun attach(resolution: Job?) { job = resolution }

    fun cancel(wholeSelection: Boolean = false) {
        cancelled = true
        if (wholeSelection || denied.isNotEmpty()) job?.cancel()
    }

    suspend fun nextAfterDenial(
        itemUid: String,
        itemUids: List<String>,
        selectedIndex: () -> Int?,
        enabled: suspend () -> Boolean,
        mode: PlayMode,
        navigator: ShuffleQueueNavigator,
        postNotice: () -> Unit,
        wait: suspend (Long) -> Unit = { delay(it) },
    ): Int? {
        if (selectedIndex() == null) return null
        val first = denied.isEmpty()
        if (!denied.add(itemUid)) return null
        if (first) postNotice()
        if (cancelled || denied.size >= itemUids.size || denied.size >= MAX_CONSECUTIVE_AUTO_SKIPS || !enabled()) return null
        if (first) wait(3_000L) else yield()
        if (!enabled() || cancelled) return null
        var index = selectedIndex() ?: return null
        // A denied item cannot repeat. Like explicit Next, leave Repeat One active for the next playable item.
        val shuffle = navigator.takeIf { mode == PlayMode.SHUFFLE }
        fun advance(): Boolean {
            index = shuffle?.next(itemUids.size, index) ?: nextOnlineQueueIndex(itemUids.size, index)
            return index in itemUids.indices && itemUids[index] !in denied
        }
        if (advance()) return index
        // A rewound shuffle cursor can have repeated entries in its retained forward history.
        // Consume that real path and its current bag. The next full bag contains every other row.
        val retained = shuffle?.knownNeighbors(itemUids.size, index, Int.MAX_VALUE)?.next?.size ?: 0
        repeat(retained) { if (advance()) return index }
        repeat(itemUids.size) { if (advance()) return index }
        return null
    }

    companion object {
        internal const val MAX_CONSECUTIVE_AUTO_SKIPS = 10
    }
}

/** Identity comes from the released player's actual MediaItem, never early UI metadata. */
internal data class PlaybackRecoveryDuration(val songKey: String, val durationMs: Long)

internal fun playbackRecoveryKnownDuration(
    songKey: String,
    released: PlaybackRecoveryDuration?,
    metadataDurationMs: Long,
): Long = released?.takeIf { it.songKey == songKey && it.durationMs > 0L }?.durationMs
    ?: metadataDurationMs.coerceAtLeast(0L)

/** Only the explicit empty-timeline rebuild owns this temporary progress snapshot. */
internal class PlaybackRecoveryProgress(
    val songKey: String,
    private val player: Any,
    private val request: Long,
    positionMs: Long,
    knownDurationMs: Long,
) {
    var positionMs = positionMs.coerceAtLeast(0L)
        private set
    private var durationMs = knownDurationMs.coerceAtLeast(0L)

    private fun owns(player: Any, request: Long, songKey: String?): Boolean =
        this.player === player && this.request == request && this.songKey == songKey

    private fun matches(player: Any, request: Long, songKey: String?, mediaKey: String?): Boolean =
        owns(player, request, songKey) && this.songKey == mediaKey

    /** An in-flight URL keeps its playback intent while a seek changes its install position. */
    fun seekPending(player: Any, request: Long, songKey: String?, positionMs: Long): Boolean {
        if (!owns(player, request, songKey)) return false
        this.positionMs = positionMs.coerceAtLeast(0L)
        return true
    }

    fun transition(
        player: Any,
        request: Long,
        songKey: String?,
        mediaKey: String?,
        playlistRebuilt: Boolean,
        mediaDurationMs: Long,
    ): PlaybackRecoveryProgressSnapshot? {
        if (!playlistRebuilt || !matches(player, request, songKey, mediaKey)) return null
        if (mediaDurationMs > 0L) durationMs = mediaDurationMs
        return PlaybackRecoveryProgressSnapshot(positionMs, durationMs)
    }

    fun ready(
        player: Any,
        request: Long,
        songKey: String?,
        mediaKey: String?,
        mediaPositionMs: Long,
        mediaDurationMs: Long,
    ): PlaybackRecoveryProgressSnapshot? {
        if (!matches(player, request, songKey, mediaKey)) return null
        if (mediaDurationMs > 0L) durationMs = mediaDurationMs
        return PlaybackRecoveryProgressSnapshot(
            mediaPositionMs.coerceAtLeast(0L),
            durationMs,
            complete = mediaDurationMs > 0L,
        )
    }
}

internal data class PlaybackRecoveryProgressSnapshot(
    val positionMs: Long,
    val durationMs: Long,
    val complete: Boolean = false,
)

/** Shared HTTP transport; allows safe http->https CDN upgrades while blocking https->http downgrades. */
@UnstableApi
internal fun playbackDataSourceFactory(context: Context, clients: SongHttpClients): DataSource.Factory =
    DefaultDataSource.Factory(context, OkHttpDataSource.Factory(scopedPlaybackRequestClient(clients, emptySet())))

@UnstableApi
internal fun MediaItem.primaryMedia(): PrimaryMedia? {
    val tag = localConfiguration?.tag
    val media = (tag as? PlaybackHttpRequest)?.primaryMedia ?: tag as? PrimaryMedia
    return media?.takeIf { it.stableKey == mediaId }
}

/** A replacement queue may already have installed a different occurrence of the same song. */
@UnstableApi
internal fun Player.retractFusionItem(
    expected: PrimaryMedia, identityAt: (Int) -> PrimaryMedia? = { getMediaItemAt(it).primaryMedia() },
) {
    if (mediaItemCount == 2 && currentMediaItemIndex == 0 && identityAt(1) == expected) removeMediaItem(1)
}

/** Kept only in the live MediaItem; account headers never enter saved queues. */
internal class PlaybackHttpRequest(
    val headers: Map<String, String>,
    val qishuiPlayback: QishuiPlaybackSession? = null,
    val primaryMedia: PrimaryMedia? = null,
) {
    override fun toString(): String = "PlaybackHttpRequest(redacted)"
}

/**
 * Forces Media3 to recreate the [MediaSource] (and any ClearKey DRM session manager / custom HTTP
 * headers) whenever [PlaybackHttpRequest] changes even if the underlying stream URI matches.
 */
@UnstableApi
private class TransportScopedMediaSource(
    delegate: MediaSource,
    private val transport: PlaybackHttpRequest,
) : androidx.media3.exoplayer.source.WrappingMediaSource(delegate) {
    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean {
        val next = mediaItem.localConfiguration?.tag as? PlaybackHttpRequest ?: return false
        if (transport.qishuiPlayback != null || next.qishuiPlayback != null) return false
        return transport.primaryMedia == next.primaryMedia &&
            transport.headers == next.headers && super.canUpdateMediaItem(mediaItem)
    }
}

/**
 * Returns `true` only when [error] indicates genuinely corrupted/unparseable media or disk-cache
 * failure—never evicting valid already-cached audio spans on transient HTTP 403/410 URL expiry or
 * network drops so seeking & track revisits stay instant!
 */
internal fun shouldEvictAudioCacheOnErrorCode(errorCode: Int, hasCacheExceptionCause: Boolean): Boolean {
    if (errorCode in setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        )
    ) {
        return true
    }
    return hasCacheExceptionCause
}

@UnstableApi
internal fun shouldEvictAudioCacheOnPlayerError(error: PlaybackException): Boolean =
    shouldEvictAudioCacheOnErrorCode(
        errorCode = error.errorCode,
        hasCacheExceptionCause = generateSequence<Throwable>(error) { it.cause }.any { it is Cache.CacheException },
    )

@UnstableApi
internal fun playbackMediaSourceFactory(context: Context, clients: SongHttpClients): MediaSource.Factory {
    val loadErrorPolicy = SongLoadErrorHandlingPolicy()
    val extractorsFactory = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setConstantBitrateSeekingAlwaysEnabled(true)
    val defaults = DefaultMediaSourceFactory(context, extractorsFactory)
        .setDataSourceFactory(playbackDataSourceFactory(context, clients))
        .setLoadErrorHandlingPolicy(loadErrorPolicy)
    return object : MediaSource.Factory by defaults {
        override fun createMediaSource(mediaItem: MediaItem): MediaSource {
            val configuration = mediaItem.localConfiguration
            val transport = configuration?.tag as? PlaybackHttpRequest
            val cacheKey = configuration?.customCacheKey?.takeIf(::isAudioDiskCacheKey)
            if (transport == null && cacheKey == null) return defaults.createMediaSource(mediaItem)

            val upstream = if (transport == null) playbackDataSourceFactory(context, clients) else {
                val client = scopedPlaybackRequestClient(clients, transport.headers.keys)
                DefaultDataSource.Factory(context, OkHttpDataSource.Factory(client)
                    .setDefaultRequestProperties(transport.headers))
            }
            transport?.qishuiPlayback?.let {
                return TransportScopedMediaSource(authorizedQishuiMediaSource(mediaItem, upstream, it), transport)
            }
            val source = if (cacheKey == null) upstream else neighborCachedPlaybackSource(context, cacheKey, upstream)
            val created = DefaultMediaSourceFactory(context, extractorsFactory)
                .setDataSourceFactory(source)
                .setLoadErrorHandlingPolicy(loadErrorPolicy)
                .createMediaSource(mediaItem)
            return if (transport != null) TransportScopedMediaSource(created, transport) else created
        }
    }
}

/**
 * Follows up to 5 HTTP 30x redirects (allowing http->https upgrades while blocking https->http
 * downgrades). Across different origins, strips sensitive credential headers while preserving
 * non-credential headers such as `User-Agent` (and allowlisted `Referer` for verified CDN mirrors)
 * so YouTube Music, Bilibili, Qishui, and Bodian edge redirects never fail with HTTP 403.
 */
internal fun scopedPlaybackRequestClient(clients: SongHttpClients, requestHeaderNames: Set<String>): OkHttpClient =
    clients.playback.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            var request = chain.request()
            var response = chain.proceed(request)
            var redirects = 0
            while (response.code in playbackRedirectCodes) {
                val location = response.header("Location") ?: break
                val next = request.url.resolve(location) ?: break
                if (++redirects > 5 || (request.url.isHttps && !next.isHttps)) {
                    response.close()
                    throw IOException("音频重定向不可用")
                }
                val nextRequest = request.newBuilder().url(next).apply {
                    if (!sameOrigin(request.url, next)) {
                        requestHeaderNames.forEach { name ->
                            if (shouldStripHeaderOnCrossOriginRedirect(name, request.url, next)) {
                                removeHeader(name)
                            }
                        }
                        removeHeader("Authorization")
                        removeHeader("Cookie")
                        removeHeader("Proxy-Authorization")
                    }
                }.build()
                response.close()
                request = nextRequest
                response = chain.proceed(request)
            }
            response
        }
        .build()

internal fun shouldStripHeaderOnCrossOriginRedirect(
    headerName: String,
    from: HttpUrl,
    to: HttpUrl,
): Boolean {
    if (headerName.equals("User-Agent", ignoreCase = true) ||
        headerName.equals("Accept", ignoreCase = true) ||
        headerName.equals("Accept-Language", ignoreCase = true) ||
        headerName.equals("Range", ignoreCase = true)
    ) {
        return false
    }
    if (headerName.equals("Referer", ignoreCase = true)) {
        val targetHost = to.host.lowercase()
        val bilibiliCdn = targetHost.endsWith(".bilivideo.com") ||
            targetHost.endsWith(".bilivideo.cn") ||
            targetHost.endsWith(".hdslb.com") ||
            targetHost.endsWith(".akamaized.net")
        return !(bilibiliCdn || sameRegistrableDomain(from.host, to.host))
    }
    return true
}

private fun sameRegistrableDomain(firstHost: String, secondHost: String): Boolean {
    val a = firstHost.lowercase().split('.')
    val b = secondHost.lowercase().split('.')
    if (a.size < 2 || b.size < 2) return firstHost.equals(secondHost, ignoreCase = true)
    return a[a.lastIndex] == b[b.lastIndex] && a[a.lastIndex - 1] == b[b.lastIndex - 1]
}

private val playbackRedirectCodes = setOf(300, 301, 302, 303, 307, 308)

private fun sameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
    first.scheme == second.scheme && first.host == second.host && first.port == second.port

internal fun pluginStreamMimeType(type: String?): String? = when (type?.lowercase()) {
    "mp3" -> MimeTypes.AUDIO_MPEG
    "flac" -> MimeTypes.AUDIO_FLAC
    "ogg" -> MimeTypes.AUDIO_OGG
    "wav" -> MimeTypes.AUDIO_WAV
    "m4a" -> MimeTypes.AUDIO_MP4
    "aac" -> MimeTypes.AUDIO_AAC
    "webm" -> MimeTypes.AUDIO_WEBM
    else -> null
}

/**
 * One read of each completed PCM frame supplies the original mono average and
 * independent channels. [onFrame] must consume, not retain, the reused channel
 * array. No playback buffer is changed and no array is allocated per frame.
 * Phase-safe rhythm filters operate per channel before combining their powers;
 * this decoder deliberately does not rectify samples into a synthetic waveform.
 */
internal class TimedStereoAnalysisPcmDecoder(
    private val encoding: VisualPcmEncoding,
    private val channels: Int,
    private val rate: Int,
) {
    fun interface FrameConsumer {
        fun onFrame(mono: Float, channels: FloatArray, frame: Long, timeUs: Long)
    }

    init { require(channels in 1..32 && rate > 0) }
    private val frameBytes = encoding.bytesPerSample * channels
    private val partial = ByteArray(frameBytes)
    private val channelSamples = FloatArray(channels)
    private var partialSize = 0
    private var expectedByte = Long.MIN_VALUE
    private var nextFrame = 0L
    private var anchorFrame = 0L
    private var anchorUs = Long.MIN_VALUE

    fun reset() { partialSize = 0; expectedByte = Long.MIN_VALUE; anchorUs = Long.MIN_VALUE }

    fun decode(
        bytes: ByteArray,
        size: Int,
        start: Long,
        pts: Long,
        includeChannels: Boolean = true,
        onFrame: FrameConsumer,
    ) {
        require(size in 0..bytes.size && start >= 0L)
        val packetFrame = start / frameBytes
        val expectedPts = if (anchorUs == Long.MIN_VALUE) Long.MIN_VALUE else
            anchorUs + (packetFrame - anchorFrame) * 1_000_000L / rate
        val clockChanged = (pts == Long.MIN_VALUE) != (anchorUs == Long.MIN_VALUE) ||
            (pts != Long.MIN_VALUE && expectedPts != Long.MIN_VALUE &&
                kotlin.math.abs(pts - expectedPts) > maxOf(4L, 2_000_000L / rate))
        if (expectedByte == Long.MIN_VALUE || start != expectedByte || clockChanged) {
            reset()
            nextFrame = (start + frameBytes - 1) / frameBytes
            anchorFrame = packetFrame
            anchorUs = pts
        }
        expectedByte = start + size
        var offset = if (partialSize == 0) ((frameBytes - start % frameBytes) % frameBytes).toInt() else 0
        if (offset >= size) return
        if (partialSize > 0) {
            val count = minOf(frameBytes - partialSize, size - offset)
            bytes.copyInto(partial, partialSize, offset, offset + count)
            partialSize += count; offset += count
            if (partialSize == frameBytes) { emit(partial, 0, includeChannels, onFrame); partialSize = 0 }
        }
        while (offset + frameBytes <= size) {
            emit(bytes, offset, includeChannels, onFrame)
            offset += frameBytes
        }
        if (offset < size) { partialSize = size - offset; bytes.copyInto(partial, 0, offset, size) }
    }

    private fun emit(bytes: ByteArray, start: Int, includeChannels: Boolean, onFrame: FrameConsumer) {
        var sum = 0f
        var offset = start
        for (channel in 0 until channels) {
            val value = when (encoding) {
                VisualPcmEncoding.PCM_16 -> {
                    val signed = (bytes[offset].toInt() and 0xff) or (bytes[offset + 1].toInt() shl 8)
                    signed / 32768f
                }
                VisualPcmEncoding.PCM_FLOAT -> Float.fromBits(
                    (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8) or
                        ((bytes[offset + 2].toInt() and 0xff) shl 16) or (bytes[offset + 3].toInt() shl 24),
                )
            }
            val sample = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
            sum += sample
            if (includeChannels) channelSamples[channel] = sample
            offset += encoding.bytesPerSample
        }
        val frame = nextFrame++
        val time = if (anchorUs == Long.MIN_VALUE) Long.MIN_VALUE else
            anchorUs + (frame - anchorFrame) * 1_000_000L / rate
        onFrame.onFrame(sum / channels, channelSamples, frame, time)
    }
}
