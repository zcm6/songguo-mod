package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.*
import com.songguomusic.app.util.SuspendingLruCache
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** Catalog reads never resolve audio, change account state, or fall back to another source. */
@Singleton
class MusicCatalogRepository internal constructor(
    providers: List<CatalogProvider>,
    private val metadata: CatalogMetadataCache = CatalogMetadataCache(),
) {
    @Inject constructor(
        netease: NeteaseCatalogProvider,
        qq: QqCatalogProvider,
        kugou: KugouCatalogProvider,
        qishui: QishuiCatalogProvider,
        bodian: BodianCatalogProvider,
        diskCache: CatalogMetadataDiskCache,
    ) : this(listOf(netease, qq, kugou, qishui, bodian), diskCache.cache)

    private val providers = providers.associateBy(CatalogProvider::source)
    private val searches = SuspendingLruCache<String, CatalogPage<CatalogArtist>>(24, 180_000)
    private val albumSearches = SuspendingLruCache<String, CatalogPage<CatalogAlbum>>(24, 180_000)
    val metadataChanges = metadata.metadataChanges
    fun metadataRefreshState(key: CatalogMetadataChange) = metadata.refreshState(key)
    private val references = SuspendingLruCache<String, SongCatalogReferences>(100, 600_000)
    private val portraitRequests = Semaphore(4)

    private fun provider(source: MusicSource): CatalogProvider = providers[source]
        ?: throw CatalogLoadException("该音源暂不支持歌手和专辑页")

    suspend fun searchArtists(
        source: MusicSource, query: String, offset: Int = 0, limit: Int = 30, qishuiSearch: QishuiCatalogSearch? = null,
    ): CatalogPage<CatalogArtist> {
        val text = query.trim()
        if (text.isBlank()) return CatalogPage(emptyList())
        if (!source.supportsArtistSearch) throw CatalogLoadException("该音源暂不支持歌手搜索")
        val size = limit.coerceIn(1, 50)
        val start = offset.coerceAtLeast(0)
        suspend fun load() = catalogWork {
            val page = if (source == MusicSource.QISHUI && qishuiSearch != null) qishuiSearch.searchArtists(text, start, size)
                else provider(source).searchArtists(text, start, size)
            val artists = page.items.filter { it.source == source && it.isValidCatalogReference() }.distinctBy(CatalogArtist::stableKey)
            page.copy(items = if (source == MusicSource.QISHUI) artists else enrichArtistPortraits(artists)).forwardOnly(start)
        }
        // A cached offset alone cannot resume a Qishui search ID and its native cursor.
        return if (source == MusicSource.QISHUI) load() else checkNotNull(
            searches.getOrLoad("${source.name}:$text:$start:$size") { load() },
        )
    }

    suspend fun searchAlbums(
        source: MusicSource, query: String, offset: Int = 0, limit: Int = 30, qishuiSearch: QishuiCatalogSearch? = null,
    ): CatalogPage<CatalogAlbum> {
        if (!source.supportsAlbumSearch) throw CatalogLoadException("该音源暂不支持专辑搜索")
        val text = query.trim()
        if (text.isBlank()) return CatalogPage(emptyList(), total = 0)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 50)
        suspend fun load() = catalogWork {
            val page = if (source == MusicSource.QISHUI && qishuiSearch != null) qishuiSearch.searchAlbums(text, start, size)
                else provider(source).searchAlbums(text, start, size)
            page.copy(items = page.items.filter { it.source == source && it.isValidCatalogReference() }
                .distinctBy(CatalogAlbum::stableKey)).forwardOnly(start)
        }
        // Kugou's verified album endpoint is authenticated. Do not place an
        // account-bound search response in the anonymous/shared catalog LRU.
        return if (source == MusicSource.KUGOU || source == MusicSource.QISHUI) load() else checkNotNull(
            albumSearches.getOrLoad("${source.name}:$text:$start:$size") { load() },
        )
    }

    internal fun matchingQishuiSongCredits(query: String): QishuiCreditMatches =
        (providers[MusicSource.QISHUI] as? QishuiCatalogProvider)?.matchingSongCredits(query) ?: QishuiCreditMatches()

    suspend fun getArtist(artist: CatalogArtist, force: Boolean = false): CatalogArtistDetail {
        requireArtist(artist)
        val key = CatalogMetadataChange(artist.source, CatalogMetadataKind.ARTIST, artist.id, artist.secondaryId)
        return checkNotNull(metadata.read(key, 300_000L, force) {
            CatalogMetadataPayload(artist = catalogWork {
                provider(artist.source).getArtist(artist).also {
                    if (it.artist.stableKey != artist.stableKey || !it.artist.isValidCatalogReference()) {
                        throw CatalogLoadException("歌手资料暂时不可用")
                    }
                }
            })
        }.artist)
    }

    suspend fun getArtistSongs(
        artist: CatalogArtist, offset: Int = 0, limit: Int = 30, force: Boolean = false,
    ): CatalogPage<Song> {
        requireArtist(artist)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 50)
        val key = CatalogMetadataChange(artist.source, CatalogMetadataKind.ARTIST_SONGS, artist.id, artist.secondaryId, start, size)
        val page = checkNotNull(metadata.read(key, 180_000L, force) {
            CatalogMetadataPayload(songs = catalogWork {
                provider(artist.source).getArtistSongs(artist, start, size).sameSource(artist.source)
            })
        }.songs)
        // Older cached Netease pages lost the raw "more" flag but may still carry the total.
        return page.forwardOnly(start, checkEmptyTotal = artist.source == MusicSource.NETEASE)
    }

    suspend fun getArtistAlbums(
        artist: CatalogArtist, offset: Int = 0, limit: Int = 30, force: Boolean = false,
    ): CatalogPage<CatalogAlbum> {
        requireArtist(artist)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 50)
        val key = CatalogMetadataChange(artist.source, CatalogMetadataKind.ARTIST_ALBUMS, artist.id, artist.secondaryId, start, size)
        return checkNotNull(metadata.read(key, 180_000L, force) {
            CatalogMetadataPayload(albums = catalogWork {
                provider(artist.source).getArtistAlbums(artist, start, size).let { page ->
                    page.copy(items = page.items.filter { it.source == artist.source && it.isValidCatalogReference() }
                        .distinctBy(CatalogAlbum::stableKey)).forwardOnly(start)
                }
            })
        }.albums)
    }

    suspend fun getAlbum(album: CatalogAlbum, force: Boolean = false): CatalogAlbumDetail {
        requireAlbum(album)
        val key = CatalogMetadataChange(album.source, CatalogMetadataKind.ALBUM, album.id, album.secondaryId)
        return checkNotNull(metadata.read(key, 300_000L, force) {
            CatalogMetadataPayload(album = catalogWork {
                provider(album.source).getAlbum(album).let {
                    if (it.album.source != album.source || !it.album.isValidCatalogReference()) {
                        throw CatalogLoadException("专辑资料暂时不可用")
                    }
                    it.copy(songs = it.songs.sameSource(album.source).forwardOnly(0))
                }
            })
        }.album)
    }

    suspend fun getAlbumSongs(
        album: CatalogAlbum, offset: Int = 0, limit: Int = 30, force: Boolean = false,
    ): CatalogPage<Song> {
        requireAlbum(album)
        val start = offset.coerceAtLeast(0)
        val size = limit.coerceIn(1, 50)
        val key = CatalogMetadataChange(album.source, CatalogMetadataKind.ALBUM_SONGS, album.id, album.secondaryId, start, size)
        return checkNotNull(metadata.read(key, 180_000L, force) {
            CatalogMetadataPayload(songs = catalogWork {
                provider(album.source).getAlbumSongs(album, start, size).sameSource(album.source).forwardOnly(start)
            })
        }.songs)
    }

    suspend fun resolveSongArtists(song: Song): List<CatalogArtist> {
        val embedded = song.knownCatalogReferences()
        if (embedded.artists.isNotEmpty() &&
            (song.source != MusicSource.KUGOU || song.platformData["catalog_artists_complete"] == "true")
        ) return enrichArtistPortraits(embedded.artists)
        val resolved = resolveSongReferences(song)
        if (!resolved.artistsComplete) throw CatalogLoadException("平台暂未返回完整歌手资料，请稍后重试")
        return enrichArtistPortraits(resolved.artists)
    }

    /** Missing portraits are optional metadata. Never replace a verified identity or fail
     * navigation/search because one portrait lookup is unavailable. Bound both concurrency
     * and the entire lookup (including permit wait), and propagate caller cancellation. */
    private suspend fun enrichArtistPortraits(values: List<CatalogArtist>): List<CatalogArtist> = coroutineScope {
        values.map { artist -> async {
            if (!isMissingCatalogArtistPortrait(artist.source, artist.artworkUrl)) artist else {
                val detail = withTimeoutOrNull(5_000L) {
                    portraitRequests.withPermit {
                        try { getArtist(artist).artist }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null }
                    }
                }
                artist.copy(artworkUrl = detail?.artworkUrl ?: artist.artworkUrl)
            }
        } }.awaitAll()
    }

    suspend fun resolveSongAlbum(song: Song): CatalogAlbum? =
        song.knownCatalogReferences().album ?: resolveSongReferences(song).album

    suspend fun resolveSongReferences(song: Song): SongCatalogReferences {
        val existing = song.knownCatalogReferences()
        var partial: SongCatalogReferences? = null
        val resolved = references.getOrLoad(song.catalogReferenceCacheKey()) { catalogWork {
            val result = provider(song.source).resolveSongReferences(song).sanitized(song.source)
            if (!result.artistsComplete) {
                // A transient partial result is useful for its verified album, but must remain retryable.
                partial = result
                null
            } else result.takeIf { it.artists.isNotEmpty() || it.album != null }
        } } ?: partial ?: SongCatalogReferences()
        return SongCatalogReferences(
            artists = (existing.artists + resolved.artists).distinctBy(CatalogArtist::stableKey),
            album = existing.album ?: resolved.album,
            artistsComplete = resolved.artistsComplete,
        )
    }

    /** Keep key admission/TTL/single-flight in getOrLoad; move only its actual loader work.
     * HTTP suspension retains this context, so decode and domain projection stay off the caller. */
    private suspend fun <T> catalogWork(block: suspend () -> T): T =
        withContext(Dispatchers.Default) { block() }

    private fun requireArtist(artist: CatalogArtist) {
        if (!artist.isValidCatalogReference()) throw CatalogLoadException("缺少有效的歌手信息")
    }

    private fun requireAlbum(album: CatalogAlbum) {
        if (!album.isValidCatalogReference()) throw CatalogLoadException("缺少有效的专辑信息")
    }
}

internal fun validCatalogId(source: MusicSource, id: String): Boolean = when (source) {
    MusicSource.NETEASE, MusicSource.KUGOU, MusicSource.BODIAN -> id.isNotEmpty() && id.all(Char::isDigit) &&
        (id.toLongOrNull() ?: 0) > 0
    MusicSource.QISHUI -> isQishuiCatalogId(id)
    MusicSource.QQ -> id.length in 1..64 && id.all { it.isLetterOrDigit() && it.code < 128 } &&
        (id.any(Char::isLetter) || (id.toLongOrNull() ?: 0) > 0)
    else -> false
}

internal fun CatalogArtist.isValidCatalogReference(): Boolean = validCatalogId(source, id)
internal fun CatalogAlbum.isValidCatalogReference(): Boolean = validCatalogId(source, id)

internal fun isMissingCatalogArtistPortrait(source: MusicSource, url: String?): Boolean =
    url.isNullOrBlank() || (source == MusicSource.NETEASE && url.substringBefore('?').substringAfterLast('/') in
        setOf("18686200114669622.jpg", "5639395138885805.jpg"))

internal fun Song.catalogReferenceCacheKey(): String = if (source == MusicSource.KUGOU) {
    // A Kugou recording hash can belong to several releases. Album-audio identity must partition the cache.
    val audioId = platformData["album_audio_id"]?.takeIf { validCatalogId(source, it) }.orEmpty()
    val releaseId = (catalogAlbum?.takeIf { it.source == source }?.id ?: platformData["album_id"])
        ?.takeIf { validCatalogId(source, it) }.orEmpty()
    "$stableKey|audio=$audioId|album=$releaseId"
} else stableKey

internal fun Song.knownCatalogReferences(): SongCatalogReferences {
    val embedded = SongCatalogReferences(catalogArtists, catalogAlbum).sanitized(source)
    if (embedded.album != null) return embedded
    // Song.albumId can be a UI hash on QQ/Kugou: only explicitly retained platform IDs are usable.
    val realId = when (source) {
        MusicSource.NETEASE -> albumId.takeIf { it > 0 }?.toString()
        MusicSource.QQ -> platformData["album_mid"]?.takeIf { it.isNotBlank() }
            ?: platformData["album_id"]
        MusicSource.KUGOU, MusicSource.BODIAN -> platformData["album_id"]
        else -> null
    }?.takeIf { validCatalogId(source, it) }
    return embedded.copy(album = realId?.let {
        CatalogAlbum(source, it, album, artist, remoteArtworkUrl,
            secondaryId = platformData["album_id"], artists = embedded.artists)
    })
}

private fun SongCatalogReferences.sanitized(source: MusicSource): SongCatalogReferences = copy(
    artists = artists.filter { it.source == source && it.isValidCatalogReference() }.distinctBy(CatalogArtist::stableKey),
    album = album?.takeIf { it.source == source && it.isValidCatalogReference() }?.let { value ->
        value.copy(artists = value.artists.filter { it.source == source && it.isValidCatalogReference() }
            .distinctBy(CatalogArtist::stableKey))
    },
)

private fun CatalogPage<Song>.sameSource(source: MusicSource) = copy(
    items = items.filter { it.source == source }.distinctBy(Song::stableKey),
)

private fun <T> CatalogPage<T>.forwardOnly(offset: Int, checkEmptyTotal: Boolean = false): CatalogPage<T> {
    val candidate = nextOffset
    val claimsMore = candidate != null && (total == null || candidate < total)
    val detectedStall = stalledReason ?: when {
        claimsMore && candidate <= offset -> "分页游标停滞，未能确认已加载全部歌曲"
        items.isEmpty() && (claimsMore || (checkEmptyTotal && total != null && total > offset)) ->
            "分页未返回新增歌曲，未能确认已加载全部歌曲"
        else -> null
    }
    return copy(
        nextOffset = candidate?.takeIf { it > offset && items.isNotEmpty() },
        stalledReason = detectedStall,
    )
}
