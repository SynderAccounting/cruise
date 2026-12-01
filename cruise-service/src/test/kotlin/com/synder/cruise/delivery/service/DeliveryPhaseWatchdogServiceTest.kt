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
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

private fun anyTask(): DeliveryTask = ArgumentMatchers.any(DeliveryTask::class.java) ?: DeliveryTask(issueKey = "any")

@ExtendWith(MockitoExtension::class)
class DeliveryPhaseWatchdogServiceTest {
    @Mock
    lateinit var taskRepository: DeliveryTaskRepository

    @Mock
    lateinit var deliveryService: DeliveryService

    @Mock
    lateinit var settingsResolver: DeliverySettingsResolver

    @Mock
    lateinit var agentSessionManager: AgentSessionManager

    @Mock
    lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @Mock
    lateinit var executions: PhaseExecutionRepository

    private lateinit var deliveryPhaseWatchdogService: DeliveryPhaseWatchdogService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    private val transactions = RecordedTransactions()

    /** The registry of starts being prepared, over the mocked session manager; nothing is ever handed to a pool here. */
    private lateinit var starts: PhaseStarts

    @BeforeEach
    fun setUp() {
        starts = PhaseStarts(agentSessionManager) {}
        deliveryPhaseWatchdogService =
            DeliveryPhaseWatchdogService(
                taskRepository,
                deliveryService,
                settingsResolver,
                agentSessionManager,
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
                state = ExecutionState.RUNNING,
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

    /**
     * A silent comment round used to be "restarted" as REVIEW's opening session. It is aborted and gives the task back the
     * status it borrowed; the monitor starts the round again while its comments stand. Outside QA that costs one of the
     * phase's restarts, so a round that hangs every time cannot come back for ever.
     */
    @Test
    fun `a hung side session is aborted and the task waits again, costing one restart of the phase`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), phase = DeliveryPhase.REVIEW)
        running(task)
        lastRun(task, ExecutionKind.REVIEW_REWORK, PhaseStatus.WAITING_APPROVAL)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(agentSessionManager).abortSession(task.id!!)
        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertEquals(1, task.watchdogRestarts)
        assertEquals(
            listOf(
                "\n--- watchdog: a review-rework session (PR comments, a CI fix, the review summary or a merge) on core was silent " +
                    "for 30 min - aborted; the task is WAITING_APPROVAL again (restart 1/3 of this phase) ---\n",
            ),
            taskLog.appendedTo(task),
        )
    }

    @Test
    fun `a side session that hangs again once the phase's restarts are spent fails the task`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 3, phase = DeliveryPhase.REVIEW)
        running(task)
        lastRun(task, ExecutionKind.REVIEW_REWORK, PhaseStatus.WAITING_APPROVAL)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(agentSessionManager).abortSession(task.id!!)
        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertTrue(taskLog.textAppendedTo(task).contains("restart(s) are spent"), taskLog.textAppendedTo(task))
    }

    /** The pass loads the task, then writes: a session that ended on its own in between leaves its own status standing. */
    @Test
    fun `a side session that ended by itself meanwhile is not failed over, budget or not`() {
        enableWithDefaults()
        val judged = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 3, phase = DeliveryPhase.REVIEW)
        val meanwhile =
            DeliveryTask(issueKey = judged.issueKey, phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.WAITING_APPROVAL).also {
                BaseEntity::class.java
                    .getDeclaredField("id")
                    .apply { isAccessible = true }
                    .set(it, judged.id)
            }
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(listOf(judged.id!!))
        `when`(taskRepository.findById(judged.id!!)).thenReturn(Optional.of(judged), Optional.of(meanwhile))
        lastRun(judged, ExecutionKind.REVIEW_REWORK, PhaseStatus.WAITING_APPROVAL)

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.WAITING_APPROVAL, meanwhile.phaseStatus)
        assertTrue(taskLog.appendedTo(meanwhile).isEmpty())
    }

    /** A merge pressed on a phase not run yet gives back exactly that, hung or not. */
    @Test
    fun `a hung merge gives back the status it borrowed`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), phase = DeliveryPhase.REVIEW)
        running(task)
        lastRun(task, ExecutionKind.REVIEW_REWORK, PhaseStatus.PENDING)

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
    }

    /** The QA phases never had the restart budget, and still go without: a QA task never fails over a hung rework. */
    @Test
    fun `a hung QA rework is aborted and QA waits again, uncounted, however many restarts the phase has had`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 3, phase = DeliveryPhase.TESTING)
        running(task)
        lastRun(task, ExecutionKind.QA_REWORK, PhaseStatus.WAITING_APPROVAL)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(agentSessionManager).abortSession(task.id!!)
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertEquals(3, task.watchdogRestarts)
    }

    /** The phase's own session is restarted exactly as before. */
    @Test
    fun `a hung phase whose last run is its own is restarted as before`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), phase = DeliveryPhase.REVIEW)
        running(task)
        lastRun(task, ExecutionKind.PHASE)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService).continuePhase(task.id!!)
        assertEquals(1, task.watchdogRestarts)
    }

    /** The RUNNING tasks the pass finds, each loaded as it is when its turn comes. */
    private fun running(vararg tasks: DeliveryTask) {
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(tasks.map { it.id!! })
        tasks.forEach { `when`(taskRepository.findById(it.id!!)).thenReturn(Optional.of(it)) }
    }

    private fun runningTask(
        lastActivityAt: Instant?,
        watchdogRestarts: Int = 0,
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
        issueKey: String = "ACME-1",
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = issueKey, phase = phase, phaseStatus = PhaseStatus.RUNNING)
        task.lastActivityAt = lastActivityAt
        task.watchdogRestarts = watchdogRestarts
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(task, UUID.randomUUID())
        return task
    }

    private fun enableWithDefaults() {
        `when`(settingsResolver.getBoolean(DeliverySettingKeys.PHASE_WATCHDOG_ENABLED, true)).thenReturn(true)
        `when`(settingsResolver.getLong(DeliverySettingKeys.PHASE_IDLE_TIMEOUT_MS, 1_200_000L)).thenReturn(1_200_000L)
        `when`(settingsResolver.getInt(DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS, 3)).thenReturn(3)
        `when`(settingsResolver.getLong(DeliverySettingKeys.PHASE_START_MAX_PREPARE_MINUTES, 30L)).thenReturn(30L)
    }

    /** A start of [task] accepted [minutesAgo] minutes ago and still being prepared, its marker on the task. */
    private fun preparingSince(
        task: DeliveryTask,
        minutesAgo: Long,
    ): PhaseStart {
        grantSlots(agentSessionManager)
        starts.clock = { Instant.now().minusSeconds(minutesAgo * 60) }
        val start = starts.begin(task.id!!, task.issueKey)
        starts.clock = { Instant.now() }
        task.startRequestedAt = start.acceptedAt
        return start
    }

    /**
     * A worker blocked in Jira, a fetch or a repository lock used to keep the task "Preparing…" and its slot until a
     * restart: the watchdog left every start in the registry alone, however old.
     */
    @Test
    fun `a start still preparing after the longest preparation allowed is failed, and gives back its place and slot at once`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(31 * 60))
        running(task)
        val stuck = preparingSince(task, minutesAgo = 31)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertNull(task.startRequestedAt)
        assertEquals(listOf("\n--- start failed: still preparing after 31 min ---\n"), taskLog.appendedTo(task))
        assertEquals("start failed: still preparing after 31 min", stuck.cancellation, "nothing launches into the failed task")
        verify(agentSessionManager).releaseSlot(stuck.slot)
        assertTrue(starts.startOf(task.id!!) == null, "the task's place is free for its next start")
    }

    @Test
    fun `a start preparing for less than the longest preparation allowed is left alone`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(29 * 60))
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(listOf(task.id!!))
        // Lenient: a pass that skips the task before loading it never asks.
        Mockito.lenient().`when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        val start = preparingSince(task, minutesAgo = 29)

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertNull(start.cancellation)
        assertTrue(taskLog.appendedTo(task).isEmpty())
    }

    /** A 0 written straight to the database would fail every start being prepared on the next pass: below 1 is the default. */
    @Test
    fun `a longest preparation set below one minute is read as the default of thirty`() {
        for (setting in listOf(0L, -5L)) {
            `when`(settingsResolver.getBoolean(DeliverySettingKeys.PHASE_WATCHDOG_ENABLED, true)).thenReturn(true)
            `when`(settingsResolver.getLong(DeliverySettingKeys.PHASE_IDLE_TIMEOUT_MS, 1_200_000L)).thenReturn(1_200_000L)
            `when`(settingsResolver.getInt(DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS, 3)).thenReturn(3)
            `when`(settingsResolver.getLong(DeliverySettingKeys.PHASE_START_MAX_PREPARE_MINUTES, 30L)).thenReturn(setting)
            val task = runningTask(lastActivityAt = Instant.now().minusSeconds(5 * 60))
            `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(listOf(task.id!!))
            Mockito.lenient().`when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
            val start = preparingSince(task, minutesAgo = 5)

            deliveryPhaseWatchdogService.checkHungPhases()

            assertEquals(PhaseStatus.RUNNING, task.phaseStatus, "setting $setting")
            assertNull(start.cancellation, "setting $setting")
        }
    }

    /** A delete that gave up after its wait cancelled the start and wrote nothing: the task is RUNNING with nobody to end it. */
    @Test
    fun `a cancelled start still winding down after the longest preparation allowed is failed too`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(45 * 60))
        running(task)
        val stuck = preparingSince(task, minutesAgo = 45)
        starts.cancel(task.id!!, "the task is being deleted")

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertEquals(listOf("\n--- start failed: still preparing after 45 min ---\n"), taskLog.appendedTo(task))
        assertEquals("the task is being deleted", stuck.cancellation)
        verify(agentSessionManager).releaseSlot(stuck.slot)
    }

    /** Only the start judged is failed: one accepted since — its marker on the task — is somebody's, and stands. */
    @Test
    fun `a task whose marker is not the expired start's any more is not failed`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(31 * 60))
        running(task)
        val stuck = preparingSince(task, minutesAgo = 31)
        task.startRequestedAt = Instant.now()

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertTrue(taskLog.appendedTo(task).isEmpty())
        assertEquals("start failed: still preparing after 31 min", stuck.cancellation, "the stuck start itself is given up all the same")
    }

    @Test
    fun `hung QA rework session is recovered, not continued`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(3600), phase = DeliveryPhase.TESTING)
        running(task)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(agentSessionManager).abortSession(task.id!!)
        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertEquals(
            listOf("\n--- watchdog: the session running on the task was silent for 60 min - aborted; the task is WAITING_APPROVAL again ---\n"),
            taskLog.appendedTo(task),
        )
    }

    @Test
    fun `disabled does nothing`() {
        `when`(settingsResolver.getBoolean(DeliverySettingKeys.PHASE_WATCHDOG_ENABLED, true)).thenReturn(false)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(taskRepository, never()).findIdsByPhaseStatus(PhaseStatus.RUNNING)
        verify(deliveryService, never()).continuePhase(anyUuid())
    }

    @Test
    fun `recent activity is not restarted`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now())
        running(task)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService, never()).continuePhase(anyUuid())
        verify(taskRepository, never()).save(anyTask())
    }

    @Test
    fun `hung within cap is restarted and counter incremented`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 0)
        running(task)

        var committedBeforeRestart = listOf<String>()
        `when`(deliveryService.continuePhase(task.id!!)).thenAnswer {
            committedBeforeRestart = transactions.events.toList()
            null
        }

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService).continuePhase(task.id!!)
        assertEquals(1, task.watchdogRestarts)
        assertEquals(listOf("begin", "commit"), committedBeforeRestart, "the attempt is counted, and stored, before the restart")
        verify(taskRepository, never()).save(anyTask())
        assertEquals(listOf("\n--- watchdog: no output for 30 min — restarting phase (attempt 1/3) ---\n"), taskLog.appendedTo(task))
    }

    /**
     * A hung phase the gate would not start again — its Claude subscription paused, say — is failed with the
     * reason instead of restarted, and none of its restarts is spent: a restart would only fail at the gate.
     */
    @Test
    fun `a hung phase the gate would refuse is failed with the reason, not restarted, and no restart is counted`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 1)
        running(task)
        val paused = "Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token"
        `when`(deliveryService.localStartRefusal(anyTask())).thenReturn(paused)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertEquals(1, task.watchdogRestarts)
        assertEquals(
            listOf("\n--- watchdog: no output for 30 min, and it is not restarted: $paused — use Retry & continue once it may run ---\n"),
            taskLog.appendedTo(task),
        )
    }

    @Test
    fun `hung at cap is marked FAILED and not restarted`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 3)
        running(task)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertTrue(taskLog.textAppendedTo(task).contains("still hung after 3 restart(s)"), taskLog.textAppendedTo(task))
    }

    /**
     * Given up on, a hung session is killed: left alive it held its session slot for as long as nobody pressed Retry, and
     * whatever it wrote when it finally ended landed on a task the watchdog had failed.
     */
    @Test
    fun `a phase given up on has its hung session aborted`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 3)
        running(task)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(agentSessionManager).abortSession(task.id!!)
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
    }

    @Test
    fun `a restart that fails gives the hung session up too`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 0)
        running(task)
        `when`(deliveryService.continuePhase(task.id!!)).thenThrow(IllegalStateException("Task has no repo targets"))

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(agentSessionManager).abortSession(task.id!!)
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
    }

    @Test
    fun `null lastActivityAt falls back to current phase timing startedAt`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = null)
        task.phaseTimings.add(
            DeliveryPhaseTiming(taskId = task.id!!, phase = task.phase, startedAt = Instant.now().minusSeconds(1800)),
        )
        running(task)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService).continuePhase(task.id!!)
    }

    /** Failing a task is a decision about it: a start of it accepted meanwhile is cancelled first, so nothing launches into it. */
    @Test
    fun `a task the watchdog fails has the start being prepared for it cancelled, and its marker cleared`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800))
        running(task)
        grantSlots(agentSessionManager)
        var accepted: PhaseStart? = null
        `when`(deliveryService.continuePhase(task.id!!)).thenAnswer {
            // Somebody's start was accepted while the restart was on its way, and then the restart failed.
            accepted = starts.begin(task.id!!, task.issueKey)
            task.startRequestedAt = Instant.now()
            throw RuntimeException("boom")
        }

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertNull(task.startRequestedAt)
        assertEquals("watchdog: restart failed: boom — use Retry & continue", accepted?.cancellation)
    }

    /** A start being prepared has no session yet to be silent: Jira, git and the documents can take minutes. */
    @Test
    fun `a task whose start is being prepared is left alone, however long since its last output`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(3600)).apply { startRequestedAt = Instant.now().minusSeconds(3600) }
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(listOf(task.id!!))
        // Lenient: a pass that skips the task before loading it never asks.
        Mockito.lenient().`when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        grantSlots(agentSessionManager)
        starts.begin(task.id!!, task.issueKey)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertTrue(taskLog.appendedTo(task).isEmpty())
    }

    /** A marker with nothing preparing it is a start the portal lost: it is failed, never "continued" from nothing. */
    @Test
    fun `a start marker nothing is preparing any more, older than the idle timeout, is failed with the reason`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800)).apply { startRequestedAt = Instant.now().minusSeconds(1800) }
        running(task)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertNull(task.startRequestedAt)
        assertEquals(
            listOf(
                "\n--- watchdog: the start accepted 30 min ago never reached its session, and nothing is preparing it; " +
                    "Retry & continue sends it again ---\n",
            ),
            taskLog.appendedTo(task),
        )
    }

    /** The marker outlived its start, but a session runs on the task: failing it would leave that session under a FAILED card. */
    @Test
    fun `a lost start marker on a task a session runs on is not failed`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800)).apply { startRequestedAt = Instant.now().minusSeconds(1800) }
        running(task)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(true)

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertTrue(taskLog.appendedTo(task).isEmpty())
    }

    @Test
    fun `a start marker younger than the idle timeout is left alone, and never resumed in continue mode`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(3600)).apply { startRequestedAt = Instant.now().minusSeconds(60) }
        running(task)

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService, never()).continuePhase(anyUuid())
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertTrue(taskLog.appendedTo(task).isEmpty())
    }

    /** Somebody's Retry & continue was accepted between the pass's look and its restart: that start owns the task. */
    @Test
    fun `a restart refused because a start of the task is being prepared does not fail it`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800))
        running(task)
        `when`(deliveryService.continuePhase(task.id!!)).thenThrow(StartAlreadyBeingPrepared("ACME-1"))

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertTrue(taskLog.appendedTo(task).none { it.contains("restart failed") }, taskLog.textAppendedTo(task))
    }

    /** A delete or a full rework is tearing the task down: it is theirs, not a hung phase to fail. */
    @Test
    fun `a restart refused because the task is being torn down does not fail it`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800))
        running(task)
        `when`(deliveryService.continuePhase(task.id!!)).thenThrow(TaskBeingTornDown("ACME-1"))

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertTrue(taskLog.appendedTo(task).none { it.contains("restart failed") }, taskLog.textAppendedTo(task))
    }

    /**
     * Every slot was taken between the pass's look and the restart: the restart was refused before it wrote anything, and
     * that is not the phase's failure. It fails with the reason, as one the gate refuses, and spends none of its restarts.
     */
    @Test
    fun `a restart refused for want of a free slot fails the phase with the reason, and no restart is counted`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 1)
        running(task)
        `when`(deliveryService.continuePhase(task.id!!)).thenThrow(NoFreeSessionSlot(2))

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertEquals(1, task.watchdogRestarts)
        assertTrue(
            taskLog.textAppendedTo(task).contains(
                "watchdog: restart refused, not counted: all 2 session slots of the server are in use — use Retry & continue once a slot is free",
            ),
            taskLog.textAppendedTo(task),
        )
    }

    @Test
    fun `restart failure marks the task FAILED`() {
        enableWithDefaults()
        val task = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 0)
        running(task)
        `when`(deliveryService.continuePhase(task.id!!)).thenThrow(RuntimeException("boom"))

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService).continuePhase(task.id!!)
        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertTrue(taskLog.textAppendedTo(task).contains("watchdog: restart failed: boom"), taskLog.textAppendedTo(task))
    }

    /**
     * The pass used to work from the list it loaded when it began, and restarting a task is slow: by the time a later task's
     * turn came, what the pass knew about it could be minutes old. Each task is judged as it is when its turn comes.
     */
    @Test
    fun `a task that produced output while an earlier one was being restarted is left alone`() {
        enableWithDefaults()
        val first = runningTask(lastActivityAt = Instant.now().minusSeconds(1800))
        val second = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), issueKey = "ACME-2")
        running(first, second)
        `when`(deliveryService.continuePhase(first.id!!)).thenAnswer {
            second.lastActivityAt = Instant.now()
            null
        }

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService).continuePhase(first.id!!)
        verify(deliveryService, never()).continuePhase(second.id!!)
        assertEquals(0, second.watchdogRestarts)
        assertTrue(taskLog.appendedTo(second).isEmpty())
    }

    @Test
    fun `a task stopped while an earlier one was being restarted stays stopped`() {
        enableWithDefaults()
        val first = runningTask(lastActivityAt = Instant.now().minusSeconds(1800))
        val second = runningTask(lastActivityAt = Instant.now().minusSeconds(1800), watchdogRestarts = 3, issueKey = "ACME-2")
        running(first, second)
        `when`(deliveryService.continuePhase(first.id!!)).thenAnswer {
            second.phaseStatus = PhaseStatus.FAILED
            null
        }

        deliveryPhaseWatchdogService.checkHungPhases()

        verify(deliveryService, never()).continuePhase(second.id!!)
        assertEquals(PhaseStatus.FAILED, second.phaseStatus)
        assertTrue(taskLog.appendedTo(second).isEmpty(), "no 'giving up' line on a task somebody else already stopped")
    }

    /** What the pass writes goes onto the task as it is then, never onto a copy it loaded earlier. */
    @Test
    fun `the restart count is written onto the task as it is when the restart is decided`() {
        enableWithDefaults()
        val loaded = runningTask(lastActivityAt = Instant.now().minusSeconds(1800))
        val now = runningTask(lastActivityAt = Instant.now().minusSeconds(1800)).apply { autopilot = true }
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(now, loaded.id)
        `when`(taskRepository.findIdsByPhaseStatus(PhaseStatus.RUNNING)).thenReturn(listOf(loaded.id!!))
        `when`(taskRepository.findById(loaded.id!!)).thenReturn(Optional.of(loaded), Optional.of(now))

        deliveryPhaseWatchdogService.checkHungPhases()

        assertEquals(1, now.watchdogRestarts)
        assertTrue(now.autopilot)
        verify(deliveryService).continuePhase(loaded.id!!)
        verify(taskRepository, never()).save(anyTask())
    }
}
