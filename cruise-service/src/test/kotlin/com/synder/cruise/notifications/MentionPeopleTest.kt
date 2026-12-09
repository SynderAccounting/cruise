package com.synder.cruise.notifications

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.service.portalUsers
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

/**
 * The reporter and the QA field's people as Slack finds them — by the email the task's Jira issue shows, read only when a message
 * names them — and as a Jira mention needs them: by account id.
 */
class MentionPeopleTest {
    private val jira = Mockito.mock(JiraClient::class.java)
    private val people = MentionPeople(portalUsers("dev@acme.example"), jira)

    private fun task(tracker: TaskTracker = TaskTracker.JIRA) =
        DeliveryTask(
            issueKey = "ACME-142",
            summary = "Refund memo",
            operatorEmail = "dev@acme.example",
            assigneeEmail = "kate@acme.example",
            tracker = tracker,
        )

    private fun issue(reporterEmail: String?) =
        JiraIssue(
            key = "ACME-142",
            summary = "Refund memo",
            status = "In Progress",
            issueType = "Task",
            assignee = "Kate",
            reporterEmail = reporterEmail,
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

    @Test
    fun `the reporter is the email the task's Jira issue shows, read once and only when a role asks for it`() {
        Mockito.`when`(jira.getIssue("ACME-142")).thenReturn(issue("Rita@acme.example "))
        val event = NotificationEvent(EventType.RESEARCH_CONFLICTS, task())

        assertThat(people.emails(event, listOf(MentionRole.REPORTER, MentionRole.ASSIGNEE, MentionRole.REPORTER)))
            .containsExactly("Rita@acme.example", "kate@acme.example")
        verify(jira, times(1)).getIssue("ACME-142")

        assertThat(people.emails(event, listOf(MentionRole.ASSIGNEE, MentionRole.OWNER))).containsExactly("kate@acme.example", "dev@acme.example")
        verify(jira, times(1)).getIssue("ACME-142")
    }

    @Test
    fun `QA is the people in the issue's QA field - their emails for Slack, their account ids for Jira`() {
        val withQa =
            issue("rita@acme.example").copy(
                reporterAccountId = "acc-rita",
                qaUsers = listOf("Jane QA", "Kate"),
                qaEmails = listOf("jane@acme.example", "Kate@acme.example"),
                qaAccountIds = listOf("acc-jane", "acc-kate"),
            )
        Mockito.`when`(jira.getIssue("ACME-142")).thenReturn(withQa)
        val event = NotificationEvent(EventType.PHASE_WAITING, task())

        assertThat(people.emails(event, listOf(MentionRole.QA, MentionRole.ASSIGNEE, MentionRole.REPORTER)))
            .containsExactly("jane@acme.example", "Kate@acme.example", "rita@acme.example")
        verify(jira, times(1)).getIssue("ACME-142")
        assertThat(people.jiraAccountIds(event, listOf(MentionRole.REPORTER, MentionRole.QA), withQa))
            .containsExactly("acc-rita", "acc-jane", "acc-kate")
        assertThat(people.jiraAccountIds(event, listOf(MentionRole.QA), null)).isEmpty()
    }

    @Test
    fun `the product owner is whom the issue names as its product owners - emails for Slack, account ids for Jira`() {
        val withPo =
            issue("rita@acme.example").copy(
                productOwnerEmails = listOf("pat@acme.example"),
                productOwnerAccountIds = listOf("acc-pat"),
            )
        Mockito.`when`(jira.getIssue("ACME-142")).thenReturn(withPo)
        val event = NotificationEvent(EventType.NEEDS_HUMAN, task())

        assertThat(people.emails(event, listOf(MentionRole.PRODUCT_OWNER, MentionRole.QA))).containsExactly("pat@acme.example")
        assertThat(people.jiraAccountIds(event, listOf(MentionRole.PRODUCT_OWNER), withPo)).containsExactly("acc-pat")
        assertThat(people.jiraAccountIds(event, listOf(MentionRole.PRODUCT_OWNER), null)).isEmpty()
    }

    @Test
    fun `no reporter for a task with no Jira issue, one whose email Jira hides, or when Jira cannot be read`() {
        assertThat(people.emails(NotificationEvent(EventType.RESEARCH_CONFLICTS, task(TaskTracker.GITHUB)), listOf(MentionRole.REPORTER)))
            .isEmpty()
        verify(jira, never()).getIssue("ACME-142")

        Mockito.`when`(jira.getIssue("ACME-142")).thenReturn(issue(null))
        assertThat(people.emails(NotificationEvent(EventType.RESEARCH_CONFLICTS, task()), listOf(MentionRole.REPORTER))).isEmpty()

        Mockito.`when`(jira.getIssue("ACME-142")).thenThrow(IllegalStateException("Jira is down"))
        assertThat(people.emails(NotificationEvent(EventType.RESEARCH_CONFLICTS, task()), listOf(MentionRole.REPORTER, MentionRole.ASSIGNEE)))
            .containsExactly("kate@acme.example")
    }
}
