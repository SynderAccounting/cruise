package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.BugFixReports
import com.synder.cruise.delivery.domain.BugFixFeedbackSource
import com.synder.cruise.delivery.domain.BugFixStatus
import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryBugFixFeedback
import com.synder.cruise.delivery.domain.DeliveryBugFixPr
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.PhaseGroup
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.dto.TaskBugResponse
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.repository.DeliveryBugFixFeedbackRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.github.CiState
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.integration.github.GitHubReview
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.integration.github.MergeMethod
import com.synder.cruise.integration.jira.JiraAttachment
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.notifications.jiraNotifier
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Optional
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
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
import org.mockito.ArgumentMatchers.anyList
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyString(): String = ArgumentMatchers.any(String::class.java) ?: ""

private fun anyOnDone(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any()

private fun anyCleanup(): ((SessionOutcome) -> Unit)? = ArgumentMatchers.any()

private fun anySpec(): ExecutionSpec =
    ArgumentMatchers.any(ExecutionSpec::class.java)
        ?: ExecutionSpec(ExecutionKind.BUGFIX, UUID(0, 0), "", "", "", null)

@ExtendWith(MockitoExtension::class)
class DeliveryQaBugfixServiceTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var bugFixRepository: DeliveryBugFixRepository

    @Mock lateinit var bugFixPrRepository: DeliveryBugFixPrRepository

    @Mock lateinit var bugFixFeedbackRepository: DeliveryBugFixFeedbackRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    // Where a fix's report goes is BugFixReports' own business (BugFixReportsTest); here, only what the service hands it.
    @Mock lateinit var bugFixReports: BugFixReports

    @TempDir lateinit var tempRepos: File

    private lateinit var deliveryQaBugfixService: DeliveryQaBugfixService

    @BeforeEach
    fun setUp() {
        deliveryQaBugfixService = serviceWith(noPersonalTokens())
        // The statuses the project names for a task's and a bug's steps: the code assumes none.
        TestWorkflow.named(deliverySettingsResolver)
        // The project's directory a fix's scratch is in, where a test names none of its own.
        Mockito
            .lenient()
            .`when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(
                Files
                    .createTempDirectory("qa-bugfix-project")
                    .toString(),
            )
        // Every session runs in a worktree of the fix branch, named as SessionWorkspaceManager names it.
        Mockito
            .lenient()
            .`when`(workspaceManager.prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java)))
            .thenAnswer { ".worktrees/${it.arguments[1]}/${it.arguments[0]}" }
        // An unstubbed getInt returns 0 on a mock, which would read as "no review attempts left" and
        // silence the comment branch in every test that never heard of the budget. Lenient: most of
        // them do not reach it.
        Mockito
            .lenient()
            .`when`(deliverySettingsResolver.getInt(DeliverySettingKeys.QA_BUGFIX_MAX_REVIEW_ATTEMPTS, 3))
            .thenReturn(3)
        Mockito
            .lenient()
            .`when`(deliverySettingsResolver.getInt(DeliverySettingKeys.PR_FIX_CI_MAX_ATTEMPTS, 3))
            .thenReturn(3)
        // Read while a fix or review prompt is built; strict stubs would otherwise refuse the unfamiliar key
        // inside the service, where the refusal is caught and the session silently never starts.
        Mockito
            .lenient()
            .`when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true))
            .thenReturn(true)
        // The report rides the fix branch unless a test says otherwise — what every fix did before the setting reached it.
        Mockito
            .lenient()
            .`when`(bugFixReports.committedToBranch())
            .thenReturn(true)
        // The monitor first asks GitHub whether a fix PR is still open; unless a test says otherwise, it is.
        Mockito
            .lenient()
            .`when`(gitHubClient.getPr(anyString(), anyString(), ArgumentMatchers.anyInt()))
            .thenAnswer { ghPr(it.arguments[2] as Int) }
        // A mock's null would be a Kotlin NPE inside onFixFinished; no report and no trouble is the neutral answer.
        Mockito
            .lenient()
            .`when`(bugFixReports.file(ArgumentMatchers.any(), anyString(), anyString(), ArgumentMatchers.anyList()))
            .thenReturn(BugFixReports.Filed(null, emptyList()))
        // A fix's log is appended on its row: the text lands on the fix findById answers for it — the test's row. One the
        // test never answered for is gone, and so is the line.
        Mockito
            .lenient()
            .`when`(bugFixRepository.appendLog(anyOfType(UUID::class.java), anyString(), anyOfType(Instant::class.java)))
            .thenAnswer { inv ->
                bugFixRepository
                    .findById(inv.arguments[0] as UUID)
                    .orElse(null)
                    ?.let { row ->
                        row.logOutput = (row.logOutput ?: "") + inv.arguments[1] as String
                        1
                    } ?: 0
            }
    }

    /** The service under test, over [identity] — swapped by the tests that assert whose token a write used. */
    private fun serviceWith(
        identity: TaskGitHubIdentityService,
        snapshotReading: SnapshotReadingService? = null,
    ) = DeliveryQaBugfixService(
        taskRepository,
        bugFixRepository,
        bugFixPrRepository,
        bugFixFeedbackRepository,
        jiraClient,
        gitHubClient,
        agentSessionManager,
        deliverySettingsResolver,
        deliveryService,
        workspaceManager,
        identity,
        troubleRecorder(taskRepository),
        // The real store: these tests are what proves the shared download logic still behaves as it did.
        JiraImageStore(jiraClient, deliverySettingsResolver),
        ReviewCommentNoiseFilterService(deliverySettingsResolver),
        phaseExecutor,
        // Real assigner over the mocked client: a mock would swallow the assignment it is asked for.
        PrOpenerAssignerService(gitHubClient),
        // Real digest over a mocked CircleCI client: unstubbed reads fail inside and yield null — the
        // "no digest" prompt path.
        CiFailureDigestService(mock(CircleCiClient::class.java)),
        taskWriter(taskRepository),
        bugFixReports,
        bugFixWriter(bugFixRepository, bugFixPrRepository),
        canonicalSourceSettings(),
        snapshotReading,
        notifierService = jiraNotifier(jiraClient, deliverySettingsResolver, taskLogSpy(taskRepository)),
    )

    // ── Detection ──────────────────────────────────────────────────────────────

    @Test
    fun `scan does nothing when qa-bugfix is disabled`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_ENABLED, false)).thenReturn(false)

        deliveryQaBugfixService.scan()

        verifyNoInteractions(taskRepository, jiraClient, deliveryService, bugFixRepository, agentSessionManager)
    }

    @Test
    fun `scan queues only untracked bugs when the task is in rework`() {
        val task = taskWithId("ACME-1")
        enable()
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(jiraClient.getIssue("ACME-1")).thenReturn(jiraIssue("ACME-1", status = "Rework"))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(listOf(bug("ACME-2"), bug("ACME-3")))
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "ACME-2")).thenReturn(null)
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "ACME-3")).thenReturn(bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING))
        drainIsNoop()

        deliveryQaBugfixService.scan()

        verify(bugFixRepository, times(1)).save(anyOfType(DeliveryBugFix::class.java))
    }

    @Test
    fun `scan queues bugs even when status is not rework`() {
        val task = taskWithId("ACME-1")
        enable()
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(jiraClient.getIssue("ACME-1")).thenReturn(jiraIssue("ACME-1", status = "QA"))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(listOf(bug("ACME-2")))
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "ACME-2")).thenReturn(null)
        drainIsNoop()

        deliveryQaBugfixService.scan()

        verify(bugFixRepository).save(anyOfType(DeliveryBugFix::class.java))
    }

    @Test
    fun `scan queues the bugs of a task made in Cruise without reading Jira`() {
        val task = taskWithId("WEB-1", tracker = TaskTracker.NONE)
        enable()
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(listOf(bug("WEB-4")))
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "WEB-4")).thenReturn(null)
        drainIsNoop()

        deliveryQaBugfixService.scan()

        verify(bugFixRepository).save(anyOfType(DeliveryBugFix::class.java))
        verify(jiraClient, never()).getIssue("WEB-1")
    }

    @Test
    fun `scan queues nothing when in rework but no bugs are filed`() {
        val task = taskWithId("ACME-1")
        enable()
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(jiraClient.getIssue("ACME-1")).thenReturn(jiraIssue("ACME-1", status = "Rework"))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(emptyList())
        drainIsNoop()

        deliveryQaBugfixService.scan()

        verify(bugFixRepository, never()).save(anyOfType(DeliveryBugFix::class.java))
    }

    @Test
    fun `scan auto-reworks a MERGED fix when the bug is back in the rework status`() {
        val task = taskWithId("ACME-1")
        enable()
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_AUTO_REWORK, true)).thenReturn(true)
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(jiraClient.getIssue("ACME-1")).thenReturn(jiraIssue("ACME-1", "In QA"))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(listOf(bug("ACME-2", status = "Rework")))
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "ACME-2")).thenReturn(bf)
        drainIsNoop()

        deliveryQaBugfixService.scan()

        assertEquals(BugFixStatus.PENDING, bf.status)
        assertEquals(1, bf.reworkCount)
    }

    @Test
    fun `scan stops auto-reworking at the cap`() {
        val task = taskWithId("ACME-1")
        enable()
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_AUTO_REWORK, true)).thenReturn(true)
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(jiraClient.getIssue("ACME-1")).thenReturn(jiraIssue("ACME-1", "In QA"))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(listOf(bug("ACME-2", status = "Rework")))
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        bf.reworkCount = 3
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "ACME-2")).thenReturn(bf)
        drainIsNoop()

        deliveryQaBugfixService.scan()

        assertEquals(BugFixStatus.MERGED, bf.status) // capped — stays merged, human can still use Rework
        assertEquals(3, bf.reworkCount)
    }

    @Test
    fun `scan does not rework when auto-rework is disabled`() {
        val task = taskWithId("ACME-1")
        enable()
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_AUTO_REWORK, true)).thenReturn(false)
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(jiraClient.getIssue("ACME-1")).thenReturn(jiraIssue("ACME-1", "In QA"))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(listOf(bug("ACME-2", status = "Rework")))
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "ACME-2")).thenReturn(bf)
        drainIsNoop()

        deliveryQaBugfixService.scan()

        assertEquals(BugFixStatus.MERGED, bf.status)
        assertEquals(0, bf.reworkCount)
    }

    @Test
    fun `scan does not rework a MERGED fix when the bug status is not rework`() {
        val task = taskWithId("ACME-1")
        enable()
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_AUTO_REWORK, true)).thenReturn(true)
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(jiraClient.getIssue("ACME-1")).thenReturn(jiraIssue("ACME-1", "In QA"))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(listOf(bug("ACME-2", status = "QUEUED FOR TEST")))
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "ACME-2")).thenReturn(bf)
        drainIsNoop()

        deliveryQaBugfixService.scan()

        assertEquals(BugFixStatus.MERGED, bf.status)
    }

    @Test
    fun `scan does not rework a FAILED fix even in the rework status`() {
        val task = taskWithId("ACME-1")
        enable()
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_AUTO_REWORK, true)).thenReturn(true)
        `when`(taskRepository.findByPhaseIn(PhaseGroup.QA.phases)).thenReturn(listOf(task))
        `when`(jiraClient.getIssue("ACME-1")).thenReturn(jiraIssue("ACME-1", "In QA"))
        `when`(deliveryService.acceptanceBugs(task.id!!)).thenReturn(listOf(bug("ACME-2", status = "Rework")))
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.FAILED)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(task.id!!, "ACME-2")).thenReturn(bf)
        drainIsNoop()

        deliveryQaBugfixService.scan()

        assertEquals(BugFixStatus.FAILED, bf.status) // FAILED keeps the manual Retry path
    }

    // ── Serialization ──────────────────────────────────────────────────────────

    @Test
    fun `processNext does not start a fix when one is already running`() {
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(true)

        deliveryQaBugfixService.processNext()

        verify(bugFixRepository, never()).findFirstByStatusOrderByUpdatedAtAsc(anyOfType(BugFixStatus::class.java))
        verifyNoInteractions(agentSessionManager)
    }

    /** While the launch gate refuses a fix's session — a paused Claude subscription — nothing starts, nothing fails. */
    @Test
    fun `processNext leaves the next fix pending while the launch gate refuses its session`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.PENDING)
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(
            agentSessionManager.launchRefusal(anyOfType(UUID::class.java), ArgumentMatchers.eq("BugFix") ?: "BugFix", ArgumentMatchers.eq(false)),
        ).thenReturn("Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token")

        deliveryQaBugfixService.processNext()

        assertEquals(BugFixStatus.PENDING, bf.status)
        verifyNoInteractions(jiraClient, phaseExecutor)
    }

    /**
     * Session limits: with no slot free — the server's all in use, or the organization's own — the next fix is not
     * prepared only to be refused at its claim: no Jira read, no screenshots, no worktree, nothing in its log.
     */
    @Test
    fun `processNext leaves the next fix pending, unprepared, while no session slot is free`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.PENDING)
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(agentSessionManager.slotRefusal()).thenReturn(NoFreeSessionSlot(1, organization = true))

        deliveryQaBugfixService.processNext()

        assertEquals(BugFixStatus.PENDING, bf.status)
        verifyNoInteractions(jiraClient, phaseExecutor)
        verify(agentSessionManager, never()).launchRefusal(
            anyOfType(UUID::class.java),
            ArgumentMatchers.eq("BugFix") ?: "BugFix",
            ArgumentMatchers.eq(false),
        )
    }

    @Test
    fun `a Retry the launch gate refuses is a 409 with its reason, before anything changes`() {
        doThrow(
            LocalSessionRefused("Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token"),
        ).`when`(agentSessionManager).checkLaunch(anyOfType(UUID::class.java), ArgumentMatchers.eq("BugFix") ?: "BugFix", ArgumentMatchers.eq(false))

        val refused = assertThrows(LocalSessionRefused::class.java) { deliveryQaBugfixService.retryBugFix(UUID.randomUUID(), "ACME-2") }

        assertEquals(
            "Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token",
            refused.message,
        )
        verifyNoInteractions(bugFixRepository)
    }

    // ── Reviewer copy ────────────────────────────────────────────────────────────

    @Test
    fun `onFixFinished records the fix PR, copies the main PR reviewers and assigns the opener`() {
        val task = taskWithId("ACME-1", mainPrUrl = "https://github.com/acme-org/backend/pull/10")
        val bf = bugFixWithId(task.id!!, "fix opened: https://github.com/acme-org/backend/pull/55")
        bf.watchdogRestarts = 2
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(gitHubClient.getRequestedReviewers("acme-org", "backend", 10)).thenReturn(listOf("x"))
        `when`(gitHubClient.getPrReviews("acme-org", "backend", 10)).thenReturn(listOf(GitHubReview("APPROVED", "y")))
        `when`(gitHubClient.getPr("acme-org", "backend", 55))
            .thenReturn(fixPrOpenedBy("ruslan"))
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix")

        verify(bugFixPrRepository).save(anyOfType(DeliveryBugFixPr::class.java))
        verify(gitHubClient).requestReviewers("acme-org", "backend", 55, listOf("x", "y"))
        // The fix PR's opener lands in its Assignees — the same convenience task PRs get on entering Review.
        verify(gitHubClient).updatePr("acme-org", "backend", 55, assignees = listOf("ruslan"))
        verify(jiraClient).transitionToStatus("ACME-2", "Ready for Review")
        assertEquals(BugFixStatus.MONITORING, bf.status)
        assertEquals(0, bf.watchdogRestarts)
    }

    /** The fix PR as GitHub returns it right after the agent's `gh pr create` — opened by [user], unassigned. */
    private fun fixPrOpenedBy(user: String) =
        GitHubPr(
            number = 55,
            title = "t",
            state = "open",
            headRef = "ACME-2-AI-fix",
            baseRef = "ACME-1-AI-x",
            user = user,
            assignees = emptyList(),
        )

    @Test
    fun `extractAllPrUrls finds all distinct PR urls`() {
        val log =
            "opened https://github.com/Org/a/pull/1 and https://github.com/Org/b/pull/2\n" +
                "again https://github.com/Org/a/pull/1"
        assertEquals(
            listOf("https://github.com/Org/a/pull/1", "https://github.com/Org/b/pull/2"),
            deliveryQaBugfixService.extractAllPrUrls(log),
        )
    }

    // ── Fix-PR monitor ───────────────────────────────────────────────────────────

    @Test
    fun `monitor auto-merges a fix PR at the approval threshold`() {
        val pr =
            bugFixPr("https://github.com/acme-org/backend/pull/55").apply {
                approvalCount = 2
            } // approvals already recorded — not the first-approval edge
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.mergePr("acme-org", "backend", 55, MergeMethod.SQUASH, "Auto-merge AI bug fix ${pr.fixBranch}"))
            .thenReturn(true)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)

        deliveryQaBugfixService.monitorFixPrs()

        verify(gitHubClient).mergePr("acme-org", "backend", 55, MergeMethod.SQUASH, "Auto-merge AI bug fix ${pr.fixBranch}")
        verify(jiraClient).transitionToStatus("ACME-2", "QUEUED FOR TEST")
        assertTrue(pr.merged)
        assertFalse(pr.reviewMonitorActive)
        assertEquals(BugFixStatus.MERGED, bf.status)
        assertNotNull(bf.mergedAt)
        verify(workspaceManager).releaseGroup("ACME-2-AI-fix") // fix worktrees freed once everything merged
    }

    /**
     * A fix approved by two bots is at the threshold and still unreviewed by anybody whose judgement is
     * trusted — the same rule that holds a task in REVIEW holds the merge.
     */
    @Test
    fun `monitor does not merge a fix PR approved only by bots`() {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55").apply { approvalCount = 2 }
        monitorEnabled(autoMerge = true)
        `when`(deliverySettingsResolver.botLogins()).thenReturn(setOf("review-bot-one", "helper-bot"))
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55))
            .thenReturn(listOf("review-bot-one", "helper-bot"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(pr.bugFixId))
            .thenReturn(Optional.of(bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)))
        // No bug-status stub on purpose: nothing transitions when nothing merges, and this class is strict.

        deliveryQaBugfixService.monitorFixPrs()

        verify(gitHubClient, never()).mergePr(
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyInt(),
            anyOfType(MergeMethod::class.java),
            ArgumentMatchers.anyString(),
        )
        assertFalse(pr.merged)
        assertTrue(pr.reviewMonitorActive) // still watched: a human approval can still arrive
        assertEquals("review-bot-one, helper-bot", pr.approvedBy)
    }

    /** One human among them and the same PR merges — the bots are not what blocked it. */
    @Test
    fun `monitor merges the same fix PR once a human approves it too`() {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55").apply { approvalCount = 2 }
        monitorEnabled(autoMerge = true)
        `when`(deliverySettingsResolver.botLogins()).thenReturn(setOf("review-bot-one", "helper-bot"))
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("review-bot-one", "alice"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.mergePr("acme-org", "backend", 55, MergeMethod.SQUASH, "Auto-merge AI bug fix ${pr.fixBranch}"))
            .thenReturn(true)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(pr.bugFixId))
            .thenReturn(Optional.of(bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)))

        deliveryQaBugfixService.monitorFixPrs()

        verify(gitHubClient).mergePr("acme-org", "backend", 55, MergeMethod.SQUASH, "Auto-merge AI bug fix ${pr.fixBranch}")
        assertTrue(pr.merged)
    }

    @Test
    fun `monitor does not merge when auto-merge is disabled`() {
        val pr =
            bugFixPr("https://github.com/acme-org/backend/pull/55").apply {
                approvalCount = 2
            } // approvals already recorded — not the first-approval edge
        monitorEnabled(autoMerge = false)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))

        deliveryQaBugfixService.monitorFixPrs()

        assertFalse(pr.merged)
        assertTrue(pr.reviewMonitorActive)
    }

    @Test
    fun `monitor spawns a review session when there are unhandled comments`() {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55")
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55))
            .thenReturn(listOf(reviewComment(), reviewComment()))
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenReturn(true)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))

        deliveryQaBugfixService.monitorFixPrs()

        verify(phaseExecutor).startWithSink(
            anySpec(),
            anyOfType(SessionSink::class.java),
            anyCleanup(),
            anyOnDone(),
        )
        assertFalse(pr.merged)
    }

    /** The ticket the bug was found against: the snapshot the parent task's phases read, when they read one. */
    @Test
    fun `a fix's review round on a task whose phases read the snapshot is pointed at it and may read there`() {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55")
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(listOf(reviewComment()))
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(bf.taskId)).thenReturn(Optional.of(DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.TESTING)))
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        var spec: ExecutionSpec? = null
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone())).thenAnswer {
            spec = it.arguments[0] as ExecutionSpec
            true
        }
        val snapshot =
            PhaseSnapshot(
                1,
                SnapshotStatus.READY,
                Path
                    .of("/opt/repos/.sources/ACME-1/snap-1"),
                Instant.parse("2026-10-18T09:00:00Z"),
                null,
            )
        val reading =
            mock(SnapshotReadingService::class.java) { call ->
                if (call.method.name == "toRead") snapshot else null
            }

        serviceWith(noPersonalTokens(), reading).monitorFixPrs()

        assertEquals(listOf("/opt/repos/.sources/ACME-1/snap-1"), spec!!.readDirs)
        assertTrue(
            spec!!.prompt.contains("TASK SOURCES — everything the portal collected about ACME-1, the task this work belongs to, in snapshot 1"),
        )
    }

    @Test
    fun `monitor consumes noise-only comments without a session and still auto-merges`() {
        val pr =
            bugFixPr("https://github.com/acme-org/backend/pull/55").apply {
                approvalCount = 2
            } // approvals already recorded — not the first-approval edge
        monitorEnabled(autoMerge = true)
        `when`(
            deliverySettingsResolver.getList(
                DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES,
                emptyList(),
            ),
        ).thenReturn(TestWorkflow.NOISE_RULES)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(
            listOf(
                GitHubReviewComment(
                    id = 9L,
                    user = "review-bot-two",
                    body = "## Final recommendation\nAll good.\n**APPROVE**",
                    path = null,
                    createdAt = "2026-01-01",
                ),
            ),
        )
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(gitHubClient.mergePr("acme-org", "backend", 55, MergeMethod.SQUASH, "Auto-merge AI bug fix ${pr.fixBranch}"))
            .thenReturn(true)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)

        deliveryQaBugfixService.monitorFixPrs()

        verify(phaseExecutor, never()).startWithSink(
            anySpec(),
            anyOfType(SessionSink::class.java),
            anyCleanup(),
            anyOnDone(),
        )
        assertEquals(1, pr.reviewCommentsHandled) // consumed, so it can never block the monitor again
        verify(gitHubClient).mergePr("acme-org", "backend", 55, MergeMethod.SQUASH, "Auto-merge AI bug fix ${pr.fixBranch}")
        assertTrue(pr.merged) // the noise verdict no longer starves the merge branch of the pass
    }

    /** The fix session's own replies come back with the comments: answering them would be the portal talking to itself. */
    @Test
    fun `monitor consumes the portal's own replies without a session and still auto-merges`() {
        val pr =
            bugFixPr("https://github.com/acme-org/backend/pull/55").apply {
                approvalCount = 2
            }
        monitorEnabled(autoMerge = true)
        // No noise rules stubbed: a reply carrying the marker is set aside before the noise filter is asked.
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(
            listOf(
                GitHubReviewComment(
                    id = 9L,
                    user = "CruiseDeveloper",
                    body = "Fixed in abc1234: null check added ${PortalReplies.MARKER}",
                    path = "src/Foo.kt",
                    createdAt = "2026-01-01",
                ),
            ),
        )
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(gitHubClient.mergePr("acme-org", "backend", 55, MergeMethod.SQUASH, "Auto-merge AI bug fix ${pr.fixBranch}"))
            .thenReturn(true)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)

        deliveryQaBugfixService.monitorFixPrs()

        verify(phaseExecutor, never()).startWithSink(
            anySpec(),
            anyOfType(SessionSink::class.java),
            anyCleanup(),
            anyOnDone(),
        )
        assertEquals(1, pr.reviewCommentsHandled)
        assertTrue(pr.merged)
    }

    @Test
    fun `monitor starts a CI fix session and does not merge when CI is failing`() {
        val pr =
            bugFixPr("https://github.com/acme-org/backend/pull/55").apply {
                approvalCount = 2
            } // approvals already recorded — not the first-approval edge
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.FAILURE)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(deliverySettingsResolver.prFixCiEnabled()).thenReturn(true)
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenReturn(true)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))

        deliveryQaBugfixService.monitorFixPrs()

        verify(phaseExecutor).startWithSink(
            anySpec(),
            anyOfType(SessionSink::class.java),
            anyCleanup(),
            anyOnDone(),
        )
        assertFalse(pr.merged)
        assertEquals(1, pr.ciFixAttempts)
    }

    @Test
    fun `a fix PR whose build three CI-fix sessions could not fix gets no fourth, and the bug log says so once`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr = fixPr(bf.id!!, "backend", 55).apply { ciFixAttempts = 3 }
        monitorEnabled(autoMerge = true)
        `when`(deliverySettingsResolver.prFixCiEnabled()).thenReturn(true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.FAILURE)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()
        deliveryQaBugfixService.monitorFixPrs()

        verify(phaseExecutor, never()).startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone())
        assertEquals(1, Regex("still failing on backend#55 after 3 CI-fix sessions").findAll(bf.logOutput.orEmpty()).count(), bf.logOutput)
    }

    @Test
    fun `a green build resets a fix PR's CI-fix budget`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr = fixPr(bf.id!!, "backend", 55).apply { ciFixAttempts = 2 }
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(0, pr.ciFixAttempts)
    }

    @Test
    fun `monitor does not merge while CI is pending`() {
        val pr =
            bugFixPr("https://github.com/acme-org/backend/pull/55").apply {
                approvalCount = 2
            } // approvals already recorded — not the first-approval edge
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.PENDING)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))

        deliveryQaBugfixService.monitorFixPrs()

        assertFalse(pr.merged)
    }

    @Test
    fun `monitor moves the bug to In Review on the first approval`() {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55") // persisted approvalCount = 0
        monitorEnabled(autoMerge = true)
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.PENDING)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice")) // first approval arrives
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)

        deliveryQaBugfixService.monitorFixPrs()

        verify(jiraClient).transitionToStatus("ACME-2", "In Review")
    }

    @Test
    fun `monitor does not re-fire In Review when approvals were already recorded`() {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55").apply { approvalCount = 1 }
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.PENDING)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice", "bob")) // second approval
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))

        deliveryQaBugfixService.monitorFixPrs()

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    // ── Fix PRs merged or closed outside the portal ──────────────────────────────────

    /** ACME-1291: the last fix PR was merged by a person; only the bot's own merge used to count. */
    @Test
    fun `a fix PR merged by a person is noticed, and the bug completes`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr = fixPr(bf.id!!, "backend", 55)
        monitorEnabled(autoMerge = true)
        jiraMovesBugs()
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, merged = true))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertTrue(pr.merged)
        assertFalse(pr.reviewMonitorActive)
        assertEquals(BugFixStatus.MERGED, bf.status)
        verify(jiraClient).transitionToStatus("ACME-2", "QUEUED FOR TEST")
        assertTrue(bf.logOutput!!.contains("backend#55 was merged outside the portal"), bf.logOutput)
        // Out of the pass's hands: nothing more is read about it, and nothing tries to merge it again.
        verify(gitHubClient, never()).getCiState(anyString(), anyString(), anyString())
        verify(gitHubClient, never()).mergePr(anyString(), anyString(), ArgumentMatchers.anyInt(), anyOfType(MergeMethod::class.java), anyString())
    }

    /** Merged by hand while nobody watched and noticed only now: the fix landed when GitHub merged it, not when the portal saw it. */
    @Test
    fun `a fix merged by hand completes at the time GitHub merged it`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr = fixPr(bf.id!!, "backend", 55)
        monitorEnabled(autoMerge = true)
        jiraMovesBugs()
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, merged = true, mergedAt = "2026-08-14T09:30:00Z"))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.MERGED, bf.status)
        assertEquals(Instant.parse("2026-08-14T09:30:00Z"), bf.mergedAt)
    }

    @Test
    fun `a fix PR closed without merging stops being monitored, and the merged rest completes the bug`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val merged = fixPr(bf.id!!, "backend", 55, merged = true)
        val closed = fixPr(bf.id!!, "accounting", 56)
        monitorEnabled(autoMerge = true)
        jiraMovesBugs()
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(closed))
        `when`(gitHubClient.getPr("acme-org", "accounting", 56)).thenReturn(ghPr(56, closed = true))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(merged, closed))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertTrue(closed.closed)
        assertFalse(closed.merged)
        assertFalse(closed.reviewMonitorActive)
        assertEquals(BugFixStatus.MERGED, bf.status)
        verify(jiraClient).transitionToStatus("ACME-2", "QUEUED FOR TEST")
        assertTrue(bf.logOutput!!.contains("accounting#56 was closed without merging outside the portal"), bf.logOutput)
    }

    @Test
    fun `a fix whose every PR was closed without merging fails`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr = fixPr(bf.id!!, "backend", 55)
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, closed = true))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.FAILED, bf.status)
        assertTrue(bf.logOutput!!.contains("closed without merging — Retry runs the fix again"), bf.logOutput)
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        verify(workspaceManager).releaseGroup("ACME-2-AI-fix")
    }

    /** ACME-39: merged by hand in August, its task long done — the portal catches up, Jira is left where people put it. */
    @Test
    fun `a fix of a done task completes without moving its Jira bug`() {
        val task = taskWithId("ACME-1").apply { phase = DeliveryPhase.DONE }
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        val pr = fixPr(bf.id!!, "backend", 55)
        monitorEnabled(autoMerge = true)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, merged = true))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.MERGED, bf.status)
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertTrue(bf.logOutput!!.contains("its task is done"), bf.logOutput)
    }

    /** The merged rows are the earlier attempt's: a rework whose own PRs were all closed did not fix anything. */
    @Test
    fun `a rework whose new PRs were all closed fails, merged history notwithstanding`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING).apply { reworkCount = 1 }
        val earlier = fixPr(bf.id!!, "backend", 55, merged = true).apply { createdAt = Instant.parse("2026-10-01T10:00:00Z") }
        val rework =
            fixPr(bf.id!!, "backend", 77).apply {
                fixBranch = "ACME-2-AI-fix-r1"
                createdAt = Instant.parse("2026-10-10T10:00:00Z")
            }
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(rework))
        `when`(gitHubClient.getPr("acme-org", "backend", 77)).thenReturn(ghPr(77, closed = true))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(earlier, rework))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.FAILED, bf.status)
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    /** Its last PR settled while a session of the fix ran: no active row is left to bring it back to the check. */
    @Test
    fun `a fix that settled while a session ran completes on the next pass`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr = fixPr(bf.id!!, "backend", 55, merged = true)
        monitorEnabled(autoMerge = true)
        jiraMovesBugs()
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(emptyList())
        `when`(bugFixRepository.findIdsByStatusIn(waitingOnPrs)).thenReturn(listOf(bf.id!!))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.MERGED, bf.status)
        verify(jiraClient).transitionToStatus("ACME-2", "QUEUED FOR TEST")
    }

    @Test
    fun `a fix of a done task whose every PR was closed fails without sending anyone to Retry`() {
        val task = taskWithId("ACME-1").apply { phase = DeliveryPhase.DONE }
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        val pr = fixPr(bf.id!!, "backend", 55)
        monitorEnabled(autoMerge = true)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, closed = true))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.FAILED, bf.status)
        assertFalse(bf.logOutput!!.contains("Retry"), bf.logOutput)
    }

    /** The watchdog gave up on it while its pull request stayed open; a person merged it afterwards. */
    @Test
    fun `a fix the watchdog gave up on completes once a person merges its PR`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.FAILED)
        val pr = fixPr(bf.id!!, "backend", 55)
        monitorEnabled(autoMerge = true)
        jiraMovesBugs()
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, merged = true))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.MERGED, bf.status)
        verify(jiraClient).transitionToStatus("ACME-2", "QUEUED FOR TEST")
    }

    /** Its merged rows are the earlier attempt's: a rework that failed before opening anything has landed nothing. */
    @Test
    fun `a rework that opened nothing is not completed by its earlier attempt's merged PRs`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.FAILED).apply { reworkCount = 1 }
        val earlier = fixPr(bf.id!!, "backend", 55, merged = true)
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(emptyList())
        `when`(bugFixRepository.findIdsByStatusIn(waitingOnPrs)).thenReturn(listOf(bf.id!!))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(earlier))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.FAILED, bf.status)
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `one fix the sweep cannot check does not stop it checking the next`() {
        val broken = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr = fixPr(bf.id!!, "backend", 55, merged = true)
        monitorEnabled(autoMerge = true)
        jiraMovesBugs()
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(emptyList())
        `when`(bugFixRepository.findIdsByStatusIn(waitingOnPrs)).thenReturn(listOf(broken.id!!, bf.id!!))
        `when`(bugFixPrRepository.findByBugFixId(broken.id!!)).thenThrow(IllegalStateException("connection reset"))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.MERGED, bf.status)
    }

    /** A person merged its PR while a review session ran; the restart must not throw the fix back to a fresh run. */
    @Test
    fun `recover orphaned RUNNING fix whose PR a person merged keeps it out of a re-run`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.RUNNING)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf))
        `when`(agentSessionManager.isSessionActive(bf.sessionKey)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(fixPr(bf.id!!, "backend", 9, merged = true)))
        drainIsNoop()

        deliveryQaBugfixService.processNext()

        assertEquals(BugFixStatus.MONITORING, bf.status) // the next pass completes it
    }

    @Test
    fun `a hung fix whose PR a person closed is watched again, not re-run`() {
        watchdogSettings()
        val bf = runningFix(idleAgoSec = 1800)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf), emptyList())
        `when`(agentSessionManager.abortSession(bf.sessionKey)).thenReturn(true)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(fixPr(bf.id!!, "backend", 9).apply { closed = true }))
        drainIsNoop()

        deliveryQaBugfixService.checkHungFixes()

        assertEquals(BugFixStatus.MONITORING, bf.status)
    }

    /** GitHub keeps a closed pull request's branch: a retry pushing onto the rejected commits is refused — or rebased onto them. */
    @Test
    fun `Retry of a fix whose every PR was closed deletes their branches first`() {
        val taskId = UUID.randomUUID()
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.FAILED)
        val closed = fixPr(bf.id!!, "backend", 55).apply { this.closed = true }
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(closed))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        drainIsNoop()

        assertTrue(deliveryQaBugfixService.retryBugFix(taskId, "ACME-2"))

        verify(gitHubClient).deleteBranch("acme-org", "backend", "ACME-2-AI-fix")
        assertEquals(BugFixStatus.PENDING, bf.status)
    }

    @Test
    fun `Retry of a fix whose PR is still open leaves its branch alone, and gives it a fresh CI-fix budget`() {
        val taskId = UUID.randomUUID()
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.FAILED)
        val open = fixPr(bf.id!!, "backend", 55).apply { ciFixAttempts = 4 }
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(open))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        drainIsNoop()

        assertTrue(deliveryQaBugfixService.retryBugFix(taskId, "ACME-2"))

        verify(gitHubClient, never()).deleteBranch(anyString(), anyString(), anyString())
        assertEquals(0, open.ciFixAttempts)
    }

    /** GitHub moved it to production when the task's branch went: merging it now would ship a fix nobody tested there. */
    @Test
    fun `a fix PR whose base moved off the task's branch is not merged, and the portal says so`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr = fixPr(bf.id!!, "backend", 55).apply { approvalCount = 2 }
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, base = "production"))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        verify(gitHubClient, never()).mergePr(anyString(), anyString(), ArgumentMatchers.anyInt(), anyOfType(MergeMethod::class.java), anyString())
        assertTrue(pr.isOpen())
        assertFalse(pr.reviewMonitorActive)
        assertEquals(BugFixStatus.MONITORING, bf.status)
        assertTrue(bf.logOutput!!.contains("backend#55 now targets production"), bf.logOutput)
    }

    /** A verdict given after the person's merge was given on a build that already had the fix. */
    @Test
    fun `a merge noticed late keeps a QA verdict given after it`() {
        val task =
            taskWithId("ACME-1").apply {
                qaAgentResolution = "PASSED"
                qaAgentResolutionAt = Instant.parse("2026-10-12T10:00:00Z")
            }
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        val pr = fixPr(bf.id!!, "backend", 55)
        monitorEnabled(autoMerge = true)
        jiraMovesBugs()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55))
            .thenReturn(ghPr(55, merged = true, mergedAt = "2026-10-12T09:11:29Z"))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(BugFixStatus.MERGED, bf.status)
        assertEquals("PASSED", task.qaAgentResolution)
    }

    @Test
    fun `a fix PR GitHub cannot be asked about does not stop the pass for the next one`() {
        val broken = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val unreadable = fixPr(broken.id!!, "accounting", 54)
        val pr = fixPr(bf.id!!, "backend", 55)
        monitorEnabled(autoMerge = true)
        jiraMovesBugs()
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(unreadable, pr))
        `when`(gitHubClient.getPr("acme-org", "accounting", 54)).thenThrow(RuntimeException("502 Bad Gateway"))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, merged = true))
        `when`(bugFixPrRepository.findByBugFixId(broken.id!!)).thenReturn(listOf(unreadable))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(broken.id!!)).thenReturn(Optional.of(broken))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))

        deliveryQaBugfixService.monitorFixPrs()

        assertTrue(unreadable.isOpen())
        assertEquals(BugFixStatus.MONITORING, broken.status)
        assertEquals(BugFixStatus.MERGED, bf.status)
    }

    @Test
    fun `requestBugFixChanges works on the open PR, never a closed one`() {
        val taskId = UUID.randomUUID()
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val closed = fixPr(bf.id!!, "accounting", 54).apply { this.closed = true }
        val open = fixPr(bf.id!!, "backend", 55)
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(closed, open))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        var reviewedRepo: String? = null
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone()))
            .thenAnswer { inv ->
                reviewedRepo = (inv.arguments[0] as ExecutionSpec).repo
                true
            }

        assertTrue(deliveryQaBugfixService.requestBugFixChanges(taskId, "ACME-2", "please rename the variable"))

        assertEquals("backend", reviewedRepo)
    }

    // ── Refresh from the Bugs tab ────────────────────────────────────────────────

    @Test
    fun `refresh reads every open fix PR and completes the bug it settles`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        val mergedByBot = fixPr(bf.id!!, "accounting", 54, merged = true)
        val mergedByHand = fixPr(bf.id!!, "backend", 55)
        jiraMovesBugs()
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(bugFixRepository.findByTaskId(task.id!!)).thenReturn(listOf(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(mergedByBot, mergedByHand))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, merged = true))

        val problems = deliveryQaBugfixService.refreshFixPrs(task.id!!)

        assertTrue(problems.isEmpty(), problems.toString())
        assertTrue(mergedByHand.merged)
        assertEquals(BugFixStatus.MERGED, bf.status)
        verify(jiraClient).transitionToStatus("ACME-2", "QUEUED FOR TEST")
        // Settled rows are not read again, and nothing is merged or started.
        verify(gitHubClient, never()).getPr("acme-org", "accounting", 54)
        verify(gitHubClient, never()).mergePr(anyString(), anyString(), ArgumentMatchers.anyInt(), anyOfType(MergeMethod::class.java), anyString())
    }

    /** The same first-approval move as the monitor: a Refresh that only stored the count would leave the monitor no edge. */
    @Test
    fun `refresh re-reads the approvals of a fix PR that is still open`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        val pr = fixPr(bf.id!!, "backend", 55)
        jiraMovesBugs()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(bugFixRepository.findByTaskId(task.id!!)).thenReturn(listOf(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice"))

        val problems = deliveryQaBugfixService.refreshFixPrs(task.id!!)

        assertTrue(problems.isEmpty(), problems.toString())
        assertEquals(1, pr.approvalCount)
        assertEquals("alice", pr.approvedBy)
        assertNotNull(pr.lastReviewCheck)
        assertEquals(BugFixStatus.MONITORING, bf.status)
        verify(jiraClient).transitionToStatus("ACME-2", "In Review")
    }

    @Test
    fun `refresh says which pull request it could not read`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        val pr = fixPr(bf.id!!, "backend", 55)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(bugFixRepository.findByTaskId(task.id!!)).thenReturn(listOf(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenThrow(RuntimeException("502 Bad Gateway"))

        val problems = deliveryQaBugfixService.refreshFixPrs(task.id!!)

        assertEquals(listOf("backend PR #55: could not read it: 502 Bad Gateway"), problems)
        assertTrue(pr.isOpen())
    }

    @Test
    fun `refresh of a task without fix PRs says so`() {
        val task = taskWithId("ACME-1")
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(bugFixRepository.findByTaskId(task.id!!)).thenReturn(emptyList())

        assertEquals(listOf("No bug fix of this task has a pull request yet — nothing to read."), deliveryQaBugfixService.refreshFixPrs(task.id!!))
    }

    @Test
    fun `refresh of a task that does not exist is refused`() {
        assertThrows(IllegalArgumentException::class.java) { deliveryQaBugfixService.refreshFixPrs(UUID.randomUUID()) }
    }

    /** Somebody closed it and opened it again — to re-run CI, say: Refresh is the way back from "closed". */
    @Test
    fun `refresh notices a closed fix PR somebody reopened and watches it again`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.FAILED)
        setId(bf, UUID.randomUUID())
        val pr =
            fixPr(bf.id!!, "backend", 55).apply {
                closed = true
                reviewMonitorActive = false
            }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(bugFixRepository.findByTaskId(task.id!!)).thenReturn(listOf(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(emptyList())

        val problems = deliveryQaBugfixService.refreshFixPrs(task.id!!)

        assertTrue(problems.isEmpty(), problems.toString())
        assertTrue(pr.isOpen())
        assertTrue(pr.reviewMonitorActive)
        assertEquals(BugFixStatus.MONITORING, bf.status)
        assertTrue(bf.logOutput!!.contains("backend#55 was reopened"), bf.logOutput)
    }

    @Test
    fun `a closed fix PR that was reopened and merged counts as merged, not closed`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.FAILED)
        setId(bf, UUID.randomUUID())
        val pr =
            fixPr(bf.id!!, "backend", 55).apply {
                closed = true
                reviewMonitorActive = false
            }
        jiraMovesBugs()
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(bugFixRepository.findByTaskId(task.id!!)).thenReturn(listOf(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, merged = true))

        deliveryQaBugfixService.refreshFixPrs(task.id!!)

        assertTrue(pr.merged)
        assertFalse(pr.closed)
        assertEquals(BugFixStatus.MERGED, bf.status)
    }

    @Test
    fun `refresh does not complete a fix while a session of it runs`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.RUNNING)
        setId(bf, UUID.randomUUID())
        val pr = fixPr(bf.id!!, "backend", 55)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(bugFixRepository.findByTaskId(task.id!!)).thenReturn(listOf(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(gitHubClient.getPr("acme-org", "backend", 55)).thenReturn(ghPr(55, merged = true))

        deliveryQaBugfixService.refreshFixPrs(task.id!!)

        assertTrue(pr.merged)
        assertEquals(BugFixStatus.RUNNING, bf.status) // it completes once the session settles it back to MONITORING
    }

    // ── Orphan recovery + dedup ──────────────────────────────────────────────────

    @Test
    fun `recover orphaned RUNNING with PRs goes back to MONITORING (not re-run)`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.RUNNING)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf))
        `when`(agentSessionManager.isSessionActive(bf.sessionKey)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(bugFixPr("https://github.com/Org/backend/pull/9")))
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(null)

        deliveryQaBugfixService.processNext()

        assertEquals(BugFixStatus.MONITORING, bf.status)
    }

    @Test
    fun `recover orphaned RUNNING without PRs goes back to PENDING`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.RUNNING)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf))
        `when`(agentSessionManager.isSessionActive(bf.sessionKey)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(emptyList())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(null)

        deliveryQaBugfixService.processNext()

        assertEquals(BugFixStatus.PENDING, bf.status)
    }

    @Test
    fun `reconcileOnStartup recovers orphaned RUNNING fixes independent of Jira sync`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.RUNNING)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf))
        `when`(agentSessionManager.isSessionActive(bf.sessionKey)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(bugFixPr("https://github.com/Org/backend/pull/9")))

        deliveryQaBugfixService.reconcileOnStartup()

        assertEquals(BugFixStatus.MONITORING, bf.status)
    }

    @Test
    fun `reconcileOnStartup sweeps scratch dirs older than a day`() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        val old = File(tempRepos, ".bugfix-scratch/ACME-9-r0").apply { mkdirs() }
        old.setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000)
        val fresh = File(tempRepos, ".bugfix-scratch/ACME-8-r0").apply { mkdirs() }

        deliveryQaBugfixService.reconcileOnStartup()

        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun `onFixFinished skips a PR URL that is already recorded`() {
        val task = taskWithId("ACME-1")
        val bf = bugFixWithId(task.id!!, "opened https://github.com/acme-org/backend/pull/55")
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(listOf(bugFixPr("https://github.com/acme-org/backend/pull/55")))
        // merged=false by default → hasOpenPrs=true → MONITORING without entering the newUrls block

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix")

        verify(bugFixPrRepository, never()).save(anyOfType(DeliveryBugFixPr::class.java))
        assertEquals(BugFixStatus.MONITORING, bf.status)
    }

    @Test
    fun `onFixFinished fails a rework whose session opened no new PR despite old URLs in the log`() {
        val task = taskWithId("ACME-1")
        // Log contains ONLY the previous attempt's URL; the rework session printed nothing new.
        val bf = bugFixWithId(task.id!!, "old: https://github.com/acme-org/backend/pull/55")
        bf.reworkCount = 1
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(listOf(bugFixPr("https://github.com/acme-org/backend/pull/55").apply { merged = true }))
        drainIsNoop()

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix-r1")

        assertEquals(BugFixStatus.FAILED, bf.status) // no NEW PR — not a zombie MONITORING
        verify(bugFixPrRepository, never()).save(anyOfType(DeliveryBugFixPr::class.java))
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), anyString(), anyList())
    }

    @Test
    fun `onFixFinished comments only the new PR on a rework`() {
        val task = taskWithId("ACME-1")
        val bf =
            bugFixWithId(
                task.id!!,
                "old: https://github.com/acme-org/backend/pull/55 new: https://github.com/acme-org/backend/pull/77",
            )
        bf.reworkCount = 1
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        val oldMergedPr = bugFixPr("https://github.com/acme-org/backend/pull/55").apply { merged = true }
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(
                listOf(oldMergedPr),
                listOf(
                    oldMergedPr,
                    bugFixPr("https://github.com/acme-org/backend/pull/77").apply { fixBranch = "ACME-2-AI-fix-r1" },
                ),
            )
        drainIsNoop()

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix-r1")

        verify(jiraClient).addMultilineCommentWithMentions(
            anyString(),
            ArgumentMatchers.argThat<String> { it.contains("pull/77") && !it.contains("pull/55") } ?: "",
            anyList(),
        )
    }

    // ── Bugs-tab projection ──────────────────────────────────────────────────────

    @Test
    fun `bugFixesFor maps bug fixes and their PRs`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        bf.prs.add(
            DeliveryBugFixPr(
                bugFixId = UUID.randomUUID(),
                repo = "backend",
                fixBranch = "b",
                baseBranch = "t",
                prUrl = "https://github.com/Org/backend/pull/55",
                merged = false,
                approvalCount = 1,
            ),
        )
        `when`(bugFixRepository.findByTaskId(taskId)).thenReturn(listOf(bf))

        val result = deliveryQaBugfixService.bugFixesFor(taskId)

        assertEquals(1, result.size)
        assertEquals("ACME-2", result[0].bugKey)
        assertEquals("MONITORING", result[0].status)
        assertEquals(1, result[0].prs.size)
        assertEquals("backend", result[0].prs[0].repo)
        assertFalse(result[0].prs[0].merged)
        assertFalse(result[0].prs[0].closed)
    }

    /** A fix PR somebody closed unmerged reads as closed, not as one still waiting for approvals. */
    @Test
    fun `bugFixesFor says which fix PR was closed`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        bf.prs.add(bugFixPr("https://github.com/Org/backend/pull/55").apply { closed = true })
        `when`(bugFixRepository.findByTaskId(taskId)).thenReturn(listOf(bf))

        val result = deliveryQaBugfixService.bugFixesFor(taskId)

        assertTrue(result[0].prs[0].closed)
        assertFalse(result[0].prs[0].merged)
    }

    @Test
    fun `bugFixesFor exposes the rework count`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        bf.reworkCount = 2
        `when`(bugFixRepository.findByTaskId(taskId)).thenReturn(listOf(bf))
        `when`(bugFixFeedbackRepository.findByBugFixIdOrderByCreatedAtAsc(bf.id!!)).thenReturn(emptyList())

        assertEquals(2, deliveryQaBugfixService.bugFixesFor(taskId)[0].reworkCount)
    }

    @Test
    fun `retryBugFix resets a FAILED fix to PENDING`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.FAILED)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(null)

        val result = deliveryQaBugfixService.retryBugFix(taskId, "ACME-2")

        assertTrue(result)
        assertEquals(BugFixStatus.PENDING, bf.status)
    }

    // ── Idle-watchdog ────────────────────────────────────────────────────────────

    @Test
    fun `checkHungFixes does nothing when the watchdog is disabled`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.PHASE_WATCHDOG_ENABLED, true)).thenReturn(false)

        deliveryQaBugfixService.checkHungFixes()

        verifyNoInteractions(bugFixRepository, agentSessionManager)
    }

    @Test
    fun `checkHungFixes ignores a fix that is not idle past the timeout`() {
        watchdogSettings()
        val bf = runningFix(idleAgoSec = 60)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf))

        deliveryQaBugfixService.checkHungFixes()

        verify(agentSessionManager, never()).abortSession(anyOfType(UUID::class.java))
        assertEquals(BugFixStatus.RUNNING, bf.status)
    }

    @Test
    fun `checkHungFixes restarts a hung fix with no PRs to PENDING`() {
        watchdogSettings()
        val bf = runningFix(idleAgoSec = 1800)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf), emptyList())
        `when`(agentSessionManager.abortSession(bf.sessionKey)).thenReturn(true)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(emptyList())
        drainIsNoop()

        deliveryQaBugfixService.checkHungFixes()

        verify(agentSessionManager).abortSession(bf.sessionKey)
        assertEquals(BugFixStatus.PENDING, bf.status)
        assertEquals(1, bf.watchdogRestarts)
    }

    @Test
    fun `checkHungFixes restarts a hung fix with open PRs to MONITORING`() {
        watchdogSettings()
        val bf = runningFix(idleAgoSec = 1800)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf), emptyList())
        `when`(agentSessionManager.abortSession(bf.sessionKey)).thenReturn(true)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(listOf(bugFixPr("https://github.com/Org/backend/pull/9")))
        drainIsNoop()

        deliveryQaBugfixService.checkHungFixes()

        assertEquals(BugFixStatus.MONITORING, bf.status)
        assertEquals(1, bf.watchdogRestarts)
    }

    @Test
    fun `checkHungFixes marks a fix FAILED after the restart cap`() {
        watchdogSettings(maxRestarts = 3)
        val bf = runningFix(idleAgoSec = 1800, restarts = 3)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf), emptyList())
        `when`(agentSessionManager.abortSession(bf.sessionKey)).thenReturn(true)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        drainIsNoop()

        deliveryQaBugfixService.checkHungFixes()

        assertEquals(BugFixStatus.FAILED, bf.status)
        assertEquals(3, bf.watchdogRestarts)
    }

    @Test
    fun `checkHungFixes recovers an orphaned hung fix with no live session and open PRs to MONITORING`() {
        watchdogSettings()
        val bf = runningFix(idleAgoSec = 1800)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf), emptyList())
        `when`(agentSessionManager.abortSession(bf.sessionKey)).thenReturn(false) // no live session → orphaned
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(bugFixPr("https://github.com/Org/backend/pull/9")))
        drainIsNoop()

        deliveryQaBugfixService.checkHungFixes()

        assertEquals(BugFixStatus.MONITORING, bf.status) // recovered, not left RUNNING forever
        verify(bugFixRepository).save(bf)
    }

    @Test
    fun `checkHungFixes recovers an orphaned hung fix with no live session and no PRs to PENDING`() {
        watchdogSettings()
        val bf = runningFix(idleAgoSec = 1800)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf), emptyList())
        `when`(agentSessionManager.abortSession(bf.sessionKey)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(emptyList())
        drainIsNoop()

        deliveryQaBugfixService.checkHungFixes()

        assertEquals(BugFixStatus.PENDING, bf.status)
        verify(bugFixRepository).save(bf)
    }

    @Test
    fun `retryBugFix resets the watchdog restart counter`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.FAILED)
        setId(bf, UUID.randomUUID())
        bf.watchdogRestarts = 2
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(null)

        deliveryQaBugfixService.retryBugFix(taskId, "ACME-2")

        assertEquals(0, bf.watchdogRestarts)
    }

    // ── Request changes (GitHub) ──────────────────────────────────────────────────

    @Test
    fun `monitor does not merge while a reviewer has requested changes`() {
        val pr =
            bugFixPr("https://github.com/acme-org/backend/pull/55").apply {
                approvalCount = 2
            } // approvals already recorded — not the first-approval edge
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(listOf("carol"))
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))

        deliveryQaBugfixService.monitorFixPrs()

        assertFalse(pr.merged)
        assertTrue(pr.reviewMonitorActive)
    }

    @Test
    fun `review session re-requests change-requesters and records GitHub feedback on success`() {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55")
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(listOf(reviewComment()))
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(listOf("carol"))
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED, true)).thenReturn(true)
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            (inv.arguments[3] as (UUID, Boolean) -> Unit)(pr.bugFixId, true)
            true
        }

        deliveryQaBugfixService.monitorFixPrs()

        verify(gitHubClient).requestReviewers("acme-org", "backend", 55, listOf("carol"))
        verify(bugFixFeedbackRepository).save(anyOfType(DeliveryBugFixFeedback::class.java))
    }

    @Test
    fun `review session records GitHub feedback but does not re-request when auto-rerequest is off`() {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55")
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(listOf(reviewComment()))
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(listOf("carol"))
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED, true)).thenReturn(false)
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            (inv.arguments[3] as (UUID, Boolean) -> Unit)(pr.bugFixId, true)
            true
        }

        deliveryQaBugfixService.monitorFixPrs()

        verify(bugFixFeedbackRepository).save(anyOfType(DeliveryBugFixFeedback::class.java))
        verify(gitHubClient, never()).requestReviewers("acme-org", "backend", 55, listOf("carol"))
    }

    @Test
    fun `the re-review request after a review session runs as the task owner, not the portal`() {
        val owner = "dev@acme.example"
        val ownerService = serviceWith(ownerWithGithubToken(owner, "ghp_owner"))
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55")
        monitorEnabled(autoMerge = true)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(listOf(reviewComment()))
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(listOf("carol"))
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED, true)).thenReturn(true)
        val bf = bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        `when`(taskRepository.findById(bf.taskId))
            .thenReturn(Optional.of(DeliveryTask(issueKey = "ACME-1", phase = DeliveryPhase.TESTING, operatorEmail = owner)))
        // Whose token GitHub was actually offered, read the way GitHubClient reads it.
        val tokenUsed =
            AtomicReference<String?>()
        `when`(
            gitHubClient.requestReviewers(anyString(), anyString(), ArgumentMatchers.anyInt(), ArgumentMatchers.anyList()),
        ).thenAnswer {
            tokenUsed.set(CredentialResolver.overrideOf("GITHUB_TOKEN"))
            null
        }
        // The real AgentSessionManager runs the terminal callback on the session's OWN reader thread, which
        // inherits no thread-local. Calling it inline — as the neighbouring tests do — cannot tell a wrapped
        // write from an unwrapped one, because the launch's own override is still in force on this thread.
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            val onDone = inv.arguments[3] as (UUID, Boolean) -> Unit
            val t = Thread { onDone(pr.bugFixId, true) }
            t.start()
            t.join()
            true
        }

        ownerService.monitorFixPrs()

        verify(gitHubClient).requestReviewers("acme-org", "backend", 55, listOf("carol"))
        assertEquals("ghp_owner", tokenUsed.get())
    }

    // ── Request changes (portal) ──────────────────────────────────────────────────

    @Test
    fun `requestBugFixChanges records human feedback and starts a review session`() {
        val taskId = UUID.randomUUID()
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr =
            DeliveryBugFixPr(
                bugFixId = bf.id!!,
                repo = "backend",
                fixBranch = "ACME-2-AI-fix",
                baseBranch = "ACME-1-AI-x",
                prUrl = "https://github.com/acme-org/backend/pull/55",
                reviewMonitorActive = true,
            )
        setId(pr, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenReturn(true)

        val started = deliveryQaBugfixService.requestBugFixChanges(taskId, "ACME-2", "please rename the variable")

        assertTrue(started)
        verify(bugFixFeedbackRepository).save(anyOfType(DeliveryBugFixFeedback::class.java))
        verify(phaseExecutor).startWithSink(
            anySpec(),
            anyOfType(SessionSink::class.java),
            anyCleanup(),
            anyOnDone(),
        )
    }

    @Test
    fun `requestBugFixChanges throws when the fix is not monitoring`() {
        val taskId = UUID.randomUUID()
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.RUNNING)
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)

        assertThrows(IllegalStateException::class.java) { deliveryQaBugfixService.requestBugFixChanges(taskId, "ACME-2", "x") }
    }

    @Test
    fun `requestBugFixChanges throws when there is no open PR`() {
        val taskId = UUID.randomUUID()
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(emptyList())

        assertThrows(IllegalStateException::class.java) { deliveryQaBugfixService.requestBugFixChanges(taskId, "ACME-2", "x") }
    }

    @Test
    fun `bugFixesFor includes feedback entries`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskId(taskId)).thenReturn(listOf(bf))
        `when`(bugFixFeedbackRepository.findByBugFixIdOrderByCreatedAtAsc(bf.id!!))
            .thenReturn(listOf(DeliveryBugFixFeedback(bf.id!!, BugFixFeedbackSource.HUMAN, "ruslan", "please fix")))

        val result = deliveryQaBugfixService.bugFixesFor(taskId)

        assertEquals(1, result[0].feedback.size)
        assertEquals("HUMAN", result[0].feedback[0].source)
        assertEquals("please fix", result[0].feedback[0].comment)
    }

    // ── Fix report ────────────────────────────────────────────────────────────────

    @Test
    fun `onFixFinished files the fix report and keeps it on the card`() {
        val task = taskWithId("ACME-1", mainPrUrl = "https://github.com/acme-org/backend/pull/10")
        val bf = bugFixWithId(task.id!!, "fix opened: https://github.com/acme-org/backend/pull/55")
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            // first call: existingUrls (none yet); second call: the rows the report is filed for
            .thenReturn(emptyList(), listOf(bugFixPr("https://github.com/acme-org/backend/pull/55")))
        `when`(bugFixReports.file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend")))
            .thenReturn(BugFixReports.Filed("# Fix report — ACME-2 (root cause + fix)", emptyList()))

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix")

        assertEquals("# Fix report — ACME-2 (root cause + fix)", bf.fixReport)
    }

    @Test
    fun `onFixFinished files the report of the current attempt's repositories only`() {
        val task = taskWithId("ACME-1")
        val bf = bugFixWithId(task.id!!, "new: https://github.com/acme-org/backend/pull/77")
        bf.reworkCount = 1
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        val oldRow =
            bugFixPr("https://github.com/acme-org/accounting/pull/55").apply {
                repo = "accounting"
                merged = true
                fixBranch = "ACME-2-AI-fix"
            }
        val newRow = bugFixPr("https://github.com/acme-org/backend/pull/77").apply { fixBranch = "ACME-2-AI-fix-r1" }
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            // first call: existingUrls (the old merged row); second call: both rows — only this attempt's count
            .thenReturn(listOf(oldRow), listOf(oldRow, newRow))
        `when`(bugFixReports.file("ACME-1", "ACME-2", "ACME-2-AI-fix-r1", listOf("backend")))
            .thenReturn(BugFixReports.Filed("# Fix report rework", emptyList()))
        drainIsNoop()

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix-r1")

        assertEquals("# Fix report rework", bf.fixReport)
    }

    /** The report is the fix's explanation, not the fix: a store that refused it is said in the log and nothing more. */
    @Test
    fun `a report that could not be filed is said in the fix's log, and the fix is not failed`() {
        val task = taskWithId("ACME-1")
        val bf = bugFixWithId(task.id!!, "fix opened: https://github.com/acme-org/backend/pull/55")
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(emptyList(), listOf(bugFixPr("https://github.com/acme-org/backend/pull/55")))
        `when`(bugFixReports.file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend")))
            .thenReturn(BugFixReports.Filed("# report", listOf("backend: S3 refused")))
        drainIsNoop()

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix")

        assertEquals(BugFixStatus.MONITORING, bf.status)
        assertEquals("# report", bf.fixReport)
        assertTrue(bf.logOutput!!.contains("⚠ fix report: backend: S3 refused"), bf.logOutput)
    }

    /** In production the fix row is reloaded per write; a save of the copy onFixFinished loaded would undo every write since. */
    @Test
    fun `filing the report keeps the log lines written since the fix was loaded`() {
        val task = taskWithId("ACME-1")
        val bf = bugFixWithId(task.id!!, "fix opened: https://github.com/acme-org/backend/pull/55")
        val row = persisted(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(emptyList(), listOf(bugFixPr("https://github.com/acme-org/backend/pull/55")))
        `when`(bugFixReports.file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend")))
            .thenReturn(BugFixReports.Filed("# report", emptyList()))
        drainIsNoop()

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix")

        assertEquals("# report", row().fixReport)
        assertEquals(BugFixStatus.MONITORING, row().status)
        assertTrue(row().logOutput!!.contains("→ Jira: skipped move of ACME-2 to 'Ready for Review'"), row().logOutput)
    }

    /** The report is the fix's explanation: nothing about it may keep the next bug in the queue from starting. */
    @Test
    fun `a report that cannot be filed at all still lets the queue move on`() {
        val task = taskWithId("ACME-1")
        val bf = bugFixWithId(task.id!!, "fix opened: https://github.com/acme-org/backend/pull/55")
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(emptyList(), listOf(bugFixPr("https://github.com/acme-org/backend/pull/55")))
        `when`(bugFixReports.file("ACME-1", "ACME-2", "ACME-2-AI-fix", listOf("backend"))).thenThrow(IllegalStateException("disk full"))
        drainIsNoop()

        deliveryQaBugfixService.onFixFinished(bf.id!!, success = true, taskBranch = "ACME-1-AI-x", fixBranch = "ACME-2-AI-fix")

        assertEquals(BugFixStatus.MONITORING, bf.status)
        verify(bugFixRepository).findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)
    }

    @Test
    fun `bugFixesFor includes the fix report`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        bf.fixReport = "# Fix report — ACME-2"
        `when`(bugFixRepository.findByTaskId(taskId)).thenReturn(listOf(bf))
        `when`(bugFixFeedbackRepository.findByBugFixIdOrderByCreatedAtAsc(bf.id!!)).thenReturn(emptyList())

        val result = deliveryQaBugfixService.bugFixesFor(taskId)

        assertEquals("# Fix report — ACME-2", result[0].fixReport)
    }

    @Test
    fun `bugFixesFor exposes updatedAt for hung-detection UI`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.RUNNING)
        setId(bf, UUID.randomUUID())
        val updated = Instant.parse("2026-07-14T10:05:00Z")
        bf.updatedAt = updated
        `when`(bugFixRepository.findByTaskId(taskId)).thenReturn(listOf(bf))
        `when`(bugFixFeedbackRepository.findByBugFixIdOrderByCreatedAtAsc(bf.id!!)).thenReturn(emptyList())

        val result = deliveryQaBugfixService.bugFixesFor(taskId)

        assertEquals(updated, result[0].updatedAt)
    }

    // ── Rework (re-queue after MERGED) ───────────────────────────────────────────

    @Test
    fun `reworkBugFix requeues a MERGED fix and bumps the rework counter`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        bf.mergedAt = Instant.parse("2026-07-13T10:00:00Z")
        bf.watchdogRestarts = 2
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        drainIsNoop()

        val result = deliveryQaBugfixService.reworkBugFix(taskId, "ACME-2", comment = null)

        assertTrue(result)
        assertEquals(BugFixStatus.PENDING, bf.status)
        assertEquals(1, bf.reworkCount)
        assertEquals(0, bf.watchdogRestarts)
        assertEquals(null, bf.mergedAt)
        assertTrue((bf.logOutput ?: "").contains("QA rework #1"))
        verify(bugFixFeedbackRepository, never()).save(anyOfType(DeliveryBugFixFeedback::class.java))
        verify(bugFixRepository).findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING) // processNext was poked
    }

    @Test
    fun `reworkBugFix with a comment records HUMAN feedback`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        drainIsNoop()

        deliveryQaBugfixService.reworkBugFix(taskId, "ACME-2", comment = "still broken on Safari")

        val captor = ArgumentCaptor.forClass(DeliveryBugFixFeedback::class.java)
        verify(bugFixFeedbackRepository).save(captor.capture())
        assertEquals(BugFixFeedbackSource.HUMAN, captor.value.source)
        assertEquals("still broken on Safari", captor.value.comment)
    }

    @Test
    fun `reworkBugFix rejects a fix that is not MERGED`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MONITORING)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)

        assertThrows(IllegalStateException::class.java) { deliveryQaBugfixService.reworkBugFix(taskId, "ACME-2", comment = null) }
    }

    @Test
    fun `reworkBugFix returns false for an unknown bug`() {
        val taskId = UUID.randomUUID()
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-9")).thenReturn(null)

        assertFalse(deliveryQaBugfixService.reworkBugFix(taskId, "ACME-9", comment = null))
    }

    @Test
    fun `recover orphaned RUNNING rework with only merged PRs goes back to PENDING`() {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.RUNNING)
        bf.reworkCount = 1
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf))
        `when`(agentSessionManager.isSessionActive(bf.sessionKey)).thenReturn(false)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(listOf(bugFixPr("https://github.com/Org/backend/pull/9").apply { merged = true }))
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(null)

        deliveryQaBugfixService.processNext()

        assertEquals(BugFixStatus.PENDING, bf.status) // merged-only PRs = no open PR to monitor — re-run instead
    }

    @Test
    fun `checkHungFixes recovers a hung rework with only merged PRs to PENDING`() {
        watchdogSettings()
        val bf = runningFix(idleAgoSec = 1800)
        bf.reworkCount = 1
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(listOf(bf), emptyList())
        `when`(agentSessionManager.abortSession(bf.sessionKey)).thenReturn(true)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!))
            .thenReturn(listOf(bugFixPr("https://github.com/Org/backend/pull/9").apply { merged = true }))
        drainIsNoop()

        deliveryQaBugfixService.checkHungFixes()

        assertEquals(BugFixStatus.PENDING, bf.status)
    }

    @Test
    fun `startFix prepares detached worktrees for every repo and runs in the first`() {
        val task = taskWithId("ACME-1")
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "accounting", branch = "ACME-1-AI-x"))
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenReturn(emptyList())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(workspaceManager.prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java)))
            .thenAnswer { ".worktrees/${it.arguments[1]}/${it.arguments[0]}" }
        var capturedSink: SessionSink? = null
        var capturedPrompt: String? = null
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenAnswer { inv ->
            capturedSink = inv.arguments[1] as SessionSink
            capturedPrompt = (inv.arguments[0] as ExecutionSpec).prompt
            false
        }

        deliveryQaBugfixService.processNext()

        verify(workspaceManager).prepare("backend", "ACME-2-AI-fix", WorkspaceSpec.DetachedAt("ACME-1-AI-x"))
        verify(workspaceManager).prepare("accounting", "ACME-2-AI-fix", WorkspaceSpec.DetachedAt("ACME-1-AI-x"))
        assertEquals(".worktrees/ACME-2-AI-fix/backend", capturedSink!!.workingDir)
        assertTrue(capturedPrompt!!.contains("ALREADY on the correct base"), "prompt must use the pre-prepared steps")
        // !started keeps the group: the retry reuses the warm worktrees; the janitor/merge release it.
        verify(workspaceManager, never()).releaseGroup(anyString())
        // The report rides the branch (setUp): every repository's clone is told so, and the prompt asks for the commit.
        verify(bugFixReports).prepare("ACME-2", listOf("backend", "accounting"), true)
        assertTrue(capturedPrompt!!.contains("and the fix report)"), "the committed-report wording, in:\n$capturedPrompt")
    }

    @Test
    fun `a fix of a bug in a task whose phases read the snapshot is pointed at it and may read there`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenReturn(emptyList())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        var spec: ExecutionSpec? = null
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone())).thenAnswer {
            spec = it.arguments[0] as ExecutionSpec
            false
        }
        val snapshot =
            PhaseSnapshot(
                4,
                SnapshotStatus.PARTIAL,
                Path
                    .of("/opt/repos/.sources/ACME-1/snap-4"),
                Instant.parse("2026-10-18T09:00:00Z"),
                null,
            )
        val reading =
            mock(SnapshotReadingService::class.java) { call ->
                if (call.method.name == "toRead") snapshot else null
            }

        serviceWith(noPersonalTokens(), reading).processNext()

        assertEquals(listOf("/opt/repos/.sources/ACME-1/snap-4"), spec!!.readDirs)
        assertTrue(
            spec!!.prompt.contains("TASK SOURCES — everything the portal collected about ACME-1, the task this work belongs to, in snapshot 4"),
        )
    }

    @Test
    fun `startFix with the branch off the storage targets keeps the report out of the commit`() {
        val task = taskWithId("ACME-1")
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "accounting", branch = "ACME-1-AI-x"))
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(bugFixReports.committedToBranch()).thenReturn(false)
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenReturn(emptyList())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        var capturedPrompt: String? = null
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone()))
            .thenAnswer { inv ->
                capturedPrompt = (inv.arguments[0] as ExecutionSpec).prompt
                false
            }

        deliveryQaBugfixService.processNext()

        verify(bugFixReports).prepare("ACME-2", listOf("backend", "accounting"), false)
        assertTrue(capturedPrompt!!.contains("Do NOT commit the fix report"), "the not-committed wording, in:\n$capturedPrompt")
        assertFalse(capturedPrompt!!.contains("and the fix report)"), "no commit of the report may be asked for, in:\n$capturedPrompt")
    }

    @Test
    fun `startFix uses a -rN branch suffix on rework attempts`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        bf.reworkCount = 1
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenReturn(emptyList())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        var capturedPrompt: String? = null
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenAnswer { inv ->
            capturedPrompt = (inv.arguments[0] as ExecutionSpec).prompt
            false
        }

        deliveryQaBugfixService.processNext()

        assertNotNull(capturedPrompt, "startSessionWithSink must have been called")
        assertTrue(capturedPrompt!!.contains("ACME-2-AI-fix-r1"), "fix branch must carry the -r1 suffix")
    }

    @Test
    fun `startFix passes rework context and newCommentsSince on a rework attempt`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        bf.reworkCount = 1
        bf.fixReport = "# Fix report — ACME-2\nold root cause"
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenReturn(emptyList())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        val mergedPr = bugFixPr("https://github.com/o/r/pull/1260").apply { merged = true }
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(mergedPr))
        `when`(bugFixFeedbackRepository.findByBugFixIdOrderByCreatedAtAsc(bf.id!!)).thenReturn(emptyList())
        var capturedPrompt: String? = null
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenAnswer { inv ->
            capturedPrompt = (inv.arguments[0] as ExecutionSpec).prompt
            false
        }

        deliveryQaBugfixService.processNext()

        assertNotNull(capturedPrompt, "startSessionWithSink must have been called")
        assertTrue(capturedPrompt!!.contains("REWORK ATTEMPT #1"), "prompt must carry rework preamble")
        assertTrue(capturedPrompt!!.contains("https://github.com/o/r/pull/1260"), "prompt must carry the merged PR URL")
        assertTrue(capturedPrompt!!.contains("old root cause"), "prompt must carry the previous fix report")
    }

    /**
     * A start takes Jira, screenshots and worktrees — minutes, while the fix's log fills and its pull requests are watched.
     * What the start writes goes onto the fix's row as it is then, never the copy the queue handed over before all that.
     */
    @Test
    fun `startFix writes the fix as its row is now, never the copy the queue loaded`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        val row = copyOf(bf)
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(row))
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenReturn(emptyList())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone())).thenReturn(true)

        deliveryQaBugfixService.processNext()

        assertEquals(BugFixStatus.RUNNING, row.status)
        assertEquals("Bug ACME-2", row.bugSummary)
        assertNotNull(row.startedAt, "the first run stamps when the fix started")
        verify(bugFixRepository, never()).save(bf)
    }

    @Test
    fun `startFix proceeds when loading Jira comments fails`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenThrow(RuntimeException("jira down"))
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")

        deliveryQaBugfixService.processNext()

        verify(phaseExecutor).startWithSink(
            anySpec(),
            anyOfType(SessionSink::class.java),
            anyCleanup(),
            anyOnDone(),
        )
    }

    @Test
    fun `startFix registers a cleanup hook that deletes the scratch dir`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenReturn(emptyList())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        val scratch =
            deliveryQaBugfixService.scratchDirFor(bf).apply {
                mkdirs()
                File(this, "s.png").writeBytes(byteArrayOf(1))
            }
        var capturedCleanup: ((SessionOutcome) -> Unit)? = null
        `when`(
            phaseExecutor.startWithSink(
                anySpec(),
                anyOfType(SessionSink::class.java),
                anyCleanup(),
                anyOnDone(),
            ),
        ).thenAnswer { inv ->
            @Suppress("UNCHECKED_CAST")
            capturedCleanup = inv.arguments[2] as ((SessionOutcome) -> Unit)?
            false
        }

        deliveryQaBugfixService.processNext()

        assertNotNull(capturedCleanup)
        capturedCleanup!!.invoke(SessionOutcome.SUCCESS)
        assertFalse(scratch.exists())
    }

    // ── Screenshot download ───────────────────────────────────────────────────

    @Test
    fun `downloadScreenshots writes image attachments into the per-attempt scratch dir`() {
        val bf = DeliveryBugFix(taskId = UUID.randomUUID(), bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        bf.reworkCount = 1
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(
            listOf(
                JiraAttachment("shot.png", "image/png", 4, "https://x/att/1"),
            ),
        )
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(byteArrayOf(1, 2, 3, 4))

        val paths = deliveryQaBugfixService.downloadScreenshots(bf)

        assertEquals(1, paths.size)
        val f = File(paths[0])
        assertTrue(f.exists())
        assertTrue(f.name.startsWith("0-"))
        assertTrue(f.absolutePath.contains(".bugfix-scratch/ACME-2-r1"))
        assertEquals(4, f.length().toInt())
    }

    @Test
    fun `downloadScreenshots skips empty downloads instead of writing zero-byte files`() {
        val bf = DeliveryBugFix(taskId = UUID.randomUUID(), bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(
            listOf(
                JiraAttachment("shot.png", "image/png", 4, "https://x/att/1"),
            ),
        )
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(ByteArray(0))

        val paths = deliveryQaBugfixService.downloadScreenshots(bf)

        assertTrue(paths.isEmpty())
        val scratchDir = deliveryQaBugfixService.scratchDirFor(bf)
        assertTrue(!scratchDir.exists() || scratchDir.listFiles()?.isEmpty() == true)
    }

    @Test
    fun `downloadScreenshots keeps both files when attachments share a filename`() {
        val bf = DeliveryBugFix(taskId = UUID.randomUUID(), bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(
            listOf(
                JiraAttachment("shot.png", "image/png", 3, "https://x/att/1"),
                JiraAttachment("shot.png", "image/png", 4, "https://x/att/2"),
            ),
        )
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(byteArrayOf(1, 2, 3))
        `when`(jiraClient.downloadAttachment("https://x/att/2")).thenReturn(byteArrayOf(4, 5, 6, 7))

        val paths = deliveryQaBugfixService.downloadScreenshots(bf)

        assertEquals(2, paths.size)
        val names = paths.map { File(it).name }
        assertTrue(names.contains("0-shot.png"))
        assertTrue(names.contains("1-shot.png"))
        paths.forEach { assertTrue(File(it).exists()) }
    }

    @Test
    fun `downloadScreenshots strips path components from hostile filenames`() {
        val bf = DeliveryBugFix(taskId = UUID.randomUUID(), bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(
            listOf(
                JiraAttachment("../../evil.png", "image/png", 3, "https://x/att/1"),
            ),
        )
        `when`(jiraClient.downloadAttachment("https://x/att/1")).thenReturn(byteArrayOf(1, 2, 3))

        val paths = deliveryQaBugfixService.downloadScreenshots(bf)

        assertEquals(1, paths.size)
        val f = File(paths[0])
        assertTrue(f.exists())
        assertTrue(f.absolutePath.startsWith(deliveryQaBugfixService.scratchDirFor(bf).absolutePath))
    }

    @Test
    fun `downloadScreenshots returns empty and does not throw when Jira fails`() {
        val bf = DeliveryBugFix(taskId = UUID.randomUUID(), bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenThrow(RuntimeException("jira down"))

        assertEquals(emptyList<String>(), deliveryQaBugfixService.downloadScreenshots(bf))
    }

    @Test
    fun `requestBugFixChanges on a MERGED fix routes to rework instead of failing`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        drainIsNoop()

        val result = deliveryQaBugfixService.requestBugFixChanges(taskId, "ACME-2", "re-read the ticket, still broken")

        assertTrue(result)
        assertEquals(BugFixStatus.PENDING, bf.status)
        assertEquals(1, bf.reworkCount)
        verify(bugFixFeedbackRepository).save(anyOfType(DeliveryBugFixFeedback::class.java))
    }

    @Test
    fun `startFix deletes the scratch dir when the session cannot start`() {
        val task = taskWithId("ACME-1")
        val bf = DeliveryBugFix(taskId = task.id!!, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.PENDING)
        setId(bf, UUID.randomUUID())
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findByStatus(BugFixStatus.RUNNING)).thenReturn(emptyList())
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(bf)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(jiraClient.getIssue("ACME-2")).thenReturn(jiraIssue("ACME-2", "Open"))
        `when`(jiraClient.getComments("ACME-2", 10)).thenReturn(emptyList())
        `when`(jiraClient.getImageAttachments("ACME-2")).thenReturn(emptyList())
        `when`(deliveryService.branchName("ACME-2", "Bug ACME-2")).thenReturn("ACME-2-AI-fix")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REVIEWERS_FRONTEND, "")).thenReturn("")
        val scratch =
            deliveryQaBugfixService.scratchDirFor(bf).apply {
                mkdirs()
                File(this, "s.png").writeBytes(byteArrayOf(1))
            }
        // default mock startSessionWithSink returns false -> !started branch

        deliveryQaBugfixService.processNext()

        assertEquals(BugFixStatus.PENDING, bf.status)
        assertFalse(scratch.exists())
    }

    @Test
    fun `retryBugFix on a MERGED fix delegates to rework (counter bumped)`() {
        val taskId = UUID.randomUUID()
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.MERGED)
        setId(bf, UUID.randomUUID())
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        drainIsNoop()

        val result = deliveryQaBugfixService.retryBugFix(taskId, "ACME-2")

        assertTrue(result)
        assertEquals(BugFixStatus.PENDING, bf.status)
        assertEquals(1, bf.reworkCount) // went through reworkBugFix, not the plain retry path
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────

    // ── Review-attempt budget ────────────────────────────────────────────────────
    // The starvation this fixes: reviewCommentsHandled advances ONLY inside a successful session, so a
    // session that cannot start leaves the comment branch's guard true and it wins every tick — an
    // approved, green pull request could sit open forever with nothing saying why.

    /** A monitored PR with [attempts] burned, one pending human comment, and [ci] on its branch. */
    private fun starvingPr(
        attempts: Int,
        ci: CiState = CiState.SUCCESS,
        approvals: Int = 2,
        changeRequesters: List<String> = emptyList(),
        sessionRunning: Boolean = false,
    ): DeliveryBugFixPr {
        val pr = bugFixPr("https://github.com/acme-org/backend/pull/55").apply { reviewAttempts = attempts }
        monitorEnabled(autoMerge = true)
        // Only the red-CI case reaches this; keep it out of the strict-stub accounting for the rest.
        Mockito
            .lenient()
            .`when`(deliverySettingsResolver.prFixCiEnabled())
            .thenReturn(false)
        `when`(bugFixPrRepository.findByReviewMonitorActiveTrue()).thenReturn(listOf(pr))
        `when`(bugFixPrRepository.findByBugFixId(pr.bugFixId)).thenReturn(listOf(pr))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-2-AI-fix")).thenReturn(ci)
        // People, not bots: these cases predate the bot list and are about the count, not about who gave it.
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 55))
            .thenReturn(List(approvals) { "reviewer-$it" })
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(listOf(reviewComment()))
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 55)).thenReturn(changeRequesters)
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(sessionRunning)
        `when`(bugFixRepository.findById(pr.bugFixId)).thenReturn(Optional.of(bugFixWithIdStatus(pr.bugFixId, BugFixStatus.MONITORING)))
        return pr
    }

    private fun sessionRefusesToStart() {
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone()))
            .thenReturn(false)
    }

    @Test
    fun `a review session that never starts burns an attempt instead of repeating forever`() {
        val pr = starvingPr(attempts = 0)
        sessionRefusesToStart()

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(1, pr.reviewAttempts)
        assertFalse(pr.merged)
    }

    /**
     * A review session the launch gate refused at its start — closed since the pass asked, the project
     * archived meanwhile — burns no attempt, and the bug's log says why.
     */
    @Test
    fun `a review session the launch gate refuses at its start burns no attempt, and the bug's log says why`() {
        val pr = starvingPr(attempts = 0)
        sessionRefusesToStart()
        `when`(
            agentSessionManager.launchRefusal(anyOfType(UUID::class.java), ArgumentMatchers.eq("BugFix") ?: "BugFix", ArgumentMatchers.eq(false)),
        ).thenReturn(null, "Web is archived: none of its work runs on this server")

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(0, pr.reviewAttempts)
        val log =
            bugFixRepository
                .findById(pr.bugFixId)
                .get()
                .logOutput
                .orEmpty()
        assertTrue(log.contains("review of backend comments not started — Web is archived: none of its work runs on this server"), log)
    }

    @Test
    fun `with the budget spent, an approved and green PR merges and says what went unaddressed`() {
        val pr = starvingPr(attempts = 3)
        val fix = bugFixRepository.findById(pr.bugFixId).get()
        `when`(taskRepository.findById(fix.taskId)).thenReturn(Optional.of(taskWithId("ACME-1")))

        deliveryQaBugfixService.monitorFixPrs()

        assertTrue(pr.merged, "an approved, green pull request must not starve behind a comment nobody can address")
        verify(gitHubClient).mergePr(
            "acme-org",
            "backend",
            55,
            MergeMethod.SQUASH,
            "Auto-merge AI bug fix ACME-2-AI-fix (1 review comment(s) unaddressed)",
        )
        // Merging past comments is a decision — it is stated on the bug, not only in the merge title.
        verify(jiraClient).addMultilineCommentWithMentions(anyString(), ArgumentMatchers.contains("could not be addressed"), anyList())
    }

    /** Ruslan's hard rule: a spent budget never buys a merge past red CI. */
    @Test
    fun `red CI blocks the merge however many attempts were burned`() {
        val pr = starvingPr(attempts = 3, ci = CiState.FAILURE)

        deliveryQaBugfixService.monitorFixPrs()

        assertFalse(pr.merged)
        verify(gitHubClient, never()).mergePr(anyString(), anyString(), ArgumentMatchers.anyInt(), anyOfType(MergeMethod::class.java), anyString())
    }

    /** Nor past CI that has not finished — "not green" is not the same as "green". */
    @Test
    fun `pending CI blocks the merge however many attempts were burned`() {
        val pr = starvingPr(attempts = 3, ci = CiState.PENDING)

        deliveryQaBugfixService.monitorFixPrs()

        assertFalse(pr.merged)
    }

    /** Nor past a reviewer who asked for changes. */
    @Test
    fun `a change requester blocks the merge however many attempts were burned`() {
        val pr = starvingPr(attempts = 3, changeRequesters = listOf("alice"))

        deliveryQaBugfixService.monitorFixPrs()

        assertFalse(pr.merged)
    }

    @Test
    fun `a busy agent slot is not a failed attempt`() {
        val pr = starvingPr(attempts = 1, sessionRunning = true)

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(1, pr.reviewAttempts, "the queue being busy says nothing about this pull request")
        assertFalse(pr.merged, "comments still come first while the budget holds")
    }

    @Test
    fun `a successful review session clears the budget`() {
        val pr = starvingPr(attempts = 2)
        // The session answered rev's summary — in the conversation, as the portal, after it: there on the read after it.
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(
            listOf(reviewComment()),
            listOf(reviewComment(), GitHubReviewComment(500L, "CruiseDeveloper", "@rev Answer: fixed ${PortalReplies.MARKER}", null, "2026-01-02")),
        )
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone()))
            .thenAnswer { inv ->
                @Suppress("UNCHECKED_CAST")
                (inv.arguments[3] as (UUID, Boolean) -> Unit).invoke(pr.bugFixId, true)
                true
            }

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(0, pr.reviewAttempts)
        assertEquals(1, pr.reviewCommentsHandled, "the comments were answered, so they stop pending")
        assertNull(pr.reviewOwedCommentIds, "the answer in the conversation is read with the comments")
    }

    // ── A person's comment counts as answered once the portal answered it (ACME-18510) ──────────
    // starvingPr's comment is a review summary by "rev": answered only by a conversation comment @-mentioning rev.

    private fun sessionEndsCleanly(
        pr: DeliveryBugFixPr,
        onStart: (ExecutionSpec) -> Unit = {},
    ) {
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone()))
            .thenAnswer { inv ->
                onStart(inv.arguments[0] as ExecutionSpec)
                @Suppress("UNCHECKED_CAST")
                (inv.arguments[3] as (UUID, Boolean) -> Unit).invoke(pr.bugFixId, true)
                true
            }
    }

    /** The budget is for sessions that fail; one that ends and leaves a person unanswered makes the comment owed. */
    @Test
    fun `a fix session that leaves a person unanswered owes the comment, and its budget starts fresh`() {
        val pr = starvingPr(attempts = 2)
        sessionEndsCleanly(pr)

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals("1", pr.reviewOwedCommentIds)
        assertEquals(0, pr.reviewAttempts)
        assertEquals(1, pr.reviewCommentsHandled)
        verify(gitHubClient, never()).commentOnPullRequest(
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyInt(),
            ArgumentMatchers.anyString(),
        )
    }

    /**
     * A session runs for minutes, and the monitor goes on recording what happens to its pull request meanwhile. What the
     * session's end writes is its own outcome, onto the row as it is then — never the copy the pass that started it loaded,
     * which would take back whatever was recorded since: here, a merge.
     */
    @Test
    fun `a review session's end writes its outcome onto the pull request as it is now`() {
        val pr = starvingPr(attempts = 2)
        val row = rowOf(pr)
        `when`(bugFixPrRepository.findById(pr.id!!)).thenReturn(Optional.of(row))
        `when`(phaseExecutor.startWithSink(anySpec(), anyOfType(SessionSink::class.java), anyCleanup(), anyOnDone()))
            .thenAnswer { inv ->
                // While the session runs, a person merges the pull request, and a pass of the monitor records it.
                row.merged = true
                row.reviewMonitorActive = false
                @Suppress("UNCHECKED_CAST")
                (inv.arguments[3] as (UUID, Boolean) -> Unit).invoke(pr.bugFixId, true)
                true
            }

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals(1, row.reviewCommentsHandled, "the comments were answered")
        assertEquals(0, row.reviewAttempts, "a session that ran to its end starts the budget fresh")
        assertTrue(row.merged, "the merge recorded meanwhile stands")
        assertFalse(row.reviewMonitorActive)
        verify(bugFixPrRepository, never()).save(pr)
    }

    /** After the give-up the pull request still answers: its budget was not spent on the comment nobody answered. */
    @Test
    fun `the second session that leaves a person unanswered tells them on the pull request`() {
        val pr =
            starvingPr(attempts = 0).apply {
                reviewCommentsHandled = 1
                reviewOwedCommentIds = "1"
            }
        sessionEndsCleanly(pr)

        deliveryQaBugfixService.monitorFixPrs()

        verify(gitHubClient).commentOnPullRequest(
            "acme-org",
            "backend",
            55,
            PortalReplies.givingUp("rev", "https://github.com/acme-org/backend/pull/55#pullrequestreview-1"),
        )
        assertEquals(null, pr.reviewOwedCommentIds)
        assertEquals(0, pr.reviewAttempts)
    }

    @Test
    fun `an owed comment is pending and goes into the fix prompt`() {
        val pr =
            starvingPr(attempts = 1).apply {
                reviewCommentsHandled = 1
                reviewOwedCommentIds = "1"
            }
        var prompt = ""
        sessionEndsCleanly(pr) { prompt = it.prompt }

        deliveryQaBugfixService.monitorFixPrs()

        assertTrue(prompt.contains("STILL UNANSWERED"), prompt)
        assertTrue(prompt.contains("id=1"), prompt)
    }

    @Test
    fun `out of attempts with a person still owed, the pull request is told once and the fix may merge`() {
        val pr =
            starvingPr(attempts = 3).apply {
                reviewCommentsHandled = 1
                reviewOwedCommentIds = "1"
            }

        deliveryQaBugfixService.monitorFixPrs()

        verify(gitHubClient, times(1)).commentOnPullRequest(
            "acme-org",
            "backend",
            55,
            PortalReplies.givingUp("rev", "https://github.com/acme-org/backend/pull/55#pullrequestreview-1"),
        )
        assertEquals(null, pr.reviewOwedCommentIds)
        assertTrue(pr.merged)
    }

    /** A session started from the portal's Request Changes is handed no comments: what is owed has to survive it. */
    @Test
    fun `a Request Changes session keeps what is owed`() {
        val taskId = UUID.randomUUID()
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.MONITORING)
        val pr =
            DeliveryBugFixPr(
                bugFixId = bf.id!!,
                repo = "backend",
                fixBranch = "ACME-2-AI-fix",
                baseBranch = "ACME-1-AI-x",
                prUrl = "https://github.com/acme-org/backend/pull/55",
                reviewMonitorActive = true,
                reviewCommentsHandled = 1,
                reviewOwedCommentIds = "1",
            )
        setId(pr, UUID.randomUUID())
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(bugFixRepository.findByTaskIdAndBugKey(taskId, "ACME-2")).thenReturn(bf)
        `when`(bugFixPrRepository.findByBugFixId(bf.id!!)).thenReturn(listOf(pr))
        `when`(bugFixRepository.findById(bf.id!!)).thenReturn(Optional.of(bf))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(listOf(reviewComment()))
        sessionEndsCleanly(pr)

        deliveryQaBugfixService.requestBugFixChanges(taskId, "ACME-2", "please rename the variable")

        assertEquals("1", pr.reviewOwedCommentIds)
    }

    // ── A fix PR's comments are known by id: a deletion shifts nothing, and one watched before the ids takes its count's
    // word once ──────────────────────────────────────────────────────────────────

    /** The GitHub feedback the one session of the pass recorded: the comments it was handed, one "author: body" each. */
    private fun recordedFeedback(): String {
        val saved = ArgumentCaptor.forClass(DeliveryBugFixFeedback::class.java)
        verify(bugFixFeedbackRepository).save(saved.capture())
        return saved.value.comment
    }

    @Test
    fun `on a fix PR, a comment posted after an older one was deleted gets a session instead of a merge past it`() {
        val pr =
            starvingPr(attempts = 0).apply {
                reviewCommentsHandled = 2
                reviewHandledCommentIds = "1,2"
            }
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(
            listOf(
                GitHubReviewComment(2L, "rev", "please fix", null, "2026-01-02"),
                GitHubReviewComment(3L, "rev", "and the test", null, "2026-01-03"),
            ),
        )
        sessionEndsCleanly(pr)

        deliveryQaBugfixService.monitorFixPrs()

        assertFalse(pr.merged, "an approved, green fix PR still waits for its new comment")
        assertEquals("rev: and the test", recordedFeedback())
        assertEquals("1,2,3", pr.reviewHandledCommentIds)
        assertEquals(2, pr.reviewCommentsHandled, "the count is still written")
    }

    /** A review submitted late carries a comment written before the last one handled: it sorts among the handled ones. */
    @Test
    fun `on a fix PR, comments already handled are not handed out again when an older one comes in late`() {
        val pr =
            starvingPr(attempts = 0).apply {
                reviewCommentsHandled = 2
                reviewHandledCommentIds = "1,3"
            }
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55)).thenReturn(
            listOf(
                reviewComment(),
                GitHubReviewComment(5L, "rev", "this name is wrong too", null, "2026-01-02"),
                GitHubReviewComment(3L, "rev", "and the test", null, "2026-01-03"),
            ),
        )
        sessionEndsCleanly(pr)

        deliveryQaBugfixService.monitorFixPrs()

        assertEquals("rev: this name is wrong too", recordedFeedback())
    }

    @Test
    fun `a fix PR watched before the ids takes its count's word once, and a deletion after it skips nothing`() {
        val pr = starvingPr(attempts = 0, approvals = 0).apply { reviewCommentsHandled = 1 }
        // The row is the pass's copy here: the seed lands where the next pass reads it.
        `when`(bugFixPrRepository.findById(pr.id!!)).thenReturn(Optional.of(pr))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 55))
            .thenReturn(listOf(reviewComment()), listOf(GitHubReviewComment(2L, "rev", "and the test", null, "2026-01-02")))
        var sessions = 0
        sessionEndsCleanly(pr) { sessions++ }

        deliveryQaBugfixService.monitorFixPrs()
        val seeded = pr.reviewHandledCommentIds
        deliveryQaBugfixService.monitorFixPrs()

        assertEquals("1", seeded, "the one the count counted, kept by the first read")
        assertEquals(1, sessions, "none for the comment the count counted, one for the comment posted after it was deleted")
        assertEquals("rev: and the test", recordedFeedback())
        assertEquals("1,2", pr.reviewHandledCommentIds)
    }

    private fun monitorEnabled(autoMerge: Boolean) {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_ENABLED, false)).thenReturn(true)
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_AUTO_MERGE, true)).thenReturn(autoMerge)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(2)
        // Lenient: the org is read per pull request, and a pass may have none to read.
        Mockito
            .lenient()
            .`when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, ""))
            .thenReturn("acme-org")
    }

    private fun bugFixPr(prUrl: String): DeliveryBugFixPr {
        val pr =
            DeliveryBugFixPr(
                bugFixId = UUID.randomUUID(),
                repo = "backend",
                fixBranch = "ACME-2-AI-fix",
                baseBranch = "ACME-1-AI-x",
                prUrl = prUrl,
                reviewMonitorActive = true,
            )
        setId(pr, UUID.randomUUID())
        return pr
    }

    /** Fix PR #[number] of [bugFixId] in [repo], monitored; [merged] ones are settled history. */
    private fun fixPr(
        bugFixId: UUID,
        repo: String,
        number: Int,
        merged: Boolean = false,
    ): DeliveryBugFixPr =
        DeliveryBugFixPr(
            bugFixId = bugFixId,
            repo = repo,
            fixBranch = "ACME-2-AI-fix",
            baseBranch = "ACME-1-AI-x",
            prUrl = "https://github.com/acme-org/$repo/pull/$number",
            reviewMonitorActive = !merged,
            merged = merged,
        ).also { setId(it, UUID.randomUUID()) }

    /** What GitHub answers for pull request [number]: open, unless it was [merged] or [closed]. */
    private fun ghPr(
        number: Int,
        merged: Boolean = false,
        closed: Boolean = false,
        base: String = "ACME-1-AI-x",
        mergedAt: String? = null,
    ) = GitHubPr(
        number = number,
        title = "fix",
        state = if (merged || closed) "closed" else "open",
        headRef = "ACME-2-AI-fix",
        baseRef = base,
        user = "CruiseDeveloper",
        assignees = emptyList(),
        merged = merged,
        mergedAt = mergedAt,
    )

    /** The statuses the end-of-pass sweep checks: fixes waiting on their pull requests. */
    private val waitingOnPrs = listOf(BugFixStatus.MONITORING, BugFixStatus.FAILED)

    /** Jira transitions on, with the default bug status map — fixMerged is QUEUED FOR TEST. */
    private fun jiraMovesBugs() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
    }

    private fun bugFixWithIdStatus(
        id: UUID,
        status: BugFixStatus,
    ): DeliveryBugFix {
        val bf = DeliveryBugFix(taskId = UUID.randomUUID(), bugKey = "ACME-2", bugSummary = "x", status = status)
        setId(bf, id)
        return bf
    }

    private fun watchdogSettings(maxRestarts: Int = 3) {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.PHASE_WATCHDOG_ENABLED, true)).thenReturn(true)
        `when`(deliverySettingsResolver.getLong(DeliverySettingKeys.PHASE_IDLE_TIMEOUT_MS, 1_200_000L)).thenReturn(1_200_000L)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.PHASE_WATCHDOG_MAX_RESTARTS, 3)).thenReturn(maxRestarts)
    }

    /** A RUNNING fix whose last output (updatedAt) was [idleAgoSec] seconds ago. */
    private fun runningFix(
        idleAgoSec: Long,
        restarts: Int = 0,
    ): DeliveryBugFix {
        val bf = bugFixWithIdStatus(UUID.randomUUID(), BugFixStatus.RUNNING)
        bf.updatedAt = Instant.now().minusSeconds(idleAgoSec)
        bf.watchdogRestarts = restarts
        return bf
    }

    private fun reviewComment() = GitHubReviewComment(1L, "rev", "please fix", null, "2026-01-01")

    private fun enable() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.QA_BUGFIX_ENABLED, false)).thenReturn(true)
    }

    /** Makes the post-scan processNext() a no-op (nothing pending, nothing running). */
    private fun drainIsNoop() {
        `when`(bugFixRepository.existsByStatus(BugFixStatus.RUNNING)).thenReturn(false)
        `when`(bugFixRepository.findFirstByStatusOrderByUpdatedAtAsc(BugFixStatus.PENDING)).thenReturn(null)
    }

    private fun bug(
        key: String,
        status: String = "Open",
    ) = TaskBugResponse(key, "summary of $key", status, "Bug", null, "steps for $key")

    private fun jiraIssue(
        key: String,
        status: String,
    ) = JiraIssue(
        key = key,
        summary = "Bug $key",
        status = status,
        issueType = "Bug",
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
        affectedProjects = emptyList(),
        customFields = emptyMap(),
        testServer = null,
        description = "steps",
    )

    private fun taskWithId(
        issueKey: String,
        repo: String = "backend",
        branch: String = "ACME-1-AI-x",
        mainPrUrl: String? = null,
        tracker: TaskTracker = TaskTracker.JIRA,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = issueKey, phase = DeliveryPhase.TESTING, tracker = tracker)
        setId(task, UUID.randomUUID())
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = repo, branch = branch, prUrl = mainPrUrl))
        return task
    }

    private fun bugFixWithId(
        taskId: UUID,
        logOutput: String?,
    ): DeliveryBugFix {
        val bf = DeliveryBugFix(taskId = taskId, bugKey = "ACME-2", bugSummary = "x", status = BugFixStatus.RUNNING)
        setId(bf, UUID.randomUUID())
        bf.logOutput = logOutput
        return bf
    }

    /**
     * [bf]'s row as the database keeps it: every findById hands out a fresh copy, every save writes one back and every log
     * line is added to the row itself, so a save of a copy loaded before another write takes that write back out — as it
     * does in production. Returns the row.
     */
    private fun persisted(bf: DeliveryBugFix): () -> DeliveryBugFix {
        var row = copyOf(bf)
        `when`(bugFixRepository.findById(bf.id!!)).thenAnswer { Optional.of(copyOf(row)) }
        `when`(bugFixRepository.save(anyOfType(DeliveryBugFix::class.java))).thenAnswer { inv ->
            row = copyOf(inv.arguments[0] as DeliveryBugFix)
            inv.arguments[0]
        }
        `when`(bugFixRepository.appendLog(ArgumentMatchers.eq(bf.id!!) ?: bf.id!!, anyString(), anyOfType(Instant::class.java))).thenAnswer { inv ->
            row = copyOf(row).apply { logOutput = (logOutput ?: "") + inv.arguments[1] as String }
            1
        }
        return { row }
    }

    /** [pr]'s row as the database keeps it: another instance, with the same id and the same fields, for a write to land on. */
    private fun rowOf(pr: DeliveryBugFixPr): DeliveryBugFixPr =
        DeliveryBugFixPr(
            bugFixId = pr.bugFixId,
            repo = pr.repo,
            fixBranch = pr.fixBranch,
            baseBranch = pr.baseBranch,
            prUrl = pr.prUrl,
            approvalCount = pr.approvalCount,
            approvedBy = pr.approvedBy,
            reviewMonitorActive = pr.reviewMonitorActive,
            reviewCommentsHandled = pr.reviewCommentsHandled,
            reviewHandledCommentIds = pr.reviewHandledCommentIds,
            reviewAttempts = pr.reviewAttempts,
            reviewOwedCommentIds = pr.reviewOwedCommentIds,
            ciFixAttempts = pr.ciFixAttempts,
            merged = pr.merged,
            mergedAt = pr.mergedAt,
            closed = pr.closed,
            lastReviewCheck = pr.lastReviewCheck,
        ).also { setId(it, pr.id!!) }

    private fun copyOf(bf: DeliveryBugFix): DeliveryBugFix =
        DeliveryBugFix(
            taskId = bf.taskId,
            bugKey = bf.bugKey,
            bugSummary = bf.bugSummary,
            status = bf.status,
            sessionKey = bf.sessionKey,
            logOutput = bf.logOutput,
            startedAt = bf.startedAt,
            mergedAt = bf.mergedAt,
            watchdogRestarts = bf.watchdogRestarts,
            reworkCount = bf.reworkCount,
            fixReport = bf.fixReport,
        ).also { setId(it, bf.id!!) }

    private fun setId(
        entity: Any,
        id: UUID,
    ) {
        val field = BaseEntity::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }
}
