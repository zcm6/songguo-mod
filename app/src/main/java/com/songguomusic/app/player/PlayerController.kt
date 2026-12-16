package com.songguomusic.app.player

import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.app.ForegroundServiceStartNotAllowedException
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.data.db.RecentDao
import com.songguomusic.app.data.db.RecentPlayEntity
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.defaultPlaybackQuality
import com.songguomusic.app.data.model.mergePlaybackQualityAvailability
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.playbackQualityLongLabel
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.supportsPlaybackQuality
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.remote.withNeteaseAvailabilityFrom
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.data.listening.ListeningTrackMetadata
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.QishuiSongProvider
import com.songguomusic.app.player.listening.*
import com.songguomusic.app.player.history.HistoryPlaybackGuard
import com.songguomusic.app.player.history.HistoryReplayEngine
import com.songguomusic.app.player.history.historyReplayDayQueueSource
import com.songguomusic.app.player.history.historyReplayTrackMatches
import com.songguomusic.app.player.history.planHistorySingleReplay
import com.songguomusic.app.player.history.restoredHistoryReplayDay
import com.songguomusic.app.data.prefs.PlaybackSessionRepository
import com.songguomusic.app.data.prefs.RecentSession
import com.songguomusic.app.data.prefs.recentQueueSourceKey
import com.songguomusic.app.data.prefs.recentSourceKey
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.AudioDecoderPreference
import com.songguomusic.app.data.prefs.PlaybackInterruptionSettings
import com.songguomusic.app.data.prefs.MAX_NEIGHBOR_PREFETCH_COUNT
import com.songguomusic.app.data.repository.LyricsRepository
import com.songguomusic.app.data.local.resolveSavedPlaybackQueue
import com.songguomusic.app.data.repository.MusicRepository
import com.songguomusic.app.ui.components.warmPlayerAndSharedArtwork
import com.songguomusic.app.ui.components.AppNoticeCenter
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.data.remote.allowsAccountScopedMediaTools
import com.songguomusic.app.data.remote.usesDedicatedPlaybackAccount
import com.songguomusic.app.data.remote.DedicatedPlaybackPolicyKey
import com.songguomusic.app.data.remote.QishuiDedicatedPlaybackPolicyKey
import com.songguomusic.app.data.remote.QqDedicatedPlaybackPolicyKey
import com.songguomusic.app.data.remote.QishuiPlaybackAccountRepository
import com.songguomusic.app.data.remote.QqPlaybackAccountRepository
import com.songguomusic.app.data.remote.playbackCookieFingerprint
import com.songguomusic.app.data.remote.NeteasePlaybackAccountRepository
import com.songguomusic.app.data.remote.withoutAccountPlaybackResolution
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import com.songguomusic.app.data.prefs.AudioTransitionMode
import com.songguomusic.app.player.fusion.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId
import java.security.MessageDigest
import java.util.UUID
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** 播放模式（网易云式三态）：列表循环 → 随机播放 → 单曲循环 */
enum class PlayMode { LIST_LOOP, SHUFFLE, REPEAT_ONE }

internal fun Song.qualitySwitchObservation(observed: Song, isCurrent: () -> Boolean): Song? {
    if (!isCurrent()) return null
    return if (source == MusicSource.NETEASE) withNeteaseAvailabilityFrom(observed)
    else mergePlaybackQualityAvailability(
        available = observed.availablePlaybackQualities.orEmpty(),
        unavailable = observed.unavailablePlaybackQualities.orEmpty(),
    )
}

internal fun decodePlayMode(raw: String?): PlayMode =
    PlayMode.entries.firstOrNull { it.name == raw } ?: PlayMode.LIST_LOOP

internal fun nextPlayMode(current: PlayMode): PlayMode = when (current) {
    PlayMode.LIST_LOOP -> PlayMode.SHUFFLE
    PlayMode.SHUFFLE -> PlayMode.REPEAT_ONE
    PlayMode.REPEAT_ONE -> PlayMode.LIST_LOOP
}

data class SleepTimerState(
    val endEpochMs: Long? = null,
    val durationMinutes: Int? = null,
    val finishCurrentTrack: Boolean = false,
    val waitingForTrackEnd: Boolean = false,
) {
    val isActive: Boolean get() = endEpochMs != null || waitingForTrackEnd
}

internal data class PlaybackPrefetchNeighbors(
    val current: Song? = null,
    val previous: List<Song> = emptyList(),
    val next: List<Song> = emptyList(),
    val ready: Boolean = false,
    val audioScope: PlaybackNeighborAudioScope? = null,
)

internal data class PlaybackNeighborAudioScope(
    val currentItemUid: String,
    val revision: Long,
    val accountRevision: Long,
)

private const val NEIGHBOR_AUDIO_MAX_AGE_MS = 5 * 60_000L

internal class NeighborAudioResolution(
    val targetIdentity: String,
    val song: Song,
    val owner: PlaybackAuthority,
    val authority: String,
    val cacheKey: String,
    val completedAtMs: Long,
) {
    fun isUsableFor(target: Song, liveOwner: PlaybackAuthority, nowMs: Long): Boolean =
        owner == liveOwner && owner.source == target.source && targetIdentity == target.neighborAudioIdentity() &&
            nowMs - completedAtMs in 0 until NEIGHBOR_AUDIO_MAX_AGE_MS
}

/**
 * 全局播放控制器：持有唯一的 ExoPlayer 实例，
 * 向 UI 暴露播放状态（当前歌曲 / 播放进度 / 队列 / 频谱）。
 */
@UnstableApi
internal data class LyricPlaybackClockSample(
    val positionMs: Long,
    val isActuallyPlaying: Boolean,
    val playbackSpeed: Float = 1f,
)

@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext private val context: Context,
    val spectrumProcessor: SpectrumProcessor,
    private val recentDao: RecentDao,
    private val playbackSessionRepository: PlaybackSessionRepository,
    private val settingsRepository: SettingsRepository,
    private val listeningRecords: ListeningRecordRepository,
    private val neteaseAccounts: NeteaseAccountRepository,
    private val dedicatedAccounts: NeteasePlaybackAccountRepository,
    private val dedicatedQishuiAccounts: QishuiPlaybackAccountRepository,
    private val dedicatedQqAccounts: QqPlaybackAccountRepository,
    private val platformAccounts: PlatformAccountRepository,
    private val musicRepository: MusicRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val startupFavoriteRestorer: StartupFavoriteRestorer,
    private val httpClients: SongHttpClients,
    private val musicPlugins: MusicPluginRepository,
    private val lyricsRepository: dagger.Lazy<LyricsRepository>,
) {

    companion object {
        private const val TAG = "SongguoMusic"
        private const val NEIGHBOR_AUDIO_MAX_RESOLUTIONS = 12
        private const val NEIGHBOR_AUDIO_START_BUFFER_MS = 5_000L
        private const val NEIGHBOR_AUDIO_YIELD_BUFFER_MS = 2_500L
        private const val BACKGROUND_PLAYING_INTERVAL_MS = 4_500L
        private const val PROGRESS_PERSIST_INTERVAL_MS = 15_000L
        private const val BACKGROUND_PROGRESS_PERSIST_INTERVAL_MS = 60_000L
        private const val MAX_ONLINE_REFRESH_ATTEMPTS = 3
        private const val MAX_LOCAL_CONSECUTIVE_SKIPS = 5
        private val MUSIC_AUDIO_ATTRIBUTES = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    }

    /** 服务销毁时会 release 并置空；下次访问时按需重建 */
    @Volatile
    private var playerInstance: ExoPlayer? = null
    @Volatile
    private var activeAudioRenderer: PreferredAudioRenderer? = null
    @Volatile
    private var offloadFallbackSongKey: String? = null
    @Volatile
    private var softwareFallbackSongKey: String? = null
    private var playbackWakeMode = C.WAKE_MODE_NETWORK
    private var internalFocusToggleDepth = 0
    private var internalFocusPauseDepth = 0
    private var onlineRefreshGeneration = 0L
    private var onlineRefreshAttemptCount = 0
    private var preservedTransitionPositionMs: Long? = null
    private var pendingSeekPositionMs: Long? = null
    private var pendingResumeSeekTarget: Pair<String, Long>? = null
    private var pendingResumeSeekIssued = false
    private var pendingManualSeekHold: Pair<Long, Long>? = null
    private var lastPausedAtElapsedMs: Long = 0L
    private var lastManualSeekAtElapsedMs: Long = 0L
    private var lastManualResumeAtElapsedMs: Long = 0L
    private var prewarmOnlineUrlKey: String? = null
    private var prewarmSource: MusicSource? = null
    private var prewarmOnlineUrlJob: Job? = null
    private var stallWatchStartMs: Long = 0L
    private var stallWatchKey: String = ""
    private var stallWatchLastBufferedMs: Long = -1L
    private var stallWatchRecoveryAttempts: Int = 0
    private var consecutiveLocalErrorSkips = 0
    private var pausedByAudioFocusLoss = false
    private var prematureEndRecoveryKey: String? = null
    private var prematureEndRecoveryCount: Int = 0
    @Volatile private var lastPauseReason: String = "none"
    @Volatile private var lastPauseEventElapsedMs: Long = 0L
    internal var onPrimaryPlayerSwapped: ((ExoPlayer) -> Unit)? = null

    private fun recordPauseDiagnostic(reason: String, target: Player? = playerInstance) {
        lastPauseReason = reason
        lastPauseEventElapsedMs = SystemClock.elapsedRealtime()
        Log.i(
            TAG,
            "pauseEvent reason=$reason state=${target?.playbackState} pwr=${target?.playWhenReady} " +
                "playing=${target?.isPlaying} focus=[${sharedAudioFocus.describeState()}]",
        )
    }

    internal fun activePlayerOrNull(): ExoPlayer? = playerInstance

    val player: ExoPlayer
        get() = playerInstance ?: buildDeckPlayer(attachAsPrimary = true).let { bundle ->
            playerInstance = bundle.player
            activeAudioRenderer = bundle.renderer
            playbackWakeMode = C.WAKE_MODE_NETWORK
            wakePositionTicker()
            bundle.player
        }

    /**
     * Unified playback starter: guarantees OS AudioFocus continuity across track switches &
     * crossfades, calls `prepare()` if the deck is `STATE_IDLE`, and safely toggles out of
     * `TRANSIENT_AUDIO_FOCUS_LOSS` without triggering false pause/offload events.
     */
    private fun startOrResumePlayer(
        p: ExoPlayer,
        prepareIfIdle: Boolean = true,
        forceFocusRequest: Boolean = false,
        stillAuthorized: (() -> Boolean)? = null,
    ): Boolean {
        if (stillAuthorized?.invoke() == false) return false
        if (!sharedAudioFocus.acquireFocus(forceRequest = forceFocusRequest)) {
            p.pause()
            Log.w(TAG, "AudioFocus request denied or delayed; leaving player paused")
            return false
        }
        if (prepareIfIdle && p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) {
            p.prepare()
        }
        if (p.playWhenReady &&
            p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        ) {
            internalFocusToggleDepth++
            try {
                p.pause()
            } finally {
                internalFocusToggleDepth--
            }
        }
        if (stillAuthorized?.invoke() == false) {
            if (playerInstance === p && !p.playWhenReady && !audioFadeController.isOverlapCrossfadeActive) {
                sharedAudioFocus.abandonFocus()
            }
            return false
        }
        p.play()
        return true
    }

    private fun startPendingPlayback(request: Long, p: ExoPlayer, forceFocusRequest: Boolean = false): Boolean =
        primaryPlayback.startPending(request) { start ->
            !suppressPendingAutoplay && playerInstance === p &&
                startOrResumePlayer(p, prepareIfIdle = false, forceFocusRequest = forceFocusRequest, stillAuthorized = start::isAuthorized)
        }

    private fun updatePlaybackWakeMode(mode: Int) {
        val active = playerInstance ?: return
        if (playbackWakeMode == mode) return
        active.setWakeMode(mode)
        playbackWakeMode = mode
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _crossfadeForegroundHold = MutableStateFlow(false)
    internal val crossfadeForegroundHold = _crossfadeForegroundHold.asStateFlow()
    private val playbackAuthorities = PlaybackAuthorities()
    private val scopedCache = ScopedPlaybackCache(playbackAuthorities)
    private val prewarmedOnlineUrls get() = scopedCache.prewarmedOnlineUrls
    private val audioFadeController = PlaybackAudioFadeController(
        scope,
        onOverlapStateChanged = ::syncCrossfadeForegroundHold,
        authorities = playbackAuthorities,
    )
    private val sharedAudioFocus: SharedAudioFocusManager = SharedAudioFocusManager(
        createRequest = { platformFocusRequest(context, it) },
        initialAllowConcurrent = false,
        onDuckScaleChanged = { scale ->
            audioFadeController.setExternalVolumeScale(scale, playerInstance)
        },
        onFocusLost = { transient ->
            val p = playerInstance ?: return@SharedAudioFocusManager false
            // If user just initiated a 450ms pause fade-out when another app claims focus, cut our
            // fade-out tail immediately so we never bleed over the interrupting app (without arming
            // auto-resume since the user explicitly paused).
            if (audioFadeController.isFadingOutToPause) {
                audioFadeController.cancelAll(p, restoreVolume = true)
                internalFocusPauseDepth++
                try {
                    p.pause()
                } finally {
                    internalFocusPauseDepth--
                }
                _isPlaying.value = false
                publishMiniPlayPause(p)
                return@SharedAudioFocusManager false
            }
            if (shouldIgnoreAudioFocusLoss(
                    audioFadeController.isFadingOutToPause,
                    suppressPendingAutoplay,
                    pausedByAudioFocusLoss,
                )
            ) return@SharedAudioFocusManager false
            val activeIntent = p.playWhenReady || _onlineTransitionPending.value ||
                emptyTimelineResumeJob?.isActive == true ||
                audioFadeController.isOverlapCrossfadeActive ||
                interruptionHandler?.isWatching == true
            if (!activeIntent) return@SharedAudioFocusManager false
            audioFadeController.cancelAll(p, restoreVolume = true)
            qqVipAdvance?.cancel(wholeSelection = true)
            pausedByAudioFocusLoss = true
            recordPauseDiagnostic(if (transient) "focus_loss_transient" else "focus_loss_permanent", p)
            // Arm interruption auto-resume BEFORE pausing ExoPlayer and BEFORE setting
            // suppressPendingAutoplay, so:
            // 1) shouldIgnoreFocusLoss() is false when onExternalFocusLoss() runs (fixing permanent
            //    AUDIOFOCUS_LOSS silently killing auto-resume), and
            // 2) PlaybackService sees interruptionResumePending == true BEFORE MediaSession observes
            //    playWhenReady=false (preventing immediate background FGS demotion).
            interruptionHandler?.onExternalFocusLoss(transient)
            suppressPendingAutoplay = true
            internalFocusPauseDepth++
            try {
                p.pause()
            } finally {
                internalFocusPauseDepth--
            }
            _isPlaying.value = false
            recordPausedTimestamp()
            flushPendingStats(_currentSong.value?.stableKey, p)
            publishMiniPlayPause(p)
            interruptionHandler?.isWatching == true
        },
        onTransientFocusRegained = { interruptionHandler?.onFocusGranted() },
        onFocusDelayed = ::handleDelayedFocus,
        context = context,
    )
    private fun handleDelayedFocus() {
        sharedAudioFocus.handleDelayedFocus(playerInstance ?: return, audioFadeController, interruptionHandler)
    }

    private val primaryPlayback = PrimaryPlaybackController(
        playbackAuthorities, sharedAudioFocus,
        player = { playerInstance },
        installed = { playerInstance?.currentMediaItem?.primaryMedia() },
        onDetached = { _isPlaying.value = false },
        overlapActive = { audioFadeController.isOverlapCrossfadeActive || crossfadeAdvancingTrack },
    )

    // MediaItems live in this process. The numeric part of the listening UID follows moves
    // and is never reused, including when the same song appears twice in a queue.
    private fun queueItemUidAt(index: Int): Long? =
        queueItemUids.getOrNull(index)?.substringAfterLast(':')?.toLong()

    private fun matchesCurrentMedia(): Boolean =
        primaryPlayback.matches(_currentSong.value, queueItemUidAt(currentQueueIndex()))

    private fun Song.toMediaItem(queueIndex: Int, neighborCacheKey: String? = null): MediaItem =
        buildPlaybackItem(primaryPlayback.identity(this, requireNotNull(queueItemUidAt(queueIndex))), neighborCacheKey)

    private fun List<Song>.toQueueMediaItems() = mapIndexed { index, song -> song.toMediaItem(index) }

    @Volatile private var cachedAudioDecoderPreference: AudioDecoderPreference? = null
    internal val audioDecoderPreference = settingsRepository.audioDecoderPreference
        .onEach { cachedAudioDecoderPreference = it }
        .stateIn(scope, SharingStarted.Eagerly, null)
    private val _activeAudioDecoder = MutableStateFlow<ActiveAudioDecoder?>(null)
    internal val activeAudioDecoder = _activeAudioDecoder.asStateFlow()

    // Lock-free volatile read on Media3's playback thread; cold-start resolves DataStore once if needed.
    private fun decoderPreferenceForPlayback(): AudioDecoderPreference {
        val currentKey = _currentSong.value?.stableKey
        if (currentKey != null && softwareFallbackSongKey == currentKey) {
            return AudioDecoderPreference.SOFTWARE
        }
        return cachedAudioDecoderPreference
            ?: audioDecoderPreference.value?.also { cachedAudioDecoderPreference = it }
            ?: runBlocking { settingsRepository.audioDecoderPreference.first() }.also { cachedAudioDecoderPreference = it }
    }

    private fun applyAudioDecoderPolicy(forceReapply: Boolean, itemBoundary: Boolean = false) {
        val activePlayer = playerInstance ?: return
        val pref = decoderPreferenceForPlayback()
        val currentKey = _currentSong.value?.stableKey
        val wantOffload = shouldUseAudioOffload(
            pref,
            Build.VERSION.SDK_INT,
            spectrumProcessor.hasActiveObserver,
            overlapActive = audioFadeController.isOverlapCrossfadeActive || crossfadeAdvancingTrack,
            offloadBlockedForItem = (currentKey != null && offloadFallbackSongKey == currentKey) ||
                (audioFadeController.transitionMode == AudioTransitionMode.SMART &&
                    (_currentSong.value?.isLocal == true || _currentSong.value?.source == MusicSource.NETEASE)),
        )
        val wantOffloadMode = if (wantOffload) {
            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
        } else {
            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
        }
        val currentOffloadMode = activePlayer.trackSelectionParameters.audioOffloadPreferences.audioOffloadMode
        val offloadChanged = currentOffloadMode != wantOffloadMode
        // A passive change is allowed to require PCM immediately, but not to move a live
        // stream back onto another AudioTrack. Recheck on pause / next item of this deck.
        val defer = !itemBoundary && deferAudioOffloadEnable(
            enabling = offloadChanged && wantOffload, explicitChoice = forceReapply,
            playWhenReady = activePlayer.playWhenReady, state = activePlayer.playbackState,
        )
        activeAudioRenderer?.offloadDeferred = defer
        if (defer) return
        if (offloadChanged) {
            activePlayer.trackSelectionParameters = activePlayer.trackSelectionParameters
                .buildUpon()
                .setAudioOffloadPreferences(buildAudioOffloadPreferences(wantOffload))
                .build()
        }
        if (forceReapply) {
            activeAudioRenderer?.let { renderer ->
                activePlayer.createMessage(renderer)
                    .setType(PreferredAudioRenderer.MSG_REAPPLY_DECODER)
                    .send()
            }
        }
        if (forceReapply && (!offloadChanged || !activePlayer.isPlaying) &&
            activePlayer.currentMediaItem != null &&
            activePlayer.playbackState in setOf(Player.STATE_READY, Player.STATE_BUFFERING)
        ) {
            val pos = activePlayer.currentPosition.coerceAtLeast(0L)
            decoderReconfigMutationDepth++
            try {
                activePlayer.seekTo(pos)
            } finally {
                decoderReconfigMutationDepth--
            }
        }
    }

    private val checkpointWriter = OrderedPlaybackCheckpointWriter(scope)
    private val positionTickerWakeups = Channel<Unit>(Channel.CONFLATED)
    private val wordTimedLyricsClockObservers = java.util.concurrent.atomic.AtomicInteger(0)
    private val neighborAudioTransfer = Mutex()
    private var neighborAudioBufferCheck: (() -> Unit)? = null
    @Volatile private var positionTickerIntervalMs = PlaybackClockCadence.PLAYING_INTERVAL_MS
    @Volatile private var positionTickerChecks = 0L
    @Volatile private var positionTickerIdleSamplesSkipped = 0L
    private var startupRestoreJob: Job? = null
    private var startupPreviewKey: String? = null
    private val startupActions = StartupPlaybackActions()
    private var interruptionSettings = PlaybackInterruptionSettings()
    private var interruptionHandler: PlaybackInterruptionHandler? = null
    private val _interruptionResumePending = MutableStateFlow(false)
    internal val interruptionResumePending = _interruptionResumePending.asStateFlow()
    private val queueSongs = mutableListOf<Song>()
    /** Distinct playback items, including repeated copies of the same source/song. */
    private val queueItemUids = mutableListOf<String>()
    private val queueUrlResolvedAtMs = HashMap<String, Long>()
    private val conflictingQishuiItemUids = mutableSetOf<String>()
    private val listeningProcessId = UUID.randomUUID().toString()
    private var queueItemUidSequence = 0L
    private val listeningClock = ListeningClock {
        ListeningTime(SystemClock.elapsedRealtime(), System.currentTimeMillis(), ZoneId.systemDefault().id)
    }
    @Volatile
    private var listeningDeviceScope: String? = null
    private var listeningInputSequence = 0L
    private var listeningGeneration = 0L
    private var lastListeningState: ListeningPlaybackState? = null
    private var lastListeningTime: ListeningTime? = null
    private var lastPluginPlayedItem: String? = null
    private var lastQishuiPlayedItem: String? = null
    // Application-scoped, like this singleton. Explicit system changes must be
    // recorded while paused even when ordinary health samples are unchanged.
    private val listeningClockChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { submitListening() }
    }
    private var listeningSemanticPending = false
    private var listeningEnded = false
    private val listeningManagementMutex = Mutex()
    private val listeningAccountScopes = MusicSource.entries.filter { it != MusicSource.LOCAL }
        .associateWith<MusicSource, ListeningAccountScope> { ListeningAccountScope.Unresolved(it.name) }.toMutableMap()
    private val listeningRecorder = PlaybackListeningRecorder(
        listeningProcessId, listeningClock, ListeningIdFactory { UUID.randomUUID().toString() },
        object : PlaybackListeningStore {
            override suspend fun initialize(): ListeningRecorderBootstrap {
                val state = listeningRecords.initializeAndImportLegacy()
                listeningDeviceScope = listeningRecords.deviceScopeId()
                return ListeningRecorderBootstrap(
                    listeningRecords.loadRecoverySnapshots(), state.recordingEnabled, state.mutationEpoch,
                )
            }
            override suspend fun commit(write: ListeningWrite, mutationEpoch: Long) = commit(write, mutationEpoch, null)
            override suspend fun commit(write: ListeningWrite, mutationEpoch: Long, metadata: ListeningTrackMetadata?) {
                check(listeningRecords.commit(write, metadata, mutationEpoch) != ListeningSnapshotDecision.INTEGRITY_CONFLICT) {
                    "Listening snapshot integrity conflict"
                }
            }
        }, scope,
    )
    val listeningRecordFailure: StateFlow<String?> = listeningRecorder.failure

    private var lastProgressSaveMonotonicMs = 0L
    private var onlineRefreshAttemptKey: String? = null
    private var emptyTimelineResumeJob: Job? = null
    private var emptyTimelineRecoveryProgress: PlaybackRecoveryProgress? = null
    private var releasedPlayerDuration: PlaybackRecoveryDuration? = null
    /** Non-null when Media3 holds only the current item while [queueSongs] holds the full online queue. */
    private var lazyOnlineQueueIndex: Int? = null
        set(value) {
            val enteringLazyQueue = field == null && value != null
            field = value
            // The single native item can still be local while the next song needs a URL.
            if (enteringLazyQueue) updatePlaybackWakeMode(C.WAKE_MODE_NETWORK)
        }
    private val onlineShuffleNavigator = ShuffleQueueNavigator()
    private val lazyOnlineQueueRequest get() = primaryPlayback.request
    private var qqVipAdvance: QqVipQueueAdvance? = null
    private var qqPlaybackAccount: PlatformSession? = null
    private var primaryQishuiLoggedIn = false
    private val effectiveQishuiLoginActive get() = effectiveQishuiLoginActive(
        primaryQishuiLoggedIn, dedicatedQishuiAccounts.isDedicatedPlaybackActive.value)
    private var qqPlaybackAccountObserved = false
    private val qqPlaybackReads = playbackAuthorities.qqReads
    private val qqPlaybackAccountRevision get() = qqPlaybackReads.revision
    // NETEASE can share a matching in-flight URL read; QQ and KUGOU reads are independent.
    // Spotify is deliberately excluded because its resolver starts external playback.
    private var pendingQueueResolution: Job? = null
    private var pendingQueueResolutionKey: String? = null
    private var pendingQueueResolutionSharesFlight = false
    private val pendingQueuePrefetch = mutableMapOf<Job, Pair<String, MusicSource>>()
    private var firstOnlineQueuePrefetchUid: String? = null
    private var firstStreamReconnect: Job? = null
    private var suppressPlayNextCheckpoint = false
    private var historyPlaybackIntentEpoch = 0L
    private var sleepTimerJob: Job? = null
    private var sleepTimerGeneration = 0L
    private var suppressPendingAutoplay = false
    private var playModeRestoreJob: Job? = null
    private var explicitPlayModeVersion = 0L
    private var historyDayOriginalPlayMode: PlayMode? = null
    private val qualitySwitchMutex = Mutex()
    private var changingQualityFor: MusicSource? = null
    private val qualityPreferenceCommit = QualityPreferenceCommit()
    // Media3 can synchronously report ENDED/position=0 while replacing the current
    // resource. Those callbacks are not a track boundary. Never hold this across
    // URL resolution or DataStore suspension, where a real track end still counts.
    private var qualityMediaItemMutationDepth = 0
    private var decoderReconfigMutationDepth = 0
    private var crossfadeAdvancingTrack = false
    internal var playbackServiceAttached = false

    private fun syncCrossfadeForegroundHold() {
        primaryPlayback.releaseFailedFocusIfIdle()
        val hold = crossfadeAdvancingTrack || audioFadeController.isActiveOverlapForForeground
        if (_crossfadeForegroundHold.value != hold) {
            _crossfadeForegroundHold.value = hold
        }
    }

    private fun hasFreshPrefetchedStreamUrl(song: Song, itemUid: String?): Boolean {
        if (song.isLocal || song.remoteStreamUrl.isNullOrBlank()) return false
        if (song.source == MusicSource.QQ || song.source == MusicSource.PLUGIN) return false
        if (song.source == MusicSource.QISHUI &&
            song.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
        ) {
            return false
        }
        return isPrefetchedOnlineUrlFresh(
            itemUid?.let(queueUrlResolvedAtMs::get),
            SystemClock.elapsedRealtime(),
            maxAgeMs = sourceOnlineUrlMaxAgeMs(song.source),
        )
    }

    private fun markQueueUrlResolved(itemUid: String?, song: Song) {
        if (itemUid == null) return
        if (!song.isLocal && !song.remoteStreamUrl.isNullOrBlank()) {
            queueUrlResolvedAtMs[itemUid] = SystemClock.elapsedRealtime()
        } else {
            queueUrlResolvedAtMs.remove(itemUid)
        }
    }
    private val _onlineTransitionPending = MutableStateFlow(false)
    internal val onlineTransitionPending = _onlineTransitionPending.asStateFlow()
    private var miniReplacementRequest: Long? = null

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    private val _sessionMetadataReady = MutableStateFlow(false)
    /** Local queue and confirmed favourite snapshot restored; does not wait for streaming URLs. */
    val sessionMetadataReady: StateFlow<Boolean> = _sessionMetadataReady.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    private val _miniPlayPauseShowsPause = MutableStateFlow(false)
    internal val miniPlayPauseShowsPause: StateFlow<Boolean> = _miniPlayPauseShowsPause.asStateFlow()

    private fun publishMiniPlayPause(active: Player? = playerInstance) {
        if (audioFadeController.isFadingOutToPause) {
            _miniPlayPauseShowsPause.value = false
            return
        }
        val pending = !suppressPendingAutoplay && (
            miniReplacementRequest == lazyOnlineQueueRequest ||
                emptyTimelineResumeJob?.isActive == true ||
                _onlineTransitionPending.value
        )
        _miniPlayPauseShowsPause.value = shouldMiniPlayPauseShowPause(
            pendingAutoStart = pending,
            playWhenReady = active?.playWhenReady == true,
            playbackState = active?.playbackState ?: Player.STATE_IDLE,
            hasMediaItem = active?.currentMediaItem != null,
            playbackSuppressed = active != null &&
                active.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            hasPlayerError = active?.playerError != null,
        )
    }

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    /** 当前队列来源（如「我喜欢的音乐」「全部歌曲」），用于播放页顶部展示 */
    private val _queueSource = MutableStateFlow("")
    val queueSource: StateFlow<String> = _queueSource.asStateFlow()
    private val _queuePlaylistKey = MutableStateFlow<String?>(null)
    val queuePlaylistKey: StateFlow<String?> = _queuePlaylistKey.asStateFlow()
    private val _historyReplayDay = MutableStateFlow<LocalDate?>(null)
    internal val historyReplayDay: StateFlow<LocalDate?> = _historyReplayDay.asStateFlow()
    private var queuePlaylistArtworkUrl: String? = null
    private var queueRecentAccountOwner: String? = null
    private val mutableRecentAccountRevision = MutableStateFlow(0L)
    internal val recentAccountRevision = mutableRecentAccountRevision.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_ALL)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _playMode = MutableStateFlow(PlayMode.LIST_LOOP)
    val playMode: StateFlow<PlayMode> = _playMode.asStateFlow()

    private val prefetchNavigationRevision = MutableStateFlow(0L)
    internal val currentQueuePosition: StateFlow<Int> = combine(
        _queue, _currentSong, _onlineTransitionPending, prefetchNavigationRevision,
    ) { _, _, _, _ -> currentQueueIndex() }.stateIn(scope, SharingStarted.WhileSubscribed(5_000L), -1)
    private val neighborAudioRevision = MutableStateFlow(0L)
    private val neighborAudioResolutions = LinkedHashMap<String, NeighborAudioResolution>()
    internal val playbackPrefetchNeighbors: StateFlow<PlaybackPrefetchNeighbors> =
        combine(_queue, _currentSong, _playMode, _onlineTransitionPending, prefetchNavigationRevision,
            mutableRecentAccountRevision, neighborAudioRevision) {
            readPlaybackPrefetchNeighbors()
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000L), PlaybackPrefetchNeighbors())

    private val _sleepTimerState = MutableStateFlow(SleepTimerState())
    val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    private val _playbackQualityPreferences = MutableStateFlow(
        mapOf(
            MusicSource.NETEASE to defaultPlaybackQuality(MusicSource.NETEASE),
            MusicSource.QQ to defaultPlaybackQuality(MusicSource.QQ),
            MusicSource.KUGOU to defaultPlaybackQuality(MusicSource.KUGOU),
            MusicSource.QISHUI to defaultPlaybackQuality(MusicSource.QISHUI),
            MusicSource.BODIAN to defaultPlaybackQuality(MusicSource.BODIAN),
        )
    )
    val playbackQualityPreferences: StateFlow<Map<MusicSource, PlaybackQuality>> =
        _playbackQualityPreferences.asStateFlow()

    private val _qualitySwitching = MutableStateFlow(false)
    val qualitySwitching: StateFlow<Boolean> = _qualitySwitching.asStateFlow()

    /** Only unresolved failures reach the UI; automatic recovery keeps its own failure evidence. */
    private val playbackFailureNotices = PlaybackFailureNotices()
    val playbackError: StateFlow<String?> = playbackFailureNotices.notice

    private val fusionPreparation = FusionPreparation(context, httpClients)
    private val playbackInvalidation = PlaybackInvalidation(
        scopedCache, primaryPlayback, audioFadeController,
        fusionOwners = { fusionPair?.owners },
        ownsFusion = { fusionPair?.let(::ownsFusion) == true },
        cancelFusion = { cancelFusion(realign = true) },
        forgetFusion = { fusionPreparation.forget() },
        cancelPrefetch = { affected ->
            if (prewarmSource in affected) cancelPrewarmOnlineUrl()
            neighborAudioResolutions.values.removeAll { it.owner.source in affected }
            cancelQueuePrefetch(affected = affected)
        },
    )

    init {
        observeListeningAccounts()
        scope.launch {
            settingsRepository.fusionCacheLimitMb.distinctUntilChanged().collect {
                fusionPreparation.setLimit(it)
            }
        }
        scope.launch {
            settingsRepository.autoSkipVipSongs.distinctUntilChanged().collect { enabled ->
                if (!enabled) qqVipAdvance?.cancel()
            }
        }
        scope.launch {
            dedicatedAccounts.policy.collectPlaybackChanges { affected ->
                mutableRecentAccountRevision.value++
                invalidateSourcePlaybackStreams(affected)
            }
        }
        scope.launch {
            dedicatedQqAccounts.policy.collectQqPlaybackChanges {
                mutableRecentAccountRevision.value++
                refreshQqPlaybackAccount()
            }
        }
        scope.launch {
            dedicatedQishuiAccounts.policy.collectQishuiPlaybackChanges { affected ->
                mutableRecentAccountRevision.value++
                invalidateSourcePlaybackStreams(affected)
            }
        }
        scope.launch {
            settingsRepository.playbackInterruptionSettings.collectLatest {
                interruptionSettings = it
                interruptionHandler?.updateSettings(it)
                sharedAudioFocus.updateAllowConcurrentPlayback(
                    allow = it.allowConcurrentPlayback,
                    isActivelyPlaying = playerInstance?.playWhenReady == true,
                )
            }
        }
        scope.launch {
            settingsRepository.playbackQualityPreferences.distinctUntilChanged().collectLatest {
                // A notification may describe the provisional write of a superseded switch.
                qualityPreferenceCommit.awaitSettled()
                val latest = settingsRepository.playbackQualityPreferences.first()
                val changed = latest.keys.filterTo(mutableSetOf()) { latest[it] != _playbackQualityPreferences.value[it] }
                if (changed.isNotEmpty()) invalidateMediaTools(changed)
                _playbackQualityPreferences.value = latest
            }
        }
        scope.launch {
            settingsRepository.audioTransitionMode.collect { mode ->
                if (mode != audioFadeController.transitionMode) {
                    cancelFusion(realign = true)
                    fusionPreparation.forget()
                }
                audioFadeController.setTransitionMode(mode, playerInstance)
                applyAudioDecoderPolicy(forceReapply = false)
            }
        }
        scope.launch {
            settingsRepository.crossfadeDurationSeconds.collect { seconds ->
                audioFadeController.setCrossfadeDurationSeconds(seconds)
            }
        }
        scope.launch {
            settingsRepository.audioDecoderPreference.drop(1).collect { pref ->
                cachedAudioDecoderPreference = pref
                applyAudioDecoderPolicy(forceReapply = true)
            }
        }
        scope.launch {
            spectrumProcessor.observerActive.drop(1).collect {
                applyAudioDecoderPolicy(forceReapply = false)
            }
        }
        val modeRestoreVersion = explicitPlayModeVersion
        playModeRestoreJob = scope.launch {
            val restoredMode = decodePlayMode(settingsRepository.playModeName.first())
            if (explicitPlayModeVersion != modeRestoreVersion) return@launch
            if (historyDayOriginalPlayMode != null) {
                historyDayOriginalPlayMode = restoredMode
                return@launch
            }
            // Restore the observable state without eagerly constructing ExoPlayer. The real player
            // inherits this mode in buildPlayer(), and session restore re-applies it after the
            // local/online queue type is known.
            if (restoredMode != _playMode.value) qqVipAdvance?.cancel()
            _playMode.value = restoredMode
            _shuffleEnabled.value = restoredMode == PlayMode.SHUFFLE
            _repeatMode.value = if (restoredMode == PlayMode.REPEAT_ONE) {
                Player.REPEAT_MODE_ONE
            } else {
                Player.REPEAT_MODE_ALL
            }
        }
        ContextCompat.registerReceiver(context, listeningClockChanges, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        startPositionTicker()
    }

    private fun observeListeningAccounts() {
        scope.launch {
            musicPlugins.accountChanges.collect { pluginId ->
                mutableRecentAccountRevision.value++
                invalidateSourcePlaybackStreams(setOf(MusicSource.PLUGIN), pluginId)
                if (_currentSong.value?.pluginId == pluginId) {
                    historyPlaybackIntentEpoch++
                    submitListening(captureListeningState(), listeningClock.now(), ListeningBoundary(
                        UUID.randomUUID().toString(), ListeningBoundaryKind.ACCOUNT_SCOPE_CHANGED, lastListeningState,
                    ))
                }
            }
        }
        scope.launch {
            var previousNeteaseKey: String? = null
            var observedNetease = false
            neteaseAccounts.session.flowOn(Dispatchers.IO).collect { session ->
                val source = MusicSource.NETEASE
                val neteaseKey = accountFingerprint(session?.profile?.userId.toString(), session?.profile?.vipType.toString(),
                    session?.profile?.svipActive.toString(), session?.cookie.orEmpty())
                if (observedNetease && previousNeteaseKey != neteaseKey) {
                    if (dedicatedAccounts.isDedicatedPlaybackActive.value) invalidateMediaTools(setOf(source))
                    else invalidateSourcePlaybackStreams(setOf(source))
                }
                previousNeteaseKey = neteaseKey
                observedNetease = true
                val account = when {
                    // This API also emits null after an unreadable session; it cannot prove logout.
                    session == null -> ListeningAccountScope.Unresolved(source.name)
                    session.profile.userId > 0 -> ListeningAccountScope.Online(source.name, session.profile.userId.toString())
                    else -> ListeningAccountScope.Unresolved(source.name)
                }
                updateListeningAccount(source, account)
            }
        }
        MusicSource.entries.filter { it != MusicSource.LOCAL && it != MusicSource.NETEASE && it != MusicSource.PLUGIN }.forEach { source ->
            scope.launch {
                var previousQishui: PlatformSession? = null
                var observedQishui = false
                var previousPlatformKey: String? = null
                var observedPlatform = false
                platformAccounts.session(source).flowOn(Dispatchers.IO).collect { session ->
                    if (source == MusicSource.QISHUI) {
                        val changed = observedQishui && !sameQishuiPlaybackAccount(previousQishui, session)
                        primaryQishuiLoggedIn = session?.loggedIn == true
                        previousQishui = session
                        observedQishui = true
                        if (changed) playbackInvalidation.primaryQishuiChanged(
                            dedicatedQishuiAccounts.isDedicatedPlaybackActive.value,
                        ) { invalidateSourcePlaybackStreams(it) }
                    }
                    if (source == MusicSource.QQ) {
                        val changed = qqPlaybackAccountObserved && !sameQqPlaybackAccount(qqPlaybackAccount, session)
                        qqPlaybackAccount = session
                        qqPlaybackAccountObserved = true
                        if (changed) playbackInvalidation.primaryQqChanged(
                            dedicatedQqAccounts.isDedicatedPlaybackActive.value, ::refreshQqPlaybackAccount,
                        )
                    }
                    if (source == MusicSource.KUGOU || source == MusicSource.BODIAN) {
                        val platformKey = "${session?.loggedIn}:${session?.userId}:${session?.credentialGeneration}:${session?.vipType}:${session?.kugouEdition}:${session?.checkedInToday}"
                        if (observedPlatform && previousPlatformKey != platformKey) {
                            invalidateSourcePlaybackStreams(setOf(source))
                        }
                        previousPlatformKey = platformKey
                        observedPlatform = true
                    }
                    val account = when {
                        session == null -> ListeningAccountScope.Unresolved(source.name)
                        !session.loggedIn -> ListeningAccountScope.Guest(source.name)
                        session.userId.isNotBlank() -> ListeningAccountScope.Online(source.name, session.userId)
                        else -> ListeningAccountScope.Unresolved(source.name)
                    }
                    updateListeningAccount(source, account)
                }
            }
        }
    }

    private fun invalidateMediaTools(affected: Set<MusicSource>) = playbackInvalidation.invalidateMediaTools(affected)

    private fun refreshQqPlaybackAccount() = invalidateSourcePlaybackStreams(setOf(MusicSource.QQ))

    /** Retire credentials before deciding whether the selected occurrence needs a new stream. */
    private fun invalidateSourcePlaybackStreams(affected: Set<MusicSource>, pluginId: String? = null) {
        val index = currentQueueIndex()
        val selected = queueSongs.getOrNull(index)?.takeIf {
            it.source in affected && (pluginId == null || it.pluginId == pluginId)
        }
        val active = playerInstance
        val installed = active?.takeIf { primaryPlayback.matches(selected, queueItemUidAt(index)) }
        val before = captureListeningState()
        val time = listeningClock.now()
        val position = (installed?.currentPosition ?: _positionMs.value).coerceAtLeast(0L)
        val pausing = audioFadeController.isFadingOutToPause
        val start = if (suppressPendingAutoplay || pausing || audioFadeController.isCrossfadePaused) null
        else primaryPlayback.replacementStart(
            livePlayback = installed?.playWhenReady == true && installed.playbackState != Player.STATE_ENDED,
        )

        val retryingQq = playbackInvalidation.invalidateStreams(affected, pluginId) {
            invalidatePrivatePlaybackRows(queueSongs, affected, keepIndex = -1, pluginId = pluginId) { i ->
                queueItemUids.getOrNull(i)?.let { uid ->
                    queueUrlResolvedAtMs.remove(uid)
                    neighborAudioResolutions.remove(uid)
                }
            }
        }
        neighborAudioResolutions.values.removeAll { !playbackAuthorities.isCurrent(it.owner) }
        if (pausing && !audioFadeController.isFadingOutToPause) sharedAudioFocus.abandonFocus()
        _queue.value = queueSongs.toList()

        if (selected == null || retryingQq) {
            if (active != null && index >= 0 && !retryingQq) prefetchOnlineQueueAround(index)
            neighborAudioBufferCheck?.invoke()
            return
        }
        if (active == null && !_onlineTransitionPending.value && pendingQueueResolution?.isActive != true &&
            startupRestoreJob?.isActive != true
        ) {
            // A released session keeps its metadata. Only an explicit Play should recreate the deck.
            _currentSong.value = queueSongs[index]
            return
        }
        // Never hand the revoked primary to a manual fade, even if the replacement lookup fails.
        listeningSemanticPending = true
        advanceLazyOnlineQueueRequest(pendingStart = start)
        emptyTimelineResumeJob?.cancel()
        emptyTimelineResumeJob = null
        onlineRefreshAttemptKey = null
        onlineRefreshAttemptCount = 0
        remoteMusicRepository.invalidatePlaybackCache(selected)
        audioFadeController.cancelAll(active, restoreVolume = true)
        if (active != null && active.mediaItemCount > 0) detachCurrentMedia()
        if (start == null) sharedAudioFocus.abandonFocus()
        lazyOnlineQueueIndex = index
        _currentSong.value = queueSongs[index]
        _positionMs.value = position
        resourceListeningBoundary(before, time)
        playLazyOnlineQueueAt(index, position, start = start, allowVipAdvance = false)
        publishMiniPlayPause()
    }

    private suspend fun readSelectedPlayback(
        song: Song, request: Long, itemUid: String, read: suspend (Long) -> Unit,
    ) {
        if (song.source != MusicSource.QQ) return read(qqPlaybackAccountRevision)
        qqPlaybackReads.read(selected = {
            request == lazyOnlineQueueRequest && playerInstance?.currentMediaItem == null &&
                currentQueueItemIndex(queueItemUids, currentQueueIndex(), itemUid) != null
        }, resolve = read)
    }

    private fun updateListeningAccount(source: MusicSource, account: ListeningAccountScope) {
        if (listeningAccountScopes[source] == account) return
        val before = captureListeningState()
        val sampledAt = listeningClock.now()
        listeningAccountScopes[source] = account
        mutableRecentAccountRevision.value++
        if (fusionPair?.let { !ownsFusion(it) } == true) {
            cancelFusion(realign = true)
            fusionPreparation.forget()
        }
        if (_currentSong.value?.source == source) {
            submitListening(
                captureListeningState(), sampledAt,
                ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.ACCOUNT_SCOPE_CHANGED, before),
            )
        }
    }

    internal fun recentAccountOwner(song: Song): String? {
        val sourceKey = song.recentSourceKey() ?: return null
        val account = when (song.source) {
            MusicSource.LOCAL -> return null
            MusicSource.PLUGIN -> musicPlugins.accountScope(song.pluginId.orEmpty())
            else -> when (val scope = listeningAccountScopes[song.source]) {
                is ListeningAccountScope.Online -> "account:${scope.userId}"
                is ListeningAccountScope.Guest -> "guest"
                else -> return null
            }
        }
        return "$sourceKey|$account"
    }

    private fun verifiedQueueRecentOwner(songs: List<Song>, ids: List<Long>): String? {
        val source = recentQueueSourceKey(ids, songs) ?: return null
        return queueRecentAccountOwner?.takeIf { it.startsWith("$source|") }
    }

    private fun listeningTrackIdentity(song: Song): TrackIdentity? = if (song.isLocal) {
        listeningDeviceScope?.let { device -> TrackIdentity.Local(device, song.id) }
    } else {
        TrackIdentity.Online(song.sourceIdentity, song.remoteId?.takeIf(String::isNotBlank) ?: song.id.toString(),
            song.remoteId.isNullOrBlank())
    }

    internal fun matchesHistoryReplayTrack(recorded: TrackIdentity, song: Song?): Boolean =
        historyReplayTrackMatches(recorded, song?.let(::listeningTrackIdentity))

    private fun captureListeningState(): ListeningPlaybackState {
        val song = _currentSong.value
        val active = playerInstance?.takeIf { player ->
            val item = player.currentMediaItem
            song != null && item != null && matchesCurrentMedia() &&
                (song.source != MusicSource.QQ || item.mediaMetadata.extras?.getString(SYSTEM_FAVORITE_ROW_KEY) == song.platformRowKey())
        }
        val uid = queueItemUids.getOrNull(currentQueueIndex())
        val scope = listeningDeviceScope
        val identity = song?.let(::listeningTrackIdentity)
        val account = song?.let {
            if (it.isLocal) scope?.let { device -> ListeningAccountScope.Local(device) }
            else if (it.source == MusicSource.PLUGIN) {
                val owner = musicPlugins.accountScope(it.pluginId.orEmpty())
                if (owner == "guest") ListeningAccountScope.Guest(it.sourceIdentity)
                else ListeningAccountScope.Online(it.sourceIdentity, owner)
            }
            else listeningAccountScopes[it.source] ?: ListeningAccountScope.Unresolved(it.source.name)
        }
        val context = if (identity != null && account != null && uid != null) {
            ListeningContext(identity, account, uid, listeningGeneration)
        } else null
        return ListeningPlaybackState(
            context = context,
            isActuallyPlaying = active?.isPlaying == true,
            positionMs = active?.takeIf { it.mediaItemCount > 0 }?.currentPosition?.coerceAtLeast(0L) ?: _positionMs.value.coerceAtLeast(0L),
            completeDurationMs = song?.durationMs?.takeIf { it > 0L },
            mediaDurationMs = active?.duration?.takeIf { it > 0L },
            isTrial = song?.isTrial == true,
        )
    }

    private fun listeningMetadata(): ListeningTrackMetadata? = _currentSong.value?.let { song ->
        ListeningTrackMetadata(song.title, song.artist, song.album, song.albumArtUri.toString())
    }

    private fun listeningInput(
        state: ListeningPlaybackState,
        sampledAt: ListeningTime = listeningClock.now(),
        boundary: ListeningBoundary? = null,
    ): ListeningInput {
        lastListeningState = state
        lastListeningTime = sampledAt
        return ListeningInput(listeningProcessId, ++listeningInputSequence, state, boundary, sampledAt)
    }

    private fun submitListening(
        state: ListeningPlaybackState = captureListeningState(),
        sampledAt: ListeningTime = listeningClock.now(),
        boundary: ListeningBoundary? = null,
        fromPositionTicker: Boolean = false,
    ) {
        listeningRecorder.submit(listeningInput(state, sampledAt, boundary), listeningMetadata())
        if (!fromPositionTicker) wakePositionTicker()
    }

    private fun wakePositionTicker() {
        // Player and intent events already record their actual event-time evidence.
        // Wake only a slow wait (background playback or idle health), without creating a second 250ms sampler.
        if (positionTickerIntervalMs > PlaybackClockCadence.PLAYING_INTERVAL_MS) {
            positionTickerWakeups.trySend(Unit)
        }
    }

    /** End the old intent before queue/index mutation; new audio starts only on native evidence. */
    private fun listeningIntent(reason: ListeningEndReason, before: ListeningPlaybackState = captureListeningState()) {
        val time = listeningClock.now()
        listeningGeneration++
        listeningSemanticPending = true
        listeningEnded = false
        val after = before.copy(isActuallyPlaying = false, context = before.context?.copy(playbackGeneration = listeningGeneration))
        submitListening(after, time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.INTENT_CHANGED, before, reason))
    }

    private fun endListening(reason: ListeningEndReason) {
        val before = captureListeningState()
        listeningSemanticPending = true
        listeningEnded = true
        submitListening(
            before.copy(isActuallyPlaying = false), listeningClock.now(),
            ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.END, before, reason),
        )
    }

    private fun resourceListeningBoundary(before: ListeningPlaybackState, time: ListeningTime) {
        listeningSemanticPending = true
        submitListening(captureListeningState(), time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.RESOURCE_REPLACED, before))
    }

    suspend fun retryListeningRecords() = listeningManagementMutex.withLock {
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            listeningRecorder.retry(listeningInput(captureListeningState()), listeningMetadata())
        }
    }

    suspend fun setListeningRecordingEnabled(enabled: Boolean) = withListeningRecordManagement {
        listeningRecords.setRecordingEnabled(enabled)
    }

    /** Audio keeps its state; management gaps never become historical listening. */
    suspend fun <T> withListeningRecordManagement(block: suspend () -> T): T = listeningManagementMutex.withLock {
        kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
            historyPlaybackIntentEpoch++
            val before = captureListeningState()
            val time = listeningClock.now()
            val pause = listeningInput(
                before.copy(isActuallyPlaying = false), time,
                ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.RECORDING_DISABLED, before),
            )
            var originalFailure: Throwable? = null
            try {
                listeningRecorder.pauseForManagement(pause)
                block()
            } catch (failure: Throwable) {
                originalFailure = failure
                throw failure
            } finally {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        listeningRecorder.resumeAfterManagement(listeningInput(captureListeningState()), listeningMetadata())
                    }
                } catch (resumeFailure: Throwable) {
                    val original = originalFailure
                    if (original == null) throw resumeFailure
                    if (resumeFailure !== original) original.addSuppressed(resumeFailure)
                }
            }
        }
    }

    // The process prefix keeps persisted listening items distinct across sessions.
    private fun nextQueueItemUid(): String = "$listeningProcessId:${++queueItemUidSequence}"

    private fun resetListeningQueue(restoringPlaylist: String? = null) {
        cancelPrewarmOnlineUrl()
        prewarmedOnlineUrls.clear()
        historyPlaybackIntentEpoch++
        firstOnlineQueuePrefetchUid = null
        queueItemUids.clear()
        queueUrlResolvedAtMs.clear()
        neighborAudioResolutions.clear()
        conflictingQishuiItemUids.clear()
        queueSongs.forEach { song ->
            val uid = nextQueueItemUid()
            queueItemUids += uid
            if (song.conflictsWithQishuiPlaylist(restoringPlaylist)) conflictingQishuiItemUids += uid
        }
    }

    private fun effectiveSavedPositionMs(active: Player?): Long {
        val existing = _positionMs.value.coerceAtLeast(0L)
        if (active == null || active !== playerInstance || active.mediaItemCount <= 0 || !matchesCurrentMedia()) return existing
        val livePos = active.currentPosition.coerceAtLeast(0L)
        pendingManualSeekHold?.let { (targetMs, deadlineMs) ->
            val now = SystemClock.elapsedRealtime()
            if (now <= deadlineMs && kotlin.math.abs(livePos - targetMs) > 2_500L) {
                return targetMs
            }
            pendingManualSeekHold = null
        }
        val hasPendingSeek = pendingResumeSeekTarget?.first == _currentSong.value?.stableKey
        val recoveryActive = _onlineTransitionPending.value || emptyTimelineRecoveryProgress != null ||
            emptyTimelineResumeJob?.isActive == true || pendingQueueResolution?.isActive == true
        return if (shouldSyncPlayerPositionToUi(
                livePositionMs = livePos,
                existingUiPositionMs = existing,
                playbackState = active.playbackState,
                hasPlayerError = active.playerError != null,
                recoveryInFlight = recoveryActive,
                hasPendingResumeSeek = hasPendingSeek,
            )
        ) {
            livePos
        } else {
            existing
        }
    }

    private fun syncUiPositionIfSafe(active: Player) {
        if (active.mediaItemCount <= 0) return
        _positionMs.value = effectiveSavedPositionMs(active)
    }

    private fun recordPausedTimestamp() {
        lastPausedAtElapsedMs = SystemClock.elapsedRealtime()
        resetStallWatchdog()
    }

    private fun resetStallWatchdog() {
        stallWatchStartMs = 0L
        stallWatchLastBufferedMs = -1L
    }

    private fun enforcePendingResumeSeekOnReady(p: ExoPlayer): Boolean {
        val targetEntry = pendingResumeSeekTarget ?: return false
        val mediaId = p.currentMediaItem?.mediaId ?: return false
        if (mediaId != targetEntry.first) {
            pendingResumeSeekTarget = null
            pendingResumeSeekIssued = false
            return false
        }
        val targetMs = targetEntry.second
        val duration = p.duration
        val livePos = p.currentPosition.coerceAtLeast(0L)
        if (targetMs <= 1_500L || livePos >= targetMs - 2_000L) {
            pendingResumeSeekTarget = null
            pendingResumeSeekIssued = false
            return false
        }
        if (!pendingResumeSeekIssued && p.isCurrentMediaItemSeekable && duration > 0L) {
            val clampedTarget = targetMs.coerceAtMost((duration - 250L).coerceAtLeast(0L))
            if (clampedTarget > livePos + 1_500L) {
                pendingResumeSeekIssued = true
                _positionMs.value = clampedTarget
                p.seekTo(clampedTarget)
                return true
            }
        }
        if (!p.isCurrentMediaItemSeekable) {
            pendingResumeSeekTarget = null
            pendingResumeSeekIssued = false
        }
        return false
    }

    fun releasePlayer() {
        cancelFusion()
        fusionPreparation.forget()
        endListening(ListeningEndReason.PLAYER_RELEASED)
        recordPausedTimestamp()
        sharedAudioFocus.abandonFocus()
        interruptionHandler?.release()
        interruptionHandler = null
        _onlineTransitionPending.value = false
        crossfadeAdvancingTrack = false
        syncCrossfadeForegroundHold()
        advanceLazyOnlineQueueRequest()
        emptyTimelineResumeJob?.cancel()
        emptyTimelineResumeJob = null
        pausedByAudioFocusLoss = false
        suppressPendingAutoplay = true
        recordPauseDiagnostic("release_player", playerInstance)
        sleepTimerGeneration++
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        playerInstance?.setPauseAtEndOfMediaItems(false)
        _sleepTimerState.value = _sleepTimerState.value.asInactive()
        playerInstance?.let { player ->
            audioFadeController.cancelAll(player, restoreVolume = false)
            if (player.mediaItemCount > 0 && matchesCurrentMedia()) {
                syncUiPositionIfSafe(player)
                val mediaKey = player.currentMediaItem?.mediaId.orEmpty()
                val mediaDurationMs = player.duration
                if (mediaKey.isNotBlank() && mediaDurationMs > 0L) {
                    releasedPlayerDuration = PlaybackRecoveryDuration(mediaKey, mediaDurationMs)
                } else if (releasedPlayerDuration?.songKey != mediaKey) {
                    releasedPlayerDuration = null
                }
                if (mediaDurationMs > 0L) _durationMs.value = mediaDurationMs
            }
            // The recorder has already ended this event; persist the actual session position.
            flushPendingStats(_currentSong.value?.stableKey, player)
            player.release()
        }
        cancelPrewarmOnlineUrl()
        playerInstance = null
        activeAudioRenderer = null
        _activeAudioDecoder.value = null
        _isPlaying.value = false
        prefetchNavigationRevision.value++
        publishMiniPlayPause()
    }

    /**
     * App 启动时恢复上次播放会话：
     * 还原队列、当前歌曲与播放进度，保持暂停状态，用户点播放即从原位置继续。
     */
    fun restoreSession() {
        if (startupRestoreJob?.isActive == true) return
        if (queueSongs.isNotEmpty()) {
            _sessionMetadataReady.value = true
            return // 本次进程已播放过，不覆盖
        }
        startupActions.begin()
        startupRestoreJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val startup = playbackSessionRepository.startupSession.first()
                if (queueSongs.isNotEmpty() || _currentSong.value != null) {
                    _sessionMetadataReady.value = true
                    return@launch
                }
                if (startup != null) {
                    startupPreviewKey = startup.song.stableKey
                    _currentSong.value = startup.song.restoredQueueMetadata(startup.playlistKey)
                    _queueSource.value = startup.source
                    _queuePlaylistKey.value = startup.playlistKey
                    queuePlaylistArtworkUrl = null
                    _positionMs.value = startup.positionMs
                    _durationMs.value = startup.song.durationMs.coerceAtLeast(0L)
                }
                val session = playbackSessionRepository.session.first()
                if (session == null) {
                    if (queueSongs.isEmpty() && _currentSong.value?.stableKey == startupPreviewKey) {
                        _currentSong.value = null
                    }
                    _sessionMetadataReady.value = true
                    return@launch
                }
                val restored = try {
                    resolveSavedPlaybackQueue(session.songs, session.songIds, session.index, session.playlistKey,
                        musicRepository::loadSongsForPlayback)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (restored == null) {
                    if (queueSongs.isEmpty() && _currentSong.value?.stableKey == startupPreviewKey) {
                        _currentSong.value = null
                    }
                    _sessionMetadataReady.value = true
                    return@launch
                }

                val index = restored.index
                val songs = restored.songs.map { it.restoredQueueMetadata(session.playlistKey) }
                // Publishing our own preview is not a user-selected queue. A replacement queue is.
                if (queueSongs.isNotEmpty() ||
                    (_currentSong.value != null && _currentSong.value?.stableKey != startupPreviewKey)) {
                    _sessionMetadataReady.value = true
                    return@launch
                }
                val position = session.positionMs
                val expectedKeys = songs.map(Song::stableKey)
                queueSongs.clear()
                queueSongs.addAll(songs)
                resetListeningQueue(restoringPlaylist = session.playlistKey)
                val itemUid = queueItemUids[index]
                _queueSource.value = session.source
                _queuePlaylistKey.value = session.playlistKey
                _historyReplayDay.value = restoredHistoryReplayDay(
                    session.source, session.playlistKey, session.orderedHistoryDay, session.replayEpochDay,
                )
                queuePlaylistArtworkUrl = null
                queueRecentAccountOwner = session.accountOwner
                _queue.value = songs
                _currentSong.value = songs[index]
                _positionMs.value = position
                _durationMs.value = songs[index].durationMs.coerceAtLeast(0L)
                // Visible metadata never waits for favourite restoration, play mode, or a URL.
                startupFavoriteRestorer.restore(songs[index])
                playModeRestoreJob?.join()
                if (queueItemUids.getOrNull(index) != itemUid || queueSongs.map(Song::stableKey) != expectedKeys ||
                    _currentSong.value?.stableKey != songs[index].stableKey) {
                    _sessionMetadataReady.value = true
                    return@launch
                }
                _sessionMetadataReady.value = true
                val nativeLocalQueue = songs.all(Song::isLocal) && conflictingQishuiItemUids.isEmpty()
                lazyOnlineQueueIndex = if (nativeLocalQueue) null else index
                configureHistoryDayOrder(session.orderedHistoryDay)
                // Re-apply after the queue type is known: online lazy queues intentionally use
                // Media3 repeat-off while their logical loop/shuffle is handled by this controller.
                applyPlayMode(_playMode.value, persist = false)
                Log.d(TAG, "restoreSession metadata: ${songs.size} songs, index=$index, pos=$position")
                checkpointWriter.enqueue { playbackSessionRepository.ensureStartupSong(session) }

                if (nativeLocalQueue) {
                    player.setMediaItems(songs.toQueueMediaItems(), index, position)
                    player.prepare() // 只准备不播放，保持暂停
                    updateCurrentSong()
                    _positionMs.value = position
                    dispatchStartupActions()
                    return@launch
                }

                // An early tap is an explicit intent against the full queue, never the preview.
                // Its existing recovery path resolves/prepares the requested item only once.
                if (dispatchStartupActions()) return@launch

                // 在线队列先只解析当前歌曲。播放条、播放页和队列元数据已经显示，
                // 无需等待整份歌单逐首换取短期播放地址。
                val selectedIndex = currentQueueItemIndex(queueItemUids, lazyOnlineQueueIndex, itemUid) ?: return@launch
                val request = advanceLazyOnlineQueueRequest()
                val restoring = queueSongs[selectedIndex]
                if (unavailableQueueRow(restoring, selectedIndex) != null) return@launch
                readSelectedPlayback(restoring, request, itemUid) { account ->
                    val selection = PendingQueueSelection(request, itemUid, account.takeIf { restoring.source == MusicSource.QQ })
                    val resolution = remoteMusicRepository.resolvePlayback(restoring).song ?: return@readSelectedPlayback
                    val liveIndex = selection.index(lazyOnlineQueueRequest, qqPlaybackAccountRevision, queueItemUids, lazyOnlineQueueIndex) ?: return@readSelectedPlayback
                    val row = queueSongs[liveIndex]
                    val playable = if (row.source == MusicSource.QQ) {
                        authorizedQqQueueSong(row, resolution, queueSongs, account, qqPlaybackAccountRevision)
                            ?: return@readSelectedPlayback
                    } else resolution
                    val streamCacheKey = resolveStreamCacheKey(playable)
                    if (selection.index(lazyOnlineQueueRequest, qqPlaybackAccountRevision, queueItemUids, lazyOnlineQueueIndex) != liveIndex) return@readSelectedPlayback
                    queueSongs[liveIndex] = playable
                    markQueueUrlResolved(itemUid, playable)
                    _queue.value = queueSongs.toList()
                    _currentSong.value = playable
                    val installPosition = if (row.source == MusicSource.QQ) _positionMs.value else position
                    preservedTransitionPositionMs = installPosition
                    pendingResumeSeekTarget = (playable.stableKey to installPosition).takeIf { installPosition > 1_500L }
                    pendingResumeSeekIssued = false
                    player.setMediaItems(listOf(playable.toMediaItem(liveIndex, streamCacheKey)), 0, installPosition)
                    player.repeatMode = if (_playMode.value == PlayMode.REPEAT_ONE) {
                        Player.REPEAT_MODE_ONE
                    } else {
                        Player.REPEAT_MODE_OFF
                    }
                    player.prepare()
                    _positionMs.value = installPosition
                    prefetchOnlineQueueAround(liveIndex)
                }
            } finally {
                startupPreviewKey = null
                startupActions.abandon()
            }
        }
        startupRestoreJob?.start()
    }

    private fun deferStartupAction(startsPlayback: Boolean = true, action: () -> Unit): Boolean {
        return startupActions.defer(startsPlayback, action)
    }

    private fun dispatchStartupActions(): Boolean = startupActions.finish()

    private fun replaceStartupRestoration() {
        startupActions.abandon()
        startupRestoreJob?.cancel()
        startupPreviewKey = null
        _sessionMetadataReady.value = true
    }

    private fun supportsCancelableQueueResolution(source: MusicSource): Boolean =
        source == MusicSource.NETEASE || source == MusicSource.QQ || source == MusicSource.KUGOU ||
            source == MusicSource.QISHUI || source == MusicSource.BODIAN || source == MusicSource.PLUGIN

    private fun ownQqVipAdvance(advance: QqVipQueueAdvance?) {
        if (qqVipAdvance === advance) return
        val previous = qqVipAdvance
        qqVipAdvance = advance
        previous?.cancel(wholeSelection = true)
    }

    /** Invalidate the old generation before cancelling its obsolete URL reads. */
    private fun advanceLazyOnlineQueueRequest(
        preserveNeteaseKey: String? = null,
        invalidateNeighborAudio: Boolean = true,
        vipAdvance: QqVipQueueAdvance? = null,
        pendingStart: PlaybackStart? = null,
        holdForeground: Boolean = pendingStart != null,
        clearQueue: Boolean = false,
    ): Long {
        if (clearQueue) prewarmedOnlineUrls.clear()
        if (invalidateNeighborAudio) cancelFusion()
        firstStreamReconnect?.cancel()
        firstStreamReconnect = null
        emptyTimelineRecoveryProgress = null
        playbackFailureNotices.dismiss()
        val request = if (clearQueue) primaryPlayback.clearQueue() else primaryPlayback.advance(pendingStart)
        _onlineTransitionPending.value = holdForeground
        miniReplacementRequest = request.takeIf { holdForeground }
        ownQqVipAdvance(vipAdvance)
        if (invalidateNeighborAudio) neighborAudioRevision.value++
        val keepQueueResolution = pendingQueueResolutionSharesFlight &&
            preserveNeteaseKey != null && pendingQueueResolutionKey == preserveNeteaseKey
        if (!keepQueueResolution) {
            val previous = pendingQueueResolution
            pendingQueueResolution = null
            pendingQueueResolutionKey = null
            pendingQueueResolutionSharesFlight = false
            previous?.cancel()
        }
        cancelQueuePrefetch(preserveNeteaseKey)
        cancelPrewarmOnlineUrl()
        return request
    }

    // A waiter for the next selection may share an existing same-song resolution.
    private fun cancelQueuePrefetch(preserveNeteaseKey: String? = null, affected: Set<MusicSource>? = null) {
        val stalePrefetch = pendingQueuePrefetch
            .filterValues { (key, source) ->
                (affected == null || source in affected) && key != preserveNeteaseKey
            }
            .keys.toList()
        stalePrefetch.forEach { job -> pendingQueuePrefetch.remove(job); job.cancel() }
    }

    private fun reportUnavailableSong(message: String) {
        AppNoticeCenter.post(message, failure = true)
    }

    private fun unavailableQueueRow(song: Song, index: Int?): String? = queuePlaybackUnavailableReason(song,
        index != null && queueItemUids.getOrNull(index)?.let(conflictingQishuiItemUids::contains) == true)

    private fun rejectQishuiPlayback(song: Song, index: Int? = null): Boolean {
        val reason = unavailableQueueRow(song, index) ?: return false
        reportUnavailableSong(reason)
        return true
    }

    private fun detachCurrentMedia() = primaryPlayback.detach()

    private suspend fun handleOnlineUnplayableAdvance(
        resolution: RemoteMusicRepository.PlaybackResolution,
        itemUid: String,
        advance: QqVipQueueAdvance?,
        selectedIndex: () -> Int?,
        autoplay: Boolean,
        fromAutoAdvance: Boolean,
    ): Boolean {
        if (advance == null || resolution.externalStarted || resolution.song != null) return false
        val index = selectedIndex() ?: return true
        val row = queueSongs[index]
        val isQq = row.source == MusicSource.QQ
        val isVipOrRightsDenial = resolution.vipRequired ||
            (!isQq && fromAutoAdvance && !shouldRetryOnlinePlaybackResolution(resolution, row.source))
        if (!isVipOrRightsDenial) return false
        if (isQq) {
            // A concluded rights decision owns its grace period. A later account change cancels that decision.
            qqPlaybackReads.finishRead(currentCoroutineContext()[Job])
            val observed = resolution.qqVipDeniedMetadata(row, queueSongs) ?: run {
                playbackFailureNotices.report("QQ 音乐返回的权限资料与所选歌曲不符，请重试")
                return true
            }
            if (row != observed) {
                queueSongs[index] = observed
                val snapshot = queueSongs.toList()
                _queue.value = snapshot
                _currentSong.value = observed
                checkpointWriter.enqueue { playbackSessionRepository.saveQueueMetadata(snapshot) }
            }
        }
        if (!autoplay || suppressPendingAutoplay) return true
        val fallbackNotice = if (isQq) {
            "当前 QQ 音乐账号没有这首歌的会员播放权益"
        } else {
            "${row.source.displayName}当前无法播放这首歌，将尝试跳过"
        }
        val next = advance.nextAfterDenial(
            itemUid, queueItemUids, selectedIndex,
            enabled = { settingsRepository.autoSkipVipSongs.first() },
            mode = _playMode.value, navigator = onlineShuffleNavigator,
            postNotice = {
                AppNoticeCenter.post(resolution.message?.takeIf(String::isNotBlank) ?: fallbackNotice, failure = true)
            },
        )
        if (next != null && advance.canAdvance && !suppressPendingAutoplay && selectedIndex() != null) {
            listeningIntent(ListeningEndReason.NEXT)
            playLazyOnlineQueueAt(next, continueVipAdvance = advance, fromAutoAdvance = fromAutoAdvance)
        }
        return true
    }

    /** 在线队列只解析目标歌曲；单首播放结束后也由这里按队列顺序解析下一首。 */
    private fun playLazyOnlineQueueAt(
        index: Int, positionMs: Long = 0L, start: PlaybackStart? = PlaybackStart(sharedAudioFocus),
        continueVipAdvance: QqVipQueueAdvance? = null,
        allowVipAdvance: Boolean = true,
        fadeInDurationMs: Long = AUDIO_FADE_MANUAL_SWITCH_IN_MS,
        fromAutoAdvance: Boolean = false,
        removedUid: Long? = null,
    ) {
        if (lazyOnlineQueueIndex == null || index !in queueSongs.indices) return
        val autoplay = start != null && !suppressPendingAutoplay
        val rowToPlay = queueSongs[index]
        val unavailable = unavailableQueueRow(rowToPlay, index)
        val isQq = rowToPlay.source == MusicSource.QQ
        val target = rowToPlay.restoredQueueMetadata()
        val vipAdvance = continueVipAdvance ?: if (!target.isLocal) {
            QqVipQueueAdvance(allowVipAdvance && start?.interruptionCheck == null)
        } else null
        val itemUid = queueItemUids[index]
        val targetUid = requireNotNull(queueItemUidAt(index))
        if (itemUid != firstOnlineQueuePrefetchUid) firstOnlineQueuePrefetchUid = null
        pendingSeekPositionMs = null
        // A matching prefetch may already own the same shared flight: let the new caller join it.
        val request = advanceLazyOnlineQueueRequest(preserveNeteaseKey = target.stableKey, vipAdvance = vipAdvance,
            pendingStart = start.takeIf { autoplay })
        // A replacement pause is not a user pause: retain the existing foreground service
        // while resolving the next URL, including the brief BUFFERING/play() hand-off.
        val activeForFade = playerInstance
        val manualOverlapAlreadyActive = audioFadeController.canContinueManualOverlap(activeForFade) &&
            activeForFade?.mediaItemCount == 0
        val manualOverlap = unavailable == null && autoplay && !suppressPendingAutoplay &&
            (manualOverlapAlreadyActive || handoffCurrentPlayerForManualCrossfade(target, removedUid))
        if (manualOverlap) {
            // Outgoing deck continues fading out untouched while the newly promoted primary deck
            // prepares the incoming track silently at 0f and swells in as soon as playback starts.
        } else if (!isQq && unavailable == null && activeForFade != null && activeForFade.isPlaying && audioFadeController.enabled) {
            primaryPlayback.fadeOutgoing(activeForFade, audioFadeController, request)
        } else {
            // QQ's readSelectedPlayback requires playerInstance.currentMediaItem == null before
            // starting resolve(); never defer QQ detach into an async fade-out callback.
            audioFadeController.cancelAll(activeForFade, restoreVolume = true)
            if (isQq || unavailable != null) detachCurrentMedia() else player.pause()
        }
        publishMiniPlayPause()
        playbackFailureNotices.clear()
        lazyOnlineQueueIndex = index
        if (rowToPlay != target) {
            queueSongs[index] = target
            _queue.value = queueSongs.toList()
        }
        _currentSong.value = target
        prefetchNavigationRevision.value++
        _positionMs.value = positionMs
        _durationMs.value = target.durationMs.coerceAtLeast(0L)
        // Save the requested index immediately, but streaming must not wait for whole-queue I/O.
        // Only the corresponding writer jobs read and publish this selection's proof.
        var selectionCommit: PlaybackSessionRepository.OnlineQueueCommit? = null
        var mediaInstalled = false
        persistCurrentQueue(positionMs) { snapshot, recent ->
            selectionCommit = playbackSessionRepository.saveSelectedOnlineQueue(snapshot, recent)
        }
        suspend fun resolve(qqAccount: Long) {
            val selection = PendingQueueSelection(request, itemUid, qqAccount.takeIf { isQq && vipAdvance != null })
            fun selectedIndex(): Int? = if (continueVipAdvance?.canAdvance == false) null else
                selection.index(lazyOnlineQueueRequest, qqPlaybackAccountRevision, queueItemUids, lazyOnlineQueueIndex)
            if (unavailable != null) {
                if (autoplay) reportUnavailableSong(unavailable)
                return
            }
            qualityPreferenceCommit.awaitSettled()
            val cached = liveNeighborAudioResolution(selectedIndex() ?: return, target)
            if (selectedIndex() == null) return
            val resolved = if (cached != null && !isQq && target.source != MusicSource.PLUGIN) {
                cached.song
            } else if (target.isLocal || hasFreshPrefetchedStreamUrl(target, itemUid)) {
                target
            } else {
                suspend fun resolveOnce(forceFresh: Boolean): RemoteMusicRepository.PlaybackResolution {
                    if (forceFresh) remoteMusicRepository.invalidatePlaybackCache(target)
                    return try { remoteMusicRepository.resolvePlayback(target.copy(remoteStreamUrl = null)) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { RemoteMusicRepository.PlaybackResolution(null, "播放地址暂时无法读取，请重试") }
                }
                var resolution = resolveOnce(forceFresh = false)
                if (selectedIndex() == null) return
                if (resolution.song == null && autoplay && !suppressPendingAutoplay &&
                    shouldRetryOnlinePlaybackResolution(resolution, target.source)
                ) {
                    for (delayMs in ONLINE_RESOLUTION_RETRY_DELAYS_MS) {
                        delay(delayMs)
                        if (selectedIndex() == null || suppressPendingAutoplay) return
                        resolution = resolveOnce(forceFresh = true)
                        if (selectedIndex() == null) return
                        if (resolution.song != null || !shouldRetryOnlinePlaybackResolution(resolution, target.source)) break
                    }
                }
                resolution.song ?: run {
                    if (handleOnlineUnplayableAdvance(resolution, itemUid, vipAdvance, ::selectedIndex, autoplay, fromAutoAdvance)) return
                    playbackResolutionFailureNotice(
                        resolution.message, resolution.externalStarted,
                        "这首歌暂时无法播放，请选择其他歌曲或重试",
                    )?.let(playbackFailureNotices::report)
                    return
                }
            }
            val row = queueSongs[selectedIndex() ?: return]
            val playable = if (isQq) authorizedQqQueueSong(row, resolved, queueSongs, qqAccount, qqPlaybackAccountRevision) ?: run {
                playbackFailureNotices.report("QQ 音乐返回的播放资料与所选歌曲不符，请重试")
                return
            } else resolved
            val cacheKey = cached?.takeIf { candidate ->
                neighborAudioKey(playable, candidate.authority) == candidate.cacheKey &&
                    ((!isQq && target.source != MusicSource.PLUGIN) || readNeighborAudioAuthority(playable) == candidate.authority)
            }?.cacheKey ?: resolveStreamCacheKey(playable)
            val liveIndex = selectedIndex() ?: return
            currentCoroutineContext().ensureActive()
            if (qqVipAdvance === vipAdvance) qqVipAdvance = null
            queueSongs[liveIndex] = playable
            markQueueUrlResolved(itemUid, playable)
            _queue.value = queueSongs.toList()
            _currentSong.value = playable
            val installPosition = when {
                isQq -> _positionMs.value
                pendingSeekPositionMs != null -> pendingSeekPositionMs!!
                else -> positionMs
            }.coerceAtLeast(0L)
            pendingSeekPositionMs = null
            if (autoplay && !suppressPendingAutoplay) {
                audioFadeController.armTimelineFadeIn(
                    player, fadeInDurationMs, continueManualOverlap = manualOverlap,
                    resume = fadeInDurationMs == AUDIO_FADE_RESUME_MS,
                )
            } else {
                audioFadeController.cancelAll(player, restoreVolume = true)
            }
            preservedTransitionPositionMs = installPosition
            player.setMediaItem(playable.toMediaItem(liveIndex, cacheKey), installPosition)
            player.repeatMode = if (_playMode.value == PlayMode.REPEAT_ONE) {
                Player.REPEAT_MODE_ONE
            } else {
                Player.REPEAT_MODE_OFF
            }
            player.prepare()
            mediaInstalled = true
            if (startPendingPlayback(request, player, forceFocusRequest = !fromAutoAdvance && start?.interruptionCheck == null)) {
                startPlaybackService()
            } else if (request == lazyOnlineQueueRequest) {
                player.pause()
            }
            _positionMs.value = installPosition
            persistCurrentQueue(installPosition) { snapshot, recent ->
                playbackSessionRepository.saveResolvedOnlineQueue(snapshot, recent, selectionCommit)
            }
            prefetchOnlineQueueAround(liveIndex)
        }
        val resolutionJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                readSelectedPlayback(target, request, itemUid, ::resolve)
            } finally {
                // Clear pendingQueueResolution BEFORE startPendingFadeIfCurrent so the fade guard
                // does not treat this finishing coroutine itself as still in-flight!
                val myJob = coroutineContext[Job]
                if (pendingQueueResolution === myJob) {
                    pendingQueueResolution = null
                    pendingQueueResolutionKey = null
                    pendingQueueResolutionSharesFlight = false
                }
                if (request == lazyOnlineQueueRequest) {
                    primaryPlayback.finishQueueResolution(request, mediaInstalled, target, targetUid)
                    if (qqVipAdvance === vipAdvance) qqVipAdvance = null
                    _onlineTransitionPending.value = false
                    miniReplacementRequest = null
                    val livePlayer = playerInstance
                    if (livePlayer == null || livePlayer.mediaItemCount == 0 || !livePlayer.playWhenReady) {
                        _isPlaying.value = false
                    }
                    // Immediately release any armed fade-in if Media3 already started playing while
                    // the transition flag was still true (otherwise background playback waits 4.5s).
                    livePlayer?.let(::startPendingFadeIfCurrent)
                    wakePositionTicker()
                    // The same sample sees Media3's accepted play intent when the URL request hands off.
                    publishMiniPlayPause()
                }
            }
        }
        vipAdvance?.attach(resolutionJob)
        if (supportsCancelableQueueResolution(target.source) && (target.remoteStreamUrl == null || target.source == MusicSource.PLUGIN)) {
            pendingQueueResolution = resolutionJob
            pendingQueueResolutionKey = target.stableKey
            pendingQueueResolutionSharesFlight = target.source != MusicSource.SPOTIFY && target.source != MusicSource.PLUGIN
        }
        resolutionJob.start()
    }

    /** Accept the exact QQ row immediately. Its rights and transport belong to the ensuing queue request. */
    fun playQqQueueSelection(
        songs: List<Song>,
        startIndex: Int,
        source: String,
        playlistKey: String? = null,
        playlistArtworkUrl: String? = null,
        shuffle: Boolean? = null,
    ): Boolean {
        val selected = songs.getOrNull(startIndex)?.takeIf { it.source == MusicSource.QQ } ?: return false
        if (!playQueue(songs, startIndex, shuffle, source, playlistKey = playlistKey, playlistArtworkUrl = playlistArtworkUrl)) return false
        warmTrackForPlayback(selected)
        return true
    }

    /**
     * Starts an online playlist with its complete metadata queue visible immediately. Media3 only
     * receives the resolved current item; nearby items are warmed in the background and every
     * other item is resolved when the user reaches it. This avoids hundreds of up-front URL calls.
     */
    fun playOnlineQueue(
        songs: List<Song>,
        startIndex: Int,
        playableCurrent: Song,
        source: String,
        startPositionMs: Long = 0L,
        playlistKey: String? = null,
        orderedHistoryDay: Boolean = false,
        playlistArtworkUrl: String? = null,
        shuffle: Boolean? = null,
        replayDay: LocalDate? = null,
        restoringSavedQueue: Boolean = false,
    ): Boolean {
        val (rows, index) = inAppQueueSelection(songs, startIndex, playlistKey, restoringSavedQueue, ::reportUnavailableSong) ?: return false
        val selected = rows[index]
        val current = resolvedQueueSong(selected, playableCurrent, rows) ?: return false
        if (selected.source == MusicSource.QQ) {
            val queue = rows.toMutableList().also { it[index] = current.restoredQueueMetadata() }
            return playQueue(queue, index, shuffle, source, startPositionMs, playlistKey, orderedHistoryDay, playlistArtworkUrl,
                replayDay, restoringSavedQueue)
        }
        replaceStartupRestoration()
        val requestedMode = if (orderedHistoryDay) null else shuffle?.let {
            if (it) PlayMode.SHUFFLE else PlayMode.LIST_LOOP
        }
        if (requestedMode != null) {
            explicitPlayModeVersion++
            historyDayOriginalPlayMode = null
        } else {
            configureHistoryDayOrder(orderedHistoryDay)
        }

        listeningIntent(ListeningEndReason.REPLACED_INTENT)
        prepareForExplicitPlayback()
        playbackFailureNotices.clear()
        advanceLazyOnlineQueueRequest()
        lazyOnlineQueueIndex = index

        queueSongs.clear()
        rows.mapTo(queueSongs) { it.restoredQueueMetadata(playlistKey) }
        resetListeningQueue(restoringPlaylist = playlistKey)
        queueSongs[index] = current
        markQueueUrlResolved(queueItemUids.getOrNull(index), current)
        _queueSource.value = source
        _queuePlaylistKey.value = playlistKey
        _historyReplayDay.value = replayDay
        queuePlaylistArtworkUrl = playlistArtworkUrl?.takeIf { playlistKey != null && it.isNotBlank() }
        queueRecentAccountOwner = recentAccountOwner(current)
        _queue.value = queueSongs.toList()
        _currentSong.value = current
        _positionMs.value = startPositionMs
        _durationMs.value = current.durationMs.coerceAtLeast(0L)
        applyPlayMode(requestedMode ?: _playMode.value, persist = requestedMode != null)

        // Let the first stream start before resolving neighbouring items. The UID follows the
        // current entry through queue edits and remains pending if playback is paused first.
        firstOnlineQueuePrefetchUid = queueItemUids.getOrNull(index)
        val activePlayer = player
        val firstItem = current.toMediaItem(index, resolveCachedStreamKeySync(current))
        // Warm authority cache in background for subsequent sync lookups if not yet populated.
        if (firstItem.localConfiguration?.customCacheKey == null && current.canPrefetchNeighborAudio()) {
            scope.launch { readNeighborAudioAuthority(current) }
        }
        audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
        preservedTransitionPositionMs = startPositionMs
        activePlayer.setMediaItem(firstItem, startPositionMs)
        activePlayer.prepare()
        startOrResumePlayer(activePlayer, prepareIfIdle = false, forceFocusRequest = true)
        startPendingFadeIfCurrent(activePlayer)
        if (firstItem.localConfiguration?.uri?.scheme in setOf("http", "https")) {
            reconnectEmptyFirstStream(activePlayer, firstItem, startPositionMs)
        }
        persistCurrentQueue()
        startPlaybackService()
        return true
    }

    private fun reconnectEmptyFirstStream(activePlayer: ExoPlayer, firstItem: MediaItem, startPositionMs: Long) {
        val firstUid = firstOnlineQueuePrefetchUid ?: return
        firstStreamReconnect = scope.launch {
            delay(3_000L)
            firstStreamReconnect = null
            val index = lazyOnlineQueueIndex ?: return@launch
            if (playerInstance !== activePlayer || queueItemUids.getOrNull(index) != firstUid ||
                activePlayer.currentMediaItem != firstItem || !activePlayer.playWhenReady ||
                activePlayer.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
                activePlayer.playbackState != Player.STATE_BUFFERING ||
                activePlayer.currentPosition != startPositionMs ||
                activePlayer.bufferedPosition > startPositionMs
            ) return@launch
            // This first connection delivered no media. Reopen it once with the same URL and headers.
            Log.d(TAG, "initialStreamReconnect")
            activePlayer.stop()
            activePlayer.setMediaItem(firstItem, startPositionMs)
            activePlayer.prepare()
            startOrResumePlayer(activePlayer, prepareIfIdle = false)
        }
    }

    private fun startDeferredOnlineQueuePrefetch(activePlayer: Player) {
        val firstUid = firstOnlineQueuePrefetchUid ?: return
        val index = lazyOnlineQueueIndex ?: return
        if (playerInstance !== activePlayer || !activePlayer.isPlaying) return
        if (queueItemUids.getOrNull(index) != firstUid) return
        val current = queueSongs.getOrNull(index) ?: return
        if (activePlayer.currentMediaItem?.mediaId != current.stableKey) return
        firstOnlineQueuePrefetchUid = null
        firstStreamReconnect?.cancel()
        firstStreamReconnect = null
        prefetchOnlineQueueAround(index)
    }

    /**
     * Immediately warms cover pixels, mirrored extended reflection, Home ambient diffusion,
     * dynamic stage tint, and parsed lyrics in parallel while a tapped song resolves its URL.
     */
    internal fun warmTrackForPlayback(song: Song) {
        scope.launch {
            val decodeSidePx = context.resources.displayMetrics.widthPixels.coerceIn(300, 1440)
            launch {
                if (song.isLocal || !song.remoteArtworkUrl.isNullOrBlank()) {
                    runCatching { warmPlayerAndSharedArtwork(context, song.albumArtUri, decodeSidePx) }
                }
            }
            launch {
                runCatching {
                    lyricsRepository.get().loadLyrics(
                        song,
                        includeWordTimings = true,
                        preferNativeWordLines = true,
                        recordReadFailure = false,
                    )
                }
            }
        }
    }

    private fun prefetchOnlineQueueAround(centerIndex: Int) {
        if (lazyOnlineQueueIndex == null || queueSongs.size <= 1) return
        if (firstOnlineQueuePrefetchUid != null && queueItemUids.getOrNull(centerIndex) == firstOnlineQueuePrefetchUid) return
        val request = lazyOnlineQueueRequest
        val revision = neighborAudioRevision.value
        val qqAccount = qqPlaybackAccountRevision
        fun stillCurrent() = request == lazyOnlineQueueRequest && revision == neighborAudioRevision.value && lazyOnlineQueueIndex != null
        val indexes = if (_playMode.value == PlayMode.SHUFFLE) {
            val neighbors = onlineShuffleNavigator.knownNeighbors(queueSongs.size, centerIndex, 4)
            (neighbors.next + neighbors.previous).distinct()
        } else {
            onlineQueuePrefetchIndexes(queueSongs.size, centerIndex)
        }

        scope.launch {
            val prefetchJob = coroutineContext[Job] ?: return@launch
            coroutineScope {
                indexes.forEach { originalIndex ->
                    launch {
                        if (!stillCurrent()) return@launch
                        val target = queueSongs.getOrNull(originalIndex) ?: return@launch
                        val itemUid = queueItemUids.getOrNull(originalIndex) ?: return@launch
                        if (itemUid in conflictingQishuiItemUids || !supportsCancelableQueueResolution(target.source) ||
                            target.source == MusicSource.PLUGIN || target.remoteStreamUrl != null) return@launch
                        // Account-bound Qishui licenses are acquired only for a selected item.
                        if (target.source == MusicSource.QISHUI && effectiveQishuiLoginActive) return@launch

                        val myJob = coroutineContext[Job] ?: prefetchJob
                        pendingQueuePrefetch[myJob] = target.stableKey to target.source
                        val playable = try { remoteMusicRepository.resolveNeighborPlayback(target).song }
                            finally { pendingQueuePrefetch.remove(myJob) } ?: return@launch
                        if (!stillCurrent()) return@launch
                        // The row can move during a read, and another QQ row may have the same stored key.
                        val liveIndex = queueItemUids.indexOf(itemUid)
                        val row = queueSongs.getOrNull(liveIndex) ?: return@launch
                        if (row.remoteStreamUrl == null || !hasFreshPrefetchedStreamUrl(row, itemUid)) {
                            val updated = if (row.source == MusicSource.QQ) {
                                authorizedQqQueueSong(row, playable, queueSongs, qqAccount, qqPlaybackAccountRevision)
                                    ?.restoredQueueMetadata() ?: return@launch
                            } else playable
                            queueSongs[liveIndex] = updated
                            markQueueUrlResolved(itemUid, updated)
                        }
                    }
                }
            }
            if (stillCurrent()) _queue.value = queueSongs.toList()
        }
    }

    // Foreground service retention only. A gain must still go through the watcher's permit.
    internal fun isExpectingInterruptionResume(player: Player): Boolean =
        player === playerInstance && interruptionSettings.resumeAfterInterruption &&
            !interruptionSettings.allowConcurrentPlayback &&
            !shouldIgnoreAudioFocusLoss(audioFadeController.isFadingOutToPause, suppressPendingAutoplay, pausedByAudioFocusLoss) &&
            (interruptionHandler?.isWatching == true || sharedAudioFocus.isDelayedFocusPending ||
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)

    internal fun onAppReturnedToForeground() {
        interruptionHandler?.nudgeWatcher()
        val now = SystemClock.elapsedRealtime()
        val pausedMs = if (lastPausedAtElapsedMs > 0L) (now - lastPausedAtElapsedMs).coerceAtLeast(0L) else 0L
        if (playerInstance == null || pausedMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS) {
            scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
        }
        val active = playerInstance
        if (active != null && active.playWhenReady && !active.isPlaying) {
            wakePositionTicker()
        }
        // Proactively pre-warm a fresh signed URL off-main as soon as the user returns to the app
        // while paused (or after service reclamation), so pressing Play or seeking responds instantly!
        if (active == null || !active.playWhenReady) {
            maybePrewarmCurrentOnlineUrl(evictSockets = pausedMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS)
        }
    }

    private fun cancelPrewarmOnlineUrl() {
        prewarmOnlineUrlJob?.cancel()
        prewarmOnlineUrlJob = null
        prewarmOnlineUrlKey = null
        prewarmSource = null
    }

    private fun takeFreshPrewarmedOnlineUrl(itemUid: String?, song: Song): Song? {
        val uid = itemUid ?: return null
        val entry = prewarmedOnlineUrls.remove(uid) ?: return null
        if (currentQueueItemIndex(queueItemUids, currentQueueIndex(), uid) == null) return null
        return entry.song.takeIf {
            entry.matches(song, playbackAuthorities, _playbackQualityPreferences.value[song.source], SystemClock.elapsedRealtime())
        }
    }

    /**
     * Silently pre-resolves a fresh signed URL for the current online song without stopping or
     * touching ExoPlayer, so warm-buffer resume starts in 0 ms AND any later seek / buffer extend /
     * cold timeline recovery consumes the fresh URL with zero API round-trip!
     */
    private fun maybePrewarmCurrentOnlineUrl(evictSockets: Boolean = false) {
        val index = currentQueueIndex()
        val song = queueSongs.getOrNull(index) ?: return
        val itemUid = queueItemUids.getOrNull(index) ?: return
        if (song.isLocal || unavailableQueueRow(song, index) != null) return
        if (changingQualityFor == song.source || !song.allowsAccountScopedMediaTools || song.isTrial ||
            song.source in setOf(MusicSource.QQ, MusicSource.PLUGIN, MusicSource.SPOTIFY)) return
        val owner = playbackAuthorities.owner(song)
        val requestedQuality = _playbackQualityPreferences.value[song.source]
        val revision = scopedCache.revision(song.source)
        val active = playerInstance
        val expiredGrant = song.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
        val bufferedPos = active?.takeIf { it.mediaItemCount > 0 }?.bufferedPosition?.coerceAtLeast(0L) ?: 0L
        val duration = active?.takeIf { it.mediaItemCount > 0 }?.duration?.takeIf { it > 0L }
            ?: _durationMs.value.takeIf { it > 0L }
            ?: song.durationMs
        val urlFresh = hasFreshPrefetchedStreamUrl(song, itemUid)
        if (!shouldPrewarmOnlineUrlInBackground(song.isLocal, expiredGrant, bufferedPos, duration, urlFresh)) {
            return
        }
        val existing = prewarmedOnlineUrls[itemUid]
        if (existing?.matches(song, playbackAuthorities, requestedQuality, SystemClock.elapsedRealtime()) == true) return
        prewarmedOnlineUrls.remove(itemUid)
        val key = "$itemUid:${song.stableKey}"
        if (prewarmOnlineUrlKey == key && prewarmOnlineUrlJob?.isActive == true) return
        cancelPrewarmOnlineUrl()
        prewarmOnlineUrlKey = key
        prewarmSource = song.source
        val target = song.restoredQueueMetadata().copy(remoteStreamUrl = null)
        prewarmOnlineUrlJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                qualityPreferenceCommit.awaitSettled()
                if (evictSockets) {
                    withContext(Dispatchers.IO) { httpClients.evictIdleConnections() }
                }
                remoteMusicRepository.invalidatePlaybackCache(song)
                val resolved = try {
                    remoteMusicRepository.resolvePlayback(target).song
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                if (resolved == null || prewarmOnlineUrlJob !== coroutineContext[Job] ||
                    scopedCache.revision(song.source) != revision ||
                    currentQueueItemIndex(queueItemUids, currentQueueIndex(), itemUid) == null
                ) return@launch
                val now = SystemClock.elapsedRealtime()
                val entry = PrewarmedOnlineUrl(resolved, owner, requestedQuality, now)
                if (entry.matches(song, playbackAuthorities, _playbackQualityPreferences.value[song.source], now)) {
                    prewarmedOnlineUrls[itemUid] = entry
                }
            } finally {
                if (prewarmOnlineUrlJob === coroutineContext[Job]) {
                    prewarmOnlineUrlJob = null
                    prewarmOnlineUrlKey = null
                    prewarmSource = null
                }
            }
        }
        prewarmOnlineUrlJob?.start()
    }

    private fun attachInterruptionHandler(p: ExoPlayer) {
        interruptionHandler?.release()
        interruptionHandler = PlaybackInterruptionHandler(
            audio = AndroidInterruptionAudio(context),
            player = p,
            scope = scope,
            initialSettings = interruptionSettings,
            onPendingChanged = { pending -> _interruptionResumePending.value = pending },
            onFocusInterrupted = {
                if (playerInstance === p && audioFadeController.isOverlapCrossfadeActive) {
                    audioFadeController.cancelAll(p, restoreVolume = true)
                }
            },
            shouldIgnoreFocusLoss = {
                shouldIgnoreAudioFocusLoss(
                    audioFadeController.isFadingOutToPause,
                    suppressPendingAutoplay,
                    pausedByAudioFocusLoss,
                )
            },
            isRecoveryInFlight = { primaryPlayback.pendingStart?.interruptionCheck != null },
            focus = sharedAudioFocus,
            currentTrackKey = { queueItemUids.getOrNull(currentQueueIndex()) },
        ) { stillAuthorized ->
            if (playerInstance === p) {
                resumePlaybackFromInterruption(p, stillAuthorized)
            }
        }
    }

    private fun promoteCrossfadeIncomingDeck(
        outgoing: ExoPlayer,
        bundle: PlaybackDeckBundle,
        startImmediately: Boolean = false,
    ): Boolean {
        val incoming = bundle.player
        // Verify OS AudioFocus BEFORE tearing down or replacing the outgoing deck so a delayed or
        // denied focus request can never destroy the playing track and leave the incoming deck paused.
        if (startImmediately && !sharedAudioFocus.acquireFocus()) {
            Log.w(TAG, "Crossfade promotion aborted: AudioFocus unavailable")
            return false
        }
        // OS AudioFocus is continuously owned by sharedAudioFocus across deck swaps, so neither
        // deck ever abandons or re-requests OS focus during crossfade/skip (preventing outgoing
        // cutoffs and background AUDIOFOCUS_REQUEST_FAILED stops while screen is off).
        outgoing.setHandleAudioBecomingNoisy(false)

        playerInstance = incoming
        activeAudioRenderer = bundle.renderer
        _activeAudioDecoder.value = bundle.renderer.currentActiveDecoder

        incoming.setHandleAudioBecomingNoisy(true)
        incoming.setWakeMode(playbackWakeMode)
        attachInterruptionHandler(incoming)
        // For pre-armed A/B crossfades, start playback BEFORE swapping MediaSession.player so
        // MediaSessionService never observes playWhenReady=false and demotes FGS in background.
        if (startImmediately) {
            incoming.play()
        }
        onPrimaryPlayerSwapped?.invoke(incoming)
        return true
    }

    /**
     * Hands off the currently playing primary deck into a smooth manual overlapping fade-out while
     * immediately promoting a fresh incoming deck as [playerInstance]. Returns `true` when dual-deck
     * manual crossfade is active.
     */
    private fun handoffCurrentPlayerForManualCrossfade(target: Song, removedUid: Long? = null): Boolean {
        if (!audioFadeController.enabled) return false
        val outgoing = playerInstance ?: return false
        if (outgoing.mediaItemCount == 0 || !outgoing.isPlaying || outgoing.volume <= 0.04f) return false
        val owners = primaryPlayback.manualFadeOwners(
            _currentSong.value, queueItemUidAt(currentQueueIndex()), target, removedUid,
        ) ?: return false
        val bundle = try {
            buildDeckPlayer(attachAsPrimary = false)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to create manual crossfade deck: ${e.message}")
            return false
        }
        val fadeOutMs = manualCrossfadeWindowMs(audioFadeController.crossfadeDurationSeconds)
        val fadeInMs = (fadeOutMs * 0.85f).toLong().coerceAtLeast(900L)
        crossfadeAdvancingTrack = true
        syncCrossfadeForegroundHold()
        try {
            promoteCrossfadeIncomingDeck(outgoing, bundle)
            audioFadeController.beginManualOverlapCrossfade(
                outgoing = outgoing,
                incoming = bundle.player,
                owners = owners,
                fadeOutMs = fadeOutMs,
                fadeInMs = fadeInMs,
                onOverlapFinished = { applyAudioDecoderPolicy(forceReapply = false) },
            )
        } finally {
            crossfadeAdvancingTrack = false
            syncCrossfadeForegroundHold()
        }
        return true
    }

    private fun buildDeckPlayer(attachAsPrimary: Boolean): PlaybackDeckBundle {
        val fusionPort = FusionPort()
        var deckPlayerRef: ExoPlayer? = null
        var deckRendererRef: PreferredAudioRenderer? = null
        val isPrimaryDeck = { deckPlayerRef != null && playerInstance === deckPlayerRef }

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                val audioRenderer = PreferredAudioRenderer(
                    context = context,
                    adapterFactory = codecAdapterFactory,
                    platformSelector = mediaCodecSelector,
                    eventHandler = eventHandler,
                    events = eventListener,
                    sink = audioSink,
                    preference = ::decoderPreferenceForPlayback,
                    highPrecisionClockActive = { fusionPort.mixing || (isPrimaryDeck() && spectrumProcessor.hasActiveObserver) },
                    lyricsPrecisionClockActive = { isPrimaryDeck() && wordTimedLyricsClockObservers.get() > 0 },
                ) { active ->
                    if (activeAudioRenderer === deckRendererRef) {
                        _activeAudioDecoder.value = active
                    }
                }
                deckRendererRef = audioRenderer
                if (attachAsPrimary) activeAudioRenderer = audioRenderer
                out.add(audioRenderer)
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink {
                // Balanced PCM AudioTrack sizing (4x min, 250–500 ms) keeps Android 12+ seek/resume
                // start latency low while preventing screen-off CPU throttling underruns & write errors.
                val audioOutput = AudioTrackAudioOutputProvider.Builder(context)
                    .setAudioTrackBufferSizeProvider(DefaultAudioTrackBufferSizeProvider.Builder()
                        .setPcmBufferMultiplicationFactor(4)
                        .setMinPcmBufferDurationUs(250_000)
                        .setMaxPcmBufferDurationUs(500_000)
                        .build())
                    .build()
                val visual = VisualClockAudioSink(
                    DefaultAudioSink.Builder(context)
                        .setAudioOutputProvider(audioOutput)
                        .setAudioProcessorChain(
                            DefaultAudioSink.DefaultAudioProcessorChain(
                                spectrumProcessor.createDeckProcessor(isPrimaryDeck),
                            ),
                        )
                        .setEnableFloatOutput(enableFloatOutput)
                        .build(),
                    spectrumProcessor,
                    isActiveDeck = isPrimaryDeck,
                )
                return FusionAudioSink(visual, fusionPort)
            }
        }

        // Fast-seek LoadControl:
        // - 90 s RAM back-buffer makes backward drags instant (0 ms, zero HTTP Range request).
        // - 90 s forward buffer + 48 MB target cap fits full 90 s of 96 kHz Hi-Res FLAC in RAM
        //   and writes through to SimpleCache on disk for instant forward/revisit seeking.
        // - 250 ms initial / 1000 ms rebuffer threshold keeps start & seek snappy without
        //   rebuffer thrashing on mobile networks.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 90_000,
                /* bufferForPlaybackMs = */ 250,
                /* bufferForPlaybackAfterRebufferMs = */ 1_000,
            )
            .setBackBuffer(
                /* backBufferDurationMs = */ 90_000,
                /* retainBackBufferFromKeyframe = */ true,
            )
            .setTargetBufferBytes(48 * 1024 * 1024)
            .build()

        val created = ExoPlayer.Builder(context, renderersFactory)
            .setMediaSourceFactory(playbackMediaSourceFactory(context, httpClients))
            .setLoadControl(loadControl)
            .setSeekParameters(SeekParameters.CLOSEST_SYNC)
            // Keep Media3's standard stable playback loop instead of experimental dynamic
            // scheduling (which can trigger background offload/drain stalls on OEM kernels).
            // Until the actual timeline is known, retain the Wi-Fi policy for online playback.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // SharedAudioFocusManager owns one continuous OS AudioFocus grant across primary and
            // outgoing A/B decks, so per-deck ExoPlayer focus management stays disabled.
            .setAudioAttributes(
                MUSIC_AUDIO_ATTRIBUTES,
                /* handleAudioFocus = */ false,
            )
            .setHandleAudioBecomingNoisy(attachAsPrimary)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .also { p ->
                deckPlayerRef = p
                fusionPorts[p] = fusionPort
                deckRendererRef?.let { p.addAnalyticsListener(it.outputDiagnostics) }
                val initialOffload = attachAsPrimary && audioFadeController.transitionMode != AudioTransitionMode.SMART && shouldUseAudioOffload(
                    decoderPreferenceForPlayback(),
                    Build.VERSION.SDK_INT,
                    spectrumProcessor.hasActiveObserver,
                )
                p.trackSelectionParameters = p.trackSelectionParameters
                    .buildUpon()
                    .setAudioOffloadPreferences(buildAudioOffloadPreferences(initialOffload))
                    .build()
                // Controller may outlive a released service/player instance. Rebuilt Media3 state
                // must therefore inherit the remembered logical mode instead of reverting to loop.
                p.shuffleModeEnabled = _playMode.value == PlayMode.SHUFFLE
                p.repeatMode = when {
                    _playMode.value == PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                    lazyOnlineQueueIndex != null -> Player.REPEAT_MODE_OFF
                    else -> Player.REPEAT_MODE_ALL
                }
                p.addListener(object : Player.Listener {
                    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                        if (playerInstance !== p) return
                        val localOnly = usesOnlyLocalPlaybackWakeSources(
                            p.mediaItemCount, lazyOnlineQueue = lazyOnlineQueueIndex != null,
                        ) { index ->
                            val item = p.getMediaItemAt(index)
                            val uri = item.localConfiguration?.uri
                            isLocalMediaStoreWakeItem(item.mediaId, uri?.scheme, uri?.authority, uri?.path)
                        }
                        // Both modes keep Media3's CPU wake lock. Only proven local queues can release Wi-Fi.
                        updatePlaybackWakeMode(if (localOnly) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
                    }

                    override fun onEvents(player: Player, events: Player.Events) {
                        if (playerInstance !== p) return
                        if (qualityMediaItemMutationDepth > 0) return
                        publishMiniPlayPause(p)
                        if (events.containsAny(
                                Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                                Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                                Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_PLAYER_ERROR,
                            )) prefetchNavigationRevision.value++
                        publishRecoveryReadyProgress(p)
                        // UI may retain a playing intent through buffering. Only native evidence
                        // from this completed callback batch can extend the listening ledger.
                        submitListening()
                        listeningSemanticPending = false
                        startDeferredOnlineQueuePrefetch(p)
                    }

                    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                        if (playerInstance !== p) return
                        if (decoderReconfigMutationDepth > 0 || qualityMediaItemMutationDepth > 0 || crossfadeAdvancingTrack) return
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            val pair = fusionPair
                            val same = pair != null && pair.player === p && ownsFusion(pair) &&
                                oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
                                oldPosition.mediaItem?.mediaId == newPosition.mediaItem?.mediaId
                            // A seek within A can keep its running analysis or unconsumed
                            // bridge. Re-enter a consumed one from the cache after flush.
                            if (!same || pair == null || (pair.work?.isActive != true &&
                                    pair.port.offered.get()?.time?.canEnter(newPosition.positionMs * 1000L) != true)) {
                                cancelFusion()
                            }
                        }
                        // System MediaController seek commands can bypass the app seek button.
                        if (listeningSemanticPending || reason !in setOf(Player.DISCONTINUITY_REASON_SEEK, Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)) return
                        emptyTimelineRecoveryProgress = null
                        historyPlaybackIntentEpoch++
                        val before = (lastListeningState ?: captureListeningState()).copy(positionMs = oldPosition.positionMs.coerceAtLeast(0L))
                        if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
                            listeningIntent(ListeningEndReason.REPLACED_INTENT, before)
                        } else {
                            listeningSemanticPending = true
                            submitListening(captureListeningState(), listeningClock.now(), ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.SEEK, before))
                        }
                    }

                    override fun onIsPlayingChanged(playing: Boolean) {
                        if (playerInstance !== p) return
                        if (qualityMediaItemMutationDepth > 0) return
                        if (playing) {
                            lastPausedAtElapsedMs = 0L
                            resetStallWatchdog()
                            stallWatchRecoveryAttempts = 0
                            if (matchesCurrentMedia()) {
                                playbackFailureNotices.clear()
                            }
                            // 也覆盖锁屏/蓝牙等直接经 MediaSession 发起的显式恢复播放。
                            suppressPendingAutoplay = false
                            pausedByAudioFocusLoss = false
                            _currentSong.value?.takeIf { it.source == MusicSource.PLUGIN }?.let { song ->
                                val item = "${queueItemUids.getOrNull(currentQueueIndex())}:${musicPlugins.accountScope(song.pluginId.orEmpty())}"
                                if (lastPluginPlayedItem != item) {
                                    lastPluginPlayedItem = item
                                    scope.launch {
                                        try { musicPlugins.played(song) }
                                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                        catch (_: Exception) { /* Playback remains owned by Media3. */ }
                                    }
                                }
                            }
                            _currentSong.value?.takeIf { it.source == MusicSource.QISHUI }?.let { song ->
                                val item = "${queueItemUids.getOrNull(currentQueueIndex())}:${song.stableKey}"
                                if (lastQishuiPlayedItem != item) {
                                    lastQishuiPlayedItem = item
                                    scope.launch {
                                        try { platformAccounts.reportQishuiPlayed(song) }
                                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                                        catch (_: Exception) { /* Playback remains owned by Media3. */ }
                                    }
                                }
                            }
                            audioFadeController.onPlaybackStarted(p)
                            if (!audioFadeController.isFadingOutToPause) {
                                _isPlaying.value = true
                            }
                            return
                        }
                        // 切歌/缓冲瞬间 isPlaying 会短暂跳为 false（状态离开 READY），
                        // 若播放器仍处于"想播放"状态且未结束，忽略这次闪烁，
                        // 避免播放按钮图标闪跳。
                        val stillActive =
                            p.playWhenReady && p.playbackState != Player.STATE_ENDED &&
                                p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                        if (!stillActive) {
                            _isPlaying.value = false
                            if (!p.playWhenReady) recordPausedTimestamp()
                            // Recording is sampled once in onEvents; save the paused session position.
                            flushPendingStats(
                                songStableKey = _currentSong.value?.stableKey,
                                player = p,
                            )
                        }
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        if (playerInstance !== p) return
                        if (qualityMediaItemMutationDepth > 0 &&
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return
                        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
                            if (internalFocusToggleDepth == 0 && internalFocusPauseDepth == 0) {
                                if (!playWhenReady && activeAudioRenderer?.offloadDeferred == true &&
                                    !audioFadeController.isOverlapCrossfadeActive
                                ) applyAudioDecoderPolicy(forceReapply = false)
                                historyPlaybackIntentEpoch++
                            }
                        }
                        if (!playWhenReady && reason in setOf(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
                                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)) {
                            audioFadeController.cancelAll(p, restoreVolume = true)
                            qqVipAdvance?.cancel(wholeSelection = true)
                            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                                pausedByAudioFocusLoss = false
                                sharedAudioFocus.abandonFocus()
                                recordPauseDiagnostic("audio_becoming_noisy", p)
                            } else {
                                pausedByAudioFocusLoss = !suppressPendingAutoplay || pausedByAudioFocusLoss
                                recordPauseDiagnostic("player_audio_focus_loss", p)
                            }
                            // Old URL/quality work must not restart audio after an interruption.
                            historyPlaybackIntentEpoch++
                            suppressPendingAutoplay = true
                        }
                        // Seeking/buffering can already have made isPlaying false. A later pause
                        // then has no isPlaying callback, but must still save its final position.
                        if (!playWhenReady && internalFocusToggleDepth == 0) flushPendingStats(_currentSong.value?.stableKey, p)
                        if (
                            !playWhenReady &&
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                            _sleepTimerState.value.waitingForTrackEnd &&
                            lazyOnlineQueueIndex == null
                        ) {
                            completeSleepTimerStop(p)
                        }
                    }

                    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                        if (playerInstance !== p) return
                        // A transient loss can suppress audio while playWhenReady stays true.
                        // Preserve the interruption handler's resume policy and silence any outgoing deck.
                        if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
                            audioFadeController.cancelAll(p, restoreVolume = true)
                            qqVipAdvance?.cancel(wholeSelection = true)
                        }
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (playerInstance !== p) return
                        if (mediaItem != null && activeAudioRenderer?.offloadDeferred == true &&
                            !audioFadeController.isOverlapCrossfadeActive && qualityMediaItemMutationDepth == 0
                        ) applyAudioDecoderPolicy(forceReapply = false, itemBoundary = true)
                        if (!crossfadeAdvancingTrack &&
                            reason in setOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
                        ) {
                            if (!listeningSemanticPending) {
                                listeningIntent(ListeningEndReason.FINISHED, lastListeningState ?: captureListeningState())
                            }
                            if (p.playWhenReady && !_sleepTimerState.value.waitingForTrackEnd &&
                                !audioFadeController.isOverlapCrossfadeActive &&
                                audioFadeController.enabled &&
                                p.volume < 0.95f
                            ) {
                                audioFadeController.armFadeIn(p, AUDIO_FADE_FALLBACK_INTRO_MS)
                                if (p.isPlaying) audioFadeController.onPlaybackStarted(p)
                            }
                        }
                        spectrumProcessor.setMediaIdentity(mediaItem?.mediaId.orEmpty(), mediaItem?.localConfiguration?.uri?.toString().orEmpty())
                        // Clearing a retired stream does not change the logical lazy selection or its clock.
                        if (mediaItem == null && lazyOnlineQueueIndex != null) return
                        if (qualityMediaItemMutationDepth > 0 &&
                            reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                            mediaItem?.mediaId == _currentSong.value?.stableKey) return
                        if (
                            _sleepTimerState.value.waitingForTrackEnd &&
                            reason in setOf(
                                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
                            )
                        ) {
                            // 原生曲末暂停应在切歌前生效；这里覆盖同一帧到点/切歌的极窄竞态。
                            p.pause()
                            p.seekTo(0L)
                            completeSleepTimerStop(p)
                        }
                        // Keep session persistence separate from cumulative event storage.
                        flushPendingStats(
                            songStableKey = _currentSong.value?.stableKey,
                            player = p,
                        )
                        val fusionAdvanced = commitFusion(p, mediaItem, reason)
                        updateCurrentSong()
                        if (audioFadeController.transitionMode == AudioTransitionMode.SMART && !fusionAdvanced) {
                            applyAudioDecoderPolicy(forceReapply = false, itemBoundary = true)
                        }
                        playbackFailureNotices.clear()
                        if (onlineRefreshAttemptKey?.startsWith("${mediaItem?.mediaId}:") != true) {
                            onlineRefreshAttemptKey = null
                            onlineRefreshAttemptCount = 0
                        }
                        if (prematureEndRecoveryKey != mediaItem?.mediaId) {
                            prematureEndRecoveryKey = null
                            prematureEndRecoveryCount = 0
                        }
                        if (offloadFallbackSongKey != null && offloadFallbackSongKey != mediaItem?.mediaId) {
                            offloadFallbackSongKey = null
                        }
                        if (softwareFallbackSongKey != null && softwareFallbackSongKey != mediaItem?.mediaId) {
                            softwareFallbackSongKey = null
                        }
                        if (pendingResumeSeekTarget != null && pendingResumeSeekTarget?.first != mediaItem?.mediaId) {
                            pendingResumeSeekTarget = null
                            pendingResumeSeekIssued = false
                        }
                        val recoveredProgress = emptyTimelineRecoveryProgress?.transition(
                            p, lazyOnlineQueueRequest, _currentSong.value?.stableKey, mediaItem?.mediaId,
                            reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED, p.duration,
                        )
                        if (recoveredProgress == null) emptyTimelineRecoveryProgress = null
                        val preservedPos = preservedTransitionPositionMs
                        preservedTransitionPositionMs = null
                        val sameSongRecoveryPos = if (recoveredProgress == null && preservedPos == null &&
                            mediaItem?.mediaId != null && mediaItem.mediaId == _currentSong.value?.stableKey &&
                            (_onlineTransitionPending.value || emptyTimelineRecoveryProgress != null ||
                                pendingResumeSeekTarget?.first == mediaItem.mediaId)
                        ) {
                            pendingResumeSeekTarget?.second ?: _positionMs.value
                        } else null
                        _positionMs.value = recoveredProgress?.positionMs ?: preservedPos ?: sameSongRecoveryPos ?: 0L
                        val fallbackDuration = if (sameSongRecoveryPos != null || preservedPos != null) {
                            _durationMs.value.takeIf { it > 0L }
                                ?: _currentSong.value?.durationMs?.takeIf { it > 0L } ?: 0L
                        } else {
                            _currentSong.value?.durationMs?.takeIf { it > 0L } ?: 0L
                        }
                        _durationMs.value = recoveredProgress?.durationMs
                            ?: p.duration.takeIf { it > 0L }
                            ?: fallbackDuration
                        if (lazyOnlineQueueIndex == null || fusionAdvanced) persistCurrentQueue(_positionMs.value)
                        // 记录最近播放
                        queueSongs.getOrNull(currentQueueIndex())?.let { song ->
                            if (song.isLocal && song.stableKey == mediaItem?.mediaId) scope.launch {
                                recentDao.upsert(
                                    RecentPlayEntity(song.id, System.currentTimeMillis())
                                )
                            }
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playerInstance !== p) return
                        if (qualityMediaItemMutationDepth > 0) return
                        Log.d(TAG, "playbackState=$playbackState error=${p.playerError}")
                        when (playbackState) {
                            Player.STATE_READY -> {
                                if (!matchesCurrentMedia()) return
                                playbackFailureNotices.clear()
                                // Only the selected occurrence can reset its expired-URL retry budget.
                                onlineRefreshAttemptKey = null
                                onlineRefreshAttemptCount = 0
                                consecutiveLocalErrorSkips = 0
                                updateCurrentSong()
                                val reseeked = enforcePendingResumeSeekOnReady(p)
                                val readyDuration = p.duration.takeIf { it > 0L }
                                    ?: _durationMs.value.takeIf { it > 0L }
                                    ?: _currentSong.value?.durationMs?.takeIf { it > 0L }
                                    ?: 0L
                                if (reseeked) {
                                    _durationMs.value = readyDuration
                                } else if (!publishRecoveryReadyProgress(p)) {
                                    _durationMs.value = readyDuration
                                }
                                _isPlaying.value = p.isPlaying && !audioFadeController.isFadingOutToPause
                            }
                            Player.STATE_ENDED -> {
                                val currentSongSnapshot = _currentSong.value
                                val endedPosMs = maxOf(p.currentPosition.coerceAtLeast(0L), _positionMs.value)
                                val endedMediaDurationMs = p.duration.coerceAtLeast(0L)
                                val priorPrematureCount = if (prematureEndRecoveryKey == currentSongSnapshot?.stableKey) {
                                    prematureEndRecoveryCount
                                } else {
                                    0
                                }
                                if (currentSongSnapshot != null && isPrematureOnlineTrackEnd(
                                        isLocal = currentSongSnapshot.isLocal,
                                        isTrial = currentSongSnapshot.isTrial,
                                        playWhenReady = p.playWhenReady,
                                        suppressPendingAutoplay = suppressPendingAutoplay,
                                        fadingOutToPause = audioFadeController.isFadingOutToPause,
                                        sleepWaitingForTrackEnd = _sleepTimerState.value.waitingForTrackEnd,
                                        mediaDurationMs = endedMediaDurationMs,
                                        positionMs = endedPosMs,
                                        recoveryAttempts = priorPrematureCount,
                                    )
                                ) {
                                    prematureEndRecoveryKey = currentSongSnapshot.stableKey
                                    prematureEndRecoveryCount = priorPrematureCount + 1
                                    Log.w(
                                        TAG,
                                        "Premature online STATE_ENDED at ${endedPosMs}ms / ${endedMediaDurationMs}ms; refreshing stream (attempt=$prematureEndRecoveryCount)",
                                    )
                                    val notice = playbackFailureNotices.beginRecovery("音频流意外中断，正在续播...")
                                    if (refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = endedPosMs)) {
                                        return
                                    }
                                    playbackFailureNotices.finishRecovery(notice)
                                }
                                endListening(ListeningEndReason.FINISHED)
                                if (_sleepTimerState.value.waitingForTrackEnd) {
                                    // 在线懒队列只有一个 MediaItem，结束时先在这里截断自动续播。
                                    completeSleepTimerStop(p)
                                    sharedAudioFocus.abandonFocus()
                                    return
                                }
                                val lazyIndex = lazyOnlineQueueIndex
                                if (p.playWhenReady && !suppressPendingAutoplay &&
                                    !audioFadeController.isFadingOutToPause && lazyIndex != null &&
                                    _playMode.value != PlayMode.REPEAT_ONE &&
                                    queueSongs.isNotEmpty()
                                ) {
                                    val nextIndex = nextLazyQueueIndex(lazyIndex)
                                    val fallbackFadeIn = if (audioFadeController.enabled && p.volume < 0.95f) {
                                        AUDIO_FADE_FALLBACK_INTRO_MS
                                    } else {
                                        AUDIO_FADE_MANUAL_SWITCH_IN_MS
                                    }
                                    listeningIntent(ListeningEndReason.FINISHED)
                                    playLazyOnlineQueueAt(
                                        nextIndex,
                                        fadeInDurationMs = fallbackFadeIn,
                                        fromAutoAdvance = true,
                                    )
                                } else if (p.playWhenReady && !suppressPendingAutoplay &&
                                    !audioFadeController.isFadingOutToPause &&
                                    _playMode.value == PlayMode.REPEAT_ONE &&
                                    p.mediaItemCount > 0
                                ) {
                                    // Safety net if REPEAT_MODE_ONE ever reached STATE_ENDED.
                                    listeningIntent(ListeningEndReason.FINISHED)
                                    p.seekTo(0L)
                                    startOrResumePlayer(p, prepareIfIdle = true)
                                } else {
                                    recordPauseDiagnostic("state_ended_stop", p)
                                    _isPlaying.value = false
                                    sharedAudioFocus.abandonFocus()
                                }
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (playerInstance !== p || !matchesCurrentMedia()) return
                        emptyTimelineRecoveryProgress = null
                        audioFadeController.cancelAll(p, restoreVolume = true)
                        p.currentMediaItem?.localConfiguration?.customCacheKey?.let { key ->
                            if (isAudioDiskCacheKey(key) && shouldEvictAudioCacheOnPlayerError(error)) {
                                scope.launch { evictNeighborAudioCache(context, key) }
                            }
                        }
                        if (_currentSong.value?.source == MusicSource.QISHUI) {
                            // A failed transport can contain a signed URL. Never print it or its throwable.
                            Log.e(TAG, "Qishui playback failed (${error.errorCodeName})")
                        } else {
                            val msg = buildString {
                                append(error.errorCodeName)
                                error.message?.let { append(": ").append(it) }
                                error.cause?.message?.let { append(" | cause: ").append(it) }
                            }
                            Log.e(TAG, "PlaybackException: $msg", error)
                        }
                        val currentSongSnapshot = _currentSong.value
                        // The watcher owns the next URL refresh and its revocable start.
                        if (interruptionHandler?.isWatching == true && !p.playWhenReady) return
                        // Recover once from hardware offload / AudioTrack / HW codec failures by
                        // disabling offload (and forcing software decoder for codec errors) at the
                        // exact current position instead of aborting playback.
                        if (tryRecoverDecoderOrAudioSinkError(p, currentSongSnapshot, error)) {
                            return
                        }
                        if (currentSongSnapshot?.isLocal == true) {
                            handleLocalPlaybackError(p, currentSongSnapshot, error)
                            return
                        }
                        val failure = when (error.errorCode) {
                            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                                "播放地址暂时不可用，请重试或切换歌曲"
                            else -> "播放暂时中断，请重试或切换歌曲"
                        }
                        val notice = playbackFailureNotices.beginRecovery(failure)
                        _isPlaying.value = false
                        if (!refreshExpiredOnlineUrl(p, notice)) {
                            playbackFailureNotices.finishRecovery(notice)
                            endListening(ListeningEndReason.PLAYBACK_ERROR)
                            sharedAudioFocus.abandonFocus()
                        }
                    }
                })
                if (attachAsPrimary) {
                    attachInterruptionHandler(p)
                }
            }
        return object : PlaybackDeckBundle {
            override val player = created
            override val renderer = checkNotNull(deckRendererRef) { "PreferredAudioRenderer was not created" }
        }
    }

    /** 播放一个队列，从 startIndex 开始；shuffle 非空时先设置随机模式 */
    fun playQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        shuffle: Boolean? = null,
        source: String = "",
        startPositionMs: Long = 0L,
        playlistKey: String? = null,
        orderedHistoryDay: Boolean = false,
        playlistArtworkUrl: String? = null,
        replayDay: LocalDate? = null,
        restoringSavedQueue: Boolean = false,
    ): Boolean {
        val (rows, index) = inAppQueueSelection(songs, startIndex, playlistKey, restoringSavedQueue, ::reportUnavailableSong) ?: return false
        replaceStartupRestoration()
        configureHistoryDayOrder(orderedHistoryDay)
        listeningIntent(ListeningEndReason.REPLACED_INTENT)
        prepareForExplicitPlayback()
        val manualCrossfadeReady = !restoringSavedQueue && handoffCurrentPlayerForManualCrossfade(rows[index])
        if (!manualCrossfadeReady && rows[index].source == MusicSource.QQ) detachCurrentMedia()
        lazyOnlineQueueIndex = null
        onlineShuffleNavigator.clear()
        advanceLazyOnlineQueueRequest()
        playbackFailureNotices.clear()
        if (shuffle != null && !orderedHistoryDay) {
            explicitPlayModeVersion++
            applyPlayMode(
                if (shuffle) PlayMode.SHUFFLE else PlayMode.LIST_LOOP,
                persist = true,
            )
        } else {
            applyPlayMode(_playMode.value, persist = false)
        }
        queueSongs.clear()
        rows.mapTo(queueSongs) { it.restoredQueueMetadata(playlistKey) }
        resetListeningQueue(restoringPlaylist = playlistKey)
        _queueSource.value = source
        _queuePlaylistKey.value = playlistKey
        _historyReplayDay.value = replayDay
        queuePlaylistArtworkUrl = playlistArtworkUrl?.takeIf { playlistKey != null && it.isNotBlank() }
        queueRecentAccountOwner = recentAccountOwner(rows[index])
        // Online metadata has no file URI until resolved. Keep the complete logical queue,
        // but only send the selected playable item to Media3 (also handles mixed queues).
        if (rows.any { !it.isLocal }) {
            lazyOnlineQueueIndex = index
            _queue.value = queueSongs.toList()
            resetOnlineShuffleNavigation()
            playLazyOnlineQueueAt(index, startPositionMs)
            return true
        }
        val items = rows.toQueueMediaItems()
        Log.d(TAG, "playQueue: ${items.size} items, start=$index, pos=$startPositionMs, uri=${items.getOrNull(index)?.localConfiguration?.uri}")
        audioFadeController.armTimelineFadeIn(
            player, AUDIO_FADE_MANUAL_SWITCH_IN_MS, continueManualOverlap = manualCrossfadeReady,
        )
        preservedTransitionPositionMs = startPositionMs
        player.setMediaItems(items, index, startPositionMs)
        player.prepare()
        startOrResumePlayer(player, prepareIfIdle = false, forceFocusRequest = true)
        startPendingFadeIfCurrent(player)
        updateCurrentSong()
        _queue.value = rows
        // 本地与在线队列都持久化；在线播放 URL 会剥离，恢复时重新按账号权益解析。
        val orderedDaySnapshot = historyDayOriginalPlayMode != null
        val queueSnapshot = rows.toList()
        val ids = queueSnapshot.map(Song::id)
        val accountOwner = verifiedQueueRecentOwner(queueSnapshot, ids)
        checkpointWriter.enqueue {
            playbackSessionRepository.saveQueue(queueSnapshot, index, source, startPositionMs,
                playlistKey, orderedDaySnapshot, accountOwner, replayEpochDay = replayDay?.toEpochDay())
            playbackSessionRepository.recordSession(
                RecentSession(
                    source = source,
                    songIds = ids,
                    index = index,
                    positionMs = startPositionMs,
                    playedAt = System.currentTimeMillis(),
                    songs = queueSnapshot.map { it.copy(remoteStreamUrl = null) },
                    playlistKey = playlistKey,
                    playlistArtworkUrl = playlistArtworkUrl?.takeIf { playlistKey != null && it.isNotBlank() },
                    accountOwner = accountOwner,
                )
            )
        }
        startPlaybackService()
        return true
    }

    /**
     * 把已解析歌曲设为下一首。队列内同一首歌只保留一份：已有条目会移动到当前歌后，
     * 目标若正是当前歌曲则保留当前条目并清除其余副本。
     */
    fun playNext(song: Song) {
        if (rejectQishuiPlayback(song)) return
        if (deferStartupAction(startsPlayback = false) { playNext(song) }) return
        placeNext(song, PlayNextQueueIdentities(queueSongs, listOf(song)))
    }

    private fun placeNext(song: Song, identities: PlayNextQueueIdentities) {
        cancelFusion(realign = true)
        historyPlaybackIntentEpoch++
        val currentIndex = currentQueueIndex()
        val plan = planPlayNextQueueMutation(queueSongs, currentIndex, song, identities)
        if (plan.insertionIndex != null || plan.removalIndexesDescending.isNotEmpty()) qqVipAdvance?.cancel()
        if (!song.isLocal && lazyOnlineQueueIndex == null) {
            // Keep the native current item and its clock. Any online row added to a local queue
            // must obtain its own fresh URL/grant on arrival instead of expiring in a native timeline.
            val active = playerInstance
            lazyOnlineQueueIndex = currentIndex.coerceAtLeast(0)
            if (active != null && currentIndex in 0 until active.mediaItemCount) {
                if (currentIndex + 1 < active.mediaItemCount) active.removeMediaItems(currentIndex + 1, active.mediaItemCount)
                if (currentIndex > 0) active.removeMediaItems(0, currentIndex)
                active.repeatMode = if (_playMode.value == PlayMode.REPEAT_ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            }
        }
        val editingQq = song.source == MusicSource.QQ || queueSongs.getOrNull(currentIndex)?.source == MusicSource.QQ
        val pendingPosition = if (_onlineTransitionPending.value || pendingQueueResolution?.isActive == true) {
            _positionMs.value
        } else null
        if (plan.currentIsTarget && plan.removalIndexesDescending.isEmpty()) {
            if (!suppressPlayNextCheckpoint) persistCurrentQueue(pendingPosition)
            return
        }
        if (lazyOnlineQueueIndex != null) {
            // Row UIDs follow moves. A neighbor insertion must NEVER cancel the currently
            // resolving track switch or URL recovery for ANY source.
            neighborAudioRevision.value++
            cancelQueuePrefetch()
            plan.applyTo(queueSongs, queueItemUids, song.restoredQueueMetadata(), ::nextQueueItemUid)
            val forcedNextIndex = plan.insertionIndex
            val finalCurrentIndex = plan.currentIndexAfterRemoval.coerceIn(0, queueSongs.lastIndex)
            lazyOnlineQueueIndex = finalCurrentIndex
            if (_playMode.value == PlayMode.SHUFFLE && forcedNextIndex != null) {
                onlineShuffleNavigator.forceNext(
                    queueSize = queueSongs.size,
                    currentIndex = finalCurrentIndex,
                    targetIndex = forcedNextIndex,
                )
            } else {
                resetOnlineShuffleNavigation()
            }
            _currentSong.value = queueSongs[finalCurrentIndex]
            _queue.value = queueSongs.toList()
            prefetchNavigationRevision.value++
            if (!suppressPlayNextCheckpoint) persistCurrentQueue(pendingPosition)
            prefetchOnlineQueueAround(finalCurrentIndex)
            publishMiniPlayPause()
            return
        }

        audioFadeController.releasePreArmedIncoming()
        val previousSize = queueSongs.size
        val liveDeck = playerInstance?.takeIf { it.mediaItemCount == previousSize }
        plan.applyTo(queueSongs, queueItemUids, song, ::nextQueueItemUid,
            removeMediaItem = { liveDeck?.removeMediaItem(it) },
            addMediaItem = { liveDeck?.addMediaItem(it, song.toMediaItem(it)) },
        )
        _queue.value = queueSongs.toList()
        updateCurrentSong()
        if (!suppressPlayNextCheckpoint) persistCurrentQueue()
    }

    /** Insert a selected group in playlist order without starting playback. */
    fun playNextBatch(songs: List<Song>) {
        cancelFusion(realign = true)
        if (songs.isEmpty()) return
        songs.firstNotNullOfOrNull { queuePlaybackUnavailableReason(it) }?.let { reason ->
            reportUnavailableSong(reason)
            return
        }
        if (deferStartupAction(startsPlayback = false) { playNextBatch(songs) }) return
        val identities = PlayNextQueueIdentities(queueSongs, songs)
        val ordered = playNextBatchInsertionOrder(identities.distinctTargets(songs), queueSongs.isEmpty())
        val previousSuppression = suppressPlayNextCheckpoint
        var finished = false
        try {
            ordered.forEachIndexed { index, song ->
                // Keep each existing queue/Media3 mutation and shuffle decision in order; one
                // final checkpoint is sufficient for this single synchronous user action.
                suppressPlayNextCheckpoint = previousSuppression || index != ordered.lastIndex
                placeNext(song, identities)
            }
            finished = true
        } finally {
            suppressPlayNextCheckpoint = previousSuppression
            // If an exception interrupted the batch, retain the actual partially changed queue.
            if (!finished && !previousSuppression) persistCurrentQueue()
        }
    }

    /** A history URL may publish only while the captured player intent remains current. */
    fun captureHistoryPlaybackGuard(): HistoryPlaybackGuard = HistoryPlaybackGuard(
        historyPlaybackIntentEpoch, lazyOnlineQueueRequest, listeningGeneration,
        hasCurrentQueue = queueSongs.isNotEmpty() && currentQueueIndex() in queueSongs.indices,
        currentStableKey = _currentSong.value?.stableKey,
    )

    fun isHistoryPlaybackGuardCurrent(guard: HistoryPlaybackGuard): Boolean =
        guard.intentEpoch == historyPlaybackIntentEpoch && guard.queueRequest == lazyOnlineQueueRequest &&
            guard.listeningGeneration == listeningGeneration

    /** Reuse the exact queue item; a previously absent song is inserted after the current item. */
    fun playHistorySongIfCurrent(guard: HistoryPlaybackGuard, song: Song): Boolean {
        if (!isHistoryPlaybackGuardCurrent(guard)) return false
        val orderedDay = historyDayOriginalPlayMode != null
        val replayDay = _historyReplayDay.value
        if (song.source == MusicSource.QQ) {
            val ids = song.qqSongIdentifiers()
            if (ids.id == null && ids.mid == null) return false
        }
        val plan = planHistorySingleReplay(queueSongs, currentQueueIndex(), song)
        val source = _queueSource.value.ifBlank { "历史回听" }
        return if (plan.songs.any { !it.isLocal }) {
            playOnlineQueue(plan.songs, plan.startIndex, song, source, playlistKey = _queuePlaylistKey.value,
                orderedHistoryDay = orderedDay, playlistArtworkUrl = queuePlaylistArtworkUrl, replayDay = replayDay)
        } else {
            playQueue(plan.songs, plan.startIndex, source = source, playlistKey = _queuePlaylistKey.value,
                orderedHistoryDay = orderedDay, playlistArtworkUrl = queuePlaylistArtworkUrl, replayDay = replayDay)
        }
    }

    /** Inserting next keeps native audio and the current position untouched. */
    fun enqueueHistoryNextIfCurrent(guard: HistoryPlaybackGuard, song: Song): Boolean {
        if (!isHistoryPlaybackGuardCurrent(guard)) return false
        if (queueSongs.isEmpty() || currentQueueIndex() !in queueSongs.indices || rejectQishuiPlayback(song)) return false
        playNext(song)
        return true
    }

    /** Caller must obtain the user's explicit day-queue replacement confirmation first. */
    fun playHistoryDayIfCurrent(guard: HistoryPlaybackGuard, songs: List<Song>, date: LocalDate): Boolean {
        if (!isHistoryPlaybackGuardCurrent(guard) || songs.isEmpty() || songs.size > HistoryReplayEngine.MAX_DAY_QUEUE_ITEMS) return false
        val source = historyReplayDayQueueSource(date)
        if (songs.any { !it.isLocal }) return playOnlineQueue(songs, 0, songs.first(), source, orderedHistoryDay = true, replayDay = date)
        return playQueue(songs, source = source, orderedHistoryDay = true, replayDay = date)
    }

    private fun persistCurrentQueue(
        positionOverride: Long? = null,
        writeOnlineQueue: (suspend (PlaybackSessionRepository.Session, () -> RecentSession) -> Unit)? = null,
    ): Deferred<Unit>? {
        if (queueSongs.isEmpty()) return null
        val index = currentQueueIndex().coerceIn(0, queueSongs.lastIndex)
        val selectedPlayer = playerInstance?.takeIf { primaryPlayback.matches(queueSongs[index], queueItemUidAt(index)) }
        val position = positionOverride ?: effectiveSavedPositionMs(selectedPlayer)
        val source = _queueSource.value
        val playlistKey = _queuePlaylistKey.value
        val playlistArtworkUrl = queuePlaylistArtworkUrl
        val snapshot = queueSongs.toList()
        val media = selectedPlayer?.takeIf { it.playWhenReady }?.currentMediaItem
        val conflicting = queueItemUids.getOrNull(index)?.let(conflictingQishuiItemUids::contains) == true
        val recordRecent = canRecordRecentQueueSelection(snapshot[index], conflicting,
            media?.mediaId, media?.mediaMetadata?.extras?.getString(SYSTEM_FAVORITE_ROW_KEY))
        val ids = snapshot.map(Song::id)
        val accountOwner = verifiedQueueRecentOwner(snapshot, ids)
        val orderedDaySnapshot = historyDayOriginalPlayMode != null
        val replayEpochDay = _historyReplayDay.value?.toEpochDay()
        return checkpointWriter.enqueue {
            val recent = {
                RecentSession(
                    source = source,
                    songIds = ids,
                    index = index,
                    positionMs = position,
                    playedAt = System.currentTimeMillis(),
                    songs = snapshot.map { it.copy(remoteStreamUrl = null) },
                    playlistKey = playlistKey,
                    playlistArtworkUrl = playlistArtworkUrl,
                    accountOwner = accountOwner,
                )
            }
            if (writeOnlineQueue != null && recordRecent) {
                writeOnlineQueue(PlaybackSessionRepository.Session(ids, index, source, position, snapshot,
                    playlistKey, orderedDaySnapshot, accountOwner, replayEpochDay), recent)
            } else {
                playbackSessionRepository.saveQueue(snapshot, index, source, position, playlistKey, orderedDaySnapshot,
                    accountOwner, replayEpochDay = replayEpochDay)
                if (recordRecent) playbackSessionRepository.recordSession(recent())
            }
        }
    }

    /** 把当前播放的歌曲从队列移除（随后自动接着播下一首） */
    fun removeCurrentSong() {
        removeAt(currentQueueIndex())
    }

    /** 移除队列中指定位置的歌曲 */
    fun removeAt(index: Int) {
        cancelFusion(realign = true)
        if (deferStartupAction(startsPlayback = false) { removeAt(index) }) return
        if (index < 0 || index >= queueSongs.size) return
        qqVipAdvance?.cancel()
        historyPlaybackIntentEpoch++
        if (index == currentQueueIndex()) {
            interruptionHandler?.cancelResume()
            cancelPrewarmOnlineUrl()
            listeningIntent(if (queueSongs.size == 1) ListeningEndReason.STOP else ListeningEndReason.REPLACED_INTENT)
        }
        queueItemUids.getOrNull(index)?.let { uid ->
            prewarmedOnlineUrls.remove(uid)
            neighborAudioResolutions.remove(uid)
            queueUrlResolvedAtMs.remove(uid)
        }
        audioFadeController.releasePreArmedIncoming()
        val restoredIndex = lazyOnlineQueueIndex
        if (restoredIndex != null) {
            val start = if (suppressPendingAutoplay || audioFadeController.isFadingOutToPause) null
            else primaryPlayback.replacementStart(livePlayback = playerInstance?.playWhenReady == true)
            val removedUid = queueItemUidAt(index)
            queueSongs.removeAt(index)
            conflictingQishuiItemUids.remove(queueItemUids.removeAt(index))
            if (queueSongs.isEmpty()) {
                suppressPendingAutoplay = true
                interruptionHandler?.cancelResume()
                startupActions.cancelPendingPlayback()
                advanceLazyOnlineQueueRequest(clearQueue = true)
                emptyTimelineResumeJob?.cancel()
                emptyTimelineResumeJob = null
                pendingSeekPositionMs = null
                preservedTransitionPositionMs = null
                audioFadeController.cancelAll(playerInstance, restoreVolume = true)
                lazyOnlineQueueIndex = null
                firstOnlineQueuePrefetchUid = null
                onlineShuffleNavigator.clear()
                _currentSong.value = null
                _positionMs.value = 0L
                _durationMs.value = 0L
                publishMiniPlayPause()
            } else {
                val nextIndex = when {
                    index < restoredIndex -> restoredIndex - 1
                    index == restoredIndex -> index.coerceAtMost(queueSongs.lastIndex)
                    else -> restoredIndex
                }
                lazyOnlineQueueIndex = nextIndex
                resetOnlineShuffleNavigation()
                if (index == restoredIndex) playLazyOnlineQueueAt(nextIndex, start = start, removedUid = removedUid)
                else _currentSong.value = queueSongs[nextIndex]
            }
            _queue.value = queueSongs.toList()
            persistCurrentQueue()
            return
        }
        val previousSize = queueSongs.size
        val removingActive = index == currentQueueIndex()
        queueSongs.removeAt(index)
        conflictingQishuiItemUids.remove(queueItemUids.removeAt(index))
        if (queueSongs.isEmpty()) {
            suppressPendingAutoplay = true
            interruptionHandler?.cancelResume()
            startupActions.cancelPendingPlayback()
            advanceLazyOnlineQueueRequest(clearQueue = true)
            emptyTimelineResumeJob?.cancel()
            emptyTimelineResumeJob = null
            _positionMs.value = 0L
            _durationMs.value = 0L
        }
        if (queueSongs.isEmpty() || removingActive) {
            audioFadeController.cancelAll(playerInstance, restoreVolume = true)
        }
        playerInstance?.takeIf { it.mediaItemCount == previousSize }?.removeMediaItem(index)
        _queue.value = queueSongs.toList()
        updateCurrentSong()
    }

    /** 把队列中 fromIndex 的歌曲移动到 toIndex（拖动排序用） */
    fun moveItem(fromIndex: Int, toIndex: Int) {
        cancelFusion(realign = true)
        if (deferStartupAction(startsPlayback = false) { moveItem(fromIndex, toIndex) }) return
        historyPlaybackIntentEpoch++
        if (fromIndex !in queueSongs.indices || toIndex !in queueSongs.indices || fromIndex == toIndex) return
        qqVipAdvance?.cancel()
        audioFadeController.releasePreArmedIncoming()
        val restoredIndex = lazyOnlineQueueIndex
        if (restoredIndex == null) {
            playerInstance?.takeIf { it.mediaItemCount == queueSongs.size }?.moveMediaItem(fromIndex, toIndex)
        }
        val song = queueSongs.removeAt(fromIndex)
        val uid = queueItemUids.removeAt(fromIndex)
        queueSongs.add(toIndex, song)
        queueItemUids.add(toIndex, uid)
        if (restoredIndex != null) {
            lazyOnlineQueueIndex = when {
                restoredIndex == fromIndex -> toIndex
                fromIndex < restoredIndex && toIndex >= restoredIndex -> restoredIndex - 1
                fromIndex > restoredIndex && toIndex <= restoredIndex -> restoredIndex + 1
                else -> restoredIndex
            }
            resetOnlineShuffleNavigation()
        }
        _queue.value = queueSongs.toList()
        updateCurrentSong()
    }

    internal fun togglePlayAt(index: Int) {
        if (index !in queueSongs.indices) return
        if (index == currentQueueIndex() && miniPlayPauseShowsPause.value) pausePlayback() else playAt(index)
    }

    /** 跳转到队列中的指定位置并播放 */
    fun playAt(index: Int) {
        cancelFusion()
        if (deferStartupAction { playAt(index) }) return
        val selected = queueSongs.getOrNull(index) ?: return
        if (rejectQishuiPlayback(selected, index)) return
        listeningIntent(if (index == currentQueueIndex()) ListeningEndReason.EXPLICIT_REPLAY else ListeningEndReason.REPLACED_INTENT)
        prepareForExplicitPlayback()
        playbackFailureNotices.clear()
        val lazyIndex = lazyOnlineQueueIndex
        if (lazyIndex != null) {
            if (_playMode.value == PlayMode.SHUFFLE) {
                onlineShuffleNavigator.select(queueSongs.size, lazyIndex, index)
            }
            playLazyOnlineQueueAt(index)
            return
        }
        val activePlayer = player
        if (activePlayer.mediaItemCount == 0 && queueSongs.isNotEmpty()) {
            audioFadeController.cancelAll(activePlayer, restoreVolume = false)
            audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
            activePlayer.setMediaItems(queueSongs.toQueueMediaItems(), index, 0L)
            applyPlayMode(_playMode.value, persist = false)
            activePlayer.prepare()
            startOrResumePlayer(activePlayer, prepareIfIdle = false, forceFocusRequest = true)
            startPendingFadeIfCurrent(activePlayer)
        } else if (index != currentQueueIndex() && activePlayer.mediaItemCount > 0 && handoffCurrentPlayerForManualCrossfade(selected)) {
            val items = List(activePlayer.mediaItemCount) { activePlayer.getMediaItemAt(it) }
            val shuffleCopy = activePlayer.shuffleModeEnabled
            val repeatCopy = activePlayer.repeatMode
            val incoming = player
            incoming.volume = 0f
            incoming.setMediaItems(items, index, 0L)
            incoming.shuffleModeEnabled = shuffleCopy
            incoming.repeatMode = repeatCopy
            incoming.prepare()
            startOrResumePlayer(incoming, prepareIfIdle = false, forceFocusRequest = true)
        } else {
            audioFadeController.cancelAll(activePlayer, restoreVolume = false)
            audioFadeController.armFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
            activePlayer.seekTo(index, 0L)
            startOrResumePlayer(activePlayer, prepareIfIdle = true, forceFocusRequest = true)
            startPendingFadeIfCurrent(activePlayer)
        }
        updateCurrentSong()
        _positionMs.value = 0L
        startPlaybackService()
    }

    /** Refresh restored metadata without changing a stream or recording a new recent play. */
    suspend fun refreshCurrentPlaybackAvailability() = qualitySwitchMutex.withLock {
        val index = currentQueueIndex()
        val snapshot = queueSongs.getOrNull(index) ?: return@withLock
        if (snapshot.source != MusicSource.NETEASE) return@withLock
        val observed = remoteMusicRepository.refreshPlaybackAvailability(snapshot)
        val latest = queueSongs.getOrNull(index) ?: return@withLock
        if (currentQueueIndex() != index || latest.stableKey != snapshot.stableKey ||
            _currentSong.value?.stableKey != snapshot.stableKey) return@withLock
        val annotated = latest.withNeteaseAvailabilityFrom(observed)
        if (annotated != latest) {
            queueSongs[index] = annotated
            _queue.value = queueSongs.toList()
            _currentSong.value = annotated
            val queueSnapshot = queueSongs.toList()
            checkpointWriter.enqueue { playbackSessionRepository.saveQueueMetadata(queueSnapshot) }
        }
    }

    /** Exact quality switch preserves queue, progress and paused/playing state. */
    suspend fun changePlaybackQuality(
        source: MusicSource,
        requested: PlaybackQuality,
    ): String? = qualitySwitchMutex.withLock {
        changingQualityFor = source
        try {
            changePlaybackQualityLocked(source, requested)
        } finally {
            changingQualityFor = null
        }
    }

    private suspend fun changePlaybackQualityLocked(source: MusicSource, requested: PlaybackQuality): String? {
        if (!source.supportsPlaybackQuality()) return "当前音源暂不支持切换音质"

        val normalized = normalizePlaybackQuality(source, requested)
        val currentIndex = currentQueueIndex()
        val current = queueSongs.getOrNull(currentIndex) ?: _currentSong.value
        val switchingCurrent = current?.source == source && currentIndex in queueSongs.indices
        if (switchingCurrent) unavailableQueueRow(requireNotNull(current), currentIndex)?.let { return it }

        invalidateMediaTools(setOf(source))
        // 没有正在播放该平台歌曲时，只更新下一次播放使用的默认档位。先持久化，成功后
        // 才清理旧 URL；持久化失败时队列和内存偏好都保持原状。
        if (!switchingCurrent) {
            try {
                settingsRepository.setPlaybackQuality(source, normalized)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                return "${source.displayName}音质设置保存失败，请稍后重试"
            }
            invalidateMediaTools(setOf(source))
            _playbackQualityPreferences.value = _playbackQualityPreferences.value + (source to normalized)
            onlineRefreshAttemptKey = null
            queueSongs.indices.forEach { index ->
                if (queueSongs[index].source == source) {
                    queueSongs[index] = queueSongs[index].withoutResolvedPlaybackQuality()
                    queueItemUids.getOrNull(index)?.let(queueUrlResolvedAtMs::remove)
                }
            }
            _queue.value = queueSongs.toList()
            persistCurrentQueue()
            publishMiniPlayPause()
            return null
        }
        val currentSongToSwitch = requireNotNull(current)
        val pendingStart = primaryPlayback.pendingStart?.takeUnless {
            suppressPendingAutoplay || audioFadeController.isFadingOutToPause ||
                (interruptionHandler?.isWatching == true && it.interruptionCheck == null)
        }
        val switchIntent = sharedAudioFocus.qualitySwitchIntent(pendingStart)

        // Cancel stale prefetch work, but do not mutate any queue entry until an exact URL is
        // resolved and the preference has been persisted successfully.
        val qualityRequest = advanceLazyOnlineQueueRequest(pendingStart = pendingStart)
        publishMiniPlayPause()
        val originalStableKey = currentSongToSwitch.stableKey
        val targetUid = queueItemUids[currentIndex]
        val qqAccount = qqPlaybackAccountRevision
        fun targetIsStillCurrent(): Boolean =
            primaryPlayback.ownsQualitySwitch(qualityRequest) &&
                (source != MusicSource.QQ || qqAccount == qqPlaybackAccountRevision) &&
                currentQueueItemIndex(queueItemUids, currentQueueIndex(), targetUid) == currentIndex &&
                queueSongs.getOrNull(currentIndex)?.stableKey == originalStableKey &&
                _currentSong.value?.stableKey == originalStableKey

        _qualitySwitching.value = true
        return try {
            val resolution = remoteMusicRepository.resolvePlayback(
                currentSongToSwitch.withoutResolvedPlaybackQuality(),
                normalized,
            )
            val superseded = "播放请求已变更，本次未更改音质"
            if (!targetIsStillCurrent()) return superseded
            val playable = resolution.song?.let {
                if (source == MusicSource.QQ) {
                    authorizedQqQueueSong(currentSongToSwitch, it, queueSongs, qqAccount, qqPlaybackAccountRevision)
                } else it
            } ?: run {
                resolution.observedSong?.takeIf {
                    source != MusicSource.QQ || resolvedQueueSong(currentSongToSwitch, it, queueSongs) != null
                }?.let { currentSongToSwitch.qualitySwitchObservation(it, ::targetIsStillCurrent) }?.let { annotated ->
                    queueSongs[currentIndex] = annotated
                    _queue.value = queueSongs.toList()
                    _currentSong.value = annotated
                    persistCurrentQueue()
                }
                return resolution.message
                    ?: "${source.displayName}暂时无法提供所选音质"
            }
            val resolved = playable.resolvedPlaybackQuality
            if (resolved != normalized || playable.isTrial) {
                return "${source.displayName}未返回所选" +
                    playbackQualityLongLabel(source, normalized) + "，未更改音质"
            }
            val previousQuality = try {
                settingsRepository.playbackQuality(source).first()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                return "${source.displayName}音质设置读取失败，请稍后重试"
            }
            val switchedCacheKey = readNeighborAudioAuthority(playable, qualityOverride = normalized)
                ?.let { neighborAudioKey(playable, it) }
            fun replaceMedia(): Boolean {
                val shownPosition = _positionMs.value
                val activePlayer = player
                val resumeAt = if (matchesCurrentMedia() &&
                    activePlayer.playbackState != Player.STATE_IDLE) {
                    activePlayer.currentPosition
                } else shownPosition
                val resumePosition = resumeAt.coerceAtLeast(0L)
                val mediaIndex = if (lazyOnlineQueueIndex != null) 0 else currentIndex
                val listeningBefore = captureListeningState()
                val listeningTime = listeningClock.now()
                listeningSemanticPending = true
                audioFadeController.cancelAll(activePlayer, restoreVolume = true)
                fun install(resource: Song) {
                    val cacheKey = switchedCacheKey.takeIf { resource === playable }
                    _positionMs.value = resumePosition
                    if (resource === currentSongToSwitch && !resource.isLocal && resource.remoteStreamUrl.isNullOrBlank()) {
                        // An unresolved original row has no playable resource to roll back to.
                        detachCurrentMedia()
                        return
                    }
                    if (lazyOnlineQueueIndex != null) {
                        activePlayer.setMediaItem(resource.toMediaItem(currentIndex, cacheKey), resumePosition)
                    } else if (mediaIndex >= activePlayer.mediaItemCount) {
                        activePlayer.setMediaItems(queueSongs.mapIndexed { index, song ->
                            if (index == currentIndex) resource.toMediaItem(index, cacheKey) else song.toMediaItem(index)
                        }, mediaIndex, resumePosition)
                    } else {
                        activePlayer.replaceMediaItem(mediaIndex, resource.toMediaItem(currentIndex, cacheKey))
                        activePlayer.seekTo(mediaIndex, resumePosition)
                    }
                    activePlayer.repeatMode = when {
                        _playMode.value == PlayMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
                        lazyOnlineQueueIndex != null -> Player.REPEAT_MODE_OFF
                        else -> Player.REPEAT_MODE_ALL
                    }
                }
                val switched = try {
                    mutateQualityMediaItem {
                        switchIntent.replaceOrRestore(
                            activePlayer, playable, currentSongToSwitch, ::install,
                            isCurrent = { targetIsStillCurrent() && playerInstance === activePlayer },
                            blocked = {
                                suppressPendingAutoplay ||
                                    audioFadeController.isFadingOutToPause ||
                                    (interruptionHandler?.isWatching == true && pendingStart?.interruptionCheck == null &&
                                        !activePlayer.playWhenReady)
                            },
                            start = {
                                startOrResumePlayer(activePlayer, prepareIfIdle = false,
                                    stillAuthorized = pendingStart?.let { it::isAuthorized }).also { started ->
                                    if (started) startPlaybackService()
                                }
                            },
                        )
                    }
                } catch (restoreError: Throwable) {
                    if (restoreError is CancellationException) throw restoreError
                    Log.e(TAG, "Failed to restore MediaItem after quality switch error", restoreError)
                    false
                }
                if (!targetIsStillCurrent() || playerInstance !== activePlayer) return false
                _isPlaying.value = activePlayer.isPlaying || activePlayer.playWhenReady
                publishMiniPlayPause(activePlayer)
                if (!switched || !targetIsStillCurrent()) return false

                // Commit observable state only after every fallible step above has succeeded.
                invalidateMediaTools(setOf(source))
                queueSongs.indices.forEach { index ->
                    if (queueSongs[index].source == source && index != currentIndex) {
                        queueSongs[index] = queueSongs[index].withoutResolvedPlaybackQuality()
                        queueItemUids.getOrNull(index)?.let(queueUrlResolvedAtMs::remove)
                    }
                }
                queueSongs[currentIndex] = playable
                markQueueUrlResolved(queueItemUids.getOrNull(currentIndex), playable)
                _queue.value = queueSongs.toList()
                _currentSong.value = playable
                resourceListeningBoundary(listeningBefore, listeningTime)
                _durationMs.value = playable.durationMs.coerceAtLeast(0L)
                _playbackQualityPreferences.value = _playbackQualityPreferences.value + (source to normalized)
                onlineRefreshAttemptKey = null
                persistCurrentQueue()
                if (lazyOnlineQueueIndex != null) prefetchOnlineQueueAround(currentIndex)
                return true
            }

            val result = qualityPreferenceCommit.commit(
                isCurrent = ::targetIsStillCurrent,
                save = {
                    try {
                        settingsRepository.setPlaybackQuality(source, normalized)
                        true
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        false
                    }
                },
                restore = {
                    try {
                        settingsRepository.setPlaybackQuality(source, previousQuality)
                    } catch (error: Throwable) {
                        if (error is CancellationException) throw error
                        Log.e(TAG, "Failed to roll back playback quality preference", error)
                    }
                },
                replaceMedia = ::replaceMedia,
            )
            when (result) {
                QualityPreferenceCommit.Result.SUPERSEDED -> return superseded
                QualityPreferenceCommit.Result.SAVE_FAILED -> return "${source.displayName}音质设置保存失败，请稍后重试"
                QualityPreferenceCommit.Result.MEDIA_FAILED -> return "音质切换失败，已保留原播放状态"
                QualityPreferenceCommit.Result.APPLIED -> null
            }
        } finally {
            if (primaryPlayback.finishQualitySwitch(qualityRequest, switchIntent) && pendingStart != null) {
                _onlineTransitionPending.value = false
                miniReplacementRequest = null
                publishMiniPlayPause()
            }
            _qualitySwitching.value = false
        }
    }

    private inline fun <T> mutateQualityMediaItem(block: () -> T): T {
        qualityMediaItemMutationDepth++
        return try { block() } finally { qualityMediaItemMutationDepth-- }
    }

    /** 播放模式轮换：列表循环 → 随机播放 → 单曲循环 */
    fun cyclePlayMode() {
        historyPlaybackIntentEpoch++
        explicitPlayModeVersion++
        historyDayOriginalPlayMode = null
        applyPlayMode(nextPlayMode(_playMode.value), persist = true)
        persistCurrentQueue()
    }

    private fun configureHistoryDayOrder(enabled: Boolean) {
        if (enabled) {
            if (historyDayOriginalPlayMode == null) historyDayOriginalPlayMode = _playMode.value
            applyPlayMode(PlayMode.LIST_LOOP, persist = false)
        } else restoreHistoryDayPlayMode()
    }

    private fun restoreHistoryDayPlayMode() {
        val original = historyDayOriginalPlayMode ?: return
        historyDayOriginalPlayMode = null
        applyPlayMode(original, persist = false)
    }

    private fun applyPlayMode(mode: PlayMode, persist: Boolean) {
        if (mode != _playMode.value) cancelFusion(realign = true)
        if (mode != _playMode.value) qqVipAdvance?.cancel()
        _playMode.value = mode
        when (mode) {
            PlayMode.LIST_LOOP -> {
                player.shuffleModeEnabled = false
                player.repeatMode = if (lazyOnlineQueueIndex == null) {
                    Player.REPEAT_MODE_ALL
                } else {
                    Player.REPEAT_MODE_OFF
                }
            }
            PlayMode.SHUFFLE -> {
                player.shuffleModeEnabled = true
                player.repeatMode = if (lazyOnlineQueueIndex == null) {
                    Player.REPEAT_MODE_ALL
                } else {
                    Player.REPEAT_MODE_OFF
                }
            }
            PlayMode.REPEAT_ONE -> {
                player.shuffleModeEnabled = false
                player.repeatMode = Player.REPEAT_MODE_ONE
            }
        }
        _shuffleEnabled.value = player.shuffleModeEnabled
        _repeatMode.value = player.repeatMode
        resetOnlineShuffleNavigation()
        if (persist) {
            scope.launch { settingsRepository.setPlayModeName(mode.name) }
        }
    }

    fun togglePlay() {
        if (deferStartupAction(action = ::togglePlay)) return
        playbackFailureNotices.clear()
        val activePlayer = player
        if (audioFadeController.isFadingOutToPause) {
            resumePlayback()
            return
        }
        if (miniPlayPauseShowsPause.value || activePlayer.isPlaying || _isPlaying.value || emptyTimelineResumeJob?.isActive == true) {
            pausePlayback()
        } else {
            resumePlayback()
        }
    }

    internal fun toggleMiniPlayback() {
        if (deferStartupAction(action = ::toggleMiniPlayback)) return
        if (miniPlayPauseShowsPause.value) pausePlayback() else resumePlayback()
    }

    /** Explicit pauses must cancel recovery even when focus has already paused ExoPlayer. */
    fun pausePlayback() = pausePlaybackInternal(immediate = false)

    private fun pausePlaybackInternal(immediate: Boolean) {
        playbackFailureNotices.dismiss()
        startupActions.cancelPendingPlayback()
        interruptionHandler?.cancelResume()
        sharedAudioFocus.cancelPendingResume()
        pausedByAudioFocusLoss = false
        suppressPendingAutoplay = true
        recordPauseDiagnostic(if (immediate) "stop_playback" else "user_pause", playerInstance)
        _onlineTransitionPending.value = false
        // Cancel pending autoplay and URL recovery while the existing same-queue cache can finish.
        advanceLazyOnlineQueueRequest(invalidateNeighborAudio = false)
        emptyTimelineResumeJob?.cancel()
        emptyTimelineResumeJob = null
        recordPausedTimestamp()
        _isPlaying.value = false
        val active = playerInstance
        if (!immediate && active != null && (active.isPlaying || audioFadeController.isOverlapCrossfadeActive) && audioFadeController.enabled) {
            if (audioFadeController.pauseActiveCrossfade(active) {
                    if (playerInstance === active && active.mediaItemCount > 0) {
                        syncUiPositionIfSafe(active)
                    }
                    if (suppressPendingAutoplay) sharedAudioFocus.abandonFocus()
                }
            ) {
                if (active.mediaItemCount > 0) syncUiPositionIfSafe(active)
            } else {
                audioFadeController.fadeOutAndThen(active, AUDIO_FADE_PAUSE_MS, forPause = true) {
                    if (playerInstance === active) {
                        active.pause()
                        if (active.mediaItemCount > 0) syncUiPositionIfSafe(active)
                    }
                    if (suppressPendingAutoplay) sharedAudioFocus.abandonFocus()
                }
            }
        } else {
            audioFadeController.cancelAll(active, restoreVolume = true)
            active?.let {
                it.pause()
                if (it.mediaItemCount > 0) syncUiPositionIfSafe(it)
            }
            sharedAudioFocus.abandonFocus()
        }
        publishMiniPlayPause()
    }

    fun stopPlayback() {
        cancelFusion()
        endListening(ListeningEndReason.STOP)
        neighborAudioRevision.value++
        pausePlaybackInternal(immediate = true)
        playerInstance?.stop()
        sharedAudioFocus.abandonFocus()
    }

    fun resumePlayback() {
        if (deferStartupAction(action = ::resumePlayback)) return
        if (_currentSong.value?.let { rejectQishuiPlayback(it, currentQueueIndex()) } == true) return
        playbackFailureNotices.clear()
        // Explicit user Play always unlocks expired-URL recovery even if an earlier automatic attempt ran.
        onlineRefreshAttemptKey = null
        onlineRefreshAttemptCount = 0
        stallWatchRecoveryAttempts = 0
        consecutiveLocalErrorSkips = 0
        prematureEndRecoveryKey = null
        prematureEndRecoveryCount = 0
        val pausedDurationMs = if (lastPausedAtElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - lastPausedAtElapsedMs).coerceAtLeast(0L)
        } else 0L
        lastManualResumeAtElapsedMs = SystemClock.elapsedRealtime()
        neighborAudioBufferCheck?.invoke()
        if (pausedDurationMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS) {
            scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
        }
        val activePlayer = player
        prepareForExplicitPlayback()
        val index = currentQueueIndex()
        primaryPlayback.resume(
            queueSongs.getOrNull(index)?.takeIf { it.stableKey == _currentSong.value?.stableKey },
            queueItemUidAt(index),
            rebuild = {
                if (listeningEnded) listeningIntent(ListeningEndReason.EXPLICIT_REPLAY)
                resumeEmptyTimeline(activePlayer)
            },
            resumeInstalled = { resumeInstalledPlayback(activePlayer, pausedDurationMs) },
        )
    }

    private fun resumeInstalledPlayback(activePlayer: ExoPlayer, pausedDurationMs: Long) {
        // If the previous playback ended in error or sat paused long enough for its signed CDN URL
        // or Qishui grant to expire, re-resolve a fresh URL at the saved position before playing.
        val currentSongSnapshot = _currentSong.value
        val curUid = currentQueueIndex().takeIf { it in queueItemUids.indices }?.let { queueItemUids[it] }
        val expiredGrant = currentSongSnapshot?.let { song ->
            song.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
        } == true
        val savedPosition = maxOf(activePlayer.currentPosition.coerceAtLeast(0L), _positionMs.value).coerceAtLeast(0L)
        val knownDuration = activePlayer.duration.takeIf { it > 0L } ?: _durationMs.value.takeIf { it > 0L }
            ?: currentSongSnapshot?.durationMs ?: 0L
        val urlFresh = currentSongSnapshot != null && hasFreshPrefetchedStreamUrl(currentSongSnapshot, curUid)
        val staleOnlineResume = currentSongSnapshot != null && shouldRefreshOnlineStreamOnResume(
            isLocal = currentSongSnapshot.isLocal,
            hasPlayerError = activePlayer.playerError != null,
            expiredGrant = expiredGrant,
            playbackState = activePlayer.playbackState,
            currentPositionMs = activePlayer.currentPosition.coerceAtLeast(0L),
            savedPositionMs = savedPosition,
            bufferedPositionMs = activePlayer.bufferedPosition.coerceAtLeast(0L),
            durationMs = knownDuration,
            urlFresh = urlFresh,
            pausedDurationMs = pausedDurationMs,
        )
        if (staleOnlineResume && currentSongSnapshot != null) {
            val notice = playbackFailureNotices.beginRecovery("正在重新获取播放地址...")
            if (refreshExpiredOnlineUrl(activePlayer, notice, forceResume = true, overridePositionMs = savedPosition)) {
                return
            }
            playbackFailureNotices.finishRecovery(notice)
        } else if (currentSongSnapshot != null && !urlFresh) {
            // Playing immediately from warm RAM buffer (0 ms wait!); quietly pre-warm a fresh URL
            // in the background so future buffer extension or seeking never hits a network wait.
            maybePrewarmCurrentOnlineUrl(evictSockets = pausedDurationMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS)
        }
        // Direct Play took over the installed media without starting a new URL lookup.
        _onlineTransitionPending.value = false
        miniReplacementRequest = null
        if (activePlayer.playbackState == Player.STATE_IDLE) activePlayer.prepare()
        if (activePlayer.playbackState == Player.STATE_ENDED || listeningEnded) listeningIntent(ListeningEndReason.EXPLICIT_REPLAY)
        if (activePlayer.playbackState == Player.STATE_ENDED) {
            pendingResumeSeekTarget = null
            pendingResumeSeekIssued = false
            activePlayer.seekTo(0, 0L)
        }
        when (audioFadeController.resumePausedTransition(activePlayer, sharedAudioFocus)) {
            PlaybackAudioFadeController.ResumeResult.FOCUS_DENIED -> {
                if (!sharedAudioFocus.isDelayedFocusPending) suppressPendingAutoplay = true
                _isPlaying.value = false
                publishMiniPlayPause(activePlayer)
                return
            }
            PlaybackAudioFadeController.ResumeResult.RESUMED -> {
                _isPlaying.value = activePlayer.isPlaying
                publishMiniPlayPause(activePlayer)
                if (activePlayer.playWhenReady) startPlaybackService()
                return
            }
            PlaybackAudioFadeController.ResumeResult.SINGLE_DECK -> Unit
        }
        if (audioFadeController.isFadingOutToPause) {
            // Reversing a pause fade-out mid-flight ramps right back up from the current loudness.
            audioFadeController.cancelAll(activePlayer, restoreVolume = false)
            if (activePlayer.isPlaying) {
                audioFadeController.onPlaybackStarted(activePlayer)
            } else {
                audioFadeController.armResumeFadeIn(activePlayer, AUDIO_FADE_RESUME_MS)
                if (!startOrResumePlayer(activePlayer, prepareIfIdle = true)) return
                startPendingFadeIfCurrent(activePlayer)
            }
            _isPlaying.value = activePlayer.isPlaying
            publishMiniPlayPause(activePlayer)
            startPlaybackService()
            return
        }
        audioFadeController.armResumeFadeIn(activePlayer, AUDIO_FADE_RESUME_MS)
        if (startOrResumePlayer(activePlayer, prepareIfIdle = true, forceFocusRequest = true)) {
            startPendingFadeIfCurrent(activePlayer)
            startPlaybackService()
        }
    }

    /** Hardened interruption recovery: handles transient focus re-request and stale idle/expired streams. */
    private fun resumePlaybackFromInterruption(p: ExoPlayer, stillAuthorized: () -> Boolean) {
        if (!stillAuthorized() || playerInstance !== p || (p.currentMediaItem != null && !matchesCurrentMedia())) return
        pausedByAudioFocusLoss = false
        suppressPendingAutoplay = false
        onlineRefreshAttemptKey = null
        onlineRefreshAttemptCount = 0
        stallWatchRecoveryAttempts = 0
        prematureEndRecoveryKey = null
        prematureEndRecoveryCount = 0
        if (p.currentMediaItem == null) {
            if (queueSongs.isNotEmpty()) {
                resumeEmptyTimeline(p, stillAuthorized)
            }
            return
        }
        val song = _currentSong.value
        val curIdx = lazyOnlineQueueIndex
        val curUid = curIdx?.let { queueItemUids.getOrNull(it) }
        val expiredGrant = song?.qishuiPlayback?.matches(song.stableKey, song.remoteStreamUrl) == false
        val pausedDurationMs = if (lastPausedAtElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - lastPausedAtElapsedMs).coerceAtLeast(0L)
        } else 0L
        val savedPos = maxOf(p.currentPosition.coerceAtLeast(0L), _positionMs.value).coerceAtLeast(0L)
        val knownDuration = p.duration.takeIf { it > 0L } ?: _durationMs.value.takeIf { it > 0L }
            ?: song?.durationMs ?: 0L
        val urlFresh = song != null && hasFreshPrefetchedStreamUrl(song, curUid)
        val staleOnlineBuffer = song != null && shouldRefreshOnlineStreamOnResume(
            isLocal = song.isLocal,
            hasPlayerError = p.playerError != null,
            expiredGrant = expiredGrant,
            playbackState = p.playbackState,
            currentPositionMs = p.currentPosition.coerceAtLeast(0L),
            savedPositionMs = savedPos,
            bufferedPositionMs = p.bufferedPosition.coerceAtLeast(0L),
            durationMs = knownDuration,
            urlFresh = urlFresh,
            pausedDurationMs = pausedDurationMs,
        )
        if (staleOnlineBuffer && song != null) {
            val notice = playbackFailureNotices.beginRecovery("正在恢复播放...")
            if (refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = savedPos,
                    interruptionCheck = stillAuthorized)) {
                return
            }
            playbackFailureNotices.finishRecovery(notice)
        } else if (song != null && !urlFresh) {
            maybePrewarmCurrentOnlineUrl(evictSockets = pausedDurationMs >= LONG_BACKGROUND_PAUSE_SOCKET_EVICT_MS)
        }
        audioFadeController.armResumeFadeIn(p, AUDIO_FADE_RESUME_MS)
        if (startOrResumePlayer(p, prepareIfIdle = true, stillAuthorized = stillAuthorized)) {
            startPendingFadeIfCurrent(p)
            startPlaybackService()
            wakePositionTicker()
        }
    }

    /** Finish only this player's explicit rebuild; READY always supplies the actual stream duration. */
    private fun publishRecoveryReadyProgress(activePlayer: ExoPlayer): Boolean {
        if (playerInstance !== activePlayer || activePlayer.mediaItemCount == 0 ||
            activePlayer.playbackState != Player.STATE_READY) return false
        val owner = emptyTimelineRecoveryProgress ?: return false
        val progress = owner.ready(
            activePlayer, lazyOnlineQueueRequest, _currentSong.value?.stableKey,
            activePlayer.currentMediaItem?.mediaId, activePlayer.currentPosition, activePlayer.duration,
        ) ?: return false
        _durationMs.value = progress.durationMs
        // If ExoPlayer clamped initial prepare position to 0 while the stream IS seekable, keep
        // owner.positionMs and issue a seek instead of flashing 0:00 on the progress bar.
        if (progress.positionMs < 1_000L && owner.positionMs > 1_500L &&
            activePlayer.isCurrentMediaItemSeekable && progress.durationMs > owner.positionMs
        ) {
            val clamped = owner.positionMs.coerceAtMost((progress.durationMs - 250L).coerceAtLeast(0L))
            _positionMs.value = clamped
            activePlayer.seekTo(clamped)
            return true
        }
        _positionMs.value = progress.positionMs
        if (progress.complete && emptyTimelineRecoveryProgress === owner) emptyTimelineRecoveryProgress = null
        return true
    }

    /** The controller can outlive its service. Rebuild media, not just the empty player object. */
    private fun resumeEmptyTimeline(activePlayer: ExoPlayer, interruptionCheck: (() -> Boolean)? = null) {
        val recovery = planPlaybackTimelineRecovery(queueSongs, _currentSong.value?.stableKey, _positionMs.value, currentQueueIndex())
        if (recovery == null) {
            playbackFailureNotices.report("没有可恢复的歌曲，请重新选择歌曲")
            return
        }
        if (rejectQishuiPlayback(recovery.song, recovery.index)) return
        val knownDurationMs = playbackRecoveryKnownDuration(
            recovery.song.stableKey, releasedPlayerDuration, recovery.song.durationMs,
        )
        val vipAdvance = if (recovery.song.source == MusicSource.QQ) QqVipQueueAdvance(interruptionCheck == null) else null
        val request = advanceLazyOnlineQueueRequest(
            vipAdvance = vipAdvance, pendingStart = PlaybackStart(sharedAudioFocus, interruptionCheck), holdForeground = false,
        )
        val targetKey = recovery.song.stableKey
        val targetUid = queueItemUids[recovery.index]
        val progressOwner = PlaybackRecoveryProgress(
            targetKey, activePlayer, request, recovery.positionMs, knownDurationMs,
        )
        emptyTimelineRecoveryProgress = progressOwner
        if (vipAdvance != null) lazyOnlineQueueIndex = recovery.index
        _isPlaying.value = false
        emptyTimelineResumeJob = scope.launch(start = CoroutineStart.LAZY) {
            publishMiniPlayPause(activePlayer)
            suspend fun resolve(qqAccount: Long) {
                fun stillCurrent(): Boolean = (vipAdvance == null || qqAccount == qqPlaybackAccountRevision) &&
                    emptyTimelineRecoveryProgress === progressOwner && canApplyPlaybackTimelineRecovery(
                    request, lazyOnlineQueueRequest, targetKey, _currentSong.value?.stableKey,
                    currentQueueItemIndex(queueItemUids, currentQueueIndex(), targetUid) != null, playerInstance === activePlayer,
                    activePlayer.mediaItemCount == 0,
                )
                val resolved = if (recovery.song.isLocal) recovery.song else {
                    qualityPreferenceCommit.awaitSettled()
                    if (!stillCurrent()) return
                    // Consume any fresh URL already pre-warmed on foreground return (0 ms API wait!).
                    takeFreshPrewarmedOnlineUrl(targetUid, recovery.song) ?: run {
                        // Paused services may be reclaimed long after signed URLs expire & Doze drops sockets.
                        withContext(Dispatchers.IO) { httpClients.evictIdleConnections() }
                        remoteMusicRepository.invalidatePlaybackCache(recovery.song)
                        suspend fun resolveOnce(): RemoteMusicRepository.PlaybackResolution =
                            try { remoteMusicRepository.resolvePlayback(recovery.song.copy(remoteStreamUrl = null)) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { RemoteMusicRepository.PlaybackResolution(null, "播放地址获取失败，请点击播放重试") }
                        var resolution = resolveOnce()
                        if (resolution.song == null && shouldRetryOnlinePlaybackResolution(resolution, recovery.song.source)) {
                            for (delayMs in ONLINE_RESOLUTION_RETRY_DELAYS_MS) {
                                delay(delayMs)
                                if (!stillCurrent()) return
                                remoteMusicRepository.invalidatePlaybackCache(recovery.song)
                                resolution = resolveOnce()
                                if (resolution.song != null ||
                                    !shouldRetryOnlinePlaybackResolution(resolution, recovery.song.source)
                                ) break
                            }
                        }
                        if (!stillCurrent()) return
                        resolution.song ?: run {
                            if (handleOnlineUnplayableAdvance(resolution, targetUid, vipAdvance,
                                    { currentQueueIndex().takeIf { stillCurrent() } }, autoplay = true, fromAutoAdvance = false)) return
                            playbackResolutionFailureNotice(
                                resolution.message, resolution.externalStarted,
                                "播放地址获取失败，请点击播放重试",
                            )?.let(playbackFailureNotices::report)
                            return
                        }
                    }
                }
                if (!stillCurrent()) return
                val index = currentQueueItemIndex(queueItemUids, currentQueueIndex(), targetUid) ?: return
                val playable = if (recovery.song.source == MusicSource.QQ) authorizedQqQueueSong(
                    queueSongs[index], resolved, queueSongs, qqAccount, qqPlaybackAccountRevision,
                ) ?: run {
                    playbackFailureNotices.report("QQ 音乐返回的播放资料与所选歌曲不符，请重试")
                    return
                } else resolved
                val resumedCacheKey = resolveStreamCacheKey(playable)
                if (!stillCurrent() || queueItemUids.getOrNull(index) != targetUid) return
                currentCoroutineContext().ensureActive()
                if (qqVipAdvance === vipAdvance) qqVipAdvance = null
                queueSongs[index] = playable
                markQueueUrlResolved(targetUid, playable)
                _queue.value = queueSongs.toList()
                _currentSong.value = playable
                val lazyQueue = recovery.lazyQueue || conflictingQishuiItemUids.isNotEmpty()
                lazyOnlineQueueIndex = if (lazyQueue) index else null
                val listeningBefore = captureListeningState()
                val listeningTime = listeningClock.now()
                listeningSemanticPending = true
                preservedTransitionPositionMs = progressOwner.positionMs
                pendingResumeSeekTarget = (playable.stableKey to progressOwner.positionMs).takeIf { progressOwner.positionMs > 1_500L }
                pendingResumeSeekIssued = false
                if (lazyQueue) {
                    activePlayer.setMediaItem(playable.toMediaItem(index, resumedCacheKey), progressOwner.positionMs)
                } else {
                    activePlayer.setMediaItems(queueSongs.toQueueMediaItems(), index, progressOwner.positionMs)
                }
                applyPlayMode(_playMode.value, persist = false)
                activePlayer.prepare()
                resourceListeningBoundary(listeningBefore, listeningTime)
                if (!suppressPendingAutoplay) {
                    audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_RESUME_MS, resume = true)
                    if (startPendingPlayback(request, activePlayer, forceFocusRequest = interruptionCheck == null)) {
                        startPlaybackService()
                    }
                    if (vipAdvance != null) persistCurrentQueue(progressOwner.positionMs)
                }
                prefetchOnlineQueueAround(index)
            }
            try {
                readSelectedPlayback(recovery.song, request, targetUid, ::resolve)
            } catch (cancelled: CancellationException) {
                if (emptyTimelineRecoveryProgress === progressOwner) emptyTimelineRecoveryProgress = null
                throw cancelled
            } catch (error: Exception) {
                if (emptyTimelineRecoveryProgress === progressOwner) emptyTimelineRecoveryProgress = null
                if (request == lazyOnlineQueueRequest && playerInstance === activePlayer) {
                    playbackFailureNotices.report("恢复播放失败，请点击播放重试")
                }
            } finally {
                if (emptyTimelineRecoveryProgress === progressOwner && activePlayer.mediaItemCount == 0) {
                    emptyTimelineRecoveryProgress = null
                }
                if (request == lazyOnlineQueueRequest && playerInstance === activePlayer) {
                    primaryPlayback.finishStart(request)
                    if (qqVipAdvance === vipAdvance) qqVipAdvance = null
                    if (activePlayer.mediaItemCount == 0) primaryPlayback.resolutionFailed(request)
                    _isPlaying.value = activePlayer.playWhenReady && activePlayer.mediaItemCount > 0
                    emptyTimelineResumeJob = null
                    startPendingFadeIfCurrent(activePlayer)
                    publishMiniPlayPause(activePlayer)
                }
            }
        }
        vipAdvance?.attach(emptyTimelineResumeJob)
        emptyTimelineResumeJob?.start()
    }

    /**
     * 设置定时停止播放；传入 null 取消。定时器属于全局播放器，离开播放页后仍然有效。
     * [finishCurrentTrack] 为 true 时，到点后等待当前曲完整结束再截断自动续播。
     */
    fun setSleepTimer(minutes: Int?, finishCurrentTrack: Boolean = false) {
        val generation = ++sleepTimerGeneration
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        playerInstance?.setPauseAtEndOfMediaItems(false)
        if (minutes == null || minutes <= 0) {
            _sleepTimerState.value = _sleepTimerState.value.asInactive()
            return
        }
        val durationMs = minutes * 60_000L
        _sleepTimerState.value = SleepTimerState(
            endEpochMs = System.currentTimeMillis() + durationMs,
            durationMinutes = minutes,
            finishCurrentTrack = finishCurrentTrack,
        )
        sleepTimerJob = scope.launch {
            delay(durationMs)
            if (generation != sleepTimerGeneration) return@launch
            sleepTimerJob = null
            val activePlayer = playerInstance
            if (
                _sleepTimerState.value.finishCurrentTrack &&
                activePlayer?.playWhenReady == true &&
                activePlayer.mediaItemCount > 0
            ) {
                _sleepTimerState.value = _sleepTimerState.value.copy(
                    endEpochMs = null,
                    waitingForTrackEnd = true,
                )
                cancelFusion(realign = true)
                activePlayer.setPauseAtEndOfMediaItems(true)
                if (activePlayer.playbackState == Player.STATE_ENDED) {
                    completeSleepTimerStop(activePlayer)
                }
            } else {
                completeSleepTimerStop(activePlayer)
            }
        }
    }

    /** 修改“播完本曲再停止”；若计时已到，关闭该选项会立即停止。 */
    fun setSleepTimerFinishCurrentTrack(enabled: Boolean) {
        val current = _sleepTimerState.value
        if (current.waitingForTrackEnd && !enabled) {
            completeSleepTimerStop(playerInstance)
            return
        }
        _sleepTimerState.value = current.copy(finishCurrentTrack = enabled)
    }

    fun next() {
        cancelFusion()
        if (deferStartupAction(action = ::next) || navigateLazyQueue(forward = true)) return
        listeningIntent(ListeningEndReason.NEXT)
        prepareForExplicitPlayback()
        val activePlayer = player
        if (activePlayer.mediaItemCount == 0 && queueSongs.isNotEmpty()) {
            val currentIdx = currentQueueIndex().coerceIn(0, queueSongs.lastIndex)
            val nextIdx = if (queueSongs.size > 1) (currentIdx + 1) % queueSongs.size else 0
            audioFadeController.cancelAll(activePlayer, restoreVolume = false)
            audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
            activePlayer.setMediaItems(queueSongs.toQueueMediaItems(), nextIdx, 0L)
            applyPlayMode(_playMode.value, persist = false)
            activePlayer.prepare()
            startOrResumePlayer(activePlayer, prepareIfIdle = false, forceFocusRequest = true)
            startPendingFadeIfCurrent(activePlayer)
            updateCurrentSong()
            _positionMs.value = 0L
            startPlaybackService()
            return
        }
        val targetIndex = activePlayer.nextMediaItemIndex.takeUnless { it == C.INDEX_UNSET } ?: 0
        if (activePlayer.mediaItemCount > 1 && targetIndex != activePlayer.currentMediaItemIndex &&
            targetIndex in queueSongs.indices && handoffCurrentPlayerForManualCrossfade(queueSongs[targetIndex])
        ) {
            val items = List(activePlayer.mediaItemCount) { activePlayer.getMediaItemAt(it) }
            val shuffleCopy = activePlayer.shuffleModeEnabled
            val repeatCopy = activePlayer.repeatMode
            val incoming = player
            incoming.volume = 0f
            incoming.setMediaItems(items, targetIndex, 0L)
            incoming.shuffleModeEnabled = shuffleCopy
            incoming.repeatMode = repeatCopy
            incoming.prepare()
            startOrResumePlayer(incoming, prepareIfIdle = false, forceFocusRequest = true)
            updateCurrentSong()
            _positionMs.value = 0L
            startPlaybackService()
            return
        }
        audioFadeController.cancelAll(activePlayer, restoreVolume = false)
        audioFadeController.armFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
        if (activePlayer.hasNextMediaItem()) {
            activePlayer.seekToNextMediaItem()
        } else {
            activePlayer.seekTo(0, 0L)
        }
        startOrResumePlayer(activePlayer, prepareIfIdle = true, forceFocusRequest = true)
        startPendingFadeIfCurrent(activePlayer)
        startPlaybackService()
    }

    fun previous() {
        cancelFusion()
        if (deferStartupAction(action = ::previous) || navigateLazyQueue(forward = false)) return
        listeningIntent(ListeningEndReason.PREVIOUS)
        prepareForExplicitPlayback()
        val activePlayer = player
        if (activePlayer.mediaItemCount == 0 && queueSongs.isNotEmpty()) {
            val currentIdx = currentQueueIndex().coerceIn(0, queueSongs.lastIndex)
            val prevIdx = if (queueSongs.size > 1) (currentIdx - 1 + queueSongs.size) % queueSongs.size else 0
            audioFadeController.cancelAll(activePlayer, restoreVolume = false)
            audioFadeController.armTimelineFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
            activePlayer.setMediaItems(queueSongs.toQueueMediaItems(), prevIdx, 0L)
            applyPlayMode(_playMode.value, persist = false)
            activePlayer.prepare()
            startOrResumePlayer(activePlayer, prepareIfIdle = false, forceFocusRequest = true)
            startPendingFadeIfCurrent(activePlayer)
            updateCurrentSong()
            _positionMs.value = 0L
            startPlaybackService()
            return
        }
        val targetIndex = activePlayer.previousMediaItemIndex.takeUnless { it == C.INDEX_UNSET }
            ?: if (activePlayer.mediaItemCount > 1) activePlayer.mediaItemCount - 1 else 0
        if (activePlayer.mediaItemCount > 1 && targetIndex != activePlayer.currentMediaItemIndex &&
            targetIndex in queueSongs.indices && handoffCurrentPlayerForManualCrossfade(queueSongs[targetIndex])
        ) {
            val items = List(activePlayer.mediaItemCount) { activePlayer.getMediaItemAt(it) }
            val shuffleCopy = activePlayer.shuffleModeEnabled
            val repeatCopy = activePlayer.repeatMode
            val incoming = player
            incoming.volume = 0f
            incoming.setMediaItems(items, targetIndex, 0L)
            incoming.shuffleModeEnabled = shuffleCopy
            incoming.repeatMode = repeatCopy
            incoming.prepare()
            startOrResumePlayer(incoming, prepareIfIdle = false, forceFocusRequest = true)
            updateCurrentSong()
            _positionMs.value = 0L
            startPlaybackService()
            return
        }
        audioFadeController.cancelAll(activePlayer, restoreVolume = false)
        audioFadeController.armFadeIn(activePlayer, AUDIO_FADE_MANUAL_SWITCH_IN_MS)
        // “上一首”始终切歌；首项按列表循环回到末项，单曲队列才回到开头。
        if (activePlayer.hasPreviousMediaItem()) {
            activePlayer.seekToPreviousMediaItem()
        } else if (activePlayer.mediaItemCount > 1) {
            activePlayer.seekTo(activePlayer.mediaItemCount - 1, 0L)
        } else {
            activePlayer.seekTo(0, 0L)
        }
        startOrResumePlayer(activePlayer, prepareIfIdle = true, forceFocusRequest = true)
        startPendingFadeIfCurrent(activePlayer)
        startPlaybackService()
    }

    private fun navigateLazyQueue(forward: Boolean): Boolean {
        val index = lazyOnlineQueueIndex?.takeIf { it in queueSongs.indices } ?: return false
        val target = if (forward) nextLazyQueueIndex(index) else previousLazyQueueIndex(index)
        if (rejectQishuiPlayback(queueSongs[target], target)) {
            // Keep a legacy catalog-only neighbor from moving the real shuffle cursor or ending the playing track.
            if (_playMode.value == PlayMode.SHUFFLE && target != index) {
                if (forward) onlineShuffleNavigator.previous(queueSongs.size, target) else onlineShuffleNavigator.next(queueSongs.size, target)
            }
            return true
        }
        listeningIntent(if (forward) ListeningEndReason.NEXT else ListeningEndReason.PREVIOUS)
        prepareForExplicitPlayback()
        playLazyOnlineQueueAt(target)
        return true
    }

    internal fun acquireWordTimedLyricsClock() {
        wordTimedLyricsClockObservers.incrementAndGet()
    }

    internal fun releaseWordTimedLyricsClock() {
        wordTimedLyricsClockObservers.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
    }

    @androidx.annotation.MainThread
    internal fun currentLyricPlaybackPositionMs(songKey: String): Long? =
        currentLyricPlaybackClockSample(songKey)?.positionMs

    @androidx.annotation.MainThread
    internal fun currentLyricPlaybackClockSample(songKey: String): LyricPlaybackClockSample? {
        if (_currentSong.value?.stableKey != songKey) return null
        val active = playerInstance
        if (active != null && matchesCurrentMedia() && !_onlineTransitionPending.value) {
            return LyricPlaybackClockSample(
                positionMs = active.currentPosition.coerceAtLeast(0L),
                isActuallyPlaying = active.isPlaying,
                playbackSpeed = active.playbackParameters.speed,
            )
        }
        return LyricPlaybackClockSample(
            positionMs = _positionMs.value,
            isActuallyPlaying = false,
            playbackSpeed = 1f,
        )
    }

    fun seekTo(ms: Long) {
        if (deferStartupAction(startsPlayback = false) { seekTo(ms) }) return
        qqVipAdvance?.cancel()
        historyPlaybackIntentEpoch++
        val before = captureListeningState()
        val time = listeningClock.now()
        listeningSemanticPending = true
        val activePlayer = playerInstance?.takeIf { matchesCurrentMedia() }
        val duration = activePlayer?.duration?.takeIf { it > 0L } ?: _durationMs.value
        val target = ms.coerceIn(0L, duration.coerceAtLeast(0L))
        val pendingPlayer = playerInstance?.takeIf { it.mediaItemCount == 0 }
        val pendingSeek = pendingPlayer != null && emptyTimelineResumeJob?.isActive == true &&
            emptyTimelineRecoveryProgress?.seekPending(
                pendingPlayer, lazyOnlineQueueRequest, _currentSong.value?.stableKey, target,
            ) == true
        if (!pendingSeek) emptyTimelineRecoveryProgress = null
        pendingResumeSeekTarget = null
        pendingResumeSeekIssued = false
        if (activePlayer == null && (_onlineTransitionPending.value || pendingQueueResolution?.isActive == true)) {
            pendingSeekPositionMs = target
        }
        lastManualSeekAtElapsedMs = SystemClock.elapsedRealtime()
        // Immediately yield any competing background neighbor prefetch so the seek owns 100% bandwidth.
        neighborAudioBufferCheck?.invoke()
        audioFadeController.onManualSeek(activePlayer)
        pendingManualSeekHold = target to (lastManualSeekAtElapsedMs + 1_200L)
        // If the track's signed URL expired during background pause and the user scrubs outside the
        // warm RAM buffer, swap in our already pre-warmed fresh URL immediately instead of waiting
        // for ExoPlayer to hit a 403/timeout on the stale CDN URL.
        val curSong = _currentSong.value
        val curIdx = currentQueueIndex()
        val curUid = curIdx.takeIf { it in queueItemUids.indices }?.let { queueItemUids[it] }
        if (activePlayer != null && curSong != null && !curSong.isLocal &&
            !hasFreshPrefetchedStreamUrl(curSong, curUid)
        ) {
            val curPos = activePlayer.currentPosition.coerceAtLeast(0L)
            val bufPos = activePlayer.bufferedPosition.coerceAtLeast(0L)
            val insideRamBuffer = target >= (curPos - 85_000L).coerceAtLeast(0L) && target <= bufPos - 1_000L
            if (!insideRamBuffer && prewarmedOnlineUrls[curUid]?.matches(curSong, playbackAuthorities,
                    _playbackQualityPreferences.value[curSong.source], SystemClock.elapsedRealtime()) == true) {
                val notice = playbackFailureNotices.beginRecovery("正在定位播放进度...")
                if (refreshExpiredOnlineUrl(activePlayer, notice, forceResume = activePlayer.playWhenReady, overridePositionMs = target)) {
                    _positionMs.value = target
                    submitListening(captureListeningState(), time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.SEEK, before))
                    return
                }
                playbackFailureNotices.finishRecovery(notice)
            }
        }
        activePlayer?.seekTo(target)
        _positionMs.value = target
        submitListening(captureListeningState(), time, ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.SEEK, before))
        if (activePlayer != null && !_onlineTransitionPending.value) {
            flushPendingStats(_currentSong.value?.stableKey, activePlayer)
        }
    }

    fun seekBy(deltaMs: Long) {
        if (deferStartupAction(startsPlayback = false) { seekBy(deltaMs) }) return
        val position = playerInstance?.takeIf { matchesCurrentMedia() }?.currentPosition ?: _positionMs.value
        seekTo(position + deltaMs)
    }

    private fun updateCurrentSong() {
        val index = currentQueueIndex()
        _currentSong.value = if (index >= 0) queueSongs.getOrNull(index) else null
    }

    internal fun currentQueueIndex(): Int = lazyOnlineQueueIndex
        ?: playerInstance?.takeIf { it.mediaItemCount > 0 }?.currentMediaItemIndex
        ?: _currentSong.value?.let { current ->
            if (current.source == MusicSource.QQ) qqQueueTrackIndex(queueSongs, current)
            else queueSongs.indexOfFirst { it.stableKey == current.stableKey }
        } ?: -1

    internal suspend fun prefetchNeighborAudio(song: Song): Boolean = withContext(Dispatchers.Main.immediate) {
        if (!song.canPrefetchNeighborAudio() || changingQualityFor == song.source ||
            (song.source == MusicSource.QISHUI && effectiveQishuiLoginActive)) {
            return@withContext false
        }
        val neighbors = readPlaybackPrefetchNeighbors()
        if (!neighbors.ready || song !in neighbors.previous && song !in neighbors.next) return@withContext false
        val originPlayer = playerInstance ?: return@withContext false
        val origin = currentQueueIndex()
        val audioScope = neighbors.audioScope ?: return@withContext false
        val targetIdentity = song.neighborAudioIdentity()
        val owner = playbackAuthorities.owner(song)
        val targetUids = queueSongs.indices.asSequence().filter { it != origin && queueSongs[it] == song }
            .mapNotNull(queueItemUids::getOrNull).filterNot(conflictingQishuiItemUids::contains).toSet()
        if (targetUids.isEmpty()) return@withContext false

        fun samePlaybackScope(): Boolean = playerInstance === originPlayer &&
            playbackAuthorities.isCurrent(owner) &&
            neighborAudioRevision.value == audioScope.revision &&
            mutableRecentAccountRevision.value == audioScope.accountRevision &&
            queueItemUids.getOrNull(currentQueueIndex()) == audioScope.currentItemUid

        fun stillANeighbor(): Boolean {
            if (!samePlaybackScope()) return false
            val current = readPlaybackPrefetchNeighbors()
            return current.ready && (current.previous + current.next).any { it.neighborAudioIdentity() == targetIdentity }
        }

        // Let the active remote track build a small buffer before spending bandwidth on another song.
        val start = SystemClock.elapsedRealtime()
        while (stillANeighbor() && !neighborAudioHasBufferHeadroom()) {
            if (SystemClock.elapsedRealtime() - start >= 5_000L) return@withContext false
            delay(250L)
        }
        if (!stillANeighbor()) return@withContext false
        // Plugin streams return short-lived single-use signed URLs and are always re-resolved on
        // arrival; skip disk prefetching them so we don't waste bandwidth or trigger rate limits.
        if (song.source == MusicSource.PLUGIN) return@withContext false
        val authority = readNeighborAudioAuthority(song) ?: return@withContext false
        if (targetUids.any { uid ->
                neighborAudioResolutions[uid]?.let { it.isUsableFor(song) && it.authority == authority } == true
            }) return@withContext true

        // Queue streaming URLs carry no credential provenance. Resolve the exact same source under
        // today's account before we store its bytes; the resulting scoped URL is reused on arrival.
        val playable = try {
            remoteMusicRepository.resolveNeighborPlayback(song).song
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }?.let { resolvedQueueSong(song, it, queueSongs) } ?: return@withContext false
        val cacheKey = neighborAudioKey(playable, authority) ?: return@withContext false
        val uri = playable.contentUri
        val headers = playable.remoteHeaders.takeIf {
            playable.source == MusicSource.PLUGIN || playable.source == MusicSource.QISHUI || playable.source == MusicSource.BODIAN
        }.orEmpty()
        val download: suspend () -> Boolean = { cacheNeighborAudio(context, httpClients, uri, headers, cacheKey) }
        val cached = neighborAudioTransfer.withLock {
            if (readNeighborAudioAuthority(playable) != authority || !stillANeighbor() || !neighborAudioHasBufferHeadroom()) {
                return@withLock false
            }
            var result = cacheNeighborAudioAttempt(song.source, download)
            // Keep this queue slot while the current track refills. The next attempt uses
            // the same scoped resource after the cancelled writer has finished cleaning up.
            while (result == null && awaitNeighborAudioHeadroom(::samePlaybackScope)) {
                if (readNeighborAudioAuthority(playable) != authority || !stillANeighbor()) return@withLock false
                if (neighborAudioHasBufferHeadroom()) result = cacheNeighborAudioAttempt(song.source, download)
            }
            result == true
        }
        if (!cached) return@withContext false
        if (readNeighborAudioAuthority(playable) != authority || !stillANeighbor()) return@withContext false

        val result = NeighborAudioResolution(
            targetIdentity = targetIdentity,
            song = if (playable.source == MusicSource.PLUGIN) song else playable,
            owner = owner,
            authority = authority,
            cacheKey = cacheKey,
            completedAtMs = SystemClock.elapsedRealtime(),
        )
        val liveOrigin = currentQueueIndex()
        queueSongs.indices.forEach { index ->
            val uid = queueItemUids[index]
            if (index != liveOrigin && uid in targetUids && queueSongs[index].neighborAudioIdentity() == targetIdentity) {
                neighborAudioResolutions.remove(uid)
                neighborAudioResolutions[uid] = result
            }
        }
        while (neighborAudioResolutions.size > NEIGHBOR_AUDIO_MAX_RESOLUTIONS) {
            neighborAudioResolutions.remove(neighborAudioResolutions.keys.first())
        }
        true
    }

    /** A null result means the existing playback clock yielded this attempt to the current song. */
    private suspend fun cacheNeighborAudioAttempt(source: MusicSource, download: suspend () -> Boolean): Boolean? = coroutineScope {
        val transfer = async(start = CoroutineStart.LAZY) { download() }
        scopedCache.transfer = source to transfer
        var yielded = false
        neighborAudioBufferCheck = {
            if (transfer.isActive && playerInstance?.isPlaying == true &&
                !neighborAudioHasBufferHeadroom(NEIGHBOR_AUDIO_YIELD_BUFFER_MS)) {
                yielded = true
                transfer.cancel()
            }
        }
        try {
            transfer.await()
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!yielded) return@coroutineScope false
            transfer.join()
            null
        } finally {
            scopedCache.transfer = null
            neighborAudioBufferCheck = null
        }
    }

    private suspend fun awaitNeighborAudioHeadroom(samePlaybackScope: () -> Boolean): Boolean {
        val ready = CompletableDeferred<Boolean>()
        val checkHeadroom: () -> Unit = {
            if (playerInstance == null || !samePlaybackScope()) {
                ready.complete(false)
            } else if (neighborAudioHasBufferHeadroom()) {
                ready.complete(true)
            }
        }
        neighborAudioBufferCheck = checkHeadroom
        return try {
            checkHeadroom()
            ready.await()
        } finally {
            neighborAudioBufferCheck = null
        }
    }

    private fun neighborAudioHasBufferHeadroom(minimum: Long = NEIGHBOR_AUDIO_START_BUFFER_MS): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastManualSeekAtElapsedMs > 0L && (now - lastManualSeekAtElapsedMs) < 3_500L) {
            return false
        }
        if (lastManualResumeAtElapsedMs > 0L && (now - lastManualResumeAtElapsedMs) < 3_500L) {
            return false
        }
        val active = playerInstance ?: return false
        return !active.playWhenReady || _currentSong.value?.isLocal == true ||
            active.totalBufferedDuration >= minimum ||
            active.duration > 0L && active.bufferedPosition >= active.duration - 1_000L
    }

    private fun NeighborAudioResolution.isUsableFor(song: Song): Boolean =
        isUsableFor(song, playbackAuthorities.owner(song), SystemClock.elapsedRealtime()) &&
            (song.source != MusicSource.QQ || authority == observedQqAuthority(song))

    private fun observedQqAuthority(song: Song): String? {
        val dedicated = dedicatedQqAccounts.isDedicatedPlaybackActive.value
        if (!song.remoteStreamUrl.isNullOrBlank() && song.usesDedicatedPlaybackAccount != dedicated) return null
        val account = if (dedicated) dedicatedQqAccounts.session.value?.let {
            qqAudioFingerprint(true, it.profile.userId, it.cookieFingerprint, it.profile.vipKnown, it.profile.vipType)
        } else qqPlaybackAccount?.qqAuthorityFingerprint()
        val quality = _playbackQualityPreferences.value[MusicSource.QQ] ?: return null
        return accountFingerprint(song.sourceIdentity, account ?: return null, quality.name)
    }

    private fun PlatformSession.qqAuthorityFingerprint() = qqAudioFingerprint(
        false, userId, credentialGeneration, vipKnown, vipType,
    )

    private suspend fun liveNeighborAudioResolution(index: Int, target: Song): NeighborAudioResolution? {
        val uid = queueItemUids.getOrNull(index) ?: return null
        val candidate = neighborAudioResolutions[uid]?.takeIf { it.isUsableFor(target) } ?: return null
        if (readNeighborAudioAuthority(target) != candidate.authority) return null
        return candidate.takeIf { queueItemUids.getOrNull(index) == uid && it.isUsableFor(target) }
    }

    private suspend fun resolveStreamCacheKey(song: Song): String? {
        if (!song.canPrefetchNeighborAudio() || song.source == MusicSource.PLUGIN) return null
        val authority = readNeighborAudioAuthority(song) ?: return null
        return neighborAudioKey(song, authority)
    }

    private fun resolveCachedStreamKeySync(song: Song): String? {
        if (!song.canPrefetchNeighborAudio() || song.source == MusicSource.PLUGIN) return null
        if (changingQualityFor == song.source) return null
        val authority = scopedCache.authority(song, _playbackQualityPreferences.value[song.source]) ?: return null
        return neighborAudioKey(song, authority)
    }

    /** Only the digest crosses the player/cache boundary. Never log the authority inputs. */
    private suspend fun readNeighborAudioAuthority(song: Song, qualityOverride: PlaybackQuality? = null): String? {
        if (!song.canPrefetchNeighborAudio() || song.source == MusicSource.PLUGIN) return null
        val owner = playbackAuthorities.owner(song)
        if (changingQualityFor == song.source && qualityOverride == null) return null
        val revision = scopedCache.revision(song.source)
        var dedicated = false
        return try {
            val account = when (song.source) {
                MusicSource.NETEASE -> {
                    val active = dedicatedAccounts.activeSession()
                    dedicated = active != null
                    if (!song.remoteStreamUrl.isNullOrBlank() && song.usesDedicatedPlaybackAccount != dedicated) return null
                    val session = active ?: neteaseAccounts.session.first()
                    neteaseAudioFingerprint(dedicated, session?.profile?.userId?.toString().orEmpty(), session?.cookie.orEmpty(),
                        session?.profile?.vipType?.toString().orEmpty(), session?.profile?.svipActive.toString())
                }
                MusicSource.QQ -> {
                    val active = dedicatedQqAccounts.activeSession()
                    dedicated = active != null
                    if (!song.remoteStreamUrl.isNullOrBlank() && song.usesDedicatedPlaybackAccount != dedicated) return null
                    if (active != null) qqAudioFingerprint(true, active.profile.userId, active.cookieFingerprint,
                        active.profile.vipKnown, active.profile.vipType)
                    else platformAccounts.session(song.source).first()?.qqAuthorityFingerprint() ?: return null
                }
                MusicSource.KUGOU, MusicSource.BODIAN -> {
                    val session = platformAccounts.session(song.source).first()
                    accountFingerprint(session?.userId.orEmpty(), platformAccounts.cookieOrNull(song.source).orEmpty(),
                        session?.vipType?.toString().orEmpty(), session?.loggedIn.toString())
                }
                MusicSource.QISHUI -> {
                    val active = dedicatedQishuiAccounts.activeSession()
                    dedicated = active != null
                    if (!song.remoteStreamUrl.isNullOrBlank() && song.usesDedicatedPlaybackAccount != dedicated) return null
                    val primary = if (active == null) platformAccounts.qishuiAuthenticatedSession(requireIdentity = false) else null
                    qishuiAudioFingerprint(dedicated, active?.profile?.userId ?: primary?.userId,
                        active?.cookieFingerprint ?: primary?.cookie?.let(::playbackCookieFingerprint),
                        active?.profile?.vipKnown ?: primary?.vipKnown, active?.profile?.vipType ?: primary?.vipType,
                        active?.profile?.vipExpireTime, active?.credentialGeneration ?: primary?.credentialGeneration)
                }
                else -> return null
            }
            val quality = qualityOverride ?: if (song.source.supportsPlaybackQuality()) {
                settingsRepository.playbackQuality(song.source).first()
            } else null
            currentCoroutineContext().ensureActive()
            if (!playbackAuthorities.isCurrent(owner) || scopedCache.revision(song.source) != revision) return null
            val result = accountFingerprint(song.sourceIdentity, account, quality?.name ?: "default")
            // An exact switch can prepare its key before commit, but cannot publish provisional preferences.
            if (qualityOverride == null) {
                if (_playbackQualityPreferences.value[song.source] != quality ||
                    !scopedCache.publish(owner, revision, quality, dedicated, result)) return null
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun readPlaybackPrefetchNeighbors(): PlaybackPrefetchNeighbors {
        val active = playerInstance
        val onlineIndex = lazyOnlineQueueIndex
        val index = onlineIndex ?: active?.currentMediaItemIndex ?: return PlaybackPrefetchNeighbors()
        val current = queueSongs.getOrNull(index) ?: return PlaybackPrefetchNeighbors()
        val count = MAX_NEIGHBOR_PREFETCH_COUNT
        val indexes = if (onlineIndex != null) {
            if (_playMode.value == PlayMode.SHUFFLE) {
                onlineShuffleNavigator.knownNeighbors(queueSongs.size, index, count)
            } else {
                queueNeighborIndexes(queueSongs.size, index, count) { candidate, forward ->
                    (candidate + if (forward) 1 else -1).mod(queueSongs.size)
                }
            }
        } else {
            val native = active ?: return PlaybackPrefetchNeighbors()
            val timeline = native.currentTimeline
            if (timeline.windowCount != queueSongs.size || native.currentMediaItem?.mediaId != current.stableKey) {
                return PlaybackPrefetchNeighbors()
            }
            val shuffle = native.shuffleModeEnabled
            // Media3's explicit previous/next bypass Repeat One. Our controls wrap a missing target.
            val repeat = if (native.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else native.repeatMode
            queueNeighborIndexes(queueSongs.size, index, count) { candidate, forward ->
                if (forward) {
                    timeline.getNextWindowIndex(candidate, repeat, shuffle).takeUnless { it == C.INDEX_UNSET } ?: 0
                } else {
                    timeline.getPreviousWindowIndex(candidate, repeat, shuffle).takeUnless { it == C.INDEX_UNSET }
                        ?: queueSongs.lastIndex
                }
            }
        }
        return PlaybackPrefetchNeighbors(
            current = current,
            previous = indexes.previous.map(queueSongs::get),
            next = indexes.next.map(queueSongs::get),
            audioScope = queueItemUids.getOrNull(index)?.let { uid ->
                PlaybackNeighborAudioScope(uid, neighborAudioRevision.value, mutableRecentAccountRevision.value)
            },
            ready = active != null && active.playbackState == Player.STATE_READY &&
                active.currentMediaItem?.mediaId == current.stableKey &&
                active.playerError == null && !_onlineTransitionPending.value,
        )
    }

    private fun nextLazyQueueIndex(currentIndex: Int): Int =
        if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.next(queueSongs.size, currentIndex)
        } else {
            nextOnlineQueueIndex(queueSongs.size, currentIndex)
        }

    private fun previousLazyQueueIndex(currentIndex: Int): Int =
        if (_playMode.value == PlayMode.SHUFFLE) {
            onlineShuffleNavigator.previous(queueSongs.size, currentIndex)
        } else {
            (currentIndex - 1 + queueSongs.size) % queueSongs.size
        }

    private fun resetOnlineShuffleNavigation() {
        val currentIndex = lazyOnlineQueueIndex
        if (
            _playMode.value == PlayMode.SHUFFLE &&
            currentIndex != null &&
            currentIndex in queueSongs.indices
        ) {
            onlineShuffleNavigator.reset(queueSongs.size, currentIndex)
        } else {
            onlineShuffleNavigator.clear()
        }
        prefetchNavigationRevision.value++
    }

    private fun startPositionTicker() {
        scope.launch {
            var hadSubscribers = _positionMs.subscriptionCount.value > 0
            _positionMs.subscriptionCount
                .map { it > 0 }
                .distinctUntilChanged()
                .collect { hasSubscribers ->
                    if (hasSubscribers) {
                        playerInstance?.takeIf { matchesCurrentMedia() }?.let { active ->
                            syncUiPositionIfSafe(active)
                        }
                        wakePositionTicker()
                    } else if (hadSubscribers) {
                        playerInstance?.takeIf { it.isPlaying }?.let { active ->
                            flushPendingStats(_currentSong.value?.stableKey, active)
                        }
                    }
                    hadSubscribers = hasSubscribers
                }
        }
        scope.launch {
            while (true) {
                val p = playerInstance
                val actuallyPlaying = p?.isPlaying == true
                val unsuppressedPlayIntent = p?.playWhenReady == true &&
                    p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                val workPending = unsuppressedPlayIntent || p?.playbackState == Player.STATE_BUFFERING ||
                    _isPlaying.value || _onlineTransitionPending.value || _qualitySwitching.value ||
                    pendingQueueResolution?.isActive == true || emptyTimelineResumeJob?.isActive == true ||
                    startupRestoreJob?.isActive == true
                val baseIntervalMs = PlaybackClockCadence.intervalMs(actuallyPlaying, workPending)
                val backgroundPlaying = actuallyPlaying &&
                    _positionMs.subscriptionCount.value == 0 &&
                    !_onlineTransitionPending.value &&
                    !_qualitySwitching.value &&
                    pendingQueueResolution?.isActive != true &&
                    emptyTimelineResumeJob?.isActive != true &&
                    startupRestoreJob?.isActive != true
                positionTickerIntervalMs = if (backgroundPlaying) {
                    maxOf(baseIntervalMs, BACKGROUND_PLAYING_INTERVAL_MS)
                } else {
                    baseIntervalMs
                }
                positionTickerChecks++
                neighborAudioBufferCheck?.invoke()
                // Events still publish even identical samples/boundaries. Only an
                // unchanged, nonplaying health observation can omit the ledger work.
                val state = captureListeningState()
                val sampledAt = listeningClock.now()
                if (PlaybackClockCadence.shouldSample(state, lastListeningState, sampledAt, lastListeningTime)) {
                    submitListening(state, sampledAt, fromPositionTicker = true)
                } else {
                    positionTickerIdleSamplesSkipped++
                }
                if (actuallyPlaying && p != null) {
                    resetStallWatchdog()
                    startPendingFadeIfCurrent(p)
                    if (matchesCurrentMedia()) audioFadeController.ensureAudibleWhenPlaying(p)
                    publishPlayingProgress(p, background = backgroundPlaying)
                    val crossfadeTickMs = evaluateCrossfadeWindow(p)
                    if (crossfadeTickMs != null) {
                        positionTickerIntervalMs = minOf(positionTickerIntervalMs, crossfadeTickMs)
                    }
                } else if (p != null && workPending) {
                    evaluatePlaybackStallWatchdog(p)
                } else {
                    resetStallWatchdog()
                }
                if (!actuallyPlaying && !workPending) {
                    // Event-driven park: zero idle wakeups while paused; resumes immediately on any playback event.
                    positionTickerWakeups.receive()
                } else if (positionTickerIntervalMs > PlaybackClockCadence.PLAYING_INTERVAL_MS) {
                    withTimeoutOrNull(positionTickerIntervalMs) { positionTickerWakeups.receive() }
                } else {
                    delay(positionTickerIntervalMs)
                }
            }
        }
    }

    private fun startPendingFadeIfCurrent(p: ExoPlayer) {
        if (p !== playerInstance || suppressPendingAutoplay || _onlineTransitionPending.value ||
            _qualitySwitching.value || pendingQueueResolution?.isActive == true ||
            emptyTimelineResumeJob?.isActive == true || startupRestoreJob?.isActive == true
        ) return
        audioFadeController.startPendingFadeIfPlaying(p)
    }

    // Only the player thread mutates these fields. Each rendering deck owns its own port.
    private val fusionPorts = java.util.WeakHashMap<ExoPlayer, FusionPort>()
    private class FusionPair(
        val player: ExoPlayer, val port: FusionPort,
        val from: String, val to: String, val index: Int, val next: Int, val online: Boolean,
        val mode: PlayMode, val attempt: Int, val owners: CrossfadeOwners,
    ) {
        var work: Job? = null
        var appended: Song? = null
        var appendedIdentity: PrimaryMedia? = null
        val joinsBefore = port.joins
        var retryAtMs = 0L
        var adaptiveWindowMs = 0L
    }
    private var fusionPair: FusionPair? = null

    private fun cancelFusion(realign: Boolean = false) {
        val pair = fusionPair
        fusionPair = null
        pair?.work?.cancel()
        pair?.port?.let { port ->
            port.disarm()
            if (port.state == "planning" || port.state == "armed") port.state = "idle"
        }
        val p = playerInstance ?: return
        if (pair != null && p !== pair.player) return
        pair?.appendedIdentity?.let { p.retractFusionItem(it) }
        // The last eight beats still belong to the sink after the UI has moved to B.
        if (realign && fusionPorts[p]?.mixing == true && p.mediaItemCount > 0 && p.isCurrentMediaItemSeekable) {
            // A same-millisecond seek can be optimized away by Media3.
            p.seekTo((p.currentPosition - 2L).coerceAtLeast(0L))
        }
    }

    private fun ownsFusion(pair: FusionPair): Boolean =
        fusionPair === pair && pair.player === playerInstance && pair.owners.isCurrent(playbackAuthorities) &&
            queueItemUids.getOrNull(pair.index) == pair.from && queueItemUids.getOrNull(pair.next) == pair.to &&
            audioFadeController.transitionMode == AudioTransitionMode.SMART &&
            _playMode.value == pair.mode && pair.mode != PlayMode.REPEAT_ONE &&
            !_sleepTimerState.value.waitingForTrackEnd

    private fun prepareFusion(
        p: ExoPlayer, current: Song, next: Song, index: Int, nextIndex: Int, remainingMs: Long,
    ): Boolean {
        if (audioFadeController.transitionMode != AudioTransitionMode.SMART ||
            _playMode.value == PlayMode.REPEAT_ONE || p.playbackParameters.speed != 1f ||
            current.stableKey == next.stableKey || current.isTrial || next.isTrial || !matchesCurrentMedia() ||
            !current.allowsAccountScopedMediaTools || !next.allowsAccountScopedMediaTools) return false
        val online = lazyOnlineQueueIndex != null
        val needsStream = !current.isLocal || !next.isLocal
        if (needsStream) {
            if (!online || (!current.isLocal && neteaseFusionUrl(current) == null) ||
                (!next.isLocal && next.source != MusicSource.NETEASE) ||
                unavailableQueueRow(next, nextIndex) != null) return false
        }
        val port = fusionPorts[p] ?: return false
        val from = queueItemUids.getOrNull(index) ?: return false
        val to = queueItemUids.getOrNull(nextIndex) ?: return false
        val cutoff = maxOf(7_000L, effectiveCrossfadeWindowMs(p.duration,
            audioFadeController.crossfadeDurationSeconds) + 1_000L)
        val prior = fusionPair
        var attempt = 0
        var compact = false
        if (prior != null && ownsFusion(prior) && prior.index == index && prior.next == nextIndex &&
            prior.from == from && prior.to == to) {
            if (port.mixing || port.offered.get() != null) return true
            if (prior.work?.isActive == true) {
                if (remainingMs > cutoff) return true
                cancelFusion()
                return false
            }
            if (prior.appended != null && p.currentMediaItemIndex == 0) {
                cancelFusion()
                return false
            }
            if (prior.retryAtMs <= 0L || SystemClock.elapsedRealtime() < prior.retryAtMs) return false
            attempt = prior.attempt + 1
            compact = port.reuse == "allocation" || port.reuse == "timeout" || port.reuse == "network"
        }
        if (prior != null) cancelFusion(realign = true)
        if (remainingMs <= cutoff || port.mixing ||
            !p.isCurrentMediaItemSeekable || p.duration < 15_000L || (online && p.mediaItemCount != 1)) return false
        // First let the audible stream fill. Do not compete with startup or
        // analyze each item that the listener rapidly skips through.
        if (p.currentPosition < 1_000L || (online && p.totalBufferedDuration < 8_000L &&
                p.bufferedPosition < p.duration - 1_000L)) return false
        val pair = FusionPair(p, port, from, to, index, nextIndex, online, _playMode.value,
            attempt,
            CrossfadeOwners(playbackAuthorities.owner(current), playbackAuthorities.owner(next)))
        fusionPair = pair
        port.renderedMs = 0L
        port.state = "planning"
        port.enteredMs = 0
        port.reuse = "none"
        port.prepareMs = 0
        port.strategy = "none"
        port.retries = attempt
        port.windowMs = 0L
        port.grid = "none"
        port.startMs = 0L
        port.lengthMs = 0L
        port.layerMs = -1
        port.dualMs = -1
        val began = SystemClock.elapsedRealtime()
        val durationUs = p.duration*1000L
        pair.work = scope.launch {
            var reason = "resolution"
            try {
                val ready = if (next.isLocal) next else liveNeighborAudioResolution(nextIndex, next)?.song
                    ?: next.takeIf { hasFreshPrefetchedStreamUrl(it,to) }
                    ?: remoteMusicRepository.resolvePlayback(next.copy(remoteStreamUrl=null)).song
                    ?: return@launch
                reason = "ineligible"
                if (!ownsFusion(pair) || ready.stableKey != next.stableKey || ready.isTrial ||
                    !ready.allowsAccountScopedMediaTools || ready.source != next.source) return@launch
                if (!ready.isLocal && neteaseFusionUrl(ready) == null) return@launch
                reason = "timeout"
                val result = withTimeoutOrNull(if (needsStream) 26_000L else 15_000L) {
                    // Mixed local/online pairs have no reusable two-stream identity.
                    val authority = if (needsStream) {
                        val stream = if (current.isLocal) ready else current
                        readNeighborAudioAuthority(stream) ?: return@withTimeoutOrNull null
                    } else null
                    val key = if (authority != null && !current.isLocal && !ready.isLocal) {
                        if (current.usesDedicatedPlaybackAccount != ready.usesDedicatedPlaybackAccount ||
                            readNeighborAudioAuthority(ready) != authority) return@withTimeoutOrNull null
                        val first = neighborAudioKey(current, authority) ?: return@withTimeoutOrNull null
                        val second = neighborAudioKey(ready, authority) ?: return@withTimeoutOrNull null
                        val rendition = fusionReuseKey(current, ready, durationUs, accountBound = true)
                            ?: return@withTimeoutOrNull null
                        accountFingerprint("fusion-grid2", authority, first, second, rendition)
                    } else null
                    if (!ownsFusion(pair)) return@withTimeoutOrNull null
                    fusionPreparation.prepare(current, ready, durationUs, key, attempt, remainingMs,
                        port.playable, compact) { ownsFusion(pair) }
                } ?: return@launch
                if (!ownsFusion(pair)) return@launch
                reason = result.origin
                port.reuse = result.origin
                port.grid = result.grid
                port.prepareMs = SystemClock.elapsedRealtime() - began
                val offer = result.offer
                if (offer == null && result.windowMs <= 0L) return@launch
                reason = "stale"
                if (currentQueueIndex() != index || !matchesCurrentMedia() ||
                    p.duration - p.currentPosition <= cutoff || p.playbackParameters.speed != 1f ||
                    audioFadeController.isOverlapCrossfadeActive || _qualitySwitching.value ||
                    p.playbackState !in listOf(Player.STATE_READY, Player.STATE_BUFFERING) ||
                    peekNextTrackForCrossfade(p)?.first != nextIndex ||
                    (online && (p.mediaItemCount != 1 || p.currentMediaItemIndex != 0 ||
                        queueSongs.getOrNull(index)?.remoteStreamUrl != current.remoteStreamUrl))) return@launch
                if (offer == null) {
                    pair.adaptiveWindowMs = minOf(result.windowMs, p.duration / 3)
                    port.windowMs = pair.adaptiveWindowMs
                    port.strategy = "window"
                    port.state = "adaptive_window"
                    return@launch
                }
                reason = "late"
                if (!port.playable || !offer.time.canEnter(p.currentPosition * 1000L)) return@launch
                if (online) {
                    val nextItemUid = queueItemUidAt(nextIndex) ?: return@launch
                    val identity = primaryPlayback.identity(ready, nextItemUid)
                    val item = ready.buildPlaybackItem(identity, resolveCachedStreamKeySync(ready))
                    pair.appendedIdentity = identity
                    pair.appended = ready
                    p.addMediaItem(item)
                    // Shuffle belongs to the logical queue. Media3 must consume these two
                    // physical periods in order, while its exposed shuffle setting stays on.
                    if (pair.mode == PlayMode.SHUFFLE) {
                        p.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(
                            intArrayOf(0, 1), 0L))
                    }
                    if (!ownsFusion(pair) || p.currentMediaItemIndex != 0 || p.nextMediaItemIndex != 1 ||
                        p.getMediaItemAt(1).primaryMedia() != identity) {
                        if (fusionPair === pair) cancelFusion()
                        return@launch
                    }
                }
                audioFadeController.releasePreArmedIncoming()
                port.startMs = offer.time.startUs / 1000
                port.lengthMs = offer.time.lengthUs / 1000
                port.strategy = when {
                    offer.layers != null -> {
                        port.dualMs = offer.layers.dualMs
                        port.layerMs = offer.layers.lastMs - offer.layers.firstMs
                        if (result.grid == "none") port.grid = "${offer.time.bpmA.toInt()}-${offer.time.bpmB.toInt()}"
                        "groove"
                    }
                    offer.time.native -> "adaptive"
                    else -> "phrase"
                }
                port.windowMs = offer.time.savedUs / 1000L
                port.state = "armed"
                port.offered.set(offer)
                Log.i(TAG, "Fusion ready online=$online startMs=${offer.time.startUs/1000} durationMs=${offer.time.lengthUs/1000} resumeMs=${offer.time.resumeUs/1000}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reason = if (e is java.io.IOException && needsStream) "network" else "analysis"
                Log.i(TAG,"Fusion unavailable online=$online reason=${e.javaClass.simpleName}")
            } finally {
                if (ownsFusion(pair) && port.state == "planning") {
                    port.reuse = reason
                    port.prepareMs = SystemClock.elapsedRealtime() - began
                    val retry = fusionRetryDelayMs(reason, attempt, p.duration - p.currentPosition, cutoff)
                    if (retry != null) pair.retryAtMs = SystemClock.elapsedRealtime() + retry
                    port.state = if (retry == null) "fallback" else "waiting"
                }
            }
        }
        return true
    }

    /** Consume the original next item exactly once. No artificial queue entries or listener events. */
    private fun commitFusion(p: ExoPlayer, item: MediaItem?, reason: Int): Boolean {
        val pair = fusionPair ?: return false
        if (!ownsFusion(pair) || p !== pair.player || reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
            (pair.online && (pair.appendedIdentity == null || item?.primaryMedia() != pair.appendedIdentity)) ||
            p.currentMediaItemIndex != (if (pair.online) 1 else pair.next) ||
            queueItemUids.getOrNull(pair.next) != pair.to || queueSongs.getOrNull(pair.next)?.stableKey != item?.mediaId) {
            cancelFusion()
            return false
        }
        fusionPair = null
        pair.work?.cancel()
        pair.port.disarm()
        val resolved = pair.appended
        val mixed = pair.port.mixing || pair.port.joins > pair.joinsBefore
        if (!mixed && resolved == null) return false
        if (resolved != null && p.currentMediaItemIndex == 1) {
            if (pair.mode == PlayMode.SHUFFLE && _playMode.value == PlayMode.SHUFFLE &&
                !onlineShuffleNavigator.commitReserved(queueSongs.size, pair.index, pair.next)) {
                // Preserve the actual physical selection even after an external history edit.
                onlineShuffleNavigator.select(queueSongs.size, pair.index, pair.next)
            }
            advanceLazyOnlineQueueRequest(preserveNeteaseKey = resolved.stableKey)
            lazyOnlineQueueIndex = pair.next
            queueSongs[pair.next] = resolved
            markQueueUrlResolved(pair.to, resolved)
            _currentSong.value = resolved
            _queue.value = queueSongs.toList()
            resetPerTrackRecoveryStateOnPromotion()
            scope.launch {
                kotlinx.coroutines.yield()
                if (playerInstance === p && lazyOnlineQueueIndex == pair.next && p.mediaItemCount == 2 &&
                    p.currentMediaItemIndex == 1 && matchesCurrentMedia() && queueItemUids.getOrNull(pair.next) == pair.to) {
                    p.removeMediaItem(0)
                    prefetchOnlineQueueAround(pair.next)
                }
            }
        }
        preservedTransitionPositionMs = p.currentPosition.coerceAtLeast(0L)
        if (mixed) Log.i(TAG, "Fusion transition online=${pair.online} positionMs=$preservedTransitionPositionMs")
        return true
    }

    internal fun sessionQueueIndex(physicalIndex: Int): Int =
        fusionPair?.takeIf { physicalIndex == 1 && it.appended != null }?.next ?: physicalIndex

    private fun peekNextTrackForCrossfade(p: ExoPlayer): Pair<Int, Song>? {
        if (queueSongs.size <= 1) return null
        val lazyIndex = lazyOnlineQueueIndex
        if (lazyIndex != null) {
            if (lazyIndex !in queueSongs.indices) return null
            val nextIndex = if (_playMode.value == PlayMode.SHUFFLE) {
                if (audioFadeController.transitionMode == AudioTransitionMode.SMART)
                    onlineShuffleNavigator.reserveNext(queueSongs.size, lazyIndex) ?: return null
                else onlineShuffleNavigator.knownNeighbors(queueSongs.size, lazyIndex, 1).next.firstOrNull()
                    ?: return null
            } else {
                nextOnlineQueueIndex(queueSongs.size, lazyIndex)
            }
            return queueSongs.getOrNull(nextIndex)?.let { nextIndex to it }
        }
        val currentIndex = p.currentMediaItemIndex
        val timeline = p.currentTimeline
        if (timeline.isEmpty || currentIndex !in 0 until timeline.windowCount) return null
        val nextIndex = timeline.getNextWindowIndex(currentIndex, p.repeatMode, p.shuffleModeEnabled)
            .takeUnless { it == C.INDEX_UNSET } ?: return null
        return queueSongs.getOrNull(nextIndex)?.let { nextIndex to it }
    }

    /**
     * Zero-splice dual-deck A/B equal-power crossfade scheduler:
     * - Pre-arms the **incoming** track on a second Media3 deck (~3.5 s before overlap).
     * - At trigger time, promotes the pre-armed incoming deck to primary while the outgoing track
     *   continues playing untouched on its original AudioTrack (`1 -> 0`).
     */
    private fun evaluateCrossfadeWindow(p: ExoPlayer): Long? {
        if (!audioFadeController.enabled || audioFadeController.isOverlapCrossfadeActive ||
            audioFadeController.isFadingOutToPause || _onlineTransitionPending.value || _qualitySwitching.value
        ) {
            return null
        }
        val durationMs = p.duration.coerceAtLeast(0L)
        val positionMs = p.currentPosition.coerceAtLeast(0L)
        if (durationMs <= 0L) return null
        val currentIndex = currentQueueIndex()
        val currentSong = queueSongs.getOrNull(currentIndex)
        val nextPair = peekNextTrackForCrossfade(p)
        val eligible = shouldCrossfadeTracks(
            mode = audioFadeController.transitionMode,
            current = currentSong,
            next = nextPair?.second,
            playMode = _playMode.value,
            currentIndex = currentIndex,
            nextIndex = nextPair?.first ?: currentIndex,
            durationMs = durationMs,
            requestedSeconds = audioFadeController.crossfadeDurationSeconds,
            playlistKey = _queuePlaylistKey.value,
            sleepWaitingForTrackEnd = _sleepTimerState.value.waitingForTrackEnd,
        )
        if (!eligible || nextPair == null || currentSong == null) {
            if (fusionPair != null) cancelFusion(realign = true)
            audioFadeController.releasePreArmedIncoming()
            audioFadeController.updateFallbackOutroEnvelope(p, positionMs, durationMs, eligibleForCrossfade = false)
            return null
        }
        val (nextIndex, nextSong) = nextPair
        val owners = CrossfadeOwners(playbackAuthorities.owner(currentSong), playbackAuthorities.owner(nextSong))
        val remainingMs = (durationMs - positionMs).coerceAtLeast(0L)
        if (prepareFusion(p,currentSong,nextSong,currentIndex,nextIndex,remainingMs)) return null
        val overlapMs = fusionPair?.takeIf {
            it.adaptiveWindowMs > 0 && it.index == currentIndex && it.next == nextIndex && ownsFusion(it)
        }?.adaptiveWindowMs ?: effectiveCrossfadeWindowMs(durationMs, audioFadeController.crossfadeDurationSeconds)
        if (overlapMs <= 0L) return null
        val wakeHorizonMs = overlapMs + CROSSFADE_ONLINE_PREFETCH_LEAD_MS
        val msUntilLead = remainingMs - wakeHorizonMs
        if (msUntilLead > 0L) {
            return if (msUntilLead <= BACKGROUND_PLAYING_INTERVAL_MS) {
                msUntilLead.coerceAtLeast(PlaybackClockCadence.PLAYING_INTERVAL_MS)
            } else {
                null
            }
        }

        val lazyIndex = lazyOnlineQueueIndex
        if (lazyIndex != null && !nextSong.isLocal &&
            nextSong.source != MusicSource.SPOTIFY && unavailableQueueRow(nextSong, nextIndex) == null
        ) {
            val nextUid = queueItemUids.getOrNull(nextIndex)
            val hasFreshUrl = hasFreshPrefetchedStreamUrl(nextSong, nextUid)
            val alreadyCached = nextUid != null && neighborAudioResolutions[nextUid]?.isUsableFor(nextSong) == true
            if (!hasFreshUrl && !alreadyCached && pendingQueuePrefetch.isEmpty()) {
                if (nextSong.remoteStreamUrl != null && nextUid != null) {
                    queueSongs[nextIndex] = nextSong.restoredQueueMetadata().copy(remoteStreamUrl = null)
                    queueUrlResolvedAtMs.remove(nextUid)
                }
                prefetchOnlineQueueAround(lazyIndex)
            }
        }

        val triggerPositionMs = (durationMs - overlapMs).coerceAtLeast(0L)
        val msUntilLeadTarget = (triggerPositionMs - positionMs).coerceAtLeast(0L)
        if (msUntilLeadTarget > CROSSFADE_PREWARM_LEAD_MS) {
            return (msUntilLeadTarget - CROSSFADE_PREWARM_LEAD_MS).coerceIn(
                PlaybackClockCadence.PLAYING_INTERVAL_MS,
                BACKGROUND_PLAYING_INTERVAL_MS,
            )
        }

        val currentUid = queueItemUids.getOrNull(currentIndex) ?: p.currentMediaItem?.mediaId.orEmpty()
        val nextUid = queueItemUids.getOrNull(nextIndex) ?: nextSong.stableKey
        val effectiveOverlapMs = remainingMs.coerceAtLeast(500L)

        if (lazyIndex == null) {
            val incomingKey = "local:$currentUid->$nextUid:$nextIndex:$overlapMs:${p.shuffleModeEnabled}:${p.repeatMode}"
            if (!audioFadeController.isIncomingPreparedFor(incomingKey) &&
                !audioFadeController.hasFailedPrepareFor(incomingKey)
            ) {
                val mediaItems = List(p.mediaItemCount) { idx -> p.getMediaItemAt(idx) }
                val shuffleCopy = p.shuffleModeEnabled
                val repeatCopy = p.repeatMode
                audioFadeController.prepareIncomingDeck(
                    key = incomingKey,
                    owners = owners,
                    prepareDeck = { deck ->
                        deck.setMediaItems(mediaItems, nextIndex, 0L)
                        deck.shuffleModeEnabled = shuffleCopy
                        deck.repeatMode = repeatCopy
                    },
                    buildIncomingDeck = { buildDeckPlayer(attachAsPrimary = false) },
                )
            }
            if (positionMs >= triggerPositionMs) {
                val started = audioFadeController.beginOverlapCrossfade(
                    key = incomingKey,
                    owners = owners,
                    outgoing = p,
                    overlapMs = effectiveOverlapMs,
                    promoteIncoming = promoteLocal@{ bundle ->
                        val incoming = bundle.player
                        if (!sharedAudioFocus.acquireFocus()) {
                            Log.w(TAG, "Local crossfade promotion aborted: AudioFocus unavailable")
                            return@promoteLocal false
                        }
                        listeningIntent(ListeningEndReason.FINISHED)
                        resetPerTrackRecoveryStateOnPromotion()
                        crossfadeAdvancingTrack = true
                        syncCrossfadeForegroundHold()
                        val promotedOk = try {
                            promoteCrossfadeIncomingDeck(p, bundle, startImmediately = true)
                        } finally {
                            crossfadeAdvancingTrack = false
                            syncCrossfadeForegroundHold()
                        }
                        if (!promotedOk) return@promoteLocal false
                        val nextItem = incoming.currentMediaItem
                        spectrumProcessor.setMediaIdentity(
                            nextItem?.mediaId.orEmpty(),
                            nextItem?.localConfiguration?.uri?.toString().orEmpty(),
                        )
                        updateCurrentSong()
                        _positionMs.value = 0L
                        _durationMs.value = incoming.duration.coerceAtLeast(nextSong.durationMs).coerceAtLeast(0L)
                        _isPlaying.value = incoming.isPlaying || incoming.playWhenReady
                        publishMiniPlayPause(incoming)
                        persistCurrentQueue(0L)
                        true
                    },
                    onOverlapFinished = { applyAudioDecoderPolicy(forceReapply = false) },
                )
                if (started) return null
                audioFadeController.updateFallbackOutroEnvelope(p, positionMs, durationMs, eligibleForCrossfade = true)
                return AUDIO_FADE_OUTRO_TICK_MS
            }
        } else if (unavailableQueueRow(nextSong, nextIndex) == null && nextSong.source != MusicSource.SPOTIFY) {
            val onlineCached = nextUid.let { neighborAudioResolutions[it]?.takeIf { res -> res.isUsableFor(nextSong) } }
            val readySong = when {
                nextSong.isLocal -> nextSong
                nextSong.source == MusicSource.PLUGIN -> null
                nextSong.source == MusicSource.QQ -> onlineCached?.let {
                    authorizedQqQueueSong(nextSong, it.song, queueSongs, it.owner.revision, qqPlaybackAccountRevision)
                }
                onlineCached != null -> onlineCached.song
                hasFreshPrefetchedStreamUrl(nextSong, queueItemUids.getOrNull(nextIndex)) -> nextSong
                else -> null
            }
            if (readySong?.isTrial == true) {
                audioFadeController.releasePreArmedIncoming()
                return null
            }
            val readyCacheKey = onlineCached?.cacheKey
            val incomingKey = readySong?.let {
                // The fade controller logs this key. Never include signed URLs or local paths.
                val stream = accountFingerprint(it.remoteStreamUrl ?: it.path.orEmpty(), readyCacheKey.orEmpty())
                "online:$currentUid->$nextUid:$stream:$overlapMs"
            }
            if (readySong != null && incomingKey != null &&
                !audioFadeController.isIncomingPreparedFor(incomingKey) &&
                !audioFadeController.hasFailedPrepareFor(incomingKey)
            ) {
                val mediaItem = readySong.toMediaItem(nextIndex, readyCacheKey ?: resolveCachedStreamKeySync(readySong))
                val repeatCopy = if (_playMode.value == PlayMode.REPEAT_ONE) {
                    Player.REPEAT_MODE_ONE
                } else {
                    Player.REPEAT_MODE_OFF
                }
                audioFadeController.prepareIncomingDeck(
                    key = incomingKey,
                    owners = owners,
                    prepareDeck = { deck ->
                        deck.setMediaItem(mediaItem, 0L)
                        deck.repeatMode = repeatCopy
                    },
                    buildIncomingDeck = { buildDeckPlayer(attachAsPrimary = false) },
                )
            }
            if (readySong != null && incomingKey != null && audioFadeController.hasFailedPrepareFor(incomingKey)) {
                queueItemUids.getOrNull(nextIndex)?.let { uid ->
                    queueUrlResolvedAtMs.remove(uid)
                    neighborAudioResolutions.remove(uid)
                }
            }
            if (positionMs >= triggerPositionMs) {
                if (readySong != null && incomingKey != null) {
                    val started = audioFadeController.beginOverlapCrossfade(
                        key = incomingKey,
                        owners = owners,
                        outgoing = p,
                        overlapMs = effectiveOverlapMs,
                        promoteIncoming = promote@{ bundle ->
                            val incoming = bundle.player
                            if (queueItemUids.getOrNull(nextIndex) != nextUid ||
                                (onlineCached != null && (neighborAudioResolutions[nextUid] !== onlineCached ||
                                    !onlineCached.isUsableFor(nextSong)))
                            ) return@promote false
                            // Confirm OS AudioFocus BEFORE advancing shuffle cursor or mutating queue state.
                            if (!sharedAudioFocus.acquireFocus()) {
                                Log.w(TAG, "Online crossfade promotion aborted: AudioFocus unavailable")
                                return@promote false
                            }
                            val committedNext = if (_playMode.value == PlayMode.SHUFFLE) {
                                onlineShuffleNavigator.next(queueSongs.size, lazyIndex)
                            } else {
                                nextIndex
                            }
                            if (committedNext !in queueSongs.indices || committedNext != nextIndex) {
                                return@promote false
                            }
                            listeningIntent(ListeningEndReason.FINISHED)
                            val committedUid = queueItemUids.getOrNull(committedNext)
                            val promotion = advanceLazyOnlineQueueRequest(
                                preserveNeteaseKey = readySong.stableKey, pendingStart = PlaybackStart(sharedAudioFocus),
                            )
                            lazyOnlineQueueIndex = committedNext
                            queueSongs[committedNext] = readySong
                            markQueueUrlResolved(committedUid, readySong)
                            _queue.value = queueSongs.toList()
                            _currentSong.value = readySong
                            prefetchNavigationRevision.value++
                            _positionMs.value = 0L
                            _durationMs.value = incoming.duration.coerceAtLeast(readySong.durationMs).coerceAtLeast(0L)
                            resetPerTrackRecoveryStateOnPromotion()
                            crossfadeAdvancingTrack = true
                            syncCrossfadeForegroundHold()
                            val promotedOk = try {
                                promoteCrossfadeIncomingDeck(p, bundle, startImmediately = true)
                            } finally {
                                crossfadeAdvancingTrack = false
                                primaryPlayback.finishStart(promotion)
                                _onlineTransitionPending.value = false
                                miniReplacementRequest = null
                                syncCrossfadeForegroundHold()
                            }
                            if (!promotedOk) return@promote false
                            _isPlaying.value = incoming.isPlaying || incoming.playWhenReady
                            publishMiniPlayPause(incoming)
                            val nextItem = incoming.currentMediaItem
                            spectrumProcessor.setMediaIdentity(
                                nextItem?.mediaId.orEmpty(),
                                nextItem?.localConfiguration?.uri?.toString().orEmpty(),
                            )
                            startPlaybackService()
                            persistCurrentQueue(0L)
                            prefetchOnlineQueueAround(committedNext)
                            true
                        },
                        onOverlapFinished = { applyAudioDecoderPolicy(forceReapply = false) },
                    )
                    if (started) return null
                }
                audioFadeController.updateFallbackOutroEnvelope(p, positionMs, durationMs, eligibleForCrossfade = true)
                return AUDIO_FADE_OUTRO_TICK_MS
            }
        } else if (positionMs >= triggerPositionMs) {
            audioFadeController.updateFallbackOutroEnvelope(p, positionMs, durationMs, eligibleForCrossfade = true)
            return AUDIO_FADE_OUTRO_TICK_MS
        }

        val msUntilEffectiveTrigger = (triggerPositionMs - positionMs).coerceAtLeast(0L)
        return when {
            msUntilEffectiveTrigger <= 500L -> 16L
            msUntilEffectiveTrigger <= 1_600L -> AUDIO_FADE_OUTRO_TICK_MS
            else -> 100L
        }
    }

    /**
     * Resets per-track error/retry state that `onMediaItemTransition` and `STATE_READY` skipped
     * because the pre-armed incoming crossfade deck prepared before becoming `playerInstance`.
     */
    private fun resetPerTrackRecoveryStateOnPromotion() {
        playbackFailureNotices.clear()
        onlineRefreshAttemptKey = null
        onlineRefreshAttemptCount = 0
        offloadFallbackSongKey = null
        softwareFallbackSongKey = null
        pendingResumeSeekTarget = null
        pendingResumeSeekIssued = false
        stallWatchRecoveryAttempts = 0
        consecutiveLocalErrorSkips = 0
        prematureEndRecoveryKey = null
        prematureEndRecoveryCount = 0
        resetStallWatchdog()
    }

    private fun evaluatePlaybackStallWatchdog(p: ExoPlayer) {
        if (playerInstance !== p) return
        val song = _currentSong.value ?: run {
            resetStallWatchdog()
            return
        }
        val key = "${song.stableKey}:${p.playbackState}"
        val now = SystemClock.elapsedRealtime()
        val liveBuffered = p.bufferedPosition.coerceAtLeast(0L)
        if (stallWatchKey != key || stallWatchStartMs <= 0L) {
            stallWatchKey = key
            stallWatchStartMs = now
            stallWatchLastBufferedMs = liveBuffered
            return
        }
        if (p.playbackState == Player.STATE_BUFFERING && liveBuffered >= stallWatchLastBufferedMs + 500L) {
            // Buffer is genuinely downloading; reset stall timer cleanly.
            stallWatchStartMs = now
            stallWatchLastBufferedMs = liveBuffered
            return
        }
        val recoveryInFlight = _onlineTransitionPending.value || _qualitySwitching.value ||
            pendingQueueResolution?.isActive == true || emptyTimelineResumeJob?.isActive == true ||
            startupRestoreJob?.isActive == true
        val action = detectPlaybackStallAction(
            isLocal = song.isLocal,
            playWhenReady = p.playWhenReady,
            isPlaying = p.isPlaying,
            playbackState = p.playbackState,
            suppressed = p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            fadingOutToPause = audioFadeController.isFadingOutToPause,
            recoveryInFlight = recoveryInFlight,
            stalledElapsedMs = (now - stallWatchStartMs).coerceAtLeast(0L),
            hasPlayerError = p.playerError != null,
            hasMediaItem = p.mediaItemCount > 0,
        )
        if (action == PlaybackStallAction.NONE) return
        if (stallWatchRecoveryAttempts >= 2) return
        stallWatchRecoveryAttempts++
        resetStallWatchdog()
        val savedPos = maxOf(p.currentPosition.coerceAtLeast(0L), _positionMs.value).coerceAtLeast(0L)
        when (action) {
            PlaybackStallAction.REFRESH_ONLINE_URL -> {
                Log.w(TAG, "Playback stalled in STATE_BUFFERING at ${savedPos}ms; refreshing online stream")
                scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
                val notice = playbackFailureNotices.beginRecovery("缓冲超时，正在重新连接...")
                remoteMusicRepository.invalidatePlaybackCache(song)
                if (!refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = savedPos)) {
                    playbackFailureNotices.finishRecovery(notice)
                }
            }
            PlaybackStallAction.RECOVER_STALLED_READY -> {
                Log.w(TAG, "Playback frozen in STATE_READY (!isPlaying) at ${savedPos}ms; recovering deck")
                if (!song.isLocal) {
                    scope.launch(Dispatchers.IO) { httpClients.evictIdleConnections() }
                    val notice = playbackFailureNotices.beginRecovery("正在恢复播放...")
                    remoteMusicRepository.invalidatePlaybackCache(song)
                    if (refreshExpiredOnlineUrl(p, notice, forceResume = true, overridePositionMs = savedPos)) {
                        return
                    }
                    playbackFailureNotices.finishRecovery(notice)
                }
                pendingResumeSeekTarget = (song.stableKey to savedPos).takeIf { savedPos > 1_500L }
                pendingResumeSeekIssued = false
                val hadHold = _onlineTransitionPending.value
                _onlineTransitionPending.value = true
                internalFocusToggleDepth++
                try {
                    p.pause()
                    p.prepare()
                    if (savedPos > 0L && p.isCurrentMediaItemSeekable) p.seekTo(savedPos)
                    audioFadeController.armResumeFadeIn(p, AUDIO_FADE_RESUME_MS)
                    startOrResumePlayer(p, prepareIfIdle = true)
                    startPendingFadeIfCurrent(p)
                } finally {
                    internalFocusToggleDepth--
                    if (!hadHold) _onlineTransitionPending.value = false
                }
            }
            PlaybackStallAction.NONE -> Unit
        }
    }

    private fun publishPlayingProgress(p: ExoPlayer, background: Boolean = false) {
        if (!matchesCurrentMedia()) return
        if (!background || _positionMs.subscriptionCount.value > 0) {
            syncUiPositionIfSafe(p)
        }
        val now = SystemClock.elapsedRealtime()
        val persistInterval = if (background) BACKGROUND_PROGRESS_PERSIST_INTERVAL_MS else PROGRESS_PERSIST_INTERVAL_MS
        if (now - lastProgressSaveMonotonicMs >= persistInterval) {
            flushPendingStats(songStableKey = _currentSong.value?.stableKey, player = p)
        }
    }

    /** Read on the player thread by `dumpsys activity service`; never creates a player. */
    internal fun describePlaybackRuntime(): String {
        val p = playerInstance
        val port = p?.let(fusionPorts::get)
        val vm = Runtime.getRuntime()
        val heapHeadroom = vm.maxMemory() - vm.totalMemory() + vm.freeMemory()
        return "mode=${audioFadeController.transitionMode} fusion=${port?.state} fusionMs=${port?.renderedMs} " +
            "fusionEntryMs=${port?.enteredMs} fusionResult=${port?.reuse} fusionPrepMs=${port?.prepareMs} " +
            "heapMaxMiB=${vm.maxMemory() shr 20} heapAvailableMiB=${heapHeadroom shr 20} " +
            "fusionStrategy=${port?.strategy} fusionRetries=${port?.retries} fusionWindowMs=${port?.windowMs} " +
            "fusionStartMs=${port?.startMs} fusionLengthMs=${port?.lengthMs} fusionGrid=${port?.grid} " +
            "fusionLayerMs=${port?.layerMs} fusionDualMs=${port?.dualMs} " +
            "fusionJoins=${port?.joins} fusionPcm=${port?.playable} elapsedMs=${SystemClock.elapsedRealtime()} uptimeMs=${SystemClock.uptimeMillis()} " +
            "serviceAttached=$playbackServiceAttached playerPresent=${p != null} " +
            "uiPlaying=${_isPlaying.value} uiPositionMs=${_positionMs.value} uiDurationMs=${_durationMs.value} " +
            "clockIntervalMs=$positionTickerIntervalMs clockChecks=$positionTickerChecks " +
            "clockIdleSamplesSkipped=$positionTickerIdleSamplesSkipped listeningSequence=$listeningInputSequence " +
            "transitionPending=${_onlineTransitionPending.value} crossfadeHold=${_crossfadeForegroundHold.value} interruptionPending=${_interruptionResumePending.value} " +
            "lastPause=$lastPauseReason@$lastPauseEventElapsedMs focus=[${sharedAudioFocus.describeState()}] " +
            if (p == null) "" else "state=${p.playbackState} playWhenReady=${p.playWhenReady} " +
                "isPlaying=${p.isPlaying} suppression=${p.playbackSuppressionReason} " +
                "positionMs=${p.currentPosition} durationMs=${p.duration} bufferedPositionMs=${p.bufferedPosition} " +
                "mediaItems=${p.mediaItemCount} currentIdentityMatches=${p.currentMediaItem?.mediaId == _currentSong.value?.stableKey} " +
                "gain=${p.volume} overlap=${audioFadeController.isOverlapCrossfadeActive} ramp=${audioFadeController.isRampActive} " +
                "pausing=${audioFadeController.isFadingOutToPause} audioSession=${p.audioSessionId} " +
                "rendered=${p.audioDecoderCounters?.renderedOutputBufferCount} decoder=${_activeAudioDecoder.value?.kind} " +
                "visualObserver=${spectrumProcessor.hasActiveObserver} offloadDeferred=${activeAudioRenderer?.offloadDeferred} " +
                "${activeAudioRenderer?.outputDiagnostics?.describe().orEmpty()} errorCode=${p.playerError?.errorCode ?: 0}"
    }

    /** Confirm a fresh checkpoint before backup reads a coherent database snapshot. */
    suspend fun flushForLocalBackup() = listeningManagementMutex.withLock {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            val before = captureListeningState()
            submitListening(before, listeningClock.now(), ListeningBoundary(UUID.randomUUID().toString(), ListeningBoundaryKind.CHECKPOINT, before))
            listeningRecorder.flush()
            playerInstance?.let { flushPendingStats(_currentSong.value?.stableKey, it)?.await() }
            persistCurrentQueue()?.await()
        }
    }

    private fun flushPendingStats(songStableKey: String?, player: ExoPlayer): Deferred<Unit>? {
        val index = currentQueueIndex()
        val currentKey = queueSongs.getOrNull(index)?.stableKey
        val position = effectiveSavedPositionMs(player)
        if (index < 0) return null
        lastProgressSaveMonotonicMs = SystemClock.elapsedRealtime()
        return checkpointWriter.enqueue {
            if (index >= 0) {
                playbackSessionRepository.saveProgress(index, position, currentKey)
            }
        }
    }

    private fun startPlaybackService() {
        if (playbackServiceAttached) return // Media3 already owns the notification/service.
        try {
            ContextCompat.startForegroundService(
            context,
            Intent(context, PlaybackService::class.java),
            )
        } catch (error: IllegalStateException) {
            if (Build.VERSION.SDK_INT < 31 || error !is ForegroundServiceStartNotAllowedException) throw error
            Log.w(TAG, "Background playback service start rejected", error)
            onPlaybackServiceStartRejected()
        }
    }

    internal fun onPlaybackServiceStartRejected() {
        qqVipAdvance?.cancel(wholeSelection = true)
        historyPlaybackIntentEpoch++
        interruptionHandler?.cancelResume()
        primaryPlayback.finishStart(lazyOnlineQueueRequest)
        pausedByAudioFocusLoss = false
        recordPauseDiagnostic("fgs_start_rejected", playerInstance)
        _onlineTransitionPending.value = false
        crossfadeAdvancingTrack = false
        audioFadeController.cancelAll(playerInstance, restoreVolume = true)
        syncCrossfadeForegroundHold()
        playerInstance?.pause()
        sharedAudioFocus.abandonFocus()
        _isPlaying.value = false
        miniReplacementRequest = null
        publishMiniPlayPause()
        persistCurrentQueue()
        playbackFailureNotices.report("后台播放启动受限，请点击播放重试")
    }

    /**
     * Recovers once from hardware DSP offload / dead AudioTrack / vendor HW codec failures at the
     * exact current position by disabling offload (and falling back to software decoder on codec
     * errors) before surfacing a failure.
     */
    private fun tryRecoverDecoderOrAudioSinkError(
        p: ExoPlayer,
        song: Song?,
        error: PlaybackException,
    ): Boolean {
        val songKey = song?.stableKey ?: return false
        val isAudioSinkError = error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
        val isCodecError = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
        if (!isAudioSinkError && !isCodecError) return false
        val canTryOffloadFallback = offloadFallbackSongKey != songKey
        val canTrySwFallback = isCodecError && softwareFallbackSongKey != songKey
        if (!canTryOffloadFallback && !canTrySwFallback) return false

        offloadFallbackSongKey = songKey
        if (isCodecError) softwareFallbackSongKey = songKey
        val resumeAt = maxOf(p.currentPosition, _positionMs.value).coerceAtLeast(0L)
        val shouldResume = p.playWhenReady && !suppressPendingAutoplay
        Log.w(TAG, "Recovering from ${error.errorCodeName} via offloadDisabled=true swFallback=$isCodecError at ${resumeAt}ms")
        val hadHold = _onlineTransitionPending.value
        if (shouldResume) _onlineTransitionPending.value = true
        try {
            applyAudioDecoderPolicy(forceReapply = isCodecError)
            preservedTransitionPositionMs = resumeAt
            p.seekTo(p.currentMediaItemIndex.coerceAtLeast(0), resumeAt)
            p.prepare()
            if (shouldResume) {
                startOrResumePlayer(p, prepareIfIdle = false)
                startPlaybackService()
            }
        } finally {
            if (shouldResume && !hadHold) _onlineTransitionPending.value = false
        }
        return true
    }

    /**
     * Handles missing, moved, corrupt, or permission-denied local files: tries one MediaStore
     * re-lookup, prompts clearly on storage permission denial, and skips to the next valid track
     * during continuous playback (bounded by [MAX_LOCAL_CONSECUTIVE_SKIPS]).
     */
    private fun handleLocalPlaybackError(
        p: ExoPlayer,
        song: Song,
        error: PlaybackException,
    ) {
        val isPermissionDenied = error.cause is SecurityException || error.cause?.cause is SecurityException
        if (isPermissionDenied) {
            _isPlaying.value = false
            playbackFailureNotices.report("缺少本地音频访问权限，请重新授予音频权限后重试")
            endListening(ListeningEndReason.PLAYBACK_ERROR)
            sharedAudioFocus.abandonFocus()
            return
        }
        val continuation = PlaybackStart(sharedAudioFocus).takeIf { p.playWhenReady && !suppressPendingAutoplay }
        val shouldContinue = continuation != null
        val index = currentQueueIndex()
        val itemUid = queueItemUids.getOrNull(index)
        val request = lazyOnlineQueueRequest
        val holdForeground = shouldContinue && !suppressPendingAutoplay
        if (holdForeground) _onlineTransitionPending.value = true
        _isPlaying.value = false
        scope.launch {
            try {
                val rebound = try {
                    val fresh = musicRepository.loadSongsForPlayback(forceRefresh = true)
                    fresh.firstOrNull { it.id == song.id }
                        ?: song.path?.takeIf(String::isNotBlank)?.let { oldPath ->
                            fresh.firstOrNull { it.path == oldPath }
                        }
                        ?: fresh.firstOrNull {
                            it.title == song.title && it.artist == song.artist &&
                                kotlin.math.abs(it.durationMs - song.durationMs) <= 2_000L
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (playerInstance !== p || request != lazyOnlineQueueRequest) return@launch
                val liveIndex = itemUid?.let { currentQueueItemIndex(queueItemUids, currentQueueIndex(), it) }
                    ?: index.takeIf { it in queueSongs.indices }
                if (rebound != null && rebound.id != song.id && liveIndex != null) {
                    queueSongs[liveIndex] = rebound
                    _queue.value = queueSongs.toList()
                    _currentSong.value = rebound
                    val mediaIndex = if (lazyOnlineQueueIndex != null) 0 else liveIndex
                    if (lazyOnlineQueueIndex != null || mediaIndex >= p.mediaItemCount) {
                        p.setMediaItem(rebound.toMediaItem(liveIndex), 0L)
                    } else {
                        p.replaceMediaItem(mediaIndex, rebound.toMediaItem(liveIndex))
                        p.seekTo(mediaIndex, 0L)
                    }
                    p.prepare()
                    if (continuation != null && !suppressPendingAutoplay &&
                        startOrResumePlayer(p, prepareIfIdle = false, stillAuthorized = continuation::isAuthorized)) {
                        startPlaybackService()
                    }
                    return@launch
                }
                val message = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                        "找不到本地音频文件「${song.title}」，可能已被移动或删除"
                    else ->
                        "本地音频「${song.title}」无法解码或已损坏"
                }
                if (continuation?.isAuthorized() == true && !suppressPendingAutoplay && queueSongs.size > 1 && consecutiveLocalErrorSkips < MAX_LOCAL_CONSECUTIVE_SKIPS) {
                    consecutiveLocalErrorSkips++
                    AppNoticeCenter.post("$message，已自动跳过", failure = true)
                    next()
                } else {
                    recordPauseDiagnostic("local_playback_error", p)
                    playbackFailureNotices.report(message)
                    endListening(ListeningEndReason.PLAYBACK_ERROR)
                    sharedAudioFocus.abandonFocus()
                }
            } finally {
                if (holdForeground && request == lazyOnlineQueueRequest) {
                    _onlineTransitionPending.value = false
                }
            }
        }
    }

    /** 网易云及各在线源直链过期或切网瞬断时自动刷新并从原进度续播（单曲最多重试 3 轮）。 */
    private fun refreshExpiredOnlineUrl(
        p: ExoPlayer,
        notice: PlaybackFailureNotices.Ticket,
        forceResume: Boolean = false,
        overridePositionMs: Long? = null,
        interruptionCheck: (() -> Boolean)? = null,
    ): Boolean {
        val index = currentQueueIndex()
        val song = queueSongs.getOrNull(index) ?: return false
        val itemUid = queueItemUids[index]
        val attemptKey = buildString {
            append(song.stableKey)
            append(':')
            append(
                song.resolvedPlaybackQuality
                    ?: _playbackQualityPreferences.value[song.source]
                    ?: defaultPlaybackQuality(song.source)
            )
        }
        if (song.isLocal || unavailableQueueRow(song, index) != null) return false
        if (onlineRefreshAttemptKey == attemptKey && onlineRefreshAttemptCount >= MAX_ONLINE_REFRESH_ATTEMPTS) {
            return false
        }
        if (onlineRefreshAttemptKey != attemptKey) {
            onlineRefreshAttemptKey = attemptKey
            onlineRefreshAttemptCount = 1
        } else {
            onlineRefreshAttemptCount++
        }
        cancelFusion(realign = true)
        remoteMusicRepository.invalidatePlaybackCache(song)
        queueUrlResolvedAtMs.remove(itemUid)
        // A rotated URL does not invalidate verified bytes.
        neighborAudioResolutions.remove(itemUid)
        val resumeAt = primaryPlayback.refreshPosition(p, song, queueItemUidAt(index), _positionMs.value, overridePositionMs)
        val request = lazyOnlineQueueRequest
        val refreshGen = ++onlineRefreshGeneration
        val shouldResume = forceResume || p.playWhenReady
        val start = if (shouldResume && !suppressPendingAutoplay) PlaybackStart(sharedAudioFocus, interruptionCheck) else null
        if (song.source == MusicSource.QQ) {
            // Retire the failed native stream. Retry and any explicit VIP denial now share the selection's UID and intent.
            lazyOnlineQueueIndex = index
            playLazyOnlineQueueAt(index, resumeAt, start = start)
            onlineRefreshAttemptKey = attemptKey
            return true
        }
        primaryPlayback.beginRefresh(start)
        _onlineTransitionPending.value = start != null
        publishMiniPlayPause(p)
        val freshTarget = song.restoredQueueMetadata().copy(remoteStreamUrl = null)
        fun ownsRefresh() = playerInstance === p && request == lazyOnlineQueueRequest &&
            refreshGen == onlineRefreshGeneration && playbackFailureNotices.isCurrent(notice) &&
            currentQueueItemIndex(queueItemUids, currentQueueIndex(), itemUid) != null &&
            (start == null || primaryPlayback.pendingStart === start && start.isAuthorized())
        scope.launch {
            try {
                // The resolver reads DataStore directly. Never resolve R with Q's provisional preference.
                qualityPreferenceCommit.awaitSettled()
                if (!ownsRefresh()) return@launch
                val prewarmedSong = takeFreshPrewarmedOnlineUrl(itemUid, song)
                var resolution: RemoteMusicRepository.PlaybackResolution? = prewarmedSong?.let {
                    RemoteMusicRepository.PlaybackResolution(it)
                }
                if (resolution == null) {
                    // Purge stale idle/half-open pooled sockets before re-resolving so recovery never
                    // hangs 15-18s after Android Doze or a Wi-Fi/cellular switch.
                    withContext(Dispatchers.IO) { httpClients.evictIdleConnections() }
                    if (!ownsRefresh()) return@launch
                    suspend fun resolveOnce(): RemoteMusicRepository.PlaybackResolution? =
                        try { remoteMusicRepository.resolvePlayback(freshTarget) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { null }

                    resolution = resolveOnce()
                    if (resolution?.song == null && shouldResume && !suppressPendingAutoplay &&
                        (resolution == null || shouldRetryOnlinePlaybackResolution(resolution, song.source))
                    ) {
                        for (delayMs in ONLINE_RESOLUTION_RETRY_DELAYS_MS) {
                            delay(delayMs)
                            if (!ownsRefresh() || suppressPendingAutoplay) return@launch
                            remoteMusicRepository.invalidatePlaybackCache(song)
                            resolution = resolveOnce()
                            if (resolution?.song != null) break
                            if (resolution != null && !shouldRetryOnlinePlaybackResolution(resolution, song.source)) break
                        }
                    }
                }
                if (!ownsRefresh()) return@launch
                val refreshed = resolution?.song
                if (refreshed == null) {
                    if (resolution?.externalStarted == true) {
                        playbackFailureNotices.clear()
                        return@launch
                    }
                    recordPauseDiagnostic("online_refresh_failed", p)
                    playbackFailureNotices.finishRecovery(notice, playbackResolutionFailureNotice(
                        resolution?.message, externalStarted = false, fallback = notice.failure,
                    ))
                    endListening(ListeningEndReason.PLAYBACK_ERROR)
                    sharedAudioFocus.abandonFocus()
                    return@launch
                }
                val rawCacheKey = resolveStreamCacheKey(refreshed)
                if (!ownsRefresh()) return@launch
                val liveIndex = currentQueueItemIndex(queueItemUids, currentQueueIndex(), itemUid) ?: return@launch
                // Bypass suspect spans on repeated recovery. Only verified corruption warrants eviction.
                val refreshedCacheKey = rawCacheKey.takeIf { onlineRefreshAttemptCount < 2 }
                val listeningBefore = captureListeningState()
                val listeningTime = listeningClock.now()
                listeningSemanticPending = true
                queueSongs[liveIndex] = refreshed
                markQueueUrlResolved(itemUid, refreshed)
                _queue.value = queueSongs.toList()
                _currentSong.value = refreshed
                val mediaIndex = if (lazyOnlineQueueIndex != null) 0 else liveIndex
                if (shouldResume && !suppressPendingAutoplay) {
                    if (audioFadeController.isOverlapCrossfadeActive) {
                        audioFadeController.armTimelineFadeIn(p, AUDIO_FADE_RESUME_MS, resume = true)
                    } else {
                        audioFadeController.armResumeFadeIn(p, AUDIO_FADE_RESUME_MS)
                    }
                }
                preservedTransitionPositionMs = resumeAt
                pendingResumeSeekTarget = (refreshed.stableKey to resumeAt).takeIf { resumeAt > 1_500L }
                pendingResumeSeekIssued = false
                // setMediaItem and prepare preserve playWhenReady. Claim the start explicitly below.
                if (p.playWhenReady) p.pause()
                if (p.playbackState != Player.STATE_IDLE) {
                    // Tear down any frozen AudioTrack / MediaCodec / stalled HTTP loader before re-preparing
                    // so replaceMediaItem() never reuses a dead socket or stuck decoder after long background pause.
                    p.stop()
                }
                if (lazyOnlineQueueIndex != null || mediaIndex !in 0 until p.mediaItemCount) {
                    p.setMediaItem(refreshed.toMediaItem(liveIndex, refreshedCacheKey), resumeAt)
                } else {
                    p.replaceMediaItem(mediaIndex, refreshed.toMediaItem(liveIndex, refreshedCacheKey))
                    p.seekTo(mediaIndex, resumeAt)
                }
                p.prepare()
                resourceListeningBoundary(listeningBefore, listeningTime)
                if (startPendingPlayback(request, p)) {
                    startPlaybackService()
                }
            } finally {
                if (request == lazyOnlineQueueRequest && refreshGen == onlineRefreshGeneration) {
                    primaryPlayback.finishStart(request)
                    _onlineTransitionPending.value = false
                    miniReplacementRequest = null
                    playerInstance?.let(::startPendingFadeIfCurrent)
                    wakePositionTicker()
                    publishMiniPlayPause()
                }
            }
        }
        return true
    }

    /** 用户主动恢复/切歌时解除定时器对旧异步请求的播放拦截。 */
    private fun prepareForExplicitPlayback() {
        ownQqVipAdvance(null)
        emptyTimelineRecoveryProgress = null
        historyPlaybackIntentEpoch++
        interruptionHandler?.cancelResume()
        sharedAudioFocus.cancelPendingResume()
        pausedByAudioFocusLoss = false
        suppressPendingAutoplay = false
        emptyTimelineResumeJob?.cancel()
        emptyTimelineResumeJob = null
        if (_sleepTimerState.value.waitingForTrackEnd) {
            sleepTimerGeneration++
            sleepTimerJob?.cancel()
            sleepTimerJob = null
            playerInstance?.setPauseAtEndOfMediaItems(false)
            _sleepTimerState.value = _sleepTimerState.value.asInactive()
        }
    }

    /** 所有立即停止和曲末停止共用同一收口，避免旧解析协程把播放重新拉起。 */
    private fun completeSleepTimerStop(targetPlayer: ExoPlayer?) {
        interruptionHandler?.cancelResume()
        _onlineTransitionPending.value = false
        sleepTimerGeneration++
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        pausedByAudioFocusLoss = false
        suppressPendingAutoplay = true
        recordPauseDiagnostic("sleep_timer_stop", targetPlayer)
        advanceLazyOnlineQueueRequest()
        emptyTimelineResumeJob?.cancel()
        emptyTimelineResumeJob = null
        audioFadeController.cancelAll(targetPlayer, restoreVolume = true)
        targetPlayer?.pause()
        sharedAudioFocus.abandonFocus()
        targetPlayer?.setPauseAtEndOfMediaItems(false)
        _isPlaying.value = false
        publishMiniPlayPause()
        _sleepTimerState.value = _sleepTimerState.value.asInactive()
    }

    private fun SleepTimerState.asInactive(): SleepTimerState = copy(
        endEpochMs = null,
        waitingForTrackEnd = false,
    )
}

internal suspend fun Flow<DedicatedPlaybackPolicyKey>.collectPlaybackChanges(invalidate: (Set<MusicSource>) -> Unit) {
    var previousEnabled: Boolean? = null
    collect { key ->
        previousEnabled?.let { invalidate(privatePlaybackSources(toggleChanged = it != key.enabled)) }
        previousEnabled = key.enabled
    }
}

internal fun effectiveQishuiLoginActive(primary: Boolean, dedicated: Boolean) = primary || dedicated

internal suspend fun Flow<QqDedicatedPlaybackPolicyKey>.collectQqPlaybackChanges(
    invalidate: () -> Unit,
) = distinctUntilChanged().drop(1).collect { invalidate() }

internal fun qqAudioFingerprint(
    dedicated: Boolean, userId: String, credential: String, vipKnown: Boolean, vipType: Int,
) = accountFingerprint(if (dedicated) "dedicated" else "primary", userId, credential, vipKnown.toString(), vipType.toString())

internal suspend fun Flow<QishuiDedicatedPlaybackPolicyKey>.collectQishuiPlaybackChanges(
    invalidate: (Set<MusicSource>) -> Unit,
) = distinctUntilChanged().drop(1).collect { invalidate(setOf(MusicSource.QISHUI)) }

internal class PlaybackInvalidation(
    private val cache: ScopedPlaybackCache,
    private val primary: PrimaryPlaybackController,
    private val fade: PlaybackAudioFadeController,
    private val fusionOwners: () -> CrossfadeOwners?,
    private val ownsFusion: () -> Boolean,
    private val cancelFusion: () -> Unit,
    private val forgetFusion: () -> Unit,
    private val cancelPrefetch: (Set<MusicSource>) -> Unit = {},
) {
    fun primaryQqChanged(dedicatedActive: Boolean, replaceStreams: () -> Unit) {
        if (dedicatedActive) invalidateMediaTools(setOf(MusicSource.QQ)) else replaceStreams()
    }

    fun primaryQishuiChanged(dedicatedActive: Boolean, replaceStreams: (Set<MusicSource>) -> Unit) {
        val affected = setOf(MusicSource.QISHUI)
        if (dedicatedActive) invalidateMediaTools(affected) else replaceStreams(affected)
    }

    fun invalidateMediaTools(affected: Set<MusicSource>) {
        cache.invalidate(affected)
        cancelPrefetch(affected)
        fade.releasePreArmedFor(affected)
        val owners = fusionOwners()
        val stale = owners != null && (owners.involves(affected) || !ownsFusion())
        if (stale || MusicSource.NETEASE in affected) {
            if (stale || owners == null) cancelFusion()
            forgetFusion()
        }
    }

    fun invalidateStreams(
        affected: Set<MusicSource>, pluginId: String? = null, clearRows: () -> Unit = {},
    ): Boolean {
        invalidateMediaTools(affected)
        clearRows()
        val retrying = primary.invalidate(affected, pluginId)
        fade.retireUnauthorizedDecks()
        return retrying
    }
}

internal fun privatePlaybackSources(toggleChanged: Boolean): Set<MusicSource> =
    if (toggleChanged) setOf(MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN)
    else setOf(MusicSource.NETEASE)

/** Clear every occurrence, including duplicate songs, before publishing a new policy. */
internal inline fun invalidatePrivatePlaybackRows(
    rows: MutableList<Song>,
    affected: Set<MusicSource>,
    keepIndex: Int,
    pluginId: String? = null,
    invalidateCache: (Int) -> Unit,
) {
    rows.indices.forEach { index ->
        val song = rows[index]
        if (song.source in affected && (pluginId == null || song.pluginId == pluginId)) {
            invalidateCache(index)
            if (index != keepIndex) rows[index] = song.withoutAccountPlaybackResolution()
        }
    }
}

internal fun Song.canPrefetchNeighborAudio(): Boolean =
    !isLocal && source != MusicSource.SPOTIFY && !isTrial && qishuiPlayback == null &&
        allowsAccountScopedMediaTools &&
        externalPlaybackUri.isNullOrBlank() && durationMs > 0L

internal fun Song.neighborAudioIdentity(): String = "$stableKey\u0000${platformData["album_audio_id"].orEmpty()}"

private fun neighborAudioKey(song: Song, authority: String): String? {
    if (!song.canPrefetchNeighborAudio()) return null
    val raw = song.remoteStreamUrl ?: return null
    val parsed = raw.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() } ?: return null
    val streamType = (song.platformData["pluginStreamType"] ?: song.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY])
        .orEmpty().lowercase()
    val ext = parsed.encodedPath.lowercase().substringAfterLast('.', "")
    if (ext in setOf("m3u", "m3u8", "mpd", "ism", "isml") ||
        streamType in setOf("hls", "dash", "smoothstreaming", "m3u8", "mpd", "application/vnd.apple.mpegurl", "application/dash+xml")) return null
    // Key by stable track identity + account authority + quality + container extension (omitting
    // rotating CDN mirrors & ephemeral query tokens!) so streamed bytes written to SimpleCache
    // stay reusable across Next -> Prev revisits, replays, and signed URL refreshes.
    val safeExt = ext.takeIf { it.length in 2..5 }.orEmpty()
    val fingerprint = accountFingerprint(
        song.neighborAudioIdentity(),
        authority,
        song.requestedPlaybackQuality?.name.orEmpty(),
        song.resolvedPlaybackQuality?.name.orEmpty(),
        streamType,
        safeExt,
    )
    return STREAM_AUDIO_CACHE_KEY_PREFIX + fingerprint
}

internal fun qishuiAudioFingerprint(
    dedicated: Boolean, userId: String?, cookieFingerprint: String?, vipKnown: Boolean?, vipType: Int?,
    vipExpireTime: Long?, generation: String?,
): String = accountFingerprint(if (dedicated) "dedicated" else "primary", userId.orEmpty(),
    cookieFingerprint.orEmpty(), vipKnown.toString(), vipType.toString(), vipExpireTime.toString(), generation.orEmpty())

internal fun neteaseAudioFingerprint(
    dedicated: Boolean, userId: String, cookie: String, vipType: String, svipActive: String,
): String = accountFingerprint(if (dedicated) "dedicated" else "primary", userId, cookie, vipType, svipActive)

private fun accountFingerprint(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        val bytes = field.toByteArray(Charsets.UTF_8)
        digest.update(bytes.size.toString().toByteArray(Charsets.US_ASCII))
        digest.update(0.toByte())
        digest.update(bytes)
    }
    return digest.digest().toHexString()
}

@UnstableApi
private fun Song.buildPlaybackItem(identity: PrimaryMedia, neighborCacheKey: String?): MediaItem =
    MediaItem.Builder()
        .setMediaId(stableKey)
        .setUri(contentUri)
        .setCustomCacheKey(neighborCacheKey)
        .setTag(
            remoteHeaders
                .takeIf { source == MusicSource.PLUGIN || (source == MusicSource.QISHUI && qishuiPlayback != null) ||
                    ((source == MusicSource.QISHUI || source == MusicSource.BODIAN) && it.isNotEmpty()) }
                // Even an expired grant must stay on the DRM path. The callback rechecks scope and expiry.
                ?.let { headers -> PlaybackHttpRequest(headers, qishuiPlayback?.takeIf { source == MusicSource.QISHUI }, identity) }
                ?: identity,
        )
        .setMimeType(
            pluginStreamMimeType(
                platformData["pluginStreamType"] ?: platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY],
            ),
        )
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setAlbumTitle(album)
                .setArtworkUri(albumArtUri)
                .setExtras(android.os.Bundle().apply { putString(SYSTEM_FAVORITE_ROW_KEY, platformRowKey()) })
                .build()
        )
        .build()
