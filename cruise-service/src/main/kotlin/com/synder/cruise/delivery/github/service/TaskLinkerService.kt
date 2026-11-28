package com.synder.cruise.delivery.github.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.TaskLink
import com.synder.cruise.delivery.github.TrackerRefs
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.TaskLinkRejectionRepository
import com.synder.cruise.delivery.repository.TaskLinkRepository
import org.springframework.stereotype.Service

/**
 * One piece of work, one task. Before an intake makes a task of a tracker item, [decide] reads the
 * item's strong references ([TrackerRefs]) and finds the project's tasks they name: a Jira key names the Jira task of that
 * key or the task it is a further link of; a GitHub issue names the task it is linked to. A task a person said is
 * different work (a rejection of this item) and a finished task do not count — a new issue about finished work is new
 * work. None left: the intake makes the task. One: it links the item to that task instead. More: it does neither and
 * says so.
 */
@Service
class TaskLinkerService(
    private val tasks: DeliveryTaskRepository,
    private val links: TaskLinkRepository,
    private val rejections: TaskLinkRejectionRepository,
) {
    sealed interface Decision {
        /** Nothing else is this work: make the task. */
        data object New : Decision

        /** [task] is this work: link the item to it. */
        data class Link(
            val task: DeliveryTask,
        ) : Decision

        /** Several tasks claim it: a person decides. */
        data class Many(
            val tasks: List<DeliveryTask>,
        ) : Decision
    }

    /** What to do with item [externalId] of [provider], which references [refs] — among the tasks [among] lets count. */
    fun decide(
        provider: LinkProvider,
        externalId: String,
        refs: TrackerRefs,
        among: (DeliveryTask) -> Boolean = { true },
    ): Decision {
        val named =
            refs.jira.mapNotNull { key -> tasks.findByIssueKey(key)?.takeIf { it.inJira } ?: linkedTask(LinkProvider.JIRA, key) } +
                refs.github.mapNotNull { ref -> linkedTask(LinkProvider.GITHUB, ref.toString()) }
        val candidates =
            named
                .distinctBy { it.id }
                .filter { it.phase != DeliveryPhase.DONE && among(it) }
                .filterNot { rejections.existsByTaskIdAndProviderAndExternalId(it.id!!, provider, externalId) }
        return when (candidates.size) {
            0 -> Decision.New
            1 -> Decision.Link(candidates.single())
            else -> Decision.Many(candidates)
        }
    }

    /** The task [externalId] of [provider] is linked to, if any — primary or further. */
    fun linkedTask(
        provider: LinkProvider,
        externalId: String,
    ): DeliveryTask? = links.findByProviderAndExternalId(provider, externalId)?.let { tasks.findById(it.taskId).orElse(null) }

    /**
     * Links item [externalId] of [provider] to [task] — its primary item for a task made from it, a further one otherwise.
     * An item is one task's: a second link of it is refused by the table (uq_task_links_item).
     */
    fun link(
        task: DeliveryTask,
        provider: LinkProvider,
        externalId: String,
        url: String?,
        linkedBy: String,
        primary: Boolean = false,
    ): TaskLink =
        links.save(TaskLink(taskId = task.id!!, provider = provider, externalId = externalId, url = url, primary = primary, linkedBy = linkedBy))
}
