package com.songguomusic.app.data.model

import java.util.Base64

/**
 * Short-lived ticket for one online rendition. Its only consumer is Android's
 * temporary MediaDrm session. No offline license, decrypted file or key export.
 * The grant field format follows Shanhai soda 0.4.11 (assets/licenses/Shanhai-soda-MIT.txt).
 */
class QishuiPlaybackSession private constructor(
    private val item: String,
    private val stream: String,
    private val keyId: String,
    private val wrapped: String,
    private val untilMs: Long,
) {
    override fun toString() = "QishuiPlaybackSession(redacted)"

    internal fun matches(mediaId: String, url: String?): Boolean =
        item == mediaId && stream == url && System.currentTimeMillis() < untilMs

    /** Answer only a temporary, single-key system request for the exact authorized item. */
    internal fun respond(mediaId: String, url: String?, kid: String): ByteArray? {
        if (!matches(mediaId, url) || kid != keyId) return null
        val bytes = readGrant(wrapped) ?: return null
        return try {
            val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            """{"keys":[{"kty":"oct","kid":"$kid","k":"$encoded"}],"type":"temporary"}""".toByteArray()
        } finally {
            bytes.fill(0)
        }
    }

    internal companion object {
        fun forResponse(song: Song, url: String, kid: String, authorization: String, expiresAtMs: Long): QishuiPlaybackSession? {
            val now = System.currentTimeMillis()
            if (song.source != MusicSource.QISHUI || song.remoteId.isNullOrBlank() || expiresAtMs <= now) return null
            if (!kid.matches(Regex("[0-9a-fA-F]{32}")) || kid.all { it == '0' }) return null
            val id = ByteArray(16) { kid.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val keyId = Base64.getUrlEncoder().withoutPadding().encodeToString(id)
            val checked = readGrant(authorization) ?: return null
            checked.fill(0)
            return QishuiPlaybackSession(song.stableKey, url, keyId, authorization, minOf(expiresAtMs, now + 60 * 60_000L))
        }

        private fun readGrant(field: String): ByteArray? {
            if (field.length !in 48..4096) return null
            val packed = try { Base64.getDecoder().decode(field) } catch (_: IllegalArgumentException) { return null }
            try {
                val padding = (packed[0].toInt() xor packed[1].toInt() xor packed[2].toInt()) - 48
                if (padding < 0 || packed.size - padding < 34) return null
                for (i in 32 downTo 0) {
                    val mask = when (i) {
                        0 -> 250
                        1 -> 85
                        else -> packed[i - 1].toInt() and 255
                    }
                    val value = ((packed[i + 1].toInt() and 255) xor mask) - Integer.bitCount(i) - 21
                    packed[i + 1] = (if (value < 0) value + 255 else value).toByte()
                }
                val extra = packed[1].toInt().toChar().digitToIntOrNull(36) ?: return null
                if (packed.size - padding - extra != 34) return null
                for (offset in 2..33) if (packed[offset].toInt().toChar().digitToIntOrNull(16) == null) return null
                return ByteArray(16) { index ->
                    val start = 2 + index * 2
                    (packed[start].toInt().toChar().digitToInt(16) * 16 +
                        packed[start + 1].toInt().toChar().digitToInt(16)).toByte()
                }
            } finally {
                packed.fill(0)
            }
        }
    }
}
