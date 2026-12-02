package com.synder.cruise.skills

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import com.synder.cruise.skills.service.CollectionFiles
import com.synder.cruise.skills.service.ProjectMappedSkills
import com.synder.cruise.skills.service.SkillDirectories
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * A task chooses single skills of a phase over HTTP: Lea, a Lead of Acme's web, turns off skills its Plan is offered, and
 * the log line of the phase says so. Plan is offered investigate and review and requires plan-eng-review; the task runs
 * Research, Plan, Implement and Review. The application context is WebSocketTenancyIntegrationTest's, so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class TaskSkillChoiceIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var collections: SkillCollectionRepository

    @Autowired lateinit var skills: SkillRepository

    @Autowired lateinit var mappings: ProjectPhaseSkillRepository

    @Autowired lateinit var mappedSkills: ProjectMappedSkills

    @Autowired lateinit var directories: SkillDirectories

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private val lead = "task-skills-lead@acme.example"

    private lateinit var fixture: TenancyFixture
    private lateinit var gstack: Map<String, Skill>
    private lateinit var taskId: String
    private var reposBasePath: String? = null
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private val acme get() = fixture.acme.id!!
    private val web get() = fixture.acmeWeb.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "task-skills")
        TenancyMembers(members, projectMembers, roles).join(user(lead), acme, projects = mapOf(web to setOf(Roles.LEAD)))
        reposBasePath = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        pointTheRepositoriesAt(repos.absolutePath)
        val collection = collection()
        gstack = listOf("investigate", "plan-eng-review", "review").associateWith { skill(collection, it) }
        place(collection, gstack.keys)
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.PLAN, id("investigate"), SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.PLAN, id("plan-eng-review"), SkillMode.REQUIRE),
                PhaseSkillMapping(DeliveryPhase.PLAN, id("review"), SkillMode.OFFER),
            ),
        )
        val created = call("POST", "/api/delivery/tasks", """{"title":"Partial refunds"}""")
        assertThat(created.statusCode()).describedAs(created.body()).isEqualTo(201)
        taskId = created.json().path("id").asText()
        at(DeliveryPhase.RESEARCH, "PENDING")
    }

    @AfterEach
    fun tearDown() {
        pointTheRepositoriesAt(reposBasePath)
        jdbc.update("DELETE FROM audit_logs WHERE org_id = ? OR username = ?", acme, lead)
        fixture.close()
        users.findByEmail(lead)?.let(users::delete)
    }

    @Test
    fun `a task turns off offered skills of a phase, its log line names them, and it goes back to the project's choice`() {
        val skipped = skills("PLAN", """{"skipped": ["${id("investigate")}"]}""")

        assertThat(skipped.statusCode()).describedAs(skipped.body()).isEqualTo(200)
        assertThat(
            skipped
                .json()
                .path("skippedSkills")
                .path("PLAN")
                .map { it.asText() },
        ).containsExactly(id("investigate").toString())
        assertThat(TenantContext.run(fixture.acmeWeb) { mappedSkills.summaryFor(DeliveryPhase.PLAN, setOf(id("investigate"))) })
            .isEqualTo("required plan-eng-review; offered review; turned off for this task: investigate")

        val both = skills("PLAN", """{"enabled": true, "skipped": ["${id("investigate")}", null, "${id("review")}"]}""")
        assertThat(both.statusCode()).describedAs(both.body()).isEqualTo(200)
        assertThat(both.json().path("skillPhases").map { it.asText() }).contains("PLAN")
        assertThat(
            both
                .json()
                .path("skippedSkills")
                .path("PLAN")
                .map { it.asText() },
        ).containsExactlyInAnyOrder(id("investigate").toString(), id("review").toString())

        val back = skills("PLAN", """{"skipped": []}""")
        assertThat(back.json().path("skippedSkills").size()).isZero()
        assertThat(back.json().path("skillPhases").map { it.asText() }).contains("PLAN")
    }

    @Test
    fun `a change is refused, saying why, for a skill not offered, a phase the task skips, one done and one running`() {
        val nothing = skills("PLAN", "{}")
        assertThat(nothing.statusCode()).isEqualTo(400)
        assertThat(nothing.json().path("message").asText()).contains("enabled", "skipped")
        val required = skills("PLAN", """{"skipped": ["${id("plan-eng-review")}"]}""")
        assertThat(required.statusCode()).isEqualTo(400)
        assertThat(required.json().path("message").asText()).isEqualTo("plan-eng-review is required by the project in Plan")
        val unknown = UUID.randomUUID()
        assertThat(
            skills("PLAN", """{"skipped": ["$unknown"]}""").json().path("message").asText(),
        ).isEqualTo("A skill turned off is not one the project offers in Plan now: read the task again")
        val design = skills("DESIGN", """{"enabled": true}""")
        assertThat(design.statusCode()).isEqualTo(409)
        assertThat(design.json().path("message").asText()).isEqualTo("This task skips Design")

        at(DeliveryPhase.PLAN, "RUNNING")
        assertThat(
            skills("PLAN", """{"enabled": false}""").json().path("message").asText(),
        ).isEqualTo("Plan is running: its skills cannot change now")
        assertThat(
            skills("RESEARCH", """{"skipped": []}""").json().path("message").asText(),
        ).isEqualTo("Research is done: its skills cannot change now")
        assertThat(skills("IMPLEMENT", """{"enabled": true}""").statusCode()).isEqualTo(200)

        at(DeliveryPhase.PLAN, "WAITING_APPROVAL")
        assertThat(skills("PLAN", """{"skipped": ["${id("review")}"]}""").statusCode()).describedAs("waiting is not running").isEqualTo(200)
    }

    private fun id(name: String): UUID = gstack.getValue(name).id!!

    private fun skills(
        phase: String,
        body: String,
    ) = call("PUT", "/api/delivery/$taskId/phases/$phase/skills", body)

    /** The task's phases made Research, Plan, Implement and Review, the task in [phase] with [status]. */
    private fun at(
        phase: DeliveryPhase,
        status: String,
    ) {
        jdbc.update(
            "UPDATE delivery_tasks SET phases = 'RESEARCH,PLAN,IMPLEMENT,REVIEW', phase = ?, phase_status = ? WHERE id = ?",
            phase.name,
            status,
            UUID.fromString(taskId),
        )
    }

    private fun place(
        collection: SkillCollection,
        names: Set<String>,
    ) {
        val library = directories.library(acme).apply { mkdirs() }.toPath()
        val files =
            File(repos, "prepared-${UUID.randomUUID()}").apply {
                names.forEach { File(this, "$it/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: $it\n---\n") }
            }
        CollectionFiles.swap(library, collection.id, files.toPath()) {}
    }

    private fun collection(): SkillCollection =
        collections.saveAndFlush(
            SkillCollection(
                id = UUID.randomUUID(),
                orgId = acme,
                name = "gstack",
                sourceType = SkillSourceType.GITHUB,
                sourceUrl = "https://github.com/acme/gstack",
                status = SkillStatus.READY,
                installedBy = lead,
            ),
        )

    private fun skill(
        collection: SkillCollection,
        name: String,
    ): Skill =
        skills.saveAndFlush(
            Skill(
                orgId = acme,
                collectionId = collection.id,
                name = name,
                description = "What $name does.",
                path = name,
                hasScripts = false,
                status = SkillStatus.READY,
            ),
        )

    private fun user(email: String): User =
        users.save(
            User(
                email = email,
                authProvider = AuthProvider.GOOGLE,
                emailVerifiedAt = Instant.now(),
                roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
            ),
        )

    /** A call of Lea's in Acme's web. */
    private fun call(
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(lead, users)}")
                .header("Content-Type", "application/json")
                .header("X-Cruise-Project", web.toString())
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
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
