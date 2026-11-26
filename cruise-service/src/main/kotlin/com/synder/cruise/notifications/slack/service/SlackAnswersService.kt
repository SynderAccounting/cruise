package com.synder.cruise.notifications.slack.service

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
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
 * Either way the answer is copied to the task's Jira issue for the record, and Cruise says in the thread what happened. Bots,
 * edits, top-level messages and threads of anything else are not answers.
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
    private val settings: NotificationSettings,
    // Lazy: the delivery service sits upstream of the notifier this package feeds.
    @Lazy private val deliveryService: DeliveryService,
) {
    /** A `message` event Slack sent organization [orgId]'s app; handled off the request, which Slack wants answered at once. */
    @Async
    fun onEvent(
        orgId: UUID,
        event: JsonNode,
    ) {
        val reply = Reply.of(event) ?: return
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
        val answered =
            taskWriter.update(task.id!!) { fresh ->
                val open =
                    fresh.openClarification()?.takeIf {
                        it.id == question.refId &&
                            fresh.qaAgentResolution == QaVerdict.NEED_CLARIFICATION &&
                            fresh.qaAgentResolutionPhase == fresh.phase &&
                            fresh.qaHandedOverAt == null
                    } ?: return@update false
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
        copyToJira(task, who, text)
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
        copyToJira(task, who, text)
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

    /** The answer on the task's own Jira issue too, signed as Cruise's: the record stays where the question was asked before. */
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
    ) {
        runCatching { slack.sendMessage(question.channelId, text, threadTs = question.messageTs) }
            .onFailure { logger.warn { "Slack: could not reply in the thread of ${question.channelId}/${question.messageTs}: ${it.message}" } }
    }

    companion object {
        const val MAX_ANSWER = 4_000
    }
}
