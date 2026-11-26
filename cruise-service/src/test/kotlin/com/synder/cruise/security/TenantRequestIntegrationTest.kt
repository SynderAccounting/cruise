package com.synder.cruise.security

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSessionGuard
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.util.concurrent.CopyOnWriteArrayList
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
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.security.web.FilterChainProxy
import org.springframework.test.context.ActiveProfiles

/**
 * Which project a person's request runs in, with which roles, as the security filter chain decides it.
 * The chain runs in-process; the application context is TenantIsolationIntegrationTest's.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class TenantRequestIntegrationTest {
    @Autowired lateinit var securityFilterChain: FilterChainProxy

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    private lateinit var fixture: TenancyFixture
    private val dev = "request-dev@acme.example"
    private val stranger = "request-stranger@acme.example"
    private val boss = "request-boss@acme.example"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "request")
        val developer = user(dev, Roles.USER, Roles.DEVELOPER)
        TenancyMembers(members, projectMembers, roles).join(
            developer,
            fixture.acme.id!!,
            projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER), fixture.acmeApi.projectId!! to setOf(Roles.QA)),
        )
        user(stranger, Roles.USER, Roles.DEVELOPER)
    }

    @AfterEach
    fun tearDown() {
        listOf(dev, stranger, boss).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    private fun user(
        email: String,
        vararg roleNames: String,
    ) = users.save(
        User(email = email, authProvider = AuthProvider.GOOGLE, roles = roleNames.map { requireNotNull(roles.findByName(it)) }.toMutableSet()),
    )

    private data class Outcome(
        val status: Int,
        /** Whether the request got past the security filter chain to its endpoint. */
        val reached: Boolean,
        val tenant: Tenant?,
        /** Who the endpoint was reached as: the person, or Spring's anonymous user. */
        val authenticatedAs: String?,
        val roles: Set<String>,
        val body: String,
        val read: Any? = null,
        /** The roles the request's principal holds: what a controller's `@AuthenticationPrincipal` sees. */
        val principalRoles: Set<String> = emptySet(),
    )

    /** A request of [email] through the security filter chain, to an endpoint that records what it ran as and what [reading] read. */
    private fun call(
        email: String,
        path: String = "/api/delivery/page",
        project: String? = null,
        query: String? = null,
        reading: () -> Any? = { null },
    ): Outcome {
        val request =
            MockHttpServletRequest("GET", path).apply {
                addHeader("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                project?.let { addHeader("X-Cruise-Project", it) }
                query?.let { queryString = it }
            }
        val response = MockHttpServletResponse()
        var reached = false
        var tenant: Tenant? = null
        var authenticatedAs: String? = null
        var held = emptySet<String>()
        var principalHeld = emptySet<String>()
        var read: Any? = null
        val endpoint =
            object : HttpServlet() {
                override fun service(
                    req: HttpServletRequest,
                    res: HttpServletResponse,
                ) {
                    reached = true
                    tenant = TenantContext.get()
                    val authentication = SecurityContextHolder.getContext().authentication
                    authenticatedAs = authentication?.name
                    held =
                        authentication
                            ?.authorities
                            ?.mapNotNull { it.authority }
                            ?.toSet()
                            .orEmpty()
                    principalHeld =
                        (authentication?.principal as? UserDetails)
                            ?.authorities
                            ?.mapNotNull { it.authority }
                            ?.toSet()
                            .orEmpty()
                    read = reading()
                    res.status = 200
                }
            }
        securityFilterChain.doFilter(request, response, MockFilterChain(endpoint))
        return Outcome(response.status, reached, tenant, authenticatedAs, held, response.contentAsString, read, principalHeld)
    }

    @Test
    fun `a member's request runs in the project it names, with the roles they hold there`() {
        val outcome = call(dev, project = fixture.acmeApi.projectId.toString())

        assertThat(outcome.status).isEqualTo(200)
        assertThat(outcome.tenant).isEqualTo(fixture.acmeApi)
        assertThat(outcome.roles).contains("ROLE_QA", "ROLE_USER").doesNotContain("ROLE_DEVELOPER")
    }

    @Test
    fun `a project is named by its key, or by cruiseProject= in a download link's query string`() {
        assertThat(call(dev, project = "web").tenant).isEqualTo(fixture.acmeWeb)
        assertThat(call(dev, query = "cruiseProject=${fixture.acmeApi.projectId}").tenant).isEqualTo(fixture.acmeApi)
    }

    /** The Settings page asks for a Jira project's statuses by its Jira key in `project=`, from a client that may name no project. */
    @Test
    fun `an endpoint's own project= parameter is not read as the request's project`() {
        val jira = call(dev, path = "/api/delivery/jira/statuses", query = "project=SD")

        assertThat(jira.status).isEqualTo(200)
        assertThat(jira.tenant).describedAs("naming none of two projects, none opened yet: the oldest").isEqualTo(fixture.acmeWeb)
        val named = call(dev, path = "/api/delivery/jira/statuses", query = "project=SD&cruiseProject=${fixture.acmeApi.projectId}")
        assertThat(named.status).isEqualTo(200)
        assertThat(named.tenant).isEqualTo(fixture.acmeApi)
    }

    /**
     * Every ADMIN of today manages the seed organization, and MANAGER comes from that membership alone, never from the account:
     * a controller that reads its `@AuthenticationPrincipal` must see it as the authentication does.
     */
    @Test
    fun `a manager of the seed organization's request holds MANAGER, on its principal as on its authentication`() {
        TenancyMembers(members, projectMembers, roles).join(user(boss, Roles.ADMIN, Roles.USER), SeedTenancy.ORG_ID, manager = true)

        val outcome = call(boss)

        assertThat(outcome.status).isEqualTo(200)
        assertThat(outcome.tenant?.orgId).isEqualTo(SeedTenancy.ORG_ID)
        assertThat(outcome.roles).contains("ROLE_MANAGER", "ROLE_ADMIN", "ROLE_USER")
        assertThat(outcome.principalRoles).isEqualTo(outcome.roles)
    }

    /** The CLI and a page's first request name no project, and run where their person was last. */
    @Test
    fun `a request naming no project runs in the project its person opened last, with the roles they hold there`() {
        users.updateLastProjectId(dev, fixture.acmeApi.projectId!!)

        val outcome = call(dev)

        assertThat(outcome.status).isEqualTo(200)
        assertThat(outcome.tenant).isEqualTo(fixture.acmeApi)
        assertThat(outcome.roles).contains("ROLE_QA").doesNotContain("ROLE_DEVELOPER")
    }

    @Test
    fun `naming a project the member cannot reach is refused, with the reason`() {
        val outcome = call(dev, project = fixture.globexWeb.projectId.toString())

        assertThat(outcome.status).isEqualTo(403)
        assertThat(outcome.body).contains("NO_PROJECT_ACCESS")
        assertThat(outcome.reached).describedAs("the refused request goes no further").isFalse()
    }

    /** The UI asks who it is on every start, naming the project it last had open — which may be out of reach by now. */
    @Test
    fun `asking who one is runs in the project named when the person reaches it, and in their own default when not`() {
        val named = call(dev, path = "/api/auth/me", project = "api")
        assertThat(named.status).isEqualTo(200)
        assertThat(named.tenant).isEqualTo(fixture.acmeApi)
        assertThat(named.roles).contains("ROLE_QA")

        val stale = call(dev, path = "/api/auth/me", project = fixture.globexWeb.projectId.toString())
        assertThat(stale.status).isEqualTo(200)
        assertThat(stale.reached).isTrue()
        assertThat(stale.tenant).describedAs("as a request naming none of two projects: the oldest, none opened yet").isEqualTo(fixture.acmeWeb)
    }

    /**
     * Signing in needs nobody: a browser may still carry the token of someone whose organization is suspended, and the
     * sign-in endpoints must answer it all the same — as nobody, in no project. Asking who one is answers them as nobody
     * too, with their platform roles, so the page can say the organization is suspended. Everywhere else that
     * person is refused.
     */
    @Test
    fun `a person refused everywhere else still reaches the sign-in endpoints, as nobody and in no project`() {
        fixture.acme.status = OrganizationStatus.SUSPENDED
        organizations.save(fixture.acme)

        val refused = call(dev, path = "/api/delivery/page", project = "web")
        assertThat(refused.status).isEqualTo(403)
        assertThat(refused.body).contains("ORG_NOT_ACTIVE")
        assertThat(refused.reached).describedAs("the refused request goes no further").isFalse()
        val me = call(dev, path = "/api/auth/me", project = "web")
        assertThat(me.status).isEqualTo(200)
        assertThat(me.reached).isTrue()
        assertThat(me.tenant).isNull()
        assertThat(me.roles).containsExactly("ROLE_USER")
        for (path in listOf("/api/auth/login", "/api/auth/refresh", "/api/auth/options", "/api/auth/oauth2/exchange")) {
            val signIn = call(dev, path = path, project = "web")
            assertThat(signIn.status).describedAs(path).isEqualTo(200)
            assertThat(signIn.reached).describedAs(path).isTrue()
            assertThat(signIn.tenant).describedAs(path).isNull()
            assertThat(signIn.authenticatedAs).describedAs(path).isNotEqualTo(dev)
            assertThat(signIn.roles).describedAs(path).doesNotContain("ROLE_USER")
        }
    }

    /** On a path a person in no organization reaches: their own profile (any other API path refuses them, NobodyGateIntegrationTest). */
    @Test
    fun `a person in no organization runs as nobody and keeps only platform roles`() {
        val outcome = call(stranger, path = "/api/users/me/profile")

        assertThat(outcome.status).isEqualTo(200)
        assertThat(outcome.tenant).isNull()
        assertThat(outcome.roles).contains("ROLE_USER").doesNotContain("ROLE_DEVELOPER")
    }

    @Test
    fun `the thread forgets the request's project when the request ends`() {
        call(dev, project = "web")

        assertThat(TenantContext.get()).isNull()
    }

    /**
     * Hibernate keeps the tenant a session opened with: the filter sets the project before anything of the request opens
     * one, so the request's reads are its project's, and [TenantSessionGuard] finds no session opened as another tenant.
     */
    @Test
    fun `what the request reads is its project's, from sessions opened as it`() {
        TenantContext.run(fixture.acmeWeb) { tasks.save(DeliveryTask(issueKey = "REQ-TENANT-1")) }
        val reports = CopyOnWriteArrayList<String>()
        val logReport = TenantSessionGuard.warn
        TenantSessionGuard.warn = { reports += it }
        try {
            assertThat(call(dev, project = "web") { tasks.findByIssueKey("REQ-TENANT-1")?.issueKey }.read).isEqualTo("REQ-TENANT-1")
            assertThat(call(dev, project = "api") { tasks.findByIssueKey("REQ-TENANT-1") }.read).isNull()
        } finally {
            TenantSessionGuard.warn = logReport
        }
        assertThat(reports.filter { "TenantRequestIntegrationTest" in it }).isEmpty()
    }
}
