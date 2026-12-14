package com.songguomusic.app.visual.emily

import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.RequestDisallowInterceptTouchEvent
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.viewinterop.AndroidView
import com.songguomusic.app.ui.motion.RecordedSceneFrames

/**
 * Keeps [EmilySceneView]'s WebView hardware layer mounted at a fixed, unscaled 1:1 viewport
 * outside NavHost and backdrop captures, then replays its recorded [GraphicsLayer] inside
 * ImmersiveScreen's scaling/clipping transforms (mirroring RetainedDailyCdSceneHost).
 *
 * This prevents Skia Vulkan HWUI from dropping or clearing the WebViewFunctor layer during
 * 120Hz predictive-back scaling and committed return animations.
 */
internal val LocalRetainedEmilyScene = staticCompositionLocalOf<RetainedEmilyScene?> { null }

internal class RetainedEmilyScene(private val layer: GraphicsLayer) {
    private val frames = RecordedSceneFrames()
    var currentLease by mutableStateOf<EmilySceneRetainer.Lease?>(null)
        private set
    var viewport by mutableStateOf(IntSize.Zero)
        private set
    private var recordedLease: EmilySceneRetainer.Lease? = null
    private var recordedDensity = 1f
    private var recordedFontScale = 1f
    private var recordedLayoutDirection = LayoutDirection.Ltr
    private var recordedSize = IntSize.Zero

    fun bind(lease: EmilySceneRetainer.Lease) {
        if (lease.isCurrent) {
            lease.view.hostedInProjection = true
            currentLease = lease
        }
    }

    fun resize(lease: EmilySceneRetainer.Lease, size: IntSize) {
        if (lease.isCurrent && currentLease === lease && size.width > 0 && size.height > 0 && viewport != size) {
            viewport = size
        }
    }

    fun release(lease: EmilySceneRetainer.Lease) {
        lease.view.hostedInProjection = false
        lease.view.onDisallowIntercept = null
        if (currentLease === lease) currentLease = null
        forget(lease.view)
        lease.release()
    }

    fun close() {
        val active = currentLease
        currentLease = null
        recordedLease = null
        if (active != null) {
            active.view.hostedInProjection = false
            active.view.onDisallowIntercept = null
            active.release()
        }
    }

    fun forget(producer: EmilySceneView) {
        if (recordedLease?.view !== producer) return
        recordedLease = null
        if (layer.isReleased || recordedSize.width <= 0 || recordedSize.height <= 0) return
        layer.record(Density(recordedDensity, recordedFontScale), recordedLayoutDirection, recordedSize) { }
    }

    fun record(scope: androidx.compose.ui.graphics.drawscope.ContentDrawScope, lease: EmilySceneRetainer.Lease) {
        if (!lease.isCurrent || currentLease !== lease || viewport.width <= 0 || viewport.height <= 0) return
        with(scope) { layer.record { this@with.drawContent() } }
        recordedDensity = scope.density
        recordedFontScale = scope.fontScale
        recordedLayoutDirection = scope.layoutDirection
        recordedSize = scope.size.toIntSize()
        recordedLease = lease
        frames.didRecord()
    }

    fun draw(lease: EmilySceneRetainer.Lease, scope: DrawScope) {
        // Only the projection observes contentSignal; the producer never subscribes to its own writes.
        frames.contentSignal
        if (lease.isCurrent && currentLease === lease && recordedLease === lease &&
            !layer.isReleased &&
            layer.size.width.toFloat() == scope.size.width &&
            layer.size.height.toFloat() == scope.size.height
        ) {
            with(scope) { drawLayer(layer) }
        }
    }
}

@Composable
internal fun RetainedEmilySceneHost(content: @Composable () -> Unit) {
    val layer = rememberGraphicsLayer()
    val scene = remember(layer) { RetainedEmilyScene(layer) }
    DisposableEffect(scene) {
        onDispose { scene.close() }
    }
    CompositionLocalProvider(LocalRetainedEmilyScene provides scene) {
        Box(Modifier.fillMaxSize()) {
            RetainedEmilySceneProducer(scene)
            content()
        }
    }
}

@Composable
private fun RetainedEmilySceneProducer(scene: RetainedEmilyScene) {
    val lease = scene.currentLease ?: return
    val viewport = scene.viewport
    if (viewport.width <= 0 || viewport.height <= 0) return
    key(lease) {
        DisposableEffect(scene, lease) {
            onDispose { scene.forget(lease.view) }
        }
        Layout(
            modifier = Modifier
                .testTag("retained_emily_host")
                .clearAndSetSemantics { }
                .drawWithContent { scene.record(this, lease) },
            content = {
                AndroidView(
                    factory = { lease.view },
                    modifier = Modifier.clearAndSetSemantics { },
                    // EmilySceneRetainer owns reuse, buffer parking and disposal.
                    onRelease = { },
                )
            },
        ) { measurables, constraints ->
            val current = scene.viewport
            val width = current.width.coerceIn(1, constraints.maxWidth.coerceAtLeast(1))
            val height = current.height.coerceIn(1, constraints.maxHeight.coerceAtLeast(1))
            val placeable = measurables.single().measure(Constraints.fixed(width, height))
            layout(width, height) { placeable.place(0, 0) }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun RetainedEmilySceneProjection(
    host: RetainedEmilyScene,
    lease: EmilySceneRetainer.Lease,
    interactive: Boolean,
    modifier: Modifier,
    onBindView: (EmilySceneView) -> Unit,
    onUpdateView: (EmilySceneView) -> Unit,
    onDisposeLease: () -> Unit,
) {
    val currentInteractive by rememberUpdatedState(interactive)
    val currentOnDispose by rememberUpdatedState(onDisposeLease)
    val disallowIntercept = remember { RequestDisallowInterceptTouchEvent() }

    DisposableEffect(host, lease) {
        if (lease.isCurrent) {
            lease.view.hostedInProjection = true
            lease.view.onDisallowIntercept = disallowIntercept
            onBindView(lease.view)
            host.bind(lease)
        }
        onDispose {
            currentOnDispose()
            host.release(lease)
        }
    }

    SideEffect {
        if (lease.isCurrent) {
            lease.view.hostedInProjection = true
            lease.view.onDisallowIntercept = disallowIntercept
            onUpdateView(lease.view)
        }
    }

    Box(
        modifier
            .onSizeChanged { host.resize(lease, it) }
            .pointerInteropFilter(requestDisallowInterceptTouchEvent = disallowIntercept) { event: MotionEvent ->
                if (!currentInteractive || !lease.isCurrent) false
                else lease.view.dispatchProjectedTouchEvent(event)
            }
            .drawWithContent { host.draw(lease, this) },
    )
}
