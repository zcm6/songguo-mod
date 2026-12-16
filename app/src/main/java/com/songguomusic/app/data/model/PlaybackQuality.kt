package com.songguomusic.app.data.model

import kotlinx.serialization.Serializable

/** 用户选择的在线音源品质；自动播放可兼容回退，用户显式切换必须命中所选档位。 */
@Serializable
enum class PlaybackQuality {
    SKY,
    JYMASTER,
    VIVID,
    JYEFFECT,
    NAC,
    HI_RES,
    LOSSLESS,
    HIGH,
    STANDARD,
    ;

    val rank: Int
        get() = when (this) {
            SKY -> 9
            JYMASTER -> 8
            VIVID -> 7
            JYEFFECT -> 6
            NAC -> 5
            HI_RES -> 4
            LOSSLESS -> 3
            HIGH -> 2
            STANDARD -> 1
        }

    companion object {
        fun fromStored(value: String?): PlaybackQuality? = when (value?.trim()?.lowercase()) {
            "sky", "surround", "surround_audio", "immersive" -> SKY
            "jymaster", "master", "studio", "svip", "ai00" -> JYMASTER
            "vivid", "audio_vivid", "audio-vivid" -> VIVID
            "jyeffect", "spatial", "spatial_audio" -> JYEFFECT
            "nac", "tl01" -> NAC
            "hi_res", "hires", "hi-res", "highres", "highest", "rs01" -> HI_RES
            "lossless", "flac", "sq" -> LOSSLESS
            "high", "exhigh", "320", "320k", "hq" -> HIGH
            "standard", "normal", "higher", "192", "192k", "128", "128k", "std" -> STANDARD
            else -> entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
        }
    }
}

data class PlaybackQualityOption(
    val quality: PlaybackQuality,
    val title: String,
    val subtitle: String,
    val membershipLabel: String? = null,
    val requiresSvip: Boolean = false,
    val isAvailable: Boolean = true,
    val unavailableReason: String? = null,
)

val DownloadableMusicSources = setOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.QISHUI)

fun MusicSource.supportsSongDownload(): Boolean = this in DownloadableMusicSources

enum class HiFiAdviceTier {
    ULTIMATE, RECOMMENDED, SOLID, SPATIAL_HINT, INCOMPATIBLE_WARNING, STANDARD_LOSSY, UNAVAILABLE,
}

data class HiFiDownloadAdvice(
    val tier: HiFiAdviceTier,
    val badgeLabel: String?,
    val summary: String,
    val warning: Boolean = false,
)

fun hifiDownloadAdvice(source: MusicSource, quality: PlaybackQuality): HiFiDownloadAdvice? {
    if (!source.supportsSongDownload() || playbackQualityOptions(source).none { it.quality == quality }) return null
    return when (quality) {
        PlaybackQuality.JYMASTER -> HiFiDownloadAdvice(HiFiAdviceTier.ULTIMATE, "HiFi 极致",
            if (source == MusicSource.QQ) "AI00 母带 FLAC，优先保留细节" else "母带优先，ECHO 支持最高 24bit/192kHz 立体声 FLAC")
        PlaybackQuality.HI_RES -> HiFiDownloadAdvice(HiFiAdviceTier.RECOMMENDED, "ECHO 推荐", "高解析度立体声，适合细听")
        PlaybackQuality.LOSSLESS -> if (source == MusicSource.NETEASE)
            HiFiDownloadAdvice(HiFiAdviceTier.SOLID, "ECHO 稳妥", "无损 FLAC，兼顾兼容性与容量")
        else HiFiDownloadAdvice(HiFiAdviceTier.RECOMMENDED, "ECHO 推荐", "立体声 FLAC，适合便携无损播放")
        PlaybackQuality.JYEFFECT -> HiFiDownloadAdvice(HiFiAdviceTier.SPATIAL_HINT, "空间渲染", "空间效果取决于音源与播放设备")
        PlaybackQuality.SKY, PlaybackQuality.VIVID -> HiFiDownloadAdvice(
            HiFiAdviceTier.INCOMPATIBLE_WARNING, null, "多声道可能无法在 ECHO 播放，建议选择立体声无损", warning = true)
        PlaybackQuality.NAC -> HiFiDownloadAdvice(HiFiAdviceTier.UNAVAILABLE, null, "暂不支持 NAC / TL01 解码与下载")
        PlaybackQuality.HIGH, PlaybackQuality.STANDARD -> HiFiDownloadAdvice(HiFiAdviceTier.STANDARD_LOSSY, null,
            if (source == MusicSource.QISHUI) "AAC 有损压缩，节省空间" else "MP3 有损压缩，节省空间")
    }
}

val PlaybackQualitySources = setOf(
    MusicSource.NETEASE,
    MusicSource.QQ,
    MusicSource.KUGOU,
    MusicSource.QISHUI,
    MusicSource.BODIAN,
)

fun MusicSource.supportsPlaybackQuality(): Boolean = this in PlaybackQualitySources

fun defaultPlaybackQuality(source: MusicSource): PlaybackQuality = when (source) {
    MusicSource.NETEASE -> PlaybackQuality.HI_RES
    MusicSource.QQ, MusicSource.KUGOU, MusicSource.BODIAN -> PlaybackQuality.LOSSLESS
    MusicSource.QISHUI -> PlaybackQuality.HIGH
    else -> PlaybackQuality.STANDARD
}

fun normalizePlaybackQuality(source: MusicSource, quality: PlaybackQuality): PlaybackQuality = when (source) {
    MusicSource.NETEASE -> when (quality) {
        PlaybackQuality.NAC -> PlaybackQuality.STANDARD
        else -> quality
    }
    MusicSource.QQ -> when (quality) {
        // v1.0.31 stored QQ's former RS01/HI_RES choice. RS01 is now represented by the
        // provider's top master preference so existing users keep requesting the top tier.
        PlaybackQuality.HI_RES,
        PlaybackQuality.SKY,
        PlaybackQuality.VIVID,
        PlaybackQuality.JYEFFECT,
        -> PlaybackQuality.JYMASTER
        else -> quality
    }
    MusicSource.KUGOU -> when (quality) {
        PlaybackQuality.JYEFFECT,
        PlaybackQuality.NAC,
        -> PlaybackQuality.HI_RES
        else -> quality
    }
    MusicSource.QISHUI, MusicSource.BODIAN -> when (quality) {
        PlaybackQuality.LOSSLESS,
        PlaybackQuality.HIGH,
        PlaybackQuality.STANDARD,
        -> quality
        else -> PlaybackQuality.LOSSLESS
    }
    else -> PlaybackQuality.STANDARD
}

fun playbackQualityOptions(source: MusicSource): List<PlaybackQualityOption> = when (source) {
    MusicSource.NETEASE -> listOf(
        PlaybackQualityOption(
            PlaybackQuality.SKY,
            "沉浸环绕声",
            "Surround Audio",
            membershipLabel = "SVIP",
            requiresSvip = true,
        ),
        PlaybackQualityOption(
            PlaybackQuality.JYMASTER,
            "超清母带",
            "SVIP / 最高规格",
            membershipLabel = "SVIP",
            requiresSvip = true,
        ),
        PlaybackQualityOption(
            PlaybackQuality.VIVID,
            "臻音全景声",
            "Audio Vivid",
            membershipLabel = "SVIP",
            requiresSvip = true,
        ),
        PlaybackQualityOption(PlaybackQuality.JYEFFECT, "高清臻音", "Spatial Audio", membershipLabel = "黑胶VIP"),
        PlaybackQualityOption(PlaybackQuality.HI_RES, "高解析度无损", "Hi-Res", membershipLabel = "黑胶VIP"),
        PlaybackQualityOption(PlaybackQuality.LOSSLESS, "无损 SQ", "FLAC 优先", membershipLabel = "黑胶VIP"),
        PlaybackQualityOption(PlaybackQuality.HIGH, "极高 HQ", "320kbps", membershipLabel = "免费"),
        PlaybackQualityOption(PlaybackQuality.STANDARD, "标准", "128kbps", membershipLabel = "免费"),
    )
    MusicSource.QQ -> listOf(
        PlaybackQualityOption(PlaybackQuality.JYMASTER, "臻品母带", "AI00", requiresSvip = true),
        PlaybackQualityOption(
            PlaybackQuality.NAC,
            "NAC",
            "TL01",
            isAvailable = false,
            unavailableReason = "当前播放器暂不支持 NAC 解码",
        ),
        PlaybackQualityOption(PlaybackQuality.LOSSLESS, "SQ 无损", "F000 / FLAC"),
        PlaybackQualityOption(PlaybackQuality.HIGH, "HQ 高品质", "M800 / 320kbps"),
        PlaybackQualityOption(PlaybackQuality.STANDARD, "标准", "M500 / 128kbps"),
    )
    MusicSource.KUGOU -> listOf(
        PlaybackQualityOption(PlaybackQuality.JYMASTER, "蝰蛇母带", "viper_tape", membershipLabel = "超级VIP"),
        PlaybackQualityOption(PlaybackQuality.VIVID, "蝰蛇超清", "viper_clear", membershipLabel = "超级VIP"),
        PlaybackQualityOption(PlaybackQuality.SKY, "蝰蛇全景声", "viper_atmos", membershipLabel = "超级VIP"),
        PlaybackQualityOption(PlaybackQuality.HI_RES, "Hi-Res音质", "高解析", membershipLabel = "豪华VIP"),
        PlaybackQualityOption(PlaybackQuality.LOSSLESS, "无损音质", "FLAC", membershipLabel = "豪华VIP"),
        PlaybackQualityOption(PlaybackQuality.HIGH, "高品音质", "320kbps", membershipLabel = "豪华VIP"),
        PlaybackQualityOption(PlaybackQuality.STANDARD, "标准音质", "128kbps", membershipLabel = "免费"),
    )
    MusicSource.QISHUI -> listOf(
        PlaybackQualityOption(PlaybackQuality.LOSSLESS, "无损音质", "FLAC"),
        PlaybackQualityOption(PlaybackQuality.HIGH, "极高 HQ", "256kbps AAC"),
        PlaybackQualityOption(PlaybackQuality.STANDARD, "标准", "128kbps AAC"),
    )
    MusicSource.BODIAN -> listOf(
        PlaybackQualityOption(PlaybackQuality.LOSSLESS, "无损音质", "FLAC"),
        PlaybackQualityOption(PlaybackQuality.HIGH, "极高 HQ", "320kbps MP3"),
        PlaybackQualityOption(PlaybackQuality.STANDARD, "标准", "128kbps MP3"),
    )
    else -> emptyList()
}

fun PlaybackQuality.requiresSvipFor(source: MusicSource): Boolean =
    playbackQualityOptions(source).firstOrNull { it.quality == this }?.requiresSvip == true

fun playbackQualityFallbackChain(
    source: MusicSource,
    requested: PlaybackQuality,
): List<PlaybackQuality> {
    val normalized = normalizePlaybackQuality(source, requested)
    val options = playbackQualityOptions(source)
    val start = options.indexOfFirst { it.quality == normalized }.takeIf { it >= 0 } ?: 0
    return options.drop(start).filter(PlaybackQualityOption::isAvailable).map(PlaybackQualityOption::quality)
}

fun playbackQualityLongLabel(source: MusicSource, quality: PlaybackQuality): String {
    val normalized = normalizePlaybackQuality(source, quality)
    return playbackQualityOptions(source)
        .firstOrNull { it.quality == normalized }
        ?.title
        ?: normalized.name
}

fun playbackQualityShortLabel(source: MusicSource, quality: PlaybackQuality): String = when (source) {
    MusicSource.NETEASE -> when (normalizePlaybackQuality(source, quality)) {
        PlaybackQuality.SKY -> "环绕"
        PlaybackQuality.JYMASTER -> "母带"
        PlaybackQuality.VIVID -> "全景"
        PlaybackQuality.JYEFFECT -> "臻音"
        PlaybackQuality.NAC -> "STD"
        PlaybackQuality.HI_RES -> "Hi-Res"
        PlaybackQuality.LOSSLESS -> "SQ"
        PlaybackQuality.HIGH -> "HQ"
        PlaybackQuality.STANDARD -> "STD"
    }
    MusicSource.QQ -> when (normalizePlaybackQuality(source, quality)) {
        PlaybackQuality.JYMASTER -> "母带"
        PlaybackQuality.NAC -> "NAC"
        PlaybackQuality.LOSSLESS -> "SQ"
        PlaybackQuality.HIGH -> "HQ"
        PlaybackQuality.STANDARD -> "STD"
        else -> "母带"
    }
    MusicSource.KUGOU -> when (normalizePlaybackQuality(source, quality)) {
        PlaybackQuality.JYMASTER -> "母带"
        PlaybackQuality.VIVID -> "超清"
        PlaybackQuality.SKY -> "全景"
        PlaybackQuality.HI_RES -> "Hi-Res"
        PlaybackQuality.LOSSLESS -> "SQ"
        PlaybackQuality.HIGH -> "HQ"
        PlaybackQuality.STANDARD -> "STD"
        else -> "Hi-Res"
    }
    MusicSource.QISHUI, MusicSource.BODIAN -> when (normalizePlaybackQuality(source, quality)) {
        PlaybackQuality.LOSSLESS -> "SQ"
        PlaybackQuality.HIGH -> "HQ"
        PlaybackQuality.STANDARD -> "STD"
        else -> "HQ"
    }
    else -> ""
}

fun PlaybackQuality.neteaseLevel(): String = when (this) {
    PlaybackQuality.SKY -> "sky"
    PlaybackQuality.JYMASTER -> "jymaster"
    PlaybackQuality.VIVID -> "vivid"
    PlaybackQuality.JYEFFECT -> "jyeffect"
    PlaybackQuality.NAC -> "standard"
    PlaybackQuality.HI_RES -> "hires"
    PlaybackQuality.LOSSLESS -> "lossless"
    PlaybackQuality.HIGH -> "exhigh"
    PlaybackQuality.STANDARD -> "standard"
}

/**
 * NetEase negotiates its Vivid rendition with the Android MP3 transport. Other quality levels
 * retain the regular FLAC negotiation. Keep both XEAPI and the legacy/plain fallback on this one
 * mapping so a transport fallback cannot silently change the requested representation.
 */
fun neteaseEncodeTypeForLevel(level: String): String =
    if (level.trim().equals("vivid", ignoreCase = true)) "mp3" else "flac"

fun PlaybackQuality.neteaseEncodeType(): String = neteaseEncodeTypeForLevel(neteaseLevel())

/** `sky` requires an explicit surround variant; other levels must omit this field. */
fun PlaybackQuality.neteaseImmerseType(): String? = if (this == PlaybackQuality.SKY) "c51" else null

fun PlaybackQuality.nominalBitrate(): Long = when (this) {
    PlaybackQuality.SKY,
    PlaybackQuality.JYMASTER,
    PlaybackQuality.VIVID,
    PlaybackQuality.JYEFFECT,
    PlaybackQuality.HI_RES,
    -> 1_999_000L
    PlaybackQuality.NAC -> 999_000L
    PlaybackQuality.LOSSLESS -> 1_411_000L
    PlaybackQuality.HIGH -> 320_000L
    PlaybackQuality.STANDARD -> 128_000L
}

const val PLAYBACK_REQUESTED_QUALITY_KEY = "playback_requested_quality"
const val PLAYBACK_RESOLVED_QUALITY_KEY = "playback_resolved_quality"
const val PLAYBACK_QUALITY_LABEL_KEY = "playback_quality_label"
const val PLAYBACK_QUALITY_BITRATE_KEY = "playback_quality_bitrate"
const val PLAYBACK_QUALITY_CAP_KEY = "playback_quality_cap"
const val PLAYBACK_AVAILABLE_QUALITIES_KEY = "playback_available_qualities"
const val PLAYBACK_UNAVAILABLE_QUALITIES_KEY = "playback_unavailable_qualities"

val Song.requestedPlaybackQuality: PlaybackQuality?
    get() = PlaybackQuality.fromStored(platformData[PLAYBACK_REQUESTED_QUALITY_KEY])

val Song.resolvedPlaybackQuality: PlaybackQuality?
    get() = PlaybackQuality.fromStored(platformData[PLAYBACK_RESOLVED_QUALITY_KEY])

val Song.playbackQualityCap: PlaybackQuality?
    get() = PlaybackQuality.fromStored(platformData[PLAYBACK_QUALITY_CAP_KEY])

/**
 * Per-song evidence collected from provider song details and exact URL responses.
 *
 * A missing key means “not inspected yet”; an empty encoded set means “inspected, no matching
 * app tier”. Keeping that distinction prevents a platform-wide preference from masquerading as a
 * quality that the current song actually provides.
 */
val Song.availablePlaybackQualities: Set<PlaybackQuality>?
    get() = platformData[PLAYBACK_AVAILABLE_QUALITIES_KEY]?.let(::decodePlaybackQualities)

val Song.unavailablePlaybackQualities: Set<PlaybackQuality>?
    get() = platformData[PLAYBACK_UNAVAILABLE_QUALITIES_KEY]?.let(::decodePlaybackQualities)

val Song.hasPlaybackQualityAvailability: Boolean
    get() = PLAYBACK_AVAILABLE_QUALITIES_KEY in platformData ||
        PLAYBACK_UNAVAILABLE_QUALITIES_KEY in platformData

fun Song.withPlaybackQualityAvailability(
    available: Collection<PlaybackQuality>,
    unavailable: Collection<PlaybackQuality>,
): Song {
    val normalizedAvailable = available
        .map { normalizePlaybackQuality(source, it) }
        .toSet()
    val normalizedUnavailable = unavailable
        .map { normalizePlaybackQuality(source, it) }
        .filterNot(normalizedAvailable::contains)
        .toSet()
    val updated = platformData.toMutableMap().apply {
        put(PLAYBACK_AVAILABLE_QUALITIES_KEY, encodePlaybackQualities(source, normalizedAvailable))
        put(PLAYBACK_UNAVAILABLE_QUALITIES_KEY, encodePlaybackQualities(source, normalizedUnavailable))
    }
    return copy(platformData = updated)
}

fun Song.mergePlaybackQualityAvailability(
    available: Collection<PlaybackQuality> = emptySet(),
    unavailable: Collection<PlaybackQuality> = emptySet(),
): Song = withPlaybackQualityAvailability(
    available = availablePlaybackQualities.orEmpty() + available,
    unavailable = unavailablePlaybackQualities.orEmpty() + unavailable,
)

fun Song.withPlaybackQuality(
    requested: PlaybackQuality,
    resolved: PlaybackQuality,
    bitrate: Long = resolved.nominalBitrate(),
): Song {
    val normalizedRequested = normalizePlaybackQuality(source, requested)
    val normalizedResolved = normalizePlaybackQuality(source, resolved)
    val updated = platformData.toMutableMap().apply {
        put(PLAYBACK_REQUESTED_QUALITY_KEY, normalizedRequested.name)
        put(PLAYBACK_RESOLVED_QUALITY_KEY, normalizedResolved.name)
        put(PLAYBACK_QUALITY_LABEL_KEY, playbackQualityLongLabel(source, normalizedResolved))
        put(PLAYBACK_QUALITY_BITRATE_KEY, bitrate.coerceAtLeast(0L).toString())
        if (normalizedResolved != normalizedRequested) {
            put(PLAYBACK_QUALITY_CAP_KEY, normalizedResolved.name)
        } else {
            remove(PLAYBACK_QUALITY_CAP_KEY)
        }
    }
    return copy(platformData = updated)
}

/** 清理短期 URL 与上次探测结果，但保留平台歌曲 ID、权益和各档 Hash。 */
fun Song.withoutResolvedPlaybackQuality(): Song = copy(
    remoteStreamUrl = null,
    remoteHeaders = emptyMap(),
    qishuiPlayback = null,
    platformData = platformData - setOf(
        PLAYBACK_REQUESTED_QUALITY_KEY,
        PLAYBACK_RESOLVED_QUALITY_KEY,
        PLAYBACK_QUALITY_LABEL_KEY,
        PLAYBACK_QUALITY_BITRATE_KEY,
        PLAYBACK_QUALITY_CAP_KEY,
    ),
)

fun inferPlaybackQuality(level: String?, bitrate: Long, requested: PlaybackQuality): PlaybackQuality {
    PlaybackQuality.fromStored(level)?.let { return it }
    return when {
        bitrate >= 1_700_000L -> PlaybackQuality.HI_RES
        bitrate >= 700_000L -> PlaybackQuality.LOSSLESS
        bitrate >= 256_000L -> PlaybackQuality.HIGH
        else -> PlaybackQuality.STANDARD
    }
}

private fun encodePlaybackQualities(
    source: MusicSource,
    qualities: Set<PlaybackQuality>,
): String {
    val providerOrder = playbackQualityOptions(source).map(PlaybackQualityOption::quality)
    return (providerOrder.filter(qualities::contains) + qualities.filterNot(providerOrder::contains))
        .distinct()
        .joinToString(",", transform = PlaybackQuality::name)
}

private fun decodePlaybackQualities(value: String): Set<PlaybackQuality> = value
    .split(',')
    .mapNotNull(PlaybackQuality::fromStored)
    .toCollection(linkedSetOf())
