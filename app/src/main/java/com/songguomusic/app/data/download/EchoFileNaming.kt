package com.songguomusic.app.data.download

import java.util.Locale

object EchoFileNaming {
    private val invalid = Regex("""[\x00-\x1f<>:"/\\|?*\s]+""")
    private val reserved = Regex("""(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\..*)?$""")

    fun build(title: String, artist: String, extension: String): String {
        val ext = extension.removePrefix(".").lowercase(Locale.ROOT)
        require(ext.matches(Regex("[a-z0-9]{1,12}")))
        fun clean(text: String) = invalid.replace(text, " ").trim(' ', '.')
        val name = clean(title).ifEmpty { "unknown" }
        val artists = clean(artist.replace(Regex("""\s*/\s*"""), "、"))
        var stem = if (artists.isEmpty()) name else "$name - $artists"
        if (reserved.matches(stem)) stem = "_$stem"
        val points = stem.codePoints().limit(80).toArray()
        stem = String(points, 0, points.size).trimEnd(' ', '.', '-', '、')
        while (stem.toByteArray().size + ext.length + 1 > 255) {
            stem = stem.substring(0, stem.offsetByCodePoints(stem.length, -1))
        }
        return stem.trimEnd(' ', '.', '-', '、').ifEmpty { "unknown" } + "." + ext
    }
}
