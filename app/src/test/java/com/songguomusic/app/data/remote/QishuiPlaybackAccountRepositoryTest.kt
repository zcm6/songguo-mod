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
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class QishuiQrFixture : DedicatedQishuiQr {
    override val verification = MutableStateFlow<QishuiVerificationPrompt?>(null)
    val discarded = mutableListOf<String>()
    var creates = 0
    override suspend fun create() = PlatformQrLoginTicket((++creates).toString(), PlatformQrLoginType.QISHUI,
        expiresAt = System.currentTimeMillis() + 60_000L)
    override suspend fun check(ticket: PlatformQrLoginTicket, save: suspend (String) -> PlatformSession) =
        PlatformQrLoginResult.Success(save("sessionid=qr"))
    override fun discard(ticket: PlatformQrLoginTicket) { discarded += ticket.id }
}

class QishuiPlaybackAccountRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = AccountSessionCipher { key }
    private val qr = QishuiQrFixture()
    private var me: suspend () -> String = { """{"user":{"id":"42","nickname":"listener","vip_type":1}}""" }
    private var http = 200
    private var commerce: () -> String = { """{"membership":{"is_membership":true,"membership_type":"svip","expire_time":4102444800}}""" }
    private var calls = 0
    private lateinit var repo: QishuiPlaybackAccountRepository
    private lateinit var settings: SettingsRepository
    private lateinit var auth: DataStore<Preferences>

    private fun exercise(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        withTimeout(15_000) {
            withPreferenceStore(File(folder.root, "settings.preferences_pb")) { store ->
                withPreferenceStore(File(folder.root, "qishui.preferences_pb")) { credentials ->
                    settings = SettingsRepository(store)
                    auth = credentials
                    val background = SupervisorJob()
                    repo = QishuiPlaybackAccountRepository(credentials, settings.qishuiDedicatedPlaybackAccountEnabled,
                        settings::setQishuiDedicatedPlaybackAccountEnabled, { _, previous ->
                            calls++
                            readQishuiMembership(previous, { parseQishuiAccountResponse(http, me()) },
                                { parseQishuiAccountResponse(200, commerce()) })
                        }, qr, cipher, CoroutineScope(background + Dispatchers.IO))
                    try {
                        coroutineScope(block)
                    } finally {
                        background.cancelAndJoin()
                    }
                }
            }
        }
    }

    @Test fun encryptedPreferencesRoundTripWithRandomIvAndIndependentSwitch() = exercise {
        assertFalse(settings.qishuiDedicatedPlaybackAccountEnabled.first())
        val stored = repo.importCookie(" Cookie: sessionid=fixture; a=b ").getOrThrow()
        val restored = requireNotNull(repo.activeSession())
        assertNotSame(stored, restored)
        assertEquals("sessionid=fixture; a=b", restored.cookie)
        assertEquals(stored.profile, restored.profile)
        assertEquals(2, restored.profile.vipType)
        assertEquals(4102444800000L, restored.profile.vipExpireTime)
        assertEquals("QishuiDedicatedSession(userId=42, redacted)", restored.toString())
        assertEquals(0, qr.creates)
        assertFalse(settings.privatePlaybackAccountEnabled.first())
        assertTrue(settings.qishuiDedicatedPlaybackAccountEnabled.first())
        assertEquals(2, repo.vipType.filterNotNull().first())
        val encrypted = auth.data.first().asMap().values.single() as String
        assertFalse(encrypted.contains("sessionid"))
        assertFalse(encrypted.contains("listener"))
        val text = cipher.decrypt(encrypted)
        assertNotEquals(encrypted, cipher.encrypt(text))
        val bytes = Base64.getDecoder().decode(encrypted)
        assertEquals(12 + text.toByteArray().size + 16, bytes.size)
        bytes[12] = (bytes[12].toInt() xor 1).toByte()
        assertThrows(javax.crypto.AEADBadTagException::class.java) { cipher.decrypt(Base64.getEncoder().encodeToString(bytes)) }
        settings.setPrivatePlaybackAccountEnabled(true)
        settings.setQishuiDedicatedPlaybackAccountEnabled(false)
        assertTrue(settings.privatePlaybackAccountEnabled.first())
        assertNull(repo.activeSession())
        assertEquals(DedicatedPlaybackAccountStatus.ACTIVE, repo.status.first { it == DedicatedPlaybackAccountStatus.ACTIVE })
        repo.clearSession()
        assertTrue(auth.data.first().asMap().isEmpty())
    }

    @Test fun policyFiltersDisplayOnlyFieldsButTracksRightsAndFingerprint() {
        val p = QishuiDedicatedSessionProfile("42", vipType = 2, vipKnown = true, vipExpireTime = 123)
        fun key(profile: QishuiDedicatedSessionProfile = p, cookie: String = "x", enabled: Boolean = true) =
            QishuiDedicatedPlaybackPolicyKey.from(enabled, QishuiDedicatedSession(profile, cookie))
        assertEquals(key(), key(p.copy(nickname = "new", avatarUrl = "https://example.invalid")))
        for (other in listOf(key(p.copy(userId = "43")), key(p.copy(vipKnown = false)), key(p.copy(vipType = 1)),
            key(p.copy(vipExpireTime = 234)), key(cookie = "y"), key(enabled = false))) assertNotEquals(key(), other)
        assertEquals(key(enabled = false), key(cookie = "y", enabled = false))
    }

    @Test fun onlyRecognizedNonemptyAsciiSessionsReachMe() = exercise {
        for (bad in listOf("", "Cookie:", "sessionid=", "xsessionid=a", "sessionid=a\r\nInjected:b",
            "uid_tt=中文", "sessionid=a\t", "sid_tt=\u007f", "sessionid=" + "x".repeat(16375))) {
            assertTrue(repo.importCookie(bad).isFailure)
        }
        assertEquals(0, calls)
        assertFalse(settings.qishuiDedicatedPlaybackAccountEnabled.first())
        for (name in listOf("sessionid", "sessionid_ss", "sid_guard", "sid_tt", "uid_tt", "uid_tt_ss")) {
            assertEquals("$name=x", normalizeQishuiPlaybackCookie("cookie: $name=x"))
        }
        assertEquals(16384, normalizeQishuiPlaybackCookie("sessionid=" + "x".repeat(16374)).length)
    }

    @Test fun lateImportsCannotReplaceNewLoginOrLogout() = exercise {
        val normal = me
        for (action in listOf("begin", "cancel", "replace", "logout")) {
            repo.clearSession()
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            me = { entered.complete(Unit); resume.await(); normal() }
            val late = async { repo.importCookie("sessionid=late") }
            entered.await()
            me = normal
            when (action) {
                "begin" -> repo.beginLogin()
                "cancel" -> repo.cancelLogin()
                "replace" -> repo.importCookie("sessionid=new").getOrThrow()
                else -> repo.clearSession()
            }
            resume.complete(Unit)
            assertTrue(late.await().isFailure)
            assertEquals(if (action == "replace") "sessionid=new" else null, repo.activeSession()?.cookie)
        }
    }

    @Test fun qrOnlyCommitsTheCurrentTicketAndNeverGrantsWriteAccess() = exercise {
        val first = repo.createQrTicket()
        val second = repo.createQrTicket()
        assertTrue(first.id in qr.discarded)
        assertSame(PlatformQrLoginResult.Expired, repo.checkQrLogin(first))
        val success = repo.checkQrLogin(second) as PlatformQrLoginResult.Success
        assertFalse(success.session.writeReady)
        assertEquals("sessionid=qr", repo.activeSession()?.cookie)
        assertSame(PlatformQrLoginResult.Expired, repo.checkQrLogin(second))
        val ticket = repo.createQrTicket()
        val entered = CompletableDeferred<Unit>()
        me = { entered.complete(Unit); awaitCancellation() }
        val poll = async { repo.checkQrLogin(ticket) }
        entered.await()
        repo.clearSession()
        poll.join()
        assertTrue(poll.isCancelled)
        assertTrue(ticket.id in qr.discarded)
        assertNull(repo.activeSession())
    }

    @Test fun emptyFirstProfileDoesNotExpireLaterSignedInUser() = exercise {
        repo.importCookie("sid_tt=test").getOrThrow()
        val original = auth.data.first()
        me = { """{"status_code":0,"data":{"is_login":true,"my_info":{},"user":{"id":"42"}}}""" }
        assertEquals(DedicatedRefreshOutcome.REFRESHED, repo.refreshSessionAndVipOutcome())
        assertEquals("42", repo.activeSession()?.profile?.userId)
        assertEquals(original, auth.data.first())
    }

    @Test fun conflictingProfilesOrIncompleteLoginKeepCredentials() = exercise {
        repo.importCookie("sid_tt=test").getOrThrow()
        val original = auth.data.first()
        for (data in listOf(
            """{"my_info":{"id":"42"},"user":{"id":"43"}}""",
            """{"my_info":{"user_info":{"uid":"42"},"user":{"id":"43"}}}""",
            """{"is_login":true,"my_info":{},"user":{}}""",
        )) {
            me = { """{"status_code":0,"data":$data}""" }
            assertEquals(DedicatedRefreshOutcome.NETWORK_UNAVAILABLE, repo.refreshSessionAndVipOutcome())
            assertEquals(original, auth.data.first())
        }
    }

    @Test fun refreshExpiresOnlyForDefinitiveAccountDenial() = exercise {
        val normal = me
        assertEquals(DedicatedRefreshOutcome.NOT_CONFIGURED, repo.refreshSessionAndVipOutcome())
        for ((code, body) in listOf(401 to "", 200 to """{"status_code":0,"user":{}}""",
            200 to """{"status_code":0,"data":{"user":null,"is_login":false}}""",
            200 to """{"status_code":0,"data":{"my_info":{},"user":{"id":"0"},"is_login":false}}""",
            200 to """{"data":{"user":{"id":"0"}}}""", 200 to """{"status_code":401}""")) {
            http = 200
            me = normal
            repo.importCookie("sessionid=test").getOrThrow()
            http = code
            me = { body }
            assertEquals(DedicatedRefreshOutcome.EXPIRED, repo.refreshSessionAndVipOutcome())
            assertNull(repo.activeSession())
            assertEquals(true, auth.data.first().asMap().values.single())
            repo.status.first { it == DedicatedPlaybackAccountStatus.EXPIRED }
        }
    }

    @Test fun throttlingMalformedDataAndNetworkFailuresKeepTheOriginalCiphertext() = exercise {
        repo.importCookie("sid_tt=test").getOrThrow()
        val original = auth.data.first()
        for (code in listOf(403, 429, 500, 503, 204, 302)) {
            http = code
            assertEquals(DedicatedRefreshOutcome.NETWORK_UNAVAILABLE, repo.refreshSessionAndVipOutcome())
        }
        http = 200
        for (body in listOf("", "not-json", "[]", "{}", """{"user":"bad"}""", """{"status_code":7}""",
            """{"status_code":0,"my_info":{"user":"broken"}}""",
            """{"status_code":403}""", """{"user":{"id":"other"}}""")) {
            me = { body }
            assertEquals(DedicatedRefreshOutcome.NETWORK_UNAVAILABLE, repo.refreshSessionAndVipOutcome())
        }
        for (error in listOf(IOException(), SocketTimeoutException())) {
            me = { throw error }
            assertEquals(DedicatedRefreshOutcome.NETWORK_UNAVAILABLE, repo.refreshSessionAndVipOutcome())
        }
        assertEquals(original, auth.data.first())
        assertEquals("sid_tt=test", repo.activeSession()?.cookie)
        assertEquals(DedicatedPlaybackAccountStatus.ACTIVE, repo.status.value)
    }

    @Test fun commerceFailureKeepsKnownMembershipOrUsesMeWithoutExpiringLogin() = exercise {
        repo.importCookie("sessionid=test").getOrThrow()
        commerce = { throw IOException() }
        assertEquals(DedicatedRefreshOutcome.REFRESHED, repo.refreshSessionAndVipOutcome())
        assertEquals(2, repo.activeSession()?.profile?.vipType)
        assertEquals(4102444800000L, repo.activeSession()?.profile?.vipExpireTime)
        repo.importCookie("sessionid=other").getOrThrow()
        assertEquals(1, repo.activeSession()?.profile?.vipType)
        me = { """{"data":{"user":{"id":"42"},"vip":{"is_vip":true,"vip_stage":"svip"}}}""" }
        repo.importCookie("sessionid=second").getOrThrow()
        assertEquals(2, repo.activeSession()?.profile?.vipType)
        commerce = { """{"membership":{"is_membership":false}}""" }
        assertTrue(repo.refreshSessionAndVip())
        assertEquals(0, repo.activeSession()?.profile?.vipType)
    }

    @Test fun replacedCredentialsSurviveLateRefreshAndPlaybackDenials() = exercise {
        val normal = me
        for (replacement in listOf("sessionid=other", "sessionid=old", null)) {
            val old = repo.importCookie("sessionid=old").getOrThrow()
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            me = { entered.complete(Unit); resume.await(); """{"status_code":401}""" }
            val late = async { repo.refreshSessionAndVipOutcome() }
            entered.await()
            me = normal
            if (replacement == null) repo.clearSession() else repo.importCookie(replacement).getOrThrow()
            resume.complete(Unit)
            assertEquals(DedicatedRefreshOutcome.NOT_CONFIGURED, late.await())
            repo.markExpiredIfMatching(old.cookie, old.credentialGeneration)
            assertEquals(replacement, repo.activeSession()?.cookie)
            if (replacement != null) {
                repo.markExpiredIfMatching(replacement)
                assertNull(repo.activeSession())
            }
        }
    }
}
