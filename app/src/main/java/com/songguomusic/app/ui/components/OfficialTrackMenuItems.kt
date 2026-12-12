package com.songguomusic.app.ui.components

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.officialTrackUrl
import com.songguomusic.app.ui.theme.SongText as Text

/** QQ offers an explicit link to its official recording page. */
internal fun launchOfficialTrack(song: Song, launch: (url: String, appPackage: String?) -> Boolean): Boolean {
    val url = song.officialTrackUrl() ?: return false
    return launch(url, "com.tencent.qqmusic") || launch(url, null)
}

internal fun openOfficialTrack(context: Context, song: Song) {
    val opened = launchOfficialTrack(song) { url, appPackage ->
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(appPackage)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
    if (!opened) AppNoticeCenter.post("无法打开${song.source.displayName}歌曲页", failure = true)
}

private fun copyOfficialTrackUrl(context: Context, url: String) {
    val copied = try {
        context.getSystemService(ClipboardManager::class.java)?.let { clipboard ->
            clipboard.setPrimaryClip(ClipData.newPlainText("歌曲链接", url))
            true
        } == true
    } catch (_: RuntimeException) {
        false
    }
    if (!copied) AppNoticeCenter.post("未能复制歌曲链接", failure = true)
    else if (Build.VERSION.SDK_INT < 33) AppNoticeCenter.post("已复制歌曲链接")
}

@Composable
internal fun OfficialTrackMenuItems(song: Song, onDismiss: () -> Unit) {
    val url = remember(song) { song.officialTrackUrl() } ?: return
    val context = LocalContext.current
    GlassDropdownMenuItem(
        text = { Text("打开官方歌曲页") },
        leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
        executeImmediately = true,
        onClick = {
            onDismiss()
            openOfficialTrack(context, song)
        },
    )
    GlassDropdownMenuItem(
        text = { Text("复制歌曲链接") },
        leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
        executeImmediately = true,
        onClick = {
            onDismiss()
            copyOfficialTrackUrl(context, url)
        },
    )
}
