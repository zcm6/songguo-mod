package com.songguomusic.app.player.fusion

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Interleaved 48 kHz L/R and positions in the original track. */
internal class TrackClip(
    val pcm: FloatArray,
    val startSec: Double,
    val durationSec: Double,
    val sourceRate: Int,
    val hasGaplessTrim: Boolean,
)

internal object LocalAudio {
    private const val RATE = TransitionEngine.RATE
    private const val MAX_RAW_BUFFER = 1024 * 1024
    private const val PCM_24 = 21 // AudioFormat.ENCODING_PCM_24BIT_PACKED on API 31+
    private const val PCM_32 = 22 // AudioFormat.ENCODING_PCM_32BIT on API 31+
    private const val PHASES = 512

    /** Seek and ring capacity must agree. Compact keeps the original clock and stereo precision. */
    internal class Edge(val tail: Boolean, val durationUs: Long, compact: Boolean) {
        init { require(durationUs > 0L) }
        // Leave space for a long overlap, its pickup and a clean return to the original decoder.
        val limitSeconds = if (compact) (if (tail) 12 else 10) else (if (tail) 38 else 32)
        val wantedUs = if (tail) (durationUs - limitSeconds * 1_000_000L).coerceAtLeast(0L) else 0L
        val capacityFrames = minOf(limitSeconds.toLong(), 1L + durationUs / 1_000_000L).toInt() * RATE
        val blockFrames = if (compact) 2048 else 8192
    }

    private fun checkDeadline(deadlineMs: Long) {
        ensureFusionActive()
        check(SystemClock.elapsedRealtime() < deadlineMs) { "音频预分析超时" }
    }

    /** Blocking analysis only. Run on an interruptible worker, never the playback thread. */
    fun decode(context: Context, uri: Uri, tail: Boolean, compact: Boolean = false): TrackClip {
        require(uri.scheme == "content" || (uri.scheme == "file" && uri.authority.isNullOrEmpty()))
        return decodeWindow(tail, compact) { ex ->
            if (uri.scheme == "file") {
                ex.setDataSource(requireNotNull(uri.path))
            } else {
                // Restrict extraction to the descriptor already granted to this app.
                requireNotNull(context.contentResolver.openAssetFileDescriptor(uri, "r")).use {
                    ex.setDataSource(it)
                }
            }
        }
    }

    // Only the separately validated online range reader can enter this path.
    fun decode(source: MediaDataSource, tail: Boolean, compact: Boolean = false): TrackClip =
        decodeWindow(tail, compact) { ex -> ex.setDataSource(source) }

    private fun decodeWindow(tail: Boolean, compact: Boolean, open: (MediaExtractor) -> Unit): TrackClip {
        val deadlineMs = SystemClock.elapsedRealtime() + 15_000L
        ensureFusionActive()
        val ex = MediaExtractor()
        try {
            open(ex)
            checkDeadline(deadlineMs)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("未找到音频轨道")
            val format = ex.getTrackFormat(track)
            val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
            val sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val hasGaplessTrim = listOf(MediaFormat.KEY_ENCODER_DELAY, MediaFormat.KEY_ENCODER_PADDING)
                .any { format.containsKey(it) && format.getInteger(it) > 0 }
            val edge = Edge(tail, format.getLong(MediaFormat.KEY_DURATION), compact)
            ex.selectTrack(track)
            val origin = ex.sampleTime
            val wanted = edge.wantedUs
            if (wanted > 500_000L) {
                // Preroll for the decoder and FIR. Never scan a whole track to find its tail.
                ex.seekTo(origin + wanted - 250_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val firstUs = ex.sampleTime
            check(ex.sampleTrackIndex == track && firstUs-origin in (wanted-3_000_000L)..(wanted+2_000L))
            checkDeadline(deadlineMs)
            val sink = Window(edge)
            val actualFirstUs = if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                // API 28+ exposes packet sizes before readSampleData. Older extractors
                // still need the full fallback capacity to avoid truncating PCM.
                var packetBuffer: ByteBuffer? = null
                val converter = Converter(sourceRate, sink)
                while (!sink.done) {
                    checkDeadline(deadlineMs)
                    val packet = if (Build.VERSION.SDK_INT >= 28) ex.sampleSize else -1L
                    val needed = rawBufferBytes(packet)
                    val buffer = packetBuffer?.takeIf { it.capacity() >= needed }
                        ?: ByteBuffer.allocateDirect(needed).also { packetBuffer = it }
                    buffer.clear()
                    val size = ex.readSampleData(buffer, 0)
                    if (size < 0) break
                    if (packet > 0L) check(size.toLong() == packet)
                    buffer.position(0)
                    buffer.limit(size)
                    converter.append(buffer, format)
                    if (sink.done || !ex.advance()) break
                }
                converter.finish()
                firstUs
            } else {
                val codec = openCodec(ex, track, mime)
                try {
                    drain(ex, codec, sink, firstUs, deadlineMs)
                } finally {
                    runCatching { codec.stop() }
                    codec.release()
                }
            }
            checkDeadline(deadlineMs)
            return sink.clip(actualFirstUs - origin, sourceRate, hasGaplessTrim)
        } finally {
            ex.release()
        }
    }

    internal fun rawBufferBytes(packetBytes: Long): Int {
        if (packetBytes <= 0L) return MAX_RAW_BUFFER
        require(packetBytes <= MAX_RAW_BUFFER)
        return max(4096, Integer.highestOneBit(packetBytes.toInt() - 1) shl 1)
    }

    private fun openCodec(ex: MediaExtractor, index: Int, mime: String): MediaCodec {
        for (requestFloat in listOf(true, false)) {
            ensureFusionActive()
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                val fmt = ex.getTrackFormat(index)
                if (requestFloat) fmt.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
                codec.configure(fmt, null, null, 0)
                codec.start()
                return codec
            } catch (e: Exception) {
                codec.release()
                if (!requestFloat) throw e
            }
        }
        error("设备无法打开音频解码器")
    }

    private fun drain(ex: MediaExtractor, codec: MediaCodec, sink: Window, firstUs: Long, deadlineMs: Long): Long {
        val info = MediaCodec.BufferInfo()
        var format: MediaFormat? = null
        var converter: Converter? = null
        var firstOut: Long? = null
        var inputDone = false
        var lastProgress = SystemClock.elapsedRealtime()
        while (!sink.done) {
            checkDeadline(deadlineMs)
            check(SystemClock.elapsedRealtime() - lastProgress < 10_000L) { "本机音频解码超时" }
            val index = if (inputDone) -1 else codec.dequeueInputBuffer(1_500L)
            if (index >= 0) {
                val src = requireNotNull(codec.getInputBuffer(index))
                src.clear()
                val count = ex.readSampleData(src, 0)
                if (count < 0) {
                    codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    check(ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) { "请选择无加密的本地文件" }
                    codec.queueInputBuffer(index, 0, count, ex.sampleTime, 0)
                    ex.advance()
                }
                lastProgress = SystemClock.elapsedRealtime()
            }
            val id = codec.dequeueOutputBuffer(info, if (index >= 0) 0L else 5_000L)
            if (id == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.outputFormat
            if (id < 0) continue
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val fmt = format ?: codec.getOutputFormat(id).also { format = it }
                    val rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (converter?.rate != rate) {
                        converter?.finish()
                        converter = Converter(rate, sink)
                    }
                    if (firstOut == null) {
                        // Some vendor decoders reset output timestamps at seek.
                        firstOut = info.presentationTimeUs.takeIf {
                            it in (firstUs - 250_000L)..(firstUs + 250_000L)
                        } ?: firstUs
                    }
                    val pcm = requireNotNull(codec.getOutputBuffer(id))
                    pcm.clear()
                    pcm.limit(info.offset + info.size)
                    pcm.position(info.offset)
                    checkNotNull(converter).append(pcm, fmt)
                }
            } finally {
                codec.releaseOutputBuffer(id, false)
            }
            lastProgress = SystemClock.elapsedRealtime()
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        converter?.finish()
        return firstOut ?: firstUs
    }

    /** A ring discards decoder preroll and never holds more than one edge. */
    internal class Window(private val edge: Edge) {
        val blockFrames = edge.blockFrames
        private val data = FloatArray(edge.capacityFrames * 2)
        private var cursor = 0
        private var frames = 0L
        val done: Boolean get() = !edge.tail && frames >= edge.capacityFrames

        fun add(left: Float, right: Float) {
            check(frames < (edge.limitSeconds + 4) * RATE && left.isFinite() && right.isFinite())
            data[cursor++] = left
            data[cursor++] = right
            if (cursor == data.size) cursor = 0
            frames++
        }

        fun clip(firstOffsetUs: Long, sourceRate: Int, hasGaplessTrim: Boolean): TrackClip {
            check(frames > 0L) { "解码结果为空" }
            val time0 = firstOffsetUs.coerceAtLeast(0L) / 1_000_000.0
            val end = time0 + frames.toDouble() / RATE
            val duration = edge.durationUs / 1_000_000.0
            if (edge.tail) check(kotlin.math.abs(end - duration) < .100) { "音频时长不匹配" }
            val samples = samples()
            val start = (end - samples.size.toDouble() / (RATE * 2)).coerceAtLeast(0.0)
            return TrackClip(samples, start, if (edge.tail) end else duration, sourceRate, hasGaplessTrim)
        }

        private fun samples(): FloatArray {
            if (frames * 2 < data.size) return data.copyOf(cursor)
            if (cursor != 0) {
                data.reverse(0, cursor)
                data.reverse(cursor, data.size)
                data.reverse()
                cursor = 0
            }
            return data
        }
    }

    /** Linear-phase low-pass before decimation. Integer phase survives codec packet boundaries. */
    private class Converter(val rate: Int, private val sink: Window) {
        init { require(rate in 8_000..384_000) { "无法处理该采样率" } }
        private val radius = if (rate == RATE) 0 else ceil(24.0 * max(1.0, rate.toDouble() / RATE)).toInt()
        private val buf = FloatArray((sink.blockFrames + 2 * radius) * 2)
        private var shortScratch: ShortArray? = null
        private val kernels = arrayOfNulls<FloatArray>(if (rate == RATE || rate == RATE * 2) 0 else PHASES)
        private val halfBand = if (rate == 2 * RATE) kernel(0) else null
        private var end = radius
        private var at = radius
        private var phase = 0

        private fun kernel(index: Int): FloatArray {
            val cut = minOf(1.0, RATE.toDouble() / rate)
            val coeff = FloatArray(2 * radius + 1) { i ->
                val d = i - radius - index.toDouble() / PHASES
                val a = PI * d / radius
                val w = 0.42 + 0.5 * cos(a) + 0.08 * cos(2 * a)
                (w * (if (d == 0.0) cut else sin(PI * d * cut) / (PI * d))).toFloat()
            }
            val sum = coeff.sum()
            for (j in coeff.indices) coeff[j] /= sum
            return coeff
        }

        fun append(pcm: ByteBuffer, fmt: MediaFormat) {
            val channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            require(channels in 1..2) { "无法处理该声道数" }
            val encoding = if (fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else AudioFormat.ENCODING_PCM_16BIT
            val width = when (encoding) {
                AudioFormat.ENCODING_PCM_8BIT -> 1
                AudioFormat.ENCODING_PCM_16BIT -> 2
                PCM_24 -> 3
                PCM_32, AudioFormat.ENCODING_PCM_FLOAT -> 4
                else -> error("设备返回了不支持的 PCM 格式")
            }
            pcm.order(ByteOrder.LITTLE_ENDIAN)
            val bytes = channels * width
            while (!sink.done && pcm.remaining() >= bytes) {
                ensureFusionActive()
                val count = minOf(sink.blockFrames, pcm.remaining() / bytes)
                if (channels == 2 && encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                    pcm.asFloatBuffer().get(buf, end * 2, count * 2)
                    pcm.position(pcm.position() + count * bytes)
                } else if (channels == 2 && encoding == AudioFormat.ENCODING_PCM_16BIT) {
                    val shorts = shortScratch ?: ShortArray(sink.blockFrames * 2).also { shortScratch = it }
                    pcm.asShortBuffer().get(shorts, 0, count * 2)
                    pcm.position(pcm.position() + count * bytes)
                    for (i in 0 until count * 2) buf[end * 2 + i] = shorts[i] / 32768f
                } else {
                    for (i in 0 until count) {
                        val left = readOne(pcm, encoding)
                        buf[(end + i) * 2] = left
                        buf[(end + i) * 2 + 1] = if (channels == 1) left else readOne(pcm, encoding)
                    }
                }
                end += count
                pump()
            }
        }

        private fun readOne(p: ByteBuffer, encoding: Int): Float = when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> p.float
            PCM_32 -> p.int / 2147483648f
            PCM_24 -> ((p.short.toInt() and 65535) or (p.get().toInt() shl 16)) / 8388608f
            AudioFormat.ENCODING_PCM_8BIT -> ((p.get().toInt() and 255) - 128) / 128f
            else -> p.short / 32768f
        }

        fun finish() {
            if (sink.done || radius == 0) return
            buf.fill(0f, end * 2, (end + radius) * 2)
            end += radius
            pump()
        }

        private fun pump() {
            while (at + radius < end && !sink.done) {
                val i = at * 2
                when {
                    rate == RATE -> sink.add(buf[i], buf[i + 1])
                    halfBand != null -> {
                        // 96 kHz: the even noncentral taps are zero, and the odd taps symmetric.
                        var l = buf[i] * halfBand[radius]
                        var r = buf[i + 1] * halfBand[radius]
                        var j = 1
                        while (j < radius) {
                            val coeff = halfBand[radius + j]
                            l += (buf[i - j * 2] + buf[i + j * 2]) * coeff
                            r += (buf[i + 1 - j * 2] + buf[i + 1 + j * 2]) * coeff
                            j += 2
                        }
                        sink.add(l, r)
                    }
                    else -> {
                        val idx = phase * PHASES / RATE
                        val k = kernels[idx] ?: kernel(idx).also { kernels[idx] = it }
                        var l = 0f
                        var r = 0f
                        var j = i - radius * 2
                        for (coeff in k) {
                            l += buf[j++] * coeff
                            r += buf[j++] * coeff
                        }
                        sink.add(l, r)
                    }
                }
                phase += rate
                at += phase / RATE
                phase %= RATE
            }
            if (sink.done) return
            val drop = (at - radius).coerceIn(0, end)
            if (drop > 0) {
                buf.copyInto(buf, 0, drop * 2, end * 2)
                end -= drop
                at -= drop
            }
        }
    }
}
