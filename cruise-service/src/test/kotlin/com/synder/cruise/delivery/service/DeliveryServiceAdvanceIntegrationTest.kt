package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.tenancy.AsSeedProject
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import java.sql.Connection
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean

/**
 * An approval into REVIEW against the real database, while the review hand-off waits for a Jira that is slow to answer.
 *
 * The approval used to be one transaction whose first statement — the log wipe — took the task's row lock, held through
 * the hand-off's Jira transition and GitHub requests: every other writer of the task waited for them, a Stop included.
 * The move is a short transaction of its own now, and the hand-off writes only what it changed once Jira has answered.
 * Every "meanwhile" here is another connection or thread writing while Jira is still being waited for.
 *
 * Quartz is off: no scheduled pass may write the task alongside the ones under test.
 */
@ExtendWith(AsSeedProject::class)
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class DeliveryServiceAdvanceIntegrationTest {
    @Autowired lateinit var deliveryService: DeliveryService

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var targets: DeliveryRepoTargetRepository

    @Autowired lateinit var dataSource: DataSource

    @MockitoBean lateinit var jiraClient: JiraClient

    @MockitoBean lateinit var gitHubClient: GitHubClient

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val pool = Executors.newFixedThreadPool(2)

    /** Counted down once the hand-off is inside its Jira transition. */
    private val inJira = CountDownLatch(1)

    /** Jira answers once this is counted down. */
    private val jiraAnswers = CountDownLatch(1)

    @BeforeEach
    fun slowJira() {
        doAnswer {
            inJira.countDown()
            jiraAnswers.await(60, TimeUnit.SECONDS)
            null
        }.`when`(jiraClient).transitionToStatus(anyString(), anyString())
    }

    @AfterEach
    fun cleanUp() {
        jiraAnswers.countDown()
        pool.shutdownNow()
        jdbc.update("DELETE FROM delivery_tasks WHERE issue_key LIKE 'ADV-%'")
    }

    /** A task whose IMPLEMENT is done and waiting for approval, with a pull request to hand to review. */
    private fun implementDone(key: String): UUID {
        val id =
            tasks
                .save(
                    DeliveryTask(
                        issueKey = key,
                        summary = "s",
                        phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                        phase = DeliveryPhase.IMPLEMENT,
                        phaseStatus = PhaseStatus.WAITING_APPROVAL,
                    ),
                ).id!!
        targets.save(DeliveryRepoTarget(taskId = id, repo = "core", branch = "$key-AI", prUrl = "https://github.com/acme-org/core/pull/5"))
        return id
    }

    private fun row(id: UUID): Map<String, Any?> =
        jdbc.queryForMap("SELECT phase, phase_status, autopilot, jira_status, log_output FROM delivery_tasks WHERE id = ?", id)

    /** [block] on a connection of its own, in a transaction that gives up on a row lock after three seconds. */
    private fun <T> withLockTimeout(block: (Connection) -> T): T =
        dataSource.connection.use { c ->
            c.autoCommit = false
            c.createStatement().use { it.execute("SET LOCAL lock_timeout = '3s'") }
            val result = block(c)
            c.commit()
            result
        }

    @Test
    fun `a writer of the task is not held up while the review hand-off waits for Jira, and keeps what it wrote`() {
        val id = implementDone("ADV-1")
        val approval = pool.submit(asSeed { deliveryService.advancePhase(id) })
        assertThat(inJira.await(30, TimeUnit.SECONDS)).describedAs("the hand-off reached Jira").isTrue()

        val written =
            withLockTimeout { c ->
                c.prepareStatement("UPDATE delivery_tasks SET autopilot = true WHERE id = ?").use {
                    it.setObject(1, id)
                    it.executeUpdate()
                }
            }
        jiraAnswers.countDown()
        val response = approval.get(30, TimeUnit.SECONDS)

        assertThat(written).isEqualTo(1)
        assertThat(response.phase).isEqualTo(DeliveryPhase.REVIEW)
        val row = row(id)
        assertThat(row["phase"]).isEqualTo("REVIEW")
        assertThat(row["autopilot"]).describedAs("the hand-off's own write leaves the other writer's alone").isEqualTo(true)
        assertThat(row["jira_status"]).isEqualTo("Ready for Review")
    }

    @Test
    fun `a Stop during the review hand-off is made at once, and neither the hand-off nor Approve and Run Next undoes it`() {
        val id = implementDone("ADV-2")
        val approval = pool.submit(asSeed { deliveryService.advancePhase(id, autoStart = true) })
        assertThat(inJira.await(30, TimeUnit.SECONDS)).isTrue()

        val stopped = pool.submit(asSeed { deliveryService.stopPhase(id) }).get(10, TimeUnit.SECONDS)
        jiraAnswers.countDown()
        val response = approval.get(30, TimeUnit.SECONDS)

        assertThat(stopped.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(response.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        val row = row(id)
        assertThat(row["phase"]).isEqualTo("REVIEW")
        assertThat(row["phase_status"]).describedAs("the Stop stands").isEqualTo("FAILED")
        assertThat(row["jira_status"]).describedAs("what the hand-off did is written all the same").isEqualTo("Ready for Review")
        assertThat(row["log_output"] as String)
            .contains("--- STOPPED ---", "--- REVIEW was not started: ADV-2 is FAILED now, not PENDING ---")
            .doesNotContain("--- preparing:")
    }

    /** [work] for the pool, as the seed project the test runs as: a thread of the pool carries no tenant of its own. */
    private fun <T> asSeed(work: () -> T): Callable<T> = Callable { TenantContext.run(TestTenancy.SEED, work) }
}
