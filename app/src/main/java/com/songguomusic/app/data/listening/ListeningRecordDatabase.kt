package com.songguomusic.app.data.listening

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import com.songguomusic.app.data.musicarchive.LISTENING_EVENT_SOURCE_SQL
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "listening_events", indices = [Index("firstActivityDate"), Index("trackKey"), Index("accountScopeKey"), Index(value = ["recordedOrder"], unique = true), Index(value = ["trackKey", "accountScopeKey", "isEffective", "hasTrialPlayback"])])
data class ListeningEventEntity(
    @PrimaryKey val eventId: String,
    val revision: Long,
    val status: String,
    val firstActivityDate: String,
    val trackKey: String,
    val accountScopeKey: String,
    val confirmedListenedMs: Long,
    val recordedOrder: Long,
    val snapshotJson: String,
    val metadataJson: String,
    @ColumnInfo(defaultValue = "0") val isEffective: Boolean = false,
    @ColumnInfo(defaultValue = "0") val hasTrialPlayback: Boolean = false,
)

@Entity(tableName = "listening_segments", primaryKeys = ["eventId", "ordinal"], indices = [Index("date"), Index(value = ["eventId", "date"]), Index(value = ["date", "eventId", "listenedMs"])])
data class ListeningSegmentEntity(
    val eventId: String,
    val ordinal: Int,
    val date: String,
    val listenedMs: Long,
)

@Entity(tableName = "listening_legacy_days")
data class ListeningLegacyDayEntity(@PrimaryKey val date: String, val listenedMs: Long, val songKeysJson: String)

@Entity(tableName = "listening_record_state")
data class ListeningRecordStateEntity(
    @PrimaryKey val id: Int = 1,
    val recordingEnabled: Boolean,
    val migrationCompleted: Boolean,
    val cutoverEpochMs: Long?,
    val legacyDeviceScopeId: String?,
    val mutationEpoch: Long,
)

data class ListeningHistoryDayRow(
    val eventCount: Int,
    val recordedListenedMs: Long,
    val legacyListenedMs: Long,
    val legacySongKeysJson: String?,
    val recordingEnabled: Boolean,
    val cutoverEpochMs: Long?,
)

@Dao
interface ListeningRecordDao {
    @Query("SELECT * FROM listening_record_state WHERE id = 1")
    suspend fun state(): ListeningRecordStateEntity?
    @Query("SELECT * FROM listening_record_state WHERE id = 1")
    fun observeState(): Flow<ListeningRecordStateEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putState(state: ListeningRecordStateEntity)
    @Query("SELECT * FROM listening_events WHERE eventId = :eventId")
    suspend fun event(eventId: String): ListeningEventEntity?
    @Query("SELECT * FROM listening_events ORDER BY recordedOrder ASC LIMIT :limit OFFSET :offset")
    suspend fun eventsPage(limit: Int, offset: Int): List<ListeningEventEntity>
    @Query("SELECT * FROM listening_events WHERE status != 'ENDED' ORDER BY recordedOrder ASC")
    suspend fun unendedEvents(): List<ListeningEventEntity>
    @Query("SELECT COALESCE(MAX(recordedOrder), 0) FROM listening_events")
    suspend fun lastOrder(): Long
    @Query("""SELECT e.* FROM listening_events e
        WHERE e.recordedOrder <= :upperOrder AND e.recordedOrder < :beforeOrder
          AND (:source IS NULL OR (:source = 'LOCAL' AND e.trackKey LIKE 'LOCAL:%')
               OR e.trackKey LIKE ('ONLINE:' || :source || ':%')
               OR e.trackKey LIKE ('FALLBACK:' || :source || ':%'))
          AND EXISTS (SELECT 1 FROM listening_segments s WHERE s.eventId = e.eventId
               AND (:from IS NULL OR s.date >= :from) AND (:to IS NULL OR s.date <= :to))
        ORDER BY e.recordedOrder DESC LIMIT :limit""")
    suspend fun historyPage(from: String?, to: String?, source: String?, upperOrder: Long, beforeOrder: Long, limit: Int): List<ListeningEventEntity>
    @Query("""SELECT
        (SELECT COUNT(DISTINCT eventId) FROM listening_segments WHERE date = :date) AS eventCount,
        (SELECT COALESCE(SUM(listenedMs), 0) FROM listening_segments WHERE date = :date) AS recordedListenedMs,
        COALESCE((SELECT listenedMs FROM listening_legacy_days WHERE date = :date), 0) AS legacyListenedMs,
        (SELECT songKeysJson FROM listening_legacy_days WHERE date = :date) AS legacySongKeysJson,
        COALESCE((SELECT recordingEnabled FROM listening_record_state WHERE id = 1), 1) AS recordingEnabled,
        (SELECT cutoverEpochMs FROM listening_record_state WHERE id = 1) AS cutoverEpochMs""")
    fun observeHistoryDay(date: String): Flow<ListeningHistoryDayRow>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putEvent(event: ListeningEventEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSegments(segments: List<ListeningSegmentEntity>)
    @Query("DELETE FROM listening_segments WHERE eventId = :eventId")
    suspend fun deleteSegments(eventId: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putLegacy(days: List<ListeningLegacyDayEntity>)
    @Query("SELECT * FROM listening_legacy_days ORDER BY date DESC")
    suspend fun legacyDays(): List<ListeningLegacyDayEntity>

    @Query("""WITH sources AS (
        SELECT $LISTENING_EVENT_SOURCE_SQL AS source FROM listening_events e
        WHERE e.trackKey GLOB 'ONLINE:PLUGIN:*' OR e.trackKey GLOB 'FALLBACK:PLUGIN:*'
    ) SELECT DISTINCT source FROM sources WHERE source GLOB 'PLUGIN:*'""")
    fun observeRecordedPluginSources(): Flow<List<String>>
}
