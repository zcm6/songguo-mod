package com.songguomusic.app.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as CoverRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImage
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.ImageLoader
import coil3.request.SuccessResult
import coil3.imageLoader
import coil3.size.Precision
import coil3.size.Scale
import kotlinx.coroutines.async
import com.songguomusic.app.util.loadArtworkStageTint
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import com.songguomusic.app.ui.motion.LocalPlayerCoverPresentation
import com.songguomusic.app.ui.motion.rememberSystemScreenCorners
import com.songguomusic.app.ui.motion.playerSharedArtworkRevealCorners
import com.songguomusic.app.ui.motion.playerCoverCropWindow
import com.songguomusic.app.ui.motion.playerArtworkFeatherPose
import com.songguomusic.app.ui.motion.PlayerCoverBoundsKey
import com.songguomusic.app.ui.motion.PlayerCoverSharpHiddenKey
import com.songguomusic.app.ui.motion.PlayerCoverUriKey
import com.songguomusic.app.ui.motion.PlayerCoverPixels
import com.songguomusic.app.ui.motion.PlayerCoverCanvas
import com.songguomusic.app.ui.motion.PlayerCoverTarget
import com.songguomusic.app.ui.motion.PlayerCoverTintStop
import com.songguomusic.app.ui.motion.playerCoverFitPaintBounds
import com.songguomusic.app.ui.motion.playerCoverSquareContainer
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.RenderedArtworkIdentity
import com.songguomusic.app.ui.motion.RenderedArtworkIdentityKey
import com.songguomusic.app.util.SuspendingLruCache
import com.songguomusic.app.util.ArtworkRequest
import com.songguomusic.app.util.ArtworkDisplaySourceUriKey
import com.songguomusic.app.util.artworkDisplayIdentity
import com.songguomusic.app.util.artworkDiffusionImageRequest
import com.songguomusic.app.util.artworkRequestPlan
import kotlin.math.roundToInt
import coil3.request.crossfade
import coil3.request.allowHardware
import androidx.compose.runtime.collectAsState
import coil3.BitmapImage
import coil3.asDrawable

/** Callback delivery belongs to one current real URI, not to the shared request identity. */
private class ArtworkImageLoadDelivery {
    private var settledDelivered = false
    private var successDelivered = false

    fun deliver(successful: Boolean, onSettled: (() -> Unit)?, onSuccess: (() -> Unit)?) {
        if (!settledDelivered) {
            settledDelivered = true
            onSettled?.invoke()
        }
        if (successful && !successDelivered) {
            successDelivered = true
            onSuccess?.invoke()
        }
    }
}

/** The same underlay is retained when a calendar reuses a successful transparent image. */
@Composable
internal fun ArtworkFallbackImage(seed: Any, modifier: Modifier = Modifier) {
    val gradient = remember(seed) { artworkFallbackGradient(seed) }
    Box(modifier.background(gradient.brush)) {
        FallbackNote(iconTint = gradient.iconTint, modifier = Modifier.align(Alignment.Center))
    }
}

/** 专辑封面：真实图片加载失败时保留由 seed 决定的渐变色与音符。 */
@Composable
fun ArtworkImage(
    uri: Uri?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    cornerRadius: Dp = 16.dp,
    fallbackSeed: Any = uri ?: 0,
    onLoadSettled: (() -> Unit)? = null,
    usePreparedPlayerArtwork: Boolean = false,
    originSong: com.songguomusic.app.data.model.Song? = null,
    originInstance: Any? = null,
    onLoadSuccess: (() -> Unit)? = null,
    holdPreviousPlayerArtworkWhileLoading: Boolean = false,
    usePreparedMiniPlayerThumbnail: Boolean = false,
    onSuccessfulPainter: ((Uri, Painter) -> Unit)? = null,
    openingArtworkPainter: Painter? = null,
) {
    val gradient = remember(fallbackSeed) { artworkFallbackGradient(fallbackSeed) }
    val displayIdentity = remember(uri) { uri?.toString()?.let(::artworkDisplayIdentity) }
    // Pin only a successfully displayed real request; pending/failed shards may retry a new URI.
    var successRequestUri by remember(displayIdentity) { mutableStateOf<Uri?>(null) }
    val effectiveUri = successRequestUri ?: uri
    var completedLoad by remember(displayIdentity) { mutableStateOf<Pair<Uri, Boolean>?>(null) }
    // Pending/error aliases may retry; only the completion of that exact request applies.
    val asyncLoadSuccessful = completedLoad?.takeIf { it.second || it.first == effectiveUri }?.second
    val delivery = remember(uri) { ArtworkImageLoadDelivery() }
    val loadedOriginIdentity = displayIdentity.takeIf { successRequestUri != null && asyncLoadSuccessful == true }
    val preparedArtwork = if (usePreparedPlayerArtwork) preparedPlayerArtwork(uri) else null
    val prepared = preparedArtwork?.bitmap
    val preparedDisplay = if (usePreparedMiniPlayerThumbnail) preparedArtwork?.miniThumbnail ?: prepared else prepared
    val preparedPainter = remember(preparedDisplay) { preparedDisplay?.let { BitmapPainter(it.asImageBitmap()) } }
    val latestDisplayIdentity by rememberUpdatedState(displayIdentity)
    val heldPlayerArtwork = if (usePreparedMiniPlayerThumbnail ||
        (holdPreviousPlayerArtworkWhileLoading && usePreparedPlayerArtwork))
        remember { PlayerArtworkHold<Painter>() } else null
    val awaitingPrepared = heldPlayerArtwork != null && LocalPreparedPlayerArtwork.current != null &&
        !preparedPlayerArtworkLoadSettled(uri)
    // The original thumbnail and shared preparation may complete in either order. Preserve
    // the last actual frame while either current request is still pending, not after failure.
    val loadingPlayerArtwork = uri != null && prepared == null && asyncLoadSuccessful != true &&
        (awaitingPrepared || asyncLoadSuccessful == null)
    val heldPainter = heldPlayerArtwork?.pending(displayIdentity, loadingPlayerArtwork)
    val currentMiniPainter = if (usePreparedMiniPlayerThumbnail) heldPlayerArtwork?.current(displayIdentity) else null
    val confirmedPainter = currentMiniPainter ?: preparedPainter
    val displayedMiniPainter = if (usePreparedMiniPlayerThumbnail) confirmedPainter ?: heldPainter else null
    SideEffect {
        when {
            displayIdentity == null -> heldPlayerArtwork?.clear()
            preparedPainter != null -> heldPlayerArtwork?.success(displayIdentity, displayIdentity, preparedPainter,
                keepCurrent = usePreparedMiniPlayerThumbnail)
            !loadingPlayerArtwork && asyncLoadSuccessful != true -> heldPlayerArtwork?.failed(displayIdentity)
        }
    }
    val originCoordinates = remember(originSong?.stableKey, displayIdentity) {
        arrayOfNulls<androidx.compose.ui.layout.LayoutCoordinates>(1)
    }
    val originToken = com.songguomusic.app.ui.motion.RegisterSongPlayerArtwork(originSong, { originCoordinates[0] },
        uri != null && (prepared != null || loadedOriginIdentity == displayIdentity), originInstance)
    val originOwner = com.songguomusic.app.ui.motion.LocalSurfaceOwner.current
    val artworkHiddenCheck = com.songguomusic.app.ui.motion.LocalSongPlayerArtworkHidden.current
    LaunchedEffect(uri, prepared) {
        if (uri == null || prepared != null) onLoadSettled?.invoke()
        if (prepared != null) onLoadSuccess?.invoke()
    }
    // A retained request does not re-emit Coil success when only its public CDN shard changes.
    // Deliver that already-completed image once for the current real URI as well.
    SideEffect {
        if (uri != null && prepared == null) asyncLoadSuccessful?.let { successful ->
            delivery.deliver(successful, onLoadSettled, onLoadSuccess)
        }
    }
    val clipShape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val pendingOpeningArtwork = openingArtworkPainter.takeIf { asyncLoadSuccessful != true }
    val realPainter = if (usePreparedMiniPlayerThumbnail) displayedMiniPainter
        else preparedPainter ?: heldPainter ?: pendingOpeningArtwork
    val hasOpaqueArtwork = realPainter != null || asyncLoadSuccessful == true
    Box(
        modifier = modifier
            .then(if (originSong != null) Modifier.onGloballyPositioned { originCoordinates[0] = it }
                .graphicsLayer {
                    val hidden = originOwner != null &&
                        artworkHiddenCheck(originOwner, originSong.stableKey, uri?.toString(), originToken)
                    alpha = if (hidden) 0f else 1f
                }
                .testTag("song_player_artwork_" + originSong.stableKey)
                .semantics {
                    uri?.let { this[PlayerCoverUriKey] = it.toString() }
                    this[com.songguomusic.app.ui.motion.PlayerCoverSourcePreparedKey] =
                        uri != null && (prepared != null || loadedOriginIdentity == displayIdentity)
                } else Modifier)
            .clip(clipShape)
            .then(if (hasOpaqueArtwork) Modifier else Modifier.background(gradient.brush)),
    ) {
        if (!hasOpaqueArtwork) FallbackNote(iconTint = gradient.iconTint, modifier = Modifier.align(Alignment.Center))
        // Playback chrome can be recreated while a catalog page covers the full player.
        // Draw its already-prepared current-song pixels on the first frame instead of starting
        // a new thumbnail request and briefly exposing the music-note placeholder.
        if (realPainter != null) {
            Image(painter = realPainter, contentDescription = null,
                contentScale = contentScale, modifier = Modifier.fillMaxSize())
        }
        if (uri != null && confirmedPainter == null) {
            val context = LocalContext.current
            val publishSuccessfulPainter = onSuccessfulPainter != null || usePreparedMiniPlayerThumbnail
            val request = remember(context, effectiveUri, publishSuccessfulPainter) {
                val requestUri = checkNotNull(effectiveUri)
                ImageRequest.Builder(context).data(ArtworkRequest(requestUri))
                    .precision(Precision.INEXACT)
                    .apply { if (publishSuccessfulPainter) crossfade(false) }
                    .apply { extras[ArtworkDisplaySourceUriKey] = requestUri.toString() }.build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = contentScale,
                onSuccess = { state ->
                    val completedUri = state.result.request.extras[ArtworkDisplaySourceUriKey]?.let(Uri::parse)
                    if (completedUri != null && artworkDisplayIdentity(completedUri.toString()) == latestDisplayIdentity) {
                        successRequestUri = completedUri
                        completedLoad = completedUri to true
                        onSuccessfulPainter?.invoke(completedUri, state.painter)
                        heldPlayerArtwork?.success(artworkDisplayIdentity(completedUri.toString()),
                            latestDisplayIdentity, state.painter, keepCurrent = usePreparedMiniPlayerThumbnail)
                        delivery.deliver(true, onLoadSettled, onLoadSuccess)
                    }
                },
                onError = { state ->
                    val completedUri = state.result.request.extras[ArtworkDisplaySourceUriKey]?.let(Uri::parse)
                    if (completedUri != null && completedUri == effectiveUri &&
                        artworkDisplayIdentity(completedUri.toString()) == latestDisplayIdentity) {
                        successRequestUri = null
                        completedLoad = completedUri to false
                        delivery.deliver(false, onLoadSettled, onLoadSuccess)
                    }
                },
                // Draw one owner while the new request loads. The current painter takes over on success.
                modifier = if (usePreparedMiniPlayerThumbnail || pendingOpeningArtwork != null) {
                    Modifier.fillMaxSize().drawWithContent {}
                } else Modifier.fillMaxSize(),
            )
        }
    }
}

// Owned by the Activity composition, not the player destination. Entering the player can then
// use a complete opaque frame immediately, without decoding/deriving its reflections mid-slide.
private val LocalPreparedPlayerArtwork = staticCompositionLocalOf<PlayerArtworkPreparation?> { null }

private class PlayerArtworkPreparation(
    val state: State<PreparedPlayerArtworkLoad>,
    val retry: () -> Unit,
)

@Composable
internal fun ProvidePreparedPlayerArtwork(uri: Uri?, imageLoader: ImageLoader? = null,
    derivationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    previewCache: PlayerBackgroundPreviewCache? = null,
    analysisCacheFactory: (() -> PlayerArtworkAnalysisCache)? = null, content: @Composable () -> Unit) {
    var retryGeneration by remember(uri) { mutableStateOf(0) }
    val miniSidePx = with(LocalDensity.current) { MiniPlayerMaxArtworkSizeDp.dp.roundToPx() }.coerceAtLeast(1)
    val state = rememberPreparedPlayerArtwork(uri, retryGeneration, imageLoader, derivationDispatcher, previewCache,
        analysisCacheFactory, miniSidePx)
    val preparation = remember(state, uri) { PlayerArtworkPreparation(state) { retryGeneration++ } }
    CompositionLocalProvider(LocalPreparedPlayerArtwork provides preparation, content = content)
}

@Composable
private fun preparedPlayerArtwork(uri: Uri?): PreparedPlayerArtwork? =
    LocalPreparedPlayerArtwork.current?.state?.value?.takeIf { it.uri == uri }?.artwork

/** Current-song pixels remain available while NavHost disposes and recreates the GPU stage. */
@Composable
internal fun preparedPlayerArtworkBitmap(uri: Uri?): Bitmap? = preparedPlayerArtwork(uri)?.bitmap

@Composable
internal fun preparedPlayerArtworkLoadSettled(uri: Uri?, requireComplete: Boolean = false): Boolean = uri == null ||
    LocalPreparedPlayerArtwork.current?.state?.value?.takeIf { it.uri == uri }?.let { state ->
        state.failed || state.artwork?.let { !requireComplete || it.resourceStage.hasCompleteFrame } == true
    } == true

/** Root can defer its first Home reveal until this exact current-song lyrics texture exists. */
@Composable
internal fun preparedPlayerBackgroundReady(uri: Uri?): Boolean = uri == null ||
    LocalPreparedPlayerArtwork.current?.state?.value?.takeIf { it.uri == uri }?.let {
        it.failed || it.backgroundPreview != null || it.artwork?.derived?.background != null
    } == true

/** Sharp-image edge treatment shares the same already-derived resources as the original player. */
@Composable
internal fun preparedPlayerCoverPixels(uri: Uri?): PlayerCoverPixels? {
    val artwork = preparedPlayerArtwork(uri)
    return remember(artwork) {
        artwork?.let { prepared ->
            val edges = prepared.derived.edges
            PlayerCoverPixels(prepared.bitmap, edges?.topTransition, edges?.bottomTransition,
                edges?.topEdgeFeather ?: 0f, edges?.bottomEdgeFeather ?: 0f, prepared.fullyOpaque,
                edges?.top, edges?.bottom)
        }
    }
}

private data class PreparedPlayerArtworkLoad(
    val uri: Uri?,
    val decodeSidePx: Int,
    val artwork: PreparedPlayerArtwork? = null,
    val failed: Boolean = false,
    val backgroundPreview: Bitmap? = null,
    val settled: Boolean = false,
)

private enum class PlayerArtworkStage {
    BACKGROUND_PREVIEW, CACHED_SHARP, DECODED_SHARP, CACHED_COMPLETE, COMPLETE;

    val hasCompleteFrame: Boolean get() = this >= CACHED_COMPLETE
}

private data class PreparedPlayerArtwork(
    val bitmap: Bitmap,
    val derived: ArtworkDerivedBitmaps,
    val fullyOpaque: Boolean,
    val readabilityRisk: Float,
    val resourceStage: PlayerArtworkStage = PlayerArtworkStage.COMPLETE,
    val miniThumbnail: Bitmap? = null,
) {
    fun asLayer(key: String, alignment: Alignment, sourceUri: String?): LoadedArtwork {
        val painters = derived.asPainters()
        return LoadedArtwork(
            key = key,
            sourceUri = sourceUri,
            painter = BitmapPainter(bitmap.asImageBitmap()),
            backgroundPainter = painters.background,
            topExtensionPainter = painters.topExtension,
            bottomExtensionPainter = painters.bottomExtension,
            topTransitionPainter = painters.topTransition,
            bottomTransitionPainter = painters.bottomTransition,
            topEdgeFeather = painters.topEdgeFeather,
            bottomEdgeFeather = painters.bottomEdgeFeather,
            alignment = alignment,
            readabilityRisk = readabilityRisk,
            resourceStage = resourceStage,
        )
    }
}

@Composable
private fun playerArtworkDecodeSidePx(): Int {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    return with(density) { configuration.screenWidthDp.dp.roundToPx() }.coerceAtLeast(1)
}

@Composable
private fun rememberPreparedPlayerArtwork(uri: Uri?, retryGeneration: Int = 0,
    imageLoader: ImageLoader? = null, derivationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    previewCache: PlayerBackgroundPreviewCache? = null,
    analysisCacheFactory: (() -> PlayerArtworkAnalysisCache)? = null,
    miniSidePx: Int = 0): State<PreparedPlayerArtworkLoad> {
    val context = LocalContext.current.applicationContext
    val decodeSidePx = playerArtworkDecodeSidePx()
    val defaultBackgroundCache = remember(context) { PlayerBackgroundPreviewCache(context) }
    val backgroundCache = previewCache ?: defaultBackgroundCache
    return produceState(PreparedPlayerArtworkLoad(uri, decodeSidePx), uri, decodeSidePx, retryGeneration, miniSidePx) {
        // One current clear bitmap, no per-song unbounded cache. A URI/size change cancels the
        // previous preparation, so a late old cover cannot replace the current song's frame.
        value = PreparedPlayerArtworkLoad(uri, decodeSidePx)
        if (uri == null) return@produceState
        // Cached sharp and final decode share analysis only within this URI/size/retry request.
        val analysis = analysisCacheFactory?.invoke() ?: PlayerArtworkAnalysisCache()
        val backgroundPreview = backgroundCache.read(uri)
        if (backgroundPreview != null)
            value = PreparedPlayerArtworkLoad(uri, decodeSidePx, backgroundPreview = backgroundPreview)
        val loader = imageLoader ?: context.imageLoader
        val cachedSharp = withContext(Dispatchers.Default) {
            cachedPlayerArtworkBitmap(loader, uri)?.let(::normalizePlayerCoverBitmap)
        } ?: cachedPlayerArtworkPreview(context, loader, uri)?.let(::normalizePlayerCoverBitmap)
        val cachedDerivedHit = peekDerivedArtworkByIdentity(uri.toString())
        val cachedArtwork = cachedSharp?.let { bitmap ->
            val (coverAnalysis, miniThumbnail) = withContext(Dispatchers.Default) {
                bitmap.prepareToDraw()
                warmArtworkDiffusionFromBitmap(uri, bitmap)
                analysis.analyze(bitmap) to prepareMiniPlayerThumbnail(bitmap, miniSidePx)
            }
            val (opaque, risk) = coverAnalysis
            val instantDerived = cachedDerivedHit?.takeIf { opaque && it.background != null && it.edges != null }
            val initialStage = if (instantDerived != null) PlayerArtworkStage.CACHED_COMPLETE else PlayerArtworkStage.CACHED_SHARP
            val initialDerived = instantDerived ?: ArtworkDerivedBitmaps(backgroundPreview, null)
            PreparedPlayerArtwork(bitmap, initialDerived, opaque, risk,
                resourceStage = initialStage, miniThumbnail = miniThumbnail).also {
                value = PreparedPlayerArtworkLoad(uri, decodeSidePx, it,
                    backgroundPreview = instantDerived?.background ?: backgroundPreview)
            }
        }

        coroutineScope {
            // A real, same-URI cache hit can supply the full opening frame while the larger
            // image loads. Small thumbnails and incomplete pairs remain sharp previews only.
            val cachedFrame = cachedArtwork?.takeIf {
                it.fullyOpaque && minOf(it.bitmap.width, it.bitmap.height) >= 300
            }?.let { artwork ->
                launch {
                    val derived = withContext(derivationDispatcher) {
                        createArtworkDerivedBitmaps(artwork.bitmap, uri.toString())
                    }
                    if (derived.background == null || derived.edges == null) return@launch
                    withContext(Dispatchers.Default) { derived.prepareToDraw() }
                    if (value.artwork?.resourceStage == PlayerArtworkStage.CACHED_SHARP) {
                        value = PreparedPlayerArtworkLoad(uri, decodeSidePx,
                            artwork.copy(derived = derived, resourceStage = PlayerArtworkStage.CACHED_COMPLETE),
                            backgroundPreview = derived.background)
                    }
                }
            }
            val result = loader.execute(
                ImageRequest.Builder(context)
                    .data(ArtworkRequest(uri))
                    .size(decodeSidePx, decodeSidePx)
                    .scale(Scale.FIT)
                    .allowHardware(false)
                    .crossfade(false)
                    .build(),
            )
            val rawBitmap = (result as? SuccessResult)?.image?.asDrawable(context.resources)?.let { drawable ->
                (drawable as? BitmapDrawable)?.bitmap ?: runCatching { drawable.toBitmap() }.getOrNull()
            }
            val bitmap = rawBitmap?.let { withContext(Dispatchers.Default) { normalizePlayerCoverBitmap(it) } }
            if (bitmap == null) {
                cachedFrame?.join()
                value = value.copy(failed = value.artwork?.resourceStage?.hasCompleteFrame != true, settled = true)
                return@coroutineScope
            }
            val (coverAnalysis, miniThumbnail) = withContext(Dispatchers.Default) {
                bitmap.prepareToDraw()
                warmArtworkDiffusionFromBitmap(uri, bitmap)
                val analyzed = analysis.analyze(bitmap)
                val thumbnail = if (bitmap === cachedSharp) cachedArtwork?.miniThumbnail
                else prepareMiniPlayerThumbnail(bitmap, miniSidePx)
                analyzed to thumbnail
            }
            val (fullyOpaque, readabilityRisk) = coverAnalysis
            // Decoding a sharper cover cannot discard a complete frame and expose the seam again.
            if (value.artwork?.resourceStage?.hasCompleteFrame != true) {
                cachedFrame?.cancel()
                value = PreparedPlayerArtworkLoad(uri, decodeSidePx,
                    PreparedPlayerArtwork(bitmap, ArtworkDerivedBitmaps(backgroundPreview, null),
                        fullyOpaque, readabilityRisk, resourceStage = PlayerArtworkStage.DECODED_SHARP,
                        miniThumbnail = miniThumbnail),
                    backgroundPreview = backgroundPreview)
            }
            val derived = withContext(derivationDispatcher) { createArtworkDerivedBitmaps(bitmap, uri.toString()) }
            if (derived.background == null || derived.edges == null) {
                cachedFrame?.join()
                if (value.artwork?.resourceStage == PlayerArtworkStage.CACHED_COMPLETE) {
                    value = value.copy(settled = true)
                    return@coroutineScope
                }
            }
            withContext(Dispatchers.Default) { derived.prepareToDraw() }
            cachedFrame?.cancel()
            value = PreparedPlayerArtworkLoad(uri, decodeSidePx,
                PreparedPlayerArtwork(bitmap, derived, fullyOpaque, readabilityRisk, miniThumbnail = miniThumbnail),
                backgroundPreview = derived.background ?: backgroundPreview, settled = true)
            derived.background?.let { backgroundCache.write(uri, it) }
        }
    }
}

/**
 * Portrait or slightly taller-than-wide covers (e.g. 590x600 / 1000x1040) would leave narrow
 * vertical strips on both left and right edges under ContentScale.Fit inside the square player
 * viewport. Center-cropping taller covers to a clean square fills edge-to-edge horizontally
 * while keeping top/bottom mirror extensions derived from the exact visible borders.
 */
private fun normalizePlayerCoverBitmap(source: Bitmap): Bitmap {
    if (source.isRecycled || source.width <= 0 || source.height <= 0) return source
    if (source.width >= source.height) return source
    val side = source.width
    val top = ((source.height - side) * 0.45f).roundToInt().coerceIn(0, source.height - side)
    return try {
        Bitmap.createBitmap(source, 0, top, side, side)
    } catch (_: IllegalArgumentException) {
        source
    } catch (_: OutOfMemoryError) {
        source
    }
}

/** Prepare the square Mini crop from the same real cover, at its maximum laid-out pixel size. */
private fun prepareMiniPlayerThumbnail(source: Bitmap, targetSidePx: Int): Bitmap? {
    if (targetSidePx <= 0 || source.isRecycled || source.config == Bitmap.Config.HARDWARE) return null
    val sourceSide = minOf(source.width, source.height)
    val side = minOf(sourceSide, targetSidePx)
    if (source.width == side && source.height == side) return source
    val wideChannels = source.config == Bitmap.Config.RGBA_F16 ||
        Build.VERSION.SDK_INT >= 33 && source.config == Bitmap.Config.RGBA_1010102
    val config = if (wideChannels) Bitmap.Config.RGBA_F16 else Bitmap.Config.ARGB_8888
    val colorSpace = source.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
    return try {
        val thumbnail = Bitmap.createBitmap(side, side, config, source.hasAlpha(), colorSpace)
        val scale = side.toFloat() / sourceSide
        val x = (side - source.width * scale) / 2f
        val y = (side - source.height * scale) / 2f
        Canvas(thumbnail).drawBitmap(source, null, RectF(x, y, side - x, side - y), Paint(Paint.FILTER_BITMAP_FLAG))
        thumbnail.prepareToDraw()
        thumbnail
    } catch (_: IllegalArgumentException) {
        // An unsupported bitmap format can still follow the existing prepared Image path.
        null
    } catch (_: IllegalStateException) {
        null
    }
}

/** Reuse only this URI's existing Coil pixels; a new full decode still supplies final quality. */
private fun cachedPlayerArtworkBitmap(loader: ImageLoader, uri: Uri): Bitmap? {
    val memory = loader.memoryCache ?: return null
    val urls = buildSet {
        add(uri.toString())
        for (side in listOf(160, 300, 480, 600)) add(artworkRequestPlan(uri.toString(), side).download)
    }
    val bitmap = memory.keys.asSequence().filter { it.key in urls }
        .mapNotNull { (memory[it]?.image as? BitmapImage)?.bitmap }
        .filter { !it.isRecycled && minOf(it.width, it.height) >= 96 }
        .maxByOrNull { it.width.toLong() * it.height } ?: return null
    return if (bitmap.config == Bitmap.Config.HARDWARE)
        bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
}

private suspend fun cachedPlayerArtworkPreview(context: Context, loader: ImageLoader, uri: Uri): Bitmap? {
    if (uri.scheme != "http" && uri.scheme != "https") return null
    val plan = artworkRequestPlan(uri.toString(), PLAYER_ARTWORK_PREVIEW_SIDE_PX)
    val onDisk = withContext(Dispatchers.IO) {
        val cache = loader.diskCache ?: return@withContext false
        runCatching {
            cache.openSnapshot(plan.download)?.use { true }
                ?: (plan.resized && cache.openSnapshot(plan.original)?.use { true } == true)
        }.getOrDefault(false)
    }
    if (!onDisk) return null
    val result = loader.execute(playerArtworkPreviewRequest(context, uri, cacheOnly = true)) as? SuccessResult
    return (result?.image?.asDrawable(context.resources) as? BitmapDrawable)?.bitmap
}

/**
 * 正在播放页专用的全屏沉浸封面。
 *
 * 重模糊背景以 [ContentScale.Crop] 等比铺满，轻模糊过渡层衔接边缘，清晰主封面
 * 始终以 [ContentScale.Fit] 完整显示。三层复用同一个已加载资源，避免重复请求或重复解码。
 */
@Composable
fun ImmersiveArtworkBackground(
    uri: Uri?,
    fallbackSeed: Any = uri ?: 0,
    modifier: Modifier = Modifier,
    focalPoint: ArtworkFocalPoint = ArtworkFocalPoint.Default,
    artworkAreaEndFraction: Float = 0.68f,
    transitionGeometryReady: Boolean = true,
    backgroundOnly: Boolean = false,
    backgroundOnlyProgress: Float = if (backgroundOnly) 1f else 0f,
) {
    val motion = LocalSongMotion.current
    val fallback = remember(fallbackSeed) { artworkFallbackGradient(fallbackSeed) }
    // The full player is entered from already-colored chrome. A seed-generated placeholder
    // may be a completely unrelated red/pink while the larger artwork request is decoding.
    val ambient = LocalCoverAmbient.current
    val opticalAccent = LocalPlaybackLight.current
    val liveOptics = remember(ambient, opticalAccent, fallback.brush) {
        val base = ambient?.let(::coverAmbientBase) ?: Color(.20f, .20f, .20f)
        val background = ambient?.let {
            Brush.verticalGradient(listOf(coverAmbientCenter(it), coverAmbientBase(it)))
        } ?: fallback.brush
        ArtworkFrameOptics(background, base, lerp(base, opticalAccent, .15f))
    }
    val alignment = remember(focalPoint) { focalPoint.toAlignment() }
    val decodeSidePx = playerArtworkDecodeSidePx()
    val requestKey = remember(uri, fallbackSeed, focalPoint, decodeSidePx) {
        val sourceKey = uri?.toString() ?: "fallback:$fallbackSeed"
        "$sourceKey@${focalPoint.x},${focalPoint.y};decode=$decodeSidePx"
    }
    val sharedPreparation = LocalPreparedPlayerArtwork.current
    val preparedState = sharedPreparation?.state ?: rememberPreparedPlayerArtwork(uri)
    val preparation = preparedState.value.takeIf { it.uri == uri && it.decodeSidePx == decodeSidePx }
    LaunchedEffect(requestKey) {
        // A failed prefetch (e.g. temporarily offline) is retried once on a later player entry.
        // Do not key this effect on failure: that would retry indefinitely while offline.
        if (preparation?.failed == true) sharedPreparation?.retry?.invoke()
    }
    val preview = remember(preparation?.backgroundPreview, requestKey, alignment) {
        preparation?.backgroundPreview?.let { bitmap ->
            val painter = BitmapPainter(bitmap.asImageBitmap())
            LoadedArtwork(requestKey, uri?.toString(), painter, painter,
                null, null, null, null, 0f, 0f, alignment, 0f, resourceStage = PlayerArtworkStage.BACKGROUND_PREVIEW)
        }
    }
    val loadedArtwork = remember(preparation?.artwork, preview, requestKey, alignment, backgroundOnly) {
        preparation?.artwork?.asLayer(requestKey, alignment, preparation?.uri?.toString())
            ?.takeIf { !backgroundOnly || it.backgroundPainter != null } ?: preview?.takeIf { backgroundOnly }
    }
    // Initial entry is fully opaque. Crossfade is reserved for an actual artwork change while
    // the player is already visible, keeping the old complete frame underneath the new one.
    var currentArtwork by remember { mutableStateOf(loadedArtwork) }
    var currentKey by remember { mutableStateOf(loadedArtwork?.key) }
    var outgoingArtwork by remember { mutableStateOf<LoadedArtwork?>(null) }
    var displayedOptics by remember { mutableStateOf(liveOptics) }
    var outgoingOptics by remember { mutableStateOf<ArtworkFrameOptics?>(null) }
    val transition = remember { Animatable(1f) }
    val currentOptics = if (currentKey == requestKey || currentKey == null) liveOptics else displayedOptics
    fun artworkProgress(): Float = if (outgoingArtwork == null) 1f else transition.value
    SideEffect {
        // Once a different request arrives, hold the existing frame's own wash and base
        // while both the incoming cover and its matching background finish preparing.
        if (currentKey == requestKey || currentKey == null) displayedOptics = liveOptics
    }

    // A loaded target is not the whole visible frame during a crossfade. Keep both complete
    // painter layers until that fade finishes, then take only the newest pending target.
    // The conflated slot holds at most one extra prepared layer; no flattened bitmap/decode.
    val targets = remember { Channel<ArtworkTransitionTarget>(Channel.CONFLATED) }
    val latestRequestKey by rememberUpdatedState(requestKey)
    val latestOptics by rememberUpdatedState(liveOptics)
    val latestMotion by rememberUpdatedState(motion)
    DisposableEffect(targets) { onDispose { targets.close() } }
    LaunchedEffect(uri, loadedArtwork, requestKey, preparation?.failed, preparation?.settled) {
        // Loading also replaces the slot so a prepared older request cannot be adopted while
        // the latest URI is still decoding. Null and failed loads are explicit fallback targets.
        targets.trySend(ArtworkTransitionTarget(
            requestKey = requestKey,
            artwork = loadedArtwork,
            isFallback = uri == null || preparation?.failed == true,
            frameSettled = preparation?.settled == true,
        ))
    }
    LaunchedEffect(targets) {
        // Only this owner mutates the fade. A new URI never cancels an in-flight animation and
        // promotes its partially visible incoming layer to an opaque outgoing frame.
        for (target in targets) {
            if (target.requestKey != latestRequestKey) continue
            val loaded = target.artwork
            // Same cover, better resources: retain its visible sharp pixels and current fade.
            // Treating completion as a new song would briefly dim or crossfade the clear cover.
            if (loaded != null && loaded.key == currentKey && loaded.key == latestRequestKey &&
                currentArtwork?.let { loaded.resourceStage.ordinal > it.resourceStage.ordinal } == true) {
                currentArtwork = loaded
                continue
            }
            if (loaded == null) {
                if (!target.isFallback || (currentKey == target.requestKey && currentArtwork == null)) {
                    continue
                }
            } else if (!shouldAdoptLoadedArtwork(
                    loaded.key, latestRequestKey, currentKey, currentArtwork != null,
                    frameSettled = target.frameSettled,
                    completePreviewReady = loaded.resourceStage == PlayerArtworkStage.CACHED_COMPLETE,
                )) {
                continue
            }
            val previous = currentArtwork
            // Without an outgoing owner the current frame stays opaque even while this
            // animation clock is prepared for the next two-layer handoff.
            transition.snapTo(if (previous == null) 1f else 0f)
            outgoingOptics = displayedOptics.takeIf { previous != null }
            outgoingArtwork = previous
            currentArtwork = loaded
            currentKey = target.requestKey
            displayedOptics = latestOptics
            if (previous != null) {
                coroutineScope {
                    val complete = CompletableDeferred<Unit>()
                    // Retiming only owns this fade, never the prepared-target actor. Cancelling
                    // the actor could leave a partial cover or lose the newest conflated target.
                    val policy = launch {
                        snapshotFlow { latestMotion }.collectLatest { currentMotion ->
                            transition.animateTo(1f, currentMotion.color())
                            complete.complete(Unit)
                        }
                    }
                    try {
                        complete.await()
                    } finally {
                        policy.cancel()
                    }
                }
            }
            outgoingArtwork = null
            outgoingOptics = null
        }
    }

    BoxWithConstraints(
        modifier = modifier.semantics {
            this[RenderedArtworkIdentityKey] = RenderedArtworkIdentity(
                requestedUri = uri?.toString(),
                currentArtworkKey = currentArtwork?.key,
                currentArtworkUri = currentArtwork?.sourceUri,
                outgoingArtworkKey = outgoingArtwork?.key,
                progress = artworkProgress(),
            )
        },
    ) {
        val artworkLayout = remember(maxWidth, maxHeight, artworkAreaEndFraction) {
            calculateSquareArtworkLayout(
                screenWidth = maxWidth.value,
                screenHeight = maxHeight.value,
                artworkAreaEndFraction = artworkAreaEndFraction,
            )
        }
        val artworkProgress = artworkProgress()
        val safeBackgroundProgress = backgroundOnlyProgress.coerceIn(0f, 1f)
        val visibleReadabilityRisk = blendArtworkReadabilityRisk(
            outgoingArtwork?.readabilityRisk, currentArtwork?.readabilityRisk, artworkProgress,
        )
        // Protection belongs to the information/controls while visible, not the full queue backdrop.
        val washRisk = if (safeBackgroundProgress.isFinite()) {
            visibleReadabilityRisk * (1f - safeBackgroundProgress)
        } else 0f
        val visibleWashBase = outgoingOptics?.let { lerp(it.washBase, currentOptics.washBase, artworkProgress) }
            ?: currentOptics.washBase
        val visibleWashAccent = outgoingOptics?.let { lerp(it.washAccent, currentOptics.washAccent, artworkProgress) }
            ?: currentOptics.washAccent
        val bottomGradientColors = remember(
            visibleWashBase,
            visibleWashAccent,
            artworkLayout,
            maxHeight,
            safeBackgroundProgress,
            washRisk,
        ) {
            blendArtworkBottomGradientStops(
                artworkStops = calculateArtworkBottomGradientStops(
                    layout = artworkLayout,
                    screenHeight = maxHeight.value,
                ),
                backgroundStops = backgroundOnlyBottomGradientStops(),
                progress = safeBackgroundProgress,
            ).map { stop ->
                // Dark covers keep the existing translucent film. Bright prepared covers gain
                // only a lower information/control wash using the same actual ambient base.
                stop.position to lerp(visibleWashAccent, visibleWashBase, washRisk)
                    .copy(alpha = artworkControlWashAlpha(stop.blackAlpha, washRisk))
            }.toTypedArray()
        }
        val coverPresentation = LocalPlayerCoverPresentation.current
        val density = LocalDensity.current
        val clearSourceSize = currentArtwork?.painter?.intrinsicSize
        val clearFit = clearSourceSize?.let { source ->
            calculateAspectFitDimensions(source.width, source.height, artworkLayout.mainSize, artworkLayout.mainSize)
        }
        val target = clearFit?.takeIf { it.width > 0f && it.height > 0f }?.let { fitted ->
            with(density) {
                val hostWidth = maxWidth.roundToPx()
                val mainContainer = playerCoverSquareContainer(hostWidth,
                    artworkLayout.mainTop.dp.roundToPx(), artworkLayout.mainSize.dp.roundToPx())
                val clearPaint = mainContainer?.let { playerCoverFitPaintBounds(it,
                    clearSourceSize!!.width, clearSourceSize.height) }
                val visibleTop = artworkLayout.mainTop + (artworkLayout.mainSize - fitted.height) * .5f
                fun edgePaint(painter: Painter?, topEdge: Boolean): CoverRect? {
                    val intrinsic = painter?.intrinsicSize ?: return null
                    if (intrinsic.width <= 0f || intrinsic.height <= 0f) return null
                    val height = fitted.width * intrinsic.height / intrinsic.width
                    val widthPx = fitted.width.dp.roundToPx()
                    val heightPx = height.dp.roundToPx()
                    val leftPx = ((hostWidth - widthPx) * .5f).roundToInt()
                    val topPx = (if (topEdge) visibleTop else visibleTop + fitted.height - height).dp.roundToPx()
                    return playerCoverFitPaintBounds(CoverRect(leftPx.toFloat(), topPx.toFloat(),
                        (leftPx + widthPx).toFloat(), (topPx + heightPx).toFloat()), intrinsic.width, intrinsic.height)
                }
                fun extensionPaint(painter: Painter?, topEdge: Boolean): CoverRect? {
                    val intrinsic = painter?.intrinsicSize ?: return null
                    if (intrinsic.width <= 0f || intrinsic.height <= 0f) return null
                    val requestedHeight = fitted.width * intrinsic.height / intrinsic.width
                    val widthPx = fitted.width.dp.roundToPx()
                    val heightPx = minOf(requestedHeight, maxHeight.value).dp.roundToPx()
                    val leftPx = ((hostWidth - widthPx) * .5f).roundToInt()
                    val topPx = (if (topEdge) visibleTop - requestedHeight else visibleTop + fitted.height).dp.roundToPx()
                    return playerCoverFitPaintBounds(CoverRect(leftPx.toFloat(), topPx.toFloat(),
                        (leftPx + widthPx).toFloat(), (topPx + heightPx).toFloat()), intrinsic.width, intrinsic.height)
                }
                if (mainContainer != null && clearPaint != null) PlayerCoverTarget(
                    bounds = clearPaint,
                    container = mainContainer,
                    hostSize = Size(hostWidth.toFloat(), maxHeight.roundToPx().toFloat()),
                    tint = bottomGradientColors.map { (position, color) -> PlayerCoverTintStop(position, color) },
                    topTransitionBounds = edgePaint(currentArtwork?.topTransitionPainter, true),
                    bottomTransitionBounds = edgePaint(currentArtwork?.bottomTransitionPainter, false),
                    topExtensionBounds = extensionPaint(currentArtwork?.topExtensionPainter, true),
                    bottomExtensionBounds = extensionPaint(currentArtwork?.bottomExtensionPainter, false),
                    controlsTop = artworkAreaEndFraction * maxHeight.roundToPx(),
                ) else null
            }
        }
        // Read fade ownership in composition so completion/outgoing release recomposes this
        // synchronous target report even when URI/currentKey stays unchanged (e.g. A->B->A).
        val stableArtworkTarget = currentArtwork?.key == requestKey &&
            outgoingArtwork == null && artworkProgress == 1f
        val reportedEndpoint = remember(coverPresentation?.transition) { derivedStateOf {
            val p = coverPresentation?.progress?.invoke() ?: 0f
            when { p <= .001f -> 0f; p >= .999f -> 1f; else -> .5f }
        } }.value
        SideEffect {
            if (transitionGeometryReady) coverPresentation?.transition?.reportTarget(uri?.toString(),
                !backgroundOnly && safeBackgroundProgress <= .001f && stableArtworkTarget, target,
                reportedEndpoint)
        }
        val hideSharp = coverPresentation?.wholePageScaled != true && coverPresentation?.artworkOnlyScaled != true &&
            coverPresentation?.hidesSharp(uri?.toString()) == true
        val screenWidth = maxWidth
        val screenHeight = maxHeight
        val systemCorners = rememberSystemScreenCorners()
        val revealPath = remember { Path() }

        Box(Modifier.fillMaxSize().graphicsLayer {
            val pose = coverPresentation?.takeIf { it.artworkOnlyScaled }?.pagePose()
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = pose?.scale ?: 1f
            scaleY = pose?.scale ?: 1f
            translationX = pose?.translation?.x ?: 0f
            translationY = pose?.translation?.y ?: 0f
        }.drawWithContent {
            val reveal = coverPresentation?.artworkRevealBounds()
            val pose = coverPresentation?.pagePose()
            // Full already has the native system outline on its host. Do not apply a
            // second antialiased outline there or alter its original endpoint pixels.
            if (reveal != null && pose != null && coverPresentation.progress() < 1f) {
                val nativeSize = coverPresentation.renderTarget()?.hostSize ?: size
                val corners = playerSharedArtworkRevealCorners(systemCorners, nativeSize, reveal.size, this,
                    sourceCornerDp = coverPresentation.transition.source.artworkCornerDp,
                    pageScale = pose.scale, progress = coverPresentation.progress())
                val outline = corners.createOutline(reveal.size, layoutDirection, this)
                if (outline is Outline.Rounded) {
                    revealPath.reset()
                    val rounded = outline.roundRect
                    revealPath.addRoundRect(androidx.compose.ui.geometry.RoundRect(
                        reveal.left, reveal.top, reveal.right, reveal.bottom,
                        rounded.topLeftCornerRadius, rounded.topRightCornerRadius,
                        rounded.bottomRightCornerRadius, rounded.bottomLeftCornerRadius))
                    clipPath(revealPath) { this@drawWithContent.drawContent() }
                } else clipRect(reveal.left, reveal.top, reveal.right, reveal.bottom) { this@drawWithContent.drawContent() }
            }
            else drawContent()
        }) {

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (coverPresentation?.artworkOnlyScaled == true) 1f else coverPresentation?.bodyAlpha() ?: 1f }
            .background(currentOptics.background)) {

        // If entered before preparation finishes (e.g. immediately after changing songs), use
        // the existing cover diffusion instead of exposing a flat coloured placeholder.
        val diffusion = LocalArtworkDiffusion.current
        if (currentArtwork == null && outgoingArtwork == null && uri != null && preview != null) {
            ImmersiveArtworkPainterLayer(preview, uri.toString(), screenWidth, screenHeight, artworkLayout,
                1f, currentOptics.background, 1f, hideSharp = true, edgeReveal = { 1f })
        } else if (currentArtwork == null && outgoingArtwork == null && uri != null && diffusion != null) {
            Image(
                bitmap = diffusion.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = alignment,
                modifier = Modifier.fillMaxSize(),
            )
        }

        outgoingArtwork?.let { artwork ->
            ImmersiveArtworkPainterLayer(
                artwork = artwork,
                coverUri = artwork.sourceUri,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                layout = artworkLayout,
                // Keep the old opaque layer underneath while a new artwork fades over it. This
                // produces a true crossfade without exposing the fallback at the midpoint.
                alpha = if (currentArtwork != null) 1f else 1f - artworkProgress,
                background = outgoingOptics?.background ?: currentOptics.background,
                backgroundOnlyProgress = safeBackgroundProgress,
                hideSharp = hideSharp,
                edgeReveal = { if (coverPresentation?.artworkOnlyScaled == true) coverPresentation.progress() else 1f },
            )
        }
        currentArtwork?.let { artwork ->
            ImmersiveArtworkPainterLayer(
                artwork = artwork,
                coverUri = artwork.sourceUri,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                layout = artworkLayout,
                alpha = artworkProgress,
                background = currentOptics.background,
                backgroundOnlyProgress = safeBackgroundProgress,
                hideSharp = hideSharp,
                edgeReveal = { if (coverPresentation?.artworkOnlyScaled == true) coverPresentation.progress() else 1f },
            )
        }

        }
        // Prepared replacement pixels stay opaque through the page's early fade and are below
        // controls. The existing whole-page optical wash covers the entire assembly once.
        if (coverPresentation?.renderInsideArtwork == true && !coverPresentation.wholePageScaled && !coverPresentation.artworkOnlyScaled)
            PlayerCoverCanvas(coverPresentation, applyTint = false)
        // Late-starting optical wash preserves the clear cover and softens its lower extension.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (coverPresentation?.artworkOnlyScaled == true) 1f else coverPresentation?.bodyAlpha() ?: 1f }
                .background(
                    Brush.verticalGradient(
                        colorStops = bottomGradientColors,
                    ),
                ),
        )
        }
    }
}

private data class ArtworkTransitionTarget(
    val requestKey: String,
    val artwork: LoadedArtwork?,
    val isFallback: Boolean,
    val frameSettled: Boolean,
)

private data class ArtworkFrameOptics(val background: Brush, val washBase: Color, val washAccent: Color)

@Composable
private fun ImmersiveArtworkPainterLayer(
    artwork: LoadedArtwork,
    coverUri: String?,
    screenWidth: Dp,
    screenHeight: Dp,
    layout: SquareArtworkLayout,
    alpha: Float,
    background: Brush,
    backgroundOnlyProgress: Float,
    hideSharp: Boolean,
    edgeReveal: () -> Float = { 1f },
) {
    val alignment = artwork.alignment
    val safeBackgroundProgress = backgroundOnlyProgress.coerceIn(0f, 1f)
    val foregroundAlpha = 1f - safeBackgroundProgress

    val transitionAlphaModifier = if (alpha < 0.999f) {
        Modifier.graphicsLayer { this.alpha = alpha }
    } else {
        Modifier
    }
    // Transparent source pixels must reveal this frame's existing base, not the outgoing
    // cover. Including the base in the alpha group makes completion continuous as well.
    Box(modifier = Modifier.fillMaxSize().then(transitionAlphaModifier).background(background)) {
        val backgroundPainter = artwork.backgroundPainter ?: artwork.painter
        val backgroundBlurModifier = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && artwork.backgroundPainter == null
        ) {
            Modifier.blur(32.dp)
        } else {
            Modifier
        }

        // Layer 1: one heavy, slightly enlarged Crop supplies color and texture to the full screen.
        // It is darkened only gently here; the independent player black gradient is drawn later.
        Image(
            painter = backgroundPainter,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = alignment,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1.12f
                    scaleY = 1.12f
                    if (backgroundBlurModifier !== Modifier) {
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                }
                .then(backgroundBlurModifier),
        )
        val artworkAreaFraction = (layout.artworkAreaEnd / screenHeight.value.coerceAtLeast(1f))
            .coerceIn(0.01f, 0.98f)
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.00f to Color.Black.copy(
                            alpha = interpolateArtworkAlpha(
                                artworkAlpha = 0.02f,
                                backgroundAlpha = 0.04f,
                                progress = safeBackgroundProgress,
                            ),
                        ),
                        (artworkAreaFraction * 0.55f) to Color.Black.copy(
                            alpha = interpolateArtworkAlpha(
                                artworkAlpha = 0.03f,
                                backgroundAlpha = 0.08f,
                                progress = safeBackgroundProgress,
                            ),
                        ),
                        artworkAreaFraction to Color.Black.copy(
                            alpha = interpolateArtworkAlpha(
                                artworkAlpha = 0.08f,
                                backgroundAlpha = 0.16f,
                                progress = safeBackgroundProgress,
                            ),
                        ),
                        1.00f to Color.Black.copy(
                            alpha = interpolateArtworkAlpha(
                                artworkAlpha = 0.22f,
                                backgroundAlpha = 0.32f,
                                progress = safeBackgroundProgress,
                            ),
                        ),
                    ),
                ),
        )

        if (foregroundAlpha <= 0.001f) return@Box
        // The blurred seam bands overlap the sharp cover. Fade their composite once so the
        // overlap cannot stay more opaque than the adjacent mirrored pixels mid-transition.
        ImmersiveArtworkForeground(
            artwork = artwork,
            coverUri = coverUri,
            screenWidth = screenWidth,
            layout = layout,
            hideSharp = hideSharp,
            edgeReveal = edgeReveal,
            modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = foregroundAlpha },
        )
    }
}

@Composable
private fun ImmersiveArtworkForeground(
    artwork: LoadedArtwork,
    coverUri: String?,
    screenWidth: Dp,
    layout: SquareArtworkLayout,
    hideSharp: Boolean,
    edgeReveal: () -> Float,
    modifier: Modifier,
) {
    val painter = artwork.painter
    val coverPresentation = LocalPlayerCoverPresentation.current?.takeIf {
        it.artworkOnlyScaled && coverUri != null && coverUri == it.uri
    }
    val mainSize = layout.mainSize.dp
    val mainTop = layout.mainTop.dp
    Box(modifier) {
        // Layer 2: only narrow top/bottom edge bands are mirrored once. Each strip carries a
        // distance-based blur/alpha ramp, so it dissolves into Layer 1 without repeating the cover.
        val sourceSize = painter.intrinsicSize
        val rawFitted = calculateAspectFitDimensions(
            sourceWidth = sourceSize.width,
            sourceHeight = sourceSize.height,
            containerWidth = mainSize.value,
            containerHeight = mainSize.value,
        )
        // Portrait covers or sub-pixel rounding must never leave narrow side strips on the player.
        val isPortraitSource = sourceSize.width > 0f && sourceSize.height > 0f && sourceSize.width < sourceSize.height
        val fittedSource = if (isPortraitSource || rawFitted.width >= mainSize.value - 2f) {
            rawFitted.copy(
                width = mainSize.value,
                height = if (isPortraitSource) mainSize.value else rawFitted.height,
            )
        } else rawFitted
        val sharpContentScale = if (isPortraitSource) ContentScale.Crop else ContentScale.Fit
        val visibleArtworkTop = mainTop.value + (mainSize.value - fittedSource.height) / 2f
        val clearContainer = with(LocalDensity.current) {
            playerCoverSquareContainer(screenWidth.roundToPx(), mainTop.roundToPx(), mainSize.roundToPx())
        }
        val clearBounds = clearContainer?.let {
            playerCoverFitPaintBounds(it, sourceSize.width, sourceSize.height)
        } ?: CoverRect.Zero
        val sharpVisibility = Modifier.graphicsLayer { this.alpha = if (hideSharp) 0f else 1f }
        // The native bottom reflection follows the live crop edge. The prepared painter,
        // its size, opacity and Full endpoint remain the original ones.
        val bottomSharpVisibility = Modifier.graphicsLayer {
            this.alpha = if (hideSharp) 0f else 1f
            translationY = (coverPresentation?.artworkCropBounds()?.bottom ?: clearBounds.bottom) - clearBounds.bottom
        }
        val frameFeather = remember(artwork.topEdgeFeather, artwork.bottomEdgeFeather) {
            if (artwork.topEdgeFeather > .01f || artwork.bottomEdgeFeather > .01f) Brush.verticalGradient(
                0.000f to Color.White.copy(alpha = 1f - artwork.topEdgeFeather * .96f),
                0.018f to Color.White.copy(alpha = 1f - artwork.topEdgeFeather * .45f),
                0.040f to Color.White,
                0.950f to Color.White,
                0.980f to Color.White.copy(alpha = 1f - artwork.bottomEdgeFeather * .45f),
                1.000f to Color.White.copy(alpha = 1f - artwork.bottomEdgeFeather * .96f),
            ) else null
        }
        val cropLayerPaint = remember { androidx.compose.ui.graphics.Paint() }
        val cropPaintModifier = if (coverPresentation != null && clearContainer != null) {
            Modifier.drawWithContent {
                val p = coverPresentation.progress().coerceIn(0f, 1f)
                if (p >= 1f) {
                    drawContent()
                } else {
                    val crop = coverPresentation.artworkCropBounds()
                    val window = crop?.let { playerCoverCropWindow(it, sourceSize.width, sourceSize.height) }
                    if (crop == null || window == null) {
                        drawContent()
                    } else {
                        val local = crop.translate(-clearContainer.topLeft)
                        val imageScale = local.width / window.width
                        val feather = if (frameFeather != null) playerArtworkFeatherPose(local,
                            clearBounds.translate(-clearContainer.topLeft), size, p) else null
                        // A wide cover's square Crop can extend beyond the original square
                        // Image's Fit letterbox. Bound only the required feather layer by the
                        // actual crop, rather than clipping it to that Image node's old size.
                        val masksCrop = feather?.let { it.top != null || it.bottom != null } == true
                        if (masksCrop) drawIntoCanvas { it.saveLayer(local, cropLayerPaint) }
                        clipRect(local.left, local.top, local.right, local.bottom) {
                            withTransform({
                                translate(local.left - window.left * imageScale, local.top - window.top * imageScale)
                                scale(imageScale, imageScale, pivot = Offset.Zero)
                            }) {
                                with(painter) { draw(Size(sourceSize.width, sourceSize.height)) }
                            }
                            if (masksCrop) {
                                for (band in listOfNotNull(feather!!.top, feather.bottom)) {
                                    val bounds = band.bounds
                                    clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
                                        withTransform({
                                            translate(0f, band.translationY)
                                            scale(1f, band.scaleY, pivot = Offset.Zero)
                                        }) { drawRect(frameFeather!!, blendMode = BlendMode.DstIn) }
                                    }
                                }
                            }
                        }
                        if (masksCrop) drawIntoCanvas { it.restore() }
                    }
                }
            }
        } else Modifier
        // The first mirrored row and the final MainArtwork row share the same source edge. Keeping
        // them exactly adjacent avoids both a duplicated band and a colour jump at the boundary.
        val extensionOverlap = 0f
        artwork.topExtensionPainter?.let { extensionPainter ->
            val intrinsic = extensionPainter.intrinsicSize
            val extensionHeight = if (intrinsic.width > 0f && intrinsic.height > 0f) {
                fittedSource.width * intrinsic.height / intrinsic.width
            } else {
                0f
            }
            Image(
                painter = extensionPainter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = (visibleArtworkTop - extensionHeight + extensionOverlap).dp)
                    .width(fittedSource.width.dp)
                    .height(extensionHeight.dp)
                    .then(sharpVisibility),
            )
        }
        artwork.bottomExtensionPainter?.let { extensionPainter ->
            val intrinsic = extensionPainter.intrinsicSize
            val extensionHeight = if (intrinsic.width > 0f && intrinsic.height > 0f) {
                fittedSource.width * intrinsic.height / intrinsic.width
            } else {
                0f
            }
            Image(
                painter = extensionPainter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(
                        y = (
                            visibleArtworkTop + fittedSource.height - extensionOverlap
                        ).dp,
                    )
                    .width(fittedSource.width.dp)
                    .height(extensionHeight.dp)
                    .then(bottomSharpVisibility),
            )
        }

        val frameFeatherModifier = if (frameFeather != null) {
            Modifier
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    onDrawWithContent {
                        drawContent()
                        drawRect(frameFeather, blendMode = BlendMode.DstIn)
                    }
                }
        } else {
            Modifier
        }

        // Layer 3: complete Fit artwork. Normal covers remain fully opaque. Only a detected baked-in
        // high-contrast frame gets a narrow alpha feather so it cannot masquerade as a layout seam.
        Image(
            painter = painter,
            contentDescription = null,
            contentScale = sharpContentScale,
            alignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = mainTop)
                .width(mainSize)
                .height(mainSize)
                .then(sharpVisibility)
                .testTag("player_clear_artwork")
                .semantics {
                    this[PlayerCoverSharpHiddenKey] = hideSharp
                    this[PlayerCoverBoundsKey] = coverPresentation?.artworkCropBounds() ?: clearBounds
                    coverUri?.let { this[PlayerCoverUriKey] = it }
                }
                .then(cropPaintModifier)
                .then(frameFeatherModifier),
        )

        // The inner edge bands are generated together with their mirrored extensions. They begin
        // completely clear on the artwork side and reach the exact same "near" blur at the shared
        // boundary, so the mirror inherits the foreground blur instead of starting a new effect.
        artwork.topTransitionPainter?.let { transitionPainter ->
            val intrinsic = transitionPainter.intrinsicSize
            val transitionHeight = if (intrinsic.width > 0f && intrinsic.height > 0f) {
                fittedSource.width * intrinsic.height / intrinsic.width
            } else {
                0f
            }
            Image(
                painter = transitionPainter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(y = visibleArtworkTop.dp)
                    .width(fittedSource.width.dp)
                    .height(transitionHeight.dp)
                    .drawWithContent {
                        val p = edgeReveal().coerceIn(0f, 1f)
                        if (p >= 1f) drawContent() else if (p > 0f)
                            clipRect(bottom = size.height * p) { this@drawWithContent.drawContent() }
                    }
                    .then(sharpVisibility),
            )
        }
        artwork.bottomTransitionPainter?.let { transitionPainter ->
            val intrinsic = transitionPainter.intrinsicSize
            val transitionHeight = if (intrinsic.width > 0f && intrinsic.height > 0f) {
                fittedSource.width * intrinsic.height / intrinsic.width
            } else {
                0f
            }
            Image(
                painter = transitionPainter,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                alignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(
                        y = (
                            visibleArtworkTop + fittedSource.height - transitionHeight
                        ).dp,
                    )
                    .width(fittedSource.width.dp)
                    .height(transitionHeight.dp)
                    .drawWithContent {
                        val p = edgeReveal().coerceIn(0f, 1f)
                        if (p >= 1f) drawContent() else if (p > 0f)
                            clipRect(top = size.height * (1f - p)) { this@drawWithContent.drawContent() }
                    }
                    .then(bottomSharpVisibility),
            )
        }
    }
}

@Immutable
internal data class SquareArtworkLayout(
    val artworkAreaEnd: Float,
    val mainTop: Float,
    val mainSize: Float,
    val topExtension: Float,
    val bottomExtension: Float,
)

/**
 * Calculates the square artwork inside the real area above SongInformationRow.
 * Extension space is sacrificed before the complete square on compact screens.
 */
internal fun calculateSquareArtworkLayout(
    screenWidth: Float,
    screenHeight: Float,
    artworkAreaEndFraction: Float,
): SquareArtworkLayout {
    val safeWidth = screenWidth.takeIf { it.isFinite() && it > 0f } ?: 0f
    val safeHeight = screenHeight.takeIf { it.isFinite() && it > 0f } ?: 0f
    if (safeWidth == 0f || safeHeight == 0f) {
        return SquareArtworkLayout(0f, 0f, 0f, 0f, 0f)
    }
    val safeFraction = artworkAreaEndFraction
        .takeIf { it.isFinite() }
        ?.coerceIn(0f, 1f)
        ?: 0.68f
    val artworkAreaEnd = safeHeight * safeFraction
    val mainSize = minOf(safeWidth, artworkAreaEnd)
    val extensionSpace = (artworkAreaEnd - mainSize).coerceAtLeast(0f)
    val topExtension = minOf(
        artworkAreaEnd * 0.11f,
        extensionSpace * 0.42f,
    )
    return SquareArtworkLayout(
        artworkAreaEnd = artworkAreaEnd,
        mainTop = topExtension,
        mainSize = mainSize,
        topExtension = topExtension,
        bottomExtension = extensionSpace - topExtension,
    )
}

@Immutable
internal data class ArtworkBottomGradientStop(
    val position: Float,
    val blackAlpha: Float,
)

private fun backgroundOnlyBottomGradientStops(): List<ArtworkBottomGradientStop> = listOf(
    ArtworkBottomGradientStop(0.00f, 0.26f),
    ArtworkBottomGradientStop(0.45f, 0.34f),
    ArtworkBottomGradientStop(0.68f, 0.56f),
    ArtworkBottomGradientStop(0.80f, 0.84f),
    ArtworkBottomGradientStop(1.00f, 0.96f),
)

internal fun blendArtworkBottomGradientStops(
    artworkStops: List<ArtworkBottomGradientStop>,
    backgroundStops: List<ArtworkBottomGradientStop>,
    progress: Float,
): List<ArtworkBottomGradientStop> {
    if (artworkStops.isEmpty()) return backgroundStops
    if (backgroundStops.isEmpty()) return artworkStops
    val safeProgress = progress.coerceIn(0f, 1f)
    val sortedArtworkStops = artworkStops.sortedBy(ArtworkBottomGradientStop::position)
    val sortedBackgroundStops = backgroundStops.sortedBy(ArtworkBottomGradientStop::position)
    val positions = (sortedArtworkStops.asSequence() + sortedBackgroundStops.asSequence())
        .map { it.position.coerceIn(0f, 1f) }
        .distinct()
        .sorted()
        .toList()
    return positions.map { position ->
        ArtworkBottomGradientStop(
            position = position,
            blackAlpha = interpolateArtworkAlpha(
                artworkAlpha = sampleArtworkGradientAlpha(sortedArtworkStops, position),
                backgroundAlpha = sampleArtworkGradientAlpha(sortedBackgroundStops, position),
                progress = safeProgress,
            ),
        )
    }
}

private fun sampleArtworkGradientAlpha(
    sortedStops: List<ArtworkBottomGradientStop>,
    position: Float,
): Float {
    if (sortedStops.isEmpty()) return 0f
    val safePosition = position.coerceIn(0f, 1f)
    if (safePosition <= sortedStops.first().position) return sortedStops.first().blackAlpha
    if (safePosition >= sortedStops.last().position) return sortedStops.last().blackAlpha
    val rightIndex = sortedStops.indexOfFirst { it.position >= safePosition }
        .coerceAtLeast(1)
    val left = sortedStops[rightIndex - 1]
    val right = sortedStops[rightIndex]
    val span = (right.position - left.position).coerceAtLeast(0.0001f)
    val localProgress = ((safePosition - left.position) / span).coerceIn(0f, 1f)
    return interpolateArtworkAlpha(left.blackAlpha, right.blackAlpha, localProgress)
}

private fun interpolateArtworkAlpha(
    artworkAlpha: Float,
    backgroundAlpha: Float,
    progress: Float,
): Float = (
    artworkAlpha + (backgroundAlpha - artworkAlpha) * progress.coerceIn(0f, 1f)
    ).coerceIn(0f, 1f)

/** Builds an upper-clear/lower-heavy black fade from measured artwork and player boundaries. */
internal fun calculateArtworkBottomGradientStops(
    layout: SquareArtworkLayout,
    screenHeight: Float,
): List<ArtworkBottomGradientStop> {
    if (!screenHeight.isFinite() || screenHeight <= 0f) {
        return listOf(
            ArtworkBottomGradientStop(0f, 0f),
            ArtworkBottomGradientStop(1f, 1f),
        )
    }
    fun fraction(y: Float): Float = (y / screenHeight).coerceIn(0f, 1f)
    val mainEnd = layout.mainTop + layout.mainSize
    val extensionMid = mainEnd + (layout.artworkAreaEnd - mainEnd).coerceAtLeast(0f) * 0.55f
    val informationStart = fraction(layout.artworkAreaEnd)
    val raw = listOf(
        ArtworkBottomGradientStop(0f, 0f),
        ArtworkBottomGradientStop(fraction(layout.mainTop + layout.mainSize * 0.68f), 0f),
        ArtworkBottomGradientStop(fraction(layout.mainTop + layout.mainSize * 0.86f), 0.04f),
        ArtworkBottomGradientStop(fraction(mainEnd), 0.07f),
        ArtworkBottomGradientStop(fraction(extensionMid), 0.26f),
        ArtworkBottomGradientStop(informationStart, 0.44f),
        ArtworkBottomGradientStop(informationStart + (1f - informationStart) * 0.30f, 0.64f),
        ArtworkBottomGradientStop(informationStart + (1f - informationStart) * 0.55f, 0.84f),
        ArtworkBottomGradientStop(informationStart + (1f - informationStart) * 0.80f, 0.95f),
        ArtworkBottomGradientStop(1f, 1f),
    )
    return buildList {
        raw.forEach { stop ->
            val previous = lastOrNull()
            if (previous != null && stop.position <= previous.position + 0.0001f) {
                this[lastIndex] = ArtworkBottomGradientStop(
                    position = previous.position,
                    blackAlpha = maxOf(previous.blackAlpha, stop.blackAlpha),
                )
            } else {
                add(stop)
            }
        }
    }
}

@Immutable
internal data class AspectFitDimensions(
    val width: Float,
    val height: Float,
)

/** Returns the largest uncropped, non-stretched source rectangle inside the container. */
internal fun calculateAspectFitDimensions(
    sourceWidth: Float,
    sourceHeight: Float,
    containerWidth: Float,
    containerHeight: Float,
): AspectFitDimensions {
    val safeContainerWidth = containerWidth.coerceAtLeast(0f)
    val safeContainerHeight = containerHeight.coerceAtLeast(0f)
    if (safeContainerWidth == 0f || safeContainerHeight == 0f) {
        return AspectFitDimensions(0f, 0f)
    }
    val safeSourceWidth = sourceWidth.takeIf { it.isFinite() && it > 0f } ?: 1f
    val safeSourceHeight = sourceHeight.takeIf { it.isFinite() && it > 0f } ?: 1f
    val scale = minOf(
        safeContainerWidth / safeSourceWidth,
        safeContainerHeight / safeSourceHeight,
    )
    return AspectFitDimensions(
        width = safeSourceWidth * scale,
        height = safeSourceHeight * scale,
    )
}

@Immutable
data class ArtworkFocalPoint(
    val x: Float,
    val y: Float,
) {
    internal fun toAlignment(): Alignment = BiasAlignment(
        horizontalBias = x.coerceIn(0f, 1f) * 2f - 1f,
        verticalBias = y.coerceIn(0f, 1f) * 2f - 1f,
    )

    companion object {
        val Default = ArtworkFocalPoint(0.5f, 0.45f)
        val Center = ArtworkFocalPoint(0.5f, 0.5f)
        val Top = ArtworkFocalPoint(0.5f, 0f)
        val Bottom = ArtworkFocalPoint(0.5f, 1f)
    }
}

/** A failed request owns its key but not a visible frame; a later success must still be accepted. */
internal fun shouldAdoptLoadedArtwork(
    loadedKey: String,
    requestKey: String,
    currentKey: String?,
    hasCurrentArtwork: Boolean,
    frameSettled: Boolean = true,
    completePreviewReady: Boolean = false,
): Boolean = loadedKey == requestKey &&
    (!hasCurrentArtwork || (loadedKey != currentKey && (completePreviewReady || frameSettled)))

private data class LoadedArtwork(
    val key: String,
    val sourceUri: String?,
    val painter: Painter,
    val backgroundPainter: Painter?,
    val topExtensionPainter: Painter?,
    val bottomExtensionPainter: Painter?,
    val topTransitionPainter: Painter?,
    val bottomTransitionPainter: Painter?,
    val topEdgeFeather: Float,
    val bottomEdgeFeather: Float,
    val alignment: Alignment,
    val readabilityRisk: Float,
    val resourceStage: PlayerArtworkStage = PlayerArtworkStage.COMPLETE,
)

private data class ArtworkDerivedPainters(
    val background: Painter?,
    val topExtension: Painter?,
    val bottomExtension: Painter?,
    val topTransition: Painter?,
    val bottomTransition: Painter?,
    val topEdgeFeather: Float,
    val bottomEdgeFeather: Float,
)

private data class ArtworkDerivedBitmaps(
    val background: Bitmap?,
    val edges: EdgeExtensionBitmaps?,
) {
    fun prepareToDraw() {
        background?.prepareToDraw()
        edges?.run {
            top.prepareToDraw()
            bottom.prepareToDraw()
            topTransition.prepareToDraw()
            bottomTransition.prepareToDraw()
        }
    }
    // Each composition owns its Painter wrappers. Only the immutable derived pixels are shared.
    fun asPainters() = ArtworkDerivedPainters(
        background = background?.let { BitmapPainter(it.asImageBitmap()) },
        topExtension = edges?.top?.let { BitmapPainter(it.asImageBitmap()) },
        bottomExtension = edges?.bottom?.let { BitmapPainter(it.asImageBitmap()) },
        topTransition = edges?.topTransition?.let { BitmapPainter(it.asImageBitmap()) },
        bottomTransition = edges?.bottomTransition?.let { BitmapPainter(it.asImageBitmap()) },
        topEdgeFeather = edges?.topEdgeFeather ?: 0f,
        bottomEdgeFeather = edges?.bottomEdgeFeather ?: 0f,
    )
}

// Up to eight sets of 256 px-wide full reflections and 72 px backgrounds (~8.5 MiB)
// so adjacent track switches (prev/current/next) hit memory immediately without recomputing blur.
private val derivedArtworkCache = SuspendingLruCache<ArtworkDerivedCacheKey, ArtworkDerivedBitmaps>(
    capacity = 8,
    maxAgeMs = 15 * 60_000L,
)

private val derivedArtworkByIdentity = SuspendingLruCache<String, ArtworkDerivedBitmaps>(
    capacity = 8,
    maxAgeMs = 15 * 60_000L,
)

private val artworkDiffusionCache = SuspendingLruCache<String, Bitmap>(
    capacity = 12,
    maxAgeMs = 15 * 60_000L,
)

private fun peekDerivedArtworkByIdentity(sourceKey: String): ArtworkDerivedBitmaps? =
    derivedArtworkByIdentity.peek(artworkDisplayIdentity(sourceKey))

private fun peekCachedArtworkDiffusion(uri: Uri?): Bitmap? =
    uri?.let { artworkDiffusionCache.peek(artworkDisplayIdentity(it.toString())) }?.takeUnless { it.isRecycled }

private fun warmArtworkDiffusionFromBitmap(uri: Uri?, source: Bitmap) {
    val identity = uri?.toString()?.let(::artworkDisplayIdentity) ?: return
    if (artworkDiffusionCache.peek(identity)?.let { !it.isRecycled } == true) return
    runCatching {
        createBlurredArtworkBitmap(source, 48, 3, 3).also {
            it.prepareToDraw()
            artworkDiffusionCache.put(identity, it)
        }
    }
}

/**
 * Pre-warms player artwork, mirrored extension strips, blurred background, Home ambient
 * diffusion, and dynamic stage tint for an upcoming or just-tapped track.
 */
internal suspend fun warmPlayerAndSharedArtwork(
    context: Context,
    uri: Uri,
    decodeSidePx: Int,
) = coroutineScope {
    val appContext = context.applicationContext
    val loader = appContext.imageLoader
    val targetSide = decodeSidePx.coerceIn(300, 1440)
    // Start dynamic ambient tint extraction in parallel with cover decode.
    val tintJob = launch(Dispatchers.IO) { runCatching { loadArtworkStageTint(appContext, uri) } }
    val result = runCatching {
        loader.execute(
            ImageRequest.Builder(appContext)
                .data(ArtworkRequest(uri))
                .size(targetSide, targetSide)
                .scale(Scale.FIT)
                .precision(Precision.INEXACT)
                .allowHardware(false)
                .crossfade(false)
                .build(),
        )
    }.getOrNull() as? SuccessResult
    val rawBitmap = result?.image?.asDrawable(appContext.resources)?.let { drawable ->
        (drawable as? BitmapDrawable)?.bitmap ?: runCatching { drawable.toBitmap() }.getOrNull()
    }
    val bitmap = rawBitmap?.let { withContext(Dispatchers.Default) { normalizePlayerCoverBitmap(it) } }
    if (bitmap != null && !bitmap.isRecycled) {
        withContext(Dispatchers.Default) {
            bitmap.prepareToDraw()
            warmArtworkDiffusionFromBitmap(uri, bitmap)
        }
        val derived = createArtworkDerivedBitmaps(bitmap, uri.toString())
        withContext(Dispatchers.Default) { derived.prepareToDraw() }
        derived.background?.let { bg ->
            runCatching { PlayerBackgroundPreviewCache(appContext).write(uri, bg) }
        }
    }
    tintJob.join()
}

private data class EdgeExtensionBitmaps(
    val top: Bitmap,
    val bottom: Bitmap,
    val topTransition: Bitmap,
    val bottomTransition: Bitmap,
    val topEdgeFeather: Float,
    val bottomEdgeFeather: Float,
)

private data class EdgeBlendBitmapPair(
    val extension: Bitmap,
    val transition: Bitmap,
)

private const val EDGE_EXTENSION_INNER_MAX_SIDE = 256
private const val TOP_EDGE_TRANSITION_RATIO = 0.055f
private const val BOTTOM_EDGE_TRANSITION_RATIO = 0.075f
private const val TOP_EDGE_TRANSITION_MAX_PX = 28
private const val BOTTOM_EDGE_TRANSITION_MAX_PX = 38

/**
 * Derives one heavy full-screen texture plus two narrow mirrored edge strips from Coil's single
 * decoded bitmap. They are generated once per artwork, never on playback-position recompositions.
 */
private suspend fun createArtworkDerivedBitmaps(source: Bitmap?, sourceKey: String): ArtworkDerivedBitmaps {
    if (source == null || source.width <= 0 || source.height <= 0) {
        return ArtworkDerivedBitmaps(null, null)
    }
    val bitmaps = withContext(Dispatchers.Default) {
        val identity = artworkDisplayIdentity(sourceKey)
        val key = ArtworkDerivedCacheKey(sourceKey, source.generationId, source.width, source.height)
        derivedArtworkByIdentity.peek(identity)?.let { cached ->
            if (cached.background != null && cached.edges != null) {
                derivedArtworkCache.put(key, cached)
                return@withContext cached
            }
        }
        var partialResult: ArtworkDerivedBitmaps? = null
        derivedArtworkCache.getOrLoad(key) {
            val (edgeExtensions, backgroundBitmap) = coroutineScope {
                val edgesJob = async { runCatching { createEdgeExtensionBitmaps(source) }.getOrNull() }
                val bgJob = async { runCatching { createPlayerBackgroundPreview(source) }.getOrNull() }
                edgesJob.await() to bgJob.await()
            }
            val result = ArtworkDerivedBitmaps(backgroundBitmap, edgeExtensions)
            if (backgroundBitmap != null && edgeExtensions != null) {
                derivedArtworkByIdentity.put(identity, result)
                result
            } else {
                // Preserve the existing fallback and let a later entry retry a failed derivation.
                partialResult = result
                null
            }
        } ?: partialResult ?: ArtworkDerivedBitmaps(null, null)
    }
    return bitmaps
}

/**
 * Mirrors the complete cover at native aspect ratio. Blur grows away from the boundary;
 * the reflection stays opaque so image structure continues behind controls without a flat fade.
 */
private suspend fun createEdgeExtensionBitmaps(source: Bitmap): EdgeExtensionBitmaps = coroutineScope {
    val scale = EDGE_EXTENSION_INNER_MAX_SIDE.toFloat() /
        maxOf(source.width, source.height).coerceAtLeast(1)
    val innerWidth = (source.width * scale).roundToInt().coerceAtLeast(1)
    val innerHeight = (source.height * scale).roundToInt().coerceAtLeast(1)
    val inner = Bitmap.createBitmap(innerWidth, innerHeight, Bitmap.Config.ARGB_8888)
    Canvas(inner).drawBitmap(
        source,
        null,
        Rect(0, 0, innerWidth, innerHeight),
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
    )
    val innerPixels = IntArray(innerWidth * innerHeight)
    inner.getPixels(innerPixels, 0, innerWidth, 0, 0, innerWidth, innerHeight)
    inner.recycle()
    // Preserve real white/black album borders, and reflect the full image at its own scale.
    val topEdgeFeather = 0f
    val bottomEdgeFeather = 0f
    val topHeight = innerHeight * 2
    val bottomHeight = innerHeight * 2
    val topTransitionHeight = (innerHeight * TOP_EDGE_TRANSITION_RATIO)
        .roundToInt()
        .coerceAtLeast(2)
        .coerceAtMost(minOf(TOP_EDGE_TRANSITION_MAX_PX, innerHeight))
    val bottomTransitionHeight = (innerHeight * BOTTOM_EDGE_TRANSITION_RATIO)
        .roundToInt()
        .coerceAtLeast(2)
        .coerceAtMost(minOf(BOTTOM_EDGE_TRANSITION_MAX_PX, innerHeight))
    // Repair only a detected baked-in outer frame. Unlike the old global inset, this clamps the
    // first few edge rows to one interior row and leaves every deeper row at its original index.
    // Faces/text therefore cannot shift, while a one-pixel white/black frame is not mirrored.
    val topRepairDepth = edgeFrameRepairDepth(
        innerHeight = innerHeight,
        strength = topEdgeFeather,
        maxRepairDepth = minOf(topHeight, topTransitionHeight) - 1,
    )
    val bottomRepairDepth = edgeFrameRepairDepth(
        innerHeight = innerHeight,
        strength = bottomEdgeFeather,
        maxRepairDepth = minOf(bottomHeight, bottomTransitionHeight) - 1,
    )
    val topJob = async(Dispatchers.Default) {
        createEdgeBlendBitmaps(
            innerPixels = innerPixels,
            innerWidth = innerWidth,
            innerHeight = innerHeight,
            extensionHeight = topHeight,
            transitionHeight = topTransitionHeight,
            topEdge = true,
            edgeRepairDepth = topRepairDepth,
        )
    }
    val bottomJob = async(Dispatchers.Default) {
        createEdgeBlendBitmaps(
            innerPixels = innerPixels,
            innerWidth = innerWidth,
            innerHeight = innerHeight,
            extensionHeight = bottomHeight,
            transitionHeight = bottomTransitionHeight,
            topEdge = false,
            edgeRepairDepth = bottomRepairDepth,
        )
    }
    val topBlend = topJob.await()
    val bottomBlend = bottomJob.await()
    EdgeExtensionBitmaps(
        top = topBlend.extension,
        bottom = bottomBlend.extension,
        topTransition = topBlend.transition,
        bottomTransition = bottomBlend.transition,
        topEdgeFeather = topEdgeFeather,
        bottomEdgeFeather = bottomEdgeFeather,
    )
}

private fun edgeFrameRepairDepth(
    innerHeight: Int,
    strength: Float,
    maxRepairDepth: Int,
): Int {
    if (strength < 0.15f || maxRepairDepth <= 0) return 0
    return (innerHeight * (0.004f + strength * 0.012f))
        .roundToInt()
        .coerceAtLeast(1)
        .coerceAtMost(minOf((innerHeight - 1).coerceAtLeast(0), maxRepairDepth))
}

/**
 * Builds the foreground transition and its mirrored extension as one continuous strip before
 * blurring. The two touching rows therefore share the same samples and the same near-blur strength.
 */
private fun createEdgeBlendBitmaps(
    innerPixels: IntArray,
    innerWidth: Int,
    innerHeight: Int,
    extensionHeight: Int,
    transitionHeight: Int,
    topEdge: Boolean,
    edgeRepairDepth: Int,
): EdgeBlendBitmapPair {
    val combinedHeight = extensionHeight + transitionHeight
    val raw = IntArray(innerWidth * combinedHeight)

    fun copySourceRow(sourceY: Int, destinationY: Int) {
        val safeSourceY = sourceY.coerceIn(0, innerHeight - 1)
        innerPixels.copyInto(
            destination = raw,
            destinationOffset = destinationY * innerWidth,
            startIndex = safeSourceY * innerWidth,
            endIndex = (safeSourceY + 1) * innerWidth,
        )
    }

    if (topEdge) {
        // Physical order: far extension -> mirrored boundary -> original boundary -> clear interior.
        for (y in 0 until extensionHeight) {
            copySourceRow(
                calculateArtworkEdgeSourceRow(
                    innerHeight = innerHeight,
                    depthFromEdge = reflectedArtworkDepth(extensionHeight - 1 - y, innerHeight),
                    topEdge = true,
                    repairDepth = edgeRepairDepth,
                ),
                y,
            )
        }
        for (y in 0 until transitionHeight) {
            copySourceRow(
                calculateArtworkEdgeSourceRow(
                    innerHeight = innerHeight,
                    depthFromEdge = y,
                    topEdge = true,
                    repairDepth = edgeRepairDepth,
                ),
                extensionHeight + y,
            )
        }
    } else {
        // Physical order: clear interior -> original boundary -> mirrored boundary -> far extension.
        for (y in 0 until transitionHeight) {
            copySourceRow(
                calculateArtworkEdgeSourceRow(
                    innerHeight = innerHeight,
                    depthFromEdge = transitionHeight - 1 - y,
                    topEdge = false,
                    repairDepth = edgeRepairDepth,
                ),
                y,
            )
        }
        for (y in 0 until extensionHeight) {
            copySourceRow(
                calculateArtworkEdgeSourceRow(
                    innerHeight = innerHeight,
                    depthFromEdge = reflectedArtworkDepth(y, innerHeight),
                    topEdge = false,
                    repairDepth = edgeRepairDepth,
                ),
                transitionHeight + y,
            )
        }
    }

    val near = boxBlurArgb(raw, innerWidth, combinedHeight, radius = 2)
    var middle = raw
    repeat(2) { middle = boxBlurArgb(middle, innerWidth, combinedHeight, radius = 5) }
    var far = raw
    repeat(3) { far = boxBlurArgb(far, innerWidth, combinedHeight, radius = 10) }

    val outputPixels = IntArray(raw.size)
    val distanceDenominator = (innerHeight * .55f).coerceAtLeast(1f)
    val transitionDenominator = (transitionHeight - 1).coerceAtLeast(1).toFloat()
    for (y in 0 until combinedHeight) {
        val insideMain = if (topEdge) y >= extensionHeight else y < transitionHeight
        val distanceFromBoundary = if (insideMain) {
            if (topEdge) {
                (y - extensionHeight) / transitionDenominator
            } else {
                (transitionHeight - 1 - y) / transitionDenominator
            }
        } else {
            if (topEdge) {
                (extensionHeight - 1 - y) / distanceDenominator
            } else {
                (y - transitionHeight) / distanceDenominator
            }
        }.coerceIn(0f, 1f)

        val weights = calculateArtworkEdgeBlurWeights(
            distanceFromBoundary = distanceFromBoundary,
            insideMainArtwork = insideMain,
        )
        // The foreground transition is an overlay on the untouched MainArtwork. Fade it from
        // transparent at its inner edge to opaque at the shared boundary; otherwise even a tiny
        // resampling difference would reveal the rectangular start of the transition strip.
        val opacity = if (insideMain) {
            weights.near
        } else {
            1f
        }
        for (x in 0 until innerWidth) {
            val index = y * innerWidth + x
            val blended = originalReflectionBlendBlurLayers(
                raw = raw[index],
                near = near[index],
                middle = middle[index],
                far = far[index],
                weights = weights,
            )
            val outputAlpha = ((blended ushr 24) * opacity).roundToInt().coerceIn(0, 255)
            outputPixels[index] = (outputAlpha shl 24) or (blended and 0x00FFFFFF)
        }
    }

    val transitionStart = if (topEdge) extensionHeight else 0
    val extensionStart = if (topEdge) 0 else transitionHeight
    val transitionPixels = outputPixels.copyOfRange(
        transitionStart * innerWidth,
        (transitionStart + transitionHeight) * innerWidth,
    )
    val extensionPixels = outputPixels.copyOfRange(
        extensionStart * innerWidth,
        (extensionStart + extensionHeight) * innerWidth,
    )
    return EdgeBlendBitmapPair(
        extension = Bitmap.createBitmap(
            innerWidth,
            extensionHeight,
            Bitmap.Config.ARGB_8888,
        ).also {
            it.setPixels(extensionPixels, 0, innerWidth, 0, 0, innerWidth, extensionHeight)
        },
        transition = Bitmap.createBitmap(
            innerWidth,
            transitionHeight,
            Bitmap.Config.ARGB_8888,
        ).also {
            it.setPixels(transitionPixels, 0, innerWidth, 0, 0, innerWidth, transitionHeight)
        },
    )
}

/**
 * Returns the original row for an edge-relative depth. Only rows inside [repairDepth] are clamped;
 * deeper rows keep their exact geometry, which prevents the transition overlay from shifting.
 */
internal fun reflectedArtworkDepth(depth: Int, height: Int): Int {
    if (height <= 1) return 0
    val period = height.toLong() * 2
    val position = depth.toLong().coerceAtLeast(0) % period
    return (if (position < height) position else period - 1 - position).toInt()
}

internal fun calculateArtworkEdgeSourceRow(
    innerHeight: Int,
    depthFromEdge: Int,
    topEdge: Boolean,
    repairDepth: Int,
): Int {
    val maxDepth = (innerHeight - 1).coerceAtLeast(0)
    val safeRepairDepth = repairDepth.coerceIn(0, maxDepth)
    val repairedDepth = maxOf(depthFromEdge.coerceIn(0, maxDepth), safeRepairDepth)
    return if (topEdge) repairedDepth else maxDepth - repairedDepth
}

@Immutable
internal data class ArtworkEdgeBlurWeights(
    val raw: Float,
    val near: Float,
    val middle: Float,
    val far: Float,
)

/**
 * The foreground reaches 100% near blur at its edge; the mirrored extension begins at that exact
 * weight and then continues toward middle/far blur. This is the intensity inheritance contract.
 */
internal fun calculateArtworkEdgeBlurWeights(
    distanceFromBoundary: Float,
    insideMainArtwork: Boolean,
): ArtworkEdgeBlurWeights {
    val distance = distanceFromBoundary.coerceIn(0f, 1f)
    if (insideMainArtwork) {
        val nearProgress = smoothStep(1f - distance)
        return ArtworkEdgeBlurWeights(
            raw = 1f - nearProgress,
            near = nearProgress,
            middle = 0f,
            far = 0f,
        )
    }
    return if (distance <= 0.45f) {
        val middleProgress = smoothStep(distance / 0.45f)
        ArtworkEdgeBlurWeights(
            raw = 0f,
            near = 1f - middleProgress,
            middle = middleProgress,
            far = 0f,
        )
    } else {
        val farProgress = smoothStep((distance - 0.45f) / 0.55f)
        ArtworkEdgeBlurWeights(
            raw = 0f,
            near = 0f,
            middle = 1f - farProgress,
            far = farProgress,
        )
    }
}

private fun originalReflectionBlendBlurLayers(
    raw: Int,
    near: Int,
    middle: Int,
    far: Int,
    weights: ArtworkEdgeBlurWeights,
): Int {
    fun channel(shift: Int): Int {
        return (
            (raw ushr shift and 0xFF) * weights.raw +
                (near ushr shift and 0xFF) * weights.near +
                (middle ushr shift and 0xFF) * weights.middle +
                (far ushr shift and 0xFF) * weights.far
            ).roundToInt().coerceIn(0, 255)
    }
    return (channel(24) shl 24) or
        (channel(16) shl 16) or
        (channel(8) shl 8) or
        channel(0)
}

private fun smoothStep(value: Float): Float {
    val safe = value.coerceIn(0f, 1f)
    return safe * safe * (3f - 2f * safe)
}

/** Bounded software diffusion for glass, including pre-Android-12 devices. */
@Composable
internal fun rememberArtworkDiffusion(uri: Uri?): Bitmap? {
    val context = LocalContext.current
    val cached = remember(uri) { peekCachedArtworkDiffusion(uri) }
    var diffuse by remember { mutableStateOf<Bitmap?>(cached) }
    if (cached != null && diffuse !== cached) {
        diffuse = cached
    }
    if (cached != null) return cached
    val request = remember(context, uri) {
        artworkDiffusionImageRequest(context, uri)
    }
    val painter = rememberAsyncImagePainter(request)
    val state = painter.state.collectAsState().value
    LaunchedEffect(uri, state) {
        val hit = peekCachedArtworkDiffusion(uri)
        if (hit != null) {
            diffuse = hit
            return@LaunchedEffect
        }
        if (state is AsyncImagePainter.State.Success) {
            diffuse = withContext(Dispatchers.Default) {
                val bitmap = state.result.image.asDrawable(context.resources).toBitmap()
                createBlurredArtworkBitmap(bitmap, 48, 3, 3).also { out ->
                    out.prepareToDraw()
                    uri?.toString()?.let { artworkDiffusionCache.put(artworkDisplayIdentity(it), out) }
                }
            }
        }
    }
    return diffuse
}

internal fun Modifier.artworkDiffusion(opacity: Float = .90f): Modifier = composed {
    val diffuse = LocalArtworkDiffusion.current
    val ambient = LocalCoverAmbient.current ?: Color(0xFF44474C)
    val layoutHolder = remember { floatArrayOf(0f, 0f, 1f, 1f) }
    Modifier.onGloballyPositioned {
        val pos = it.positionInRoot()
        val rootSize = it.findRootCoordinates().size
        layoutHolder[0] = pos.x
        layoutHolder[1] = pos.y
        layoutHolder[2] = rootSize.width.toFloat().coerceAtLeast(1f)
        layoutHolder[3] = rootSize.height.toFloat().coerceAtLeast(1f)
    }.drawWithCache {
        val bitmap = diffuse
        val shaderMatrix = android.graphics.Matrix()
        val bitmapShader = bitmap?.let {
            android.graphics.BitmapShader(it, android.graphics.Shader.TileMode.MIRROR,
                android.graphics.Shader.TileMode.MIRROR)
        }
        val paint = bitmapShader?.let { shaderInstance ->
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = shaderInstance
                // Same artwork coordinates as the stage, with a neutral optical film above it.
                colorFilter = android.graphics.ColorMatrixColorFilter(floatArrayOf(
                    .546f, 0f, 0f, 0f, ambient.red * 255f * .36f,
                    0f, .546f, 0f, 0f, ambient.green * 255f * .36f,
                    0f, 0f, .546f, 0f, ambient.blue * 255f * .36f,
                    0f, 0f, 0f, 1f, 0f,
                ))
                alpha = (255 * opacity).roundToInt().coerceIn(0, 255)
            }
        }
        onDrawBehind {
            if (paint != null && bitmap != null && bitmapShader != null) {
                val originX = layoutHolder[0]
                val originY = layoutHolder[1]
                val rootWidth = layoutHolder[2]
                val rootHeight = layoutHolder[3]
                shaderMatrix.reset()
                shaderMatrix.setScale(rootWidth * .94f / bitmap.width, rootWidth * .94f / bitmap.height)
                shaderMatrix.postTranslate(rootWidth * .03f - originX, rootHeight * .08f - originY)
                bitmapShader.setLocalMatrix(shaderMatrix)
                drawIntoCanvas {
                    it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
                }
            }
        }
    }
}

/** Exactly the settled lyrics texture, also used by the bounded startup preview cache. */
internal fun createPlayerBackgroundPreview(source: Bitmap): Bitmap =
    createBlurredArtworkBitmap(source, maxSide = 72, radius = 4, passes = 3)

private fun createBlurredArtworkBitmap(
    source: Bitmap,
    maxSide: Int,
    radius: Int,
    passes: Int,
): Bitmap {
    val scale = maxSide.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1)
    val width = (source.width * scale).roundToInt().coerceAtLeast(1)
    val height = (source.height * scale).roundToInt().coerceAtLeast(1)
    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    Canvas(output).drawBitmap(
        source,
        null,
        Rect(0, 0, width, height),
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
    )

    var pixels = IntArray(width * height)
    output.getPixels(pixels, 0, width, 0, 0, width, height)
    repeat(passes.coerceAtLeast(0)) {
        pixels = boxBlurArgb(pixels, width, height, radius)
    }
    output.setPixels(pixels, 0, width, 0, 0, width, height)
    return output
}

/**
 * Separable edge-clamped ARGB box blur; inputs stay bounded (at most 512 px wide here).
 *
 * RGB is averaged with alpha weighting so edge-strip opacity never creates a dirty dark halo.
 */
internal fun boxBlurArgb(source: IntArray, width: Int, height: Int, radius: Int): IntArray {
    if (radius <= 0 || width <= 1 || height <= 1) return source
    val horizontal = IntArray(source.size)
    val output = IntArray(source.size)
    val diameter = radius * 2 + 1

    for (y in 0 until height) {
        val row = y * width
        var alpha = 0
        var premultipliedRed = 0
        var premultipliedGreen = 0
        var premultipliedBlue = 0
        for (offset in -radius..radius) {
            val color = source[row + offset.coerceIn(0, width - 1)]
            val colorAlpha = color ushr 24
            alpha += colorAlpha
            premultipliedRed += (color ushr 16 and 0xFF) * colorAlpha
            premultipliedGreen += (color ushr 8 and 0xFF) * colorAlpha
            premultipliedBlue += (color and 0xFF) * colorAlpha
        }
        for (x in 0 until width) {
            val outputAlpha = alpha / diameter
            val outputRed = if (alpha == 0) 0 else premultipliedRed / alpha
            val outputGreen = if (alpha == 0) 0 else premultipliedGreen / alpha
            val outputBlue = if (alpha == 0) 0 else premultipliedBlue / alpha
            horizontal[row + x] =
                (outputAlpha shl 24) or
                    (outputRed shl 16) or
                    (outputGreen shl 8) or
                    outputBlue
            val leaving = source[row + (x - radius).coerceIn(0, width - 1)]
            val entering = source[row + (x + radius + 1).coerceIn(0, width - 1)]
            val leavingAlpha = leaving ushr 24
            val enteringAlpha = entering ushr 24
            alpha += enteringAlpha - leavingAlpha
            premultipliedRed +=
                (entering ushr 16 and 0xFF) * enteringAlpha -
                    (leaving ushr 16 and 0xFF) * leavingAlpha
            premultipliedGreen +=
                (entering ushr 8 and 0xFF) * enteringAlpha -
                    (leaving ushr 8 and 0xFF) * leavingAlpha
            premultipliedBlue +=
                (entering and 0xFF) * enteringAlpha - (leaving and 0xFF) * leavingAlpha
        }
    }

    for (x in 0 until width) {
        var alpha = 0
        var premultipliedRed = 0
        var premultipliedGreen = 0
        var premultipliedBlue = 0
        for (offset in -radius..radius) {
            val color = horizontal[offset.coerceIn(0, height - 1) * width + x]
            val colorAlpha = color ushr 24
            alpha += colorAlpha
            premultipliedRed += (color ushr 16 and 0xFF) * colorAlpha
            premultipliedGreen += (color ushr 8 and 0xFF) * colorAlpha
            premultipliedBlue += (color and 0xFF) * colorAlpha
        }
        for (y in 0 until height) {
            val outputAlpha = alpha / diameter
            val outputRed = if (alpha == 0) 0 else premultipliedRed / alpha
            val outputGreen = if (alpha == 0) 0 else premultipliedGreen / alpha
            val outputBlue = if (alpha == 0) 0 else premultipliedBlue / alpha
            output[y * width + x] =
                (outputAlpha shl 24) or
                    (outputRed shl 16) or
                    (outputGreen shl 8) or
                    outputBlue
            val leaving = horizontal[(y - radius).coerceIn(0, height - 1) * width + x]
            val entering = horizontal[(y + radius + 1).coerceIn(0, height - 1) * width + x]
            val leavingAlpha = leaving ushr 24
            val enteringAlpha = entering ushr 24
            alpha += enteringAlpha - leavingAlpha
            premultipliedRed +=
                (entering ushr 16 and 0xFF) * enteringAlpha -
                    (leaving ushr 16 and 0xFF) * leavingAlpha
            premultipliedGreen +=
                (entering ushr 8 and 0xFF) * enteringAlpha -
                    (leaving ushr 8 and 0xFF) * leavingAlpha
            premultipliedBlue +=
                (entering and 0xFF) * enteringAlpha - (leaving and 0xFF) * leavingAlpha
        }
    }
    return output
}

@Composable
private fun FallbackNote(iconTint: Color, modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Filled.MusicNote,
        contentDescription = null,
        tint = iconTint,
        modifier = modifier.size(40.dp),
    )
}

private data class FallbackGradient(val brush: Brush, val iconTint: Color)

/** 根据 seed 生成稳定的渐变色（同一首歌/专辑永远同色） */
private fun artworkFallbackGradient(seed: Any): FallbackGradient {
    val h = (seed.hashCode() and 0x7FFFFFFF) % 360
    val c1 = Color.hsv(h.toFloat(), 0.45f, 0.30f)
    val c2 = Color.hsv(((h + 40) % 360).toFloat(), 0.55f, 0.13f)
    return FallbackGradient(
        brush = Brush.linearGradient(listOf(c1, c2)),
        iconTint = Color.White.copy(alpha = 0.4f),
    )
}
