package com.synder.cruise.audit

import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.domain.AuditOutcome
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.audit.service.AuditService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Duration
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

/**
 * The Audit log page's filters over an organization's log, against Postgres: the text a person types (a task's key in a
 * row's details, a part of who or of the action, in any case), only the failures, and the rows since a moment.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class AuditFeedIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var logs: AuditLogRepository

    @Autowired lateinit var auditService: AuditService

    private lateinit var fixture: TenancyFixture

    private val now = Instant.now()

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "auditfeed")
        row("denis@acme.example", "delete task", """{"summary":"ACME-18681 deleted (cascade)","context":{"issueKey":"ACME-18681"}}""")
        row("slava@acme.example", "update phases", """{"summary":"Research → Review","context":{"issueKey":"ACME-1478"}}""")
        row("slava@acme.example", "start phase", null, AuditOutcome.FAILURE)
        row("boss@acme.example", "set-setting", """{"summary":"delivery.github-approve-phases"}""", at = now.minus(Duration.ofDays(3)))
    }

    @AfterEach
    fun tearDown() {
        logs.deleteAll(logs.findAll().filter { it.orgId == fixture.acme.id })
        fixture.close()
    }

    private fun row(
        who: String,
        action: String,
        details: String?,
        outcome: AuditOutcome = AuditOutcome.SUCCESS,
        at: Instant = now,
    ) {
        logs.save(
            AuditLog(
                username = who,
                action = action,
                module = "delivery",
                outcome = outcome,
                details = details,
                timestamp = at,
                orgId = fixture.acme.id,
            ),
        )
    }

    private fun feed(
        q: String? = null,
        outcome: AuditOutcome? = null,
        from: Instant? = null,
    ) = auditService
        .getAuditLogs(
            isManager = true,
            username = null,
            callerUsername = "boss@acme.example",
            module = null,
            action = null,
            page = 0,
            size = 50,
            orgId = fixture.acme.id,
            outcome = outcome,
            from = from,
            q = q,
        ).items
        .map { it.action }

    @Test
    fun `the search finds a task's key in the details, in any case`() {
        assertThat(feed(q = "acme-18681")).containsExactly("delete task")
    }

    @Test
    fun `the search finds a part of who and of the action`() {
        assertThat(feed(q = "SLAVA")).containsExactlyInAnyOrder("update phases", "start phase")
        assertThat(feed(q = "start")).containsExactly("start phase")
    }

    @Test
    fun `a blank search keeps every row`() {
        assertThat(feed(q = "  ")).hasSize(4)
    }

    @Test
    fun `only the failures`() {
        assertThat(feed(outcome = AuditOutcome.FAILURE)).containsExactly("start phase")
    }

    @Test
    fun `only the rows since a moment`() {
        assertThat(feed(from = now.minus(Duration.ofDays(1)))).containsExactlyInAnyOrder("delete task", "update phases", "start phase")
    }
}
