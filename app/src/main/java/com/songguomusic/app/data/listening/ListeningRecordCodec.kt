package com.songguomusic.app.data.listening

import com.songguomusic.app.player.listening.*
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Explicit, versioned portable fields: never serialize Song or its resolver platformData. */
object ListeningRecordCodec {
    private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }
    const val MAX_EVENTS = 200_000
    const val MAX_SEGMENTS = 1_000_000
    const val MAX_SNAPSHOT_BYTES = 1024 * 1024

    fun encode(snapshot: ListeningEventSnapshot): String {
        validateSnapshot(snapshot)
        return json.encodeToString(PortableSnapshot.from(snapshot)).also {
            require(it.toByteArray(Charsets.UTF_8).size <= MAX_SNAPSHOT_BYTES) { "单次聆听记录过大" }
        }
    }

    fun decode(value: String): ListeningEventSnapshot {
        require(value.toByteArray(Charsets.UTF_8).size <= MAX_SNAPSHOT_BYTES) { "单次聆听记录过大" }
        return try { json.decodeFromString<PortableSnapshot>(value).toSnapshot().also(::validateSnapshot) }
        catch (_: Exception) { throw IllegalArgumentException("聆听记录格式或字段不完整") }
    }

    fun encodeMetadata(value: ListeningTrackMetadata): String = json.encodeToString(sanitizeMetadata(value))
    fun decodeMetadata(value: String): ListeningTrackMetadata = json.decodeFromString(value)

    fun sanitizeMetadata(value: ListeningTrackMetadata): ListeningTrackMetadata {
        require(value.title.length <= 4096 && value.artist.length <= 4096 && value.album.length <= 4096)
        val cover = value.coverUri?.takeIf { text ->
            if (text.length > 8192) false else runCatching {
                val uri = URI(text)
                uri.scheme in setOf("https", "http", "content") && uri.userInfo == null &&
                    uri.rawQuery.orEmpty().split('&').none { part ->
                        part.substringBefore('=').lowercase().let { key ->
                            key.contains("token") || key.contains("cookie") || key.contains("signature") ||
                                key in setOf("auth", "authorization", "password", "secret", "key", "credential")
                        }
                    }
            }.getOrDefault(false)
        }
        return value.copy(coverUri = cover)
    }

    fun validateBackup(records: ListeningRecordBackup) {
        require(records.events.size <= MAX_EVENTS && records.legacyDays.size <= 10_000) { "聆听记录数量超出备份容量" }
        require(records.events.map { it.eventId }.toSet().size == records.events.size) { "重复聆听事件" }
        require(records.events.all { it.recordedOrder > 0 } && records.events.map { it.recordedOrder }.toSet().size == records.events.size) { "聆听记录顺序不完整" }
        var segmentCount = 0L
        records.events.forEach {
            val snapshot = decode(it.snapshotJson)
            require(it.eventId == snapshot.eventId && it.revision == snapshot.revision) { "聆听事件身份或版本不一致" }
            require(sanitizeMetadata(it.metadata) == it.metadata) { "聆听记录含不安全的封面地址" }
            segmentCount += snapshot.segments.size
        }
        require(segmentCount <= MAX_SEGMENTS) { "聆听片段数量超出备份容量" }
        require(records.legacyDays.map { it.date }.toSet().size == records.legacyDays.size)
        records.legacyDays.forEach { day ->
            LocalDate.parse(day.date)
            require(day.listenedMs >= 0 && day.songKeys.size <= 100_000 && day.songKeys.all { it.length in 1..512 })
        }
        records.state?.let {
            require(it.mutationEpoch >= 0)
            require(!it.migrationCompleted || it.cutoverEpochMs != null && !it.legacyDeviceScopeId.isNullOrBlank())
        }
        require(records.events.isEmpty() && records.legacyDays.isEmpty() || records.state?.migrationCompleted == true) { "聆听记录缺少迁移标记" }
    }

    fun validateSnapshot(value: ListeningEventSnapshot) {
        require(value.eventId.length in 1..512 && value.processSessionId.length in 1..512 && value.revision >= 1 && value.listenRuleVersion == 1)
        require(value.context.queueItemUid.length in 1..512 && value.context.playbackGeneration >= 0)
        when (val track = value.context.trackIdentity) {
            is TrackIdentity.Online -> {
                require(isOnlineListeningSource(track.source) && track.id.length in 1..512)
                val source = when (val scope = value.context.accountScope) {
                    is ListeningAccountScope.Online -> scope.source.also { require(scope.userId.length in 1..512) }
                    is ListeningAccountScope.Guest -> scope.source
                    is ListeningAccountScope.Unresolved -> scope.source
                    is ListeningAccountScope.Local -> null
                }
                require(source == track.source)
            }
            is TrackIdentity.Local -> {
                val scope = value.context.accountScope
                require(track.deviceScopeId.length in 1..512 && track.mediaStoreId >= 0 && scope is ListeningAccountScope.Local && scope.deviceScopeId == track.deviceScopeId)
            }
        }
        validateTime(value.startedAt)
        require(value.lastConfirmedAt != null && value.confirmedListenedMs > 0 && value.segments.isNotEmpty())
        validateTime(value.lastConfirmedAt)
        value.endedAt?.let(::validateTime)
        if (value.status == ListeningEventStatus.ENDED) {
            require(value.endedAt != null && value.endReason != null && value.endedAt == value.lastConfirmedAt)
        } else {
            require(value.endedAt == null && value.endReason == null)
        }
        require(value.lastConfirmedAt.monotonicMs >= value.startedAt.monotonicMs)
        require(value.durationForRuleMs == null || value.durationForRuleMs > 0)
        val threshold = value.durationForRuleMs?.let { minOf(30_000L, it / 2 + it % 2) } ?: 30_000L
        require(value.thresholdMs == threshold && value.isEffective == (value.confirmedListenedMs >= threshold))
        var total = 0L
        var previousEnd = value.startedAt.monotonicMs
        value.segments.forEachIndexed { index, segment ->
            require(segment.ordinal == index && segment.revision in 1..value.revision)
            require(segment.listenedMs > 0 && segment.startedAtMonotonicMs >= 0 && segment.endedAtMonotonicMs >= segment.startedAtMonotonicMs)
            require(segment.startedAtMonotonicMs >= previousEnd) { "聆听活动片段顺序异常" }
            previousEnd = segment.endedAtMonotonicMs
            require(segment.endedAtMonotonicMs - segment.startedAtMonotonicMs == segment.listenedMs)
            require(Math.subtractExact(segment.endedAtEpochMs, segment.startedAtEpochMs) == segment.listenedMs)
            val zone = ZoneId.of(segment.zoneId)
            val instant = Instant.ofEpochMilli(segment.startedAtEpochMs)
            require(LocalDate.parse(segment.date) == instant.atZone(zone).toLocalDate())
            require(segment.offsetSeconds == zone.rules.getOffset(instant).totalSeconds)
            require(segment.startPositionMs == null || segment.startPositionMs >= 0)
            require(segment.endPositionMs == null || segment.endPositionMs >= 0)
            total = Math.addExact(total, segment.listenedMs)
        }
        require(total == value.confirmedListenedMs && value.firstActivityDate == value.segments.first().date)
        val last = value.segments.last()
        require(value.lastConfirmedAt == ListeningTime(last.endedAtMonotonicMs, last.endedAtEpochMs, last.zoneId))
        require(value.hasTrialPlayback == value.segments.any { it.isTrial })
        value.uncertainIntervals.forEach { require(it.startMonotonicMs >= 0 && it.endMonotonicMs > it.startMonotonicMs) }
    }

    private fun validateTime(time: ListeningTime) { require(time.monotonicMs >= 0); ZoneId.of(time.zoneId); Instant.ofEpochMilli(time.epochMs) }
}

private val ONLINE_LISTENING_SOURCES = setOf("NETEASE", "QQ", "KUGOU", "QISHUI", "BODIAN", "SPOTIFY")
private val PLUGIN_SOURCE_ID_REGEX = Regex("[A-Za-z0-9._-]{1,128}")

internal fun isOnlineListeningSource(source: String): Boolean =
    source in ONLINE_LISTENING_SOURCES ||
        (source.startsWith("PLUGIN:") && PLUGIN_SOURCE_ID_REGEX.matches(source.removePrefix("PLUGIN:")))


@Serializable
private data class PortableTime(val monotonicMs: Long, val epochMs: Long, val zoneId: String) {
    fun toTime() = ListeningTime(monotonicMs, epochMs, zoneId)
    companion object { fun from(t: ListeningTime) = PortableTime(t.monotonicMs, t.epochMs, t.zoneId) }
}

@Serializable
private data class PortableSegment(
    val ordinal: Int, val revision: Long, val date: String, val zoneId: String, val offsetSeconds: Int,
    val startedAtEpochMs: Long, val endedAtEpochMs: Long, val startedAtMonotonicMs: Long, val endedAtMonotonicMs: Long,
    val startPositionMs: Long?, val endPositionMs: Long?, val listenedMs: Long, val isTrial: Boolean,
) {
    fun toSegment() = ListeningSegmentSnapshot(ordinal, revision, date, zoneId, offsetSeconds, startedAtEpochMs, endedAtEpochMs, startedAtMonotonicMs, endedAtMonotonicMs, startPositionMs, endPositionMs, listenedMs, isTrial)
    companion object { fun from(s: ListeningSegmentSnapshot) = PortableSegment(s.ordinal, s.revision, s.date, s.zoneId, s.offsetSeconds, s.startedAtEpochMs, s.endedAtEpochMs, s.startedAtMonotonicMs, s.endedAtMonotonicMs, s.startPositionMs, s.endPositionMs, s.listenedMs, s.isTrial) }
}

@Serializable
private data class PortableUncertainty(val startMonotonicMs: Long, val endMonotonicMs: Long, val reason: String) {
    fun toInterval() = ListeningUncertainInterval(startMonotonicMs, endMonotonicMs, ListeningUncertaintyReason.valueOf(reason))
}

@Serializable
private data class PortableSnapshot(
    val eventId: String, val processSessionId: String,
    val trackKind: String, val source: String?, val trackId: String?, val isFallback: Boolean,
    val deviceScopeId: String?, val mediaStoreId: Long?, val accountKind: String, val accountUserId: String?,
    val queueItemUid: String, val playbackGeneration: Long, val listenRuleVersion: Int, val revision: Long,
    val startedAt: PortableTime, val lastConfirmedAt: PortableTime?, val endedAt: PortableTime?,
    val status: String, val endReason: String?, val durationForRuleMs: Long?, val thresholdMs: Long,
    val confirmedListenedMs: Long, val firstActivityDate: String?, val isEffective: Boolean, val hasTrialPlayback: Boolean,
    val segments: List<PortableSegment>, val uncertainIntervals: List<PortableUncertainty>, val markers: List<String>,
) {
    fun toSnapshot(): ListeningEventSnapshot {
        val track = when (trackKind) {
            "ONLINE" -> TrackIdentity.Online(requireNotNull(source), requireNotNull(trackId), isFallback).also { require(deviceScopeId == null && mediaStoreId == null) }
            "LOCAL" -> TrackIdentity.Local(requireNotNull(deviceScopeId), requireNotNull(mediaStoreId)).also { require(source == null && trackId == null && !isFallback) }
            else -> error("Unknown track kind")
        }
        val scope = when (accountKind) {
            "ONLINE" -> ListeningAccountScope.Online(requireNotNull(source), requireNotNull(accountUserId))
            "GUEST" -> ListeningAccountScope.Guest(requireNotNull(source)).also { require(accountUserId == null) }
            "UNRESOLVED" -> ListeningAccountScope.Unresolved(requireNotNull(source)).also { require(accountUserId == null) }
            "LOCAL" -> ListeningAccountScope.Local(requireNotNull(deviceScopeId)).also { require(accountUserId == null) }
            else -> error("Unknown account kind")
        }
        return ListeningEventSnapshot(eventId, processSessionId, ListeningContext(track, scope, queueItemUid, playbackGeneration),
            listenRuleVersion, revision, startedAt.toTime(), lastConfirmedAt?.toTime(), endedAt?.toTime(), ListeningEventStatus.valueOf(status),
            endReason?.let(ListeningEndReason::valueOf), durationForRuleMs, thresholdMs, confirmedListenedMs, firstActivityDate,
            isEffective, hasTrialPlayback, segments.map { it.toSegment() }, uncertainIntervals.map { it.toInterval() }, markers.map(ListeningMarker::valueOf))
    }
    companion object {
        fun from(s: ListeningEventSnapshot): PortableSnapshot {
            val online = s.context.trackIdentity as? TrackIdentity.Online
            val local = s.context.trackIdentity as? TrackIdentity.Local
            val account = s.context.accountScope
            return PortableSnapshot(s.eventId, s.processSessionId, if (online != null) "ONLINE" else "LOCAL", online?.source,
                online?.id, online?.isFallback ?: false, local?.deviceScopeId, local?.mediaStoreId,
                when (account) { is ListeningAccountScope.Online -> "ONLINE"; is ListeningAccountScope.Guest -> "GUEST"; is ListeningAccountScope.Unresolved -> "UNRESOLVED"; is ListeningAccountScope.Local -> "LOCAL" },
                (account as? ListeningAccountScope.Online)?.userId, s.context.queueItemUid, s.context.playbackGeneration, s.listenRuleVersion,
                s.revision, PortableTime.from(s.startedAt), s.lastConfirmedAt?.let(PortableTime::from), s.endedAt?.let(PortableTime::from),
                s.status.name, s.endReason?.name, s.durationForRuleMs, s.thresholdMs, s.confirmedListenedMs, s.firstActivityDate,
                s.isEffective, s.hasTrialPlayback, s.segments.map(PortableSegment::from), s.uncertainIntervals.map { PortableUncertainty(it.startMonotonicMs, it.endMonotonicMs, it.reason.name) }, s.markers.map { it.name })
        }
    }
}

internal fun trackKey(track: TrackIdentity): String = when (track) {
    is TrackIdentity.Online -> "${if (track.isFallback) "FALLBACK" else "ONLINE"}:${track.source}:${track.id}"
    is TrackIdentity.Local -> "LOCAL:${track.deviceScopeId}:${track.mediaStoreId}"
}

internal fun accountKey(scope: ListeningAccountScope): String = when (scope) {
    is ListeningAccountScope.Online -> "ONLINE:${scope.source}:${scope.userId}"
    is ListeningAccountScope.Guest -> "GUEST:${scope.source}"
    is ListeningAccountScope.Unresolved -> "UNRESOLVED:${scope.source}"
    is ListeningAccountScope.Local -> "LOCAL:${scope.deviceScopeId}"
}
