package com.songguomusic.app.player

import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.FlagSet
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi

/** Publishes the real favorite as standard heart metadata without replacing a playing item. */
@UnstableApi
open class SystemFavoritePlayer(player: Player) : ForwardingPlayer(player) {
    private var favorite = SystemFavoriteState.Empty
    private val listeners = linkedMapOf<Player.Listener, Player.Listener>()

    /** Subclasses that augment available commands (e.g. online queue navigation) transform listener events too. */
    protected open fun transformAvailableCommands(commands: Player.Commands): Player.Commands = commands

    override fun getCurrentMediaItem(): MediaItem? = super.getCurrentMediaItem()?.withFavoriteRating()

    override fun getMediaMetadata(): MediaMetadata =
        super.getMediaMetadata().withFavoriteRating(super.getCurrentMediaItem())

    internal fun updateFavoriteState(state: SystemFavoriteState) {
        if (favorite == state) return
        val previousMetadata = mediaMetadata
        favorite = state
        val updatedMetadata = mediaMetadata
        if (previousMetadata == updatedMetadata) return

        val recipients = listeners.toList()
        recipients.forEach { (listener, bridge) ->
            if (listeners[listener] === bridge) listener.onMediaMetadataChanged(updatedMetadata)
        }
        val events = Player.Events(FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build())
        recipients.forEach { (listener, bridge) ->
            if (listeners[listener] === bridge) listener.onEvents(this, events)
        }
    }

    override fun addListener(listener: Player.Listener) {
        if (listeners.containsKey(listener)) return
        // Kotlin interface delegation skips these Java default methods. Forward every callback
        // explicitly so wrapping metadata never swallows a real playback, focus, or queue event.
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        val bridge = object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) =
                listener.onTimelineChanged(timeline, reason)

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                listener.onMediaItemTransition(mediaItem?.withFavoriteRating(), reason)
            }

            override fun onTracksChanged(tracks: Tracks) = listener.onTracksChanged(tracks)

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                listener.onMediaMetadataChanged(
                    mediaMetadata.withFavoriteRating(this@SystemFavoritePlayer.currentMediaItem)
                )
            }

            override fun onEvents(player: Player, events: Player.Events) {
                listener.onEvents(this@SystemFavoritePlayer, events)
            }

            override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) =
                listener.onPlaylistMetadataChanged(mediaMetadata)

            override fun onIsLoadingChanged(isLoading: Boolean) = listener.onIsLoadingChanged(isLoading)

            override fun onLoadingChanged(isLoading: Boolean) = listener.onLoadingChanged(isLoading)

            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
                listener.onAvailableCommandsChanged(transformAvailableCommands(availableCommands))

            override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) =
                listener.onTrackSelectionParametersChanged(parameters)

            override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
                listener.onPlayerStateChanged(playWhenReady, playbackState)

            override fun onPlaybackStateChanged(playbackState: Int) =
                listener.onPlaybackStateChanged(playbackState)

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
                listener.onPlayWhenReadyChanged(playWhenReady, reason)

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
                listener.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)

            override fun onIsPlayingChanged(isPlaying: Boolean) = listener.onIsPlayingChanged(isPlaying)

            override fun onRepeatModeChanged(repeatMode: Int) = listener.onRepeatModeChanged(repeatMode)

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) =
                listener.onShuffleModeEnabledChanged(shuffleModeEnabled)

            override fun onPlayerError(error: PlaybackException) = listener.onPlayerError(error)

            override fun onPlayerErrorChanged(error: PlaybackException?) = listener.onPlayerErrorChanged(error)

            override fun onPositionDiscontinuity(reason: Int) = listener.onPositionDiscontinuity(reason)

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
            ) = listener.onPositionDiscontinuity(oldPosition, newPosition, reason)

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
                listener.onPlaybackParametersChanged(playbackParameters)

            override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) =
                listener.onSeekBackIncrementChanged(seekBackIncrementMs)

            override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
                listener.onSeekForwardIncrementChanged(seekForwardIncrementMs)

            override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
                listener.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)

            override fun onAudioSessionIdChanged(audioSessionId: Int) = listener.onAudioSessionIdChanged(audioSessionId)

            override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) =
                listener.onAudioAttributesChanged(audioAttributes)

            override fun onVolumeChanged(volume: Float) = listener.onVolumeChanged(volume)

            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
                listener.onSkipSilenceEnabledChanged(skipSilenceEnabled)

            override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) = listener.onDeviceInfoChanged(deviceInfo)

            override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) =
                listener.onDeviceVolumeChanged(volume, muted)

            override fun onVideoSizeChanged(videoSize: VideoSize) = listener.onVideoSizeChanged(videoSize)

            override fun onSurfaceSizeChanged(width: Int, height: Int) = listener.onSurfaceSizeChanged(width, height)

            override fun onRenderedFirstFrame() = listener.onRenderedFirstFrame()

            override fun onCues(cues: List<Cue>) = listener.onCues(cues)

            override fun onCues(cueGroup: CueGroup) = listener.onCues(cueGroup)

            override fun onMetadata(metadata: Metadata) = listener.onMetadata(metadata)
        }
        listeners[listener] = bridge
        // ForwardingPlayer wraps this bridge so all event batches still refer to this player.
        super.addListener(bridge)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)?.let { super.removeListener(it) }
    }

    private fun MediaItem.withFavoriteRating(): MediaItem =
        buildUpon().setMediaMetadata(mediaMetadata.withFavoriteRating(this)).build()

    private fun MediaMetadata.withFavoriteRating(item: MediaItem?): MediaMetadata {
        val target = favorite.target
        val liked = favorite.liked?.takeIf {
            target != null && item?.mediaId == target.songKey &&
                item.mediaMetadata.extras?.getString(SYSTEM_FAVORITE_ROW_KEY) == target.rowKey
        }
        return buildUpon().setUserRating(liked?.let(::HeartRating) ?: HeartRating()).build()
    }
}
