package com.songguomusic.app.data.remote

import android.util.Log
import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.QishuiPlaybackSession
import com.songguomusic.app.data.model.defaultPlaybackQuality
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.playbackQualityLongLabel
import com.songguomusic.app.data.model.playbackQualityOptions
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQualityAvailability
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal object QishuiSongProvider {
    const val AUDIO_UNAVAILABLE = "汽水音乐暂未提供这首歌曲的播放地址"
    const val ENCRYPTED_ONLY_UNAVAILABLE = "汽水音乐暂未提供当前账号与设备可用的播放授权"
    internal const val QISHUI_STREAM_TYPE_KEY = "qishui_stream_type"
    internal const val QISHUI_FULL_DURATION_MS_KEY = "qishui_full_duration_ms"
    private const val QUALITY_LOG_TAG = "SongguoMusicQuality"
    private const val MAX_AUDIO_BYTES = 128L * 1024L * 1024L
    private const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"

    private const val TRACK_V2_EMPTY_COOLDOWN_MS = 5 * 60_000L
    private const val TRACK_V2_FAILURE_THRESHOLD = 3
    @Volatile private var trackV2CooldownUntilMs = 0L
    @Volatile private var trackV2ConsecutiveFailures = 0

    internal fun resetTrackV2CooldownForTest() {
        trackV2CooldownUntilMs = 0L
        trackV2ConsecutiveFailures = 0
    }

    private val searchEndpoint = "https://api-vehicle.volcengine.com/v2/search/type".toHttpUrl()
    private val authorizedPlaybackEndpoint = "https://api.qishui.com/luna/track".toHttpUrl()
    private val trackV2PlaybackEndpoint = "https://api.qishui.com/luna/h5/track_v2".toHttpUrl()
    private val primaryPlaybackEndpoint = "https://api.qishui.com/luna/h5/seo_track".toHttpUrl()
    private val fallbackPlaybackEndpoint = "https://beta-luna.douyin.com/luna/h5/seo_track".toHttpUrl()
    private val allowedMediaDomains = listOf(
        "qishui.com", "douyinvod.com", "byteimg.com", "bytegecko.com",
        "zjcdn.com", "pstatp.com", "snssdk.com",
    )
    private val allowedPlayerInfoDomains = listOf(
        "qishui.com", "douyin.com", "douyinvod.com", "volcengineapi.com",
        "bytevcloudapi.com", "snssdk.com", "bytedanceapi.com",
    )

    suspend fun search(calls: Call.Factory, json: Json, query: String, limit: Int, offset: Int): CatalogPage<Song> {
        val size = limit.coerceIn(1, 30)
        val start = offset.coerceAtLeast(0)
        val url = searchEndpoint.newBuilder()
            .addQueryParameter("keyword", query)
            .addQueryParameter("search_type", "music")
            .addQueryParameter("limit", size.toString())
            .addQueryParameter("real_offset", start.toString())
            .addQueryParameter("search_source", "qishui")
            .build()
        val request = Request.Builder().url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "SongguoMusic")
            .build()
        return calls.newCall(request).readCancellable { response ->
            if (!response.isSuccessful) throw CatalogLoadException("汽水音乐搜索失败（HTTP ${response.code}）")
            val root = try {
                json.parseToJsonElement(response.body.string()) as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: throw CatalogLoadException("汽水音乐返回的歌曲搜索结果不完整，请重试")
            parseQishuiSongSearchPage(root, start, size)
        }
    }

    fun playbackUnavailableReason(song: Song): String? = when {
        song.source != MusicSource.QISHUI -> null
        song.remoteId?.let(::isQishuiCatalogId) != true -> "缺少有效的汽水曲目标识，无法定位这首歌"
        else -> null
    }

    // Never let an automatic redirect carry a manually supplied Cookie to another origin.
    private var cachedPlaybackSource: OkHttpClient? = null
    private var cachedPlaybackBuilt: OkHttpClient? = null

    internal fun playbackClient(client: OkHttpClient): OkHttpClient {
        synchronized(this) {
            if (cachedPlaybackSource === client) {
                cachedPlaybackBuilt?.let { return it }
            }
            return client.newBuilder()
                .cookieJar(CookieJar.NO_COOKIES)
                .authenticator(Authenticator.NONE)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
                .also {
                    cachedPlaybackSource = client
                    cachedPlaybackBuilt = it
                }
        }
    }

    private const val DOWNLOAD_ENCRYPTED = "该曲目当前仅提供加密在线流，不支持离线下载"
    private const val DOWNLOAD_PREVIEW = "该曲目当前仅提供试听片段，不支持离线下载"

    suspend fun resolveForDownload(
        calls: OkHttpClient, json: Json, song: Song, requestedQuality: PlaybackQuality, cookie: String?,
    ) = resolve(calls, json, song, requestedQuality, cookie, plainOnly = true)

    /** The account endpoint must grant this track. A VIP profile alone grants no media. */
    suspend fun resolve(
        calls: OkHttpClient,
        json: Json,
        song: Song,
        requestedQuality: PlaybackQuality = defaultPlaybackQuality(MusicSource.QISHUI),
        cookie: String? = null,
        plainOnly: Boolean = false,
    ): RemoteMusicRepository.PlaybackResolution {
        playbackUnavailableReason(song)?.let { reason ->
            return RemoteMusicRepository.PlaybackResolution(song = null, message = reason)
        }
        if (song.source != MusicSource.QISHUI) return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE)
        val trackId = requireNotNull(song.remoteId)
        val client = playbackClient(calls)
        val normalizedQuality = normalizePlaybackQuality(MusicSource.QISHUI, requestedQuality)
        val authCookie = cookie?.trim()?.takeIf(String::isNotBlank)
        val attempts = buildList {
            if (authCookie != null) add(authorizedPlaybackEndpoint to authCookie)
            if (plainOnly || System.currentTimeMillis() >= trackV2CooldownUntilMs) {
                add(trackV2PlaybackEndpoint to authCookie)
            }
            add(primaryPlaybackEndpoint to authCookie)
            if (!plainOnly) add(fallbackPlaybackEndpoint to null)
        }
        var best: RemoteMusicRepository.PlaybackResolution? = null
        var downloadSong = song
        val scan = if (plainOnly) DownloadScan() else null
        var receivedTrack = false
        var encrypted = false
        var trial = false
        // A verified track may describe the full recording even if all its streams are protected.
        fun confirmDuration(durationMs: Long?) {
            if (durationMs == null || durationMs !in 1L..86_400_000L ||
                (!downloadSong.isTrial && durationMs <= downloadSong.durationMs)) return
            downloadSong = song.copy(durationMs = durationMs, isTrial = false)
            val previous = best?.song ?: return
            if (previous.durationMs + durationTolerance(durationMs) < durationMs) {
                best = null
                trial = true
            }
        }
        if (plainOnly) confirmDuration(song.platformData[QISHUI_FULL_DURATION_MS_KEY]?.toLongOrNull())
        fun consider(result: RemoteMusicRepository.PlaybackResolution?) {
            if (result?.message == ENCRYPTED_ONLY_UNAVAILABLE) encrypted = true
            if (result?.message == DOWNLOAD_PREVIEW) trial = true
            val item = result?.song ?: return
            val rank = item.resolvedPlaybackQuality?.rank ?: return
            if (!item.isTrial && item.qishuiPlayback == null && rank <= normalizedQuality.rank &&
                rank > (best?.song?.resolvedPlaybackQuality?.rank ?: 0)) {
                best = result
                confirmDuration(item.durationMs)
            }
        }
        var lastResolution: RemoteMusicRepository.PlaybackResolution? = null
        var preview: RemoteMusicRepository.PlaybackResolution? = null
        var encryptedOnly: RemoteMusicRepository.PlaybackResolution? = null
        for ((endpoint, endpointCookie) in attempts) {
            if (endpoint == fallbackPlaybackEndpoint && (preview != null || encryptedOnly != null)) break
            val url = endpoint.newBuilder()
                .addQueryParameter("device_platform", "web")
                .addQueryParameter("track_id", trackId)
                .apply {
                    if (endpoint == authorizedPlaybackEndpoint) {
                        addQueryParameter("aid", "386088")
                        addQueryParameter("media_type", "track")
                    } else addQueryParameter("id", trackId)
                }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json,text/plain,*/*")
                .header("User-Agent", WEB_USER_AGENT)
                .apply {
                    // Only attach Qishui cookies to first-party api.qishui.com.
                    if (endpointCookie != null && endpoint.host == "api.qishui.com") {
                        header("Cookie", endpointCookie)
                    }
                }
                .get()
                .build()
            var playerInfoFallbackUrl: String? = null
            var observedRoot: JsonObject? = null
            var terminal = false
            val parsed = try {
                client.newCall(request).readCancellable { response ->
                    val code = response.code
                    if (!response.isSuccessful) {
                        terminal = code == 401 || code == 403 || code == 429
                        logResolution(
                            trackId = trackId, host = endpoint.host, path = endpoint.encodedPath,
                            httpCode = code, requested = normalizedQuality,
                            resolved = null, bitrate = null, codec = null, preview = false,
                            authPresent = endpointCookie != null, result = "http_error",
                        )
                        val message = when (code) {
                            429 -> "汽水音乐请求频率受限，请稍后重试"
                            else -> "汽水音乐播放地址获取失败（HTTP $code）"
                        }
                        return@readCancellable RemoteMusicRepository.PlaybackResolution(null, message,
                            sessionExpired = code == 401 && endpoint == authorizedPlaybackEndpoint && endpointCookie != null)
                    }
                    val body = response.body.string()
                    val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    if (root == null) {
                        if (!plainOnly && endpoint == trackV2PlaybackEndpoint) {
                            val failures = ++trackV2ConsecutiveFailures
                            if (body.isBlank() || failures >= TRACK_V2_FAILURE_THRESHOLD) {
                                trackV2CooldownUntilMs = System.currentTimeMillis() + TRACK_V2_EMPTY_COOLDOWN_MS
                            }
                        }
                        logResolution(
                            trackId = trackId, host = endpoint.host, path = endpoint.encodedPath,
                            httpCode = code, requested = normalizedQuality,
                            resolved = null, bitrate = null, codec = null, preview = false,
                            authPresent = endpointCookie != null, result = "invalid_json",
                        )
                        return@readCancellable RemoteMusicRepository.PlaybackResolution(null, "汽水音乐返回的播放资料不完整，请重试")
                    }
                    if (!plainOnly && endpoint == trackV2PlaybackEndpoint) {
                        trackV2CooldownUntilMs = 0L
                        trackV2ConsecutiveFailures = 0
                    }
                    trackRejection(song, root, requireReceipt = endpoint == authorizedPlaybackEndpoint)?.let { rejection ->
                        terminal = rejection.observedSong != null
                        logResolution(
                            trackId = trackId, host = endpoint.host, path = endpoint.encodedPath,
                            httpCode = code, requested = normalizedQuality, resolved = null,
                            bitrate = null, codec = null, preview = false, authPresent = endpointCookie != null,
                            result = if (terminal) "rejected" else "incomplete",
                        )
                        return@readCancellable rejection
                    }
                    observedRoot = root
                    val stats = inspectTrackPlayerStats(root, json, scan)
                    if (plainOnly) {
                        receivedTrack = true
                        if (stats.previewOnly) {
                            return@readCancellable RemoteMusicRepository.PlaybackResolution(null, DOWNLOAD_PREVIEW)
                        }
                    }
                    val tp = (root["track_player"] as? JsonObject)
                        ?: ((root["seo_track"] as? JsonObject)?.get("track_player") as? JsonObject)
                    playerInfoFallbackUrl = tp?.primitiveText("url_player_info")?.takeIf(::isAllowedPlayerInfoUrl)
                    parseValidatedTrack(downloadSong, normalizedQuality, root, json,
                        accountGrant = !plainOnly && endpoint == authorizedPlaybackEndpoint && endpointCookie != null,
                        plainOnly = plainOnly,
                        scan = scan,
                    ).also { resolution ->
                        val resolvedSong = resolution.song
                        logResolution(
                            trackId = trackId,
                            host = endpoint.host,
                            path = endpoint.encodedPath,
                            httpCode = code,
                            requested = normalizedQuality,
                            resolved = resolvedSong?.platformData?.get("playback_resolved_quality"),
                            bitrate = resolvedSong?.platformData?.get("playback_quality_bitrate")?.toLongOrNull(),
                            codec = resolvedSong?.platformData?.get(QISHUI_STREAM_TYPE_KEY),
                            preview = resolvedSong?.isTrial == true,
                            authPresent = endpointCookie != null,
                            result = when {
                                scan != null && resolution.message == null && resolvedSong == null -> "pending"
                                resolvedSong?.qishuiPlayback != null -> "authorized_aac"
                                resolvedSong != null -> "available"
                                else -> "unavailable"
                            },
                            modelType = stats.modelType,
                            videoDurMs = stats.videoDurationMs,
                            trackDurMs = stats.trackDurationMs,
                            plainCount = stats.plainCount,
                            encryptedCount = stats.encryptedCount,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                logResolution(
                    trackId = trackId, host = endpoint.host, path = endpoint.encodedPath,
                    httpCode = 0, requested = normalizedQuality,
                    resolved = null, bitrate = null, codec = null, preview = false,
                    authPresent = endpointCookie != null, result = "transport_error",
                )
                RemoteMusicRepository.PlaybackResolution(null, "汽水音乐连接失败，请稍后重试")
            }
            if (terminal) return parsed
            if (plainOnly) {
                if (!receivedTrack) lastResolution = parsed
                consider(parsed)
                val info = playerInfoFallbackUrl
                if (info != null && observedRoot != null) {
                    consider(resolveFromPlayerInfoUrl(client, json, downloadSong, normalizedQuality, observedRoot, info,
                        plainOnly = true, scan = scan))
                }
                continue
            }
            val parsedSong = parsed.song
            val parsedRank = parsedSong?.platformData?.get("playback_resolved_quality")
                ?.let { runCatching { PlaybackQuality.valueOf(it) }.getOrNull()?.rank }
            if (parsedSong != null && !parsedSong.isTrial &&
                (parsedRank == null || parsedRank >= normalizedQuality.rank || playerInfoFallbackUrl == null || observedRoot == null)
            ) {
                return parsed
            }
            val extra = if (playerInfoFallbackUrl != null && observedRoot != null) {
                resolveFromPlayerInfoUrl(
                    calls = client,
                    json = json,
                    song = song,
                    requestedQuality = normalizedQuality,
                    root = observedRoot,
                    playerInfoUrl = playerInfoFallbackUrl!!,
                )
            } else null
            if (parsedSong != null && !parsedSong.isTrial) {
                val extraSong = extra?.song
                val extraRank = extraSong?.platformData?.get("playback_resolved_quality")
                    ?.let { runCatching { PlaybackQuality.valueOf(it) }.getOrNull()?.rank }
                return if (extra != null && extraSong != null && !extraSong.isTrial &&
                    (extraRank ?: -1) > (parsedRank ?: -1)
                ) extra else parsed
            }
            if (extra?.song?.isTrial == false) return extra
            preview = preview ?: parsed.takeIf { it.song?.isTrial == true } ?: extra?.takeIf { it.song?.isTrial == true }
            val result = extra ?: parsed
            if (result.message == ENCRYPTED_ONLY_UNAVAILABLE) encryptedOnly = result
            lastResolution = result
            if (endpoint == primaryPlaybackEndpoint && result.observedSong != null) break
        }
        if (plainOnly && !receivedTrack && lastResolution != null) return lastResolution
        // A later endpoint can disqualify even an exact-quality match. Select only after closure
        // so independent alternatives from the same response are still available.
        if (scan != null) {
            val rejected = scan.rejectedPaths()
            scan.durations.forEach { confirmDuration(it(rejected)) }
            scan.batches.forEach { batch ->
                consider(buildPlayableResolution(downloadSong, normalizedQuality, batch.track, batch.candidates,
                    fullDuration(downloadSong, batch.track), plainOnly = true, previewPaths = rejected))
            }
        }
        if (plainOnly) return best ?: RemoteMusicRepository.PlaybackResolution(null, when {
            encrypted -> DOWNLOAD_ENCRYPTED
            trial -> DOWNLOAD_PREVIEW
            else -> "当前账号无此曲目完整下载权限"
        })
        return preview ?: encryptedOnly ?: lastResolution ?: RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE)
    }

    internal fun isAllowedPlayerInfoUrl(raw: String?): Boolean {
        if (raw.isNullOrBlank() || raw.length > 65536 || raw.any { it.code < 0x21 || it.code > 0x7e }) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.port != 443 || url.fragment != null) {
            return false
        }
        val host = url.host.lowercase()
        return allowedPlayerInfoDomains.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    private suspend fun resolveFromPlayerInfoUrl(
        calls: Call.Factory,
        json: Json,
        song: Song,
        requestedQuality: PlaybackQuality,
        root: JsonObject,
        playerInfoUrl: String,
        plainOnly: Boolean = false,
        scan: DownloadScan? = null,
    ): RemoteMusicRepository.PlaybackResolution? {
        val request = Request.Builder()
            .url(playerInfoUrl)
            .header("Accept", "application/json,text/plain,*/*")
            .header("User-Agent", WEB_USER_AGENT)
            .get()
            .build()
        return try {
            calls.newCall(request).readCancellable { response ->
                if (!response.isSuccessful) return@readCancellable null
                val body = response.body.string()
                val infoRoot = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    ?: return@readCancellable null
                parsePlayerInfoFallback(song, requestedQuality, root, infoRoot, plainOnly, scan)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    internal fun parsePlayerInfoFallback(
        song: Song,
        requestedQuality: PlaybackQuality,
        trackRoot: JsonObject,
        infoRoot: JsonObject,
        plainOnly: Boolean = false,
    ): RemoteMusicRepository.PlaybackResolution? {
        val scan = if (plainOnly) DownloadScan() else null
        val result = parsePlayerInfoFallback(song, requestedQuality, trackRoot, infoRoot, plainOnly, scan)
        val batch = scan?.batches?.singleOrNull() ?: return result
        return buildPlayableResolution(song, requestedQuality, batch.track, batch.candidates,
            fullDuration(song, batch.track), true, scan.rejectedPaths())
    }

    private fun parsePlayerInfoFallback(
        song: Song,
        requestedQuality: PlaybackQuality,
        trackRoot: JsonObject,
        infoRoot: JsonObject,
        plainOnly: Boolean,
        scan: DownloadScan?,
    ): RemoteMusicRepository.PlaybackResolution? {
        trackRejection(song, trackRoot)?.let { return it }
        val seoTrack = trackRoot["seo_track"] as? JsonObject
        val track = (seoTrack?.get("track") as? JsonObject) ?: (trackRoot["track"] as? JsonObject)
        val trackPlayer = (trackRoot["track_player"] as? JsonObject) ?: (seoTrack?.get("track_player") as? JsonObject)
        val result = (infoRoot["Result"] ?: infoRoot["result"]) as? JsonObject ?: return null
        val data = (result["Data"] ?: result["data"]) as? JsonObject ?: return null
        val envelopes = listOfNotNull(trackRoot, seoTrack, track, trackPlayer, infoRoot, result, data)
        if (plainOnly && envelopes.any { it.downloadProtected() }) {
            return RemoteMusicRepository.PlaybackResolution(null, ENCRYPTED_ONLY_UNAVAILABLE)
        }
        for (part in listOf(infoRoot, result, data)) {
            if (runCatching { qishuiBusinessSuccess(part) }.isFailure ||
                part.hasMediaProtection() || part.hasWrongTrackId(song.remoteId)
            ) return null
        }
        val playInfoList = (data["PlayInfoList"] as? JsonArray) ?: (data["play_info_list"] as? JsonArray)
            ?: return null
        val trackDurationMs = fullDuration(song, track)
        val forcePreview = trackPlayer?.primitiveLong("video_model_type") == 2L ||
            trackPlayer?.isPreviewOnly() == true || track?.isPreviewOnly() == true || data.isPreviewOnly() ||
            (plainOnly && envelopes.any { it.isDownloadPreview() })

        var sawEncrypted = false
        val candidates = mutableListOf<Candidate>()
        for (item in playInfoList) {
            val row = item as? JsonObject ?: continue
            if (row.hasWrongTrackId(song.remoteId)) continue
            if (plainOnly) {
                scan?.record(row, forcePreview || row.isDownloadPreview(),
                    "MainPlayUrl", "main_play_url", "BackupPlayUrl", "backup_play_url")
            }
            if (row.hasMediaProtection() || (plainOnly && row.downloadProtected())) {
                sawEncrypted = true
                continue
            }
            val url = listOf(
                row.primitiveText("MainPlayUrl"),
                row.primitiveText("main_play_url"),
                row.primitiveText("BackupPlayUrl"),
                row.primitiveText("backup_play_url"),
            ).firstOrNull(::isAllowedMediaUrl) ?: continue
            val format = (row.primitiveText("Format") ?: row.primitiveText("format")
                ?: row.primitiveText("Codec") ?: row.primitiveText("codec"))?.lowercase().orEmpty()
            val codec = when {
                "flac" in format -> "flac"
                "mp3" in format -> "mp3"
                "m4a" in format || "aac" in format || "mp4" in format -> "aac"
                else -> continue
            }
            val size = row.primitiveLong("Size") ?: row.primitiveLong("size")
            if (size != null && (size < 0L || size > MAX_AUDIO_BYTES)) continue
            val bitrate = (row.primitiveLong("Bitrate") ?: row.primitiveLong("bitrate"))?.takeIf { it >= 0L } ?: 0L
            val rawQuality = (row.primitiveText("Quality") ?: row.primitiveText("quality"))?.lowercase().orEmpty()
            val mapped = mapCandidateQuality(codec, rawQuality, bitrate) ?: continue
            val durationSec = (row.primitiveDouble("Duration") ?: row.primitiveDouble("duration"))
                ?.takeIf { it.isFinite() && it > 0.0 && it <= 86_400.0 } ?: continue
            val durationMs = (durationSec * 1_000.0).roundToLong()
            val streamType = when (codec) {
                "flac" -> "flac"
                "mp3" -> "mp3"
                else -> "m4a"
            }
            candidates += Candidate(
                url = url,
                durationMs = durationMs,
                preview = forcePreview || row.isPreviewOnly(),
                streamType = streamType,
                quality = mapped.first,
                bitrate = bitrate,
                lowFallback = mapped.second,
                sizeBytes = size ?: 0L,
            )
        }
        if (candidates.isEmpty()) {
            return if (sawEncrypted) {
                RemoteMusicRepository.PlaybackResolution(null, ENCRYPTED_ONLY_UNAVAILABLE, observedSong = song)
            } else {
                null
            }
        }
        if (scan != null) return scan.defer(track, candidates)
        return buildPlayableResolution(
            song = song,
            requestedQuality = requestedQuality,
            track = track,
            candidates = candidates,
            trackDurationMs = trackDurationMs,
            plainOnly = plainOnly,
            previewPaths = emptySet(),
        )
    }

    private fun mediaPath(raw: String): String? = raw.toHttpUrlOrNull()?.let { it.host + it.encodedPath }

    private class DownloadScan {
        class Batch(val track: JsonObject?, val candidates: List<Candidate>)
        val batches = mutableListOf<Batch>()
        val durations = mutableListOf<(Set<String>) -> Long?>()
        private val aliases = mutableMapOf<String, MutableSet<String>>()
        private val markedPaths = mutableSetOf<String>()

        fun defer(track: JsonObject?, candidates: List<Candidate>): RemoteMusicRepository.PlaybackResolution {
            batches += Batch(track, candidates)
            return RemoteMusicRepository.PlaybackResolution(null)
        }

        fun record(row: JsonObject, marked: Boolean, vararg keys: String): List<String> {
            val paths = keys.mapNotNull { row.primitiveText(it)?.let(::mediaPath) }
            if (marked) markedPaths.addAll(paths)
            val first = paths.firstOrNull() ?: return paths
            for (other in paths.drop(1)) {
                aliases.getOrPut(first) { mutableSetOf() }.add(other)
                aliases.getOrPut(other) { mutableSetOf() }.add(first)
            }
            return paths
        }

        fun rejectedPaths(): Set<String> {
            val rejected = markedPaths.toMutableSet()
            val pending = ArrayDeque(rejected)
            while (pending.isNotEmpty()) {
                for (alias in aliases[pending.removeFirst()].orEmpty()) {
                    if (rejected.add(alias)) pending.addLast(alias)
                }
            }
            return rejected
        }
    }

    internal fun isAllowedMediaUrl(raw: String?): Boolean {
        if (raw.isNullOrBlank() || raw.length > 65536 || raw.any { it.code < 0x21 || it.code > 0x7e }) return false
        val url = raw.toHttpUrlOrNull() ?: return false
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.port != 443 || url.fragment != null) {
            return false
        }
        val host = url.host.lowercase()
        if (host == "api.qishui.com") return false
        return allowedMediaDomains.any { domain -> host == domain || host.endsWith(".$domain") }
    }

    private data class Candidate(
        val url: String,
        val durationMs: Long,
        val preview: Boolean,
        val streamType: String,
        val quality: PlaybackQuality,
        val bitrate: Long,
        val lowFallback: Boolean,
        val sizeBytes: Long,
        val session: QishuiPlaybackSession? = null,
    )

    internal fun parsePlaybackResponse(
        song: Song,
        requestedQuality: PlaybackQuality,
        root: JsonObject,
        json: Json,
    ): RemoteMusicRepository.PlaybackResolution =
        trackRejection(song, root) ?: parseValidatedTrack(song, requestedQuality, root, json)

    /** Null means this exact track may be inspected. Explicit refusals stop the entire lookup. */
    private fun trackRejection(
        song: Song,
        root: JsonObject,
        requireReceipt: Boolean = false,
    ): RemoteMusicRepository.PlaybackResolution? {
        fun refused(reason: String) = RemoteMusicRepository.PlaybackResolution(null, reason, observedSong = song)
        val trackId = song.remoteId?.takeIf(::isQishuiCatalogId)
        if (song.source != MusicSource.QISHUI || trackId == null) {
            return refused("缺少有效的汽水曲目标识，无法定位这首歌")
        }
        val confirmed = try {
            qishuiBusinessSuccess(root)
        } catch (rejected: QishuiBusinessRejection) {
            return refused(rejected.message ?: AUDIO_UNAVAILABLE)
        } catch (_: IllegalStateException) {
            return refused("汽水音乐返回的播放状态无效，请重试")
        }
        val seo = root["seo_track"] as? JsonObject
        val tracks = listOfNotNull(seo?.get("track") as? JsonObject, root["track"] as? JsonObject)
        val players = listOfNotNull(root["track_player"] as? JsonObject, seo?.get("track_player") as? JsonObject)
        if ((tracks + players + root).any { it.hasWrongTrackId(trackId) } ||
            tracks.any { "id" in it && it.primitiveText("id") != trackId }
        ) return refused("汽水音乐返回的曲目信息与所选歌曲不符，请重试")
        for (track in tracks) {
            val viewOnly = (track["display_hint"] as? JsonObject)?.primitiveText("view_only_msg")
            if (viewOnly != null) {
                return refused(viewOnly.takeIf {
                    it.length <= 120 && it.none { c -> c.isISOControl() || c == '<' || c == '>' } && "://" !in it
                } ?: AUDIO_UNAVAILABLE)
            }
            if ("status" in track && track.primitiveLong("status") != 0L) return refused(AUDIO_UNAVAILABLE)
        }
        if ((tracks + players + root).any { it.primitiveFlag("can_play") == false || it.primitiveFlag("playable") == false }) {
            return refused(AUDIO_UNAVAILABLE)
        }
        // /luna/track omits default-valued status_code=0 on success. Its status_info
        // includes a request receipt; only accept that envelope with a matching track.
        val receipt = (root["status_info"] as? JsonObject)?.primitiveText("log_id")
        if ((requireReceipt && !confirmed && receipt == null) || tracks.none { it.primitiveText("id") == trackId }) {
            return RemoteMusicRepository.PlaybackResolution(null, "汽水音乐返回的播放资料不完整，请重试")
        }
        return null
    }

    private fun JsonObject.hasWrongTrackId(trackId: String?): Boolean =
        listOf("track_id", "TrackId", "TrackID").any { it in this && primitiveText(it) != trackId }

    private fun JsonObject.hasMediaProtection(): Boolean {
        fun JsonObject.hasMarker(): Boolean {
            for (key in listOf("spade_a", "PlayAuth", "play_auth", "playAuth")) {
                val value = this[key] ?: continue
                if (value != JsonNull && (value !is JsonPrimitive || value.content.isNotBlank())) return true
            }
            return listOf(
                "Encrypt", "encrypt", "encrypted", "is_encrypted",
                "drm_type", "DrmType", "EncryptType", "encrypt_type",
            ).any { key ->
                when (val value = this[key]) {
                    null, JsonNull -> false
                    is JsonPrimitive -> value.content.trim().lowercase() !in setOf("", "0", "false", "none", "plain")
                    else -> true
                }
            }
        }
        if (hasMarker()) return true
        val protection = this["encrypt_info"] ?: return false
        if (protection == JsonNull) return false
        return protection !is JsonObject || protection.hasMarker()
    }

    private fun JsonObject.downloadProtected(): Boolean {
        if (hasMediaProtection() || listOf("EncryptInfo", "encryptInfo", "SpadeA").any { it in this && this[it] != JsonNull }) {
            return true
        }
        // Some clear renditions include only an empty spade_a placeholder. Unknown fields are not proof of clear audio.
        val info = this["encrypt_info"] as? JsonObject ?: return false
        return info.keys.any { it !in setOf("spade_a", "encrypt", "encrypted", "is_encrypted") }
    }

    private fun JsonObject.isPreviewOnly(): Boolean =
        primitiveFlag("is_preview") == true || primitiveFlag("IsPreview") == true ||
            primitiveFlag("is_trial") == true || primitiveFlag("is_full_length") == false

    private fun JsonObject.isDownloadPreview(): Boolean =
        isPreviewOnly() || primitiveLong("video_model_type") == 2L

    private fun durationTolerance(durationMs: Long) = (durationMs / 25L).coerceIn(5_000L, 10_000L)

    private fun fullDuration(song: Song, track: JsonObject?): Long =
        track?.primitiveLong("duration")?.takeIf { it > 0L }
            ?: song.platformData[QISHUI_FULL_DURATION_MS_KEY]?.toLongOrNull()?.takeIf { it > 0L }
            ?: song.durationMs.takeUnless { song.isTrial } ?: 0L

    private fun parseValidatedTrack(
        song: Song,
        requestedQuality: PlaybackQuality,
        root: JsonObject,
        json: Json,
        accountGrant: Boolean = false,
        plainOnly: Boolean = false,
        scan: DownloadScan? = null,
    ): RemoteMusicRepository.PlaybackResolution {
        val seoTrack = root["seo_track"] as? JsonObject
        val track = (seoTrack?.get("track") as? JsonObject) ?: (root["track"] as? JsonObject)

        val trackPlayer = (root["track_player"] as? JsonObject) ?: (seoTrack?.get("track_player") as? JsonObject)
            ?: return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)
        val envelopes = listOfNotNull(root, seoTrack, track, trackPlayer)
        if (plainOnly && envelopes.any { it.downloadProtected() }) {
            return RemoteMusicRepository.PlaybackResolution(null, ENCRYPTED_ONLY_UNAVAILABLE)
        }
        val rawModel = trackPlayer["video_model"]
        val model = when (rawModel) {
            is JsonObject -> rawModel
            is JsonPrimitive -> rawModel.contentOrNull?.takeIf(String::isNotBlank)?.let {
                runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull()
            }
            else -> null
        } ?: return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)

        if (plainOnly && model.downloadProtected()) {
            return RemoteMusicRepository.PlaybackResolution(null, ENCRYPTED_ONLY_UNAVAILABLE)
        }
        if (plainOnly && "status" in model && model.primitiveLong("status") !in setOf(0L, 10L)) {
            return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE)
        }
        val videoDurationSec = model.primitiveDouble("video_duration")?.takeIf { it.isFinite() && it > 0.0 && it <= 86_400.0 }
            ?: return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)
        val videoList = when (val list = model["video_list"]) {
            is JsonArray -> list.toList()
            is JsonObject -> list.values.toList()
            else -> return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)
        }

        val trackDurationMs = fullDuration(song, track)
        val videoDurationMs = (videoDurationSec * 1_000.0).roundToLong()
        val modelType = trackPlayer.primitiveLong("video_model_type")
        val isPreview = trackPlayer.isPreviewOnly() || model.isPreviewOnly() || track?.isPreviewOnly() == true || modelType == 2L ||
            (plainOnly && envelopes.any { it.isPreviewOnly() })
        if (model.hasWrongTrackId(song.remoteId)) {
            return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)
        }
        if (!accountGrant && (model.hasMediaProtection() || trackPlayer.hasMediaProtection())) {
            return RemoteMusicRepository.PlaybackResolution(null, ENCRYPTED_ONLY_UNAVAILABLE, observedSong = song)
        }

        val durationToleranceMs = durationTolerance(trackDurationMs)
        var sawEncrypted = false
        val candidates = mutableListOf<Candidate>()
        for (item in videoList) {
            val row = item as? JsonObject ?: continue
            if (plainOnly && row.downloadProtected()) {
                sawEncrypted = true
                continue
            }
            val meta = row["video_meta"] as? JsonObject ?: continue
            if (plainOnly && meta.downloadProtected()) {
                sawEncrypted = true
                continue
            }
            if (row.hasWrongTrackId(song.remoteId)) continue
            val protected = row.hasMediaProtection() || meta.hasMediaProtection()
            if (protected) sawEncrypted = true
            val url = listOf(row.primitiveText("main_url"), row.primitiveText("backup_url"))
                .firstOrNull(::isAllowedMediaUrl) ?: continue
            val codec = meta.primitiveText("codec_type")?.lowercase() ?: continue
            if (codec !in setOf("aac", "flac", "mp3")) continue
            val size = meta.primitiveLong("size")
            if (size != null && (size < 0L || size > MAX_AUDIO_BYTES)) continue
            val bitrate = meta.primitiveLong("bitrate")?.takeIf { it >= 0L } ?: 0L
            // Only accept an explicit, full-length, short-lived account grant for this exact
            // rendition. No key material goes to the CDN, public fallbacks, disk or Song headers.
            val session = if (!plainOnly && protected) {
                val auth = row["encrypt_info"] as? JsonObject ?: continue
                if (!accountGrant || modelType != 1L || track?.primitiveText("id") != song.remoteId ||
                    trackDurationMs <= 0 || kotlin.math.abs(videoDurationMs - trackDurationMs) > durationToleranceMs ||
                    isPreview || row.isPreviewOnly() || meta.isPreviewOnly() ||
                    auth.primitiveFlag("encrypt") != true ||
                    !auth.primitiveText("encryption_method").equals("cenc-aes-ctr", ignoreCase = true) ||
                    codec != "aac" || !meta.primitiveText("vtype").equals("m4a", ignoreCase = true) ||
                    size == null || size !in 12L..MAX_AUDIO_BYTES ||
                    meta.hasMediaProtection() || JsonObject(row - "encrypt_info").hasMediaProtection() ||
                    ("status" in model && model.primitiveLong("status") !in setOf(0L, 10L))) continue
                val rawExpires = trackPlayer.primitiveLong("expire_at") ?: continue
                val expiresMs = when {
                    rawExpires in 1L..9_999_999_999L -> rawExpires * 1_000L
                    rawExpires in 10_000_000_000L..9_999_999_999_999L -> rawExpires
                    else -> continue
                }
                QishuiPlaybackSession.forResponse(
                    song, url, auth.primitiveText("kid") ?: continue,
                    auth.primitiveText("spade_a") ?: continue, expiresMs,
                ) ?: continue
            } else null
            val rawQuality = meta.primitiveText("quality")?.lowercase().orEmpty()
            val mapped = mapCandidateQuality(codec, rawQuality, bitrate) ?: continue
            val streamType = when (codec) {
                "aac" -> "m4a"
                "flac" -> "flac"
                else -> "mp3"
            }
            candidates += Candidate(
                url = url,
                durationMs = videoDurationMs,
                session = session,
                preview = isPreview || row.isPreviewOnly() || meta.isPreviewOnly(),
                streamType = streamType,
                quality = mapped.first,
                bitrate = bitrate,
                lowFallback = mapped.second,
                sizeBytes = size ?: 0L,
            )
        }
        if (candidates.isEmpty()) {
            val message = when {
                sawEncrypted -> ENCRYPTED_ONLY_UNAVAILABLE
                isPreview -> "汽水音乐当前仅提供试听，且未返回可播片段"
                else -> AUDIO_UNAVAILABLE
            }
            return RemoteMusicRepository.PlaybackResolution(null, message, observedSong = song)
        }

        if (scan != null) return scan.defer(track, candidates)
        return buildPlayableResolution(
            song = song,
            requestedQuality = requestedQuality,
            track = track,
            candidates = candidates,
            trackDurationMs = trackDurationMs,
            plainOnly = plainOnly,
            previewPaths = emptySet(),
        )
    }

    private fun buildPlayableResolution(
        song: Song,
        requestedQuality: PlaybackQuality,
        track: JsonObject?,
        candidates: List<Candidate>,
        trackDurationMs: Long,
        plainOnly: Boolean,
        previewPaths: Set<String>,
    ): RemoteMusicRepository.PlaybackResolution {
        val normalizedRequested = normalizePlaybackQuality(MusicSource.QISHUI, requestedQuality)
        val durationToleranceMs = durationTolerance(trackDurationMs)
        // Quality is secondary to completeness. Never use the duration of a different rendition.
        val matching = candidates.filter {
            if (trackDurationMs > 0L) it.durationMs - trackDurationMs <= durationToleranceMs
            else it.durationMs > 0L
        }
        // A longer track can correct stale metadata locally before it is confirmed for other endpoints.
        val knownDuration = if (plainOnly && !song.isTrial) maxOf(song.durationMs, trackDurationMs) else 0L
        val complete = matching.filter {
            if (plainOnly && mediaPath(it.url) in previewPaths) return@filter false
            !it.preview && (knownDuration <= 0 || kotlin.math.abs(it.durationMs - knownDuration) <= durationToleranceMs) && (
                (trackDurationMs > 0L && it.durationMs + durationToleranceMs >= trackDurationMs) ||
                    (trackDurationMs <= 0L && it.durationMs > 75_000L)
                )
        }
        val isPreview = complete.isEmpty()
        val eligible = if (plainOnly) {
            if (isPreview) return RemoteMusicRepository.PlaybackResolution(null, DOWNLOAD_PREVIEW)
            complete.filter { it.session == null && it.quality.rank <= normalizedRequested.rank }
        } else complete.ifEmpty { matching }
        if (eligible.isEmpty()) return RemoteMusicRepository.PlaybackResolution(null, AUDIO_UNAVAILABLE, observedSong = song)
        val nonLowCandidates = eligible.filterNot(Candidate::lowFallback)
        val pool = nonLowCandidates.ifEmpty { eligible }
        val sorted = pool.sortedWith(
            compareBy<Candidate>({ it.quality.rank }, { !it.lowFallback }, { it.bitrate }),
        )
        val selected = sorted.lastOrNull { it.quality.rank <= normalizedRequested.rank } ?: sorted.first()

        val allOptions = playbackQualityOptions(MusicSource.QISHUI).map { it.quality }
        val availableQualities = nonLowCandidates.mapTo(linkedSetOf(), Candidate::quality)
            .ifEmpty { linkedSetOf(selected.quality) }
        val unavailableQualities = allOptions.filterNot(availableQualities::contains)

        val effectiveDurationMs = if (isPreview || trackDurationMs <= 0L) selected.durationMs else trackDurationMs
        val artwork = song.remoteArtworkUrl ?: (track?.get("album") as? JsonObject)?.let { album ->
            qishuiArtwork(album["url_cover"] ?: album["cover_url"])
        }
        val playable = song.copy(
            remoteStreamUrl = selected.url,
            qishuiPlayback = selected.session,
            remoteHeaders = mapOf("User-Agent" to WEB_USER_AGENT),
            remoteArtworkUrl = artwork,
            durationMs = effectiveDurationMs,
            externalPlaybackUri = null,
            isTrial = isPreview,
            platformData = buildMap {
                putAll(song.platformData - QISHUI_FULL_DURATION_MS_KEY)
                put(QISHUI_STREAM_TYPE_KEY, selected.streamType)
                if (isPreview && trackDurationMs > 0L) put(QISHUI_FULL_DURATION_MS_KEY, trackDurationMs.toString())
            },
        ).withPlaybackQuality(
            requested = normalizedRequested,
            resolved = selected.quality,
            bitrate = selected.bitrate.coerceAtLeast(0L),
        ).withPlaybackQualityAvailability(
            available = availableQualities,
            unavailable = unavailableQualities,
        )

        val notices = buildList {
            if (isPreview) {
                val seconds = (selected.durationMs / 1_000L).coerceAtLeast(1L)
                add("汽水音乐网页接口当前仅提供 ${seconds} 秒试听片段")
            } else if (selected.quality.rank < normalizedRequested.rank) {
                add("当前歌曲已使用${playbackQualityLongLabel(MusicSource.QISHUI, selected.quality)}")
            }
        }
        return RemoteMusicRepository.PlaybackResolution(
            song = playable,
            message = notices.takeIf { it.isNotEmpty() }?.joinToString("；"),
            observedSong = playable,
            mediaSizeBytes = if (plainOnly) selected.sizeBytes else 0L,
        )
    }

    private fun mapCandidateQuality(codec: String, rawQuality: String, bitrate: Long): Pair<PlaybackQuality, Boolean>? {
        if (codec == "flac" || rawQuality == "lossless") {
            return if (codec == "flac") PlaybackQuality.LOSSLESS to false else null
        }
        return when (rawQuality) {
            "highest", "exhigh", "high", "hi_res", "hires", "spatial", "super", "ultra" -> PlaybackQuality.HIGH to false
            "higher", "standard" -> PlaybackQuality.STANDARD to false
            "medium", "low" -> PlaybackQuality.STANDARD to true
            "" -> when {
                bitrate > 192_000L -> PlaybackQuality.HIGH to false
                bitrate > 96_000L -> PlaybackQuality.STANDARD to false
                else -> PlaybackQuality.STANDARD to true
            }
            else -> if (bitrate > 0L) {
                when {
                    bitrate > 192_000L -> PlaybackQuality.HIGH to false
                    bitrate > 96_000L -> PlaybackQuality.STANDARD to false
                    else -> PlaybackQuality.STANDARD to true
                }
            } else null
        }
    }

    private data class TrackPlayerStats(
        val previewOnly: Boolean,
        val modelType: Long? = null,
        val videoDurationMs: Long? = null,
        val trackDurationMs: Long? = null,
        val plainCount: Int = 0,
        val encryptedCount: Int = 0,
    )

    private fun inspectTrackPlayerStats(root: JsonObject, json: Json, scan: DownloadScan?): TrackPlayerStats {
        val seoTrack = root["seo_track"] as? JsonObject
        val track = (seoTrack?.get("track") as? JsonObject) ?: (root["track"] as? JsonObject)
        val trackPlayer = (root["track_player"] as? JsonObject) ?: (seoTrack?.get("track_player") as? JsonObject)
        val rawModel = trackPlayer?.get("video_model")
        val model = when (rawModel) {
            is JsonObject -> rawModel
            is JsonPrimitive -> rawModel.contentOrNull?.takeIf(String::isNotBlank)?.let {
                runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull()
            }
            else -> null
        }
        val list = when (val rows = model?.get("video_list")) {
            is JsonArray -> rows
            is JsonObject -> rows.values
            else -> emptyList()
        }
        val previewOnly = listOfNotNull(root, seoTrack, track, trackPlayer, model, root["data"] as? JsonObject)
            .any { it.isDownloadPreview() }
        var hasPreview = previewOnly
        val paths = mutableListOf<String>()
        var plain = 0
        var enc = 0
        list.forEach { elem ->
            val row = elem as? JsonObject ?: return@forEach
            val meta = row["video_meta"] as? JsonObject
            if (scan != null) {
                val marked = previewOnly || row.isDownloadPreview() || meta?.isDownloadPreview() == true
                if (marked) hasPreview = true
                paths += scan.record(row, marked, "main_url", "backup_url")
            }
            if (row.hasMediaProtection() || meta?.hasMediaProtection() == true) {
                enc++
            } else plain++
        }
        val videoMs = model?.primitiveDouble("video_duration")?.takeIf { it.isFinite() && it > 0.0 }?.times(1000.0)?.roundToLong()
        val trackMs = track?.primitiveLong("duration")
        // Preview rows can accompany independent full-track metadata. Never inherit the clip's own length.
        if (scan != null && track?.isDownloadPreview() != true && trackMs != null) {
            val longer = if (videoMs == null) trackMs > 75_000L else trackMs - durationTolerance(trackMs) > videoMs
            scan.durations += { rejected ->
                trackMs.takeIf { longer || (!hasPreview && paths.none(rejected::contains)) }
            }
        }
        return TrackPlayerStats(
            previewOnly = previewOnly,
            modelType = trackPlayer?.primitiveLong("video_model_type"),
            videoDurationMs = videoMs,
            trackDurationMs = trackMs,
            plainCount = plain,
            encryptedCount = enc,
        )
    }

    private fun logResolution(
        trackId: String,
        host: String,
        path: String,
        httpCode: Int,
        requested: PlaybackQuality,
        resolved: String?,
        bitrate: Long?,
        codec: String?,
        preview: Boolean,
        authPresent: Boolean,
        result: String,
        modelType: Long? = null,
        videoDurMs: Long? = null,
        trackDurMs: Long? = null,
        plainCount: Int = 0,
        encryptedCount: Int = 0,
    ) {
        runCatching {
            Log.i(
                QUALITY_LOG_TAG,
                "event=resolve source=QISHUI trackId=$trackId host=$host path=$path httpCode=$httpCode " +
                    "requested=${requested.name} resolved=${resolved ?: "none"} bitrate=${bitrate ?: 0L} " +
                    "codec=${codec ?: "none"} trial=$preview modelType=${modelType ?: -1} " +
                    "videoDurMs=${videoDurMs ?: -1} trackDurMs=${trackDurMs ?: -1} " +
                    "plain=$plainCount enc=$encryptedCount authPresent=$authPresent result=$result",
            )
        }
    }
}

private fun JsonObject.primitiveText(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)

private fun JsonObject.primitiveLong(key: String): Long? =
    (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull() }

private fun JsonObject.primitiveDouble(key: String): Double? =
    (this[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.trim()?.toDoubleOrNull() }

private fun JsonObject.primitiveFlag(key: String): Boolean? = when ((this[key] as? JsonPrimitive)?.contentOrNull) {
    "true", "1" -> true
    "false", "0" -> false
    else -> null
}
