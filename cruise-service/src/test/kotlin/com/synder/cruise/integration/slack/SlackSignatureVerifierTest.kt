package com.synder.cruise.integration.slack

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SlackSignatureVerifierTest {
    private val secret = "8f742231b10e8888abcd99yyyzzz85a5"
    private val body = "token=abc&command=%2Fcruise&text=hi"
    private val ts = 1_700_000_000L

    private fun sign(
        secret: String,
        ts: Long,
        body: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        val hex = mac.doFinal("v0:$ts:$body".toByteArray()).joinToString("") { "%02x".format(it) }
        return "v0=$hex"
    }

    @Test
    fun `accepts a valid, fresh signature`() {
        val sig = sign(secret, ts, body)
        assertTrue(SlackSignatureVerifier.isValid(secret, ts.toString(), body, sig, nowEpochSec = ts + 10))
    }

    @Test
    fun `rejects a tampered body`() {
        val sig = sign(secret, ts, body)
        assertFalse(SlackSignatureVerifier.isValid(secret, ts.toString(), "$body&evil=1", sig, nowEpochSec = ts + 10))
    }

    @Test
    fun `rejects a stale timestamp (replay)`() {
        val sig = sign(secret, ts, body)
        assertFalse(SlackSignatureVerifier.isValid(secret, ts.toString(), body, sig, nowEpochSec = ts + 601))
    }
}
