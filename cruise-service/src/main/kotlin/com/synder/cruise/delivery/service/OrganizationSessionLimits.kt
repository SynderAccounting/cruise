package com.synder.cruise.delivery.service

import java.util.UUID

/**
 * How many agent sessions an organization may hold at once on this server, of its own: `organizations.session_limit`.
 * Null is no limit of its own — the server's `delivery.max-concurrent-sessions` alone, and
 * no cap of its Chat turns either ([ChatSessionRunner]); a new organization
 * starts with 1 ([com.synder.cruise.tenancy.domain.Organization.NEW_SESSION_LIMIT]), and a platform admin
 * gives it more on the organization's admin page. A limit above the server's is held to the server's: [AgentSessionManager]
 * asks both.
 */
fun interface OrganizationSessionLimits {
    /** Organization [orgId]'s own limit, 1 or more; null when it has none. */
    fun of(orgId: UUID): Int?

    companion object {
        /** No organization has a limit of its own: the server's alone. What the tests that build a manager by hand use. */
        val NONE = OrganizationSessionLimits { null }
    }
}
