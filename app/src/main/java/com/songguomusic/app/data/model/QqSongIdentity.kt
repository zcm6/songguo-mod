package com.songguomusic.app.data.model

internal data class QqSongIdentifiers(val id: String?, val mid: String?) {
    fun matches(other: QqSongIdentifiers): Boolean {
        if (id != null && other.id != null && id != other.id) return false
        if (mid != null && other.mid != null && mid != other.mid) return false
        return (id != null && id == other.id) || (mid != null && mid == other.mid)
    }
}

/** A partial QQ identifier can inherit its other half only from an unambiguous observed pair. */
internal class QqSongAliases {
    private val midsById = mutableMapOf<String, String?>()
    private val idsByMid = mutableMapOf<String, String?>()

    fun observe(ids: QqSongIdentifiers) {
        if (ids.id == null || ids.mid == null) return
        midsById.record(ids.id, ids.mid)
        idsByMid.record(ids.mid, ids.id)
    }

    fun resolve(ids: QqSongIdentifiers): QqSongIdentifiers? = when {
        ids.id == null && ids.mid == null -> null
        ids.id == null && ids.mid in idsByMid -> idsByMid[ids.mid]?.let { ids.copy(id = it) }
        ids.mid == null && ids.id in midsById -> midsById[ids.id]?.let { ids.copy(mid = it) }
        else -> ids
    }

    private fun MutableMap<String, String?>.record(key: String, value: String) {
        if (key !in this) put(key, value) else if (get(key) != value) put(key, null)
    }
}

private val noQqSongIdentifiers = QqSongIdentifiers(null, null)
private val qqSongMidFields = setOf("songmid", "mid", "song_mid", "songMid")
private val qqSongFields = listOf("songid", "id", "song_id", "songId", "qqId") + qqSongMidFields

internal fun qqMusicMid(value: String?): String? = value?.trim()?.takeIf { mid ->
    mid.length in 1..64 && mid.all { it.code < 128 && it.isLetterOrDigit() } && mid.any(Char::isLetter)
}

private fun qqNumericSongId(value: String?): String? = value?.trim()?.takeIf { text ->
    text.isNotEmpty() && text.all { it in '0'..'9' }
}?.toLongOrNull()?.takeIf { it > 0 }?.toString()

/** QQ's old directory rows could put a numeric track ID in the song MID field. */
internal fun readQqSongIdentifiers(remoteId: String?, field: (String) -> String?): QqSongIdentifiers {
    var id = qqNumericSongId(remoteId)
    var mid = qqMusicMid(remoteId)
    for (key in qqSongFields) {
        val value = field(key) ?: continue
        val number = qqNumericSongId(value)
        if (number != null) {
            if (id != null && id != number) return noQqSongIdentifiers
            id = number
        } else if (key in qqSongMidFields) {
            val trackMid = qqMusicMid(value) ?: continue
            if (mid != null && mid != trackMid) return noQqSongIdentifiers
            mid = trackMid
        }
    }
    return QqSongIdentifiers(id, mid)
}

internal fun Song.qqSongIdentifiers(): QqSongIdentifiers =
    if (source == MusicSource.QQ) readQqSongIdentifiers(remoteId, platformData::get) else noQqSongIdentifiers

/** A visible QQ row must distinguish conflicting pairs even when their stored MID is the same. */
internal fun Song.platformRowKey(): String {
    if (source != MusicSource.QQ) return stableKey
    val (id, mid) = qqSongIdentifiers()
    return if (id != null || mid != null) "QQ:${id.orEmpty()}:${mid.orEmpty()}" else stableKey
}

internal fun Song.matchesPlatformTrack(other: Song): Boolean = when {
    source != other.source -> false
    source == MusicSource.QQ -> qqSongIdentifiers().matches(other.qqSongIdentifiers())
    else -> stableKey == other.stableKey
}

/** Keep the stored key readable even when a legacy row has no usable remote identity. */
internal fun Song.platformIdentityKeys(): Set<String> {
    if (source != MusicSource.QQ) return setOf(stableKey)
    val identifiers = qqSongIdentifiers()
    return buildSet {
        add(stableKey)
        identifiers.id?.let { add("QQ:$it") }
        identifiers.mid?.let { add("QQ:$it") }
    }
}
