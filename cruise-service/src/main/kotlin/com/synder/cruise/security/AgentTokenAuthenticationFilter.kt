package com.synder.cruise.security

import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.service.ProjectReach
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.time.Instant
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/**
 * Authenticates an external agent on `/api/agent/` by its bearer token, hashed (SHA-256) and looked up in the agent
 * registry; the plaintext is never stored, so the lookup is the constant-work compare. A match runs as the agent's name
 * with ROLE_AGENT (a machine principal with no role row), in the agent's own project.
 *
 * The token outlives whatever becomes of its owner, so the agent is let in only while the owner would be: an enabled user
 * who still reaches the agent's project. Disabling the person, removing them or taking the project away shuts out their
 * agents, even one a manager enables again. An agent whose project is archived or whose organization is not active is let
 * in nowhere.
 *
 * A database outage ([isInfrastructureFailure]) is answered 503 and goes no further; any other failure fails the call.
 * The agent is the request's alone ([RequestAuthentication]), never written into a browser session the caller also
 * carries. Runs after the JWT filter, which clears a session context holding anything but a sign-in.
 */
@Component
class AgentTokenAuthenticationFilter(
    private val agentRepository: DeliveryAgentRepository,
    private val userRepository: UserRepository,
    private val tenancy: Tenancy,
    private val reach: ProjectReach,
) : OncePerRequestFilter() {
    private val requests = RequestAuthentication()

    override fun shouldNotFilter(request: HttpServletRequest): Boolean = !request.requestURI.startsWith("/api/agent/")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val presented = request.getHeader("Authorization")?.removePrefix("Bearer ")?.trim()
        val found =
            try {
                presented?.takeIf { it.isNotBlank() }?.let(::agentFor)
            } catch (e: Exception) {
                if (!isInfrastructureFailure(e)) throw e
                logger.warn("Could not check the agent's token: the database is unavailable, so the API answers 503: ${e.message}", e)
                response.writeServiceUnavailable()
                return
            }
        if (found == null) {
            filterChain.doFilter(request, response)
            return
        }
        val (agent, tenant) = found
        requests.authenticate(
            UsernamePasswordAuthenticationToken.authenticated(agent.name, null, listOf(SimpleGrantedAuthority("ROLE_${Roles.AGENT}"))),
            request,
            response,
        )
        TenantContext.run(tenant) {
            stampLastSeen(agent)
            filterChain.doFilter(request, response)
        }
    }

    /** The agent [presented] belongs to and its project, looked up across all tenants: a token names no project until then. */
    private fun agentFor(presented: String): Pair<DeliveryAgent, Tenant>? {
        val agent =
            tenancy
                .asPlatform { agentRepository.findByTokenHashAndStatus(AgentRegistryService.sha256(presented), AgentStatus.ACTIVE) }
                ?.takeIf(::ownerMayComeIn)
                ?: return null
        val tenant = agent.projectId?.let(tenancy::tenantOf)
        if (tenant == null) {
            logger.debug("Token of agent ${agent.name} refused: its project is archived or its organization is not active")
            return null
        }
        if (!reach.reaches(agent.ownerEmail, requireNotNull(tenant.projectId))) {
            logger.debug("Token of agent ${agent.name} refused: its owner ${agent.ownerEmail} no longer reaches its project")
            return null
        }
        return agent to tenant
    }

    /**
     * Stamps `last_seen_at` alone, at most once a minute: writing back the agent as the lookup found it would undo what a
     * person changed since, such as disabling it or giving it a new token.
     */
    private fun stampLastSeen(agent: DeliveryAgent) {
        val now = Instant.now()
        val id = agent.id ?: return
        if (agent.lastSeenAt == null || agent.lastSeenAt!!.isBefore(now.minusSeconds(60))) {
            try {
                agentRepository.stampLastSeen(id, now)
            } catch (e: Exception) {
                logger.debug("last_seen stamp failed: ${e.message}")
            }
        }
    }

    /** Whether the owner is still an enabled user, matched ignoring case as every owner comparison is. */
    private fun ownerMayComeIn(agent: DeliveryAgent): Boolean {
        val mayComeIn = userRepository.existsByEmailIgnoreCaseAndEnabledTrue(agent.ownerEmail.trim())
        if (!mayComeIn) {
            logger.debug("Token of agent ${agent.name} refused: its owner ${agent.ownerEmail} is disabled or unknown")
        }
        return mayComeIn
    }
}
