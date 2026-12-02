package com.synder.cruise.delivery.external.service

import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles

/** Which phases an agent may serve, and which of them a person may register one for ([AgentRegistryService]). */
object AgentPhaseReach {
    val ALLOWED_PHASES =
        setOf("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW", "PREPARATION", "TESTING", "TEST_RESULT")

    /** The QA agent family's phases: an organization without QA registers none. */
    val QA_PHASES = setOf("PREPARATION", "TESTING", "TEST_RESULT")

    /**
     * Which phases a role may register an agent to serve — the registry's half of "a developer runs
     * the code and the thinking that precedes it, a tester runs testing". A manager is not in the map:
     * they get [ALLOWED_PHASES] whole, because they are the ones preparing every new family.
     *
     * A person holding several roles gets the union, so granting a role never takes anything away.
     * Somebody with none of these roles gets an empty set and cannot create an agent at all —
     * which is what a plain USER is.
     */
    private val PHASES_BY_ROLE =
        mapOf(
            // The analysis phases are a developer's too: they read the same code the implementation
            // changes, and the machine that does them is registered by the person who runs it.
            Roles.DEVELOPER to setOf("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW"),
            // A lead is a developer with more trust, never with less; a project manager has everything a lead has.
            Roles.LEAD to setOf("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW"),
            Roles.PROJECT_MANAGER to setOf("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW"),
            Roles.QA to setOf("PREPARATION", "TESTING", "TEST_RESULT"),
        )

    /** Every phase the caller's roles put together allow, a manager all of them; no QA phase where the organization has no QA ([hasQa]). */
    fun ofCaller(hasQa: Boolean): Set<String> {
        val byRole =
            if (Caller.isManager()) {
                ALLOWED_PHASES
            } else {
                PHASES_BY_ROLE
                    .filterKeys { Caller.hasRole(it) }
                    .values
                    .flatten()
                    .toSet()
            }
        // Without QA the New agent dialog offers no QA phase: the registration would be refused.
        return if (hasQa) byRole else byRole - QA_PHASES
    }
}
