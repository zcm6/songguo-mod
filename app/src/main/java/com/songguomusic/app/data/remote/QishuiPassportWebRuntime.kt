package com.songguomusic.app.data.remote

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.Buffer
import org.json.JSONObject

internal enum class QishuiPassportOwner(val preferencesName: String) {
    MAIN("qishui_passport_web_runtime"),
    DEDICATED("qishui_dedicated_passport_web_runtime"),
}

// CookieManager exposes a request header, without the Path attributes. Expire every
// matching prefix of the two Passport endpoints, including their default directory.
internal val passportCookiePaths = listOf(
    "/passport", "/passport/", "/passport/web", "/passport/web/",
    "/passport/web/get_qrcode", "/passport/web/get_qrcode/",
    "/passport/web/check_qrconnect", "/passport/web/check_qrconnect/",
)
private val cookieName = Regex("[A-Za-z0-9_.-]+")
private val deviceCookies = setOf("msToken", "ttwid", "s_v_web_id")

internal fun passportCookiesToClear(header: String?, clearIdentity: Boolean): Set<String> =
    header.orEmpty().splitToSequence(';').map { it.substringBefore('=').trim() }
        .filter { cookieName.matches(it) && (clearIdentity || it !in deviceCookies) }.toSet()

/** Covers a complete Passport operation, including the visible challenge and its continuation. */
internal class QishuiPassportGate(
    private val switchOwner: suspend (QishuiPassportOwner) -> Unit,
    private val clearSessionCookies: suspend (clearIdentity: Boolean) -> Unit,
    private val stopBrowser: suspend () -> Unit,
) {
    private val passportMutex = Mutex()
    private var currentOwner: QishuiPassportOwner? = null
    val busy get() = passportMutex.isLocked

    suspend fun <T> login(owner: QishuiPassportOwner, beginning: Boolean, block: suspend () -> T): T =
        passportMutex.withLock {
            val dedicated = owner == QishuiPassportOwner.DEDICATED
            try {
                val switching = currentOwner != owner
                if (switching) {
                    currentOwner = null
                    switchOwner(owner)
                }
                if (switching || beginning || dedicated) clearSessionCookies(switching)
                currentOwner = owner
                block()
            } catch (failure: Throwable) {
                // A cancelled XHR must not set new cookies after the final cleanup.
                withContext(NonCancellable) { stopBrowser() }
                throw failure
            } finally {
                if (dedicated) withContext(NonCancellable) { clearSessionCookies(false) }
            }
        }

    suspend fun logout(block: suspend () -> Unit) = passportMutex.withLock {
        try {
            block()
        } finally {
            withContext(NonCancellable) { clearSessionCookies(false) }
        }
    }
}

internal class QishuiPassportWebResponse(
    val status: Int,
    val body: String,
    val responseUrl: String,
    val cookieHeader: String,
)

/**
 * Runs Qishui's official Passport Web security runtime in an isolated, non-visible WebView.
 *
 * The QR endpoints reject an unsigned OkHttp poll after the user scans it (error_code=7). Keeping
 * the request inside Chromium allows the official BDMS runtime to add the matching a_bogus and
 * msToken values. The hosting document is intercepted locally but deliberately uses api.qishui.com
 * as its origin, so Passport requests remain first-party and Set-Cookie is handled by WebView.
 */
@Singleton
class QishuiPassportWebRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    internal class Identity(
        val deviceId: String,
        val installId: String,
        val verifyPortraitId: String,
        val computerName: String,
        val msToken: String,
    )

    private data class PageWaiter(
        val expectedUrl: String,
        val deferred: CompletableDeferred<Unit>,
    )

    private val secureRandom = SecureRandom()
    private val initMutex = Mutex()
    private val requestMutex = Mutex()
    private val callbacks = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val identities = ConcurrentHashMap<QishuiPassportOwner, Identity>()
    internal fun identityFor(owner: QishuiPassportOwner): Identity = identities.computeIfAbsent(owner, ::loadOrCreateIdentity)
    private lateinit var identity: Identity
    private val gate = QishuiPassportGate(
        switchOwner = { owner ->
            stopBrowser()
            identity = identityFor(owner)
        },
        clearSessionCookies = ::clearSessionCookies,
        stopBrowser = { stopBrowser() },
    )
    private suspend fun stopBrowser() = withContext(Dispatchers.Main.immediate) { destroyWebViewOnMain() }
    private val idleHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val releaseIdleWebView = Runnable {
        if (!gate.busy && !requestMutex.isLocked && !initMutex.isLocked) {
            destroyWebViewOnMain()
        }
    }

    @Volatile private var webView: WebView? = null
    @Volatile private var pageWaiter: PageWaiter? = null
    @Volatile private var scripts: Map<String, ByteArray> = emptyMap()
    @Volatile private var ready = false
    @Volatile private var encryptedBrowserInfo = ""

    private val bridge = object {
        @JavascriptInterface
        fun onResult(requestId: String, payload: String) {
            callbacks.remove(requestId)?.complete(payload)
        }

        @JavascriptInterface
        fun onError(requestId: String, message: String) {
            callbacks.remove(requestId)?.completeExceptionally(
                IllegalStateException("汽水登录安全请求失败"),
            )
        }
    }

    internal fun verificationPrompt(challenge: QishuiVerificationDecision): QishuiVerificationPrompt {
        val args = JSONObject().apply {
            put("modern", challenge.modern)
            put("decision", JSONObject(challenge.decision.toString()))
            put("scriptUrl", challenge.scriptUrl)
            put("aid", AID.toInt())
            put("did", identity.deviceId)
            put("iid", identity.installId)
            put("portrait", identity.verifyPortraitId)
            put("version", APP_VERSION)
            put("verifyVersion", VERIFY_SDK_VERSION)
        }
        return QishuiVerificationPrompt(args, USER_AGENT)
    }

    internal suspend fun request(
        method: String,
        pathname: String,
        params: Map<String, String> = emptyMap(),
        form: Map<String, String>? = null,
    ): QishuiPassportWebResponse = requestMutex.withLock {
        idleHandler.removeCallbacks(releaseIdleWebView)
        try {
        ensureReady()
        val query = linkedMapOf(
            "passport_jssdk_version" to PASSPORT_SDK_VERSION,
            "passport_jssdk_type" to "normal",
            "is_from_ttaccountsdk" to "1",
            "aid" to AID,
            "language" to "zh",
            "account_sdk_source" to "web",
            "p_js_v" to PASSPORT_SDK_VERSION,
            "p_js_t" to "pro",
            "p_zt" to SECURE_SDK_VERSION,
            "p_ver" to VERIFY_SDK_VERSION,
            "request_host" to "app%3A%2F%2Fresources",
            "p_bd" to BDMS_VERSION,
            "biz_trace_id" to params.getValue("biz_trace_id"),
            "is_new_login" to "1",
            "is_from_iesaccountsaas" to "1",
            "device_id" to identity.deviceId,
            "install_id" to identity.installId,
            "did" to identity.deviceId,
            "iid" to identity.installId,
            "device_platform" to "PC",
            "version_code" to APP_VERSION,
            "account_sdk_source_info" to encryptedBrowserInfo,
            "msToken" to identity.msToken,
        ).apply { putAll(params) }

        val target = (API_BASE + pathname).toHttpUrl().newBuilder().apply {
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val traceId = randomHex(16)
        val headers = linkedMapOf(
            "Accept" to "application/json, text/javascript",
            "x-tt-passport-verify-portrait" to identity.verifyPortraitId,
            "x-tt-passport-trace-id" to query.getValue("biz_trace_id"),
            "x-tt-trace-id" to "00-$traceId-${traceId.take(16)}-01",
        )
        val body = form?.let(::encodeForm)
        if (body != null) {
            headers["Content-Type"] = "application/x-www-form-urlencoded"
            headers["x-ss-stub"] = md5(body).uppercase()
        }
        val payload = JSONObject().apply {
            put("method", method.uppercase())
            put("url", target.toString())
            put("headers", JSONObject(headers as Map<*, *>))
            put("body", body ?: JSONObject.NULL)
            put("timeout", REQUEST_TIMEOUT_MS)
        }
        val raw = invokeBridge("__songguoPassportRequest", payload)
        val result = JSONObject(raw)
        val status = result.optInt("status", 0)
        val responseUrl = result.optString("responseURL")
        val signed = responseUrl.toHttpUrlOrNullSafe()
        val aBogus = signed?.queryParameter("a_bogus").orEmpty()
        val signedMsToken = signed?.queryParameter("msToken").orEmpty()
        check(signed?.isHttps == true && signed.host == "api.qishui.com" &&
            signed.encodedPath == pathname && aBogus.isNotBlank() && signedMsToken.isNotBlank()) {
            "汽水登录安全参数注入失败，请更新 Android System WebView 后重试"
        }
        check(status in 200..399) { "汽水登录服务 HTTP $status" }
        QishuiPassportWebResponse(
            status = status,
            body = result.optString("body"),
            responseUrl = responseUrl,
            cookieHeader = collectCookies(pathname),
        )
        } finally {
            idleHandler.removeCallbacks(releaseIdleWebView)
            idleHandler.postDelayed(releaseIdleWebView, 60_000L)
        }
    }

    private fun destroyWebViewOnMain() {
        val current = webView ?: return
        webView = null
        ready = false
        encryptedBrowserInfo = ""
        pageWaiter?.deferred?.cancel()
        pageWaiter = null
        runCatching {
            current.stopLoading()
            current.removeJavascriptInterface(BRIDGE_NAME)
            current.onPause()
            current.destroy()
        }
    }

    internal suspend fun <T> beginQrLogin(
        owner: QishuiPassportOwner, trace: String, beginning: Boolean, block: suspend () -> T,
    ): T = gate.login(owner, beginning) {
        // A ticket can resume after the other owner used Chromium. Restore its trace every time.
        setTrace(trace)
        block()
    }

    internal suspend fun withLogout(block: suspend () -> Unit) = gate.logout(block)

    private suspend fun setTrace(trace: String) = withContext(Dispatchers.Main.immediate) {
        val stored = CompletableDeferred<Boolean>()
        CookieManager.getInstance().setCookie(
            API_BASE, "biz_trace_id=$trace; Path=/; Domain=qishui.com; Secure; SameSite=Lax",
        ) { stored.complete(it) }
        check(stored.await()) { "汽水登录窗口无法保存本次扫码状态" }
    }

    /** Only Qishui origins are affected. Never clear another provider's Chromium cookies. */
    private suspend fun clearSessionCookies(clearIdentity: Boolean) {
        val manager = withContext(Dispatchers.Main.immediate) { CookieManager.getInstance() }
        withContext(Dispatchers.IO) {
            fun names(url: String) = passportCookiesToClear(manager.getCookie(url), clearIdentity)
            val probes = COOKIE_ORIGINS + passportCookiePaths.map { API_BASE + it }
            // Keep synchronous Chromium reads and disk flushes off the UI thread.
            val removals = probes.associateWith { names(it) }
            if (removals.values.all { it.isEmpty() }) return@withContext
            withContext(Dispatchers.Main.immediate) {
                val pending = mutableListOf<CompletableDeferred<Unit>>()
                for ((url, names) in removals) {
                    val path = url.toHttpUrl().encodedPath
                    for (name in names) for (domain in listOf("", "Domain=.qishui.com; ")) {
                        val done = CompletableDeferred<Unit>()
                        pending += done
                        manager.setCookie(url, "$name=; Max-Age=0; Path=$path; ${domain}Secure") { done.complete(Unit) }
                    }
                }
                pending.awaitAll()
            }
            manager.flush()
            check(probes.all { names(it).isEmpty() }) { "汽水登录窗口未能清除上次会话，请重试" }
        }
    }

    private suspend fun ensureReady(): Unit = initMutex.withLock {
        if (ready && encryptedBrowserInfo.isNotBlank()) return@withLock
        // Load both versioned Passport dependencies before the WebView navigates.
        // No app cookies, account headers, redirects, shared disk cache or partial result.
        if (scripts.isEmpty()) scripts = withContext(Dispatchers.IO) {
            val client = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
            listOf(
                PassportScript(SDK_GLUE_URL, OFFICIAL_GLUE_URL, 94515,
                    "42f03c3d8f25c3b4f8c499b456999377b1a9d7c5238a0a95d252d6a64ae91b13"),
                PassportScript(OFFICIAL_BDMS_URL, OFFICIAL_BDMS_URL, 238184,
                    "dd918a8d2028d68b47407e205eae01d9d674daa51013bc6c5efc0573e4b0a8e0"),
            ).map { script ->
                async { script.path to script.fetch(client) }
            }.awaitAll().toMap()
        }
        createWebViewIfNeeded()
        loadPage(SEED_URL)
        check(evaluateJavascript(
            "localStorage.removeItem('xmst');localStorage.removeItem('xmsty');" +
                "localStorage.setItem('xmst', ${JSONObject.quote(identity.msToken)});" +
                "localStorage.setItem('xmsty', ${JSONObject.quote(identity.msToken)});true;",
        ) == "true") { "汽水登录设备初始化失败，请重试" }
        loadPage(HOST_URL)
        withTimeout(SECURITY_READY_TIMEOUT_MS) {
            while (evaluateJavascript("Boolean(window.__songguoSecurityReady && window.__songguoSecurityReady())") != "true") {
                delay(100)
            }
        }
        val browserInfo = JSONObject(invokeBridge("__songguoGetBrowserInfo"))
        encryptedBrowserInfo = browserInfo.optString("encrypted")
        check(encryptedBrowserInfo.isNotBlank()) { "汽水登录浏览器安全信息生成失败" }
        ready = true
        Log.i(LOG_TAG, "Qishui Passport security runtime ready")
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private suspend fun createWebViewIfNeeded() = withContext(Dispatchers.Main.immediate) {
        if (webView != null) return@withContext
        val cookies = CookieManager.getInstance().apply {
            setAcceptCookie(true)
        }
        webView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.userAgentString = USER_AGENT
            cookies.setAcceptThirdPartyCookies(this, true)
            addJavascriptInterface(bridge, BRIDGE_NAME)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    return target != SEED_URL && target != HOST_URL
                }

                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                    val url = request?.url?.toString().orEmpty()
                    return interceptedAsset(url) ?: super.shouldInterceptRequest(view, request)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val current = pageWaiter
                    if (view === webView && current != null && url == current.expectedUrl) {
                        pageWaiter = null
                        current.deferred.complete(Unit)
                    }
                }
            }
            val widthSpec = View.MeasureSpec.makeMeasureSpec(980, View.MeasureSpec.EXACTLY)
            val heightSpec = View.MeasureSpec.makeMeasureSpec(760, View.MeasureSpec.EXACTLY)
            measure(widthSpec, heightSpec)
            layout(0, 0, 980, 760)
        }
    }

    private class PassportScript(
        val path: String, val url: String, val size: Int, val sha256: String,
    ) {
        fun fetch(client: OkHttpClient): ByteArray {
            val request = Request.Builder().url(url).build()
            return client.newCall(request).execute().use { response ->
                check(response.code == 200) { "汽水登录组件暂时不可用，请稍后重试" }
                val source = response.body.source()
                val bytes = source.readByteArray(size.toLong())
                check(source.exhausted() && MessageDigest.getInstance("SHA-256").digest(bytes).toHexString() == sha256) {
                    "汽水登录组件校验失败，请更新松果"
                }
                bytes
            }
        }
    }

    private fun interceptedAsset(url: String): WebResourceResponse? {
        val path = url.substringBefore('?')
        if (path == SDK_GLUE_URL || path == OFFICIAL_BDMS_URL) {
            val bytes = scripts[path] ?: return WebResourceResponse("application/javascript", "UTF-8", null)
            return WebResourceResponse("application/javascript", "UTF-8", bytes.inputStream())
        }
        val page = when (url) {
            SEED_URL -> "qishui_auth/security_seed.html"
            HOST_URL -> "qishui_auth/security_host.html"
            else -> return null
        }
        return WebResourceResponse("text/html", "UTF-8", context.assets.open(page))
    }

    private suspend fun loadPage(url: String) {
        val waiter = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main.immediate) {
            pageWaiter?.deferred?.cancel()
            pageWaiter = PageWaiter(url, waiter)
            webView?.loadUrl(url) ?: error("汽水登录安全页面未初始化")
        }
        withTimeout(PAGE_LOAD_TIMEOUT_MS) { waiter.await() }
    }

    private suspend fun evaluateJavascript(script: String): String = withContext(Dispatchers.Main.immediate) {
        val result = CompletableDeferred<String>()
        webView?.evaluateJavascript(script) { value -> result.complete(value ?: "null") }
            ?: error("汽水登录安全页面未初始化")
        result.await()
    }

    private suspend fun invokeBridge(functionName: String, payload: JSONObject? = null): String {
        val requestId = UUID.randomUUID().toString()
        val result = CompletableDeferred<String>()
        callbacks[requestId] = result
        val args = buildString {
            append(JSONObject.quote(requestId))
            if (payload != null) append(',').append(payload.toString())
        }
        withContext(Dispatchers.Main.immediate) {
            webView?.evaluateJavascript(
                "window.$functionName && window.$functionName($args);",
                null,
            ) ?: error("汽水登录安全页面未初始化")
        }
        return try {
            withTimeout(REQUEST_TIMEOUT_MS + 5_000L) { result.await() }
        } finally {
            callbacks.remove(requestId)
        }
    }

    private suspend fun collectCookies(pathname: String): String = withContext(Dispatchers.IO) {
        val manager = CookieManager.getInstance()
        val merged = linkedMapOf<String, String>()
        (COOKIE_ORIGINS + (API_BASE + pathname)).forEach { origin ->
            manager.getCookie(origin).orEmpty().split(';').forEach { part ->
                val index = part.indexOf('=')
                if (index > 0) {
                    val name = part.substring(0, index).trim()
                    val value = part.substring(index + 1).trim()
                    if (name.isNotBlank() && value.isNotBlank()) merged[name] = value
                }
            }
        }
        merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun loadOrCreateIdentity(owner: QishuiPassportOwner): Identity {
        val preferences = context.getSharedPreferences(owner.preferencesName, Context.MODE_PRIVATE)
        fun value(key: String, create: () -> String): String = preferences.getString(key, null)
            ?.takeIf(String::isNotBlank)
            ?: create().also { preferences.edit().putString(key, it).apply() }
        val storedMsToken = preferences.getString(KEY_MS_TOKEN, null).orEmpty()
        val msToken = storedMsToken.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{118}==$")) }
            ?: (Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(88).also(secureRandom::nextBytes)) + "==")
                .also { preferences.edit().putString(KEY_MS_TOKEN, it).apply() }
        return Identity(
            deviceId = value(KEY_DEVICE_ID) { randomDigits(16, 8) },
            installId = value(KEY_INSTALL_ID) { randomDigits(15, 8) },
            verifyPortraitId = value(KEY_VERIFY_PORTRAIT) { "${UUID.randomUUID()}.login" },
            computerName = value(KEY_COMPUTER_NAME) {
                if (owner == QishuiPassportOwner.MAIN) "SONG" else "SONG-${randomHex(4)}"
            },
            msToken = msToken,
        )
    }

    private fun randomDigits(length: Int, firstMax: Int): String = buildString(length) {
        append(secureRandom.nextInt(firstMax).plus(1))
        repeat(length - 1) { append(secureRandom.nextInt(10)) }
    }

    private fun randomHex(byteCount: Int): String = ByteArray(byteCount).also(secureRandom::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private fun encodeForm(values: Map<String, String>): String {
        val form = FormBody.Builder().apply { values.forEach { (name, value) -> add(name, value) } }.build()
        return Buffer().also(form::writeTo).readUtf8()
    }

    private fun md5(value: String): String = MessageDigest.getInstance("MD5")
        .digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun String.toHttpUrlOrNullSafe() = runCatching { toHttpUrl() }.getOrNull()

    private companion object {
        const val LOG_TAG = "QishuiPassport"
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_INSTALL_ID = "install_id"
        const val KEY_VERIFY_PORTRAIT = "verify_portrait_id"
        const val KEY_COMPUTER_NAME = "computer_name"
        const val KEY_MS_TOKEN = "ms_token"
        const val API_BASE = "https://api.qishui.com"
        const val AUTH_PATH = "/.__songguo_qishui_auth__/"
        const val SEED_URL = "$API_BASE${AUTH_PATH}security_seed.html"
        const val HOST_URL = "$API_BASE${AUTH_PATH}security_host.html"
        const val SDK_GLUE_URL = "$API_BASE${AUTH_PATH}sdk-glue.js"
        const val OFFICIAL_GLUE_URL =
            "https://lf-headquarters-speed.yhgfb-cn-static.com/obj/rc-client-security/web/glue/1.0.0.36/sdk-glue.js"
        const val OFFICIAL_BDMS_URL =
            "https://lf-headquarters-speed.yhgfb-cn-static.com/obj/rc-client-security/web/stable/1.0.0.41/bdms.js"
        const val AID = "386088"
        const val APP_VERSION = "3.5.2"
        const val PASSPORT_SDK_VERSION = "2.4.13"
        const val VERIFY_SDK_VERSION = "1.0.29"
        const val SECURE_SDK_VERSION = "3.3.5"
        const val BDMS_VERSION = "1.0.0.41"
        const val BRIDGE_NAME = "SongguoQishuiBridge"
        const val PAGE_LOAD_TIMEOUT_MS = 20_000L
        const val SECURITY_READY_TIMEOUT_MS = 20_000L
        const val REQUEST_TIMEOUT_MS = 30_000L
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) SodaMusic/3.2.1 Chrome/136.0.7103.59 " +
            "Electron/36.4.0-rs.22.release.main.1 TTElectron/36.4.0-rs.22.release.main.1 Safari/537.36"
        val COOKIE_ORIGINS = listOf(API_BASE, "https://qishui.com", "https://www.qishui.com")
    }
}
