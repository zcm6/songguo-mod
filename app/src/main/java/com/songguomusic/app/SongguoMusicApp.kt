package com.songguomusic.app

import android.app.Application
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.PlatformContext
import com.songguomusic.app.player.PlayerController
import com.songguomusic.app.network.SongHttpClients
import com.songguomusic.app.util.createArtworkImageLoader
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class SongguoMusicApp : Application(), SingletonImageLoader.Factory {

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        if (!isPluginLoginProcess()) com.songguomusic.app.data.backup.BackupInstaller.install(dataDir)
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader = createArtworkImageLoader(context, httpClients.artwork)

    @Inject
    lateinit var httpClients: SongHttpClients

    @Inject
    lateinit var playerController: dagger.Lazy<PlayerController>

    override fun onCreate() {
        super.onCreate()
        if (isPluginLoginProcess()) return
        // Defer constructing the full PlayerController graph until after Application.onCreate()
        // so MainActivity cold-start inflation and first-frame composition are not blocked.
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            playerController.get().restoreSession()
        }
    }

    private fun isPluginLoginProcess(): Boolean {
        val name = if (android.os.Build.VERSION.SDK_INT >= 28) {
            getProcessName()
        } else {
            runCatching {
                java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000').trim()
            }.getOrDefault("")
        }
        return name.endsWith(":plugin_login")
    }
}
