package com.songguomusic.app.data.remote

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.cache.MetadataResponseException
import com.songguomusic.app.data.model.MusicSource
import com.songguomusic.app.data.prefs.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal val qqAuthCorruptionHandler = ReplaceFileCorruptionHandler<Preferences> { emptyPreferences() }
private val Context.qqPlaybackAuth by preferencesDataStore(
    "qq_playback_auth", corruptionHandler = qqAuthCorruptionHandler,
)
internal const val QQ_PLAYBACK_KEY_ALIAS = "songguo_qq_playback_v1"

@Serializable
data class QqDedicatedSessionProfile(
    val userId: String,
    val nickname: String = "",
    val avatarUrl: String = "",
    val vipType: Int = 0,
    val vipKnown: Boolean = false,
)

class QqDedicatedSession internal constructor(
    val profile: QqDedicatedSessionProfile,
    internal val cookie: String,
    internal val credentialGeneration: String = UUID.randomUUID().toString(),
) {
    internal val cookieFingerprint = playbackCookieFingerprint(cookie)
    override fun toString() = "QqDedicatedSession(userId=${profile.userId}, redacted)"
}

internal data class QqDedicatedPlaybackPolicyKey(
    val enabled: Boolean,
    val userId: String?,
    val cookieFingerprint: String?,
    val vipType: Int?,
    val vipKnown: Boolean?,
) {
    val hasActiveDedicatedAccount get() = enabled && userId != null && cookieFingerprint != null

    companion object {
        fun from(enabled: Boolean, session: QqDedicatedSession?): QqDedicatedPlaybackPolicyKey {
            val active = session.takeIf { enabled }
            val profile = active?.profile
            return QqDedicatedPlaybackPolicyKey(enabled, profile?.userId, active?.cookieFingerprint,
                profile?.vipType, profile?.vipKnown)
        }
    }
}

internal fun normalizeQqPlaybackCookie(raw: String): String {
    require(raw.all { it.code in 32..126 })
    val trimmed = raw.trim()
    val cookie = if (trimmed.startsWith("Cookie:", ignoreCase = true)) trimmed.substringAfter(':').trim() else trimmed
    require(cookie.length in 1..16384)
    val values = normalizeQqQrCookies(cookieMap(cookie))
    val uin = values["uin"].orEmpty().removePrefix("o").trimStart('0')
    require(uin.isNotEmpty() && uin.all { it in '0'..'9' })
    require(listOf("musicid", "qqmusic_uin").all { values[it].orEmpty().removePrefix("o").trimStart('0') == uin })
    require(values["qm_keyst"]?.let { it.isNotBlank() && it !in setOf("0", "null", "undefined") } == true)
    return qqRequestCookie(values.entries.joinToString("; ") { (name, value) -> "$name=$value" })
}

internal fun qqAuthDenied(code: Long?) = code == 401L || code == 1000L || code == -1000L

// Absent/malformed data is inconclusive. Only an explicit denial may revoke a stored ticket.
internal fun verifiedQqResponse(root: JsonObject, uin: String, rpc: Boolean): Boolean {
    val request = root["req"] as? JsonObject
    val data = (if (rpc) request else root)?.get("data") as? JsonObject
    fun JsonObject.value(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.trim()
    val envelopes = listOfNotNull(root, request, data, data?.get("creator") as? JsonObject,
        data?.get("identity") as? JsonObject)
    for (part in envelopes) {
        if (qqAuthDenied(part.value("code")?.toLongOrNull()) || qqAuthDenied(part.value("retcode")?.toLongOrNull())) return false
    }
    check(root.value("code") == "0" && (!rpc || request?.value("code") == "0"))
    for (part in envelopes) {
        for (key in listOf("uin", "loginUin", "musicid")) {
            if (key !in part) continue
            val echoed = checkNotNull(part.value(key)).removePrefix("o").trimStart('0')
            if (echoed.isEmpty()) return false
            check(echoed == uin)
        }
        if ("retcode" in part) check(part.value("retcode") == "0")
    }
    check(!data.isNullOrEmpty())
    return true
}

internal interface DedicatedQqQr {
    suspend fun create(type: PlatformQrLoginType): PlatformQrLoginTicket
    suspend fun check(ticket: PlatformQrLoginTicket, save: suspend (String) -> PlatformSession): PlatformQrLoginResult
    fun discard(ticket: PlatformQrLoginTicket)
}

@Singleton
class QqPlaybackAccountRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val enabled: Flow<Boolean>,
    private val enable: suspend (Boolean) -> Unit,
    private val identify: suspend (String, QqDedicatedSessionProfile?) -> QqDedicatedSessionProfile?,
    private val qr: DedicatedQqQr,
    private val cipher: AccountSessionCipher,
    scope: CoroutineScope,
) {
    @Inject internal constructor(
        @ApplicationContext context: Context,
        settings: SettingsRepository,
        accounts: PlatformAccountRepository,
        login: PlatformQrLoginRepository,
    ) : this(context.qqPlaybackAuth, settings.qqDedicatedPlaybackAccountEnabled,
        settings::setQqDedicatedPlaybackAccountEnabled, accounts::identifyQqProfileAndMembership,
        login.dedicatedQqQr, AccountSessionCipher(AndroidSessionKey(QQ_PLAYBACK_KEY_ALIAS)::getOrCreateKey),
        CoroutineScope(SupervisorJob() + Dispatchers.IO))

    @Serializable
    private class Credentials(val profile: QqDedicatedSessionProfile, val cookie: String, val generation: String)
    private class Stored(val session: QqDedicatedSession?, val status: DedicatedPlaybackAccountStatus)
    private val ciphertext = stringPreferencesKey("ciphertext")
    private val expired = booleanPreferencesKey("expired")
    private val lock = Mutex()
    private val attempts = Any()
    private var loginGeneration = 0L
    private var pendingTicket: PlatformQrLoginTicket? = null
    private var qrJob: Job? = null
    private var decoded: Pair<Preferences, Stored>? = null

    @Synchronized
    private fun decode(prefs: Preferences): Stored {
        decoded?.takeIf { it.first == prefs }?.let { return it.second }
        val encrypted = prefs[ciphertext]
        val session = encrypted?.let {
            runCatching {
                val stored = Json.decodeFromString<Credentials>(cipher.decrypt(it))
                QqDedicatedSession(stored.profile, stored.cookie, stored.generation)
            }.getOrNull()
        }
        val status = when {
            session != null -> DedicatedPlaybackAccountStatus.ACTIVE
            encrypted != null || prefs[expired] == true -> DedicatedPlaybackAccountStatus.EXPIRED
            else -> DedicatedPlaybackAccountStatus.UNCONFIGURED
        }
        return Stored(session, status).also { decoded = prefs to it }
    }

    private val state = store.data.retryWhen { error, attempt ->
        if (error !is IOException) return@retryWhen false
        // A one-shot read can safely stop here. Keep observers alive for recovery and re-binding.
        emit(emptyPreferences())
        delay(1_000L shl attempt.coerceAtMost(5).toInt())
        true
    }.map(::decode).flowOn(Dispatchers.IO)
    private val observed = state.shareIn(scope, SharingStarted.Eagerly, replay = 1)
    val session = observed.map { it.session }.stateIn(scope, SharingStarted.Eagerly, null)
    val status = observed.map { it.status }.stateIn(scope, SharingStarted.Eagerly, DedicatedPlaybackAccountStatus.UNCONFIGURED)
    val vipType = observed.map { it.session?.profile?.run { vipType.takeIf { vipKnown } } }
        .stateIn(scope, SharingStarted.Eagerly, null)
    internal val policy = combine(enabled, state) { on, current ->
        QqDedicatedPlaybackPolicyKey.from(on, current.session)
    }.distinctUntilChanged()
    val isDedicatedPlaybackActive = policy.map { it.hasActiveDedicatedAccount }.stateIn(scope, SharingStarted.Eagerly, false)

    internal suspend fun activeSession(): QqDedicatedSession? =
        if (enabled.first()) state.first().session else null

    // Synchronous UI cancellation must revoke a ticket even while its network read is suspended.
    private fun nextAttempt(): Long = synchronized(attempts) {
        loginGeneration++
        qrJob?.cancel()
        qrJob = null
        pendingTicket?.let(qr::discard)
        pendingTicket = null
        loginGeneration
    }

    fun beginLogin() { nextAttempt() }
    fun cancelLogin() { nextAttempt() }

    suspend fun createQrTicket(type: PlatformQrLoginType = PlatformQrLoginType.QQ): PlatformQrLoginTicket = coroutineScope {
        require(type == PlatformQrLoginType.QQ || type == PlatformQrLoginType.QQ_WECHAT)
        val generation = nextAttempt()
        trackQrOperation(generation) {
            val ticket = qr.create(type)
            val operation = currentCoroutineContext().job
            synchronized(attempts) {
                if (generation != loginGeneration || !operation.isActive) {
                    qr.discard(ticket)
                    throw CancellationException("QQ二维码已失效")
                }
                pendingTicket = ticket
            }
            ticket
        }
    }

    private suspend fun <T> trackQrOperation(generation: Long, block: suspend () -> T): T = coroutineScope {
        val job = coroutineContext.job
        synchronized(attempts) {
            if (loginGeneration != generation) throw CancellationException("QQ登录已取消")
            check(qrJob == null)
            qrJob = job
        }
        try {
            block()
        } finally {
            synchronized(attempts) { if (qrJob === job) qrJob = null }
        }
    }

    suspend fun checkQrLogin(ticket: PlatformQrLoginTicket): PlatformQrLoginResult {
        val generation = synchronized(attempts) {
            if (ticket != pendingTicket) return PlatformQrLoginResult.Expired
            loginGeneration
        }
        return trackQrOperation(generation) {
            val result = qr.check(ticket) { raw ->
                val session = verifyAndSave(raw, generation, ticket)
                val p = session.profile
                PlatformSession(MusicSource.QQ, loggedIn = true, writeReady = false, userId = p.userId,
                    nickname = p.nickname, avatarUrl = p.avatarUrl, vipKnown = p.vipKnown, vipType = p.vipType)
            }
            if (result is PlatformQrLoginResult.Success || result is PlatformQrLoginResult.Expired ||
                result is PlatformQrLoginResult.Failed && !result.retryable) synchronized(attempts) {
                if (generation == loginGeneration) {
                    qr.discard(ticket)
                    pendingTicket = null
                }
            }
            result
        }
    }

    suspend fun importCookie(rawCookie: String): Result<QqDedicatedSession> = try {
        Result.success(verifyAndSave(rawCookie, nextAttempt(), null))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Result.failure(IllegalArgumentException("QQ 音乐凭据无效或账号服务暂不可用"))
    }

    private suspend fun verifyAndSave(raw: String, generation: Long, ticket: PlatformQrLoginTicket?) = withContext(Dispatchers.IO) {
        val cookie = normalizeQqPlaybackCookie(raw)
        val profile = requireNotNull(identify(cookie, null))
        check(profile.userId == cookieMap(cookie).getValue("uin").removePrefix("o").trimStart('0'))
        val verified = QqDedicatedSession(profile, cookie)
        lock.withLock {
            save(verified, autoEnable = true) {
                synchronized(attempts) {
                    check(generation == loginGeneration && pendingTicket == ticket)
                    check(ticket == null || System.currentTimeMillis() < ticket.expiresAt)
                }
            }
        }
        verified
    }

    suspend fun refreshSessionAndVipOutcome(): DedicatedRefreshOutcome = withContext(Dispatchers.IO) {
        val current = state.first().session ?: return@withContext DedicatedRefreshOutcome.NOT_CONFIGURED
        val result = try {
            Result.success(identify(current.cookie, current.profile))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is MetadataResponseException && failure.statusCode == 401) Result.success(null)
            else Result.failure(failure)
        }
        lock.withLock {
            val live = state.first().session
            if (live?.cookie != current.cookie || live.credentialGeneration != current.credentialGeneration) {
                return@withLock DedicatedRefreshOutcome.NOT_CONFIGURED
            }
            if (result.isFailure || result.getOrNull()?.let { it.userId != current.profile.userId } == true) return@withLock DedicatedRefreshOutcome.NETWORK_UNAVAILABLE
            val profile = result.getOrNull()
            if (profile == null) {
                expire()
                DedicatedRefreshOutcome.EXPIRED
            } else {
                if (profile != live.profile) save(QqDedicatedSession(profile, current.cookie, current.credentialGeneration))
                DedicatedRefreshOutcome.REFRESHED
            }
        }
    }

    suspend fun refreshSessionAndVip(): Boolean = when (refreshSessionAndVipOutcome()) {
        DedicatedRefreshOutcome.REFRESHED, DedicatedRefreshOutcome.NETWORK_UNAVAILABLE -> true
        else -> false
    }

    internal suspend fun markExpiredIfMatching(cookie: String, generation: String? = null) = lock.withLock {
        val live = state.first().session
        if (live?.cookie == cookie && (generation == null || generation == live.credentialGeneration)) expire()
    }

    private suspend fun expire() {
        store.edit { it.clear(); it[expired] = true }
    }

    suspend fun clearSession() {
        nextAttempt()
        lock.withLock { store.edit { it.clear() } }
    }

    private suspend fun save(session: QqDedicatedSession, autoEnable: Boolean = false, checkCurrent: () -> Unit = {}) {
        val data = Credentials(session.profile, session.cookie, session.credentialGeneration)
        val encrypted = cipher.encrypt(Json.encodeToString(Credentials.serializer(), data))
        store.edit {
            checkCurrent()
            it[ciphertext] = encrypted
            it.remove(expired)
        }
        if (autoEnable) enable(true)
    }
}
