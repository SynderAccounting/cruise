package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.snapshot.TaskPromptsChanged
import com.synder.cruise.delivery.snapshot.domain.SnapshotReason
import com.synder.cruise.notifications.EventType
import com.synder.cruise.notifications.NotificationEvent
import com.synder.cruise.notifications.service.NotifierService
import mu.KotlinLogging
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

private val logger = KotlinLogging.logger {}

/**
 * Tells a task's owner that the prompt text its next session starts from has changed (second security review, 3A).
 *
 * The project's prompt editors may change a task's prompts — its own text, its project's taken back or applied to it — and the
 * session then runs that text with a shell, under the owner's GitHub token. So the change is a line in the task's log, which
 * everybody on the task reads, and a message to the owner ([EventType.PROMPT_CHANGED] — at least a Slack message, whatever the
 * project's notifications say) unless they made it themselves. The owner reads the text on the task's Settings tab.
 */
@Component
class TaskPromptChangeNotices(
    private val tasks: DeliveryTaskRepository,
    private val taskGitHubIdentityService: TaskGitHubIdentityService,
    private val taskLog: TaskLog,
    private val notifierService: NotifierService,
) {
    @EventListener
    fun on(event: TaskPromptsChanged) {
        try {
            tell(event)
        } catch (e: Exception) {
            // Telling never undoes the change: it is written, and the Settings tab shows it.
            logger.warn { "Could not tell about the prompt change of task ${event.taskId} (v${event.version}): ${e.message}" }
        }
    }

    private fun tell(event: TaskPromptsChanged) {
        val task = tasks.findById(event.taskId).orElse(null) ?: return
        val prompts = event.keys.joinToString { key -> PromptKey.entries.firstOrNull { it.name == key }?.title ?: key }
        val what = sentence(event.reason, event.author ?: "The portal", prompts)
        taskLog.append(task, "\n--- PROMPT CHANGED: $what (the task's settings v${event.version}) ---\n")
        val owner = taskGitHubIdentityService.ownerOf(task) ?: return
        if (event.author?.trim().equals(owner.trim(), ignoreCase = true)) return
        notifierService.notify(NotificationEvent(EventType.PROMPT_CHANGED, task, mapOf("what" to what)))
    }

    /** What happened, as one sentence: [by] did it to the [prompts] prompt(s). */
    private fun sentence(
        reason: SnapshotReason,
        by: String,
        prompts: String,
    ): String =
        when (reason) {
            SnapshotReason.USE_PROJECT -> "$by gave this task its project's $prompts prompt"
            SnapshotReason.PROJECT_APPLIED -> "$by applied the project's $prompts prompt to this task"
            else -> "$by changed this task's $prompts prompt"
        }
}
