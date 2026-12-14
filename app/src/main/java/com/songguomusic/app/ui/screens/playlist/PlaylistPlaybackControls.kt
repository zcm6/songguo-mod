package com.songguomusic.app.ui.screens.playlist

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// Play state belongs to the queue's origin. Locate is also useful when this exact track
// is in a second playlist. Never use title/artist similarity to pick a row.
internal fun playlistCurrentRow(songs: List<Song>, current: Song?, preferred: Int): Int {
    current ?: return -1
    if (songs.getOrNull(preferred)?.matchesPlatformTrack(current) == true) return preferred
    return songs.indexOfFirst { it.matchesPlatformTrack(current) }
}

internal fun playlistIsPlaying(key: String, origin: String?, playing: Boolean, row: Int) =
    playing && key == origin && row >= 0

internal class PlaylistPlaybackBinding(private val player: PlayerController, val key: String) {
    val song = player.currentSong
    val origin = player.queuePlaylistKey
    val playing = player.isPlaying
    val index = player.currentQueuePosition

    fun toggleIfCurrent(expected: Song, wasPlaying: Boolean) {
        if (origin.value != key || song.value?.matchesPlatformTrack(expected) != true ||
            playing.value != wasPlaying || player.onlineTransitionPending.value) return
        if (wasPlaying) player.pausePlayback() else if (!player.miniPlayPauseShowsPause.value) player.resumePlayback()
    }
}

internal class PlaylistPlaybackControls(
    val playing: Boolean,
    val ownsQueue: Boolean,
    val onPlay: () -> Unit,
    val locate: (() -> Unit)?,
    private val row: Int,
    private val flash: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
) {
    fun highlight(index: Int): Modifier = if (index != row) Modifier else Modifier.drawBehind {
        val amount = flash.value
        if (amount > 0f) {
            val x = 6.dp.toPx()
            val y = 3.dp.toPx()
            drawRoundRect(Color.White.copy(alpha = .24f * amount), Offset(x, y),
                Size((size.width - x * 2).coerceAtLeast(0f), (size.height - y * 2).coerceAtLeast(0f)),
                CornerRadius(14.dp.toPx()))
        }
    }
}

@Composable
internal fun rememberPlaylistPlaybackControls(
    binding: PlaylistPlaybackBinding,
    songs: List<Song>,
    list: LazyListState,
    searchActive: Boolean,
    onPlayAll: () -> Unit,
): PlaylistPlaybackControls {
    val current by binding.song.collectAsStateWithLifecycle()
    val origin by binding.origin.collectAsStateWithLifecycle()
    val playing by binding.playing.collectAsStateWithLifecycle()
    val queuePosition by binding.index.collectAsStateWithLifecycle()
    val track = current
    val row = remember(binding, songs, track, origin, queuePosition) {
        playlistCurrentRow(songs, track, if (origin == binding.key) queuePosition else -1)
    }
    val active = playlistIsPlaying(binding.key, origin, playing, row)
    val motion = LocalSongMotion.current
    val scope = rememberCoroutineScope()
    val flash = remember(row, track, list) { Animatable(0f) }
    var job by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(flash, searchActive) { onDispose { job?.cancel() } }
    val locate: (() -> Unit)? = if (row < 0 || searchActive) null else {
        {
            job?.cancel()
            job = scope.launch {
                flash.snapTo(0f)
                // Leave a little context above the track and clear the bottom mini-player.
                val info = list.layoutInfo
                val safeHeight = (info.viewportSize.height - info.afterContentPadding).coerceAtLeast(0)
                val itemHeight = info.visibleItemsInfo.firstOrNull()?.size ?: 0
                val inset = ((safeHeight - itemHeight) / 2).coerceAtLeast(0)
                val visible = info.visibleItemsInfo.firstOrNull { it.index == row }
                if (visible == null || visible.offset < 0 || visible.offset + visible.size > safeHeight) {
                    if (motion.spatialMotionEnabled) list.animateScrollToItem(row, -inset)
                    else list.scrollToItem(row, -inset)
                }
                flash.animateTo(1f, motion.optical(150))
                flash.animateTo(0f, motion.optical(680))
            }
        }
    }
    val ownsQueue = origin == binding.key && row >= 0
    return PlaylistPlaybackControls(active, ownsQueue, {
        if (ownsQueue && track != null) binding.toggleIfCurrent(track, active)
        else if (binding.origin.value == origin && binding.song.value == track) onPlayAll()
    }, locate, row, flash)
}
