package com.synder.cruise.delivery.github.webhook

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** GitHub's `X-Hub-Signature-256` (ACME-1460): the body signed with the secret, and nothing else, passes. */
class GitHubWebhookSignatureTest {
    private val secret = "It's a Secret to Everybody"
    private val body = "Hello, World!".toByteArray()

    @Test
    fun `GitHub's own example passes`() {
        // The example of GitHub's "Validating webhook deliveries" page.
        val header = "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17"

        assertThat(GitHubWebhookSignature.isValid(secret, body, header)).isTrue()
        assertThat(GitHubWebhookSignature.sign(secret, body)).isEqualTo(header)
    }

    @Test
    fun `another secret, another body, no header or another algorithm fails`() {
        val header = GitHubWebhookSignature.sign(secret, body)

        assertThat(GitHubWebhookSignature.isValid("another secret", body, header)).isFalse()
        assertThat(GitHubWebhookSignature.isValid(secret, "Hello, World?".toByteArray(), header)).isFalse()
        assertThat(GitHubWebhookSignature.isValid(secret, body, null)).isFalse()
        assertThat(GitHubWebhookSignature.isValid(secret, body, header.replace("sha256=", "sha1="))).isFalse()
        assertThat(GitHubWebhookSignature.isValid(secret, body, "")).isFalse()
    }
}
