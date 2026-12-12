package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.LyricWordTimingFormat
import com.songguomusic.app.data.model.qqSongIdentifiers
import com.songguomusic.app.lyrics.WordTimedLyricsParser
import java.util.Base64
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** QQ 音乐官方歌词：MusicU 为主，旧版 lyric CGI 仅作同平台回退。 */
@Singleton
class QqLyricsProvider internal constructor(
    private val client: OkHttpClient,
    private val json: Json,
    private val readCookie: suspend () -> String?,
) : PlatformLyricsProvider {
    @Inject constructor(client: OkHttpClient, json: Json, accounts: PlatformAccountRepository) :
        this(client, json, { accounts.cookieOrNull(MusicSource.QQ) })

    override val source = MusicSource.QQ

    override suspend fun fetch(song: Song): PlatformLyricsPayload? = withContext(Dispatchers.IO) {
        if (song.source != source) return@withContext null
        val identifiers = qqLyricsIdentifiers(song)
        if (identifiers.songMid == null && identifiers.songId == null) return@withContext null
        val cookie = readAttemptOrNull { readCookie() }

        val primary = readAttemptOrNull { fetchFromMusicU(identifiers, cookie, requestWordTimings = true) }
        if (primary?.originalLrc?.let(::isUsableTimedLyrics) == true &&
            (primary.wordTimedLyrics != null || primary.translationLrc?.let(::isUsableTimedLyrics) == true)
        ) {
            return@withContext primary
        }

        val legacy = identifiers.songMid?.let { mid ->
            readAttemptOrNull { fetchFromLegacy(mid, cookie) }
        }
        mergeQqLyrics(primary, legacy) ?: readAttemptOrNull {
            fetchFromMusicU(identifiers, cookie, requestWordTimings = false)
        }?.takeIf { isUsableTimedLyrics(it.originalLrc) }
    }

    private suspend fun fetchFromMusicU(
        identifiers: QqLyricsIdentifiers,
        cookie: String?,
        requestWordTimings: Boolean,
    ): PlatformLyricsPayload? {
        val payload = buildJsonObject {
            put("comm", buildJsonObject {
                put("ct", 24)
                put("cv", 4747474)
                put("platform", "yqq.json")
            })
            put("lyric", buildJsonObject {
                put("module", "music.musichallSong.PlayLyricInfo")
                put("method", "GetPlayLyricInfo")
                put("param", buildJsonObject {
                    identifiers.songMid?.let { put("songMid", it) }
                    identifiers.songId?.let { put("songId", it) }
                    if (requestWordTimings) {
                        put("type", 1)
                        put("crypt", 1)
                        put("qrc", 1)
                        put("trans", 1)
                    }
                })
            })
        }
        val request = Request.Builder()
            .url(QQ_MUSICU_URL)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .apply { cookie?.let { header("Cookie", it) } }
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val root = executeJson(request) ?: return null
        val data = root.obj("lyric")?.obj("data") ?: return null
        return qqLyricPayload(data.text("lyric"), data.text("trans"), data.text("qrc"))
    }

    private suspend fun fetchFromLegacy(songMid: String, cookie: String?): PlatformLyricsPayload? {
        val url = QQ_LEGACY_LYRIC_URL.toHttpUrl().newBuilder()
            .addQueryParameter("songmid", songMid)
            .addQueryParameter("songtype", "0")
            .addQueryParameter("format", "json")
            .addQueryParameter("nobase64", "1")
            .addQueryParameter("g_tk", "5381")
            .addQueryParameter("loginUin", qqCookieUin(cookie))
            .addQueryParameter("hostUin", "0")
            .addQueryParameter("inCharset", "utf8")
            .addQueryParameter("outCharset", "utf-8")
            .addQueryParameter("notice", "0")
            .addQueryParameter("platform", "yqq.json")
            .addQueryParameter("needNewCode", "0")
            .build()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/portal/player.html")
            .apply { cookie?.let { header("Cookie", it) } }
            .get()
            .build()
        val root = executeJson(request) ?: return null
        return qqLyricPayload(root.text("lyric"), root.text("trans") ?: root.text("tlyric"), root.text("qrc"))
    }

    private suspend fun executeJson(request: Request): JsonObject? = client.newCall(request).readCancellable { response ->
        if (!response.isSuccessful) return@readCancellable null
        val body = response.body?.string()?.takeIf(String::isNotBlank) ?: return@readCancellable null
        runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)
        ?.takeIf(JsonPrimitive::isString)
        ?.contentOrNull

    private companion object {
        const val QQ_MUSICU_URL = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        const val QQ_LEGACY_LYRIC_URL = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg"
        const val WEB_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

internal data class QqLyricsIdentifiers(
    val songMid: String?,
    val songId: Long?,
)

/**
 * Search/account rows normally keep MID in remoteId and numeric song id in platformData.
 * Numeric-only legacy rows are retained without pretending their id is a MID.
 */
internal fun qqLyricsIdentifiers(song: Song): QqLyricsIdentifiers {
    val identifiers = song.qqSongIdentifiers()
    return QqLyricsIdentifiers(identifiers.mid, identifiers.id?.toLong())
}

/** QQ may HTML-escape either the Base64 envelope or its decoded LRC payload. */
internal fun decodeQqLyricText(value: String?): String = normalizeQqLyricText(decodeQqLyricEnvelope(value))

private fun decodeQqLyricEnvelope(value: String?): String {
    val raw = value.orEmpty().removePrefix("\uFEFF").trim()
    if (raw.isBlank()) return ""
    QqQrcDecoder.decode(raw)?.let { return it }
    val unescaped = decodeQqHtmlEntities(raw)
    val compact = unescaped.filterNot(Char::isWhitespace)
    val looksLikeBase64 = compact.length >= 8 && compact.length % 4 == 0 &&
        QQ_BASE64.matches(compact)
    if (!looksLikeBase64) return raw
    return runCatching {
        String(Base64.getDecoder().decode(compact), Charsets.UTF_8).removePrefix("\uFEFF")
    }.getOrNull()?.takeIf { candidate ->
        candidate.contains('[') || candidate.any { it in '\u4e00'..'\u9fff' }
    } ?: raw
}

private fun normalizeQqLyricText(text: String): String = decodeQqHtmlEntities(text)
    .replace("\r\n", "\n")
    .replace('\r', '\n')
    .trim()

internal fun decodeQqWordTimedLyrics(value: String?): String {
    val body = decodeQqWordTimedSource(value)
    val cues = WordTimedLyricsParser.parse(body, LyricWordTimingFormat.QRC, offsetMs = 0L)
    if (cues.isEmpty()) return convertWordTimedLyricsToLrc(body).takeIf(::isUsableTimedLyrics).orEmpty()
    return buildString {
        val offset = WordTimedLyricsParser.offsetMs(body)
        if (offset != 0L) appendLine("[offset:$offset]")
        for (cue in cues) {
            val minutes = cue.timeMs / 60_000L
            val seconds = cue.timeMs / 1_000L % 60L
            val millis = cue.timeMs % 1_000L
            val timeTag = if (millis % 10L == 0L) {
                String.format(Locale.ROOT, "[%02d:%02d.%02d]", minutes, seconds, millis / 10L)
            } else {
                String.format(Locale.ROOT, "[%02d:%02d.%03d]", minutes, seconds, millis)
            }
            appendLine(timeTag + cue.text)
        }
    }.trimEnd().takeIf(::isUsableTimedLyrics).orEmpty()
}

/** Keep XML attribute entity decoding after extraction, so a lyric can contain quoted text. */
internal fun decodeQqWordTimedSource(value: String?): String = qqWordBody(decodeQqLyricEnvelope(value))

private fun qqWordBody(text: String): String {
    val match = QQ_QRC_CONTENT.find(text) ?: QQ_QRC_CONTENT.find(decodeQqHtmlEntities(text))
    val body = match?.groupValues?.get(2)?.replace("\\n", "\n") ?: text
    return normalizeQqLyricText(body)
}

internal fun qqLyricPayload(lyric: String?, translation: String?, qrc: String?): PlatformLyricsPayload? {
    val main = decodeQqLyricEnvelope(lyric)
    val words = sequenceOf(decodeQqWordTimedSource(qrc), qqWordBody(main))
        .firstOrNull { WordTimedLyricsParser.containsWordTimings(it, LyricWordTimingFormat.QRC) }
    val original = normalizeQqLyricText(main)
        .takeIf { QQ_STANDARD_LRC.containsMatchIn(it) && isUsableTimedLyrics(it) }
        ?: decodeQqWordTimedLyrics(words)
    val translatedLrc = decodeQqLyricText(translation).takeIf(String::isNotBlank)
    if (original.isBlank() && translatedLrc == null) return null
    return PlatformLyricsPayload(original, translatedLrc, words, LyricWordTimingFormat.QRC.takeIf { words != null })
}

internal fun mergeQqLyrics(
    primary: PlatformLyricsPayload?,
    legacy: PlatformLyricsPayload?,
): PlatformLyricsPayload? {
    val original = sequenceOf(primary, legacy)
        .filterNotNull().filter { isUsableTimedLyrics(it.originalLrc) }
        .firstOrNull()
        ?: return null
    val translation = sequenceOf(primary, legacy)
        .mapNotNull { it?.translationLrc?.takeIf(::isUsableTimedLyrics) }
        .firstOrNull()
    val timing = sequenceOf(original, primary, legacy).filterNotNull()
        .firstOrNull { it.wordTimedLyrics != null && it.wordTimingFormat != null }
    return original.copy(translationLrc = translation,
        wordTimedLyrics = timing?.wordTimedLyrics, wordTimingFormat = timing?.wordTimingFormat)
}

internal fun qqCookieUin(cookie: String?): String {
    val values = cookie.orEmpty().split(';').mapNotNull { segment ->
        val index = segment.indexOf('=')
        if (index <= 0) null
        else segment.substring(0, index).trim() to segment.substring(index + 1).trim()
    }.toMap()
    return sequenceOf("wxuin", "uin", "qqmusic_uin", "musicid", "userid")
        .mapNotNull { values[it]?.takeIf(String::isNotBlank) }
        .firstOrNull().orEmpty()
        .removePrefix("o")
        .trimStart('0')
        .filter(Char::isDigit)
        .ifBlank { "0" }
}

private fun decodeQqHtmlEntities(value: String): String {
    var decoded = value.replace(QQ_HEX_ENTITY) { match ->
        codePointText(match.groupValues[1].toIntOrNull(16)) ?: match.value
    }.replace(QQ_DECIMAL_ENTITY) { match ->
        codePointText(match.groupValues[1].toIntOrNull()) ?: match.value
    }
    listOf(
        "&quot;" to "\"",
        "&apos;" to "'",
        "&lt;" to "<",
        "&gt;" to ">",
        "&nbsp;" to " ",
        "&amp;" to "&",
    ).forEach { (entity, replacement) ->
        decoded = decoded.replace(Regex(Regex.escape(entity), RegexOption.IGNORE_CASE), replacement)
    }
    return decoded
}

private fun codePointText(codePoint: Int?): String? = codePoint
    ?.takeIf(Character::isValidCodePoint)
    ?.let { String(Character.toChars(it)) }

private val QQ_BASE64 = Regex("^[A-Za-z0-9+/]+={0,2}$")
private val QQ_QRC_CONTENT = Regex("""LyricContent\s*=\s*(["'])(.*?)\1""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val QQ_STANDARD_LRC = Regex("""(?m)^\s*\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?]""")
private val QQ_HEX_ENTITY = Regex("&#x([0-9a-f]+);", RegexOption.IGNORE_CASE)
private val QQ_DECIMAL_ENTITY = Regex("&#(\\d+);")
