package com.songguomusic.app.data.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiVerificationDecisionTest {
    private val script = "https://auth.zijieapi.com/component.js?fixture=opaque%2Bvalue"

    private fun modern(url: String = script, extra: JsonObject = buildJsonObject {}): JsonObject = buildJsonObject {
        put("error_code", "2046")
        put("url", url)
        put("biz_params", extra)
    }

    private fun nested(value: JsonObject) = buildJsonObject { put("data", value) }

    private fun rejected(input: JsonObject): QishuiVerificationException =
        assertThrows(QishuiVerificationException::class.java) { qishuiVerificationDecision(input) }

    @Test fun normalPassportResponsesAndUnrelatedUrlsHaveNoVerification() {
        for (raw in listOf("{}", """{"data":{"status":3}}""", """{"error_code":7,"url":"unknown"}""",
            """{"data":{"error_code":0,"verify_center_decision_conf":""}}""",
            """{"verify_center_decision_conf":{"code":0}}""")) {
            assertNull(qishuiVerificationDecision(Json.parseToJsonElement(raw).jsonObject))
        }
    }

    @Test fun topLevelAndNestedModernDecisionsKeepOriginalOfficialScriptAndNoDiagnosticPayload() {
        val payload = modern(extra = buildJsonObject {
            put("sms_code_key", "fixture-only")
            put("verify_ticket", "synthetic-ticket")
            put("verify_token", "synthetic-value")
            put("captcha_result", 1)
        })
        for (root in listOf(payload, nested(payload))) {
            val result = requireNotNull(qishuiVerificationDecision(root))
            assertTrue(result.modern)
            assertEquals(script, result.scriptUrl)
            assertEquals(payload, result.decision)
            assertEquals(mapOf("sms_code_key" to "fixture-only", "verify_ticket" to "synthetic-ticket",
                "verify_token" to "synthetic-value", "captcha_result" to "1"), result.fields)
            assertFalse(result.toString().contains("synthetic"))
            assertFalse(result.toString().contains("fixture"))
            assertFalse(result.toString().contains("https"))
        }
    }

    @Test fun legacyJsonStringAndObjectUseOnlyThePinnedOfficialComponent() {
        for (code in listOf(10_000, 20_000)) {
            val decision = buildJsonObject { put("code", code); put("url", "https://untrusted.invalid/never-loaded.js") }
            val payload = buildJsonObject {
                put("error_code", 2046)
                put("sms_code_key", "synthetic")
                put("verify_center_decision_conf", decision.toString())
            }
            val result = requireNotNull(qishuiVerificationDecision(nested(payload)))
            assertFalse(result.modern)
            assertEquals(decision, result.decision)
            assertEquals("https://lf-rc1.yhgfb-cn-static.com/obj/rc-client-security/secsdk-captcha/2.28.11/captcha.js",
                result.scriptUrl)
            assertEquals(mapOf("sms_code_key" to "synthetic"), result.fields)
            val secondary = requireNotNull(qishuiVerificationDecision(buildJsonObject {
                put("verify_center_secondary_decision_conf", decision)
                put("sms_code_key", "unused")
            }))
            assertFalse(secondary.modern)
            assertEquals(decision, secondary.decision)
            assertTrue(secondary.fields.isEmpty())
        }
    }

    @Test fun refusesMissingMalformedUnsupportedAndOversizedDecisions() {
        rejected(buildJsonObject { put("error_code", 2046) })
        rejected(nested(modern("")))
        for (value in listOf("", "[]", "{", "{}", """{"code":404}""", "x".repeat(131_073))) {
            rejected(nested(buildJsonObject {
                put("error_code", 2046)
                put("verify_center_decision_conf", value)
            }))
        }
        rejected(modern(extra = buildJsonObject { put("ignored", "x".repeat(131_073)) }))
    }

    @Test fun onlyExactOfficialHttpsScriptHostsAreAllowed() {
        for (host in listOf("auth.zijieapi.com", "lf-rc1.yhgfb-cn-static.com", "lf-headquarters-speed.yhgfb-cn-static.com",
            "lf-cdn-tos.bytescm.com", "lf3-cdn-tos.bytescm.com", "lf6-cdn-tos.bytescm.com", "lf-luna.qishui.com")) {
            val url = "https://$host/sample.js"
            assertEquals(url, qishuiVerificationDecision(modern(url))?.scriptUrl)
        }
        for (url in listOf(
            "http://auth.zijieapi.com/fixture", "//auth.zijieapi.com/fixture", "javascript:fixture",
            "https://auth.zijieapi.com.evil.invalid/fixture", "https://other.auth.zijieapi.com/fixture",
            "https://auth.zijieapi.com@evil.invalid/fixture", "https://user@auth.zijieapi.com/fixture",
            "https://@auth.zijieapi.com/fixture", "https://auth.zijieapi.com:8443/fixture",
            "https://auth.zijieapi.com:/fixture", "https://auth.zijieapi.com/fixture#ignored",
            "https://auth.zijieapi.com/fixture\n", "https://auth.zijieapi.com/", script + "x".repeat(8192),
        )) {
            val failure = rejected(modern(url))
            assertFalse(failure.toString().contains("fixture"))
            assertNull(failure.cause)
        }
    }

    @Test fun businessParamsCannotOverwriteQrIdentityOrDestination() {
        val extra = buildJsonObject {
            for (name in listOf(
                "token", "device_id", "did", "iid", "next", "request_host", "is_frontier", "aid", "session_cookie",
                "msToken", "isResend", "verify_portrait_id", "verify_user_id", "captcha_session_id", "verify_redirect_url",
                "verify_account", "captcha_device_id", "verify_phone", "verify_next", "verify_fp", "captcha_host", "verify__token",
                "captcha_AID", "verify_token&token", "verify_token%00", "__proto__", "verify_" + "a".repeat(64),
            )) put(name, "ignored")
            put("verify_object", buildJsonObject { put("next", "ignored") })
            put("verify_ticket", "fixture")
        }
        val result = requireNotNull(qishuiVerificationDecision(modern(extra = extra)))
        assertEquals(mapOf("verify_ticket" to "fixture"), result.fields)
    }

    @Test fun extensionFieldsHaveCountByteAndControlCharacterLimits() {
        for (value in listOf("a".repeat(4097), "测".repeat(1400), "a\rb")) {
            rejected(modern(extra = buildJsonObject { put("verify_ticket", value) }))
        }
        rejected(modern(extra = buildJsonObject {
            put("verify_token", "a".repeat(4096))
            put("captcha_ticket", "b".repeat(4096))
        }))
        rejected(modern(extra = JsonObject((1..17).associate { "verify_step_$it" to JsonPrimitive("value") })))
    }
}
