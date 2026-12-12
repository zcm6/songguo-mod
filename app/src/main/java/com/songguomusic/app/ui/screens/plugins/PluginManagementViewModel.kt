package com.songguomusic.app.ui.screens.plugins

import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.songguomusic.app.data.plugins.MusicPluginRepository
import com.songguomusic.app.data.remote.RemoteMusicRepository
import com.songguomusic.app.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class PluginPage(
    val title: String,
    val method: String,
    val arguments: JsonObject = JsonObject(emptyMap()),
    val payload: JsonElement = JsonNull,
)

internal data class PluginManagementState(
    val pluginId: String? = null,
    val capabilities: Set<String> = emptySet(),
    val account: JsonObject? = null,
    val pages: List<PluginPage> = emptyList(),
    val loading: Boolean = false,
    val operation: String? = null,
    val togglingPlugin: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val liked: Map<String, Boolean> = emptyMap(),
    val playlistChoices: List<JsonObject>? = null,
    val addTrack: JsonObject? = null,
    val settingsRevision: Int = 0,
    val loginInProgress: Boolean = false,
    val loginRevision: Long = 0L,
) {
    val canGoBack: Boolean get() = pluginId != null
    val page: PluginPage? get() = pages.lastOrNull()
}

@HiltViewModel
internal class PluginManagementViewModel @Inject constructor(
    val repository: MusicPluginRepository,
    private val remoteMusicRepository: RemoteMusicRepository,
    private val playerController: PlayerController,
) : ViewModel() {
    val plugins = repository.store.plugins
    private val _state = MutableStateFlow(PluginManagementState())
    val state = _state.asStateFlow()
    private var navigationJob: Job? = null
    private var operationJob: Job? = null
    private var retiringOperation: Job? = null
    private var navigationRevision = 0L
    private var operationRevision = 0L
    private var initialized = false
    private var likeMutationSequence = 0L
    private val likeMutations = mutableMapOf<String, Pair<Long, Boolean>>()

    fun initialize() {
        if (initialized) return
        operate("正在准备插件") {
            repository.initialize()
            initialized = true
        }
    }

    fun dismissMessage() { _state.update { it.copy(error = null, notice = null) } }

    fun leaveSection() {
        navigationRevision++
        navigationJob?.cancel()
        cancelOperation()
        _state.update { it.copy(loading = false, operation = null, togglingPlugin = false, loginInProgress = false,
            addTrack = null, playlistChoices = null) }
    }

    fun resetNavigation() {
        leaveSection()
        _state.value = PluginManagementState()
    }

    override fun onCleared() {
        leaveSection()
        super.onCleared()
    }

    fun back() {
        navigationJob?.cancel()
        navigationRevision++
        _state.update {
            if (it.pages.isNotEmpty()) it.copy(pages = it.pages.dropLast(1), loading = false, error = null)
            else PluginManagementState(operation = it.operation, togglingPlugin = it.togglingPlugin)
        }
    }

    fun select(id: String, refreshAccount: Boolean = true, onReady: (() -> Unit)? = null) {
        val previousNavigation = navigationJob
        previousNavigation?.cancel()
        val previousOperation = cancelOperation()
        val revision = ++navigationRevision
        _state.value = PluginManagementState(pluginId = id, loading = true)
        navigationJob = viewModelScope.launch {
            try {
                previousNavigation?.join()
                previousOperation?.join()
                repository.initialize()
                val plugin = plugins.value.firstOrNull { it.manifest.id == id } ?: error("插件已移除")
                val capabilities = if (plugin.enabled) repository.capabilities(id) else emptySet()
                val account = if ("account" in capabilities && refreshAccount) readAccount(id) else repository.accountSnapshot(id)
                if (revision == navigationRevision) {
                    _state.update { it.copy(capabilities = capabilities, account = account, loading = false) }
                    onReady?.invoke()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { if (revision == navigationRevision) _state.update { it.copy(loading = false, error = readableError(error)) } }
        }
    }

    fun setEnabled(id: String, enabled: Boolean) =
        operate(if (enabled) "正在启用" else "正在停用", togglingPlugin = true) { revision ->
            val navigationAtToggle = navigationRevision
            try {
                repository.setEnabled(id, enabled)
            } finally {
                if (revision == operationRevision && navigationAtToggle == navigationRevision && _state.value.pluginId == id) {
                    val installed = plugins.value.firstOrNull { it.manifest.id == id && it.enabled }
                    val capabilities = installed?.capabilities.orEmpty()
                    val account = installed?.let { repository.accountSnapshot(id) }
                    _state.update { it.copy(capabilities = capabilities, account = account) }
                }
            }
            if (enabled && navigationAtToggle == navigationRevision && _state.value.pluginId == id &&
                "account" in _state.value.capabilities) {
                val account = readAccount(id)
                if (revision == operationRevision && navigationAtToggle == navigationRevision) {
                    _state.update { it.copy(account = account) }
                }
            }
        }

    fun install(uri: Uri) = operate("正在导入插件") {
        val installed = repository.store.install(uri)
        _state.update { it.copy(notice = "已导入 ${installed.manifest.name}，可在列表中启用") }
    }

    fun installRepository(input: String) = operate("正在下载插件") {
        val installed = repository.store.installRepository(input)
        _state.update { it.copy(notice = "已安装 ${installed.manifest.name}，可在列表中启用") }
    }

    fun remove(id: String) = operate("正在移除插件") {
        repository.close(id)
        repository.store.remove(id)
        if (_state.value.pluginId == id) _state.update { PluginManagementState(operation = it.operation) }
    }

    fun saveSetting(id: String, key: String, value: String) = operate("正在保存设置") {
        repository.setSetting(id, key, value)
        _state.update { it.copy(notice = "设置已保存", settingsRevision = it.settingsRevision + 1) }
    }

    fun signIn() {
        val id = _state.value.pluginId ?: return
        if ("signIn" !in _state.value.capabilities) {
            _state.update { it.copy(notice = "此音源可直接使用") }
            return
        }
        operate("正在登录") { revision ->
            _state.update { it.copy(loginInProgress = true, loginRevision = revision) }
            try {
                if (id == "netease") {
                    val method = repository.store.setting(id, "loginMethod").trim().lowercase()
                    if (method.isBlank() || (Build.VERSION.SDK_INT < 28 && method == "web")) {
                        repository.setSetting(id, "loginMethod", if (Build.VERSION.SDK_INT >= 28) "web" else "qr")
                    }
                }
                repository.signIn(id)
                val account = repository.accountSnapshot(id)
                if (revision == operationRevision && _state.value.pluginId == id) {
                    _state.update { it.copy(account = account, notice = if (account != null) "登录完成，个人内容已接入首页与音乐库" else "未取得登录账号，请重试") }
                }
            } finally {
                if (revision == operationRevision) _state.update { it.copy(loginInProgress = false) }
            }
        }
    }

    fun loginSource(id: String) {
        select(id, refreshAccount = false) {
            if (repository.isSignedIn(id)) _state.update { it.copy(notice = "此音源已登录") }
            else signIn()
        }
    }

    fun logoutSource(id: String) {
        select(id, refreshAccount = false, onReady = ::signOut)
    }

    fun signOut() {
        val id = _state.value.pluginId ?: return
        operate("正在退出登录") { revision ->
            repository.signOut(id)
            if (revision == operationRevision && _state.value.pluginId == id)
                _state.update { it.copy(account = null, liked = emptyMap(), notice = "已退出此音源账号") }
        }
    }

    fun open(title: String, method: String, arguments: JsonObject = JsonObject(emptyMap())) {
        val id = _state.value.pluginId ?: return
        navigationJob?.cancel()
        val revision = ++navigationRevision
        val page = PluginPage(title, method, arguments)
        _state.update { it.copy(pages = it.pages + page, loading = true, error = null, notice = null, liked = emptyMap()) }
        navigationJob = viewModelScope.launch { loadPage(id, page, revision) }
    }

    fun refresh() {
        val page = _state.value.page ?: return
        val id = _state.value.pluginId ?: return
        navigationJob?.cancel()
        val revision = ++navigationRevision
        _state.update { it.copy(loading = true, error = null) }
        navigationJob = viewModelScope.launch { loadPage(id, page, revision) }
    }

    fun nextPage() {
        val page = _state.value.page ?: return
        val count = pluginCatalogRows(page.payload, page.method).count { it.kind !in setOf("heading", "empty", "link") }
        if (count == 0) return
        val previous = (page.arguments["offset"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
        open(page.title, page.method, JsonObject(page.arguments + ("offset" to JsonPrimitive(previous + count))))
    }

    fun play(page: PluginPage, rows: List<PluginCatalogRow>, index: Int, pageActive: () -> Boolean) {
        val id = _state.value.pluginId ?: return
        if (!pageActive() || _state.value.page !== page) return
        val plugin = plugins.value.firstOrNull { it.manifest.id == id && it.enabled } ?: return
        val requestedScope = repository.liveMetadataCacheScope(id) ?: return
        val navigation = navigationRevision
        val tracks = rows.filter { it.kind == "track" }.map { it.value }
        val songs = repository.songs(id, JsonArray(tracks))
        val requestedId = tracks.getOrNull(index)?.pluginText("id").orEmpty()
        if (requestedId.isBlank()) {
            _state.update { it.copy(error = "音源未返回有效的歌曲标识") }
            return
        }
        val occurrence = tracks.take(index).count { it.pluginText("id") == requestedId }
        val matchingIndexes = songs.indices.filter { songs[it].remoteId == requestedId }
        val queueIndex = matchingIndexes.getOrNull(occurrence) ?: return
        val target = songs[queueIndex]
        val playlistKey = "plugin:$id:${page.method}:${page.arguments}"
        val playerGuard = playerController.captureHistoryPlaybackGuard()
        operate("正在连接") { revision ->
            fun isCurrent() = pageActive() && revision == operationRevision && navigation == navigationRevision &&
                _state.value.pluginId == id && _state.value.page === page &&
                plugins.value.any { it.manifest.id == id && it.enabled && it.contentHash == plugin.contentHash } &&
                repository.liveMetadataCacheScope(id) == requestedScope && playerController.isHistoryPlaybackGuardCurrent(playerGuard)
            if (!isCurrent()) return@operate
            val result = try {
                remoteMusicRepository.resolvePlayback(target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (isCurrent()) throw error
                return@operate
            }
            currentCoroutineContext().ensureActive()
            if (!isCurrent() || result.externalStarted) return@operate
            val playable = result.song ?: error(result.message ?: "此歌曲暂时无法播放")
            if (playerController.playOnlineQueue(songs, queueIndex, playable, plugin.manifest.name, playlistKey = playlistKey)) {
                _state.update { it.copy(notice = "已加入播放队列") }
            }
        }
    }

    fun toggleLike(track: JsonObject) {
        val pluginId = _state.value.pluginId ?: return
        val id = track.pluginText("id")
        val method = if (track.pluginText("showId").isNotBlank()) "likeEpisode" else "like"
        val old = _state.value.liked[id] ?: (_state.value.page?.method == "liked")
        write(method, buildJsonObject { put("id", id); put("on", !old) }, if (old) "已取消喜欢" else "已喜欢") {
            likeMutations["$pluginId:$id"] = ++likeMutationSequence to !old
            _state.update { it.copy(liked = it.liked + (id to !old)) }
        }
    }

    fun choosePlaylist(track: JsonObject) {
        val id = _state.value.pluginId ?: return
        operate("正在读取歌单") {
            val result = repository.call(id, "playlists")
            val playlists = if (result is JsonArray) result.mapNotNull { it as? JsonObject }
                else (result as? JsonObject)?.pluginObjects("playlists").orEmpty()
            _state.update { it.copy(addTrack = track, playlistChoices = playlists.filter { item -> item.pluginFlag("mine") && !item.pluginFlag("fixed") }) }
        }
    }

    fun dismissPlaylistPicker() { _state.update { it.copy(addTrack = null, playlistChoices = null) } }

    fun addToPlaylist(playlist: JsonObject) {
        val track = _state.value.addTrack ?: return
        dismissPlaylistPicker()
        write("addToPlaylist", buildJsonObject {
            put("id", playlist.pluginText("id")); put("trackIds", JsonArray(listOf(JsonPrimitive(track.pluginText("id")))))
        }, "已添加到歌单")
    }

    fun write(method: String, arguments: JsonObject, success: String, after: () -> Unit = {}) {
        val id = _state.value.pluginId ?: return
        operate("正在处理") {
            repository.call(id, method, arguments)
            if (_state.value.pluginId == id) {
                after()
                _state.update { it.copy(notice = success) }
                if (method !in setOf("like", "likeEpisode", "addToPlaylist")) refresh()
            }
        }
    }

    private suspend fun loadPage(id: String, page: PluginPage, revision: Long) {
        val mutationStart = likeMutationSequence
        try {
            val payload = repository.call(id, page.method, page.arguments)
            if (revision != navigationRevision) return
            _state.update { it.copy(pages = it.pages.dropLast(1) + page.copy(payload = payload), loading = false) }
            if ("isLiked" in _state.value.capabilities) {
                val ids = pluginCatalogRows(payload, page.method).filter { it.kind == "track" && it.value.pluginText("showId").isBlank() }
                    .map { it.value.pluginText("id") }.filter(String::isNotBlank).distinct()
                for (batch in ids.chunked(100)) {
                    val liked = repository.call(id, "isLiked", buildJsonObject { put("ids", JsonArray(batch.map(::JsonPrimitive))) }) as? JsonObject
                    if (revision == navigationRevision && liked != null) _state.update { state ->
                        val observed = liked.mapValues { (_, value) -> (value as? JsonPrimitive)?.content == "true" }
                        val changes = likeMutations.filter { (key, value) -> key.startsWith("$id:") && value.first > mutationStart }
                            .mapKeys { (key, _) -> key.removePrefix("$id:") }.mapValues { (_, value) -> value.second }
                        state.copy(liked = state.liked + observed + changes)
                    }
                    if (revision != navigationRevision) return
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (revision == navigationRevision) _state.update { it.copy(loading = false, error = readableError(error)) }
        }
    }

    private suspend fun readAccount(id: String): JsonObject? = try {
        repository.account(id) as? JsonObject
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) {
        repository.accountSnapshot(id)
    }

    private fun cancelOperation(): Job? {
        val previous = operationJob ?: retiringOperation?.takeUnless { it.isCompleted }
        val login = repository.loginRequest.value?.takeIf {
            _state.value.loginInProgress && it.pluginId == _state.value.pluginId
        }
        operationRevision++
        previous?.cancel()
        operationJob = null
        retiringOperation = previous
        login?.let { repository.finishLogin(it.token, null, true) }
        return previous
    }

    suspend fun awaitPendingOperation() { retiringOperation?.join() }

    private fun operate(label: String, togglingPlugin: Boolean = false, block: suspend (Long) -> Unit) {
        if (operationJob?.isActive == true) return
        val revision = ++operationRevision
        _state.update { it.copy(operation = label, togglingPlugin = togglingPlugin, error = null, notice = null) }
        operationJob = viewModelScope.launch {
            try { block(revision) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (revision == operationRevision) _state.update { it.copy(error = readableError(error)) }
            }
            finally {
                if (revision == operationRevision) {
                    operationJob = null
                    _state.update { it.copy(operation = null, togglingPlugin = false) }
                }
            }
        }
    }

    private fun readableError(error: Exception): String =
        error.message?.takeIf(String::isNotBlank)?.take(300) ?: "操作未完成，请检查连接后重试"
}
