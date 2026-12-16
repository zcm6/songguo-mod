package com.songguomusic.app.ui.components

import java.util.concurrent.atomic.AtomicLong

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.rounded.Download
import androidx.compose.ui.platform.testTag
import com.songguomusic.app.ui.components.GlassDropdownMenuItem as DropdownMenuItem
import androidx.compose.material3.Icon
import com.songguomusic.app.ui.components.GlassIconButton as IconButton
import androidx.compose.material3.MaterialTheme
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.platformRowKey
import com.songguomusic.app.data.model.supportsSongDownload
import com.songguomusic.app.ui.screens.catalog.CatalogSongMenuItems
import com.songguomusic.app.ui.motion.rememberSongPlayerLaunch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource

private val AccountPlaylistRowMoreId = AtomicLong(0L)

/** Shared song row for account playlists and the local music library. */
@Composable
fun AccountPlaylistSongRow(
    song: Song,
    isFavorite: Boolean,
    busy: Boolean,
    canRemoveFromCurrent: Boolean,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onRemoveFromCurrent: () -> Unit,
    onDownload: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    canStartPlayback: () -> Boolean = { true },
    favoriteStatusKnown: Boolean = true,
    vipBadgeSong: Song = song,
) {
    val qishui = song.source == MusicSource.QISHUI
    val unavailableReason = song.platformData["unplayable_reason"]?.takeIf { song.source != MusicSource.QQ && !qishui }
    val rowKey = remember(song) { song.platformRowKey() }
    val playerOriginToken = remember(rowKey, song.albumArtUri) { Any() }
    val launchPlayer = rememberSongPlayerLaunch(song, onPlay, playerOriginToken)
    val haptic = LocalHapticFeedback.current
    val rowTapModifier = when {
        selectionMode -> Modifier
        onLongPress != null -> Modifier.combinedClickable(
            enabled = !busy && canStartPlayback(),
            onClick = { if (canStartPlayback()) launchPlayer() },
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongPress()
            },
        )
        else -> Modifier.clickable(enabled = !busy && canStartPlayback(), onClick = {
            if (canStartPlayback()) launchPlayer()
        })
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(musicListRowHeight())
            .then(rowTapModifier)
            .padding(
                start = MusicListRowMetrics.ArtworkStartPadding,
                end = if (selectionMode) MusicListRowMetrics.ArtworkStartPadding else 4.dp,
                top = MusicListRowMetrics.VerticalPadding,
                bottom = MusicListRowMetrics.VerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtworkImage(
            uri = song.albumArtUri,
            modifier = Modifier.size(MusicListRowMetrics.ArtworkSize),
            cornerRadius = 11.dp,
            fallbackSeed = song.albumId,
            originSong = song,
            originInstance = playerOriginToken,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).songMetadataMarquee(preserveLayoutDuringDecorativePause = true),
                )
                if (unavailableReason != null) {
                    Spacer(Modifier.width(5.dp))
                    Icon(
                        Icons.Filled.Lock,
                        contentDescription = unavailableReason,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.displayArtist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).songMetadataMarquee(preserveLayoutDuringDecorativePause = true),
                )
                if (vipBadgeSong.requiresVipBadge()) {
                    Spacer(Modifier.width(5.dp))
                    SongVipBadge(vipBadgeSong)
                }
            }
        }
        if (selectionMode) return@Row
        val knownFavorite = isFavorite.takeIf { favoriteStatusKnown }
        val favoriteFeedback = rememberFavoriteCelebration(rowKey.takeIf { favoriteStatusKnown }, knownFavorite)
        IconButton(
            onClick = { favoriteFeedback.toggle(knownFavorite, onToggleFavorite) },
            elasticTap = true,
            enabled = !busy,
            modifier = Modifier.size(36.dp),
        ) {
            SoftLiquidIcon(
                glyph = if (isFavorite) {
                    SoftLiquidGlyph.FAVORITE_FILLED
                } else {
                    SoftLiquidGlyph.FAVORITE_OUTLINE
                },
                contentDescription = when {
                    !favoriteStatusKnown -> "读取红心状态并切换"
                    isFavorite -> "取消红心"
                    else -> "添加红心"
                },
                modifier = Modifier.size(21.dp).favoriteCelebration(favoriteFeedback),
                tint = if (isFavorite) {
                    SoftLiquidActiveTint
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                },
            )
        }
        Box {
            var menuOpen by remember(rowKey) { mutableStateOf(false) }
            val moreKey = remember(rowKey) { "account-playlist-row-more:${AccountPlaylistRowMoreId.incrementAndGet()}" }
            val moreKeys = remember(moreKey) { listOf(moreKey) }
            val moreVisual = rememberSurfaceVisual(recordOnDemand = true)
            SideEffect {
                moreVisual.foreground = moreVisual
                if (menuOpen) moreVisual.captureArmed = true
            }
            IconButton(
                onClick = { menuOpen = true },
                enabled = !busy,
                trackSource = false,
                modifier = Modifier.size(36.dp).surfaceControlSource(moreVisual, moreKeys, 18.dp, embeddedIcon = true),
            ) {
                SongRowMoreGlyph(moreVisual, contentDescription = "更多", modifier = Modifier.size(21.dp))
            }
            LiquidGlassDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false },
                returnTargetKey = moreKey, ownerInline = true, songRowFluidMorph = true,
                referenceChildCards = true) {
                DropdownMenuItem(
                    text = { Text("下一首播放") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null) },
                    enabled = unavailableReason == null,
                    executeImmediately = true,
                    onClick = onPlayNext,
                )
                DropdownMenuItem(
                    text = { Text("收藏到歌单") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null) },
                    opensChildSurface = true,
                    onClick = {
                        menuOpen = false
                        onAddToPlaylist()
                    },
                )
                val globalDownload = LocalSongDownloadRequest.current
                val resolvedDownload = onDownload ?: if (song.source.supportsSongDownload() && globalDownload != null) {
                    { globalDownload(listOf(song)) }
                } else null
                if (resolvedDownload != null) {
                    DropdownMenuItem(
                        text = { Text("下载歌曲") },
                        leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null) },
                        modifier = Modifier.testTag("song_row_download"),
                        onClick = {
                            menuOpen = false
                            resolvedDownload()
                        },
                    )
                }
                CatalogSongMenuItems(song = song, onDismiss = { menuOpen = false })
                OfficialTrackMenuItems(song, onDismiss = { menuOpen = false })
                if (canRemoveFromCurrent) {
                    DropdownMenuItem(
                        text = { Text("从当前歌单删除") },
                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                        onClick = {
                            menuOpen = false
                            onRemoveFromCurrent()
                        },
                    )
                }
            }
        }
    }
}
