package com.songguomusic.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.model.MusicSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal val Context.mineLayoutStore: DataStore<Preferences> by preferencesDataStore(name = "mine_layout")

enum class MineModule { LOCAL, NETEASE, QQ, KUGOU, SPOTIFY, QISHUI, BODIAN }

val DEFAULT_MUSIC_ACCOUNT_ORDER = listOf(
    MineModule.NETEASE,
    MineModule.KUGOU,
    MineModule.QQ,
    MineModule.QISHUI,
    MineModule.BODIAN,
)

internal fun normalizeMusicAccountOrder(saved: List<MineModule>): List<MineModule> =
    (saved.filterNot { it == MineModule.LOCAL } + DEFAULT_MUSIC_ACCOUNT_ORDER)
        .distinct()
        .filter { it in DEFAULT_MUSIC_ACCOUNT_ORDER }

@Singleton
class MineLayoutRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val accountOrderKey = stringPreferencesKey("account_order")
    private val playlistOrderKey = stringPreferencesKey("playlist_order_v1")
    private val sourceSwitcherSelectionKey = stringPreferencesKey("source_switcher_selection")

    val accountOrder: Flow<List<MineModule>> = context.mineLayoutStore.data.map { prefs ->
        val saved = prefs[accountOrderKey].orEmpty().split(',').mapNotNull { value ->
            runCatching { MineModule.valueOf(value) }.getOrNull()
        }
        normalizeMusicAccountOrder(saved)
    }.distinctUntilChanged()

    val playlistOrder: Flow<List<String>> = context.mineLayoutStore.data.map { prefs ->
        decodePlaylistOrder(prefs[playlistOrderKey])
    }.distinctUntilChanged()

    val sourceSwitcherSelection: Flow<String?> = context.mineLayoutStore.data.map { prefs ->
        normalizeSourceSwitcherSelection(prefs[sourceSwitcherSelectionKey])
    }.distinctUntilChanged()

    suspend fun savePlaylistOrder(order: List<String>) {
        val sanitized = sanitizePlaylistOrder(order)
        context.mineLayoutStore.edit { it[playlistOrderKey] = Json.encodeToString(sanitized) }
    }

    suspend fun setSourceSwitcherSelection(selection: String?) {
        val value = normalizeSourceSwitcherSelection(selection)
        require(selection == null || value != null) { "音源选择无效" }
        context.mineLayoutStore.edit { prefs ->
            if (value == null) prefs.remove(sourceSwitcherSelectionKey)
            else prefs[sourceSwitcherSelectionKey] = value
        }
    }
}

private val BrowserBuiltins = listOf(
    MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN, MusicSource.LOCAL,
)
private val BrowsingPluginId = Regex("[a-z0-9][a-z0-9._-]{0,99}")

internal fun browsingBuiltinSource(selection: String?): MusicSource? =
    BrowserBuiltins.firstOrNull { selection == "builtin:${it.name}" }

internal fun browsingPluginId(selection: String?): String? =
    selection?.takeIf { it.startsWith("plugin:") }?.removePrefix("plugin:")?.takeIf(BrowsingPluginId::matches)

internal fun normalizeSourceSwitcherSelection(value: String?): String? =
    value?.takeIf { browsingBuiltinSource(it) != null || browsingPluginId(it) != null }

internal fun sanitizePlaylistOrder(order: List<String>): List<String> =
    order.asSequence()
        .filter(String::isNotBlank)
        .distinct()
        .take(5_000)
        .toList()

internal fun decodePlaylistOrder(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching { Json.decodeFromString<List<String>>(raw) }
        .map(::sanitizePlaylistOrder)
        .getOrDefault(emptyList())
}
