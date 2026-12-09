package com.synder.cruise.notifications.slack.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.TaskGitHubIdentityService
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.notifications.NotificationSettings
import com.synder.cruise.notifications.slack.repository.SlackQuestionRepository
import com.synder.cruise.notifications.slack.repository.TaskKeyRepository
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import com.synder.cruise.notifications.slack.repository.TaskTarget
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * A person asking Cruise in Slack where a task stands, answered with its status ([TaskChannelStatusService.reply]) in the thread they
 * asked in:
 * - in a task's channel, one of its project's status words posted alone, or a mention of Cruise with any words — anyone in the
 *   channel may ask, the channel being the task's;
 * - anywhere else, a mention of Cruise with the task's key, or the key in a direct message — only a member of the task's
 *   project gets it, and anybody else hears there is no task they can see, which does not tell whether one exists.
 * In a question's thread a status word asks for the status and is no answer; any other reply there is the question's.
 */
@Service
class SlackStatusRequestsService(
    private val channels: TaskSlackChannelRepository,
    private val keys: TaskKeyRepository,
    private val questions: SlackQuestionRepository,
    private val tasks: DeliveryTaskRepository,
    private val tenancy: Tenancy,
    private val slack: SlackClient,
    private val taskChannelStatusService: TaskChannelStatusService,
    private val settings: NotificationSettings,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
) {
    /** Whether [message] is a status word posted in a task's channel — and then the status is the reply. */
    fun word(
        orgId: UUID,
        message: SlackMessage,
    ): Boolean {
        val target = channels.findTarget(orgId, message.channel) ?: return false
        return inProject(target) { task ->
            if (!isStatusWord(message)) return@inProject false
            taskChannelStatusService.reply(task, message.channel, message.replyTs)
            true
        } == true
    }

    /** Whether [message] is one of its task channel's status words — a request, never an answer — without answering it. */
    fun isWord(
        orgId: UUID,
        message: SlackMessage,
    ): Boolean {
        val target = channels.findTarget(orgId, message.channel) ?: return false
        return inProject(target) { isStatusWord(message) } == true
    }

    /** Cruise mentioned in a channel: the status of the channel's task, or of the task the message names by its key. */
    fun mention(
        orgId: UUID,
        message: SlackMessage,
    ) {
        val target = channels.findTarget(orgId, message.channel) ?: return byKey(orgId, message)
        inProject(target) { task ->
            // In a question's thread, anything but a status word answers the question: the answer's own path takes it.
            val inQuestion = message.threadTs?.let { questions.findTarget(orgId, message.channel, it) } != null
            if (inQuestion && !isStatusWord(message)) return@inProject
            taskChannelStatusService.reply(task, message.channel, message.replyTs)
        }
    }

    /** A direct message to Cruise: the status of the task it names by its key. */
    fun direct(
        orgId: UUID,
        message: SlackMessage,
    ) = byKey(orgId, message)

    private fun byKey(
        orgId: UUID,
        message: SlackMessage,
    ) {
        val thread = message.replyTs.takeUnless { message.direct }
        val key = SlackMessage.keyIn(message.text) ?: return say(message.channel, thread, HELP)
        val email = slack.lookupEmail(message.user)
        val answered =
            email != null &&
                keys.findByKey(orgId, key).any { target ->
                    inProject(target) { task ->
                        if (!taskGitHubIdentityService.worksIn(email, task)) return@inProject false
                        taskChannelStatusService.reply(task, message.channel, thread)
                        true
                    } == true
                }
        if (!answered) say(message.channel, thread, "No task $key that you can see in Cruise: there is none, or you are not a member of its project.")
    }

    /** Whether [message]'s words are one of the open project's status words. */
    private fun isStatusWord(message: SlackMessage): Boolean = message.plain in settings.config().slackChannel.statusWords

    /** [work] on [target]'s task, run as its project; null when the project or the task is gone. */
    private fun <T> inProject(
        target: TaskTarget,
        work: (DeliveryTask) -> T,
    ): T? {
        val tenant = tenancy.tenantOf(target.projectId) ?: return null
        return TenantContext.run(tenant) { tasks.findById(target.taskId).orElse(null)?.let(work) }
    }

    private fun say(
        channel: String,
        thread: String?,
        text: String,
    ) {
        runCatching { slack.sendMessage(channel, text, threadTs = thread) }
            .onFailure { logger.warn { "Slack: could not answer in $channel: ${it.message}" } }
    }

    companion object {
        const val HELP =
            "Ask me where a task stands with its key, like `@Cruise ACME-142`. In a task's own channel, mentioning me is enough."
    }
}
