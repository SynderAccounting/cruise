package com.synder.cruise.integration

import com.synder.cruise.tenancy.TenantContext
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import org.springframework.stereotype.Component

/**
 * The integrations' circuit breakers, one per organization.
 *
 * A breaker counts the calls that fail it — a Jira or a GitHub that does not answer — and once too many of the latest do,
 * it opens and refuses the calls after them for a while (`CallNotPermittedException`).
 * One breaker shared by every organization let one organization's dead Jira refuse every other organization's calls to
 * theirs. Each organization has breakers of its own: `{integration}@{organization id}`, set up as the integration's own
 * breaker is in application.yml (`resilience4j.circuitbreaker.instances`), made on the organization's first call. Work
 * that runs for no organization — the platform's own, or nobody's — uses the integration's own breaker.
 *
 * The organization is the tenant of the thread making the call ([TenantContext]): every call an organization's work makes
 * to its own Jira or GitHub runs as one of its projects.
 */
@Component
class OrganizationCircuitBreakers(
    private val registry: CircuitBreakerRegistry,
) {
    /** Runs [call] through the current organization's breaker of [integration], which refuses it while open. */
    fun <T> call(
        integration: String,
        call: () -> T,
    ): T = breakerOf(integration).executeSupplier { call() }

    /** The breaker of [integration] for the organization the work on this thread belongs to. */
    fun breakerOf(integration: String): CircuitBreaker {
        val orgId = TenantContext.get()?.takeUnless { it.isPlatform }?.orgId ?: return registry.circuitBreaker(integration)
        return registry.circuitBreaker("$integration@$orgId") { registry.circuitBreaker(integration).circuitBreakerConfig }
    }

    companion object {
        /** GitHub's breaker, as application.yml names it. */
        const val GITHUB = "github"

        /** Jira's breaker, as application.yml names it. */
        const val JIRA = "jira"

        /** Breakers of their own, on Resilience4j's defaults: for a client a test builds by hand. */
        fun ofDefaults(): OrganizationCircuitBreakers = OrganizationCircuitBreakers(CircuitBreakerRegistry.ofDefaults())
    }
}
