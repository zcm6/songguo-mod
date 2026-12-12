package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.PlaybackQuality
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.normalizePlaybackQuality
import com.songguomusic.app.data.model.withPlaybackQuality
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal fun bodianBitratePlan(requested: PlaybackQuality): List<Int> =
    when (normalizePlaybackQuality(MusicSource.BODIAN, requested)) {
        PlaybackQuality.LOSSLESS -> listOf(2000, 20000, 320, 128)
        PlaybackQuality.HIGH -> listOf(320, 128)
        PlaybackQuality.STANDARD -> listOf(128)
        else -> listOf(320, 128)
    }

internal fun bodianStreamQualityLevel(format: String, bitrate: Long): PlaybackQuality = when {
    format.equals("flac", ignoreCase = true) -> PlaybackQuality.LOSSLESS
    bitrate >= 320L -> PlaybackQuality.HIGH
    else -> PlaybackQuality.STANDARD
}

@Singleton
internal class BodianSongProvider @Inject constructor(
    private val api: BodianApiClient,
) {
    private val anonymousDeviceId = generateBodianDeviceId()

    suspend fun searchSongs(
        query: String,
        limit: Int,
        offset: Int,
        cookie: String? = null,
    ): CatalogPage<Song> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return CatalogPage(emptyList(), total = 0)
        val size = limit.coerceIn(1, 50)
        val start = offset.coerceAtLeast(0)
        val page = start / size
        val auth = cookie?.let(::parseBodianAuth)
        val data = api.get(
            path = "search/music/list",
            params = mapOf(
                "keyword" to keyword,
                "pn" to page.toString(),
                "rn" to size.toString(),
                "correct" to "1",
            ),
            auth = auth,
        )
        val songs = data.bodianArray("resultList").mapNotNull(::parseBodianSong)
        val total = data.bodianInt("total")
        val nextOffset = when {
            songs.isEmpty() -> null
            total != null && start + songs.size < total -> start + size
            total == null && songs.size >= size -> start + size
            else -> null
        }
        return CatalogPage(items = songs, nextOffset = nextOffset, total = total)
    }

    suspend fun resolvePlayback(
        song: Song,
        requested: PlaybackQuality,
        cookie: String? = null,
        exactQualityOnly: Boolean = false,
    ): RemoteMusicRepository.PlaybackResolution {
        val rawId = bodianTrackId(song)
            ?: return RemoteMusicRepository.PlaybackResolution(null, "缺少有效的波点音乐歌曲编号")
        val normalized = normalizePlaybackQuality(MusicSource.BODIAN, requested)
        val auth = cookie?.let(::parseBodianAuth)
        val devId = auth?.devId ?: anonymousDeviceId
        val bitrates = bodianBitratePlan(normalized)

        var bestUrl: String? = null
        var bestQuality: PlaybackQuality? = null
        var bestBitrate = 0L
        var bestDurationSec = 0L
        var trialUrl: String? = null
        var trialQuality: PlaybackQuality? = null
        var trialBitrate = 0L
        var trialDurationSec = 0L
        var lastError: String? = null
        var signedOut = false

        for (br in bitrates) {
            val data = try {
                api.get(
                    path = "play/music/v2/audioUrl",
                    params = mapOf(
                        "devId" to devId,
                        "musicId" to rawId,
                        "br" to br.toString(),
                        "freeSign" to "",
                    ),
                    auth = auth,
                    deviceIdOverride = devId,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: BodianApiException) {
                if (error.signedOut) {
                    signedOut = true
                    lastError = error.message
                    break
                }
                if (error.unavailable) {
                    lastError = error.message
                    continue
                }
                lastError = error.message
                continue
            } catch (error: Exception) {
                lastError = error.message
                if (error is java.io.IOException || error.cause is java.io.IOException) {
                    break
                }
                continue
            }

            val format = data.bodianText("format").lowercase()
            if (format.isNotEmpty() && format !in setOf("mp3", "flac", "aac", "m4a")) continue
            val url = bodianSafeHttpUrl(data.bodianText("audioHttpsUrl"))
                .ifBlank { bodianSafeHttpUrl(data.bodianText("audioUrl")) }
            if (url.isBlank()) continue

            val rawBitrate = data.bodianLong("bitrate")
            val bitrate = when {
                rawBitrate != null && rawBitrate > 0L -> if (rawBitrate == 20_000L && format == "flac") 2_000L else rawBitrate
                br == 20000 -> 2_000L
                else -> br.toLong()
            }
            val level = bodianStreamQualityLevel(format, bitrate)
            if (exactQualityOnly && level != normalized) continue
            val durationSec = data.bodianLong("duration") ?: 0L
            val isTrialClip = data.bodianBool("isTrial", "is_trial", "isPreview", "is_preview", "isFreePart") == true ||
                (song.durationMs >= 90_000L && durationSec in 1L..75L && durationSec * 1_000L < song.durationMs - 15_000L)

            if (isTrialClip) {
                val betterTrial = trialQuality == null ||
                    level.rank > trialQuality.rank ||
                    (level.rank == trialQuality.rank && bitrate > trialBitrate)
                if (betterTrial) {
                    trialUrl = url
                    trialQuality = level
                    trialBitrate = bitrate
                    trialDurationSec = durationSec
                }
                continue
            }

            val better = bestQuality == null ||
                level.rank > bestQuality.rank ||
                (level.rank == bestQuality.rank && bitrate > bestBitrate)
            if (better) {
                bestUrl = url
                bestQuality = level
                bestBitrate = bitrate
                bestDurationSec = durationSec
            }
            if (level.rank >= normalized.rank) break
        }

        if (signedOut) {
            return RemoteMusicRepository.PlaybackResolution(null, lastError ?: "波点音乐登录状态已失效，请重新扫码登录")
        }
        val usingTrial = bestUrl == null && trialUrl != null
        val finalUrl = bestUrl ?: trialUrl
        val finalQuality = bestQuality ?: trialQuality
        val finalBitrate = if (usingTrial) trialBitrate else bestBitrate
        val finalDurationSec = if (usingTrial) trialDurationSec else bestDurationSec
        if (finalUrl == null || finalQuality == null) {
            return RemoteMusicRepository.PlaybackResolution(
                null,
                lastError ?: "波点音乐暂无法播放这首歌曲",
            )
        }
        if (exactQualityOnly && finalQuality != normalized) {
            return RemoteMusicRepository.PlaybackResolution(
                null,
                "波点音乐当前暂未提供该音质档位",
            )
        }
        val resolvedDuration = if (song.durationMs <= 0L && finalDurationSec > 0L) finalDurationSec * 1000L else song.durationMs
        val bitrateBps = if (finalBitrate in 1L..9_999L) finalBitrate * 1000L else finalBitrate
        val playable = song.copy(
            durationMs = resolvedDuration,
            remoteStreamUrl = finalUrl,
            remoteHeaders = mapOf("User-Agent" to BODIAN_USER_AGENT),
            isTrial = usingTrial,
        ).withPlaybackQuality(normalized, finalQuality, bitrate = bitrateBps)
        val notice = if (usingTrial) "当前账号仅支持试听片段" else null
        return RemoteMusicRepository.PlaybackResolution(playable, message = notice, observedSong = playable)
    }
}

@Singleton
class BodianLyricsProvider @Inject internal constructor(
    private val client: OkHttpClient,
    private val json: Json,
) : PlatformLyricsProvider {
    override val source = MusicSource.BODIAN

    override suspend fun fetch(song: Song): PlatformLyricsPayload? = withContext(Dispatchers.IO) {
        if (song.source != source) return@withContext null
        val rawId = bodianTrackId(song) ?: return@withContext null
        val plain = "type=lyric&req=2&lrcx=1&rid=$rawId&songname=&artist=&corp=kuwo&fromchannel=bodian"
        val encoded = Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))
        val url = BODIAN_LYRIC_BASE.toHttpUrl().newBuilder()
            .addQueryParameter("f", "bodian")
            .addQueryParameter("q", encoded)
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", BODIAN_USER_AGENT)
            .header("Accept", "application/json,text/plain,*/*")
            .build()
        val body = try {
            client.newCall(request).readCancellable { response ->
                if (!response.isSuccessful) null else response.body?.string()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return@withContext null
        val decoded = decodeBodianLyricsPayload(body, json) ?: return@withContext null
        val wordTimed = decoded.wordTimedKrc?.takeIf {
            WordTimedLyricsParser.containsWordTimings(it, LyricWordTimingFormat.KRC)
        }
        PlatformLyricsPayload(
            originalLrc = decoded.plainLrc,
            wordTimedLyrics = wordTimed,
            wordTimingFormat = LyricWordTimingFormat.KRC.takeIf { wordTimed != null },
        )
    }
}
