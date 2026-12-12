package com.songguomusic.app.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.mp4.PsshAtomUtil
import java.nio.ByteBuffer
import java.util.UUID

/**
 * Media3's progressive MP4 extractor handles timing, seeking, gapless playback and AAC.
 * Supply the non-fragmented CENC sample metadata it doesn't emit. Encrypted payloads go
 * straight to the normal sample queue and Android's temporary MediaDrm session.
 */
@UnstableApi
internal class AuthorizedAacExtractor : Extractor {
    private val mp4 = Mp4Extractor()
    private var index: QishuiCencIndex? = null
    private var remaining = 0
    private var packetSize = 0
    private val header = ParsableByteArray(ByteArray(17))

    override fun sniff(input: ExtractorInput) = mp4.sniff(input)

    override fun init(output: ExtractorOutput) {
        mp4.init(object : ForwardingExtractorOutput(output) {
            override fun track(id: Int, type: Int): TrackOutput {
                if (type != C.TRACK_TYPE_AUDIO) invalid()
                val table = index ?: invalid()
                return EncryptedAudio(output.track(id, type), table)
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (index == null) {
            try {
                index = readIndex(input)
            } catch (_: IllegalArgumentException) {
                invalid()
            } finally {
                input.resetPeekPosition()
            }
        }
        return mp4.read(input, seekPosition)
    }

    private fun readIndex(input: ExtractorInput): QishuiCencIndex {
        val knownLength = input.length != C.LENGTH_UNSET.toLong()
        val effectiveFileSize = if (knownLength) input.length else QishuiCencIndex.MAX_LENGTH
        if (input.position != 0L || effectiveFileSize !in 12..QishuiCencIndex.MAX_LENGTH) invalid()
        val headerLimit = minOf(effectiveFileSize, QishuiCencIndex.MAX_HEADER.toLong())
        val prefix = ByteArray(8)
        val extSizeBytes = ByteArray(8)
        repeat(32) {
            val start = input.peekPosition
            input.peekFully(prefix, 0, 8)
            val rawSize = ByteBuffer.wrap(prefix).int.toLong() and 0xFFFFFFFFL
            val type = String(prefix, 4, 4, Charsets.US_ASCII)
            val headerLen: Long
            val boxSize: Long
            if (rawSize == 1L) {
                input.peekFully(extSizeBytes, 0, 8)
                boxSize = ByteBuffer.wrap(extSizeBytes).long
                headerLen = 16L
            } else {
                boxSize = rawSize
                headerLen = 8L
            }
            if (boxSize < headerLen || start + boxSize > headerLimit) invalid()
            when (type) {
                "ftyp", "free", "skip", "wide", "meta", "udta", "uuid" -> {
                    val advance = boxSize - headerLen
                    if (advance > Int.MAX_VALUE) invalid()
                    input.advancePeekPosition(advance.toInt())
                }
                "moov" -> {
                    if (headerLen != 8L || boxSize > QishuiCencIndex.MAX_HEADER) invalid()
                    val sizeInt = boxSize.toInt()
                    val movie = prefix.copyOf(sizeInt)
                    input.peekFully(movie, 8, sizeInt - 8)
                    return QishuiCencIndex.parse(movie, start, effectiveFileSize)
                }
                else -> invalid()
            }
        }
        invalid()
    }

    override fun seek(position: Long, timeUs: Long) {
        remaining = 0
        packetSize = 0
        mp4.seek(position, timeUs)
    }

    override fun release() {
        index = null
        mp4.release()
    }

    private inner class EncryptedAudio(
        val target: TrackOutput,
        val table: QishuiCencIndex,
    ) : TrackOutput {
        private val crypto = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CTR, table.keyId, 0, 0)
        private val headerSize = 1 + table.ivSize

        override fun format(format: Format) {
            if (format.sampleMimeType != MimeTypes.AUDIO_AAC || format.drmInitData != null ||
                format.initializationData.isEmpty() || format.sampleRate <= 0 || format.channelCount <= 0
            ) invalid()
            val id = ByteBuffer.wrap(table.keyId).let { UUID(it.long, it.long) }
            val pssh = PsshAtomUtil.buildPsshAtom(C.COMMON_PSSH_UUID, arrayOf(id), ByteArray(0))
            val scheme = DrmInitData.SchemeData(C.CLEARKEY_UUID, MimeTypes.AUDIO_MP4, pssh)
            target.format(format.buildUpon().setDrmInitData(DrmInitData(C.CENC_TYPE_cenc, scheme)).build())
        }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            if (sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN || input !is ExtractorInput) invalid()
            if (remaining == 0) {
                val i = try { table.sampleAt(input.position) } catch (_: IllegalArgumentException) { invalid() }
                packetSize = table.size(i)
                remaining = packetSize
                table.writeHeader(i, header.data)
                header.setPosition(0)
                target.sampleData(header, headerSize, TrackOutput.SAMPLE_DATA_PART_ENCRYPTION)
            }
            if (length != remaining) invalid()
            val count = target.sampleData(input, length, false, sampleDataPart)
            if (count !in 1..remaining) invalid()
            remaining -= count
            return count
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = invalid()

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            if (cryptoData != null || remaining != 0 || packetSize != size || size == 0 || offset != 0) invalid()
            target.sampleMetadata(timeUs, flags or C.BUFFER_FLAG_ENCRYPTED, size + headerSize, 0, crypto)
            packetSize = 0
        }
    }

    private fun invalid(): Nothing = throw ParserException.createForUnsupportedContainerFeature(
        "汽水音乐未提供可由系统授权播放的标准加密 AAC 音频",
    )
}
