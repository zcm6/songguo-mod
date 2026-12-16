package com.songguomusic.app.network

import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * Shares uncredentialed connection resources, not request policies or account state.
 * Independent dispatchers retain each role's queue and cancellation ownership.
 */
@Singleton
class SongHttpClients @Inject constructor() {
    @Volatile
    private var transportInitialized = false

    private val transport by lazy {
        transportInitialized = true
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .build()
    }

    /**
     * Evicts idle pooled TCP sockets (e.g. after long background pause / Doze / network handoff)
     * so URL refresh and audio streaming immediately open fresh sockets instead of stalling 15-18s
     * on half-open dead sockets. Safe to call off the main thread; no-op before first network use.
     */
    fun evictIdleConnections() {
        if (!transportInitialized) return
        runCatching { transport.connectionPool.evictAll() }
    }

    /** Existing platform/API defaults; explicit per-request headers still win. */
    val api: OkHttpClient by lazy {
        val apiDispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        }
        transport.newBuilder()
            .dispatcher(apiDispatcher)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val original = chain.request()
                val request = original.newBuilder().apply {
                    if (original.header("User-Agent") == null) header("User-Agent", API_USER_AGENT)
                    if (original.header("Referer") == null && original.url.host.endsWith("music.163.com")) {
                        header("Referer", "https://music.163.com/")
                    }
                }.build()
                chain.proceed(request)
            }
            .build()
    }

    val downloadCdn: OkHttpClient by lazy {
        transport.newBuilder()
            .dispatcher(Dispatcher())
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .authenticator(okhttp3.Authenticator.NONE)
            .proxyAuthenticator(okhttp3.Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** LRCLIB retains its own UA and no API interceptor, cookie jar or authenticator. */
    val lyrics: OkHttpClient by lazy {
        val lyricsDispatcher = Dispatcher(api.dispatcher.executorService).apply {
            maxRequestsPerHost = 10
        }
        transport.newBuilder()
            .dispatcher(lyricsDispatcher)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("User-Agent", LYRICS_USER_AGENT).build())
            }
            .build()
    }

    /** Same artwork budget/timeouts; Coil continues to own its memory/disk cache. */
    val artwork: OkHttpClient by lazy { artworkHttpClient(transport, api.dispatcher.executorService) }

    /** Anonymous update transport; no account/API interceptor may be inherited here. */
    val updates: OkHttpClient by lazy {
        transport.newBuilder()
            .dispatcher(Dispatcher(api.dispatcher.executorService))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()
    }

    /**
     * Media3 keeps DataSpec headers and streaming/cancellation ownership. Its old
     * platform UA is supplied only when absent; Factory.setUserAgent would append
     * another value after DataSpec headers. Playback has no API/account defaults.
     */
    val playback: OkHttpClient by lazy {
        val platformUserAgent = System.getProperty("http.agent")
        transport.newBuilder()
            .dispatcher(Dispatcher(api.dispatcher.executorService))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .addInterceptor { chain ->
                val original = chain.request()
                val request = if (original.header("User-Agent") == null && platformUserAgent != null) {
                    original.newBuilder().header("User-Agent", platformUserAgent).build()
                } else original
                chain.proceed(request)
            }
            .build()
    }

    companion object {
        internal const val API_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"
        internal const val LYRICS_USER_AGENT = "SongguoMusic/0.1.0 (Android; personal use)"
    }
}

/** Default remains available for isolated loaders; production supplies the shared transport. */
internal fun artworkHttpClient(
    transport: OkHttpClient = OkHttpClient.Builder().build(),
    executorService: java.util.concurrent.ExecutorService? = null,
): OkHttpClient =
    transport.newBuilder()
        .dispatcher((if (executorService != null) Dispatcher(executorService) else Dispatcher()).apply {
            maxRequests = 32
            maxRequestsPerHost = 12
        })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        // No whole-call deadline: queued and progressing large covers keep their original budget.
        .build()
