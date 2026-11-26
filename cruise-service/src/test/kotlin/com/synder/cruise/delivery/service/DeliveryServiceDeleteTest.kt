package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryRepoTargetRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.io.File
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * Deleting a task with cascade must leave NOTHING that a re-created task (same Jira key ⇒ same
 * branch name, worktree path and docs path) could inherit: the remote-tracking ref and the local
 * branch in the main clone, the worktrees, and the QA bug fixes' PRs/branches — the DB rows of the
 * latter die silently via FK cascade, so their git/GitHub footprint has no other owner.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceDeleteTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock lateinit var settingsResolver: DeliverySettingsResolver

    @Mock lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock lateinit var credentialResolver: CredentialResolver

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var bugFixRepository: DeliveryBugFixRepository

    @Mock lateinit var bugFixPrRepository: DeliveryBugFixPrRepository

    @TempDir lateinit var base: File

    private lateinit var workspaceManager: SessionWorkspaceManager
    private lateinit var deliveryService: DeliveryService

    @BeforeEach
    fun setUp() {
        `when`(settingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(base.absolutePath)
        `when`(settingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(settingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("Org")
        `when`(settingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(settingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(settingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(settingsResolver.jiraProjectKey()).thenReturn("ACME")
        `when`(settingsResolver.getStringMap(anyString(), ArgumentMatchers.anyMap())).thenAnswer { it.arguments[1] }
        `when`(credentialResolver.resolveOrNull("GITHUB_TOKEN")).thenReturn(null)
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer {
            (it.arguments[0] as DeliveryTask).also { t -> if (t.id == null) setId(t, UUID.randomUUID()) }
        }
        workspaceManager = SessionWorkspaceManager(settingsResolver, GitExecutor(), credentialResolver, NodeModulesProvisioner())
        // Real teardown over the mocked GitHubClient — the GitHub calls stay verifiable.
        deliveryService =
            DeliveryService(
                repository,
                jiraClient,
                agentSessionManager,
                gitHubClient,
                deliveryLifecycleService,
                settingsResolver,
                phasesResolver,
                workspaceManager,
                Mockito.mock(PhaseDocumentWorkspace::class.java),
                repoTargetRepository,
                RepoTargetTeardownService(gitHubClient, workspaceManager, GitExecutor(), settingsResolver),
                noPersonalTokens(),
                troubleRecorder(taskLog = taskLog),
                qaDeployService,
                JiraPhaseContextReader(
                    jiraClient,
                    JiraImageStore(jiraClient, settingsResolver),
                    noFigma(),
                    settingsResolver,
                    canonicalSourceSettings(),
                ),
                Mockito.mock(ReviewHandoffService::class.java),
                bugFixRepository,
                bugFixPrRepository,
                Mockito.mock(PhaseExecutor::class.java),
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

    /** Task with one target whose branch, docs and code live in a real worktree — a live attempt. */
    private fun taskWithWork(): DeliveryTask {
        initRepo("backend")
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
        `when`(repository.findById(task.id!!)).thenReturn(Optional.of(task))
        val wt = File(base, workspaceManager.prepare("backend", "ACME-10-AI-x", WorkspaceSpec.Branch("ACME-10-AI-x", "main")))
        File(wt, "docs/ACME-10").mkdirs()
        File(wt, "docs/ACME-10/research.md").writeText("# research")
        File(wt, "src.kt").writeText("attempt 1")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "attempt 1")
        return task
    }

    @Test
    fun `cascade delete drops the PR both branches the tracking ref and the worktree`() {
        val task = taskWithWork()
        val clone = File(base, "backend")
        // The attempt was pushed once: the remote-tracking ref exists in the main clone.
        val staleTip = git(File(base, ".worktrees/ACME-10-AI-x/backend"), "rev-parse", "HEAD").trim()
        git(clone, "update-ref", "refs/remotes/origin/ACME-10-AI-x", staleTip)

        val result = deliveryService.delete(task.id!!, cascade = true)

        verify(gitHubClient).closePr("Org", "backend", 7)
        verify(gitHubClient).deleteBranch("Org", "backend", "ACME-10-AI-x")
        verify(repository).delete(task)
        assertFalse(File(base, ".worktrees/ACME-10-AI-x").exists(), "worktree group must be gone")
        assertTrue(git(clone, "for-each-ref", "refs/heads/ACME-10-AI-x").isBlank(), "local branch must be gone")
        assertTrue(
            git(clone, "for-each-ref", "refs/remotes/origin/ACME-10-AI-x").isBlank(),
            "the remote-tracking ref must be gone — it is what resurrected deleted attempts",
        )
        assertTrue(result.warnings.isEmpty(), "clean teardown expected: ${result.warnings}")
    }

    @Test
    fun `a task re-created after cascade delete cuts its branch from base not from the old attempt`() {
        val task = taskWithWork()
        val clone = File(base, "backend")
        val staleTip = git(File(base, ".worktrees/ACME-10-AI-x/backend"), "rev-parse", "HEAD").trim()
        git(clone, "update-ref", "refs/remotes/origin/ACME-10-AI-x", staleTip)
        val baseTip = git(clone, "rev-parse", "main").trim()
        deliveryService.delete(task.id!!, cascade = true)

        // Same Jira key ⇒ byte-identical branch name and worktree path on re-creation.
        val rel = workspaceManager.prepare("backend", "ACME-10-AI-x", WorkspaceSpec.Branch("ACME-10-AI-x", "main"))

        assertEquals(baseTip, git(File(base, rel), "rev-parse", "HEAD").trim(), "fresh task must start at base")
        assertFalse(File(File(base, rel), "src.kt").exists(), "no file of the deleted attempt may reappear")
    }

    @Test
    fun `cascade delete also removes the QA bug-fix PRs branches and worktrees`() {
        val task = taskWithWork()
        val clone = File(base, "backend")
        git(clone, "branch", "ACME-2-AI-fix", "main")
        git(clone, "branch", "ACME-2-AI-fix-r1", "main")
        workspaceManager.prepare("backend", "ACME-2-AI-fix-r1", WorkspaceSpec.DetachedAt("ACME-10-AI-x"))
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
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
        `when`(bugFixRepository.findByTaskId(task.id!!)).thenReturn(listOf(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(openPr, mergedPr))

        deliveryService.delete(task.id!!, cascade = true)

        verify(gitHubClient).closePr("Org", "backend", 9)
        verify(gitHubClient, never()).closePr("Org", "backend", 5) // merged PRs cannot be closed
        verify(gitHubClient).deleteBranch("Org", "backend", "ACME-2-AI-fix-r1")
        verify(gitHubClient).deleteBranch("Org", "backend", "ACME-2-AI-fix") // nothing else ever deletes merged fix branches
        assertTrue(git(clone, "for-each-ref", "refs/heads/ACME-2-AI-fix-r1").isBlank())
        assertTrue(git(clone, "for-each-ref", "refs/heads/ACME-2-AI-fix").isBlank())
        assertFalse(File(base, ".worktrees/ACME-2-AI-fix-r1").exists(), "fix worktree must be gone")
    }

    @Test
    fun `delete without cascade frees the worktrees but keeps the PR and branches`() {
        val task = taskWithWork()
        val clone = File(base, "backend")

        deliveryService.delete(task.id!!, cascade = false)

        verify(gitHubClient, never()).closePr(anyString(), anyString(), anyInt())
        verify(gitHubClient, never()).deleteBranch(anyString(), anyString(), anyString())
        assertFalse(File(base, ".worktrees/ACME-10-AI-x").exists())
        assertFalse(git(clone, "for-each-ref", "refs/heads/ACME-10-AI-x").isBlank(), "branch stays without cascade")
        verify(repository).delete(task)
    }

    @Test
    fun `github failures become warnings and the local teardown and DB delete still happen`() {
        val task = taskWithWork()
        val clone = File(base, "backend")
        doThrow(RuntimeException("github down")).`when`(gitHubClient).closePr(anyString(), anyString(), anyInt())
        doThrow(RuntimeException("github down")).`when`(gitHubClient).deleteBranch(anyString(), anyString(), anyString())

        val result = deliveryService.delete(task.id!!, cascade = true)

        assertTrue(result.warnings.isNotEmpty())
        assertTrue(git(clone, "for-each-ref", "refs/heads/ACME-10-AI-x").isBlank(), "local cleanup must not depend on GitHub")
        verify(repository).delete(task)
    }

    @Test
    fun `cascade delete skips the remote branch when the attempt was never pushed`() {
        val task = taskWithWork()
        task.repoTargets.first().apply {
            prUrl = null
            branchCreated = false
        }

        val result = deliveryService.delete(task.id!!, cascade = true)

        verify(gitHubClient, never()).deleteBranch(anyString(), anyString(), anyString())
        assertTrue(result.warnings.isEmpty(), "an unpushed branch must not produce a false warning")
    }

    @Test
    fun `creating a task scrubs local leftovers of a previous attempt with the same key`() {
        initRepo("backend")
        val clone = File(base, "backend")
        // Leftovers of a task deleted by an older portal version: worktree + local branch + tracking ref.
        val wt = File(base, workspaceManager.prepare("backend", "ACME-10-AI-x", WorkspaceSpec.Branch("ACME-10-AI-x", "main")))
        File(wt, "src.kt").writeText("old attempt")
        git(wt, "add", ".")
        git(wt, "commit", "-m", "old attempt")
        git(clone, "update-ref", "refs/remotes/origin/ACME-10-AI-x", git(wt, "rev-parse", "HEAD").trim())
        `when`(repository.existsByIssueKey("ACME-10")).thenReturn(false)
        `when`(jiraClient.getIssue("ACME-10")).thenReturn(jiraIssue("ACME-10", "x"))
        `when`(phasesResolver.phasesFor("Task")).thenReturn(listOf(DeliveryPhase.RESEARCH, DeliveryPhase.IMPLEMENT))

        deliveryService.createFromJira("ACME-10", startedBy = "me")

        assertFalse(File(base, ".worktrees/ACME-10-AI-x").exists(), "leftover worktree must be scrubbed")
        assertTrue(git(clone, "for-each-ref", "refs/heads/ACME-10-AI-x").isBlank(), "leftover local branch must be scrubbed")
        assertTrue(git(clone, "for-each-ref", "refs/remotes/origin/ACME-10-AI-x").isBlank(), "stale tracking ref must be scrubbed")
        // Remote state stays: an existing open PR/branch is the legitimate "attach" flow.
        verify(gitHubClient, never()).deleteBranch(anyString(), anyString(), anyString())
        verify(gitHubClient, never()).closePr(anyString(), anyString(), anyInt())
    }

    private fun jiraIssue(
        key: String,
        summary: String,
    ): JiraIssue =
        JiraIssue(
            key = key,
            summary = summary,
            status = "Ready for Dev",
            issueType = "Task",
            assignee = null,
            qaUsers = emptyList(),
            score = null,
            flagged = false,
            flagComment = null,
            parentKey = null,
            fixVersions = emptyList(),
            migrationConfigChanges = null,
            subtasks = emptyList(),
            timeSpentSeconds = null,
            aggregateTimeSpentSeconds = null,
            affectedProducts = emptyList(),
            affectedProjects = listOf("backend"),
            customFields = emptyMap(),
        )
}
