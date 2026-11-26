package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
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
import java.time.Instant
import java.util.UUID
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
 * The project a person opened last, end to end: a real server, real requests with access tokens.
 * Acme has two projects, web (the older) and api, and Globex one. Bea manages Acme, so she reaches both; Dana is a member
 * given web alone.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class LastProjectIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    private val boss = "last-project-boss@acme.example"
    private val dev = "last-project-dev@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()

    private val web get() = fixture.acmeWeb.projectId!!
    private val api get() = fixture.acmeApi.projectId!!
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "last-project")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss), fixture.acme.id!!, manager = true)
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        listOf(boss, dev).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a project the person reaches is remembered, and asking who one is says which`() {
        assertThat(remember(boss, api).statusCode()).isEqualTo(204)

        assertThat(users.findByEmail(boss)!!.lastProjectId).isEqualTo(api)
        assertThat(me(boss).path("lastProjectId").asText()).isEqualTo(api.toString())
    }

    @Test
    fun `a project out of reach is refused with its reason, and nothing is remembered`() {
        val notGiven = remember(dev, api)
        val foreign = remember(dev, fixture.globexWeb.projectId!!)

        assertThat(notGiven.statusCode()).isEqualTo(403)
        assertThat(notGiven.json().path("code").asText()).isEqualTo("NO_PROJECT_ACCESS")
        assertThat(foreign.statusCode()).isEqualTo(403)
        assertThat(foreign.json().path("code").asText()).isEqualTo("NO_PROJECT_ACCESS")
        assertThat(users.findByEmail(dev)!!.lastProjectId).isNull()
        assertThat(me(dev).path("lastProjectId").isNull).isTrue()
    }

    /** An archived project is gone from `membershipsOf` before `decide` ever sees it: the same refusal as one never given. */
    @Test
    fun `an archived project of the caller's own organization is refused, and nothing is remembered`() {
        projects.save(projects.findById(api).orElseThrow().apply { archivedAt = Instant.now() })

        val refused = remember(boss, api)

        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(refused.json().path("code").asText()).isEqualTo("NO_PROJECT_ACCESS")
        assertThat(users.findByEmail(boss)!!.lastProjectId).isNull()
        assertThat(me(boss).path("lastProjectId").isNull).isTrue()
    }

    /** Opening a project is no change to the person: the account's own record of its last change stays as it was. */
    @Test
    fun `remembering a project leaves the account's updated_at alone`() {
        val before = users.findByEmail(boss)!!.updatedAt

        remember(boss, web)

        assertThat(users.findByEmail(boss)!!.updatedAt).isEqualTo(before)
    }

    /**
     * `last_project_id` is mapped `insertable = false, updatable = false` (User.kt): a request that loaded the account
     * before the PUT and saves it after — for an unrelated change, as [com.synder.cruise.security.service.UserTokenService],
     * [com.synder.cruise.security.service.UserProfileService] and [com.synder.cruise.security.service.MemberService]
     * all do — must not carry its stale value back over the PUT's.
     */
    @Test
    fun `a stale save of the account, loaded before its last project was remembered, does not write it back`() {
        val stale = users.findByEmail(boss)!!

        remember(boss, api)
        stale.firstName = "Changed"
        users.save(stale)

        assertThat(users.findByEmail(boss)!!.lastProjectId).isEqualTo(api)
    }

    /** The fallback as a page's first request sees it: the last project while it is reached, else the oldest. */
    @Test
    fun `asking who one is with no project named answers the last project while it is reached, else the oldest`() {
        assertThat(me(boss).path("currentProjectId").asText()).describedAs("none opened yet: the oldest").isEqualTo(web.toString())

        remember(boss, api)
        assertThat(me(boss).path("currentProjectId").asText()).isEqualTo(api.toString())

        projects.save(projects.findById(api).orElseThrow().apply { archivedAt = Instant.now() })
        val archived = me(boss)
        assertThat(archived.path("currentProjectId").asText()).isEqualTo(web.toString())
        assertThat(archived.path("lastProjectId").asText()).describedAs("remembered as it was").isEqualTo(api.toString())
    }

    /**
     * Dana also manages Globex — a second membership the test writes. A
     * project of either organization is remembered, and asking who one is then runs in it.
     */
    @Test
    fun `a member of two organizations has a project of either remembered`() {
        TenancyMembers(members, projectMembers, roles).join(users.findByEmail(dev)!!, fixture.globex.id!!, manager = true)
        val globexWeb = fixture.globexWeb.projectId!!

        assertThat(remember(dev, globexWeb).statusCode()).isEqualTo(204)
        assertThat(users.findByEmail(dev)!!.lastProjectId).isEqualTo(globexWeb)
        assertThat(me(dev).path("currentProjectId").asText()).isEqualTo(globexWeb.toString())
        assertThat(remember(dev, web).statusCode()).isEqualTo(204)
        assertThat(me(dev).path("currentProjectId").asText()).isEqualTo(web.toString())
        assertThat(remember(dev, api).statusCode()).describedAs("still not given").isEqualTo(403)
    }

    /**
     * Opening a project remembers it twice — of all the person's organizations,
     * and of its own organization's membership, which the switcher opens. The other membership keeps its own, and `/me`
     * names each membership's while it is reached.
     */
    @Test
    fun `a project is remembered for the account and for its organization's membership, and the other membership keeps its own`() {
        TenancyMembers(members, projectMembers, roles).join(users.findByEmail(dev)!!, fixture.globex.id!!, manager = true)
        val globexWeb = fixture.globexWeb.projectId!!
        val devId = users.findByEmail(dev)!!.id!!

        assertThat(remember(dev, globexWeb).statusCode()).isEqualTo(204)
        assertThat(remember(dev, web).statusCode()).isEqualTo(204)

        assertThat(users.findByEmail(dev)!!.lastProjectId).isEqualTo(web)
        assertThat(members.findByOrgIdAndUserId(fixture.acme.id!!, devId)!!.lastProjectId).isEqualTo(web)
        assertThat(members.findByOrgIdAndUserId(fixture.globex.id!!, devId)!!.lastProjectId).describedAs("untouched").isEqualTo(globexWeb)
        val organizations = me(dev).path("organizations").associate { it.path("id").asText() to it.path("lastProjectId").asText() }
        assertThat(organizations).containsExactlyInAnyOrderEntriesOf(
            mapOf(fixture.acme.id.toString() to web.toString(), fixture.globex.id.toString() to globexWeb.toString()),
        )
    }

    @Test
    fun `a membership's last project out of reach is named as none`() {
        remember(boss, api)
        assertThat(
            me(boss)
                .path("organizations")
                .single()
                .path("lastProjectId")
                .asText(),
        ).isEqualTo(api.toString())

        projects.save(projects.findById(api).orElseThrow().apply { archivedAt = Instant.now() })

        assertThat(
            me(boss)
                .path("organizations")
                .single()
                .path("lastProjectId")
                .isNull,
        ).isTrue()
        assertThat(
            me(dev)
                .path("organizations")
                .single()
                .path("lastProjectId")
                .isNull,
        ).describedAs("none opened").isTrue()
    }

    @Test
    fun `a refused project is remembered for no membership either`() {
        remember(dev, api)

        assertThat(members.findByOrgIdAndUserId(fixture.acme.id!!, users.findByEmail(dev)!!.id!!)!!.lastProjectId).isNull()
    }

    @Test
    fun `a deleted project is forgotten, not refused`() {
        remember(boss, api)

        projects.deleteById(api)

        assertThat(users.findByEmail(boss)!!.lastProjectId).isNull()
        assertThat(members.findByOrgIdAndUserId(fixture.acme.id!!, users.findByEmail(boss)!!.id!!)!!.lastProjectId).isNull()
    }

    private fun user(email: String): User =
        users.save(User(email = email, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))))

    private fun remember(
        email: String,
        projectId: UUID,
    ) = call(email, "PUT", "/api/users/me/last-project", """{"projectId":"$projectId"}""")

    private fun me(email: String): JsonNode = call(email, "GET", "/api/auth/me").json()

    /** A call of [email]'s as the UI makes it before a project page names one: their token, no project named. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
