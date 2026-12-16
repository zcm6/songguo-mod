package com.songguomusic.app.data.remote

import android.net.Uri
import android.util.Log
import com.songguomusic.app.data.model.MusicSource
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal data class QqQrAuthorization(
    val uin: String,
    val ptsigx: String,
)

internal fun validatedQqCheckSigUrl(callbackUrl: String): HttpUrl? {
    val parsed = callbackUrl.replace("&amp;", "&").trim().toHttpUrlOrNull() ?: return null
    return parsed.takeIf {
        it.isHttps && it.host == "ssl.ptlogin2.graph.qq.com" && it.encodedPath == "/check_sig"
    }
}

internal fun parseQqQrAuthorization(callbackUrl: String): QqQrAuthorization? {
    val parsed = validatedQqCheckSigUrl(callbackUrl) ?: return null
    val uin = parsed.queryParameter("uin")?.trim().orEmpty()
    val ptsigx = parsed.queryParameter("ptsigx")?.trim().orEmpty()
    return if (uin.isBlank() || ptsigx.isBlank()) null else QqQrAuthorization(uin, ptsigx)
}

internal fun parseQqOAuthCode(baseUrl: HttpUrl, location: String): String? =
    baseUrl.resolve(location)?.queryParameter("code")?.trim()?.takeIf(String::isNotBlank)

/**
 * OkHttp intentionally rejects a Set-Cookie whose Domain attributes do not match the response
 * URL. QQ occasionally emits its cross-subdomain login cookies in exactly that form. Because the
 * response itself comes from a pinned HTTPS QQ host and we only forward the result to QQ's OAuth
 * endpoints, retain the leading name/value pair when strict parsing rejects the attributes.
 */
internal fun parseResponseCookies(url: HttpUrl, values: List<String>): Map<String, String> = buildMap {
    fun keep(name: String, value: String) {
        if (value.isNotBlank() || get(name).isNullOrBlank()) put(name, value)
    }
    values.forEach { raw ->
        Cookie.parse(url, raw)?.let { keep(it.name, it.value) }
        // Some gateways illegally fold several Set-Cookie fields into one comma-delimited header.
        // Match only the start of that header or text immediately after a comma, never attributes
        // following a semicolon (Domain, Path, Expires, SameSite, ...).
        RAW_SET_COOKIE.findAll(raw).forEach { match ->
            val name = match.groupValues[1]
            val value = match.groupValues[2].trim().removeSurrounding("\"")
            keep(name, value)
        }
    }
}

private val RAW_SET_COOKIE = Regex("(?:^|,\\s*)([!#$%&'*+.^_`|~0-9A-Za-z-]+)=([^;,\\r\\n]*)")

internal fun mergeQqSessionCookies(
    target: MutableMap<String, String>,
    responseUrl: HttpUrl,
    setCookieHeaders: List<String>,
) {
    parseResponseCookies(responseUrl, setCookieHeaders).forEach { (key, value) -> target[key] = value }
}

internal fun buildQqConnectLoginPayload(gTk: Long, code: String): String = buildJsonObject {
    put("comm", buildJsonObject {
        put("tmeAppID", "qqmusic")
        put("tmeLoginType", 2)
        put("g_tk", gTk)
        put("platform", "yqq")
        put("ct", 24)
        put("cv", 0)
    })
    put("req", buildJsonObject {
        put("module", "QQConnectLogin.LoginServer")
        put("method", "QQLogin")
        put("param", buildJsonObject { put("code", code) })
    })
}.toString()

/**
 * Converts the provider-specific QQ/WeChat credential object into the cookie-shaped session
 * used by the existing account repository. All primitive fields are retained so refresh and
 * expiry metadata cannot be lost when the upstream response grows.
 */
internal fun qqLoginDataCookies(data: JsonObject, loginType: String): Map<String, String> = buildMap {
    data.forEach { (key, element) ->
        (element as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)?.let { put(key, it) }
    }

    fun value(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
        (data[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
    }.orEmpty()

    value("musicid", "musicId", "str_musicid", "strMusicid", "userid", "user_id", "uin")
        .takeIf(String::isNotBlank)?.let {
            put("musicid", it)
            put("str_musicid", it)
            put("uin", it)
            put("qqmusic_uin", it)
        }
    value("musickey", "music_key", "qqmusic_key", "qm_keyst", "strMusicKey", "str_music_key")
        .takeIf(String::isNotBlank)?.let {
            put("musickey", it)
            put("qqmusic_key", it)
            put("qm_keyst", it)
        }
    value("refresh_key", "refreshKey").takeIf(String::isNotBlank)?.let { put("refresh_key", it) }
    value("refresh_token", "refreshToken").takeIf(String::isNotBlank)?.let {
        put("refresh_token", it)
        if (loginType == "1") put("psrf_qqrefresh_token", it)
    }
    value("access_token", "accessToken", "wxaccess_token").takeIf(String::isNotBlank)?.let {
        put("access_token", it)
        if (loginType == "1") put("psrf_qqaccess_token", it) else put("wxaccess_token", it)
    }
    value("openid", "openId", "wxopenid", "strOpenid").takeIf(String::isNotBlank)?.let {
        put("openid", it)
        if (loginType == "1") put("psrf_qqopenid", it) else put("wxopenid", it)
    }
    value("unionid", "unionId", "wxunionid", "strUnionid").takeIf(String::isNotBlank)?.let {
        put("unionid", it)
        if (loginType == "1") put("psrf_qqunionid", it) else put("wxunionid", it)
    }
    value("nickname", "nick", "name").takeIf(String::isNotBlank)?.let { put("nickname", it) }
    value("avatar", "avatarUrl", "headpic", "head_url").takeIf(String::isNotBlank)?.let { put("qqmusic_avatar", it) }
    value("vipType", "vip_type", "viptype").takeIf(String::isNotBlank)?.let { put("vipType", it) }
    value("encryptUin", "encrypt_uin", "encryptuin").takeIf(String::isNotBlank)?.let { put("encryptUin", it) }
    value("encryptUin", "encrypt_uin", "encryptuin").takeIf(String::isNotBlank)?.let { put("euin", it) }
    value("expired_at", "expiredAt").takeIf(String::isNotBlank)?.let { put("psrf_access_token_expiresAt", it) }
    value("musickeyCreateTime", "musicKeyCreateTime").takeIf(String::isNotBlank)?.let { put("psrf_musickey_createtime", it) }
    value("loginType", "tmeLoginType").takeIf(String::isNotBlank)?.let {
        put("loginType", it)
        put("tmeLoginType", it)
    }
    put("login_type", loginType)
}

/** Never promotes generic QQ web cookies (p_skey/skey) to a QQ Music playback ticket. */
internal fun normalizeQqQrCookies(values: Map<String, String>): Map<String, String> = values.toMutableMap().apply {
    fun firstValue(vararg keys: String): String = keys.firstNotNullOfOrNull { key ->
        values[key]?.trim()?.takeIf(String::isNotBlank)
    }.orEmpty()

    val uin = firstValue(
        "uin", "ptui_loginuin", "luin", "pt2gguin", "superuin", "p_uin",
        "musicid", "str_musicid", "qqmusic_uin", "userid", "wxuin",
    )
    val musicKey = firstValue("qm_keyst", "qqmusic_key", "musickey", "music_key", "strMusicKey", "str_music_key")
    if (uin.isNotBlank()) {
        put("uin", uin)
        putIfAbsent("musicid", uin)
        putIfAbsent("qqmusic_uin", uin)
    }
    if (musicKey.isNotBlank()) {
        put("musickey", musicKey)
        put("qqmusic_key", musicKey)
        put("qm_keyst", musicKey)
    }
}

enum class PlatformQrLoginType(val source: MusicSource, val kugouEdition: KugouClientEdition? = null) {
    QQ(MusicSource.QQ),
    QQ_WECHAT(MusicSource.QQ),
    KUGOU(MusicSource.KUGOU, KugouClientEdition.STANDARD),
    KUGOU_CONCEPT(MusicSource.KUGOU, KugouClientEdition.CONCEPT),
    QISHUI(MusicSource.QISHUI),
    BODIAN(MusicSource.BODIAN),
}

data class PlatformQrLoginTicket(
    val id: String,
    val type: PlatformQrLoginType,
    val image: ByteArray? = null,
    val qrContent: String? = null,
    val expiresAt: Long,
) {
    override fun toString() = "PlatformQrLoginTicket(type=$type, redacted)"
}

sealed interface PlatformQrLoginResult {
    data object Waiting : PlatformQrLoginResult
    data object Scanned : PlatformQrLoginResult
    data class Success(val session: PlatformSession) : PlatformQrLoginResult
    data object Expired : PlatformQrLoginResult
    data class Failed(val message: String, val retryable: Boolean = true) : PlatformQrLoginResult
}

internal enum class DedicatedQrScope {
    MAIN, DEDICATED;

    suspend fun saveVerified(
        cookie: String,
        main: suspend (String) -> PlatformSession,
        dedicated: (suspend (String) -> PlatformSession)?,
    ): PlatformSession = when (this) {
        MAIN -> main(cookie)
        DEDICATED -> requireNotNull(dedicated)(qqRequestCookie(cookie))
    }
}

internal enum class QishuiLoginScope(val owner: QishuiPassportOwner) {
    MAIN(QishuiPassportOwner.MAIN), DEDICATED(QishuiPassportOwner.DEDICATED);

    suspend fun saveVerified(
        cookie: String,
        main: suspend (String) -> PlatformSession,
        dedicated: (suspend (String) -> PlatformSession)?,
    ): PlatformSession = when (this) {
        MAIN -> main(cookie)
        DEDICATED -> requireNotNull(dedicated)(cookie)
    }
}

internal class QishuiVerificationSlots<T : Any> {
    private val slots = QishuiLoginScope.entries.associateWith { MutableStateFlow<T?>(null) }
    operator fun get(scope: QishuiLoginScope) = slots.getValue(scope)
}

/** Direct QR protocols used by the official QQ/WeChat and Kugou login clients. */
@Singleton
class PlatformQrLoginRepository internal constructor(
    private val client: OkHttpClient,
    private val json: Json,
    accounts: () -> PlatformAccountRepository,
    qishuiPassport: () -> QishuiPassportWebRuntime,
    bodianApi: () -> BodianApiClient,
    private val now: () -> Long,
) {
    @Inject internal constructor(
        client: OkHttpClient, json: Json, accounts: PlatformAccountRepository,
        qishuiPassport: QishuiPassportWebRuntime, bodianApi: BodianApiClient,
    ) : this(client, json, { accounts }, { qishuiPassport }, { bodianApi }, System::currentTimeMillis)

    private val accounts by lazy(accounts)
    private val qishuiPassport by lazy(qishuiPassport)
    private val bodianApi by lazy(bodianApi)
    private sealed interface Pending {
        sealed class QqLogin(val scope: DedicatedQrScope, val expiresAt: Long) : Pending
        class Qq(
            scope: DedicatedQrScope,
            expiresAt: Long,
            val qrsig: String,
            val cookies: ConcurrentHashMap<String, String>,
        ) : QqLogin(scope, expiresAt)
        class Wechat(scope: DedicatedQrScope, expiresAt: Long, val uuid: String, val state: String) : QqLogin(scope, expiresAt)
        data class Kugou(val key: String, val edition: KugouClientEdition, val cookies: MutableMap<String, String>) : Pending
        class Qishui(
            val scope: QishuiLoginScope,
            val token: String,
            val isFrontier: Boolean,
            val cookies: MutableMap<String, String>,
            val verification: QishuiVerificationStep,
            var confirmedSession: Boolean = false,
            @Volatile var everScanned: Boolean = false,
            @Volatile var cooldownUntilMs: Long = 0L,
        ) : Pending
        data class Bodian(
            val qrCode: String,
            val devId: String,
        ) : Pending
    }

    private val verificationPrompts = QishuiVerificationSlots<QishuiVerificationPrompt>()
    internal val qishuiVerification = verificationPrompts[QishuiLoginScope.MAIN].asStateFlow()
    internal val dedicatedQishuiVerification = verificationPrompts[QishuiLoginScope.DEDICATED].asStateFlow()
    private val pending = ConcurrentHashMap<String, Pending>()
    internal val pendingCount get() = pending.size

    private val Pending.qqScope: DedicatedQrScope?
        get() = (this as? Pending.QqLogin)?.scope

    internal val dedicatedQqQr: DedicatedQqQr = object : DedicatedQqQr {
        override suspend fun create(type: PlatformQrLoginType) = createQqTicket(type, DedicatedQrScope.DEDICATED)

        override suspend fun check(ticket: PlatformQrLoginTicket, save: suspend (String) -> PlatformSession) =
            checkScoped(ticket, QishuiLoginScope.MAIN, save, DedicatedQrScope.DEDICATED)

        override fun discard(ticket: PlatformQrLoginTicket) {
            val state = pending[ticket.id] ?: return
            if (state.qqScope == DedicatedQrScope.DEDICATED) pending.remove(ticket.id, state)
        }
    }

    internal val dedicatedQr = object : DedicatedQishuiQr {
        override val verification = dedicatedQishuiVerification
        override suspend fun create() = withContext(Dispatchers.IO) { createQishui(QishuiLoginScope.DEDICATED) }
        override suspend fun check(ticket: PlatformQrLoginTicket, save: suspend (String) -> PlatformSession) =
            checkScoped(ticket, QishuiLoginScope.DEDICATED, save)
        override fun discard(ticket: PlatformQrLoginTicket) {
            val state = pending[ticket.id] as? Pending.Qishui ?: return
            if (state.scope == QishuiLoginScope.DEDICATED) pending.remove(ticket.id, state)
        }
    }

    suspend fun create(type: PlatformQrLoginType): PlatformQrLoginTicket = when (type) {
        PlatformQrLoginType.QQ, PlatformQrLoginType.QQ_WECHAT -> createQqTicket(type, DedicatedQrScope.MAIN)
        PlatformQrLoginType.KUGOU, PlatformQrLoginType.KUGOU_CONCEPT -> withContext(Dispatchers.IO) { createKugou(type) }
        PlatformQrLoginType.QISHUI -> withContext(Dispatchers.IO) { createQishui(QishuiLoginScope.MAIN) }
        PlatformQrLoginType.BODIAN -> withContext(Dispatchers.IO) { createBodian() }
    }

    suspend fun check(ticket: PlatformQrLoginTicket) = checkScoped(ticket, QishuiLoginScope.MAIN, null)

    private suspend fun checkScoped(
        ticket: PlatformQrLoginTicket, scope: QishuiLoginScope,
        onVerifiedCookie: (suspend (String) -> PlatformSession)?,
        qqScope: DedicatedQrScope = DedicatedQrScope.MAIN,
    ): PlatformQrLoginResult = withContext(Dispatchers.IO) {
        val state = pending[ticket.id] ?: return@withContext PlatformQrLoginResult.Expired
        if ((state.qqScope ?: DedicatedQrScope.MAIN) != qqScope) return@withContext PlatformQrLoginResult.Expired
        if (((state as? Pending.Qishui)?.scope ?: QishuiLoginScope.MAIN) != scope) {
            return@withContext PlatformQrLoginResult.Expired
        }
        val time = now()
        if (time >= ticket.expiresAt || (state is Pending.QqLogin && time >= state.expiresAt)) {
            pending.remove(ticket.id)
            return@withContext PlatformQrLoginResult.Expired
        }
        when (state) {
            is Pending.Qq -> checkQq(ticket, state, onVerifiedCookie)
            is Pending.Wechat -> checkWechat(ticket, state, onVerifiedCookie)
            is Pending.Kugou -> checkKugou(ticket, state)
            is Pending.Qishui -> qishuiPassport.beginQrLogin(scope.owner, state.verification.trace, beginning = false) {
                if (pending[ticket.id] !== state || System.currentTimeMillis() >= ticket.expiresAt) expired(ticket)
                else checkQishui(ticket, state, onVerifiedCookie)
            }
            is Pending.Bodian -> checkBodian(ticket, state)
        }
    }

    fun discard(ticket: PlatformQrLoginTicket?) {
        val state = ticket?.let { pending[it.id] } ?: return
        if (state.qqScope == DedicatedQrScope.DEDICATED) return
        if (state !is Pending.Qishui || state.scope == QishuiLoginScope.MAIN) pending.remove(ticket.id, state)
    }

    private suspend fun createQqTicket(type: PlatformQrLoginType, scope: DedicatedQrScope): PlatformQrLoginTicket {
        val time = now()
        pending.forEach { (id, state) ->
            if (state is Pending.QqLogin && time >= state.expiresAt) pending.remove(id, state)
        }
        val (image, state) = when (type) {
            PlatformQrLoginType.QQ -> createQq(scope)
            PlatformQrLoginType.QQ_WECHAT -> createWechat(scope)
            else -> error("仅支持 QQ 或微信扫码")
        }
        // Keep insertion on the caller's dispatcher. A cancelled handoff must release cookies too.
        currentCoroutineContext().ensureActive()
        return suspendCancellableCoroutine { continuation ->
            if (!continuation.isActive) return@suspendCancellableCoroutine
            val id = UUID.randomUUID().toString()
            val ticket = PlatformQrLoginTicket(id, type, image, null, state.expiresAt)
            pending[id] = state
            continuation.resume(ticket) { _, _, _ -> pending.remove(id, state) }
        }
    }

    private suspend fun createQq(scope: DedicatedQrScope): Pair<ByteArray, Pending.Qq> {
        val url = url(QQ_QR_SHOW, linkedMapOf(
            "appid" to "716027609", "e" to "2", "l" to "M", "s" to "3", "d" to "72",
            "v" to "4", "t" to "%.17f".format(java.util.Locale.US, System.currentTimeMillis() / 1000.0),
            "daid" to "383", "pt_3rd_aid" to "100497308",
        ))
        val request = Request.Builder().url(url).get().header("User-Agent", DESKTOP_UA)
            .header("Referer", "https://y.qq.com/").build()
        return client.newCall(request).readCancellable { response ->
            check(response.isSuccessful) { "QQ 二维码创建失败（HTTP ${response.code}）" }
            val image = response.body.bytes()
            check(image.isNotEmpty()) { "QQ 二维码图片为空" }
            val qrCookies = responseCookies(response.request.url, response.headers.values("Set-Cookie"))
            val qrsig = qrCookies["qrsig"].orEmpty()
            check(qrsig.isNotBlank()) { "QQ 二维码缺少 qrsig" }
            image to Pending.Qq(scope, now() + 2 * 60_000L, qrsig, ConcurrentHashMap(qrCookies))
        }
    }

    private suspend fun checkQq(ticket: PlatformQrLoginTicket, state: Pending.Qq,
        save: (suspend (String) -> PlatformSession)?,
    ): PlatformQrLoginResult {
        val params = linkedMapOf(
            "u1" to "https://graph.qq.com/oauth2.0/login_jump", "ptqrtoken" to hash33(state.qrsig).toString(),
            "ptredirect" to "0", "h" to "1", "t" to "1", "g" to "1", "from_ui" to "1",
            "ptlang" to "2052", "action" to "0-0-${System.currentTimeMillis()}", "js_ver" to "21072115",
            "js_type" to "1", "login_sig" to "", "pt_uistyle" to "40", "aid" to "716027609",
            "daid" to "383", "pt_3rd_aid" to "100497308", "has_onekey" to "1", "pttype" to "1",
            "service" to "ptqrlogin", "nodirect" to "0",
        )
        val request = Request.Builder().url(url(QQ_QR_CHECK, params)).get().header("User-Agent", DESKTOP_UA)
            .header("Referer", "https://xui.ptlogin2.qq.com/")
            .header("Cookie", joinCookies(state.cookies))
            .build()
        client.newCall(request).execute().use { response ->
            mergeQqSessionCookies(state.cookies, response.request.url, response.headers.values("Set-Cookie"))
            val raw = response.body?.string().orEmpty()
            val values = Regex("'([^']*)'").findAll(raw).map { it.groupValues[1] }.toList()
            if (values.size < 5) return PlatformQrLoginResult.Failed("QQ 登录状态返回格式异常")
            return when (values[0]) {
                "65" -> expired(ticket)
                "66" -> PlatformQrLoginResult.Waiting
                "67" -> PlatformQrLoginResult.Scanned
                "0" -> {
                    try {
                        completeQqConnectLogin(ticket, values[2], state.cookies.toMutableMap(), save)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        pending.remove(ticket.id)
                        PlatformQrLoginResult.Failed(error.message?.takeIf { save == null } ?: "QQ 音乐授权票据交换失败，请刷新二维码重试")
                    }
                }
                else -> PlatformQrLoginResult.Failed(values[4].ifBlank { "QQ 登录失败（${values[0]}）" })
            }
        }
    }

    /**
     * QQ's QR endpoint only authenticates the browser session. A usable QQ Music session needs
     * two additional explicit exchanges that a WebView would normally perform with JavaScript:
     * graph OAuth authorization followed by QQConnectLogin.QQLogin.
     */
    private suspend fun completeQqConnectLogin(
        ticket: PlatformQrLoginTicket,
        callbackUrl: String,
        cookies: MutableMap<String, String>,
        save: (suspend (String) -> PlatformSession)?,
    ): PlatformQrLoginResult {
        parseQqQrAuthorization(callbackUrl)
            ?: error("QQ 授权完成，但登录回调缺少 uin 或 ptsigx，请刷新二维码重试")
        val checkSigUrl = validatedQqCheckSigUrl(callbackUrl)
            ?: error("QQ 授权完成，但 check_sig 回调地址无效，请刷新二维码重试")
        val noRedirect = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        val checkSigRequest = Request.Builder().url(checkSigUrl).get()
            .header("User-Agent", DESKTOP_UA)
            .header("Referer", "https://xui.ptlogin2.qq.com/")
            .apply {
                joinCookies(cookies).takeIf(String::isNotBlank)?.let { header("Cookie", it) }
            }.build()
        noRedirect.newCall(checkSigRequest).execute().use { response ->
            val setCookieHeaders = response.headers.values("Set-Cookie")
            mergeQqSessionCookies(cookies, response.request.url, setCookieHeaders)
            check(response.code in 200..399) { "QQ check_sig 失败（HTTP ${response.code}）" }
        }

        val pSkey = cookies["p_skey"]?.takeIf(String::isNotBlank)
            ?: error("QQ 授权完成，但 check_sig 未返回 p_skey，请刷新二维码重试")
        val authorizeBody = FormBody.Builder()
            .add("response_type", "code")
            .add("client_id", QQ_CONNECT_APP_ID)
            .add("redirect_uri", QQ_REDIRECT)
            .add("scope", "get_user_info,get_app_friends")
            .add("state", "state")
            .add("switch", "")
            .add("from_ptlogin", "1")
            .add("src", "1")
            .add("update_auth", "1")
            .add("openapi", "1010_1030")
            .add("g_tk", qqGtkHash(pSkey).toString())
            .add("auth_time", System.currentTimeMillis().toString())
            .add("ui", UUID.randomUUID().toString())
            .build()
        val authorizeRequest = Request.Builder().url(QQ_AUTHORIZE).post(authorizeBody)
            .header("User-Agent", DESKTOP_UA)
            .header("Referer", QQ_LOGIN_JUMP)
            .header("Origin", "https://graph.qq.com")
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Cookie", joinCookies(cookies))
            .build()
        val oauthCode = noRedirect.newCall(authorizeRequest).execute().use { response ->
            responseCookies(response.request.url, response.headers.values("Set-Cookie"))
                .forEach { (key, value) -> cookies[key] = value }
            val location = response.header("Location").orEmpty()
            check(response.code in 300..399 && location.isNotBlank()) {
                "QQ OAuth 授权未返回跳转地址（HTTP ${response.code}）"
            }
            parseQqOAuthCode(response.request.url, location)
                ?: error("QQ OAuth 授权完成，但未返回 code")
        }

        val payload = buildQqConnectLoginPayload(qqGtkHash(pSkey), oauthCode)
        cookies["login_type"] = "1"
        cookies["tmeLoginType"] = "2"
        var lastError = "QQ 音乐播放票据交换失败"
        for (endpoint in QQ_MUSIC_ENDPOINTS) {
            try {
                // QQ's web client sends the JSON RPC envelope with this legacy content type.
                // Keep it for parity with the working browser protocol.
                val request = Request.Builder().url(endpoint).post(payload.toRequestBody(FORM))
                    .header("User-Agent", DESKTOP_UA)
                    .header("Referer", QQ_REDIRECT)
                    .header("Origin", "https://y.qq.com")
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Cookie", joinCookies(cookies))
                    .build()
                client.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "HTTP ${response.code}" }
                    responseCookies(response.request.url, response.headers.values("Set-Cookie"))
                        .forEach { (key, value) -> cookies[key] = value }
                    val raw = response.body?.string().orEmpty()
                    val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                    val req = root?.get("req") as? JsonObject
                    if (root != null) {
                        check((root.int("code") ?: 0) == 0 && (req?.int("code") ?: 0) == 0) {
                            req?.text("message") ?: req?.text("msg") ?: root.text("message") ?: "接口拒绝登录"
                        }
                        val data = req?.get("data") as? JsonObject ?: JsonObject(emptyMap())
                        qqLoginDataCookies(data, loginType = "1").forEach { (key, value) -> cookies[key] = value }
                    }
                    return saveQq(ticket, cookies, save)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (save == null) lastError = error.message ?: lastError
            }
        }
        pending.remove(ticket.id)
        return PlatformQrLoginResult.Failed(lastError)
    }

    private suspend fun createWechat(scope: DedicatedQrScope): Pair<ByteArray, Pending.Wechat> {
        val state = "songguo-${System.nanoTime()}"
        val loginUrl = url(QQ_WX_CONNECT, linkedMapOf(
            "appid" to QQ_WX_APP_ID, "redirect_uri" to QQ_WX_REDIRECT, "response_type" to "code",
            "scope" to "snsapi_login", "state" to state,
            "href" to "https://y.qq.com/mediastyle/music_v17/src/css/popup_wechat.css#wechat_redirect",
        ))
        val pageRequest = Request.Builder().url(loginUrl).get().header("User-Agent", DESKTOP_UA)
            .header("Referer", "https://y.qq.com/").build()
        val uuid = client.newCall(pageRequest).readCancellable { response ->
            check(response.isSuccessful) { "微信二维码创建失败（HTTP ${response.code}）" }
            parseWechatUuid(response.body.string())
        }
        check(uuid.isNotBlank()) { "微信登录页没有返回二维码标识" }
        val imageUrl = QQ_WX_QRCODE.toHttpUrl().newBuilder().addPathSegment(uuid).build()
        val image: ByteArray = client.newCall(Request.Builder().url(imageUrl).get().header("User-Agent", DESKTOP_UA)
            .header("Referer", QQ_WX_CONNECT).build()).readCancellable { response ->
            check(response.isSuccessful) { "微信二维码图片下载失败（HTTP ${response.code}）" }
            response.body.bytes()
        }
        check(image.isNotEmpty()) { "微信二维码图片为空" }
        return image to Pending.Wechat(scope, now() + 5 * 60_000L, uuid, state)
    }

    private suspend fun checkWechat(ticket: PlatformQrLoginTicket, state: Pending.Wechat,
        save: (suspend (String) -> PlatformSession)?,
    ): PlatformQrLoginResult {
        val request = Request.Builder().url(url(QQ_WX_CHECK, linkedMapOf(
            "uuid" to state.uuid, "_" to System.currentTimeMillis().toString(),
        ))).get().header("User-Agent", DESKTOP_UA).header("Referer", QQ_WX_CONNECT).build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val code = Regex("wx_errcode\\s*=\\s*'?([0-9]+)'?").find(raw)?.groupValues?.get(1).orEmpty()
            return when (code) {
                "402" -> expired(ticket)
                "404" -> PlatformQrLoginResult.Scanned
                "408" -> PlatformQrLoginResult.Waiting
                "405" -> {
                    val wxCode = Regex("wx_code\\s*=\\s*[\"']([^\"']*)[\"']").find(raw)?.groupValues?.get(1).orEmpty()
                    if (wxCode.isBlank()) PlatformQrLoginResult.Failed("微信授权成功，但未返回授权码")
                    else loginQqWithWechat(ticket, wxCode, save)
                }
                else -> PlatformQrLoginResult.Failed("微信登录状态异常${code.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()}")
            }
        }
    }

    private suspend fun loginQqWithWechat(ticket: PlatformQrLoginTicket, wxCode: String,
        save: (suspend (String) -> PlatformSession)?,
    ): PlatformQrLoginResult {
        val body = buildJsonObject {
            put("comm", buildJsonObject {
                put("tmeAppID", "qqmusic"); put("tmeLoginType", "1"); put("g_tk", 5381)
                put("platform", "yqq"); put("ct", 24); put("cv", 0)
            })
            put("req", buildJsonObject {
                put("module", "music.login.LoginServer"); put("method", "Login")
                put("param", buildJsonObject { put("strAppid", QQ_WX_APP_ID); put("code", wxCode) })
            })
        }.toString()
        var lastError = "QQ 音乐微信授权失败"
        QQ_MUSIC_ENDPOINTS.forEach { endpoint ->
            val request = Request.Builder().url(endpoint).post(body.toRequestBody(FORM))
                .header("User-Agent", DESKTOP_UA).header("Referer", QQ_WX_REDIRECT)
                .header("Origin", "https://y.qq.com").header("Accept", "*/*")
                .header("Cookie", "login_type=2").build()
            try {
                client.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "HTTP ${response.code}" }
                    val cookies = responseCookies(response.request.url, response.headers.values("Set-Cookie")).toMutableMap()
                    val root = json.parseToJsonElement(response.body?.string().orEmpty()) as JsonObject
                    val req = root["req"] as? JsonObject
                    check(root.int("code") == 0 && req?.int("code") == 0) {
                        req?.text("message") ?: req?.text("msg") ?: root.text("message") ?: "接口拒绝登录"
                    }
                    val data = req?.get("data") as? JsonObject ?: JsonObject(emptyMap())
                    qqLoginDataCookies(data, loginType = "2").forEach { (key, value) -> cookies[key] = value }
                    return saveQq(ticket, cookies, save)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (save == null) lastError = error.message ?: lastError
            }
        }
        return PlatformQrLoginResult.Failed(lastError)
    }

    private suspend fun saveQq(ticket: PlatformQrLoginTicket, input: MutableMap<String, String>,
        save: (suspend (String) -> PlatformSession)?,
    ): PlatformQrLoginResult {
        val normalized = normalizeQqQrCookies(input)
        val uin = first(normalized, "uin", "musicid", "qqmusic_uin")
        val musicKey = first(normalized, "qm_keyst", "qqmusic_key", "musickey", "music_key")
        if (uin.isBlank() || musicKey.isBlank()) {
            pending.remove(ticket.id)
            return PlatformQrLoginResult.Failed("QQ 授权完成，但 QQ 音乐返回的播放票据不完整，请刷新二维码重试")
        }
        val scope = pending[ticket.id]?.qqScope ?: return PlatformQrLoginResult.Expired
        if (System.currentTimeMillis() >= ticket.expiresAt) return expired(ticket)
        val session = scope.saveVerified(joinCookies(normalized),
            main = { accounts.saveWebCookies(MusicSource.QQ, listOf(it)) }, dedicated = save)
        pending.remove(ticket.id)
        return PlatformQrLoginResult.Success(session)
    }

    private fun createKugou(type: PlatformQrLoginType): PlatformQrLoginTicket {
        val edition = checkNotNull(type.kugouEdition)
        val device = initKugouDevice()
        val root = kugouLoginGet(KUGOU_QR_CREATE, linkedMapOf(
            "appid" to "1001", "type" to "1", "plat" to "4",
            "qrcode_txt" to "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=${edition.appId}&",
            "srcappid" to "2919",
        ), device, edition)
        val data = root["data"] as? JsonObject ?: root
        val key = data.text("qrcode").orEmpty().ifBlank { data.text("key").orEmpty() }
        check(key.isNotBlank()) { root.text("error") ?: "酷狗二维码创建失败" }
        val content = "https://h5.kugou.com/apps/loginQRCode/html/index.html?qrcode=${Uri.encode(key)}"
        return ticket(type, Pending.Kugou(key, edition, device), null, content, 4 * 60_000L)
    }

    private suspend fun checkKugou(ticket: PlatformQrLoginTicket, state: Pending.Kugou): PlatformQrLoginResult {
        val root = kugouLoginGet(KUGOU_QR_CHECK, linkedMapOf(
            "plat" to "4", "srcappid" to "2919", "qrcode" to state.key,
            "dev" to state.cookies["KUGOU_API_MID"].orDash(),
        ), state.cookies, state.edition)
        val data = root["data"] as? JsonObject ?: root
        return when (data.int("status")) {
            1 -> PlatformQrLoginResult.Waiting
            2, 3 -> PlatformQrLoginResult.Scanned
            -1, 0, 5, 6 -> expired(ticket)
            4 -> {
                val token = data.text("token").orEmpty()
                val userId = data.text("userid").orEmpty().ifBlank { data["userid"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                if (token.isBlank() || userId.isBlank() || userId == "0") {
                    PlatformQrLoginResult.Failed("酷狗扫码成功，但账号票据不完整")
                } else {
                    // The QR result can also carry vip_token/vip_type and other account-scoped
                    // primitives required by the authenticated playback endpoint. Preserve them
                    // instead of reducing a successful login to token + userid only.
                    data.forEach { (key, value) ->
                        (value as? JsonPrimitive)?.contentOrNull
                            ?.takeIf(String::isNotBlank)
                            ?.let { state.cookies[key] = it }
                    }
                    state.cookies["token"] = token
                    state.cookies["userid"] = userId
                    state.cookies["kg_mid"] = state.cookies["KUGOU_API_MID"].orEmpty()
                    runCatching { registerKugouDevice(state.cookies, state.edition) }
                    state.cookies["kg_dfid"] = state.cookies["dfid"].orEmpty()
                    val session = accounts.saveKugouQrCookies(state.edition, kugouQrSessionCookie(state.cookies))
                    pending.remove(ticket.id)
                    PlatformQrLoginResult.Success(session)
                }
            }
            else -> PlatformQrLoginResult.Failed(root.text("error") ?: "酷狗登录状态异常")
        }
    }

    // passportMutex keeps the original Passport session and this UI request together.
    private suspend fun qishuiRequest(
        scope: QishuiLoginScope,
        method: String,
        pathname: String,
        params: Map<String, String> = emptyMap(),
        form: Map<String, String>? = null,
        ticket: PlatformQrLoginTicket? = null,
        state: Pending.Qishui? = null,
        step: QishuiVerificationStep,
    ): QishuiPassportWebResponse {
        return step.run(
            query = params,
            form = form,
            current = { ticket == null || (pending[ticket.id] === state && System.currentTimeMillis() < ticket.expiresAt) },
            send = { query, fields -> qishuiPassport.request(method, pathname, query, fields) },
            parse = { responseJson(it, "汽水登录") },
            verify = { challenge ->
                val prompt = qishuiPassport.verificationPrompt(challenge)
                val remaining = ticket?.let { it.expiresAt - System.currentTimeMillis() } ?: QISHUI_VERIFY_TIMEOUT_MS
                val verificationPrompt = verificationPrompts[scope]
                verificationPrompt.value = prompt
                try {
                    withTimeoutOrNull(remaining) { prompt.await() }
                        ?: throw QishuiVerificationException("汽水安全验证已超时，请重新获取二维码")
                } finally {
                    verificationPrompt.compareAndSet(prompt, null)
                    withContext(NonCancellable + Dispatchers.Main.immediate) { prompt.stopVerification() }
                }
            },
        )
    }

    // Use one official Passport browser session from creation through confirmation.
    private suspend fun createQishui(scope: QishuiLoginScope): PlatformQrLoginTicket {
        val step = QishuiVerificationStep()
        return qishuiPassport.beginQrLogin(scope.owner, step.trace, beginning = true) {
            pending.entries.removeIf { (it.value as? Pending.Qishui)?.scope == scope }
            requestQishuiTicket(scope, step)
        }
    }

    private suspend fun requestQishuiTicket(scope: QishuiLoginScope, step: QishuiVerificationStep): PlatformQrLoginTicket {
        val response = qishuiRequest(
            scope = scope,
            step = step,
            method = "GET",
            pathname = "/passport/web/get_qrcode/",
            params = linkedMapOf(
                "next" to QISHUI_API_BASE,
                "need_logo" to "false",
                "need_short_url" to "false",
            ),
        )
        val root = responseJson(response.body, "汽水登录")
        val data = root["data"] as? JsonObject ?: root
        val errorCode = data.int("error_code") ?: root.int("error_code") ?: 0
        check(errorCode == 0) { "汽水二维码创建失败（$errorCode）" }
        val pollToken = data.text("token").orEmpty()
        check(pollToken.isNotBlank()) { "汽水二维码缺少确认凭据" }
        val scanUrl = qishuiScanUrl(data.text("qrcode_index_url").orEmpty(), pollToken)
        val frontier = parseQishuiFrontierFlag(data)
        Log.i(LOGIN_LOG_TAG, "Qishui QR created browser=true frontier=$frontier")
        currentCoroutineContext().ensureActive()
        return ticket(
            PlatformQrLoginType.QISHUI,
            Pending.Qishui(scope, token = pollToken, isFrontier = frontier, cookies = linkedMapOf(), verification = step),
            image = null,
            content = scanUrl,
            life = 4 * 60_000L,
        )
    }

    private suspend fun checkQishui(
        ticket: PlatformQrLoginTicket,
        state: Pending.Qishui,
        onVerifiedCookie: (suspend (String) -> PlatformSession)?,
    ): PlatformQrLoginResult {
        // A confirmed QR may be single-use. If profile verification was interrupted,
        // retry verification on this ticket without consuming the QR again.
        if (state.confirmedSession) return finishQishui(ticket, state, onVerifiedCookie)
        val now = System.currentTimeMillis()
        if (now < state.cooldownUntilMs) {
            return if (state.everScanned) PlatformQrLoginResult.Scanned else PlatformQrLoginResult.Waiting
        }
        val form = linkedMapOf(
            "need_logo" to "false",
            "need_short_url" to "false",
            "is_frontier" to state.isFrontier.toString(),
            "token" to state.token,
            "is_new_login" to "1",
            "next" to QISHUI_API_BASE,
        )
        val response = qishuiRequest(
            scope = state.scope,
            step = state.verification,
            method = "POST",
            pathname = "/passport/web/check_qrconnect/",
            form = form,
            ticket = ticket,
            state = state,
        )
        currentCoroutineContext().ensureActive()
        if (pending[ticket.id] !== state) return PlatformQrLoginResult.Expired
        val root = responseJson(response.body, "汽水登录")
        val data = root["data"] as? JsonObject ?: root
        mergeCookieHeader(state.cookies, response.cookieHeader)
        mergeCookieHeader(state.cookies, data.text("session_cookie").orEmpty())

        val errorCode = data.int("error_code") ?: root.int("error_code") ?: 0
        val status = data.text("status").orEmpty().lowercase()
        val confirmed = qishuiPassportConfirmed(data)
        val stage = when {
            confirmed -> "confirmed"
            status in setOf("2", "scanned") -> "scanned"
            else -> "waiting"
        }
        Log.i(LOGIN_LOG_TAG, "Qishui QR stage=$stage code=$errorCode")
        var hasSession = QISHUI_SESSION_COOKIE_NAMES.any { !state.cookies[it].isNullOrBlank() }
        return when {
            errorCode == 2 || status in setOf("expired", "timeout", "5") -> expired(ticket)
            errorCode == 7 && !confirmed -> {
                // Temporary rate-limit: cool down 5 seconds without failing or skipping the confirmation window.
                state.cooldownUntilMs = System.currentTimeMillis() + QISHUI_RATE_LIMIT_COOLDOWN_MS
                if (state.everScanned) PlatformQrLoginResult.Scanned else PlatformQrLoginResult.Waiting
            }
            errorCode != 0 && !(errorCode == 7 && confirmed && hasSession) ->
                PlatformQrLoginResult.Failed("汽水扫码确认失败（$errorCode），请刷新二维码", retryable = false)
            confirmed -> {
                if (!hasSession) {
                    val redirectUrl = data.text("redirect_url").orEmpty()
                    if (isSafeQishuiRedirectUrl(redirectUrl)) {
                        followQishuiRedirectForCookies(redirectUrl, state.cookies)
                        hasSession = QISHUI_SESSION_COOKIE_NAMES.any { !state.cookies[it].isNullOrBlank() }
                    }
                }
                if (!hasSession) {
                    PlatformQrLoginResult.Failed("汽水授权完成，但未返回账号会话，请刷新二维码重试")
                } else {
                    state.confirmedSession = true
                    finishQishui(ticket, state, onVerifiedCookie)
                }
            }
            status in setOf("2", "scanned") -> {
                state.everScanned = true
                PlatformQrLoginResult.Scanned
            }
            else -> PlatformQrLoginResult.Waiting
        }
    }

    private suspend fun finishQishui(
        ticket: PlatformQrLoginTicket, state: Pending.Qishui, onVerifiedCookie: (suspend (String) -> PlatformSession)?,
    ): PlatformQrLoginResult {
        fun current() = pending[ticket.id] === state && System.currentTimeMillis() < ticket.expiresAt
        if (!current()) return expired(ticket)
        val session = state.scope.saveVerified(joinCookies(state.cookies),
            main = { cookie -> accounts.saveVerifiedQishuiQrCookies(cookie, ::current) },
            dedicated = onVerifiedCookie)
        pending.remove(ticket.id)
        return PlatformQrLoginResult.Success(session)
    }

    private fun followQishuiRedirectForCookies(
        initialUrl: String,
        cookies: MutableMap<String, String>,
    ) {
        val noRedirectClient = client.newBuilder().cookieJar(okhttp3.CookieJar.NO_COOKIES).cache(null)
            .followRedirects(false).followSslRedirects(false).build()
        var currentUrl = initialUrl
        repeat(3) {
            if (!isSafeQishuiRedirectUrl(currentUrl) || currentUrl.toHttpUrl().host != "api.qishui.com") return
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", QISHUI_PASSPORT_UA)
                .header("Accept", "text/html,application/json,*/*")
                .apply {
                    val cookieHeader = joinCookies(cookies)
                    if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                }
                .get()
                .build()
            runCatching {
                noRedirectClient.newCall(request).execute().use { response ->
                    cookies.putAll(responseCookies(response.request.url, response.headers("Set-Cookie")))
                    val location = response.header("Location")?.trim().orEmpty()
                    if (response.code in 300..399 && location.isNotBlank()) {
                        currentUrl = response.request.url.resolve(location)?.toString().orEmpty()
                    } else {
                        currentUrl = ""
                    }
                }
            }.onFailure {
                return
            }
            if (currentUrl.isBlank() || QISHUI_SESSION_COOKIE_NAMES.any { !cookies[it].isNullOrBlank() }) return
        }
    }

    private suspend fun createBodian(): PlatformQrLoginTicket {
        val devId = generateBodianDeviceId()
        val data = bodianApi.get("ucenter/login/qrCode", deviceIdOverride = devId)
        val qrCode = data.bodianText("qrCode")
        check(qrCode.isNotBlank()) { "波点音乐二维码获取失败" }
        return ticket(
            type = PlatformQrLoginType.BODIAN,
            state = Pending.Bodian(qrCode = qrCode, devId = devId),
            image = null,
            content = "$BODIAN_QR_URL_PREFIX$qrCode",
            life = 3 * 60_000L,
        )
    }

    private suspend fun checkBodian(ticket: PlatformQrLoginTicket, state: Pending.Bodian): PlatformQrLoginResult {
        val statusData = bodianApi.get(
            path = "ucenter/login/qrCodeStatus",
            params = mapOf("qrCode" to state.qrCode),
            deviceIdOverride = state.devId,
        )
        val status = statusData.bodianInt("status") ?: 0
        return when (status) {
            2 -> expired(ticket)
            3 -> {
                var loginData: JsonObject? = null
                var lastError: Exception? = null
                for (attempt in 0 until 3) {
                    try {
                        val candidate = bodianApi.post(
                            path = "ucenter/users/login",
                            body = buildJsonObject {
                                put("authType", 10)
                                put("qrCode", state.qrCode)
                            },
                            deviceIdOverride = state.devId,
                        )
                        val candidateUser = candidate.bodianObj("userInfo")
                        val candidateUid = candidate.bodianLong("id")?.takeIf { it > 0L }?.toString()
                            ?: candidateUser?.bodianLong("id")?.takeIf { it > 0L }?.toString()
                            ?: ""
                        if (candidateUid.isPositiveDigits() && candidate.bodianText("token").isNotBlank()) {
                            loginData = candidate
                            break
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        lastError = error
                        if (error is BodianApiException && error.unavailable) break
                    }
                    if (attempt < 2) kotlinx.coroutines.delay(1_000L)
                }
                val confirmed = loginData ?: run {
                    pending.remove(ticket.id)
                    return PlatformQrLoginResult.Failed(lastError?.message ?: "波点音乐登录票据不完整，请刷新二维码重试")
                }
                val userInfo = confirmed.bodianObj("userInfo")
                val uid = confirmed.bodianLong("id")?.takeIf { it > 0L }?.toString()
                    ?: userInfo?.bodianLong("id")?.takeIf { it > 0L }?.toString()
                    ?: ""
                val token = confirmed.bodianText("token")
                if (!uid.isPositiveDigits() || token.isBlank()) {
                    pending.remove(ticket.id)
                    return PlatformQrLoginResult.Failed("波点音乐登录票据不完整，请刷新二维码重试")
                }
                val nickname = userInfo?.bodianText("nickname")?.ifBlank { confirmed.bodianText("nickname") }.orEmpty()
                val avatar = bodianArtworkUrl(
                    userInfo?.bodianText("headImg")?.ifBlank { confirmed.bodianText("headImg") }.orEmpty(),
                )
                val auth = BodianAuth(
                    uid = uid,
                    token = token,
                    devId = state.devId,
                    nickname = nickname,
                    avatarUrl = avatar,
                )
                val session = accounts.saveBodianQrSession(auth)
                pending.remove(ticket.id)
                PlatformQrLoginResult.Success(session)
            }
            // Bodian qrCodeStatus reports 1 while waiting for scan, 2 when expired, 3 when confirmed.
            else -> PlatformQrLoginResult.Waiting
        }
    }

    private fun kugouLoginGet(api: String, extra: Map<String, String>, cookies: Map<String, String>, edition: KugouClientEdition): JsonObject {
        val now = System.currentTimeMillis().div(1000).toString()
        val params = linkedMapOf(
            "dfid" to cookies["dfid"].orDash(), "mid" to cookies["KUGOU_API_MID"].orDash(), "uuid" to "-",
            "appid" to edition.appId, "clientver" to edition.clientVersion, "clienttime" to now,
        ).apply { putAll(extra) }
        params["signature"] = kugouWebSignature(params)
        val request = Request.Builder().url(url(api, params)).get().applyKugouHeaders(params, cookies).build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            check(response.isSuccessful) { "酷狗登录服务 HTTP ${response.code}" }
            return json.parseToJsonElement(raw) as? JsonObject ?: error("酷狗登录返回格式无效")
        }
    }

    private fun registerKugouDevice(cookies: MutableMap<String, String>, edition: KugouClientEdition) {
        val seed = randomKugou(6).lowercase()
        val digest = md5(seed)
        val key = digest.substring(0, 16).toByteArray()
        val iv = digest.substring(16, 32).toByteArray()
        val guid = cookies["KUGOU_API_GUID"].orEmpty()
        val deviceJson = """{"availableRamSize":4983533568,"availableRomSize":48114719,"availableSDSize":48114717,"basebandVer":"","batteryLevel":100,"batteryStatus":3,"brand":"Redmi","buildSerial":"unknown","device":"marble","imei":"$guid","imsi":"","manufacturer":"Xiaomi","uuid":"$guid","accelerometer":false,"accelerometerValue":"","gravity":false,"gravityValue":"","gyroscope":false,"gyroscopeValue":"","light":false,"lightValue":"","magnetic":false,"magneticValue":"","orientation":false,"orientationValue":"","pressure":false,"pressureValue":"","step_counter":false,"step_counterValue":"","temperature":false,"temperatureValue":""}"""
        val encrypted = aesCbc(deviceJson.toByteArray(), key, iv, Cipher.ENCRYPT_MODE)
        val data = Base64.getEncoder().encodeToString(encrypted)
        val rsaPayload = """{"aes":"$seed","token":"${cookies["token"]}","uid":"${cookies["userid"]}"}"""
        val p = Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
            init(Cipher.ENCRYPT_MODE, edition.devicePublicKey())
            doFinal(rsaPayload.toByteArray())
        }.joinToString("") { "%02X".format(it) }
        val now = System.currentTimeMillis().div(1000).toString()
        val params = linkedMapOf(
            "dfid" to cookies["dfid"].orDash(), "mid" to cookies["KUGOU_API_MID"].orDash(), "uuid" to "-",
            "appid" to edition.appId, "clientver" to edition.clientVersion, "clienttime" to now,
            "token" to cookies["token"].orEmpty(), "userid" to cookies["userid"].orEmpty(),
            "part" to "1", "platid" to "1", "p" to p,
        )
        params["signature"] = kugouAndroidSignature(params, data, edition.androidSalt)
        val request = Request.Builder().url(url(KUGOU_REGISTER, params)).post(data.toRequestBody(null))
            .applyKugouHeaders(params, cookies).build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "酷狗设备注册 HTTP ${response.code}" }
            var bytes = response.body?.bytes() ?: byteArrayOf()
            if (!String(bytes).trimStart().startsWith("{")) bytes = aesCbc(bytes, key, iv, Cipher.DECRYPT_MODE)
            val root = json.parseToJsonElement(String(bytes)) as? JsonObject ?: error("酷狗设备注册返回格式无效")
            check(root.int("status") == 1) { root.text("error") ?: "酷狗设备注册失败" }
            (root["data"] as? JsonObject)?.text("dfid")?.takeIf(String::isNotBlank)?.let { cookies["dfid"] = it }
        }
    }

    private fun ticket(type: PlatformQrLoginType, state: Pending, image: ByteArray?, content: String?, life: Long): PlatformQrLoginTicket {
        val id = UUID.randomUUID().toString()
        pending[id] = state
        return PlatformQrLoginTicket(id, type, image, content, now() + life)
    }

    private fun expired(ticket: PlatformQrLoginTicket): PlatformQrLoginResult {
        pending.remove(ticket.id)
        return PlatformQrLoginResult.Expired
    }

    private fun initKugouDevice(): MutableMap<String, String> {
        val guid = UUID.randomUUID().toString().lowercase()
        val sum = MessageDigest.getInstance("MD5").digest(guid.toByteArray())
        return mutableMapOf(
            "KUGOU_API_GUID" to guid,
            "KUGOU_API_MID" to BigInteger(1, sum).toString(),
            "KUGOU_API_MAC" to randomKugou(12),
            "KUGOU_API_DEV" to randomKugou(16),
        )
    }

    private fun Request.Builder.applyKugouHeaders(params: Map<String, String>, cookies: Map<String, String>) =
        header("User-Agent", KUGOU_UA).header("dfid", params["dfid"].orDash())
            .header("clienttime", params["clienttime"].orEmpty()).header("mid", params["mid"].orDash())
            .header("kg-rc", "1").header("kg-thash", "5d816a0").header("kg-rec", "1")
            .header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F").header("Cookie", kugouRequestCookie(cookies))

    private fun kugouWebSignature(params: Map<String, String>) =
        md5(KUGOU_WEB_SIGN + params.entries.sortedBy { it.key }.joinToString("") { "${it.key}=${it.value}" } + KUGOU_WEB_SIGN)

    private fun aesCbc(value: ByteArray, key: ByteArray, iv: ByteArray, mode: Int): ByteArray =
        Cipher.getInstance("AES/CBC/PKCS7Padding").run {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(value)
        }

    private fun randomKugou(length: Int): String {
        val bytes = ByteArray(length).also(SecureRandom()::nextBytes)
        return String(CharArray(length) { KUGOU_CHARS[(bytes[it].toInt() and 0xff) % KUGOU_CHARS.length] })
    }

    private fun parseWechatUuid(raw: String): String = listOf(
        "connect/l/qrconnect\\?uuid=([A-Za-z0-9_-]+)",
        "window\\.QRLogin\\.uuid\\s*=\\s*\"([^\"]+)\"",
        "/connect/qrcode/([A-Za-z0-9_-]+)",
    ).firstNotNullOfOrNull { Regex(it).find(raw)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotBlank) }.orEmpty()

    private fun hash33(value: String): Int {
        var hash = 0
        value.forEach { hash += (hash shl 5) + it.code }
        return hash and 0x7fffffff
    }

    private fun responseCookies(url: HttpUrl, values: List<String>) = parseResponseCookies(url, values)

    private fun responseJson(raw: String, provider: String): JsonObject =
        json.parseToJsonElement(raw) as? JsonObject ?: error("${provider}返回格式无效")

    private fun mergeCookieHeader(target: MutableMap<String, String>, raw: String) {
        raw.split(';').forEach { part ->
            val separator = part.indexOf('=')
            if (separator <= 0) return@forEach
            val name = part.substring(0, separator).trim()
            val value = part.substring(separator + 1).trim()
            if (name.isNotBlank() && value.isNotBlank() && name.lowercase() !in COOKIE_ATTRIBUTES) {
                target[name] = value
            }
        }
    }

    private fun joinCookies(values: Map<String, String>) = values.entries.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        .sortedBy { it.key }.joinToString("; ") { "${it.key}=${it.value}" }

    private fun first(values: Map<String, String>, vararg keys: String) = keys.firstNotNullOfOrNull {
        values[it]?.trim()?.takeIf(String::isNotBlank)
    }.orEmpty()

    private fun url(base: String, params: Map<String, String>): String = base.toHttpUrl().newBuilder().apply {
        params.forEach { (key, value) -> addQueryParameter(key, value) }
    }.build().toString()

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String) = this[key]?.jsonPrimitive?.intOrNull
    private fun String?.orDash() = this?.takeIf(String::isNotBlank) ?: "-"
    private fun md5(value: String) = MessageDigest.getInstance("MD5").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        const val QQ_QR_SHOW = "https://ssl.ptlogin2.qq.com/ptqrshow"
        const val QQ_QR_CHECK = "https://ssl.ptlogin2.qq.com/ptqrlogin"
        const val QQ_LOGIN_JUMP = "https://graph.qq.com/oauth2.0/login_jump"
        const val QQ_AUTHORIZE = "https://graph.qq.com/oauth2.0/authorize"
        const val QQ_CONNECT_APP_ID = "100497308"
        const val QQ_REDIRECT = "https://y.qq.com/portal/wx_redirect.html?login_type=1&surl=https://y.qq.com/"
        const val QQ_WX_CONNECT = "https://open.weixin.qq.com/connect/qrconnect"
        const val QQ_WX_QRCODE = "https://open.weixin.qq.com/connect/qrcode"
        const val QQ_WX_CHECK = "https://lp.open.weixin.qq.com/connect/l/qrconnect"
        const val QQ_WX_REDIRECT = "https://y.qq.com/portal/wx_redirect.html?login_type=2&surl=https://y.qq.com/"
        const val QQ_WX_APP_ID = "wx48db31d50e334801"
        val QQ_MUSIC_ENDPOINTS = listOf("https://u.y.qq.com/cgi-bin/musicu.fcg", "https://szu.y.qq.com/cgi-bin/musicu.fcg", "https://shu.y.qq.com/cgi-bin/musicu.fcg")
        val FORM = "application/x-www-form-urlencoded".toMediaType()
        const val KUGOU_QR_CREATE = "https://login-user.kugou.com/v2/qrcode"
        const val KUGOU_QR_CHECK = "https://login-user.kugou.com/v2/get_userinfo_qrcode"
        const val KUGOU_REGISTER = "https://userservice.kugou.com/risk/v2/r_register_dev"
        const val KUGOU_WEB_SIGN = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
        const val KUGOU_UA = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi"
        const val QISHUI_API_BASE = "https://api.qishui.com"
        const val QISHUI_PASSPORT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "SodaMusic/3.2.1 Chrome/136.0.7103.59 Electron/36.4.0 Safari/537.36"
        const val QISHUI_RATE_LIMIT_COOLDOWN_MS = 5_000L
        val QISHUI_SESSION_COOKIE_NAMES = setOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt")
        val COOKIE_ATTRIBUTES = setOf("path", "domain", "expires", "max-age", "samesite", "secure", "httponly")
        const val KUGOU_CHARS = "1234567890ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        const val LOGIN_LOG_TAG = "PlatformQrLogin"
    }
}

internal fun isSafeQishuiRedirectUrl(raw: String): Boolean {
    val parsed = raw.trim().toHttpUrlOrNull() ?: return false
    if (!parsed.isHttps || parsed.port != 443 || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
    val host = parsed.host.lowercase()
    return host == "qishui.com" || host.endsWith(".qishui.com") ||
        host == "douyin.com" || host.endsWith(".douyin.com")
}

internal fun parseQishuiFrontierFlag(data: JsonObject): Boolean {
    val raw = (data["is_frontier"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
    return raw == "true" || raw == "1"
}

internal fun qishuiPassportConfirmed(data: JsonObject): Boolean {
    fun field(name: String) = (data[name] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
    return field("logged_in") in setOf("true", "1") || field("status") in setOf("3", "confirmed", "success")
}

// The SDK landing page and the native app use different routes. Never put the generic
// browser URL into a QR intended for the Qishui scanner, or use a foreign URL's ticket.
internal fun qishuiScanUrl(indexUrl: String, fallbackToken: String): String {
    val index = indexUrl.trim().takeIf(::isSafeQishuiRedirectUrl)?.toHttpUrlOrNull()
    val native = "https://bff-pc.qishui.com/light/invoke/scan_login".toHttpUrl()
    val scanToken = index?.queryParameterValues("token")?.singleOrNull()?.takeIf { it.isNotBlank() }
    if (index != null && index.host == native.host && index.encodedPath == native.encodedPath &&
        scanToken != null && index.fragment == null) return index.toString()
    val token = scanToken ?: fallbackToken.trim()
    require(token.isNotBlank()) { "汽水二维码缺少扫码凭据" }
    return native.newBuilder()
        .addQueryParameter("token", token)
        .addQueryParameter("os", "Windows")
        .addQueryParameter("computer_name", "SONG")
        .build().toString()
}
