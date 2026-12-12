package com.songguomusic.app.ui.screens.library

import com.songguomusic.app.data.local.MEDIA_STORE_ALBUM_ARTIST
import com.songguomusic.app.data.local.MEDIA_STORE_ARTIST_ID
import com.songguomusic.app.data.local.mediaStoreTag
import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song

internal data class LocalLibraryContent(
    val songs: List<Song>,
    val album: CatalogAlbum? = null,
    val artist: CatalogArtist? = null,
)

private val localAlbumKeyPrefix = "album:${MusicSource.LOCAL.name}:"
private val localArtistKeyPrefix = "artist:${MusicSource.LOCAL.name}:"

internal fun isLocalAlbumKey(key: String?) = key?.startsWith(localAlbumKeyPrefix) == true

private fun List<Song>.localTracks(): Sequence<Song> =
    asSequence().filter(Song::isLocal).distinctBy(Song::id)

private fun Song.albumArtistTag(): String? = platformData[MEDIA_STORE_ALBUM_ARTIST].mediaStoreTag()

private fun Song.localAlbumId(): String {
    if (albumId > 0) return albumId.toString()
    val name = album.mediaStoreTag().orEmpty().lowercase()
    val credit = (albumArtistTag() ?: artist.mediaStoreTag()).orEmpty().lowercase()
    // 标题长度标定两个标签的分界，名称里的冒号也可以原样保留。
    return "tag:${name.length}:$name:$credit"
}

private const val gap = """[\s\p{Zs}]"""
private const val nonGap = """[^\s\p{Zs}]"""
private const val han = """\p{sc=Han}"""
private const val fieldDelimiter = """[\u0000\u001e\u001f]+|\\{2,}"""
private val artistFieldBreak = Regex(fieldDelimiter)
private const val featureMarker = """(?:featuring|feat|ft)(?:\.$gap*(?=$nonGap)|$gap+(?=[^\s\p{Zs}/／&＆+＋×;；、，]))"""
private val bracketedFeature = Regex("""[(（]$gap*$featureMarker([^()（）]+)[)）]""", RegexOption.IGNORE_CASE)
private val artistValueBreak = Regex(
    """$fieldDelimiter|[\r\n;；、，]+|(?<![\p{sc=Latin}\p{N}])$featureMarker""", RegexOption.IGNORE_CASE,
)
private const val connector = """[/／&＆+＋,]"""
private val artistCreditBreak = Regex(
    """(?<=$nonGap)(?:$gap+[/／]$gap*|[/／]$gap+|$gap+[xX]$gap+|$gap*×$gap*)(?=$nonGap)""" +
        """|(?<=$han)$gap*$connector$gap*(?=$nonGap)|(?<=$nonGap)$gap*$connector$gap*(?=$han)""" +
        """|(?<=$han)[xX](?=$han)|/{2,}""",
)
private val spacedArtistJoin = Regex("""(?<=$nonGap)(?:$gap+[&＆+＋]$gap*|[&＆+＋]$gap+)(?=$nonGap)""")
private val ambiguousArtistConnector = Regex("""[/／&＆+＋,‐‑–—-]""")

private fun explicitArtistValues(tag: String): List<String> {
    if (!artistFieldBreak.containsMatchIn(tag)) return emptyList()
    return tag.split(artistFieldBreak).mapNotNull { it.mediaStoreTag() }.takeIf { it.size > 1 }.orEmpty()
}

// 分隔符也可能是团名的一部分。只有整条署名能唯一拆成多个已知名字时才拆分。
private fun splitKnownArtists(name: String, knownNames: Set<String>): List<String> {
    val cuts = ambiguousArtistConnector.findAll(name).map { it.range.first }.toList()
    if (cuts.isEmpty()) return listOf(name)
    val boundaries = listOf(-1) + cuts + name.length
    val last = boundaries.lastIndex
    fun label(start: Int, end: Int) = name.substring(boundaries[start] + 1, boundaries[end]).trim()

    // 从右到左记录每段后缀的拆法。跳过整条名字本身，第二种拆法出现后就足以判定歧义。
    val ways = IntArray(boundaries.size)
    val next = IntArray(boundaries.size)
    ways[last] = 1
    for (start in last - 1 downTo 0) {
        for (end in start + 1..last) {
            if (ways[end] == 0 || start == 0 && end == last) continue
            if (label(start, end).lowercase() !in knownNames) continue
            next[start] = end
            ways[start] += ways[end]
            if (ways[start] > 1) break
        }
    }
    if (ways[0] != 1) return listOf(name)
    return buildList {
        var start = 0
        while (start < last) {
            val end = next[start]
            add(label(start, end))
            start = end
        }
    }
}

private data class LocalArtistTag(val names: List<String>, val joint: Boolean)

private class LocalArtistTags(fullTags: Set<String>) {
    private val explicitValues = fullTags.flatMapTo(mutableSetOf(), ::explicitArtistValues)
    private val knownNames = if (explicitValues.isEmpty()) fullTags else fullTags + explicitValues
    private val maxExplicitJoins = explicitValues.maxOfOrNull { spacedArtistJoin.findAll(it).count() } ?: 0
    private val parsed = mutableMapOf<String, LocalArtistTag>()

    fun credits(raw: String): LocalArtistTag = parsed.getOrPut(raw) {
        val expanded = bracketedFeature.replace(raw) { ";${it.groupValues[1]};" }
        val parts = expanded.split(artistValueBreak).flatMap { it.trim().split(artistCreditBreak) }
            .map(String::trim).filter(String::isNotEmpty).flatMap(::splitArtistJoins)
        // 先判断是否联合署名，再清理占位符和重复项，避免把联合 ARTIST_ID 交给剩下的一个人。
        val names = parts.mapNotNull { it.mediaStoreTag() }.distinctBy { it.lowercase() }.ifEmpty { listOf("") }
        LocalArtistTag(names, joint = parts.size > 1)
    }

    // 多值标签给出的完整名字优先。例如同一名字可以出现在另一首曲目的“乐队 & 客座”中。
    private fun splitArtistJoins(name: String): List<String> {
        if (name.lowercase() in explicitValues) return listOf(name)
        val joins = spacedArtistJoin.findAll(name).map { it.range }.toMutableList()
        if (joins.isEmpty()) return splitKnownArtists(name, knownNames)
        joins.add(name.length..name.length)
        return buildList {
            var start = 0
            var next = 0
            while (next < joins.size) {
                val limit = minOf(joins.lastIndex, next + maxExplicitJoins)
                val end = (limit downTo next + 1).firstOrNull {
                    name.substring(start, joins[it].first).lowercase() in explicitValues
                } ?: next
                val part = name.substring(start, joins[end].first)
                if (part.lowercase() in explicitValues) add(part) else addAll(splitKnownArtists(part, knownNames))
                start = joins[end].last + 1
                next = end + 1
            }
        }
    }
}

private data class LocalArtistMember(val song: Song, val name: String, val joint: Boolean, val soloId: String?) {
    val tag = name.lowercase()
}

private fun localArtistGroups(songs: List<Song>): Map<String, List<LocalArtistMember>> {
    val tracks = songs.localTracks().toList()
    val tags = LocalArtistTags(tracks.mapNotNullTo(mutableSetOf()) { it.artist.mediaStoreTag()?.lowercase() })
    val soloIds = mutableMapOf<String, MutableSet<String>>()
    val members = tracks.flatMap { song ->
        val credit = tags.credits(song.artist)
        val soloId = if (credit.joint) null else song.platformData[MEDIA_STORE_ARTIST_ID]
            ?.toLongOrNull()?.takeIf { it > 0 }?.toString()
        credit.names.map { name ->
            val member = LocalArtistMember(song, name, credit.joint, soloId)
            if (soloId != null && name.isNotEmpty()) soloIds.getOrPut(member.tag) { mutableSetOf() }.add(soloId)
            member
        }
    }
    return members.groupBy { member ->
        val id = if (member.joint) soloIds[member.tag]?.singleOrNull() else member.soloId
        id ?: "tag:${member.tag}"
    }
}

private fun List<LocalArtistMember>.memberTracks(): List<Song> =
    asSequence().map(LocalArtistMember::song).distinctBy(Song::id).toList()

private fun List<Song>.albumArtworkUrl(): String? = asSequence()
    .map(Song::albumId)
    .filter { it > 0 }
    .minOrNull()
    ?.let { "${Song.ARTWORK_URI_BASE}/$it" }

private fun localAlbum(id: String, tracks: List<Song>): CatalogAlbum {
    val members = tracks.asSequence()
    return CatalogAlbum(
        source = MusicSource.LOCAL,
        id = id,
        name = members.mapNotNull { it.album.mediaStoreTag() }.minOrNull() ?: Song.UNKNOWN_ALBUM,
        artistName = members.mapNotNull(Song::albumArtistTag).minOrNull()
            ?: members.mapNotNull { it.artist.mediaStoreTag() }.minOrNull() ?: Song.UNKNOWN_ARTIST,
        artworkUrl = tracks.albumArtworkUrl(),
        songCount = tracks.size,
    )
}

private fun localArtist(id: String, members: List<LocalArtistMember>, tracks: List<Song>) = CatalogArtist(
    source = MusicSource.LOCAL,
    id = id,
    name = members.asSequence().filter { it.name.isNotEmpty() }
        .minWithOrNull(compareBy(LocalArtistMember::joint, LocalArtistMember::name))?.name ?: Song.UNKNOWN_ARTIST,
    artworkUrl = tracks.albumArtworkUrl(),
    songCount = tracks.size,
    albumCount = tracks.mapTo(mutableSetOf(), Song::localAlbumId).size,
)

internal fun localCatalogAlbums(songs: List<Song>): List<CatalogAlbum> =
    songs.localTracks().groupBy(Song::localAlbumId).map { (id, tracks) -> localAlbum(id, tracks) }
        .sortedWith(compareBy({ it.name.lowercase() }, { it.artistName.lowercase() }, CatalogAlbum::id))

internal fun localCatalogArtists(songs: List<Song>): List<CatalogArtist> =
    localArtistGroups(songs).map { (id, members) -> localArtist(id, members, members.memberTracks()) }
        .sortedWith(compareBy({ it.name.lowercase() }, CatalogArtist::id))

internal fun localCatalogAlbumSongs(songs: List<Song>, albumId: String): List<Song> =
    songs.localTracks().filter { it.localAlbumId() == albumId }
        .sortedWith(compareBy(Song::track, Song::title, Song::id)).toList()

private fun localArtistContent(songs: List<Song>, id: String): LocalLibraryContent {
    val members = localArtistGroups(songs)[id] ?: return LocalLibraryContent(emptyList())
    val tracks = members.memberTracks().sortedWith(compareBy(Song::title, Song::id))
    return LocalLibraryContent(tracks, artist = localArtist(id, members, tracks))
}

internal fun localCatalogArtistSongs(songs: List<Song>, artistId: String): List<Song> =
    localArtistContent(songs, artistId).songs

/** Read the same catalog identity that the source row supplied, preserving the whole opaque ID. */
internal fun localLibraryContent(songs: List<Song>, catalogKey: String?): LocalLibraryContent = when {
    catalogKey == null -> LocalLibraryContent(songs.localTracks().toList())
    isLocalAlbumKey(catalogKey) -> {
        val id = catalogKey.removePrefix(localAlbumKeyPrefix)
        val tracks = localCatalogAlbumSongs(songs, id)
        LocalLibraryContent(tracks, album = tracks.takeIf { it.isNotEmpty() }?.let { localAlbum(id, it) })
    }
    catalogKey.startsWith(localArtistKeyPrefix) -> localArtistContent(songs, catalogKey.removePrefix(localArtistKeyPrefix))
    else -> LocalLibraryContent(emptyList())
}
