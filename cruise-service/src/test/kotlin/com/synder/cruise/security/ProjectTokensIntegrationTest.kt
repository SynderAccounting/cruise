package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserProjectTokenRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.GitHubTokenSource
import com.synder.cruise.security.service.UserTokenService
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * A person's GitHub token per project, end to end — a
 * token being one project's, with no account-level one to fall back on. Acme has web and api, Globex web, and
 * org C ops. Anya develops in Acme's web and api and manages Globex; org C is not hers.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class ProjectTokensIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var projectTokens: UserProjectTokenRepository

    @Autowired lateinit var userTokenService: UserTokenService

    @Autowired lateinit var dataSource: DataSource

    private val anya = "tokens-anya@acme.example"
    private val bea = "tokens-bea@acme.example"

    private lateinit var fixture: TenancyFixture
    private lateinit var orgC: Organization
    private lateinit var ops: Project
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val web get() = fixture.acmeWeb.projectId!!
    private val api get() = fixture.acmeApi.projectId!!
    private val globexWeb get() = fixture.globexWeb.projectId!!
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "project-tokens")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(anya, "Anya", "Example"), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER), api to setOf(Roles.DEVELOPER)))
        join.join(users.findByEmail(anya)!!, fixture.globex.id!!, manager = true)
        join.join(user(bea, "Bea", "Boss"), fixture.acme.id!!, manager = true)
        orgC = organizations.save(Organization(slug = "org-c-project-tokens", name = "Org C", status = OrganizationStatus.ACTIVE))
        ops = projects.save(Project(orgId = orgC.id!!, key = "ops", name = "Ops", storageKey = "org-c-project-tokens-ops"))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?, ?)", fixture.acme.id, fixture.globex.id, orgC.id)
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?)", anya, bea)
        listOf(anya, bea).forEach { users.findByEmail(it)?.let(users::delete) }
        organizations.deleteById(orgC.id!!)
        fixture.close()
    }

    /** Saved and cleared per project, listed with every project the person reaches, and the value never answered. */
    @Test
    fun `a token is saved for a project and cleared, listed per project, and never answered`() {
        val saved = call(anya, "PUT", "/api/users/me/tokens/projects/$web", """{"githubToken":"ghp_web"}""")

        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)
        assertThat(saved.body()).doesNotContain("ghp_web")
        val listed = call(anya, "GET", "/api/users/me/tokens").json()
        assertThat(listed.has("hasGithubToken")).describedAs("no account-level token").isFalse()
        assertThat(
            listed.path("projects").map {
                listOf(it.path("organizationSlug").asText(), it.path("projectKey").asText(), it.path("hasGithubToken").asText())
            },
        ).containsExactly(
            listOf(fixture.acme.slug, "web", "true"),
            listOf(fixture.acme.slug, "api", "false"),
            listOf(fixture.globex.slug, "web", "false"),
        )
        assertThat(
            listed.path("projects").first().let {
                listOf(it.path("projectId").asText(), it.path("organizationId").asText(), it.path("organizationName").asText())
            },
        ).isEqualTo(listOf(web.toString(), fixture.acme.id.toString(), "Acme"))
        val row = projectTokens.findByUserIdAndProjectId(idOf(anya), web)!!
        assertThat(row.githubToken).isNotEqualTo("ghp_web")

        assertThat(userTokenService.githubTokenFor(anya, web)).isEqualTo("ghp_web")
        assertThat(userTokenService.githubTokenFor(anya, api)).describedAs("a project with none: the portal's token, not hers").isNull()
        assertThat(userTokenService.githubTokenFor(anya, null)).isNull()
        assertThat(userTokenService.tokenSourceFor(anya, web)).isEqualTo(GitHubTokenSource.PROJECT)
        assertThat(userTokenService.tokenSourceFor(anya, api)).isEqualTo(GitHubTokenSource.NONE)
        assertThat(userTokenService.tokenSourceFor(bea, web)).isEqualTo(GitHubTokenSource.NONE)
        assertThat(audit()).containsExactly("GitHub token for Web saved")

        assertThat(call(anya, "PUT", "/api/users/me/tokens/projects/$web", """{"githubToken":"  "}""").statusCode()).isEqualTo(200)
        assertThat(projectTokens.findByUserIdAndProjectId(idOf(anya), web)).isNull()
        assertThat(userTokenService.githubTokenFor(anya, web)).isNull()
        assertThat(audit()).containsExactly("GitHub token for Web saved", "GitHub token for Web cleared")
    }

    /**
     * Second security review: a person's token reaches GitHub's hosts only. A project whose GitHub address is the
     * organization's own server runs under the organization's token, and a token is not even tried there.
     */
    @Test
    fun `a person's token is not used where the project's GitHub address is a host the platform does not list`() {
        call(anya, "PUT", "/api/users/me/tokens/projects/$web", """{"githubToken":"ghp_web"}""")
        call(anya, "PUT", "/api/users/me/tokens/projects/$api", """{"githubToken":"ghp_api"}""")
        val git = json.readTree(ExampleSources.values.getValue(SourceSettingKeys.GIT)) as ObjectNode
        git.put("apiUrl", "https://git.acme.example/api/v3")
        val saved =
            call(
                bea,
                "PUT",
                "/api/settings/entries/sources.git?level=PROJECT",
                json.writeValueAsString(mapOf("value" to json.writeValueAsString(git), "category" to "DELIVERY_SETTING", "encrypted" to false)),
                project = "web",
            )
        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)

        assertThat(userTokenService.githubTokenFor(anya, web)).describedAs("web names Acme's own server").isNull()
        assertThat(userTokenService.githubTokenFor(anya, api)).describedAs("api still names GitHub").isEqualTo("ghp_api")
        val tried = call(anya, "POST", "/api/users/me/tokens/test/github", """{"projectId":"$web","token":"ghp_tried"}""")
        assertThat(tried.statusCode()).isEqualTo(400)
        assertThat(tried.json().path("message").asText()).contains("git.acme.example").contains("not a GitHub host the platform lets")
    }

    /** No account-level token and no personal Jira credentials: their endpoints are gone. */
    @Test
    fun `the account-level token and the personal Jira credentials have no endpoint any more`() {
        assertThat(call(anya, "PUT", "/api/users/me/tokens", """{"githubToken":"ghp_account"}""").statusCode()).isIn(404, 405)
        assertThat(call(anya, "POST", "/api/users/me/tokens/test").statusCode()).isIn(404, 405)
        assertThat(call(anya, "POST", "/api/users/me/tokens/test/jira", """{"email":"anya@acme.example","token":"x"}""").statusCode()).isIn(404, 405)

        val untested = call(anya, "POST", "/api/users/me/tokens/test/github", """{"token":"ghp_x"}""")
        assertThat(untested.statusCode()).describedAs("a token is tested for a project, named").isEqualTo(400)
        assertThat(untested.json().path("message").asText()).contains("Name the project")
    }

    /** One token for several projects at once — all of them or none. */
    @Test
    fun `one token is saved for several projects at once, all of them or none`() {
        val refused = call(anya, "PUT", "/api/users/me/tokens/projects", """{"projectIds":["$web","${ops.id}"],"githubToken":"ghp_both"}""")

        assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(404)
        assertThat(refused.json().path("message").asText()).contains(ops.id.toString())
        assertThat(projectTokens.findProjectIdsByUserId(idOf(anya))).describedAs("not even web's").isEmpty()
        assertThat(call(anya, "PUT", "/api/users/me/tokens/projects", """{"projectIds":[],"githubToken":"ghp_both"}""").statusCode()).isEqualTo(400)
        assertThat(call(anya, "PUT", "/api/users/me/tokens/projects", """{"projectIds":["$web"],"githubToken":" "}""").statusCode()).isEqualTo(400)

        val saved = call(anya, "PUT", "/api/users/me/tokens/projects", """{"projectIds":["$web","$globexWeb"],"githubToken":"ghp_both"}""")

        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)
        assertThat(saved.body()).doesNotContain("ghp_both")
        assertThat(
            saved
                .json()
                .path("projects")
                .filter { it.path("hasGithubToken").asBoolean() }
                .map { it.path("projectId").asText() },
        ).containsExactlyInAnyOrder(web.toString(), globexWeb.toString())
        assertThat(userTokenService.githubTokenFor(anya, web)).isEqualTo("ghp_both")
        assertThat(userTokenService.githubTokenFor(anya, globexWeb)).isEqualTo("ghp_both")
        assertThat(userTokenService.githubTokenFor(anya, api)).isNull()
        assertThat(audit()).containsExactly("GitHub token for Web saved")
    }

    /** A project the person does not reach is not found, for a token and for its test alike. */
    @Test
    fun `a project the person does not reach is not found`() {
        for (project in listOf(ops.id!!, UUID.randomUUID())) {
            assertThat(call(anya, "PUT", "/api/users/me/tokens/projects/$project", """{"githubToken":"ghp_x"}""").statusCode()).isEqualTo(404)
            assertThat(call(anya, "POST", "/api/users/me/tokens/test/github", """{"projectId":"$project"}""").statusCode()).isEqualTo(404)
        }
        assertThat(projectTokens.findProjectIdsByUserId(idOf(anya))).isEmpty()

        val untested = call(bea, "POST", "/api/users/me/tokens/test/github", """{"projectId":"$web"}""")
        assertThat(untested.statusCode()).isEqualTo(200)
        assertThat(untested.json().path("status").asText()).describedAs("no token for web").isEqualTo("NOT_CONFIGURED")
    }

    /** Leaving an organization deletes its project tokens and keeps the others; a deleted project's go with it. */
    @Test
    fun `leaving an organization deletes its project tokens, keeps the others, and a deleted project's go with it`() {
        put(anya, web, "ghp_web")
        put(anya, api, "ghp_api")
        put(anya, globexWeb, "ghp_globex")

        val left = call(anya, "DELETE", "/api/org/membership", headers = arrayOf("X-Cruise-Org" to fixture.acme.id.toString()))

        assertThat(left.statusCode()).describedAs(left.body()).isEqualTo(204)
        assertThat(projectTokens.findProjectIdsByUserId(idOf(anya))).containsExactly(globexWeb)

        projects.deleteById(globexWeb)
        assertThat(projectTokens.findProjectIdsByUserId(idOf(anya))).isEmpty()
    }

    /** Removing a person deletes their tokens of the organization's projects; deleting the account deletes all. */
    @Test
    fun `removal deletes the organization's project tokens, and the account's deletion all of them`() {
        put(anya, web, "ghp_web")
        put(anya, globexWeb, "ghp_globex")

        val removed = call(bea, "DELETE", "/api/org/members/${idOf(anya)}")

        assertThat(removed.statusCode()).describedAs(removed.body()).isIn(200, 204)
        assertThat(projectTokens.findProjectIdsByUserId(idOf(anya))).containsExactly(globexWeb)
        val id = idOf(anya)
        jdbc.update("DELETE FROM audit_logs WHERE username = ?", anya)
        users.delete(users.findByEmail(anya)!!)
        assertThat(projectTokens.findProjectIdsByUserId(id)).isEmpty()
    }

    /** The Members page and a project's People page say per project whether a token would act for the person there. */
    @Test
    fun `the members and people pages say per project whether a token would act there`() {
        put(anya, web, "ghp_web")

        val member = call(bea, "GET", "/api/org/members").json().path("members").single { it.path("email").asText() == anya }
        val webPeople = call(bea, "GET", "/api/project/people", project = web.toString()).json()
        val apiPeople = call(bea, "GET", "/api/project/people", project = api.toString()).json()

        assertThat(member.has("hasGithubToken")).describedAs("no account-level token").isFalse()
        assertThat(member.path("projects").associate { it.path("projectId").asText() to it.path("hasGithubToken").asBoolean() })
            .containsExactlyInAnyOrderEntriesOf(mapOf(web.toString() to true, api.toString() to false))
        assertThat(
            webPeople
                .path("people")
                .single { it.path("email").asText() == anya }
                .path("hasGithubToken")
                .asBoolean(),
        ).isTrue()
        assertThat(
            apiPeople
                .path("people")
                .single { it.path("email").asText() == anya }
                .path("hasGithubToken")
                .asBoolean(),
        ).isFalse()
    }

    /**
     * Two first saves of one person's token for a project at once — two tabs, a double click — both succeed and leave one
     * row, holding one of the two values: never a unique-key error. Several rounds, each from no row, so the two meet.
     */
    @Test
    fun `two first saves of a project token at once both succeed and leave one row`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(ROUNDS) { round ->
                val values = listOf("ghp_one_$round", "ghp_two_$round")
                val start = CountDownLatch(1)
                val saves =
                    values.map { value ->
                        pool.submit(
                            Callable {
                                start.await()
                                runCatching { userTokenService.setProjectToken(anya, web, value) }.exceptionOrNull()
                            },
                        )
                    }
                start.countDown()

                assertThat(saves.mapNotNull { it.get(30, TimeUnit.SECONDS) }).describedAs("round $round").isEmpty()
                assertThat(projectTokens.findProjectIdsByUserId(idOf(anya))).containsExactly(web)
                assertThat(userTokenService.githubTokenFor(anya, web)).isIn(values)
                userTokenService.setProjectToken(anya, web, "")
            }
        } finally {
            pool.shutdownNow()
        }
        assertThat(projectTokens.findProjectIdsByUserId(idOf(anya))).isEmpty()
    }

    private fun put(
        email: String,
        projectId: UUID,
        token: String,
    ) = assertThat(call(email, "PUT", "/api/users/me/tokens/projects/$projectId", """{"githubToken":"$token"}""").statusCode()).isEqualTo(200)

    /** The summaries of Acme's token audit rows, oldest first. */
    private fun audit(): List<String> =
        jdbc
            .queryForList(
                "SELECT details FROM audit_logs WHERE org_id = ? AND project_id = ? AND module = 'tokens' ORDER BY timestamp",
                String::class.java,
                fixture.acme.id,
                web,
            ).map { json.readTree(it).path("summary").asText() }

    private fun idOf(email: String): UUID = users.findByEmail(email)!!.id!!

    private fun user(
        email: String,
        first: String,
        last: String,
    ): User =
        users.save(
            User(
                email = email,
                firstName = first,
                lastName = last,
                authProvider = AuthProvider.GOOGLE,
                roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
            ),
        )

    /** A call of [email]'s, in [project] (its id or key) when one is named, with [headers]. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        project: String? = null,
        headers: Array<Pair<String, String>> = emptyArray(),
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        project?.let { request.header("X-Cruise-Project", it) }
        headers.forEach { (name, value) -> request.header(name, value) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private companion object {
        /** How many times two first saves race in [`two first saves of a project token at once both succeed and leave one row`]. */
        const val ROUNDS = 10
    }
}
