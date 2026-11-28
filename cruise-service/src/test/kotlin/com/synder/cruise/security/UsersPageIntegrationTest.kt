package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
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
 * The profile popup as today's team uses it, over HTTP, from people as the baseline left them: a former
 * ADMIN who manages the seed organization and a developer, both with their old roles still on their accounts — and the old Users
 * page's API, which is gone.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class UsersPageIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    private val boss = "users-page-boss@acme.example"
    private val dev = "users-page-dev@acme.example"
    private val newcomer = "users-page-newcomer@acme.example"

    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()

    @BeforeEach
    fun setUp() {
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss, Roles.ADMIN, Roles.USER, Roles.LEAD), SeedTenancy.ORG_ID, manager = true, projects = inSeedProject(Roles.LEAD))
        join.join(user(dev, Roles.USER, Roles.DEVELOPER), SeedTenancy.ORG_ID, projects = inSeedProject(Roles.DEVELOPER))
    }

    @AfterEach
    fun tearDown() {
        listOf(boss, dev, newcomer).forEach { users.findByEmail(it)?.let(users::delete) }
    }

    private fun inSeedProject(vararg names: String) = mapOf(SeedTenancy.PROJECT_ID to names.toSet())

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val user = User(email = email, authProvider = AuthProvider.GOOGLE)
        onAccount.forEach { user.roles.add(requireNotNull(roles.findByName(it))) }
        return users.save(user)
    }

    /** A call of [email]'s, as the UI makes it: their token, no project named. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun JsonNode.roles(): List<String> = path("roles").map { it.asText() }

    private fun accountRoles(email: String): List<String> = users.findByEmail(email)!!.roles.map { it.name }

    /**
     * The old Users page's API is gone: people join through invitations, a manager edits them on Members, and
     * only a platform admin deletes an account. Nothing it asked for happens; the profile's own `/api/users/me/` stays.
     */
    @Test
    fun `the old users API is gone, and nothing it asks for happens`() {
        val devId = users.findByEmail(dev)!!.id!!

        val answers =
            listOf(
                call(boss, "GET", "/api/users"),
                call(boss, "POST", "/api/users", """{"email":"$newcomer","roles":["USER","DEVELOPER"]}"""),
                call(boss, "GET", "/api/users/$devId"),
                call(boss, "PUT", "/api/users/$devId", """{"roles":["MANAGER"]}"""),
                call(boss, "DELETE", "/api/users/$devId"),
            )

        answers.forEach { assertThat(it.statusCode()).describedAs(it.request().method() + " " + it.uri()).isIn(404, 405) }
        assertThat(users.findByEmail(newcomer)).isNull()
        assertThat(users.findByEmail(dev)).isNotNull()
        assertThat(accountRoles(dev)).doesNotContain(Roles.MANAGER)
        assertThat(call(dev, "GET", "/api/users/me/profile").statusCode()).isEqualTo(200)
    }

    /** Nobody picks a role for themselves any more: the `role` an old client still sends is ignored, and the name is saved. */
    @Test
    fun `a role an old client sends with the profile changes nothing`() {
        for (role in listOf(Roles.QA, Roles.PROJECT_MANAGER, Roles.LEAD)) {
            val saved = call(dev, "PUT", "/api/users/me/profile", """{"firstName":"Dev","role":"$role"}""")
            assertThat(saved.statusCode()).describedAs("$role: ${saved.body()}").isEqualTo(200)
            assertThat(saved.json().roles()).describedAs(role).containsExactlyInAnyOrder(Roles.USER, Roles.DEVELOPER)
        }

        assertThat(call(dev, "GET", "/api/auth/me").json().roles()).containsExactlyInAnyOrder(Roles.USER, Roles.DEVELOPER)
        assertThat(users.findByEmail(dev)!!.firstName).isEqualTo("Dev")
    }
}
