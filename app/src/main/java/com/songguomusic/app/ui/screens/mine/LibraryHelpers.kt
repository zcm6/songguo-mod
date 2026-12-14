package com.songguomusic.app.ui.screens.mine

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.songguomusic.app.data.model.*
import com.songguomusic.app.data.model.AccountCollectionPage
import com.songguomusic.app.data.model.LibraryCategory
import com.songguomusic.app.data.model.LibraryVisit
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.prefs.browsingBuiltinSource
import com.songguomusic.app.data.remote.collectionArtwork
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.chrome.SongChromeNavigationLens
import com.songguomusic.app.ui.components.clearLiquidGlass
import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.glass.GlassTabItem
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.SongMotionScheme
import com.songguomusic.app.ui.theme.SongText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

private val playlistCatalogSources = listOf(MusicSource.NETEASE, MusicSource.QQ, MusicSource.KUGOU, MusicSource.QISHUI, MusicSource.BODIAN)

internal fun automaticLibraryCatalogs(
    libraryPageActive: Boolean,
    accountSurfaceActive: Boolean,
    browsing: RestoredLibraryBrowsingSource?,
): Set<MusicSource> {
    if (accountSurfaceActive) return playlistCatalogSources.toSet()
    if (!libraryPageActive || browsing == null) return emptySet()
    val selection = browsing.selection
    if (selection == null) return playlistCatalogSources.toSet()
    val source = browsingBuiltinSource(selection) ?: return emptySet()
    return accountPlaylistRefreshTargets(source, playlistCatalogSources).toSet()
}

/** One sequential source/account/request. A disk seed never enters the authoritative remote set. */
internal class LibraryCollectionAccumulator(
    private val source: MusicSource,
    private val account: String,
    private val toItem: (LibraryVisit) -> UnifiedPlaylistUiModel? = {
        it.album?.libraryItem() ?: it.artist?.libraryItem()
    },
) {
    private val records = LinkedHashMap<String, LibraryVisit>()
    private val entries = ArrayList<UnifiedPlaylistUiModel>()
    var rawRowCount: Int = 0
        private set

    /** First occurrence wins just as records.distinctBy did, including metadata and encounter order. */
    suspend fun append(page: AccountCollectionPage, prepareDisplay: Boolean = true): List<UnifiedPlaylistUiModel>? =
        withContext(Dispatchers.Default) {
            // The original 20,000 guard counts duplicate/raw rows, not unique display entries.
            rawRowCount += page.albums.size + page.artists.size
            page.albums.forEach { album ->
                add(LibraryVisit(album.stableKey, source, account, 0, album = album))
            }
            page.artists.forEach { artist ->
                add(LibraryVisit(artist.stableKey, source, account, 0, artist = artist))
            }
            if (prepareDisplay) entries.toList() else null
        }

    suspend fun displaySnapshot(): List<UnifiedPlaylistUiModel> =
        withContext(Dispatchers.Default) { entries.toList() }

    suspend fun recordsSnapshot(): List<LibraryVisit> =
        withContext(Dispatchers.Default) { records.values.toList() }

    private fun add(visit: LibraryVisit) {
        if (records.containsKey(visit.key)) return
        records[visit.key] = visit
        toItem(visit)?.let(entries::add)
    }
}

internal fun CatalogAlbum.libraryItem() = UnifiedPlaylistUiModel(
    stableKey = stableKey, source = source, name = name, songCount = songCount ?: 0,
    artworkUrl = collectionArtwork(artworkUrl.orEmpty()).orEmpty(), destination = PlaylistDestination.Album(this), countsAsPlaylist = false,
    descriptionOverride = listOfNotNull("专辑", songCount?.let { "$it 首" }, artistName.takeIf(String::isNotBlank)).joinToString(" · "),
)
internal fun CatalogArtist.libraryItem() = UnifiedPlaylistUiModel(
    stableKey = stableKey, source = source, name = name, songCount = songCount ?: 0,
    artworkUrl = collectionArtwork(artworkUrl.orEmpty()).orEmpty(), destination = PlaylistDestination.Artist(this), countsAsPlaylist = false,
    descriptionOverride = listOfNotNull("歌手", songCount?.takeIf { source == MusicSource.LOCAL }?.let { "$it 首" },
        albumCount?.let { "$it 张专辑" }).joinToString(" · "),
)

internal fun recentLibraryItems(
    visits: List<LibraryVisit>, playlists: List<UnifiedPlaylistUiModel>, accounts: Map<MusicSource, String>,
    localDirectory: LocalMusicDirectory?,
): List<UnifiedPlaylistUiModel> {
    val byKey = playlists.associateBy { it.stableKey }
    return visits.asSequence().filter { it.accountId.isNotBlank() && accounts[it.source] == it.accountId }
        .sortedByDescending { it.visitedAt }.mapNotNull { visit ->
            when (visit.source) {
                MusicSource.LOCAL -> byKey[visit.key] ?: localDirectory?.itemsByKey?.get(visit.key)
                MusicSource.QISHUI -> visit.album?.takeIf { com.songguomusic.app.data.model.isQishuiCatalogId(it.id) }?.libraryItem()
                    ?: visit.artist?.takeIf { com.songguomusic.app.data.model.isQishuiCatalogId(it.id) }?.libraryItem()
                    ?: byKey[visit.key]?.takeIf { it.source == MusicSource.QISHUI }
                else -> visit.album?.libraryItem() ?: visit.artist?.libraryItem() ?: byKey[visit.key]
            }
        }.distinctBy { it.stableKey }.toList()
}

@Composable
internal fun LibraryCategoryTabs(
    selectedCategory: LibraryCategory,
    onSelect: (LibraryCategory) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val categories = LibraryCategory.entries
    val items = remember {
        categories.map { GlassTabItem(it.label, SoftLiquidGlyph.LIBRARY) }
    }
    val labelHeight = 13.sp
    val iconSize = with(LocalDensity.current) {
        (38.dp - labelHeight.toDp()).coerceIn(12.dp, 19.dp)
    }
    SongChromeNavigationLens(
        selectedIndex = selectedCategory.ordinal,
        items = items,
        onSelect = { onSelect(categories[it]) },
        onReveal = {},
        collapse = { 0f },
        verticalCollapse = { 0f },
        enabled = enabled,
        modifier = modifier.height(PageHeaderMetrics.TouchSize).fillMaxSize().testTag("library_category_navigation"),
        navigationLabel = "音乐库分类",
        itemTestTag = { "library_category_${categories[it].name}" },
        itemContent = { index, tint ->
            val category = categories[index]
            LibraryNavigationIcon(category.navigationGlyph, tint, Modifier.size(iconSize))
            Spacer(Modifier.height(2.dp))
            SongText(
                category.label,
                fontSize = 10.sp,
                lineHeight = labelHeight,
                color = tint,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

internal enum class LibraryNavigationGlyph {
    HISTORY, CREATED, COLLECTED, ALBUMS, ARTISTS, NEW_PLAYLIST,
}

internal val LibraryCategory.navigationGlyph: LibraryNavigationGlyph
    get() = when (this) {
        LibraryCategory.RECENT -> LibraryNavigationGlyph.HISTORY
        LibraryCategory.CREATED -> LibraryNavigationGlyph.CREATED
        LibraryCategory.COLLECTED -> LibraryNavigationGlyph.COLLECTED
        LibraryCategory.ALBUMS -> LibraryNavigationGlyph.ALBUMS
        LibraryCategory.ARTISTS -> LibraryNavigationGlyph.ARTISTS
    }

private object LibraryIconPaths {
    val stroke = Stroke(width = 1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val createdLineYs = floatArrayOf(8f, 12f, 16f)
    val historyHands = Path().apply {
        moveTo(12f, 7.1f); lineTo(12f, 12.1f); lineTo(15.5f, 14.2f)
    }
    val collectedHeart = Path().apply {
        moveTo(12f, 20.1f)
        cubicTo(10.1f, 18.5f, 3.5f, 14.4f, 3.5f, 9.3f)
        cubicTo(3.5f, 4.2f, 9.1f, 3.1f, 12f, 7.4f)
        cubicTo(14.9f, 3.1f, 20.5f, 4.2f, 20.5f, 9.3f)
        cubicTo(20.5f, 14.4f, 13.9f, 18.5f, 12f, 20.1f)
        close()
    }
    val artists = Path().apply {
        moveTo(4f, 19.5f); lineTo(4f, 17.9f)
        cubicTo(4f, 15.2f, 6.3f, 13.6f, 9.8f, 13.6f)
        quadraticTo(11.6f, 13.6f, 12.9f, 14.2f)
        moveTo(18.1f, 16.3f); lineTo(18.1f, 8.5f); lineTo(21.1f, 9.7f)
    }
    val newPlaylist = Path().apply {
        moveTo(4f, 6.2f); lineTo(19.1f, 6.2f)
        moveTo(4f, 11f); lineTo(12.2f, 11f)
        moveTo(4f, 15.8f); lineTo(10f, 15.8f)
        moveTo(13.9f, 16.3f); lineTo(21.2f, 16.3f)
        moveTo(17.55f, 12.65f); lineTo(17.55f, 19.95f)
    }
}

@Composable
internal fun LibraryNavigationIcon(glyph: LibraryNavigationGlyph, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.minDimension / 24f
        val line = LibraryIconPaths.stroke
        scale(unit, unit, pivot = Offset.Zero) {
            when (glyph) {
                LibraryNavigationGlyph.HISTORY -> {
                    drawCircle(tint, radius = 8.3f, center = Offset(12f, 12f), style = line)
                    drawPath(LibraryIconPaths.historyHands, tint, style = line)
                }
                LibraryNavigationGlyph.CREATED -> {
                    drawRoundRect(tint, Offset(3.5f, 4f), Size(17f, 16f), CornerRadius(3.5f), style = line)
                    for (y in LibraryIconPaths.createdLineYs) {
                        drawCircle(tint, radius = .9f, center = Offset(7.3f, y))
                        drawLine(tint, Offset(10.5f, y), Offset(16.6f, y), line.width, StrokeCap.Round)
                    }
                }
                LibraryNavigationGlyph.COLLECTED -> drawPath(LibraryIconPaths.collectedHeart, tint, style = line)
                LibraryNavigationGlyph.ALBUMS -> {
                    drawRoundRect(tint, Offset(4f, 4f), Size(16f, 16f), CornerRadius(3f), style = line)
                    drawCircle(tint, radius = 4.6f, center = Offset(12f, 12f), style = line)
                    drawCircle(tint, radius = 1.2f, center = Offset(12f, 12f))
                }
                LibraryNavigationGlyph.ARTISTS -> {
                    drawCircle(tint, radius = 3.25f, center = Offset(10f, 7.1f), style = line)
                    drawPath(LibraryIconPaths.artists, tint, style = line)
                    drawOval(tint, topLeft = Offset(13.5f, 15.2f), size = Size(5.5f, 4.5f))
                }
                LibraryNavigationGlyph.NEW_PLAYLIST -> drawPath(LibraryIconPaths.newPlaylist, tint, style = line)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private class LibraryPullRefreshState(private val motion: () -> SongMotionScheme) : PullToRefreshState {
    private val progress = Animatable(0f)
    override val distanceFraction: Float get() = progress.value
    override val isAnimating: Boolean get() = progress.isRunning

    override suspend fun animateToThreshold() { settle(1f) }
    override suspend fun animateToHidden() { settle(0f) }
    override suspend fun snapTo(targetValue: Float) { progress.snapTo(targetValue) }

    private suspend fun settle(target: Float) {
        progress.animateTo(target, motion().spatialSpring(.68f, 540f, .002f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberLibraryPullRefreshState(): PullToRefreshState {
    val motion by rememberUpdatedState(LocalSongMotion.current)
    return remember { LibraryPullRefreshState { motion } }
}

// Draw the indicator and translate the list on the same native pull progress clock.
internal fun libraryPullListOffset(progress: Float): Float =
    24f * progress.coerceIn(-.16f, 1.4f)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryPullRefreshMark(state: PullToRefreshState, refreshing: Boolean, modifier: Modifier = Modifier) {
    val motion = LocalSongMotion.current
    val ink = MaterialTheme.colorScheme.onSurface
    val haptics = LocalHapticFeedback.current
    val pullReadyHapticFired = remember { booleanArrayOf(false) }
    val currentHaptics by rememberUpdatedState(haptics)
    LaunchedEffect(state, refreshing) {
        snapshotFlow {
            val fraction = state.distanceFraction
            when {
                !refreshing && fraction >= 1f -> 1
                fraction < 0.65f -> -1
                else -> 0
            }
        }.distinctUntilChanged().collect { crossing ->
            if (crossing == 1 && !pullReadyHapticFired[0]) {
                pullReadyHapticFired[0] = true
                currentHaptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            } else if (crossing == -1 && pullReadyHapticFired[0]) {
                pullReadyHapticFired[0] = false
            }
        }
    }
    val visibleFraction by remember(state) { derivedStateOf { state.distanceFraction > 0.001f } }
    val windowFocused = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val spinActive = refreshing && motion.animationsEnabled && visibleFraction && windowFocused &&
        lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val angle: () -> Float = if (spinActive) {
        val rotation = rememberInfiniteTransition(label = "library refresh")
        val angleState = rotation.animateFloat(0f, 360f,
            infiniteRepeatable(tween(motion.durationMillis(760).coerceAtLeast(1), easing = LinearEasing)),
            label = "refresh mark")
        remember(angleState) { { angleState.value } }
    } else { { 0f } }
    val arrowPath = remember { Path() }
    Box(modifier.size(20.dp).testTag(if (refreshing) "library_refresh_in_progress" else "library_refresh_indicator")
        .graphicsLayer {
            val fraction = state.distanceFraction.coerceAtLeast(0f)
            if (motion.spatialMotionEnabled) translationY = (libraryPullListOffset(fraction) * .55f).dp.toPx()
            alpha = (fraction * 2.7f).coerceIn(0f, 1f)
            scaleX = .78f + .22f * fraction.coerceIn(0f, 1f)
            scaleY = scaleX
        }.clearLiquidGlass(CircleShape, role = GlassRenderRole.CONTROL),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(12.dp)) {
            val progress = state.distanceFraction.coerceIn(0f, 1f)
            val unit = size.minDimension / 12f
            val stroke = Stroke(1.2f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
            rotate(if (refreshing) angle() else progress * 55f) {
                drawArc(ink, startAngle = -40f, sweepAngle = 270f, useCenter = false,
                    topLeft = Offset(2f, 2f) * unit, size = Size(8f * unit, 8f * unit), style = stroke)
                if (!refreshing || !motion.animationsEnabled) {
                    arrowPath.reset()
                    arrowPath.moveTo(1.5f * unit, 3f * unit)
                    arrowPath.lineTo(3.45f * unit, 2.55f * unit)
                    arrowPath.lineTo(3.65f * unit, 4.6f * unit)
                    drawPath(arrowPath, ink, style = stroke)
                }
            }
        }
    }
}
