package com.synder.cruise.tenancy

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * Hibernate builds a [TenantSessionGuard] for each session as it opens, so the guard knows the tenant the session opened
 * with: a tenant set inside a transaction is reported, one set before it is not. The application context is
 * TenantIsolationIntegrationTest's.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class TenantSessionGuardIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val transaction by lazy { TransactionTemplate(transactionManager) }

    private val warnings = CopyOnWriteArrayList<String>()
    private val logReport = TenantSessionGuard.warn
    private lateinit var orgId: UUID
    private lateinit var web: Tenant

    @BeforeEach
    fun projectAndObserver() {
        orgId = organizations.save(Organization(slug = "guard-isolation", name = "Guard", status = OrganizationStatus.ACTIVE)).id!!
        val project = projects.save(Project(orgId = orgId, key = "web", name = "Web", storageKey = "guard-isolation-web"))
        web = Tenant(orgId, project.id, project.storageKey)
        TenantSessionGuard.warn = { warnings += it }
    }

    /** Deleting the organization cascades to its project and the project's rows. */
    @AfterEach
    fun cleanUp() {
        TenantSessionGuard.warn = logReport
        organizations.deleteById(orgId)
    }

    /** This class's reports only: the other application contexts of this JVM may report from their own threads meanwhile. */
    private fun reported() = warnings.filter { "TenantSessionGuardIntegrationTest" in it }

    @Test
    fun `a tenant set inside an open session is reported, and the session keeps the tenant it opened with`() {
        TenantContext.run(web) { tasks.save(DeliveryTask(issueKey = "GRD-1")) }

        val seen = transaction.execute { TenantContext.run(web) { tasks.findByIssueKey("GRD-1") } }

        assertThat(seen).describedAs("read as the session's tenant: none").isNull()
        assertThat(reported()).hasSize(1)
        assertThat(reported().single()).contains("ran with project ${web.projectId} set, in a session opened with no tenant")
    }

    @Test
    fun `a tenant set before the session opens is not reported`() {
        TenantContext.run(web) { tasks.save(DeliveryTask(issueKey = "GRD-2")) }

        val seen = TenantContext.run(web) { transaction.execute { tasks.findByIssueKey("GRD-2") } }

        assertThat(seen).isNotNull()
        assertThat(reported()).isEmpty()
    }
}
