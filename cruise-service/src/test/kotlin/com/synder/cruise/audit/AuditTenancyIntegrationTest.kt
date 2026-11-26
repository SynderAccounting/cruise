package com.synder.cruise.audit

import com.synder.cruise.audit.domain.AuditLog
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.audit.service.AuditService
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class AuditTenancyIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var logs: AuditLogRepository

    @Autowired lateinit var auditService: AuditService

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "audit")
    }

    @AfterEach
    fun tearDown() {
        logs.deleteAll(logs.findAll().filter { it.action == "audit-tenancy-test" })
        fixture.close()
    }

    @Test
    fun `a manager reads their organization's log, not another's`() {
        logs.save(
            AuditLog(
                username = "dev@acme.example",
                action = "audit-tenancy-test",
                module = "delivery",
                orgId = fixture.acme.id,
                projectId = fixture.acmeWeb.projectId,
            ),
        )
        logs.save(AuditLog(username = "dev@globex.example", action = "audit-tenancy-test", module = "delivery", orgId = fixture.globex.id))

        val acme =
            auditService.getAuditLogs(
                isManager = true,
                username = null,
                callerUsername = "boss@acme.example",
                module = null,
                action = "audit-tenancy-test",
                page = 0,
                size = 50,
                orgId = fixture.acme.id,
            )

        assertThat(acme.items.map { it.username }).containsExactly("dev@acme.example")
    }

    /**
     * A row with a NULL `org_id` is not made here: every audit row belongs to an organization
     * (TenancyMigrationIntegrationTest checks that none is left without one). What can be checked is the query semantics
     * the rows rely on: a row of the seed organization shows up for the seed organization's manager and nowhere else.
     */
    @Test
    fun `a manager of the seed organization sees the seed organization's rows, a Globex manager sees none of them`() {
        logs.save(AuditLog(username = "legacy@seed.example", action = "audit-tenancy-test", module = "delivery", orgId = SeedTenancy.ORG_ID))

        val seed =
            auditService.getAuditLogs(
                isManager = true,
                username = null,
                callerUsername = "boss@seed.example",
                module = null,
                action = "audit-tenancy-test",
                page = 0,
                size = 50,
                orgId = SeedTenancy.ORG_ID,
            )
        val globex =
            auditService.getAuditLogs(
                isManager = true,
                username = null,
                callerUsername = "boss@globex.example",
                module = null,
                action = "audit-tenancy-test",
                page = 0,
                size = 50,
                orgId = fixture.globex.id,
            )

        assertThat(seed.items.map { it.username }).contains("legacy@seed.example")
        assertThat(globex.items).isEmpty()
    }
}
