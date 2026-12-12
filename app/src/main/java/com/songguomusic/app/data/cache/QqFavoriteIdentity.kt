package com.songguomusic.app.data.cache

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.QqSongIdentifiers
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.qqMusicMid
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.data.model.readQqSongIdentifiers
import java.lang.ref.WeakReference

private const val QQ_PREFIX = "QQ:"
internal const val UNKNOWN_QQ_FAVORITE = QQ_PREFIX
private val missing = QqSongIdentifiers(null, null)

/** Single identifiers retain the v1 spelling. A pair keeps both constraints on the same record. */
internal fun Song.favoriteIdentityKey(): String =
    if (source == MusicSource.QQ) qqSongIdentifiers().favoriteKey() else stableKey

private fun QqSongIdentifiers.favoriteKey(): String = when {
    id != null && mid != null -> "$QQ_PREFIX$id|$mid"
    else -> QQ_PREFIX + (id ?: mid).orEmpty()
}

private fun String.qqFavoriteIds(): QqSongIdentifiers? {
    if (!startsWith(QQ_PREFIX)) return null
    val body = substring(QQ_PREFIX.length)
    val separator = body.indexOf('|')
    if (separator < 0) return readQqSongIdentifiers(body) { null }
    val id = readQqSongIdentifiers(body.substring(0, separator)) { null }.id ?: return missing
    val mid = qqMusicMid(body.substring(separator + 1)) ?: return missing
    return QqSongIdentifiers(id, mid)
}

/** Only an observed pair can connect a number-only row to a MID-only row. */
internal class FavoriteIdentityBridges {
    private val midById = HashMap<String, String>()
    private val idByMid = HashMap<String, String>()

    fun observe(key: String) {
        if (!key.startsWith(QQ_PREFIX) || '|' !in key) return
        val ids = key.qqFavoriteIds() ?: return
        val id = ids.id ?: return
        val mid = ids.mid ?: return
        // An empty counter-identifier records more than one candidate for this alias.
        midById.merge(id, mid) { first, next -> if (first == next) first else "" }
        idByMid.merge(mid, id) { first, next -> if (first == next) first else "" }
    }

    fun resolve(ids: QqSongIdentifiers): QqSongIdentifiers = when {
        ids.id != null && ids.mid == null -> midById[ids.id]?.takeIf(String::isNotEmpty)
            ?.let { QqSongIdentifiers(ids.id, it) } ?: ids
        ids.mid != null && ids.id == null -> idByMid[ids.mid]?.takeIf(String::isNotEmpty)
            ?.let { QqSongIdentifiers(it, ids.mid) } ?: ids
        else -> ids
    }

    fun key(key: String): String = key.qqFavoriteIds()?.let { resolve(it).favoriteKey() } ?: key

    fun hasNumber(id: String) = id in midById
    fun hasMid(mid: String) = mid in idByMid
}

internal fun favoriteKeysMatch(left: String, right: String): Boolean {
    val ids = left.qqFavoriteIds() ?: return left == right
    return right.qqFavoriteIds()?.let(ids::matches) == true
}

/** Direct record comparisons for writes and read protection, including ambiguous short records. */
internal class FavoriteKeyMembership(private val keys: Set<String>) {
    private val numbers = HashSet<String>()
    private val mids = HashSet<String>()

    init {
        for (key in keys) {
            val ids = key.qqFavoriteIds() ?: continue
            ids.id?.let(numbers::add)
            ids.mid?.let(mids::add)
        }
    }

    fun matches(key: String): Boolean {
        if (keys.isEmpty()) return false
        if (key in keys) return true
        val (id, mid) = key.qqFavoriteIds() ?: return false
        return when {
            id != null && mid != null -> "$QQ_PREFIX$id" in keys || "$QQ_PREFIX$mid" in keys
            id != null -> id in numbers
            mid != null -> mid in mids
            else -> false
        }
    }
}

/** A pair conflicts with another pair if either comparable field differs. Short queries use
 * the corresponding index. Counts of unpaired positive rows determine whether absence is knowable. */
internal class QqFavoriteFacts(private val bridges: FavoriteIdentityBridges) {
    private val exact = HashMap<QqSongIdentifiers, Int>()
    private val byNumber = HashMap<String, Int>()
    private val byMid = HashMap<String, Int>()
    private var likedNumberOnly = false
    private var likedMidOnly = false
    private var likedWithoutIdentity = false

    fun add(key: String, liked: Boolean) {
        val ids = key.qqFavoriteIds()?.let(bridges::resolve) ?: return
        if (ids == missing) {
            if (liked) likedWithoutIdentity = true
            return
        }
        val flag = if (liked) LIKED else UNLIKED
        exact[ids] = exact.getOrDefault(ids, 0) or flag
        ids.id?.let { byNumber[it] = byNumber.getOrDefault(it, 0) or flag }
        ids.mid?.let { byMid[it] = byMid.getOrDefault(it, 0) or flag }
        if (liked && ids.mid == null) likedNumberOnly = true
        if (liked && ids.id == null) likedMidOnly = true
    }

    fun lookup(key: String, complete: Boolean): Boolean? = key.qqFavoriteIds()?.let { lookup(it, complete) }

    fun lookup(ids: QqSongIdentifiers, complete: Boolean): Boolean? {
        val (id, mid) = ids
        if (id == null && mid == null) return null
        val flags = when {
            id == null -> byMid[mid] ?: 0
            mid == null -> byNumber[id] ?: 0
            else -> {
                // A known pair also constrains queries using the same number with a different MID.
                var found = exact[ids] ?: 0
                if (!bridges.hasNumber(id)) found = found or (exact[QqSongIdentifiers(id, null)] ?: 0)
                if (!bridges.hasMid(mid)) found = found or (exact[QqSongIdentifiers(null, mid)] ?: 0)
                found
            }
        }
        return when (flags) {
            LIKED -> true
            UNLIKED -> false
            0 -> if (!complete || likedWithoutIdentity || (id == null && likedNumberOnly) ||
                (mid == null && likedMidOnly)) null else false
            else -> null // Conflicting records cannot establish a single membership value.
        }
    }

    /** Rare contradictory records need the negative constraint in the UI's positive projection. */
    fun canContradictLike(key: String): Boolean {
        val ids = key.qqFavoriteIds()?.let(bridges::resolve) ?: return false
        if (ids == missing) return false
        return (ids.id?.let { byNumber[it] } ?: 0) and LIKED != 0 ||
            (ids.mid?.let { byMid[it] } ?: 0) and LIKED != 0 ||
            (ids.id == null && likedNumberOnly) || (ids.mid == null && likedMidOnly)
    }

    private companion object {
        const val LIKED = 1
        const val UNLIKED = 2
    }
}

internal fun FavoriteSnapshot.publishedLikedKeys(): Set<String> = buildSet {
    for ((key, liked) in known) {
        if (!key.startsWith(QQ_PREFIX)) {
            if (liked) add(key)
            continue
        }
        val normalized = qqBridges.key(key)
        if (normalized == UNKNOWN_QQ_FAVORITE) continue
        if (liked) add(normalized)
        else if (qqFacts.canContradictLike(normalized)) add(negativeConstraint(normalized))
    }
}

// These constraints only occur when an under-specified query could match opposite confirmed states.
// They never enter persisted snapshots and cannot be mistaken for a QQ track identifier.
private const val NEGATIVE_PREFIX = "QQ:!"
private fun negativeConstraint(key: String) = NEGATIVE_PREFIX + key.removePrefix(QQ_PREFIX)
private fun projectedKey(key: String) = if (key.startsWith(NEGATIVE_PREFIX))
    QQ_PREFIX + key.removePrefix(NEGATIVE_PREFIX) else key

private class PublishedQqFavorites(keys: Set<String>) {
    val source = WeakReference(keys)
    private val bridges = FavoriteIdentityBridges().apply { keys.forEach { observe(projectedKey(it)) } }
    val facts = QqFavoriteFacts(bridges).apply {
        keys.forEach { add(projectedKey(it), !it.startsWith(NEGATIVE_PREFIX)) }
    }
}

// The repository publishes immutable Set snapshots and merges other providers into the same set.
// The visible queue and catalog rows share the index for that exact publication.
@Volatile private var publishedQqFavorites: PublishedQqFavorites? = null

internal fun hasQqFavoriteIdentity(liked: Set<String>, song: Song): Boolean {
    if (song.source != MusicSource.QQ || liked.isEmpty()) return false
    val ids = song.qqSongIdentifiers()
    if (ids == missing) return false
    val index = publishedQqFavorites?.takeIf { it.source.get() === liked }
        ?: PublishedQqFavorites(liked).also { publishedQqFavorites = it }
    return index.facts.lookup(ids, complete = false) == true
}
