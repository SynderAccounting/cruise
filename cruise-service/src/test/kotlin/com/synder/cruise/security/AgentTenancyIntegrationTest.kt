package com.synder.cruise.security

import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.ExecutionKind
import com.synder.cruise.delivery.domain.ExecutionState
import com.synder.cruise.delivery.domain.PhaseExecution
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.dto.AgentExecutionSummary
import com.synder.cruise.delivery.external.service.AgentApiService
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.external.service.EXTERNAL_WORKER_ID
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.repository.PhaseExecutionRepository
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import com.synder.cruise.tenancy.service.TenantAccessService
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.context.ActiveProfiles

/**
 * Which project an agent's call runs in, as the security filter chain decides it: the one the agent was
 * registered in, found from the agent — its token names no project. The chain runs in-process; the application context
 * is TenantIsolationIntegrationTest's.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class AgentTenancyIntegrationTest {
    @Autowired lateinit var securityFilterChain: FilterChainProxy

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var executions: PhaseExecutionRepository

    @Autowired lateinit var agentApiService: AgentApiService

    @Autowired lateinit var tenancy: Tenancy

    @Autowired lateinit var tenantAccessService: TenantAccessService

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var roles: RoleRepository

    private lateinit var fixture: TenancyFixture
    private val owner = "agent-tenancy-owner@acme.example"
    private val token = AgentRegistryService.generateToken()

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "agent")
        // The agent works for its owner while they reach its project: a developer of Acme's web.
        val account = users.save(User(email = owner, authProvider = AuthProvider.GOOGLE))
        TenancyMembers(members, projectMembers, roles).join(
            account,
            fixture.acme.id!!,
            projects =
                mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)),
        )
        TenantContext.run(fixture.acmeWeb) {
            agents.save(
                DeliveryAgent(name = "acme-web-bot", ownerEmail = owner, phases = "IMPLEMENT", tokenHash = AgentRegistryService.sha256(token)),
            )
        }
    }

    @AfterEach
    fun tearDown() {
        // A filter called directly, not through the chain, leaves its authentication on the thread.
        SecurityContextHolder.clearContext()
        users.findByEmail(owner)?.let(users::delete)
        fixture.close()
    }

    /** The agent's poll for work through the security filter chain, to an endpoint that records the tenant it ran as and runs [reading]. */
    private fun poll(reading: () -> Unit = {}): Pair<Int, Tenant?> {
        val request = MockHttpServletRequest("GET", "/api/agent/implement/available").apply { addHeader("Authorization", "Bearer $token") }
        val response = MockHttpServletResponse()
        var tenant: Tenant? = null
        val endpoint =
            object : HttpServlet() {
                override fun service(
                    req: HttpServletRequest,
                    res: HttpServletResponse,
                ) {
                    tenant = TenantContext.get()
                    reading()
                    res.status = 200
                }
            }
        securityFilterChain.doFilter(request, response, MockFilterChain(endpoint))
        return response.status to tenant
    }

    /** A task of [tenant]'s in IMPLEMENT and its run waiting for an external agent; answers the run's id. */
    private fun waitingRun(
        tenant: Tenant,
        key: String,
        summary: String,
    ): UUID =
        TenantContext.run(tenant) {
            val task = tasks.save(DeliveryTask(issueKey = key, summary = summary, phase = DeliveryPhase.IMPLEMENT, phaseStatus = PhaseStatus.RUNNING))
            val run =
                PhaseExecution(
                    taskId = task.id,
                    kind = ExecutionKind.PHASE,
                    issueKey = key,
                    phaseKey = DeliveryPhase.IMPLEMENT.name,
                    workerId = EXTERNAL_WORKER_ID,
                    state = ExecutionState.PENDING,
                )
            executions.save(run).id!!
        }

    @Test
    fun `an agent's call runs in the project it was registered in`() {
        assertThat(poll()).isEqualTo(200 to fixture.acmeWeb)
    }

    /** What the agent API reads for the agent — the runs waiting, the tasks they belong to — is its project's alone. */
    @Test
    fun `an agent is offered the work waiting in its own project and in no other`() {
        val ours = waitingRun(fixture.acmeWeb, "AGT-TENANCY-1", "Acme's web task")
        waitingRun(fixture.globexWeb, "AGT-TENANCY-2", "Globex's web task")
        var offered: List<AgentExecutionSummary>? = null

        poll { offered = agentApiService.availableImplement() }

        assertThat(offered?.map { it.executionId to it.summary }).containsExactly(ours to "Acme's web task")
    }

    /** An owner who left the organization, or lost the agent's project, takes the agent's access with them. */
    @Test
    fun `an agent whose owner no longer reaches its project is let in nowhere`() {
        assertThat(poll().first).isEqualTo(200)

        projectMembers.deleteAll(projectMembers.findAll().filter { it.projectId == fixture.acmeWeb.projectId })

        assertThat(poll().first).isEqualTo(401)
    }

    /**
     * The stamp runs with a tenant that reaches the agent's row: with none set it would stamp nothing. That
     * the tenant is the agent's project and not the platform, which reaches the row too, is the unit test's to show.
     */
    @Test
    fun `an agent's call marks it seen`() {
        poll()

        assertThat(TenantContext.run(fixture.acmeWeb) { agents.findByName("acme-web-bot")?.lastSeenAt }).isNotNull()
    }

    /**
     * A manager disables the agent while its call is being let in: after its token was looked up, before it is marked seen —
     * here, as its owner is checked. Marking it seen must not write the agent back as the lookup found it, enabled.
     */
    @Test
    fun `marking an agent seen keeps what was changed on it after its token was looked up`() {
        val disablingMeanwhile =
            object : UserRepository by users {
                override fun existsByEmailIgnoreCaseAndEnabledTrue(email: String): Boolean {
                    TenantContext.run(fixture.acmeWeb) { agents.save(agents.findByName("acme-web-bot")!!.apply { status = AgentStatus.DISABLED }) }
                    return users.existsByEmailIgnoreCaseAndEnabledTrue(email)
                }
            }
        val request = MockHttpServletRequest("GET", "/api/agent/implement/available").apply { addHeader("Authorization", "Bearer $token") }

        AgentTokenAuthenticationFilter(
            agents,
            disablingMeanwhile,
            tenancy,
            tenantAccessService,
        ).doFilter(request, MockHttpServletResponse(), MockFilterChain())

        val agent = TenantContext.run(fixture.acmeWeb) { agents.findByName("acme-web-bot") }
        assertThat(agent?.status).isEqualTo(AgentStatus.DISABLED)
        assertThat(agent?.lastSeenAt).describedAs("marked seen all the same").isNotNull()
    }

    /** [UserRepository.existsByEmailIgnoreCaseAndEnabledTrue] folds both sides with `lower()`: a stored owner of another case still matches. */
    @Test
    fun `an agent whose owner's email differs only in case from the account is still let in`() {
        TenantContext.run(fixture.acmeWeb) {
            agents.save(agents.findByName("acme-web-bot")!!.apply { ownerEmail = owner.uppercase() })
        }

        assertThat(poll().first).isEqualTo(200)
    }

    /**
     * `lower()` and `upper()` are not the same fold: U+017F LATIN SMALL LETTER LONG S uppercases to 'S' but lowercases to
     * itself. An owner stored as "ſam@…" would match the account "sam@…" under the old `upper()` query — the very
     * regression commit d813905e fixed — and must not under `lower()`.
     */
    @Test
    fun `an agent owner spelled with a long s does not match the account's plain s - lower() does not fold that, the old upper() did`() {
        val sam = "sam@acme.example"
        val longS = "ſam@acme.example"
        users.save(User(email = sam, authProvider = AuthProvider.GOOGLE))
        TenantContext.run(fixture.acmeWeb) {
            agents.save(agents.findByName("acme-web-bot")!!.apply { ownerEmail = longS })
        }

        try {
            assertThat(poll().first).isEqualTo(401)
        } finally {
            users.findByEmail(sam)?.let(users::delete)
        }
    }

    @Test
    fun `an agent whose owner's account is disabled is let in nowhere`() {
        users.save(users.findByEmail(owner)!!.apply { enabled = false })

        assertThat(poll().first).isEqualTo(401)
    }

    @Test
    fun `an agent of an organization that is not active is let in nowhere`() {
        fixture.acme.status = OrganizationStatus.SUSPENDED
        organizations.save(fixture.acme)

        assertThat(poll().first).isEqualTo(401)
    }

    @Test
    fun `an agent of an archived project is let in nowhere, and not marked seen`() {
        projects.save(projects.findById(fixture.acmeWeb.projectId!!).orElseThrow().apply { archivedAt = Instant.now() })

        assertThat(poll().first).isEqualTo(401)
        assertThat(TenantContext.run(fixture.acmeWeb) { agents.findByName("acme-web-bot")?.lastSeenAt }).isNull()
    }
}
