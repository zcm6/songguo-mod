package com.songguomusic.app.data.remote

import java.net.URI
import java.net.URISyntaxException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** In-memory input to the official component. Only the original login may consume its callback. */
internal class QishuiVerificationDecision(
    val modern: Boolean,
    val decision: JsonObject,
    val scriptUrl: String,
    val fields: Map<String, String>,
) {
    override fun toString() = "QishuiVerificationDecision(redacted)"
}

private const val LEGACY_SCRIPT =
    "https://lf-rc1.yhgfb-cn-static.com/obj/rc-client-security/secsdk-captcha/2.28.11/captcha.js"
private const val MAX_DECISION_LENGTH = 131_072
private val verificationHosts = setOf(
    "auth.zijieapi.com",
    "lf-rc1.yhgfb-cn-static.com",
    "lf-headquarters-speed.yhgfb-cn-static.com",
    "lf-cdn-tos.bytescm.com",
    "lf3-cdn-tos.bytescm.com",
    "lf6-cdn-tos.bytescm.com",
    "lf-luna.qishui.com",
)

private fun unsupportedVerification(): Nothing = throw QishuiVerificationException(
    "汽水音乐未提供可用的官方安全验证入口，请刷新二维码后重试",
)

private fun verifiedScriptUrl(raw: String): String {
    if (raw.length !in 1..8192 || raw.any { it.code !in 33..126 }) unsupportedVerification()
    val uri = try {
        URI(raw)
    } catch (_: URISyntaxException) {
        unsupportedVerification()
    }
    val host = uri.host ?: unsupportedVerification()
    if (!uri.scheme.equals("https", ignoreCase = true) || host.lowercase() !in verificationHosts ||
        uri.rawAuthority != host || uri.rawUserInfo != null || uri.port != -1 || uri.rawFragment != null ||
        uri.rawPath.trim('/').isBlank()
    ) unsupportedVerification()
    return raw
}

private val extraFieldName = Regex("(verify|captcha)_[a-z0-9]+(?:_[a-z0-9]+)*")
private val reservedFieldParts = listOf(
    "account", "user", "uid", "passport", "login", "session", "cookie", "csrf", "auth",
    "phone", "mobile", "email", "password", "identity", "credential",
    "device", "install", "portrait", "did", "iid", "fingerprint", "fp", "platform", "aid",
    "host", "url", "uri", "redirect", "callback", "next", "origin", "domain", "return", "resend",
)

/** A narrow extension namespace keeps Passport's QR, origin, identity and session parameters immutable. */
private fun verificationFields(params: JsonObject?): Map<String, String> {
    if (params == null) return emptyMap()
    var bytes = 0
    return buildMap {
        for ((key, raw) in params) {
            if (key != "sms_code_key") {
                if (key.length > 64 || !extraFieldName.matches(key)) continue
                val suffix = key.substringAfter('_').replace("_", "")
                if (reservedFieldParts.any(suffix::contains)) continue
            }
            val value = (raw as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: continue
            val count = value.toByteArray(Charsets.UTF_8).size
            bytes += key.length + count
            if (size >= 16 || count > 4096 || bytes > 8192 || value.any(Char::isISOControl)) unsupportedVerification()
            put(key, value)
        }
    }
}

private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

internal fun qishuiVerificationDecision(root: JsonObject): QishuiVerificationDecision? {
    val payloads = listOfNotNull(root["data"] as? JsonObject, root)
    val challenges = payloads.filter { it.number("error_code") == 2046 }
    val modern = challenges.firstOrNull { "url" in it && it["url"] != JsonNull }
    if (modern != null) {
        val url = (modern["url"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: unsupportedVerification()
        if (modern.toString().length > MAX_DECISION_LENGTH) unsupportedVerification()
        return QishuiVerificationDecision(
            modern = true,
            decision = modern,
            scriptUrl = verifiedScriptUrl(url),
            fields = verificationFields(modern["biz_params"] as? JsonObject),
        )
    }
    val raw = payloads.firstNotNullOfOrNull { payload ->
        listOf("verify_center_decision_conf", "verify_center_secondary_decision_conf").firstNotNullOfOrNull { key ->
            payload[key]?.takeUnless { it == JsonNull || (it is JsonPrimitive && it.content.isBlank()) }
        }
    }
    if (raw == null) {
        if (challenges.isNotEmpty()) unsupportedVerification()
        return null
    }
    val legacy = when {
        raw is JsonObject && raw.toString().length <= MAX_DECISION_LENGTH -> raw
        raw is JsonPrimitive && raw.isString && raw.content.length <= MAX_DECISION_LENGTH -> try {
            Json.parseToJsonElement(raw.content) as? JsonObject
        } catch (_: SerializationException) {
            null
        }
        else -> null
    }
    if (legacy == null || legacy.number("code") !in setOf(10_000, 20_000)) {
        if (challenges.isNotEmpty()) unsupportedVerification()
        return null
    }
    val sms = payloads.firstNotNullOfOrNull { it["sms_code_key"]?.takeIf { value -> value is JsonPrimitive && value.isString } }
    val fields = if (challenges.isNotEmpty() && sms != null) verificationFields(JsonObject(mapOf("sms_code_key" to sms)))
        else emptyMap()
    return QishuiVerificationDecision(false, legacy, LEGACY_SCRIPT, fields)
}
