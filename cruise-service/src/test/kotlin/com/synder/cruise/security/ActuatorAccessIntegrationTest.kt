package com.synder.cruise.security

import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles

/**
 * Of the actuator, only the health check answers without a sign-in — the compose healthchecks and the deploy
 * wait on it. The server's metrics and its build information are a platform ADMIN's: a session on the server reaches the
 * service directly, past nginx, which refused them already. Signed out they are 401, to a member who is no ADMIN 403.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class ActuatorAccessIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    private val admin = "actuator-admin@platform.example"
    private val manager = "actuator-manager@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "actuator")
        user(admin, Roles.ADMIN)
        TenancyMembers(members, projectMembers, roles).join(user(manager), fixture.acme.id!!, manager = true)
    }

    @AfterEach
    fun tearDown() {
        listOf(admin, manager).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `the health check answers anyone, signed in or not`() {
        for (who in listOf(null, manager, admin)) {
            val response = get(who, "/actuator/health")
            assertThat(response.statusCode()).describedAs("health as ${who ?: "nobody signed in"}: ${response.body()}").isEqualTo(200)
            assertThat(response.body()).contains("\"status\"")
        }
    }

    @Test
    fun `metrics and info refuse the signed-out and a member who is no admin, and answer a platform admin`() {
        for (path in listOf("/actuator/metrics", "/actuator/info", "/actuator/metrics/jvm.memory.used")) {
            assertThat(get(null, path).statusCode()).describedAs("$path signed out").isEqualTo(401)
            assertThat(get(manager, path).statusCode()).describedAs("$path as a manager").isEqualTo(403)
            assertThat(get(admin, path).statusCode()).describedAs("$path as a platform admin").isEqualTo(200)
        }
    }

    @Test
    fun `no other path under the actuator is open either`() {
        assertThat(get(null, "/actuator").statusCode()).isEqualTo(401)
        assertThat(get(null, "/actuator/env").statusCode()).isEqualTo(401)
    }

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = "Actuator", lastName = "Reader", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun get(
        email: String?,
        path: String,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI("$base$path")).GET()
        email?.let { request.header("Authorization", "Bearer ${tokens.accessTokenOf(it, users)}") }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
