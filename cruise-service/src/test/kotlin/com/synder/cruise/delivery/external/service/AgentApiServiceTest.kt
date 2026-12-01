package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionMode
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentClaimResponse
import com.synder.cruise.delivery.dto.AgentLeasePayload
import com.synder.cruise.delivery.dto.AgentResultRequest
import com.synder.cruise.delivery.dto.AgentResultResponse
import com.synder.cruise.delivery.dto.AgentRulesPayload
import com.synder.cruise.delivery.dto.AgentTaskPayload
import com.synder.cruise.delivery.dto.AnalystResultRequest
import com.synder.cruise.delivery.dto.QaAgentResultRequest
import com.synder.cruise.delivery.external.AgentClaimPayloadBuilder
import com.synder.cruise.delivery.external.QaAgentActivity
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.service.JiraImageStore
import com.synder.cruise.delivery.service.JiraImages
import com.synder.cruise.delivery.service.activityAppendsTo
import com.synder.cruise.delivery.service.appendedTo
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentApiServiceTest {
    @Mock lateinit var executionRepository: PhaseExecutionRepository

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var agentRepository: DeliveryAgentRepository

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var payloadBuilder: AgentClaimPayloadBuilder

    @Mock lateinit var externalResultProcessorService: ExternalResultProcessorService

    @Mock lateinit var jiraImageStore: JiraImageStore

    // What a QA report does is QaAgentServiceTest's subject; here it only has to record whether the gates
    // in front of it let the call through.
    @Mock lateinit var qaAgentService: QaAgentService

    private lateinit var agentApiService: AgentApiService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    private val qaActivity = QaAgentActivity()

    @BeforeEach
    fun setUp() {
        agentApiService =
            AgentApiService(
                executionRepository,
                taskRepository,
                agentRepository,
                settings,
                payloadBuilder,
                externalResultProcessorService,
                jiraImageStore,
                qaAgentService,
                taskLog,
                qaActivity = qaActivity,
            )
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("implement-bot-1", null, listOf(SimpleGrantedAuthority("ROLE_AGENT")))
        `when`(agentRepository.findByName("implement-bot-1"))
            .thenReturn(DeliveryAgent(name = "implement-bot-1", ownerEmail = "kate@acme.example", phases = "IMPLEMENT"))
        `when`(settings.getInt(anyString(), anyInt())).thenAnswer { it.arguments[1] }
        `when`(executionRepository.save(anyOfType(PhaseExecution::class.java))).thenAnswer { it.arguments[0] }
    }

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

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
        task.summary = "Fix the totals"
        task.repoTargets = mutableListOf(DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "ai/CRUISE-42-x"))
        return task
    }

    private fun execution(
        state: ExecutionState = ExecutionState.PENDING,
        kind: ExecutionKind = ExecutionKind.PHASE,
        claimToken: String? = null,
        taskId: UUID = UUID.randomUUID(),
        phaseKey: String = DeliveryPhase.IMPLEMENT.name,
    ): PhaseExecution =
        withEntityId(
            PhaseExecution(
                taskId = taskId,
                kind = kind,
                issueKey = "CRUISE-42",
                repo = "backend",
                branch = "ai/CRUISE-42-x",
                phaseKey = phaseKey,
                attempt = 1,
                workerId = EXTERNAL_WORKER_ID,
                state = state,
                claimToken = claimToken,
                leaseExpiresAt = claimToken?.let { Instant.now().plusSeconds(600) },
            ),
        )

    private fun claimResponse(exec: PhaseExecution): AgentClaimResponse =
        AgentClaimResponse(
            executionId = exec.id!!,
            attempt = exec.attempt,
            kind = "IMPLEMENT",
            task = AgentTaskPayload(UUID.randomUUID(), "CRUISE-42", "Fix the totals", "kate@acme.example"),
            repos = emptyList(),
            jira = null,
            rules =
                AgentRulesPayload(
                    tddRequired = true,
                    prTitleFormat = "{issueKey} [AI]: {description}",
                    prMaxFilesBackend = 20,
                    prMaxLinesBackend = 1000,
                    prMaxFilesFrontend = 50,
                    documentName = "implement.md",
                ),
            lease = AgentLeasePayload("tok", Instant.now().plusSeconds(7200), 600),
        )

    @Test
    fun `available lists only PENDING external of the requested kind`() {
        val exec = execution()
        val task = task()
        `when`(
            executionRepository.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(
                ExecutionState.PENDING,
                EXTERNAL_WORKER_ID,
                ExecutionKind.PHASE,
            ),
        ).thenReturn(listOf(exec))
        `when`(taskRepository.findById(exec.taskId!!)).thenReturn(Optional.of(task))

        val listed = agentApiService.availableImplement()

        assertEquals(1, listed.size)
        assertEquals(exec.id, listed[0].executionId)
        assertEquals("CRUISE-42", listed[0].issueKey)
        assertEquals("Fix the totals", listed[0].summary)
        assertEquals(listOf("backend"), listed[0].repos)
    }

    /** A phase that reads the snapshot of its task's sources is not offered while that snapshot is being collected. */
    @Test
    fun `a run waiting for its task's snapshot is not offered, the others are`() {
        val waiting = execution()
        val other = execution()
        val task = task()
        `when`(
            executionRepository.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(
                ExecutionState.PENDING,
                EXTERNAL_WORKER_ID,
                ExecutionKind.PHASE,
            ),
        ).thenReturn(listOf(waiting, other))
        `when`(taskRepository.findById(waiting.taskId!!)).thenReturn(Optional.of(task))
        `when`(taskRepository.findById(other.taskId!!)).thenReturn(Optional.of(task()))
        val reading =
            Mockito.mock(SnapshotReadingService::class.java) { call ->
                if (call.method.name == "holdsBack") call.arguments[0] === task else null
            }
        agentApiService =
            AgentApiService(
                executionRepository,
                taskRepository,
                agentRepository,
                settings,
                payloadBuilder,
                externalResultProcessorService,
                jiraImageStore,
                qaAgentService,
                taskLog,
                reading,
            )

        assertThat(agentApiService.availableImplement().map { it.executionId }).containsExactly(other.id)
    }

    @Test
    fun `an agent without the phase gets 403 on listing and on claim`() {
        `when`(agentRepository.findByName("implement-bot-1"))
            .thenReturn(DeliveryAgent(name = "implement-bot-1", ownerEmail = "kate@acme.example", phases = "TESTING"))
        val exec = execution()
        `when`(executionRepository.findByIdForUpdate(exec.id!!)).thenReturn(exec)

        val listEx = assertThrows(ResponseStatusException::class.java) { agentApiService.availableImplement() }
        val claimEx = assertThrows(ResponseStatusException::class.java) { agentApiService.claim(exec.id!!) }

        assertEquals(HttpStatus.FORBIDDEN, listEx.statusCode)
        assertEquals(HttpStatus.FORBIDDEN, claimEx.statusCode)
    }

    @Test
    fun `claim flips PENDING to CLAIMED, stamps claimedBy, mints a token and a lease`() {
        val exec = execution()
        `when`(executionRepository.findByIdForUpdate(exec.id!!)).thenReturn(exec)
        `when`(payloadBuilder.build(exec)).thenReturn(claimResponse(exec))

        val response = agentApiService.claim(exec.id!!)

        assertEquals(ExecutionState.CLAIMED, exec.state)
        assertEquals("implement-bot-1", exec.claimedBy)
        assertNotNull(exec.claimToken)
        assertNotNull(exec.leaseExpiresAt)
        assertTrue(exec.leaseExpiresAt!!.isAfter(Instant.now()))
        assertNotNull(exec.startedAt)
        assertEquals(exec.id, response.executionId)
        verify(executionRepository).save(exec)
    }

    @Test
    fun `claiming a non-PENDING row is a 409`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        `when`(executionRepository.findByIdForUpdate(exec.id!!)).thenReturn(exec)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.claim(exec.id!!) }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
    }

    /**
     * One statement on the lease alone, guarded by the claim: the run is not read first, so no copy of it is written back
     * over a Stop that took it back meanwhile.
     */
    @Test
    fun `heartbeat with the live token moves the lease on in one statement and saves nothing`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        `when`(
            executionRepository.extendLease(eqTo(exec.id!!), eqTo("tok"), anyOfType(Instant::class.java), anyOfType(Instant::class.java)),
        ).thenReturn(1)
        val before = Instant.now()

        agentApiService.heartbeat(exec.id!!, "tok")

        val until = ArgumentCaptor.forClass(Instant::class.java)
        verify(executionRepository).extendLease(eqTo(exec.id!!), eqTo("tok"), until.capture() ?: Instant.EPOCH, anyOfType(Instant::class.java))
        assertFalse(until.value.isBefore(before.plus(120, ChronoUnit.MINUTES)), "the lease runs the setting's 120 minutes from now")
        verify(executionRepository, never()).findById(anyOfType(UUID::class.java))
        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
    }

    /** Another claim's token, a run a Stop took back, a run that ended or none at all: the answer a stale claim gets. */
    @Test
    fun `heartbeat on a run that is no longer that claim's is a 409 for a stale claim`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        `when`(
            executionRepository.extendLease(eqTo(exec.id!!), eqTo("other"), anyOfType(Instant::class.java), anyOfType(Instant::class.java)),
        ).thenReturn(0)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.heartbeat(exec.id!!, "other") }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        assertEquals("stale claim", ex.reason)
        verify(executionRepository, never()).save(anyOfType(PhaseExecution::class.java))
    }

    /** An agent streams its log in chunks for the whole run: each is one statement on the row, nothing loaded or saved. */
    @Test
    fun `log appends to the task log and moves its activity time`() {
        val task = task()
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok", taskId = task.id!!)
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))

        agentApiService.appendLog(exec.id!!, "tok", "agent says hi\n")

        assertEquals(listOf("agent says hi\n"), taskLog.activityAppendsTo(task))
        verify(taskRepository, never()).findById(task.id!!)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `a result with a stale token is a 409`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentApiService.result(exec.id!!, AgentResultRequest(claimToken = "other", status = "COMPLETED"))
            }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        verify(externalResultProcessorService, never()).process(anyOfType(PhaseExecution::class.java), anyOfType(AgentResultRequest::class.java))
    }

    @Test
    fun `a repeated result for a finished execution is a quiet success`() {
        val exec = execution(state = ExecutionState.COMPLETED, claimToken = null)
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))

        val response = agentApiService.result(exec.id!!, AgentResultRequest(claimToken = "tok", status = "COMPLETED"))

        assertTrue(response.documentsSaved.isEmpty())
        assertEquals("COMPLETED", response.phaseStatus)
        verify(externalResultProcessorService, never()).process(anyOfType(PhaseExecution::class.java), anyOfType(AgentResultRequest::class.java))
    }

    @Test
    fun `a live result reaches the processor and its answer goes back to the agent`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))
        val request = AgentResultRequest(claimToken = "tok", status = "COMPLETED")
        val answer = AgentResultResponse(documentsSaved = listOf("backend/implement.md"), phaseStatus = "WAITING_APPROVAL", taskAdvanced = false)
        `when`(externalResultProcessorService.process(exec, request)).thenReturn(answer)

        assertEquals(answer, agentApiService.result(exec.id!!, request))
    }

    @Test
    fun `a claimed execution resolves its attachment file by index`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        exec.claimedBy = "implement-bot-1"
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))
        val project =
            Files
                .createTempDirectory("attachments")
                .toFile()
        val scratch = File(project, ".jira-scratch/ACME-1").apply { mkdirs() }
        val files = listOf("0-mock.png", "2-later.png").map { File(scratch, it).apply { writeText(it) } }
        `when`(jiraImageStore.projectRoot()).thenReturn(project)
        `when`(jiraImageStore.download(anyString(), anyString(), anyString()))
            .thenReturn(JiraImages(paths = files.map { it.absolutePath }, listed = 3, listFailed = false))

        val first = agentApiService.attachment(exec.id!!, 0)
        assertEquals("0-mock.png", first.name)
        assertEquals("0-mock.png", first.stream.use { it.readBytes().decodeToString() })
        assertEquals("2-later.png", agentApiService.attachment(exec.id!!, 2).name)

        // A link a session left in the attachments' directory is never served (AgentFiles).
        Files
            .delete(files[1].toPath())
        Files
            .createSymbolicLink(
                files[1].toPath(),
                Path
                    .of("/etc/hosts"),
            )
        assertThrows(ResponseStatusException::class.java) { agentApiService.attachment(exec.id!!, 2) }
        project.deleteRecursively()
    }

    @Test
    fun `an attachment index that was never downloaded is a 404`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        exec.claimedBy = "implement-bot-1"
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))
        `when`(jiraImageStore.download(anyString(), anyString(), anyString()))
            .thenReturn(JiraImages(paths = listOf("/tmp/scratch/0-mock.png"), listed = 1, listFailed = false))

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.attachment(exec.id!!, 5) }

        assertEquals(HttpStatus.NOT_FOUND, ex.statusCode)
    }

    @Test
    fun `an attachment of an execution claimed by another agent is a 409`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        exec.claimedBy = "someone-else"
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.attachment(exec.id!!, 0) }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
    }

    // --- The QA report, which names its own phase in the path ---

    private fun qaTask(phase: DeliveryPhase): DeliveryTask =
        withEntityId(DeliveryTask(issueKey = "CRUISE-42", phase = phase, phaseStatus = PhaseStatus.WAITING_APPROVAL))

    private fun servesQa(phases: String) {
        `when`(agentRepository.findByName("implement-bot-1"))
            .thenReturn(DeliveryAgent(name = "implement-bot-1", ownerEmail = "kate@acme.example", phases = phases))
    }

    private val passed = QaAgentResultRequest(resolution = "PASSED")

    @Test
    fun `a report on the phase the task is in reaches the QA service`() {
        servesQa("TESTING")
        val task = qaTask(DeliveryPhase.TESTING)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        agentApiService.qaResult(task.id!!, DeliveryPhase.TESTING, passed)

        verify(qaAgentService).submitResult(task.id!!, passed)
    }

    @Test
    fun `reporting on a phase the agent does not serve is a 403`() {
        servesQa("PREPARATION")
        val task = qaTask(DeliveryPhase.TESTING)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaResult(task.id!!, DeliveryPhase.TESTING, passed) }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        // The registry is checked before the lookup, so a refused agent learns nothing about which ids exist.
        verify(taskRepository, never()).findById(anyOfType(UUID::class.java))
    }

    @Test
    fun `an unknown task is a 404`() {
        servesQa("TESTING")
        val id = UUID.randomUUID()
        `when`(taskRepository.findById(id)).thenReturn(Optional.empty())

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaResult(id, DeliveryPhase.TESTING, passed) }

        assertEquals(HttpStatus.NOT_FOUND, ex.statusCode)
    }

    /**
     * The case the path parameter exists for: a person approved Testing while the agent was still testing, so
     * the verdict is about a phase that is over. Recorded against TEST_RESULT it would look like a report
     * nobody wrote and would hide the task from the queue for the phase it is actually in.
     */
    @Test
    fun `a report naming a phase the task has already left is a 409 that names both`() {
        servesQa("TESTING,TEST_RESULT")
        val task = qaTask(DeliveryPhase.TEST_RESULT)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaResult(task.id!!, DeliveryPhase.TESTING, passed) }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        assertTrue(ex.reason!!.contains("TEST_RESULT"), "the phase the task is in")
        assertTrue(ex.reason!!.contains("TESTING"), "and the phase the agent reported on")
        verify(qaAgentService, never()).submitResult(anyOfType(UUID::class.java), anyOfType(QaAgentResultRequest::class.java))
    }

    // --- The QA agent's log and heartbeat, which name no phase: the task's own is checked ---

    private fun qaTaskIn(
        phase: DeliveryPhase,
        handedOver: Boolean = false,
    ): DeliveryTask {
        val task = qaTask(phase)
        if (handedOver) task.qaHandedOverAt = Instant.now()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    /** The agent's lines go through the IMPLEMENT log's writer, each marked as its own, and are no session's activity. */
    @Test
    fun `a QA agent's log lines reach the task log marked as the agent's`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)

        agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 1, "environment is up\nsigned in as qa+12\n")

        assertThat(taskLog.appendedTo(task))
            .containsExactly("[QA agent implement-bot-1] environment is up\n[QA agent implement-bot-1] signed in as qa+12\n")
        assertThat(taskLog.activityAppendsTo(task)).describedAs("a QA rework's silence stays the watchdog's to measure").isEmpty()
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `a QA log chunk sent again with the same seq is written once`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)

        agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 7, "checking the CSV export\n")
        agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 7, "checking the CSV export\n")
        agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 8, "CSV export: empty over 1k rows\n")

        assertThat(taskLog.appendedTo(task)).containsExactly(
            "[QA agent implement-bot-1] checking the CSV export\n",
            "[QA agent implement-bot-1] CSV export: empty over 1k rows\n",
        )
    }

    @Test
    fun `a QA log chunk that could not be written is written on its retry`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)
        Mockito
            .doThrow(IllegalStateException("database unavailable"))
            .doCallRealMethod()
            .`when`(taskLog)
            .append(task.id!!, "[QA agent implement-bot-1] up\n", false)

        assertThrows(IllegalStateException::class.java) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 3, "up\n") }
        agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 3, "up\n")

        Mockito.verify(taskRepository).appendLog(task.id!!, "[QA agent implement-bot-1] up\n")
    }

    /** The mark every line of implement-bot-1's chunks gets, and its line break: what the cap counts on top of the text. */
    private val markBytes = "[QA agent implement-bot-1] ".length + 1

    /** The cap is on what lands in the row: bytes of UTF-8 with the marks, so 64 KB of "é" is half as many characters. */
    @Test
    fun `a QA log chunk of up to 64 KB as written is written, and a byte more is a 413 that writes nothing and keeps its seq free`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)
        val fits = "x".repeat(QaAgentActivity.CHUNK_MAX_BYTES - markBytes)
        val oneByteOver = "é".repeat((QaAgentActivity.CHUNK_MAX_BYTES - markBytes) / 2) + "x"

        agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 1, fits)
        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 2, oneByteOver) }

        assertEquals(HttpStatus.CONTENT_TOO_LARGE, ex.statusCode)
        assertEquals(
            "a log chunk may be at most 64 KB as written — 65536 bytes of UTF-8, counting the \"[QA agent implement-bot-1] \" " +
                "before each line — and this one comes to 65537; send it in smaller chunks. Nothing of it was written, and its seq is free",
            ex.reason,
        )
        assertThat(taskLog.appendedTo(task)).containsExactly("[QA agent implement-bot-1] $fits\n")
        agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 2, "the same step, shorter\n")
        assertThat(taskLog.appendedTo(task)).describedAs("seq 2 was not taken by the refused chunk").hasSize(2)
    }

    /** 20 KB of one-character lines would be some 600 KB in the row once every line carries the agent's mark. */
    @Test
    fun `many short lines are measured with their marks`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)

        val ex =
            assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 1, "x\n".repeat(10_000)) }

        assertEquals(HttpStatus.CONTENT_TOO_LARGE, ex.statusCode)
        assertTrue(ex.reason!!.contains("comes to ${10_000 * (markBytes + 1)}"))
        assertThat(taskLog.appendedTo(task)).isEmpty()
    }

    @Test
    fun `a phase takes 2 MB of its agents' log lines as written, then a 413 says its budget is used up`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)
        val full = "x".repeat(QaAgentActivity.CHUNK_MAX_BYTES - markBytes)
        val chunks = (QaAgentActivity.PHASE_BUDGET_BYTES / QaAgentActivity.CHUNK_MAX_BYTES).toLong()
        (1L..chunks).forEach { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, it, full) }

        val ex =
            assertThrows(
                ResponseStatusException::class.java,
            ) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, chunks + 1, "one more line\n") }

        assertEquals(HttpStatus.CONTENT_TOO_LARGE, ex.statusCode)
        assertTrue(ex.reason!!.startsWith("this phase's log budget is used up — CRUISE-42's TESTING takes 2 MB"))
        assertThat(taskLog.appendedTo(task)).hasSize(chunks.toInt())
    }

    @Test
    fun `an empty QA log chunk is a 400`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 1, "") }

        assertEquals(HttpStatus.BAD_REQUEST, ex.statusCode)
        assertThat(taskLog.appendedTo(task)).isEmpty()
    }

    /** External agents in production stream the IMPLEMENT log today: its contract does not change with the QA log's cap. */
    @Test
    fun `the IMPLEMENT log has no cap of its own`() {
        val task = task()
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok", taskId = task.id!!)
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))
        val big = "x".repeat(QaAgentActivity.CHUNK_MAX_BYTES + 1)

        agentApiService.appendLog(exec.id!!, "tok", big)

        assertEquals(listOf(big), taskLog.activityAppendsTo(task))
    }

    @Test
    fun `a QA log line on a phase the agent does not serve is a 403`() {
        servesQa("PREPARATION")
        val task = qaTaskIn(DeliveryPhase.TESTING)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 1, "hi\n") }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertThat(taskLog.appendedTo(task)).isEmpty()
    }

    @Test
    fun `an agent serving no QA phase is refused before the task is looked up`() {
        // setUp's agent serves IMPLEMENT only.
        val id = UUID.randomUUID()

        val log = assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(id, DeliveryPhase.TESTING, 1, "hi\n") }
        val heartbeat = assertThrows(ResponseStatusException::class.java) { agentApiService.qaHeartbeat(id, DeliveryPhase.TESTING, null) }

        assertEquals(HttpStatus.FORBIDDEN, log.statusCode)
        assertEquals(HttpStatus.FORBIDDEN, heartbeat.statusCode)
        verify(taskRepository, never()).findById(anyOfType(UUID::class.java))
    }

    @Test
    fun `a QA log line on a task that has left QA is a 409`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.DONE)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 1, "hi\n") }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        assertTrue(ex.reason!!.contains("left QA"))
        assertThat(taskLog.appendedTo(task)).isEmpty()
    }

    @Test
    fun `a QA log line on a task handed over to people is a 409`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING, handedOver = true)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 1, "hi\n") }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        assertThat(taskLog.appendedTo(task)).isEmpty()
    }

    @Test
    fun `a QA log line on an unknown task is a 404`() {
        servesQa("TESTING")
        val id = UUID.randomUUID()
        `when`(taskRepository.findById(id)).thenReturn(Optional.empty())

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(id, DeliveryPhase.TESTING, 1, "hi\n") }

        assertEquals(HttpStatus.NOT_FOUND, ex.statusCode)
    }

    @Test
    fun `a QA agent's heartbeat is what the card shows, and it moves nothing`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)

        agentApiService.qaHeartbeat(task.id!!, DeliveryPhase.TESTING, "checking the CSV export")

        val working = qaActivity.workingOn(task)
        assertEquals("implement-bot-1", working?.agent)
        assertEquals(DeliveryPhase.TESTING, working?.phase)
        assertEquals("checking the CSV export", working?.note)
        assertEquals(DeliveryPhase.TESTING, task.phase)
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
        assertThat(taskLog.appendedTo(task)).isEmpty()
    }

    @Test
    fun `a heartbeat is refused like a log line - 403 off the agent's phases, 409 once the task left QA or people own it`() {
        servesQa("TESTING")
        val elsewhere = qaTaskIn(DeliveryPhase.TEST_RESULT)
        val gone = qaTaskIn(DeliveryPhase.DONE)
        val handedOver = qaTaskIn(DeliveryPhase.TESTING, handedOver = true)

        val statuses =
            listOf(
                elsewhere to DeliveryPhase.TEST_RESULT,
                elsewhere to DeliveryPhase.TESTING,
                gone to DeliveryPhase.TESTING,
                handedOver to DeliveryPhase.TESTING,
            ).map { (task, phase) ->
                assertThrows(ResponseStatusException::class.java) { agentApiService.qaHeartbeat(task.id!!, phase, null) }.statusCode
            }

        assertEquals(listOf(HttpStatus.FORBIDDEN, HttpStatus.CONFLICT, HttpStatus.CONFLICT, HttpStatus.CONFLICT), statuses)
        assertNull(qaActivity.workingOn(handedOver.apply { qaHandedOverAt = null }), "the refused heartbeat recorded nothing")
    }

    /**
     * Testing is approved while the agent is still flushing its Testing lines: they are refused, and Test result's own
     * chunks under the same seqs are written when they come.
     */
    @Test
    fun `lines about a phase approved meanwhile are a 409, and take none of the next phase's seqs`() {
        servesQa("TESTING,TEST_RESULT")
        val task = qaTaskIn(DeliveryPhase.TEST_RESULT)

        val late = assertThrows(ResponseStatusException::class.java) { agentApiService.qaLog(task.id!!, DeliveryPhase.TESTING, 41, "late line\n") }
        agentApiService.qaLog(task.id!!, DeliveryPhase.TEST_RESULT, 41, "summary line\n")

        assertEquals(HttpStatus.CONFLICT, late.statusCode)
        assertEquals(
            "CRUISE-42 is in TEST_RESULT, not TESTING — that phase was approved or left meanwhile; its lines were not written",
            late.reason,
        )
        assertThat(taskLog.appendedTo(task)).containsExactly("[QA agent implement-bot-1] summary line\n")
    }

    @Test
    fun `a heartbeat for a phase the agent reported on is a 409, and brings no badge back`() {
        servesQa("TESTING")
        val task =
            qaTaskIn(DeliveryPhase.TESTING).apply {
                qaAgentResolution = "PASSED"
                qaAgentResolutionPhase = DeliveryPhase.TESTING
                qaAgentResolutionAt = Instant.now().minusSeconds(60)
            }

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.qaHeartbeat(task.id!!, DeliveryPhase.TESTING, "still here") }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        assertTrue(ex.reason!!.contains("you reported on TESTING already"))
        assertNull(qaActivity.workingOn(task))
    }

    @Test
    fun `a report or an approval forgets what the agents said about the task`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)
        agentApiService.qaHeartbeat(task.id!!, DeliveryPhase.TESTING, "testing")

        agentApiService.qaResult(task.id!!, DeliveryPhase.TESTING, passed)

        assertNull(qaActivity.workingOn(task))
        assertEquals(0, qaActivity.size())
    }

    // --- A person's Approve, relayed: it names its phase in the path, like a report ---

    @Test
    fun `an approval names the person who decided, or it is a 400 before anything is asked`() {
        servesQa("TESTING")

        val statuses =
            listOf(null, "  ").map { approvedBy ->
                assertThrows(ResponseStatusException::class.java) {
                    agentApiService.qaApprove(UUID.randomUUID(), DeliveryPhase.TESTING, approvedBy)
                }.statusCode
            }

        assertEquals(listOf(HttpStatus.BAD_REQUEST, HttpStatus.BAD_REQUEST), statuses)
        verify(taskRepository, never()).findById(anyOfType(UUID::class.java))
    }

    @Test
    fun `approving a phase the agent does not serve is a 403, before the task is looked up`() {
        servesQa("PREPARATION")

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentApiService.qaApprove(UUID.randomUUID(), DeliveryPhase.TESTING, "anna@acme.example")
            }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        verify(taskRepository, never()).findById(anyOfType(UUID::class.java))
    }

    @Test
    fun `approving a phase the task is no longer in is a 409 that names both, and an unknown task a 404`() {
        servesQa("TESTING,TEST_RESULT")
        val moved = qaTaskIn(DeliveryPhase.TEST_RESULT)
        val unknown = UUID.randomUUID()
        `when`(taskRepository.findById(unknown)).thenReturn(Optional.empty())

        val conflict =
            assertThrows(ResponseStatusException::class.java) { agentApiService.qaApprove(moved.id!!, DeliveryPhase.TESTING, "anna@acme.example") }
        val missing =
            assertThrows(ResponseStatusException::class.java) { agentApiService.qaApprove(unknown, DeliveryPhase.TESTING, "anna@acme.example") }

        assertEquals(HttpStatus.CONFLICT, conflict.statusCode)
        assertTrue(conflict.reason!!.contains("TEST_RESULT") && conflict.reason!!.contains("TESTING"))
        assertEquals(HttpStatus.NOT_FOUND, missing.statusCode)
        verify(qaAgentService, never()).approveFor(anyOfType(DeliveryTask::class.java), anyString(), anyString())
    }

    @Test
    fun `an approval of the phase the task is in reaches the QA service with the person and the agent`() {
        servesQa("TESTING")
        val task = qaTaskIn(DeliveryPhase.TESTING)

        agentApiService.qaApprove(task.id!!, DeliveryPhase.TESTING, " anna@acme.example ")

        verify(qaAgentService).approveFor(task, "anna@acme.example", "implement-bot-1")
    }

    @Test
    fun `get returns state and lease`() {
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok")
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))

        val status = agentApiService.status(exec.id!!)

        assertEquals(exec.id, status.executionId)
        assertEquals("CLAIMED", status.state)
        assertEquals(1, status.attempt)
        assertEquals(exec.leaseExpiresAt, status.leaseExpiresAt)
    }

    // ── The analysis queue ───────────────────────────────────────────────────────
    // RESEARCH, DESIGN and PLAN are PHASE executions like IMPLEMENT, so the two queues can only be told
    // apart by the phase key. They were not, once: an implement agent was offered analysis runs.

    private fun analystAgent(phases: String = "RESEARCH,DESIGN,PLAN") =
        `when`(agentRepository.findByName("implement-bot-1"))
            .thenReturn(DeliveryAgent(name = "implement-bot-1", ownerEmail = "kate@acme.example", phases = phases))

    private fun queued(vararg execs: PhaseExecution) {
        `when`(
            executionRepository.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(
                ExecutionState.PENDING,
                EXTERNAL_WORKER_ID,
                ExecutionKind.PHASE,
            ),
        ).thenReturn(execs.toList())
        // Each run's task sits in the run's own phase: a run for a phase its task has left is not offered at all.
        execs.forEach { exec ->
            `when`(taskRepository.findById(exec.taskId!!)).thenReturn(Optional.of(task().apply { phase = DeliveryPhase.valueOf(exec.phaseKey) }))
        }
    }

    @Test
    fun `the implement queue does not offer analysis runs`() {
        analystAgent("RESEARCH,IMPLEMENT")
        val research = execution(phaseKey = DeliveryPhase.RESEARCH.name)
        val implement = execution()
        queued(research, implement)

        val listed = agentApiService.availableImplement()

        assertEquals(listOf(implement.id), listed.map { it.executionId })
    }

    @Test
    fun `the analysis queue offers only the analysis phases this agent serves`() {
        analystAgent("RESEARCH")
        val research = execution(phaseKey = DeliveryPhase.RESEARCH.name)
        val plan = execution(phaseKey = DeliveryPhase.PLAN.name)
        val implement = execution()
        queued(research, plan, implement)

        val listed = agentApiService.availableAnalyst()

        assertEquals(listOf(research.id), listed.map { it.executionId })
    }

    // ── The QA hand-over queue ───────────────────────────────────────────────────

    @Test
    fun `the hand-over queue lists hand-overs to an agent serving REVIEW`() {
        analystAgent("IMPLEMENT,REVIEW")
        val handover = execution(kind = ExecutionKind.QA_HANDOVER, phaseKey = DeliveryPhase.REVIEW.name)
        `when`(
            executionRepository.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(
                ExecutionState.PENDING,
                EXTERNAL_WORKER_ID,
                ExecutionKind.QA_HANDOVER,
            ),
        ).thenReturn(listOf(handover))
        `when`(taskRepository.findById(handover.taskId!!)).thenReturn(Optional.of(task().apply { phase = DeliveryPhase.REVIEW }))

        val listed = agentApiService.availableHandover()

        assertEquals(listOf(handover.id), listed.map { it.executionId })
    }

    @Test
    fun `an agent not serving REVIEW is refused the hand-over queue`() {
        analystAgent("IMPLEMENT")

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.availableHandover() }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
    }

    @Test
    fun `an agent serving no analysis phase is refused the analysis queue`() {
        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.availableAnalyst() }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
    }

    @Test
    fun `claiming an analysis run through the implement endpoint is refused`() {
        analystAgent("RESEARCH,IMPLEMENT")
        val exec = execution(phaseKey = DeliveryPhase.RESEARCH.name)
        `when`(executionRepository.findByIdForUpdate(exec.id!!)).thenReturn(exec)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.claim(exec.id!!) }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        verify(payloadBuilder, never()).build(exec)
    }

    @Test
    fun `claiming an implement run through the analysis endpoint is refused`() {
        analystAgent("RESEARCH,IMPLEMENT")
        val exec = execution()
        `when`(executionRepository.findByIdForUpdate(exec.id!!)).thenReturn(exec)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.claimAnalyst(exec.id!!) }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        verify(payloadBuilder, never()).buildAnalyst(exec)
    }

    @Test
    fun `claiming an analysis run leases it and answers with the analysis work order`() {
        analystAgent()
        val exec = execution(phaseKey = DeliveryPhase.DESIGN.name)
        `when`(executionRepository.findByIdForUpdate(exec.id!!)).thenReturn(exec)

        agentApiService.claimAnalyst(exec.id!!)

        assertEquals(ExecutionState.CLAIMED, exec.state)
        assertEquals("implement-bot-1", exec.claimedBy)
        assertNotNull(exec.claimToken)
        assertNotNull(exec.leaseExpiresAt)
        verify(payloadBuilder).buildAnalyst(exec)
    }

    @Test
    fun `an agent not enabled for the run's analysis phase cannot claim it`() {
        analystAgent("RESEARCH")
        val exec = execution(phaseKey = DeliveryPhase.PLAN.name)
        `when`(executionRepository.findByIdForUpdate(exec.id!!)).thenReturn(exec)

        val ex = assertThrows(ResponseStatusException::class.java) { agentApiService.claimAnalyst(exec.id!!) }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals(ExecutionState.PENDING, exec.state)
    }

    @Test
    fun `an analysis result with a stale claim token is refused`() {
        analystAgent()
        val exec = execution(state = ExecutionState.CLAIMED, claimToken = "tok", phaseKey = DeliveryPhase.RESEARCH.name)
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentApiService.analystResult(exec.id!!, AnalystResultRequest(claimToken = "stale", status = "COMPLETED"))
            }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
        verify(
            externalResultProcessorService,
            never(),
        ).processAnalyst(anyOfType(PhaseExecution::class.java), anyOfType(AnalystResultRequest::class.java))
    }

    @Test
    fun `repeating a terminal analysis result is a quiet success`() {
        analystAgent()
        val exec = execution(state = ExecutionState.COMPLETED, phaseKey = DeliveryPhase.RESEARCH.name)
        `when`(executionRepository.findById(exec.id!!)).thenReturn(Optional.of(exec))

        val response = agentApiService.analystResult(exec.id!!, AnalystResultRequest(claimToken = "tok", status = "COMPLETED"))

        assertTrue(response.documentsSaved.isEmpty())
        verify(
            externalResultProcessorService,
            never(),
        ).processAnalyst(anyOfType(PhaseExecution::class.java), anyOfType(AnalystResultRequest::class.java))
    }

    // ── Runs a task has moved on from ────────────────────────────────────────────

    @Test
    fun `the queue names each run's mode and hides a run whose task has moved to another phase`() {
        val current = task()
        val moved = task().apply { phase = DeliveryPhase.PLAN }
        val live = execution(taskId = current.id!!).apply { mode = ExecutionMode.FULL_REWORK }
        val stale = execution(taskId = moved.id!!)
        `when`(taskRepository.findById(current.id!!)).thenReturn(Optional.of(current))
        `when`(taskRepository.findById(moved.id!!)).thenReturn(Optional.of(moved))
        `when`(executionRepository.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(ExecutionState.PENDING, EXTERNAL_WORKER_ID, ExecutionKind.PHASE))
            .thenReturn(listOf(live, stale))

        val listed = agentApiService.availableImplement()

        assertEquals(listOf(live.id), listed.map { it.executionId })
        assertEquals("FULL_REWORK", listed.single().mode)
        // Closed where it was first seen, so it stops reading as open work.
        assertEquals(ExecutionState.ABANDONED, stale.state)
        assertEquals(ExecutionState.PENDING, live.state)
    }

    @Test
    fun `a run whose task has moved to another phase cannot be claimed`() {
        val moved = task().apply { phase = DeliveryPhase.PLAN }
        val stale = execution(taskId = moved.id!!)
        `when`(taskRepository.findById(moved.id!!)).thenReturn(Optional.of(moved))
        `when`(executionRepository.findByIdForUpdate(stale.id!!)).thenReturn(stale)

        val e = assertThrows(ResponseStatusException::class.java) { agentApiService.claim(stale.id!!) }
        assertEquals(HttpStatus.CONFLICT, e.statusCode)
        assertTrue(e.reason!!.contains("this run was replaced"), e.reason)
        assertEquals(ExecutionState.PENDING, stale.state)
    }
}
