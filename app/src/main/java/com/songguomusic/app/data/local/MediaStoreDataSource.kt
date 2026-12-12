package com.songguomusic.app.data.local

import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.songguomusic.app.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

internal const val MEDIA_STORE_ARTIST_ID = "mediaStoreArtistId"
internal const val MEDIA_STORE_ALBUM_ARTIST = "mediaStoreAlbumArtist"

internal fun String?.mediaStoreTag(): String? =
    this?.trim()?.takeUnless { it.isEmpty() || it.equals("<unknown>", ignoreCase = true) }

internal fun mediaStoreSongProjection(sdk: Int): Array<String> = buildList {
    add(MediaStore.Audio.Media._ID)
    add(MediaStore.Audio.Media.TITLE)
    add(MediaStore.Audio.Media.DISPLAY_NAME)
    add(MediaStore.Audio.Media.ARTIST)
    add(MediaStore.Audio.Media.ARTIST_ID)
    add(MediaStore.Audio.Media.ALBUM)
    add(MediaStore.Audio.Media.ALBUM_ID)
    add(MediaStore.Audio.Media.DURATION)
    add(MediaStore.Audio.Media.DATA)
    add(MediaStore.Audio.Media.DATE_ADDED)
    add(MediaStore.Audio.Media.TRACK)
    add(MediaStore.Audio.Media.SIZE)
    if (sdk >= Build.VERSION_CODES.Q) {
        add(MediaStore.Audio.Media.VOLUME_NAME)
        add(MediaStore.Audio.Media.RELATIVE_PATH)
    }
    if (sdk >= Build.VERSION_CODES.R) add(MediaStore.Audio.Media.ALBUM_ARTIST)
}.toTypedArray()

internal fun mediaStoreSongSelection(sdk: Int): String = buildList {
    add("${MediaStore.Audio.Media.IS_MUSIC} != 0")
    add("${MediaStore.Audio.Media.SIZE} > 0")
    if (sdk >= Build.VERSION_CODES.Q) add("${MediaStore.Audio.Media.IS_PENDING} = 0")
    if (sdk >= Build.VERSION_CODES.R) add("${MediaStore.Audio.Media.IS_TRASHED} = 0")
}.joinToString(" AND ")

/** 通过 MediaStore 扫描本地音乐 */
@Singleton
class MediaStoreDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    internal suspend fun loadCatalog(): LocalAudioCatalog? = withContext(Dispatchers.IO) {
        val entries = mutableListOf<LocalAudioEntry>()
        val primaryRoot = Environment.getExternalStorageDirectory().absolutePath
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                mediaStoreSongProjection(Build.VERSION.SDK_INT),
                mediaStoreSongSelection(Build.VERSION.SDK_INT),
                null,
                MediaStore.Audio.Media.DEFAULT_SORT_ORDER,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val artistIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST_ID)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumArtistCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST)
                } else -1
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                val trackCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val volumeCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.getColumnIndex(MediaStore.Audio.Media.VOLUME_NAME) else -1
                val relativeCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
                while (cursor.moveToNext()) {
                    ensureActive()
                    val id = cursor.getLong(idCol)
                    val duration = cursor.getLong(durationCol).coerceAtLeast(0L)
                    val path = cursor.getString(dataCol)
                    val artistId = if (cursor.isNull(artistIdCol)) 0L else cursor.getLong(artistIdCol)
                    val albumArtist = if (albumArtistCol >= 0) cursor.getString(albumArtistCol).mediaStoreTag() else null
                    val song = Song(
                        id = id,
                        title = cursor.getString(titleCol).mediaStoreTag()
                            ?: cursor.getString(nameCol)?.substringBeforeLast('.')?.mediaStoreTag()
                            ?: "未知歌曲 #$id",
                        artist = cursor.getString(artistCol).mediaStoreTag().orEmpty(),
                        album = cursor.getString(albumCol).mediaStoreTag().orEmpty(),
                        albumId = if (cursor.isNull(albumIdCol)) 0L else cursor.getLong(albumIdCol),
                        durationMs = duration,
                        path = path,
                        dateAddedSec = cursor.getLong(dateCol),
                        track = if (cursor.isNull(trackCol)) 0 else cursor.getInt(trackCol),
                        platformData = buildMap {
                            if (artistId > 0) put(MEDIA_STORE_ARTIST_ID, artistId.toString())
                            if (albumArtist != null) put(MEDIA_STORE_ALBUM_ARTIST, albumArtist)
                        },
                    )
                    entries += LocalAudioEntry(
                        song = song,
                        sizeBytes = if (cursor.isNull(sizeCol)) null else cursor.getLong(sizeCol),
                        folder = LocalScanFolder.fromMediaStore(
                            volumeName = if (volumeCol >= 0) cursor.getString(volumeCol) else null,
                            relativePath = if (relativeCol >= 0) cursor.getString(relativeCol) else null,
                            filePath = path,
                            primaryRoot = primaryRoot,
                        ),
                    )
                }
            } ?: return@withContext null
        } catch (_: SecurityException) {
            return@withContext null
        }
        LocalAudioCatalog(entries)
    }
}
