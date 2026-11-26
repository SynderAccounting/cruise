package com.synder.cruise.security.service

import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.security.domain.UserEmailToken
import com.synder.cruise.security.repository.UserEmailTokenRepository
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/** The mailed links' tokens: random, kept only as a hash, spent once, open for their purpose's lifetime. */
class EmailTokensTest {
    private val repository: UserEmailTokenRepository = mock(UserEmailTokenRepository::class.java)
    private val tokens = EmailTokens(repository)

    @Test
    fun `a token is 32 random bytes a link carries as they are, and never the same twice`() {
        val random = SecureRandom()
        val made = List(50) { EmailTokens.newToken(random) }

        assertThat(made).allSatisfy { assertThat(it).matches("[A-Za-z0-9_-]{43}") }
        assertThat(made.toSet()).hasSize(50)
    }

    @Test
    fun `what the database keeps is the token's SHA-256 in hex, and anything else is no token`() {
        val token = EmailTokens.newToken(SecureRandom())

        val hash = EmailTokens.hashOf(token)
        assertThat(hash).matches("[0-9a-f]{64}").isNotEqualTo(token)
        assertThat(EmailTokens.hashOf(" $token ")).isEqualTo(hash)
        assertThat(EmailTokens.hashOf(token.dropLast(2))).isNull()
        assertThat(EmailTokens.hashOf("not a token!")).isNull()
        assertThat(EmailTokens.hashOf("")).isNull()
        assertThat(EmailTokens.hashOf("${token}AA")).describedAs("more than 32 bytes").isNull()
    }

    @Test
    fun `a confirmation link lasts a day, a reset link an hour`() {
        assertThat(EmailTokenPurpose.VERIFY_EMAIL.lifetime).isEqualTo(Duration.ofHours(24))
        assertThat(EmailTokenPurpose.RESET_PASSWORD.lifetime).isEqualTo(Duration.ofHours(1))
    }

    @Test
    fun `a token is open until it expires or is spent`() {
        val expiresAt = Instant.parse("2026-10-27T10:00:00Z")
        val token = UserEmailToken(UUID.randomUUID(), EmailTokenPurpose.RESET_PASSWORD, "f".repeat(64), "kate@acme.example", expiresAt)

        assertThat(EmailTokens.isOpen(token, expiresAt.minusSeconds(1))).isTrue()
        assertThat(EmailTokens.isOpen(token, expiresAt)).isFalse()
        token.usedAt = expiresAt.minusSeconds(60)
        assertThat(EmailTokens.isOpen(token, expiresAt.minusSeconds(1))).isFalse()
    }

    @Test
    fun `an issued token is stored as its hash, for its purpose's lifetime, and only a resend spends the older ones`() {
        val userId = UUID.randomUUID()
        val purpose = EmailTokenPurpose.VERIFY_EMAIL
        val before = Instant.now()

        val issued = tokens.issue(userId, "kate@acme.example", purpose)

        val saved = ArgumentCaptor.forClass(UserEmailToken::class.java)
        verify(repository).save(saved.capture())
        assertThat(saved.value.tokenHash).isEqualTo(EmailTokens.hashOf(issued.token))
        assertThat(saved.value.email).isEqualTo("kate@acme.example")
        assertThat(saved.value.userId).isEqualTo(userId)
        assertThat(saved.value.expiresAt).isEqualTo(issued.expiresAt)
        assertThat(issued.expiresAt).isBetween(before.plus(Duration.ofHours(24)), Instant.now().plus(Duration.ofHours(24)))
        verify(repository, never()).spendOpen(eq(userId) ?: userId, eq(purpose) ?: purpose, any(Instant::class.java) ?: before)

        tokens.issue(userId, "kate@acme.example", purpose, spendOlder = true)
        verify(repository).spendOpen(eq(userId) ?: userId, eq(purpose) ?: purpose, any(Instant::class.java) ?: before)
    }
}
