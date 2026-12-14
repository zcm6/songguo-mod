package com.songguomusic.app.ui.components.chrome

import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.math.roundToInt
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion

@Composable
internal fun rememberAccountHaloPhase(visible: () -> Boolean): AccountHaloPhase {
    val motion = LocalSongMotion.current
    val phase = remember { AccountHaloPhase() }
    val latestVisible by rememberUpdatedState(visible)
    val needsFrames by remember { derivedStateOf { latestVisible() } }
    val period = (6_800_000_000.0 * motion.manualDurationScale).coerceAtLeast(1.0)
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = motion.animationsEnabled && LocalDecorativeMotionAllowed.current &&
        LocalWindowInfo.current.isWindowFocused && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && needsFrames
    val sharedClock = com.songguomusic.app.ui.motion.LocalSharedDecorativeClock.current
    if (sharedClock != null) {
        DisposableEffect(sharedClock, animate, period, phase) {
            if (!animate) return@DisposableEffect onDispose { }
            var previous = 0L
            val listener: (Long) -> Unit = { now ->
                if (previous != 0L) {
                    val elapsed = (now - previous).coerceIn(0L, 100_000_000L)
                    if (elapsed > 0L) phase.advance(elapsed, period)
                }
                previous = now
            }
            sharedClock.addDirectListener(listener)
            onDispose { sharedClock.removeDirectListener(listener) }
        }
    } else {
        LaunchedEffect(animate, period) {
            if (!animate) return@LaunchedEffect
            var previous = withFrameNanos { it }
            while (true) {
                delay(ACCOUNT_HALO_FRAME_INTERVAL_MS)
                withFrameNanos { now ->
                    val elapsed = now - previous
                    if (elapsed > 0L) phase.advance(elapsed, period)
                    previous = now
                }
            }
        }
    }
    return phase
}

private const val ACCOUNT_HALO_FRAME_INTERVAL_MS = 33L

@Composable
internal fun AccountButtonHalo(
    modifier: Modifier,
    phase: AccountHaloPhase,
    bounded: Boolean,
    opacity: () -> Float,
) {
    val view = LocalView.current
    // Keep the same draw slot and shader when the dock starts moving or a card takes over.
    // Only the right to update its small native display list changes at rest.
    val layer = if (Build.VERSION.SDK_INT >= 33 &&
        view.isAttachedToWindow && view.isHardwareAccelerated
    ) {
        remember(view) { runCatching { BoundedAccountHaloLayer(view) }.getOrNull() }
    } else null
    val anchor = modifier.testTag("chrome_account_halo")
    if (Build.VERSION.SDK_INT >= 33 && layer != null) {
        BoundedAccountButtonHalo(anchor, phase, opacity, layer, direct = bounded)
    } else {
        Box(anchor.accountHaloPaint(phase) {
            val alpha = opacity()
            if (alpha <= .001f) null else AccountHaloPaint(center, size.minDimension * .5f, alpha)
        })
    }
}

private val AccountHaloOutset = 8.dp

@Stable
internal class AccountHaloPhase : FloatState {
    private val current = mutableFloatStateOf(.07f)
    private var liveValue = .07f
    override val floatValue: Float get() = current.floatValue
    override val value: Float get() = floatValue
    private var drawFrame: ((Float) -> Boolean)? = null

    fun advance(elapsedNanos: Long, period: Double) {
        val phase = ((liveValue + elapsedNanos / period) % 1.0).toFloat()
        liveValue = phase
        // Registering a listener is not a draw acknowledgement. A hidden, detached or
        // discarded node must let the observed Compose layer (including the carrier) redraw.
        if (drawFrame?.invoke(phase) != true) {
            current.floatValue = phase
        }
    }

    fun attach(draw: (Float) -> Boolean) {
        drawFrame = draw
        if (!draw(liveValue)) current.floatValue = liveValue
    }

    fun detach(draw: (Float) -> Boolean) {
        if (drawFrame === draw) {
            drawFrame = null
            current.floatValue = liveValue
        }
    }
}

internal data class AccountHaloPaint(val center: Offset, val radius: Float, val opacity: Float)

/** The moving carrier and dock use the same light phase and the same optical profile. */
@Composable
internal fun Modifier.accountHaloPaint(phase: FloatState, geometry: DrawScope.() -> AccountHaloPaint?): Modifier {
    val optics = remember {
        if (Build.VERSION.SDK_INT >= 33) runCatching { AccountHaloOptics() }.getOrNull() else null
    }
    val currentGeometry by rememberUpdatedState(geometry)
    return graphicsLayer().drawWithCache {
        val innerRim = .35.dp.toPx()
        if (Build.VERSION.SDK_INT >= 33 && optics != null) {
            onDrawBehind {
                val halo = currentGeometry() ?: return@onDrawBehind
                drawAccountHaloOptics(optics, phase.floatValue, halo)
            }
        } else {
            val prism = Brush.sweepGradient(
                0f to Color(0x8090DFFF),
                .12f to Color(0xD0E4FFFF),
                .23f to Color(0xF0FFD779),
                .34f to Color(0x99FF5652),
                .45f to Color(0x604F49A8),
                .56f to Color(0xCD689DFF),
                .68f to Color(0xFFE4FEFF),
                .77f to Color(0xEDFFEC88),
                .86f to Color(0xBAFF977A),
                .94f to Color(0x634E6BC4),
                1f to Color(0x8090DFFF),
                center = Offset.Zero,
            )
            val glow = Stroke(5.dp.toPx())
            val edge = Stroke(1.3.dp.toPx())
            onDrawBehind {
                val halo = currentGeometry() ?: return@onDrawBehind
                val radius = (halo.radius - innerRim).coerceAtLeast(0f)
                translate(halo.center.x, halo.center.y) {
                    rotate(phase.floatValue * 360f, pivot = Offset.Zero) {
                        drawCircle(prism, radius, center = Offset.Zero, alpha = .28f * halo.opacity, style = glow)
                        drawCircle(prism, radius, center = Offset.Zero, alpha = halo.opacity, style = edge)
                    }
                }
            }
        }
    }
}

@Composable
@RequiresApi(33)
private fun BoundedAccountButtonHalo(
    modifier: Modifier,
    phase: AccountHaloPhase,
    opacity: () -> Float,
    layer: BoundedAccountHaloLayer,
    direct: Boolean,
) {
    DisposableEffect(layer) { onDispose { layer.release() } }
    if (direct) {
        DisposableEffect(phase, layer) {
            val drawFrame = layer::onPhase
            phase.attach(drawFrame)
            onDispose {
                phase.detach(drawFrame)
                layer.hide()
            }
        }
    }
    val latestOpacity by rememberUpdatedState(opacity)
    // The account button and its recorded glass anchor keep their original size.
    Box(modifier) {
        Box(Modifier.matchParentSize().layout { measurable, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val bleed = ceil(AccountHaloOutset.toPx()).toInt() + 1
            val paint = measurable.measure(Constraints.fixed(width + 2 * bleed, height + 2 * bleed))
            layout(width, height) { paint.place(-bleed, -bleed) }
        }.graphicsLayer().drawBehind {
            // Keep observing the clock until a visible native frame takes over.
            val paintPhase = phase.floatValue
            val alpha = latestOpacity()
            if (alpha > .001f) {
                val bleed = ceil(AccountHaloOutset.toPx()).toInt() + 1
                val radius = (size.minDimension - 2 * bleed) * .5f
                layer.draw(this, center, radius, alpha, paintPhase, direct)
            } else {
                layer.hide()
            }
        })
    }
}

/** Only the dock halo's drawing commands live in this node. */
@RequiresApi(33)
private class BoundedAccountHaloLayer(private val owner: View) {
    private val node = RenderNode("SongAccountHalo").apply {
        setClipToOutline(false)
        setClipToBounds(true)
    }
    private val optics = AccountHaloOptics()
    private val scope = CanvasDrawScope()
    private var hasGeometry = false
    private var cachedWidth = 0
    private var cachedHeight = 0
    private var cachedDensity = Float.NaN
    private var cachedFontScale = Float.NaN
    private var cachedDirection = LayoutDirection.Ltr
    private var cachedCenter = Offset.Zero
    private var cachedRadius = Float.NaN
    private var cachedOpacity = Float.NaN
    private var cachedDensityObj: Density = Density(1f, 1f)
    private var phase = .07f

    fun onPhase(value: Float): Boolean {
        phase = value
        if (!hasGeometry || !node.hasDisplayList() || !owner.isAttachedToWindow ||
            !owner.isHardwareAccelerated) return false
        val parent = owner.parent ?: return false
        record()
        // Schedule the same ViewRoot while the parent display list keeps its node reference.
        parent.onDescendantInvalidated(owner, owner)
        return true
    }

    fun draw(target: DrawScope, center: Offset, radius: Float, opacity: Float, livePhase: Float, direct: Boolean) {
        val canvas = target.drawContext.canvas.nativeCanvas
        if (!direct || !canvas.isHardwareAccelerated) {
            hide()
            with(target) { drawAccountHaloOptics(optics, livePhase, center, radius, opacity) }
            return
        }
        val w = target.size.width.roundToInt()
        val h = target.size.height.roundToInt()
        val changed = !hasGeometry || cachedWidth != w || cachedHeight != h ||
            cachedDensity != target.density || cachedFontScale != target.fontScale ||
            cachedDirection != target.layoutDirection || cachedCenter != center ||
            cachedRadius != radius || cachedOpacity != opacity
        if (changed || !node.hasDisplayList()) {
            if (cachedDensity != target.density || cachedFontScale != target.fontScale) {
                cachedDensityObj = Density(target.density, target.fontScale)
            }
            hasGeometry = true
            cachedWidth = w
            cachedHeight = h
            cachedDensity = target.density
            cachedFontScale = target.fontScale
            cachedDirection = target.layoutDirection
            cachedCenter = center
            cachedRadius = radius
            cachedOpacity = opacity
            node.setPosition(0, 0, w, h)
            record()
        }
        canvas.drawRenderNode(node)
    }

    fun hide() {
        hasGeometry = false
    }

    fun release() {
        hide()
        node.discardDisplayList()
    }

    private fun record() {
        val canvas = node.beginRecording(cachedWidth, cachedHeight)
        try {
            scope.draw(cachedDensityObj, cachedDirection, Canvas(canvas),
                Size(cachedWidth.toFloat(), cachedHeight.toFloat())) {
                drawAccountHaloOptics(optics, phase, cachedCenter, cachedRadius, cachedOpacity)
            }
        } finally {
            node.endRecording()
        }
    }
}

@RequiresApi(33)
private fun DrawScope.drawAccountHaloOptics(optics: AccountHaloOptics, phase: Float, halo: AccountHaloPaint) =
    drawAccountHaloOptics(optics, phase, halo.center, halo.radius, halo.opacity)

@RequiresApi(33)
private fun DrawScope.drawAccountHaloOptics(
    optics: AccountHaloOptics, phase: Float, center: Offset, radius: Float, opacity: Float,
) {
    val rimRadius = (radius - .35.dp.toPx()).coerceAtLeast(0f)
    val reach = rimRadius + AccountHaloOutset.toPx()
    translate(center.x, center.y) {
        optics.geometry(rimRadius, 1.dp.toPx())
        optics.phase(phase)
        drawRect(optics.brush, topLeft = Offset(-reach, -reach), size = Size(reach * 2f, reach * 2f),
            alpha = opacity)
    }
}

@RequiresApi(33)
private class AccountHaloOptics {
    private val shader = RuntimeShader(AccountHaloShader)
    val brush = ShaderBrush(shader)
    private var radius = Float.NaN
    private var density = Float.NaN

    fun geometry(radius: Float, pixelsPerDp: Float) {
        if (radius == this.radius && pixelsPerDp == density) return
        this.radius = radius
        density = pixelsPerDp
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("pixelsPerDp", pixelsPerDp)
    }

    fun phase(phase: Float) = shader.setFloatUniform("phase", phase)
}

// The long reflected arcs and the spectral fringe travel independently around the same rim.
private const val AccountHaloShader = """
    uniform float radius;
    uniform float pixelsPerDp;
    uniform float phase;

    half4 main(float2 p) {
        float across = (length(p) - radius) / pixelsPerDp;
        float d = abs(across);
        if (d > 8.0) return half4(0.0);
        float angle = atan(p.y, p.x);
        float time = phase * 6.2831853;
        float sweep = angle - time - .34 * sin(2.0 * time);
        float reflection = pow(.5 + .5 * cos(sweep), 2.5 + .85 * sin(time * 2.0));
        float returning = pow(.5 + .5 * cos(angle - time + 2.9 + .50 * sin(3.0 * time)), 4.2);
        float light = clamp(.86 * reflection + .76 * returning, 0.0, 1.0);
        float fringe = angle * 4.0 - 2.0 * time + 1.14 * sin(2.0 * angle + time)
            + .30 * sin(5.0 * angle - 3.0 * time) + .53 * clamp(across, -3.0, 3.0);
        float3 wave = .5 + .5 * cos(fringe + float3(.0, -2.0943951, 2.0943951));
        float3 rainbow = clamp(wave * 1.52 - .28, .0, 1.0);
        float specular = smoothstep(.46, .87, light) * (.84 + .14 * cos(sweep * 3.0));
        float white = specular * (1.0 - smoothstep(.2, 1.55, d));
        float3 color = mix(rainbow, float3(1.0, .985, .94), white);
        float core = 1.0 - smoothstep(.26, 1.05, d);
        float shoulder = exp(-.41 * d * d);
        float glow = exp(-.063 * d * d);
        float alpha = clamp(core * (.17 + .83 * light)
            + shoulder * (.05 + .22 * light) + glow * (.012 + .18 * light), .0, 1.0);
        return half4(color * alpha, alpha);
    }
"""
