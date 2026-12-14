package com.songguomusic.app.player.fusion

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream

/** Blocking, single-owner cache. Use a dedicated app-private cache directory on an IO worker.
 * Authorization and rendition checks belong to the caller, including on hits. */
internal class FusionDiskCache(private val directory: File) {
    private var limit = 0L
    private var lastAccess = 0L

    @Synchronized
    fun setLimitMb(mb: Int) {
        limit = mb.coerceIn(0, 512) * 1024L * 1024L
        try {
            trim(limit)
        } catch (_: Exception) {
            // Storage is optional. A disabled cache still rejects all future reads.
        }
    }

    @Synchronized
    fun clear() {
        try {
            trim(0L)
        } catch (_: Exception) {
            // The OS may have removed the directory between listing and deletion.
        }
    }

    @Synchronized
    fun read(key: String): FusionOffer? {
        if (limit == 0L || !KEY.matches(key)) return null
        val file = File(directory, "$key.mix")
        return try {
            if (!file.isFile) return null
            val size = file.length()
            require(size in V4_OVERHEAD..minOf(limit, OVERHEAD + MAX_SAMPLES * 4L))
            val crc = checksum(key)
            val offer = DataInputStream(CheckedInputStream(file.inputStream(), crc)).use { input ->
                require(input.readInt() == MAGIC)
                val version = input.readInt()
                val header = when (version) {
                    4 -> V4_OVERHEAD
                    5 -> V5_OVERHEAD
                    VERSION -> OVERHEAD
                    else -> error("未知混音缓存版本")
                }
                val count = input.readInt()
                require(count in 4..MAX_SAMPLES && count % 2 == 0 && size == header + count * 4L)
                val time = FusionTimeline(
                    input.readLong(), input.readLong(), input.readLong(), input.readLong(),
                    input.readDouble(), input.readDouble(), input.readInt(),
                    if (version == 4) 0L else input.readLong(),
                )
                val layers = if (version >= 6) {
                    FusionLayers(input.readInt(), input.readInt(), input.readInt()).takeUnless { it == NO_LAYERS }
                } else null
                require(valid(time, count, layers))
                // Only the returned PCM and one small transfer buffer are allocated.
                val samples = try {
                    FloatArray(count)
                } catch (_: OutOfMemoryError) {
                    return null
                }
                val bytes = ByteArray(BLOCK)
                val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                for (pos in 0 until count step floats.capacity()) {
                    val n = minOf(count - pos, floats.capacity())
                    input.readFully(bytes, 0, n * 4)
                    floats.clear()
                    floats.get(samples, pos, n)
                }
                val actual = crc.value.toInt()
                require(input.readInt() == actual && input.read() == -1)
                require(samples.all { it in -1f..1f })
                FusionOffer(time, samples, layers)
            }
            touch(file)
            offer
        } catch (_: Exception) {
            try { file.delete() } catch (_: SecurityException) { }
            null
        }
    }

    @Synchronized
    fun write(key: String, offer: FusionOffer) {
        val samples = offer.samples
        val size = OVERHEAD + samples.size * 4L
        if (size > limit || !KEY.matches(key) || !valid(offer.time, samples.size, offer.layers)) return
        if (!samples.all { it in -1f..1f }) return
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return
            if (!trim(limit - size)) return
            val file = File(directory, "$key.mix")
            val tmp = File(directory, "$key.part")
            try {
                val crc = checksum(key)
                DataOutputStream(CheckedOutputStream(tmp.outputStream(), crc)).use { output ->
                    output.writeInt(MAGIC)
                    output.writeInt(VERSION)
                    output.writeInt(samples.size)
                    with(offer.time) {
                        output.writeLong(startUs)
                        output.writeLong(durationUs)
                        output.writeLong(resumeUs)
                        output.writeLong(lengthUs)
                        output.writeDouble(bpmA)
                        output.writeDouble(bpmB)
                        output.writeInt(splitBeat)
                        output.writeLong(nativeSplitUs)
                    }
                    with(offer.layers ?: NO_LAYERS) {
                        output.writeInt(firstMs)
                        output.writeInt(lastMs)
                        output.writeInt(dualMs)
                    }
                    val bytes = ByteArray(BLOCK)
                    val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    for (pos in samples.indices step floats.capacity()) {
                        val n = minOf(samples.size - pos, floats.capacity())
                        floats.clear()
                        floats.put(samples, pos, n)
                        output.write(bytes, 0, n * 4)
                    }
                    output.writeInt(crc.value.toInt())
                }
                Files.move(tmp.toPath(), file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                touch(file)
            } finally {
                tmp.delete()
            }
        } catch (_: Exception) {
            // Failed publication must not abort playback or leave a partial hit.
        }
    }

    private fun touch(file: File) {
        lastAccess = maxOf(System.currentTimeMillis(), lastAccess + 1L)
        file.setLastModified(lastAccess)
    }

    private fun trim(budget: Long): Boolean {
        if (!directory.exists()) return true
        val files = directory.listFiles() ?: return false
        var used = 0L
        val entries = files.filter { file ->
            if (!file.isFile || !KEY.matches(file.nameWithoutExtension)) return@filter false
            if (file.extension == "part" && file.delete()) return@filter false
            if (file.extension != "mix" && file.extension != "part") return@filter false
            used += file.length()
            true
        }
        if (budget > 0L && used <= budget) return true
        for (file in entries.sortedBy { it.lastModified() }) {
            if (budget > 0L && used <= budget) break
            val length = file.length()
            if (file.delete()) used -= length
        }
        return used <= budget
    }

    private companion object {
        const val MAGIC = 0x5347464D
        const val VERSION = 6
        const val V4_OVERHEAD = 68L
        const val V5_OVERHEAD = V4_OVERHEAD + 8L // native split
        const val OVERHEAD = V5_OVERHEAD + 12L // three measured layer times
        val NO_LAYERS = FusionLayers(-1, -1, -1)
        const val MAX_SAMPLES = 32 * 48_000 * 2
        const val BLOCK = 64 * 1024
        val KEY = Regex("[a-f0-9]{64}")

        // Bind the file to its key without storing any source identifiers in the payload.
        fun checksum(key: String) = CRC32().apply { update(key.toByteArray(Charsets.US_ASCII)) }

        fun valid(t: FusionTimeline, count: Int, layers: FusionLayers?) =
            count in 4..MAX_SAMPLES && count % 2 == 0 &&
            t.startUs in 1L until t.durationUs && t.durationUs <= 86_400_000_000L &&
            t.resumeUs in 1L..32_000_000L && t.lengthUs == count * 1_000_000L / 96_000L &&
            (t.native || (t.bpmA in 60.0..170.0 && t.bpmB in 60.0..170.0)) && t.valid &&
            (layers == null || (layers.firstMs >= 0 && layers.firstMs < layers.lastMs &&
                layers.lastMs <= (t.lengthUs + 999L) / 1_000L &&
                layers.dualMs in 0..(layers.lastMs - layers.firstMs)))
    }
}
