package com.songguomusic.app.data.remote

import com.songguomusic.app.data.remote.catalog.QqCatalogProvider
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.remote.catalog.qqFileMid
import com.songguomusic.app.data.remote.catalog.qqPlaybackPayFlag
import com.songguomusic.app.data.remote.catalog.qqTrackMid

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PLAYBACK_AVAILABLE_QUALITIES_KEY
import com.songguomusic.app.data.model.PLAYBACK_UNAVAILABLE_QUALITIES_KEY
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.matchesPlatformTrack
import com.songguomusic.app.data.model.nominalBitrate
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.playbackQualityFallbackChain
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.model.withoutResolvedPlaybackQuality
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal data class QqPlaybackCandidate(
    val quality: PlaybackQuality,
    val prefix: String,
    val extension: String,
) {
    fun filename(mediaMid: String): String = "$prefix$mediaMid.$extension"
}

internal fun qqPlaybackCandidates(requested: PlaybackQuality): List<QqPlaybackCandidate> {
    val allowed = playbackQualityFallbackChain(MusicSource.QQ, requested).toSet()
    return listOf(
        QqPlaybackCandidate(PlaybackQuality.JYMASTER, "AI00", "flac"),
        QqPlaybackCandidate(PlaybackQuality.LOSSLESS, "F000", "flac"),
        QqPlaybackCandidate(PlaybackQuality.HIGH, "M800", "mp3"),
        QqPlaybackCandidate(PlaybackQuality.STANDARD, "M500", "mp3"),
        // AAC remains a proven decoder-compatible fallback for the standard tier. It is not
        // represented as QQ's NAC/TL01 option, which stays disabled until a decoder exists.
        QqPlaybackCandidate(PlaybackQuality.STANDARD, "C400", "m4a"),
    ).filter { it.quality in allowed }
}

private const val QQ_VKEY_FAILURE = "QQ 音乐播放地址获取失败，请稍后重试"
private const val QQ_VIP_TERM = "(?:QQ音乐)?(?:绿钻(?:豪华版)?(?:会员)?|(?:超级)?VIP(?:会员)?|会员)(?:用户)?"
private const val QQ_SONG_TERM = "(?:本|此|该|这首)(?:歌曲|曲目)"

// Match an explicit listening restriction on the requested song. An upsell, a quality label,
// a download restriction or an unexplained numeric result does not establish that restriction.
private val qqSubscriptionOnlyTip = Regex(
    "(?:$QQ_SONG_TERM)?(?:仅限|仅支持)$QQ_VIP_TERM(?:完整)?(?:播放|收听)(?:全曲)?" +
        "|(?:$QQ_SONG_TERM)?需(?:要)?(?:开通|成为)?$QQ_VIP_TERM(?:后)?(?:才能|才可|方可)(?:完整)?(?:播放|收听)" +
        "|(?:完整)?(?:播放|收听)(?:$QQ_SONG_TERM|全曲)需(?:要)?(?:开通)?$QQ_VIP_TERM" +
        "|(?:当前账号|您)(?:暂无|没有|无)(?:$QQ_SONG_TERM)?的?${QQ_VIP_TERM}(?:播放|收听)权限",
    RegexOption.IGNORE_CASE,
)

private fun JsonObject.qqVkeyText(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()

// An omitted echo is valid in a one-song request. A value of the wrong type is malformed.
private fun JsonObject.qqVkeyEcho(key: String): String? =
    if (this[key] == null || this[key] == JsonNull) "" else qqVkeyText(key)

private fun JsonObject.qqVkeyCode(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

private fun qqStreamUrl(value: String?, base: HttpUrl? = null): HttpUrl? {
    if (value.isNullOrBlank() || value in setOf("0", "null", "false") || value.startsWith('?') || value.startsWith('#') ||
        value.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    val url = if (value.startsWith("//")) "https:$value".toHttpUrlOrNull()
        else value.toHttpUrlOrNull() ?: base?.resolve(value)
    if (url == null) return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return if (url.isHttps) url else url.toString().replaceFirst("http://", "https://").toHttpUrlOrNull()
}

private data class QqVkeyEntry(val row: JsonObject, val candidate: QqPlaybackCandidate, val standardConfirmed: Boolean) {
    fun failureTip(): String? {
        if (!standardConfirmed) return null
        val result = row.qqVkeyCode("result") ?: return null
        if (result == 0L) return null
        return row.qqVkeyText("tips")?.takeIf { tip ->
            tip.isNotBlank() && tip.length <= 160 && tip.none { it.isISOControl() || it == '<' || it == '>' } && "://" !in tip
        }
    }
}

private fun Song.qqObservedPayFlag(paid: Boolean): Song {
    val metadata = withoutResolvedPlaybackQuality()
    return metadata.copy(
        externalPlaybackUri = null, isTrial = false,
        platformData = metadata.platformData - PLAYBACK_AVAILABLE_QUALITIES_KEY - PLAYBACK_UNAVAILABLE_QUALITIES_KEY +
            ("pay_play" to if (paid) "1" else "0"),
    )
}

internal fun finishQqPlaybackResolution(
    selected: Song,
    detail: Song,
    resolution: RemoteMusicRepository.PlaybackResolution,
    sameCredentials: Boolean,
): RemoteMusicRepository.PlaybackResolution {
    if (!sameCredentials) return RemoteMusicRepository.PlaybackResolution(null, "QQ 音乐账号已变化，请重试")
    if (resolution.song != null || resolution.observedSong != null || resolution.externalStarted) return resolution
    val paid = detail.qqPlaybackPayFlag() ?: return resolution
    if (paid == selected.qqPlaybackPayFlag() || !selected.matchesPlatformTrack(detail)) return resolution
    return resolution.copy(observedSong = detail.qqObservedPayFlag(paid))
}

private const val QQ_DOWNLOAD_DENIED = "当前账号无此曲目完整下载权限"
private const val QQ_DOWNLOAD_PREVIEW = "仅提供 30 秒试听不支持下载"
private const val QQ_DOWNLOAD_ENCRYPTED = "仅提供加密流暂不支持离线下载"

internal fun qqVkeyExpired(response: JsonObject, expectedUin: String?): Boolean {
    if (expectedUin == null || expectedUin == "0") return false
    val reply = response["req_0"] as? JsonObject
    val data = reply?.get("data") as? JsonObject
    return qqAuthDenied(response.qqVkeyCode("code")) || qqAuthDenied(reply?.qqVkeyCode("code")) ||
        qqAuthDenied(data?.qqVkeyCode("retcode")) || data?.qqVkeyCode("uin") == 0L
}

internal fun parseQqPlaybackResponse(
    track: Song,
    requested: PlaybackQuality,
    candidates: List<QqPlaybackCandidate>,
    response: JsonObject,
    expectedUin: String?,
    alternateExpectedUins: Set<String> = emptySet(),
    downloadMode: Boolean = false,
): RemoteMusicRepository.PlaybackResolution {
    val failure = RemoteMusicRepository.PlaybackResolution(null, if (downloadMode) QQ_DOWNLOAD_DENIED else QQ_VKEY_FAILURE)
    if (downloadMode && qqVkeyExpired(response, expectedUin)) return failure.copy(sessionExpired = true)
    val songMid = track.qqTrackMid ?: return failure
    val mediaMid = track.qqFileMid ?: return failure
    val result = response["req_0"] as? JsonObject ?: return failure
    val data = result["data"] as? JsonObject ?: return failure
    val infos = data["midurlinfo"] as? JsonArray ?: return failure
    if (response.qqVkeyCode("code") != 0L || result.qqVkeyCode("code") != 0L ||
        ("retcode" in data && data.qqVkeyCode("retcode") != 0L) ||
        ("verify_type" in data && data.qqVkeyCode("verify_type") != 0L)) return failure

    val uinEcho = data["uin"]
    if (uinEcho != null && uinEcho !is JsonPrimitive) return failure
    val rawReturnedUin = (uinEcho as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    val returnedUin = rawReturnedUin?.let { raw ->
        val normalized = raw.removePrefix("o").trimStart('0')
        if (raw == "0" || normalized.isEmpty()) "0" else normalized
    }
    if (downloadMode && (expectedUin == null || (returnedUin ?: "0") != expectedUin)) return failure
    val acceptedUins = buildSet {
        expectedUin?.let(::add)
        addAll(alternateExpectedUins)
    }
    if (returnedUin != null && returnedUin != "0" && returnedUin !in acceptedUins) return failure
    val sipUrls = (data["sip"] as? JsonArray).orEmpty().mapNotNull {
        (it as? JsonPrimitive)?.takeIf { text -> text.isString }?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
    }
    // Prefer an already-HTTPS domain SIP node over an HTTP or raw-IP node to avoid TLS cert errors.
    val base = sipUrls.firstNotNullOfOrNull { raw ->
        if (raw.startsWith("https://", ignoreCase = true)) qqStreamUrl(raw) else null
    } ?: sipUrls.firstNotNullOfOrNull { raw ->
        val parsed = qqStreamUrl(raw) ?: return@firstNotNullOfOrNull null
        if (parsed.host.any { it.isLetter() }) parsed else null
    } ?: sipUrls.firstNotNullOfOrNull { qqStreamUrl(it) }
    if (downloadMode) {
        val safeBase = sipUrls.asSequence().filter { it.startsWith("https://", true) }
            .mapNotNull { raw ->
                val node = raw.toHttpUrlOrNull() ?: return@mapNotNull null
                if (node.username.isNotEmpty() || node.password.isNotEmpty() || '@' in raw ||
                    runCatching { checkedDownloadUrl(MusicSource.QQ, "probe", node) }.isFailure) return@mapNotNull null
                node
            }.firstOrNull()
        fun downloadUrl(raw: String?): HttpUrl? {
            if (raw.isNullOrBlank() || raw.startsWith('?') || raw.startsWith('#') ||
                raw in setOf("null", "0", "false")) return null
            return runCatching { checkedDownloadUrl(MusicSource.QQ, raw, safeBase) }.getOrNull()
        }
        val rows = infos.filterIsInstance<JsonObject>()
        val previews = rows.mapNotNull { it.qqVkeyText("opi30surl") }.filter(String::isNotBlank)
        // Preview evidence can use HTTP or another CDN. Only purl is a transport candidate.
        val previewRoot = "https://preview.invalid/".toHttpUrl()
        val previewPaths = buildSet {
            for (preview in previews) {
                qqStreamUrl(preview, previewRoot)?.let { add(it.pathSegments) }
                qqStreamUrl(preview, safeBase ?: base)?.let { add(it.pathSegments) }
            }
        }
        var encrypted = false
        for (candidate in qqPlaybackCandidates(requested)) {
            if (candidate !in candidates) continue
            val filename = candidate.filename(mediaMid)
            for (row in rows) {
                if (row.qqVkeyEcho("songmid") != songMid || row.qqVkeyEcho("filename") != filename) continue
                if (row.qqVkeyEcho("ekey") != "") {
                    encrypted = true
                    continue
                }
                if (row.qqVkeyCode("result") != 0L ||
                    ("uin" in row && row.qqVkeyCode("uin")?.toString() != expectedUin)) continue
                val raw = row.qqVkeyText("purl") ?: continue
                val full = downloadUrl(raw) ?: continue
                val served = full.pathSegments.last()
                if (served.matches(Regex("""[A-Z][A-Z0-9]{3}[a-zA-Z0-9]+\.(?:mp3|m4a|flac)""")) && served != filename) continue
                if (raw in previews || full.pathSegments in previewPaths ||
                    full.pathSegments.any { it.contains("preview", ignoreCase = true) }) continue
                return RemoteMusicRepository.PlaybackResolution(
                    track.copy(remoteStreamUrl = full.toString(), isTrial = false, qishuiPlayback = null,
                        remoteHeaders = mapOf("Referer" to "https://y.qq.com/",
                            "User-Agent" to com.songguomusic.app.network.SongHttpClients.API_USER_AGENT))
                        .withPlaybackQuality(requested, candidate.quality),
                    mediaExtension = candidate.extension,
                    mediaSizeBytes = row.qqVkeyCode("size")?.takeIf { it > 0L } ?: 0L,
                )
            }
        }
        return failure.copy(message = when {
            encrypted -> QQ_DOWNLOAD_ENCRYPTED
            previews.isNotEmpty() -> QQ_DOWNLOAD_PREVIEW
            else -> QQ_DOWNLOAD_DENIED
        })
    }
    val allStandard = candidates.all { it.quality == PlaybackQuality.STANDARD }
    val ordered = infos.size == candidates.size && infos.withIndex().all { (index, raw) ->
        val name = (raw as? JsonObject)?.qqVkeyEcho("filename")
        name == "" || name == candidates[index].filename(mediaMid)
    }
    val entries = infos.mapIndexedNotNull { index, raw ->
        val row = raw as? JsonObject ?: return@mapIndexedNotNull null
        val mid = row.qqVkeyEcho("songmid") ?: return@mapIndexedNotNull null
        if (mid.isNotEmpty() && mid != songMid) return@mapIndexedNotNull null
        val name = row.qqVkeyEcho("filename") ?: return@mapIndexedNotNull null
        val candidate = when {
            name.isNotEmpty() -> candidates.firstOrNull { it.filename(mediaMid) == name }
            ordered -> candidates[index]
            else -> candidates.lastOrNull { it.quality == PlaybackQuality.STANDARD }
        } ?: return@mapIndexedNotNull null
        val standard = candidate.quality == PlaybackQuality.STANDARD && (name.isNotEmpty() || ordered || allStandard)
        QqVkeyEntry(row, candidate, standard)
    }.sortedBy { candidates.indexOf(it.candidate) }

    fun url(row: JsonObject, field: String) = qqStreamUrl(row.qqVkeyText(field), base)?.takeIf { it.encodedPath != "/" }
    val previews = entries.mapNotNull { url(it.row, "opi30surl") }
    for ((row, candidate) in entries) {
        if ("result" in row && row.qqVkeyCode("result") != 0L) continue
        // Skip QMC-encrypted streams (non-blank ekey): Media3 cannot decode encrypted QMC bytes,
        // so fall through to the next standard unencrypted candidate (e.g. M800 / M500 / C400).
        if (!row.qqVkeyText("ekey").isNullOrBlank()) continue
        val full = url(row, "purl") ?: continue
        if (full in previews) continue
        return RemoteMusicRepository.PlaybackResolution(
            track.copy(remoteStreamUrl = full.toString(), remoteHeaders = emptyMap(), isTrial = false)
                .withPlaybackQuality(requested, candidate.quality),
        )
    }
    previews.firstOrNull()?.let { preview ->
        return RemoteMusicRepository.PlaybackResolution(
            track.copy(remoteStreamUrl = preview.toString(), remoteHeaders = emptyMap(), isTrial = true)
                .withPlaybackQuality(requested, PlaybackQuality.STANDARD, bitrate = 0L),
            "QQ 音乐当前提供试听片段",
        )
    }

    val accountMatches = expectedUin != null && (returnedUin == null || returnedUin in acceptedUins)
    val standardTips = entries.mapNotNull { it.failureTip() }.distinct()
    val (subscriptionTips, otherTips) = standardTips.partition { tip ->
        qqSubscriptionOnlyTip.matches(tip.filterNot(Char::isWhitespace).trimEnd('。', '！', '!'))
    }
    if (accountMatches && subscriptionTips.isNotEmpty() && otherTips.isEmpty()) {
        return RemoteMusicRepository.PlaybackResolution(
            null, "当前没有这首 QQ 音乐歌曲的 VIP 播放权限", observedSong = track.qqObservedPayFlag(true), vipRequired = true,
        )
    }
    val message = otherTips.firstOrNull() ?: when {
        expectedUin == "0" -> "QQ 音乐暂未提供匿名播放地址，请登录后重试"
        expectedUin == null || returnedUin == "0" -> "QQ 音乐未确认当前登录状态，请重新登录后重试"
        else -> "QQ 音乐暂未向当前账号提供这首歌的播放地址"
    }
    return RemoteMusicRepository.PlaybackResolution(null, message)
}

internal data class KugouHashCandidate(
    val hash: String,
    val quality: PlaybackQuality,
    val apiQuality: String,
    val privilegedQuality: String,
)

private val KUGOU_VIPER_QUALITIES = setOf(
    PlaybackQuality.JYMASTER,
    PlaybackQuality.VIVID,
    PlaybackQuality.SKY,
)

internal fun kugouPlaybackCandidates(
    song: Song,
    fallback: String,
    requested: PlaybackQuality,
): List<KugouHashCandidate> {
    fun exactHash(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
        song.platformData[key]?.trim()?.lowercase()?.takeIf { it.length == 32 }
    }
    val higherHashes = listOf(
        exactHash("res_hash", "ResFileHash", "hash_high", "hash_hires"),
        exactHash("sq_hash", "SQFileHash", "hash_flac", "sqhash"),
        exactHash("hq_hash", "HQFileHash", "hash_320", "320hash"),
    ).mapNotNull { it?.trim()?.lowercase()?.takeIf { value -> value.length == 32 } }.toSet()
    val legacyFallback = fallback.trim().lowercase().takeIf {
        it.length == 32 && it !in higherHashes
    }
    val viperHash = exactHash("res_hash", "ResFileHash", "hash_high", "hash_hires")
        ?: exactHash("sq_hash", "SQFileHash", "hash_flac", "sqhash")
        ?: exactHash("hq_hash", "HQFileHash", "hash_320", "320hash")
        ?: exactHash("file_hash", "FileHash", "hash_128", "hash")
        ?: legacyFallback
    val fields = mapOf(
        // The v5/v6 endpoints derive Viper renditions from the strongest available source hash;
        // the `quality` parameter selects the actual effect tier.
        PlaybackQuality.JYMASTER to listOf(
            Triple(viperHash, "viper_tape", "viper_tape"),
        ),
        PlaybackQuality.VIVID to listOf(
            Triple(viperHash, "viper_clear", "viper_clear"),
        ),
        PlaybackQuality.SKY to listOf(
            Triple(viperHash, "viper_atmos", "viper_atmos"),
        ),
        PlaybackQuality.HI_RES to listOf(
            // Current tracker profiles use `high`; older H5 profiles accept `hires`. Probe both
            // with the same exact ResFileHash before moving down to the SQ resource.
            Triple(exactHash("res_hash", "ResFileHash", "hash_high", "hash_hires"), "high", "high"),
            Triple(exactHash("res_hash", "ResFileHash", "hash_high", "hash_hires"), "hires", "hires"),
        ),
        PlaybackQuality.LOSSLESS to listOf(
            Triple(exactHash("sq_hash", "SQFileHash", "hash_flac", "sqhash"), "flac", "flac"),
        ),
        PlaybackQuality.HIGH to listOf(
            Triple(exactHash("hq_hash", "HQFileHash", "hash_320", "320hash"), "320", "320"),
        ),
        PlaybackQuality.STANDARD to listOf(
            Triple(
                exactHash("file_hash", "FileHash", "hash_128", "hash") ?: legacyFallback,
                "128",
                "128",
            ),
        ),
    )
    // The same media hash can legitimately be requested with a lower compatibility quality. Only
    // de-duplicate identical requests; de-duplicating by hash alone used to remove the 128 fallback
    // whenever a playlist exposed the same hash for HQ and standard, leaving no playable candidate.
    val seen = mutableSetOf<Triple<String, String, String>>()
    val planned = playbackQualityFallbackChain(MusicSource.KUGOU, requested).flatMap { quality ->
        fields[quality].orEmpty().mapNotNull { (rawHash, apiQuality, privilegedQuality) ->
            val normalizedHash = rawHash?.trim()?.lowercase().orEmpty()
            val requestKey = Triple(normalizedHash, apiQuality, privilegedQuality)
            normalizedHash.takeIf { it.length == 32 && seen.add(requestKey) }?.let {
                KugouHashCandidate(it, quality, apiQuality, privilegedQuality)
            }
        }
    }
    if (planned.isNotEmpty()) return planned
    // If a track had no separate 128k file_hash and its remoteId matched hq_hash/sq_hash,
    // requesting STANDARD must still probe that hash at 128 rather than failing with 0 candidates.
    val safeFallback = fallback.trim().lowercase().takeIf { it.length == 32 } ?: viperHash
    return listOfNotNull(safeFallback?.let { KugouHashCandidate(it, PlaybackQuality.STANDARD, "128", "128") })
}

/**
 * QQ / 酷狗的实验性网页端适配器。
 *
 * 只使用平台匿名网页端实际返回的搜索数据和可播放 URL。空 URL、付费、会员、
 * 地域或版权受限内容一律作为不可播放处理，不尝试绕过。
 */
@Singleton
class ExperimentalMusicProviders @Inject internal constructor(
    private val client: OkHttpClient,
    private val json: Json,
    private val accounts: PlatformAccountRepository,
    private val qqCatalog: QqCatalogProvider,
    private val bodianSongs: BodianSongProvider,
) {
    private val qqApiClient by lazy {
        client.newBuilder()
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .authenticator(okhttp3.Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    internal suspend fun search(source: MusicSource, query: String, limit: Int, offset: Int = 0): CatalogPage<Song> =
        when (source) {
            MusicSource.QQ -> searchQq(query, limit, offset)
            MusicSource.KUGOU -> searchKugou(query, limit, offset)
            MusicSource.QISHUI -> searchQishui(query, limit, offset)
            MusicSource.BODIAN -> bodianSongs.searchSongs(query, limit, offset, accounts.cookieOrNull(MusicSource.BODIAN))
            else -> error("该来源不支持在线搜索")
        }

    suspend fun resolve(
        song: Song,
        requestedQuality: PlaybackQuality,
        playbackCookie: String? = null,
        strictQuality: Boolean = false,
        pinAnonymousCookie: Boolean = false,
        dedicatedQqUin: String? = null,
    ): RemoteMusicRepository.PlaybackResolution = when (song.source) {
        MusicSource.QQ -> resolveQq(song, requestedQuality, playbackCookie, pinAnonymousCookie, dedicatedQqUin)
        MusicSource.KUGOU -> resolveKugou(
            song.copy(title = stripAudioFileExtension(song.title)),
            requestedQuality,
            playbackCookie,
            strictQuality = strictQuality,
        )
        MusicSource.QISHUI -> QishuiSongProvider.resolve(
            calls = client,
            json = json,
            song = song,
            requestedQuality = requestedQuality,
            cookie = if (pinAnonymousCookie || playbackCookie != null) playbackCookie
                else accounts.cookieOrNull(MusicSource.QISHUI),
        )
        MusicSource.BODIAN -> bodianSongs.resolvePlayback(
            song = song,
            requested = requestedQuality,
            cookie = playbackCookie ?: accounts.cookieOrNull(MusicSource.BODIAN),
            exactQualityOnly = strictQuality,
        )
        else -> RemoteMusicRepository.PlaybackResolution(song)
    }

    private suspend fun searchQq(query: String, limit: Int, offset: Int): CatalogPage<Song> = withContext(Dispatchers.IO) {
        val cookie = accounts.cookieOrNull(MusicSource.QQ)
        val uin = qqUin(cookie)
        val payload = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", "19")
                put("cv", "1859")
                put("uin", uin)
            })
            put("req", buildJsonObject {
                put("module", "music.search.SearchCgiService")
                put("method", "DoSearchForQQMusicDesktop")
                put("param", buildJsonObject {
                    put("query", query)
                    put("num_per_page", limit)
                    put("page_num", offset.toLong() / limit.coerceAtLeast(1) + 1L)
                    put("search_type", 0)
                })
            })
        }
        val root = postJson(QQ_API, payload, cookie?.let(::qqRequestCookie), coroutineContext[Job])
        parseQqSongSearchPage(root, offset, limit)
    }

    internal suspend fun resolveForDownload(
        song: Song, quality: PlaybackQuality, cookie: String?, expectedUser: String?,
    ): RemoteMusicRepository.PlaybackResolution = when (song.source) {
        MusicSource.QQ -> resolveQq(song, quality, cookie, pinAnonymousCookie = true,
            pinnedUin = expectedUser ?: "0", downloadMode = true)
        MusicSource.QISHUI -> QishuiSongProvider.resolveForDownload(client, json, song, quality, cookie)
        else -> error("该音源暂不支持下载")
    }

    private suspend fun resolveQq(
        song: Song,
        requestedQuality: PlaybackQuality,
        playbackCookie: String?,
        pinAnonymousCookie: Boolean,
        pinnedUin: String?,
        downloadMode: Boolean = false,
    ): RemoteMusicRepository.PlaybackResolution =
        withContext(Dispatchers.IO) {
            val track = try {
                qqCatalog.playbackMetadata(song)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A metadata outage must not prevent an already identified file from playing.
                if (song.qqFileMid == null || song.qqTrackMid == null) {
                    return@withContext RemoteMusicRepository.PlaybackResolution(null, "QQ 音乐歌曲资料暂时无法读取，请重试")
                }
                song
            }
            val songMid = track.qqTrackMid
                ?: return@withContext RemoteMusicRepository.PlaybackResolution(null, "QQ 音乐缺少歌曲标识")
            val mediaMid = track.qqFileMid
                ?: return@withContext RemoteMusicRepository.PlaybackResolution(null, "QQ 音乐未提供这首歌的音频文件信息")
            val songType = track.platformData["songtype"]?.toIntOrNull() ?: 0
            val pinned = pinAnonymousCookie || playbackCookie != null
            val cookie = if (pinned) playbackCookie else accounts.cookieOrNull(MusicSource.QQ)
            val safeCookie = cookie?.let(::qqRequestCookie)?.takeIf(String::isNotBlank)
            val allAccountUins = qqAllUins(cookie)
            if (pinnedUin != null && pinnedUin != "0" && pinnedUin !in allAccountUins) {
                return@withContext RemoteMusicRepository.PlaybackResolution(null, "QQ 音乐账号与凭据不匹配")
            }
            val uin = pinnedUin ?: qqUin(cookie)
            val cookieValues = cookieMap(cookie.orEmpty())
            val musicKey = listOf("qm_keyst", "qqmusic_key", "music_key", "musickey", "strMusicKey", "str_music_key")
                .firstNotNullOfOrNull { key -> cookieValues[key]?.takeIf(String::isNotBlank) }
            val tmeLoginType = when {
                cookieValues["tmeLoginType"] in setOf("1", "2") -> cookieValues["tmeLoginType"]
                cookieValues["login_type"] in setOf("1", "2") -> cookieValues["login_type"]
                musicKey?.startsWith("W_X", ignoreCase = true) == true || !cookieValues["wxuin"].isNullOrBlank() -> "1"
                else -> "2"
            }
            val expectedUin = when {
                cookie == null -> "0"
                musicKey != null && uin != "0" -> uin
                else -> null
            }
            val hasMusicLogin = expectedUin != null && expectedUin != "0"
            val guid = (SecureRandom().nextLong().ushr(1) % 9_000_000_000L + 1_000_000_000L).toString()
            val candidates = qqPlaybackCandidates(requestedQuality)
            val filenames = candidates.map { it.filename(mediaMid) }
            fun buildVkeyPayload(effectiveSongType: Int) = buildJsonObject {
                put("comm", buildJsonObject {
                    put("cv", 0); put("ct", if (hasMusicLogin) 19 else 24); put("format", "json")
                    put("inCharset", "utf-8"); put("outCharset", "utf-8")
                    put("notice", 0); put("platform", "yqq.json"); put("needNewCode", 1); put("uin", uin)
                    if (hasMusicLogin) {
                        put("authst", musicKey)
                        tmeLoginType?.let { put("tmeLoginType", it) }
                    }
                })
                put("req_0", buildJsonObject {
                    put("module", "vkey.GetVkeyServer")
                    put("method", "CgiGetVkey")
                    put("param", buildJsonObject {
                        put("guid", guid)
                        // filename 使用 file.media_mid，官方 vkey 的 songmid 仍必须是歌曲 MID。
                        put("songmid", buildJsonArray { filenames.forEach { add(kotlinx.serialization.json.JsonPrimitive(songMid)) } })
                        put("songtype", buildJsonArray { filenames.forEach { add(kotlinx.serialization.json.JsonPrimitive(effectiveSongType)) } })
                        put("filename", buildJsonArray { filenames.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                        put("uin", uin)
                        put("loginflag", if (hasMusicLogin) 1 else 0)
                        put("platform", "20")
                    })
                })
            }
            fun parse(response: JsonObject): RemoteMusicRepository.PlaybackResolution {
                if (pinnedUin != null && qqVkeyExpired(response, expectedUin)) {
                    return RemoteMusicRepository.PlaybackResolution(null, "QQ 音乐登录已失效", sessionExpired = true)
                }
                return parseQqPlaybackResponse(track, requestedQuality, candidates, response, expectedUin,
                    if (pinnedUin == null) allAccountUins else emptySet(), downloadMode)
            }
            try {
                var response = postJson(QQ_API, buildVkeyPayload(songType), safeCookie, coroutineContext[Job])
                var resolution = parse(response)
                // If track detail failed and songType came from unverified playlist directory metadata,
                // retry once with songtype=0 before failing.
                if (resolution.song == null && !resolution.sessionExpired && !resolution.vipRequired && songType != 0 && track === song) {
                    val retryResponse = postJson(QQ_API, buildVkeyPayload(0), safeCookie, coroutineContext[Job])
                    val retryResolution = parse(retryResponse)
                    if (retryResolution.song != null || retryResolution.vipRequired || retryResolution.sessionExpired) {
                        response = retryResponse
                        resolution = retryResolution
                    }
                }
                if (downloadMode || resolution.sessionExpired) return@withContext resolution
                val current = finishQqPlaybackResolution(song, track, resolution,
                    sameCredentials = pinned || accounts.cookieOrNull(MusicSource.QQ) == cookie)
                if (Log.isLoggable("SongQqPlayback", Log.DEBUG)) {
                    val reply = response["req_0"] as? JsonObject
                    val data = reply?.get("data") as? JsonObject
                    val rows = data?.get("midurlinfo") as? JsonArray
                    val results = rows.orEmpty().take(candidates.size).map { item ->
                        val row = item as? JsonObject
                        val full = !row?.qqVkeyText("purl").isNullOrEmpty()
                        val preview = !row?.qqVkeyText("opi30surl").isNullOrEmpty()
                        "${row?.qqVkeyCode("result")}/$full/$preview"
                    }
                    Log.i("SongQqPlayback", "song=$songMid file=$mediaMid type=$songType login=$hasMusicLogin pay=${track.qqPlaybackPayFlag()} " +
                        "requested=$requestedQuality actual=${current.song?.resolvedPlaybackQuality} trial=${current.song?.isTrial} " +
                        "code=${response.qqVkeyCode("code")}/${reply?.qqVkeyCode("code")}/${data?.qqVkeyCode("retcode")} " +
                        "verify=${data?.qqVkeyCode("verify_type")} result/full/preview=$results")
                }
                current
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                coroutineContext.ensureActive()
                if (error is com.songguomusic.app.data.cache.MetadataResponseException && error.statusCode == 401) {
                    return@withContext RemoteMusicRepository.PlaybackResolution(null, "QQ 音乐登录已失效", sessionExpired = true)
                }
                Log.w("SongguoMusicPlayback", "QQ vkey request failed: ${error.javaClass.simpleName}")
                RemoteMusicRepository.PlaybackResolution(null, QQ_VKEY_FAILURE)
            }
        }

    private suspend fun searchKugou(query: String, limit: Int, offset: Int): CatalogPage<Song> = withContext(Dispatchers.IO) {
        val page = offset.toLong() / limit.coerceAtLeast(1) + 1L
        val cookie = accounts.cookieOrNull(MusicSource.KUGOU)
        val auth = cookieMap(cookie.orEmpty())
        val userId = auth["userid"] ?: auth["UserId"] ?: "-1"
        val token = auth["token"] ?: auth["Token"].orEmpty()
        val mid = auth["kg_mid"] ?: auth["KUGOU_API_MID"] ?: auth["mid"].orEmpty()
        val url = "https://songsearch.kugou.com/song_search_v2".toHttpUrl().newBuilder().apply {
            addQueryParameter("keyword", query)
            addQueryParameter("page", page.toString())
            addQueryParameter("pagesize", limit.toString())
            addQueryParameter("userid", userId)
            addQueryParameter("clientver", "2000")
            addQueryParameter("platform", "WebFilter")
            addQueryParameter("tag", "em")
            addQueryParameter("filter", "2")
            addQueryParameter("iscorrection", "1")
            addQueryParameter("privilege_filter", "0")
            addQueryParameter("filter_ver", "2")
            addQueryParameter("appid", KUGOU_WEB_APPID)
            addQueryParameter("token", token)
            addQueryParameter("mid", mid)
        }.build().toString()
        val root = getJson(
            url,
            referer = "https://www.kugou.com/",
            cookie = cookie?.let(::kugouRequestCookie),
            cancellationJob = coroutineContext[Job],
        )
        parseKugouSongSearchPage(root, offset, limit)
    }

    private suspend fun searchQishui(query: String, limit: Int, offset: Int): CatalogPage<Song> =
        QishuiSongProvider.search(client, json, query, limit, offset)

    private suspend fun resolveKugou(
        song: Song,
        requestedQuality: PlaybackQuality,
        playbackCookie: String? = null,
        strictQuality: Boolean = false,
    ): RemoteMusicRepository.PlaybackResolution =
        withContext(Dispatchers.IO) {
            // Account playlist metadata may be cached for days. Treat its old VIP snapshot only as
            // a final explanation: the current cookie and official URL endpoints remain authoritative.
            val cachedUnplayableReason = song.platformData["unplayable_reason"]
            val resolvedSong = runCatching { accounts.enrichKugouPlaybackSong(song, playbackCookie) }
                .getOrDefault(song)
            coroutineContext.ensureActive()
            val hash = resolvedSong.remoteId
                ?: return@withContext RemoteMusicRepository.PlaybackResolution(null, "酷狗音乐缺少歌曲标识")
            kotlinx.coroutines.withTimeoutOrNull(18_000L) {
            runCatching resolveAttempt@ {
                val cookie = playbackCookie ?: accounts.cookieOrNull(MusicSource.KUGOU)
                val liveVipType = if (playbackCookie == null) {
                    runCatching { accounts.session(MusicSource.KUGOU).first()?.vipType }.getOrNull()
                } else null
                val allCandidates = kugouPlaybackCandidates(resolvedSong, hash, requestedQuality)
                val normalizedRequested = normalizePlaybackQuality(MusicSource.KUGOU, requestedQuality)
                val candidates = if (strictQuality) {
                    allCandidates.filter { it.quality == normalizedRequested }
                } else {
                    allCandidates
                }
                var trialFallback: RemoteMusicRepository.PlaybackResolution? = null
                fun acceptOrDeferTrial(res: RemoteMusicRepository.PlaybackResolution?): RemoteMusicRepository.PlaybackResolution? {
                    if (res?.song == null) return null
                    if (!res.song.isTrial) return res
                    if (trialFallback == null) trialFallback = res
                    return null
                }
                if (cookie != null) {
                    candidates.forEachIndexed { fallbackIndex, candidate ->
                        runCatching {
                            resolveKugouAuthenticated(
                                resolvedSong,
                                candidate,
                                cookie,
                                requestedQuality,
                                fallbackIndex,
                                cancellationJob = coroutineContext[Job],
                            )
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            coroutineContext.ensureActive()
                            Log.w(
                                "SongguoMusicPlayback",
                                "Kugou v5 probe failed quality=${candidate.apiQuality} error=${error.javaClass.simpleName}",
                            )
                        }.getOrNull()?.let(::acceptOrDeferTrial)?.let {
                            return@resolveAttempt it
                        }
                        runCatching {
                            resolveKugouH5(
                                resolvedSong,
                                candidate,
                                cookie,
                                requestedQuality,
                                fallbackIndex,
                                cancellationJob = coroutineContext[Job],
                            )
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            coroutineContext.ensureActive()
                            Log.w(
                                "SongguoMusicPlayback",
                                "Kugou H5 v5 probe failed quality=${candidate.apiQuality} error=${error.javaClass.simpleName}",
                            )
                        }.getOrNull()?.let(::acceptOrDeferTrial)?.let {
                            return@resolveAttempt it
                        }
                        runCatching {
                            resolveKugouPrivileged(
                                resolvedSong,
                                candidate,
                                cookie,
                                requestedQuality,
                                fallbackIndex,
                                liveVipType = liveVipType,
                                cancellationJob = coroutineContext[Job],
                            )
                        }.onFailure { error ->
                            if (error is CancellationException) throw error
                            coroutineContext.ensureActive()
                            Log.w(
                                "SongguoMusicPlayback",
                                "Kugou v6 probe failed quality=${candidate.privilegedQuality} error=${error.javaClass.simpleName}",
                            )
                        }.getOrNull()?.let(::acceptOrDeferTrial)?.let {
                            return@resolveAttempt it
                        }
                    }
                }
                var reason: String? = null
                for ((fallbackIndex, candidate) in candidates.withIndex()) {
                    // The legacy endpoint ignores Viper's quality parameter. Calling it here can
                    // return a regular file and falsely label it as a Super-VIP rendition.
                    if (candidate.quality in KUGOU_VIPER_QUALITIES) continue
                    val root = runCatching {
                        getJson(
                            "https://m.kugou.com/app/i/getSongInfo.php?cmd=playInfo&hash=${encode(candidate.hash)}",
                            referer = "https://www.kugou.com/",
                            cookie = cookie?.let(::kugouRequestCookie),
                            cancellationJob = coroutineContext[Job],
                        )
                    }.onFailure { error ->
                        if (error is CancellationException) throw error
                        coroutineContext.ensureActive()
                        Log.w(
                            "SongguoMusicPlayback",
                            "Kugou legacy probe failed quality=${candidate.apiQuality} error=${error.javaClass.simpleName}",
                        )
                    }.getOrNull() ?: continue
                    val url = root.string("url").orEmpty()
                    logKugouQuality(
                        root = root,
                        requestedQuality = requestedQuality,
                        candidate = candidate,
                        fallbackIndex = fallbackIndex,
                        endpoint = "legacy",
                        url = url.takeIf(String::isNotBlank),
                    )
                    if (url.isNotBlank()) {
                        val artwork = root.string("album_img")?.replace("{size}", "500")?.let(::https)
                        val isTrial = isKugouTrialResponse(root, resolvedSong.durationMs)
                        val bitrate = kugouReportedBitrate(root)
                        val resolvedQuality = inferKugouReportedQuality(root, bitrate, candidate)
                        val legacyRes = RemoteMusicRepository.PlaybackResolution(
                            resolvedSong.copy(
                                // Some Kugou legacy media CDNs still return signed HTTP URLs.
                                // Upgrading them to HTTPS breaks hostname verification.
                                remoteStreamUrl = url,
                                remoteArtworkUrl = artwork ?: resolvedSong.remoteArtworkUrl,
                                durationMs = if (isTrial && resolvedSong.durationMs > 0L) resolvedSong.durationMs
                                else root.long("timeLength")?.times(1_000L)?.takeIf { it > 0 } ?: resolvedSong.durationMs,
                                isTrial = isTrial,
                            ).withPlaybackQuality(
                                requested = requestedQuality,
                                resolved = resolvedQuality,
                                bitrate = bitrate.takeIf { it > 0L } ?: resolvedQuality.nominalBitrate(),
                            ),
                            message = if (isTrial) "酷狗音乐当前提供试听片段" else null,
                        )
                        acceptOrDeferTrial(legacyRes)?.let { return@resolveAttempt it }
                    }
                    reason = root.string("error")?.takeIf(String::isNotBlank) ?: reason
                }
                if (trialFallback != null && !strictQuality) {
                    return@resolveAttempt trialFallback!!
                }
                RemoteMusicRepository.PlaybackResolution(
                    null,
                    reason?.let { "酷狗音乐：$it" }
                        ?: cachedUnplayableReason
                        ?: if (cookie == null) "请先登录酷狗音乐后播放" else "当前酷狗账号没有这首歌的播放权益",
                    vipRequired = cookie != null && reason == null,
                )
            }.getOrElse {
                if (it is CancellationException) throw it
                coroutineContext.ensureActive()
                Log.w("SongguoMusicPlayback", "Kugou playback request failed: ${it.javaClass.simpleName}: ${it.message}")
                RemoteMusicRepository.PlaybackResolution(null, "酷狗音乐播放地址获取失败，请稍后重试")
            }
            } ?: RemoteMusicRepository.PlaybackResolution(null, "酷狗音乐响应超时，请稍后重试")
        }

    private fun postJson(url: String, payload: JsonObject): JsonObject {
        return postJson(url, payload, null)
    }

    private fun postJson(url: String, payload: JsonObject, cookie: String?, cancellationJob: Job? = null): JsonObject {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .apply { cookie?.let { header("Cookie", it) } }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return executeJson(request, cancellationJob)
    }

    private fun getJson(url: String, referer: String, cookie: String? = null, cancellationJob: Job? = null): JsonObject {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", referer)
            .apply { cookie?.let { header("Cookie", it) } }
            .get()
            .build()
        return executeJson(request, cancellationJob)
    }

    private fun executeJson(request: Request, cancellationJob: Job? = null): JsonObject {
        val transport = if (request.url.host == "u.y.qq.com") qqApiClient else client
        val call = transport.newCall(request)
        // A child job observes parent cancellation even while synchronous OkHttp execute() is
        // blocked. Completing it in finally also keeps successful callers from waiting on it.
        val relay = cancellationJob?.let { parent ->
            Job(parent).also { child ->
                child.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
            }
        }
        try {
            cancellationJob?.ensureActive()
            return call.execute().use { response ->
                if (!response.isSuccessful) throw com.songguomusic.app.data.cache.MetadataResponseException(
                    response.code, "HTTP ${response.code}")
                val body = response.body?.string().orEmpty()
                json.parseToJsonElement(body).jsonObject
            }
        } finally {
            relay?.complete()
        }
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
    private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.long(key: String): Long? =
        this[key]?.jsonPrimitive?.longOrNull ?: this[key]?.jsonPrimitive?.contentOrNull?.toLongOrNull()

    private fun resolveKugouAuthenticated(
        song: Song,
        candidate: KugouHashCandidate,
        cookie: String,
        requestedQuality: PlaybackQuality,
        fallbackIndex: Int,
        cancellationJob: Job?,
    ): RemoteMusicRepository.PlaybackResolution? {
        val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: return null
        val edition = auth.edition
        val token = auth.token
        val userId = auth.userId
        val mid = auth.mid
        if (token.isBlank() || userId.isBlank() || mid.isBlank()) return null
        val now = System.currentTimeMillis().div(1000).toString()
        val playbackVersion = if (edition == KugouClientEdition.CONCEPT) "11440" else "11430"
        val protocolVersion = if (edition == KugouClientEdition.CONCEPT) "11436" else playbackVersion
        val params = linkedMapOf(
            "dfid" to auth.dfid, "mid" to mid, "uuid" to "-", "appid" to edition.appId,
            "clientver" to playbackVersion, "clienttime" to now, "token" to token, "userid" to userId,
            "album_id" to song.platformData["album_id"].orEmpty().ifBlank { "0" }, "area_code" to "1",
            "hash" to candidate.hash, "ssa_flag" to "is_fromtrack", "version" to protocolVersion,
            "page_id" to edition.playbackPage, "quality" to candidate.apiQuality,
            "album_audio_id" to song.platformData["album_audio_id"].orEmpty().ifBlank { "0" },
            "behavior" to "play", "pid" to edition.playbackPid, "cmd" to "26", "pidversion" to "3001",
            "IsFreePart" to "0", "ppage_id" to edition.playbackParentPages, "cdnBackup" to "1",
            "kcard" to "0", "module" to "",
        )
        params["key"] = md5(candidate.hash + edition.playbackKeySalt + edition.appId + mid + userId)
        params["signature"] = kugouAndroidSignature(params, "", edition.androidSalt)
        val endpoint = "https://gateway.kugou.com/v5/url".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder().url(endpoint).get().header("Cookie", kugouRequestCookie(cookie))
            .header("User-Agent", KUGOU_UA).header("x-router", "trackercdn.kugou.com")
            .header("dfid", params["dfid"].orEmpty()).header("clienttime", now).header("mid", mid)
            .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build()
        val root = executeJson(request, cancellationJob)
        val playbackUrl = findUrl(root)
        logKugouQuality(
            root = root,
            requestedQuality = requestedQuality,
            candidate = candidate,
            fallbackIndex = fallbackIndex,
            endpoint = "lite_v5",
            url = playbackUrl,
        )
        if (playbackUrl == null) {
            Log.i(
                "SongguoMusicPlayback",
                "Kugou v5 unavailable quality=${candidate.apiQuality} status=${root.string("status")} code=${root.string("error_code") ?: root.string("errcode")} error=${root.string("error")}",
            )
            return null
        }
        val artwork = findString(root, setOf("img", "image", "album_img", "cover"))
            ?.replace("{size}", "500")?.let(::https)
        val isTrial = isKugouTrialResponse(root, song.durationMs)
        val bitrate = kugouReportedBitrate(root)
        val resolvedQuality = inferKugouReportedQuality(root, bitrate, candidate)
        return RemoteMusicRepository.PlaybackResolution(
            song.copy(
                remoteStreamUrl = playbackUrl,
                remoteArtworkUrl = artwork ?: song.remoteArtworkUrl,
                isTrial = isTrial,
            ).withPlaybackQuality(
                requested = requestedQuality,
                resolved = resolvedQuality,
                bitrate = bitrate.takeIf { it > 0L } ?: resolvedQuality.nominalBitrate(),
            ),
            message = if (isTrial) "酷狗音乐当前提供试听片段" else null,
        )
    }

    /** Web/H5 tracker profile used by current Kugou clients when the Lite profile rejects a tier. */
    private fun resolveKugouH5(
        song: Song,
        candidate: KugouHashCandidate,
        cookie: String,
        requestedQuality: PlaybackQuality,
        fallbackIndex: Int,
        cancellationJob: Job?,
    ): RemoteMusicRepository.PlaybackResolution? {
        val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: return null
        val token = auth.token
        val userId = auth.userId
        val mid = auth.mid
        if (token.isBlank() || userId.isBlank() || mid.isBlank()) return null
        val now = System.currentTimeMillis().toString()
        val params = linkedMapOf(
            "srcappid" to KUGOU_H5_SRC_APPID,
            "clientver" to KUGOU_H5_CLIENTVER,
            "clienttime" to now,
            "mid" to mid,
            "uuid" to now,
            "dfid" to auth.dfid,
            "appid" to KUGOU_WEB_APPID,
            "token" to token,
            "userid" to userId,
            "album_id" to song.platformData["album_id"].orEmpty().ifBlank { "0" },
            "area_code" to "1",
            "hash" to candidate.hash,
            "ssa_flag" to "is_fromtrack",
            "version" to "11430",
            "quality" to candidate.apiQuality,
            "album_audio_id" to song.platformData["album_audio_id"].orEmpty().ifBlank { "0" },
            "behavior" to "play",
            "pid" to "2",
            "cmd" to "26",
            "pidversion" to "3001",
            "IsFreePart" to "0",
            "cdnBackup" to "1",
            "module" to "",
        )
        params["key"] = md5(candidate.hash + KUGOU_SIGN_KEY_SALT + KUGOU_WEB_APPID + mid + userId)
        val signText = params.entries.sortedBy { it.key }.joinToString("") { "${it.key}=${it.value}" }
        params["signature"] = md5(KUGOU_H5_SIGN + signText + KUGOU_H5_SIGN)
        val endpoint = "https://gateway.kugou.com/v5/url".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder()
            .url(endpoint)
            .get()
            .header("Referer", "https://www.kugou.com/")
            .header("User-Agent", KUGOU_H5_UA)
            .header("x-router", "trackercdn.kugou.com")
            .header("Cookie", kugouRequestCookie(cookie))
            .build()
        val root = executeJson(request, cancellationJob)
        val playbackUrl = findUrl(root)
        logKugouQuality(
            root = root,
            requestedQuality = requestedQuality,
            candidate = candidate,
            fallbackIndex = fallbackIndex,
            endpoint = "h5_v5",
            url = playbackUrl,
        )
        if (playbackUrl == null) return null
        val artwork = findString(root, setOf("img", "image", "album_img", "cover"))
            ?.replace("{size}", "500")?.let(::https)
        val isTrial = isKugouTrialResponse(root, song.durationMs)
        val bitrate = kugouReportedBitrate(root)
        val resolvedQuality = inferKugouReportedQuality(root, bitrate, candidate)
        return RemoteMusicRepository.PlaybackResolution(
            song.copy(
                remoteStreamUrl = playbackUrl,
                remoteArtworkUrl = artwork ?: song.remoteArtworkUrl,
                isTrial = isTrial,
            ).withPlaybackQuality(
                requested = requestedQuality,
                resolved = resolvedQuality,
                bitrate = bitrate.takeIf { it > 0L } ?: resolvedQuality.nominalBitrate(),
            ),
            message = if (isTrial) "酷狗音乐当前提供试听片段" else null,
        )
    }

    private fun resolveKugouPrivileged(
        song: Song,
        candidate: KugouHashCandidate,
        cookie: String,
        requestedQuality: PlaybackQuality,
        fallbackIndex: Int,
        liveVipType: Int? = null,
        cancellationJob: Job?,
    ): RemoteMusicRepository.PlaybackResolution? {
        val values = cookieMap(cookie)
        val auth = runCatching { kugouAuth(cookie) }.getOrNull() ?: return null
        val edition = auth.edition
        val token = auth.token
        val userId = auth.userId
        val mid = auth.mid
        if (token.isBlank() || userId.isBlank() || mid.isBlank()) return null
        val nowMs = System.currentTimeMillis()
        val now = nowMs.div(1_000).toString()
        val dfid = auth.dfid
        val albumAudioId = song.platformData["album_audio_id"]
            ?: song.platformData["audio_id"] ?: "0"
        val cookieVip = values["vip_type"] ?: values["vipType"]
        val vipType = when {
            liveVipType != null && liveVipType > 0 -> liveVipType.toString()
            !cookieVip.isNullOrBlank() -> cookieVip
            else -> "0"
        }
        val body = buildJsonObject {
            put("area_code", "1"); put("behavior", "play")
            put("qualities", buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive(candidate.privilegedQuality))
            })
            put("resource", buildJsonObject {
                put("album_audio_id", albumAudioId); put("collect_list_id", "3")
                put("collect_time", nowMs); put("hash", candidate.hash); put("id", 0)
                put("page_id", 1); put("type", "audio")
            })
            put("token", token)
            put("tracker_param", buildJsonObject {
                put("all_m", 1); put("auth", ""); put("is_free_part", 0)
                put("key", md5(candidate.hash + edition.playbackKeySalt + edition.appId + mid + userId))
                put("module_id", 0); put("need_climax", 1); put("need_xcdn", 1); put("open_time", "")
                put("pid", edition.playbackPid); put("pidversion", "3001"); put("priv_vip_type", vipType)
                put("viptoken", values["vip_token"] ?: values["viptoken"].orEmpty())
            })
            put("userid", userId)
            put("vip", vipType)
        }
        val params = linkedMapOf(
            "dfid" to dfid, "mid" to mid, "uuid" to "-", "appid" to edition.appId,
            "clientver" to edition.clientVersion, "clienttime" to now, "token" to token, "userid" to userId,
        )
        params["signature"] = kugouAndroidSignature(params, body.toString(), edition.androidSalt)
        val endpoint = "https://tracker.kugou.com/v6/priv_url".toHttpUrl().newBuilder().apply {
            params.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        val request = Request.Builder().url(endpoint).post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Cookie", kugouRequestCookie(cookie)).header("User-Agent", KUGOU_UA).header("dfid", dfid)
            .header("clienttime", now).header("mid", mid).header("kg-rc", "1")
            .header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").build()
        val root = executeJson(request, cancellationJob)
        val statusOk = (root.long("status") ?: 1L) == 1L && (root.long("error_code") ?: root.long("errcode") ?: 0L) == 0L
        val playbackUrl = if (statusOk) findUrl(root) else null
        logKugouQuality(
            root = root,
            requestedQuality = requestedQuality,
            candidate = candidate,
            fallbackIndex = fallbackIndex,
            endpoint = "priv_v6",
            url = playbackUrl,
        )
        if (playbackUrl == null) {
            Log.i(
                "SongguoMusicPlayback",
                "Kugou v6 unavailable status=${root.string("status")} code=${root.string("error_code") ?: root.string("errcode")} error=${root.string("error")}",
            )
            return null
        }
        val artwork = findString(root, setOf("img", "image", "album_img", "cover"))
            ?.replace("{size}", "500")?.let(::https)
        val isTrial = isKugouTrialResponse(root, song.durationMs)
        val bitrate = kugouReportedBitrate(root)
        val resolvedQuality = inferKugouReportedQuality(root, bitrate, candidate)
        return RemoteMusicRepository.PlaybackResolution(
            song.copy(
                remoteStreamUrl = playbackUrl,
                remoteArtworkUrl = artwork ?: song.remoteArtworkUrl,
                isTrial = isTrial,
            ).withPlaybackQuality(
                requested = requestedQuality,
                resolved = resolvedQuality,
                bitrate = bitrate.takeIf { it > 0L } ?: resolvedQuality.nominalBitrate(),
            ),
            message = if (isTrial) "酷狗音乐当前提供试听片段" else null,
        )
    }

    /** Extracts playback URL from both v5/url (`data` object/root) and v6/priv_url (`data` array). */
    internal fun findUrl(element: kotlinx.serialization.json.JsonElement): String? =
        extractKugouPlaybackUrl(element)

    private fun findString(element: kotlinx.serialization.json.JsonElement, keys: Set<String>): String? = when (element) {
        is JsonObject -> keys.firstNotNullOfOrNull { key ->
            (element[key] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        } ?: element.values.firstNotNullOfOrNull { findString(it, keys) }
        is JsonArray -> element.firstNotNullOfOrNull { findString(it, keys) }
        else -> null
    }

    private fun findLong(element: kotlinx.serialization.json.JsonElement, keys: Set<String>): Long? = when (element) {
        is JsonObject -> keys.firstNotNullOfOrNull { key ->
            val prim = element[key] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            prim.longOrNull ?: prim.contentOrNull?.toLongOrNull()
        } ?: element.values.firstNotNullOfOrNull { findLong(it, keys) }
        is JsonArray -> element.firstNotNullOfOrNull { findLong(it, keys) }
        else -> null
    }

    private fun isKugouTrialResponse(root: JsonObject, fullDurationMs: Long): Boolean =
        detectKugouTrialResponse(root, fullDurationMs)

    private fun kugouReportedBitrate(root: JsonObject): Long {
        val raw = findLong(root, setOf("bitrate", "bitRate", "bit_rate", "Bitrate", "BitRate", "br")) ?: 0L
        return if (raw in 1L..9_999L) raw * 1_000L else raw
    }

    private fun inferKugouReportedQuality(
        root: JsonObject,
        bitrate: Long,
        candidate: KugouHashCandidate,
    ): PlaybackQuality {
        val reported = findString(
            root,
            setOf("quality", "quality_level", "qualityLevel", "level"),
        )?.trim()?.lowercase()
        val ext = findString(root, setOf("extName", "ext_name", "format", "file_type", "ext"))?.trim()?.lowercase()
        val mapped = when (reported) {
            "viper_tape", "jymaster", "master" -> PlaybackQuality.JYMASTER
            "viper_clear", "viper_super", "clear" -> PlaybackQuality.VIVID
            "viper_atmos", "atmos", "panorama" -> PlaybackQuality.SKY
            "high", "hires", "hi_res", "hi-res", "res" -> PlaybackQuality.HI_RES
            "flac", "lossless", "sq" -> PlaybackQuality.LOSSLESS
            "320", "exhigh", "hq" -> PlaybackQuality.HIGH
            "128", "standard", "normal", "std" -> PlaybackQuality.STANDARD
            else -> null
        }
        if (mapped != null) return mapped
        // Guard against silent tracker downgrade (e.g. requesting FLAC/Viper but receiving 128k MP3).
        if (ext == "mp3" && bitrate in 1L..192_000L && candidate.quality.rank > PlaybackQuality.STANDARD.rank) {
            return PlaybackQuality.STANDARD
        }
        if (ext == "mp3" && bitrate in 240_000L..360_000L && candidate.quality.rank > PlaybackQuality.HIGH.rank) {
            return PlaybackQuality.HIGH
        }
        return candidate.quality
    }

    private fun logKugouQuality(
        root: JsonObject,
        requestedQuality: PlaybackQuality,
        candidate: KugouHashCandidate,
        fallbackIndex: Int,
        endpoint: String,
        url: String?,
    ) {
        val reported = findString(root, setOf("quality", "quality_level", "qualityLevel", "level"))
        val codec = findString(root, setOf("format", "file_type", "ext", "codec"))
        val bitrate = kugouReportedBitrate(root)
        val host = url?.toHttpUrlOrNull()?.host.orEmpty().ifBlank { "none" }
        Log.i(
            "SongguoMusicQuality",
            "event=resolve source=KUGOU requested=${requestedQuality.name} " +
                "candidate=${candidate.quality.name} apiQuality=${candidate.apiQuality} " +
                "fallbackIndex=$fallbackIndex endpoint=$endpoint reportedLevel=${reported ?: "none"} " +
                "reportedBr=$bitrate codec=${codec ?: "none"} " +
                "status=${root.string("status") ?: "none"} " +
                "errorCode=${root.string("error_code") ?: root.string("errcode") ?: "none"} " +
                "urlPresent=${url != null} urlHost=$host authPresent=true " +
                "result=${if (url == null) "unavailable" else "available"}",
        )
    }

    private fun qqUin(cookie: String?): String {
        val values = cookieMap(cookie.orEmpty())
        return listOf("musicid", "uin", "qqmusic_uin", "wxuin", "userid").firstNotNullOfOrNull { key ->
            values[key]?.trim()?.removePrefix("o")?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
                ?.trimStart('0')?.takeIf(String::isNotEmpty)
        } ?: "0"
    }

    private fun qqAllUins(cookie: String?): Set<String> {
        val values = cookieMap(cookie.orEmpty())
        return listOf("musicid", "uin", "qqmusic_uin", "wxuin", "userid").mapNotNull { key ->
            values[key]?.trim()?.removePrefix("o")?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
                ?.trimStart('0')?.takeIf(String::isNotEmpty)
        }.toSet()
    }

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
    private fun md5(value: String) = MessageDigest.getInstance("MD5").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private fun https(value: String): String =
        if (value.startsWith("http://")) "https://${value.removePrefix("http://")}" else value

    private companion object {
        const val QQ_API = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        const val KUGOU_UA = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi"
        const val KUGOU_WEB_APPID = "1014"
        const val KUGOU_H5_SRC_APPID = "2919"
        const val KUGOU_H5_CLIENTVER = "20000"
        const val KUGOU_SIGN_KEY_SALT = "57ae12eb6890223e355ccfcb74edf70d"
        const val KUGOU_H5_SIGN = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
        const val KUGOU_H5_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}

/**
 * Pure parser for Kugou v5/url (`data` object/root) and v6/priv_url (`data` array with
 * `info.url` / `relate_goods[*].info.url`).
 */
internal fun extractKugouPlaybackUrl(element: kotlinx.serialization.json.JsonElement): String? {
    val root = element as? JsonObject ?: return null
    fun pick(container: JsonObject?): String? {
        if (container == null) return null
        return listOf("url", "play_url", "backupUrl", "play_backup_url", "backup_url")
            .firstNotNullOfOrNull { key ->
                when (val value = container[key]) {
                    is JsonArray -> value.firstNotNullOfOrNull {
                        (it as? JsonPrimitive)?.contentOrNull
                    }
                    is JsonPrimitive -> value.contentOrNull
                    else -> null
                }?.replace("\\/", "/")?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            }
    }
    pick(root)?.let { return it }
    when (val data = root["data"]) {
        is JsonObject -> pick(data)?.let { return it }
        is JsonArray -> {
            for (entry in data) {
                val obj = entry as? JsonObject ?: continue
                pick(obj)?.let { return it }
                pick(obj["info"] as? JsonObject)?.let { return it }
                (obj["relate_goods"] as? JsonArray)?.forEach { related ->
                    val relObj = related as? JsonObject ?: return@forEach
                    pick(relObj)?.let { return it }
                    pick(relObj["info"] as? JsonObject)?.let { return it }
                }
            }
        }
        else -> Unit
    }
    return null
}

/**
 * Detects Kugou 60-second trial clips across `v5/url`, `h5_v5`, `v6/priv_url`, and legacy
 * `getSongInfo.php` responses (`is_free_part`, `free_part`, `fail_process == 4`, or clipped duration).
 */
internal fun detectKugouTrialResponse(root: JsonObject, fullDurationMs: Long): Boolean {
    fun scanLong(el: kotlinx.serialization.json.JsonElement, keys: Set<String>): Long? = when (el) {
        is JsonObject -> keys.firstNotNullOfOrNull { key ->
            val prim = el[key] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
            prim.longOrNull ?: prim.contentOrNull?.toLongOrNull()
        } ?: el.values.firstNotNullOfOrNull { scanLong(it, keys) }
        is JsonArray -> el.firstNotNullOfOrNull { scanLong(it, keys) }
        else -> null
    }
    if ((scanLong(root, setOf("is_free_part", "free_part", "isFreePart")) ?: 0L) == 1L) return true
    if ((scanLong(root, setOf("fail_process")) ?: 0L) == 4L) return true
    val reportedSec = scanLong(root, setOf("timeLength", "time_length", "timelength")) ?: 0L
    if (reportedSec in 15L..90L && fullDurationMs >= 100_000L && reportedSec * 1_000L < fullDurationMs - 30_000L) {
        return true
    }
    return false
}
