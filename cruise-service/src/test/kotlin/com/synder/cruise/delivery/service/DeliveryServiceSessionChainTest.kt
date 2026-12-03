package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.docs.ResearchConflicts
import com.synder.cruise.delivery.domain.DeliveryInsight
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
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Suppress("UNCHECKED_CAST")
private fun <T> anyType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyCallback(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any()

private fun <T> sameAs(value: T): T = ArgumentMatchers.same(value) ?: value

private fun containsText(text: String): String = ArgumentMatchers.contains(text) ?: text

/**
 * A phase's run as a chain of sessions, one per repository, and what the end of each writes onto the task.
 *
 * The end of a session runs on the copy of the task loaded when the session ended, and its wrap-up — the docs push, the
 * pull request, a Jira comment — takes seconds. Whatever it decided goes onto the task as it is by then; the copy itself is
 * never saved. Each test hands the code under test two copies of one task: [worked], what the session's end loads, and
 * [fresh], the task as it is by the time the wrap-up is written.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceSessionChainTest {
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

    @TempDir lateinit var reposDir: File

    private lateinit var deliveryService: DeliveryService

    /** Starts prepared on the caller's thread, so a session's end runs the next repository's start through to its launch. */
    private lateinit var starts: PhaseStarts

    private val id: UUID = UUID.randomUUID()

    /** The repository of every session started, in order. */
    private val started = mutableListOf<String?>()

    /** Every session started, in order. */
    private val launchedSpecs = mutableListOf<ExecutionSpec>()

    /** The callback of every session started, in order: calling one is that session ending successfully. */
    private val sessionEnds = mutableListOf<(UUID, Boolean) -> Unit>()

    /** Whether the next start is refused, the way the session manager refuses one when every slot is taken. */
    private var refuseStarts = false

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
        `when`(settings.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(2)
        `when`(repository.save(anyType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenAnswer { ".worktrees/${it.arguments[0] as String}" }
        `when`(jiraClient.getIssue(ArgumentMatchers.anyString())).thenThrow(RuntimeException("offline"))
        `when`(agentSessionManager.engineIdFor(anyType(UUID::class.java), ArgumentMatchers.anyString())).thenReturn(EngineId.CLAUDE.id)
        // A started session only starts: what ends one in these tests is the test, through [sessionEnds].
        `when`(phaseExecutor.startForTask(anyType(ExecutionSpec::class.java), anyCallback())).thenAnswer { inv ->
            if (refuseStarts) return@thenAnswer false
            launchedSpecs += inv.arguments[0] as ExecutionSpec
            started += (inv.arguments[0] as ExecutionSpec).repo
            @Suppress("UNCHECKED_CAST")
            sessionEnds += inv.arguments[1] as (UUID, Boolean) -> Unit
            true
        }
        listOf("backend", "listener").forEach { File(reposDir, "$it/.git").mkdirs() }
        starts = startsInPlace(agentSessionManager)
        deliveryService = buildService()
    }

    /** [deliveryService], with [researchConflicts] as its collaborator — null, as in every test but the ones about it. */
    private fun buildService(researchConflicts: ResearchConflicts? = null) =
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
            Mockito.mock(ExternalAgentDispatchService::class.java),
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
            starts,
            Mockito.mock(JiraHandoverService::class.java),
            // snapshotReading stays null (unused here); named so it is skipped rather than mistaken for this one.
            researchConflicts = researchConflicts,
        )

    @AfterEach
    fun tearDown() {
        AuditNote.take()
    }

    /** One copy of the task: two repositories, backend first, in [phase] (one of [phases]) at [index] and [status]. */
    private fun copy(
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
        index: Int = 0,
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
        repos: List<String> = listOf("backend", "listener"),
        phases: String = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
    ): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-50",
                summary = "Fix the thing",
                phases = phases,
                phase = phase,
                phaseStatus = status,
                currentRepoIndex = index,
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        repos.forEach { t.repoTargets.add(DeliveryRepoTarget(taskId = id, repo = it, branch = "ACME-50-AI-fix")) }
        return t
    }

    /** Starts [phase] (one of [phases]) on a copy of its own and answers the first session's end — the way into the code under test. */
    private fun firstSessionStarted(
        repos: List<String> = listOf("backend", "listener"),
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
        phases: String = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
    ): (UUID, Boolean) -> Unit {
        `when`(repository.findById(id)).thenReturn(Optional.of(copy(status = PhaseStatus.PENDING, repos = repos, phase = phase, phases = phases)))
        deliveryService.startPhase(id)
        assertThat(started).containsExactly(repos.first())
        return sessionEnds.single()
    }

    /** The session's end loads [worked]; everything after it loads [fresh]. */
    private fun loads(
        worked: DeliveryTask,
        fresh: DeliveryTask,
    ) {
        `when`(repository.findById(id)).thenReturn(Optional.of(worked), Optional.of(fresh))
    }

    /** What the wrap-up of backend's session decides, on the copy it is handed: the pull request it opened, an insight. */
    private fun backendSessionOpensAPullRequest() {
        doAnswer { inv ->
            val task = inv.arguments[0] as DeliveryTask
            val target = inv.arguments[1] as DeliveryRepoTarget
            target.branchCreated = true
            target.prUrl = "https://github.com/o/${target.repo}/pull/5"
            target.reviewMonitorActive = true
            task.insights.add(
                DeliveryInsight(taskId = id, phase = task.phase, source = "review (${target.repo})", summary = "cache the totals"),
            )
            null
        }.`when`(deliveryLifecycleService).onTargetComplete(anyType(DeliveryTask::class.java), anyType(DeliveryRepoTarget::class.java))
    }

    @Test
    fun `the next repository starts on the task as it is now, carrying what the session decided`() {
        val sessionEnded = firstSessionStarted()
        backendSessionOpensAPullRequest()
        val worked = copy()
        val fresh = copy()
        // Changed by somebody else while backend's session was being wrapped up.
        fresh.autopilot = true
        fresh.repoTargets.single { it.repo == "listener" }.approvalCount = 1
        loads(worked, fresh)

        sessionEnded(id, true)

        assertThat(started).containsExactly("backend", "listener")
        assertThat(fresh.currentRepoIndex).isEqualTo(1)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        val backend = fresh.repoTargets.single { it.repo == "backend" }
        assertThat(backend.prUrl).isEqualTo("https://github.com/o/backend/pull/5")
        assertThat(backend.branchCreated).isTrue()
        assertThat(backend.reviewMonitorActive).isTrue()
        assertThat(fresh.autopilot).isTrue()
        assertThat(fresh.repoTargets.single { it.repo == "listener" }.approvalCount).isEqualTo(1)
        // The next session's start works on the copy the hand-over wrote, not on the one loaded before the wrap-up.
        verify(taskLog).append(sameAs(fresh), containsText("SESSION START: listener"), ArgumentMatchers.eq(false))
        verify(repository, never()).save(sameAs(worked))
    }

    /** What an external agent recommended was about the pull request it opened, not about the one a local session replaced it with. */
    @Test
    fun `a pull request the session replaced takes the agent's recommended reviewers with it`() {
        val sessionEnded = firstSessionStarted()
        doAnswer { inv ->
            val target = inv.arguments[1] as DeliveryRepoTarget
            target.prUrl = "https://github.com/o/${target.repo}/pull/6"
            target.forgetPrStatus()
            null
        }.`when`(deliveryLifecycleService).onTargetComplete(anyType(DeliveryTask::class.java), anyType(DeliveryRepoTarget::class.java))
        val worked = copy().also { it.repoTargets.single { t -> t.repo == "backend" }.recommendedReviewers = "alice" }
        val fresh = copy().also { it.repoTargets.single { t -> t.repo == "backend" }.recommendedReviewers = "alice" }
        loads(worked, fresh)

        sessionEnded(id, true)

        assertThat(fresh.repoTargets.single { it.repo == "backend" }.recommendedReviewers).isNull()
    }

    /**
     * The answers owed on a pull request and the CI-fix sessions spent on it go with it: cleared on the copy the wrap-up ran
     * on, which is never saved, and so on the task as it is.
     */
    @Test
    fun `a pull request the session replaced takes its owed answers and CI-fix count with it`() {
        val sessionEnded = firstSessionStarted()
        doAnswer { inv ->
            val target = inv.arguments[1] as DeliveryRepoTarget
            target.prUrl = "https://github.com/o/${target.repo}/pull/6"
            target.forgetPrStatus()
            null
        }.`when`(deliveryLifecycleService).onTargetComplete(anyType(DeliveryTask::class.java), anyType(DeliveryRepoTarget::class.java))
        val owing = { task: DeliveryTask ->
            task.repoTargets.single { it.repo == "backend" }.apply {
                prUrl = "https://github.com/o/backend/pull/5"
                reviewOwedCommentIds = "5,6"
                ciFixAttempts = 2
            }
            task
        }
        val worked = owing(copy())
        val fresh = owing(copy())
        loads(worked, fresh)

        sessionEnded(id, true)

        val backend = fresh.repoTargets.single { it.repo == "backend" }
        assertThat(backend.prUrl).isEqualTo("https://github.com/o/backend/pull/6")
        assertThat(backend.reviewOwedCommentIds).isNull()
        assertThat(backend.ciFixAttempts).isZero()
    }

    @Test
    fun `the insights a session reported are added once, to the copy that is written`() {
        val sessionEnded = firstSessionStarted()
        backendSessionOpensAPullRequest()
        val worked = copy()
        val fresh = copy()
        loads(worked, fresh)

        sessionEnded(id, true)

        assertThat(fresh.insights.map { it.summary }).containsExactly("cache the totals")
        verify(repository, never()).save(sameAs(worked))
    }

    @Test
    fun `a Stop while the session was being wrapped up stands, and the log says why the next repository did not start`() {
        val sessionEnded = firstSessionStarted()
        backendSessionOpensAPullRequest()
        val fresh = copy(status = PhaseStatus.FAILED)
        loads(copy(), fresh)

        sessionEnded(id, true)

        assertThat(started).containsExactly("backend")
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(fresh.currentRepoIndex).isEqualTo(0)
        assertThat(taskLog.textAppendedTo(fresh)).contains("listener was not started", "FAILED")
        // What the session did is still recorded: the pull request exists whatever happened to the task.
        assertThat(fresh.repoTargets.single { it.repo == "backend" }.prUrl).isEqualTo("https://github.com/o/backend/pull/5")
    }

    @Test
    fun `an approval made meanwhile is not walked over either`() {
        val sessionEnded = firstSessionStarted()
        val fresh = copy(status = PhaseStatus.PENDING, phase = DeliveryPhase.REVIEW)
        loads(copy(), fresh)

        sessionEnded(id, true)

        assertThat(started).containsExactly("backend")
        assertThat(fresh.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.PENDING)
        assertThat(fresh.currentRepoIndex).isEqualTo(0)
        assertThat(taskLog.textAppendedTo(fresh)).contains("listener was not started")
    }

    @Test
    fun `a next repository that cannot be started fails the phase and says why in the log`() {
        val sessionEnded = firstSessionStarted()
        val fresh = copy()
        loads(copy(), fresh)
        refuseStarts = true

        sessionEnded(id, true)

        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(fresh.currentRepoIndex).describedAs("the repository that could not start").isEqualTo(1)
        assertThat(taskLog.textAppendedTo(fresh)).contains("--- start failed: Could not start Claude session")
    }

    /** The same accept as any start: the task's place, the slot the finished session kept, the marker; then the worker. */
    @Test
    fun `the next repository is started like any start - accepted, prepared, and launched in the slot it reserved`() {
        val sessionEnded = firstSessionStarted()
        val fresh = copy()
        loads(copy(), fresh)

        sessionEnded(id, true)

        assertThat(started).containsExactly("backend", "listener")
        assertThat(launchedSpecs.map { it.reserved }).containsExactly(true, true)
        verify(agentSessionManager, times(2)).reserveSlot(id)
        assertThat(taskLog.textAppendedTo(fresh)).contains("--- preparing: backend, listener ---")
        assertThat(fresh.startRequestedAt).isNull()
        assertThat(starts.isPreparing(id)).isFalse()
    }

    /** No longer silent: the slot the next repository needed is not there, and the card says so. */
    @Test
    fun `a next repository with no free session slot fails the phase with the reason`() {
        val sessionEnded = firstSessionStarted()
        val fresh = copy()
        loads(copy(), fresh)
        `when`(agentSessionManager.reserveSlot(id)).thenThrow(NoFreeSessionSlot(2))

        sessionEnded(id, true)

        assertThat(started).containsExactly("backend")
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(fresh.currentRepoIndex).isEqualTo(1)
        assertThat(
            taskLog.textAppendedTo(fresh),
        ).contains("\n--- listener could not be started: No free session slot: all 2 session slots of the server are in use. ---\n")
    }

    /** Somebody's Retry & continue took the task between the hand-over and the next start: that start owns it now. */
    @Test
    fun `a start of the task already being prepared keeps the next repository from starting, and the phase from failing`() {
        val sessionEnded = firstSessionStarted()
        val fresh = copy()
        loads(copy(), fresh)
        starts.begin(id, "ACME-50")

        sessionEnded(id, true)

        assertThat(started).containsExactly("backend")
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(taskLog.textAppendedTo(fresh)).contains("\n--- listener was not started: A start is already being prepared for ACME-50. ---\n")
    }

    @Test
    fun `a GitHub token problem the session hit stops the phase on the task as it is now`() {
        val sessionEnded = firstSessionStarted()
        val worked = copy()
        val fresh = copy()
        fresh.autopilot = true
        loads(worked, fresh)
        doAnswer { inv ->
            // What TaskGitHubTroubleService.record does with failPhase = true.
            val task = inv.arguments[0] as DeliveryTask
            task.githubTokenError = "kate@acme.example's token cannot push to backend"
            task.githubTokenErrorAt = Instant.now()
            task.phaseStatus = PhaseStatus.FAILED
            null
        }.`when`(deliveryLifecycleService).onTargetComplete(anyType(DeliveryTask::class.java), anyType(DeliveryRepoTarget::class.java))

        sessionEnded(id, true)

        assertThat(started).describedAs("the next repository would hit the same refusal").containsExactly("backend")
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(fresh.githubTokenError).isEqualTo("kate@acme.example's token cannot push to backend")
        assertThat(fresh.autopilot).isTrue()
        verify(repository, never()).save(sameAs(worked))
    }

    /** A Retry & continue keeps the card's last problem, so the session can record the very same words again. */
    @Test
    fun `the same token problem recorded again by this session still stops the phase`() {
        val sessionEnded = firstSessionStarted()
        val earlier = Instant.now().minusSeconds(3600)
        val worked = copy().apply { githubTokenError = "the token cannot push to backend" }.apply { githubTokenErrorAt = earlier }
        val fresh = copy().apply { githubTokenError = "the token cannot push to backend" }.apply { githubTokenErrorAt = earlier }
        loads(worked, fresh)
        doAnswer { inv ->
            val task = inv.arguments[0] as DeliveryTask
            task.githubTokenError = "the token cannot push to backend"
            task.githubTokenErrorAt = Instant.now()
            task.phaseStatus = PhaseStatus.FAILED
            null
        }.`when`(deliveryLifecycleService).onTargetComplete(anyType(DeliveryTask::class.java), anyType(DeliveryRepoTarget::class.java))

        sessionEnded(id, true)

        assertThat(started).containsExactly("backend")
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(fresh.githubTokenErrorAt).isAfter(earlier)
    }

    /** A failed session never gets here — its end does not call back — so a FAILED task at this point is somebody's Stop. */
    @Test
    fun `the autopilot does not advance a phase that was stopped while its last session was being wrapped up`() {
        val sessionEnded = firstSessionStarted(repos = listOf("backend"))
        val fresh = copy(status = PhaseStatus.FAILED, repos = listOf("backend")).apply { autopilot = true }
        fresh.repoTargets.single().prUrl = "https://github.com/o/backend/pull/5"
        loads(copy(repos = listOf("backend")).apply { autopilot = true }, fresh)
        // Every repository has its pull request: "Approve anyway" territory, which a Stop must not turn into an advance.
        `when`(deliveryLifecycleService.implementWorkComplete(anyType(DeliveryTask::class.java))).thenReturn(true)

        sessionEnded(id, true)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        // An autopilot that silently does not advance looks like one that is broken: the log says why.
        assertThat(taskLog.textAppendedTo(fresh)).contains(
            "\n--- the autopilot did not advance: the task changed while backend's session was being wrapped up (now IMPLEMENT, FAILED) ---\n",
        )
    }

    @Test
    fun `a task without the autopilot that changed during the wrap-up gets no autopilot line`() {
        val sessionEnded = firstSessionStarted(repos = listOf("backend"))
        val fresh = copy(status = PhaseStatus.FAILED, repos = listOf("backend"))
        loads(copy(repos = listOf("backend")), fresh)

        sessionEnded(id, true)

        assertThat(taskLog.textAppendedTo(fresh)).doesNotContain("autopilot")
    }

    /**
     * A task queued for auto-start and then started by hand used to keep its queue banner, and the queue job later
     * auto-started its next PENDING phase — one nobody had queued.
     */
    @Test
    fun `starting a phase takes the task out of the auto-start queue`() {
        val task = copy(status = PhaseStatus.PENDING).apply { queued = true }.apply { queuedAt = Instant.now() }
        `when`(repository.findById(id)).thenReturn(Optional.of(task))

        deliveryService.startPhase(id)

        assertThat(task.queued).isFalse()
        assertThat(task.queuedAt).isNull()
    }

    @Test
    fun `so does Retry and continue`() {
        val task = copy(status = PhaseStatus.FAILED).apply { queued = true }.apply { queuedAt = Instant.now() }
        `when`(repository.findById(id)).thenReturn(Optional.of(task))

        deliveryService.continuePhase(id)

        assertThat(task.queued).isFalse()
        assertThat(task.queuedAt).isNull()
    }

    /**
     * Leaving a task's last phase closes it and tells Jira to merge to prod. The autopilot hands a task onward, it never
     * closes one — whichever phase is last, not only a REVIEW.
     */
    @Test
    fun `the autopilot does not close a task whose last phase the session just finished`() {
        val sessionEnded = firstSessionStarted(repos = listOf("backend"))
        val endsAtImplement = {
            copy(repos = listOf("backend")).apply {
                autopilot = true
                phases = "PLAN,IMPLEMENT"
            }
        }
        val fresh = endsAtImplement()
        loads(endsAtImplement(), fresh)

        sessionEnded(id, true)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.IMPLEMENT)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        // An autopilot that silently does not advance looks like one that is broken.
        assertThat(taskLog.textAppendedTo(fresh)).contains("the autopilot stops at IMPLEMENT")
    }

    @Test
    fun `the autopilot advances from where the last session left the task`() {
        val sessionEnded = firstSessionStarted(repos = listOf("backend"))
        val fresh = copy(repos = listOf("backend")).apply { autopilot = true }
        loads(copy(repos = listOf("backend")).apply { autopilot = true }, fresh)

        sessionEnded(id, true)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.REVIEW)
    }

    // ── Research that named conflicts between the sources holds the autopilot ──────

    private val researchPhases = "RESEARCH,DESIGN"

    @Test
    fun `a RESEARCH session that named conflicts between the sources holds the autopilot instead of advancing`() {
        val conflicts =
            Mockito.mock(ResearchConflicts::class.java) { call ->
                if (call.method.name == "afterLocalResearch") true else null
            }
        deliveryService = buildService(conflicts)
        val sessionEnded = firstSessionStarted(repos = listOf("backend"), phase = DeliveryPhase.RESEARCH, phases = researchPhases)
        val fresh = copy(repos = listOf("backend"), phase = DeliveryPhase.RESEARCH, phases = researchPhases).apply { autopilot = true }
        loads(copy(repos = listOf("backend"), phase = DeliveryPhase.RESEARCH, phases = researchPhases).apply { autopilot = true }, fresh)

        sessionEnded(id, true)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.RESEARCH)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verify(conflicts).afterLocalResearch(fresh)
    }

    @Test
    fun `a RESEARCH session that named no conflicts advances the autopilot as before`() {
        val conflicts =
            Mockito.mock(ResearchConflicts::class.java) { call ->
                if (call.method.name == "afterLocalResearch") false else null
            }
        deliveryService = buildService(conflicts)
        val sessionEnded = firstSessionStarted(repos = listOf("backend"), phase = DeliveryPhase.RESEARCH, phases = researchPhases)
        val fresh = copy(repos = listOf("backend"), phase = DeliveryPhase.RESEARCH, phases = researchPhases).apply { autopilot = true }
        loads(copy(repos = listOf("backend"), phase = DeliveryPhase.RESEARCH, phases = researchPhases).apply { autopilot = true }, fresh)

        sessionEnded(id, true)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.DESIGN)
        verify(conflicts).afterLocalResearch(fresh)
    }

    @Test
    fun `a phase other than RESEARCH never asks ResearchConflicts for its conflicts`() {
        // A plain mock, not the no-interactions-at-all kind: toResponse() asks cardInfo() of every task it renders
        // (startPhase's own return included), and cardInfo decides RESEARCH-or-not by itself. What must never
        // happen outside RESEARCH is afterLocalResearch — the call that would hold the autopilot.
        val conflicts = Mockito.mock(ResearchConflicts::class.java)
        deliveryService = buildService(conflicts)
        val sessionEnded = firstSessionStarted(repos = listOf("backend"), phase = DeliveryPhase.DESIGN, phases = "DESIGN,PLAN")
        val fresh = copy(repos = listOf("backend"), phase = DeliveryPhase.DESIGN, phases = "DESIGN,PLAN").apply { autopilot = true }
        loads(copy(repos = listOf("backend"), phase = DeliveryPhase.DESIGN, phases = "DESIGN,PLAN").apply { autopilot = true }, fresh)

        sessionEnded(id, true)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.PLAN)
        verify(conflicts, never()).afterLocalResearch(fresh)
    }
}
