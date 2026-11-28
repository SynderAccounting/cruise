package com.synder.cruise.delivery.snapshot

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.delivery.snapshot.service.TaskSettingsSnapshotsService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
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
 * An external run's snapshot version: stamped when the run is queued — version 1 written first for a task that
 * has none — and kept by the copy an expired lease is requeued as. Shares SettingsLevelsIntegrationTest's context.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ExternalRunsSnapshotIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @Autowired lateinit var taskSettingsSnapshotsService: TaskSettingsSnapshotsService

    private lateinit var fixture: TenancyFixture
    private val web get() = fixture.acmeWeb

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "external-snapshot")
    }

    @AfterEach
    fun tearDown() {
        fixture.close()
    }

    @Test
    fun `a queued run carries its task's snapshot version, written first for a task that had none`() {
        val task = task("ES-1")

        val queued =
            TenantContext.run(web) {
                externalAgentDispatchService.dispatchReviewRound(
                    task,
                    "core",
                    "ES-1-AI-refunds",
                    AgentFeedback(source = FeedbackSource.PR_COMMENTS),
                    null,
                )
            }

        assertThat(queued.settingsVersion).isEqualTo(1)
        assertThat(TenantContext.run(web) { taskSettingsSnapshotsService.current(task.id!!) }!!.reason).isEqualTo(SnapshotReason.START)
    }

    @Test
    fun `the copy an expired lease is requeued as keeps the run's snapshot version`() {
        val task = task("ES-2")
        val dead =
            TenantContext.run(web) {
                executions.save(
                    PhaseExecution(
                        taskId = task.id,
                        kind = ExecutionKind.REVIEW_REWORK,
                        issueKey = "ES-2",
                        repo = "core",
                        phaseKey = "REVIEW",
                        workerId = EXTERNAL_WORKER_ID,
                        state = ExecutionState.CLAIMED,
                        claimToken = "token",
                        leaseExpiresAt = Instant.now().minusSeconds(60),
                        settingsVersion = 2,
                    ),
                )
            }

        TenantContext.run(web) { externalAgentDispatchService.sweepExpiredLeases() }

        val requeued =
            TenantContext.run(web) { executions.findByTaskIdOrderByCreatedAtDesc(task.id!!) }.single { it.id != dead.id }
        assertThat(requeued.state).isEqualTo(ExecutionState.PENDING)
        assertThat(requeued.attempt).isEqualTo(2)
        assertThat(requeued.settingsVersion).isEqualTo(2)
    }

    private fun task(issueKey: String): DeliveryTask =
        TenantContext.run(web) {
            tasks.save(DeliveryTask(issueKey = issueKey, summary = "Refunds", phases = "IMPLEMENT,REVIEW", phase = DeliveryPhase.REVIEW))
        }
}
