package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.AuditNote
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaAutoDeployStatus
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.testserver.TestServerCard
import com.synder.cruise.integration.testserver.TestServerClient
import com.synder.cruise.integration.testserver.TestServerReport
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.any
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.anyString
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QaDeployServiceTest {
    /** startTesting takes a nullable server number — anyInt() would never match the autopilot's null. */
    private fun anyIntOrNull(): Int? = ArgumentMatchers.any()

    @Mock lateinit var taskRepository: DeliveryTaskRepository

    private val taskLog by lazy { taskLogSpy(taskRepository) }

    @Mock lateinit var testServerClient: TestServerClient

    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var deliverySettingsResolver: DeliverySettingsResolver

    private lateinit var qaDeployService: QaDeployService

    private fun qaTask(tracker: TaskTracker = TaskTracker.JIRA): DeliveryTask {
        val task =
            DeliveryTask(
                issueKey = "ACME-33",
                summary = "task",
                phases = "IMPLEMENT,REVIEW,PREPARATION,TESTING,TEST_RESULT",
                phase = DeliveryPhase.PREPARATION,
                phaseStatus = PhaseStatus.WAITING_APPROVAL,
                tracker = tracker,
            )
        val idField =
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
        idField.set(task, UUID.randomUUID())
        `when`(taskRepository.findById(task.id!!)).thenReturn(Optional.of(task))
        return task
    }

    /** Whether Start QA was recorded on [task]: QA's clock runs from it. */
    private fun qaStarted(task: DeliveryTask) = task.phaseTimings.any { it.phase == DeliveryPhase.PREPARATION && it.startedAt != null }

    private fun signedInAs(vararg roles: String) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("kate@example.com", "n/a", roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }

    @AfterEach
    fun clearAuth() {
        SecurityContextHolder.clearContext()
        // startQa leaves an audit note for the aspect, which is not running here — see the same note in
        // DeliveryServiceOwnershipTest.
        AuditNote.take()
    }

    @BeforeEach
    fun setUp() {
        // A real TaskJiraStatusService over the same mocks, not a mock of it: moveTo mutates the task and the tests
        // below assert on jiraClient.transitionToStatus, so a mocked TaskJiraStatusService would pass vacuously.
        val taskJiraStatus = TaskJiraStatusService(jiraClient, deliverySettingsResolver)
        qaDeployService =
            QaDeployService(taskRepository, testServerClient, deliverySettingsResolver, taskJiraStatus, taskLog, taskWriter(taskRepository))
        TestWorkflow.named(deliverySettingsResolver)
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
        `when`(
            deliverySettingsResolver.getString(DeliverySettingKeys.QA_DEV_TESTING_LABEL, ""),
        ).thenReturn("dev.testing")
        // Start QA belongs to QA, so every test about the deploy itself runs as somebody who may press it.
        signedInAs(Roles.USER, Roles.QA)
    }

    // ── The review watch ends when testing begins, not when Review is approved ───
    // Between the approval and the first tester a task can wait for days, and reviewers keep
    // commenting; the monitor should keep answering them until QA actually starts.

    private fun watchedTask(): DeliveryTask =
        qaTask().apply {
            repoTargets.add(
                DeliveryRepoTarget(
                    taskId = id!!,
                    repo = "core",
                    branch = "ACME-33-AI-x",
                    prUrl = "https://github.com/acme/core/pull/9",
                    reviewMonitorActive = true,
                ),
            )
        }

    @Test
    fun `deploying again forgets the previous QA agent verdict`() {
        // Otherwise the agent's queue keeps skipping the task — it only offers tasks with no verdict — and
        // the card shows a PASSED badge for a build that is being replaced right now.
        val task = watchedTask()
        task.qaAgentResolution = "PASSED"
        task.qaAgentResolutionAt = Instant.now()

        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertNull(task.qaAgentResolution)
        assertNull(task.qaAgentResolutionAt)
    }

    @Test
    fun `a task nobody reported on is left alone by the same code path`() {
        val task = watchedTask()

        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertNull(task.qaAgentResolution)
    }

    @Test
    fun `a manual start stops watching the pull requests`() {
        val task = watchedTask()

        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertFalse(task.repoTargets.first().reviewMonitorActive)
    }

    @Test
    fun `an auto start stops watching them too`() {
        val task = watchedTask()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", 3)).thenReturn("{}")

        qaDeployService.startQa(task.id!!, "AUTO", testServerNumber = 3)

        assertFalse(task.repoTargets.first().reviewMonitorActive)
    }

    @Test
    fun `the autopilot's own deploy stops watching them once the QA app accepts`() {
        val task = watchedTask()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", null)).thenReturn("{}")

        qaDeployService.autoDeployForAutopilot(task)

        assertFalse(task.repoTargets.first().reviewMonitorActive)
    }

    /** A deploy the QA app refused starts nothing, so the review is still live and still watched. */
    @Test
    fun `a failed autopilot deploy keeps the pull requests watched`() {
        val task = watchedTask()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", null)).thenThrow(RuntimeException("the test servers are down"))

        qaDeployService.autoDeployForAutopilot(task)

        assertTrue(task.repoTargets.first().reviewMonitorActive, "nothing is being tested, so the review is not over")
    }

    /** The QA app deploys a Jira issue by its key, and a task made in Cruise has none: its tester deploys it by hand. */
    @Test
    fun `a task made in Cruise goes to the QA app neither by Start QA nor by the autopilot`() {
        val task = qaTask(TaskTracker.NONE)
        `when`(testServerClient.isConfigured()).thenReturn(true)

        val refused = assertThrows(IllegalStateException::class.java) { qaDeployService.startQa(task.id!!, "AUTO", testServerNumber = null) }
        qaDeployService.autoDeployForAutopilot(task)

        assertTrue(refused.message!!.contains("manual"), refused.message)
        verify(testServerClient, never()).startTesting(anyString(), anyIntOrNull())
        assertEquals(QaAutoDeployStatus.SKIPPED, task.qaAutoDeployStatus)
        assertFalse(qaStarted(task), "nothing was deployed, so testing has not begun")
    }

    @Test
    fun `a refused manual start leaves the watch alone`() {
        val task = watchedTask()
        signedInAs(Roles.USER, Roles.DEVELOPER) // no QA role, no dev-testing label

        assertThrows(AccessDeniedException::class.java) { qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null) }

        assertTrue(task.repoTargets.first().reviewMonitorActive)
    }

    @Test
    fun `the audit note says which way QA was started`() {
        val task = qaTask()

        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertEquals("ACME-33: QA started manually", AuditNote.take())
    }

    @Test
    fun `an auto start names the server it asked for`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", 3)).thenReturn("{}")

        qaDeployService.startQa(task.id!!, "AUTO", testServerNumber = 3)

        assertEquals("ACME-33: QA deploy requested (test server #3)", AuditNote.take())
    }

    /** The role, not the phase, is what these three are about — see QaPhasePermissionTest for the rule itself. */
    @Test
    fun `a developer without the dev-testing label is refused`() {
        val task = qaTask()
        signedInAs(Roles.USER, Roles.DEVELOPER)

        val e = assertThrows(AccessDeniedException::class.java) { qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null) }

        assertTrue(e.message!!.contains("dev.testing"), "the refusal says what to add: ${e.message}")
        assertFalse(qaStarted(task))
    }

    @Test
    fun `a developer may start QA on an issue labelled for dev testing`() {
        val task = qaTask()
        task.jiraLabels = "AI,dev.testing"
        signedInAs(Roles.USER, Roles.DEVELOPER)

        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertTrue(qaStarted(task))
    }

    @Test
    fun `an unauthenticated caller cannot start QA`() {
        val task = qaTask()
        SecurityContextHolder.clearContext()

        assertThrows(AccessDeniedException::class.java) { qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null) }
    }

    @Test
    fun `manual start records the marker, moves Jira, and never calls the test server application`() {
        val task = qaTask()

        val result = qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertTrue(taskLog.textAppendedTo(task).contains("QA started manually"))
        verify(jiraClient).transitionToStatus("ACME-33", "In Testing")
        verify(testServerClient, never()).startTesting(anyString(), anyInt())
        assertTrue(qaStarted(task))
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `auto start calls start-testing and leaves Jira alone — the QA app owns the transition`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", 3)).thenReturn("""{"queued":false,"server":3}""")

        val result = qaDeployService.startQa(task.id!!, "AUTO", testServerNumber = 3)

        verify(testServerClient).startTesting("ACME-33", 3)
        // One append, starting on a line of its own whatever the log ended with: the request and the app's answer together.
        assertEquals(
            listOf("\n--- QA deploy requested (test server #3) by kate@example.com ---\nQA app response: {\"queued\":false,\"server\":3}\n"),
            taskLog.appendedTo(task),
        )
        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertTrue(result.message.contains("#3"))
        assertTrue(result.message.contains("queued"), "the QA app's own response is surfaced: ${result.message}")
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun `auto start without configuration fails with a readable message`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(false)

        val e =
            assertThrows(IllegalStateException::class.java) {
                qaDeployService.startQa(task.id!!, "AUTO", testServerNumber = null)
            }
        assertTrue(e.message!!.contains("Test Server connection is not set up"))
    }

    @Test
    fun `start is rejected outside the Preparation phase`() {
        val task = qaTask()
        task.phase = DeliveryPhase.IMPLEMENT

        val e =
            assertThrows(IllegalStateException::class.java) {
                qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)
            }
        assertTrue(e.message!!.contains("Preparation phase"))
    }

    @Test
    fun `a Jira transition failure becomes a warning, not an error`() {
        val task = qaTask()
        `when`(jiraClient.transitionToStatus("ACME-33", "In Testing")).thenThrow(RuntimeException("no transition"))

        val result = qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings.first().contains("Jira"))
    }

    @Test
    fun `a refused Jira transition lands on the card in readable form, not as wire format`() {
        val task = qaTask()
        Mockito
            .doThrow(
                RuntimeException(
                    "[Jira] transitionIssue failed (400 BAD_REQUEST): " +
                        """{"errorMessages":["Check migration/config changes, notes for QA, check integrations"],"errors":{}}""",
                ),
            ).`when`(jiraClient)
            .transitionToStatus(anyString(), anyString())

        val result = qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        val reason = "Check migration/config changes, notes for QA, check integrations"
        assertTrue(task.jiraTransitionError!!.contains(reason), "the card keeps the reason: ${task.jiraTransitionError}")
        assertTrue(task.jiraTransitionError!!.none { it == '{' }, "and not the JSON: ${task.jiraTransitionError}")
        assertEquals(1, result.warnings.size)
        assertTrue(result.warnings.single().contains(reason), result.warnings.single())
        assertTrue(qaStarted(task), "the handover is still recorded")
    }

    /** A step the project named no status for is not taken: nothing to move to, and nothing to warn about. */
    @Test
    fun `a project that named no status for the start of QA starts it with Jira left alone and no warning`() {
        val task = qaTask()
        TestWorkflow.named(deliverySettingsResolver, task = TestWorkflow.TASK_STATUSES - JiraStep.QA_STARTED)

        val result = qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertTrue(result.warnings.isEmpty(), result.warnings.toString())
        assertTrue(qaStarted(task))
    }

    @Test
    fun `with automatic transitions off the manual start says why Jira did not move`() {
        val task = qaTask()
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)

        val result = qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertTrue(result.warnings.single().contains("switched off"), result.warnings.single())
        assertTrue(taskLog.textAppendedTo(task).contains("QA started manually"), "the handover is still recorded in the log")
    }

    @Test
    fun `starting QA by hand clears the autopilot's QA deploy needs you badge`() {
        val task = qaTask()
        task.qaAutoDeployStatus = QaAutoDeployStatus.FAILED
        task.qaAutoDeployNote = "no free test server"

        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertEquals(null, task.qaAutoDeployStatus)
        assertEquals(null, task.qaAutoDeployNote)
    }

    @Test
    fun `qaStatus short-circuits when not configured`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(false)

        val status = qaDeployService.qaStatus(task.id!!)

        assertEquals(false, status.configured)
        verify(testServerClient, never()).status()
    }

    @Test
    fun `qaStatus maps available servers and finds the task card by issue key`() {
        val task = qaTask()
        val mapper = ObjectMapper()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.baseUrl()).thenReturn("https://qa.example.com")
        `when`(testServerClient.status()).thenReturn(
            TestServerReport(
                activelyTesting =
                    listOf(
                        TestServerCard(
                            number = 4,
                            status = "TESTING",
                            infraStatus = "UP",
                            deployedRepos = mapOf("core" to "ACME-33-AI-branch"),
                            tasks = mapper.readTree("""[{"key":"ACME-33","summary":"task"}]"""),
                            prTitle = "Server 4: ACME-33",
                        ),
                    ),
                available = listOf(TestServerCard(number = 1), TestServerCard(number = 7)),
                queuedForTest = listOf(mapper.readTree("""{"jiraKey":"ACME-9"}""")),
            ),
        )

        val status = qaDeployService.qaStatus(task.id!!)

        assertEquals(listOf(1, 7), status.availableNumbers)
        assertEquals(1, status.queuedCount)
        assertEquals(1, status.activelyTestingCount)
        assertEquals(4, status.taskCard?.number)
        assertEquals("TESTING", status.taskCard?.status)
        assertEquals(mapOf("core" to "ACME-33-AI-branch"), status.taskCard?.deployedRepos)
    }

    // ── autopilot's own deploy ────────────────────────────────────────────────────

    @Test
    fun `autopilot deploy asks the QA app to pick a server and records that it was requested`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", null)).thenReturn("queued on test server #4")

        qaDeployService.autoDeployForAutopilot(task)

        // null server number = the QA app decides; the portal never picks one for the autopilot.
        verify(testServerClient).startTesting("ACME-33", null)
        assertEquals(QaAutoDeployStatus.REQUESTED, task.qaAutoDeployStatus)
        assertEquals("queued on test server #4", task.qaAutoDeployNote)
        assertEquals(listOf("\n--- QA auto-deploy requested by autopilot ---\nqueued on test server #4\n"), taskLog.appendedTo(task))
    }

    @Test
    fun `a refusal from the QA app is recorded with its reason and never thrown`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting(anyString(), anyIntOrNull()))
            .thenThrow(RuntimeException("no free test server available"))

        qaDeployService.autoDeployForAutopilot(task)

        assertEquals(QaAutoDeployStatus.FAILED, task.qaAutoDeployStatus)
        assertEquals("no free test server available", task.qaAutoDeployNote)
        assertTrue(taskLog.textAppendedTo(task).contains("press Start QA"), "the log points at the way out")
    }

    @Test
    fun `without QA configuration the attempt is skipped, not failed`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(false)

        qaDeployService.autoDeployForAutopilot(task)

        assertEquals(QaAutoDeployStatus.SKIPPED, task.qaAutoDeployStatus)
        assertTrue(task.qaAutoDeployNote!!.contains("The Test Server connection is not set up"))
        verify(testServerClient, never()).startTesting(anyString(), anyIntOrNull())
    }

    @Test
    fun `a new attempt clears the previous outcome`() {
        val task = qaTask()
        task.qaAutoDeployStatus = QaAutoDeployStatus.FAILED
        task.qaAutoDeployNote = "stale reason from the last attempt"
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", null)).thenReturn(null)

        qaDeployService.autoDeployForAutopilot(task)

        assertEquals(QaAutoDeployStatus.REQUESTED, task.qaAutoDeployStatus)
        assertEquals("Requested on an auto-picked test server", task.qaAutoDeployNote)
    }

    /**
     * Start QA waits for the QA app, seconds at times: what it means for the task is written onto the task as it is once
     * the app has answered. Writing back the copy loaded before the call would have undone a Stop pressed meanwhile.
     */
    @Test
    fun `a Start QA is written onto the task as it is once the QA app has answered`() {
        val loaded = qaTask()
        val now =
            DeliveryTask(issueKey = "ACME-33", phases = loaded.phases, phase = DeliveryPhase.PREPARATION, phaseStatus = PhaseStatus.FAILED)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(now, loaded.id)
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", 3)).thenAnswer {
            // Somebody stopped the task while the QA app answered.
            `when`(taskRepository.findById(loaded.id!!)).thenReturn(Optional.of(now))
            "queued on test server #3"
        }

        qaDeployService.startQa(loaded.id!!, "AUTO", testServerNumber = 3)

        assertTrue(qaStarted(now), "QA's clock starts on the task as it is")
        assertEquals(PhaseStatus.FAILED, now.phaseStatus, "the Stop stands")
        assertFalse(qaStarted(loaded), "the copy loaded before the call is not what was written")
    }

    /**
     * The approval that asks for the deploy no longer holds a transaction around it: what the QA app answered is written
     * onto the task as it is once it has answered, never over a copy loaded before the call.
     */
    @Test
    fun `the autopilot's deploy is written onto the task as it is once the QA app has answered`() {
        val loaded = watchedTask()
        val now =
            DeliveryTask(issueKey = "ACME-33", phases = loaded.phases, phase = DeliveryPhase.PREPARATION, phaseStatus = PhaseStatus.FAILED)
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(now, loaded.id)
        now.repoTargets.add(DeliveryRepoTarget(taskId = loaded.id!!, repo = "core", branch = "ACME-33-AI-x", reviewMonitorActive = true))
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", null)).thenAnswer {
            // Somebody stopped the task while the QA app answered.
            `when`(taskRepository.findById(loaded.id!!)).thenReturn(Optional.of(now))
            "queued on test server #4"
        }

        qaDeployService.autoDeployForAutopilot(loaded)

        assertEquals(QaAutoDeployStatus.REQUESTED, now.qaAutoDeployStatus)
        assertEquals("queued on test server #4", now.qaAutoDeployNote)
        assertTrue(now.phaseTimings.any { it.phase == DeliveryPhase.PREPARATION && it.startedAt != null })
        assertFalse(now.repoTargets.single().reviewMonitorActive)
        assertEquals(PhaseStatus.FAILED, now.phaseStatus, "the Stop stands")
        verify(taskRepository, never()).save(any(DeliveryTask::class.java) ?: now)
    }

    @Test
    fun `starting QA stamps the phase start time, so the bar stops showing a dash`() {
        val task = qaTask()

        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        val timing = task.phaseTimings.single { it.phase == DeliveryPhase.PREPARATION }
        assertTrue(timing.startedAt != null, "QA must get a start time like every other phase")
        assertEquals(null, timing.completedAt)
    }

    @Test
    fun `a second Start QA does not rewrite when testing actually began`() {
        val task = qaTask()
        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)
        val first = task.phaseTimings.single { it.phase == DeliveryPhase.PREPARATION }.startedAt

        qaDeployService.startQa(task.id!!, "MANUAL", testServerNumber = null)

        assertEquals(first, task.phaseTimings.single { it.phase == DeliveryPhase.PREPARATION }.startedAt)
    }

    @Test
    fun `an autopilot deploy the QA app accepted counts as QA started`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(true)
        `when`(testServerClient.startTesting("ACME-33", null)).thenReturn("""{"queued":false,"server":2}""")

        qaDeployService.autoDeployForAutopilot(task)

        assertEquals(QaAutoDeployStatus.REQUESTED, task.qaAutoDeployStatus)
        assertTrue(task.phaseTimings.any { it.phase == DeliveryPhase.PREPARATION && it.startedAt != null })
    }

    @Test
    fun `an autopilot deploy that did not happen leaves QA unstarted so the card still offers Start QA`() {
        val task = qaTask()
        `when`(testServerClient.isConfigured()).thenReturn(false)

        qaDeployService.autoDeployForAutopilot(task)

        assertEquals(QaAutoDeployStatus.SKIPPED, task.qaAutoDeployStatus)
        assertTrue(task.phaseTimings.none { it.phase == DeliveryPhase.PREPARATION && it.startedAt != null })
    }
}
