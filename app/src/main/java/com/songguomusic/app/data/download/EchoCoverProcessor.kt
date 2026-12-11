package com.songguomusic.app.data.download

import android.graphics.*
import android.media.ExifInterface
import com.songguomusic.app.network.SongHttpClients
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

internal class EchoCoverProcessor internal constructor(
    private val artworkCalls: Call.Factory,
    private val decodeCover: (ByteArray) -> CoverJpeg?,
) {
    @Inject constructor(clients: SongHttpClients) : this(
        artworkCalls = Call.Factory { clients.artwork.newCall(it) },
        decodeCover = ::normalize,
    )

    suspend fun fetch(url: String?): CoverJpeg? {
        if (url.isNullOrBlank()) return null
        for (candidate in listOf(thumbnailUrl(url), url).distinct()) {
            currentCoroutineContext().ensureActive()
            try {
                val request = Request.Builder().url(candidate).build()
                val raw = artworkCalls.newCall(request).readCoverBytesCancellable(MAX_COVER_BYTES)
                if (raw != null) {
                    currentCoroutineContext().ensureActive()
                    decodeCover(raw)?.let { return it }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                // Retry the original artwork when a CDN thumbnail cannot be decoded.
            }
        }
        return null
    }

    private suspend fun Call.readCoverBytesCancellable(maxBytes: Int): ByteArray? =
        suspendCancellableCoroutine { continuation ->
            // Keep the cancellation hook installed until the response body has also been closed.
            continuation.invokeOnCancellation { cancel() }
            val result = runCatching {
                continuation.context.ensureActive()
                execute().use { response ->
                    continuation.context.ensureActive()
                    if (!response.isSuccessful) return@use null
                    val body = response.body
                    val contentLength = body.contentLength()
                    if (contentLength > maxBytes) return@use null
                    val out = ByteArrayOutputStream(
                        if (contentLength in 1..maxBytes) contentLength.toInt() else COVER_READ_CHUNK_BYTES,
                    )
                    val buffer = ByteArray(COVER_READ_CHUNK_BYTES)
                    var total = 0
                    var exceededLimit = false
                    body.byteStream().use { stream ->
                        while (true) {
                            continuation.context.ensureActive()
                            val count = stream.read(buffer)
                            continuation.context.ensureActive()
                            if (count < 0) break
                            total += count
                            if (total > maxBytes) {
                                exceededLimit = true
                                break
                            }
                            out.write(buffer, 0, count)
                        }
                    }
                    if (exceededLimit) return@use null
                    out.toByteArray()
                }
            }
            if (continuation.isActive) {
                continuation.resumeWith(result)
            }
        }

    companion object {
        private const val MAX_COVER_BYTES = 12 * 1024 * 1024
        private const val COVER_READ_CHUNK_BYTES = 16 * 1024

        private fun normalize(raw: ByteArray): CoverJpeg? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) return null
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1000) options.inSampleSize *= 2
            options.inJustDecodeBounds = false
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            val src = BitmapFactory.decodeByteArray(raw, 0, raw.size, options) ?: return null
            try {
                val orientation = try { ExifInterface(raw.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
                catch (_: IOException) { 1 }
                val transform = Matrix().apply {
                    when (orientation) {
                        2 -> setScale(-1f, 1f)
                        3 -> setRotate(180f)
                        4 -> setScale(1f, -1f)
                        5 -> setValues(floatArrayOf(0f,1f,0f,1f,0f,0f,0f,0f,1f))
                        6 -> setRotate(90f)
                        7 -> setValues(floatArrayOf(0f,-1f,0f,-1f,0f,0f,0f,0f,1f))
                        8 -> setRotate(-90f)
                    }
                }
                val bounds = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
                transform.mapRect(bounds)
                transform.postTranslate(-bounds.left, -bounds.top)
                val (width, height) = scaledSize(bounds.width().roundToInt(), bounds.height().roundToInt())
                transform.postScale(width / bounds.width(), height / bounds.height())
                val dest = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    Canvas(dest).apply {
                        drawColor(Color.WHITE)
                        drawBitmap(src, transform, Paint(Paint.FILTER_BITMAP_FLAG))
                    }
                    val bytes = ByteArrayOutputStream().also { check(dest.compress(Bitmap.CompressFormat.JPEG, 88, it)) }.toByteArray()
                    return validateBaseline(bytes)
                } finally { dest.recycle() }
            } finally { src.recycle() }
        }

        internal fun thumbnailUrl(value: String): String {
            val url = value.toHttpUrlOrNull() ?: return value
            if (url.host != "music.126.net" && !url.host.endsWith(".music.126.net")) return value
            return url.newBuilder().setQueryParameter("param", "500y500").build().toString()
        }

        internal fun scaledSize(width: Int, height: Int): Pair<Int, Int> {
            val scale = minOf(1.0, 500.0 / maxOf(width, height))
            return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
        }

        internal fun validateBaseline(jpeg: ByteArray): CoverJpeg {
            val input = DataInputStream(jpeg.inputStream())
            require(input.readUnsignedShort() == 0xffd8)
            while (true) {
                require(input.readUnsignedByte() == 255)
                var marker = input.readUnsignedByte()
                while (marker == 255) marker = input.readUnsignedByte()
                val length = input.readUnsignedShort() - 2
                require(length >= 0 && marker != 0xc2 && marker != 0xda)
                if (marker == 0xc0) {
                    require(input.readUnsignedByte() == 8)
                    val height = input.readUnsignedShort()
                    val width = input.readUnsignedShort()
                    require(width in 1..500 && height in 1..500 && input.readUnsignedByte() == 3)
                    return CoverJpeg(jpeg, width, height)
                }
                require(input.skipBytes(length) == length)
            }
        }
    }
}
