package com.synder.cruise.tenancy

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * Two projects of Acme and one of Globex: what Hibernate's tenant filter lets each of them, nobody
 * and the platform read and write, and what the schema itself holds: a task's key is unique within its project
 * only, and a task's child names the task's project.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class TenantIsolationIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var tenancy: Tenancy

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val orgIds = mutableListOf<UUID>()
    private lateinit var acmeWeb: Tenant
    private lateinit var acmeApi: Tenant
    private lateinit var globex: Tenant

    @BeforeEach
    fun projects() {
        val acme = organizations.save(Organization(slug = "acme-isolation", name = "Acme", status = OrganizationStatus.ACTIVE))
        val other = organizations.save(Organization(slug = "globex-isolation", name = "Globex", status = OrganizationStatus.ACTIVE))
        orgIds += listOf(acme.id!!, other.id!!)
        acmeWeb = tenantOf(projects.save(Project(orgId = acme.id!!, key = "web", name = "Web", storageKey = "acme-isolation-web")))
        acmeApi = tenantOf(projects.save(Project(orgId = acme.id!!, key = "api", name = "API", storageKey = "acme-isolation-api")))
        globex = tenantOf(projects.save(Project(orgId = other.id!!, key = "web", name = "Web", storageKey = "globex-isolation-web")))
    }

    /** Deleting the organizations cascades to their projects and every row of theirs. */
    @AfterEach
    fun cleanUp() {
        orgIds.forEach(organizations::deleteById)
        orgIds.clear()
    }

    private fun tenantOf(project: Project) = Tenant(project.orgId, project.id, project.storageKey)

    private fun task(key: String) = DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.RUNNING)

    @Test
    fun `a project sees its own tasks and nobody else's`() {
        TenantContext.run(acmeWeb) { tasks.save(task("ISO-1")) }
        TenantContext.run(globex) { tasks.save(task("ISO-2")) }

        assertThat(TenantContext.run(acmeWeb) { tasks.findAll().map { it.issueKey } }).containsExactly("ISO-1")
        assertThat(TenantContext.run(acmeApi) { tasks.findAll() }).isEmpty()
        assertThat(TenantContext.run(globex) { tasks.findByIssueKey("ISO-1") }).isNull()
    }

    @Test
    fun `a row is written into the project that writes it`() {
        val id = TenantContext.run(acmeApi) { tasks.save(task("ISO-3")).id!! }

        assertThat(jdbc.queryForObject("SELECT project_id FROM delivery_tasks WHERE id = ?", UUID::class.java, id)).isEqualTo(acmeApi.projectId)
    }

    @Test
    fun `another project's row cannot be loaded by its id`() {
        val id = TenantContext.run(acmeWeb) { tasks.save(task("ISO-4")).id!! }

        assertThat(TenantContext.run(globex) { tasks.findById(id) }).isEmpty()
        assertThat(TenantContext.run(globex) { tasks.existsById(id) }).isFalse()
        assertThat(TenantContext.run(acmeWeb) { tasks.findById(id) }).isPresent()
    }

    @Test
    fun `with no tenant set nothing is read and nothing can be written`() {
        TenantContext.run(acmeWeb) { tasks.save(task("ISO-5")) }

        assertThat(tasks.findByIssueKey("ISO-5")).isNull()
        assertThatThrownBy { tasks.save(task("ISO-6")) }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `the platform reads across projects`() {
        TenantContext.run(acmeWeb) { tasks.save(task("ISO-7")) }
        TenantContext.run(globex) { tasks.save(task("ISO-8")) }

        assertThat(tenancy.asPlatform { tasks.findAll().map { it.issueKey } }).contains("ISO-7", "ISO-8")
    }

    @Test
    fun `two projects may each have a task with the same key`() {
        TenantContext.run(acmeWeb) { tasks.save(task("SAME-1")) }
        TenantContext.run(globex) { tasks.save(task("SAME-1")) }

        assertThat(tenancy.asPlatform { tasks.findAll().count { it.issueKey == "SAME-1" } }).isEqualTo(2)
    }

    /** Native SQL is not filtered: the composite key is what stops a child from naming another project than its task's. */
    @Test
    fun `a task's child names the task's project and no other`() {
        val id = TenantContext.run(acmeWeb) { tasks.save(task("ISO-9")).id!! }
        val timing = "INSERT INTO delivery_phase_timings (project_id, task_id, phase) VALUES (?, ?, 'REVIEW')"

        assertThatThrownBy { jdbc.update(timing, globex.projectId, id) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(jdbc.update(timing, acmeWeb.projectId, id)).isEqualTo(1)
    }
}
