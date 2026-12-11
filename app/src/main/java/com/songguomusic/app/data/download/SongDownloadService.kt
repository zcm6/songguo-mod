package com.songguomusic.app.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull

internal suspend fun collectDownloadServiceLifecycle(
    hasWorkingTasks: Flow<Boolean>,
    summary: Flow<DownloadActiveSummary>,
    onUpdateNotification: (DownloadActiveSummary) -> Unit,
    onStopService: () -> Unit,
) = coroutineScope {
    if (hasWorkingTasks is StateFlow<Boolean> && !hasWorkingTasks.value) {
        onStopService()
        return@coroutineScope
    }
    var stopRequested = false
    val notificationJob = launch {
        summary.collect { current ->
            if (!stopRequested) onUpdateNotification(current)
        }
    }
    try {
        val working = hasWorkingTasks.firstOrNull { !it }
        if (working == false) {
            stopRequested = true
            notificationJob.cancel()
            onStopService()
        }
    } finally {
        notificationJob.cancel()
    }
}

@AndroidEntryPoint
class SongDownloadService : Service() {
    @Inject lateinit var downloads: SongDownloadRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Songguo:Downloads")
            .apply { setReferenceCounted(false) }
    }
    private val channel = "song_download_progress"
    private val notificationId = 4871

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "歌曲下载", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val first = notification(downloads.activeSummary.value)
        if (Build.VERSION.SDK_INT >= 29) startForeground(notificationId, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(notificationId, first)
        if (!wakeLock.isHeld) wakeLock.acquire()
        observer?.cancel()
        observer = scope.launch {
            collectDownloadServiceLifecycle(
                hasWorkingTasks = downloads.hasWorkingTasks,
                summary = downloads.activeSummary,
                onUpdateNotification = { summary ->
                    getSystemService(NotificationManager::class.java).notify(notificationId, notification(summary))
                },
                onStopService = {
                    if (stopSelfResult(startId)) {
                        if (wakeLock.isHeld) wakeLock.release()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    }
                },
            )
        }
        return START_NOT_STICKY
    }

    private fun notification(summary: DownloadActiveSummary) = Notification.Builder(this, channel)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(summary.currentTitle.ifBlank { "歌曲下载" })
        .setContentText("下载中 ${summary.activeCount} · 等待 ${summary.queuedCount} · 已完成 ${summary.completedInBatch}")
        .setProgress(100, summary.progressPercent, summary.progressPercent == 0)
        .setOngoing(true).setOnlyAlertOnce(true).build()

    override fun onDestroy() {
        scope.cancel()
        if (wakeLock.isHeld) wakeLock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
