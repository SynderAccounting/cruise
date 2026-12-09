package com.synder.cruise.notifications.slack

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.docs.domain.ResearchConflict
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarification
import com.synder.cruise.delivery.domain.QaVerdict
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.portalUsers
import com.synder.cruise.delivery.service.taskLogSpy
import com.synder.cruise.delivery.service.taskWriter
import com.synder.cruise.delivery.service.textAppendedTo
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.jira.JiraIssue
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.slack.SlackRefusal
import com.synder.cruise.notifications.ChannelVisibility
import com.synder.cruise.notifications.Destination
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.MentionPeople
import com.synder.cruise.notifications.MentionRole
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.NotificationSettings
import com.synder.cruise.notifications.NotificationsConfig
import com.synder.cruise.notifications.OutgoingMessage
import com.synder.cruise.notifications.Person
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.SlackChannelSettings
import com.synder.cruise.notifications.SlackVia
import com.synder.cruise.notifications.channels.SlackNotificationChannel
import com.synder.cruise.notifications.noChannels
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import com.synder.cruise.notifications.slack.domain.TaskSlackChannel
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.notifications.slack.repository.SlackQuestionTarget
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import com.synder.cruise.notifications.slack.service.SlackAnswersService
import com.synder.cruise.notifications.slack.service.TaskSlackChannelsService
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import java.time.Instant
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/**
 * The task's Slack channel — opened at the first message that goes there, named after the key, the people a message names
 * invited, archived at the end — and the answers given in the threads of its questions.
 */
class SlackNotificationsTest {
    private val tasks = Mockito.mock(DeliveryTaskRepository::class.java)
    private val taskLog = taskLogSpy(tasks)

    // ── Slack, as a list of what was done ─────────────────────────────────────────

    private val taken = mutableSetOf("acme-142")
    private val opened = mutableListOf<String>()

    /** Whether each channel opened was a private one, in order. */
    private val openedPrivate = mutableListOf<Boolean>()
    private val invited = mutableListOf<Pair<String, String>>()
    private val archived = mutableListOf<String>()

    /** Every message: conversation, text, thread. */
    private val posted = mutableListOf<Triple<String, String, String?>>()

    private val slack: SlackClient =
        Mockito.mock(SlackClient::class.java) { call ->
            when (call.method.name) {
                "isConfigured" -> true
                "createChannel" -> {
                    val name = call.arguments[0] as String
                    if (!taken.add(name)) throw SlackRefusal("conversations.create", "name_taken")
                    opened += name
                    openedPrivate += call.arguments[1] as Boolean
                    "G-$name" to name
                }
                "userIdByEmail" ->
                    mapOf("dev@acme.example" to "U-DEV", "kate@acme.example" to "U-KATE", "rita@acme.example" to "U-RITA")[call.arguments[0]]
                "lookupEmail" -> "kate@acme.example"
                "invite" -> {
                    @Suppress("UNCHECKED_CAST")
                    (call.arguments[1] as List<String>).forEach { invited += call.arguments[0] as String to it }
                    null
                }
                "archive" -> {
                    archived += call.arguments[0] as String
                    null
                }
                "sendMessage" -> {
                    posted += Triple(call.arguments[0] as String, call.arguments[1] as String, call.arguments[2] as String?)
                    "1700000000.000${posted.size}"
                }
                "permalink" -> "https://acme.slack.com/archives/G1/p10"
                else -> null
            }
        }

    // ── The channel's row, as a list ───────────────────────────────────────────────

    private val rows = mutableListOf<TaskSlackChannel>()
    private val channelRows: TaskSlackChannelRepository =
        Mockito.mock(TaskSlackChannelRepository::class.java) { call ->
            when (call.method.name) {
                "findFirstByTaskIdAndArchivedAtIsNull" -> rows.firstOrNull { it.taskId == call.arguments[0] && it.archivedAt == null }
                "saveAndFlush", "save" -> (call.arguments[0] as TaskSlackChannel).also { if (rows.none { r -> r === it }) rows += it }
                else -> null
            }
        }

    private val taskChannels = TaskSlackChannelsService(channelRows, slack, taskLog)
    private val channel = SlackNotificationChannel(slack, taskChannels, MentionPeople(portalUsers("dev@acme.example")))

    private fun task(autopilot: Boolean = false): DeliveryTask =
        DeliveryTask(issueKey = "ACME-142", summary = "Refund memo", operatorEmail = "dev@acme.example", assigneeEmail = "kate@acme.example").also {
            it.autopilot = autopilot
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
            Mockito.`when`(tasks.findById(it.id!!)).thenReturn(Optional.of(it))
        }

    private val channelsOn = NotificationsConfig(slackChannel = SlackChannelSettings(enabled = true, invite = listOf(MentionRole.OWNER)))

    private fun message(
        event: NotificationEvent,
        text: String,
        destination: Destination = Destination(listOf(MentionRole.ASKED), SlackVia.CHANNEL),
        config: NotificationsConfig = channelsOn,
    ) = OutgoingMessage(event, "m", text, destination, config, mapOf("taskUrl" to "https://cruise.example/delivery/ACME-142"))

    @Test
    fun `the first message opens the task's public channel under its key, inviting the owner and the person it asks`() {
        val task = task()
        taken.clear()

        val outcome =
            channel.deliver(
                message(
                    NotificationEvent(EventType.RESEARCH_CONFLICTS, task, asked = Person(email = "kate@acme.example")),
                    "Research found 1 conflict(s)",
                ),
            )

        assertThat(opened).containsExactly("acme-142")
        assertThat(openedPrivate).containsExactly(false)
        assertThat(invited).containsExactlyInAnyOrder("G-acme-142" to "U-KATE", "G-acme-142" to "U-DEV")
        val (conversation, text, thread) = posted.single()
        assertThat(conversation).isEqualTo("G-acme-142")
        assertThat(text)
            .startsWith("<@U-KATE> Research found 1 conflict(s)\n\n_Your answer goes onto the task")
            .endsWith(
                "\n*Answer in the thread of this message (Reply in thread), in one reply. " +
                    "A new message in the channel is not taken as an answer.*",
            )
        assertThat(thread).isNull()
        assertThat(outcome.single().slackMessage?.channelId).isEqualTo("G-acme-142")
        assertThat(taskLog.textAppendedTo(task)).contains("opened the public channel #acme-142")
    }

    @Test
    fun `a project that keeps its task channels private gets a private one`() {
        val task = task()
        taken.clear()
        val private =
            NotificationsConfig(
                slackChannel = SlackChannelSettings(enabled = true, invite = listOf(MentionRole.OWNER), visibility = ChannelVisibility.PRIVATE),
            )

        channel.deliver(
            message(NotificationEvent(EventType.RESEARCH_CONFLICTS, task, asked = Person(email = "kate@acme.example")), "Q", config = private),
        )

        assertThat(openedPrivate).containsExactly(true)
        assertThat(taskLog.textAppendedTo(task)).contains("opened the private channel #acme-142")
    }

    /** People answered with a new message in the channel: every question ends by saying the answer goes in its thread. */
    @Test
    fun `every question ends by saying that its answer goes in its thread`() {
        val last =
            "*Answer in the thread of this message (Reply in thread), in one reply. " +
                "A new message in the channel is not taken as an answer.*"

        assertThat(SlackNotificationChannel.hint(QuestionKind.RESEARCH, task(autopilot = true)))
            .isEqualTo("_Research then runs again with your answer._\n$last")
        assertThat(SlackNotificationChannel.hint(QuestionKind.RESEARCH, task(autopilot = false)))
            .isEqualTo("_Your answer goes onto the task, and its owner runs Research again with it._\n$last")
        assertThat(SlackNotificationChannel.hint(QuestionKind.QA_CLARIFICATION, task()))
            .isEqualTo("_The QA agent then goes on with your answer._\n$last")
    }

    /** Whoever wrote the issue, once the project invites the reporter: Slack finds them by the email the Jira issue shows. */
    @Test
    fun `a project that invites the reporter gets the Jira issue's reporter into the task's channel`() {
        val jira = Mockito.mock(JiraClient::class.java)
        Mockito.`when`(jira.getIssue("ACME-142")).thenReturn(reporterIssue("rita@acme.example"))
        val withReporter = SlackNotificationChannel(slack, taskChannels, MentionPeople(portalUsers("dev@acme.example"), jira))
        val config =
            NotificationsConfig(slackChannel = SlackChannelSettings(enabled = true, invite = listOf(MentionRole.OWNER, MentionRole.REPORTER)))
        taken.clear()

        withReporter.deliver(
            message(
                NotificationEvent(EventType.RESEARCH_CONFLICTS, task(), asked = Person(email = "kate@acme.example")),
                "Research found 1 conflict(s)",
                config = config,
            ),
        )

        assertThat(invited).containsExactlyInAnyOrder("G-acme-142" to "U-KATE", "G-acme-142" to "U-DEV", "G-acme-142" to "U-RITA")
        assertThat(channel.roles).contains(MentionRole.REPORTER)
    }

    private fun reporterIssue(email: String) =
        JiraIssue(
            key = "ACME-142",
            summary = "Refund memo",
            status = "In Progress",
            issueType = "Task",
            assignee = "Kate",
            reporterEmail = email,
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
    fun `a name in use gets -2, and a channel once open is used again with nobody re-invited but those named`() {
        val task = task()

        channel.deliver(message(NotificationEvent(EventType.PR_OPENED, task), "PR created", Destination()))
        channel.deliver(message(NotificationEvent(EventType.PR_OPENED, task), "Another", Destination()))

        assertThat(opened).containsExactly("acme-142-2")
        assertThat(invited).containsExactly("G-acme-142-2" to "U-DEV")
        assertThat(posted.map { it.second }).containsExactly("PR created", "Another")
    }

    @Test
    fun `with the project's channels off, Slack is a direct message to the people named`() {
        val outcome =
            channel.deliver(
                message(
                    NotificationEvent(EventType.PR_OPENED, task()),
                    "PR created",
                    Destination(listOf(MentionRole.OWNER), SlackVia.CHANNEL),
                    NotificationsConfig(),
                ),
            )

        assertThat(opened).isEmpty()
        assertThat(outcome.single().target).isEqualTo("dev@acme.example")
        verify(slack).sendDm("U-DEV", "*ACME-142* — Refund memo: PR created\nhttps://cruise.example/delivery/ACME-142")
    }

    @Test
    fun `a done task's channel is archived, once`() {
        val task = task()
        channel.deliver(message(NotificationEvent(EventType.PR_OPENED, task), "PR created", Destination()))

        taskChannels.archive(task)
        taskChannels.archive(task)

        assertThat(archived).containsExactly("G-acme-142-2")
        assertThat(rows.single().archivedAt).isNotNull()
    }

    @Test
    fun `a channel name is the key in lower case, in Slack's letters`() {
        assertThat(TaskSlackChannelsService.baseName("ACME-142")).isEqualTo("acme-142")
        assertThat(TaskSlackChannelsService.baseName("Web.App 7")).isEqualTo("web-app-7")
    }

    // ── Answers ──────────────────────────────────────────────────────────────────

    private val projectId = UUID.randomUUID()
    private val questions = mutableListOf<SlackQuestion>()
    private val questionRows: SlackQuestionRepository =
        Mockito.mock(SlackQuestionRepository::class.java) { call ->
            when (call.method.name) {
                "findTarget" ->
                    questions.firstOrNull { it.channelId == call.arguments[1] && it.messageTs == call.arguments[2] }?.let { q ->
                        object : SlackQuestionTarget {
                            override val projectId = this@SlackNotificationsTest.projectId
                            override val questionId = q.id!!
                        }
                    }
                "findOpenInChannel" ->
                    questions.filter { it.channelId == call.arguments[1] && it.answeredAt == null }.maxByOrNull { it.askedAt }?.let { q ->
                        object : SlackQuestionTarget {
                            override val projectId = this@SlackNotificationsTest.projectId
                            override val questionId = q.id!!
                        }
                    }
                "findById" -> Optional.ofNullable(questions.firstOrNull { it.id == call.arguments[0] })
                "save" -> call.arguments[0]
                else -> null
            }
        }
    private val jira = Mockito.mock(JiraClient::class.java)
    private val deliveryService = Mockito.mock(DeliveryService::class.java)
    private val conflictRows = Mockito.mock(ResearchConflictRepository::class.java)
    private val resolver: DeliverySettingsResolver =
        Mockito.mock(DeliverySettingsResolver::class.java) { call ->
            if (call.method.name == "getString" && call.arguments[0] == DeliverySettingKeys.NOTIFICATIONS) "" else call.arguments.getOrNull(1)
        }
    private val tenancy: Tenancy =
        Mockito.mock(Tenancy::class.java) { call -> if (call.method.name == "tenantOf") Tenant(UUID.randomUUID(), projectId) else null }

    private val answers =
        SlackAnswersService(
            questionRows,
            tenancy,
            slack,
            tasks,
            taskWriter(tasks),
            taskLog,
            jira,
            conflictRows,
            NotificationSettings(resolver, ObjectMapper(), noChannels()),
            deliveryService,
        )

    private fun asked(
        task: DeliveryTask,
        kind: QuestionKind,
        refId: UUID,
    ): SlackQuestion =
        SlackQuestion(task.id!!, kind, refId, "G1", "1.0").also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
            questions += it
        }

    private fun reply(
        text: String = "Use the reason",
        thread: String = "1.0",
        extra: String = "",
    ) = ObjectMapper().readTree("""{"type":"message","channel":"G1","user":"U-KATE","text":"$text","ts":"2.0","thread_ts":"$thread"$extra}""")

    /** A message in channel G1 itself, in no thread. */
    private fun channelMessage(
        text: String,
        ts: String = "2.0",
        user: String = "U-KATE",
        extra: String = "",
    ) = ObjectMapper().readTree("""{"type":"message","channel":"G1","user":"$user","text":"$text","ts":"$ts"$extra}""")

    /** A task whose QA round waits for an answer — its question a Jira comment too unless [inJira] is false. */
    private fun awaitingAnswer(inJira: Boolean = true): Pair<DeliveryTask, QaClarification> {
        val task = task()
        task.phase = DeliveryPhase.TESTING
        task.qaAgentResolution = QaVerdict.NEED_CLARIFICATION
        task.qaAgentResolutionPhase = DeliveryPhase.TESTING
        val round = QaClarification(task.id!!, DeliveryPhase.TESTING, 1, "Which tenant?", Instant.now())
        if (inJira) round.questionCommentId = "10001"
        BaseEntity::class.java
            .getDeclaredField("id")
            .apply { isAccessible = true }
            .set(round, UUID.randomUUID())
        task.qaClarifications.add(round)
        return task to round
    }

    @Test
    fun `a reply in a QA question's thread answers the round and sends the task back to the agents`() {
        val (task, round) = awaitingAnswer()
        val question = asked(task, QuestionKind.QA_CLARIFICATION, round.id!!)

        answers.onEvent(UUID.randomUUID(), reply())

        assertThat(round.answeredBy).isEqualTo("kate@acme.example")
        assertThat(round.answerComments).contains("Use the reason")
        assertThat(task.qaAgentResolution).isNull()
        assertThat(question.answerText).isEqualTo("Use the reason")
        verify(
            jira,
        ).addMultilineCommentWithMentions("ACME-142", "Cruise Developer: Answered in Slack by kate@acme.example:\nUse the reason", emptyList())
        assertThat(posted.single()).isEqualTo(Triple("G1", "Got it — the QA agent goes on with your answer.", "1.0"))
    }

    /**
     * The answer goes onto the Jira issue only beside its question: a question asked in Slack alone — a QA round, or
     * Research's conflicts — leaves Jira alone, and one Jira was asked too gets the answer there.
     */
    @Test
    fun `an answer is copied to Jira only where the question was asked there too`() {
        val copied = "Cruise Developer: Answered in Slack by kate@acme.example:\nUse the reason"
        val (slackOnly, round) = awaitingAnswer(inJira = false)
        asked(slackOnly, QuestionKind.QA_CLARIFICATION, round.id!!)

        answers.onEvent(UUID.randomUUID(), reply())

        assertThat(round.answeredBy).isEqualTo("kate@acme.example")
        verify(jira, never()).addMultilineCommentWithMentions("ACME-142", copied, emptyList())

        val research =
            task().apply {
                phase = DeliveryPhase.RESEARCH
                phaseStatus = PhaseStatus.WAITING_APPROVAL
            }
        val askedInSlack = conflicts(research, jiraCommentId = null)
        questions.clear()
        asked(research, QuestionKind.RESEARCH, askedInSlack.id!!)
        answers.onEvent(UUID.randomUUID(), reply())
        verify(jira, never()).addMultilineCommentWithMentions("ACME-142", copied, emptyList())

        val askedInBoth = conflicts(research, jiraCommentId = "10002")
        questions.clear()
        asked(research, QuestionKind.RESEARCH, askedInBoth.id!!)
        answers.onEvent(UUID.randomUUID(), reply())
        verify(jira).addMultilineCommentWithMentions("ACME-142", copied, emptyList())
    }

    /** A Research conflicts row of [task], found by its id; asked in Jira when it has [jiraCommentId]. */
    private fun conflicts(
        task: DeliveryTask,
        jiraCommentId: String?,
    ): ResearchConflict =
        ResearchConflict(taskId = task.id!!, conflicts = "Two sources disagree", foundBy = "local").also {
            it.jiraCommentId = jiraCommentId
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
            Mockito.`when`(conflictRows.findById(it.id!!)).thenReturn(Optional.of(it))
        }

    @Test
    fun `a second reply is told who answered, and a task that moved on takes no answer`() {
        val (task, round) = awaitingAnswer()
        asked(task, QuestionKind.QA_CLARIFICATION, round.id!!)
        answers.onEvent(UUID.randomUUID(), reply())
        answers.onEvent(UUID.randomUUID(), reply("Or not"))

        val (other, otherRound) = awaitingAnswer()
        other.qaHandedOverAt = Instant.now()
        SlackQuestion(other.id!!, QuestionKind.QA_CLARIFICATION, otherRound.id!!, "G1", "3.0").also {
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(it, UUID.randomUUID())
            questions += it
        }
        answers.onEvent(UUID.randomUUID(), reply(thread = "3.0"))

        assertThat(posted.map { it.second }).containsExactly(
            "Got it — the QA agent goes on with your answer.",
            "Already answered by kate@acme.example.",
            "This question is no longer open — ACME-142 moved on, so the answer was not taken.",
        )
        assertThat(otherRound.answeredAt).isNull()
    }

    @Test
    fun `an answer to Research runs it again on autopilot, and waits for the owner otherwise`() {
        val onAutopilot =
            task(autopilot = true).apply {
                phase = DeliveryPhase.RESEARCH
                phaseStatus = PhaseStatus.WAITING_APPROVAL
            }
        asked(onAutopilot, QuestionKind.RESEARCH, UUID.randomUUID())

        answers.onEvent(UUID.randomUUID(), reply())

        verify(deliveryService).requestChanges(onAutopilot.id!!, "Answer to Research's conflicts from kate@acme.example:\nUse the reason")
        assertThat(posted.last().second).isEqualTo("Got it — Research runs again with your answer.")

        val byHand =
            task().apply {
                phase = DeliveryPhase.RESEARCH
                phaseStatus = PhaseStatus.WAITING_APPROVAL
            }
        questions.clear()
        asked(byHand, QuestionKind.RESEARCH, UUID.randomUUID())
        answers.onEvent(UUID.randomUUID(), reply())

        verify(deliveryService, never()).requestChanges(byHand.id!!, "Answer to Research's conflicts from kate@acme.example:\nUse the reason")
        assertThat(posted.last().second).isEqualTo("Got it — your answer is on ACME-142, and its owner runs Research again with it.")
    }

    @Test
    fun `bots, edits and threads of anything else are no answers`() {
        val (task, round) = awaitingAnswer()
        asked(task, QuestionKind.QA_CLARIFICATION, round.id!!)

        answers.onEvent(UUID.randomUUID(), reply(extra = ""","bot_id":"B1""""))
        answers.onEvent(UUID.randomUUID(), reply(extra = ""","subtype":"message_changed""""))
        answers.onEvent(UUID.randomUUID(), reply(thread = "9.9"))

        assertThat(round.answeredAt).isNull()
        verify(slack, never()).sendMessage(anyString(), anyString(), anyString(), ArgumentMatchers.any())
    }

    /**
     * People answered with a new message in the channel. It answers nothing, whatever it says — it may be about something
     * else — and while a question there waits, its writer is pointed to the question's thread: once a person, in the
     * message's own thread.
     */
    @Test
    fun `a message in the channel itself answers nothing, and its writer is pointed to the question's thread once`() {
        val (task, round) = awaitingAnswer()
        asked(task, QuestionKind.QA_CLARIFICATION, round.id!!)

        answers.onEvent(UUID.randomUUID(), channelMessage("The tenant is ACME", ts = "2.0"))
        answers.onEvent(UUID.randomUUID(), channelMessage("And one more thing", ts = "3.0"))
        answers.onEvent(UUID.randomUUID(), channelMessage("Is the demo at five?", ts = "4.0", user = "U-DEV"))

        val pointer =
            "If this is your answer to Cruise's question, post it as a reply in " +
                "<https://acme.slack.com/archives/G1/p10|the question's thread> instead: " +
                "Cruise takes answers only there and reads nothing else in this channel."
        assertThat(posted).containsExactly(Triple("G1", pointer, "2.0"), Triple("G1", pointer, "4.0"))
        assertThat(round.answeredAt).isNull()
        assertThat(task.qaAgentResolution).isEqualTo(QaVerdict.NEED_CLARIFICATION)
        assertThat(taskLog.textAppendedTo(task)).contains("NOT AN ANSWER in Slack: kate@acme.example wrote in the channel")
    }

    @Test
    fun `a message in the channel gets nothing while no question there waits, nor a bot's, nor one from before the question`() {
        val answered =
            task().apply {
                phase = DeliveryPhase.RESEARCH
                phaseStatus = PhaseStatus.WAITING_APPROVAL
            }
        asked(answered, QuestionKind.RESEARCH, UUID.randomUUID()).answeredAt = Instant.now()
        answers.onEvent(UUID.randomUUID(), channelMessage("Thanks"))

        questions.clear()
        val movedOn = task().apply { phase = DeliveryPhase.PLAN }
        asked(movedOn, QuestionKind.RESEARCH, UUID.randomUUID())
        answers.onEvent(UUID.randomUUID(), channelMessage("Hello"))

        questions.clear()
        val waiting =
            task().apply {
                phase = DeliveryPhase.RESEARCH
                phaseStatus = PhaseStatus.WAITING_APPROVAL
            }
        asked(waiting, QuestionKind.RESEARCH, UUID.randomUUID())
        answers.onEvent(UUID.randomUUID(), channelMessage("Deployed", extra = ""","bot_id":"B1""""))
        answers.onEvent(UUID.randomUUID(), channelMessage("Joined", extra = ""","subtype":"channel_join""""))
        answers.onEvent(UUID.randomUUID(), channelMessage("Before it", ts = "0.5"))

        assertThat(posted).isEmpty()
    }
}
