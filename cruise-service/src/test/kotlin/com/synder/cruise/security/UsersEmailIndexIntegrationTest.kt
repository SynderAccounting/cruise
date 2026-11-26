package com.synder.cruise.security

import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/** No two accounts differ in email case alone: the index refuses a second spelling of an address. */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class UsersEmailIndexIntegrationTest {
    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val email = "Index-Case@Acme.example"

    @AfterEach
    fun cleanUp() {
        jdbc.update("DELETE FROM users WHERE lower(email) = lower(?)", email)
    }

    private fun insert(address: String) =
        jdbc.update("INSERT INTO users (id, email, enabled, auth_provider) VALUES (?, ?, true, 'LOCAL')", UUID.randomUUID(), address)

    @Test
    fun `a second account of the same address in another case is refused by the index`() {
        insert(email)

        assertThatThrownBy { insert(email.lowercase()) }
            .isInstanceOf(DuplicateKeyException::class.java)
            .hasMessageContaining("uq_users_email_lower")
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'uq_users_email_lower'", String::class.java))
            .startsWith("CREATE UNIQUE INDEX")
            .contains("lower((email)::text)")
    }
}
