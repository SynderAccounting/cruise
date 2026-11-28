package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import org.springframework.security.access.AccessDeniedException

/**
 * Who may decide for a task what runs it — who runs a phase, the settings it keeps: a manager of the organization, a project
 * manager of the task's project — the request's roles are its project's — or the task's owner. It puts the task's work on
 * somebody's machine, under somebody's account, on some engine, which is not a choice to make on another person's task.
 * Who runs a phase is also the project's Lead's call ([mayChooseExecutors]): the Lead answers for how the project's work
 * runs. The task's own settings and its hand-over stay with the three above.
 *
 * Ownership is [DeliveryTask.operatorEmail] (whoever drives the task) falling back to the Jira assignee, the same pair the
 * agent work order calls the owner.
 */
object TaskOwnership {
    /** Whether the caller may decide for [task] ([TaskOwnership]). */
    fun mayDecide(task: DeliveryTask): Boolean = mayDecide(task, ownerOf(task))

    /**
     * Whether the caller may decide for a task whose owner is [owner] — the person its GitHub work runs as now
     * ([TaskGitHubIdentityService.ownerOf]): a manager, the project's manager, or that owner. What hands the task over and who reads
     * the prompts its sessions run ask it with that owner, so the person told and the person allowed are one.
     */
    fun mayDecide(
        @Suppress("UNUSED_PARAMETER") task: DeliveryTask,
        owner: String?,
    ): Boolean {
        if (Caller.isManager() || Caller.hasRole(Roles.PROJECT_MANAGER)) return true
        val me = Caller.email() ?: return false
        return owner != null && owner.trim().equals(me.trim(), ignoreCase = true)
    }

    /** Whether the caller may choose who runs [task]'s phases: whoever may decide for it ([mayDecide]), or the project's Lead. */
    fun mayChooseExecutors(task: DeliveryTask): Boolean = mayDecide(task) || Caller.hasRole(Roles.LEAD)

    /** Refuses — 403 — a caller who may not decide for [task] what [what] says, in a sentence naming the task's owner. */
    fun require(
        task: DeliveryTask,
        what: String,
    ) = refuseUnless(mayDecide(task), task, what, "a manager or the project's Project Manager")

    /** Refuses — 403 — a caller who may not choose who runs [task]'s phases ([mayChooseExecutors]). */
    fun requireMayChooseExecutors(task: DeliveryTask) =
        refuseUnless(mayChooseExecutors(task), task, "choose who runs a phase", "a manager, the project's Project Manager or its Lead")

    private fun refuseUnless(
        allowed: Boolean,
        task: DeliveryTask,
        what: String,
        others: String,
    ) {
        if (allowed) return
        if (Caller.email() == null) throw AccessDeniedException("Only a signed-in user can $what")
        throw AccessDeniedException("${task.issueKey} belongs to ${ownerOf(task) ?: "nobody yet"} — only its owner, $others can $what")
    }

    private fun ownerOf(task: DeliveryTask): String? = task.operatorEmail ?: task.assigneeEmail
}
