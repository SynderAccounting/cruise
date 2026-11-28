package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LogArchiveReason
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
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

@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class TaskLogTenancyIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var taskLog: TaskLog

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "tasklog")
    }

    @AfterEach
    fun tearDown() = fixture.close()

    private fun task(key: String) = DeliveryTask(issueKey = key, summary = "s", phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.RUNNING)

    @Test
    fun `a replaced log is archived in its task's project`() {
        val task = TenantContext.run(fixture.acmeApi) { tasks.save(task("TLT-1")) }

        TenantContext.run(fixture.acmeApi) {
            taskLog.append(task.id!!, "first run\n")
            taskLog.replace(task, null, LogArchiveReason.PHASE_STARTED)
        }

        assertThat(jdbc.queryForObject("SELECT project_id FROM delivery_task_log_archive WHERE task_id = ?", UUID::class.java, task.id))
            .isEqualTo(fixture.acmeApi.projectId)
    }

    @Test
    fun `another project cannot read a task's log by its id`() {
        val id = TenantContext.run(fixture.acmeWeb) { tasks.save(task("TLT-2")).id!!.also { taskLog.append(it, "secret\n") } }

        assertThat(TenantContext.run(fixture.globexWeb) { taskLog.since(id) }).isNull()
        assertThat(TenantContext.run(fixture.acmeWeb) { taskLog.since(id)?.text }).isEqualTo("secret\n")
    }
}
