package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.remote.BODIAN_PUBLIC_PLAYLIST_KEY
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.QISHUI_DIRECTORY_GENERATION
import com.songguomusic.app.data.remote.QISHUI_DIRECTORY_OWNER
import com.songguomusic.app.data.remote.isBodianPublicPlaylistId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Public catalog entries use the platform's published playlist ID, independent of the user's library. */
class PublicPlaylistCatalog @Inject constructor(
    private val qq: QqCatalogProvider,
    private val qishui: QishuiPublicPlaylists,
    private val bodian: BodianCatalogProvider,
) {
    suspend fun search(source: MusicSource, query: String, offset: Int, limit: Int): CatalogPage<PlatformPlaylist> =
        withContext(Dispatchers.IO) {
            val text = query.trim()
            if (text.isEmpty()) return@withContext CatalogPage(emptyList(), total = 0)
            val start = offset.coerceAtLeast(0)
            val size = limit.coerceIn(1, 50)
            val page = when (source) {
                MusicSource.QQ -> qq.searchPlaylists(text, start, size)
                MusicSource.QISHUI -> qishui.search(text, start, size)
                MusicSource.BODIAN -> bodian.searchPlaylists(text, start, size)
                else -> throw CatalogLoadException("该音源暂不支持公开歌单搜索")
            }
            if (page.items.any { it.source != source || !it.isPublicPlaylistResult() } ||
                page.nextOffset?.let { it <= start } == true) {
                throw CatalogLoadException("平台返回的歌单资料不完整，请重试")
            }
            page.copy(items = page.items.distinctBy { it.id }.map { it.copy(owned = false, writable = false, favorite = false) })
        }

    suspend fun detail(source: MusicSource, id: String): Pair<PlatformPlaylist, List<Song>> = withContext(Dispatchers.IO) {
        if (!publicPlaylistIdAllowed(source, id)) throw CatalogLoadException("缺少有效的公开歌单编号")
        val (playlist, songs) = when (source) {
            MusicSource.QQ -> qq.publicPlaylist(id)
            MusicSource.QISHUI -> qishui.detail(id)
            MusicSource.BODIAN -> bodian.publicPlaylist(id)
            else -> throw CatalogLoadException("该音源暂不支持公开歌单详情")
        }
        if (playlist.source != source || playlist.id != id || !playlist.isPublicPlaylistResult() || songs.any { it.source != source }) {
            throw CatalogLoadException("平台返回的内容与所选歌单不符，请刷新重试")
        }
        playlist.copy(owned = false, writable = false, favorite = false) to songs
    }
}

internal fun publicPlaylistIdAllowed(source: MusicSource, id: String): Boolean = when (source) {
    MusicSource.QQ -> qqPublicPlaylistId(id) != null
    MusicSource.QISHUI -> isQishuiPublicPlaylistId(id)
    MusicSource.BODIAN -> isBodianPublicPlaylistId(id)
    else -> false
}

internal fun PlatformPlaylist.isPublicPlaylistResult(): Boolean = name.isNotBlank() && publicPlaylistIdAllowed(source, id) && when (source) {
    MusicSource.QQ -> "qq_owner" !in platformData
    MusicSource.QISHUI -> platformData[QISHUI_PUBLIC_PLAYLIST] == "true" &&
        QISHUI_DIRECTORY_OWNER !in platformData && QISHUI_DIRECTORY_GENERATION !in platformData &&
        !owned && !writable && !favorite && qishuiTracks == null
    MusicSource.BODIAN -> platformData[BODIAN_PUBLIC_PLAYLIST_KEY] == "true" && !owned && !writable && !favorite
    else -> false
}
