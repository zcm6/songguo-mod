package com.songguomusic.app.ui.screens.home

import androidx.lifecycle.compose.currentStateAsState

import android.content.Context
import androidx.annotation.MainThread
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.disk.DiskCache
import com.songguomusic.app.data.prefs.HomeModule
import com.songguomusic.app.ui.components.PageHeaderMetrics
import com.songguomusic.app.ui.components.SoftLiquidGlyph
import com.songguomusic.app.ui.components.SoftLiquidIcon
import com.songguomusic.app.ui.motion.LocalDecorativeMotionAllowed
import com.songguomusic.app.ui.motion.LocalSongMotion
import com.songguomusic.app.ui.motion.LocalSurfaceSource
import com.songguomusic.app.ui.motion.surfaceReturnTarget
import com.songguomusic.app.ui.theme.SongText as Text
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.CRC32
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Path.Companion.toOkioPath

/**
 * One slow decorative clock for the visible month. Read only in draw lambdas: date text and
 * semantics never recompose on a clock tick. A paused clock preserves its phase when returning.
 */
@Composable
internal fun rememberTimelineAmbientPhase(active: Boolean): State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateAsState()
    val motion = LocalSongMotion.current
    val decorativeAllowed = LocalDecorativeMotionAllowed.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val sharedClock = com.songguomusic.app.ui.motion.LocalSharedDecorativeClock.current
    val animate = active && lifecycleState.isAtLeast(Lifecycle.State.RESUMED) &&
        motion.spatialMotionEnabled && decorativeAllowed && windowFocused
    if (sharedClock != null) {
        DisposableEffect(sharedClock, animate, motion.manualDurationScale, phase) {
            if (!animate) return@DisposableEffect onDispose { }
            var lastFrame = 0L
            val listener: (Long) -> Unit = { frame ->
                if (lastFrame != 0L) {
                    val elapsed = frame - lastFrame
                    if (elapsed > 0L) {
                        val elapsedSeconds = (elapsed / 1_000_000_000f).coerceAtMost(0.1f)
                        phase.floatValue = (phase.floatValue +
                            elapsedSeconds / (6.8f * motion.manualDurationScale.coerceAtLeast(.01f))) % 1f
                    }
                }
                lastFrame = frame
            }
            sharedClock.addDirectListener(listener)
            onDispose { sharedClock.removeDirectListener(listener) }
        }
    } else {
        LaunchedEffect(animate, lifecycle, motion) {
            if (!animate) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                var lastFrame = withFrameNanos { it }
                while (true) {
                    delay(TIMELINE_AMBIENT_FRAME_INTERVAL_MS)
                    withFrameNanos { frame ->
                        val elapsed = frame - lastFrame
                        if (elapsed > 0L) {
                            val elapsedSeconds = (elapsed / 1_000_000_000f).coerceAtMost(0.1f)
                            // Raw clocks apply system and App rate once; a lifecycle restart keeps phase.
                            phase.floatValue = (phase.floatValue +
                                elapsedSeconds / (6.8f * motion.manualDurationScale.coerceAtLeast(.01f))) % 1f
                        }
                        lastFrame = frame
                    }
                }
            }
        }
    }
    return phase
}

private const val TIMELINE_AMBIENT_FRAME_INTERVAL_MS = 40L

/** Keep one completed window while the same observed history and filter generation is live. */
internal class HomeListeningCoverReferences<T : Any> {
    data class Window<T>(val month: YearMonth, val today: LocalDate, val change: ListeningWallChange, val rows: T)

    private var liveChange: ListeningWallChange? = null
    private var completed: Window<T>? = null

    @MainThread
    fun observe(change: ListeningWallChange) {
        if (liveChange === change) return
        completed = null
        liveChange = change
    }

    @MainThread
    fun stop() {
        completed = null
        liveChange = null
    }

    @MainThread
    fun completedWindow(month: YearMonth, today: LocalDate): Window<T>? =
        completed?.takeIf { it.month == month && it.today == today && it.change === liveChange }

    @MainThread
    suspend fun load(month: YearMonth, today: LocalDate, change: ListeningWallChange, read: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        if (liveChange !== change) throw CancellationException("Calendar reference generation changed")
        completedWindow(month, today)?.let { return it.rows }
        val rows = read()
        currentCoroutineContext().ensureActive()
        if (liveChange !== change) throw CancellationException("Calendar reference generation changed during read")
        completed = Window(month, today, change, rows)
        return rows
    }
}

/** One date context for the songs below; playback still uses the existing queue confirmation. */
private val ARCHIVE_DAY_THIS_YEAR_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 EEE", Locale.CHINA)
private val ARCHIVE_DAY_FULL_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)

@Composable
internal fun ArchiveDayCollectionHeader(
    date: LocalDate,
    today: LocalDate,
    summary: String,
    active: Boolean,
    canReplay: Boolean,
    onReplay: () -> Unit,
) {
    val surfaceSource = LocalSurfaceSource.current
    val formatter = if (date.year == today.year) ARCHIVE_DAY_THIS_YEAR_FORMATTER else ARCHIVE_DAY_FULL_FORMATTER
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
        .heightIn(min = 60.dp).testTag("archive_day_context"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            Text(date.format(formatter), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium, fontSize = PageHeaderMetrics.CompactTitleSize,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(summary, Modifier.padding(top = 4.dp).testTag("archive_day_summary"),
                style = MaterialTheme.typography.labelSmall, fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
        ArchivePageCapsuleButton("回听", {
            surfaceSource.returnAnchor(ArchiveDayReplayOpener)?.let { anchor ->
                surfaceSource.recordAnchor(anchor) { surfaceSource.returnAnchor(ArchiveDayReplayOpener) }
            }
            onReplay()
        }, enabled = active && canReplay, modifier = Modifier.testTag("archive_replay_day")
            .surfaceReturnTarget(ArchiveDayReplayOpener, enabled = active && canReplay)
            .semantics { contentDescription = "回听这一天" },
            leadingIcon = {
                SoftLiquidIcon(SoftLiquidGlyph.PLAY, contentDescription = null,
                    modifier = Modifier.size(PageHeaderMetrics.IconSize), tint = LocalContentColor.current)
            })
    }
}

internal class HomeModuleReturn(val module: HomeModule, val origin: Rect, val fromDrag: Boolean) {
    var destination by mutableStateOf<Rect?>(null)
    val progress = Animatable(0f)
}

internal fun LayoutCoordinates.homeModuleBoundsInWindow(): Rect? {
    if (!isAttached || size.width <= 0 || size.height <= 0) return null
    val origin = localToWindow(Offset.Zero)
    if (!origin.x.isFinite() || !origin.y.isFinite()) return null
    return Rect(origin, Size(size.width.toFloat(), size.height.toFloat()))
}

internal fun homeModuleReturnPose(origin: Rect, destination: Rect, progress: Float, maxRebound: Float): Rect {
    if (progress <= 0f) return origin
    if (progress == 1f) return destination
    val travel = progress.coerceAtMost(1f)
    val overshoot = (progress - 1f).coerceIn(0f, .09f)
    val delta = destination.center - origin.center
    val rebound = delta * overshoot
    val distance = rebound.getDistance()
    val boundedRebound = if (distance > maxRebound) rebound * (maxRebound / distance) else rebound
    val center = origin.center + delta * travel + boundedRebound
    // Even a drop directly over its slot has a small, visible landing bounce.
    val width = (origin.width + (destination.width - origin.width) * travel) * (1f + overshoot * .65f)
    val height = (origin.height + (destination.height - origin.height) * travel) * (1f - overshoot * 1.10f)
    return Rect(center - Offset(width / 2f, height / 2f), Size(width, height))
}

/** Scroll only enough to expose the destination of an added card. */
internal fun homeModuleRevealDelta(card: Rect, viewportTop: Float, viewportBottom: Float): Float {
    if (viewportBottom <= viewportTop) return 0f
    return when {
        card.top < viewportTop || card.height > viewportBottom - viewportTop -> card.top - viewportTop
        card.bottom > viewportBottom -> card.bottom - viewportBottom
        else -> 0f
    }
}

/** Classify against the measured Home list without the active preview's displacement. */
internal fun homeTrayInsertionIndex(pointerY: Float, listTop: Float, heights: List<Int>, spacing: Int): Int? {
    if (!pointerY.isFinite()) return null
    if (heights.isEmpty()) return 0
    if (!listTop.isFinite() || heights.any { it <= 0 }) return null
    var itemTop = listTop
    for ((index, height) in heights.withIndex()) {
        if (pointerY < itemTop + height * .5f) return index
        itemTop += height + spacing
    }
    return heights.size
}

/** The initial upward gesture arms the drag once. Later movements can approach a lower slot. */
internal class HomeTrayDropTarget(private val pickupY: Float) {
    private var enteredHome = false

    fun update(point: Offset, home: Rect, header: Float, navigationInset: Float,
        trayTop: Float, gap: Float, touchSlop: Float): Boolean {
        val lowerEdge = minOf(trayTop - gap, home.bottom - navigationInset)
        val inside = home.contains(point) && point.y >= home.top + header && point.y < lowerEdge
        if (inside && pickupY - point.y >= touchSlop) enteredHome = true
        return inside && enteredHome
    }
}

/** Millimetres in the jewel case, or pixels and camera depth after projection. */
internal data class CdPoint(val x: Float, val y: Float, val z: Float)

/** One camera for the shell, tray, disc and hinged lid. Positive camera Z faces the viewer. */
internal class DailyCdProjection(
    width: Float,
    height: Float,
    yaw: Float,
    pitch: Float,
    roll: Float,
    opening: Float,
) {
    private val screenWidth = width.finiteValue().coerceAtLeast(0.0)
    private val screenHeight = height.finiteValue().coerceAtLeast(0.0)
    private val pixelsPerMillimetre = screenWidth / 142.0
    private val yawRadians = yaw.radians()
    private val pitchRadians = pitch.radians()
    private val rollRadians = roll.radians()
    private val lidRadians = Math.toRadians(-68.0 * opening.finiteValue().coerceIn(0.0, 1.0))
    private val yawCos = cos(yawRadians)
    private val yawSin = sin(yawRadians)
    private val pitchCos = cos(pitchRadians)
    private val pitchSin = sin(pitchRadians)
    private val rollCos = cos(rollRadians)
    private val rollSin = sin(rollRadians)
    private val lidCos = cos(lidRadians)
    private val lidSin = sin(lidRadians)

    fun cameraPoint(point: CdPoint, lid: Boolean = false): CdPoint {
        val x = point.x.finiteValue()
        val y = point.y.finiteValue()
        val z = point.z.finiteValue()
        val hingeOffset = x - 12.5
        val lidX = if (lid) 12.5 + hingeOffset * lidCos + z * lidSin else x
        val lidZ = if (lid) -hingeOffset * lidSin + z * lidCos else z
        return rotateBody(lidX - 71.0, y - 62.5, lidZ)
    }

    fun project(point: CdPoint, lid: Boolean = false): CdPoint {
        val camera = cameraPoint(point, lid)
        // A degenerate or out-of-scene input cannot divide by or cross the camera plane.
        val distance = (1_000.0 - camera.z.toDouble()).coerceAtLeast(1.0)
        val scale = pixelsPerMillimetre * 1_000.0 / distance
        return CdPoint(
            (screenWidth * .5 + camera.x.toDouble() * scale).finiteFloat(),
            (screenHeight * .5 + camera.y.toDouble() * scale).finiteFloat(),
            camera.z,
        )
    }

    /** Rotate a direction using the same rigid transforms, without position translations. */
    fun normal(point: CdPoint, lid: Boolean = false): CdPoint {
        val x = point.x.finiteValue()
        val y = point.y.finiteValue()
        val z = point.z.finiteValue()
        val lidX = if (lid) x * lidCos + z * lidSin else x
        val lidZ = if (lid) -x * lidSin + z * lidCos else z
        return rotateBody(lidX, y, lidZ)
    }

    private fun rotateBody(x: Double, y: Double, z: Double): CdPoint {
        val yawX = x * yawCos + z * yawSin
        val yawZ = -x * yawSin + z * yawCos
        val pitchY = y * pitchCos - yawZ * pitchSin
        val pitchZ = y * pitchSin + yawZ * pitchCos
        return CdPoint(
            (yawX * rollCos - pitchY * rollSin).finiteFloat(),
            (yawX * rollSin + pitchY * rollCos).finiteFloat(),
            pitchZ.finiteFloat(),
        )
    }
}

private fun Float.finiteValue(): Double = if (isFinite()) toDouble() else 0.0

private fun Float.radians(): Double = Math.toRadians(finiteValue() % 360.0)

private fun Double.finiteFloat(): Float =
    coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()

/** Stores prepared WebGL textures. Call from the renderer's IO worker. */
internal class DailyCdTextureCache(context: Context) {
    private val appContext = context.applicationContext

    fun read(key: String): ByteArray? = cacheOperation {
        val cache = getCache(appContext)
        val snapshot = cache.openSnapshot(key) ?: return@cacheOperation null
        snapshot.use {
            val entry = cache.fileSystem.read(snapshot.metadata) {
                val timestamp = readLong()
                val size = readInt()
                val checksum = readInt()
                if (System.currentTimeMillis() - timestamp in 0L until MAX_AGE_MS &&
                    size in 1..MAX_TEXTURE_BYTES) Entry(size, checksum) else null
            } ?: return@cacheOperation null
            cache.fileSystem.read(snapshot.data) {
                val bytes = readByteArray(entry.size.toLong())
                bytes.takeIf { exhausted() && checksum(it) == entry.checksum }
            }
        }
    }

    fun write(key: String, bytes: ByteArray) {
        if (bytes.size !in 1..MAX_TEXTURE_BYTES) return
        cacheOperation {
            val cache = getCache(appContext)
            val editor = cache.openEditor(key) ?: return@cacheOperation
            var committed = false
            try {
                cache.fileSystem.write(editor.metadata) {
                    writeLong(System.currentTimeMillis())
                    writeInt(bytes.size)
                    writeInt(checksum(bytes))
                }
                cache.fileSystem.write(editor.data) { write(bytes) }
                editor.commit()
                committed = true
            } finally {
                if (!committed) cacheOperation { editor.abort() }
            }
        }
    }

    private data class Entry(val size: Int, val checksum: Int)

    private companion object {
        const val MAX_AGE_MS = 48 * 60 * 60 * 1_000L
        const val MAX_TEXTURE_BYTES = 8 * 1024 * 1024
        const val MAX_CACHE_BYTES = 64 * 1024 * 1024L
        var instance: DiskCache? = null

        @Synchronized
        fun getCache(context: Context): DiskCache = instance ?: DiskCache.Builder()
            .directory(File(context.cacheDir, "daily-cd-textures-v1").toOkioPath())
            .maxSizeBytes(MAX_CACHE_BYTES)
            .cleanupCoroutineContext(Dispatchers.IO)
            .build()
            .also { instance = it }

        fun checksum(bytes: ByteArray): Int = CRC32().apply { update(bytes) }.value.toInt()

        inline fun <T> cacheOperation(block: () -> T): T? = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
