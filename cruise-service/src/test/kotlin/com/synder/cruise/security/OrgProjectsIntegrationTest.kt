package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.ProjectKeys
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The Projects API end to end: a real server, real requests with access tokens. Acme (slug
 * `acme-org-projects`) has web and api, Globex web. Bea manages Acme; Dana is a member given web as a DEVELOPER; Ada is a
 * platform admin in Acme who manages nothing; Otto is Globex's. The repositories' base is a temporary directory.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class OrgProjectsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var audit: AuditLogRepository

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private val boss = "projects-boss@acme.example"
    private val dev = "projects-dev@acme.example"
    private val admin = "projects-admin@acme.example"
    private val outsider = "projects-outsider@globex.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private var reposBasePath: String? = null

    private val web get() = fixture.acmeWeb.projectId!!
    private val api get() = fixture.acmeApi.projectId!!
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "org-projects")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss, "Bea", "Boss"), fixture.acme.id!!, manager = true)
        join.join(user(dev, "Dana", "Lee"), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        join.join(user(admin, "Ada", "Admin", Roles.ADMIN), fixture.acme.id!!)
        join.join(user(outsider, "Otto", "Out"), fixture.globex.id!!, projects = mapOf(fixture.globexWeb.projectId!! to setOf(Roles.QA)))
        reposBasePath = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        pointTheRepositoriesAt(repos.absolutePath)
    }

    @AfterEach
    fun tearDown() {
        pointTheRepositoriesAt(reposBasePath)
        // The audit rows these requests wrote name Acme: deleting Acme would leave them with no organization.
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        listOf(boss, dev, admin, outsider).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a manager lists the organization's projects with their people and tasks, archived ones included`() {
        task(fixture.acmeWeb, "PRJ-1")
        task(fixture.acmeWeb, "PRJ-2", DeliveryPhase.DONE)
        assertThat(call(boss, "PATCH", "/api/org/projects/$api", """{"archived":true}""").statusCode()).isEqualTo(200)

        val response = call(boss, "GET", "/api/org/projects")

        assertThat(response.statusCode()).isEqualTo(200)
        val listed = response.json()
        assertThat(listed.map { it.path("key").asText() }).containsExactly("web", "api")
        val (webRow, apiRow) = listed.toList()
        assertThat(webRow.path("members").asInt()).describedAs("Bea, who manages Acme, and Dana").isEqualTo(2)
        assertThat(webRow.path("tasksInProgress").asInt()).isEqualTo(1)
        assertThat(webRow.path("status").asText()).isEqualTo("ACTIVE")
        assertThat(webRow.path("archivedAt").isNull).isTrue()
        assertThat(apiRow.path("members").asInt()).isEqualTo(1)
        assertThat(apiRow.path("tasksInProgress").asInt()).isEqualTo(0)
        assertThat(apiRow.path("status").asText()).isEqualTo("ARCHIVED")
        assertThat(apiRow.path("archivedBy").asText()).isEqualTo("Bea Boss")
        assertThat(apiRow.path("archivedAt").isNull).isFalse()
    }

    @Test
    fun `a manager makes a project, reaches it at once, and a member does not until given it`() {
        val response = call(boss, "POST", "/api/org/projects", """{"name":"QA Automation","key":"qa-automation"}""")

        assertThat(response.statusCode()).isEqualTo(201)
        val made = response.json()
        assertThat(made.path("key").asText()).isEqualTo("qa-automation")
        assertThat(made.path("name").asText()).isEqualTo("QA Automation")
        assertThat(made.path("status").asText()).isEqualTo("NEW")
        assertThat(made.path("createdBy").asText()).isEqualTo("Bea Boss")
        assertThat(made.path("members").asInt()).isEqualTo(1)
        assertThat(made.path("directoryProblem").isNull).isTrue()
        assertThat(File(repos, ".projects/acme-org-projects-qa-automation")).isDirectory()
        assertThat(projectKeys(boss)).contains("qa-automation")
        assertThat(projectKeys(dev)).containsExactly("web")
        assertThat(
            audit
                .findFiltered(boss, "projects", "create-project", fixture.acme.id, PageRequest.of(0, 1))
                .content
                .single()
                .details,
        ).contains("Created QA Automation (qa-automation)")
    }

    @Test
    fun `a malformed key is a 400 and a taken one a 409, each with its reason`() {
        val malformed = call(boss, "POST", "/api/org/projects", """{"name":"QA","key":"QA"}""")
        val taken = call(boss, "POST", "/api/org/projects", """{"name":"Web again","key":"web"}""")
        val nameless = call(boss, "POST", "/api/org/projects", """{"name":" ","key":"nameless"}""")

        assertThat(malformed.statusCode()).isEqualTo(400)
        assertThat(malformed.json().path("message").asText()).isEqualTo(ProjectKeys.FORMAT_PROBLEM)
        assertThat(taken.statusCode()).isEqualTo(409)
        assertThat(taken.json().path("message").asText()).isEqualTo("Another project of this organization has the key 'web'")
        assertThat(nameless.statusCode()).isEqualTo(400)
    }

    @Test
    fun `archiving closes the project's pages, says who did it, and restoring opens them again`() {
        val archived = call(boss, "PATCH", "/api/org/projects/$web", """{"archived":true}""")

        assertThat(archived.statusCode()).isEqualTo(200)
        assertThat(archived.json().path("status").asText()).isEqualTo("ARCHIVED")
        assertThat(archived.json().path("archivedBy").asText()).isEqualTo("Bea Boss")
        assertThat(call(dev, "GET", "/api/org", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(boss, "GET", "/api/org", project = "web").statusCode()).isEqualTo(403)
        assertThat(projectKeys(boss)).containsExactly("api")

        val restored = call(boss, "PATCH", "/api/org/projects/$web", """{"archived":false}""")

        assertThat(restored.statusCode()).isEqualTo(200)
        assertThat(restored.json().path("status").asText()).isEqualTo("NEW")
        assertThat(restored.json().path("archivedBy").isNull).isTrue()
        assertThat(call(dev, "GET", "/api/org", project = "web").statusCode()).isEqualTo(200)
    }

    @Test
    fun `a project with a running session and the last project are not archived, with the reason`() {
        task(fixture.acmeWeb, "PRJ-3", status = PhaseStatus.RUNNING)

        val running = call(boss, "PATCH", "/api/org/projects/$web", """{"archived":true}""")
        assertThat(call(boss, "PATCH", "/api/org/projects/$api", """{"archived":true}""").statusCode()).isEqualTo(200)
        TenantContext.run(fixture.acmeWeb) { tasks.deleteAll() }
        val last = call(boss, "PATCH", "/api/org/projects/$web", """{"archived":true}""")

        assertThat(running.statusCode()).isEqualTo(409)
        assertThat(running.json().path("message").asText()).isEqualTo("Stop the running session of Web first")
        assertThat(last.statusCode()).isEqualTo(409)
        assertThat(last.json().path("message").asText()).isEqualTo("Web is the last project of Acme: an organization keeps one at least")
    }

    @Test
    fun `a rename keeps the key, and one change at a time`() {
        val renamed = call(boss, "PATCH", "/api/org/projects/$api", """{"name":"Public API"}""")
        val both = call(boss, "PATCH", "/api/org/projects/$api", """{"name":"API","archived":true}""")
        val nothing = call(boss, "PATCH", "/api/org/projects/$api", "{}")

        assertThat(renamed.statusCode()).isEqualTo(200)
        assertThat(renamed.json().path("name").asText()).isEqualTo("Public API")
        assertThat(renamed.json().path("key").asText()).isEqualTo("api")
        assertThat(both.statusCode()).isEqualTo(400)
        assertThat(nothing.statusCode()).isEqualTo(400)
        assertThat(projects.findById(api).orElseThrow().archivedAt).isNull()
    }

    @Test
    fun `only the organization's managers use it, another organization's project is not found, and the page is announced`() {
        assertThat(call(dev, "GET", "/api/org/projects").statusCode()).isEqualTo(403)
        assertThat(call(admin, "GET", "/api/org/projects").statusCode()).describedAs("a platform admin who manages nothing").isEqualTo(403)
        assertThat(call(outsider, "GET", "/api/org/projects").statusCode()).isEqualTo(403)
        assertThat(call(dev, "POST", "/api/org/projects", """{"name":"Mine","key":"mine"}""").statusCode()).isEqualTo(403)
        assertThat(
            call(boss, "PATCH", "/api/org/projects/${fixture.globexWeb.projectId}", """{"archived":true}""").statusCode(),
        ).isEqualTo(404)
        assertThat(projects.findById(fixture.globexWeb.projectId!!).orElseThrow().archivedAt).isNull()
        assertThat(
            call(dev, "GET", "/api/org")
                .json()
                .path("capabilities")
                .path("projects")
                .asBoolean(),
        ).isTrue()
    }

    private fun user(
        email: String,
        first: String,
        last: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = first, lastName = last, authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun task(
        tenant: Tenant,
        issueKey: String,
        phase: DeliveryPhase = DeliveryPhase.RESEARCH,
        status: PhaseStatus = PhaseStatus.PENDING,
    ) = TenantContext.run(tenant) {
        tasks.save(
            DeliveryTask(issueKey = issueKey).apply {
                this.phase = phase
                phaseStatus = status
            },
        )
    }

    /** The keys of the projects [email] can open, as `/api/auth/me` lists them. */
    private fun projectKeys(email: String): List<String> = call(email, "GET", "/api/auth/me").json().path("projects").map { it.path("key").asText() }

    /** A call of [email]'s as the UI makes it: their token, and the project of the page when it is under one. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        project: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        project?.let { request.header("X-Cruise-Project", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun pointTheRepositoriesAt(path: String?) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", path, REPOS)
        settings.evict()
    }

    private companion object {
        const val REPOS = DeliverySettingKeys.REPOS_BASE_PATH
    }
}
