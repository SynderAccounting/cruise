package com.synder.cruise.security.jwt

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** A change of credentials ends the tokens made before it: a token stands only at the account's credentials version. */
class CredentialsVersionTest {
    @Test
    fun `a token stands at the account's version, and at no other`() {
        assertThat(CredentialsVersion.stands(0, 0)).isTrue()
        assertThat(CredentialsVersion.stands(3, 3)).isTrue()
        assertThat(CredentialsVersion.stands(2, 3)).describedAs("made before the last change").isFalse()
        assertThat(CredentialsVersion.stands(4, 3)).isFalse()
    }

    /** Every token made before tokens carried a version — the CLI's stored login included — keeps working until its account's first change. */
    @Test
    fun `a token that carries no version counts as version 0`() {
        assertThat(CredentialsVersion.stands(null, 0)).isTrue()
        assertThat(CredentialsVersion.stands(null, 1)).isFalse()
    }
}
