package com.songguomusic.app.data.listening

import com.songguomusic.app.player.listening.ListeningEventSnapshot
import com.songguomusic.app.player.listening.ListeningTime
import java.time.LocalDate
import java.util.Locale

/** Filters describe stored facts. A keyword is literal text in title or artist, never SQL. */
data class ListeningHistoryQuery(
    val keyword: String = "",
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val source: String? = null,
) {
    internal fun normalized(): ListeningHistoryQuery {
        require(keyword.length <= 4096) { "查找文字过长" }
        require(from == null || to == null || !from.isAfter(to)) { "结束日期不能早于开始日期" }
        val requestedSource = source?.trim()
        val normalizedSource = requestedSource?.let {
            if (it.startsWith("PLUGIN:")) it else it.uppercase(Locale.ROOT)
        }
        require(normalizedSource == null || normalizedSource in setOf("LOCAL", "PLUGIN") || isOnlineListeningSource(normalizedSource)) { "未知歌曲来源" }
        return copy(keyword = keyword.trim(), source = normalizedSource)
    }

    internal companion object {
        val SOURCES = setOf("LOCAL", "NETEASE", "QQ", "KUGOU", "QISHUI", "BODIAN", "SPOTIFY", "PLUGIN")
    }
}

/** The first page fixes the upper order; new records cannot displace an already loaded page. */
data class ListeningHistoryCursor(
    val upperRecordedOrder: Long,
    val beforeRecordedOrder: Long,
    val query: ListeningHistoryQuery,
)

/**
 * One event with its activity on one displayed date. A day query shows a midnight event on both
 * days; a multi-day search returns it once, locating its newest matching activity date.
 */
data class ListeningHistoryEntry(
    val eventId: String,
    val recordedOrder: Long,
    val snapshot: ListeningEventSnapshot,
    val metadata: ListeningTrackMetadata,
    val date: LocalDate,
    val dayListenedMs: Long,
    val firstDayActivity: ListeningTime,
    val lastDayActivity: ListeningTime,
    val isCrossDay: Boolean,
) {
    val source: String get() = when (val identity = snapshot.context.trackIdentity) {
        is com.songguomusic.app.player.listening.TrackIdentity.Online -> identity.source
        is com.songguomusic.app.player.listening.TrackIdentity.Local -> "LOCAL"
    }
}

data class ListeningHistoryPage(
    val entries: List<ListeningHistoryEntry>,
    val nextCursor: ListeningHistoryCursor?,
    val upperRecordedOrder: Long,
    val scannedEventCount: Int,
)

/** Old summaries have no fabricated song snapshots and are deliberately reported separately. */
data class ListeningHistoryDaySummary(
    val date: LocalDate,
    val eventCount: Int,
    val recordedListenedMs: Long,
    val legacyListenedMs: Long,
    val legacySongCount: Int,
    val recordingEnabled: Boolean,
    val cutoverEpochMs: Long?,
)
