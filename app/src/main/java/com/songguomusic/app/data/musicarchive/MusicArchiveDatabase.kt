package com.songguomusic.app.data.musicarchive

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** No event foreign key: clearing statistical activity cannot cascade into someone's story. */
@Entity(tableName = "music_archive_memories", indices = [Index("date"), Index(value = ["pinned", "date", "updatedAt"])])
data class MusicArchiveMemoryEntity(
    @PrimaryKey val id: String,
    val date: String,
    val story: String,
    val mood: String?,
    val pinned: Boolean,
    val trackReferenceJson: String?,
    val createdAt: Long,
    val updatedAt: Long,
)

data class MusicArchiveMonthSummaryRow(
    val recordedListenedMs: Long,
    val legacyListenedMs: Long,
    val recordedDayCount: Int,
    val legacyDayCount: Int,
    val totalTrackCount: Int,
    val eventCount: Int,
)

data class MusicArchiveTrackRow(
    val eventId: String,
    val revision: Long,
    val recordedOrder: Long,
    val snapshotJson: String,
    val metadataJson: String,
    val periodListenedMs: Long,
    val eventCount: Int,
    val recordDays: Int,
    val firstDate: String,
    val lastDate: String,
    val effectiveRecordDays: Int,
)

data class MusicArchiveCalendarCoverRow(
    val date: String,
    val eventId: String,
    val recordedOrder: Long,
    val trackKey: String,
    val accountScopeKey: String,
    val metadataJson: String,
)

data class MusicArchiveCalendarDayRow(val date: String, val listenedMs: Long, val songCount: Int)

data class MusicArchiveTrackDayRow(val date: String, val listenedMs: Long, val eventCount: Int)

private const val TRACK_AFTER_KIND_SQL = "substr(e.trackKey,instr(e.trackKey,':')+1)"

/** The event table must use alias e. Plugin IDs are case-sensitive and have no colon. */
internal const val LISTENING_EVENT_SOURCE_SQL = """CASE
    WHEN e.trackKey GLOB 'LOCAL:*' THEN 'LOCAL'
    WHEN $TRACK_AFTER_KIND_SQL GLOB 'PLUGIN:*' THEN
        substr($TRACK_AFTER_KIND_SQL,1,6+instr(substr($TRACK_AFTER_KIND_SQL,8),':'))
    ELSE substr($TRACK_AFTER_KIND_SQL,1,instr($TRACK_AFTER_KIND_SQL,':')-1)
    END"""

private const val CALENDAR_SOURCE_FILTER_SQL = """AND (:excludedSourceKeys='' OR
    instr(:excludedSourceKeys,'|'||($LISTENING_EVENT_SOURCE_SQL)||'|')=0)"""

@Dao
interface MusicArchiveDao {
    @Query("SELECT * FROM music_archive_memories WHERE date BETWEEN :from AND :to ORDER BY pinned DESC,date DESC,updatedAt DESC,id ASC LIMIT :limit")
    fun observeMemories(from: String, to: String, limit: Int): Flow<List<MusicArchiveMemoryEntity>>
    @Query("SELECT * FROM music_archive_memories WHERE id = :id")
    suspend fun memory(id: String): MusicArchiveMemoryEntity?
    @Query("SELECT COUNT(*) FROM music_archive_memories")
    suspend fun memoryCount(): Int
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMemory(memory: MusicArchiveMemoryEntity)
    @Query("DELETE FROM music_archive_memories WHERE id = :id")
    suspend fun deleteMemory(id: String)
    @Query("SELECT * FROM music_archive_memories ORDER BY id ASC")
    suspend fun memoriesForBackup(): List<MusicArchiveMemoryEntity>

    @Query("""WITH qualifying AS (
        SELECT s.date, s.eventId, s.listenedMs, e.trackKey, e.accountScopeKey
        FROM listening_segments s INNER JOIN listening_events e ON e.eventId=s.eventId
        WHERE s.date BETWEEN :from AND :to AND s.listenedMs>0 AND e.confirmedListenedMs>=:minimumListenedMs
        $CALENDAR_SOURCE_FILTER_SQL
    ) SELECT
        (SELECT COALESCE(SUM(listenedMs),0) FROM qualifying) AS recordedListenedMs,
        (SELECT COALESCE(SUM(listenedMs),0) FROM listening_legacy_days
            WHERE :excludedSourceKeys='' AND date BETWEEN :from AND :to) AS legacyListenedMs,
        (SELECT COUNT(DISTINCT date) FROM qualifying) AS recordedDayCount,
        (SELECT COUNT(*) FROM listening_legacy_days WHERE :excludedSourceKeys='' AND date BETWEEN :from AND :to) AS legacyDayCount,
        (SELECT COUNT(*) FROM (SELECT trackKey, accountScopeKey FROM qualifying GROUP BY trackKey, accountScopeKey)) AS totalTrackCount,
        (SELECT COUNT(DISTINCT eventId) FROM qualifying) AS eventCount""")
    suspend fun monthSummary(from: String, to: String, minimumListenedMs: Long,
        excludedSourceKeys: String): MusicArchiveMonthSummaryRow

    /** Rank scoped identities before fetching only this page's representative snapshots. */
    @Query("""SELECT e.eventId,e.revision,e.recordedOrder,e.snapshotJson,e.metadataJson,
        t.periodListenedMs,t.eventCount,t.recordDays,t.firstDate,t.lastDate,0 AS effectiveRecordDays
        FROM (SELECT e.trackKey,e.accountScopeKey,SUM(s.listenedMs) AS periodListenedMs,
            COUNT(DISTINCT e.eventId) AS eventCount,1 AS recordDays,:date AS firstDate,:date AS lastDate,
            MAX(e.recordedOrder) AS latestOrder,
            CASE WHEN MAX(e.recordedOrder)=:calendarCoverOrder THEN 1 ELSE 0 END AS calendarCoverRank
            FROM listening_events e INNER JOIN listening_segments s ON e.eventId=s.eventId
            WHERE s.date=:date AND s.listenedMs>0 AND e.confirmedListenedMs>=:minimumListenedMs
            $CALENDAR_SOURCE_FILTER_SQL
            GROUP BY e.trackKey,e.accountScopeKey
            ORDER BY calendarCoverRank DESC,eventCount DESC,periodListenedMs DESC,e.trackKey ASC,e.accountScopeKey ASC
            LIMIT :limit OFFSET :offset) t
        INNER JOIN listening_events e ON e.recordedOrder=t.latestOrder
        ORDER BY t.calendarCoverRank DESC,t.eventCount DESC,t.periodListenedMs DESC,t.trackKey ASC,t.accountScopeKey ASC""")
    suspend fun dayTracks(date: String, limit: Int, offset: Int, minimumListenedMs: Long,
        excludedSourceKeys: String, calendarCoverOrder: Long? = null): List<MusicArchiveTrackRow>

    /** One real, latest qualifying snapshot per day, compatible with pre-window-function SQLite. */
    @Query("""SELECT d.date,e.eventId,e.recordedOrder,e.trackKey,e.accountScopeKey,e.metadataJson FROM
        (SELECT s.date,MAX(e.recordedOrder) AS latestOrder FROM listening_segments s
        INNER JOIN listening_events e ON e.eventId=s.eventId
        WHERE s.date BETWEEN :from AND :to AND s.listenedMs>0 AND e.confirmedListenedMs>=:minimumListenedMs
        $CALENDAR_SOURCE_FILTER_SQL
        GROUP BY s.date) d INNER JOIN listening_events e ON e.recordedOrder=d.latestOrder
        ORDER BY d.date ASC""")
    suspend fun calendarCovers(from: String, to: String, minimumListenedMs: Long,
        excludedSourceKeys: String): List<MusicArchiveCalendarCoverRow>

    /** A month returns at most 31 lightweight rows, without decoding any event snapshots. */
    @Query("""SELECT d.date,SUM(d.listenedMs) AS listenedMs,COUNT(*) AS songCount FROM
        (SELECT s.date,e.trackKey,e.accountScopeKey,SUM(s.listenedMs) AS listenedMs
        FROM listening_segments s INNER JOIN listening_events e ON e.eventId=s.eventId
        WHERE s.date BETWEEN :from AND :to AND s.listenedMs>0 AND e.confirmedListenedMs>=:minimumListenedMs
        $CALENDAR_SOURCE_FILTER_SQL
        GROUP BY s.date,e.trackKey,e.accountScopeKey) d
        GROUP BY d.date ORDER BY d.date ASC""")
    suspend fun calendarDays(from: String, to: String, minimumListenedMs: Long,
        excludedSourceKeys: String): List<MusicArchiveCalendarDayRow>

    @Query("""SELECT e.eventId,e.revision,e.recordedOrder,e.snapshotJson,e.metadataJson,
        t.periodListenedMs,t.eventCount,t.recordDays,t.firstDate,t.lastDate,0 AS effectiveRecordDays
        FROM (SELECT SUM(s.listenedMs) AS periodListenedMs,COUNT(DISTINCT e.eventId) AS eventCount,
        COUNT(DISTINCT s.date) AS recordDays,MIN(s.date) AS firstDate,MAX(s.date) AS lastDate,
        MAX(e.recordedOrder) AS latestOrder FROM listening_segments s
        INNER JOIN listening_events e ON e.eventId=s.eventId
        WHERE e.trackKey=:trackKey AND e.accountScopeKey=:accountScopeKey AND s.date<=:today
        AND s.listenedMs>0 AND e.confirmedListenedMs>=:minimumListenedMs) t
        INNER JOIN listening_events e ON e.recordedOrder=t.latestOrder""")
    suspend fun trackSummary(trackKey: String, accountScopeKey: String, today: String,
        minimumListenedMs: Long): MusicArchiveTrackRow?

    @Query("""SELECT s.date,SUM(s.listenedMs) AS listenedMs,COUNT(DISTINCT e.eventId) AS eventCount
        FROM listening_segments s INNER JOIN listening_events e ON e.eventId=s.eventId
        WHERE e.trackKey=:trackKey AND e.accountScopeKey=:accountScopeKey AND s.date<=:today
        AND s.date<:before AND s.listenedMs>0 AND e.confirmedListenedMs>=:minimumListenedMs
        GROUP BY s.date ORDER BY s.date DESC LIMIT :limit""")
    suspend fun trackDays(trackKey: String, accountScopeKey: String, today: String, before: String,
        limit: Int, minimumListenedMs: Long): List<MusicArchiveTrackDayRow>
}
