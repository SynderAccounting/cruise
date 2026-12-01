package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.LOCAL_WORKER_ID
import com.synder.cruise.delivery.execution.ORPHANED_BY_RESTART
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.springframework.data.domain.PageRequest

/** Kotlin-safe matcher wrappers: ArgumentMatchers.any() returns null in Java interop but Mockito still intercepts. */
private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

private fun anyTask(): DeliveryTask = ArgumentMatchers.any(DeliveryTask::class.java) ?: DeliveryTask(issueKey = "any")

@ExtendWith(MockitoExtension::class)
class DeliveryStartupReconcilerTest {
    @Mock
    lateinit var taskRepository: DeliveryTaskRepository

    @Mock
    lateinit var deliveryService: DeliveryService

    @Mock
    lateinit var agentSessionManager: AgentSessionManager

    @Mock
    lateinit var settingsResolver: DeliverySettingsResolver

    @Mock
    lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @Mock
    lateinit var executions: PhaseExecutionRepository

    private lateinit var reconciler: DeliveryStartupReconciler

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    private val transactions = RecordedTransactions()

    /** The registry of starts this run is preparing, over the mocked session manager; nothing is handed to a pool here. */
    private lateinit var starts: PhaseStarts

    @BeforeEach
    fun setUp() {
        starts = PhaseStarts(agentSessionManager) {}
        reconciler =
            DeliveryStartupReconciler(
                taskRepository,
                deliveryService,
                agentSessionManager,
                settingsResolver,
                externalAgentDispatchService,
                taskLog,
                taskWriter(taskRepository, transactions),
                starts,
                SideSessionRecovery(
                    executions,
                    agentSessionManager,
                    taskWriter(taskRepository, transactions),
                    taskLog,
                    PhaseTimeline(taskWriter(taskRepository), taskLog),
                    Mockito.mock(JiraHandoverRepository::class.java),
                ),
            )
    }

    /** [task]'s latest local run, as the run records answer it: a side session's, or its phase's own. */
    private fun lastRun(
        task: DeliveryTask,
        kind: ExecutionKind,
        returnStatus: PhaseStatus? = null,
    ) {
        val run =
            PhaseExecution(
                taskId = task.id,
                kind = kind,
                issueKey = task.issueKey,
                repo = "core",
                phaseKey = task.phase.name,
                state = ExecutionState.ABANDONED,
                returnStatus = returnStatus,
            )
        `when`(
            executions.findFirstByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(
                task.id!!,
                LOCAL_WORKER_ID,
                listOf(ExecutionKind.PHASE, ExecutionKind.REVIEW_REWORK, ExecutionKind.QA_REWORK, ExecutionKind.QA_HANDOVER),
            ),
        ).thenReturn(run)
    }

    private fun limits() {
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
    }

    /**
     * A comment round, a CI fix, the review summary or a merge borrows the task's status while it runs. Lost with the
     * restart, it gives that status back: resuming the phase in its place ran REVIEW's opening session all over again.
     */
    @Test
    fun `a REVIEW task lost mid side session waits for approval again - its opening session is not run again`() {
        val a = runningTask("ACME-1", DeliveryPhase.REVIEW)
        orphans(a)
        limits()
        lastRun(a, ExecutionKind.REVIEW_REWORK, PhaseStatus.WAITING_APPROVAL)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.WAITING_APPROVAL, a.phaseStatus)
        assertEquals(0, a.reconcileResumes, "not a resume")
        val line = taskLog.textAppendedTo(a)
        assertTrue(line.startsWith("\n--- the portal restarted during a review-rework session"), line)
        assertTrue(line.contains(" on core; it is not resumed"), line)
        assertTrue(line.contains("The review monitor starts"), line)
    }

    /** Merge conflicts pressed on a REVIEW not started yet: lost with the restart, REVIEW is still not started. */
    @Test
    fun `a merge lost on a phase not run yet leaves the phase not run yet`() {
        val a = runningTask("ACME-1", DeliveryPhase.REVIEW)
        orphans(a)
        limits()
        lastRun(a, ExecutionKind.REVIEW_REWORK, PhaseStatus.PENDING)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.PENDING, a.phaseStatus)
    }

    /** A QA phase runs no session of its own: "continuing" it could only fail, which is what a restart used to do. */
    @Test
    fun `a QA task left RUNNING waits again instead of failing`() {
        val a = runningTask("ACME-1", DeliveryPhase.TESTING)
        orphans(a)
        limits()
        lastRun(a, ExecutionKind.QA_REWORK, PhaseStatus.WAITING_APPROVAL)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.WAITING_APPROVAL, a.phaseStatus)
        assertTrue(taskLog.textAppendedTo(a).contains("a QA rework session on core"), taskLog.textAppendedTo(a))
    }

    @Test
    fun `a QA task with no run on record waits again too`() {
        val a = runningTask("ACME-1", DeliveryPhase.PREPARATION)
        orphans(a)
        limits()

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.WAITING_APPROVAL, a.phaseStatus)
    }

    /** Putting a status back takes no session slot: a full house must not fail it as it fails a phase it cannot resume. */
    @Test
    fun `a lost side session is put back even with every slot taken`() {
        val a = runningTask("ACME-1", DeliveryPhase.REVIEW)
        orphans(a)
        limits()
        Mockito.lenient().`when`(agentSessionManager.getActiveSessionCount()).thenReturn(2)
        lastRun(a, ExecutionKind.REVIEW_REWORK, PhaseStatus.WAITING_APPROVAL)

        reconciler.reconcile()

        assertEquals(PhaseStatus.WAITING_APPROVAL, a.phaseStatus)
    }

    /** [task]'s latest local runs as the restart sweep left them, newest first: [lost] in a row, then [then]. */
    private fun latestRuns(
        task: DeliveryTask,
        lost: Int,
        then: ExecutionState? = null,
    ) {
        val runs =
            List(lost) { orphaned(task, ExecutionState.ABANDONED, ORPHANED_BY_RESTART) } +
                listOfNotNull(then?.let { orphaned(task, it, null) })
        `when`(
            executions.findByTaskIdAndWorkerIdAndKindInOrderByCreatedAtDesc(
                task.id!!,
                LOCAL_WORKER_ID,
                listOf(ExecutionKind.PHASE, ExecutionKind.REVIEW_REWORK, ExecutionKind.QA_REWORK, ExecutionKind.QA_HANDOVER),
                PageRequest.of(0, 4),
            ),
        ).thenReturn(runs)
    }

    private fun orphaned(
        task: DeliveryTask,
        state: ExecutionState,
        error: String?,
    ) = PhaseExecution(
        taskId = task.id,
        kind = ExecutionKind.REVIEW_REWORK,
        issueKey = task.issueKey,
        phaseKey = task.phase.name,
        state = state,
        error = error,
    )

    /**
     * A session that takes the portal down with it is started again by whatever started it — the monitor, for a build
     * still red — and the portal goes down again. Losses in a row past the resume budget end that, as they end a phase.
     */
    @Test
    fun `a side session that keeps taking the portal down with it is failed instead of put back`() {
        val a = runningTask("ACME-1", DeliveryPhase.REVIEW)
        orphans(a)
        limits()
        lastRun(a, ExecutionKind.REVIEW_REWORK, PhaseStatus.WAITING_APPROVAL)
        latestRuns(a, lost = 4)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.FAILED, a.phaseStatus)
        assertTrue(taskLog.textAppendedTo(a).contains("kept restarting"), taskLog.textAppendedTo(a))
    }

    /** Deploys during side sessions, with work finishing in between, are no crash loop: each is put back as usual. */
    @Test
    fun `losses with a finished run between them are put back as usual`() {
        val a = runningTask("ACME-1", DeliveryPhase.REVIEW)
        orphans(a)
        limits()
        lastRun(a, ExecutionKind.REVIEW_REWORK, PhaseStatus.WAITING_APPROVAL)
        latestRuns(a, lost = 3, then = ExecutionState.COMPLETED)

        reconciler.reconcile()

        assertEquals(PhaseStatus.WAITING_APPROVAL, a.phaseStatus)
    }

    /** This runs on ApplicationReadyEvent: an exception out of it would fail the portal's whole start. */
    @Test
    fun `an orphan that cannot be judged is left as it is, and the others are still recovered`() {
        val broken = runningTask("ACME-1")
        val fine = runningTask("ACME-2")
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(listOf(broken.id!!, fine.id!!))
        `when`(taskRepository.findById(broken.id!!)).thenThrow(IllegalStateException("the row cannot be read"))
        `when`(taskRepository.findById(fine.id!!)).thenReturn(Optional.of(fine))
        limits()
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)

        reconciler.reconcile()

        verify(deliveryService).continuePhase(fine.id!!)
    }

    /** The phase's own session is resumed exactly as before. */
    @Test
    fun `a task whose last run was its phase's own is resumed as before`() {
        val a = runningTask("ACME-1", DeliveryPhase.REVIEW)
        orphans(a)
        limits()
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)
        lastRun(a, ExecutionKind.PHASE)

        reconciler.reconcile()

        verify(deliveryService).continuePhase(a.id!!)
        assertEquals(1, a.reconcileResumes)
    }

    /** The orphans the pass finds, oldest first, each loaded as it is when its turn comes. */
    private fun orphans(vararg tasks: DeliveryTask) {
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(tasks.map { it.id!! })
        tasks.forEach { `when`(taskRepository.findById(it.id!!)).thenReturn(Optional.of(it)) }
    }

    /** Builds a RUNNING task with a non-null id (BaseEntity.id is a val default-null → set via reflection). */
    private fun runningTask(
        issueKey: String,
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = issueKey, phase = phase, phaseStatus = PhaseStatus.RUNNING)
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(task, UUID.randomUUID())
        return task
    }

    @Test
    fun `reconcile does nothing when no RUNNING tasks`() {
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(emptyList())

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        verify(taskRepository, never()).save(anyTask())
    }

    @Test
    fun `reconcile auto-resumes orphans within the concurrency limit`() {
        val a = runningTask("ACME-1")
        val b = runningTask("ACME-2")
        orphans(a, b)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)

        reconciler.reconcile()

        verify(deliveryService).continuePhase(a.id!!)
        verify(deliveryService).continuePhase(b.id!!)
        // The resume-counter bump of each, written through the task writer rather than a save of the copy.
        assertEquals(1, a.reconcileResumes)
        assertEquals(1, b.reconcileResumes)
        assertEquals(listOf("begin", "commit", "begin", "commit"), transactions.events)
        verify(taskRepository, never()).save(anyTask())
    }

    @Test
    fun `reconcile marks orphans beyond the concurrency limit as FAILED`() {
        val a = runningTask("ACME-1")
        val b = runningTask("ACME-2")
        val c = runningTask("ACME-3")
        orphans(a, b, c)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        // One call per iteration: 0 (resume a), 1 (resume b), 2 (== max → fail c).
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0, 1, 2)

        reconciler.reconcile()

        verify(deliveryService).continuePhase(a.id!!)
        verify(deliveryService).continuePhase(b.id!!)
        verify(deliveryService, never()).continuePhase(c.id!!)
        assertEquals(PhaseStatus.FAILED, c.phaseStatus)
        assertTrue(taskLog.textAppendedTo(c).contains("concurrency limit reached"), taskLog.textAppendedTo(c))
        assertEquals(0, c.reconcileResumes)
    }

    /**
     * Session limits: an organization's own limit holds after a restart as before it. Its orphans past the limit are failed as
     * those past the server's are — never resumed past it — while the server still has slots for other organizations.
     */
    @Test
    fun `reconcile marks orphans beyond their organization's own limit as FAILED`() {
        val a = runningTask("ACME-1")
        val b = runningTask("ACME-2")
        orphans(a, b)
        limits()
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0, 1)
        // One call per orphan that gets this far: a finds a free place, b finds the organization's limit reached.
        `when`(agentSessionManager.organizationFull()).thenReturn(false, true)

        reconciler.reconcile()

        verify(deliveryService).continuePhase(a.id!!)
        verify(deliveryService, never()).continuePhase(b.id!!)
        assertEquals(PhaseStatus.FAILED, b.phaseStatus)
        assertTrue(
            taskLog.textAppendedTo(b).contains(DeliveryStartupReconciler.ORGANIZATION_LIMIT_REACHED),
            taskLog.textAppendedTo(b),
        )
        assertEquals(0, b.reconcileResumes)
    }

    /**
     * Nothing ran: the start was still being prepared when the portal went down. Resuming it in continue mode would drop
     * what it was started with — a Request Changes text, the start hooks — so it is failed, with the reason, for a person
     * to start again.
     */
    @Test
    fun `an orphan whose start was still being prepared is failed with the reason, not resumed`() {
        val a = runningTask("ACME-1").apply { startRequestedAt = Instant.now().minusSeconds(30) }
        orphans(a)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.FAILED, a.phaseStatus)
        assertNull(a.startRequestedAt)
        assertEquals(listOf("\n--- the portal restarted while preparing the start; Retry & continue sends it again ---\n"), taskLog.appendedTo(a))
        assertEquals(0, a.reconcileResumes, "not a resume")
    }

    /**
     * The portal answers requests while the pass runs, and a start accepted since the boot has a marker too: it is this
     * run's, being prepared, not one the restart lost.
     */
    @Test
    fun `a task whose start this run is preparing is left alone`() {
        val a = runningTask("ACME-1")
        orphans(a)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        grantSlots(agentSessionManager)
        a.startRequestedAt = starts.begin(a.id!!, a.issueKey).acceptedAt

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.RUNNING, a.phaseStatus)
        assertTrue(taskLog.appendedTo(a).isEmpty())
    }

    /** A marker written after the boot is this run's: if nothing prepares it any more, the idle watchdog says so later. */
    @Test
    fun `a start marker younger than the boot is not taken for one the restart lost`() {
        val a = runningTask("ACME-1").apply { startRequestedAt = Instant.now().plusSeconds(1) }
        orphans(a)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.RUNNING, a.phaseStatus)
        assertTrue(taskLog.appendedTo(a).isEmpty())
    }

    /** Resuming kills the session it finds: one this run started after the boot is alive, not orphaned. */
    @Test
    fun `a task whose session this run started is not resumed`() {
        val a = runningTask("ACME-1")
        orphans(a)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        `when`(agentSessionManager.isBusy(a.id!!)).thenReturn(true)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(0, a.reconcileResumes)
    }

    /** The portal answers requests while the pass runs: a start somebody accepted meanwhile owns the task. */
    @Test
    fun `an orphan somebody started again meanwhile is left to that start`() {
        val a = runningTask("ACME-1")
        orphans(a)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)
        `when`(deliveryService.continuePhase(a.id!!)).thenThrow(StartAlreadyBeingPrepared("ACME-1"))

        reconciler.reconcile()

        assertEquals(PhaseStatus.RUNNING, a.phaseStatus)
        assertTrue(taskLog.appendedTo(a).isEmpty())
    }

    /**
     * An orphan the gate would not start again — its Claude subscription paused, say — is failed with the
     * reason instead of resumed, its resume budget untouched.
     */
    @Test
    fun `an orphan the gate would refuse is failed with the reason, not resumed, and no resume is counted`() {
        val a = runningTask("ACME-1")
        orphans(a)
        limits()
        val paused = "Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token"
        `when`(deliveryService.localStartRefusal(anyTask())).thenReturn(paused)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.FAILED, a.phaseStatus)
        assertEquals(0, a.reconcileResumes)
        assertTrue(
            taskLog.textAppendedTo(a).contains("Server restarted while RUNNING; not resumed: $paused — use Retry & continue once it may run"),
            taskLog.textAppendedTo(a),
        )
    }

    @Test
    fun `reconcile marks a crash-looping orphan FAILED once it hits the resume cap`() {
        val a = runningTask("ACME-1")
        a.reconcileResumes = 3 // already auto-resumed the max number of times across prior restarts
        orphans(a)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(a.id!!) // not resumed again — loop broken
        assertEquals(PhaseStatus.FAILED, a.phaseStatus)
        assertEquals(0, a.reconcileResumes) // a later manual Retry & continue starts from a fresh budget
        assertTrue(taskLog.textAppendedTo(a).contains("giving up"), taskLog.textAppendedTo(a))
    }

    @Test
    fun `reconcile increments and persists the resume counter before resuming`() {
        val a = runningTask("ACME-1") // reconcileResumes starts at 0
        orphans(a)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)

        var resumesStoredAtResume = -1
        var committedBeforeResume = listOf<String>()
        `when`(deliveryService.continuePhase(a.id!!)).thenAnswer {
            resumesStoredAtResume = a.reconcileResumes
            committedBeforeResume = transactions.events.toList()
            null
        }

        reconciler.reconcile()

        assertEquals(1, a.reconcileResumes) // bumped so a crash mid-resume still counts on the next boot
        // ...and committed before the resume (continuePhase reloads the row)
        assertEquals(1, resumesStoredAtResume)
        assertEquals(listOf("begin", "commit"), committedBeforeResume)
        verify(deliveryService).continuePhase(a.id!!)
    }

    /**
     * The last slot went to another start between the check above and the resume: refused before it wrote anything, so it
     * ends as an orphan beyond the limit does — FAILED with that reason, no resume of its budget spent.
     */
    @Test
    fun `a resume refused for want of a free slot is failed as one beyond the limit, and no resume is counted`() {
        val a = runningTask("ACME-1")
        val b = runningTask("ACME-2")
        orphans(a, b)
        limits()
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)
        `when`(deliveryService.continuePhase(a.id!!)).thenThrow(NoFreeSessionSlot(2))
        `when`(deliveryService.continuePhase(b.id!!)).thenThrow(NoFreeSessionSlot(1, organization = true))

        reconciler.reconcile()

        assertEquals(PhaseStatus.FAILED, a.phaseStatus)
        assertEquals(0, a.reconcileResumes)
        assertTrue(taskLog.textAppendedTo(a).contains("concurrency limit reached"), taskLog.textAppendedTo(a))
        assertEquals(PhaseStatus.FAILED, b.phaseStatus)
        assertEquals(0, b.reconcileResumes)
        assertTrue(
            taskLog.textAppendedTo(b).contains(DeliveryStartupReconciler.ORGANIZATION_LIMIT_REACHED),
            taskLog.textAppendedTo(b),
        )
    }

    @Test
    fun `reconcile marks a task that cannot be resumed as FAILED with the reason logged`() {
        val a = runningTask("ACME-1")
        a.phaseTimings.add(DeliveryPhaseTiming(taskId = a.id!!, phase = a.phase, startedAt = Instant.now()))
        orphans(a)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)
        `when`(deliveryService.continuePhase(a.id!!)).thenThrow(IllegalStateException("repositories not initialized"))

        reconciler.reconcile()

        assertEquals(PhaseStatus.FAILED, a.phaseStatus)
        // Two writes of their own: the counter bump, then the FAILED close-out.
        assertEquals(listOf("begin", "commit", "begin", "commit"), transactions.events)
        assertTrue(taskLog.textAppendedTo(a).contains("auto-resume failed"), taskLog.textAppendedTo(a))
        assertNotNull(a.phaseTimings.first().completedAt) // phase timing closed out, like the normal FAILED path
    }

    /**
     * Not every RUNNING task died with this process. A phase handed to an external agent is still being
     * worked on somewhere else; resuming it here would abandon that claim and queue the work a second time.
     */
    @Test
    fun `a phase an external agent is holding is left alone`() {
        val local = runningTask("ACME-1")
        val external = runningTask("ACME-2", phase = DeliveryPhase.RESEARCH)
        orphans(local, external)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)
        `when`(externalAgentDispatchService.hasActiveExternal(local.id!!)).thenReturn(false)
        `when`(externalAgentDispatchService.hasActiveExternal(external.id!!)).thenReturn(true)

        reconciler.reconcile()

        verify(deliveryService).continuePhase(local.id!!)
        verify(deliveryService, never()).continuePhase(external.id!!)
        assertEquals(PhaseStatus.RUNNING, external.phaseStatus)
        assertEquals(0, external.reconcileResumes)
        verify(taskRepository, never()).save(external)
    }

    /**
     * Resuming an orphan is slow, and the portal already answers requests while the pass runs: an operator can stop an
     * orphan before its turn comes. The pass used to work from the list it loaded when it began, and resumed it anyway.
     */
    @Test
    fun `an orphan stopped while an earlier one was being resumed stays stopped`() {
        val a = runningTask("ACME-1")
        val b = runningTask("ACME-2")
        orphans(a, b)
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)
        `when`(deliveryService.continuePhase(a.id!!)).thenAnswer {
            b.phaseStatus = PhaseStatus.FAILED
            null
        }

        reconciler.reconcile()

        verify(deliveryService, never()).continuePhase(b.id!!)
        assertEquals(PhaseStatus.FAILED, b.phaseStatus)
        assertEquals(0, b.reconcileResumes)
        assertTrue(taskLog.appendedTo(b).isEmpty())
    }

    @Test
    fun `the resume count is written onto the orphan as it is when its turn comes`() {
        val loaded = runningTask("ACME-1")
        val now = runningTask("ACME-1").apply { autopilot = true }
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(now, loaded.id)
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(listOf(loaded.id!!))
        `when`(taskRepository.findById(loaded.id!!)).thenReturn(Optional.of(loaded), Optional.of(now))
        `when`(settingsResolver.getInt(DeliverySettingKeys.MAX_CONCURRENT_SESSIONS, 2)).thenReturn(2)
        `when`(settingsResolver.getInt(DeliverySettingKeys.RECONCILE_MAX_RESUMES, 3)).thenReturn(3)
        `when`(agentSessionManager.getActiveSessionCount()).thenReturn(0)

        reconciler.reconcile()

        assertEquals(1, now.reconcileResumes)
        assertTrue(now.autopilot)
        verify(deliveryService).continuePhase(loaded.id!!)
        verify(taskRepository, never()).save(anyTask())
    }
}
