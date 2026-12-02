package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LogArchiveReason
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
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.mockito.Mockito.inOrder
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

private fun <T> sameAs(value: T): T = ArgumentMatchers.same(value) ?: value

private fun containsText(text: String): String = ArgumentMatchers.contains(text) ?: text

/**
 * What a guided run does: a rework scoped to some of a task's repositories — which sessions run, what their
 * prompts carry, and when the scope is dropped again — and a phase started from a chat brief.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceReworkScopeTest {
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

    /** Working dir → prompt, in the order sessions were started. */
    private val started = mutableListOf<Pair<String?, String>>()

    /** The ends of the sessions started, waiting for their launch to be over. */
    private val sessionEnds = ArrayDeque<() -> Unit>()

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(settings.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(settings.getString(DeliverySettingKeys.PR_TITLE_FORMAT, "{issueKey} [AI]: {description}"))
            .thenReturn("{issueKey} [AI]: {description}")
        // getStringMap is left unstubbed on purpose: Mockito returns an empty map for map-returning methods,
        // which is what the Jira-status lookups in toResponse() need.
        `when`(repository.save(anyType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        `when`(workspaceManager.sessionDir(ArgumentMatchers.anyString(), ArgumentMatchers.anyString()))
            .thenAnswer { File(reposDir, it.arguments[0] as String) }
        // Every target's worktree resolves to ".worktrees/<repo>"; the prompt build needs no Jira.
        `when`(workspaceManager.prepare(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(), anyType(WorkspaceSpec::class.java)))
            .thenAnswer { ".worktrees/${it.arguments[0] as String}" }
        `when`(jiraClient.getIssue(ArgumentMatchers.anyString())).thenThrow(RuntimeException("offline"))
        `when`(agentSessionManager.engineIdFor(anyType(UUID::class.java), ArgumentMatchers.anyString())).thenReturn(EngineId.CLAUDE.id)
        // A started session completes as soon as its launch is over, which is what chains the next target — the real
        // callback path. Its end leaves the task waiting for approval, as the session manager's does: the hand-over starts
        // from there.
        `when`(
            phaseExecutor.startForTask(
                anyType(ExecutionSpec::class.java),
                anyCallback(),
            ),
        ).thenAnswer { inv ->
            val spec = inv.arguments[0] as ExecutionSpec
            started += spec.workingDir to spec.prompt
            sessionEnds +=
                {
                    repository.findById(spec.taskId).get().phaseStatus = PhaseStatus.WAITING_APPROVAL
                    (inv.arguments[1] as ((UUID, Boolean) -> Unit)?)?.invoke(spec.taskId, true)
                }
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
                // Each start is prepared on the caller's thread; the session it launched ends once the launch is over.
                PhaseStarts(agentSessionManager) { work ->
                    work.run()
                    while (sessionEnds.isNotEmpty()) sessionEnds.removeFirst()()
                },
                Mockito.mock(JiraHandoverService::class.java),
            )
        grantSlots(agentSessionManager)
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        // requestChanges leaves an AuditNote for the audit aspect, which takes (and thereby clears) it on the
        // way out. There is no aspect here, so the note would stay on the shared JUnit thread and leak into
        // whatever test class runs next — AuditNoteTest asserts an untouched thread is clean.
        AuditNote.take()
    }

    /** WAITING_APPROVAL IMPLEMENT task; each repo is initialized on disk so the run is not refused. */
    private fun task(vararg repos: String): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-10",
                summary = "Fix the thing",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = DeliveryPhase.IMPLEMENT,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
            )
        val id = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        repos.forEach { repo ->
            File(reposDir, "$repo/.git").mkdirs()
            t.repoTargets.add(
                DeliveryRepoTarget(taskId = id, repo = repo, branch = "ACME-10-AI-fix", prUrl = "https://github.com/Org/$repo/pull/7")
                    .apply { approvalCount = 2 },
            )
        }
        `when`(repository.findById(id)).thenReturn(Optional.of(t))
        return t
    }

    @Test
    fun `a scoped request-changes runs only the selected repositories and feeds every one of them`() {
        val t = task("backend", "listener", "web")
        val untouched = t.repoTargets.first { it.repo == "listener" }

        val response = deliveryService.requestChanges(t.id!!, "the totals are wrong", listOf("web", "backend"))

        assertEquals(
            listOf(".worktrees/backend", ".worktrees/web"),
            started.map { it.first },
            "one session per scoped repo, in targetsSorted order",
        )
        assertTrue(started.all { it.second.contains("the totals are wrong") }, "every scoped session hears the feedback")
        verify(deliveryLifecycleService).onTargetComplete(t, t.repoTargets.first { it.repo == "backend" })
        verify(deliveryLifecycleService).onTargetComplete(t, t.repoTargets.first { it.repo == "web" })
        verify(deliveryLifecycleService, never()).onTargetComplete(t, untouched)
        assertEquals(PhaseStatus.WAITING_APPROVAL, t.phaseStatus, "the run went through to its last repository")
        assertEquals("https://github.com/Org/listener/pull/7", untouched.prUrl, "an out-of-scope repo is left alone")
        assertEquals(2, untouched.approvalCount)
        assertEquals("backend,web", t.reworkRepos)
        assertEquals("backend,web", t.feedbackHistory.single().repos)
        assertTrue(
            taskLog.textAppendedTo(t).contains("--- REQUEST CHANGES (backend, web) by kate@acme.example ---"),
            "the log answers where changes were expected: ${taskLog.textAppendedTo(t)}",
        )
        assertEquals(1, t.currentRepoIndex, "the walk ended on the last repository in scope")
        assertEquals(listOf("backend", "web"), response.reworkRepos, "the card is told what the run covers")
        assertEquals(listOf("backend", "web"), response.feedbackHistory.single().repos)
    }

    @Test
    fun `a scope that excludes the primary repository runs only the others`() {
        val t = task("backend", "listener")

        deliveryService.requestChanges(t.id!!, "only the listener side is wrong", listOf("listener"))

        assertEquals(listOf(".worktrees/listener"), started.map { it.first })
        verify(deliveryLifecycleService, never()).onTargetComplete(t, t.repoTargets.first { it.repo == "backend" })
        assertEquals(PhaseStatus.WAITING_APPROVAL, t.phaseStatus, "the run went through to its last repository")
    }

    @Test
    fun `a scoped run interrupted mid-chain resumes on the remaining repositories only`() {
        val t = task("backend", "listener", "web")
        t.reworkRepos = "listener,web"
        t.currentRepoIndex = 1 // listener already ran; web is what is left
        t.phaseStatus = PhaseStatus.FAILED

        deliveryService.continuePhase(t.id!!)

        assertEquals(listOf(".worktrees/web"), started.map { it.first }, "the tail of the scope, not the whole run")
        assertEquals(PhaseStatus.WAITING_APPROVAL, t.phaseStatus, "the run went through to its last repository")
        assertEquals("listener,web", t.reworkRepos)
    }

    @Test
    fun `an unscoped request-changes runs every repository and keeps the historic log marker`() {
        val t = task("backend", "listener")

        deliveryService.requestChanges(t.id!!, "the totals are wrong", null)

        assertEquals(listOf(".worktrees/backend", ".worktrees/listener"), started.map { it.first })
        assertTrue(started.all { it.second.contains("the totals are wrong") })
        assertNull(t.reworkRepos)
        assertNull(t.feedbackHistory.single().repos)
        assertTrue(taskLog.textAppendedTo(t).contains("--- REQUEST CHANGES ---"), "unscoped marker stays verbatim")
    }

    /** A person stepped in: a build still red after their changes gets its CI-fix sessions again, where they asked. */
    @Test
    fun `request-changes gives the repositories in scope their CI-fix sessions back`() {
        val t = task("backend", "listener")
        t.repoTargets.forEach { it.ciFixAttempts = 4 }

        deliveryService.requestChanges(t.id!!, "the build is red: the totals test", listOf("backend"))

        assertEquals(0, t.repoTargets.first { it.repo == "backend" }.ciFixAttempts)
        assertEquals(4, t.repoTargets.first { it.repo == "listener" }.ciFixAttempts, "out of scope, so not touched")
    }

    @Test
    fun `selecting every repository leaves no scope behind`() {
        val t = task("backend", "listener")

        deliveryService.requestChanges(t.id!!, "the totals are wrong", listOf("backend", "listener"))

        assertNull(t.reworkRepos)
        assertEquals(2, started.size)
    }

    @Test
    fun `a repository that is not on the task is refused before anything runs`() {
        val t = task("backend", "listener")

        assertThrows(IllegalArgumentException::class.java) { deliveryService.requestChanges(t.id!!, "fix it", listOf("nope")) }

        assertTrue(started.isEmpty())
        assertNull(t.reworkRepos)
    }

    @Test
    fun `a run the guards refuse leaves no scope behind`() {
        val t = task("backend", "listener")
        // The repository was never cloned, so runPhase refuses the run — after the scope was resolved.
        File(reposDir, "listener/.git").deleteRecursively()

        assertThrows(IllegalStateException::class.java) { deliveryService.requestChanges(t.id!!, "the totals are wrong", listOf("backend")) }

        assertNull(t.reworkRepos, "a rejected run must not leave a scope for the next one to inherit")
        assertTrue(started.isEmpty())
    }

    @Test
    fun `request-changes is refused while a session is still running`() {
        val t = task("backend", "listener")
        `when`(agentSessionManager.isSessionActive(t.id!!)).thenReturn(true)
        `when`(agentSessionManager.isBusy(t.id!!)).thenReturn(true)

        val refused =
            assertThrows(IllegalStateException::class.java) { deliveryService.requestChanges(t.id!!, "the totals are wrong", listOf("backend")) }

        assertEquals("A session is still running for this task — wait for it to finish, or stop it first", refused.message)

        assertTrue(started.isEmpty(), "nothing may start under a live session")
        assertNull(t.reworkRepos, "and no scope may be left behind")
    }

    /**
     * Mid-chain the session that ended keeps the task's slot while its completion files the documents and starts the next
     * repository in it: the task is WAITING_APPROVAL then, and no session is alive.
     */
    @Test
    fun `request-changes is refused while a finished session's completion still holds the task's slot`() {
        val t = task("backend", "listener")
        `when`(agentSessionManager.isBusy(t.id!!)).thenReturn(true)

        val refused =
            assertThrows(IllegalStateException::class.java) { deliveryService.requestChanges(t.id!!, "the totals are wrong", listOf("backend")) }

        // Nothing is running to stop: the session ended and its wrap-up is filing the documents.
        assertEquals("IMPLEMENT of ACME-10 is finishing its session; try again in a few seconds.", refused.message)

        assertTrue(started.isEmpty(), "nothing may start in the slot the run is handing on")
        assertNull(t.reworkRepos, "and no scope may be left behind")
    }

    /**
     * A phase that died halfway keeps its branch, its commits and its PR, so an explanation of what went
     * wrong is the cheap fix — full rework, which deletes all three, used to be the only option offered.
     */
    @Test
    fun `a failed phase takes request-changes and re-runs its whole scope with the feedback`() {
        val t = task("backend", "listener")
        t.phaseStatus = PhaseStatus.FAILED
        t.currentRepoIndex = 1 // where the failed run stopped — a rework starts over, it does not resume

        deliveryService.requestChanges(t.id!!, "the migration is missing", null)

        assertEquals(listOf(".worktrees/backend", ".worktrees/listener"), started.map { it.first })
        assertTrue(started.all { it.second.contains("the migration is missing") })
        assertEquals("the migration is missing", t.feedbackHistory.single().comment)
    }

    /**
     * The watchdog gives up on a hung session without killing it (failTask), so a FAILED task can still own
     * a live one. Refusing there would leave it no way out but a full rework — Retry & continue aborts it,
     * and so does this.
     */
    @Test
    fun `request-changes on a failed phase aborts the session the watchdog abandoned`() {
        val t = task("backend")
        t.phaseStatus = PhaseStatus.FAILED
        `when`(agentSessionManager.isSessionActive(t.id!!)).thenReturn(true)
        `when`(agentSessionManager.isBusy(t.id!!)).thenReturn(true)

        deliveryService.requestChanges(t.id!!, "it hung on the same file twice", null)

        verify(agentSessionManager).abortSession(t.id!!)
        assertEquals(listOf(".worktrees/backend"), started.map { it.first })
    }

    @Test
    fun `request-changes is refused on a phase nobody has run yet`() {
        val t = task("backend", "listener")
        t.phaseStatus = PhaseStatus.PENDING

        assertThrows(IllegalStateException::class.java) { deliveryService.requestChanges(t.id!!, "fix it", listOf("backend")) }

        assertTrue(started.isEmpty(), "there is no attempt to rework")
        assertNull(t.reworkRepos)
    }

    @Test
    fun `a plain phase start drops the scope and runs every repository again`() {
        val t = task("backend", "listener")
        t.reworkRepos = "listener"
        t.phaseStatus = PhaseStatus.PENDING

        deliveryService.startPhase(t.id!!)

        assertNull(t.reworkRepos)
        assertEquals(listOf(".worktrees/backend", ".worktrees/listener"), started.map { it.first })
    }

    @Test
    fun `advancePhase drops the scope`() {
        val t = task("backend", "listener")
        t.reworkRepos = "listener"

        deliveryService.advancePhase(t.id!!)

        assertNull(t.reworkRepos)
    }

    @Test
    fun `Retry and continue keeps the scope and resumes inside it`() {
        val t = task("backend", "listener")
        t.reworkRepos = "listener"
        t.currentRepoIndex = 0 // index 0 of the SCOPE is listener, not backend
        t.phaseStatus = PhaseStatus.FAILED

        deliveryService.continuePhase(t.id!!)

        assertEquals("listener", t.reworkRepos)
        assertEquals(listOf(".worktrees/listener"), started.map { it.first })
    }

    @Test
    fun `a full-rework relaunch keeps both the scope and the marker its caller wrote`() {
        val t = task("backend", "listener")
        t.reworkRepos = "listener"
        t.phaseStatus = PhaseStatus.PENDING
        t.logOutput = "--- FULL REWORK from IMPLEMENT (listener) by kate@acme.example ---\n"

        deliveryService.relaunchAfterFullRework(t.id!!, null)

        assertEquals("listener", t.reworkRepos)
        assertTrue(taskLog.replacementsOf(t).isEmpty(), "the marker must survive the relaunch")
        assertEquals(listOf(".worktrees/listener"), started.map { it.first })
    }

    /**
     * A brief is what a phase is *given*, not a complaint about what it produced. Recording it as a change
     * request put a chat's output in the Feedback tab, which is the log of reworks people asked for.
     */
    @Test
    fun `a phase started from a chat brief records a brief, not a change request`() {
        val t = task("backend")
        t.phaseStatus = PhaseStatus.PENDING

        deliveryService.startPhaseWithContext(t.id!!, "Cache the invoice report per company.")

        assertTrue(started.single().second.contains("Cache the invoice report per company."), "the brief reaches the session")
        assertTrue(
            taskLog.textAppendedTo(t).contains("--- CHAT BRIEF by kate@acme.example ---"),
            "the log says what kind of guidance this was: ${taskLog.textAppendedTo(t)}",
        )
        // A fresh start wipes the log first, then writes its markers — the other way round would wipe them too.
        val order = inOrder(taskLog)
        order.verify(taskLog).replace(
            sameAs(t),
            ArgumentMatchers.isNull(),
            ArgumentMatchers.eq(LogArchiveReason.PHASE_STARTED) ?: LogArchiveReason.PHASE_STARTED,
            ArgumentMatchers.eq(DeliveryPhase.IMPLEMENT) ?: DeliveryPhase.IMPLEMENT,
        )
        order.verify(taskLog).append(sameAs(t), containsText("--- CHAT BRIEF"), ArgumentMatchers.eq(false))
        order.verify(taskLog).append(sameAs(t), containsText("=== SESSION START: backend (IMPLEMENT) ==="), ArgumentMatchers.eq(false))
        assertTrue(t.feedbackHistory.isEmpty(), "the Feedback tab stays about change requests")
    }

    @Test
    fun `every repository of a brief-started run hears the brief`() {
        val t = task("backend", "listener")
        t.phaseStatus = PhaseStatus.PENDING

        deliveryService.startPhaseWithContext(t.id!!, "Cache the invoice report per company.")

        assertEquals(listOf(".worktrees/backend", ".worktrees/listener"), started.map { it.first })
        assertTrue(started.all { it.second.contains("Cache the invoice report per company.") })
    }
}
