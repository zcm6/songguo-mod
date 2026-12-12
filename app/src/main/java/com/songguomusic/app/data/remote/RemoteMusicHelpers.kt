package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.Song
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** A platform response for another ID must never be attached to the requested Song. */
fun NeteasePlaybackResponse.originalPlaybackFor(songId: Long): NeteasePlaybackData? =
    data.firstOrNull { songId > 0 && it.id == songId }

/** The display title may change; the official source ID remains authoritative. */
fun NeteaseSongDetailResponse.originalSongFor(songId: Long): NeteaseTrack? =
    songs.firstOrNull { songId > 0 && it.id == songId }

private val AUDIO_FILE_EXTENSION = Regex(
    pattern = "(?i)\\.(mp3|flac|wav|aac|m4a|ogg|opus|ape|wma)\\s*$",
)

/** 平台歌单有时返回文件名而不是曲名；展示前只移除末尾的音频扩展名。 */
internal fun stripAudioFileExtension(value: String): String =
    value.trim().replace(AUDIO_FILE_EXTENSION, "").trim().ifBlank { value.trim() }

/** An account change clears a page, while a cache miss within that account retains visible rows. */
data class PlaylistSongsSnapshot<M>(
    val accountId: String?,
    val value: Pair<M, List<Song>>?,
    /** A complete account directory read can distinguish removal from a cache miss. */
    val confirmedAbsentGeneration: String? = null,
)

/** Keeps page requests busy up to [parallelism], while retaining the server's page order. */
internal suspend fun <T> loadPlaylistPages(
    pages: IntRange,
    parallelism: Int,
    loadPage: suspend (Int) -> List<T>,
): List<T> = coroutineScope {
    val gate = Semaphore(parallelism)
    pages.map { page ->
        async { gate.withPermit { loadPage(page) } }
    }.awaitAll().flatten()
}

internal object NeteaseRecommendationRefresh {
    private val beijing = ZoneId.of("Asia/Shanghai")

    fun dailyWindowDate(now: Instant = Instant.now()): LocalDate =
        DailyRecommendationRefresh.currentWindowDate(LocalDateTime.ofInstant(now, beijing))

    fun millisUntilNextDailyWindow(now: Instant = Instant.now()): Long =
        DailyRecommendationRefresh.millisUntilNextWindow(LocalDateTime.ofInstant(now, beijing))

    fun isRadarCacheFresh(
        windowDate: String,
        loadedAtMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean = loadedAtMillis > 0L && loadedAtMillis <= nowMillis &&
        windowDate == dailyWindowDate(Instant.ofEpochMilli(nowMillis)).toString()
}

/**
 * 全平台每日推荐窗口统一配置。
 *
 * 以每天凌晨 6:00 为界：6:00 前仍属昨天窗口，6:00 后属于今天窗口。
 */
object DailyRecommendationRefresh {
    val windowStart: LocalTime = LocalTime.of(6, 0)

    fun currentWindowDate(now: LocalDateTime = LocalDateTime.now()): LocalDate {
        return if (now.toLocalTime().isBefore(windowStart)) {
            now.toLocalDate().minusDays(1)
        } else {
            now.toLocalDate()
        }
    }

    fun nextWindowStart(now: LocalDateTime = LocalDateTime.now()): LocalDateTime {
        val todayStart = now.toLocalDate().atTime(windowStart)
        return if (now.isBefore(todayStart)) todayStart else todayStart.plusDays(1)
    }

    fun millisUntilNextWindow(now: LocalDateTime = LocalDateTime.now()): Long {
        return Duration.between(now, nextWindowStart(now))
            .toMillis()
            .coerceAtLeast(1_000L)
    }
}
