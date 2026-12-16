package com.songguomusic.app.data.remote

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.songguomusic.app.data.prefs.SettingsRepository
import com.songguomusic.app.data.prefs.withPreferenceStore
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Base64
import javax.crypto.KeyGenerator
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.Json
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class QqQrFixture : DedicatedQqQr {
    val discarded = mutableListOf<String>()
    var creates = 0
    override suspend fun create(type: PlatformQrLoginType) = PlatformQrLoginTicket((++creates).toString(), type,
        expiresAt = System.currentTimeMillis() + 60_000L)
    override suspend fun check(ticket: PlatformQrLoginTicket, save: suspend (String) -> PlatformSession) =
        PlatformQrLoginResult.Success(DedicatedQrScope.DEDICATED.saveVerified(
            "uin=42; qm_keyst=qr; nickname=测试", { error("Unexpected primary write") }, save))
    override fun discard(ticket: PlatformQrLoginTicket) { discarded += ticket.id }
}

class QqPlaybackAccountRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AccountSessionCipher { key }
    private val qr = QqQrFixture()
    private val profile = QqDedicatedSessionProfile("42", "listener", vipType = 1, vipKnown = true)
    private var identify: suspend () -> QqDedicatedSessionProfile? = { profile }
    private var calls = 0
    private lateinit var repo: QqPlaybackAccountRepository
    private lateinit var settings: SettingsRepository
    private lateinit var auth: DataStore<Preferences>
    private lateinit var backgroundScope: CoroutineScope

    private fun exercise(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        withTimeout(15_000) {
            withPreferenceStore(File(folder.root, "settings.preferences_pb")) { store ->
                withPreferenceStore(File(folder.root, "qq.preferences_pb")) { credentials ->
                    settings = SettingsRepository(store)
                    auth = credentials
                    val background = SupervisorJob()
                    backgroundScope = CoroutineScope(background + Dispatchers.IO)
                    repo = QqPlaybackAccountRepository(credentials, settings.qqDedicatedPlaybackAccountEnabled,
                        settings::setQqDedicatedPlaybackAccountEnabled, { _, _ ->
                            calls++
                            identify()
                        }, qr, cipher, backgroundScope)
                    try {
                        coroutineScope(block)
                    } finally {
                        background.cancelAndJoin()
                    }
                }
            }
        }
    }

    @Test fun encryptedRoundTripRedactsCredentialsAndKeepsSettingsIndependent() = exercise {
        assertEquals("songguo_qq_playback_v1", QQ_PLAYBACK_KEY_ALIAS)
        assertFalse(settings.qqDedicatedPlaybackAccountEnabled.first())
        assertEquals(DedicatedRefreshOutcome.NOT_CONFIGURED, repo.refreshSessionAndVipOutcome())
        val saved = repo.importCookie(" Cookie: uin=o0042; musickey=fixture ").getOrThrow()
        val restored = requireNotNull(repo.activeSession())
        assertNotSame(saved, restored)
        assertEquals("fixture", cookieMap(restored.cookie)["qm_keyst"])
        assertEquals(profile, restored.profile)
        assertEquals("QqDedicatedSession(userId=42, redacted)", restored.toString())
        assertEquals(1, repo.vipType.filterNotNull().first())
        assertFalse(settings.qishuiDedicatedPlaybackAccountEnabled.first())
        assertFalse(settings.privatePlaybackAccountEnabled.first())
        val encrypted = auth.data.first().asMap().values.single() as String
        assertFalse(encrypted.contains("fixture"))
        assertFalse(encrypted.contains("listener"))
        val text = cipher.decrypt(encrypted)
        assertNotEquals(encrypted, cipher.encrypt(text))
        val bytes = Base64.getDecoder().decode(encrypted)
        assertEquals(12 + text.toByteArray().size + 16, bytes.size)
        bytes[12] = (bytes[12].toInt() xor 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java) { cipher.decrypt(Base64.getEncoder().encodeToString(bytes)) }
        settings.setQqDedicatedPlaybackAccountEnabled(false)
        assertNull(repo.activeSession())
        assertEquals(DedicatedPlaybackAccountStatus.ACTIVE, repo.status.first { it == DedicatedPlaybackAccountStatus.ACTIVE })
        repo.clearSession()
        assertTrue(auth.data.first().asMap().isEmpty())
    }

    @Test fun policyIgnoresDisplayChangesButRecognizesCredentialsAndRights() {
        fun policy(p: QqDedicatedSessionProfile = profile, cookie: String = "fixture", enabled: Boolean = true) =
            QqDedicatedPlaybackPolicyKey.from(enabled, QqDedicatedSession(p, cookie))
        assertEquals(policy(), policy(profile.copy(nickname = "changed", avatarUrl = "fixture")))
        assertNotEquals(policy(), policy(profile.copy(vipKnown = false)))
        assertNotEquals(policy(), policy(profile.copy(vipType = 0)))
        assertNotEquals(policy(), policy(cookie = "new"))
        assertEquals(policy(enabled = false), policy(cookie = "new", enabled = false))
    }

    @Test fun cookieValidationPrecedesAnyRequestsAndOnlyMusicTicketsQualify() = exercise {
        for (bad in listOf("", "Cookie:", "uin=42; musicid=43; qm_keyst=x", "uin=0; qm_keyst=x", "uin=abc42; qm_keyst=x", "uin=42; p_skey=x",
            "uin=42; qm_keyst=x\r\nInjected:b", "uin=42; music_key=中文", "uin=42; qm_keyst=\t",
            "uin=42; qm_keyst=" + "x".repeat(16384))) assertTrue(repo.importCookie(bad).isFailure)
        assertEquals(0, calls)
        for (name in listOf("qm_keyst", "qqmusic_key", "musickey", "music_key")) {
            assertEquals("fixture", cookieMap(normalizeQqPlaybackCookie("cookie: uin=42; $name=fixture"))["qm_keyst"])
        }
    }

    @Test fun qqAndWechatOnlyCommitLiveTicketsToReadOnlyDedicatedSession() = exercise {
        for (type in listOf(PlatformQrLoginType.QQ, PlatformQrLoginType.QQ_WECHAT)) {
            val first = repo.createQrTicket(type)
            val second = repo.createQrTicket(type)
            assertEquals(type, second.type)
            assertTrue(first.id in qr.discarded)
            assertSame(PlatformQrLoginResult.Expired, repo.checkQrLogin(first))
            val result = repo.checkQrLogin(second) as PlatformQrLoginResult.Success
            assertFalse(result.session.writeReady)
            assertEquals("qr", cookieMap(repo.activeSession()!!.cookie)["qm_keyst"])
            assertSame(PlatformQrLoginResult.Expired, repo.checkQrLogin(second))
        }
        val ticket = repo.createQrTicket()
        val entered = CompletableDeferred<Unit>()
        identify = { entered.complete(Unit); awaitCancellation() }
        val poll = async { repo.checkQrLogin(ticket) }
        entered.await()
        repo.clearSession()
        poll.join()
        assertTrue(poll.isCancelled)
        assertTrue(ticket.id in qr.discarded)
        assertNull(repo.activeSession())
    }

    @Test fun cancelledPrimaryAndDedicatedQrCreationAbortHttpAndLeaveNoTicket() = exercise {
        for (dedicated in listOf(true, false)) for (path in listOf("/ptqrshow", "/connect/qrconnect", "/connect/qrcode/fixture")) {
            val entered = CompletableDeferred<Call>()
            val release = CountDownLatch(1)
            val client = qrClient { call ->
                if (call.request().url.encodedPath == path) {
                    entered.complete(call)
                    check(release.await(5, TimeUnit.SECONDS))
                }
            }
            val login = platformLogin(client)
            val account = QqPlaybackAccountRepository(auth, flowOf(true), {}, { _, _ -> profile },
                login.dedicatedQqQr, cipher, backgroundScope)
            val type = if (path == "/ptqrshow") PlatformQrLoginType.QQ else PlatformQrLoginType.QQ_WECHAT
            val initial = login.pendingCount
            val job = launch { if (dedicated) account.createQrTicket(type) else login.create(type) }
            val call = try {
                entered.await().also { if (dedicated) account.cancelLogin() else job.cancel() }
            } finally { release.countDown() }
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(path, initial, login.pendingCount)
            assertTrue(path, call.isCanceled())
        }
    }

    private fun platformLogin(client: OkHttpClient, clock: () -> Long = System::currentTimeMillis) =
        PlatformQrLoginRepository(client, Json, { error("Unexpected account write") },
            { error("Unexpected passport") }, { error("Unexpected Bodian call") }, clock)

    private fun qrClient(before: (Call) -> Unit) = OkHttpClient.Builder().addInterceptor { chain ->
        before(chain.call())
        val text = when (chain.request().url.encodedPath) {
            "/connect/qrconnect" -> "/connect/qrcode/fixture"
            "/ptqrlogin" -> "ptuiCB('66','','','','waiting')"
            "/connect/l/qrconnect" -> "wx_errcode=408"
            else -> "fixture-image"
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("fixture").code(200)
            .header("Set-Cookie", "qrsig=fixture; Path=/").body(text.toResponseBody()).build()
    }.build()

    @Test fun newQrCleansExpiredCookiesWithoutDiscardingLiveTicketsOrCrossingScopes() = exercise {
        var now = System.currentTimeMillis()
        val login = platformLogin(qrClient {}) { now }
        val old = login.create(PlatformQrLoginType.QQ)
        val live = login.create(PlatformQrLoginType.QQ_WECHAT)
        assertSame(PlatformQrLoginResult.Waiting, login.check(old))
        now = old.expiresAt
        val dedicated = login.dedicatedQqQr.create(PlatformQrLoginType.QQ)
        assertEquals(2, login.pendingCount)
        assertSame(PlatformQrLoginResult.Expired, login.check(old))
        assertSame(PlatformQrLoginResult.Waiting, login.check(live))
        login.discard(dedicated)
        assertSame(PlatformQrLoginResult.Expired, login.check(dedicated))
        assertEquals(2, login.pendingCount)
        login.dedicatedQqQr.discard(dedicated)
        login.discard(live)
        assertEquals(0, login.pendingCount)
    }

    @Test fun refreshRetainsCiphertextForTransientFailuresButRevokesDefinitiveDenials() = exercise {
        repo.importCookie("uin=42; qm_keyst=fixture").getOrThrow()
        identify = { profile.copy(nickname = "new") }
        assertEquals(DedicatedRefreshOutcome.REFRESHED, repo.refreshSessionAndVipOutcome())
        val original = auth.data.first()
        for (failure in listOf(IOException(), SocketTimeoutException(), IllegalStateException()) +
            listOf(403, 429, 500, 503).map { com.songguomusic.app.data.cache.MetadataResponseException(it, "fixture") }) {
            identify = { throw failure }
            assertEquals(DedicatedRefreshOutcome.NETWORK_UNAVAILABLE, repo.refreshSessionAndVipOutcome())
            assertEquals(original, auth.data.first())
            assertNotNull(repo.activeSession())
        }
        identify = { null }
        assertEquals(DedicatedRefreshOutcome.EXPIRED, repo.refreshSessionAndVipOutcome())
        assertNull(repo.activeSession())
        assertEquals(true, auth.data.first().asMap().values.single())
        identify = { profile }
        repo.importCookie("uin=42; qm_keyst=fixture").getOrThrow()
        identify = { throw com.songguomusic.app.data.cache.MetadataResponseException(401, "fixture") }
        assertEquals(DedicatedRefreshOutcome.EXPIRED, repo.refreshSessionAndVipOutcome())
        assertNull(repo.activeSession())
    }

    @Test fun explicitRejectionsAndEmptyOrMalformedResponsesAreDistinct() {
        fun accepted(raw: String) = verifiedQqResponse(kotlinx.serialization.json.Json.parseToJsonElement(raw)
            as kotlinx.serialization.json.JsonObject, "42", rpc = true)
        assertTrue(accepted("""{"code":0,"req":{"code":0,"data":{"uin":"42"}}}"""))
        assertFalse(accepted("""{"code":401}"""))
        assertFalse(accepted("""{"code":0,"req":{"code":1000}}"""))
        for (uin in listOf("0", "")) assertFalse(accepted("""{"code":0,"req":{"code":0,"data":{"uin":"$uin"}}}"""))
        for (raw in listOf("", "{", "{}", """{"code":0,"req":{"code":0,"data":{}}}""",
            """{"code":0,"req":{"code":0,"data":{"uin":"43"}}}""")) {
            assertTrue(runCatching { accepted(raw) }.isFailure)
        }
    }

    @Test fun lateLoginAndRefreshCannotOverwriteRebindLogoutOrNewAttempt() = exercise {
        for (action in listOf("begin", "cancel", "clear", "rebind", "refresh")) {
            val original = repo.importCookie("uin=42; qqmusic_key=old").getOrThrow()
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            identify = { entered.complete(Unit); resume.await(); if (action == "refresh") null else profile }
            val late = async {
                if (action == "refresh") repo.refreshSessionAndVipOutcome() == DedicatedRefreshOutcome.NOT_CONFIGURED
                else repo.importCookie("uin=42; qm_keyst=late").isFailure
            }
            entered.await()
            identify = { profile }
            when (action) {
                "begin" -> repo.beginLogin()
                "cancel" -> repo.cancelLogin()
                "clear" -> repo.clearSession()
                else -> repo.importCookie("uin=42; qqmusic_key=old").getOrThrow()
            }
            resume.complete(Unit)
            assertTrue(late.await())
            if (action == "clear") assertNull(repo.activeSession()) else {
                if (action == "refresh") repo.markExpiredIfMatching(original.cookie, original.credentialGeneration)
                assertEquals(original.cookie, repo.activeSession()?.cookie)
            }
        }
    }
}
