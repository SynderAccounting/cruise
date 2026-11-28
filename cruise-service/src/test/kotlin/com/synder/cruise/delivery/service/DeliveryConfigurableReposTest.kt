package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.BaseBranch
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.PrimaryRepo
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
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
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.jira.JiraSearchResult
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.io.File
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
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

/** Kotlin-safe helper — bypasses the null-return problem of Java ArgumentMatchers in Kotlin. */
@Suppress("UNCHECKED_CAST")
private fun <T> anyOfTypeConfigTest(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryConfigurableReposTest {
    // ── DeliveryTask.targetsSorted ───────────────────────────────────────────────

    @Test
    fun `targetsSorted with primary-repo=foo puts foo first`() {
        val task = DeliveryTask(issueKey = "ACME-1")
        task.repoTargets.addAll(
            listOf(
                makeTarget(task, "alpha"),
                makeTarget(task, "foo"),
                makeTarget(task, "beta"),
            ),
        )

        val sorted = task.targetsSorted("foo")

        assertEquals("foo", sorted[0].repo)
        assertEquals("alpha", sorted[1].repo)
        assertEquals("beta", sorted[2].repo)
    }

    @Test
    fun `targetsSorted default behaviour is identical to hardcoded primary-first`() {
        val task = DeliveryTask(issueKey = "ACME-2")
        task.repoTargets.addAll(
            listOf(
                makeTarget(task, "web"),
                makeTarget(task, "backend"),
                makeTarget(task, "accounting"),
            ),
        )

        val sorted = task.targetsSorted("backend")

        assertEquals("backend", sorted[0].repo)
        assertEquals("accounting", sorted[1].repo)
        assertEquals("web", sorted[2].repo)
    }

    // ── DeliveryService: branch naming via resolver ──────────────────────────────

    @Mock
    lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock
    lateinit var jiraClient: JiraClient

    @Mock
    lateinit var agentSessionManager: AgentSessionManager

    @Mock
    lateinit var gitHubClient: GitHubClient

    @Mock
    lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock
    lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock
    lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock
    lateinit var workspaceManager: SessionWorkspaceManager

    @Mock
    lateinit var repoTargetRepository: DeliveryRepoTargetRepository

    @Mock
    lateinit var qaDeployService: QaDeployService

    private lateinit var deliveryService: DeliveryService

    @BeforeEach
    fun setUp() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn("/tmp/repos")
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
                Mockito.mock(ReviewHandoffService::class.java),
                Mockito.mock(DeliveryBugFixRepository::class.java),
                Mockito.mock(DeliveryBugFixPrRepository::class.java),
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
        // Lenient defaults — each test may override
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ACME")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, ""))
            .thenReturn("acme-org")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(repository.save(anyOfTypeConfigTest(DeliveryTask::class.java))).thenAnswer { inv ->
            val t = inv.arguments[0] as DeliveryTask
            if (t.id == null) {
                val f = BaseEntity::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(t, UUID.randomUUID())
            }
            t
        }
        `when`(phasesResolver.phasesFor(anyOfTypeConfigTest(String::class.java), ArgumentMatchers.anyList() ?: emptyList())).thenReturn(
            DeliveryPhase.entries.filter { it != DeliveryPhase.DONE },
        )
    }

    @Test
    fun `createFromJira uses BRANCH_AI_MARKER from resolver`() {
        val issueKey = "ACME-42"
        val summary = "A very long summary that should be truncated by slug max"

        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("BOT")
        `when`(repository.existsByIssueKey(issueKey)).thenReturn(false)
        `when`(jiraClient.getIssue(issueKey)).thenReturn(issueWithProjects(issueKey, summary, listOf("backend")))

        val response = deliveryService.createFromJira(issueKey, startedBy = "test")

        val branch = response.repoTargets.first().branch
        assertTrue(branch.contains("-BOT"), "Expected branch to contain '-BOT' but was: $branch")
    }

    @Test
    fun `createFromJira uses BRANCH_SLUG_MAX from resolver`() {
        val issueKey = "ACME-43"
        val summary = "A very long summary that should be truncated by slug max"

        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("BOT")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(10)
        `when`(repository.existsByIssueKey(issueKey)).thenReturn(false)
        `when`(jiraClient.getIssue(issueKey)).thenReturn(issueWithProjects(issueKey, summary, listOf("backend")))

        val response = deliveryService.createFromJira(issueKey, startedBy = "test")

        val branch = response.repoTargets.first().branch
        val slugPart = branch.substringAfter("$issueKey-BOT-", "")
        assertTrue(slugPart.length <= 10, "Slug part '$slugPart' exceeds 10 chars")
    }

    @Test
    fun `createFromJira without summary produces marker-only branch`() {
        val issueKey = "ACME-99"

        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("BOT")
        `when`(repository.existsByIssueKey(issueKey)).thenReturn(false)
        `when`(jiraClient.getIssue(issueKey)).thenReturn(issueWithProjects(issueKey, null, listOf("backend")))

        val response = deliveryService.createFromJira(issueKey, startedBy = "test")

        assertEquals("$issueKey-BOT", response.repoTargets.first().branch)
    }

    // ── DeliveryService: target-repos list via resolver (discovery path) ─────────

    @Test
    fun `discoverRepoByPr consults TARGET_REPOS resolver list and scans only configured repos`() {
        val issueKey = "ACME-77"
        val targetRepos = listOf("x", "y")

        `when`(deliverySettingsResolver.getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList()))
            .thenReturn(targetRepos)
        `when`(repository.existsByIssueKey(issueKey)).thenReturn(false)
        // Issue with no affectedProjects → triggers discoverRepoByPr
        `when`(jiraClient.getIssue(issueKey)).thenReturn(issueWithProjects(issueKey, "some summary", emptyList()))
        // Return empty PRs for all repos — so no repo is discovered, task has no targets
        `when`(gitHubClient.listOpenPrs(ArgumentMatchers.anyString(), ArgumentMatchers.anyString()))
            .thenReturn(emptyList())

        deliveryService.createFromJira(issueKey, startedBy = "test")

        // Verify resolver was consulted for any getList key (TARGET_REPOS specifically drives the loop)
        Mockito.verify(deliverySettingsResolver).getList(ArgumentMatchers.anyString(), ArgumentMatchers.anyList())
        // Only repos x and y should have been tried (not the full hardcoded list)
        Mockito.verify(gitHubClient).listOpenPrs("acme-org", "x")
        Mockito.verify(gitHubClient).listOpenPrs("acme-org", "y")
        // Original hardcoded repos must NOT be queried
        Mockito.verify(gitHubClient, Mockito.never()).listOpenPrs("acme-org", "backend")
    }

    @Test
    fun `createFromJira snapshots phases and starts at the first phase (skips DESIGN)`() {
        `when`(phasesResolver.phasesFor(anyOfTypeConfigTest(String::class.java), ArgumentMatchers.anyList() ?: emptyList())).thenReturn(
            listOf(
                DeliveryPhase.RESEARCH,
                DeliveryPhase.PLAN,
                DeliveryPhase.IMPLEMENT,
                DeliveryPhase.REVIEW,
                DeliveryPhase.PREPARATION,
                DeliveryPhase.TESTING,
                DeliveryPhase.TEST_RESULT,
            ),
        )
        val issueKey = "ACME-5"
        `when`(repository.existsByIssueKey(issueKey)).thenReturn(false)
        `when`(jiraClient.getIssue(issueKey)).thenReturn(issueWithProjects(issueKey, "x", listOf("backend")))
        val r = deliveryService.createFromJira(issueKey, startedBy = "t")
        assertEquals("RESEARCH", r.phase.name)
    }

    @Test
    fun `advancePhase follows the snapshot and skips DESIGN`() {
        val task =
            DeliveryTask(
                issueKey = "ACME-6",
                phases = "RESEARCH,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = DeliveryPhase.RESEARCH,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
            )
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        val id = UUID.randomUUID()
        f.set(task, id)
        `when`(repository.findById(id)).thenReturn(Optional.of(task))
        deliveryService.advancePhase(id)
        assertEquals(DeliveryPhase.PLAN, task.phase)
    }

    // ── DeliveryJiraSyncService: branch naming via resolver ──────────────────────

    @Mock
    lateinit var syncRepository: DeliveryTaskRepository

    @Mock
    lateinit var syncJiraClient: JiraClient

    @Mock
    lateinit var deliveryQueueService: DeliveryQueueService

    @Mock
    lateinit var syncDeliverySettingsResolver: DeliverySettingsResolver

    @Mock
    lateinit var deliveryQaBugfixService: DeliveryQaBugfixService

    @Mock
    lateinit var reworkTriageService: ReworkTriageService

    @Mock
    lateinit var syncDeliveryService: DeliveryService

    private lateinit var deliveryJiraSyncService: DeliveryJiraSyncService

    @BeforeEach
    fun setUpSync() {
        deliveryJiraSyncService =
            DeliveryJiraSyncService(
                syncRepository,
                syncJiraClient,
                deliveryQueueService,
                syncDeliverySettingsResolver,
                phasesResolver,
                deliveryQaBugfixService,
                reworkTriageService,
                syncDeliveryService,
                taskLogSpy(syncRepository),
                taskWriter(syncRepository),
                canonicalSourceSettings(),
            )
        `when`(syncDeliverySettingsResolver.getBoolean(DeliverySettingKeys.JIRA_SYNC_ENABLED, true)).thenReturn(true)
        `when`(syncDeliverySettingsResolver.jiraProjectKey()).thenReturn("ACME")
        `when`(syncDeliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, ""))
            .thenReturn("Ready for Dev")
        `when`(syncDeliverySettingsResolver.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "")).thenReturn("")
        `when`(syncDeliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(syncDeliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(syncDeliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_START_ENABLED, false)).thenReturn(false)
        `when`(syncRepository.save(anyOfTypeConfigTest(DeliveryTask::class.java))).thenAnswer { inv ->
            val t = inv.arguments[0] as DeliveryTask
            if (t.id == null) {
                val f = BaseEntity::class.java.getDeclaredField("id")
                f.isAccessible = true
                f.set(t, UUID.randomUUID())
            }
            t
        }
    }

    @Test
    fun `syncFromJira branch uses BRANCH_AI_MARKER from resolver`() {
        val issueKey = "ACME-55"

        `when`(syncDeliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("BOT")

        val issue = minimalIssue(issueKey)
        `when`(syncJiraClient.searchIssues(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt()))
            .thenReturn(JiraSearchResult(issues = listOf(issue), total = 1))
        `when`(syncRepository.existsByIssueKey(issueKey)).thenReturn(false)

        deliveryJiraSyncService.syncFromJira()

        // Verify that BRANCH_AI_MARKER was consulted
        Mockito.verify(syncDeliverySettingsResolver).getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")
        // The task's repo target should have a branch with "BOT" marker
        val savedTask =
            Mockito
                .mockingDetails(syncRepository)
                .invocations
                .filter { it.method.name == "save" }
                .mapNotNull { it.arguments[0] as? DeliveryTask }
                .lastOrNull { it.repoTargets.isNotEmpty() }
        if (savedTask != null) {
            val branch = savedTask.repoTargets.first().branch
            assertTrue(branch.contains("-BOT"), "Expected branch to contain '-BOT' but was: $branch")
        }
    }

    @Test
    fun `syncFromJira snapshots phases and issueType from the resolver`() {
        `when`(phasesResolver.phasesFor(anyOfTypeConfigTest(String::class.java), ArgumentMatchers.anyList() ?: emptyList())).thenReturn(
            listOf(
                DeliveryPhase.RESEARCH,
                DeliveryPhase.PLAN,
                DeliveryPhase.IMPLEMENT,
                DeliveryPhase.REVIEW,
                DeliveryPhase.PREPARATION,
                DeliveryPhase.TESTING,
                DeliveryPhase.TEST_RESULT,
            ),
        )
        val issueKey = "ACME-77"
        `when`(syncJiraClient.searchIssues(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt()))
            .thenReturn(JiraSearchResult(issues = listOf(minimalIssue(issueKey)), total = 1))
        `when`(syncRepository.existsByIssueKey(issueKey)).thenReturn(false)

        deliveryJiraSyncService.syncFromJira()

        val saved =
            Mockito
                .mockingDetails(syncRepository)
                .invocations
                .filter { it.method.name == "save" }
                .mapNotNull { it.arguments[0] as? DeliveryTask }
                .last()
        assertEquals("RESEARCH,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT", saved.phases)
        assertEquals("Task", saved.issueType)
        assertEquals(DeliveryPhase.RESEARCH, saved.phase)
    }

    @Test
    fun `syncFromJira branch respects BRANCH_SLUG_MAX from resolver`() {
        val issueKey = "ACME-66"

        `when`(syncDeliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("BOT")
        `when`(syncDeliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(5)

        val issue =
            JiraIssue(
                key = issueKey,
                summary = "a long title that should be slugged down to five chars",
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
        `when`(syncJiraClient.searchIssues(ArgumentMatchers.anyString(), ArgumentMatchers.anyInt()))
            .thenReturn(JiraSearchResult(issues = listOf(issue), total = 1))
        `when`(syncRepository.existsByIssueKey(issueKey)).thenReturn(false)

        deliveryJiraSyncService.syncFromJira()

        Mockito.verify(syncDeliverySettingsResolver).getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)
        val savedTask =
            Mockito
                .mockingDetails(syncRepository)
                .invocations
                .filter { it.method.name == "save" }
                .mapNotNull { it.arguments[0] as? DeliveryTask }
                .lastOrNull { it.repoTargets.isNotEmpty() }
        if (savedTask != null) {
            val branch = savedTask.repoTargets.first().branch
            val slugPart = branch.substringAfter("$issueKey-BOT-", "")
            assertTrue(slugPart.length <= 5, "Slug '$slugPart' exceeds 5 chars")
        }
    }

    // ── No company's defaults ─────────────────────────────────────────

    /** A stored task of [repos], in [phase], the way the repository answers it. */
    private fun storedTask(
        vararg repos: String,
        phase: DeliveryPhase = DeliveryPhase.RESEARCH,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-7", summary = "s", phase = phase, phaseStatus = PhaseStatus.PENDING)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(task, UUID.randomUUID())
        task.repoTargets.addAll(repos.map { makeTarget(task, it) })
        `when`(repository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    /**
     * The code's old default primary repository was the seed project's `core`: with no row, every other organization's phase ran
     * as if it had one. Now a phase does not start, with the reason a person can act on, and nothing is written.
     */
    @Test
    fun `a phase does not start while the primary repository is not set, and says where to set it`(
        @TempDir repos: File,
    ) {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("  ")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        val task = storedTask("storefront-api", "storefront-web")
        task.repoTargets.forEach { File(repos, "${it.repo}/.git").mkdirs() }

        val refused =
            org.junit.jupiter.api
                .assertThrows<IllegalStateException> { deliveryService.startPhase(task.id!!) }
        val retried =
            org.junit.jupiter.api
                .assertThrows<IllegalStateException> { deliveryService.continuePhase(task.id!!) }

        assertEquals(PrimaryRepo.NOT_SET, refused.message)
        assertEquals(PrimaryRepo.NOT_SET, retried.message)
        assertEquals("Set the primary repository in Project settings → Repositories & branches", refused.message)
        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
        Mockito.verify(repository, Mockito.never()).save(anyOfTypeConfigTest(DeliveryTask::class.java))
        Mockito.verifyNoInteractions(agentSessionManager)
        // The queue holds such a task and says why, instead of counting failed starts.
        assertEquals(PrimaryRepo.NOT_SET, deliveryService.localStartRefusal(task))
    }

    /**
     * The code's old default base branch was one organization's `production`: with no row, every other organization's
     * phase cut its branch from a name its repositories need not have. Now a phase does not start, and says where to set it.
     */
    @Test
    fun `a phase does not start while the base branch is not set, and says where to set it`(
        @TempDir repos: File,
    ) {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn(" ")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        val task = storedTask("storefront-api", "storefront-web")
        task.repoTargets.forEach { File(repos, "${it.repo}/.git").mkdirs() }

        val refused =
            org.junit.jupiter.api
                .assertThrows<IllegalStateException> { deliveryService.startPhase(task.id!!) }
        val retried =
            org.junit.jupiter.api
                .assertThrows<IllegalStateException> { deliveryService.continuePhase(task.id!!) }

        assertEquals(BaseBranch.NOT_SET, refused.message)
        assertEquals(BaseBranch.NOT_SET, retried.message)
        assertEquals(PhaseStatus.PENDING, task.phaseStatus)
        Mockito.verify(repository, Mockito.never()).save(anyOfTypeConfigTest(DeliveryTask::class.java))
        Mockito.verifyNoInteractions(agentSessionManager)
        // The queue holds such a task and says why, instead of counting failed starts.
        assertEquals(BaseBranch.NOT_SET, deliveryService.localStartRefusal(task))
    }

    /** Unset, a task's repositories go in alphabetical order: none of them is put first by a guess. */
    @Test
    fun `with no primary repository a task's repositories are in alphabetical order on its card`() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("")
        val task = storedTask("zeta", "core", "alpha")

        val card = deliveryService.getById(task.id!!)

        assertEquals(listOf("alpha", "core", "zeta"), card.repoTargets.map { it.repo })
    }

    /** The old default of `delivery.target-repos` was the seed project's twelve repositories; unset, a project has none. */
    @Test
    fun `with no target repositories set a project offers none`() {
        deliveryService.availableRepos()

        val read =
            Mockito.mockingDetails(deliverySettingsResolver).invocations.single {
                it.method.name == "getList" && it.arguments[0] == DeliverySettingKeys.TARGET_REPOS
            }
        assertEquals(emptyList<String>(), read.arguments[1], "the default a project with no row of it reads")
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────

    private fun makeTarget(
        task: DeliveryTask,
        repo: String,
    ): DeliveryRepoTarget {
        val id = task.id ?: UUID.randomUUID()
        return DeliveryRepoTarget(taskId = id, repo = repo, branch = "branch-$repo")
    }

    private fun issueWithProjects(
        key: String,
        summary: String?,
        projects: List<String>,
    ) = JiraIssue(
        key = key,
        summary = summary ?: "",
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
        affectedProjects = projects,
        customFields = emptyMap(),
    )

    private fun minimalIssue(key: String) =
        JiraIssue(
            key = key,
            summary = "Some summary",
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
