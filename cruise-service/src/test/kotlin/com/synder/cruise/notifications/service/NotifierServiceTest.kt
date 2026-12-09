package com.synder.cruise.notifications.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.configuration.PortalLinks
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.TaskLink
import com.synder.cruise.delivery.domain.TaskTracker
import com.synder.cruise.delivery.repository.TaskLinkRepository
import com.synder.cruise.delivery.service.TaskJiraStatusService
import com.synder.cruise.delivery.service.portalUsers
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.integration.github.GitHubClient
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.jira.JiraPostedComment
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.ChannelIds
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.MentionPeople
import com.synder.cruise.notifications.NotificationChannels
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.NotificationSettings
import com.synder.cruise.notifications.Person
import com.synder.cruise.notifications.channels.GitHubNotificationChannel
import com.synder.cruise.notifications.channels.JiraNotificationChannel
import com.synder.cruise.notifications.channels.SlackNotificationChannel
import com.synder.cruise.notifications.connectedCredentials
import com.synder.cruise.notifications.noChannels
import com.synder.cruise.notifications.phaseTitle
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import com.synder.cruise.notifications.slack.service.TaskSlackChannelsService
import com.synder.cruise.shared.jpa.BaseEntity
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/**
 * The notifier over the three real channels and mocked trackers: the built-in messages say what Cruise always said, where it
 * always said it; the project's settings change where and what; a refusal is a line in the task's log.
 */
class NotifierServiceTest {
    private var stored = ""
    private var tellAuthors = true

    private val settings: DeliverySettingsResolver =
        Mockito.mock(DeliverySettingsResolver::class.java) { call ->
            when {
                call.method.name == "getString" && call.arguments[0] == DeliverySettingKeys.NOTIFICATIONS -> stored
                call.method.name == "getString" -> call.arguments[1]
                call.method.name == "getBoolean" && call.arguments[0] == DeliverySettingKeys.SLACK_TASK_NOTICES -> tellAuthors
                call.method.name == "getBoolean" -> call.arguments[1]
                else -> null
            }
        }

    /** Every Jira comment: issue, text, mentions. */
    private val jiraComments = mutableListOf<Triple<String, String, List<String>>>()
    private var jiraRefuses = false

    /** What Jira shows of every issue the channel reads for its mentions; none to start with. */
    private var issueRead: JiraIssue? = null
    private val jira: JiraClient =
        Mockito.mock(JiraClient::class.java) { call ->
            when (call.method.name) {
                "addMultilineCommentWithMentions" -> {
                    if (jiraRefuses) throw IllegalStateException("Jira is down")
                    @Suppress("UNCHECKED_CAST")
                    jiraComments += Triple(call.arguments[0] as String, call.arguments[1] as String, call.arguments[2] as List<String>)
                    JiraPostedComment("10001", Instant.parse("2026-11-26T10:00:00Z"))
                }
                "getIssue" -> issueRead
                else -> null
            }
        }

    /** Every GitHub comment: `org/repo#n`, body. */
    private val gitHubComments = mutableListOf<Pair<String, String>>()
    private val gitHub: GitHubClient =
        Mockito.mock(GitHubClient::class.java) { call ->
            if (call.method.name ==
                "commentOnIssue"
            ) {
                gitHubComments += "${call.arguments[0]}/${call.arguments[1]}#${call.arguments[2]}" to call.arguments[3] as String
            }
            null
        }

    /** Every Slack direct message: user, text. */
    private val dms = mutableListOf<Pair<String, String>>()
    private val slack: SlackClient =
        Mockito.mock(SlackClient::class.java) { call ->
            when (call.method.name) {
                "isConfigured" -> true
                "userIdByEmail" -> if (call.arguments[0] == "dev@acme.example") "U1" else null
                "sendDm" -> {
                    dms += call.arguments[0] as String to call.arguments[1] as String
                    "1.0"
                }
                else -> null
            }
        }

    private val links = Mockito.mock(TaskLinkRepository::class.java)
    private val portalLinks: PortalLinks =
        Mockito.mock(PortalLinks::class.java) { call ->
            if (call.method.name == "taskUrl") "https://cruise.example/delivery/${call.arguments[1]}" else null
        }
    private val taskLog = taskLogSpy()

    private val notifierService: NotifierService by lazy {
        val people = MentionPeople(portalUsers("dev@acme.example"))
        val slackChannel =
            SlackNotificationChannel(slack, TaskSlackChannelsService(Mockito.mock(TaskSlackChannelRepository::class.java), slack, taskLog), people)
        val channels =
            NotificationChannels(
                listOf(
                    GitHubNotificationChannel(gitHub, links, people, connectedCredentials()),
                    slackChannel,
                    JiraNotificationChannel(jira, links, TaskJiraStatusService(jira, settings, links), people, connectedCredentials()),
                ),
            )
        NotifierService(NotificationSettings(settings, ObjectMapper(), noChannels()), channels, slackChannel, links, settings, portalLinks, taskLog)
    }

    private fun task(
        key: String = "ACME-1",
        tracker: TaskTracker = TaskTracker.JIRA,
        vararg linked: Pair<LinkProvider, String>,
    ): DeliveryTask =
        DeliveryTask(issueKey = key, summary = "Refund memo", tracker = tracker, operatorEmail = "dev@acme.example").also { task ->
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(task, UUID.randomUUID())
            Mockito
                .`when`(links.findByTaskIdOrderByCreatedAtAsc(task.id!!))
                .thenReturn(
                    linked.mapIndexed { i, (provider, id) ->
                        TaskLink(
                            task.id!!,
                            provider,
                            id,
                            primary =
                                i == 0 && tracker == TaskTracker.GITHUB,
                        )
                    },
                )
        }

    private fun prOpened(task: DeliveryTask) =
        NotificationEvent(EventType.PR_OPENED, task, mapOf("repo" to "api", "prUrl" to "https://github.com/acme/api/pull/7"))

    @Test
    fun `a Jira task's pull request is a plain comment on its own issue, as it always was`() {
        notifierService.notify(prOpened(task()))

        assertThat(
            jiraComments,
        ).containsExactly(Triple("ACME-1", "Cruise Developer: PR created in api — https://github.com/acme/api/pull/7", emptyList()))
        assertThat(gitHubComments).isEmpty()
        assertThat(dms).isEmpty()
    }

    @Test
    fun `a GitHub task tells its issue and the Jira issue linked to it which task and where it is`() {
        val task = task("WEB-1", TaskTracker.GITHUB, LinkProvider.GITHUB to "acme/web#12", LinkProvider.JIRA to "ACM-20")

        notifierService.notify(prOpened(task))

        val told = "Cruise Developer: WEB-1 — PR created in api — https://github.com/acme/api/pull/7\nhttps://cruise.example/delivery/WEB-1"
        assertThat(gitHubComments).containsExactly("acme/web#12" to told)
        assertThat(jiraComments.map { it.first to it.second }).containsExactly("ACM-20" to told)
    }

    @Test
    fun `a task with no tracker tells its author in Slack, unless the project says not to`() {
        notifierService.notify(prOpened(task("CRUISE-3", TaskTracker.NONE)))
        tellAuthors = false
        notifierService.notify(prOpened(task("CRUISE-4", TaskTracker.NONE)))

        assertThat(dms).containsExactly(
            "U1" to "*CRUISE-3* — Refund memo: PR created in api — https://github.com/acme/api/pull/7\nhttps://cruise.example/delivery/CRUISE-3",
        )
    }

    @Test
    fun `a channel the project switched off, or one the event leaves out, is not written to`() {
        stored = """{"channels":{"GITHUB":false}}"""
        val task = task("WEB-1", TaskTracker.GITHUB, LinkProvider.GITHUB to "acme/web#12", LinkProvider.JIRA to "ACM-20")

        notifierService.notify(prOpened(task))
        notifierService.notify(prOpened(task).copy(skip = setOf(ChannelIds.JIRA)))

        assertThat(gitHubComments).isEmpty()
        assertThat(jiraComments).hasSize(1)
    }

    @Test
    fun `a message switched off sends nothing, and changed text is what is sent`() {
        stored = """{"messages":[{"id":"pr-opened","text":"{{issueKey}}: new PR {{prUrl}}","to":{"JIRA":{}}},{"id":"qa-verdict","enabled":false}]}"""

        notifierService.notify(prOpened(task()))
        notifierService.notify(NotificationEvent(EventType.QA_VERDICT, task(), mapOf("verdict" to "PASSED", "note" to "")))

        assertThat(jiraComments.map { it.second }).containsExactly("Cruise Developer: ACME-1: new PR https://github.com/acme/api/pull/7")
    }

    @Test
    fun `a question mentions the person asked`() {
        val result =
            notifierService.notify(
                NotificationEvent(
                    EventType.RESEARCH_CONFLICTS,
                    task(),
                    mapOf("count" to "1", "conflicts" to "- a vs b"),
                    asked = Person(jiraAccountId = "acc-kate"),
                ),
            )

        assertThat(jiraComments.single().third).containsExactly("acc-kate")
        assertThat(result.jiraComment?.id).isEqualTo("10001")
    }

    @Test
    fun `the project's own message goes out on its event, in its phases only, to the person it names`() {
        stored =
            """{"messages":[{"id":"c-review","event":"phase.approved","phases":["REVIEW"],
                "text":"{{issueKey}} — {{phase}} approved by {{approver}}","to":{"SLACK":{"via":"DM","mention":["OWNER"]}}}]}"""
        val task = task()

        notifierService.notify(approved(task, DeliveryPhase.PLAN))
        notifierService.notify(approved(task, DeliveryPhase.REVIEW))

        assertThat(dms).containsExactly(
            "U1" to "*ACME-1* — Refund memo: ACME-1 — Review approved by lena@acme.example\nhttps://cruise.example/delivery/ACME-1",
        )
    }

    @Test
    fun `the project's own message mentions on Jira the people in the issue's QA field`() {
        stored =
            """{"messages":[{"id":"c-waiting","event":"phase.waiting","phases":["REVIEW"],
                "text":"{{issueKey}} waits for you","to":{"JIRA":{"mention":["QA"]}}}]}"""
        issueRead =
            JiraIssue(
                key = "ACME-1",
                summary = "Refund memo",
                status = "In Review",
                issueType = "Task",
                assignee = "Kate",
                qaUsers = listOf("Jane QA", "Max Tester"),
                qaEmails = listOf("jane@acme.example"),
                qaAccountIds = listOf("acc-jane", "acc-max"),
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

        notifierService.notify(
            NotificationEvent(
                EventType.PHASE_WAITING,
                task(),
                mapOf("phase" to phaseTitle(DeliveryPhase.REVIEW), "nextPhase" to "QA"),
                phase = DeliveryPhase.REVIEW,
            ),
        )

        assertThat(jiraComments).containsExactly(Triple("ACME-1", "Cruise Developer: ACME-1 waits for you", listOf("acc-jane", "acc-max")))
    }

    @Test
    fun `a refusal is a line in the task's log, and the step goes on`() {
        jiraRefuses = true
        val task = task()

        val result = notifierService.notify(prOpened(task))

        assertThat(result.failure).contains("ACME-1")
        assertThat(taskLog.textAppendedTo(task)).contains("--- Pull request opened: Could not tell ACME-1: Jira is down")
    }

    @Test
    fun `nobody is told about the owner's own prompt change in Jira, and the owner always is in Slack`() {
        stored = """{"channels":{"SLACK":false}}"""

        notifierService.notify(NotificationEvent(EventType.PROMPT_CHANGED, task(), mapOf("what" to "Lena changed this task's Implement prompt")))

        assertThat(dms.single().second).contains("Lena changed this task's Implement prompt. Its next session runs it under your GitHub token")
        assertThat(jiraComments).isEmpty()
    }

    private fun approved(
        task: DeliveryTask,
        phase: DeliveryPhase,
    ) = NotificationEvent(
        EventType.PHASE_APPROVED,
        task,
        mapOf("phase" to phaseTitle(phase), "nextPhase" to "QA", "approver" to "lena@acme.example"),
        approver = "lena@acme.example",
        phase = phase,
    )
}
