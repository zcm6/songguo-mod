package com.songguomusic.app.data.model

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import com.songguomusic.app.data.cache.hasQqFavoriteIdentity
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
enum class MusicSource {
    LOCAL,
    NETEASE,
    QQ,
    KUGOU,
    SPOTIFY,
    QISHUI,
    BODIAN,
    PLUGIN,
    ;

    val displayName: String
        get() = when (this) {
            LOCAL -> "本地音乐"
            NETEASE -> "网易云音乐"
            QQ -> "QQ 音乐"
            KUGOU -> "酷狗音乐"
            SPOTIFY -> "Spotify"
            QISHUI -> "汽水音乐"
            BODIAN -> "波点音乐"
            PLUGIN -> "插件"
        }

    companion object {
        val onlineSearchSources = listOf(NETEASE, QQ, KUGOU, QISHUI, BODIAN, PLUGIN)
    }
}

/** 单一写入路由规则：红心与歌单操作绝不跨平台回落。 */
enum class AccountWriteTarget { LOCAL_DATABASE, NETEASE_ACCOUNT, SOURCE_ACCOUNT }

val MusicSource.accountWriteTarget: AccountWriteTarget
    get() = when (this) {
        MusicSource.LOCAL -> AccountWriteTarget.LOCAL_DATABASE
        MusicSource.NETEASE -> AccountWriteTarget.NETEASE_ACCOUNT
        MusicSource.QQ, MusicSource.KUGOU, MusicSource.SPOTIFY, MusicSource.QISHUI, MusicSource.BODIAN, MusicSource.PLUGIN -> AccountWriteTarget.SOURCE_ACCOUNT
    }

/** 一首歌曲；本地歌曲使用 MediaStore，在线歌曲携带短期有效的播放地址。 */
@Serializable
data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val path: String?,
    val dateAddedSec: Long,
    val track: Int,
    val source: MusicSource = MusicSource.LOCAL,
    /** 平台原始 ID。新增字段带默认值，旧版 DataStore 会话可继续反序列化。 */
    val remoteId: String? = null,
    val remoteArtworkUrl: String? = null,
    val remoteStreamUrl: String? = null,
    /** 来源提供的附加信息，例如 MediaStore 歌手标识、专辑艺人和酷狗音质 Hash。 */
    val platformData: Map<String, String> = emptyMap(),
    /** 不向 Media3 暴露音频直链的平台使用其官方 App/网页 URI 播放。 */
    val externalPlaybackUri: String? = null,
    val isTrial: Boolean = false,
    /** Same-source catalog identities; defaults keep older saved queues and disk caches readable. */
    val catalogArtists: List<CatalogArtist> = emptyList(),
    val catalogAlbum: CatalogAlbum? = null,
    /** Stable plugin identity is separate from its source-provided track ID. */
    val pluginId: String? = null,
    /** Short-lived transport credentials are resolved again after session restoration. */
    @Transient val remoteHeaders: Map<String, String> = emptyMap(),
    /** Persistent URI for a local file outside the MediaStore ID namespace. */
    val localContentUri: String? = null,
    /** Single-response media authorization. Never part of saved queues, backups or network headers. */
    @Transient internal val qishuiPlayback: QishuiPlaybackSession? = null,
) {
    @Transient
    private var cachedAlbumArtUri: Uri? = null

    @Transient
    private var cachedStableKey: String? = null

    val contentUri: Uri
        get() = remoteStreamUrl?.let(Uri::parse)
            ?: localContentUri?.let(Uri::parse)
            ?: ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)

    val albumArtUri: Uri
        get() = cachedAlbumArtUri ?: (remoteArtworkUrl?.let(Uri::parse)
            ?: ContentUris.withAppendedId(ARTWORK_BASE_URI, albumId)).also { cachedAlbumArtUri = it }

    val isLocal: Boolean
        get() = source == MusicSource.LOCAL

    val stableKey: String
        get() = cachedStableKey ?: "$sourceIdentity:${remoteId ?: id}".also { cachedStableKey = it }

    val sourceIdentity: String
        get() = if (source == MusicSource.PLUGIN) "PLUGIN:${pluginId.orEmpty()}" else source.name

    val sourceDisplayName: String
        get() {
            if (source != MusicSource.PLUGIN) return source.displayName
            val name = platformData["pluginName"] ?: pluginId ?: source.displayName
            val actualSource = platformData["pluginActualSource"]?.takeIf(String::isNotBlank)
            return if (actualSource == null) name else "$name · 音频来自 $actualSource"
        }

    val displayArtist: String
        get() = artist.ifBlank { UNKNOWN_ARTIST }

    companion object {
        internal const val ARTWORK_URI_BASE = "content://media/external/audio/albumart"
        internal val ARTWORK_BASE_URI: Uri by lazy(LazyThreadSafetyMode.PUBLICATION) { Uri.parse(ARTWORK_URI_BASE) }
        const val UNKNOWN_ARTIST = "未知歌手"
        const val UNKNOWN_ALBUM = "未知专辑"
    }
}

/** Older NetEase rows store the service ID in id. A supplied remote ID must itself be valid. */
internal fun Song.neteaseServiceId(): Long? {
    if (source != MusicSource.NETEASE) return null
    val providerId = remoteId?.takeIf(String::isNotBlank)
    return (if (providerId == null) id else providerId.toLongOrNull())?.takeIf { it > 0L }
}

/** A device-local surrogate ID cannot establish membership in a QQ account's favorites. */
internal fun Song.hasPlatformFavoriteKey(liked: Set<String>): Boolean =
    if (source == MusicSource.QQ) hasQqFavoriteIdentity(liked, this) else stableKey in liked

/** 专辑（由歌曲聚合而来） */
data class Album(
    val albumId: Long,
    val name: String,
    val artist: String,
    val songCount: Int,
) {
    val artworkUri: Uri
        get() = ContentUris.withAppendedId(Song.ARTWORK_BASE_URI, albumId)

    companion object {
        private const val ARTWORK_URI_BASE = "content://media/external/audio/albumart"
    }
}

/** 歌手（由歌曲聚合而来） */
data class Artist(
    val name: String,
    val songCount: Int,
)

/** A syllable or word cue using Kotlin/JavaScript UTF-16 character indices. */
data class LyricWord(
    val text: String,
    val timeMs: Long,
    val durationMs: Long,
    val startChar: Int,
    val endChar: Int,
)

/** The provider's actual word-timed format, never inferred from evenly divided characters. */
enum class LyricWordTimingFormat { YRC, QRC, KRC }

/** 单行歌词，估算的逐字时间由 [wordTimingsEstimated] 标记。 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    val durationMs: Long? = null,
    val words: List<LyricWord> = emptyList(),
    val wordTimingsEstimated: Boolean = false,
)

/** 完整歌词文档 */
data class LyricDocument(
    val lines: List<LyricLine>,
    val metadata: Map<String, String> = emptyMap(),
) {
    /** 返回当前时刻所在的行下标；未开始返回 -1 */
    fun indexAt(ms: Long): Int {
        if (lines.isEmpty() || ms < lines[0].timeMs) return -1
        var lo = 0
        var hi = lines.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (lines[mid].timeMs <= ms) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** 当前行的演唱进度（0..1，用于卡拉OK渐变） */
    fun progressAt(index: Int, ms: Long): Float {
        if (index < 0 || index >= lines.size) return 0f
        val start = lines[index].timeMs
        val end = lines.getOrNull(index + 1)?.timeMs ?: (start + 4000)
        if (end <= start) return 1f
        return ((ms - start).toFloat() / (end - start).toFloat()).coerceIn(0f, 1f)
    }
}
