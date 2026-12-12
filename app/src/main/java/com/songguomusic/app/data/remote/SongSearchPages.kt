package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.model.Song
import com.songguomusic.app.data.model.isQishuiCatalogId
import com.songguomusic.app.data.remote.catalog.CatalogLoadException
import com.songguomusic.app.data.remote.catalog.checkKugouCatalogResponse
import com.songguomusic.app.data.remote.catalog.parseKugouCatalogReferences
import com.songguomusic.app.data.remote.catalog.parseQqCatalogSong
import com.songguomusic.app.data.remote.catalog.qqCatalogResponseData
import com.songguomusic.app.data.remote.catalog.requireNeteaseCatalogSuccess
import java.security.MessageDigest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement

private fun invalidPage(source: MusicSource) = CatalogLoadException("${source.displayName}返回的歌曲搜索结果不完整，请重试")

private fun JsonObject.obj(key: String) = this[key] as? JsonObject
private fun JsonObject.text(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)
}

private fun JsonObject.count(key: String, source: MusicSource): Int? {
    if (key !in this) return null
    return text(key)?.toIntOrNull()?.takeIf { it >= 0 } ?: throw invalidPage(source)
}
private fun JsonObject.flag(key: String, source: MusicSource): Boolean? {
    if (key !in this) return null
    return when (text(key)) {
        "1", "true" -> true
        "0", "false" -> false
        else -> throw invalidPage(source)
    }
}

/** Offsets belong to the provider. Invalid, repeated and unrenderable rows still occupy positions. */
private fun <T> searchPage(
    source: MusicSource,
    items: List<T>,
    rawCount: Int,
    offset: Int,
    limit: Int,
    total: Int? = null,
    hasMore: Boolean? = null,
    cursor: Int? = null,
    numberedPage: Boolean = false,
): CatalogPage<T> {
    val skipped = if (numberedPage) (offset % limit).coerceAtMost(rawCount) else 0
    val consumed = rawCount - skipped
    val rowEnd = offset.toLong() + consumed
    if (hasMore == false && consumed == 0 && total != null && rowEnd < total) throw invalidPage(source)
    val more = hasMore ?: when {
        cursor != null -> true
        total != null -> rowEnd < total
        else -> rawCount >= limit
    }
    val next = if (more) {
        // QQ and Kugou accept page numbers. A short but non-final page still advances a full slot.
        val end = when {
            cursor != null -> cursor.toLong()
            rawCount == 0 -> throw invalidPage(source)
            numberedPage -> (offset.toLong() / limit + 1) * limit
            else -> rowEnd
        }
        if (end <= offset || end > Int.MAX_VALUE) throw invalidPage(source)
        end.toInt()
    } else null
    if (consumed > 0 && items.isEmpty() && next == null) throw invalidPage(source)
    return CatalogPage(items, next, total)
}

internal fun parseNeteaseSongSearchPage(root: JsonObject, offset: Int, limit: Int, json: Json): CatalogPage<NeteaseSong> {
    val source = MusicSource.NETEASE
    requireNeteaseCatalogSuccess(root)
    val result = root.obj("result") ?: throw invalidPage(source)
    val total = result.count("songCount", source)
    val rows = result["songs"] as? JsonArray ?: if ("songs" !in result && total == 0) JsonArray(emptyList())
        else throw invalidPage(source)
    val songs = rows.mapNotNull { row ->
        if (row !is JsonObject) return@mapNotNull null
        try {
            json.decodeFromJsonElement<NeteaseSong>(row).takeIf { it.id > 0 && it.name.isNotBlank() }
        } catch (_: SerializationException) {
            null
        }
    }
    return searchPage(source, songs, rows.size, offset, limit, total, result.flag("hasMore", source))
}

internal fun parseQqSongSearchPage(root: JsonObject, offset: Int, limit: Int): CatalogPage<Song> {
    val source = MusicSource.QQ
    val data = qqCatalogResponseData(root)
    val bucket = data.obj("body")?.obj("song") ?: throw invalidPage(source)
    val rows = bucket["list"] as? JsonArray ?: throw invalidPage(source)
    val songs = rows.drop(offset % limit).mapNotNull { (it as? JsonObject)?.let(::parseQqCatalogSong) }
    val meta = data.obj("meta")
    val total = meta?.count("sum", source) ?: bucket.count("totalnum", source)
    val nextPage = meta?.count("nextpage", source)
    val next = nextPage?.takeIf { it > 0 }?.let { number ->
        ((number - 1L) * limit).takeIf { it <= Int.MAX_VALUE }?.toInt() ?: throw invalidPage(source)
    }
    val hasMore = total?.let { (offset - offset % limit).toLong() + rows.size < it }
        ?: false.takeIf { nextPage == 0 }
    if (hasMore == true && nextPage == 0) throw invalidPage(source)
    return searchPage(source, songs, rows.size, offset, limit, total, hasMore, next, numberedPage = true)
}

internal fun parseKugouSongSearchPage(root: JsonObject, offset: Int, limit: Int): CatalogPage<Song> {
    val source = MusicSource.KUGOU
    checkKugouCatalogResponse(root)
    val data = root.obj("data") ?: throw invalidPage(source)
    val rows = data["lists"] as? JsonArray ?: throw invalidPage(source)
    val songs = rows.drop(offset % limit).mapNotNull { (it as? JsonObject)?.let(::kugouSearchSong) }
    return searchPage(source, songs, rows.size, offset, limit, data.count("total", source), numberedPage = true)
}

private val kugouHtmlTag = Regex("<[^>]*>")
private fun cleanKugouText(value: String?) = value.orEmpty().replace(kugouHtmlTag, "")
    .replace("&amp;", "&").replace("&quot;", "\"").trim()

private fun kugouSearchSong(item: JsonObject): Song? {
    val audioInfo = item.obj("audio_info")
    fun resource(vararg keys: String): String? = item.text(*keys) ?: audioInfo?.text(*keys)
    val hash = resource("FileHash", "filehash", "file_hash", "hash_128", "Hash_128", "hash", "Hash") ?: return null
    val title = stripAudioFileExtension(cleanKugouText(item.text("SongName"))).takeIf(String::isNotBlank) ?: return null
    val catalog = parseKugouCatalogReferences(item)
    val albumId = item.text("AlbumID").orEmpty()
    return Song(
        id = item.text("MixSongID")?.toLongOrNull() ?: item.text("ID")?.toLongOrNull() ?: searchStableId("KUGOU:$hash"),
        title = title,
        artist = cleanKugouText(item.text("SingerName")),
        album = cleanKugouText(item.text("AlbumName")),
        albumId = albumId.toLongOrNull() ?: searchStableId("KUGOU_ALBUM:$albumId"),
        durationMs = (item.text("Duration")?.toLongOrNull() ?: 0L) * 1_000L,
        path = null, dateAddedSec = 0, track = 0, source = MusicSource.KUGOU, remoteId = hash,
        catalogArtists = catalog.artists, catalogAlbum = catalog.album,
        remoteArtworkUrl = item.text("Image")?.replace("{size}", "500")?.replaceFirst(Regex("^http://"), "https://"),
        platformData = buildMap {
            put("album_id", albumId)
            put("hash", hash)
            put("file_hash", hash)
            item.text("MixSongID", "mixsongid", "AlbumAudioID", "album_audio_id", "Audioid", "EMixSongID")
                ?.let { put("album_audio_id", it) }
            resource("SQFileHash", "sqfilehash", "sq_hash", "hash_flac", "sqhash", "SQHash", "Hash_flac")?.let { put("sq_hash", it) }
            resource("HQFileHash", "hqfilehash", "hq_hash", "hash_320", "320hash", "HQHash", "Hash_320")?.let { put("hq_hash", it) }
            resource("ResFileHash", "resfilehash", "res_hash", "hash_high", "hash_hires", "Hash_high")?.let { put("res_hash", it) }
            item.obj("trans_param")?.text("ogg_320_hash")?.let { put("ogg_320_hash", it) }
            item.obj("trans_param")?.text("ogg_128_hash")?.let { put("ogg_128_hash", it) }
            item.text("Privilege", "privilege")?.let { put("privilege", it) }
            item.text("Fee", "fee")?.let { put("fee", it) }
        },
    )
}

internal fun JsonObject.qishuiSearchResultsWithheld(): Boolean = listOfNotNull(this, obj("data")).any { envelope ->
    val flag = envelope.obj("extra")?.get("empty_search")
    if (flag == null || flag === JsonNull) false else when ((flag as? JsonPrimitive)?.contentOrNull) {
        "0", "false" -> false
        "1", "true" -> true
        else -> throw CatalogLoadException("汽水音乐返回的搜索状态无效，请重试")
    }
}

internal fun parseQishuiSongSearchPage(root: JsonObject, offset: Int, limit: Int): CatalogPage<Song> {
    val source = MusicSource.QISHUI
    try {
        qishuiBusinessSuccess(root)
    } catch (rejected: QishuiBusinessRejection) {
        throw CatalogLoadException(rejected.message ?: "汽水音乐未接受单曲搜索请求", rejected)
    } catch (invalid: IllegalStateException) {
        throw CatalogLoadException("汽水音乐返回的单曲搜索状态无效，请重试", invalid)
    }
    if (root.qishuiSearchResultsWithheld()) throw CatalogLoadException("汽水音乐未提供单曲搜索结果，请稍后重试")
    val data = root.obj("data") ?: throw invalidPage(source)
    val rows = data["list"] as? JsonArray ?: throw invalidPage(source)
    val songs = rows.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        if ("source" in item && item.text("source") != "qishui") return@mapNotNull null
        if ("media_type" in item && item.text("media_type") != "music") return@mapNotNull null
        val id = (item["item_id"] as? JsonPrimitive)?.contentOrNull?.takeIf(::isQishuiCatalogId) ?: return@mapNotNull null
        val title = (item["title"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val albumId = item.text("collection_id").orEmpty()
        val seconds = item.text("duration")?.toLongOrNull()?.takeIf { it in 0..Long.MAX_VALUE / 1_000 } ?: 0L
        // The search contract supplies catalog metadata only. Keep playback transport out of saved rows.
        Song(
            id = searchStableId("QISHUI:$id"),
            title = title,
            artist = item.obj("author_info")?.text("name").orEmpty(),
            album = item.text("collection_name").orEmpty(),
            albumId = searchStableId("QISHUI_ALBUM:$albumId"),
            durationMs = seconds * 1_000L,
            path = null, dateAddedSec = 0, track = 0, source = source, remoteId = id,
            remoteArtworkUrl = item.text("cover_url"),
        )
    }
    val pagination = JsonObject(root + data)
    val hasMore = pagination.flag("has_more", source)
    val cursorKey = listOf("next_real_offset", "next_offset", "next_cursor").firstOrNull { it in pagination }
    val cursor = when {
        hasMore == false -> null
        cursorKey != null -> pagination.count(cursorKey, source)
        else -> pagination.count("real_offset", source)?.takeIf { it > offset }
    }
    return searchPage(source, songs, rows.size, offset, limit, pagination.count("total", source), hasMore, cursor)
}

// These are the original local fallback IDs; stored queues and artwork caches depend on them.
internal fun searchStableId(value: String): Long {
    val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    var result = 0L
    for (index in 0 until 8) result = (result shl 8) or (bytes[index].toLong() and 0xff)
    return result and Long.MAX_VALUE
}
