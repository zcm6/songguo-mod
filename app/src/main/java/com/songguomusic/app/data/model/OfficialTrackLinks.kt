package com.songguomusic.app.data.model

private val missingQqMids = setOf("null", "undefined", "true", "false")

internal fun isQishuiCatalogId(id: String): Boolean =
    id.length in 1..32 && id.all { it in '0'..'9' } && id.any { it != '0' }

/** The explicit QQ song-page action uses its native recording MID. */
internal fun Song.officialTrackUrl(): String? = when (source) {
    MusicSource.QQ -> qqSongIdentifiers().mid?.takeUnless { it.lowercase() in missingQqMids }?.let { mid ->
        "https://y.qq.com/n/ryqq/songDetail/$mid"
    }
    else -> null
}
