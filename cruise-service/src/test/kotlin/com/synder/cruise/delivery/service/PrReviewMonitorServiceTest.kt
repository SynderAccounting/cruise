package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.docs.DocumentStorageTargets
import com.synder.cruise.delivery.docs.PhaseDocumentWorkspace
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentDocument
import com.synder.cruise.delivery.dto.AgentFeedback
import com.synder.cruise.delivery.dto.FeedbackSource
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.AgentDocumentWriter
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.needshuman.domain.NeedsHumanReason
import com.synder.cruise.delivery.needshuman.service.NeedsHumanFlagsService
import com.synder.cruise.delivery.needshuman.service.PrGrowthGuard
import com.synder.cruise.delivery.needshuman.service.ReviewRoundLimit
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.circleci.CircleCiClient
import com.synder.cruise.integration.github.CiState
import com.synder.cruise.integration.github.GitHubActivity
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.github.GitHubPr
import com.synder.cruise.integration.github.GitHubReviewComment
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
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
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/** Kotlin-safe helper — bypasses null-return problem of ArgumentMatchers.any() in Kotlin. */
@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/** Kotlin-safe eq(): the matcher hands back null, which a non-null parameter would reject. */
private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

/** Matcher for the optional (UUID, Boolean) -> Unit session-completion lambda. */
@Suppress("UNCHECKED_CAST")
private fun anySessionCallback(): ((UUID, Boolean) -> Unit)? = ArgumentMatchers.any(Function2::class.java) as? ((UUID, Boolean) -> Unit)

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PrReviewMonitorServiceTest {
    @Mock
    lateinit var taskRepository: DeliveryTaskRepository

    @Mock
    lateinit var gitHubClient: GitHubClient

    @Mock
    lateinit var jiraClient: JiraClient

    @Mock
    lateinit var agentSessionManager: AgentSessionManager

    @Mock
    lateinit var phaseExecutor: PhaseExecutor

    @Mock
    lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock lateinit var agentRepository: DeliveryAgentRepository

    @field:TempDir
    lateinit var tempRepos: File

    @Mock
    lateinit var workspaceManager: SessionWorkspaceManager

    @Mock
    lateinit var reviewHandoffService: ReviewHandoffService

    @Mock
    lateinit var earlyReviewersService: EarlyReviewersService

    @Mock
    lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @Mock
    lateinit var agentDocumentWriter: AgentDocumentWriter

    // The content-store switch every filing path reads. Mockito's default answer is enabled() = false —
    // the no-store behaviour most assertions here were written against.
    @Mock
    lateinit var phaseDocuments: PhaseDocumentWorkspace

    // Whether the branch is a storage target, which is what the review-summary prompt and the fallback's
    // commit now ask. An unstubbed mock answers false, so setUp stubs the old default — the branch keeps a
    // copy — and the prompt test for the other case stubs it back.
    @Mock
    lateinit var storageTargets: DocumentStorageTargets

    // Where the scope block's description comes from. Stubbed in setUp with an empty ticket, because an
    // unstubbed mock hands Kotlin a null for a non-null return and every full pass would take the "Jira
    // could not be read" branch by accident rather than on purpose.
    @Mock
    lateinit var jiraPhaseContextReader: JiraPhaseContextReader

    @Mock lateinit var jiraHandoverService: JiraHandoverService

    private lateinit var prReviewMonitorService: PrReviewMonitorService

    /** The autopilot handed [task] over to QA — the move itself is the hand-over's, made once the Jira fields are written. */
    private fun assertHandedOver(task: DeliveryTask) {
        verify(jiraHandoverService).start(task.id!!, JiraHandoverTrigger.AUTOPILOT, "autopilot")
    }

    private fun assertNotHandedOver() {
        verify(jiraHandoverService, never()).start(anyOfType(UUID::class.java), anyOfType(JiraHandoverTrigger::class.java), anyString())
    }

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    /**
     * The monitor under test; [snapshotReading] decides whether a session is pointed at its task's snapshot (null: none is),
     * and [git] runs its git commands.
     */
    private fun monitor(
        snapshotReading: SnapshotReadingService? = null,
        git: GitExecutor = GitExecutor(),
        needsHuman: NeedsHumanFlagsService? = null,
        roundLimit: ReviewRoundLimit? = null,
        growthGuard: PrGrowthGuard? = null,
        botsDone: ReviewBotsDone? = null,
    ) = PrReviewMonitorService(
        taskRepository = taskRepository,
        gitHubClient = gitHubClient,
        jiraPhaseContextReader = jiraPhaseContextReader,
        agentSessionManager = agentSessionManager,
        deliverySettingsResolver = deliverySettingsResolver,
        workspaceManager = workspaceManager,
        taskJiraStatusService = TaskJiraStatusService(jiraClient, deliverySettingsResolver),
        taskGitHubIdentityService = noPersonalTokens(),
        taskGitHubTroubleService = troubleRecorder(taskRepository, taskLog),
        reviewHandoffService = reviewHandoffService,
        gitExecutor = git,
        credentialResolver = mock(CredentialResolver::class.java),
        reviewCommentNoiseFilterService = ReviewCommentNoiseFilterService(deliverySettingsResolver),
        phaseExecutor = phaseExecutor,
        externalAgentDispatchService = externalAgentDispatchService,
        // Real policy over a fresh agent repository: a mocked one hands back null and the review
        // branch NPEs on .external before any assertion runs. With no agents and the switch off it
        // answers "local", which is what every test here that does not say otherwise assumes.
        phaseExecutorPolicyService = PhaseExecutorPolicyService(deliverySettingsResolver, agentRepository),
        // Real digest over a mocked CircleCI client: unstubbed reads fail inside and yield null,
        // which is exactly the "no digest available" path the prompt must survive.
        ciFailureDigestService = CiFailureDigestService(mock(CircleCiClient::class.java)),
        phaseDocuments = phaseDocuments,
        storageTargets = storageTargets,
        agentDocumentWriter = agentDocumentWriter,
        // Real reader over the mocked client, like the digest above: what a pass records is its output.
        prStatusReader = PrStatusReader(gitHubClient),
        taskWriter = taskWriter(taskRepository),
        taskLog = taskLog,
        jiraHandoverService = jiraHandoverService,
        snapshotReadingService = snapshotReading,
        promptTemplates = { PromptTemplates.BUILT_IN },
        earlyReviewersService = earlyReviewersService,
        needsHumanFlagsService = needsHuman,
        reviewRoundLimit = roundLimit,
        prGrowthGuard = growthGuard,
        reviewBotsDone = botsDone,
    )

    @BeforeEach
    fun setUp() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn("/opt/repos")
        prReviewMonitorService = monitor()
        // The base branch has no default: a project names it.
        Mockito.lenient().`when`(deliverySettingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        // No account of Cruise's own on GitHub named: every reviewer is somebody else.
        Mockito.lenient().`when`(deliverySettingsResolver.getString(DeliverySettingKeys.BOT_GITHUB_LOGIN, "")).thenReturn("")
        `when`(storageTargets.git()).thenReturn(true)
        // The QA hand-over on, as on this portal; the test with it off says so.
        `when`(jiraHandoverService.appliesTo(anyOfType(DeliveryTask::class.java))).thenReturn(true)
        `when`(
            deliverySettingsResolver.getList(
                DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES,
                emptyList(),
            ),
        ).thenReturn(TestWorkflow.NOISE_RULES)
        // Lenient defaults for checkTaskReview tests
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, ""))
            .thenReturn("acme-org")
        TestWorkflow.named(deliverySettingsResolver)
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED, true)).thenReturn(true)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(2)
        // Every pass reads each watched pull request first. Unless a test says otherwise it is open, and it is the
        // pull request that was asked for — the reader reads its threads by the number the pull request carries.
        `when`(gitHubClient.getPr(anyString(), anyString(), anyInt())).thenAnswer {
            githubPr(merged = false, state = "open", number = it.getArgument(2))
        }
        // Nobody blocking and nothing to say about the ticket: the baseline every test that does not care
        // about the gate or the scope block assumes. Unstubbed, these three answer null for non-null
        // Kotlin returns, and the pass would hold at REVIEW for want of a readable review list.
        `when`(gitHubClient.changeRequestReviewers(anyString(), anyString(), anyInt())).thenReturn(emptyList())
        `when`(gitHubClient.listPrFiles(anyString(), anyString(), anyInt())).thenReturn(emptyList())
        `when`(jiraPhaseContextReader.readForScope(anyString())).thenReturn(emptyJiraContext())
        `when`(deliverySettingsResolver.botLogins()).thenReturn(emptySet())
    }

    /** A ticket that could be read and says nothing beyond its summary. */
    private fun emptyJiraContext(): JiraContext =
        JiraContext(
            description = null,
            acceptanceCriteria = null,
            issueType = null,
            affectedProducts = null,
            priority = null,
        )

    // ──────────────────────────────────────────────────────────────────────
    // allTargetsApproved seam — pure unit tests, no GitHub/Jira/process calls
    // ──────────────────────────────────────────────────────────────────────

    private fun makeTarget(approvalCount: Int): DeliveryRepoTarget =
        DeliveryRepoTarget(
            taskId = UUID.randomUUID(),
            repo = "backend",
            branch = "feature/test",
            approvalCount = approvalCount,
        )

    @Test
    fun `allTargetsApproved returns true when all targets meet threshold`() {
        val targets = listOf(makeTarget(1), makeTarget(2))
        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 1, bots = emptySet())).isTrue()
    }

    @Test
    fun `allTargetsApproved returns false when any target is below threshold`() {
        val targets = listOf(makeTarget(1), makeTarget(0))
        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 1, bots = emptySet())).isFalse()
    }

    @Test
    fun `allTargetsApproved returns false under old hardcoded-2 logic when approvalCount is 1`() {
        // Proof that the old constant (2) would block a PR with only 1 approval
        val targets = listOf(makeTarget(1))
        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 2, bots = emptySet())).isFalse()
    }

    @Test
    fun `allTargetsApproved returns true with threshold 1 when approvalCount is 1`() {
        // Key TDD proof: resolver returning 1 allows a PR with 1 approval to advance
        val targets = listOf(makeTarget(1))
        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 1, bots = emptySet())).isTrue()
    }

    @Test
    fun `allTargetsApproved returns true for empty target list`() {
        assertThat(prReviewMonitorService.allTargetsApproved(emptyList(), threshold = 2, bots = emptySet())).isTrue()
    }

    @Test
    fun `allTargetsApproved uses exact threshold boundary — count equal to threshold passes`() {
        val targets = listOf(makeTarget(2))
        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 2, bots = emptySet())).isTrue()
    }

    @Test
    fun `allTargetsApproved uses exact threshold boundary — count one below threshold fails`() {
        val targets = listOf(makeTarget(1))
        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 2, bots = emptySet())).isFalse()
    }

    // ──────────────────────────────────────────────────────────────────────
    // The human-approval rule at the same seam: bot approvals do not release
    // a task, however many of them there are.
    // ──────────────────────────────────────────────────────────────────────

    private fun approvedTarget(
        approvalCount: Int,
        approvedBy: String?,
    ): DeliveryRepoTarget =
        makeTarget(approvalCount).apply {
            this.approvedBy = approvedBy
        }

    @Test
    fun `a target approved only by bots does not pass, threshold or not`() {
        val targets = listOf(approvedTarget(2, "review-bot-one, helper-bot"))

        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 2, bots = setOf("review-bot-one", "helper-bot")))
            .isFalse()
    }

    @Test
    fun `one human among the bots is enough`() {
        val targets = listOf(approvedTarget(2, "review-bot-one, alice"))

        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 2, bots = setOf("review-bot-one", "helper-bot")))
            .isTrue()
    }

    /** Every pull request needs its own human — one well-reviewed repository does not vouch for the others. */
    @Test
    fun `a bot-only target blocks a task whose other target has a human`() {
        val targets = listOf(approvedTarget(2, "alice, review-bot-one"), approvedTarget(2, "review-bot-one"))

        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 2, bots = setOf("review-bot-one"))).isFalse()
    }

    /** Rows written before the migration have no approvers recorded; the next pass fills them. */
    @Test
    fun `approvals with nobody recorded are held once bots are configured`() {
        val targets = listOf(approvedTarget(2, null))

        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 2, bots = setOf("review-bot-one"))).isFalse()
        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold = 2, bots = emptySet())).isTrue()
    }

    // ──────────────────────────────────────────────────────────────────────
    // Resolver-wiring proof: the resolver value is the one passed to the seam
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun `resolver returning 1 allows a single-approval target that would fail with default threshold 2`() {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(1)

        val threshold = deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)
        val targets = listOf(makeTarget(1))

        // With resolver-provided threshold (1), 1 approval is sufficient
        assertThat(prReviewMonitorService.allTargetsApproved(targets, threshold, bots = emptySet())).isTrue()
        // But with old hardcoded value (2), the same 1-approval PR would NOT advance
        assertThat(prReviewMonitorService.allTargetsApproved(targets, 2, bots = emptySet())).isFalse()
    }

    // ──────────────────────────────────────────────────────────────────────
    // Task 2.1: review-response prompt uses resolver-driven github-org
    // ──────────────────────────────────────────────────────────────────────

    private fun makeTask(issueKey: String = "ACME-1"): DeliveryTask =
        DeliveryTask(
            issueKey = issueKey,
            summary = "test task",
            phase = DeliveryPhase.REVIEW,
            phaseStatus = PhaseStatus.RUNNING,
        )

    @Test
    fun `review-response prompt uses resolver-driven org not hardcoded acme-org`() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, ""))
            .thenReturn("acme")

        val task = makeTask()
        val target =
            DeliveryRepoTarget(
                taskId = UUID.randomUUID(),
                repo = "my-repo",
                branch = "ACME-1-AI-feature",
            )

        val prompt =
            prReviewMonitorService.buildReviewResponsePrompt(
                task,
                target,
                prNumber = 42,
                commentSummary = "fix this",
                scopeBlock = "TASK SCOPE — the boundary for every change you make here:",
            )

        assertThat(prompt).contains("repos/acme/")
        assertThat(prompt).doesNotContain("repos/acme-org/")
    }

    // ──────────────────────────────────────────────────────────────────────
    // Judging comments: the scope block, the author labels, and the rules
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun `the review-response prompt carries the scope block and both mandatory rule sets`() {
        val target =
            DeliveryRepoTarget(
                taskId = UUID.randomUUID(),
                repo = "my-repo",
                branch = "ACME-1-AI-feature",
            )

        val prompt =
            prReviewMonitorService.buildReviewResponsePrompt(
                makeTask(),
                target,
                prNumber = 42,
                commentSummary = "[id=1, kind=inline, author=alice (human), ADVISORY]:\nrename this",
                scopeBlock = "TASK SCOPE — the boundary for every change you make here:\n- Issue: ACME-1 — do the thing",
            )

        assertThat(prompt).contains("TASK SCOPE — the boundary for every change you make here:")
        assertThat(prompt).contains("JUDGING REVIEW COMMENTS (MANDATORY)")
        assertThat(prompt).contains("SCOPE — WHAT YOU MAY CHANGE (MANDATORY)")
        // The four verdicts a reply may carry — an out-of-scope ask and an imagined defect now have
        // somewhere to go that is not a code change.
        assertThat(prompt).contains("Out of scope of ACME-1:")
        assertThat(prompt).contains("Not reproducible:")
        // And the old instruction that made every plausible suggestion a change is gone.
        assertThat(prompt).doesNotContain("For each ACTIONABLE comment, decide: agree or disagree")
    }

    @Test
    fun `the review-response prompt builds and lints instead of running the tests when those are left to CI`() {
        val target = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "my-repo", branch = "ACME-1-AI-feature")
        val prompt = {
            prReviewMonitorService.buildReviewResponsePrompt(
                makeTask(),
                target,
                prNumber = 42,
                commentSummary = "[id=1, kind=inline, author=alice (human), ADVISORY]:\nrename this",
                scopeBlock = "TASK SCOPE — the boundary for every change you make here:",
            )
        }

        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(true)
        val on = prompt()
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(false)
        val off = prompt()

        assertThat(on).contains("- Run tests to verify the fix doesn't break anything\n- Run linter")
        assertThat(on).doesNotContain("TESTS ARE LEFT TO CI")
        assertThat(off).contains("- Build what you changed and run the linter — do not write or run tests; CI runs them on the pull request")
        assertThat(off).doesNotContain("Run tests to verify")
        assertThat(
            off,
        ).endsWith(PhasePromptBuilder.codeSessionPolicies(runTests = false, templates = PromptTemplates.BUILT_IN, documentsOnBranch = true))
    }

    /** The review-comment round, whole, with tests on and off ([PromptGoldens]). */
    @Test
    fun `the review-response prompt is the golden one`() {
        val target = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "core", branch = "ACME-668-AI-amazon-refunds")
        // the golden files name this organization
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        val prompt = {
            prReviewMonitorService.buildReviewResponsePrompt(
                makeTask("ACME-668"),
                target,
                prNumber = 42,
                commentSummary =
                    "[id=1, kind=inline, thread=1, author=alice (human), BLOCKING]:\nrename this\n\n" +
                        "[id=2, kind=review-summary, author=review-bot-one (BOT), ADVISORY]:\nconsider a null check",
                scopeBlock = "TASK SCOPE — the boundary for every change you make here:\n- Issue: ACME-668 — Amazon report is missing refunds",
            )
        }

        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(true)
        PromptGoldens.assertGolden("side/review-response/tests-on", prompt())
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.RUN_TESTS_IN_SESSIONS, true)).thenReturn(false)
        PromptGoldens.assertGolden("side/review-response/tests-off", prompt())
    }

    /**
     * A person who asked was left with silence twice over (core#7824): a session that agreed but could not push put its
     * reply off until a push that never came, and a later one read "Any feedback?" as a comment that asked for nothing.
     */
    @Test
    fun `the review-response prompt answers every person, even when the fix could not be pushed`() {
        val target = DeliveryRepoTarget(taskId = UUID.randomUUID(), repo = "my-repo", branch = "ACME-1-AI-feature")

        val prompt =
            prReviewMonitorService.buildReviewResponsePrompt(
                makeTask(),
                target,
                prNumber = 42,
                commentSummary = "[id=1, kind=inline, author=alice (human), BLOCKING]:\nAny feedback?",
                scopeBlock = "TASK SCOPE — the boundary for every change you make here:",
            )

        assertThat(prompt).contains("A HUMAN is always answered")
        assertThat(prompt).contains("Agreed, not pushed:")
        assertThat(prompt).contains(PortalReplies.MARKER)
        // Every form the monitor knows a reply by is one the prompt offers.
        PortalReplies.FORMS.forEach { assertThat(prompt).contains("`$it") }
        assertThat(prompt).doesNotContain("Do not reply at all to a comment that asked for nothing")
    }

    @Test
    fun `a bot's comment is labelled BOT and stays ADVISORY even when it has requested changes`() {
        val summary =
            prReviewMonitorService.labelledComments(
                listOf(reviewComment(id = 7L, user = "helper-bot", body = "this could NPE", path = "src/Foo.kt")),
                bots = setOf("helper-bot"),
                blockers = setOf("helper-bot"),
            )

        assertThat(summary).contains("author=helper-bot (BOT)")
        assertThat(summary).contains("ADVISORY")
        assertThat(summary).doesNotContain("BLOCKING")
    }

    @Test
    fun `a human with a standing change request is labelled BLOCKING, other humans ADVISORY`() {
        val comments =
            listOf(
                reviewComment(id = 1L, user = "alice", body = "this is wrong", path = "src/Foo.kt"),
                reviewComment(id = 2L, user = "bob", body = "nit: rename", path = null),
            )

        val summary = prReviewMonitorService.labelledComments(comments, bots = emptySet(), blockers = setOf("alice"))

        assertThat(summary).contains("[id=1, kind=inline, thread=1, author=alice (human), BLOCKING]")
        assertThat(summary).contains("[id=2, kind=review-summary, author=bob (human), ADVISORY]")
    }

    @Test
    fun `the scope block names the summary, the ticket body and the files the PR touches`() {
        `when`(jiraPhaseContextReader.readForScope("ACME-1")).thenReturn(
            JiraContext(
                description = "Round multi-currency totals half-up",
                acceptanceCriteria = null,
                issueType = null,
                affectedProducts = null,
                priority = null,
                customSections = listOf(JiraContextSection("Technical details", "InvoiceService only")),
            ),
        )
        `when`(gitHubClient.listPrFiles("acme-org", "backend", 99))
            .thenReturn(listOf("src/InvoiceService.kt", "src/test/InvoiceServiceSpec.kt"))

        val block = prReviewMonitorService.taskScopeBlock(makeTask(), reviewTarget(), prNumber = 99, org = "acme-org")

        assertThat(block).contains("- Issue: ACME-1 — test task")
        assertThat(block).contains("Round multi-currency totals half-up")
        assertThat(block).contains("Technical details: InvoiceService only")
        assertThat(block).contains("Files this pull request changes (2):")
        assertThat(block).contains("src/InvoiceService.kt")
    }

    @Test
    fun `a scope block whose sources could not be read says so rather than looking empty`() {
        `when`(jiraPhaseContextReader.readForScope("ACME-1")).thenThrow(RuntimeException("Jira 502"))
        `when`(gitHubClient.listPrFiles("acme-org", "backend", 99)).thenThrow(RuntimeException("GitHub 403"))

        val block = prReviewMonitorService.taskScopeBlock(makeTask(), reviewTarget(), prNumber = 99, org = "acme-org")

        assertThat(block).contains("Jira could not be read at all")
        assertThat(block).contains("Files this pull request changes: GitHub could not be read")
        // The summary is the one thing that never depended on a read, so it is still there to judge by.
        assertThat(block).contains("- Issue: ACME-1 — test task")
    }

    /** A review comment with only the fields these tests care about. */
    private fun reviewComment(
        id: Long,
        user: String,
        body: String,
        path: String?,
    ): GitHubReviewComment = GitHubReviewComment(id = id, user = user, body = body, path = path, createdAt = "2026-01-01T00:00:00Z")

    private fun reviewTarget(): DeliveryRepoTarget =
        DeliveryRepoTarget(
            taskId = UUID.randomUUID(),
            repo = "backend",
            branch = "ACME-1-AI",
            prUrl = "https://github.com/org/backend/pull/99",
        )

    // ──────────────────────────────────────────────────────────────────────
    // Task 3: review-summary prompt
    // ──────────────────────────────────────────────────────────────────────

    /** One fixed review-summary prompt, so the two tests below differ in exactly one thing: the store flag. */
    private fun buildPrompt(): String {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.GITHUB_ORG, ""))
            .thenReturn("acme")
        val task = makeTask("ACME-7")
        val target =
            DeliveryRepoTarget(
                taskId = UUID.randomUUID(),
                repo = "my-repo",
                branch = "ACME-7-AI-feature",
            )
        return prReviewMonitorService.buildReviewSummaryPrompt(
            task = task,
            target = target,
            prNumber = 42,
            approvalCount = 2,
            approvalThreshold = 2,
            approvers = setOf("alice", "bob"),
        )
    }

    @Test
    fun `with the branch a storage target the review-summary prompt still asks for a commit and a push`() {
        `when`(storageTargets.git()).thenReturn(true)

        val prompt = buildPrompt()

        assertThat(prompt).contains("STEP 3 — Commit and push:")
        assertThat(prompt).contains("git push origin ACME-7-AI-feature")
        assertThat(prompt).contains("NO AI attribution")
    }

    @Test
    fun `with the branch off the target list the review-summary prompt forbids committing`() {
        `when`(storageTargets.git()).thenReturn(false)

        val prompt = buildPrompt()

        assertThat(prompt).contains("Do NOT commit")
        assertThat(prompt).doesNotContain("git commit")
        assertThat(prompt).doesNotContain("git push origin")
        // Flag-independent, and pinned by the single test these two replaced.
        assertThat(prompt).contains("docs/ACME-7/review.md")
        assertThat(prompt).contains("#42")
        assertThat(prompt).contains("repos/acme/")
        assertThat(prompt).doesNotContain("repos/acme-org/")
        assertThat(prompt).contains("alice, bob")
        assertThat(prompt).contains("2/2")
    }

    @Test
    fun `review-summary prompt falls back to none-recorded when approver set is empty`() {
        val task = makeTask("ACME-7")
        val target =
            DeliveryRepoTarget(
                taskId = UUID.randomUUID(),
                repo = "my-repo",
                branch = "ACME-7-AI-feature",
            )

        val prompt =
            prReviewMonitorService.buildReviewSummaryPrompt(
                task = task,
                target = target,
                prNumber = 1,
                approvalCount = 0,
                approvalThreshold = 2,
                approvers = emptySet(),
            )

        assertThat(prompt).contains("(none recorded)")
    }

    // ──────────────────────────────────────────────────────────────────────
    // Task 2.4: auto-jira-transitions-enabled gate in checkTaskReview
    // ──────────────────────────────────────────────────────────────────────

    /**
     * A task with an id, which is also what loading it answers: one task, whose copy the pass works on and whose writes land
     * on that same copy. The tests about a task changing while the pass runs keep two copies instead — see [twoCopies].
     *
     * Waiting for approval unless a test says otherwise: the one status a pass starts work on or moves a task from.
     */
    private fun makeTaskWithId(
        phase: DeliveryPhase = DeliveryPhase.REVIEW,
        issueKey: String = "ACME-10",
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = issueKey, phase = phase, phaseStatus = status)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, UUID.randomUUID())
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    /**
     * Another copy of [task] as it stands now, which every later load answers from here on: the task as the pass's writes
     * and a session's end find it. Its targets have the same repository, branch and pull request, and nothing the pass
     * has read since.
     */
    private fun laterCopyOf(task: DeliveryTask): DeliveryTask {
        val copy = DeliveryTask(issueKey = task.issueKey, phases = task.phases, phase = task.phase, phaseStatus = task.phaseStatus)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(copy, task.id)
        task.repoTargets.forEach {
            copy.repoTargets.add(
                DeliveryRepoTarget(
                    taskId = task.id!!,
                    repo = it.repo,
                    branch = it.branch,
                    prUrl = it.prUrl,
                    reviewMonitorActive = it.reviewMonitorActive,
                ),
            )
        }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(copy))
        return copy
    }

    @Test
    fun `auto-jira-transitions-enabled=false — reviewActivity transition not called even with review activity`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)

        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 0,
            )
        task.repoTargets.add(target)

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    /** Last check says when the portal last read the pull request: approvals that could not be read leave the rest read. */
    @Test
    fun `a pass stamps Last check when it read the pull request, even if the approvals could not be read`() {
        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
            )
        task.repoTargets.add(target)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(
            gitHubClient.getPr("acme-org", "backend", 99),
        ).thenReturn(githubPr(merged = false, state = "open", mergeable = true, number = 99))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenThrow(RuntimeException("502 Bad Gateway"))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(target.prState).isEqualTo("OPEN")
        assertThat(target.lastReviewCheck).isNotNull()
    }

    /**
     * The autopilot carries a task to the next phase; it never declares one finished. A dev-tested task's
     * REVIEW is its last phase, so leaving it means closing the task and telling Jira to merge to prod —
     * a person's call however many approvals landed.
     */
    @Test
    fun `all approved with QA skipped holds at REVIEW for a person`() {
        val task = makeTaskWithId()
        task.autopilot = true
        task.phases = "IMPLEMENT,REVIEW" // snapshot has no QA → REVIEW is the last phase
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        task.repoTargets.add(target)
        target.reviewDocGenerated = true

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(task.completedAt).isNull()
        assertThat(target.reviewMonitorActive).isTrue()
        // Narrowed to that one status on purpose: earlier in the same pass the monitor legitimately moves the
        // issue to "In Review" off a person's review activity, so a blanket never() here would fail on that.
        verify(jiraClient, never()).transitionToStatus(
            anyString(),
            ArgumentMatchers.eq("QUEUED FOR TEST") ?: "QUEUED FOR TEST",
        )
    }

    /** The other half of the rule: handing a task to QA is still the autopilot's to do. */
    @Test
    fun `all approved with QA ahead is still handed over to QA on its own`() {
        val task = makeTaskWithId()
        task.autopilot = true
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.jiraStatus = "In Review"
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        task.repoTargets.add(target)
        target.reviewDocGenerated = true

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        assertHandedOver(task)
    }

    @Test
    fun `auto-jira-transitions-enabled=false — QA transition not called when all approved`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(1)

        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        task.repoTargets.add(target)
        target.reviewDocGenerated = true
        task.jiraStatus = "In Review"

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `all approved but review doc not generated — holds at REVIEW and spawns a summary session`() {
        val task = approvedTaskWithoutReviewDoc()
        val target = task.repoTargets.single()
        var summarySpec: ExecutionSpec? = null
        `when`(
            phaseExecutor.startForTask(
                anyOfType(ExecutionSpec::class.java),
                anySessionCallback(),
            ),
        ).thenAnswer {
            summarySpec = it.arguments[0] as ExecutionSpec
            true
        }

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(target.reviewDocAttempts).isEqualTo(1)
        verify(phaseExecutor).startForTask(
            anyOfType(ExecutionSpec::class.java),
            anySessionCallback(),
        )
        assertThat(summarySpec?.returnStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    @Test
    fun `a review-summary session with the branch off the targets keeps the documents excluded`() {
        `when`(storageTargets.git()).thenReturn(false)
        val task = approvedTaskWithoutReviewDoc()
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        verify(workspaceManager).excludeDocuments("backend", task.issueKey, true)
    }

    /** Told to commit review.md, the session must find the directory committable — not excluded by an earlier setting. */
    @Test
    fun `a review-summary session with the branch a target lifts the exclusion so its commit is taken`() {
        val task = approvedTaskWithoutReviewDoc() // setUp: the branch is a target
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        verify(workspaceManager).excludeDocuments("backend", task.issueKey, false)
    }

    /** Read once per session: Settings changed between the exclusion and the prompt must not split the two. */
    @Test
    fun `a review-summary session's prompt and exclusion agree even when the setting changes in between`() {
        `when`(storageTargets.git()).thenReturn(true, false)
        val task = approvedTaskWithoutReviewDoc()
        var prompt: String? = null
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenAnswer {
            prompt = (it.arguments[0] as ExecutionSpec).prompt
            true
        }

        prReviewMonitorService.checkTaskReview(task)

        assertThat(prompt).contains("STEP 3 — Commit and push:")
        verify(workspaceManager).excludeDocuments("backend", task.issueKey, false)
    }

    /** Like a worktree that cannot be prepared: an attempt is burnt, so a clone that stays broken ends with the fallback. */
    @Test
    fun `a clone whose exclude list cannot be written costs a review-doc attempt, not the pass`() {
        val task = approvedTaskWithoutReviewDoc()
        doThrow(RuntimeException("read-only file system")).`when`(workspaceManager).excludeDocuments("backend", task.issueKey, false)

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.repoTargets.single().reviewDocAttempts).isEqualTo(1)
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    /** An approved REVIEW whose one pull request still has no review.md — the pass's next step is a summary session. */
    private fun approvedTaskWithoutReviewDoc(): DeliveryTask {
        val task = makeTaskWithId()
        task.phases = "IMPLEMENT,REVIEW"
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            ), // reviewDocGenerated defaults to false
        )
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviews(anyString(), anyString(), anyInt())).thenReturn(emptyList())
        return task
    }

    @Test
    fun `a target without a PR does not block advancing once the PR target has its review doc`() {
        val task = makeTaskWithId()
        task.autopilot = true
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        val prTarget =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        prTarget.reviewDocGenerated = true
        val noPrTarget =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "docs-only",
                branch = "ACME-10-AI",
                reviewMonitorActive = false,
                prUrl = null,
            )
        task.repoTargets.add(prTarget)
        task.repoTargets.add(noPrTarget)

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        assertHandedOver(task)
    }

    /** The agent's review.md is the phase document: a summary session would only overwrite it. */
    @Test
    fun `a target whose review summary came from the agent needs no summary session`() {
        val task = makeTaskWithId()
        task.autopilot = true
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        // Entering Review reset reviewDocGenerated; the agent's flag is what survives that.
        target.reviewDocFromAgent = true
        task.repoTargets.add(target)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
        assertHandedOver(task)
    }

    // ──────────────────────────────────────────────────────────────────────
    // Task 2.4: reviewActivity status uses statusMap value
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun `reviewActivity status map value used for In Review transition`() {
        `when`(deliverySettingsResolver.jiraStatus(JiraStep.REVIEW_ACTIVITY)).thenReturn("Custom Review")

        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 0,
            )
        task.repoTargets.add(target)

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        // Unified on transitionToStatus: it matches the transition by DESTINATION status, falling back to its name.
        verify(jiraClient).transitionToStatus("ACME-10", "Custom Review")
    }

    /** A comment may need the ticket in full: the snapshot the task's phases read, when they read one. */
    @Test
    fun `a round of review fixes on a task whose phases read the snapshot is pointed at it and may read there`() {
        val task = makeTaskWithId()
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 0,
                reviewCommentsHandled = 0,
            ),
        )
        val comment =
            GitHubReviewComment(id = 1L, user = "reviewer1", body = "Please fix this", path = "src/Foo.kt", createdAt = "2024-01-01T00:00:00Z")
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(comment))
        `when`(gitHubClient.getPrReviews(anyString(), anyString(), anyInt())).thenReturn(emptyList())
        laterCopyOf(task)
        var spec: ExecutionSpec? = null
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenAnswer {
            spec = it.arguments[0] as ExecutionSpec
            true
        }
        val snapshot =
            PhaseSnapshot(
                5,
                SnapshotStatus.READY,
                Path
                    .of("/opt/repos/.sources/ACME-10/snap-5"),
                Instant.parse("2026-10-18T09:00:00Z"),
                null,
            )
        val reading =
            mock(SnapshotReadingService::class.java) { call ->
                if (call.method.name == "toRead") snapshot else null
            }

        monitor(reading).checkTaskReview(task)

        assertThat(spec!!.readDirs).containsExactly("/opt/repos/.sources/ACME-10/snap-5")
        assertThat(spec!!.prompt).contains(
            "TASK SOURCES — everything the portal collected about ACME-10, the task this work belongs to, in snapshot 5",
            "Please fix this",
        )
        assertThat(spec!!.prompt.indexOf("TASK SOURCES")).isGreaterThan(spec!!.prompt.indexOf("TASK SCOPE"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Task 2.4: auto-rerequest-reviewers-enabled gate
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun `auto-rerequest-reviewers-enabled=false — requestReviewers not called`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_REREQUEST_REVIEWERS_ENABLED, true)).thenReturn(false)

        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 0,
                reviewCommentsHandled = 0,
            )
        task.repoTargets.add(target)

        val comment =
            GitHubReviewComment(
                id = 1L,
                user = "reviewer1",
                body = "Please fix this",
                path = "src/Foo.kt",
                createdAt = "2024-01-01T00:00:00Z",
            )

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(comment))

        // Capture the callback from startForTask so we can invoke it synchronously in the test
        // without needing to match the nullable lambda type in a `when` stub.
        val sessionCallbackCaptor =
            ArgumentCaptor.forClass(
                @Suppress("UNCHECKED_CAST")
                (Function2::class.java as Class<(UUID, Boolean) -> Unit>),
            )

        laterCopyOf(task)
        `when`(gitHubClient.getPrReviews(anyString(), anyString(), anyInt())).thenReturn(emptyList())

        `when`(
            phaseExecutor.startForTask(
                anyOfType(ExecutionSpec::class.java),
                sessionCallbackCaptor.capture(),
            ),
        ).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        // Invoke the captured callback directly
        val capturedCallback = sessionCallbackCaptor.value
        capturedCallback?.invoke(task.id!!, true)

        verify(gitHubClient, never()).requestReviewers(anyString(), anyString(), anyInt(), anyList())
    }

    @Test
    fun `a bot that commented is never asked to review again`() {
        `when`(deliverySettingsResolver.botLogins()).thenReturn(setOf("helper-bot"))

        val task = makeTaskWithId()
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 0,
                reviewCommentsHandled = 0,
            ),
        )
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(
                // Not caught by the noise filter — a bot writing prose about the code, which is exactly
                // the kind that used to be re-requested and answer itself forever.
                reviewComment(id = 1L, user = "helper-bot", body = "consider a defensive null check here", path = "src/Foo.kt"),
                reviewComment(id = 2L, user = "alice", body = "please rename this", path = "src/Foo.kt"),
            ),
        )

        val sessionCallbackCaptor =
            ArgumentCaptor.forClass(
                @Suppress("UNCHECKED_CAST")
                (Function2::class.java as Class<(UUID, Boolean) -> Unit>),
            )
        laterCopyOf(task)
        `when`(
            phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), sessionCallbackCaptor.capture()),
        ).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)
        sessionCallbackCaptor.value?.invoke(task.id!!, true)

        verify(gitHubClient).requestReviewers("acme-org", "backend", 99, listOf("alice"))
    }

    /**
     * The result path saves the task after this runs. A copy loaded and saved here was overwritten by that save —
     * with the old comment count on it — and the next pass handed the same comments out again.
     */
    @Test
    fun `an external round is recorded on the caller's task, not on a copy the caller then overwrites`() {
        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                prUrl = "https://github.com/org/backend/pull/99",
                reviewCommentsHandled = 1,
            )
        task.repoTargets.add(target)
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(
                reviewComment(id = 1L, user = "alice", body = "handled last round", path = null),
                reviewComment(id = 2L, user = "carol", body = "rename this", path = "src/Foo.kt"),
            ),
        )
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.completeExternalRework(task, "backend", 2, listOf(1L, 2L))

        assertThat(target.reviewCommentsHandled).isEqualTo(2)
        verify(taskRepository, never()).findById(anyOfType(UUID::class.java))
        verify(gitHubClient).requestReviewers("acme-org", "backend", 99, listOf("carol"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Noise filter: templated bot verdicts must not cost a session or hold the phase
    // ──────────────────────────────────────────────────────────────────────

    private fun reviewTaskWithTarget(status: PhaseStatus = PhaseStatus.WAITING_APPROVAL): Pair<DeliveryTask, DeliveryRepoTarget> {
        val task = makeTaskWithId(status = status)
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 0,
                reviewCommentsHandled = 0,
            )
        task.repoTargets.add(target)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        return task to target
    }

    @Test
    fun `noise-only bot comments spawn no session and advance the watermark`() {
        val (task, target) = reviewTaskWithTarget()
        val botVerdict =
            GitHubReviewComment(
                id = 1L,
                user = "review-bot-two",
                body = "## Final recommendation\nEverything is solid.\n**APPROVE**",
                path = null,
                createdAt = "2026-01-01T00:00:00Z",
            )
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(botVerdict))

        prReviewMonitorService.checkTaskReview(task)

        verify(phaseExecutor, never()).startForTask(
            anyOfType(ExecutionSpec::class.java),
            anySessionCallback(),
        )
        assertThat(target.reviewCommentsHandled).isEqualTo(1) // consumed, so it can never hold the phase again
    }

    @Test
    fun `a mixed batch spawns a session that addresses only the relevant comments`() {
        val (task, _) = reviewTaskWithTarget()
        val botVerdict =
            GitHubReviewComment(
                id = 1L,
                user = "review-bot-two",
                body = "## Final recommendation\nLooks good.\n**APPROVE**",
                path = null,
                createdAt = "2026-01-01T00:00:00Z",
            )
        val human =
            GitHubReviewComment(
                id = 2L,
                user = "alice",
                body = "please fix the null check in FooService",
                path = "src/FooService.kt",
                createdAt = "2026-01-01T00:00:01Z",
            )
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(botVerdict, human))
        var capturedSpec: ExecutionSpec? = null
        `when`(
            phaseExecutor.startForTask(
                anyOfType(ExecutionSpec::class.java),
                anySessionCallback(),
            ),
        ).thenAnswer {
            capturedSpec = it.arguments[0] as ExecutionSpec
            true
        }

        prReviewMonitorService.checkTaskReview(task)

        assertThat(capturedSpec?.prompt).contains("please fix the null check")
        assertThat(capturedSpec?.prompt).doesNotContain("Final recommendation")
        assertThat(capturedSpec?.returnStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    // ──────────────────────────────────────────────────────────────────────
    // The portal's own replies come back with every read: never answered
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun `the portal's own replies start no session and are counted as handled`() {
        val (task, target) = reviewTaskWithTarget()
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(
                reviewComment(id = 1L, user = "CruiseDeveloper", body = "Fixed in abc1234: renamed it ${PortalReplies.MARKER}", path = "src/Foo.kt"),
                // Posted before replies carried the marker: known by its form, from the pull request's author ("dev").
                reviewComment(id = 2L, user = "dev", body = "Declined: no caller passes null here", path = "src/Foo.kt"),
            ),
        )

        prReviewMonitorService.checkTaskReview(task)

        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
        assertThat(target.reviewCommentsHandled).isEqualTo(2)
    }

    @Test
    fun `a person's follow-up under the portal's reply is still handed to a session`() {
        val (task, _) = reviewTaskWithTarget()
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(
                reviewComment(
                    id = 1L,
                    user = "CruiseDeveloper",
                    body = "Agreed, not pushed: CodeNarc was killed ${PortalReplies.MARKER}",
                    path = "src/Foo.kt",
                ),
                reviewComment(id = 2L, user = "alexey", body = "Any feedback?", path = "src/Foo.kt"),
            ),
        )
        var capturedSpec: ExecutionSpec? = null
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenAnswer {
            capturedSpec = it.arguments[0] as ExecutionSpec
            true
        }

        prReviewMonitorService.checkTaskReview(task)

        assertThat(capturedSpec?.prompt).contains("[id=2, kind=inline, thread=2, author=alexey (human), ADVISORY]")
        assertThat(capturedSpec?.prompt).doesNotContain("[id=1,")
    }

    /** A round the agent's document does not cover: the summary at the end of Review is the portal's again. */
    @Test
    fun `a local round of review fixes gives the summary back to the portal`() {
        val (task, _) = reviewTaskWithTarget()
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(reviewComment(id = 1L, user = "alice", body = "please rename this", path = "src/Foo.kt")),
        )
        val sessionCallbackCaptor =
            ArgumentCaptor.forClass(
                @Suppress("UNCHECKED_CAST")
                (Function2::class.java as Class<(UUID, Boolean) -> Unit>),
            )
        val savedTarget = laterCopyOf(task).repoTargets.single()
        savedTarget.reviewDocFromAgent = true
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), sessionCallbackCaptor.capture())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)
        sessionCallbackCaptor.value?.invoke(task.id!!, true)

        assertThat(savedTarget.reviewDocFromAgent).isFalse()
        assertThat(savedTarget.reviewCommentsHandled).isEqualTo(1)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Task 4: writeReviewDocFallback — deterministic render
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun `writeReviewDocFallback writes review_md with approvals and comments and never throws`() {
        // Point the service at a temp repos base and create the branch's worktree dir (no git repo on purpose).
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(workspaceManager.prepare("backend", "ACME-20-AI", WorkspaceSpec.Branch("ACME-20-AI", "production")))
            .thenReturn(".worktrees/ACME-20-AI/backend")
        val repoDir = File(tempRepos, ".worktrees/ACME-20-AI/backend").also { it.mkdirs() }

        val task = makeTaskWithId(issueKey = "ACME-20")
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-20-AI",
                prUrl = "https://github.com/org/backend/pull/77",
                approvalCount = 2,
            )

        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 77))
            .thenReturn(
                listOf(
                    GitHubReviewComment(
                        id = 1L,
                        user = "reviewer1",
                        body = "Please rename this",
                        path = "src/Foo.kt",
                        createdAt = "2024-01-01T00:00:00Z",
                    ),
                ),
            )
        `when`(gitHubClient.getPrReviews(anyString(), anyString(), anyInt())).thenReturn(emptyList())

        // Must not throw even though repoDir is not a git repo (commit/push fail internally).
        prReviewMonitorService.writeReviewDocFallback(task, target, prNumber = 77, org = "acme-org")

        val doc = File(repoDir, "docs/ACME-20/review.md")
        assertThat(doc).exists()
        val text = doc.readText()
        assertThat(text).contains("# Review Summary — ACME-20 (backend PR #77)")
        assertThat(text).contains("Approvals: 2")
        assertThat(text).contains("reviewer1")
        assertThat(text).contains("Please rename this")
        // The branch is a target (setUp): an exclusion left from an earlier setting must not refuse the commit.
        verify(workspaceManager).excludeDocuments("backend", "ACME-20", false)
    }

    /** The documents are not the branch's: nothing on this path may make their directory committable. */
    @Test
    fun `writeReviewDocFallback with the branch off the targets leaves the exclusion alone`() {
        `when`(storageTargets.git()).thenReturn(false)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(workspaceManager.prepare("backend", "ACME-22-AI", WorkspaceSpec.Branch("ACME-22-AI", "production")))
            .thenReturn(".worktrees/ACME-22-AI/backend")
        File(tempRepos, ".worktrees/ACME-22-AI/backend").mkdirs()
        val task = makeTaskWithId(issueKey = "ACME-22")
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-22-AI",
                prUrl = "https://github.com/org/backend/pull/79",
                approvalCount = 2,
            )
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 79)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviews(anyString(), anyString(), anyInt())).thenReturn(emptyList())

        prReviewMonitorService.writeReviewDocFallback(task, target, prNumber = 79, org = "acme-org")

        assertThat(File(tempRepos, ".worktrees/ACME-22-AI/backend/docs/ACME-22/review.md")).exists()
        verify(workspaceManager, never()).excludeDocuments(anyString(), anyString(), ArgumentMatchers.eq(false))
    }

    @Test
    fun `writeReviewDocFallback does not throw when the repo path is not a writable directory`() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        // The worktree path exists but as a FILE, so docs/<issueKey> cannot be created and writeText would throw.
        `when`(workspaceManager.prepare("backend", "ACME-21-AI", WorkspaceSpec.Branch("ACME-21-AI", "production")))
            .thenReturn(".worktrees/ACME-21-AI/backend")
        File(tempRepos, ".worktrees/ACME-21-AI").mkdirs()
        File(tempRepos, ".worktrees/ACME-21-AI/backend").createNewFile()

        val task = makeTaskWithId(issueKey = "ACME-21")
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-21-AI",
                prUrl = "https://github.com/org/backend/pull/78",
                approvalCount = 1,
            )
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 78)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviews(anyString(), anyString(), anyInt())).thenReturn(emptyList())

        // Must not throw.
        prReviewMonitorService.writeReviewDocFallback(task, target, prNumber = 78, org = "acme-org")
    }

    /**
     * A git that hangs used to hold the monitor's pass for good: its output was read to the end and the process waited for,
     * with no time limit. The executor stops it at its limit, and the commit fails as any failed git command does.
     */
    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `a git that hangs while the fallback review_md is committed is stopped at the executor's time limit`() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"))
            .thenReturn(tempRepos.absolutePath)
        `when`(workspaceManager.prepare("backend", "ACME-23-AI", WorkspaceSpec.Branch("ACME-23-AI", "production")))
            .thenReturn(".worktrees/ACME-23-AI/backend")
        val repoDir = hungGitRepository(File(tempRepos, ".worktrees/ACME-23-AI/backend").also { it.mkdirs() }, "ACME-23-AI")
        val task = makeTaskWithId(issueKey = "ACME-23")
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-23-AI",
                prUrl = "https://github.com/org/backend/pull/80",
                approvalCount = 1,
            )
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 80)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviews(anyString(), anyString(), anyInt())).thenReturn(emptyList())
        val monitor = monitor(git = gitExecutorTimingOutAfter(Duration.ofSeconds(2)))

        val started = System.nanoTime()
        monitor.writeReviewDocFallback(task, target, prNumber = 80, org = "acme-org")

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(30))
        assertThat(File(repoDir, "docs/ACME-23/review.md")).exists()
    }

    // ──────────────────────────────────────────────────────────────────────
    // The freshly read approval count must survive the rest of the pass
    // ──────────────────────────────────────────────────────────────────────

    /**
     * The count used to be written to the database only by the pass-final save, behind the workspace
     * preparation and the session start. A worktree that cannot be prepared threw straight out of the
     * pass, so the approvals just read were discarded — every ten minutes, forever — and the card kept
     * showing a stale zero with the monitor's own dot pulsing beside it.
     *
     * Sharper still: the path that prepares a worktree for review.md is reached ONLY once the count has
     * crossed the threshold, so the first cycle in which the number mattered was the first cycle able
     * to lose it.
     */
    @Test
    fun `approvals are persisted even when the review-doc workspace cannot be prepared`() {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(1)

        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 0,
            )
        task.repoTargets.add(target)

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())
        // review.md is missing, so the pass reaches the review-doc step — where the worktree blows up.
        `when`(workspaceManager.prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java)))
            .thenThrow(IllegalStateException("git worktree add failed for backend/ACME-10-AI"))

        val stored = laterCopyOf(task).repoTargets.single()

        prReviewMonitorService.checkTaskReview(task)

        // Written onto the task as it is, before the step that failed.
        assertThat(stored.approvalCount).isEqualTo(2)
        assertThat(stored.lastReviewCheck).isNotNull()
    }

    /** A failed workspace burns an attempt, so the deterministic fallback takes over instead of the
     *  phase being held for the rest of time. */
    @Test
    fun `a workspace failure counts as a review-doc attempt`() {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.APPROVAL_THRESHOLD, 2)).thenReturn(1)

        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        task.repoTargets.add(target)

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(workspaceManager.prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java)))
            .thenThrow(IllegalStateException("git worktree add failed"))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(target.reviewDocAttempts).isEqualTo(1)
        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW) // still held, not advanced
    }

    /** One broken repository must not cost the other repositories their refresh. */
    @Test
    fun `a target whose comment pass explodes does not stop the next target's refresh`() {
        val task = makeTaskWithId()
        val broken =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
            )
        val healthy =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "web",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/web/pull/12",
            )
        task.repoTargets.add(broken)
        task.repoTargets.add(healthy)

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice"))
        `when`(gitHubClient.approvalLogins("acme-org", "web", 12)).thenReturn(listOf("alice", "bob"))
        // The first target has a new comment to answer; preparing its workspace throws.
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(
                listOf(GitHubReviewComment(id = 1L, user = "reviewer1", body = "fix", path = "a.kt", createdAt = "2024-01-01T00:00:00Z")),
            )
        `when`(gitHubClient.getPrReviewComments("acme-org", "web", 12)).thenReturn(emptyList())
        `when`(workspaceManager.prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java)))
            .thenThrow(IllegalStateException("git worktree add failed"))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(broken.approvalCount).isEqualTo(1)
        assertThat(healthy.approvalCount).isEqualTo(2)
    }

    /**
     * Leaving REVIEW is a decision about someone's code, so without the autopilot it belongs to a person: the
     * approvals being in says the reviewers are happy, not that the operator is ready to send the task to QA.
     * The monitor keeps the counts and the review document up to date and then waits.
     */
    @Test
    fun `all approved without autopilot holds at REVIEW and leaves Jira alone`() {
        val task = makeTaskWithId()
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL // the review session finished; the card offers Approve
        task.jiraStatus = "In Review"
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        task.repoTargets.add(target)
        target.reviewDocGenerated = true

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertThat(target.reviewMonitorActive).isTrue()
    }

    /** The issue moves once the fields are written — the hand-over's doing, not the monitor's. */
    @Test
    fun `all approved with autopilot hands REVIEW over to QA`() {
        val task = makeTaskWithId()
        task.autopilot = true
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.jiraStatus = "In Review"
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        task.repoTargets.add(target)
        target.reviewDocGenerated = true

        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        assertHandedOver(task)
        verify(jiraClient, never()).transitionToStatus("ACME-10", "QUEUED FOR TEST")
        // The watch follows the task into QA: between the approval and the first tester reviewers keep
        // commenting, and QaDeployService is what ends it when testing actually starts.
        assertThat(target.reviewMonitorActive).isTrue()
    }

    /** A Jira without the hand-over's fields switches it off: the autopilot's move is the one it always made. */
    @Test
    fun `with the QA hand-over off, the autopilot moves REVIEW on itself and the issue follows`() {
        `when`(jiraHandoverService.appliesTo(anyOfType(DeliveryTask::class.java))).thenReturn(false)
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
        val task = makeTaskWithId()
        task.autopilot = true
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.jiraStatus = "In Review"
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        task.repoTargets.add(target)
        target.reviewDocGenerated = true
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        assertNotHandedOver()
        assertThat(task.phase).isEqualTo(DeliveryPhase.PREPARATION)
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verify(jiraClient).transitionToStatus("ACME-10", "QUEUED FOR TEST")
    }

    // ──────────────────────────────────────────────────────────────────────
    // The change-request gate: approvals alone no longer decide
    // ──────────────────────────────────────────────────────────────────────

    /** An approved, documented, autopilot task that would advance — so only the gate can stop it. */
    private fun taskReadyToAdvance(): Pair<DeliveryTask, DeliveryRepoTarget> {
        val task = makeTaskWithId()
        task.autopilot = true
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.jiraStatus = "In Review"
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            )
        target.reviewDocGenerated = true
        task.repoTargets.add(target)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())
        return task to target
    }

    @Test
    fun `a person's standing change request holds REVIEW however many approvals landed`() {
        val (task, _) = taskReadyToAdvance()
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 99)).thenReturn(listOf("carol"))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
        verify(jiraClient, never()).transitionToStatus("ACME-10", "QUEUED FOR TEST")
    }

    @Test
    fun `a review bot's change request does not hold REVIEW`() {
        val (task, _) = taskReadyToAdvance()
        `when`(deliverySettingsResolver.botLogins()).thenReturn(setOf("helper-bot"))
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 99)).thenReturn(listOf("helper-bot"))

        prReviewMonitorService.checkTaskReview(task)

        assertHandedOver(task)
    }

    @Test
    fun `reviews that could not be read hold REVIEW rather than reading as nobody blocking`() {
        val (task, _) = taskReadyToAdvance()
        `when`(gitHubClient.changeRequestReviewers("acme-org", "backend", 99))
            .thenThrow(RuntimeException("GitHub 500"))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
    }

    // ── Review-handoff catch-up ──────────────────────────────────────────────────

    /** A target with an active monitor and a pull request — what a pass actually walks over. */
    private fun handoffTask(phase: DeliveryPhase): DeliveryTask {
        val task = makeTaskWithId(phase)
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
            ),
        )
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())
        return task
    }

    @Test
    fun `a pass over a REVIEW task retries the review handoff`() {
        val task = handoffTask(DeliveryPhase.REVIEW)

        prReviewMonitorService.checkTaskReview(task)

        verify(reviewHandoffService).onReviewEntered(task)
    }

    @Test
    fun `a pass over a task that is not in REVIEW does not touch the handoff`() {
        val task = handoffTask(DeliveryPhase.IMPLEMENT)

        prReviewMonitorService.checkTaskReview(task)

        verify(reviewHandoffService, never()).onReviewEntered(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `a pass over a task before Review catches up its early reviewers`() {
        val task = handoffTask(DeliveryPhase.IMPLEMENT)

        prReviewMonitorService.checkTaskReview(task)

        verify(earlyReviewersService).catchUp(task)
    }

    @Test
    fun `in Review the handoff asks the early reviewers, not a catch-up of its own`() {
        val task = handoffTask(DeliveryPhase.REVIEW)

        prReviewMonitorService.checkTaskReview(task)

        verify(earlyReviewersService, never()).catchUp(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `an early reviewers catch-up that throws does not cost the pass its approval refresh`() {
        val task = handoffTask(DeliveryPhase.IMPLEMENT)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice"))
        doThrow(IllegalStateException("GitHub is down"))
            .`when`(earlyReviewersService)
            .catchUp(anyOfType(DeliveryTask::class.java))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.repoTargets.first().approvalCount).isEqualTo(1)
    }

    /**
     * A handoff that throws is not the monitor's problem: everything the pass does afterwards — the approval
     * counts, the review document, the phase move — must still happen.
     */
    @Test
    fun `a handoff that throws does not cost the pass its approval refresh`() {
        val task = handoffTask(DeliveryPhase.REVIEW)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        doThrow(IllegalStateException("Jira is down"))
            .`when`(reviewHandoffService)
            .onReviewEntered(anyOfType(DeliveryTask::class.java))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.repoTargets.first().approvalCount).isEqualTo(2)
    }

    // ──────────────────────────────────────────────────────────────────────
    // A settled pull request ends its own watch
    // ──────────────────────────────────────────────────────────────────────
    // Nothing used to switch a task target off except leaving REVIEW, so a PR merged by hand below the
    // approval threshold was polled for the life of the task — and since the CI-fix branch landed, a
    // stale target could even spawn a session on a branch nobody cares about any more.

    private fun githubPr(
        merged: Boolean,
        state: String,
        mergeable: Boolean? = null,
        number: Int = 7,
    ) = GitHubPr(
        number = number,
        title = "t",
        state = state,
        headRef = "ACME-9-AI-x",
        baseRef = "production",
        user = "dev",
        assignees = emptyList(),
        mergeable = mergeable,
        merged = merged,
    )

    @Test
    fun `a merged pull request stops being watched`() {
        val target = prTarget().apply { reviewMonitorActive = true }

        assertThat(prReviewMonitorService.isSettled(reviewTask(), target, PrState.MERGED)).isTrue()
        assertThat(target.reviewMonitorActive).isFalse()
    }

    @Test
    fun `a pull request closed without merging stops being watched too`() {
        val target = prTarget().apply { reviewMonitorActive = true }

        assertThat(prReviewMonitorService.isSettled(reviewTask(), target, PrState.CLOSED)).isTrue()
        assertThat(target.reviewMonitorActive).isFalse()
    }

    @Test
    fun `an open pull request keeps its watch`() {
        val target = prTarget().apply { reviewMonitorActive = true }

        assertThat(prReviewMonitorService.isSettled(reviewTask(), target, PrState.OPEN)).isFalse()
        assertThat(target.reviewMonitorActive).isTrue()
    }

    /** No state — the pull request could not be read — is not evidence that a review ended. */
    @Test
    fun `a pull request whose state is not known keeps its watch`() {
        val target = prTarget().apply { reviewMonitorActive = true }

        assertThat(prReviewMonitorService.isSettled(reviewTask(), target, null)).isFalse()
        assertThat(target.reviewMonitorActive).isTrue()
    }

    @Test
    fun `a pull request GitHub could not read keeps its watch, and its PR Info turns unknown`() {
        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                prState = "OPEN",
                prCiState = "SUCCESS",
                prUnresolvedThreads = 2,
                prConflicts = false,
            )
        task.repoTargets.add(target)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenThrow(RuntimeException("502 Bad Gateway"))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        assertThat(target.reviewMonitorActive).isTrue()
        assertThat(target.prState).isNull()
        assertThat(target.prConflicts).isNull()
        assertThat(target.prUnresolvedThreads).isNull()
        assertThat(target.prCiState).isNull()
        assertThat(target.approvalCount).isEqualTo(1)
        verify(gitHubClient, never()).getCiState(anyString(), anyString(), anyString())
    }

    @Test
    fun `a pass records what the card shows about the pull request`() {
        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
            )
        task.repoTargets.add(target)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.getPr("acme-org", "backend", 99))
            .thenReturn(githubPr(merged = false, state = "open", mergeable = false, number = 99))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-10-AI")).thenReturn(CiState.FAILURE)
        `when`(gitHubClient.countUnresolvedReviewThreads("acme-org", "backend", 99)).thenReturn(2)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.checkTaskReview(task)

        assertThat(target.prState).isEqualTo("OPEN")
        assertThat(target.prConflicts).isTrue()
        assertThat(target.prUnresolvedThreads).isEqualTo(2)
        assertThat(target.prCiState).isEqualTo("FAILURE")
    }

    @Test
    fun `a pass records a merged pull request as merged and reads nothing more about it`() {
        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                prState = "OPEN",
                prCiState = "SUCCESS",
                prUnresolvedThreads = 2,
            )
        task.repoTargets.add(target)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenReturn(githubPr(merged = true, state = "closed", number = 99))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(target.prState).isEqualTo("MERGED")
        // The snapshot is replaced outright, never merged: a settled pull request's old CI/threads don't linger.
        assertThat(target.prCiState).isNull()
        assertThat(target.prUnresolvedThreads).isNull()
        assertThat(target.reviewMonitorActive).isFalse()
        assertThat(target.lastReviewCheck).isNotNull()
        verify(gitHubClient, never()).getCiState(anyString(), anyString(), anyString())
        verify(gitHubClient, never()).countUnresolvedReviewThreads(anyString(), anyString(), anyInt())
    }

    @Test
    fun `a pass reads CI once, and its CI fix acts on that reading`() {
        ciFixEnabled()
        agentRun()
        val rounds = recordRounds()
        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
            )
        task.repoTargets.add(target)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenReturn(githubPr(merged = false, state = "open", number = 99))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-10-AI")).thenReturn(CiState.FAILURE)
        `when`(gitHubClient.getBranchSha("acme-org", "backend", "ACME-10-AI")).thenReturn("abc123")

        prReviewMonitorService.checkTaskReview(task)

        assertThat(rounds.single().source).isEqualTo(FeedbackSource.CI)
        assertThat(target.prCiState).isEqualTo("FAILURE")
        verify(gitHubClient, times(1)).getCiState("acme-org", "backend", "ACME-10-AI")
    }

    // ──────────────────────────────────────────────────────────────────────
    // maybeFixFailingCi — red CI on a task PR gets a fix session
    // ──────────────────────────────────────────────────────────────────────

    private fun reviewTask(status: PhaseStatus = PhaseStatus.WAITING_APPROVAL): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-9", summary = "t", phase = DeliveryPhase.REVIEW, phaseStatus = status)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, UUID.randomUUID())
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    private fun prTarget() =
        DeliveryRepoTarget(
            taskId = UUID.randomUUID(),
            repo = "backend",
            branch = "ACME-9-AI-x",
            prUrl = "https://github.com/acme-org/backend/pull/7",
        )

    /** [prTarget] as one of [task]'s repositories: a CI fix is decided on the task's own pull request, as the task has it. */
    private fun prTargetOf(task: DeliveryTask): DeliveryRepoTarget = prTarget().also { task.repoTargets.add(it) }

    private fun ciFixEnabled() {
        `when`(deliverySettingsResolver.prFixCiEnabled()).thenReturn(true)
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.PR_FIX_CI_MAX_ATTEMPTS, 3)).thenReturn(3)
    }

    @Test
    fun `red CI on a task PR starts a fix session on the task branch`() {
        ciFixEnabled()
        // Captured via the stub: ArgumentCaptor.capture() hands Kotlin a null for a non-null parameter.
        var spec: ExecutionSpec? = null
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback()))
            .thenAnswer { inv ->
                spec = inv.getArgument(0)
                true
            }
        val task = reviewTask()
        val target = prTargetOf(task)

        val started = prReviewMonitorService.maybeFixFailingCi(task, target, "acme-org", CiState.FAILURE)

        assertThat(started).isTrue()
        assertThat(target.ciFixAttempts).isEqualTo(1)
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        val sent = spec!!
        assertThat(sent.kind).isEqualTo(ExecutionKind.REVIEW_REWORK)
        assertThat(sent.branch).isEqualTo("ACME-9-AI-x")
        assertThat(sent.prompt).contains("fixing FAILING CI")
        assertThat(sent.prompt).contains("STAY on it")
        // Lost to a restart or a hang, the fix gives back the status the monitor started it from.
        assertThat(sent.returnStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    /** ACME-18510: five sessions in a row on a build none of them could fix — each a slot and an agent's credit. */
    @Test
    fun `a PR whose build three CI-fix sessions could not fix gets no fourth, and the log says so once`() {
        ciFixEnabled()
        val task = reviewTask()
        val target = prTargetOf(task).apply { ciFixAttempts = 3 }

        assertThat(prReviewMonitorService.maybeFixFailingCi(task, target, "acme-org", CiState.FAILURE)).isFalse()
        assertThat(prReviewMonitorService.maybeFixFailingCi(task, target, "acme-org", CiState.FAILURE)).isFalse()

        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
        assertThat(taskLog.appendedTo(task).filter { it.contains("still failing on backend after 3 CI-fix sessions") }).hasSize(1)
    }

    /** A CI fix the launch gate would refuse — the project's Claude subscription paused — is not prepared or counted. */
    @Test
    fun `a CI fix the launch gate would refuse prepares nothing and spends no attempt`() {
        ciFixEnabled()
        `when`(
            agentSessionManager.launchRefusal(anyOfType(UUID::class.java), eqTo("REVIEW"), eqTo(false)),
        ).thenReturn("Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token")
        val task = reviewTask()
        val target = prTargetOf(task)

        assertThat(prReviewMonitorService.maybeFixFailingCi(task, target, "acme-org", CiState.FAILURE)).isFalse()
        assertThat(prReviewMonitorService.maybeFixFailingCi(task, target, "acme-org", CiState.FAILURE)).isFalse()

        assertThat(target.ciFixAttempts).isZero()
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
        // The task's log says why — once, not at every pass.
        assertThat(taskLog.appendedTo(task).filter { it.contains("No CI fix for now") }).containsExactly(
            "\n--- No CI fix for now: Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or " +
                "replaces the token ---\n",
        )
    }

    /**
     * Session limits: with no slot free — the server's all in use, or the organization's own — a CI fix is not
     * prepared only to be refused at its claim: no worktree, no CI digest, no attempt spent, and nothing in the task's log.
     */
    @Test
    fun `a CI fix with no free session slot prepares nothing and spends no attempt`() {
        ciFixEnabled()
        `when`(agentSessionManager.slotRefusal()).thenReturn(NoFreeSessionSlot(1, organization = true))
        val task = reviewTask()
        val target = prTargetOf(task)

        assertThat(prReviewMonitorService.maybeFixFailingCi(task, target, "acme-org", CiState.FAILURE)).isFalse()

        assertThat(target.ciFixAttempts).isZero()
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
        verifyNoInteractions(workspaceManager)
        assertThat(taskLog.appendedTo(task)).isEmpty()
    }

    @Test
    fun `a green build gives the next red one a fresh budget of CI-fix sessions`() {
        ciFixEnabled()
        val task = reviewTask()
        val target = prTargetOf(task).apply { ciFixAttempts = 4 }

        assertThat(prReviewMonitorService.maybeFixFailingCi(task, target, "acme-org", CiState.SUCCESS)).isFalse()

        assertThat(target.ciFixAttempts).isEqualTo(0)
    }

    @Test
    fun `green or pending CI starts nothing`() {
        ciFixEnabled()

        assertThat(prReviewMonitorService.maybeFixFailingCi(reviewTask(), prTarget(), "acme-org", CiState.PENDING)).isFalse()
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    @Test
    fun `the toggle off leaves red CI to people`() {
        `when`(deliverySettingsResolver.prFixCiEnabled()).thenReturn(false)

        assertThat(prReviewMonitorService.maybeFixFailingCi(reviewTask(), prTarget(), "acme-org", CiState.FAILURE)).isFalse()
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    @Test
    fun `an in-flight session — local rework or external — blocks the CI fix`() {
        ciFixEnabled()

        assertThat(
            prReviewMonitorService.maybeFixFailingCi(reviewTask(PhaseStatus.RUNNING), prTarget(), "acme-org", CiState.FAILURE),
        ).isFalse()
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    @Test
    fun `a red build on an agent-owned pull request becomes one CI round per head commit`() {
        ciFixEnabled()
        agentRun()
        val rounds = recordRounds()
        `when`(gitHubClient.getBranchSha("acme-org", "backend", "ACME-9-AI-x")).thenReturn("abc123")

        val task = reviewTask()
        assertThat(prReviewMonitorService.maybeFixFailingCi(task, prTargetOf(task), "acme-org", CiState.FAILURE)).isTrue()
        assertThat(rounds.single().source).isEqualTo(FeedbackSource.CI)
        assertThat(rounds.single().ciHeadSha).isEqualTo("abc123")

        // The same commit, still red: the agent already had its round for it.
        `when`(externalAgentDispatchService.lastCiRoundHeadSha(anyOfType(UUID::class.java), anyString())).thenReturn("abc123")
        val again = reviewTask()
        assertThat(prReviewMonitorService.maybeFixFailingCi(again, prTargetOf(again), "acme-org", CiState.FAILURE)).isFalse()
        assertThat(rounds).hasSize(1)
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    /** The pass could not read CI: that is not a red build, and nothing starts on it. */
    @Test
    fun `an unknown CI state starts nothing`() {
        ciFixEnabled()

        assertThat(prReviewMonitorService.maybeFixFailingCi(reviewTask(), prTarget(), "acme-org", null)).isFalse()
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    // ──────────────────────────────────────────────────────────────────────
    // A review an external agent owns: rounds for the agent, nothing local
    // ──────────────────────────────────────────────────────────────────────

    /** The global switch sends IMPLEMENT outside, so whoever answers its review comments is an agent too. */
    private fun agentRun() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "local")).thenReturn("external")
    }

    /** Every round handed to the agent, by its request — recorded in the stub, since capture() hands Kotlin a null. */
    private fun recordRounds(): MutableList<AgentFeedback> {
        val rounds = mutableListOf<AgentFeedback>()
        `when`(
            externalAgentDispatchService.dispatchReviewRound(
                anyOfType(DeliveryTask::class.java),
                anyString(),
                anyString(),
                anyOfType(AgentFeedback::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer {
            rounds += it.arguments[3] as AgentFeedback
            PhaseExecution(
                taskId = (it.arguments[0] as DeliveryTask).id,
                kind = ExecutionKind.REVIEW_REWORK,
                issueKey = "ACME-10",
                phaseKey = "REVIEW",
                state = ExecutionState.PENDING,
            )
        }
        return rounds
    }

    /** A REVIEW task whose one pull request two people approved, with nothing left to answer. */
    private fun approvedReviewTask(status: PhaseStatus = PhaseStatus.WAITING_APPROVAL): DeliveryTask {
        val task = makeTaskWithId(status = status)
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.jiraStatus = "In Review"
        task.repoTargets.add(
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
                approvalCount = 2,
            ),
        )
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
        `when`(gitHubClient.reviewActivity("acme-org", "backend", 99)).thenReturn(listOf(GitHubActivity("alice", false, "Why this?")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())
        return task
    }

    @Test
    fun `review comments on an agent-owned pull request go to the agent as a round carrying them`() {
        agentRun()
        val rounds = recordRounds()
        val (task, _) = reviewTaskWithTarget()
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(reviewComment(1L, "alice", "rename x", "src/a.kt")))

        prReviewMonitorService.checkTaskReview(task)

        val round = rounds.single()
        assertThat(round.source).isEqualTo(FeedbackSource.PR_COMMENTS)
        assertThat(round.comments!!.single()["body"]).isEqualTo("rename x")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    @Test
    fun `no round is queued while other work of the task is open on the repository`() {
        agentRun()
        val rounds = recordRounds()
        val (task, _) = reviewTaskWithTarget()
        `when`(externalAgentDispatchService.hasOpenWorkOn(anyOfType(UUID::class.java), anyString())).thenReturn(true)
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(reviewComment(1L, "alice", "rename x", "src/a.kt")))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(rounds).isEmpty()
    }

    @Test
    fun `an agent-run REVIEW gets the deterministic review summary through the API, with no session`() {
        agentRun()
        val filed = mutableListOf<AgentDocument>()
        `when`(
            agentDocumentWriter.writeOnPushedBranch(
                anyOfType(DeliveryTask::class.java),
                anyOfType(DeliveryPhase::class.java),
                ArgumentMatchers.anyList(),
                ArgumentMatchers.anyList(),
            ),
        ).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            filed += it.arguments[3] as List<AgentDocument>
            emptyList<Any>()
        }
        val task = approvedReviewTask()

        prReviewMonitorService.checkTaskReview(task)

        assertThat(filed.single().filename).isEqualTo("review.md")
        assertThat(filed.single().content).startsWith("# Review Summary — ACME-10 (backend PR #99)")
        assertThat(task.repoTargets.single().reviewDocGenerated).isTrue()
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    @Test
    fun `REVIEW holds while an external run of the task is still open`() {
        val task = approvedReviewTask().apply { autopilot = true }
        task.repoTargets.single().reviewDocGenerated = true
        `when`(externalAgentDispatchService.hasActiveExternal(task.id!!)).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
    }

    @Test
    fun `a start-over's comments are all marked handled so none comes back as a round`() {
        val target = prTarget()
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 7))
            .thenReturn(listOf(reviewComment(1L, "alice", "old", null), reviewComment(2L, "bob", "older", null)))

        prReviewMonitorService.markAllCommentsHandled(reviewTask(), target)

        assertThat(target.reviewCommentsHandled).isEqualTo(2)
    }

    // ──────────────────────────────────────────────────────────────────────
    // A pass works on the copy it loaded and writes onto the task as it is now
    // ──────────────────────────────────────────────────────────────────────
    // A pass takes seconds per task — GitHub, Jira, a worktree — and it used to save the copy it loaded before all
    // of that, several times. Each save wrote every field of that copy back: a session that ended meanwhile went back
    // to RUNNING, the comments its end had marked answered were answered again, and a move a person made was undone.

    /**
     * Two copies of one REVIEW task with one watched pull request, backend #99: [Pair.first] is what the pass loads when
     * the task's turn comes, [Pair.second] the task as it is by the time the pass writes — every load after the first
     * answers that one.
     */
    private fun twoCopies(
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
        configure: DeliveryTask.() -> Unit = {},
    ): Pair<DeliveryTask, DeliveryTask> {
        val id = UUID.randomUUID()
        val copies =
            List(2) {
                DeliveryTask(
                    issueKey = "ACME-10",
                    summary = "t",
                    phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                    phase = DeliveryPhase.REVIEW,
                    phaseStatus = status,
                    jiraStatus = "In Review",
                ).also { task ->
                    BaseEntity::class.java
                        .getDeclaredField("id")
                        .apply { isAccessible = true }
                        .set(task, id)
                    task.repoTargets.add(
                        DeliveryRepoTarget(
                            taskId = id,
                            repo = "backend",
                            branch = "ACME-10-AI",
                            reviewMonitorActive = true,
                            prUrl = "https://github.com/org/backend/pull/99",
                        ),
                    )
                    task.configure()
                }
            }
        `when`(taskRepository.findById(id)).thenReturn(Optional.of(copies[1]))
        `when`(agentSessionManager.isSessionActive(id)).thenReturn(false)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice"))
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())
        return copies[0] to copies[1]
    }

    /** Approved by two people, its review summary written, on autopilot: a pass would move it on to QA. */
    private fun readyToMoveOn(): Pair<DeliveryTask, DeliveryTask> {
        val copies =
            twoCopies {
                autopilot = true
                repoTargets.single().reviewDocGenerated = true
            }
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        return copies
    }

    @Test
    fun `a session that ended while the pass read GitHub is not written back as running, nor are its comments answered again`() {
        // Loaded while a review session was still running…
        val (worked, fresh) = twoCopies(status = PhaseStatus.RUNNING)
        // …which ended before the pass wrote anything: its end put the task back to waiting and marked both comments answered.
        fresh.phaseStatus = PhaseStatus.WAITING_APPROVAL
        fresh.repoTargets.single().reviewCommentsHandled = 2
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(reviewComment(1L, "carol", "rename this", "a.kt"), reviewComment(2L, "dave", "and this", "b.kt")),
        )
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(fresh.repoTargets.single().reviewCommentsHandled).isEqualTo(2)
        assertThat(fresh.repoTargets.single().approvalCount).describedAs("what the pass read still lands").isEqualTo(1)
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `comments a session answered meanwhile are not handed to a second one`() {
        val (worked, fresh) = twoCopies()
        fresh.repoTargets.single().reviewCommentsHandled = 1
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(reviewComment(1L, "carol", "rename this", "a.kt")))
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(worked)

        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
        assertThat(fresh.repoTargets.single().reviewCommentsHandled).isEqualTo(1)
    }

    @Test
    fun `an approved task somebody stopped meanwhile is not moved on, and the log says why`() {
        val (worked, fresh) = readyToMoveOn()
        fresh.phaseStatus = PhaseStatus.FAILED

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(fresh.repoTargets.single().approvalCount).isEqualTo(2)
        assertThat(taskLog.textAppendedTo(fresh)).contains("PREPARATION", "FAILED")
        assertNotHandedOver()
    }

    @Test
    fun `nor is one a person approved by hand meanwhile moved a second time`() {
        val (worked, fresh) = readyToMoveOn()
        fresh.phase = DeliveryPhase.PREPARATION

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.PREPARATION)
        assertNotHandedOver()
    }

    @Test
    fun `nor one whose autopilot was turned off meanwhile`() {
        val (worked, fresh) = readyToMoveOn()
        fresh.autopilot = false

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertNotHandedOver()
    }

    @Test
    fun `the hand-over out of REVIEW starts once the pass's writes landed on the task as it is now`() {
        val (worked, fresh) = readyToMoveOn()
        fresh.jiraLabels = "AI"
        fresh.repoTargets.single().branchCreated = true

        prReviewMonitorService.checkTaskReview(worked)

        assertHandedOver(fresh)
        assertThat(fresh.repoTargets.single().approvalCount).describedAs("what the pass read landed first").isEqualTo(2)
        assertThat(fresh.jiraLabels).isEqualTo("AI")
        assertThat(fresh.repoTargets.single().branchCreated).isTrue()
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    /** Refused because something took the task meanwhile: the log says so, and the next pass tries again. */
    @Test
    fun `a hand-over that cannot start is said in the log`() {
        val (worked, fresh) = readyToMoveOn()
        `when`(jiraHandoverService.start(fresh.id!!, JiraHandoverTrigger.AUTOPILOT, "autopilot"))
            .thenThrow(IllegalStateException("Something is running on ACME-10 — wait for it to finish, or stop it first"))

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(taskLog.textAppendedTo(fresh)).contains("--- REVIEW → PREPARATION not made: Something is running on ACME-10")
    }

    @Test
    fun `a CI fix is not started on a task that changed meanwhile`() {
        ciFixEnabled()
        val (worked, fresh) = twoCopies()
        // The card's Merge conflicts, say: the task is busy now.
        fresh.phaseStatus = PhaseStatus.RUNNING
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        assertThat(prReviewMonitorService.maybeFixFailingCi(worked, worked.repoTargets.single(), "acme-org", CiState.FAILURE)).isFalse()
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    @Test
    fun `a review summary is not started once the last one was filed meanwhile`() {
        val (worked, fresh) = twoCopies()
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        fresh.repoTargets.single().reviewDocGenerated = true
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(worked)

        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
        assertThat(fresh.repoTargets.single().reviewDocAttempts).isEqualTo(0)
    }

    @Test
    fun `an agent's round is not queued for a task that moved on meanwhile`() {
        agentRun()
        val rounds = recordRounds()
        val (worked, fresh) = twoCopies()
        fresh.phase = DeliveryPhase.PREPARATION
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(reviewComment(1L, "carol", "rename this", "a.kt")))

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(rounds).isEmpty()
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    @Test
    fun `an agent's round is queued on the task as it is now, and sets that task running`() {
        agentRun()
        val rounds = recordRounds()
        val (worked, fresh) = twoCopies()
        fresh.jiraLabels = "AI"
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(reviewComment(1L, "carol", "rename this", "a.kt")))

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(rounds).hasSize(1)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(fresh.jiraLabels).isEqualTo("AI")
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `the end of a CI fix leaves a task that is running again as it is`() {
        ciFixEnabled()
        val (worked, fresh) = twoCopies()
        var ended: ((UUID, Boolean) -> Unit)? = null
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            ended = it.arguments[1] as (UUID, Boolean) -> Unit
            true
        }
        assertThat(prReviewMonitorService.maybeFixFailingCi(worked, worked.repoTargets.single(), "acme-org", CiState.FAILURE)).isTrue()
        // By the time its end is handled, somebody has started the phase again.
        fresh.phaseStatus = PhaseStatus.RUNNING
        `when`(agentSessionManager.isSessionActive(fresh.id!!)).thenReturn(true)

        ended!!(fresh.id!!, true)

        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    @Test
    fun `a review summary that was filed lands on the task as it is then`() {
        `when`(workspaceManager.sessionDir("backend", "ACME-10-AI")).thenReturn(tempRepos)
        File(tempRepos, "docs/ACME-10").mkdirs()
        File(tempRepos, "docs/ACME-10/review.md").writeText("# Review Summary")
        val (worked, fresh) = twoCopies()
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        var ended: ((UUID, Boolean) -> Unit)? = null
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            ended = it.arguments[1] as (UUID, Boolean) -> Unit
            true
        }
        prReviewMonitorService.checkTaskReview(worked)
        fresh.jiraLabels = "AI"

        ended!!(fresh.id!!, true)

        assertThat(fresh.repoTargets.single().reviewDocGenerated).isTrue()
        assertThat(fresh.jiraLabels).isEqualTo("AI")
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Which tasks a pass reads, and when
    // ──────────────────────────────────────────────────────────────────────

    @Test
    fun `a pass reads the ids of the watched tasks, not every task, and loads each one when its turn comes`() {
        val first = handoffTask(DeliveryPhase.REVIEW)
        val second = makeTaskWithId(issueKey = "ACME-11")
        second.repoTargets.add(
            DeliveryRepoTarget(
                taskId = second.id!!,
                repo = "listener",
                branch = "ACME-11-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/listener/pull/12",
            ),
        )
        `when`(gitHubClient.approvalLogins("acme-org", "listener", 12)).thenReturn(emptyList())
        `when`(gitHubClient.getPrReviewComments("acme-org", "listener", 12)).thenReturn(emptyList())
        `when`(taskRepository.findIdsUnderReviewWatch()).thenReturn(listOf(first.id!!, second.id!!))
        val events = mutableListOf<String>()
        `when`(taskRepository.findById(first.id!!)).thenAnswer {
            events += "load ACME-10"
            Optional.of(first)
        }
        `when`(taskRepository.findById(second.id!!)).thenAnswer {
            events += "load ACME-11"
            Optional.of(second)
        }
        `when`(gitHubClient.getPr(anyString(), anyString(), anyInt())).thenAnswer {
            events += "read ${it.arguments[1]}"
            githubPr(merged = false, state = "open", number = it.getArgument(2))
        }

        prReviewMonitorService.checkActiveReviews()

        verify(taskRepository, never()).findAll()
        assertThat(events.first()).isEqualTo("load ACME-10")
        assertThat(events.indexOf("load ACME-11")).isGreaterThan(events.indexOf("read backend"))
        assertThat(events).contains("read listener")
    }

    @Test
    fun `a task closed before its turn came is left alone`() {
        val task = handoffTask(DeliveryPhase.DONE)
        `when`(taskRepository.findIdsUnderReviewWatch()).thenReturn(listOf(task.id!!))

        prReviewMonitorService.checkActiveReviews()

        verify(gitHubClient, never()).getPr(anyString(), anyString(), anyInt())
    }

    // ──────────────────────────────────────────────────────────────────────
    // Refresh — the card's button re-reads approvals and PR Info now
    // ──────────────────────────────────────────────────────────────────────

    private fun unwatchedPrTask(watched: Boolean = false): Pair<DeliveryTask, DeliveryRepoTarget> {
        val task = makeTaskWithId(phase = DeliveryPhase.TESTING)
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = watched,
                prUrl = "https://github.com/org/backend/pull/99",
            )
        task.repoTargets.add(target)
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task to target
    }

    // ── PR Info of the pull requests the monitor no longer watches ─────────────

    /** A pull request merged after QA started used to say OPEN until somebody pressed Refresh. */
    @Test
    fun `the PR Info pass reads a pull request the monitor no longer watches, and nothing but its PR Info`() {
        val (task, target) = unwatchedPrTask()
        `when`(taskRepository.findIdsWithUnwatchedOpenPrs()).thenReturn(listOf(task.id!!))
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenReturn(githubPr(merged = true, state = "closed", number = 99))

        prReviewMonitorService.refreshUnwatchedPrInfo()

        assertThat(target.prState).isEqualTo("MERGED")
        assertThat(target.lastReviewCheck).isNotNull()
        assertThat(target.reviewMonitorActive).isFalse()
        verify(gitHubClient, never()).approvalLogins(anyString(), anyString(), anyInt())
        verifyNoInteractions(jiraClient, phaseExecutor, reviewHandoffService, externalAgentDispatchService)
    }

    @Test
    fun `the PR Info pass leaves a watched pull request to the review pass, and one seen merged alone`() {
        val (task, unwatched) = unwatchedPrTask()
        val watched =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "listener",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/listener/pull/7",
            )
        val merged =
            DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ACME-10-AI", prUrl = "https://github.com/org/web/pull/5")
                .apply { prState = "MERGED" }
        task.repoTargets.addAll(listOf(watched, merged))
        `when`(taskRepository.findIdsWithUnwatchedOpenPrs()).thenReturn(listOf(task.id!!))
        `when`(
            gitHubClient.getPr("acme-org", "backend", 99),
        ).thenReturn(githubPr(merged = false, state = "open", mergeable = true, number = 99))

        prReviewMonitorService.refreshUnwatchedPrInfo()

        assertThat(unwatched.prState).isEqualTo("OPEN")
        verify(gitHubClient, never()).getPr("acme-org", "listener", 7)
        verify(gitHubClient, never()).getPr("acme-org", "web", 5)
    }

    @Test
    fun `a task the PR Info pass cannot read does not cost the others their read`() {
        val broken = makeTaskWithId(phase = DeliveryPhase.TESTING, issueKey = "ACME-11")
        `when`(taskRepository.findById(broken.id!!)).thenThrow(RuntimeException("db hiccup"))
        val (task, target) = unwatchedPrTask()
        `when`(taskRepository.findIdsWithUnwatchedOpenPrs()).thenReturn(listOf(broken.id!!, task.id!!))
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenReturn(githubPr(merged = true, state = "closed", number = 99))

        prReviewMonitorService.refreshUnwatchedPrInfo()

        assertThat(target.prState).isEqualTo("MERGED")
    }

    @Test
    fun `Refresh re-reads approvals and PR Info, whether the monitor watches the pull request or not`() {
        val (task, target) = unwatchedPrTask()
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice"))
        `when`(
            gitHubClient.getPr("acme-org", "backend", 99),
        ).thenReturn(githubPr(merged = false, state = "open", mergeable = true, number = 99))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-10-AI")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.countUnresolvedReviewThreads("acme-org", "backend", 99)).thenReturn(0)

        val problems = prReviewMonitorService.refreshPrStatus(task.id!!)

        assertThat(problems).isEmpty()
        assertThat(target.approvalCount).isEqualTo(1)
        assertThat(target.prState).isEqualTo("OPEN")
        assertThat(target.prConflicts).isFalse()
        assertThat(target.prUnresolvedThreads).isEqualTo(0)
        assertThat(target.prCiState).isEqualTo("SUCCESS")
        // Reads only: whether the monitor watches this pull request is the monitor's business.
        assertThat(target.reviewMonitorActive).isFalse()
    }

    @Test
    fun `Refresh names the read that failed and keeps the rest`() {
        val (task, target) = unwatchedPrTask()
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        `when`(
            gitHubClient.getPr("acme-org", "backend", 99),
        ).thenReturn(githubPr(merged = false, state = "open", mergeable = true, number = 99))
        `when`(gitHubClient.getCiState(anyString(), anyString(), anyString())).thenThrow(RuntimeException("502 Bad Gateway"))
        `when`(gitHubClient.countUnresolvedReviewThreads("acme-org", "backend", 99)).thenReturn(3)

        val problems = prReviewMonitorService.refreshPrStatus(task.id!!)

        assertThat(problems).containsExactly("backend PR #99: could not read CI: 502 Bad Gateway")
        assertThat(target.prCiState).isNull()
        assertThat(target.prUnresolvedThreads).isEqualTo(3)
    }

    @Test
    fun `Refresh keeps going when the pull request itself cannot be read`() {
        val (task, target) = unwatchedPrTask()
        target.prState = "OPEN"
        target.prCiState = "SUCCESS"
        target.prUnresolvedThreads = 2
        target.prConflicts = false
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice"))
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenThrow(RuntimeException("502 Bad Gateway"))

        val problems = prReviewMonitorService.refreshPrStatus(task.id!!)

        assertThat(problems).containsExactly("backend PR #99: could not read the pull request: 502 Bad Gateway")
        assertThat(target.prState).isNull()
        assertThat(target.prConflicts).isNull()
        assertThat(target.prUnresolvedThreads).isNull()
        assertThat(target.prCiState).isNull()
        assertThat(target.approvalCount).isEqualTo(1)
        assertThat(target.lastReviewCheck).isNotNull()
        verify(gitHubClient, never()).getCiState(anyString(), anyString(), anyString())
        verify(gitHubClient, never()).countUnresolvedReviewThreads(anyString(), anyString(), anyInt())
    }

    @Test
    fun `Refresh leaves the monitor's watch alone, even on a merged pull request`() {
        val (task, target) = unwatchedPrTask(watched = true)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenReturn(githubPr(merged = true, state = "closed", number = 99))

        val problems = prReviewMonitorService.refreshPrStatus(task.id!!)

        assertThat(problems).isEmpty()
        assertThat(target.prState).isEqualTo("MERGED")
        assertThat(target.reviewMonitorActive).isTrue()
        assertThat(target.approvalCount).isEqualTo(2)
        verifyNoInteractions(jiraClient, phaseExecutor, reviewHandoffService, externalAgentDispatchService)
    }

    /** The reads take seconds: what they found goes onto the task as it is once they are done, and nothing else does. */
    @Test
    fun `Refresh writes what it read onto the task as it is once GitHub has answered`() {
        val (loaded, _) = unwatchedPrTask()
        val now = makeTaskWithId(phase = DeliveryPhase.TESTING)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(now, loaded.id)
        now.phaseStatus = PhaseStatus.FAILED
        val nowTarget =
            DeliveryRepoTarget(taskId = loaded.id!!, repo = "backend", branch = "ACME-10-AI", prUrl = "https://github.com/org/backend/pull/99")
        now.repoTargets.add(nowTarget)
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice"))
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenAnswer {
            // Somebody stopped the task while GitHub answered.
            `when`(taskRepository.findById(loaded.id!!)).thenReturn(Optional.of(now))
            githubPr(merged = true, state = "closed", number = 99)
        }

        prReviewMonitorService.refreshPrStatus(loaded.id!!)

        assertThat(nowTarget.prState).isEqualTo("MERGED")
        assertThat(nowTarget.approvalCount).isEqualTo(1)
        assertThat(now.phaseStatus).describedAs("the Stop stands").isEqualTo(PhaseStatus.FAILED)
    }

    @Test
    fun `Refresh's own problem for a failed approvals read is named and capped like every other`() {
        val (task, target) = unwatchedPrTask()
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenThrow(RuntimeException("502 Bad Gateway"))
        `when`(
            gitHubClient.getPr("acme-org", "backend", 99),
        ).thenReturn(githubPr(merged = false, state = "open", mergeable = true, number = 99))
        `when`(gitHubClient.getCiState("acme-org", "backend", "ACME-10-AI")).thenReturn(CiState.SUCCESS)
        `when`(gitHubClient.countUnresolvedReviewThreads("acme-org", "backend", 99)).thenReturn(0)

        val problems = prReviewMonitorService.refreshPrStatus(task.id!!)

        assertThat(problems).containsExactly("backend PR #99: could not read the approvals: 502 Bad Gateway")
        assertThat(target.prState).isEqualTo("OPEN")
        assertThat(target.prCiState).isEqualTo("SUCCESS")
        assertThat(target.lastReviewCheck).describedAs("the pull request itself was read").isNotNull()
    }

    // ──────────────────────────────────────────────────────────────────────
    // A start being prepared holds the task's slot before its session exists
    // ──────────────────────────────────────────────────────────────────────
    // An accepted start is RUNNING, with its marker, and holds the task's session slot while a worker prepares it — Jira,
    // the worktrees, the documents. No session runs yet, so isSessionActive calls the task free; isBusy does not. Under such
    // a start the monitor prepares no worktree, starts no session and moves nothing out of REVIEW.

    /**
     * [task] as an accepted start leaves it while a worker prepares it: RUNNING, its marker set, its slot held, and no
     * session yet.
     */
    private fun startBeingPrepared(task: DeliveryTask) {
        task.phaseStatus = PhaseStatus.RUNNING
        task.startRequestedAt = Instant.now()
        `when`(agentSessionManager.isBusy(task.id!!)).thenReturn(true)
        `when`(agentSessionManager.isSessionActive(task.id!!)).thenReturn(false)
    }

    /** Worktrees on: what these tests check is whether one is prepared — pulled, with the base merged in — at all. */
    private fun worktreesOn() {
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        `when`(workspaceManager.prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java)))
            .thenReturn("worktrees/backend")
    }

    private fun verifyNoWorktreePrepared() {
        verify(workspaceManager, never()).prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java))
    }

    private fun verifyNothingStarted() {
        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    @Test
    fun `a start being prepared holds REVIEW however many approvals landed`() {
        val (task, _) = taskReadyToAdvance()
        startBeingPrepared(task)

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        verify(jiraClient, never()).transitionToStatus("ACME-10", "QUEUED FOR TEST")
    }

    /** A start takes the task's slot first and writes RUNNING after: in between, only the slot says the task is taken. */
    @Test
    fun `nor is a task moved on whose slot a start took after the pass decided, and the log says why`() {
        val (worked, fresh) = readyToMoveOn()
        // Free when the pass began and when it decided to move the task; taken by the time the move is made.
        `when`(agentSessionManager.isBusy(fresh.id!!)).thenReturn(false, false, true)

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(taskLog.textAppendedTo(fresh)).contains("not made", "being started")
        verify(jiraClient, never()).transitionToStatus(anyString(), eqTo("QUEUED FOR TEST"))
    }

    @Test
    fun `new review comments wait for a start being prepared, whose worktree is left alone`() {
        val (task, target) = reviewTaskWithTarget()
        startBeingPrepared(task)
        worktreesOn()
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(reviewComment(1L, "carol", "rename this", "a.kt")))
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        verifyNoWorktreePrepared()
        verifyNothingStarted()
        assertThat(target.reviewCommentsHandled).isEqualTo(0)
    }

    @Test
    fun `nor do they get a session when a start is accepted while the pass reads them`() {
        val (worked, fresh) = twoCopies()
        worktreesOn()
        var accepted = false
        `when`(agentSessionManager.isBusy(fresh.id!!)).thenAnswer { accepted }
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenAnswer {
            fresh.phaseStatus = PhaseStatus.RUNNING
            fresh.startRequestedAt = Instant.now()
            accepted = true
            listOf(reviewComment(1L, "carol", "rename this", "a.kt"))
        }
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(worked)

        verifyNoWorktreePrepared()
        verifyNothingStarted()
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(fresh.repoTargets.single().reviewCommentsHandled).isEqualTo(0)
    }

    @Test
    fun `nor when a start takes the task's slot while their session is being made ready`() {
        val (task, target) = reviewTaskWithTarget()
        var taken = false
        `when`(agentSessionManager.isBusy(task.id!!)).thenAnswer { taken }
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(reviewComment(1L, "carol", "rename this", "a.kt")))
        // The prompt's scope block reads the pull request's files: the last read before the session would start.
        `when`(gitHubClient.listPrFiles("acme-org", "backend", 99)).thenAnswer {
            taken = true
            emptyList<String>()
        }
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        verifyNothingStarted()
        assertThat(target.reviewCommentsHandled).isEqualTo(0)
    }

    @Test
    fun `a red build waits for a start being prepared, whose worktree is left alone`() {
        ciFixEnabled()
        worktreesOn()
        // The pass loaded the task before the start was accepted.
        val (worked, fresh) = twoCopies()
        startBeingPrepared(fresh)
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        assertThat(prReviewMonitorService.maybeFixFailingCi(worked, worked.repoTargets.single(), "acme-org", CiState.FAILURE)).isFalse()

        verifyNoWorktreePrepared()
        verifyNothingStarted()
    }

    @Test
    fun `a review summary waits for a start that took the slot after the pass decided`() {
        worktreesOn()
        val task = approvedReviewTask()
        // Free when the pass began and when it decided the summary was due; taken before the summary's worktree is prepared.
        `when`(agentSessionManager.isBusy(task.id!!)).thenReturn(false, false, true)
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        verifyNoWorktreePrepared()
        verifyNothingStarted()
        assertThat(task.repoTargets.single().reviewDocAttempts).isEqualTo(0)
        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
    }

    @Test
    fun `the end of a CI fix leaves running a task whose start is being prepared`() {
        ciFixEnabled()
        val (worked, fresh) = twoCopies()
        var ended: ((UUID, Boolean) -> Unit)? = null
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            ended = it.arguments[1] as (UUID, Boolean) -> Unit
            true
        }
        assertThat(prReviewMonitorService.maybeFixFailingCi(worked, worked.repoTargets.single(), "acme-org", CiState.FAILURE)).isTrue()
        // A start of the phase is accepted before the fix's end is handled. That end still holds the fix's slot, so the slot
        // cannot tell the start apart; its marker can.
        startBeingPrepared(fresh)

        ended!!(fresh.id!!, true)

        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(fresh.startRequestedAt).isNotNull()
        verify(taskRepository, never()).save(anyOfType(DeliveryTask::class.java))
    }

    // ──────────────────────────────────────────────────────────────────────
    // Only a phase waiting for approval is the monitor's to work on or move on
    // ──────────────────────────────────────────────────────────────────────
    // A Stop leaves the phase FAILED, and a pass held the task as it is now to the task as the pass found it: FAILED then,
    // FAILED now, so nothing seemed to have changed. A stopped REVIEW got comment sessions, CI fixes and summaries, and on
    // autopilot was moved on to QA. A phase nobody has started (PENDING) is not the monitor's either: a session there would
    // end it WAITING_APPROVAL without the phase's own work ever running.

    private fun newComment() =
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(reviewComment(1L, "carol", "rename this", "a.kt")))

    @Test
    fun `a stopped REVIEW gets no session for its new comments, and its worktree is left alone`() {
        val (task, target) = reviewTaskWithTarget(PhaseStatus.FAILED)
        worktreesOn()
        newComment()
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        verifyNoWorktreePrepared()
        verifyNothingStarted()
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(target.reviewCommentsHandled).isEqualTo(0)
    }

    @Test
    fun `nor is a round of fixes handed to the agent for a stopped REVIEW`() {
        agentRun()
        val rounds = recordRounds()
        val (task, _) = reviewTaskWithTarget(PhaseStatus.FAILED)
        newComment()

        prReviewMonitorService.checkTaskReview(task)

        assertThat(rounds).isEmpty()
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.FAILED)
    }

    @Test
    fun `nor does a REVIEW nobody has started get a session for its comments`() {
        val (task, _) = reviewTaskWithTarget(PhaseStatus.PENDING)
        worktreesOn()
        newComment()
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        verifyNoWorktreePrepared()
        verifyNothingStarted()
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.PENDING)
    }

    @Test
    fun `a red build on a stopped REVIEW gets no fix`() {
        ciFixEnabled()
        worktreesOn()
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)
        val task = reviewTask(PhaseStatus.FAILED)

        assertThat(prReviewMonitorService.maybeFixFailingCi(task, prTargetOf(task), "acme-org", CiState.FAILURE)).isFalse()

        verifyNoWorktreePrepared()
        verifyNothingStarted()
    }

    @Test
    fun `nor does one on an agent's stopped REVIEW become a round`() {
        ciFixEnabled()
        agentRun()
        val rounds = recordRounds()
        `when`(gitHubClient.getBranchSha("acme-org", "backend", "ACME-9-AI-x")).thenReturn("abc123")
        val task = reviewTask(PhaseStatus.FAILED)

        assertThat(prReviewMonitorService.maybeFixFailingCi(task, prTargetOf(task), "acme-org", CiState.FAILURE)).isFalse()
        assertThat(rounds).isEmpty()
    }

    @Test
    fun `an approved REVIEW that was stopped gets no review summary and is not moved on`() {
        worktreesOn()
        val task = approvedReviewTask(PhaseStatus.FAILED).apply { autopilot = true }
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)

        prReviewMonitorService.checkTaskReview(task)

        verifyNoWorktreePrepared()
        verifyNothingStarted()
        assertThat(task.repoTargets.single().reviewDocAttempts).isEqualTo(0)
        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        verify(jiraClient, never()).transitionToStatus(anyString(), eqTo("QUEUED FOR TEST"))
    }

    @Test
    fun `nor is the deterministic summary filed for an agent's stopped REVIEW`() {
        agentRun()
        val task = approvedReviewTask(PhaseStatus.FAILED)

        prReviewMonitorService.checkTaskReview(task)

        verify(agentDocumentWriter, never()).writeOnPushedBranch(
            anyOfType(DeliveryTask::class.java),
            anyOfType(DeliveryPhase::class.java),
            ArgumentMatchers.anyList(),
            ArgumentMatchers.anyList(),
        )
        assertThat(task.repoTargets.single().reviewDocGenerated).isFalse()
    }

    @Test
    fun `a stopped REVIEW whose summary is in is not moved on to QA, and the approvals still land`() {
        val (worked, fresh) = readyToMoveOn()
        worked.phaseStatus = PhaseStatus.FAILED
        fresh.phaseStatus = PhaseStatus.FAILED

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(fresh.repoTargets.single().approvalCount).isEqualTo(2)
        verify(jiraClient, never()).transitionToStatus(anyString(), eqTo("QUEUED FOR TEST"))
    }

    @Test
    fun `nor is a REVIEW nobody has started moved on`() {
        val (worked, fresh) = readyToMoveOn()
        worked.phaseStatus = PhaseStatus.PENDING
        fresh.phaseStatus = PhaseStatus.PENDING

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(fresh.phaseStatus).isEqualTo(PhaseStatus.PENDING)
    }

    /**
     * The pass's own round on one repository sets the task RUNNING: that is no reason to hold back the next repository's
     * comments in the same pass — an agent takes one round per repository at a time, and both can be out at once.
     */
    @Test
    fun `the round a pass hands out on one repository does not hold back the next one's`() {
        agentRun()
        val rounds = recordRounds()
        val task = makeTaskWithId()
        listOf("backend" to 99, "web" to 12).forEach { (repo, pr) ->
            task.repoTargets.add(
                DeliveryRepoTarget(
                    taskId = task.id!!,
                    repo = repo,
                    branch = "ACME-10-AI",
                    reviewMonitorActive = true,
                    prUrl = "https://github.com/org/$repo/pull/$pr",
                ),
            )
            `when`(gitHubClient.approvalLogins("acme-org", repo, pr)).thenReturn(emptyList())
            `when`(gitHubClient.getPrReviewComments("acme-org", repo, pr))
                .thenReturn(listOf(reviewComment(pr.toLong(), "carol", "rename this in $repo", "a.kt")))
        }

        prReviewMonitorService.checkTaskReview(task)

        assertThat(rounds.map { it.comments!!.single()["body"] }).containsExactly("rename this in backend", "rename this in web")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
    }

    // ──────────────────────────────────────────────────────────────────────
    // Nothing starts between two repositories of a local phase
    // ──────────────────────────────────────────────────────────────────────
    // A local phase runs a session per repository and waits for approval after each one while its end is wrapped up — the
    // docs pushed, the pull request read, Jira told — before the next repository's session starts. A session the monitor
    // started in between took the slot that start needs: the hand-over refused, and the rest of the phase never ran.

    /**
     * A local [phase] of two repositories, waiting for approval with its index on [currentRepoIndex] — 0 is the first of
     * the two, so another one is to come — and the last session's last word [endedAgo] ago (null: never recorded). The
     * first repository's pull request is watched; the second has none yet.
     */
    private fun betweenRepositories(
        endedAgo: Duration?,
        phase: DeliveryPhase = DeliveryPhase.IMPLEMENT,
        currentRepoIndex: Int = 0,
    ): Pair<DeliveryTask, DeliveryRepoTarget> {
        val task = makeTaskWithId(phase = phase)
        task.currentRepoIndex = currentRepoIndex
        task.lastActivityAt = endedAgo?.let { Instant.now().minus(it) }
        val watched =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                reviewMonitorActive = true,
                prUrl = "https://github.com/org/backend/pull/99",
            )
        task.repoTargets.add(watched)
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "web", branch = "ACME-10-AI"))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())
        return task to watched
    }

    private fun sessionsStart() {
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenReturn(true)
    }

    private fun verifySessionStarted() {
        verify(phaseExecutor).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    @Test
    fun `new comments get no session while a local phase moves on to its next repository, whose worktree is left alone`() {
        val (task, watched) = betweenRepositories(endedAgo = Duration.ofSeconds(10))
        worktreesOn()
        newComment()
        sessionsStart()

        prReviewMonitorService.checkTaskReview(task)

        verifyNoWorktreePrepared()
        verifyNothingStarted()
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(watched.reviewCommentsHandled).isEqualTo(0)
    }

    @Test
    fun `nor does a red build get a fix between two repositories`() {
        ciFixEnabled()
        worktreesOn()
        sessionsStart()
        val (task, watched) = betweenRepositories(endedAgo = Duration.ofSeconds(10))

        assertThat(prReviewMonitorService.maybeFixFailingCi(task, watched, "acme-org", CiState.FAILURE)).isFalse()

        verifyNoWorktreePrepared()
        verifyNothingStarted()
    }

    @Test
    fun `nor is a local REVIEW moved on to QA between two of its repositories`() {
        val (task, watched) = betweenRepositories(endedAgo = Duration.ofSeconds(10), phase = DeliveryPhase.REVIEW)
        task.autopilot = true
        task.phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.jiraStatus = "In Review"
        watched.reviewDocGenerated = true
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(listOf("alice", "bob"))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(task.phase).isEqualTo(DeliveryPhase.REVIEW)
        verify(jiraClient, never()).transitionToStatus(anyString(), eqTo("QUEUED FOR TEST"))
    }

    /** A restart or a wrap-up that threw leaves the task like this for good: after a while it is no hand-over any more. */
    @Test
    fun `a hand-over that never happened does not hold the monitor back for good`() {
        val (task, _) = betweenRepositories(endedAgo = Duration.ofMinutes(10))
        newComment()
        sessionsStart()

        prReviewMonitorService.checkTaskReview(task)

        verifySessionStarted()
    }

    @Test
    fun `nor does one whose last activity was never recorded`() {
        val (task, _) = betweenRepositories(endedAgo = null)
        newComment()
        sessionsStart()

        prReviewMonitorService.checkTaskReview(task)

        verifySessionStarted()
    }

    @Test
    fun `a phase whose last repository is done is not between repositories`() {
        val (task, _) = betweenRepositories(endedAgo = Duration.ofSeconds(10), currentRepoIndex = 1)
        newComment()
        sessionsStart()

        prReviewMonitorService.checkTaskReview(task)

        verifySessionStarted()
    }

    @Test
    fun `nor is a rework of one of the two repositories`() {
        val (task, _) = betweenRepositories(endedAgo = Duration.ofSeconds(10))
        task.reworkRepos = "backend"
        newComment()
        sessionsStart()

        prReviewMonitorService.checkTaskReview(task)

        verifySessionStarted()
    }

    /** An agent runs the phase whole, and its runs never move the index: index 0 of two is where its task always is. */
    @Test
    fun `an IMPLEMENT an agent ran is not between repositories`() {
        agentRun()
        val rounds = recordRounds()
        val (task, _) = betweenRepositories(endedAgo = Duration.ofSeconds(10))
        `when`(externalAgentDispatchService.lastRunWasExternal(task.id!!, DeliveryPhase.IMPLEMENT)).thenReturn(true)
        newComment()

        prReviewMonitorService.checkTaskReview(task)

        assertThat(rounds).hasSize(1)
    }

    @Test
    fun `nor is a REVIEW whose rounds are the agent's`() {
        agentRun()
        val rounds = recordRounds()
        val (task, _) = betweenRepositories(endedAgo = Duration.ofSeconds(10), phase = DeliveryPhase.REVIEW)
        newComment()

        prReviewMonitorService.checkTaskReview(task)

        assertThat(rounds).hasSize(1)
    }

    @Test
    fun `nor is a QA phase, which has no session per repository`() {
        val (task, _) = betweenRepositories(endedAgo = Duration.ofSeconds(10), phase = DeliveryPhase.PREPARATION)
        newComment()
        sessionsStart()

        prReviewMonitorService.checkTaskReview(task)

        verifySessionStarted()
    }

    /** Decided again on the task as it is once the worktree and the prompt are ready, as every start is. */
    @Test
    fun `comments get no session when the task turns out to be handing over by the time it would start`() {
        val (task, _) = betweenRepositories(endedAgo = null)
        // The pass's copy knew of no session's last word; the task as it is now has one, a few seconds old.
        laterCopyOf(task).apply {
            currentRepoIndex = 0
            lastActivityAt = Instant.now().minusSeconds(5)
        }
        newComment()
        sessionsStart()

        prReviewMonitorService.checkTaskReview(task)

        verifyNothingStarted()
    }

    @Test
    fun `nor is REVIEW moved on to QA when the task turns out to be handing over by the time the move is made`() {
        val (worked, fresh) =
            readyToMoveOn().also { (worked, fresh) ->
                listOf(worked, fresh).forEach { copy ->
                    copy.repoTargets.add(DeliveryRepoTarget(taskId = copy.id!!, repo = "web", branch = "ACME-10-AI"))
                }
            }
        fresh.lastActivityAt = Instant.now().minusSeconds(5)

        prReviewMonitorService.checkTaskReview(worked)

        assertThat(fresh.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(taskLog.textAppendedTo(fresh)).contains("not made", "between")
        verify(jiraClient, never()).transitionToStatus(anyString(), eqTo("QUEUED FOR TEST"))
    }

    // ──────────────────────────────────────────────────────────────────────
    // A person's comment counts as handled once the portal answered it (ACME-18510)
    // ──────────────────────────────────────────────────────────────────────

    private fun portalReply(
        id: Long,
        thread: Long,
    ) = GitHubReviewComment(
        id = id,
        user = "CruiseDeveloper",
        body = "Answer: it stays ${PortalReplies.MARKER}",
        path = "src/Foo.kt",
        createdAt = "2026-01-01T00:00:05Z",
        inReplyToId = thread,
    )

    /** Stubs a session start; the returned function hands back the end-of-session callback once a session started. */
    private fun sessionEnd(onStart: (ExecutionSpec) -> Unit = {}): () -> ((UUID, Boolean) -> Unit) {
        var callback: ((UUID, Boolean) -> Unit)? = null
        `when`(phaseExecutor.startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())).thenAnswer {
            onStart(it.arguments[0] as ExecutionSpec)
            @Suppress("UNCHECKED_CAST")
            callback = it.arguments[1] as (UUID, Boolean) -> Unit
            true
        }
        return { callback!! }
    }

    /** The copy the session's end writes on, carrying what the target had when the session was handed its comments. */
    private fun freshTargetOf(
        task: DeliveryTask,
        from: DeliveryRepoTarget,
    ): DeliveryRepoTarget =
        laterCopyOf(task).repoTargets.single().also {
            it.reviewCommentsHandled = from.reviewCommentsHandled
            it.reviewHandledCommentIds = from.reviewHandledCommentIds
            it.reviewOwedCommentIds = from.reviewOwedCommentIds
        }

    @Test
    fun `a person's comment the session did not answer is owed`() {
        val (task, target) = reviewTaskWithTarget()
        val rename = reviewComment(id = 2L, user = "alice", body = "please rename", path = "src/Foo.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename))
        val end = sessionEnd()
        val fresh = freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)
        end().invoke(task.id!!, true)

        assertThat(fresh.reviewCommentsHandled).isEqualTo(1)
        assertThat(fresh.reviewOwedCommentIds).isEqualTo("2")
        assertThat(taskLog.textAppendedTo(task)).contains("no reply", "handed out again")
        verify(gitHubClient, never()).replyToReviewComment(anyString(), anyString(), anyInt(), ArgumentMatchers.anyLong(), anyString())
    }

    @Test
    fun `a comment answered in its thread owes nothing`() {
        val (task, target) = reviewTaskWithTarget()
        val rename = reviewComment(id = 2L, user = "alice", body = "please rename", path = "src/Foo.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename))
        val end = sessionEnd()
        val fresh = freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename, portalReply(3L, thread = 2L)))
        end().invoke(task.id!!, true)

        assertThat(fresh.reviewOwedCommentIds).isNull()
    }

    @Test
    fun `a bot's comment left without a reply is not owed`() {
        `when`(deliverySettingsResolver.botLogins()).thenReturn(setOf("helper-bot"))
        val (task, target) = reviewTaskWithTarget()
        val bot = reviewComment(id = 2L, user = "helper-bot", body = "consider a null check", path = "src/Foo.kt")
        val rename = reviewComment(id = 3L, user = "alice", body = "please rename", path = "src/Foo.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(bot, rename))
        val end = sessionEnd()
        val fresh = freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)
        end().invoke(task.id!!, true)

        assertThat(fresh.reviewOwedCommentIds).isEqualTo("3")
    }

    @Test
    fun `an owed comment is handed out again, labelled as still unanswered`() {
        val (task, target) = reviewTaskWithTarget()
        target.reviewCommentsHandled = 1
        target.reviewOwedCommentIds = "2"
        val rename = reviewComment(id = 2L, user = "alice", body = "please rename", path = "src/Foo.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename))
        var prompt: String? = null
        sessionEnd { prompt = it.prompt }
        freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)

        assertThat(prompt).contains("please rename", "[id=2, kind=inline, thread=2, author=alice (human), ADVISORY, STILL UNANSWERED]")
    }

    /** A pass only reads what is owed: it is written where a session ends, so no pass can write an older answer over a newer one. */
    @Test
    fun `an owed comment answered meanwhile is not handed out again`() {
        val (task, target) = reviewTaskWithTarget()
        target.reviewCommentsHandled = 2
        target.reviewOwedCommentIds = "2"
        val rename = reviewComment(id = 2L, user = "alice", body = "please rename", path = "src/Foo.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename, portalReply(3L, thread = 2L)))
        freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)

        verify(phaseExecutor, never()).startForTask(anyOfType(ExecutionSpec::class.java), anySessionCallback())
    }

    /** Counted per comment: the second session is the owed comment's, not the new one's — its first miss only makes it owed. */
    @Test
    fun `a new comment left unanswered beside an owed one is owed, not given up on`() {
        val (task, target) = reviewTaskWithTarget()
        target.reviewCommentsHandled = 1
        target.reviewOwedCommentIds = "2"
        val rename = reviewComment(id = 2L, user = "alice", body = "please rename", path = "src/Foo.kt")
        val split = reviewComment(id = 5L, user = "bob", body = "split this", path = "src/Bar.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename, split))
        val end = sessionEnd()
        val fresh = freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename, split, portalReply(6L, thread = 2L)))
        end().invoke(task.id!!, true)

        assertThat(fresh.reviewOwedCommentIds).isEqualTo("5")
        verify(gitHubClient, never()).replyToReviewComment(anyString(), anyString(), anyInt(), ArgumentMatchers.anyLong(), anyString())
    }

    @Test
    fun `the second session that leaves a person unanswered gives up and says so on the thread`() {
        val (task, target) = reviewTaskWithTarget()
        target.reviewCommentsHandled = 1
        target.reviewOwedCommentIds = "2"
        val rename = reviewComment(id = 2L, user = "alice", body = "please rename", path = "src/Foo.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename))
        val end = sessionEnd()
        val fresh = freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)
        end().invoke(task.id!!, true)

        verify(gitHubClient).replyToReviewComment("acme-org", "backend", 99, 2L, PortalReplies.givingUp("alice"))
        assertThat(fresh.reviewOwedCommentIds).isNull()
        assertThat(taskLog.textAppendedTo(task)).contains("left for a person", "the pull request says so")
    }

    @Test
    fun `a review summary nobody answered is given up on in the conversation`() {
        val (task, target) = reviewTaskWithTarget()
        target.reviewCommentsHandled = 1
        target.reviewOwedCommentIds = "2"
        val summary = reviewComment(id = 2L, user = "alice", body = "please split this method", path = null)
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(summary))
        val end = sessionEnd()
        freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)
        end().invoke(task.id!!, true)

        verify(gitHubClient).commentOnPullRequest(
            "acme-org",
            "backend",
            99,
            PortalReplies.givingUp("alice", "https://github.com/acme-org/backend/pull/99#pullrequestreview-2"),
        )
    }

    /** A token GitHub refuses must not keep the comment owed: the portal would try to give up on it every pass. */
    @Test
    fun `a give-up GitHub refuses still clears what is owed`() {
        val (task, target) = reviewTaskWithTarget()
        target.reviewCommentsHandled = 1
        target.reviewOwedCommentIds = "2"
        val rename = reviewComment(id = 2L, user = "alice", body = "please rename", path = "src/Foo.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename))
        doThrow(
            RuntimeException("403"),
        ).`when`(gitHubClient).replyToReviewComment("acme-org", "backend", 99, 2L, PortalReplies.givingUp("alice"))
        val end = sessionEnd()
        val fresh = freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)
        end().invoke(task.id!!, true)

        assertThat(fresh.reviewOwedCommentIds).isNull()
        assertThat(taskLog.textAppendedTo(task)).contains("left for a person", "telling them on the pull request failed: 403")
    }

    /** Fail open: a read that fails after the session leaves things as they always were — the comments count as handled. */
    @Test
    fun `a read that fails after the session owes nothing new`() {
        val (task, target) = reviewTaskWithTarget()
        val rename = reviewComment(id = 2L, user = "alice", body = "please rename", path = "src/Foo.kt")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(rename))
        val end = sessionEnd()
        val fresh = freshTargetOf(task, target)

        prReviewMonitorService.checkTaskReview(task)
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenThrow(RuntimeException("502"))
        end().invoke(task.id!!, true)

        assertThat(fresh.reviewCommentsHandled).isEqualTo(1)
        assertThat(fresh.reviewOwedCommentIds).isNull()
    }

    /** GitHub takes a reply only on a thread's first comment: a follow-up ("Any feedback?") is answered there. */
    @Test
    fun `an inline comment carries its thread into the prompt and the reply goes there`() {
        val (task, _) = reviewTaskWithTarget()
        val first = reviewComment(id = 4L, user = "bob", body = "rename this", path = "src/Foo.kt")
        val followUp = GitHubReviewComment(5L, "alice", "Any feedback?", "src/Foo.kt", "2026-01-01T00:00:01Z", inReplyToId = 4L)
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(listOf(first, followUp))
        var prompt: String? = null
        sessionEnd { prompt = it.prompt }

        prReviewMonitorService.checkTaskReview(task)

        assertThat(prompt).contains("id=5, kind=inline, thread=4", "id=4, kind=inline, thread=4", "/comments/<thread>/replies")
    }

    @Test
    fun `a start-over forgets the answers owed on the old code`() {
        val (task, target) = reviewTaskWithTarget()
        target.reviewOwedCommentIds = "2"
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.markAllCommentsHandled(task, target)

        assertThat(target.reviewOwedCommentIds).isNull()
    }

    // ──────────────────────────────────────────────────────────────────────
    // Comments are known by id: a deletion shifts nothing, and a pull request watched before the ids takes its count's
    // word once
    // ──────────────────────────────────────────────────────────────────────

    /** [target] after [counted] comments were handled, [kept] its ids; answers the task as the pass's writes find it. */
    private fun handledSoFar(
        task: DeliveryTask,
        target: DeliveryRepoTarget,
        counted: Int,
        kept: String?,
    ): DeliveryTask {
        target.reviewCommentsHandled = counted
        target.reviewHandledCommentIds = kept
        return laterCopyOf(task).also { now ->
            now.repoTargets.single().reviewCommentsHandled = counted
            now.repoTargets.single().reviewHandledCommentIds = kept
        }
    }

    private fun comment(
        id: Long,
        user: String,
        body: String,
        at: String = "2026-01-01T00:00:0${id}Z",
    ) = GitHubReviewComment(id = id, user = user, body = body, path = "src/Foo.kt", createdAt = at)

    /** A flags mock that stands every flag it is asked to raise, as a first raise does. */
    private fun raisingFlags(): NeedsHumanFlagsService =
        mock(NeedsHumanFlagsService::class.java) { invocation ->
            if (invocation.method.name == "raise") true else Mockito.RETURNS_DEFAULTS.answer(invocation)
        }

    /** Alice asked twice and Cruise answered twice — two rounds — and she asks once more. */
    private fun twoRoundsAndANewQuestion(): Pair<DeliveryTask, DeliveryRepoTarget> {
        val (task, target) = reviewTaskWithTarget()
        handledSoFar(task, target, counted = 4, kept = "1,2,3,4")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(
                comment(1L, "alice", "rename this"),
                comment(2L, "cruise", "Fixed in abc1234: renamed\n${PortalReplies.MARKER}"),
                comment(3L, "alice", "and add a test"),
                comment(4L, "cruise", "Fixed in def5678: test added\n${PortalReplies.MARKER}"),
                comment(5L, "alice", "one more nit"),
            ),
        )
        return task to target
    }

    @Test
    fun `a pull request that had every review round it may starts no new one, stops the task and says so on the pull request`() {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.REVIEW_ROUNDS_MAX, ReviewRoundLimit.DEFAULT_MAX)).thenReturn(2)
        val flags = raisingFlags()
        val limited = monitor(needsHuman = flags, roundLimit = ReviewRoundLimit(deliverySettingsResolver, flags, gitHubClient))
        val (task, _) = twoRoundsAndANewQuestion()
        var prompt: String? = null
        sessionEnd { prompt = it.prompt }

        limited.checkTaskReview(task)

        assertThat(prompt).describedAs("no session for the third round").isNull()
        val raised =
            Mockito
                .mockingDetails(flags)
                .invocations
                .single { it.method.name == "raise" }
                .arguments
        assertThat(raised.drop(1)).containsExactly(
            NeedsHumanReason.REVIEW_ROUND_LIMIT,
            "backend #99 has had 2 of its 2 review rounds; its new comments wait for a person.",
            ReviewRoundLimit.RAISED_BY,
            "backend",
            99,
            false,
        )
        verify(gitHubClient).commentOnPullRequest("acme-org", "backend", 99, ReviewRoundLimit.notice(2, 2))
    }

    @Test
    fun `the growth guard weighs how many files the pull request changes, as its read says`() {
        val guard = mock(PrGrowthGuard::class.java)
        val watched = monitor(growthGuard = guard)
        val (task, _) = reviewTaskWithTarget()
        val open = githubPr(merged = false, state = "open", number = 99).copy(changedFiles = 12)
        `when`(gitHubClient.getPr("acme-org", "backend", 99)).thenReturn(open)

        watched.checkTaskReview(task)

        verify(guard).check(task, "acme-org", "backend", 99, 12)
    }

    @Test
    fun `in Review the bots' moment is checked with the pass's pull requests, and only while the issue may move`() {
        val botsDone = mock(ReviewBotsDone::class.java)
        val (task, target) = reviewTaskWithTarget()

        monitor(botsDone = botsDone).checkTaskReview(task)
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        monitor(botsDone = botsDone).checkTaskReview(task)

        val checks = Mockito.mockingDetails(botsDone).invocations.filter { it.method.name == "check" }
        assertThat(checks).hasSize(1)
        assertThat(checks.single().arguments.take(4)).containsExactly(task, "acme-org", listOf(target), false)
    }

    @Test
    fun `what a person wrote when they let Cruise go on reaches the next round's agent`() {
        val flags: NeedsHumanFlagsService =
            mock(NeedsHumanFlagsService::class.java) { invocation ->
                if (invocation.method.name ==
                    "continueNotes"
                ) {
                    listOf("Keep the new client: the plan missed it")
                } else {
                    Mockito.RETURNS_DEFAULTS.answer(invocation)
                }
            }
        val noted = monitor(needsHuman = flags)
        val (task, _) = twoRoundsAndANewQuestion()
        var prompt: String? = null
        sessionEnd { prompt = it.prompt }

        noted.checkTaskReview(task)

        assertThat(
            prompt,
        ).contains("A PERSON LET CRUISE GO ON PAST A STOP OF THIS TASK, AND NOTED").contains("- Keep the new client: the plan missed it")
    }

    @Test
    fun `under the limit every reply is asked to say which round it is`() {
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.REVIEW_ROUNDS_MAX, ReviewRoundLimit.DEFAULT_MAX)).thenReturn(3)
        val flags = raisingFlags()
        val limited = monitor(needsHuman = flags, roundLimit = ReviewRoundLimit(deliverySettingsResolver, flags, gitHubClient))
        val (task, _) = twoRoundsAndANewQuestion()
        var prompt: String? = null
        sessionEnd { prompt = it.prompt }

        limited.checkTaskReview(task)

        assertThat(prompt).contains("Put the line `Review round 3 of 3` at the end of every reply")
        assertThat(Mockito.mockingDetails(flags).invocations.none { it.method.name == "raise" }).isTrue()
        assertThat(Mockito.mockingDetails(flags).invocations.count { it.method.name == "roundLimitsPassed" })
            .describedAs("the rounds a pull request may have are read once a pass")
            .isEqualTo(1)
    }

    @Test
    fun `a comment posted after an older one was deleted is handed to a session`() {
        val (task, target) = reviewTaskWithTarget()
        handledSoFar(task, target, counted = 2, kept = "1,2")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(comment(2L, "alice", "rename this"), comment(3L, "bob", "and add a test")))
        var prompt: String? = null
        sessionEnd { prompt = it.prompt }

        prReviewMonitorService.checkTaskReview(task)

        assertThat(prompt).contains("[id=3,").doesNotContain("[id=2,")
    }

    /** A review submitted late carries a comment written before the last one handled: it sorts among the handled ones. */
    @Test
    fun `comments already handled are not handed out again when an older one comes in late`() {
        val (task, target) = reviewTaskWithTarget()
        handledSoFar(task, target, counted = 2, kept = "1,3")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(
                comment(1L, "alice", "rename this", at = "2026-01-01T00:00:01Z"),
                comment(5L, "dave", "this name is wrong too", at = "2026-01-01T00:00:02Z"),
                comment(3L, "bob", "and add a test", at = "2026-01-01T00:00:03Z"),
            ),
        )
        var prompt: String? = null
        sessionEnd { prompt = it.prompt }

        prReviewMonitorService.checkTaskReview(task)

        assertThat(prompt).contains("[id=5,").doesNotContain("[id=1,", "[id=3,")
    }

    /**
     * Watched since before the ids: the two comments the count counted are handled and the one posted past it is new, and
     * that is kept — so a comment deleted after it shifts nothing. A bot's comments, so that none is owed an answer.
     */
    @Test
    fun `a pull request watched before the ids takes its count's word once, and a deletion after it skips nothing`() {
        `when`(deliverySettingsResolver.botLogins()).thenReturn(setOf("review-bot"))
        val (task, target) = reviewTaskWithTarget()
        val now = handledSoFar(task, target, counted = 2, kept = null)
        val second = comment(2L, "review-bot", "consider a guard here")
        val third = comment(3L, "review-bot", "consider a null check")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99)).thenReturn(
            listOf(comment(1L, "review-bot", "consider a rename"), second, third),
            listOf(second, third, comment(4L, "review-bot", "consider a test for it")),
        )
        val prompts = mutableListOf<String>()
        val end = sessionEnd { prompts += it.prompt }

        prReviewMonitorService.checkTaskReview(task)
        val seeded = now.repoTargets.single().reviewHandledCommentIds
        end().invoke(task.id!!, true)
        prReviewMonitorService.checkTaskReview(now)

        assertThat(seeded).describedAs("the two the count counted, kept by the first read").isEqualTo("1,2")
        assertThat(prompts).hasSize(2)
        assertThat(prompts[0]).contains("[id=3,").doesNotContain("[id=1,", "[id=2,")
        assertThat(prompts[1]).contains("[id=4,").doesNotContain("[id=2,", "[id=3,")
        assertThat(now.repoTargets.single().reviewCommentsHandled).describedAs("the count is still written").isEqualTo(3)
    }

    /** The round was queued with comments 1 to 3; 1 was deleted while the agent worked, and 4 came in. */
    @Test
    fun `an agent's round marks what it was queued with, and asks everyone it answered and who wrote since to look again`() {
        val task = makeTaskWithId()
        val target =
            DeliveryRepoTarget(
                taskId = task.id!!,
                repo = "backend",
                branch = "ACME-10-AI",
                prUrl = "https://github.com/org/backend/pull/99",
                reviewCommentsHandled = 1,
                reviewHandledCommentIds = "1",
            )
        task.repoTargets.add(target)
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(comment(2L, "carol", "rename this"), comment(3L, "dave", "and that"), comment(4L, "erin", "and a test")))
        `when`(gitHubClient.approvalLogins("acme-org", "backend", 99)).thenReturn(emptyList())

        prReviewMonitorService.completeExternalRework(task, "backend", 3, listOf(1L, 2L, 3L))

        assertThat(target.reviewHandledCommentIds).isEqualTo("1,2,3")
        assertThat(target.reviewCommentsHandled).isEqualTo(3)
        verify(gitHubClient).requestReviewers("acme-org", "backend", 99, listOf("carol", "dave", "erin"))
    }

    @Test
    fun `after an agent's round, the comment posted during it goes to the agent next, though an older one was deleted`() {
        agentRun()
        val rounds = recordRounds()
        val (task, target) = reviewTaskWithTarget()
        handledSoFar(task, target, counted = 3, kept = "1,2,3")
        `when`(gitHubClient.getPrReviewComments("acme-org", "backend", 99))
            .thenReturn(listOf(comment(2L, "carol", "rename this"), comment(3L, "dave", "and that"), comment(4L, "erin", "and a test")))

        prReviewMonitorService.checkTaskReview(task)

        assertThat(rounds.single().comments!!.map { it["id"] }).containsExactly(4L)
        verify(externalAgentDispatchService).dispatchReviewRound(
            anyOfType(DeliveryTask::class.java),
            anyString(),
            anyString(),
            anyOfType(AgentFeedback::class.java),
            ArgumentMatchers.any(),
            eqTo(listOf(2L, 3L, 4L)),
        )
    }
}
