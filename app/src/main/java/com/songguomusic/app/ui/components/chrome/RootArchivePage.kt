package com.songguomusic.app.ui.components.chrome

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.util.WeakHashMap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import com.songguomusic.app.ui.motion.LocalRootArchiveRetentionSlot
import androidx.compose.ui.unit.Dp
import com.songguomusic.app.ui.components.CaptureCoverBackdrop
import com.songguomusic.app.ui.components.CoverBackdrop
import com.songguomusic.app.ui.components.LocalCoverBackdrop
import com.songguomusic.app.ui.components.playbackPageBackground
import com.songguomusic.app.ui.screens.home.HomeListeningWallViewModel
import com.songguomusic.app.ui.screens.home.LocalRootListeningCoverReader
import com.songguomusic.app.ui.screens.home.MusicTimeArchiveScreen

/** The real archive is the third Root body, with its own record search in the content. */
@Composable
internal fun RootArchivePage(
    playbackGlassColor: Color,
    isPageActive: Boolean,
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    onScrollAtTopChanged: (Boolean) -> Unit = {},
    contentBottomPadding: Dp,
    browseBottomPadding: (() -> Dp)? = null,
    ownsBack: Boolean = isPageActive,
    selectedRim: RootArchiveSelectedRim? = null,
) {
    val archiveSlot = LocalRootArchiveRetentionSlot.current
    val retainedOffscreen = archiveSlot?.offscreen?.value == true
    val semantics = if (retainedOffscreen) Modifier.clearAndSetSemantics { hideFromAccessibility() }
    else Modifier.testTag("root_archive_page")
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { CoverBackdrop(layer) }
    val homeCoverReader: HomeListeningWallViewModel = hiltViewModel()
    CompositionLocalProvider(LocalCoverBackdrop provides backdrop, LocalRootArchiveSelectedRim provides selectedRim,
        LocalRootListeningCoverReader provides homeCoverReader) {
        Box(Modifier.fillMaxSize().then(semantics)) {
            CaptureCoverBackdrop { capture ->
                Box(Modifier.fillMaxSize().then(capture).playbackPageBackground(cacheMapping = true)) {
                    MusicTimeArchiveScreen(
                        onBack = onBack,
                        onOpenPlayer = onOpenPlayer,
                        playbackGlassColor = playbackGlassColor,
                        isPageActive = isPageActive,
                        ownsBack = ownsBack,
                        contentBottomPadding = contentBottomPadding,
                        browseBottomPadding = browseBottomPadding,
                        onScrollAtTopChanged = onScrollAtTopChanged,
                    )
                }
            }
        }
    }
}


internal val LocalRootArchiveSelectedRim = staticCompositionLocalOf<RootArchiveSelectedRim?> { null }

/** One visible selected tile can sit outside the sampled Root body when it cannot affect its glass. */
internal enum class ArchiveRimConsumer { Mini, Dock, Replica, Lens, Account }

internal data class ArchiveRimFootprint(val role: ArchiveRimConsumer?, val coordinates: Any, val bounds: Rect)

/** Every known live consumer must provide a distinct complete source footprint. */
internal fun archiveRimOutsideSamples(rim: Rect, samples: List<ArchiveRimFootprint>): Boolean {
    if (samples.isEmpty() || rim.isEmpty) return false
    val coordinates = HashSet<Any>()
    val roles = HashSet<ArchiveRimConsumer>()
    for (sample in samples) {
        val role = sample.role ?: return false
        if (!roles.add(role) || !coordinates.add(sample.coordinates)) return false
        val bounds = sample.bounds
        if (!bounds.left.isFinite() || !bounds.top.isFinite() || !bounds.right.isFinite() ||
            !bounds.bottom.isFinite() || bounds.isEmpty || bounds.inflate(1f).overlaps(rim)) return false
    }
    return ArchiveRimConsumer.Dock in roles && ArchiveRimConsumer.Account in roles
}

internal class RootArchiveSelectedRim {
    private val main = Handler(Looper.getMainLooper())
    private var touchInProgress by mutableStateOf(false)
    private var bounceInProgress by mutableStateOf(false)
    private var touchEpoch = 0L
    var selectedRim by mutableStateOf<ArchiveRimDrawing?>(null)
    private var overlayGeometry by mutableStateOf<ArchiveRimGeometry?>(null)
    var peerGeometryReady by mutableStateOf<(() -> Boolean)?>(null)
    var wallPageReady by mutableStateOf<(() -> Boolean)?>(null)
    private data class Sample(val local: Rect, val positioned: Rect)
    private val measuredFootprints = mutableMapOf<ArchiveRimConsumer?, WeakHashMap<LayoutCoordinates, Sample>>()
    private var footprintRevision by mutableStateOf(0)
    private var publishPending = false

    fun beginTouch() {
        touchEpoch++
        touchInProgress = true
    }

    fun endTouch() {
        val epoch = ++touchEpoch
        // Let an accepted click or the initial fling update its native pose before checking again.
        main.postDelayed({ if (touchEpoch == epoch) touchInProgress = false }, 220)
    }

    fun setBounceActive(active: Boolean) {
        if (bounceInProgress != active) bounceInProgress = active
    }

    fun placeOverlay(coordinates: LayoutCoordinates?) {
        overlayGeometry = coordinates?.let(::archiveRimGeometry)
    }

    fun noteGlassSample(role: ArchiveRimConsumer?, coordinates: LayoutCoordinates?, footprint: Rect) {
        if (coordinates == null || !coordinates.isAttached) return
        val sample = Sample(footprint, coordinates.boundsInWindow())
        val byCoordinates = measuredFootprints.getOrPut(role) { WeakHashMap() }
        if (byCoordinates.put(coordinates, sample) == sample || publishPending) return
        publishPending = true
        // This callback is part of recording. Notify the draw observers after recording returns.
        main.post {
            publishPending = false
            measuredFootprints.values.forEach { samples -> samples.entries.removeAll { !it.key.isAttached } }
            footprintRevision++
        }
    }

    // Read pose and geometry only. Phase lives in the draw function and never invalidates the source.
    private fun calculatePlacement(): ArchiveRimPlacement? {
        if (touchInProgress || bounceInProgress) return null
        if (peerGeometryReady?.invoke() != true) return null
        val rim = selectedRim ?: return null
        val pose = rim.pose() ?: return null
        val gridGeometry = rim.geometry() ?: return null
        val rootGeometry = overlayGeometry ?: return null
        val gridOrigin = archiveRimUnitOrigin(gridGeometry.coordinates) ?: return null
        val rootOrigin = archiveRimUnitOrigin(rootGeometry.coordinates) ?: return null
        val footprint = Rect(gridOrigin + pose.origin, Size(pose.side, pose.side))
        val visible = gridGeometry.coordinates.boundsInWindow()
        // Only the complete, untransformed tile in the actual visible monthly viewport.
        if (!visible.encloses(footprint) || !rootGeometry.coordinates.boundsInWindow().encloses(footprint))
            return null
        if (footprint.left < gridOrigin.x + pose.clipLeft || footprint.right > gridOrigin.x + pose.clipRight)
            return null
        if (!isOutsideGlassSamples(footprint)) return null
        return ArchiveRimPlacement(rim, pose, gridOrigin - rootOrigin)
    }

    /** Returns true only when [target] is clear of every live chrome glass consumer footprint (including blur apron). */
    fun isOutsideGlassSamples(target: Rect): Boolean {
        footprintRevision // invalidates only when a real optical consumer changes or appears
        val glassSamples = buildList {
            for ((role, byCoordinates) in measuredFootprints) for ((coordinate, sample) in byCoordinates) {
                if (!coordinate.isAttached) continue
                val origin = archiveRimUnitOrigin(coordinate) ?: return false
                add(ArchiveRimFootprint(role, coordinate, sample.local.translate(origin)))
            }
        }
        return archiveRimOutsideSamples(target, glassSamples)
    }


    val projection: ArchiveRimPlacement? by derivedStateOf {
        if (wallPageReady?.invoke() == true) calculatePlacement() else null
    }
}

internal fun Modifier.observeRootArchiveRimTouch(
    rim: RootArchiveSelectedRim,
    enabled: () -> Boolean = { true },
): Modifier = pointerInput(rim) {
    // Share the real pointer stream. All handling, hit tests and consumption stay with the original gestures.
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!enabled()) return@awaitEachGesture
        rim.beginTouch()
        try {
            do { val event = awaitPointerEvent(PointerEventPass.Initial) } while (event.changes.any { it.pressed })
        } finally {
            rim.endTouch()
        }
    }
}

internal class ArchiveRimDrawing(
    val geometry: () -> ArchiveRimGeometry?,
    val pose: () -> ArchiveRimPose?,
    val paint: DrawScope.(Float, Float) -> Unit,
)

internal data class ArchiveRimPose(
    val origin: Offset, val side: Float, val clipLeft: Float, val clipRight: Float, val tileSide: Int,
    val progress: Float = 0f,
)

internal data class ArchiveRimPlacement(
    val rim: ArchiveRimDrawing, val pose: ArchiveRimPose, val gridOffset: Offset,
)

internal data class ArchiveRimGeometry(val coordinates: LayoutCoordinates, val visible: Rect, val origin: Offset)

internal fun archiveRimGeometry(coordinates: LayoutCoordinates): ArchiveRimGeometry? {
    val origin = archiveRimUnitOrigin(coordinates) ?: return null
    return ArchiveRimGeometry(coordinates, coordinates.boundsInWindow(), origin)
}

private fun Rect.encloses(other: Rect): Boolean =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

private fun archiveRimUnitOrigin(coordinates: LayoutCoordinates): Offset? {
    if (!coordinates.isAttached || coordinates.size.width <= 0 || coordinates.size.height <= 0) return null
    val origin = coordinates.localToWindow(Offset.Zero)
    if (!origin.x.isFinite() || !origin.y.isFinite()) return null
    val width = coordinates.size.width.toFloat()
    val height = coordinates.size.height.toFloat()
    val rx = coordinates.localToWindow(Offset(width, 0f)) - origin
    val by = coordinates.localToWindow(Offset(0f, height)) - origin
    val rb = coordinates.localToWindow(Offset(width, height)) - origin
    if (kotlin.math.abs(rx.x - width) > 0.5f || kotlin.math.abs(rx.y) > 0.5f ||
        kotlin.math.abs(by.x) > 0.5f || kotlin.math.abs(by.y - height) > 0.5f ||
        kotlin.math.abs(rb.x - width) > 0.5f || kotlin.math.abs(rb.y - height) > 0.5f) return null
    return origin
}


@Composable
internal fun RootArchiveRimOverlay(rim: RootArchiveSelectedRim, modifier: Modifier) {
    DisposableEffect(rim) { onDispose { rim.placeOverlay(null) } }
    val density = LocalDensity.current
    Box(modifier.onGloballyPositioned(rim::placeOverlay)) {
        val projection = rim.projection
        if (projection != null) {
            val pose = projection.pose
            val marginPx = with(density) { 4.dp.toPx() }
            val offset = projection.gridOffset + pose.origin
            val boxLeft = kotlin.math.floor(offset.x - marginPx).toInt()
            val boxTop = kotlin.math.floor(offset.y - marginPx).toInt()
            val boxW = kotlin.math.ceil(pose.side + marginPx * 2f).toInt().coerceAtLeast(1)
            val boxH = kotlin.math.ceil(pose.side + marginPx * 2f).toInt().coerceAtLeast(1)
            Box(
                Modifier
                    .layout { measurable, _ ->
                        val placeable = measurable.measure(Constraints.fixed(boxW, boxH))
                        layout(boxW, boxH) { placeable.place(boxLeft, boxTop) }
                    }
                    .graphicsLayer()
                    .drawBehind {
                        val live = rim.projection ?: return@drawBehind
                        val livePose = live.pose
                        val liveOffset = live.gridOffset + livePose.origin
                        val dx = liveOffset.x - boxLeft
                        val dy = liveOffset.y - boxTop
                        val scale = livePose.side / livePose.tileSide
                        val clipL = (live.gridOffset.x + livePose.clipLeft - boxLeft).coerceAtLeast(0f)
                        clipRect(left = clipL, top = 0f, right = size.width, bottom = size.height) {
                            withTransform({ translate(dx, dy); scale(scale, scale, pivot = Offset.Zero) }) {
                                val previous = drawContext.size
                                drawContext.size = Size(livePose.tileSide.toFloat(), livePose.tileSide.toFloat())
                                try { live.rim.paint(this, livePose.progress, scale) }
                                finally { drawContext.size = previous }
                            }
                        }
                    },
            )
        }
    }
}
