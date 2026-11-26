package com.synder.cruise.shared.crypto.service

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/** The variable that holds the data key: the base64 of exactly 32 random bytes (`openssl rand -base64 32`). */
const val KEY_VARIABLE = "DATA_ENCRYPTION_KEY"

/**
 * The one cipher of the portal's stored secrets: the settings rows the catalog marks secret and the users' GitHub tokens
 * per project. A secret is stored as `v2:` + `base64(iv || ciphertext+tag)`, AES-256-GCM under `DATA_ENCRYPTION_KEY`
 * with a 12-byte random IV and a 128-bit tag. A blank stored value reads as empty; any other value that does not open
 * fails ([StoredSecretUnreadable]). The key is required: a missing or malformed one stops the start here.
 */
@Service
class EncryptionService(
    @Value("\${DATA_ENCRYPTION_KEY:}")
    configuredKey: String,
) {
    private val key: SecretKeySpec = parseKey(configuredKey)

    private val random = SecureRandom()

    /** [value] encrypted as `v2:` under the data key, with a fresh IV. */
    fun encrypt(value: String): String {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return V2_PREFIX + Base64.getEncoder().encodeToString(iv + cipher.doFinal(value.toByteArray()))
    }

    /**
     * [stored] decrypted; a blank value is empty. Anything else that is not a `v2:` value the key opens fails with
     * [StoredSecretUnreadable], naming [where]: the place the value is stored, never the value.
     */
    fun decrypt(
        stored: String,
        where: () -> String,
    ): String {
        if (stored.isBlank()) return ""
        if (!isV2(stored)) throw StoredSecretUnreadable(where(), "it is not in the v2 format")
        val combined =
            try {
                Base64.getDecoder().decode(stored.substring(V2_PREFIX.length))
            } catch (_: IllegalArgumentException) {
                // The decoder's message quotes a character of the value: not passed on.
                throw StoredSecretUnreadable(where(), "the v2 text is not valid base64")
            }
        if (combined.size < IV_BYTES + TAG_BITS / Byte.SIZE_BITS) throw StoredSecretUnreadable(where(), "the v2 text is too short")
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, combined.copyOfRange(0, IV_BYTES)))
            String(cipher.doFinal(combined, IV_BYTES, combined.size - IV_BYTES))
        } catch (_: GeneralSecurityException) {
            throw StoredSecretUnreadable(where(), "$KEY_VARIABLE does not open it - the wrong key, or the text was altered")
        }
    }

    companion object {
        /** What marks a value written under `DATA_ENCRYPTION_KEY`. */
        const val V2_PREFIX = "v2:"

        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        /** Whether [stored] is in the `v2:` format. */
        fun isV2(stored: String): Boolean = stored.startsWith(V2_PREFIX)

        /** `DATA_ENCRYPTION_KEY` as an AES-256 key; refused unless it is set to the base64 of exactly 32 bytes. */
        private fun parseKey(configured: String): SecretKeySpec {
            val text = configured.trim()
            check(text.isNotEmpty()) {
                "$KEY_VARIABLE is not set: set it to the key the stored secrets are encrypted with, or on a new installation " +
                    "to the output of openssl rand -base64 32"
            }
            val bytes =
                try {
                    Base64.getDecoder().decode(text)
                } catch (_: IllegalArgumentException) {
                    throw IllegalStateException("$KEY_VARIABLE is not base64: set it to the output of openssl rand -base64 32")
                }
            check(bytes.size == KEY_BYTES) {
                "$KEY_VARIABLE must be the base64 of exactly $KEY_BYTES bytes (openssl rand -base64 32); it decodes to ${bytes.size}"
            }
            return SecretKeySpec(bytes, "AES")
        }
    }
}
