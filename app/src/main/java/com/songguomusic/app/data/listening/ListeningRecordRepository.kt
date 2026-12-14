package com.songguomusic.app.data.listening

import androidx.room.withTransaction
import com.songguomusic.app.data.db.AppDatabase
import com.songguomusic.app.player.listening.*
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Singleton
class ListeningRecordRepository @Inject constructor(
    private val database: AppDatabase,
    private val legacySource: ListeningLegacySource,
) {
    private val dao get() = database.listeningRecordDao()
    private val json = Json { ignoreUnknownKeys = false }
    val history: ListeningHistoryReader by lazy {
        ListeningHistoryReader(RoomListeningHistorySource(database) { initializeAndImportLegacy(); Unit })
    }

    val controlState: Flow<ListeningRecordState> = dao.observeState().map { it?.toState() ?: ListeningRecordState() }

    fun observeRecordedPluginSources(): Flow<Set<String>> = dao.observeRecordedPluginSources().map { it.toSet() }

    suspend fun initializeAndImportLegacy(): ListeningRecordState {
        val existing = dao.state()
        if (existing?.migrationCompleted == true) return existing.toState()
        val days = legacySource.readDays()
        val scope = legacySource.deviceScopeId()
        require(scope.isNotBlank())
        days.forEach { LocalDate.parse(it.date); require(it.listenedMs >= 0) }
        require(days.map { it.date }.distinct().size == days.size)
        return database.withTransaction {
            val state = dao.state()?.toState() ?: ListeningRecordState()
            if (state.migrationCompleted) return@withTransaction state
            dao.putLegacy(days.map { ListeningLegacyDayEntity(it.date, it.listenedMs, json.encodeToString(it.songKeys)) })
            val imported = state.copy(migrationCompleted = true, cutoverEpochMs = legacySource.nowEpochMs(), legacyDeviceScopeId = scope)
            dao.putState(imported.toEntity())
            imported
        }
    }

    suspend fun deviceScopeId(): String = legacySource.deviceScopeId()

    suspend fun setRecordingEnabled(enabled: Boolean): ListeningRecordState {
        initializeAndImportLegacy()
        return database.withTransaction {
            val state = requireNotNull(dao.state()).toState()
            if (state.recordingEnabled == enabled) state else state.copy(
                recordingEnabled = enabled,
                mutationEpoch = Math.incrementExact(state.mutationEpoch),
            ).also { dao.putState(it.toEntity()) }
        }
    }

    suspend fun commit(
        write: ListeningWrite,
        metadata: ListeningTrackMetadata? = null,
        expectedMutationEpoch: Long? = null,
    ): ListeningSnapshotDecision {
        val incoming = write.snapshot
        if (!incoming.isPersistable) return ListeningSnapshotDecision.NO_CHANGE
        ListeningRecordCodec.validateSnapshot(incoming)
        require((write.kind == ListeningWriteKind.END) == (incoming.status == ListeningEventStatus.ENDED))
        return database.withTransaction {
            val state = dao.state()?.toState() ?: error("聆听记录尚未初始化")
            require(state.migrationCompleted)
            if (expectedMutationEpoch != null && expectedMutationEpoch != state.mutationEpoch) return@withTransaction ListeningSnapshotDecision.IGNORE_OLDER
            if (!state.recordingEnabled && incoming.status != ListeningEventStatus.ENDED) return@withTransaction ListeningSnapshotDecision.IGNORE_OLDER
            val old = dao.event(incoming.eventId)
            val decision = compareListeningSnapshots(old?.let { ListeningRecordCodec.decode(it.snapshotJson) }, incoming)
            if (decision == ListeningSnapshotDecision.INSERT || decision == ListeningSnapshotDecision.UPDATE) {
                val captured = old?.let { ListeningRecordCodec.decodeMetadata(it.metadataJson) } ?: metadata ?: ListeningTrackMetadata("", "")
                val order = old?.recordedOrder ?: Math.incrementExact(dao.lastOrder())
                dao.putEvent(incoming.toEntity(captured, order))
                dao.deleteSegments(incoming.eventId)
                dao.putSegments(incoming.toSegmentEntities())
            }
            decision
        }
    }

    suspend fun loadRecoverySnapshots(): List<ListeningEventSnapshot> = dao.unendedEvents().map { ListeningRecordCodec.decode(it.snapshotJson) }

    suspend fun snapshotForBackup(): ListeningRecordBackup {
        initializeAndImportLegacy()
        return database.withTransaction { ListeningRecordBackup(
            events = buildList {
                var offset = 0
                while (true) {
                    val page = dao.eventsPage(200, offset)
                    addAll(page.map { it.toStoredEvent() })
                    if (page.size < 200) break
                    offset += page.size
                }
            },
            legacyDays = dao.legacyDays().map { ListeningLegacyDay(it.date, it.listenedMs, json.decodeFromString(it.songKeysJson)) },
            state = dao.state()?.toState(),
        ).also(ListeningRecordCodec::validateBackup) }
    }

    /** Intended for isolated restore validation; production restore stages replacement files. */
    suspend fun restoreForBackup(records: ListeningRecordBackup) {
        ListeningRecordCodec.validateBackup(records)
        database.withTransaction {
            ListeningRecordSchema.restoreInto(database.openHelper.writableDatabase, records)
        }
    }
}

internal fun ListeningRecordStateEntity.toState() = ListeningRecordState(recordingEnabled, migrationCompleted, cutoverEpochMs, legacyDeviceScopeId, mutationEpoch)
internal fun ListeningRecordState.toEntity() = ListeningRecordStateEntity(recordingEnabled = recordingEnabled, migrationCompleted = migrationCompleted, cutoverEpochMs = cutoverEpochMs, legacyDeviceScopeId = legacyDeviceScopeId, mutationEpoch = mutationEpoch)

internal fun ListeningEventEntity.toStoredEvent() = ListeningStoredEvent(eventId, revision, snapshotJson, ListeningRecordCodec.decodeMetadata(metadataJson), recordedOrder)
internal fun ListeningEventSnapshot.toEntity(metadata: ListeningTrackMetadata, order: Long) = ListeningEventEntity(
    eventId, revision, status.name, requireNotNull(firstActivityDate), trackKey(context.trackIdentity), accountKey(context.accountScope),
    confirmedListenedMs, order, ListeningRecordCodec.encode(this), ListeningRecordCodec.encodeMetadata(metadata),
    isEffective, hasTrialPlayback,
)
internal fun ListeningEventSnapshot.toSegmentEntities() = segments.map { ListeningSegmentEntity(eventId, it.ordinal, it.date, it.listenedMs) }
