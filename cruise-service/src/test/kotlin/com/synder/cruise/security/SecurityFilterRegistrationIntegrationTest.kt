package com.synder.cruise.security

import com.synder.cruise.security.jwt.JwtAuthenticationFilter
import jakarta.servlet.Filter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.context.ActiveProfiles
import org.springframework.web.context.WebApplicationContext

/**
 * The two authentication filters — and Connect with Atlassian's return (ACME-1473) — are beans, and Spring Boot registers every filter bean as a servlet filter of its own
 * too: each would run on every request a second time, outside the security chain — a no-op only while both are
 * once-per-request filters, and a trap since the JWT filter sets the request's tenant. Their servlet registrations are
 * switched off, so they run where SecurityConfiguration puts them, in the security chain, and nowhere else. The running
 * server is the evidence: only a real one applies the registrations.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class SecurityFilterRegistrationIntegrationTest {
    @Autowired lateinit var context: WebApplicationContext

    @Autowired lateinit var securityFilterChain: FilterChainProxy

    @Autowired lateinit var jwtAuthenticationFilter: JwtAuthenticationFilter

    @Autowired lateinit var agentTokenAuthenticationFilter: AgentTokenAuthenticationFilter

    @Autowired lateinit var jiraConnectCallbackFilter: JiraConnectCallbackFilter

    @Test
    fun `the authentication filters run in the security chain only, never as servlet filters of their own`() {
        val filters = listOf<Filter>(jwtAuthenticationFilter, agentTokenAuthenticationFilter, jiraConnectCallbackFilter)
        val registrations = context.getBeansOfType(FilterRegistrationBean::class.java).values
        val servletFilters = requireNotNull(context.servletContext).filterRegistrations.values.map { it.className }

        for (filter in filters) {
            val name = filter.javaClass.simpleName
            assertThat(registrations.filter { it.filter === filter }.map { it.isEnabled }).describedAs(name).containsExactly(false)
            assertThat(servletFilters).describedAs(name).doesNotContain(filter.javaClass.name)
        }
        assertThat(securityFilterChain.filterChains.flatMap { it.filters }).containsAll(filters)
    }
}
