package com.songguomusic.app.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import com.songguomusic.app.data.listening.ListeningEventEntity
import com.songguomusic.app.data.listening.ListeningSegmentEntity
import com.songguomusic.app.data.listening.ListeningLegacyDayEntity
import com.songguomusic.app.data.listening.ListeningRecordStateEntity
import com.songguomusic.app.data.listening.ListeningRecordDao
import com.songguomusic.app.data.listening.ListeningRecordSchema
import com.songguomusic.app.data.musicarchive.MusicArchiveDao
import com.songguomusic.app.data.musicarchive.MusicArchiveMemoryEntity
import com.songguomusic.app.data.musicarchive.MusicArchiveSchema

@Entity(tableName = "favorites", indices = [Index("addedAt")])
data class FavoriteEntity(
    @PrimaryKey val songId: Long,
    val addedAt: Long,
)

@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
)

@Entity(
    tableName = "playlist_songs",
    primaryKeys = ["playlistId", "songId"],
    indices = [Index(value = ["playlistId", "addedAt"])],
)
data class PlaylistSongEntity(
    val playlistId: Long,
    val songId: Long,
    val addedAt: Long,
)

data class PlaylistSongCount(
    val playlistId: Long,
    val songCount: Int,
)

@Entity(tableName = "recent_plays", indices = [Index("playedAt")])
data class RecentPlayEntity(
    @PrimaryKey val songId: Long,
    val playedAt: Long,
)

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<FavoriteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(favorite: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE songId = :songId")
    suspend fun deleteById(songId: Long)
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<PlaylistEntity>>

    @Insert
    suspend fun insert(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun deleteSongsOfPlaylist(playlistId: Long)

    @Query("SELECT * FROM playlist_songs WHERE playlistId = :playlistId ORDER BY addedAt DESC")
    fun observeSongs(playlistId: Long): Flow<List<PlaylistSongEntity>>

    @Query("SELECT * FROM playlist_songs")
    fun observeAllSongs(): Flow<List<PlaylistSongEntity>>

    @Query("SELECT playlistId, COUNT(*) AS songCount FROM playlist_songs GROUP BY playlistId")
    fun observeSongCounts(): Flow<List<PlaylistSongCount>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addSong(entry: PlaylistSongEntity)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun removeSong(playlistId: Long, songId: Long)
}

@Dao
interface RecentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: RecentPlayEntity)

    @Query("SELECT * FROM recent_plays ORDER BY playedAt DESC LIMIT 30")
    fun observeRecent(): Flow<List<RecentPlayEntity>>
}

@Database(
    entities = [
        FavoriteEntity::class,
        PlaylistEntity::class,
        PlaylistSongEntity::class,
        RecentPlayEntity::class,
        ListeningEventEntity::class,
        ListeningSegmentEntity::class,
        ListeningLegacyDayEntity::class,
        ListeningRecordStateEntity::class,
        MusicArchiveMemoryEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun favoriteDao(): FavoriteDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun recentDao(): RecentDao
    abstract fun listeningRecordDao(): ListeningRecordDao
    abstract fun musicArchiveDao(): MusicArchiveDao

    companion object {
        internal const val FILE_NAME = "songguomusic.db"

        /** Purely additive covering & sort indices; existing tables and rows are untouched. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_favorites_addedAt` ON `favorites` (`addedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_songs_playlistId_addedAt` ON `playlist_songs` (`playlistId`, `addedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_recent_plays_playedAt` ON `recent_plays` (`playedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_segments_date_eventId_listenedMs` ON `listening_segments` (`date`, `eventId`, `listenedMs`)")
            }
        }

        /** One additive upgrade; v3 snapshots were encoded by the canonical listening codec. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE listening_events ADD COLUMN isEffective INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE listening_events ADD COLUMN hasTrialPlayback INTEGER NOT NULL DEFAULT 0")
                // Canonical Boolean fields contain no whitespace. Read once during migration,
                // then all live writes keep these lightweight facts in step with the snapshot.
                db.execSQL("UPDATE listening_events SET isEffective=CASE WHEN instr(snapshotJson,'\"isEffective\":true')>0 THEN 1 ELSE 0 END,hasTrialPlayback=CASE WHEN instr(snapshotJson,'\"hasTrialPlayback\":true')>0 THEN 1 ELSE 0 END")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_trackKey_accountScopeKey_isEffective_hasTrialPlayback` ON `listening_events` (`trackKey`,`accountScopeKey`,`isEffective`,`hasTrialPlayback`)")
                MusicArchiveSchema.createStatements.forEach(db::execSQL)
            }
        }
        /** Additive migration: the four legacy tables and their rows are untouched. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ListeningRecordSchema.createStatements.forEach(db::execSQL)
            }
        }
        /** v1（仅收藏表）→ v2：新增歌单、歌单歌曲、最近播放 */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlists` " +
                        "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `playlist_songs` " +
                        "(`playlistId` INTEGER NOT NULL, `songId` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`playlistId`, `songId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `recent_plays` " +
                        "(`songId` INTEGER PRIMARY KEY NOT NULL, `playedAt` INTEGER NOT NULL)"
                )
            }
        }
    }
}
