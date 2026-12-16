package com.songguomusic.app.data.remote

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.songguomusic.app.data.prefs.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

private val Context.playbackAuth by preferencesDataStore("netease_playback_auth")
enum class DedicatedPlaybackAccountStatus { UNCONFIGURED, ACTIVE, EXPIRED }
enum class DedicatedRefreshOutcome { REFRESHED, EXPIRED, NETWORK_UNAVAILABLE, NOT_CONFIGURED }

internal fun NeteaseSession.knownSvip() = profile.svipActive.takeIf { profile.svipKnown }

internal fun playbackCookieFingerprint(value: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

internal data class DedicatedPlaybackPolicyKey(
    val enabled: Boolean,
    val userId: Long?,
    val cookieFingerprint: String?,
    val vipType: Int?,
    val svipKnown: Boolean?,
    private val rawSvipActive: Boolean?,
    val svipExpireTime: Long? = null,
) {
    val svipActive: Boolean? get() = rawSvipActive.takeIf { svipKnown == true }
    val hasActiveDedicatedAccount: Boolean get() = enabled && userId != null && cookieFingerprint != null

    companion object {
        internal fun from(enabled: Boolean, session: NeteaseSession?): DedicatedPlaybackPolicyKey {
            val active = session.takeIf { enabled }
            return DedicatedPlaybackPolicyKey(
                enabled = enabled,
                userId = active?.profile?.userId,
                cookieFingerprint = active?.cookie?.let(::playbackCookieFingerprint),
                vipType = active?.profile?.vipType,
                svipKnown = active?.profile?.svipKnown,
                rawSvipActive = active?.profile?.svipActive,
                svipExpireTime = active?.profile?.svipExpireTime,
            )
        }
    }
}

internal fun dedicatedPlaybackPolicy(
    enabled: Flow<Boolean>, sessions: Flow<NeteaseSession?>,
): Flow<DedicatedPlaybackPolicyKey> = combine(enabled, sessions) { active, session ->
    DedicatedPlaybackPolicyKey.from(active, session)
}.distinctUntilChanged()

internal suspend fun resolveDedicatedRefreshOutcome(
    current: NeteaseSession?,
    fetchProfile: suspend (NeteaseSession) -> NeteaseSessionProfile?,
    currentCookie: suspend () -> String?,
    onSave: suspend (String, NeteaseSessionProfile) -> Unit,
    onExpire: suspend () -> Unit,
): DedicatedRefreshOutcome {
    if (current == null) return DedicatedRefreshOutcome.NOT_CONFIGURED
    val profile = try {
        fetchProfile(current)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return DedicatedRefreshOutcome.NETWORK_UNAVAILABLE
    }
    if (currentCookie() != current.cookie) return DedicatedRefreshOutcome.NOT_CONFIGURED
    return if (profile == null) {
        onExpire()
        DedicatedRefreshOutcome.EXPIRED
    } else {
        onSave(current.cookie, profile)
        DedicatedRefreshOutcome.REFRESHED
    }
}

internal class NeteasePlaybackSession(val account: NeteaseSession?, val dedicated: Boolean) {
    companion object {
        suspend fun choose(dedicated: NeteaseSession?, primary: suspend () -> NeteaseSession?): NeteasePlaybackSession =
            if (dedicated != null) NeteasePlaybackSession(dedicated, true) else NeteasePlaybackSession(primary(), false)
    }
}

@Singleton
class NeteasePlaybackAccountRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val settings: SettingsRepository,
    private val json: Json,
    private val crypto: AccountSessionCipher,
    private val playbackProfile: suspend (String, NeteaseSessionProfile?) -> NeteaseSessionProfile?,
    primarySvip: Flow<Boolean?>,
    private val primary: () -> NeteaseAccountRepository,
    scope: CoroutineScope,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        primary: NeteaseAccountRepository,
        settings: SettingsRepository,
        json: Json,
    ) : this(context.playbackAuth, settings, json, NeteaseSessionCrypto("songguo_netease_playback_v1"),
        primary::playbackProfile, primary.svipActive, { primary }, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    private val cipherKey = stringPreferencesKey("ciphertext")
    private val profileKey = stringPreferencesKey("profile")
    private val expired = booleanPreferencesKey("expired")
    private val lock = Mutex()
    private var loginGeneration = 0L
    private var pendingTicket: QrLoginTicket? = null
    private data class Stored(val session: NeteaseSession?, val status: DedicatedPlaybackAccountStatus)
    private var decoded: Pair<Preferences, Stored>? = null
    private val state = store.data.map(::decode)
    @Synchronized
    private fun decode(prefs: Preferences): Stored {
        decoded?.takeIf { it.first == prefs }?.let { return it.second }
        val cipher = prefs[cipherKey]
        val result = if (cipher == null) {
            Stored(null, if (prefs[expired] == true) DedicatedPlaybackAccountStatus.EXPIRED else DedicatedPlaybackAccountStatus.UNCONFIGURED)
        } else {
            val active = runCatching {
                NeteaseSession(json.decodeFromString<NeteaseSessionProfile>(requireNotNull(prefs[profileKey])), crypto.decrypt(cipher),
                    playbackCookieFingerprint(cipher))
            }.getOrNull()
            Stored(active, if (active != null) DedicatedPlaybackAccountStatus.ACTIVE else DedicatedPlaybackAccountStatus.EXPIRED)
        }
        decoded = prefs to result
        return result
    }
    private val observed = state.shareIn(scope, SharingStarted.Eagerly, replay = 1)
    val session = observed.map { it.session }.stateIn(scope, SharingStarted.Eagerly, null)
    val status = observed.map { it.status }.stateIn(scope, SharingStarted.Eagerly, DedicatedPlaybackAccountStatus.UNCONFIGURED)
    val svipActive = observed.map { it.session?.knownSvip() }.stateIn(scope, SharingStarted.Eagerly, null)
    internal val policy = dedicatedPlaybackPolicy(settings.privatePlaybackAccountEnabled, observed.map { it.session })
    val isDedicatedPlaybackActive = policy.map { it.hasActiveDedicatedAccount }.stateIn(scope, SharingStarted.Eagerly, false)
    val effectiveNeteaseSvipActive = combine(policy, primarySvip) { key, main ->
        if (!key.hasActiveDedicatedAccount) main else key.svipActive
    }.stateIn(scope, SharingStarted.Eagerly, null)

    init { scope.launch { refreshSessionAndSvip() } }

    internal suspend fun activeSession(): NeteaseSession? =
        if (settings.privatePlaybackAccountEnabled.first()) withContext(Dispatchers.IO) { state.first().session } else null

    internal suspend fun playbackSession() = NeteasePlaybackSession.choose(activeSession()) { primary().session.first() }

    suspend fun cookieOrNull(): String? = activeSession()?.cookie
    suspend fun createQrTicket(): QrLoginTicket {
        val generation = beginLogin()
        val ticket = primary().createQrTicket()
        lock.withLock { if (loginGeneration == generation) pendingTicket = ticket }
        return ticket
    }

    suspend fun checkQrLogin(ticket: QrLoginTicket): QrLoginResult {
        if (lock.withLock { ticket != pendingTicket }) return QrLoginResult.Expired
        var saved = false
        val result = primary().checkQrLogin(ticket) { cookie, profile ->
            lock.withLock {
                if (ticket == pendingTicket) {
                    save(cookie, profile, autoEnable = true)
                    pendingTicket = null
                    saved = true
                }
            }
        }
        return if (result is QrLoginResult.Success && !saved) QrLoginResult.Expired else result
    }

    private suspend fun beginLogin(): Long = lock.withLock {
        pendingTicket = null
        ++loginGeneration
    }

    suspend fun importCookie(rawCookie: String): Result<NeteaseSessionProfile> = try {
        val cookie = rawCookie.trim().removePrefix("Cookie:").trim()
        require(cookie.length in 1..16384 && cookie.all { it.code in 32..126 } &&
            cookie.split(';').any { it.trim().startsWith("MUSIC_U=") && it.substringAfter('=').isNotBlank() })
        val generation = beginLogin()
        val profile = requireNotNull(playbackProfile(cookie, null))
        lock.withLock {
            check(generation == loginGeneration)
            save(cookie, profile, autoEnable = true)
        }
        Result.success(profile)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        Result.failure(IllegalArgumentException("网易云凭据无效或账号服务暂不可用"))
    }

    suspend fun refreshSessionAndSvipOutcome(): DedicatedRefreshOutcome = withContext(Dispatchers.IO) {
        val current = state.first().session ?: return@withContext DedicatedRefreshOutcome.NOT_CONFIGURED
        resolveDedicatedRefreshOutcome(
            current = current,
            fetchProfile = { playbackProfile(it.cookie, it.profile) },
            currentCookie = { lock.withLock { state.first().session?.takeIf { it == current }?.cookie } },
            onSave = { cookie, profile ->
                lock.withLock {
                    if (state.first().session != current || profile == current.profile) return@withLock
                    // The encrypted cookie is the generation token. Profile-only writes must keep its IV.
                    if (DedicatedPlaybackPolicyKey.from(true, current) ==
                        DedicatedPlaybackPolicyKey.from(true, current.copy(profile = profile))) {
                        store.edit { it[profileKey] = json.encodeToString(NeteaseSessionProfile.serializer(), profile) }
                    } else {
                        save(cookie, profile)
                    }
                }
            },
            onExpire = {
                lock.withLock {
                    if (state.first().session == current) expire()
                }
            },
        )
    }

    suspend fun refreshSessionAndSvip(): Boolean {
        val outcome = refreshSessionAndSvipOutcome()
        return outcome == DedicatedRefreshOutcome.REFRESHED || outcome == DedicatedRefreshOutcome.NETWORK_UNAVAILABLE
    }

    suspend fun markExpiredIfMatching(cookie: String, generation: String? = null) = withContext(Dispatchers.IO) {
        lock.withLock {
            val live = state.first().session
            if (live?.cookie == cookie && (generation == null || live.credentialGeneration == generation)) expire()
        }
    }

    private suspend fun expire() {
        store.edit {
            it.clear()
            it[expired] = true
        }
    }

    suspend fun clearSession() {
        lock.withLock {
            loginGeneration++
            pendingTicket = null
            store.edit { it.clear() }
        }
    }

    private suspend fun save(cookie: String, profile: NeteaseSessionProfile, autoEnable: Boolean = false) = withContext(Dispatchers.IO) {
        val encrypted = crypto.encrypt(cookie)
        store.edit {
            it[cipherKey] = encrypted
            it[profileKey] = json.encodeToString(NeteaseSessionProfile.serializer(), profile)
            it.remove(expired)
        }
        if (autoEnable) settings.setPrivatePlaybackAccountEnabled(true)
        Unit
    }
}
