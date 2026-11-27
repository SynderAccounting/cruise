package com.synder.cruise.notifications.slack.service

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.delivery.docs.repository.ResearchConflictRepository
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.domain.QaClarification
import com.synder.cruise.delivery.domain.QaClarificationComment
import com.synder.cruise.delivery.domain.QaClarificationComments
import com.synder.cruise.delivery.domain.QaVerdict
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.DeliveryBotComment
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.DeliveryTaskWriter
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.NotificationSettings
import com.synder.cruise.notifications.QuestionKind
import com.synder.cruise.notifications.slack.domain.SlackQuestion
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenantContext
import java.time.Instant
import java.util.Collections
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Answers given in Slack: the first human reply in the thread of a question Cruise asked in a task's channel ([SlackQuestion])
 * answers it, as a Jira comment does.
 * - A QA agent's question: the round is answered with the reply and the task goes back to the agents' queue — only while that
 *   round is still open and still holds the task.
 * - Research's conflicts: the answer goes onto the task (its card shows it); a task on autopilot waiting in Research runs it
 *   again with the answer, any other waits for its owner.
 *
 * Either way the answer goes onto the task's Jira issue too, beside the question, when the question was asked there as well:
 * one asked in Slack alone leaves Jira alone. Cruise says in the thread what happened. Bots,
 * edits, top-level messages and threads of anything else are not answers. People did answer with a new message in the channel,
 * though, so while a question there waits, such a message gets a note in its own thread pointing to the question's thread —
 * once a person and question, and worded for a message about anything else too: it is still taken as nothing.
 */
@Service
class SlackAnswersService(
    private val questions: SlackQuestionRepository,
    private val tenancy: Tenancy,
    private val slack: SlackClient,
    private val tasks: DeliveryTaskRepository,
    private val taskWriter: DeliveryTaskWriter,
    private val taskLog: TaskLog,
    private val jira: JiraClient,
    private val researchConflicts: ResearchConflictRepository,
    private val settings: NotificationSettings,
    // Lazy: the delivery service sits upstream of the notifier this package feeds.
    @Lazy private val deliveryService: DeliveryService,
) {
    /** Who was pointed to which question's thread already, as "question/user": once each; the latest [POINTED_KEPT] are kept. */
    private val pointed: MutableSet<String> =
        Collections.synchronizedSet(
            Collections.newSetFromMap(
                object : LinkedHashMap<String, Boolean>() {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > POINTED_KEPT
                },
            ),
        )

    /** A `message` event Slack sent organization [orgId]'s app; handled off the request, which Slack wants answered at once. */
    @Async
    fun onEvent(
        orgId: UUID,
        event: JsonNode,
    ) {
        val reply = Reply.of(event)
        if (reply == null) {
            ChannelMessage.of(event)?.let { pointToThread(orgId, it) }
            return
        }
        val target = questions.findTarget(orgId, reply.channel, reply.threadTs) ?: return
        val tenant = tenancy.tenantOf(target.projectId) ?: return
        try {
            TenantContext.run(tenant) { answer(target.questionId, reply) }
        } catch (e: Exception) {
            logger.warn(e) { "Slack: the reply in ${reply.channel}/${reply.threadTs} could not be taken as an answer: ${e.message}" }
        }
    }

    /** A human reply in a thread: the thread, who wrote it, what. */
    internal data class Reply(
        val channel: String,
        val threadTs: String,
        val user: String,
        val text: String,
    ) {
        companion object {
            /** [event] as a reply, or null: not a message, a bot's, an edit or other subtype, or not in a thread. */
            fun of(event: JsonNode): Reply? {
                if (event["type"]?.asText() != "message") return null
                if (event.hasNonNull("subtype") || event.hasNonNull("bot_id")) return null
                val ts = event["ts"]?.asText() ?: return null
                val threadTs = event["thread_ts"]?.asText()?.takeIf { it != ts } ?: return null
                val channel = event["channel"]?.asText() ?: return null
                val user = event["user"]?.asText() ?: return null
                val text = event["text"]?.asText()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                return Reply(channel, threadTs, user, text.take(MAX_ANSWER))
            }
        }
    }

    /** A human message in the channel itself, not in a thread: the channel, its time, who wrote it. */
    internal data class ChannelMessage(
        val channel: String,
        val ts: String,
        val user: String,
    ) {
        companion object {
            /** [event] as a message of the channel itself, or null: not a message, a bot's or another subtype, or in a thread. */
            fun of(event: JsonNode): ChannelMessage? {
                if (event["type"]?.asText() != "message") return null
                if (event.hasNonNull("subtype") || event.hasNonNull("bot_id")) return null
                val ts = event["ts"]?.asText() ?: return null
                if (event["thread_ts"]?.asText()?.let { it != ts } == true) return null
                val channel = event["channel"]?.asText() ?: return null
                val user = event["user"]?.asText() ?: return null
                return ChannelMessage(channel, ts, user)
            }
        }
    }

    private fun answer(
        questionId: UUID,
        reply: Reply,
    ) {
        val question = questions.findById(questionId).orElse(null) ?: return
        if (!settings.config().slackChannel.answers) return
        if (question.answeredAt != null) {
            say(question, "Already answered by ${question.answeredBy ?: "someone"}.")
            return
        }
        val who = slack.lookupEmail(reply.user) ?: slack.userName(reply.user) ?: reply.user
        val task = tasks.findById(question.taskId).orElse(null) ?: return
        when (question.kind) {
            QuestionKind.QA_CLARIFICATION -> qaAnswer(question, task, who, reply.text)
            QuestionKind.RESEARCH -> researchAnswer(question, task, who, reply.text)
        }
    }

    private fun qaAnswer(
        question: SlackQuestion,
        task: DeliveryTask,
        who: String,
        text: String,
    ) {
        val now = Instant.now()
        var askedInJira = false
        val answered =
            taskWriter.update(task.id!!) { fresh ->
                val open = fresh.openRound(question.refId) ?: return@update false
                askedInJira = open.questionCommentId != null || open.questionPostedAt != null
                open.answeredAt = now
                open.answeredBy = who
                open.answerComments = QaClarificationComments.encode(listOf(QaClarificationComment(who, now, text)))
                fresh.clearQaAgentVerdict()
                taskLog.append(fresh, "\n--- QA CLARIFICATION ANSWERED in Slack by $who — back in the QA agent queue ---\n")
                true
            } == true
        if (!answered) {
            say(question, "This question is no longer open — ${task.issueKey} moved on, so the answer was not taken.")
            return
        }
        recorded(question, who, text, now)
        if (askedInJira) copyToJira(task, who, text)
        say(question, "Got it — the QA agent goes on with your answer.")
    }

    private fun researchAnswer(
        question: SlackQuestion,
        task: DeliveryTask,
        who: String,
        text: String,
    ) {
        recorded(question, who, text, Instant.now())
        taskLog.append(task, "\n--- RESEARCH QUESTION ANSWERED in Slack by $who ---\n$text\n")
        // The conflicts' row says whether Jira was asked too: its comment id.
        if (researchConflicts.findById(question.refId).map { it.jiraCommentId != null }.orElse(false)) copyToJira(task, who, text)
        val waiting = task.phase == DeliveryPhase.RESEARCH && task.phaseStatus == PhaseStatus.WAITING_APPROVAL
        if (!(task.autopilot && waiting)) {
            say(
                question,
                if (waiting) {
                    "Got it — your answer is on ${task.issueKey}, and its owner runs Research again with it."
                } else {
                    "Got it — your answer is on ${task.issueKey}."
                },
            )
            return
        }
        try {
            deliveryService.requestChanges(task.id!!, "Answer to Research's conflicts from $who:\n$text")
            say(question, "Got it — Research runs again with your answer.")
        } catch (e: Exception) {
            logger.warn { "Slack: Research of ${task.issueKey} could not run again with the answer: ${e.message}" }
            say(question, "Got it — your answer is on ${task.issueKey}, but Research could not run again: ${e.message}")
        }
    }

    /** [message], in a channel whose latest question is not answered yet: its writer is pointed to that question's thread. */
    private fun pointToThread(
        orgId: UUID,
        message: ChannelMessage,
    ) {
        val target = questions.findOpenInChannel(orgId, message.channel) ?: return
        val tenant = tenancy.tenantOf(target.projectId) ?: return
        try {
            TenantContext.run(tenant) { point(target.questionId, message) }
        } catch (e: Exception) {
            logger.warn(e) { "Slack: ${message.channel}/${message.ts} could not be pointed to its question's thread: ${e.message}" }
        }
    }

    private fun point(
        questionId: UUID,
        message: ChannelMessage,
    ) {
        val question = questions.findById(questionId).orElse(null) ?: return
        if (!settings.config().slackChannel.answers || question.answeredAt != null) return
        // A message from before the question was asked is not about it.
        if (!after(message.ts, question.messageTs)) return
        val task = tasks.findById(question.taskId).orElse(null) ?: return
        if (!waitsOn(question, task) || !pointed.add("${question.id}/${message.user}")) return
        val thread = slack.permalink(question.channelId, question.messageTs)?.let { "<$it|the question's thread>" } ?: "the question's thread"
        tell(
            message.channel,
            message.ts,
            "If this is your answer to Cruise's question, post it as a reply in $thread instead: " +
                "Cruise takes answers only there and reads nothing else in this channel.",
        )
        val who = slack.lookupEmail(message.user) ?: slack.userName(message.user) ?: message.user
        taskLog.append(task, "\n--- NOT AN ANSWER in Slack: $who wrote in the channel, not in the question's thread — pointed there ---\n")
    }

    /** Whether [task] still waits on [question]: Research on its conflicts, the QA agent on its round. */
    private fun waitsOn(
        question: SlackQuestion,
        task: DeliveryTask,
    ): Boolean =
        when (question.kind) {
            QuestionKind.RESEARCH -> task.phase == DeliveryPhase.RESEARCH && task.phaseStatus == PhaseStatus.WAITING_APPROVAL
            QuestionKind.QA_CLARIFICATION -> task.openRound(question.refId) != null
        }

    /** The QA round [roundId] while it is still open and still holds the task: the one a reply may answer. */
    private fun DeliveryTask.openRound(roundId: UUID): QaClarification? =
        openClarification()?.takeIf {
            it.id == roundId &&
                qaAgentResolution == QaVerdict.NEED_CLARIFICATION &&
                qaAgentResolutionPhase == phase &&
                qaHandedOverAt == null
        }

    private fun recorded(
        question: SlackQuestion,
        who: String,
        text: String,
        at: Instant,
    ) {
        question.answeredAt = at
        question.answeredBy = who
        question.answerText = text
        questions.save(question)
    }

    /** The answer on the task's own Jira issue, beside the question asked there, signed as Cruise's. */
    private fun copyToJira(
        task: DeliveryTask,
        who: String,
        text: String,
    ) {
        if (!task.inJira) return
        runCatching {
            jira.addMultilineCommentWithMentions(
                task.issueKey,
                "${DeliveryBotComment.MARKER}: Answered in Slack by $who:\n$text",
                emptyList(),
            )
        }.onFailure { logger.warn { "Slack: the answer could not be copied to ${task.issueKey}: ${it.message}" } }
    }

    /** Cruise's word in the question's thread. */
    private fun say(
        question: SlackQuestion,
        text: String,
    ) = tell(question.channelId, question.messageTs, text)

    /** Cruise's word in the thread of message [ts] of [channel]. */
    private fun tell(
        channel: String,
        ts: String,
        text: String,
    ) {
        runCatching { slack.sendMessage(channel, text, threadTs = ts) }
            .onFailure { logger.warn { "Slack: could not reply in the thread of $channel/$ts: ${it.message}" } }
    }

    companion object {
        const val MAX_ANSWER = 4_000

        /** How many "question/user" pairs [pointed] keeps. */
        private const val POINTED_KEPT = 10_000

        /** Whether Slack's time [ts] comes after [than]: both seconds with a fraction, as Slack writes them. */
        private fun after(
            ts: String,
            than: String,
        ): Boolean {
            val time = ts.toBigDecimalOrNull() ?: return false
            val question = than.toBigDecimalOrNull() ?: return false
            return time > question
        }
    }
}
