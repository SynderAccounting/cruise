package com.synder.cruise.tenancy

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.jobs.QueueJob
import com.synder.cruise.delivery.config.jobs.QueueTurns
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.DeliveryQueueService
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.DeliveryTaskWriter
import com.synder.cruise.delivery.service.SlotReservation
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.quartz.JobExecutionContext
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles

/**
 * Session limits: Acme has five tasks queued across its two projects and a limit
 * of one session of its own; Globex has one task queued. Globex's task starts on the first pass, not after Acme's five:
 * the queue job goes organization by organization, and a project whose organization is at its own limit starts none of its
 * tasks that would run here, silently, while the server still has a slot — but a sixth of Acme's, whose phase goes to an
 * external agent, takes no slot here and starts.
 *
 * The queue, its job, the session slots and the organizations' limits are the portal's own, on the database; only the
 * start is stood in for — a local one takes the task's slot as an accepted start does ([AgentSessionManager.reserveSlot]),
 * an external one none, and either takes the task out of the queue — so no session runs. The live projects are the
 * fixture's three. The context is the tests' usual one, so no new one starts.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class FairQueueIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var sessions: AgentSessionManager

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var taskLog: TaskLog

    @Autowired lateinit var taskWriter: DeliveryTaskWriter

    private lateinit var fixture: TenancyFixture

    /** The tasks started, by issue key, in the order they started. */
    private val started = mutableListOf<String>()

    /** The slot each task started here took, by issue key. */
    private val slots = HashMap<String, SlotReservation>()

    /** The tasks whose phase goes to an external agent: a start of one takes no slot here. */
    private val external = setOf("ACM-6")

    private val keys = ConcurrentHashMap<UUID, String>()

    private lateinit var job: QueueJob

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "fair-queue")
        organizations.save(fixture.acme.apply { sessionLimit = 1 })
        queue(fixture.acmeWeb, "ACM-1", "ACM-2", "ACM-3")
        queue(fixture.acmeApi, "ACM-4", "ACM-5", "ACM-6")
        queue(fixture.globexWeb, "GLX-1")
        val delivery = mock(DeliveryService::class.java)
        doAnswer {
            val id = it.getArgument<UUID>(0)
            val key = keys.getValue(id)
            if (key !in external) slots[key] = sessions.reserveSlot(id)
            started += key
            taskWriter.update(id) { task ->
                task.queued = false
                task.queuedAt = null
            }
            null
        }.`when`(delivery).startPhase(ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0))
        doAnswer { it.getArgument<DeliveryTask>(0).issueKey !in external }
            .`when`(delivery)
            .runsHere(ArgumentMatchers.any(DeliveryTask::class.java) ?: DeliveryTask(issueKey = "none"))
        val queue = DeliveryQueueService(tasks, delivery, sessions, resolver, taskLog, taskWriter)
        val live = listOf(fixture.acmeWeb, fixture.acmeApi, fixture.globexWeb)
        job = QueueJob(queue, Tenancy({ live }, { null }), QueueTurns())
    }

    @AfterEach
    fun tearDown() {
        slots.values.forEach(sessions::releaseSlot)
        fixture.close()
    }

    @Test
    fun `another organization's task starts on the next pass while one at its own limit waits, silently`() {
        assertThat(sessions.sessionLimit()).describedAs("the server's limit this scenario is about").isEqualTo(2)
        assertThat(sessions.getActiveSessionCount()).isZero()

        pass()

        // Acme's web, Globex's web, then Acme's api: Acme's second project no longer takes the server's last slot.
        assertThat(started).containsExactly("ACM-1", "GLX-1")

        // Globex's task ends: the server has a slot again, and Acme still holds its one — so of Acme's only the task
        // bound for an external agent starts.
        sessions.releaseSlot(slots.getValue("GLX-1"))
        pass()

        assertThat(started).describedAs("Acme is at its own limit").containsExactly("ACM-1", "GLX-1", "ACM-6")
        for (key in listOf("ACM-2", "ACM-3")) assertWaitsSilently(fixture.acmeWeb, key)
        for (key in listOf("ACM-4", "ACM-5")) assertWaitsSilently(fixture.acmeApi, key)
        assertThat(sessions.activeSessionCount(fixture.acme.id!!)).describedAs("the external start took no slot").isEqualTo(1)

        // Acme's task ends: its next one starts.
        sessions.releaseSlot(slots.getValue("ACM-1"))
        pass()

        assertThat(started).containsExactly("ACM-1", "GLX-1", "ACM-6", "ACM-2")
        assertThat(sessions.activeSessionCount(fixture.acme.id!!)).isEqualTo(1)
    }

    private fun pass() = job.execute(mock(JobExecutionContext::class.java))

    /** [issueKeys] queued in [tenant]'s project, oldest first, each with a repository to run in. */
    private fun queue(
        tenant: Tenant,
        vararg issueKeys: String,
    ) {
        issueKeys.forEachIndexed { i, issueKey ->
            TenantContext.run(tenant) {
                val saved =
                    tasks.save(
                        DeliveryTask(
                            issueKey = issueKey,
                            summary = "s",
                            phases = "IMPLEMENT,REVIEW",
                            phase = DeliveryPhase.IMPLEMENT,
                            phaseStatus = PhaseStatus.PENDING,
                            queued = true,
                            queuedAt = Instant.now().minusSeconds(60L - i),
                        ),
                    )
                saved.repoTargets.add(DeliveryRepoTarget(taskId = saved.id!!, repo = "core", branch = "$issueKey-AI"))
                keys[saved.id!!] = issueKey
                tasks.save(saved)
            }
        }
    }

    /** [issueKey] is still queued, PENDING, with no failed start counted and nothing said in its log. */
    private fun assertWaitsSilently(
        tenant: Tenant,
        issueKey: String,
    ) {
        val task = TenantContext.run(tenant) { tasks.findAll().single { it.issueKey == issueKey } }
        assertThat(task.queued).describedAs(issueKey).isTrue()
        assertThat(task.phaseStatus).describedAs(issueKey).isEqualTo(PhaseStatus.PENDING)
        assertThat(task.queueStartFailures).describedAs(issueKey).isZero()
        assertThat(tasks.logOf(task.id!!).orEmpty()).describedAs(issueKey).doesNotContain("Queued, not started")
    }
}
