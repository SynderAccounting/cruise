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
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.JiraHandoverByHandRequest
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
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

@Suppress("UNCHECKED_CAST")
private fun <T> anyType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

/**
 * The phase move behind Approve, Approve & Run Next, the autopilots, a QA agent's verdicts and the Jira-driven close.
 *
 * It ran in one transaction that took the task's row lock with its first statement and held it through the Jira moves,
 * the review hand-off (Jira, then GitHub per repository), the done announcement, the worktree release and, with
 * Approve & Run Next, the next start: every other writer of the task waited that long. The move is one short transaction
 * of its own now, and the slow work after it runs outside any, each part writing only what it changed.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeliveryServiceAdvanceTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(repository) }

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var agentSessionManager: AgentSessionManager

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var gitHubClient: GitHubClient

    @Mock lateinit var deliveryLifecycleService: DeliveryLifecycleService

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var reviewHandoffService: ReviewHandoffService

    @Mock lateinit var jiraHandoverService: JiraHandoverService

    @Mock lateinit var gitHubApproveOnApprovalService: GitHubApproveOnApprovalService

    private val texts =
        JiraHandoverTexts(
            notes = "What to test on top of the ticket:\nNothing to add.\n\nWhat else could be affected:\nNothing to add.",
            migration = "None",
        )

    @TempDir lateinit var reposDir: File

    private val transactions = RecordedTransactions()

    private val held = HeldStarts()

    private lateinit var starts: PhaseStarts

    private lateinit var deliveryService: DeliveryService

    /** What [DeliveryTaskRepository.findById] answers: the task as it is "now". A test swaps it to stand for somebody's write. */
    private var current: DeliveryTask? = null

    @BeforeEach
    fun setUp() {
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(reposDir.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("backend")
        Mockito.lenient().`when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        `when`(repository.findById(anyUuid())).thenAnswer { Optional.ofNullable(current) }
        `when`(repository.save(anyType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }
        // QA may approve every phase, the QA ones included.
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("kate@acme.example", "x", listOf(SimpleGrantedAuthority("ROLE_QA")))
        starts = heldStarts(agentSessionManager, held)
        deliveryService =
            DeliveryService(
                repository,
                jiraClient,
                agentSessionManager,
                gitHubClient,
                deliveryLifecycleService,
                settings,
                Mockito.mock(DeliveryPhasesResolver::class.java),
                workspaceManager,
                Mockito.mock(PhaseDocumentWorkspace::class.java),
                Mockito.mock(DeliveryRepoTargetRepository::class.java),
                RepoTargetTeardownService(gitHubClient, workspaceManager, GitExecutor(), settings),
                noPersonalTokens(),
                troubleRecorder(taskLog = taskLog),
                qaDeployService,
                JiraPhaseContextReader(jiraClient, JiraImageStore(jiraClient, settings), noFigma(), settings, canonicalSourceSettings()),
                reviewHandoffService,
                Mockito.mock(DeliveryBugFixRepository::class.java),
                Mockito.mock(DeliveryBugFixPrRepository::class.java),
                phaseExecutor,
                Mockito.mock(ExternalAgentDispatchService::class.java),
                PhaseExecutorPolicyService(
                    Mockito.mock(DeliverySettingsResolver::class.java),
                    Mockito.mock(DeliveryAgentRepository::class.java),
                ),
                Mockito.mock(PhaseExecutionRepository::class.java),
                Mockito.mock(PhaseDocumentStore::class.java),
                Mockito.mock(DocumentStorageTargets::class.java),
                PhaseTimeline(taskWriter(repository), taskLog),
                taskLog,
                taskWriter(repository, transactions),
                starts,
                jiraHandoverService,
                gitHubApproveOnApprovalService = gitHubApproveOnApprovalService,
            )
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        AuditNote.take()
    }

    /** ACME-70 in [phase] and [status] on one cloned repository with a pull request; what the repository answers until swapped. */
    private fun task(
        phase: DeliveryPhase,
        status: PhaseStatus,
        id: UUID = UUID.randomUUID(),
    ): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-70",
                summary = "Fix the thing",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = phase,
                phaseStatus = status,
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, id)
        t.repoTargets.add(
            DeliveryRepoTarget(taskId = id, repo = "backend", branch = "ACME-70-AI-fix", prUrl = "https://github.com/o/backend/pull/3"),
        )
        File(reposDir, "backend/.git").mkdirs()
        current = t
        return t
    }

    /**
     * ACME-70 in REVIEW, RUNNING, being handed over to QA by [trigger] — asked for by [requestedBy], kate's Approve unless the
     * autopilot's: its running attempt ends as written — what [JiraHandoverService.endAsWritten] answers inside the move's
     * transaction.
     */
    private fun handingOver(
        trigger: JiraHandoverTrigger,
        requestedBy: String = if (trigger == JiraHandoverTrigger.AUTOPILOT) JiraHandoverService.AUTOPILOT else "kate@acme.example",
    ): DeliveryTask =
        task(DeliveryPhase.REVIEW, PhaseStatus.RUNNING).also {
            `when`(
                jiraHandoverService.endAsWritten(
                    anyType(DeliveryTask::class.java),
                    anyType(JiraHandoverTexts::class.java),
                    ArgumentMatchers.anyString(),
                ),
            ).thenReturn(JiraHandover(taskId = it.id!!, phase = DeliveryPhase.REVIEW, trigger = trigger, requestedBy = requestedBy))
        }

    /** Another copy of [t] — the task as somebody else's write left it. */
    private fun copyOf(
        t: DeliveryTask,
        phase: DeliveryPhase,
        status: PhaseStatus,
    ): DeliveryTask = task(phase, status, id = t.id!!).also { current = it }

    @Test
    fun `the move is one short transaction of its own, committed before the review hand-off talks to Jira and GitHub`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL)
        var atHandOff = listOf<String>()
        doAnswer {
            atHandOff = transactions.events.toList()
            null
        }.`when`(reviewHandoffService).onReviewEntered(anyType(DeliveryTask::class.java))

        val response = deliveryService.advancePhase(t.id!!)

        assertThat(response.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(atHandOff).describedAs("the move committed, and nothing is open around the hand-off").containsExactly("begin", "commit")
        assertThat(t.phase).isEqualTo(DeliveryPhase.REVIEW)
        verify(repository, never()).save(anyType(DeliveryTask::class.java))
    }

    /** The move used to wait for the Jira move with the row already written: now the Jira status is written on its own. */
    @Test
    fun `a person's hand-over moves Jira after the move, and writes only what Jira answered onto the task as it is then`() {
        val t = handingOver(JiraHandoverTrigger.APPROVE)
        doAnswer { inv ->
            (inv.arguments[0] as DeliveryTask).jiraStatus = "QUEUED FOR TEST"
            // Somebody's write while Jira answered.
            copyOf(t, DeliveryPhase.PREPARATION, PhaseStatus.WAITING_APPROVAL).apply { autopilot = true }
            null
        }.`when`(deliveryLifecycleService).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))

        deliveryService.completeJiraHandover(t.id!!, texts, "local session", emptyList(), "ACME-70")

        val now = current!!
        assertThat(now.jiraStatus).isEqualTo("QUEUED FOR TEST")
        assertThat(now.autopilot).describedAs("what was written meanwhile stands").isTrue()
        verify(repository, never()).save(anyType(DeliveryTask::class.java))
    }

    // ── The QA hand-over ─────────────────────────────────────────────────────────

    /** Leaving REVIEW is a hand-over: the fields are worked out and written first, the move comes after. */
    @Test
    fun `approving REVIEW starts the hand-over and leaves the task where it is`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        `when`(jiraHandoverService.appliesTo(anyType(DeliveryTask::class.java))).thenReturn(true)
        `when`(jiraHandoverService.start(t.id!!, JiraHandoverTrigger.APPROVE, "kate@acme.example")).thenReturn(t)

        val response = deliveryService.advancePhase(t.id!!, approvedBy = "kate@acme.example")

        assertThat(response.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(t.phase).isEqualTo(DeliveryPhase.REVIEW)
        verify(jiraHandoverService).start(t.id!!, JiraHandoverTrigger.APPROVE, "kate@acme.example")
        verify(deliveryLifecycleService, never()).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))
    }

    /** A Jira without the hand-over's fields switches it off: approving Review is the plain move it was before. */
    @Test
    fun `with the hand-over off, approving REVIEW moves the task on at once and the issue follows`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        `when`(jiraHandoverService.appliesTo(anyType(DeliveryTask::class.java))).thenReturn(false)

        val response = deliveryService.advancePhase(t.id!!)

        assertThat(response.phase).isEqualTo(DeliveryPhase.PREPARATION)
        verify(jiraHandoverService, never()).start(anyUuid(), anyType(JiraHandoverTrigger::class.java), ArgumentMatchers.anyString())
        verify(deliveryLifecycleService).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))
    }

    @Test
    fun `Fill in by hand writes the person's texts through the hand-over, as theirs`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        `when`(jiraHandoverService.writeByHand(t.id!!, "notes", "None", "kate@acme.example")).thenReturn(t)

        deliveryService.handoverByHand(
            t.id!!,
            JiraHandoverByHandRequest(qaNotes = "notes", migrationConfig = "None"),
        )

        verify(jiraHandoverService).writeByHand(t.id!!, "notes", "None", "kate@acme.example")
        assertThat(AuditNote.take()).isEqualTo("ACME-70: QA hand-over filled in by hand")
    }

    @Test
    fun `Approve and Run Next on REVIEW hands over with that trigger`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        `when`(jiraHandoverService.appliesTo(anyType(DeliveryTask::class.java))).thenReturn(true)
        `when`(jiraHandoverService.start(t.id!!, JiraHandoverTrigger.APPROVE_AND_RUN_NEXT, "kate@acme.example")).thenReturn(t)

        deliveryService.advancePhase(t.id!!, autoStart = true, approvedBy = "kate@acme.example")

        verify(jiraHandoverService).start(t.id!!, JiraHandoverTrigger.APPROVE_AND_RUN_NEXT, "kate@acme.example")
    }

    @Test
    fun `the end of a hand-over moves the task on and opens the new phase's log with what was written`() {
        val t = handingOver(JiraHandoverTrigger.APPROVE)

        deliveryService.completeJiraHandover(t.id!!, texts, "agent mac-1", listOf("\"See Foo.kt\" — a file name or path"), "ACME-70")

        val now = current!!
        assertThat(now.phase).isEqualTo(DeliveryPhase.PREPARATION)
        verify(jiraHandoverService).endAsWritten(now, texts, "agent mac-1")
        val log = taskLog.textAppendedTo(now)
        assertThat(log).contains("--- QA HAND-OVER WRITTEN TO JIRA ACME-70 (agent mac-1) ---", texts.notes, "Migration config changes:\nNone")
        assertThat(log).contains("Left out (1):", "a file name or path")
        verify(deliveryLifecycleService).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))
    }

    /** No QA phase follows: the hand-over was the release's, and the log names it so, and the issue it went to. */
    @Test
    fun `a hand-over of a task that skips QA closes it and logs a release hand-over`() {
        val t = handingOver(JiraHandoverTrigger.APPROVE).apply { phases = "IMPLEMENT,REVIEW" }

        deliveryService.completeJiraHandover(t.id!!, JiraHandoverTexts("QA was skipped.", "None"), "local session", emptyList(), "ACME-1502")

        val now = current!!
        assertThat(now.phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(taskLog.textAppendedTo(now))
            .contains("--- RELEASE HAND-OVER WRITTEN TO JIRA ACME-1502 (local session) ---", "Notes for QA:\nQA was skipped.")
            .doesNotContain("QA HAND-OVER")
    }

    /** A field Settings has switched off was not written, and the log does not pretend it was. */
    @Test
    fun `the log of a hand-over names only the fields it wrote`() {
        handingOver(JiraHandoverTrigger.APPROVE)

        deliveryService.completeJiraHandover(
            current!!.id!!,
            JiraHandoverTexts(notes = null, migration = "None"),
            "local session",
            emptyList(),
            "ACME-70",
        )

        val log = taskLog.textAppendedTo(current!!)
        assertThat(log).contains("Migration config changes:\nNone")
        assertThat(log).doesNotContain("Notes for QA:")
    }

    /** The autopilot's own move only ever moved Jira under the auto-transitions switch; its hand-over keeps to that. */
    @Test
    fun `the autopilot's hand-over moves Jira through the autopilot's rule, not the operator's`() {
        val t = handingOver(JiraHandoverTrigger.AUTOPILOT)

        deliveryService.completeJiraHandover(t.id!!, texts, "local session", emptyList(), "ACME-70")

        verify(deliveryLifecycleService).onReviewApprovedByAutopilot(anyType(DeliveryTask::class.java))
        verify(deliveryLifecycleService, never()).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))
    }

    @Test
    fun `a hand-over stopped before its fields landed does not move the task`() {
        // No running attempt left to end: a Stop got there first.
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)

        deliveryService.completeJiraHandover(t.id!!, texts, "local session", emptyList(), "ACME-70")

        assertThat(current!!.phase).isEqualTo(DeliveryPhase.REVIEW)
        verify(deliveryLifecycleService, never()).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))
    }

    /** Stopping a hand-over leaves the review approved and waiting, not FAILED: Retry & continue would rerun Review. */
    @Test
    fun `Stop during a hand-over gives the review back waiting for approval`() {
        val t = handingOver(JiraHandoverTrigger.APPROVE)
        `when`(jiraHandoverService.endOnStop(anyType(DeliveryTask::class.java), ArgumentMatchers.anyString())).thenReturn(true)

        deliveryService.stopPhase(t.id!!)

        val now = current!!
        assertThat(now.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verify(jiraHandoverService).endOnStop(now, "stopped by kate@acme.example")
        assertThat(taskLog.textAppendedTo(now)).contains("--- QA HAND-OVER STOPPED by kate@acme.example")
    }

    @Test
    fun `Stop with no hand-over under way is an ordinary stop`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.RUNNING)

        deliveryService.stopPhase(t.id!!)

        assertThat(current!!.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(taskLog.textAppendedTo(current!!)).doesNotContain("QA HAND-OVER")
    }

    @Test
    fun `the done announcement writes its Jira status onto the task as it is then`() {
        val t = task(DeliveryPhase.TEST_RESULT, PhaseStatus.WAITING_APPROVAL)
        doAnswer { inv ->
            (inv.arguments[0] as DeliveryTask).jiraStatus = "MERGE TO PROD"
            copyOf(t, DeliveryPhase.DONE, PhaseStatus.COMPLETED).apply { autopilot = true }
            null
        }.`when`(deliveryLifecycleService).onTaskDone(anyType(DeliveryTask::class.java))

        deliveryService.advancePhase(t.id!!)

        assertThat(current!!.jiraStatus).isEqualTo("MERGE TO PROD")
        assertThat(current!!.autopilot).isTrue()
        verify(workspaceManager).releaseGroup("ACME-70-AI-fix")
    }

    /** A Stop pressed while the hand-off talked to GitHub is a decision about the next phase: Approve & Run Next must not undo it. */
    @Test
    fun `Approve and Run Next does not start a phase somebody stopped while the hand-off ran`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL)
        doAnswer {
            deliveryService.stopPhase(t.id!!)
            null
        }.`when`(reviewHandoffService).onReviewEntered(anyType(DeliveryTask::class.java))

        val response = deliveryService.advancePhase(t.id!!, autoStart = true)

        assertThat(response.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(response.phaseStatus).isEqualTo(PhaseStatus.FAILED)
        assertThat(held.waiting).describedAs("no start was accepted").isZero()
        verify(phaseExecutor, never()).startForTask(anyType(ExecutionSpec::class.java), ArgumentMatchers.any())
        assertThat(taskLog.textAppendedTo(t)).contains("\n--- REVIEW was not started: ACME-70 is FAILED now, not PENDING ---\n")
    }

    @Test
    fun `Approve and Run Next starts the next phase once the move and the hand-off are done`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL)

        val response = deliveryService.advancePhase(t.id!!, autoStart = true)

        assertThat(response.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(response.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(response.preparingSince).isNotNull()
        assertThat(held.waiting).isEqualTo(1)
    }

    /** The phase that was approved keeps its output: the log it leaves behind is archived as its own. */
    @Test
    fun `an approval archives the log it leaves behind as the approved phase's`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL)

        deliveryService.advancePhase(t.id!!)

        verify(repository).replaceLog(t.id!!, null, "IMPLEMENT", "PHASE_MOVED_ON")
    }

    /** The approval was decided on the copy loaded when it came in; somebody's Stop since stands, and nothing moves. */
    @Test
    fun `an approval of a task that changed since it was judged moves nothing`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL)
        `when`(repository.findById(t.id!!)).thenReturn(
            Optional.of(t),
            Optional.of(copyOf(t, DeliveryPhase.IMPLEMENT, PhaseStatus.FAILED)),
        )

        val refused =
            org.junit.jupiter.api
                .assertThrows<IllegalStateException> { deliveryService.advancePhase(t.id!!) }

        assertThat(refused.message).isEqualTo("Cannot advance: ACME-70 is FAILED in IMPLEMENT now")
        verify(reviewHandoffService, never()).onReviewEntered(anyType(DeliveryTask::class.java))
    }

    @Test
    fun `the autopilot's QA deploy is asked for once the move is written, only while the task is still where the move left it`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)

        deliveryService.advancePhase(t.id!!, autoStart = true)

        verify(qaDeployService).autoDeployForAutopilot(t)
    }

    @Test
    fun `no QA deploy is asked for a task somebody stopped right after the move`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        doAnswer {
            copyOf(t, DeliveryPhase.PREPARATION, PhaseStatus.FAILED)
            null
        }.`when`(deliveryLifecycleService).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))

        deliveryService.advancePhase(t.id!!, autoStart = true)

        verify(qaDeployService, never()).autoDeployForAutopilot(anyType(DeliveryTask::class.java))
    }

    /** The phases dropped and the move to DONE are one decision: they are written together, in the move's transaction. */
    @Test
    fun `Jira done drops the later QA phases in the move's own transaction`() {
        val t = task(DeliveryPhase.TESTING, PhaseStatus.WAITING_APPROVAL).apply { qaHandedOverAt = Instant.now() }

        val response = deliveryService.closeOnJiraDone(t.id!!, "MERGE TO PROD")

        assertThat(response.phase).isEqualTo(DeliveryPhase.DONE)
        assertThat(t.phasesList()).doesNotContain(DeliveryPhase.TEST_RESULT)
        assertThat(transactions.events).containsExactly("begin", "commit")
        verify(repository, never()).save(anyType(DeliveryTask::class.java))
    }

    // ── Approve on GitHub ────────────────────────────────────────────────────────

    /** A person's Approve of REVIEW asks for GitHub's approval as them, after the move and the Jira transition. */
    @Test
    fun `a person's Approve of REVIEW approves on GitHub as them, after the move and the Jira transition`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        var phaseAtGitHub: DeliveryPhase? = null
        doAnswer {
            phaseAtGitHub = current!!.phase
            null
        }.`when`(
            gitHubApproveOnApprovalService,
        ).approve(anyType(DeliveryTask::class.java), ArgumentMatchers.anyString(), anyType(DeliveryPhase::class.java))

        deliveryService.advancePhase(t.id!!, approvedBy = "dan@acme.example")

        val order = Mockito.inOrder(deliveryLifecycleService, gitHubApproveOnApprovalService)
        order.verify(deliveryLifecycleService).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))
        order
            .verify(gitHubApproveOnApprovalService)
            .approve(anyType(DeliveryTask::class.java), ArgumentMatchers.eq("dan@acme.example") ?: "", eqPhase(DeliveryPhase.REVIEW))
        assertThat(phaseAtGitHub).describedAs("the move is written before GitHub is asked").isEqualTo(DeliveryPhase.PREPARATION)
        assertThat(transactions.events).describedAs("and nothing is open around it").containsExactly("begin", "commit")
    }

    /** Whatever goes wrong on GitHub's side, the approval stands: the task moved, Jira followed, the next phase is asked. */
    @Test
    fun `a failure on GitHub's side leaves the move, the Jira transition and the rest of the steps standing`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        doAnswer { throw IllegalStateException("GitHub is down") }
            .`when`(gitHubApproveOnApprovalService)
            .approve(anyType(DeliveryTask::class.java), ArgumentMatchers.anyString(), anyType(DeliveryPhase::class.java))

        val response = deliveryService.advancePhase(t.id!!, autoStart = true, approvedBy = "dan@acme.example")

        assertThat(response.phase).isEqualTo(DeliveryPhase.PREPARATION)
        verify(deliveryLifecycleService).onReviewApprovedByOperator(anyType(DeliveryTask::class.java))
        verify(qaDeployService).autoDeployForAutopilot(anyType(DeliveryTask::class.java))
    }

    @Test
    fun `the autopilot's move out of REVIEW approves nothing on GitHub`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)

        deliveryService.advancePhase(t.id!!, autoStart = true)

        verify(
            gitHubApproveOnApprovalService,
            never(),
        ).approve(anyType(DeliveryTask::class.java), ArgumentMatchers.anyString(), anyType(DeliveryPhase::class.java))
    }

    /** Any phase a person approves is asked about, named as the one they approved: which ones post is the project's say. */
    @Test
    fun `a person's Approve of another phase asks about GitHub with the phase they approved`() {
        val t = task(DeliveryPhase.IMPLEMENT, PhaseStatus.WAITING_APPROVAL)

        deliveryService.advancePhase(t.id!!, approvedBy = "dan@acme.example")

        verify(gitHubApproveOnApprovalService)
            .approve(anyType(DeliveryTask::class.java), ArgumentMatchers.eq("dan@acme.example") ?: "", eqPhase(DeliveryPhase.IMPLEMENT))
    }

    /** A hand-over the autopilot's Approve & Run Next starts names the autopilot, not whoever the thread runs as. */
    @Test
    fun `an autopilot's Approve and Run Next hands over as the autopilot`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        `when`(jiraHandoverService.appliesTo(anyType(DeliveryTask::class.java))).thenReturn(true)
        `when`(jiraHandoverService.start(t.id!!, JiraHandoverTrigger.APPROVE_AND_RUN_NEXT, JiraHandoverService.AUTOPILOT)).thenReturn(t)

        deliveryService.advancePhase(t.id!!, autoStart = true)

        verify(jiraHandoverService).start(t.id!!, JiraHandoverTrigger.APPROVE_AND_RUN_NEXT, JiraHandoverService.AUTOPILOT)
    }

    /**
     * `advancePhase` reads [approvedBy] from its own parameter, never from the calling thread's principal: an external
     * agent's result lands on a thread whose [SecurityContextHolder] name can be anything the agent calls itself,
     * including a member's own email. Named like "dan@acme.example" here and holding ROLE_AGENT — still nobody's approval
     * unless `advancePhase` is given one explicitly.
     */
    @Test
    fun `an external agent's thread named like a member approves nothing and hands over as the autopilot`() {
        val t = task(DeliveryPhase.REVIEW, PhaseStatus.WAITING_APPROVAL)
        `when`(jiraHandoverService.appliesTo(anyType(DeliveryTask::class.java))).thenReturn(true)
        `when`(jiraHandoverService.start(t.id!!, JiraHandoverTrigger.APPROVE_AND_RUN_NEXT, JiraHandoverService.AUTOPILOT)).thenReturn(t)
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("dan@acme.example", "x", listOf(SimpleGrantedAuthority("ROLE_AGENT")))

        deliveryService.advancePhase(t.id!!, autoStart = true)

        verify(jiraHandoverService).start(t.id!!, JiraHandoverTrigger.APPROVE_AND_RUN_NEXT, JiraHandoverService.AUTOPILOT)
        verify(
            gitHubApproveOnApprovalService,
            never(),
        ).approve(anyType(DeliveryTask::class.java), ArgumentMatchers.anyString(), anyType(DeliveryPhase::class.java))
    }

    /** Through the QA hand-over, the move comes when the fields are on Jira — and the approval it makes is the asker's. */
    @Test
    fun `the end of a person's hand-over approves on GitHub as the person who asked for it`() {
        val t = handingOver(JiraHandoverTrigger.APPROVE, requestedBy = "dan@acme.example")

        deliveryService.completeJiraHandover(t.id!!, texts, "agent mac-1", emptyList(), "ACME-70")

        verify(gitHubApproveOnApprovalService)
            .approve(anyType(DeliveryTask::class.java), ArgumentMatchers.eq("dan@acme.example") ?: "", eqPhase(DeliveryPhase.REVIEW))
    }

    @Test
    fun `the end of an autopilot's hand-over approves nothing on GitHub`() {
        val byMonitor = handingOver(JiraHandoverTrigger.AUTOPILOT)
        deliveryService.completeJiraHandover(byMonitor.id!!, texts, "local session", emptyList(), "ACME-70")
        val byAutopilotsApprove = handingOver(JiraHandoverTrigger.APPROVE_AND_RUN_NEXT, requestedBy = JiraHandoverService.AUTOPILOT)
        deliveryService.completeJiraHandover(byAutopilotsApprove.id!!, texts, "local session", emptyList(), "ACME-70")

        verify(
            gitHubApproveOnApprovalService,
            never(),
        ).approve(anyType(DeliveryTask::class.java), ArgumentMatchers.anyString(), anyType(DeliveryPhase::class.java))
    }

    /** [phase], as a matcher: Mockito's own answers null for an enum, which a Kotlin parameter will not take. */
    private fun eqPhase(phase: DeliveryPhase): DeliveryPhase = ArgumentMatchers.eq(phase) ?: phase
}
