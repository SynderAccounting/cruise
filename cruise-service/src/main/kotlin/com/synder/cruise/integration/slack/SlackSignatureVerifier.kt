package com.synder.cruise.integration.slack

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

object SlackSignatureVerifier {
    private const val MAX_SKEW_SECONDS = 60L * 5

    fun isValid(
        signingSecret: String,
        timestamp: String,
        rawBody: String,
        providedSignature: String,
        nowEpochSec: Long,
    ): Boolean {
        val ts = timestamp.toLongOrNull() ?: return false
        if (abs(nowEpochSec - ts) > MAX_SKEW_SECONDS) return false
        val expected = "v0=" + hmacHex(signingSecret, "v0:$ts:$rawBody")
        return MessageDigest.isEqual(expected.toByteArray(), providedSignature.toByteArray())
    }

    private fun hmacHex(
        secret: String,
        data: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return mac.doFinal(data.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
