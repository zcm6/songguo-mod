package com.songguomusic.app.data.remote

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.cache.FavoriteSnapshotStore
import com.songguomusic.app.data.cache.MetadataReadCoordinator
import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.cache.MetadataSnapshot
import com.songguomusic.app.data.cache.isTransientMetadataFailure
import com.songguomusic.app.data.cache.PlaylistCatalogDiskCache
import com.songguomusic.app.data.cache.PlaylistSongMemoryCache
import com.songguomusic.app.data.cache.PlaylistSongDiskCache
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.neteaseEncodeTypeForLevel
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.remote.catalog.toCatalogAlbum
import com.songguomusic.app.data.remote.catalog.toCatalogArtist
import com.songguomusic.app.data.model.hasPlaybackQualityAvailability
import com.songguomusic.app.util.KeyedRequestLanes
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import java.security.MessageDigest
import java.net.URLEncoder
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.time.Instant
import java.time.LocalDate
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

internal fun List<Song>.withNeteasePlaylistTrack(songId: Long, added: Song?): List<Song> {
    if (added == null) return filterNot { it.neteaseServiceId() == songId }
    require(added.neteaseServiceId() == songId)
    return if (any { it.neteaseServiceId() == songId }) this else listOf(added) + this
}

internal val Context.neteaseAuthStore: DataStore<Preferences> by preferencesDataStore(name = "netease_auth")
internal val Context.neteaseDailyCacheStore: DataStore<Preferences> by preferencesDataStore(name = "netease_daily_cache")

private val dailySongsCacheKey = stringPreferencesKey("daily_songs_json")
private val privateRadarCacheKey = stringPreferencesKey("private_radar_json")

@Serializable
private data class CachedDailySongsPayload(
    val windowDate: String,
    val loadedAt: Long,
    val songs: List<Song>,
    val accountId: String = "",
    val detailsReady: Boolean = true,
)

@Serializable
private data class CachedPrivateRadarPayload(
    val windowDate: String,
    val loadedAt: Long,
    val playlist: RemotePlaylist? = null,
    val songs: List<Song>,
    val accountId: String = "",
)

/** Read-only display identity from the actual radar payload, not the daily-song cache. */
data class PrivateRadarPreview(
    val accountId: String,
    val windowDate: LocalDate,
    val playlist: RemotePlaylist?,
    val songs: List<Song>,
)

@Serializable
data class NeteaseSessionProfile(
    val userId: Long,
    val nickname: String,
    val avatarUrl: String = "",
    val signature: String = "",
    val vipType: Int = 0,
    /** False for sessions saved before SVIP entitlement support or after an inconclusive refresh. */
    val svipKnown: Boolean = false,
    val svipActive: Boolean = false,
    val svipExpireTime: Long = 0,
)

data class NeteaseSession(
    val profile: NeteaseSessionProfile,
    internal val cookie: String,
    internal val credentialGeneration: String? = null,
) {
    override fun toString(): String = "NeteaseSession(userId=${profile.userId})"
}

@Serializable
data class RemotePlaylist(
    val id: Long,
    val name: String,
    val coverUrl: String,
    val trackCount: Int,
    val playCount: Long,
    val creatorName: String,
    val owned: Boolean,
    val favorite: Boolean = false,
)

@Serializable
private data class NeteaseCreatePlaylistResponse(
    val code: Int = 0,
    val message: String = "",
    val msg: String = "",
    val playlist: NeteasePlaylist? = null,
)

data class QrLoginTicket(val key: String, val url: String)

sealed interface QrLoginResult {
    data object Waiting : QrLoginResult
    data object Scanned : QrLoginResult
    data object Expired : QrLoginResult
    data class Success(val profile: NeteaseSessionProfile) : QrLoginResult
    data class Failed(val message: String) : QrLoginResult
}

/** 网易云账号边界：二维码登录、Keystore 加密会话、账号歌单与歌单曲目。 */
@Singleton
class NeteaseAccountRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: MusicSourceApi,
    private val json: Json,
    private val clientProvider: dagger.Lazy<OkHttpClient>,
    private val playlistDiskCache: PlaylistSongDiskCache,
    private val playlistCatalogDiskCache: PlaylistCatalogDiskCache,
    private val favoriteSnapshotStore: FavoriteSnapshotStore,
    private val dailyHearts: com.songguomusic.app.data.prefs.DailyHeartRepository,
) {
    private val encryptedCookieKey = stringPreferencesKey("cookie_ciphertext")
    private val profileKey = stringPreferencesKey("profile_json")
    private val crypto = NeteaseSessionCrypto()
    private val cryptoClient by lazy { NeteaseCryptoClient(clientProvider.get(), json) }
    // An unconfirmed album mutation is never automatically replayed by HTTP transport.
    private val albumCollectionClient by lazy {
        NeteaseCryptoClient(clientProvider.get().newBuilder()
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .authenticator(okhttp3.Authenticator.NONE).proxyAuthenticator(okhttp3.Authenticator.NONE).build(), json,
            oneShotWrites = true)
    }
    private val xeapiClient by lazy { NeteaseXeapiClient(clientProvider.get(), json, context) }
    private val cacheRefreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val playlistCache = MutableStateFlow<List<RemotePlaylist>>(emptyList())
    val playlistCatalog = playlistCache.asStateFlow()
    private val playlistCacheLoadedAt = MutableStateFlow(0L)
    private val playlistAccountGuard = Any()
    private val playlistDiskRestoreLock = Mutex()
    @Volatile private var playlistCacheAccountId: Long? = null
    @Volatile private var playlistDiskRestoredAccountId: Long? = null
    private val playlistLoadLock = Mutex()
    private val playlistLoadRevision = AtomicLong()
    private val playlistAccountEpoch = AtomicLong()
    private var metadataSessionChanges = 0
    private val metadataSessionWriteLock = Mutex()
    private val playlistSongNetworkRevision = AtomicLong()
    private data class MetadataOwner(val accountId: Long, val epoch: Long)
    private data class PlaylistReadKey(val owner: MetadataOwner, val playlistId: Long)
    private data class ScopedRefresh(val owner: MetadataOwner, val state: MetadataRefreshState)
    private val catalogReads = MetadataReadCoordinator<MetadataOwner, List<RemotePlaylist>>(cacheRefreshScope)
    private val songReads = MetadataReadCoordinator<PlaylistReadKey, Pair<RemotePlaylist?, List<Song>>>(cacheRefreshScope)
    private val catalogRefresh = MutableStateFlow<ScopedRefresh?>(null)
    private val songRefresh = MutableStateFlow<Map<Long, ScopedRefresh>>(emptyMap())
    private data class CachedNeteaseSongs(
        val loadedAt: Long,
        val value: Pair<RemotePlaylist?, List<Song>>,
        val accountId: Long,
        val networkReadRevision: Long = 0L,
    )
    private val playlistSongsCache = PlaylistSongMemoryCache<Long, CachedNeteaseSongs> { it.value.second.size }

    /** Publishes existing cache writes; observing never starts HTTP or disk work. */
    fun observePlaylistSongs(playlistId: Long): Flow<PlaylistSongsSnapshot<RemotePlaylist?>> = combine(
        session.map { it?.profile?.userId }.distinctUntilChanged(),
        playlistSongsCache,
    ) { accountId, cached ->
        PlaylistSongsSnapshot(accountId?.toString(), cached[playlistId]?.takeIf { it.accountId == accountId }?.value)
    }.distinctUntilChanged()
    fun playlistRefreshState(playlistId: Long): Flow<MetadataRefreshState> = combine(session, songRefresh) { active, states ->
        states[playlistId]?.takeIf {
            it.owner.accountId == active?.profile?.userId && it.owner.epoch == playlistAccountEpoch.get()
        }?.state ?: MetadataRefreshState()
    }.distinctUntilChanged()
    private val playlistSongRequests = KeyedRequestLanes<Long>()
    private data class CachedCommentVoiceUrl(
        val url: String,
        val expiresAtMs: Long,
    )
    private val commentVoiceUrlCache = ConcurrentHashMap<String, CachedCommentVoiceUrl>()
    private val commentVoiceUrlResolveGate = Semaphore(COMMENT_VOICE_URL_PARALLELISM)
    private val svipRefreshLock = Mutex()
    private data class CachedNeteaseDailySongs(
        val date: LocalDate,
        val loadedAt: Long,
        val songs: List<Song>,
        val accountId: String,
        val detailsReady: Boolean = true,
    )
    private val dailyPreviewState = AccountScopedRecommendationPreview<Song>()
    val dailySongsPreview = dailyPreviewState.snapshots
    private val dailySongsCache = MutableStateFlow<CachedNeteaseDailySongs?>(null)
    private val dailySongLoadLock = Mutex()
    private val privateRadarCache = MutableStateFlow<CachedPrivateRadarPayload?>(null)
    private val privateRadarLoadLock = Mutex()
    private val favoriteIndex = NeteaseFavoriteIndex()
    val likedSongIds = favoriteIndex.likedIds
    internal val favoriteRevision = favoriteIndex.favoriteRevision
    private val likedSongsRestoreLock = Mutex()
    private val likedSongsPersistenceLock = Mutex()
    private val likedSongsLoadLock = Mutex()
    private val likedSongMutations = KeyedRequestLanes<Long>()
    private val likedSongsLoadRevision = AtomicLong()
    @Volatile
    private var likedSongsLoadedAt = 0L
    @Volatile
    private var likedSongsAccountId: Long? = null
    private data class DecodedSession(
        val encrypted: String,
        val profileJson: String,
        val value: NeteaseSession?,
    )
    private val sessionDecodeGuard = Any()
    @Volatile private var decodedSession: DecodedSession? = null
    /** 云端喜欢或歌单内容发生变化时递增，供各页面实时刷新歌单数量。 */
    val libraryRevision = MutableStateFlow(0L)

    val session: Flow<NeteaseSession?> = context.neteaseAuthStore.data.map { prefs ->
        val encrypted = prefs[encryptedCookieKey] ?: return@map null
        val profileJson = prefs[profileKey] ?: return@map null
        decodedSession?.takeIf { it.encrypted == encrypted && it.profileJson == profileJson }
            ?.let { return@map it.value }
        // Every observer still reads current DataStore state; only expensive parsing/decryption
        // is shared. Unlike replaying an initial null/session, first() remains authoritative.
        withContext(Dispatchers.IO) {
            synchronized(sessionDecodeGuard) {
                decodedSession?.takeIf { it.encrypted == encrypted && it.profileJson == profileJson }
                    ?: DecodedSession(encrypted, profileJson, runCatching {
                        NeteaseSession(
                            profile = json.decodeFromString<NeteaseSessionProfile>(profileJson),
                            cookie = crypto.decrypt(encrypted),
                            credentialGeneration = playbackCookieFingerprint(encrypted),
                        )
                    }.getOrNull()).also { decodedSession = it }
            }.value
        }
    }

    val catalogRefreshState: StateFlow<MetadataRefreshState> = combine(session, catalogRefresh) { active, refresh ->
        refresh?.takeIf {
            it.owner.accountId == active?.profile?.userId && it.owner.epoch == playlistAccountEpoch.get()
        }?.state ?: MetadataRefreshState()
    }.stateIn(cacheRefreshScope, SharingStarted.Eagerly, MetadataRefreshState())

    /** Synchronous memory-only peek for Frame 0 seeding (never touches disk or network). */
    fun peekActiveAccountId(): String? =
        decodedSession?.value?.profile?.userId?.takeIf { it > 0 }?.toString()

    fun peekCachedDailySongs(accountId: String? = peekActiveAccountId()): List<Song> {
        val activeId = accountId?.takeIf(String::isNotBlank) ?: return emptyList()
        dailySongsCache.value?.takeIf { isRecommendationCacheForAccount(it.accountId, activeId) }
            ?.songs?.takeIf { it.isNotEmpty() }?.let { return it }
        return dailyPreviewState.snapshots.value
            ?.takeIf { isRecommendationCacheForAccount(it.accountId, activeId) }
            ?.songs.orEmpty()
    }

    fun peekCachedPrivateRadarSongs(accountId: String? = peekActiveAccountId()): List<Song> {
        val activeId = accountId?.takeIf(String::isNotBlank) ?: return emptyList()
        return privateRadarCache.value
            ?.takeIf { isRecommendationCacheForAccount(it.accountId, activeId) }
            ?.songs.orEmpty()
    }

    /** An existing memory/disk radar payload may be displayed before its window refresh completes. */
    val privateRadarPreview: Flow<PrivateRadarPreview?> = combine(session, privateRadarCache) { active, cached ->
        val accountId = active?.profile?.userId?.takeIf { it > 0 }?.toString().orEmpty()
        cached?.takeIf { isRecommendationCacheForAccount(it.accountId, accountId) }?.let { payload ->
            runCatching { LocalDate.parse(payload.windowDate) }.getOrNull()?.let { window ->
                PrivateRadarPreview(payload.accountId, window, payload.playlist, payload.songs)
            }
        }
    }.distinctUntilChanged()

    /** `true`/`false` only after the VIP endpoint answered authoritatively; otherwise `null`. */
    val svipActive: StateFlow<Boolean?> = session
        .map { active ->
            active?.profile?.takeIf(NeteaseSessionProfile::svipKnown)?.svipActive
        }
        .stateIn(cacheRefreshScope, SharingStarted.Eagerly, null)

    suspend fun createQrTicket(): QrLoginTicket {
        val key = cryptoClient.createKey().unikey.takeIf { it.isNotBlank() }
            ?: error("网易云没有返回登录二维码")
        return QrLoginTicket(key, "https://music.163.com/login?codekey=$key")
    }

    suspend fun checkQrLogin(ticket: QrLoginTicket): QrLoginResult = checkQrLogin(ticket, ::saveSession)

    internal suspend fun checkQrLogin(
        ticket: QrLoginTicket,
        persist: suspend (String, NeteaseSessionProfile) -> Unit,
    ): QrLoginResult {
        val response = cryptoClient.check(ticket.key)
        val body = response.body
        return when (body.code) {
            800 -> QrLoginResult.Expired
            801 -> QrLoginResult.Waiting
            802 -> QrLoginResult.Scanned
            803 -> {
                val cookie = extractCookie(body.cookie, response.setCookies)
                if (cookie.isBlank()) return QrLoginResult.Failed("登录成功，但没有收到账号凭证")
                val fallback = body.profile?.toSessionProfile(body.account)
                    ?: NeteaseSessionProfile(
                        userId = body.account?.id ?: 0,
                        nickname = body.nickname.ifBlank { "网易云用户" },
                        avatarUrl = body.avatarUrl,
                        vipType = body.account?.vipType ?: 0,
                    )
                val baseProfile = fetchProfile(cookie) ?: fallback
                val profile = refreshProfileSvip(cookie, baseProfile)
                if (profile.userId <= 0) return QrLoginResult.Failed("登录成功，账号资料仍在同步，请重新打开登录页")
                persist(cookie, profile)
                QrLoginResult.Success(profile)
            }
            else -> QrLoginResult.Failed(body.message.ifBlank { "登录失败（${body.code}）" })
        }
    }

    suspend fun validateStoredSession(): Boolean {
        val current = session.first() ?: return false
        val profile = try {
            fetchProfile(current.cookie, current.profile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 离线或服务短暂异常时保留本机会话，只有服务明确返回无效账号时才清除。
            return true
        }
        if (profile == null) {
            clearSession()
            return false
        }
        saveSession(current.cookie, refreshProfileSvip(current.cookie, profile))
        return true
    }

    /**
     * Refreshes SVIP independently from the generic account profile.
     *
     * A network/protocol failure deliberately preserves the stored three-state value. This keeps
     * `null` unknown and never turns a valid SVIP account into a known non-SVIP account merely
     * because the membership endpoint was temporarily unavailable.
     */
    suspend fun refreshSvipStatus(): Boolean? = svipRefreshLock.withLock {
        val current = session.first() ?: return@withLock null
        val refreshed = refreshProfileSvip(current.cookie, current.profile)
        if (refreshed != current.profile) saveSession(current.cookie, refreshed)
        refreshed.takeIf(NeteaseSessionProfile::svipKnown)?.svipActive
    }

    fun cachedPlaylist(playlistId: Long): RemotePlaylist? =
        playlistCache.value.firstOrNull { it.id == playlistId }

    fun peekCachedPlaylistSongs(playlistId: Long): Pair<RemotePlaylist?, List<Song>>? {
        val accountId = synchronized(playlistAccountGuard) { playlistCacheAccountId } ?: return null
        return playlistSongsCache.get(playlistId)?.takeIf { it.accountId == accountId }?.value
    }

    private fun selectPlaylistAccount(accountId: Long?) = synchronized(playlistAccountGuard) {
        if (playlistCacheAccountId != accountId) {
            playlistAccountEpoch.incrementAndGet()
            playlistCacheAccountId = accountId
            playlistDiskRestoredAccountId = null
            playlistCache.value = emptyList()
            playlistCacheLoadedAt.value = 0L
            playlistSongsCache.value = emptyMap()
            catalogRefresh.value = null
            songRefresh.value = emptyMap()
            catalogReads.invalidate { true }
            songReads.invalidate { true }
        }
    }

    private suspend fun requireMetadataOwner(owner: MetadataOwner) {
        currentCoroutineContext().ensureActive()
        if (synchronized(playlistAccountGuard) { metadataSessionChanges > 0 } ||
            playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId ||
            session.first()?.profile?.userId != owner.accountId) throw CancellationException("Account changed")
    }

    private suspend fun metadataOwnerIsCurrent(owner: MetadataOwner): Boolean =
        synchronized(playlistAccountGuard) { metadataSessionChanges == 0 } &&
            playlistAccountEpoch.get() == owner.epoch && playlistCacheAccountId == owner.accountId &&
            session.first()?.profile?.userId == owner.accountId

    private fun publishSongRefresh(owner: MetadataOwner, playlistId: Long, state: MetadataRefreshState) {
        songRefresh.update { current ->
            if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId) return@update current
            val next = LinkedHashMap(current)
            next.remove(playlistId)
            next[playlistId] = ScopedRefresh(owner, state)
            while (next.size > 24) next.remove(next.keys.first())
            next
        }
    }

    private fun publishCatalogRefresh(owner: MetadataOwner, state: MetadataRefreshState) {
        synchronized(playlistAccountGuard) {
            if (playlistAccountEpoch.get() == owner.epoch && playlistCacheAccountId == owner.accountId) {
                catalogRefresh.value = ScopedRefresh(owner, state)
            }
        }
    }

    private fun commitMetadata(owner: MetadataOwner, replace: () -> Unit, currentRevision: () -> Boolean = { true }): Boolean =
        synchronized(playlistAccountGuard) {
            if (metadataSessionChanges > 0 || playlistAccountEpoch.get() != owner.epoch ||
                playlistCacheAccountId != owner.accountId || !currentRevision()) false
            else {
                replace()
                true
            }
        }

    private suspend fun <T> withMetadataSessionChange(changing: Boolean = true, change: suspend () -> T): T {
        if (!changing) return change()
        synchronized(playlistAccountGuard) {
            metadataSessionChanges++
            playlistAccountEpoch.incrementAndGet()
            selectPlaylistAccount(null)
        }
        try {
            return change()
        } finally {
            synchronized(playlistAccountGuard) {
                playlistAccountEpoch.incrementAndGet()
                selectPlaylistAccount(null)
                metadataSessionChanges--
            }
        }
    }

    private fun invalidatePlaylistRead(
        owner: MetadataOwner,
        playlistId: Long,
        advanceRevision: Boolean = true,
    ): Boolean = synchronized(playlistAccountGuard) {
        if (metadataSessionChanges > 0 || playlistAccountEpoch.get() != owner.epoch ||
            playlistCacheAccountId != owner.accountId) return@synchronized false
        if (advanceRevision) playlistSongRequests.invalidate(playlistId)
        songRefresh.update { it - playlistId }
        songReads.invalidate { it.owner == owner && it.playlistId == playlistId }
        true
    }

    private fun retainedCatalog(owner: MetadataOwner): MetadataSnapshot<List<RemotePlaylist>>? = synchronized(playlistAccountGuard) {
        MetadataSnapshot(playlistCache.value, playlistCacheLoadedAt.value)
            .takeIf { playlistCacheAccountId == owner.accountId && playlistAccountEpoch.get() == owner.epoch && it.isRetained() }
    }

    private fun retainedSongs(owner: MetadataOwner, playlistId: Long): CachedNeteaseSongs? =
        playlistSongsCache.get(playlistId)?.takeIf {
            it.accountId == owner.accountId && playlistAccountEpoch.get() == owner.epoch &&
                MetadataSnapshot(it.value, it.loadedAt).isRetained()
        }

    /** Hidden/preloaded library pages can paint saved catalogues without refreshing accounts. */
    suspend fun restoreCachedPlaylists() = withContext(Dispatchers.IO) {
        playlistDiskRestoreLock.withLock {
            val accountId = session.first()?.profile?.userId
            selectPlaylistAccount(accountId)
            if (accountId == null || playlistDiskRestoredAccountId == accountId ||
                playlistCacheLoadedAt.value > 0L) return@withLock
            val owner = MetadataOwner(accountId, playlistAccountEpoch.get())
            val disk = playlistCatalogDiskCache.readNeteaseSnapshot(accountId.toString())
            requireMetadataOwner(owner)
            synchronized(playlistAccountGuard) {
                if (playlistCacheAccountId == accountId && playlistAccountEpoch.get() == owner.epoch &&
                    playlistCacheLoadedAt.value == 0L) {
                    playlistDiskRestoredAccountId = accountId
                    if (disk != null) {
                        playlistCache.value = disk.value
                        playlistCacheLoadedAt.value = disk.updatedAtMs
                        catalogRefresh.value = ScopedRefresh(owner, MetadataRefreshState(
                            updatedAtMs = disk.updatedAtMs, isCached = true))
                    }
                }
            }
        }
    }

    suspend fun loadCollectionPage(artists: Boolean, offset: Int,
        expectedOwner: String? = null): com.songguomusic.app.data.model.AccountCollectionPage {
        val current = session.first() ?: error("请先登录网易云")
        check(expectedOwner == null || (expectedOwner.isNotBlank() && current.profile.userId.toString() == expectedOwner)) {
            "网易云音乐账号已变化，请重新读取"
        }
        val raw = cryptoClient.collectionPage(current.cookie, artists, offset)
        var result = parseNeteaseCollection(raw, artists, offset)
        if (expectedOwner != null) {
            val label = if (artists) "歌手" else "专辑"
            val rows = raw["data"] as? JsonArray ?: error("网易云${label}目录响应不完整")
            check(rows.all { row ->
                ((row as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.let { it > 0 } == true
            }) { "网易云${label}目录包含未识别的条目，暂时无法确认收藏状态" }
            val flags = listOf("hasMore", "more").filter(raw::containsKey)
            check(flags.all { (raw[it] as? JsonPrimitive)?.contentOrNull in setOf("true", "false", "1", "0") }) {
                "网易云${label}目录分页无法确认"
            }
            check(flags.map { (raw[it] as? JsonPrimitive)?.contentOrNull in setOf("true", "1") }.distinct().size <= 1) {
                "网易云${label}目录分页标记不一致"
            }
            val more = flags.firstOrNull()?.let { (raw[it] as? JsonPrimitive)?.contentOrNull }
            check(rows.isNotEmpty() || more !in setOf("true", "1")) { "网易云${label}目录分页不完整" }
            if (more == null) {
                val total = ((raw["count"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull())?.takeIf { it >= 0L }
                    ?: error("网易云未返回完整${label}分页依据，暂时无法确认收藏状态")
                val end = offset.toLong() + rows.size
                check(rows.isNotEmpty() || end >= total) { "网易云${label}目录分页不完整" }
                check(end <= Int.MAX_VALUE) { "网易云${label}目录分页超出支持范围" }
                result = result.copy(nextOffset = end.toInt().takeIf { end < total })
            }
        }
        check(session.first()?.profile?.userId == current.profile.userId) { "账号已变化，请刷新" }
        return result
    }

    /** The caller supplies the desired state and immutable real owner; no automatic toggle/retry. */
    internal suspend fun setAlbumCollected(albumId: Long, desired: Boolean, expectedOwner: String) {
        require(albumId > 0L && expectedOwner.isNotBlank()) { "缺少有效的专辑或账号标识" }
        val current = session.first() ?: error("请先登录网易云音乐")
        check(current.profile.userId.toString() == expectedOwner) { "网易云音乐账号已变化，请重新读取" }
        val response = albumCollectionClient.setAlbumCollected(current.cookie, albumId, desired)
        check(response.code == 200) { "网易云音乐未确认专辑收藏操作，请先重新读取收藏状态" }
        check(session.first()?.profile?.userId == current.profile.userId) { "网易云音乐账号已变化，请重新读取" }
    }

    internal suspend fun setArtistCollected(artistId: Long, desired: Boolean, expectedOwner: String) {
        require(artistId > 0L && expectedOwner.isNotBlank()) { "缺少有效的歌手或账号标识" }
        val current = session.first() ?: error("请先登录网易云音乐")
        check(current.profile.userId.toString() == expectedOwner) { "网易云音乐账号已变化，请重新读取" }
        val response = albumCollectionClient.setArtistCollected(current.cookie, artistId, desired)
        check(response.code == 200) { "网易云音乐未确认歌手收藏操作，请先重新读取收藏状态" }
        check(session.first()?.profile?.userId == current.profile.userId) { "网易云音乐账号已变化，请重新读取" }
    }

    suspend fun loadPlaylists(
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): List<RemotePlaylist> = withContext(Dispatchers.IO) {
        val requestedRevision = playlistLoadRevision.get()
        val current = session.first() ?: return@withContext emptyList()
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        restoreCachedPlaylists()
        requireMetadataOwner(owner)
        val retained = retainedCatalog(owner)
        if (!forceRefresh && retained != null) {
            val state = catalogRefresh.value?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishCatalogRefresh(owner, state.copy(updatedAtMs = retained.updatedAtMs, isCached = true))
            if (!retained.isFresh()) refreshPlaylistsInBackground()
            return@withContext retained.value
        }
        try {
            catalogReads.read(owner) {
                playlistLoadLock.withLock {
                    requireMetadataOwner(owner)
                    val previous = retainedCatalog(owner)
                    if (previous != null && (!forceRefresh && previous.isFresh() ||
                            forceRefresh && playlistLoadRevision.get() != requestedRevision)) return@withLock previous.value
                    publishCatalogRefresh(owner, MetadataRefreshState(
                        isRefreshing = true, updatedAtMs = previous?.updatedAtMs, isCached = previous != null))
                    try {
                        val rawPlaylists = mutableListOf<NeteasePlaylist>()
                        val seenIds = mutableSetOf<Long>()
                        var offset = 0
                        val pageLimit = 100
                        while (offset < 2_000) {
                            val response = api.userPlaylists(
                                uid = current.profile.userId,
                                limit = pageLimit,
                                offset = offset,
                                cookie = current.cookie,
                            )
                            if (response.code != 200) throw MetadataResponseException(response.code,
                                "网易云歌单加载失败（${response.code}）")
                            check(response.playlist.all { it.id > 0 && it.trackCount >= 0 }) { "网易云歌单目录响应不完整" }
                            var addedInPage = 0
                            response.playlist.forEach { pl ->
                                if (seenIds.add(pl.id)) {
                                    rawPlaylists += pl
                                    addedInPage++
                                }
                            }
                            if (!response.more || response.playlist.isEmpty() || addedInPage == 0) break
                            offset += response.playlist.size
                        }
                        val loaded = rawPlaylists.mapIndexed { index, playlist ->
                            val owned = playlist.creator?.userId == current.profile.userId
                            RemotePlaylist(id = playlist.id, name = playlist.name,
                                coverUrl = httpsUrl(playlist.coverImgUrl), trackCount = playlist.trackCount,
                                playCount = playlist.playCount, creatorName = playlist.creator?.nickname.orEmpty(),
                                owned = owned, favorite = index == 0 && owned)
                        }
                        requireMetadataOwner(owner)
                        val updatedAt = System.currentTimeMillis()
                        synchronized(playlistAccountGuard) {
                            if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId) {
                                throw CancellationException("Account changed")
                            }
                            playlistCache.value = loaded
                            playlistCacheLoadedAt.value = updatedAt
                            playlistLoadRevision.incrementAndGet()
                            catalogRefresh.value = ScopedRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt))
                        }
                        playlistCatalogDiskCache.writeNetease(owner.accountId.toString(), loaded, updatedAt,
                            commit = { replace -> commitMetadata(owner, replace) }) {
                            metadataOwnerIsCurrent(owner)
                        }
                        requireMetadataOwner(owner)
                        loaded
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        requireMetadataOwner(owner)
                        val fallback = retainedCatalog(owner)
                        publishCatalogRefresh(owner, MetadataRefreshState(
                            updatedAtMs = fallback?.updatedAtMs, isCached = fallback != null,
                            errorMessage = error.message ?: "歌单刷新失败"))
                        throw error
                    }
                }
            }.also { requireMetadataOwner(owner) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireMetadataOwner(owner)
            if (allowStaleOnFailure && isTransientMetadataFailure(error)) {
                retainedCatalog(owner)?.let { return@withContext it.value }
            }
            throw error
        }
    }

    /** Creates a real cloud playlist, then reconciles the in-memory and disk catalogues. */
    suspend fun createPlaylist(
        name: String,
        expectedOwner: String? = null,
        onCreated: (RemotePlaylist) -> Unit = {},
    ): List<RemotePlaylist> {
        val normalizedName = name.trim()
        require(normalizedName.isNotEmpty()) { "歌单名称不能为空" }
        val current = session.first() ?: error("请先登录网易云音乐")
        check(expectedOwner == null || current.profile.userId.toString() == expectedOwner) { "网易云账号已变化，请重新选择" }
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(owner)
        val response = cryptoClient.createPlaylist(current.cookie, normalizedName)
        if (response.code != 200) {
            error(
                response.message.ifBlank {
                    response.msg.ifBlank { "网易云歌单创建失败（${response.code}）" }
                },
            )
        }
        requireMetadataOwner(owner)
        val cloud = response.playlist?.takeIf { it.id > 0L }
            ?: error("网易云已响应创建请求，但未返回有效歌单")
        val created = RemotePlaylist(
            id = cloud.id,
            name = cloud.name.ifBlank { normalizedName },
            coverUrl = httpsUrl(cloud.coverImgUrl),
            trackCount = cloud.trackCount,
            playCount = cloud.playCount,
            creatorName = cloud.creator?.nickname.orEmpty().ifBlank { current.profile.nickname },
            owned = true,
        )

        // Preserve the server identity before refresh/disk work so adding can be retried without
        // posting another playlist creation if that later work fails.
        onCreated(created)
        requireMetadataOwner(owner)
        // The account catalogue may be eventually consistent. Keep the confirmed response in the
        // optimistic catalogue when the immediate authoritative refresh has not exposed it yet.
        val refreshed = try {
            loadPlaylists(forceRefresh = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        requireMetadataOwner(owner)
        return playlistLoadLock.withLock {
            requireMetadataOwner(owner)
            val previous = retainedCatalog(owner)
            val base = if (refreshed != null) playlistCache.value else previous?.value.orEmpty()
            val merged = if (base.any { it.id == created.id }) {
                base
            } else {
                val favoriteIndex = base.indexOfFirst(RemotePlaylist::favorite)
                if (favoriteIndex >= 0) {
                    buildList(base.size + 1) {
                        addAll(base.subList(0, favoriteIndex + 1))
                        add(created)
                        addAll(base.subList(favoriteIndex + 1, base.size))
                    }
                } else {
                    listOf(created) + base
                }
            }
            val updatedAt = if (refreshed != null) playlistCacheLoadedAt.value
                else previous?.updatedAtMs ?: (System.currentTimeMillis() - PLAYLIST_CACHE_MS)
            synchronized(playlistAccountGuard) {
                if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId) {
                    throw CancellationException("Account changed")
                }
                playlistCache.value = merged
                playlistCacheLoadedAt.value = updatedAt
                val state = catalogRefresh.value?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
                publishCatalogRefresh(owner, state.copy(updatedAtMs = updatedAt, isCached = refreshed == null))
            }
            playlistCatalogDiskCache.writeNetease(owner.accountId.toString(), merged, updatedAt,
                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
            requireMetadataOwner(owner)
            merged
        }
    }

    /** Backward-compatible owned-playlist delete; subscribed playlists require the unified action. */
    suspend fun deletePlaylist(playlistId: Long): List<RemotePlaylist> =
        removePlaylistFromLibraryInternal(playlistId, ownedOnly = true)

    /** Deletes an owned playlist or unsubscribes a collected playlist after repository validation. */
    suspend fun removePlaylistFromLibrary(playlistId: Long): List<RemotePlaylist> =
        removePlaylistFromLibraryInternal(playlistId, ownedOnly = false)

    private suspend fun removePlaylistFromLibraryInternal(
        playlistId: Long,
        ownedOnly: Boolean,
    ): List<RemotePlaylist> {
        require(playlistId > 0L) { "网易云歌单 ID 无效" }
        val current = session.first() ?: error("请先登录网易云音乐")
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(owner)

        // A library write must be authorised from an authoritative account catalogue. In
        // particular, playlist detail metadata alone cannot reliably identify the fixed liked list.
        loadPlaylists(forceRefresh = true)
        requireMetadataOwner(owner)
        return playlistLoadLock.withLock {
            requireMetadataOwner(owner)
            val target = playlistCache.value.firstOrNull { it.id == playlistId }
                ?: error("未找到该网易云歌单，请刷新后重试")
            check(!target.favorite) { "“我喜欢的音乐”是系统歌单，不能删除" }
            if (ownedOnly) check(target.owned) { "只能删除自己创建的网易云歌单" }

            val response = if (target.owned) {
                cryptoClient.deletePlaylist(current.cookie, playlistId)
            } else {
                cryptoClient.unsubscribePlaylist(current.cookie, playlistId)
            }
            if (response.code != 200) {
                val action = if (target.owned) "删除" else "取消收藏"
                error(
                    response.message.ifBlank {
                        response.msg.ifBlank { "网易云歌单${action}失败（${response.code}）" }
                    },
                )
            }

            requireMetadataOwner(owner)
            val updatedAt = System.currentTimeMillis()
            val remaining = synchronized(playlistAccountGuard) {
                if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId) {
                    throw CancellationException("Account changed")
                }
                playlistCache.value.filterNot { it.id == playlistId }.also {
                    playlistCache.value = it
                    playlistCacheLoadedAt.value = updatedAt
                    publishCatalogRefresh(owner, MetadataRefreshState(updatedAtMs = updatedAt))
                }
            }
            catalogReads.invalidate { it.accountId == current.profile.userId }
            discardCachedPlaylistSongs(owner, playlistId)
            playlistCatalogDiskCache.writeNetease(owner.accountId.toString(), remaining, updatedAt,
                commit = { replace -> commitMetadata(owner, replace) }) { metadataOwnerIsCurrent(owner) }
            requireMetadataOwner(owner)
            remaining
        }
    }

    private fun refreshPlaylistsInBackground() {
        cacheRefreshScope.launch {
            try {
                loadPlaylists(forceRefresh = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The existing catalogue and its refresh error remain observable.
            }
        }
    }

    /** Restores the last confirmed account snapshot without making any network request. */
    suspend fun restoreLikedSongs() = withContext(Dispatchers.IO) {
        likedSongsRestoreLock.withLock {
            val accountId = session.first()?.profile?.userId
            val account = favoriteIndex.selectAccount(accountId)
            if (likedSongsAccountId != accountId) {
                likedSongsAccountId = accountId
                likedSongsLoadedAt = 0L
            }
            if (accountId == null || !favoriteIndex.needsRestore(account)) return@withLock
            val snapshot = favoriteSnapshotStore.read(MusicSource.NETEASE, accountId.toString())
            if (session.first()?.profile?.userId == accountId) favoriteIndex.restore(account, snapshot)
            // Disk data is immediately usable, but does not start the network freshness TTL.
        }
    }

    /** null means there has not yet been an authoritative answer for this song. */
    fun cachedLiked(songId: Long): Boolean? = favoriteIndex.lookup(songId)

    internal fun cachedLiked(songId: Long, expectedOwner: String): Boolean? =
        expectedOwner.toLongOrNull()?.let { favoriteIndex.confirmedLiked(songId, it) }

    private suspend fun persistLikedSongs(account: NeteaseFavoriteIndex.Account) {
        val accountId = account.userId ?: return
        likedSongsPersistenceLock.withLock {
            if (session.first()?.profile?.userId != accountId) return@withLock
            favoriteIndex.snapshot(account)?.let {
                favoriteSnapshotStore.write(MusicSource.NETEASE, accountId.toString(), it)
            }
        }
    }

    suspend fun refreshLikedSongs(forceRefresh: Boolean = false): Set<Long> {
        val requestedRevision = likedSongsLoadRevision.get()
        restoreLikedSongs()
        val current = session.first() ?: return emptySet()
        val account = favoriteIndex.selectAccount(current.profile.userId)
        fun freshCache(): Set<Long>? = likedSongIds.value.takeIf {
            !forceRefresh && likedSongsAccountId == current.profile.userId &&
                favoriteIndex.isCurrent(account) &&
                likedSongsLoadedAt > 0L &&
                System.currentTimeMillis() - likedSongsLoadedAt < LIKED_SONG_CACHE_MS
        }
        freshCache()?.let { return it }
        return likedSongsLoadLock.withLock {
            freshCache()?.let { return@withLock it }
            if (forceRefresh && likedSongsAccountId == current.profile.userId &&
                favoriteIndex.isCurrent(account) && likedSongsLoadRevision.get() != requestedRevision
            ) return@withLock likedSongIds.value
            val read = favoriteIndex.beginRead(account) ?: return@withLock likedSongIds.value
            try {
                val response = api.likedSongs(current.profile.userId, current.cookie)
                if (response.code != 200) error("网易云喜欢列表加载失败（${response.code}）")
                if (session.first()?.profile?.userId == current.profile.userId &&
                    favoriteIndex.acceptRead(read, response.ids.toSet(), System.currentTimeMillis())
                ) {
                    likedSongsAccountId = current.profile.userId
                    likedSongsLoadedAt = System.currentTimeMillis()
                    likedSongsLoadRevision.incrementAndGet()
                    persistLikedSongs(account)
                }
                likedSongIds.value
            } finally {
                favoriteIndex.endRead(read)
            }
        }
    }

    suspend fun setSongLiked(
        songId: Long,
        liked: Boolean,
        song: Song? = null,
        expectedOwner: String? = null,
    ) {
        setSongLikedConfirmed(songId, liked, song, expectedOwner)
    }

    internal suspend fun setSongLikedConfirmed(
        songId: Long,
        liked: Boolean,
        song: Song? = null,
        expectedOwner: String? = null,
    ): Boolean {
        require(songId > 0 && (song == null || song.neteaseServiceId() == songId)) { "网易云歌曲标识无效" }
        restoreLikedSongs()
        val current = session.first() ?: error("请先登录网易云音乐")
        check(expectedOwner == null || current.profile.userId.toString() == expectedOwner) {
            "网易云账号已变化，批量操作已停止"
        }
        selectPlaylistAccount(current.profile.userId)
        val metadataOwner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(metadataOwner)
        val account = favoriteIndex.selectAccount(current.profile.userId)
        return likedSongMutations.withLock(songId) {
            if (session.first()?.profile?.userId != current.profile.userId) return@withLock false
            val wasKnownLiked = favoriteIndex.lookup(songId)
            val mutation = favoriteIndex.beginMutation(account, songId, liked) ?: return@withLock false
            try {
                val response = cryptoClient.setSongLiked(current.cookie, songId, liked)
                if (response.code != 200) {
                    error(response.message.ifBlank { response.msg.ifBlank { "网易云收藏操作失败（${response.code}）" } })
                }
            } catch (error: Throwable) {
                favoriteIndex.finishMutation(mutation, success = false, System.currentTimeMillis())
                throw error
            }
            if (session.first()?.profile?.userId != current.profile.userId ||
                !favoriteIndex.finishMutation(mutation, success = true, System.currentTimeMillis())
            ) return@withLock false
            if (!liked || wasKnownLiked != true) {
                dailyHearts.recordConfirmed("NETEASE", current.profile.userId.toString(), songId.toString(), liked)
            }
            persistLikedSongs(account)
            if (!favoriteIndex.isCurrent(account)) return@withLock false
            playlistCache.value.firstOrNull(RemotePlaylist::favorite)?.let { playlist ->
                val cached = playlistSongsCache.get(playlist.id)
                if (cached != null && (!liked || song != null)) {
                    updateCachedPlaylistSongs(metadataOwner, playlist.id) { rows ->
                        rows.withNeteasePlaylistTrack(songId, song.takeIf { liked })
                    }
                } else {
                    discardCachedPlaylistSongs(metadataOwner, playlist.id)
                }
            }
            libraryRevision.value += 1
            favoriteIndex.isCurrent(account)
        }
    }

    suspend fun addSongToPlaylist(
        playlistId: Long,
        songId: Long,
        song: Song? = null,
        expectedOwner: String? = null,
    ) {
        addSongToPlaylistConfirmed(playlistId, songId, song, expectedOwner)
    }

    internal suspend fun addSongToPlaylistConfirmed(
        playlistId: Long,
        songId: Long,
        song: Song? = null,
        expectedOwner: String? = null,
    ): Boolean = manipulatePlaylist(playlistId, songId, "add", song, expectedOwner)

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long, expectedOwner: String? = null) {
        manipulatePlaylist(playlistId, songId, "del", null, expectedOwner)
    }

    private suspend fun manipulatePlaylist(
        playlistId: Long,
        songId: Long,
        operation: String,
        song: Song?,
        expectedOwner: String?,
    ): Boolean {
        require(songId > 0 && (song == null || song.neteaseServiceId() == songId)) { "网易云歌曲标识无效" }
        if (cachedPlaylist(playlistId)?.favorite == true) {
            // The same confirmed index backs both the heart button and the system favorite list.
            return setSongLikedConfirmed(songId, liked = operation != "del", song = song, expectedOwner = expectedOwner)
        }
        val current = session.first() ?: error("请先登录网易云音乐")
        selectPlaylistAccount(current.profile.userId)
        val metadataOwner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(metadataOwner)
        check(expectedOwner == null || current.profile.userId.toString() == expectedOwner) {
            "网易云账号已变化，批量操作已停止"
        }
        val response = cryptoClient.manipulatePlaylistTracks(current.cookie, operation, playlistId, songId)
        if (response.code != 200) {
            error(response.message.ifBlank { response.msg.ifBlank { "网易云歌单操作失败（${response.code}）" } })
        }
        requireMetadataOwner(metadataOwner)
        val cached = playlistSongsCache.get(playlistId)
        if (cached != null && (operation == "del" || song != null)) {
            updateCachedPlaylistSongs(metadataOwner, playlistId) { rows ->
                rows.withNeteasePlaylistTrack(songId, song.takeUnless { operation == "del" })
            }
        } else {
            discardCachedPlaylistSongs(metadataOwner, playlistId)
        }
        libraryRevision.value += 1
        return true
    }

    private suspend fun discardCachedPlaylistSongs(owner: MetadataOwner, playlistId: Long) {
        if (!invalidatePlaylistRead(owner, playlistId)) return
        playlistSongRequests.withLock(playlistId) {
            if (!metadataOwnerIsCurrent(owner)) return@withLock
            val discarded = commitMetadata(owner, { playlistSongsCache.update { it - playlistId } })
            if (!discarded) return@withLock
            playlistDiskCache.remove(MusicSource.NETEASE, owner.accountId.toString(), playlistId.toString())
        }
    }

    private suspend fun updateCachedPlaylistSongs(
        owner: MetadataOwner,
        playlistId: Long,
        transform: (List<Song>) -> List<Song>,
    ) {
        if (!invalidatePlaylistRead(owner, playlistId, advanceRevision = false)) return
        val accountId = owner.accountId
        playlistSongRequests.withLane(playlistId) { lane ->
            lane.mutex.withLock {
                if (!metadataOwnerIsCurrent(owner)) return@withLock
                val revision = lane.revision.incrementAndGet()
                val cached = retainedSongs(owner, playlistId)
                val disk = if (cached == null) playlistDiskCache.readSnapshot(MusicSource.NETEASE, accountId.toString(), playlistId.toString()) else null
                val currentSongs = cached?.value?.second ?: disk?.value?.songs ?: return@withLock
                val baseMeta = cached?.value?.first ?: disk?.value?.neteaseMeta ?: cachedPlaylist(playlistId)
                val updatedSongs = transform(currentSongs)
                val updatedMeta = baseMeta?.copy(trackCount = updatedSongs.size,
                    coverUrl = updatedSongs.firstOrNull()?.remoteArtworkUrl?.takeIf(String::isNotBlank) ?: baseMeta.coverUrl)
                if (!metadataOwnerIsCurrent(owner)) return@withLock
                val updatedAt = System.currentTimeMillis()
                val committed = commitMetadata(owner, {
                    playlistSongsCache.update { it + (playlistId to CachedNeteaseSongs(updatedAt, updatedMeta to updatedSongs, accountId)) }
                    updatedMeta?.let { meta -> playlistCache.update { all -> all.map { if (it.id == playlistId) meta else it } } }
                    publishSongRefresh(owner, playlistId, MetadataRefreshState(updatedAtMs = updatedAt))
                }) { lane.revision.get() == revision }
                if (!committed) return@withLock
                playlistDiskCache.write(MusicSource.NETEASE, accountId.toString(), playlistId.toString(), updatedSongs, updatedAt, neteaseMeta = updatedMeta,
                    commit = { replace -> commitMetadata(owner, replace) { lane.revision.get() == revision } }) {
                    metadataOwnerIsCurrent(owner) && lane.revision.get() == revision
                }
            }
        }
    }

    suspend fun loadPlaylistSongs(
        playlistId: Long,
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
        expectedOwner: String? = null,
    ): Pair<RemotePlaylist?, List<Song>> = withContext(Dispatchers.IO) {
        val requestedNetworkRevision = playlistSongNetworkRevision.get()
        require(playlistId > 0L) { "网易云歌单 ID 无效" }
        val current = session.first() ?: error("请先登录网易云音乐")
        check(expectedOwner == null || current.profile.userId.toString() == expectedOwner) { "网易云账号已变化，请重新读取" }
        selectPlaylistAccount(current.profile.userId)
        val owner = MetadataOwner(current.profile.userId, playlistAccountEpoch.get())
        requireMetadataOwner(owner)
        restoreLikedSongs()
        requireMetadataOwner(owner)
        val favoriteAccount = favoriteIndex.selectAccount(current.profile.userId)
        var cached = retainedSongs(owner, playlistId)
        if (cached == null) {
            cached = playlistSongRequests.withLane(playlistId) { lane ->
                lane.mutex.withLock {
                    requireMetadataOwner(owner)
                    retainedSongs(owner, playlistId)?.let { return@withLock it }
                    val revision = lane.revision.get()
                    val favoriteRead = favoriteIndex.beginRead(favoriteAccount)
                    try {
                        val disk = playlistDiskCache.readSnapshot(
                            MusicSource.NETEASE, owner.accountId.toString(), playlistId.toString(),
                        ) ?: return@withLock null
                        requireMetadataOwner(owner)
                        val cachedMeta = disk.value.neteaseMeta ?: cachedPlaylist(playlistId)
                        val restored = CachedNeteaseSongs(disk.updatedAtMs, cachedMeta to disk.value.songs, owner.accountId)
                        val committed = commitMetadata(owner, {
                            playlistSongsCache.update { it + (playlistId to restored) }
                            publishSongRefresh(owner, playlistId, MetadataRefreshState(updatedAtMs = disk.updatedAtMs, isCached = true))
                        }) { lane.revision.get() == revision }
                        if (!committed) throw CancellationException("Playlist changed")
                        if (cachedMeta?.favorite == true && favoriteRead != null && favoriteIndex.isCurrent(favoriteAccount)) {
                            // A cached playable list contributes positive evidence only.
                            favoriteIndex.mergeKnownLikes(favoriteRead, disk.value.songs.mapNotNullTo(mutableSetOf(), Song::neteaseServiceId),
                                fromDisk = true, nowMs = System.currentTimeMillis())
                        }
                        restored
                    } finally {
                        favoriteRead?.let(favoriteIndex::endRead)
                    }
                }
            }
        }
        requireMetadataOwner(owner)
        if (!forceRefresh && cached != null) {
            val state = songRefresh.value[playlistId]?.takeIf { it.owner == owner }?.state ?: MetadataRefreshState()
            publishSongRefresh(owner, playlistId, state.copy(updatedAtMs = cached.loadedAt, isCached = true))
            if (!MetadataSnapshot(cached.value, cached.loadedAt).isFresh()) {
                cacheRefreshScope.launch {
                    try {
                        loadPlaylistSongs(playlistId, forceRefresh = true)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Keep the retained value and publish the refresh error separately.
                    }
                }
            }
            return@withContext cached.value
        }
        try {
            songReads.read(PlaylistReadKey(owner, playlistId)) {
                // The coordinator's worker can outlive the caller awaiting it.
                playlistSongRequests.withLane(playlistId) { lane ->
                    lane.mutex.withLock {
                        requireMetadataOwner(owner)
                        val loadRevision = lane.revision
                        val requestedRevision = loadRevision.get()
                        val previous = retainedSongs(owner, playlistId)
                        if (previous != null && (!forceRefresh && MetadataSnapshot(previous.value, previous.loadedAt).isFresh() ||
                                forceRefresh && previous.networkReadRevision > requestedNetworkRevision)) return@withLock previous.value
                        publishSongRefresh(owner, playlistId, MetadataRefreshState(isRefreshing = true,
                            updatedAtMs = previous?.loadedAt, isCached = previous != null))
                        val favoriteRead = favoriteIndex.beginRead(favoriteAccount)
                        try {
                            val detail = api.playlistDetail(playlistId, cookie = current.cookie)
                            if (detail.code != 200) throw MetadataResponseException(detail.code,
                                "网易云歌单歌曲加载失败（${detail.code}）")
                            val playlist = detail.playlist ?: error("网易云未返回完整歌单资料")
                            check(playlist.id == playlistId) { "网易云返回了其他歌单" }
                            val ids = playlist.trackIds.map { it.id }.filter { it > 0 }
                            val tracksById = LinkedHashMap<Long, NeteaseTrack>()
                            val privilegesById = LinkedHashMap<Long, NeteasePrivilege>()
                            playlist.tracks.forEach { tracksById[it.id] = it }
                            detail.privileges.forEach { privilegesById[it.id] = it }
                            playlist.tracks.mapNotNull(NeteaseTrack::privilege).forEach { privilegesById[it.id] = it }
                            val detailGate = Semaphore(3)
                            val detailResponses = coroutineScope {
                                ids.filterNot(tracksById::containsKey).distinct().chunked(200).map { batch ->
                                    async {
                                        detailGate.withPermit {
                                            val c = batch.joinToString(prefix = "[", postfix = "]") { "{\"id\":$it}" }
                                            api.songDetails(c, current.cookie)
                                        }
                                    }
                                }.awaitAll()
                            }
                            detailResponses.forEach { response ->
                                if (response.code != 200) throw MetadataResponseException(response.code,
                                    "网易云歌曲资料加载失败（${response.code}）")
                                response.songs.forEach { tracksById[it.id] = it }
                                response.privileges.forEach { privilegesById[it.id] = it }
                            }
                            val orderedTracks = if (ids.isEmpty()) playlist.tracks else ids.mapNotNull(tracksById::get)
                            requireMetadataOwner(owner)
                            if (!favoriteIndex.isCurrent(favoriteAccount) || loadRevision.get() != requestedRevision) {
                                throw CancellationException("Playlist changed")
                            }
                            val meta = RemotePlaylist(
                                id = playlist.id,
                                name = playlist.name,
                                coverUrl = httpsUrl(playlist.coverImgUrl),
                                trackCount = orderedTracks.size,
                                playCount = playlist.playCount,
                                creatorName = playlist.creator?.nickname.orEmpty(),
                                owned = playlist.creator?.userId == current.profile.userId,
                                favorite = cachedPlaylist(playlistId)?.favorite == true,
                            )
                            val result = meta to orderedTracks.map { it.toSong(privilegesById[it.id]) }
                            if (meta.favorite && favoriteRead != null &&
                                favoriteIndex.mergeKnownLikes(favoriteRead, result.second.mapNotNullTo(mutableSetOf(), Song::neteaseServiceId),
                                    fromDisk = false, nowMs = System.currentTimeMillis())) persistLikedSongs(favoriteAccount)
                            requireMetadataOwner(owner)
                            val updatedAt = System.currentTimeMillis()
                            val committedRevision = synchronized(playlistAccountGuard) {
                                if (playlistAccountEpoch.get() != owner.epoch || playlistCacheAccountId != owner.accountId ||
                                    loadRevision.get() != requestedRevision) throw CancellationException("Playlist changed")
                                playlistCache.update { all ->
                                    if (all.none { it.id == playlistId }) all
                                    else all.map { if (it.id == playlistId) meta else it }
                                }
                                playlistSongsCache.update { it + (playlistId to CachedNeteaseSongs(updatedAt, result,
                                    owner.accountId, playlistSongNetworkRevision.incrementAndGet())) }
                                publishSongRefresh(owner, playlistId, MetadataRefreshState(updatedAtMs = updatedAt))
                                loadRevision.incrementAndGet()
                            }
                            playlistDiskCache.write(MusicSource.NETEASE, owner.accountId.toString(), playlistId.toString(),
                                result.second, updatedAt, neteaseMeta = result.first,
                                commit = { replace -> commitMetadata(owner, replace) { loadRevision.get() == committedRevision } }) {
                                metadataOwnerIsCurrent(owner) && loadRevision.get() == committedRevision
                            }
                            requireMetadataOwner(owner)
                            result
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            requireMetadataOwner(owner)
                            val fallback = retainedSongs(owner, playlistId)
                            publishSongRefresh(owner, playlistId, MetadataRefreshState(updatedAtMs = fallback?.loadedAt,
                                isCached = fallback != null, errorMessage = error.message ?: "歌单歌曲刷新失败"))
                            throw error
                        } finally {
                            favoriteRead?.let(favoriteIndex::endRead)
                        }
                    }
                }
            }.also { requireMetadataOwner(owner) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            requireMetadataOwner(owner)
            if (allowStaleOnFailure && isTransientMetadataFailure(error)) {
                retainedSongs(owner, playlistId)?.let { return@withContext it.value }
            }
            throw error
        }
    }

    private fun parseWindowDate(value: String): LocalDate? = runCatching { LocalDate.parse(value) }.getOrNull()

    private fun sanitizeDailySong(song: Song): Song = song.copy(remoteStreamUrl = null)

    private suspend fun readDailySongsFromDisk(accountId: String): CachedNeteaseDailySongs? = withContext(Dispatchers.IO) {
        val payload = runCatching {
            context.neteaseDailyCacheStore.data
                .first()[dailySongsCacheKey]
                ?.let { json.decodeFromString<CachedDailySongsPayload>(it) }
        }.getOrElse { if (it is CancellationException) throw it else null }
        payload?.takeIf { isRecommendationCacheForAccount(it.accountId, accountId) }
            ?.windowDate?.let { parseWindowDate(it) }?.let { date ->
            CachedNeteaseDailySongs(date, payload.loadedAt, payload.songs, accountId, payload.detailsReady)
        }
    }

    private suspend fun writeDailySongsToDisk(cache: CachedNeteaseDailySongs) {
        val payload = CachedDailySongsPayload(
            windowDate = cache.date.toString(),
            loadedAt = cache.loadedAt,
            songs = cache.songs.map(::sanitizeDailySong),
            accountId = cache.accountId,
            detailsReady = cache.detailsReady,
        )
        try {
            if (session.first()?.profile?.userId?.toString() != cache.accountId) return
            context.neteaseDailyCacheStore.edit { prefs ->
                if (dailySongsCache.value == cache && dailyPreviewState.snapshots.value?.accountId == cache.accountId) {
                    prefs[dailySongsCacheKey] = json.encodeToString(payload)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Display caching must not skip the real song-detail/quality validation below.
        }
    }

    private suspend fun readRadarFromDisk(accountId: String): CachedPrivateRadarPayload? = withContext(Dispatchers.IO) {
        runCatching {
            context.neteaseDailyCacheStore.data
                .first()[privateRadarCacheKey]
                ?.let { json.decodeFromString<CachedPrivateRadarPayload>(it) }
                ?.takeIf { payload ->
                    isRecommendationCacheForAccount(payload.accountId, accountId) && payload.songs.isNotEmpty()
                }
        }.getOrElse { if (it is CancellationException) throw it else null }
    }

    /** Fast local-only restore for cold-start Home display; never blocks on network. */
    internal suspend fun restorePrivateRadarDiskCache(accountId: String): PrivateRadarPreview? {
        if (accountId.isBlank()) return null
        val cached = privateRadarCache.value?.takeIf { isRecommendationCacheForAccount(it.accountId, accountId) }
            ?: readRadarFromDisk(accountId)?.also { disk ->
                if (session.first()?.profile?.userId?.toString() == accountId &&
                    privateRadarCache.value?.accountId != accountId
                ) {
                    privateRadarCache.value = disk
                }
            }
            ?: return null
        val window = parseWindowDate(cached.windowDate) ?: return null
        return PrivateRadarPreview(cached.accountId, window, cached.playlist, cached.songs)
    }

    private suspend fun writeRadarToDisk(payload: CachedPrivateRadarPayload) {
        if (session.first()?.profile?.userId?.toString() != payload.accountId) return
        context.neteaseDailyCacheStore.edit { prefs ->
            if (privateRadarCache.value == payload) prefs[privateRadarCacheKey] = json.encodeToString(payload)
        }
    }

    /** 只请求日推歌曲，首页和日推页不再附带加载推荐歌单。 */
    suspend fun loadDailySongs(
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = true,
    ): List<Song> = withContext(Dispatchers.IO) {
        val current = session.first() ?: run {
            dailyPreviewState.clear()
            dailySongsCache.value = null
            return@withContext emptyList()
        }
        val accountId = current.profile.userId.toString()
        val token = dailyPreviewState.bind(accountId)
        val today = NeteaseRecommendationRefresh.dailyWindowDate()
        val requestedAt = System.currentTimeMillis()
        fun freshCache(): List<Song>? = dailySongsCache.value?.takeIf { cached ->
            !forceRefresh && cached.accountId == accountId && cached.date == today &&
                cached.detailsReady && cached.songs.all { it.hasPlaybackQualityAvailability }
        }?.songs
        fun publish(cache: CachedNeteaseDailySongs) {
            dailyPreviewState.publish(token, cache.date, cache.songs,
                cache.detailsReady && cache.songs.all { it.hasPlaybackQualityAvailability })
        }
        freshCache()?.let { songs ->
            dailyPreviewState.publish(token, today, songs, qualityReady = true)
            return@withContext songs
        }
        dailySongLoadLock.withLock {
            if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) {
                return@withLock emptyList()
            }
            if (dailySongsCache.value?.accountId != accountId) dailySongsCache.value = null
            if (dailySongsCache.value == null) dailySongsCache.value = readDailySongsFromDisk(accountId)
            dailySongsCache.value?.let(::publish)
            freshCache()?.let { return@withLock it }
            if (forceRefresh) dailySongsCache.value?.takeIf { it.date == today && it.loadedAt >= requestedAt && it.detailsReady }
                ?.songs?.let { return@withLock it }
            try {
                // The daily request establishes the recommendation set once per 06:00 window.
                // Incomplete quality metadata is retried separately, never by changing that set.
                val reusable = dailySongsCache.value?.takeIf { !forceRefresh && it.date == today }
                val basic = reusable ?: run {
                    val response = api.dailyRecommendedSongs(cookie = current.cookie)
                    if (response.code != 200) throw MetadataResponseException(response.code,
                        response.message.ifBlank { "网易云每日推荐歌曲加载失败（${response.code}）" })
                    val songs = response.data?.dailySongs.orEmpty().map { it.toSong(it.privilege).copy(remoteStreamUrl = null) }
                    CachedNeteaseDailySongs(today, System.currentTimeMillis(), songs, accountId, detailsReady = false)
                }
                currentCoroutineContext().ensureActive()
                if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) return@withLock emptyList()
                dailySongsCache.value = basic
                publish(basic)
                // This small projection is available to Home before songDetails starts.
                writeDailySongsToDisk(basic)
                val detailResponse = basic.songs.takeIf { it.isNotEmpty() }?.let { tracks ->
                    val idsJson = tracks.joinToString(prefix = "[", postfix = "]") { "{\"id\":${it.id}}" }
                    runCatching { api.songDetails(idsJson, current.cookie) }
                        .getOrElse { if (!isTransientMetadataFailure(it)) throw it else null }
                        ?.also { details ->
                            if (details.code != 200) throw MetadataResponseException(details.code,
                                "网易云歌曲资料加载失败（${details.code}）")
                        }
                }
                val detailsById = detailResponse?.songs.orEmpty().associateBy(NeteaseTrack::id)
                val privilegesById = detailResponse?.privileges.orEmpty().associateBy(NeteasePrivilege::id)
                val enriched = basic.songs.map { daily ->
                    detailsById[daily.id]?.let { track ->
                        track.toSong(privilegesById[track.id]).copy(remoteStreamUrl = null)
                    } ?: daily
                }
                currentCoroutineContext().ensureActive()
                if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) return@withLock emptyList()
                val cache = basic.copy(songs = enriched, detailsReady = basic.songs.isEmpty() || detailResponse != null)
                dailySongsCache.value = cache
                publish(cache)
                writeDailySongsToDisk(cache)
                enriched
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) return@withLock emptyList()
                if (!allowStaleOnFailure || !isTransientMetadataFailure(error)) throw error
                dailySongsCache.value?.takeIf { it.accountId == accountId && it.songs.isNotEmpty() }?.songs
                    ?: throw error
            }
        }
    }

    /** 使用当前登录 Cookie 读取网易云客户端的“私人雷达”共享歌单。 */
    suspend fun loadPrivateRadar(
        forceRefresh: Boolean = false,
        allowStaleOnFailure: Boolean = !forceRefresh,
    ): Pair<RemotePlaylist?, List<Song>> {
        val current = session.first() ?: return (null to emptyList<Song>()).also { privateRadarCache.value = null }
        val accountId = current.profile.userId.toString()
        val token = dailyPreviewState.bind(accountId)
        val requestedAt = System.currentTimeMillis()
        val cacheAtRequest = privateRadarCache.value

        fun reusableCache(): CachedPrivateRadarPayload? = privateRadarCache.value?.takeIf {
            it.accountId == accountId && NeteaseRecommendationRefresh.isRadarCacheFresh(it.windowDate, it.loadedAt) &&
                it.songs.all { song -> song.hasPlaybackQualityAvailability } &&
                (!forceRefresh || it !== cacheAtRequest && it.loadedAt >= requestedAt)
        }
        reusableCache()?.let { return it.playlist to it.songs }
        return privateRadarLoadLock.withLock {
            if (!dailyPreviewState.isCurrent(token)) return@withLock null to emptyList()
            if (privateRadarCache.value?.accountId != accountId) privateRadarCache.value = null
            reusableCache()?.let { return@withLock (it.playlist to it.songs) }
            if (privateRadarCache.value == null) {
                val disk = readRadarFromDisk(accountId)
                if (!dailyPreviewState.isCurrent(token)) return@withLock null to emptyList()
                privateRadarCache.value = disk
                if (!forceRefresh) reusableCache()?.let { return@withLock (it.playlist to it.songs) }
            }
            if (session.first()?.profile?.userId != current.profile.userId) return@withLock null to emptyList()
            // A request started before the boundary still belongs to the prior window.
            val windowDate = NeteaseRecommendationRefresh.dailyWindowDate(Instant.ofEpochMilli(System.currentTimeMillis()))
            val (playlist, songs) = try {
                loadPlaylistSongs(playlistId = PRIVATE_RADAR_PLAYLIST_ID, forceRefresh = true)
            } catch (error: Exception) {
                if (forceRefresh || !allowStaleOnFailure || !isTransientMetadataFailure(error)) throw error
                currentCoroutineContext().ensureActive()
                if (!dailyPreviewState.isCurrent(token)) return@withLock null to emptyList()
                return@withLock privateRadarCache.value?.takeIf { it.accountId == accountId }
                    ?.let { it.playlist to it.songs } ?: (null to emptyList())
            }
            currentCoroutineContext().ensureActive()
            if (!dailyPreviewState.isCurrent(token) || session.first()?.profile?.userId != current.profile.userId) return@withLock null to emptyList()
            val payload = CachedPrivateRadarPayload(
                windowDate = windowDate.toString(),
                loadedAt = System.currentTimeMillis(),
                playlist = playlist,
                songs = songs.map(::sanitizeDailySong),
                accountId = accountId,
            )
            privateRadarCache.value = payload
            cacheRefreshScope.launch { writeRadarToDisk(payload) }
            return@withLock (playlist to payload.songs)
        }
    }

    suspend fun cookieOrNull(): String? = session.first()?.cookie

    /** Read-only membership lookup for a playback-only account, without saving a login session. */
    internal suspend fun playbackAccountSvip(cookie: String, userId: Long): Boolean? = try {
        cryptoClient.vipInfo(cookie, userId).svipActiveOrNull()
    } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        null
    }

    /** Reads one page from NetEase's current resource-comment endpoint. Public comments can be
     * browsed anonymously; the account cookie is still included when available so `liked` state is
     * accurate for the signed-in user. */
    suspend fun loadSongComments(
        songId: Long,
        sort: NeteaseCommentSort,
        pageNumber: Int,
        pageSize: Int = 20,
        cursor: String? = null,
    ): NeteaseCommentPage {
        require(songId > 0L) { "无效的网易云歌曲 ID" }
        val safePage = pageNumber.coerceAtLeast(1)
        val safeSize = pageSize.coerceIn(10, 50)
        val sessionCookie = session.first()?.cookie
        val raw = cryptoClient.loadSongComments(
            sessionCookie = sessionCookie,
            songId = songId,
            sort = sort,
            pageNumber = safePage,
            pageSize = safeSize,
            cursor = neteaseCommentCursor(sort, safePage, safeSize, cursor),
        )
        // Return text immediately. Voice NOS keys are resolved separately so a slow attachment
        // service can never hold the visible comment page hostage.
        return parseNeteaseCommentPage(raw, json).requireServerSort(sort)
    }

    /**
     * Reads one page of replies beneath a song comment. NetEase calls this a floor-comment page
     * and paginates it with the response `time` value rather than an offset.
     */
    suspend fun loadSongCommentReplies(
        songId: Long,
        parentCommentId: Long,
        pageSize: Int = 20,
        cursor: String? = null,
        time: Long? = null,
    ): NeteaseCommentReplyPage {
        require(songId > 0L) { "无效的网易云歌曲 ID" }
        require(parentCommentId > 0L) { "无效的网易云评论 ID" }
        val safeSize = pageSize.coerceIn(10, 50)
        val raw = cryptoClient.loadSongCommentReplies(
            sessionCookie = session.first()?.cookie,
            songId = songId,
            parentCommentId = parentCommentId,
            pageSize = safeSize,
            cursor = cursor,
            time = time,
        )
        return parseNeteaseCommentReplyPage(
            raw = raw,
            parentCommentId = parentCommentId,
            json = json,
        )
    }

    suspend fun resolveSongCommentVoiceUrls(page: NeteaseCommentPage): NeteaseCommentPage =
        resolveCommentVoiceUrls(page, session.first()?.cookie)

    /**
     * NetEase comment payloads expose only a short-lived internal NOS key for most voice comments.
     * Resolve those keys independently so one unavailable voice attachment never fails the comment
     * page itself. The official client keeps the resulting URL for roughly two hours.
     */
    private suspend fun resolveCommentVoiceUrls(
        page: NeteaseCommentPage,
        sessionCookie: String?,
    ): NeteaseCommentPage {
        val nosKeys = page.comments.mapNotNull { comment ->
            comment.voice?.takeIf { it.url.isNullOrBlank() }?.nosKey?.takeIf(String::isNotBlank)
        }.distinct()
        if (nosKeys.isEmpty()) return page

        val resolved = coroutineScope {
            nosKeys.map { nosKey ->
                async {
                    cachedCommentVoiceUrl(nosKey)?.let { return@async nosKey to it }
                    commentVoiceUrlResolveGate.withPermit {
                        // Re-check after waiting for the gate in case a concurrent page populated it.
                        cachedCommentVoiceUrl(nosKey) ?: runCatching {
                            cryptoClient.resolveCommentVoiceUrl(sessionCookie, nosKey)
                        }.getOrNull()?.takeIf(String::isNotBlank)?.also { url ->
                            cacheCommentVoiceUrl(nosKey, url)
                        }
                    }?.let { nosKey to it }
                }
            }.awaitAll().filterNotNull().toMap()
        }
        return page.withResolvedVoiceUrls(resolved)
    }

    private fun cachedCommentVoiceUrl(nosKey: String): String? {
        val cached = commentVoiceUrlCache[nosKey] ?: return null
        if (cached.expiresAtMs > System.currentTimeMillis()) return cached.url
        commentVoiceUrlCache.remove(nosKey, cached)
        return null
    }

    private fun cacheCommentVoiceUrl(nosKey: String, url: String) {
        val now = System.currentTimeMillis()
        commentVoiceUrlCache.entries.removeIf { it.value.expiresAtMs <= now }
        commentVoiceUrlCache[nosKey] = CachedCommentVoiceUrl(
            url = url,
            expiresAtMs = now + COMMENT_VOICE_URL_CACHE_MS,
        )
        // Voice URLs are disposable two-hour attachments. Keep the cache bounded even during a
        // very long browsing session; removing arbitrary oldest-expiry entries is sufficient here.
        val overflow = commentVoiceUrlCache.size - COMMENT_VOICE_URL_CACHE_MAX_ENTRIES
        if (overflow > 0) {
            commentVoiceUrlCache.entries
                .sortedBy { it.value.expiresAtMs }
                .take(overflow)
                .forEach { entry -> commentVoiceUrlCache.remove(entry.key, entry.value) }
        }
    }

    suspend fun sendSongComment(
        songId: Long,
        content: String,
        replyToCommentId: Long? = null,
    ) {
        val current = session.first() ?: error("请先登录网易云音乐")
        val normalized = content.trim()
        require(normalized.isNotEmpty()) { "评论内容不能为空" }
        require(normalized.length <= 280) { "评论最多 280 个字" }
        replyToCommentId?.let { require(it > 0L) { "无效的网易云评论 ID" } }
        val response = cryptoClient.sendSongComment(
            cookie = current.cookie,
            songId = songId,
            content = normalized,
            replyToCommentId = replyToCommentId,
        )
        if (response.code != 200) {
            error(response.message.ifBlank {
                response.msg.ifBlank { "网易云评论发送失败（${response.code}）" }
            })
        }
    }

    suspend fun setSongCommentLiked(songId: Long, commentId: Long, liked: Boolean) {
        val current = session.first() ?: error("请先登录网易云音乐")
        val response = cryptoClient.setSongCommentLiked(
            cookie = current.cookie,
            songId = songId,
            commentId = commentId,
            liked = liked,
        )
        if (response.code != 200) {
            error(response.message.ifBlank {
                response.msg.ifBlank { "网易云评论点赞失败（${response.code}）" }
            })
        }
    }

    /** Reuses the same short-lived device registration as playback without accessing a song or account. */
    internal suspend fun warmPlaybackTransport() = xeapiClient.warmPlaybackTransport()

    /**
     * Uses Android XEAPI on API 33+ and falls back cleanly to encrypted Android EAPI (AES/ECB)
     * on Android 8–12 (API 26–32) or whenever XEAPI hits a transient error.
     */
    suspend fun playbackUrlV1(
        ids: String,
        level: String,
        immerseType: String? = null,
        cookie: String? = null,
    ): NeteasePlaybackResponse? {
        val resolvedCookie = cookie ?: cookieOrNull()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            try {
                return xeapiClient.playbackUrl(ids, level, immerseType, resolvedCookie)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Fall through to encrypted Android EAPI below before dropping to bare HTTP.
            }
        }
        return runCatching {
            eapiUrl(ids, level, neteaseEncodeTypeForLevel(level), immerseType, resolvedCookie)
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    suspend fun clearSession(): Unit = metadataSessionWriteLock.withLock {
        withMetadataSessionChange<Unit> {
            val accountId = session.first()?.profile?.userId?.toString().orEmpty()
            // Invalidate request/mutation tickets before suspending so late responses cannot return.
            favoriteIndex.selectAccount(null)
            dailyPreviewState.clear()
            selectPlaylistAccount(null)
            context.neteaseAuthStore.edit {
                it.remove(encryptedCookieKey)
                it.remove(profileKey)
            }
            favoriteIndex.selectAccount(null)
            dailyPreviewState.clear()
            selectPlaylistAccount(null)
            decodedSession = null
            likedSongsLoadedAt = 0L
            likedSongsAccountId = null
            likedSongsPersistenceLock.withLock {
                favoriteSnapshotStore.remove(MusicSource.NETEASE, accountId)
            }
            playlistCache.value = emptyList()
            playlistCacheLoadedAt.value = 0L
            playlistSongsCache.value = emptyMap()
            commentVoiceUrlCache.clear()
            dailySongsCache.value = null
            privateRadarCache.value = null
            playlistCatalogDiskCache.remove(MusicSource.NETEASE, accountId)
            context.neteaseDailyCacheStore.edit {
                it.remove(dailySongsCacheKey)
                it.remove(privateRadarCacheKey)
            }
        }
    }



    internal suspend fun playbackProfile(cookie: String, previous: NeteaseSessionProfile? = null): NeteaseSessionProfile? {
        val result = api.account(cookie)
        if (result.code == 301 || result.code == 401) return null
        check(result.code == 200) { "网易云账号资料暂时不可用" }
        val profile = result.profile?.takeIf { it.userId > 0 } ?: return null
        return refreshProfileSvip(cookie, profile.toSessionProfile(result.account, previous))
    }

    internal suspend fun eapiUrl(ids: String, level: String, encodeType: String, immerse: String?, cookie: String?): NeteasePlaybackResponse =
        cryptoClient.playbackUrlV1Eapi(ids, level, encodeType, immerse, cookie)

    private suspend fun fetchProfile(
        cookie: String,
        previous: NeteaseSessionProfile? = null,
    ): NeteaseSessionProfile? {
        val response = api.account(cookie)
        if (response.code == 301) return null
        if (response.code != 200) error("网易云账号校验暂时不可用（${response.code}）")
        return response.profile?.toSessionProfile(response.account, previous)
    }

    private suspend fun refreshProfileSvip(
        cookie: String,
        profile: NeteaseSessionProfile,
    ): NeteaseSessionProfile {
        val response = try {
            cryptoClient.vipInfo(cookie, profile.userId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return profile
        val active = response.svipActiveOrNull() ?: return profile
        return profile.copy(
            svipKnown = true,
            svipActive = active,
            svipExpireTime = response.data?.redplus?.expireTime ?: 0L,
        )
    }

    private suspend fun saveSession(cookie: String, profile: NeteaseSessionProfile) {
        metadataSessionWriteLock.withLock {
            val previous = session.first()
            withMetadataSessionChange<Unit>(previous?.profile?.userId != profile.userId || previous.cookie != cookie) {
                val encrypted = crypto.encrypt(cookie)
                val profileJson = json.encodeToString(profile)
                context.neteaseAuthStore.edit {
                    it[encryptedCookieKey] = encrypted
                    it[profileKey] = profileJson
                }
                dailyPreviewState.bind(profile.userId.toString())
                if (dailySongsCache.value?.accountId != profile.userId.toString()) dailySongsCache.value = null
                if (privateRadarCache.value?.accountId != profile.userId.toString()) privateRadarCache.value = null
                if (likedSongsAccountId != profile.userId) {
                    favoriteIndex.selectAccount(profile.userId)
                    likedSongsAccountId = profile.userId
                    likedSongsLoadedAt = 0L
                }
                selectPlaylistAccount(profile.userId)
            }
        }
    }

    private fun NeteaseProfile.toSessionProfile(
        account: NeteaseAccount?,
        previous: NeteaseSessionProfile? = null,
    ) = NeteaseSessionProfile(
        userId = userId,
        nickname = nickname.ifBlank { "网易云用户" },
        avatarUrl = httpsUrl(avatarUrl),
        signature = signature,
        vipType = account?.vipType ?: 0,
        svipKnown = previous?.svipKnown ?: false,
        svipActive = previous?.svipActive ?: false,
        svipExpireTime = previous?.svipExpireTime ?: 0L,
    )

    private fun NeteaseTrack.toSong(privilege: NeteasePrivilege? = null): Song = Song(
        id = id,
        title = name,
        artist = ar.joinToString("/") { it.name },
        album = al.name,
        albumId = al.id,
        durationMs = dt,
        path = null,
        dateAddedSec = 0,
        track = 0,
        source = MusicSource.NETEASE,
        remoteId = id.toString(),
        remoteArtworkUrl = al.picUrl.takeIf(String::isNotBlank)?.let(::httpsUrl),
        platformData = mapOf("fee" to (privilege?.fee ?: fee).toString()),
        catalogArtists = ar.mapNotNull { it.toCatalogArtist() }.distinctBy { it.stableKey },
        catalogAlbum = al.toCatalogAlbum(ar.mapNotNull { it.toCatalogArtist() }.distinctBy { it.stableKey }),
    ).withNeteasePlaybackAvailability(this, privilege)

    private fun extractCookie(bodyCookie: String, setCookieHeaders: List<String>): String {
        val entries = linkedMapOf<String, String>()
        fun accept(segment: String) {
            val pair = segment.trim().substringBefore(';')
            val name = pair.substringBefore('=', "").trim()
            if (name.isNotBlank() && '=' in pair) entries[name] = pair.substringAfter('=')
        }
        setCookieHeaders.forEach(::accept)
        bodyCookie.split(';').forEach { segment ->
            val name = segment.substringBefore('=', "").trim().lowercase()
            if (name !in COOKIE_ATTRIBUTES) accept(segment)
        }
        return entries.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun httpsUrl(url: String): String =
        if (url.startsWith("http://")) "https://${url.removePrefix("http://")}" else url

    private companion object {
        const val PRIVATE_RADAR_PLAYLIST_ID = 3_136_952_023L
        const val PLAYLIST_CACHE_MS = 10 * 60_000L
        const val PLAYLIST_SONG_CACHE_MS = 10 * 60_000L
        const val LIKED_SONG_CACHE_MS = 10 * 60_000L
        const val COMMENT_VOICE_URL_CACHE_MS = 2 * 60 * 60_000L
        const val COMMENT_VOICE_URL_PARALLELISM = 4
        const val COMMENT_VOICE_URL_CACHE_MAX_ENTRIES = 192
        val COOKIE_ATTRIBUTES = setOf("path", "domain", "expires", "max-age", "secure", "httponly", "samesite")
    }
}

private data class QrCheckEnvelope(
    val body: NeteaseQrCheckResponse,
    val setCookies: List<String>,
)

/**
 * 二维码登录必须走网易云 EAPI。仅把 type 改成 1/3 后直连 /api 虽会返回 801，
 * 但扫码端会拒绝该 key。这里与 Mineradio 使用的 NeteaseCloudMusicApi 4.32.0
 * 保持一致：type=3、EAPI AES/ECB 参数、桌面设备头与同一 deviceId。
 */
private class NeteaseCryptoClient(
    private val client: OkHttpClient,
    private val json: Json,
    private val oneShotWrites: Boolean = false,
) {
    private val deviceId = "songguo_${UUID.randomUUID().toString().replace("-", "")}" 

    suspend fun createKey(): NeteaseQrKeyResponse = withContext(Dispatchers.IO) {
        val response = eapiPost("/api/login/qrcode/unikey", buildJsonObject { put("type", JsonPrimitive(3)) })
        json.decodeFromString(response.first)
    }

    suspend fun check(key: String): QrCheckEnvelope = withContext(Dispatchers.IO) {
        val response = eapiPost(
            "/api/login/qrcode/client/login",
            buildJsonObject {
                put("key", JsonPrimitive(key))
                put("type", JsonPrimitive(3))
            },
        )
        QrCheckEnvelope(json.decodeFromString(response.first), response.second)
    }

    suspend fun setSongLiked(cookie: String, songId: Long, liked: Boolean): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            val body = weapiPost(
                path = "/api/radio/like",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("alg", JsonPrimitive("itembased"))
                    put("trackId", JsonPrimitive(songId))
                    put("like", JsonPrimitive(liked))
                    put("time", JsonPrimitive("3"))
                },
            )
            json.decodeFromString(body)
        }

    suspend fun setAlbumCollected(cookie: String, albumId: Long, desired: Boolean): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            json.decodeFromString(weapiPost(
                path = if (desired) "/api/album/sub" else "/api/album/unsub",
                sessionCookie = cookie,
                payload = buildJsonObject { put("id", JsonPrimitive(albumId)) },
            ))
        }

    suspend fun setArtistCollected(cookie: String, artistId: Long, desired: Boolean): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            json.decodeFromString(weapiPost(
                path = if (desired) "/api/artist/sub" else "/api/artist/unsub",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("artistId", JsonPrimitive(artistId))
                    put("artistIds", JsonPrimitive("[$artistId]"))
                },
            ))
        }

    suspend fun createPlaylist(cookie: String, name: String): NeteaseCreatePlaylistResponse =
        withContext(Dispatchers.IO) {
            val body = weapiPost(
                path = "/api/playlist/create",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("name", JsonPrimitive(name))
                    put("privacy", JsonPrimitive(0))
                    put("type", JsonPrimitive("NORMAL"))
                },
            )
            json.decodeFromString(body)
        }

    suspend fun deletePlaylist(cookie: String, playlistId: Long): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            val body = weapiPost(
                path = "/api/playlist/remove",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("ids", JsonPrimitive("[$playlistId]"))
                },
            )
            json.decodeFromString(body)
        }

    suspend fun collectionPage(cookie: String, artists: Boolean, offset: Int): JsonObject = withContext(Dispatchers.IO) {
        json.parseToJsonElement(weapiPost(
            if (artists) "/api/artist/sublist" else "/api/album/sublist", cookie,
            buildJsonObject { put("offset", JsonPrimitive(offset)); put("limit", JsonPrimitive(100)); put("total", JsonPrimitive(true)) },
        )) as JsonObject
    }

    suspend fun unsubscribePlaylist(cookie: String, playlistId: Long): NeteaseMutationResponse =
        withContext(Dispatchers.IO) {
            val body = eapiPost(
                path = "/api/playlist/unsubscribe",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("id", JsonPrimitive(playlistId))
                },
            ).first
            json.decodeFromString(body)
        }

    suspend fun manipulatePlaylistTracks(
        cookie: String,
        operation: String,
        playlistId: Long,
        songId: Long,
    ): NeteaseMutationResponse = withContext(Dispatchers.IO) {
        val response = eapiPost(
            path = "/api/playlist/manipulate/tracks",
            payload = buildJsonObject {
                put("op", JsonPrimitive(operation))
                put("pid", JsonPrimitive(playlistId))
                put("trackIds", JsonPrimitive("[\"$songId\"]"))
                put("imme", JsonPrimitive("true"))
            },
            sessionCookie = cookie,
        )
        json.decodeFromString(response.first)
        }

    suspend fun vipInfo(cookie: String, userId: Long): NeteaseVipInfoResponse =
        withContext(Dispatchers.IO) {
            val body = weapiPost(
                path = "/api/music-vip-membership/client/vip/info",
                sessionCookie = cookie,
                payload = buildJsonObject {
                    put("userId", JsonPrimitive(userId))
                },
            )
            json.decodeFromString(body)
        }

    suspend fun loadSongComments(
        sessionCookie: String?,
        songId: Long,
        sort: NeteaseCommentSort,
        pageNumber: Int,
        pageSize: Int,
        cursor: String,
    ): String = withContext(Dispatchers.IO) {
        eapiPost(
            path = "/api/v2/resource/comments",
            sessionCookie = sessionCookie,
            androidClient = true,
            payload = buildJsonObject {
                put("threadId", JsonPrimitive("R_SO_4_$songId"))
                put("pageNo", JsonPrimitive(pageNumber))
                put("showInner", JsonPrimitive("true"))
                put("pageSize", JsonPrimitive(pageSize))
                put("cursor", JsonPrimitive(cursor))
                put("sortType", JsonPrimitive(sort.apiValue))
                // Keep the request context aligned with NetEase's Android song-comment scene.
                // Recommendation ranking is scene-sensitive even though hot/latest are not.
                put("parentCommentId", JsonPrimitive(0L))
                put("scene", JsonPrimitive("SONG_COMMENT"))
            },
        ).first
    }

    suspend fun loadSongCommentReplies(
        sessionCookie: String?,
        songId: Long,
        parentCommentId: Long,
        pageSize: Int,
        cursor: String?,
        time: Long?,
    ): String = withContext(Dispatchers.IO) {
        val request = neteaseSongCommentFloorRequest(
            songId = songId,
            parentCommentId = parentCommentId,
            pageSize = pageSize,
            cursor = cursor,
            time = time,
        )
        eapiPost(
            path = request.path,
            sessionCookie = sessionCookie,
            androidClient = true,
            payload = request.payload,
        ).first
    }

    suspend fun resolveCommentVoiceUrl(
        sessionCookie: String?,
        nosKey: String,
    ): String? = withContext(Dispatchers.IO) {
        val raw = eapiPost(
            path = "/api/communication/voice/url/get",
            sessionCookie = sessionCookie,
            payload = buildJsonObject {
                put("nosKey", JsonPrimitive(nosKey))
            },
        ).first
        parseNeteaseVoiceUrlResponse(raw, json)
    }

    suspend fun sendSongComment(
        cookie: String,
        songId: Long,
        content: String,
        replyToCommentId: Long? = null,
    ): NeteaseMutationResponse = withContext(Dispatchers.IO) {
        val submission = neteaseSongCommentSubmission(
            songId = songId,
            content = content,
            replyToCommentId = replyToCommentId,
        )
        val body = weapiPost(
            path = submission.path,
            sessionCookie = cookie,
            payload = submission.payload,
        )
        json.decodeFromString(body)
    }

    suspend fun setSongCommentLiked(
        cookie: String,
        songId: Long,
        commentId: Long,
        liked: Boolean,
    ): NeteaseMutationResponse = withContext(Dispatchers.IO) {
        val body = weapiPost(
            path = if (liked) "/api/v1/comment/like" else "/api/v1/comment/unlike",
            sessionCookie = cookie,
            payload = buildJsonObject {
                put("threadId", JsonPrimitive("R_SO_4_$songId"))
                put("commentId", JsonPrimitive(commentId))
            },
        )
        json.decodeFromString(body)
    }

    suspend fun playbackUrlV1Eapi(
        ids: String,
        level: String,
        encodeType: String,
        immerseType: String? = null,
        cookie: String? = null,
    ): NeteasePlaybackResponse = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("ids", JsonPrimitive(ids))
            put("level", JsonPrimitive(level))
            put("encodeType", JsonPrimitive(encodeType))
            immerseType?.takeIf(String::isNotBlank)?.let { put("immerseType", JsonPrimitive(it)) }
        }
        val (body, _) = eapiPost(
            path = "/api/song/enhance/player/url/v1",
            payload = payload,
            sessionCookie = cookie?.takeIf(String::isNotBlank),
            androidClient = true,
        )
        json.decodeFromString(body)
    }

    private suspend fun eapiPost(
        path: String,
        payload: JsonObject,
        sessionCookie: String? = null,
        androidClient: Boolean = false,
    ): Pair<String, List<String>> {
        val now = System.currentTimeMillis()
        val session = sessionCookie?.let(::parseCookie).orEmpty()
        val androidRelease = Build.VERSION.RELEASE?.takeIf(String::isNotBlank) ?: "14"
        val header = linkedMapOf(
            "osver" to if (androidClient) androidRelease else "Microsoft-Windows-10-Professional-build-19045-64bit",
            "deviceId" to deviceId,
            "os" to if (androidClient) "android" else "pc",
            "appver" to if (androidClient) "9.5.70" else "3.1.17.204416",
            "versioncode" to if (androidClient) "9005070" else "140",
            "mobilename" to "",
            "buildver" to (now / 1000).toString(),
            "resolution" to "1920x1080",
            "__csrf" to session["__csrf"].orEmpty(),
            "channel" to "netease",
            "requestId" to "${now}_${(0..999).random().toString().padStart(4, '0')}",
        )
        if (androidClient) header["sDeviceId"] = deviceId
        session["MUSIC_U"]?.let { header["MUSIC_U"] = it }
        session["MUSIC_A"]?.let { header["MUSIC_A"] = it }
        val data = buildJsonObject {
            payload.forEach { (key, value) -> put(key, value) }
            put("e_r", JsonPrimitive(false))
            put("header", JsonObject(header.mapValues { JsonPrimitive(it.value) }))
        }
        val text = json.encodeToString(JsonObject.serializer(), data)
        val message = "nobody${path}use${text}md5forencrypt"
        val digest = MessageDigest.getInstance("MD5")
            .digest(message.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val plain = "$path-36cd479b6b5-$text-36cd479b6b5-$digest"
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(EAPI_KEY.toByteArray(), "AES"))
        val params = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it.toInt() and 0xff) }
        val cookie = header.entries.joinToString("; ") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val request = Request.Builder()
            .url("https://interface.music.163.com/eapi/${path.removePrefix("/api/")}")
            .header(
                "User-Agent",
                if (androidClient) {
                    "NeteaseMusic/9.5.70.260826211913(9005070);Dalvik/2.1.0 (Linux; U; Android $androidRelease)"
                } else {
                    "NeteaseMusic 9.0.90/5038 (iPhone; iOS 16.2; zh_CN)"
                },
            )
            .header("Cookie", cookie)
            .post(FormBody.Builder().add("params", params).build())
            .build()
        return client.newCall(request).readCancellable { response ->
            val body = response.body.string()
            if (!response.isSuccessful || body.isBlank()) error("网易云账号接口异常（${response.code}）")
            body to response.headers.values("Set-Cookie")
        }
    }

    private fun weapiPost(path: String, sessionCookie: String, payload: JsonObject): String {
        val cookies = parseCookie(sessionCookie)
        val csrf = cookies["__csrf"].orEmpty()
        val data = buildJsonObject {
            payload.forEach { (key, value) -> put(key, value) }
            put("csrf_token", JsonPrimitive(csrf))
        }
        val secretKey = buildString(16) {
            repeat(16) { append(BASE62[secureRandom.nextInt(BASE62.length)]) }
        }
        val first = aesCbcBase64(json.encodeToString(JsonObject.serializer(), data), PRESET_KEY)
        val params = aesCbcBase64(first, secretKey)
        val rsa = Cipher.getInstance("RSA/ECB/NoPadding")
        rsa.init(Cipher.ENCRYPT_MODE, publicKey)
        val encSecKey = rsa.doFinal(secretKey.reversed().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val cookieHeader = buildString {
            append(sessionCookie.trim().trimEnd(';'))
            if (isNotEmpty()) append("; ")
            append("__remember_me=true; os=pc; appver=3.1.17.204416")
        }
        val form = FormBody.Builder().add("params", params).add("encSecKey", encSecKey).build()
        val requestBody = if (!oneShotWrites) form else object : okhttp3.RequestBody() {
            override fun contentType() = form.contentType()
            override fun contentLength() = form.contentLength()
            override fun isOneShot() = true
            override fun writeTo(sink: okio.BufferedSink) = form.writeTo(sink)
        }
        val request = Request.Builder()
            .url("https://music.163.com/weapi/${path.removePrefix("/api/")}")
            .header("Referer", "https://music.163.com/")
            .header("User-Agent", WEAPI_USER_AGENT)
            .header("Cookie", cookieHeader)
            .post(requestBody)
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful || body.isBlank()) error("网易云账号写入接口异常（${response.code}）")
            return body
        }
    }

    private fun aesCbcBase64(text: String, key: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(WEAPI_IV.toByteArray(Charsets.UTF_8)),
        )
        return Base64.encodeToString(cipher.doFinal(text.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun parseCookie(cookie: String): Map<String, String> = buildMap {
        cookie.split(';').forEach { segment ->
            val name = segment.substringBefore('=', "").trim()
            if (name.isNotBlank() && '=' in segment) {
                val raw = segment.substringAfter('=').trim()
                val decoded = if ('%' in raw) {
                    runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
                } else {
                    raw
                }
                put(name, decoded)
            }
        }
    }

    private companion object {
        const val EAPI_KEY = "e82ckenh8dichen8"
        const val PRESET_KEY = "0CoJUm6Qyw8W8jud"
        const val WEAPI_IV = "0102030405060708"
        const val BASE62 = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        const val WEAPI_USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36 Edg/124.0.0.0"
        val secureRandom by lazy { SecureRandom() }
        val publicKey by lazy {
            val pem = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDgtQn2JZ34ZC28NWYpAUd98iZ37BUrX/aKzmFbt7clFSs6sXqHauqKWqdtLkF2KexO40H1YTX8z2lSgBBOAxLsvaklV8k4cBFK9snQXE9/DDaFt6Rr7iVZMldczhC0JNgTz+SHXT6CBHuX3e9SdB1Ua44oncaTWz7OBGLbCiK45wIDAQAB"
            KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(Base64.decode(pem, Base64.DEFAULT))
            )
        }
    }
}

/** Cookie 只以 AES/GCM 密文落盘；密钥由 Android Keystore 持有且不可导出。 */
internal class NeteaseSessionCrypto(alias: String = "songguo_netease_session_v1") :
    AccountSessionCipher(AndroidSessionKey(alias)::getOrCreateKey)

internal open class AccountSessionCipher(private val getOrCreateKey: () -> SecretKey) {
    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        check(cipher.iv.size == 12)
        return java.util.Base64.getEncoder().encodeToString(cipher.iv + encrypted)
    }

    fun decrypt(value: String): String {
        val bytes = java.util.Base64.getDecoder().decode(value)
        require(bytes.size >= 12 + 16) { "Invalid encrypted session" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }

}

internal class AndroidSessionKey(private val alias: String) {
    private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
    @Volatile
    private var cachedKey: SecretKey? = null

    fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey?.let { return@synchronized it }
            val resolved = (keyStore.getKey(alias, null) as? SecretKey) ?: run {
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                generator.init(
                    KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
                generator.generateKey()
            }
            cachedKey = resolved
            resolved
        }
    }
}
