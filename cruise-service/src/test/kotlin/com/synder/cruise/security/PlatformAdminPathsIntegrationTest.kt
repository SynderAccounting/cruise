package com.synder.cruise.security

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
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import jakarta.servlet.http.HttpServlet
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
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
 * The platform's administration: everything under `/api/admin/` is a platform ADMIN's alone, whatever
 * organization they are in and whatever its state, and runs as nobody with the account's platform roles. Its first endpoint
 * arrives in 6a-2; the rule is the security chain's, so a stub endpoint behind the chain stands in for it, as in
 * TenantRequestIntegrationTest.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class PlatformAdminPathsIntegrationTest {
    @Autowired lateinit var securityFilterChain: FilterChainProxy

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    private lateinit var fixture: TenancyFixture
    private val admin = "admin-paths-admin@acme.example"
    private val manager = "admin-paths-manager@acme.example"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-paths")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(admin, Roles.USER, Roles.ADMIN), fixture.acme.id!!, manager = true)
        join.join(user(manager, Roles.USER), SeedTenancy.ORG_ID, manager = true, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
    }

    @AfterEach
    fun tearDown() {
        listOf(admin, manager).forEach { users.findByEmail(it)?.let(users::delete) }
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
        val reached: Boolean,
        val tenant: Tenant?,
        val nobody: Boolean,
        val roles: Set<String>,
    )

    /** A GET of [path] as [email] — or nobody signed in — through the security filter chain, to a stub endpoint. */
    private fun get(
        path: String,
        email: String?,
    ): Outcome {
        val request =
            MockHttpServletRequest("GET", path).apply {
                // As Tomcat hands a request over: the URI as it was sent, the servlet path decoded — what the firewall checks.
                servletPath = URLDecoder.decode(path, StandardCharsets.UTF_8)
                email?.let { addHeader("Authorization", "Bearer ${tokens.accessTokenOf(it, users)}") }
            }
        val response = MockHttpServletResponse()
        var reached = false
        var tenant: Tenant? = null
        var nobody = false
        var held = emptySet<String>()
        val endpoint =
            object : HttpServlet() {
                override fun service(
                    req: HttpServletRequest,
                    res: HttpServletResponse,
                ) {
                    reached = true
                    tenant = TenantContext.get()
                    nobody = TenantContext.isNobody()
                    held =
                        SecurityContextHolder
                            .getContext()
                            .authentication
                            ?.authorities
                            ?.mapNotNull { it.authority }
                            ?.toSet()
                            .orEmpty()
                    res.status = 200
                }
            }
        securityFilterChain.doFilter(request, response, MockFilterChain(endpoint))
        return Outcome(response.status, reached, tenant, nobody, held)
    }

    @Test
    fun `a platform admin reaches the administration as nobody, with the account's platform roles`() {
        val outcome = get("/api/admin/organizations", admin)

        assertThat(outcome.status).isEqualTo(200)
        assertThat(outcome.reached).isTrue()
        assertThat(outcome.tenant).isNull()
        assertThat(outcome.nobody).isTrue()
        assertThat(outcome.roles).containsExactlyInAnyOrder("ROLE_USER", "ROLE_ADMIN")
    }

    /**
     * The administration is every path the security rule gives it: `/api/admin` itself, and a spelling with an encoded
     * letter, which the firewall lets through and the rule reads decoded, are a platform admin's alone, and run as nobody.
     */
    @Test
    fun `the administration's bare path and an encoded spelling of it are a platform admin's alone, as nobody`() {
        for (path in listOf("/api/admin", "/api/%61dmin/organizations")) {
            val outcome = get(path, admin)

            assertThat(outcome.status).describedAs(path).isEqualTo(200)
            assertThat(outcome.tenant).describedAs(path).isNull()
            assertThat(outcome.nobody).describedAs(path).isTrue()
            assertThat(outcome.roles).describedAs(path).containsExactlyInAnyOrder("ROLE_USER", "ROLE_ADMIN")
            assertThat(get(path, manager).status).describedAs(path).isEqualTo(403)
        }
    }

    /** Suspending the organization a platform admin is in must not lock the platform's administration. */
    @Test
    fun `a platform admin whose organization is suspended still reaches the administration`() {
        fixture.acme.status = OrganizationStatus.SUSPENDED
        organizations.save(fixture.acme)

        assertThat(get("/api/admin/organizations", admin).status).isEqualTo(200)
        assertThat(get("/api/delivery/page", admin).status).describedAs("everything else stays refused").isEqualTo(403)
    }

    @Test
    fun `a manager who is no platform admin is refused the administration, and nobody signed in is asked to sign in`() {
        val managerOutcome = get("/api/admin/organizations", manager)
        val anonymous = get("/api/admin/organizations", null)

        assertThat(managerOutcome.status).isEqualTo(403)
        assertThat(managerOutcome.reached).isFalse()
        assertThat(anonymous.status).isEqualTo(401)
        assertThat(anonymous.reached).isFalse()
        assertThat(get("/api/delivery/page", manager).status).describedAs("the manager's own pages are as before").isEqualTo(200)
    }
}
