package com.songguomusic.app.data.repository

import com.songguomusic.app.data.db.FavoriteDao
import com.songguomusic.app.data.db.FavoriteEntity
import com.songguomusic.app.data.db.PlaylistDao
import com.songguomusic.app.data.db.PlaylistEntity
import com.songguomusic.app.data.db.PlaylistSongEntity
import com.songguomusic.app.data.prefs.DailyHeartRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import javax.inject.Inject
import javax.inject.Singleton

/** "我喜欢的音乐"是系统固定歌单，用负数 ID 与自建歌单区分 */
const val FAVORITES_PLAYLIST_ID = -1L

/** 歌单仓库：自建歌单 CRUD + 收藏（固定歌单）+ 歌单内歌曲管理 */
@Singleton
class PlaylistRepository @Inject constructor(
    private val playlistDao: PlaylistDao,
    private val favoriteDao: FavoriteDao,
    private val dailyHearts: DailyHeartRepository,
) {

    /** 自建歌单列表 */
    val playlists: Flow<List<PlaylistEntity>> = playlistDao.observeAll()

    val favoriteIds: Flow<Set<Long>> = favoriteDao.observeAll()
        .map { list -> list.map { it.songId }.toSet() }

    val favoriteIdsForUi = favoriteIds.shareIn(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        started = SharingStarted.WhileSubscribed(60_000L),
        replay = 1,
    )

    internal val playlistMemberships = playlistDao.observeAllSongs()

    val playlistSongCounts: Flow<Map<Long, Int>> = playlistDao.observeSongCounts()
        .map { rows -> rows.associate { it.playlistId to it.songCount } }

    fun observePlaylist(id: Long): Flow<PlaylistEntity?> =
        if (id == FAVORITES_PLAYLIST_ID) {
            flowOf(PlaylistEntity(id = FAVORITES_PLAYLIST_ID, name = "", createdAt = 0))
        } else {
            playlists.map { list -> list.firstOrNull { it.id == id } }
        }

    /** 歌单内歌曲 ID（保持添加顺序：新添加的在前） */
    fun observeSongIds(id: Long): Flow<List<Long>> =
        if (id == FAVORITES_PLAYLIST_ID) {
            favoriteDao.observeAll().map { list -> list.map { it.songId } }
        } else {
            playlistDao.observeSongs(id).map { list -> list.map { it.songId } }
        }

    suspend fun createPlaylist(name: String): Long =
        playlistDao.insert(PlaylistEntity(name = name, createdAt = System.currentTimeMillis()))

    suspend fun renamePlaylist(id: Long, name: String) = playlistDao.rename(id, name)

    suspend fun deletePlaylist(id: Long) {
        require(id != FAVORITES_PLAYLIST_ID) { "“我喜欢的音乐”是固定歌单，不能删除" }
        playlistDao.deleteById(id)
        playlistDao.deleteSongsOfPlaylist(id)
    }

    suspend fun addSongToPlaylist(playlistId: Long, songId: Long) {
        if (playlistId == FAVORITES_PLAYLIST_ID) {
            val wasFavorite = songId in favoriteIds.first()
            favoriteDao.insert(FavoriteEntity(songId, System.currentTimeMillis()))
            if (!wasFavorite) dailyHearts.recordConfirmed("LOCAL", "", songId.toString(), liked = true)
        } else {
            playlistDao.addSong(PlaylistSongEntity(playlistId, songId, System.currentTimeMillis()))
        }
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        if (playlistId == FAVORITES_PLAYLIST_ID) {
            favoriteDao.deleteById(songId)
            dailyHearts.recordConfirmed("LOCAL", "", songId.toString(), liked = false)
        } else {
            playlistDao.removeSong(playlistId, songId)
        }
    }

    suspend fun toggleFavorite(songId: Long) {
        if (favoriteIds.first().contains(songId)) {
            favoriteDao.deleteById(songId)
            dailyHearts.recordConfirmed("LOCAL", "", songId.toString(), liked = false)
        } else {
            favoriteDao.insert(FavoriteEntity(songId, System.currentTimeMillis()))
            dailyHearts.recordConfirmed("LOCAL", "", songId.toString(), liked = true)
        }
    }
}
