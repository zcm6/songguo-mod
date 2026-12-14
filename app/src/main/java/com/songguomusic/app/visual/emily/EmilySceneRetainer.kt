package com.songguomusic.app.visual.emily

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.songguomusic.app.R
import okhttp3.OkHttpClient

/** One parked renderer per Activity; no application/static reference keeps an Activity alive. */
internal class EmilySceneRetainer private constructor(private val activity: ComponentActivity) :
    DefaultLifecycleObserver, ComponentCallbacks2 {
    private var scene: EmilySceneView? = null
    private var client: OkHttpClient? = null
    private var owner: Any? = null
    private var destroyed = false
    private val main = Handler(Looper.getMainLooper())
    private var hiddenAtMs: Long? = null
    private var prewarmExpiresAtMs: Long? = null
    private var prewarmBlockedUntilMs = 0L
    private var discardOnRelease = false
    private val expireParked = Runnable {
        if (parkedDeadlineMs()?.let { SystemClock.elapsedRealtime() >= it } == true) clearParked()
    }
    private val evictExpiredWhileFrozen = Runnable {
        if (!destroyed) clearParked()
    }

    private var parkedDrawingBuffer: ParkedDrawingBuffer? = null

    private fun scheduleDrawingBufferParking(view: EmilySceneView) {
        if (!canParkDrawingBuffer(view)) return
        val request = ParkedDrawingBuffer(view)
        if (!request.observer.isAlive) return
        parkedDrawingBuffer = request
        request.observer.addOnWindowFocusChangeListener(request)
        main.postDelayed(request, FOREGROUND_BUFFER_PARK_DELAY_MS)
    }

    private fun canParkDrawingBuffer(view: EmilySceneView): Boolean {
        val decor = activity.window.decorView
        return !destroyed && owner == null && scene === view && !discardOnRelease &&
            hiddenAtMs == null && prewarmExpiresAtMs == null && !activity.isFinishing &&
            activity.lifecycle.currentState == Lifecycle.State.RESUMED && activity.hasWindowFocus() &&
            decor.isAttachedToWindow && decor.windowVisibility == android.view.View.VISIBLE && view.canParkDrawingBuffer
    }

    private fun cancelDrawingBufferParking(restore: Boolean = false) {
        val request = parkedDrawingBuffer ?: return
        parkedDrawingBuffer = null
        main.removeCallbacks(request)
        if (request.observer.isAlive) request.observer.removeOnWindowFocusChangeListener(request)
        if (restore) request.view.restoreParkedDrawingBuffer()
    }

    private inner class ParkedDrawingBuffer(val view: EmilySceneView) :
        Runnable, android.view.ViewTreeObserver.OnWindowFocusChangeListener {
        val observer: android.view.ViewTreeObserver = activity.window.decorView.viewTreeObserver
        private val deadlineMs =
            SystemClock.elapsedRealtime() + FOREGROUND_BUFFER_PARK_DELAY_MS

        override fun run() {
            if (parkedDrawingBuffer !== this) return
            val remaining = deadlineMs - SystemClock.elapsedRealtime()
            if (remaining > 0L) {
                main.postDelayed(this, remaining)
                return
            }
            if (observer.isAlive && canParkDrawingBuffer(view)) view.parkDrawingBuffer()
            else cancelDrawingBufferParking()
        }

        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!hasFocus && parkedDrawingBuffer === this) cancelDrawingBufferParking(restore = true)
        }
    }


    init {
        activity.lifecycle.addObserver(this)
        activity.application.registerComponentCallbacks(this)
    }

    private fun acquire(http: OkHttpClient): Lease {
        check(!destroyed)
        cancelDrawingBufferParking()
        main.removeCallbacks(expireParked)
        main.removeCallbacks(evictExpiredWhileFrozen)
        prewarmExpiresAtMs = null
        foregroundParkedExpiresAtMs = null
        scene?.parkForReuse()
        (scene?.parent as? ViewGroup)?.removeView(scene)
        if (scene?.canReuse != true || client !== http || discardOnRelease) {
            scene?.dispose()
            scene = EmilySceneView(activity, http)
            client = http
            discardOnRelease = false
        }
        val token = Any()
        owner = token
        val view = checkNotNull(scene)
        view.beginUiLease()
        return Lease(view, { !destroyed && owner === token }, {
            if (!destroyed && owner === token) {
                owner = null
                view.parkForReuse()
                (view.parent as? ViewGroup)?.removeView(view)
                if (discardOnRelease) clearParked() else {
                    foregroundParkedExpiresAtMs = SystemClock.elapsedRealtime() + FOREGROUND_PARKED_RETAIN_MS
                    scheduleParkedEviction()
                    scheduleDrawingBufferParking(view)
                }
            }
        })
    }

    private fun clearParked() {
        if (owner != null) return
        cancelDrawingBufferParking()
        main.removeCallbacks(expireParked)
        main.removeCallbacks(evictExpiredWhileFrozen)
        scene?.parkForReuse()
        scene?.dispose()
        scene = null
        client = null
        prewarmExpiresAtMs = null
        foregroundParkedExpiresAtMs = null
        discardOnRelease = false
    }

    private var foregroundParkedExpiresAtMs: Long? = null

    private fun parkedDeadlineMs(): Long? {
        val backgroundDeadline = hiddenAtMs?.let { it + BACKGROUND_RETAIN_MS }
        val prewarmDeadline = prewarmExpiresAtMs
        val foregroundDeadline = foregroundParkedExpiresAtMs
        return listOfNotNull(backgroundDeadline, prewarmDeadline, foregroundDeadline).minOrNull()
    }

    private fun scheduleParkedEviction() {
        main.removeCallbacks(expireParked)
        val deadline = parkedDeadlineMs() ?: return
        if (scene == null || owner != null) return
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0L) clearParked() else main.postDelayed(expireParked, remaining)
    }

    private fun markHidden() {
        cancelDrawingBufferParking(restore = true)
        if (hiddenAtMs == null) hiddenAtMs = SystemClock.elapsedRealtime()
        scheduleParkedEviction()
    }

    override fun onStart(owner: LifecycleOwner) {
        // A background process can be frozen before its Handler deadline runs.
        // Defer expired WebView destruction past the foreground return animation so Activity.onStart()
        // never stalls the first visible frames on resume.
        val expiredWhileFrozen = parkedDeadlineMs()?.let { SystemClock.elapsedRealtime() >= it } == true
        hiddenAtMs = null
        main.removeCallbacks(evictExpiredWhileFrozen)
        if (expiredWhileFrozen && scene != null && this.owner == null) {
            main.removeCallbacks(expireParked)
            main.postDelayed(evictExpiredWhileFrozen, 700L)
        } else {
            scheduleParkedEviction()
        }
    }

    override fun onPause(owner: LifecycleOwner) = cancelDrawingBufferParking(restore = false)

    override fun onStop(owner: LifecycleOwner) = markHidden()

    private fun trimForMemoryPressure() {
        // A live UI lease must not lose its View. Honor the trim as soon as it parks.
        prewarmBlockedUntilMs = SystemClock.elapsedRealtime() + PREWARM_PRESSURE_COOLDOWN_MS
        discardOnRelease = true
        clearParked()
    }

    /** Prepare bundled HTML/JS/geometry only; this never observes or controls playback. */
    private fun prewarm(http: OkHttpClient): Boolean {
        if (destroyed || owner != null || activity.isFinishing ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
            SystemClock.elapsedRealtime() < prewarmBlockedUntilMs) return false
        if (scene?.canReuse == true && client === http) return true
        clearParked()
        return try {
            val view = EmilySceneView(activity, http)
            scene = view
            client = http
            prewarmExpiresAtMs = SystemClock.elapsedRealtime() + PREWARM_RETAIN_MS
            view.attach()
            scheduleParkedEviction()
            true
        } catch (_: RuntimeException) {
            // Optional warmup must not prevent Home from displaying.
            clearParked()
            false
        }
    }

    override fun onTrimMemory(level: Int) {
        // UI_HIDDEN is numerically above RUNNING_LOW, but ordinary backgrounding
        // can reuse a paused scene briefly. Real pressure still releases it promptly.
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) markHidden()
        else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) trimForMemoryPressure()
    }
    override fun onLowMemory() = trimForMemoryPressure()
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    override fun onDestroy(owner: LifecycleOwner) {
        destroyed = true
        cancelDrawingBufferParking()
        main.removeCallbacks(expireParked)
        main.removeCallbacks(evictExpiredWhileFrozen)
        this.owner = null
        scene?.parkForReuse()
        (scene?.parent as? ViewGroup)?.removeView(scene)
        scene?.dispose()
        scene = null
        client = null
        activity.application.unregisterComponentCallbacks(this)
        activity.lifecycle.removeObserver(this)
        if (activity.window.decorView.getTag(R.id.emily_scene_retainer) === this) {
            activity.window.decorView.setTag(R.id.emily_scene_retainer, null)
        }
    }

    internal class Lease(
        val view: EmilySceneView,
        private val owns: () -> Boolean,
        private val park: () -> Unit,
    ) {
        val isCurrent: Boolean get() = owns()
        fun release() { park() }
    }

    companion object {
        private const val FOREGROUND_BUFFER_PARK_DELAY_MS = 60_000L
        private const val FOREGROUND_PARKED_RETAIN_MS = 150_000L
        private const val BACKGROUND_RETAIN_MS = 60_000L
        private const val PREWARM_RETAIN_MS = 60_000L
        private const val PREWARM_PRESSURE_COOLDOWN_MS = 60_000L

        private fun activityFor(context: Context): ComponentActivity? {
            var current = context
            while (current is ContextWrapper && current !is ComponentActivity) {
                val base = current.baseContext
                if (base === current) break
                current = base
            }
            return current as? ComponentActivity
        }

        private fun storeFor(activity: ComponentActivity): EmilySceneRetainer {
            val decor = activity.window.decorView
            return (decor.getTag(R.id.emily_scene_retainer) as? EmilySceneRetainer)
                ?: EmilySceneRetainer(activity).also { decor.setTag(R.id.emily_scene_retainer, it) }
        }

        /** At most one unleased scene; callers should schedule once after Home is stable. */
        fun prewarm(context: Context, http: OkHttpClient): Boolean {
            val activity = activityFor(context) ?: return false
            if (activity.isDestroyed || activity.isFinishing ||
                !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
            return storeFor(activity).prewarm(http)
        }

        fun acquire(context: Context, http: OkHttpClient): Lease {
            val activity = activityFor(context)
            if (activity == null || activity.isDestroyed) {
                val view = EmilySceneView(context, http)
                var live = true
                view.beginUiLease()
                return Lease(view, { live }, {
                    if (live) { live = false; view.parkForReuse(); view.dispose() }
                })
            }
            return storeFor(activity).acquire(http)
        }
    }
}
