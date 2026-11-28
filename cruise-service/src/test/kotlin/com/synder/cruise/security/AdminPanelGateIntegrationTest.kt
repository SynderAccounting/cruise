package com.synder.cruise.security

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.test.context.ActiveProfiles
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping

/**
 * The platform admin panel's gate: every endpoint under `/api/admin/` is a platform ADMIN's alone — 401
 * signed out, 403 for a MANAGER who is no ADMIN — and answers an ADMIN in no organization and one whose organization is
 * suspended. Every handler there carries the class-level `hasRole('ADMIN')` besides the path rule, so a future endpoint
 * can't forget it. The context is AdminOrganizationsIntegrationTest's: a real port, no new context.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminPanelGateIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    lateinit var handlerMapping: RequestMappingHandlerMapping

    private val loner = "admin-gate-loner@platform.example"
    private val suspended = "admin-gate-suspended@globex.example"
    private val manager = "admin-gate-manager@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-gate")
        val join = TenancyMembers(members, projectMembers, roles)
        user(loner, Roles.ADMIN)
        join.join(user(suspended, Roles.ADMIN), fixture.globex.id!!, manager = true)
        join.join(user(manager), fixture.acme.id!!, manager = true)
        organizations.save(fixture.globex.apply { status = OrganizationStatus.SUSPENDED })
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?)", loner, suspended, manager)
        listOf(loner, suspended, manager).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `every handler under api admin carries the class-level ADMIN rule, and none a rule of its own that differs`() {
        val adminHandlers =
            handlerMapping.handlerMethods.filterKeys { info ->
                info.patternValues.any { it == "/api/admin" || it.startsWith("/api/admin/") }
            }

        assertThat(adminHandlers).describedAs("the admin panel's endpoints").isNotEmpty()
        adminHandlers.values.map { it.beanType }.distinct().forEach { type ->
            val rule = AnnotatedElementUtils.findMergedAnnotation(type, PreAuthorize::class.java)?.value
            assertThat(rule).describedAs("${type.simpleName}'s class-level @PreAuthorize").isEqualTo("hasRole('ADMIN')")
        }
        // A handler's own rule replaces its class's: "permitAll()" there would open it to anyone the path rule lets by.
        adminHandlers.values.forEach { handler ->
            val own = AnnotatedElementUtils.findMergedAnnotation(handler.method, PreAuthorize::class.java)?.value
            assertThat(own).describedAs("${handler.beanType.simpleName}.${handler.method.name}'s own @PreAuthorize").isIn(null, "hasRole('ADMIN')")
        }
        assertThat(adminHandlers.values.map { it.beanType.simpleName }.toSet()).contains(*NEW_CONTROLLERS)
    }

    @Test
    fun `the new endpoints refuse the signed-out and a manager, and answer an admin in no organization or a suspended one`() {
        for ((method, path, body) in endpoints()) {
            assertThat(call(null, method, path, body).statusCode()).describedAs("$method $path signed out").isEqualTo(401)
            assertThat(call(manager, method, path, body).statusCode()).describedAs("$method $path as a manager").isEqualTo(403)
        }
        for ((method, path, body) in endpoints().filter { it.answered }) {
            for (admin in listOf(loner, suspended)) {
                val response = call(admin, method, path, body)
                assertThat(response.statusCode()).describedAs("$method $path as $admin: ${response.body()}").isBetween(200, 299)
            }
        }
    }

    /** An admin-panel endpoint, with a body where it takes one; [answered]: a read every admin gets a 2xx from. */
    private data class Endpoint(
        val method: String,
        val path: String,
        val body: String? = null,
        val answered: Boolean = false,
    )

    private fun endpoints(): List<Endpoint> =
        listOf(
            Endpoint("GET", "/api/admin/audit", answered = true),
            Endpoint("GET", "/api/admin/audit?organization=${fixture.globex.id}&outcome=FAILURE", answered = true),
            Endpoint("GET", "/api/admin/settings", answered = true),
            Endpoint("GET", "/api/admin/people", answered = true),
            Endpoint("GET", "/api/admin/people?q=admin-gate&org=none&admins=true&disabled=true", answered = true),
            Endpoint("PUT", "/api/admin/people/${UUID.randomUUID()}/enabled", """{"enabled":false}"""),
            Endpoint("PUT", "/api/admin/people/${UUID.randomUUID()}/platform-admin", """{"admin":true,"confirm":"x@y.z"}"""),
            Endpoint("DELETE", "/api/admin/people/${UUID.randomUUID()}?confirm=x@y.z"),
            Endpoint("GET", "/api/admin/organizations/${fixture.acme.id}", answered = true),
            Endpoint("GET", "/api/admin/organizations/${fixture.acme.id}/projects/${fixture.acmeWeb.projectId}/deletion", answered = true),
            Endpoint("DELETE", "/api/admin/organizations/${fixture.acme.id}/projects/${fixture.acmeWeb.projectId}?confirm=web"),
            Endpoint("PUT", "/api/admin/settings/entries/delivery.git-timeout-minutes", """{"value":"9"}"""),
            Endpoint("PUT", "/api/admin/settings/rows/${UUID.randomUUID()}", """{"value":"9"}"""),
        )

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = "Gate", lastName = "Keeper", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun call(
        email: String?,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        email?.let { request.header("Authorization", "Bearer ${tokens.accessTokenOf(it, users)}") }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private companion object {
        /** The controllers under `/api/admin/`. */
        val NEW_CONTROLLERS = arrayOf("AdminAuditController", "AdminSettingsController", "AdminPeopleController")
    }
}
