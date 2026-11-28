package com.synder.cruise.security

import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtAuthenticationFilter
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.context.ActiveProfiles

/**
 * An agent's token lets a machine in on the agent API, but the machine works for its owner: whoever registered it, or
 * whomever an admin made answer for it. The token outlives what becomes of that person, so an agent is let in only while
 * its owner is still someone the portal lets in. The real filter chain runs here in-process against the real database,
 * as in [SessionAuthenticationIntegrationTest].
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AgentTokenAuthenticationIntegrationTest {
    @Autowired lateinit var securityFilterChain: FilterChainProxy

    @Autowired lateinit var userRepository: UserRepository

    @Autowired lateinit var roleRepository: RoleRepository

    @Autowired lateinit var agentRepository: DeliveryAgentRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    private val owner = "agent-owner-test@acme.example"
    private val agentName = "agent-owner-test-bot"
    private val token = AgentRegistryService.generateToken()

    @AfterEach
    fun cleanUp() {
        TenantContext.run(TestTenancy.SEED) { agentRepository.findByName(agentName)?.let(agentRepository::delete) }
        userRepository.findByEmail(owner)?.let(userRepository::delete)
    }

    private data class Outcome(
        val status: Int,
        val authenticatedAs: String?,
    )

    /** The agent's poll for work, through the security filter chain: with the agent's token, and the browser's [session] if given. */
    private fun poll(session: MockHttpSession? = null): Outcome = get("/api/agent/implement/available", session, "Bearer $token")

    /** A GET of [path], with [session] and [authorization] when given. */
    private fun request(
        path: String,
        session: MockHttpSession?,
        authorization: String?,
    ): MockHttpServletRequest =
        MockHttpServletRequest("GET", path).apply {
            session?.let(::setSession)
            authorization?.let { addHeader("Authorization", it) }
        }

    private fun get(
        path: String,
        session: MockHttpSession?,
        authorization: String?,
    ): Outcome = run(request(path, session, authorization))

    /** [request] through the security filter chain, to an endpoint that records who it was reached as. */
    private fun run(request: MockHttpServletRequest): Outcome {
        val response = MockHttpServletResponse()
        var authenticatedAs: String? = null
        val endpoint =
            object : HttpServlet() {
                override fun service(
                    req: HttpServletRequest,
                    res: HttpServletResponse,
                ) {
                    authenticatedAs = SecurityContextHolder.getContext().authentication?.name
                    res.status = 200
                }
            }
        securityFilterChain.doFilter(request, response, MockFilterChain(endpoint))
        return Outcome(response.status, authenticatedAs)
    }

    /** The agent, in the seed project. */
    private fun agent(ownerEmail: String = owner) {
        TenantContext.run(TestTenancy.SEED) {
            agentRepository.save(
                DeliveryAgent(name = agentName, ownerEmail = ownerEmail, phases = "IMPLEMENT", tokenHash = AgentRegistryService.sha256(token)),
            )
        }
    }

    /** The owner: a developer of the seed project, which the agent works in — an agent works only while its owner reaches it. */
    private fun ownerUser(): User {
        val role = requireNotNull(roleRepository.findByName(Roles.DEVELOPER))
        val user = userRepository.save(User(email = owner, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(role)))
        TenancyMembers(members, projectMembers, roleRepository).join(
            user,
            SeedTenancy.ORG_ID,
            projects =
                mapOf(SeedTenancy.PROJECT_ID to setOf(Roles.DEVELOPER)),
        )
        return user
    }

    @Test
    fun `an agent stops working the moment its owner is disabled`() {
        val user = ownerUser()
        agent()
        assertThat(poll()).isEqualTo(Outcome(200, agentName))

        user.enabled = false
        userRepository.save(user)

        assertThat(poll().status).isEqualTo(401)
    }

    @Test
    fun `an agent whose owner is nobody the portal knows is let in nowhere`() {
        agent()

        assertThat(poll().status).isEqualTo(401)
    }

    /** As wherever the portal compares an agent's owner, an email's case is not its identity. */
    @Test
    fun `an owner written in another case is still the owner`() {
        ownerUser()
        agent(ownerEmail = "Agent-Owner-Test@Acme.example")

        assertThat(poll()).isEqualTo(Outcome(200, agentName))
    }

    /**
     * A person who runs an agent may call the agent API from a browser that holds their Google sign-in. Setting the agent
     * on the context loaded from that session wrote the agent into it: from then on the browser's cookie alone was the
     * agent, on the agent API and everywhere else. The agent's authentication is the request's alone.
     */
    @Test
    fun `an agent's token authenticates its request without the agent landing in the browser's session`() {
        ownerUser()
        agent()
        // As the portal's handler leaves the session of a Google sign-in it took: at the account's credentials version.
        val browser = sessionAfterGoogleSignIn(owner, credentialsVersion = userRepository.credentialsVersionOf(owner))
        val signIn = contextIn(browser)?.authentication

        assertThat(poll(browser)).isEqualTo(Outcome(200, agentName))

        assertThat(contextIn(browser)?.authentication).isSameAs(signIn)
        assertThat(get("/api/agent/implement/available", browser, authorization = null).status)
            .describedAs("the cookie alone is the owner, who is no agent")
            .isEqualTo(403)
        // The owner is in no organization: their own profile is an API path they reach (NobodyGateIntegrationTest).
        assertThat(get("/api/users/me/profile", browser, authorization = null)).isEqualTo(Outcome(200, owner))
    }

    /**
     * An agent polls every few seconds and keeps no cookie. Its authentication saved into a session of its own — which is
     * what the chain does with one it finds no saved context for — would leave one more session in memory every poll.
     */
    @Test
    fun `an agent's poll starts no session`() {
        ownerUser()
        agent()
        val request = request("/api/agent/implement/available", session = null, authorization = "Bearer $token")

        assertThat(run(request)).isEqualTo(Outcome(200, agentName))

        assertThat(request.getSession(false)).isNull()
    }

    /**
     * The user's filter judges the context loaded from the browser's session, and clears one that holds anything but a
     * sign-in: an agent's authentication set before it ran would be cleared with it. So the agent's token is judged last.
     */
    @Test
    fun `the agent's token is judged after the user's, so that nothing clears the agent it authenticated`() {
        val filters = securityFilterChain.filterChains.single().filters
        val user = filters.indexOfFirst { it is JwtAuthenticationFilter }
        val agent = filters.indexOfFirst { it is AgentTokenAuthenticationFilter }

        assertThat(user).isNotNegative()
        assertThat(agent).isGreaterThan(user)
    }
}
