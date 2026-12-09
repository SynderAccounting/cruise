package com.synder.cruise.notifications.slack.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.TaskLog
import com.synder.cruise.delivery.status.TaskStatusReader
import com.synder.cruise.integration.slack.SlackClient
import com.synder.cruise.integration.slack.SlackRefusal
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.NotificationSettings
import com.synder.cruise.notifications.service.NotifierService
import com.synder.cruise.notifications.slack.domain.TaskSlackChannel
import com.synder.cruise.notifications.slack.repository.TaskSlackChannelRepository
import com.synder.cruise.notifications.slack.status.SlackStatusMessage
import java.security.MessageDigest
import java.time.Instant
import mu.KotlinLogging
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * The task's status in its Slack channel ([SlackStatusMessage]): posted first when the channel opens and pinned there, then
 * edited whenever what it says changes — the job brings every open channel up to date each minute — and, deleted, posted and
 * pinned again at its next change. A channel a person archived in Slack is left alone from then on. Opening the channel also tells the task's issue where it is ([EventType.TASK_CHANNEL_OPENED]).
 * Nothing here throws: a status Slack would not take is a line in the log, and the message that opened the channel goes on.
 */
@Service
class TaskChannelStatusService(
    private val channels: TaskSlackChannelRepository,
    private val tasks: DeliveryTaskRepository,
    private val reader: TaskStatusReader,
    private val slack: SlackClient,
    private val settings: NotificationSettings,
    private val mapper: ObjectMapper,
    private val taskLog: TaskLog,
    // Lazy: the notifier's channels open the task channels this status lives in.
    @Lazy private val notifierService: NotifierService,
) {
    /** [channel] was opened for [task] just now: its status first, pinned; then the issue is told where the channel is. */
    fun opened(
        task: DeliveryTask,
        channel: TaskSlackChannel,
    ) {
        refresh(task, channel)
        val link = channel.statusTs?.let { slack.permalink(channel.channelId, it) }.orEmpty()
        runCatching {
            notifierService.notify(
                NotificationEvent(EventType.TASK_CHANNEL_OPENED, task, mapOf("channel" to "#${channel.channelName}", "channelUrl" to link)),
            )
        }.onFailure { logger.warn { "${task.issueKey}: the issue could not be told of #${channel.channelName}: ${it.message}" } }
    }

    /** [task]'s status in [channel] brought up to date: edited when it changed, posted and pinned when there is none. */
    fun refresh(
        task: DeliveryTask,
        channel: TaskSlackChannel,
    ) {
        try {
            val status = reader.of(task)
            val blocks = SlackStatusMessage.blocks(status, pinned = true, mapper = mapper, words = settings.config().slackChannel.statusWords)
            val digest = digestOf(blocks)
            if (channel.statusTs != null && digest == channel.statusDigest) return
            val text = SlackStatusMessage.summary(status)
            if (!edited(channel, text, blocks)) post(task, channel, text, blocks)
            channel.statusDigest = digest
            channels.save(channel)
        } catch (e: SlackRefusal) {
            if (e.error in
                CHANNEL_GONE
            ) {
                closed(task, channel, e)
            } else {
                logger.warn { "${task.issueKey}: the status in #${channel.channelName} was refused: ${e.message}" }
            }
        } catch (e: Exception) {
            logger.warn { "${task.issueKey}: the status in #${channel.channelName} could not be brought up to date: ${e.message}" }
        }
    }

    /**
     * [channel] archived in Slack by a person, or gone: it is Cruise's no more — kept as archived, so its status is not tried
     * every minute again, and a later message opens a new channel.
     */
    private fun closed(
        task: DeliveryTask,
        channel: TaskSlackChannel,
        refusal: SlackRefusal,
    ) {
        channel.archivedAt = Instant.now()
        channels.save(channel)
        taskLog.append(
            task.id!!,
            "\n--- Slack: #${channel.channelName} is archived or gone (${refusal.error}): Cruise no longer keeps its status ---\n",
        )
    }

    /** Every open channel of the open project brought up to date: the job's minute. */
    fun refreshOpenChannels() {
        // The channels first: most projects have none, and that is one query; the token is read only for a project that has.
        val open = channels.findByArchivedAtIsNull()
        if (open.isEmpty() || !slack.isConfigured()) return
        val byId = tasks.findAllById(open.map { it.taskId }.toSet()).associateBy { it.id }
        open.forEach { channel -> byId[channel.taskId]?.let { refresh(it, channel) } }
    }

    /** [task]'s status posted in [channelId] — in the thread of message [ts], when given: what somebody who asked for it gets. */
    fun reply(
        task: DeliveryTask,
        channelId: String,
        ts: String?,
    ) {
        val status = reader.of(task)
        slack.sendMessage(
            channelId,
            SlackStatusMessage.summary(status),
            threadTs = ts,
            blocks = SlackStatusMessage.blocks(status, pinned = false, mapper = mapper),
        )
    }

    /** Whether [channel]'s status was there to edit, and is edited; false when it never was or is gone. */
    private fun edited(
        channel: TaskSlackChannel,
        text: String,
        blocks: String,
    ): Boolean {
        val ts = channel.statusTs ?: return false
        return try {
            slack.updateMessage(channel.channelId, ts, text, blocks)
            true
        } catch (e: SlackRefusal) {
            if (e.error !in GONE) throw e
            false
        }
    }

    private fun post(
        task: DeliveryTask,
        channel: TaskSlackChannel,
        text: String,
        blocks: String,
    ) {
        val ts = slack.sendMessage(channel.channelId, text, blocks = blocks)
        channel.statusTs = ts
        try {
            slack.pin(channel.channelId, ts)
        } catch (e: SlackRefusal) {
            taskLog.append(task.id!!, "\n--- Slack: the status in #${channel.channelName} could not be pinned: ${e.message} ---\n")
        }
    }

    private fun digestOf(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        /** Slack's words for a message that is not there to edit any more. */
        val GONE = setOf("message_not_found", "cant_update_message")

        /** Slack's words for a channel that is not there to write in any more: archived by a person, or deleted. */
        val CHANNEL_GONE = setOf("is_archived", "channel_not_found")
    }
}
