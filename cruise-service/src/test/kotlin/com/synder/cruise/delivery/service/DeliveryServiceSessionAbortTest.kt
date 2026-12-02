package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.engine.EngineId
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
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
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.inOrder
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
 * What happens to a live session when the portal kills it: Stop, Retry & continue (which the idle watchdog and the
 * startup reconciler restart phases through), a start-over on a failed phase, and deleting the task. Each one aborts
 * the session, so none of the session's own ending runs: a killed process reported FAILED and stopped the phase clock
 * whenever its reader thread woke, which could be after the run that replaced it had started. The caller then writes
 * the state it wants itself.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceSessionAbortTest {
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

    @TempDir lateinit var reposDir: File

    private lateinit var deliveryService: DeliveryService

    /** The working dirs of the sessions started, in order. */
    private val started = mutableListOf<String?>()

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        // Where documents are read from a working copy: the repositories' directory here.
        `when`(workspaceManager.sessionDir(ArgumentMatchers.anyString(), ArgumentMatchers.anyString())).thenReturn(reposDir)
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(settings.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(settings.getString(DeliverySettingKeys.PR_TITLE_FORMAT, "{issueKey} [AI]: {description}"))
            .thenReturn("{issueKey} [AI]: {description}")
        `when`(repository.save(anyType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenAnswer { ".worktrees/${it.arguments[0] as String}" }
        `when`(jiraClient.getIssue(ArgumentMatchers.anyString())).thenThrow(RuntimeException("offline"))
        `when`(agentSessionManager.engineIdFor(anyType(UUID::class.java), ArgumentMatchers.anyString())).thenReturn(EngineId.CLAUDE.id)
        // A started session only starts — it moves the task to RUNNING, as the session manager does on start, and never
        // ends on its own: whatever ends a session in these tests is the caller under test.
        `when`(phaseExecutor.startForTask(anyType(ExecutionSpec::class.java), anyCallback())).thenAnswer { inv ->
            val spec = inv.arguments[0] as ExecutionSpec
            started += spec.workingDir
            repository.findById(spec.taskId).get().phaseStatus = PhaseStatus.RUNNING
            true
        }
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("kate@acme.example", "x", emptyList())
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
                RepoTargetTeardownService(gitHubClient, workspaceManager, GitExecutor(), settings),
                noPersonalTokens(),
                troubleRecorder(taskLog = taskLog),
                qaDeployService,
                JiraPhaseContextReader(jiraClient, JiraImageStore(jiraClient, settings), noFigma(), settings, canonicalSourceSettings()),
                Mockito.mock(ReviewHandoffService::class.java),
                Mockito.mock(DeliveryBugFixRepository::class.java),
                Mockito.mock(DeliveryBugFixPrRepository::class.java),
                phaseExecutor,
                externalAgentDispatchService,
                // A real policy over fresh mocks reads as "local": these are sessions that run here.
                PhaseExecutorPolicyService(
                    Mockito.mock(DeliverySettingsResolver::class.java),
                    Mockito.mock(DeliveryAgentRepository::class.java),
                ),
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
        // No audit aspect here to take the note these actions leave, and it would leak into the next test class.
        AuditNote.take()
    }

    /** A task in [phase] whose clock started ten minutes ago; every repository is initialized so no run is refused. */
    private fun task(
        status: PhaseStatus,
        vararg repos: String,
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
    ): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-30",
                summary = "Fix the thing",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = phase,
                phaseStatus = status,
            )
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        t.logOutput = "--- the agent was working ---\n"
        t.phaseTimings.add(DeliveryPhaseTiming(taskId = id, phase = phase, startedAt = Instant.now().minusSeconds(600)))
        repos.forEach { repo ->
            File(reposDir, "$repo/.git").mkdirs()
            t.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = repo, branch = "ACME-30-AI-fix"))
        }
        `when`(repository.findById(id)).thenReturn(Optional.of(t))
        return t
    }

    /** A session is alive for [t], and aborting it finds it. */
    private fun liveSession(t: DeliveryTask) {
        `when`(agentSessionManager.isSessionActive(t.id!!)).thenReturn(true)
        // A live session holds the task's slot.
        `when`(agentSessionManager.isBusy(t.id!!)).thenReturn(true)
        `when`(agentSessionManager.abortSession(t.id!!)).thenReturn(true)
    }

    @Test
    fun `Stop aborts the session and records the stop itself - FAILED, a log line and the phase's finish`() {
        val t = task(PhaseStatus.RUNNING, "backend", "listener")
        liveSession(t)

        val response = deliveryService.stopPhase(t.id!!)

        verify(agentSessionManager).abortSession(t.id!!)
        assertEquals(PhaseStatus.FAILED, response.phaseStatus)
        assertEquals(listOf("\n--- STOPPED by kate@acme.example ---\n"), taskLog.appendedTo(t))
        assertNotNull(
            t.phaseTimings.single().completedAt,
            "the phase strip shows when the phase stopped, as it did when the killed session's ending stopped the clock",
        )
        assertEquals(0, t.currentRepoIndex, "a phase stopped on its first repository stays on it")
        assertTrue(started.isEmpty(), "nothing starts on the next repository")
    }

    @Test
    fun `Stop with no session alive here closes the phase the same way`() {
        val t = task(PhaseStatus.RUNNING, "backend")

        deliveryService.stopPhase(t.id!!)

        verify(externalAgentDispatchService).abandonActive(t.id!!, "stopped by the operator")
        assertEquals(PhaseStatus.FAILED, t.phaseStatus)
        assertEquals(listOf("\n--- STOPPED by kate@acme.example ---\n"), taskLog.appendedTo(t))
        assertNotNull(t.phaseTimings.single().completedAt)
    }

    /** A QA phase's clock is the QA team's: Preparation's start is what says testing has begun ([PhaseTimeline]). */
    @Test
    fun `Stop in a QA phase leaves the phase's clock alone`() {
        val t = task(PhaseStatus.RUNNING, "backend", phase = DeliveryPhase.PREPARATION)
        liveSession(t)

        deliveryService.stopPhase(t.id!!)

        verify(agentSessionManager).abortSession(t.id!!)
        assertEquals(PhaseStatus.FAILED, t.phaseStatus)
        assertNull(t.phaseTimings.single().completedAt)
    }

    @Test
    fun `Retry and continue aborts the hung session before relaunching, so its ending cannot land on the new run`() {
        val t = task(PhaseStatus.RUNNING, "backend", "listener")
        t.currentRepoIndex = 1 // hung on the second repository
        liveSession(t)

        deliveryService.continuePhase(t.id!!)

        val order = inOrder(agentSessionManager, phaseExecutor)
        order.verify(agentSessionManager).abortSession(t.id!!)
        order.verify(phaseExecutor).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
        assertEquals(listOf(".worktrees/listener"), started, "the same repository again, not a hand-over to the next one")
        assertEquals(1, t.currentRepoIndex)
        assertEquals(PhaseStatus.RUNNING, t.phaseStatus, "set by the new session's start, and nothing of the old one fails it")
        assertTrue(taskLog.textAppendedTo(t).contains("\n--- RETRY & CONTINUE ---\n"), taskLog.textAppendedTo(t))
        assertFalse(taskLog.textAppendedTo(t).contains("STOPPED"), "a restart is not a stop")
        assertNull(t.phaseTimings.single().completedAt, "the phase never stopped")
    }

    /**
     * The watchdog gives up on a hung session without killing it, so a FAILED phase can still own a live one — and
     * Request Changes starts that phase over.
     */
    @Test
    fun `a start-over on a failed phase aborts the session the watchdog abandoned`() {
        val t = task(PhaseStatus.FAILED, "backend", "listener")
        t.currentRepoIndex = 1
        liveSession(t)

        deliveryService.requestChanges(t.id!!, "it hung on the same file twice", null)

        val order = inOrder(agentSessionManager, phaseExecutor)
        order.verify(agentSessionManager).abortSession(t.id!!)
        order.verify(phaseExecutor).startForTask(anyType(ExecutionSpec::class.java), anyCallback())
        assertEquals(listOf(".worktrees/backend"), started, "starts over on the first repository")
        assertEquals(PhaseStatus.RUNNING, t.phaseStatus)
        assertTrue(taskLog.textAppendedTo(t).contains("\n--- REQUEST CHANGES ---\nit hung on the same file twice\n"), taskLog.textAppendedTo(t))
        assertFalse(taskLog.textAppendedTo(t).contains("STOPPED"))
    }

    @Test
    fun `deleting a task aborts its session, so nothing of it lands on a task that is gone`() {
        val t = task(PhaseStatus.RUNNING, "backend")
        liveSession(t)

        val result = deliveryService.delete(t.id!!, cascade = false)

        verify(agentSessionManager).abortSession(t.id!!)
        verify(repository).delete(t)
        assertTrue("Stopped active Claude session" in result.actions, result.actions.toString())
    }
}
