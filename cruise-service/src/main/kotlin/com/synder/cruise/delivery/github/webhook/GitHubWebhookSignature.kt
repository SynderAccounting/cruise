package com.synder.cruise.delivery.github.webhook

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * GitHub's signature of a webhook delivery: `X-Hub-Signature-256: sha256=<hex>`, the HMAC-SHA256 of the raw
 * body with the webhook's secret. Compared in constant time; anything else — no header, another algorithm — is refused.
 */
object GitHubWebhookSignature {
    private const val PREFIX = "sha256="

    fun isValid(
        secret: String,
        body: ByteArray,
        header: String?,
    ): Boolean {
        if (header == null || !header.startsWith(PREFIX)) return false
        val expected = PREFIX + hex(hmac(secret, body))
        return MessageDigest.isEqual(expected.toByteArray(), header.trim().lowercase().toByteArray())
    }

    /** The header GitHub would send for [body]: what a test signs a delivery with. */
    fun sign(
        secret: String,
        body: ByteArray,
    ): String = PREFIX + hex(hmac(secret, body))

    private fun hmac(
        secret: String,
        body: ByteArray,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return mac.doFinal(body)
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
