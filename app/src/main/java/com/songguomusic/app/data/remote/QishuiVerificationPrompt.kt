package com.songguomusic.app.data.remote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

internal class QishuiVerificationException(val userMessage: String) : Exception(userMessage)

private const val VERIFY_ORIGIN = "https://api.qishui.com/.__songguo_qishui_verify__/"
private const val VERIFY_PAGE = VERIFY_ORIGIN + "index.html"
private const val VERIFY_LOAD_ERROR = "汽水官方验证暂时无法加载，请检查网络后重新获取二维码"
internal const val QISHUI_VERIFY_TIMEOUT_MS = 180_000L

/** A single visible verification surface. Neither the challenge nor the input enters saved state. */
class QishuiVerificationPrompt internal constructor(
    private val arguments: JSONObject,
    private val userAgent: String,
) {
    private val result = CompletableDeferred<String>()
    private val busy = MutableStateFlow(true)
    val loading = busy.asStateFlow()
    private var current: WebView? = null

    suspend fun await(): String = withTimeoutOrNull(QISHUI_VERIFY_TIMEOUT_MS) { result.await() }
        ?: throw QishuiVerificationException("汽水安全验证已超时，请重新获取二维码")

    fun cancel() = fail("已取消汽水安全验证，请重新获取二维码")

    private fun fail(message: String) {
        result.completeExceptionally(QishuiVerificationException(message))
    }

    /** Called on main. Only the pinned local document may start the server-provided widget.
     * This WebView shares the Passport cookie jar, but has no access to its native bridge. */
    @SuppressLint("SetJavaScriptEnabled")
    fun createView(context: Context): WebView {
        val view = WebView(context)
        if (result.isCompleted) return view
        current = view
        busy.value = true
        view.setBackgroundColor(Color.WHITE)
        view.isSaveEnabled = false
        view.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgent
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?) = true
        }
        val assets = context.applicationContext.assets
        val started = SystemClock.elapsedRealtime()
        view.webViewClient = object : WebViewClient() {
            private var launched = false

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                if (request.isForMainFrame) true else request.url.scheme != "https"

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (!url.startsWith(VERIFY_ORIGIN)) {
                    return if (request.isForMainFrame || request.url.scheme != "https") blocked() else null
                }
                val name = url.removePrefix(VERIFY_ORIGIN)
                val mime = when (name) {
                    "index.html" -> "text/html"
                    "verify.js", "react.production.min.js", "react-dom.production.min.js" -> "application/javascript"
                    else -> return blocked()
                }
                val input = runCatching { assets.open("qishui_verification/$name") }.getOrNull() ?: return blocked()
                return WebResourceResponse(mime, "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store"), input)
            }

            private fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (current === view && (launched || url != VERIFY_PAGE)) {
                    view.stopLoading()
                    fail(VERIFY_LOAD_ERROR)
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (current !== view || result.isCompleted || launched || url != VERIFY_PAGE || view.url != VERIFY_PAGE) return
                launched = true
                val json = JSONObject.quote(arguments.toString())
                view.evaluateJavascript(
                    "typeof songStartVerification === 'function' && (songStartVerification(JSON.parse($json)), true)"
                ) { ok ->
                    if (current !== view || result.isCompleted) return@evaluateJavascript
                    if (ok != "true") fail(VERIFY_LOAD_ERROR) else observe(view)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (current === view && request.isForMainFrame) fail(VERIFY_LOAD_ERROR)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (current === view) fail(VERIFY_LOAD_ERROR)
                return true
            }
        }
        view.postDelayed({
            if (current === view && busy.value && !result.isCompleted &&
                SystemClock.elapsedRealtime() - started >= 25_000L
            ) fail(VERIFY_LOAD_ERROR)
        }, 25_000L)
        view.loadUrl(VERIFY_PAGE)
        return view
    }

    private fun observe(view: WebView) {
        if (current !== view || result.isCompleted) return
        if (view.url != VERIFY_PAGE) return fail(VERIFY_LOAD_ERROR)
        view.evaluateJavascript("window.songVerificationStatus()") { raw ->
            if (current !== view || result.isCompleted) return@evaluateJavascript
            val reply = runCatching {
                require(raw.length <= 4096)
                JSONObject(JSONTokener(raw).nextValue() as String)
            }.getOrNull()
            when (reply?.optString("state")) {
                "complete" -> result.complete(reply.optString("proof").takeIf { it.length <= 512 }.orEmpty())
                "cancelled" -> cancel()
                "interactive", "loading" -> {
                    busy.value = reply.optString("state") == "loading"
                    view.postDelayed({ observe(view) }, 250L)
                }
                else -> fail(VERIFY_LOAD_ERROR)
            }
        }
    }

    internal fun stopVerification() {
        cancel()
        current?.let { view ->
            current = null
            view.stopLoading()
            view.settings.javaScriptEnabled = false
            view.webViewClient = WebViewClient()
            view.loadUrl("about:blank")
        }
    }

    fun releaseView(view: WebView) {
        if (current === view) current = null
        view.stopLoading()
        view.webChromeClient = null
        view.webViewClient = WebViewClient()
        view.destroy()
    }
}
