package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogAlbum
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.supportsAlbumCatalog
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

/** Real platform album collections, separate from song likes and local visit history. */
@Singleton
class AlbumCollectionRepository @Inject constructor(
    private val netease: NeteaseAccountRepository,
    private val platforms: PlatformAccountRepository,
    private val catalog: MusicCatalogRepository,
) {
    private val changed = MutableStateFlow(0L)
    val revision: StateFlow<Long> = changed.asStateFlow()
    private val writes = Mutex()
    private val uncertain = mutableSetOf<String>()
    private val uncertainGroups = mutableMapOf<String, Set<String>>()

    fun owner(source: MusicSource): Flow<String?> = when (source) {
        MusicSource.NETEASE -> netease.session.map { it?.profile?.userId?.toString() }
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platforms.session(source).map {
            it?.takeIf { session -> session.loggedIn }?.userId?.takeIf(String::isNotBlank)
        }
        else -> flowOf(null)
    }.distinctUntilChanged()

    /** A failed, truncated, malformed or non-advancing read never means "not collected". */
    suspend fun isCollected(album: CatalogAlbum, expectedOwner: String): Boolean =
        withTimeoutOrNull(45_000L) {
            writes.withLock { readUnlocked(album, expectedOwner) }
        } ?: throw CatalogLoadException("读取平台专辑收藏状态超时，请重新读取；不会按未收藏处理")

    private suspend fun readUnlocked(album: CatalogAlbum, expectedOwner: String): Boolean {
        requireReference(album, expectedOwner)
        try {
            requireOwner(album.source, expectedOwner)
            val target = canonical(album, numericRequired = false)
            requireOwner(target.source, expectedOwner)
            if (target.source != MusicSource.NETEASE) {
                platforms.isAlbumCollectedDirectly(target, expectedOwner)?.let { direct ->
                    requireOwner(target.source, expectedOwner)
                    clearUnknown(album, target, expectedOwner)
                    return direct
                }
            }
            var offset = 0
            val seen = mutableSetOf<Int>()
            while (true) {
                check(offset < 20_000 && seen.add(offset)) { "专辑目录较大或分页异常，暂时无法确认收藏状态" }
                requireOwner(target.source, expectedOwner)
                val page = if (target.source == MusicSource.NETEASE) {
                    netease.loadCollectionPage(artists = false, offset = offset, expectedOwner = expectedOwner)
                } else {
                    platforms.loadCollectionPage(target.source, artists = false, offset = offset, expectedOwner = expectedOwner)
                }
                requireOwner(target.source, expectedOwner)
                check(page.albums.all { it.source == target.source && it.isValidCatalogReference() }) {
                    "平台返回的专辑目录身份不完整"
                }
                if (page.albums.any { it.id == target.id }) {
                    clearUnknown(album, target, expectedOwner)
                    return true
                }
                val next = page.nextOffset
                if (next == null) {
                    clearUnknown(album, target, expectedOwner)
                    return false
                }
                check(next > offset) { "专辑目录分页未前进，暂时无法确认收藏状态" }
                offset = next
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw CatalogLoadException("未能确认平台专辑收藏状态，请重新读取；不会按未收藏处理")
        }
    }

    /** Only explicit desired state; unknown outcomes require a later explicit read, never a replay. */
    suspend fun setCollected(album: CatalogAlbum, desired: Boolean, expectedOwner: String) {
        val completed = withTimeoutOrNull<Unit>(90_000L) {
            writes.withLock {
                var keys = aliases(album, expectedOwner)
                try {
                    requireReference(album, expectedOwner)
                    requireOwner(album.source, expectedOwner)
                    check(synchronized(uncertain) { keys.none(uncertain::contains) }) {
                        "上次结果未确认，请先重新读取收藏状态"
                    }
                    val target = canonical(album, numericRequired = true)
                    keys = keys + aliases(target, expectedOwner)
                    check(synchronized(uncertain) { keys.none(uncertain::contains) }) {
                        "上次结果未确认，请先重新读取收藏状态"
                    }
                    requireOwner(target.source, expectedOwner)
                    // Another Album VM may already have applied this desired state while
                    // this caller waited. A fresh authoritative read makes that a no-op.
                    if (readUnlocked(target, expectedOwner) == desired) {
                        clearUnknownKeys(keys)
                        return@withLock
                    }
                    requireOwner(target.source, expectedOwner)
                    when (target.source) {
                        MusicSource.NETEASE -> netease.setAlbumCollected(target.id.toLong(), desired, expectedOwner)
                        MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> platforms.setAlbumCollected(target, desired, expectedOwner)
                        else -> error("该音源暂不支持专辑收藏")
                    }
                    requireOwner(target.source, expectedOwner)
                    clearUnknownKeys(keys)
                } catch (cancelled: CancellationException) {
                    markUnknown(keys)
                    throw cancelled
                } catch (_: Exception) {
                    markUnknown(keys)
                    throw CatalogLoadException("平台未明确确认专辑收藏结果，请先重新读取状态后再操作")
                } finally {
                    // Includes cancellation/unknown results: cached Library rows cannot keep a
                    // previous read's 60-second eligibility after an attempted platform write.
                    changed.update { if (it == Long.MAX_VALUE) 0L else it + 1L }
                }
            }
        }
        if (completed == null) throw CatalogLoadException("平台专辑收藏操作超时，结果未确认，请先重新读取状态")
    }

    private suspend fun requireOwner(source: MusicSource, expected: String) {
        check(expected.isNotBlank() && owner(source).first() == expected) { "音乐账号已变化，请重新读取" }
    }

    private fun requireReference(album: CatalogAlbum, expected: String) {
        check(album.source.supportsAlbumCatalog && album.isValidCatalogReference() && expected.isNotBlank()) {
            "缺少真实平台专辑或账号标识"
        }
    }

    private suspend fun canonical(album: CatalogAlbum, numericRequired: Boolean): CatalogAlbum {
        if (album.source != MusicSource.QQ) return album
        val numeric = album.id.all(Char::isDigit)
        if (!numeric && (!numericRequired || (album.secondaryId?.toLongOrNull() ?: 0L) > 0L)) return album
        val value = catalog.getAlbum(album).album
        check(value.source == MusicSource.QQ && value.isValidCatalogReference() &&
            if (numeric) value.secondaryId?.toLongOrNull() == album.id.toLongOrNull() else value.id == album.id) {
            "QQ 音乐专辑身份未确认"
        }
        if (numericRequired) check((value.secondaryId?.toLongOrNull() ?: 0L) > 0L) { "QQ 专辑缺少真实数字标识" }
        return value
    }

    private fun aliases(album: CatalogAlbum, owner: String): Set<String> = buildSet {
        add("${album.source.name}:$owner:${album.id}")
        if (album.source == MusicSource.QQ) album.secondaryId?.toLongOrNull()?.takeIf { it > 0L }?.let {
            add("${album.source.name}:$owner:$it")
        }
    }

    private fun clearUnknown(original: CatalogAlbum, target: CatalogAlbum, owner: String) {
        clearUnknownKeys(aliases(original, owner) + aliases(target, owner))
    }

    private fun markUnknown(keys: Set<String>) = synchronized(uncertain) {
        val group = keys + keys.flatMap { uncertainGroups[it].orEmpty() }
        uncertain.addAll(group)
        group.forEach { uncertainGroups[it] = group }
    }

    /** A fresh MID read also retires a numeric alias learned by the failed write. */
    private fun clearUnknownKeys(keys: Set<String>) = synchronized(uncertain) {
        val group = keys + keys.flatMap { uncertainGroups[it].orEmpty() }
        uncertain.removeAll(group)
        group.forEach(uncertainGroups::remove)
    }
}
