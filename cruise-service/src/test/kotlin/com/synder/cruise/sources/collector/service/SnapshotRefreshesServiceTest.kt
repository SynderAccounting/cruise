package com.synder.cruise.sources.collector.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.sources.AttachmentLimits
import com.synder.cruise.sources.CollectorConfig
import com.synder.cruise.sources.CollectorFigmaLimits
import com.synder.cruise.sources.CollectorJiraLimits
import com.synder.cruise.sources.SourceRequestLimits
import com.synder.cruise.sources.collector.FakeSnapshots
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.domain.SourceSnapshot
import com.synder.cruise.sources.collector.execution
import com.synder.cruise.sources.collector.task
import com.synder.cruise.sources.collector.tasks
import com.synder.cruise.sources.collector.withId
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

/**
 * A fresh snapshot asked for by the external agent working on a task ([SnapshotRefreshesService]) — the people's Refresh, for a
 * run or for the QA agent: one collection of a task at a time, a cap per run on top of it, and the cap counted since the
 * run started, or since the QA agent took the task.
 */
class SnapshotRefreshesServiceTest {
    private val task = task()
    private val held = execution(task, phase = "IMPLEMENT", agent = "Forge", attempt = 2)
    private var heldExecution = held

    private var heldFailure: ResponseStatusException? = null
    private var qaTaskResult: DeliveryTask = task
    private var qaTaskFailure: ResponseStatusException? = null

    private val agentSourcesService: AgentSourcesService =
        Mockito.mock(AgentSourcesService::class.java) { call ->
            when (call.method.name) {
                "held" -> heldFailure?.let { throw it } ?: heldExecution
                "qaTask" -> qaTaskFailure?.let { throw it } ?: qaTaskResult
                else -> null
            }
        }

    private val requested = mutableListOf<Triple<DeliveryTask, SnapshotTrigger, String>>()
    private var requestAnswer: SourceSnapshot? = null

    /** Whether the collector's setting says it is on — what [SnapshotRefreshesService] asks before anything else. */
    private var collectorOn = true

    private val sourceCollectorService: SourceCollectorService =
        Mockito.mock(SourceCollectorService::class.java) { call ->
            when (call.method.name) {
                "request" -> {
                    requested += Triple(call.arguments[0] as DeliveryTask, call.arguments[1] as SnapshotTrigger, call.arguments[2] as String)
                    requestAnswer
                }
                "config" -> collectorConfig().copy(enabled = collectorOn)
                else -> null
            }
        }

    private val snapshots = FakeSnapshots()

    private val refreshes = SnapshotRefreshesService(agentSourcesService, sourceCollectorService, snapshots.repository, tasks(task))

    @AfterEach
    fun signOut() {
        SecurityContextHolder.clearContext()
    }

    /** A cap of 2 fresh snapshots per run — the rest of the setting is never read by [SnapshotRefreshesService]. */
    private fun collectorConfig(): CollectorConfig =
        CollectorConfig(
            enabled = true,
            collectOnPhaseStart = false,
            threads = 1,
            keepDaysAfterDone = 30,
            jira = CollectorJiraLimits(attachments = AttachmentLimits(maxCount = 1, maxBytes = 1), linkedIssues = 1),
            figma = CollectorFigmaLimits(links = 1, screensPerLink = 1, screensPerRender = 1),
            requests = SourceRequestLimits(perExecution = 1, refreshesPerRun = 2),
            links = emptyList(),
        )

    private fun queued(
        by: String,
        number: Int = 2,
    ) = SourceSnapshot(taskId = task.id!!, number = number, trigger = SnapshotTrigger.AGENT, requestedBy = by, status = SnapshotStatus.QUEUED)
        .withId()

    private fun failure(call: () -> Unit): ResponseStatusException? = runCatching(call).exceptionOrNull() as? ResponseStatusException

    @Test
    fun `a run with no active snapshot and none used asks the collector and is told it is queued`() {
        requestAnswer = queued("Forge · IMPLEMENT #2")

        val answer = refreshes.forRun(held.id!!)

        assertThat(requested).containsExactly(Triple(task, SnapshotTrigger.AGENT, "Forge · IMPLEMENT #2"))
        assertThat(answer.statusCode.value()).isEqualTo(202)
        assertThat(answer.body?.status).isEqualTo(SnapshotStatus.QUEUED)
        assertThat(answer.body?.requestedBy).isEqualTo("Forge · IMPLEMENT #2")
    }

    @Test
    fun `one already being collected is answered with it, and the collector is never asked`() {
        snapshots.rows +=
            SourceSnapshot(taskId = task.id!!, number = 1, trigger = SnapshotTrigger.REFRESH, requestedBy = "x", status = SnapshotStatus.COLLECTING)
                .withId()

        val answer = refreshes.forRun(held.id!!)

        assertThat(answer.statusCode.value()).isEqualTo(200)
        assertThat(answer.body?.snapshot).isEqualTo(1)
        assertThat(requested).isEmpty()
        assertThat(snapshots.refreshCounts).isEmpty()
    }

    @Test
    fun `past the cap the run is refused, and nothing is requested`() {
        held.startedAt = Instant.parse("2026-10-01T00:00:00Z")
        snapshots.refreshesUsed = 2

        val error = failure { refreshes.forRun(held.id!!) }

        assertThat(error?.statusCode?.value()).isEqualTo(429)
        assertThat(error?.reason).isEqualTo("this run asked for 2 fresh snapshot(s), the most one may (2)")
        assertThat(requested).isEmpty()
        assertThat(snapshots.refreshCounts.single())
            .containsExactly(task.id, SnapshotTrigger.AGENT, "Forge · IMPLEMENT #2", held.startedAt)
    }

    @Test
    fun `the collector off is a 422 with the people's own text`() {
        collectorOn = false

        val error = failure { refreshes.forRun(held.id!!) }

        assertThat(error?.statusCode?.value()).isEqualTo(422)
        assertThat(error?.reason).isEqualTo(SnapshotRefreshesService.COLLECTOR_OFF)
        assertThat(requested).isEmpty()
    }

    @Test
    fun `the collector off is a 422 even for a run past its cap`() {
        collectorOn = false
        snapshots.refreshesUsed = 2

        assertThat(failure { refreshes.forRun(held.id!!) }?.statusCode?.value()).isEqualTo(422)
    }

    @Test
    fun `a collector that turns off between the look and the ask is still a 422`() {
        requestAnswer = null

        assertThat(failure { refreshes.forRun(held.id!!) }?.reason).isEqualTo(SnapshotRefreshesService.COLLECTOR_OFF)
    }

    @Test
    fun `a run on a repository is named with it, so two review rounds on two repositories are two runs`() {
        val core = execution(task, phase = "REVIEW", agent = "Forge", attempt = 1, repo = "core")
        heldExecution = core
        requestAnswer = queued("Forge · REVIEW #1 · core")

        refreshes.forRun(core.id!!)

        assertThat(requested.single().third).isEqualTo("Forge · REVIEW #1 · core")
    }

    @Test
    fun `a race with another ask for the same task answers that one, not queued again`() {
        requestAnswer = queued("someone else", number = 3)

        val answer = refreshes.forRun(held.id!!)

        assertThat(requested).containsExactly(Triple(task, SnapshotTrigger.AGENT, "Forge · IMPLEMENT #2"))
        assertThat(answer.statusCode.value()).isEqualTo(200)
        assertThat(answer.body?.snapshot).isEqualTo(3)
        assertThat(answer.body?.requestedBy).isEqualTo("someone else")
    }

    @Test
    fun `a refusal from held propagates as is`() {
        heldFailure = ResponseStatusException(HttpStatus.FORBIDDEN, "execution is claimed by another agent")
        assertThat(failure { refreshes.forRun(held.id!!) }?.statusCode?.value()).isEqualTo(403)

        heldFailure = ResponseStatusException(HttpStatus.CONFLICT, "execution is not claimed by this agent")
        assertThat(failure { refreshes.forRun(held.id!!) }?.statusCode?.value()).isEqualTo(409)
    }

    @Test
    fun `a QA agent asks under its own name, counted since it deployed the task when that is the later`() {
        val takenAt = Instant.parse("2026-10-01T00:00:00Z")
        val qaTask =
            task(key = "ACME-2").also {
                it.phase = DeliveryPhase.TESTING
                it.qaAgentTakenAt = takenAt
            }
        qaTaskResult = qaTask
        requestAnswer = queued("QA-Cruise-Agent · TESTING")
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("QA-Cruise-Agent", "x")

        val answer = refreshes.forQa(qaTask.id!!)

        assertThat(answer.statusCode.value()).isEqualTo(202)
        assertThat(requested).containsExactly(Triple(qaTask, SnapshotTrigger.AGENT, "QA-Cruise-Agent · TESTING"))
        assertThat(snapshots.refreshCounts.single()).containsExactly(qaTask.id, SnapshotTrigger.AGENT, "QA-Cruise-Agent · TESTING", takenAt)
    }

    @Test
    fun `a QA agent that did not deploy the task is counted from the current QA phase's start`() {
        val started = Instant.parse("2026-10-05T00:00:00Z")
        val qaTask =
            task(key = "ACME-3").also {
                it.phase = DeliveryPhase.TESTING
                it.qaAgentTakenAt = null
                it.phaseTimings.add(DeliveryPhaseTiming(taskId = it.id!!, phase = DeliveryPhase.TESTING, startedAt = started))
            }
        qaTaskResult = qaTask
        requestAnswer = queued("QA-Cruise-Agent · TESTING")
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken("QA-Cruise-Agent", "x")

        refreshes.forQa(qaTask.id!!)

        assertThat(snapshots.refreshCounts.single()[3]).isEqualTo(started)
    }

    @Test
    fun `a task handed over to people gets no refresh from a QA agent`() {
        val qaTask =
            task(key = "ACME-4").also {
                it.phase = DeliveryPhase.TESTING
                it.qaHandedOverAt = Instant.parse("2026-10-06T00:00:00Z")
            }
        qaTaskResult = qaTask

        val error = failure { refreshes.forQa(qaTask.id!!) }

        assertThat(error?.statusCode?.value()).isEqualTo(409)
        assertThat(requested).isEmpty()
    }

    @Test
    fun `stateForRun answers the snapshot by number, or 404 when there is none`() {
        snapshots.rows +=
            SourceSnapshot(taskId = task.id!!, number = 5, trigger = SnapshotTrigger.AGENT, requestedBy = "x", status = SnapshotStatus.QUEUED)
                .withId()
                .also { it.finish(SnapshotStatus.READY, null, Instant.parse("2026-10-01T00:00:00Z")) }

        val state = refreshes.stateForRun(held.id!!, 5)
        val error = failure { refreshes.stateForRun(held.id!!, 6) }

        assertThat(state.status).isEqualTo(SnapshotStatus.READY)
        assertThat(state.finishedAt).isNotNull()
        assertThat(error?.statusCode?.value()).isEqualTo(404)
        assertThat(error?.reason).isEqualTo("no snapshot 6")
    }
}
