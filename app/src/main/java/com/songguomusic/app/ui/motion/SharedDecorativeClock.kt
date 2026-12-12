package com.songguomusic.app.ui.motion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay

/**
 * Single phase-locked 30 FPS decorative clock shared by slow ambient animations
 * (metadata marquee, account rainbow halo, immersive entry stars/moon, archive rim).
 *
 * When zero consumers are subscribed, the clock sleeps with zero frame callbacks (0 FPS).
 * When multiple consumers run concurrently, all advance in lockstep on the exact same VSync
 * instead of colliding out-of-phase at 60–85 FPS.
 */
@Stable
internal class SharedDecorativeClock {
    private val activeSubscribers = mutableIntStateOf(0)
    private val directListeners = LinkedHashSet<(Long) -> Unit>()
    private val frameNanosState = mutableLongStateOf(0L)

    /** Observed only inside draw lambdas (never composition) by Compose consumers. */
    val frameNanos: Long get() = frameNanosState.longValue

    val hasSubscribers: Boolean get() = activeSubscribers.intValue > 0

    fun acquire() {
        activeSubscribers.intValue++
    }

    fun release() {
        val next = (activeSubscribers.intValue - 1).coerceAtLeast(0)
        activeSubscribers.intValue = next
    }

    fun addDirectListener(listener: (Long) -> Unit) {
        if (directListeners.add(listener)) {
            acquire()
        }
    }

    fun removeDirectListener(listener: (Long) -> Unit) {
        if (directListeners.remove(listener)) {
            release()
        }
    }

    internal fun dispatchFrame(nowNanos: Long) {
        if (activeSubscribers.intValue > directListeners.size) {
            frameNanosState.longValue = nowNanos
        }
        if (directListeners.isNotEmpty()) {
            // Snapshot to guard against listener removal during callback.
            val snapshot = directListeners.toTypedArray()
            for (listener in snapshot) {
                listener(nowNanos)
            }
        }
    }
}

internal val LocalSharedDecorativeClock = staticCompositionLocalOf<SharedDecorativeClock?> { null }

internal const val SHARED_DECORATIVE_FRAME_INTERVAL_MS = 33L

@Composable
internal fun ProvideSharedDecorativeClock(content: @Composable () -> Unit) {
    val clock = remember { SharedDecorativeClock() }
    val motion = LocalSongMotion.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val running = clock.hasSubscribers && motion.animationsEnabled &&
        windowFocused && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(clock, running) {
        if (!running) return@LaunchedEffect
        withFrameNanos { clock.dispatchFrame(it) }
        while (true) {
            delay(SHARED_DECORATIVE_FRAME_INTERVAL_MS)
            withFrameNanos { clock.dispatchFrame(it) }
        }
    }
    CompositionLocalProvider(LocalSharedDecorativeClock provides clock, content = content)
}
