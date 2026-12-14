package com.songguomusic.app.ui.components

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.unit.IntSize
import java.io.Closeable

/**
 * Tracks active scroll, touch, and marquee sweeps inside `root_body_backdrop_source`.
 * While all root body content is completely stationary (idle), `root_body_backdrop_source`
 * safely leases a hardware `Offscreen` layer so external 21–30fps chrome halos/rims replay
 * the entire page as a single GPU texture quad instead of re-traversing the page tree.
 */
internal class RootBodyActivityTracker {
    private val main = Handler(Looper.getMainLooper())
    private var touchEpoch = 0L
    private var touchActive by mutableStateOf(false)
    private var activeMarqueeCount by mutableIntStateOf(0)
    private val busySources = mutableStateListOf<() -> Boolean>()
    var rootBodyRasterized by mutableStateOf(false)

    val isBusy: Boolean by derivedStateOf {
        if (touchActive || activeMarqueeCount > 0) return@derivedStateOf true
        for (i in 0 until busySources.size) {
            if (busySources[i]()) return@derivedStateOf true
        }
        false
    }

    fun beginTouch() {
        touchEpoch++
        touchActive = true
    }

    fun endTouch(settleDelayMs: Long = 450L) {
        val epoch = ++touchEpoch
        main.postDelayed({ if (touchEpoch == epoch) touchActive = false }, settleDelayMs)
    }

    fun beginMarquee() {
        activeMarqueeCount++
    }

    fun endMarquee() {
        if (activeMarqueeCount > 0) activeMarqueeCount--
    }

    fun registerBusySource(source: () -> Boolean): () -> Unit {
        busySources.add(source)
        return { busySources.remove(source) }
    }

    fun clear() {
        touchEpoch++
        main.removeCallbacksAndMessages(null)
        touchActive = false
        rootBodyRasterized = false
    }
}

internal val LocalRootBodyActivityTracker = staticCompositionLocalOf<RootBodyActivityTracker?> { null }

/** Home's existing clipped search source remains live; only its replay strategy is leased. */
@Composable
internal fun BoundedHomeSearchBackdropRasterization(
    source: CoverBackdrop,
    enabled: Boolean = false,
    isScrolling: () -> Boolean = { false },
    rootBodyRasterized: () -> Boolean = { false },
) {
    if (!enabled || isScrolling() || rootBodyRasterized() || Build.VERSION.SDK_INT < 33) return
    val owner = source.ownerView ?: return
    DisposableEffect(source, owner) {
        val lease = BoundedBackdropRasterLease(source, owner) { size, basis, ownerLocation ->
            val unitHorizontalTranslation = basis.x == Offset(1f, 0f) && basis.y == Offset(0f, 1f) &&
                basis.origin.x.isFinite() && basis.origin.y.isFinite() && basis.origin.y % 1f == 0f
            val containedViewport = size.width == owner.width && owner.width > 0 && owner.height > 0 &&
                kotlin.math.abs(basis.origin.x.toDouble() - ownerLocation[0].toDouble()) <= owner.width.toDouble() &&
                basis.origin.y >= ownerLocation[1].toFloat() &&
                basis.origin.y.toDouble() + size.height.toDouble() <=
                    ownerLocation[1].toDouble() + owner.height.toDouble()
            unitHorizontalTranslation && containedViewport
        }
        lease.attach()
        onDispose { lease.close() }
    }
}

/** Only the Full player's explicitly opted-in replies may lease their actual sampled source. */
@Composable
internal fun BoundedReplyBackdropRasterization(enabled: Boolean) {
    if (!enabled || Build.VERSION.SDK_INT < 33) return
    if (LocalModalSheetBackWindow.current == null) return
    val source = LocalGlassBackgroundBackdrop.current ?: return
    val owner = source.ownerView ?: return
    DisposableEffect(source, owner) {
        val lease = BoundedBackdropRasterLease(source, owner) { size, basis, ownerLocation ->
            val unitIntegerBasis = basis.x == Offset(1f, 0f) && basis.y == Offset(0f, 1f) &&
                basis.origin.x % 1f == 0f && basis.origin.y % 1f == 0f
            val fullViewport = size.width == owner.width && size.height == owner.height &&
                basis.origin == Offset(ownerLocation[0].toFloat(), ownerLocation[1].toFloat())
            unitIntegerBasis && fullViewport
        }
        lease.attach()
        onDispose { lease.close() }
    }
}

/** No pixels, recording blocks, frame callbacks or producer signals are retained by this lease. */
private class BoundedBackdropRasterLease(
    private val source: CoverBackdrop,
    private val owner: View,
    private val matchesViewport: (IntSize, MenuBackdropBasis, IntArray) -> Boolean,
) : Closeable {
    private val layer = source.layer
    private val originalStrategy = layer.compositingStrategy
    private var appliedStrategy = originalStrategy
    private val observer = owner.viewTreeObserver
    private val ownerLocation = IntArray(2)
    private var lastBasis: MenuBackdropBasis? = null
    private var participating = false
    private var observing = false
    private var watchingAttachment = false
    private var closed = false
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        validate()
        true
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) { close() }
    }

    fun attach() {
        if (closed || layer.isReleased || originalStrategy != CompositingStrategy.Auto ||
            !owner.isAttachedToWindow || !observer.isAlive) return
        participating = true
        try {
            observer.addOnPreDrawListener(preDraw)
            observing = true
            owner.addOnAttachStateChangeListener(attachment)
            watchingAttachment = true
            validate()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun validate() {
        if (closed || !participating) return
        if (layer.isReleased || layer.compositingStrategy != appliedStrategy) {
            close()
            return
        }
        val coordinates = source.coordinates
        val attached = source.ownerView === owner && owner.isAttachedToWindow &&
            owner.windowVisibility == View.VISIBLE && coordinates?.isAttached == true
        val size = if (attached) coordinates?.size else null
        val basis = if (attached) coordinates?.liveMenuBasis(lastBasis).also { lastBasis = it } else null
        val bounded = size != null && size.width > 0 && size.height > 0 &&
            size.width <= 4096 && size.height <= 4096 &&
            size.width.toLong() * size.height.toLong() * 4L <= 20L * 1024L * 1024L
        if (attached) owner.getLocationOnScreen(ownerLocation)
        val viewportOk = size != null && basis != null && matchesViewport(size, basis, ownerLocation)
        val strategy = if (attached && bounded && viewportOk && layer.size == size) {
            CompositingStrategy.Offscreen
        } else {
            CompositingStrategy.Auto
        }
        if (layer.compositingStrategy != strategy) {
            layer.compositingStrategy = strategy
            appliedStrategy = strategy
            if (owner.isAttachedToWindow) owner.invalidate()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            if (observing) {
                if (observer.isAlive) observer.removeOnPreDrawListener(preDraw)
                else owner.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
                observing = false
            }
        } finally {
            try {
                if (watchingAttachment) {
                    owner.removeOnAttachStateChangeListener(attachment)
                    watchingAttachment = false
                }
            } finally {
                try {
                    if (participating && !layer.isReleased && layer.compositingStrategy == appliedStrategy &&
                        layer.compositingStrategy != originalStrategy) layer.compositingStrategy = originalStrategy
                } finally {
                    if (participating && owner.isAttachedToWindow) owner.invalidate()
                }
            }
        }
    }
}
