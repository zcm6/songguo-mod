package com.songguomusic.app.visual.emily

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.songguomusic.app.BuildConfig
import com.songguomusic.app.DisplayRefreshRateRuntime
import com.songguomusic.app.createRendererWebView
import com.songguomusic.app.data.prefs.DisplayRefreshRatePreference
import com.songguomusic.app.diagnostics.RenderPipelineDiagnostics
import com.songguomusic.app.visual.immersive.StagePipelineDiagnostics
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.remote.usesDedicatedPlaybackAccount
import com.songguomusic.app.data.remote.usesPrivatePlaybackAccount
import com.songguomusic.app.player.EmilyPcmBridge
import com.songguomusic.app.player.SpectrumProcessor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * A visual observer of SONG's existing ExoPlayer. This view never plays, pauses, seeks,
 * resolves a track, requests audio focus, or creates a second media player.
 * All Javascript and dependent resources are served from one controlled local origin.
 */
@UnstableApi
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
@Suppress("DEPRECATION")
class EmilySceneView(
    context: Context,
    private val httpClient: OkHttpClient = OkHttpClient(),
) : FrameLayout(context) {
    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        const val INDEX_URL = "$ORIGIN/emily/index.html"
        private const val MAX_MEDIA_BYTES = 96L * 1024L * 1024L
        private const val EMPTY_PCM = "{\"generation\":0,\"mediaKey\":\"\",\"packets\":[]}"
        private const val VISUAL_DIAGNOSTIC_LIMIT = 20
        private const val PRESENTATION_PREPARATION_LIMIT_MS = 1_000L
        private val diagnosticLock = Any()
        // Process-local only: a replacement Emily view can inspect its predecessor's
        // failure without adding preferences, files, playback state or user data.
        private val visualDiagnosticRing = ArrayDeque<String>()
        private val diagnosticName = Regex("""^(?:Error|[A-Za-z][A-Za-z0-9]{0,48}(?:Error|Exception)|WebGLContextLost|unclassified)$""")
        private val diagnosticPhase = Regex("""^[A-Za-z0-9_.:-]{1,64}$""")
        private val diagnosticModules = setOf(
            "base", "audio", "beatmap", "camera", "gesture", "lyrics", "render", "shaders",
            "stage-motion", "transition", "song-runtime", "song-layout", "song-pose", "song-clock", "host", "webview",
            "three.r128.min", "music-tempo.min",
        )

        private fun appendVisualDiagnostic(record: JSONObject) {
            val safe = record.toString()
            synchronized(diagnosticLock) {
                while (visualDiagnosticRing.size >= VISUAL_DIAGNOSTIC_LIMIT) visualDiagnosticRing.removeFirst()
                visualDiagnosticRing.addLast(safe)
            }
            android.util.Log.w("SONG-Emily", safe)
        }

        private fun safeDiagnosticModule(value: String): String {
            // Accept known bundled basenames only. Neither full URLs nor arbitrary
            // exception messages can enter native logs through this field.
            val module = value.removeSuffix(".js")
            return module.takeIf { it in diagnosticModules } ?: "unknown"
        }
    }

    var onReady: () -> Unit = {}
    var onPresentationReady: (String) -> Unit = {}
    /** State streaming is opt-in; production UI uses presentation/error, not full diagnostic snapshots. */
    @Volatile var onState: ((String) -> Unit)? = null
        set(value) {
            field = value
            dispatch("subscribeState", (value != null).toString())
        }
    var onError: (String) -> Unit = {}
    /** Main-thread visual snapshot; its native row layout must precede the matching transport clock. */
    var positionSettings: ((Long, String) -> String?)? = null
    /** Main-thread held session identity/clock, checked against this UI song even during play resolution. */
    internal var pausedSessionSnapshot: ((String) -> EmilyPausedVisualSnapshot?)? = null
    /** Read the controller's single current player; this observer never owns a second playback chain. */
    internal var currentPlayerProvider: (() -> ExoPlayer)? = null
    internal var analysisAuthorityProvider: (() -> EmilyAnalysisAuthority?)? = null
    /** Current route/Activity eligibility, rechecked at asynchronous preparation boundaries. */
    internal var presentationPreparationAllowed: (() -> Boolean)? = null
    var onInteraction: (Boolean) -> Unit = {}
    var onToggleShelf: () -> Unit = {}
    internal var hostedInProjection: Boolean = false
    internal var onDisallowIntercept: ((Boolean) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val uiEpoch = AtomicLong()
    private var entryCount = 0
    private var entryStartedAt = 0L
    private var entryPresentedMs = -1L
    private var presentedMediaKey = ""
    private val presentationGate = EmilyPresentationGate()
    private val presentationEpoch = AtomicLong()
    private var presentationTargetKey = ""
    private var presentationInputRevision = 0L
    private var presentedFrame: PresentedFrame? = null
    private var preparationRequested = false
    private var preparingPresentation = false
    private var preparationDeadlineMs = 0L
    private var preparationFrame: PreparationFrame? = null
    private var preparedFrame: PreparationFrame? = null
    private val expirePresentationPreparation = Runnable {
        if (preparationRequested && !active) {
            invalidatePreparedPresentation()
            stopObserving()
        }
    }
    @Volatile private var presentationHeld = false
    @Volatile private var reusable = true
    val canReuse: Boolean get() = !disposed && reusable

    fun hasPresented(mediaKey: String): Boolean = mediaKey.isNotBlank() &&
        mediaKey == presentedMediaKey && canReuse

    // Compared from the WebView bridge thread. Window and lease state remain UI-thread-only.
    private val parkedDrawingBufferTicket = AtomicReference<String?>()
    private var displayedCanvasInLease = false

    internal val canParkDrawingBuffer: Boolean get() = displayedCanvasInLease && canReuse && ready &&
        !requestedActive && !active && !preparationRequested && !preparingPresentation && preparedFrame == null &&
        player == null && parent == null && !isAttachedToWindow && !web.isAttachedToWindow

    internal fun parkDrawingBuffer() {
        if (!canParkDrawingBuffer || parkedDrawingBufferTicket.get() != null) return
        val ticket = java.util.UUID.randomUUID().toString()
        parkedDrawingBufferTicket.set(ticket)
        dispatch("parkDrawingBuffer", JSONObject.quote(ticket))
    }

    internal fun restoreParkedDrawingBuffer() {
        val ticket = parkedDrawingBufferTicket.getAndSet(null) ?: return
        // Queue before settings/preparation for the next lease, including when the WebView is paused.
        dispatch("restoreParkedDrawingBuffer", JSONObject.quote(ticket))
    }


    fun beginUiLease() {
        restoreParkedDrawingBuffer()
        displayedCanvasInLease = false
        stopPresentationPreparation()
        uiEpoch.incrementAndGet()
        holdPresentation()
        entryCount++
    }

    private fun holdPresentation(hide: Boolean = true) {
        presentationGate.begin(presentationEpoch.incrementAndGet())
        presentationTargetKey = ""
        presentationHeld = true
        // A retained WebView can composite its last buffer before JS draws again.
        // Keep it VISIBLE for RAF/compositing, but withhold that buffer from this lease.
        if (hide) {
            presentedFrame = null
            web.alpha = 0f
        }
        entryStartedAt = SystemClock.uptimeMillis()
        entryPresentedMs = -1L
        presentedMediaKey = ""
    }

    /** Stop observation and detach UI closures, retaining only this renderer's bounded caches. */
    fun parkForReuse() {
        if (!disposed) suspendScene()
        uiEpoch.incrementAndGet()
        presentationGate.invalidate()
        onReady = {}; onPresentationReady = {}; onState = null; onError = {}
        onInteraction = {}; onToggleShelf = {}; positionSettings = null; pausedSessionSnapshot = null
        hostedInProjection = false
        onDisallowIntercept = null
        currentPlayerProvider = null
        analysisAuthorityProvider = null
        presentationPreparationAllowed = null
        player = null
        spectrum = null
    }
    private val coverWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "SONG-EmilyCover").apply { isDaemon = true }
    }
    private val coverRevision = AtomicLong()
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    private val streams = ConcurrentHashMap.newKeySet<InputStream>()
    private val analysisStoreDelegate = lazy {
        VerifiedAnalysisMediaStore(java.io.File(context.cacheDir, "emily-analysis-verified"))
    }
    private val analysisCleanup = Executors.newSingleThreadExecutor { task ->
        Thread(task, "SONG-EmilyAnalysisCache").apply { isDaemon = true }
    }
    private val analysisEpoch = AtomicLong()
    private val analysisReadEpoch = AtomicLong()
    private var analysisAuthorityEpoch = 0L
    private var analysisRepresentation = ""
    private val pendingCover = AtomicReference<CoverSnapshot?>()
    private val coverEncoding = AtomicBoolean(false)
    private var lastCoverInput: Bitmap? = null
    private var lastCoverArtworkIdentity: String? = null
    // True only while an owned pixel copy is encoding or its bytes are published.
    // A new Compose image request must not invalidate those same-artwork pixels.
    private var coverPixelsPrepared = false
    private var lastCoverSubmitted = false
    private var lastCoverRequestMissing = false
    private var lastCoverMissing = false
    @Volatile private var coverMediaKey = ""
    @Volatile private var publishedCover: CoverResource? = null
    @Volatile private var mediaSource: MediaResource? = null
    @Volatile private var mediaReadSnapshot = MediaReadSnapshot(0L, "idle")
    @Volatile private var disposed = false
    @Volatile private var active = false
    @Volatile private var pcm: EmilyPcmBridge.Consumer? = null
    private val pcmChannel = EmilyPcmChannel()
    @Volatile private var binaryPcmAvailable = false
    private val binaryPcmRequests = AtomicLong()
    private val binaryPcmReplies = AtomicLong()
    private val binaryPcmBytes = AtomicLong()
    private val binaryPcmErrors = AtomicLong()
    private val textPcmDrains = AtomicLong()
    private val textPcmBlocked = AtomicLong()
    private val pcmRequestInFlight = AtomicBoolean(false)
    private val pcmWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "SONG-EmilyPcmWire").apply { isDaemon = true }
    }
    private var requestedActive = false
    private var webInitialized = false
    private var loaded = false
    private var ready = false
    private var interaction = false
    private var touchBounds: RectF? = null
    private var ownsTouch = false
    private var player: ExoPlayer? = null
    private var spectrum: SpectrumProcessor? = null
    private var listening = false
    @Volatile private var song: Song? = null
    private data class AnalysisSongSnapshot(val song: Song, val representation: String)
    @Volatile private var analysisSongSnapshot: AnalysisSongSnapshot? = null
    @Volatile private var generation = 0L
    private var mediaIdentity = ""
    private var seekRevision = 0L
    @Volatile private var transportSequence = 0L
    @Volatile private var transportHealthChecksSkipped = 0L
    @Volatile private var transportPollIntervalMs = EmilyTransportCadence.CLOCK_INTERVAL_MS
    private var seedPending = true
    private val transportCadence = EmilyTransportCadence<TransportSample>()
    private var settingsJson = "{}"
    private var lyricsJson: String? = null
    private val settingsInput = EmilyCanonicalObjectCache(::normalizeObject)
    private val lyricsInput = EmilyCanonicalObjectCache(::normalizeObject)
    // Last main-thread transport sample, retained while parked. Bridge threads
    // must never query ExoPlayer to reconstruct these diagnostic fields.
    @Volatile private var lastVisualSnapshotSource = EmilyVisualSnapshotSource.EMPTY
    @Volatile private var lastTimelineItemCount = 0

    private data class CoverResource(val key: String, val revision: Long, val bytes: ByteArray)
    private data class CoverSnapshot(val key: String, val revision: Long, val bitmap: Bitmap)
    private data class PresentedFrame(
        val player: ExoPlayer,
        val key: String,
        val coverRevision: Long,
        val width: Int,
        val height: Int,
    )
    private data class PreparationFrame(
        val player: ExoPlayer,
        val snapshot: EmilyVisualSnapshot,
        val seekRevision: Long,
        val inputRevision: Long,
        val width: Int,
        val height: Int,
    )
    private data class MediaResource(val generation: Long, val key: String, val uri: Uri, val analysisEpoch: Long)
    private data class MediaReadSnapshot(
        val generation: Long,
        val phase: String,
        val httpStatus: Int? = null,
        val contentLength: Long? = null,
        val errorClass: String? = null,
        val analysisPolicy: String? = null,
    )
    private data class TransportSample(
        val item: MediaItem?,
        val snapshot: EmilyVisualSnapshot,
        val playing: Boolean,
        val playWhenReady: Boolean,
        val state: Int,
        val suppression: Int,
        val error: String?,
        val speed: Float,
        val seekRevision: Long,
    )

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { onPlayerStateChanged() }
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            seekRevision++
            onPlayerStateChanged()
        }
    }
    private val poll = object : Runnable {
        override fun run() {
            if (!active || disposed) return
            sendTransport(healthCheck = true)
        }
    }
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean = true
        override fun onDoubleTap(event: MotionEvent): Boolean {
            if (active) onToggleShelf()
            return true
        }
        override fun onLongPress(event: MotionEvent) {
            if (active) dispatch("recenter")
        }
    })

    private val web = createRendererWebView(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        isHorizontalScrollBarEnabled = false
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            // Required by the zero-gain WebAudio analyser. Production JS never creates
            // or controls an HTMLAudioElement and cannot command the native player.
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        // Production and ordinary debug builds do not expose a remote JS control surface.
        WebView.setWebContentsDebuggingEnabled(BuildConfig.BUILD_TYPE == "benchmark")
        addJavascriptInterface(Bridge(), "Android")
        try { installPcmMessages(this) } catch (_: RuntimeException) { pcmChannel.disable() }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.toString() != INDEX_URL

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                resource(request)

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) {
                    val record = nativeVisualDiagnostic("main-frame", "WebViewResourceError", "main-frame")
                        .put("errorCode", error.errorCode)
                    appendVisualDiagnostic(record)
                    if (!disposed) reportError("沉浸效果暂时不可用，请重新进入")
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                appendVisualDiagnostic(nativeVisualDiagnostic("render-process", "WebViewRenderProcessGone", "render-process")
                    .put("didCrash", detail.didCrash())
                    .put("rendererPriorityAtExit", detail.rendererPriorityAtExit()))
                if (!disposed) onError("沉浸效果暂时不可用，请重新进入")
                dispose()
                return true
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                // Do not print URLs, lyric text, provider tokens or arbitrary JS console data.
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    val module = runCatching { Uri.parse(message.sourceId()).lastPathSegment }.getOrNull().orEmpty()
                    appendVisualDiagnostic(nativeVisualDiagnostic("console", "unclassified", "console")
                        .put("module", safeDiagnosticModule(module))
                        .put("line", message.lineNumber().coerceIn(0, 10_000_000)))
                }
                return true
            }
        }
        setOnTouchListener { _, event ->
            if (!active || !isEnabled) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> setInteraction(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> setInteraction(false)
            }
            gestures.onTouchEvent(event)
            false // The original JS pointer/drag/inertia implementation receives every event.
        }
    }

    private val refreshRateListener: (DisplayRefreshRatePreference) -> Unit = { mode ->
        main.post {
            if (!disposed && ready) {
                dispatch("setTargetFps", emilyTargetFpsFor(mode).toString())
            }
        }
    }

    private fun emilyTargetFpsFor(mode: DisplayRefreshRatePreference): Int =
        if (mode == DisplayRefreshRatePreference.POWER_SAVING_60) 60 else 0

    // N200: process-local benchmark controls; release cannot enable observation or
    // change layer policy through this bridge. All View reads/writes stay on main.
    private val benchmarkRequestSerial = AtomicLong(0L)
    private val benchmarkModeSerial = AtomicLong(0L)
    @Volatile private var benchmarkSnapshotJson = "{\"supported\":false,\"requestSerial\":0}"
    private var benchmarkRequestedMode = "hardware"
    private var benchmarkAppliedSerial = 0L

    private fun publishBenchmarkSnapshot(serial: Long, outcome: String) {
        if (BuildConfig.BUILD_TYPE != "benchmark") return
        var owner: Context? = context
        while (owner is android.content.ContextWrapper && owner !is android.app.Activity) {
            val next = owner.baseContext
            if (next === owner) break
            owner = next
        }
        val window = (owner as? android.app.Activity)?.window
        benchmarkSnapshotJson = JSONObject().apply {
            put("supported", true)
            put("package", context.packageName)
            put("versionCode", BuildConfig.VERSION_CODE)
            put("versionName", BuildConfig.VERSION_NAME)
            put("mainPid", android.os.Process.myPid())
            put("requestSerial", serial)
            put("appliedSerial", serial)
            put("layerAppliedSerial", benchmarkAppliedSerial)
            put("modeSerial", benchmarkModeSerial.get())
            put("requestedMode", benchmarkRequestedMode)
            put("appliedMode", when (web.layerType) {
                View.LAYER_TYPE_HARDWARE -> "hardware"
                View.LAYER_TYPE_NONE -> "none"
                else -> "unsupported"
            })
            put("layerType", web.layerType)
            put("webHardwareAccelerated", web.isHardwareAccelerated)
            put("windowHardwareAccelerated", window?.decorView?.isHardwareAccelerated ?: rootView.isHardwareAccelerated)
            put("windowHardwareFlag", window?.attributes?.flags?.let {
                (it and android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED) != 0
            } ?: false)
            put("attached", web.isAttachedToWindow)
            put("active", active)
            put("ready", ready)
            put("disposed", disposed)
            put("presentationHeld", presentationHeld)
            put("generation", generation)
            put("uiEpoch", uiEpoch.get())
            put("width", web.width)
            put("height", web.height)
            put("alpha", web.alpha.toDouble())
            put("outcome", outcome)
            put("snapshotElapsedRealtimeNanos", SystemClock.elapsedRealtimeNanos())
            put("diagnosticsEnabled", RenderPipelineDiagnostics.enabled || StagePipelineDiagnostics.enabled)
            put("renderDiagnostics", RenderPipelineDiagnostics.snapshot())
            put("stageDiagnostics", StagePipelineDiagnostics.snapshot())
        }.toString()
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        webInitialized = true
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!webInitialized) return
        if (!enabled) {
            val time = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(time, time, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
            try { web.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            setInteraction(false)
        }
        web.isEnabled = enabled
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (hostedInProjection) return false
        return handleSceneTouchEvent(event)
    }

    internal fun dispatchProjectedTouchEvent(event: MotionEvent): Boolean = handleSceneTouchEvent(event)

    private fun handleSceneTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || !active || disposed) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            ownsTouch = touchBounds?.contains(event.x, event.y) ?: true
        }
        if (!ownsTouch) return false
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) ownsTouch = false
        return handled
    }

    /** Drawing uses the complete original viewport; paging keeps its original side/top gutters. */
    fun submitTouchBounds(left: Float, top: Float, right: Float, bottom: Float) {
        touchBounds = RectF(left, top, right, bottom)
    }

    /** Loads only the bundled production entry; call on the UI thread. */
    fun attach() {
        if (disposed || loaded) return
        loaded = true
        web.loadUrl(INDEX_URL)
    }

    fun bindPlayer(player: ExoPlayer, spectrum: SpectrumProcessor) {
        if (disposed || this.player === player && this.spectrum === spectrum) return
        stopObserving()
        this.player = player
        this.spectrum = spectrum
        presentationInputChanged()
        seedPending = true
        transportCadence.reset()
        if (active) startObserving()
        sendTransport()
    }

    fun submitSong(song: Song?) {
        if (disposed || this.song == song) return
        val analysis = song?.let { AnalysisSongSnapshot(it, analysisRepresentationOf(it)) }
        this.song = song
        analysisSongSnapshot = analysis
        presentationInputChanged()
        sendTransport()
    }

    /** Revocation is immediate; optional private file cleanup never runs on Main. */
    internal fun refreshAnalysisAuthority() {
        if (disposed) return
        if (refreshAnalysisAuthorityState()) {
            transportCadence.reset()
            sendTransport()
        }
    }

    private fun currentAnalysisAuthority(): EmilyAnalysisAuthority? = runCatching {
        analysisAuthorityProvider?.invoke()?.takeIf {
            it.epoch > 0 && System.currentTimeMillis() < it.rightsDeadlineMs
        }
    }.getOrNull()

    private fun refreshAnalysisAuthorityState(): Boolean {
        val authority = currentAnalysisAuthority()?.epoch ?: 0L
        if (authority == analysisAuthorityEpoch) return false
        analysisAuthorityEpoch = authority
        val epoch = analysisEpoch.incrementAndGet()
        cancelMediaReads()
        mediaSource = mediaSource?.copy(analysisEpoch = epoch)
        if (!analysisCleanup.isShutdown) analysisCleanup.execute {
            if (analysisStoreDelegate.isInitialized()) analysisStoreDelegate.value.clear()
        }
        dispatch("analysisInvalidated")
        return true
    }

    private fun analysisKey(source: MediaResource): String? {
        if (!analysisCurrent(source)) return null
        val authority = currentAnalysisAuthority() ?: return null
        val input = analysisSongSnapshot?.takeIf { it.song === song } ?: return null
        input.song.takeIf { it.stableKey == source.key && !it.isLocal &&
            (!it.usesPrivatePlaybackAccount || it.usesDedicatedPlaybackAccount) &&
            it.source.name in authority.knownSources && it.externalPlaybackUri == null &&
            it.remoteStreamUrl == source.uri.toString() && it.resolvedPlaybackQuality != null } ?: return null
        return VerifiedAnalysisMediaStore.hash(JSONObject().apply {
            put("authority", authority.epoch); put("key", source.key); put("uri", source.uri.toString())
            put("representation", input.representation)
        }.toString())
    }

    private fun analysisRepresentationOf(value: Song): String = JSONObject().apply {
        put("duration", value.durationMs); put("requested", value.requestedPlaybackQuality?.name ?: "")
        put("resolved", value.resolvedPlaybackQuality?.name ?: ""); put("trial", value.isTrial)
        put("platform", JSONObject(value.platformData.toSortedMap()))
    }.toString()

    private fun analysisCurrent(source: MediaResource): Boolean = active && !disposed &&
        mediaSource === source && source.analysisEpoch == analysisEpoch.get()

    fun submitSettings(json: String) {
        if (disposed) return
        val safe = settingsInput.canonical(json) ?: return
        if (settingsJson == safe) return
        settingsJson = safe
        presentationInputChanged()
        dispatch("settings", safe)
    }

    /** Also primes settings before the WebView is ready or while the scene is inactive. */
    fun refreshPositionSettings() {
        if (disposed) return
        val current = player ?: return
        val snapshot = visualSnapshot(current)
        applyPositionSettings(snapshot.positionMs, snapshot.mediaKey)
    }

    private fun visualSnapshot(current: ExoPlayer, item: MediaItem? = current.currentMediaItem): EmilyVisualSnapshot {
        val itemCount = current.mediaItemCount
        val timelineKey = item?.mediaId?.takeIf(String::isNotBlank)
        val presentedKey = song?.stableKey
        val paused = if (item == null && itemCount == 0 && !current.isPlaying &&
            !presentedKey.isNullOrBlank()) {
            pausedSessionSnapshot?.invoke(presentedKey)
        } else null
        val duration = current.duration.takeUnless { it == C.TIME_UNSET || it < 0L }
            ?: song?.takeIf { it.stableKey == timelineKey }?.durationMs
        return resolveEmilyVisualSnapshot(
            timelineMediaKey = item?.mediaId,
            timelineItemCount = itemCount,
            timelinePositionMs = current.currentPosition,
            timelineDurationMs = duration,
            timelineIsPlaying = current.isPlaying,
            timelinePlayWhenReady = current.playWhenReady,
            presentedSongKey = presentedKey,
            pausedSession = paused,
        )
    }

    private fun applyPositionSettings(positionMs: Long, mediaKey: String) {
        val builder = positionSettings ?: return
        runCatching { builder(positionMs, mediaKey) }.onSuccess { value ->
            value?.let(::submitSettings)
        }.onFailure {
            // A layout failure must not escape a Player.Listener or interrupt audio.
            appendVisualDiagnostic(nativeVisualDiagnostic("layout", "NativeLayoutError", "position-layout"))
            reportError("歌词排版暂时不可用，请重新进入")
        }
    }

    fun submitLyrics(json: String?) {
        if (disposed) return
        val safe = json?.let { lyricsInput.canonical(it) ?: return }
        // Kotlin serialization may emit 0.0 where JSONObject emits 0. Comparing
        // raw input with the stored normalized value reimported/cleared lyrics
        // every time a row-layout update reached this AndroidView.
        if (lyricsJson == safe) return
        lyricsJson = safe
        presentationInputChanged()
        dispatch("lyrics", safe ?: "null")
    }

    /** Artwork identity travels with its bitmap; a retained previous cover is never a new song's input. */
    fun submitCover(mediaKey: String, artworkIdentity: String?, bitmap: Bitmap?, missing: Boolean) {
        if (disposed) return
        val actualKey = player?.let { visualSnapshot(it).mediaKey }.orEmpty()
        if (mediaKey != actualKey) return
        selectCoverMedia(actualKey)
        val sameArtwork = lastCoverSubmitted && artworkIdentity == lastCoverArtworkIdentity
        // The view owns these copied pixels/encoded bytes independently of Coil's
        // Bitmap instance. Keep their revision (and JS's committed GPU texture)
        // while the same real URI is loading again or yields another Bitmap.
        // A different song/URI or a confirmed missing cover still invalidates it.
        if (sameArtwork && !missing && coverPixelsPrepared) return
        if (sameArtwork && bitmap === lastCoverInput && missing == lastCoverRequestMissing) return
        lastCoverSubmitted = true
        lastCoverArtworkIdentity = artworkIdentity
        lastCoverRequestMissing = missing
        lastCoverMissing = missing
        lastCoverInput = bitmap
        coverPixelsPrepared = false
        presentationInputChanged()
        val revision = coverRevision.incrementAndGet()
        pendingCover.getAndSet(null)?.bitmap?.recycle()
        if (bitmap == null || bitmap.isRecycled) {
            publishedCover = null
            lastCoverMissing = missing || bitmap?.isRecycled == true || actualKey.isBlank()
            dispatch("cover", coverPayload())
            return
        }
        val snapshot = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        if (snapshot == null) {
            publishedCover = null
            lastCoverMissing = true
            dispatch("cover", coverPayload())
            return
        }
        publishedCover = null
        lastCoverMissing = false
        coverPixelsPrepared = true
        dispatch("cover", coverPayload())
        pendingCover.set(CoverSnapshot(actualKey, revision, snapshot))
        encodePendingCovers()
    }

    private fun selectCoverMedia(key: String) {
        if (coverMediaKey == key) return
        coverMediaKey = key
        presentationInputChanged()
        coverRevision.incrementAndGet()
        pendingCover.getAndSet(null)?.bitmap?.recycle()
        publishedCover = null
        lastCoverInput = null
        lastCoverArtworkIdentity = null
        coverPixelsPrepared = false
        lastCoverSubmitted = false
        lastCoverRequestMissing = false
        lastCoverMissing = key.isBlank()
        // Pending does not erase the old shader texture: JS first gathers that
        // texture, then commits only this key's decoded cover before expanding.
        dispatch("cover", coverPayload())
    }

    private fun coverPayload(): String = JSONObject().apply {
        val cover = publishedCover?.takeIf { it.key == coverMediaKey && it.revision == coverRevision.get() }
        put("key", coverMediaKey)
        put("revision", coverRevision.get())
        put("url", cover?.let { "$ORIGIN/emily/cover/${it.revision}.png" } ?: JSONObject.NULL)
        put("missing", lastCoverMissing)
    }.toString()

    private fun encodePendingCovers() {
        if (disposed || !coverEncoding.compareAndSet(false, true)) return
        coverWorker.execute {
            try {
                while (!disposed) {
                    val frame = pendingCover.getAndSet(null) ?: break
                    try {
                        if (coverRevision.get() != frame.revision) continue
                        val bytes = runCatching {
                            ByteArrayOutputStream().use { output ->
                                if (frame.bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) output.toByteArray()
                                else null
                            }
                        }.getOrNull()
                        if (bytes == null) {
                            main.post {
                                if (!disposed && coverMediaKey == frame.key && coverRevision.get() == frame.revision) {
                                    publishedCover = null
                                    coverPixelsPrepared = false
                                    lastCoverMissing = true
                                    presentationInputChanged()
                                    dispatch("cover", coverPayload())
                                    if (preparationRequested && !active) preparePresentation()
                                }
                            }
                            continue
                        }
                        main.post {
                            if (!disposed && coverMediaKey == frame.key && coverRevision.get() == frame.revision) {
                                publishedCover = CoverResource(frame.key, frame.revision, bytes)
                                lastCoverMissing = false
                                presentationInputChanged()
                                dispatch("cover", coverPayload())
                                if (preparationRequested && !active) preparePresentation()
                            }
                        }
                    } finally { frame.bitmap.recycle() }
                }
            } finally {
                coverEncoding.set(false)
                // A submission can race the last empty poll; keep only the newest cover.
                if (!disposed && pendingCover.get() != null) encodePendingCovers()
            }
        }
    }

    fun resume() {
        if (disposed) return
        requestedActive = true
        if (isAttachedToWindow) activate()
    }

    /** One bounded visual snapshot. Playback, PCM observation and analysis remain inactive. */
    internal fun preparePresentation() {
        if (disposed || active || presentationPreparationAllowed?.invoke() != true) return
        preparationRequested = true
        if (!canPreparePresentation()) return
        if (preparationDeadlineMs == 0L) {
            preparationDeadlineMs = SystemClock.uptimeMillis() + PRESENTATION_PREPARATION_LIMIT_MS
            main.postDelayed(expirePresentationPreparation, PRESENTATION_PREPARATION_LIMIT_MS)
        }
        if (SystemClock.uptimeMillis() >= preparationDeadlineMs || !ready || width <= 0 || height <= 0) return
        if (preparingPresentation || preparedFrame != null) return
        if (!listening) player?.let { it.addListener(listener); listening = true }
        web.onResume()
        sendTransportSnapshot(healthCheck = false, preparation = true)
    }

    private fun canPreparePresentation(): Boolean = isAttachedToWindow && isShown &&
        hasWindowFocus() && windowVisibility == View.VISIBLE && presentationPreparationAllowed?.invoke() == true &&
        (preparationDeadlineMs == 0L || SystemClock.uptimeMillis() < preparationDeadlineMs)

    private fun presentationInputChanged() {
        presentationInputRevision++
        if (preparationRequested && !active) invalidatePreparedPresentation()
        else preparedFrame = null
    }

    private fun invalidatePreparedPresentation() {
        preparationFrame = null
        preparedFrame = null
        if (!active && preparationRequested) {
            preparingPresentation = false
            presentationEpoch.incrementAndGet()
            presentationGate.invalidate()
            presentationTargetKey = ""
            presentationHeld = true
            presentedMediaKey = ""
            presentedFrame = null
            web.alpha = 0f
            dispatch("suspend")
            web.onPause()
        }
    }

    private fun stopPresentationPreparation() {
        if (!preparationRequested) return
        invalidatePreparedPresentation()
        preparationRequested = false
        preparationDeadlineMs = 0L
        main.removeCallbacks(expirePresentationPreparation)
        if (!active) stopObserving()
    }

    private fun preparationFrameIsCurrent(frame: PreparationFrame): Boolean {
        val current = player ?: return false
        val snapshot = visualSnapshot(current)
        return frame.player === current && frame.inputRevision == presentationInputRevision &&
            frame.seekRevision == seekRevision && frame.width == width && frame.height == height &&
            frame.snapshot.mediaKey == song?.stableKey &&
            frame.snapshot.mediaKey == snapshot.mediaKey && (current.isPlaying || frame.snapshot == snapshot)
    }

    private fun onPlayerStateChanged() {
        if (preparationRequested && !active) {
            presentationInputChanged()
            preparePresentation()
        } else sendTransport()
    }

    fun suspendScene() {
        requestedActive = false
        stopPresentationPreparation()
        deactivate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restoreParkedDrawingBuffer()
        attach()
        if (requestedActive) activate()
        else if (preparationRequested) preparePresentation()
    }

    override fun onDetachedFromWindow() {
        stopPresentationPreparation()
        deactivate()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        presentationInputChanged()
        if (preparationRequested && !active) preparePresentation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) stopPresentationPreparation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) stopPresentationPreparation()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) stopPresentationPreparation()
        else if (preparationRequested && !active) preparePresentation()
    }

    fun dispose() {
        if (disposed) return
        DisplayRefreshRateRuntime.removeListener(refreshRateListener)
        parkedDrawingBufferTicket.set(null)
        requestedActive = false
        stopPresentationPreparation()
        deactivate()
        dispatch("dispose")
        disposed = true
        ready = false
        generation++
        coverRevision.incrementAndGet()
        pendingCover.getAndSet(null)?.bitmap?.recycle()
        coverWorker.shutdownNow()
        pcmWorker.shutdownNow()
        analysisEpoch.incrementAndGet()
        if (!analysisCleanup.isShutdown) {
            analysisCleanup.execute { if (analysisStoreDelegate.isInitialized()) analysisStoreDelegate.value.clear() }
            analysisCleanup.shutdown()
        }
        mediaSource = null
        publishedCover = null
        lastCoverInput = null
        lastCoverArtworkIdentity = null
        coverPixelsPrepared = false
        positionSettings = null
        pausedSessionSnapshot = null
        currentPlayerProvider = null
        analysisAuthorityProvider = null
        presentationPreparationAllowed = null
        song = null
        analysisSongSnapshot = null
        player = null
        spectrum = null
        web.removeJavascriptInterface("Android")
        web.stopLoading()
        removeView(web)
        web.destroy()
    }

    private fun currentFrameIdentity(): PresentedFrame? {
        val boundPlayer = player ?: return null
        val mediaKey = visualSnapshot(boundPlayer).mediaKey.takeIf(String::isNotBlank) ?: return null
        return PresentedFrame(boundPlayer, mediaKey, coverRevision.get(), width, height)
    }

    private fun activate() {
        if (disposed || active) return
        val prepared = preparedFrame
        val keepPreparedPixels = prepared != null && preparationFrameIsCurrent(prepared) &&
            !prepared.player.isPlaying && !prepared.player.playWhenReady &&
            prepared.snapshot == visualSnapshot(prepared.player) &&
            isAttachedToWindow && isShown && windowVisibility == View.VISIBLE
        // Full can briefly cover this same attached stage. Keep its acknowledged
        // canvas on screen while the resumed WebView submits a new frame.
        val keepCurrentPixels = presentedFrame?.let { it == currentFrameIdentity() } == true &&
            web.alpha == 1f && isAttachedToWindow && isShown && windowVisibility == View.VISIBLE
        // Stop the bounded snapshot before starting the existing live observer/PCM path.
        stopPresentationPreparation()
        holdPresentation(hide = !keepPreparedPixels && !keepCurrentPixels)
        if (keepPreparedPixels || keepCurrentPixels) web.alpha = 1f
        active = true
        seedPending = true
        transportCadence.reset()
        web.onResume()
        startObserving()
        // Seed the current player's identity before the retained scene can resume an old one.
        sendTransport()
        dispatch("resume", presentationEpoch.get().toString())
    }

    private fun deactivate() {
        if (disposed) {
            pcmChannel.invalidate { active = false }
            ownsTouch = false
            main.removeCallbacks(poll)
            return
        }
        // GestureDetector owns delayed tap/long-press messages independently of
        // WebView. Cancel them even when a former lease is already inactive.
        val time = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(time, time, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try { gestures.onTouchEvent(cancel); web.dispatchTouchEvent(cancel) }
        finally { cancel.recycle() }
        ownsTouch = false
        setInteraction(false)
        if (!active) return
        pcmChannel.invalidate { active = false }
        main.removeCallbacks(poll)
        dispatch("suspend")
        stopObserving()
        cancelMediaReads()
        web.onPause()
    }

    private fun startObserving() {
        if (!listening) player?.let { it.addListener(listener); listening = true }
        if (pcm == null) pcm = spectrum?.acquireEmilyPcm()
    }

    private fun stopObserving() {
        if (listening) player?.removeListener(listener)
        listening = false
        pcm?.close()
        pcm = null
    }

    /** One demand-driven binary reply; packing never runs in the listener's UI callback. */
    private fun installPcmMessages(view: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)) return
        WebViewCompat.addWebMessageListener(view, "SongPcm", setOf(ORIGIN), listener@{ _, message, origin, mainFrame, reply ->
            if (!mainFrame || origin.scheme != "https" || origin.host != "appassets.androidplatform.net" ||
                origin.port !in listOf(-1, 443) || message.type != WebMessageCompat.TYPE_STRING) return@listener
            val requestId = message.data?.takeIf { it.length in 1..32 && it.all { c -> c in '0'..'9' } } ?: return@listener
            val observer = pcm ?: run { reply.postMessage("fallback:$requestId"); return@listener }
            var busy = false
            val revision = pcmChannel.claim {
                if (!active || disposed) false
                else pcmRequestInFlight.compareAndSet(false, true).also { busy = !it }
            } ?: run { reply.postMessage(if (busy) "busy:$requestId" else "fallback:$requestId"); return@listener }
            binaryPcmRequests.incrementAndGet()
            val epoch = uiEpoch.get()
            fun current() = pcmChannel.current(revision) && active && !disposed && pcm === observer && epoch == uiEpoch.get()
            try {
                pcmWorker.execute {
                    try {
                        if (!current()) return@execute
                        val bytes = runCatching { observer.drainBinary(requestId, isCurrent = ::current) }.getOrNull()
                        main.post {
                            if (!current()) return@post
                            if (bytes == null) { binaryPcmErrors.incrementAndGet(); reply.postMessage("fallback:$requestId") }
                            else runCatching { reply.postMessage(bytes) }.onSuccess {
                                binaryPcmReplies.incrementAndGet();binaryPcmBytes.addAndGet(bytes.size.toLong())
                            }.onFailure {
                                // JS times out and negotiates the still-supported text bridge.
                                binaryPcmErrors.incrementAndGet()
                                pcmChannel.disable()
                            }
                        }
                    } finally { pcmRequestInFlight.set(false) }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                pcmRequestInFlight.set(false)
                binaryPcmErrors.incrementAndGet()
                reply.postMessage("fallback:$requestId")
            }
        })
        binaryPcmAvailable = true
    }

    private fun setInteraction(value: Boolean) {
        if (interaction == value) return
        interaction = value
        parent?.requestDisallowInterceptTouchEvent(value)
        onDisallowIntercept?.invoke(value)
        onInteraction(value)
    }

    private fun sendTransport(healthCheck: Boolean = false) {
        if (!active || disposed) return
        try {
            sendTransportSnapshot(healthCheck)
        } finally {
            // Real Player/UI events publish immediately and move a previously
            // slow paused health check back to the live clock cadence.
            main.removeCallbacks(poll)
            transportPollIntervalMs = transportCadence.intervalMs
            if (active && !disposed) main.postDelayed(poll, transportPollIntervalMs)
        }
    }

    private fun sendTransportSnapshot(healthCheck: Boolean, preparation: Boolean = false) {
        if ((!active && !preparation) || !ready || disposed) return
        if (preparation && (!preparationRequested || !canPreparePresentation() ||
                SystemClock.uptimeMillis() >= preparationDeadlineMs)) return
        if (!preparation && refreshAnalysisAuthorityState()) transportCadence.reset()
        val latest = currentPlayerProvider?.invoke()
        if (latest != null && latest !== player) {
            // Service replacement need not change Compose state (paused -> paused).
            // bindPlayer re-enters once; its field now equals the same main-thread
            // controller getter, so the inner call alone publishes the snapshot.
            spectrum?.let { bindPlayer(latest, it) }
            if (preparation) preparePresentation()
            return
        }
        val current = player ?: return
        val item = current.currentMediaItem
        val sampleBeforeNanos = SystemClock.elapsedRealtimeNanos()
        val snapshot = visualSnapshot(current, item)
        val sampleAfterNanos = SystemClock.elapsedRealtimeNanos()
        val sampledAtMs = sampleBeforeNanos / 1_000_000.0 + (sampleAfterNanos - sampleBeforeNanos) / 2_000_000.0
        val sampleUncertaintyMs = (sampleAfterNanos - sampleBeforeNanos) / 2_000_000.0
        lastVisualSnapshotSource = snapshot.source
        lastTimelineItemCount = current.mediaItemCount.coerceAtLeast(0)
        val key = snapshot.mediaKey
        if (preparation) {
            if (key.isBlank() || key != song?.stableKey) return
            applyPositionSettings(snapshot.positionMs, key)
            selectCoverMedia(key)
            holdPresentation()
            preparationFrame = PreparationFrame(current, snapshot, seekRevision,
                presentationInputRevision, width, height)
            preparingPresentation = true
        }
        if (presentationGate.awaiting) {
            // A lazy online queue may announce B while its paused native item is still A.
            // Keep the real transport clock/identity, but never reveal A as B's entry frame.
            val targetKey = song?.stableKey?.takeIf(String::isNotBlank) ?: key
            if (presentationTargetKey != targetKey) {
                presentationTargetKey = targetKey
                presentationGate.expect(presentationEpoch.get(), targetKey)
                dispatch("requestPresentation", presentationEpoch.get().toString())
            }
        }
        val positionMs = snapshot.positionMs
        val sample = TransportSample(item, snapshot, current.isPlaying, current.playWhenReady,
            current.playbackState, current.playbackSuppressionReason,
            current.playerError?.errorCodeName, current.playbackParameters.speed, seekRevision)
        val stablePause = isEmilyTransportSettledPause(
            playing = sample.playing,
            playWhenReady = sample.playWhenReady,
            ready = sample.state == Player.STATE_READY,
            hasError = sample.error != null,
            timelineConfirmed = snapshot.source == EmilyVisualSnapshotSource.TIMELINE,
            mediaKey = key,
            presentedKey = song?.stableKey,
            presentationPending = presentationHeld || presentationGate.awaiting,
        )
        if (!preparation && !transportCadence.shouldPublish(sample, stablePause, healthCheck, seedPending)) {
            transportHealthChecksSkipped++
            return
        }
        // In particular on seek, Compose's sampled position may still be the old
        // cue. Publish this exact clock's row geometry before JS preview/transport.
        if (!preparation) applyPositionSettings(positionMs, key)
        selectCoverMedia(key)
        val configuration = item?.localConfiguration
        val uri = configuration?.uri
        val identity = "$key\n${uri.orEmptyString()}"
        val represented = analysisSongSnapshot?.takeIf { it.song === song && it.song.stableKey == key }?.representation.orEmpty()
        // A new grant can change eligibility even if the track key and URI stay identical.
        val canAnalyze = uri != null && emilyAllowsFileAnalysis(
            key, configuration.drmConfiguration != null, configuration.tag, song,
        ) && when (uri.scheme) {
            "content", "file", "http", "https" -> true
            else -> false
        }
        if (!preparation && (identity != mediaIdentity || represented != analysisRepresentation ||
                canAnalyze != (mediaSource != null))) {
            val sourceChanged = identity != mediaIdentity
            mediaIdentity = identity
            analysisRepresentation = represented
            if (sourceChanged) generation++
            val analysis = analysisEpoch.incrementAndGet()
            cancelMediaReads()
            // Only the currently loaded native media item can become a read-only source.
            // DRM and external-player sources continue to use genuine live PCM only.
            mediaSource = if (canAnalyze) MediaResource(generation, key, uri, analysis) else null
            mediaReadSnapshot = MediaReadSnapshot(generation, if (mediaSource == null) "unavailable" else "idle")
        }
        val currentSong = song?.takeIf { it.stableKey == key }
        val transport = JSONObject().apply {
            put("key", key)
            put("mediaKey", key)
            put("generation", generation)
            put("analysisEpoch", analysisEpoch.get())
            put("title", item?.mediaMetadata?.title?.toString() ?: currentSong?.title.orEmpty())
            put("positionMs", positionMs)
            put("durationMs", snapshot.durationMs)
            put("playing", current.isPlaying)
            put("playWhenReady", current.playWhenReady)
            put("pwr", current.playWhenReady)
            put("state", current.playbackState)
            put("suppression", current.playbackSuppressionReason)
            put("ended", current.playbackState == Player.STATE_ENDED)
            put("error", current.playerError?.errorCodeName ?: JSONObject.NULL)
            put("playbackSpeed", current.playbackParameters.speed.toDouble())
            put("seekRevision", seekRevision)
            put("sampledAtMs", sampledAtMs)
            put("sampleUncertaintyMs", sampleUncertaintyMs)
            put("transportSequence", ++transportSequence)
            put("seed", seedPending)
            put("mediaUrl", if (preparation) JSONObject.NULL else
                mediaSource?.let { "$ORIGIN/emily/media/${it.generation}?analysis=${it.analysisEpoch}" } ?: JSONObject.NULL)
        }
        if (preparation) {
            dispatch("prepare", JSONObject().apply {
                put("epoch", presentationEpoch.get())
                put("snapshot", transport)
                put("visualPaused", true)
                put("limitMs", (preparationDeadlineMs - SystemClock.uptimeMillis()).coerceAtLeast(0L))
            }.toString())
        } else {
            dispatch("transport", transport.toString())
            transportCadence.didPublish(sample)
            seedPending = false
        }
    }

    private fun Uri?.orEmptyString(): String = this?.toString().orEmpty()

    private fun dispatch(method: String, argument: String? = null) {
        if (disposed || !ready) return
        web.evaluateJavascript("window.EmilyHost&&window.EmilyHost.$method(${argument.orEmpty()})", null)
    }

    private fun normalizeObject(json: String): String? = runCatching { JSONObject(json).toString() }
        .onFailure { reportError("Emily 收到无效的显示参数") }.getOrNull()

    private fun reportError(message: String) {
        val epoch = uiEpoch.get()
        main.post {
            if (!disposed && epoch == uiEpoch.get()) {
                reusable = false
                onError(message)
            }
        }
    }

    /** Safe process-local history, including a previous Emily view's error after recovery. */
    fun visualDiagnostics(): String = synchronized(diagnosticLock) {
        JSONArray().apply { visualDiagnosticRing.forEach { put(JSONObject(it)) } }.toString()
    }

    private fun nativeVisualDiagnostic(kind: String, name: String, phase: String): JSONObject = JSONObject().apply {
        put("timeMs", SystemClock.elapsedRealtime())
        put("kind", kind)
        put("name", name)
        put("phase", phase)
        put("module", "webview")
        put("generation", generation)
        put("active", active)
        put("disposed", disposed)
        put("outcome", if (disposed) "canceled" else "observed")
    }

    private fun recordJavascriptError(message: String): Boolean {
        // Legacy strings deliberately retain no content. Only named, typed fields
        // from the structured host contract are copied; unknown keys are ignored.
        val input = if (message.length <= 4_096) runCatching { JSONObject(message) }.getOrNull() else null
        val name = input?.optString("name")?.takeIf { diagnosticName.matches(it) } ?: "unclassified"
        val phase = input?.optString("phase")?.takeIf { diagnosticPhase.matches(it) } ?: "unknown"
        val reportedGeneration = input?.takeIf { it.has("generation") && !it.isNull("generation") }
            ?.optLong("generation", -1L)?.takeIf { it >= 0L }
        val reportedDisposed = input?.optBoolean("disposed", false) == true
        val expectedCancel = input?.optBoolean("expectedCancel", false) == true
        val reportedInactive = input?.has("active") == true && !input.optBoolean("active", true)
        // document.hidden can precede native onPause. Only an explicitly expected
        // AbortError from that inactive/disposed JS context is a cancellation.
        val expectedHiddenAbort = name == "AbortError" && expectedCancel && (reportedInactive || reportedDisposed)
        val canceled = disposed || reportedDisposed ||
            reportedGeneration != null && reportedGeneration != generation || !active && name == "AbortError" ||
            expectedHiddenAbort
        val record = nativeVisualDiagnostic("javascript", name, phase).apply {
            put("module", safeDiagnosticModule(input?.optString("module").orEmpty()))
            put("outcome", if (canceled) "canceled" else "failed")
            input?.let {
                if (it.has("line")) put("line", it.optInt("line", 0).coerceIn(0, 10_000_000))
                if (it.has("column")) put("column", it.optInt("column", 0).coerceIn(0, 10_000_000))
                if (it.has("contextLost")) put("contextLost", it.optBoolean("contextLost", false))
                if (it.has("active")) put("reportedActive", it.optBoolean("active", false))
                if (it.has("disposed")) put("reportedDisposed", reportedDisposed)
                if (it.has("expectedCancel")) put("expectedCancel", expectedCancel)
            }
            reportedGeneration?.let { put("reportedGeneration", it) }
        }
        appendVisualDiagnostic(record)
        return !canceled
    }

    private inner class Bridge {
        @JavascriptInterface fun benchmarkSetLayerPolicy(mode: String): Long {
            if (BuildConfig.BUILD_TYPE != "benchmark" || mode !in setOf("hardware", "none")) return -1L
            val serial = benchmarkRequestSerial.incrementAndGet()
            val epoch = uiEpoch.get()
            main.post {
                if (disposed || !active || !ready || epoch != uiEpoch.get() || presentationHeld) {
                    publishBenchmarkSnapshot(serial, "rejected-inactive-or-stale")
                } else {
                    benchmarkRequestedMode = mode
                    val type = if (mode == "none") View.LAYER_TYPE_NONE else View.LAYER_TYPE_HARDWARE
                    if (web.layerType != type) web.setLayerType(type, null)
                    benchmarkModeSerial.incrementAndGet()
                    benchmarkAppliedSerial = serial
                    publishBenchmarkSnapshot(serial, "applied")
                }
            }
            return serial
        }

        @JavascriptInterface fun benchmarkSetDiagnostics(enabled: Boolean, reset: Boolean): Long {
            if (BuildConfig.BUILD_TYPE != "benchmark") return -1L
            val serial = benchmarkRequestSerial.incrementAndGet()
            main.post {
                if (reset) {
                    RenderPipelineDiagnostics.reset()
                    StagePipelineDiagnostics.reset()
                }
                RenderPipelineDiagnostics.configure(enabled)
                StagePipelineDiagnostics.configure(enabled)
                publishBenchmarkSnapshot(serial, "diagnostics-configured")
            }
            return serial
        }

        @JavascriptInterface fun benchmarkRequestSnapshot(): Long {
            if (BuildConfig.BUILD_TYPE != "benchmark") return -1L
            val serial = benchmarkRequestSerial.incrementAndGet()
            main.post { publishBenchmarkSnapshot(serial, "snapshot") }
            return serial
        }

        @JavascriptInterface fun benchmarkSnapshot(): String =
            if (BuildConfig.BUILD_TYPE == "benchmark") benchmarkSnapshotJson else "{\"supported\":false}"

        @JavascriptInterface fun ownsParkedDrawingBuffer(ticket: String?): Boolean =
            ticket != null && parkedDrawingBufferTicket.get() == ticket

        @JavascriptInterface fun onReady() {
            val epoch = uiEpoch.get()
            main.post {
                if (disposed || ready) return@post
                ready = true
                seedPending = true
                DisplayRefreshRateRuntime.addListener(refreshRateListener)
                dispatch("setTargetFps", emilyTargetFpsFor(DisplayRefreshRateRuntime.mode).toString())
                dispatch("subscribeState", (this@EmilySceneView.onState != null).toString())
                dispatch("settings", settingsJson)
                dispatch("lyrics", lyricsJson ?: "null")
                sendTransport()
                dispatch("cover", coverPayload())
                if (active) dispatch("resume", presentationEpoch.get().toString())
                else if (preparationRequested && canPreparePresentation()) preparePresentation()
                else {
                    dispatch("suspend")
                    // A cold prewarm has never been active, so deactivate() has
                    // no active loop to pause. Finish loading in a parked state.
                    web.onPause()
                }
                if (epoch == uiEpoch.get()) this@EmilySceneView.onReady()
            }
        }

        @JavascriptInterface fun onState(json: String) {
            if (this@EmilySceneView.onState == null || json.length > 65_536) return
            val epoch = uiEpoch.get()
            main.post { if (!disposed && epoch == uiEpoch.get()) this@EmilySceneView.onState?.invoke(json) }
        }

        @JavascriptInterface fun onPresentationReady(mediaKey: String, presentationId: Long) {
            if (mediaKey.length > 512) return
            val epoch = uiEpoch.get()
            main.post {
                if (!disposed && (active || preparingPresentation) && epoch == uiEpoch.get() && presentationId == presentationEpoch.get() &&
                    mediaKey == player?.let { visualSnapshot(it).mediaKey }) {
                    val preparingFrame = preparationFrame.takeIf { !active && preparingPresentation }
                    if (preparingFrame != null && (!canPreparePresentation() || !preparationFrameIsCurrent(preparingFrame)))
                        return@post
                    if (presentationGate.awaiting) {
                        val ticket = presentationGate.rendered(presentationId, mediaKey) ?: return@post
                        web.postVisualStateCallback(ticket.id, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                if (disposed || (!active && !preparingPresentation) || !isAttachedToWindow || epoch != uiEpoch.get() ||
                                    presentationId != presentationEpoch.get()) return
                                if (preparingFrame != null && (!canPreparePresentation() ||
                                        !preparationFrameIsCurrent(preparingFrame))) return
                                val currentKey = player?.let { visualSnapshot(it).mediaKey }.orEmpty()
                                if (!presentationGate.complete(ticket, presentationId, currentKey)) return
                                presentationHeld = false
                                web.alpha = 1f
                                web.invalidate()
                                presentedMediaKey = mediaKey
                                presentedFrame = currentFrameIdentity()
                                if (active) displayedCanvasInLease = true
                                entryPresentedMs = (SystemClock.uptimeMillis() - entryStartedAt).coerceAtLeast(0L)
                                if (preparingFrame != null) {
                                    preparedFrame = preparingFrame
                                    preparingPresentation = false
                                    dispatch("suspend")
                                    // Keep the attached WebView able to draw the acknowledged canvas.
                                    // JS has stopped its work; the bounded deadline still parks it.
                                }
                                this@EmilySceneView.onPresentationReady(mediaKey)
                            }
                        })
                        return@post
                    }
                    presentedMediaKey = mediaKey
                    presentedFrame = currentFrameIdentity()
                    if (active) displayedCanvasInLease = true
                    entryPresentedMs = (SystemClock.uptimeMillis() - entryStartedAt).coerceAtLeast(0L)
                    this@EmilySceneView.onPresentationReady(mediaKey)
                }
            }
        }

        @JavascriptInterface fun lifecycleState(): String = JSONObject().apply {
            put("ready", ready); put("active", active); put("disposed", disposed)
            put("entries", entryCount); put("observingPlayer", listening); put("pcmReader", pcm != null)
            put("entryPresentedMs", entryPresentedMs); put("uiEpoch", uiEpoch.get())
            put("presentationHeld", presentationHeld)
            put("presentationEpoch", presentationEpoch.get())
            put("visualSnapshotSource", lastVisualSnapshotSource.name)
            put("timelineItemCount", lastTimelineItemCount)
            put("transportSequence", transportSequence)
            put("transportPollIntervalMs", transportPollIntervalMs)
            put("transportHealthChecksSkipped", transportHealthChecksSkipped)
        }.toString()

        @JavascriptInterface fun onError(message: String) {
            val epoch = uiEpoch.get()
            main.post {
                // Evaluate lifecycle when delivered, so an old disposed WebView's
                // queued callback is recorded as canceled and cannot restart a new one.
                if (recordJavascriptError(message) && !disposed && epoch == uiEpoch.get()) {
                    reusable = false
                    this@EmilySceneView.onError("沉浸效果暂时不可用，请重新进入")
                }
            }
        }

        @JavascriptInterface fun drainPcm(): String = if (active && !disposed && !pcmChannel.state().selected) {
            textPcmDrains.incrementAndGet()
            pcm?.drainJson(49_152) ?: EMPTY_PCM
        } else { if (pcmChannel.state().selected) textPcmBlocked.incrementAndGet(); EMPTY_PCM }

        /** Called only when binary negotiation/transport fails; serializes the two drain paths. */
        @JavascriptInterface fun useTextPcm() {
            pcmChannel.disable()
            pcm?.awaitDrain()
        }

        /** Source-free counters for a scoped Main check, never playback/account data. */
        @JavascriptInterface fun pcmWireState(): String = JSONObject().apply {
            val channel = pcmChannel.state()
            put("available", binaryPcmAvailable);put("selected", channel.selected)
            put("disabled", channel.disabled);put("inFlight", pcmRequestInFlight.get())
            put("requests", binaryPcmRequests.get());put("replies", binaryPcmReplies.get())
            put("bytes", binaryPcmBytes.get());put("errors", binaryPcmErrors.get())
            put("textDrains", textPcmDrains.get());put("textBlocked", textPcmBlocked.get())
        }.toString()

        /** Clock mapping only: no player access on the JavascriptInterface thread. */
        @JavascriptInterface fun monotonicMs(): Double = SystemClock.elapsedRealtimeNanos() / 1_000_000.0

        /** Read-only diagnostics; never returns a source URL, headers, token or response body. */
        @JavascriptInterface fun mediaReadState(): String = mediaReadStateJson()

        @JavascriptInterface fun visualDiagnostics(): String = this@EmilySceneView.visualDiagnostics()
    }

    private fun mediaReadStateJson(): String {
        val snapshot = mediaReadSnapshot
        return JSONObject().apply {
            put("generation", snapshot.generation)
            put("phase", snapshot.phase)
            put("httpStatus", snapshot.httpStatus ?: JSONObject.NULL)
            put("contentLength", snapshot.contentLength ?: JSONObject.NULL)
            put("errorClass", snapshot.errorClass ?: JSONObject.NULL)
            put("analysisPolicy", snapshot.analysisPolicy ?: JSONObject.NULL)
            put("analysisEpoch", analysisEpoch.get())
            put("analysisCache", JSONObject(if (analysisStoreDelegate.isInitialized()) analysisStoreDelegate.value.state() else emptyMap<String, Long>()))
        }.toString()
    }

    private fun recordMediaRead(snapshot: MediaReadSnapshot) {
        // A canceled old request cannot overwrite a newer source's diagnostic state.
        if (mediaSource?.generation == snapshot.generation) mediaReadSnapshot = snapshot
    }

    private fun recordMediaPhase(generation: Long, phase: String, error: Exception? = null) {
        val old = mediaReadSnapshot
        if (old.generation == generation) recordMediaRead(old.copy(
            phase = phase, errorClass = error?.javaClass?.simpleName))
    }

    private fun resource(request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        if (disposed || uri.scheme != "https" || uri.host != "appassets.androidplatform.net" ||
            uri.port !in listOf(-1, 443) || request.method != "GET") return empty(403, "Forbidden")
        val path = uri.path ?: return empty(404, "Not Found")
        if (!path.startsWith("/emily/") || path.contains('\\') || path.contains('\u0000') ||
            path.split('/').any { it == "." || it == ".." }) return empty(403, "Forbidden")
        return try {
            when {
                path.startsWith("/emily/media/") -> {
                    val wanted = path.removePrefix("/emily/media/").toLongOrNull()
                    val source = mediaSource?.takeIf { active && it.generation == wanted &&
                        (uri.getQueryParameter("analysis")?.toLongOrNull() ?: it.analysisEpoch) == it.analysisEpoch }
                        ?: return empty(410, "Gone")
                    media(source, uri.getQueryParameter("full") == "1")
                }
                path.startsWith("/emily/verified/") -> {
                    val source = mediaSource?.takeIf(::analysisCurrent) ?: return empty(410, "Gone")
                    val key = analysisKey(source) ?: return empty(410, "Gone")
                    if (!analysisStoreDelegate.isInitialized()) return empty(410, "Gone")
                    if (uri.getQueryParameter("release") == "1") {
                        analysisStoreDelegate.value.release(path.removePrefix("/emily/verified/"), source.analysisEpoch)
                        return response("application/octet-stream", ByteArrayInputStream(ByteArray(0)), 0)
                    }
                    val opened = analysisStoreDelegate.value.open(path.removePrefix("/emily/verified/"), source.analysisEpoch)
                        ?: return empty(410, "Gone")
                    if (opened.second.key != key || !analysisCurrent(source) || analysisKey(source) != key) {
                        opened.first.close(); return empty(410, "Gone")
                    }
                    val input = tracked(opened.first, MAX_MEDIA_BYTES, source.generation) { }
                    recordMediaPhase(source.generation, "verified-file")
                    response(opened.second.mime, input, opened.second.bytes)
                }
                path.startsWith("/emily/cover/") -> {
                    val wanted = path.removePrefix("/emily/cover/").removeSuffix(".png").toLongOrNull()
                    val cover = publishedCover?.takeIf { it.revision == wanted && it.key == coverMediaKey }
                        ?: return empty(410, "Gone")
                    response("image/png", ByteArrayInputStream(cover.bytes), cover.bytes.size.toLong())
                }
                else -> {
                    val asset = path.removePrefix("/")
                    response(assetMime(asset), context.assets.open(asset), null, text = true)
                }
            }
        } catch (error: Exception) {
            if (path.startsWith("/emily/media/")) path.removePrefix("/emily/media/")
                .toLongOrNull()?.let { recordMediaPhase(it, "failed", error) }
            empty(404, "Not Found")
        }
    }

    private fun media(source: MediaResource, forceFull: Boolean = false): WebResourceResponse {
        recordMediaRead(MediaReadSnapshot(source.generation, "requesting"))
        if (source.uri.scheme in setOf("http", "https")) {
            val readEpoch = analysisReadEpoch.get()
            val key = analysisKey(source)
            val owner = currentAnalysisAuthority()
            val ownerSong = song
            fun current(): Boolean = analysisCurrent(source) && analysisReadEpoch.get() == readEpoch && (key == null ||
                currentAnalysisAuthority() == owner && song === ownerSong)
            val gateway = VerifiedAnalysisMediaGateway(httpClient, analysisStoreDelegate.value, { calls += it }, { calls -= it })
            return when (val reply = gateway.read(source.uri.toString(), key, source.analysisEpoch, forceFull, ::current)) {
                is VerifiedAnalysisMediaGateway.Result.Proof -> {
                    if (!current()) return empty(410, "Gone")
                    recordMediaRead(MediaReadSnapshot(source.generation, "verified-304-proof", 304, reply.value.bytes))
                    val json = JSONObject().apply {
                        put("version", 1); put("generation", source.generation); put("analysisEpoch", source.analysisEpoch)
                        put("digest", reply.value.digest); put("bytes", reply.value.bytes)
                        put("url", "$ORIGIN/emily/verified/${reply.value.ticket}")
                    }.toString().toByteArray()
                    response("application/vnd.song.analysis-proof+json", ByteArrayInputStream(json), json.size.toLong())
                }
                is VerifiedAnalysisMediaGateway.Result.Binary -> {
                    val input = tracked(reply.input, MAX_MEDIA_BYTES, source.generation) { }
                    if (!current()) { input.close(); return empty(410, "Gone") }
                    recordMediaRead(MediaReadSnapshot(source.generation,
                        if (key == null) "streaming-unverified-scope" else "streaming-full-identity", reply.status, reply.bytes,
                        analysisPolicy = reply.policy))
                    response(reply.mime, input, reply.bytes)
                }
            }
        }
        val descriptor = context.contentResolver.openAssetFileDescriptor(source.uri, "r")
            ?: run {
                recordMediaPhase(source.generation, "unavailable")
                return empty(404, "Not Found")
            }
        val size = descriptor.length.takeIf { it >= 0L }
        if (size != null && size > MAX_MEDIA_BYTES || !active || mediaSource !== source) {
            recordMediaRead(MediaReadSnapshot(source.generation,
                if (size != null && size > MAX_MEDIA_BYTES) "rejected-size-limit" else "canceled",
                contentLength = size))
            descriptor.close()
            return empty(413, "Too Large")
        }
        recordMediaRead(MediaReadSnapshot(source.generation, "streaming", contentLength = size))
        val input = try { tracked(descriptor.createInputStream(), MAX_MEDIA_BYTES, source.generation) { descriptor.close() } }
        catch (error: Exception) { descriptor.close(); throw error }
        if (!active || mediaSource !== source) { input.close(); return empty(410, "Gone") }
        val mime = context.contentResolver.getType(source.uri) ?: "application/octet-stream"
        return response(mime, input, size)
    }

    private fun tracked(input: InputStream, limit: Long, generation: Long, afterClose: () -> Unit): InputStream {
        val bounded = object : FilterInputStream(input) {
            private var count = 0L
            private var closed = false
            override fun read(): Int {
                try {
                    if (count >= limit) throw IOException("Visual media limit")
                    return super.read().also {
                        if (it >= 0) count++ else recordMediaPhase(generation, "complete")
                    }
                } catch (error: IOException) { recordMediaPhase(generation, "stream-error", error); throw error }
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                try {
                    if (count >= limit) throw IOException("Visual media limit")
                    return `in`.read(buffer, offset, minOf(length.toLong(), limit - count).toInt())
                        .also {
                            if (it > 0) count += it else if (it < 0) recordMediaPhase(generation, "complete")
                        }
                } catch (error: IOException) { recordMediaPhase(generation, "stream-error", error); throw error }
            }
            override fun skip(length: Long): Long = `in`.skip(minOf(length, limit - count))
                .also { count += it }
            override fun close() {
                if (closed) return
                closed = true
                streams -= this
                try { super.close() } finally { afterClose() }
            }
        }
        streams += bounded
        return bounded
    }

    private fun cancelMediaReads() {
        analysisReadEpoch.incrementAndGet()
        if (calls.isNotEmpty() || streams.isNotEmpty()) mediaSource?.let {
            recordMediaPhase(it.generation, "canceled")
        }
        val canceling = calls.toList()
        canceling.forEach { calls.remove(it); it.cancel() }
        val closing = streams.toList()
        closing.forEach { streams.remove(it) }
        if (closing.isNotEmpty()) {
            val close = Runnable { closing.forEach { runCatching { it.close() } } }
            if (!analysisCleanup.isShutdown) analysisCleanup.execute(close)
            else if (Looper.myLooper() != Looper.getMainLooper()) close.run()
            else Thread(close, "SONG-EmilyFinalClose").apply { isDaemon = true; start() }
        }
    }

    private fun headers() = mutableMapOf(
        "Cache-Control" to "no-store",
        "Access-Control-Allow-Origin" to ORIGIN,
        "X-Content-Type-Options" to "nosniff",
        "Accept-Ranges" to "none",
    )

    private fun response(mime: String, input: InputStream, size: Long?, text: Boolean = false): WebResourceResponse {
        val headers = headers()
        size?.let { headers["Content-Length"] = it.toString() }
        // This endpoint is exclusively a beat-map fetch. A full 200 response avoids
        // a second decoder/player and WebView's intercepted media-range offset rules.
        return WebResourceResponse(mime, if (text) "UTF-8" else null, 200, "OK", headers, input)
    }

    private fun empty(code: Int, reason: String) = WebResourceResponse(
        "text/plain", "UTF-8", code, reason, headers(), ByteArrayInputStream(ByteArray(0)))

    private fun assetMime(path: String): String = when (path.substringAfterLast('.').lowercase()) {
        "js", "mjs" -> "application/javascript"
        "json" -> "application/json"
        "html" -> "text/html"
        "css" -> "text/css"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "svg" -> "image/svg+xml"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        else -> "text/plain"
    }
}
