package com.songguomusic.app.data.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiVerificationStepTest {
    private val modern = """{"data":{"error_code":2046,"url":"https://auth.zijieapi.com/component.js","biz_params":{"verify_ticket":"test","token":"different","next":"foreign"}}}"""
    private val legacy = """{"data":{"error_code":2046,"verify_center_decision_conf":{"code":10000},"sms_code_key":"test"}}"""
    private val waiting = """{"data":{"status":"2"}}"""
    private val originalQuery = mapOf("next" to "https://api.qishui.com")
    private val originalForm = mapOf("token" to "test-only", "is_new_login" to "1")

    private class Attempt {
        val step = QishuiVerificationStep()
        val queries = mutableListOf<Map<String, String>>()
        val posts = mutableListOf<Map<String, String>?>()
        var active = true
        var calls = 0

        suspend fun run(
            first: String, next: String? = null,
            query: Map<String, String> = emptyMap(), form: Map<String, String>? = null,
            verify: suspend () -> String = { "" },
        ): String {
            var count = 0
            return step.run(
                query, form, current = { active },
                send = { q, f ->
                    queries.add(q)
                    posts.add(f)
                    val body = if (count++ == 0) first else next ?: throw java.io.IOException("network")
                    QishuiPassportWebResponse(200, body, "", "")
                },
                parse = { Json.parseToJsonElement(it).jsonObject },
                verify = { calls++; verify() },
            ).body
        }
    }

    @Test fun ordinaryResponseHasNoWidgetOrSecondRequest() = runBlocking {
        val a = Attempt()
        assertEquals(waiting, a.run(waiting, form = originalForm))
        assertEquals(0, a.calls)
        assertSame(originalForm, a.posts.single())
    }

    @Test fun modernActionWaitsForUserThenOnlyRepeatsTheOriginalPoll() = runBlocking {
        val a = Attempt()
        val opened = CompletableDeferred<Unit>()
        val result = CompletableDeferred<String>()
        val task = async {
            a.run(modern, waiting, form = originalForm) { opened.complete(Unit); result.await() }
        }
        opened.await()
        assertEquals(1, a.posts.size)
        assertFalse(task.isCompleted)
        result.complete("")
        assertEquals(waiting, task.await())
        assertEquals(2, a.queries.size)
        assertEquals(mapOf("biz_trace_id" to a.step.trace, "isResend" to "true"), a.queries.last())
        assertEquals(originalForm + ("verify_ticket" to "test"), a.posts.last())
        assertEquals(1, a.calls)
    }

    @Test fun createQrKeepsItsQueryWithoutSwitchingToPost() = runBlocking {
        val a = Attempt()
        assertEquals(waiting, a.run(legacy, waiting, originalQuery) { "test-receipt" })
        assertTrue(a.posts.all { it == null })
        assertEquals(originalQuery + mapOf("biz_trace_id" to a.step.trace, "isResend" to "true", "sms_code_key" to "test",
            "fp" to "test-receipt", "verifyFp" to "test-receipt"), a.queries.last())
    }

    @Test fun traceStaysWithTheSameQrThroughPollingAndVerification() = runBlocking {
        val a = Attempt()
        a.run(waiting, query = originalQuery)
        a.run(waiting, form = originalForm)
        a.run(modern, waiting, query = mapOf("biz_trace_id" to "foreign"), form = originalForm)
        assertEquals(4, a.queries.size)
        assertTrue(a.step.trace.matches(Regex("[0-9a-f]{8}")))
        assertTrue(a.queries.all { it["biz_trace_id"] == a.step.trace })
        assertFalse(a.queries.first().containsKey("isResend"))
        assertEquals("true", a.queries.last()["isResend"])
        assertFalse(Attempt().step.trace == a.step.trace)
    }

    @Test fun cancelledOrSupersededWidgetCannotResume() = runBlocking {
        for (superseded in listOf(true, false)) {
            val a = Attempt()
            val failure = runCatching {
                a.run(modern, waiting) {
                    if (!superseded) throw QishuiVerificationException("已取消")
                    a.active = false
                    ""
                }
            }.exceptionOrNull()
            assertTrue(failure is QishuiVerificationException)
            assertEquals(1, a.queries.size)
        }
    }

    @Test fun cancellingPollingRevokesAnInFlightPrompt() = runBlocking {
        val a = Attempt()
        val opened = CompletableDeferred<Unit>()
        val task = async { a.run(legacy, waiting) { opened.complete(Unit); kotlinx.coroutines.awaitCancellation() } }
        opened.await()
        task.cancelAndJoin()
        assertEquals(1, a.posts.size)
    }

    @Test fun repeatedChallengesAndUncertainResponseDoNotLoop() = runBlocking {
        for (response in listOf(modern, legacy, null, "invalid")) {
            val a = Attempt()
            val failure = runCatching { a.run(modern, response) }.exceptionOrNull()
            assertTrue(failure is QishuiVerificationException)
            assertEquals(1, a.calls)
            assertEquals(2, a.posts.size)
        }
    }

    @Test fun laterPollCannotRepeatAChallengeForTheSameTicket() = runBlocking {
        val a = Attempt()
        a.run(modern, waiting)
        assertTrue(runCatching { a.run(legacy, waiting) }.exceptionOrNull() is QishuiVerificationException)
        assertEquals(1, a.calls)
        assertEquals(3, a.posts.size)
    }
}
