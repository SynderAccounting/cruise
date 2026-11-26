package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.security.domain.Roles

/**
 * Who may act in the Delivery area — a task's every button, making tasks, the list's own actions, a chat. One rule for the
 * server's refusals ([TaskActionGuard]) and the pages' inert buttons, which read its answer off the task
 * (`DeliveryTaskResponse.actionRefusal`) and the project (`DeliveryConfigResponse.actionRefusal`): a copy in the UI would
 * drift and offer what the server refuses.
 *
 * The organization's manager and anybody holding a role of [ACTING] act on every task. A [Roles.PRODUCT_OWNER] holding none
 * of them takes a task as far as Review: every action before it, none from it on. Somebody with no project role only looks.
 * Close as done answers to its own matrix ([CloseByRole]); who runs a task's phases and its own settings to [TaskOwnership] —
 * those ask about the project alone.
 */
object TaskActionPermission {
    /** The roles that act on any task in any phase. */
    val ACTING = setOf(Roles.MANAGER, Roles.PROJECT_MANAGER, Roles.LEAD, Roles.DEVELOPER, Roles.QA)

    /** Somebody with access to the project and no role in it. */
    const val VIEW_ONLY = "View only: ask the project's Lead or Project Manager for a role"

    /** A Product Owner, holding no other role, on a task in Review or past it. */
    const val BEFORE_REVIEW_ONLY = "A Product Owner acts on a task only before Review: from Review on, ask a Developer or the project's Lead"

    /**
     * Why somebody holding [roles] may not act on a task in [phase] — with no task, in the project at all; null when they may.
     */
    fun refusal(
        roles: Set<String>,
        phase: DeliveryPhase?,
    ): String? {
        if (roles.any { it in ACTING }) return null
        if (Roles.PRODUCT_OWNER !in roles) return VIEW_ONLY
        return if (phase != null && phase >= DeliveryPhase.REVIEW) BEFORE_REVIEW_ONLY else null
    }

    /** [refusal] for whoever makes this request. */
    fun callerRefusal(phase: DeliveryPhase?): String? = refusal(QaPhasePermission.currentRoles(), phase)
}
