package com.synder.cruise.skills

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.skills.GitHubOnDisk.Companion.skillText
import com.synder.cruise.skills.service.GitHubSkillRepository
import com.synder.cruise.skills.service.SkillFetcher
import com.synder.cruise.skills.service.SkillRefusal
import com.synder.cruise.skills.service.ZipFixture
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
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
 * The marks an organization's managers give its skills — whether one is built around running tests, and the phases they
 * suggest it for — at install and later, kept by an update. Acme is managed by Bea; Dana is a member. "GitHub" is a git
 * repository on disk. The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class SkillMarksIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var fetcher: SkillFetcher

    @Autowired lateinit var addresses: OutboundAddressPolicy

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    @TempDir lateinit var githubRoot: File

    private val boss = "skill-marks-boss@acme.example"
    private val dev = "skill-marks-dev@acme.example"
    private val people = listOf(boss, dev)

    private lateinit var fixture: TenancyFixture
    private lateinit var cloneAddress: (GitHubSkillRepository) -> String
    private lateinit var exempt: (UUID) -> Boolean
    private var reposBasePath: String? = null
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val api by lazy { SkillsApi({ "http://localhost:${environment.getRequiredProperty("local.server.port")}" }, tokens, users) }
    private val github by lazy { GitHubOnDisk(githubRoot) }

    private val acme get() = fixture.acme.id!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "skill-marks")
        ReadyClaude.ready(organizations, settingsRows, fixture.acme)
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss), acme, manager = true)
        join.join(user(dev), acme, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)))
        reposBasePath = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        pointTheRepositoriesAt(repos.absolutePath)
        cloneAddress = fetcher.cloneAddress
        fetcher.cloneAddress = { github.addressOf(it.repo) }
        exempt = addresses.exempt
        addresses.exempt = { it == fixture.acme.id }
    }

    @AfterEach
    fun tearDown() {
        fetcher.cloneAddress = cloneAddress
        addresses.exempt = exempt
        pointTheRepositoriesAt(reposBasePath)
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        people.forEach { email -> jdbc.update("DELETE FROM audit_logs WHERE username = ?", email) }
        fixture.close()
        people.forEach { email -> users.findByEmail(email)?.let(users::delete) }
    }

    @Test
    fun `a manager marks a skill once it is installed, and an update keeps the marks of the skills it keeps`() {
        github.gstack()
        val installed = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""").json()
        val id = installed.path("id").asText()
        val investigate = skillId(installed, "investigate")

        val marked =
            call(boss, "PUT", "/api/org/skills/collections/$id/skills/$investigate", """{"needsTests":true,"suggestedPhases":["PLAN","research"]}""")

        assertThat(marked.statusCode()).describedAs(marked.body()).isEqualTo(200)
        assertThat(skill(marked.json(), "investigate").path("needsTests").asBoolean()).isTrue()
        assertThat(skill(marked.json(), "investigate").path("suggestedPhases").map { it.asText() }).containsExactly("RESEARCH", "PLAN")
        assertThat(skill(marked.json(), "qa").path("suggestedPhases").size()).isZero()
        assertThat(jdbc.queryForObject("SELECT details FROM audit_logs WHERE org_id = ? AND action = 'mark-skill'", String::class.java, acme))
            .contains("Marked investigate of gstack: runs tests, suggested for Research, Plan")
        // What a mark leaves out stays as it is.
        val phasesOnly = call(boss, "PUT", "/api/org/skills/collections/$id/skills/$investigate", """{"suggestedPhases":["REVIEW"]}""").json()
        assertThat(skill(phasesOnly, "investigate").path("needsTests").asBoolean()).isTrue()
        assertThat(skill(phasesOnly, "investigate").path("suggestedPhases").map { it.asText() }).containsExactly("REVIEW")

        // investigate moves into a folder of its own, qa goes, careful comes.
        val second =
            github.commit(
                "gstack",
                add = mapOf("skills/investigate/SKILL.md" to skillText("investigate"), "careful/SKILL.md" to skillText("careful")),
                remove = listOf("investigate", "qa"),
            )
        val preview = call(boss, "POST", "/api/org/skills/collections/$id/update/preview").json()
        assertThat(
            skill(preview, "investigate").path("suggestedPhases").map {
                it.asText()
            },
        ).describedAs("a kept skill shows its marks").containsExactly("REVIEW")
        assertThat(skill(preview, "careful").path("needsTests").asBoolean()).isFalse()
        val updated = call(boss, "POST", "/api/org/skills/collections/$id/update", """{"ref":"$second"}""")

        assertThat(updated.statusCode()).describedAs(updated.body()).isEqualTo(200)
        assertThat(skill(updated.json(), "investigate").path("needsTests").asBoolean()).isTrue()
        assertThat(skill(updated.json(), "investigate").path("suggestedPhases").map { it.asText() }).containsExactly("REVIEW")
        assertThat(skill(updated.json(), "careful").path("suggestedPhases").size()).describedAs("a new skill is marked with nothing").isZero()
        assertThat(skill(updated.json(), "careful").path("needsTests").asBoolean()).isFalse()
    }

    @Test
    fun `a mark is refused for anyone but a manager, a phase no skill goes to, and a skill not of the collection`() {
        github.gstack()
        val installed = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""").json()
        val id = installed.path("id").asText()
        val investigate = skillId(installed, "investigate")

        val developer = call(dev, "PUT", "/api/org/skills/collections/$id/skills/$investigate", """{"needsTests":true}""")
        assertThat(developer.statusCode()).isEqualTo(403)
        assertThat(developer.json().path("code").asText()).isEqualTo(SkillRefusal.NOT_MANAGER)

        val testing = call(boss, "PUT", "/api/org/skills/collections/$id/skills/$investigate", """{"suggestedPhases":["TESTING"]}""")
        assertThat(testing.statusCode()).isEqualTo(400)
        assertThat(testing.json().path("code").asText()).isEqualTo(SkillRefusal.BAD_MARK)
        assertThat(testing.json().path("message").asText()).startsWith("TESTING is not a phase a skill is suggested for")

        val stranger = call(boss, "PUT", "/api/org/skills/collections/$id/skills/${UUID.randomUUID()}", """{"needsTests":true}""")
        assertThat(stranger.statusCode()).isEqualTo(400)
        assertThat(stranger.json().path("code").asText()).isEqualTo(SkillRefusal.UNKNOWN_SKILL)
        val noCollection = call(boss, "PUT", "/api/org/skills/collections/${UUID.randomUUID()}/skills/$investigate", """{"needsTests":true}""")
        assertThat(noCollection.statusCode()).isEqualTo(404)

        val unmarked = call(boss, "GET", "/api/org/skills").json().path("collections").single()
        assertThat(skill(unmarked, "investigate").path("needsTests").asBoolean()).isFalse()
        assertThat(skill(unmarked, "investigate").path("suggestedPhases").size()).isZero()
    }

    @Test
    fun `an archive's install marks its skills from its form, and an install naming a phase no skill goes to installs nothing`() {
        val archive = ZipFixture().file("release-notes/SKILL.md", skillText("release-notes")).file("draft/SKILL.md", skillText("draft")).bytes()
        val marks = """[{"skill":"release-notes","needsTests":true,"suggestedPhases":["REVIEW","IMPLEMENT"]}]"""

        val installed = api.upload(boss, "/api/org/skills/collections/archive", archive, "skills.zip", listOf("marks" to marks))

        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        assertThat(skill(installed.json(), "release-notes").path("needsTests").asBoolean()).isTrue()
        assertThat(skill(installed.json(), "release-notes").path("suggestedPhases").map { it.asText() }).containsExactly("IMPLEMENT", "REVIEW")
        assertThat(skill(installed.json(), "draft").path("suggestedPhases").size()).isZero()

        val unreadable =
            api.upload(
                boss,
                "/api/org/skills/collections/archive",
                archive,
                "more.zip",
                listOf("name" to "More", "marks" to "not a list"),
            )
        assertThat(unreadable.statusCode()).isEqualTo(400)
        assertThat(unreadable.json().path("code").asText()).isEqualTo(SkillRefusal.BAD_MARK)
        github.gstack()
        val testing =
            call(
                boss,
                "POST",
                "/api/org/skills/collections",
                """{"url":"https://github.com/garrytan/gstack","marks":[{"skill":"qa","suggestedPhases":["QA"]}]}""",
            )
        assertThat(testing.statusCode()).isEqualTo(400)
        assertThat(testing.json().path("code").asText()).isEqualTo(SkillRefusal.BAD_MARK)
        assertThat(call(boss, "GET", "/api/org/skills").json().path("collections").map { it.path("name").asText() }).containsExactly("Your own")
    }

    private fun skillId(
        collection: JsonNode,
        name: String,
    ): String = skill(collection, name).path("id").asText()

    private fun skill(
        collection: JsonNode,
        name: String,
    ): JsonNode = collection.path("skills").single { it.path("name").asText() == name }

    private fun user(email: String): User =
        users.save(
            User(
                email = email,
                authProvider = AuthProvider.GOOGLE,
                emailVerifiedAt = Instant.now(),
                roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
            ),
        )

    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> = api.call(email, method, path, body)

    private fun HttpResponse<String>.json(): JsonNode = api.json(this)

    private fun pointTheRepositoriesAt(path: String?) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", path, REPOS)
        settings.evict()
    }

    private companion object {
        const val REPOS = DeliverySettingKeys.REPOS_BASE_PATH
    }
}
