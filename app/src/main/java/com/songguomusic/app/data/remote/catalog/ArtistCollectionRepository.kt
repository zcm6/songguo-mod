package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogArtist
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.supportsArtistCatalog
import com.songguomusic.app.data.remote.NeteaseAccountRepository
import com.songguomusic.app.data.remote.PlatformAccountRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Real platform artist follow/collection state across all built-in online sources. */
@Singleton
class ArtistCollectionRepository @Inject constructor(
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
) {
    private val changed = MutableStateFlow(0L)
    val revision: StateFlow<Long> = changed.asStateFlow()
    private val writes = Mutex()
    private val uncertain = mutableSetOf<String>()

    fun owner(source: MusicSource): Flow<String?> = when (source) {
        MusicSource.NETEASE -> netease.session.map { it?.profile?.userId?.toString() }
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platforms.session(source).map {
            it?.takeIf { session -> session.loggedIn }?.userId?.takeIf(String::isNotBlank)
        }
        else -> flowOf(null)
    }.distinctUntilChanged()

    /** A failed, truncated, malformed or non-advancing read never means "not collected". */
    suspend fun isCollected(artist: CatalogArtist, expectedOwner: String): Boolean =
        withTimeoutOrNull(45_000L) {
            writes.withLock { readUnlocked(artist, expectedOwner) }
        } ?: throw CatalogLoadException("读取平台歌手关注状态超时，请重新读取；不会按未关注处理")

    private suspend fun readUnlocked(artist: CatalogArtist, expectedOwner: String): Boolean {
        requireReference(artist, expectedOwner)
        val key = artistKey(artist, expectedOwner)
        try {
            requireOwner(artist.source, expectedOwner)
            if (artist.source != MusicSource.NETEASE) {
                platforms.isArtistCollectedDirectly(artist, expectedOwner)?.let { direct ->
                    requireOwner(artist.source, expectedOwner)
                    synchronized(uncertain) { uncertain.remove(key) }
                    return direct
                }
            }
            var offset = 0
            val seen = mutableSetOf<Int>()
            while (true) {
                check(offset < 20_000 && seen.add(offset)) { "歌手目录较大或分页异常，暂时无法确认关注状态" }
                requireOwner(artist.source, expectedOwner)
                val page = if (artist.source == MusicSource.NETEASE) {
                    netease.loadCollectionPage(artists = true, offset = offset, expectedOwner = expectedOwner)
                } else {
                    platforms.loadCollectionPage(artist.source, artists = true, offset = offset, expectedOwner = expectedOwner)
                }
                requireOwner(artist.source, expectedOwner)
                check(page.artists.all { it.source == artist.source && it.isValidCatalogReference() }) {
                    "平台返回的歌手目录身份不完整"
                }
                if (page.artists.any { it.id == artist.id }) {
                    synchronized(uncertain) { uncertain.remove(key) }
                    return true
                }
                val next = page.nextOffset
                if (next == null) {
                    synchronized(uncertain) { uncertain.remove(key) }
                    return false
                }
                check(next > offset) { "歌手目录分页未前进，暂时无法确认关注状态" }
                offset = next
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw CatalogLoadException("未能确认平台歌手关注状态，请重新读取；不会按未关注处理")
        }
    }

    /** Only explicit desired state; unknown outcomes require a later explicit read, never a replay. */
    suspend fun setCollected(artist: CatalogArtist, desired: Boolean, expectedOwner: String) {
        val completed = withTimeoutOrNull<Unit>(90_000L) {
            writes.withLock {
                val key = artistKey(artist, expectedOwner)
                try {
                    requireReference(artist, expectedOwner)
                    requireOwner(artist.source, expectedOwner)
                    check(synchronized(uncertain) { key !in uncertain }) {
                        "上次结果未确认，请先重新读取关注状态"
                    }
                    if (readUnlocked(artist, expectedOwner) == desired) {
                        synchronized(uncertain) { uncertain.remove(key) }
                        return@withLock
                    }
                    requireOwner(artist.source, expectedOwner)
                    when (artist.source) {
                        MusicSource.NETEASE -> {
                            val id = artist.id.toLongOrNull()?.takeIf { it > 0L } ?: error("网易云歌手标识无效")
                            netease.setArtistCollected(id, desired, expectedOwner)
                        }
                        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> {
                            platforms.setArtistCollected(artist, desired, expectedOwner)
                        }
                        else -> error("该音源暂不支持关注歌手")
                    }
                    requireOwner(artist.source, expectedOwner)
                    synchronized(uncertain) { uncertain.remove(key) }
                } catch (cancelled: CancellationException) {
                    synchronized(uncertain) { uncertain.add(key) }
                    throw cancelled
                } catch (_: Exception) {
                    synchronized(uncertain) { uncertain.add(key) }
                    throw CatalogLoadException("平台未明确确认歌手关注结果，请先重新读取状态后再操作")
                } finally {
                    changed.update { if (it == Long.MAX_VALUE) 0L else it + 1L }
                }
            }
        }
        if (completed == null) throw CatalogLoadException("平台歌手关注操作超时，结果未确认，请先重新读取状态")
    }

    private suspend fun requireOwner(source: MusicSource, expected: String) {
        check(expected.isNotBlank() && owner(source).first() == expected) { "音乐账号已变化，请重新读取" }
    }

    private fun requireReference(artist: CatalogArtist, expected: String) {
        check(artist.source.supportsArtistCatalog && artist.isValidCatalogReference() && expected.isNotBlank()) {
            "缺少真实平台歌手或账号标识"
        }
    }

    private fun artistKey(artist: CatalogArtist, owner: String): String =
        "${artist.source.name}:$owner:${artist.id}"
}
