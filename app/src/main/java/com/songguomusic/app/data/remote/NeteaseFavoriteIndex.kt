package com.songguomusic.app.data.remote

import com.songguomusic.app.data.cache.ActiveReadRevisions
import com.songguomusic.app.data.cache.FavoriteSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Confirmed state and temporary optimistic changes have separate lifetimes. */
internal class NeteaseFavoriteIndex {
    data class Account(val userId: Long?, val generation: Long)
    data class Read(val account: Account, val lease: ActiveReadRevisions.Lease)
    data class Mutation(val account: Account, val songId: Long, val revision: Long, val liked: Boolean)

    private var account = Account(null, 0)
    private var restored = false
    private var revision = 0L
    private var complete = false
    private var updatedAtMs = 0L
    private val confirmed = mutableMapOf<Long, Boolean>()
    private val reads = ActiveReadRevisions<Long>()
    private val pending = mutableMapOf<Long, Mutation>()
    private val _likedIds = MutableStateFlow<Set<Long>>(emptySet())
    val likedIds = _likedIds.asStateFlow()
    private val _favoriteRevision = MutableStateFlow(0L)
    val favoriteRevision = _favoriteRevision.asStateFlow()

    @Synchronized
    fun selectAccount(userId: Long?): Account {
        if (account.userId != userId) {
            account = Account(userId, account.generation + 1)
            restored = false
            revision = 0L
            complete = false
            updatedAtMs = 0L
            confirmed.clear()
            reads.clear()
            pending.clear()
            publish()
        }
        return account
    }

    @Synchronized
    fun isCurrent(expected: Account): Boolean = account == expected

    @Synchronized
    fun needsRestore(expected: Account): Boolean = account == expected && !restored

    @Synchronized
    fun restore(expected: Account, snapshot: FavoriteSnapshot?) {
        if (account != expected || restored) return
        snapshot?.known?.forEach { (id, liked) ->
            id.toLongOrNull()?.let { confirmed[it] = liked }
        }
        complete = snapshot?.complete ?: false
        updatedAtMs = snapshot?.updatedAtMs ?: 0L
        restored = true
        publish()
    }

    @Synchronized
    fun lookup(songId: Long): Boolean? = pending[songId]?.liked
        ?: confirmed[songId] ?: if (complete) false else null

    @Synchronized
    fun confirmedLiked(songId: Long, expectedOwner: Long): Boolean? {
        if (account.userId != expectedOwner) return null
        return confirmed[songId] ?: false.takeIf { complete }
    }

    @Synchronized
    fun beginRead(expected: Account): Read? =
        expected.takeIf { it == account }?.let { Read(it, reads.begin(revision)) }

    @Synchronized
    fun endRead(read: Read) {
        reads.end(read.lease)
    }

    @get:Synchronized
    val readHistoryKeyCount: Int get() = reads.changedKeyCount

    /** A playlist is only positive evidence: missing/unplayable entries are not unlikes. */
    @Synchronized
    fun mergeKnownLikes(read: Read, songIds: Set<Long>, fromDisk: Boolean, nowMs: Long): Boolean {
        if (account != read.account || !reads.contains(read.lease)) return false
        var changed = false
        songIds.forEach { id ->
            val protected = reads.revisionAt(id) > read.lease.revision || id in pending
            val unknown = id !in confirmed && !complete
            if (!protected && (!fromDisk || unknown) && confirmed[id] != true) {
                confirmed[id] = true
                if (!fromDisk) reads.change(id, ++revision)
                changed = true
            }
        }
        if (changed) {
            if (!fromDisk) updatedAtMs = nowMs
            publish()
        }
        return changed
    }

    @Synchronized
    fun acceptRead(read: Read, songIds: Set<Long>, nowMs: Long): Boolean {
        if (account != read.account || !reads.contains(read.lease)) return false
        val incoming = songIds.associateWith { true }.toMutableMap()
        // A request started before a tap must never undo that tap, even after it succeeded.
        // Requests made during an in-flight tap also preserve its last confirmed value.
        val protectedIds = reads.keysChangedAfter(read.lease.revision) + pending.keys
        var fullyKnown = true
        protectedIds.forEach { id ->
            val previous = confirmed[id] ?: if (complete) false else null
            if (previous == null) {
                incoming.remove(id)
                // Preserving an unknown pending value must not turn it into implicit false
                // when this otherwise-complete response is persisted or later rolled back.
                fullyKnown = false
            } else incoming[id] = previous
        }
        confirmed.clear()
        confirmed.putAll(incoming)
        complete = fullyKnown
        updatedAtMs = nowMs
        publish()
        return true
    }

    @Synchronized
    fun beginMutation(expected: Account, songId: Long, liked: Boolean): Mutation? {
        if (account != expected) return null
        val mutation = Mutation(account, songId, ++revision, liked)
        reads.change(songId, revision)
        pending[songId] = mutation
        publish()
        return mutation
    }

    @Synchronized
    fun finishMutation(mutation: Mutation, success: Boolean, nowMs: Long): Boolean {
        if (account != mutation.account || pending[mutation.songId] != mutation) return false
        pending.remove(mutation.songId)
        reads.change(mutation.songId, ++revision)
        if (success) {
            confirmed[mutation.songId] = mutation.liked
            updatedAtMs = nowMs
        }
        // Failure removes only this temporary override, never another song's successful change.
        publish()
        return true
    }

    @Synchronized
    fun snapshot(expected: Account): FavoriteSnapshot? = if (account != expected) null else
        FavoriteSnapshot(confirmed.mapKeys { it.key.toString() }, complete, updatedAtMs)

    private fun publish() {
        val ids = confirmed.filterValues { it }.keys.toMutableSet()
        pending.values.forEach { if (it.liked) ids.add(it.songId) else ids.remove(it.songId) }
        _likedIds.value = ids
        _favoriteRevision.value += 1
    }
}
