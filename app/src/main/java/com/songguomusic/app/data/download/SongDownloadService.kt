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
import kotlinx.coroutines.flow.collect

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
            downloads.activeSummary.collect { summary ->
                if (downloads.tasks.value.none { it.status in setOf(DownloadTaskStatus.QUEUED, DownloadTaskStatus.RESOLVING,
                        DownloadTaskStatus.DOWNLOADING, DownloadTaskStatus.TAGGING, DownloadTaskStatus.SAVING) }) {
                    stopSelfResult(startId)
                } else getSystemService(NotificationManager::class.java).notify(notificationId, notification(summary))
            }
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
