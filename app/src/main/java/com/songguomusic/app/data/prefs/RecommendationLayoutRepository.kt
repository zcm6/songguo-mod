package com.songguomusic.app.data.prefs

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val Context.recommendationLayoutStore: DataStore<Preferences> by
    preferencesDataStore(
        name = "recommendation_layout",
        produceMigrations = { listOf(ListeningCurveLayoutMigration) },
    )

enum class RecommendationProvider { NETEASE, NETEASE_RADAR, QQ, KUGOU, QISHUI, BODIAN }

private val providerOrderKey = stringPreferencesKey("provider_order")
private val homeModuleOrderKey = stringPreferencesKey("home_module_order_v1")
private val hiddenHomeModulesKey = stringSetPreferencesKey("home_hidden_modules_v1")

@Singleton
class RecommendationLayoutRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    val homeModuleOrder: Flow<List<HomeModule>> =
        context.recommendationLayoutStore.data.map { readHomeModuleLayout(it).visible }.distinctUntilChanged()

    suspend fun hideHomeModule(module: HomeModule) = updateHomeLayout { it.hide(module) }

    suspend fun addHomeModule(module: HomeModule, before: HomeModule? = null) =
        updateHomeLayout { it.add(module, before) }

    suspend fun moveHomeModule(module: HomeModule, target: HomeModule) = updateHomeLayout { it.move(module, target) }

    private suspend fun updateHomeLayout(transform: (HomeModuleLayout) -> HomeModuleLayout) {
        context.recommendationLayoutStore.edit { prefs ->
            val current = readHomeModuleLayout(prefs)
            val updated = transform(current)
            if (updated != current) prefs.writeHomeModuleLayout(updated)
        }
    }
}

private fun Preferences.readSavedProviders(): List<RecommendationProvider> =
    this[providerOrderKey].orEmpty().split(',').mapNotNull { value ->
        RecommendationProvider.entries.firstOrNull { it.name == value.trim() }
    }

private fun Preferences.readSavedHomeModuleOrder(): List<String>? =
    this[homeModuleOrderKey]?.let { encoded ->
        runCatching { Json.decodeFromString<List<String>>(encoded) }.getOrNull()
    }

internal fun readHomeModuleLayout(prefs: Preferences): HomeModuleLayout {
    val savedProviders = prefs.readSavedProviders()
    return restoredHomeModuleLayout(
        prefs.readSavedHomeModuleOrder(),
        prefs[hiddenHomeModulesKey].orEmpty(),
        if (savedProviders.isEmpty()) emptyList() else normalizeRecommendationOrder(savedProviders),
    )
}

/** Persist the new card once so later moves between Home and storage stay independent. */
internal object ListeningCurveLayoutMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean {
        val savedOrder = currentData.readSavedHomeModuleOrder()
        if (savedOrder != null) return HomeModule.LISTENING_CURVE.id !in savedOrder
        return currentData.readSavedProviders().isNotEmpty() || !currentData[hiddenHomeModulesKey].isNullOrEmpty()
    }

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().apply { writeHomeModuleSelection(readHomeModuleLayout(currentData)) }

    override suspend fun cleanUp() = Unit
}

private fun MutablePreferences.writeHomeModuleSelection(layout: HomeModuleLayout) {
    this[homeModuleOrderKey] = Json.encodeToString(layout.order)
    this[hiddenHomeModulesKey] = layout.hidden
}

internal fun MutablePreferences.writeHomeModuleLayout(layout: HomeModuleLayout) {
    writeHomeModuleSelection(layout)
    this[providerOrderKey] = layout.providerOrder.joinToString(",") { it.name }
}

private fun normalizeRecommendationOrder(saved: List<RecommendationProvider>): List<RecommendationProvider> {
    val order = (saved + RecommendationProvider.entries).distinct().toMutableList()
    // Radar joined later. Only it needs a default position for older saved layouts.
    if (RecommendationProvider.NETEASE_RADAR !in saved) {
        order.remove(RecommendationProvider.NETEASE_RADAR)
        order.add(order.indexOf(RecommendationProvider.NETEASE) + 1, RecommendationProvider.NETEASE_RADAR)
    }
    return order
}
