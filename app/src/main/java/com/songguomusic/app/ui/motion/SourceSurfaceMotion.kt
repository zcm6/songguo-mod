package com.songguomusic.app.ui.motion

import android.net.Uri
import android.os.SystemClock
import androidx.compose.animation.core.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import com.songguomusic.app.ui.components.CoverBackdrop
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Shared by the host and popup windows, without consuming a click or starting navigation. */
internal class SurfaceSource {
    val settingsLiquidLight = SettingsLiquidLight()
    // Account and settings lenses share behavior, with independent contact/panel owners.
    val accountLiquidLight = SettingsLiquidLight()
    val inlineMenus = OwnerInlineMenuRegistry()
    var pageMenu by mutableStateOf<PageMenuSnapshot?>(null)
    // A retained Dialog belongs to its original entry even if a child later opens
    // an ordinary menu. The single transient menu slot remains independently owned.
    private val retainedPageMenus = mutableStateMapOf<Any, PageMenuSnapshot>()
    fun retainPageMenu(token: Any, snapshot: PageMenuSnapshot) { retainedPageMenus[token] = snapshot }
    fun releasePageMenu(token: Any) { retainedPageMenus.remove(token) }
    fun pageMenuFor(owner: String?): PageMenuSnapshot? = pageMenu?.takeIf { it.owner == owner }
        ?: retainedPageMenus.values.lastOrNull { it.owner == owner }
    private var point: Offset? = null
    private var timestamp = 0L
    private var livePoint: (() -> Offset?)? = null
    private var anchor: SurfaceAnchor? = null
    private var liveAnchor: (() -> SurfaceAnchor?)? = null
    private val anchorTargets = linkedMapOf<Any, Pair<String, () -> SurfaceAnchor?>>()
    private val playlistDraws = mutableStateMapOf<String, SurfaceDrawStart>()
    fun registerPlaylistDraw(owner: String, draw: SurfaceDrawStart) { playlistDraws[owner] = draw }
    fun unregisterPlaylistDraw(owner: String, draw: SurfaceDrawStart) {
        if (playlistDraws[owner] === draw) playlistDraws.remove(owner)
    }
    fun playlistHasDrawn(owner: String): Boolean = playlistDraws[owner]?.hasDrawn == true
    private var handoff: SurfaceHandoff? = null
    // Presentation-only bindings live exactly as long as the retained child card.
    private val referenceChildReopeners = linkedMapOf<Any, Pair<String, (SurfaceHandoff) -> Boolean>>()
    fun registerReferenceChildReopener(key: String, token: Any, reopen: (SurfaceHandoff) -> Boolean) {
        referenceChildReopeners[token] = key to reopen
    }
    fun unregisterReferenceChildReopener(token: Any) { referenceChildReopeners.remove(token) }
    fun reopenReferenceChild(key: String, incoming: SurfaceHandoff): Boolean {
        if (!incoming.referenceChildCard || incoming.referenceChildKey != key || incoming.completed) return false
        val accepted = referenceChildReopeners.values.toList().asReversed().any { (target, reopen) ->
            target == key && reopen(incoming)
        }
        // The retained panel owns this token now. Never consume a newer dispatch's slot.
        if (accepted && handoff === incoming) handoff = null
        return accepted
    }
    private val returnTargets = linkedMapOf<Any, Pair<String, () -> Offset?>>()
    fun registerReturnTarget(token: Any, key: String, point: () -> Offset?) { returnTargets[token] = key to point }
    fun unregisterReturnTarget(token: Any) { returnTargets.remove(token); anchorTargets.remove(token) }
    fun registerAnchorTarget(token: Any, key: String, anchor: () -> SurfaceAnchor?) {
        anchorTargets[token] = key to anchor
        registerReturnTarget(token, key) { anchor()?.center }
    }
    fun returnAnchor(key: String): SurfaceAnchor? = anchorTargets.values.toList().asReversed()
        .firstNotNullOfOrNull { (targetKey, anchor) -> if (targetKey == key) anchor() else null }
    fun returnTarget(key: String): Offset? = returnTargets.values.toList().asReversed()
        .firstNotNullOfOrNull { (targetKey, point) -> if (targetKey == key) point() else null }
    fun record(point: Offset, livePoint: (() -> Offset?)? = null) {
        this.point = point
        this.livePoint = livePoint
        anchor = null
        liveAnchor = null
        timestamp = SystemClock.uptimeMillis()
    }
    fun recent(): Offset? = point?.takeIf { SystemClock.uptimeMillis() - timestamp < 3000 }
    fun recordAnchor(value: SurfaceAnchor, live: () -> SurfaceAnchor?) {
        // The press indication may report the same control after its pointer observer.
        // Keep the observer's display list rather than replacing it with geometry only.
        val painted = value.visual ?: anchor?.takeIf { it.bounds == value.bounds }?.visual
        record(value.center) { live()?.center }
        anchor = value.copy(visual = painted)
        liveAnchor = { live()?.let { it.copy(visual = it.visual ?: painted) } }
    }
    fun recentAnchor(): SurfaceAnchor? = if (recent() == null) null else anchor
    fun recentAnchorReturnTarget(): () -> SurfaceAnchor? {
        val valid = recentAnchor() != null
        val live = liveAnchor
        return { if (valid) live?.invoke() else null }
    }
    // Capture the opener, not the mutable last-touch slot (later touches belong to the child).
    fun recentReturnTarget(): () -> Offset? {
        val origin = recent()
        val live = livePoint
        return { if (origin == null) null else live?.invoke() }
    }
    fun beginHandoff(returnAnchor: (() -> SurfaceAnchor?)? = null,
        referenceChildCard: Boolean = false, referenceChildKey: String? = null,
        referenceChildBackdrop: CoverBackdrop? = null, retainForReturn: Boolean = false,
        retainedOwner: String? = null, entryAnchorOverride: SurfaceAnchor? = null,
        sourceShadowElevationDp: Float? = null, sourceOpticalProgress: Float? = null,
        onCovered: () -> Unit): SurfaceHandoff {
        handoff?.complete()
        val entry = (entryAnchorOverride ?: recentAnchor())?.let {
            if (referenceChildCard) it.copy(continuousPanel = true) else it
        }
        return SurfaceHandoff(onCovered, entry, returnAnchor,
            referenceChildCard = referenceChildCard, referenceChildKey = referenceChildKey,
            referenceChildBackdrop = referenceChildBackdrop, retainForReturn = retainForReturn,
            retainedOwner = retainedOwner, sourceShadowElevationDp = sourceShadowElevationDp,
            sourceOpticalProgress = sourceOpticalProgress).also { handoff = it }
    }
    fun claimHandoff(): SurfaceHandoff? = handoff.also { handoff = null }
    /** Only the dispatch that created this still-unclaimed token may retire a refused action. */
    fun completeUnclaimedHandoff(expected: SurfaceHandoff) {
        if (handoff !== expected) return
        handoff = null
        expected.complete()
    }
}

/** A child surface acknowledges covering its parent; callbacks can never run twice. */
internal class SurfaceHandoff(private var onCovered: (() -> Unit)?, val entryAnchor: SurfaceAnchor? = null,
    val returnAnchor: (() -> SurfaceAnchor?)? = null,
    val returnsToRetainedEntry: Boolean = false,
    val referenceChildCard: Boolean = false,
    val referenceChildKey: String? = null,
    val referenceChildBackdrop: CoverBackdrop? = null,
    val retainForReturn: Boolean = false,
    val retainedOwner: String? = null,
    val sourceShadowElevationDp: Float? = null,
    val sourceOpticalProgress: Float? = null) {
    private var returnToSourceAllowed: (() -> Boolean)? = null
    var referenceReturningToBrowse by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)
    var returningToParent by mutableStateOf(false)
        private set
    private var completionObserved by mutableStateOf(onCovered == null)
    val completed: Boolean get() = completionObserved
    fun beginReturn() {
        if (retainForReturn && !completed) returningToParent = true
    }
    fun cancelReturn() {
        if (retainForReturn && !completed) returningToParent = false
    }
    fun finishReturn() {
        if (retainForReturn && !completed) {
            progress = 0f
            returningToParent = true
        }
        complete()
    }
    /** A reverse selection returns through the existing child, without creating a source cycle. */
    fun requestReturnToSource(allowed: () -> Boolean): Boolean {
        val owner = onCovered ?: return false
        if (!allowed() || onCovered !== owner) return false
        returnToSourceAllowed = allowed
        return true
    }
    fun cancelReturnToSource() { returnToSourceAllowed = null }
    /** Recheck Root ownership when the child has actually returned, not at the earlier tap. */
    fun consumeReturnToSource(): Boolean {
        val allowed = returnToSourceAllowed ?: return false
        returnToSourceAllowed = null
        return allowed()
    }
    // A short child cannot cover the whole menu. Retire its pixels during the child's
    // expansion, without starting a second geometry/exit animation afterwards.
    val parentAlpha: Float get() {
        val t = ((progress - .12f) / .48f).coerceIn(0f, 1f)
        return 1f - t * t * (3f - 2f * t)
    }
    fun complete() {
        val callback = onCovered
        onCovered = null
        completionObserved = true
        try { callback?.invoke() } finally { returnToSourceAllowed = null }
    }
}
internal val LocalSurfaceSource = staticCompositionLocalOf { SurfaceSource() }
// Only Full supplies this session-owned handoff; ordinary menus keep local ownership.
internal val LocalRetainedPlayerMenuHandoff = staticCompositionLocalOf<MutableState<SurfaceHandoff?>?> { null }

internal class SurfaceOpener {
    var expanded = false
    var entry: SurfaceAnchor? = null
    var live: () -> SurfaceAnchor? = { null }
    fun anchor(open: Boolean): SurfaceAnchor? = if (open) entry else live()
    fun exitsDown(open: Boolean): Boolean = !open && entry != null && live() == null
}

/** Retain the opener across expanded=false so the outgoing Popup keeps its geometry. */
@Composable
internal fun rememberSurfaceOpener(expanded: Boolean,
    sourceTarget: (() -> SurfaceAnchor?)? = null): SurfaceOpener {
    val source = LocalSurfaceSource.current
    val opener = remember(source, sourceTarget) { SurfaceOpener() }
    if (expanded && (!opener.expanded || (sourceTarget != null && opener.entry == null))) {
        // An explicit control owns both endpoints, including semantic opens.
        // A missing explicit control must not borrow another recent touch.
        opener.entry = if (sourceTarget != null) sourceTarget() else source.recentAnchor()
        opener.live = sourceTarget ?: source.recentAnchorReturnTarget()
    }
    opener.expanded = expanded
    return opener
}

/** A live, visible opener; unlike a pointer history this disappears with its actual UI. */
@Composable
internal fun Modifier.surfaceReturnTarget(
    key: String,
    enabled: Boolean = true,
    cornerRadius: Dp = 24.dp,
    artworkOnly: Boolean = false,
    artworkUri: Uri? = null,
    recordOnDemand: Boolean = true,
    recordingOwner: SurfaceVisual? = null,
    visualOverride: SurfaceVisual? = null,
): Modifier {
    val source = LocalSurfaceSource.current
    val token = remember { Any() }
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val radius = with(LocalDensity.current) { cornerRadius.toPx() }
    val visual = visualOverride ?: rememberSurfaceVisual(recordOnDemand = recordOnDemand)
    SideEffect { visual.recordingOwner = recordingOwner }
    DisposableEffect(source, key, enabled, artworkOnly, artworkUri, visual) {
        if (enabled) source.registerAnchorTarget(token, key) {
            if (visual.recordOnDemand && !visual.captureArmed) visual.captureArmed = true
            coordinates[0]?.visibleSurfaceAnchor(radius, artworkOnly)?.copy(visual = visual, artworkUri = artworkUri)
        }
        onDispose { source.unregisterReturnTarget(token) }
    }
    return onGloballyPositioned { coordinates[0] = it }
        .then(if (recordOnDemand && recordingOwner == null && visualOverride == null) Modifier.armSurfaceVisualOnTouch(visual) else Modifier)
        .recordSurfaceVisual(visual)
}

@Composable
internal fun Modifier.trackSurfaceSource(captureBounds: Boolean = false, cornerRadius: Dp = 24.dp,
    artworkOnly: Boolean = false, verticalSurfaceInset: Dp = 0.dp): Modifier {
    val source = LocalSurfaceSource.current
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val radius = with(LocalDensity.current) { cornerRadius.toPx() }
    val inset = with(LocalDensity.current) { verticalSurfaceInset.toPx() }
    val visual = if (captureBounds) rememberSurfaceVisual(recordOnDemand = true) else null
    val disarmScope = if (visual != null) rememberCoroutineScope() else null

    fun anchor(coordinates: LayoutCoordinates): SurfaceAnchor? {
        val measured = coordinates.visibleSurfaceAnchor(radius, artworkOnly) ?: return null
        if (inset <= 0f) return measured.copy(visual = visual)

        val bounds = measured.bounds
        val height = bounds.height - inset * 2f
        if (height <= 0f) return null
        val painted = Rect(bounds.left, bounds.top + inset, bounds.right, bounds.bottom - inset)
        return measured.copy(bounds = painted, radius = measured.radius.coerceAtMost(height / 2f),
            visual = visual, visibleBounds = measured.visibleBounds?.intersect(painted))
    }
    return onGloballyPositioned { coordinates[0] = it }.then(
        if (visual == null) Modifier else Modifier.recordSurfaceVisual(visual)
    ).pointerInput(source, captureBounds, radius, artworkOnly, inset, visual) {
        var disarmJob: Job? = null
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressedNow = event.changes.any { it.pressed }
                event.changes.firstOrNull { it.pressed && !it.previousPressed }?.let { change ->
                    if (visual != null) {
                        disarmJob?.cancel()
                        visual.captureArmed = true
                    }
                    coordinates[0]?.takeIf { it.isAttached }?.let { opener ->
                        val position = change.position
                        if (captureBounds) anchor(opener)?.let { origin ->
                            source.recordAnchor(origin) { anchor(opener) }
                        } else source.record(opener.localToScreen(position)) {
                            opener.takeIf { it.isAttached && it.boundsInWindow().let { b -> b.width * b.height >= it.size.width * it.size.height * .2f } }
                                ?.localToScreen(position)
                        }
                    }
                }
                if (visual != null && visual.captureArmed && !pressedNow) {
                    disarmJob?.cancel()
                    disarmJob = disarmScope?.launch {
                        delay(500L)
                        visual.captureArmed = false
                    }
                }
            }
        }
    }
}

/** Gallery-like uniform expansion: the complete surface travels from/to its trigger. */
internal fun <T> sourceSurfaceSpec(
    motion: SongMotionScheme,
    opening: Boolean,
    kind: SourceSurfaceKind = SourceSurfaceKind.PAGE,
): DurationBasedAnimationSpec<T> =
    motion.response(if (opening) kind.openMillis else kind.closeMillis)

/** Seekable surfaces carry geometry progress, not eased elapsed time. The owner applies the
 * curve once for button actions; predictive Back and velocity settling can then seek it directly. */
internal fun <T> sourceSurfaceSeekSpec(motion: SongMotionScheme): DurationBasedAnimationSpec<T> =
    if (!motion.animationsEnabled) snap() else tween(motion.durationMillis(1000), easing = LinearEasing)

internal fun sourceSurfaceScale(progress: Float): Float = .12f + .88f * progress.coerceIn(0f, 1.02f)
internal fun sourceSurfaceAlpha(progress: Float): Float {
    val t = (progress / .08f).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** A centered short dialog must clear the window too, not stop one card-height below itself. */
internal fun surfaceExitDistance(top: Float, height: Float, windowBottom: Float): Float =
    maxOf(height, windowBottom - top + 1f)

/** Source coordinates may lie outside the panel; that gap is part of the return trajectory. */
internal fun sourceSurfaceOrigin(source: Offset, topLeft: Offset, width: Float, height: Float): TransformOrigin =
    if (width <= 0f || height <= 0f || !source.x.isFinite() || !source.y.isFinite()) TransformOrigin.Center
    else TransformOrigin((source.x - topLeft.x) / width, (source.y - topLeft.y) / height)

@Composable
internal fun Modifier.sourceSurfaceMotion(
    progress: () -> Float,
    source: Offset? = null,
    fallbackOrigin: TransformOrigin = TransformOrigin.Center,
    exitToBottom: Boolean = false,
    anchor: SurfaceAnchor? = null,
    cornerRadius: Dp = 20.dp,
    drawStart: SurfaceDrawStart? = null,
    sourceRole: SurfaceSourceRole = SurfaceSourceRole.AUTO,
    cardMorph: Boolean = false,
    preserveCoexistingSource: Boolean = false,
    coexistingSurfaceAlpha: ((Float) -> Float)? = null,
): Modifier {
    val spatial = LocalSongMotion.current.spatialMotionEnabled
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val windowBottom = remember(view, configuration) {
        if (android.os.Build.VERSION.SDK_INT >= 30)
            view.context.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds.bottom.toFloat()
        else view.resources.displayMetrics.heightPixels.toFloat()
    }
    var origin by remember(source, fallbackOrigin) { mutableStateOf(fallbackOrigin) }
    var topLeft by remember { mutableStateOf(Offset.Zero) }
    var layoutBounds by remember { mutableStateOf<Rect?>(null) }
    val compactLimit = with(LocalDensity.current) { 72.dp.toPx() }
    fun frameAt(a: SurfaceAnchor, destination: Rect, p: Float, radius: Float): SurfaceFrame {
        val replaces = replacesSurfaceSource(sourceRole, a, destination)
        val seed = if (replaces) a else coexistingSurfaceMotionAnchor(a, destination, preserveCoexistingSource)
        return if (cardMorph && replaces) cardSurfaceFrame(seed, destination, p, radius, compactLimit)
            else surfaceFrame(seed, destination, p, radius)
    }
    return onGloballyPositioned { coordinates ->
        // The layer lives inside this callback: these are untransformed layout coordinates.
        topLeft = coordinates.localToScreen(Offset.Zero)
        layoutBounds = Rect(topLeft.x, topLeft.y, topLeft.x + coordinates.size.width, topLeft.y + coordinates.size.height)
        if (source != null) origin = sourceSurfaceOrigin(source, coordinates.localToScreen(Offset.Zero),
            coordinates.size.width.toFloat(), coordinates.size.height.toFloat())
    }.then(if (drawStart == null) Modifier else Modifier.drawWithContent {
        drawContent()
        // This must be outside both the moving layer and identity mix=0 branch.
        // Its first real CPU draw includes layout, source mapping and hidden content preparation.
        drawStart.markDrawn()
    }).graphicsLayer {
        val p = progress()
        if (spatial && !exitToBottom && anchor != null && size.width > 0f && size.height > 0f) {
            val destination = Rect(topLeft, size)
            val replaces = replacesSurfaceSource(sourceRole, anchor, destination)
            val frame = frameAt(anchor, destination, p, cornerRadius.toPx())
            transformOrigin = TransformOrigin.Center
            translationX = frame.bounds.center.x - destination.center.x
            translationY = frame.bounds.center.y - destination.center.y
            scaleX = frame.scale
            scaleY = frame.scale
            shape = SurfaceFrameShape(frame)
            clip = p < .9999f
            alpha = if (replaces && !anchor.embeddedIcon && anchor.visual?.available == true) 1f
                else if (replaces && anchor.embeddedIcon) {
                    val t = ((p - .025f) / .135f).coerceIn(0f, 1f)
                    t * t * (3f - 2f * t)
                }
                else if (!replaces && coexistingSurfaceAlpha != null) coexistingSurfaceAlpha(p).coerceIn(0f, 1f)
                else sourceSurfaceAlpha(p)
            return@graphicsLayer
        }
        transformOrigin = origin
        translationX = 0f
        clip = false
        translationY = if (spatial && exitToBottom)
            (1f - p.coerceIn(0f, 1f)) * surfaceExitDistance(topLeft.y, size.height, windowBottom) else 0f
        scaleX = if (spatial && !exitToBottom) sourceSurfaceScale(p) else 1f
        scaleY = scaleX
        // An unanchored close leaves as a solid sheet; only its final edge fades off-screen.
        alpha = if (exitToBottom) (p / .025f).coerceIn(0f, 1f) else sourceSurfaceAlpha(p)
    }.surfaceIdentity(progress, anchor = {
        if (spatial && !exitToBottom) anchor?.takeIf { a ->
            !a.embeddedIcon && layoutBounds?.let { replacesSurfaceSource(sourceRole, a, it) } == true
        }
        else null
    }, drawStart = drawStart,
        identityMix = if (cardMorph) ::cardIdentityMix else ::surfaceIdentityMix,
        frameAt = { a, destination, p -> if (cardMorph)
            cardSurfaceFrame(a, destination, p, 0f, compactLimit) else surfaceFrame(a, destination, p, 0f) },
        sourceMagnification = { a, p -> if (cardMorph) cardSourceMagnification(a, p, compactLimit) else 1f },
    ).drawWithContent {
        drawContent()
        val p = progress()
        if (spatial && !exitToBottom && anchor != null && p in .0001f.. .9999f) {
            val destination = Rect(topLeft, size)
            val frame = frameAt(anchor, destination, p, cornerRadius.toPx())
            // The original glass rim lives at the final content bounds. During an aspect-ratio
            // morph it gets cropped off, leaving apparently floating text. Put the optical edge
            // on the *moving* outline, and hand it back to the real rim as the clip opens fully.
            val insetRatio = minOf(frame.localClip.width / size.width, frame.localClip.height / size.height)
            val rimExposure = ((1f - insetRatio) * 8f).coerceIn(0f, 1f)
            val embeddedTail = if (anchor.embeddedIcon) {
                val t = ((p - .04f) / .16f).coerceIn(0f, 1f)
                t * t * (3f - 2f * t)
            } else 1f
            val strength = rimExposure * rimExposure * (3f - 2f * rimExposure) * embeddedTail
            if (strength > 0f) {
                val width = 1.dp.toPx() / frame.scale
                val bounds = frame.localClip
                val inset = width / 2f
                val extent = Size((bounds.width - width).coerceAtLeast(0f), (bounds.height - width).coerceAtLeast(0f))
                val rim = Brush.linearGradient(listOf(Color.White.copy(alpha = .38f),
                    Color.White.copy(alpha = .09f), Color.White.copy(alpha = .25f)), bounds.topLeft, bounds.bottomRight)
                drawRoundRect(rim, bounds.topLeft + Offset(inset, inset), extent,
                    CornerRadius((frame.localRadius - inset).coerceAtLeast(0f)), alpha = strength, style = Stroke(width))
            }
        }
    }
}
