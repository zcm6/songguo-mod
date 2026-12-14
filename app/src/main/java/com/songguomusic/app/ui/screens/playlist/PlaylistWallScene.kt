package com.songguomusic.app.ui.screens.playlist

import android.net.Uri
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.CustomPageBackgroundImage
import com.songguomusic.app.ui.components.LocalCoverAmbient
import com.songguomusic.app.ui.components.LocalCustomPageBackground
import com.songguomusic.app.ui.components.LocalDemoGlassRasterScale
import com.songguomusic.app.ui.components.LocalGlassBackgroundBackdrop
import com.songguomusic.app.ui.components.LocalGlassDarkInk
import com.songguomusic.app.ui.components.captureGlassBackdrop
import com.songguomusic.app.ui.components.coverAmbientPageBackground
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.AlbumCoverEntry
import com.songguomusic.app.ui.motion.AlbumCoverEntryOverlay
import com.songguomusic.app.ui.motion.LocalPlaylistCoverEntry
import com.songguomusic.app.ui.motion.LocalSurfaceOwner
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.SurfaceDrawStart
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import com.songguomusic.app.ui.screens.home.ListeningCardPalette
import kotlin.math.roundToInt

internal val LocalPlaylistSearchLift = compositionLocalOf { false }
internal val LocalPlaylistWallHeaderSpace = compositionLocalOf { 0.dp }
internal val LocalPlaylistHeaderCollapse = compositionLocalOf<PlaylistHeaderCollapseState?> { null }
internal val LocalPlaylistTravelingTitle = compositionLocalOf { false }
internal val LocalPlaylistToolbarBackdrop = compositionLocalOf<CoverBackdrop?> { null }

/** Size the top cover touch spacer in the layout phase so scrolling never recomposes the scene. */
internal fun Modifier.playlistWallHeaderCollapseSpace(header: PlaylistHeaderCollapseState?): Modifier =
    layout { measurable, constraints ->
        val spacePx = if (header != null) {
            (header.wallRangePx - header.offsetPx).coerceAtLeast(0f).roundToInt()
        } else 0
        val height = spacePx.coerceIn(constraints.minHeight, constraints.maxHeight)
        val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(placeable.width, height) { placeable.place(0, 0) }
    }

/** One scroll budget: wall first, measured title/source second, then the song list. */
@Stable
internal class PlaylistHeaderCollapseState {
    // The search presentation never writes the user's drag/fling position or its saved state.
    private var browseOffsetPx by mutableFloatStateOf(0f)
    var searchLift: State<Float>? = null
    val lift: Float get() = searchLift?.value ?: 0f
    val offsetPx: Float get() = browseOffsetPx + (totalRangePx - browseOffsetPx) * lift.coerceIn(0f, 1f)
    var measuredHeroPx by mutableFloatStateOf(0f)
        private set
    var wallRangePx by mutableFloatStateOf(0f)
        private set
    var heroRangePx by mutableFloatStateOf(0f)
        private set
    var title by mutableStateOf("")
    val totalRangePx: Float get() = wallRangePx + heroRangePx
    val wallProgress: Float get() = if (wallRangePx > 0f) (offsetPx / wallRangePx).coerceIn(0f, 1f) else 1f
    val titleProgress: Float get() = when {
        heroRangePx <= 0f -> 0f
        offsetPx >= totalRangePx -> 1f
        else -> ((offsetPx - wallRangePx) / heroRangePx).coerceIn(0f, 1f)
    }
    fun measureHero(height: Float) { if (height > 0f && measuredHeroPx != height) measuredHeroPx = height }
    fun configure(wall: Float, hero: Float, keepTitleCollapsed: Boolean = false) {
        val wasCollapsed = keepTitleCollapsed && heroRangePx > 0f && browseOffsetPx >= totalRangePx
        wallRangePx = wall.coerceAtLeast(0f)
        heroRangePx = hero.coerceAtLeast(0f)
        setOffset(if (wasCollapsed) totalRangePx else browseOffsetPx)
    }

    fun copyForSearch() = PlaylistHeaderCollapseState().also { copy ->
        copy.measureHero(measuredHeroPx)
        copy.configure(wallRangePx, heroRangePx)
        copy.setOffset(browseOffsetPx)
        copy.title = title
    }

    fun titleRestingOffset(lastDeltaY: Float): Float? {
        val progress = titleProgress
        if (progress <= 0f || progress >= 1f) return null
        return if (lastDeltaY < 0f || (lastDeltaY == 0f && progress >= .5f)) totalRangePx else wallRangePx
    }

    fun setOffset(value: Float) { browseOffsetPx = value.coerceIn(0f, totalRangePx) }
    /** Return exactly the scroll consumed by the header; the remainder belongs to the list. */
    fun consume(deltaY: Float): Float {
        if (lift != 0f) return 0f
        val previous = offsetPx
        setOffset(previous - deltaY)
        return previous - offsetPx
    }

    companion object {
        // Keep only this back-stack entry's UI state. Restore its measured ranges before
        // the offset so the first layout cannot clamp a collapsed header against zero.
        val Saver = listSaver<PlaylistHeaderCollapseState, Any>(
            save = { listOf(it.browseOffsetPx, it.measuredHeroPx, it.wallRangePx, it.heroRangePx, it.title) },
            restore = { saved -> PlaylistHeaderCollapseState().apply {
                measureHero(saved[1] as Float)
                configure(saved[2] as Float, saved[3] as Float)
                setOffset(saved[0] as Float)
                title = saved[4] as String
            } },
        )
    }
}

@Composable
internal fun PlaylistDetailScene(
    songs: List<Song>, palette: ListeningCardPalette,
    selectionActive: Boolean = false, modifier: Modifier = Modifier,
    artworkFallbackUri: Uri? = null, artworkFallbackSeed: String = "",
    featuredArtworkUri: Uri? = null, featuredArtworkSeed: String = "",
    featuredArtworkOnTop: Boolean = false, artworkEntry: AlbumCoverEntry? = null,
    playlistCoverEntry: AlbumCoverEntry? = LocalPlaylistCoverEntry.current,
    artworkDataReady: Boolean = true,
    localArtworkOnly: Boolean = false,
    onLocalArtworkChange: (Uri?) -> Unit = {},
    searching: Boolean = false,
    liftForSearch: Boolean? = null,
    playlistArrival: Boolean = false,
    catalogArtworkArrival: Boolean = false,
    travelingTitleOnCollapse: Boolean = false,
    backdropOwner: String? = null,
    hasHeroContent: Boolean = true,
    navigationHeight: androidx.compose.ui.unit.Dp = 52.dp,
    refresh: SongCollectionRefresh? = null,
    overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val motion = LocalSongMotion.current
    val titleTravels = (playlistArrival || travelingTitleOnCollapse) && hasHeroContent
    val browseHeader = rememberSaveable(saver = PlaylistHeaderCollapseState.Saver) { PlaylistHeaderCollapseState() }
    val state = if (searching) {
        rememberSaveable(saver = PlaylistHeaderCollapseState.Saver) { browseHeader.copyForSearch() }
    } else browseHeader
    val searchLift = if (liftForSearch != null) animateFloatAsState(if (liftForSearch) 1f else 0f,
        motion.capsuleSurface(liftForSearch), label = "playlistSearchLift") else null
    state.searchLift = searchLift
    val backgroundLayer = key(backdropOwner) { rememberGraphicsLayer() }
    val background = remember(backgroundLayer) { CoverBackdrop(backgroundLayer, allowHalfFilterSampling = true).also { it.backgroundOnly = true } }
    var openingOwner by remember(playlistCoverEntry) { mutableStateOf(backdropOwner) }
    SideEffect { if (openingOwner == null) openingOwner = backdropOwner }
    val ownerCover = playlistCoverEntry.takeIf { openingOwner == null || openingOwner == backdropOwner }
    val movingPlaylistCover = remember(ownerCover, localArtworkOnly, songs, artworkDataReady) {
        ownerCover?.takeIf { cover ->
            !localArtworkOnly || (cover.uri.scheme == "content" && (
                (songs.isEmpty() && !artworkDataReady) || localPlaylistWallContainsArtwork(songs, cover.uri.toString())
            ))
        }
    }
    if (localArtworkOnly && ownerCover != null && movingPlaylistCover == null) {
        // The navigation surface must fall back to its row too when a rescan removes the source.
        SideEffect { ownerCover.playlistSourceRetired = true }
    }
    val toolbarLayer = if (playlistArrival && movingPlaylistCover != null) key(backdropOwner) { rememberGraphicsLayer() } else null
    val toolbarBackdrop = remember(toolbarLayer) {
        toolbarLayer?.let { layer -> CoverBackdrop(layer, allowHalfFilterSampling = true).also { it.backgroundOnly = true } }
    }
    val coverEntry = artworkEntry ?: movingPlaylistCover
    fun showPlaylistWall() = movingPlaylistCover?.suppressPlaylistWall?.invoke() != true
    val source = LocalSurfaceSource.current
    val sceneOwner = LocalSurfaceOwner.current
    val foregroundDraw = remember(sceneOwner, backdropOwner) { SurfaceDrawStart() }
    if (playlistArrival && sceneOwner != null) {
        DisposableEffect(source, sceneOwner, foregroundDraw) {
            source.registerPlaylistDraw(sceneOwner, foregroundDraw)
            onDispose { source.unregisterPlaylistDraw(sceneOwner, foregroundDraw) }
        }
    }
    val floor = remember(palette.accent) { lerp(Color(0xFF090D0C), palette.accent, .20f) }
    val ambientAccent = LocalCoverAmbient.current ?: lerp(floor, palette.accent, .56f)
    val catalogUnderlay: (@Composable BoxScope.() -> Unit)? = if (catalogArtworkArrival) ({
        val accent = LocalCoverAmbient.current ?: lerp(floor, palette.accent, .52f)
        val customBackground = LocalCustomPageBackground.current
        val plateTint = lerp(floor, Color.White, .12f)
        // Reuse the same prepared pixels as the surrounding page. This is captured along
        // with the incoming wall. A lifted floor restrains a pale cover pulse without
        // crushing already dark pixels, and leaves with the temporary plate.
        Box(Modifier.matchParentSize().drawWithContent {
            drawContent()
            drawRect(plateTint, alpha = .54f)
        }.background(accent).coverAmbientPageBackground(accent)) {
            customBackground?.let { CustomPageBackgroundImage(it) }
        }
    }) else null
    val baseScheme = MaterialTheme.colorScheme
    val scheme = remember(baseScheme, floor) {
        baseScheme.copy(
            background = floor, surface = floor,
            surfaceVariant = lerp(floor, Color.White, .08f),
            onBackground = Color(0xFFF6F6F0), onSurface = Color(0xFFF6F6F0),
            onSurfaceVariant = Color(0xFFD4D8D0),
        )
    }
    com.songguomusic.app.ui.components.GlassMaterialTheme(colorScheme = scheme) {
        BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
            // The wall, navigation/insets and actual title/source together occupy half the screen.
            val halfHeightPx = with(density) { maxHeight.toPx() * .5f }
            val topInsetPx = WindowInsets.safeDrawing.getTop(density).toFloat()
            val heroHeightPx = if (hasHeroContent) state.measuredHeroPx.takeIf { it > 0f }
                ?: with(density) { 64.dp.toPx() } else 0f
            val navigationPx = with(density) { navigationHeight.toPx() }
            // Lift the foreground group by one row without moving or resizing its wallpaper.
            val contentLiftPx = with(density) { 48.dp.toPx() }
            val wallRange = (halfHeightPx - topInsetPx - navigationPx - heroHeightPx - contentLiftPx).coerceAtLeast(0f)
            val wallHeight = with(density) { (halfHeightPx - heroHeightPx).coerceAtLeast(1f).toDp() }
            SideEffect { state.configure(wallRange, heroHeightPx, keepTitleCollapsed = titleTravels) }
            val selecting by rememberUpdatedState(selectionActive || liftForSearch == true)
            val settlingEnabled by rememberUpdatedState(titleTravels)
            val settleMotion by rememberUpdatedState(motion)
            val scroll = remember(state) {
                var lastHeaderDelta = 0f
                var gestureRevision = 0
                object : NestedScrollConnection {
                    fun consume(deltaY: Float): Float {
                        val consumed = state.consume(deltaY)
                        if (consumed != 0f) lastHeaderDelta = consumed
                        return consumed
                    }

                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        if (source == NestedScrollSource.UserInput && available.y != 0f) gestureRevision++
                        if (selecting || available.y >= 0f) return Offset.Zero
                        return Offset(0f, consume(available.y))
                    }

                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        // The list gets every downward pixel first; only its top-edge remainder expands us.
                        if (selecting || available.y <= 0f) return Offset.Zero
                        return Offset(0f, consume(available.y))
                    }

                    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                        if (!settlingEnabled || selecting) return Velocity.Zero
                        val target = state.titleRestingOffset(lastHeaderDelta) ?: return Velocity.Zero
                        val collapse = target == state.totalRangePx
                        val startOffset = state.offsetPx
                        val revision = gestureRevision
                        animate(0f, 1f, animationSpec = settleMotion.micro()) { progress, _ ->
                            if (gestureRevision != revision || selecting) return@animate
                            val destination = if (collapse) state.totalRangePx else state.wallRangePx
                            state.setOffset(startOffset + (destination - startOffset) * progress)
                        }
                        return Velocity.Zero
                    }
                }
            }
            val directHeaderScroll = rememberScrollableState { delta ->
                if (selecting) 0f else scroll.consume(delta)
            }
            LaunchedEffect(selectionActive, wallRange, heroHeightPx) {
                if (selectionActive) animate(state.offsetPx, wallRange + heroHeightPx, animationSpec = motion.micro()) { value, _ -> state.setOffset(value) }
            }
            val wallEntranceDelayMs = when {
                coverEntry != null -> 28L
                catalogArtworkArrival -> 18L
                else -> 52L
            }
            CompositionLocalProvider(LocalGlassBackgroundBackdrop provides null) {
                val wall: @Composable (Modifier, Modifier) -> Unit = { wallModifier, captureModifier -> PlaylistWallArtwork(songs, floor, wallHeight,
                    collapsedPx = { state.offsetPx },
                    onWallReplayRecovery = background::requestRecapture,
                    modifier = wallModifier,
                    ambientAccent = ambientAccent,
                    artworkFallbackUri = artworkFallbackUri, artworkFallbackSeed = artworkFallbackSeed,
                    featuredArtworkUri = featuredArtworkUri, featuredArtworkSeed = featuredArtworkSeed,
                    featuredArtworkOnTop = featuredArtworkOnTop, artworkEntry = artworkEntry,
                    playlistCoverEntry = movingPlaylistCover,
                    artworkDataReady = artworkDataReady,
                    localArtworkOnly = localArtworkOnly,
                    onLocalArtworkChange = onLocalArtworkChange,
                    entranceDelayMs = wallEntranceDelayMs,
                    catalogUnderlay = catalogUnderlay,
                    backdropModifier = captureModifier) }
                if (playlistArrival) {
                    // Unified with Album arrival: rear collage wall fades smoothly in behind the
                    // flying cover without a 120ms hidden-wall stall or snap pop on landing.
                    Box(Modifier.fillMaxSize().then(toolbarBackdrop?.let { Modifier.captureGlassBackdrop(it) } ?: Modifier)) {
                        key(backdropOwner) {
                            wall(Modifier.fillMaxSize().graphicsLayer {
                                alpha = movingPlaylistCover?.backgroundAlpha() ?: 1f
                            }.drawWithContent {
                                if (showPlaylistWall()) {
                                    drawContent()
                                    movingPlaylistCover?.onPlaylistWallDrawn?.invoke()
                                }
                            }, Modifier.captureGlassBackdrop(background))
                        }
                        movingPlaylistCover?.let { AlbumCoverEntryOverlay(it) }
                    }
                } else if (coverEntry == null) wall(Modifier.fillMaxSize().captureGlassBackdrop(background), Modifier)
                else Box(Modifier.fillMaxSize().captureGlassBackdrop(background)) {
                    wall(Modifier.fillMaxSize().graphicsLayer { alpha = coverEntry.backgroundAlpha() }, Modifier)
                    AlbumCoverEntryOverlay(coverEntry)
                }
            }
            // Do not read `state.offsetPx` during composition here; consumers size their collapse
            // spacer in the layout phase via `playlistWallHeaderCollapseSpace(header)` to avoid
            // per-pixel full-scene recomposition while scrolling.
            val wallRangeDp = with(density) { wallRange.toDp() }
            CompositionLocalProvider(LocalGlassBackgroundBackdrop provides background,
                LocalPlaylistToolbarBackdrop provides toolbarBackdrop,
                LocalDemoGlassRasterScale provides .75f,
                LocalGlassDarkInk provides false, LocalPlaylistWallHeaderSpace provides wallRangeDp,
                LocalPlaylistTravelingTitle provides titleTravels,
                LocalPlaylistHeaderCollapse provides state, LocalPlaylistSearchLift provides (liftForSearch == true)) {
                val foreground: @Composable () -> Unit = {
                    Column(Modifier.fillMaxSize().drawWithContent {
                        if (showPlaylistWall()) {
                            drawContent()
                            if (playlistArrival) foregroundDraw.markDrawn()
                        }
                    }.nestedScroll(scroll)
                        .scrollable(directHeaderScroll, Orientation.Vertical, enabled = !selectionActive && liftForSearch != true)
                        .then(if (coverEntry == null) Modifier else Modifier.graphicsLayer {
                            alpha = coverEntry.foregroundAlpha()
                        }), content = content)
                }
                if (refresh == null) foreground()
                else SongCollectionPagePullRefresh(if (liftForSearch == true) refresh.copy(enabled = false) else refresh,
                    Modifier.matchParentSize(), content = foreground)
                // Floating cards share this wall, but neither enter its producer nor
                // participate in the page Column's measurement and nested scroll.
                if (playlistArrival) Box(Modifier.matchParentSize().drawWithContent {
                    if (showPlaylistWall()) drawContent()
                }, content = overlay)
                else overlay()
            }
        }
    }
}
