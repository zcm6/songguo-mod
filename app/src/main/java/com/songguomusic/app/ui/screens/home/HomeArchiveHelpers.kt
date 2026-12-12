package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.data.cache.MetadataRefreshState
import com.songguomusic.app.data.plugins.PluginHomeCard
import com.songguomusic.app.data.remote.RecommendationPreview
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** Track-local tick offsets use the same units as the available track width. */
internal fun dailyShelfRulerTickPositions(itemCount: Int, width: Float): FloatArray {
    if (itemCount <= 0 || !width.isFinite() || width <= 0f) return FloatArray(0)
    if (itemCount == 1) return floatArrayOf(width * .5f)
    return FloatArray(itemCount) { index -> index.toFloat() / (itemCount - 1) * width }
}

/** Empty/unrestored state and modern embedded snapshots never need a startup MediaStore scan. */
internal fun needsLegacyHistoryLookup(
    songIdCount: Int,
    embeddedSongCount: Int,
    requestedIndex: Int,
): Boolean = songIdCount > 0 &&
    requestedIndex.coerceIn(0, songIdCount - 1) >= embeddedSongCount

/** Returns the Monday that owns [date], including across month and year boundaries. */
internal fun startOfWeek(date: LocalDate): LocalDate =
    date.minusDays((date.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())

internal fun earliestBrowsableJournalMonth(today: LocalDate): YearMonth =
    YearMonth.from(today.minusYears(HISTORY_PAGER_YEARS))

private const val HISTORY_PAGER_YEARS = 5L

internal data class PluginHomeState(
    val pluginId: String? = null,
    val scope: String? = null,
    val cards: List<PluginHomeCard> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val contentHash: String = "",
    val refreshState: MetadataRefreshState = MetadataRefreshState(),
)

/** Home displays basic metadata while the repository still completes its full loading contract. */
internal suspend fun <T> loadWithRecommendationPreview(
    accountId: String,
    previews: Flow<RecommendationPreview<T>?>,
    load: suspend () -> List<T>,
    publish: (List<T>) -> Unit,
) = coroutineScope {
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        previews.collect { preview ->
            if (preview?.accountId == accountId && accountId.isNotBlank()) {
                currentCoroutineContext().ensureActive()
                publish(preview.songs)
            }
        }
    }
    try {
        val complete = load()
        currentCoroutineContext().ensureActive()
        publish(complete)
    } finally {
        watcher.cancel()
    }
}

internal fun <T> RecommendationPreview<T>?.forAccountWindow(owner: String?, window: LocalDate): RecommendationPreview<T>? =
    this?.takeIf { !owner.isNullOrBlank() && it.accountId == owner && it.windowDate == window }

internal fun <T> RecommendationPreview<T>?.matchesQqDailyBatch(owner: String?, window: LocalDate, displayed: List<T>): Boolean =
    forAccountWindow(owner, window)?.songs == displayed

/** Keep the card subscribed after its first load so a detail-page refresh updates the same batch. */
internal suspend fun <T> observeQqDailyPreview(
    owner: String,
    window: LocalDate,
    previews: StateFlow<RecommendationPreview<T>?>,
    load: suspend () -> Unit,
    publish: (RecommendationPreview<T>?) -> Unit,
) {
    previews.value.forAccountWindow(owner, window)?.let(publish)
    try {
        load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // The detail page shows the reason. A missing preview marks the card unavailable.
    }
    previews.collect { publish(it.forAccountWindow(owner, window)) }
}

internal enum class HomeContentPart { SESSION, RECENT, ORDER, NETEASE, NETEASE_RADAR, QQ, KUGOU, QISHUI, BODIAN }

internal fun canPublishRecentProjection(recentRead: Boolean, needsLegacyLookup: Boolean, localSongsRead: Boolean): Boolean =
    recentRead && (!needsLegacyLookup || localSongsRead)

internal fun HomeContentReadiness.canPresentHomeSource(
    requested: HomeBrowsingSource?,
    pluginReady: Boolean,
): Boolean = requested != null && readyFor(requested.key) && pluginReady

/** No initial StateFlow placeholder is counted as a completed local/account read. */
internal data class HomeContentReadiness(
    val loaded: Set<HomeContentPart> = emptySet(),
    val legacySessionLookup: Boolean = false,
    val legacyRecentLookup: Boolean = false,
    val localHistoryLoaded: Boolean = false,
) {
    val ready: Boolean get() = readyFor(null)

    fun readyFor(sourceKey: String?): Boolean {
        val nativeRecommendations = setOf(
            HomeContentPart.NETEASE,
            HomeContentPart.NETEASE_RADAR,
            HomeContentPart.QQ,
            HomeContentPart.KUGOU,
            HomeContentPart.QISHUI,
            HomeContentPart.BODIAN,
        )
        val requiredRecommendations = when {
            sourceKey?.startsWith("plugin:") == true || sourceKey == "builtin:LOCAL" -> emptySet()
            sourceKey == "builtin:NETEASE" -> setOf(HomeContentPart.NETEASE, HomeContentPart.NETEASE_RADAR)
            sourceKey == "builtin:QQ" -> setOf(HomeContentPart.QQ)
            sourceKey == "builtin:KUGOU" -> setOf(HomeContentPart.KUGOU)
            sourceKey == "builtin:QISHUI" -> setOf(HomeContentPart.QISHUI)
            sourceKey == "builtin:BODIAN" -> setOf(HomeContentPart.BODIAN)
            else -> nativeRecommendations
        }
        val required = HomeContentPart.entries.toSet() - nativeRecommendations + requiredRecommendations
        return loaded.containsAll(required) &&
            (!(legacySessionLookup || legacyRecentLookup) || localHistoryLoaded)
    }
}
