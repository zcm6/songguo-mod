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

internal val qishuiAuthCorruptionHandler = ReplaceFileCorruptionHandler<Preferences> { emptyPreferences() }
private val Context.qishuiPlaybackAuth by preferencesDataStore(
    "qishui_playback_auth", corruptionHandler = qishuiAuthCorruptionHandler,
)
internal const val QISHUI_PLAYBACK_KEY_ALIAS = "songguo_qishui_playback_v1"
internal val qishuiSessionKeys = setOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt", "uid_tt", "uid_tt_ss")

@Serializable
data class QishuiDedicatedSessionProfile(
    val userId: String,
    val nickname: String = "",
    val avatarUrl: String = "",
    val vipType: Int = 0,
    val vipKnown: Boolean = false,
    val vipExpireTime: Long = 0L,
)

class QishuiDedicatedSession internal constructor(
    val profile: QishuiDedicatedSessionProfile,
    internal val cookie: String,
    internal val credentialGeneration: String = UUID.randomUUID().toString(),
) {
    internal val cookieFingerprint = playbackCookieFingerprint(cookie)
    override fun toString() = "QishuiDedicatedSession(userId=${profile.userId}, redacted)"
}

internal data class QishuiDedicatedPlaybackPolicyKey(
    val enabled: Boolean,
    val userId: String?,
    val cookieFingerprint: String?,
    val vipType: Int?,
    val vipKnown: Boolean?,
    val vipExpireTime: Long?,
) {
    val hasActiveDedicatedAccount get() = enabled && userId != null && cookieFingerprint != null

    companion object {
        fun from(enabled: Boolean, session: QishuiDedicatedSession?): QishuiDedicatedPlaybackPolicyKey {
            val active = session.takeIf { enabled }
            val profile = active?.profile
            return QishuiDedicatedPlaybackPolicyKey(enabled, profile?.userId, active?.cookieFingerprint,
                profile?.vipType, profile?.vipKnown, profile?.vipExpireTime)
        }
    }
}

internal fun normalizeQishuiPlaybackCookie(raw: String): String {
    require(raw.all { it.code in 32..126 })
    val trimmed = raw.trim()
    val cookie = if (trimmed.startsWith("Cookie:", ignoreCase = true)) trimmed.substringAfter(':').trim() else trimmed
    require(cookie.length in 1..16384 && cookie.split(';').any {
        it.substringBefore('=').trim() in qishuiSessionKeys && it.substringAfter('=', "").isNotBlank()
    })
    return cookie
}

internal fun parseQishuiAccountResponse(status: Int, body: String): JsonObject {
    if (status != 200) throw MetadataResponseException(status, "汽水账号服务 HTTP $status")
    return try {
        Json.parseToJsonElement(body) as JsonObject
    } catch (_: Exception) {
        error("汽水账号服务响应无效")
    }
}

/** Only a definitive /me denial is represented by null. Commerce is never login evidence. */
internal suspend fun readQishuiMembership(
    previous: QishuiDedicatedSessionProfile?,
    me: suspend () -> JsonObject,
    commerce: suspend () -> JsonObject,
): QishuiDedicatedSessionProfile? {
    val profile = try {
        parseQishuiProfile(me(), "playback")
    } catch (http: MetadataResponseException) {
        if (http.statusCode == 401) return null
        throw http
    } catch (_: QishuiGuestProfile) {
        return null
    } catch (rejected: QishuiBusinessRejection) {
        if (rejected.code == 401L) return null
        throw rejected
    }
    check(previous == null || previous.userId == profile.userId)
    val membership = try {
        parseQishuiCommerceMembership(commerce())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    val known = previous?.takeIf { it.vipKnown }
    val vip = membership?.vipType ?: known?.vipType ?: profile.vipType?.takeIf { it in 0..2 }
    return QishuiDedicatedSessionProfile(
        profile.userId, profile.nickname.ifBlank { previous?.nickname.orEmpty() },
        profile.avatarUrl.ifBlank { previous?.avatarUrl.orEmpty() }, vip ?: 0, vip != null,
        membership?.expireTimeMs ?: known?.vipExpireTime ?: 0L,
    )
}

internal interface DedicatedQishuiQr {
    val verification: StateFlow<QishuiVerificationPrompt?>
    suspend fun create(): PlatformQrLoginTicket
    suspend fun check(ticket: PlatformQrLoginTicket, save: suspend (String) -> PlatformSession): PlatformQrLoginResult
    fun discard(ticket: PlatformQrLoginTicket)
}

@Singleton
class QishuiPlaybackAccountRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val enabled: Flow<Boolean>,
    private val enable: suspend (Boolean) -> Unit,
    private val identify: suspend (String, QishuiDedicatedSessionProfile?) -> QishuiDedicatedSessionProfile?,
    private val qr: DedicatedQishuiQr,
    private val cipher: AccountSessionCipher,
    scope: CoroutineScope,
) {
    @Inject internal constructor(
        @ApplicationContext context: Context,
        settings: SettingsRepository,
        accounts: PlatformAccountRepository,
        passport: QishuiPassportWebRuntime,
        login: PlatformQrLoginRepository,
    ) : this(context.qishuiPlaybackAuth, settings.qishuiDedicatedPlaybackAccountEnabled,
        settings::setQishuiDedicatedPlaybackAccountEnabled, { cookie, previous ->
            val identity = passport.identityFor(QishuiPassportOwner.DEDICATED)
            accounts.identifyQishuiProfileAndMembership(cookie,
                accounts.qishuiPcClientParams(identity.deviceId, identity.installId), previous)
        }, login.dedicatedQr, AccountSessionCipher(AndroidSessionKey(QISHUI_PLAYBACK_KEY_ALIAS)::getOrCreateKey),
        CoroutineScope(SupervisorJob() + Dispatchers.IO))

    @Serializable
    private class Credentials(val profile: QishuiDedicatedSessionProfile, val cookie: String, val generation: String)
    private class Stored(val session: QishuiDedicatedSession?, val status: DedicatedPlaybackAccountStatus)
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
                QishuiDedicatedSession(stored.profile, stored.cookie, stored.generation)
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
        QishuiDedicatedPlaybackPolicyKey.from(on, current.session)
    }.distinctUntilChanged()
    val isDedicatedPlaybackActive = policy.map { it.hasActiveDedicatedAccount }.stateIn(scope, SharingStarted.Eagerly, false)
    val verificationPrompt = qr.verification

    internal suspend fun activeSession(): QishuiDedicatedSession? =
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

    suspend fun createQrTicket(): PlatformQrLoginTicket = coroutineScope {
        val generation = nextAttempt()
        trackQrOperation(generation) {
            val ticket = qr.create()
            synchronized(attempts) {
                if (generation != loginGeneration || !isActive) {
                    qr.discard(ticket)
                    throw CancellationException("汽水二维码已失效")
                }
                pendingTicket = ticket
            }
            ticket
        }
    }

    private suspend fun <T> trackQrOperation(generation: Long, block: suspend () -> T): T = coroutineScope {
        val job = coroutineContext.job
        synchronized(attempts) {
            if (loginGeneration != generation) throw CancellationException("汽水登录已取消")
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
                PlatformSession(MusicSource.QISHUI, loggedIn = true, writeReady = false, userId = p.userId,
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

    suspend fun importCookie(rawCookie: String): Result<QishuiDedicatedSession> = try {
        Result.success(verifyAndSave(rawCookie, nextAttempt(), null))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Result.failure(IllegalArgumentException("汽水音乐凭据无效或账号服务暂不可用"))
    }

    private suspend fun verifyAndSave(raw: String, generation: Long, ticket: PlatformQrLoginTicket?) = withContext(Dispatchers.IO) {
        val cookie = normalizeQishuiPlaybackCookie(raw)
        val verified = QishuiDedicatedSession(requireNotNull(identify(cookie, null)), cookie)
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
            Result.failure(failure)
        }
        lock.withLock {
            val live = state.first().session
            if (live?.cookie != current.cookie || live.credentialGeneration != current.credentialGeneration) {
                return@withLock DedicatedRefreshOutcome.NOT_CONFIGURED
            }
            if (result.isFailure) return@withLock DedicatedRefreshOutcome.NETWORK_UNAVAILABLE
            val profile = result.getOrNull()
            if (profile == null) {
                expire()
                DedicatedRefreshOutcome.EXPIRED
            } else {
                if (profile != live.profile) save(QishuiDedicatedSession(profile, current.cookie, current.credentialGeneration))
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

    private suspend fun save(session: QishuiDedicatedSession, autoEnable: Boolean = false, checkCurrent: () -> Unit = {}) {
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
