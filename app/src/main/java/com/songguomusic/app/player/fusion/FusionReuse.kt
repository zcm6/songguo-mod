package com.songguomusic.app.player.fusion

import com.songguomusic.app.data.model.PLAYBACK_QUALITY_BITRATE_KEY
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.neteaseServiceId
import com.songguomusic.app.data.model.requestedPlaybackQuality
import com.songguomusic.app.data.model.resolvedPlaybackQuality
import com.songguomusic.app.data.remote.usesDedicatedPlaybackAccount
import java.security.MessageDigest

/**
 * Compute only for the two currently authorized streams. A digest is an identity,
 * never evidence of access. Only a separate account-bound key may ignore CDN rotation.
 */
internal fun fusionReuseKey(a: Song, b: Song, durationUs: Long, accountBound: Boolean = false): String? {
    if (durationUs <= 0L) return null
    val digest = MessageDigest.getInstance("SHA-256")
    // Length-prefix every field. Delimiters can occur in URLs and header values.
    fun field(value: String) {
        val data = value.toByteArray(Charsets.UTF_8)
        digest.update((data.size ushr 24).toByte())
        digest.update((data.size ushr 16).toByte())
        digest.update((data.size ushr 8).toByte())
        digest.update(data.size.toByte())
        digest.update(data)
    }
    field(durationUs.toString())
    for (song in listOf(a, b)) {
        field((song.neteaseServiceId() ?: return null).toString())
        field(if (song.usesDedicatedPlaybackAccount) "dedicated" else "primary")
        field(song.durationMs.toString())
        field(song.requestedPlaybackQuality?.name.orEmpty())
        field(song.resolvedPlaybackQuality?.name ?: return null)
        field(song.platformData[PLAYBACK_QUALITY_BITRATE_KEY].orEmpty())
        val url = neteaseFusionUrl(song) ?: return null
        val file = url.encodedPath.substringAfterLast('/')
        field(if (accountBound && file.isNotBlank()) file else song.remoteStreamUrl ?: return null)
        // OkHttp replaces headers case-insensitively. Ambiguous duplicates
        // would make the effective request depend on map iteration order.
        val headers = song.remoteHeaders.toSortedMap(String.CASE_INSENSITIVE_ORDER)
        if (headers.size != song.remoteHeaders.size) return null
        field(headers.size.toString())
        for ((name, value) in headers) {
            field(name)
            field(value)
        }
    }
    return digest.digest().toHexString()
}

/** Player thread only. Cached bridge samples are shared read-only with the sink. */
internal class FusionReuse {
    // A Hit with a null offer means analysis completed and chose a regular transition.
    // Never insert a timeout, transport failure or cancelled analysis.
    class Hit(val offer: FusionOffer?, private val createdMs: Long) {
        // Reserve room for each digest, map entry, timeline and array headers.
        val bytes = 1024L + (offer?.samples?.size ?: 0) * Float.SIZE_BYTES.toLong()
        fun expired(nowMs: Long): Boolean {
            val lifetimeMs = if (offer == null) 90_000L else 600_000L
            return nowMs - createdMs !in 0L until lifetimeMs
        }
    }

    private val entries = LinkedHashMap<String, Hit>(16, .75f, true)

    fun get(key: String, nowMs: Long): Hit? {
        entries.values.removeAll { it.expired(nowMs) }
        return entries[key]
    }

    fun put(key: String, offer: FusionOffer?, nowMs: Long) {
        if (key.length > 64) return
        entries.remove(key)
        entries.values.removeAll { it.expired(nowMs) }
        val hit = Hit(offer, nowMs)
        val limit = 12L * 1024 * 1024
        if (hit.bytes > limit) return
        var bytes = entries.values.sumOf { it.bytes } + hit.bytes
        val oldest = entries.values.iterator()
        while (entries.size >= 16 || bytes > limit) {
            bytes -= oldest.next().bytes
            oldest.remove()
        }
        entries[key] = hit
    }

    fun clear() = entries.clear()
}
