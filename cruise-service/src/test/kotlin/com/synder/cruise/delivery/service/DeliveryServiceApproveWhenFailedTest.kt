package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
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
import com.synder.cruise.delivery.repository.DeliveryInsightRepository
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.io.File
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyOnComplete(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any()

/** Kotlin-safe eq(): Mockito's eq() returns null, which NPEs on non-null parameters. */
private fun <T> eqOf(value: T): T = ArgumentMatchers.eq(value) ?: value

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceApproveWhenFailedTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var reviewHandoffService: ReviewHandoffService

    @TempDir lateinit var reposDir: File

    private lateinit var deliveryService: DeliveryService

    @BeforeEach
    fun setUp() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(reposDir.absolutePath)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, ""))
            .thenReturn("backend")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(2)
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        // Legacy-passthrough default: on-disk lookups resolve to the main clone under reposDir.
        `when`(workspaceManager.sessionDir(ArgumentMatchers.anyString(), ArgumentMatchers.anyString()))
            .thenAnswer { File(reposDir, it.arguments[0] as String) }
        // The "did every repo finish its IMPLEMENT work" rule lives on the lifecycle service now (one copy,
        // shared with the Jira transition). Route the mock at the real implementation over these same mocks,
        // so these tests keep exercising the actual on-disk rule instead of a stubbed answer.
        val realLifecycle =
            DeliveryLifecycleService(
                insightRepository = Mockito.mock(DeliveryInsightRepository::class.java),
                jiraClient = jiraClient,
                credentialResolver = Mockito.mock(CredentialResolver::class.java),
                deliverySettingsResolver = deliverySettingsResolver,
                workspaceManager = workspaceManager,
                taskJiraStatusService = TaskJiraStatusService(jiraClient, deliverySettingsResolver),
                taskGitHubTroubleService = troubleRecorder(repository),
                gitExecutor = GitExecutor(),
                phaseDocuments = Mockito.mock(PhaseDocumentWorkspace::class.java),
                documentStore = Mockito.mock(PhaseDocumentStore::class.java),
                storageTargets = Mockito.mock(DocumentStorageTargets::class.java),
                sourceCollectorService = Mockito.mock(SourceCollectorService::class.java),
            )
        `when`(deliveryLifecycleService.implementWorkComplete(anyOfType(DeliveryTask::class.java)))
            .thenAnswer { realLifecycle.implementWorkComplete(it.arguments[0] as DeliveryTask) }
        deliveryService =
            DeliveryService(
                repository,
                jiraClient,
                agentSessionManager,
                gitHubClient,
                deliveryLifecycleService,
                deliverySettingsResolver,
                phasesResolver,
                workspaceManager,
                Mockito.mock(PhaseDocumentWorkspace::class.java),
                repoTargetRepository,
                RepoTargetTeardownService(gitHubClient, workspaceManager, GitExecutor(), deliverySettingsResolver),
                noPersonalTokens(),
                troubleRecorder(taskLog = taskLog),
                qaDeployService,
                JiraPhaseContextReader(
                    jiraClient,
                    JiraImageStore(jiraClient, deliverySettingsResolver),
                    noFigma(),
                    deliverySettingsResolver,
                    canonicalSourceSettings(),
                ),
                reviewHandoffService,
                Mockito.mock(DeliveryBugFixRepository::class.java),
                Mockito.mock(DeliveryBugFixPrRepository::class.java),
                phaseExecutor,
                Mockito.mock(ExternalAgentDispatchService::class.java),
                // A real policy over fresh mocks: an unstubbed resolver reads as "local", which is the default every
                // one of these tests assumes — a mocked policy would hand back null and NPE on .external.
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

    private fun taskWith(
        phase: DeliveryPhase,
        status: PhaseStatus,
        targets: List<Pair<String, String?>>,
        issueKey: String = "ACME-10",
        phases: String = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
    ): Pair<DeliveryTask, UUID> {
        val task =
            DeliveryTask(
                issueKey = issueKey,
                summary = "Some summary",
                phases = phases,
                phase = phase,
                phaseStatus = status,
            )
        val id = UUID.randomUUID()
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, id)
        targets.forEach { (repo, pr) ->
            task.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = repo, branch = "$repo-branch", prUrl = pr))
        }
        `when`(repository.findById(id)).thenReturn(Optional.of(task))
        return task to id
    }

    /**
     * Starts the task's current phase and hands back the session-completion callback the service registered.
     * That callback is the autopilot's entry point — the only way to reach the advance decision the approval
     * gate lives in, since the service registers it with the session manager rather than exposing it.
     */
    private fun startAndCaptureCompletion(id: UUID): (UUID, Boolean) -> Unit {
        // runPhase refuses to start unless every target repo is cloned on disk.
        repository
            .findById(id)
            .get()
            .repoTargets
            .forEach { File(reposDir, "${it.repo}/.git").mkdirs() }
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PR_TITLE_FORMAT, "{issueKey} [AI]: {description}"))
            .thenReturn("{issueKey} [AI]: {description}")
        `when`(jiraClient.getIssue(ArgumentMatchers.anyString())).thenThrow(RuntimeException("offline"))
        `when`(agentSessionManager.engineIdFor(anyOfType(UUID::class.java), ArgumentMatchers.anyString())).thenReturn(EngineId.CLAUDE.id)
        `when`(
            workspaceManager.prepare(
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyString(),
                anyOfType(WorkspaceSpec::class.java),
            ),
        ).thenReturn(reposDir.absolutePath)
        var captured: ((UUID, Boolean) -> Unit)? = null
        `when`(
            phaseExecutor.startForTask(
                anyOfType(ExecutionSpec::class.java),
                anyOnComplete(),
            ),
        ).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            captured = it.arguments[1] as ((UUID, Boolean) -> Unit)
            true
        }
        deliveryService.startPhase(id)
        return captured ?: error("the service registered no completion callback")
    }

    private fun writeImplementDoc(
        issueKey: String,
        repo: String,
    ) {
        File(reposDir, "$repo/docs/$issueKey/implement.md").apply {
            parentFile.mkdirs()
            writeText("# Executive Summary\nNo change needed in this repo.\n")
        }
    }

    // ── Who the task's GitHub work belongs to ────────────────────────────────────

    @Test
    fun `approving a phase does not move the task onto the approver's GitHub account`() {
        val (task, id) = taskWith(DeliveryPhase.DESIGN, PhaseStatus.WAITING_APPROVAL, targets = listOf("backend" to null))
        task.operatorEmail = "dev@acme.example"
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("lead@acme.example", null, emptyList())
        try {
            deliveryService.advancePhase(id)
        } finally {
            SecurityContextHolder.clearContext()
        }

        assertEquals(
            "dev@acme.example",
            task.operatorEmail,
            "reviewing someone's work is not driving it — the whole ownership rule is in DeliveryServiceOwnershipTest",
        )
    }

    @Test
    fun `the autopilot's own advance leaves the last real person in place`() {
        val (task, id) = taskWith(DeliveryPhase.DESIGN, PhaseStatus.WAITING_APPROVAL, targets = listOf("backend" to null))
        task.operatorEmail = "dev@acme.example"
        // A session callback or a scheduler tick — no authentication on the thread.
        SecurityContextHolder.clearContext()

        deliveryService.advancePhase(id)

        assertEquals("dev@acme.example", task.operatorEmail, "otherwise the autopilot would hand the task back to the bot")
    }

    @Test
    fun `flag true when one repo has a PR and the other has implement md`() {
        val (_, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.FAILED,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1", "accounting" to null),
            )
        writeImplementDoc("ACME-10", "accounting")
        assertTrue(deliveryService.getById(id).approvableDespiteFailure)
    }

    @Test
    fun `flag false when a no-PR repo is missing implement md`() {
        val (_, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.FAILED,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1", "accounting" to null),
            )
        assertFalse(deliveryService.getById(id).approvableDespiteFailure)
    }

    @Test
    fun `flag false when no repo has a PR`() {
        val (_, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.FAILED,
                targets = listOf("backend" to null, "accounting" to null),
            )
        writeImplementDoc("ACME-10", "backend")
        writeImplementDoc("ACME-10", "accounting")
        assertFalse(deliveryService.getById(id).approvableDespiteFailure)
    }

    @Test
    fun `flag true when all repos have PRs`() {
        val (_, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.FAILED,
                targets =
                    listOf(
                        "backend" to "https://github.com/o/backend/pull/1",
                        "accounting" to "https://github.com/o/accounting/pull/2",
                    ),
            )
        assertTrue(deliveryService.getById(id).approvableDespiteFailure)
    }

    @Test
    fun `flag false for a non-IMPLEMENT phase`() {
        val (_, id) =
            taskWith(
                DeliveryPhase.PLAN,
                PhaseStatus.FAILED,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1"),
            )
        assertFalse(deliveryService.getById(id).approvableDespiteFailure)
    }

    @Test
    fun `flag false when status is not FAILED`() {
        val (_, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.WAITING_APPROVAL,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1", "accounting" to null),
            )
        writeImplementDoc("ACME-10", "accounting")
        assertFalse(deliveryService.getById(id).approvableDespiteFailure)
    }

    @Test
    fun `advancePhase from FAILED IMPLEMENT advances and hands off to Review when effectively complete`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.FAILED,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1", "accounting" to null),
            )
        writeImplementDoc("ACME-10", "accounting")

        deliveryService.advancePhase(id)

        assertEquals(DeliveryPhase.REVIEW, task.phase)
        // "Approve anyway" reaches Jira and the reviewers through the same handoff as a normal Approve —
        // there is no separate catch-up for the failed path any more.
        Mockito.verify(reviewHandoffService).onReviewEntered(task)
    }

    @Test
    fun `approving a finished IMPLEMENT hands off to Review — the ordinary route`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.WAITING_APPROVAL,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1"),
            )

        deliveryService.advancePhase(id)

        assertEquals(DeliveryPhase.REVIEW, task.phase)
        Mockito.verify(reviewHandoffService).onReviewEntered(task)
    }

    @Test
    fun `advancing to a phase that is not REVIEW hands off nothing`() {
        // PLAN → IMPLEMENT: the move that used to be the one announcing readiness in Jira.
        val (task, id) =
            taskWith(
                DeliveryPhase.PLAN,
                PhaseStatus.WAITING_APPROVAL,
                targets = listOf("backend" to null),
            )

        deliveryService.advancePhase(id)

        assertEquals(DeliveryPhase.IMPLEMENT, task.phase)
        Mockito.verify(reviewHandoffService, Mockito.never()).onReviewEntered(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `advancePhase from FAILED IMPLEMENT throws when not effectively complete`() {
        val (_, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.FAILED,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1", "accounting" to null),
            )
        // accounting has no PR and no implement.md → predicate false

        assertThrows(IllegalStateException::class.java) { deliveryService.advancePhase(id) }
    }

    @Test
    fun `advancing into QA with autoStart asks for the QA deploy instead of starting a session`() {
        val (task, id) = taskWith(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL, listOf("backend" to "pr"))

        deliveryService.advancePhase(id, autoStart = true)

        assertEquals(DeliveryPhase.PREPARATION, task.phase)
        // QA runs no agent session — "auto-start" there means asking the QA app to deploy.
        Mockito.verify(qaDeployService).autoDeployForAutopilot(task)
    }

    @Test
    fun `advancing into QA without autoStart deploys nothing`() {
        val (_, id) = taskWith(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL, listOf("backend" to "pr"))

        deliveryService.advancePhase(id, autoStart = false)

        Mockito.verify(qaDeployService, Mockito.never()).autoDeployForAutopilot(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `getById response exposes lastActivityAt and updatedAt for hung-detection UI`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.RUNNING,
                targets = listOf("backend" to null),
            )
        val activity = Instant.parse("2026-07-14T10:00:00Z")
        val updated = Instant.parse("2026-07-14T10:05:00Z")
        task.lastActivityAt = activity
        task.updatedAt = updated

        val response = deliveryService.getById(id)

        assertEquals(activity, response.lastActivityAt)
        assertEquals(updated, response.updatedAt)
    }

    @Test
    fun `startPhase runs the session in the prepared worktree`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.IMPLEMENT,
                PhaseStatus.PENDING,
                targets = listOf("backend" to null),
            )
        File(reposDir, "backend/.git").mkdirs()
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PR_TITLE_FORMAT, "{issueKey} [AI]: {description}"))
            .thenReturn("{issueKey} [AI]: {description}")
        `when`(jiraClient.getIssue("ACME-10")).thenThrow(RuntimeException("offline")) // caught — prompt builds without Jira context
        `when`(agentSessionManager.engineIdFor(anyOfType(UUID::class.java), eqOf("IMPLEMENT"))).thenReturn(EngineId.CLAUDE.id)
        `when`(workspaceManager.prepare(eqOf("backend"), eqOf("backend-branch"), anyOfType(WorkspaceSpec::class.java)))
            .thenReturn(".worktrees/backend-branch/backend")
        var capturedSpec: ExecutionSpec? = null
        `when`(
            phaseExecutor.startForTask(
                anyOfType(ExecutionSpec::class.java),
                anyOnComplete(),
            ),
        ).thenAnswer {
            capturedSpec = it.arguments[0] as ExecutionSpec
            true
        }

        deliveryService.startPhase(id)

        Mockito.verify(workspaceManager).prepare(
            eqOf("backend"),
            eqOf("backend-branch"),
            eqOf(WorkspaceSpec.Branch("backend-branch", "main")),
        )
        assertEquals(".worktrees/backend-branch/backend", capturedSpec?.workingDir)
        // RUNNING from the moment the start was accepted, and no longer marked as being prepared once its session launched.
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertNull(task.startRequestedAt)
    }

    // ── The autopilot's approval gate on REVIEW ──────────────────────────────────

    @Test
    fun `autopilot stays in REVIEW while a pull request is short of the approval threshold`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.REVIEW,
                PhaseStatus.PENDING,
                targets =
                    listOf(
                        "backend" to "https://github.com/o/backend/pull/1",
                        "accounting" to "https://github.com/o/accounting/pull/2",
                    ),
            )
        task.autopilot = true
        task.repoTargets.forEach { it.approvalCount = if (it.repo == "backend") 2 else 1 }
        val sessionFinished = startAndCaptureCompletion(id)
        // Both repos' review sessions are done; the session sink leaves the phase waiting for approval.
        task.currentRepoIndex = task.repoTargets.size - 1
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL

        sessionFinished(id, true)

        assertEquals(DeliveryPhase.REVIEW, task.phase, "PrReviewMonitorService owns this move, not the autopilot")
        Mockito.verify(qaDeployService, Mockito.never()).autoDeployForAutopilot(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `autopilot leaves REVIEW once every pull request has the approvals`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.REVIEW,
                PhaseStatus.PENDING,
                targets =
                    listOf(
                        "backend" to "https://github.com/o/backend/pull/1",
                        "accounting" to "https://github.com/o/accounting/pull/2",
                    ),
            )
        task.autopilot = true
        task.repoTargets.forEach { it.approvalCount = 2 }
        val sessionFinished = startAndCaptureCompletion(id)
        task.currentRepoIndex = task.repoTargets.size - 1
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL

        sessionFinished(id, true)

        assertEquals(DeliveryPhase.PREPARATION, task.phase)
        Mockito.verify(qaDeployService).autoDeployForAutopilot(task)
    }

    /**
     * A task whose phases carry no QA — a dev-tested issue — has REVIEW as its last phase, so leaving it is
     * what closes the task and tells Jira to merge to prod. The autopilot hands a task onward and never
     * closes one, whatever the approvals say; PrReviewMonitorService.checkTaskReview states the same rule
     * for the path it owns.
     */
    @Test
    fun `autopilot holds a task whose REVIEW is its last phase, approvals or not`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.REVIEW,
                PhaseStatus.PENDING,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1"),
                phases = "IMPLEMENT,REVIEW",
            )
        task.autopilot = true
        task.repoTargets.forEach { it.approvalCount = 2 }
        val sessionFinished = startAndCaptureCompletion(id)
        task.currentRepoIndex = task.repoTargets.size - 1
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL

        sessionFinished(id, true)

        assertEquals(DeliveryPhase.REVIEW, task.phase, "closing a task stays a person's press of Approve")
        Mockito.verify(deliveryLifecycleService, Mockito.never()).onTaskDone(anyOfType(DeliveryTask::class.java))
    }

    /** The other direction of the same rule: handing a task to QA is still the autopilot's own job. */
    @Test
    fun `autopilot leaves REVIEW when QA phases follow it`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.REVIEW,
                PhaseStatus.PENDING,
                targets = listOf("backend" to "https://github.com/o/backend/pull/1"),
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
            )
        task.autopilot = true
        task.repoTargets.forEach { it.approvalCount = 2 }
        val sessionFinished = startAndCaptureCompletion(id)
        task.currentRepoIndex = task.repoTargets.size - 1
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL

        sessionFinished(id, true)

        assertEquals(DeliveryPhase.PREPARATION, task.phase)
        Mockito.verify(deliveryLifecycleService, Mockito.never()).onTaskDone(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `autopilot still advances a phase that has no approval gate`() {
        val (task, id) = taskWith(DeliveryPhase.DESIGN, PhaseStatus.PENDING, targets = listOf("backend" to null))
        task.autopilot = true
        val sessionFinished = startAndCaptureCompletion(id)
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL

        sessionFinished(id, true)

        assertEquals(DeliveryPhase.PLAN, task.phase, "the gate must only hold REVIEW back")
    }

    @Test
    fun `advancePhase resets watchdogRestarts and reconcileResumes to zero`() {
        val (task, id) =
            taskWith(
                DeliveryPhase.RESEARCH,
                PhaseStatus.WAITING_APPROVAL,
                targets = listOf("backend" to null),
            )
        task.watchdogRestarts = 3
        task.reconcileResumes = 2

        deliveryService.advancePhase(id)

        assertEquals(0, task.watchdogRestarts)
        assertEquals(0, task.reconcileResumes)
        assertEquals(DeliveryPhase.DESIGN, task.phase)
    }
}
