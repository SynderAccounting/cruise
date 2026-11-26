package com.synder.cruise.security

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.dto.LoginRequest
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AuthService
import java.io.File
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * `scripts/first-admin.sql`, the way a new installation gets its first platform administrator: no account can make one,
 * so whoever set the database up runs the script. Here it is run as psql runs it — its two variables put in as quoted
 * literals — on the database the migrations built, and the account it makes signs in through the portal's own sign-in.
 * The script is not the portal's code, so nothing but this test tells when a change of the tables has broken it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class FirstAdminScriptIntegrationTest {
    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var authService: AuthService

    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val tag = UUID.randomUUID().toString().take(8)
    private val admin = "first-admin-$tag@acme.example"

    @AfterEach
    fun forget() {
        jdbc.update("DELETE FROM audit_logs WHERE username = ?", admin)
        users.findAllByEmailInAnyCase(admin).forEach(users::delete)
    }

    @Test
    fun `the script makes a platform administrator who signs in with the password given`() {
        run(admin, PASSWORD)

        val made = users.findByEmail(admin)!!
        assertThat(made.enabled).isTrue()
        assertThat(made.authProvider).isEqualTo(AuthProvider.LOCAL)
        assertThat(made.emailVerifiedAt).describedAs("an administrator's address is a confirmed one").isNotNull()
        assertThat(made.roles.map { it.name }).containsExactlyInAnyOrder(Roles.ADMIN, Roles.USER)
        assertThat(authService.login(LoginRequest(email = admin, password = PASSWORD)).accessToken).isNotBlank()
    }

    @Test
    fun `an address that has an account is refused, and the account keeps the password it has`() {
        run(admin, PASSWORD)

        assertThatThrownBy { run(admin.uppercase(), "another-long-password") }.hasMessageContaining("duplicate key")

        assertThat(users.findAllByEmailInAnyCase(admin)).hasSize(1)
        assertThat(users.findByEmail(admin)!!.roles.map { it.name }).containsExactlyInAnyOrder(Roles.ADMIN, Roles.USER)
        assertThat(authService.login(LoginRequest(email = admin, password = PASSWORD)).accessToken).isNotBlank()
        assertThatThrownBy { authService.login(LoginRequest(email = admin, password = "another-long-password")) }.isInstanceOf(Exception::class.java)
    }

    /** The script as psql runs it with `-v email=… -v password=…`: each variable a quoted literal, the whole sent as one. */
    private fun run(
        email: String,
        password: String,
    ) {
        val script = SCRIPT.readText().replace(":'email'", literal(email)).replace(":'password'", literal(password))
        dataSource.connection.use { connection -> connection.createStatement().use { it.execute(script) } }
    }

    private fun literal(value: String) = "'" + value.replace("'", "''") + "'"

    private companion object {
        const val PASSWORD = "a-long-enough-password"

        /** The tests run in the service's directory; the script sits beside it, with the repository's other scripts. */
        val SCRIPT = File("../scripts/first-admin.sql")
    }
}
