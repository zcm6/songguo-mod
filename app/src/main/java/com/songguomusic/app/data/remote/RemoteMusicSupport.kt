package com.songguomusic.app.data.remote

import android.content.Context
import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.withPlaybackQualityAvailability
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.RSAPublicKeySpec
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response

/** Transient transport facts. Never serialize the URL or accept auth headers from a provider. */
internal class ResolvedDownloadMedia(
    val source: MusicSource,
    val url: String,
    val extension: String,
    val resolvedQuality: PlaybackQuality,
    val sizeBytes: Long,
    headers: Map<String, String> = emptyMap(),
) {
    val headers = buildMap {
        for ((name, value) in headers) {
            if (value.isBlank() || value.any { it.code !in 32..126 }) continue
            when (name.lowercase()) {
                "user-agent" -> put("User-Agent", value)
                "referer" -> if (source != MusicSource.QISHUI) put("Referer", value)
            }
        }
    }

    override fun toString() = "ResolvedDownloadMedia(source=$source, redacted)"
}

internal fun NeteasePlaybackData.downloadMedia(requested: PlaybackQuality): ResolvedDownloadMedia {
    val link = checkNotNull(url)
    val extension = type?.takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) }
        ?: link.toHttpUrlOrNull()?.pathSegments?.lastOrNull()?.substringAfterLast('.', "")
    return ResolvedDownloadMedia(MusicSource.NETEASE, link, extension.orEmpty().lowercase(),
        inferPlaybackQuality(level, br, requested), size,
        mapOf("Referer" to "https://music.163.com/", "User-Agent" to com.songguomusic.app.network.SongHttpClients.API_USER_AGENT))
}

private val downloadHost = Regex("""(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}""")

internal fun checkedDownloadUrl(source: MusicSource, raw: String, previous: HttpUrl? = null): HttpUrl {
    fun valid(condition: Boolean) = check(condition) { "下载地址不安全，已取消下载" }
    valid(source.supportsSongDownload() && raw.isNotBlank() && raw.none { it <= ' ' || it == '\\' || it == '\u007f' })
    val authority = raw.substringAfter("://", raw.removePrefix("//")).substringBefore('/').substringBefore('?')
    valid('@' !in authority)
    val parsed = checkNotNull(if (previous == null) raw.toHttpUrlOrNull() else previous.resolve(raw)) {
        "下载地址无效"
    }
    val url = if (previous == null && source == MusicSource.NETEASE && !parsed.isHttps)
        parsed.newBuilder().scheme("https").port(if (parsed.port == 80) 443 else parsed.port).build() else parsed
    valid(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
        url.encodedPath != "/" && url.pathSegments.any { it.isNotBlank() } && downloadHost.matches(url.host) &&
        !url.host.endsWith(".local") && !url.host.endsWith(".localhost"))
    if (source == MusicSource.QISHUI) valid(QishuiSongProvider.isAllowedMediaUrl(url.toString()))
    return url
}

internal fun isRecommendationCacheForAccount(savedAccountId: String, activeAccountId: String): Boolean =
    activeAccountId.isNotBlank() && savedAccountId == activeAccountId

/** Display-only projection: a preview never certifies playback quality or cache freshness. */
data class RecommendationPreview<T>(
    val accountId: String,
    val windowDate: LocalDate,
    val songs: List<T>,
    val qualityReady: Boolean,
)

internal class AccountScopedRecommendationPreview<T> {
    data class Token(val accountId: String, val generation: Long)
    private var identity = Token("", 0L)
    private val mutable = MutableStateFlow<RecommendationPreview<T>?>(null)
    val snapshots = mutable.asStateFlow()

    @Synchronized fun bind(accountId: String): Token {
        if (identity.accountId != accountId) {
            identity = Token(accountId, identity.generation + 1L)
            mutable.value = null
        }
        return identity
    }

    @Synchronized fun isCurrent(token: Token): Boolean = token == identity && token.accountId.isNotBlank()

    @Synchronized fun clear() {
        identity = Token("", identity.generation + 1L)
        mutable.value = null
    }

    @Synchronized fun discard(token: Token) {
        if (isCurrent(token)) mutable.value = null
    }

    @Synchronized fun publish(token: Token, windowDate: LocalDate, songs: List<T>, qualityReady: Boolean): Boolean {
        if (!isCurrent(token)) return false
        if (mutable.value?.windowDate?.isAfter(windowDate) == true) return false
        mutable.value = RecommendationPreview(token.accountId, windowDate, songs, qualityReady)
        return true
    }
}

/**
 * Explicitly read-only account traffic, including providers' signed POST reads.
 * Call sites classify the business operation; HTTP verbs do not establish safety.
 * Each request owns its cancellation and response, never the shared dispatcher.
 */
internal suspend fun Call.Factory.readPlatformAccountJson(request: Request, json: Json): JsonObject =
    newCall(request).readCancellable { response ->
        val text = response.accountJsonText()
        check(response.isSuccessful) { "HTTP ${response.code}: $text" }
        json.parseToJsonElement(text) as? JsonObject ?: error("平台返回格式无效")
    }

/** Retains the account API's existing security-challenge and failure messages. */
internal suspend fun Call.Factory.readKugouAccountJson(
    request: Request,
    json: Json,
    failureMessage: String,
): JsonObject = newCall(request).readCancellable { response ->
    val text = response.accountJsonText()
    check(response.isSuccessful) { "$failureMessage（HTTP ${response.code}）" }
    val ssaCode = response.header("ssa-code")
    check(ssaCode.isNullOrBlank()) {
        "$failureMessage：酷狗要求安全验证（ssa-code=${ssaCode.orEmpty().take(32)}），请重新登录酷狗后重试"
    }
    runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        ?: error("$failureMessage：酷狗返回格式无效")
}

private fun Response.accountJsonText(): String {
    val raw = body?.string().orEmpty().trim()
    return if (raw.startsWith("{") || raw.startsWith("[")) raw else {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
    }
}

/** The two account protocols share one built-in music source and its song identities. */
enum class KugouClientEdition(
    val storedValue: String,
    val displayName: String,
    internal val appId: String,
    internal val clientVersion: String,
    internal val androidSalt: String,
    internal val playbackKeySalt: String,
    internal val playbackPage: String,
    internal val playbackParentPages: String,
    internal val playbackPid: String,
    private val deviceRsaModulus: String,
) {
    CONCEPT(
        "concept", "酷狗概念版", "3116", "11440", "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA",
        "185672dd44712f60bb1736df5a377e82", "967177915", "356753938,823673182,967485191", "411",
        "c40a2d0da76511f3bb1cc2bbd3afbd8bea83b4d6b05b6c13eb8920c53f1af7679b32ba0d0edb843240ef1b836efed3ee240734c14c1399fd6594d16af22f52525d14d72e0155c6dcc8638d4f7bb94f3a0b1f4c29f991972f2a160a25eb0a9e724336be7f69bbd319ffab1c6dd8470b021dc434f3faba89f4a2a01b33bdbdd08b",
    ),
    STANDARD(
        "standard", "酷狗音乐", "1005", "20489", "OIlwieks28dk2k092lksi2UIkp",
        "57ae12eb6890223e355ccfcb74edf70d", "151369488", "463467626,350369493,788954147", "2",
        "c8006ed03842d2628209bd314984ca5ed6cfe06e30c95f9d4704d9c49791d7a935ba950ecb0bc8ebf5f5994f0bac927a7eb151b3c1de343303fa539c83136eccfd7d7e511e2dbce18eaa9f784c9b50d443e75865979e0a5e216e46c684066a8d6b998580bbaa22d73f5790286bb14742e83244e44db6d707ffe162c5c7002d45",
    );

    private val cachedDevicePublicKey: PublicKey by lazy {
        KeyFactory.getInstance("RSA").generatePublic(
            RSAPublicKeySpec(BigInteger(deviceRsaModulus, 16), BigInteger.valueOf(65537)),
        )
    }

    internal fun devicePublicKey(): PublicKey = cachedDevicePublicKey

    companion object {
        internal const val CookieKey = "song_kugou_edition"

        internal fun fromStoredValue(value: String?): KugouClientEdition =
            entries.firstOrNull { it.storedValue == value } ?: CONCEPT

        internal fun fromCookie(cookie: String): KugouClientEdition = fromStoredValue(
            cookie.splitToSequence(';').firstNotNullOfOrNull { field ->
                field.trim().takeIf { it.startsWith("$CookieKey=") }?.substringAfter('=')
            },
        )
    }
}

/**
 * A read-only request owns its response through consumption, including cancellation
 * during a blocking body read. Return decoded values, never a live response/stream.
 * Request headers, timeouts, HTTP status policy and fallback remain with the caller.
 */
internal suspend fun <T> Call.readCancellable(consume: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        if (!continuation.isActive) return@suspendCancellableCoroutine
        enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (!continuation.isActive) return
                        val value = consume(it)
                        if (continuation.isActive) continuation.resume(value)
                    }
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

/** Existing read fallbacks may ignore failures, but canceled work must not start another attempt. */
internal suspend inline fun <T> readAttemptOrNull(block: () -> T): T? {
    currentCoroutineContext().ensureActive()
    return try {
        block().also { currentCoroutineContext().ensureActive() }
    } catch (canceled: CancellationException) {
        throw canceled
    } catch (_: Throwable) {
        currentCoroutineContext().ensureActive()
        null
    }
}

private val playbackScopeNonce = ByteArray(32).also { SecureRandom().nextBytes(it) }

/** Opaque, process-local authorization equality. Never format credentials or this proof. */
internal class PlaybackAuthorizationScope(
    primaryAccount: String?,
    primaryCookie: String?,
    primarySvip: Boolean?,
    privateEnabled: Boolean,
    privateAccount: String?,
    privateCookie: String?,
    dedicated: Boolean = false,
    platformCredentialGeneration: String? = null,
    platformVipType: Int? = null,
    primaryVipType: Int? = null,
    platformEdition: String? = null,
    platformDailyCheckIn: Boolean? = null,
    platformVipExpireTime: Long? = null,
    switchRevision: Long = 0L,
) {
    private val proof: ByteArray = MessageDigest.getInstance("SHA-256").run {
        update(playbackScopeNonce)
        fun field(value: String?) {
            update(if (value == null) 0.toByte() else 1.toByte())
            if (value != null) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                for (shift in 24 downTo 0 step 8) update((bytes.size ushr shift).toByte())
                update(bytes)
            }
        }
        field("playback-auth-scope-v2")
        field(primaryAccount); field(primaryCookie); field(primarySvip?.toString())
        field(privateEnabled.toString()); field(privateAccount); field(privateCookie)
        field(dedicated.toString())
        field(platformCredentialGeneration); field(platformVipType?.toString())
        field(primaryVipType?.toString()); field(platformEdition); field(platformDailyCheckIn?.toString())
        field(platformVipExpireTime?.toString())
        field(switchRevision.toString())
        digest()
    }

    override fun equals(other: Any?): Boolean = other is PlaybackAuthorizationScope && MessageDigest.isEqual(proof, other.proof)
    override fun hashCode(): Int = proof.contentHashCode()
    override fun toString(): String = "PlaybackAuthorizationScope(redacted)"
}

/** Full immutable metadata keeps provider recording/release identities and caller results apart. */
internal class PlaybackRequestIdentity(
    song: Song,
    val quality: PlaybackQuality,
    val strict: Boolean,
    private val authorization: PlaybackAuthorizationScope,
) {
    val song: Song = song.copy(
        platformData = song.platformData.toMap(),
        catalogArtists = song.catalogArtists.map { it.copy(aliases = it.aliases.toList()) },
        catalogAlbum = song.catalogAlbum?.let { album -> album.copy(
            artists = album.artists.map { it.copy(aliases = it.aliases.toList()) },
        ) },
    )

    override fun equals(other: Any?): Boolean = other is PlaybackRequestIdentity &&
        song == other.song && quality == other.quality && strict == other.strict && authorization == other.authorization
    override fun hashCode(): Int = (((song.hashCode() * 31 + quality.hashCode()) * 31 + strict.hashCode()) * 31 + authorization.hashCode())
    override fun toString(): String = "PlaybackRequestIdentity(redacted)"
}

/** Empty explicitly pins an anonymous XEAPI call instead of its null => current-account default. */
internal fun pinnedNeteaseTransportCookie(cookie: String?): String = cookie.orEmpty()

internal const val PRIVATE_PLAYBACK_MARKER = "private_playback_account"

internal suspend fun RemoteMusicRepository.PlaybackResolution.dedicatedQishuiResult(
    expire: suspend () -> Unit,
): RemoteMusicRepository.PlaybackResolution {
    if (sessionExpired) {
        // executeCurrent re-captures the new authority and retries once under its own cache key.
        expire()
        return this
    }
    val playable = song ?: return this
    return copy(song = playable.copy(platformData = playable.platformData + (PRIVATE_PLAYBACK_MARKER to "dedicated")))
}

internal val Song.usesDedicatedPlaybackAccount: Boolean get() = platformData[PRIVATE_PLAYBACK_MARKER] == "dedicated"
internal val Song.usesPrivatePlaybackAccount: Boolean get() = usesDedicatedPlaybackAccount || platformData[PRIVATE_PLAYBACK_MARKER] == "1"
internal val Song.allowsAccountScopedMediaTools: Boolean get() = !usesPrivatePlaybackAccount || usesDedicatedPlaybackAccount

internal fun Song.withoutAccountPlaybackResolution(): Song {
    val qishui = source == MusicSource.QISHUI
    val originalDuration = if (qishui) platformData[QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY]
        ?.toLongOrNull()?.takeIf { it in 1..86_400_000L } else null
    return copy(
        remoteStreamUrl = null,
        isTrial = false,
        durationMs = originalDuration ?: durationMs,
        remoteHeaders = emptyMap(),
        qishuiPlayback = null,
        platformData = platformData.filterKeys {
            !it.startsWith("playback_") && !it.startsWith("netease_quality_catalog_") &&
                it != "netease_play_quality_level" && it != PRIVATE_PLAYBACK_MARKER &&
                (!qishui || (it != QishuiSongProvider.QISHUI_FULL_DURATION_MS_KEY &&
                    it != QishuiSongProvider.QISHUI_STREAM_TYPE_KEY))
        },
    )
}

/** Deliberately not a data class: diagnostics must never stringify credentials. */
internal class PrivatePlaybackCredential(val source: MusicSource, val userId: String, val cookie: String)

@Serializable private class PrivatePlaybackPayload(val schemaVersion: Int, val accounts: List<PrivatePlaybackEntry>)
@Serializable private class PrivatePlaybackEntry(val source: String, val userId: String, val cookie: String)

internal fun parsePrivatePlaybackAccounts(text: String): Map<MusicSource, PrivatePlaybackCredential> = try {
    val payload = Json.decodeFromString<PrivatePlaybackPayload>(text)
    require(payload.schemaVersion == 1 && payload.accounts.size <= 2)
    val result = payload.accounts.map { entry ->
        val source = MusicSource.valueOf(entry.source)
        require(source == MusicSource.NETEASE || source == MusicSource.KUGOU)
        require(entry.userId.isNotBlank() && entry.cookie.isNotBlank() && entry.cookie.none { it == '\r' || it == '\n' })
        source to PrivatePlaybackCredential(source, entry.userId, entry.cookie)
    }
    require(result.map { it.first }.distinct().size == result.size)
    result.toMap()
} catch (_: Exception) { emptyMap() } // Never log parsing exceptions; they can include the input.

@Singleton
class PrivatePlaybackAccounts @Inject constructor(@ApplicationContext private val context: Context) {
    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val credentials by lazy {
        try { context.assets.open("private-playback-accounts.json").bufferedReader().use { parsePrivatePlaybackAccounts(it.readText()) } }
        catch (_: Exception) { emptyMap() }
    }
    private val _configuredSourcesFlow = MutableStateFlow<Set<MusicSource>>(emptySet())
    val configuredSourcesFlow: StateFlow<Set<MusicSource>> = _configuredSourcesFlow.asStateFlow()

    init {
        loadScope.launch {
            _configuredSourcesFlow.value = credentials.keys
        }
    }

    val configuredSources: Set<MusicSource> get() = credentials.keys
    internal fun credential(source: MusicSource): PrivatePlaybackCredential? = credentials[source]
}

/** Only accept full playback of the exact original source identity. */
internal suspend fun resolvePrivatePlaybackFallback(
    song: Song,
    enabled: Boolean,
    primary: RemoteMusicRepository.PlaybackResolution,
    backup: suspend () -> RemoteMusicRepository.PlaybackResolution?,
): RemoteMusicRepository.PlaybackResolution {
    if (!enabled || song.source !in setOf(MusicSource.NETEASE, MusicSource.KUGOU) ||
        (primary.song != null && !primary.song.isTrial) || primary.externalStarted) return primary
    val alternative = backup() ?: return primary
    val playable = alternative.song
    return if (playable != null && !playable.isTrial && !playable.remoteStreamUrl.isNullOrBlank() && playable.stableKey == song.stableKey) {
        alternative.copy(song = playable.copy(platformData = playable.platformData + (PRIVATE_PLAYBACK_MARKER to "1")),
            message = null)
    } else primary
}

/** Provider 原始歌词结果；Repository 会统一解析为 LyricDocument。 */
data class PlatformLyricsPayload(
    val originalLrc: String,
    val translationLrc: String? = null,
    // Keep the real word timings alongside the existing line LRC, without a second request/source.
    val wordTimedLyrics: String? = null,
    val wordTimingFormat: LyricWordTimingFormat? = null,
)

/** 每个平台只接受并解析自己的歌曲标识，禁止跨平台标题搜索。 */
interface PlatformLyricsProvider {
    val source: MusicSource
    suspend fun fetch(song: Song): PlatformLyricsPayload?
}

/**
 * Only a parseable timed document is a successful lyric response. Placeholder matching is
 * deliberately exact and line-based: a real lyric is not rejected merely because one line
 * contains a word such as "instrumental".
 */
internal fun isUsableTimedLyrics(value: String): Boolean {
    val contentLines = value.lineSequence().mapNotNull { raw ->
        if (!PLATFORM_TIMED_LINE_START.containsMatchIn(raw)) return@mapNotNull null
        val timingTags = PLATFORM_TIMING_TAG.findAll(raw).toList()
        if (timingTags.isEmpty()) return@mapNotNull null
        raw.substring(timingTags.last().range.last + 1)
            .replace(PLATFORM_WORD_TIMING, "")
            .trim()
            .takeIf(String::isNotBlank)
    }.toList()
    if (contentLines.isEmpty()) return false
    val distinct = contentLines.map(::normalizePlaceholderLyric).filter(String::isNotBlank).distinct()
    return distinct.size != 1 || distinct.single() !in PLATFORM_PLACEHOLDER_LYRICS
}

internal fun isPlaceholderLyricLine(value: String): Boolean =
    normalizePlaceholderLyric(value) in PLATFORM_PLACEHOLDER_LYRICS

private fun normalizePlaceholderLyric(value: String): String = value
    .lowercase()
    .replace(PLATFORM_PLACEHOLDER_PUNCTUATION, "")

private val PLATFORM_TIMING_TAG = Regex(
    """\[(?:\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?|\d+,\d+)]""",
)
private val PLATFORM_TIMED_LINE_START = Regex(
    """^\s*\[(?:\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?|\d+,\d+)]""",
)
private val PLATFORM_WORD_TIMING = Regex("""[<(]\d+,\d+,\d+[>)]""")
private val PLATFORM_PLACEHOLDER_PUNCTUATION = Regex("""[\s，,。.!！·]+""")
private val PLATFORM_PLACEHOLDER_LYRICS = setOf(
    "纯音乐请欣赏",
    "暂无歌词",
    "暂无歌词敬请期待",
    "此歌曲为没有填词的纯音乐请您欣赏",
    "instrumental",
)

/** Stable per-song quality evidence returned by NetEase song-detail APIs. */
internal data class NeteasePlaybackAvailability(
    val available: Set<PlaybackQuality>,
    val unavailable: Set<PlaybackQuality>,
    val known: Boolean,
)

private const val NETEASE_MAX_LEVEL_KEY = "netease_max_quality_level"
private const val NETEASE_PLAY_LEVEL_KEY = "netease_play_quality_level"

private val NeteaseCoreQualities = linkedSetOf(
    PlaybackQuality.HI_RES,
    PlaybackQuality.LOSSLESS,
    PlaybackQuality.HIGH,
    PlaybackQuality.STANDARD,
)

private val NeteaseSpecialQualities = linkedSetOf(
    PlaybackQuality.SKY,
    PlaybackQuality.JYMASTER,
    PlaybackQuality.VIVID,
    PlaybackQuality.JYEFFECT,
)

/**
 * Builds the content tiers exposed by one song. File nodes prove that a representation exists.
 * Account entitlement (`plLevel`/`pl`) is deliberately not persisted here: it can change when the
 * user switches account or renews membership, while this metadata is cached with the song.
 * NetEase's `higher` (192 kbps) is intentionally folded into this app's STANDARD tier.
 *
 * Spatial/master formats are not inferred from bitrate ranks. They remain unknown until an exact
 * playback response proves them, except for old/low-resolution songs whose own maximum is already
 * below lossless, where the provider has conclusively exposed no advanced rendition.
 */
internal fun neteasePlaybackAvailability(
    track: NeteaseTrack,
    privilegeOverride: NeteasePrivilege? = null,
): NeteasePlaybackAvailability {
    val privilege = privilegeOverride ?: track.privilege
    val fileQualities = linkedSetOf<PlaybackQuality>().apply {
        if (track.hr != null) add(PlaybackQuality.HI_RES)
        if (track.sq != null) add(PlaybackQuality.LOSSLESS)
        if (track.h != null) add(PlaybackQuality.HIGH)
        if (track.l != null || track.m != null) add(PlaybackQuality.STANDARD)
    }
    // Only l/m/h/sq/hr are stable content evidence. `maxBrLevel/maxbr` live in a privilege object
    // and may be incomplete or account-shaped; treating that ceiling as a full linear set would
    // incorrectly cache sparse songs as supporting qualities they do not have.
    val contentCeiling = fileQualities.maxByOrNull(PlaybackQuality::rank)
    val contentKnown = fileQualities.isNotEmpty()
    val contentQualities = fileQualities

    val unavailable = linkedSetOf<PlaybackQuality>().apply {
        if (contentKnown) addAll(NeteaseCoreQualities - contentQualities)
        if (contentCeiling != null && contentCeiling.rank <= PlaybackQuality.HIGH.rank) {
            addAll(NeteaseSpecialQualities)
        }
    }
    return NeteasePlaybackAvailability(
        available = contentQualities,
        unavailable = unavailable - contentQualities,
        known = contentKnown,
    )
}

internal fun Song.withNeteasePlaybackAvailability(
    track: NeteaseTrack,
    privilege: NeteasePrivilege? = null,
): Song {
    val actualPrivilege = privilege ?: track.privilege
    val enriched = copy(
        platformData = platformData.toMutableMap().apply {
            actualPrivilege?.maxBrLevel?.takeIf(String::isNotBlank)?.let {
                put(NETEASE_MAX_LEVEL_KEY, it)
            }
            (actualPrivilege?.plLevel?.takeIf(String::isNotBlank)
                ?: actualPrivilege?.playMaxBrLevel?.takeIf(String::isNotBlank))?.let {
                put(NETEASE_PLAY_LEVEL_KEY, it)
            }
        },
    )
    val availability = neteasePlaybackAvailability(track, actualPrivilege)
    return if (availability.known) {
        enriched.withPlaybackQualityAvailability(
            available = availability.available,
            unavailable = availability.unavailable,
        )
    } else {
        enriched
    }
}

private fun JsonObject.text(vararg names: String): String = names.firstNotNullOfOrNull {
    (get(it) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
}.orEmpty()
private fun JsonObject.rows(vararg names: String): List<JsonObject> = names.firstNotNullOfOrNull {
    (get(it) as? JsonArray)?.mapNotNull { row -> row as? JsonObject }
} ?: emptyList()
private fun JsonObject.flag(vararg names: String) = text(*names) in setOf("true", "1")

internal fun collectionArtwork(value: String): String? = value.trim().takeIf(String::isNotBlank)?.let {
    when {
        it.startsWith("http://") -> "https://" + it.removePrefix("http://")
        it.startsWith("//") -> "https:$it"
        else -> it
    }.replace("{size}", "480")
}

/** Soft-deleted cloud-list entries returned by incremental sync must be skipped. */
internal fun isKugouDeletedCatalogItem(item: JsonObject): Boolean =
    item.text("is_del") == "1" || item.text("is_drop") == "1"

/** Cloud-list source 2 is an album; album id may appear in musiclib_id, album_id, albumid, or list_create_listid. */
internal fun isKugouAlbumCollection(item: JsonObject): Boolean =
    !isKugouDeletedCatalogItem(item) && item.text("source") == "2"

internal fun kugouCollectedAlbumId(item: JsonObject): String? {
    for (key in listOf("musiclib_id", "album_id", "albumid", "list_create_listid")) {
        val candidate = item.text(key).trim()
        if ((candidate.toLongOrNull() ?: 0L) > 0L) return candidate
    }
    return null
}

internal fun parseKugouCollectedAlbumsFromRows(rows: List<KugouPlaylistRow>): List<CatalogAlbum> =
    rows.filter { isKugouAlbumCollection(it.item) }.mapNotNull { row ->
        val item = row.item
        val id = kugouCollectedAlbumId(item) ?: return@mapNotNull null
        val name = item.text("name", "album_name", "listname").trim().takeIf(String::isNotBlank)
            ?: return@mapNotNull null
        val artists = item.rows("authors").mapNotNull { author ->
            author.text("author_id").takeIf { (it.toLongOrNull() ?: 0) > 0 }?.let {
                CatalogArtist(MusicSource.KUGOU, it, author.text("author_name"))
            }
        }
        val artistText = artists.joinToString(" / ") { it.name }.ifBlank {
            item.text("list_create_username", "author_name", "singername").trim()
        }
        CatalogAlbum(
            MusicSource.KUGOU,
            id,
            name,
            artistText,
            collectionArtwork(item.text("pic", "imgurl")),
            songCount = item.text("count", "songcount", "song_count").toIntOrNull(),
            artists = artists,
        )
    }.distinctBy { it.stableKey }

internal fun parseNeteaseCollection(root: JsonObject, artists: Boolean, offset: Int): AccountCollectionPage {
    check(root.text("code") == "200") { "网易云收藏目录读取失败，请刷新或重新登录" }
    check(root["data"] is JsonArray) { "网易云收藏目录响应不完整" }
    val rows = root.rows("data")
    val next = if (root.flag("hasMore", "more") && rows.isNotEmpty()) offset + rows.size else null
    return if (artists) AccountCollectionPage(artists = rows.mapNotNull { row ->
        val id = row.text("id").takeIf { (it.toLongOrNull() ?: 0) > 0 } ?: return@mapNotNull null
        CatalogArtist(MusicSource.NETEASE, id, row.text("name"), collectionArtwork(row.text("img1v1Url", "picUrl")),
            albumCount = row.text("albumSize").toIntOrNull())
    }, nextOffset = next) else AccountCollectionPage(albums = rows.mapNotNull { row ->
        val id = row.text("id").takeIf { (it.toLongOrNull() ?: 0) > 0 } ?: return@mapNotNull null
        val singers = row.rows("artists").mapNotNull { singer ->
            singer.text("id").takeIf { (it.toLongOrNull() ?: 0) > 0 }?.let {
                CatalogArtist(MusicSource.NETEASE, it, singer.text("name"))
            }
        }
        CatalogAlbum(MusicSource.NETEASE, id, row.text("name"), singers.joinToString(" / ") { it.name },
            collectionArtwork(row.text("picUrl")), songCount = row.text("size", "songCount").toIntOrNull(), artists = singers)
    }, nextOffset = next)
}

internal fun parseQqCollection(root: JsonObject, artists: Boolean, offset: Int): AccountCollectionPage {
    val response = root["req"] as? JsonObject ?: error("QQ 收藏目录响应不完整")
    check(response.text("code") == "0") { "QQ 收藏目录读取失败，请刷新或重新登录" }
    val data = response["data"] as? JsonObject ?: error("QQ 收藏目录响应不完整")
    check(!data.flag("hide") && data.text("LockFlag").let { it.isBlank() || it == "0" }) { "QQ 收藏目录暂不可访问" }
    val rows = if (artists) data.rows("List") else data.rows("v_list")
    check(data[if (artists) "List" else "v_list"] is JsonArray) { "QQ 收藏目录响应不完整" }
    val next = if (data.flag("HasMore", "hasmore") && rows.isNotEmpty()) offset + rows.size else null
    return if (artists) AccountCollectionPage(artists = rows.mapNotNull { row ->
        val mid = row.text("MID").takeIf(String::isNotBlank) ?: return@mapNotNull null
        CatalogArtist(MusicSource.QQ, mid, row.text("Name"), row.text("AvatarUrl").ifBlank { null })
    }, nextOffset = next) else AccountCollectionPage(albums = rows.mapNotNull { row ->
        val mid = row.text("mid", "albumMid").takeIf(String::isNotBlank) ?: return@mapNotNull null
        val singers = row.rows("v_singer").mapNotNull { s -> s.text("mid").takeIf(String::isNotBlank)?.let {
            CatalogArtist(MusicSource.QQ, it, s.text("name"))
        } }
        CatalogAlbum(MusicSource.QQ, mid, row.text("name"), singers.joinToString(" / ") { it.name },
            "https://y.gtimg.cn/music/photo_new/T002R500x500M000${row.text("pmid").ifBlank { mid }}.jpg",
            songCount = row.text("songnum").toIntOrNull(), artists = singers)
    }, nextOffset = next)
}

internal fun parseKugouFollowedArtists(root: JsonObject): AccountCollectionPage {
    val data = root["data"] as? JsonObject
    val rows = (root["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }
        ?: data?.let { value ->
            check(listOf("lists", "list", "info").any { value[it] is JsonArray }) { "酷狗关注目录响应不完整" }
            value.rows("lists", "list", "info")
        } ?: error("酷狗关注目录响应不完整")
    return AccountCollectionPage(artists = rows.mapNotNull { row ->
        val extra = row["ext_params"] as? JsonObject ?: row["ext"] as? JsonObject ?: row
        val id = row.text("singerid", "singer_id").ifBlank { extra.text("singerid", "singer_id") }
            .takeIf { (it.toLongOrNull() ?: 0) > 0 } ?: return@mapNotNull null
        CatalogArtist(MusicSource.KUGOU, id, row.text("singername", "nickname", "name"),
            row.text("pic", "imgurl", "avatar", "k_pic").ifBlank { extra.text("k_pic") }
                .replace("{size}", "480").ifBlank { null })
    }.distinctBy { it.stableKey })
}
