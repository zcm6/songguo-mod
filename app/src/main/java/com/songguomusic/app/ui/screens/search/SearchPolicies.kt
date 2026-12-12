package com.songguomusic.app.ui.screens.search

import androidx.compose.ui.graphics.Color
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.plugins.InstalledMusicPlugin
import com.songguomusic.app.data.plugins.PluginAppSource
import com.songguomusic.app.data.remote.PlatformPlaylist
import com.songguomusic.app.data.remote.PlatformSession
import com.songguomusic.app.data.remote.catalog.isPublicPlaylistResult
import com.songguomusic.app.ui.motion.referenceCardSmoothPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull

internal data class SearchCardPalette(
    val glassColor: Color,
) {
    val secondaryText: Color get() = Color.White.copy(alpha = 0.86f)
}

/** Keep the same cover color as the MiniPlayer; reflection and transparency come from its material. */
internal fun deriveSearchCardPalette(glassColor: Color): SearchCardPalette {
    val source = glassColor.takeIf {
        it != Color.Unspecified && it.alpha > 0.01f &&
            it.red.isFinite() && it.green.isFinite() && it.blue.isFinite()
    }?.copy(alpha = 1f) ?: Color(0xFF33573E)
    return SearchCardPalette(source)
}

internal data class CatalogSearchKey(
    val query: String,
    val source: MusicSource,
    val kind: SearchResultKind,
    val pluginScope: String? = null,
) {
    fun acceptsPlaylist(row: PlatformPlaylist): Boolean = kind == SearchResultKind.PLAYLISTS && row.source == source && row.isPublicPlaylistResult()
}

/** Only the request that still owns the spinner may release it. */
internal fun MutableStateFlow<Boolean>.finishSearchLoading(requestGeneration: Long, currentGeneration: Long) {
    if (requestGeneration == currentGeneration) value = false
}

internal data class SearchListPosition(val index: Int = 0, val offset: Int = 0)

internal data class SearchDetailReturn(
    val owner: String,
    val key: CatalogSearchKey,
    val browsingSelection: String?,
    val position: SearchListPosition,
) {
    fun matches(owner: String, key: CatalogSearchKey, browsingSelection: String?): Boolean =
        this.owner == owner && this.key == key && this.browsingSelection == browsingSelection

    /** Artist resolution and a multi-artist picker can outlive the result row that opened them. */
    fun afterSongPageOpens(isCurrent: () -> Boolean, save: (SearchDetailReturn) -> Unit): (() -> Unit)? {
        if (key.kind != SearchResultKind.SONGS || !isCurrent()) return null
        return { if (isCurrent()) save(this) }
    }
}

internal data class SearchFavoriteAccount(val source: MusicSource, val owner: String?, val generation: String?) {
    fun stillMatches(current: SearchFavoriteAccount?): Boolean = current != null &&
        source == current.source && generation == current.generation && (owner == null || owner == current.owner)
}

internal fun PlatformSession?.searchFavoriteAccount(): SearchFavoriteAccount? {
    if (this == null || !loggedIn) return null
    val owner = userId.takeIf(String::isNotBlank)
    return when (source) {
        MusicSource.QQ -> owner?.let { SearchFavoriteAccount(source, it, credentialGeneration.takeIf(String::isNotBlank)) }
        MusicSource.QISHUI -> credentialGeneration.takeIf(String::isNotBlank)?.let { SearchFavoriteAccount(source, owner, it) }
        MusicSource.BODIAN -> owner?.let { SearchFavoriteAccount(source, it, null) }
        else -> null
    }
}

internal data class SearchFavoriteRows(
    val account: SearchFavoriteAccount? = null,
    val known: Map<String, Boolean> = emptyMap(),
)

/** The repository serializes the flip. A read started on an old row must never authorize a new write. */
internal suspend fun toggleConfirmedSearchFavorite(
    cached: () -> Boolean?,
    refresh: suspend () -> Boolean,
    stillCurrent: () -> Boolean,
    toggle: suspend () -> Boolean,
): Boolean? {
    if (!stillCurrent()) return null
    if (cached() == null) refresh()
    return if (stillCurrent()) toggle() else null
}

/** Reuse only this exact query/source/kind's real results, never another provider's content. */
internal fun retainSearchContent(displayed: CatalogSearchKey?, requested: CatalogSearchKey,
    onlineEnabled: Boolean): Boolean = onlineEnabled && requested.query.isNotBlank() &&
    requested.source != MusicSource.LOCAL && displayed == requested

/** Used on the ViewModel's main dispatcher; an explicit submit releases the typing wait. */
internal class SearchRequestDebouncer<K>(private val waitMs: Long = 350L) {
    private class Pending<K>(val key: K, val signal: CompletableDeferred<Unit>)
    private var pending: Pending<K>? = null
    private var immediateKey: K? = null

    fun clearSubmit() {
        immediateKey = null
    }

    fun restart(key: K) {
        immediateKey = key
    }

    fun submit(key: K) {
        val waiting = pending
        if (waiting != null && waiting.key == key) {
            immediateKey = null
            waiting.signal.complete(Unit)
        } else {
            // setQuery and submit run together before combine consumes the new query.
            immediateKey = key
        }
    }

    suspend fun await(key: K) {
        if (immediateKey == key) {
            immediateKey = null
            return
        }
        // A submit for an obsolete source/query must not affect later typing.
        immediateKey = null
        val waiting = Pending(key, CompletableDeferred<Unit>())
        pending = waiting
        try {
            withTimeoutOrNull(waitMs) { waiting.signal.await() }
        } finally {
            if (pending === waiting) pending = null
        }
    }
}

internal data class SearchSourceScope(
    val source: MusicSource,
    val browsingSelection: String? = null,
    val pluginId: String? = null,
    val pluginName: String? = null,
    val plugin: PluginAppSource? = null,
    val unavailableMessage: String? = null,
) {
    val pluginScope: String?
        get() = plugin?.let { "${it.id}\u0000${it.scope}\u0000${it.contentHash}" }

    fun includes(song: Song): Boolean =
        song.source == source && (pluginId == null || song.pluginId == pluginId)

    fun key(query: String, kind: SearchResultKind): CatalogSearchKey =
        CatalogSearchKey(query.trim(), source, resolveSearchResultKind(source, kind), pluginScope)
}

internal fun resolveSearchSourceScope(
    selection: String?,
    remembered: MusicSource,
    availableSources: List<MusicSource>,
    installedPlugins: List<InstalledMusicPlugin>,
    searchablePlugins: Set<String>,
    activePlugin: PluginAppSource?,
): SearchSourceScope {
    val pluginId = selection?.takeIf { it.startsWith("plugin:") }?.substringAfter(':')
    if (pluginId != null) {
        val installed = installedPlugins.firstOrNull { it.manifest.id == pluginId }
        val name = installed?.manifest?.name ?: "此插件音源"
        val target = activePlugin?.takeIf { it.id == pluginId && it.contentHash == installed?.contentHash }
        val unavailable = when {
            installed == null -> "${name}暂不可用"
            !installed.enabled -> "${name}已停用，请在音源管理中开启"
            "search" !in installed.capabilities -> "${name}暂不支持搜索"
            pluginId !in searchablePlugins -> "请先登录${name}后再搜索"
            target == null -> "正在准备${name}，请稍候"
            else -> null
        }
        return SearchSourceScope(MusicSource.PLUGIN, selection, pluginId, name, target, unavailable)
    }

    val builtin = selection?.takeIf { it.startsWith("builtin:") }?.let { key ->
        searchSourceOptions.firstOrNull { it != MusicSource.PLUGIN && it.name == key.substringAfter(':') }
    }
    return if (builtin == null) {
        SearchSourceScope(fallbackSearchSource(remembered, availableSources))
    } else {
        SearchSourceScope(
            source = builtin,
            browsingSelection = selection,
            unavailableMessage = if (builtin in availableSources) null
                else "请先登录${builtin.displayName}后再搜索",
        )
    }
}

internal data class SearchSourceIconPose(val scaleX: Float, val scaleY: Float, val offsetYDp: Float)

/** Follow the card's current progress, including when the user reverses it. */
internal fun searchSourceIconPose(progress: Float): SearchSourceIconPose {
    val arrival = referenceCardSmoothPhase(progress, .10f, .53f)
    val rebound = referenceCardSmoothPhase(progress, .32f, .64f) *
        (1f - referenceCardSmoothPhase(progress, .70f, .96f))
    val size = .66f + .34f * arrival
    return SearchSourceIconPose(
        scaleX = size + .19f * rebound,
        scaleY = size + .15f * rebound,
        offsetYDp = 4f * (1f - arrival) - 1.5f * rebound,
    )
}

/**
 * Mutually exclusive surfaces attached to the search field on the home page.
 *
 * Keeping this as one value avoids the old invalid state where tapping the source icon opened
 * both the source picker and the full search surface at the same time.
 */
internal enum class HomeSearchSurface {
    NONE,
    SEARCH,
    SOURCE_PICKER,
}

internal enum class HomeSearchEvent {
    SEARCH_FIELD_TAPPED,
    SOURCE_BUTTON_TAPPED,
    SOURCE_SELECTED,
    DISMISS,
}

internal fun reduceHomeSearchSurface(
    current: HomeSearchSurface,
    event: HomeSearchEvent,
): HomeSearchSurface = when (event) {
    HomeSearchEvent.SEARCH_FIELD_TAPPED -> HomeSearchSurface.SEARCH
    HomeSearchEvent.SOURCE_BUTTON_TAPPED -> {
        if (current == HomeSearchSurface.SOURCE_PICKER) HomeSearchSurface.NONE
        else HomeSearchSurface.SOURCE_PICKER
    }
    HomeSearchEvent.SOURCE_SELECTED,
    HomeSearchEvent.DISMISS,
    -> HomeSearchSurface.NONE
}

/** Action to perform for one system-back press while the home search UI is active. */
internal enum class SearchBackAction {
    HIDE_IME,
    COLLAPSE_SOURCE_PICKER,
    CLOSE_SEARCH,
    PROPAGATE,
}

/** Edge-back and cancelled/dragged taps must never dismiss the popup scrim. */
internal fun isSearchDismissTap(
    startX: Float,
    width: Float,
    edgeInset: Float,
    maxDistance: Float,
    touchSlop: Float,
): Boolean = startX > edgeInset && startX < width - edgeInset && maxDistance <= touchSlop

/**
 * Resolves back in visible-layer order. The IME always gets the first back press; the search
 * surface remains mounted so a second back press can close it without losing the current query.
 */
internal fun searchBackAction(
    searchVisible: Boolean,
    sourcePickerVisible: Boolean,
    imeVisible: Boolean,
): SearchBackAction = when {
    imeVisible -> SearchBackAction.HIDE_IME
    sourcePickerVisible -> SearchBackAction.COLLAPSE_SOURCE_PICKER
    searchVisible -> SearchBackAction.CLOSE_SEARCH
    else -> SearchBackAction.PROPAGATE
}
