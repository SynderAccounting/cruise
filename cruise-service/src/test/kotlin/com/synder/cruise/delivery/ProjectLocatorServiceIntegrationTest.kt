package com.synder.cruise.delivery

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.ChatRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.ProjectLocatorService
import com.synder.cruise.security.accessTokenOf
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
import com.synder.cruise.tenancy.TenantSessionGuard
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import jakarta.persistence.EntityManagerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.SessionFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.test.context.ActiveProfiles

/**
 * Finding the project of a link from before projects had addresses, end to end: a real server, real
 * requests with access tokens. Acme has web (the older) and api, Globex has web. Bea manages Acme; Dana is a member given
 * both of Acme's projects. LOC-1 is a task of Acme api's only, LOC-2 of both Acme projects, LOC-3 of Globex's alone.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class ProjectLocatorServiceIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var chats: ChatRepository

    @Autowired lateinit var projectLocatorService: ProjectLocatorService

    @Autowired lateinit var entityManagerFactory: EntityManagerFactory

    private val boss = "locator-boss@acme.example"
    private val dev = "locator-dev@acme.example"
    private val pia = "locator-pia@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()

    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "locator")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss), fixture.acme.id!!, manager = true)
        val both = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER), fixture.acmeApi.projectId!! to setOf(Roles.DEVELOPER))
        join.join(user(dev), fixture.acme.id!!, projects = both)
        task(fixture.acmeApi, "LOC-1")
        task(fixture.acmeWeb, "LOC-2")
        task(fixture.acmeApi, "LOC-2")
        task(fixture.globexWeb, "LOC-3")
    }

    /** Deleting the organizations deletes their projects, and every task and chat with them. */
    @AfterEach
    fun tearDown() {
        listOf(boss, dev, pia).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a task is found in the one project of the caller's that has it`() {
        assertThat(keysOf(locate(dev, "issueKey=LOC-1"))).containsExactly("api")
        assertThat(
            locate(dev, "issueKey=LOC-1")
                .path("matches")
                .single()
                .path("name")
                .asText(),
        ).isEqualTo("API")
    }

    @Test
    fun `a key in two of the caller's projects is found in both, oldest first`() {
        assertThat(keysOf(locate(dev, "issueKey=LOC-2"))).containsExactly("web", "api")
    }

    @Test
    fun `a task only another organization has is not found`() {
        assertThat(keysOf(locate(boss, "issueKey=LOC-3"))).isEmpty()
        assertThat(keysOf(locate(dev, "issueKey=NOPE-1"))).isEmpty()
    }

    @Test
    fun `a chat is found where the caller may see it, and another person's standalone chat is not`() {
        val bosses = chat(fixture.acmeApi, boss)
        val devs = chat(fixture.acmeWeb, dev)

        assertThat(keysOf(locate(dev, "chatId=$devs"))).containsExactly("web")
        assertThat(keysOf(locate(dev, "chatId=$bosses"))).describedAs("Bea's standalone chat is hers and the managers'").isEmpty()
        assertThat(keysOf(locate(boss, "chatId=$devs"))).describedAs("a manager sees every chat").containsExactly("web")
    }

    /**
     * A chat is asked of each project with the roles the caller holds in that project, never with the request's: MANAGER of
     * one organization finds no one else's standalone chat in another organization of theirs. Bea manages Acme and
     * develops in Globex's web, where Dana's chat is.
     */
    @Test
    fun `a manager of one organization finds no one else's standalone chat in another organization of theirs`() {
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(users.findByEmail(boss)!!, fixture.globex.id!!, projects = mapOf(fixture.globexWeb.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(users.findByEmail(dev)!!, fixture.globex.id!!, projects = mapOf(fixture.globexWeb.projectId!! to setOf(Roles.DEVELOPER)))
        val devsInGlobex = chat(fixture.globexWeb, dev)

        assertThat(keysOf(locate(boss, "chatId=$devsInGlobex"))).describedAs("MANAGER of Acme only").isEmpty()
        assertThat(keysOf(locate(dev, "chatId=$devsInGlobex"))).describedAs("its author").containsExactly("web")
    }

    /**
     * The same within one organization: PROJECT_MANAGER of one project finds no one else's standalone chat in another
     * project. Pia manages Acme's web project and develops in api.
     */
    @Test
    fun `a project manager of one project finds no one else's standalone chat in another`() {
        TenancyMembers(members, projectMembers, roles).join(
            user(pia),
            fixture.acme.id!!,
            projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.PROJECT_MANAGER), fixture.acmeApi.projectId!! to setOf(Roles.DEVELOPER)),
        )

        assertThat(keysOf(locate(pia, "chatId=${chat(fixture.acmeApi, boss)}"))).describedAs("PROJECT_MANAGER of web only").isEmpty()
        assertThat(keysOf(locate(pia, "chatId=${chat(fixture.acmeWeb, boss)}"))).describedAs("in the project she manages").containsExactly("web")
    }

    /**
     * Several organizations per person: Dana also manages Globex — a second membership the test writes,
     * newer than her Acme one. A key in a project of each is found in both, oldest membership first, each match naming its
     * organization; once Globex is suspended, only Acme's.
     */
    @Test
    fun `a key in a project of each of two organizations of the caller's is found in both, each with its organization`() {
        TenancyMembers(members, projectMembers, roles).join(users.findByEmail(dev)!!, fixture.globex.id!!, manager = true)

        val globexOnly = locate(dev, "issueKey=LOC-3").path("matches")
        task(fixture.acmeWeb, "LOC-3")
        val both = locate(dev, "issueKey=LOC-3").path("matches")

        assertThat(globexOnly.map { it.path("organizationName").asText() }).containsExactly("Globex")
        assertThat(both.map { listOf(it.path("key").asText(), it.path("organizationId").asText(), it.path("organizationSlug").asText()) })
            .containsExactly(
                listOf("web", fixture.acme.id.toString(), fixture.acme.slug),
                listOf("web", fixture.globex.id.toString(), fixture.globex.slug),
            )
        organizations.save(organizations.findById(fixture.globex.id!!).orElseThrow().apply { status = OrganizationStatus.SUSPENDED })
        assertThat(locate(dev, "issueKey=LOC-3").path("matches").map { it.path("organizationName").asText() }).containsExactly("Acme")
    }

    @Test
    fun `exactly one of an issue key and a chat is asked for`() {
        assertThat(call(dev, "/api/projects/locate").statusCode()).isEqualTo(400)
        assertThat(call(dev, "/api/projects/locate?issueKey=LOC-1&chatId=${UUID.randomUUID()}").statusCode()).isEqualTo(400)
    }

    /**
     * Each project is read in a session opened as that project, with no transaction around the search: a tenant changed
     * inside one is reported by [TenantContext] and [TenantSessionGuard], and nothing of the locator's is.
     */
    @Test
    fun `every project is read as itself, outside any transaction`() {
        val reports = CopyOnWriteArrayList<String>()
        val contextReport = TenantContext.warn
        val sessionReport = TenantSessionGuard.warn
        TenantContext.warn = { reports += it }
        TenantSessionGuard.warn = { reports += it }
        try {
            assertThat(keysOf(locate(dev, "issueKey=LOC-2"))).containsExactly("web", "api")
            assertThat(keysOf(locate(boss, "chatId=${chat(fixture.acmeApi, boss)}"))).containsExactly("api")
        } finally {
            TenantContext.warn = contextReport
            TenantSessionGuard.warn = sessionReport
        }
        assertThat(reports.filter { "ProjectLocatorService" in it }).isEmpty()
    }

    /** One statement a project, after the four that find the projects the person reaches. */
    @Test
    fun `the search costs one statement for each project the caller reaches`() {
        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics

        fun statementsToFind(): Long {
            statistics.clear()
            assertThat(projectLocatorService.withTask(boss, "LOC-2").map { it.key }).containsExactly("web", "api")
            return statistics.prepareStatementCount
        }

        statistics.isStatisticsEnabled = true
        try {
            assertThat(statementsToFind()).isEqualTo(6L)
            projects.save(Project(orgId = fixture.acme.id!!, key = "extra", name = "Extra", storageKey = "acme-locator-extra"))
            assertThat(statementsToFind()).isEqualTo(7L)
        } finally {
            statistics.isStatisticsEnabled = false
        }
    }

    private fun user(email: String): User =
        users.save(User(email = email, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))))

    private fun task(
        tenant: Tenant,
        issueKey: String,
    ) = TenantContext.run(tenant) { tasks.save(DeliveryTask(issueKey = issueKey)) }

    /** A standalone chat of [author]'s in [tenant]'s project; answers its id. */
    private fun chat(
        tenant: Tenant,
        author: String,
    ): UUID =
        TenantContext.run(tenant) {
            chats.save(Chat(title = "Idea of $author", repoTargets = "core", primaryRepo = "core", createdBy = author)).id!!
        }

    private fun locate(
        email: String,
        query: String,
    ): JsonNode {
        val response = call(email, "/api/projects/locate?$query")
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return json.readTree(response.body())
    }

    private fun keysOf(answer: JsonNode): List<String> = answer.path("matches").map { it.path("key").asText() }

    /** A call of [email]'s as the UI's redirect makes it: their token, no project named (it has none yet). */
    private fun call(
        email: String,
        pathAndQuery: String,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$pathAndQuery"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .GET()
                .build()
        return http.send(request, HttpResponse.BodyHandlers.ofString())
    }
}
