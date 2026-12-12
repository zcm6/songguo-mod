package com.songguomusic.app.ui.screens.library

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import com.songguomusic.app.util.hasAudioPermission

@Composable
internal fun rememberLocalAudioPermissionRequest(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val report by rememberUpdatedState(onResult)
    var previouslyDenied by rememberSaveable(permission) { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        previouslyDenied = !granted
        report(granted)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val granted = hasAudioPermission(context)
        previouslyDenied = !granted
        report(granted)
    }
    return remember(context, activity, permission, request, settings) {
        {
            when {
                hasAudioPermission(context) -> {
                    previouslyDenied = false
                    report(true)
                }
                previouslyDenied && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission) -> {
                    settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }
                else -> request.launch(permission)
            }
        }
    }
}
