package com.synder.cruise.security

import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.jpa.BaseEntity
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.service.ProjectReach
import jakarta.servlet.FilterChain
import java.time.Instant
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.CannotGetJdbcConnectionException
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.context.SecurityContextImpl
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository
import org.springframework.transaction.CannotCreateTransactionException

private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

/** Mockito's `eq`, which returns null — what a Kotlin parameter that takes no null would be handed. */
private fun <T> eqTo(value: T): T = ArgumentMatchers.eq(value) ?: value

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentTokenAuthenticationFilterTest {
    @Mock lateinit var agentRepository: DeliveryAgentRepository

    @Mock lateinit var userRepository: UserRepository

    /** Owners who no longer reach their agent's project: removed from the organization, or the project taken away. */
    private val outsiders = mutableSetOf<String>()
    private val reach = ProjectReach { email, projectId -> email !in outsiders && projectId == SeedTenancy.PROJECT_ID }

    @AfterEach
    fun clearContext() = SecurityContextHolder.clearContext()

    /** An agent as the registry holds one: in the seed project, with its id (BaseEntity's is a val, so set by reflection). */
    private fun agent(name: String = "implement-bot-1") =
        DeliveryAgent(name = name, ownerEmail = "kate@acme.example", phases = "IMPLEMENT,REVIEW").apply {
            projectId = SeedTenancy.PROJECT_ID
            BaseEntity::class.java
                .getDeclaredField("id")
                .apply { isAccessible = true }
                .set(this, UUID.randomUUID())
        }

    /** Whether the agent's owner is still someone the portal lets in. */
    private fun ownerMayComeIn(mayComeIn: Boolean) {
        `when`(userRepository.existsByEmailIgnoreCaseAndEnabledTrue("kate@acme.example")).thenReturn(mayComeIn)
    }

    /** The agent was not let in, so it was not seen: nothing stamped, nothing saved. */
    private fun assertNotSeen() {
        verify(agentRepository, never()).stampLastSeen(anyOfType(UUID::class.java), anyOfType(Instant::class.java))
        verify(agentRepository, never()).save(anyOfType(DeliveryAgent::class.java))
    }

    private fun request(
        uri: String,
        header: String?,
    ): MockHttpServletRequest =
        MockHttpServletRequest("GET", uri).apply {
            if (header != null) addHeader("Authorization", header)
        }

    /** Runs the filter on [req] into [chain]; returns the response. */
    private fun run(
        req: MockHttpServletRequest,
        chain: FilterChain = MockFilterChain(),
    ): MockHttpServletResponse {
        val response = MockHttpServletResponse()
        AgentTokenAuthenticationFilter(agentRepository, userRepository, TestTenancy.single(), reach).doFilter(req, response, chain)
        return response
    }

    /**
     * A token names no project, so the agent is looked up across all of them — that lookup and nothing else: its owner is
     * checked as before, and its row is stamped and its call runs in the project it was registered in, which the thread
     * forgets after.
     */
    @Test
    fun `the token alone is looked up across projects, the agent stamped and its call run in its own project`() {
        val ranAs = mutableMapOf<String, Tenant?>()
        `when`(agentRepository.findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)).thenAnswer {
            ranAs["lookup"] = TenantContext.get()
            agent()
        }
        `when`(userRepository.existsByEmailIgnoreCaseAndEnabledTrue("kate@acme.example")).thenAnswer {
            ranAs["owner"] = TenantContext.get()
            true
        }
        `when`(agentRepository.stampLastSeen(anyOfType(UUID::class.java), anyOfType(Instant::class.java))).thenAnswer {
            ranAs["stamp"] = TenantContext.get()
            1
        }

        run(request("/api/agent/implement/available", "Bearer s3cret")) { _, _ -> ranAs["call"] = TenantContext.get() }

        assertEquals(mapOf("lookup" to Tenant.PLATFORM, "owner" to null, "stamp" to TestTenancy.SEED, "call" to TestTenancy.SEED), ranAs)
        assertNull(TenantContext.get())
    }

    /** An agent works only while its project does: not once the project is archived or its organization is not active. */
    @Test
    fun `an agent whose project is not live authenticates nothing and is not seen`() {
        val a = agent().apply { projectId = UUID.randomUUID() }
        `when`(agentRepository.findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)).thenReturn(a)
        ownerMayComeIn(true)
        var calledAs: Tenant? = TestTenancy.SEED

        run(request("/api/agent/implement/available", "Bearer s3cret")) { _, _ -> calledAs = TenantContext.get() }

        assertNull(SecurityContextHolder.getContext().authentication)
        assertNotSeen()
        assertNull(calledAs, "the request goes on as nobody, in no project, for the entry point to refuse")
    }

    @Test
    fun `a known active token on the agent path authenticates as the agent with ROLE_AGENT`() {
        val hash = AgentRegistryService.sha256("s3cret")
        `when`(agentRepository.findByTokenHashAndStatus(hash, AgentStatus.ACTIVE)).thenReturn(agent())
        ownerMayComeIn(true)

        run(request("/api/agent/implement/available", "Bearer s3cret"))

        val auth = SecurityContextHolder.getContext().authentication
        assertEquals("implement-bot-1", auth?.name)
        assertEquals(listOf("ROLE_AGENT"), auth?.authorities?.map { it.authority })
    }

    /**
     * The context Spring loads for a request may be the browser session's own: setting the agent on it wrote the agent
     * into that session, and from then on the browser's cookie alone was the agent. The agent's authentication is the
     * request's alone.
     */
    @Test
    fun `an agent's token authenticates the request in a context of its own, leaving the session's as it was`() {
        `when`(agentRepository.findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)).thenReturn(agent())
        ownerMayComeIn(true)
        val signIn = TestingAuthenticationToken("kate@acme.example", "", "ROLE_DEVELOPER")
        val session = SecurityContextImpl(signIn).also(SecurityContextHolder::setContext)

        run(request("/api/agent/implement/available", "Bearer s3cret"))

        assertEquals("implement-bot-1", SecurityContextHolder.getContext().authentication?.name)
        assertNotSame(session, SecurityContextHolder.getContext())
        assertSame(signIn, session.authentication)
    }

    /** An agent comes without a session: an error page its request is forwarded to finds the agent with the request alone. */
    @Test
    fun `the agent is kept with its request, for an error page it may be forwarded to`() {
        `when`(agentRepository.findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)).thenReturn(agent())
        ownerMayComeIn(true)
        val req = request("/api/agent/implement/available", "Bearer s3cret")

        run(req)

        assertEquals(
            "implement-bot-1",
            RequestAttributeSecurityContextRepository()
                .loadDeferredContext(req)
                .get()
                .authentication
                ?.name,
        )
    }

    @Test
    fun `an unknown or disabled token authenticates nothing`() {
        `when`(agentRepository.findByTokenHashAndStatus(anyString(), anyOfType(AgentStatus::class.java)))
            .thenReturn(null)

        run(request("/api/agent/implement/available", "Bearer nope"))

        assertNull(SecurityContextHolder.getContext().authentication)
    }

    /**
     * Between the token's lookup and the stamp, a manager may disable the agent or give it a new token: saving the agent as
     * the lookup found it would put the old status and token back. The stamp is `last_seen_at` alone, by the agent's id.
     */
    @Test
    fun `authentication stamps last_seen when it is stale, and that column alone`() {
        val a = agent()
        val hash = AgentRegistryService.sha256("s3cret")
        `when`(agentRepository.findByTokenHashAndStatus(hash, AgentStatus.ACTIVE)).thenReturn(a)
        ownerMayComeIn(true)

        run(request("/api/agent/implement/available", "Bearer s3cret"))

        verify(agentRepository).stampLastSeen(eqTo(a.id!!), anyOfType(Instant::class.java))
        verify(agentRepository, never()).save(anyOfType(DeliveryAgent::class.java))
    }

    /** The agent works for its owner: once the portal no longer lets them in, nor does it let their agent. */
    @Test
    fun `an agent whose owner is disabled or unknown authenticates nothing and is not seen`() {
        val a = agent()
        `when`(agentRepository.findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)).thenReturn(a)
        ownerMayComeIn(false)

        run(request("/api/agent/implement/available", "Bearer s3cret"))

        assertNull(SecurityContextHolder.getContext().authentication)
        assertNotSeen()
    }

    /**
     * An owner who left the organization, or lost the agent's project, is let in nowhere by their agent — one a manager
     * enabled again included: an enabled account is not enough.
     */
    @Test
    fun `an agent whose owner no longer reaches its project authenticates nothing and is not seen`() {
        val a = agent()
        `when`(agentRepository.findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)).thenReturn(a)
        ownerMayComeIn(true)
        outsiders += "kate@acme.example"

        run(request("/api/agent/implement/available", "Bearer s3cret"))

        assertNull(SecurityContextHolder.getContext().authentication)
        assertNotSeen()
    }

    /**
     * The database out of reach while the agent is checked — its token looked up, its owner checked: the agent is neither
     * refused nor let in. A 503 in the API's error shape tells it to come back later, where the container's 500 told it
     * nothing, and the call goes no further.
     */
    @Test
    fun `a database failure while the agent is checked is answered 503, and the call goes no further`() {
        val outages =
            listOf<() -> Unit>(
                {
                    doThrow(CannotGetJdbcConnectionException("Failed to obtain JDBC Connection"))
                        .`when`(agentRepository)
                        .findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)
                },
                {
                    doReturn(agent()).`when`(agentRepository).findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)
                    doThrow(CannotCreateTransactionException("Could not open JPA EntityManager for transaction"))
                        .`when`(userRepository)
                        .existsByEmailIgnoreCaseAndEnabledTrue("kate@acme.example")
                },
            )

        for (outage in outages) {
            outage()
            var called = false

            val response = run(request("/api/agent/implement/available", "Bearer s3cret")) { _, _ -> called = true }

            assertEquals(503, response.status)
            assertEquals(
                """{"message":"The service is temporarily unavailable","code":"SERVICE_UNAVAILABLE","errors":null}""",
                response.contentAsString,
            )
            assertFalse(called, "the call goes no further")
            assertNull(SecurityContextHolder.getContext().authentication)
            assertNull(TenantContext.get())
            assertNotSeen()
        }
    }

    /** A data error, or a bug, is no outage: the call fails as it always did, with whatever was thrown. */
    @Test
    fun `any other failure while the agent is checked fails the call, as it always did`() {
        for (failure in listOf(IllegalStateException("a bug in the lookup"), DataIntegrityViolationException("a value the database rejects"))) {
            doThrow(failure)
                .`when`(agentRepository)
                .findByTokenHashAndStatus(AgentRegistryService.sha256("s3cret"), AgentStatus.ACTIVE)

            assertSame(failure, assertThrows(RuntimeException::class.java) { run(request("/api/agent/implement/available", "Bearer s3cret")) })
            assertNull(SecurityContextHolder.getContext().authentication)
            assertNull(TenantContext.get())
        }
    }

    @Test
    fun `non-agent paths are never touched`() {
        run(request("/api/delivery/page", "Bearer s3cret"))

        assertNull(SecurityContextHolder.getContext().authentication)
        verifyNoInteractions(agentRepository, userRepository)
    }
}
