package com.songguomusic.app.data.local

import com.songguomusic.app.data.model.Song

internal data class RestoredPlaybackQueue(val songs: List<Song>, val index: Int)

internal fun canResolveLocalSongIds(playlistKey: String?, embedded: List<Song> = emptyList()): Boolean =
    (playlistKey == null || playlistKey.startsWith("LOCAL:")) && embedded.all(Song::isLocal)

/** 仅 ID 的旧会话从原始曲库回查。前序文件失效、同曲重复都不会把进度移到另一项。 */
internal suspend fun resolveSavedPlaybackQueue(
    embedded: List<Song>, ids: List<Long>, index: Int, playlistKey: String?, loadLocalSongs: suspend () -> List<Song>,
): RestoredPlaybackQueue? {
    if (ids.isEmpty()) return embedded.takeIf { index in it.indices }?.let { RestoredPlaybackQueue(it, index) }
    if (index !in ids.indices) return null
    if (embedded.size == ids.size && embedded.indices.all { embedded[it].id == ids[it] }) {
        return RestoredPlaybackQueue(embedded, index)
    }
    if (!canResolveLocalSongIds(playlistKey, embedded)) return null
    val byId = loadLocalSongs().associateBy(Song::id)
    if (ids[index] !in byId) return null
    val songs = ArrayList<Song>(ids.size)
    var restoredIndex = 0
    ids.forEachIndexed { originalIndex, id ->
        val song = byId[id] ?: return@forEachIndexed
        if (originalIndex == index) restoredIndex = songs.size
        songs.add(song)
    }
    return RestoredPlaybackQueue(songs, restoredIndex)
}
