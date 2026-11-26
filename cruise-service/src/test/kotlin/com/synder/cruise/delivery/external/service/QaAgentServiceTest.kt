package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.PhaseDocumentStore
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryPhaseTiming
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarification
import com.synder.cruise.delivery.domain.QaClarificationComment
import com.synder.cruise.delivery.domain.QaClarificationComments
import com.synder.cruise.delivery.domain.TaskSource
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.dto.AgentSourcesRef
import com.synder.cruise.delivery.dto.DeliveryTaskResponse
import com.synder.cruise.delivery.dto.QaAgentApproveResponse
import com.synder.cruise.delivery.dto.QaAgentResultRequest
import com.synder.cruise.delivery.dto.QaBugReport
import com.synder.cruise.delivery.dto.QaCheckResult
import com.synder.cruise.delivery.dto.QaResultDocument
import com.synder.cruise.delivery.dto.StartQaResponse
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.CruiseBugsService
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.QaApprover
import com.synder.cruise.delivery.service.QaApprovers
import com.synder.cruise.delivery.service.QaDeployService
import com.synder.cruise.delivery.service.RecordedTransactions
import com.synder.cruise.delivery.service.RelayedQaApproval
import com.synder.cruise.delivery.service.SessionWorkspaceManager
import com.synder.cruise.delivery.service.TestWorkflow
import com.synder.cruise.delivery.service.WorkspaceSpec
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.taskWriter
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.jira.JiraPostedComment
import com.synder.cruise.integration.testserver.TestServerClient
import com.synder.cruise.notifications.jiraNotifier
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.collector.domain.SnapshotStatus
import com.synder.cruise.sources.collector.service.PhaseSnapshot
import com.synder.cruise.sources.collector.service.SnapshotReadingService
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hibernate.exception.ConstraintViolationException
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyList
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.web.server.ResponseStatusException

private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/** Kotlin-safe eq(): Mockito's eq() returns null, which NPEs on non-null parameters. */
private fun <T> eqOf(value: T): T = ArgumentMatchers.eq(value) ?: value

private fun <T> sameAs(value: T): T = ArgumentMatchers.same(value) ?: value

private fun containsText(s: String): String = ArgumentMatchers.contains(s) ?: s

/**
 * The QA phase stays human-driven, so the load-bearing behaviour here is what the service REFUSES to do:
 * report on a task that is not being tested, act on a FAILED verdict, or lose a verdict because closing
 * the task went wrong.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QaAgentServiceTest {
    @Mock lateinit var taskRepository: DeliveryTaskRepository

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var qaDeployService: QaDeployService

    @Mock lateinit var workspaceManager: SessionWorkspaceManager

    @Mock lateinit var documentStore: PhaseDocumentStore

    @Mock lateinit var qaApprovers: QaApprovers

    private lateinit var qaAgentService: QaAgentService

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    private val transactions = RecordedTransactions()

    /** What reached Jira — recorded rather than verified, so matchers never have to be mixed. */
    private val comments = mutableListOf<String>()

    @BeforeEach
    fun setUp() {
        TestWorkflow.named(settings)
        // A working copy to read documents from — an empty one unless a test gives its own.
        `when`(workspaceManager.sessionDir(anyString(), anyString())).thenReturn(Files.createTempDirectory("qa-working-copy").toFile())
        `when`(settings.getString(anyString(), anyString())).thenAnswer { it.arguments[1] }
        `when`(settings.getInt(anyString(), anyInt())).thenAnswer { it.arguments[1] }
        `when`(jiraClient.getIssue(anyString())).thenReturn(issue())
        `when`(jiraClient.addMultilineCommentWithMentions(anyString(), anyString(), anyList())).thenAnswer {
            comments += it.getArgument<String>(1)
            JiraPostedComment(id = "10001", created = Instant.parse("2026-10-02T09:00:00Z"))
        }
        qaAgentService = qaAgentService()
    }

    /** The service under test; [cruiseBugs] files the bugs of tasks made in Cruise. */
    private fun qaAgentService(cruiseBugs: CruiseBugsService? = null) =
        QaAgentService(
            taskRepository = taskRepository,
            settings = settings,
            workspaceManager = workspaceManager,
            jiraClient = jiraClient,
            testServerClient = mock(TestServerClient::class.java),
            qaDeployService = qaDeployService,
            deliveryService = deliveryService,
            documentStore = documentStore,
            taskLog = taskLog,
            taskWriter = taskWriter(taskRepository, transactions),
            qaApprovers = qaApprovers,
            cruiseBugsService = cruiseBugs,
            notifierService = jiraNotifier(jiraClient, settings, taskLog),
        )

    /** [startedPhase] is which QA clock is running, null for a task nobody has deployed. */
    private fun task(
        phase: DeliveryPhase = DeliveryPhase.PREPARATION,
        startedPhase: DeliveryPhase? = DeliveryPhase.PREPARATION,
        resolution: String? = null,
        tracker: TaskTracker = TaskTracker.JIRA,
    ): DeliveryTask {
        val task = DeliveryTask(issueKey = "ACME-77", phase = phase, summary = "checkout flow", tracker = tracker)
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, UUID.randomUUID())
        task.phases = "RESEARCH,PLAN,IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT"
        task.qaAgentResolution = resolution
        // A verdict always names the phase it was given on — that is what hides the task from the queue.
        task.qaAgentResolutionPhase = resolution?.let { phase }
        task.repoTargets.add(DeliveryRepoTarget(taskId = task.id!!, repo = "backend", branch = "ACME-77-AI-x"))
        if (startedPhase != null) {
            task.phaseTimings.add(
                DeliveryPhaseTiming(taskId = task.id!!, phase = startedPhase, startedAt = Instant.now()),
            )
        }
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        `when`(taskRepository.findAll()).thenReturn(listOf(task))
        return task
    }

    private fun result(
        resolution: String = "PASSED",
        summary: String? = "checkout verified",
    ) = QaAgentResultRequest(
        resolution = resolution,
        summary = summary,
        checks = listOf(QaCheckResult("login flow", "PASSED"), QaCheckResult("CSV export", "FAILED", "empty over 1k rows")),
    )

    /** The task's Jira issue, as the hand-over reads it for the tester and the mention. */
    private fun issue(
        qaUsers: List<String> = emptyList(),
        assigneeAccountId: String? = null,
        reporterAccountId: String? = null,
    ) = JiraIssue(
        key = "ACME-77",
        summary = "checkout flow",
        status = "QUEUED FOR TEST",
        issueType = "Task",
        assignee = null,
        assigneeAccountId = assigneeAccountId,
        reporterAccountId = reporterAccountId,
        qaUsers = qaUsers,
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
    )

    private fun handedOver(summary: String? = "cannot deploy: the test server pool is empty") =
        QaAgentResultRequest(resolution = "NEED_HUMAN", summary = summary)

    private fun asks(
        question: String? = "Which tenant should the import run against?",
        askTo: String? = null,
    ) = QaAgentResultRequest(resolution = "NEED_CLARIFICATION", summary = "blocked on test data", question = question, askTo = askTo)

    private fun answeredRound(
        task: DeliveryTask,
        n: Int,
    ) = QaClarification(
        taskId = task.id!!,
        phase = DeliveryPhase.PREPARATION,
        round = n,
        question = "q$n",
        askedAt = Instant.now(),
        answeredAt = Instant.now(),
        answeredBy = "Jane Doe",
    )

    private fun autoApprove() {
        `when`(settings.getString(DeliverySettingKeys.QA_AGENT_RESOLUTION_MODE, QaAgentService.MODE_ADVISORY))
            .thenReturn(QaAgentService.MODE_AUTO_APPROVE)
    }

    // ── The queue ────────────────────────────────────────────────────────────────

    @Test
    fun `a deployed task in QA is offered for testing`() {
        val t = task()

        val offered = qaAgentService.available()

        assertThat(offered).singleElement()
        assertThat(offered.first().issueKey).isEqualTo("ACME-77")
        assertThat(offered.first().repos.map { it.repo }).containsExactly("backend")
        assertThat(offered.first().qaStartedAt).isNotNull()
        assertThat(offered.first().taskId).isEqualTo(t.id)
    }

    /** QA tests against the ticket the earlier phases built to: the snapshot they read, when they read one. */
    @Test
    fun `a task whose phases read the snapshot is offered with it, any other without`() {
        val t = task()
        val snapshot =
            PhaseSnapshot(
                2,
                SnapshotStatus.PARTIAL,
                Path
                    .of("/opt/repos/.sources/ACME-77/snap-2"),
                Instant.parse("2026-10-18T09:00:00Z"),
                Instant.parse("2026-10-18T10:00:00Z"),
            )
        val reading =
            mock(SnapshotReadingService::class.java) { call ->
                if (call.method.name == "toRead") snapshot else null
            }
        val withSources =
            QaAgentService(
                taskRepository = taskRepository,
                settings = settings,
                workspaceManager = workspaceManager,
                jiraClient = jiraClient,
                testServerClient = mock(TestServerClient::class.java),
                qaDeployService = qaDeployService,
                deliveryService = deliveryService,
                documentStore = documentStore,
                taskLog = taskLog,
                taskWriter = taskWriter(taskRepository, transactions),
                snapshotReadingService = reading,
                notifierService = jiraNotifier(jiraClient, settings, taskLog),
            )

        assertThat(withSources.available().single().sources).isEqualTo(
            AgentSourcesRef(
                "/api/agent/qa/${t.id}/sources",
                2,
                "PARTIAL",
                Instant.parse("2026-10-18T09:00:00Z"),
                Instant.parse("2026-10-18T10:00:00Z"),
            ),
        )
        assertThat(qaAgentService.available().single().sources).isNull()
    }

    @Test
    fun `a task nobody has deployed yet is offered, with no start time`() {
        // The QA side decides when to consume an environment, and the first of the phases QA is to be split
        // into will not involve a deploy at all — so undeployed work has to be visible in the queue.
        task(startedPhase = null)

        val offered = qaAgentService.available()

        assertThat(offered).singleElement()
        assertThat(offered.first().qaStartedAt).isNull()
    }

    @Test
    fun `a task outside QA is not offered`() {
        task(phase = DeliveryPhase.REVIEW)

        assertThat(qaAgentService.available()).isEmpty()
    }

    @Test
    fun `a task already reported on drops out of the queue`() {
        // Advisory verdicts close nothing, so the task sits in the phase until a person approves it.
        // Offering it again would have the agent redoing the same work on every poll, forever.
        task(resolution = "PASSED")

        assertThat(qaAgentService.available()).isEmpty()
    }

    @Test
    fun `approving the reported phase puts the task back in the queue`() {
        // The verdict names PREPARATION; a person approved it, so the task now sits in TESTING and the
        // agent has to see it again — otherwise one report would hide it for the rest of the QA group.
        val t = task(resolution = "PASSED")
        t.phase = DeliveryPhase.TESTING

        assertThat(qaAgentService.available().map { it.phase }).containsExactly(DeliveryPhase.TESTING)
    }

    // ── Starting the deploy ──────────────────────────────────────────────────────

    @Test
    fun `the agent can deploy a task the queue offered it`() {
        val t = task(startedPhase = null)
        `when`(qaDeployService.startQaFromAgent(t.id!!, null))
            .thenReturn(StartQaResponse("QA deploy requested on an auto-picked test server", emptyList()))

        val response = qaAgentService.startDeploy(t.id!!, null)

        assertThat(response.started).isTrue()
        assertThat(response.message).contains("QA deploy requested")
    }

    @Test
    fun `a test server number the agent names is passed through`() {
        val t = task(startedPhase = null)
        `when`(qaDeployService.startQaFromAgent(t.id!!, 12)).thenReturn(StartQaResponse("on test server #12", emptyList()))

        qaAgentService.startDeploy(t.id!!, 12)

        verify(qaDeployService).startQaFromAgent(t.id!!, 12)
    }

    @Test
    fun `a stale agent cannot deploy a handed-over task`() {
        val t = task(startedPhase = null)
        t.qaHandedOverAt = Instant.now()

        assertThatThrownBy { qaAgentService.startDeploy(t.id!!, null) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("409")
            .hasMessageContaining("handed over")
        verify(qaDeployService, never()).startQaFromAgent(t.id!!, null)
    }

    @Test
    fun `the deploy waits while a question is open`() {
        val t = task(startedPhase = null)
        qaAgentService.submitResult(t.id!!, asks())

        assertThatThrownBy { qaAgentService.startDeploy(t.id!!, null) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("409")
            .hasMessageContaining("waiting for an answer")
        verify(qaDeployService, never()).startQaFromAgent(t.id!!, null)
        assertThat(t.qaAgentResolution).isEqualTo("NEED_CLARIFICATION")
    }

    // ── The report ───────────────────────────────────────────────────────────────

    @Test
    fun `a verdict is recorded on the task and said on the Jira issue`() {
        val t = task()

        val response = qaAgentService.submitResult(t.id!!, result())

        assertThat(t.qaAgentResolution).isEqualTo("PASSED")
        assertThat(t.qaAgentResolutionAt).isNotNull()
        assertThat(taskLog.textAppendedTo(t)).contains("QA AGENT: PASSED", "checkout verified", "[FAILED] CSV export: empty over 1k rows")
        assertThat(comments).singleElement().asString().contains("QA agent finished: PASSED — checkout verified")
        assertThat(response.taskClosed).isFalse()
        assertThat(response.mode).isEqualTo(QaAgentService.MODE_ADVISORY)
    }

    @Test
    fun `advisory is the default — a pass records a verdict and closes nothing`() {
        val t = task()

        qaAgentService.submitResult(t.id!!, result())

        verify(deliveryService, never()).approveQaOnAgentPass(t.id!!)
    }

    @Test
    fun `under auto-approve a pass closes the task through the operator's own path`() {
        autoApprove()
        val t = task()

        val response = qaAgentService.submitResult(t.id!!, result())

        verify(deliveryService).approveQaOnAgentPass(t.id!!)
        assertThat(response.taskClosed).isTrue()
    }

    @Test
    fun `a failure never closes or rejects anything, whatever the mode says`() {
        autoApprove()
        val t = task()

        val response = qaAgentService.submitResult(t.id!!, result(resolution = "FAILED", summary = "checkout broken"))

        verify(deliveryService, never()).approveQaOnAgentPass(t.id!!)
        assertThat(t.qaAgentResolution).isEqualTo("FAILED")
        assertThat(response.taskClosed).isFalse()
        // The phase is untouched: people decide what a failed run means — a bug sub-task, a rework, or nothing.
        assertThat(t.phase).isEqualTo(DeliveryPhase.PREPARATION)
    }

    /** A task made in Cruise keeps its bugs in Cruise (ACME-1459): a FAILED report files them once, a retried one never again. */
    @Test
    fun `a Cruise task's FAILED report files its bugs once, however often it is retried`() {
        val cruiseBugs = mock(CruiseBugsService::class.java)
        qaAgentService = qaAgentService(cruiseBugs)
        val t = task(tracker = TaskTracker.NONE)
        val failed = result(resolution = "FAILED", summary = "totals wrong").copy(bugs = listOf(QaBugReport(title = "The PDF total shows 10.00")))

        qaAgentService.submitResult(t.id!!, failed)
        qaAgentService.submitResult(t.id!!, failed)

        verify(cruiseBugs, times(1)).reportFromAgent(t, failed.bugs, t.qaAgentName)
    }

    @Test
    fun `a verdict survives a refused close`() {
        autoApprove()
        val t = task()
        `when`(deliveryService.approveQaOnAgentPass(t.id!!)).thenThrow(IllegalStateException("Jira refused the transition"))

        val response = qaAgentService.submitResult(t.id!!, result())

        assertThat(response.taskClosed).isFalse()
        assertThat(t.qaAgentResolution).isEqualTo("PASSED")
        assertThat(taskLog.textAppendedTo(t)).contains("QA AUTO-APPROVAL FAILED", "Jira refused the transition")
    }

    /**
     * The failure is a log line, written at once. The verdict was written before the close was tried, and writing again
     * would have nothing new to write.
     */
    @Test
    fun `a refused close writes its log line and nothing else`() {
        autoApprove()
        val t = task()
        `when`(deliveryService.approveQaOnAgentPass(t.id!!)).thenThrow(IllegalStateException("Jira refused the transition"))

        qaAgentService.submitResult(t.id!!, result())

        assertThat(taskLog.textAppendedTo(t)).contains("QA AUTO-APPROVAL FAILED")
        // Only the verdict's own write, before the close was tried.
        assertThat(transactions.events).containsExactly("begin", "commit")
    }

    // ── Approve for a person ─────────────────────────────────────────────────────

    private val anna = QaApprover(email = "anna@acme.example", name = "Anna Tester", roles = setOf("QA"))

    /** [approvedBy] passes the approver check as Anna; the card's Approve answers with the task in [now]. */
    private fun annaMayApprove(
        t: DeliveryTask,
        now: DeliveryPhase,
        approvedBy: String = "anna@acme.example",
    ) {
        `when`(qaApprovers.check(approvedBy, t)).thenReturn(QaApprovers.Check.Allowed(anna))
        `when`(deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(anna, "qa-bot"))).thenReturn(card(now))
    }

    private fun card(phase: DeliveryPhase) =
        DeliveryTaskResponse(
            id = UUID.randomUUID().toString(),
            issueKey = "ACME-77",
            summary = "checkout flow",
            phase = phase,
            phaseStatus = if (phase == DeliveryPhase.DONE) PhaseStatus.COMPLETED else PhaseStatus.WAITING_APPROVAL,
            startedBy = null,
            startedAt = null,
            completedAt = null,
            createdAt = null,
            jiraStatus = null,
            testServer = null,
            testServerUrl = null,
            source = TaskSource.JIRA,
            currentRepoIndex = 0,
            queued = false,
            queuedAt = null,
        )

    @Test
    fun `a person's approval is the card's own Approve, credited to them through the agent`() {
        val t = task(phase = DeliveryPhase.TESTING)
        t.phaseStatus = PhaseStatus.WAITING_APPROVAL
        annaMayApprove(t, now = DeliveryPhase.TEST_RESULT)

        val response = qaAgentService.approveFor(t, "anna@acme.example", "qa-bot")

        verify(deliveryService).approveQaRelayed(t.id!!, RelayedQaApproval(anna, "qa-bot"))
        assertThat(response).isEqualTo(
            QaAgentApproveResponse(
                approved = DeliveryPhase.TESTING,
                phase = DeliveryPhase.TEST_RESULT,
                taskClosed = false,
                approvedBy = "anna@acme.example",
            ),
        )
    }

    @Test
    fun `approving the task's last phase closes it`() {
        val t = task(phase = DeliveryPhase.TEST_RESULT)
        t.phaseStatus = PhaseStatus.WAITING_APPROVAL
        annaMayApprove(t, now = DeliveryPhase.DONE)

        assertThat(qaAgentService.approveFor(t, "anna@acme.example", "qa-bot").taskClosed).isTrue()
    }

    /** A person decided: the mode, which is about the agent's own verdicts, has nothing to say about it. */
    @Test
    fun `a person's approval goes through in either mode`() {
        val advisory = task(phase = DeliveryPhase.TESTING).also { it.phaseStatus = PhaseStatus.WAITING_APPROVAL }
        annaMayApprove(advisory, now = DeliveryPhase.TEST_RESULT)
        qaAgentService.approveFor(advisory, "anna@acme.example", "qa-bot")
        autoApprove()
        val auto = task(phase = DeliveryPhase.TESTING).also { it.phaseStatus = PhaseStatus.WAITING_APPROVAL }
        annaMayApprove(auto, now = DeliveryPhase.TEST_RESULT)
        qaAgentService.approveFor(auto, "anna@acme.example", "qa-bot")

        verify(deliveryService).approveQaRelayed(advisory.id!!, RelayedQaApproval(anna, "qa-bot"))
        verify(deliveryService).approveQaRelayed(auto.id!!, RelayedQaApproval(anna, "qa-bot"))
    }

    @Test
    fun `someone who may not approve is a 422 that names why, and nothing moves`() {
        val t = task(phase = DeliveryPhase.TESTING).also { it.phaseStatus = PhaseStatus.WAITING_APPROVAL }
        `when`(qaApprovers.check("dev@acme.example", t))
            .thenReturn(QaApprovers.Check.Refused("dev@acme.example may not approve a QA phase of this project"))

        assertThatThrownBy { qaAgentService.approveFor(t, "dev@acme.example", "qa-bot") }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) {
                assertThat(it.statusCode.value()).isEqualTo(422)
                assertThat(it.reason).isEqualTo("dev@acme.example may not approve a QA phase of this project")
            }
        verify(deliveryService, never()).approveQaRelayed(anyOfType(UUID::class.java), anyOfType(RelayedQaApproval::class.java))
    }

    /** A relay and someone's Approve on the card at the same moment: the second to land breaks the phase's one clock row. */
    @Test
    fun `an approval that lands second to someone else's is a 409, not a server fault`() {
        val t = task(phase = DeliveryPhase.TESTING).also { it.phaseStatus = PhaseStatus.WAITING_APPROVAL }
        `when`(qaApprovers.check("anna@acme.example", t)).thenReturn(QaApprovers.Check.Allowed(anna))
        `when`(deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(anna, "qa-bot")))
            .thenThrow(duplicate(QaAgentService.PHASE_CLOCK_CONSTRAINT))

        assertThatThrownBy { qaAgentService.approveFor(t, "anna@acme.example", "qa-bot") }
            .isInstanceOfSatisfying(ResponseStatusException::class.java) {
                assertThat(it.statusCode.value()).isEqualTo(409)
                assertThat(it.reason).isEqualTo("ACME-77: the phase was approved at the same moment")
            }
    }

    @Test
    fun `any other broken constraint is left as it is`() {
        val t = task(phase = DeliveryPhase.TESTING).also { it.phaseStatus = PhaseStatus.WAITING_APPROVAL }
        `when`(qaApprovers.check("anna@acme.example", t)).thenReturn(QaApprovers.Check.Allowed(anna))
        `when`(deliveryService.approveQaRelayed(t.id!!, RelayedQaApproval(anna, "qa-bot"))).thenThrow(duplicate("uq_something_else"))

        assertThatThrownBy { qaAgentService.approveFor(t, "anna@acme.example", "qa-bot") }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    /** What the database answers a second insert of a unique key with, as Spring hands it on. */
    private fun duplicate(constraint: String) =
        DataIntegrityViolationException(
            "could not execute statement",
            ConstraintViolationException(
                "duplicate key value violates unique constraint",
                SQLException(),
                constraint,
            ),
        )

    @Test
    fun `a task that is not waiting for approval, or that people own, is a 409 before anyone is asked about`() {
        val running = task(phase = DeliveryPhase.TESTING).also { it.phaseStatus = PhaseStatus.RUNNING }
        val handedOver =
            task(phase = DeliveryPhase.TESTING).also {
                it.phaseStatus = PhaseStatus.WAITING_APPROVAL
                it.qaHandedOverAt = Instant.now()
            }
        val undeployed = task(phase = DeliveryPhase.PREPARATION, startedPhase = null).also { it.phaseStatus = PhaseStatus.WAITING_APPROVAL }

        val reasons =
            listOf(running, handedOver, undeployed).map { t ->
                val ex = assertThrows<ResponseStatusException> { qaAgentService.approveFor(t, "anna@acme.example", "qa-bot") }
                assertThat(ex.statusCode.value()).isEqualTo(409)
                ex.reason
            }

        assertThat(reasons[0]).contains("RUNNING", "not waiting for approval")
        assertThat(reasons[1]).contains("handed over to people")
        assertThat(reasons[2]).contains("has not been deployed yet")
        verify(qaApprovers, never()).check(anyString(), anyOfType(DeliveryTask::class.java))
        verify(deliveryService, never()).approveQaRelayed(anyOfType(UUID::class.java), anyOfType(RelayedQaApproval::class.java))
    }

    // ── Hand-over ────────────────────────────────────────────────────────────────

    @Test
    fun `NEED_HUMAN on Preparation drops Test result, keeps Testing and moves the task on`() {
        `when`(settings.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "")).thenReturn("Cruise")
        `when`(jiraClient.getIssue("ACME-77")).thenReturn(issue(qaUsers = listOf("Jane QA")))
        val t = task(startedPhase = null)
        t.jiraLabels = "Cruise,dev.testing"
        // The advance runs in a transaction of its own and leaves a DIFFERENT instance in the database: a
        // fresh phase with an empty log. Everything after it must land on that one, never on the stale original.
        val moved = DeliveryTask(issueKey = "ACME-77", phase = DeliveryPhase.TESTING, summary = "checkout flow")
        `when`(deliveryService.advanceOnQaHandover(t.id!!)).thenAnswer {
            val f = BaseEntity::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(moved, t.id)
            moved.phases = t.phases
            moved.jiraLabels = t.jiraLabels
            moved.qaHandedOverAt = t.qaHandedOverAt
            moved.qaAgentResolution = t.qaAgentResolution
            moved.qaAgentResolutionAt = t.qaAgentResolutionAt
            moved.qaAgentResolutionPhase = t.qaAgentResolutionPhase
            null
        }
        // Loaded for the checks, then for the hand-over itself, then — after the advance — for the Jira results.
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t), Optional.of(t), Optional.of(moved))

        val response = qaAgentService.submitResult(t.id!!, handedOver())

        verify(deliveryService).advanceOnQaHandover(t.id!!)
        assertThat(t.phasesList()).contains(DeliveryPhase.TESTING).doesNotContain(DeliveryPhase.TEST_RESULT)
        assertThat(t.qaHandedOverAt).isNotNull()
        assertThat(t.qaAgentResolution).isEqualTo("NEED_HUMAN")
        assertThat(t.qaAgentResolutionPhase).isEqualTo(DeliveryPhase.PREPARATION)
        // Written on the re-loaded task AFTER the advance, or the log clear would eat it.
        val order = inOrder(deliveryService, taskLog)
        order.verify(deliveryService).advanceOnQaHandover(t.id!!)
        order.verify(taskLog).append(eqOf(moved), containsText("QA AGENT: NEED_HUMAN"), eqOf(false))
        assertThat(taskLog.textAppendedTo(moved)).contains("QA AGENT: NEED_HUMAN", "cannot deploy")
        assertThat(moved.qaTester).isEqualTo("Jane QA")
        assertThat(moved.jiraLabelsList()).containsExactly("dev.testing")
        assertThat(moved.phasesList()).doesNotContain(DeliveryPhase.TEST_RESULT)
        // The stale original got none of the post-advance work.
        verify(taskLog, never()).append(sameAs(t), anyString(), anyBoolean())
        assertThat(t.qaTester).isNull()
        assertThat(t.jiraLabelsList()).containsExactly("Cruise", "dev.testing")
        assertThat(comments).singleElement().asString().contains("QA agent handed over to people", "cannot deploy", "MERGE TO PROD")
        assertThat(response.resolution).isEqualTo("NEED_HUMAN")
        assertThat(response.handedOver).isTrue()
        assertThat(response.taskClosed).isFalse()
        assertThat(response.questionPosted).isFalse()
    }

    @Test
    fun `NEED_HUMAN on Testing stays put and still hands over`() {
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.PREPARATION)

        qaAgentService.submitResult(t.id!!, handedOver())

        verify(deliveryService, never()).advanceOnQaHandover(t.id!!)
        assertThat(t.phase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(t.phasesList()).doesNotContain(DeliveryPhase.TEST_RESULT)
        assertThat(t.qaHandedOverAt).isNotNull()
    }

    @Test
    fun `NEED_HUMAN on a task without a Testing phase stays in Preparation`() {
        val t = task(startedPhase = null)
        t.phases = "IMPLEMENT,REVIEW,PREPARATION,TEST_RESULT"

        val response = qaAgentService.submitResult(t.id!!, handedOver())

        assertThat(response.handedOver).isTrue()
        // Advancing would fall through to DONE and move the issue to done — people own it now, Jira decides.
        verify(deliveryService, never()).advanceOnQaHandover(t.id!!)
        assertThat(t.phase).isEqualTo(DeliveryPhase.PREPARATION)
        assertThat(t.phasesList()).doesNotContain(DeliveryPhase.TEST_RESULT)
        assertThat(t.qaHandedOverAt).isNotNull()
        assertThat(taskLog.textAppendedTo(t)).contains("No Testing phase")
    }

    @Test
    fun `a task that vanished mid hand-over is a 409 and nothing stale is written back`() {
        val t = task()
        `when`(jiraClient.getIssue("ACME-77")).thenReturn(issue(qaUsers = listOf("Nataliya")))
        // Loaded for the checks, then for the hand-over itself — and gone by the time the Jira results are written.
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t), Optional.of(t), Optional.empty())

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, handedOver()) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("409")
            .hasMessageContaining("disappeared")
        assertThat(t.qaHandedOverAt).describedAs("the hand-over itself was written").isNotNull()
        // The Jira results found no task to go onto; merging a copy back would have re-inserted a deleted row.
        assertThat(t.qaTester).isNull()
    }

    @Test
    fun `a hand-over summary ending in a period does not read double`() {
        val t = task()

        qaAgentService.submitResult(t.id!!, handedOver("nobody can deploy this."))

        assertThat(comments)
            .singleElement()
            .asString()
            .contains("nobody can deploy this. Testing continues")
            .doesNotContain("..")
    }

    @Test
    fun `a report on a handed-over task is a 409`() {
        autoApprove()
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.PREPARATION)
        t.qaHandedOverAt = Instant.now()

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, result("PASSED")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("409")
            .hasMessageContaining("handed over")
        verify(deliveryService, never()).approveQaOnAgentPass(t.id!!)
        assertThat(comments).isEmpty()
    }

    @Test
    fun `NEED_HUMAN on Test result cannot drop the phase the task is on`() {
        val t = task(phase = DeliveryPhase.TEST_RESULT, startedPhase = DeliveryPhase.PREPARATION)

        qaAgentService.submitResult(t.id!!, handedOver())

        assertThat(t.phasesList()).contains(DeliveryPhase.TEST_RESULT)
        assertThat(t.qaHandedOverAt).isNotNull()
    }

    @Test
    fun `a hand-over needs no deploy, and the mode changes nothing`() {
        autoApprove()
        val t = task(startedPhase = null)

        val response = qaAgentService.submitResult(t.id!!, handedOver())

        assertThat(response.handedOver).isTrue()
        verify(deliveryService, never()).approveQaOnAgentPass(t.id!!)
    }

    @Test
    fun `a hand-over removes the sync label from the issue and from the mirror`() {
        `when`(settings.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "")).thenReturn("Cruise")
        val t = task()
        t.jiraLabels = "Cruise,dev.testing"

        qaAgentService.submitResult(t.id!!, handedOver())

        verify(jiraClient).removeLabel("ACME-77", "Cruise")
        assertThat(t.jiraLabelsList()).containsExactly("dev.testing")
    }

    @Test
    fun `no sync label configured means no label is touched`() {
        val t = task()
        t.jiraLabels = "Cruise"

        qaAgentService.submitResult(t.id!!, handedOver())

        verify(jiraClient, never()).removeLabel(anyString(), anyString())
        assertThat(t.jiraLabelsList()).containsExactly("Cruise")
    }

    @Test
    fun `a hand-over records the issue's QA field as the tester`() {
        val t = task()
        `when`(jiraClient.getIssue("ACME-77")).thenReturn(issue(qaUsers = listOf("Jane QA", "Max Tester")))

        qaAgentService.submitResult(t.id!!, handedOver())

        assertThat(t.qaTester).isEqualTo("Jane QA,Max Tester")
    }

    @Test
    fun `Jira failing on the hand-over loses nothing but the note`() {
        `when`(settings.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "")).thenReturn("Cruise")
        val t = task()
        t.jiraLabels = "Cruise"
        doThrow(RuntimeException("jira down")).`when`(jiraClient).removeLabel(anyString(), anyString())
        `when`(jiraClient.getIssue(anyString())).thenThrow(RuntimeException("jira down"))

        val response = qaAgentService.submitResult(t.id!!, handedOver())

        assertThat(response.handedOver).isTrue()
        assertThat(t.qaHandedOverAt).isNotNull()
        assertThat(t.qaTester).isNull()
        // The mirror only follows a removal that happened.
        assertThat(t.jiraLabelsList()).containsExactly("Cruise")
        assertThat(taskLog.textAppendedTo(t)).contains("Could not remove the Jira label Cruise", "Could not read the QA field: jira down")
    }

    @Test
    fun `a hand-over comment Jira refused is said on the card`() {
        val t = task()
        `when`(jiraClient.addMultilineCommentWithMentions(anyString(), anyString(), anyList())).thenThrow(RuntimeException("jira down"))

        val response = qaAgentService.submitResult(t.id!!, handedOver())

        assertThat(response.handedOver).isTrue()
        assertThat(taskLog.textAppendedTo(t)).contains("Could not tell the task's people: ACME-77: jira down")
    }

    @Test
    fun `a refused advance keeps the hand-over and says so on the card`() {
        val t = task()
        `when`(deliveryService.advanceOnQaHandover(t.id!!))
            .thenThrow(IllegalStateException("Cannot advance: current phase status is RUNNING"))

        val response = qaAgentService.submitResult(t.id!!, handedOver())

        assertThat(response.handedOver).isTrue()
        assertThat(t.qaHandedOverAt).isNotNull()
        assertThat(t.phase).isEqualTo(DeliveryPhase.PREPARATION)
        assertThat(taskLog.textAppendedTo(t)).contains("HAND-OVER DID NOT MOVE THE TASK", "Cannot advance")
    }

    @Test
    fun `a handed-over task is never offered again`() {
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.PREPARATION)
        t.qaHandedOverAt = Instant.now()
        t.qaAgentResolution = "NEED_HUMAN"
        t.qaAgentResolutionPhase = DeliveryPhase.PREPARATION

        assertThat(qaAgentService.available()).isEmpty()
    }

    // ── Clarification ────────────────────────────────────────────────────────────

    @Test
    fun `a question opens a round, hides the task and lands on the issue with a mention`() {
        val t = task(startedPhase = null)
        `when`(jiraClient.getIssue("ACME-77")).thenReturn(issue(assigneeAccountId = "acc-dev"))

        val response = qaAgentService.submitResult(t.id!!, asks())

        val round = t.qaClarifications.single()
        assertThat(round.round).isEqualTo(1)
        assertThat(round.phase).isEqualTo(DeliveryPhase.PREPARATION)
        assertThat(round.question).isEqualTo("Which tenant should the import run against?")
        assertThat(round.questionCommentId).isEqualTo("10001")
        assertThat(round.questionPostedAt).isEqualTo(Instant.parse("2026-10-02T09:00:00Z"))
        assertThat(round.answeredAt).isNull()
        verify(jiraClient).addMultilineCommentWithMentions(
            eqOf("ACME-77"),
            containsText("QA agent asks the mentor (round 1/3): Which tenant should the import run against?"),
            eqOf(listOf("acc-dev")),
        )
        assertThat(t.qaAgentResolution).isEqualTo("NEED_CLARIFICATION")
        assertThat(t.qaAgentResolutionPhase).isEqualTo(DeliveryPhase.PREPARATION)
        assertThat(t.qaHandedOverAt).isNull()
        assertThat(t.phasesList()).contains(DeliveryPhase.TEST_RESULT)
        assertThat(taskLog.textAppendedTo(t)).contains("QA AGENT: NEED_CLARIFICATION", "Question for the mentor (round 1/3)")
        assertThat(qaAgentService.available()).isEmpty()
        assertThat(response.resolution).isEqualTo("NEED_CLARIFICATION")
        assertThat(response.questionPosted).isTrue()
        assertThat(response.clarificationRound).isEqualTo(1)
        assertThat(response.handedOver).isFalse()
        assertThat(response.taskClosed).isFalse()
    }

    @Test
    fun `askTo MENTOR mentions the assignee and says who the question is for`() {
        val t = task()
        `when`(jiraClient.getIssue("ACME-77")).thenReturn(issue(assigneeAccountId = "acc-dev", reporterAccountId = "acc-pm"))

        qaAgentService.submitResult(t.id!!, asks(askTo = "mentor"))

        verify(jiraClient).addMultilineCommentWithMentions(
            eqOf("ACME-77"),
            containsText("QA agent asks the mentor (round 1/3)"),
            eqOf(listOf("acc-dev")),
        )
        assertThat(taskLog.textAppendedTo(t)).contains("Question for the mentor")
    }

    @Test
    fun `askTo PO mentions the reporter — Jira has no product-owner field`() {
        val t = task()
        `when`(jiraClient.getIssue("ACME-77")).thenReturn(issue(assigneeAccountId = "acc-dev", reporterAccountId = "acc-pm"))

        qaAgentService.submitResult(t.id!!, asks(askTo = "PO"))

        verify(jiraClient).addMultilineCommentWithMentions(eqOf("ACME-77"), containsText("asks the PO (round 1/3)"), eqOf(listOf("acc-pm")))
    }

    @Test
    fun `an unknown askTo is a 422 before anything is written`() {
        val t = task()

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, asks(askTo = "CEO")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("askTo must be one of PO, MENTOR")
        assertThat(t.qaClarifications).isEmpty()
        assertThat(t.qaAgentResolution).isNull()
        assertThat(comments).isEmpty()
    }

    @Test
    fun `a question without text is a 422 before anything is written`() {
        val t = task()

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, asks(question = "  ")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("question is required")
        assertThat(t.qaClarifications).isEmpty()
        assertThat(t.qaAgentResolution).isNull()
        assertThat(comments).isEmpty()
    }

    @Test
    fun `the mention falls back to the reporter, then to nobody`() {
        val t = task()
        `when`(jiraClient.getIssue("ACME-77")).thenReturn(issue(reporterAccountId = "acc-pm"))
        qaAgentService.submitResult(t.id!!, asks())
        verify(jiraClient).addMultilineCommentWithMentions(eqOf("ACME-77"), containsText("round 1/3"), eqOf(listOf("acc-pm")))

        t.clearQaAgentVerdict() // the sync does this when the answer arrives
        `when`(jiraClient.getIssue("ACME-77")).thenReturn(issue())
        qaAgentService.submitResult(t.id!!, asks("Second question?"))
        verify(jiraClient).addMultilineCommentWithMentions(eqOf("ACME-77"), containsText("round 2/3"), eqOf(emptyList()))
    }

    @Test
    fun `a question Jira refused is still recorded, and the answer says so`() {
        val t = task()
        `when`(jiraClient.addMultilineCommentWithMentions(anyString(), anyString(), anyList()))
            .thenThrow(RuntimeException("jira down"))

        val response = qaAgentService.submitResult(t.id!!, asks())

        assertThat(response.questionPosted).isFalse()
        assertThat(response.clarificationRound).isEqualTo(1)
        val round = t.qaClarifications.single()
        assertThat(round.questionCommentId).isNull()
        assertThat(round.questionPostedAt).isNull()
        assertThat(t.qaAgentResolution).isEqualTo("NEED_CLARIFICATION")
        assertThat(taskLog.textAppendedTo(t)).contains("could not be posted")
    }

    @Test
    fun `rounds count up, and the one past the limit becomes a hand-over`() {
        val t = task(startedPhase = null)
        t.qaClarifications += answeredRound(t, 1)
        t.qaClarifications += answeredRound(t, 2)
        t.qaClarifications += answeredRound(t, 3)

        val response = qaAgentService.submitResult(t.id!!, asks("q4?"))

        assertThat(response.resolution).isEqualTo("NEED_HUMAN")
        assertThat(response.handedOver).isTrue()
        assertThat(response.clarificationRound).isNull()
        assertThat(t.qaClarifications).hasSize(3)
        assertThat(t.qaHandedOverAt).isNotNull()
        assertThat(t.qaAgentResolution).isEqualTo("NEED_HUMAN")
        assertThat(taskLog.textAppendedTo(t)).contains("over the limit of 3", "q4?")
        assertThat(comments).singleElement().asString().contains("after 3 clarification rounds", "q4?")
        verify(deliveryService).advanceOnQaHandover(t.id!!)
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), containsText("QA agent asks"), anyList())
    }

    @Test
    fun `the round limit is a setting`() {
        `when`(settings.getInt(DeliverySettingKeys.QA_CLARIFICATION_MAX_ROUNDS, 3)).thenReturn(1)
        val t = task()
        t.qaClarifications += answeredRound(t, 1)

        val response = qaAgentService.submitResult(t.id!!, asks("q2?"))

        assertThat(response.handedOver).isTrue()
    }

    @Test
    fun `a second question while one is open is a 409, a hand-over is not`() {
        val t = task()
        qaAgentService.submitResult(t.id!!, asks())

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, asks("again?")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("409")
            .hasMessageContaining("waiting for an answer")
        assertThatThrownBy { qaAgentService.submitResult(t.id!!, result("PASSED")) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("409")
            .hasMessageContaining("waiting for an answer")

        val response = qaAgentService.submitResult(t.id!!, handedOver())

        assertThat(response.handedOver).isTrue()
        assertThat(t.qaClarifications).hasSize(1)
    }

    @Test
    fun `a person moving the phase past an open question lets the agent report again`() {
        val t = task()
        qaAgentService.submitResult(t.id!!, asks())
        t.phase = DeliveryPhase.TESTING // a person approved Preparation; advance leaves the verdict alone

        assertThat(qaAgentService.available()).hasSize(1)
        qaAgentService.submitResult(t.id!!, result())

        assertThat(t.qaAgentResolution).isEqualTo("PASSED")
        assertThat(t.qaAgentResolutionPhase).isEqualTo(DeliveryPhase.TESTING)
        assertThat(t.qaClarifications.single().answeredAt).isNull()
    }

    @Test
    fun `a task that moved on while the question was posted is a 409`() {
        val t = task()
        // Re-loaded after the Jira calls: a person approved Preparation meanwhile.
        val moved = DeliveryTask(issueKey = "ACME-77", phase = DeliveryPhase.TESTING, summary = "checkout flow")
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(moved, t.id)
        `when`(taskRepository.findById(t.id!!)).thenReturn(Optional.of(t), Optional.of(moved))

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, asks()) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("409")
            .hasMessageContaining("moved on")
        assertThat(t.qaClarifications).isEmpty()
        assertThat(moved.qaClarifications).isEmpty()
    }

    @Test
    fun `two questions racing for the same round end as a 409, not a 500`() {
        val t = task()
        transactions.commitFailure = DataIntegrityViolationException("uq_qa_clarification_round")

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, asks()) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("409")
            .hasMessageContaining("another question")
        // The round that lost was never recorded, so the log must not claim it was asked.
        assertThat(taskLog.textAppendedTo(t)).doesNotContain("NEED_CLARIFICATION")
    }

    @Test
    fun `an issue that cannot be read still gets the question, with nobody mentioned`() {
        val t = task()
        `when`(jiraClient.getIssue("ACME-77")).thenThrow(RuntimeException("jira slow"))

        val response = qaAgentService.submitResult(t.id!!, asks())

        assertThat(response.questionPosted).isTrue()
        verify(jiraClient).addMultilineCommentWithMentions(eqOf("ACME-77"), containsText("round 1/3"), eqOf(emptyList()))
        assertThat(taskLog.textAppendedTo(t)).contains("(nobody could be mentioned: jira slow)")
    }

    @Test
    fun `the round limit counts questions from every QA phase`() {
        `when`(settings.getInt(DeliverySettingKeys.QA_CLARIFICATION_MAX_ROUNDS, 3)).thenReturn(1)
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.PREPARATION)
        t.qaClarifications += answeredRound(t, 1) // asked on PREPARATION

        val response = qaAgentService.submitResult(t.id!!, asks("q2?"))

        assertThat(response.handedOver).isTrue()
        assertThat(t.qaClarifications).hasSize(1)
        verify(jiraClient, never()).addMultilineCommentWithMentions(anyString(), containsText("QA agent asks"), anyList())
    }

    @Test
    fun `the queue carries every round with the answers the sync captured`() {
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.PREPARATION)
        t.qaClarifications +=
            QaClarification(
                taskId = t.id!!,
                phase = DeliveryPhase.PREPARATION,
                round = 1,
                question = "Which tenant?",
                askedAt = Instant.parse("2026-10-02T09:00:00Z"),
                questionCommentId = "10001",
                questionPostedAt = Instant.parse("2026-10-02T09:00:01Z"),
                answeredAt = Instant.parse("2026-10-02T10:00:00Z"),
                answeredBy = "Jane Doe",
                answerComments =
                    QaClarificationComments.encode(
                        listOf(QaClarificationComment("Jane Doe", Instant.parse("2026-10-02T10:00:00Z"), "acme-sandbox")),
                    ),
            )

        val offered = qaAgentService.available().single()

        val round = offered.clarifications.single()
        assertThat(round.round).isEqualTo(1)
        assertThat(round.phase).isEqualTo(DeliveryPhase.PREPARATION)
        assertThat(round.question).isEqualTo("Which tenant?")
        assertThat(round.answeredBy).isEqualTo("Jane Doe")
        assertThat(round.answeredAt).isEqualTo(Instant.parse("2026-10-02T10:00:00Z"))
        assertThat(round.comments.map { it.text }).containsExactly("acme-sandbox")
        assertThat(round.questionPosted).isTrue()
    }

    @Test
    fun `a task with no questions carries an empty list`() {
        task()

        assertThat(qaAgentService.available().single().clarifications).isEmpty()
    }

    // ── The document ─────────────────────────────────────────────────────────────

    /**
     * With no store selected the report used to be a file in the task's working copy — never committed, so it went with
     * the worktree once the task was done. The store keeps it now: the selected ones, or the portal's own copy, which
     * lives outside every repository. No working copy is prepared for it.
     */
    @Test
    fun `the report is kept by the store, the portal's own copy when none is selected`() {
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.TESTING)

        val response = qaAgentService.submitResult(t.id!!, result().copy(document = QaResultDocument(content = "# QA — ACME-77\n")))

        assertThat(response.documentSaved).isTrue()
        verify(documentStore).saveOwnCopy("ACME-77", "backend", "qa-results.md", "# QA — ACME-77\n")
        verify(workspaceManager, never()).prepare(anyString(), anyString(), anyOfType(WorkspaceSpec::class.java))
    }

    @Test
    fun `a filename trying to escape the docs directory falls back to the phase's own`() {
        val t = task(phase = DeliveryPhase.PREPARATION)

        qaAgentService.submitResult(t.id!!, result().copy(document = QaResultDocument(filename = "../../etc/passwd", content = "x")))

        verify(documentStore).saveOwnCopy("ACME-77", "backend", "qa-preparation.md", "x")
    }

    @Test
    fun `a report that cannot be kept loses the document, not the verdict`() {
        doThrow(RuntimeException("bucket on fire"))
            .`when`(documentStore)
            .saveOwnCopy(anyString(), anyString(), anyString(), anyString())
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.PREPARATION)

        val response = qaAgentService.submitResult(t.id!!, result().copy(document = QaResultDocument(content = "everything passed")))

        assertThat(response.documentSaved).isFalse()
        assertThat(response.resolution).isEqualTo("PASSED")
        assertThat(t.qaAgentResolution).isEqualTo("PASSED")
        assertThat(taskLog.textAppendedTo(t)).contains("could not be filed")
    }

    /** The portal's own copy is read with no store selected too — it is where the earlier QA phase's report now is. */
    @Test
    fun `the offer carries the store's documents and the working copy's, the store's first`(
        @TempDir base: File,
    ) {
        task()
        `when`(documentStore.list("ACME-77", "backend")).thenReturn(listOf("qa-preparation.md", "plan.md"))
        `when`(documentStore.read("ACME-77", "backend", "qa-preparation.md")).thenReturn("deployed")
        `when`(documentStore.read("ACME-77", "backend", "plan.md")).thenReturn("the stored plan")
        `when`(workspaceManager.sessionDir("backend", "ACME-77-AI-x")).thenReturn(base)
        File(base, "docs/ACME-77").mkdirs()
        File(base, "docs/ACME-77/plan.md").writeText("the worktree's plan")
        File(base, "docs/ACME-77/implement.md").writeText("what was built")

        val docs = qaAgentService.available().single().docs

        assertThat(docs).isEqualTo(
            mapOf("implement.md" to "what was built", "plan.md" to "the stored plan", "qa-preparation.md" to "deployed"),
        )
    }

    /** S3 taken off the targets: what only it holds is still offered, after everything newer. */
    @Test
    fun `documents only a store no longer selected holds are offered last`(
        @TempDir base: File,
    ) {
        task()
        val retired = Mockito.mock(PhaseDocumentStore::class.java)
        `when`(documentStore.retired()).thenReturn(retired)
        `when`(retired.list("ACME-77", "backend")).thenReturn(listOf("plan.md", "research.md"))
        `when`(retired.read("ACME-77", "backend", "plan.md")).thenReturn("the plan from before the switch")
        `when`(retired.read("ACME-77", "backend", "research.md")).thenReturn("research only S3 has")
        `when`(workspaceManager.sessionDir("backend", "ACME-77-AI-x")).thenReturn(base)
        File(base, "docs/ACME-77").mkdirs()
        File(base, "docs/ACME-77/plan.md").writeText("the worktree's plan")

        val docs = qaAgentService.available().single().docs

        assertThat(docs).isEqualTo(mapOf("plan.md" to "the worktree's plan", "research.md" to "research only S3 has"))
    }

    // ── The guards ───────────────────────────────────────────────────────────────

    @Test
    fun `reporting on a task that is not in a QA phase is a 409`() {
        val t = task(phase = DeliveryPhase.IMPLEMENT)

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, result()) }
            .isInstanceOf(ResponseStatusException::class.java)
            .hasMessageContaining("not a QA phase")
    }

    @Test
    fun `reporting before the deploy happened is a 409`() {
        val t = task(startedPhase = null)

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, result()) }
            .hasMessageContaining("has not been deployed yet")
    }

    /**
     * The shape the 038 migration left behind: it moved the old QA clock onto TESTING and wrote PREPARATION
     * into the same task's phase list, so the deploy that really happened is recorded under a phase name
     * that is not PREPARATION. Reading PREPARATION alone called these tasks undeployed forever — and nothing
     * could clear it, since Start QA (which would stamp the missing row) only runs in the Preparation phase
     * the task had already left.
     */
    @Test
    fun `a task whose clock was migrated onto Testing counts as deployed`() {
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.TESTING)

        val response = qaAgentService.submitResult(t.id!!, result())

        assertThat(response.resolution).isEqualTo("PASSED")
        assertThat(t.qaAgentResolution).isEqualTo("PASSED")
        assertThat(t.qaAgentResolutionPhase).isEqualTo(DeliveryPhase.TESTING)
    }

    @Test
    fun `the queue reports the migrated clock as the start time`() {
        task(phase = DeliveryPhase.TESTING, startedPhase = DeliveryPhase.TESTING)

        assertThat(qaAgentService.available().first().qaStartedAt).isNotNull()
    }

    @Test
    fun `a task past Preparation with no clock at all is still undeployed`() {
        // The guard has to keep meaning something: widening it to the whole QA group must not turn into
        // "anything past Preparation is deployed", or a task nobody ever deployed could be reported on.
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = null)

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, result()) }
            .hasMessageContaining("has not been deployed yet")
    }

    @Test
    fun `a phase list without Preparation waits for no deploy`() {
        val t = task(phase = DeliveryPhase.TESTING, startedPhase = null)
        t.phases = "IMPLEMENT,REVIEW,TESTING"

        val response = qaAgentService.submitResult(t.id!!, result())

        assertThat(response.resolution).isEqualTo("PASSED")
    }

    @Test
    fun `an unknown verdict is refused before anything is written`() {
        val t = task()

        assertThatThrownBy { qaAgentService.submitResult(t.id!!, result(resolution = "MAYBE")) }
            .hasMessageContaining("must be one of PASSED, FAILED, NEED_HUMAN, NEED_CLARIFICATION")
        assertThat(t.qaAgentResolution).isNull()
        assertThat(comments).isEmpty()
    }

    @Test
    fun `an unknown task is a 404`() {
        val unknown = UUID.randomUUID()
        `when`(taskRepository.findById(unknown)).thenReturn(Optional.empty())

        assertThatThrownBy { qaAgentService.submitResult(unknown, result()) }.hasMessageContaining("unknown task")
    }
}
