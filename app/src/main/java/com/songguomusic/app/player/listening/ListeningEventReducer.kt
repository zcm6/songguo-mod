package com.songguomusic.app.player.listening

import java.time.Instant
import java.time.ZoneId
import java.util.Collections

/**
 * A single-process listening ledger. Callers serialize inputs and persist [ListeningWrite]
 * snapshots atomically; this class neither observes a player nor knows whether a write succeeded.
 */
class ListeningEventReducer(
    private val processSessionId: String,
    private val clock: ListeningClock,
    private val idFactory: ListeningIdFactory,
    initialRecordingEnabled: Boolean = true,
    initialRecoverySnapshots: List<ListeningEventSnapshot> = emptyList(),
) {
    private var recordingEnabled = initialRecordingEnabled
    private var lastAccepted: Accepted? = null
    private val acceptedBoundaries = LinkedHashSet<String>()
    private var event: Event? = null

    /** Only confirmed, successfully persisted snapshots may be supplied by the caller. */
    val recoverySnapshots: List<ListeningEventSnapshot> = recover(initialRecoverySnapshots)

    val currentEvent: ListeningEventSnapshot? get() = event?.snapshot()
    internal val currentEventId: String? get() = event?.id
    private var cachedZoneKey: String? = null
    private var cachedZone: ZoneId? = null
    private var cachedDayZoneKey: String? = null
    private var cachedDayStartEpoch: Long = Long.MIN_VALUE
    private var cachedDayEndEpoch: Long = Long.MIN_VALUE
    private var cachedDayDate: String = ""
    private var cachedDayOffsetSeconds: Int = 0

    private fun resolveZone(zoneId: String): ZoneId {
        if (zoneId == cachedZoneKey) cachedZone?.let { return it }
        return ZoneId.of(zoneId).also {
            cachedZoneKey = zoneId
            cachedZone = it
        }
    }

    init {
        require(processSessionId.isNotBlank()) { "A process session ID is required" }
    }

    fun reduce(input: ListeningInput): ListeningReduction = reduceInternal(input, includeCurrentSnapshot = true)

    /** Hot-path sampling entry: avoids allocating a full ListeningEventSnapshot on no-write ticks. */
    internal fun reduceForPersistence(input: ListeningInput): ListeningReduction =
        reduceInternal(input, includeCurrentSnapshot = false)

    private fun reduceInternal(input: ListeningInput, includeCurrentSnapshot: Boolean): ListeningReduction {
        if (input.processSessionId != processSessionId) {
            return ignored(ListeningDiagnostic.FOREIGN_PROCESS_OBSERVATION, includeCurrentSnapshot)
        }
        val now = input.sampledAt ?: clock.now()
        val previous = lastAccepted
        if (previous != null && (now.monotonicMs < previous.time.monotonicMs ||
                input.inputSequence <= previous.sequence)) {
            return ignored(ListeningDiagnostic.STALE_OBSERVATION, includeCurrentSnapshot)
        }
        val boundary = input.boundary
        if (boundary != null && boundary.id in acceptedBoundaries) {
            return ignored(ListeningDiagnostic.DUPLICATE_BOUNDARY, includeCurrentSnapshot)
        }
        validate(input, now)

        val writes = mutableListOf<ListeningWrite>()
        val oldEvent = event
        val dt = previous?.let { now.monotonicMs - it.time.monotonicMs } ?: 0L
        var nextAnchor = now
        val boundaryKind = boundary?.kind
        var forceCheckpoint = boundaryKind == ListeningBoundaryKind.CHECKPOINT ||
            boundaryKind == ListeningBoundaryKind.SEEK ||
            boundaryKind == ListeningBoundaryKind.RESOURCE_REPLACED

        if (oldEvent != null && previous != null) {
            val changedContext = input.state.context != oldEvent.context
            val endsExplicitly = boundaryKind == ListeningBoundaryKind.END ||
                boundaryKind == ListeningBoundaryKind.INTENT_CHANGED ||
                boundaryKind == ListeningBoundaryKind.ACCOUNT_SCOPE_CHANGED ||
                boundaryKind == ListeningBoundaryKind.RECORDING_DISABLED
            if (changedContext && !endsExplicitly) {
                if (oldEvent.status == ListeningEventStatus.ACTIVE && dt > 0) {
                    oldEvent.uncertain(previous.time.monotonicMs, now.monotonicMs)
                }
                finish(oldEvent, ListeningEndReason.CONTEXT_CHANGED_UNOBSERVED, writes)
            } else {
                val before = boundary?.beforeState
                val intervalState = before ?: input.state
                val requiresBefore = boundary?.kind == ListeningBoundaryKind.SEEK ||
                    boundary?.kind == ListeningBoundaryKind.RESOURCE_REPLACED || changedContext
                val intervalObserved = intervalState.context == oldEvent.context &&
                    (!requiresBefore || before != null)
                if (oldEvent.status == ListeningEventStatus.ACTIVE) {
                    if (dt > MAX_CONFIRMED_GAP_MS || !intervalObserved) {
                        if (dt > 0) oldEvent.uncertain(previous.time.monotonicMs, now.monotonicMs)
                    } else if (dt > 0) {
                        val beforeConfirmed = oldEvent.confirmedMs
                        oldEvent.confirm(previous.time, dt, previous.state, intervalState)
                        val afterConfirmed = oldEvent.confirmedMs
                        val effectiveThreshold = oldEvent.effectiveThresholdMs()
                        if ((beforeConfirmed < effectiveThreshold && afterConfirmed >= effectiveThreshold) ||
                            (beforeConfirmed < SHORT_LISTEN_THRESHOLD_MS && afterConfirmed >= SHORT_LISTEN_THRESHOLD_MS)
                        ) {
                            forceCheckpoint = true
                        }
                    }
                }
                // Attribution anchors can change while paused or across an unobserved gap.
                // Settle any confirmed old-zone interval first; marking never adds duration.
                val predictedEpoch = Math.addExact(previous.time.epochMs, dt)
                val clockChanged = distance(now.epochMs, predictedEpoch) > WALL_CLOCK_TOLERANCE_MS
                val zoneChanged = if (previous.time.zoneId == now.zoneId &&
                    previous.time.zoneId == cachedDayZoneKey &&
                    previous.time.epochMs in cachedDayStartEpoch until cachedDayEndEpoch &&
                    now.epochMs in cachedDayStartEpoch until cachedDayEndEpoch
                ) {
                    false
                } else {
                    val oldZone = resolveZone(previous.time.zoneId)
                    val newZone = resolveZone(now.zoneId)
                    val oldOffset = oldZone.rules.getOffset(Instant.ofEpochMilli(previous.time.epochMs))
                    val newOffset = newZone.rules.getOffset(Instant.ofEpochMilli(now.epochMs))
                    oldZone != newZone || oldOffset != newOffset
                }
                if (clockChanged) oldEvent.mark(ListeningMarker.CLOCK_CHANGED)
                if (zoneChanged) oldEvent.mark(ListeningMarker.ZONE_CHANGED)
                if (clockChanged || zoneChanged) forceCheckpoint = true
                nextAnchor = if (clockChanged || zoneChanged) now else now.copy(epochMs = predictedEpoch)
                if (intervalState.context == oldEvent.context) oldEvent.takeDuration(intervalState)
            }
        }

        when (boundary?.kind) {
            ListeningBoundaryKind.END, ListeningBoundaryKind.INTENT_CHANGED ->
                event?.let { finish(it, requireNotNull(boundary.endReason), writes) }
            ListeningBoundaryKind.ACCOUNT_SCOPE_CHANGED ->
                event?.let { finish(it, ListeningEndReason.ACCOUNT_SCOPE_CHANGED, writes) }
            ListeningBoundaryKind.RECORDING_DISABLED -> {
                event?.let { finish(it, ListeningEndReason.RECORDING_DISABLED, writes) }
                recordingEnabled = false
            }
            ListeningBoundaryKind.RECORDING_ENABLED -> recordingEnabled = true
            ListeningBoundaryKind.SEEK -> event?.closeSegment()
            ListeningBoundaryKind.RESOURCE_REPLACED -> {
                if (boundary.beforeState?.isTrial != input.state.isTrial) event?.closeSegment()
            }
            ListeningBoundaryKind.CHECKPOINT, null -> Unit
        }

        if (recordingEnabled && input.state.isActuallyPlaying && input.state.context != null && event == null) {
            val eventId = idFactory.newEventId()
            require(eventId.isNotBlank()) { "The event ID factory returned an empty ID" }
            event = Event(eventId, input.state.context, nextAnchor, input.state)
        }
        event?.let { current ->
            if (input.state.context == current.context) current.takeDuration(input.state)
            val status = if (recordingEnabled && input.state.isActuallyPlaying &&
                input.state.context == current.context) ListeningEventStatus.ACTIVE else ListeningEventStatus.SUSPENDED
            if (current.status != status) {
                current.status = status
                current.bumpRevision()
                current.closeSegment()
                forceCheckpoint = true
            }
            if (previous?.state?.isTrial != input.state.isTrial) current.closeSegment()
            if (current.confirmedMs > 0 && (forceCheckpoint ||
                    (status == ListeningEventStatus.ACTIVE &&
                        now.monotonicMs - current.lastCheckpointMonotonicMs >= CHECKPOINT_INTERVAL_MS))) {
                writes += ListeningWrite(ListeningWriteKind.CHECKPOINT, current.snapshot())
                current.lastCheckpointMonotonicMs = now.monotonicMs
            }
        }

        lastAccepted = Accepted(input.inputSequence, nextAnchor, input.state)
        if (boundary != null) {
            acceptedBoundaries += boundary.id
            if (acceptedBoundaries.size > MAX_ACCEPTED_BOUNDARIES) {
                val oldest = acceptedBoundaries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                }
            }
        }
        val currentSnapshot = if (includeCurrentSnapshot) currentEvent else null
        return ListeningReduction(currentSnapshot, immutable(writes), emptyList())
    }

    private fun ignored(diagnostic: ListeningDiagnostic, includeCurrentSnapshot: Boolean) =
        ListeningReduction(if (includeCurrentSnapshot) currentEvent else null, emptyList(), listOf(diagnostic))

    private fun finish(current: Event, reason: ListeningEndReason, writes: MutableList<ListeningWrite>) {
        current.status = ListeningEventStatus.ENDED
        current.endReason = reason
        current.bumpRevision()
        current.closeSegment()
        if (current.confirmedMs > 0) writes += ListeningWrite(ListeningWriteKind.END, current.snapshot())
        if (event === current) event = null
    }

    private fun validate(input: ListeningInput, now: ListeningTime) {
        require(input.inputSequence >= 0 && now.monotonicMs >= 0) { "Negative input sequence or monotonic time" }
        resolveZone(now.zoneId)
        validateState(input.state)
        input.boundary?.let { boundary ->
            require(boundary.id.isNotBlank()) { "A boundary ID is required" }
            boundary.beforeState?.let(::validateState)
            if (boundary.kind == ListeningBoundaryKind.END || boundary.kind == ListeningBoundaryKind.INTENT_CHANGED) {
                require(boundary.endReason != null) { "An end reason is required" }
            }
        }
    }

    private fun validateState(state: ListeningPlaybackState) {
        require(state.positionMs >= 0) { "Negative media position" }
        state.context?.let { context ->
            require(context.queueItemUid.isNotBlank() && context.playbackGeneration >= 0) { "Invalid playback intent" }
            when (val track = context.trackIdentity) {
                is TrackIdentity.Online -> require(track.source.isNotBlank() && track.id.isNotBlank())
                is TrackIdentity.Local -> require(track.deviceScopeId.isNotBlank() && track.mediaStoreId >= 0)
            }
            when (val scope = context.accountScope) {
                is ListeningAccountScope.Online -> require(scope.source.isNotBlank() && scope.userId.isNotBlank())
                is ListeningAccountScope.Guest -> require(scope.source.isNotBlank())
                is ListeningAccountScope.Unresolved -> require(scope.source.isNotBlank())
                is ListeningAccountScope.Local -> require(scope.deviceScopeId.isNotBlank())
            }
            when (val track = context.trackIdentity) {
                is TrackIdentity.Online -> {
                    val scopeSource = when (val scope = context.accountScope) {
                        is ListeningAccountScope.Online -> scope.source
                        is ListeningAccountScope.Guest -> scope.source
                        is ListeningAccountScope.Unresolved -> scope.source
                        is ListeningAccountScope.Local -> null
                    }
                    require(scopeSource == track.source) { "Track and account sources differ" }
                }
                is TrackIdentity.Local -> {
                    val scope = context.accountScope
                    require(scope is ListeningAccountScope.Local && scope.deviceScopeId == track.deviceScopeId) {
                        "Track and account device scopes differ"
                    }
                }
            }
        }
    }

    private fun recover(snapshots: List<ListeningEventSnapshot>): List<ListeningEventSnapshot> {
        val latest = linkedMapOf<String, ListeningEventSnapshot>()
        snapshots.forEach { incoming ->
            require(incoming.confirmedListenedMs >= 0 && incoming.revision >= 0)
            require(incoming.segments.sumOf { it.listenedMs } == incoming.confirmedListenedMs)
            val stored = latest[incoming.eventId]
            when (compareListeningSnapshots(stored, incoming)) {
                ListeningSnapshotDecision.INSERT, ListeningSnapshotDecision.UPDATE -> latest[incoming.eventId] = incoming
                ListeningSnapshotDecision.INTEGRITY_CONFLICT -> error("Conflicting recovery snapshots")
                ListeningSnapshotDecision.IGNORE_OLDER, ListeningSnapshotDecision.NO_CHANGE -> Unit
            }
        }
        return immutable(latest.values.filter { it.isPersistable && it.status != ListeningEventStatus.ENDED }.map {
            require(it.lastConfirmedAt != null && it.segments.isNotEmpty()) { "Missing recovery confirmation" }
            it.copy(
                revision = Math.incrementExact(it.revision),
                endedAt = it.lastConfirmedAt,
                status = ListeningEventStatus.ENDED,
                endReason = ListeningEndReason.PROCESS_INTERRUPTED,
                segments = immutable(it.segments),
                uncertainIntervals = immutable(it.uncertainIntervals),
                markers = immutable(it.markers),
            )
        })
    }

    private data class Accepted(val sequence: Long, val time: ListeningTime, val state: ListeningPlaybackState)

    private inner class Event(
        val id: String,
        val context: ListeningContext,
        val startedAt: ListeningTime,
        initialState: ListeningPlaybackState,
    ) {
        var revision = 1L
        var status = ListeningEventStatus.ACTIVE
        var endReason: ListeningEndReason? = null
        var durationMs: Long? = trustedDuration(initialState)
        var confirmedMs = 0L
        var lastConfirmedAt: ListeningTime? = null
        var lastCheckpointMonotonicMs = startedAt.monotonicMs
        var hasTrial = false
        private val segments = mutableListOf<ListeningSegmentSnapshot>()
        private val uncertainties = mutableListOf<ListeningUncertainInterval>()
        private val markers = mutableListOf<ListeningMarker>()
        private var openSegment: Int? = null

        fun bumpRevision() { revision = Math.incrementExact(revision) }
        fun closeSegment() { openSegment = null }

        fun takeDuration(state: ListeningPlaybackState) {
            if (durationMs == null) trustedDuration(state)?.let {
                durationMs = it
                bumpRevision()
            }
        }

        fun uncertain(start: Long, end: Long) {
            uncertainties += ListeningUncertainInterval(start, end)
            bumpRevision()
            closeSegment()
        }

        fun mark(marker: ListeningMarker) {
            markers += marker
            bumpRevision()
            closeSegment()
        }

        fun confirm(anchor: ListeningTime, dt: Long, before: ListeningPlaybackState, after: ListeningPlaybackState) {
            bumpRevision()
            val zone = resolveZone(anchor.zoneId)
            val finishEpoch = Math.addExact(anchor.epochMs, dt)
            var epoch = anchor.epochMs
            var elapsed = 0L
            while (epoch < finishEpoch) {
                val dateText: String
                val offset: Int
                val endEpoch: Long
                if (anchor.zoneId == cachedDayZoneKey && epoch in cachedDayStartEpoch until cachedDayEndEpoch) {
                    dateText = cachedDayDate
                    offset = cachedDayOffsetSeconds
                    endEpoch = minOf(finishEpoch, cachedDayEndEpoch)
                } else {
                    val instant = Instant.ofEpochMilli(epoch)
                    val local = instant.atZone(zone)
                    val date = local.toLocalDate()
                    val dayStart = date.atStartOfDay(zone).toInstant().toEpochMilli()
                    val midnight = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                    val transition = zone.rules.nextTransition(instant)?.instant?.toEpochMilli()
                    val boundaryEnd = minOf(midnight, transition ?: Long.MAX_VALUE)
                    val prevTransition = zone.rules.previousTransition(instant)?.instant?.toEpochMilli()
                    val boundaryStart = maxOf(dayStart, prevTransition ?: Long.MIN_VALUE)
                    dateText = date.toString()
                    offset = local.offset.totalSeconds
                    cachedDayZoneKey = anchor.zoneId
                    cachedDayStartEpoch = boundaryStart
                    cachedDayEndEpoch = boundaryEnd
                    cachedDayDate = dateText
                    cachedDayOffsetSeconds = offset
                    endEpoch = minOf(finishEpoch, boundaryEnd)
                }
                check(endEpoch > epoch) { "A time-zone boundary did not advance" }
                val partMs = endEpoch - epoch
                val monoStart = Math.addExact(anchor.monotonicMs, elapsed)
                val monoEnd = Math.addExact(monoStart, partMs)
                val existingIndex = openSegment
                val existing = existingIndex?.let { segments[it] }
                val canExtend = existing != null && existing.date == dateText &&
                    existing.zoneId == anchor.zoneId && existing.offsetSeconds == offset &&
                    existing.isTrial == before.isTrial && existing.endedAtEpochMs == epoch &&
                    existing.endedAtMonotonicMs == monoStart
                val endPosition = if (endEpoch == finishEpoch) after.positionMs else null
                if (canExtend) {
                    segments[requireNotNull(existingIndex)] = requireNotNull(existing).copy(
                        revision = revision,
                        endedAtEpochMs = endEpoch,
                        endedAtMonotonicMs = monoEnd,
                        endPositionMs = endPosition,
                        listenedMs = Math.addExact(existing.listenedMs, partMs),
                    )
                } else {
                    segments += ListeningSegmentSnapshot(
                        ordinal = segments.size,
                        revision = revision,
                        date = dateText,
                        zoneId = anchor.zoneId,
                        offsetSeconds = offset,
                        startedAtEpochMs = epoch,
                        endedAtEpochMs = endEpoch,
                        startedAtMonotonicMs = monoStart,
                        endedAtMonotonicMs = monoEnd,
                        startPositionMs = if (elapsed == 0L) before.positionMs else null,
                        endPositionMs = endPosition,
                        listenedMs = partMs,
                        isTrial = before.isTrial,
                    )
                    openSegment = segments.lastIndex
                }
                if (endEpoch < finishEpoch) closeSegment()
                elapsed += partMs
                epoch = endEpoch
            }
            confirmedMs = Math.addExact(confirmedMs, dt)
            if (before.isTrial) hasTrial = true
            lastConfirmedAt = ListeningTime(Math.addExact(anchor.monotonicMs, dt), finishEpoch, anchor.zoneId)
        }

        fun effectiveThresholdMs(): Long =
            durationMs?.let { minOf(EFFECTIVE_THRESHOLD_MS, it / 2 + it % 2) } ?: EFFECTIVE_THRESHOLD_MS

        fun snapshot(): ListeningEventSnapshot {
            val threshold = effectiveThresholdMs()
            return ListeningEventSnapshot(
                eventId = id,
                processSessionId = processSessionId,
                context = context,
                listenRuleVersion = RULE_VERSION,
                revision = revision,
                startedAt = startedAt,
                lastConfirmedAt = lastConfirmedAt,
                endedAt = if (status == ListeningEventStatus.ENDED) lastConfirmedAt else null,
                status = status,
                endReason = endReason,
                durationForRuleMs = durationMs,
                thresholdMs = threshold,
                confirmedListenedMs = confirmedMs,
                firstActivityDate = segments.firstOrNull()?.date,
                isEffective = confirmedMs >= threshold,
                hasTrialPlayback = hasTrial,
                segments = immutable(segments),
                uncertainIntervals = immutable(uncertainties),
                markers = immutable(markers),
            )
        }
    }

    companion object {
        const val RULE_VERSION = 1
        const val MAX_CONFIRMED_GAP_MS = 10_000L
        const val CHECKPOINT_INTERVAL_MS = 30_000L
        const val WALL_CLOCK_TOLERANCE_MS = 2_000L
        const val EFFECTIVE_THRESHOLD_MS = 30_000L
        const val SHORT_LISTEN_THRESHOLD_MS = 45_000L
        private const val MAX_ACCEPTED_BOUNDARIES = 256

        private fun trustedDuration(state: ListeningPlaybackState): Long? =
            state.completeDurationMs?.takeIf { it > 0 }
                ?: state.mediaDurationMs?.takeIf { !state.isTrial && it > 0 }

        private fun distance(a: Long, b: Long): Long = try {
            if (a >= b) Math.subtractExact(a, b) else Math.subtractExact(b, a)
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }

        private fun <T> immutable(values: Collection<T>): List<T> =
            Collections.unmodifiableList(ArrayList(values))
    }
}
