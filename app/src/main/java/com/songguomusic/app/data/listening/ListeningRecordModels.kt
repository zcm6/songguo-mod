package com.songguomusic.app.data.listening

import java.time.LocalDate
import kotlinx.serialization.Serializable

/** A historical display snapshot; no playback URL, platform data or credential is accepted. */
@Serializable
data class ListeningTrackMetadata(
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUri: String? = null,
)

@Serializable
data class ListeningLegacyDay(val date: String, val listenedMs: Long, val songKeys: List<String>)

@Serializable
data class ListeningStoredEvent(
    val eventId: String,
    val revision: Long,
    val snapshotJson: String,
    val metadata: ListeningTrackMetadata,
    val recordedOrder: Long = 0,
)

@Serializable
data class ListeningRecordState(
    val recordingEnabled: Boolean = true,
    val migrationCompleted: Boolean = false,
    val cutoverEpochMs: Long? = null,
    val legacyDeviceScopeId: String? = null,
    val mutationEpoch: Long = 0,
)

@Serializable
data class ListeningRecordBackup(
    val events: List<ListeningStoredEvent> = emptyList(),
    val legacyDays: List<ListeningLegacyDay> = emptyList(),
    val state: ListeningRecordState? = null,
)

/** Only the legacy store and device-local scope are injected; tests never open user preferences. */
interface ListeningLegacySource {
    suspend fun readDays(): List<ListeningLegacyDay>
    suspend fun deviceScopeId(): String
    fun nowEpochMs(): Long
}
