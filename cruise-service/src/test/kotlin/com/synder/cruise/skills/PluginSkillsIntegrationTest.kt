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
import com.synder.cruise.skills.service.PluginOrigin
import com.synder.cruise.skills.service.SkillFetcher
import com.synder.cruise.skills.service.SkillRefusal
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
 * A Claude Code plugin as a source of skills: a marketplace on GitHub read for its plugins, a plugin's skills previewed and
 * installed — only its skills, its whole folder kept — and checked and updated through its marketplace. "GitHub" is git
 * repositories on disk: acme/plugins, a marketplace whose plugins live in it, in acme/remote-kit, in acme/pinned-kit at a
 * commit, on npm and on another host. The application context is WebSocketTenancyIntegrationTest's — a real port — so no new
 * one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class PluginSkillsIntegrationTest {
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

    private val boss = "plugin-skills-boss@acme.example"
    private val dev = "plugin-skills-dev@acme.example"
    private val people = listOf(boss, dev)

    private lateinit var fixture: TenancyFixture
    private lateinit var cloneAddress: (GitHubSkillRepository) -> String
    private lateinit var exempt: (UUID) -> Boolean
    private var reposBasePath: String? = null
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val api by lazy { SkillsApi({ "http://localhost:${environment.getRequiredProperty("local.server.port")}" }, tokens, users) }
    private val github by lazy { GitHubOnDisk(githubRoot) }

    private val acme get() = fixture.acme.id!!
    private val library get() = File(repos, ".projects/.org-$acme/.cruise-skills")
    private val market = "https://github.com/acme/plugins"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "plugin-skills")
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
    fun `a marketplace lists its plugins, each saying where it lives and whether Cruise installs it`() {
        val head = marketplace()

        val read = call(boss, "POST", "/api/org/skills/marketplace", """{"url":"$market.git"}""")

        assertThat(read.statusCode()).describedAs(read.body()).isEqualTo(200)
        assertThat(read.json().path("url").asText()).isEqualTo(market)
        assertThat(read.json().path("name").asText()).isEqualTo("acme-plugins")
        assertThat(read.json().path("commit").asText()).isEqualTo(head)
        val byName = read.json().path("plugins").associateBy { it.path("name").asText() }
        assertThat(byName.keys).containsExactly("review-kit", "formatter", "remote-kit", "pinned-kit", "npm-kit", "gitlab-kit", "escape", "missing")
        val review = byName.getValue("review-kit")
        assertThat(review.path("source").asText()).isEqualTo("in this repository: plugins/review-kit")
        assertThat(review.path("version").asText()).isEqualTo("1.2.0")
        assertThat(review.path("description").asText()).isEqualTo("Reviews code.")
        assertThat(review.path("installable").asBoolean()).isTrue()
        assertThat(review.path("reason").isNull).isTrue()
        assertThat(
            byName.getValue("formatter").path("source").asText(),
        ).describedAs("a bare name under the plugin root").isEqualTo("in this repository: plugins/formatter")
        assertThat(byName.getValue("remote-kit").path("source").asText()).isEqualTo("github.com/acme/remote-kit")
        assertThat(byName.getValue("pinned-kit").path("source").asText()).startsWith("github.com/acme/pinned-kit at commit ")
        for (name in listOf("npm-kit", "gitlab-kit")) {
            assertThat(byName.getValue(name).path("installable").asBoolean()).describedAs(name).isFalse()
            assertThat(byName.getValue(name).path("reason").asText()).isEqualTo(PluginOrigin.GITHUB_ONLY)
        }
        assertThat(byName.getValue("npm-kit").path("source").asText()).isEqualTo("npm: @acme/kit")
        assertThat(byName.getValue("gitlab-kit").path("source").asText()).isEqualTo("gitlab.com/acme/kit.git")
        assertThat(byName.getValue("escape").path("reason").asText()).isEqualTo("Its source's path is not a folder of the marketplace's own")
        assertThat(
            byName.getValue("missing").path("reason").asText(),
        ).isEqualTo("Its folder, plugins/missing, is not in the marketplace's repository")

        github.repository("notes", mapOf("notes/SKILL.md" to skillText("notes")))
        val none = call(boss, "POST", "/api/org/skills/marketplace", """{"url":"https://github.com/acme/notes"}""")
        assertThat(none.statusCode()).isEqualTo(422)
        assertThat(none.json().path("message").asText()).contains("holds no .claude-plugin/marketplace.json")
        assertThat(call(dev, "POST", "/api/org/skills/marketplace", """{"url":"$market"}""").statusCode()).isEqualTo(403)
        assertThat(call(boss, "POST", "/api/org/skills/marketplace", """{"url":"https://gitlab.com/acme/plugins"}""").json().path("code").asText())
            .isEqualTo(SkillRefusal.BAD_ADDRESS)
    }

    /** Only a plugin's skills reach a session: its commands, agents, hooks and servers are counted, kept with its files, and never loaded. */
    @Test
    fun `a plugin's preview lists its skills and what is left out, and its install keeps its folder and names it in its skills`() {
        val head = marketplace()

        val preview = call(boss, "POST", "/api/org/skills/collections/plugin/preview", """{"url":"$market","plugin":"review-kit"}""")

        assertThat(preview.statusCode()).describedAs(preview.body()).isEqualTo(200)
        assertThat(preview.json().path("name").asText()).isEqualTo("review-kit")
        assertThat(preview.json().path("sourceType").asText()).isEqualTo("PLUGIN")
        assertThat(preview.json().path("sourceUrl").asText()).isEqualTo(market)
        assertThat(preview.json().path("sourceRef").asText()).isEqualTo(head)
        assertThat(preview.json().path("skills").map { it.path("name").asText() to it.path("path").asText() })
            .describedAs("a SKILL.md elsewhere in the plugin is no skill")
            .containsExactly("lint" to "extra/lint", "review" to "skills/review")
        val leftOut = preview.json().path("leftOut")
        assertThat(leftOut.path("commands").asInt()).isEqualTo(2)
        assertThat(leftOut.path("agents").asInt()).isEqualTo(1)
        assertThat(leftOut.path("hooks").asBoolean()).isTrue()
        assertThat(leftOut.path("mcpServers").asInt()).isEqualTo(2)
        assertThat(leftOut.path("other").map { it.asText() }).containsExactly("LSP servers")

        val installed =
            call(
                boss,
                "POST",
                "/api/org/skills/collections/plugin",
                """{"url":"$market","plugin":"review-kit","ref":"$head","marks":[{"skill":"review","suggestedPhases":["REVIEW"]}]}""",
            )

        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        val collection = installed.json()
        val id = collection.path("id").asText()
        assertThat(collection.path("sourceType").asText()).isEqualTo("PLUGIN")
        assertThat(collection.path("pluginName").asText()).isEqualTo("review-kit")
        assertThat(collection.path("sourceUrl").asText()).isEqualTo(market)
        assertThat(collection.path("sourceRef").asText()).isEqualTo(head)
        assertThat(collection.path("skills").map { it.path("name").asText() }).containsExactly("lint", "review")
        assertThat(
            collection
                .path("skills")
                .single { it.path("name").asText() == "review" }
                .path("suggestedPhases")
                .map { it.asText() },
        ).containsExactly("REVIEW")
        val folder = File(library, id)
        val pluginRoot = folder.absoluteFile.normalize().path
        assertThat(File(folder, "skills/review/SKILL.md").readText()).contains("$pluginRoot/scripts/check.sh").doesNotContain("CLAUDE_PLUGIN_ROOT")
        assertThat(File(folder, "skills/review/notes.md").readText()).isEqualTo("See $pluginRoot/README.md\n")
        assertThat(File(folder, "commands/sub/explain.md").readText()).describedAs("not a skill's file").contains("\${CLAUDE_PLUGIN_ROOT}")
        assertThat(File(folder, "scripts/check.sh")).exists()
        assertThat(File(folder, ".claude-plugin/plugin.json")).exists()
        assertThat(File(folder, "plugins")).describedAs("only the plugin's folder").doesNotExist()
        assertThat(collection.path("sizeBytes").asLong()).isEqualTo(sizeOf(folder))
    }

    @Test
    fun `a plugin is refused with the reason when Cruise cannot install it, and once it has moved on since its preview`() {
        val head = marketplace()

        val npm = call(boss, "POST", "/api/org/skills/collections/plugin/preview", """{"url":"$market","plugin":"npm-kit"}""")
        val unknown = call(boss, "POST", "/api/org/skills/collections/plugin/preview", """{"url":"$market","plugin":"nothing"}""")
        val unnamed = call(boss, "POST", "/api/org/skills/collections/plugin/preview", """{"url":"$market"}""")

        assertThat(npm.statusCode()).isEqualTo(422)
        assertThat(npm.json().path("code").asText()).isEqualTo(SkillRefusal.READ_FAILED)
        assertThat(npm.json().path("message").asText()).endsWith(PluginOrigin.GITHUB_ONLY)
        assertThat(unknown.json().path("message").asText()).contains("$market lists no plugin called nothing")
        assertThat(unnamed.statusCode()).isEqualTo(400)
        assertThat(unnamed.json().path("code").asText()).isEqualTo(SkillRefusal.BAD_PLUGIN)
        github.commit("plugins", add = mapOf("plugins/review-kit/skills/later/SKILL.md" to skillText("later")))
        val moved = call(boss, "POST", "/api/org/skills/collections/plugin", """{"url":"$market","plugin":"review-kit","ref":"$head"}""")
        assertThat(moved.statusCode()).describedAs(moved.body()).isEqualTo(409)
        assertThat(moved.json().path("code").asText()).isEqualTo(SkillRefusal.SOURCE_CHANGED)
        assertThat(call(boss, "GET", "/api/org/skills").json().path("collections").size()).isZero()
    }

    @Test
    fun `a plugin of another repository installs at that repository's commit, and its check and update read the marketplace again`() {
        val first = marketplace()
        val remote = github.commit("remote-kit", add = mapOf("README.md" to "# Remote\n"))

        val preview = call(boss, "POST", "/api/org/skills/collections/plugin/preview", """{"url":"$market","plugin":"remote-kit"}""").json()
        assertThat(preview.path("sourceRef").asText()).isEqualTo(remote).isNotEqualTo(first)
        assertThat(preview.path("skills").map { it.path("name").asText() to it.path("path").asText() }).containsExactly("remote" to "")
        val id = install("remote-kit", remote)
        val pinned = install("pinned-kit", pinnedAt)
        val local = install("review-kit", first)
        val newer = github.commit("remote-kit", add = mapOf("SKILL.md" to skillText("remote") + "More.\n"))
        github.commit("pinned-kit", add = mapOf("skills/later/SKILL.md" to skillText("later")))

        val checked = call(boss, "POST", "/api/org/skills/collections/check").json()

        val byId = checked.path("collections").associateBy { it.path("id").asText() }
        assertThat(byId.getValue(id).path("newestCommit").asText()).isEqualTo(newer)
        assertThat(byId.getValue(pinned).path("newestCommit").asText()).describedAs("a plugin pinned to a commit stays there").isEqualTo(pinnedAt)
        assertThat(byId.getValue(local).path("newestCommit").asText()).describedAs("the marketplace's own commit").isEqualTo(first)
        assertThat(checked.path("checkProblems").size()).isZero()
        val update = call(boss, "POST", "/api/org/skills/collections/$id/update/preview").json()
        assertThat(update.path("commit").asText()).isEqualTo(newer)
        assertThat(update.path("kept").map { it.asText() }).containsExactly("remote")
        val updated = call(boss, "POST", "/api/org/skills/collections/$id/update", """{"ref":"$newer"}""")
        assertThat(updated.statusCode()).describedAs(updated.body()).isEqualTo(200)
        assertThat(updated.json().path("sourceRef").asText()).isEqualTo(newer)

        // The marketplace no longer lists remote-kit: its check and update say so, and the collection stays as it was.
        github.commit("plugins", add = mapOf(".claude-plugin/marketplace.json" to marketplaceJson(pinnedAt).replace("remote-kit", "renamed-kit")))
        val gone = call(boss, "POST", "/api/org/skills/collections/check").json().path("checkProblems")
        assertThat(gone.map { it.path("collectionId").asText() }).containsExactly(id)
        assertThat(
            gone.single().path("reason").asText(),
        ).isEqualTo("$market lists no plugin called remote-kit: it was renamed or removed from the marketplace")
        val refused = call(boss, "POST", "/api/org/skills/collections/$id/update/preview")
        assertThat(refused.statusCode()).isEqualTo(422)
        assertThat(refused.json().path("message").asText()).contains("lists no plugin called remote-kit")
    }

    private lateinit var pinnedAt: String

    /** The marketplace acme/plugins and the repositories its plugins live in; the marketplace's commit. */
    private fun marketplace(): String {
        github.repository("remote-kit", mapOf("SKILL.md" to skillText("remote"), "commands/x.md" to "# x\n"))
        pinnedAt = github.repository("pinned-kit", mapOf("skills/pinned/SKILL.md" to skillText("pinned")))
        return github.repository(
            "plugins",
            mapOf(
                ".claude-plugin/marketplace.json" to marketplaceJson(pinnedAt),
                "plugins/review-kit/.claude-plugin/plugin.json" to
                    """{"name": "review-kit", "skills": "./extra", "lspServers": {"go": {"command": "gopls"}}}""",
                "plugins/review-kit/skills/review/SKILL.md" to skillText("review") + "Run \${CLAUDE_PLUGIN_ROOT}/scripts/check.sh first.\n",
                "plugins/review-kit/skills/review/notes.md" to "See \${CLAUDE_PLUGIN_ROOT}/README.md\n",
                "plugins/review-kit/extra/lint/SKILL.md" to skillText("lint"),
                "plugins/review-kit/commands/fix.md" to "# Fix\n",
                "plugins/review-kit/commands/sub/explain.md" to "Read \${CLAUDE_PLUGIN_ROOT}/README.md\n",
                "plugins/review-kit/agents/reviewer.md" to "# Reviewer\n",
                "plugins/review-kit/hooks/hooks.json" to """{"hooks": {"PreToolUse": []}}""",
                "plugins/review-kit/.mcp.json" to """{"mcpServers": {"github": {}, "docs": {}}}""",
                "plugins/review-kit/scripts/check.sh" to "#!/bin/sh\n",
                "plugins/review-kit/docs/SKILL.md" to skillText("docs"),
                "plugins/formatter/skills/format/SKILL.md" to skillText("format"),
            ),
        )
    }

    private fun marketplaceJson(pinned: String) =
        """
        {
          "name": "acme-plugins",
          "owner": {"name": "Acme"},
          "metadata": {"pluginRoot": "./plugins"},
          "plugins": [
            {"name": "review-kit", "source": "./plugins/review-kit", "description": "Reviews code.", "version": "1.2.0"},
            {"name": "formatter", "source": "formatter", "description": "Formats code."},
            {"name": "remote-kit", "source": {"source": "github", "repo": "acme/remote-kit"}},
            {"name": "pinned-kit", "source": {"source": "url", "url": "https://github.com/acme/pinned-kit.git", "ref": "main", "sha": "$pinned"}},
            {"name": "npm-kit", "source": {"source": "npm", "package": "@acme/kit"}},
            {"name": "gitlab-kit", "source": {"source": "url", "url": "https://gitlab.com/acme/kit.git"}},
            {"name": "escape", "source": "./../outside"},
            {"name": "missing", "source": "./plugins/missing"}
          ]
        }
        """.trimIndent()

    /** Installs plugin [plugin] of the marketplace at [ref]; the collection's id. */
    private fun install(
        plugin: String,
        ref: String,
    ): String {
        val installed = call(boss, "POST", "/api/org/skills/collections/plugin", """{"url":"$market","plugin":"$plugin","ref":"$ref"}""")
        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        return installed.json().path("id").asText()
    }

    private fun sizeOf(folder: File): Long =
        folder.canonicalFile
            .walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }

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
