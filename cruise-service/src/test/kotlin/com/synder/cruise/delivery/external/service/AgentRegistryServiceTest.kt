package com.synder.cruise.delivery.external.service

import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.dto.CreateAgentRequest
import com.synder.cruise.delivery.dto.UpdateAgentRequest
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.delivery.service.QaNotAvailable
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.shared.jpa.BaseEntity
import java.util.Optional
import java.util.UUID
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import org.springframework.http.HttpStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.server.ResponseStatusException

private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AgentRegistryServiceTest {
    @Mock lateinit var agentRepository: DeliveryAgentRepository

    private lateinit var agentRegistryService: AgentRegistryService

    @BeforeEach
    fun setUp() {
        agentRegistryService = AgentRegistryService(agentRepository)
        `when`(agentRepository.save(anyOfType(DeliveryAgent::class.java)))
            .thenAnswer { withId(it.arguments[0] as DeliveryAgent) }
        // These endpoints were admin-only when they were written, so that is the faithful default; the
        // tests about the other roles sign in as those roles themselves.
        signedInAs("admin@acme.example", Roles.MANAGER)
    }

    @AfterEach
    fun tearDown() = SecurityContextHolder.clearContext()

    /** The rules read the security context rather than a parameter, so a test has to put someone in it. */
    private fun signedInAs(
        email: String,
        vararg roles: String,
    ) {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, "n/a", roles.map { SimpleGrantedAuthority("ROLE_$it") })
    }

    /** BaseEntity.id is a val default-null → give the "persisted" entity one via reflection. */
    private fun withId(agent: DeliveryAgent): DeliveryAgent {
        val idField = BaseEntity::class.java.getDeclaredField("id")
        idField.isAccessible = true
        if (idField.get(agent) == null) idField.set(agent, UUID.randomUUID())
        return agent
    }

    private fun existing(
        name: String = "implement-bot-1",
        tokenHash: String? = AgentRegistryService.sha256("old-token"),
    ): DeliveryAgent =
        withId(
            DeliveryAgent(
                name = name,
                ownerEmail = "kate@acme.example",
                phases = "IMPLEMENT",
                tokenHash = tokenHash,
            ),
        )

    @Test
    fun `create returns the plaintext once and stores only the hash`() {
        `when`(agentRepository.existsByName(anyString())).thenReturn(false)

        val created = agentRegistryService.create(CreateAgentRequest("implement-bot-1", "kate@acme.example", listOf("IMPLEMENT")))

        assertTrue(created.token.isNotBlank())
        assertNotEquals(created.token, AgentRegistryService.sha256(created.token))
        assertEquals("implement-bot-1", created.agent.name)
        assertEquals(listOf("IMPLEMENT"), created.agent.phases)
        assertEquals("ACTIVE", created.agent.status)
    }

    /** QA is the seed organization's alone: elsewhere the QA agent family is refused, and not offered. */
    @Test
    fun `an organization without QA registers no QA agent, keeps none by an edit, and is offered no QA phase`() {
        val noQa = AgentRegistryService(agentRepository, mock(QaFeature::class.java))
        val agent = existing()
        `when`(agentRepository.findById(agent.id!!)).thenReturn(Optional.of(agent))
        `when`(agentRepository.existsByName(anyString())).thenReturn(false)

        assertThrows(QaNotAvailable::class.java) { noQa.create(CreateAgentRequest("qa-bot", "kate@acme.example", listOf("TESTING"))) }
        assertThrows(QaNotAvailable::class.java) { noQa.update(agent.id!!, UpdateAgentRequest(phases = listOf("IMPLEMENT", "PREPARATION"))) }
        verify(agentRepository, never()).save(anyOfType(DeliveryAgent::class.java))
        assertEquals(listOf("DESIGN", "IMPLEMENT", "PLAN", "RESEARCH", "REVIEW"), noQa.permissions().allowedPhases)
        assertEquals(
            "IMPLEMENT",
            noQa
                .create(CreateAgentRequest("dev-bot", "kate@acme.example", listOf("IMPLEMENT")))
                .agent.phases
                .single(),
        )
    }

    // ── Who may register what ────────────────────────────────────────────────────
    // The tab is open to the people who run agents, so the registry — not the endpoint — decides which
    // phases a role may claim and whose rows it may touch.

    @Test
    fun `a developer registers for IMPLEMENT and REVIEW, and owns what they registered`() {
        `when`(agentRepository.existsByName(anyString())).thenReturn(false)
        signedInAs("dev@acme.example", Roles.USER, Roles.DEVELOPER)

        // The body names somebody else on purpose: a non-admin's agent is theirs whatever they send.
        val created = agentRegistryService.create(CreateAgentRequest("dev-bot", "someone.else@acme.example", listOf("IMPLEMENT", "REVIEW")))

        assertEquals("dev@acme.example", created.agent.ownerEmail)
        assertEquals(listOf("IMPLEMENT", "REVIEW"), created.agent.phases)
    }

    @Test
    fun `a developer cannot register an agent for a QA phase`() {
        `when`(agentRepository.existsByName(anyString())).thenReturn(false)
        signedInAs("dev@acme.example", Roles.DEVELOPER)

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentRegistryService.create(CreateAgentRequest("dev-bot", "dev@acme.example", listOf("TESTING")))
            }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
    }

    @Test
    fun `a tester registers for the QA phases and nothing else`() {
        `when`(agentRepository.existsByName(anyString())).thenReturn(false)
        signedInAs("kate@acme.example", Roles.QA)

        assertEquals(listOf("TESTING"), agentRegistryService.create(CreateAgentRequest("qa-bot", "", listOf("TESTING"))).agent.phases)
        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentRegistryService.create(CreateAgentRequest("qa-bot-2", "", listOf("IMPLEMENT")))
            }
        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
    }

    @Test
    fun `holding both roles reaches both sets — a role never takes anything away`() {
        `when`(agentRepository.existsByName(anyString())).thenReturn(false)
        signedInAs("both@acme.example", Roles.DEVELOPER, Roles.QA)

        val created = agentRegistryService.create(CreateAgentRequest("bot", "", listOf("IMPLEMENT", "TESTING")))

        assertEquals(listOf("IMPLEMENT", "TESTING"), created.agent.phases)
    }

    @Test
    fun `a plain user cannot register an agent at all`() {
        `when`(agentRepository.existsByName(anyString())).thenReturn(false)
        signedInAs("nobody@acme.example", Roles.USER)

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentRegistryService.create(CreateAgentRequest("bot", "", listOf("IMPLEMENT")))
            }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertTrue(ex.reason!!.contains("any phase"), ex.reason!!)
    }

    // ── Whose agent it is ────────────────────────────────────────────────────────

    @Test
    fun `somebody else's agent cannot be re-tokened`() {
        val agent = existing()
        `when`(agentRepository.findById(agent.id!!)).thenReturn(Optional.of(agent))
        signedInAs("dev@acme.example", Roles.DEVELOPER)

        val ex = assertThrows(ResponseStatusException::class.java) { agentRegistryService.regenerate(agent.id!!) }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals(AgentRegistryService.sha256("old-token"), agent.tokenHash, "the token must survive a refused call")
    }

    @Test
    fun `somebody else's agent cannot be disabled`() {
        val agent = existing()
        `when`(agentRepository.findById(agent.id!!)).thenReturn(Optional.of(agent))
        signedInAs("dev@acme.example", Roles.DEVELOPER)

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentRegistryService.update(agent.id!!, UpdateAgentRequest(status = "DISABLED"))
            }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals(AgentStatus.ACTIVE, agent.status)
    }

    @Test
    fun `the owner has full control of their own agent`() {
        val agent = existing()
        `when`(agentRepository.findById(agent.id!!)).thenReturn(Optional.of(agent))
        signedInAs("KATE@acme.example", Roles.DEVELOPER)

        agentRegistryService.update(agent.id!!, UpdateAgentRequest(phases = listOf("REVIEW"), status = "DISABLED"))
        val minted = agentRegistryService.regenerate(agent.id!!)

        assertEquals(listOf("REVIEW"), agent.phasesSet().toList())
        assertEquals(AgentStatus.DISABLED, agent.status)
        assertEquals(AgentRegistryService.sha256(minted.token), agent.tokenHash)
    }

    @Test
    fun `an owner cannot hand their agent to somebody else`() {
        val agent = existing()
        `when`(agentRepository.findById(agent.id!!)).thenReturn(Optional.of(agent))
        signedInAs("kate@acme.example", Roles.DEVELOPER)

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentRegistryService.update(agent.id!!, UpdateAgentRequest(ownerEmail = "dev@acme.example"))
            }

        assertEquals(HttpStatus.FORBIDDEN, ex.statusCode)
        assertEquals("kate@acme.example", agent.ownerEmail)
    }

    @Test
    fun `an admin manages an agent that is not theirs`() {
        val agent = existing()
        `when`(agentRepository.findById(agent.id!!)).thenReturn(Optional.of(agent))

        agentRegistryService.update(agent.id!!, UpdateAgentRequest(ownerEmail = "dev@acme.example", phases = listOf("TESTING")))

        assertEquals("dev@acme.example", agent.ownerEmail)
        assertEquals(listOf("TESTING"), agent.phasesSet().toList())
    }

    @Test
    fun `permissions describe the caller, not the registry`() {
        signedInAs("dev@acme.example", Roles.DEVELOPER)
        val dev = agentRegistryService.permissions()
        assertEquals(false, dev.isAdmin)
        assertEquals("dev@acme.example", dev.myEmail)
        // A developer registers the machine that does their thinking as well as their coding — the
        // analysis phases have a queue of their own now.
        assertEquals(listOf("DESIGN", "IMPLEMENT", "PLAN", "RESEARCH", "REVIEW"), dev.allowedPhases)

        signedInAs("admin@acme.example", Roles.MANAGER)
        assertEquals(AgentRegistryService.ALLOWED_PHASES.sorted(), agentRegistryService.permissions().allowedPhases)
    }

    /** A project manager registers what a lead does — and is no manager of the registry, which is org-wide. */
    @Test
    fun `a project manager may register a lead's phases, and manages nobody else's agents`() {
        signedInAs("lea@acme.example", Roles.LEAD)
        val lead = agentRegistryService.permissions().allowedPhases

        signedInAs("pia@acme.example", Roles.PROJECT_MANAGER)
        val pm = agentRegistryService.permissions()

        assertEquals(lead, pm.allowedPhases)
        assertEquals(false, pm.isAdmin)
    }

    @Test
    fun `create with an unknown phase is a 422`() {
        `when`(agentRepository.existsByName(anyString())).thenReturn(false)

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentRegistryService.create(CreateAgentRequest("bot", "kate@acme.example", listOf("DEPLOY")))
            }

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, ex.statusCode)
    }

    @Test
    fun `duplicate name is a 409`() {
        `when`(agentRepository.existsByName("implement-bot-1")).thenReturn(true)

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentRegistryService.create(CreateAgentRequest("implement-bot-1", "kate@acme.example", listOf("IMPLEMENT")))
            }

        assertEquals(HttpStatus.CONFLICT, ex.statusCode)
    }

    @Test
    fun `regenerate invalidates the old token hash`() {
        val agent = existing()
        val oldHash = agent.tokenHash
        `when`(agentRepository.findById(agent.id!!)).thenReturn(Optional.of(agent))

        val regenerated = agentRegistryService.regenerate(agent.id!!)

        assertNotEquals(oldHash, agent.tokenHash)
        assertEquals(AgentRegistryService.sha256(regenerated.token), agent.tokenHash)
    }

    @Test
    fun `update flips status and phases`() {
        val agent = existing()
        `when`(agentRepository.findById(agent.id!!)).thenReturn(Optional.of(agent))

        val updated = agentRegistryService.update(agent.id!!, UpdateAgentRequest(phases = listOf("REVIEW", "TESTING"), status = "DISABLED"))

        assertEquals(AgentStatus.DISABLED, agent.status)
        assertEquals(listOf("REVIEW", "TESTING"), updated.phases)
        assertEquals("DISABLED", updated.status)
    }

    @Test
    fun `unknown agent is a 404`() {
        `when`(agentRepository.findById(anyOfType(UUID::class.java))).thenReturn(Optional.empty())

        val ex =
            assertThrows(ResponseStatusException::class.java) {
                agentRegistryService.regenerate(UUID.randomUUID())
            }

        assertEquals(HttpStatus.NOT_FOUND, ex.statusCode)
    }
}
