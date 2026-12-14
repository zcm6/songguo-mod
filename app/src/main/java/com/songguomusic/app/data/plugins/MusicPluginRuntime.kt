package com.songguomusic.app.data.plugins

import android.content.Context
import android.os.Build
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.songguomusic.app.network.SongHttpClients
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Response
import okhttp3.Headers
import okhttp3.HttpUrl
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class PluginLoginRequest(
    val pluginId: String, val token: String, val options: JsonObject,
    val web: Boolean,
)

class MusicPluginException(message: String, val code: String = "plugin") : Exception(message)

/** Each renderer has a scoped bridge. Plugin code never receives the app's account repositories. */
@Singleton
class MusicPluginRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: MusicPluginStore,
    clients: SongHttpClients,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessions = mutableMapOf<String, Session>()
    private val client = clients.api.newBuilder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS).build()
    private val loginReplies = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
    private val _loginRequest = kotlinx.coroutines.flow.MutableStateFlow<PluginLoginRequest?>(null)
    val loginRequest: kotlinx.coroutines.flow.StateFlow<PluginLoginRequest?> = _loginRequest
    private var sequence = 0L

    init {
        scope.launch {
            store.plugins.collect { plugins ->
                sessions.values.toList().filter { session ->
                    plugins.none { it.enabled && it.manifest.id == session.id && it.contentHash == session.hash }
                }.forEach { close(it.id) }
            }
        }
    }

    suspend fun capabilities(id: String): Set<String> = withContext(Dispatchers.Main.immediate) {
        val session = session(id)
        try {
            withTimeout(30_000) { session.ready.await() }
        } catch (_: TimeoutCancellationException) {
            store.updateRuntimeState(id, emptySet(), "插件加载超时，请重新启用后重试", session.hash)
            closeSession(session)
            throw MusicPluginException("插件加载超时，请重新启用后重试", "timeout")
        } catch (error: Exception) {
            closeSession(session)
            throw error
        }
    }

    suspend fun call(id: String, method: String, args: JsonObject, beforeInvocation: () -> Unit): JsonElement = withContext(Dispatchers.Main.immediate) {
        var session = session(id)
        var retried = false
        val requiresExclusive = method == "signIn"
        while (true) {
            var retryWithFreshSession = false
            val executeCall: suspend () -> JsonElement? = {
                if (!session.active) {
                    if (!retried && store.plugins.value.any { it.enabled && it.manifest.id == id }) {
                        retryWithFreshSession = true
                        null
                    } else {
                        throw MusicPluginException("音源请求已结束，请重新选择后重试", "changed")
                    }
                } else {
                    try {
                        withTimeout(if (requiresExclusive) 300_000 else 30_000) {
                            session.ready.await()
                            beforeInvocation()
                            val token = (++sequence).toString()
                            val reply = CompletableDeferred<JsonElement>()
                            session.calls[token] = reply
                            session.markActive()
                            try {
                                val safeArgs = args.toString().escapeJsLineSeparators()
                                session.view.evaluateJavascript(
                                    "window.__songCall(${JsonPrimitive(token)},${JsonPrimitive(method)},$safeArgs)",
                                    null,
                                )
                                reply.await()
                            } finally {
                                session.calls.remove(token)
                                session.scheduleIdleCheck()
                            }
                        }
                    } catch (_: TimeoutCancellationException) {
                        if (requiresExclusive || !session.ready.isCompleted || session.calls.isEmpty()) {
                            closeSession(session)
                        }
                        throw MusicPluginException(if (requiresExclusive) "插件登录超时，请重新登录" else "插件请求超时，请重试", "timeout")
                    } catch (error: CancellationException) {
                        if (requiresExclusive) {
                            closeSession(session)
                        }
                        throw error
                    } finally {
                        if (requiresExclusive) {
                            val prompt = _loginRequest.value
                            if (prompt != null && prompt.token in session.loginTokens) _loginRequest.value = null
                        }
                    }
                }
            }
            val result = if (requiresExclusive) {
                session.mutex.withLock { executeCall() }
            } else {
                executeCall()
            }
            if (retryWithFreshSession) {
                retried = true
                session = session(id)
                continue
            }
            return@withContext requireNotNull(result)
        }
        error("unreachable")
    }

    suspend fun close(id: String) = withContext(Dispatchers.Main.immediate) {
        val session = sessions.remove(id) ?: return@withContext
        closeSession(session)
    }

    private fun closeSession(session: Session) {
        if (sessions[session.id] === session) sessions.remove(session.id)
        if (!session.active) return
        session.active = false
        session.idleJob?.cancel()
        session.idleJob = null
        session.ready.cancel()
        session.calls.values.forEach { it.cancel() }
        session.jobs.values.forEach { it.cancel() }
        session.calls.clear()
        session.jobs.clear()
        session.view.removeJavascriptInterface("SongPluginNative")
        session.view.stopLoading()
        session.view.destroy()
        session.loginTokens.forEach { token ->
            loginReplies.remove(token)?.cancel()
        }
        if (_loginRequest.value?.token?.let { it in session.loginTokens } == true) {
            _loginRequest.value = null
        }
        session.loginTokens.clear()
    }

    fun finishLogin(token: String, cookie: String?, cancelled: Boolean = false) {
        scope.launch {
            val request = _loginRequest.value?.takeIf { it.token == token } ?: return@launch
            val reply = loginReplies.remove(token)
            if (cancelled) {
                reply?.completeExceptionally(MusicPluginException("登录已取消", "cancelled"))
                sessions[request.pluginId]?.let(::closeSession)
            } else {
                reply?.complete(buildJsonObject { put("cookie", cookie.orEmpty()) })
            }
            if (_loginRequest.value?.token == token) _loginRequest.value = null
        }
    }

    private fun session(id: String): Session {
        sessions[id]?.let { return it }
        val installed = store.plugins.value.firstOrNull { it.manifest.id == id && it.enabled }
            ?: throw MusicPluginException("请先在插件管理中启用此音源", "disabled")
        require(installed.manifest.playback == "stream") { "此插件需要外部播放器，当前仅支持流媒体音源" }
        require(installed.manifest.main.substringAfterLast('.').lowercase() in setOf("js", "mjs")) {
            "此版本支持JavaScript入口，请导入作者提供的JS发行包"
        }
        val result = Session(installed)
        sessions[id] = result
        try {
            result.start()
        } catch (error: Exception) {
            closeSession(result)
            throw error
        }
        return result
    }

    private inner class Session(val plugin: InstalledMusicPlugin) {
        val id = plugin.manifest.id
        val generation = ++sequence
        val hash = plugin.contentHash
        val directory = store.pluginDirectory(id).canonicalFile
        val mutex = Mutex()
        val ready = CompletableDeferred<Set<String>>()
        val calls = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
        val jobs = ConcurrentHashMap<String, Job>()
        val loginTokens = mutableSetOf<String>()
        @Volatile var active = true
        var paused = false
        var idleJob: Job? = null
        val view = WebView(context)

        fun markActive() {
            idleJob?.cancel()
            idleJob = null
            if (paused && active) {
                paused = false
                view.onResume()
            }
        }

        fun scheduleIdleCheck() {
            if (!active || calls.isNotEmpty() || jobs.isNotEmpty() || loginTokens.isNotEmpty()) return
            idleJob?.cancel()
            idleJob = scope.launch(Dispatchers.Main.immediate) {
                kotlinx.coroutines.delay(15_000L)
                if (!active || calls.isNotEmpty() || jobs.isNotEmpty() || loginTokens.isNotEmpty()) return@launch
                if (!paused) {
                    paused = true
                    view.onPause()
                }
                kotlinx.coroutines.delay(165_000L)
                if (active && calls.isEmpty() && jobs.isEmpty() && loginTokens.isEmpty()) {
                    closeSession(this@Session)
                }
            }
        }

        @Suppress("SetJavaScriptEnabled")
        fun start() {
            view.settings.apply {
                javaScriptEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                setSupportMultipleWindows(false)
                mediaPlaybackRequiresUserGesture = true
            }
            view.addJavascriptInterface(Bridge(this), "SongPluginNative")
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest): WebResourceResponse {
                    if (request.url.host != ORIGIN_HOST) return response("text/plain", "", 403)
                    val path = request.url.path.orEmpty()
                    if (path == "/host.js") return response("application/javascript", context.assets.open("music_plugins_runtime/host.js").bufferedReader().use { it.readText() })
                    if (path.startsWith("/code/")) {
                        val file = directory.resolve(path.removePrefix("/code/")).canonicalFile
                        if (!file.toPath().startsWith(directory.toPath()) || !file.isFile) return response("text/plain", "", 404)
                        val suffix = file.extension.lowercase()
                        if (suffix !in setOf("js", "mjs", "json")) return response("text/plain", "", 415)
                        var code = file.readText()
                        if (file == directory.resolve(plugin.manifest.main).canonicalFile) code += androidStreamAdapter(id, code)
                        return response(if (suffix == "json") "application/json" else "application/javascript", code)
                    }
                    return response("text/html", "<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'self'; connect-src 'none'\"><script src=\"/host.js\"></script>")
                }
            }
            view.loadUrl("https://$ORIGIN_HOST/")
        }
    }

    private inner class Bridge(private val session: Session) {
        @JavascriptInterface fun config(): String = buildJsonObject {
            put("entry", "/code/" + session.plugin.manifest.main)
            put("arch", Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
            put("webSignIn", Build.VERSION.SDK_INT >= 28)
            val translations = session.directory.resolve("locales/zh-CN.json")
            put("translations", runCatching { json.parseToJsonElement(translations.readText()).jsonObject }.getOrDefault(JsonObject(emptyMap())))
        }.toString()

        @JavascriptInterface fun sync(message: String): String = envelope {
            check(session.active) { "插件已停止" }
            require(message.length <= MAX_MESSAGE) { "插件消息过大" }
            val data = json.parseToJsonElement(message).jsonObject
            val args = data["args"]!!.jsonObject
            val key = args["key"]?.jsonPrimitive?.content.orEmpty()
            when (data["op"]?.jsonPrimitive?.content) {
                "setting" -> JsonPrimitive(store.setting(session.id, key))
                "storageGet" -> store.storageGet(session.id, key) ?: JsonNull
                "storageSet" -> { store.storageSet(session.id, key, args["value"] ?: JsonNull); JsonNull }
                "storageRemove" -> { store.storageRemove(session.id, key); JsonNull }
                "md5" -> JsonPrimitive(hex(MessageDigest.getInstance("MD5").digest(args["text"]!!.jsonPrimitive.content.toByteArray())))
                "aesEcbEncrypt" -> {
                    val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
                    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"))
                    JsonPrimitive(hex(cipher.doFinal(args["text"]!!.jsonPrimitive.content.toByteArray())))
                }
                else -> throw MusicPluginException("插件宿主接口不可用", "unsupported")
            }
        }

        @JavascriptInterface fun post(message: String) {
            if (!session.active || message.length > MAX_MESSAGE) return
            val data = runCatching { json.parseToJsonElement(message).jsonObject }.getOrNull() ?: return
            val op = (data["op"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val token = (data["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            scope.launch {
                if (!session.active) return@launch
                if (op == "cancel") {
                    session.jobs.remove(token)?.cancel()
                    return@launch
                }
                if (op == "ready") {
                    val error = data["error"] as? JsonObject
                    if (error != null) {
                        val reason = (error["message"] as? JsonPrimitive)?.contentOrNull ?: "插件加载失败"
                        session.ready.completeExceptionally(MusicPluginException(reason))
                        store.updateRuntimeState(session.id, emptySet(), reason, session.hash)
                        closeSession(session)
                    } else {
                        val capabilities = (data["value"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
                        session.ready.complete(capabilities)
                        store.updateRuntimeState(session.id, capabilities, null, session.hash)
                    }
                    return@launch
                }
                if (op == "result") {
                    (data["error"] as? JsonObject)?.let { error ->
                        session.calls[token]?.completeExceptionally(MusicPluginException(
                            (error["message"] as? JsonPrimitive)?.contentOrNull ?: "插件调用失败",
                            (error["code"] as? JsonPrimitive)?.contentOrNull ?: "plugin"))
                    } ?: session.calls[token]?.complete(data["value"] ?: JsonNull)
                    return@launch
                }
                if (token.isBlank() || session.jobs.containsKey(token)) return@launch
                val job = launch(start = CoroutineStart.LAZY) {
                    try {
                        val payload = try {
                            val args = data["args"] as? JsonObject ?: JsonObject(emptyMap())
                            val value = when (op) {
                                "fetch" -> fetch(session.plugin.manifest, args)
                                "signInPrompt", "webSignIn" -> login(session, token, args, op == "webSignIn")
                                "openURL" -> {
                                    val url = args["url"]!!.jsonPrimitive.content
                                    validateVisibleUrl(url)
                                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                                    JsonNull
                                }
                                else -> throw MusicPluginException("插件宿主接口不可用", "unsupported")
                            }
                            buildJsonObject { put("id", token); put("value", value) }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            buildJsonObject { put("id", token); put("error", buildJsonObject {
                                put("code", (error as? MusicPluginException)?.code ?: "network")
                                put("message", if (error is java.io.IOException) "插件网络请求失败，请检查网络后重试" else error.message ?: "插件请求失败")
                            }) }
                        }
                        if (session.active) {
                            session.view.evaluateJavascript(
                                "window.__songNativeResult(${payload.toString().escapeJsLineSeparators()})",
                                null,
                            )
                        }
                    } finally {
                        session.jobs.remove(token)
                    }
                }
                session.jobs[token] = job
                job.start()
            }
        }
    }

    private suspend fun login(session: Session, token: String, args: JsonObject, web: Boolean): JsonElement {
        if (_loginRequest.value?.token?.let { it !in session.loginTokens } == true) {
            throw MusicPluginException("请先完成或关闭当前插件的登录", "busy")
        }
        if (web) {
            validateVisibleUrl(args["url"]!!.jsonPrimitive.content)
            validateNetwork(session.plugin.manifest, args["cookiesOf"]!!.jsonPrimitive.content)
        }
        val loginToken = "${session.id}:${session.generation}:$token"
        session.loginTokens += loginToken
        val reply = CompletableDeferred<JsonElement>()
        if (web) loginReplies[loginToken] = reply
        _loginRequest.value = PluginLoginRequest(session.id, loginToken, args, web)
        return try {
            if (web) reply.await() else JsonNull
        } finally {
            if (web) loginReplies.remove(loginToken)
        }
    }

    private suspend fun fetch(manifest: PluginManifest, args: JsonObject): JsonElement = withContext(Dispatchers.Default) {
        var url = args["url"]!!.jsonPrimitive.content
        var method = args["method"]?.jsonPrimitive?.content?.uppercase() ?: "GET"
        var headers = args["headers"]?.jsonObject?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
        var body = args["bodyBase64"]?.jsonPrimitive?.content?.let { Base64.decode(it, Base64.DEFAULT) }
            ?: args["body"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content?.toByteArray(Charsets.UTF_8)
        repeat(6) {
            validateNetwork(manifest, url)
            val request = Request.Builder().url(url).apply {
                headers.forEach { (key, value) -> header(key, value) }
                method(method, if (method in setOf("GET", "HEAD")) null else (body ?: byteArrayOf()).toRequestBody(headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.toMediaTypeOrNull()))
            }.build()
            val response = client.newCall(request).awaitPayload()
            val location = response.headers["Location"]
            if (response.code in REDIRECT_CODES && location != null) {
                val next = response.url.resolve(location) ?: throw MusicPluginException("插件返回了无效的跳转地址")
                if (response.url.isHttps && !next.isHttps) throw MusicPluginException("插件请求的安全连接发生降级")
                if (response.url.host != next.host || response.url.port != next.port || response.url.scheme != next.scheme) {
                    headers = headers.filterKeys { key -> key.lowercase() !in setOf("cookie", "authorization", "proxy-authorization") }
                }
                url = next.toString()
                if (response.code == 303 || (response.code in setOf(301, 302) && method == "POST")) {
                    method = "GET"
                    body = null
                    headers = headers.filterKeys { !it.equals("Content-Type", true) && !it.equals("Content-Length", true) }
                }
            } else {
                return@withContext buildJsonObject {
                    put("status", response.code); put("statusText", response.message); put("url", response.url.toString())
                    put("headers", buildJsonObject { response.headers.names().forEach { name -> put(name, response.headers.values(name).joinToString(", ")) } })
                    put("cookies", JsonArray(response.headers.values("Set-Cookie").map(::JsonPrimitive)))
                    put("body", Base64.encodeToString(response.body, Base64.NO_WRAP))
                }
            }
        }
        throw MusicPluginException("插件请求跳转次数过多")
    }

    private fun validateNetwork(manifest: PluginManifest, url: String) {
        val parsed = url.toHttpUrlOrNull() ?: throw MusicPluginException("插件地址无效")
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) { "插件地址不能携带凭据" }
        val allowed = manifest.permissions.network.any { rule ->
            parsed.host.equals(rule, true) || (rule.startsWith("*.") && parsed.host.endsWith(rule.drop(1), true))
        }
        if (!allowed) throw MusicPluginException("插件未声明访问 ${parsed.host} 的权限", "permission")
    }

    private fun validateVisibleUrl(url: String) {
        val parsed = url.toHttpUrlOrNull() ?: throw MusicPluginException("登录网页地址无效")
        require(parsed.isHttps && parsed.username.isEmpty() && parsed.password.isEmpty()) { "登录网页需要有效的HTTPS地址" }
    }

    private data class HttpPayload(
        val code: Int,
        val message: String,
        val url: HttpUrl,
        val headers: Headers,
        val body: ByteArray,
    )

    /** Suspension lasts through body consumption, keeping cancellation attached to the Call. */
    private suspend fun Call.awaitPayload(): HttpPayload = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, error: java.io.IOException) { if (continuation.isActive) continuation.resumeWithException(error) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val payload = response.use {
                        val body = if (it.code in REDIRECT_CODES && it.header("Location") != null) byteArrayOf() else {
                            require((it.body?.contentLength() ?: 0) <= MAX_RESPONSE) { "插件响应过大" }
                            val output = ByteArrayOutputStream()
                            it.body?.byteStream()?.use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    require(output.size() + count <= MAX_RESPONSE) { "插件响应过大" }
                                    output.write(buffer, 0, count)
                                }
                            }
                            output.toByteArray()
                        }
                        HttpPayload(it.code, it.message, it.request.url, it.headers, body)
                    }
                    if (continuation.isActive) continuation.resume(payload)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    private fun response(mime: String, text: String, status: Int = 200) = WebResourceResponse(
        mime, "UTF-8", status, if (status == 200) "OK" else "Blocked",
        mapOf("Cache-Control" to "no-store", "Access-Control-Allow-Origin" to "https://$ORIGIN_HOST"), ByteArrayInputStream(text.toByteArray()),
    )

    private fun envelope(block: () -> JsonElement): String = try {
        buildJsonObject { put("value", block()) }.toString()
    } catch (error: Exception) {
        buildJsonObject { put("error", buildJsonObject { put("message", error.message ?: "插件接口失败") }) }.toString()
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun androidStreamAdapter(id: String, source: String): String {
        val digest = hex(MessageDigest.getInstance("SHA-256").digest(source.toByteArray()))
        return when {
            id == "bilibili" && digest == "84e0e125c1ec304f9473252eaa980cbd3e781e9947d03d3874d4ac9690f022b6" -> """
                export async function __songAndroidStream({id, quality}) {
                  const audio = await audioOf(await locate(id), quality);
                  return {url: audio.urls[0], type: 'm4a', quality: audio.as === 'flac' ? 'lossless' : quality === 'standard' ? 'standard' : 'high', bitRate: audio.bandwidth, headers: {Referer: REFERER, 'User-Agent': UA}, actualSource: 'Bilibili'};
                }
            """.trimIndent()
            id == "mygotify" && digest == "2ec67dc5a62d62e5dc854c1f40cc6cf4368a2cfdcc60737c1c5365ce693775db" -> """
                spreadPlainLyrics = text => ({plain: text});
                scoreCandidate = (c, target) => {
                  let score = 0;
                  const diffSec = c.durationMs > 0 && target.durationMs > 0 ? Math.abs(c.durationMs - target.durationMs) / 1000 : 999;
                  if (diffSec > 10) score -= 100 + diffSec;
                  else score += (10 - diffSec) * 10;
                  const norm = s => (s || '').toLowerCase().replace(/[^\p{L}\p{N}]+/gu, '');
                  const normTargetTitle = norm(target.name);
                  const normCandTitle = norm(c.title);
                  if (normTargetTitle && normCandTitle) {
                    if (normCandTitle === normTargetTitle) score += 60;
                    else if (normCandTitle.includes(normTargetTitle) || normTargetTitle.includes(normCandTitle)) score += 30;
                  }
                  const normTargetArtist = norm(target.artist);
                  const authorText = norm(c.author);
                  if (normTargetArtist && authorText.includes(normTargetArtist)) score += 40;
                  if ((c.author || '').includes('Topic') || (c.author || '').includes('•')) score += 15;
                  return {score, diffSec};
                };
                export async function __songAndroidStream({id, quality}) {
                  let videoId = await getMatchedVideoId(id);
                  const fetchDirect = async (vid) => {
                    try {
                      return await direct(vid);
                    } catch (error) {
                      if (error.code === 'unavailable' || error.code === 'signIn') throw error;
                      visitor = '';
                      return await direct(vid);
                    }
                  };
                  let source;
                  try {
                    source = await fetchDirect(videoId);
                  } catch (error) {
                    if (error.code === 'unavailable') {
                      host.storage.remove('yt:' + id);
                      const rematched = await getMatchedVideoId(id);
                      if (rematched && rematched !== videoId) {
                        videoId = rematched;
                        source = await fetchDirect(videoId);
                      } else {
                        throw error;
                      }
                    } else if (error.code === 'signIn') {
                      throw error;
                    } else {
                      const failure = new Error('YouTube Music 当前未提供可直接播放的音频，此路径需要另行适配 yt-dlp');
                      failure.code = 'unsupported'; throw failure;
                    }
                  }
                  const streamType = /[?&]mime=audio%2Fmp4/i.test(source.url) ? 'm4a'
                    : /[?&]mime=audio%2Fwebm/i.test(source.url) ? 'webm' : undefined;
                  const headers = {...(source.http_headers || {}), 'User-Agent': visionUA};
                  return {url: source.url, type: streamType, headers, gain: source.gain, actualSource: 'YouTube Music', actualTrackId: videoId};
                }
            """.trimIndent()
            else -> ""
        }.let { if (it.isEmpty()) it else "\n$it\n" }
    }

    private fun String.escapeJsLineSeparators(): String =
        replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    companion object {
        private const val ORIGIN_HOST = "song-plugin.invalid"
        private const val MAX_RESPONSE = 16 * 1024 * 1024
        private const val MAX_MESSAGE = 32 * 1024 * 1024
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
