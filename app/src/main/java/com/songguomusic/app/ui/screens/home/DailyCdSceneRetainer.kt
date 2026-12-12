package com.songguomusic.app.ui.screens.home

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.songguomusic.app.R
import java.util.UUID

/** One paused CD renderer per Activity, scoped to its current recommendation account. */
internal class DailyCdSceneRetainer private constructor(private val activity: ComponentActivity) :
    DefaultLifecycleObserver, ComponentCallbacks2 {
    private var scene by mutableStateOf<DailyCdSceneView?>(null)
    val retainedView: DailyCdSceneView? get() = scene
    private var attachedHost = false
    private var scopeKey: String? = null
    private var catalog: String? = null
    private var owner: Any? = null
    private var destroyed = false
    private var hiddenAtMs: Long? = null
    private var parkedAtMs: Long? = null
    private var discardOnRelease = false
    private val main = Handler(Looper.getMainLooper())
    private val expireParked = Runnable {
        val now = SystemClock.elapsedRealtime()
        val bgExpired = backgroundDeadlineMs()?.let { now >= it } == true
        val fgExpired = parkedDeadlineMs()?.let { now >= it } == true
        if (bgExpired || fgExpired) clearParked()
    }
    private val evictExpiredWhileFrozen = Runnable {
        if (!destroyed) clearParked()
    }

    init {
        activity.lifecycle.addObserver(this)
        activity.application.registerComponentCallbacks(this)
    }

    private fun acquire(ownerKey: String): Lease {
        check(!destroyed)
        main.removeCallbacks(expireParked)
        main.removeCallbacks(evictExpiredWhileFrozen)
        parkedAtMs = null
        owner = null
        scene?.parkForReuse()
        if (!attachedHost) (scene?.parent as? ViewGroup)?.removeView(scene)
        if (backgroundDeadlineMs()?.let { SystemClock.elapsedRealtime() >= it } == true) clearParked()
        if (scene?.canReuse != true || scopeKey != ownerKey || discardOnRelease) {
            (scene?.parent as? ViewGroup)?.removeView(scene)
            scene?.release()
            scene = DailyCdSceneView(activity, ownerKey)
            scopeKey = ownerKey
            catalog = UUID.randomUUID().toString()
            discardOnRelease = false
        }
        val token = Any()
        owner = token
        val view = checkNotNull(scene)
        view.beginUiLease()
        return Lease(view, checkNotNull(catalog), { !destroyed && owner === token }, {
            if (!destroyed && owner === token) {
                owner = null
                parkedAtMs = SystemClock.elapsedRealtime()
                view.parkForReuse()
                if (!attachedHost) (view.parent as? ViewGroup)?.removeView(view)
                if (discardOnRelease) clearParked() else scheduleParkedEviction()
            }
        })
    }

    fun detachHost() {
        attachedHost = false
        scene?.parkForReuse()
        (scene?.parent as? ViewGroup)?.removeView(scene)
    }

    private fun clearParked() {
        if (owner != null) return
        main.removeCallbacks(expireParked)
        main.removeCallbacks(evictExpiredWhileFrozen)
        scene?.parkForReuse()
        (scene?.parent as? ViewGroup)?.removeView(scene)
        scene?.release()
        scene = null
        scopeKey = null
        catalog = null
        parkedAtMs = null
        discardOnRelease = false
    }

    private fun backgroundDeadlineMs(): Long? = hiddenAtMs?.let { it + BACKGROUND_RETAIN_MS }

    private fun parkedDeadlineMs(): Long? = parkedAtMs?.let { it + FOREGROUND_PARKED_RETAIN_MS }

    private fun scheduleParkedEviction() {
        main.removeCallbacks(expireParked)
        if (scene == null || owner != null) return
        val bg = backgroundDeadlineMs()
        val fg = parkedDeadlineMs()
        val deadline = when {
            bg != null && fg != null -> minOf(bg, fg)
            bg != null -> bg
            else -> fg
        } ?: return
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0L) clearParked() else main.postDelayed(expireParked, remaining)
    }

    private fun markHidden() {
        if (hiddenAtMs == null) hiddenAtMs = SystemClock.elapsedRealtime()
        scheduleParkedEviction()
    }

    override fun onStart(owner: LifecycleOwner) {
        // A background process can be frozen before its Handler deadline executes.
        // Defer expired WebView teardown past the resume animation to keep foreground return smooth.
        val expiredWhileFrozen = backgroundDeadlineMs()?.let { SystemClock.elapsedRealtime() >= it } == true
        hiddenAtMs = null
        main.removeCallbacks(evictExpiredWhileFrozen)
        if (expiredWhileFrozen && scene != null && this.owner == null) {
            main.removeCallbacks(expireParked)
            main.postDelayed(evictExpiredWhileFrozen, 900L)
        } else {
            scheduleParkedEviction()
        }
    }

    override fun onStop(owner: LifecycleOwner) = markHidden()

    private fun trimForMemoryPressure() {
        discardOnRelease = true
        clearParked()
    }

    override fun onTrimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) markHidden()
        else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) trimForMemoryPressure()
    }

    override fun onLowMemory() = trimForMemoryPressure()
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    override fun onDestroy(owner: LifecycleOwner) {
        destroyed = true
        main.removeCallbacks(expireParked)
        main.removeCallbacks(evictExpiredWhileFrozen)
        this.owner = null
        scene?.parkForReuse()
        (scene?.parent as? ViewGroup)?.removeView(scene)
        scene?.release()
        scene = null
        scopeKey = null
        catalog = null
        activity.application.unregisterComponentCallbacks(this)
        activity.lifecycle.removeObserver(this)
        if (activity.window.decorView.getTag(R.id.daily_cd_scene_retainer) === this) {
            activity.window.decorView.setTag(R.id.daily_cd_scene_retainer, null)
        }
    }

    internal class Lease(
        val view: DailyCdSceneView,
        val catalog: String,
        private val owns: () -> Boolean,
        private val park: () -> Unit,
    ) {
        private var released = false
        val isCurrent: Boolean get() = !released && owns()

        fun release() {
            if (released) return
            released = true
            park()
        }
    }

    companion object {
        private const val BACKGROUND_RETAIN_MS = 60_000L
        private const val FOREGROUND_PARKED_RETAIN_MS = 90_000L

        private fun activityFor(context: Context): ComponentActivity? {
            var current = context
            while (current is ContextWrapper && current !is ComponentActivity) {
                val base = current.baseContext
                if (base === current) break
                current = base
            }
            return current as? ComponentActivity
        }

        fun acquire(context: Context, ownerKey: String): Lease {
            val activity = activityFor(context)
            if (activity == null || activity.isDestroyed || activity.isFinishing) {
                val view = DailyCdSceneView(context, ownerKey)
                var live = true
                view.beginUiLease()
                return Lease(view, UUID.randomUUID().toString(), { live }, {
                    if (live) {
                        live = false
                        view.release()
                    }
                })
            }
            return forActivity(activity).acquire(ownerKey)
        }

        fun attachedHost(context: Context): DailyCdSceneRetainer? {
            val activity = activityFor(context) ?: return null
            if (activity.isDestroyed || activity.isFinishing) return null
            return forActivity(activity).also { it.attachedHost = true }
        }

        private fun forActivity(activity: ComponentActivity): DailyCdSceneRetainer {
            val decor = activity.window.decorView
            return (decor.getTag(R.id.daily_cd_scene_retainer) as? DailyCdSceneRetainer)
                ?: DailyCdSceneRetainer(activity).also { decor.setTag(R.id.daily_cd_scene_retainer, it) }
        }
    }
}
