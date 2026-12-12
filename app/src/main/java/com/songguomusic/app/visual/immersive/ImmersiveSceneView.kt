package com.songguomusic.app.visual.immersive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.SystemClock
import android.util.Log
import android.view.TextureView
import android.view.View
import android.view.animation.LinearInterpolator
import com.songguomusic.app.player.AudioVisualFeatures
import com.songguomusic.app.visual.immersive.StagePipelineDiagnostics.Event as PipelineEvent
import com.songguomusic.app.visual.immersive.StagePipelineDiagnostics.RevisionReason as PipelineRevisionReason
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class ImmersiveViewportSize(val width: Int, val height: Int)

/**
 * Android's TextureView resets SurfaceTexture.setDefaultBufferSize(viewWidth, viewHeight)
 * whenever its hardware TextureLayer is destroyed and recreated across app switches.
 * Always size glViewport to the real EGL surface buffer dimensions for the active draw,
 * falling back to the desired target size only when EGL does not report valid bounds.
 */
internal fun resolveImmersiveViewportSize(
    eglWidth: Int,
    eglHeight: Int,
    desiredWidth: Int,
    desiredHeight: Int,
): ImmersiveViewportSize = if (eglWidth > 0 && eglHeight > 0) {
    ImmersiveViewportSize(eglWidth, eglHeight)
} else {
    ImmersiveViewportSize(desiredWidth.coerceAtLeast(1), desiredHeight.coerceAtLeast(1))
}

internal fun shouldReapplyImmersiveBufferSize(
    eglWidth: Int,
    eglHeight: Int,
    desiredWidth: Int,
    desiredHeight: Int,
    attemptsUsed: Int,
    maxAttempts: Int = 3,
): Boolean = eglWidth > 0 && eglHeight > 0 &&
    (eglWidth != desiredWidth || eglHeight != desiredHeight) &&
    attemptsUsed < maxAttempts

/**
 * A composited GPU surface: unlike SurfaceView it follows Pager clipping and transforms.
 * All EGL/GL work and owned GPU resources stay on one render thread. The caller owns bitmaps.
 */
class ImmersiveSceneView(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    var onRenderError: ((Throwable) -> Unit)? = null

    private val input = AtomicReference(StageFrame())
    private val audio = AtomicReference<AudioVisualFeatures?>(null)
    @Volatile private var consumedAudioAtBoundary: AudioVisualFeatures? = null
    private val cover = AtomicReference<Bitmap?>(null)
    private val coverRevision = AtomicLong(0L)
    private val inputRevision = AtomicLong(0L)
    private val warmRevision = AtomicLong(0L)
    private val renderedFrames = AtomicLong(0L)
    @Volatile private var requestedActive = false
    @Volatile private var windowActive = true
    @Volatile private var released = false
    private var renderThread: StageThread? = null
    private var firstFramePresented = false
    private var snapshotPending = false

    private fun capturePreview() {
        if (snapshotPending || !firstFramePresented || !isAvailable || width <= 0 || height <= 0) return
        val texture = surfaceTexture ?: return
        val capturedInput = input.get()
        // The separate Emily surface is not present in this TextureView snapshot.
        // Do not replace the native fallback preview with a background-only image.
        if (!capturedInput.renderMusicStage) return
        val key = capturedInput.songKey
        val textColorArgb = capturedInput.textColorArgb
        if (key.isBlank()) return
        val aspect = width.toFloat() / height
        val bitmap = Bitmap.createBitmap(360, (360 / aspect).toInt().coerceIn(1, 1200), Bitmap.Config.ARGB_8888)
        val surface = android.view.Surface(texture)
        snapshotPending = true
        try {
            android.view.PixelCopy.request(surface, bitmap, { result ->
                snapshotPending = false
                surface.release()
                if (result == android.view.PixelCopy.SUCCESS && input.get().textColorArgb == textColorArgb)
                    StagePreviewCache.store(key, bitmap, aspect, textColorArgb)
                else bitmap.recycle()
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            snapshotPending = false; surface.release(); bitmap.recycle()
        }
    }

    init {
        isOpaque = false
        alpha = 0f
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        surfaceTextureListener = this
    }

    fun submit(frame: StageFrame) {
        val diagnostics = StagePipelineDiagnostics.beginSubmit(this, frame, released)
        try {
            if (released) return
            val previousState = input.get()
            if (frame.playing != previousState.playing || frame.reducedMotion != previousState.reducedMotion ||
                frame.songKey != previousState.songKey) {
                consumedAudioAtBoundary = audio.get()
            }
            val previous = input.getAndSet(withLatestAudio(frame.copy(lyrics = frame.lyrics.toList(), shelfCards = frame.shelfCards.toList())))
            // One offscreen frame per material change, never an offscreen playback loop.
            val materialChanged = frame.requiresMaterialWarmup(previous)
            if (materialChanged) {
                warmRevision.incrementAndGet()
            }
            inputRevision.incrementAndGet()
            StagePipelineDiagnostics.revision(PipelineRevisionReason.SUBMIT, warm = materialChanged)
            if (frame.reducedMotion && firstFramePresented && alpha < 1f) {
                animate().cancel()
                alpha = 1f
            }
            // Retain the latest progress for reentry without waking the parked offscreen thread.
            // Material changes still prewarm; activation and artwork delivery wake independently.
            if (requestedActive || materialChanged) renderThread?.wakeUp()
        } finally {
            StagePipelineDiagnostics.end(diagnostics)
        }
    }

    fun submitAudio(features: AudioVisualFeatures) {
        if (released) return
        audio.set(features)
        // The next requested display frame samples this reference. Audio hops neither
        // rebuild StageFrame here nor wake a parked/reduced-motion rendering thread.
    }

    private fun withLatestAudio(frame: StageFrame): StageFrame = audio.get()?.let {
        frame.withAudio(it, requestedActive && windowActive, SystemClock.elapsedRealtime(), consumedAudioAtBoundary)
    } ?: frame

    fun setArtwork(bitmap: Bitmap?) {
        if (released || cover.get() === bitmap) return
        cover.set(bitmap)
        coverRevision.incrementAndGet()
        warmRevision.incrementAndGet()
        inputRevision.incrementAndGet()
        StagePipelineDiagnostics.revision(PipelineRevisionReason.ARTWORK, warm = true, cover = true)
        renderThread?.wakeUp()
    }

    fun setActive(active: Boolean) {
        if (requestedActive == active) return
        if (!active) capturePreview()
        consumedAudioAtBoundary = audio.get()
        requestedActive = active
        input.updateAndGet(::withLatestAudio)
        // Lifecycle changes participate in the same revision checked before an idle wait.
        // A notify that arrives before wait() must still leave a durable reason to redraw.
        inputRevision.incrementAndGet()
        StagePipelineDiagnostics.revision(PipelineRevisionReason.ACTIVE)
        renderThread?.wakeUp()
    }

    /** Idempotent. Never waits for the GPU on the main thread. */
    fun release() {
        if (released) return
        capturePreview()
        released = true
        animate().cancel()
        requestedActive = false
        renderThread?.stopRendering()
        input.set(StageFrame())
        audio.set(null)
        consumedAudioAtBoundary = null
        cover.set(null)
        onRenderError = null
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val active = visibility == View.VISIBLE
        if (windowActive == active) return
        consumedAudioAtBoundary = audio.get()
        windowActive = active
        if (active) renderThread?.onSurfaceMayHaveReset()
        inputRevision.incrementAndGet()
        StagePipelineDiagnostics.revision(PipelineRevisionReason.WINDOW)
        renderThread?.wakeUp()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && windowActive && !released) {
            // Returning from another app recreates TextureView's hardware TextureLayer, which resets
            // SurfaceTexture's default buffer size back to full view dimensions on the UI draw pass.
            renderThread?.onSurfaceMayHaveReset()
            inputRevision.incrementAndGet()
            StagePipelineDiagnostics.revision(PipelineRevisionReason.WINDOW)
            renderThread?.wakeUp()
        }
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (released) return
        renderThread?.stopRendering()
        firstFramePresented = false
        animate().cancel()
        alpha = 0f
        renderThread = StageThread(surface, width, height).also { it.start() }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        renderThread?.resize(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val thread = renderThread
        renderThread = null
        // EGL must finish using the SurfaceTexture before it is released. A stopped thread owns it.
        if (thread != null) {
            return thread.detachSurface()
        }
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        StagePipelineDiagnostics.record(PipelineEvent.TEXTURE_UPDATED)
        if (!released && !firstFramePresented) {
            firstFramePresented = true
            // Reveal only a compositor-confirmed frame; never show an uninitialized texture.
            val frame = input.get()
            animate().alpha(1f).setInterpolator(LinearInterpolator())
                .setDuration(if (frame.reducedMotion) 0L else frame.revealDurationMillis.coerceIn(0L, 2_000L)).start()
        }
    }

    private inner class StageThread(
        private val surface: SurfaceTexture,
        initialWidth: Int,
        initialHeight: Int
    ) : Thread("SONG-Immersive-GL") {
        private val gate = Object()
        @Volatile private var stopped = false
        private var ownsSurface = false
        private var finished = false
        @Volatile private var surfaceWidth = initialWidth
        @Volatile private var surfaceHeight = initialHeight
        @Volatile private var bufferResizeAttempts = 0
        private val eglQueryScratch = IntArray(1)
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var renderer: ImmersiveRenderer? = null
        private val framePacer = StageFramePacer()
        private val backgroundIdle = StageBackgroundIdlePolicy()
        private val canAwaitDisplayFrame = { !stopped && requestedActive && windowActive }

        fun onSurfaceMayHaveReset() {
            bufferResizeAttempts = 0
        }

        fun wakeUp() {
            StagePipelineDiagnostics.record(PipelineEvent.WAKE_CALL)
            synchronized(gate) { gate.notifyAll() }
            framePacer.wakeUp()
        }

        fun resize(width: Int, height: Int) {
            surfaceWidth = width
            surfaceHeight = height
            bufferResizeAttempts = 0
            inputRevision.incrementAndGet()
            StagePipelineDiagnostics.revision(PipelineRevisionReason.RESIZE)
            wakeUp()
        }

        fun stopRendering() {
            stopped = true
            framePacer.close()
            wakeUp()
        }

        /** True delegates release to TextureView; false delegates release to this thread's finally. */
        fun detachSurface(): Boolean = synchronized(gate) {
            stopped = true
            framePacer.close()
            StagePipelineDiagnostics.record(PipelineEvent.DETACH_NOTIFY)
            gate.notifyAll()
            if (finished) true else {
                ownsSurface = true
                false
            }
        }

        override fun run() {
            var seenWarm = -1L
            var seenCover = -1L
            var seenInput = -1L
            var lastFrameTimeNanos = 0L
            var settleUntil = 0L
            var recoveryCount = 0
            try {
                while (!stopped) {
                    synchronized(gate) {
                        while (!stopped && (!windowActive || (!requestedActive && seenWarm == warmRevision.get()))) {
                            lastFrameTimeNanos = 0L
                            framePacer.cancel()
                            awaitSignal()
                        }
                    }
                    if (stopped) break
                    if (renderer == null) {
                        val initial = input.get()
                        val initBgOnly = !initial.renderMusicStage && initial.shelfCards.isEmpty()
                        val initW = if (initBgOnly) (surfaceWidth / 4).coerceAtLeast(180) else surfaceWidth.coerceAtLeast(1)
                        val initH = if (initBgOnly) (surfaceHeight / 4).coerceAtLeast(320) else surfaceHeight.coerceAtLeast(1)
                        surface.setDefaultBufferSize(initW, initH)
                        bufferResizeAttempts = 0
                        createEgl()
                        renderer = ImmersiveRenderer(backgroundOnly = initBgOnly)
                        backgroundIdle.reset()
                        seenCover = -1L
                        seenInput = -1L
                    }
                    var now = SystemClock.uptimeMillis()
                    var revision = inputRevision.get()
                    var frame = withLatestAudio(input.get())
                    val backgroundOnly = !frame.renderMusicStage && frame.shelfCards.isEmpty()
                    if (renderer?.backgroundOnly != backgroundOnly) {
                        // Resource mode belongs to this EGL renderer. A real mode
                        // change rebuilds it on its owner thread, never reuses a
                        // background-only cloud for a legacy stage or shelf.
                        renderer?.release()
                        renderer = ImmersiveRenderer(backgroundOnly)
                        backgroundIdle.reset()
                        seenCover = -1L
                        seenInput = -1L
                        lastFrameTimeNanos = 0L
                    }
                    if (revision != seenInput) {
                        settleUntil = now + 900L
                        seenInput = revision
                    }
                    val backgroundEligible = backgroundOnly && (!frame.playing || frame.reducedMotion)
                    val pendingBackgroundMotion = frame.hasPendingSpatialTransition() || renderer?.hasPendingSpatialMotion == true
                    val continuouslyMoving = if (backgroundOnly) {
                        !backgroundIdle.canSleep(revision, backgroundEligible, pendingBackgroundMotion)
                    } else !frame.reducedMotion && (frame.playing || frame.songKey.isNotBlank())
                    if (!continuouslyMoving && now >= settleUntil && seenWarm == warmRevision.get()) {
                        framePacer.cancel()
                        synchronized(gate) {
                            // Every non-audio wake changes inputRevision or stopped. Also
                            // keep an unconsumed offscreen material warm out of this wait.
                            if (!stopped && revision == inputRevision.get() &&
                                seenWarm == warmRevision.get()) awaitSignal()
                        }
                        lastFrameTimeNanos = 0L
                        continue
                    }
                    val frameTimeNanos = if (requestedActive) {
                        // Sleep off-main-thread between 30fps ambient background frames instead of
                        // waking the UI thread's Choreographer at 120Hz only to discard 3 of 4 ticks.
                        if (backgroundOnly && frame.playing && !frame.reducedMotion &&
                            renderer?.backgroundOnly == true && lastFrameTimeNanos != 0L &&
                            warmRevision.get() == seenWarm && revision == seenInput &&
                            coverRevision.get() == seenCover
                        ) {
                            val remainingNs = (lastFrameTimeNanos + BACKGROUND_PLAYING_FRAME_INTERVAL_NANOS - 4_000_000L) - System.nanoTime()
                            if (remainingNs > 2_000_000L) {
                                synchronized(gate) {
                                    if (!stopped && windowActive && requestedActive &&
                                        warmRevision.get() == seenWarm &&
                                        inputRevision.get() == seenInput &&
                                        coverRevision.get() == seenCover
                                    ) {
                                        try {
                                            gate.wait(remainingNs / 1_000_000L, (remainingNs % 1_000_000L).toInt())
                                        } catch (_: InterruptedException) {
                                        }
                                    }
                                }
                                if (stopped || !windowActive) continue
                            }
                        }
                        val diagnostics = StagePipelineDiagnostics.begin(PipelineEvent.FRAME_WAIT)
                        val displayTime = try {
                            framePacer.awaitFrame(canAwaitDisplayFrame)
                        } finally {
                            StagePipelineDiagnostics.end(diagnostics)
                        }
                        if (displayTime != null) StagePipelineDiagnostics.record(PipelineEvent.FRAME_GRANTED)
                        displayTime ?: continue
                    } else {
                        // One material prewarm while offscreen, with no display callback loop.
                        framePacer.cancel()
                        System.nanoTime()
                    }
                    if (stopped || !windowActive) continue
                    // Use the current audio/geometry after the display wait, not an earlier hop.
                    now = SystemClock.uptimeMillis()
                    val latestWarm = warmRevision.get()
                    revision = inputRevision.get()
                    frame = withLatestAudio(input.get())
                    val latestBackgroundOnly = !frame.renderMusicStage && frame.shelfCards.isEmpty()
                    val artworkVersion = coverRevision.get()
                    // Background-only blurred ambience behind Emily smoothly paces at ~30fps
                    // while playing, skipping intermediate display frames without delaying state updates.
                    if (requestedActive && latestBackgroundOnly && frame.playing && !frame.reducedMotion &&
                        renderer?.backgroundOnly == true && lastFrameTimeNanos != 0L &&
                        latestWarm == seenWarm && revision == seenInput && artworkVersion == seenCover &&
                        frameTimeNanos - lastFrameTimeNanos in 0L until BACKGROUND_PLAYING_FRAME_INTERVAL_NANOS) {
                        continue
                    }
                    seenWarm = latestWarm
                    if (renderer?.backgroundOnly != latestBackgroundOnly) {
                        // Input can change during the display wait, before this frame is sampled.
                        renderer?.release()
                        renderer = ImmersiveRenderer(latestBackgroundOnly)
                        backgroundIdle.reset()
                        bufferResizeAttempts = 0
                        seenCover = -1L
                        lastFrameTimeNanos = 0L
                    }
                    if (revision != seenInput) {
                        settleUntil = now + 900L
                        seenInput = revision
                    }
                    if (artworkVersion != seenCover) {
                        renderer?.setArtwork(cover.get())
                        seenCover = artworkVersion
                    }
                    val resuming = lastFrameTimeNanos == 0L && renderedFrames.get() > 0L
                    val delta = if (lastFrameTimeNanos == 0L) 1f / 60f
                        else ((frameTimeNanos - lastFrameTimeNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastFrameTimeNanos = frameTimeNanos
                    val targetRenderer = renderer
                    val desiredW = if (latestBackgroundOnly) (surfaceWidth / 4).coerceAtLeast(180) else surfaceWidth.coerceAtLeast(1)
                    val desiredH = if (latestBackgroundOnly) (surfaceHeight / 4).coerceAtLeast(320) else surfaceHeight.coerceAtLeast(1)
                    val eglW = queryEglSurfaceDim(EGL14.EGL_WIDTH)
                    val eglH = queryEglSurfaceDim(EGL14.EGL_HEIGHT)
                    val viewport = resolveImmersiveViewportSize(eglW, eglH, desiredW, desiredH)
                    val renderDiagnostics = if (targetRenderer != null)
                        StagePipelineDiagnostics.begin(PipelineEvent.RENDER, frame) else 0L
                    var renderCompleted = false
                    try {
                        targetRenderer?.render(frame, viewport.width, viewport.height, delta,
                            snapLyrics = !requestedActive || resuming)
                        renderCompleted = targetRenderer != null
                    } finally {
                        StagePipelineDiagnostics.end(renderDiagnostics, if (renderCompleted) PipelineEvent.RENDER_COMPLETED else null)
                    }
                    val swapped = if (StagePipelineDiagnostics.enabled) {
                        val swapDiagnostics = StagePipelineDiagnostics.begin(PipelineEvent.SWAP)
                        var swapResult = false
                        var swapCompleted = false
                        try {
                            swapResult = EGL14.eglSwapBuffers(display, eglSurface)
                            swapCompleted = true
                            swapResult
                        } finally {
                            StagePipelineDiagnostics.end(swapDiagnostics, if (!swapCompleted) null
                                else if (swapResult) PipelineEvent.SWAP_SUCCESS else PipelineEvent.SWAP_FAILURE)
                        }
                    } else EGL14.eglSwapBuffers(display, eglSurface)
                    if (!swapped) {
                        val error = EGL14.eglGetError()
                        if (error == EGL14.EGL_CONTEXT_LOST && recoveryCount++ < 1) {
                            destroyEgl()
                            seenWarm = -1L
                            continue
                        }
                        check(stopped) { "Unable to present the immersive scene (EGL $error)" }
                    }
                    val reapplyBuffer = shouldReapplyImmersiveBufferSize(
                        eglW, eglH, desiredW, desiredH, bufferResizeAttempts,
                    )
                    if (reapplyBuffer) {
                        // Re-apply low-power 1/4 buffer size after presenting a full-viewport frame,
                        // so the next buffer dequeue seamlessly returns to 1/4 resolution without any clipped frame.
                        surface.setDefaultBufferSize(desiredW, desiredH)
                        bufferResizeAttempts++
                        settleUntil = maxOf(settleUntil, SystemClock.uptimeMillis() + 300L)
                    } else if (eglW == desiredW && eglH == desiredH) {
                        bufferResizeAttempts = 0
                    }
                    renderedFrames.incrementAndGet()
                    if (!reapplyBuffer) {
                        backgroundIdle.recordPresented(renderer?.backgroundDrawState, revision,
                            eligible = !frame.renderMusicStage && frame.shelfCards.isEmpty() && (!frame.playing || frame.reducedMotion),
                            hasPendingMotion = frame.hasPendingSpatialTransition() || renderer?.hasPendingSpatialMotion == true)
                    }
                }
            } catch (error: Throwable) {
                if (!stopped && !released) {
                    Log.e("SONG-Immersive", "Unable to render the immersive stage", error)
                    post { if (!released) onRenderError?.invoke(error) }
                }
            } finally {
                framePacer.close()
                destroyEgl()
                synchronized(gate) {
                    finished = true
                    if (ownsSurface) surface.release()
                }
            }
        }

        private fun queryEglSurfaceDim(attribute: Int): Int {
            if (display == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) return 0
            return if (EGL14.eglQuerySurface(display, eglSurface, attribute, eglQueryScratch, 0)) {
                eglQueryScratch[0]
            } else 0
        }

        // Called only while this render thread already holds gate, exactly as the original waits.
        private fun awaitSignal() {
            val diagnostics = StagePipelineDiagnostics.begin(PipelineEvent.WAIT)
            var returned = false
            try {
                gate.wait()
                returned = true
            } finally {
                StagePipelineDiagnostics.end(diagnostics, if (returned) PipelineEvent.WAIT_RETURN else null)
            }
        }

        private fun createEgl() {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) { "No EGL display" }
            val versions = IntArray(2)
            check(EGL14.eglInitialize(display, versions, 0, versions, 1)) { "Unable to initialize EGL" }
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val attributes = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_DEPTH_SIZE, 16, EGL14.EGL_NONE
            )
            check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                "No compatible OpenGL ES 2 configuration"
            }
            eglContext = EGL14.eglCreateContext(
                display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "Unable to create OpenGL context" }
            eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "Unable to create the immersive surface" }
            check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) { "Unable to bind OpenGL context" }
            EGL14.eglSwapInterval(display, 1)
        }

        private fun destroyEgl() {
            if (display == EGL14.EGL_NO_DISPLAY) return
            runCatching { renderer?.release() }
            renderer = null
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
            eglSurface = EGL14.EGL_NO_SURFACE
            eglContext = EGL14.EGL_NO_CONTEXT
            display = EGL14.EGL_NO_DISPLAY
        }
    }

    companion object {
        private const val BACKGROUND_PLAYING_FRAME_INTERVAL_NANOS = 48_000_000L
    }
}

