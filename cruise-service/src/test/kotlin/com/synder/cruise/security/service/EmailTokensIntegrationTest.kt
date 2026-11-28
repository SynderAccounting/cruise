package com.synder.cruise.security.service

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.UserEmailTokenRepository
import com.synder.cruise.security.repository.UserRepository
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.quartz.Scheduler
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The mailed links' tokens: a token is kept as its hash only, spent once, closed once it expires,
 * swept a week after it expired, and gone with its account.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class EmailTokensIntegrationTest {
    @Autowired lateinit var tokens: EmailTokens

    @Autowired lateinit var rows: UserEmailTokenRepository

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var scheduler: Scheduler

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val email = "email-tokens@acme.example"

    @AfterEach
    fun cleanUp() {
        users.findAllByEmailInAnyCase(email).forEach(users::delete)
    }

    private fun account(): User = users.save(User(email = email, authProvider = AuthProvider.LOCAL))

    private fun lookup(token: String) = tokens.lookup(token, EmailTokenPurpose.VERIFY_EMAIL)

    @Test
    fun `a token is stored as its hash, opens once, and is closed once spent`() {
        val user = account()

        val issued = tokens.issue(user.id!!, user.email, EmailTokenPurpose.VERIFY_EMAIL)

        val stored = jdbc.queryForList("SELECT token_hash, email, purpose FROM user_email_tokens WHERE user_id = ?", user.id)
        assertThat(stored).hasSize(1)
        assertThat(stored[0]["token_hash"]).isEqualTo(EmailTokens.hashOf(issued.token)).isNotEqualTo(issued.token)
        assertThat(stored[0]["email"]).isEqualTo(email)
        val open = lookup(issued.token) as EmailTokenLookup.Open
        assertThat(tokens.spend(open.token)).isTrue()
        assertThat(tokens.spend(open.token)).describedAs("a second spend of the same token").isFalse()
        assertThat(lookup(issued.token)).isInstanceOf(EmailTokenLookup.Closed::class.java)
    }

    @Test
    fun `an expired token is closed, a token of another purpose or none at all is unknown`() {
        val user = account()
        val issued = tokens.issue(user.id!!, user.email, EmailTokenPurpose.VERIFY_EMAIL)
        val reset = tokens.issue(user.id!!, user.email, EmailTokenPurpose.RESET_PASSWORD)

        jdbc.update("UPDATE user_email_tokens SET expires_at = now() - interval '1 second' WHERE token_hash = ?", EmailTokens.hashOf(issued.token))

        assertThat(lookup(issued.token)).isInstanceOf(EmailTokenLookup.Closed::class.java)
        assertThat(lookup(reset.token)).isEqualTo(EmailTokenLookup.Unknown)
        assertThat(lookup("no-such-token")).isEqualTo(EmailTokenLookup.Unknown)
    }

    @Test
    fun `a new link sent again spends the account's older open ones of its purpose, and no other`() {
        val user = account()
        val first = tokens.issue(user.id!!, user.email, EmailTokenPurpose.VERIFY_EMAIL)
        val reset = tokens.issue(user.id!!, user.email, EmailTokenPurpose.RESET_PASSWORD)

        val again = tokens.issue(user.id!!, user.email, EmailTokenPurpose.VERIFY_EMAIL, spendOlder = true)

        assertThat(lookup(first.token)).isInstanceOf(EmailTokenLookup.Closed::class.java)
        assertThat(lookup(again.token)).isInstanceOf(EmailTokenLookup.Open::class.java)
        assertThat(tokens.lookup(reset.token, EmailTokenPurpose.RESET_PASSWORD)).isInstanceOf(EmailTokenLookup.Open::class.java)
    }

    @Test
    fun `the sweep deletes tokens a week past their expiry, and keeps the rest`() {
        val user = account()
        val old = tokens.issue(user.id!!, user.email, EmailTokenPurpose.RESET_PASSWORD)
        val recent = tokens.issue(user.id!!, user.email, EmailTokenPurpose.RESET_PASSWORD)
        jdbc.update("UPDATE user_email_tokens SET expires_at = now() - interval '8 days' WHERE token_hash = ?", EmailTokens.hashOf(old.token))
        jdbc.update("UPDATE user_email_tokens SET expires_at = now() - interval '6 days' WHERE token_hash = ?", EmailTokens.hashOf(recent.token))

        assertThat(tokens.sweep()).isGreaterThanOrEqualTo(1)

        assertThat(rows.findByTokenHash(EmailTokens.hashOf(old.token)!!)).isNull()
        assertThat(rows.findByTokenHash(EmailTokens.hashOf(recent.token)!!)).isNotNull()
        assertThat(scheduler.checkExists(EmailTokenSweepSchedule.JOB_KEY)).describedAs("the daily sweep is scheduled").isTrue()
    }

    @Test
    fun `an account's tokens go with it, and a token is for one of the two purposes only`() {
        val user = account()
        tokens.issue(user.id!!, user.email, EmailTokenPurpose.VERIFY_EMAIL)
        val insert =
            "INSERT INTO user_email_tokens (user_id, purpose, token_hash, email, expires_at) VALUES (?, 'INVITE', ?, ?, now())"

        assertThatThrownBy { jdbc.update(insert, user.id, "0".repeat(64), email) }.isInstanceOf(DataIntegrityViolationException::class.java)
        users.delete(user)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_email_tokens WHERE user_id = ?", Int::class.java, user.id)).isZero()
        val columns =
            jdbc.queryForList(
                "SELECT column_name, data_type, is_nullable FROM information_schema.columns " +
                    "WHERE table_name = 'users' AND column_name IN ('email_verified_at', 'credentials_changed_at')",
            )
        assertThat(columns).hasSize(2).allSatisfy {
            assertThat(it["data_type"]).isEqualTo("timestamp with time zone")
            assertThat(it["is_nullable"]).isEqualTo("YES")
        }
        val version =
            jdbc.queryForMap(
                "SELECT data_type, is_nullable, column_default FROM information_schema.columns " +
                    "WHERE table_name = 'users' AND column_name = 'credentials_version'",
            )
        assertThat(version["data_type"]).isEqualTo("integer")
        assertThat(version["is_nullable"]).isEqualTo("NO")
        assertThat(version["column_default"] as String).describedAs("a new account's version is random").contains("random()")
        val made = (1..5).map { users.save(User(email = "version-$it-$email", authProvider = AuthProvider.LOCAL)) }
        try {
            val versions = made.map { users.findById(it.id!!).get().credentialsVersion }
            assertThat(versions).allSatisfy { assertThat(it).isBetween(1, 1073741823) }
            assertThat(versions.toSet()).describedAs("five accounts, five versions").hasSize(5)
        } finally {
            made.forEach(users::delete)
        }
    }
}
