package com.songguomusic.app.player.fusion

internal enum class FusionBudget { FULL, COMPACT, WAIT }

// Full windows and two warped decks can coexist (~49 MiB). Leave headroom for
// decoding and playback. A compact analysis retains ~8 MiB
// of stereo windows, a short native bridge, bounded decoder scratch and range pages.
internal fun fusionBudget(freeBytes: Long, attempt: Int, remainingMs: Long): FusionBudget = when {
    freeBytes >= 64L * 1024 * 1024 -> FusionBudget.FULL
    freeBytes < 28L * 1024 * 1024 -> FusionBudget.WAIT
    attempt == 0 && remainingMs > 30_000L -> FusionBudget.WAIT
    else -> FusionBudget.COMPACT
}

// Retrying is driven by the existing playing clock. Paused playback never schedules
// a network or decode job, and replacing the pair discards its retry history.
internal fun fusionRetryDelayMs(reason: String, attempt: Int, remainingMs: Long, cutoffMs: Long): Long? {
    val delay = when (reason) {
        "memory_limit" -> when (attempt) {
            0 -> 2_500L
            1 -> 6_000L
            2 -> 12_000L
            else -> 25_000L
        }
        "allocation" -> if (attempt == 0) 12_000L else return null
        "network", "timeout", "resolution" -> if (attempt < 2) 4_000L * (attempt + 1) else return null
        else -> return null
    }
    val latest = remainingMs - cutoffMs - 4_000L
    return minOf(delay, latest).takeIf { it >= 2_000L }
}
