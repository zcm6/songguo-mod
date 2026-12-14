package com.songguomusic.app.data.prefs

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Recorded on this installation only; older cloud favorite lists do not contain reliable dates. */
internal data class DailyHeartHistory(val startedOn: LocalDate, val counts: Map<LocalDate, Int>) {
    fun countOn(date: LocalDate): Int? = if (date.isBefore(startedOn)) null else counts[date] ?: 0
}

@Serializable
internal data class StoredDailyHearts(
    val startedOn: String,
    val days: Map<String, Set<String>> = emptyMap(),
)

internal fun decodeDailyHearts(raw: String, json: Json): StoredDailyHearts? = runCatching {
    json.decodeFromString<StoredDailyHearts>(raw).also { history ->
        val start = LocalDate.parse(history.startedOn)
        require(history.days.size <= MAX_HEART_HISTORY_DAYS)
        history.days.forEach { (date, keys) ->
            require(!LocalDate.parse(date).isBefore(start))
            require(keys.all { it.length == 32 && it.all { char -> char in '0'..'9' || char in 'a'..'f' } })
        }
    }
}.getOrNull()

/** Same track and account count once per day; cancelling it that day removes that count. */
internal fun updateDailyHearts(
    history: StoredDailyHearts,
    date: LocalDate,
    key: String,
    liked: Boolean,
): StoredDailyHearts {
    val day = date.toString()
    val days = history.days.toMutableMap()
    val keys = days[day].orEmpty().toMutableSet()
    if (liked) keys.add(key) else keys.remove(key)
    if (keys.isEmpty()) days.remove(day) else days[day] = keys
    val orderedDays = days.keys.sortedDescending()
    val retained = orderedDays.take(MAX_HEART_HISTORY_DAYS).toSet()
    val start = minOf(LocalDate.parse(history.startedOn), date)
    val coverageStart = orderedDays.drop(MAX_HEART_HISTORY_DAYS).firstOrNull()?.let {
        maxOf(start, LocalDate.parse(it).plusDays(1))
    } ?: start
    return StoredDailyHearts(coverageStart.toString(), days.filterKeys { it in retained })
}

internal fun dailyHeartKey(source: String, owner: String, track: String): String {
    val bytes = MessageDigest.getInstance("SHA-256")
        .digest("$source\u0000$owner\u0000$track".toByteArray(Charsets.UTF_8))
    return bytes.take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

private const val MAX_HEART_HISTORY_DAYS = 366 * 5

@Singleton
class DailyHeartRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
) {
    private val historyKey = stringPreferencesKey("daily_heart_activity_v1")
    private val recordingFailed = MutableStateFlow(false)

    internal val history: Flow<DailyHeartHistory?> = combine(
        context.statsDataStore.data
            .map { prefs -> prefs[historyKey] }
            .distinctUntilChanged()
            .map { raw ->
                raw?.let { decodeDailyHearts(it, json) }?.let { stored ->
                    DailyHeartHistory(LocalDate.parse(stored.startedOn), stored.days.mapKeys { LocalDate.parse(it.key) }
                        .mapValues { it.value.size })
                }
            }
            .flowOn(kotlinx.coroutines.Dispatchers.Default)
            .catch { emit(null) },
        recordingFailed,
    ) { history, failed -> if (failed) null else history }.distinctUntilChanged()

    internal suspend fun ensureStarted() = withContext(NonCancellable) {
        try {
            context.statsDataStore.edit { prefs ->
                if (prefs[historyKey] == null) {
                    prefs[historyKey] = json.encodeToString(StoredDailyHearts(LocalDate.now().toString()))
                }
            }
        } catch (_: Exception) {
            recordingFailed.value = true
        }
    }

    /** Called only after the original favorite operation succeeded; tracking failures never undo it. */
    internal suspend fun recordConfirmed(source: String, owner: String, track: String, liked: Boolean,
        atMillis: Long = System.currentTimeMillis()) = withContext(NonCancellable) {
        try {
            val date = Instant.ofEpochMilli(atMillis).atZone(ZoneId.systemDefault()).toLocalDate()
            val key = dailyHeartKey(source, owner, track)
            context.statsDataStore.edit { prefs ->
                val previous = prefs[historyKey]?.let { raw ->
                    decodeDailyHearts(raw, json) ?: error("Invalid daily heart history")
                } ?: StoredDailyHearts(date.toString())
                prefs[historyKey] = json.encodeToString(updateDailyHearts(previous, date, key, liked))
            }
        } catch (_: Exception) {
            recordingFailed.value = true
        }
    }
}
