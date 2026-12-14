package com.songguomusic.app.ui.screens.home

import com.songguomusic.app.ui.glass.GlassRenderRole
import com.songguomusic.app.ui.components.*
import com.songguomusic.app.ui.motion.rootPagerAwareClickable as clickable
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import com.songguomusic.app.ui.theme.SongText as Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.delay
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.songguomusic.app.ui.components.PageCardMetrics
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.motion.LocalSongMotion
import kotlin.math.sin
import kotlin.random.Random

private const val IMMERSIVE_ENTRY_FRAME_INTERVAL_MS = 40L

internal data class ImmersiveEntryOverlayPose(
    val offset: Offset,
    val size: Size,
    val clipBounds: Rect,
)

/**
 * Returns true only when the entire [fullCard] sits unclipped inside [overlayBounds] and strictly
 * outside both the top search bar apron and bottom chrome (MiniPlayer) apron. Whenever the card
 * overlaps or feeds any live glass consumer's sampling apron, it must remain inside
 * `root_body_backdrop_source` so MiniPlayer/Dock/Search continuously refract its crescent moon
 * and stars without flashing on NowPlaying or Queue transitions.
 */
internal fun canProjectImmersiveEntryCard(
    fullCard: Rect,
    overlayBounds: Rect,
    topSafeBottom: Float,
    bottomChromeTop: Float?,
    requireBottomChromeTop: Boolean,
    bottomApronPx: Float,
): Boolean {
    if (fullCard.isEmpty || overlayBounds.isEmpty) return false
    if (fullCard.left < overlayBounds.left || fullCard.right > overlayBounds.right ||
        fullCard.top < overlayBounds.top || fullCard.bottom > overlayBounds.bottom) {
        return false
    }
    if (fullCard.top < topSafeBottom) return false
    if (requireBottomChromeTop && bottomChromeTop == null) return false
    if (bottomChromeTop != null && fullCard.bottom > bottomChromeTop - bottomApronPx) return false
    return true
}

/**
 * Projects the settled Home ImmersiveEntryCard's animated stars/moon into a sibling layer
 * outside `root_body_backdrop_source` (mirroring RootArchiveSelectedRim) ONLY when the full
 * card is completely clear of every floating glass consumer's sampling apron.
 */
internal class RootImmersiveEntryOverlay {
    private data class OverlayRectSnapshot(val bounds: Rect, val origin: Offset)
    private data class CardRectSnapshot(val bounds: Rect, val origin: Offset, val far: Offset, val width: Float, val height: Float)

    private val main = Handler(Looper.getMainLooper())
    private var touchInProgress by mutableStateOf(false)
    private var bounceInProgress by mutableStateOf(false)
    private var touchEpoch = 0L
    private var overlayCoordinates by mutableStateOf<LayoutCoordinates?>(null)
    private var overlaySnapshot by mutableStateOf<OverlayRectSnapshot?>(null)
    private var cardCoordinates by mutableStateOf<LayoutCoordinates?>(null)
    private var cardSnapshot by mutableStateOf<CardRectSnapshot?>(null)
    private var cardAttached by mutableStateOf(false)
    var pageReady by mutableStateOf<(() -> Boolean)?>(null)
    var cardReady by mutableStateOf<(() -> Boolean)?>(null)
    var topSafeBottomProvider by mutableStateOf<(() -> Float)?>(null)
    var bottomChromeTopProvider by mutableStateOf<(() -> Float)?>(null)
    var requireBottomChromeTop by mutableStateOf<(() -> Boolean)?>(null)
    var bottomApronPx by mutableFloatStateOf(0f)
    var outsideGlassSamplesProvider by mutableStateOf<((Rect) -> Boolean)?>(null)

    // Plain non-snapshot paint data read only by the sibling overlay's drawBehind.
    internal var currentGeometry: ImmersiveEntryGeometry? = null
    internal var currentColor: Color = Color.Transparent
    internal var currentPhase: FloatState? = null
    internal var currentCornerRadiusPx: Float = 0f

    fun beginTouch() {
        touchEpoch++
        touchInProgress = true
    }

    fun endTouch() {
        val epoch = ++touchEpoch
        main.postDelayed({ if (touchEpoch == epoch) touchInProgress = false }, 220L)
    }

    fun setBounceActive(active: Boolean) {
        if (bounceInProgress != active) bounceInProgress = active
    }

    fun placeOverlay(coordinates: LayoutCoordinates?) {
        overlayCoordinates = coordinates
        overlaySnapshot = coordinates?.takeIf { it.isAttached }?.let {
            OverlayRectSnapshot(it.boundsInWindow(), it.localToWindow(Offset.Zero))
        }
    }

    fun attachCard(phase: FloatState, ready: () -> Boolean) {
        currentPhase = phase
        cardReady = ready
        cardAttached = true
    }

    fun detachCard(phase: FloatState) {
        if (currentPhase === phase) {
            cardAttached = false
            cardCoordinates = null
            cardSnapshot = null
            cardReady = null
            currentGeometry = null
            currentPhase = null
        }
    }

    fun placeCard(coordinates: LayoutCoordinates?) {
        cardCoordinates = coordinates
        cardSnapshot = coordinates?.takeIf { it.isAttached }?.let {
            val w = it.size.width.toFloat()
            val h = it.size.height.toFloat()
            CardRectSnapshot(it.boundsInWindow(), it.localToWindow(Offset.Zero), it.localToWindow(Offset(w, h)), w, h)
        }
    }

    val projection: ImmersiveEntryOverlayPose? by derivedStateOf {
        if (touchInProgress || bounceInProgress || !cardAttached) return@derivedStateOf null
        if (pageReady?.invoke() != true || cardReady?.invoke() != true) return@derivedStateOf null
        // Observe value-compared layout snapshots so scrolling or settling back from overscroll
        // always invalidates projection even when Compose reuses the same LayoutCoordinates instance.
        overlaySnapshot
        cardSnapshot
        val overlay = overlayCoordinates?.takeIf { it.isAttached } ?: return@derivedStateOf null
        val card = cardCoordinates?.takeIf { it.isAttached } ?: return@derivedStateOf null
        val overlayBounds = overlay.boundsInWindow()
        val cardBounds = card.boundsInWindow()
        if (overlayBounds.isEmpty || cardBounds.isEmpty) return@derivedStateOf null
        val cardW = card.size.width.toFloat()
        val cardH = card.size.height.toFloat()
        if (cardW <= 0f || cardH <= 0f) return@derivedStateOf null
        val cardOrigin = card.localToWindow(Offset.Zero)
        val cardFar = card.localToWindow(Offset(cardW, cardH))
        val overlayOrigin = overlay.localToWindow(Offset.Zero)
        if (!cardOrigin.x.isFinite() || !cardOrigin.y.isFinite() ||
            !cardFar.x.isFinite() || !cardFar.y.isFinite() ||
            !overlayOrigin.x.isFinite() || !overlayOrigin.y.isFinite()) return@derivedStateOf null
        // Require unscaled, axis-aligned, completely unclipped geometry clear of every live glass bar.
        if (kotlin.math.abs((cardFar.x - cardOrigin.x) - cardW) > 1.5f ||
            kotlin.math.abs((cardFar.y - cardOrigin.y) - cardH) > 1.5f) {
            return@derivedStateOf null
        }
        val fullCard = Rect(cardOrigin, cardFar)
        val topSafe = topSafeBottomProvider?.invoke()?.takeIf { it.isFinite() && it > 0f }
            ?.let { it + overlayBounds.top }
            ?: (overlayBounds.top + overlayBounds.height * 0.14f)
        val chromeTop = bottomChromeTopProvider?.invoke()?.takeIf { it.isFinite() && it > 0f }
            ?.let { it + overlayBounds.top }
        val mustHaveBottomChrome = requireBottomChromeTop?.invoke() == true
        if (!canProjectImmersiveEntryCard(fullCard, overlayBounds, topSafe, chromeTop, mustHaveBottomChrome, bottomApronPx)) {
            return@derivedStateOf null
        }
        val outsideSamples = outsideGlassSamplesProvider
        if (outsideSamples != null && !outsideSamples(fullCard)) {
            return@derivedStateOf null
        }
        val offset = cardOrigin - overlayOrigin
        ImmersiveEntryOverlayPose(offset, Size(cardW, cardH), Rect(0f, 0f, cardW, cardH))
    }
}

internal val LocalRootImmersiveEntryOverlay = staticCompositionLocalOf<RootImmersiveEntryOverlay?> { null }

internal fun Modifier.observeRootImmersiveEntryTouch(
    overlay: RootImmersiveEntryOverlay,
    enabled: () -> Boolean = { true },
): Modifier = pointerInput(overlay) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!enabled()) return@awaitEachGesture
        overlay.beginTouch()
        try {
            do { val event = awaitPointerEvent(PointerEventPass.Initial) } while (event.changes.any { it.pressed })
        } finally {
            overlay.endTouch()
        }
    }
}

@Composable
internal fun RootImmersiveEntryDecorationOverlay(
    overlay: RootImmersiveEntryOverlay,
    modifier: Modifier,
) {
    DisposableEffect(overlay) { onDispose { overlay.placeOverlay(null) } }
    val cachedClip = remember { arrayOfNulls<Pair<Pair<Size, Float>, Path>>(1) }
    Box(modifier.onGloballyPositioned(overlay::placeOverlay)) {
        val pose = overlay.projection
        if (pose != null) {
            val boxLeft = kotlin.math.floor(pose.offset.x + pose.clipBounds.left).toInt()
            val boxTop = kotlin.math.floor(pose.offset.y + pose.clipBounds.top).toInt()
            val boxRight = kotlin.math.ceil(pose.offset.x + pose.clipBounds.right).toInt()
            val boxBottom = kotlin.math.ceil(pose.offset.y + pose.clipBounds.bottom).toInt()
            val boxW = (boxRight - boxLeft).coerceAtLeast(1)
            val boxH = (boxBottom - boxTop).coerceAtLeast(1)
            Box(
                Modifier
                    .layout { measurable, _ ->
                        val placeable = measurable.measure(Constraints.fixed(boxW, boxH))
                        layout(boxW, boxH) { placeable.place(boxLeft, boxTop) }
                    }
                    .graphicsLayer()
                    .drawBehind {
                        val live = overlay.projection ?: return@drawBehind
                        val geometry = overlay.currentGeometry ?: return@drawBehind
                        val phase = overlay.currentPhase ?: return@drawBehind
                        val radius = overlay.currentCornerRadiusPx
                        val key = live.size to radius
                        val clip = cachedClip[0]?.takeIf { it.first == key }?.second ?: Path().apply {
                            addRoundRect(RoundRect(Rect(Offset.Zero, live.size), CornerRadius(radius, radius)))
                        }.also { cachedClip[0] = key to it }
                        val dx = live.offset.x - boxLeft
                        val dy = live.offset.y - boxTop
                        translate(dx, dy) {
                            clipRect(
                                left = live.clipBounds.left,
                                top = live.clipBounds.top,
                                right = live.clipBounds.right,
                                bottom = live.clipBounds.bottom,
                            ) {
                                clipPath(clip) {
                                    drawImmersiveEntryDecoration(geometry, overlay.currentColor, phase.floatValue, live.clipBounds)
                                }
                            }
                        }
                    },
            )
        }
    }
}

/** Draw-only moonlight and staggered stars. No image decoding, GPU surface or whole-page frame updates. */
@Composable
internal fun ImmersiveEntryCard(
    color: Color,
    active: Boolean,
    onClick: () -> Unit,
    canProjectOverlay: () -> Boolean = { true },
    registerReturnTarget: Boolean = true,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumed by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var visible by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val durationScale = LocalSongMotion.current.manualDurationScale
    val motion = LocalSongMotion.current.spatialMotionEnabled && com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed.current
    val phase = remember { mutableFloatStateOf(0f) }
    // A focused modal owns the user's attention. Keep this decorative phase in place
    // instead of redrawing the real body and every glass window behind that modal.
    // Real backdrop notifications and all interactive/player clocks stay independent.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val sharedClock = com.songguomusic.app.ui.motion.LocalSharedDecorativeClock.current
    val animate = active && resumed && visible && motion && windowFocused
    if (sharedClock != null) {
        DisposableEffect(sharedClock, animate, durationScale, phase) {
            if (!animate) return@DisposableEffect onDispose { }
            var last = 0L
            val listener: (Long) -> Unit = { now ->
                if (last != 0L) {
                    val elapsed = now - last
                    if (elapsed > 0L) {
                        phase.floatValue = (phase.floatValue +
                            (elapsed / 1_000_000_000f).coerceAtMost(.1f) * .55f / durationScale.coerceAtLeast(.01f)) % 6.2831853f
                    }
                }
                last = now
            }
            sharedClock.addDirectListener(listener)
            onDispose { sharedClock.removeDirectListener(listener) }
        }
    } else {
        LaunchedEffect(animate, durationScale) {
            if (animate) {
                var last = withFrameNanos { it }
                while (true) {
                    delay(IMMERSIVE_ENTRY_FRAME_INTERVAL_MS)
                    withFrameNanos { now ->
                        val elapsed = now - last
                        if (elapsed > 0L) {
                            phase.floatValue = (phase.floatValue +
                                (elapsed / 1_000_000_000f).coerceAtMost(.1f) * .55f / durationScale.coerceAtLeast(.01f)) % 6.2831853f
                        }
                        last = now
                    }
                }
            }
        }
    }
    val points = remember { Random(37).let { random -> List(68) { Offset(random.nextFloat(), random.nextFloat()) } } }
    val shape = RoundedCornerShape(22.dp)
    val siblingOverlay = LocalRootImmersiveEntryOverlay.current
    val currentCanProject by rememberUpdatedState(canProjectOverlay)
    val currentAnimate by rememberUpdatedState(animate)
    val rootBodyActivity = com.songguomusic.app.ui.components.LocalRootBodyActivityTracker.current
    DisposableEffect(rootBodyActivity, siblingOverlay) {
        val unregister = rootBodyActivity?.registerBusySource {
            currentAnimate && (siblingOverlay == null || siblingOverlay.projection == null)
        }
        onDispose { unregister?.invoke() }
    }
    if (siblingOverlay != null) {
        SideEffect { siblingOverlay.currentColor = color }
        DisposableEffect(siblingOverlay, phase) {
            siblingOverlay.attachCard(phase) { currentAnimate && currentCanProject() }
            onDispose { siblingOverlay.detachCard(phase) }
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = PageCardMetrics.HorizontalPadding)
        .height(72.dp).then(if (registerReturnTarget) Modifier.surfaceReturnTarget("immersive:home", cornerRadius = 22.dp) else Modifier)
        .clearLiquidGlass(shape, role = GlassRenderRole.CONTENT)
        .onGloballyPositioned { coords ->
            visible = !coords.boundsInWindow().isEmpty
            siblingOverlay?.placeCard(coords)
        }
        .clickable(onClick = onClick).testTag("home_immersive_entry")) {
        // Keep fixed native paths across phase ticks; only the sampled light changes.
        Box(Modifier.matchParentSize().graphicsLayer().drawWithCache {
            val geometry = ImmersiveEntryGeometry(size, this, points)
            val radiusPx = 22.dp.toPx()
            if (siblingOverlay != null) {
                siblingOverlay.currentGeometry = geometry
                siblingOverlay.currentCornerRadiusPx = radiusPx
            }
            onDrawBehind {
                // When projected into the sibling overlay outside root_body_backdrop_source,
                // skip reading phase.floatValue here so ticking stars never dirty chrome glass caches.
                if (siblingOverlay == null || siblingOverlay.projection == null) {
                    drawImmersiveEntryDecoration(geometry, color, phase.floatValue)
                }
            }
        })
        Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("沉浸·Enjoy", color = ClearGlassInk, fontSize = 20.sp,
                fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(22.dp).drawWithCache {
                val ink = ClearGlassInk.copy(alpha = .80f)
                val arrow = Path().apply {
                    moveTo(size.width * .35f, size.height * .24f)
                    lineTo(size.width * .61f, size.height * .50f)
                    lineTo(size.width * .35f, size.height * .76f)
                }
                val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                onDrawBehind { drawPath(arrow, ink, style = stroke) }
            })
        }
    }
}

/** Fixed scene geometry. A phase change never reconstructs these native paths. */
internal class ImmersiveEntryGeometry(size: Size, density: Density, points: List<Offset>) {
    internal val moon = Offset(size.width * .77f, size.height * .46f)
    internal val radius = with(density) { 17.dp.toPx() }
    internal val pearl = Color(0xFFFFF2D3)
    internal val crescent: Path
    internal val crescentBrush: Brush
    internal val stars: List<ImmersiveEntryStar>
    private var moonGlowTint: Color? = null
    // 0.035 alpha span spans ~9 distinct 8-bit values; 11 bounded buckets cover full visual fidelity without leaking.
    private val moonGlows = arrayOfNulls<Brush>(11)

    init {
        // Keep the original arithmetic and path order, including the real transparent cutout.
        val disk = Path().apply { addOval(Rect(moon - Offset(radius, radius), moon + Offset(radius, radius))) }
        val cutCenter = moon + Offset(radius * .48f, -radius * .26f)
        val cutRadius = radius * .94f
        val cut = Path().apply { addOval(Rect(cutCenter - Offset(cutRadius, cutRadius), cutCenter + Offset(cutRadius, cutRadius))) }
        crescent = Path.combine(PathOperation.Difference, disk, cut)
        crescentBrush = Brush.linearGradient(listOf(Color.White.copy(alpha = .94f),
            pearl.copy(alpha = .75f), pearl.copy(alpha = .42f)),
            start = moon - Offset(radius, radius), end = moon + Offset(radius, radius))
        stars = points.mapIndexedNotNull { index, point ->
            val center = Offset(size.width * (.025f + point.x * .95f),
                size.height * (.12f + point.y * .76f))
            if ((center - moon).getDistance() < radius * 1.35f) return@mapIndexedNotNull null
            val beneathTitle = point.x < .59f && point.y in .26f.. .74f
            val starSize = with(density) {
                (if (index % 5 == 0) 2.5f else .55f + index % 3 * .22f).dp.toPx()
            }
            val tint = if (index % 3 == 0) pearl else Color(0xFFE9F5FF)
            val glint = if (index % 5 == 0) Path().apply {
                moveTo(center.x, center.y - starSize * 1.5f)
                quadraticTo(center.x + starSize * .23f, center.y - starSize * .23f, center.x + starSize, center.y)
                quadraticTo(center.x + starSize * .23f, center.y + starSize * .23f, center.x, center.y + starSize * 1.5f)
                quadraticTo(center.x - starSize * .23f, center.y + starSize * .23f, center.x - starSize, center.y)
                quadraticTo(center.x - starSize * .23f, center.y - starSize * .23f, center.x, center.y - starSize * 1.5f)
                close()
            } else null
            ImmersiveEntryStar(index, center, beneathTitle, starSize, tint, glint)
        }
    }

    internal fun moonGlow(color: Color, breath: Float): Brush {
        val outer = color.copy(alpha = .035f)
        if (moonGlowTint != outer) {
            moonGlowTint = outer
            moonGlows.fill(null)
        }
        val clamped = if (breath.isFinite()) breath.coerceIn(0f, 1f) else 0f
        val bucket = kotlin.math.round(clamped * 10f).toInt().coerceIn(0, 10)
        return moonGlows[bucket] ?: run {
            val inner = pearl.copy(alpha = .07f + .035f * (bucket / 10f))
            Brush.radialGradient(listOf(inner, outer, Color.Transparent), center = moon, radius = radius * 3.8f)
                .also { moonGlows[bucket] = it }
        }
    }
}

internal data class ImmersiveEntryStar(
    val index: Int,
    val center: Offset,
    val beneathTitle: Boolean,
    val size: Float,
    val tint: Color,
    val glint: Path?,
) {
    internal val glowBrush: Brush? = if (glint != null) {
        Brush.radialGradient(listOf(tint, Color.Transparent), center, size * 4f)
    } else null
}

/** Dynamic light uses exactly the former phase, colours and alpha arithmetic. */
internal fun DrawScope.drawImmersiveEntryDecoration(
    geometry: ImmersiveEntryGeometry,
    color: Color,
    time: Float,
    visibleClip: Rect? = null,
) {
    val moon = geometry.moon
    val radius = geometry.radius
    val breath = .5f + .5f * sin(time)
    val glowR = radius * 3.8f
    if (visibleClip == null ||
        (moon.y + glowR >= visibleClip.top && moon.y - glowR <= visibleClip.bottom &&
            moon.x + glowR >= visibleClip.left && moon.x - glowR <= visibleClip.right)) {
        drawCircle(geometry.moonGlow(color, breath), radius = glowR, center = moon)
    }
    if (visibleClip == null ||
        (moon.y + radius >= visibleClip.top && moon.y - radius <= visibleClip.bottom &&
            moon.x + radius >= visibleClip.left && moon.x - radius <= visibleClip.right)) {
        rotate(-12f, moon) {
            drawPath(geometry.crescent, geometry.crescentBrush)
        }
    }
    for (star in geometry.stars) {
        val center = star.center
        val starSize = star.size
        val reach = if (star.glint != null) starSize * 4f else starSize
        if (visibleClip != null &&
            (center.y + reach < visibleClip.top || center.y - reach > visibleClip.bottom ||
                center.x + reach < visibleClip.left || center.x - reach > visibleClip.right)) {
            continue
        }
        val index = star.index
        val wave = .5f + .5f * sin(time * (1 + index % 3) + index * 2.39996f)
        val twinkle = wave * wave * wave
        val alpha = (.18f + .62f * twinkle) * if (star.beneathTitle) .34f else 1f
        val tint = star.tint
        if (star.glint != null) {
            star.glowBrush?.let { drawCircle(it, starSize * 4f, center, alpha = alpha * .25f) }
            drawPath(star.glint, tint.copy(alpha = alpha))
        } else drawCircle(tint.copy(alpha = alpha), starSize, center)
    }
}
