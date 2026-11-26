package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryRepoTarget
import com.synder.cruise.delivery.domain.DeliveryTask
import kotlin.reflect.KMutableProperty1

/**
 * The fields of a task, and of each of its repo targets, that one piece of background work owns — and the way to carry
 * what that work changed over to a fresh copy of the task.
 *
 * The slow part of such work (a push, a Jira call) runs on the copy it loaded before it started, through helpers that
 * write into the entity they are handed — [TaskGitHubTroubleService], [TaskJiraStatusService], the lifecycle's per-repository
 * bookkeeping. Saving that copy afterwards wrote every field it held back over whatever the row held by then. Instead,
 * [capture] notes the owned fields before the work, and [Captured.applyChanges] writes onto the copy
 * [DeliveryTaskWriter.update] loads each owned field the work changed, and nothing else: a field the work left alone is
 * not written, so a change somebody else made to it meanwhile stands. Targets are matched by [targetKey] — the repository
 * name unless the work says otherwise; one the fresh copy no longer has is skipped.
 */
internal class OwnedFields(
    private val taskFields: List<KMutableProperty1<DeliveryTask, *>>,
    private val targetFields: List<KMutableProperty1<DeliveryRepoTarget, *>>,
    /**
     * What makes a target of the fresh copy the one the work was about. The repository name, unless what the work
     * writes about a repository is only true of something narrower — the review monitor's readings are about one pull
     * request, and mean nothing on a target whose pull request was replaced meanwhile.
     */
    private val targetKey: (DeliveryRepoTarget) -> Any? = { it.repo },
) {
    /** The owned fields of [task] as they are now, before the work. */
    fun capture(task: DeliveryTask): Captured =
        Captured(
            task = taskFields.map { it.get(task) },
            targets = task.repoTargets.associate { target -> targetKey(target) to targetFields.map { it.get(target) } },
        )

    inner class Captured internal constructor(
        private val task: List<Any?>,
        private val targets: Map<Any?, List<Any?>>,
    ) {
        /** Writes onto [fresh] every owned field that holds something else in [worked] than it did when captured. */
        fun applyChanges(
            worked: DeliveryTask,
            fresh: DeliveryTask,
        ) {
            copyChanged(taskFields, task, worked, fresh)
            for (target in worked.repoTargets) {
                val key = targetKey(target)
                val before = targets[key] ?: continue
                val freshTarget = fresh.repoTargets.find { targetKey(it) == key } ?: continue
                copyChanged(targetFields, before, target, freshTarget)
            }
        }

        /** Whether [worked] holds something else in any owned field than it did when captured: [applyChanges] would write. */
        fun anyChangeIn(worked: DeliveryTask): Boolean =
            changed(taskFields, task, worked) ||
                worked.repoTargets.any { target -> targets[targetKey(target)]?.let { changed(targetFields, it, target) } == true }
    }
}

private fun <E> changed(
    fields: List<KMutableProperty1<E, *>>,
    before: List<Any?>,
    from: E,
): Boolean = fields.withIndex().any { (i, field) -> field.get(from) != before[i] }

private fun <E> copyChanged(
    fields: List<KMutableProperty1<E, *>>,
    before: List<Any?>,
    from: E,
    to: E,
) {
    fields.forEachIndexed { i, field ->
        val now = field.get(from)
        @Suppress("UNCHECKED_CAST")
        if (now != before[i]) (field as KMutableProperty1<E, Any?>).set(to, now)
    }
}
