package com.songguomusic.app.data.remote

import com.songguomusic.app.data.model.MusicSource
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class QishuiPassportIsolationTest {
    private val dedicated = QishuiLoginScope.DEDICATED
    private val main = QishuiLoginScope.MAIN

    @Test fun pathScopedSessionsAreRemovedAndOnlyDeviceCookiesCanSurviveBetweenPolls() {
        val device = setOf("msToken", "s_v_web_id", "ttwid")
        val session = qishuiSessionKeys + setOf("passport_csrf_token", "biz_trace_id")
        val header = (session + device).joinToString("; ") { "$it=fixture" }
        assertEquals(session, passportCookiesToClear(header, clearIdentity = false))
        assertEquals(session + device, passportCookiesToClear(header, clearIdentity = true))
        for (endpoint in listOf("get_qrcode", "check_qrconnect")) {
            val path = "/passport/web/$endpoint/"
            for (i in 2..path.length) {
                if (i == path.length || path[i - 1] == '/' || path[i] == '/') {
                    assertTrue(path.take(i) in passportCookiePaths)
                }
            }
        }
        val ticket = PlatformQrLoginTicket("id", PlatformQrLoginType.QISHUI, qrContent = "fixture", expiresAt = 1L)
        assertFalse(ticket.toString().contains("fixture"))
    }

    @Test fun identityAndVerificationSlotsAreSeparate() {
        assertEquals("qishui_passport_web_runtime", main.owner.preferencesName)
        assertEquals("qishui_dedicated_passport_web_runtime", dedicated.owner.preferencesName)
        val prompts = QishuiVerificationSlots<Any>()
        val mainPrompt = Any()
        val dedicatedPrompt = Any()
        prompts[main].value = mainPrompt
        assertNull(prompts[dedicated].value)
        prompts[dedicated].value = dedicatedPrompt
        assertSame(mainPrompt, prompts[main].value)
        assertFalse(prompts[dedicated].compareAndSet(mainPrompt, null))
        assertTrue(prompts[main].compareAndSet(mainPrompt, null))
        assertSame(dedicatedPrompt, prompts[dedicated].value)
    }

    @Test fun switchingOwnerClearsDeviceCookiesEvenAfterInterruptedSetup() = runBlocking {
        val clears = mutableListOf<Boolean>()
        val gate = QishuiPassportGate({}, { clearIdentity ->
            clears += clearIdentity
            if (clears.size == 1) throw IOException()
        }, {})
        assertTrue(runCatching { gate.login(main.owner, true) { fail() } }.exceptionOrNull() is IOException)
        gate.login(main.owner, false) {}
        gate.login(dedicated.owner, true) {}
        gate.login(dedicated.owner, false) {}
        gate.login(main.owner, false) {}
        assertEquals(listOf(true, true, true, false, false, false, true), clears)
    }

    @Test fun confirmationFailureAndCancellationAlwaysClearDedicatedSession() = runBlocking {
        val events = mutableListOf<String>()
        val gate = QishuiPassportGate({ events += "owner:$it" }, { events += "clear" }, { events += "stop" })
        var mainWrites = 0
        var dedicatedWrites = 0
        val session = PlatformSession(MusicSource.QISHUI, true, false)
        suspend fun save(scope: QishuiLoginScope) = scope.saveVerified("sessionid=fixture",
            main = { mainWrites++; session }, dedicated = { dedicatedWrites++; session })
        gate.login(dedicated.owner, true) {
            events += "confirm"
            assertSame(session, save(dedicated))
        }
        assertEquals(listOf("owner:DEDICATED", "clear", "confirm", "clear"), events)
        events.clear()
        val failed = runCatching {
            gate.login(dedicated.owner, false) {
                events += "failed"
                throw IOException()
            }
        }
        assertTrue(failed.exceptionOrNull() is IOException)
        assertEquals(listOf("clear", "failed", "stop", "clear"), events)
        events.clear()
        val blocked = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.login(dedicated.owner, false) {
                events += "verify"
                awaitCancellation()
            }
        }
        blocked.cancelAndJoin()
        assertEquals(listOf("clear", "verify", "stop", "clear"), events)
        assertFalse(gate.busy)
        assertEquals(0, mainWrites)
        assertEquals(1, dedicatedWrites)
        events.clear()
        gate.login(main.owner, false) { save(main) }
        assertEquals(listOf("owner:MAIN", "clear"), events)
        assertEquals(1, mainWrites)
        assertEquals(1, dedicatedWrites)
    }

    @Test fun logoutAndMainQrCannotInterruptDedicatedVerification() = runBlocking {
        val events = mutableListOf<String>()
        val gate = QishuiPassportGate({ events += it.name }, { events += "clear" }, {})
        val finish = CompletableDeferred<Unit>()
        val verify = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.login(dedicated.owner, true) {
                events += "challenge"
                finish.await()
                events += "verified"
            }
        }
        val logout = launch(start = CoroutineStart.UNDISPATCHED) { gate.logout { events += "logout" } }
        val primary = launch(start = CoroutineStart.UNDISPATCHED) { gate.login(main.owner, true) { events += "main" } }
        assertEquals(listOf("DEDICATED", "clear", "challenge"), events)
        finish.complete(Unit)
        joinAll(verify, logout, primary)
        assertEquals(listOf("DEDICATED", "clear", "challenge", "verified", "clear",
            "logout", "clear", "MAIN", "clear", "main"), events)
    }
}
