package com.songguomusic.app.util

import java.net.URLDecoder
import java.security.MessageDigest

internal fun md5Bytes(value: String): ByteArray =
    MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))

internal fun md5Hex(value: String): String =
    md5Bytes(value).joinToString("") { "%02x".format(it) }

internal fun stableSha256Id(value: String): Long {
    val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    var result = 0L
    for (index in 0 until 8) result = (result shl 8) or (bytes[index].toLong() and 0xff)
    return result and Long.MAX_VALUE
}

internal fun parseUrlDecodedCookieMap(cookie: String): Map<String, String> = buildMap {
    cookie.split(';').forEach { segment ->
        val index = segment.indexOf('=')
        if (index <= 0) return@forEach
        val key = segment.substring(0, index).trim()
        val rawValue = segment.substring(index + 1).trim()
        val decoded = if ('%' in rawValue) {
            runCatching { URLDecoder.decode(rawValue.replace("+", "%2B"), "UTF-8") }.getOrDefault(rawValue)
        } else {
            rawValue
        }
        put(key, decoded)
    }
}
