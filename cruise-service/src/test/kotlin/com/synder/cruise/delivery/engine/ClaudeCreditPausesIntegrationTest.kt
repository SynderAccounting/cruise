package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.ClaudePauseKind
import com.synder.cruise.delivery.repository.ClaudeCreditPauseRepository
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * The pauses of Claude subscriptions: a pause is of a token — every project that signs in with it is
 * paused, a project with a token of its own is not — recorded once however many runs find the credit gone, and ended by a
 * resume. Acme signs in with its organization's token, and Acme's api with its own ([TenancyFixture]).
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ClaudeCreditPausesIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var pauses: ClaudeCreditPauses

    @Autowired lateinit var repository: ClaudeCreditPauseRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var transactions: PlatformTransactionManager

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private lateinit var fixture: TenancyFixture
    private val orgToken = "sk-ant-oat01-acme-org-token-4f2c"
    private val apiToken = "sk-ant-oat01-acme-api-token-ab12"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "credit-pauses")
        token(fixture.acmeWeb.orgId, null, orgToken)
        token(fixture.acmeApi.orgId, fixture.acmeApi.projectId, apiToken)
    }

    @AfterEach
    fun tearDown() = fixture.close()

    @Test
    fun `a run out of credit pauses every project on that token, once, and not a project with a token of its own`() {
        val task = UUID.randomUUID()

        val first = pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "Credit balance is too low", task)
        val second = pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "again", null)

        assertThat(second.id).isEqualTo(first.id)
        assertThat(repository.findAll().filter { it.orgId == fixture.acme.id }).hasSize(1)
        assertThat(first.projectId).describedAs("the organization's token").isNull()
        assertThat(first.reason).isEqualTo("Credit balance is too low")
        assertThat(first.detectedTaskId).isEqualTo(task)
        assertThat(pauses.openFor(fixture.acmeWeb)?.id).isEqualTo(first.id)
        assertThat(pauses.openFor(fixture.acmeApi)).describedAs("api signs in with its own token").isNull()
        assertThat(pauses.openFor(fixture.globexWeb)).describedAs("another organization").isNull()
    }

    @Test
    fun `a project's own token is paused as that project's, and its organization's runs on`() {
        val pause = pauses.record(fixture.acmeApi, ClaudeSubscription.fingerprintOf(apiToken), "You've hit your weekly limit", null)

        assertThat(pause.projectId).isEqualTo(fixture.acmeApi.projectId)
        assertThat(pauses.openFor(fixture.acmeApi)?.id).isEqualTo(pause.id)
        assertThat(pauses.openFor(fixture.acmeWeb)).isNull()
    }

    /** The schema takes a refused token's pause: it holds every project on the token, with no moment to end by itself. */
    @Test
    fun `a refused token pauses every project on it until a manager acts`() {
        val reason = "Failed to authenticate. API Error: 401 Invalid bearer token"

        val pause = pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), reason, null, kind = ClaudePauseKind.INVALID_TOKEN)

        assertThat(repository.findById(pause.id!!).orElseThrow().kind).isEqualTo(ClaudePauseKind.INVALID_TOKEN)
        assertThat(pause.resumeAt).describedAs("only a manager ends it").isNull()
        assertThat(pause.reason).isEqualTo(reason)
        assertThat(pauses.openFor(fixture.acmeWeb)?.id).isEqualTo(pause.id)
        assertThat(pauses.openFor(fixture.acmeApi)).describedAs("api signs in with its own token").isNull()
    }

    @Test
    fun `a resume ends the pause, says who, and keeps it as history`() {
        val fingerprint = ClaudeSubscription.fingerprintOf(orgToken)
        val pause = pauses.record(fixture.acmeWeb, fingerprint, "Credit balance is too low", null)

        assertThat(pauses.resume(fixture.acme.id!!, fingerprint, null)).isTrue()
        assertThat(pauses.resume(fixture.acme.id!!, fingerprint, null)).describedAs("nothing open any more").isFalse()

        val ended = repository.findById(pause.id!!).orElseThrow()
        assertThat(ended.resumedAt).isNotNull()
        assertThat(pauses.openFor(fixture.acmeWeb)).isNull()
        val next = pauses.record(fixture.acmeWeb, fingerprint, "out again", null)
        assertThat(next.id).describedAs("a new pause, the old one kept").isNotEqualTo(pause.id)
        assertThat(repository.findAll().count { it.orgId == fixture.acme.id }).isEqualTo(2)
    }

    @Test
    fun `a long reason is cut to the column`() {
        val pause = pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "x".repeat(900), null)

        assertThat(pause.reason).hasSize(ClaudeCreditPauses.REASON_LENGTH)
    }

    /** Auto-resume: the CLI gave no time its limit resets, so the pause ends the server's 60 minutes after it began. */
    @Test
    fun `a pause with no reset time from the CLI ends by itself 60 minutes after it began`() {
        val before = Instant.now()
        val pause = pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "Credit balance is too low", null)
        val after = Instant.now()

        assertThat(repository.findById(pause.id!!).orElseThrow().resumeAt)
            .isBetween(before.plus(Duration.ofMinutes(60)).truncatedTo(ChronoUnit.MILLIS), after.plus(Duration.ofMinutes(60)))
    }

    /** Auto-resume: the classic "usage limit reached|<epoch seconds>" says when the limit resets, and the pause ends then. */
    @Test
    fun `a reset time the CLI gives in epoch seconds is when the pause ends`() {
        val reset = Instant.now().plus(Duration.ofHours(4)).truncatedTo(ChronoUnit.SECONDS)

        val pause =
            pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "Claude AI usage limit reached|${reset.epochSecond}", null)

        assertThat(repository.findById(pause.id!!).orElseThrow().resumeAt).isEqualTo(reset)
    }

    /** Auto-resume set to 0 minutes: a pause — even one the CLI gave a reset time — lasts until a manager resumes it. */
    @Test
    fun `with 0 minutes a pause lasts until a manager resumes it`() {
        val fingerprint = ClaudeSubscription.fingerprintOf(orgToken)
        val pause =
            withRetryMinutes("0") {
                pauses.record(fixture.acmeWeb, fingerprint, "Claude AI usage limit reached|${Instant.now().plusSeconds(60).epochSecond}", null)
            }

        assertThat(repository.findById(pause.id!!).orElseThrow().resumeAt).isNull()
        assertThat(pauses.openFor(fixture.acmeWeb)?.id).isEqualTo(pause.id)
        assertThat(pauses.resume(fixture.acme.id!!, fingerprint, null)).isTrue()
    }

    /**
     * Auto-resume: past its moment a pause holds nothing, and the first check marks it ended by itself — resumed at that
     * moment, by nobody; a manager's resume then finds nothing open, and the token's next run out of credit records a new
     * pause beside it: the open-pause index counts only the pauses not marked ended.
     */
    @Test
    fun `a pause past its moment holds nothing, is marked ended by itself, and the next one is recorded beside it`() {
        val fingerprint = ClaudeSubscription.fingerprintOf(orgToken)
        val pause = pauses.record(fixture.acmeWeb, fingerprint, "Credit balance is too low", null)
        passed(pause.id!!)

        assertThat(pauses.openFor(fixture.acmeWeb)).isNull()
        val ended = repository.findById(pause.id!!).orElseThrow()
        assertThat(ended.resumedAt).isNotNull().isEqualTo(ended.resumeAt)
        assertThat(ended.resumedBy).isNull()
        assertThat(pauses.resume(fixture.acme.id!!, fingerprint, null)).describedAs("nothing open to resume").isFalse()

        val next = pauses.record(fixture.acmeWeb, fingerprint, "Credit balance is too low", null)

        assertThat(next.id).isNotEqualTo(pause.id)
        assertThat(pauses.openFor(fixture.acmeWeb)?.id).isEqualTo(next.id)
    }

    /** Auto-resume: a pause past its moment that nothing checked since still holds the index's place; the next record ends it first. */
    @Test
    fun `the next run out of credit ends a pause past its moment that nothing checked, and records its own`() {
        val fingerprint = ClaudeSubscription.fingerprintOf(orgToken)
        val pause = pauses.record(fixture.acmeWeb, fingerprint, "Credit balance is too low", null)
        passed(pause.id!!)

        val next = pauses.record(fixture.acmeWeb, fingerprint, "You've hit your session limit", null)

        assertThat(next.id).isNotEqualTo(pause.id)
        assertThat(repository.findById(pause.id!!).orElseThrow().resumedAt).isNotNull()
        assertThat(repository.findAll().filter { it.orgId == fixture.acme.id && it.resumedAt == null }.map { it.id }).containsExactly(next.id)
    }

    /**
     * A reader in a read-only transaction — the settings pages read pauses in one — sees a pause past its moment as over and
     * is not broken by it: the mark waits for the next check outside one.
     */
    @Test
    fun `a read-only reader sees a pause past its moment as over, and the next check marks it ended`() {
        val pause = pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "Credit balance is too low", null)
        passed(pause.id!!)

        val read = TransactionTemplate(transactions).apply { isReadOnly = true }.execute { pauses.openFor(fixture.acmeWeb) }

        assertThat(read).isNull()
        assertThat(repository.findById(pause.id!!).orElseThrow().resumedAt).describedAs("not written in a read-only transaction").isNull()
        assertThat(pauses.openFor(fixture.acmeWeb)).isNull()
        assertThat(repository.findById(pause.id!!).orElseThrow().resumedAt).isNotNull()
    }

    /**
     * Backoff: A pause that lasted its 60 minutes and ended by itself a minute ago, then the limit is
     * found again — it had not reset — so the next pause lasts twice as long.
     */
    @Test
    fun `the limit found again just after a pause ended by itself pauses twice as long`() {
        val fingerprint = ClaudeSubscription.fingerprintOf(orgToken)
        val first = pauses.record(fixture.acmeWeb, fingerprint, "You've hit your session limit", null)
        jdbc.update(
            "UPDATE claude_credit_pauses SET paused_at = now() - interval '61 minutes', resume_at = now() - interval '1 minute' WHERE id = ?",
            first.id,
        )

        val before = Instant.now()
        val next = pauses.record(fixture.acmeWeb, fingerprint, "You've hit your session limit", null)
        val after = Instant.now()

        assertThat(repository.findById(first.id!!).orElseThrow().endedByItself()).isTrue()
        assertThat(repository.findById(next.id!!).orElseThrow().resumeAt)
            .isBetween(before.plus(Duration.ofMinutes(120)).truncatedTo(ChronoUnit.MILLIS), after.plus(Duration.ofMinutes(120)))
    }

    /**
     * Claude API key: a key's rate limit found again just after its pause ended by itself pauses twice as long, as a
     * credit pause does — and backs off from the key's last pause of its own kind only: a rate limit's pause never doubles
     * the key's next credit pause.
     */
    @Test
    fun `an API key's rate limit backs off from its own last pause, and a credit pause is not doubled by it`() {
        val fingerprint = ClaudeSubscription.fingerprintOf("sk-ant-api03-acme-backoff")
        val first = pauses.record(fixture.acmeWeb, fingerprint, "Request rejected (429)", null, kind = ClaudePauseKind.RATE_LIMIT)
        jdbc.update(
            "UPDATE claude_credit_pauses SET paused_at = now() - interval '61 minutes', resume_at = now() - interval '1 minute' WHERE id = ?",
            first.id,
        )

        val before = Instant.now()
        val again = pauses.record(fixture.acmeWeb, fingerprint, "Request rejected (429)", null, kind = ClaudePauseKind.RATE_LIMIT)
        val after = Instant.now()

        assertThat(again.kind).isEqualTo(ClaudePauseKind.RATE_LIMIT)
        assertThat(repository.findById(again.id!!).orElseThrow().resumeAt)
            .isBetween(before.plus(Duration.ofMinutes(120)).truncatedTo(ChronoUnit.MILLIS), after.plus(Duration.ofMinutes(120)))

        jdbc.update(
            "UPDATE claude_credit_pauses SET paused_at = now() - interval '121 minutes', resume_at = now() - interval '1 minute' WHERE id = ?",
            again.id,
        )
        val creditBefore = Instant.now()
        val credit = pauses.record(fixture.acmeWeb, fingerprint, "Credit balance is too low", null, kind = ClaudePauseKind.CREDIT)
        val creditAfter = Instant.now()

        assertThat(repository.findById(credit.id!!).orElseThrow().resumeAt)
            .describedAs("the retry minutes: no credit pause before it")
            .isBetween(creditBefore.plus(Duration.ofMinutes(60)).truncatedTo(ChronoUnit.MILLIS), creditAfter.plus(Duration.ofMinutes(60)))
    }

    /**
     * A pause past its moment is marked ended in a transaction of its own — a caller's transaction that
     * rolls back does not take the mark with it, and a failure of the mark could never have marked the caller's for rollback.
     */
    @Test
    fun `a pause ended by itself inside a caller's transaction stays ended when that transaction rolls back`() {
        val pause = pauses.record(fixture.acmeWeb, ClaudeSubscription.fingerprintOf(orgToken), "Credit balance is too low", null)
        passed(pause.id!!)

        TransactionTemplate(transactions).execute { status ->
            assertThat(pauses.openFor(fixture.acmeWeb)).isNull()
            status.setRollbackOnly()
        }

        assertThat(repository.findById(pause.id!!).orElseThrow().resumedAt).isNotNull()
    }

    /** Moves pause [id]'s moment to end by itself a minute into the past, as if its limit had reset since. */
    private fun passed(id: UUID) {
        jdbc.update("UPDATE claude_credit_pauses SET resume_at = now() - interval '1 minute' WHERE id = ?", id)
    }

    /** Runs [block] with the server's retry minutes at [minutes], then puts the seeded value back. */
    private fun <T> withRetryMinutes(
        minutes: String,
        block: () -> T,
    ): T {
        val row = "UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL"
        val seeded =
            jdbc.queryForObject(
                "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
                String::class.java,
                DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES,
            )
        jdbc.update(row, minutes, DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES)
        resolver.evict()
        try {
            return block()
        } finally {
            jdbc.update(row, seeded, DeliverySettingKeys.CLAUDE_PAUSE_RETRY_MINUTES)
            resolver.evict()
        }
    }

    /** A token row for [orgId], or its project [projectId], stored as plain text — what the subscription reads. */
    private fun token(
        orgId: UUID,
        projectId: UUID?,
        value: String,
    ) {
        settings.save(
            SettingsEntry(
                key = IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN,
                value = value,
                category = SettingsCategory.INTEGRATION_TOKEN,
                encrypted = false,
                orgId = orgId,
                projectId = projectId,
            ),
        )
    }
}
