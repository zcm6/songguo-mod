package com.songguomusic.app.data.remote.catalog

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Bounded, cancellable metadata reads. Never log URLs, request headers or response bodies. */
@Singleton
class CatalogHttp @Inject constructor(client: OkHttpClient, private val json: Json) {
    private val client = client.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    private val anonymousDirectoryClient = this.client.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .followRedirects(false)
        .build()

    internal suspend fun getAnonymousDirectory(url: HttpUrl): JsonObject {
        val request = Request.Builder().url(url).header("User-Agent", "SongguoMusic")
            .header("Accept", "application/json").get().build()
        return decode(execute(request, anonymousDirectoryClient))
    }

    suspend fun get(
        url: String,
        referer: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): JsonObject = decode(getText(url, referer, headers))

    suspend fun getText(
        url: String,
        referer: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): String = execute(request(url, referer, headers).get().build())

    suspend fun postJson(
        url: String,
        payload: JsonObject,
        referer: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): JsonObject = decode(execute(request(url, referer, headers)
        .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()))

    suspend fun postForm(
        url: String,
        fields: Map<String, String>,
        referer: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): JsonObject = decode(execute(request(url, referer, headers)
        .post(FormBody.Builder().apply { fields.forEach { (key, value) -> add(key, value) } }.build()).build()))

    private fun request(url: String, referer: String?, headers: Map<String, String>): Request.Builder =
        Request.Builder().url(url).apply {
            referer?.let { header("Referer", it) }
            headers.forEach { (key, value) -> header(key, value) }
        }

    private fun decode(text: String): JsonObject = try {
        json.parseToJsonElement(text) as? JsonObject
            ?: throw CatalogLoadException("平台返回的资料格式暂不支持，请稍后重试")
    } catch (error: CatalogLoadException) {
        throw error
    } catch (error: Exception) {
        throw CatalogLoadException("平台资料暂时无法读取，请稍后重试", error)
    }

    private suspend fun execute(request: Request, transport: OkHttpClient = client): String = suspendCancellableCoroutine { continuation ->
        val call = transport.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(
                    CatalogLoadException("连接音乐平台失败，请检查网络后重试", error),
                )
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        if (!it.isSuccessful) throw CatalogLoadException(
                            when {
                                it.code == 429 -> "请求较频繁，请稍后重试"
                                transport !== anonymousDirectoryClient -> "平台资料暂时不可用，请稍后重试"
                                it.code == 401 || it.code == 403 -> "平台拒绝访问这份资料（HTTP ${it.code}）"
                                else -> "平台未提供公开目录资料（HTTP ${it.code}），请稍后重试"
                            },
                        )
                        val body = it.body ?: throw CatalogLoadException("平台未返回资料，请稍后重试")
                        val bytes = body.byteStream().use { stream ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = stream.read(buffer)
                                if (count < 0) break
                                if (output.size() + count > 4 * 1024 * 1024) {
                                    throw CatalogLoadException("平台资料过大，请稍后重试")
                                }
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                        bytes.toString(body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
                    }
                    if (continuation.isActive) continuation.resume(text)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }
}
