package com.songguomusic.app.data.remote

import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject

/** Bound to a single QR flow, including creation, polling and one verified continuation. */
internal class QishuiVerificationStep {
    val trace = UUID.randomUUID().toString().take(8)
    private var presented = false

    suspend fun run(
        query: Map<String, String>,
        form: Map<String, String>?,
        current: () -> Boolean,
        send: suspend (Map<String, String>, Map<String, String>?) -> QishuiPassportWebResponse,
        parse: (String) -> JsonObject,
        verify: suspend (QishuiVerificationDecision) -> String,
    ): QishuiPassportWebResponse {
        suspend fun requireCurrent() {
            currentCoroutineContext().ensureActive()
            if (!current()) throw QishuiVerificationException("汽水二维码已失效，请重新获取")
        }
        requireCurrent()
        val original = query + ("biz_trace_id" to trace)
        val first = send(original, form)
        requireCurrent()
        val challenge = qishuiVerificationDecision(parse(first.body)) ?: return first
        if (presented) repeatedChallenge()
        presented = true
        val proof = verify(challenge)
        requireCurrent()
        val retry = original.toMutableMap()
        retry["isResend"] = "true"
        if (!challenge.modern && proof.isNotBlank()) {
            retry["fp"] = proof
            retry["verifyFp"] = proof
        }
        val posted = form?.toMutableMap()
        for ((key, value) in challenge.fields) {
            if (key !in retry && !form.orEmpty().containsKey(key)) (posted ?: retry)[key] = value
        }
        // A network interruption here has an unknown outcome. Never replay the same confirmation.
        val resumed = try {
            send(retry, posted)
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            throw QishuiVerificationException("验证后的登录确认未完成，请重新获取二维码")
        }
        requireCurrent()
        val result = try {
            parse(resumed.body)
        } catch (_: Exception) {
            throw QishuiVerificationException("无法读取汽水登录结果，请重新获取二维码")
        }
        if (qishuiVerificationDecision(result) != null) repeatedChallenge()
        return resumed
    }

    private fun repeatedChallenge(): Nothing =
        throw QishuiVerificationException("汽水仍要求安全验证，请稍后重新获取二维码")
}
