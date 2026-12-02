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
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.skills.GitHubOnDisk.Companion.skillText
import com.synder.cruise.skills.service.ClaudeReadiness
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
 * Skills are installed only where Claude can run them: the library says whether Claude is ready for the organization's
 * sessions and why not — no sessions on this server, no Claude credential — and refuses every read and install of a new
 * source while it is not, while what is installed is still updated, checked, marked, shared and removed. And it says whether
 * sessions run in the session sandbox. Acme is managed by Bea; "GitHub" is git repositories on disk. The application
 * context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class SkillsReadinessIntegrationTest {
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

    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var fetcher: SkillFetcher

    @Autowired lateinit var addresses: OutboundAddressPolicy

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    @TempDir lateinit var githubRoot: File

    private val boss = "skills-ready-boss@acme.example"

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
        fixture = TenancyFixture(organizations, projects, "skills-ready")
        TenancyMembers(members, projectMembers, roles).join(user(boss), acme, manager = true)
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
        jdbc.update("DELETE FROM audit_logs WHERE username = ?", boss)
        fixture.close()
        users.findByEmail(boss)?.let(users::delete)
    }

    @Test
    fun `nothing new is read or installed until Claude is ready, and the library says why and where to fix it`() {
        github.gstack()
        val archive = ZipFixture().file("notes/SKILL.md", skillText("notes")).bytes()

        assertThat(claude()).isEqualTo(false to ClaudeReadiness.NO_SESSIONS)
        for (refused in reads(archive)) {
            assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(409)
            assertThat(refused.json().path("code").asText()).isEqualTo(SkillRefusal.CLAUDE_NOT_SET_UP)
            assertThat(refused.json().path("message").asText()).isEqualTo(ClaudeReadiness.NO_SESSIONS)
        }
        organizations.save(fixture.acme.apply { localSessions = true })
        assertThat(claude()).isEqualTo(false to ClaudeReadiness.NO_CREDENTIAL)
        assertThat(reads(archive).map { it.json().path("message").asText() }).containsOnly(ClaudeReadiness.NO_CREDENTIAL)

        // One project's own credential is enough: its sessions can run Claude.
        ReadyClaude.subscribe(settingsRows, acme, fixture.acmeApi.projectId)

        assertThat(claude()).isEqualTo(true to null)
        val installed = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""")
        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
    }

    @Test
    fun `what is installed is still updated, checked, marked, shared and removed while Claude is not ready`() {
        val head = github.gstack()
        ReadyClaude.ready(organizations, settingsRows, fixture.acme)
        val installed = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""").json()
        val id = installed.path("id").asText()
        val skillId =
            installed
                .path("skills")
                .first()
                .path("id")
                .asText()
        organizations.save(organizations.findById(acme).get().apply { localSessions = false })

        assertThat(call(boss, "POST", "/api/org/skills/collections/$id/update/preview").statusCode()).isEqualTo(200)
        assertThat(call(boss, "POST", "/api/org/skills/collections/$id/update", """{"ref":"$head"}""").statusCode()).isEqualTo(200)
        assertThat(call(boss, "POST", "/api/org/skills/collections/check").statusCode()).isEqualTo(200)
        assertThat(call(boss, "PUT", "/api/org/skills/collections/$id/skills/$skillId", """{"needsTests":true}""").statusCode()).isEqualTo(200)
        assertThat(call(boss, "PUT", "/api/org/skills/collections/$id/projects", """{"allProjects":true}""").statusCode()).isEqualTo(200)
        assertThat(call(boss, "DELETE", "/api/org/skills/collections/$id").statusCode()).isEqualTo(204)
    }

    @Test
    fun `the library says whether sessions run in the session sandbox on this server`() {
        assertThat(library().path("sandboxOn").asBoolean()).describedAs("the test database's").isFalse()
        try {
            settingsService.putPlatformByPortal(DeliverySettingKeys.SESSION_SANDBOX, "on") { true }
            assertThat(library().path("sandboxOn").asBoolean()).isTrue()
        } finally {
            settingsService.putPlatformByPortal(DeliverySettingKeys.SESSION_SANDBOX, "off") { true }
        }
        assertThat(library().path("sandboxOn").asBoolean()).isFalse()
    }

    /** Every read and install of a new source: a repository's, an archive's and a plugin's previews and installs, and a marketplace. */
    private fun reads(archive: ByteArray): List<HttpResponse<String>> =
        listOf(
            call(boss, "POST", "/api/org/skills/collections/preview", """{"url":"https://github.com/garrytan/gstack"}"""),
            call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}"""),
            api.upload(boss, "/api/org/skills/collections/archive/preview", archive, "own.zip"),
            api.upload(boss, "/api/org/skills/collections/archive", archive, "own.zip"),
            call(boss, "POST", "/api/org/skills/marketplace", """{"url":"https://github.com/acme/plugins"}"""),
            call(boss, "POST", "/api/org/skills/collections/plugin/preview", """{"url":"https://github.com/acme/plugins","plugin":"kit"}"""),
            call(boss, "POST", "/api/org/skills/collections/plugin", """{"url":"https://github.com/acme/plugins","plugin":"kit"}"""),
        )

    private fun claude(): Pair<Boolean, String?> {
        val claude = library().path("claude")
        return claude.path("ready").asBoolean() to claude.path("problem").takeUnless { it.isNull }?.asText()
    }

    private fun library(): JsonNode = call(boss, "GET", "/api/org/skills").json()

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
