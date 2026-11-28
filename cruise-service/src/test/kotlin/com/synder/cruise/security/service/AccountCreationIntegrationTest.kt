package com.synder.cruise.security.service

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.test.context.ActiveProfiles

/**
 * The constraints [AccountCreation.isAddressTaken] knows are the database's own: an account saved over another of its
 * address — as stored, or in another case — breaks one of them, and is told apart as the address's, as the sign-up form
 * relies on when two sign-ups of one address meet.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class AccountCreationIntegrationTest {
    @Autowired lateinit var users: UserRepository

    private val email = "race-twin@acme.example"

    @AfterEach
    fun cleanUp() {
        users.findAllByEmailInAnyCase(email).forEach(users::delete)
    }

    @Test
    fun `an account saved over another of its address, in the same case or another, is the address's violation`() {
        users.save(User(email = email, authProvider = AuthProvider.LOCAL))

        for (twin in listOf(email, email.uppercase())) {
            val violation =
                catchThrowableOfType(DataIntegrityViolationException::class.java) {
                    users.saveAndFlush(User(email = twin, authProvider = AuthProvider.LOCAL))
                }
            assertThat(violation).describedAs(twin).isNotNull()
            assertThat(AccountCreation.isAddressTaken(violation)).describedAs(twin).isTrue()
        }
        assertThat(users.findAllByEmailInAnyCase(email)).hasSize(1)
    }
}
