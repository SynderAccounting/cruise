package com.synder.cruise.skills.service

import com.synder.cruise.delivery.engine.ClaudeCredentials
import com.synder.cruise.delivery.process.AgentRuns
import com.synder.cruise.skills.dto.ClaudeReadinessResponse
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * Whether an organization's skills can reach a session on this server: Claude is ready when the organization runs its
 * sessions here (`organizations.local_sessions`) and a Claude credential is set for it, or for one of its live projects at
 * least ([ClaudeCredentials.missing]). Until it is, nothing new is read or installed into its library ([require]); what is
 * installed stays, and is updated, checked and removed as ever. Read fresh at every ask.
 *
 * And whether its sessions run in the session sandbox on this server ([sandboxOn]) — the switch the sandbox itself reads
 * ([AgentRuns.sandboxed]): without it a session reads every collection's files, whatever projects a collection is for.
 */
@Component
class ClaudeReadiness(
    private val organizations: OrganizationRepository,
    private val projects: ProjectRepository,
    private val credentials: ClaudeCredentials,
    private val runs: AgentRuns,
) {
    /** Whether Claude is ready for [orgId]'s sessions, and why not. */
    fun of(orgId: UUID): ClaudeReadinessResponse {
        val organization = organizations.findById(orgId).orElse(null)
        if (organization == null || !organization.localSessions) return ClaudeReadinessResponse(ready = false, problem = NO_SESSIONS)
        val tenants =
            sequenceOf(Tenant(orgId, null)) +
                projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId).asSequence().map { Tenant(it.orgId, it.id, it.storageKey) }
        if (tenants.any { credentials.missing(it) == null }) return ClaudeReadinessResponse(ready = true, problem = null)
        return ClaudeReadinessResponse(ready = false, problem = NO_CREDENTIAL)
    }

    /** Refuses [SkillRefusal.claudeNotSetUp], saying why, while Claude is not ready for [orgId]'s sessions. */
    fun require(orgId: UUID) {
        of(orgId).problem?.let { throw SkillRefusal.claudeNotSetUp(it) }
    }

    /** Whether agent sessions run in the session sandbox on this server now. */
    fun sandboxOn(): Boolean = runs.sandboxed()

    companion object {
        const val NO_SESSIONS =
            "The organization runs no sessions on this server, so no skill installed here would reach one: a platform admin turns its " +
                "local sessions on"

        const val NO_CREDENTIAL =
            "No Claude credential is set for the organization or any of its projects, so no session could use a skill: set one in " +
                "Organization settings → AI Engine API"
    }
}
