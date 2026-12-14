package com.songguomusic.app.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.media3.common.HeartRating
import androidx.media3.common.Player
import androidx.media3.common.Rating
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionError
import com.songguomusic.app.MainActivity
import com.songguomusic.app.R
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.combine
import javax.inject.Inject

/**
 * 前台媒体服务：系统通知栏 / 锁屏 / 蓝牙按键都由它接管。
 */
@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    companion object {
        private const val ADD_FAVORITE = "com.songguomusic.app.ADD_FAVORITE"
        private const val REMOVE_FAVORITE = "com.songguomusic.app.REMOVE_FAVORITE"
    }

    @Inject
    lateinit var playerController: PlayerController

    @Inject
    lateinit var favorites: MediaSessionFavorites

    private var mediaSession: MediaSession? = null
    private var sessionPlayer: MediaSessionPlayer? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var favoriteState = SystemFavoriteState.Empty
    private var favoriteChanging = false
    private var onlineTransitionGrace: Job? = null
    private var releaseOnlineTransitionGrace = false
    private val artworkNotificationHandler = Handler(Looper.getMainLooper())
    private var pendingArtworkNotificationSession: MediaSession? = null
    private var favoriteCommandToken = java.util.UUID.randomUUID().toString()
    private fun favoriteCommand(liked: Boolean) = SessionCommand(
        "${if (liked) ADD_FAVORITE else REMOVE_FAVORITE}:$favoriteCommandToken", Bundle.EMPTY,
    )
    private data class FavoriteConnection(val playerCommands: Player.Commands, val history: SystemRatingHistory)
    private val favoriteConnections = mutableMapOf<MediaSession.ControllerInfo, FavoriteConnection>()

    override fun onCreate() {
        super.onCreate()
        playerController.playbackServiceAttached = true
        setListener(object : MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                playerController.onPlaybackServiceStartRejected()
            }
        })
        setMediaNotificationProvider(ArtworkNotificationProvider(
            SongMediaNotificationProvider(this), ::refreshNotificationAfterArtwork,
        ))
        // Media3 1.11 defaults to a 10-minute foreground timeout; 0 ms is too aggressive because
        // any single-frame recovery/swap/focus transition in the background demotes FGS and triggers
        // ForegroundServiceStartNotAllowedException on resume. Use a tight 15 s grace instead.
        setForegroundServiceTimeoutMs(15_000L)
        // Match the former notification contract: a stopped/failed idle player is hidden.
        setShowNotificationForIdlePlayer(SHOW_NOTIFICATION_FOR_IDLE_PLAYER_NEVER)
        val initialSessionPlayer = MediaSessionPlayer(playerController)
        sessionPlayer = initialSessionPlayer
        val session = MediaSession.Builder(this, initialSessionPlayer)
            .setCallback(SessionCallback())
            .setMediaButtonPreferences(favoriteButtons())
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
                    ),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .build()
        mediaSession = session
        playerController.onPrimaryPlayerSwapped = {
            val activeSession = mediaSession
            if (activeSession != null) {
                val nextSessionPlayer = MediaSessionPlayer(playerController)
                nextSessionPlayer.updateFavoriteState(favoriteState)
                sessionPlayer = nextSessionPlayer
                activeSession.player = nextSessionPlayer
            }
        }
        // App playback starts this service directly, without a MediaController connection.
        // Register explicitly so Media3 observes the player and owns the media notification.
        addSession(session)
        serviceScope.launch {
            combine(
                playerController.onlineTransitionPending,
                playerController.interruptionResumePending,
                playerController.crossfadeForegroundHold,
            ) { _, _, _ -> Unit }
                .drop(1).collect { safeTriggerNotificationUpdate() }
        }
        serviceScope.launch {
            favorites.observe(playerController.currentSong).collect {
                if (favoriteState.target != it.target) favoriteCommandToken = java.util.UUID.randomUUID().toString()
                favoriteState = it
                // Media3 1.11.1 snapshots the current button layout into platform PlaybackState
                // when notification commands change. Install the new icon/token first, otherwise
                // a stationary player can keep the previous action (or none) until the next event.
                session.setMediaButtonPreferences(favoriteButtons())
                val commands = favoriteCommands()
                for ((controller, connection) in favoriteConnections.toMap()) {
                    if (it.liked != null) it.target?.let(connection.history::publish)
                    session.setAvailableCommands(controller, commands, connection.playerCommands)
                }
                sessionPlayer?.updateFavoriteState(it)
            }
        }
    }

    /**
     * Meet the foreground-start deadline even before Media3's internal controller connects.
     * Use the SAME media notification ID/channel/session, never a separate ordinary notice.
     * Subsequent starts must not overwrite a real media notification with a placeholder.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A sticky restart after process death is not a user request to start playback.
        // Restore metadata on the next app open instead of promoting an idle service from
        // the background (Android 12+ rejects it, causing a second crash after native death).
        if (intent == null && !isPlaybackOngoing) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        return guardedPlaybackServiceStart(onRejected = {
            playerController.onPlaybackServiceStartRejected()
            stopSelfResult(startId)
        }) {
        val session = mediaSession
        if (session != null && !isPlaybackOngoing) {
            startForeground(DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, buildStartingNotification(session))
        }
        // Media3 also starts this service when it posts a foreground notification. Calling
        // onUpdateNotification here would start it again and form an unbounded notify/start
        // loop (including a new custom-action PendingIntent each time). Registered player
        // events and the internal controller's initial connection perform the real updates.
        super.onStartCommand(intent, flags, startId)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun dump(fd: java.io.FileDescriptor?, writer: java.io.PrintWriter, args: Array<out String>?) {
        super.dump(fd, writer, args)
        // No URL, account, song title or credentials; capture a fault without opening Main.
        writer.println("SONG_PLAYBACK_RUNTIME " + playerController.describePlaybackRuntime())
    }

    override fun onUpdateNotificationAsync(
        session: MediaSession, startInForegroundRequired: Boolean,
    ): ListenableFuture<Void?> {
        // Online queues resolve one URL at a time. Do not tear down an already-running FGS
        // between the old item's ENDED and the next item's BUFFERING/READY notification.
        // Otherwise Android can reject the next background start while the screen is locked.
        val crossfadeActive = playerController.crossfadeForegroundHold.value
        if (!releaseOnlineTransitionGrace && retainForegroundForOnlineTransition(
                isPlaybackOngoing, session.player.playWhenReady, session.player.playbackState,
                playerController.currentSong.value?.isLocal == false,
                playerController.onlineTransitionPending.value,
                crossfadeActive = crossfadeActive,
            )) {
            if (onlineTransitionGrace == null) onlineTransitionGrace = serviceScope.launch {
                delay(30_000)
                onlineTransitionGrace = null
                // A failed/hung URL resolution must not retain the foreground indefinitely.
                // Media3 1.11 owns notification work through its async callback. Trigger the
                // normal pipeline, bypassing this hold once so it can demote the old service.
                releaseOnlineTransitionGrace = true
                try {
                    safeTriggerNotificationUpdate()
                } finally {
                    releaseOnlineTransitionGrace = false
                }
            }
            return Futures.immediateFuture(null)
        }
        onlineTransitionGrace?.cancel()
        onlineTransitionGrace = null
        // Focus loss is an interruption of ongoing playback, not an explicit user pause.
        // Demoting here lets the OS stop this idle service while the other app remains open,
        // destroying both the player and its resume request before the interruption finishes.
        val interruptionHold = playerController.interruptionResumePending.value
        return super.onUpdateNotificationAsync(session, requiresPlaybackForeground(
            requested = startInForegroundRequired,
            playWhenReady = session.player.playWhenReady,
            playbackState = session.player.playbackState,
            interruptionPending = interruptionHold,
            crossfadeActive = crossfadeActive,
        ))
    }

    private fun safeTriggerNotificationUpdate() {
        try {
            triggerNotificationUpdate()
        } catch (error: IllegalStateException) {
            if (android.os.Build.VERSION.SDK_INT < 31 || error !is android.app.ForegroundServiceStartNotAllowedException) throw error
            playerController.onPlaybackServiceStartRejected()
        }
    }

    /** Rebuild current artwork through the same live-state foreground policy as player events. */
    private fun refreshNotificationAfterArtwork(session: MediaSession) {
        if (mediaSession !== session || !isSessionAdded(session) || pendingArtworkNotificationSession === session) return
        pendingArtworkNotificationSession = session
        artworkNotificationHandler.post {
            if (pendingArtworkNotificationSession !== session) return@post
            pendingArtworkNotificationSession = null
            if (mediaSession === session && isSessionAdded(session)) safeTriggerNotificationUpdate()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = playerController.activePlayerOrNull()
        if (playerController.interruptionResumePending.value ||
            playerController.onlineTransitionPending.value ||
            playerController.crossfadeForegroundHold.value ||
            (player != null && playerController.isExpectingInterruptionResume(player))
        ) return
        if (player == null ||
            !player.playWhenReady ||
            player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        pendingArtworkNotificationSession = null
        artworkNotificationHandler.removeCallbacksAndMessages(null)
        playerController.onPrimaryPlayerSwapped = null
        playerController.playbackServiceAttached = false
        serviceScope.cancel()
        sessionPlayer = null
        mediaSession?.release()
        mediaSession = null
        playerController.releasePlayer()
        super.onDestroy()
    }

    private fun buildStartingNotification(session: MediaSession): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID,
                "播放",
                NotificationManager.IMPORTANCE_LOW,
            )
        )
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP,
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val song = playerController.currentSong.value
        return NotificationCompat.Builder(this, DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(song?.title ?: getString(R.string.app_name))
            .setContentText(song?.displayArtist)
            .setContentIntent(contentIntent)
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    private fun favoriteButtons(): List<CommandButton> = listOf(
        buildFavoriteMediaButton(
            liked = favoriteState.liked,
            command = favoriteCommand(favoriteState.liked != true),
        ),
    )

    private fun favoriteCommands() = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().apply {
        remove(SessionCommand.COMMAND_CODE_SESSION_SET_RATING)
        if (favoriteState.liked != null) {
            add(favoriteCommand(true)).add(favoriteCommand(false)).add(SessionCommand.COMMAND_CODE_SESSION_SET_RATING)
        }
    }.build()

    private inner class SessionCallback : MediaSession.Callback {
        private fun mayChangeFavorite(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
            controller.isTrusted || controller.packageName == packageName || session.isMediaNotificationController(controller)

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val allowed = mayChangeFavorite(session, controller)
            val commands = if (allowed) favoriteCommands() else MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .remove(SessionCommand.COMMAND_CODE_SESSION_SET_RATING).build()
            val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.withQueueNavigation()
            val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .setAvailablePlayerCommands(playerCommands)
            if (allowed) {
                builder.setMediaButtonPreferences(favoriteButtons())
            }
            val result = builder.build()
            if (allowed) {
                val history = SystemRatingHistory()
                if (favoriteState.liked != null) favoriteState.target?.let(history::publish)
                favoriteConnections[controller] = FavoriteConnection(result.availablePlayerCommands, history)
            }
            return result
        }

        override fun onDisconnected(session: MediaSession, controller: MediaSession.ControllerInfo) {
            favoriteConnections.remove(controller)
        }

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (!mayChangeFavorite(session, controller)) return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            val target = when (customCommand.customAction) {
                favoriteCommand(true).customAction -> true
                favoriteCommand(false).customAction -> false
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return setFavorite(target)
        }

        override fun onSetRating(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            mediaId: String, rating: Rating,
        ): ListenableFuture<SessionResult> = setRatedFavorite(session, controller, mediaId, rating)

        override fun onSetRating(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            rating: Rating,
        ): ListenableFuture<SessionResult> =
            setRatedFavorite(session, controller, null, rating)

        private fun setRatedFavorite(
            session: MediaSession, controller: MediaSession.ControllerInfo,
            mediaId: String?, rating: Rating,
        ): ListenableFuture<SessionResult> {
            if (!mayChangeFavorite(session, controller)) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            if (rating !is HeartRating) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            if (!rating.isRated) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
            }
            val target = favoriteState.target
            if (target == null || favoriteConnections[controller]?.history?.accepts(mediaId, target) != true) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            }
            return setFavorite(rating.isHeart)
        }

        private fun setFavorite(target: Boolean): ListenableFuture<SessionResult> {
            val song = playerController.currentSong.value
            val displayed = favoriteState
            fun stillCurrent(): Boolean {
                val item = mediaSession?.player?.currentMediaItem
                return displayed.target == favoriteState.target && favoriteState.liked != null &&
                    displayed.matches(playerController.currentSong.value, item?.mediaId, item?.mediaMetadata?.extras?.getString(SYSTEM_FAVORITE_ROW_KEY))
            }
            val binding = displayed.target
            if (song == null || binding == null || favoriteChanging || !stillCurrent()) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            }
            val result = SettableFuture.create<SessionResult>()
            favoriteChanging = true
            serviceScope.launch {
                try {
                    favorites.setLiked(song, binding, target, ::stillCurrent)
                    result.set(SessionResult(SessionResult.RESULT_SUCCESS))
                } catch (cancelled: CancellationException) {
                    result.cancel(false)
                    throw cancelled
                } catch (_: Exception) {
                    result.set(SessionResult(SessionError.ERROR_UNKNOWN))
                } finally {
                    favoriteChanging = false
                }
            }.invokeOnCompletion { if (!result.isDone) result.cancel(false) }
            return result
        }
    }
}

internal fun retainForegroundForOnlineTransition(
    alreadyForeground: Boolean, playWhenReady: Boolean, state: Int, online: Boolean,
    replacementPending: Boolean = false,
    crossfadeActive: Boolean = false,
): Boolean = alreadyForeground && (
    crossfadeActive || replacementPending ||
        (online && playWhenReady && (state == Player.STATE_ENDED || state == Player.STATE_IDLE))
)

/** Prefer the live playback intent when the internal notification controller is one event behind. */
internal fun requiresPlaybackForeground(
    requested: Boolean, playWhenReady: Boolean, playbackState: Int, interruptionPending: Boolean,
    crossfadeActive: Boolean = false,
): Boolean = requested || interruptionPending || crossfadeActive ||
    (playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING))

/** Keep asynchronous artwork refreshes inside the service's foreground policy. */
@UnstableApi
internal class ArtworkNotificationProvider(
    private val delegate: MediaNotification.Provider,
    private val onArtworkReady: (MediaSession) -> Unit,
) : MediaNotification.Provider by delegate {
    override fun createNotification(
        mediaSession: MediaSession,
        mediaButtonPreferences: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory,
        onNotificationChangedCallback: MediaNotification.Provider.Callback,
    ): MediaNotification = delegate.createNotification(mediaSession, mediaButtonPreferences, actionFactory) {
        onArtworkReady(mediaSession)
    }
}

@UnstableApi
internal const val FAVORITE_MEDIA_BUTTON_SLOT = CommandButton.SLOT_OVERFLOW

/**
 * Keep the favorite button in [FAVORITE_MEDIA_BUTTON_SLOT] so it never competes with
 * standard Previous/Next slots on vivo OriginOS, Pixel, or other Android 8–17 media cards.
 */
@UnstableApi
internal fun buildFavoriteMediaButton(
    liked: Boolean?,
    command: SessionCommand,
): CommandButton = CommandButton.Builder(
    if (liked == true) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
)
    .setSessionCommand(command)
    .setCustomIconResId(
        if (liked == true) R.drawable.ic_notification_favorite_filled
        else R.drawable.ic_notification_favorite_outline,
    )
    .setDisplayName(if (liked == true) "取消收藏" else "收藏")
    .setSlots(FAVORITE_MEDIA_BUTTON_SLOT)
    .setEnabled(liked != null)
    .build()

internal fun <T> orderMediaNotificationItems(
    items: List<T>,
    isCustomAction: (T) -> Boolean,
): List<T> = items.filterNot(isCustomAction) + items.filter(isCustomAction)

/**
 * Standard transport controls always come first: [Previous, Play/Pause, Next, Custom...].
 * OEM lockscreens (including vivo OriginOS) and Android 8–12 compact views rely on slots 0..2
 * holding the transport trio; putting custom actions before them can push Next off the card.
 */
@UnstableApi
internal fun orderNotificationMediaButtons(
    buttons: List<CommandButton>,
): ImmutableList<CommandButton> = ImmutableList.copyOf(
    orderMediaNotificationItems(buttons) { it.sessionCommand != null },
)

/** Notification actions: previous, play/pause, next, heart. Compact slots stay [0, 1, 2]. */
@UnstableApi
private class SongMediaNotificationProvider(context: Context) : DefaultMediaNotificationProvider(context) {
    override fun getMediaButtons(
        session: MediaSession, playerCommands: Player.Commands,
        customLayout: ImmutableList<CommandButton>, showPauseButton: Boolean,
    ): ImmutableList<CommandButton> {
        val buttons = super.getMediaButtons(session, playerCommands.withQueueNavigation(), customLayout, showPauseButton)
        return orderNotificationMediaButtons(buttons)
    }
}
