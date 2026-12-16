package com.songguomusic.app.data.remote

import android.util.Log
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.defaultPlaybackQuality
import com.songguomusic.app.data.model.availablePlaybackQualities
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.data.model.inferPlaybackQuality
import com.songguomusic.app.data.model.mergePlaybackQualityAvailability
import com.songguomusic.app.data.model.neteaseEncodeType
import com.songguomusic.app.data.model.neteaseImmerseType
import com.songguomusic.app.data.model.neteaseLevel
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.playbackQualityFallbackChain
import com.songguomusic.app.data.model.playbackQualityLongLabel
import com.songguomusic.app.data.model.requiresSvipFor
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.supportsSongDownload
import com.songguomusic.app.data.model.supportsPlaybackQuality
import com.songguomusic.app.data.model.unavailablePlaybackQualities
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.network.NetworkQualityAdvisor
import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.remote.catalog.toCatalogAlbum
import com.songguomusic.app.data.remote.catalog.toCatalogArtist
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val onlineSongSearchSources = setOf(
    MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN, MusicSource.PLUGIN,
)

/** 在线音源仓库：封装搜索与歌词获取逻辑 */
@Singleton
class RemoteMusicRepository @Inject constructor(
    private val api: MusicSourceApi,
    private val lrclibApi: LrclibApi,
    private val accountRepository: NeteaseAccountRepository,
    private val experimentalProviders: ExperimentalMusicProviders,
    private val qqCatalog: QqCatalogProvider,
    private val spotifyRepository: SpotifyRepository,
    private val settingsRepository: SettingsRepository,
    private val privateAccounts: PrivatePlaybackAccounts,
    private val dedicatedAccounts: NeteasePlaybackAccountRepository,
    private val dedicatedQqAccounts: QqPlaybackAccountRepository,
    private val dedicatedQishuiAccounts: QishuiPlaybackAccountRepository,
    private val platformAccounts: PlatformAccountRepository,
    private val musicPlugins: MusicPluginRepository,
    private val networkQualityAdvisor: NetworkQualityAdvisor,
    private val json: Json,
) {

    data class PlaybackResolution(
        val song: Song?,
        val message: String? = null,
        val externalStarted: Boolean = false,
        /** Per-song quality evidence may still be returned when an exact switch is rejected. */
        val observedSong: Song? = null,
        /** The provider confirmed that this account lacks the subscription needed for this recording. */
        val vipRequired: Boolean = false,
        val sessionExpired: Boolean = false,
        internal val mediaExtension: String? = null,
        internal val mediaSizeBytes: Long = 0L,
    )

    data class QueuePlaybackResolution(
        val songs: List<Song>,
        val startIndex: Int = 0,
        val message: String? = null,
    )

    internal suspend fun searchSongPage(source: MusicSource, query: String, limit: Int = 20, offset: Int = 0): CatalogPage<Song> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList())
        val size = limit.coerceIn(1, 100)
        val start = offset.coerceAtLeast(0)
        return when (source) {
            MusicSource.NETEASE -> searchNeteaseSongs(keyword, size, start)
            MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN -> experimentalProviders.search(source, keyword, size, start)
            MusicSource.PLUGIN -> {
                val songs = musicPlugins.searchSongs(keyword, size, start)
                CatalogPage(songs, (start + size).takeIf { it > start && songs.size >= size })
            }
            MusicSource.SPOTIFY -> CatalogPage(if (start == 0) spotifyRepository.search(keyword, size) else emptyList())
            else -> CatalogPage(emptyList())
        }
    }

    suspend fun searchSongs(
        query: String,
        limit: Int = 20,
        offset: Int = 0,
        sources: Set<MusicSource> = onlineSongSearchSources,
    ): List<Song> = coroutineScope {
        if (query.isBlank()) return@coroutineScope emptyList()
        // Independent sources may still contribute results if another one is unavailable.
        val pages = onlineSongSearchSources.filter { it in sources }.map { source ->
            async {
                try {
                    Result.success(searchSongPage(source, query, limit, offset).items)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
        }.awaitAll()
        val songs = pages.flatMap { it.getOrNull().orEmpty() }
        if (songs.isEmpty()) pages.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        songs
    }

    private suspend fun searchNeteaseSongs(query: String, limit: Int, offset: Int): CatalogPage<Song> {
        val page = parseNeteaseSongSearchPage(api.search(query, limit = limit, offset = offset), offset, limit, json)
        val detailResponse = if (page.items.isEmpty()) null else try {
            api.songDetails(
                idsJson = page.items.joinToString(prefix = "[", postfix = "]") { "{\"id\":${it.id}}" },
                cookie = accountRepository.cookieOrNull(),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // Optional enrichment. The actual search row is still usable.
        }
        val details = detailResponse?.songs.orEmpty().associateBy(NeteaseTrack::id)
        val privileges = detailResponse?.privileges.orEmpty().associateBy(NeteasePrivilege::id)
        val songs = page.items.map { remote ->
            val detail = details[remote.id]
            val catalogArtists = (detail?.ar?.takeIf { it.isNotEmpty() } ?: remote.artists)
                .mapNotNull { it.toCatalogArtist() }.distinctBy { it.stableKey }
            val catalogAlbum = (detail?.al?.takeIf { it.id > 0 && it.name.isNotBlank() } ?: remote.album)
                .toCatalogAlbum(catalogArtists)
            val song = Song(
                id = remote.id,
                title = remote.name,
                artist = detail?.ar?.joinToString("/") { it.name }?.takeIf(String::isNotBlank) ?: remote.artistNames,
                album = detail?.al?.name?.takeIf(String::isNotBlank) ?: remote.album.name,
                albumId = detail?.al?.id?.takeIf { it > 0 } ?: remote.album.id,
                durationMs = detail?.dt?.takeIf { it > 0 } ?: remote.duration,
                path = null, dateAddedSec = 0, track = 0,
                source = MusicSource.NETEASE, remoteId = remote.id.toString(),
                remoteArtworkUrl = (detail?.al?.picUrl?.takeIf(String::isNotBlank) ?: remote.album.picUrl)
                    .takeIf(String::isNotBlank)?.let(::httpsUrl),
                platformData = mapOf("fee" to (detail?.fee ?: remote.fee).toString()),
                catalogArtists = catalogArtists, catalogAlbum = catalogAlbum,
            )
            if (detail == null) song else song.withNeteasePlaybackAvailability(detail, privileges[remote.id])
        }
        return CatalogPage(songs, page.nextOffset, page.total)
    }

    internal class PlaybackResolutionSnapshot(
        val identity: PlaybackRequestIdentity,
        val primaryAccount: String?,
        val primaryCookie: String?,
        val primarySvip: Boolean?,
        val platformCredentialGeneration: String?,
        val privateEnabled: Boolean,
        val privateCredential: PrivatePlaybackCredential?,
        val dedicated: Boolean,
    ) {
        override fun toString(): String = "PlaybackResolutionSnapshot(redacted)"
    }
    private val qqBadgeObservations = QqPlaybackBadgeObservations()
    internal fun withQqPlaybackBadges(rows: Flow<List<Song>>): Flow<List<Song>> =
        qqBadgeObservations.applyTo(rows, platformAccounts.session(MusicSource.QQ))

    internal suspend fun readMissingQqPlaylistPrice(song: Song, account: String, generation: String?) {
        qqBadgeObservations.readMissingPrice(account, generation, song, qqCatalog::playbackMetadata) {
            val session = platformAccounts.session(MusicSource.QQ).first()
            session?.loggedIn == true && session.userId == account && session.credentialGenerationOrNull == generation
        }
    }

    private val playbackRequests = PlaybackRequestCoordinator<PlaybackRequestIdentity, PlaybackResolution>()
    private val playbackResolutionCache = com.songguomusic.app.util.SuspendingLruCache<PlaybackRequestIdentity, PlaybackResolution>(
        capacity = 48,
        maxAgeMs = 3 * 60_000L,
    )

    internal fun invalidatePlaybackCache(song: Song) {
        val songKey = song.stableKey
        playbackResolutionCache.removeAll { it.song.stableKey == songKey }
    }

    private val pluginPlaybackRequests = PlaybackRequestCoordinator<String, PlaybackResolution>()

    suspend fun resolvePlayback(
        song: Song,
        qualityOverride: PlaybackQuality? = null,
    ): PlaybackResolution = resolvePlayback(song, qualityOverride, neighbor = false)

    internal suspend fun resolveNeighborPlayback(song: Song): PlaybackResolution =
        resolvePlayback(song, null, neighbor = true)

    private suspend fun resolvePlayback(
        song: Song, qualityOverride: PlaybackQuality?, neighbor: Boolean,
    ): PlaybackResolution {
        if (song.source == MusicSource.PLUGIN) {
            val quality = when (qualityOverride) {
                null -> null
                PlaybackQuality.STANDARD -> "standard"
                PlaybackQuality.LOSSLESS, PlaybackQuality.HI_RES -> "lossless"
                else -> "high"
            }
            val flightKey = "${song.pluginId.orEmpty()}:${song.stableKey}:${quality.orEmpty()}"
            return pluginPlaybackRequests.execute(flightKey) {
                try {
                    PlaybackResolution(musicPlugins.resolvePlayback(song, quality))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    PlaybackResolution(null, error.message ?: "插件播放地址读取失败")
                }
            }
        }
        // Spotify playback is an external side effect and must never be folded into a URL cache.
        if (song.source == MusicSource.SPOTIFY || song.isLocal) return resolvePlaybackUncoordinated(song, qualityOverride)
        return playbackRequests.executeCurrent(
            capture = { capturePlaybackSnapshot(song, qualityOverride) },
            // Check every capture, including retries after a login raced an anonymous neighbor read.
            allowed = { !neighbor || song.source != MusicSource.QISHUI || it.primaryCookie == null },
            keyOf = { it.identity },
            load = { snapshot ->
                val identity = snapshot.identity
                playbackResolutionCache.peek(identity)?.let { return@executeCurrent it }
                // Pass the song with its preloaded quality catalog intact (without stripping
                // playback_available_qualities / netease_quality_catalog_*), while keeping
                // `identity.song` (stripped) solely for stable cache/dedup key equality.
                val resolveInput = if (song.usesPrivatePlaybackAccount) identity.song else song.withoutResolvedPlaybackQuality()
                val result = resolvePlaybackUncoordinated(resolveInput, qualityOverride, snapshot)
                if ((song.source == MusicSource.QISHUI || song.source == MusicSource.QQ) &&
                    capturePlaybackSnapshot(song, qualityOverride).identity != identity) return@executeCurrent result
                val resolved = if (song.source == MusicSource.QQ) result.qqPlaybackResult(snapshot, qqBadgeObservations) else result
                val resolvedSong = resolved.song
                if (resolvedSong != null && !resolvedSong.isTrial && resolvedSong.qishuiPlayback == null &&
                    !resolvedSong.remoteStreamUrl.isNullOrBlank()) {
                    playbackResolutionCache.put(identity, resolved)
                }
                resolved
            },
            scopeChanged = { PlaybackResolution(null, "账号或播放设置正在变化，请重试") },
        )
    }

    private val downloadPacing = kotlinx.coroutines.sync.Mutex()
    private var nextDownloadRequestMs = 0L

    internal class DownloadGrant(
        val media: ResolvedDownloadMedia,
        val identity: PlaybackRequestIdentity,
        primary: PlatformSession? = null,
    ) {
        // Only downloads bind the primary login alongside a dedicated playback identity.
        private val primaryLogin = primary.loginKey()
        private fun PlatformSession?.loginKey() = this?.takeIf { it.loggedIn }?.let { it.userId to it.credentialGeneration }

        fun sameAuthority(other: DownloadGrant) = identity == other.identity && primaryLogin == other.primaryLogin

        fun requireCurrent(current: PlaybackRequestIdentity, primary: PlatformSession? = null) {
            check(current == identity && current.song.source == media.source && primary.loginKey() == primaryLogin) {
                "账号已变更，请重新下载"
            }
        }
    }

    internal suspend fun requireCurrentGrant(song: Song, quality: PlaybackQuality, grant: DownloadGrant) {
        grant.requireCurrent(capturePlaybackSnapshot(song, quality).identity, downloadPrimarySession(song.source))
    }

    private suspend fun downloadPrimarySession(source: MusicSource): PlatformSession? =
        if (source == MusicSource.QQ || source == MusicSource.QISHUI) platformAccounts.session(source).first() else null

    /** No flight sharing, playback cache, badge observations or online licenses on this path. */
    internal suspend fun resolveDownload(song: Song, quality: PlaybackQuality): DownloadGrant {
        check(song.source.supportsSongDownload()) { "该音源暂不支持下载" }
        val grant = resolveGrantedDownload(
            capture = { capturePlaybackSnapshot(song, quality) },
            primarySession = { downloadPrimarySession(song.source) },
            expire = { snapshot ->
                val cookie = checkNotNull(snapshot.primaryCookie)
                when (song.source) {
                    MusicSource.QQ -> dedicatedQqAccounts.markExpiredIfMatching(cookie, snapshot.platformCredentialGeneration)
                    MusicSource.QISHUI -> dedicatedQishuiAccounts.markExpiredIfMatching(cookie, snapshot.platformCredentialGeneration)
                    MusicSource.NETEASE -> dedicatedAccounts.markExpiredIfMatching(cookie, snapshot.platformCredentialGeneration)
                    else -> error("该音源暂不支持下载")
                }
            },
        ) { snapshot ->
            if (song.source == MusicSource.NETEASE) {
                resolveNeteaseDownload(song, snapshot.identity.quality, snapshot.primaryCookie)
            } else {
                val result = experimentalProviders.resolveForDownload(
                    snapshot.identity.song, snapshot.identity.quality, snapshot.primaryCookie, snapshot.primaryAccount)
                if (result.sessionExpired) return@resolveGrantedDownload null
                val item = checkNotNull(result.song) { result.message ?: "未取得完整音频" }
                check(!item.isTrial && item.qishuiPlayback == null && item.source == song.source)
                val ext = result.mediaExtension ?: item.platformData[QishuiSongProvider.QISHUI_STREAM_TYPE_KEY]
                check(ext in setOf("flac", "mp3", "m4a")) { "不支持此音频格式" }
                ResolvedDownloadMedia(song.source, checkNotNull(item.remoteStreamUrl), checkNotNull(ext),
                    checkNotNull(item.resolvedPlaybackQuality), result.mediaSizeBytes, item.remoteHeaders)
            }
        }
        checkedDownloadUrl(song.source, grant.media.url)
        requireCurrentGrant(song, quality, grant)
        return grant
    }

    private suspend fun resolveNeteaseDownload(
        song: Song, quality: PlaybackQuality, cookie: String?,
    ): ResolvedDownloadMedia? {
        val serviceId = requireNotNull(song.neteaseServiceId()) { "网易云歌曲标识无效" }
        val data = try {
            resolveFullNeteaseDownload(song, quality) { index, candidate ->
                downloadPacing.withLock {
                    val nowMs = System.nanoTime() / 1_000_000L
                    kotlinx.coroutines.delay((nextDownloadRequestMs - nowMs).coerceAtLeast(0L))
                    nextDownloadRequestMs = System.nanoTime() / 1_000_000L + 220L
                }
                requestNeteasePlayback(
                    ids = "[$serviceId]",
                    requestedQuality = quality,
                    candidate = candidate,
                    fallbackIndex = index,
                    cookie = cookie,
                    pinAnonymousCookie = true,
                    expireDedicated = false,
                )
            }
        } catch (_: DownloadSessionExpired) {
            return null
        }
        return data.downloadMedia(quality).also {
            check(it.extension in setOf("flac", "mp3", "m4a", "mp4")) { "不支持此音频格式" }
        }
    }

    private suspend fun effectiveRequestedQuality(
        source: MusicSource,
        qualityOverride: PlaybackQuality?,
    ): PlaybackQuality {
        if (!source.supportsPlaybackQuality()) return defaultPlaybackQuality(source)
        if (qualityOverride != null) return normalizePlaybackQuality(source, qualityOverride)
        val preferred = settingsRepository.playbackQuality(source).first()
        val adaptive = settingsRepository.autoAdaptQualityByNetwork.first()
        return if (adaptive) networkQualityAdvisor.adaptQuality(source, preferred)
        else normalizePlaybackQuality(source, preferred)
    }

    private suspend fun capturePlaybackSnapshot(song: Song, qualityOverride: PlaybackQuality?): PlaybackResolutionSnapshot {
        val revision = if (song.source.supportsSongDownload()) settingsRepository.playbackSwitchRevision(song.source) else 0L
        if (song.source == MusicSource.QQ) {
            val dedicated = dedicatedQqAccounts.activeSession()
            val (primary, primaryCookie) = if (dedicated == null) platformAccounts.qqPlaybackCredentials() else null to null
            val user = dedicated?.profile?.userId ?: primary?.userId
            val cookie = dedicated?.cookie ?: primaryCookie
            val generation = dedicated?.credentialGeneration ?: primary?.credentialGenerationOrNull
            val vip = dedicated?.profile?.takeIf { it.vipKnown }?.vipType ?: primary?.takeIf { it.vipKnown }?.vipType
            val auth = PlaybackAuthorizationScope(user, cookie, null, settingsRepository.qqDedicatedPlaybackAccountEnabled.first(),
                null, null, dedicated = dedicated != null, platformCredentialGeneration = generation, platformVipType = vip,
                switchRevision = revision)
            val identity = PlaybackRequestIdentity(song.withoutAccountPlaybackResolution(),
                effectiveRequestedQuality(song.source, qualityOverride), qualityOverride != null, auth)
            return PlaybackResolutionSnapshot(identity, user, cookie, null, generation, false, null, dedicated != null)
        }
        if (song.source == MusicSource.QISHUI) {
            val dedicated = dedicatedQishuiAccounts.activeSession()
            val primary = if (dedicated == null) platformAccounts.qishuiAuthenticatedSession(requireIdentity = false) else null
            val user = dedicated?.profile?.userId ?: primary?.userId
            val cookie = dedicated?.cookie ?: primary?.cookie
            val generation = dedicated?.credentialGeneration ?: primary?.credentialGeneration
            val vip = dedicated?.profile?.takeIf { it.vipKnown }?.vipType ?: primary?.takeIf { it.vipKnown }?.vipType
            val auth = PlaybackAuthorizationScope(user, cookie, null, settingsRepository.qishuiDedicatedPlaybackAccountEnabled.first(), null, null,
                dedicated = dedicated != null, platformCredentialGeneration = generation, platformVipType = vip,
                platformVipExpireTime = dedicated?.profile?.vipExpireTime, switchRevision = revision)
            val identity = PlaybackRequestIdentity(song.withoutAccountPlaybackResolution(),
                effectiveRequestedQuality(song.source, qualityOverride), qualityOverride != null, auth)
            return PlaybackResolutionSnapshot(identity, user, cookie, null, generation, false, null, dedicated != null)
        }
        val isNetease = song.source == MusicSource.NETEASE
        val netease = if (isNetease) dedicatedAccounts.playbackSession() else null
        val dedicated = netease?.dedicated == true
        val activeNetease = netease?.account
        val activePlatform = if (!isNetease) platformAccounts.session(song.source).first() else null
        val primarySvip = activeNetease?.profile?.takeIf(NeteaseSessionProfile::svipKnown)?.svipActive
        val privateEnabled = settingsRepository.privatePlaybackAccountEnabled.first()
        val privateCredential = if (privateEnabled && !dedicated) withContext(Dispatchers.IO) {
            privateAccounts.credential(song.source)
        } else null
        val quality = effectiveRequestedQuality(song.source, qualityOverride)
        // Always strip transient playback_* / quality_catalog_* metadata so prefetched neighbors
        // hit the exact same PlaybackRequestIdentity key without firing a duplicate API request.
        val clean = song.withoutAccountPlaybackResolution()
        val primaryAccount = if (isNetease) activeNetease?.profile?.userId?.toString()
            else activePlatform?.takeIf { it.loggedIn }?.userId
        val primaryCookie = if (isNetease) activeNetease?.cookie else null
        val primaryVipType = if (isNetease) activeNetease?.profile?.vipType else null
        val generation = activeNetease?.credentialGeneration ?: activePlatform?.credentialGenerationOrNull
        val platformVipType = activePlatform?.takeIf {
            when (it.source) {
                MusicSource.KUGOU, MusicSource.BODIAN -> it.loggedIn
                else -> false
            }
        }?.vipType
        val platformEdition = activePlatform?.takeIf { it.source == MusicSource.KUGOU }?.kugouEdition?.name
        val platformDailyCheckIn = activePlatform?.takeIf {
            it.source == MusicSource.KUGOU || it.source == MusicSource.BODIAN
        }?.checkedInToday
        val identity = PlaybackRequestIdentity(clean, quality, qualityOverride != null,
            PlaybackAuthorizationScope(primaryAccount, primaryCookie, primarySvip, privateEnabled,
                privateCredential?.userId, privateCredential?.cookie,
                dedicated = dedicated,
                platformCredentialGeneration = generation,
                platformVipType = platformVipType,
                primaryVipType = primaryVipType,
                platformVipExpireTime = activeNetease?.profile?.svipExpireTime,
                switchRevision = revision,
                platformEdition = platformEdition,
                platformDailyCheckIn = platformDailyCheckIn))
        return PlaybackResolutionSnapshot(identity, primaryAccount, primaryCookie, primarySvip, generation,
            privateEnabled, privateCredential, dedicated)
    }

    private suspend fun resolvePlaybackUncoordinated(
        song: Song,
        qualityOverride: PlaybackQuality?,
        snapshot: PlaybackResolutionSnapshot? = null,
    ): PlaybackResolution {
        val enabled = snapshot?.privateEnabled ?: settingsRepository.privatePlaybackAccountEnabled.first()
        val clean = if (song.usesPrivatePlaybackAccount) song.withoutAccountPlaybackResolution()
            else song.copy(remoteStreamUrl = null)
        val primary = resolvePrimaryPlayback(clean, qualityOverride, snapshot)
        if (snapshot?.dedicated == true) {
            if (song.source == MusicSource.QQ) {
                if (primary.sessionExpired) {
                    dedicatedQqAccounts.markExpiredIfMatching(checkNotNull(snapshot.primaryCookie), snapshot.platformCredentialGeneration)
                }
                return primary
            }
            if (song.source == MusicSource.QISHUI) {
                return primary.dedicatedQishuiResult {
                    dedicatedQishuiAccounts.markExpiredIfMatching(requireNotNull(snapshot.primaryCookie),
                        snapshot.platformCredentialGeneration)
                }
            }
            val playable = primary.song
            if (playable != null) {
                return primary.copy(song = playable.copy(platformData = playable.platformData + (PRIVATE_PLAYBACK_MARKER to "dedicated")))
            }
            if (dedicatedAccounts.status.value == DedicatedPlaybackAccountStatus.EXPIRED) {
                val mainSession = accountRepository.session.first()
                val fallback = resolveNeteasePlayback(
                    song = clean,
                    requestedQuality = snapshot.identity.quality,
                    strictQuality = qualityOverride != null,
                    cookie = mainSession?.cookie,
                    svipActive = mainSession?.knownSvip(),
                    pinAnonymousCookie = true,
                )
                return if (fallback.song != null) {
                    val note = listOfNotNull("专属音源已失效，已暂用当前账号播放", fallback.message).joinToString("；")
                    fallback.copy(message = note)
                } else {
                    primary.copy(message = "专属音源已失效，请在设置中重新登录")
                }
            }
            return primary
        }
        return resolvePrivatePlaybackFallback(clean, enabled, primary) {
            val credential = (if (snapshot != null) snapshot.privateCredential else privateAccounts.credential(song.source))
                ?: return@resolvePrivatePlaybackFallback null
            val primaryId = if (snapshot != null) snapshot.primaryAccount
                else if (song.source == MusicSource.NETEASE) accountRepository.session.first()?.profile?.userId?.toString()
                else platformAccounts.session(song.source).first()?.userId
            if (credential.userId == primaryId || !settingsRepository.privatePlaybackAccountEnabled.first()) {
                return@resolvePrivatePlaybackFallback null
            }
            val quality = snapshot?.identity?.quality
                ?: normalizePlaybackQuality(song.source, qualityOverride ?: settingsRepository.playbackQuality(song.source).first())
            val backup = try { resolvePrivateAccount(clean.withoutAccountPlaybackResolution(), quality, qualityOverride != null, credential) }
            catch (error: Exception) {
                if (error is CancellationException) throw error
                PlaybackResolution(null)
            }
            // A setting change while the request is in flight cannot publish a private URL.
            if (settingsRepository.privatePlaybackAccountEnabled.first()) backup else null
        }
    }

    internal suspend fun resolvePrivateAccount(
        song: Song, quality: PlaybackQuality, strict: Boolean, credential: PrivatePlaybackCredential,
    ): PlaybackResolution {
        require(song.source == credential.source)
        return if (song.source == MusicSource.NETEASE) {
            val svip = if (strict && quality.requiresSvipFor(song.source))
                accountRepository.playbackAccountSvip(credential.cookie, credential.userId.toLongOrNull() ?: return PlaybackResolution(null)) else null
            resolveNeteasePlayback(song, quality, strict, credential.cookie, svip)
        } else if (song.source == MusicSource.KUGOU) {
            val result = experimentalProviders.resolve(song, quality, credential.cookie, strictQuality = strict)
            if (strict) result.requireExactQuality(song.source, quality) else result
        } else PlaybackResolution(null)
    }

    private suspend fun resolvePrimaryPlayback(
        song: Song,
        qualityOverride: PlaybackQuality? = null,
        snapshot: PlaybackResolutionSnapshot? = null,
    ): PlaybackResolution {
        val supportsQuality = song.source.supportsPlaybackQuality()
        val strictQuality = qualityOverride != null && supportsQuality
        val requestedQuality = snapshot?.identity?.quality ?: effectiveRequestedQuality(song.source, qualityOverride)
        if (song.source in setOf(MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)) {
            val resolution = experimentalProviders.resolve(song, requestedQuality, strictQuality = strictQuality,
                playbackCookie = snapshot?.primaryCookie,
                pinAnonymousCookie = (song.source == MusicSource.QISHUI || song.source == MusicSource.QQ) && snapshot != null,
                dedicatedQqUin = snapshot?.takeIf { it.dedicated && song.source == MusicSource.QQ }?.primaryAccount)
            return if (strictQuality) {
                resolution.requireExactQuality(song.source, requestedQuality)
            } else {
                resolution
            }
        }
        if (song.source == MusicSource.SPOTIFY) {
            val message = spotifyRepository.play(song)
            return PlaybackResolution(
                song = null,
                message = message ?: "已交给 Spotify 播放",
                externalStarted = message == null,
            )
        }
        if (song.source != MusicSource.NETEASE) return PlaybackResolution(song)
        return runCatching {
            resolveNeteasePlayback(
                song = song,
                requestedQuality = requestedQuality,
                strictQuality = strictQuality,
                cookie = if (snapshot != null) snapshot.primaryCookie else accountRepository.cookieOrNull(),
                svipActive = if (snapshot != null) snapshot.primarySvip else accountRepository.svipActive.value,
                pinAnonymousCookie = snapshot != null,
            )
        }.getOrElse {
            if (it is CancellationException) throw it
            PlaybackResolution(null, "播放地址获取失败，请稍后重试")
        }
    }

    internal suspend fun resolveNeteasePlayback(
        song: Song,
        requestedQuality: PlaybackQuality,
        strictQuality: Boolean,
        cookie: String?,
        svipActive: Boolean?,
        pinAnonymousCookie: Boolean = false,
    ): PlaybackResolution {
        val serviceId = song.neteaseServiceId() ?: song.id
        val preparation = prepareNeteasePlayback(
            song = song,
            requestedQuality = requestedQuality,
            strictQuality = strictQuality,
            inspect = { inspectNeteasePlaybackAvailability(it, cookie) },
            probe = { candidate ->
                requestNeteasePlayback(
                    ids = "[$serviceId]",
                    requestedQuality = requestedQuality,
                    candidate = candidate,
                    fallbackIndex = 0,
                    cookie = cookie,
                    pinAnonymousCookie = pinAnonymousCookie,
                )
            },
        )
        val inspectedSong = preparation.song
        if (strictQuality) {
            neteaseSvipSwitchFailure(requestedQuality, svipActive)?.let {
                return PlaybackResolution(song = null, message = it, observedSong = inspectedSong)
            }
            if (requestedQuality in inspectedSong.unavailablePlaybackQualities.orEmpty()) {
                return PlaybackResolution(
                    song = null,
                    message = "当前歌曲不提供${playbackQualityLongLabel(MusicSource.NETEASE, requestedQuality)}，切换失败",
                    observedSong = inspectedSong,
                )
            }
        }
        var lastMessage: String? = null
        var trialFallback: PlaybackResolution? = null
        var bestFullFallback: Pair<PlaybackResolution, PlaybackQuality>? = null
        val observedAvailable = inspectedSong.availablePlaybackQualities.orEmpty().toMutableSet()
        val observedUnavailable = inspectedSong.unavailablePlaybackQualities.orEmpty().toMutableSet()
        fun Song.withStableObservations(): Song = if (inspectedSong.hasPlaybackQualityAvailability) {
            mergePlaybackQualityAvailability(
                available = observedAvailable,
                unavailable = observedUnavailable,
            )
        } else {
            // A single URL response is partial evidence. Do not mark it as a complete song-detail
            // inspection or future menu openings would treat every unprobed tier as available.
            this
        }
        fun observedSong(): Song = inspectedSong.withStableObservations()
        fun PlaybackResolution.withLatestObservations(): PlaybackResolution {
            val annotated = (this.song ?: observedSong()).withStableObservations()
            return if (this.song != null) {
                copy(song = annotated, observedSong = annotated)
            } else {
                copy(observedSong = annotated)
            }
        }
        val candidates = playbackQualityCandidatesForSong(
            source = MusicSource.NETEASE,
            requested = requestedQuality,
            strict = strictQuality,
            unavailableQualities = observedUnavailable,
        )
        // If prepareNeteasePlayback already probed a higher tier that got filtered out after
        // song-detail inspection, reuse any valid full fallback URL it returned so we never
        // throw away a usable stream and fire redundant round-trips.
        if (!strictQuality) {
            preparation.probeResponse()?.originalPlaybackFor(serviceId)?.let { preData ->
                val preUrl = preData.url?.takeIf(String::isNotBlank)
                val preTrial = preData.freeTrialInfo != null
                if (preUrl != null && !preTrial) {
                    val preQuality = inferPlaybackQuality(preData.level, preData.br, requestedQuality)
                    if (neteaseVividCodecFailure(preQuality, preData.type) == null) {
                        observedAvailable += preQuality
                        val prePlayable = inspectedSong.copy(
                            remoteStreamUrl = httpsUrl(preUrl),
                            durationMs = preData.time.takeIf { it > 0 } ?: song.durationMs,
                            isTrial = false,
                        ).withPlaybackQuality(requested = requestedQuality, resolved = preQuality, bitrate = preData.br)
                        val preMsg = if (preQuality.rank < requestedQuality.rank) {
                            "当前账号已使用${playbackQualityLongLabel(MusicSource.NETEASE, preQuality)}"
                        } else null
                        bestFullFallback = PlaybackResolution(prePlayable, preMsg) to preQuality
                    }
                }
            }
        }
        var consecutiveStandardDowngrades = 0
        for ((fallbackIndex, candidate) in candidates.withIndex()) {
            // Some special levels are automatically downgraded by Netease. Do not immediately
            // accept that first low response: an explicitly requested lower candidate (for example
            // Hi-Res) can still be available and is a better result than the automatic SQ fallback.
            if ((bestFullFallback?.second?.rank ?: 0) >= candidate.rank) break
            // If two distinct non-special higher tiers both silently downgraded to STANDARD for
            // this account (typical non-VIP ceiling on fee=8 free tracks), stop probing remaining
            // VIP tiers instead of firing 5+ wasted round-trips.
            if (!strictQuality && consecutiveStandardDowngrades >= 2 && bestFullFallback != null &&
                !candidate.requiresSvipFor(MusicSource.NETEASE)
            ) break
            val response = try {
                preparation.responseFor(candidate)?.getOrThrow() ?: requestNeteasePlayback(
                    ids = "[$serviceId]",
                    requestedQuality = requestedQuality,
                    candidate = candidate,
                    fallbackIndex = fallbackIndex,
                    cookie = cookie,
                    pinAnonymousCookie = pinAnonymousCookie,
                )
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                Log.w(
                    "SongguoMusicPlayback",
                    "Netease quality probe failed level=${candidate.neteaseLevel()} error=${error.javaClass.simpleName}",
                )
                lastMessage = "网易云${playbackQualityLongLabel(MusicSource.NETEASE, candidate)}请求失败"
                continue
            }
            val data = response.originalPlaybackFor(serviceId)
            if (data == null) {
                lastMessage = "网易云没有返回播放信息"
                continue
            }
            val url = data.url?.takeIf(String::isNotBlank)
            if (url == null) {
                lastMessage = data.message?.takeIf(String::isNotBlank)
                    ?: "网易云${playbackQualityLongLabel(MusicSource.NETEASE, candidate)}当前不可用"
                continue
            }
            val trial = data.freeTrialInfo != null
            val resolvedQuality = inferPlaybackQuality(data.level, data.br, candidate)
            val codecFailure = neteaseVividCodecFailure(resolvedQuality, data.type)
            if (codecFailure != null) {
                if (strictQuality) {
                    return PlaybackResolution(song = null, message = codecFailure)
                        .withLatestObservations()
                }
                lastMessage = codecFailure
                continue
            }
            if (strictQuality) {
                strictPlaybackQualityFailure(
                    source = MusicSource.NETEASE,
                    requested = requestedQuality,
                    resolved = resolvedQuality,
                    isTrial = trial,
                )?.let { failure ->
                    if (!trial) observedAvailable += resolvedQuality
                    return PlaybackResolution(song = null, message = failure)
                        .withLatestObservations()
                }
            }
            if (!trial) {
                observedAvailable += resolvedQuality
                observedUnavailable -= resolvedQuality
            }
            // Preserve the song's real full duration on trial clips so queue metadata isn't
            // permanently overwritten to 30s.
            val playable = inspectedSong.copy(
                remoteStreamUrl = httpsUrl(url),
                durationMs = if (trial && song.durationMs > 0L) song.durationMs else (data.time.takeIf { it > 0 } ?: song.durationMs),
                isTrial = trial,
            ).withPlaybackQuality(
                requested = requestedQuality,
                resolved = resolvedQuality,
                bitrate = data.br,
            )
            val notices = buildList {
                if (resolvedQuality.rank < requestedQuality.rank) {
                    add("当前账号已使用${playbackQualityLongLabel(MusicSource.NETEASE, resolvedQuality)}")
                }
                if (trial) {
                    // Netease freeTrialInfo.start/end are reported in seconds (not milliseconds).
                    val rawSpan = (data.freeTrialInfo?.end ?: 0L) - (data.freeTrialInfo?.start ?: 0L)
                    val trialSeconds = when {
                        rawSpan in 1L..1_000L -> rawSpan
                        rawSpan > 1_000L -> rawSpan / 1_000L
                        else -> data.time.coerceAtLeast(0L) / 1_000L
                    }
                    add("当前为 $trialSeconds 秒试听片段")
                }
            }
            val resolution = PlaybackResolution(
                song = playable,
                message = notices.takeIf { it.isNotEmpty() }?.joinToString("；"),
            )
            if (strictQuality) return resolution.copy(message = null).withLatestObservations()
            if (trial) {
                if (trialFallback == null) trialFallback = resolution
                continue
            }
            if (resolvedQuality.rank >= candidate.rank) return resolution.withLatestObservations()
            if (resolvedQuality == PlaybackQuality.STANDARD && !candidate.requiresSvipFor(MusicSource.NETEASE)) {
                consecutiveStandardDowngrades++
            }
            val previousBest = bestFullFallback
            if (previousBest == null || resolvedQuality.rank > previousBest.second.rank) {
                bestFullFallback = resolution to resolvedQuality
            }
        }
        return (bestFullFallback?.first ?: trialFallback ?: PlaybackResolution(
            null,
            lastMessage ?: if (cookie == null) {
                "该歌曲暂不支持匿名播放"
            } else {
                "当前账号暂不支持播放该歌曲"
            },
        )).withLatestObservations()
    }

    /**
     * Old playback sessions may predate per-song quality metadata. Refresh one song detail once so
     * the selector and automatic fallback use the song's real file nodes instead of a global
     * preference. A failed detail lookup is non-fatal and leaves the existing playback path intact.
     */
    private suspend fun inspectNeteasePlaybackAvailability(song: Song, cookie: String?): Song {
        val serviceId = song.neteaseServiceId() ?: song.id
        return inspectNeteaseQualityCatalog(
            song = song,
            loadDetails = {
                try {
                    val response = api.songDetails(
                        idsJson = "[{\"id\":$serviceId}]",
                        cookie = cookie,
                    )
                    val track = response.songs.firstOrNull { it.id == serviceId }
                    val privilege = response.privileges.firstOrNull { it.id == serviceId }
                    if (track != null) song.withNeteasePlaybackAvailability(track, privilege) else song
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    Log.w(
                        QUALITY_LOG_TAG,
                        "event=availability source=NETEASE songId=$serviceId result=detail_error " +
                            "errorClass=${error.javaClass.simpleName}",
                    )
                    song
                }
            },
            loadCatalog = {
                try {
                    val response = api.songQualityCatalog(serviceId, cookie)
                    response.data?.takeIf { response.code == 200 }
                        ?.let { neteaseQualityCatalogAvailability(it, serviceId) }
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    Log.w(QUALITY_LOG_TAG, "event=catalog source=NETEASE songId=$serviceId " +
                        "result=unconfirmed errorClass=${error.javaClass.simpleName}")
                    null
                }
            },
        )
    }

    /** Read-only stream-wise: refresh menus for restored sessions without replacing or playing audio. */
    suspend fun refreshPlaybackAvailability(song: Song): Song =
        if (song.source == MusicSource.NETEASE) {
            inspectNeteasePlaybackAvailability(song, dedicatedAccounts.playbackSession().account?.cookie)
        } else song

    /** 只访问 LRCLIB，不再隐式转到网易云；供本地歌曲使用。 */
    suspend fun fetchLrclibLyrics(
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
    ): String? {
        val durationSec = (durationMs / 1000).toInt()

        // 1) LRCLIB 精确匹配（含专辑与时长）
        readAttemptOrNull {
            lrclibApi.get(title, artist, album, durationSec).syncedLyrics
        }?.takeIf { it.isNotBlank() }?.let { return it }

        // 2) LRCLIB 精确匹配（忽略专辑）
        readAttemptOrNull {
            lrclibApi.get(title, artist, "", durationSec).syncedLyrics
        }?.takeIf { it.isNotBlank() }?.let { return it }

        // 3) LRCLIB 搜索：歌名+歌手，按时长就近挑最佳
        readAttemptOrNull { pickBestLrclibLyrics(lrclibApi.search(title, artist), title, artist, album, durationSec) }
            ?.let { return it }

        // 4) LRCLIB 仅歌名搜索
        readAttemptOrNull { pickBestLrclibLyrics(lrclibApi.search(title, ""), title, artist, album, durationSec) }
            ?.let { return it }
        return null
    }

    /**
     * playbackUrlV1 tries XEAPI then EAPI. Only transport failures fall back to the plain
     * endpoint. A valid response without a URL goes through the quality fallback chain.
     */
    private suspend fun requestNeteasePlayback(
        ids: String,
        requestedQuality: PlaybackQuality,
        candidate: PlaybackQuality,
        fallbackIndex: Int,
        cookie: String?,
        pinAnonymousCookie: Boolean = false,
        expireDedicated: Boolean = true,
    ): NeteasePlaybackResponse {
        val encrypted = accountRepository.playbackUrlV1(
            ids = ids,
            level = candidate.neteaseLevel(),
            immerseType = candidate.neteaseImmerseType(),
            cookie = if (pinAnonymousCookie) pinnedNeteaseTransportCookie(cookie) else cookie,
        )
        val response = encrypted ?: api.playbackUrl(
            ids = ids,
            level = candidate.neteaseLevel(),
            encodeType = candidate.neteaseEncodeType(),
            immerseType = candidate.neteaseImmerseType(),
            cookie = cookie,
        )
        logNeteaseQuality(
            response = response,
            requestedQuality = requestedQuality,
            candidate = candidate,
            fallbackIndex = fallbackIndex,
            endpoint = if (encrypted != null) "xeapi_or_eapi" else "plain_fallback",
            authPresent = cookie != null,
        )
        if (expireDedicated && cookie != null && response.sessionExpired) {
            dedicatedAccounts.markExpiredIfMatching(cookie)
        }
        return response
    }

    private fun logNeteaseQuality(
        response: NeteasePlaybackResponse,
        requestedQuality: PlaybackQuality,
        candidate: PlaybackQuality,
        fallbackIndex: Int,
        endpoint: String,
        authPresent: Boolean,
    ) {
        val data = response.data.firstOrNull()
        val url = data?.url?.takeIf(String::isNotBlank)
        val host = url?.toHttpUrlOrNull()?.host.orEmpty().ifBlank { "none" }
        Log.i(
            QUALITY_LOG_TAG,
            "event=resolve source=NETEASE requested=${requestedQuality.name} " +
                "candidate=${candidate.name} fallbackIndex=$fallbackIndex endpoint=$endpoint " +
                "songId=${data?.id ?: 0L} dataCode=${data?.code ?: response.code} " +
                "reportedLevel=${data?.level ?: "none"} reportedBr=${data?.br ?: 0L} " +
                "codec=${data?.type ?: "none"} fee=${data?.fee ?: -1} httpCode=${response.code} " +
                "urlPresent=${url != null} urlHost=$host trial=${data?.freeTrialInfo != null} " +
                "authPresent=$authPresent result=${if (url == null) "unavailable" else "available"}",
        )
    }

    private fun PlaybackResolution.requireExactQuality(
        source: MusicSource,
        requested: PlaybackQuality,
    ): PlaybackResolution {
        val playable = song ?: return this
        val failure = strictPlaybackQualityFailure(
            source = source,
            requested = requested,
            resolved = playable.resolvedPlaybackQuality,
            isTrial = playable.isTrial,
        )
        return if (failure == null) {
            // A strict switch only reports failures. Provider success notes must not create a
            // floating confirmation after the current MediaItem is replaced.
            copy(message = null)
        } else {
            PlaybackResolution(song = null, message = failure)
        }
    }

    private fun httpsUrl(url: String): String =
        if (url.startsWith("http://")) "https://${url.removePrefix("http://")}" else url

    private companion object {
        const val QUALITY_LOG_TAG = "SongguoMusicQuality"
    }
}

/**
 * Explicit quality changes are exact transactions: a provider response is usable only when it
 * proves the requested tier and is a full stream. Automatic playback keeps its normal fallback
 * policy and therefore does not call this guard.
 */
internal fun strictPlaybackQualityFailure(
    source: MusicSource,
    requested: PlaybackQuality,
    resolved: PlaybackQuality?,
    isTrial: Boolean,
): String? {
    val requestedLabel = playbackQualityLongLabel(source, requested)
    return when {
        isTrial -> "${source.displayName}$requestedLabel 当前只返回试听片段，未更改音质"
        resolved == null -> "${source.displayName}未能确认$requestedLabel 的真实档位，未更改音质"
        resolved != requested -> {
            val actualLabel = playbackQualityLongLabel(source, resolved)
            "${source.displayName}$requestedLabel 当前不可用；实际仅返回$actualLabel，未更改音质"
        }
        else -> null
    }
}

internal fun RemoteMusicRepository.PlaybackResolution.qqPlaybackResult(
    snapshot: RemoteMusicRepository.PlaybackResolutionSnapshot,
    badges: QqPlaybackBadgeObservations,
): RemoteMusicRepository.PlaybackResolution {
    if (!snapshot.dedicated) {
        badges.record(snapshot.primaryAccount, snapshot.platformCredentialGeneration, snapshot.identity.song, this)
        return this
    }
    if (sessionExpired) return this
    val item = song ?: return this
    return copy(song = item.copy(platformData = item.platformData + (PRIVATE_PLAYBACK_MARKER to "dedicated")),
        observedSong = null)
}

/** A null result is reserved for a definitive auth denial. Never retry a user-initiated switch. */
internal suspend fun resolveGrantedDownload(
    capture: suspend () -> RemoteMusicRepository.PlaybackResolutionSnapshot,
    expire: suspend (RemoteMusicRepository.PlaybackResolutionSnapshot) -> Unit,
    primarySession: suspend () -> PlatformSession? = { null },
    request: suspend (RemoteMusicRepository.PlaybackResolutionSnapshot) -> ResolvedDownloadMedia?,
): RemoteMusicRepository.DownloadGrant {
    val original = capture()
    val primary = primarySession()
    val media = request(original)
    if (media != null) return RemoteMusicRepository.DownloadGrant(media, original.identity, primary)
    check(original.dedicated && capture().identity == original.identity) { "账号已变更或登录已失效，请重新下载" }
    expire(original)
    val fallback = capture()
    check(!fallback.dedicated) { "账号已变更，请重新下载" }
    return RemoteMusicRepository.DownloadGrant(checkNotNull(request(fallback)) { "账号登录已失效" }, fallback.identity, primary)
}

private class DownloadSessionExpired : IllegalStateException("账号登录已失效")

internal suspend fun resolveFullNeteaseDownload(
    song: Song,
    quality: PlaybackQuality,
    request: suspend (fallbackIndex: Int, candidate: PlaybackQuality) -> NeteasePlaybackResponse,
): NeteasePlaybackData {
    require(song.source == MusicSource.NETEASE && !song.isTrial) { "试听片段无法下载" }
    val serviceId = requireNotNull(song.neteaseServiceId()) { "网易云歌曲标识无效" }
    var best: NeteasePlaybackData? = null
    var bestRank = 0
    for ((index, candidate) in playbackQualityFallbackChain(song.source, quality).withIndex()) {
        if (candidate.rank <= bestRank) break
        val response = try {
            request(index, candidate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            continue
        }
        if (response.sessionExpired) throw DownloadSessionExpired()
        if (response.code != 200) continue
        val data = response.originalPlaybackFor(serviceId) ?: continue
        if (!data.isFullDownloadFor(serviceId)) continue
        val resolvedRank = inferPlaybackQuality(data.level, data.br, candidate).rank
        if (resolvedRank > bestRank) {
            best = data
            bestRank = resolvedRank
        }
        if (resolvedRank >= candidate.rank) break
    }
    return checkNotNull(best) { "该歌曲暂无可下载的完整音频（试听片段已拦截）" }
}

internal val NeteasePlaybackResponse.sessionExpired: Boolean get() = code == 301 || code == 401

internal fun NeteasePlaybackData.isFullDownloadFor(songId: Long): Boolean =
    songId > 0 && id == songId && code == 200 && freeTrialInfo == null && !url.isNullOrBlank()

internal fun neteaseSvipSwitchFailure(
    requested: PlaybackQuality,
    svipActive: Boolean?,
): String? = if (
    requested.requiresSvipFor(MusicSource.NETEASE) && svipActive == false
) {
    "当前账号非 SVIP，切换失败"
} else {
    null
}

/**
 * The current player deliberately negotiates NetEase Vivid as MP3. Never commit an exact Vivid
 * label when the provider omitted the codec or returned a different representation: Media3
 * preparation is asynchronous, so discovering an unsupported format afterwards would be too late
 * to keep the previous quality transaction intact.
 */
internal fun neteaseVividCodecFailure(
    resolved: PlaybackQuality,
    codec: String?,
): String? {
    if (resolved != PlaybackQuality.VIVID) return null
    val normalized = codec?.trim()?.lowercase()?.substringBefore(';').orEmpty()
    return if (normalized in setOf("mp3", "mpeg", "audio/mpeg")) {
        null
    } else {
        "网易云臻音全景声返回了当前播放器无法确认的音频格式，未更改音质"
    }
}

internal fun playbackQualityCandidatesForRequest(
    source: MusicSource,
    requested: PlaybackQuality,
    strict: Boolean,
): List<PlaybackQuality> {
    val normalized = normalizePlaybackQuality(source, requested)
    return if (strict) {
        listOf(normalized)
    } else {
        playbackQualityFallbackChain(source, normalized)
    }
}

/** Removes tiers that the current song detail conclusively says do not exist. */
internal fun playbackQualityCandidatesForSong(
    source: MusicSource,
    requested: PlaybackQuality,
    strict: Boolean,
    unavailableQualities: Set<PlaybackQuality>,
): List<PlaybackQuality> {
    val candidates = playbackQualityCandidatesForRequest(source, requested, strict)
    if (strict || unavailableQualities.isEmpty()) return candidates
    return candidates.filterNot(unavailableQualities::contains).ifEmpty { candidates.takeLast(1) }
}

internal class NeteasePlaybackPreparation(
    val song: Song,
    private val attemptedQuality: PlaybackQuality? = null,
    private val attempt: Result<NeteasePlaybackResponse>? = null,
) {
    fun responseFor(candidate: PlaybackQuality): Result<NeteasePlaybackResponse>? =
        attempt.takeIf { candidate == attemptedQuality }

    fun probeResponse(): NeteasePlaybackResponse? = attempt?.getOrNull()
}

/**
 * A full stream for the requested tier can start before the optional quality catalog is ready.
 * Uncertain results still use the inspected catalog and the ordinary candidate loop.
 */
internal suspend fun prepareNeteasePlayback(
    song: Song,
    requestedQuality: PlaybackQuality,
    strictQuality: Boolean,
    inspect: suspend (Song) -> Song,
    probe: suspend (PlaybackQuality) -> NeteasePlaybackResponse,
): NeteasePlaybackPreparation {
    if (song.hasFreshNeteaseQualityCatalog()) return NeteasePlaybackPreparation(song)
    val requested = normalizePlaybackQuality(MusicSource.NETEASE, requestedQuality)
    if (strictQuality || requested in song.unavailablePlaybackQualities.orEmpty()) {
        return NeteasePlaybackPreparation(inspect(song))
    }
    val serviceId = song.neteaseServiceId() ?: song.id
    val attempt = runCatching { probe(requested) }.onFailure { error ->
        if (error is CancellationException) throw error
    }
    val data = attempt.getOrNull()?.originalPlaybackFor(serviceId)
    val exactFullStream = data != null && !data.url.isNullOrBlank() && data.freeTrialInfo == null &&
        inferPlaybackQuality(data.level, data.br, requested) == requested &&
        neteaseVividCodecFailure(requested, data.type) == null
    return NeteasePlaybackPreparation(if (exactFullStream) song else inspect(song), requested, attempt)
}

/** LRCLIB 搜索回退必须同时匹配歌名、至少一位歌手和合理时长，避免 Live/翻唱错词。 */
internal fun pickBestLrclibLyrics(
    tracks: List<LrclibTrack>,
    title: String,
    artist: String,
    album: String,
    durationSec: Int,
): String? {
    val expectedTitle = normalizeLyricsMatchText(title.removeSuffix(".mp3"))
    val expectedArtists = artistTokens(artist)
    val expectedAlbum = normalizeLyricsMatchText(album)
    val maxDurationDelta = maxOf(8, (durationSec * 0.05).toInt())
    return tracks.asSequence()
        .filter { !it.instrumental && !it.syncedLyrics.isNullOrBlank() }
        .filter { normalizeLyricsMatchText(it.trackName) == expectedTitle }
        .filter { candidate ->
            val candidateArtists = artistTokens(candidate.artistName)
            expectedArtists.isEmpty() || candidateArtists.any(expectedArtists::contains)
        }
        .filter { durationSec <= 0 || kotlin.math.abs(it.duration.toInt() - durationSec) <= maxDurationDelta }
        .sortedWith(
            compareByDescending<LrclibTrack> {
                expectedAlbum.isNotBlank() && normalizeLyricsMatchText(it.albumName) == expectedAlbum
            }.thenBy { kotlin.math.abs(it.duration.toInt() - durationSec) },
        )
        .firstOrNull()
        ?.syncedLyrics
        ?.takeIf(String::isNotBlank)
}

private val LYRICS_AUDIO_EXT_REGEX = Regex("""\.(mp3|flac|m4a|aac|ogg|wav)$""")
private val LYRICS_PUNCT_REGEX = Regex("""[\p{P}\p{S}\s]+""")
private val LYRICS_ARTIST_SPLIT_REGEX = Regex("""\s*(?:/|、|&|,|;| feat\.? | ft\.? | featuring )\s*""", RegexOption.IGNORE_CASE)

internal fun normalizeLyricsMatchText(value: String): String = java.text.Normalizer
    .normalize(value, java.text.Normalizer.Form.NFKC)
    .lowercase()
    .replace(LYRICS_AUDIO_EXT_REGEX, "")
    .replace(LYRICS_PUNCT_REGEX, "")

private fun artistTokens(value: String): Set<String> = value
    .split(LYRICS_ARTIST_SPLIT_REGEX)
    .map(::normalizeLyricsMatchText)
    .filter(String::isNotBlank)
    .toSet()
