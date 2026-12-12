package com.songguomusic.app.ui.screens.playlist

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.ui.components.ArtworkImage
import com.songguomusic.app.ui.motion.AlbumCoverEntry
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.PlaylistCoverLandingCorner
import com.songguomusic.app.util.artworkDisplayIdentity
import kotlinx.coroutines.flow.filterNotNull
import kotlin.math.ceil

/**
 * Select up to [slotCount] canonical non-repeating covers (default 17: 9 upper + 8 lower tiles).
 * Only repeats covers when the collection genuinely has fewer unique artworks than visible slots.
 */
internal fun playlistWallCoverSlots(
    songs: List<Song>,
    slotCount: Int = PLAYLIST_WALL_MAX_UNIQUE_COVERS,
    excludeIdentity: String? = null,
): List<Song> {
    val allDistinct = songs.asSequence()
        .distinctBy { song ->
            song.remoteArtworkUrl?.takeIf(String::isNotBlank)?.let(::artworkDisplayIdentity)
                ?: "local:${song.albumId}"
        }
        .take(slotCount + if (excludeIdentity != null) 1 else 0)
        .toList()
    if (allDistinct.isEmpty()) return emptyList()
    val filtered = if (excludeIdentity != null) {
        allDistinct.filter { song ->
            val id = song.remoteArtworkUrl?.takeIf(String::isNotBlank)?.let(::artworkDisplayIdentity)
                ?: artworkDisplayIdentity(song.albumArtUri.toString())
            id != excludeIdentity
        }.ifEmpty { allDistinct }
    } else allDistinct
    val originals = filtered.take(slotCount)
    return List(slotCount) { originals[it % originals.size] }
}

/** Keep ready covers in their original slots, filling only missing positions with non-repeating real art. */
internal fun <T> selectStablePlaylistWallSlots(
    candidates: List<T>, available: Set<T>, foreground: T?,
): List<T> {
    val ready = candidates.filter(available::contains).distinct()
    if (ready.isEmpty()) return emptyList()
    if (candidates.size == 1) return listOf(ready.first())
    val fallback = ready.filter { it != foreground }.ifEmpty { ready }
    var fallbackCursor = 0
    return candidates.mapIndexed { index, candidate ->
        if (candidate in available || (index == 0 && foreground != null)) candidate
        else fallback[(fallbackCursor++) % fallback.size]
    }
}

private val WallTileEaseOut = CubicBezierEasing(0.22f, 1.0f, 0.36f, 1.0f)

/** Staggered ease-out curve for each collage tile along the single unified entrance clock. */
internal fun playlistWallTileEntrancePhase(timeline: Float, delay: Float): Float {
    val clamped = timeline.coerceIn(0f, 1f)
    if (clamped >= .999f) return 1f
    if (clamped <= delay) return 0f
    val normalized = ((clamped - delay) / (1f - delay)).coerceIn(0f, 1f)
    return WallTileEaseOut.transform(normalized)
}

internal fun rearTileEntranceDelay(rearIndex: Int): Float =
    .02f + rearIndex * .013f

internal fun lowerTileEntranceDelay(row: Int, column: Int): Float =
    (.095f + row * .022f + column * .012f).coerceAtMost(.18f)

/** Late covers fill their original slots without reshuffling the remaining visible art. */
internal fun <T> selectArtistWallSlots(candidates: List<T>, available: Set<T>, displayed: List<T>): List<T> {
    if (displayed.isEmpty() || candidates.isEmpty()) return displayed
    return candidates.mapIndexed { index, candidate ->
        if (candidate in available) candidate else displayed[index % displayed.size]
    }
}

private data class PlaylistCoverPose(val x: Float, val y: Float, val width: Float, val rotation: Float)
private data class PlaylistCoverEntry(val uri: Uri, val stableKey: String)

private val PlaylistFrontCoverPose = PlaylistCoverPose(.17f, .23f, .66f, -6f)
private val PlaylistRearCoverPoses = listOf(
    PlaylistCoverPose(-.10f, -.12f, .47f, -22f),
    PlaylistCoverPose(.55f, -.13f, .48f, 16f),
    PlaylistCoverPose(.23f, -.20f, .43f, -7f),
    PlaylistCoverPose(-.10f, .35f, .44f, -17f),
    PlaylistCoverPose(.70f, .31f, .41f, 14f),
    PlaylistCoverPose(.03f, .70f, .41f, -11f),
    PlaylistCoverPose(.58f, .68f, .42f, 13f),
    PlaylistCoverPose(.32f, .82f, .40f, -4f),
)

/**
 * Unified cover-collage background shared by ALL song collection screens (local & cloud playlists,
 * Daily Recommendation, Private Radar, Artist, and Album). Uses up to 17 distinct covers across
 * upper and lower rows, warm cover-ambient bloom reveal, smooth per-tile stitching, and seamless
 * zero-gap shared-element cover landing.
 */
@Composable
internal fun PlaylistWallArtwork(
    songs: List<Song>,
    floor: Color,
    wallHeight: Dp,
    collapsedPx: () -> Float,
    onWallReplayRecovery: () -> Unit,
    modifier: Modifier = Modifier,
    ambientAccent: Color = floor,
    artworkFallbackUri: Uri? = null,
    artworkFallbackSeed: String = "",
    featuredArtworkUri: Uri? = null,
    featuredArtworkSeed: String = "",
    featuredArtworkOnTop: Boolean = false,
    artworkEntry: AlbumCoverEntry? = null,
    playlistCoverEntry: AlbumCoverEntry? = null,
    artworkDataReady: Boolean = true,
    entranceDelayMs: Long = 0L,
    catalogUnderlay: (@Composable BoxScope.() -> Unit)? = null,
    backdropModifier: Modifier = Modifier,
    localArtworkOnly: Boolean = false,
    onLocalArtworkChange: (Uri?) -> Unit = {},
) {
    val candidates = if (localArtworkOnly) emptyList() else remember(songs, artworkFallbackUri, artworkFallbackSeed,
        featuredArtworkUri, featuredArtworkSeed, playlistCoverEntry, artworkDataReady) {
        val heroUri = featuredArtworkUri ?: playlistCoverEntry?.uri
        val heroIdentity = heroUri?.let { artworkDisplayIdentity(it.toString()) }
        val rearNeeded = PLAYLIST_WALL_MAX_UNIQUE_COVERS - 1
        if (featuredArtworkUri != null) {
            val featured = PlaylistCoverEntry(featuredArtworkUri, featuredArtworkSeed)
            val rearCovers = playlistWallCoverSlots(songs, slotCount = rearNeeded, excludeIdentity = heroIdentity)
                .map { PlaylistCoverEntry(it.albumArtUri, it.stableKey) }
            if (rearCovers.isEmpty()) {
                if (artworkDataReady) List(PLAYLIST_WALL_MAX_UNIQUE_COVERS) { featured } else listOf(featured)
            } else listOf(featured) + rearCovers
        } else if (playlistCoverEntry != null) {
            val front = PlaylistCoverEntry(playlistCoverEntry.uri, "")
            val rearCovers = playlistWallCoverSlots(songs, slotCount = rearNeeded, excludeIdentity = heroIdentity)
                .map { PlaylistCoverEntry(it.albumArtUri, it.stableKey) }
            if (rearCovers.isEmpty()) {
                if (artworkDataReady) List(PLAYLIST_WALL_MAX_UNIQUE_COVERS) { front } else listOf(front)
            } else listOf(front) + rearCovers
        } else {
            val covers = playlistWallCoverSlots(songs, slotCount = PLAYLIST_WALL_MAX_UNIQUE_COVERS)
                .map { PlaylistCoverEntry(it.albumArtUri, it.stableKey) }
            if (covers.isEmpty() && artworkFallbackUri != null) {
                if (artworkDataReady) List(PLAYLIST_WALL_MAX_UNIQUE_COVERS) { PlaylistCoverEntry(artworkFallbackUri, artworkFallbackSeed) }
                else listOf(PlaylistCoverEntry(artworkFallbackUri, artworkFallbackSeed))
            } else covers
        }
    }
    val drawing = rememberPlaylistWallDrawingState()
    BoxWithConstraints(modifier.testTag("playlist_cover_wall_scene")) {
        val viewportWidth = maxWidth
        val density = LocalDensity.current
        val frontAboveOtherTiles = featuredArtworkOnTop || playlistCoverEntry != null
        val imageSidePx = playlistWallImageSidePx(viewportWidth, density)
        val sourcePreview = remember(playlistCoverEntry) {
            playlistCoverEntry?.let { entry ->
                entry.preview?.takeUnless { it.isRecycled }?.let { pixels ->
                    BitmapPainter(pixels.asImageBitmap())
                }
            }
        }
        val prepared = rememberPreparedPlaylistWall(
            uris = candidates.map { it.uri },
            sizePx = imageSidePx,
            foregroundUri = playlistCoverEntry?.uri ?: featuredArtworkUri ?: candidates.firstOrNull()?.uri,
            sourcePreview = sourcePreview,
            artworkDataReady = artworkDataReady,
            entranceDelayMs = entranceDelayMs,
            localSongs = if (localArtworkOnly) songs else null,
        )
        if (localArtworkOnly) {
            val reportCover by rememberUpdatedState(onLocalArtworkChange)
            LaunchedEffect(prepared.localFrontIdentity) {
                reportCover(prepared.localFrontIdentity?.let(Uri::parse))
            }
        }
        val slotIdentities = prepared.stableSlots.orEmpty()
        val backingIdentity = remember(playlistCoverEntry, slotIdentities, prepared.covers) {
            playlistCoverEntry?.let { entry ->
                val movingIdentity = artworkDisplayIdentity(entry.uri.toString())
                slotIdentities.drop(1).firstOrNull { id ->
                    id in prepared.covers && id != movingIdentity
                }
            }
        }
        val wallDrawing = playlistWallDrawing(
            state = drawing,
            floor = floor,
            hasArtwork = slotIdentities.isNotEmpty() || artworkEntry != null || playlistCoverEntry != null,
            collapsedPx = collapsedPx,
            onWallReplayRecovery = onWallReplayRecovery,
        )
        val worldHeight = maxHeight * 1.32f
        val lowerStart = (wallHeight - viewportWidth * .10f).coerceAtLeast(0.dp)
        val lowerStep = viewportWidth * .48f
        val lowerRows = (ceil(((worldHeight - lowerStart) / lowerStep).toDouble()).toInt() + 1).coerceIn(1, 4)
        val ambientBackdrop = remember(floor, ambientAccent) {
            Modifier.drawWithCache {
                val topBloom = lerp(floor, ambientAccent, .44f)
                val edgeWash = lerp(floor, ambientAccent, .18f)
                val brush = Brush.radialGradient(
                    colors = listOf(topBloom, edgeWash),
                    center = Offset(size.width * .5f, size.height * .24f),
                    radius = maxOf(size.width, size.height) * .88f,
                )
                onDrawBehind { drawRect(brush) }
            }
        }
        val drawWall: @Composable (Modifier) -> Unit = { wallModifier ->
            Box(wallModifier.then(wallDrawing)) {
                Box(
                    // Keep the oversized child anchored at world y=0 rather than allowing required
                    // height's usual coerced-size centering to shift the collage before scrolling.
                    Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                        .requiredHeight(worldHeight).background(floor).then(ambientBackdrop),
                ) {
                    Box(Modifier.matchParentSize()) {
                        // Do not clip upper tiles at wallHeight: lower rows overlap them organically,
                        // and clipping at wallHeight exposes a sharp horizontal cut line during entrance.
                        BoxWithConstraints(Modifier.fillMaxWidth().height(wallHeight)) {
                            // A real rear cover fills the gap behind the travelling foreground cover.
                            if (backingIdentity != null) {
                                val pose = PlaylistFrontCoverPose
                                PlaylistWallTile(
                                    identity = backingIdentity,
                                    wall = prepared,
                                    modifier = Modifier.offset(maxWidth * (pose.x - .04f), maxHeight * (pose.y - .06f))
                                        .size(maxWidth * (pose.width + .08f))
                                        .graphicsLayer {
                                            val eased = playlistWallTileEntrancePhase(prepared.rearEntrance.value, .02f)
                                            rotationZ = pose.rotation
                                            val scale = 1.045f - .045f * eased
                                            scaleX = scale
                                            scaleY = scale
                                            alpha = eased
                                        },
                                )
                            }
                            slotIdentities.drop(1).take(PlaylistRearCoverPoses.size).forEachIndexed { rearIndex, identity ->
                                val slot = rearIndex + 1
                                val pose = PlaylistRearCoverPoses[rearIndex]
                                val tileDelay = rearTileEntranceDelay(rearIndex)
                                val tiltDelta = if (rearIndex % 2 == 0) -1.5f else 1.5f
                                key(slot) {
                                    PlaylistWallTile(
                                        identity = identity,
                                        wall = prepared,
                                        modifier = Modifier.offset(maxWidth * pose.x, maxHeight * pose.y)
                                            .size(maxWidth * pose.width)
                                            .graphicsLayer {
                                                val baseAlpha = prepared.covers[identity]?.let { if (it.failed) it.opacity.value else 1f } ?: 0f
                                                val eased = playlistWallTileEntrancePhase(prepared.rearEntrance.value, tileDelay)
                                                rotationZ = pose.rotation + (1f - eased) * tiltDelta
                                                // Settle gently from slightly overscaled (>=1.0x) so neighboring tilted
                                                // covers maintain continuous overlap without opening hairline gaps.
                                                val scale = 1.045f - .045f * eased
                                                scaleX = scale
                                                scaleY = scale
                                                translationY = (1f - eased) * 4.dp.toPx()
                                                alpha = baseAlpha * eased
                                            },
                                    )
                                }
                            }
                            if (!frontAboveOtherTiles) slotIdentities.firstOrNull()?.let { identity ->
                                key(0) {
                                    val pose = PlaylistFrontCoverPose
                                    PlaylistWallTile(
                                        identity = identity,
                                        wall = prepared,
                                        modifier = Modifier.offset(maxWidth * pose.x, maxHeight * pose.y)
                                            .size(maxWidth * pose.width)
                                            .graphicsLayer {
                                                val baseAlpha = prepared.covers[identity]?.let { if (it.failed) it.opacity.value else 1f } ?: 0f
                                                val eased = playlistWallTileEntrancePhase(prepared.opacity.value, 0f)
                                                rotationZ = pose.rotation + (1f - eased) * 1.4f
                                                val scale = 1.04f - .04f * eased
                                                scaleX = scale
                                                scaleY = scale
                                                translationY = (1f - eased) * 4.dp.toPx()
                                                shadowElevation = 10.dp.toPx() * (prepared.covers[identity]?.opacity?.value ?: 0f) * eased
                                                alpha = baseAlpha * eased
                                            },
                                    )
                                }
                            }
                        }
                        if (slotIdentities.size > 1) {
                            val upperCount = 1 + PlaylistRearCoverPoses.size // 9 upper slots (0..8)
                            val lowerCount = if (localArtworkOnly) (slotIdentities.size - upperCount).coerceIn(0, lowerRows * 2) else lowerRows * 2
                            repeat(lowerCount) { lowerSlot ->
                                val row = lowerSlot / 2
                                val column = lowerSlot % 2
                                // Use dedicated lower slots 9..16 first so lower tiles do not repeat upper covers.
                                val slotIndex = upperCount + lowerSlot
                                val identity = if (slotIndex < slotIdentities.size) {
                                    slotIdentities[slotIndex]
                                } else {
                                    slotIdentities[(lowerSlot + 3) % slotIdentities.size]
                                }
                                val tileDelay = lowerTileEntranceDelay(row, column)
                                val baseRotation = if (column == 0) -9f + (row % 3) * 3f else 8f - (row % 3) * 2f
                                val tiltDelta = if (column == 0) -1.4f else 1.4f
                                key("lower:$lowerSlot") {
                                    PlaylistWallTile(
                                        identity = identity,
                                        wall = prepared,
                                        modifier = Modifier
                                            .offset(
                                                x = viewportWidth * if (column == 0) -.12f else .45f,
                                                y = lowerStart + lowerStep * row,
                                            )
                                            .size(viewportWidth * .68f)
                                            .graphicsLayer {
                                                val baseAlpha = prepared.covers[identity]?.let { if (it.failed) it.opacity.value else 1f } ?: 0f
                                                val eased = playlistWallTileEntrancePhase(prepared.rearEntrance.value, tileDelay)
                                                rotationZ = baseRotation + (1f - eased) * tiltDelta
                                                val scale = 1.045f - .045f * eased
                                                scaleX = scale
                                                scaleY = scale
                                                translationY = (1f - eased) * 4.dp.toPx()
                                                alpha = baseAlpha * eased
                                            },
                                    )
                                }
                            }
                        }
                        if (frontAboveOtherTiles && artworkEntry == null && playlistCoverEntry == null) slotIdentities.firstOrNull()?.let { identity ->
                            // Featured artist/album foreground stays strictly above lower rows without
                            // clipping its rotated bottom corner at wallHeight.
                            Box(Modifier.fillMaxWidth().height(wallHeight)) {
                                val pose = PlaylistFrontCoverPose
                                PlaylistWallTile(
                                    identity = identity,
                                    wall = prepared,
                                    modifier = Modifier.offset(viewportWidth * pose.x, wallHeight * pose.y)
                                        .size(viewportWidth * pose.width)
                                        .graphicsLayer {
                                            val baseAlpha = prepared.covers[identity]?.let { if (it.failed) it.opacity.value else 1f } ?: 0f
                                            val eased = playlistWallTileEntrancePhase(prepared.opacity.value, 0f)
                                            rotationZ = pose.rotation + (1f - eased) * 1.4f
                                            val scale = 1.04f - .04f * eased
                                            scaleX = scale
                                            scaleY = scale
                                            translationY = (1f - eased) * 4.dp.toPx()
                                            shadowElevation = 10.dp.toPx() * (prepared.covers[identity]?.opacity?.value ?: 0f) * eased
                                            alpha = baseAlpha * eased
                                        },
                                )
                            }
                        }
                    }
                    if (featuredArtworkOnTop && artworkEntry != null) candidates.firstOrNull()?.let { song ->
                        // The travelling album cover keeps its original landing handoff and ordering.
                        Box(Modifier.fillMaxWidth().height(wallHeight)) {
                            PlaylistWallFrontCover(song, viewportWidth, wallHeight, artworkEntry)
                        }
                    }
                }
            }
        }
        if (catalogUnderlay == null) drawWall(Modifier.fillMaxSize().then(backdropModifier))
        else Box(Modifier.fillMaxSize().then(backdropModifier)) {
            Box(Modifier.matchParentSize().drawWithContent {
                if (prepared.opacity.value < 1f || prepared.rearEntrance.value < 1f) drawContent()
            }, content = catalogUnderlay)
            drawWall(Modifier.fillMaxSize())
        }
        if (playlistCoverEntry != null) {
            val frontIdentity = remember(playlistCoverEntry) {
                artworkDisplayIdentity(playlistCoverEntry.uri.toString())
            }
            val front = prepared.covers[frontIdentity]
            val allowRecordedSource = !localArtworkOnly || (!artworkDataReady && songs.isEmpty()) || prepared.awaitingLocalSource
            if (localArtworkOnly && front == null && !allowRecordedSource) {
                // The first batch has checked the entry album. Return navigation to the row if its pixels are gone.
                SideEffect { playlistCoverEntry.playlistSourceRetired = true }
            }
            Box(Modifier.fillMaxWidth().height(wallHeight)
                .graphicsLayer { translationY = -collapsedPx() }) {
                PlaylistLandingCover(
                    entry = playlistCoverEntry,
                    width = viewportWidth,
                    wallHeight = wallHeight,
                    collapsedPx = collapsedPx,
                    front = front,
                    localArtworkOnly = localArtworkOnly,
                    otherLocalCover = prepared.localFrontIdentity?.let(prepared.covers::get),
                    allowRecordedSource = allowRecordedSource,
                )
            }
        }
    }
}

/** The moving playlist cover lands cleanly into its final hero pose with zero blank-frame handoff. */
@Composable
private fun PlaylistLandingCover(
    entry: AlbumCoverEntry,
    width: Dp,
    wallHeight: Dp,
    collapsedPx: () -> Float,
    front: PreparedPlaylistWallCover?,
    localArtworkOnly: Boolean,
    otherLocalCover: PreparedPlaylistWallCover?,
    allowRecordedSource: Boolean,
) {
    val currentCollapse by rememberUpdatedState(collapsedPx)
    var targetBounds by remember(entry) { mutableStateOf<Rect?>(null) }
    val shade = remember { Paint().apply { colorFilter = ColorFilter.tint(PlaylistWallShade, BlendMode.SrcAtop) } }
    LaunchedEffect(entry) {
        snapshotFlow {
            if (entry.progress() < 1f) targetBounds?.translate(Offset(0f, -currentCollapse())) else null
        }.filterNotNull().collect { entry.targetBounds = it }
    }
    val preview = remember(entry) { entry.preview?.takeUnless { it.isRecycled }?.asImageBitmap() }
    val pose = PlaylistFrontCoverPose
    Box(Modifier.offset(width * pose.x, wallHeight * pose.y).size(width * pose.width)
        .onGloballyPositioned { coordinates ->
            val half = Offset(coordinates.size.width / 2f, coordinates.size.height / 2f)
            val center = coordinates.localToScreen(half) + Offset(0f, currentCollapse())
            val bounds = Rect(center - half, center + half)
            targetBounds = bounds
            entry.targetBounds = bounds.translate(Offset(0f, -currentCollapse()))
            entry.playlistBackdropReady = true
        }
        .graphicsLayer {
            rotationZ = pose.rotation
            val hasPixels = front != null || otherLocalCover != null ||
                (allowRecordedSource && (preview != null || entry.source.visual?.available == true))
            shadowElevation = if (!localArtworkOnly || hasPixels) 10.dp.toPx() else 0f
            alpha = if (entry.progress() >= .995f) 1f else 0f
        }
        .clip(RoundedCornerShape(PlaylistCoverLandingCorner))
        .drawWithContent {
            if (entry.progress() < .995f) return@drawWithContent
            val source = entry.source.visual
            val layer = source?.layer
            drawContext.canvas.saveLayer(Rect(Offset.Zero, size), shade)
            if (allowRecordedSource && front == null && preview == null && source?.available == true && layer != null && !layer.isReleased &&
                layer.size.width > 0 && layer.size.height > 0) {
                scale(size.width / layer.size.width, size.height / layer.size.height, Offset.Zero) {
                    drawLayer(layer)
                }
            } else {
                drawContent()
            }
            drawContext.canvas.restore()
            if (!entry.landedDrawn) entry.landedDrawn = true
        }) {
        if (front != null) Image(front.painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (allowRecordedSource && preview != null) Image(preview, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (localArtworkOnly) otherLocalCover?.let {
            Image(it.painter, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        else ArtworkImage(entry.uri, Modifier.fillMaxSize(), cornerRadius = 0.dp, fallbackSeed = entry.uri.toString())
    }
}

@Composable
private fun PlaylistWallTile(
    identity: String,
    wall: PreparedPlaylistWall,
    modifier: Modifier,
) {
    val cover = wall.covers[identity] ?: return
    if (cover.failed) {
        if (wall.localCoverIdentities == null) {
            ArtworkImage(null, modifier, cornerRadius = PlaylistCoverLandingCorner, fallbackSeed = identity)
        }
    } else {
        ArtistWallTile(ArtistWallImage(identity, cover.painter), modifier, wall.suppressTileCrossfade, wall.localCoverIdentities)
    }
}

private data class ArtistWallImage(val identity: String, val painter: Painter)

@Composable
private fun ArtistWallTile(
    image: ArtistWallImage,
    modifier: Modifier,
    suppressCrossfade: () -> Boolean,
    localCoverIdentities: Set<String>?,
) {
    val motion by rememberUpdatedState(LocalSongMotion.current)
    var visible by remember { mutableStateOf(image) }
    var incoming by remember { mutableStateOf<ArtistWallImage?>(null) }
    // Silently adopt a refreshed high-res painter for the SAME identity, or any tile upgrade
    // arriving while the unified wave entrance is still underway (no stacked partial crossfades).
    val removedLocalCover = localCoverIdentities != null &&
        (visible.identity !in localCoverIdentities || incoming?.let { it.identity !in localCoverIdentities } == true)
    if (removedLocalCover || (image.identity == visible.identity && incoming == null && image.painter !== visible.painter) ||
        (image.identity != visible.identity && suppressCrossfade())
    ) {
        visible = image
        incoming = null
    } else if (image.identity != visible.identity && incoming?.identity != image.identity) {
        // Zero coroutines and zero Animatables allocated on Frame 0; only spin up a smooth
        // optical crossfade + gentle settle when a genuinely new cover fills this slot post-entrance.
        incoming = image
    }
    val activeIncoming = incoming
    val blend = remember(activeIncoming?.identity) {
        if (activeIncoming != null) Animatable(0f) else null
    }
    if (activeIncoming != null && blend != null) {
        LaunchedEffect(activeIncoming.identity) {
            blend.animateTo(1f, motion.optical(260))
            visible = activeIncoming
            if (incoming?.identity == activeIncoming.identity) {
                incoming = null
            }
        }
    }
    // Keep the actual outgoing image opaque below the new one through the optical cross-dissolve.
    Box(modifier.clip(RoundedCornerShape(PlaylistCoverLandingCorner))) {
        Image(visible.painter, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        if (activeIncoming != null && blend != null) {
            Image(
                activeIncoming.painter,
                null,
                Modifier.matchParentSize().graphicsLayer {
                    val progress = blend.value
                    alpha = progress
                    val settle = 1f + (1f - progress) * .04f
                    scaleX = settle
                    scaleY = settle
                },
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun PlaylistWallFrontCover(
    song: PlaylistCoverEntry,
    width: Dp,
    wallHeight: Dp,
    entry: AlbumCoverEntry?,
) {
    var settled by remember(song.uri) { mutableStateOf(false) }
    val preview = entry?.preview?.takeIf { entry.uri == song.uri }
    val entryLayer = if (entry == null) null else rememberGraphicsLayer()
    val hiddenPaint = remember { Paint().apply { alpha = 0f } }
    SideEffect { if (entry != null) entry.targetLayer = entryLayer }
    LaunchedEffect(entry, preview) { if (preview != null && entry != null) entry.targetReady = true }
    Box(Modifier.offset(width * .17f, wallHeight * .23f).size(width * .66f)
        .onGloballyPositioned { coordinates ->
            if (entry != null) {
                val half = Offset(coordinates.size.width / 2f, coordinates.size.height / 2f)
                val center = coordinates.localToScreen(half)
                entry.targetBounds = Rect(center - half, center + half)
            }
        }
        .graphicsLayer { rotationZ = -6f; shadowElevation = if (entry == null || entry.progress() >= .995f) 10.dp.toPx() else 0f }
        .then(if (entry == null || entryLayer == null) Modifier else Modifier.drawWithContent {
            entryLayer.record { this@drawWithContent.drawContent() }
            if (entry.progress() >= .995f) {
                drawLayer(entryLayer)
                if (!entry.landedDrawn) entry.landedDrawn = true
            } else {
                // Keep the hidden target prepared and retained while the one travelling cover
                // draws above the background. No second cover is left at the landing point.
                drawContext.canvas.saveLayer(Rect(Offset.Zero, size), hiddenPaint)
                drawLayer(entryLayer)
                drawContext.canvas.restore()
            }
        })
        .clip(RoundedCornerShape(3.dp))) {
        ArtworkImage(song.uri, Modifier.fillMaxSize(), cornerRadius = 3.dp, fallbackSeed = song.stableKey,
            onLoadSuccess = { settled = true; entry?.targetReady = true })
        if (!settled && preview != null) Image(preview.asImageBitmap(), null,
            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
