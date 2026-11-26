package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.integration.JiraTransitionException
import com.synder.cruise.integration.jira.JiraClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.Mockito.anyString
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * The one place the portal moves a task's issue. It replaced four private try/catch blocks that logged and
 * moved on, so what matters here is that a refusal ends up ON THE TASK, not only in a log.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TaskJiraStatusServiceTest {
    @Mock lateinit var jiraClient: JiraClient

    @Mock lateinit var settings: DeliverySettingsResolver

    private lateinit var taskJiraStatusService: TaskJiraStatusService

    private fun task() = DeliveryTask(issueKey = "ACME-7", jiraStatus = "In Progress")

    @BeforeEach
    fun setUp() {
        taskJiraStatusService = TaskJiraStatusService(jiraClient, settings)
        `when`(settings.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(true)
    }

    @Test
    fun `a successful move records the new status`() {
        val t = task()

        assertTrue(taskJiraStatusService.moveTo(t, "Ready for Review"))

        assertEquals("Ready for Review", t.jiraStatus)
        assertNull(t.jiraTransitionError)
    }

    @Test
    fun `a refusal is recorded on the task, naming the target and the reason`() {
        val t = task()
        doThrow(JiraTransitionException("ACME-7", "Ready for Review")).`when`(jiraClient).transitionToStatus(anyString(), anyString())

        assertFalse(taskJiraStatusService.moveTo(t, "Ready for Review"))

        assertEquals("In Progress", t.jiraStatus, "the portal must not claim a status Jira never accepted")
        assertTrue(t.jiraTransitionError!!.contains("Ready for Review"), "names the target: ${t.jiraTransitionError}")
        assertTrue(t.jiraTransitionError!!.contains("transition not available"), "carries Jira's reason")
    }

    @Test
    fun `the next successful move clears a stale refusal`() {
        val t = task()
        t.jiraTransitionError = "Could not move the issue to 'QUEUED FOR TEST': transition not available"

        taskJiraStatusService.moveTo(t, "In Review")

        assertNull(t.jiraTransitionError)
    }

    @Test
    fun `with automatic transitions off nothing is attempted and nothing is recorded`() {
        `when`(settings.getBoolean(DeliverySettingKeys.AUTO_JIRA_TRANSITIONS_ENABLED, true)).thenReturn(false)
        val t = task()

        assertFalse(taskJiraStatusService.moveTo(t, "Ready for Review"))

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertNull(t.jiraTransitionError, "a disabled feature is not a failure to report")
        assertEquals("In Progress", t.jiraStatus)
    }

    /**
     * Asking Jira to move an issue to the status it is already in is refused ("no such transition"), and that
     * refusal used to land on the card as a red error — for a state that is exactly what the caller wanted.
     * The common path is a review whose approvals came in on their own (the issue moved then) and whose
     * operator presses Approve afterwards.
     */
    @Test
    fun `a move to the status the issue is already in asks Jira nothing`() {
        val t = DeliveryTask(issueKey = "ACME-7", jiraStatus = "QUEUED FOR TEST")

        assertTrue(taskJiraStatusService.moveTo(t, "QUEUED FOR TEST"), "already there is success, not failure")

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertNull(t.jiraTransitionError)
    }

    @Test
    fun `the already-there check ignores case, as Jira status names do in practice`() {
        val t = DeliveryTask(issueKey = "ACME-7", jiraStatus = "Queued for Test")

        assertTrue(taskJiraStatusService.moveTo(t, "QUEUED FOR TEST"))

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
    }

    @Test
    fun `a move by step goes to the status the project named for it`() {
        `when`(settings.jiraStatus(JiraStep.IMPLEMENT_DONE)).thenReturn("Code Review")
        val t = task()

        assertTrue(taskJiraStatusService.moveTo(t, JiraStep.IMPLEMENT_DONE))

        verify(jiraClient).transitionToStatus("ACME-7", "Code Review")
        assertEquals("Code Review", t.jiraStatus)
    }

    /** No status of the code's own stands in: the step is not taken, and that is not a failure to show on the card. */
    @Test
    fun `a step the project named no status for moves nothing and records no problem`() {
        val t = task()

        assertFalse(taskJiraStatusService.moveTo(t, JiraStep.IMPLEMENT_DONE))

        verify(jiraClient, never()).transitionToStatus(anyString(), anyString())
        assertEquals("In Progress", t.jiraStatus)
        assertNull(t.jiraTransitionError)
    }
}
