package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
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
import com.synder.cruise.security.service.OrganizationCleanup
import com.synder.cruise.security.service.ProjectCleanup
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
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
 * A platform admin deleting an organization over HTTP: the preview, every refusal, and a delete that takes each project the way
 * a project's delete does, then the organization's row with everything it cascades — its members, settings and the rest —
 * keeps its audit rows with no organization, keeps people's accounts, and moves the projects' directories and its own aside to
 * remove them in the background, each cleanup writing its row in the platform's log. A suspended organization's live project
 * is archived on the way. No S3 connection here; the S3 side is ProjectDeletionServiceTest's. Ada is a platform ADMIN in no
 * organization; Bea manages Acme (web, api); Dana manages Globex (web).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminOrganizationDeleteIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private val ada = "org-delete-ada@platform.example"
    private val bea = "org-delete-bea@acme.example"
    private val dana = "org-delete-dana@globex.example"

    private lateinit var fixture: TenancyFixture
    private lateinit var reposBase: File
    private var reposBefore: String? = null
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val acme get() = checkNotNull(fixture.acme.id)
    private val globex get() = checkNotNull(fixture.globex.id)
    private val projectsDir get() = File(reposBase, ".projects")

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "org-delete")
        user(ada, Roles.ADMIN)
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea), acme, manager = true, projects = mapOf(checkNotNull(fixture.acmeWeb.projectId) to setOf(Roles.DEVELOPER)))
        join.join(user(dana), globex, manager = true, projects = mapOf(checkNotNull(fixture.globexWeb.projectId) to emptySet()))
        reposBase = Files.createTempDirectory("org-delete-repos").toFile()
        reposBefore = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", reposBase.absolutePath, REPOS)
        resolver.evict()
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", reposBefore, REPOS)
        resolver.evict()
        reposBase.deleteRecursively()
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?)", ada, bea, dana)
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?) OR target_id IN (?, ?)", acme, globex, acme.toString(), globex.toString())
        listOf(ada, bea, dana).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `the preview lists every project and member, and refuses an active organization`() {
        val active = get("/api/admin/organizations/$acme/deletion")

        assertThat(active.path("slug").asText()).isEqualTo(fixture.acme.slug)
        assertThat(active.path("members").asInt()).isEqualTo(1)
        assertThat(active.path("projects").map { it.path("key").asText() }).containsExactly("web", "api")
        assertThat(active.path("directory").asText()).isEqualTo(".projects/.org-$acme")
        assertThat(active.path("documentsInS3").asBoolean()).isFalse()
        assertThat(active.path("blockers").map { it.path("code").asText() }).containsExactly("NOT_CLOSED")

        close(acme)
        assertThat(get("/api/admin/organizations/$acme/deletion").path("blockers").size()).isZero()
    }

    @Test
    fun `a delete is refused with its reason, and nothing goes`() {
        fun refused(
            path: String,
            status: Int,
            code: String?,
        ) {
            val response = call("DELETE", path)
            assertThat(response.statusCode()).describedAs("$path: ${response.body()}").isEqualTo(status)
            code?.let { assertThat(response.json().path("code").asText()).describedAs(path).isEqualTo(it) }
            assertThat(organizations.findById(acme)).describedAs(path).isPresent()
        }

        val slug = fixture.acme.slug
        refused("/api/admin/organizations/$acme?confirm=$slug", 409, "NOT_CLOSED")
        close(acme)
        refused("/api/admin/organizations/$acme?confirm=${slug.uppercase()}", 400, "CONFIRMATION_MISMATCH")
        refused("/api/admin/organizations/$acme?confirm=%20$slug", 400, "CONFIRMATION_MISMATCH")
        refused("/api/admin/organizations/$acme", 400, "CONFIRMATION_MISMATCH")
        refused("/api/admin/organizations/${UUID.randomUUID()}?confirm=$slug", 404, null)
        val running =
            TenantContext.run(fixture.acmeWeb) {
                tasks.save(
                    DeliveryTask(issueKey = "ACM-9").apply {
                        phase = DeliveryPhase.IMPLEMENT
                        phaseStatus = PhaseStatus.RUNNING
                    },
                )
            }
        refused("/api/admin/organizations/$acme?confirm=$slug", 409, "SESSIONS_RUNNING")
        TenantContext.run(fixture.acmeWeb) { tasks.delete(running) }
        assertThat(projects.findByOrgIdOrderByCreatedAtAsc(acme)).hasSize(2)
    }

    @Test
    fun `a closed organization goes with its projects, rows and directories - its audit rows and people's accounts stay`() {
        close(acme)
        val web = directoryOf(fixture.acmeWeb.storageKey, "clone/README.md")
        val api = directoryOf(fixture.acmeApi.storageKey, "clone/README.md")
        val own = directoryOf(".org-$acme", ".cruise-skills/review/SKILL.md")
        val globexWeb = directoryOf(fixture.globexWeb.storageKey, "clone/README.md")
        settings.save(
            SettingsEntry(key = DeliverySettingKeys.REVIEWERS_BOTS, value = "x", category = SettingsCategory.DELIVERY_SETTING, orgId = acme),
        )
        jdbc.update("INSERT INTO audit_logs (username, action, outcome, org_id) VALUES (?, 'something', 'SUCCESS', ?)", bea, acme)

        val response = call("DELETE", "/api/admin/organizations/$acme?confirm=${fixture.acme.slug}")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        val result = response.json()
        assertThat(result.path("name").asText()).isEqualTo("Acme")
        assertThat(result.path("projects").map { it.path("key").asText() }).containsExactly("web", "api")
        assertThat(result.path("directory").asText()).isEqualTo("MOVED_ASIDE")
        assertThat(result.path("cleanupInBackground").asBoolean()).isTrue()
        assertThat(organizations.findById(acme)).isEmpty()
        assertThat(projects.findByOrgIdOrderByCreatedAtAsc(acme)).isEmpty()
        for (table in listOf("org_members", "settings", "org_invitations", "prompt_templates", "org_integrations")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM $table WHERE org_id = ?", Long::class.java, acme)).describedAs(table).isZero()
        }
        assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE username = ? AND action = 'something' AND org_id IS NULL",
                Long::class.java,
                bea,
            ),
        ).describedAs("its audit rows keep their history, with no organization")
            .isEqualTo(1)
        assertThat(users.findByEmail(bea)).describedAs("Bea's account").isNotNull()
        val audited =
            "SELECT count(*) FROM audit_logs WHERE username = ? AND action = 'delete-organization' AND outcome = 'SUCCESS' " +
                "AND target_id = ?"
        assertThat(jdbc.queryForObject(audited, Long::class.java, ada, acme.toString())).describedAs("the platform's own row").isEqualTo(1)
        assertThat(organizations.findById(globex)).describedAs("another organization").isPresent()

        await().atMost(Duration.ofSeconds(20)).until {
            !web.exists() && !api.exists() && !own.exists() &&
                cleanups(OrganizationCleanup.CLEANUP_ACTION) == 1L
        }
        assertThat(cleanups(ProjectCleanup.CLEANUP_ACTION)).describedAs("each project's cleanup row").isEqualTo(2)
        assertThat(projectsDir.list().orEmpty().filter { it.startsWith(".deleted-") }).describedAs("no tombstone left").isEmpty()
        assertThat(globexWeb).describedAs("another organization's project directory").exists()
    }

    @Test
    fun `a suspended organization's live project is archived on the way, and its members go with it`() {
        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", globex)

        val response = call("DELETE", "/api/admin/organizations/$globex?confirm=${fixture.globex.slug}&deleteDocuments=false")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        assertThat(response.json().path("projects").map { it.path("documentsKept").asBoolean() }).containsExactly(false)
        assertThat(organizations.findById(globex)).isEmpty()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(checkNotNull(users.findByEmail(dana)?.id))).isEmpty()
        assertThat(organizations.findById(acme)).describedAs("another organization").isPresent()
    }

    /** Closes organization [orgId] as its manager's Close does, in the rows: ARCHIVED, every project archived. */
    private fun close(orgId: UUID) {
        jdbc.update("UPDATE organizations SET status = 'ARCHIVED' WHERE id = ?", orgId)
        projects.saveAll(projects.findByOrgIdOrderByCreatedAtAsc(orgId).onEach { it.archivedAt = Instant.now() })
    }

    /** A file at [path] inside directory [name] of the projects' directories; the directory. */
    private fun directoryOf(
        name: String,
        path: String,
    ): File {
        val directory = File(projectsDir, name)
        File(directory, path).apply { parentFile.mkdirs() }.writeText("x")
        return directory
    }

    private fun cleanups(action: String): Long =
        checkNotNull(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE username = ? AND action = ?", Long::class.java, ada, action))

    private fun get(path: String): JsonNode {
        val response = call("GET", path)
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return response.json()
    }

    private fun call(
        method: String,
        path: String,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(ada, users)}")
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = "Org", lastName = "Delete", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private companion object {
        const val REPOS = DeliverySettingKeys.REPOS_BASE_PATH
    }
}
