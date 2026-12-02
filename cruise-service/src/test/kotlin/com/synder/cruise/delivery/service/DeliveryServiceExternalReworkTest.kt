package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.ExecutorChoice
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.io.File
import java.util.Optional
import java.util.UUID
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
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder

@Suppress("UNCHECKED_CAST")
private fun <T> anyType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyCallback(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any()

/**
 * What the operator's buttons do to a phase an external agent runs: Request Changes and Retry go back through the
 * dispatch seam, REVIEW of an agent-implemented task becomes rounds of fixes for that agent with nothing to Start, and a
 * local IMPLEMENT after a discarded external attempt clears that attempt off GitHub first.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceExternalReworkTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @Mock lateinit var repoTargetTeardownService: RepoTargetTeardownService

    @Mock lateinit var agentRepository: DeliveryAgentRepository

    @TempDir lateinit var reposDir: File

    private lateinit var deliveryService: DeliveryService

    /** Every phase request the seam was handed, in order. */
    private val requests = mutableListOf<ExternalAgentDispatchService.PhaseRequest>()

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("core")
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        `when`(settings.getString(DeliverySettingKeys.PR_TITLE_FORMAT, "{issueKey} [AI]: {description}"))
            .thenReturn("{issueKey} [AI]: {description}")
        `when`(repository.save(anyType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        `when`(workspaceManager.sessionDir(anyString(), anyString())).thenAnswer { File(reposDir, it.arguments[0] as String) }
        `when`(workspaceManager.prepare(anyString(), anyString(), anyType(WorkspaceSpec::class.java)))
            .thenAnswer { ".worktrees/${it.arguments[0] as String}" }
        `when`(jiraClient.getIssue(anyString())).thenThrow(RuntimeException("offline"))
        `when`(agentSessionManager.engineIdFor(anyType(UUID::class.java), anyString())).thenReturn(EngineId.CLAUDE.id)
        `when`(phaseExecutor.startForTask(anyType(ExecutionSpec::class.java), anyCallback())).thenReturn(true)
        `when`(
            externalAgentDispatchService.requeuePhase(
                anyType(DeliveryTask::class.java),
                anyString(),
                anyType(ExternalAgentDispatchService.PhaseRequest::class.java),
            ),
        ).thenAnswer {
            requests += it.arguments[2] as ExternalAgentDispatchService.PhaseRequest
            run(it.arguments[0] as DeliveryTask, ExecutionKind.PHASE)
        }
        `when`(externalAgentDispatchService.retryPhase(anyType(DeliveryTask::class.java), anyString(), anyType(ExecutorChoice::class.java)))
            .thenAnswer { run(it.arguments[0] as DeliveryTask, ExecutionKind.PHASE) }
        `when`(repoTargetTeardownService.teardownRemote(anyString(), anyString(), ArgumentMatchers.any())).thenReturn(emptyList())
        `when`(agentRepository.findAll()).thenReturn(emptyList())
        SecurityContextHolder.getContext().authentication = UsernamePasswordAuthenticationToken("kate@acme.example", "x", emptyList())
        deliveryService =
            DeliveryService(
                repository,
                jiraClient,
                agentSessionManager,
                gitHubClient,
                deliveryLifecycleService,
                settings,
                phasesResolver,
                workspaceManager,
                Mockito.mock(PhaseDocumentWorkspace::class.java),
                repoTargetRepository,
                repoTargetTeardownService,
                noPersonalTokens(),
                troubleRecorder(taskLog = taskLog),
                qaDeployService,
                JiraPhaseContextReader(jiraClient, JiraImageStore(jiraClient, settings), noFigma(), settings, canonicalSourceSettings()),
                Mockito.mock(ReviewHandoffService::class.java),
                Mockito.mock(DeliveryBugFixRepository::class.java),
                Mockito.mock(DeliveryBugFixPrRepository::class.java),
                phaseExecutor,
                externalAgentDispatchService,
                // A real policy: which phase is the agent's is what these tests are about. Its settings mock answers
                // "local" for both global switches, so only a task's own assignment sends anything outside.
                PhaseExecutorPolicyService(Mockito.mock(DeliverySettingsResolver::class.java), agentRepository),
                Mockito.mock(PhaseExecutionRepository::class.java),
                Mockito.mock(PhaseDocumentStore::class.java),
                Mockito.mock(DocumentStorageTargets::class.java),
                PhaseTimeline(taskWriter(repository), taskLog),
                taskLog,
                taskWriter(repository),
                startsInPlace(agentSessionManager),
                Mockito.mock(JiraHandoverService::class.java),
            )
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        // The service leaves an AuditNote for the audit aspect, which is not here to take it.
        AuditNote.take()
    }

    private fun run(
        task: DeliveryTask,
        kind: ExecutionKind,
        repo: String = "core",
    ) = PhaseExecution(
        taskId = task.id,
        kind = kind,
        issueKey = task.issueKey,
        repo = repo,
        phaseKey = task.phase.name,
        state = ExecutionState.PENDING,
    )

    /** A task on [phase] with one cloned `core` target; [external] assigns its IMPLEMENT to any agent. */
    private fun task(
        phase: DeliveryPhase,
        status: PhaseStatus,
        external: Boolean = true,
    ): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-20",
                summary = "Refunds",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = phase,
                phaseStatus = status,
            )
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        if (external) t.phaseExecutors = "IMPLEMENT=external"
        File(reposDir, "core/.git").mkdirs()
        t.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = "core", branch = "ACME-20-AI-refunds", prUrl = "https://github.com/Org/core/pull/9"))
        `when`(repository.findById(id)).thenReturn(Optional.of(t))
        return t
    }

    @Test
    fun `Request Changes on an externally run IMPLEMENT goes back through the dispatch seam with the operator's request`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL)

        val response = deliveryService.requestChanges(t.id!!, "add a test for refunds")

        val request = requests.single()
        assertEquals(PhaseGuidance.Kind.CHANGES, request.guidance?.kind)
        assertEquals("add a test for refunds", request.guidance?.text)
        assertEquals("kate@acme.example", request.author)
        assertFalse(request.fullReworkRelaunch)
        assertTrue(request.assignment.external)
        assertEquals(PhaseStatus.RUNNING, response.phaseStatus)
        verify(phaseExecutor, never()).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
    }

    @Test
    fun `Retry and continue on an external IMPLEMENT repeats the previous work order through the seam`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.FAILED)

        deliveryService.continuePhase(t.id!!)

        verify(externalAgentDispatchService).retryPhase(anyType(DeliveryTask::class.java), anyString(), anyType(ExecutorChoice::class.java))
        assertEquals(PhaseStatus.RUNNING, t.phaseStatus)
    }

    /**
     * The retry is written onto the task as it is once the request gets to the write — another copy than the one its
     * checks read — and whoever pressed it drives the task from there, as a Start makes them: the work order goes out
     * under their GitHub account.
     */
    @Test
    fun `Retry and continue on an external IMPLEMENT claims the task for whoever pressed it`() {
        val loaded = task(DeliveryPhase.IMPLEMENT, PhaseStatus.FAILED)
        val now =
            DeliveryTask(
                issueKey = loaded.issueKey,
                summary = loaded.summary,
                phases = loaded.phases,
                phase = loaded.phase,
                phaseStatus = loaded.phaseStatus,
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(now, loaded.id)
        now.phaseExecutors = loaded.phaseExecutors
        now.repoTargets.add(DeliveryRepoTarget(taskId = loaded.id!!, repo = "core", branch = "ACME-20-AI-refunds"))
        `when`(repository.findById(loaded.id!!)).thenReturn(Optional.of(loaded), Optional.of(now))

        deliveryService.continuePhase(loaded.id!!)

        assertEquals("kate@acme.example", now.operatorEmail)
        assertEquals(PhaseStatus.RUNNING, now.phaseStatus)
    }

    @Test
    fun `Start on an agent-run REVIEW is refused without touching the task's log`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.FAILED)

        assertThrows(IllegalStateException::class.java) { deliveryService.startPhase(t.id!!) }

        assertTrue(taskLog.replacementsOf(t).isEmpty(), "a refused start must not wipe the log")
        assertTrue(taskLog.appendedTo(t).isEmpty())
        verify(phaseExecutor, never()).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
    }

    @Test
    fun `Request Changes on an agent-run REVIEW becomes review rounds for the agent and the phase runs`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        `when`(
            externalAgentDispatchService.queueOperatorRounds(
                anyType(DeliveryTask::class.java),
                anyString(),
                anyType(PhaseGuidance::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer { listOf(run(it.arguments[0] as DeliveryTask, ExecutionKind.REVIEW_REWORK)) }

        val response = deliveryService.requestChanges(t.id!!, "rename the refund flag")

        assertEquals(PhaseStatus.RUNNING, response.phaseStatus)
        assertTrue(taskLog.textAppendedTo(t).contains("sent to the external agent as review rounds: core"), taskLog.textAppendedTo(t))
        verify(phaseExecutor, never()).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
    }

    @Test
    fun `Retry and continue on an agent-run REVIEW sends the failed rounds again`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.FAILED)
        `when`(externalAgentDispatchService.retryFailedRounds(anyType(DeliveryTask::class.java)))
            .thenAnswer { listOf(run(it.arguments[0] as DeliveryTask, ExecutionKind.REVIEW_REWORK)) }

        deliveryService.continuePhase(t.id!!)

        assertEquals(PhaseStatus.RUNNING, t.phaseStatus)
        verify(phaseExecutor, never()).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
    }

    @Test
    fun `approving IMPLEMENT of an agent-implemented task lands REVIEW waiting, with no session and its clock running`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL)
        `when`(externalAgentDispatchService.lastExternalImplementer(t.id!!)).thenReturn("mac-1")
        `when`(agentRepository.findAll())
            .thenReturn(
                listOf(DeliveryAgent(name = "mac-1", ownerEmail = "a@acme.example", phases = "IMPLEMENT,REVIEW", status = AgentStatus.ACTIVE)),
            )

        val response = deliveryService.advancePhase(t.id!!, autoStart = true)

        assertEquals(DeliveryPhase.REVIEW, t.phase)
        assertEquals(PhaseStatus.WAITING_APPROVAL, t.phaseStatus)
        assertTrue(response.reviewByAgent)
        assertNotNull(t.phaseTimings.find { it.phase == DeliveryPhase.REVIEW }?.startedAt)
        assertTrue(requests.isEmpty(), "nothing is dispatched on the way into an agent-run REVIEW")
        verify(phaseExecutor, never()).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
    }

    @Test
    fun `a local IMPLEMENT after a discarded external attempt removes that attempt from GitHub first`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.PENDING, external = false)
        val target =
            t.repoTargets.first().apply {
                attemptDiscarded = true
                branchCreated = true
                prState = "OPEN"
                prCiState = "FAILURE"
            }

        deliveryService.startPhase(t.id!!)

        verify(repoTargetTeardownService).teardownRemote("core", "ACME-20-AI-refunds", "https://github.com/Org/core/pull/9")
        assertFalse(target.attemptDiscarded)
        assertNull(target.prUrl)
        assertFalse(target.branchCreated)
        assertNull(target.prState)
        assertNull(target.prCiState)
        verify(phaseExecutor).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
    }
}
