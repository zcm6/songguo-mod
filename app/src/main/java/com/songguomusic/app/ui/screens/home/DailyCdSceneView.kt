package com.songguomusic.app.ui.screens.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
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
import com.songguomusic.app.createRendererWebView
import com.songguomusic.app.util.artworkDisplayIdentity
import com.songguomusic.app.util.loadArtworkBitmap
import coil3.size.Scale
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONStringer
import org.json.JSONTokener
import kotlin.math.ceil
import kotlin.math.min

internal data class DailyCdArtworkInput(
    val key: String,
    val uri: Uri?,
    val fallbackSeed: Long,
    val title: String = "",
    val coverPriority: Int = 0,
)

/** A route-owned drawing surface. Compose retains every gesture and playback action. */
internal class DailyCdSceneView(context: Context, private val ownerKey: String) : FrameLayout(context) {
    var onPresented: (Long) -> Unit = {}
    var onError: (String) -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val imageSlots = Semaphore(2)
    private val spineSlots = Semaphore(2)
    private val textureCache = DailyCdTextureCache(context)
    private val covers = LinkedHashMap<String, Cover>()
    private val spines = LinkedHashMap<String, Spine>()
    private val resources = ConcurrentHashMap<String, ByteArray>()
    private val placeholder = paperPlaceholder()
    private var latestScene: JSONObject? = null
    private class SceneInput(val scene: JSONObject, val artwork: List<DailyCdArtworkInput>) {
        fun matches(otherScene: JSONObject, otherArtwork: List<DailyCdArtworkInput>): Boolean =
            artwork == otherArtwork && jsonObjectsEqual(scene, otherScene)

        fun matches(other: SceneInput?): Boolean =
            other != null && (this === other || matches(other.scene, other.artwork))
    }
    private data class PresentedScene(
        val input: SceneInput,
        val width: Int,
        val height: Int,
        val generation: Long,
        val textureSerial: Long,
        val revision: Long,
    )
    private var sceneInput: SceneInput? = null
    private var presentedScene: PresentedScene? = null
    private var web: WebView? = null
    @Volatile private var generation = 0L
    @Volatile private var artworkEpoch = 0L
    private var catalog: String? = null
    private var revision = 0L
    private var textureSerial = 0L
    private var lastSentRevision = 0L
    private var lastPresentedRevision = 0L
    private var presentedUiEpoch = -1L
    private var posted = false
    private var frameRequested = false
    private var submissionSerial = 0L
    private val inFlightSubmissions = LinkedHashSet<Long>()
    private var submissionTimeout: Runnable? = null
    private var ready = false
    private var resumePending = true
    private var requestedActive = false
    private var running = false
    @Volatile private var disposed = false
    private var recoveries = 0
    private var initializationTimeout: Runnable? = null
    private var updatingCoverQueue = false
    @Volatile private var uiEpoch = 0L

    val canReuse: Boolean get() = !disposed && web != null

    /** Admit a new UI owner only after its own scene has reached the compositor. */
    fun beginUiLease() {
        if (disposed) return
        uiEpoch++
        revision++
        clearSubmissionTimeout()
        web?.alpha = 0f
    }

    /** Pause drawing and detach UI closures while retaining this renderer's bounded caches. */
    fun parkForReuse() {
        if (disposed) return
        requestedActive = false
        uiEpoch++
        revision++
        onPresented = {}
        onError = {}
        pauseScene()
        web?.alpha = 0f
    }

    private class Cover(val identity: String, var requestUri: String?, val token: String, val side: Int) {
        var job: Job? = null
        var bytes: ByteArray? = null
        var extension = "png"
        var textureRevision = 0L
        var kind = "pending"
        var priority = Int.MAX_VALUE
        var needsLoad = requestUri != null
        var attemptedUri: String? = null
        var latestUriRetries = 0
    }

    private class Spine(val title: String, val token: String) {
        var job: Job? = null
        var bytes: ByteArray? = null
        var textureRevision = 0L
        var kind = "pending"
    }

    private val submitFrame = Runnable {
        posted = false
        val target = web
        if (!disposed && running && ready && target != null && (frameRequested || revision != lastSentRevision)) {
            if (inFlightSubmissions.size >= MAX_IN_FLIGHT_SCENES) {
                watchSubmissionBacklog()
                return@Runnable
            }
            clearSubmissionTimeout()
            val payload = scenePayload()
            if (payload != null) {
                val sentRevision = revision
                val expectedGeneration = generation
                val expectedUiEpoch = uiEpoch
                val serial = ++submissionSerial
                lastSentRevision = sentRevision
                frameRequested = false
                inFlightSubmissions.add(serial)
                val displayFrame = !resumePending
                val resume = if (resumePending) "scene.resume();" else ""
                resumePending = false
                target.evaluateJavascript("(function(){var scene=window.SongDailyCD;if(scene){scene.setScene($payload,$displayFrame);$resume}})()") {
                    if (!inFlightSubmissions.remove(serial)) return@evaluateJavascript
                    clearSubmissionTimeout()
                    if (!disposed && running && ready && web === target && generation == expectedGeneration) {
                        if (uiEpoch == expectedUiEpoch) target.postInvalidateOnAnimation()
                        if (frameRequested || revision != lastSentRevision) scheduleFrame()
                    }
                }
            }
        }
    }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setBackgroundColor(Color.TRANSPARENT)
        createWebView()
    }

    fun submitScene(scene: JSONObject, artwork: List<DailyCdArtworkInput>) {
        if (disposed) return
        val previousInput = sceneInput
        if (previousInput != null && previousInput.matches(scene, artwork)) {
            tryPresentRetainedScene()
            return
        }
        val nextInput = SceneInput(scene, artwork.toList())
        updatingCoverQueue = true
        try {
            val incomingCatalog = scene.optString("catalog")
            if (catalog != incomingCatalog) {
                artworkEpoch++
                covers.values.forEach { it.job?.cancel() }
                spines.values.forEach { it.job?.cancel() }
                covers.clear()
                spines.clear()
                resources.clear()
                catalog = incomingCatalog
            }
            latestScene = scene
            val items = scene.optJSONArray("items")
            var widest = scene.optDouble("textureWidthPx", 1.0).takeIf { it.isFinite() } ?: 1.0
            if (items != null) for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val itemWidth = item.optDouble("width", 1.0).takeIf { it.isFinite() } ?: 1.0
                widest = maxOf(widest, itemWidth)
            }
            val side = (ceil(widest.coerceIn(1.0, 512.0) / 128.0) * 128.0).toInt()
            val visibleKeys = HashSet<String>()
            if (items != null) for (index in 0 until items.length()) {
                items.optJSONObject(index)?.optString("key")?.let(visibleKeys::add)
            }
            val preferred = artwork.sortedBy { it.coverPriority }.take(64)
            val needed = preferred.associateBy { it.key }
            covers.values.forEach { it.priority = Int.MAX_VALUE }
            for (input in artwork) {
                if (!scene.optBoolean("displayShelf") && input.key in visibleKeys) {
                    val previousSpine = spines[input.key]
                    if (previousSpine == null || previousSpine.title != input.title) {
                        previousSpine?.job?.cancel()
                        previousSpine?.let { resources.remove(it.token) }
                        val spine = Spine(input.title, opaqueToken("spine\n${input.key}\n${input.title}"))
                        spines[input.key] = spine
                        loadSpine(input.key, spine)
                    }
                }
            }
            for (input in preferred) {
                val requestUri = input.uri?.toString()
                val previous = covers[input.key]
                val identity = if (requestUri != null && previous != null && previous.requestUri == requestUri) {
                    previous.identity
                } else {
                    requestUri?.let(::artworkDisplayIdentity) ?: "paper:${input.fallbackSeed}"
                }
                if (previous == null || previous.identity != identity || previous.side < side) {
                    previous?.job?.cancel()
                    previous?.let { resources.remove(it.token) }
                    val cover = Cover(identity, requestUri,
                        opaqueToken("${input.key}\n$identity\n$side\n${++textureSerial}"), side)
                    cover.priority = input.coverPriority
                    covers[input.key] = cover
                    if (previous?.identity == identity && previous.kind == "artwork") {
                        publishCover(cover, previous.bytes)
                        cover.needsLoad = requestUri != null
                    }
                    if (input.uri == null) publishCover(cover, null)
                } else {
                    // Equivalent public-CDN URLs keep their current pixels and in-flight request.
                    if (previous.requestUri != requestUri) {
                        previous.requestUri = requestUri
                        if (previous.kind == "fallback" && requestUri != previous.attemptedUri) {
                            previous.needsLoad = requestUri != null
                            previous.latestUriRetries = 0
                        }
                    }
                    previous.priority = input.coverPriority
                }
            }
            // Keep completed and in-flight catalog covers when the visible rack window moves.
            val removable = covers.keys.filter { it !in needed }
            for (key in removable) {
                if (covers.size > 64) {
                    covers.remove(key)?.let { old -> old.job?.cancel(); resources.remove(old.token) }
                }
            }
            for (key in spines.keys.filter { it !in visibleKeys }) {
                if (spines[key]?.bytes == null || spines.size > 32) {
                    spines.remove(key)?.let { old -> old.job?.cancel(); resources.remove(old.token) }
                }
            }
        } finally {
            updatingCoverQueue = false
        }
        scheduleCovers()
        sceneInput = nextInput
        revision++
        requestFrame()
    }

    fun setActive(active: Boolean) {
        if (disposed || requestedActive == active) return
        requestedActive = active
        updateActivity()
    }

    fun pick(x: Float, y: Float, onPicked: (String?) -> Unit) {
        val target = web
        if (disposed || !ready || !running || target == null || !x.isFinite() || !y.isFinite()) {
            onPicked(null)
            return
        }
        val expectedGeneration = generation
        val expectedArtworkEpoch = artworkEpoch
        val expectedUiEpoch = uiEpoch
        target.evaluateJavascript("window.SongDailyCD?window.SongDailyCD.pick($x,$y):null") { value ->
            if (!disposed && generation == expectedGeneration && artworkEpoch == expectedArtworkEpoch && uiEpoch == expectedUiEpoch) {
                val key = runCatching { JSONTokener(value).nextValue() as? String }.getOrNull()
                onPicked(key)
            }
        }
    }

    /** Snapshot comes from the last actual GL draw, including bound texture identity. */
    fun snapshot(onSnapshot: (String) -> Unit) {
        val target = web
        if (disposed || !ready || target == null) { onSnapshot("{}"); return }
        val expectedGeneration = generation
        val expectedArtworkEpoch = artworkEpoch
        val expectedUiEpoch = uiEpoch
        target.evaluateJavascript("window.SongDailyCD?JSON.stringify(window.SongDailyCD.snapshot()):'{}'") { value ->
            if (!disposed && generation == expectedGeneration && artworkEpoch == expectedArtworkEpoch && uiEpoch == expectedUiEpoch) {
                onSnapshot(runCatching { JSONTokener(value).nextValue() as? String }.getOrNull() ?: "{}")
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateActivity()
    }

    override fun onDetachedFromWindow() {
        invalidateRetainedPresentation()
        pauseScene()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) invalidateRetainedPresentation()
        updateActivity()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (!isShown) invalidateRetainedPresentation()
        updateActivity()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        invalidateRetainedPresentation()
        requestFrame()
    }

    fun release() {
        if (disposed) return
        parkForReuse()
        web?.evaluateJavascript("window.SongDailyCD&&window.SongDailyCD.dispose()", null)
        disposed = true
        work.cancel()
        covers.clear()
        spines.clear()
        resources.clear()
        destroyWebView()
        latestScene = null
        sceneInput = null
    }

    private fun scheduleCovers() {
        if (disposed || updatingCoverQueue) return
        updatingCoverQueue = true
        try {
            repeat(2) {
                val next = covers.entries.filter { it.value.needsLoad && it.value.job == null }
                    .minByOrNull { it.value.priority } ?: return
                val active = covers.values.filter { it.job?.isActive == true }
                if (active.size >= 2) {
                    val worst = active.maxBy { it.priority }
                    val urgentSelection = next.value.priority <= 1 && worst.priority > next.value.priority
                    val nearbyBeforeBackground = next.value.priority <= 8 && worst.priority >= 100
                    if (!urgentSelection && !nearbyBeforeBackground) return
                    worst.job?.cancel()
                    worst.job = null
                }
                loadCover(next.key, next.value)
            }
        } finally {
            updatingCoverQueue = false
        }
    }

    private fun loadCover(key: String, cover: Cover) {
        val requestUri = cover.requestUri ?: return
        cover.attemptedUri = requestUri
        cover.job = work.launch {
            val loadingJob = currentCoroutineContext().job
            try {
                val bytes = try {
                    imageSlots.withPermit {
                        withContext(Dispatchers.IO) {
                            val uri = Uri.parse(requestUri)
                            val cacheKey = if (uri.scheme == "https" || uri.scheme == "http")
                                "cover-$COVER_EXTENSION\n$ownerKey\n${cover.side}\n$requestUri" else null
                            cacheKey?.let(textureCache::read)?.let { return@withContext it }
                            var sourceCached = false
                            val bitmap = loadArtworkBitmap(context.applicationContext, uri, cover.side, scale = Scale.FILL,
                                onDiskCached = { sourceCached = true })
                                ?: return@withContext null
                            val pixels = try {
                                // Crop actual pixels to the square booklet without stretching them.
                                val side = min(bitmap.width, bitmap.height)
                                val square = if (bitmap.width == side && bitmap.height == side) bitmap
                                else Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2,
                                    (bitmap.height - side) / 2, side, side)
                                try {
                                    ByteArrayOutputStream().use { output ->
                                        if (square.compress(COVER_COMPRESS_FORMAT, COVER_COMPRESS_QUALITY, output)) {
                                            output.toByteArray()
                                        } else null
                                    }
                                } finally { if (square !== bitmap) square.recycle() }
                            } finally { bitmap.recycle() }
                            // Persist only artwork that the original request already admitted to disk.
                            if (sourceCached && cacheKey != null && pixels != null) textureCache.write(cacheKey, pixels)
                            pixels
                        }
                    }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { null }
                if (!disposed && covers[key] === cover && cover.job === loadingJob) {
                    if (bytes == null && cover.requestUri != requestUri && cover.latestUriRetries < 1) {
                        cover.latestUriRetries++
                    } else {
                        cover.needsLoad = false
                        publishCover(cover, bytes)
                        revision++
                        requestFrame()
                    }
                }
            } finally {
                if (cover.job === loadingJob) cover.job = null
                scheduleCovers()
            }
        }
    }

    private fun publishCover(cover: Cover, bytes: ByteArray?) {
        val pixels = bytes ?: placeholder
        cover.bytes = pixels
        cover.extension = if (bytes != null) COVER_EXTENSION else "png"
        cover.kind = if (bytes != null) "artwork" else "fallback"
        cover.textureRevision = ++textureSerial
        resources[cover.token] = pixels
    }

    private fun loadSpine(key: String, spine: Spine) {
        spine.job = work.launch {
            val bytes = try {
                spineSlots.withPermit {
                    withContext(Dispatchers.IO) {
                        val locales = context.resources.configuration.locales.toLanguageTags()
                        val cacheKey = "spine\n$ownerKey\n$locales\n${spine.title}"
                        textureCache.read(cacheKey) ?: withContext(Dispatchers.Default) {
                            renderSpine(spine.title)
                        }?.also { textureCache.write(cacheKey, it) }
                    }
                }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
            if (!disposed && spines[key] === spine) {
                val pixels = bytes ?: placeholder
                spine.bytes = pixels
                spine.kind = if (bytes != null) "song-title" else "fallback"
                spine.textureRevision = ++textureSerial
                resources[spine.token] = pixels
                revision++
                requestFrame()
            }
        }
    }

    private fun renderSpine(title: String): ByteArray? {
        val bitmap = Bitmap.createBitmap(64, 1024, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(0xFFE8E5DE.toInt())
            val canvas = Canvas(bitmap)
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF26241F.toInt()
                textSize = 48f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            // These are navigational song labels printed along the actual narrow inlay.
            val text = TextUtils.ellipsize(title.replace('\n', ' ').replace('\r', ' '),
                paint, 924f, TextUtils.TruncateAt.END).toString()
            val baseline = 32f - (paint.fontMetrics.ascent + paint.fontMetrics.descent) * 0.5f
            canvas.translate(64f, 0f)
            canvas.rotate(90f)
            canvas.drawText(text, 50f, baseline, paint)
            ByteArrayOutputStream().use { output ->
                if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) output.toByteArray() else null
            }
        } finally { bitmap.recycle() }
    }

    private fun scenePayload(): String? {
        val source = latestScene ?: return null
        if (width <= 0 || height <= 0) return null
        val items = source.optJSONArray("items") ?: return null
        val stringer = JSONStringer()
        stringer.`object`()
        val rootKeys = source.keys()
        while (rootKeys.hasNext()) {
            val key = rootKeys.next()
            if (key !in PAYLOAD_ROOT_KEYS) {
                stringer.key(key)
                writeJsonValue(stringer, source.opt(key))
            }
        }
        stringer.key("width").value(width)
        stringer.key("height").value(height)
        stringer.key("revision").value(revision)
        stringer.key("items").array()
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index)
            if (item == null) {
                writeJsonValue(stringer, items.opt(index))
                continue
            }
            stringer.`object`()
            val itemKeys = item.keys()
            while (itemKeys.hasNext()) {
                val key = itemKeys.next()
                if (key !in PAYLOAD_ITEM_KEYS) {
                    stringer.key(key)
                    writeJsonValue(stringer, item.opt(key))
                }
            }
            val itemKey = item.optString("key")
            writeCoverTexture(stringer, itemKey)
            val spine = spines[itemKey]
            stringer.key("spineUrl").value(
                if (spine?.bytes != null) "$ORIGIN/daily_cd/spine/$generation-$artworkEpoch/${spine.token}.png"
                else "$ORIGIN/daily_cd/placeholder.png"
            )
            stringer.key("spineKey").value(spine?.token ?: "paper")
            stringer.key("spineTextureKey").value(itemKey)
            stringer.key("spineRevision").value(spine?.textureRevision ?: 0L)
            stringer.key("spineReady").value(spine?.bytes != null)
            stringer.key("spineKind").value(spine?.kind ?: "pending")
            stringer.key("spineTitle").value(spine?.title ?: "")
            stringer.endObject()
        }
        stringer.endArray()
        stringer.key("artworkTextures").array()
        for ((key, cover) in covers.entries.filter { it.value.priority <= 8 }.sortedBy { it.value.priority }) {
            stringer.`object`()
            stringer.key("key").value(key)
            stringer.key("priority").value(cover.priority)
            writeCoverTexture(stringer, key)
            stringer.endObject()
        }
        stringer.endArray()
        stringer.endObject()
        return stringer.toString()
    }

    private fun writeCoverTexture(stringer: JSONStringer, key: String) {
        val cover = covers[key]
        val loaded = cover?.bytes != null
        stringer.key("coverUrl").value(
            if (loaded) "$ORIGIN/daily_cd/cover/$generation-$artworkEpoch/${cover.token}.${cover.extension}"
            else "$ORIGIN/daily_cd/placeholder.png"
        )
        stringer.key("coverKey").value(cover?.token ?: "paper")
        stringer.key("textureKey").value(key)
        stringer.key("textureRevision").value(cover?.textureRevision ?: 0L)
        stringer.key("textureReady").value(loaded)
        stringer.key("textureKind").value(cover?.kind ?: "pending")
    }

    private fun requestFrame() {
        if (disposed || !running || !ready) return
        frameRequested = true
        scheduleFrame()
    }

    private fun scheduleFrame() {
        if (disposed || !running || !ready || posted) return
        posted = true
        postOnAnimation(submitFrame)
    }

    private fun watchSubmissionBacklog() {
        if (submissionTimeout != null) return
        val expectedGeneration = generation
        val expectedUiEpoch = uiEpoch
        val oldestSubmission = inFlightSubmissions.firstOrNull() ?: return
        submissionTimeout = Runnable {
            submissionTimeout = null
            if (!disposed && running && ready && generation == expectedGeneration && uiEpoch == expectedUiEpoch &&
                frameRequested && inFlightSubmissions.size >= MAX_IN_FLIGHT_SCENES &&
                inFlightSubmissions.firstOrNull() == oldestSubmission) {
                fail("submission_timeout", expectedGeneration)
            }
        }.also { main.postDelayed(it, SUBMISSION_TIMEOUT_MS) }
    }

    private fun clearSubmissionTimeout() {
        submissionTimeout?.let(main::removeCallbacks)
        submissionTimeout = null
    }

    private fun updateActivity() {
        if (disposed) return
        val shouldRun = requestedActive && isAttachedToWindow && windowVisibility == View.VISIBLE && isShown
        if (!shouldRun) { pauseScene(); return }
        if (!running) {
            running = true
            resumePending = true
            web?.onResume()
        }
        tryPresentRetainedScene()
        watchInitialization()
        requestFrame()
    }

    private fun invalidateRetainedPresentation() {
        presentedScene = null
        presentedUiEpoch = -1L
        uiEpoch++
        revision++
        web?.alpha = 0f
    }

    private fun tryPresentRetainedScene() {
        if (disposed || !running || !ready || presentedUiEpoch == uiEpoch ||
            !isAttachedToWindow || windowVisibility != View.VISIBLE || !isShown) return
        val target = web ?: return
        val previous = presentedScene ?: return
        if (!sceneMatchesPresentation(previous) || previous.revision != lastPresentedRevision ||
            lastSentRevision != lastPresentedRevision ||
            inFlightSubmissions.isNotEmpty()) return
        presentedUiEpoch = uiEpoch
        target.alpha = 1f
        onPresented.invoke(lastPresentedRevision)
    }

    private fun sceneMatchesPresentation(previous: PresentedScene): Boolean =
        previous.input.matches(sceneInput) && previous.width == width && previous.height == height &&
            previous.generation == generation && previous.textureSerial == textureSerial

    private fun rememberPresentedScene(paintedRevision: Long) {
        if (!isAttachedToWindow || windowVisibility != View.VISIBLE || !isShown) return
        val input = sceneInput ?: return
        presentedScene = PresentedScene(input, width, height, generation, textureSerial, paintedRevision)
    }

    private fun pauseScene() {
        removeCallbacks(submitFrame)
        posted = false
        frameRequested = false
        clearSubmissionTimeout()
        running = false
        resumePending = true
        initializationTimeout?.let(main::removeCallbacks)
        initializationTimeout = null
        if (ready) {
            web?.evaluateJavascript("window.SongDailyCD&&window.SongDailyCD.pause()", null)
            web?.onPause()
        }
    }

    private fun createWebView() {
        if (disposed) return
        val expectedGeneration = ++generation
        val view = createRendererWebView(context)
        web = view
        ready = false
        resumePending = true
        inFlightSubmissions.clear()
        clearSubmissionTimeout()
        lastSentRevision = 0L
        lastPresentedRevision = 0L
        presentedUiEpoch = -1L
        view.alpha = 0f
        view.setBackgroundColor(Color.TRANSPARENT)
        view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        view.isFocusable = false
        view.isFocusableInTouchMode = false
        view.isHorizontalScrollBarEnabled = false
        view.isVerticalScrollBarEnabled = false
        view.overScrollMode = View.OVER_SCROLL_NEVER
        view.settings.apply {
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
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        view.addJavascriptInterface(Bridge(expectedGeneration), "SongDailyCdHost")
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.toString() != INDEX_URL

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                resource(request, expectedGeneration)

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail("page_load", expectedGeneration)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail("render_process", expectedGeneration)
                return true
            }
        }
        view.webChromeClient = WebChromeClient()
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        view.loadUrl(INDEX_URL)
        watchInitialization()
    }

    private fun watchInitialization() {
        if (disposed || ready || !running || initializationTimeout != null) return
        val expectedGeneration = generation
        initializationTimeout = Runnable { fail("initialization_timeout", expectedGeneration) }
            .also { main.postDelayed(it, 8_000L) }
    }

    private inner class Bridge(private val expectedGeneration: Long) {
        @JavascriptInterface fun onReady() {
            main.post {
                if (disposed || generation != expectedGeneration || ready) return@post
                initializationTimeout?.let(main::removeCallbacks)
                initializationTimeout = null
                ready = true
                if (!running) pauseScene()
                requestFrame()
            }
        }

        @JavascriptInterface fun onPresented(paintedRevision: Long) {
            val expectedUiEpoch = uiEpoch
            main.post {
                if (disposed || !running || !isAttachedToWindow || windowVisibility != View.VISIBLE || !isShown ||
                    generation != expectedGeneration || uiEpoch != expectedUiEpoch ||
                    paintedRevision != revision || paintedRevision != lastSentRevision ||
                    paintedRevision <= lastPresentedRevision) return@post
                val target = web ?: return@post
                if (presentedUiEpoch == expectedUiEpoch && target.alpha == 1f) {
                    lastPresentedRevision = paintedRevision
                    val previous = presentedScene
                    if (previous != null && sceneMatchesPresentation(previous)) {
                        presentedScene = previous.copy(revision = paintedRevision)
                    }
                    this@DailyCdSceneView.onPresented.invoke(paintedRevision)
                    return@post
                }
                target.postVisualStateCallback(paintedRevision, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (!disposed && running && isAttachedToWindow && windowVisibility == View.VISIBLE && isShown &&
                            web === target && generation == expectedGeneration && uiEpoch == expectedUiEpoch &&
                            paintedRevision == revision && paintedRevision == lastSentRevision &&
                            paintedRevision > lastPresentedRevision) {
                            lastPresentedRevision = paintedRevision
                            rememberPresentedScene(paintedRevision)
                            presentedUiEpoch = expectedUiEpoch
                            target.alpha = 1f
                            this@DailyCdSceneView.onPresented.invoke(paintedRevision)
                        }
                    }
                })
            }
        }

        @JavascriptInterface fun onError(stageCode: String) {
            main.post { fail(stageCode.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,48}")) } ?: "render", expectedGeneration) }
        }
    }

    private fun fail(stage: String, expectedGeneration: Long) {
        if (disposed || expectedGeneration != generation) return
        android.util.Log.w("SongDailyCD", "Renderer $stage, recovery $recoveries")
        pauseScene()
        destroyWebView()
        if (recoveries++ == 0) {
            createWebView()
            updateActivity()
        } else {
            generation++
            onError(stage)
        }
    }

    private fun destroyWebView() {
        initializationTimeout?.let(main::removeCallbacks)
        initializationTimeout = null
        removeCallbacks(submitFrame)
        posted = false
        frameRequested = false
        inFlightSubmissions.clear()
        clearSubmissionTimeout()
        ready = false
        presentedScene = null
        val old = web ?: return
        web = null
        old.removeJavascriptInterface("SongDailyCdHost")
        old.stopLoading()
        removeView(old)
        old.destroy()
    }

    private fun resource(request: WebResourceRequest, expectedGeneration: Long): WebResourceResponse {
        val uri = request.url
        if (disposed || generation != expectedGeneration || request.method != "GET" || uri.scheme != "https" ||
            uri.host != "appassets.androidplatform.net" || uri.port !in listOf(-1, 443) || uri.query != null) return empty(403)
        val path = uri.path ?: return empty(404)
        return try {
            when (path) {
                "/daily_cd/index.html" -> response("text/html", context.assets.open("daily_cd/index.html"))
                "/daily_cd/renderer.js" -> response("application/javascript", context.assets.open("daily_cd/renderer.js"))
                "/daily_cd/model.glb" -> response("model/gltf-binary", context.assets.open("daily_cd/model.glb"))
                "/daily_cd/placeholder.png" -> response("image/png", ByteArrayInputStream(placeholder))
                else -> {
                    val coverPrefix = "/daily_cd/cover/$expectedGeneration-$artworkEpoch/"
                    val spinePrefix = "/daily_cd/spine/$expectedGeneration-$artworkEpoch/"
                    val (token, mime) = when {
                        path.startsWith(coverPrefix) -> {
                            val name = path.removePrefix(coverPrefix)
                            when {
                                name.endsWith(".$COVER_EXTENSION") ->
                                    name.removeSuffix(".$COVER_EXTENSION") to COVER_MIME_TYPE
                                name.endsWith(".png") ->
                                    name.removeSuffix(".png") to "image/png"
                                else -> return empty(403)
                            }
                        }
                        path.startsWith(spinePrefix) -> {
                            val name = path.removePrefix(spinePrefix)
                            if (!name.endsWith(".png")) return empty(403)
                            name.removeSuffix(".png") to "image/png"
                        }
                        else -> return empty(404)
                    }
                    if (!TOKEN_PATTERN.matches(token)) return empty(403)
                    val bytes = resources[token] ?: return empty(410)
                    response(mime, ByteArrayInputStream(bytes))
                }
            }
        } catch (_: Exception) { empty(404) }
    }

    private fun response(mime: String, input: java.io.InputStream) = WebResourceResponse(
        mime, if (mime.startsWith("text/") || mime == "application/javascript") "UTF-8" else null,
        200, "OK", mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"), input)

    private fun empty(status: Int) = WebResourceResponse("text/plain", "UTF-8", status,
        if (status == 403) "Forbidden" else "Unavailable", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))

    private fun opaqueToken(source: String): String = MessageDigest.getInstance("SHA-256")
        .digest(source.toByteArray()).toHexString()

    private fun paperPlaceholder(): ByteArray {
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(0xFFE8E5DE.toInt())
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally { bitmap.recycle() }
    }

    private companion object {
        const val MAX_IN_FLIGHT_SCENES = 3
        const val SUBMISSION_TIMEOUT_MS = 1_000L
        const val ORIGIN = "https://appassets.androidplatform.net"
        const val INDEX_URL = "$ORIGIN/daily_cd/index.html"
        const val COVER_COMPRESS_QUALITY = 90
        val COVER_COMPRESS_FORMAT: Bitmap.CompressFormat =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
            else Bitmap.CompressFormat.JPEG
        val COVER_EXTENSION: String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "webp" else "jpg"
        val COVER_MIME_TYPE: String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "image/webp" else "image/jpeg"
        val PAYLOAD_ROOT_KEYS = setOf("width", "height", "revision", "items", "artworkTextures")
        val PAYLOAD_ITEM_KEYS = setOf(
            "coverUrl", "coverKey", "textureKey", "textureRevision", "textureReady", "textureKind",
            "spineUrl", "spineKey", "spineTextureKey", "spineRevision", "spineReady", "spineKind", "spineTitle",
        )
        val TOKEN_PATTERN = Regex("[a-f0-9]{64}")

        fun jsonObjectsEqual(a: JSONObject, b: JSONObject): Boolean {
            if (a === b) return true
            if (a.length() != b.length()) return false
            val keys = a.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!b.has(key)) return false
                if (!jsonValuesEqual(a.opt(key), b.opt(key))) return false
            }
            return true
        }

        private fun jsonArraysEqual(a: JSONArray, b: JSONArray): Boolean {
            if (a === b) return true
            if (a.length() != b.length()) return false
            for (index in 0 until a.length()) {
                if (!jsonValuesEqual(a.opt(index), b.opt(index))) return false
            }
            return true
        }

        private fun writeJsonValue(stringer: JSONStringer, value: Any?) {
            when (value) {
                is JSONObject -> {
                    stringer.`object`()
                    val keys = value.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        stringer.key(key)
                        writeJsonValue(stringer, value.opt(key))
                    }
                    stringer.endObject()
                }
                is JSONArray -> {
                    stringer.array()
                    for (index in 0 until value.length()) {
                        writeJsonValue(stringer, value.opt(index))
                    }
                    stringer.endArray()
                }
                else -> stringer.value(value)
            }
        }

        private fun jsonValuesEqual(a: Any?, b: Any?): Boolean {
            if (a === b) return true
            if (a == null || b == null) return false
            return when {
                a is JSONObject && b is JSONObject -> jsonObjectsEqual(a, b)
                a is JSONArray && b is JSONArray -> jsonArraysEqual(a, b)
                else -> a == b
            }
        }
    }
}
