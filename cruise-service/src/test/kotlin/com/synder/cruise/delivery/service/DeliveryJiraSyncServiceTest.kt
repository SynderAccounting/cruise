package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarification
import com.synder.cruise.delivery.domain.QaClarificationComments
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraComment
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.jira.JiraSearchResult
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.sources.canonicalSourceSettings
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.atLeastOnce
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension

/** Kotlin-safe wrappers: ArgumentMatchers.any*() return null in Java interop but Mockito intercepts the call. */
private fun anyString(): String = ArgumentMatchers.any(String::class.java) ?: ""

private fun anyIntArg(): Int = ArgumentMatchers.anyInt()

private fun anyUuid(): UUID = ArgumentMatchers.any(UUID::class.java) ?: UUID(0, 0)

@Suppress("UNCHECKED_CAST")
private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/** What the closing move leaves on a task when the workflow has no way to the done status from where the issue is. */
private const val REFUSED_CLOSE = "Jira would not move the issue to 'MERGE TO PROD': transition not available"

@ExtendWith(MockitoExtension::class)
class DeliveryJiraSyncServiceTest {
    @Mock
    lateinit var repository: DeliveryTaskRepository

    @Mock
    lateinit var jiraClient: JiraClient

    @Mock
    lateinit var deliveryQueueService: DeliveryQueueService

    @Mock
    lateinit var deliverySettingsResolver: DeliverySettingsResolver

    @Mock
    lateinit var phasesResolver: DeliveryPhasesResolver

    @Mock
    lateinit var deliveryQaBugfixService: DeliveryQaBugfixService

    @Mock
    lateinit var reworkTriageService: ReworkTriageService

    @Mock
    lateinit var deliveryService: DeliveryService

    private lateinit var deliveryJiraSyncService: DeliveryJiraSyncService

    private val taskLog by lazy { taskLogSpy(repository) }

    @BeforeEach
    fun setUp() {
        TestWorkflow.named(deliverySettingsResolver)
        deliveryJiraSyncService =
            DeliveryJiraSyncService(
                repository,
                jiraClient,
                deliveryQueueService,
                deliverySettingsResolver,
                phasesResolver,
                deliveryQaBugfixService,
                reworkTriageService,
                deliveryService,
                taskLog,
                taskWriter(repository),
                canonicalSourceSettings(),
            )
        org.mockito.Mockito
            .lenient()
            .`when`(phasesResolver.phasesFor(anyString(), ArgumentMatchers.anyList() ?: emptyList()))
            .thenReturn(DeliveryPhase.entries.filter { it != DeliveryPhase.DONE })
        // No label filter unless a test says otherwise — the pre-label behavior every existing test assumes.
        org.mockito.Mockito
            .lenient()
            .`when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, ""))
            .thenReturn("")
    }

    // ── Required test ───────────────────────────────────────────────────────────

    @Test
    fun `scheduledSync runs the qa-comment-rework scan`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.JIRA_SYNC_ENABLED, true)).thenReturn(true)
        // Any sync failure will do — the point is that the rest of the scheduled chain still runs.
        `when`(deliverySettingsResolver.jiraProjectKey()).thenThrow(IllegalStateException("not configured"))

        deliveryJiraSyncService.scheduledSync()

        verify(reworkTriageService).scan()
    }

    /** A project a manager just made: no Jira project chosen yet. Nothing is searched, it is said once, the scans still run. */
    @Test
    fun `a project with no Jira project imports nothing, says so once, and still scans its tasks`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.JIRA_SYNC_ENABLED, true)).thenReturn(true)
        `when`(deliverySettingsResolver.jiraProjectKey()).thenThrow(IllegalStateException("Setting 'delivery.jira-project-key' is not configured"))
        val said = mutableListOf<String>()
        deliveryJiraSyncService.noJiraProject = { said += it }

        deliveryJiraSyncService.scheduledSync()
        deliveryJiraSyncService.scheduledSync()

        assertEquals(1, said.size)
        assertTrue(said.single().contains(DeliverySettingKeys.JIRA_PROJECT_KEY))
        verifyNoInteractions(jiraClient)
        verify(deliveryQaBugfixService, times(2)).scan()
        verify(reworkTriageService, times(2)).scan()
    }

    @Test
    fun `scheduledSync returns early when jira-sync-enabled is false`() {
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.JIRA_SYNC_ENABLED, true)).thenReturn(false)

        deliveryJiraSyncService.scheduledSync()

        verifyNoInteractions(jiraClient)
    }

    // ── Recommended tests ───────────────────────────────────────────────────────

    @Test
    fun `scheduledSync enqueues task when auto-start-enabled is true`() {
        val issue = minimalIssue("ACME-99")
        val searchResult = JiraSearchResult(issues = listOf(issue), total = 1)
        val generatedId = UUID.randomUUID()

        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.JIRA_SYNC_ENABLED, true)).thenReturn(true)
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ACME")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn("Ready for Dev")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(jiraClient.searchIssues(anyString(), anyIntArg())).thenReturn(searchResult)
        `when`(repository.existsByIssueKey("ACME-99")).thenReturn(false)
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer { invocation ->
            val task = invocation.arguments[0] as DeliveryTask
            // Simulate JPA id generation on first save so task.id != null for auto-start check
            if (task.id == null) {
                val idField = BaseEntity::class.java.getDeclaredField("id")
                idField.isAccessible = true
                idField.set(task, generatedId)
            }
            task
        }
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_START_ENABLED, false)).thenReturn(true)

        deliveryJiraSyncService.scheduledSync()

        verify(deliveryQueueService).enqueue(generatedId)
    }

    @Test
    fun `scheduledSync does NOT enqueue when auto-start-enabled is false`() {
        val issue = minimalIssue("ACME-100")
        val searchResult = JiraSearchResult(issues = listOf(issue), total = 1)
        val generatedId = UUID.randomUUID()

        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.JIRA_SYNC_ENABLED, true)).thenReturn(true)
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ACME")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn("Ready for Dev")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(jiraClient.searchIssues(anyString(), anyIntArg())).thenReturn(searchResult)
        `when`(repository.existsByIssueKey("ACME-100")).thenReturn(false)
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer { invocation ->
            val task = invocation.arguments[0] as DeliveryTask
            if (task.id == null) {
                val idField = BaseEntity::class.java.getDeclaredField("id")
                idField.isAccessible = true
                idField.set(task, generatedId)
            }
            task
        }
        `when`(deliverySettingsResolver.getBoolean(DeliverySettingKeys.AUTO_START_ENABLED, false)).thenReturn(false)

        deliveryJiraSyncService.scheduledSync()

        verify(deliveryQueueService, never()).enqueue(anyUuid())
    }

    @Test
    fun `syncFromJira uses configured project key and ready status in JQL`() {
        val expectedJql = """project = "ABC" AND status = "To Do" AND type != Epic ORDER BY created DESC"""
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ABC")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn("To Do")
        `when`(jiraClient.searchIssues(expectedJql, 50)).thenReturn(JiraSearchResult(issues = emptyList(), total = 0))

        val result = deliveryJiraSyncService.syncFromJira()

        verify(jiraClient).searchIssues(expectedJql, 50)
        // Reported back so a zero result names the project and status it searched.
        assertEquals("ABC", result.projectKey)
        assertEquals("To Do", result.readyStatus)
        assertEquals(0, result.total)
    }

    /** Which status means "ready" is the project's to say: none named is not "every issue", nor another workflow's status. */
    @Test
    fun `with no ready status named nothing is searched for, and the result says why`() {
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ABC")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn(" ")

        val result = deliveryJiraSyncService.syncFromJira()

        verifyNoInteractions(jiraClient)
        assertEquals(0, result.created)
        assertEquals("", result.readyStatus)
        assertEquals(listOf(DeliveryJiraSyncService.NO_READY_STATUS), result.warnings)
    }

    @Test
    fun `a configured sync label narrows the search to issues carrying it`() {
        val expectedJql = """project = "ORDER" AND status = "To Do" AND labels = "AI" AND type != Epic ORDER BY created DESC"""
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ORDER")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn("To Do")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "")).thenReturn("AI")
        `when`(jiraClient.searchIssues(expectedJql, 50)).thenReturn(JiraSearchResult(issues = emptyList(), total = 0))

        val result = deliveryJiraSyncService.syncFromJira()

        verify(jiraClient).searchIssues(expectedJql, 50)
        // Reported back so a zero result names the label it required, not only the project and status.
        assertEquals("AI", result.syncLabel)
    }

    @Test
    fun `a blank sync label — spaces included — leaves the query unfiltered`() {
        val expectedJql = """project = "ORDER" AND status = "To Do" AND type != Epic ORDER BY created DESC"""
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ORDER")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn("To Do")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_SYNC_LABEL, "")).thenReturn("  ")
        `when`(jiraClient.searchIssues(expectedJql, 50)).thenReturn(JiraSearchResult(issues = emptyList(), total = 0))

        val result = deliveryJiraSyncService.syncFromJira()

        verify(jiraClient).searchIssues(expectedJql, 50)
        assertEquals(null, result.syncLabel)
    }

    @Test
    fun `a project key that is a reserved JQL word still produces a valid query`() {
        // Unquoted, Jira answers 400: "'ORDER' is a reserved JQL word. You must surround it in quotation marks".
        val expectedJql = """project = "ORDER" AND status = "Selected to Dev" AND type != Epic ORDER BY created DESC"""
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ORDER")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, ""))
            .thenReturn("Selected to Dev")
        `when`(jiraClient.searchIssues(expectedJql, 50)).thenReturn(JiraSearchResult(issues = emptyList(), total = 0))

        deliveryJiraSyncService.syncFromJira()

        verify(jiraClient).searchIssues(expectedJql, 50)
    }

    // ── Exclusions ────────────────────────────────────────────────────────────────

    @Test
    fun `a POLICY issue and an Acceptance Bug are reported, not created`() {
        val issues =
            listOf(
                minimalIssue("ORDER-1").copy(summary = "[POLICY] Coding standards"),
                minimalIssue("ORDER-2").copy(issueType = "Acceptance Bug"),
                minimalIssue("ORDER-3"),
            )
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ORDER")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn("Ready for Dev")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(jiraClient.searchIssues(anyString(), anyIntArg())).thenReturn(JiraSearchResult(issues = issues, total = 3))
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }

        val result = deliveryJiraSyncService.syncFromJira()

        assertEquals(1, result.created, "only the ordinary Task is the pipeline's to own")
        assertEquals(2, result.excluded, "the operator has to see that two were ignored on purpose")
        // Excluded issues must not even be looked up — they are not "existing", they are not ours.
        verify(repository, never()).existsByIssueKey("ORDER-1")
        verify(repository, never()).existsByIssueKey("ORDER-2")
    }

    @Test
    fun `the POLICY marker is matched anywhere in the summary and in any case`() {
        assertEquals(
            "[POLICY] in the summary",
            DeliveryJiraSyncService.exclusionReason(minimalIssue("ORDER-4").copy(summary = "Refresh the [policy] doc")),
        )
        assertEquals(
            null,
            DeliveryJiraSyncService.exclusionReason(minimalIssue("ORDER-5").copy(summary = "Policy page redesign")),
            "the word alone is not the marker — only the bracketed tag excludes an issue",
        )
    }

    @Test
    fun `an ordinary Bug is still the pipeline's to deliver`() {
        assertEquals(null, DeliveryJiraSyncService.exclusionReason(minimalIssue("ORDER-6").copy(issueType = "Bug")))
        assertEquals(
            "issue type 'acceptance bug'",
            DeliveryJiraSyncService.exclusionReason(minimalIssue("ORDER-7").copy(issueType = "acceptance bug")),
        )
    }

    // ── refreshActiveTasks ────────────────────────────────────────────────────────

    @Test
    fun `refreshActiveTasks updates testServer and jiraStatus from Jira`() {
        val task = withId(DeliveryTask(issueKey = "ACME-50", phase = DeliveryPhase.TESTING, jiraStatus = "QA"))
        inFlight(task)
        val issue = minimalIssue("ACME-50").copy(testServer = "Storefront-1", status = "In Testing")
        `when`(jiraClient.searchIssues(anyString(), anyIntArg()))
            .thenReturn(JiraSearchResult(issues = listOf(issue), total = 1))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals("Storefront-1", task.testServer)
        assertEquals("In Testing", task.jiraStatus)
    }

    /**
     * Labels decide who may start QA on a task, so one added or removed in Jira has to reach the portal — the
     * mirrored copy is what the permission check reads, and a stale one would answer for a label nobody has.
     */
    @Test
    fun `refreshActiveTasks mirrors the issue's labels, including their removal`() {
        val task = withId(DeliveryTask(issueKey = "ACME-51", phase = DeliveryPhase.TESTING, jiraStatus = "In Testing"))
        task.jiraLabels = "AI"
        inFlight(task)
        val issue = minimalIssue("ACME-51").copy(status = "In Testing", labels = listOf("AI", "dev.testing"))
        `when`(jiraClient.searchIssues(anyString(), anyIntArg()))
            .thenReturn(JiraSearchResult(issues = listOf(issue), total = 1))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals("AI,dev.testing", task.jiraLabels)
        assertEquals(listOf("AI", "dev.testing"), task.jiraLabelsList())
    }

    /** Only a status that moved says the note about a refused transition is stale: Jira saying the same keeps it. */
    @Test
    fun `refreshActiveTasks keeps a refused transition's note while the status stays where it was`() {
        val task =
            withId(DeliveryTask(issueKey = "ACME-52", phase = DeliveryPhase.TESTING, jiraStatus = "In Testing", testServer = "Storefront-9"))
        task.jiraTransitionError = "Jira would not move the issue to 'Done': a field is required"
        inFlight(task)
        val issue = minimalIssue("ACME-52").copy(testServer = "Storefront-9", status = "In Testing")
        `when`(jiraClient.searchIssues(anyString(), anyIntArg()))
            .thenReturn(JiraSearchResult(issues = listOf(issue), total = 1))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals("Jira would not move the issue to 'Done': a field is required", task.jiraTransitionError)
        assertEquals("Storefront-9", task.testServer)
    }

    /**
     * Closing is the last move the portal makes, and a closed task used to be read no more — so a refused close stayed on
     * the card for good: 14 closed tasks on prod still said it weeks later, most of them about issues long closed.
     */
    @Test
    fun `a closed task still carrying a refused move is read, and the note goes once somebody moved the issue`() {
        val task = closedWithRefusedMove("ACME-80", mirrored = "In Progress")
        jiraSays(minimalIssue("ACME-80").copy(status = "MERGE TO PROD", statusCategory = "indeterminate"))

        deliveryJiraSyncService.refreshActiveTasks()

        assertNull(task.jiraTransitionError)
        assertEquals("MERGE TO PROD", task.jiraStatus)
    }

    /** Refused because the issue was already past the done status: nothing moves after that, but the issue is closed. */
    @Test
    fun `a closed task whose issue is closed in Jira loses the note even when the status stayed`() {
        val task = closedWithRefusedMove("ACME-81", mirrored = "Done")
        jiraSays(minimalIssue("ACME-81").copy(status = "Done", statusCategory = "done"))

        deliveryJiraSyncService.refreshActiveTasks()

        assertNull(task.jiraTransitionError)
    }

    /** The issue really was left behind: the note is the only place that says so, and it stays. */
    @Test
    fun `a closed task whose issue still sits where it was keeps the note`() {
        val task = closedWithRefusedMove("ACME-82", mirrored = "In Review")
        jiraSays(minimalIssue("ACME-82").copy(status = "In Review", statusCategory = "indeterminate"))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals(REFUSED_CLOSE, task.jiraTransitionError)
    }

    /** The category answers only for closed tasks: an issue closed under a task still in flight is a problem in itself. */
    @Test
    fun `a task in flight keeps the note when its issue is closed in Jira without moving`() {
        val task = withId(DeliveryTask(issueKey = "ACME-83", phase = DeliveryPhase.TESTING, jiraStatus = "Done"))
        task.jiraTransitionError = REFUSED_CLOSE
        inFlight(task)
        jiraSays(minimalIssue("ACME-83").copy(status = "Done", statusCategory = "done"))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals(REFUSED_CLOSE, task.jiraTransitionError)
    }

    @Test
    fun `refreshActiveTasks is a no-op when there are no in-flight tasks`() {
        `when`(repository.findByPhaseIn(DeliveryJiraSyncService.REFRESHABLE_PHASES))
            .thenReturn(emptyList())

        deliveryJiraSyncService.refreshActiveTasks()

        verify(jiraClient, never()).searchIssues(anyString(), anyIntArg())
    }

    @Test
    fun `refreshActiveTasks swallows Jira errors and does not save`() {
        val task = withId(DeliveryTask(issueKey = "ACME-51", phase = DeliveryPhase.IMPLEMENT))
        inFlight(task)
        `when`(jiraClient.searchIssues(anyString(), anyIntArg()))
            .thenThrow(RuntimeException("jira down"))

        deliveryJiraSyncService.refreshActiveTasks()

        // Nothing loaded to be written.
        verify(repository, never()).findById(task.id!!)
    }

    @Test
    fun `the sync writes the task as it is now, not the copy it listed before the Jira search`() {
        // Listed before the search: nobody has handed it over. Re-loaded right before the write: a QA agent did,
        // in between. The stale copy must not be written back — that would undo the hand-over.
        val listed =
            withId(
                DeliveryTask(issueKey = "ACME-63", phase = DeliveryPhase.TESTING, phaseStatus = PhaseStatus.WAITING_APPROVAL, jiraStatus = "IN TEST"),
            )
        val current =
            DeliveryTask(issueKey = "ACME-63", phase = DeliveryPhase.TESTING, phaseStatus = PhaseStatus.WAITING_APPROVAL, jiraStatus = "IN TEST")
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(current, listed.id)
        current.qaHandedOverAt = Instant.now()
        `when`(repository.findByPhaseIn(DeliveryJiraSyncService.REFRESHABLE_PHASES)).thenReturn(listOf(listed))
        `when`(repository.findById(listed.id!!)).thenReturn(Optional.of(current))
        jiraSays(minimalIssue("ACME-63").copy(status = "MERGE TO PROD"))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals("MERGE TO PROD", current.jiraStatus)
        assertEquals("IN TEST", listed.jiraStatus)
        verify(deliveryService).closeOnJiraDone(listed.id!!, "MERGE TO PROD")
    }

    @Test
    fun `a task whose write fails does not stop the rest of the pass`() {
        val a = withId(DeliveryTask(issueKey = "ACME-64", phase = DeliveryPhase.TESTING, jiraStatus = "QA"))
        val b = withId(DeliveryTask(issueKey = "ACME-65", phase = DeliveryPhase.TESTING, jiraStatus = "QA"))
        inFlight(a, b)
        jiraSays(minimalIssue("ACME-64").copy(status = "In Testing"), minimalIssue("ACME-65").copy(status = "In Testing"))
        `when`(repository.findById(a.id!!)).thenThrow(RuntimeException("db hiccup"))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals("QA", a.jiraStatus)
        assertEquals("In Testing", b.jiraStatus)
    }

    // ── Handed-over tasks ───────────────────────────────────────────────────────

    @Test
    fun `a handed-over task is closed when Jira reaches the done status, whatever the case`() {
        val task = handedOverTask()
        inFlight(task)
        jiraSays(minimalIssue("ACME-60").copy(status = "merge to prod"))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals("merge to prod", task.jiraStatus)
        verify(deliveryService).closeOnJiraDone(task.id!!, "merge to prod")
    }

    @Test
    fun `the done status comes from the status map`() {
        val task = handedOverTask()
        inFlight(task)
        `when`(deliverySettingsResolver.jiraStatus(JiraStep.DONE)).thenReturn("Released")
        jiraSays(minimalIssue("ACME-60").copy(status = "Released"))

        deliveryJiraSyncService.refreshActiveTasks()

        verify(deliveryService).closeOnJiraDone(task.id!!, "Released")
    }

    @Test
    fun `a task nobody handed over is never closed by Jira`() {
        val task = withId(DeliveryTask(issueKey = "ACME-61", phase = DeliveryPhase.TESTING, jiraStatus = "IN TEST"))
        inFlight(task)
        jiraSays(minimalIssue("ACME-61").copy(status = "MERGE TO PROD"))

        deliveryJiraSyncService.refreshActiveTasks()

        verify(deliveryService, never()).closeOnJiraDone(anyUuid(), anyString())
        assertEquals("MERGE TO PROD", task.jiraStatus)
    }

    @Test
    fun `a handed-over task in any other status just waits`() {
        val task = handedOverTask()
        inFlight(task)
        jiraSays(minimalIssue("ACME-60").copy(status = "IN TEST"))

        deliveryJiraSyncService.refreshActiveTasks()

        verify(deliveryService, never()).closeOnJiraDone(anyUuid(), anyString())
    }

    @Test
    fun `a handed-over task a side session left RUNNING waits without being asked to close`() {
        // The close is audited; asking it only to be refused would write a FAILURE audit row every cycle.
        val task = handedOverTask(status = PhaseStatus.RUNNING)
        inFlight(task)
        jiraSays(minimalIssue("ACME-60").copy(status = "MERGE TO PROD"))

        deliveryJiraSyncService.refreshActiveTasks()

        verify(deliveryService, never()).closeOnJiraDone(anyUuid(), anyString())
        assertEquals("MERGE TO PROD", task.jiraStatus)
    }

    @Test
    fun `a handed-over task outside QA is left to the portal`() {
        val task = handedOverTask(phase = DeliveryPhase.IMPLEMENT)
        inFlight(task)
        jiraSays(minimalIssue("ACME-60").copy(status = "MERGE TO PROD"))

        deliveryJiraSyncService.refreshActiveTasks()

        verify(deliveryService, never()).closeOnJiraDone(anyUuid(), anyString())
    }

    @Test
    fun `a refused close is logged and left for the next cycle`() {
        val task = handedOverTask()
        inFlight(task)
        jiraSays(minimalIssue("ACME-60").copy(status = "MERGE TO PROD"))
        `when`(deliveryService.closeOnJiraDone(anyUuid(), anyString())).thenThrow(IllegalStateException("Cannot advance"))

        deliveryJiraSyncService.refreshActiveTasks() // must not throw

        assertEquals("MERGE TO PROD", task.jiraStatus)
    }

    @Test
    fun `the issue's QA field is mirrored as the tester`() {
        val task = withId(DeliveryTask(issueKey = "ACME-62", phase = DeliveryPhase.TESTING, jiraStatus = "IN TEST"))
        inFlight(task)
        jiraSays(minimalIssue("ACME-62").copy(status = "IN TEST", qaUsers = listOf("Jane QA", "Max Tester")))

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals("Jane QA,Max Tester", task.qaTester)
    }

    // ── Clarification answers ───────────────────────────────────────────────────

    @Test
    fun `the first human comment after the question answers it and puts the task back in the queue`() {
        val (task, round) = askingTask()
        `when`(jiraClient.getComments("ACME-70", 20)).thenReturn(
            listOf(
                comment("Jane Doe", "2026-10-02T08:00:00Z", "older, unrelated"),
                // Deliberately newer than the question: the marker filter, not the clock, has to exclude it.
                comment("Cruise Developer", "2026-10-02T09:30:00Z", "Cruise Developer: QA agent asks (round 1/3): Which tenant?"),
                comment("Jane Doe", "2026-10-02T10:00:00Z", "acme-sandbox, the data is seeded"),
                comment("Max Tester", "2026-10-02T10:05:00Z", "and use the EU region"),
            ),
        )

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals(Instant.parse("2026-10-02T10:00:00Z"), round.answeredAt)
        assertEquals("Jane Doe", round.answeredBy)
        assertEquals(
            listOf("acme-sandbox, the data is seeded", "and use the EU region"),
            QaClarificationComments.decode(round.answerComments).map { it.text },
        )
        assertNull(task.qaAgentResolution)
        assertNull(task.qaAgentResolutionPhase)
        assertTrue(taskLog.textAppendedTo(task).contains("QA CLARIFICATION ANSWERED by Jane Doe"))
    }

    @Test
    fun `an answer arriving while the agent hands over is not written over the hand-over`() {
        // The comments are read with the question open; during that Jira call the agent sends NEED_HUMAN
        // (allowed while a question is open), which hands the task to people. The answer must not undo that.
        val (task, round) = askingTask()
        val handedOver =
            DeliveryTask(issueKey = "ACME-70", phase = DeliveryPhase.TESTING, jiraStatus = "QUEUED FOR TEST")
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(handedOver, task.id)
        handedOver.qaHandedOverAt = Instant.now()
        handedOver.qaAgentResolution = "NEED_HUMAN"
        handedOver.qaAgentResolutionPhase = DeliveryPhase.PREPARATION
        `when`(repository.findById(task.id!!)).thenReturn(Optional.of(task), Optional.of(handedOver))
        `when`(jiraClient.getComments("ACME-70", 20)).thenReturn(
            listOf(comment("Jane Doe", "2026-10-02T10:00:00Z", "acme-sandbox")),
        )

        deliveryJiraSyncService.refreshActiveTasks()

        assertTrue(handedOver.qaHandedOverAt != null)
        assertEquals("NEED_HUMAN", handedOver.qaAgentResolution)
        assertNull(round.answeredAt)
        assertFalse(taskLog.textAppendedTo(handedOver).contains("QA CLARIFICATION ANSWERED"))
    }

    @Test
    fun `nothing newer than the question means keep waiting`() {
        val (task, round) = askingTask()
        `when`(jiraClient.getComments("ACME-70", 20)).thenReturn(
            listOf(
                comment("Jane Doe", "2026-10-02T08:00:00Z", "older"),
                // Deliberately newer than the question: the marker filter, not the clock, has to exclude it.
                comment(null, "2026-10-02T09:30:00Z", "Cruise Developer: QA agent asks (round 1/3): Which tenant?"),
            ),
        )

        deliveryJiraSyncService.refreshActiveTasks()

        assertNull(round.answeredAt)
        assertEquals("NEED_CLARIFICATION", task.qaAgentResolution)
    }

    @Test
    fun `a question Jira never got uses the portal's own clock as the baseline`() {
        val (task, round) = askingTask(postedAt = null)
        `when`(jiraClient.getComments("ACME-70", 20)).thenReturn(
            listOf(comment("Jane Doe", "2026-10-02T09:30:00Z", "acme-sandbox")),
        )

        deliveryJiraSyncService.refreshActiveTasks()

        assertEquals("Jane Doe", round.answeredBy)
        assertNull(task.qaAgentResolution)
    }

    @Test
    fun `a Jira read failure leaves the round open for the next cycle`() {
        val (task, round) = askingTask()
        `when`(jiraClient.getComments("ACME-70", 20)).thenThrow(RuntimeException("jira down"))

        deliveryJiraSyncService.refreshActiveTasks()

        assertNull(round.answeredAt)
        assertEquals("NEED_CLARIFICATION", task.qaAgentResolution)
    }

    @Test
    fun `a task whose question was already answered is not re-read`() {
        val (task, round) = askingTask()
        round.answeredAt = Instant.parse("2026-10-02T10:00:00Z")
        task.clearQaAgentVerdict()

        deliveryJiraSyncService.refreshActiveTasks()

        verify(jiraClient, never()).getComments(anyString(), anyIntArg())
    }

    @Test
    fun `a question the phase moved past is not re-read either`() {
        // A person approved PREPARATION → TESTING with the question open; the verdict still names PREPARATION.
        val (task, _) = askingTask()
        task.phase = DeliveryPhase.TESTING

        deliveryJiraSyncService.refreshActiveTasks()

        verify(jiraClient, never()).getComments(anyString(), anyIntArg())
    }

    /**
     * The sync never stored the labels it had already read, so a freshly synced task looked unlabelled to
     * the QA permission gate until the next sync pass mirrored them.
     */
    @Test
    fun `a synced task keeps the labels the issue came with`() {
        val issue = minimalIssue("ACME-101").copy(labels = listOf("AI", "dev.testing"))
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ACME")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn("Ready for Dev")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(jiraClient.searchIssues(anyString(), anyIntArg())).thenReturn(JiraSearchResult(issues = listOf(issue), total = 1))
        `when`(repository.existsByIssueKey("ACME-101")).thenReturn(false)
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }

        deliveryJiraSyncService.syncFromJira()

        val saved = ArgumentCaptor.forClass(DeliveryTask::class.java)
        verify(repository, atLeastOnce()).save(saved.capture() ?: DeliveryTask(issueKey = "unused"))
        assertEquals("AI,dev.testing", saved.allValues.first().jiraLabels)
    }

    @Test
    fun `the resolver is asked with the issue's labels, not just its type`() {
        val issue = minimalIssue("ACME-102").copy(labels = listOf("dev.testing"))
        `when`(deliverySettingsResolver.jiraProjectKey()).thenReturn("ACME")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.JIRA_READY_STATUS, "")).thenReturn("Ready for Dev")
        `when`(deliverySettingsResolver.getString(DeliverySettingKeys.BRANCH_AI_MARKER, "AI")).thenReturn("AI")
        `when`(deliverySettingsResolver.getInt(DeliverySettingKeys.BRANCH_SLUG_MAX, 40)).thenReturn(40)
        `when`(jiraClient.searchIssues(anyString(), anyIntArg())).thenReturn(JiraSearchResult(issues = listOf(issue), total = 1))
        `when`(repository.existsByIssueKey("ACME-102")).thenReturn(false)
        `when`(repository.save(anyOfType(DeliveryTask::class.java))).thenAnswer { it.arguments[0] }

        deliveryJiraSyncService.syncFromJira()

        verify(phasesResolver).phasesFor("Task", listOf("dev.testing"))
    }

    private fun withId(task: DeliveryTask): DeliveryTask {
        val f = BaseEntity::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(task, UUID.randomUUID())
        return task
    }

    /**
     * What the sync lists, and what it re-loads by id right before comparing and writing (the same instance
     * here, so a test can assert on it). `lenient`: a test whose Jira search fails never reaches the re-load.
     */
    private fun inFlight(vararg tasks: DeliveryTask) {
        `when`(repository.findByPhaseIn(DeliveryJiraSyncService.REFRESHABLE_PHASES)).thenReturn(tasks.toList())
        tasks.forEach { t ->
            org.mockito.Mockito
                .lenient()
                .`when`(repository.findById(t.id!!))
                .thenReturn(Optional.of(t))
        }
    }

    /** A closed task the closing move left a note on — what the sync lists besides the tasks in flight. */
    private fun closedWithRefusedMove(
        key: String,
        mirrored: String,
    ): DeliveryTask {
        val task =
            withId(DeliveryTask(issueKey = key, phase = DeliveryPhase.DONE, phaseStatus = PhaseStatus.COMPLETED, jiraStatus = mirrored))
        task.jiraTransitionError = REFUSED_CLOSE
        `when`(repository.findByPhaseAndJiraTransitionErrorIsNotNull(DeliveryPhase.DONE)).thenReturn(listOf(task))
        org.mockito.Mockito
            .lenient()
            .`when`(repository.findById(task.id!!))
            .thenReturn(Optional.of(task))
        return task
    }

    private fun jiraSays(vararg issues: JiraIssue) {
        `when`(jiraClient.searchIssues(anyString(), anyIntArg()))
            .thenReturn(JiraSearchResult(issues = issues.toList(), total = issues.size))
    }

    /** A task people own, waiting in a QA phase (WAITING_APPROVAL — what a human-driven phase carries). */
    private fun handedOverTask(
        key: String = "ACME-60",
        phase: DeliveryPhase = DeliveryPhase.TESTING,
        status: PhaseStatus = PhaseStatus.WAITING_APPROVAL,
    ): DeliveryTask =
        withId(DeliveryTask(issueKey = key, phase = phase, phaseStatus = status, jiraStatus = "IN TEST")).also {
            it.qaHandedOverAt = Instant.now()
        }

    private fun askingTask(postedAt: Instant? = Instant.parse("2026-10-02T09:00:00Z")): Pair<DeliveryTask, QaClarification> {
        val task = withId(DeliveryTask(issueKey = "ACME-70", phase = DeliveryPhase.PREPARATION, jiraStatus = "QUEUED FOR TEST"))
        task.qaAgentResolution = "NEED_CLARIFICATION"
        task.qaAgentResolutionAt = Instant.parse("2026-10-02T08:59:00Z")
        task.qaAgentResolutionPhase = DeliveryPhase.PREPARATION
        val round =
            QaClarification(
                taskId = task.id!!,
                phase = DeliveryPhase.PREPARATION,
                round = 1,
                question = "Which tenant?",
                askedAt = Instant.parse("2026-10-02T08:59:00Z"),
                questionCommentId = postedAt?.let { "10001" },
                questionPostedAt = postedAt,
            )
        task.qaClarifications += round
        inFlight(task)
        jiraSays(minimalIssue("ACME-70").copy(status = "QUEUED FOR TEST"))
        return task to round
    }

    private fun comment(
        author: String?,
        at: String,
        text: String,
    ) = JiraComment(author = author, created = Instant.parse(at), text = text)

    // ── Helpers ─────────────────────────────────────────────────────────────────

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
            affectedProjects = emptyList(),
            customFields = emptyMap(),
        )
}
