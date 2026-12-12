package com.songguomusic.app.data.remote

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Base64
import androidx.annotation.RequiresApi
import com.songguomusic.app.data.model.neteaseEncodeTypeForLevel
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer

/**
 * Minimal Android implementation of NetEase's current XEAPI transport.
 *
 * The playback endpoint no longer accepts the old clear-text `/api` request for account quality
 * negotiation. XEAPI is deliberately isolated from the existing EAPI login client because its
 * X25519/GCM envelope and encrypted binary response are a different protocol.
 */
internal class NeteaseXeapiClient(
    private val client: OkHttpClient,
    private val json: Json,
    context: Context,
) {
    private data class PublicKeyState(
        val version: String,
        val publicKey: ByteArray,
        val sk: String,
        val nextUpdateTime: Long,
    )

    private val random = SecureRandom()
    private val keyMutex = Mutex()
    private val appContext = context.applicationContext
    private val deviceId by lazy { buildDeviceId(appContext) }

    @Volatile
    private var publicKeyState: PublicKeyState? = null

    suspend fun warmPlaybackTransport() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        withContext(Dispatchers.IO) {
            readAttemptOrNull { currentPublicKey(forceRefresh = false) }
        }
    }

    suspend fun playbackUrl(
        ids: String,
        level: String,
        immerseType: String?,
        sessionCookie: String?,
    ): NeteasePlaybackResponse = withContext(Dispatchers.IO) {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            "XEAPI requires Android 13 or newer"
        }
        val firstState = currentPublicKey(forceRefresh = false)
        runCatching {
            postPlayback(firstState, ids, level, immerseType, sessionCookie)
        }.getOrElse { firstError ->
            // A rotated server key is indistinguishable from an invalid envelope at this layer.
            // Refresh exactly once; callers still retain the proven EAPI/plain fallback.
            val refreshed = currentPublicKey(forceRefresh = true)
            runCatching {
                postPlayback(refreshed, ids, level, immerseType, sessionCookie)
            }.getOrElse { throw firstError }
        }
    }

    private suspend fun currentPublicKey(forceRefresh: Boolean): PublicKeyState = keyMutex.withLock {
        val now = System.currentTimeMillis()
        publicKeyState?.takeIf {
            !forceRefresh && (it.nextUpdateTime <= 0L || now + KEY_EXPIRY_SKEW_MS < it.nextUpdateTime)
        }?.let { return@withLock it }
        registerPublicKey(publicKeyState?.version.orEmpty()).also { publicKeyState = it }
    }

    private suspend fun registerPublicKey(currentVersion: String): PublicKeyState {
        val nonce = buildString(16) { repeat(16) { append(random.nextInt(10)) } }
        val timestamp = System.currentTimeMillis().toString()
        val signature = xeapiSign(timestamp, nonce)
        val form = FormBody.Builder()
            .add("appVersion", APP_VERSION)
            .add("currentKeyVersion", currentVersion)
            .add("deviceId", deviceId)
            .add("nonce", nonce)
            .add("os", "android")
            .add("requestType", "active")
            .add("signature", signature)
            .add("t1", "")
            .add("t2", "")
            .add("timestamp", timestamp)
            .add("uid", "")
            .build()
        val request = Request.Builder()
            .url(PUBLIC_KEY_URL)
            .header("User-Agent", ANDROID_USER_AGENT)
            .header("Cookie", "deviceId=$deviceId")
            .post(form)
            .build()
        val payload = client.newCall(request).readCancellable { response ->
            val body = response.body?.string().orEmpty()
            check(response.isSuccessful && body.isNotBlank()) {
                "NetEase XEAPI key request HTTP ${response.code}"
            }
            json.parseToJsonElement(body).jsonObject
        }
        check(payload["code"]?.jsonPrimitive?.longOrNull == 200L) {
            "NetEase XEAPI key request rejected"
        }
        val data = payload["data"]?.jsonObject ?: error("NetEase XEAPI key response missing data")
        val responseTimestamp = data["timestamp"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val responseSignature = data["signature"]?.jsonPrimitive?.contentOrNull.orEmpty()
        check(responseTimestamp.isNotBlank() && MessageDigest.isEqual(
            xeapiSign(responseTimestamp, nonce).toByteArray(),
            responseSignature.toByteArray(),
        )) { "NetEase XEAPI key response signature mismatch" }
        val encryptedData = data["encryptedData"]?.jsonPrimitive?.contentOrNull
            ?: error("NetEase XEAPI key response missing encrypted data")
        val decrypted = aesEcb(
            key = XEAPI_STATIC_KEY,
            input = Base64.decode(encryptedData, Base64.DEFAULT),
            mode = Cipher.DECRYPT_MODE,
        ).toString(Charsets.UTF_8)
        val state = json.parseToJsonElement(decrypted).jsonObject
        val rawPublicKey = Base64.decode(
            state["publicKey"]?.jsonPrimitive?.contentOrNull
                ?: error("NetEase XEAPI key response missing public key"),
            Base64.DEFAULT,
        )
        check(rawPublicKey.size == 32) { "NetEase XEAPI public key has invalid length" }
        return PublicKeyState(
            version = state["version"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            publicKey = rawPublicKey,
            sk = state["sk"]?.jsonPrimitive?.contentOrNull
                ?: error("NetEase XEAPI key response missing session token"),
            nextUpdateTime = state["nextUpdateTime"]?.jsonPrimitive?.longOrNull ?: 0L,
        )
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun postPlayback(
        state: PublicKeyState,
        ids: String,
        level: String,
        immerseType: String?,
        sessionCookie: String?,
    ): NeteasePlaybackResponse {
        val fields = linkedMapOf(
            "ids" to ids,
            "level" to level,
            "encodeType" to neteaseEncodeTypeForLevel(level),
        )
        immerseType?.takeIf(String::isNotBlank)?.let { fields["immerseType"] = it }
        val envelope = encryptEnvelope(state, fields)
        val session: MutableMap<String, String> =
            parseCookie(sessionCookie.orEmpty()).toMutableMap()
        val release = Build.VERSION.RELEASE
        session["os"] = "android"
        session["osver"] = if (release.isNullOrBlank()) "14" else release
        session["appver"] = APP_VERSION
        session["buildver"] = (System.currentTimeMillis() / 1_000L).toString()
        session["deviceId"] = deviceId
        session["sDeviceId"] = deviceId
        val form = FormBody.Builder()
            .add("B", envelope.first)
            .add("S", envelope.second)
            .add("R", envelope.third)
            .build()
        val request = Request.Builder()
            .url(PLAYBACK_URL)
            .header("User-Agent", ANDROID_USER_AGENT)
            .header("X-Client-Enc-State", "ENCRYPTED")
            .header("x-aeapi", "true")
            .header("x-deviceid", deviceId)
            .header("x-sdeviceid", deviceId)
            .header("x-os", "android")
            .header("x-osver", session.getValue("osver"))
            .header("x-appver", APP_VERSION)
            .header("x-buildver", session.getValue("buildver"))
            .header("Cookie", session.entries.joinToString("; ") { "${it.key}=${it.value}" })
            .apply { session["MUSIC_U"]?.let { header("x-music-u", it) } }
            .post(form)
            .build()
        val encryptedResponse = executeCallBytesCancellable(client.newCall(request))
        val decrypted = aesEcb(EAPI_KEY, encryptedResponse, Cipher.DECRYPT_MODE)
        val plain = if (decrypted.size >= 2 && decrypted[0] == 0x1f.toByte() && decrypted[1] == 0x8b.toByte()) {
            GZIPInputStream(ByteArrayInputStream(decrypted)).use { it.readBytes() }
        } else {
            decrypted
        }
        return json.decodeFromString(plain.toString(Charsets.UTF_8))
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun encryptEnvelope(
        state: PublicKeyState,
        fields: LinkedHashMap<String, String>,
    ): Triple<String, String, String> {
        val dynamicKey = ByteArray(16).also(random::nextBytes)
        val formBody = FormBody.Builder().apply {
            fields.forEach { (key, value) -> add(key, value) }
        }.build()
        val encodedBody = Buffer().use { buffer ->
            formBody.writeTo(buffer)
            buffer.readUtf8()
        }
        val plaintext = json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("body", JsonPrimitive(Base64.encodeToString(encodedBody.toByteArray(), Base64.NO_WRAP)))
                put("queryString", JsonPrimitive("e_r=true"))
            },
        ).toByteArray(Charsets.UTF_8)
        val staticCiphertext = aesEcb(XEAPI_STATIC_KEY, plaintext, Cipher.ENCRYPT_MODE)
        val transformed = midTransform(staticCiphertext)
        val b = aesEcb(dynamicKey, transformed, Cipher.ENCRYPT_MODE)

        val (ephemeralPublic, sharedSecret) = Api33X25519.exchange(state.publicKey)
        val prk = hmacSha256(ByteArray(32), sharedSecret.takeIf(ByteArray::isNotEmpty) ?: ByteArray(32))
        val aesKey = hmacSha256(prk, ephemeralPublic + byteArrayOf(1)).copyOf(16)
        val iv = ByteArray(12).also(random::nextBytes)
        val gcm = Cipher.getInstance("AES/GCM/NoPadding")
        gcm.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        val sPayload = "${Base64.encodeToString(dynamicKey, Base64.NO_WRAP)}|android|${state.sk}"
            .toByteArray(Charsets.UTF_8)
        val s = ephemeralPublic + iv + gcm.doFinal(sPayload)
        val r = aesEcb(
            XEAPI_STATIC_KEY,
            "${state.version}|".toByteArray(Charsets.UTF_8),
            Cipher.ENCRYPT_MODE,
        )
        return Triple(
            Base64.encodeToString(b, Base64.NO_WRAP),
            Base64.encodeToString(s, Base64.NO_WRAP),
            Base64.encodeToString(r, Base64.NO_WRAP),
        )
    }

    private fun midTransform(input: ByteArray): ByteArray {
        val mask = ByteArray(16).also(random::nextBytes)
        val xored = ByteArray(input.size) { index ->
            (input[index].toInt() xor mask[index and 0x0f].toInt()).toByte()
        }
        val base64 = Base64.encode(xored, Base64.NO_WRAP)
        val rotation = if (base64.isEmpty()) 0 else (mask[0].toInt() and 0x0f) % base64.size
        return mask + base64.copyOfRange(rotation, base64.size) + base64.copyOfRange(0, rotation)
    }

    private fun xeapiSign(timestamp: String, nonce: String): String = Base64.encodeToString(
        hmacSha256(XEAPI_SIGN_KEY.toByteArray(Charsets.UTF_8), (timestamp + nonce).toByteArray()),
        Base64.NO_WRAP,
    )

    private fun hmacSha256(key: ByteArray, value: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(value)
        }

    private fun aesEcb(key: ByteArray, input: ByteArray, mode: Int): ByteArray =
        Cipher.getInstance("AES/ECB/PKCS5Padding").run {
            init(mode, SecretKeySpec(key, "AES"))
            doFinal(input)
        }

    private suspend fun executeCallBytesCancellable(call: Call): ByteArray =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: okhttp3.Response) {
                    try {
                        response.use { res ->
                            val bytes = res.body?.bytes() ?: ByteArray(0)
                            if (!res.isSuccessful || bytes.isEmpty()) {
                                if (cont.isActive) {
                                    cont.resumeWithException(IllegalStateException("NetEase XEAPI playback HTTP ${res.code}"))
                                }
                            } else if (cont.isActive) {
                                cont.resume(bytes)
                            }
                        }
                    } catch (error: Throwable) {
                        if (cont.isActive) cont.resumeWithException(error)
                    }
                }
            })
        }

    private fun parseCookie(cookie: String): Map<String, String> = buildMap {
        cookie.split(';').forEach { segment ->
            val index = segment.indexOf('=')
            if (index <= 0) return@forEach
            val key = segment.substring(0, index).trim()
            val rawValue = segment.substring(index + 1).trim()
            val decoded = if ('%' in rawValue) {
                runCatching { URLDecoder.decode(rawValue.replace("+", "%2B"), "UTF-8") }.getOrDefault(rawValue)
            } else {
                rawValue
            }
            put(key, decoded)
        }
    }

    private object Api33X25519 {
        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        fun exchange(peerRaw: ByteArray): Pair<ByteArray, ByteArray> {
            // Android's XDH provider defaults to X25519. Some OEM providers advertise XDH but
            // reject NamedParameterSpec during explicit initialization, so use the documented
            // provider default instead of failing before the key exchange begins.
            val generator = KeyPairGenerator.getInstance("XDH")
            val pair = generator.generateKeyPair()
            val peer = KeyFactory.getInstance("XDH").generatePublic(
                X509EncodedKeySpec(X25519_SPKI_PREFIX + peerRaw),
            )
            val agreement = KeyAgreement.getInstance("XDH").apply {
                init(pair.private)
                doPhase(peer, true)
            }
            return pair.public.encoded.takeLast(32).toByteArray() to agreement.generateSecret()
        }
    }

    private companion object {
        const val APP_VERSION = "9.5.61"
        const val PUBLIC_KEY_URL = "https://interface.music.163.com/api/gorilla/anti/crawler/security/key/get"
        const val PLAYBACK_URL = "https://interface3.music.163.com/xeapi/song/enhance/player/url/v1"
        const val ANDROID_USER_AGENT =
            "NeteaseMusic/9.5.61.260802021928(9005061);Dalvik/2.1.0 (Linux; U; Android 12; HBN-AL00 Build/cd737a2.0)"
        const val XEAPI_SIGN_KEY =
            "mUHCwVNWJbunMqAHf5MImuirT6plvs6VSFW62MGHstFQxhBGdEoIhLItH3djc4+FB/OKty3+lL2rGeoFBpVe5g=="
        const val KEY_EXPIRY_SKEW_MS = 60_000L
        val XEAPI_STATIC_KEY = hex(
            "ab1d5a430f6bb04a3f01e81ddd72bd916d5ce591248ac128714806d7f8fb1b84",
        )
        val EAPI_KEY = "e82ckenh8dichen8".toByteArray(Charsets.UTF_8)
        val X25519_SPKI_PREFIX = hex("302a300506032b656e032100")

        fun buildDeviceId(context: Context): String {
            val androidId = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ANDROID_ID,
            ).orEmpty().ifBlank { "mineradio" }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("songguo:$androidId".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
            return "songguo_${digest.take(32)}"
        }

        fun hex(value: String): ByteArray = value.chunked(2)
            .map { it.toInt(16).toByte() }
            .toByteArray()
    }
}
