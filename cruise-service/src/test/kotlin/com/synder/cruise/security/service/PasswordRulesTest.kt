package com.synder.cruise.security.service

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** A new password: 12 to 64 characters and at most 72 bytes, bcrypt's limit. */
class PasswordRulesTest {
    @Test
    fun `12 to 64 characters`() {
        assertThat(PasswordRules.problemWith("a".repeat(11))).isEqualTo("A password has at least 12 characters")
        assertThat(PasswordRules.problemWith("a".repeat(12))).isNull()
        assertThat(PasswordRules.problemWith("a".repeat(64))).isNull()
        assertThat(PasswordRules.problemWith("a".repeat(65))).isEqualTo("A password has at most 64 characters")
    }

    /** Thirty "é" are 30 characters but 60 bytes; forty are 80 bytes, past what bcrypt reads. */
    @Test
    fun `at most 72 bytes, whatever the characters`() {
        assertThat(PasswordRules.problemWith("é".repeat(30))).isNull()
        assertThat(PasswordRules.problemWith("é".repeat(40))).startsWith("A password has at most 72 bytes")
        assertThatThrownBy { PasswordRules.requireValid("é".repeat(40)) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
