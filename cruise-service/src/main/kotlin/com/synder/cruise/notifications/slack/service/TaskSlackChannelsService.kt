package com.synder.cruise.notifications.slack.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.slack.SlackRefusal
import com.synder.cruise.notifications.ChannelVisibility
import com.synder.cruise.notifications.slack.domain.TaskSlackChannel
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import java.time.Instant
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * A task's Slack channel — public, or private as the project chooses ([ChannelVisibility]): opened the first time a message has
 * to go there, named after the task's key (`acme-142`, `acme-142-2` when that is taken), with the people a message names
 * invited as it is sent; archived when the task is done. One open channel per task — the database says so — and an archived
 * one is never reopened: a later message opens a new one.
 */
@Service
class TaskSlackChannelsService(
    private val channels: TaskSlackChannelRepository,
    private val slack: SlackClient,
    private val taskLog: TaskLog,
    /** The status pinned in a channel; lazy, as it reads the task through services that notify. Null only in tests: no status. */
    @Lazy private val taskChannelStatusService: TaskChannelStatusService? = null,
) {
    /**
     * [task]'s open channel, and whether it was opened just now — with [visibility] when it is. Throws [SlackRefusal] when Slack
     * will not open one.
     */
    fun channelFor(
        task: DeliveryTask,
        visibility: ChannelVisibility = ChannelVisibility.PUBLIC,
    ): Pair<TaskSlackChannel, Boolean> {
        val taskId = task.id!!
        channels.findFirstByTaskIdAndArchivedAtIsNull(taskId)?.let { return it to false }
        val private = visibility == ChannelVisibility.PRIVATE
        val (id, name) = open(baseName(task.issueKey), private)
        val opened =
            try {
                channels.saveAndFlush(TaskSlackChannel(taskId = taskId, channelId = id, channelName = name))
            } catch (e: DataIntegrityViolationException) {
                // Another message opened one at the same moment: that one is the task's, this one goes.
                runCatching { slack.archive(id) }
                return (channels.findFirstByTaskIdAndArchivedAtIsNull(taskId) ?: throw e) to false
            }
        val kind = if (private) "private" else "public"
        taskLog.append(taskId, "\n--- Slack: opened the $kind channel #$name for ${task.issueKey} ---\n")
        // The status first, pinned at the top: the message that opened the channel comes after it.
        taskChannelStatusService?.opened(task, opened)
        return opened to true
    }

    /** Invites the people of [emails] into [channel]; answers the emails Slack knows nobody by. */
    fun invite(
        channel: TaskSlackChannel,
        emails: Collection<String>,
    ): List<String> {
        val missing = mutableListOf<String>()
        for (email in emails.distinctBy { it.lowercase() }) {
            val user = slack.userIdByEmail(email)
            if (user == null) {
                missing += email
                continue
            }
            try {
                slack.invite(channel.channelId, listOf(user))
            } catch (e: SlackRefusal) {
                logger.warn { "Slack: could not invite $email into #${channel.channelName}: ${e.message}" }
                missing += email
            }
        }
        return missing
    }

    /** Archives [task]'s open channel, if it has one. Never throws: a channel left open is a line in the log. */
    fun archive(task: DeliveryTask) {
        val taskId = task.id ?: return
        val channel = channels.findFirstByTaskIdAndArchivedAtIsNull(taskId) ?: return
        // Its last word: the status says the task is done before the channel is archived.
        taskChannelStatusService?.refresh(task, channel)
        try {
            slack.archive(channel.channelId)
            channel.archivedAt = Instant.now()
            channels.save(channel)
            taskLog.append(taskId, "\n--- Slack: archived #${channel.channelName} — ${task.issueKey} is done ---\n")
        } catch (e: Exception) {
            logger.warn { "Slack: could not archive #${channel.channelName} of ${task.issueKey}: ${e.message}" }
            taskLog.append(taskId, "\n--- Slack: could not archive #${channel.channelName}: ${e.message} ---\n")
        }
    }

    /** A channel named [base], or [base]-2, -3… while Slack says a name is taken. */
    private fun open(
        base: String,
        private: Boolean,
    ): Pair<String, String> {
        for (attempt in 1..MAX_NAME_TRIES) {
            val name = if (attempt == 1) base else "$base-$attempt"
            try {
                return slack.createChannel(name, private)
            } catch (e: SlackRefusal) {
                if (e.error != "name_taken") throw e
            }
        }
        throw SlackRefusal("conversations.create", "name_taken", null)
    }

    companion object {
        private const val MAX_NAME_TRIES = 20

        /** Slack's channel names: lower case letters, digits, `-` and `_`, 80 at most — a few left for `-20`. */
        fun baseName(issueKey: String): String =
            issueKey
                .lowercase()
                .replace(Regex("[^a-z0-9_-]+"), "-")
                .trim('-')
                .take(76)
                .ifEmpty { "task" }
    }
}
