package com.songguomusic.app.ui.screens.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.songguomusic.app.ui.components.GlassIconButton
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.theme.SongText as Text
import kotlin.math.sin

private const val HeadingHandoff = .31f

internal data class SettingsHeadingPose(
    val detail: Boolean,
    val scaleX: Float,
    val scaleY: Float,
    val shiftDp: Float,
)

/** The label changes once at its thinnest pose. Its baseline stays attached to the left edge. */
internal fun settingsHeadingPose(progress: Float): SettingsHeadingPose {
    val position = progress.coerceIn(0f, 1f)
    val detail = position >= HeadingHandoff
    val release = if (detail) (position - HeadingHandoff) / (1f - HeadingHandoff)
        else (HeadingHandoff - position) / HeadingHandoff
    val height = if (detail) {
        // Let the stretched label slightly overshoot before the page has settled.
        1f - (1f - release) * (1f - release) * (1f - release) +
            .18f * sin(release * Math.PI).toFloat()
    } else {
        release * release * (3f - 2f * release)
    }
    val overshoot = (progress - position).coerceIn(-.12f, .12f)
    return SettingsHeadingPose(
        detail = detail,
        scaleX = .82f + .18f * height + .20f * overshoot,
        scaleY = .06f + .94f * height + .35f * -overshoot,
        shiftDp = 3f * (1f - release),
    )
}

@Composable
internal fun SettingsNavigationHeader(
    category: SettingsCategory?,
    progress: () -> Float,
    onDismiss: () -> Unit,
    enabled: Boolean,
    showDismiss: Boolean = true,
    pageHeader: Boolean = false,
) {
    val latestProgress by rememberUpdatedState(progress)
    val detail by remember { derivedStateOf { latestProgress() >= HeadingHandoff } }
    val ink = MaterialTheme.colorScheme.onSurface
    val titleStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = PageHeaderMetrics.TitleWeight)
        .let {
            if (pageHeader) it.copy(fontSize = PageHeaderMetrics.PageTitleSize,
                lineHeight = PageHeaderMetrics.PageTitleLineHeight) else it
        }
    Row(
        Modifier.fillMaxWidth()
            .padding(
                start = if (pageHeader) 4.dp else 18.dp,
                end = if (pageHeader) 4.dp else 9.dp,
                top = if (pageHeader) 10.dp else 15.dp,
                bottom = if (pageHeader) 10.dp else 14.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
            Text(
                text = category?.title?.takeIf { detail } ?: "设置",
                modifier = Modifier.testTag("settings_header_title").graphicsLayer {
                    val pose = settingsHeadingPose(latestProgress())
                    transformOrigin = TransformOrigin(0f, .5f)
                    scaleX = pose.scaleX
                    scaleY = pose.scaleY
                    translationY = pose.shiftDp.dp.toPx()
                },
                style = titleStyle, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (showDismiss) {
            GlassIconButton(onClick = onDismiss, enabled = enabled, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Filled.Close, "关闭", Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .76f))
            }
        }
    }
}
