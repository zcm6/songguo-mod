package com.songguomusic.app.data.repository

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import com.songguomusic.app.data.local.LocalCatalogCache
import com.songguomusic.app.data.local.LocalScanFolder
import com.songguomusic.app.data.local.LocalScanSettings
import com.songguomusic.app.data.local.MediaStoreDataSource
import com.songguomusic.app.data.local.VolumeRevision
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.prefs.LocalScanPreferences
import com.songguomusic.app.data.prefs.dataStore
import com.songguomusic.app.util.hasAudioPermission
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext

/** 曲库浏览、目录选择和旧播放记录共享同一份原始 MediaStore 快照。 */
@Singleton
class MusicRepository internal constructor(
    private val preferences: LocalScanPreferences,
    private val catalogCache: LocalCatalogCache,
) {
    @Inject
    constructor(mediaStoreDataSource: MediaStoreDataSource, @ApplicationContext context: Context) : this(
        LocalScanPreferences(context.dataStore),
        LocalCatalogCache({ hasAudioPermission(context) }, SystemClock::elapsedRealtime,
            { volumeRevisions(context) }, mediaStoreDataSource::loadCatalog),
    )

    val canReadSongs: Boolean get() = catalogCache.hasFullAccess

    internal suspend fun readScanSettings(): LocalScanSettings = preferences.settings.first()
    internal suspend fun saveScanSettings(settings: LocalScanSettings) = preferences.save(settings)

    internal suspend fun loadScanFolders(): List<LocalScanFolder> = withContext(Dispatchers.Default) {
        if (!canReadSongs) throw SecurityException()
        val folders = catalogCache.load(forceRefresh = false, checkMediaChanges = true)?.folders
        if (!canReadSongs) throw SecurityException()
        folders ?: throw IOException("暂时无法读取音乐目录")
    }

    /** 旧会话只保存了 MediaStore ID，可读原曲即使被浏览筛选隐藏也能恢复。 */
    internal suspend fun loadSongsForPlayback(forceRefresh: Boolean = false): List<Song> = withContext(Dispatchers.Default) {
        catalogCache.load(forceRefresh = forceRefresh, checkMediaChanges = true)?.playbackSongs.orEmpty()
    }

    suspend fun loadSongs(forceRefresh: Boolean = false, reportUnavailable: Boolean = false,
        checkMediaChanges: Boolean = false): List<Song> =
        observeSongs(forceRefresh, reportUnavailable, checkMediaChanges).first().getOrThrow()

    /** 每次订阅只在首读执行显式刷新。设置提交后重算当前视图，临时读取失败仍能接收下一次设置。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun observeSongs(forceRefresh: Boolean = false, reportUnavailable: Boolean = true,
        checkMediaChanges: Boolean = true): Flow<Result<List<Song>>> = flow {
        var firstRead = true
        emitAll(preferences.settings.mapLatest { settings ->
            try {
                val catalog = catalogCache.load(
                    forceRefresh = firstRead && forceRefresh,
                    checkMediaChanges = checkMediaChanges && (firstRead || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R),
                )
                firstRead = false
                if (catalog == null && reportUnavailable) throw IOException("暂时无法读取本地音乐")
                Result.success(catalog?.visibleSongs(settings).orEmpty())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            }
        })
    }.catch { failure ->
        if (failure !is IOException) throw failure
        emit(Result.failure(failure))
    }.flowOn(Dispatchers.Default)

    fun invalidate() = catalogCache.invalidate()
}

private suspend fun volumeRevisions(context: Context): Map<String, VolumeRevision>? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
    return withContext(Dispatchers.IO) {
        try {
            MediaStore.getExternalVolumeNames(context).associateWith { volume ->
                VolumeRevision(MediaStore.getVersion(context, volume), MediaStore.getGeneration(context, volume))
            }
        } catch (_: RuntimeException) {
            null
        }
    }
}
