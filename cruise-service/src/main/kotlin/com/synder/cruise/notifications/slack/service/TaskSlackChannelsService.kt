package com.synder.cruise.notifications.slack.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.slack.SlackRefusal
import com.synder.cruise.notifications.slack.domain.TaskSlackChannel
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import java.time.Instant
import mu.KotlinLogging
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * A task's private Slack channel: opened the first time a message has to go there, named after the task's key (`acme-142`,
 * `acme-142-2` when that is taken), with the people a message names invited as it is sent; archived when the task is done. One
 * open channel per task — the database says so — and an archived one is never reopened: a later message opens a new one.
 */
@Service
class TaskSlackChannelsService(
    private val channels: TaskSlackChannelRepository,
    private val slack: SlackClient,
    private val taskLog: TaskLog,
) {
    /** [task]'s open channel, and whether it was opened just now. Throws [SlackRefusal] when Slack will not open one. */
    fun channelFor(task: DeliveryTask): Pair<TaskSlackChannel, Boolean> {
        val taskId = task.id!!
        channels.findFirstByTaskIdAndArchivedAtIsNull(taskId)?.let { return it to false }
        val (id, name) = open(baseName(task.issueKey))
        return try {
            val opened = channels.saveAndFlush(TaskSlackChannel(taskId = taskId, channelId = id, channelName = name))
            taskLog.append(taskId, "\n--- Slack: opened the private channel #$name for ${task.issueKey} ---\n")
            opened to true
        } catch (e: DataIntegrityViolationException) {
            // Another message opened one at the same moment: that one is the task's, this one goes.
            runCatching { slack.archive(id) }
            (channels.findFirstByTaskIdAndArchivedAtIsNull(taskId) ?: throw e) to false
        }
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

    /** A private channel named [base], or [base]-2, -3… while Slack says a name is taken. */
    private fun open(base: String): Pair<String, String> {
        for (attempt in 1..MAX_NAME_TRIES) {
            val name = if (attempt == 1) base else "$base-$attempt"
            try {
                return slack.createPrivateChannel(name)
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
