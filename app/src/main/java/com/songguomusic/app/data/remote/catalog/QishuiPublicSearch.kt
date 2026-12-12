package com.songguomusic.app.data.remote.catalog

import com.songguomusic.app.data.model.CatalogPage
import com.songguomusic.app.data.remote.QishuiBusinessRejection
import com.songguomusic.app.data.remote.qishuiAccountUrl
import com.songguomusic.app.data.remote.qishuiBusinessSuccess
import com.songguomusic.app.data.remote.qishuiSearchResultsWithheld
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal class QishuiSearchResultsWithheld(message: String) : CatalogLoadException(message)

/** Native search IDs and cursors belong to one keyword, category and search screen. */
internal class QishuiPublicSearch<T : Any>(
    private val http: CatalogHttp,
    private val type: String,
    private val label: String,
    private val idOf: (T) -> String,
    private val parse: (JsonObject) -> T?,
    private val suggestFallback: (suspend (query: String, searchId: String, limit: Int) -> List<T>)? = null,
) {
    private class Search<T> {
        val id = UUID.randomUUID().toString()
        val lock = Mutex()
        val rows = mutableListOf<T>()
        val ids = mutableSetOf<String>()
        val cursors = mutableSetOf("0")
        var next: String? = "0"
    }

    private val searches = LinkedHashMap<String, Search<T>>(8, 0.75f, true)
    private val unavailable = if (type == "playlist") "汽水音乐未提供公开歌单搜索结果，可稍后重试或输入「歌单ID:编号」"
        else "汽水音乐未提供公开${label}搜索结果，请稍后重试"
    private fun invalid() = CatalogLoadException("汽水音乐返回的公开${label}搜索资料不完整，请重试")

    suspend fun search(query: String, offset: Int, limit: Int): CatalogPage<T> {
        if (query.length > 512) throw CatalogLoadException("汽水音乐搜索关键词最多 512 个字符")
        if (query.isBlank() || offset !in 0..10_000 || limit !in 1..50) throw invalid()
        val state = synchronized(searches) {
            if (offset == 0) Search<T>().also {
                searches[query] = it
                if (searches.size > 16) searches.remove(searches.keys.first())
            } else searches[query] ?: throw CatalogLoadException("这次汽水音乐搜索已过期，请重新搜索")
        }
        return state.lock.withLock {
            if (offset > state.rows.size) throw invalid()
            while (state.rows.size <= offset) {
                currentCoroutineContext().ensureActive()
                val cursor = state.next ?: break
                if (state.cursors.size > 500) throw invalid()
                val data = try {
                    http.qishuiPublicDirectory("/luna/pc/search/$type", mapOf(
                        "q" to query, "cursor" to cursor, "search_id" to state.id, "search_method" to "input",
                        "debug_params" to "", "from_search_id" to "", "search_scene" to "",
                    ), unavailable)
                } catch (withheld: QishuiSearchResultsWithheld) {
                    val fallback = suggestFallback
                    if (offset == 0 && state.rows.isEmpty() && fallback != null) {
                        val hydrated = try {
                            fallback(query, state.id, limit)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptyList()
                        }.distinctBy(idOf)
                        if (hydrated.isNotEmpty()) {
                            state.rows.addAll(hydrated)
                            hydrated.forEach { state.ids.add(idOf(it)) }
                            state.next = null
                            break
                        }
                    }
                    throw withheld
                }
                val (rows, next) = page(data, cursor)
                val additions = rows.distinctBy(idOf).filter { idOf(it) !in state.ids }
                if (state.rows.size + additions.size > 10_000 || (next != null && next in state.cursors)) throw invalid()
                state.rows.addAll(additions)
                additions.forEach { state.ids.add(idOf(it)) }
                if (next != null) state.cursors.add(next)
                state.next = next
            }
            val end = minOf(offset + limit, state.rows.size)
            CatalogPage(state.rows.subList(offset, end).toList(), end.takeIf { it < state.rows.size || state.next != null })
        }
    }

    private fun page(data: JsonObject, cursor: String): Pair<List<T>, String?> {
        val groups = data["result_groups"] as? JsonArray ?: throw CatalogLoadException(unavailable)
        if (groups.isEmpty()) return emptyList<T>() to null
        val group = groups.filterIsInstance<JsonObject>().singleOrNull { it["id"].primitiveValue() == "${type}s" }
            ?: throw CatalogLoadException(unavailable)
        val rows = group["data"] as? JsonArray ?: throw CatalogLoadException(unavailable)
        val next = group.qishuiPublicCursor(cursor, invalid = ::invalid)
        val items = rows.mapNotNull { row ->
            val entity = (row as? JsonObject)?.get("entity") as? JsonObject ?: throw invalid()
            val raw = entity[type]
            if (raw == null || raw === JsonNull) return@mapNotNull null
            parse(raw as? JsonObject ?: throw invalid()) ?: throw invalid()
        }
        if (rows.isNotEmpty() && items.isEmpty() && next == null) throw CatalogLoadException(unavailable)
        return items to next
    }
}

private fun JsonElement?.primitiveValue() = (this as? JsonPrimitive)?.contentOrNull

internal data class QishuiSugEntity(
    val contentType: String,
    val entityId: String,
    val suggestion: String,
)

internal suspend fun CatalogHttp.qishuiSugEntities(query: String, searchId: String): List<QishuiSugEntity> {
    val root = getAnonymousDirectory(
        qishuiAccountUrl(
            "/luna/pc/sug",
            mapOf(
                "aid" to "386088",
                "app_name" to "luna_pc",
                "version_name" to "3.7.0",
                "version_code" to "30070000",
                "q" to query,
                "sug_scene" to "main",
                "sug_search_id" to searchId,
            ),
        ),
    )
    qishuiBusinessSuccess(root)
    val data = (root["data"] as? JsonObject) ?: root
    val sugs = data["sugs"] as? JsonArray ?: return emptyList()
    return buildList {
        for (raw in sugs) {
            val row = raw as? JsonObject ?: continue
            val contentType = row["content_type"].primitiveValue()?.trim()?.lowercase()
                ?.takeIf(String::isNotEmpty) ?: continue
            val entity = row["entity"] as? JsonObject ?: continue
            val typed = entity[contentType] as? JsonObject ?: continue
            val entityId = typed["id"].primitiveValue()?.trim()?.takeIf(String::isNotEmpty) ?: continue
            val suggestion = row["suggestion"].primitiveValue()?.trim().orEmpty()
            add(QishuiSugEntity(contentType = contentType, entityId = entityId, suggestion = suggestion))
        }
    }
}

internal suspend fun CatalogHttp.qishuiPublicDirectory(path: String, parameters: Map<String, String>, unavailable: String): JsonObject {
    val root = getAnonymousDirectory(qishuiAccountUrl(path, parameters))
    try {
        qishuiBusinessSuccess(root)
    } catch (rejected: QishuiBusinessRejection) {
        throw CatalogLoadException(rejected.message ?: "汽水音乐未接受公开目录请求", rejected)
    } catch (invalid: IllegalStateException) {
        throw CatalogLoadException("汽水音乐返回的公开目录状态无效，请重试", invalid)
    }
    val data = root["data"]?.let { it as? JsonObject ?: throw CatalogLoadException(unavailable) } ?: root
    if (root.qishuiSearchResultsWithheld()) throw QishuiSearchResultsWithheld(unavailable)
    return data
}

internal fun JsonObject.qishuiPublicCursor(cursor: String, inferFromCursor: Boolean = false, invalid: () -> CatalogLoadException): String? {
    val more = when (val flag = this["has_more"]) {
        null, JsonNull -> null
        is JsonPrimitive -> if (flag.isString) throw invalid() else flag.content.toBooleanStrictOrNull() ?: throw invalid()
        else -> throw invalid()
    }
    val next = when (val raw = this["next_cursor"]) {
        null, JsonNull -> null
        is JsonPrimitive -> raw.content.takeIf { value -> value.length <= 8192 && value.none(Char::isISOControl) &&
            (raw.isString || value.isNotEmpty() && value.all { it in '0'..'9' }) } ?: throw invalid()
        else -> throw invalid()
    }
    val continues = more ?: (inferFromCursor && !next.isNullOrBlank() && next != "0" && next != cursor)
    return if (continues) next?.takeIf { it.isNotBlank() && it != cursor } ?: throw invalid() else null
}
