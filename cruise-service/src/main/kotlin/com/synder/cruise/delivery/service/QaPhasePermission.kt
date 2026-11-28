package com.synder.cruise.delivery.service

import com.synder.cruise.security.domain.Roles
import org.springframework.security.core.context.SecurityContextHolder

/**
 * Who may act on a task's QA phase — starting it, and approving it (which closes the task and tells Jira the
 * work is done). One rule for both: the two are the same decision about the same phase.
 *
 * QA owns it. A developer gets in only for an issue labelled for dev testing — the team's way of saying "test
 * this one yourself" without handing out the QA role. One function, so the card's button state and the
 * service's refusal can never disagree; a second copy in the UI would drift and offer what the backend
 * rejects.
 */
object QaPhasePermission {
    /**
     * Whether the issue carries the configured dev-testing label — the team's way of saying "a developer
     * tests this one". One owner for the comparison: [allowed] answers who may drive a QA phase, and
     * [com.synder.cruise.delivery.service.DeliveryPhasesResolver] answers whether the task gets QA
     * phases at all. Two copies of this would let those two disagree about the same issue. No label
     * configured means the label is not in use, so nothing carries it.
     */
    fun devTested(
        labels: List<String>,
        devTestingLabel: String?,
    ): Boolean {
        val wanted = devTestingLabel?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return labels.any { it.trim().equals(wanted, ignoreCase = true) }
    }

    fun allowed(
        roles: Set<String>,
        labels: List<String>,
        devTestingLabel: String?,
    ): Boolean {
        if (Roles.QA in roles || Roles.MANAGER in roles) return true
        return devTested(labels, devTestingLabel)
    }

    /**
     * The roles of whoever is making this request. Spring stores them as authorities with a `ROLE_` prefix; an
     * unauthenticated thread (scheduler, session callback) has none, and holds no role either.
     */
    fun currentRoles(): Set<String> =
        SecurityContextHolder
            .getContext()
            .authentication
            ?.authorities
            ?.mapNotNull { it.authority?.removePrefix("ROLE_") }
            ?.toSet()
            ?: emptySet()

    /** Why [action] was refused, in the words of what to do about it. */
    fun refusal(
        devTestingLabel: String?,
        action: String = "Starting QA",
    ): String {
        val wanted = devTestingLabel?.trim()?.takeIf { it.isNotEmpty() }
        return if (wanted == null) {
            "$action is for the QA role. Ask QA, or have a manager configure the dev-testing Jira label."
        } else {
            "$action is for the QA role. Ask QA, or add the '$wanted' label to the Jira issue to do it yourself."
        }
    }
}
