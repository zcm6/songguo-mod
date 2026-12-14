package com.songguomusic.app.ui.components

import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.PageMenuSnapshot
import com.songguomusic.app.ui.motion.SurfaceAnchor
import com.songguomusic.app.ui.motion.SurfaceHandoff
import com.songguomusic.app.ui.motion.SurfaceSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One optional dialog-to-page selection. Its host owns the navigation/return eligibility. */
internal class GlassDialogPageHandoff internal constructor(
    val sourceOwner: String,
    private val source: SurfaceSource,
    internal val sourceView: View,
) {
    enum class Phase { READY, CAPTURING, HIDDEN, COVERED, RESTORING, DISPOSED }

    var phase by mutableStateOf(Phase.READY)
        private set
    var destinationOwner by mutableStateOf<String?>(null)
        private set
    var entryAnchor by mutableStateOf<SurfaceAnchor?>(null)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    internal var revision by mutableIntStateOf(0)
        private set
    private var liveAnchor: () -> SurfaceAnchor? = { null }
    private var snapshot: PageMenuSnapshot? = null
    private var handoff: SurfaceHandoff? = null
    private var job: Job? = null
    internal var windowPaints by mutableIntStateOf(0)
        private set
    internal var hiddenWindowApplied by mutableStateOf(false)
        private set
    internal var sourceWindowPaints by mutableIntStateOf(0)
        private set
    internal var returnScenePaints by mutableIntStateOf(0)
        private set
    internal var returnScenePlaced by mutableStateOf(false)
        private set
    internal var returnPreparationTimedOut by mutableStateOf(false)
        private set
    internal var departingPageVisible by mutableStateOf(false)
        private set

    val interactive: Boolean get() = phase == Phase.READY
    // The frozen carrier can keep painting while the already-placed live card
    // receives input during its return preparation.
    val acceptsInput: Boolean get() = interactive || isReturning
    val pending: Boolean get() = phase == Phase.CAPTURING
    val covered: Boolean get() = phase == Phase.HIDDEN || phase == Phase.COVERED
    val isHidden: Boolean get() = covered
    val isReturning: Boolean get() = phase == Phase.RESTORING
    val inlineOverlayPresented: Boolean get() = phase == Phase.READY || phase == Phase.CAPTURING
    val inlineScenePlaced: Boolean get() = inlineOverlayPresented || isReturning || isHidden

    /** The actual retained row supplies current screen coordinates; no history fallback. */
    fun returnAnchor(): SurfaceAnchor? = liveAnchor()

    /** A departing page keeps its own live/fallback anchor across a new selection. */
    fun retainedReturnAnchor(): () -> SurfaceAnchor? {
        val anchor = liveAnchor
        val fallback = entryAnchor
        return { anchor() ?: fallback }
    }

    fun activateReturningInput() {
        if (isReturning) Snapshot.withMutableSnapshot { finishReadyState() }
    }

    /** Called synchronously by the accepted navigation callback, after a new entry exists. */
    fun bindDestination(owner: String) {
        if (phase != Phase.HIDDEN || destinationOwner != null || owner == sourceOwner || owner.isBlank()) return
        destinationOwner = owner
    }

    /** Host calls once the return is committed and its source is current again. */
    fun restoreSource(departureVisible: Boolean) {
        departingPageVisible = departureVisible
        if (phase == Phase.HIDDEN || phase == Phase.COVERED) prepareRestore(clearFailure = true)
    }

    private fun prepareRestore(clearFailure: Boolean) {
        Snapshot.withMutableSnapshot {
            revision++
            windowPaints = 0
            returnScenePaints = 0
            returnScenePlaced = false
            returnPreparationTimedOut = false
            if (clearFailure) failure = null
            val retained = snapshot
            if (retained != null && retained.layer.size.width > 0 && retained.layer.size.height > 0) {
                // Keep one visible carrier until the live, placed scene itself has drawn.
                // Main OnDraw alone cannot acknowledge a previously unplaced subtree.
                retained.presented = true
                phase = Phase.RESTORING
            } else {
                failure = failure ?: "The retained inline scene is unavailable for return preparation"
                finishReadyState()
            }
        }
    }

    fun dispose() {
        if (phase == Phase.DISPOSED) return
        revision++
        job?.cancel()
        job = null
        handoff?.complete()
        handoff = null
        clearOwnSnapshot()
        phase = Phase.DISPOSED
        departingPageVisible = false
        destinationOwner = null
        entryAnchor = null
        liveAnchor = { null }
    }

    private fun clearOwnSnapshot() {
        if (source.pageMenu === snapshot) source.pageMenu = null
        source.releasePageMenu(this)
        snapshot = null
    }

    internal fun begin(layer: GraphicsLayer, position: Offset, sourceKey: String?): Int? {
        activateReturningInput()
        if (!interactive || layer.size.width <= 0 || layer.size.height <= 0) return null
        val live = sourceKey?.let { key -> { source.returnAnchor(key) } }
            ?: source.recentAnchorReturnTarget()
        val anchor = if (sourceKey != null) live() else source.recentAnchor()
        val visual = anchor?.visual
        if (anchor == null || visual == null || !visual.hasRecordedPixels) {
            failure = "The selected live row has no painted source anchor"
            return null
        }
        val token = ++revision
        entryAnchor = anchor
        liveAnchor = live
        destinationOwner = null
        failure = null
        windowPaints = 0
        hiddenWindowApplied = false
        sourceWindowPaints = 0
        returnScenePaints = 0
        returnScenePlaced = false
        returnPreparationTimedOut = false
        departingPageVisible = false
        phase = Phase.CAPTURING
        val retained = PageMenuSnapshot(sourceOwner, layer, position).apply { presented = false }
        snapshot = retained
        source.retainPageMenu(this, retained)
        handoff = source.beginHandoff {
            if (revision == token && phase == Phase.HIDDEN) phase = Phase.COVERED
            // The original card is also the return underlay. Covering it does not release it.
        }
        return token
    }

    internal fun attachJob(value: Job) { job = value }
    internal fun current(token: Int): Boolean = revision == token && phase != Phase.DISPOSED
    internal fun ownSnapshot(): PageMenuSnapshot? = snapshot

    internal fun hideForNavigation(token: Int): Boolean {
        if (!current(token) || phase != Phase.CAPTURING) return false
        val anchor = entryAnchor ?: return false
        // The last touch slot can change while Main prepares the retained scene.
        source.recordAnchor(anchor, liveAnchor)
        Snapshot.withMutableSnapshot {
            snapshot?.presented = true
            phase = Phase.HIDDEN
        }
        return true
    }

    internal fun hiddenWindowSubmitted() { if (isHidden) hiddenWindowApplied = true }
    internal fun paintedSourceWindow(token: Int, count: Int) {
        if (current(token) && pending) sourceWindowPaints = count
    }

    internal fun navigationFinished(token: Int) {
        if (!current(token)) return
        if (destinationOwner == null) abort(token, "Navigation did not bind a destination")
    }

    internal fun abort(token: Int, reason: String) {
        if (!current(token)) return
        failure = reason
        handoff?.complete()
        handoff = null
        if (phase == Phase.CAPTURING) {
            clearOwnSnapshot()
            phase = Phase.READY
            destinationOwner = null
        } else {
            prepareRestore(clearFailure = false)
        }
    }

    internal fun paintedWindow(token: Int) {
        if (current(token) && isReturning) windowPaints++
    }

    /** Posted by the live scene's own completed record/draw, never by Main OnDraw. */
    internal fun paintedReturnScene(token: Int, placed: Boolean, width: Float, height: Float) {
        if (current(token) && isReturning && returnScenePaints < 2 && placed && width > 0f && height > 0f) {
            returnScenePlaced = true
            returnScenePaints++
        }
    }

    internal fun finishRestore(token: Int) {
        if (!current(token) || !isReturning || !returnScenePlaced || returnScenePaints < 2) return
        Snapshot.withMutableSnapshot { finishReadyState() }
    }

    private fun finishReadyState() {
        handoff?.complete()
        handoff = null
        clearOwnSnapshot()
        destinationOwner = null
        entryAnchor = null
        liveAnchor = { null }
        job = null
        phase = Phase.READY
        departingPageVisible = false
    }

    internal fun restoreTimedOut(token: Int) {
        if (!current(token) || !isReturning) return
        Snapshot.withMutableSnapshot {
            failure = "Restored inline scene did not submit two placed scene draws"
            returnPreparationTimedOut = true
            // A failed preparation remains observable, but must not lock the card forever.
            // The live scene is already requested for placement; allow cancel/retry again.
            finishReadyState()
        }
    }
}

@Composable
internal fun rememberGlassDialogPageHandoff(sourceOwner: String): GlassDialogPageHandoff {
    val source = LocalSurfaceSource.current
    val sourceView = LocalView.current
    val session = remember(source, sourceOwner, sourceView) { GlassDialogPageHandoff(sourceOwner, source, sourceView) }
    DisposableEffect(session) { onDispose { session.dispose() } }
    return session
}

/** The same page handoff context may be supplied by its owning destination as well. */
internal val LocalGlassDialogPageHandoff = staticCompositionLocalOf<GlassDialogPageHandoff?> { null }
private val LocalGlassDialogPageAction = staticCompositionLocalOf<((String?, () -> Unit) -> Unit)?> { null }

/** Opens from the chosen row without scheduling the panel's downward dismissal. */
@Composable
internal fun glassOpenPageAction(sourceKey: String? = null, action: () -> Unit): () -> Unit {
    val page = LocalGlassDialogPageAction.current
    val ordinaryExit = glassDismissAction(action)
    val current by rememberUpdatedState(action)
    val currentKey by rememberUpdatedState(sourceKey)
    return remember(page, ordinaryExit) {
        { val selected = current
            if (page == null) ordinaryExit() else page(currentKey, selected) }
    }
}

/** Keeps the original DrawNodes alive while the Activity draws the card below the new page. */
@Composable
internal fun rememberGlassDialogPageCapture(session: GlassDialogPageHandoff?): Pair<Modifier, ((String?, () -> Unit) -> Unit)?> {
    if (session == null) return Modifier to null
    val layer = rememberGraphicsLayer()
    // The retained underlay owns layer until READY. Preparing its live replacement
    // must not mutate that same display list while the underlay is still visible.
    val preparationLayer = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Zero) }
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val scope = rememberCoroutineScope()
    val request: (String?, () -> Unit) -> Unit = { key, action ->
        val token = session.begin(layer, position, key)
        if (token != null) session.attachJob(scope.launch {
            val retained = session.ownSnapshot()
            var actualPaints = 0
            val sourceView = session.sourceView
            val observer = ViewTreeObserver.OnDrawListener {
                sourceView.post {
                    if (session.current(token) && retained?.painted?.isCompleted == true) {
                        actualPaints++
                        session.paintedSourceWindow(token, actualPaints)
                    }
                }
            }
            sourceView.viewTreeObserver.addOnDrawListener(observer)
            val painted = try {
                retained != null && withTimeoutOrNull(500) {
                    sourceView.postInvalidateOnAnimation()
                    retained.painted.await()
                    while (session.current(token) && actualPaints < 2) {
                        sourceView.postInvalidateOnAnimation()
                        withFrameNanos { }
                    }
                    session.current(token) && actualPaints >= 2
                } == true
            } finally {
                if (sourceView.viewTreeObserver.isAlive) sourceView.viewTreeObserver.removeOnDrawListener(observer)
            }
            if (!painted) session.abort(token, "Owning Activity did not paint the dialog underlay")
            else {
                withFrameNanos { }
                withFrameNanos { }
                if (session.hideForNavigation(token)) {
                    // Main's OnDraw acknowledges the placement/presentation switch. Both
                    // carriers share this drawing tree; no independent window is hidden.
                    val hidden = withTimeoutOrNull(500) {
                        while (session.current(token) && !session.hiddenWindowApplied) withFrameNanos { }
                        session.current(token) && session.hiddenWindowApplied
                    } == true
                    if (!hidden) session.abort(token, "Main did not draw the hidden inline carrier")
                    else {
                        withFrameNanos { }
                        try { if (session.current(token)) action() }
                        finally { session.navigationFinished(token) }
                    }
                }
            }
        })
    }
    val capture = Modifier.onGloballyPositioned {
        coordinates[0] = it
        position = it.localToScreen(Offset.Zero)
    }.drawWithContent {
        val returning = session.isReturning
        // A View redraw can only replay a cached RenderNode. Observe this bounded
        // acknowledgement here so the first completed scene draw invalidates this
        // DrawNode for the second record, then stop producing acknowledgements.
        val preparedPaints = if (returning) session.returnScenePaints else 2
        val drawnLayer = if (returning) preparationLayer else layer
        if (session.interactive || returning) drawnLayer.record { this@drawWithContent.drawContent() }
        drawLayer(drawnLayer)
        if (returning && preparedPaints < 2) {
            val token = session.revision
            // Reaching this live DrawNode proves placement; attached positive geometry also
            // excludes a disposed or empty scene. A transparent Canvas group still records
            // and traverses this content, unlike an alpha-zero graphicsLayer that can cull it.
            val placed = coordinates[0]?.isAttached == true
            val width = size.width
            val height = size.height
            session.sourceView.post { session.paintedReturnScene(token, placed, width, height) }
        }
    }
    return capture to request
}

@Composable
internal fun ProvideGlassDialogPageAction(session: GlassDialogPageHandoff?, action: ((String?, () -> Unit) -> Unit)?, content: @Composable () -> Unit) {
    if (action == null) content()
    else CompositionLocalProvider(LocalGlassDialogPageHandoff provides session,
        LocalGlassDialogPageAction provides action, content = content)
}

/** The optional page carrier stays in Main's drawing tree; no window attributes change. */
@Composable
internal fun GlassDialogPageWindow(session: GlassDialogPageHandoff?) {
    if (session == null) return
    val view = LocalView.current
    val token = session.revision
    DisposableEffect(view, session, token) {
        val observer = ViewTreeObserver.OnDrawListener {
            val hidden = session.isHidden
            val returning = session.isReturning
            if (hidden || returning) {
                view.post {
                    if (session.current(token) && hidden && session.isHidden) session.hiddenWindowSubmitted()
                    if (returning) session.paintedWindow(token)
                }
            }
        }
        view.viewTreeObserver.addOnDrawListener(observer)
        onDispose {
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnDrawListener(observer)
        }
    }
    LaunchedEffect(session, token, session.isReturning) {
        if (!session.isReturning) return@LaunchedEffect
        val painted = withTimeoutOrNull(750) {
            while (session.current(token) && session.returnScenePaints < 2) {
                view.postInvalidateOnAnimation()
                withFrameNanos { }
            }
            session.current(token) && session.returnScenePlaced && session.returnScenePaints >= 2
        } == true
        if (painted) {
            withFrameNanos { }
            withFrameNanos { }
            // The live card can accept input already, but the retiring page must
            // finish painting above the frozen underlay before carriers swap.
            snapshotFlow { !session.departingPageVisible }.first { it }
            session.finishRestore(token)
        } else {
            snapshotFlow { !session.departingPageVisible }.first { it }
            session.restoreTimedOut(token)
        }
    }
}
