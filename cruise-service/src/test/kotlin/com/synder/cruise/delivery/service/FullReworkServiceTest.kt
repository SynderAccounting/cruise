package com.synder.cruise.delivery.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.delivery.docs.DisabledPhaseDocumentStore
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.domain.BugFixFeedbackSource
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryBugFixFeedback
import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.LogArchiveReason
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarification
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixFeedbackRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.domain.SnapshotTrigger
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Collections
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
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun <T> sameAs(value: T): T = ArgumentMatchers.same(value) ?: value

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FullReworkServiceTest {
    @Mock lateinit var settingsResolver: DeliverySettingsResolver

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var handovers: JiraHandoverRepository

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var bugFixRepository: DeliveryBugFixRepository

    @Mock lateinit var bugFixPrRepository: DeliveryBugFixPrRepository

    @Mock lateinit var bugFixFeedbackRepository: DeliveryBugFixFeedbackRepository

    @Mock lateinit var deliveryQaBugfixService: DeliveryQaBugfixService

    @Mock lateinit var storageTargets: DocumentStorageTargets

    @Mock lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @Mock lateinit var agentRepository: DeliveryAgentRepository

    @TempDir lateinit var base: File

    private lateinit var workspaceManager: SessionWorkspaceManager
    private lateinit var fullReworkService: FullReworkService

    /** What the rework asked the source collector for: (task, trigger, who) per request. */
    private val sourceRequests = mutableListOf<List<Any?>>()

    private val sourceCollectorService: SourceCollectorService =
        Mockito.mock(SourceCollectorService::class.java) { call ->
            if (call.method.name == "request") sourceRequests += call.arguments.toList()
            null
        }

    /** The starts handed to the pool, waiting for a test to run them. */
    private val submitted = ArrayDeque<Runnable>()

    private lateinit var starts: PhaseStarts

    @BeforeEach
    fun setUp() {
        `when`(settingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(base.absolutePath)
        `when`(settingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(settingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("Org")
        `when`(settingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn(null)
        workspaceManager = SessionWorkspaceManager(settingsResolver, GitExecutor(), credentialResolver, NodeModulesProvisioner())
        grantSlots(agentSessionManager)
        starts = PhaseStarts(agentSessionManager) { submitted += it }
        // Real teardown over the mocked GitHubClient — the GitHub calls stay verifiable.
        fullReworkService =
            FullReworkService(
                taskRepository,
                bugFixRepository,
                bugFixPrRepository,
                bugFixFeedbackRepository,
                agentSessionManager,
                workspaceManager,
                GitExecutor(),
                deliveryService,
                deliveryQaBugfixService,
                settingsResolver,
                RepoTargetTeardownService(gitHubClient, workspaceManager, GitExecutor(), settingsResolver),
                noPersonalTokens(),
                // No content store configured and the branch a target: the documents stay on the branch,
                // which is what these tests assert.
                DisabledPhaseDocumentStore(),
                storageTargets,
                externalAgentDispatchService,
                // A real policy: whether the relaunched phase runs here decides what the rework does to the branch.
                PhaseExecutorPolicyService(settingsResolver, agentRepository),
                // A real reader over no store: the documents to keep come out of the worktree, as they would.
                PhaseDocumentReader(DisabledPhaseDocumentStore(), workspaceManager, gitHubClient, settingsResolver),
                gitHubClient,
                taskLog,
                starts,
                taskWriter(taskRepository),
                handovers,
                bugFixWriter(bugFixRepository, bugFixPrRepository),
                sourceCollectorService,
            )
        `when`(storageTargets.git()).thenReturn(true)
        `when`(settingsResolver.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("local")
        `when`(settingsResolver.getString(DeliverySettingKeys.ANALYST_EXECUTOR, "local")).thenReturn("local")
    }

    /**
     * The service records an [AuditNote] for the audit summary; in production [AuditAspect] takes (and
     * thereby clears) it on the way out. There is no aspect here, so the note would stay on the shared
     * JUnit thread and leak into whatever test class runs next.
     */
    @AfterEach
    fun drainAuditNote() {
        AuditNote.take()
    }

    /** Real git repo with one commit on branch "main". */
    private fun initRepo(name: String): File {
        val dir = File(base, name).apply { mkdirs() }
        git(dir, "init", "-b", "main")
        git(dir, "config", "user.email", "t@t")
        git(dir, "config", "user.name", "t")
        File(dir, "README.md").writeText("x")
        git(dir, "add", ".")
        git(dir, "commit", "-m", "init")
        return dir
    }

    private fun git(
        dir: File,
        vararg args: String,
    ): String {
        val p = ProcessBuilder(listOf("git") + args).directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { "git ${args.joinToString(" ")} failed: $out" }
        return out
    }

    /** WAITING_APPROVAL task with one target whose branch, docs, and code live in a real worktree. */
    private fun taskWithWork(phase: DeliveryPhase = DeliveryPhase.REVIEW): DeliveryTask {
        initRepo("backend")
        val task =
            DeliveryTask(
                issueKey = "ACME-10",
                phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = phase,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
            )
        val idField =
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
        idField.set(task, UUID.randomUUID())
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI-x",
                prUrl = "https://github.com/Org/backend/pull/7",
            ).apply {
                branchCreated = true
                reviewMonitorActive = true
                approvalCount = 1
                reviewCommentsHandled = 3
                reviewDocFromAgent = true
            },
        )
        task.phaseTimings.add(DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.RESEARCH, startedAt = Instant.now()))
        task.phaseTimings.add(DeliveryPhaseTiming(taskId = task.id!!, phase = DeliveryPhase.IMPLEMENT, startedAt = Instant.now()))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        // Branch worktree with committed docs + code — exactly what a real attempt leaves behind:
        val wt = File(base, workspaceManager.prepare("backend", "ACME-10-AI-x", WorkspaceSpec.Branch("ACME-10-AI-x", "main")))
        File(wt, "docs/ACME-10").mkdirs()
        File(wt, "docs/ACME-10/research.md").writeText("# research")
        File(wt, "docs/ACME-10/design.md").writeText("# design")
        File(wt, "docs/ACME-10/plan.md").writeText("# plan")
        File(wt, "docs/ACME-10/implement.md").writeText("# implement")
        File(wt, "src.kt").writeText("bad code")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "attempt 1")
        return task
    }

    /** WAITING_APPROVAL task with two repos, each with a real branch worktree, docs, code and an open PR. */
    private fun taskWithTwoRepos(): DeliveryTask {
        initRepo("backend")
        initRepo("listener")
        val task =
            DeliveryTask(
                issueKey = "ACME-10",
                phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = DeliveryPhase.REVIEW,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
            )
        setId(task, UUID.randomUUID())
        listOf("backend" to 7, "listener" to 8).forEach { (repo, pr) ->
            task.repoTargets.add(
                DeliveryRepoTarget(
                    taskId = task.id!!,
                    repo = repo,
                    branch = "ACME-10-AI-x",
                    prUrl = "https://github.com/Org/$repo/pull/$pr",
                ).apply {
                    branchCreated = true
                    reviewMonitorActive = true
                    approvalCount = 2
                    reviewCommentsHandled = 1
                    reviewersRequested = "alice"
                    prState = "OPEN"
                    prCiState = "SUCCESS"
                },
            )
            val wt = File(base, workspaceManager.prepare(repo, "ACME-10-AI-x", WorkspaceSpec.Branch("ACME-10-AI-x", "main")))
            File(wt, "docs/ACME-10").mkdirs()
            File(wt, "docs/ACME-10/research.md").writeText("# research $repo")
            File(wt, "src.kt").writeText("bad code")
            git(wt, "add", ".")
            git(wt, "commit", "-m", "attempt 1")
        }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    @Test
    fun `full rework from IMPLEMENT preserves earlier docs on a fresh branch and relaunches`() {
        val task = taskWithWork()

        val result = fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = "wrong approach")

        // GitHub teardown:
        verify(gitHubClient).closePr("Org", "backend", 7)
        verify(gitHubClient).deleteBranch("Org", "backend", "ACME-10-AI-x")
        // Task reset:
        assertEquals(DeliveryPhase.IMPLEMENT, task.phase)
        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
        assertEquals(0, task.currentRepoIndex)
        val target = task.repoTargets.first()
        assertEquals(null, target.prUrl)
        assertFalse(target.branchCreated)
        assertFalse(target.reviewMonitorActive)
        assertEquals(0, target.approvalCount)
        assertEquals(0, target.reviewCommentsHandled)
        assertFalse(target.reviewDocFromAgent)
        // Timings of wiped phases are nulled IN PLACE (a bulk row delete under a managed EAGER
        // collection made Hibernate throw "No row with the given identifier" on flush):
        val implTiming = task.phaseTimings.first { it.phase == DeliveryPhase.IMPLEMENT }
        assertEquals(null, implTiming.startedAt)
        assertEquals(null, implTiming.completedAt)
        assertTrue(task.phaseTimings.first { it.phase == DeliveryPhase.RESEARCH }.startedAt != null, "earlier timings stay")
        // Fresh branch from base with docs restored, old work GONE:
        val wt = File(base, ".worktrees/ACME-10-AI-x/backend")
        assertTrue(File(wt, "docs/ACME-10/research.md").exists())
        assertTrue(File(wt, "docs/ACME-10/design.md").exists())
        assertTrue(File(wt, "docs/ACME-10/plan.md").exists())
        assertFalse(File(wt, "src.kt").exists(), "old implementation must be wiped")
        assertFalse(File(wt, "docs/ACME-10/implement.md").exists())
        // Relaunch with the comment through the feedback path:
        verify(deliveryService).relaunchAfterFullRework(task.id!!, "wrong approach")
        assertTrue(result.warnings.isEmpty())
    }

    /** Left from when the branch was not a storage target: excluded, the kept docs are a path `git add` refuses. */
    @Test
    fun `an exclusion left from a GitHub-off setting does not stop the kept docs being committed`() {
        val task = taskWithWork()
        File(base, "backend/.git/info/exclude").appendText("docs/ACME-10/\n")

        val result = fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        assertTrue(result.warnings.isEmpty(), "warnings: ${result.warnings}")
        val wt = File(base, ".worktrees/ACME-10-AI-x/backend")
        assertTrue(git(wt, "ls-files", "docs/ACME-10/research.md").isNotBlank(), "research.md must be committed on the fresh branch")
    }

    @Test
    fun `full rework forgets a QA hand-over and the agent's questions`() {
        // The hand-over and the questions belong to the attempt being thrown away: the task is agents' again,
        // and the next question is round 1. (The Jira sync label is deliberately not re-added.)
        val task = taskWithWork()
        task.qaHandedOverAt = Instant.now()
        task.qaTester = "Jane QA"
        task.qaClarifications +=
            QaClarification(taskId = task.id!!, phase = DeliveryPhase.PREPARATION, round = 1, question = "Which tenant?", askedAt = Instant.now())
        task.qaAgentResolution = "NEED_CLARIFICATION"
        task.qaAgentResolutionPhase = DeliveryPhase.PREPARATION

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = "wrong approach")

        assertNull(task.qaHandedOverAt)
        assertNull(task.qaTester)
        assertTrue(task.qaClarifications.isEmpty())
        // Otherwise the verdict still names PREPARATION and hides the reworked task from agents there.
        assertNull(task.qaAgentResolution)
        assertNull(task.qaAgentResolutionPhase)
    }

    @Test
    fun `full rework cuts the fresh branch from base even when a stale remote-tracking ref survives`() {
        val task = taskWithWork()
        val clone = File(base, "backend")
        // The old attempt was pushed: a remote-tracking ref exists. Deleting the branch on GitHub
        // does NOT remove this local ref — without pruning, the "fresh" branch would resurrect it.
        val staleTip = git(File(base, ".worktrees/ACME-10-AI-x/backend"), "rev-parse", "HEAD").trim()
        git(clone, "update-ref", "refs/remotes/origin/ACME-10-AI-x", staleTip)
        val baseTip = git(clone, "rev-parse", "main").trim()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        val wt = File(base, ".worktrees/ACME-10-AI-x/backend")
        val parent = git(wt, "rev-parse", "HEAD~1").trim() // HEAD is the docs-restore commit
        assertEquals(baseTip, parent, "fresh branch must start at base, not at the discarded attempt's tip")
        assertTrue(File(wt, "docs/ACME-10/research.md").exists())
        assertFalse(File(wt, "src.kt").exists())
    }

    @Test
    fun `full rework cuts from base even when the remote still has the branch and fetch resurrects its ref`() {
        val task = taskWithWork()
        val clone = File(base, "backend")
        // The attempt was pushed to a real remote. Deleting the branch on GitHub is best-effort
        // (here: the mocked client silently "succeeds" while the remote keeps the branch), and
        // prepare() fetches BEFORE branching — so origin/{branch} is re-created mid-rework.
        val remote = File(base, "backend-remote.git").apply { mkdirs() }
        git(remote, "init", "--bare")
        git(clone, "remote", "add", "origin", remote.absolutePath)
        git(clone, "push", "origin", "main")
        git(File(base, ".worktrees/ACME-10-AI-x/backend"), "push", "origin", "ACME-10-AI-x")
        val baseTip = git(clone, "rev-parse", "main").trim()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        val wt = File(base, ".worktrees/ACME-10-AI-x/backend")
        val parent = git(wt, "rev-parse", "HEAD~1").trim() // HEAD is the docs-restore commit
        assertEquals(baseTip, parent, "the re-fetched origin ref must not resurrect the discarded attempt")
        assertFalse(File(wt, "src.kt").exists())
    }

    @Test
    fun `full rework scrubs wiped-phase docs inherited from the base branch`() {
        // A previous attempt MERGED: its docs live on base, so even a perfectly fresh branch
        // starts with them — they must be deleted (and the deletion committed) or the re-run
        // reads the discarded attempt's docs as authoritative.
        val task = taskWithDocsOnBase()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        val wt = File(base, ".worktrees/ACME-10-AI-x/backend")
        assertTrue(File(wt, "docs/ACME-10/research.md").exists(), "docs of phases before fromPhase stay")
        assertTrue(File(wt, "docs/ACME-10/plan.md").exists())
        assertFalse(File(wt, "docs/ACME-10/implement.md").exists(), "wiped-phase docs from base must be scrubbed")
        assertFalse(File(wt, "docs/ACME-10/review.md").exists())
        assertTrue(git(wt, "status", "--porcelain").isBlank(), "the scrub must be committed, not left dirty")
    }

    @Test
    fun `full rework from RESEARCH scrubs every doc inherited from base`() {
        val task = taskWithDocsOnBase()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.RESEARCH, comment = null)

        val wt = File(base, ".worktrees/ACME-10-AI-x/backend")
        assertFalse(File(wt, "docs/ACME-10/research.md").exists(), "fromPhase=RESEARCH keeps nothing")
        assertFalse(File(wt, "docs/ACME-10/review.md").exists())
        assertTrue(git(wt, "status", "--porcelain").isBlank())
    }

    /** Like [taskWithWork], but the docs of a merged previous attempt sit on the BASE branch. */
    private fun taskWithDocsOnBase(): DeliveryTask {
        val clone = initRepo("backend")
        File(clone, "docs/ACME-10").mkdirs()
        listOf("research.md", "design.md", "plan.md", "implement.md", "review.md")
            .forEach { File(clone, "docs/ACME-10/$it").writeText("# merged attempt $it") }
        git(clone, "add", ".")
        git(clone, "commit", "-m", "merged attempt")
        val task =
            DeliveryTask(
                issueKey = "ACME-10",
                phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = DeliveryPhase.REVIEW,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
            )
        setId(task, UUID.randomUUID())
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI-x",
                prUrl = "https://github.com/Org/backend/pull/7",
            ).apply { branchCreated = true },
        )
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        workspaceManager.prepare("backend", "ACME-10-AI-x", WorkspaceSpec.Branch("ACME-10-AI-x", "main"))
        return task
    }

    @Test
    fun `full rework from RESEARCH preserves nothing and relaunches without guidance`() {
        val task = taskWithWork()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.RESEARCH, comment = null)

        assertEquals(DeliveryPhase.RESEARCH, task.phase)
        val wt = File(base, ".worktrees/ACME-10-AI-x/backend")
        assertFalse(File(wt, "docs/ACME-10/research.md").exists(), "fromPhase=RESEARCH keeps nothing")
        verify(deliveryService).relaunchAfterFullRework(task.id!!, null)
        verify(deliveryService, never()).startPhase(anyOfType(UUID::class.java))
    }

    @Test
    fun `a full rework from the first phase asks for the task's next snapshot before the relaunch`() {
        val task = taskWithWork()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.RESEARCH, comment = null)

        assertThat(sourceRequests).hasSize(1)
        assertThat(sourceRequests.single()[0]).isSameAs(task)
        assertThat(sourceRequests.single()[1]).isEqualTo(SnapshotTrigger.FULL_REWORK)
    }

    @Test
    fun `a full rework from a later phase keeps the snapshot the task has`() {
        val task = taskWithWork()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        assertThat(sourceRequests).isEmpty()
    }

    @Test
    fun `github failures become warnings and never abort the local teardown`() {
        val task = taskWithWork()
        doThrow(RuntimeException("github down")).`when`(gitHubClient).closePr(anyString(), anyString(), anyInt())
        doThrow(RuntimeException("github down")).`when`(gitHubClient).deleteBranch(anyString(), anyString(), anyString())

        val result = fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        assertEquals(PhaseStatus.PENDING, task.phaseStatus) // local reset completed regardless
        assertEquals(2, result.warnings.size)
        verify(deliveryService).relaunchAfterFullRework(task.id!!, null)
    }

    /**
     * Closing the pull requests takes seconds on GitHub: the reset is written onto the task as it is once they are closed.
     * Saving the copy loaded before them would have undone whatever landed meanwhile — a Jira status the sync mirrored, say.
     */
    @Test
    fun `the reset is written onto the task as it is once GitHub is done`() {
        val loaded = taskWithWork()
        val now = DeliveryTask(issueKey = "ACME-10", phases = loaded.phases, phase = DeliveryPhase.REVIEW, phaseStatus = PhaseStatus.WAITING_APPROVAL)
        setId(now, loaded.id!!)
        now.jiraStatus = "In Review"
        now.repoTargets.add(
            DeliveryRepoTarget(taskId = loaded.id!!, repo = "backend", branch = "ACME-10-AI-x", prUrl = "https://github.com/Org/backend/pull/7"),
        )
        doAnswer {
            // The Jira sync mirrored a status while GitHub closed the pull request.
            `when`(taskRepository.findById(loaded.id!!)).thenReturn(Optional.of(now))
            null
        }.`when`(gitHubClient).closePr(anyString(), anyString(), anyInt())

        fullReworkService.fullReworkTask(loaded.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        assertEquals(DeliveryPhase.IMPLEMENT, now.phase)
        assertEquals(PhaseStatus.PENDING, now.phaseStatus)
        assertNull(now.repoTargets.single().prUrl)
        assertEquals("In Review", now.jiraStatus, "what landed meanwhile stands")
        assertEquals(DeliveryPhase.REVIEW, loaded.phase, "the copy loaded before GitHub is not what was written")
    }

    @Test
    fun `full rework rejects an invalid fromPhase`() {
        val task = taskWithWork()
        assertThrows(IllegalArgumentException::class.java) {
            fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.REVIEW, comment = null) // > IMPLEMENT
        }
    }

    /** Starting over from a phase the task has not reached would skip the current phase's approval: no rework does that. */
    @Test
    fun `full rework cannot start a task over from a phase it has not reached, and tears nothing down`() {
        val task = taskWithWork()
        task.phase = DeliveryPhase.PLAN

        val refusal =
            assertThrows(IllegalArgumentException::class.java) {
                fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)
            }

        assertTrue(refusal.message!!.contains("PLAN") && refusal.message!!.contains("IMPLEMENT"), refusal.message)
        verify(gitHubClient, never()).closePr(anyString(), anyString(), anyInt())
        assertEquals(DeliveryPhase.PLAN, task.phase)
        assertEquals("https://github.com/Org/backend/pull/7", task.repoTargets.first().prUrl)
    }

    @Test
    fun `a refused fromPhase leaves a start being prepared alone`() {
        val task = taskWithWork()
        task.phase = DeliveryPhase.PLAN
        task.phaseStatus = PhaseStatus.RUNNING
        task.startRequestedAt = Instant.now()
        val start = starts.begin(task.id!!, task.issueKey)

        assertThrows(IllegalArgumentException::class.java) { fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null) }

        assertNull(start.cancellation, "a request that is refused must not have cancelled anything")
    }

    /** A rework with no GitHub organization to close the old pull requests in cancels and tears down nothing. */
    @Test
    fun `full rework with no GitHub organization is refused before it cancels or tears down anything`() {
        val task = taskWithWork()
        task.phaseStatus = PhaseStatus.RUNNING
        task.startRequestedAt = Instant.now()
        val start = starts.begin(task.id!!, task.issueKey)
        `when`(settingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("")

        val refusal =
            assertThrows(IllegalStateException::class.java) { fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null) }

        assertEquals(GitHubOrgName.NOT_SET, refusal.message)
        assertNull(start.cancellation, "nothing was cancelled")
        verify(gitHubClient, never()).closePr(anyString(), anyString(), anyInt())
        verify(agentSessionManager, never()).abortSession(anyOfType(UUID::class.java))
        assertEquals("https://github.com/Org/backend/pull/7", task.repoTargets.first().prUrl)
    }

    @Test
    fun `full rework may start the current phase over`() {
        val task = taskWithWork()
        task.phase = DeliveryPhase.PLAN

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.PLAN, comment = null)

        assertEquals(DeliveryPhase.PLAN, task.phase)
        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
    }

    @Test
    fun `full rework of a RUNNING task aborts the live session first`() {
        val task = taskWithWork()
        task.phaseStatus = PhaseStatus.RUNNING
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(true)

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        verify(agentSessionManager).abortSession(task.id!!) // kill without terminal callbacks, then teardown
        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
    }

    /** A QA hand-over under way belongs to the attempt thrown away: it ends with the rework, nothing of it written. */
    @Test
    fun `full rework during a QA hand-over ends the hand-over`() {
        val task = taskWithWork()
        task.phase = DeliveryPhase.REVIEW
        task.phases = "RESEARCH,DESIGN,PLAN,IMPLEMENT,REVIEW,PREPARATION"
        task.phaseStatus = PhaseStatus.RUNNING
        val attempt =
            JiraHandover(
                taskId = task.id!!,
                phase = DeliveryPhase.REVIEW,
                trigger = JiraHandoverTrigger.APPROVE,
                requestedBy = "ann@acme.example",
            )
        `when`(handovers.lockRunning(task.id!!)).thenReturn(attempt)

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        assertEquals(JiraHandoverState.FAILED, attempt.state)
        assertTrue(attempt.error!!.contains("started over from IMPLEMENT"))
        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
    }

    /** The rework tears down the very worktree a start may be preparing: the start is cancelled, and its worker waited for. */
    @Test
    fun `full rework cancels a start being prepared and waits for its worker before tearing anything down`() {
        val task = taskWithWork()
        task.phaseStatus = PhaseStatus.RUNNING
        task.startRequestedAt = Instant.now()
        val start = starts.begin(task.id!!, task.issueKey)
        val events = Collections.synchronizedList(mutableListOf<String>())
        // The worker's git step: it reaches its next check once the cancel is there, and gives the start up.
        starts.handOff(start) {
            while (start.cancellation == null) Thread.sleep(5)
            events += "worker gave up: ${start.cancellation}"
        }
        `when`(gitHubClient.closePr("Org", "backend", 7)).thenAnswer { events += "teardown" }
        val worker = Thread { submitted.removeFirst().run() }.apply { start() }

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        worker.join(5_000)
        assertEquals(listOf("worker gave up: full rework from IMPLEMENT", "teardown"), events.toList())
        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
        assertNull(task.startRequestedAt, "a task reset to PENDING is not being prepared")
    }

    @Test
    fun `full rework is refused while a start's worker is still in its git work, with nothing torn down`() {
        val task = taskWithWork()
        task.phaseStatus = PhaseStatus.RUNNING
        val start = starts.begin(task.id!!, task.issueKey)
        starts.handOff(start) {}
        starts.cancelWait = Duration.ofMillis(100)

        val refused =
            assertThrows(IllegalStateException::class.java) {
                fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)
            }

        assertEquals("ACME-10 is still preparing a start; try again in a minute.", refused.message)
        verify(gitHubClient, never()).closePr(anyString(), anyString(), anyInt())
        verify(deliveryService, never()).relaunchAfterFullRework(task.id!!, null)
        assertEquals(PhaseStatus.RUNNING, task.phaseStatus)
        assertEquals("full rework from IMPLEMENT", start.cancellation, "the start stays cancelled")
    }

    /**
     * A start accepted while the rework tears the worktrees down would prepare one of them again under it; the relaunch
     * that follows the teardown is a start of its own, and is not refused.
     */
    @Test
    fun `a start asked for during a full rework's teardown is refused, and the relaunch after it is not`() {
        val task = taskWithWork()
        var duringTeardown: Throwable? = null
        `when`(gitHubClient.closePr("Org", "backend", 7)).thenAnswer {
            duringTeardown = runCatching { starts.begin(task.id!!, task.issueKey) }.exceptionOrNull()
            null
        }
        var atRelaunch: PhaseStart? = null
        `when`(deliveryService.relaunchAfterFullRework(task.id!!, null)).thenAnswer {
            atRelaunch = starts.begin(task.id!!, task.issueKey)
            null
        }

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        assertTrue(duringTeardown is TaskBeingTornDown, "refused during the teardown: $duringTeardown")
        assertNotNull(atRelaunch, "the relaunch takes the task's place")
    }

    @Test
    fun `full rework works from FAILED`() {
        val task = taskWithWork()
        task.phaseStatus = PhaseStatus.FAILED

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
    }

    @Test
    fun `full rework restarts even a DONE task`() {
        val done = taskWithWork()
        done.phase = DeliveryPhase.DONE
        done.phaseStatus = PhaseStatus.COMPLETED
        done.completedAt = Instant.now()

        fullReworkService.fullReworkTask(done.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        assertEquals(DeliveryPhase.IMPLEMENT, done.phase)
        assertEquals(PhaseStatus.PENDING, done.phaseStatus)
        assertEquals(null, done.completedAt, "a restarted task is no longer completed")
    }

    @Test
    fun `full rework skips the remote branch delete when the branch was never pushed`() {
        val task = taskWithWork()
        task.repoTargets.first().apply {
            prUrl = null
            branchCreated = false
        }

        val result = fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null)

        verify(gitHubClient, never()).deleteBranch(anyString(), anyString(), anyString())
        assertTrue(result.warnings.isEmpty(), "an unpushed branch must not produce a false warning")
    }

    @Test
    fun `a scoped full rework tears down only the selected repository and leaves the other attempt intact`() {
        val task = taskWithTwoRepos()
        val kept = task.repoTargets.first { it.repo == "backend" }
        val restarted = task.repoTargets.first { it.repo == "listener" }

        val result = fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null, repos = listOf("listener"))

        // Only the scoped repo loses its PR and branch:
        verify(gitHubClient).closePr("Org", "listener", 8)
        verify(gitHubClient).deleteBranch("Org", "listener", "ACME-10-AI-x")
        verify(gitHubClient, never()).closePr("Org", "backend", 7)
        assertEquals(null, restarted.prUrl)
        assertEquals(0, restarted.approvalCount)
        assertFalse(restarted.branchCreated)
        // The scrubbed pull request took its review requests with it — but only this repository's.
        assertEquals(null, restarted.reviewersRequested)
        // What the card knew about the scrubbed pull request goes with it; the kept one's stays.
        assertEquals(null, restarted.prState)
        assertEquals(null, restarted.prCiState)
        assertEquals("OPEN", kept.prState)
        // The untouched repo keeps everything except its monitor, which is silenced task-wide during teardown
        // so no review session can start in the middle of it (PrReviewMonitorService selects by "has a PR",
        // not by phase); DeliveryLifecycleService re-activates it when the task reaches REVIEW again.
        assertEquals("https://github.com/Org/backend/pull/7", kept.prUrl)
        assertEquals(2, kept.approvalCount)
        assertTrue(kept.branchCreated)
        assertEquals(1, kept.reviewCommentsHandled)
        // Asking its approvers again would reset the approvals it already has.
        assertEquals("alice", kept.reviewersRequested)
        assertFalse(kept.reviewMonitorActive)
        assertFalse(restarted.reviewMonitorActive)
        // Its work is still on its branch — only the scoped repo was reset to base:
        assertTrue(File(base, ".worktrees/ACME-10-AI-x/backend/src.kt").exists(), "the untouched repo keeps its code")
        assertFalse(File(base, ".worktrees/ACME-10-AI-x/listener/src.kt").exists(), "the scoped repo restarts from base")
        assertTrue(File(base, ".worktrees/ACME-10-AI-x/listener/docs/ACME-10/research.md").exists(), "earlier docs restored")
        assertEquals("listener", task.reworkRepos)
        val marker = taskLog.replacementsOf(task).single()!!
        assertTrue(marker.startsWith("--- FULL REWORK from IMPLEMENT (listener) by"), "the log names the scope: $marker")
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `an unscoped full rework keeps its historic log marker and covers every repository`() {
        val task = taskWithTwoRepos()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null, repos = null)

        verify(gitHubClient).closePr("Org", "backend", 7)
        verify(gitHubClient).closePr("Org", "listener", 8)
        assertEquals(null, task.reworkRepos)
        // The attempt's log is replaced, not added to — and before the relaunch, whose own lines must survive it.
        val order = inOrder(taskLog, deliveryService)
        // Archived as the phase the task was in when it was started over.
        order.verify(taskLog).replace(
            sameAs(task),
            ArgumentMatchers.startsWith("--- FULL REWORK from IMPLEMENT by "),
            ArgumentMatchers.eq(LogArchiveReason.FULL_REWORK) ?: LogArchiveReason.FULL_REWORK,
            ArgumentMatchers.eq(DeliveryPhase.REVIEW) ?: DeliveryPhase.REVIEW,
        )
        order.verify(deliveryService).relaunchAfterFullRework(task.id!!, null)
    }

    @Test
    fun `a repository that is not on the task is refused before anything is torn down`() {
        val task = taskWithTwoRepos()

        assertThrows(IllegalArgumentException::class.java) {
            fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, comment = null, repos = listOf("nope"))
        }

        verify(gitHubClient, never()).closePr(anyString(), anyString(), anyInt())
        assertEquals(PhaseStatus.WAITING_APPROVAL, task.phaseStatus)
    }

    private fun setId(
        entity: Any,
        id: UUID,
    ) {
        val f =
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
        f.set(entity, id)
    }

    @Test
    fun `bug fix full rework closes open PRs deletes their rows and requeues with a bumped counter`() {
        initRepo("backend")
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        bf.reworkCount = 1
        val openPr =
            DeliveryBugFixPr(
                bugFixId = bf.id!!,
                repo = "backend",
                fixBranch = "ACME-2-AI-fix-r1",
                baseBranch = "ACME-10-AI-x",
                prUrl = "https://github.com/Org/backend/pull/9",
                reviewMonitorActive = true,
            )
        setId(openPr, UUID.randomUUID())
        val mergedPr =
            DeliveryBugFixPr(
                bugFixId = bf.id!!,
                repo = "backend",
                fixBranch = "ACME-2-AI-fix",
                baseBranch = "ACME-10-AI-x",
                prUrl = "https://github.com/Org/backend/pull/5",
                reviewMonitorActive = false,
            ).apply { merged = true }
        setId(mergedPr, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(openPr, mergedPr))
        `when`(bugFixPrRepository.findById(openPr.id!!)).thenReturn(Optional.of(openPr))
        `when`(deliveryQaBugfixService.scratchDirFor(bf)).thenReturn(File(base, ".bugfix-scratch/ACME-2-r1"))

        val result = fullReworkService.fullReworkBugFix(taskId, "ACME-2", comment = "restart clean")

        verify(gitHubClient).closePr("Org", "backend", 9)
        verify(gitHubClient).deleteBranch("Org", "backend", "ACME-2-AI-fix-r1")
        verify(bugFixPrRepository).delete(openPr)
        verify(bugFixPrRepository, never()).delete(mergedPr) // merged rows are history
        assertEquals(BugFixStatus.PENDING, bf.status)
        assertEquals(2, bf.reworkCount)
        assertEquals(0, bf.watchdogRestarts)
        verify(bugFixRepository).appendLog(sameAs(bf.id!!), ArgumentMatchers.eq("\n--- FULL REWORK ---\n") ?: "", anyOfType(Instant::class.java))
        val captor = ArgumentCaptor.forClass(DeliveryBugFixFeedback::class.java)
        verify(bugFixFeedbackRepository).save(captor.capture())
        assertEquals(BugFixFeedbackSource.HUMAN, captor.value.source)
        assertEquals("restart clean", captor.value.comment)
        verify(deliveryQaBugfixService).processNext()
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `bug fix full rework silences the monitor and requeues before touching GitHub`() {
        initRepo("backend")
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        val openPr =
            DeliveryBugFixPr(
                bugFixId = bf.id!!,
                repo = "backend",
                fixBranch = "ACME-2-AI-fix",
                baseBranch = "ACME-10-AI-x",
                prUrl = "https://github.com/Org/backend/pull/9",
                reviewMonitorActive = true,
            )
        setId(openPr, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(openPr))
        // The row as the database keeps it: what silences the monitor has to land there, not only on the copy loaded.
        val openRow =
            DeliveryBugFixPr(
                bugFixId = bf.id!!,
                repo = "backend",
                fixBranch = "ACME-2-AI-fix",
                baseBranch = "ACME-10-AI-x",
                prUrl = "https://github.com/Org/backend/pull/9",
                reviewMonitorActive = true,
            )
        setId(openRow, openPr.id!!)
        `when`(bugFixPrRepository.findById(openPr.id!!)).thenReturn(Optional.of(openRow))
        `when`(deliveryQaBugfixService.scratchDirFor(bf)).thenReturn(File(base, ".bugfix-scratch/ACME-2-r0"))
        // If GitHub explodes mid-teardown, the monitor must ALREADY be unable to touch this fix:
        doThrow(RuntimeException("github down")).`when`(gitHubClient).closePr(anyString(), anyString(), anyInt())

        fullReworkService.fullReworkBugFix(taskId, "ACME-2", comment = null)

        assertFalse(openRow.reviewMonitorActive, "open PR rows must be monitor-silenced before GitHub teardown")
        assertEquals(BugFixStatus.PENDING, bf.status)
        val order = Mockito.inOrder(bugFixPrRepository, bugFixRepository, gitHubClient)
        order.verify(bugFixPrRepository).save(openRow) // the monitor silenced first
        order.verify(bugFixRepository).save(bf) // then PENDING persisted
        order.verify(gitHubClient).closePr(anyString(), anyString(), anyInt())
        // Nothing saves the fix carrying its pull requests along any more — they are written as rows of their own.
        verify(bugFixPrRepository, never()).save(openPr)
    }

    @Test
    fun `bug fix full rework rejects RUNNING and unknown fixes`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.RUNNING)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        assertThrows(IllegalStateException::class.java) { fullReworkService.fullReworkBugFix(taskId, "ACME-2", null) }
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-9")).thenReturn(null)
        assertThrows(IllegalArgumentException::class.java) { fullReworkService.fullReworkBugFix(taskId, "ACME-9", null) }
    }

    // ── An attempt an external agent owns ────────────────────────────────────────

    @Test
    fun `a full rework abandons the task's external runs first, even when it relaunches a local phase`() {
        val task = taskWithWork()

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.PLAN, null)

        verify(externalAgentDispatchService).abandonActive(task.id!!, "full rework from PLAN")
    }

    @Test
    fun `an agent's attempt is left on GitHub for the agent to start over, and marked discarded`() {
        val task = taskWithWork().apply { phaseExecutors = "IMPLEMENT=external" }
        val target = task.repoTargets.first()
        `when`(externalAgentDispatchService.lastImplementWasExternal(task.id!!)).thenReturn(true)

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, "wrong approach")

        verify(gitHubClient, never()).closePr(anyString(), anyString(), anyInt())
        verify(gitHubClient, never()).deleteBranch(anyString(), anyString(), anyString())
        assertTrue(target.attemptDiscarded)
        assertEquals("https://github.com/Org/backend/pull/7", target.prUrl)
        assertTrue(target.branchCreated)
        assertFalse(target.reviewMonitorActive)
        assertEquals(null, target.reviewersRequested)
    }

    @Test
    fun `a full rework from PLAN keeps the agent's branch for the next IMPLEMENT to decide`() {
        val task = taskWithWork()
        `when`(externalAgentDispatchService.lastImplementWasExternal(task.id!!)).thenReturn(true)

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.PLAN, null)

        verify(gitHubClient, never()).closePr(anyString(), anyString(), anyInt())
        verify(gitHubClient, never()).deleteBranch(anyString(), anyString(), anyString())
        assertTrue(task.repoTargets.first().attemptDiscarded)
        assertEquals(DeliveryPhase.PLAN, task.phase)
    }

    @Test
    fun `a full rework from IMPLEMENT that now runs here tears the agent's attempt down as before`() {
        val task = taskWithWork()
        `when`(externalAgentDispatchService.lastImplementWasExternal(task.id!!)).thenReturn(true)

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, null)

        verify(gitHubClient).closePr("Org", "backend", 7)
        verify(gitHubClient).deleteBranch("Org", "backend", "ACME-10-AI-x")
        assertFalse(task.repoTargets.first().attemptDiscarded)
        assertEquals(null, task.repoTargets.first().prUrl)
    }

    @Test
    fun `a remote branch the old prep push left unmarked is deleted when GitHub still has it`() {
        val task = taskWithWork()
        task.repoTargets.first().branchCreated = false
        `when`(gitHubClient.branchExists("Org", "backend", "ACME-10-AI-x")).thenReturn(true)

        fullReworkService.fullReworkTask(task.id!!, DeliveryPhase.IMPLEMENT, null)

        verify(gitHubClient).deleteBranch("Org", "backend", "ACME-10-AI-x")
    }
}
