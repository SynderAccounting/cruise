package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.skills.service.NewTaskSkills
import java.util.UUID
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * Writes a change to a task as it is now, not as a copy loaded earlier remembered it.
 *
 * A `save()` of an earlier-loaded task is a merge: Hibernate writes every field of the stale copy over the row and
 * cascades into child collections, undoing whatever changed meanwhile (a status a person set, a pull request the
 * monitor read). [update] loads the task in a short transaction of its own and lets [change] work on that managed copy;
 * on commit only what changed is written (the task and its repo targets are `@DynamicUpdate`) and an added child is
 * inserted once, with its id set on the instance that was added.
 *
 * The task is read under its row lock ([DeliveryTaskRepository.findByIdForUpdate]), held until the transaction ends. Two
 * writers of one task take turns: the second waits until the first commits and then reads what the first wrote, so a
 * decision made on the task ("still RUNNING in this phase?") cannot be undone by a write that lands between its read and
 * its commit. The lock is PostgreSQL's `FOR NO KEY UPDATE`, which keeps out every other write of the task's row — a
 * session's log line included — but not a row that only refers to the task: a run, a snapshot or a repo target can still
 * be inserted meanwhile, from a transaction of its own too.
 *
 * For background code: do the slow work (git, GitHub, Jira) first, then apply the decision through [update], and never
 * save an entity loaded before the slow work. The change must be quick: every other writer of the task waits for it.
 *
 * A [TransactionTemplate] rather than `@Transactional`, so a call from inside the same bean is a transaction too. Called
 * inside an open transaction it joins it, and the lock is then held until that transaction ends: a second one on the same
 * row would wait on the outer one's lock while the outer one waits on it.
 *
 * A new task is stored through [create]; `DeliveryTaskSaveGuardTest` holds the rest of the application to that.
 */
@Component
class DeliveryTaskWriter(
    private val repository: DeliveryTaskRepository,
    transactionManager: PlatformTransactionManager,
    /** The phases a new task runs with its project's skills ([NewTaskSkills]); none in a test that gives it none. */
    private val newTaskSkills: NewTaskSkills? = null,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /**
     * Runs [change] on task [id] as loaded now, under its row lock, and returns its result; null, with nothing run, when the
     * task is gone.
     */
    fun <T> update(
        id: UUID,
        change: (DeliveryTask) -> T,
    ): T? = transaction.execute { repository.findByIdForUpdate(id)?.let(change) }

    /**
     * Stores a new [task] and returns it stored; what needs its id (repo targets) is added by [complete] in the same transaction.
     * A task made with no phase's skills chosen gets its project's choice for new tasks ([NewTaskSkills]).
     */
    fun create(
        task: DeliveryTask,
        complete: (DeliveryTask) -> Unit = {},
    ): DeliveryTask =
        checkNotNull(
            transaction.execute {
                require(task.id == null) { "${task.issueKey} is stored already: a change to it goes through update" }
                if (task.skillPhases.isBlank()) {
                    newTaskSkills?.let { skills -> task.skillPhases = skills.phasesFor(task.phasesList()).joinToString(",") { it.name } }
                }
                repository.save(task).also(complete)
            },
        )
}
