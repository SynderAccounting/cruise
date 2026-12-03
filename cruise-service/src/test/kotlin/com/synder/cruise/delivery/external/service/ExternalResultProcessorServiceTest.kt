package com.synder.cruise.delivery.external.service

import com.synder.cruise.configuration.JacksonConfiguration
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.docs.ResearchConflicts
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.dto.AgentHandoverOutcome
import com.synder.cruise.delivery.dto.AgentResultRepo
import com.synder.cruise.delivery.dto.AgentResultRequest
import com.synder.cruise.delivery.dto.AnalystResultRequest
import com.synder.cruise.delivery.dto.JiraHandoverAnswer
import com.synder.cruise.delivery.external.AgentDocumentWriter
import com.synder.cruise.delivery.external.WrittenDocument
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.EarlyReviewersService
import com.synder.cruise.delivery.service.JiraHandoverService
import com.synder.cruise.delivery.service.PhaseTimeline
import com.synder.cruise.delivery.service.PrReviewMonitorService
import com.synder.cruise.delivery.service.ReviewHandoffService
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.taskWriter
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.notifications.jiraNotifier
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyCollection
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.contains
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.lenient
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.http.HttpStatus
import org.springframework.web.server.ResponseStatusException

private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ExternalResultProcessorServiceTest {
    @Mock lateinit var executionRepository: PhaseExecutionRepository

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var prReviewMonitorService: PrReviewMonitorService

    @Mock lateinit var reviewHandoffService: ReviewHandoffService

    @Mock lateinit var earlyReviewersService: EarlyReviewersService

    @Mock lateinit var externalAutopilotAdvancerService: ExternalAutopilotAdvancerService

    @Mock lateinit var documentWriter: AgentDocumentWriter

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var documentReader: PhaseDocumentReader

    @Mock lateinit var jiraHandoverService: JiraHandoverService

    @Mock lateinit var researchConflicts: ResearchConflicts

    private lateinit var externalResultProcessorService: ExternalResultProcessorService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    @BeforeEach
    fun setUp() {
        // Every setting answers its default, as in production with nothing configured: an unstubbed mock would
        // hand Kotlin a null where a String is declared.
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.arguments[1] }
        // The GitHub organization has no default: a result's pull requests and documents are in it.
        lenient().`when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        externalResultProcessorService =
            ExternalResultProcessorService(
                executionRepository,
                taskRepository,
                prReviewMonitorService,
                reviewHandoffService,
                externalAutopilotAdvancerService,
                // The application's mapper: a run's stored request is a Kotlin data class it has to read back.
                JacksonConfiguration().objectMapper(),
                // Real over a mock: the phase clock is part of what a result is expected to stop.
                PhaseTimeline(taskWriter(taskRepository), taskLog),
                documentWriter,
                settings,
                documentReader,
                taskLog,
                taskWriter(taskRepository),
                jiraHandoverService,
                researchConflicts,
                earlyReviewersService = earlyReviewersService,
                notifierService = jiraNotifier(jiraClient, settings, taskLog),
            )
        `when`(documentReader.read(anyString(), anyString(), anyString(), anyCollection())).thenReturn(mapOf("plan.md" to "# P"))
        closesAsTheDatabaseDoes()
    }

    /**
     * The run's ending as the database makes it: one statement that ends the run only while it is still claimed under the
     * result's token. The row it judges is the run as [PhaseExecutionRepository.findById] answers it — the database's
     * copy, which a Stop, a full rework or an expired lease may have taken back while the result was being filed.
     */
    private fun closesAsTheDatabaseDoes() {
        `when`(
            executionRepository.closeClaim(
                anyOfType(UUID::class.java),
                anyString(),
                anyOfType(ExecutionState::class.java),
                ArgumentMatchers.any(),
                anyOfType(Instant::class.java),
            ),
        ).thenAnswer { call ->
            val row = executionRepository.findById(call.getArgument(0)).orElse(null)
            if (row?.state != ExecutionState.CLAIMED || row.claimToken != call.getArgument<String>(1)) return@thenAnswer 0
            row.state = call.getArgument(2)
            row.error = call.getArgument(3)
            row.claimToken = null
            row.finishedAt = call.getArgument(4)
            1
        }
    }

    private fun <T> withEntityId(entity: T): T {
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        if (idField.get(entity) == null) idField.set(entity, UUID.randomUUID())
        return entity
    }

    private fun task(): DeliveryTask {
        val task =
            withEntityId(
                DeliveryTask(issueKey = "CRUISE-42", phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.RUNNING),
            )
        task.repoTargets =
            mutableListOf(
                DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "ai/CRUISE-42-x"),
                DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ai/CRUISE-42-x"),
            )
        return task
    }

    private fun execution(
        task: DeliveryTask,
        kind: ExecutionKind = ExecutionKind.PHASE,
        guidance: String? = null,
    ): PhaseExecution =
        withEntityId(
            PhaseExecution(
                taskId = task.id!!,
                kind = kind,
                issueKey = task.issueKey,
                repo = "backend",
                branch = "ai/CRUISE-42-x",
                // A run is handed out for the phase its task is in; a round of review fixes can start in IMPLEMENT too.
                phaseKey = if (kind == ExecutionKind.PHASE) "IMPLEMENT" else task.phase.name,
                attempt = 1,
                workerId = EXTERNAL_WORKER_ID,
                state = ExecutionState.CLAIMED,
                claimToken = "tok",
                leaseExpiresAt = Instant.now().plusSeconds(600),
                payloadGuidance = guidance,
            ),
        ).also(::stillClaimed)

    /** The run as the database has it while the result is processed: still claimed, nobody has taken it back. */
    private fun stillClaimed(exec: PhaseExecution) {
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))
    }

    @Test
    fun `a COMPLETED implement result records PR urls, arms the monitors and parks at WAITING_APPROVAL`() {
        val task = task()
        task.repoTargets[0].reviewersRequested = "alice,bob"
        val exec = execution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(
            exec,
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos =
                    listOf(
                        AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12"),
                        AgentResultRepo(repo = "web", noChangeReason = "frontend untouched by this plan"),
                    ),
            ),
        )

        val backend = task.repoTargets[0]
        assertEquals("https://github.com/acme-org/backend/pull/12", backend.prUrl)
        assertTrue(backend.reviewMonitorActive)
        assertFalse(backend.reviewDocGenerated)
        assertNull(backend.reviewersRequested)
        assertNull(task.repoTargets[1].prUrl)
        assertTrue(taskLog.textAppendedTo(task).contains("no change needed"))
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertEquals(ExecutionState.COMPLETED, exec.state)
        assertNull(exec.claimToken)
        assertNotNull(exec.finishedAt)
        // Written onto the task as loaded again, never saved from the copy the result arrived to — nor is the run.
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
        verify(jiraClient).addMultilineCommentWithMentions(anyString(), contains("PR created in backend"), anyList())
    }

    @Test
    fun `a pull request the agent replaced takes its PR Info with it`() {
        val task = task()
        task.repoTargets[0].apply {
            prUrl = "https://github.com/acme-org/backend/pull/11"
            prState = "OPEN"
            prConflicts = true
            prUnresolvedThreads = 1
            prCiState = "FAILURE"
        }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(
            execution(task),
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos =
                    listOf(
                        AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12"),
                        AgentResultRepo(repo = "web", noChangeReason = "frontend untouched by this plan"),
                    ),
            ),
        )

        val backend = task.repoTargets[0]
        assertEquals("https://github.com/acme-org/backend/pull/12", backend.prUrl)
        assertNull(backend.prState)
        assertNull(backend.prConflicts)
        assertNull(backend.prUnresolvedThreads)
        assertNull(backend.prCiState)
    }

    @Test
    fun `a different pull request takes the agent's review summary with it`() {
        val task = task()
        task.repoTargets[0].prUrl = "https://github.com/acme-org/backend/pull/11"
        task.repoTargets[0].reviewDocFromAgent = true
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(
            execution(task),
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
            ),
        )

        assertFalse(task.repoTargets[0].reviewDocFromAgent)
    }

    @Test
    fun `a re-run on the same pull request keeps the agent's review summary`() {
        val task = task()
        task.repoTargets[0].prUrl = "https://github.com/acme-org/backend/pull/12"
        task.repoTargets[0].reviewDocFromAgent = true
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(
            execution(task),
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
            ),
        )

        assertTrue(task.repoTargets[0].reviewDocFromAgent)
    }

    @Test
    fun `a repo with neither prUrl nor noChangeReason fails the result with a 422`() {
        val task = task()
        val exec = execution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                externalResultProcessorService.process(
                    exec,
                    AgentResultRequest(
                        claimToken = "tok",
                        status = "COMPLETED",
                        repos = listOf(AgentResultRepo(repo = "backend")),
                    ),
                )
            }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, ex.statusCode)
        assertEquals(ExecutionState.CLAIMED, exec.state)
        verify(taskRepository, never()).save(task)
    }

    @Test
    fun `a FAILED result marks the phase FAILED and logs the error`() {
        val task = task()
        val exec = execution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(
            exec,
            AgentResultRequest(claimToken = "tok", status = "FAILED", error = "gradle build broke", logTail = "…the last lines…"),
        )

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertTrue(taskLog.textAppendedTo(task).contains("gradle build broke"))
        assertTrue(taskLog.textAppendedTo(task).contains("…the last lines…"))
        assertEquals(ExecutionState.FAILED, exec.state)
        assertEquals("gradle build broke", exec.error)
        verify(externalAutopilotAdvancerService, never()).advanceIfAutopilot(anyOfType(UUID::class.java))
    }

    @Test
    fun `autopilot advances after a clean external implement`() {
        val task = task()
        val exec = execution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(
            exec,
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos =
                    listOf(
                        AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12"),
                        AgentResultRepo(repo = "web", noChangeReason = "no frontend work"),
                    ),
            ),
        )

        verify(externalAutopilotAdvancerService).advanceIfAutopilot(task.id!!)
    }

    @Test
    fun `the result stops the phase clock the handoff started — on success and on failure alike`() {
        // Without this the card showed a start and no end: an external phase that plainly finished kept
        // counting. Stamped before the autopilot advance, or it would land on the phase that comes next.
        listOf("COMPLETED", "FAILED").forEach { status ->
            val task = task()
            task.phaseTimings.add(
                DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.IMPLEMENT, startedAt = Instant.now()),
            )
            `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

            externalResultProcessorService.process(
                execution(task),
                AgentResultRequest(
                    claimToken = "tok",
                    status = status,
                    repos = listOf(AgentResultRepo(repo = "backend", noChangeReason = "nothing to change")),
                    documents = listOf(implementDoc),
                    error = "boom".takeIf { status == "FAILED" },
                ),
            )

            assertNotNull(task.phaseTimings.single().completedAt, "no finish stamped for a $status result")
        }
    }

    @Test
    fun `a phase with no start is left unstamped rather than given a finish out of nowhere`() {
        // A task dispatched before the clock existed anywhere: a lone completedAt would render as a
        // duration measured from nothing, so the dash it already shows is the honest answer.
        val task = task()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(
            execution(task),
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos = listOf(AgentResultRepo(repo = "backend", noChangeReason = "nothing to change")),
            ),
        )

        assertTrue(task.phaseTimings.isEmpty())
    }

    @Test
    fun `a COMPLETED review-rework marks the comments handled via the monitor helper`() {
        val task = task()
        task.phase = DeliveryPhase.REVIEW
        val exec = execution(task, kind = ExecutionKind.REVIEW_REWORK, guidance = """{"totalComments":5,"comments":[]}""")
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(exec, AgentResultRequest(claimToken = "tok", status = "COMPLETED"))

        verify(prReviewMonitorService).completeExternalRework(task, "backend", 5, null)
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertEquals(ExecutionState.COMPLETED, exec.state)
        assertNull(exec.claimToken)
    }

    @Test
    fun `a COMPLETED review-rework hands the monitor the comments the round was queued with`() {
        val task = task()
        task.phase = DeliveryPhase.REVIEW
        val exec = execution(task, kind = ExecutionKind.REVIEW_REWORK, guidance = """{"totalComments":2,"commentIds":[7,9]}""")
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(exec, AgentResultRequest(claimToken = "tok", status = "COMPLETED"))

        verify(prReviewMonitorService).completeExternalRework(task, "backend", 2, listOf(7L, 9L))
    }

    // ── The analysis phases ──────────────────────────────────────────────────────
    // The document IS the phase here: there is no pull request to point at afterwards, so a result that
    // carries none is refused rather than quietly parked at WAITING_APPROVAL with nothing written.

    private fun analystExecution(
        task: DeliveryTask,
        phase: DeliveryPhase = DeliveryPhase.RESEARCH,
    ): PhaseExecution =
        withEntityId(
            PhaseExecution(
                taskId = task.id!!,
                kind = ExecutionKind.PHASE,
                issueKey = task.issueKey,
                repo = "backend",
                branch = "ai/CRUISE-42-x",
                phaseKey = phase.name,
                attempt = 1,
                workerId = EXTERNAL_WORKER_ID,
                state = ExecutionState.CLAIMED,
                claimToken = "tok",
                leaseExpiresAt = Instant.now().plusSeconds(600),
            ),
        ).also(::stillClaimed)

    @Test
    fun `a COMPLETED analysis result writes the documents and parks at WAITING_APPROVAL`() {
        val task = task().apply { phase = DeliveryPhase.RESEARCH }
        val exec = analystExecution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(documentWriter.write(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryPhase::class.java), ArgumentMatchers.anyList()))
            .thenReturn(listOf(WrittenDocument("backend", "research.md")))

        val response =
            externalResultProcessorService.processAnalyst(
                exec,
                AnalystResultRequest(
                    claimToken = "tok",
                    status = "COMPLETED",
                    documents = listOf(AgentDocument(repo = "backend", content = "# Overview\n…")),
                    summary = "three modules affected",
                ),
            )

        assertEquals(listOf("backend/research.md"), response.documentsSaved)
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertEquals(ExecutionState.COMPLETED, exec.state)
        assertNull(exec.claimToken)
        assertTrue(taskLog.textAppendedTo(task).contains("three modules affected"))
        verify(externalAutopilotAdvancerService).advanceIfAutopilot(task.id!!)
    }

    /** A Research that named conflicts between the sources waits for a person, exactly as a local one does. */
    @Test
    fun `a COMPLETED external RESEARCH that named conflicts holds the autopilot`() {
        val task = task().apply { phase = DeliveryPhase.RESEARCH }
        val exec = analystExecution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(documentWriter.write(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryPhase::class.java), ArgumentMatchers.anyList()))
            .thenReturn(listOf(WrittenDocument("backend", "research.md")))
        val documents = listOf(AgentDocument(repo = "backend", content = "# Overview\n…"))
        `when`(researchConflicts.afterExternalResearch(task, documents, null)).thenReturn(true)

        val response =
            externalResultProcessorService.processAnalyst(exec, AnalystResultRequest(claimToken = "tok", status = "COMPLETED", documents = documents))

        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertFalse(response.taskAdvanced)
        verify(externalAutopilotAdvancerService, never()).advanceIfAutopilot(anyOfType(UUID::class.java))
    }

    @Test
    fun `a COMPLETED external RESEARCH with no conflicts advances the autopilot as before`() {
        val task = task().apply { phase = DeliveryPhase.RESEARCH }
        val exec = analystExecution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(documentWriter.write(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryPhase::class.java), ArgumentMatchers.anyList()))
            .thenReturn(listOf(WrittenDocument("backend", "research.md")))
        val documents = listOf(AgentDocument(repo = "backend", content = "# Overview\n…"))
        `when`(researchConflicts.afterExternalResearch(task, documents, null)).thenReturn(false)

        val response =
            externalResultProcessorService.processAnalyst(exec, AnalystResultRequest(claimToken = "tok", status = "COMPLETED", documents = documents))

        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        assertFalse(response.taskAdvanced) // the advancer here is a mock, so the task stays in RESEARCH — read back, not assumed
        verify(externalAutopilotAdvancerService).advanceIfAutopilot(task.id!!)
    }

    @Test
    fun `an analysis phase other than RESEARCH is never asked about conflicts`() {
        val task = task().apply { phase = DeliveryPhase.PLAN }
        val exec = analystExecution(task, DeliveryPhase.PLAN)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(documentWriter.write(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryPhase::class.java), ArgumentMatchers.anyList()))
            .thenReturn(listOf(WrittenDocument("backend", "plan.md")))

        externalResultProcessorService.processAnalyst(
            exec,
            AnalystResultRequest(claimToken = "tok", status = "COMPLETED", documents = listOf(AgentDocument(content = "# Plan\n…"))),
        )

        verify(researchConflicts, never())
            .afterExternalResearch(anyOfType(DeliveryTask::class.java), ArgumentMatchers.anyList(), ArgumentMatchers.nullable(String::class.java))
        verify(externalAutopilotAdvancerService).advanceIfAutopilot(task.id!!)
    }

    @Test
    fun `a COMPLETED analysis result with no document is refused`() {
        val task = task().apply { phase = DeliveryPhase.PLAN }
        val exec = analystExecution(task, DeliveryPhase.PLAN)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                externalResultProcessorService.processAnalyst(exec, AnalystResultRequest(claimToken = "tok", status = "COMPLETED"))
            }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, ex.statusCode)
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        verify(executionRepository, never()).save(exec)
    }

    @Test
    fun `a FAILED analysis result fails the phase and writes nothing`() {
        val task = task().apply { phase = DeliveryPhase.DESIGN }
        val exec = analystExecution(task, DeliveryPhase.DESIGN)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val response =
            externalResultProcessorService.processAnalyst(
                exec,
                AnalystResultRequest(claimToken = "tok", status = "FAILED", error = "could not clone backend"),
            )

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertEquals("FAILED", response.phaseStatus)
        assertFalse(response.taskAdvanced)
        assertTrue(taskLog.textAppendedTo(task).contains("could not clone backend"))
        assertEquals(ExecutionState.FAILED, exec.state)
        verify(documentWriter, never()).write(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryPhase::class.java), ArgumentMatchers.anyList())
        verify(externalAutopilotAdvancerService, never()).advanceIfAutopilot(task.id!!)
    }

    /** The other endpoint would mark the phase approved with nothing written — say so instead. */
    @Test
    fun `an analysis run reported to the implement endpoint is refused with a 409`() {
        val task = task().apply { phase = DeliveryPhase.RESEARCH }
        val exec = analystExecution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                externalResultProcessorService.process(exec, AgentResultRequest(claimToken = "tok", status = "COMPLETED"))
            }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
    }

    @Test
    fun `a COMPLETED implement answers with the status the phase ended in`() {
        val task = task()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val response =
            externalResultProcessorService.process(
                execution(task),
                AgentResultRequest(
                    claimToken = "tok",
                    status = "COMPLETED",
                    documents = listOf(implementDoc),
                    repos = listOf(AgentResultRepo(repo = "backend", noChangeReason = "nothing to change")),
                ),
            )

        assertEquals("WAITING_APPROVAL", response.phaseStatus)
        // The advancer is a mock here, so the task is still in IMPLEMENT: read back, not assumed.
        assertFalse(response.taskAdvanced)
    }

    // ── IMPLEMENT's document ─────────────────────────────────────────────────────

    private fun anyWriteOnPushedBranch() =
        documentWriter.writeOnPushedBranch(
            anyOfType(DeliveryTask::class.java),
            anyOfType(DeliveryPhase::class.java),
            ArgumentMatchers.anyList(),
            ArgumentMatchers.anyList(),
        )

    @Test
    fun `the documents a COMPLETED implement carries are filed`() {
        val task = task()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(anyWriteOnPushedBranch()).thenReturn(listOf(WrittenDocument("backend", "implement.md")))

        val response =
            externalResultProcessorService.process(
                execution(task),
                AgentResultRequest(
                    claimToken = "tok",
                    status = "COMPLETED",
                    repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
                    documents = listOf(AgentDocument(repo = "backend", content = "# Executive Summary\n…")),
                    summary = "archive flow implemented",
                ),
            )

        assertEquals(listOf("backend/implement.md"), response.documentsSaved)
        assertTrue(taskLog.textAppendedTo(task).contains("archive flow implemented"))
        assertTrue(taskLog.textAppendedTo(task).contains("Documents: backend/implement.md"))
    }

    /** implement.md comes in the result; a COMPLETED IMPLEMENT without one is from an older brief, and is refused whole. */
    @Test
    fun `a completed implement result without documents is refused, and nothing is recorded`() {
        val task = task()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val refusal =
            assertThrows(ResponseStatusException::class.java) {
                externalResultProcessorService.process(
                    execution(task),
                    AgentResultRequest(
                        claimToken = "tok",
                        status = "COMPLETED",
                        repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
                    ),
                )
            }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, refusal.statusCode)
        assertTrue(refusal.reason!!.contains("implement.md"))
        assertEquals(null, task.repoTargets.first { it.repo == "backend" }.prUrl)
        verify(documentWriter, never()).writeOnPushedBranch(
            anyOfType(DeliveryTask::class.java),
            anyOfType(DeliveryPhase::class.java),
            ArgumentMatchers.anyList(),
            ArgumentMatchers.anyList(),
        )
    }

    @Test
    fun `a document for a repository outside the work order refuses the result before anything is recorded`() {
        val task = task()
        val exec = execution(task)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        doThrow(ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "\"accounting\" is not a repository of this work order"))
            .`when`(documentWriter)
            .requireInScope(ArgumentMatchers.anyList(), ArgumentMatchers.anyList())

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                externalResultProcessorService.process(
                    exec,
                    AgentResultRequest(
                        claimToken = "tok",
                        status = "COMPLETED",
                        repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
                        documents = listOf(AgentDocument(repo = "accounting", content = "?")),
                    ),
                )
            }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, ex.statusCode)
        assertNull(task.repoTargets[0].prUrl)
        assertEquals(ExecutionState.CLAIMED, exec.state)
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
        verify(taskRepository, never()).save(task)
    }

    /** A completed result whose pull requests are in no GitHub organization the portal knows writes nothing. */
    @Test
    fun `a completed implement result with no GitHub organization is refused before anything is recorded`() {
        val task = registered(task())
        val exec = execution(task)
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("")

        val refusal =
            assertThrows(IllegalStateException::class.java) {
                externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/acme/backend/pull/12"))
            }

        assertEquals(GitHubOrgName.NOT_SET, refusal.message)
        assertNull(task.repoTargets[0].prUrl)
        assertEquals(ExecutionState.CLAIMED, exec.state)
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
        verify(taskRepository, never()).save(task)
    }

    @Test
    fun `a completed review round with no GitHub organization is refused before anything is recorded`() {
        val task = task()
        val exec = reviewRound(task)
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("")

        assertThrows(IllegalStateException::class.java) {
            externalResultProcessorService.process(
                exec,
                AgentResultRequest(
                    claimToken = "tok",
                    status = "COMPLETED",
                    repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
                ),
            )
        }

        assertEquals(ExecutionState.CLAIMED, exec.state)
        verify(
            prReviewMonitorService,
            never(),
        ).completeExternalRework(anyOfType(DeliveryTask::class.java), anyString(), ArgumentMatchers.anyInt(), ArgumentMatchers.any())
        verify(reviewHandoffService, never()).requestReviewFor(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryRepoTarget::class.java))
    }

    @Test
    fun `documents sent with a FAILED implement are not filed`() {
        val task = task()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        externalResultProcessorService.process(
            execution(task),
            AgentResultRequest(
                claimToken = "tok",
                status = "FAILED",
                error = "tests red",
                documents = listOf(AgentDocument(content = "# Executive Summary\npartial")),
            ),
        )

        verify(documentWriter, never()).writeOnPushedBranch(
            anyOfType(DeliveryTask::class.java),
            anyOfType(DeliveryPhase::class.java),
            ArgumentMatchers.anyList(),
            ArgumentMatchers.anyList(),
        )
    }

    // ── A QA hand-over's answer ──────────────────────────────────────────────────

    private val handoverAnswer = JiraHandoverAnswer(whatToTestOnTopOfTheTicket = listOf("Refunds with no reason get the memo \"Refund\""))

    private fun handoverRun(task: DeliveryTask): PhaseExecution {
        task.phase = DeliveryPhase.REVIEW
        registered(task)
        return execution(task, kind = ExecutionKind.QA_HANDOVER).apply { claimedBy = "mac-1" }
    }

    @Test
    fun `a hand-over's answer is written through the hand-over, and the agent hears what landed`() {
        val task = task()
        val exec = handoverRun(task)
        val outcome = AgentHandoverOutcome(jiraWritten = true, jiraStatus = "QUEUED FOR TEST")
        `when`(jiraHandoverService.completeFromAgent(task.id!!, handoverAnswer, "mac-1")).thenReturn(outcome)

        val response =
            externalResultProcessorService.process(
                exec,
                AgentResultRequest(claimToken = "tok", status = "COMPLETED", handover = handoverAnswer),
            )

        assertEquals(outcome, response.handover)
        assertTrue(response.taskAdvanced)
        assertEquals(ExecutionState.COMPLETED, exec.state)
    }

    /** Fields that landed are not yet a task that moved: when the move after them failed, the agent is not told it did. */
    @Test
    fun `a hand-over whose fields landed but whose move failed does not say the task advanced`() {
        val task = task()
        val exec = handoverRun(task)
        val outcome =
            AgentHandoverOutcome(
                jiraWritten = true,
                jiraStatus = "Ready for review",
                error = "the fields are on the Jira issue, but the task could not move on: could not serialize access",
            )
        `when`(jiraHandoverService.completeFromAgent(task.id!!, handoverAnswer, "mac-1")).thenReturn(outcome)

        val response =
            externalResultProcessorService.process(
                exec,
                AgentResultRequest(claimToken = "tok", status = "COMPLETED", handover = handoverAnswer),
            )

        assertEquals(outcome, response.handover)
        assertFalse(response.taskAdvanced)
    }

    @Test
    fun `a COMPLETED hand-over without its lists is refused before anything happens`() {
        val task = task()
        val exec = handoverRun(task)

        val refusal =
            assertThrows(ResponseStatusException::class.java) {
                externalResultProcessorService.process(exec, AgentResultRequest(claimToken = "tok", status = "COMPLETED"))
            }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, refusal.statusCode)
        assertEquals(ExecutionState.CLAIMED, exec.state)
        verify(jiraHandoverService, never()).completeFromAgent(anyOfType(UUID::class.java), anyOfType(JiraHandoverAnswer::class.java), anyString())
    }

    @Test
    fun `a hand-over the agent could not do goes to a local session`() {
        val task = task()
        val exec = handoverRun(task)

        externalResultProcessorService.process(exec, AgentResultRequest(claimToken = "tok", status = "FAILED", error = "no access to web"))

        verify(jiraHandoverService).runLocally(task.id!!, "agent mac-1 could not hand it over: no access to web")
        assertEquals(ExecutionState.FAILED, exec.state)
    }

    @Test
    fun `a hand-over answer that comes after a Stop is not written`() {
        val task = task()
        val exec = handoverRun(task)
        // The Stop took the run back while the answer was on its way.
        val takenBack =
            execution(task, kind = ExecutionKind.QA_HANDOVER).apply {
                state = ExecutionState.ABANDONED
                claimToken = null
            }
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(takenBack))

        val response =
            externalResultProcessorService.process(
                exec,
                AgentResultRequest(claimToken = "tok", status = "COMPLETED", handover = handoverAnswer),
            )

        assertNull(response.handover)
        verify(jiraHandoverService, never()).completeFromAgent(anyOfType(UUID::class.java), anyOfType(JiraHandoverAnswer::class.java), anyString())
    }

    // ── A review round's document ────────────────────────────────────────────────

    private fun reviewRound(task: DeliveryTask): PhaseExecution {
        task.phase = DeliveryPhase.REVIEW
        task.repoTargets[0].prUrl = "https://github.com/acme-org/backend/pull/12"
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return execution(task, kind = ExecutionKind.REVIEW_REWORK, guidance = """{"totalComments":3,"comments":[]}""")
    }

    @Test
    fun `a review round's document is filed as the repository's review summary and marked the agent's`() {
        val task = task()
        val exec = reviewRound(task)
        `when`(anyWriteOnPushedBranch()).thenReturn(listOf(WrittenDocument("backend", "review.md")))
        val document = AgentDocument(content = "# Review Summary — CRUISE-42 (backend PR #12)\n…")

        val response =
            externalResultProcessorService.process(
                exec,
                AgentResultRequest(
                    claimToken = "tok",
                    status = "COMPLETED",
                    repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
                    documents = listOf(document),
                    summary = "2 fixed, 1 declined as out of scope",
                ),
            )

        assertEquals(listOf("backend/review.md"), response.documentsSaved)
        assertFalse(response.taskAdvanced)
        assertTrue(task.repoTargets[0].reviewDocFromAgent)
        verify(documentWriter).writeOnPushedBranch(task, DeliveryPhase.REVIEW, listOf(task.repoTargets[0]), listOf(document))
        assertTrue(taskLog.textAppendedTo(task).contains("2 fixed, 1 declined as out of scope"))
        assertTrue(taskLog.textAppendedTo(task).contains("fixes pushed to https://github.com/acme-org/backend/pull/12"))
        verify(prReviewMonitorService).completeExternalRework(task, "backend", 3, null)
    }

    @Test
    fun `a round that pushed nothing says why, and one with no document leaves the last summary standing`() {
        val task = task()
        val exec = reviewRound(task)

        externalResultProcessorService.process(
            exec,
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                repos = listOf(AgentResultRepo(repo = "backend", noChangeReason = "every ask was out of scope")),
            ),
        )

        assertFalse(task.repoTargets[0].reviewDocFromAgent)
        assertTrue(taskLog.textAppendedTo(task).contains("nothing pushed — every ask was out of scope"))
        verify(documentWriter, never()).writeOnPushedBranch(
            anyOfType(DeliveryTask::class.java),
            anyOfType(DeliveryPhase::class.java),
            ArgumentMatchers.anyList(),
            ArgumentMatchers.anyList(),
        )
    }

    /** A second pull request would be one nothing here ever watches — the agent is told, not ignored. */
    @Test
    fun `a round that names another pull request is refused`() {
        val task = task()
        val exec = reviewRound(task)

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                externalResultProcessorService.process(
                    exec,
                    AgentResultRequest(
                        claimToken = "tok",
                        status = "COMPLETED",
                        repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/99")),
                    ),
                )
            }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, ex.statusCode)
        assertEquals(ExecutionState.CLAIMED, exec.state)
        verify(
            prReviewMonitorService,
            never(),
        ).completeExternalRework(anyOfType(DeliveryTask::class.java), anyString(), ArgumentMatchers.anyInt(), ArgumentMatchers.any())
    }

    // ── Reviewers the agent recommends ───────────────────────────────────────────

    @Test
    fun `an implement result's recommended reviewers are stored on their repository, cleaned up`() {
        val task = registered(task())
        val fresh = laterCopyOf(task)

        externalResultProcessorService.process(
            execution(task),
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos =
                    listOf(
                        AgentResultRepo(
                            repo = "backend",
                            prUrl = "https://github.com/acme-org/backend/pull/12",
                            recommendedReviewers = "@bob, carol",
                        ),
                        AgentResultRepo(repo = "web", noChangeReason = "frontend untouched by this plan"),
                    ),
            ),
        )

        assertEquals("bob, carol", fresh.repoTargets[0].recommendedReviewers)
        assertNull(fresh.repoTargets[1].recommendedReviewers)
        // Asked when the task enters Review, after the configured reviewers: an IMPLEMENT result asks nobody.
        verify(reviewHandoffService, never()).requestReviewFor(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryRepoTarget::class.java))
    }

    @Test
    fun `an implement result's pull request is handed to the early reviewers as it is filed`() {
        val task = registered(task())

        externalResultProcessorService.process(
            execution(task),
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos =
                    listOf(
                        AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12"),
                        AgentResultRepo(repo = "web", noChangeReason = "frontend untouched by this plan"),
                    ),
            ),
        )

        verify(earlyReviewersService).requestFor(task, task.repoTargets.first { it.repo == "backend" })
        verify(earlyReviewersService, never()).requestFor(task, task.repoTargets.first { it.repo == "web" })
    }

    /** An agent on the old brief sends no recommendation at all, and must not wipe one a newer result made. */
    @Test
    fun `a result that leaves the recommendation out keeps the last one, and an empty one clears it`() {
        val task = registered(task())
        task.repoTargets[0].prUrl = "https://github.com/acme-org/backend/pull/12"
        task.repoTargets[0].recommendedReviewers = "bob"
        task.repoTargets[1].prUrl = "https://github.com/acme-org/web/pull/5"
        task.repoTargets[1].recommendedReviewers = "carol"

        externalResultProcessorService.process(
            execution(task),
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(implementDoc),
                repos =
                    listOf(
                        AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12"),
                        AgentResultRepo(
                            repo = "web",
                            prUrl = "https://github.com/acme-org/web/pull/5",
                            recommendedReviewers = " ",
                        ),
                    ),
            ),
        )

        assertEquals("bob", task.repoTargets[0].recommendedReviewers)
        assertNull(task.repoTargets[1].recommendedReviewers)
    }

    @Test
    fun `a new pull request starts without the recommendation made for the old one`() {
        val task = registered(task())
        task.repoTargets[0].prUrl = "https://github.com/acme-org/backend/pull/12"
        task.repoTargets[0].recommendedReviewers = "bob"

        externalResultProcessorService.process(execution(task), completed("backend", pr = "https://github.com/acme-org/backend/pull/13"))

        assertNull(task.repoTargets[0].recommendedReviewers)
    }

    /** Somebody a round of fixes calls for is asked when the fixes land, not ten minutes later. */
    @Test
    fun `a review round's recommendation is stored and asked at once`() {
        val task = task()
        val exec = reviewRound(task)
        task.repoTargets[0].reviewersRequested = "alice"
        var recommendedWhenAsked: String? = null
        doAnswer {
            recommendedWhenAsked = task.repoTargets[0].recommendedReviewers
            null
        }.`when`(reviewHandoffService).requestReviewFor(task, task.repoTargets[0])

        externalResultProcessorService.process(
            exec,
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                repos =
                    listOf(
                        AgentResultRepo(
                            repo = "backend",
                            prUrl = "https://github.com/acme-org/backend/pull/12",
                            recommendedReviewers = "alice, carol",
                        ),
                    ),
            ),
        )

        assertEquals("alice, carol", recommendedWhenAsked)
        assertEquals("alice, carol", task.repoTargets[0].recommendedReviewers)
    }

    // ── Guards, start-overs and review-round status ──────────────────────────────

    /** What every COMPLETED implement result carries: its implement.md, which is refused missing. */
    private val implementDoc = AgentDocument(content = "# Executive Summary\nDone.")

    private fun completed(
        repo: String,
        pr: String? = null,
        noChange: String? = null,
    ) = AgentResultRequest(
        claimToken = "tok",
        status = "COMPLETED",
        repos = listOf(AgentResultRepo(repo = repo, prUrl = pr, noChangeReason = noChange)),
        documents = listOf(implementDoc),
    )

    private fun registered(task: DeliveryTask): DeliveryTask = task.also { `when`(taskRepository.findById(it.id!!)).thenReturn(Optional.of(it)) }

    @Test
    fun `a result for a phase the task has left is refused`() {
        val task = registered(task().apply { phase = DeliveryPhase.PLAN })
        val exec = execution(task)

        val e =
            assertThrows(
                ResponseStatusException::class.java,
            ) { externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/o/backend/pull/1")) }

        assertEquals(HttpStatus.CONFLICT, e.statusCode)
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
        // Closed on the way out: left claimed, its lease would requeue it as open work nothing ever takes.
        assertEquals(ExecutionState.ABANDONED, exec.state)
        assertNull(exec.claimToken)
    }

    @Test
    fun `a rework naming another pull request is refused before anything is recorded`() {
        val task = registered(task())
        task.repoTargets.first().prUrl = "https://github.com/o/backend/pull/1"
        val exec = execution(task).apply { mode = ExecutionMode.FULL_REWORK }

        val e =
            assertThrows(
                ResponseStatusException::class.java,
            ) { externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/o/backend/pull/2")) }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, e.statusCode)
        assertEquals("https://github.com/o/backend/pull/1", task.repoTargets.first().prUrl)
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
    }

    @Test
    fun `a start-over's result restores the branch's documents, marks every comment handled and clears the mark`() {
        val task = registered(task())
        val target =
            task.repoTargets.first().apply {
                prUrl = "https://github.com/o/backend/pull/1"
                attemptDiscarded = true
            }
        val exec = execution(task).apply { mode = ExecutionMode.FULL_REWORK }

        externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/o/backend/pull/1"))

        verify(documentWriter).ensureOnBranch(task, target, mapOf("plan.md" to "# P"), listOf("review.md"))
        verify(prReviewMonitorService).markAllCommentsHandled(task, target)
        assertFalse(target.attemptDiscarded)
        assertEquals("https://github.com/o/backend/pull/1", target.prUrl)
    }

    @Test
    fun `a start-over that needs no change in a repository stops tracking its pull request`() {
        val task = registered(task())
        val target =
            task.repoTargets.first().apply {
                prUrl = "https://github.com/o/backend/pull/1"
                attemptDiscarded = true
                reviewMonitorActive = true
                prState = "OPEN"
                prCiState = "FAILURE"
            }
        val exec = execution(task).apply { mode = ExecutionMode.FULL_REWORK }

        externalResultProcessorService.process(exec, completed("backend", noChange = "the new plan needs nothing here"))

        assertNull(target.prUrl)
        assertFalse(target.reviewMonitorActive)
        assertFalse(target.attemptDiscarded)
        assertNull(target.prState)
        assertNull(target.prCiState)
    }

    @Test
    fun `an operator's review round leaves the comment watermark alone`() {
        val task = registered(task().apply { phase = DeliveryPhase.REVIEW })
        task.repoTargets.first().prUrl = "https://github.com/o/backend/pull/1"
        val exec =
            execution(task, ExecutionKind.REVIEW_REWORK, guidance = "{\"totalComments\":0}").apply {
                payloadFeedback = "{\"source\":\"OPERATOR\",\"text\":\"rename it\"}"
            }

        externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/o/backend/pull/1"))

        verify(
            prReviewMonitorService,
            never(),
        ).completeExternalRework(anyOfType(DeliveryTask::class.java), anyString(), anyInt(), ArgumentMatchers.any())
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
    }

    @Test
    fun `a round finishing while another repository's round is open keeps the task running`() {
        val task = registered(task().apply { phase = DeliveryPhase.REVIEW })
        task.repoTargets.first().prUrl = "https://github.com/o/backend/pull/1"
        val exec = execution(task, ExecutionKind.REVIEW_REWORK)
        val other =
            withEntityId(
                PhaseExecution(
                    taskId = task.id,
                    kind = ExecutionKind.REVIEW_REWORK,
                    issueKey = task.issueKey,
                    repo = "web",
                    phaseKey = "REVIEW",
                    workerId = EXTERNAL_WORKER_ID,
                    state = ExecutionState.CLAIMED,
                ),
            )
        `when`(
            executionRepository.findByTaskIdAndWorkerIdAndStateIn(
                task.id!!,
                EXTERNAL_WORKER_ID,
                listOf(ExecutionState.PENDING, ExecutionState.CLAIMED),
            ),
        ).thenReturn(listOf(exec, other))

        externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/o/backend/pull/1"))

        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
    }

    @Test
    fun `a failed round fails the phase when nothing else is open`() {
        val task = registered(task().apply { phase = DeliveryPhase.REVIEW })
        val exec = execution(task, ExecutionKind.REVIEW_REWORK)

        externalResultProcessorService.process(exec, AgentResultRequest(claimToken = "tok", status = "FAILED", error = "tests would not pass"))

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
    }

    // ── Written onto the task as it is once the result is filed ──────────────────
    // Filing a result takes seconds — documents committed on GitHub, Jira comments, reviewers asked again — and the copy
    // loaded when it arrived used to be saved after all of that, writing every field it held back over the task.

    /**
     * The task as it is by the time the result is written: another copy of [task], with the same id, phase, status and
     * pull requests. The result's own load answers [task]; every load after it answers this copy.
     */
    private fun laterCopyOf(task: DeliveryTask): DeliveryTask {
        val copy = withEntityIdOf(task, DeliveryTask(issueKey = task.issueKey, phase = task.phase, phaseStatus = task.phaseStatus))
        copy.repoTargets =
            task.repoTargets
                .map { DeliveryRepoTarget(taskId = task.id!!, repo = it.repo, branch = it.branch, prUrl = it.prUrl) }
                .toMutableList()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task), Optional.of(copy))
        return copy
    }

    private fun <T : Any> withEntityIdOf(
        source: Any,
        entity: T,
    ): T {
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(entity, idField.get(source))
        return entity
    }

    @Test
    fun `an implement result lands on the task as it is once its documents are filed`() {
        val task = task()
        val exec = execution(task)
        val fresh = laterCopyOf(task)
        // Meanwhile: the Jira sync mirrored the labels, and somebody switched the autopilot on.
        fresh.jiraLabels = "AI"
        fresh.autopilot = true

        val response = externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/acme-org/backend/pull/12"))

        val backend = fresh.repoTargets.first { it.repo == "backend" }
        assertEquals("https://github.com/acme-org/backend/pull/12", backend.prUrl)
        assertTrue(backend.reviewMonitorActive)
        assertEquals(PhaseStatus.WAITING_APPROVAL, fresh.phaseStatus)
        assertEquals("AI", fresh.jiraLabels)
        assertTrue(fresh.autopilot)
        assertEquals("WAITING_APPROVAL", response.phaseStatus)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    /**
     * The answers owed on a pull request and the CI-fix sessions spent on it are about that pull request. A result naming
     * another one clears them on the copy it arrived to, which is never saved: the clear has to reach the task as it is.
     */
    @Test
    fun `a pull request the agent replaced takes its owed answers and CI-fix count with it, on the task as it is`() {
        val task = task()
        task.repoTargets[0].apply {
            prUrl = "https://github.com/acme-org/backend/pull/11"
            reviewOwedCommentIds = "5,6"
            ciFixAttempts = 2
        }
        val exec = execution(task)
        val fresh = laterCopyOf(task)
        fresh.repoTargets[0].apply {
            reviewOwedCommentIds = "5,6"
            ciFixAttempts = 2
        }

        externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/acme-org/backend/pull/12"))

        val backend = fresh.repoTargets.first { it.repo == "backend" }
        assertEquals("https://github.com/acme-org/backend/pull/12", backend.prUrl)
        assertNull(backend.reviewOwedCommentIds)
        assertEquals(0, backend.ciFixAttempts)
    }

    /** A start-over's code is thrown away, and so are the answers owed on it: cleared on the task as it is, too. */
    @Test
    fun `the answers a start-over no longer owes are cleared on the task as it is`() {
        val task = task()
        task.repoTargets.first().apply {
            prUrl = "https://github.com/o/backend/pull/1"
            attemptDiscarded = true
            reviewOwedCommentIds = "7"
        }
        val exec = execution(task).apply { mode = ExecutionMode.FULL_REWORK }
        val fresh = laterCopyOf(task)
        fresh.repoTargets.first().apply {
            attemptDiscarded = true
            reviewOwedCommentIds = "7"
        }
        // What the monitor's helper does on the copy it is handed: nothing is owed on the code that was thrown away.
        doAnswer {
            (it.arguments[1] as DeliveryRepoTarget).reviewOwedCommentIds = null
            null
        }.`when`(prReviewMonitorService)
            .markAllCommentsHandled(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryRepoTarget::class.java))

        externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/o/backend/pull/1"))

        val backend = fresh.repoTargets.first()
        assertNull(backend.reviewOwedCommentIds)
        assertFalse(backend.attemptDiscarded)
    }

    @Test
    fun `a result that arrives after a Stop records what the agent did and leaves the Stop standing`() {
        val task = task()
        val exec = execution(task)
        val fresh = laterCopyOf(task)
        fresh.phaseStatus = PhaseStatus.FAILED

        val response = externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/acme-org/backend/pull/12"))

        assertEquals(PhaseStatus.FAILED, fresh.phaseStatus)
        assertEquals("https://github.com/acme-org/backend/pull/12", fresh.repoTargets.first { it.repo == "backend" }.prUrl)
        assertEquals("FAILED", response.phaseStatus)
        assertTrue(taskLog.textAppendedTo(fresh).contains("came after the task changed"))
        verify(externalAutopilotAdvancerService, never()).advanceIfAutopilot(anyOfType(UUID::class.java))
    }

    /** [exec] as a Stop leaves it in the database: abandoned, with no claim left and the Stop's reason. */
    private fun takenBack(exec: PhaseExecution): PhaseExecution =
        withEntityIdOf(
            exec,
            PhaseExecution(
                taskId = exec.taskId,
                kind = exec.kind,
                issueKey = exec.issueKey,
                phaseKey = exec.phaseKey,
                workerId = EXTERNAL_WORKER_ID,
                state = ExecutionState.ABANDONED,
                error = "stopped by the operator",
                finishedAt = Instant.parse("2026-10-05T10:00:00Z"),
            ),
        )

    /** Stopped and started again while the result was being filed: the task is RUNNING, but not for this run. */
    @Test
    fun `a result for a run taken back meanwhile does not end the phase that runs now`() {
        val task = task()
        val exec = execution(task)
        val fresh = laterCopyOf(task)
        val takenBack = takenBack(exec)
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(takenBack))

        externalResultProcessorService.process(exec, completed("backend", pr = "https://github.com/acme-org/backend/pull/12"))

        assertEquals(PhaseStatus.RUNNING, fresh.phaseStatus)
        verify(externalAutopilotAdvancerService, never()).advanceIfAutopilot(anyOfType(UUID::class.java))
        // The run stays as the Stop left it: the result's ending is not written over it, from the copy it arrived to or
        // otherwise.
        assertEquals(ExecutionState.ABANDONED, takenBack.state)
        assertEquals("stopped by the operator", takenBack.error)
        assertEquals(Instant.parse("2026-10-05T10:00:00Z"), takenBack.finishedAt)
        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
    }

    /**
     * The Stop lands after the result has ended the phase and before the run is closed: the phase ended while the run was
     * still claimed, but the run itself is the Stop's by then, and stays abandoned.
     */
    @Test
    fun `a run taken back after its result ended the phase stays abandoned`() {
        val task = registered(task())
        val exec = execution(task)
        val takenBack = takenBack(exec)
        // Still claimed when the result is written onto the task; taken back by the time the run is closed.
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec), Optional.of(takenBack))

        externalResultProcessorService.process(exec, AgentResultRequest(claimToken = "tok", status = "FAILED", error = "tests would not pass"))

        assertEquals(PhaseStatus.FAILED, task.phaseStatus)
        assertEquals(ExecutionState.ABANDONED, takenBack.state)
        assertEquals("stopped by the operator", takenBack.error)
        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
    }

    @Test
    fun `a review round's result lands on the task as it is once the reviewers are asked again`() {
        val task = task()
        val exec = reviewRound(task)
        val fresh = laterCopyOf(task)
        fresh.jiraLabels = "AI"
        `when`(anyWriteOnPushedBranch()).thenReturn(listOf(WrittenDocument("backend", "review.md")))
        // What the monitor's helper records on the copy it is handed: the comments the round answered.
        Mockito
            .doAnswer { (it.arguments[0] as DeliveryTask).repoTargets.first().reviewCommentsHandled = 3 }
            .`when`(prReviewMonitorService)
            .completeExternalRework(anyOfType(DeliveryTask::class.java), anyString(), anyInt(), ArgumentMatchers.any())

        externalResultProcessorService.process(
            exec,
            AgentResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                repos = listOf(AgentResultRepo(repo = "backend", prUrl = "https://github.com/acme-org/backend/pull/12")),
                documents = listOf(AgentDocument(content = "# Review Summary")),
            ),
        )

        val first = fresh.repoTargets.first()
        assertTrue(first.reviewDocFromAgent)
        assertEquals(3, first.reviewCommentsHandled)
        assertEquals(PhaseStatus.WAITING_APPROVAL, fresh.phaseStatus)
        assertEquals("AI", fresh.jiraLabels)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `an analysis result lands on the task as it is once its documents are written`() {
        val task = task().apply { phase = DeliveryPhase.RESEARCH }
        val exec = analystExecution(task)
        val fresh = laterCopyOf(task)
        fresh.jiraLabels = "AI"
        `when`(documentWriter.write(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryPhase::class.java), ArgumentMatchers.anyList()))
            .thenReturn(listOf(WrittenDocument("backend", "research.md")))

        externalResultProcessorService.processAnalyst(
            exec,
            AnalystResultRequest(
                claimToken = "tok",
                status = "COMPLETED",
                documents = listOf(AgentDocument(repo = "backend", content = "# Overview")),
            ),
        )

        assertEquals(PhaseStatus.WAITING_APPROVAL, fresh.phaseStatus)
        assertEquals("AI", fresh.jiraLabels)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `an analysis result that arrives after a Stop leaves the Stop standing and advances nothing`() {
        val task = task().apply { phase = DeliveryPhase.RESEARCH }
        val exec = analystExecution(task)
        val fresh = laterCopyOf(task)
        fresh.phaseStatus = PhaseStatus.FAILED
        `when`(documentWriter.write(anyOfType(DeliveryTask::class.java), anyOfType(DeliveryPhase::class.java), ArgumentMatchers.anyList()))
            .thenReturn(listOf(WrittenDocument("backend", "research.md")))

        val response =
            externalResultProcessorService.processAnalyst(
                exec,
                AnalystResultRequest(
                    claimToken = "tok",
                    status = "COMPLETED",
                    documents = listOf(AgentDocument(repo = "backend", content = "# Overview")),
                ),
            )

        assertEquals(PhaseStatus.FAILED, fresh.phaseStatus)
        assertEquals("FAILED", response.phaseStatus)
        assertFalse(response.taskAdvanced)
        verify(externalAutopilotAdvancerService, never()).advanceIfAutopilot(anyOfType(UUID::class.java))
    }
}
