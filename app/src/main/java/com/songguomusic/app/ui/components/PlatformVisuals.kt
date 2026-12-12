package com.songguomusic.app.ui.components

import androidx.annotation.DrawableRes
import coil3.compose.AsyncImage
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.songguomusic.app.R
import com.songguomusic.app.data.model.MusicSource

@Immutable
data class PlatformVisualStyle(
    val source: MusicSource,
    val displayName: String,
    val accentColor: Color,
    val softStart: Color,
    val softEnd: Color,
    @DrawableRes val iconRes: Int,
    val circularIcon: Boolean = false,
) {
    val backgroundBrush: Brush
        get() = Brush.linearGradient(listOf(softStart, softEnd))
}

fun platformVisualStyle(source: MusicSource): PlatformVisualStyle = when (source) {
    MusicSource.NETEASE -> PlatformVisualStyle(
        source, "网易云音乐", Color(0xFFA45E60), Color(0xFFF4E7E2), Color(0xFFEDE0DC),
        R.drawable.netease_music_app_icon,
    )
    MusicSource.KUGOU -> PlatformVisualStyle(
        source, "酷狗音乐", Color(0xFF5C7F98), Color(0xFFE5EDF1), Color(0xFFDDE7EA),
        R.drawable.kugou_music_app_icon,
    )
    MusicSource.QQ -> PlatformVisualStyle(
        source, "QQ 音乐", Color(0xFF5F846E), Color(0xFFE5EEE6), Color(0xFFDDE7DF),
        R.drawable.qq_music_app_icon,
    )
    MusicSource.QISHUI -> PlatformVisualStyle(
        source, "汽水音乐", Color(0xFF5F807E), Color(0xFFE3ECE9), Color(0xFFE1E8E4),
        R.drawable.qishui_music_app_icon,
    )
    MusicSource.BODIAN -> PlatformVisualStyle(
        source, "波点音乐", Color(0xFF3E8490), Color(0xFFE1EEF1), Color(0xFFD9EAEB),
        R.drawable.bodian_music_app_icon,
    )
    MusicSource.SPOTIFY -> PlatformVisualStyle(
        source, "Spotify", Color(0xFF5F7E65), Color(0xFFE5ECE1), Color(0xFFDDE7DA),
        R.drawable.spotify_music_logo, circularIcon = true,
    )
    MusicSource.PLUGIN -> PlatformVisualStyle(
        source, "插件", Color(0xFF647C78), Color(0xFFE6EEEA), Color(0xFFDCE6E0),
        R.drawable.local_music_source_logo, circularIcon = true,
    )
    MusicSource.LOCAL -> PlatformVisualStyle(
        source, "本地", Color(0xFF6F7664), Color(0xFFF0E9DF), Color(0xFFE2E9DF),
        R.drawable.local_music_source_logo, circularIcon = true,
    )
}

@Composable
fun PlatformLogo(
    source: MusicSource,
    modifier: Modifier = Modifier,
    contentDescription: String? = platformVisualStyle(source).displayName,
) {
    val style = platformVisualStyle(source)
    if (source == MusicSource.LOCAL) {
        Box(
            modifier = modifier.clip(CircleShape).background(Color(0xFF315A4A)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(style.iconRes),
                contentDescription = contentDescription,
                tint = Color.Unspecified,
                modifier = Modifier.fillMaxSize().padding(3.dp),
            )
        }
    } else {
        // Decode raster logos off the UI thread at the constrained display size. Coil's
        // shared memory cache also survives a destination leaving/rejoining composition.
        AsyncImage(
            model = style.iconRes,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = modifier.clip(if (style.circularIcon) CircleShape else RoundedCornerShape(22)),
        )
    }
}
