package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.HandoverField
import com.synder.cruise.delivery.config.JiraHandoverSettings
import com.synder.cruise.delivery.docs.PhaseDocumentReader
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.JiraHandover
import com.synder.cruise.delivery.domain.JiraHandoverState
import com.synder.cruise.delivery.domain.JiraHandoverTrigger
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.TaskLink
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.execution.ExecutionSpec
import com.synder.cruise.delivery.execution.PhaseExecutor
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.external.service.ExecutorChoice
import com.synder.cruise.delivery.external.service.ExternalAgentDispatchService
import com.synder.cruise.delivery.external.service.PhaseExecutorPolicyService
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.JiraHandoverRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.integration.JiraApiException
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.shared.jpa.BaseEntity
import java.io.File
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.dao.DataIntegrityViolationException

@Suppress("UNCHECKED_CAST")
private fun <T> anyOf(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/**
 * The QA hand-over that approving REVIEW starts: which fields it writes, who answers, what the local session is given, what
 * happens with its answer, every way it can end without the fields written — all of which leave the review waiting for
 * approval — what the card shows, and Fill in by hand. The attempts table is a list here, holding the portal to one
 * running attempt per task the way the unique index does.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class JiraHandoverServiceTest {
    @Mock lateinit var repository: DeliveryTaskRepository

    @Mock lateinit var settings: DeliverySettingsResolver

    @Mock lateinit var handovers: JiraHandoverRepository

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var jiraContextReader: JiraPhaseContextReader

    @Mock lateinit var phaseExecutorPolicyService: PhaseExecutorPolicyService

    @Mock lateinit var externalAgentDispatchService: ExternalAgentDispatchService

    @Mock lateinit var phaseExecutor: PhaseExecutor

    @Mock lateinit var sessions: AgentSessionManager

    @Mock lateinit var git: GitExecutor

    @Mock lateinit var documents: PhaseDocumentReader

    /** A real identity over mocked stores: it runs the block it is given, under the portal's own account. */
    private val identity = noPersonalTokens()

    @Mock lateinit var prReviewMonitorService: PrReviewMonitorService

    @Mock lateinit var deliveryService: DeliveryService

    @Mock lateinit var executions: PhaseExecutionRepository

    /** The tasks' links: none unless a test links a Jira issue. */
    @Mock lateinit var links: TaskLinkRepository

    @TempDir lateinit var repos: File

    private val taskLog by lazy { taskLogSpy(repository) }

    private lateinit var jiraHandoverService: JiraHandoverService

    private lateinit var task: DeliveryTask

    /** The jira_handovers table: every attempt, oldest first. */
    private val attempts = mutableListOf<JiraHandover>()

    private var spec: ExecutionSpec? = null
    private var sink: SessionSink? = null
    private var onDone: ((UUID, Boolean) -> Unit)? = null

    private val id: UUID get() = task.id!!

    private val answer =
        """{"whatToTestOnTopOfTheTicket":["A refund with no reason gets the memo \"Refund\""],""" +
            """"whatElseCouldBeAffected":[],"migrationConfig":[]}"""

    @BeforeEach
    fun setUp() {
        task = task()
        `when`(repository.findById(anyOf(UUID::class.java))).thenAnswer { Optional.of(task) }
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.absolutePath)
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("production")
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn("acme-org")
        `when`(settings.getString(DeliverySettingKeys.PRIMARY_REPO, "")).thenReturn("core")
        `when`(settings.getInt(DeliverySettingKeys.QA_HANDOVER_AGENT_WAIT_MINUTES, 15)).thenReturn(15)
        writes(notes = "customfield_10002", migration = "customfield_10003")
        table()
        `when`(phaseExecutorPolicyService.reviewReworkExecutor(anyOf(DeliveryTask::class.java), ArgumentMatchers.nullable(String::class.java)))
            .thenReturn(ExecutorChoice.LOCAL)
        `when`(sessions.sideSessionSink(anyOf(UUID::class.java), ArgumentMatchers.anyString())).thenAnswer { quietSink(it.arguments[0] as UUID) }
        `when`(prReviewMonitorService.prepareWorkspace("core", "ACME-1310-AI-refund-reason")).thenAnswer {
            File(repos, "core").mkdirs()
            "core"
        }
        `when`(git.run(File(repos, "core"), listOf("diff", "origin/production...HEAD"))).thenReturn(GitResult(true, 0, "diff --git a/m b/m\n+memo"))
        `when`(documents.read("ACME-1310", "core", "ACME-1310-AI-refund-reason", listOf("implement.md", "review.md")))
            .thenReturn(mapOf("implement.md" to "# Executive Summary\nDone."))
        `when`(
            phaseExecutor.startWithSink(
                anyOf(ExecutionSpec::class.java),
                anyOf(SessionSink::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenAnswer {
            spec = it.arguments[0] as ExecutionSpec
            sink = it.arguments[1] as SessionSink
            onDone = it.arguments[3] as (UUID, Boolean) -> Unit
            true
        }
        jiraHandoverService =
            JiraHandoverService(
                repository,
                taskWriter(repository),
                taskLog,
                settings,
                JiraHandoverSettings(settings),
                handovers,
                jiraClient,
                jiraContextReader,
                TaskJiraStatusService(jiraClient, settings, links),
                phaseExecutorPolicyService,
                externalAgentDispatchService,
                phaseExecutor,
                sessions,
                git,
                documents,
                identity,
                ObjectMapper(),
                executions,
                prReviewMonitorService,
                deliveryService,
            )
    }

    /** What Settings has the hand-over write: the switch on, and each field's custom field id or "off". */
    private fun writes(
        notes: String,
        migration: String,
        on: Boolean = true,
    ) {
        `when`(settings.getBoolean(DeliverySettingKeys.QA_HANDOVER_ENABLED, false)).thenReturn(on)
        `when`(settings.getString(DeliverySettingKeys.QA_HANDOVER_NOTES_FIELD, "off")).thenReturn(notes)
        `when`(settings.getString(DeliverySettingKeys.QA_HANDOVER_MIGRATION_FIELD, "off")).thenReturn(migration)
    }

    /** The repository over [attempts], with the unique index on a task's running attempt. */
    private fun table() {
        `when`(handovers.saveAndFlush(anyOf(JiraHandover::class.java))).thenAnswer {
            val attempt = it.arguments[0] as JiraHandover
            if (attempts.none { a -> a === attempt }) {
                if (attempts.any { a -> a.taskId == attempt.taskId && a.state == JiraHandoverState.RUNNING }) {
                    throw DataIntegrityViolationException("duplicate key value violates unique constraint \"uq_jira_handovers_running\"")
                }
                attempts += attempt
            }
            attempt
        }
        `when`(handovers.lockRunning(anyOf(UUID::class.java))).thenAnswer { inv ->
            attempts.lastOrNull { it.taskId == inv.arguments[0] && it.state == JiraHandoverState.RUNNING }
        }
        `when`(handovers.findFirstByTaskIdAndStateOrderByStartedAtDesc(anyOf(UUID::class.java), anyOf(JiraHandoverState::class.java)))
            .thenAnswer { inv -> attempts.lastOrNull { it.taskId == inv.arguments[0] && it.state == inv.arguments[1] } }
        `when`(handovers.findFirstByTaskIdOrderByStartedAtDesc(anyOf(UUID::class.java))).thenAnswer { inv ->
            attempts.lastOrNull { it.taskId == inv.arguments[0] }
        }
    }

    private fun task(
        phases: String = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
        phase: DeliveryPhase = DeliveryPhase.REVIEW,
        prUrl: String? = "https://github.com/acme-org/core/pull/7602",
        tracker: TaskTracker = TaskTracker.JIRA,
    ): DeliveryTask {
        val t =
            DeliveryTask(
                issueKey = "ACME-1310",
                summary = "Refund reason in the memo",
                phases = phases,
                phase = phase,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
                tracker = tracker,
            )
        val taskId = UUID.randomUUID()
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(t, taskId)
        t.repoTargets.add(DeliveryRepoTarget(taskId = taskId, repo = "core", branch = "ACME-1310-AI-refund-reason", prUrl = prUrl))
        return t
    }

    private fun quietSink(key: UUID) =
        object : SessionSink {
            override val key = key
            override val workingDir: String? = null
            override val wsChannelId: String? = null

            override fun onStart() {}

            override fun onStartFailure() {}

            override fun appendLog(text: String) {}

            override fun onFinish(success: Boolean) {}
        }

    private fun approve() = jiraHandoverService.start(id, JiraHandoverTrigger.APPROVE, "kate@acme.example")

    private fun sessionAnswers(text: String?) {
        text?.let { sink!!.onResultText(it) }
        onDone!!.invoke(id, true)
    }

    private fun expectedNotes(first: String) = "What to test on top of the ticket:\n- $first\n\nWhat else could be affected:\nNothing to add."

    private val emptyNotes = "What to test on top of the ticket:\nNothing to add.\n\nWhat else could be affected:\nNothing to add."

    private fun attempt(): JiraHandover = attempts.last()

    /** A hand-over of the task that failed: [notes] and [migration] what it made, when Jira was what refused them. */
    private fun failedBefore(
        notes: String? = null,
        migration: String? = null,
    ): JiraHandover =
        JiraHandover(taskId = id, phase = DeliveryPhase.REVIEW, trigger = JiraHandoverTrigger.APPROVE, requestedBy = "kate@acme.example")
            .apply {
                fail("Jira did not take the fields: Field 'customfield_10002' cannot be set")
                qaNotes = notes
                migrationConfig = migration
            }.also { attempts += it }

    // ── Where it applies ─────────────────────────────────────────────────────────

    @Test
    fun `leaving REVIEW hands over, into QA or to DONE, and nothing else does`() {
        assertThat(jiraHandoverService.appliesTo(task())).isTrue()
        assertThat(jiraHandoverService.appliesTo(task(phases = "IMPLEMENT,REVIEW"))).isTrue()
        assertThat(jiraHandoverService.appliesTo(task(phase = DeliveryPhase.IMPLEMENT))).isFalse()
        assertThat(jiraHandoverService.appliesTo(task(phase = DeliveryPhase.PLAN))).isFalse()
    }

    /** A task whose phases have no REVIEW reaches QA straight from IMPLEMENT — and still with its fields written. */
    @Test
    fun `a task without REVIEW hands over on leaving IMPLEMENT`() {
        assertThat(jiraHandoverService.appliesTo(task(phases = "IMPLEMENT,PREPARATION,TESTING", phase = DeliveryPhase.IMPLEMENT))).isTrue()
    }

    /** A Jira without these custom fields switches the step off — or both fields — and approving moves the task on at once. */
    @Test
    fun `switched off in Settings, or with both fields off, nothing is handed over`() {
        writes(notes = "customfield_10002", migration = "customfield_10003", on = false)
        assertThat(jiraHandoverService.appliesTo(task())).isFalse()
        assertThatThrownBy { approve() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("switched off in Settings")

        writes(notes = "off", migration = "off")
        assertThat(jiraHandoverService.appliesTo(task())).isFalse()

        writes(notes = "off", migration = "customfield_10003")
        assertThat(jiraHandoverService.appliesTo(task())).isTrue()
    }

    // ── A task that skips QA ─────────────────────────────────────────────────────

    /** No QA phase follows: the release is all that is handed over to, so the run is asked for Migration config alone. */
    @Test
    fun `a task with no QA after REVIEW asks the session for Migration config alone and says QA was skipped`() {
        task = task(phases = "IMPLEMENT,REVIEW")

        approve()
        sessionAnswers(
            """{"whatToTestOnTopOfTheTicket":["Refunds keep their memo"],"whatElseCouldBeAffected":["Exports"],""" +
                """"migrationConfig":[{"repo":"core","change":"Run the memo backfill"}]}""",
        )

        val prompt = spec!!.prompt
        assertThat(prompt).contains("release hand-over", "the Jira field Migration config", "This change skips QA", "\"migrationConfig\"")
        assertThat(prompt).doesNotContain("whatToTestOnTopOfTheTicket", "whatElseCouldBeAffected", "QA engineer")
        verify(jiraClient).updateFields(
            "ACME-1310",
            mapOf(
                "customfield_10002" to JiraClient.adfDocMultiline("QA was skipped."),
                "customfield_10003" to JiraClient.adfDocMultiline("- Run the memo backfill"),
            ),
        )
        verify(deliveryService).completeJiraHandover(
            id,
            JiraHandoverTexts("QA was skipped.", "- Run the memo backfill"),
            "local session",
            emptyList(),
            "ACME-1310",
        )
        assertThat(taskLog.textAppendedTo(task))
            .contains("--- RELEASE HAND-OVER (approved by kate@acme.example; QA skipped) — local session ---")
            .doesNotContain("QA HAND-OVER")
    }

    /** With Migration config off there is nothing to ask anybody: Notes for QA says QA was skipped, at once. */
    @Test
    fun `a task with no QA and Migration config off writes QA was skipped without a session`() {
        task = task(phases = "IMPLEMENT,REVIEW")
        writes(notes = "customfield_10002", migration = "off")

        approve()

        assertThat(spec).describedAs("no session is asked").isNull()
        verify(externalAgentDispatchService, never()).dispatchHandover(anyOf(DeliveryTask::class.java), ArgumentMatchers.nullable(String::class.java))
        verify(jiraClient).updateFields("ACME-1310", mapOf("customfield_10002" to JiraClient.adfDocMultiline("QA was skipped.")))
        verify(deliveryService).completeJiraHandover(id, JiraHandoverTexts("QA was skipped.", null), "nothing to work out", emptyList(), "ACME-1310")
    }

    /** An agent on an older brief may answer the QA lists anyway: they are not written, nor reported as left out. */
    @Test
    fun `an agent's QA lists on a task that skips QA are ignored`() {
        task = task(phases = "IMPLEMENT,REVIEW")
        handedToAgent()

        val outcome =
            jiraHandoverService.completeFromAgent(
                id,
                JiraHandoverComposer.parseAnswer("""{"whatToTestOnTopOfTheTicket":["See `Memo.kt`"],"migrationConfig":[]}""", ObjectMapper()),
                "mac-1",
            )!!

        assertThat(outcome.dropped).isEmpty()
        verify(deliveryService).completeJiraHandover(id, JiraHandoverTexts("QA was skipped.", "None"), "agent mac-1", emptyList(), "ACME-1310")
    }

    @Test
    fun `the fields asked about are Settings' own when QA follows, and Migration config alone when it does not`() {
        val both = JiraHandoverSettings(settings).fields()

        assertThat(JiraHandoverService.asked(both, qaFollows = true)).isEqualTo(both)
        assertThat(JiraHandoverService.asked(both, qaFollows = false).ids.keys).containsExactly(HandoverField.MIGRATION_CONFIG)
        writes(notes = "customfield_10002", migration = "off")
        assertThat(JiraHandoverService.asked(JiraHandoverSettings(settings).fields(), qaFollows = false).on).isFalse()
        assertThat(JiraHandoverService.qaFollows(task())).isTrue()
        assertThat(JiraHandoverService.qaFollows(task(phases = "IMPLEMENT,REVIEW"))).isFalse()
    }

    @Test
    fun `the card and Fill in by hand say QA is skipped, and Notes for QA is not the person's to write`() {
        task = task(phases = "IMPLEMENT,REVIEW")
        failedBefore(notes = "QA was skipped.", migration = "- core: run the memo backfill")

        assertThat(jiraHandoverService.cardInfo(task)!!.qaSkipped).isTrue()
        val form = jiraHandoverService.byHandForm(id)
        assertThat(form.qaSkipped).isTrue()
        assertThat(form.issueKey).isEqualTo("ACME-1310")
        assertThat(form.fields.map { it.field to it.readOnly })
            .containsExactly(HandoverField.QA_NOTES to true, HandoverField.MIGRATION_CONFIG to false)
        assertThat(form.fields[0].text).isEqualTo("QA was skipped.")
        assertThat(form.fields[1].text).isEqualTo("- core: run the memo backfill")

        jiraHandoverService.writeByHand(id, "my own notes", "- core: run the memo backfill", "kate@acme.example")

        verify(deliveryService).completeJiraHandover(
            id,
            JiraHandoverTexts("QA was skipped.", "- core: run the memo backfill"),
            "kate@acme.example by hand",
            emptyList(),
            "ACME-1310",
        )
    }

    // ── Which Jira issue ─────────────────────────────────────────────────────────

    /** A task made in Cruise with no Jira issue linked has nowhere to write: approving it is the plain move, and no session runs. */
    @Test
    fun `a task with no Jira issue of its own or linked is not handed over`() {
        task = task(tracker = TaskTracker.NONE)

        assertThat(jiraHandoverService.appliesTo(task)).isFalse()
        assertThatThrownBy { approve() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("has no Jira issue")
        assertThat(spec).isNull()
        assertThat(attempts).isEmpty()
    }

    /** The Jira issue linked to a task is the one its status moves follow — and the one its hand-over fields go to. */
    @Test
    fun `a task linked to a Jira issue writes the fields to that issue`() {
        task = task(tracker = TaskTracker.GITHUB)
        `when`(links.findByTaskIdOrderByCreatedAtAsc(id))
            .thenReturn(listOf(TaskLink(taskId = id, provider = LinkProvider.JIRA, externalId = "ACME-1502")))

        assertThat(jiraHandoverService.appliesTo(task)).isTrue()
        approve()
        sessionAnswers(answer)

        val notes = expectedNotes("A refund with no reason gets the memo \"Refund\"")
        verify(jiraClient).updateFields(
            "ACME-1502",
            mapOf("customfield_10002" to JiraClient.adfDocMultiline(notes), "customfield_10003" to JiraClient.adfDocMultiline("None")),
        )
        verify(jiraClient, times(1)).updateFields(ArgumentMatchers.anyString(), ArgumentMatchers.anyMap())
        verify(deliveryService).completeJiraHandover(
            id,
            JiraHandoverTexts(notes, "None"),
            "local session",
            emptyList(),
            "ACME-1502",
        )
    }

    /** The link was removed while the run worked: nothing is written, and the review is given back saying why. */
    @Test
    fun `a link removed while the run worked fails the attempt instead of writing`() {
        task = task(tracker = TaskTracker.GITHUB)
        `when`(links.findByTaskIdOrderByCreatedAtAsc(id))
            .thenReturn(listOf(TaskLink(taskId = id, provider = LinkProvider.JIRA, externalId = "ACME-1502")))
        approve()
        `when`(links.findByTaskIdOrderByCreatedAtAsc(id)).thenReturn(emptyList())

        sessionAnswers(answer)

        verify(jiraClient, never()).updateFields(ArgumentMatchers.anyString(), ArgumentMatchers.anyMap())
        assertThat(attempt().state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(attempt().error).contains("no Jira issue to write the fields to")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    // ── A local session ──────────────────────────────────────────────────────────

    @Test
    fun `an approval records a running attempt and starts a read-only session, the task waiting in REVIEW`() {
        val written = approve()

        assertThat(written.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(written.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        val a = attempt()
        assertThat(a.taskId).isEqualTo(id)
        assertThat(a.phase).isEqualTo(DeliveryPhase.REVIEW)
        assertThat(a.state).isEqualTo(JiraHandoverState.RUNNING)
        assertThat(a.trigger).isEqualTo(JiraHandoverTrigger.APPROVE)
        assertThat(a.requestedBy).isEqualTo("kate@acme.example")
        assertThat(a.workedBy).isEqualTo("local session")
        val s = spec!!
        assertThat(s.kind).isEqualTo(ExecutionKind.QA_HANDOVER)
        assertThat(s.readOnly).isTrue()
        assertThat(s.readDirs).containsExactly(File(repos, "core").absolutePath)
        assertThat(s.workingDir).isEqualTo(".qa-handover/$id")
        assertThat(s.returnStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(File(repos, ".qa-handover/$id/core.diff").readText()).isEqualTo("diff --git a/m b/m\n+memo")
        assertThat(s.prompt).contains("Change: core.diff", "=== core/implement.md ===", "the Jira fields Notes for QA and Migration config")
        assertThat(taskLog.textAppendedTo(task)).contains("--- QA HAND-OVER (approved by kate@acme.example) — local session ---")
    }

    @Test
    fun `the session's answer becomes the fields Settings names, in one request, and the move is made`() {
        approve()

        sessionAnswers(answer)

        val notes = expectedNotes("A refund with no reason gets the memo \"Refund\"")
        verify(jiraClient).updateFields(
            "ACME-1310",
            mapOf(
                "customfield_10002" to JiraClient.adfDocMultiline(notes),
                "customfield_10003" to JiraClient.adfDocMultiline("None"),
            ),
        )
        verify(deliveryService).completeJiraHandover(id, JiraHandoverTexts(notes, "None"), "local session", emptyList(), "ACME-1310")
    }

    @Test
    fun `a field Settings has switched off is neither asked for nor written`() {
        writes(notes = "customfield_10002", migration = "off")
        approve()

        sessionAnswers(answer)

        val notes = expectedNotes("A refund with no reason gets the memo \"Refund\"")
        assertThat(spec!!.prompt).doesNotContain("migrationConfig")
        verify(jiraClient).updateFields("ACME-1310", mapOf("customfield_10002" to JiraClient.adfDocMultiline(notes)))
        verify(deliveryService).completeJiraHandover(id, JiraHandoverTexts(notes, null), "local session", emptyList(), "ACME-1310")
    }

    @Test
    fun `a session that ends without an answer fails the attempt and gives the review back`() {
        approve()

        sessionAnswers(null)

        assertThat(attempt().state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(attempt().error).isEqualTo("the hand-over session ended without an answer")
        assertThat(attempt().finishedAt).isNotNull()
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(taskLog.textAppendedTo(task)).contains("--- QA HAND-OVER FAILED: the hand-over session ended without an answer ---")
        verify(jiraClient, never()).updateFields(ArgumentMatchers.anyString(), ArgumentMatchers.anyMap())
    }

    @Test
    fun `an answer that cannot be read fails the hand-over with what came back`() {
        approve()

        sessionAnswers("I could not open the diff.")

        assertThat(attempt().error).startsWith("the hand-over session's answer could not be read").contains("I could not open the diff.")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    /** A hand-over the launch gate refuses — the project's Claude subscription paused — fails with the gate's reason. */
    @Test
    fun `a hand-over the launch gate refuses fails at once with its reason, and prepares nothing`() {
        doThrow(
            LocalSessionRefused("Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token"),
        ).`when`(sessions).checkLaunch(anyOf(UUID::class.java), ArgumentMatchers.eq("REVIEW") ?: "REVIEW", ArgumentMatchers.eq(true))

        approve()

        assertThat(attempt().state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(
            attempt().error,
        ).isEqualTo(
            "the hand-over could not start: Claude's usage limit was reached — Backend's queue is paused until a manager resumes it or replaces the token",
        )
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(File(repos, ".qa-handover/$id")).doesNotExist()
        verify(phaseExecutor, never()).startWithSink(
            anyOf(ExecutionSpec::class.java),
            anyOf(SessionSink::class.java),
            ArgumentMatchers.any(),
            ArgumentMatchers.any(),
        )
    }

    @Test
    fun `with no free session slot the hand-over fails at once and its files go`() {
        `when`(
            phaseExecutor.startWithSink(
                anyOf(ExecutionSpec::class.java),
                anyOf(SessionSink::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenReturn(false)

        approve()

        assertThat(attempt().state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(attempt().error).contains("every session slot is busy")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(File(repos, ".qa-handover/$id")).doesNotExist()
    }

    /**
     * A start the launch gate refused — closed since it was asked, the project archived meanwhile — fails with
     * the gate's sentence, not with busy slots that approving again in a minute would not cure.
     */
    @Test
    fun `a hand-over whose session the gate refuses at its start says why, not that the slots are busy`() {
        `when`(
            phaseExecutor.startWithSink(
                anyOf(ExecutionSpec::class.java),
                anyOf(SessionSink::class.java),
                ArgumentMatchers.any(),
                ArgumentMatchers.any(),
            ),
        ).thenReturn(false)
        `when`(
            sessions.launchRefusal(anyOf(UUID::class.java), ArgumentMatchers.eq("REVIEW") ?: "REVIEW", ArgumentMatchers.eq(true)),
        ).thenReturn("Web is archived: none of its work runs on this server")

        approve()

        assertThat(attempt().state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(attempt().error).isEqualTo("Web is archived: none of its work runs on this server")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(File(repos, ".qa-handover/$id")).doesNotExist()
    }

    // ── Jira refusing, and the next attempt ──────────────────────────────────────

    @Test
    fun `fields Jira refuses stay on the failed attempt, and nothing moves`() {
        `when`(
            jiraClient.updateFields(ArgumentMatchers.anyString(), ArgumentMatchers.anyMap()),
        ).thenThrow(RuntimeException("Field 'customfield_10002' cannot be set"))
        approve()

        sessionAnswers(answer)

        val a = attempt()
        assertThat(a.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(a.error).startsWith("Jira did not take the fields")
        assertThat(a.qaNotes).isEqualTo(expectedNotes("A refund with no reason gets the memo \"Refund\""))
        assertThat(a.migrationConfig).isEqualTo("None")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        verify(
            deliveryService,
            never(),
        ).completeJiraHandover(
            anyOf(UUID::class.java),
            anyOf(JiraHandoverTexts::class.java),
            ArgumentMatchers.anyString(),
            ArgumentMatchers.anyList(),
            ArgumentMatchers.anyString(),
        )
    }

    /**
     * Jira took the fields, then the task's move failed. Said as that — the fields are on the issue — and not as a hand-over
     * that wrote nothing; the review is given back instead of left RUNNING behind an attempt nobody will finish, and what
     * was made stays on the attempt for the next try.
     */
    @Test
    fun `fields Jira took and a move that failed give the review back, saying the fields are on the issue`() {
        moveFails()
        approve()

        sessionAnswers(answer)

        verify(jiraClient).updateFields(ArgumentMatchers.anyString(), ArgumentMatchers.anyMap())
        val a = attempt()
        assertThat(a.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(a.error).startsWith("the fields are on the Jira issue, but the task could not move on").contains("could not serialize access")
        assertThat(a.qaNotes).isEqualTo(expectedNotes("A refund with no reason gets the memo \"Refund\""))
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(taskLog.textAppendedTo(task)).contains("the fields are on the Jira issue").doesNotContain("Nothing was written to Jira")
    }

    /** An agent hears the same: the fields landed, and the task did not move. */
    @Test
    fun `an agent whose fields Jira took hears that the move failed`() {
        moveFails()
        handedToAgent()

        val outcome = jiraHandoverService.completeFromAgent(id, JiraHandoverComposer.parseAnswer(answer, ObjectMapper()), "mac-1")!!

        assertThat(outcome.jiraWritten).isTrue()
        assertThat(outcome.error).startsWith("the fields are on the Jira issue, but the task could not move on")
        assertThat(attempt().state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    /** The move after the fields are written fails — the database refusing the transaction that makes it. */
    private fun moveFails() {
        doThrow(IllegalStateException("could not serialize access due to concurrent update"))
            .`when`(deliveryService)
            .completeJiraHandover(
                anyOf(UUID::class.java),
                anyOf(JiraHandoverTexts::class.java),
                ArgumentMatchers.anyString(),
                ArgumentMatchers.anyList(),
                ArgumentMatchers.anyString(),
            )
    }

    /** Approving again is an attempt of its own; the one that failed stays as it ended, with what it made. */
    @Test
    fun `a retry is a new attempt, and the failed one stays on record`() {
        val before = failedBefore(notes = "notes made before", migration = "None")

        approve()

        assertThat(attempts).hasSize(2)
        assertThat(before.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(before.qaNotes).isEqualTo("notes made before")
        assertThat(attempt().state).isEqualTo(JiraHandoverState.RUNNING)
        assertThat(spec).isNotNull()
    }

    // ── Agents, nothing to read, busy ────────────────────────────────────────────

    @Test
    fun `a task an agent implemented is handed to that agent, and no session starts here`() {
        `when`(phaseExecutorPolicyService.reviewReworkExecutor(anyOf(DeliveryTask::class.java), ArgumentMatchers.nullable(String::class.java)))
            .thenReturn(ExecutorChoice(external = true, agentName = "mac-1"))

        val written = approve()

        verify(externalAgentDispatchService).dispatchHandover(anyOf(DeliveryTask::class.java), ArgumentMatchers.eq("mac-1"))
        assertThat(attempt().workedBy).isEqualTo("agent mac-1")
        assertThat(written.phaseStatus).isEqualTo(PhaseStatus.RUNNING)
        assertThat(spec).isNull()
        assertThat(taskLog.textAppendedTo(task)).contains("not taken within 15 min, a local session does")
    }

    @Test
    fun `an agent that will not answer hands the hand-over to a local session`() {
        `when`(phaseExecutorPolicyService.reviewReworkExecutor(anyOf(DeliveryTask::class.java), ArgumentMatchers.nullable(String::class.java)))
            .thenReturn(ExecutorChoice(external = true, agentName = "mac-1"))
        approve()

        jiraHandoverService.runLocally(id, "agent mac-1 did not take it in 15 min")

        assertThat(attempt().workedBy).isEqualTo("local session")
        assertThat(spec!!.readOnly).isTrue()
        assertThat(taskLog.textAppendedTo(task)).contains("--- QA HAND-OVER: agent mac-1 did not take it in 15 min — a local session takes it ---")
    }

    @Test
    fun `a task with no pull request writes the nothing texts without asking anyone`() {
        task = task(prUrl = null)

        approve()

        assertThat(spec).isNull()
        verify(deliveryService).completeJiraHandover(id, JiraHandoverTexts(emptyNotes, "None"), "no pull request to read", emptyList(), "ACME-1310")
    }

    @Test
    fun `nothing starts while something runs on the task, a running hand-over included`() {
        `when`(sessions.isBusy(id)).thenReturn(true)
        assertThatThrownBy { approve() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("Something is running")

        `when`(sessions.isBusy(id)).thenReturn(false)
        approve()
        assertThatThrownBy { approve() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("Something is running")
        assertThat(attempts).hasSize(1)
    }

    /** Two approvals that both passed the checks meet at the unique index: the second is refused, nothing of it kept. */
    @Test
    fun `a second approval racing the first is refused at the index`() {
        `when`(handovers.saveAndFlush(anyOf(JiraHandover::class.java)))
            .thenThrow(DataIntegrityViolationException("duplicate key value violates unique constraint \"uq_jira_handovers_running\""))

        assertThatThrownBy { approve() }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("already being handed over")
        assertThat(spec).isNull()
    }

    /** A running attempt the task left some way that did not end it is over: it cannot block the next one. */
    @Test
    fun `a running attempt the task left behind is ended before a new one starts`() {
        val stale = JiraHandover(taskId = id, phase = DeliveryPhase.REVIEW, trigger = JiraHandoverTrigger.AUTOPILOT, requestedBy = "autopilot")
        attempts += stale

        approve()

        assertThat(stale.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(stale.error).contains("left behind")
        assertThat(attempt().state).isEqualTo(JiraHandoverState.RUNNING)
        assertThat(attempt()).isNotSameAs(stale)
    }

    // ── Agents that go quiet ─────────────────────────────────────────────────────

    private fun handedToAgent(): PhaseExecution {
        `when`(phaseExecutorPolicyService.reviewReworkExecutor(anyOf(DeliveryTask::class.java), ArgumentMatchers.nullable(String::class.java)))
            .thenReturn(ExecutorChoice(external = true, agentName = "mac-1"))
        approve()
        val run =
            PhaseExecution(
                taskId = id,
                kind = ExecutionKind.QA_HANDOVER,
                issueKey = task.issueKey,
                phaseKey = "REVIEW",
                workerId = EXTERNAL_WORKER_ID,
                state = ExecutionState.PENDING,
                requiredAgent = "mac-1",
            )
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(run, UUID.randomUUID())
        return run
    }

    /** What the guarded statement that gives up a waiting run answers: 1 when it abandoned it, 0 when an agent took it first. */
    private fun abandonsWaiting(
        run: PhaseExecution,
        why: String,
        abandoned: Int,
    ) {
        `when`(executions.abandonPending(ArgumentMatchers.eq(run.id!!) ?: run.id!!, ArgumentMatchers.eq(why) ?: why, anyOf(Instant::class.java)))
            .thenReturn(abandoned)
    }

    /** What the guarded statement that gives up a lapsed run answers: 1 when it abandoned it, 0 when a heartbeat came first. */
    private fun abandonsLapsed(
        run: PhaseExecution,
        why: String,
        abandoned: Int,
    ) {
        `when`(executions.abandonExpiredLease(ArgumentMatchers.eq(run.id!!) ?: run.id!!, ArgumentMatchers.eq(why) ?: why, anyOf(Instant::class.java)))
            .thenReturn(abandoned)
    }

    @Test
    fun `a hand-over no agent took in time is given up on and done here`() {
        val waiting = handedToAgent().apply { createdAt = Instant.now().minusSeconds(20 * 60) }
        `when`(executions.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(ExecutionState.PENDING, EXTERNAL_WORKER_ID, ExecutionKind.QA_HANDOVER))
            .thenReturn(listOf(waiting))
        abandonsWaiting(waiting, "agent mac-1 did not take it within 15 min", abandoned = 1)

        jiraHandoverService.sweepAgentHandovers()

        verify(executions).abandonPending(
            ArgumentMatchers.eq(waiting.id!!) ?: waiting.id!!,
            ArgumentMatchers.eq("agent mac-1 did not take it within 15 min") ?: "",
            anyOf(Instant::class.java),
        )
        verify(executions, never()).save(anyOf(PhaseExecution::class.java))
        assertThat(spec!!.readOnly).isTrue()
        assertThat(attempt().workedBy).isEqualTo("local session")
    }

    /** The agent claimed the run after the sweep read it waiting: the run is the agent's, and no session starts here. */
    @Test
    fun `a hand-over an agent took after the sweep read it stays the agent's, and nothing starts here`() {
        val waiting = handedToAgent().apply { createdAt = Instant.now().minusSeconds(20 * 60) }
        `when`(executions.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(ExecutionState.PENDING, EXTERNAL_WORKER_ID, ExecutionKind.QA_HANDOVER))
            .thenReturn(listOf(waiting))
        abandonsWaiting(waiting, "agent mac-1 did not take it within 15 min", abandoned = 0)

        jiraHandoverService.sweepAgentHandovers()

        verify(executions, never()).save(anyOf(PhaseExecution::class.java))
        assertThat(spec).isNull()
        assertThat(attempt().workedBy).isEqualTo("agent mac-1")
        assertThat(attempt().state).isEqualTo(JiraHandoverState.RUNNING)
    }

    @Test
    fun `a hand-over still within its wait is left for the agent`() {
        val waiting = handedToAgent().apply { createdAt = Instant.now().minusSeconds(5 * 60) }
        `when`(executions.findByStateAndWorkerIdAndKindOrderByCreatedAtAsc(ExecutionState.PENDING, EXTERNAL_WORKER_ID, ExecutionKind.QA_HANDOVER))
            .thenReturn(listOf(waiting))

        jiraHandoverService.sweepAgentHandovers()

        assertThat(waiting.state).isEqualTo(ExecutionState.PENDING)
        assertThat(spec).isNull()
    }

    /** A run an agent claimed, whose lease ran out a minute ago, as the sweep reads it. */
    private fun lapsed(): PhaseExecution {
        val taken =
            handedToAgent().apply {
                state = ExecutionState.CLAIMED
                claimedBy = "mac-1"
                leaseExpiresAt = Instant.now().minusSeconds(60)
            }
        `when`(
            executions.findByStateAndWorkerIdAndLeaseExpiresAtBefore(
                anyOf(ExecutionState::class.java),
                ArgumentMatchers.anyString(),
                anyOf(Instant::class.java),
            ),
        ).thenReturn(listOf(taken))
        return taken
    }

    @Test
    fun `a hand-over an agent took and then went quiet on is done here`() {
        val taken = lapsed()
        abandonsLapsed(taken, "agent mac-1 took it and stopped answering", abandoned = 1)

        jiraHandoverService.sweepAgentHandovers()

        verify(executions).abandonExpiredLease(
            ArgumentMatchers.eq(taken.id!!) ?: taken.id!!,
            ArgumentMatchers.eq("agent mac-1 took it and stopped answering") ?: "",
            anyOf(Instant::class.java),
        )
        verify(executions, never()).save(anyOf(PhaseExecution::class.java))
        assertThat(spec).isNotNull()
        assertThat(attempt().workedBy).isEqualTo("local session")
    }

    /** A heartbeat moved the lease on after the sweep read it run out: the run is the agent's, and no session starts here. */
    @Test
    fun `a hand-over whose agent answered after the sweep read its lease run out stays the agent's, and nothing starts here`() {
        val taken = lapsed()
        abandonsLapsed(taken, "agent mac-1 took it and stopped answering", abandoned = 0)

        jiraHandoverService.sweepAgentHandovers()

        verify(executions, never()).save(anyOf(PhaseExecution::class.java))
        assertThat(spec).isNull()
        assertThat(attempt().workedBy).isEqualTo("agent mac-1")
        assertThat(attempt().state).isEqualTo(JiraHandoverState.RUNNING)
    }

    @Test
    fun `an agent's answer is written as the agent's`() {
        handedToAgent()

        jiraHandoverService.completeFromAgent(id, JiraHandoverComposer.parseAnswer(answer, ObjectMapper()), "mac-1")

        verify(deliveryService).completeJiraHandover(
            id,
            JiraHandoverTexts(expectedNotes("A refund with no reason gets the memo \"Refund\""), "None"),
            "agent mac-1",
            emptyList(),
            "ACME-1310",
        )
    }

    /** A Stop, or a restart, ended it before the answer came: the answer is not written over that decision. */
    @Test
    fun `an answer after the hand-over ended is not written`() {
        approve()
        attempt().fail("stopped by kate@acme.example")

        sessionAnswers(answer)

        verify(jiraClient, never()).updateFields(ArgumentMatchers.anyString(), ArgumentMatchers.anyMap())
        assertThat(taskLog.textAppendedTo(task)).contains("came after the hand-over ended")
    }

    // ── The move's transaction and the Stop ──────────────────────────────────────

    @Test
    fun `the move ends the running attempt as written, with what was written and who wrote it`() {
        approve()

        val ended = jiraHandoverService.endAsWritten(task, JiraHandoverTexts("notes", "None"), "agent mac-1")

        assertThat(ended?.trigger).isEqualTo(JiraHandoverTrigger.APPROVE)
        assertThat(ended?.requestedBy).describedAs("whose approval the move is").isEqualTo("kate@acme.example")
        val a = attempt()
        assertThat(a.state).isEqualTo(JiraHandoverState.WRITTEN)
        assertThat(a.qaNotes).isEqualTo("notes")
        assertThat(a.migrationConfig).isEqualTo("None")
        assertThat(a.workedBy).isEqualTo("agent mac-1")
        assertThat(a.finishedAt).isNotNull()
    }

    @Test
    fun `a task that left its phase meanwhile is not moved, and its attempt ends failed`() {
        approve()
        task.phase = DeliveryPhase.IMPLEMENT
        task.phaseStatus = PhaseStatus.PENDING

        assertThat(jiraHandoverService.endAsWritten(task, JiraHandoverTexts("notes", "None"), "local session")).isNull()
        assertThat(attempt().state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(attempt().error).contains("the task changed while it was being handed over")
    }

    @Test
    fun `Stop ends the task's own hand-over, and finds nothing to end when there is none`() {
        assertThat(jiraHandoverService.endOnStop(task, "stopped by kate@acme.example")).isFalse()

        approve()

        assertThat(jiraHandoverService.endOnStop(task, "stopped by kate@acme.example")).isTrue()
        assertThat(attempt().state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(attempt().error).isEqualTo("stopped by kate@acme.example")
    }

    // ── The card ─────────────────────────────────────────────────────────────────

    @Test
    fun `the card shows a hand-over under way, and a failed one while the review waits on it`() {
        approve()
        assertThat(jiraHandoverService.cardInfo(task)!!.state).isEqualTo(JiraHandoverState.RUNNING)

        sessionAnswers(null)

        val shown = jiraHandoverService.cardInfo(task)!!
        assertThat(shown.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(shown.error).isEqualTo("the hand-over session ended without an answer")
    }

    @Test
    fun `a failure is off the card once anything else ran on the task, and a written hand-over never is on it`() {
        failedBefore()
        `when`(
            executions.existsByTaskIdAndKindNotAndCreatedAtAfter(
                anyOf(UUID::class.java),
                anyOf(ExecutionKind::class.java),
                anyOf(Instant::class.java),
            ),
        ).thenReturn(true)
        assertThat(jiraHandoverService.cardInfo(task)).describedAs("a review round ran since").isNull()

        attempts.clear()
        approve()
        jiraHandoverService.endAsWritten(task, JiraHandoverTexts("notes", "None"), "local session")
        task.phaseStatus = PhaseStatus.WAITING_APPROVAL
        assertThat(jiraHandoverService.cardInfo(task)).isNull()
    }

    @Test
    fun `a failure of another phase is not this one's`() {
        failedBefore()
        task.phase = DeliveryPhase.PREPARATION

        assertThat(jiraHandoverService.cardInfo(task)).isNull()
    }

    // ── Fill in by hand ──────────────────────────────────────────────────────────

    @Test
    fun `Fill in by hand opens with what the failed attempt made`() {
        failedBefore(notes = expectedNotes("A refund with no reason gets the memo \"Refund\""), migration = "- core: run the memo backfill")

        val form = jiraHandoverService.byHandForm(id)

        assertThat(form.fields.map { it.field }).containsExactly(HandoverField.QA_NOTES, HandoverField.MIGRATION_CONFIG)
        assertThat(form.fields.map { it.jiraField }).containsExactly("customfield_10002", "customfield_10003")
        assertThat(form.fields[0].label).isEqualTo("Notes for QA")
        assertThat(form.fields[0].text).isEqualTo(expectedNotes("A refund with no reason gets the memo \"Refund\""))
        assertThat(form.fields[1].text).isEqualTo("- core: run the memo backfill")
    }

    @Test
    fun `Fill in by hand opens with the empty shape when nothing was made, for the fields Settings writes`() {
        writes(notes = "customfield_10002", migration = "off")

        val form = jiraHandoverService.byHandForm(id)

        assertThat(form.fields).hasSize(1)
        assertThat(form.fields.single().text).isEqualTo(emptyNotes)
    }

    @Test
    fun `texts filled in by hand are written as the person's, and the task moves on as their approval`() {
        jiraHandoverService.writeByHand(
            id,
            "  What to test on top of the ticket:\n- Memo\n\nWhat else could be affected:\nNothing to add. ",
            "None",
            "kate@acme.example",
        )

        val notes = "What to test on top of the ticket:\n- Memo\n\nWhat else could be affected:\nNothing to add."
        verify(jiraClient).updateFields(
            "ACME-1310",
            mapOf("customfield_10002" to JiraClient.adfDocMultiline(notes), "customfield_10003" to JiraClient.adfDocMultiline("None")),
        )
        verify(deliveryService).completeJiraHandover(id, JiraHandoverTexts(notes, "None"), "kate@acme.example by hand", emptyList(), "ACME-1310")
        val a = attempt()
        assertThat(a.trigger).isEqualTo(JiraHandoverTrigger.APPROVE)
        assertThat(a.requestedBy).isEqualTo("kate@acme.example")
        assertThat(spec).describedAs("no session is asked").isNull()
    }

    @Test
    fun `a blank text by hand says there is nothing to add`() {
        jiraHandoverService.writeByHand(id, " ", null, "kate@acme.example")

        verify(deliveryService).completeJiraHandover(id, JiraHandoverTexts(emptyNotes, "None"), "kate@acme.example by hand", emptyList(), "ACME-1310")
    }

    @Test
    fun `texts by hand Jira refuses answer with Jira's words and wait on the attempt for the next try`() {
        `when`(jiraClient.updateFields(ArgumentMatchers.anyString(), ArgumentMatchers.anyMap()))
            .thenThrow(RuntimeException("Field 'customfield_10002' cannot be set"))

        assertThatThrownBy { jiraHandoverService.writeByHand(id, "my notes", "None", "kate@acme.example") }
            .isInstanceOf(JiraApiException::class.java)
            .hasMessageContaining("Jira did not take the fields")

        val a = attempt()
        assertThat(a.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(a.qaNotes).isEqualTo("my notes")
        assertThat(a.workedBy).isEqualTo("kate@acme.example by hand")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
        assertThat(jiraHandoverService.byHandForm(id).fields[0].text).isEqualTo("my notes")
    }

    /** The person is looking at the form: the answer is what happened — the fields landed, the task did not move. */
    @Test
    fun `texts by hand Jira took and a move that failed answer with that, and wait on the attempt`() {
        moveFails()

        assertThatThrownBy { jiraHandoverService.writeByHand(id, "my notes", "None", "kate@acme.example") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageStartingWith("the fields are on the Jira issue, but the task could not move on")

        val a = attempt()
        assertThat(a.state).isEqualTo(JiraHandoverState.FAILED)
        assertThat(a.qaNotes).isEqualTo("my notes")
        assertThat(task.phaseStatus).isEqualTo(PhaseStatus.WAITING_APPROVAL)
    }

    /** What Fill in by hand writes is refused for a task that is not handing over — and so is the form that would. */
    @Test
    fun `Fill in by hand does not open for a task that has moved on`() {
        failedBefore(notes = "notes made before")
        task.phase = DeliveryPhase.TESTING

        assertThatThrownBy { jiraHandoverService.byHandForm(id) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("nothing is handed over to QA from there")
    }

    @Test
    fun `nothing is filled in by hand while something runs on the task`() {
        approve()

        assertThatThrownBy { jiraHandoverService.writeByHand(id, "notes", "None", "kate@acme.example") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Something is running")
    }
}
