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
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlaylistAdd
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.R
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.screens.catalog.CatalogSongMenuItems
import com.songguomusic.app.ui.motion.rememberSongPlayerLaunch
import com.songguomusic.app.ui.motion.rememberSurfaceVisual
import com.songguomusic.app.ui.motion.surfaceControlSource
import com.songguomusic.app.util.formatTime

private val SongRowMoreId = AtomicLong(0L)

/**
 * 通用歌曲列表行：序号 + 歌名/歌手 + 时长 + 收藏按钮 + ⋮ 菜单（收藏 / 添加到歌单）。
 * trailing 用于附加自定义操作（如歌单内的"移除"）。
 */
@Composable
fun SongRow(
    song: Song,
    index: Int? = null,
    isFavorite: Boolean,
    showFavorite: Boolean = true,
    showMenu: Boolean = true,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    selectionMode: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val launchPlayer = rememberSongPlayerLaunch(song, onPlay)
    val favoriteFeedback = rememberFavoriteCelebration(song.stableKey, isFavorite)
    val haptic = LocalHapticFeedback.current
    val rowTapModifier = when {
        selectionMode -> Modifier
        onLongPress != null -> Modifier.combinedClickable(
            onClick = launchPlayer,
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongPress()
            },
        )
        else -> Modifier.clickable(onClick = launchPlayer)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(musicListRowHeight())
            .then(rowTapModifier)
            .padding(horizontal = 16.dp, vertical = MusicListRowMetrics.VerticalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        index?.let {
            Text(
                text = "$it",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.width(36.dp),
            )
        }
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = song.title,
                modifier = Modifier.fillMaxWidth().songMetadataMarquee(),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = song.displayArtist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).songMetadataMarquee(),
                )
                if (song.requiresVipBadge()) {
                    Spacer(Modifier.width(5.dp))
                    SongVipBadge(song)
                }
            }
        }
        Text(
            text = formatTime(song.durationMs),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showFavorite && !selectionMode) {
            IconButton(onClick = { favoriteFeedback.toggle(isFavorite, onToggleFavorite) }, elasticTap = true) {
                SoftLiquidIcon(
                    glyph = if (isFavorite) {
                        SoftLiquidGlyph.FAVORITE_FILLED
                    } else {
                        SoftLiquidGlyph.FAVORITE_OUTLINE
                    },
                    contentDescription = stringResource(
                        if (isFavorite) R.string.remove_favorite else R.string.favorite,
                    ),
                    modifier = Modifier.size(21.dp).favoriteCelebration(favoriteFeedback),
                    tint = if (isFavorite) {
                        SoftLiquidActiveTint
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                    },
                )
            }
        }
        if (!selectionMode) trailing?.invoke()
        if (showMenu && !selectionMode) Box {
            var menuOpen by remember { mutableStateOf(false) }
            val moreKey = remember(song.stableKey) { "song-row-more:${SongRowMoreId.incrementAndGet()}" }
            val moreKeys = remember(moreKey) { listOf(moreKey) }
            val moreVisual = rememberSurfaceVisual(recordOnDemand = true)
            SideEffect {
                moreVisual.foreground = moreVisual
                if (menuOpen) moreVisual.captureArmed = true
            }
            IconButton(onClick = { menuOpen = true }, trackSource = false,
                modifier = Modifier.surfaceControlSource(moreVisual, moreKeys, 24.dp, embeddedIcon = true)) {
                SongRowMoreGlyph(
                    moreVisual, contentDescription = "更多",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LiquidGlassDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false },
                returnTargetKey = moreKey, ownerInline = true, songRowFluidMorph = true,
                referenceChildCards = true) {
                CatalogSongMenuItems(song = song, onDismiss = { menuOpen = false })
                DropdownMenuItem(
                    text = {
                        Text(stringResource(if (isFavorite) R.string.remove_favorite else R.string.favorite))
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isFavorite) Icons.Filled.FavoriteBorder else Icons.Filled.Favorite,
                            contentDescription = null,
                            modifier = if (showFavorite) Modifier else Modifier.favoriteCelebration(favoriteFeedback),
                        )
                    },
                    onClick = {
                        menuOpen = false
                        favoriteFeedback.toggle(isFavorite, onToggleFavorite)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.add_to_playlist)) },
                    leadingIcon = { Icon(Icons.Filled.PlaylistAdd, contentDescription = null) },
                    opensChildSurface = true,
                    onClick = {
                        menuOpen = false
                        onAddToPlaylist()
                    },
                )
            }
        }
    }
}
