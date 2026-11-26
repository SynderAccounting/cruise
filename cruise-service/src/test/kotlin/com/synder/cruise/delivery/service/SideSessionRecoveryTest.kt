package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.LOCAL_WORKER_ID
import com.synder.cruise.delivery.execution.ORPHANED_BY_RESTART
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.data.domain.PageRequest

@ExtendWith(MockitoExtension::class)
class SideSessionRecoveryTest {
    @Mock lateinit var executions: PhaseExecutionRepository

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var handovers: JiraHandoverRepository

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    private val recovery by lazy {
        SideSessionRecovery(
            executions,
            agentSessionManager,
            taskWriter(taskRepository),
            taskLog,
            PhaseTimeline(taskWriter(taskRepository), taskLog),
            handovers,
        )
    }

    /** What the repository has to be asked about: the task's own local runs — a bug fix's run carries its id too. */
    private val taskKinds = listOf(ExecutionKind.PHASE, ExecutionKind.REVIEW_REWORK, ExecutionKind.QA_REWORK, ExecutionKind.QA_HANDOVER)

    private fun task(
        phase: DeliveryPhase = DeliveryPhase.REVIEW,
        status: PhaseStatus = PhaseStatus.RUNNING,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-7", summary = "s", phase = phase, phaseStatus = status)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        return task
    }

    /** [task]'s latest local run, as the repository answers it — stubbed for exactly the question it must be asked. */
    private fun lastRun(
        task: DeliveryTask,
        kind: ExecutionKind,
        phaseKey: String = task.phase.name,
        returnStatus: PhaseStatus? = null,
    ): PhaseExecution {
        val run =
            PhaseExecution(
                taskId = task.id,
                kind = kind,
                issueKey = task.issueKey,
                repo = "core",
                phaseKey = phaseKey,
                state = ExecutionState.ABANDONED,
                returnStatus = returnStatus,
            )
        `when`(executions.findFirstByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(task.id!!, LOCAL_WORKER_ID, taskKinds)).thenReturn(run)
        return run
    }

    @Test
    fun `a review rework of the current phase gives back the status it recorded`() {
        val t = task()
        val run = lastRun(t, ExecutionKind.REVIEW_REWORK, returnStatus = PhaseStatus.WAITING_APPROVAL)

        assertThat(recovery.lostSideSession(t)).isEqualTo(SideSessionLoss(PhaseStatus.WAITING_APPROVAL, run))
    }

    /** A lost hand-over wrote nothing: the review waits for approval again, and approving starts it again. */
    @Test
    fun `a lost QA hand-over gives the review back waiting and says it is over`() {
        val t = task()
        val attempt =
            JiraHandover(taskId = t.id!!, phase = DeliveryPhase.REVIEW, trigger = JiraHandoverTrigger.APPROVE, requestedBy = "ann@acme.example")
        `when`(handovers.lockRunning(t.id!!)).thenReturn(attempt)
        val run = lastRun(t, ExecutionKind.QA_HANDOVER, returnStatus = PhaseStatus.WAITING_APPROVAL)
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))
        val loss = recovery.lostSideSession(t)!!

        recovery.putBack(t.id!!, DeliveryPhase.REVIEW, loss, "\n--- lost ---\n")

        assertThat(loss).isEqualTo(SideSessionLoss(PhaseStatus.WAITING_APPROVAL, run))
        assertThat(loss.what).startsWith("the QA hand-over session")
        assertThat(loss.startedAgainBy).isEqualTo("Approve starts the hand-over again.")
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(attempt.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(attempt.error).contains("the hand-over session was lost")
        assertThat(attempt.finishedAt).isNotNull()
    }

    @Test
    fun `a merge pressed on a phase not run yet gives back PENDING`() {
        val t = task()
        lastRun(t, ExecutionKind.REVIEW_REWORK, returnStatus = PhaseStatus.PENDING)

        assertThat(recovery.lostSideSession(t)?.returnTo).isEqualTo(PhaseStatus.PENDING)
    }

    @Test
    fun `a run recorded before the column existed gives back WAITING_APPROVAL`() {
        val t = task()
        lastRun(t, ExecutionKind.REVIEW_REWORK, returnStatus = null)

        assertThat(recovery.lostSideSession(t)?.returnTo).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    @Test
    fun `a recorded RUNNING is never given back`() {
        val t = task()
        lastRun(t, ExecutionKind.REVIEW_REWORK, returnStatus = PhaseStatus.RUNNING)

        assertThat(recovery.lostSideSession(t)?.returnTo).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    @Test
    fun `a QA rework gives back QA's waiting`() {
        val t = task(phase = DeliveryPhase.TESTING)
        lastRun(t, ExecutionKind.QA_REWORK, returnStatus = PhaseStatus.WAITING_APPROVAL)

        assertThat(recovery.lostSideSession(t)?.returnTo).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    @Test
    fun `a phase's own run is no side session - the caller recovers it as before`() {
        val t = task(phase = DeliveryPhase.IMPLEMENT)
        lastRun(t, ExecutionKind.PHASE)

        assertThat(recovery.lostSideSession(t)).isNull()
    }

    @Test
    fun `a side session of an earlier phase is no answer for this one`() {
        val t = task(phase = DeliveryPhase.REVIEW)
        lastRun(t, ExecutionKind.REVIEW_REWORK, phaseKey = "IMPLEMENT", returnStatus = PhaseStatus.WAITING_APPROVAL)

        assertThat(recovery.lostSideSession(t)).isNull()
    }

    @Test
    fun `a QA phase with no run on record waits again - it runs no session of its own`() {
        val t = task(phase = DeliveryPhase.TESTING)

        assertThat(recovery.lostSideSession(t)).isEqualTo(SideSessionLoss(PhaseStatus.WAITING_APPROVAL, null))
    }

    @Test
    fun `a QA phase whose last run was an earlier phase's own work waits again too`() {
        val t = task(phase = DeliveryPhase.PREPARATION)
        lastRun(t, ExecutionKind.PHASE, phaseKey = "REVIEW")

        assertThat(recovery.lostSideSession(t)).isEqualTo(SideSessionLoss(PhaseStatus.WAITING_APPROVAL, null))
    }

    @Test
    fun `a phase outside QA with no run on record is left to the caller`() {
        assertThat(recovery.lostSideSession(task(phase = DeliveryPhase.IMPLEMENT))).isNull()
    }

    /** [task]'s latest local runs, newest first, as the repository answers the paged question for [upTo] of them. */
    private fun latestRuns(
        task: DeliveryTask,
        upTo: Int,
        vararg runs: PhaseExecution,
    ) {
        `when`(
            executions.findByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(task.id!!, LOCAL_WORKER_ID, taskKinds, PageRequest.of(0, upTo)),
        ).thenReturn(runs.toList())
    }

    private fun run(
        task: DeliveryTask,
        state: ExecutionState,
        error: String? = null,
        phaseKey: String = task.phase.name,
    ) = PhaseExecution(
        taskId = task.id,
        kind = ExecutionKind.REVIEW_REWORK,
        issueKey = task.issueKey,
        phaseKey = phaseKey,
        state = state,
        error = error,
    )

    @Test
    fun `counts the runs in a row that went down with the portal, newest first`() {
        val t = task()
        latestRuns(
            t,
            4,
            run(t, ExecutionState.ABANDONED, ORPHANED_BY_RESTART),
            run(t, ExecutionState.ABANDONED, ORPHANED_BY_RESTART),
            run(t, ExecutionState.COMPLETED),
            run(t, ExecutionState.ABANDONED, ORPHANED_BY_RESTART),
        )

        assertThat(recovery.lostToRestartsInARow(t, 4)).isEqualTo(2)
    }

    @Test
    fun `a run a person aborted breaks the row`() {
        val t = task()
        latestRuns(
            t,
            4,
            run(t, ExecutionState.ABANDONED, ORPHANED_BY_RESTART),
            run(t, ExecutionState.ABANDONED, error = null),
            run(t, ExecutionState.ABANDONED, ORPHANED_BY_RESTART),
        )

        assertThat(recovery.lostToRestartsInARow(t, 4)).isEqualTo(1)
    }

    @Test
    fun `a run of another phase breaks the row`() {
        val t = task()
        latestRuns(
            t,
            4,
            run(t, ExecutionState.ABANDONED, ORPHANED_BY_RESTART),
            run(t, ExecutionState.ABANDONED, ORPHANED_BY_RESTART, phaseKey = "IMPLEMENT"),
        )

        assertThat(recovery.lostToRestartsInARow(t, 4)).isEqualTo(1)
    }

    @Test
    fun `puts back the status, stops the phase clock, applies the extra change, and then logs`() {
        val t = task()
        t.phaseTimings.add(DeliveryPhaseTiming(taskId = t.id!!, phase = DeliveryPhase.REVIEW, startedAt = Instant.now().minusSeconds(600)))
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))

        val putBack =
            recovery.putBack(t.id!!, DeliveryPhase.REVIEW, SideSessionLoss(PhaseStatus.PENDING, null), "\n--- line ---\n") {
                it.watchdogRestarts++
            }

        assertThat(putBack).isTrue()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.PENDING)
        assertThat(t.phaseTimings.single().completedAt).isNotNull()
        assertThat(t.watchdogRestarts).isEqualTo(1)
        assertThat(taskLog.appendedTo(t)).containsExactly("\n--- line ---\n")
    }

    @Test
    fun `leaves alone a task that moved on, stopped running, or has a start being prepared`() {
        val cases =
            listOf<Pair<String, (DeliveryTask) -> Unit>>(
                "moved on" to { it.phase = DeliveryPhase.PREPARATION },
                "not running" to { it.phaseStatus = PhaseStatus.FAILED },
                "a start being prepared" to { it.startRequestedAt = Instant.now() },
            )
        for ((why, change) in cases) {
            val t = task()
            change(t)
            `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))
            val before = t.phaseStatus

            val putBack = recovery.putBack(t.id!!, DeliveryPhase.REVIEW, SideSessionLoss(PhaseStatus.WAITING_APPROVAL, null), "line")

            assertThat(putBack).describedAs(why).isFalse()
            assertThat(t.phaseStatus).describedAs(why).isEqualTo(before)
            assertThat(taskLog.appendedTo(t)).describedAs(why).isEmpty()
        }
    }

    @Test
    fun `leaves alone a task a session holds`() {
        val t = task()
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t))
        `when`(agentSessionManager.isBusy(t.id!!)).thenReturn(true)

        val putBack = recovery.putBack(t.id!!, DeliveryPhase.REVIEW, SideSessionLoss(PhaseStatus.WAITING_APPROVAL, null), "line")

        assertThat(putBack).isFalse()
        assertThat(t.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(taskLog.appendedTo(t)).isEmpty()
    }
}
