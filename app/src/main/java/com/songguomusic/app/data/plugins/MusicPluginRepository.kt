package com.songguomusic.app.data.plugins

import com.songguomusic.app.data.model.*
import com.songguomusic.app.lyrics.LrcParser
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Converts MyGo values at the source boundary; audio remains owned by PlayerController. */
@Singleton
class MusicPluginRepository @Inject constructor(
    val store: MusicPluginStore,
    private val runtime: MusicPluginRuntime,
) {
    private val initialization = Mutex()
    private var initialized = false
    val loginRequest = runtime.loginRequest
    private val mutableAccountChanges = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val accountChanges = mutableAccountChanges.asSharedFlow()
    private val mutableContentChanges = MutableSharedFlow<String>(extraBufferCapacity = 32,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    val contentChanges = mutableContentChanges.asSharedFlow()

    suspend fun initialize() = initialization.withLock {
        if (!initialized) {
            store.initialize()
            initialized = true
        }
    }

    suspend fun capabilities(id: String): Set<String> {
        initialize()
        return runtime.capabilities(id)
    }

    suspend fun call(id: String, method: String, args: JsonObject = JsonObject(emptyMap()), expectedAccountScope: String? = null): JsonElement {
        initialize()
        val accountBefore = accountScope(id)
        try {
            val value = runtime.call(id, method, args) {
                if (accountScope(id) != (expectedAccountScope ?: accountBefore)) {
                    throw MusicPluginException("音源账号已变化，请刷新后重试", "changed")
                }
            }
            if (method in setOf("like", "likeEpisode", "saveAlbum", "followArtist", "savePlaylist", "subscribeShow",
                    "createPlaylist", "renamePlaylist", "deletePlaylist", "addToPlaylist", "removeFromPlaylist", "movePlaylistTrack", "played")) {
                mutableContentChanges.tryEmit(id)
            }
            return value
        } finally {
            if (accountScope(id) != accountBefore) mutableAccountChanges.tryEmit(id)
        }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        initialize()
        runtime.close(id)
        store.setEnabled(id, enabled)
        if (enabled) {
            try { capabilities(id) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                val hash = store.plugins.value.firstOrNull { it.manifest.id == id }?.contentHash
                store.updateRuntimeState(id, emptySet(), error.message ?: "插件加载失败", hash)
                throw error
            }
        }
    }

    suspend fun close(id: String) = runtime.close(id)

    suspend fun setSetting(id: String, key: String, value: String) {
        store.setSetting(id, key, value)
        try {
            if ("setSetting" in store.plugins.value.firstOrNull { it.manifest.id == id }?.capabilities.orEmpty()) {
                call(id, "setSetting", buildJsonObject { put("key", key); put("value", value) })
            }
        } finally { close(id) }
    }

    suspend fun account(id: String): JsonElement? {
        val before = accountScope(id)
        if ("account" !in capabilities(id)) return null
        val result = call(id, "account").takeUnless { it is JsonNull }
        if (result == null) {
            store.storageRemove(id, "__song.account")
            store.storageRemove(id, "__song.accountCredential")
        } else {
            store.storageSet(id, "__song.account", result)
            store.storageSet(id, "__song.accountCredential", JsonPrimitive(credentialScope(id)))
        }
        if (accountScope(id) != before) mutableAccountChanges.tryEmit(id)
        return result
    }

    suspend fun signIn(id: String): JsonElement {
        val before = accountScope(id)
        val result = call(id, "signIn")
        account(id)
        if (accountScope(id) != before) mutableAccountChanges.tryEmit(id)
        return result
    }

    suspend fun signOut(id: String) {
        val before = accountScope(id)
        call(id, "signOut")
        store.storageRemove(id, "__song.account")
        store.storageRemove(id, "__song.accountCredential")
        close(id)
        if (accountScope(id) != before) mutableAccountChanges.tryEmit(id)
    }

    fun finishLogin(token: String, cookie: String?, cancelled: Boolean = false) = runtime.finishLogin(token, cookie, cancelled)

    private fun activeAccount(id: String): JsonObject? {
        val account = store.storageGet(id, "__song.account") as? JsonObject
        val known = store.storageGet(id, "account") as? JsonObject
        val session = store.storageGet(id, "session") as? JsonObject
        return when (id) {
            "netease" -> (session?.get("account") as? JsonObject).takeIf { !session?.text("cookie").isNullOrBlank() }
            "bilibili" -> known.takeIf { !storageText(id, "cookie").isNullOrBlank() }
            "mygotify" -> account.takeIf {
                !storageText(id, "sp_dc").isNullOrBlank() && storageText(id, "__song.accountCredential") == credentialScope(id)
            }
            else -> account ?: known ?: session?.get("account") as? JsonObject
        }
    }

    fun isSignedIn(id: String): Boolean {
        if (store.plugins.value.none { it.manifest.id == id }) return false
        return runCatching { !activeAccount(id)?.text("id").isNullOrBlank() }.getOrDefault(false)
    }

    fun accountSnapshot(id: String): JsonObject? =
        if (isSignedIn(id)) runCatching { activeAccount(id) }.getOrNull() else null

    fun accountScope(id: String): String {
        if (store.plugins.value.none { it.manifest.id == id }) return "guest"
        return runCatching {
            val accountId = activeAccount(id)?.text("id")?.takeIf(String::isNotBlank)
            if (accountId != null) "account:" + digest("$id\u0000$accountId") else credentialScope(id)
        }.getOrDefault("guest")
    }

    /** A credential replacement must be observed even while the displayed account is unchanged. */
    internal fun liveMetadataCacheScope(id: String): String? {
        if (store.plugins.value.none { it.manifest.id == id }) return null
        return "${accountScope(id)}:${credentialScope(id)}"
    }

    /** Only an account confirmed for the current credential can own a persistent lyric entry. */
    internal fun persistentMetadataAccountScope(id: String): String? {
        if (store.plugins.value.none { it.manifest.id == id }) return null
        val credential = credentialScope(id)
        val activeId = activeAccount(id)?.text("id")?.takeIf(String::isNotBlank)
        val confirmedId = (store.storageGet(id, "__song.account") as? JsonObject)?.text("id")
        return verifiedPluginMetadataCacheOwner(
            accountScope(id), credential,
            activeId != null && activeId == confirmedId,
            storageText(id, "__song.accountCredential") == credential,
        )
    }

    private fun credentialScope(id: String): String {
        val session = store.storageGet(id, "session") as? JsonObject
        val credential = if (id == "mygotify") storageText(id, "sp_dc") else session?.text("cookie") ?: storageText(id, "cookie")
        return if (credential.isNullOrBlank()) "guest" else "credential:" + digest(credential)
    }

    private fun storageText(id: String, key: String): String? =
        (store.storageGet(id, key) as? JsonPrimitive)?.contentOrNull

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(it.toInt() and 255) }

    fun canPlay(song: Song): Boolean = store.plugins.value.any {
        it.manifest.id == song.pluginId && it.enabled && (it.capabilities.isEmpty() || "stream" in it.capabilities)
    }

    suspend fun searchSongs(query: String, limit: Int = 20, offset: Int = 0): List<Song> {
        initialize()
        return coroutineScope {
            store.plugins.value.filter { it.enabled && (it.capabilities.isEmpty() || "search" in it.capabilities) }.map { plugin ->
                async {
                    try {
                        val id = plugin.manifest.id
                        if ("search" !in capabilities(id)) emptyList()
                        else {
                            val account = accountScope(id)
                            val value = call(id, "search", buildJsonObject {
                                put("query", query); put("kind", "tracks"); put("offset", offset)
                            }, expectedAccountScope = account)
                            if (accountScope(id) == account) songs(id, value).take(limit) else emptyList()
                        }
                    } catch (error: CancellationException) { throw error }
                    catch (_: Exception) { emptyList() }
                }
            }.awaitAll().flatten()
        }
    }

    suspend fun resolvePlayback(song: Song, quality: String? = null): Song {
        val id = requireNotNull(song.pluginId) { "歌曲缺少插件身份" }
        initialize()
        val plugin = store.plugins.value.firstOrNull { it.manifest.id == id && it.enabled }
            ?: throw MusicPluginException("此音源已停用，请在插件管理中启用", "disabled")
        val identity = accountScope(id)
        val requestedQuality = quality ?: store.setting(id, "songPlaybackQuality")
            .takeIf { it in setOf("standard", "high", "lossless") } ?: "high"
        val value = call(id, "stream", buildJsonObject { put("id", song.remoteId.orEmpty()); put("quality", requestedQuality) }, identity).jsonObject
        val current = store.plugins.value.firstOrNull { it.manifest.id == id && it.enabled }
        if (current?.contentHash != plugin.contentHash || accountScope(id) != identity) {
            throw MusicPluginException("插件或账号已变化，请重新播放", "changed")
        }
        val url = value.text("url").orEmpty()
        require(url.toHttpUrlOrNull() != null) { "插件未返回可用的流媒体地址" }
        val headers = (value["headers"] as? JsonObject)
            ?.mapNotNull { (key, item) -> (item as? JsonPrimitive)?.contentOrNull?.let { key to it } }
            ?.toMap()
            .orEmpty()
        val data = song.platformData.toMutableMap()
        value.text("type")?.let { data["pluginStreamType"] = it }
        value.text("actualSource")?.let { data["pluginActualSource"] = it }
        value.text("actualTrackId")?.let { data["pluginActualTrackId"] = it }
        value.text("quality")?.let { data["pluginQuality"] = it }
        return song.copy(remoteStreamUrl = url, remoteHeaders = headers, platformData = data)
    }

    suspend fun played(song: Song) {
        val id = song.pluginId ?: return
        if ("played" in capabilities(id)) call(id, "played", buildJsonObject { put("id", song.remoteId.orEmpty()) })
    }

    fun songs(id: String, element: JsonElement): List<Song> {
        val rows = when (element) {
            is JsonArray -> element
            is JsonObject -> element["tracks"] as? JsonArray ?: element["episodes"] as? JsonArray ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        val name = store.plugins.value.firstOrNull { it.manifest.id == id }?.manifest?.name ?: id
        return rows.mapNotNull { row ->
            val track = row as? JsonObject ?: return@mapNotNull null
            val trackId = track.text("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val album = track["album"] as? JsonObject
            val artists = track["artists"] as? JsonArray
            val key = "$id:$trackId"
            val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            var numericId = 0L
            for (byte in digest.take(8)) numericId = (numericId shl 8) or (byte.toLong() and 255)
            val data = buildMap {
                put("pluginName", name)
                if (track["showId"] != null) put("pluginKind", "episode")
                if (track["unavailable"]?.jsonPrimitive?.booleanOrNull == true) put("pluginUnavailable", "true")
                if (id == "mygotify") put("pluginActualSource", "YouTube Music")
            }
            Song(
                id = numericId and Long.MAX_VALUE, title = track.text("name") ?: track.text("title") ?: "未知歌曲",
                artist = artists?.mapNotNull { (it as? JsonObject)?.text("name") }?.joinToString(" / ")
                    ?: track.text("artist") ?: Song.UNKNOWN_ARTIST,
                album = album?.text("name") ?: Song.UNKNOWN_ALBUM,
                albumId = album?.text("id")?.toLongOrNull() ?: 0,
                durationMs = track.number("duration") ?: track.number("durationMs") ?: 0,
                path = null, dateAddedSec = 0, track = 0, source = MusicSource.PLUGIN,
                remoteId = trackId, remoteArtworkUrl = track.text("imageUrl") ?: album?.text("imageUrl"),
                platformData = data, pluginId = id,
            )
        }
    }

    suspend fun lyrics(song: Song): LyricDocument? =
        lyricsPayload(song)?.let { parsePluginLyrics(song.pluginId.orEmpty(), it) }

    /** The lyric-only response is retained before display transforms for offline reuse. */
    suspend fun lyricsPayload(song: Song): JsonObject? {
        val id = song.pluginId ?: return null
        if ("lyrics" !in capabilities(id)) return null
        return call(id, "lyrics", buildJsonObject { put("id", song.remoteId.orEmpty()) }) as? JsonObject
    }
}

internal fun verifiedPluginMetadataCacheOwner(
    accountScope: String,
    credentialScope: String,
    accountMatches: Boolean,
    credentialMatches: Boolean,
): String? = when {
    accountScope == "guest" && credentialScope == "guest" -> "guest"
    accountScope.startsWith("account:") && accountMatches && credentialMatches -> accountScope
    else -> null
}

/** Shared by live plugin reads and the same plugin's persisted lyric-only payload. */
internal fun parsePluginLyrics(id: String, value: JsonObject): LyricDocument? {
    val parsed = (value["lines"] as? JsonArray).orEmpty().mapNotNull { element ->
        val line = element as? JsonObject ?: return@mapNotNull null
        val fragments = (line["words"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val text = line.text("text")?.takeIf(String::isNotBlank)
            ?: fragments.joinToString("") { it.text("text").orEmpty() }
        var nextCharacter = 0
        val words = fragments.mapNotNull wordLoop@{ word ->
            val wordText = word.text("text").orEmpty()
            if (wordText.isEmpty()) return@wordLoop null
            val from = text.indexOf(wordText, nextCharacter)
            if (from < 0) return@wordLoop null
            nextCharacter = from + wordText.length
            val start = word.number("start")?.takeIf { it >= 0L } ?: return@wordLoop null
            val duration = word.number("duration") ?: word.number("end")?.minus(start) ?: 0L
            if (duration < 0L || wordText.isBlank()) return@wordLoop null
            LyricWord(wordText, start, duration, from, nextCharacter)
        }
        val start = (line.number("start") ?: line.number("time") ?: words.minOfOrNull(LyricWord::timeMs))
            ?.takeIf { it >= 0L } ?: return@mapNotNull null
        val duration = line.number("duration") ?: line.number("end")?.let { (it - start).coerceAtLeast(0) }
        LyricLine(start, text, line.text("translation"), duration, words)
    }.sortedBy { it.timeMs }
    return parsed.takeIf { it.isNotEmpty() }?.let { LyricDocument(it, mapOf("source" to "plugin:$id")) }
        ?: value.text("lrc")?.let { LrcParser.parse(it, value.text("translation")) }
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(key: String): Long? = (get(key) as? JsonPrimitive)?.longOrNull
