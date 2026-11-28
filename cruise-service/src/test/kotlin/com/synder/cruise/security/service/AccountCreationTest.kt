package com.synder.cruise.security.service

import java.sql.SQLException
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.Test
import org.springframework.dao.DataIntegrityViolationException

/** How an address someone typed is read, and how a save meeting another account of it is told from any other failure. */
class AccountCreationTest {
    @Test
    fun `an address is trimmed and lower-cased`() {
        assertThat(AccountCreation.normalized("  Nia@Acme.Example ")).isEqualTo("nia@acme.example")
    }

    @Test
    fun `a save meeting an account of the same address is told from any other broken constraint`() {
        assertThat(AccountCreation.isAddressTaken(violation("uq_users_email_lower"))).isTrue()
        assertThat(AccountCreation.isAddressTaken(violation("users_email_key"))).isTrue()
        assertThat(AccountCreation.isAddressTaken(violation("users_first_name_check"))).isFalse()
        assertThat(AccountCreation.isAddressTaken(DataIntegrityViolationException("no cause"))).isFalse()
    }

    private fun violation(constraint: String) =
        DataIntegrityViolationException("could not execute statement", ConstraintViolationException("duplicate", SQLException("23505"), constraint))
}
