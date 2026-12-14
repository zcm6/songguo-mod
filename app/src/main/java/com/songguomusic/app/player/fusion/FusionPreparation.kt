package com.songguomusic.app.player.fusion

import android.content.Context
import android.os.SystemClock
import android.system.Os
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.network.SongHttpClients
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal class PreparedFusion(
    val offer: FusionOffer?,
    val origin: String,
    // A rate/trim mismatch cannot share a PCM clock. Schedule the normal two
    // decoders using the overlap found in the measured windows instead.
    val windowMs: Long = 0L,
    val grid: String = "none",
)

/** Orchestrated on the main thread. All filesystem, codec and DSP work runs off it. */
internal class FusionPreparation(private val context: Context, private val clients: SongHttpClients) {
    private val disk = FusionDiskCache(java.io.File(context.cacheDir, "song-fusion-v2"))
    private val memory = FusionReuse()
    private val worker = Mutex()
    private var generation = 0L
    private var enabled = false

    suspend fun setLimit(mb: Int) {
        enabled = false
        forget()
        withContext(Dispatchers.IO) { disk.setLimitMb(mb) }
        enabled = mb > 0
    }

    fun forget() {
        generation++
        memory.clear()
    }

    // A content ID can be reused. Require actual access and a version of both
    // files, even on memory hits. Never persist filesystem paths or MediaStore IDs.
    private fun localIdentity(song: Song): String? = try {
        context.contentResolver.openFileDescriptor(song.contentUri, "r")?.use {
            val s = Os.fstat(it.fileDescriptor)
            if (s.st_size <= 0 || s.st_mtime <= 0L) null else
                "${song.id}:${song.durationMs}:${s.st_dev}:${s.st_ino}:${s.st_size}:${s.st_mtime}:${s.st_ctime}"
        }
    } catch (_: Exception) {
        null
    }

    private suspend fun localKey(a: Song, b: Song, durationUs: Long): String? = withContext(Dispatchers.IO) {
        val x = localIdentity(a) ?: return@withContext null
        val y = localIdentity(b) ?: return@withContext null
        java.security.MessageDigest.getInstance("SHA-256")
            .digest("local-grid2:$durationUs:$x:$y".toByteArray()).toHexString()
    }

    suspend fun prepare(
        a: Song, b: Song, durationUs: Long, onlineKey: String?,
        attempt: Int, remainingMs: Long, pcm: Boolean, forceCompact: Boolean,
        ownsPair: () -> Boolean,
    ): PreparedFusion = worker.withLock {
        if (!ownsPair()) return@withLock PreparedFusion(null, "stale")
        val revision = generation
        val key = if (!enabled) null else if (a.isLocal && b.isLocal) localKey(a,b,durationUs) else onlineKey
        fun reusable() = key != null && enabled && revision == generation && ownsPair()
        if (pcm && key != null && reusable()) {
            val hit = memory.get(key, SystemClock.elapsedRealtime())
            if (hit != null) return@withLock PreparedFusion(hit.offer, "memory")
            val cached = withContext(Dispatchers.IO) { disk.read(key) }
            if (cached != null && cached.time.durationUs == durationUs && reusable()) {
                memory.put(key, cached, SystemClock.elapsedRealtime())
                return@withLock PreparedFusion(cached, "disk")
            }
        }
        if (!ownsPair()) return@withLock PreparedFusion(null, "stale")
        // Decoded windows, time-stretched stereo buffers and decoder scratch
        // coexist briefly. Leave room for the actual player on small heaps.
        val heap = Runtime.getRuntime()
        val free = heap.maxMemory() - (heap.totalMemory() - heap.freeMemory())
        val budget = fusionBudget(free, attempt, remainingMs)
        if (budget == FusionBudget.WAIT) {
            memory.clear()
            return@withLock PreparedFusion(null, "memory_limit")
        }
        val analysis = try {
            analyze(a, b, durationUs, compact = forceCompact || !pcm ||
                budget == FusionBudget.COMPACT || durationUs < 43_000_000L, pcm = pcm)
        } catch (_: OutOfMemoryError) {
            memory.clear()
            return@withLock PreparedFusion(null, "allocation")
        }
        // Never cache a temporary refusal or displace a full analysis with a compact pass.
        if (analysis.offer != null && key != null && reusable() && analysis.origin != "compact") {
            memory.put(key, analysis.offer, SystemClock.elapsedRealtime())
            withContext(Dispatchers.IO) { disk.write(key,analysis.offer) }
        }
        analysis
    }

    private suspend fun edge(song: Song, tail: Boolean, compact: Boolean): TrackClip =
        if (song.isLocal) runInterruptible(Dispatchers.IO) { LocalAudio.decode(context, song.contentUri, tail, compact) }
        else decodeNeteaseClip(clients, song, tail, compact)

    private suspend fun analyze(
        current: Song, next: Song, durationUs: Long, compact: Boolean, pcm: Boolean,
    ): PreparedFusion {
        val a = edge(current, true, compact)
        val b = edge(next, false, compact)
        return runInterruptible(Dispatchers.Default) {
            planFusion(a, b, durationUs, compact, pcm)
        }
    }
}

/** Select from real decoded edges. A rejected beat grid still has dynamics and onsets. */
internal fun planFusion(
    a: TrackClip, b: TrackClip, durationUs: Long, compact: Boolean, pcm: Boolean,
): PreparedFusion {
    val spliceable = pcm && a.sourceRate == b.sourceRate && !a.hasGaplessTrim && !b.hasGaplessTrim &&
        abs(a.durationSec * 1e6 - durationUs) <= 100_000 && b.startSec <= .05
    fun measuredWindow(): PreparedFusion {
        val ms = AdaptiveMix.overlapMs(a.pcm, b.pcm) ?: return PreparedFusion(null, "silent")
        return PreparedFusion(null, "adaptive_window", ms.coerceIn(1_000L, 9_000L))
    }
    if (!spliceable) return measuredWindow()
    var grid = "none"
    if (!compact) {
        val plan = TransitionEngine.analyze(a.pcm, b.pcm)
        val legacy = PhraseMix.available(a.pcm, b.pcm, plan)
        // Keep a confirmed two-cycle pickup intact. All other tails, including
        // those rejected by the phrase detector, get a chance to lock to a grid.
        if (!legacy || plan.short || plan.pickup || plan.decay) {
            val route = GrooveMix.render(a.pcm,b.pcm,a.startSec,durationUs) { grid = it }
            if (route != null) return PreparedFusion(route, "groove", grid = grid)
        }
        if (legacy) {
            val bridge = PhraseMix.render(a.pcm, b.pcm, plan)
            val timeline = FusionTimeline(
                ((a.startSec + bridge.startSecA) * 1e6).toLong(), durationUs,
                ((b.startSec + bridge.endSecB) * 1e6).toLong(), bridge.samples.size * 1_000_000L / 96_000L,
                bridge.bpmA, bridge.bpmB, bridge.splitBeat,
            )
            if (timeline.valid) return PreparedFusion(FusionOffer(timeline, bridge.samples), "computed")
        }
    }
    ensureFusionActive()
    val bridge = AdaptiveMix.render(a.pcm, b.pcm) ?: return measuredWindow()
    val timeline = FusionTimeline(
        ((a.startSec + bridge.startSecA) * 1e6).toLong(), durationUs,
        ((b.startSec + bridge.endSecB) * 1e6).toLong(), bridge.samples.size * 1_000_000L / 96_000L,
        bpmA = 0.0, bpmB = 0.0, splitBeat = 0, nativeSplitUs = bridge.splitUs,
    )
    if (!timeline.valid) {
        val overlapMs = ((a.durationSec - a.startSec - bridge.startSecA +
            b.startSec + bridge.endSecB) * 1000).toLong() - timeline.lengthUs / 1000
        return PreparedFusion(null, "adaptive_window", overlapMs.coerceIn(1_000L, 9_000L))
    }
    return PreparedFusion(FusionOffer(timeline, bridge.samples), if (compact) "compact" else "adaptive", grid = grid)
}
