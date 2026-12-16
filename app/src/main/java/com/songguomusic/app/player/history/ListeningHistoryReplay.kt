package com.songguomusic.app.player.history

import android.content.ContentUris
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.MediaStore
import androidx.media3.common.util.UnstableApi
import com.songguomusic.app.data.listening.ListeningHistoryCursor
import com.songguomusic.app.data.listening.ListeningHistoryEntry
import com.songguomusic.app.data.listening.ListeningHistoryQuery
import com.songguomusic.app.data.listening.ListeningRecordRepository
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.MusicSourceApi
import com.songguomusic.app.data.remote.withNeteasePlaybackAvailability
import com.songguomusic.app.data.remote.originalSongFor
import com.songguomusic.app.data.remote.PlatformAccountRepository
import com.songguomusic.app.data.remote.QishuiPlaybackAccountRepository
import com.songguomusic.app.data.remote.QqPlaybackAccountRepository
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.player.PlayerController
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** History contains no Song credentials. Resolution uses the live application account policy. */
@UnstableApi
@Singleton
class ListeningHistoryReplay @Inject constructor(
    @ApplicationContext private val context: Context,
    private val records: ListeningRecordRepository,
    private val remote: RemoteMusicRepository,
    private val player: PlayerController,
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val qishuiPlayback: QishuiPlaybackAccountRepository,
    private val qqPlayback: QqPlaybackAccountRepository,
    private val settings: SettingsRepository,
    private val sourceApi: MusicSourceApi,
    private val musicPlugins: MusicPluginRepository,
) {
    private val engine = HistoryReplayEngine(
        object : HistoryReplayReader {
            override suspend fun event(eventId: String, date: LocalDate): HistoryReplayTrack? = records.history.event(eventId, date)?.toReplayTrack()
            override suspend fun day(date: LocalDate, maxEntries: Int): List<HistoryReplayTrack> =
                readRecordedDay(date, maxEntries, emptySet())
            override suspend fun currentDeviceScope(): String = records.deviceScopeId()
        },
        object : HistoryReplayResources {
            override suspend fun local(mediaStoreId: Long): HistoryResourceResolution = currentLocalSong(mediaStoreId)
            override suspend fun online(song: Song): HistoryResourceResolution {
                if (!hasInternet()) return offline()
                val resolved = try { withTimeoutOrNull(20_000) {
                    val currentSong = if (song.source == MusicSource.NETEASE) {
                        val details = runCatching {
                            sourceApi.songDetails("[{\"id\":${song.id}}]", netease.cookieOrNull())
                        }.getOrNull()
                        val exact = details?.originalSongFor(song.id)
                        if (exact != null) {
                            song.copy(
                                title = exact.name.ifBlank { song.title },
                                artist = exact.ar.joinToString("/") { it.name }.ifBlank { song.artist },
                                album = exact.al.name.ifBlank { song.album },
                                albumId = exact.al.id,
                                durationMs = exact.dt.takeIf { it > 0 } ?: song.durationMs,
                                remoteArtworkUrl = exact.al.picUrl.takeIf { it.isNotBlank() }
                                    ?.replaceFirst("http://", "https://") ?: song.remoteArtworkUrl,
                                platformData = mapOf("fee" to (details.privileges.firstOrNull { it.id == song.id }?.fee ?: exact.fee).toString()),
                            ).withNeteasePlaybackAvailability(exact, details.privileges.firstOrNull { it.id == song.id })
                        } else {
                            // Private Netease Cloud Disk tracks or transient songDetails misses
                            // can still resolve directly via playbackUrlV1 using the exact song ID.
                            song
                        }
                    } else song
                    remote.resolvePlayback(currentSong)
                } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (!hasInternet()) return offline()
                if (resolved?.song == null) return HistoryResourceResolution(
                    message = resolved?.message ?: "${song.source.displayName}暂时无法读取播放资源，请检查网络后重试",
                    failure = HistoryResourceFailure.UNAVAILABLE,
                )
                return HistoryResourceResolution(resolved.song, resolved.message)
            }
        },
        object : HistoryReplayPlayback {
            override suspend fun captureGuard(): HistoryPlaybackGuard {
                val accounts = accountSignature()
                return withContext(Dispatchers.Main.immediate) { player.captureHistoryPlaybackGuard().copy(accountSignature = accounts) }
            }
            override suspend fun isCurrent(guard: HistoryPlaybackGuard): Boolean =
                withContext(Dispatchers.Main.immediate) { player.isHistoryPlaybackGuardCurrent(guard) }
            override suspend fun playSong(guard: HistoryPlaybackGuard, song: Song, stillRequested: () -> Boolean): Boolean {
                if (!isCurrent(guard) || accountSignature() != guard.accountSignature) return false
                return withContext(Dispatchers.Main.immediate) { stillRequested() && player.playHistorySongIfCurrent(guard, song) }
            }
            override suspend fun enqueueNext(guard: HistoryPlaybackGuard, song: Song, stillRequested: () -> Boolean): Boolean {
                if (!isCurrent(guard) || accountSignature() != guard.accountSignature) return false
                return withContext(Dispatchers.Main.immediate) { stillRequested() && player.enqueueHistoryNextIfCurrent(guard, song) }
            }
            override suspend fun playDay(guard: HistoryPlaybackGuard, songs: List<Song>, date: LocalDate, stillRequested: () -> Boolean): Boolean {
                if (!isCurrent(guard) || accountSignature() != guard.accountSignature) return false
                return withContext(Dispatchers.Main.immediate) { stillRequested() && player.playHistoryDayIfCurrent(guard, songs, date) }
            }
        },
    )

    suspend fun play(eventId: String, date: LocalDate): HistoryReplayResult = engine.play(eventId, date)
    suspend fun enqueueNext(eventId: String, date: LocalDate): HistoryReplayResult = engine.enqueueNext(eventId, date)
    suspend fun playDay(date: LocalDate, excludedSources: Set<String> = emptySet()): HistoryReplayResult =
        if (excludedSources.isEmpty()) engine.playDay(date)
        else engine.playDay(date) { maxEntries -> readRecordedDay(date, maxEntries, excludedSources) }

    internal suspend fun playArchiveDay(
        date: LocalDate,
        readTracks: suspend (maxEntries: Int) -> List<ListeningHistoryEntry>,
    ): HistoryReplayResult = engine.playDay(date) { maxEntries ->
        readTracks(maxEntries).sortedBy(ListeningHistoryEntry::recordedOrder).map { it.toReplayTrack() }
    }

    private suspend fun readRecordedDay(
        date: LocalDate,
        maxEntries: Int,
        excludedSources: Set<String>,
    ): List<HistoryReplayTrack> {
        val query = ListeningHistoryQuery(from = date, to = date)
        val entries = mutableListOf<HistoryReplayTrack>()
        var cursor: ListeningHistoryCursor? = null
        do {
            val page = records.history.page(query, limit = 200, cursor = cursor)
            for (entry in page.entries) {
                if (entry.source in excludedSources) continue
                entries += entry.toReplayTrack()
                if (entries.size > maxEntries) return entries
            }
            cursor = page.nextCursor
        } while (cursor != null)
        return entries.asReversed()
    }

    fun cancel() = engine.cancel()

    internal val activity get() = engine.activity
    internal fun reserve() = engine.reserve()
    internal fun cancelIfStillQuiet(generation: Long): Long? = engine.cancelIfStillQuiet(generation)

    private suspend fun accountSignature(): String {
        val keys = mutableListOf("NETEASE:${netease.session.first()?.profile?.userId ?: "GUEST"}")
        listOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN).forEach { source ->
            val session = platforms.session(source).first()
            keys += "${source.name}:${session?.takeIf { it.loggedIn }?.userId ?: "GUEST"}"
        }
        player.queue.value.mapNotNull(Song::pluginId).distinct().sorted().forEach { id ->
            keys += "PLUGIN:$id:${musicPlugins.accountScope(id)}"
        }
        keys += "PRIVATE:${settings.privatePlaybackAccountEnabled.first()}"
        val qq = qqPlayback.policy.first()
        keys += "QQ_PLAYBACK:${qq.enabled}:${qq.userId}:${qq.cookieFingerprint}:${qq.vipKnown}:${qq.vipType}"
        val playback = qishuiPlayback.policy.first()
        keys += "QISHUI_PLAYBACK:${playback.hasActiveDedicatedAccount}:${playback.userId}:${playback.cookieFingerprint}:" +
            "${playback.vipKnown}:${playback.vipType}:${playback.vipExpireTime}"
        return MessageDigest.getInstance("SHA-256").digest(keys.joinToString("|").toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun hasInternet(): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        manager?.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(false)

    private fun offline() = HistoryResourceResolution(message = "当前无网络，历史仍可查看；联网后再回听", failure = HistoryResourceFailure.OFFLINE)

    private suspend fun currentLocalSong(id: Long): HistoryResourceResolution = withContext(Dispatchers.IO) {
        if (id < 0) return@withContext missingLocal()
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.TRACK)
        try {
            val song = context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                fun text(column: String): String = cursor.getString(cursor.getColumnIndexOrThrow(column)).orEmpty()
                fun number(column: String): Long = cursor.getLong(cursor.getColumnIndexOrThrow(column))
                Song(number(MediaStore.Audio.Media._ID), text(MediaStore.Audio.Media.TITLE), text(MediaStore.Audio.Media.ARTIST),
                    text(MediaStore.Audio.Media.ALBUM), number(MediaStore.Audio.Media.ALBUM_ID), number(MediaStore.Audio.Media.DURATION),
                    null, number(MediaStore.Audio.Media.DATE_ADDED), number(MediaStore.Audio.Media.TRACK).toInt())
            } ?: return@withContext missingLocal()
            // An index row is not evidence that the actual file still exists or is readable.
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                if (descriptor.statSize == 0L) return@withContext missingLocal()
            } ?: return@withContext missingLocal()
            HistoryResourceResolution(song)
        } catch (_: SecurityException) {
            HistoryResourceResolution(message = "请允许松果 SONG 读取本地音频后再回听", failure = HistoryResourceFailure.PERMISSION)
        } catch (_: Exception) { missingLocal() }
    }

    private fun missingLocal() = HistoryResourceResolution(message = "找不到原本地音频文件，请确认文件仍在这台设备上", failure = HistoryResourceFailure.MISSING_LOCAL)
}

private fun ListeningHistoryEntry.toReplayTrack() = HistoryReplayTrack(eventId, snapshot.context.trackIdentity, metadata, snapshot.durationForRuleMs)
