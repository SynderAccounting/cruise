package com.synder.cruise.shared.crypto.service

import com.synder.cruise.shared.crypto.OTHER_TEST_DATA_KEY
import com.synder.cruise.shared.crypto.TEST_DATA_KEY
import com.synder.cruise.shared.crypto.testEncryption
import java.util.Base64
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/**
 * The one cipher: it writes `v2:` under the data key and reads only that. A blank value stays empty; anything else that
 * does not open fails loudly, naming the place, never the value. A missing or malformed key stops the start.
 */
class EncryptionServiceTest {
    private val service = testEncryption()

    private val place = "the setting GITHUB_TOKEN (organization 00000000-0000-0000-0000-000000000001)"

    @Test
    fun `it writes v2 under the data key - a fresh IV each time - and reads it back`() {
        val first = service.encrypt("ghp_s3cr3tT0ken")
        val second = service.encrypt("ghp_s3cr3tT0ken")

        assertThat(first).startsWith("v2:")
        assertThat(first).isNotEqualTo(second)
        assertThat(Base64.getDecoder().decode(first.removePrefix("v2:"))).hasSize(12 + "ghp_s3cr3tT0ken".length + 16)
        assertThat(service.decrypt(first) { place }).isEqualTo("ghp_s3cr3tT0ken")
        assertThat(EncryptionService(TEST_DATA_KEY).decrypt(second) { place }).isEqualTo("ghp_s3cr3tT0ken")
        assertThat(service.decrypt(service.encrypt("pässwörd ✓")) { place }).isEqualTo("pässwörd ✓")
    }

    @Test
    fun `a blank value stays empty, and an empty secret written reads back empty`() {
        assertThat(service.decrypt("") { place }).isEmpty()
        assertThat(service.decrypt("   ") { place }).isEmpty()
        assertThat(service.decrypt(service.encrypt("")) { place }).isEmpty()
    }

    /** Old ciphertexts, Base64 and raw text alike: only `v2:` is read, and nothing is handed back in its place. */
    @Test
    fun `a value not in the v2 format is refused, naming the place and not the value`() {
        val notV2 =
            listOf(
                Base64.getEncoder().encodeToString(ByteArray(40) { (it * 3).toByte() }),
                Base64.getEncoder().encodeToString("a-token-saved-as-base64".toByteArray()),
                "ghp_raw_token_kept_in_the_clear",
                "0123456789abcdef0123456789abcdef01234567",
                "V2:" + service.encrypt("ghp_s3cr3tT0ken").removePrefix("v2:"),
            )

        for (stored in notV2) {
            assertUnreadable(service, stored, "it is not in the v2 format")
        }
    }

    @Test
    fun `a v2 value under another key fails loudly, naming the place and not the value`() {
        val stored = service.encrypt("ghp_s3cr3tT0ken")

        assertUnreadable(EncryptionService(OTHER_TEST_DATA_KEY), stored, "does not open it")
    }

    @Test
    fun `a v2 value altered in the database fails loudly`() {
        val stored = service.encrypt("ghp_s3cr3tT0ken")
        val body = Base64.getDecoder().decode(stored.removePrefix("v2:"))
        body[body.size - 1] = (body[body.size - 1] + 1).toByte()
        val tampered = "v2:" + Base64.getEncoder().encodeToString(body)

        assertUnreadable(service, tampered, "does not open it")
        assertUnreadable(service, stored.dropLast(4), "does not open it")
        assertUnreadable(service, "v2:%%not*base64%%", "not valid base64")
        assertUnreadable(service, "v2:" + Base64.getEncoder().encodeToString(ByteArray(20)), "too short")
        assertUnreadable(service, "v2:", "too short")
    }

    private fun assertUnreadable(
        service: EncryptionService,
        stored: String,
        reason: String,
    ) {
        val thrown = assertThrows<StoredSecretUnreadable> { service.decrypt(stored) { place } }

        assertThat(thrown.message).startsWith("Cannot decrypt $place: ").contains(reason).doesNotContain("ghp_s3cr3tT0ken")
        if (stored.length > "v2:".length) assertThat(thrown.message).doesNotContain(stored.removePrefix("v2:"))
        // A cause could carry the decoder's own message, which quotes a character of the value.
        assertThat(thrown.cause).isNull()
    }

    @Test
    fun `no key refuses to start, saying how to make one`() {
        for (key in listOf("", "   ")) {
            assertThatThrownBy { EncryptionService(key) }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageStartingWith("DATA_ENCRYPTION_KEY is not set")
                .hasMessageContaining("openssl rand -base64 32")
        }
    }

    @Test
    fun `a key that is not the base64 of 32 bytes refuses to start, saying how long it is`() {
        assertThatThrownBy { EncryptionService(Base64.getEncoder().encodeToString(ByteArray(16))) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("DATA_ENCRYPTION_KEY must be the base64 of exactly 32 bytes (openssl rand -base64 32); it decodes to 16")
        assertThatThrownBy { EncryptionService(Base64.getEncoder().encodeToString(ByteArray(64))) }.hasMessageEndingWith("it decodes to 64")
        assertThatThrownBy { EncryptionService("not base64 at all!") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("DATA_ENCRYPTION_KEY is not base64")
            .hasMessageNotContaining("not base64 at all!")
    }

    /** The server's environment names it DATA_ENCRYPTION_KEY, read as it is spelled. */
    @Test
    fun `the bean reads its key from the environment's name, and no key or a bad one stops the context`() {
        val runner = ApplicationContextRunner().withUserConfiguration(EncryptionService::class.java)

        runner.withPropertyValues("DATA_ENCRYPTION_KEY=$TEST_DATA_KEY").run { context ->
            assertThat(context.getBean(EncryptionService::class.java).decrypt(service.encrypt("ghp_x")) { place }).isEqualTo("ghp_x")
        }
        runner.run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageStartingWith("DATA_ENCRYPTION_KEY is not set")
        }
        runner.withPropertyValues("DATA_ENCRYPTION_KEY=${Base64.getEncoder().encodeToString(ByteArray(24))}").run { context ->
            assertThat(context).hasFailed()
            assertThat(context.startupFailure).rootCause().hasMessageEndingWith("it decodes to 24")
        }
    }

    @Test
    fun `a key pasted with a trailing newline is the same key`() {
        val stored = service.encrypt("ghp_s3cr3tT0ken")

        assertThat(EncryptionService("$TEST_DATA_KEY\n").decrypt(stored) { place }).isEqualTo("ghp_s3cr3tT0ken")
    }
}
